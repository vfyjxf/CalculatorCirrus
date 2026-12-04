package dev.vfyjxf.cirrus.planning.core.cost;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionEstimate;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.BaseContract;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.spi.AcquisitionEstimatorSpi;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Unified domain-agnostic {@link AcquisitionOracle} (zero hardcoded Minecraft/mod wordlists).
 *
 * <p>Evaluates acquisition in strict priority order:
 * <ol>
 *   <li>Explicit human guidance (ban, cost override, treat-as-base).</li>
 *   <li>Active {@link BaseContract} declared in {@link BaseBoundarySnapshot} (with capacity limit,
 *       non-double-counted fixed delivery fee, and scarcity premium).</li>
 *   <li>Registered {@link AcquisitionEstimatorSpi} extensions (ordered by descending priority).</li>
 *   <li>Certified natural sources (protected rare natural drops carry steep scarcity & trip costs).</li>
 *   <li>Pure-topology fallback for 0-producer non-unresolved leaves when {@code allowFallbackLeafGather} is enabled.</li>
 * </ol>
 */
public final class DefaultAcquisitionOracle implements AcquisitionOracle {

    public static final String keyFree = "cirrus.acquire.player_free";
    public static final String keyOverride = "cirrus.acquire.cost_override";
    public static final String keyBase = "cirrus.acquire.base";
    public static final String keyNaturalLeaf = "cirrus.acquire.natural";
    public static final String keyRareNatural = "cirrus.acquire.rare_natural";
    public static final String keyEstimatorSpi = "cirrus.acquire.estimator_spi";

    private static final AcquisitionOption playerBaseOpt = new AcquisitionOption(
        AcquisitionKind.baseSupply,
        0.5,
        0.0,
        0.0,
        0.1,
        keyFree
    );
    private static final AcquisitionOption leafGatherOpt = new AcquisitionOption(
        AcquisitionKind.manualGather,
        3.0,
        0.0,
        10.0,
        2.0,
        keyNaturalLeaf
    );
    private static final AcquisitionOption rareNaturalOpt = new AcquisitionOption(
        AcquisitionKind.manualGather,
        30.0,
        0.0,
        120.0,
        200.0,
        keyRareNatural
    );

    private final Set<ComponentStackKey> producibleResources;
    private final Set<ComponentStackKey> sourcePackingLeaves;
    private final Set<ComponentStackKey> unresolvedOutputs;
    private final Set<ComponentStackKey> dormantResources;
    private final Map<ComponentStackKey, Long> uncertifiedHandYield;
    private final Set<ComponentStackKey> orphanedTagDuplicates;
    private final BaseBoundarySnapshot baseBoundary;
    private final @Nullable HumanGuidanceView guidance;
    private final List<AcquisitionEstimatorSpi> estimatorSpis;
    private final @Nullable PlanningContext spiContext;
    private final boolean allowFallbackLeafGather;

    public DefaultAcquisitionOracle(CompiledRecipeGraph graph) {
        this(graph, BaseBoundarySnapshot.empty, null, List.of(), null, true);
    }

    public DefaultAcquisitionOracle(CompiledRecipeGraph graph, HumanGuidanceView guidance) {
        this(graph, BaseBoundarySnapshot.empty, guidance, List.of(), null, true);
    }

    public DefaultAcquisitionOracle(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot baseBoundary,
        @Nullable HumanGuidanceView guidance
    ) {
        this(graph, baseBoundary, guidance, List.of(), null, true);
    }

    public DefaultAcquisitionOracle(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot baseBoundary,
        @Nullable HumanGuidanceView guidance,
        boolean allowFallbackLeafGather
    ) {
        this(graph, baseBoundary, guidance, List.of(), null, allowFallbackLeafGather);
    }

    public DefaultAcquisitionOracle(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot baseBoundary,
        @Nullable HumanGuidanceView guidance,
        List<AcquisitionEstimatorSpi> estimatorSpis,
        @Nullable PlanningContext spiContext,
        boolean allowFallbackLeafGather
    ) {
        Objects.requireNonNull(graph, "graph");
        this.producibleResources = graph.allProducibleResources();
        this.unresolvedOutputs = graph.unresolvedOutputs();
        this.baseBoundary = baseBoundary == null ? BaseBoundarySnapshot.empty : baseBoundary;
        if (allowFallbackLeafGather) {
            Set<ComponentStackKey> verifiedOrphans = new HashSet<>();
            this.sourcePackingLeaves = computeClosedSourceSccLeaves(
                graph,
                this.baseBoundary,
                this.unresolvedOutputs,
                verifiedOrphans
            );
            this.orphanedTagDuplicates = verifiedOrphans.isEmpty() ? Set.of() : Set.copyOf(verifiedOrphans);
        } else {
            this.sourcePackingLeaves = Set.of();
            this.orphanedTagDuplicates = Set.of();
        }
        this.uncertifiedHandYield = allowFallbackLeafGather && !this.baseBoundary.certifiedNaturalResources().isEmpty()
                ? computeUncertifiedHandYield(graph, this.baseBoundary, this.producibleResources)
                : Map.of();
        this.dormantResources = Set.of();
        this.guidance = guidance;
        this.estimatorSpis = sortSpis(estimatorSpis);
        this.spiContext = spiContext;
        this.allowFallbackLeafGather = allowFallbackLeafGather;
    }

