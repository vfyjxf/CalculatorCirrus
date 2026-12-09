package dev.vfyjxf.cirrus.production.refinement;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.CompiledMappingRecipe;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.MappingEntry;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.RestrictionResult;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.TagCoverage;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.LiftedStepFamily;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.MixPolicy;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.ResourceDomain;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * Bidirectional freedom-propagation refinement pass powered by {@link CompiledMappingCatalog}.
 *
 * <p>Operates in three linear passes over the solved transient plan DAG without modifying any
 * concrete witness or conservation balance:
 * <ol>
 *     <li><b>Backward Freedom Propagation (Target -&gt; Leaf):</b> propagates consumer slot pools
 *         (Rule 1) and compiled mapping recipe restrictions {@code f^-1(Y cap A(y))} (Rule 2) in
 *         reverse topological order, intersecting constraints at every shared resource node.</li>
 *     <li><b>Leaf Admissibility &amp; Cost-Band Filtering:</b> restricts terminal world-acquire
 *         sets to members that are legitimately world-acquirable under the active belief, not
 *         banned, and within the same cost band as the concrete witness.</li>
 *     <li><b>Forward Pruning &amp; Labeling (Leaf -&gt; Target):</b> prunes lifted mapping families
 *         against surviving upstream domains, derives structural {@link MixPolicy}, and attaches
 *         honest post-hoc {@link TagCoverage} labels.</li>
 * </ol>
 */
public final class PolymorphicDomainRefiner implements PlanRefinementPass {

    public static final String id = "polymorphic_domain_refiner";
    private static final double highRiskCostThreshold = 100.0;
    private static final double normalTierSolverFloorCap = 20.0;
    private static final double objectiveDiffMultiplier = 2.5;
    private static final double objectiveDiffSlack = 2.0;

    private record TentativeLift(
        int stepIndex,
        CompiledMappingRecipe mapping,
        UniverseRecipe witnessRecipe,
        int axisInputResId,
        int axisSlotIndex,
        int axisPoolId,
        int outputResId,
        RestrictionResult restriction
    ) {}

    private record CommittedLift(
        TentativeLift tentative,
        RestrictionResult pruned
    ) {}

    @Override
    public String passId() {
        return id;
    }

    @Override
    public MaterializedProductionPlan refine(RefinementContext context, MaterializedProductionPlan plan) {
        List<TransientStep> steps = plan.transientSteps();
        if (!plan.isFeasible() || steps.isEmpty()) {
            return plan;
        }
        AnalyzedProductionModel model = context.model();
        RecipeUniverse universe = model.universe();
        QuotientGraph graph = model.quotientGraph();
        CompiledMappingCatalog catalog = model.mappingCatalog();
        BeliefReachabilityIndex index = context.reachability();
        ProductionBeliefSnapshot belief = index.belief();
        ProductionQuery query = context.query();

        int stepCount = steps.size();
        UniverseRecipe[] stepRecipes = new UniverseRecipe[stepCount];
        for (int i = 0; i < stepCount; i++) {
            stepRecipes[i] = resolveConcreteRecipe(universe, steps.get(i));
        }

        // 1. Identify anchors (concrete resources/steps that must NOT generalize).
        IntOpenHashSet anchoredRes = new IntOpenHashSet();
        boolean[] stepLocked = new boolean[stepCount];
        collectAnchors(universe, belief, query, plan, anchoredRes, stepLocked);

        // 2. Build resource producer/consumer incidence & topological order of transient steps.
        Int2ObjectOpenHashMap<IntArrayList> producersByRes = new Int2ObjectOpenHashMap<>();
        Int2ObjectOpenHashMap<IntArrayList> consumersByRes = new Int2ObjectOpenHashMap<>();
        for (int i = 0; i < stepCount; i++) {
            TransientStep s = steps.get(i);
            for (StackKey outKey : s.outputs().keySet()) {
                int rid = universe.resourceIdOf(outKey);
                if (rid >= 0) {
                    producersByRes.computeIfAbsent(rid, k -> new IntArrayList(2)).add(i);
                }
            }
            for (StackKey inKey : s.inputs().keySet()) {
                int rid = universe.resourceIdOf(inKey);
                if (rid >= 0) {
                    consumersByRes.computeIfAbsent(rid, k -> new IntArrayList(2)).add(i);
                }
            }
        }
        int[] topoOrder = computeStepTopoOrder(universe, steps, producersByRes);

        // Build fast recipe eligibility predicate for candidate mapping members.
        IntPredicate mappingRecipeEligible = buildMappingRecipePredicate(model, index, belief);

        // 3. Pass 1: Backward Freedom Propagation (reverse topological order).
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes = new Int2ObjectOpenHashMap<>();
        var ancIt = anchoredRes.iterator();
        while (ancIt.hasNext()) {
            int rid = ancIt.nextInt();
            allowedByRes.put(rid, singletonSet(rid));
        }

        Map<Integer, TentativeLift> tentativeLifts = new HashMap<>();
        boolean[] stepIsLifted = new boolean[stepCount];
        // Track per-step Rule-1 input pool bindings so forward verification & slot domains stay exact.
        Map<Integer, Map<Integer, IntOpenHashSet>> rule1SlotPools = new HashMap<>();

        for (int ti = stepCount - 1; ti >= 0; ti--) {
            int si = topoOrder[ti];
            TransientStep step = steps.get(si);
            UniverseRecipe ur = stepRecipes[si];
            if (ur == null) {
                lockAllInputs(universe, step, allowedByRes);
                continue;
            }

            TentativeLift lift = null;
            if (!stepLocked[si] && !step.internalQuotientConversion()) {
                lift = tryLiftStepBackward(
                    si,
                    step,
                    ur,
                    universe,
                    catalog,
                    plan,
                    anchoredRes,
                    producersByRes,
                    consumersByRes,
                    stepIsLifted,
                    allowedByRes,
                    mappingRecipeEligible
                );
            }

            if (lift != null) {
                tentativeLifts.put(si, lift);
                stepIsLifted[si] = true;
                intersectAllowed(allowedByRes, lift.axisInputResId(), lift.restriction().domainResourceIds());
                // Auxiliary (non-axis) input slots still emit their own slot pools via Rule 1.
                emitRule1Slots(si, step, ur, universe, belief, lift.axisPoolId(), allowedByRes, rule1SlotPools);
            } else {
                emitRule1Slots(si, step, ur, universe, belief, -1, allowedByRes, rule1SlotPools);
            }
        }

        // 4. Pass 2: Leaf Admissibility & Cost-Band Filtering for worldResourcesAcquired.
        Int2ObjectOpenHashMap<IntOpenHashSet> filteredLeafDomains = new Int2ObjectOpenHashMap<>();
        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            if (we.getValue() <= 0L) {
                continue;
            }
            StackKey witnessKey = we.getKey();
            int x0 = universe.resourceIdOf(witnessKey);
            if (x0 < 0 || anchoredRes.contains(x0) || plan.assumedResources().containsKey(witnessKey)) {
                continue;
            }
            IntOpenHashSet allowed = allowedByRes.get(x0);
            if (allowed == null || allowed.size() < 2) {
                continue;
            }
            // If concrete owned stock also feeds x0 AND a downstream lifted consumer requires uniformPerBatch,
            // stay conservative so partial concrete stock + world acquire never split a uniform batch.
            boolean hasPartialStock = plan.ownedStockUsed().getOrDefault(witnessKey, 0L) > 0L;
            if (hasPartialStock && hasUniformPerBatchConsumer(x0, consumersByRes, tentativeLifts)) {
                continue;
            }
            IntOpenHashSet filtered = filterLeafCandidates(x0, witnessKey, allowed, model, graph, index, belief);
            if (filtered.size() >= 2) {
                filteredLeafDomains.put(x0, filtered);
            }
        }

