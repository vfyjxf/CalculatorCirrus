package dev.vfyjxf.cirrus.planning.core.cone;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedLine;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.CoupledComponent;
import dev.vfyjxf.cirrus.api.planning.graph.CoupledKind;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.graph.SccTopology;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.human.CostOverrideRule;
import dev.vfyjxf.cirrus.api.planning.human.CycleBreakRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.StepCosts;
import dev.vfyjxf.cirrus.planning.core.cost.SystemCostTiers;
import dev.vfyjxf.cirrus.planning.core.graph.CandidateTable;
import dev.vfyjxf.cirrus.planning.core.graph.IndexedRecipeGraph;
import dev.vfyjxf.cirrus.planning.core.graph.ResourceDictionary;
import dev.vfyjxf.cirrus.planning.core.lang.IntIntMap;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

public final class ConeExtractor {

    private static final int highFanoutThreshold = 8;
    private static final int[] relaxationCaps = {6, 16, 64, Integer.MAX_VALUE};
    private static final int maxAdvisoryProducers = 4;

    private final CompiledRecipeGraph graph;

    public ConeExtractor(CompiledRecipeGraph graph) {
        this.graph = Objects.requireNonNull(graph, "graph");
    }

    public ConeModel extract(PlanningRequest request, Set<Integer> maskedRecipeCompactIds, WorkBudget workBudget) {
        return extractWithExtraRoots(request, Set.of(), maskedRecipeCompactIds, workBudget);
    }

    public ConeModel extractWithExtraRoots(
        PlanningRequest request,
        Set<ComponentStackKey> extraRoots,
        Set<Integer> maskedRecipeCompactIds,
        WorkBudget workBudget
    ) {
        Set<Integer> masked = maskedRecipeCompactIds == null ? Set.of() : maskedRecipeCompactIds;
        ConeModel last = null;
        for (int attempt = 0; attempt < relaxationCaps.length; attempt++) {
            int cap = relaxationCaps[attempt];
            boolean[] highFanoutCapped = new boolean[1];
            last = extractSinglePass(request, extraRoots, masked, cap, workBudget, highFanoutCapped);
            if (allTargetsHaveFiniteTier(last, request)
                    || (!last.truncatedByBudget && !highFanoutCapped[0])
                    || (workBudget != null && workBudget.isHardTimeExceeded())) {
                return last;
            }
        }
        return Objects.requireNonNull(last);
    }

    private static boolean allTargetsHaveFiniteTier(ConeModel cone, PlanningRequest request) {
        for (TargetDemand td : request.targets()) {
            int u = cone.localRes(td.resource());
            if (u < 0 || cone.tier[u] >= ConeModel.infTier) {
                return false;
            }
        }
        return true;
    }

