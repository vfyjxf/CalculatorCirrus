package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.planning.core.lang.Fnv1a64;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionOption;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionWriteback;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.ForkKind;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.UnbootstrappableReason;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResolvedBranch;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure graph-theoretic root-cause analyzer for unreachable targets.
 *
 * <p>After Layer 2 {@link ResolvedWorldView} reaches its monotone fixpoint, this analyzer extracts
 * the query-scoped backward unreachable dependency subgraph (unreachable resources +
 * {@link Unbootstrappable} channels), computes its iterative Tarjan SCC condensation, and isolates
 * every <b>minimal source SCC (in-degree = 0)</b> — regardless of whether the root cause is a
 * single-node dead-end, a 2-hop reset cycle, a 5-hop closed loop, an undeclared in-world
 * multiblock, or a mutual channel bootstrap interlock.
 *
 * <p>Minimal source SCCs are ranked by mandatory AND-blocking impact and surfaced directly as
 * persistent {@link DecisionFork}s so the player can confirm world-obtainability or facility
 * readiness once and remember it in {@code WorldPlanningProfile}.
 */
public final class UnreachableBlockerAnalyzer {

    private static final int maxSubgraphVertices = 4_096;
    private static final int maxUnreachableTagCandsPerSlot = 16;
    private static final int maxChannelCandidatesExpanded = 16;
    private static final int maxMandatoryChecks = 24;
    private static final Namespace blockerSystemId = CirrusNamespaces.ofMod("unreachable_blocker");

    private UnreachableBlockerAnalyzer() {}

    public enum BlockerKind {
        resourceNode,
        resourceCycle,
        facilityUnproducible,
        facilityInterlock,
        facilityBuildingDisallowed
    }

    public record SourceSccBlocker(
        BlockerKind kind,
        ComponentStackKey canonicalItem,
        @Nullable ReusableChannel canonicalChannel,
        int sccSize,
        List<ComponentStackKey> sampleMembers,
        boolean mandatory,
        int blockedTargetCount,
        int downstreamVertexCount
    ) {
        public SourceSccBlocker {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(canonicalItem, "canonicalItem");
            Objects.requireNonNull(sampleMembers, "sampleMembers");
            sampleMembers = List.copyOf(sampleMembers);
        }
    }

    public record BlockerAnalysis(
        List<SourceSccBlocker> minimalSourceBlockers,
        List<DecisionFork> forks,
        List<ChannelKey> disallowedChannels,
        List<ChannelKey> interlockedChannels,
        List<ChannelKey> unproducibleChannels
    ) {
        public static final BlockerAnalysis empty = new BlockerAnalysis(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of()
        );

        public BlockerAnalysis {
            minimalSourceBlockers = List.copyOf(minimalSourceBlockers);
            forks = List.copyOf(forks);
            disallowedChannels = List.copyOf(disallowedChannels);
            interlockedChannels = List.copyOf(interlockedChannels);
            unproducibleChannels = List.copyOf(unproducibleChannels);
        }
    }

    private sealed interface Vertex permits ResVertex, ChanVertex {}

    private record ResVertex(int globalResId) implements Vertex {}

    private record ChanVertex(ReusableChannel channel, Unbootstrappable status) implements Vertex {}

    /** Compact AND-OR hyperedge inside the unreachable subgraph used for mandatory blocker checks. */
    private record HyperProducer(
        int targetVertex,
        List<int[]> requiredOrSlots,
        List<int[]> branchChannelSets
    ) {}

