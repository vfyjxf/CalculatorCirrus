package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Forward monotone hypergraph creation-value estimator (Knuth's Generalized Dijkstra,
 * {@code O((V + E) log V)}) that computes every quotient class's minimum root-grounded creation
 * cost {@code v_i} and identifies strictly value-destroying {@link RecipeRegime#stockOnlySalvage}
 * recipes.
 *
 * <p>Unlike super-harmonic Farkas potentials (which cannot distinguish multi-input synthesis from
 * salvage), forward hypergraph creation cost guarantees {@code V_out >= V_in} on every normal
 * multi-input craft (zero false salvage on armor, machines, or endgame stars) while cleanly
 * isolating irreversible recycling/melting/composting edges where {@code V_out / V_in < salvageRatioThreshold}
 * AND every output has an independent non-salvage producer.
 */
public final class CreationValueAnalyzer {

    public static final double defaultSalvageRatioThreshold = 0.40;
    private static final double handWorkDelta = 0.05;
    private static final double machineWorkDelta = 0.15;
    private static final double generatorRootCost = 2.0;

    private final double salvageRatioThreshold;

    public CreationValueAnalyzer() {
        this(defaultSalvageRatioThreshold);
    }

    public CreationValueAnalyzer(double salvageRatioThreshold) {
        if (!Double.isFinite(salvageRatioThreshold) || salvageRatioThreshold <= 0.0 || salvageRatioThreshold >= 1.0) {
            throw new IllegalArgumentException("salvageRatioThreshold must be in (0, 1): " + salvageRatioThreshold);
        }
        this.salvageRatioThreshold = salvageRatioThreshold;
    }

    public record Result(
        double[] latticeUnitValueByClass,
        boolean[] rootClass,
        boolean[] salvageRecipeFlags,
        double[] valueRetentionRatioByRecipe,
        int settledClassCount,
        int salvageRecipeCount,
        long elapsedMicros
    ) {
        public double latticeUnitValueOf(int classId) {
            return latticeUnitValueByClass[classId];
        }

        public boolean isRootClass(int classId) {
            return rootClass[classId];
        }

        public boolean isSalvageRecipe(int quotientRecipeId) {
            return salvageRecipeFlags[quotientRecipeId];
        }

        public double retentionRatioOf(int quotientRecipeId) {
            return valueRetentionRatioByRecipe[quotientRecipeId];
        }
    }

    public Result analyze(QuotientGraph graph) {
        Objects.requireNonNull(graph, "graph");
        long t0 = System.nanoTime();

        RecipeUniverse universe = graph.universe();
        int classCount = graph.classCount();
        int hubCount = graph.poolHubCount();
        int recipeCount = graph.recipeCount();
        List<QuotientRecipe> recipes = graph.recipes();

        boolean[] hasStandardProducer = new boolean[classCount];
        boolean[] hasUnsatisfiedPredicateProducer = new boolean[classCount];
        boolean[] hasGeneratorProducer = new boolean[classCount];

        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = recipes.get(rid);
            RecipeOriginKind ok = qr.originKind();
            if (ok == RecipeOriginKind.standard) {
                for (QuotientOutputSlot out : qr.outputs()) {
                    hasStandardProducer[out.classId()] = true;
                }
            } else if (ok == RecipeOriginKind.unsatisfiedPredicate) {
                for (QuotientOutputSlot out : qr.outputs()) {
                    hasUnsatisfiedPredicateProducer[out.classId()] = true;
                }
            } else if (ok == RecipeOriginKind.zeroInputGenerator || ok == RecipeOriginKind.catalystOnlyGenerator) {
                for (QuotientOutputSlot out : qr.outputs()) {
                    hasGeneratorProducer[out.classId()] = true;
                }
            }
        }

        // Seed roots: explicit world sources, natural leaves (0 standard producers & not predicate-blocked),
        // and explicit generators.
        double[] value = new double[classCount];
        Arrays.fill(value, Double.POSITIVE_INFINITY);
        boolean[] rootClass = new boolean[classCount];
        double[] deferredSecondaryWorld = new double[classCount];
        Arrays.fill(deferredSecondaryWorld, Double.POSITIVE_INFINITY);
        MinHeap heap = new MinHeap(Math.max(16, classCount));

        for (int cid = 0; cid < classCount; cid++) {
            QuotientClass qc = graph.classOf(cid);
            double bestPrimaryWorld = Double.POSITIVE_INFINITY;
            double bestSecondaryWorld = Double.POSITIVE_INFINITY;
            int[] mems = qc.memberResourceIdsUnsafe();
            long[] mults = qc.memberLatticeMultipliersUnsafe();
            for (int i = 0; i < mems.length; i++) {
                StackKey memKey = universe.resourceOf(mems[i]);
                WorldSourceFact fact = universe.worldTruth().worldSources().get(memKey);
                if (fact == null) {
                    continue;
                }
                double effDiff = universe.worldTruth().effectiveDifficulty(memKey);
                double perLattice = (1.0 + effDiff) / ((double) mults[i] * qc.unitDivisor());
                boolean primary = fact.kind() == WorldSourceKind.naturalFluid
                        || fact.kind() == WorldSourceKind.blockDrop
                        || !hasStandardProducer[cid];
                if (primary) {
                    if (perLattice < bestPrimaryWorld) {
                        bestPrimaryWorld = perLattice;
                    }
                } else if (fact.kind() == WorldSourceKind.mobDrop && perLattice < bestSecondaryWorld) {
                    bestSecondaryWorld = perLattice;
                }
            }
            if (Double.isFinite(bestSecondaryWorld)) {
                deferredSecondaryWorld[cid] = bestSecondaryWorld;
            }
            if (Double.isFinite(bestPrimaryWorld)) {
                rootClass[cid] = true;
                value[cid] = bestPrimaryWorld;
                heap.push(cid, bestPrimaryWorld);
                continue;
            }
            if (!hasStandardProducer[cid] && !hasUnsatisfiedPredicateProducer[cid]) {
                // Natural zero-producer leaf: 1.0 per canonical item (or 1.0 per 1000 mB bucket).
                long canonicalMult = graph.latticeMultiplierOfResource(qc.canonicalResourceId());
                double perLattice = 1.0 / ((double) canonicalMult * qc.unitDivisor());
                rootClass[cid] = true;
                value[cid] = perLattice;
                heap.push(cid, perLattice);
            } else if (hasGeneratorProducer[cid] && !hasStandardProducer[cid]) {
                long canonicalMult = graph.latticeMultiplierOfResource(qc.canonicalResourceId());
                double perLattice = generatorRootCost / ((double) canonicalMult * qc.unitDivisor());
                rootClass[cid] = true;
                value[cid] = perLattice;
                heap.push(cid, perLattice);
            }
        }

        // Prepare Knuth monotone hypergraph propagation state across singleton inputs and pool hubs.
        double[] hubBestCost = new double[hubCount];
        Arrays.fill(hubBestCost, Double.POSITIVE_INFINITY);
        boolean[] hubReady = new boolean[hubCount];

        int[] unsatisfiedSlots = new int[recipeCount];
        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = recipes.get(rid);
            if (qr.originKind() != RecipeOriginKind.standard) {
                unsatisfiedSlots[rid] = Integer.MAX_VALUE;
                continue;
            }
            unsatisfiedSlots[rid] = qr.inputs().size();
        }

        boolean[] settled = new boolean[classCount];
        int settledCount = drainKnuthHeap(
            graph, recipes, value, hubBestCost, hubReady, unsatisfiedSlots, settled, heap
        );

        // Pass 2: admit secondary world sources (chest/gameplay loot & craftable mob drops) ONLY for
        // classes that remain unsettled after primary terrain/fluid/mob-only propagation so craftable
        // metals/dusts/parts retain their true ore-grounded creation values rather than chest-loot roots.
        if (settledCount < classCount) {
            int seededSecondary = 0;
            for (int cid = 0; cid < classCount; cid++) {
                if (!settled[cid] && Double.isFinite(deferredSecondaryWorld[cid])) {
                    rootClass[cid] = true;
                    value[cid] = deferredSecondaryWorld[cid];
                    heap.push(cid, deferredSecondaryWorld[cid]);
                    seededSecondary++;
                }
            }
            if (seededSecondary > 0) {
                settledCount += drainKnuthHeap(
                    graph, recipes, value, hubBestCost, hubReady, unsatisfiedSlots, settled, heap
                );
            }
        }

        // If any unsettled classes remain (e.g. root craft<->salvage cycles like diamond <-> diamond_chestplate
        // with no separate ore recipe), seed the canonical root of each unsettled source SCC and resume.
        if (settledCount < classCount) {
            int seededFromSourceSccs = seedUnsettledSourceSccs(
                graph, recipes, hasUnsatisfiedPredicateProducer, settled, rootClass, value, heap
            );
            if (seededFromSourceSccs > 0) {
                settledCount += drainKnuthHeap(
                    graph, recipes, value, hubBestCost, hubReady, unsatisfiedSlots, settled, heap
                );
            }
        }

        // Compute value retention ratios V_out / V_in for every standard recipe.
        double[] retention = new double[recipeCount];
        Arrays.fill(retention, Double.NaN);
        boolean[] candidateSalvage = new boolean[recipeCount];
        int[] nonSalvageProducerCount = new int[classCount];

        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = recipes.get(rid);
            if (qr.originKind() != RecipeOriginKind.standard) {
                continue;
            }
            if (isTaggedVariantOrRecycling(graph, qr)) {
                candidateSalvage[rid] = true;
                continue;
            }
            double vIn = computeInputValue(graph, qr, value, hubBestCost);
            double vOut = computeOutputValue(qr, value);
            if (Double.isFinite(vIn) && vIn > 1e-12 && Double.isFinite(vOut)) {
                double ratio = vOut / vIn;
                retention[rid] = ratio;
                if (ratio < salvageRatioThreshold
                        && qualifiesAsSalvageStructure(graph, qr, rootClass, value, hubBestCost)) {
                    candidateSalvage[rid] = true;
                    continue;
                }
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                nonSalvageProducerCount[out.classId()]++;
            }
        }

        // Safety guard: only finalize stockOnlySalvage if EVERY output has an independent root or non-salvage producer.
        boolean[] finalSalvage = new boolean[recipeCount];
        int salvageCount = 0;
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!candidateSalvage[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            boolean allOutputsCovered = true;
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                if (!rootClass[oc] && nonSalvageProducerCount[oc] <= 0) {
                    allOutputsCovered = false;
                    break;
                }
            }
            if (allOutputsCovered) {
                finalSalvage[rid] = true;
                salvageCount++;
            }
        }

        long elapsedMicros = (System.nanoTime() - t0) / 1_000L;
        return new Result(
            value,
            rootClass,
            finalSalvage,
            retention,
            settledCount,
            salvageCount,
            elapsedMicros
        );
    }

    private static boolean isTaggedVariantOrRecycling(QuotientGraph graph, QuotientRecipe qr) {
        List<QuotientGraph.QuotientBranch> branches = qr.branches();
        if (branches.isEmpty()) {
            return false;
        }
        RecipeUniverse uni = graph.universe();
        for (QuotientGraph.QuotientBranch br : branches) {
            var ur = uni.recipeOf(br.universeRecipeId());
            boolean tagged = false;
            for (var tag : ur.categoryTags()) {
                String path = tag.path();
                if ("variantSwap".equalsIgnoreCase(path)
                        || "variant_swap".equalsIgnoreCase(path)
                        || "recycling".equalsIgnoreCase(path)
                        || "recolor".equalsIgnoreCase(path)) {
                    tagged = true;
                    break;
                }
            }
            if (!tagged) {
                return false;
            }
        }
        return true;
    }

    private static int drainKnuthHeap(
        QuotientGraph graph,
        List<QuotientRecipe> recipes,
        double[] value,
        double[] hubBestCost,
        boolean[] hubReady,
        int[] unsatisfiedSlots,
        boolean[] settled,
        MinHeap heap
    ) {
        int newlySettled = 0;
        while (!heap.isEmpty()) {
            int cid = heap.popMinId();
            if (settled[cid]) {
                continue;
            }
            settled[cid] = true;
            newlySettled++;
            double vClass = value[cid];

            for (int qrid : graph.directConsumersOfClass(cid)) {
                if (unsatisfiedSlots[qrid] == Integer.MAX_VALUE) {
                    continue;
                }
                QuotientRecipe qr = recipes.get(qrid);
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == cid) {
                        unsatisfiedSlots[qrid]--;
                    }
                }
                if (unsatisfiedSlots[qrid] <= 0) {
                    relaxRecipe(graph, qr, value, hubBestCost, settled, heap);
                }
            }

            for (int hid : graph.hubsContainingClass(cid)) {
                QuotientPoolHub hub = graph.poolHubOf(hid);
                long unitAmt = lookupHubUnitAmount(hub, cid);
                if (unitAmt <= 0L) {
                    continue;
                }
                double candHubCost = vClass * (double) unitAmt;
                boolean newlyReady = !hubReady[hid];
                if (newlyReady || candHubCost < hubBestCost[hid]) {
                    hubReady[hid] = true;
                    hubBestCost[hid] = candHubCost;
                    for (int qrid : graph.consumersOfHub(hid)) {
                        if (unsatisfiedSlots[qrid] == Integer.MAX_VALUE) {
                            continue;
                        }
                        QuotientRecipe qr = recipes.get(qrid);
                        if (newlyReady) {
                            for (QuotientInputSlot slot : qr.inputs()) {
                                if (slot.hubId() == hid) {
                                    unsatisfiedSlots[qrid]--;
                                }
                            }
                        }
                        if (unsatisfiedSlots[qrid] <= 0) {
                            relaxRecipe(graph, qr, value, hubBestCost, settled, heap);
                        }
                    }
                }
            }
        }
        return newlySettled;
    }

    /**
     * Distinguishes true salvage/recycling/composting (destroying a higher-unit-value crafted composite
     * or single item into strictly lower-unit-value scraps) from upward synthesis (combining cheaper
     * ingredients/essences into a higher-unit-value product like {@code 8 cobblestone -> 1 furnace},
     * {@code 5 iron + chest -> 1 hopper}, or {@code 8 iron_essence -> 4 iron_ingot}).
     */
    private static boolean qualifiesAsSalvageStructure(
        QuotientGraph graph,
        QuotientRecipe qr,
        boolean[] rootClass,
        double[] value,
        double[] hubBestCost
    ) {
        boolean hasNonRootCompositeInput = false;
        double totalNormInputUnits = 0.0;
        double maxInCanonUnitVal = 0.0;

        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.size() == 0) {
                continue;
            }
            boolean allMembersNonRoot = true;
            double minNormSlotUnits = Double.POSITIVE_INFINITY;
            double minMemberCanonUnitVal = Double.POSITIVE_INFINITY;
            int[] mems = hub.memberClassIdsUnsafe();
            long[] units = hub.memberUnitAmountsUnsafe();
            for (int k = 0; k < mems.length; k++) {
                int mc = mems[k];
                if (rootClass[mc]) {
                    allMembersNonRoot = false;
                }
                long canonMult = graph.latticeMultiplierOfResource(graph.classOf(mc).canonicalResourceId());
                double scale = (double) canonMult * graph.classOf(mc).unitDivisor();
                double norm = ((double) slot.amount() * (double) units[k]) / scale;
                if (norm < minNormSlotUnits) {
                    minNormSlotUnits = norm;
                }
                if (Double.isFinite(value[mc])) {
                    double canonVal = value[mc] * scale;
                    if (canonVal < minMemberCanonUnitVal) {
                        minMemberCanonUnitVal = canonVal;
                    }
                }
            }
            if (allMembersNonRoot) {
                hasNonRootCompositeInput = true;
            }
            if (Double.isFinite(minNormSlotUnits)) {
                totalNormInputUnits += minNormSlotUnits;
            }
            if (Double.isFinite(minMemberCanonUnitVal) && minMemberCanonUnitVal > maxInCanonUnitVal) {
                maxInCanonUnitVal = minMemberCanonUnitVal;
            }
        }

        if (!(hasNonRootCompositeInput || totalNormInputUnits <= 1.05)) {
            return false;
        }
        if (maxInCanonUnitVal <= 1e-12) {
            return false;
        }

        // Physical disassembly invariant: every output's canonical unit value must be strictly lower
        // than the highest-value input's canonical unit value (never mark upward synthesis as salvage!).
        double maxOutCanonUnitVal = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            int oc = out.classId();
            if (!Double.isFinite(value[oc])) {
                return false;
            }
            long canonMult = graph.latticeMultiplierOfResource(graph.classOf(oc).canonicalResourceId());
            double scale = (double) canonMult * graph.classOf(oc).unitDivisor();
            double outCanonVal = value[oc] * scale * (double) out.chance();
            if (outCanonVal > maxOutCanonUnitVal) {
                maxOutCanonUnitVal = outCanonVal;
            }
        }
        return maxOutCanonUnitVal < 0.50 * maxInCanonUnitVal;
    }

    /**
     * Runs iterative Tarjan SCC over unsettled classes and seeds one canonical root per source SCC
     * (in-degree == 0 among unsettled classes), preferring the member with smallest incoming craft
     * stoichiometry and highest consumer fanout (e.g. {@code diamond} over {@code diamond_chestplate}).
     */
    private static int seedUnsettledSourceSccs(
        QuotientGraph graph,
        List<QuotientRecipe> recipes,
        boolean[] hasUnsatisfiedPredicateProducer,
        boolean[] settled,
        boolean[] rootClass,
        double[] value,
        MinHeap heap
    ) {
        int classCount = graph.classCount();
        int[] classToU = new int[classCount];
        Arrays.fill(classToU, -1);
        IntArrayList uToClass = new IntArrayList(256);
        for (int cid = 0; cid < classCount; cid++) {
            if (!settled[cid] && !hasUnsatisfiedPredicateProducer[cid]) {
                classToU[cid] = uToClass.size();
                uToClass.add(cid);
            }
        }
        int uCount = uToClass.size();
        if (uCount == 0) {
            return 0;
        }

        @SuppressWarnings("unchecked")
        IntArrayList[] adj = new IntArrayList[uCount];
        long[] minIncomingUnits = new long[uCount];
        Arrays.fill(minIncomingUnits, Long.MAX_VALUE);

        for (QuotientRecipe qr : recipes) {
            if (qr.originKind() != RecipeOriginKind.standard) {
                continue;
            }
            long totalIn = 0L;
            for (QuotientInputSlot slot : qr.inputs()) {
                totalIn += slot.amount();
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                int uOut = classToU[out.classId()];
                if (uOut < 0) {
                    continue;
                }
                if (totalIn < minIncomingUnits[uOut]) {
                    minIncomingUnits[uOut] = totalIn;
                }
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.size() > 16) {
                        continue;
                    }
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        int uIn = classToU[mc];
                        if (uIn >= 0 && uIn != uOut) {
                            if (adj[uIn] == null) {
                                adj[uIn] = new IntArrayList(4);
                            }
                            adj[uIn].add(uOut);
                        }
                    }
                }
            }
        }

        // Iterative Tarjan SCC on 0..uCount-1.
        int[] index = new int[uCount];
        Arrays.fill(index, -1);
        int[] low = new int[uCount];
        boolean[] onStack = new boolean[uCount];
        int[] stack = new int[uCount];
        int sTop = 0;
        int nextIdx = 0;
        int[] sccOf = new int[uCount];
        int sccCount = 0;
        int[] dfsNode = new int[uCount];
        int[] dfsEdge = new int[uCount];

        for (int start = 0; start < uCount; start++) {
            if (index[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = 0;
            index[start] = nextIdx;
            low[start] = nextIdx;
            nextIdx++;
            stack[sTop++] = start;
            onStack[start] = true;
            while (dTop >= 0) {
                int u = dfsNode[dTop];
                int ei = dfsEdge[dTop];
                IntArrayList nb = adj[u];
                int nbSz = nb != null ? nb.size() : 0;
                if (ei < nbSz) {
                    dfsEdge[dTop] = ei + 1;
                    int w = nb.getInt(ei);
                    if (index[w] < 0) {
                        index[w] = nextIdx;
                        low[w] = nextIdx;
                        nextIdx++;
                        stack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = 0;
                    } else if (onStack[w] && index[w] < low[u]) {
                        low[u] = index[w];
                    }
                } else {
                    if (low[u] == index[u]) {
                        int sid = sccCount++;
                        while (true) {
                            int w = stack[--sTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            if (w == u) {
                                break;
                            }
                        }
                    }
                    dTop--;
                    if (dTop >= 0) {
                        int p = dfsNode[dTop];
                        if (low[u] < low[p]) {
                            low[p] = low[u];
                        }
                    }
                }
            }
        }

        int[] sccInDeg = new int[sccCount];
        for (int u = 0; u < uCount; u++) {
            IntArrayList nb = adj[u];
            if (nb == null) {
                continue;
            }
            int su = sccOf[u];
            for (int i = 0; i < nb.size(); i++) {
                int sv = sccOf[nb.getInt(i)];
                if (su != sv) {
                    sccInDeg[sv]++;
                }
            }
        }

        int[] bestUByScc = new int[sccCount];
        Arrays.fill(bestUByScc, -1);
        for (int u = 0; u < uCount; u++) {
            int s = sccOf[u];
            if (sccInDeg[s] != 0) {
                continue;
            }
            int prev = bestUByScc[s];
            if (prev < 0) {
                bestUByScc[s] = u;
            } else {
                int cU = uToClass.getInt(u);
                int cP = uToClass.getInt(prev);
                int fanU = graph.directConsumersOfClass(cU).length + graph.hubsContainingClass(cU).length;
                int fanP = graph.directConsumersOfClass(cP).length + graph.hubsContainingClass(cP).length;
                if (minIncomingUnits[u] < minIncomingUnits[prev]
                        || (minIncomingUnits[u] == minIncomingUnits[prev] && fanU > fanP)) {
                    bestUByScc[s] = u;
                }
            }
        }

        int seeded = 0;
        for (int s = 0; s < sccCount; s++) {
            int u = bestUByScc[s];
            if (u < 0) {
                continue;
            }
            int cid = uToClass.getInt(u);
            QuotientClass qc = graph.classOf(cid);
            long canonMult = graph.latticeMultiplierOfResource(qc.canonicalResourceId());
            double perLattice = 1.0 / ((double) canonMult * qc.unitDivisor());
            rootClass[cid] = true;
            value[cid] = perLattice;
            heap.push(cid, perLattice);
            seeded++;
        }
        return seeded;
    }

    private static void relaxRecipe(
        QuotientGraph graph,
        QuotientRecipe qr,
        double[] value,
        double[] hubBestCost,
        boolean[] settled,
        MinHeap heap
    ) {
        double vIn = computeInputValue(graph, qr, value, hubBestCost);
        if (!Double.isFinite(vIn)) {
            return;
        }
        double delta = qr.anyHandCraftable() ? handWorkDelta : machineWorkDelta;
        double totalWorkValue = vIn + delta;

        // Distribute total creation value across outputs proportionally to normalized expected output units
        // (1 item = 1.0, 1000 mB fluid = 1.0) so multi-output co-products share creation value naturally.
        double totalNormOut = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            double expLat = out.expectedLatticeAmount();
            if (expLat > 0.0) {
                totalNormOut += graph.normalizedLatticeAmount(out.classId(), expLat);
            }
        }
        if (totalNormOut <= 1e-12) {
            return;
        }
        double valuePerNormUnit = totalWorkValue / totalNormOut;

        for (QuotientOutputSlot out : qr.outputs()) {
            int outClass = out.classId();
            if (settled[outClass]) {
                continue;
            }
            double candPerLattice = valuePerNormUnit / graph.classOf(outClass).unitDivisor();
            if (candPerLattice < value[outClass]) {
                value[outClass] = candPerLattice;
                heap.push(outClass, candPerLattice);
            }
        }
    }

    private static double computeInputValue(
        QuotientGraph graph,
        QuotientRecipe qr,
        double[] value,
        double[] hubBestCost
    ) {
        double sum = 0.0;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            double unitCost;
            if (hub.isSingleton()) {
                int cid = hub.memberClassIdsUnsafe()[0];
                unitCost = value[cid] * (double) hub.memberUnitAmountsUnsafe()[0];
            } else {
                unitCost = hubBestCost[slot.hubId()];
            }
            if (!Double.isFinite(unitCost)) {
                return Double.POSITIVE_INFINITY;
            }
            sum += unitCost * (double) slot.amount();
        }
        return sum;
    }

    private static double computeOutputValue(QuotientRecipe qr, double[] value) {
        double sum = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            double v = value[out.classId()];
            if (!Double.isFinite(v)) {
                return Double.POSITIVE_INFINITY;
            }
            sum += v * out.expectedLatticeAmount();
        }
        return sum;
    }

    private static long lookupHubUnitAmount(QuotientPoolHub hub, int classId) {
        int[] ids = hub.memberClassIdsUnsafe();
        int pos = Arrays.binarySearch(ids, classId);
        return pos >= 0 ? hub.memberUnitAmountsUnsafe()[pos] : -1L;
    }

    /** Primitive binary min-heap (zero boxing, supports lazy duplicate entries). */
    private static final class MinHeap {
        private int[] ids;
        private double[] keys;
        private int size;

        MinHeap(int initialCapacity) {
            int cap = Math.max(16, initialCapacity);
            this.ids = new int[cap];
            this.keys = new double[cap];
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(int id, double key) {
            if (size == ids.length) {
                int next = ids.length * 2;
                ids = Arrays.copyOf(ids, next);
                keys = Arrays.copyOf(keys, next);
            }
            int i = size++;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (keys[p] <= key) {
                    break;
                }
                ids[i] = ids[p];
                keys[i] = keys[p];
                i = p;
            }
            ids[i] = id;
            keys[i] = key;
        }

        int popMinId() {
            int minId = ids[0];
            int lastIdx = --size;
            if (lastIdx > 0) {
                int movedId = ids[lastIdx];
                double movedKey = keys[lastIdx];
                int i = 0;
                int half = size >>> 1;
                while (i < half) {
                    int left = (i << 1) + 1;
                    int right = left + 1;
                    int smallest = left;
                    if (right < size && keys[right] < keys[left]) {
                        smallest = right;
                    }
                    if (movedKey <= keys[smallest]) {
                        break;
                    }
                    ids[i] = ids[smallest];
                    keys[i] = keys[smallest];
                    i = smallest;
                }
                ids[i] = movedId;
                keys[i] = movedKey;
            }
            return minId;
        }
    }
}
