package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.ConservationAnomalyAnalyzer.MandatoryBreederScc;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateKind;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateMetrics;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Immutable, model-invariant dense topology tables precomputed ONCE per {@link AnalyzedProductionModel}
 * so {@link BeliefReachabilityIndex} and Phase A waves run zero-allocation forward reachability in
 * milliseconds even on 100k+ recipe modpacks.
 */
final class ModelReachabilityTables {

    private static final int[] emptyIntArray = new int[0];
    private static final int[][] emptyGroups = new int[0][];

    private static final Map<AnalyzedProductionModel, ModelReachabilityTables> cache = new WeakHashMap<>();

    final double[] macroLatticeScale;
    final double[] unpackScaleByClass;
    final boolean[] highTierReversibleUnpackRecipe;
    final int[] highTierUnpackSourceClass;
    final int[][] highTierUnpackAncestors;
    final int[] breederSccByClass;
    final Map<Integer, List<String>> wormholeIdsByRecipe;
    final int[][][] branchMachineClasses;
    final int[][][][] branchChannelGroups;
    final int[][][][] branchReusableCatalystGroups;
    final int[][] facilityToRecipes;

    private ModelReachabilityTables(
        double[] macroLatticeScale,
        double[] unpackScaleByClass,
        boolean[] highTierReversibleUnpackRecipe,
        int[] highTierUnpackSourceClass,
        int[][] highTierUnpackAncestors,
        int[] breederSccByClass,
        Map<Integer, List<String>> wormholeIdsByRecipe,
        int[][][] branchMachineClasses,
        int[][][][] branchChannelGroups,
        int[][][][] branchReusableCatalystGroups,
        int[][] facilityToRecipes
    ) {
        this.macroLatticeScale = macroLatticeScale;
        this.unpackScaleByClass = unpackScaleByClass;
        this.highTierReversibleUnpackRecipe = highTierReversibleUnpackRecipe;
        this.highTierUnpackSourceClass = highTierUnpackSourceClass;
        this.highTierUnpackAncestors = highTierUnpackAncestors;
        this.breederSccByClass = breederSccByClass;
        this.wormholeIdsByRecipe = wormholeIdsByRecipe;
        this.branchMachineClasses = branchMachineClasses;
        this.branchChannelGroups = branchChannelGroups;
        this.branchReusableCatalystGroups = branchReusableCatalystGroups;
        this.facilityToRecipes = facilityToRecipes;
    }

    static ModelReachabilityTables of(AnalyzedProductionModel model) {
        synchronized (cache) {
            ModelReachabilityTables existing = cache.get(model);
            if (existing != null) {
                return existing;
            }
        }
        ModelReachabilityTables built = build(model);
        synchronized (cache) {
            ModelReachabilityTables raced = cache.get(model);
            if (raced != null) {
                return raced;
            }
            cache.put(model, built);
            return built;
        }
    }