    private ConeModel extractSinglePass(
        PlanningRequest request,
        Set<ComponentStackKey> extraRoots,
        Set<Integer> masked,
        int highFanoutCap,
        WorkBudget workBudget,
        boolean[] highFanoutCapped
    ) {
        PlanningContext ctx = request.context();
        InventorySnapshot inv = ctx.inventory();
        FacilitySnapshot fac = ctx.facilities();
        HumanGuidanceView guidance = ctx.guidance();
        PlanningBudget budget = request.budget();
        PreferenceModifiers modifiers = request.profile().modifiers();
        boolean ignoreStock = modifiers.stockMode() == PreferenceModifiers.StockReferenceMode.ignore;
        boolean forbidTrips = modifiers.forbidFieldTrips();

        // Pre-index owned machines, capabilities, automated lines, and usable inventory.
        Set<MachineEntry> ownedMachines = new HashSet<>();
        Set<MachineCapabilityId> ownedCaps = new HashSet<>();
        for (OwnedMachineGroup g : fac.ownedMachines()) {
            if (g.count() > 0) {
                ownedMachines.add(g.machine());
                ownedCaps.add(g.capability());
            }
        }
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes = new HashMap<>();
        for (AutomatedLine line : fac.automatedLines()) {
            linesByRes.computeIfAbsent(line.output(), ignored -> new ArrayList<>(1)).add(line);
        }
        Map<ComponentStackKey, Long> usableMap = ignoreStock ? Map.of() : inv.allUsable();

        // Precompute one-hop stocked upstream flags for IndexedRecipeGraph when inventory is non-empty.
        IndexedRecipeGraph ig = (graph instanceof IndexedRecipeGraph indexed) ? indexed : null;
        boolean[] oneHopFromStock = null;
        boolean[] oneHopFromPinnedTags = null;
        if (ig != null) {
            if (!usableMap.isEmpty()) {
                oneHopFromStock = computeOneHopStocked(ig, usableMap);
            }
            oneHopFromPinnedTags = computeOneHopFromPinnedTags(ig, guidance);
        }

        // Index rule IDs touched by guidance for conflict diagnosis and OR quotient singletons.
        Set<ComponentStackKey> guidanceTouchedRes = new HashSet<>();
        for (GuidanceRule r : guidance.allRules()) {
            if (r instanceof ResourceRule rr) guidanceTouchedRes.add(rr.resource());
            else if (r instanceof CostOverrideRule cor) guidanceTouchedRes.add(cor.resource());
        }

        int maxNodes = budget.maxSubgraphNodes();
        int maxRecipes = budget.maxSubgraphRecipes();
        int maxProdPerRes = budget.maxProducersPerResource();

        // 1. Wave-based (depth-first-per-rank) extraction with depth-tapered fanout.
        LinkedHashSet<ComponentStackKey> visitedNodes = new LinkedHashSet<>();
        Map<ComponentStackKey, Integer> nodeDepth = new HashMap<>();
        Map<ComponentStackKey, Integer> expandedRankCount = new HashMap<>();
        Map<Integer, CompiledRecipe> extractedRecipes = new LinkedHashMap<>();
        Map<ComponentStackKey, List<CompiledRecipe>> rankedProducersCache = new HashMap<>();
        Map<ComponentStackKey, Set<String>> blockingRules = new HashMap<>();
        Set<ComponentStackKey> dormantResources = new HashSet<>();
        Map<Integer, List<ComponentStackKey>> highFanoutCache = new HashMap<>();
        Set<ComponentStackKey> targetSet = new HashSet<>();
        AcquisitionOracle waveOracle = ctx.acquisitionOracle() instanceof DefaultAcquisitionOracle dao
                ? dao.withGuidance(guidance)
                : ctx.acquisitionOracle();
        Map<ComponentStackKey, Boolean> directAcquireCache = new HashMap<>();
        boolean truncated = false;

        for (TargetDemand td : request.targets()) {
            visitedNodes.add(td.resource());
            nodeDepth.put(td.resource(), 0);
            targetSet.add(td.resource());
        }
        Set<ComponentStackKey> pinnedRecipeOutputs = collectPinnedRecipeOutputs(graph, guidance, targetSet);
        for (ComponentStackKey extra : extraRoots) {
            visitedNodes.add(extra);
            nodeDepth.putIfAbsent(extra, 0);
        }

        // Also seed working seeds & reagents of active cycle macros producing any root target.
        List<CompiledCycleMacro> candidateMacros = new ArrayList<>();
        Set<String> seenMacroIds = new HashSet<>();
        for (ComponentStackKey root : List.copyOf(visitedNodes)) {
            for (CompiledCycleMacro m : graph.cycleMacrosProducing(root)) {
                if (seenMacroIds.add(m.macroKey().macroId()) && isMacroAllowedWithGraph(m, fac, guidance, masked)) {
                    candidateMacros.add(m);
                    for (ComponentStackKey s : m.workingSeeds().keySet()) {
                        visitedNodes.add(s);
                    }
                    for (var e : m.netDeltaPerIter().entrySet()) {
                        if (e.getValue() < 0L) {
                            visitedNodes.add(e.getKey());
                        }
                    }
                    for (CompiledRecipe inner : m.innerRecipes()) {
                        extractedRecipes.putIfAbsent(inner.compactId(), inner);
                    }
                }
            }
        }

        // Wave k expands the k-th ranked producer for every node in the cone (depth-first backbone first!).
        int workTick = 0;
        for (int wave = 0; wave < maxProdPerRes; wave++) {
            if (visitedNodes.size() >= maxNodes || extractedRecipes.size() >= maxRecipes) {
                truncated = true;
                break;
            }
            if (workBudget != null && workBudget.isHardTimeExceeded()) {
                truncated = true;
                break;
            }
            ArrayDeque<ComponentStackKey> waveQueue = new ArrayDeque<>(visitedNodes);
            Set<ComponentStackKey> processedInWave = new HashSet<>(visitedNodes.size() * 2);

            while (!waveQueue.isEmpty()) {
                if ((++workTick & 63) == 0 && workBudget != null && workBudget.isHardTimeExceeded()) {
                    truncated = true;
                    break;
                }
                if (visitedNodes.size() >= maxNodes || extractedRecipes.size() >= maxRecipes) {
                    truncated = true;
                    break;
                }
                ComponentStackKey v = waveQueue.poll();
                if (!processedInWave.add(v)) {
                    continue;
                }
                if (guidance.isResourceBanned(v)) {
                    recordResourceBan(v, guidance, blockingRules);
                    continue;
                }
                int vDepth = nodeDepth.getOrDefault(v, 2);
                boolean inScc = graph.sccTopology() != null && graph.sccTopology().isInNonTrivialScc(v);
                int depthCap = vDepth == 0
                        ? maxProdPerRes
                        : (vDepth == 1
                                ? Math.min(maxProdPerRes, 8)
                                : (vDepth == 2
                                        ? Math.min(maxProdPerRes, 4)
                                        : (inScc ? Math.min(maxProdPerRes, 6) : Math.min(maxProdPerRes, 3))));
                boolean nodeHasPinned = pinnedRecipeOutputs.contains(v);
                int prevExpanded = expandedRankCount.getOrDefault(v, 0);
                if (prevExpanded >= depthCap && !nodeHasPinned) {
                    continue;
                }
                // Skip non-target natural bases / active lines before materializing producers unless pinned,
                // stock-adjacent, or actually NOT directly acquirable by the oracle (prevents deadlocks!).
                if (!nodeHasPinned && !targetSet.contains(v)) {
                    if (guidance.isResourceTreatedAsBase(v)) {
                        continue;
                    }
                    boolean boundaryBase = (ctx.baseBoundary().activeContractFor(v).isPresent()
                            || ctx.baseBoundary().isCertifiedNatural(v))
                            && canAcquireDirectly(v, waveOracle, ctx, forbidTrips, directAcquireCache);
                    if (boundaryBase || linesByRes.containsKey(v)) {
                        if (ig == null || oneHopFromStock == null || usableMap.isEmpty()) {
                            continue;
                        }
                        int gid = ig.resourceDict().idOf(v);
                        if (gid < 0 || !oneHopFromStock[gid] || wave > 0) {
                            continue;
                        }
                    }
                }
                List<CompiledRecipe> ranked = rankedProducersCache.computeIfAbsent(
                    v,
                    key -> rankProducers(
                        key,
                        targetSet.contains(key),
                        ig,
                        fac,
                        guidance,
                        ctx,
                        ownedMachines,
                        ownedCaps,
                        usableMap,
                        linesByRes,
                        masked,
                        maxProdPerRes,
                        dormantResources,
                        blockingRules
                    )
                );

                boolean hasPinned = !ranked.isEmpty() && guidance.isRecipePinned(ranked.get(0).key());
                if (!hasPinned && guidance.isResourceTreatedAsBase(v)) {
                    continue;
                }
                if (!hasPinned && !targetSet.contains(v)) {
                    boolean boundaryBase = (ctx.baseBoundary().activeContractFor(v).isPresent()
                            || ctx.baseBoundary().isCertifiedNatural(v))
                            && canAcquireDirectly(v, waveOracle, ctx, forbidTrips, directAcquireCache);
                    if (boundaryBase || linesByRes.containsKey(v)) {
                        if (ig == null || oneHopFromStock == null || usableMap.isEmpty()) {
                            continue;
                        }
                        int gid = ig.resourceDict().idOf(v);
                        if (gid < 0 || !oneHopFromStock[gid] || wave > 0) {
                            continue;
                        }
                    }
                }

                // Expand all unexpanded ranks up to min(wave + 1, effectiveCap) so nodes discovered in
                // later waves (wave >= 1) never skip their rank-0..wave-1 producers.
                int effectiveCap = hasPinned ? maxProdPerRes : depthCap;
                int limit = Math.min(Math.min(wave + 1, effectiveCap), ranked.size());
                int startRank = Math.min(prevExpanded, limit);
                int childDepth = vDepth + 1;
                for (int ri = startRank; ri < limit; ri++) {
                    CompiledRecipe r = ranked.get(ri);
                    if (extractedRecipes.size() >= maxRecipes && !extractedRecipes.containsKey(r.compactId())) {
                        truncated = true;
                        break;
                    }
                    boolean newlyAdded = extractedRecipes.putIfAbsent(r.compactId(), r) == null;
                    if (!newlyAdded) {
                        continue;
                    }
                    if (ig != null) {
                        enqueueSlotCandidatesFast(
                            ig,
                            r.compactId(),
                            highFanoutCap,
                            usableMap,
                            linesByRes,
                            guidance,
                            ctx,
                            oneHopFromStock,
                            oneHopFromPinnedTags,
                            highFanoutCache,
                            highFanoutCapped,
                            visitedNodes,
                            waveQueue,
                            maxNodes,
                            nodeDepth,
                            childDepth
                        );
                        if (visitedNodes.size() >= maxNodes) {
                            truncated = true;
                        }
                    } else {
                        for (InputSlot slot : r.inputs()) {
                            if (enqueueSlotGeneric(
                                slot,
                                highFanoutCap,
                                usableMap,
                                linesByRes,
                                guidance,
                                highFanoutCapped,
                                visitedNodes,
                                waveQueue,
                                maxNodes,
                                nodeDepth,
                                childDepth
                            )) {
                                truncated = true;
                            }
                        }
                        for (CatalystSlot cat : r.catalysts()) {
                            for (ComponentStackKey c : cat.candidates()) {
                                if (visitedNodes.add(c)) {
                                    nodeDepth.putIfAbsent(c, childDepth);
                                    waveQueue.add(c);
                                }
                            }
                        }
                    }
                }
                if (limit > prevExpanded) {
                    expandedRankCount.put(v, limit);
                }
            }
            if (truncated) {
                break;
            }
        }

        // Also scan cycle macros for non-base cone nodes within budget.
        for (ComponentStackKey node : List.copyOf(visitedNodes)) {
            if (visitedNodes.size() >= maxNodes || extractedRecipes.size() >= maxRecipes) {
                break;
            }
            if (!targetSet.contains(node)
                    && (guidance.isResourceTreatedAsBase(node)
                            || ((ctx.baseBoundary().activeContractFor(node).isPresent()
                                    || ctx.baseBoundary().isCertifiedNatural(node))
                                    && canAcquireDirectly(node, waveOracle, ctx, forbidTrips, directAcquireCache)))) {
                continue;
            }
            for (CompiledCycleMacro m : graph.cycleMacrosProducing(node)) {
                if (visitedNodes.size() >= maxNodes || extractedRecipes.size() >= maxRecipes) {
                    break;
                }
                if (seenMacroIds.add(m.macroKey().macroId()) && isMacroAllowedWithGraph(m, fac, guidance, masked)) {
                    for (ComponentStackKey s : m.workingSeeds().keySet()) {
                        visitedNodes.add(s);
                    }
                    for (var e : m.netDeltaPerIter().entrySet()) {
                        if (e.getValue() < 0L) {
                            visitedNodes.add(e.getKey());
                        }
                    }
                    for (CompiledRecipe inner : m.innerRecipes()) {
                        extractedRecipes.putIfAbsent(inner.compactId(), inner);
                    }
                    candidateMacros.add(m);
                }
            }
        }

        // Pull unowned candidate machine items into the same cone up to maxMachineRecursionDepth.
        boolean allTargetsHaveOwnedProd = true;
        for (TargetDemand td : request.targets()) {
            List<CompiledRecipe> tProds = rankedProducersCache.get(td.resource());
            boolean hasOwned = false;
            if (tProds != null) {
                for (CompiledRecipe tr : tProds) {
                    if (tr.machineRequirement().handCraftable() || isMachineOwned(tr, fac, ownedMachines, ownedCaps)) {
                        hasOwned = true;
                        break;
                    }
                }
            }
            if (!hasOwned) {
                allTargetsHaveOwnedProd = false;
                break;
            }
        }
        int maxMachDepth = Math
                .min(allTargetsHaveOwnedProd ? 2 : 6, Math.max(request.profile().maxMachineRecursionDepth(), 6));
        int maxExpandedMachines = allTargetsHaveOwnedProd ? 8 : 32;
        int perDepthMachRecCap = allTargetsHaveOwnedProd ? 32 : 128;
        Set<MachineEntry> expandedMachines = new HashSet<>();
        for (int depth = 0; depth < maxMachDepth
                && visitedNodes.size() < maxNodes
                && extractedRecipes.size() < maxRecipes; depth++) {
            List<ComponentStackKey> newMachineItems = new ArrayList<>();
            List<CompiledRecipe> sortedRecs = new ArrayList<>(extractedRecipes.values());
            sortedRecs.sort(Comparator.comparingInt(rec -> {
                int best = Integer.MAX_VALUE;
                for (OutputSlot out : rec.outputs()) {
                    int d = nodeDepth.getOrDefault(out.resource(), Integer.MAX_VALUE);
                    if (d < best) best = d;
                }
                return best;
            }));
            for (CompiledRecipe rec : sortedRecs) {
                if (expandedMachines.size() >= maxExpandedMachines) break;
                if (rec.machineRequirement().handCraftable() || isMachineOwned(rec, fac, ownedMachines, ownedCaps)) {
                    continue;
                }
                int picked = 0;
                for (MachineEntry machine : rec.machineRequirement().compatibleMachines()) {
                    if (picked >= 2 || expandedMachines.size() >= maxExpandedMachines) break;
                    if (!guidance.isWillingToBuild(machine)) continue;
                    picked++;
                    if (expandedMachines.add(machine)) {
                        Optional<ComponentStackKey> mkOpt = machine.contentKey();
                        if (mkOpt.isPresent() && visitedNodes.add(mkOpt.get())) {
                            newMachineItems.add(mkOpt.get());
                        }
                    }
                }
            }
            if (newMachineItems.isEmpty()) {
                break;
            }
            ArrayDeque<ComponentStackKey> machQueue = new ArrayDeque<>(newMachineItems);
            Set<ComponentStackKey> seenMachWave = new HashSet<>();
            int machRecipesBudget = Math.min(maxRecipes - extractedRecipes.size(), perDepthMachRecCap);
            int machAdded = 0;
            while (!machQueue.isEmpty() && machAdded < machRecipesBudget && visitedNodes.size() < maxNodes) {
                ComponentStackKey mv = machQueue.poll();
                if (!seenMachWave.add(mv) || guidance.isResourceBanned(mv)) continue;
                if (guidance.isResourceTreatedAsBase(mv)
                        || ((ctx.baseBoundary().activeContractFor(mv).isPresent()
                                || ctx.baseBoundary().isCertifiedNatural(mv))
                                && canAcquireDirectly(mv, waveOracle, ctx, forbidTrips, directAcquireCache))) {
                    continue;
                }
                List<CompiledRecipe> mProds = rankedProducersCache.computeIfAbsent(
                    mv,
                    key -> rankProducers(
                        key,
                        false,
                        ig,
                        fac,
                        guidance,
                        ctx,
                        ownedMachines,
                        ownedCaps,
                        usableMap,
                        linesByRes,
                        masked,
                        Math.min(4, maxProdPerRes),
                        dormantResources,
                        blockingRules
                    )
                );
                if (guidance.isResourceTreatedAsBase(mv)
                        && (mProds.isEmpty() || !guidance.isRecipePinned(mProds.get(0).key()))) {
                    continue;
                }
                int take = Math.min(2, mProds.size());
                for (int i = 0; i < take && machAdded < machRecipesBudget; i++) {
                    CompiledRecipe mr = mProds.get(i);
                    if (extractedRecipes.putIfAbsent(mr.compactId(), mr) == null) {
                        machAdded++;
                        if (ig != null) {
                            enqueueSlotCandidatesFast(
                                ig,
                                mr.compactId(),
                                Math.min(4, highFanoutCap),
                                usableMap,
                                linesByRes,
                                guidance,
                                ctx,
                                oneHopFromStock,
                                oneHopFromPinnedTags,
                                highFanoutCache,
                                highFanoutCapped,
                                visitedNodes,
                                machQueue,
                                maxNodes,
                                nodeDepth,
                                3
                            );
                        } else {
                            for (InputSlot slot : mr.inputs()) {
                                enqueueSlotGeneric(
                                    slot,
                                    Math.min(4, highFanoutCap),
                                    usableMap,
                                    linesByRes,
                                    guidance,
                                    highFanoutCapped,
                                    visitedNodes,
                                    machQueue,
                                    maxNodes,
                                    nodeDepth,
                                    3
                                );
                            }
                            for (CatalystSlot cat : mr.catalysts()) {
                                for (ComponentStackKey c : cat.candidates()) {
                                    if (visitedNodes.size() < maxNodes && visitedNodes.add(c)) {
                                        machQueue.add(c);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Ensure all outputs of extracted recipes are present in visitedNodes so CSR indices are closed.
        for (CompiledRecipe r : extractedRecipes.values()) {
            for (OutputSlot out : r.outputs()) {
                visitedNodes.add(out.resource());
            }
        }

        // Phase 2: Multi-hop live-inventory propagation for predicate-backed input/catalyst slots.
        Set<ComponentStackKey> dynamicPool = Set.of();
        if (!usableMap.isEmpty()) {
            LinkedHashSet<ComponentStackKey> pool = new LinkedHashSet<>(usableMap.size());
            for (ComponentStackKey stockKey : usableMap.keySet()) {
                if (!guidance.isResourceBanned(stockKey)) {
                    pool.add(stockKey);
                }
            }
            Map<ComponentStackKey, List<CompiledRecipe>> unlockedProducers = null;
            if (ig != null && ig.dynamicPredicateRecipeCount() > 0 && !pool.isEmpty()) {
                unlockedProducers = propagateDynamicInventoryRecipes(graph, ig, fac, pool, guidance);
            }

            // Backward-pull any dynamically unlocked upstream producer whose output satisfies a
            // predicate slot in an extracted recipe, closing multi-hop live-inventory complex chains.
            boolean pulled = true;
            while (pulled) {
                pulled = false;
                List<CompiledRecipe> snapshot = List.copyOf(extractedRecipes.values());
                for (CompiledRecipe r : snapshot) {
                    for (InputSlot slot : r.inputs()) {
                        if (slot.predicate().isPresent()) {
                            SlotResourcePredicate pred = slot.predicate().get();
                            for (ComponentStackKey key : pool) {
                                if (pred.matches(key)) {
                                    visitedNodes.add(key);
                                    if (unlockedProducers != null) {
                                        pulled |= pullUnlockedProducers(key, unlockedProducers, extractedRecipes, visitedNodes, maxRecipes);
                                    }
                                }
                            }
                        }
                    }
                    for (CatalystSlot cat : r.catalysts()) {
                        if (cat.predicate().isPresent()) {
                            SlotResourcePredicate pred = cat.predicate().get();
                            for (ComponentStackKey key : pool) {
                                if (pred.matches(key)) {
                                    visitedNodes.add(key);
                                    if (unlockedProducers != null) {
                                        pulled |= pullUnlockedProducers(key, unlockedProducers, extractedRecipes, visitedNodes, maxRecipes);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            dynamicPool = pool;
        }

        // 2. Build dense canonical local IDs for resources and recipes.
        ComponentStackKey[] resKeys = visitedNodes.toArray(new ComponentStackKey[0]);
        Arrays.sort(resKeys);
        int nodeCount = resKeys.length;
        Map<ComponentStackKey, Integer> localByKey = new HashMap<>((int) (nodeCount / 0.7) + 16);
        int[] resGlobalId = new int[nodeCount];
        IntIntMap localByGlobalRes = new IntIntMap(nodeCount);
        ResourceDictionary dict = ig != null ? ig.resourceDict() : null;
        for (int u = 0; u < nodeCount; u++) {
            localByKey.put(resKeys[u], u);
            if (dict != null) {
                int gid = dict.idOf(resKeys[u]);
                resGlobalId[u] = gid;
                if (gid >= 0) {
                    localByGlobalRes.put(gid, u);
                }
            } else {
                resGlobalId[u] = -1;
            }
        }

        CompiledRecipe[] recObjects = extractedRecipes.values().toArray(new CompiledRecipe[0]);
        Arrays.sort(recObjects, Comparator.comparingInt(CompiledRecipe::compactId));
        int recipeCount = recObjects.length;
        int[] recCompactId = new int[recipeCount];
        IntIntMap localByCompactId = new IntIntMap(recipeCount);
        RecipeRole[] recRole = new RecipeRole[recipeCount];
        RecipeAdvisory[] recAdvisory = new RecipeAdvisory[recipeCount];
        boolean[] recPinned = new boolean[recipeCount];
        boolean[] recHandCraftable = new boolean[recipeCount];
        MachineCapabilityId[] recCapability = new MachineCapabilityId[recipeCount];
        @SuppressWarnings("unchecked")
        List<MachineEntry>[] recCompatMachines = (List<MachineEntry>[]) new List<?>[recipeCount];

        for (int r = 0; r < recipeCount; r++) {
            CompiledRecipe rec = recObjects[r];
            recCompactId[r] = rec.compactId();
            localByCompactId.put(rec.compactId(), r);
            recRole[r] = rec.role();
            recAdvisory[r] = rec.advisory();
            recPinned[r] = guidance.isRecipePinned(rec.key());
            recHandCraftable[r] = rec.machineRequirement().handCraftable();
            recCapability[r] = rec.machineRequirement().capabilityId().orElse(null);
            recCompatMachines[r] = rec.machineRequirement().compatibleMachines();
        }

        // 3. Populate per-resource context arrays (stock, lines, base, dormant, oracle).
        AcquisitionOracle effectiveOracle = ctx.acquisitionOracle();
        if (effectiveOracle instanceof DefaultAcquisitionOracle dao) {
            effectiveOracle = dao.withGuidance(guidance).withDormantResources(dormantResources);
        }

        long[] usableStock = new long[nodeCount];
        boolean[] freeBase = new boolean[nodeCount];
        boolean[] dormantArr = new boolean[nodeCount];
        boolean[] bannedRes = new boolean[nodeCount];
        AcquisitionOption[] acqOpts = new AcquisitionOption[nodeCount];
        AutomatedLine[] bestLines = new AutomatedLine[nodeCount];
        @SuppressWarnings("unchecked")
        List<AutomatedLine>[] allLinesArr = (List<AutomatedLine>[]) new List<?>[nodeCount];

        for (int u = 0; u < nodeCount; u++) {
            ComponentStackKey rk = resKeys[u];
            bannedRes[u] = guidance.isResourceBanned(rk);
            usableStock[u] = usableMap.getOrDefault(rk, 0L);
            freeBase[u] = guidance.isResourceTreatedAsBase(rk);
            dormantArr[u] = dormantResources.contains(rk);

            List<AutomatedLine> lines = linesByRes.get(rk);
            if (lines != null && !lines.isEmpty()) {
                allLinesArr[u] = List.copyOf(lines);
                AutomatedLine best = lines.get(0);
                for (int i = 1; i < lines.size(); i++) {
                    AutomatedLine c = lines.get(i);
                    if (c.humanAttentionSecondsPerPull() < best.humanAttentionSecondsPerPull()
                            || (c.humanAttentionSecondsPerPull() == best.humanAttentionSecondsPerPull()
                                    && c.throughputPerMinute() > best.throughputPerMinute())) {
                        best = c;
                    }
                }
                bestLines[u] = best;
            } else {
                allLinesArr[u] = List.of();
            }

            if (!bannedRes[u]) {
                Optional<CostVector> override = guidance.overriddenUnitCost(rk);
                AcquisitionOption opt;
                if (override.isPresent()) {
                    opt = DefaultAcquisitionOracle
                            .fromUnitCost(override.get(), DefaultAcquisitionOracle.keyOverride);
                } else if (freeBase[u]) {
                    opt = new AcquisitionOption(
                        AcquisitionKind.baseSupply,
                        0.0,
                        0.0,
                        0.0,
                        0.0,
                        DefaultAcquisitionOracle.keyFree
                    );
                } else {
                    opt = effectiveOracle.assess(rk, 1L, ctx.progression()).orElse(null);
                }
                if (opt != null && forbidTrips && opt.requiresFieldTrip()) {
                    opt = null;
                }
                acqOpts[u] = opt;
            }
        }

        // 4. Incremental O(|E_cone|) Acquisition Stratification (A4/A5).
        // Build compact local slot/catalyst/output structures for stratification.
        int totalInSlots = 0, totalCatSlots = 0, totalOuts = 0;
        for (int r = 0; r < recipeCount; r++) {
            totalInSlots += recObjects[r].inputs().size();
            totalCatSlots += recObjects[r].catalysts().size();
            totalOuts += recObjects[r].outputs().size();
        }
        int totalStratSlots = totalInSlots + totalCatSlots;
        int[] stratSlotStart = new int[recipeCount + 1];
        int[] initialUnmetSlots = new int[recipeCount];

        // Local candidate lists per strat-slot (filtered to in-cone & non-banned & HARD_PIN tag rule).
        int[][] stratSlotCands = new int[totalStratSlots][];
        int[] outStart = new int[recipeCount + 1];
        int[] outRes = new int[totalOuts];
        long[] outAmount = new long[totalOuts];

        // Count consumer occurrences to build local (u -> stratSlot) CSR.
        int[] resToSlotCount = new int[nodeCount];
        int slotCur = 0;
        int outCur = 0;

        for (int r = 0; r < recipeCount; r++) {
            CompiledRecipe rec = recObjects[r];
            stratSlotStart[r] = slotCur;
            int unmet = 0;
            for (InputSlot slot : rec.inputs()) {
                int[] cands = resolveLocalCandidates(
                    slot.tagKey().orElse(null),
                    slot.candidates(),
                    slot.predicate().orElse(null),
                    dynamicPool,
                    localByKey,
                    bannedRes,
                    guidance
                );
                stratSlotCands[slotCur] = cands;
                for (int u : cands) {
                    resToSlotCount[u]++;
                }
                unmet++;
                slotCur++;
            }
            for (CatalystSlot cat : rec.catalysts()) {
                int[] cands = resolveLocalCandidates(
                    null,
                    cat.candidates(),
                    cat.predicate().orElse(null),
                    dynamicPool,
                    localByKey,
                    bannedRes,
                    guidance
                );
                stratSlotCands[slotCur] = cands;
                for (int u : cands) {
                    resToSlotCount[u]++;
                }
                unmet++;
                slotCur++;
            }
            initialUnmetSlots[r] = unmet;

            outStart[r] = outCur;
            for (OutputSlot o : rec.outputs()) {
                outRes[outCur] = Objects.requireNonNull(localByKey.get(o.resource()));
                outAmount[outCur] = o.amountPerBatch();
                outCur++;
            }
        }
        stratSlotStart[recipeCount] = slotCur;
        outStart[recipeCount] = outCur;

        int[] resToSlotStart = new int[nodeCount + 1];
        for (int u = 0; u < nodeCount; u++) {
            resToSlotStart[u + 1] = resToSlotStart[u] + resToSlotCount[u];
        }
        int[] resToSlotId = new int[resToSlotStart[nodeCount]];
        int[] resToSlotRec = new int[resToSlotStart[nodeCount]];
        int[] resToSlotCursor = Arrays.copyOf(resToSlotStart, nodeCount);

        for (int r = 0; r < recipeCount; r++) {
            for (int ss = stratSlotStart[r]; ss < stratSlotStart[r + 1]; ss++) {
                for (int u : stratSlotCands[ss]) {
                    int pos = resToSlotCursor[u]++;
                    resToSlotId[pos] = ss;
                    resToSlotRec[pos] = r;
                }
            }
        }

        // Weighted tier step per recipe so unowned-machine shortcuts never undercut owned-machine vanilla chains.
        int[] recTierStep = new int[recipeCount];
        for (int r = 0; r < recipeCount; r++) {
            int step = 1;
            if (!recHandCraftable[r] && !isMachineOwned(recObjects[r], fac, ownedMachines, ownedCaps)) {
                step += 9;
            }
            if (recAdvisory[r] == RecipeAdvisory.discouraged) {
                step += 20;
            } else if (recAdvisory[r] == RecipeAdvisory.lastResort) {
                step += 100;
            }
            recTierStep[r] = step;
        }

        boolean anyUsableStock = false;
        for (int u = 0; u < nodeCount; u++) {
            if (!bannedRes[u] && usableStock[u] > 0L) {
                anyUsableStock = true;
                break;
            }
        }

        // Reachability stratification (includes finite usableStock so stocked-only rare items remain reachable).
        StratificationResult reachStrat = runStratification(
            nodeCount,
            recipeCount,
            totalStratSlots,
            bannedRes,
            usableStock,
            bestLines,
            freeBase,
            acqOpts,
            true,
            stratSlotStart,
            initialUnmetSlots,
            outStart,
            outRes,
            resToSlotStart,
            resToSlotId,
            resToSlotRec,
            recTierStep,
            candidateMacros,
            localByKey
        );
        int[] tier = reachStrat.tier();
        int[] slotMinTier = reachStrat.slotMinTier();
        int[] unmetSlots = reachStrat.unmetSlots();

        // Replenishable supply stratification (excludes finite usableStock so partial inventory stock on an
        // SCC member never crushes psi to 0 and deactivates all its legitimate producers).
        StratificationResult supplyStrat = anyUsableStock
                ? runStratification(
                    nodeCount,
                    recipeCount,
                    totalStratSlots,
                    bannedRes,
                    usableStock,
                    bestLines,
                    freeBase,
                    acqOpts,
                    false,
                    stratSlotStart,
                    initialUnmetSlots,
                    outStart,
                    outRes,
                    resToSlotStart,
                    resToSlotId,
                    resToSlotRec,
                    recTierStep,
                    candidateMacros,
                    localByKey
                )
                : reachStrat;
        int[] supplyTier = supplyStrat.tier();
        int[] supplySlotMinTier = supplyStrat.slotMinTier();
        int[] supplyUnmetSlots = supplyStrat.unmetSlots();

        // 5. Binding-level monotonicity & active recipe classification.
        byte[] recActive = new byte[recipeCount];
        int[] recPsi = new int[recipeCount];
        Arrays.fill(recPsi, ConeModel.infTier);
        boolean[] recUseSupplyMono = new boolean[recipeCount];
        boolean[] hasActiveProducer = new boolean[nodeCount];
        boolean[] isCoproduced = new boolean[nodeCount];
        boolean[] outMonotoneValid = new boolean[totalOuts];

        for (int r = 0; r < recipeCount; r++) {
            if (unmetSlots[r] > 0) {
                continue;
            }
            int minTierOut = ConeModel.infTier;
            int minSupplyTierOut = ConeModel.infTier;
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                int v = outRes[oi];
                if (tier[v] < minTierOut) minTierOut = tier[v];
                if (supplyTier[v] < minSupplyTierOut) minSupplyTierOut = supplyTier[v];
            }
            if (minTierOut >= ConeModel.infTier) {
                continue;
            }
            boolean useSupplyMono = minSupplyTierOut < ConeModel.infTier && supplyUnmetSlots[r] == 0;
            int[] monoNodeTier = useSupplyMono ? supplyTier : tier;
            int[] monoSlotMinTier = useSupplyMono ? supplySlotMinTier : slotMinTier;
            recUseSupplyMono[r] = useSupplyMono;

            boolean pinned = recPinned[r];
            boolean reversible = recObjects[r].isReversibleConversion();
            int inCount = recObjects[r].inputs().size();
            int baseSS = stratSlotStart[r];

            int maxInTier = -1;
            for (int i = 0; i < inCount; i++) {
                int st = monoSlotMinTier[baseSS + i];
                if (st > maxInTier) {
                    maxInTier = st;
                }
            }

            // Per-output monotonicity: a multi-output recipe returning a low-tier container/byproduct
            // (e.g. glass_bottle/bucket at tier 0) alongside a higher-tier product (e.g. tier 20)
            // remains active for the higher-tier output without creating a cycle on the low-tier output.
            boolean anyMonotoneOut = false;
            int bestMonoPsi = -1;
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                int v = outRes[oi];
                int vt = monoNodeTier[v];
                boolean inScc = graph.sccTopology().isInNonTrivialScc(resKeys[v]);
                boolean valid = pinned || !inScc || (vt < ConeModel.infTier && maxInTier < vt);
                outMonotoneValid[oi] = valid;
                if (valid) {
                    anyMonotoneOut = true;
                    if (vt < ConeModel.infTier && vt > bestMonoPsi) {
                        bestMonoPsi = vt;
                    }
                }
            }
            recPsi[r] = bestMonoPsi >= 0 ? bestMonoPsi : (useSupplyMono ? minSupplyTierOut : minTierOut);

            if (reversible) {
                boolean inputHasStockOrLine = false;
                if (inCount >= 1) {
                    for (int u : stratSlotCands[baseSS]) {
                        if (usableStock[u] > 0L || bestLines[u] != null) {
                            inputHasStockOrLine = true;
                            break;
                        }
                    }
                }
                byte mode = ConeModel.activeNone;
                if (inputHasStockOrLine) {
                    mode |= ConeModel.activeConvert;
                }
                if (anyMonotoneOut || pinned) {
                    mode |= ConeModel.activeStandard;
                }
                recActive[r] = mode;
            } else {
                if (anyMonotoneOut || pinned) {
                    recActive[r] = ConeModel.activeStandard;
                }
            }

            if (recActive[r] != ConeModel.activeNone) {
                int oCnt = outStart[r + 1] - outStart[r];
                boolean isConvert = (recActive[r] & ConeModel.activeConvert) != 0;
                for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                    if (!isConvert && !outMonotoneValid[oi]) {
                        continue;
                    }
                    int v = outRes[oi];
                    hasActiveProducer[v] = true;
                    if (oCnt > 1) {
                        isCoproduced[v] = true;
                    }
                }
            }
        }

        // 5b. Non-monotone LP-eligible recipe flags (retains SCC closing edges and sourceless cycles).
        boolean[] lpRecActive = new boolean[recipeCount];
        boolean[] hasLpProducer = new boolean[nodeCount];
        for (int r = 0; r < recipeCount; r++) {
            if (outStart[r + 1] <= outStart[r]) {
                continue;
            }
            boolean allSlotsHaveCand = true;
            for (int ss = stratSlotStart[r]; ss < stratSlotStart[r + 1]; ss++) {
                if (stratSlotCands[ss].length == 0) {
                    allSlotsHaveCand = false;
                    break;
                }
            }
            if (!allSlotsHaveCand) {
                continue;
            }
            lpRecActive[r] = true;
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                hasLpProducer[outRes[oi]] = true;
            }
        }

        // 6. Memoized OR-slot quotient (A3) + binding-level monotone filtering.
        String[] leafSigMemo = new String[nodeCount];
        boolean[] isSingletonRes = new boolean[nodeCount];
        boolean[] isLpSingletonRes = new boolean[nodeCount];
        for (int u = 0; u < nodeCount; u++) {
            boolean baseSingle = usableStock[u] > 0L
                    || bestLines[u] != null
                    || hasActiveProducer[u]
                    || isCoproduced[u]
                    || guidanceTouchedRes.contains(resKeys[u])
                    || acqOpts[u] == null;
            isSingletonRes[u] = baseSingle;
            isLpSingletonRes[u] = baseSingle || hasLpProducer[u];
            if (!baseSingle) {
                CostVector unitCost = StepCosts.acquireCost(resKeys[u], acqOpts[u], 1L, freeBase[u]);
                leafSigMemo[u] = unitCost.quantizedSignature();
            }
        }

        int[] inStart = new int[recipeCount + 1];
        int[] inSlotIndex = new int[totalInSlots];
        long[] inAmount = new long[totalInSlots];
        @Nullable
        TagKey<?>[] inTag = new TagKey<?>[totalInSlots];
        SlotMatchMode[] inMatchMode = new SlotMatchMode[totalInSlots];
        int[] inOrigCandCount = new int[totalInSlots];
        int[] inClassStart = new int[totalInSlots + 1];
        int[] lpInClassStart = new int[totalInSlots + 1];

        IntList classRepList = new IntList(totalInSlots * 2);
        IntList classMemStartList = new IntList(totalInSlots * 2);
        IntList classMemResList = new IntList(totalInSlots * 4);
        IntList lpClassRepList = new IntList(totalInSlots * 2);
        IntList lpClassMemStartList = new IntList(totalInSlots * 2);
        IntList lpClassMemResList = new IntList(totalInSlots * 4);
        int collapsedOr = 0;

        int inCur = 0;
        for (int r = 0; r < recipeCount; r++) {
            CompiledRecipe rec = recObjects[r];
            inStart[r] = inCur;
            boolean enforceMonotone = !recPinned[r] && isStandardActiveOrAnyScc(rec, r, recActive, graph);
            int psi = recPsi[r];
            int baseSS = stratSlotStart[r];

            for (int i = 0; i < rec.inputs().size(); i++) {
                InputSlot slot = rec.inputs().get(i);
                inSlotIndex[inCur] = slot.slotIndex();
                inAmount[inCur] = slot.amountPerBatch();
                inTag[inCur] = slot.tagKey().orElse(null);
                inMatchMode[inCur] = slot.matchMode();
                inOrigCandCount[inCur] = Math.max(slot.candidates().size(), stratSlotCands[baseSS + i].length);
                inClassStart[inCur] = classRepList.size();
                lpInClassStart[inCur] = lpClassRepList.size();

                int[] rawLocal = stratSlotCands[baseSS + i];
                TagKey<?> tag = inTag[inCur];
                ComponentStackKey prefTag = tag != null ? guidance.preferredTagMember(tag).orElse(null) : null;
                if (recActive[r] != ConeModel.activeNone && rawLocal.length > 0) {
                    // Filter to reachable & (when in SCC and not convert-only) monotone candidates.
                    boolean requireMono = enforceMonotone && recActive[r] == ConeModel.activeStandard;
                    int[] monoNodeTier = recUseSupplyMono[r] ? supplyTier : tier;
                    int[] filtered = requireMono
                            ? filterReachableMonotone(rawLocal, tier, monoNodeTier, psi)
                            : filterReachable(rawLocal, tier, ConeModel.infTier);
                    if (filtered.length == 0 && recActive[r] != ConeModel.activeNone) {
                        filtered = filterReachable(rawLocal, tier, ConeModel.infTier);
                    }
                    collapsedOr += buildQuotientClasses(
                        filtered,
                        prefTag,
                        isSingletonRes,
                        leafSigMemo,
                        ig,
                        resGlobalId,
                        classRepList,
                        classMemStartList,
                        classMemResList
                    );
                }
                if (lpRecActive[r] && rawLocal.length > 0) {
                    buildQuotientClasses(
                        rawLocal,
                        prefTag,
                        isLpSingletonRes,
                        leafSigMemo,
                        ig,
                        resGlobalId,
                        lpClassRepList,
                        lpClassMemStartList,
                        lpClassMemResList
                    );
                }
                inCur++;
            }
        }
        inStart[recipeCount] = inCur;
        inClassStart[inCur] = classRepList.size();
        classMemStartList.add(classMemResList.size());
        lpInClassStart[inCur] = lpClassRepList.size();
        lpClassMemStartList.add(lpClassMemResList.size());

        // Pack catalysts CSR.
        int[] catStart = new int[recipeCount + 1];
        int[] catSlotIndex = new int[totalCatSlots];
        int[] catDurCost = new int[totalCatSlots];
        int[] catMaxDur = new int[totalCatSlots];
        int[] catCandStart = new int[totalCatSlots + 1];
        int[] lpCatCandStart = new int[totalCatSlots + 1];
        IntList catCandResList = new IntList(totalCatSlots * 2);
        IntList lpCatCandResList = new IntList(totalCatSlots * 2);
        int catCur = 0;
        for (int r = 0; r < recipeCount; r++) {
            CompiledRecipe rec = recObjects[r];
            catStart[r] = catCur;
            int baseCatSS = stratSlotStart[r] + rec.inputs().size();
            for (int i = 0; i < rec.catalysts().size(); i++) {
                CatalystSlot cat = rec.catalysts().get(i);
                catSlotIndex[catCur] = cat.slotIndex();
                catDurCost[catCur] = cat.durabilityCostPerBatch();
                catMaxDur[catCur] = cat.maxDurability();
                catCandStart[catCur] = catCandResList.size();
                lpCatCandStart[catCur] = lpCatCandResList.size();
                for (int u : stratSlotCands[baseCatSS + i]) {
                    if (tier[u] < ConeModel.infTier) {
                        catCandResList.add(u);
                    }
                    lpCatCandResList.add(u);
                }
                catCur++;
            }
        }
        catStart[recipeCount] = catCur;
        catCandStart[catCur] = catCandResList.size();
        lpCatCandStart[catCur] = lpCatCandResList.size();

        // 7. Build local Producer CSR (ordered by rank per output resource).
        List<List<Integer>> localProds = new ArrayList<>(nodeCount);
        for (int u = 0; u < nodeCount; u++) {
            localProds.add(new ArrayList<>(2));
        }
        for (int r = 0; r < recipeCount; r++) {
            if (recActive[r] == ConeModel.activeNone) continue;
            boolean isConvert = (recActive[r] & ConeModel.activeConvert) != 0;
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                if (!isConvert && !outMonotoneValid[oi]) continue;
                localProds.get(outRes[oi]).add(r);
            }
        }
        int[] prodStart = new int[nodeCount + 1];
        for (int u = 0; u < nodeCount; u++) {
            List<Integer> list = localProds.get(u);
            if (list.size() > 1) {
                list.sort(
                    (a, b) -> compareLocalProducers(
                        a,
                        b,
                        recPinned,
                        recAdvisory,
                        recHandCraftable,
                        recCapability,
                        recCompatMachines,
                        recObjects,
                        ownedMachines,
                        ownedCaps
                    )
                );
            }
            prodStart[u + 1] = prodStart[u] + list.size();
        }
        int[] prodRecipe = new int[prodStart[nodeCount]];
        for (int u = 0; u < nodeCount; u++) {
            List<Integer> list = localProds.get(u);
            int p = prodStart[u];
            for (int i = 0; i < list.size(); i++) {
                prodRecipe[p + i] = list.get(i);
            }
        }

        // Index active cycle macros by local positive output resource.
        List<CompiledCycleMacro> activeMacros = new ArrayList<>();
        Map<Integer, List<CompiledCycleMacro>> macrosByLocalOut = new HashMap<>();
        for (CompiledCycleMacro m : candidateMacros) {
            boolean feasible = true;
            for (ComponentStackKey s : m.workingSeeds().keySet()) {
                Integer lu = localByKey.get(s);
                if (lu == null || tier[lu] >= ConeModel.infTier) {
                    feasible = false;
                    break;
                }
            }
            if (!feasible) continue;
            for (var e : m.netDeltaPerIter().entrySet()) {
                if (e.getValue() < 0L) {
                    Integer lu = localByKey.get(e.getKey());
                    if (lu == null || tier[lu] >= ConeModel.infTier) {
                        feasible = false;
                        break;
                    }
                }
            }
            if (!feasible) continue;
            activeMacros.add(m);
            for (var e : m.netDeltaPerIter().entrySet()) {
                if (e.getValue() > 0L) {
                    Integer lo = localByKey.get(e.getKey());
                    if (lo != null) {
                        macrosByLocalOut.computeIfAbsent(lo, ignored -> new ArrayList<>(2)).add(m);
                    }
                }
            }
        }
        activeMacros.sort(Comparator.comparing(CompiledCycleMacro::macroKey));

        // 8. Detect CoupledComponents (for QuerySubgraph diagnostics & Stage 2 metadata).
        List<CoupledComponent> coupled = detectCoupledComponents(
            nodeCount,
            resKeys,
            prodStart,
            prodRecipe,
            recObjects,
            recActive,
            recHandCraftable,
            recCapability,
            recCompatMachines,
            ownedMachines,
            ownedCaps,
            usableStock
        );

        return new ConeModel(
            graph,
            resKeys,
            resGlobalId,
            localByKey,
            localByGlobalRes,
            tier,
            usableStock,
            freeBase,
            dormantArr,
            bannedRes,
            acqOpts,
            bestLines,
            allLinesArr,
            recCompactId,
            recObjects,
            localByCompactId,
            recRole,
            recAdvisory,
            recPinned,
            recHandCraftable,
            recCapability,
            recCompatMachines,
            recActive,
            recPsi,
            lpRecActive,
            inStart,
            inSlotIndex,
            inAmount,
            inTag,
            inMatchMode,
            inOrigCandCount,
            inClassStart,
            classRepList.toArray(),
            classMemStartList.toArray(),
            classMemResList.toArray(),
            lpInClassStart,
            lpClassRepList.toArray(),
            lpClassMemStartList.toArray(),
            lpClassMemResList.toArray(),
            catStart,
            catSlotIndex,
            catDurCost,
            catMaxDur,
            catCandStart,
            catCandResList.toArray(),
            lpCatCandStart,
            lpCatCandResList.toArray(),
            outStart,
            outRes,
            outAmount,
            prodStart,
            prodRecipe,
            List.copyOf(activeMacros),
            macrosByLocalOut,
            coupled,
            collapsedOr,
            truncated,
            Collections.unmodifiableSet(dormantResources),
            blockingRules
        );
    }

    /**
     * Returns true when a reversible conversion packs multiple units into fewer units
     * (e.g., 9 ingots -> 1 block or 9 blocks -> 1 compressed 1x block). Packing moves down
     * the compression ladder toward base inputs and must remain eligible even when modded
     * non-reversible recipes also exist for the same storage block.
     */
    private static boolean isReversiblePackingUp(CompiledRecipe r) {
        if (r.inputs().isEmpty() || r.outputs().size() != 1) {
            return false;
        }
        long totalIn = 0L;
        for (InputSlot s : r.inputs()) {
            totalIn += s.amountPerBatch();
        }
        return totalIn > r.outputs().get(0).amountPerBatch();
    }

    private static Set<ComponentStackKey> collectPinnedRecipeOutputs(
        CompiledRecipeGraph graph,
        HumanGuidanceView guidance,
        Set<ComponentStackKey> targetSet
    ) {
        Set<ComponentStackKey> out = null;
        for (GuidanceRule rule : guidance.allRules()) {
            if (!(rule instanceof RecipeRule rr) || rr.strength() != RuleStrength.hardPin) {
                continue;
            }
            if (!guidance.isRecipePinned(rr.recipeKey())) {
                continue;
            }
            Optional<CompiledRecipe> recOpt = graph.recipeByKey(rr.recipeKey());
            if (recOpt.isEmpty()) {
                continue;
            }
            CompiledRecipe rec = recOpt.get();
            for (OutputSlot slot : rec.outputs()) {
                ComponentStackKey rk = slot.resource();
                if (isExclusivePinForOutput(rec, rk, targetSet.contains(rk))) {
                    if (out == null) {
                        out = new HashSet<>(4);
                    }
                    out.add(rk);
                }
            }
        }
        return out == null ? Set.of() : out;
    }

    private static boolean isExclusivePinForOutput(
        CompiledRecipe r,
        ComponentStackKey output,
        boolean isDirectTarget
    ) {
        List<OutputSlot> outs = r.outputs();
        if (outs.isEmpty()) {
            return false;
        }
        return outs.size() == 1 || isDirectTarget;
    }

    private static boolean canAcquireDirectly(
        ComponentStackKey key,
        AcquisitionOracle oracle,
        PlanningContext ctx,
        boolean forbidTrips,
        Map<ComponentStackKey, Boolean> cache
    ) {
        return cache.computeIfAbsent(
            key,
            rk -> oracle.assess(rk, 1L, ctx.progression())
                    .filter(opt -> !(forbidTrips && opt.requiresFieldTrip()))
                    .isPresent()
        );
    }

    private List<CompiledRecipe> rankProducers(
        ComponentStackKey target,
        boolean isDirectTarget,
        @Nullable IndexedRecipeGraph ig,
        FacilitySnapshot fac,
        HumanGuidanceView guidance,
        PlanningContext ctx,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        Set<Integer> masked,
        int maxProdPerRes,
        Set<ComponentStackKey> dormantResources,
        Map<ComponentStackKey, Set<String>> blockingRules
    ) {
        List<CompiledRecipe> allProds = graph.producersOf(target);
        if (allProds.isEmpty()) {
            return List.of();
        }
        List<CompiledRecipe> standardEligible = new ArrayList<>(Math.min(allProds.size(), maxProdPerRes * 2));
        List<CompiledRecipe> unstockedReversible = null;
        boolean anyBlockedByHuman = false;
        boolean anyBlockedBySystemOptIn = false;

        for (CompiledRecipe r : allProds) {
            if (masked.contains(r.compactId())) {
                anyBlockedByHuman = true;
                continue;
            }
            if (guidance.isRecipeBanned(r.key())) {
                anyBlockedByHuman = true;
                recordRecipeBan(target, r.key(), guidance, blockingRules);
                continue;
            }
            if (isDirectTarget && guidance.isRecipeBannedForTarget(target, r.key())) {
                anyBlockedByHuman = true;
                recordCycleBreakBan(target, r.key(), guidance, blockingRules);
                continue;
            }
            Namespace sysId = r.key().systemId();
            SystemAdmission adm = graph.admissionOf(sysId);
            boolean unlocked = fac.unlockedSystems().contains(sysId);
            if (!guidance.isSystemEnabled(sysId, adm, unlocked)) {
                if (adm == SystemAdmission.optInOnly && !unlocked) {
                    anyBlockedBySystemOptIn = true;
                } else {
                    anyBlockedByHuman = true;
                    recordSystemBan(target, sysId, guidance, blockingRules);
                }
                continue;
            }
            if (!r.machineRequirement().handCraftable()
                    && !canUseOrBuildMachine(r, fac, ownedMachines, ownedCaps, guidance)) {
                anyBlockedByHuman = true;
                recordMachineBan(target, r, guidance, blockingRules);
                continue;
            }
            if (r.isReversibleConversion()
                    && !isReversiblePackingUp(r)
                    && !isDirectTarget
                    && !guidance.isRecipePinned(r.key())
                    && !hasStockedOrLineInput(r, usableMap, linesByRes)) {
                if (unstockedReversible == null) {
                    unstockedReversible = new ArrayList<>(4);
                }
                unstockedReversible.add(r);
                continue;
            }
            standardEligible.add(r);
        }

        // Fall back to unstocked reversible recipes only when no standard producer exists (e.g. iron_block).
        List<CompiledRecipe> eligible = !standardEligible.isEmpty()
                ? standardEligible
                : (unstockedReversible != null ? unstockedReversible : List.of());

        if (eligible.isEmpty()) {
            if (!isDirectTarget && anyBlockedBySystemOptIn && !anyBlockedByHuman) {
                dormantResources.add(target);
            }
            return List.of();
        }

        List<CompiledRecipe> exclusivePinned = null;
        for (CompiledRecipe r : eligible) {
            if (guidance.isRecipePinned(r.key()) && isExclusivePinForOutput(r, target, isDirectTarget)) {
                if (exclusivePinned == null) {
                    exclusivePinned = new ArrayList<>(2);
                }
                exclusivePinned.add(r);
            }
        }
        if (exclusivePinned != null) {
            eligible = exclusivePinned;
        }

        var scc = graph.sccTopology();
        int targetSccId = (scc != null && scc.isInNonTrivialScc(target)) ? scc.sccIdOf(target) : -1;

        eligible.sort((a, b) -> {
            boolean pa = guidance.isRecipePinned(a.key());
            boolean pb = guidance.isRecipePinned(b.key());
            if (pa != pb) return pa ? -1 : 1;
            int advA = pa ? 0 : a.advisory().ordinal();
            int advB = pb ? 0 : b.advisory().ordinal();
            if (advA != advB) return Integer.compare(advA, advB);
            int intraA = isIntraSccCycleWithoutStock(a, scc, targetSccId, usableMap, linesByRes) ? 1 : 0;
            int intraB = isIntraSccCycleWithoutStock(b, scc, targetSccId, usableMap, linesByRes) ? 1 : 0;
            if (intraA != intraB) return Integer.compare(intraA, intraB);
            int revA = a.isReversibleConversion() ? 1 : 0;
            int revB = b.isReversibleConversion() ? 1 : 0;
            if (revA != revB) return Integer.compare(revA, revB);
            int ownA = isMachineOwned(a, fac, ownedMachines, ownedCaps) ? 0 : 1;
            int ownB = isMachineOwned(b, fac, ownedMachines, ownedCaps) ? 0 : 1;
            if (ownA != ownB) return Integer.compare(ownA, ownB);
            int fidA = a.isSuspiciousJei() ? 1 : 0;
            int fidB = b.isSuspiciousJei() ? 1 : 0;
            if (fidA != fidB) return Integer.compare(fidA, fidB);
            int sysA = SystemCostTiers.systemPriority(a.systemTags());
            int sysB = SystemCostTiers.systemPriority(b.systemTags());
            if (sysA != sysB) return Integer.compare(sysA, sysB);
            if (intraA == 1 && intraB == 1 && targetSccId >= 0 && scc != null) {
                int multiOutA = a.outputs().size() > 1 ? 1 : 0;
                int multiOutB = b.outputs().size() > 1 ? 1 : 0;
                if (multiOutA != multiOutB) return Integer.compare(multiOutA, multiOutB);
                int sccInA = countIntraSccUnstockedInputs(a, scc, targetSccId, usableMap, linesByRes);
                int sccInB = countIntraSccUnstockedInputs(b, scc, targetSccId, usableMap, linesByRes);
                if (sccInA != sccInB) return Integer.compare(sccInA, sccInB);
            }
            int easyA = hasDirectNaturalOrBaseInputs(a, ctx, usableMap, linesByRes) ? 0 : 1;
            int easyB = hasDirectNaturalOrBaseInputs(b, ctx, usableMap, linesByRes) ? 0 : 1;
            if (easyA != easyB) return Integer.compare(easyA, easyB);
            int inA = a.inputs().size();
            int inB = b.inputs().size();
            if (inA != inB) return Integer.compare(inA, inB);
            return Integer.compare(a.compactId(), b.compactId());
        });

        // Diversify recipes across distinct recipe systems within equal quality tiers so one
        // alphabetically-first system (e.g. blasting ore variants) never crowds out alternatives (e.g. smelting).
        if (eligible.size() > 2) {
            eligible = diversifyBySystemWithinTier(
                eligible,
                scc,
                targetSccId,
                usableMap,
                linesByRes,
                fac,
                guidance,
                ownedMachines,
                ownedCaps
            );
        }

        if (eligible.size() <= maxProdPerRes) {
            return eligible;
        }
        List<CompiledRecipe> capped = new ArrayList<>(maxProdPerRes);
        int advCount = 0;
        for (CompiledRecipe r : eligible) {
            boolean pinned = guidance.isRecipePinned(r.key());
            if (pinned) {
                capped.add(r);
                continue;
            }
            if (capped.size() >= maxProdPerRes) {
                break;
            }
            if (r.advisory() != RecipeAdvisory.none) {
                if (advCount >= maxAdvisoryProducers && !capped.isEmpty()) {
                    continue;
                }
                advCount++;
            }
            capped.add(r);
        }
        return capped;
    }

    private static boolean hasDirectNaturalOrBaseInputs(
        CompiledRecipe recipe,
        PlanningContext ctx,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes
    ) {
        if (recipe.inputs().isEmpty()) {
            return false;
        }
        for (InputSlot slot : recipe.inputs()) {
            boolean anyEasy = false;
            for (ComponentStackKey cand : slot.candidates()) {
                if (usableMap.containsKey(cand)
                        || linesByRes.containsKey(cand)
                        || ctx.baseBoundary().activeContractFor(cand).isPresent()
                        || ctx.baseBoundary().isCertifiedNatural(cand)
                        || ctx.guidance().isResourceTreatedAsBase(cand)) {
                    anyEasy = true;
                    break;
                }
            }
            if (!anyEasy && slot.predicate().isPresent() && !usableMap.isEmpty()) {
                SlotResourcePredicate pred = slot.predicate().get();
                for (ComponentStackKey stockKey : usableMap.keySet()) {
                    if (pred.matches(stockKey)) {
                        anyEasy = true;
                        break;
                    }
                }
            }
            if (!anyEasy) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns true when {@code target} belongs to a non-trivial SCC and {@code r} has at least one
     * input or catalyst slot whose candidates are all inside that same SCC (and none are currently
     * stocked or line-supplied). Ranking external-entry recipes strictly ahead of intra-SCC cycle
     * recipes prevents hand-craftable deconstruction/brick loops from filling {@code maxProdPerRes}
     * and crowding out legitimate machine producers.
     */
    private static int countIntraSccUnstockedInputs(
        CompiledRecipe recipe,
        SccTopology scc,
        int targetSccId,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes
    ) {
        if (targetSccId < 0) {
            return 0;
        }
        int count = 0;
        for (InputSlot slot : recipe.inputs()) {
            boolean allInTargetSccWithoutSupply = !slot.candidates().isEmpty();
            for (ComponentStackKey cand : slot.candidates()) {
                if (scc.sccIdOf(cand) != targetSccId
                        || usableMap.getOrDefault(cand, 0L) > 0L
                        || !linesByRes.getOrDefault(cand, List.of()).isEmpty()) {
                    allInTargetSccWithoutSupply = false;
                    break;
                }
            }
            if (allInTargetSccWithoutSupply) {
                count++;
            }
        }
        return count;
    }

    private static boolean isIntraSccCycleWithoutStock(
        CompiledRecipe r,
        @Nullable SccTopology scc,
        int targetSccId,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes
    ) {
        if (scc == null || targetSccId < 0) {
            return false;
        }
        if (hasStockedOrLineInput(r, usableMap, linesByRes)) {
            return false;
        }
        for (InputSlot slot : r.inputs()) {
            boolean anyOutside = false;
            for (ComponentStackKey cand : slot.candidates()) {
                if (scc.sccIdOf(cand) != targetSccId) {
                    anyOutside = true;
                    break;
                }
            }
            if (!anyOutside) {
                return true;
            }
        }
        for (CatalystSlot cat : r.catalysts()) {
            boolean anyOutside = false;
            for (ComponentStackKey cand : cat.candidates()) {
                if (scc.sccIdOf(cand) != targetSccId) {
                    anyOutside = true;
                    break;
                }
            }
            if (!anyOutside) {
                return true;
            }
        }
        return false;
    }

    private static long producerQualityBucket(
        CompiledRecipe r,
        @Nullable SccTopology scc,
        int targetSccId,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        FacilitySnapshot fac,
        HumanGuidanceView guidance,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        boolean pinned = guidance.isRecipePinned(r.key());
        long b = pinned ? 0L : 1L;
        b = (b << 3) | (pinned ? 0L : r.advisory().ordinal());
        b = (b << 1) | (isIntraSccCycleWithoutStock(r, scc, targetSccId, usableMap, linesByRes) ? 1L : 0L);
        b = (b << 1) | (r.isReversibleConversion() ? 1L : 0L);
        b = (b << 1) | (isMachineOwned(r, fac, ownedMachines, ownedCaps) ? 0L : 1L);
        b = (b << 1) | (r.isSuspiciousJei() ? 1L : 0L);
        b = (b << 3) | (SystemCostTiers.systemPriority(r.systemTags()) & 7L);
        return b;
    }

    private static List<CompiledRecipe> diversifyBySystemWithinTier(
        List<CompiledRecipe> sorted,
        @Nullable SccTopology scc,
        int targetSccId,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        FacilitySnapshot fac,
        HumanGuidanceView guidance,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        List<CompiledRecipe> out = new ArrayList<>(sorted.size());
        int i = 0;
        while (i < sorted.size()) {
            long bucket = producerQualityBucket(sorted.get(i), scc, targetSccId, usableMap, linesByRes, fac, guidance, ownedMachines, ownedCaps);
            int j = i + 1;
            while (j < sorted.size()
                    && producerQualityBucket(sorted.get(j), scc, targetSccId, usableMap, linesByRes, fac, guidance, ownedMachines, ownedCaps) == bucket) {
                j++;
            }
            if (j - i <= 2) {
                for (int k = i; k < j; k++) {
                    out.add(sorted.get(k));
                }
            } else {
                LinkedHashMap<Namespace, ArrayDeque<CompiledRecipe>> bySys = new LinkedHashMap<>();
                for (int k = i; k < j; k++) {
                    CompiledRecipe rec = sorted.get(k);
                    bySys.computeIfAbsent(rec.key().systemId(), ignored -> new ArrayDeque<>()).add(rec);
                }
                if (bySys.size() <= 1) {
                    for (int k = i; k < j; k++) {
                        out.add(sorted.get(k));
                    }
                } else {
                    boolean progress = true;
                    while (progress) {
                        progress = false;
                        for (ArrayDeque<CompiledRecipe> q : bySys.values()) {
                            CompiledRecipe next = q.pollFirst();
                            if (next != null) {
                                out.add(next);
                                progress = true;
                            }
                        }
                    }
                }
            }
            i = j;
        }
        return out;
    }

    private void enqueueSlotCandidatesFast(
        IndexedRecipeGraph ig,
        int compactId,
        int highFanoutCap,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        HumanGuidanceView guidance,
        PlanningContext ctx,
        boolean @Nullable [] oneHopFromStock,
        boolean @Nullable [] oneHopFromPinnedTags,
        Map<Integer, List<ComponentStackKey>> highFanoutCache,
        boolean[] highFanoutCapped,
        LinkedHashSet<ComponentStackKey> visitedNodes,
        ArrayDeque<ComponentStackKey> waveQueue,
        int maxNodes,
        Map<ComponentStackKey, Integer> nodeDepth,
        int childDepth
    ) {
        ResourceDictionary dict = ig.resourceDict();
        CandidateTable cands = ig.candidateTable();
        for (int si = ig.inStart(compactId); si < ig.inEnd(compactId); si++) {
            int listId = ig.inCandList(si);
            int[] members = cands.membersOf(listId);
            TagKey<?> tag = ig.inTag(si);
            if (tag != null) {
                Optional<ComponentStackKey> pref = guidance.preferredTagMember(tag);
                if (pref.isPresent() && !guidance.isResourceBanned(pref.get())) {
                    if (visitedNodes.add(pref.get())) {
                        nodeDepth.putIfAbsent(pref.get(), childDepth);
                        waveQueue.add(pref.get());
                    }
                    if (guidance.isTagHardPinned(tag)) {
                        continue;
                    }
                }
            }
            if (members.length <= highFanoutThreshold) {
                for (int gid : members) {
                    ComponentStackKey rk = dict.keyOf(gid);
                    if (visitedNodes.size() < maxNodes && visitedNodes.add(rk)) {
                        nodeDepth.putIfAbsent(rk, childDepth);
                        waveQueue.add(rk);
                    }
                }
            } else {
                List<ComponentStackKey> picks = highFanoutCache.computeIfAbsent(
                    listId,
                    lid -> selectHighFanoutFast(
                        ig,
                        members,
                        highFanoutCap,
                        usableMap,
                        linesByRes,
                        guidance,
                        ctx,
                        oneHopFromStock,
                        oneHopFromPinnedTags,
                        highFanoutCapped
                    )
                );
                if (picks.size() < members.length && highFanoutCap < Integer.MAX_VALUE) {
                    highFanoutCapped[0] = true;
                }
                for (ComponentStackKey rk : picks) {
                    if (visitedNodes.size() >= maxNodes) break;
                    if (visitedNodes.add(rk)) {
                        nodeDepth.putIfAbsent(rk, childDepth);
                        // Always allow bounded inward exploration of Tag candidates (never stop blindly at a Tag!).
                        if (!guidance.isResourceTreatedAsBase(rk)) {
                            waveQueue.add(rk);
                        }
                    }
                }
            }
        }
        for (int ci = ig.catStart(compactId); ci < ig.catEnd(compactId); ci++) {
            int[] members = cands.membersOf(ig.catCandList(ci));
            int limit = Math.min(members.length, Math.max(highFanoutThreshold, highFanoutCap));
            if (limit < members.length) {
                highFanoutCapped[0] = true;
            }
            for (int i = 0; i < limit; i++) {
                ComponentStackKey rk = dict.keyOf(members[i]);
                if (visitedNodes.size() < maxNodes && visitedNodes.add(rk)) {
                    nodeDepth.putIfAbsent(rk, childDepth);
                    waveQueue.add(rk);
                }
            }
        }
    }

    private static List<ComponentStackKey> selectHighFanoutFast(
        IndexedRecipeGraph ig,
        int[] members,
        int cap,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        HumanGuidanceView guidance,
        PlanningContext ctx,
        boolean @Nullable [] oneHopFromStock,
        boolean @Nullable [] oneHopFromPinnedTags,
        boolean[] highFanoutCapped
    ) {
        ResourceDictionary dict = ig.resourceDict();
        List<ComponentStackKey> direct = new ArrayList<>();
        List<ComponentStackKey> otherLeaves = new ArrayList<>();
        List<Integer> producible = new ArrayList<>();

        for (int gid : members) {
            ComponentStackKey rk = dict.keyOf(gid);
            if (guidance.isResourceBanned(rk)) continue;
            if (usableMap.containsKey(rk)
                    || linesByRes.containsKey(rk)
                    || guidance.isResourceTreatedAsBase(rk)
                    || ctx.baseBoundary().activeContractFor(rk).isPresent()
                    || ctx.baseBoundary().isCertifiedNatural(rk)) {
                direct.add(rk);
                continue;
            }
            if (ig.producerCount(gid) > 0) {
                producible.add(gid);
            } else {
                otherLeaves.add(rk);
            }
        }

        int leafCap = cap == Integer.MAX_VALUE ? otherLeaves.size() : Math.max(4, cap);
        if (otherLeaves.size() > leafCap) {
            highFanoutCapped[0] = true;
            otherLeaves = otherLeaves.subList(0, leafCap);
        }

        if (cap < Integer.MAX_VALUE && producible.size() > cap) {
            highFanoutCapped[0] = true;
            producible.sort((a, b) -> {
                int paPin = (oneHopFromPinnedTags != null && oneHopFromPinnedTags[a]) ? 0 : 1;
                int pbPin = (oneHopFromPinnedTags != null && oneHopFromPinnedTags[b]) ? 0 : 1;
                if (paPin != pbPin) return Integer.compare(paPin, pbPin);
                int sa = (oneHopFromStock != null && oneHopFromStock[a]) ? 0 : 1;
                int sb = (oneHopFromStock != null && oneHopFromStock[b]) ? 0 : 1;
                if (sa != sb) return Integer.compare(sa, sb);
                int ca = ig.exactConsumerCount(a);
                int cb = ig.exactConsumerCount(b);
                if (ca != cb) return Integer.compare(cb, ca);
                int pa = ig.producerCount(a);
                int pb = ig.producerCount(b);
                if (pa != pb) return Integer.compare(pb, pa);
                return Integer.compare(a, b);
            });
            producible = producible.subList(0, cap);
        }

        List<ComponentStackKey> out = new ArrayList<>(direct.size() + otherLeaves.size() + producible.size());
        out.addAll(direct);
        out.addAll(otherLeaves);
        for (int gid : producible) {
            out.add(dict.keyOf(gid));
        }
        return out;
    }

    private boolean enqueueSlotGeneric(
        InputSlot slot,
        int highFanoutCap,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes,
        HumanGuidanceView guidance,
        boolean[] highFanoutCapped,
        LinkedHashSet<ComponentStackKey> visitedNodes,
        ArrayDeque<ComponentStackKey> waveQueue,
        int maxNodes,
        Map<ComponentStackKey, Integer> nodeDepth,
        int childDepth
    ) {
        boolean trunc = false;
        if (slot.tagKey().isPresent()) {
            Optional<ComponentStackKey> pref = guidance.preferredTagMember(slot.tagKey().get());
            if (pref.isPresent() && !guidance.isResourceBanned(pref.get())) {
                if (visitedNodes.add(pref.get())) {
                    nodeDepth.putIfAbsent(pref.get(), childDepth);
                    waveQueue.add(pref.get());
                }
                if (guidance.isTagHardPinned(slot.tagKey().get())) return false;
            }
        }
        List<ComponentStackKey> cands = slot.candidates();
        if (cands.size() <= highFanoutThreshold) {
            for (ComponentStackKey rk : cands) {
                if (visitedNodes.size() >= maxNodes) return true;
                if (visitedNodes.add(rk)) {
                    nodeDepth.putIfAbsent(rk, childDepth);
                    waveQueue.add(rk);
                }
            }
            return false;
        }
        int nonBaseAdded = 0;
        for (ComponentStackKey rk : cands) {
            if (guidance.isResourceBanned(rk)) continue;
            if (visitedNodes.size() >= maxNodes) return true;
            if (usableMap.containsKey(rk)
                    || linesByRes.containsKey(rk)
                    || guidance.isResourceTreatedAsBase(rk)) {
                if (visitedNodes.add(rk)) {
                    nodeDepth.putIfAbsent(rk, childDepth);
                    if (!guidance.isResourceTreatedAsBase(rk)) {
                        waveQueue.add(rk);
                    }
                }
            } else if (nonBaseAdded < highFanoutCap) {
                nonBaseAdded++;
                if (visitedNodes.add(rk)) {
                    nodeDepth.putIfAbsent(rk, childDepth);
                    waveQueue.add(rk);
                }
            } else {
                highFanoutCapped[0] = true;
                trunc = true;
            }
        }
        return trunc;
    }

    private static boolean hasStockedOrLineInput(
        CompiledRecipe r,
        Map<ComponentStackKey, Long> usableMap,
        Map<ComponentStackKey, List<AutomatedLine>> linesByRes
    ) {
        if (usableMap.isEmpty() && linesByRes.isEmpty()) {
            return false;
        }
        for (InputSlot slot : r.inputs()) {
            for (ComponentStackKey c : slot.candidates()) {
                if (usableMap.containsKey(c) || linesByRes.containsKey(c)) {
                    return true;
                }
            }
            if (slot.predicate().isPresent() && !usableMap.isEmpty()) {
                SlotResourcePredicate pred = slot.predicate().get();
                for (ComponentStackKey stockKey : usableMap.keySet()) {
                    if (pred.matches(stockKey)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean[] computeOneHopStocked(IndexedRecipeGraph ig, Map<ComponentStackKey, Long> usableMap) {
        ResourceDictionary dict = ig.resourceDict();
        boolean[] oneHop = new boolean[dict.size()];
        for (ComponentStackKey rk : usableMap.keySet()) {
            int gid = dict.idOf(rk);
            if (gid < 0) continue;
            ig.markOneHopOutputs(gid, oneHop);
        }
        return oneHop;
    }

    private static boolean @Nullable [] computeOneHopFromPinnedTags(IndexedRecipeGraph ig, HumanGuidanceView guidance) {
        ResourceDictionary dict = ig.resourceDict();
        boolean[] oneHop = null;
        for (GuidanceRule rule : guidance.allRules()) {
            if (!(rule instanceof TagDefaultRule tagRule)) continue;
            int gid = dict.idOf(tagRule.preferredMember());
            if (gid < 0) continue;
            if (oneHop == null) {
                oneHop = new boolean[dict.size()];
            }
            oneHop[gid] = true;
            ig.markOneHopOutputs(gid, oneHop);
        }
        return oneHop;
    }

    private static Map<ComponentStackKey, List<CompiledRecipe>> propagateDynamicInventoryRecipes(
        CompiledRecipeGraph graph,
        IndexedRecipeGraph ig,
        FacilitySnapshot fac,
        Set<ComponentStackKey> dynamicPool,
        HumanGuidanceView guidance
    ) {
        int dynCount = ig.dynamicPredicateRecipeCount();
        boolean[] activated = new boolean[dynCount];
        Map<ComponentStackKey, List<CompiledRecipe>> unlockedByOut = new HashMap<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < dynCount; i++) {
                if (activated[i]) {
                    continue;
                }
                CompiledRecipe rec = ig.materializeRecipe(ig.dynamicPredicateRecipe(i));
                Namespace sysId = rec.key().systemId();
                boolean sysEnabled = guidance.isSystemEnabled(
                    sysId,
                    graph.admissionOf(sysId),
                    fac.unlockedSystems().contains(sysId)
                );
                if (guidance.isRecipeBanned(rec.key()) || !sysEnabled) {
                    activated[i] = true;
                    continue;
                }
                if (!allZeroCandPredicateSlotsSatisfied(rec, dynamicPool)) {
                    continue;
                }
                activated[i] = true;
                for (OutputSlot out : rec.outputs()) {
                    ComponentStackKey outKey = out.resource();
                    if (!guidance.isResourceBanned(outKey)) {
                        unlockedByOut.computeIfAbsent(outKey, k -> new ArrayList<>(2)).add(rec);
                        if (dynamicPool.add(outKey)) {
                            changed = true;
                        }
                    }
                }
            }
        }
        return unlockedByOut;
    }

    private static boolean allZeroCandPredicateSlotsSatisfied(
        CompiledRecipe rec,
        Set<ComponentStackKey> dynamicPool
    ) {
        for (InputSlot slot : rec.inputs()) {
            if (slot.candidates().isEmpty() && slot.predicate().isPresent()) {
                SlotResourcePredicate pred = slot.predicate().get();
                boolean matched = false;
                for (ComponentStackKey key : dynamicPool) {
                    if (pred.matches(key)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    return false;
                }
            }
        }
        for (CatalystSlot cat : rec.catalysts()) {
            if (cat.candidates().isEmpty() && cat.predicate().isPresent()) {
                SlotResourcePredicate pred = cat.predicate().get();
                boolean matched = false;
                for (ComponentStackKey key : dynamicPool) {
                    if (pred.matches(key)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean pullUnlockedProducers(
        ComponentStackKey key,
        Map<ComponentStackKey, List<CompiledRecipe>> unlockedProducers,
        Map<Integer, CompiledRecipe> extractedRecipes,
        Set<ComponentStackKey> visitedNodes,
        int maxRecipes
    ) {
        List<CompiledRecipe> prods = unlockedProducers.get(key);
        if (prods == null || prods.isEmpty()) {
            return false;
        }
        boolean addedAny = false;
        for (CompiledRecipe prod : prods) {
            if (extractedRecipes.size() >= maxRecipes) {
                break;
            }
            if (extractedRecipes.putIfAbsent(prod.compactId(), prod) == null) {
                addedAny = true;
                for (OutputSlot out : prod.outputs()) {
                    visitedNodes.add(out.resource());
                }
                for (InputSlot in : prod.inputs()) {
                    visitedNodes.addAll(in.candidates());
                }
                for (CatalystSlot cat : prod.catalysts()) {
                    visitedNodes.addAll(cat.candidates());
                }
            }
        }
        return addedAny;
    }

    private static int[] resolveLocalCandidates(
        @Nullable TagKey<?> tag,
        List<ComponentStackKey> candidates,
        @Nullable SlotResourcePredicate predicate,
        Set<ComponentStackKey> dynamicPool,
        Map<ComponentStackKey, Integer> localByKey,
        boolean[] bannedRes,
        HumanGuidanceView guidance
    ) {
        if (tag != null && guidance.isTagHardPinned(tag)) {
            Optional<ComponentStackKey> pref = guidance.preferredTagMember(tag);
            if (pref.isPresent() && candidates.contains(pref.get())) {
                Integer lu = localByKey.get(pref.get());
                if (lu != null && !bannedRes[lu]) {
                    return new int[]{lu};
                }
            }
        }
        int[] buf = new int[candidates.size() + (predicate != null ? dynamicPool.size() : 0)];
        int len = 0;
        for (ComponentStackKey rk : candidates) {
            Integer lu = localByKey.get(rk);
            if (lu != null && !bannedRes[lu]) {
                buf[len++] = lu;
            }
        }
        if (predicate != null && !dynamicPool.isEmpty()) {
            for (ComponentStackKey stockKey : dynamicPool) {
                if (!predicate.matches(stockKey)) {
                    continue;
                }
                Integer lu = localByKey.get(stockKey);
                if (lu == null || bannedRes[lu]) {
                    continue;
                }
                boolean already = false;
                for (int j = 0; j < len; j++) {
                    if (buf[j] == lu) {
                        already = true;
                        break;
                    }
                }
                if (!already) {
                    buf[len++] = lu;
                }
            }
        }
        return len == buf.length ? buf : Arrays.copyOf(buf, len);
    }

    private record StratificationResult(int[] tier, int[] slotMinTier, int[] unmetSlots) {}

    private static StratificationResult runStratification(
        int nodeCount,
        int recipeCount,
        int totalStratSlots,
        boolean[] bannedRes,
        long[] usableStock,
        AutomatedLine[] bestLines,
        boolean[] freeBase,
        AcquisitionOption[] acqOpts,
        boolean includeUsableStock,
        int[] stratSlotStart,
        int[] initialUnmetSlots,
        int[] outStart,
        int[] outRes,
        int[] resToSlotStart,
        int[] resToSlotId,
        int[] resToSlotRec,
        int[] recTierStep,
        List<CompiledCycleMacro> candidateMacros,
        Map<ComponentStackKey, Integer> localByKey
    ) {
        int[] tier = new int[nodeCount];
        Arrays.fill(tier, ConeModel.infTier);
        int[] bfsQueue = new int[Math.max(16, nodeCount * 2)];
        int qHead = 0, qTail = 0;
        boolean[] inQueue = new boolean[nodeCount];

        for (int u = 0; u < nodeCount; u++) {
            boolean seed = (includeUsableStock && usableStock[u] > 0L)
                    || bestLines[u] != null
                    || freeBase[u]
                    || acqOpts[u] != null;
            if (!bannedRes[u] && seed) {
                tier[u] = 0;
                bfsQueue[qTail++] = u;
                inQueue[u] = true;
            }
        }

        int[] slotMinTier = new int[totalStratSlots];
        Arrays.fill(slotMinTier, ConeModel.infTier);
        int[] unmetSlots = Arrays.copyOf(initialUnmetSlots, recipeCount);
        int[] recBestTier = new int[recipeCount];
        Arrays.fill(recBestTier, ConeModel.infTier);

        // Seed zero-input recipes (no input or catalyst slots, e.g., condenser / collector recipes)
        // that have unmetSlots[r] == 0 from the start and therefore never trigger via resToSlotRec.
        for (int r = 0; r < recipeCount; r++) {
            if (unmetSlots[r] == 0) {
                int rTier = recTierStep[r];
                if (rTier < recBestTier[r]) {
                    recBestTier[r] = rTier;
                    for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                        int v = outRes[oi];
                        if (!bannedRes[v] && rTier < tier[v]) {
                            tier[v] = rTier;
                            if (!inQueue[v]) {
                                bfsQueue[qTail++] = v;
                                if (qTail == bfsQueue.length) qTail = 0;
                                inQueue[v] = true;
                            }
                        }
                    }
                }
            }
        }

        while (qHead != qTail) {
            int u = bfsQueue[qHead++];
            if (qHead == bfsQueue.length) qHead = 0;
            inQueue[u] = false;
            int tu = tier[u];

            for (int idx = resToSlotStart[u]; idx < resToSlotStart[u + 1]; idx++) {
                int ss = resToSlotId[idx];
                if (tu >= slotMinTier[ss]) {
                    continue;
                }
                int r = resToSlotRec[idx];
                if (slotMinTier[ss] == ConeModel.infTier) {
                    unmetSlots[r]--;
                }
                slotMinTier[ss] = tu;
                if (unmetSlots[r] == 0) {
                    int maxSlot = 0;
                    for (int k = stratSlotStart[r]; k < stratSlotStart[r + 1]; k++) {
                        if (slotMinTier[k] > maxSlot) {
                            maxSlot = slotMinTier[k];
                        }
                    }
                    int rTier = maxSlot + recTierStep[r];
                    if (rTier < recBestTier[r]) {
                        recBestTier[r] = rTier;
                        for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                            int v = outRes[oi];
                            if (!bannedRes[v] && rTier < tier[v]) {
                                tier[v] = rTier;
                                if (!inQueue[v]) {
                                    bfsQueue[qTail++] = v;
                                    if (qTail == bfsQueue.length) qTail = 0;
                                    inQueue[v] = true;
                                }
                            }
                        }
                    }
                }
            }

            for (CompiledCycleMacro m : candidateMacros) {
                int maxInTier = 0;
                boolean ok = true;
                for (ComponentStackKey s : m.workingSeeds().keySet()) {
                    Integer ls = localByKey.get(s);
                    if (ls == null || tier[ls] >= ConeModel.infTier) {
                        ok = false;
                        break;
                    }
                    if (tier[ls] > maxInTier) maxInTier = tier[ls];
                }
                if (!ok) continue;
                for (var e : m.netDeltaPerIter().entrySet()) {
                    if (e.getValue() < 0L) {
                        Integer lr = localByKey.get(e.getKey());
                        if (lr == null || tier[lr] >= ConeModel.infTier) {
                            ok = false;
                            break;
                        }
                        if (tier[lr] > maxInTier) maxInTier = tier[lr];
                    }
                }
                if (!ok) continue;
                int mTier = maxInTier + 1;
                for (var e : m.netDeltaPerIter().entrySet()) {
                    if (e.getValue() > 0L) {
                        Integer lo = localByKey.get(e.getKey());
                        if (lo != null && !bannedRes[lo] && mTier < tier[lo]) {
                            tier[lo] = mTier;
                            if (!inQueue[lo]) {
                                bfsQueue[qTail++] = lo;
                                if (qTail == bfsQueue.length) qTail = 0;
                                inQueue[lo] = true;
                            }
                        }
                    }
                }
            }
        }
        return new StratificationResult(tier, slotMinTier, unmetSlots);
    }

    private static int[] filterReachable(int[] raw, int[] tier, int maxExclusiveTier) {
        int count = 0;
        for (int u : raw) {
            if (tier[u] < maxExclusiveTier) count++;
        }
        if (count == raw.length) return raw;
        int[] out = new int[count];
        int w = 0;
        for (int u : raw) {
            if (tier[u] < maxExclusiveTier) out[w++] = u;
        }
        return out;
    }

    private static int[] filterReachableMonotone(
        int[] raw,
        int[] reachTier,
        int[] monoTier,
        int maxExclusiveMonoTier
    ) {
        int count = 0;
        for (int u : raw) {
            if (reachTier[u] < ConeModel.infTier && monoTier[u] < maxExclusiveMonoTier) count++;
        }
        if (count == raw.length) return raw;
        int[] out = new int[count];
        int w = 0;
        for (int u : raw) {
            if (reachTier[u] < ConeModel.infTier && monoTier[u] < maxExclusiveMonoTier) out[w++] = u;
        }
        return out;
    }

    private static int buildQuotientClasses(
        int[] cands,
        @Nullable ComponentStackKey prefTag,
        boolean[] isSingleton,
        String[] leafSig,
        @Nullable IndexedRecipeGraph ig,
        int[] resGlobalId,
        IntList classRepList,
        IntList classMemStartList,
        IntList classMemResList
    ) {
        if (cands.length == 0) return 0;
        if (cands.length == 1) {
            classMemStartList.add(classMemResList.size());
            classMemResList.add(cands[0]);
            classRepList.add(cands[0]);
            return 0;
        }
        int collapsed = 0;
        Map<String, List<Integer>> leafBuckets = new LinkedHashMap<>();
        List<int[]> classes = new ArrayList<>(cands.length);

        for (int u : cands) {
            if (isSingleton[u] || leafSig[u] == null) {
                classes.add(new int[]{u});
            } else {
                leafBuckets.computeIfAbsent(leafSig[u], ignored -> new ArrayList<>(4)).add(u);
            }
        }
        for (List<Integer> bucket : leafBuckets.values()) {
            int[] arr = new int[bucket.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = bucket.get(i);
            Arrays.sort(arr);
            classes.add(arr);
            if (arr.length > 1) {
                collapsed += arr.length - 1;
            }
        }

        // Choose deterministic representative per class, then sort classes by representative.
        record ClassPick(int rep, int[] members) {}
        List<ClassPick> picks = new ArrayList<>(classes.size());
        for (int[] mems : classes) {
            int rep = chooseRepresentative(mems, prefTag, ig, resGlobalId);
            picks.add(new ClassPick(rep, mems));
        }
        picks.sort(Comparator.comparingInt(ClassPick::rep));

        for (ClassPick p : picks) {
            classMemStartList.add(classMemResList.size());
            for (int u : p.members) {
                classMemResList.add(u);
            }
            classRepList.add(p.rep);
        }
        return collapsed;
    }

    private static int chooseRepresentative(
        int[] members,
        @Nullable ComponentStackKey prefTag,
        @Nullable IndexedRecipeGraph ig,
        int[] resGlobalId
    ) {
        if (members.length == 1) {
            return members[0];
        }
        if (ig == null) {
            return members[0];
        }
        int best = members[0];
        int bestCentrality = resGlobalId[best] >= 0 ? ig.exactConsumerCount(resGlobalId[best]) : 0;
        for (int i = 1; i < members.length; i++) {
            int u = members[i];
            int cent = resGlobalId[u] >= 0 ? ig.exactConsumerCount(resGlobalId[u]) : 0;
            if (cent > bestCentrality) {
                best = u;
                bestCentrality = cent;
            }
        }
        return best;
    }

    private static boolean isStandardActiveOrAnyScc(
        CompiledRecipe rec,
        int r,
        byte[] recActive,
        CompiledRecipeGraph graph
    ) {
        if (recActive[r] == ConeModel.activeNone) return false;
        for (OutputSlot o : rec.outputs()) {
            if (graph.sccTopology().isInNonTrivialScc(o.resource())) {
                return true;
            }
        }
        return false;
    }

    private boolean isMacroAllowedWithGraph(
        CompiledCycleMacro macro,
        FacilitySnapshot fac,
        HumanGuidanceView guidance,
        Set<Integer> masked
    ) {
        for (CompiledRecipe inner : macro.innerRecipes()) {
            if (masked.contains(inner.compactId()) || guidance.isRecipeBanned(inner.key())) {
                return false;
            }
            Namespace sysId = inner.key().systemId();
            if (!guidance.isSystemEnabled(sysId, graph.admissionOf(sysId), fac.unlockedSystems().contains(sysId))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMachineOwned(
        CompiledRecipe r,
        FacilitySnapshot fac,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        if (r.machineRequirement().handCraftable()) return true;
        if (r.machineRequirement().capabilityId().isPresent()
                && ownedCaps.contains(r.machineRequirement().capabilityId().get())) {
            return true;
        }
        for (MachineEntry m : r.machineRequirement().compatibleMachines()) {
            if (ownedMachines.contains(m) || fac.ownsMachineFor(m)) return true;
        }
        return false;
    }

    private static boolean canUseOrBuildMachine(
        CompiledRecipe r,
        FacilitySnapshot fac,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps,
        HumanGuidanceView guidance
    ) {
        if (isMachineOwned(r, fac, ownedMachines, ownedCaps)) return true;
        List<MachineEntry> compat = r.machineRequirement().compatibleMachines();
        if (compat.isEmpty()) {
            return true;
        }
        for (MachineEntry m : compat) {
            if (guidance.isWillingToBuild(m)) return true;
        }
        return false;
    }

    private static int compareLocalProducers(
        int a,
        int b,
        boolean[] recPinned,
        RecipeAdvisory[] recAdvisory,
        boolean[] recHand,
        MachineCapabilityId[] recCap,
        List<MachineEntry>[] recCompat,
        CompiledRecipe[] recObjects,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        if (recPinned[a] != recPinned[b]) return recPinned[a] ? -1 : 1;
        int advA = recPinned[a] ? 0 : recAdvisory[a].ordinal();
        int advB = recPinned[b] ? 0 : recAdvisory[b].ordinal();
        if (advA != advB) return Integer.compare(advA, advB);
        int ownA = (recHand[a]
                || (recCap[a] != null && ownedCaps.contains(recCap[a]))
                || anyOwned(recCompat[a], ownedMachines)) ? 0 : 1;
        int ownB = (recHand[b]
                || (recCap[b] != null && ownedCaps.contains(recCap[b]))
                || anyOwned(recCompat[b], ownedMachines)) ? 0 : 1;
        if (ownA != ownB) return Integer.compare(ownA, ownB);
        int sysA = SystemCostTiers.systemPriority(recObjects[a].systemTags());
        int sysB = SystemCostTiers.systemPriority(recObjects[b].systemTags());
        if (sysA != sysB) return Integer.compare(sysA, sysB);
        return Integer.compare(recObjects[a].compactId(), recObjects[b].compactId());
    }

    private static boolean anyOwned(List<MachineEntry> machines, Set<MachineEntry> owned) {
        for (MachineEntry m : machines) {
            if (owned.contains(m)) return true;
        }
        return false;
    }

    private static List<CoupledComponent> detectCoupledComponents(
        int nodeCount,
        ComponentStackKey[] resKeys,
        int[] prodStart,
        int[] prodRecipe,
        CompiledRecipe[] recObjects,
        byte[] recActive,
        boolean[] recHand,
        MachineCapabilityId[] recCap,
        List<MachineEntry>[] recCompat,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps,
        long[] usableStock
    ) {
        List<CoupledComponent> out = new ArrayList<>();
        // BATCH_AND_COPRODUCTION components.
        for (int u = 0; u < nodeCount; u++) {
            int ps = prodStart[u], pe = prodStart[u + 1];
            if (pe - ps < 2) continue;
            boolean interesting = false;
            Set<Integer> compactIds = new TreeSet<>();
            for (int i = ps; i < pe; i++) {
                CompiledRecipe rec = recObjects[prodRecipe[i]];
                compactIds.add(rec.compactId());
                if (rec.hasBatchGreaterThanOne() || rec.isMultiOutput()) {
                    interesting = true;
                }
            }
            if (interesting) {
                out.add(
                    new CoupledComponent(CoupledKind.batchAndCoproduction, Set.of(resKeys[u]), compactIds, Set.of())
                );
            }
        }
        // SHARED_MACHINE_SETUP component if multiple unowned-machine recipes share candidates.
        Set<MachineEntry> newMachines = new TreeSet<>(MachineEntry.comparator);
        Set<Integer> machRecipes = new TreeSet<>();
        Set<ComponentStackKey> machRes = new TreeSet<>();
        for (int r = 0; r < recObjects.length; r++) {
            if (recActive[r] == ConeModel.activeNone || recHand[r]) continue;
            boolean owned = (recCap[r] != null && ownedCaps.contains(recCap[r]))
                    || anyOwned(recCompat[r], ownedMachines);
            if (!owned && !recCompat[r].isEmpty()) {
                machRecipes.add(recObjects[r].compactId());
                newMachines.addAll(recCompat[r]);
                for (OutputSlot o : recObjects[r].outputs()) {
                    machRes.add(o.resource());
                }
            }
        }
        if (machRecipes.size() >= 2 && !newMachines.isEmpty()) {
            out.add(new CoupledComponent(CoupledKind.sharedMachineSetup, machRes, machRecipes, newMachines));
        }
        return List.copyOf(out);
    }

    private static void recordRecipeBan(
        ComponentStackKey target,
        CompiledRecipeKey rk,
        HumanGuidanceView guidance,
        Map<ComponentStackKey, Set<String>> map
    ) {
        for (GuidanceRule r : guidance.hardBanRules()) {
            if (r instanceof RecipeRule rr && rr.recipeKey().equals(rk)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(rr.ruleId());
            } else if (r instanceof ModNamespaceRule mnr && matchesMod(mnr.modNamespace(), rk)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(mnr.ruleId());
            }
        }
    }

    private static void recordCycleBreakBan(
        ComponentStackKey target,
        CompiledRecipeKey rk,
        HumanGuidanceView guidance,
        Map<ComponentStackKey, Set<String>> map
    ) {
        for (GuidanceRule r : guidance.hardBanRules()) {
            if (r instanceof CycleBreakRule cbr
                    && cbr.targetResource().equals(target)
                    && cbr.bannedSourceRecipe().equals(rk)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(cbr.ruleId());
            }
        }
    }

    private static void recordSystemBan(
        ComponentStackKey target,
        Namespace sysId,
        HumanGuidanceView guidance,
        Map<ComponentStackKey, Set<String>> map
    ) {
        for (GuidanceRule r : guidance.hardBanRules()) {
            if (r instanceof SystemRule sr && sr.systemId().equals(sysId)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(sr.ruleId());
            } else if (r instanceof ModNamespaceRule mnr && sysMatchesMod(mnr.modNamespace(), sysId)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(mnr.ruleId());
            }
        }
    }

    private static void recordMachineBan(
        ComponentStackKey target,
        CompiledRecipe rec,
        HumanGuidanceView guidance,
        Map<ComponentStackKey, Set<String>> map
    ) {
        for (MachineEntry machine : rec.machineRequirement().compatibleMachines()) {
            for (GuidanceRule r : guidance.hardBanRules()) {
                if (r instanceof MachineRule mr && mr.machine().equals(machine)) {
                    map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(mr.ruleId());
                } else
                    if (r instanceof ModNamespaceRule mnr
                            && machine.contentKey().map(k -> Objects.equals(k.namespace(), mnr.modNamespace())).orElse(false)) {
                                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(mnr.ruleId());
                            }
            }
        }
    }

    private static void recordResourceBan(
        ComponentStackKey target,
        HumanGuidanceView guidance,
        Map<ComponentStackKey, Set<String>> map
    ) {
        for (GuidanceRule r : guidance.hardBanRules()) {
            if (r instanceof ResourceRule rr && rr.resource().equals(target)) {
                map.computeIfAbsent(target, ignored -> new TreeSet<>()).add(rr.ruleId());
            }
        }
    }

    private static boolean matchesMod(String ns, CompiledRecipeKey rk) {
        if (rk.explicitRecipeId().isPresent() && rk.explicitRecipeId().get().getNamespace().equals(ns)) {
            return true;
        }
        return sysMatchesMod(ns, rk.systemId());
    }

    private static boolean sysMatchesMod(String ns, Namespace sysId) {
        return sysId.root().equals(ns)
                || ("jei".equals(sysId.root()) && sysId.path().startsWith("category/" + ns + "/"));
    }

    private static final class IntList {
        private int[] data;
        private int size;

        IntList(int initialCapacity) {
            this.data = new int[Math.max(16, initialCapacity)];
        }

        void add(int v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = v;
        }

        int size() {
            return size;
        }

        int[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