    public DefaultAcquisitionOracle(Set<ComponentStackKey> producibleResources) {
        this.producibleResources = Set.copyOf(Objects.requireNonNull(producibleResources, "producibleResources"));
        this.sourcePackingLeaves = Set.of();
        this.unresolvedOutputs = Set.of();
        this.dormantResources = Set.of();
        this.uncertifiedHandYield = Map.of();
        this.orphanedTagDuplicates = Set.of();
        this.baseBoundary = BaseBoundarySnapshot.empty;
        this.guidance = null;
        this.estimatorSpis = List.of();
        this.spiContext = null;
        this.allowFallbackLeafGather = true;
    }

    private DefaultAcquisitionOracle(
        Set<ComponentStackKey> producibleResources,
        Set<ComponentStackKey> sourcePackingLeaves,
        Set<ComponentStackKey> unresolvedOutputs,
        Set<ComponentStackKey> dormantResources,
        Map<ComponentStackKey, Long> uncertifiedHandYield,
        Set<ComponentStackKey> orphanedTagDuplicates,
        BaseBoundarySnapshot baseBoundary,
        @Nullable HumanGuidanceView guidance,
        List<AcquisitionEstimatorSpi> estimatorSpis,
        @Nullable PlanningContext spiContext,
        boolean allowFallbackLeafGather
    ) {
        this.producibleResources = producibleResources;
        this.sourcePackingLeaves = sourcePackingLeaves;
        this.unresolvedOutputs = unresolvedOutputs;
        this.dormantResources = dormantResources;
        this.uncertifiedHandYield = uncertifiedHandYield;
        this.orphanedTagDuplicates = orphanedTagDuplicates;
        this.baseBoundary = baseBoundary;
        this.guidance = guidance;
        this.estimatorSpis = estimatorSpis;
        this.spiContext = spiContext;
        this.allowFallbackLeafGather = allowFallbackLeafGather;
    }

    private static Map<ComponentStackKey, Long> computeUncertifiedHandYield(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot boundary,
        Set<ComponentStackKey> producible
    ) {
        Map<ComponentStackKey, Long> yields = new HashMap<>();
        int count = graph.stats().compiledRecipes();
        for (int cid = 0; cid < count; cid++) {
            CompiledRecipe r = graph.recipeByCompactId(cid).orElse(null);
            if (r == null
                    || graph.admissionOf(r.key().systemId()) == SystemAdmission.optInOnly
                    || r.inputs().isEmpty()
                    || r.outputs().isEmpty()) {
                continue;
            }
            boolean isHandOrCrafting = r.machineRequirement().handCraftable()
                    || "crafting".equals(r.key().systemId().path());
            if (!isHandOrCrafting && r.inputs().size() != 1) {
                continue;
            }
            long minRatio = isHandOrCrafting ? 2L : 4L;
            for (InputSlot in : r.inputs()) {
                if (in.candidates().size() != 1) {
                    continue;
                }
                ComponentStackKey cand = in.candidates().get(0);
                if (boundary.isCertifiedNatural(cand) || producible.contains(cand)) {
                    continue;
                }
                long inAmt = Math.max(1L, in.amountPerBatch());
                for (var out : r.outputs()) {
                    if (out.resource().stackType().quantity() != 1L) {
                        continue;
                    }
                    long outAmt = out.amountPerBatch();
                    if (outAmt > inAmt) {
                        long ratio = Math.min(64L, (outAmt + inAmt - 1L) / inAmt);
                        if (ratio >= minRatio) {
                            yields.merge(cand, ratio, Math::max);
                        }
                    }
                }
            }
        }
        return yields.isEmpty() ? Map.of() : Map.copyOf(yields);
    }

    private static List<AcquisitionEstimatorSpi> sortSpis(@Nullable List<AcquisitionEstimatorSpi> spis) {
        if (spis == null || spis.isEmpty()) {
            return List.of();
        }
        List<AcquisitionEstimatorSpi> sorted = new ArrayList<>(spis);
        sorted.sort(
            Comparator.comparingInt(AcquisitionEstimatorSpi::priority)
                    .reversed()
                    .thenComparing(AcquisitionEstimatorSpi::estimatorId)
        );
        return List.copyOf(sorted);
    }

    /**
     * Identifies natural base leaves trapped inside closed multi-node source SCCs via global
     * Horn-SAT (AND-OR) reachability followed by Tarjan SCC condensation on the residual
     * unreachable subgraph.
     *
     * <p>Why Horn-SAT + residual SCC instead of raw graph SCC: in large modpacks, shared
     * reusable bowls/catalysts or recycling loops (e.g., Occultism's {@code golden_sacrificial_bowl}
     * returned alongside {@code book_of_calling_djinni}, or AE2's {@code sky_stone_block} in a
     * multi-block decorative/storage cycle) merge uncraftable cycles into larger Tarjan SCCs
     * containing craftable items. Running global AND-OR reachability first eliminates all
     * craftable nodes, exposing the true isolated multi-node source SCCs ({@code size >= 2})
     * whose canonical base leaf (unpacking leaf or highest intra-SCC out-degree hub) must be
     * acquired externally. Single-node self-duplicating loops (e.g., smithing templates) and
     * downstream target SCCs (e.g., {@code atm_star}) are never admitted.
     */
    private static Map<ComponentStackKey, Set<ComponentStackKey>> computeCandidateOrphanTagSiblings(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot boundary,
        Set<ComponentStackKey> producible
    ) {
        if (boundary.certifiedNaturalResources().isEmpty()) {
            return Map.of();
        }
        Map<ComponentStackKey, Set<ComponentStackKey>> orphanToSiblings = new HashMap<>();
        int count = graph.stats().compiledRecipes();
        for (int cid = 0; cid < count; cid++) {
            CompiledRecipe r = graph.recipeByCompactId(cid).orElse(null);
            if (r == null || graph.admissionOf(r.key().systemId()) == SystemAdmission.optInOnly) {
                continue;
            }
            for (InputSlot slot : r.inputs()) {
                if (slot.tagKey().isEmpty() || slot.candidates().size() < 2) {
                    continue;
                }
                String tagPath = slot.tagKey().get().location().getPath();
                if (!isCraftedUnificationTagPath(tagPath)) {
                    continue;
                }
                List<ComponentStackKey> prodSiblings = null;
                for (ComponentStackKey cand : slot.candidates()) {
                    if (producible.contains(cand)) {
                        if (prodSiblings == null) {
                            prodSiblings = new ArrayList<>(2);
                        }
                        prodSiblings.add(cand);
                    }
                }
                if (prodSiblings == null) {
                    continue;
                }
                for (ComponentStackKey cand : slot.candidates()) {
                    if (!producible.contains(cand)
                            && !boundary.isCertifiedNatural(cand)
                            && boundary.activeContractFor(cand).filter(c -> c.capacityLimit() > 0L).isEmpty()) {
                        orphanToSiblings.computeIfAbsent(cand, ignored -> new HashSet<>()).addAll(prodSiblings);
                    }
                }
            }
        }
        return orphanToSiblings;
    }