    public static BlockerAnalysis analyze(
        ResolvedWorldView world,
        Set<ComponentStackKey> unreachableTargets,
        int maxForks
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(unreachableTargets, "unreachableTargets");
        if (unreachableTargets.isEmpty()) {
            return BlockerAnalysis.empty;
        }

        PurifiedRecipeGraph graph = world.graph();
        List<Vertex> vertices = new ArrayList<>(64);
        Int2IntOpenHashMap resToVertex = new Int2IntOpenHashMap(64);
        resToVertex.defaultReturnValue(-1);
        Map<ChannelKey, Integer> chanToVertex = new HashMap<>(32);
        List<IntArrayList> prodOut = new ArrayList<>(64);
        List<HyperProducer> hyperProducers = new ArrayList<>(128);
        Map<Integer, CompiledRecipeKey> sampleRecipeByVertex = new HashMap<>(64);
        ArrayDeque<Integer> bfsQueue = new ArrayDeque<>(64);
        IntOpenHashSet targetVertices = new IntOpenHashSet(unreachableTargets.size() * 2);

        ComponentStackKey primaryTargetKey = unreachableTargets.iterator().next();
        for (ComponentStackKey target : unreachableTargets) {
            int gid = graph.resourceIdOf(target);
            if (gid >= 0 && world.resourceStatus(gid).category() == ResourceCategory.unreachable) {
                int vid = internResVertex(gid, vertices, resToVertex, prodOut, bfsQueue);
                targetVertices.add(vid);
            }
        }
        if (targetVertices.isEmpty()) {
            return BlockerAnalysis.empty;
        }

        // 1. Backward BFS from unreachable targets over unreachable resources & unbootstrappable channels.
        while (!bfsQueue.isEmpty()) {
            int vid = bfsQueue.poll();
            Vertex v = vertices.get(vid);
            if (v instanceof ResVertex rv) {
                expandResourceBackward(
                    world,
                    rv.globalResId,
                    vid,
                    targetVertices.contains(vid),
                    vertices,
                    resToVertex,
                    chanToVertex,
                    prodOut,
                    hyperProducers,
                    sampleRecipeByVertex,
                    bfsQueue
                );
            } else if (v instanceof ChanVertex cv) {
                expandChannelBackward(
                    world,
                    cv,
                    vid,
                    vertices,
                    resToVertex,
                    prodOut,
                    hyperProducers,
                    bfsQueue
                );
            }
        }

        int vCount = vertices.size();
        // Deduplicate adjacency lists for clean deterministic traversal.
        int[][] adj = new int[vCount][];
        for (int u = 0; u < vCount; u++) {
            IntArrayList list = prodOut.get(u);
            if (list.isEmpty()) {
                adj[u] = new int[0];
            } else {
                int[] arr = list.toIntArray();
                Arrays.sort(arr);
                int w = 1;
                for (int i = 1; i < arr.length; i++) {
                    if (arr[i] != arr[w - 1]) {
                        arr[w++] = arr[i];
                    }
                }
                adj[u] = w == arr.length ? arr : Arrays.copyOf(arr, w);
            }
        }

        // 2. Iterative Tarjan SCC condensation over (V, adj) in production direction (prereq -> dependent).
        TarjanResult tarjan = computeTarjanSccs(vCount, adj);
        int sccCount = tarjan.sccCount;
        int[] sccOf = tarjan.sccOf;
        int[] sccInDegree = new int[sccCount];
        for (int u = 0; u < vCount; u++) {
            int su = sccOf[u];
            for (int w : adj[u]) {
                int sw = sccOf[w];
                if (su != sw) {
                    sccInDegree[sw]++;
                }
            }
        }

        // Group vertices by minimal source SCC (in-degree == 0).
        @SuppressWarnings("unchecked")
        List<Integer>[] sccMembers = new List[sccCount];
        IntArrayList sourceSccs = new IntArrayList(16);
        for (int s = 0; s < sccCount; s++) {
            if (sccInDegree[s] == 0) {
                sourceSccs.add(s);
                sccMembers[s] = new ArrayList<>(4);
            }
        }
        for (int u = 0; u < vCount; u++) {
            List<Integer> list = sccMembers[sccOf[u]];
            if (list != null) {
                list.add(u);
            }
        }

        // Collect categorized blocking channels across the entire unreachable subgraph (for Infeasible diagnostics).
        Set<ChannelKey> disallowed = new LinkedHashSet<>();
        Set<ChannelKey> interlocked = new LinkedHashSet<>();
        Set<ChannelKey> unproducible = new LinkedHashSet<>();
        for (Vertex v : vertices) {
            if (v instanceof ChanVertex cv) {
                switch (cv.status.reason()) {
                    case buildingDisallowed -> disallowed.add(cv.channel.key());
                    case selfOrMutualInterlock -> interlocked.add(cv.channel.key());
                    case unproducibleItem -> unproducible.add(cv.channel.key());
                }
            }
        }

        // 3. Measure downstream impact and pick canonical representative for each minimal source SCC.
        record RawRoot(
            int sccId,
            SourceSccBlocker blocker,
            @Nullable CompiledRecipeKey sampleRecipe
        ) {}

        List<RawRoot> rawRoots = new ArrayList<>(sourceSccs.size());
        boolean[] visited = new boolean[vCount];
        int[] reachQueue = new int[vCount];

        for (int i = 0; i < sourceSccs.size(); i++) {
            int sid = sourceSccs.getInt(i);
            List<Integer> members = sccMembers[sid];
            if (members == null || members.isEmpty()) {
                continue;
            }
            // Forward BFS from this source SCC to count downstream vertices & blocked targets.
            Arrays.fill(visited, false);
            int qh = 0;
            int qt = 0;
            for (int m : members) {
                visited[m] = true;
                reachQueue[qt++] = m;
            }
            int blockedTargets = 0;
            while (qh < qt) {
                int cur = reachQueue[qh++];
                if (targetVertices.contains(cur)) {
                    blockedTargets++;
                }
                for (int nxt : adj[cur]) {
                    if (!visited[nxt]) {
                        visited[nxt] = true;
                        reachQueue[qt++] = nxt;
                    }
                }
            }

            // Pick canonical representative inside this source SCC.
            SourceSccBlocker blocker = buildSourceSccBlocker(
                world,
                vertices,
                adj,
                members,
                primaryTargetKey,
                false,
                blockedTargets,
                qt
            );
            CompiledRecipeKey sampleRec = findSampleRecipe(members, adj, sampleRecipeByVertex);
            rawRoots.add(new RawRoot(sid, blocker, sampleRec));
        }

        // Pre-sort by impact so mandatory check runs on the highest-impact source SCCs first.
        rawRoots.sort(
            Comparator.<RawRoot>comparingInt(r -> r.blocker.blockedTargetCount()).reversed()
                    .thenComparing(Comparator.<RawRoot>comparingInt(r -> r.blocker.downstreamVertexCount()).reversed())
                    .thenComparing(r -> r.blocker.canonicalItem())
        );

        // 4. Mandatory AND-blocker check: test whether targets stay unreachable if all OTHER source SCCs unlock.
        List<RawRoot> rankedRoots = new ArrayList<>(rawRoots.size());
        int checkLimit = Math.min(rawRoots.size(), maxMandatoryChecks);
        for (int i = 0; i < rawRoots.size(); i++) {
            RawRoot rr = rawRoots.get(i);
            boolean mandatory = i < checkLimit
                    && isMandatoryBlocker(rr.sccId, sourceSccs, sccMembers, vCount, hyperProducers, targetVertices);
            SourceSccBlocker updated = new SourceSccBlocker(
                rr.blocker.kind(),
                rr.blocker.canonicalItem(),
                rr.blocker.canonicalChannel(),
                rr.blocker.sccSize(),
                rr.blocker.sampleMembers(),
                mandatory,
                rr.blocker.blockedTargetCount(),
                rr.blocker.downstreamVertexCount()
            );
            rankedRoots.add(new RawRoot(rr.sccId, updated, rr.sampleRecipe));
        }

        rankedRoots.sort(
            Comparator.<RawRoot, Boolean>comparing(r -> r.blocker.mandatory()).reversed()
                    .thenComparing(Comparator.<RawRoot>comparingInt(r -> r.blocker.blockedTargetCount()).reversed())
                    .thenComparing(Comparator.<RawRoot>comparingInt(r -> r.blocker.downstreamVertexCount()).reversed())
                    .thenComparing(r -> r.blocker.canonicalItem())
        );

        // 5. Build up to maxForks clean, persistent DecisionForks for human confirmation.
        //    Skip emitting a "mark target itself as obtainable in world" fork when the sole resource
        //    blocker IS one of the queried targets (e.g. a target with only an unsatisfied runtime
        //    predicate recipe): promoting the target itself bypasses crafting instead of unlocking it.
        Set<ComponentStackKey> queriedTargetSet = new LinkedHashSet<>(unreachableTargets);
        List<SourceSccBlocker> blockers = new ArrayList<>(rankedRoots.size());
        List<DecisionFork> forks = new ArrayList<>(Math.max(1, maxForks));
        for (RawRoot rr : rankedRoots) {
            blockers.add(rr.blocker);
            if (forks.size() < maxForks) {
                DecisionFork fork = buildDecisionFork(rr.blocker, primaryTargetKey, rr.sampleRecipe, queriedTargetSet);
                if (fork != null) {
                    forks.add(fork);
                }
            }
        }

        return new BlockerAnalysis(
            blockers,
            forks,
            List.copyOf(disallowed),
            List.copyOf(interlocked),
            List.copyOf(unproducible)
        );
    }

