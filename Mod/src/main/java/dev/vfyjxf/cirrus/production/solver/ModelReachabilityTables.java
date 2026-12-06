package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.ConservationAnomalyAnalyzer.MandatoryBreederScc;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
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
    final int[] breederSccByClass;
    final Map<Integer, List<String>> wormholeIdsByRecipe;
    final int[][][] branchMachineClasses;
    final int[][][][] branchChannelGroups;
    final int[][][][] branchReusableCatalystGroups;
    final int[][] facilityToRecipes;

    private ModelReachabilityTables(
        double[] macroLatticeScale,
        int[] breederSccByClass,
        Map<Integer, List<String>> wormholeIdsByRecipe,
        int[][][] branchMachineClasses,
        int[][][][] branchChannelGroups,
        int[][][][] branchReusableCatalystGroups,
        int[][] facilityToRecipes
    ) {
        this.macroLatticeScale = macroLatticeScale;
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
            long canonMult = qc.memberLatticeMultipliersUnsafe()[0];
            macroScale[cid] = Math.max(1.0, (double) canonMult * qc.unitDivisor());
        }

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
            breederByClass,
            Collections.unmodifiableMap(wormholesByRec),
            machByRecBranch,
            chanByRecBranch,
            reuseByRecBranch,
            facToRecs
        );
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
                Optional<ComponentStackKey> opt = entry.contentKey();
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
                    ComponentStackKey k0 = u.resourceOf(qg.classOf(h0.memberClassIdsUnsafe()[0]).canonicalResourceId());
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