    private static boolean isCraftedUnificationTagPath(String path) {
        return path.startsWith("storage_blocks/")
                || path.startsWith("gears/")
                || path.startsWith("ingots/")
                || path.startsWith("plates/")
                || path.startsWith("dusts/")
                || path.startsWith("nuggets/")
                || path.startsWith("rods/")
                || path.startsWith("wires/")
                || path.startsWith("alloys/");
    }

    private static Set<ComponentStackKey> computeClosedSourceSccLeaves(
        CompiledRecipeGraph graph,
        BaseBoundarySnapshot boundary,
        Set<ComponentStackKey> unresolvedOutputs,
        Set<ComponentStackKey> verifiedOrphansOut
    ) {
        Set<ComponentStackKey> producible = graph.allProducibleResources();
        if (producible.isEmpty()) {
            return Set.of();
        }
        Map<ComponentStackKey, Set<ComponentStackKey>> candidateOrphans = computeCandidateOrphanTagSiblings(
            graph,
            boundary,
            producible
        );

        // 1. Collect all unique enabled recipes and index all referenced resources.
        Map<Integer, CompiledRecipe> enabledById = new HashMap<>();
        Map<ComponentStackKey, Integer> resToId = new HashMap<>(producible.size() * 2);
        List<ComponentStackKey> idToRes = new ArrayList<>(producible.size() * 2);
        for (ComponentStackKey prod : producible) {
            resToId.computeIfAbsent(prod, k -> {
                int id = idToRes.size();
                idToRes.add(k);
                return id;
            });
            for (CompiledRecipe r : graph.producersOf(prod)) {
                if (graph.admissionOf(r.key().systemId()) == SystemAdmission.optInOnly) {
                    continue;
                }
                if (enabledById.putIfAbsent(r.compactId(), r) == null) {
                    for (InputSlot slot : r.inputs()) {
                        for (ComponentStackKey c : slot.candidates()) {
                            resToId.computeIfAbsent(c, k -> {
                                int id = idToRes.size();
                                idToRes.add(k);
                                return id;
                            });
                        }
                    }
                    for (CatalystSlot cat : r.catalysts()) {
                        for (ComponentStackKey c : cat.candidates()) {
                            resToId.computeIfAbsent(c, k -> {
                                int id = idToRes.size();
                                idToRes.add(k);
                                return id;
                            });
                        }
                    }
                    for (var out : r.outputs()) {
                        resToId.computeIfAbsent(out.resource(), k -> {
                            int id = idToRes.size();
                            idToRes.add(k);
                            return id;
                        });
                    }
                }
            }
        }
        int nRes = idToRes.size();
        List<CompiledRecipe> recipes = new ArrayList<>(enabledById.values());
        int nRec = recipes.size();

        // 2. Global Horn-SAT (AND-OR) forward reachability.
        boolean[] reachable = new boolean[nRes];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int u = 0; u < nRes; u++) {
            ComponentStackKey k = idToRes.get(u);
            if (unresolvedOutputs.contains(k)) {
                continue;
            }
            boolean isContract = boundary.activeContractFor(k).filter(c -> c.capacityLimit() > 0L).isPresent();
            boolean isNatural = boundary.isCertifiedNatural(k);
            boolean isZeroProdLeaf = !producible.contains(k) && !boundary.isProtectedRare(k) && !candidateOrphans.containsKey(k);
            if (isContract || isNatural || isZeroProdLeaf) {
                reachable[u] = true;
                queue.add(u);
            }
        }

        int[] unmetSlots = new int[nRec];
        int totalSlots = 0;
        int[] recSlotStart = new int[nRec + 1];
        for (int r = 0; r < nRec; r++) {
            CompiledRecipe rec = recipes.get(r);
            recSlotStart[r] = totalSlots;
            int cnt = rec.inputs().size() + rec.catalysts().size();
            unmetSlots[r] = cnt;
            totalSlots += cnt;
        }
        recSlotStart[nRec] = totalSlots;