    private static int internResVertex(
        int globalResId,
        List<Vertex> vertices,
        Int2IntOpenHashMap resToVertex,
        List<IntArrayList> prodOut,
        ArrayDeque<Integer> bfsQueue
    ) {
        int existing = resToVertex.get(globalResId);
        if (existing >= 0) {
            return existing;
        }
        if (vertices.size() >= maxSubgraphVertices) {
            return -1;
        }
        int vid = vertices.size();
        vertices.add(new ResVertex(globalResId));
        resToVertex.put(globalResId, vid);
        prodOut.add(new IntArrayList(4));
        bfsQueue.add(vid);
        return vid;
    }

    private static int internChanVertex(
        ReusableChannel ch,
        Unbootstrappable status,
        List<Vertex> vertices,
        Map<ChannelKey, Integer> chanToVertex,
        List<IntArrayList> prodOut,
        ArrayDeque<Integer> bfsQueue
    ) {
        Integer existing = chanToVertex.get(ch.key());
        if (existing != null) {
            return existing;
        }
        if (vertices.size() >= maxSubgraphVertices) {
            return -1;
        }
        int vid = vertices.size();
        vertices.add(new ChanVertex(ch, status));
        chanToVertex.put(ch.key(), vid);
        prodOut.add(new IntArrayList(4));
        bfsQueue.add(vid);
        return vid;
    }