        // 5. Pass 3: Forward Pruning (topological order) — keep only lifts backed by surviving upstream domains.
        Int2ObjectOpenHashMap<IntOpenHashSet> finalDomainByRes = new Int2ObjectOpenHashMap<>();
        var leafIt = filteredLeafDomains.int2ObjectEntrySet().iterator();
        while (leafIt.hasNext()) {
            var e = leafIt.next();
            finalDomainByRes.put(e.getIntKey(), new IntOpenHashSet(e.getValue()));
        }

        Map<Integer, CommittedLift> committedLifts = new LinkedHashMap<>();
        for (int ti = 0; ti < stepCount; ti++) {
            int si = topoOrder[ti];
            TentativeLift tent = tentativeLifts.get(si);
            if (tent == null) {
                continue;
            }
            IntOpenHashSet upX = finalDomainByRes.get(tent.axisInputResId());
            IntOpenHashSet allowedY = allowedByRes.get(tent.outputResId());
            if (upX == null || upX.size() < 2 || allowedY == null || allowedY.size() < 2) {
                continue;
            }
            RestrictionResult pruned = tent.mapping().restrictByDomainAndCodomain(
                universe,
                upX,
                allowedY,
                mappingRecipeEligible
            );
            if (!pruned.isNonTrivial() || !containsRecipe(pruned.entries(), tent.witnessRecipe().recipeId())) {
                continue;
            }
            committedLifts.put(si, new CommittedLift(tent, pruned));
            finalDomainByRes.put(tent.outputResId(), new IntOpenHashSet(pruned.codomainResourceIds()));
        }

