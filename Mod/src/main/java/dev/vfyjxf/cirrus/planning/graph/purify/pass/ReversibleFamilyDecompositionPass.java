package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipePlacement;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P4 (Upgraded R4): Decomposes dense reversible cycles purely from topology:
 * <ol>
 *     <li><b>Variant / Recoloring / Chiseling Star Decomposition</b>: collapses both direct 1:1
 *         mutual-conversion cliques ({@code rechiseled}, {@code chipped}, {@code stoneforming})
 *         and tag-pool self-producing recolor/dye families ({@code tag(T) [+ modifier] -> m in T})
 *         from {@code O(K^2)} cliques into {@code O(K)} height-1 star DAGs rooted at a canonical
 *         base {@code b_F} (with highest external non-variant producer count).</li>
 *     <li><b>Packing / Compression Tree Decomposition</b>: clusters conserved reversible pairs
 *         ({@code a*X -> b*Y} &amp; {@code c*Y -> d*X} with {@code a*c == b*d}, including cross-system
 *         pairs) into {@link PackingFamily} components, selects canonical anchor {@code u*}, keeps
 *         BFS outward tree edges in {@code MAIN} (preserving {@code anvil} / {@code iron_block} /
 *         compressed chain reachability with zero cycles), and moves inward edges to
 *         {@link RecipePlacement#PACKING_STOCK_OVERLAY}.</li>
 * </ol>
 */
public final class ReversibleFamilyDecompositionPass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/reversible_family_decomposition");

    public static final Namespace reasonVariantClique = CirrusNamespaces.ofMod("purify/variant_clique_star");
    public static final Namespace reasonVariantTagFamily = CirrusNamespaces.ofMod("purify/variant_tag_star");
    public static final Namespace reasonPackingInward = CirrusNamespaces.ofMod("purify/packing_inward_stock_overlay");

    @Override
    public Namespace id() {
        return passId;
    }

    @Override
    public PurificationPhase phase() {
        return PurificationPhase.decompose;
    }

    @Override
    public int defaultOrder() {
        return 40;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int minClique = config.variantCliqueMinMembers();
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        int variantTagFamilies = 0;
        int variantCliqueFamilies = 0;
        int variantMoved = 0;
        int packingFamiliesCreated = 0;
        int packingInwardMoved = 0;
        int packingOutwardKept = 0;

        // Part A1: Tag-pool self-producing variant/recoloring families:
        // Recipe has 1 multi-candidate pool T (|T| >= minClique) + optional modifier inputs -> deterministic output m in T with out_amt == pool_amt.
        Map<TagPoolFamilyKey, List<TagVariantCandidate>> tagFamilyCandidates = new HashMap<>();
        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.outputs().size() != 1) {
                continue;
            }
            OutputSlot out = r.outputs().get(0);
            if (!out.isDeterministic()) {
                continue;
            }
            int targetRes = out.resourceId();
            List<ConsumedInputSlot> inputs = r.consumedInputs();
            if (inputs.isEmpty() || inputs.size() > 3) {
                continue;
            }
            int poolSlotIdx = -1;
            for (int i = 0; i < inputs.size(); i++) {
                ConsumedInputSlot in = inputs.get(i);
                if (in.candidateResourceIds().length >= minClique
                        && in.amount() == out.amount()
                        && Arrays.binarySearch(in.candidateResourceIds(), targetRes) >= 0) {
                    if (poolSlotIdx >= 0) {
                        poolSlotIdx = -2;
                        break;
                    }
                    poolSlotIdx = i;
                }
            }
            if (poolSlotIdx < 0) {
                continue;
            }
            ConsumedInputSlot poolSlot = inputs.get(poolSlotIdx);
            TagPoolFamilyKey key = new TagPoolFamilyKey(
                r.systemId(),
                Arrays.hashCode(poolSlot.candidateResourceIds()),
                poolSlot.candidateResourceIds()
            );
            tagFamilyCandidates.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(new TagVariantCandidate(r, poolSlotIdx, targetRes, out.amount()));
        }

        int nextVariantFamilyId = 0;
        for (Map.Entry<TagPoolFamilyKey, List<TagVariantCandidate>> entry : tagFamilyCandidates.entrySet()) {
            List<TagVariantCandidate> list = entry.getValue();
            IntOpenHashSet producedTargets = new IntOpenHashSet(list.size() * 2);
            for (TagVariantCandidate cand : list) {
                producedTargets.add(cand.targetRes);
            }
            if (producedTargets.size() < minClique) {
                continue;
            }

            IntOpenHashSet familyRecipeIds = new IntOpenHashSet(list.size() * 2);
            Int2IntOpenHashMap internalProdCounts = new Int2IntOpenHashMap(list.size() * 2);
            for (TagVariantCandidate cand : list) {
                familyRecipeIds.add(cand.recipe.id());
                internalProdCounts.addTo(cand.targetRes, 1);
            }
            int[] members = entry.getKey().poolIds.clone();
            int canonicalBase = chooseCanonicalBase(graph, members, internalProdCounts);

            Map<Integer, VariantStarEdge> primaryStarEdges = new LinkedHashMap<>();
            List<VariantStarEdge> allStarEdges = new ArrayList<>(list.size());
            List<VariantStarEdge> baseTargetEdges = new ArrayList<>(2);
            List<RawRecipe> originalSnaps = new ArrayList<>(list.size());
            for (TagVariantCandidate cand : list) {
                WorkingRecipe r = cand.recipe;
                originalSnaps.add(r.toCurrentSnapshot());
                List<ConsumedInputSlot> modifiers = new ArrayList<>(Math.max(0, r.consumedInputs().size() - 1));
                for (int i = 0; i < r.consumedInputs().size(); i++) {
                    if (i != cand.poolSlotIdx) {
                        modifiers.add(r.consumedInputs().get(i));
                    }
                }
                RecipeBranch branch = RecipeBranch.fromWorking(r);
                List<VariantStarEdge> targetBucket = cand.targetRes == canonicalBase ? baseTargetEdges : allStarEdges;
                int matchIdx = -1;
                for (int ei = 0; ei < targetBucket.size(); ei++) {
                    VariantStarEdge existing = targetBucket.get(ei);
                    if (existing.targetResourceId() == cand.targetRes
                            && existing.baseAmount() == cand.amount
                            && existing.outputAmount() == cand.amount
                            && modifiersEqual(existing.modifierInputs(), modifiers)) {
                        matchIdx = ei;
                        break;
                    }
                }
                if (matchIdx >= 0) {
                    VariantStarEdge existing = targetBucket.get(matchIdx);
                    List<RecipeBranch> merged = new ArrayList<>(existing.branches().size() + 1);
                    merged.addAll(existing.branches());
                    merged.add(branch);
                    VariantStarEdge updated = new VariantStarEdge(
                        existing.targetResourceId(),
                        existing.canonicalBaseResourceId(),
                        existing.baseAmount(),
                        existing.outputAmount(),
                        existing.modifierInputs(),
                        merged
                    );
                    targetBucket.set(matchIdx, updated);
                    if (cand.targetRes != canonicalBase && primaryStarEdges.get(cand.targetRes) == existing) {
                        primaryStarEdges.put(cand.targetRes, updated);
                    }
                } else {
                    VariantStarEdge created = new VariantStarEdge(
                        cand.targetRes,
                        canonicalBase,
                        cand.amount,
                        cand.amount,
                        modifiers,
                        List.of(branch)
                    );
                    targetBucket.add(created);
                    if (cand.targetRes != canonicalBase) {
                        primaryStarEdges.putIfAbsent(cand.targetRes, created);
                    }
                }
                graph.moveToPlacement(r, RecipePlacement.variantFamily, reasonVariantTagFamily);
                variantMoved++;
                MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
            }

            graph.addVariantFamily(
                new VariantFamily(
                    nextVariantFamilyId++,
                    entry.getKey().systemId,
                    canonicalBase,
                    members,
                    primaryStarEdges,
                    allStarEdges,
                    baseTargetEdges,
                    originalSnaps
                )
            );
            variantTagFamilies++;
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, entry.getKey().systemId, sampleLimit);
        }

        // Part A2 & B: Collect all remaining SISO deterministic recipes a*X -> b*Y (X != Y),
        // plus small multi-candidate tag packing/decompression edges (2..4 candidates, a != b) for Part B.
        List<DirectEdge> directEdges = new ArrayList<>();
        Map<OrderedPair, List<DirectEdge>> oneToOneEdgesByPair = new HashMap<>();
        Map<OrderedPair, List<DirectEdge>> packingEdgesByPair = new HashMap<>();
        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain()) {
                continue;
            }
            if (r.consumedInputs().size() != 1 || r.outputs().size() != 1) {
                continue;
            }
            ConsumedInputSlot in = r.consumedInputs().get(0);
            OutputSlot out = r.outputs().get(0);
            if (!out.isDeterministic()) {
                continue;
            }
            int[] cands = in.candidateResourceIds();
            int to = out.resourceId();
            if (cands.length == 1) {
                int from = cands[0];
                if (from == to) {
                    continue;
                }
                DirectEdge edge = new DirectEdge(r, from, in.amount(), to, out.amount());
                directEdges.add(edge);
                OrderedPair pair = new OrderedPair(from, to);
                oneToOneEdgesByPair.computeIfAbsent(pair, k -> new ArrayList<>(2)).add(edge);
                // Packing and small reversible pairs require the same content type, never cross-type
                // phase conversions (e.g. fluid<->chemical condensentrating).
                if (graph.resourceOf(from).contentTypeId().equals(graph.resourceOf(to).contentTypeId())) {
                    packingEdgesByPair.computeIfAbsent(pair, k -> new ArrayList<>(2)).add(edge);
                }
            } else if (cands.length >= 2 && cands.length <= 4 && in.amount() != out.amount()) {
                Namespace toType = graph.resourceOf(to).contentTypeId();
                for (int from : cands) {
                    if (from == to || !graph.resourceOf(from).contentTypeId().equals(toType)) {
                        continue;
                    }
                    DirectEdge edge = new DirectEdge(r, from, in.amount(), to, out.amount());
                    packingEdgesByPair.computeIfAbsent(new OrderedPair(from, to), k -> new ArrayList<>(2)).add(edge);
                }
            }
        }

        // Find all symmetric conserved 1:1 edges (for direct variant cliques) vs general reversible packing pairs.
        Int2ObjectOpenHashMap<IntOpenHashSet> oneToOneAdj = new Int2ObjectOpenHashMap<>();
        for (Map.Entry<OrderedPair, List<DirectEdge>> entry : oneToOneEdgesByPair.entrySet()) {
            OrderedPair pair = entry.getKey();
            int u = pair.from;
            int v = pair.to;
            if (u >= v) {
                continue;
            }
            List<DirectEdge> revList = oneToOneEdgesByPair.get(new OrderedPair(v, u));
            if (revList == null || revList.isEmpty()) {
                continue;
            }
            boolean hasOneToOne = false;
            outer : for (DirectEdge fe : entry.getValue()) {
                if (fe.fromAmt != fe.toAmt) {
                    continue;
                }
                for (DirectEdge re : revList) {
                    if (re.fromAmt == re.toAmt) {
                        hasOneToOne = true;
                        break outer;
                    }
                }
            }
            if (hasOneToOne) {
                oneToOneAdj.computeIfAbsent(u, k -> new IntOpenHashSet()).add(v);
                oneToOneAdj.computeIfAbsent(v, k -> new IntOpenHashSet()).add(u);
            }
        }

        List<SymmetricPair> packingPairs = new ArrayList<>();
        Set<OrderedPair> visitedUnordered = new HashSet<>();

        for (Map.Entry<OrderedPair, List<DirectEdge>> entry : packingEdgesByPair.entrySet()) {
            OrderedPair pair = entry.getKey();
            int u = pair.from;
            int v = pair.to;
            if (u >= v) {
                continue;
            }
            List<DirectEdge> revList = packingEdgesByPair.get(new OrderedPair(v, u));
            if (revList == null || revList.isEmpty()) {
                continue;
            }
            List<DirectEdge> fwdList = entry.getValue();
            List<DirectEdge> matchedConservedFwd = new ArrayList<>();
            List<DirectEdge> matchedConservedRev = new ArrayList<>();

            for (DirectEdge fe : fwdList) {
                boolean feMatched = false;
                for (DirectEdge re : revList) {
                    if (isConservedRatio(fe.fromAmt, fe.toAmt, re.fromAmt, re.toAmt)) {
                        feMatched = true;
                        matchedConservedRev.add(re);
                    }
                }
                if (feMatched) {
                    matchedConservedFwd.add(fe);
                }
            }
            if (!matchedConservedFwd.isEmpty() && !matchedConservedRev.isEmpty() && visitedUnordered.add(pair)) {
                packingPairs.add(new SymmetricPair(u, v, dedupEdges(matchedConservedFwd), dedupEdges(matchedConservedRev)));
            }
        }

        // Part A2: Extract connected components of direct 1:1 mutual-conversion cliques with size >= minClique.
        IntOpenHashSet claimedByClique = new IntOpenHashSet();
        IntOpenHashSet visitedClique = new IntOpenHashSet();
        var adjIt = oneToOneAdj.int2ObjectEntrySet().fastIterator();
        while (adjIt.hasNext()) {
            int seed = adjIt.next().getIntKey();
            if (!visitedClique.add(seed)) {
                continue;
            }
            IntArrayList comp = new IntArrayList();
            ArrayDeque<Integer> q = new ArrayDeque<>();
            q.add(seed);
            while (!q.isEmpty()) {
                int cur = q.poll();
                comp.add(cur);
                IntOpenHashSet nbrs = oneToOneAdj.get(cur);
                if (nbrs != null) {
                    var nit = nbrs.iterator();
                    while (nit.hasNext()) {
                        int nxt = nit.nextInt();
                        if (visitedClique.add(nxt)) {
                            q.add(nxt);
                        }
                    }
                }
            }
            if (comp.size() < minClique) {
                continue;
            }
            // Verify true bidirectional clique K_n: EVERY member must have direct symmetric 1:1 edges to
            // EVERY other member in compSet, so star decomposition never fabricates nonexistent 1-hop edges.
            IntOpenHashSet compSet = new IntOpenHashSet(comp.size() * 2);
            for (int i = 0; i < comp.size(); i++) {
                compSet.add(comp.getInt(i));
            }
            boolean isTrueClique = true;
            int requiredNbrs = comp.size() - 1;
            for (int i = 0; i < comp.size(); i++) {
                int node = comp.getInt(i);
                IntOpenHashSet nbrs = oneToOneAdj.get(node);
                if (nbrs == null || nbrs.size() < requiredNbrs) {
                    isTrueClique = false;
                    break;
                }
                int inCompNbrs = 0;
                var nit = nbrs.iterator();
                while (nit.hasNext()) {
                    if (compSet.contains(nit.nextInt())) {
                        inCompNbrs++;
                    }
                }
                if (inCompNbrs < requiredNbrs) {
                    isTrueClique = false;
                    break;
                }
            }
            if (!isTrueClique) {
                continue;
            }

            // Collect all internal 1:1 recipes between members of compSet.
            List<DirectEdge> internalEdges = new ArrayList<>();
            Int2IntOpenHashMap internalProdCounts = new Int2IntOpenHashMap(comp.size() * 2);
            for (DirectEdge e : directEdges) {
                if (e.recipe.isInMain()
                        && e.fromAmt == e.toAmt
                        && compSet.contains(e.from)
                        && compSet.contains(e.to)) {
                    internalEdges.add(e);
                    internalProdCounts.addTo(e.to, 1);
                }
            }
            if (internalEdges.isEmpty()) {
                continue;
            }

            int[] members = comp.toIntArray();
            Arrays.sort(members);
            int canonicalBase = chooseCanonicalBase(graph, members, internalProdCounts);
            Namespace primarySystem = internalEdges.get(0).recipe.systemId();

            // Verify every non-base member has at least one genuine direct edge from canonicalBase,
            // and never fabricate a fallback branch.
            Map<Integer, Map<Long, List<RecipeBranch>>> directFromBaseByTargetAndAmt = new LinkedHashMap<>();
            for (DirectEdge e : internalEdges) {
                if (e.from == canonicalBase && e.to != canonicalBase) {
                    directFromBaseByTargetAndAmt
                            .computeIfAbsent(e.to, k -> new LinkedHashMap<>(2))
                            .computeIfAbsent(e.fromAmt, k -> new ArrayList<>(2))
                            .add(RecipeBranch.fromWorking(e.recipe));
                }
            }
            boolean allMembersDirectlyCovered = true;
            for (int member : members) {
                if (member != canonicalBase && !directFromBaseByTargetAndAmt.containsKey(member)) {
                    allMembersDirectlyCovered = false;
                    break;
                }
            }
            if (!allMembersDirectlyCovered) {
                continue;
            }

            List<RawRecipe> originalSnaps = new ArrayList<>(internalEdges.size());
            for (DirectEdge e : internalEdges) {
                originalSnaps.add(e.recipe.toCurrentSnapshot());
                graph.moveToPlacement(e.recipe, RecipePlacement.variantFamily, reasonVariantClique);
                variantMoved++;
                MutableRecipeGraph.addBoundedSample(samples, e.recipe.key(), sampleLimit);
            }

            Map<Integer, VariantStarEdge> primaryStarEdges = new LinkedHashMap<>();
            List<VariantStarEdge> allStarEdges = new ArrayList<>(members.length);
            for (int member : members) {
                if (member == canonicalBase) {
                    continue;
                }
                Map<Long, List<RecipeBranch>> byAmt = directFromBaseByTargetAndAmt.get(member);
                if (byAmt == null) {
                    continue;
                }
                for (Map.Entry<Long, List<RecipeBranch>> ae : byAmt.entrySet()) {
                    long amt = ae.getKey();
                    VariantStarEdge edge = new VariantStarEdge(
                        member,
                        canonicalBase,
                        amt,
                        amt,
                        List.of(),
                        ae.getValue()
                    );
                    allStarEdges.add(edge);
                    primaryStarEdges.putIfAbsent(member, edge);
                }
                claimedByClique.add(member);
            }
            claimedByClique.add(canonicalBase);

            graph.addVariantFamily(
                new VariantFamily(
                    nextVariantFamilyId++,
                    primarySystem,
                    canonicalBase,
                    members,
                    primaryStarEdges,
                    allStarEdges,
                    List.of(),
                    originalSnaps
                )
            );
            variantCliqueFamilies++;
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, primarySystem, sampleLimit);
        }

        // Part B: Packing / compression / reversible pair tree decomposition on remaining MAIN pairs.
        Int2ObjectOpenHashMap<List<SymmetricPair>> packingAdj = new Int2ObjectOpenHashMap<>();
        List<SymmetricPair> activePairs = new ArrayList<>();
        for (SymmetricPair sp : packingPairs) {
            if (claimedByClique.contains(sp.u) && claimedByClique.contains(sp.v)) {
                continue;
            }
            List<DirectEdge> aliveFwd = filterInMain(sp.uToV);
            List<DirectEdge> aliveRev = filterInMain(sp.vToU);
            if (aliveFwd.isEmpty() || aliveRev.isEmpty()) {
                continue;
            }
            SymmetricPair alive = new SymmetricPair(sp.u, sp.v, aliveFwd, aliveRev);
            activePairs.add(alive);
            packingAdj.computeIfAbsent(sp.u, k -> new ArrayList<>(2)).add(alive);
            packingAdj.computeIfAbsent(sp.v, k -> new ArrayList<>(2)).add(alive);
        }

        IntOpenHashSet visitedPack = new IntOpenHashSet();
        int nextPackingFamilyId = 0;

        for (SymmetricPair seedPair : activePairs) {
            if (!visitedPack.add(seedPair.u)) {
                continue;
            }
            IntArrayList compNodes = new IntArrayList();
            List<SymmetricPair> compPairs = new ArrayList<>();
            ReferenceOpenHashSet<SymmetricPair> seenPairs = new ReferenceOpenHashSet<>();
            ArrayDeque<Integer> q = new ArrayDeque<>();
            q.add(seedPair.u);

            while (!q.isEmpty()) {
                int cur = q.poll();
                compNodes.add(cur);
                List<SymmetricPair> incident = packingAdj.get(cur);
                if (incident != null) {
                    for (SymmetricPair sp : incident) {
                        if (seenPairs.add(sp)) {
                            compPairs.add(sp);
                        }
                        int other = sp.u == cur ? sp.v : sp.u;
                        if (visitedPack.add(other)) {
                            q.add(other);
                        }
                    }
                }
            }

            Int2IntOpenHashMap internalProdCounts = new Int2IntOpenHashMap(compNodes.size() * 2);
            for (SymmetricPair sp : compPairs) {
                for (DirectEdge e : sp.uToV) internalProdCounts.addTo(e.to, 1);
                for (DirectEdge e : sp.vToU) internalProdCounts.addTo(e.to, 1);
            }

            int[] members = compNodes.toIntArray();
            Arrays.sort(members);
            int anchor = choosePackingAnchor(graph, members, internalProdCounts, compPairs);

            // Compute BFS depths from anchor to orient outward tree edges (kept in MAIN) vs inward edges (STOCK_OVERLAY).
            Int2IntOpenHashMap depth = new Int2IntOpenHashMap(members.length * 2);
            depth.defaultReturnValue(-1);
            depth.put(anchor, 0);
            ArrayDeque<Integer> bfs = new ArrayDeque<>();
            bfs.add(anchor);
            while (!bfs.isEmpty()) {
                int cur = bfs.poll();
                int d = depth.get(cur);
                List<SymmetricPair> incident = packingAdj.get(cur);
                if (incident != null) {
                    for (SymmetricPair sp : incident) {
                        int nxt = sp.u == cur ? sp.v : sp.u;
                        if (depth.get(nxt) < 0) {
                            depth.put(nxt, d + 1);
                            bfs.add(nxt);
                        }
                    }
                }
            }

            List<PackingEdge> outwardEdges = new ArrayList<>();
            List<PackingEdge> inwardEdges = new ArrayList<>();
            IntOpenHashSet outwardRecipeIds = new IntOpenHashSet();
            for (SymmetricPair sp : compPairs) {
                int du = depth.get(sp.u);
                int dv = depth.get(sp.v);
                if (du >= 0 && dv > du) {
                    for (DirectEdge e : sp.uToV) outwardRecipeIds.add(e.recipe.id());
                }
                if (dv >= 0 && du > dv) {
                    for (DirectEdge e : sp.vToU) outwardRecipeIds.add(e.recipe.id());
                }
            }

            for (SymmetricPair sp : compPairs) {
                int du = depth.get(sp.u);
                int dv = depth.get(sp.v);
                orientPackingDirections(
                    graph,
                    sp.uToV,
                    du,
                    dv,
                    outwardRecipeIds,
                    outwardEdges,
                    inwardEdges,
                    samples,
                    sampleSystems,
                    sampleLimit
                );
                orientPackingDirections(
                    graph,
                    sp.vToU,
                    dv,
                    du,
                    outwardRecipeIds,
                    outwardEdges,
                    inwardEdges,
                    samples,
                    sampleSystems,
                    sampleLimit
                );
            }

            packingOutwardKept += outwardEdges.size();
            packingInwardMoved += inwardEdges.size();
            graph.addPackingFamily(
                new PackingFamily(nextPackingFamilyId++, anchor, members, outwardEdges, inwardEdges)
            );
            packingFamiliesCreated++;
        }

        int totalMoved = variantMoved + packingInwardMoved;
        int totalGroups = variantTagFamilies + variantCliqueFamilies + packingFamiliesCreated;
        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("variantTagFamilies", variantTagFamilies);
        counters.put("variantCliqueFamilies", variantCliqueFamilies);
        counters.put("variantRecipesMoved", variantMoved);
        counters.put("packingFamilies", packingFamiliesCreated);
        counters.put("packingOutwardKeptInMain", packingOutwardKept);
        counters.put("packingInwardStockOverlay", packingInwardMoved);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            variantMoved + packingOutwardKept + packingInwardMoved,
            0,
            totalMoved,
            totalGroups,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static void orientPackingDirections(
        MutableRecipeGraph graph,
        List<DirectEdge> edges,
        int fromDepth,
        int toDepth,
        IntOpenHashSet outwardRecipeIds,
        List<PackingEdge> outwardSink,
        List<PackingEdge> inwardSink,
        List<CompiledRecipeKey> samples,
        Set<Namespace> sampleSystems,
        int sampleLimit
    ) {
        boolean keepInMain = fromDepth >= 0 && toDepth > fromDepth;
        for (DirectEdge e : edges) {
            PackingEdge pe = new PackingEdge(e.from, e.fromAmt, e.to, e.toAmt, e.recipe.toCurrentSnapshot());
            if (keepInMain) {
                outwardSink.add(pe);
            } else if (!outwardRecipeIds.contains(e.recipe.id())) {
                if (e.recipe.isInMain()) {
                    graph.moveToPlacement(e.recipe, RecipePlacement.packingStockOverlay, reasonPackingInward);
                    MutableRecipeGraph.addBoundedSample(samples, e.recipe.key(), sampleLimit);
                    MutableRecipeGraph.addBoundedSystemSample(sampleSystems, e.recipe.systemId(), sampleLimit);
                }
                inwardSink.add(pe);
            }
        }
    }

    private static boolean modifiersEqual(List<ConsumedInputSlot> a, List<ConsumedInputSlot> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            ConsumedInputSlot sa = a.get(i);
            ConsumedInputSlot sb = b.get(i);
            if (sa.amount() != sb.amount()
                    || sa.matchMode() != sb.matchMode()
                    || !sa.tag().equals(sb.tag())
                    || !sa.predicate().equals(sb.predicate())
                    || !Arrays.equals(sa.candidateResourceIds(), sb.candidateResourceIds())) {
                return false;
            }
        }
        return true;
    }

    private static int chooseCanonicalBase(
        MutableRecipeGraph graph,
        int[] members,
        Int2IntOpenHashMap internalProdCounts
    ) {
        int best = members[0];
        int bestExt = Math.max(0, graph.mainProducerCount(best) - internalProdCounts.get(best));
        for (int i = 1; i < members.length; i++) {
            int candidate = members[i];
            int candExt = Math.max(0, graph.mainProducerCount(candidate) - internalProdCounts.get(candidate));
            if (candExt > bestExt
                    || (candExt == bestExt
                            && graph.resourceOf(candidate).compareTo(graph.resourceOf(best)) < 0)) {
                best = candidate;
                bestExt = candExt;
            }
        }
        return best;
    }

    private static int choosePackingAnchor(
        MutableRecipeGraph graph,
        int[] members,
        Int2IntOpenHashMap internalProdCounts,
        List<SymmetricPair> compPairs
    ) {
        // Also prefer non-compressed unit (smallest relative scale: if a*X -> 1*Y with a > 1, X is smaller scale than Y).
        Int2IntOpenHashMap compressionRank = new Int2IntOpenHashMap(members.length * 2);
        for (SymmetricPair sp : compPairs) {
            for (DirectEdge e : sp.uToV) {
                if (e.fromAmt > e.toAmt) {
                    compressionRank.addTo(e.to, 1);
                }
            }
            for (DirectEdge e : sp.vToU) {
                if (e.fromAmt > e.toAmt) {
                    compressionRank.addTo(e.to, 1);
                }
            }
        }
        int best = members[0];
        int bestExt = Math.max(0, graph.mainProducerCount(best) - internalProdCounts.get(best));
        int bestComp = compressionRank.get(best);
        for (int i = 1; i < members.length; i++) {
            int cand = members[i];
            int candExt = Math.max(0, graph.mainProducerCount(cand) - internalProdCounts.get(cand));
            int candComp = compressionRank.get(cand);
            if (candExt > bestExt) {
                best = cand;
                bestExt = candExt;
                bestComp = candComp;
            } else if (candExt == bestExt) {
                if (candComp < bestComp
                        || (candComp == bestComp
                                && graph.resourceOf(cand).compareTo(graph.resourceOf(best)) < 0)) {
                    best = cand;
                    bestComp = candComp;
                }
            }
        }
        return best;
    }

    private static boolean isConservedRatio(long a, long b, long c, long d) {
        // Check a * c == b * d without 64-bit overflow via BigInteger only if large, fast path for small values.
        if (a <= 1_000_000_000L && b <= 1_000_000_000L && c <= 1_000_000_000L && d <= 1_000_000_000L) {
            return a * c == b * d;
        }
        return BigInteger.valueOf(a).multiply(BigInteger.valueOf(c))
                .equals(BigInteger.valueOf(b).multiply(BigInteger.valueOf(d)));
    }

    private static List<DirectEdge> dedupEdges(List<DirectEdge> src) {
        if (src.size() <= 1) {
            return src;
        }
        IntOpenHashSet seen = new IntOpenHashSet(src.size() * 2);
        List<DirectEdge> out = new ArrayList<>(src.size());
        for (DirectEdge e : src) {
            if (seen.add(e.recipe.id())) {
                out.add(e);
            }
        }
        return out;
    }

    private static List<DirectEdge> filterInMain(List<DirectEdge> src) {
        List<DirectEdge> out = new ArrayList<>(src.size());
        for (DirectEdge e : src) {
            if (e.recipe.isInMain()) {
                out.add(e);
            }
        }
        return out;
    }

    private record OrderedPair(int from, int to) {}

    private record DirectEdge(WorkingRecipe recipe, int from, long fromAmt, int to, long toAmt) {}

    private record SymmetricPair(int u, int v, List<DirectEdge> uToV, List<DirectEdge> vToU) {}

    private record TagVariantCandidate(WorkingRecipe recipe, int poolSlotIdx, int targetRes, long amount) {}

    private static final class TagPoolFamilyKey {
        final Namespace systemId;
        final int poolHash;
        final int[] poolIds;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        TagPoolFamilyKey(Namespace systemId, int poolHash, int[] poolIds) {
            this.systemId = systemId;
            this.poolHash = poolHash;
            this.poolIds = poolIds;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof TagPoolFamilyKey that)) return false;
            return poolHash == that.poolHash
                    && systemId.equals(that.systemId)
                    && Arrays.equals(poolIds, that.poolIds);
        }

        @Override
        public int hashCode() {
            return 31 * systemId.hashCode() + poolHash;
        }
    }
}