    private static void expandResourceBackward(
        ResolvedWorldView world,
        int rid,
        int vid,
        boolean isTarget,
        List<Vertex> vertices,
        Int2IntOpenHashMap resToVertex,
        Map<ChannelKey, Integer> chanToVertex,
        List<IntArrayList> prodOut,
        List<HyperProducer> hyperProducers,
        Map<Integer, CompiledRecipeKey> sampleRecipeByVertex,
        ArrayDeque<Integer> bfsQueue
    ) {
        PurifiedRecipeGraph graph = world.graph();

        // 1. Main logical recipes producing rid.
        for (int lid : graph.mainPrimaryProducersOf(rid)) {
            List<ResolvedBranch> branches = world.resolvedBranchesOf(lid);
            if (branches.isEmpty()) {
                continue;
            }
            LogicalRecipe lr = graph.mainRecipe(lid);
            sampleRecipeByVertex.putIfAbsent(vid, branches.get(0).branch().recipeKey());
            addRecipeDependencies(
                world,
                vid,
                lr.consumedInputs(),
                branches,
                vertices,
                resToVertex,
                chanToVertex,
                prodOut,
                hyperProducers,
                sampleRecipeByVertex,
                bfsQueue
            );
        }

        // 2. Variant star edges producing rid.
        for (VariantStarEdge edge : world.variantStarProducersOf(rid)) {
            if (edge.branches().isEmpty()) {
                continue;
            }
            List<ConsumedInputSlot> inputs = new ArrayList<>(1 + edge.modifierInputs().size());
            inputs.add(
                new ConsumedInputSlot(
                    Optional.empty(),
                    new int[]{edge.canonicalBaseResourceId()},
                    edge.baseAmount(),
                    SlotMatchMode.identity,
                    Optional.empty()
                )
            );
            inputs.addAll(edge.modifierInputs());
            List<ResolvedBranch> pseudoBranches = toResolvedBranches(world, edge.branches());
            if (!pseudoBranches.isEmpty()) {
                sampleRecipeByVertex.putIfAbsent(vid, pseudoBranches.get(0).branch().recipeKey());
                addRecipeDependencies(
                    world,
                    vid,
                    inputs,
                    pseudoBranches,
                    vertices,
                    resToVertex,
                    chanToVertex,
                    prodOut,
                    hyperProducers,
                    sampleRecipeByVertex,
                    bfsQueue
                );
            }
        }

        // 3. Target-only terminal upgrades (P8).
        if (isTarget) {
            for (RawRecipe rec : world.terminalUpgradesForTarget(rid)) {
                List<ReusableChannel> chs = extractChannelsFromRaw(world, rec);
                boolean allUsable = true;
                for (ReusableChannel ch : chs) {
                    ChannelStatus st = world.channelStatus(ch.key()).orElse(null);
                    if (st == null || !st.isUsable()) {
                        allUsable = false;
                        break;
                    }
                }
                List<int[]> orSlots = collectUnsatisfiedSlots(world, vid, rec.consumedInputs(), vertices, resToVertex, prodOut, bfsQueue);
                if (orSlots == null) {
                    continue;
                }
                List<int[]> branchChSets = new ArrayList<>(1);
                if (!allUsable) {
                    IntArrayList cVids = new IntArrayList(chs.size());
                    for (ReusableChannel ch : chs) {
                        ChannelStatus st = world.channelStatus(ch.key()).orElse(null);
                        if (st instanceof Unbootstrappable unboot) {
                            int cvid = internChanVertex(ch, unboot, vertices, chanToVertex, prodOut, bfsQueue);
                            if (cvid >= 0) {
                                prodOut.get(cvid).add(vid);
                                cVids.add(cvid);
                                sampleRecipeByVertex.putIfAbsent(cvid, rec.key());
                            }
                        }
                    }
                    if (!cVids.isEmpty()) {
                        branchChSets.add(cVids.toIntArray());
                    }
                }
                sampleRecipeByVertex.putIfAbsent(vid, rec.key());
                hyperProducers.add(new HyperProducer(vid, orSlots, branchChSets));
            }
        }
    }

    private static void addRecipeDependencies(
        ResolvedWorldView world,
        int targetVid,
        List<ConsumedInputSlot> inputs,
        List<ResolvedBranch> branches,
        List<Vertex> vertices,
        Int2IntOpenHashMap resToVertex,
        Map<ChannelKey, Integer> chanToVertex,
        List<IntArrayList> prodOut,
        List<HyperProducer> hyperProducers,
        Map<Integer, CompiledRecipeKey> sampleRecipeByVertex,
        ArrayDeque<Integer> bfsQueue
    ) {
        List<int[]> orSlots = collectUnsatisfiedSlots(world, targetVid, inputs, vertices, resToVertex, prodOut, bfsQueue);
        if (orSlots == null) {
            // Dead-end recipe (empty candidate slot / unsatisfied predicate): cannot trace upstream.
            return;
        }

        boolean anyBranchChannelsUsable = false;
        int minBlockedChannels = Integer.MAX_VALUE;
        for (ResolvedBranch rb : branches) {
            if (rb.allChannelsUsable()) {
                anyBranchChannelsUsable = true;
                break;
            }
            int blocked = 0;
            for (ReusableChannel ch : rb.requiredChannels()) {
                ChannelStatus st = world.channelStatus(ch.key()).orElse(null);
                if (st instanceof Unbootstrappable) {
                    blocked++;
                }
            }
            if (blocked > 0 && blocked < minBlockedChannels) {
                minBlockedChannels = blocked;
            }
        }

        List<int[]> branchChSets = new ArrayList<>(anyBranchChannelsUsable ? 0 : 2);
        if (!anyBranchChannelsUsable && minBlockedChannels < Integer.MAX_VALUE) {
            for (ResolvedBranch rb : branches) {
                IntArrayList blockedVids = new IntArrayList(minBlockedChannels);
                int blockedCount = 0;
                for (ReusableChannel ch : rb.requiredChannels()) {
                    ChannelStatus st = world.channelStatus(ch.key()).orElse(null);
                    if (st instanceof Unbootstrappable unboot) {
                        blockedCount++;
                        if (blockedCount <= minBlockedChannels) {
                            int cvid = internChanVertex(ch, unboot, vertices, chanToVertex, prodOut, bfsQueue);
                            if (cvid >= 0) {
                                blockedVids.add(cvid);
                            }
                        }
                    }
                }
                if (blockedCount == minBlockedChannels && !blockedVids.isEmpty()) {
                    int[] arr = blockedVids.toIntArray();
                    for (int cvid : arr) {
                        prodOut.get(cvid).add(targetVid);
                        sampleRecipeByVertex.putIfAbsent(cvid, rb.branch().recipeKey());
                    }
                    branchChSets.add(arr);
                }
            }
        }

        hyperProducers.add(new HyperProducer(targetVid, orSlots, branchChSets));
    }

