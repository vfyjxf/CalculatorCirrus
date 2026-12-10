package dev.vfyjxf.cirrus.production.judge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Solver-independent intrinsic reference computer for a target in a given modpack graph.
 *
 * <p>Solves the core calibration problem of production plan scoring: a 105-step {@code atm_star}
 * and a 4-step {@code minecraft:piston} CANNOT be judged on absolute step counts or absolute mod
 * counts. Instead, {@link TargetReferenceProfile} computes intrinsic structural floors directly
 * from the {@link QuotientGraph} and {@link WorldTruthSnapshot} (cached once per model):
 * <ul>
 *     <li><b>Intrinsic step depth / skeleton count</b> ({@code minCanonicalSteps})</li>
 *     <li><b>Unit-normalized intrinsic resource effort</b> ({@code intrinsicUnitEffort}, bucket-normalized for fluids)</li>
 *     <li><b>Essential ecosystem namespaces &amp; machines</b> (unavoidably required by the target's own
 *         recipes and direct machine/ingredient dependencies — zero mod-name hardcoding!)</li>
 *     <li><b>Best available evidence tier per class</b> (so using a Tier-C recipe incurs regret ONLY
 *         when a Tier-A/B alternative actually exists for that class)</li>
 * </ul>
 */
public final class TargetReferenceProfile {

    private static final Map<AnalyzedProductionModel, ModelIntrinsicTables> tableCache = new WeakHashMap<>();

    public record TargetBaseline(
        int minCanonicalSteps,
        boolean hasStepBaseline,
        double minWorldEffort,
        boolean hasEffortBaseline,
        Set<String> essentialEcosystemNamespaces,
        Set<Integer> essentialMachineClasses,
        int essentialMachineCount
    ) {
        public TargetBaseline {
            Objects.requireNonNull(essentialEcosystemNamespaces, "essentialEcosystemNamespaces");
            Objects.requireNonNull(essentialMachineClasses, "essentialMachineClasses");
            essentialEcosystemNamespaces = Collections.unmodifiableSet(new LinkedHashSet<>(essentialEcosystemNamespaces));
            essentialMachineClasses = Collections.unmodifiableSet(new LinkedHashSet<>(essentialMachineClasses));
        }
    }

    /**
     * Model-invariant intrinsic tables computed once per {@link AnalyzedProductionModel} in O(V+E).
     */
    public static final class ModelIntrinsicTables {

        private final AnalyzedProductionModel model;
        private final double[] effortPerLattice;
        private final int[] minStepDepth;
        private final int[] refRecipe;
        private final int[] refBranch;
        private final int[] refMachineClass;
        private final RecipeEvidenceTier[] bestTierByClass;
        private final Map<String, Set<String>> ecosystemClosure;

        private ModelIntrinsicTables(
            AnalyzedProductionModel model,
            double[] effortPerLattice,
            int[] minStepDepth,
            int[] refRecipe,
            int[] refBranch,
            int[] refMachineClass,
            RecipeEvidenceTier[] bestTierByClass,
            Map<String, Set<String>> ecosystemClosure
        ) {
            this.model = model;
            this.effortPerLattice = effortPerLattice;
            this.minStepDepth = minStepDepth;
            this.refRecipe = refRecipe;
            this.refBranch = refBranch;
            this.refMachineClass = refMachineClass;
            this.bestTierByClass = bestTierByClass;
            this.ecosystemClosure = ecosystemClosure;
        }

        public double effortPerLatticeOfClass(int classId) {
            if (classId < 0 || classId >= effortPerLattice.length) {
                return Double.POSITIVE_INFINITY;
            }
            return effortPerLattice[classId];
        }

        public double intrinsicUnitEffortOfResource(StackKey key) {
            RecipeUniverse uni = model.universe();
            int rid = uni.resourceIdOf(key);
            if (rid < 0) {
                return Double.POSITIVE_INFINITY;
            }
            QuotientGraph qg = model.quotientGraph();
            int cid = qg.classIdOfResource(rid);
            double perLat = effortPerLatticeOfClass(cid);
            if (!Double.isFinite(perLat)) {
                return Double.POSITIVE_INFINITY;
            }
            return perLat * (double) qg.latticeMultiplierOfResource(rid);
        }