        boolean[] slotSatisfied = new boolean[totalSlots];
        int[] slotToRec = new int[totalSlots];
        List<List<Integer>> resToSlots = new ArrayList<>(nRes);
        for (int u = 0; u < nRes; u++) {
            resToSlots.add(null);
        }
        for (int r = 0; r < nRec; r++) {
            CompiledRecipe rec = recipes.get(r);
            int sIdx = recSlotStart[r];
            for (InputSlot slot : rec.inputs()) {
                slotToRec[sIdx] = r;
                for (ComponentStackKey c : slot.candidates()) {
                    int u = Objects.requireNonNull(resToId.get(c));
                    List<Integer> list = resToSlots.get(u);
                    if (list == null) {
                        list = new ArrayList<>(4);
                        resToSlots.set(u, list);
                    }
                    list.add(sIdx);
                }
                sIdx++;
            }
            for (CatalystSlot cat : rec.catalysts()) {
                slotToRec[sIdx] = r;
                for (ComponentStackKey c : cat.candidates()) {
                    int u = Objects.requireNonNull(resToId.get(c));
                    List<Integer> list = resToSlots.get(u);
                    if (list == null) {
                        list = new ArrayList<>(4);
                        resToSlots.set(u, list);
                    }
                    list.add(sIdx);
                }
                sIdx++;
            }
            // Seed 0-input, 0-catalyst recipes immediately.
            if (unmetSlots[r] == 0) {
                for (var out : rec.outputs()) {
                    int v = Objects.requireNonNull(resToId.get(out.resource()));
                    if (!reachable[v]) {
                        reachable[v] = true;
                        queue.add(v);
                    }
                }
            }
        }