    /**
     * Collects unsatisfied input slots (slots with zero currently-reachable candidates), adding
     * production edges {@code cand -> targetVid}. Returns {@code null} if any slot has 0 candidates
     * (unsatisfied predicate dead-end).
     */
    private static @Nullable List<int[]> collectUnsatisfiedSlots(
        ResolvedWorldView world,
        int targetVid,
        List<ConsumedInputSlot> inputs,
        List<Vertex> vertices,
        Int2IntOpenHashMap resToVertex,
        List<IntArrayList> prodOut,
        ArrayDeque<Integer> bfsQueue
    ) {
        List<int[]> unsatisfiedSlots = new ArrayList<>(2);
        for (ConsumedInputSlot slot : inputs) {
            int[] cands = slot.candidateResourceIds();
            if (cands.length == 0) {
                return null;
            }
            boolean satisfied = false;
            for (int cid : cands) {
                if (world.resourceStatus(cid).category() != ResourceCategory.unreachable) {
                    satisfied = true;
                    break;
                }
            }
            if (satisfied) {
                continue;
            }
            int limit = Math.min(cands.length, maxUnreachableTagCandsPerSlot);
            IntArrayList slotVids = new IntArrayList(limit);
            for (int i = 0; i < limit; i++) {
                int cid = cands[i];
                int cvid = internResVertex(cid, vertices, resToVertex, prodOut, bfsQueue);
                if (cvid >= 0) {
                    prodOut.get(cvid).add(targetVid);
                    slotVids.add(cvid);
                }
            }
            if (slotVids.isEmpty()) {
                return null;
            }
            unsatisfiedSlots.add(slotVids.toIntArray());
        }
        return unsatisfiedSlots;
    }

    private static void expandChannelBackward(
        ResolvedWorldView world,
        ChanVertex cv,
        int vid,
        List<Vertex> vertices,
        Int2IntOpenHashMap resToVertex,
        List<IntArrayList> prodOut,
        List<HyperProducer> hyperProducers,
        ArrayDeque<Integer> bfsQueue
    ) {
        if (cv.status.reason() == UnbootstrappableReason.buildingDisallowed) {
            // Strategy explicitly disallowed building new channels; this channel itself is a root blocker.
            return;
        }
        PurifiedRecipeGraph graph = world.graph();
        List<ComponentStackKey> candItems = cv.channel.candidateItems();
        int limit = Math.min(candItems.size(), maxChannelCandidatesExpanded);
        IntArrayList itemVids = new IntArrayList(limit);
        for (int i = 0; i < limit; i++) {
            ComponentStackKey candKey = candItems.get(i);
            int rid = graph.resourceIdOf(candKey);
            if (rid < 0 && candKey.hasComponents()) {
                rid = graph.resourceIdOf(candKey.withoutComponents());
            }
            if (rid >= 0 && world.resourceStatus(rid).category() == ResourceCategory.unreachable) {
                int rvid = internResVertex(rid, vertices, resToVertex, prodOut, bfsQueue);
                if (rvid >= 0) {
                    prodOut.get(rvid).add(vid);
                    itemVids.add(rvid);
                }
            }
        }
        if (!itemVids.isEmpty()) {
            hyperProducers.add(new HyperProducer(vid, List.of(itemVids.toIntArray()), List.of()));
        }
    }

    private static List<ResolvedBranch> toResolvedBranches(
        ResolvedWorldView world,
        List<RecipeBranch> branches
    ) {
        List<ResolvedBranch> out = new ArrayList<>(branches.size());
        for (RecipeBranch br : branches) {
            if (world.profile().bannedRecipes().contains(br.recipeKey())
                    || world.profile().bannedSystems().contains(br.systemId())) {
                continue;
            }
            List<ReusableChannel> chs = extractChannelsFromBranch(world, br);
            boolean allUsable = true;
            boolean allOwned = true;
            for (ReusableChannel ch : chs) {
                ChannelStatus st = world.channelStatus(ch.key()).orElse(null);
                if (st == null || !st.isUsable()) {
                    allUsable = false;
                    allOwned = false;
                } else if (!st.isOwned()) {
                    allOwned = false;
                }
            }
            out.add(
                new ResolvedBranch(
                    br,
                    chs,
                    allUsable,
                    allOwned,
                    world.profile().pinnedRecipes().contains(br.recipeKey()),
                    world.profile().preferredSystems().contains(br.systemId())
                )
            );
        }
        return out;
    }