        public RecipeEvidenceTier bestTierOfClass(int classId) {
            if (classId < 0 || classId >= bestTierByClass.length) {
                return RecipeEvidenceTier.tierC;
            }
            return bestTierByClass[classId];
        }

        public int minStepDepthOfClass(int classId) {
            if (classId < 0 || classId >= minStepDepth.length) {
                return Integer.MAX_VALUE;
            }
            return minStepDepth[classId];
        }

        public Set<String> ecosystemPeersOf(String namespace) {
            return ecosystemClosure.getOrDefault(namespace, Set.of(namespace));
        }

        /**
         * Traces the intrinsic canonical reference skeleton for a set of query target resources,
         * accounting for any resources/facilities already owned in {@code belief}.
         */
        public TargetBaseline baselineFor(Map<StackKey, Long> demands, ProductionBeliefSnapshot belief) {
            RecipeUniverse uni = model.universe();
            QuotientGraph qg = model.quotientGraph();

            IntOpenHashSet ownedClasses = new IntOpenHashSet();
            for (StackKey fk : belief.ownedFacilities()) {
                int rid = uni.resourceIdOf(fk);
                if (rid >= 0) {
                    ownedClasses.add(qg.classIdOfResource(rid));
                }
            }
            for (Map.Entry<StackKey, Long> se : belief.ownedStock().entrySet()) {
                if (se.getValue() > 0L) {
                    int rid = uni.resourceIdOf(se.getKey());
                    if (rid >= 0) {
                        ownedClasses.add(qg.classIdOfResource(rid));
                    }
                }
            }

            Set<String> essentialNs = new LinkedHashSet<>();
            essentialNs.add("minecraft");
            Set<Integer> essentialMachines = new LinkedHashSet<>();
            IntOpenHashSet visitedClasses = new IntOpenHashSet();
            IntOpenHashSet visitedRecipes = new IntOpenHashSet();
            ArrayDeque<Integer> queue = new ArrayDeque<>();

            double totalRefEffort = 0.0;
            for (Map.Entry<StackKey, Long> d : demands.entrySet()) {
                String ns = namespaceOf(d.getKey());
                essentialNs.add(ns);
                essentialNs.addAll(ecosystemPeersOf(ns));

                int rid = uni.resourceIdOf(d.getKey());
                if (rid < 0) {
                    continue;
                }
                int cid = qg.classIdOfResource(rid);
                // Also include direct recipe ecosystem of the target itself (machines & direct inputs of all producers).
                collectDirectTargetEcosystem(qg, uni, cid, essentialNs);

                double ue = intrinsicUnitEffortOfResource(d.getKey());
                if (Double.isFinite(ue)) {
                    totalRefEffort += ue * Math.max(1.0, (double) d.getValue());
                }
                if (visitedClasses.add(cid)) {
                    queue.add(cid);
                }
            }

            int guard = 0;
            while (!queue.isEmpty() && guard++ < 512) {
                int cid = queue.poll();
                if (ownedClasses.contains(cid)) {
                    continue;
                }
                int qRid = refRecipe[cid];
                if (qRid < 0) {
                    continue;
                }
                if (!visitedRecipes.add(qRid)) {
                    continue;
                }
                int mCid = refMachineClass[cid];
                if (mCid >= 0 && !ownedClasses.contains(mCid)) {
                    essentialMachines.add(mCid);
                    StackKey mKey = uni.resourceOf(qg.classOf(mCid).canonicalResourceId());
                    String mNs = namespaceOf(mKey);
                    essentialNs.add(mNs);
                    essentialNs.addAll(ecosystemPeersOf(mNs));
                    if (visitedClasses.add(mCid)) {
                        queue.add(mCid);
                    }
                }
                QuotientRecipe qr = qg.recipeOf(qRid);
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = qg.poolHubOf(slot.hubId());
                    int bestMemIdx = cheapestMemberIndexByDepth(hub, minStepDepth, effortPerLattice);
                    if (bestMemIdx >= 0) {
                        int bestMem = hub.memberClassIdsUnsafe()[bestMemIdx];
                        if (visitedClasses.add(bestMem)) {
                            queue.add(bestMem);
                        }
                    }
                }
            }