        // 6. Tighten terminal leaf domains against ALL committed consumers (in case a sibling lift was cancelled!).
        Int2ObjectOpenHashMap<IntOpenHashSet> finalLeafDomains = new Int2ObjectOpenHashMap<>();
        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            if (we.getValue() <= 0L) {
                continue;
            }
            int x0 = universe.resourceIdOf(we.getKey());
            IntOpenHashSet cand = filteredLeafDomains.get(x0);
            if (cand == null || cand.size() < 2) {
                continue;
            }
            IntOpenHashSet tight = tightenLeafAgainstCommittedConsumers(
                x0,
                cand,
                consumersByRes.get(x0),
                committedLifts,
                rule1SlotPools,
                stepRecipes,
                universe
            );
            if (tight.size() >= 2) {
                finalLeafDomains.put(x0, tight);
            }
        }

        // If tightening shrank any leaf domain, re-prune dependent lifts once so input/output domains stay 100% tight.
        if (!committedLifts.isEmpty()) {
            rePruneLiftsToTightLeaves(
                topoOrder,
                universe,
                allowedByRes,
                finalLeafDomains,
                committedLifts,
                mappingRecipeEligible
            );
        }

        if (finalLeafDomains.isEmpty() && committedLifts.isEmpty()) {
            return plan;
        }

        // 7. Derive MixPolicy (reverse topological pass over committed lifts).
        Map<Integer, MixPolicy> resMixPolicy = computeMixPolicies(
            topoOrder,
            committedLifts
        );

        // 8. Materialize immutable PlanPolymorphismOverlay with honest TagCoverage labels.
        PlanPolymorphismOverlay overlay = buildOverlay(
            universe,
            catalog,
            plan,
            steps,
            stepRecipes,
            finalLeafDomains,
            committedLifts,
            rule1SlotPools,
            resMixPolicy
        );
        return overlay.isEmpty() ? plan : plan.withPolymorphismOverlay(overlay);
    }

    private static void collectAnchors(
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        IntOpenHashSet anchoredRes,
        boolean[] stepLocked
    ) {
        for (StackKey target : query.transientDemands().keySet()) {
            addIfValid(universe, target, anchoredRes);
        }
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            addIfValid(universe, fac, anchoredRes);
        }
        for (StackKey assumed : plan.assumedResources().keySet()) {
            addIfValid(universe, assumed, anchoredRes);
        }
        for (StackKey pref : belief.preferredResources()) {
            addIfValid(universe, pref, anchoredRes);
        }
        for (StackKey pinRes : belief.pinnedResourceRecipes().keySet()) {
            addIfValid(universe, pinRes, anchoredRes);
        }
        List<TransientStep> steps = plan.transientSteps();
        for (int i = 0; i < steps.size(); i++) {
            TransientStep s = steps.get(i);
            if (s.requiredMachine() != null) {
                addIfValid(universe, s.requiredMachine(), anchoredRes);
            }
            for (StackKey cat : s.requiredCatalysts()) {
                addIfValid(universe, cat, anchoredRes);
            }
            if (belief.pinnedRecipes().contains(s.recipeKey())) {
                stepLocked[i] = true;
            }
        }
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            for (StackKey seed : loop.workingSeedAmounts().keySet()) {
                addIfValid(universe, seed, anchoredRes);
            }
            for (int si : loop.transientStepIndices()) {
                if (si >= 0 && si < steps.size()) {
                    stepLocked[si] = true;
                    TransientStep s = steps.get(si);
                    for (StackKey k : s.inputs().keySet()) {
                        addIfValid(universe, k, anchoredRes);
                    }
                    for (StackKey k : s.outputs().keySet()) {
                        addIfValid(universe, k, anchoredRes);
                    }
                }
            }
        }
    }

    private static @Nullable TentativeLift tryLiftStepBackward(
        int stepIdx,
        TransientStep step,
        UniverseRecipe ur,
        RecipeUniverse universe,
        CompiledMappingCatalog catalog,
        MaterializedProductionPlan plan,
        IntOpenHashSet anchoredRes,
        Int2ObjectOpenHashMap<IntArrayList> producersByRes,
        Int2ObjectOpenHashMap<IntArrayList> consumersByRes,
        boolean[] stepIsLifted,
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes,
        IntPredicate recipeEligible
    ) {
        int[] candidateMappings = catalog.mappingIdsOfRecipeUnsafe(ur.recipeId());
        if (candidateMappings.length == 0) {
            return null;
        }
        // Identify primary deterministic output y that has a non-singleton downstream allowed set A(y).
        int primaryOutRes = -1;
        IntOpenHashSet allowedY = null;
        for (ProducedOutputSlot out : ur.outputs()) {
            if (!out.isDeterministic()) {
                continue;
            }
            int outRid = out.resourceId();
            if (anchoredRes.contains(outRid)) {
                continue;
            }
            StackKey outKey = universe.resourceOf(outRid);
            if (plan.ownedStockUsed().getOrDefault(outKey, 0L) > 0L
                    || plan.worldResourcesAcquired().getOrDefault(outKey, 0L) > 0L
                    || plan.assumedResources().getOrDefault(outKey, 0L) > 0L) {
                continue;
            }
            IntArrayList prods = producersByRes.get(outRid);
            if (prods == null || prods.size() != 1) {
                continue;
            }
            IntOpenHashSet aY = allowedByRes.get(outRid);
            if (aY != null && aY.size() >= 2) {
                primaryOutRes = outRid;
                allowedY = aY;
                break;
            }
        }
        if (primaryOutRes < 0 || allowedY == null) {
            return null;
        }

        // Fan-out soundness guard: if y feeds multiple downstream steps, none of them may be coupled lifted steps.
        IntArrayList yConsumers = consumersByRes.get(primaryOutRes);
        if (yConsumers != null && yConsumers.size() > 1) {
            for (int ci = 0; ci < yConsumers.size(); ci++) {
                if (stepIsLifted[yConsumers.getInt(ci)]) {
                    return null;
                }
            }
        }

        // Select the best compiled mapping containing (ur.recipeId(), primaryOutRes) under A(y).
        CompiledMappingRecipe bestMapping = null;
        RestrictionResult bestRes = null;
        MappingEntry bestWitnessEntry = null;

        for (int mid : candidateMappings) {
            CompiledMappingRecipe mr = catalog.mappingOf(mid);
            MappingEntry witnessEntry = findWitnessEntry(mr, ur.recipeId(), primaryOutRes);
            if (witnessEntry == null) {
                continue;
            }
            RestrictionResult res = mr.restrictByCodomain(universe, allowedY, recipeEligible);
            if (!res.isNonTrivial() || !containsRecipe(res.entries(), ur.recipeId())) {
                continue;
            }
            if (bestRes == null
                    || bestMapping == null
                    || res.domainResourceIds().size() > bestRes.domainResourceIds().size()
                    || (res.domainResourceIds().size() == bestRes.domainResourceIds().size()
                            && res.codomainResourceIds().size() > bestRes.codomainResourceIds().size())
                    || (res.domainResourceIds().size() == bestRes.domainResourceIds().size()
                            && res.codomainResourceIds().size() == bestRes.codomainResourceIds().size()
                            && mr.mappingId() < bestMapping.mappingId())) {
                bestMapping = mr;
                bestRes = res;
                bestWitnessEntry = witnessEntry;
            }
        }
        if (bestMapping == null || bestRes == null || bestWitnessEntry == null) {
            return null;
        }

        // Locate which concrete input resource in step.inputs() bound to witnessEntry.axisPoolId().
        int axisPoolId = bestWitnessEntry.axisPoolId();
        int axisSlotIdx = -1;
        List<ConsumedInputSlot> slots = ur.consumedInputs();
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).poolId() == axisPoolId) {
                axisSlotIdx = i;
                break;
            }
        }
        int axisInputResId = findConcreteInputInPool(universe, step, universe.poolOf(axisPoolId));
        if (axisInputResId < 0) {
            return null;
        }
        return new TentativeLift(
            stepIdx,
            bestMapping,
            ur,
            axisInputResId,
            axisSlotIdx,
            axisPoolId,
            primaryOutRes,
            bestRes
        );
    }

    private static void emitRule1Slots(
        int stepIdx,
        TransientStep step,
        UniverseRecipe ur,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        int skipPoolId,
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes,
        Map<Integer, Map<Integer, IntOpenHashSet>> rule1SlotPools
    ) {
        List<ConsumedInputSlot> slots = ur.consumedInputs();
        for (int si = 0; si < slots.size(); si++) {
            ConsumedInputSlot slot = slots.get(si);
            if (slot.poolId() == skipPoolId) {
                continue;
            }
            CandidatePool pool = universe.poolOf(slot.poolId());
            int concreteRes = findConcreteInputInPool(universe, step, pool);
            if (concreteRes < 0) {
                continue;
            }
            if (slot.predicate().isPresent()
                    || (slot.matchMode() != SlotMatchMode.identity
                            && slot.matchMode() != SlotMatchMode.identityAndComponent)) {
                intersectAllowed(allowedByRes, concreteRes, singletonSet(concreteRes));
                continue;
            }
            int[] mems = pool.memberIdsUnsafe();
            IntOpenHashSet validPool = new IntOpenHashSet(Math.max(2, mems.length * 2));
            validPool.add(concreteRes);
            for (int rid : mems) {
                StackKey k = universe.resourceOf(rid);
                if (!belief.bannedResources().contains(k)) {
                    validPool.add(rid);
                }
            }
            intersectAllowed(allowedByRes, concreteRes, validPool);
            if (validPool.size() >= 2) {
                rule1SlotPools.computeIfAbsent(stepIdx, k -> new LinkedHashMap<>()).put(si, validPool);
            }
        }
    }

    private static IntOpenHashSet filterLeafCandidates(
        int witnessResId,
        StackKey witnessKey,
        IntOpenHashSet allowed,
        AnalyzedProductionModel model,
        QuotientGraph graph,
        BeliefReachabilityIndex index,
        ProductionBeliefSnapshot belief
    ) {
        RecipeUniverse universe = model.universe();
        WorldTruthSnapshot worldTruth = universe.worldTruth();
        int witnessCid = graph.classIdOfResource(witnessResId);
        double witnessSolverCost = index.worldAcquisitionCost(witnessCid);
        boolean witnessLowRisk = belief.isBaseSupply(witnessKey)
                || index.isBaseSupplyClass(witnessCid)
                || !Double.isFinite(witnessSolverCost)
                || witnessSolverCost < highRiskCostThreshold;
        WorldSourceFact witnessFact = worldTruth.worldSources().get(witnessKey);
        double maxObjDiff = witnessFact != null
                ? Math.max(
                    witnessFact.objectiveDifficulty() * objectiveDiffMultiplier + 1.0,
                    witnessFact.objectiveDifficulty() + objectiveDiffSlack
                )
                : Double.POSITIVE_INFINITY;
        double maxSolverCost = witnessLowRisk
                ? Math.min(
                    highRiskCostThreshold - 1e-6,
                    Math.max(
                        Double.isFinite(witnessSolverCost) ? witnessSolverCost * objectiveDiffMultiplier : normalTierSolverFloorCap,
                        normalTierSolverFloorCap
                    )
                )
                : (Double.isFinite(witnessSolverCost) ? witnessSolverCost * objectiveDiffMultiplier : Double.POSITIVE_INFINITY);

        IntOpenHashSet out = new IntOpenHashSet(Math.min(allowed.size() * 2, 256));
        out.add(witnessResId);

        var it = allowed.iterator();
        while (it.hasNext()) {
            int rid = it.nextInt();
            if (rid == witnessResId) {
                continue;
            }
            StackKey key = universe.resourceOf(rid);
            if (belief.bannedResources().contains(key) || belief.blockedWorldSources().contains(key)) {
                continue;
            }
            if (index.isEcosystemBanned(namespaceOf(key))) {
                continue;
            }
            int cid = graph.classIdOfResource(rid);
            if (index.isClassBanned(cid)) {
                continue;
            }
            boolean eligibleWorld = belief.confirmedWorldSources().contains(key)
                    || belief.isBaseSupply(key)
                    || index.isWorldSource(cid);
            if (!eligibleWorld) {
                continue;
            }
            if (!belief.isBaseSupply(key)) {
                double solverCost = index.worldAcquisitionCost(cid);
                if (witnessLowRisk && (!Double.isFinite(solverCost) || solverCost >= highRiskCostThreshold)) {
                    continue;
                }
                WorldSourceFact candFact = worldTruth.worldSources().get(key);
                if (witnessFact != null && candFact != null) {
                    if (candFact.objectiveDifficulty() > maxObjDiff) {
                        continue;
                    }
                } else if (!Double.isFinite(solverCost) || solverCost > maxSolverCost) {
                    continue;
                }
            }
            out.add(rid);
        }
        return out;
    }

    private static IntOpenHashSet tightenLeafAgainstCommittedConsumers(
        int x0,
        IntOpenHashSet cand,
        @Nullable IntArrayList consumers,
        Map<Integer, CommittedLift> committedLifts,
        Map<Integer, Map<Integer, IntOpenHashSet>> rule1SlotPools,
        @Nullable UniverseRecipe[] stepRecipes,
        RecipeUniverse universe
    ) {
        IntOpenHashSet tight = new IntOpenHashSet(cand);
        if (consumers == null || consumers.isEmpty()) {
            return singletonSet(x0);
        }
        for (int ci = 0; ci < consumers.size(); ci++) {
            int stepIdx = consumers.getInt(ci);
            CommittedLift cl = committedLifts.get(stepIdx);
            UniverseRecipe ur = stepRecipes[stepIdx];
            if (ur == null) {
                return singletonSet(x0);
            }
            // Check every input slot in stepIdx that consumes x0.
            List<ConsumedInputSlot> slots = ur.consumedInputs();
            for (int si = 0; si < slots.size(); si++) {
                ConsumedInputSlot slot = slots.get(si);
                CandidatePool pool = universe.poolOf(slot.poolId());
                if (!poolContains(pool.memberIdsUnsafe(), x0)) {
                    continue;
                }
                if (cl != null && slot.poolId() == cl.tentative().axisPoolId()) {
                    tight.retainAll(cl.pruned().domainResourceIds());
                } else {
                    Map<Integer, IntOpenHashSet> slotMap = rule1SlotPools.get(stepIdx);
                    IntOpenHashSet allowedPool = slotMap != null ? slotMap.get(si) : null;
                    if (allowedPool == null) {
                        return singletonSet(x0);
                    }
                    tight.retainAll(allowedPool);
                }
            }
        }
        tight.add(x0);
        return tight;
    }

    private static void rePruneLiftsToTightLeaves(
        int[] topoOrder,
        RecipeUniverse universe,
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes,
        Int2ObjectOpenHashMap<IntOpenHashSet> finalLeafDomains,
        Map<Integer, CommittedLift> committedLifts,
        IntPredicate recipeEligible
    ) {
        Int2ObjectOpenHashMap<IntOpenHashSet> liveDomains = new Int2ObjectOpenHashMap<>();
        var it = finalLeafDomains.int2ObjectEntrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            liveDomains.put(e.getIntKey(), new IntOpenHashSet(e.getValue()));
        }
        for (int si : topoOrder) {
            CommittedLift cl = committedLifts.get(si);
            if (cl == null) {
                continue;
            }
            TentativeLift tent = cl.tentative();
            IntOpenHashSet upX = liveDomains.get(tent.axisInputResId());
            IntOpenHashSet allowedY = allowedByRes.get(tent.outputResId());
            if (upX == null || upX.size() < 2 || allowedY == null || allowedY.size() < 2) {
                committedLifts.remove(si);
                continue;
            }
            RestrictionResult pruned = tent.mapping().restrictByDomainAndCodomain(
                universe,
                upX,
                allowedY,
                recipeEligible
            );
            if (!pruned.isNonTrivial() || !containsRecipe(pruned.entries(), tent.witnessRecipe().recipeId())) {
                committedLifts.remove(si);
                continue;
            }
            committedLifts.put(si, new CommittedLift(tent, pruned));
            liveDomains.put(tent.outputResId(), new IntOpenHashSet(pruned.codomainResourceIds()));
        }
    }

    private static Map<Integer, MixPolicy> computeMixPolicies(
        int[] topoOrder,
        Map<Integer, CommittedLift> committedLifts
    ) {
        Map<Integer, MixPolicy> policyByRes = new HashMap<>();
        // Reverse topological pass: propagate uniformPerBatch upstream whenever a lifted step consumes > 1 per batch.
        for (int ti = topoOrder.length - 1; ti >= 0; ti--) {
            int si = topoOrder[ti];
            CommittedLift cl = committedLifts.get(si);
            if (cl == null) {
                continue;
            }
            TentativeLift tent = cl.tentative();
            MixPolicy outPolicy = policyByRes.getOrDefault(tent.outputResId(), MixPolicy.mixable);
            MixPolicy inPolicy = (tent.mapping().axisInputAmount() > 1L || outPolicy == MixPolicy.uniformPerBatch)
                    ? MixPolicy.uniformPerBatch
                    : MixPolicy.mixable;
            policyByRes.merge(
                tent.axisInputResId(),
                inPolicy,
                (a, b) -> (a == MixPolicy.uniformPerBatch || b == MixPolicy.uniformPerBatch)
                        ? MixPolicy.uniformPerBatch
                        : MixPolicy.mixable
            );
        }
        return policyByRes;
    }

    private static PlanPolymorphismOverlay buildOverlay(
        RecipeUniverse universe,
        CompiledMappingCatalog catalog,
        MaterializedProductionPlan plan,
        List<TransientStep> steps,
        @Nullable UniverseRecipe[] stepRecipes,
        Int2ObjectOpenHashMap<IntOpenHashSet> finalLeafDomains,
        Map<Integer, CommittedLift> committedLifts,
        Map<Integer, Map<Integer, IntOpenHashSet>> rule1SlotPools,
        Map<Integer, MixPolicy> resMixPolicy
    ) {
        Map<StackKey, ResourceDomain> acquireDomains = new LinkedHashMap<>();
        Int2ObjectOpenHashMap<ResourceDomain> domainByRes = new Int2ObjectOpenHashMap<>();

        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            if (we.getValue() <= 0L) {
                continue;
            }
            StackKey witness = we.getKey();
            int x0 = universe.resourceIdOf(witness);
            IntOpenHashSet domSet = finalLeafDomains.get(x0);
            if (domSet == null || domSet.size() < 2) {
                continue;
            }
            MixPolicy policy = resMixPolicy.getOrDefault(x0, MixPolicy.mixable);
            ResourceDomain rd = toResourceDomain(universe, catalog, x0, domSet, policy);
            acquireDomains.put(witness, rd);
            domainByRes.put(x0, rd);
        }

        Map<Integer, LiftedStepFamily> liftedSteps = new LinkedHashMap<>();
        for (Map.Entry<Integer, CommittedLift> ce : committedLifts.entrySet()) {
            int si = ce.getKey();
            CommittedLift cl = ce.getValue();
            TentativeLift tent = cl.tentative();
            RestrictionResult pruned = cl.pruned();

            MixPolicy inPolicy = resMixPolicy.getOrDefault(tent.axisInputResId(), MixPolicy.mixable);
            MixPolicy outPolicy = resMixPolicy.getOrDefault(tent.outputResId(), MixPolicy.mixable);
            ResourceDomain inDom = toResourceDomain(
                universe,
                catalog,
                tent.axisInputResId(),
                pruned.domainResourceIds(),
                inPolicy
            );
            ResourceDomain outDom = toResourceDomain(
                universe,
                catalog,
                tent.outputResId(),
                pruned.codomainResourceIds(),
                outPolicy
            );
            domainByRes.put(tent.outputResId(), outDom);
            liftedSteps.put(
                si,
                new LiftedStepFamily(
                    si,
                    tent.mapping().mappingId(),
                    tent.witnessRecipe().key(),
                    pruned.entries().size(),
                    tent.axisSlotIndex(),
                    inDom,
                    outDom,
                    inPolicy
                )
            );
        }

        // Populate stepInputSlotDomains for every transient step slot backed by a generalized upstream resource.
        Map<Integer, Map<Integer, ResourceDomain>> stepSlotDomains = new LinkedHashMap<>();
        for (int si = 0; si < steps.size(); si++) {
            UniverseRecipe ur = stepRecipes[si];
            if (ur == null) {
                continue;
            }
            TransientStep step = steps.get(si);
            LiftedStepFamily lifted = liftedSteps.get(si);
            Map<Integer, ResourceDomain> slotMap = new LinkedHashMap<>();
            List<ConsumedInputSlot> slots = ur.consumedInputs();
            for (int slotIdx = 0; slotIdx < slots.size(); slotIdx++) {
                ConsumedInputSlot slot = slots.get(slotIdx);
                if (lifted != null && slotIdx == lifted.axisInputSlotIndex()) {
                    slotMap.put(slotIdx, lifted.inputDomain());
                    continue;
                }
                int concreteRes = findConcreteInputInPool(universe, step, universe.poolOf(slot.poolId()));
                if (concreteRes < 0) {
                    continue;
                }
                ResourceDomain upstreamDom = domainByRes.get(concreteRes);
                if (upstreamDom != null && upstreamDom.isGeneralized()) {
                    slotMap.put(slotIdx, upstreamDom);
                } else {
                    Map<Integer, IntOpenHashSet> r1 = rule1SlotPools.get(si);
                    IntOpenHashSet poolSet = r1 != null ? r1.get(slotIdx) : null;
                    if (poolSet != null && poolSet.size() >= 2) {
                        slotMap.put(slotIdx, toResourceDomain(universe, catalog, concreteRes, poolSet, MixPolicy.mixable));
                    }
                }
            }
            if (!slotMap.isEmpty()) {
                stepSlotDomains.put(si, slotMap);
            }
        }

        return new PlanPolymorphismOverlay(acquireDomains, stepSlotDomains, liftedSteps);
    }

    private static ResourceDomain toResourceDomain(
        RecipeUniverse universe,
        CompiledMappingCatalog catalog,
        int witnessResId,
        IntOpenHashSet members,
        MixPolicy mixPolicy
    ) {
        StackKey witness = universe.resourceOf(witnessResId);
        List<StackKey> others = new ArrayList<>(Math.max(1, members.size() - 1));
        var it = members.iterator();
        while (it.hasNext()) {
            int rid = it.nextInt();
            if (rid != witnessResId) {
                others.add(universe.resourceOf(rid));
            }
        }
        others.sort(Comparator.naturalOrder());
        List<StackKey> ordered = new ArrayList<>(others.size() + 1);
        ordered.add(witness);
        ordered.addAll(others);
        TagCoverage coverage = catalog.findBestTagCoverage(witnessResId, members);
        return new ResourceDomain(witness, ordered, coverage, mixPolicy);
    }

    private static IntPredicate buildMappingRecipePredicate(
        AnalyzedProductionModel model,
        BeliefReachabilityIndex index,
        ProductionBeliefSnapshot belief
    ) {
        RecipeUniverse universe = model.universe();
        QuotientGraph graph = model.quotientGraph();
        CompiledMappingCatalog catalog = model.mappingCatalog();
        return urid -> {
            UniverseRecipe cand = universe.recipeOf(urid);
            if (belief.bannedRecipes().contains(cand.key())) {
                return false;
            }
            String recNs = cand.key().explicitRecipeId().isPresent()
                    ? cand.key().explicitRecipeId().get().getNamespace()
                    : namespaceOf(cand.key().systemId().toString());
            if (index.isEcosystemBanned(recNs)) {
                return false;
            }
            int qrid = catalog.quotientRecipeIdOfUniverseRecipe(urid);
            if (qrid >= 0) {
                RecipeRegime reg = model.regimeOf(qrid);
                if (reg == RecipeRegime.excludedNonCraftable
                        || reg == RecipeRegime.thermodynamicAnomaly
                        || reg == RecipeRegime.stockOnlySalvage) {
                    return false;
                }
                if (reg == RecipeRegime.wormholeInfrastructure) {
                    List<String> wids = BeliefReachabilityIndex.wormholeIdsOfRecipe(model, qrid);
                    boolean enabled = false;
                    for (String wid : wids) {
                        if (belief.enabledWormholeIds().contains(wid)) {
                            enabled = true;
                            break;
                        }
                    }
                    if (!enabled) {
                        return false;
                    }
                }
            }
            for (ProducedOutputSlot out : cand.outputs()) {
                StackKey ok = universe.resourceOf(out.resourceId());
                if (belief.bannedResources().contains(ok) || index.isClassBanned(graph.classIdOfResource(out.resourceId()))) {
                    return false;
                }
            }
            return true;
        };
    }

    private static boolean hasUniformPerBatchConsumer(
        int resId,
        Int2ObjectOpenHashMap<IntArrayList> consumersByRes,
        Map<Integer, TentativeLift> tentativeLifts
    ) {
        IntArrayList consumers = consumersByRes.get(resId);
        if (consumers == null) {
            return false;
        }
        for (int i = 0; i < consumers.size(); i++) {
            TentativeLift lift = tentativeLifts.get(consumers.getInt(i));
            if (lift != null && lift.axisInputResId() == resId && lift.mapping().axisInputAmount() > 1L) {
                return true;
            }
        }
        return false;
    }

    private static int[] computeStepTopoOrder(
        RecipeUniverse universe,
        List<TransientStep> steps,
        Int2ObjectOpenHashMap<IntArrayList> producersByRes
    ) {
        int n = steps.size();
        int[] inDeg = new int[n];
        @SuppressWarnings("unchecked")
        IntArrayList[] adj = new IntArrayList[n];
        for (int i = 0; i < n; i++) {
            TransientStep s = steps.get(i);
            IntOpenHashSet seenPred = new IntOpenHashSet(4);
            for (StackKey inKey : s.inputs().keySet()) {
                int rid = universe.resourceIdOf(inKey);
                IntArrayList prods = rid >= 0 ? producersByRes.get(rid) : null;
                if (prods == null) {
                    continue;
                }
                for (int pi = 0; pi < prods.size(); pi++) {
                    int p = prods.getInt(pi);
                    if (p != i && p < i && seenPred.add(p)) {
                        if (adj[p] == null) {
                            adj[p] = new IntArrayList(2);
                        }
                        adj[p].add(i);
                        inDeg[i]++;
                    }
                }
            }
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>(n);
        for (int i = 0; i < n; i++) {
            if (inDeg[i] == 0) {
                queue.addLast(i);
            }
        }
        int[] order = new int[n];
        int pos = 0;
        boolean[] emitted = new boolean[n];
        while (!queue.isEmpty()) {
            int u = queue.removeFirst();
            order[pos++] = u;
            emitted[u] = true;
            if (adj[u] != null) {
                for (int k = 0; k < adj[u].size(); k++) {
                    int v = adj[u].getInt(k);
                    if (--inDeg[v] == 0) {
                        queue.addLast(v);
                    }
                }
            }
        }
        for (int i = 0; i < n && pos < n; i++) {
            if (!emitted[i]) {
                order[pos++] = i;
            }
        }
        return order;
    }

    private static @Nullable UniverseRecipe resolveConcreteRecipe(RecipeUniverse universe, TransientStep step) {
        UniverseRecipe direct = universe.recipeByKey(step.recipeKey());
        if (direct != null && matchesStepOutputs(universe, direct, step)) {
            return direct;
        }
        for (UniverseRecipe cand : universe.recipes()) {
            if (cand.key().equals(step.recipeKey()) && matchesStepOutputs(universe, cand, step)) {
                return cand;
            }
        }
        return direct;
    }

    private static boolean matchesStepOutputs(RecipeUniverse universe, UniverseRecipe ur, TransientStep step) {
        for (ProducedOutputSlot out : ur.outputs()) {
            if (out.isDeterministic() && !step.outputs().containsKey(universe.resourceOf(out.resourceId()))) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable MappingEntry findWitnessEntry(CompiledMappingRecipe mr, int recipeId, int outResId) {
        for (MappingEntry e : mr.entries()) {
            if (e.recipeId() == recipeId && e.outputResourceId() == outResId) {
                return e;
            }
        }
        return null;
    }

    private static boolean containsRecipe(List<MappingEntry> entries, int recipeId) {
        for (MappingEntry e : entries) {
            if (e.recipeId() == recipeId) {
                return true;
            }
        }
        return false;
    }

    private static int findConcreteInputInPool(RecipeUniverse universe, TransientStep step, CandidatePool pool) {
        for (int rid : pool.memberIdsUnsafe()) {
            if (step.inputs().containsKey(universe.resourceOf(rid))) {
                return rid;
            }
        }
        return -1;
    }

    private static boolean poolContains(int[] members, int target) {
        for (int rid : members) {
            if (rid == target) {
                return true;
            }
        }
        return false;
    }

    private static void lockAllInputs(
        RecipeUniverse universe,
        TransientStep step,
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes
    ) {
        for (StackKey k : step.inputs().keySet()) {
            int rid = universe.resourceIdOf(k);
            if (rid >= 0) {
                intersectAllowed(allowedByRes, rid, singletonSet(rid));
            }
        }
    }

    private static void intersectAllowed(
        Int2ObjectOpenHashMap<IntOpenHashSet> allowedByRes,
        int resId,
        IntSet constraint
    ) {
        if (!constraint.contains(resId)) {
            allowedByRes.put(resId, singletonSet(resId));
            return;
        }
        IntOpenHashSet existing = allowedByRes.get(resId);
        if (existing == null) {
            allowedByRes.put(resId, new IntOpenHashSet(constraint));
        } else {
            existing.retainAll(constraint);
            existing.add(resId);
        }
    }

    private static IntOpenHashSet singletonSet(int resId) {
        IntOpenHashSet s = new IntOpenHashSet(2);
        s.add(resId);
        return s;
    }

    private static void addIfValid(RecipeUniverse universe, StackKey key, IntOpenHashSet target) {
        int rid = universe.resourceIdOf(key);
        if (rid >= 0) {
            target.add(rid);
        }
    }

    private static String namespaceOf(StackKey key) {
        return namespaceOf(key.displayId());
    }

    private static String namespaceOf(String id) {
        int sep = id.indexOf(':');
        return sep > 0 ? id.substring(0, sep) : "";
    }
}