    private static ModelReachabilityTables build(AnalyzedProductionModel model) {
        QuotientGraph graph = model.quotientGraph();
        RecipeUniverse universe = model.universe();
        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();

        double[] macroScale = new double[classCount];
        for (int cid = 0; cid < classCount; cid++) {
            QuotientClass qc = graph.classOf(cid);
            long canonMult = graph.latticeMultiplierOfResource(qc.canonicalResourceId());
            macroScale[cid] = Math.max(1.0, (double) canonMult * qc.unitDivisor());
        }

        // Compute transitive bulk-unpacking scale (e.g. 5x..9x compressed blocks that exceed
        // QuotientCompressor's maxClassRatioSpan, or 1->64 bulk unpacks) and reversible high-tier
        // unpack edges purely from graph structure so continuous LP relaxations cannot conjure
        // matter out of 1e-9 simplex residuals or cheat with fractional bulk batches.
        UnpackAnalysis unpack = computeUnpackAnalysis(model, graph, macroScale);

        int[] breederByClass = new int[classCount];
        Arrays.fill(breederByClass, -1);
        List<MandatoryBreederScc> breeders = model.conservationAnalysis().mandatoryBreederSccs();
        for (int bIdx = 0; bIdx < breeders.size(); bIdx++) {
            for (int cid : breeders.get(bIdx).classIds()) {
                breederByClass[cid] = bIdx;
            }
        }

        Map<Integer, List<String>> wormholesByRec = buildWormholeIndex(model);

        // Precompute per-pool class deduplication so repeated channel pools cost O(1).
        int poolCount = universe.poolCount();
        int[][] poolClasses = new int[poolCount][];
        IntOpenHashSet scratch = new IntOpenHashSet(8);
        for (int pid = 0; pid < poolCount; pid++) {
            CandidatePool pool = universe.poolOf(pid);
            int[] members = pool.memberIdsUnsafe();
            if (members.length == 0) {
                poolClasses[pid] = emptyIntArray;
            } else if (members.length == 1) {
                poolClasses[pid] = new int[]{graph.classIdOfResource(members[0])};
            } else {
                scratch.clear();
                for (int resId : members) {
                    scratch.add(graph.classIdOfResource(resId));
                }
                poolClasses[pid] = scratch.isEmpty() ? emptyIntArray : scratch.toIntArray();
            }
        }

        int[][][] machByRecBranch = new int[recipeCount][][];
        int[][][][] chanByRecBranch = new int[recipeCount][][][];
        int[][][][] reuseByRecBranch = new int[recipeCount][][][];
        Map<Integer, IntArrayList> facToRecsMap = new HashMap<>(512);
        IntOpenHashSet facAddedForRecipe = new IntOpenHashSet(8);
        // Deduplicate machine-list & MachineEntry lookups: 100k+ recipes typically share ~300-600
        // distinct compatibleMachines lists, turning 1M+ contentKey/resourceId lookups into ~400.
        Map<List<MachineEntry>, int[]> machineListCache = new IdentityHashMap<>(512);
        Map<MachineEntry, Integer> machineEntryClassCache = new HashMap<>(512);

        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = graph.recipeOf(rid);
            List<QuotientBranch> branches = qr.branches();
            int bCount = branches.size();
            int[][] bMachs = new int[bCount][];
            int[][][] bChans = new int[bCount][][];
            int[][][] bReuse = new int[bCount][][];
            facAddedForRecipe.clear();

            for (int bi = 0; bi < bCount; bi++) {
                QuotientBranch br = branches.get(bi);
                int[] machs = extractMachineClasses(
                    br, universe, graph, scratch, machineListCache, machineEntryClassCache
                );
                bMachs[bi] = machs;
                for (int mc : machs) {
                    if (facAddedForRecipe.add(mc)) {
                        facToRecsMap.computeIfAbsent(mc, k -> new IntArrayList(4)).add(rid);
                    }
                }

                List<ChannelRequirement> reqs = br.channelRequirements();
                if (reqs.isEmpty()) {
                    bChans[bi] = emptyGroups;
                    bReuse[bi] = emptyGroups;
                } else {
                    List<int[]> allGroups = new ArrayList<>(reqs.size());
                    List<int[]> reuseGroups = new ArrayList<>(reqs.size());
                    for (ChannelRequirement req : reqs) {
                        int[] cls = poolClasses[req.poolId()];
                        if (cls.length == 0) {
                            continue;
                        }
                        allGroups.add(cls);
                        for (int cc : cls) {
                            if (facAddedForRecipe.add(cc)) {
                                facToRecsMap.computeIfAbsent(cc, k -> new IntArrayList(4)).add(rid);
                            }
                        }
                        if (!(req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0)) {
                            reuseGroups.add(cls);
                        }
                    }
                    bChans[bi] = allGroups.isEmpty() ? emptyGroups : allGroups.toArray(new int[0][]);
                    bReuse[bi] = reuseGroups.isEmpty() ? emptyGroups : reuseGroups.toArray(new int[0][]);
                }
            }
            machByRecBranch[rid] = bMachs;
            chanByRecBranch[rid] = bChans;
            reuseByRecBranch[rid] = bReuse;
        }