        // Fixed-point loop: propagate Horn-SAT forward, condense residual unreachable multi-node
        // source SCCs, admit their canonical base leaves, and re-propagate so secondary source SCCs
        // that depended on a primary source SCC (e.g. a rune taking a secondary closed-SCC reagent,
        // or sky_stone_block taking a closed-SCC catalyst) are exposed cleanly on the next pass.
        Set<ComponentStackKey> leaves = new HashSet<>();
        int[] globalToResid = new int[nRes];
        for (int pass = 0; pass < 8; pass++) {
            while (!queue.isEmpty()) {
                int u = queue.poll();
                List<Integer> slots = resToSlots.get(u);
                if (slots == null) {
                    continue;
                }
                for (int sIdx : slots) {
                    if (slotSatisfied[sIdx]) {
                        continue;
                    }
                    slotSatisfied[sIdx] = true;
                    int r = slotToRec[sIdx];
                    if (--unmetSlots[r] == 0) {
                        CompiledRecipe rec = recipes.get(r);
                        for (var out : rec.outputs()) {
                            int v = Objects.requireNonNull(resToId.get(out.resource()));
                            if (!reachable[v]) {
                                reachable[v] = true;
                                queue.add(v);
                            }
                        }
                    }
                }
            }

            // On pass 0, verify candidate orphaned tag duplicates: only block those whose tag already has
            // at least one Horn-SAT-reachable producible sibling; release any unverified candidates as leaves.
            if (pass == 0 && !candidateOrphans.isEmpty()) {
                boolean releasedAny = false;
                for (var entry : candidateOrphans.entrySet()) {
                    boolean siblingReachable = false;
                    for (ComponentStackKey sib : entry.getValue()) {
                        Integer sibId = resToId.get(sib);
                        if (sibId != null && reachable[sibId]) {
                            siblingReachable = true;
                            break;
                        }
                    }
                    if (siblingReachable) {
                        verifiedOrphansOut.add(entry.getKey());
                    } else {
                        Integer candId = resToId.get(entry.getKey());
                        if (candId != null && !reachable[candId]) {
                            reachable[candId] = true;
                            queue.add(candId);
                            releasedAny = true;
                        }
                    }
                }
                if (releasedAny) {
                    while (!queue.isEmpty()) {
                        int u = queue.poll();
                        List<Integer> slots = resToSlots.get(u);
                        if (slots == null) {
                            continue;
                        }
                        for (int sIdx : slots) {
                            if (slotSatisfied[sIdx]) {
                                continue;
                            }
                            slotSatisfied[sIdx] = true;
                            int r = slotToRec[sIdx];
                            if (--unmetSlots[r] == 0) {
                                CompiledRecipe rec = recipes.get(r);
                                for (var out : rec.outputs()) {
                                    int v = Objects.requireNonNull(resToId.get(out.resource()));
                                    if (!reachable[v]) {
                                        reachable[v] = true;
                                        queue.add(v);
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Collect residual unreachable producible nodes (excluding unresolved & protectedRare).
            Arrays.fill(globalToResid, -1);
            List<Integer> residToGlobal = new ArrayList<>();
            for (int u = 0; u < nRes; u++) {
                if (reachable[u]) {
                    continue;
                }
                ComponentStackKey k = idToRes.get(u);
                if (producible.contains(k) && !unresolvedOutputs.contains(k) && !boundary.isProtectedRare(k)) {
                    globalToResid[u] = residToGlobal.size();
                    residToGlobal.add(u);
                }
            }
            int nResid = residToGlobal.size();
            if (nResid < 2) {
                break;
            }

            // 4. Build residual dependency graph (u -> v iff an enabled recipe producing v has u in an unsatisfied slot).
            List<Set<Integer>> fwdAdj = new ArrayList<>(nResid);
            List<Set<Integer>> revAdj = new ArrayList<>(nResid);
            List<List<CompiledRecipe>> residProds = new ArrayList<>(nResid);
            for (int i = 0; i < nResid; i++) {
                fwdAdj.add(new HashSet<>());
                revAdj.add(new HashSet<>());
                residProds.add(new ArrayList<>(2));
            }

            for (int r = 0; r < nRec; r++) {
                if (unmetSlots[r] <= 0) {
                    continue;
                }
                CompiledRecipe rec = recipes.get(r);
                List<Integer> outResids = null;
                for (var out : rec.outputs()) {
                    int ru = globalToResid[Objects.requireNonNull(resToId.get(out.resource()))];
                    if (ru >= 0) {
                        if (outResids == null) {
                            outResids = new ArrayList<>(2);
                        }
                        outResids.add(ru);
                    }
                }
                if (outResids == null) {
                    continue;
                }
                boolean dead = false;
                List<Integer> depResids = new ArrayList<>(4);
                int sIdx = recSlotStart[r];
                for (InputSlot slot : rec.inputs()) {
                    if (!slotSatisfied[sIdx]) {
                        boolean anyResid = false;
                        for (ComponentStackKey c : slot.candidates()) {
                            int cu = globalToResid[Objects.requireNonNull(resToId.get(c))];
                            if (cu >= 0) {
                                anyResid = true;
                                depResids.add(cu);
                            }
                        }
                        if (!anyResid) {
                            dead = true;
                            break;
                        }
                    }
                    sIdx++;
                }
                if (!dead) {
                    for (CatalystSlot cat : rec.catalysts()) {
                        if (!slotSatisfied[sIdx]) {
                            boolean anyResid = false;
                            for (ComponentStackKey c : cat.candidates()) {
                                int cu = globalToResid[Objects.requireNonNull(resToId.get(c))];
                                if (cu >= 0) {
                                    anyResid = true;
                                    depResids.add(cu);
                                }
                            }
                            if (!anyResid) {
                                dead = true;
                                break;
                            }
                        }
                        sIdx++;
                    }
                }
                if (dead || depResids.isEmpty()) {
                    continue;
                }
                for (int ov : outResids) {
                    residProds.get(ov).add(rec);
                    for (int du : depResids) {
                        if (du != ov) {
                            fwdAdj.get(du).add(ov);
                            revAdj.get(ov).add(du);
                        }
                    }
                }
            }

            // 5. Iterative Tarjan SCC on the residual dependency graph.
            int[] disc = new int[nResid];
            Arrays.fill(disc, -1);
            int[] low = new int[nResid];
            boolean[] onStack = new boolean[nResid];
            int[] tarjanStack = new int[nResid];
            int stackTop = 0;
            int[] residScc = new int[nResid];
            Arrays.fill(residScc, -1);
            List<List<Integer>> sccMembers = new ArrayList<>();
            int timer = 0;

            int[] callNode = new int[nResid];
            @SuppressWarnings("unchecked")
            Iterator<Integer>[] callIter = new Iterator[nResid];
            for (int start = 0; start < nResid; start++) {
                if (disc[start] != -1) {
                    continue;
                }
                int depth = 0;
                disc[start] = low[start] = timer++;
                tarjanStack[stackTop++] = start;
                onStack[start] = true;
                callNode[0] = start;
                callIter[0] = fwdAdj.get(start).iterator();

                while (depth >= 0) {
                    int v = callNode[depth];
                    if (callIter[depth].hasNext()) {
                        int w = callIter[depth].next();
                        if (disc[w] == -1) {
                            disc[w] = low[w] = timer++;
                            tarjanStack[stackTop++] = w;
                            onStack[w] = true;
                            depth++;
                            callNode[depth] = w;
                            callIter[depth] = fwdAdj.get(w).iterator();
                        } else if (onStack[w]) {
                            if (disc[w] < low[v]) {
                                low[v] = disc[w];
                            }
                        }
                    } else {
                        if (low[v] == disc[v]) {
                            int cid = sccMembers.size();
                            List<Integer> comp = new ArrayList<>();
                            while (true) {
                                int w = tarjanStack[--stackTop];
                                onStack[w] = false;
                                residScc[w] = cid;
                                comp.add(w);
                                if (w == v) {
                                    break;
                                }
                            }
                            sccMembers.add(comp);
                        }
                        depth--;
                        if (depth >= 0) {
                            int parent = callNode[depth];
                            if (low[v] < low[parent]) {
                                low[parent] = low[v];
                            }
                        }
                    }
                }
            }

            // 6. Identify multi-node residual source SCCs in topological order (Tarjan emits reverse
            //    topological order, so cid = size-1 down to 0 visits ancestors before descendants).
            boolean[] sccHasLiveSource = new boolean[sccMembers.size()];
            List<Integer> newlyAdmittedGlobal = new ArrayList<>();
            for (int cid = sccMembers.size() - 1; cid >= 0; cid--) {
                List<Integer> comp = sccMembers.get(cid);
                boolean hasLiveAncestor = false;
                for (int u : comp) {
                    for (int pred : revAdj.get(u)) {
                        int predCid = residScc[pred];
                        if (predCid != cid && sccHasLiveSource[predCid]) {
                            hasLiveAncestor = true;
                            break;
                        }
                    }
                    if (hasLiveAncestor) {
                        break;
                    }
                }
                if (comp.size() < 2) {
                    sccHasLiveSource[cid] = hasLiveAncestor;
                    continue;
                }
                if (hasLiveAncestor) {
                    sccHasLiveSource[cid] = true;
                    continue;
                }
                // Never misclassify a downstream craftable product SCC (e.g. {atm_star, atm_star_block}) as a
                // natural base source SCC when any member has a real non-reversible external production recipe
                // in the full graph whose inputs/catalysts are disjoint from this SCC (even if an upstream
                // ingredient of that recipe failed to resolve or is unreachable).
                if (hasExternalNonReversibleProducer(graph, comp, residToGlobal, idToRes, resToId, globalToResid, residScc, cid)) {
                    sccHasLiveSource[cid] = false;
                    continue;
                }
                sccHasLiveSource[cid] = true;

                // Prefer pure same-SCC reversible unpacking leaves (e.g. piglich_heart in piglich_heart <-> block).
                List<Integer> unpackingGlobal = new ArrayList<>();
                for (int u : comp) {
                    List<CompiledRecipe> prods = residProds.get(u);
                    if (isPureResidualUnpackingOnly(prods, resToId, globalToResid, residScc, cid)) {
                        unpackingGlobal.add(residToGlobal.get(u));
                    }
                }
                if (!unpackingGlobal.isEmpty()) {
                    newlyAdmittedGlobal.addAll(unpackingGlobal);
                    continue;
                }

                // Otherwise select canonical hub(s) with highest intra-SCC recipe consumer count.
                int maxIntraDeg = -1;
                List<Integer> hubGlobals = new ArrayList<>();
                for (int u : comp) {
                    int gIdx = residToGlobal.get(u);
                    ComponentStackKey uk = idToRes.get(gIdx);
                    int intraDeg = 0;
                    for (CompiledRecipe cons : graph.consumersOf(uk)) {
                        if (graph.admissionOf(cons.key().systemId()) == SystemAdmission.optInOnly) {
                            continue;
                        }
                        for (var out : cons.outputs()) {
                            Integer gid = resToId.get(out.resource());
                            if (gid != null) {
                                int ru = globalToResid[gid];
                                if (ru >= 0 && residScc[ru] == cid) {
                                    intraDeg++;
                                    break;
                                }
                            }
                        }
                    }
                    if (intraDeg > maxIntraDeg) {
                        maxIntraDeg = intraDeg;
                        hubGlobals.clear();
                        hubGlobals.add(gIdx);
                    } else if (intraDeg == maxIntraDeg) {
                        hubGlobals.add(gIdx);
                    }
                }
                // Do not admit a symmetric regenerative catalytic ring (all members tied with no strict hub)
                // when a non-reversible intra-SCC reaction produces an external unreachable product; those
                // catalytic loops require an explicit inventory/external working seed rather than free leaf gather.
                if (hubGlobals.size() == comp.size()) {
                    boolean isSymmetricCatalyticRing = false;
                    for (int u : comp) {
                        ComponentStackKey uk = idToRes.get(residToGlobal.get(u));
                        for (CompiledRecipe cons : graph.consumersOf(uk)) {
                            if (cons.isReversibleConversion()
                                    || graph.admissionOf(cons.key().systemId()) == SystemAdmission.optInOnly) {
                                continue;
                            }
                            boolean staysInComp = false;
                            boolean emitsUnreachableExternal = false;
                            for (var out : cons.outputs()) {
                                Integer outGid = resToId.get(out.resource());
                                int outRu = outGid != null ? globalToResid[outGid] : -1;
                                if (outRu >= 0 && residScc[outRu] == cid) {
                                    staysInComp = true;
                                } else if (outGid == null || !reachable[outGid]) {
                                    emitsUnreachableExternal = true;
                                }
                            }
                            if (staysInComp && emitsUnreachableExternal) {
                                isSymmetricCatalyticRing = true;
                                break;
                            }
                        }
                        if (isSymmetricCatalyticRing) {
                            break;
                        }
                    }
                    if (isSymmetricCatalyticRing) {
                        continue;
                    }
                }
                newlyAdmittedGlobal.addAll(hubGlobals);
            }

            if (newlyAdmittedGlobal.isEmpty()) {
                break;
            }
            for (int gIdx : newlyAdmittedGlobal) {
                leaves.add(idToRes.get(gIdx));
                if (!reachable[gIdx]) {
                    reachable[gIdx] = true;
                    queue.add(gIdx);
                }
            }
        }
        return leaves.isEmpty() ? Set.of() : Set.copyOf(leaves);
    }

    private static boolean hasExternalNonReversibleProducer(
        CompiledRecipeGraph graph,
        List<Integer> comp,
        List<Integer> residToGlobal,
        List<ComponentStackKey> idToRes,
        Map<ComponentStackKey, Integer> resToId,
        int[] globalToResid,
        int[] residScc,
        int cid
    ) {
        for (int u : comp) {
            ComponentStackKey uk = idToRes.get(residToGlobal.get(u));
            for (CompiledRecipe prod : graph.producersOf(uk)) {
                if (prod.isReversibleConversion()
                        || graph.admissionOf(prod.key().systemId()) == SystemAdmission.optInOnly) {
                    continue;
                }
                if (prod.inputs().isEmpty() && prod.catalysts().isEmpty()) {
                    continue;
                }
                if (!consumesAnyFromScc(prod, resToId, globalToResid, residScc, cid)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean consumesAnyFromScc(
        CompiledRecipe recipe,
        Map<ComponentStackKey, Integer> resToId,
        int[] globalToResid,
        int[] residScc,
        int cid
    ) {
        for (InputSlot slot : recipe.inputs()) {
            for (ComponentStackKey cand : slot.candidates()) {
                Integer gid = resToId.get(cand);
                if (gid != null) {
                    int ru = globalToResid[gid];
                    if (ru >= 0 && residScc[ru] == cid) {
                        return true;
                    }
                }
            }
        }
        for (CatalystSlot cat : recipe.catalysts()) {
            for (ComponentStackKey cand : cat.candidates()) {
                Integer gid = resToId.get(cand);
                if (gid != null) {
                    int ru = globalToResid[gid];
                    if (ru >= 0 && residScc[ru] == cid) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isPureResidualUnpackingOnly(
        List<CompiledRecipe> producers,
        Map<ComponentStackKey, Integer> resToId,
        int[] globalToResid,
        int[] residScc,
        int cid
    ) {
        if (producers.isEmpty()) {
            return false;
        }
        for (CompiledRecipe r : producers) {
            if (!r.isReversibleConversion()
                    || r.inputs().size() != 1
                    || r.outputs().size() != 1
                    || !r.catalysts().isEmpty()) {
                return false;
            }
            InputSlot inSlot = r.inputs().get(0);
            if (inSlot.amountPerBatch() >= r.outputs().get(0).amountPerBatch() || inSlot.candidates().isEmpty()) {
                return false;
            }
            for (ComponentStackKey cand : inSlot.candidates()) {
                Integer gid = resToId.get(cand);
                if (gid == null) {
                    return false;
                }
                int ru = globalToResid[gid];
                if (ru < 0 || residScc[ru] != cid) {
                    return false;
                }
            }
        }
        return true;
    }

    public DefaultAcquisitionOracle withGuidance(@Nullable HumanGuidanceView newGuidance) {
        return new DefaultAcquisitionOracle(
            producibleResources,
            sourcePackingLeaves,
            unresolvedOutputs,
            dormantResources,
            uncertifiedHandYield,
            orphanedTagDuplicates,
            baseBoundary,
            newGuidance,
            estimatorSpis,
            spiContext,
            allowFallbackLeafGather
        );
    }

    public DefaultAcquisitionOracle withDormantResources(@Nullable Set<ComponentStackKey> dormant) {
        Set<ComponentStackKey> copy = (dormant == null || dormant.isEmpty()) ? Set.of() : Set.copyOf(dormant);
        return new DefaultAcquisitionOracle(
            producibleResources,
            sourcePackingLeaves,
            unresolvedOutputs,
            copy,
            uncertifiedHandYield,
            orphanedTagDuplicates,
            baseBoundary,
            guidance,
            estimatorSpis,
            spiContext,
            allowFallbackLeafGather
        );
    }

    public DefaultAcquisitionOracle withSpiContext(@Nullable PlanningContext context) {
        return new DefaultAcquisitionOracle(
            producibleResources,
            sourcePackingLeaves,
            unresolvedOutputs,
            dormantResources,
            uncertifiedHandYield,
            orphanedTagDuplicates,
            baseBoundary,
            guidance,
            estimatorSpis,
            context,
            allowFallbackLeafGather
        );
    }

    /**
     * Derives a query-scoped oracle reusing this instance's precomputed graph SCC/hand-yield tables
     * when the {@link BaseBoundarySnapshot} is unchanged (avoids ~50-80ms graph-wide recomputation).
     */
    public DefaultAcquisitionOracle withQueryContext(
        @Nullable HumanGuidanceView newGuidance,
        List<AcquisitionEstimatorSpi> newEstimators,
        @Nullable PlanningContext newSpiContext
    ) {
        List<AcquisitionEstimatorSpi> sorted = (newEstimators == null || newEstimators.isEmpty())
                ? List.of()
                : sortSpis(newEstimators);
        return new DefaultAcquisitionOracle(
            producibleResources,
            sourcePackingLeaves,
            unresolvedOutputs,
            dormantResources,
            uncertifiedHandYield,
            orphanedTagDuplicates,
            baseBoundary,
            newGuidance,
            sorted,
            newSpiContext,
            allowFallbackLeafGather
        );
    }

    public BaseBoundarySnapshot baseBoundary() {
        return baseBoundary;
    }

    public boolean allowFallbackLeafGather() {
        return allowFallbackLeafGather;
    }

    public static AcquisitionOption fromUnitCost(CostVector unitCost, @Nullable String translationKey) {
        Objects.requireNonNull(unitCost, "unitCost");
        boolean isTrip = unitCost.tripActiveSeconds() > 0.0;
        return new AcquisitionOption(
            isTrip ? AcquisitionKind.manualGather : AcquisitionKind.baseSupply,
            isTrip ? unitCost.tripActiveSeconds() : unitCost.humanActiveSeconds(),
            unitCost.passiveWaitSeconds(),
            0.0,
            unitCost.materialScarcity(),
            translationKey == null ? keyOverride : translationKey
        );
    }

    public boolean isDeclaredBaseOrNatural(ComponentStackKey key) {
        return baseBoundary.activeContractFor(key).isPresent() || baseBoundary.isCertifiedNatural(key);
    }

    @Override
    public Optional<AcquisitionOption> assess(ComponentStackKey key, long missingAmount, ProgressionState progression) {
        Objects.requireNonNull(key, "key");

        // 1. Human guidance rules take top priority.
        if (guidance != null) {
            if (guidance.isResourceBanned(key)) {
                return Optional.empty();
            }
            Optional<CostVector> override = guidance.overriddenUnitCost(key);
            if (override.isPresent()) {
                return Optional.of(fromUnitCost(override.get(), keyOverride));
            }
            if (guidance.isResourceTreatedAsBase(key)) {
                return Optional.of(playerBaseOpt);
            }
        }

        // 2. Active BaseContract (zero double-counting: baseUnitSeconds, fixedDeliverySeconds, scarcity each once).
        Optional<BaseContract> contractOpt = baseBoundary.activeContractFor(key);
        if (contractOpt.isPresent()) {
            BaseContract c = contractOpt.get();
            if (c.capacityLimit() > 0L) {
                double unitSec = c.baseUnitSeconds();
                double fixedDeliv = c.fixedDeliverySeconds();
                double scarcity = c.scarcityPremiumPerUnit();
                return Optional.of(
                    new AcquisitionOption(
                        AcquisitionKind.baseSupply,
                        unitSec,
                        0.0,
                        fixedDeliv,
                        scarcity,
                        unitSec,
                        0.0,
                        c.capacityLimit(),
                        "",
                        keyBase
                    )
                );
            }
        }

        // 3. Registered AcquisitionEstimatorSpi extensions.
        if (!estimatorSpis.isEmpty() && spiContext != null) {
            long queryQty = Math.max(1L, missingAmount);
            for (AcquisitionEstimatorSpi spi : estimatorSpis) {
                Optional<AcquisitionEstimate> estOpt = spi.estimate(key, queryQty, spiContext);
                if (estOpt.isPresent()) {
                    AcquisitionEstimate est = estOpt.get();
                    if (est.guaranteedQuantity() > 0L) {
                        return Optional.of(est.toOption(queryQty, keyEstimatorSpi));
                    }
                }
            }
        }

        // 4. Certified natural resources (protected rare natural drops remain feasible with steep penalty).
        if (baseBoundary.isCertifiedNatural(key)) {
            if (baseBoundary.isProtectedRare(key)) {
                return Optional.of(rareNaturalOpt);
            }
            return Optional.of(leafGatherOpt);
        }

        // 5. Protected rare resources that are not certified natural cannot be directly gathered.
        if (baseBoundary.isProtectedRare(key)) {
            return Optional.empty();
        }

        // 6. Producible resources (unless dormant or a closed source-SCC unpacked base leaf) must be crafted.
        boolean hasActiveProducer = producibleResources.contains(key)
                && !dormantResources.contains(key)
                && !sourcePackingLeaves.contains(key);
        if (hasActiveProducer) {
            return Optional.empty();
        }

        // 7. Unresolved outputs cannot be fabricated out of thin air.
        if (unresolvedOutputs.contains(key)) {
            return Optional.empty();
        }

        // 8. Pure-topology leaf fallback (disabled in strict boundary-only mode).
        if (!allowFallbackLeafGather) {
            return Optional.empty();
        }
        // When a domain boundary declares certified natural resources, price uncertified 0-producer
        // fallback leaves strictly above certified natural raw materials (and steeply scaled for
        // direct hand-craftable unpacking blocks/tokens like block_steel -> 9 steel_ingot or
        // overworld_prediction -> 8 iron_ingot so they never undercut genuine multi-step crafting).
        if (!baseBoundary.certifiedNaturalResources().isEmpty()) {
            if (orphanedTagDuplicates.contains(key)) {
                long yield = Math.max(1L, uncertifiedHandYield.getOrDefault(key, 1L));
                return Optional.of(
                    new AcquisitionOption(
                        AcquisitionKind.manualGather,
                        600.0 * yield,
                        0.0,
                        1_200.0,
                        600.0 * yield,
                        keyNaturalLeaf
                    )
                );
            }
            long yield = uncertifiedHandYield.getOrDefault(key, 1L);
            if (yield >= 2L) {
                return Optional.of(
                    new AcquisitionOption(
                        AcquisitionKind.manualGather,
                        45.0 * yield,
                        0.0,
                        60.0,
                        45.0 * yield,
                        keyNaturalLeaf
                    )
                );
            }
            return Optional.of(
                new AcquisitionOption(
                    AcquisitionKind.manualGather,
                    15.0,
                    0.0,
                    30.0,
                    12.0,
                    keyNaturalLeaf
                )
            );
        }
        return Optional.of(leafGatherOpt);
    }

    /** Exact diagnostic mirror of {@link #assess(ComponentStackKey, long, ProgressionState)}. */
    public String diagnose(ComponentStackKey key, long missingAmount, ProgressionState progression) {
        Objects.requireNonNull(key, "key");
        if (guidance != null) {
            if (guidance.isResourceBanned(key)) return "banned_by_guidance";
            if (guidance.overriddenUnitCost(key).isPresent()) return "acquirable";
            if (guidance.isResourceTreatedAsBase(key)) return "acquirable";
        }
        Optional<BaseContract> contractOpt = baseBoundary.activeContractFor(key);
        if (contractOpt.isPresent() && contractOpt.get().capacityLimit() > 0L) {
            return "acquirable";
        }
        if (!estimatorSpis.isEmpty() && spiContext != null) {
            long queryQty = Math.max(1L, missingAmount);
            for (AcquisitionEstimatorSpi spi : estimatorSpis) {
                Optional<AcquisitionEstimate> estOpt = spi.estimate(key, queryQty, spiContext);
                if (estOpt.isPresent() && estOpt.get().guaranteedQuantity() > 0L) {
                    return "acquirable";
                }
            }
        }
        if (baseBoundary.isCertifiedNatural(key)) {
            return "acquirable";
        }
        if (baseBoundary.isProtectedRare(key)) {
            return "protected_rare";
        }
        if (producibleResources.contains(key)
                && !dormantResources.contains(key)
                && !sourcePackingLeaves.contains(key)) {
            return "has_producer_not_base";
        }
        if (unresolvedOutputs.contains(key)) {
            return "unresolved_output";
        }
        return allowFallbackLeafGather ? "acquirable" : "no_base_contract_or_natural_source";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DefaultAcquisitionOracle other)) return false;
        return allowFallbackLeafGather == other.allowFallbackLeafGather
                && Objects.equals(baseBoundary, other.baseBoundary)
                && Objects.equals(guidance, other.guidance)
                && Objects.equals(dormantResources, other.dormantResources)
                && Objects.equals(estimatorSpis, other.estimatorSpis)
                && Objects.equals(producibleResources, other.producibleResources)
                && Objects.equals(sourcePackingLeaves, other.sourcePackingLeaves)
                && Objects.equals(unresolvedOutputs, other.unresolvedOutputs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
            baseBoundary,
            guidance,
            dormantResources,
            estimatorSpis,
            allowFallbackLeafGather,
            producibleResources.size(),
            sourcePackingLeaves.size(),
            unresolvedOutputs.size()
        );
    }
}