    private static List<ReusableChannel> extractChannelsFromBranch(ResolvedWorldView world, RecipeBranch br) {
        List<ReusableChannel> out = new ArrayList<>(1 + br.channelSlots().size());
        if (!br.handCraftable()) {
            ReusableChannel mc = new MachineChannel(
                br.machineCapability(),
                br.compatibleMachines(),
                ReusableChannel.ChannelDemandSpec.unitInstant
            );
            ReusableChannel canonical = world.channels().get(mc.key());
            out.add(canonical != null ? canonical : mc);
        }
        addSlotChannels(world, br.channelSlots(), out);
        return out;
    }

    private static List<ReusableChannel> extractChannelsFromRaw(ResolvedWorldView world, RawRecipe rec) {
        List<ReusableChannel> out = new ArrayList<>(1 + rec.channelSlots().size());
        if (!rec.handCraftable()) {
            ReusableChannel mc = new MachineChannel(
                rec.machineCapability(),
                rec.compatibleMachines(),
                ReusableChannel.ChannelDemandSpec.unitInstant
            );
            ReusableChannel canonical = world.channels().get(mc.key());
            out.add(canonical != null ? canonical : mc);
        }
        addSlotChannels(world, rec.channelSlots(), out);
        return out;
    }

    private static void addSlotChannels(
        ResolvedWorldView world,
        List<ChannelSlot> slots,
        List<ReusableChannel> sink
    ) {
        PurifiedRecipeGraph graph = world.graph();
        for (ChannelSlot slot : slots) {
            int[] cands = slot.candidateResourceIds();
            if (cands.length == 0) {
                continue;
            }
            List<ComponentStackKey> keys = new ArrayList<>(cands.length);
            for (int cid : cands) {
                keys.add(graph.resourceOf(cid));
            }
            ReusableChannel.ChannelDemandSpec spec = new ReusableChannel.ChannelDemandSpec(
                Math.max(1L, slot.requiredCount()),
                0L,
                1
            );
            ReusableChannel ch = switch (slot.kind()) {
                case catalyst -> new ReusableChannel.CatalystChannel(
                    slot.tag(),
                    keys,
                    slot.durabilityCostPerBatch(),
                    slot.maxDurability(),
                    spec
                );
                case container -> new ReusableChannel.ContainerChannel(keys.get(0), spec);
                case seed -> new ReusableChannel.SeedChannel(keys.get(0), Math.max(1L, slot.requiredCount()), spec);
            };
            ReusableChannel canonical = world.channels().get(ch.key());
            sink.add(canonical != null ? canonical : ch);
        }
    }

    private record TarjanResult(int sccCount, int[] sccOf) {}