            // Include ecosystem peers for any owned facilities in belief (the player already operates those mods!).
            for (StackKey ownedFac : belief.ownedFacilities()) {
                String ns = namespaceOf(ownedFac);
                essentialNs.add(ns);
                essentialNs.addAll(ecosystemPeersOf(ns));
            }

            boolean hasEffort = totalRefEffort > 0.0;
            boolean hasSteps = !visitedRecipes.isEmpty();
            int minSteps = hasSteps ? visitedRecipes.size() : 0;
            return new TargetBaseline(
                minSteps,
                hasSteps,
                hasEffort ? Math.max(0.5, totalRefEffort) : 0.0,
                hasEffort,
                essentialNs,
                essentialMachines,
                essentialMachines.size()
            );
        }

        /**
         * Adds a machine/system namespace to {@code essentialNs} ONLY when EVERY eligible core
         * producer of {@code targetCid} requires it (intersection, never union — so an extraneous
         * modded alt recipe for a vanilla item never poisons the target's essential ecosystem).
         */
        private void collectDirectTargetEcosystem(
            QuotientGraph qg,
            RecipeUniverse uni,
            int targetCid,
            Set<String> essentialNs
        ) {
            int[] prods = qg.producersOfClass(targetCid);
            Set<String> commonMachNs = null;
            for (int qRid : prods) {
                if (model.regimeOf(qRid) != RecipeRegime.core) {
                    continue;
                }
                QuotientRecipe qr = qg.recipeOf(qRid);
                Set<String> recMachNs = new LinkedHashSet<>();
                boolean hasHandBranch = false;
                for (QuotientBranch br : qr.branches()) {
                    if (br.handCraftable()) {
                        hasHandBranch = true;
                        break;
                    }
                    for (var me : br.compatibleMachines()) {
                        me.contentKey().ifPresent(k -> recMachNs.add(namespaceOf(k)));
                    }
                }
                if (hasHandBranch) {
                    // At least one hand-craftable core recipe exists -> no machine namespace is universally required.
                    return;
                }
                if (commonMachNs == null) {
                    commonMachNs = recMachNs;
                } else {
                    commonMachNs.retainAll(recMachNs);
                }
                if (commonMachNs.isEmpty()) {
                    return;
                }
            }
            if (commonMachNs != null) {
                essentialNs.addAll(commonMachNs);
            }
        }
    }

    private TargetReferenceProfile() {}

    public static ModelIntrinsicTables tablesFor(AnalyzedProductionModel model) {
        Objects.requireNonNull(model, "model");
        synchronized (tableCache) {
            ModelIntrinsicTables cached = tableCache.get(model);
            if (cached != null) {
                return cached;
            }
        }
        ModelIntrinsicTables built = computeTables(model);
        synchronized (tableCache) {
            tableCache.put(model, built);
        }
        return built;
    }

    /**
     * Normalizes raw resource counts into comparable physical units (1 item = 1.0 unit;
     * 1000 mB fluid/chemical = 1.0 bucket unit) so fluid amounts never distort waste or effort ratios.
     */
    public static double normalizedQuantity(StackKey key, long rawAmount) {
        return rawAmount * unitScaleFactor(key);
    }

    public static double unitScaleFactor(StackKey key) {
        String ct = key.contentTypeId().toString();
        if ("minecraft:fluid".equals(ct) || ct.contains("chemical") || ct.contains("gas") || ct.contains("slurry")) {
            return 0.001;
        }
        return 1.0;
    }

    public static String namespaceOf(StackKey key) {
        String id = key.displayId();
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "minecraft";
    }

    private static ModelIntrinsicTables computeTables(AnalyzedProductionModel model) {
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse uni = model.universe();
        WorldTruthSnapshot wt = uni.worldTruth();
        int classCount = qg.classCount();
        int recipeCount = qg.recipeCount();

        // 1. Best available evidence tier per class (ignoring displayOnly).
        RecipeEvidenceTier[] bestTier = new RecipeEvidenceTier[classCount];
        Arrays.fill(bestTier, RecipeEvidenceTier.tierC);
        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = qg.recipeOf(rid);
            RecipeEvidenceTier recBest = RecipeEvidenceTier.tierC;
            for (QuotientBranch br : qr.branches()) {
                UniverseRecipe ur = uni.recipeByKey(br.key());
                if (ur != null && ur.originKind() != RecipeOriginKind.displayOnly) {
                    if (ur.evidenceTier().ordinal() < recBest.ordinal()) {
                        recBest = ur.evidenceTier();
                    }
                }
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                if (recBest.ordinal() < bestTier[oc].ordinal()) {
                    bestTier[oc] = recBest;
                }
            }
        }

        // 2. Build data-driven mod-ecosystem dependency map (ZERO hardcoding):
        //    If non-vanilla mod A's machine-required recipes systematically depend on mod B's machines
        //    (e.g. createcasing -> create:mechanical_press), then mod B is an intrinsic parent ecosystem
        //    of mod A. Vanilla ("minecraft") is the base layer and never inherits modded parent ecosystems.
        Map<String, Map<String, Integer>> modToMachineModCounts = new HashMap<>();
        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = qg.recipeOf(rid);
            if (qr.outputs().isEmpty()) {
                continue;
            }
            StackKey primaryOut = uni.resourceOf(qg.classOf(qr.outputs().getFirst().classId()).canonicalResourceId());
            String outNs = namespaceOf(primaryOut);
            if ("minecraft".equals(outNs)) {
                continue;
            }
            boolean anyHandBranch = false;
            for (QuotientBranch br : qr.branches()) {
                if (br.handCraftable()) {
                    anyHandBranch = true;
                    break;
                }
            }
            if (anyHandBranch) {
                continue;
            }
            for (QuotientBranch br : qr.branches()) {
                for (var me : br.compatibleMachines()) {
                    me.contentKey().ifPresent(mk -> {
                        String mNs = namespaceOf(mk);
                        if (!mNs.equals(outNs) && !"minecraft".equals(mNs)) {
                            modToMachineModCounts
                                    .computeIfAbsent(outNs, k -> new HashMap<>())
                                    .merge(mNs, 1, Integer::sum);
                        }
                    });
                }
            }
        }
        Map<String, Set<String>> ecoClosure = new HashMap<>();
        for (Map.Entry<String, Map<String, Integer>> e : modToMachineModCounts.entrySet()) {
            String mod = e.getKey();
            int totalMachRefs = 0;
            for (int c : e.getValue().values()) {
                totalMachRefs += c;
            }
            Set<String> peers = new LinkedHashSet<>();
            peers.add(mod);
            for (Map.Entry<String, Integer> pe : e.getValue().entrySet()) {
                // If >= 20% (or >= 3 recipes) of mod A's machined recipes directly depend on mod B's machines,
                // mod B is an intrinsic ecosystem dependency of mod A (e.g. createcasing -> create, appmek -> ae2+mekanism).
                if (pe.getValue() >= 3 || (totalMachRefs > 0 && pe.getValue() * 5 >= totalMachRefs)) {
                    peers.add(pe.getKey());
                }
            }
            ecoClosure.put(mod, Collections.unmodifiableSet(peers));
        }

        // 3. Exact lattice-normalized effort & minimum-step DP (100% unit-consistent across nuggets/ingots/blocks/mB).
        double[] effortPerLattice = new double[classCount];
        int[] depth = new int[classCount];
        int[] refRec = new int[classCount];
        int[] refBr = new int[classCount];
        int[] refMach = new int[classCount];
        Arrays.fill(effortPerLattice, Double.POSITIVE_INFINITY);
        Arrays.fill(depth, Integer.MAX_VALUE);
        Arrays.fill(refRec, -1);
        Arrays.fill(refBr, -1);
        Arrays.fill(refMach, -1);

        boolean[] rootClasses = model.creationValues().rootClass();
        for (int cid = 0; cid < classCount; cid++) {
            QuotientGraph.QuotientClass qc = qg.classOf(cid);
            int[] mems = qc.memberResourceIdsUnsafe();
            long[] mults = qc.memberLatticeMultipliersUnsafe();
            double bestPerLat = Double.POSITIVE_INFINITY;
            for (int i = 0; i < mems.length; i++) {
                StackKey mk = uni.resourceOf(mems[i]);
                double wtDiff = wt.effectiveDifficulty(mk);
                if (Double.isFinite(wtDiff)) {
                    double perUnit = Math.max(0.25, wtDiff) * unitScaleFactor(mk);
                    double perLat = perUnit / Math.max(1.0, (double) mults[i]);
                    if (perLat < bestPerLat) {
                        bestPerLat = perLat;
                    }
                }
            }
            if (Double.isFinite(bestPerLat)) {
                effortPerLattice[cid] = bestPerLat;
                depth[cid] = 0;
            } else if (rootClasses[cid] || qg.producersOfClass(cid).length == 0) {
                StackKey canon = uni.resourceOf(qc.canonicalResourceId());
                double perUnit = 1.0 * unitScaleFactor(canon);
                long canonMult = Math.max(1L, qg.latticeMultiplierOfResource(qc.canonicalResourceId()));
                effortPerLattice[cid] = perUnit / (double) canonMult;
                depth[cid] = 0;
            }
        }

        // Precompute cheapest machine class per recipe for fast relaxation.
        int[] bestMachPerRec = new int[recipeCount];
        int[] bestBranchPerRec = new int[recipeCount];
        boolean[] recUsable = new boolean[recipeCount];
        Arrays.fill(bestMachPerRec, -1);
        Arrays.fill(bestBranchPerRec, -1);
        for (int rid = 0; rid < recipeCount; rid++) {
            RecipeRegime reg = model.regimeOf(rid);
            if (reg != RecipeRegime.core && reg != RecipeRegime.generator) {
                continue;
            }
            QuotientRecipe qr = qg.recipeOf(rid);
            int chosenBi = -1;
            int chosenMc = -1;
            int bestScore = Integer.MAX_VALUE;
            for (int bi = 0; bi < qr.branches().size(); bi++) {
                QuotientBranch br = qr.branches().get(bi);
                UniverseRecipe ur = uni.recipeByKey(br.key());
                if (ur != null && ur.originKind() == RecipeOriginKind.displayOnly) {
                    continue;
                }
                if (br.handCraftable()) {
                    chosenBi = bi;
                    chosenMc = -1;
                    break;
                }
                int candMc = -1;
                int bestMachDepth = Integer.MAX_VALUE;
                for (var me : br.compatibleMachines()) {
                    if (me.contentKey().isPresent()) {
                        int mRes = uni.resourceIdOf(me.contentKey().get());
                        if (mRes >= 0) {
                            int mCid = qg.classIdOfResource(mRes);
                            if (candMc < 0 || depth[mCid] < bestMachDepth) {
                                candMc = mCid;
                                bestMachDepth = depth[mCid];
                            }
                        }
                    }
                }
                int score = (ur != null ? ur.evidenceTier().ordinal() * 10 : 10) + (candMc >= 0 ? 1 : 0);
                if (score < bestScore) {
                    bestScore = score;
                    chosenBi = bi;
                    chosenMc = candMc;
                }
            }
            if (chosenBi >= 0) {
                recUsable[rid] = true;
                bestBranchPerRec[rid] = chosenBi;
                bestMachPerRec[rid] = chosenMc;
            }
        }

        // 12 fast relaxation sweeps:
        //   - effortPerLattice relaxes exact lattice-conserved effort (no compressed-block distortion!)
        //   - depth + refRecipe relaxes minimum causal step depth (preferring hand-craft & low-depth machines!)
        Int2IntOpenHashMap hubBestEffortIdx = new Int2IntOpenHashMap();
        hubBestEffortIdx.defaultReturnValue(-1);
        Int2IntOpenHashMap hubBestDepthIdx = new Int2IntOpenHashMap();
        hubBestDepthIdx.defaultReturnValue(-1);
        for (int pass = 0; pass < 12; pass++) {
            boolean changed = false;
            hubBestEffortIdx.clear();
            hubBestDepthIdx.clear();
            for (int rid = 0; rid < recipeCount; rid++) {
                if (!recUsable[rid]) {
                    continue;
                }
                QuotientRecipe qr = qg.recipeOf(rid);
                double inEffort = 0.0;
                int maxInDepth = 0;
                boolean effortValid = true;
                boolean depthValid = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = qg.poolHubOf(slot.hubId());
                    int eIdx = hubBestEffortIdx.get(slot.hubId());
                    if (eIdx < 0) {
                        eIdx = cheapestMemberIndexByEffort(hub, effortPerLattice);
                        if (eIdx >= 0) {
                            hubBestEffortIdx.put(slot.hubId(), eIdx);
                        }
                    }
                    if (eIdx < 0) {
                        effortValid = false;
                    } else {
                        int mc = hub.memberClassIdsUnsafe()[eIdx];
                        long unitLat = Math.max(1L, hub.memberUnitAmountsUnsafe()[eIdx]);
                        double slotLat = (double) slot.amount() * (double) unitLat;
                        inEffort += effortPerLattice[mc] * slotLat;
                    }

                    int dIdx = hubBestDepthIdx.get(slot.hubId());
                    if (dIdx < 0) {
                        dIdx = cheapestMemberIndexByDepth(hub, depth, effortPerLattice);
                        if (dIdx >= 0) {
                            hubBestDepthIdx.put(slot.hubId(), dIdx);
                        }
                    }
                    if (dIdx < 0) {
                        depthValid = false;
                    } else {
                        int dmc = hub.memberClassIdsUnsafe()[dIdx];
                        if (depth[dmc] > maxInDepth) {
                            maxInDepth = depth[dmc];
                        }
                    }
                }
                int machCid = bestMachPerRec[rid];
                if (machCid >= 0) {
                    if (depth[machCid] == Integer.MAX_VALUE) {
                        depthValid = false;
                    } else if (depth[machCid] + 1 > maxInDepth) {
                        maxInDepth = depth[machCid] + 1;
                    }
                }
                double machBias = machCid >= 0 ? 0.45 : 0.0;
                int candDepth = depthValid ? Math.min(1000, maxInDepth + 1) : Integer.MAX_VALUE;

                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    long outLat = Math.max(1L, out.latticeAmount());
                    if (effortValid) {
                        double candEffPerLat = (inEffort + 0.15 + machBias) / (double) outLat;
                        if (candEffPerLat + 1e-9 < effortPerLattice[oc]) {
                            effortPerLattice[oc] = candEffPerLat;
                            changed = true;
                        }
                    }
                    if (depthValid) {
                        boolean betterDepth = candDepth < depth[oc];
                        boolean tieBetterMach = candDepth == depth[oc]
                                && machCid < 0
                                && refMach[oc] >= 0;
                        if (betterDepth || tieBetterMach) {
                            depth[oc] = candDepth;
                            refRec[oc] = rid;
                            refBr[oc] = bestBranchPerRec[rid];
                            refMach[oc] = machCid;
                            changed = true;
                        }
                    }
                }
            }
            if (!changed) {
                break;
            }
        }

        return new ModelIntrinsicTables(model, effortPerLattice, depth, refRec, refBr, refMach, bestTier, ecoClosure);
    }

    private static int cheapestMemberIndexByEffort(QuotientPoolHub hub, double[] effortPerLattice) {
        int[] mems = hub.memberClassIdsUnsafe();
        long[] units = hub.memberUnitAmountsUnsafe();
        int best = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int i = 0; i < mems.length; i++) {
            double e = effortPerLattice[mems[i]];
            if (!Double.isFinite(e)) {
                continue;
            }
            double cost = e * Math.max(1.0, (double) units[i]);
            if (cost < bestCost) {
                bestCost = cost;
                best = i;
            }
        }
        return best;
    }

    private static int cheapestMemberIndexByDepth(QuotientPoolHub hub, int[] depth, double[] effortPerLattice) {
        int[] mems = hub.memberClassIdsUnsafe();
        long[] units = hub.memberUnitAmountsUnsafe();
        int best = -1;
        int bestDep = Integer.MAX_VALUE;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int i = 0; i < mems.length; i++) {
            int d = depth[mems[i]];
            if (d == Integer.MAX_VALUE) {
                continue;
            }
            double e = effortPerLattice[mems[i]];
            double cost = Double.isFinite(e) ? e * Math.max(1.0, (double) units[i]) : Double.POSITIVE_INFINITY;
            if (d < bestDep || (d == bestDep && cost < bestCost)) {
                bestDep = d;
                bestCost = cost;
                best = i;
            }
        }
        return best;
    }
}