        int[][] facToRecs = new int[classCount][];
        for (int cid = 0; cid < classCount; cid++) {
            IntArrayList list = facToRecsMap.get(cid);
            facToRecs[cid] = list == null ? emptyIntArray : list.toIntArray();
        }

        return new ModelReachabilityTables(
            macroScale,
            unpack.scale,
            unpack.reversibleUnpackRecipe,
            unpack.unpackSourceClass,
            unpack.ancestorsByClass,
            breederByClass,
            Collections.unmodifiableMap(wormholesByRec),
            machByRecBranch,
            chanByRecBranch,
            reuseByRecBranch,
            facToRecs
        );
    }

    private record UnpackAnalysis(
        double[] scale,
        boolean[] reversibleUnpackRecipe,
        int[] unpackSourceClass,
        int[][] ancestorsByClass
    ) {}

    private static UnpackAnalysis computeUnpackAnalysis(
        AnalyzedProductionModel model,
        QuotientGraph graph,
        double[] macroScale
    ) {
        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();
        double[] scale = new double[classCount];
        Arrays.fill(scale, 1.0);
        boolean[] revUnpackRec = new boolean[recipeCount];
        int[] unpackSrc = new int[recipeCount];
        Arrays.fill(unpackSrc, -1);

        // 1. Collect all deterministic hand-craftable 1-in -> 1-out packing (ratio <= 1/8.5) and unpacking (ratio >= 8.5) edges.
        IntArrayList srcClasses = new IntArrayList(256);
        IntArrayList dstClasses = new IntArrayList(256);
        IntArrayList edgeRids = new IntArrayList(256);
        List<Double> edgeRatios = new ArrayList<>(256);

        // Map (packedDstClass -> list of (unpackedSrcClass, ratio)) for exact reverse-pair verification.
        Map<Integer, IntArrayList> packInputsByPackedClass = new HashMap<>(256);
        boolean[] isPackOrUnpackRecipe = new boolean[recipeCount];

        for (int rid = 0; rid < recipeCount; rid++) {
            if (model.regimeOf(rid) == RecipeRegime.thermodynamicAnomaly
                    || model.regimeOf(rid) == RecipeRegime.excludedNonCraftable) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (qr.inputs().size() != 1 || qr.outputs().size() != 1) {
                continue;
            }
            boolean anyHand = false;
            for (QuotientBranch br : qr.branches()) {
                if (br.handCraftable()) {
                    anyHand = true;
                    break;
                }
            }
            if (!anyHand) {
                continue;
            }
            var slot = qr.inputs().getFirst();
            var hub = graph.poolHubOf(slot.hubId());
            var out = qr.outputs().getFirst();
            int toCid = out.classId();
            if (!out.isDeterministic()) {
                continue;
            }
            double outMacro = (double) out.latticeAmount() / macroScale[toCid];
            if (outMacro <= 1e-9) {
                continue;
            }
            if (hub.isSingleton()) {
                int fromCid = hub.memberClassIdsUnsafe()[0];
                if (fromCid == toCid) {
                    continue;
                }
                double inMacro = ((double) slot.amount() * (double) hub.memberUnitAmountsUnsafe()[0]) / macroScale[fromCid];
                if (inMacro <= 1e-9) {
                    continue;
                }
                double ratio = outMacro / inMacro;
                if (ratio >= 8.5) {
                    srcClasses.add(fromCid);
                    dstClasses.add(toCid);
                    edgeRids.add(rid);
                    edgeRatios.add(ratio);
                    isPackOrUnpackRecipe[rid] = true;
                } else if (inMacro / outMacro >= 8.5) {
                    packInputsByPackedClass.computeIfAbsent(toCid, k -> new IntArrayList(2)).add(fromCid);
                    isPackOrUnpackRecipe[rid] = true;
                }
            } else {
                // Multi-member unpack pool (e.g. excessive_utilities compressed_cobblestone_1 | allthecompressed:cobblestone_1x -> 9 cobble)
                int[] ms = hub.memberClassIdsUnsafe();
                long[] us = hub.memberUnitAmountsUnsafe();
                for (int k = 0; k < ms.length; k++) {
                    int fromCid = ms[k];
                    if (fromCid == toCid) {
                        continue;
                    }
                    double inMacro = ((double) slot.amount() * (double) us[k]) / macroScale[fromCid];
                    if (inMacro <= 1e-9) {
                        continue;
                    }
                    double ratio = outMacro / inMacro;
                    if (ratio >= 8.5) {
                        srcClasses.add(fromCid);
                        dstClasses.add(toCid);
                        edgeRids.add(rid);
                        edgeRatios.add(ratio);
                        isPackOrUnpackRecipe[rid] = true;
                    } else if (inMacro / outMacro >= 8.5) {
                        packInputsByPackedClass.computeIfAbsent(toCid, k2 -> new IntArrayList(2)).add(fromCid);
                        isPackOrUnpackRecipe[rid] = true;
                    }
                }
            }
        }

        // 2. Propagate transitive unpack scale (up to 12 tiers).
        int eCount = srcClasses.size();
        for (int pass = 0; pass < 12; pass++) {
            boolean changed = false;
            for (int i = 0; i < eCount; i++) {
                int from = srcClasses.getInt(i);
                int to = dstClasses.getInt(i);
                double cand = Math.min(1e10, edgeRatios.get(i) * scale[to]);
                if (cand > scale[from] * 1.001) {
                    scale[from] = cand;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        // 3. Identify strictly reversible high-tier unpack recipes whose packed source has NO independent
        //    non-packing/non-unpacking producer (so unpacking is strictly redundant unless stock/world exists).
        Map<Integer, IntArrayList> higherOf = new HashMap<>(256);
        for (int i = 0; i < eCount; i++) {
            int from = srcClasses.getInt(i);
            int to = dstClasses.getInt(i);
            int rid = edgeRids.getInt(i);
            IntArrayList packedFrom = packInputsByPackedClass.get(from);
            if (packedFrom == null || !packedFrom.contains(to)) {
                continue;
            }
            // Only gate singleton-input unpacks whose packed class `from` has no independent non-packing producer.
            if (!graph.poolHubOf(graph.recipeOf(rid).inputs().getFirst().hubId()).isSingleton()) {
                continue;
            }
            boolean hasIndependentProducer = false;
            for (int prodRid : graph.producersOfClass(from)) {
                if (isPackOrUnpackRecipe[prodRid]
                        || model.regimeOf(prodRid) == RecipeRegime.excludedNonCraftable
                        || model.regimeOf(prodRid) == RecipeRegime.thermodynamicAnomaly) {
                    continue;
                }
                // A bulk-processing recipe whose own input is also a high-tier compressed class
                // (e.g. cobblestone_5x -> stone_5x or sand_5x -> glass_5x) is NOT an independent
                // base-world producer — unpacking the result still requires owning/packing the 5x tier!
                boolean usesHighTierCompressedInput = false;
                QuotientRecipe pqr = graph.recipeOf(prodRid);
                for (var pSlot : pqr.inputs()) {
                    QuotientPoolHub pHub = graph.poolHubOf(pSlot.hubId());
                    if (pHub.isSingleton() && scale[pHub.memberClassIdsUnsafe()[0]] >= 81.0) {
                        usesHighTierCompressedInput = true;
                        break;
                    }
                }
                if (!usesHighTierCompressedInput) {
                    hasIndependentProducer = true;
                    break;
                }
            }
            if (!hasIndependentProducer) {
                revUnpackRec[rid] = true;
                unpackSrc[rid] = from;
                higherOf.computeIfAbsent(to, k -> new IntArrayList(2)).add(from);
            }
        }

        // 4. Precompute transitive higher-tier ancestor sets for every reversible packed class.
        int[][] ancestors = new int[classCount][];
        IntOpenHashSet visited = new IntOpenHashSet(16);
        IntArrayList queue = new IntArrayList(16);
        for (int i = 0; i < eCount; i++) {
            int rid = edgeRids.getInt(i);
            if (!revUnpackRec[rid]) {
                continue;
            }
            int from = unpackSrc[rid];
            if (ancestors[from] != null) {
                continue;
            }
            visited.clear();
            queue.clear();
            visited.add(from);
            queue.add(from);
            for (int qh = 0; qh < queue.size(); qh++) {
                int cur = queue.getInt(qh);
                IntArrayList up = higherOf.get(cur);
                if (up != null) {
                    for (int ui = 0; ui < up.size(); ui++) {
                        int hi = up.getInt(ui);
                        if (visited.add(hi)) {
                            queue.add(hi);
                        }
                    }
                }
            }
            ancestors[from] = queue.toIntArray();
        }

        return new UnpackAnalysis(scale, revUnpackRec, unpackSrc, ancestors);
    }

    private static int[] extractMachineClasses(
        QuotientBranch branch,
        RecipeUniverse universe,
        QuotientGraph graph,
        IntOpenHashSet scratch,
        Map<List<MachineEntry>, int[]> machineListCache,
        Map<MachineEntry, Integer> machineEntryClassCache
    ) {
        if (branch.handCraftable()) {
            return emptyIntArray;
        }
        List<MachineEntry> compatible = branch.compatibleMachines();
        if (compatible.isEmpty()) {
            return emptyIntArray;
        }
        int[] cached = machineListCache.get(compatible);
        if (cached != null) {
            return cached;
        }
        scratch.clear();
        for (MachineEntry entry : compatible) {
            Integer cachedCid = machineEntryClassCache.get(entry);
            int cid;
            if (cachedCid != null) {
                cid = cachedCid;
            } else {
                Optional<StackKey> opt = entry.contentKey();
                if (opt.isEmpty()) {
                    cid = -1;
                } else {
                    int resId = universe.resourceIdOf(opt.get());
                    cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
                }
                machineEntryClassCache.put(entry, cid);
            }
            if (cid >= 0) {
                scratch.add(cid);
            }
        }
        int[] resolved = scratch.isEmpty() ? emptyIntArray : scratch.toIntArray();
        machineListCache.put(compatible, resolved);
        return resolved;
    }

    private static Map<Integer, List<String>> buildWormholeIndex(AnalyzedProductionModel model) {
        WormholeSystemDetector.Result whRes = model.wormholeAnalysis();
        if (whRes.detectedWormholes().isEmpty()) {
            return Map.of();
        }
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse u = model.universe();
        Set<String> detectedSystems = new LinkedHashSet<>();
        Set<String> detectedNamespaces = new LinkedHashSet<>();
        for (CandidateMetrics cm : whRes.detectedWormholes()) {
            if (cm.kind() == CandidateKind.recipeSystem) {
                detectedSystems.add(cm.identifier());
            } else if (cm.kind() == CandidateKind.modNamespaceCut && cm.identifier().startsWith("ns:")) {
                detectedNamespaces.add(cm.identifier().substring(3));
            }
        }
        Map<Integer, List<String>> out = new HashMap<>(512);
        for (int rid = 0; rid < qg.recipeCount(); rid++) {
            if (!whRes.isWormholeRecipe(rid)) {
                continue;
            }
            QuotientRecipe qr = qg.recipeOf(rid);
            List<String> ids = new ArrayList<>(2);
            for (QuotientBranch br : qr.branches()) {
                String sysStr = br.systemId().toString();
                if (detectedSystems.contains(sysStr) && !ids.contains(sysStr)) {
                    ids.add(sysStr);
                }
            }
            if (!qr.inputs().isEmpty()) {
                QuotientPoolHub h0 = qg.poolHubOf(qr.inputs().getFirst().hubId());
                if (h0.size() > 0) {
                    StackKey k0 = u.resourceOf(qg.classOf(h0.memberClassIdsUnsafe()[0]).canonicalResourceId());
                    String ns = k0.location() != null ? k0.location().getNamespace() : "";
                    if (detectedNamespaces.contains(ns)) {
                        String whId = "ns:" + ns;
                        if (!ids.contains(whId)) {
                            ids.add(whId);
                        }
                    }
                }
            }
            if (ids.isEmpty()) {
                ids.add(qr.primarySystemId().toString());
            }
            out.put(rid, List.copyOf(ids));
        }
        return out;
    }
}