    /** Zero-recursion iterative Tarjan SCC algorithm on {@code (0..vCount-1, adj)}. */
    private static TarjanResult computeTarjanSccs(int vCount, int[][] adj) {
        int[] index = new int[vCount];
        Arrays.fill(index, -1);
        int[] lowlink = new int[vCount];
        boolean[] onStack = new boolean[vCount];
        int[] tarjanStack = new int[vCount];
        int tarjanTop = 0;

        int[] sccOf = new int[vCount];
        Arrays.fill(sccOf, -1);
        int sccCount = 0;
        int nextIndex = 0;

        int[] dfsNode = new int[vCount];
        int[] dfsEdge = new int[vCount];

        for (int start = 0; start < vCount; start++) {
            if (index[start] >= 0) {
                continue;
            }
            int dfsTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = 0;
            index[start] = nextIndex;
            lowlink[start] = nextIndex;
            nextIndex++;
            tarjanStack[tarjanTop++] = start;
            onStack[start] = true;

            while (dfsTop >= 0) {
                int u = dfsNode[dfsTop];
                int ei = dfsEdge[dfsTop];
                int[] neighbors = adj[u];
                if (ei < neighbors.length) {
                    dfsEdge[dfsTop] = ei + 1;
                    int w = neighbors[ei];
                    if (index[w] < 0) {
                        index[w] = nextIndex;
                        lowlink[w] = nextIndex;
                        nextIndex++;
                        tarjanStack[tarjanTop++] = w;
                        onStack[w] = true;
                        dfsTop++;
                        dfsNode[dfsTop] = w;
                        dfsEdge[dfsTop] = 0;
                    } else if (onStack[w]) {
                        if (index[w] < lowlink[u]) {
                            lowlink[u] = index[w];
                        }
                    }
                } else {
                    if (lowlink[u] == index[u]) {
                        int sid = sccCount++;
                        while (true) {
                            int w = tarjanStack[--tarjanTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            if (w == u) {
                                break;
                            }
                        }
                    }
                    dfsTop--;
                    if (dfsTop >= 0) {
                        int parent = dfsNode[dfsTop];
                        if (lowlink[u] < lowlink[parent]) {
                            lowlink[parent] = lowlink[u];
                        }
                    }
                }
            }
        }
        return new TarjanResult(sccCount, sccOf);
    }

    private static SourceSccBlocker buildSourceSccBlocker(
        ResolvedWorldView world,
        List<Vertex> vertices,
        int[][] adj,
        List<Integer> members,
        ComponentStackKey fallbackTarget,
        boolean mandatory,
        int blockedTargets,
        int downstreamCount
    ) {
        PurifiedRecipeGraph graph = world.graph();
        // Check if this source SCC contains any unbootstrappable channel (facility/catalyst/interlock).
        ChanVertex bestChan = null;
        int bestChanOutDeg = -1;
        for (int m : members) {
            if (vertices.get(m) instanceof ChanVertex cv) {
                boolean isMachine = cv.channel instanceof MachineChannel;
                boolean bestIsMachine = bestChan != null && bestChan.channel instanceof MachineChannel;
                int outDeg = adj[m].length;
                if (bestChan == null
                        || (isMachine && !bestIsMachine)
                        || (isMachine == bestIsMachine
                                && (outDeg > bestChanOutDeg
                                        || (outDeg == bestChanOutDeg
                                                && cv.channel.key().toString().compareTo(bestChan.channel.key().toString()) < 0)))) {
                    bestChan = cv;
                    bestChanOutDeg = outDeg;
                }
            }
        }

        if (bestChan != null) {
            ComponentStackKey item = bestChan.channel.candidateItems().isEmpty()
                    ? fallbackTarget
                    : bestChan.channel.candidateItems().get(0);
            BlockerKind kind = switch (bestChan.status.reason()) {
                case buildingDisallowed -> BlockerKind.facilityBuildingDisallowed;
                case selfOrMutualInterlock -> BlockerKind.facilityInterlock;
                case unproducibleItem -> BlockerKind.facilityUnproducible;
            };
            List<ComponentStackKey> sampleMembers = collectSampleMemberKeys(graph, vertices, members, item);
            return new SourceSccBlocker(
                kind,
                item,
                bestChan.channel,
                members.size(),
                sampleMembers,
                mandatory,
                blockedTargets,
                downstreamCount
            );
        }

        // Pure resource SCC (1-node dead-end or k-node closed cycle): choose highest-fanout canonical root.
        int bestGlobalFanout = -1;
        int bestLocalOutDeg = -1;
        ComponentStackKey bestKey = null;
        for (int m : members) {
            ResVertex rv = (ResVertex) vertices.get(m);
            int globalFanout = graph.mainConsumersOf(rv.globalResId).length;
            int localOutDeg = adj[m].length;
            ComponentStackKey k = graph.resourceOf(rv.globalResId);
            if (bestKey == null
                    || globalFanout > bestGlobalFanout
                    || (globalFanout == bestGlobalFanout
                            && (localOutDeg > bestLocalOutDeg
                                    || (localOutDeg == bestLocalOutDeg && k.compareTo(bestKey) < 0)))) {
                bestGlobalFanout = globalFanout;
                bestLocalOutDeg = localOutDeg;
                bestKey = k;
            }
        }
        ComponentStackKey canonicalKey = bestKey != null ? bestKey : fallbackTarget;
        BlockerKind kind = members.size() >= 2 ? BlockerKind.resourceCycle : BlockerKind.resourceNode;
        List<ComponentStackKey> sampleMembers = collectSampleMemberKeys(graph, vertices, members, canonicalKey);
        return new SourceSccBlocker(
            kind,
            canonicalKey,
            null,
            members.size(),
            sampleMembers,
            mandatory,
            blockedTargets,
            downstreamCount
        );
    }

    private static List<ComponentStackKey> collectSampleMemberKeys(
        PurifiedRecipeGraph graph,
        List<Vertex> vertices,
        List<Integer> members,
        ComponentStackKey primary
    ) {
        Set<ComponentStackKey> keys = new LinkedHashSet<>(6);
        keys.add(primary);
        for (int m : members) {
            if (keys.size() >= 6) {
                break;
            }
            Vertex v = vertices.get(m);
            if (v instanceof ResVertex rv) {
                keys.add(graph.resourceOf(rv.globalResId));
            } else if (v instanceof ChanVertex cv && !cv.channel.candidateItems().isEmpty()) {
                keys.add(cv.channel.candidateItems().get(0));
            }
        }
        return List.copyOf(keys);
    }

    private static @Nullable CompiledRecipeKey findSampleRecipe(
        List<Integer> members,
        int[][] adj,
        Map<Integer, CompiledRecipeKey> sampleRecipeByVertex
    ) {
        for (int m : members) {
            CompiledRecipeKey k = sampleRecipeByVertex.get(m);
            if (k != null) {
                return k;
            }
            for (int dep : adj[m]) {
                CompiledRecipeKey dk = sampleRecipeByVertex.get(dep);
                if (dk != null) {
                    return dk;
                }
            }
        }
        return null;
    }

    /**
     * Checks whether at least one unreachable target stays unreachable even if every OTHER minimal
     * source SCC is unlocked — proving {@code candidateSccId} is a mandatory AND-blocker.
     */
    private static boolean isMandatoryBlocker(
        int candidateSccId,
        IntArrayList sourceSccs,
        List<Integer>[] sccMembers,
        int vCount,
        List<HyperProducer> hyperProducers,
        IntOpenHashSet targetVertices
    ) {
        boolean[] unlocked = new boolean[vCount];
        for (int i = 0; i < sourceSccs.size(); i++) {
            int sid = sourceSccs.getInt(i);
            if (sid == candidateSccId) {
                continue;
            }
            List<Integer> mems = sccMembers[sid];
            if (mems != null) {
                for (int m : mems) {
                    unlocked[m] = true;
                }
            }
        }
        boolean progress = true;
        while (progress) {
            progress = false;
            for (HyperProducer hp : hyperProducers) {
                if (unlocked[hp.targetVertex]) {
                    continue;
                }
                boolean inputsOk = true;
                for (int[] slot : hp.requiredOrSlots) {
                    boolean any = false;
                    for (int candVid : slot) {
                        if (unlocked[candVid]) {
                            any = true;
                            break;
                        }
                    }
                    if (!any) {
                        inputsOk = false;
                        break;
                    }
                }
                if (!inputsOk) {
                    continue;
                }
                boolean channelsOk = hp.branchChannelSets.isEmpty();
                for (int[] chSet : hp.branchChannelSets) {
                    boolean all = true;
                    for (int cvid : chSet) {
                        if (!unlocked[cvid]) {
                            all = false;
                            break;
                        }
                    }
                    if (all) {
                        channelsOk = true;
                        break;
                    }
                }
                if (channelsOk) {
                    unlocked[hp.targetVertex] = true;
                    progress = true;
                }
            }
        }
        var it = targetVertices.iterator();
        while (it.hasNext()) {
            if (!unlocked[it.nextInt()]) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable DecisionFork buildDecisionFork(
        SourceSccBlocker blocker,
        ComponentStackKey primaryTarget,
        @Nullable CompiledRecipeKey sampleRecipe,
        Set<ComponentStackKey> queriedTargetSet
    ) {
        CompiledRecipeKey repRecipe = sampleRecipe != null
                ? sampleRecipe
                : new CompiledRecipeKey(
                    blockerSystemId,
                    Optional.empty(),
                    Fnv1a64.hashUtf8(blocker.canonicalItem().canonicalKey())
                );

        ReusableChannel ch = blocker.canonicalChannel();
        boolean isFacilityChannel = ch != null
                && (ch instanceof MachineChannel || blocker.kind() == BlockerKind.facilityBuildingDisallowed);
        if (isFacilityChannel) {
            DecisionOption confirmFacility = new DecisionOption(
                repRecipe,
                blockerSystemId,
                List.of(ch),
                List.of(),
                0.0,
                0.0,
                0.0,
                0.0,
                Map.of(),
                Map.of(),
                List.of(),
                false,
                0,
                new DecisionWriteback.DeclareChannelsOwned(List.of(ch)),
                List.of()
            );
            DecisionOption ignore = new DecisionOption(
                repRecipe,
                blockerSystemId,
                List.of(ch),
                List.of(ch),
                0.0,
                0.0,
                0.0,
                1.0,
                Map.of(),
                Map.of(),
                List.of(),
                false,
                0,
                new DecisionWriteback.DismissBlocker(blocker.canonicalItem()),
                List.of()
            );
            return new DecisionFork(
                blocker.canonicalItem(),
                primaryTarget,
                ForkKind.unreachableFacilityBlocker,
                List.of(confirmFacility, ignore)
            );
        }

        // Never ask the player to mark the queried target itself as a world-obtainable base source.
        if (queriedTargetSet.contains(blocker.canonicalItem())) {
            return null;
        }

        DecisionOption markObtainable = new DecisionOption(
            repRecipe,
            blockerSystemId,
            List.of(),
            List.of(),
            0.0,
            0.0,
            0.0,
            0.0,
            Map.of(),
            Map.of(),
            blocker.sampleMembers(),
            false,
            0,
            new DecisionWriteback.PromoteBaseSource(blocker.canonicalItem()),
            List.of()
        );
        DecisionOption ignore = new DecisionOption(
            repRecipe,
            blockerSystemId,
            List.of(),
            List.of(),
            0.0,
            0.0,
            0.0,
            1.0,
            Map.of(),
            Map.of(),
            blocker.sampleMembers(),
            false,
            0,
            new DecisionWriteback.DismissBlocker(blocker.canonicalItem()),
            List.of()
        );
        return new DecisionFork(
            blocker.canonicalItem(),
            primaryTarget,
            ForkKind.unreachableResourceBlocker,
            List.of(markObtainable, ignore)
        );
    }
}
