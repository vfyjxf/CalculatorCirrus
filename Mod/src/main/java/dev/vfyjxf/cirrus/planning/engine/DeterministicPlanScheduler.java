package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ExecutionPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ResolvedChannelBinding;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SlotBindingSpec;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SteadyCycleLoopStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayKind;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.engine.FacilityProvisioner.ProvisioningOutcome;
import dev.vfyjxf.cirrus.planning.engine.FacilityProvisioner.TierProvisionFlow;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActionKind;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeAction;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeInputSlot;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeOutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.OwnedChannelBinding;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ContainerChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.SeedChannel;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;

/**
 * Stage 3: Pure deterministic Tarjan-SCC scheduler (zero recipe substitution, zero nested sub-LP,
 * zero silent base-acquisition fallback).
 *
 * <p>Performs:
 * <ol>
 *     <li>Per-slot multi-candidate routing extraction from LP {@code tagRoute} / {@code stockTagRoute}
 *         flows (preserving multi-candidate splits across concrete batch slices);</li>
 *     <li>Tarjan SCC condensation of the active action dependency graph into a genuine DAG;</li>
 *     <li>Reverse-topological exact integer batch rounding across the condensation DAG, with
 *         intra-SCC integer fixed-point iteration for cyclic / self-amplifying SCCs;</li>
 *     <li>Strict phase stock reservation so Stage 2 facility provisioning (Phase A) never steals
 *         initial stock claimed by Stage 1 primary production (Phase B);</li>
 *     <li>Forward causal emission (with executable unrolling inside cyclic SCCs) enforcing strict
 *         {@code baseSource} legality and non-negative live-pool conservation at every step.</li>
 * </ol>
 */
public final class DeterministicPlanScheduler {

    private static final int maxSccFixedPointIterations = 64;
    private static final int maxCyclicUnrollSteps = 2048;

    private DeterministicPlanScheduler() {}

    /**
     * Raised when deterministic integer scheduling encounters an unsatisfiable deficit (e.g. a
     * non-{@code baseSource} resource shortfall, stock depletion, or ungrounded cycle deadlock).
     */
    public static final class SchedulingInfeasibleException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int globalResourceId;
        private final ComponentStackKey resource;
        private final long shortfall;
        private final ExecutionPhase phase;

        public SchedulingInfeasibleException(
            int globalResourceId,
            ComponentStackKey resource,
            long shortfall,
            ExecutionPhase phase,
            String message
        ) {
            super(message);
            this.globalResourceId = globalResourceId;
            this.resource = Objects.requireNonNull(resource, "resource");
            this.shortfall = shortfall;
            this.phase = Objects.requireNonNull(phase, "phase");
        }

        public int globalResourceId() {
            return globalResourceId;
        }

        public ComponentStackKey resource() {
            return resource;
        }

        public long shortfall() {
            return shortfall;
        }

        public ExecutionPhase phase() {
            return phase;
        }
    }

    /**
     * Exact integer-rounded pre-plan for a single {@link FlowSolution}, shared across Stage 1/2/3 so
     * stock reservations, durability budgets, channel counts, and integer shortfalls are 100% unified.
     */
    public record PlannedFlowPhase(
        FlowSolution solution,
        Map<Integer, Long> demandsByGlobalRes,
        SccCondensation condensation,
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction,
        Map<Integer, List<ConcreteBatchSlice>> slicesByAction,
        Map<Integer, Long> exactBatchesByAction,
        Map<Integer, Long> exactStockConsumedByGlobal,
        Map<ChannelKey, ReusableChannel> neededChannels,
        Map<ChannelKey, Long> exactChannelUnitsRequired,
        Map<ChannelKey, Long> exactDurabilityConsumedByChannel,
        Map<Integer, Long> uncoveredNonBaseShortfallsByGlobal
    ) {}

    public static ExecutionGraph schedule(
        ResolvedWorldView world,
        ProvisioningOutcome stage2,
        FlowSolution stage1,
        Map<Integer, Long> primaryTargetDemandsByGlobalRes
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(stage2, "stage2");
        Objects.requireNonNull(stage1, "stage1");
        Objects.requireNonNull(primaryTargetDemandsByGlobalRes, "primaryTargetDemandsByGlobalRes");
        return scheduleInternal(world, stage2, stage1, null, primaryTargetDemandsByGlobalRes);
    }

    public static ExecutionGraph schedulePlanned(
        ResolvedWorldView world,
        ProvisioningOutcome stage2,
        List<PlannedFlowPhase> stage1Phases,
        Map<Integer, Long> primaryTargetDemandsByGlobalRes
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(stage2, "stage2");
        Objects.requireNonNull(stage1Phases, "stage1Phases");
        Objects.requireNonNull(primaryTargetDemandsByGlobalRes, "primaryTargetDemandsByGlobalRes");
        return scheduleInternal(world, stage2, null, stage1Phases, primaryTargetDemandsByGlobalRes);
    }

    private static ExecutionGraph scheduleInternal(
        ResolvedWorldView world,
        ProvisioningOutcome stage2,
        @Nullable FlowSolution fallbackStage1,
        @Nullable List<PlannedFlowPhase> prePlannedStage1Phases,
        Map<Integer, Long> primaryTargetDemandsByGlobalRes
    ) {
        SchedulerState state = new SchedulerState(world, stage2.stage1ReservedStockByGlobalRes());

        // Phase A: Stage 2 facility provisioning (strictly ordered Tier 1 .. Tier K, catalyst sub-tiers first).
        // Enforce Stage 1 stock reservations so Phase A matches Stage 2's exact planned stock budget!
        state.enforceStage1Reservation = true;
        for (TierProvisionFlow tierFlow : stage2.tierFlows()) {
            if (!tierFlow.plannedPhases().isEmpty()) {
                for (PlannedFlowPhase pp : tierFlow.plannedPhases()) {
                    emitPlannedFlowPhase(state, pp, ExecutionPhase.facilityProvisioning);
                }
            } else if (tierFlow.flowSolution() != null) {
                PlannedFlowPhase planned = planFlowPhase(
                    world,
                    tierFlow.flowSolution(),
                    tierFlow.tierDemandsByGlobalRes(),
                    state.snapshotAvailableInitialStock(),
                    state.livePool
                );
                emitPlannedFlowPhase(state, planned, ExecutionPhase.facilityProvisioning);
            }
            for (ChannelProvisionPlan plan : tierFlow.channelsBuiltAtTier()) {
                if (!plan.worldConstructible()) {
                    int itemGlobal = resolveGlobalResId(world.graph(), plan.itemBuilt());
                    if (itemGlobal >= 0) {
                        state.ensureAvailable(itemGlobal, plan.quantityToBuild(), ExecutionPhase.facilityProvisioning);
                        state.consumeFromPool(itemGlobal, plan.quantityToBuild(), ExecutionPhase.facilityProvisioning);
                    }
                }
                ProvisionChannelStep provStep = new ProvisionChannelStep(
                    state.nextStepIndex(),
                    plan.channel(),
                    plan.itemBuilt(),
                    plan.quantityToBuild(),
                    plan.bootstrapTier(),
                    plan.additionalUnlockedChannels(),
                    plan.worldConstructible()
                );
                state.emit(provStep);
                state.registerProvisionedChannel(provStep);
            }
        }

        // Phase B: Stage 1 primary consumable production (all remaining stock now available!).
        state.enforceStage1Reservation = false;
        if (prePlannedStage1Phases != null && !prePlannedStage1Phases.isEmpty()) {
            for (PlannedFlowPhase pp : prePlannedStage1Phases) {
                emitPlannedFlowPhase(state, pp, ExecutionPhase.primaryProduction);
            }
        } else if (fallbackStage1 != null) {
            PlannedFlowPhase planned = planFlowPhase(
                world,
                fallbackStage1,
                primaryTargetDemandsByGlobalRes,
                state.snapshotAvailableInitialStock(),
                state.livePool
            );
            emitPlannedFlowPhase(state, planned, ExecutionPhase.primaryProduction);
        }

        // Finalize primary targets from live pool so leftover livePool equals exact surplus byproducts.
        for (Map.Entry<Integer, Long> targetEntry : primaryTargetDemandsByGlobalRes.entrySet()) {
            int gRes = targetEntry.getKey();
            long need = targetEntry.getValue();
            state.ensureAvailable(gRes, need, ExecutionPhase.primaryProduction);
            state.consumeFromPool(gRes, need, ExecutionPhase.primaryProduction);
        }

        return state.finish(stage2.allProvisionPlans());
    }

    public static PlannedFlowPhase planFlowPhase(
        ResolvedWorldView world,
        FlowSolution sol,
        Map<Integer, Long> phaseDemandsGlobal,
        Int2LongOpenHashMap availableInitialStock,
        Int2LongOpenHashMap initialLivePool
    ) {
        ActiveCone cone = sol.cone();
        List<Integer> activeActionIds = new ArrayList<>(sol.actionFlows().keySet());
        Int2LongOpenHashMap plannedPool = new Int2LongOpenHashMap(initialLivePool);
        Int2LongOpenHashMap plannedInitialStock = new Int2LongOpenHashMap(availableInitialStock);
        Int2LongOpenHashMap nettedInitialStock = new Int2LongOpenHashMap();
        Int2LongLinkedOpenHashMap residualDemand = new Int2LongLinkedOpenHashMap();

        for (Map.Entry<Integer, Long> e : phaseDemandsGlobal.entrySet()) {
            addDemandWithOpportunisticNetting(
                e.getKey(),
                e.getValue(),
                residualDemand,
                plannedPool,
                plannedInitialStock,
                nettedInitialStock
            );
        }

        if (activeActionIds.isEmpty()) {
            Map<Integer, Long> exactStock = computeExactStockConsumed(availableInitialStock, plannedInitialStock);
            Map<Integer, Long> shortfalls = collectUncoveredNonBaseShortfalls(world, residualDemand);
            return new PlannedFlowPhase(
                sol,
                Map.copyOf(phaseDemandsGlobal),
                new SccCondensation(List.of(), new IntOpenHashSet()),
                Map.of(),
                Map.of(),
                Map.of(),
                exactStock,
                Map.of(),
                Map.of(),
                Map.of(),
                shortfalls
            );
        }

        // 1. Extract per-slot multi-candidate routing weights for every active action from LP tag routes.
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction = new LinkedHashMap<>(activeActionIds.size() * 2);
        for (int aid : activeActionIds) {
            ConeAction action = cone.actions().get(aid);
            slotRoutesByAction.put(aid, extractSlotRoutes(cone, sol, action));
        }

        // 2. Build Tarjan SCC condensation DAG over active actions (ordered source SCC -> sink SCC).
        SccCondensation condensation = computeTarjanSccCondensation(cone, activeActionIds, slotRoutesByAction);

        // 3. Reverse-topological exact integer batch computation across the condensation DAG.
        //    Track DYNAMIC remaining LP output per global resource so multi-producer splits normalize accurately!
        Int2DoubleOpenHashMap remainingLpOutputByGlobal = new Int2DoubleOpenHashMap();
        Int2IntOpenHashMap remainingProducersByGlobal = new Int2IntOpenHashMap();
        Int2ObjectOpenHashMap<IntOpenHashSet> producerSccsByGlobal = new Int2ObjectOpenHashMap<>();
        for (int sccIdx = 0; sccIdx < condensation.sccs.size(); sccIdx++) {
            for (int aid : condensation.sccs.get(sccIdx)) {
                ConeAction a = cone.actions().get(aid);
                double flow = sol.actionFlows().getOrDefault(aid, 0.0);
                for (ConeOutputSlot out : a.outputs()) {
                    if (out.carrierReturnByproduct()) {
                        continue;
                    }
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    remainingLpOutputByGlobal.addTo(gOut, flow * out.amount() * out.chance());
                    remainingProducersByGlobal.addTo(gOut, 1);
                    producerSccsByGlobal.computeIfAbsent(gOut, k -> new IntOpenHashSet(2)).add(sccIdx);
                }
            }
        }

        Map<Integer, List<ConcreteBatchSlice>> slicesByAction = new LinkedHashMap<>(activeActionIds.size() * 2);

        for (int sccIdx = condensation.sccs.size() - 1; sccIdx >= 0; sccIdx--) {
            int[] sccActions = condensation.sccs.get(sccIdx);
            boolean isCyclic = sccActions.length > 1 || condensation.hasSelfLoop.contains(sccActions[0]);
            if (!isCyclic) {
                int aid = sccActions[0];
                planAcyclicSingletonAction(
                    cone,
                    sol,
                    aid,
                    slotRoutesByAction.getOrDefault(aid, List.of()),
                    residualDemand,
                    plannedPool,
                    plannedInitialStock,
                    nettedInitialStock,
                    remainingLpOutputByGlobal,
                    remainingProducersByGlobal,
                    slicesByAction
                );
            } else {
                planCyclicSccFixedPoint(
                    world,
                    cone,
                    sol,
                    sccIdx,
                    sccActions,
                    slotRoutesByAction,
                    producerSccsByGlobal,
                    residualDemand,
                    plannedPool,
                    plannedInitialStock,
                    nettedInitialStock,
                    remainingLpOutputByGlobal,
                    remainingProducersByGlobal,
                    slicesByAction
                );
            }
        }

        // Summarize exact integer batches, exact integer stock, exact durability, and any uncovered non-base shortfalls.
        PlanningMode planningMode = world.strategy().planningMode();
        boolean isThroughputMode = planningMode instanceof PlanningMode.TargetThroughputRate;
        Map<Integer, Long> exactBatchesByAction = new LinkedHashMap<>(slicesByAction.size() * 2);
        Map<ChannelKey, ReusableChannel> neededChannels = new LinkedHashMap<>();
        Map<ChannelKey, Long> exactChannelUnits = new LinkedHashMap<>();
        Map<ChannelKey, Long> exactDurability = new LinkedHashMap<>();

        for (Map.Entry<Integer, List<ConcreteBatchSlice>> e : slicesByAction.entrySet()) {
            int aid = e.getKey();
            long batches = 0L;
            for (ConcreteBatchSlice sl : e.getValue()) {
                batches = safeAdd(batches, sl.batches);
            }
            if (batches <= 0L) {
                continue;
            }
            exactBatchesByAction.put(aid, batches);
            ConeAction action = cone.actions().get(aid);
            for (ReusableChannel ch : action.requiredChannels()) {
                ChannelKey ck = ch.key();
                neededChannels.putIfAbsent(ck, ch);
                long req = ch.requiredCount(planningMode);
                if (isThroughputMode) {
                    exactChannelUnits.merge(ck, req, Long::sum);
                } else {
                    exactChannelUnits.merge(ck, req, Math::max);
                }
                if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                    long dur = SafeMath.mulSaturating(batches, cc.durabilityCostPerBatch());
                    exactDurability.merge(ck, dur, SafeMath::addSaturating);
                }
            }
        }

        Map<Integer, Long> exactStockConsumed = computeExactStockConsumed(availableInitialStock, plannedInitialStock);
        Map<Integer, Long> uncoveredShortfalls = collectUncoveredNonBaseShortfalls(world, residualDemand);

        return new PlannedFlowPhase(
            sol,
            Map.copyOf(phaseDemandsGlobal),
            condensation,
            slotRoutesByAction,
            slicesByAction,
            Map.copyOf(exactBatchesByAction),
            exactStockConsumed,
            Map.copyOf(neededChannels),
            Map.copyOf(exactChannelUnits),
            Map.copyOf(exactDurability),
            uncoveredShortfalls
        );
    }

    private static Map<Integer, Long> computeExactStockConsumed(
        Int2LongOpenHashMap initialStock,
        Int2LongOpenHashMap remainingStock
    ) {
        Map<Integer, Long> consumed = new LinkedHashMap<>();
        var it = initialStock.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            int g = e.getIntKey();
            long before = e.getLongValue();
            long after = remainingStock.getOrDefault(g, 0L);
            if (before > after) {
                consumed.put(g, before - after);
            }
        }
        return Map.copyOf(consumed);
    }

    private static Map<Integer, Long> collectUncoveredNonBaseShortfalls(
        ResolvedWorldView world,
        Int2LongLinkedOpenHashMap residualDemand
    ) {
        Map<Integer, Long> shortfalls = new LinkedHashMap<>();
        var it = residualDemand.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            long rem = e.getLongValue();
            if (rem > 0L && !world.resourceStatus(e.getIntKey()).baseSource()) {
                shortfalls.put(e.getIntKey(), rem);
            }
        }
        return Map.copyOf(shortfalls);
    }

    private static void emitPlannedFlowPhase(
        SchedulerState state,
        PlannedFlowPhase planned,
        ExecutionPhase phase
    ) {
        ActiveCone cone = planned.solution().cone();
        SccCondensation condensation = planned.condensation();
        if (condensation.sccs.isEmpty()) {
            for (Map.Entry<Integer, Long> e : planned.demandsByGlobalRes().entrySet()) {
                state.ensureAvailable(e.getKey(), e.getValue(), phase);
            }
            return;
        }
        for (int sccIdx = 0; sccIdx < condensation.sccs.size(); sccIdx++) {
            int[] sccActions = condensation.sccs.get(sccIdx);
            boolean isCyclic = sccActions.length > 1 || condensation.hasSelfLoop.contains(sccActions[0]);
            if (!isCyclic) {
                int aid = sccActions[0];
                List<ConcreteBatchSlice> slices = planned.slicesByAction().get(aid);
                if (slices == null || slices.isEmpty()) {
                    continue;
                }
                ConeAction a = cone.actions().get(aid);
                List<SlotRouteSpec> routes = planned.slotRoutesByAction().getOrDefault(aid, List.of());
                for (ConcreteBatchSlice slice : slices) {
                    emitConcreteSlice(state, cone, a, routes, slice, slice.batches, phase);
                }
            } else {
                emitCyclicSccCausally(state, cone, sccActions, planned.slotRoutesByAction(), planned.slicesByAction(), phase);
            }
        }
    }

    private static void planAcyclicSingletonAction(
        ActiveCone cone,
        FlowSolution sol,
        int aid,
        List<SlotRouteSpec> slotRoutes,
        Int2LongLinkedOpenHashMap residualDemand,
        Int2LongOpenHashMap plannedPool,
        Int2LongOpenHashMap plannedInitialStock,
        Int2LongOpenHashMap nettedInitialStock,
        Int2DoubleOpenHashMap remainingLpOutputByGlobal,
        Int2IntOpenHashMap remainingProducersByGlobal,
        Map<Integer, List<ConcreteBatchSlice>> slicesByAction
    ) {
        ConeAction a = cone.actions().get(aid);
        double flow = sol.actionFlows().getOrDefault(aid, 0.0);

        long neededBatches = 0L;
        for (ConeOutputSlot out : a.outputs()) {
            if (out.carrierReturnByproduct()) {
                continue;
            }
            int gOut = cone.globalResIds()[out.localResourceId()];
            int remProds = remainingProducersByGlobal.addTo(gOut, -1) - 1;
            double myLpOut = flow * out.amount() * out.chance();
            double remLpOut = Math.max(1e-9, remainingLpOutputByGlobal.get(gOut));
            remainingLpOutputByGlobal.put(gOut, Math.max(0.0, remLpOut - myLpOut));
            long remNeed = residualDemand.getOrDefault(gOut, 0L);
            if (remNeed <= 0L) {
                continue;
            }
            long assignedNeed;
            if (remProds <= 0) {
                assignedNeed = remNeed;
            } else {
                double share = Math.min(1.0, Math.max(0.0, myLpOut / remLpOut));
                assignedNeed = Math.min(remNeed, (long) Math.ceil(remNeed * share - 1e-9));
            }
            long batchForOut = computeBatchesForOutput(assignedNeed, out.amount(), out.chance());
            if (batchForOut > neededBatches) {
                neededBatches = batchForOut;
            }
        }

        if (neededBatches > 0L && slotRoutes != null) {
            long cap = computeMaxStockOnlyBatches(slotRoutes, plannedInitialStock);
            if (cap < Long.MAX_VALUE) {
                neededBatches = Math.min(neededBatches, Math.max(0L, cap));
            }
        }
        if (neededBatches <= 0L) {
            return;
        }

        List<ConcreteBatchSlice> slices = buildConcreteSlices(neededBatches, slotRoutes, plannedInitialStock);
        slicesByAction.put(aid, slices);

        // Credit outputs against residualDemand (never push future outputs into plannedPool during reverse sweep!).
        for (ConeOutputSlot out : a.outputs()) {
            int gOut = cone.globalResIds()[out.localResourceId()];
            long produced = effectiveBatchOutput(neededBatches, out.amount(), out.chance());
            if (produced <= 0L) {
                continue;
            }
            if (!out.carrierReturnByproduct()) {
                long curNeed = residualDemand.getOrDefault(gOut, 0L);
                if (curNeed > 0L) {
                    long cover = Math.min(curNeed, produced);
                    residualDemand.put(gOut, curNeed - cover);
                }
            }
        }

        // Propagate exact per-slice concrete input demands upstream.
        for (ConcreteBatchSlice slice : slices) {
            for (int si = 0; si < slotRoutes.size(); si++) {
                SlotRouteSpec sr = slotRoutes.get(si);
                int chosenGlobal = slice.chosenGlobalBySlot[si];
                long totalIn = safeMul(slice.batches, sr.amountPerBatch);
                if (sr.stockOnly) {
                    long avail = plannedInitialStock.getOrDefault(chosenGlobal, 0L);
                    plannedInitialStock.put(chosenGlobal, Math.max(0L, avail - totalIn));
                } else {
                    addDemandWithOpportunisticNetting(
                        chosenGlobal,
                        totalIn,
                        residualDemand,
                        plannedPool,
                        plannedInitialStock,
                        nettedInitialStock
                    );
                }
            }
        }
    }

    private static void planCyclicSccFixedPoint(
        ResolvedWorldView world,
        ActiveCone cone,
        FlowSolution sol,
        int sccIdx,
        int[] sccActions,
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction,
        Int2ObjectOpenHashMap<IntOpenHashSet> producerSccsByGlobal,
        Int2LongLinkedOpenHashMap residualDemand,
        Int2LongOpenHashMap plannedPool,
        Int2LongOpenHashMap plannedInitialStock,
        Int2LongOpenHashMap nettedInitialStock,
        Int2DoubleOpenHashMap remainingLpOutputByGlobal,
        Int2IntOpenHashMap remainingProducersByGlobal,
        Map<Integer, List<ConcreteBatchSlice>> slicesByAction
    ) {
        int m = sccActions.length;
        IntOpenHashSet sccProducedRes = new IntOpenHashSet(m * 2);
        IntOpenHashSet sccConsumedRes = new IntOpenHashSet(m * 2);

        // Decrement remainingProducersByGlobal & remainingLpOutputByGlobal for all actions in this SCC.
        Int2LongOpenHashMap sccAssignedExternalDemand = new Int2LongOpenHashMap();
        Int2ObjectOpenHashMap<IntArrayList> internalProducersByGlobal = new Int2ObjectOpenHashMap<>();
        Int2DoubleOpenHashMap sccLpOutByGlobal = new Int2DoubleOpenHashMap();

        for (int i = 0; i < m; i++) {
            int aid = sccActions[i];
            ConeAction a = cone.actions().get(aid);
            double f = sol.actionFlows().getOrDefault(aid, 0.0);
            for (ConeOutputSlot out : a.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                int gOut = cone.globalResIds()[out.localResourceId()];
                sccProducedRes.add(gOut);
                internalProducersByGlobal.computeIfAbsent(gOut, k -> new IntArrayList(2)).add(i);
                remainingProducersByGlobal.addTo(gOut, -1);
                sccLpOutByGlobal.addTo(gOut, f * out.amount() * out.chance());
            }
            List<SlotRouteSpec> routes = slotRoutesByAction.get(aid);
            if (routes != null) {
                for (SlotRouteSpec sr : routes) {
                    if (!sr.stockOnly) {
                        for (int gCand : sr.candidateFlowWeights.keySet()) {
                            sccConsumedRes.add(gCand);
                        }
                    }
                }
            }
        }

        // Determine external demand assigned to this SCC and which internal resources have sufficient
        // external supply (earlier SCC producer, baseSource, or stock >= single-batch consumption) to start the cycle.
        IntOpenHashSet sccInternalRes = new IntOpenHashSet(m * 2);
        Int2LongOpenHashMap minEntrySeedByGlobal = new Int2LongOpenHashMap();
        Int2LongOpenHashMap maxExternalSupplyByGlobal = new Int2LongOpenHashMap();
        var prodIt = sccProducedRes.iterator();
        while (prodIt.hasNext()) {
            int gRes = prodIt.nextInt();
            if (sccConsumedRes.contains(gRes)) {
                sccInternalRes.add(gRes);
            }
            double sccLpOut = sccLpOutByGlobal.getOrDefault(gRes, 0.0);
            double remLpOut = Math.max(1e-9, remainingLpOutputByGlobal.get(gRes));
            remainingLpOutputByGlobal.put(gRes, Math.max(0.0, remLpOut - sccLpOut));

            long remNeed = residualDemand.getOrDefault(gRes, 0L);
            if (remNeed <= 0L) {
                continue;
            }
            int remOutsideProds = remainingProducersByGlobal.getOrDefault(gRes, 0);
            if (remOutsideProds <= 0) {
                sccAssignedExternalDemand.put(gRes, remNeed);
            } else {
                // If an earlier SCC also produces gRes (e.g. bootstrap producer for a self-amplifying gem),
                // leave at least the minimal single-batch working seed for the earlier SCC to supply!
                long minSeed = minPerBatchConsumeInScc(sccActions, slotRoutesByAction, gRes);
                long targetForScc = remNeed;
                if (sccConsumedRes.contains(gRes) && minSeed > 0L) {
                    long alreadySeeded = plannedPool.getOrDefault(gRes, 0L) + nettedInitialStock.getOrDefault(gRes, 0L);
                    long neededSeed = Math.max(0L, minSeed - alreadySeeded);
                    targetForScc = Math.max(0L, remNeed - neededSeed);
                } else {
                    double share = Math.min(1.0, Math.max(0.0, sccLpOut / remLpOut));
                    targetForScc = Math.min(remNeed, (long) Math.ceil(remNeed * share - 1e-9));
                }
                if (targetForScc > 0L) {
                    sccAssignedExternalDemand.put(gRes, targetForScc);
                }
            }
        }

        // Cap entry seeds strictly by real external supply: a non-baseSource resource with no earlier producer
        // whose stock is strictly less than a single batch's consumption (e.g. stock=1, minSeed=3) MUST NOT
        // be promised as a full-batch cycle starter or deducted beyond its real supply!
        var intIt = sccInternalRes.iterator();
        while (intIt.hasNext()) {
            int gRes = intIt.nextInt();
            boolean hasEarlierProducer = false;
            IntOpenHashSet prodSccs = producerSccsByGlobal.get(gRes);
            if (prodSccs != null) {
                var pit = prodSccs.iterator();
                while (pit.hasNext()) {
                    if (pit.nextInt() < sccIdx) {
                        hasEarlierProducer = true;
                        break;
                    }
                }
            }
            long maxExtSupply;
            if (hasEarlierProducer || world.resourceStatus(gRes).baseSource()) {
                maxExtSupply = Long.MAX_VALUE;
            } else {
                maxExtSupply = safeAdd(
                    safeAdd(plannedPool.getOrDefault(gRes, 0L), plannedInitialStock.getOrDefault(gRes, 0L)),
                    nettedInitialStock.getOrDefault(gRes, 0L)
                );
            }
            maxExternalSupplyByGlobal.put(gRes, maxExtSupply);
            long minSeed = minPerBatchConsumeInScc(sccActions, slotRoutesByAction, gRes);
            if (minSeed > 0L && maxExtSupply >= minSeed) {
                minEntrySeedByGlobal.put(gRes, minSeed);
            }
        }

        // Precompute primary chosen input candidate per slot for deterministic intra-SCC demand accounting.
        long[] sccBatches = new long[m];
        // Fixed-point integer batch iteration inside the SCC until all external & back-edge demands converge!
        for (int iter = 0; iter < maxSccFixedPointIterations; iter++) {
            boolean changed = false;

            Int2LongOpenHashMap producedInScc = new Int2LongOpenHashMap();
            Int2LongOpenHashMap consumedInScc = new Int2LongOpenHashMap();
            for (int i = 0; i < m; i++) {
                long b = sccBatches[i];
                if (b <= 0L) {
                    continue;
                }
                ConeAction a = cone.actions().get(sccActions[i]);
                for (ConeOutputSlot out : a.outputs()) {
                    if (!out.carrierReturnByproduct()) {
                        int gOut = cone.globalResIds()[out.localResourceId()];
                        producedInScc.addTo(gOut, effectiveBatchOutput(b, out.amount(), out.chance()));
                    }
                }
                List<SlotRouteSpec> routes = slotRoutesByAction.get(sccActions[i]);
                if (routes != null) {
                    List<ConcreteBatchSlice> tmpSlices = buildConcreteSlices(b, routes, plannedInitialStock);
                    for (ConcreteBatchSlice sl : tmpSlices) {
                        for (int si = 0; si < routes.size(); si++) {
                            if (!routes.get(si).stockOnly) {
                                consumedInScc.addTo(sl.chosenGlobalBySlot[si], safeMul(sl.batches, routes.get(si).amountPerBatch));
                            }
                        }
                    }
                }
            }

            var pIt = sccProducedRes.iterator();
            while (pIt.hasNext()) {
                int gRes = pIt.nextInt();
                long extNeed = sccAssignedExternalDemand.getOrDefault(gRes, 0L);
                long intCons = consumedInScc.getOrDefault(gRes, 0L);
                long intProd = producedInScc.getOrDefault(gRes, 0L);
                // Working seed from outside the SCC covers up to entrySeed units of internal consumption
                // (only for non-target internal circulation; external target demand is already accounted for).
                long externalSeedAllowance = 0L;
                if (extNeed == 0L && intCons > 0L) {
                    externalSeedAllowance = minEntrySeedByGlobal.getOrDefault(gRes, 0L);
                }
                long deficit = (extNeed + intCons) - (intProd + externalSeedAllowance);
                if (deficit <= 0L) {
                    continue;
                }

                // Distribute deficit across internal SCC producers of gRes (using net yield per batch for self-loops!).
                IntArrayList producers = internalProducersByGlobal.get(gRes);
                if (producers == null || producers.isEmpty()) {
                    continue;
                }
                // Pick producer with positive net yield on gRes (or highest LP flow).
                int chosenLocalIdx = -1;
                long chosenNetYield = 0L;
                double bestLpFlow = -1.0;
                for (int k = 0; k < producers.size(); k++) {
                    int pi = producers.getInt(k);
                    int aid = sccActions[pi];
                    ConeAction a = cone.actions().get(aid);
                    long grossOut = grossPerBatchOutput(a, cone, gRes);
                    long selfIn = perBatchPrimaryConsume(slotRoutesByAction.getOrDefault(aid, List.of()), gRes);
                    long netYield = grossOut - selfIn;
                    double f = sol.actionFlows().getOrDefault(aid, 0.0);
                    if (netYield > 0L && (chosenLocalIdx < 0 || f > bestLpFlow)) {
                        chosenLocalIdx = pi;
                        chosenNetYield = netYield;
                        bestLpFlow = f;
                    }
                }
                if (chosenLocalIdx < 0) {
                    // Fallback: action produces gRes without self-loop reduction (or gross > 0).
                    for (int k = 0; k < producers.size(); k++) {
                        int pi = producers.getInt(k);
                        int aid = sccActions[pi];
                        long grossOut = grossPerBatchOutput(cone.actions().get(aid), cone, gRes);
                        double f = sol.actionFlows().getOrDefault(aid, 0.0);
                        if (grossOut > 0L && (chosenLocalIdx < 0 || f > bestLpFlow)) {
                            chosenLocalIdx = pi;
                            chosenNetYield = grossOut;
                            bestLpFlow = f;
                        }
                    }
                }
                if (chosenLocalIdx >= 0 && chosenNetYield > 0L) {
                    long extraBatches = ceilDiv(deficit, chosenNetYield);
                    if (extraBatches > 0L) {
                        sccBatches[chosenLocalIdx] = safeAdd(sccBatches[chosenLocalIdx], extraBatches);
                        changed = true;
                    }
                } else if (!producers.isEmpty()) {
                    // Handle probabilistic outputs whose single-batch floor is 0 (e.g. chance < 1.0f).
                    int bestPi = producers.getInt(0);
                    double bestRate = 0.0;
                    for (int k = 0; k < producers.size(); k++) {
                        int pi = producers.getInt(k);
                        ConeAction a = cone.actions().get(sccActions[pi]);
                        for (ConeOutputSlot out : a.outputs()) {
                            if (!out.carrierReturnByproduct() && cone.globalResIds()[out.localResourceId()] == gRes) {
                                double rate = (double) out.amount() * (double) out.chance();
                                if (rate > bestRate) {
                                    bestRate = rate;
                                    bestPi = pi;
                                }
                            }
                        }
                    }
                    if (bestRate > 1e-9) {
                        long extraBatches = Math.max(1L, (long) Math.ceil((double) deficit / bestRate - 1e-9));
                        sccBatches[bestPi] = safeAdd(sccBatches[bestPi], extraBatches);
                        changed = true;
                    }
                }
            }

            if (!changed) {
                break;
            }
        }

        // Materialize concrete slices for every active action in the SCC and compute final SCC net balance.
        Int2LongOpenHashMap finalProduced = new Int2LongOpenHashMap();
        Int2LongOpenHashMap finalConsumed = new Int2LongOpenHashMap();
        boolean anyActive = false;

        for (int i = 0; i < m; i++) {
            long b = sccBatches[i];
            if (b <= 0L) {
                continue;
            }
            anyActive = true;
            int aid = sccActions[i];
            ConeAction a = cone.actions().get(aid);
            List<SlotRouteSpec> routes = slotRoutesByAction.getOrDefault(aid, List.of());
            List<ConcreteBatchSlice> slices = buildConcreteSlices(b, routes, plannedInitialStock);
            slicesByAction.put(aid, slices);

            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    finalProduced.addTo(gOut, effectiveBatchOutput(b, out.amount(), out.chance()));
                }
            }
            for (ConcreteBatchSlice sl : slices) {
                for (int si = 0; si < routes.size(); si++) {
                    SlotRouteSpec sr = routes.get(si);
                    int chosenGlobal = sl.chosenGlobalBySlot[si];
                    long amt = safeMul(sl.batches, sr.amountPerBatch);
                    if (sr.stockOnly) {
                        long avail = plannedInitialStock.getOrDefault(chosenGlobal, 0L);
                        plannedInitialStock.put(chosenGlobal, Math.max(0L, avail - amt));
                    } else {
                        finalConsumed.addTo(chosenGlobal, amt);
                    }
                }
            }
        }

        if (!anyActive) {
            return;
        }

        // Credit net SCC production against residualDemand.
        var outIt = finalProduced.int2LongEntrySet().fastIterator();
        while (outIt.hasNext()) {
            var e = outIt.next();
            int gRes = e.getIntKey();
            long netOut = e.getLongValue() - finalConsumed.getOrDefault(gRes, 0L);
            if (netOut > 0L) {
                long curNeed = residualDemand.getOrDefault(gRes, 0L);
                if (curNeed > 0L) {
                    residualDemand.put(gRes, curNeed - Math.min(curNeed, netOut));
                }
            }
        }

        // Propagate net external input consumption + mandatory working-capital seed demands upstream!
        var consIt = finalConsumed.int2LongEntrySet().fastIterator();
        while (consIt.hasNext()) {
            var e = consIt.next();
            int gRes = e.getIntKey();
            long consumed = e.getLongValue();
            long produced = finalProduced.getOrDefault(gRes, 0L);
            long netDeficit = Math.max(0L, consumed - produced);
            if (netDeficit > 0L) {
                addDemandWithOpportunisticNetting(
                    gRes,
                    netDeficit,
                    residualDemand,
                    plannedPool,
                    plannedInitialStock,
                    nettedInitialStock
                );
            }
        }

        // Guarantee at least one active action in the SCC is causally fireable from planned external entries
        // (respecting exact maxExternalSupply so sub-batch stock never blocks picking a valid starter!).
        boolean anyActionFireable = false;
        for (int i = 0; i < m; i++) {
            if (sccBatches[i] <= 0L) {
                continue;
            }
            List<SlotRouteSpec> routes = slotRoutesByAction.getOrDefault(sccActions[i], List.of());
            Int2LongOpenHashMap intNeeds = internalPerBatchConsume(routes, sccInternalRes);
            if (intNeeds.isEmpty()) {
                anyActionFireable = true;
                break;
            }
            boolean fireable = true;
            var needIt = intNeeds.int2LongEntrySet().fastIterator();
            while (needIt.hasNext()) {
                var e = needIt.next();
                int g = e.getIntKey();
                long avail = safeAdd(
                    safeAdd(residualDemand.getOrDefault(g, 0L), nettedInitialStock.getOrDefault(g, 0L)),
                    plannedPool.getOrDefault(g, 0L)
                );
                if (avail < e.getLongValue()) {
                    fireable = false;
                    break;
                }
            }
            if (fireable) {
                anyActionFireable = true;
                break;
            }
        }

        if (!anyActionFireable) {
            int bestStarterIdx = -1;
            double bestStarterCost = Double.POSITIVE_INFINITY;
            Int2LongOpenHashMap bestStarterNeeds = null;
            for (int i = 0; i < m; i++) {
                if (sccBatches[i] <= 0L) {
                    continue;
                }
                List<SlotRouteSpec> routes = slotRoutesByAction.getOrDefault(sccActions[i], List.of());
                Int2LongOpenHashMap intNeeds = internalPerBatchConsume(routes, sccInternalRes);
                if (intNeeds.isEmpty()) {
                    continue;
                }
                boolean affordable = true;
                double cost = 0.0;
                var needIt = intNeeds.int2LongEntrySet().fastIterator();
                while (needIt.hasNext()) {
                    var e = needIt.next();
                    int g = e.getIntKey();
                    if (maxExternalSupplyByGlobal.getOrDefault(g, 0L) < e.getLongValue()) {
                        affordable = false;
                        break;
                    }
                    double uc = world.resourceStatus(g).estimatedUnitCost();
                    cost += (Double.isFinite(uc) ? uc : 1_000.0) * e.getLongValue();
                }
                if (affordable && (bestStarterIdx < 0 || cost < bestStarterCost)) {
                    bestStarterIdx = i;
                    bestStarterCost = cost;
                    bestStarterNeeds = intNeeds;
                }
            }
            if (bestStarterIdx >= 0 && bestStarterNeeds != null) {
                // Compute kickoff batch multiplier if 1 batch of starter produces fewer units than the
                // downstream SCC action requires (e.g. starter produces 1 X while consumer needs 3 X).
                long kickoffMult = 1L;
                ConeAction starterAction = cone.actions().get(sccActions[bestStarterIdx]);
                for (ConeOutputSlot out : starterAction.outputs()) {
                    if (out.carrierReturnByproduct()) {
                        continue;
                    }
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    if (!sccInternalRes.contains(gOut)) {
                        continue;
                    }
                    long prodPerBatch = effectiveBatchOutput(1L, out.amount(), out.chance());
                    long minDownstreamNeed = minPerBatchConsumeInScc(sccActions, slotRoutesByAction, gOut);
                    long existingOut = safeAdd(
                        safeAdd(plannedPool.getOrDefault(gOut, 0L), plannedInitialStock.getOrDefault(gOut, 0L)),
                        nettedInitialStock.getOrDefault(gOut, 0L)
                    );
                    if (prodPerBatch > 0L && minDownstreamNeed > existingOut) {
                        long neededFromStarter = minDownstreamNeed - existingOut;
                        kickoffMult = Math.max(kickoffMult, ceilDiv(neededFromStarter, prodPerBatch));
                    }
                }
                var needIt = bestStarterNeeds.int2LongEntrySet().fastIterator();
                while (needIt.hasNext()) {
                    var e = needIt.next();
                    int g = e.getIntKey();
                    long desired = safeMul(kickoffMult, e.getLongValue());
                    long cap = maxExternalSupplyByGlobal.getOrDefault(g, 0L);
                    desired = Math.min(desired, cap);
                    long already = safeAdd(
                        safeAdd(residualDemand.getOrDefault(g, 0L), nettedInitialStock.getOrDefault(g, 0L)),
                        plannedPool.getOrDefault(g, 0L)
                    );
                    long shortfall = Math.max(0L, desired - already);
                    if (shortfall > 0L) {
                        addDemandWithOpportunisticNetting(
                            g,
                            shortfall,
                            residualDemand,
                            plannedPool,
                            plannedInitialStock,
                            nettedInitialStock
                        );
                    }
                }
            }
        }
    }

    private static void emitCyclicSccCausally(
        SchedulerState state,
        ActiveCone cone,
        int[] sccActions,
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction,
        Map<Integer, List<ConcreteBatchSlice>> slicesByAction,
        ExecutionPhase phase
    ) {
        // Collect internal-SCC resources (both produced and consumed within this SCC).
        IntOpenHashSet producedInScc = new IntOpenHashSet(sccActions.length * 2);
        IntOpenHashSet consumedInScc = new IntOpenHashSet(sccActions.length * 2);
        List<MutableSliceState> work = new ArrayList<>();

        for (int aid : sccActions) {
            List<ConcreteBatchSlice> slices = slicesByAction.get(aid);
            if (slices == null || slices.isEmpty()) {
                continue;
            }
            ConeAction a = cone.actions().get(aid);
            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    producedInScc.add(cone.globalResIds()[out.localResourceId()]);
                }
            }
            List<SlotRouteSpec> routes = slotRoutesByAction.getOrDefault(aid, List.of());
            for (ConcreteBatchSlice sl : slices) {
                work.add(new MutableSliceState(aid, a, routes, sl, sl.batches));
                for (int si = 0; si < routes.size(); si++) {
                    if (!routes.get(si).stockOnly) {
                        consumedInScc.add(sl.chosenGlobalBySlot[si]);
                    }
                }
            }
        }
        if (work.isEmpty()) {
            return;
        }

        IntOpenHashSet internalRes = new IntOpenHashSet();
        var it = producedInScc.iterator();
        while (it.hasNext()) {
            int g = it.nextInt();
            if (consumedInScc.contains(g)) {
                internalRes.add(g);
            }
        }

        work.sort(Comparator.comparing(ws -> ws.action.recipeKey()));
        int emittedSteps = 0;

        while (true) {
            boolean anyRemaining = false;
            boolean anyLargeRemaining = false;
            for (MutableSliceState ws : work) {
                if (ws.remainingBatches > 0L) {
                    anyRemaining = true;
                    if (ws.remainingBatches >= 2L) {
                        anyLargeRemaining = true;
                    }
                }
            }
            if (!anyRemaining) {
                break;
            }

            // First try collapsing steady-state / amplifying cyclic repetitions into a single inductively
            // verifiable SteadyCycleLoopStep (O(1) steps instead of O(batches), zero 2048 unroll limit!).
            if (anyLargeRemaining && tryEmitSteadyCycleLoop(state, cone, work, internalRes, phase)) {
                continue;
            }

            MutableSliceState bestReady = null;
            long bestChunk = 0L;

            for (MutableSliceState ws : work) {
                if (ws.remainingBatches <= 0L) {
                    continue;
                }
                long maxByInternal = maxExecutableBatchesFromLivePool(state, ws, internalRes);
                if (maxByInternal > 0L) {
                    long chunk = Math.min(ws.remainingBatches, maxByInternal);
                    if (bestReady == null || chunk > bestChunk) {
                        bestReady = ws;
                        bestChunk = chunk;
                    }
                }
            }

            if (bestReady == null) {
                // Pull minimal working seed from available stock or legal baseSource for an internal resource
                // that unblocks at least one remaining slice in this SCC!
                boolean unblocked = pullWorkingSeedForScc(state, work, internalRes, phase);
                if (!unblocked) {
                    MutableSliceState stuck = work.stream().filter(w -> w.remainingBatches > 0L).findFirst().orElse(work.get(0));
                    int stuckRes = stuck.slice.chosenGlobalBySlot.length > 0 ? stuck.slice.chosenGlobalBySlot[0] : 0;
                    throw new SchedulingInfeasibleException(
                        stuckRes,
                        state.world.graph().resourceOf(stuckRes),
                        stuck.remainingBatches,
                        phase,
                        "Cyclic SCC deadlock during causal execution for recipe " + stuck.action.recipeKey()
                    );
                }
                continue;
            }

            emittedSteps++;
            if (emittedSteps > maxCyclicUnrollSteps) {
                int res = bestReady.slice.chosenGlobalBySlot.length > 0 ? bestReady.slice.chosenGlobalBySlot[0] : 0;
                throw new SchedulingInfeasibleException(
                    res,
                    state.world.graph().resourceOf(res),
                    bestReady.remainingBatches,
                    phase,
                    "Cyclic SCC unrolling exceeded safety limit (" + maxCyclicUnrollSteps + ") for " + bestReady.action.recipeKey()
                );
            }

            emitConcreteSlice(state, cone, bestReady.action, bestReady.routes, bestReady.slice, bestChunk, phase);
            bestReady.remainingBatches -= bestChunk;
        }
    }

    private record TemplateActionFire(MutableSliceState sliceState, long batches) {}

    /**
     * Detects a causally executable closed iteration over remaining SCC slices whose internal-resource
     * net delta is {@code >= 0} on every internal resource, and collapses {@code K >= 2} identical
     * iterations into ONE {@link SteadyCycleLoopStep}.
     */
    private static boolean tryEmitSteadyCycleLoop(
        SchedulerState state,
        ActiveCone cone,
        List<MutableSliceState> work,
        IntOpenHashSet internalRes,
        ExecutionPhase phase
    ) {
        if (internalRes.isEmpty()) {
            return false;
        }
        // Only collapse deterministic (chance == 1.0f), non-stock-overlay craft slices.
        for (MutableSliceState ws : work) {
            if (ws.remainingBatches <= 0L) {
                continue;
            }
            if (ws.action.stockOnlyOverlay()) {
                return false;
            }
            for (SlotRouteSpec sr : ws.routes) {
                if (sr.stockOnly) {
                    return false;
                }
            }
            for (ConeOutputSlot out : ws.action.outputs()) {
                if (Float.compare(out.chance(), 1.0f) != 0) {
                    return false;
                }
            }
        }

        // Ensure at least one slice is currently causally ready (pulling working seed if needed).
        boolean anyReady = false;
        for (MutableSliceState ws : work) {
            if (ws.remainingBatches > 0L && maxExecutableBatchesFromLivePool(state, ws, internalRes) > 0L) {
                anyReady = true;
                break;
            }
        }
        if (!anyReady) {
            if (!pullWorkingSeedForScc(state, work, internalRes, phase)) {
                return false;
            }
        }

        // Snapshot current internal livePool and simulate a minimal closed causal iteration.
        Int2LongOpenHashMap startInternal = new Int2LongOpenHashMap(internalRes.size() * 2);
        Int2LongOpenHashMap simInternal = new Int2LongOpenHashMap(internalRes.size() * 2);
        var intIt = internalRes.iterator();
        while (intIt.hasNext()) {
            int g = intIt.nextInt();
            long amt = state.livePool.getOrDefault(g, 0L);
            startInternal.put(g, amt);
            simInternal.put(g, amt);
        }

        // Compute minimal firing sequence where every fired slice uses batches proportional to remaining work
        // until every internal resource returns to >= startInternal.
        int maxSubSteps = Math.max(8, work.size() * 8);
        List<TemplateActionFire> firedSeq = new ArrayList<>(work.size() * 2);
        Map<MutableSliceState, Long> usedInIter = new LinkedHashMap<>(work.size() * 2);
        boolean closed = false;

        for (int sub = 0; sub < maxSubSteps; sub++) {
            MutableSliceState picked = null;
            long pickedBatches = 0L;
            for (MutableSliceState ws : work) {
                long remForIter = ws.remainingBatches - usedInIter.getOrDefault(ws, 0L);
                if (remForIter <= 0L) {
                    continue;
                }
                long maxReady = maxExecutableBatchesFromPool(simInternal, ws, internalRes, remForIter);
                if (maxReady <= 0L) {
                    continue;
                }
                // Prefer firing slices not yet fired in this iteration (and among those, minimal 1 batch to
                // keep the iteration template primitive; if an internal resource is currently in deficit vs
                // startInternal, fire enough batches to cover that deficit when possible).
                boolean notYetFired = !usedInIter.containsKey(ws);
                long stepBatches = 1L;
                if (!firedSeq.isEmpty()) {
                    // Check if firing this slice restores a deficit internal resource back to startInternal.
                    long restoreNeed = computeRestoreBatchesForDeficit(ws, cone, internalRes, startInternal, simInternal);
                    if (restoreNeed > 0L) {
                        stepBatches = Math.min(maxReady, restoreNeed);
                    }
                }
                if (picked == null || (notYetFired && usedInIter.containsKey(picked))) {
                    picked = ws;
                    pickedBatches = stepBatches;
                    if (notYetFired) {
                        break;
                    }
                }
            }
            if (picked == null || pickedBatches <= 0L) {
                return false;
            }

            // Advance simInternal for picked * pickedBatches.
            for (int si = 0; si < picked.routes.size(); si++) {
                int g = picked.slice.chosenGlobalBySlot[si];
                if (internalRes.contains(g)) {
                    long c = safeMul(pickedBatches, picked.routes.get(si).amountPerBatch);
                    simInternal.put(g, simInternal.getOrDefault(g, 0L) - c);
                }
            }
            for (ConeOutputSlot out : picked.action.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    if (internalRes.contains(gOut)) {
                        simInternal.addTo(gOut, safeMul(pickedBatches, out.amount()));
                    }
                }
            }
            firedSeq.add(new TemplateActionFire(picked, pickedBatches));
            usedInIter.merge(picked, pickedBatches, Long::sum);

            // Check if all internal resources have returned to >= startInternal!
            boolean allRestored = true;
            var checkIt = startInternal.int2LongEntrySet().fastIterator();
            while (checkIt.hasNext()) {
                var e = checkIt.next();
                if (simInternal.getOrDefault(e.getIntKey(), 0L) < e.getLongValue()) {
                    allRestored = false;
                    break;
                }
            }
            if (allRestored) {
                closed = true;
                break;
            }
        }

        if (!closed || firedSeq.isEmpty()) {
            return false;
        }

        // Compute maximum full iterations K >= 2 supported by remainingBatches across all template slices.
        long maxIters = Long.MAX_VALUE;
        for (Map.Entry<MutableSliceState, Long> e : usedInIter.entrySet()) {
            long iters = e.getKey().remainingBatches / e.getValue();
            if (iters < maxIters) {
                maxIters = iters;
            }
        }
        if (maxIters < 2L) {
            return false;
        }

        // Compute exact working seed amounts (peak internal borrowing), external inputs, and net outputs per iteration.
        PurifiedRecipeGraph graph = state.world.graph();
        Int2LongOpenHashMap runningInternal = new Int2LongOpenHashMap(internalRes.size() * 2);
        Int2LongOpenHashMap minRunningInternal = new Int2LongOpenHashMap(internalRes.size() * 2);
        Int2LongOpenHashMap iterConsumedAll = new Int2LongOpenHashMap();
        Int2LongOpenHashMap iterProducedAll = new Int2LongOpenHashMap();
        Int2LongOpenHashMap iterCarriersAll = new Int2LongOpenHashMap();
        List<CraftBatchStep> templateSteps = new ArrayList<>(firedSeq.size());

        for (int idx = 0; idx < firedSeq.size(); idx++) {
            TemplateActionFire fire = firedSeq.get(idx);
            MutableSliceState ws = fire.sliceState;
            long b = fire.batches;

            Map<ComponentStackKey, Long> stepConsumed = new LinkedHashMap<>();
            List<SlotBindingSpec> slotBindings = new ArrayList<>(ws.routes.size());
            for (int si = 0; si < ws.routes.size(); si++) {
                SlotRouteSpec sr = ws.routes.get(si);
                int g = ws.slice.chosenGlobalBySlot[si];
                long amt = safeMul(b, sr.amountPerBatch);
                iterConsumedAll.addTo(g, amt);
                if (internalRes.contains(g)) {
                    long cur = runningInternal.getOrDefault(g, 0L) - amt;
                    runningInternal.put(g, cur);
                    if (cur < minRunningInternal.getOrDefault(g, 0L)) {
                        minRunningInternal.put(g, cur);
                    }
                }
                ComponentStackKey chosenKey = graph.resourceOf(g);
                stepConsumed.merge(chosenKey, amt, Long::sum);
                List<ComponentStackKey> candKeys = new ArrayList<>(sr.globalCandidates.length);
                for (int gCand : sr.globalCandidates) {
                    candKeys.add(graph.resourceOf(gCand));
                }
                slotBindings.add(new SlotBindingSpec(sr.slotIndex, chosenKey, sr.amountPerBatch, candKeys));
            }

            Map<ComponentStackKey, Long> stepProduced = new LinkedHashMap<>();
            Map<ComponentStackKey, Long> stepCarriers = new LinkedHashMap<>();
            for (ConeOutputSlot out : ws.action.outputs()) {
                int gOut = cone.globalResIds()[out.localResourceId()];
                long amt = safeMul(b, out.amount());
                if (amt <= 0L) {
                    continue;
                }
                ComponentStackKey outKey = graph.resourceOf(gOut);
                if (out.carrierReturnByproduct()) {
                    iterCarriersAll.addTo(gOut, amt);
                    stepCarriers.merge(outKey, amt, Long::sum);
                } else {
                    iterProducedAll.addTo(gOut, amt);
                    if (internalRes.contains(gOut)) {
                        runningInternal.addTo(gOut, amt);
                    }
                    stepProduced.merge(outKey, amt, Long::sum);
                }
            }

            templateSteps.add(
                new CraftBatchStep(
                    idx,
                    phase,
                    ws.action.recipeKey(),
                    ws.action.systemId(),
                    b,
                    stepConsumed,
                    stepProduced,
                    stepCarriers,
                    ws.action.requiredChannels(),
                    ws.action.durationTicks(),
                    ws.action.energyFe(),
                    slotBindings,
                    state.resolveChannelBindings(ws.action.requiredChannels())
                )
            );
        }

        Map<ComponentStackKey, Long> workingSeedAmounts = new LinkedHashMap<>();
        var minIt = minRunningInternal.int2LongEntrySet().fastIterator();
        while (minIt.hasNext()) {
            var e = minIt.next();
            long minVal = e.getLongValue();
            if (minVal < 0L) {
                int g = e.getIntKey();
                long seedNeed = -minVal;
                if (state.livePool.getOrDefault(g, 0L) < seedNeed) {
                    return false;
                }
                workingSeedAmounts.put(graph.resourceOf(g), seedNeed);
            }
        }

        Int2LongLinkedOpenHashMap extInGlobal = new Int2LongLinkedOpenHashMap();
        Int2LongLinkedOpenHashMap extOutGlobal = new Int2LongLinkedOpenHashMap();
        IntOpenHashSet allTouched = new IntOpenHashSet(iterConsumedAll.keySet());
        allTouched.addAll(iterProducedAll.keySet());
        var touchIt = allTouched.iterator();
        while (touchIt.hasNext()) {
            int g = touchIt.nextInt();
            long c = iterConsumedAll.getOrDefault(g, 0L);
            long p = iterProducedAll.getOrDefault(g, 0L);
            if (c > p) {
                extInGlobal.put(g, c - p);
            } else if (p > c) {
                extOutGlobal.put(g, p - c);
            }
        }

        // Ensure all external inputs for ALL maxIters iterations are available in livePool (preserving working seeds!).
        Map<ComponentStackKey, Long> extInPerIterMap = new LinkedHashMap<>();
        var inIt = extInGlobal.int2LongEntrySet().fastIterator();
        while (inIt.hasNext()) {
            var e = inIt.next();
            int g = e.getIntKey();
            long perIter = e.getLongValue();
            long totalNeed = safeMul(maxIters, perIter);
            long seedGuard = workingSeedAmounts.getOrDefault(graph.resourceOf(g), 0L);
            state.ensureAvailable(g, safeAdd(totalNeed, seedGuard), phase);
            extInPerIterMap.put(graph.resourceOf(g), perIter);
        }

        // Deduct total external inputs for maxIters iterations and credit net outputs + carriers.
        var deductIt = extInGlobal.int2LongEntrySet().fastIterator();
        while (deductIt.hasNext()) {
            var e = deductIt.next();
            state.consumeFromPool(e.getIntKey(), safeMul(maxIters, e.getLongValue()), phase);
        }

        Map<ComponentStackKey, Long> extOutPerIterMap = new LinkedHashMap<>();
        var outIt = extOutGlobal.int2LongEntrySet().fastIterator();
        while (outIt.hasNext()) {
            var e = outIt.next();
            int g = e.getIntKey();
            long perIter = e.getLongValue();
            state.creditPool(g, safeMul(maxIters, perIter));
            extOutPerIterMap.put(graph.resourceOf(g), perIter);
        }

        Map<ComponentStackKey, Long> carrierPerIterMap = new LinkedHashMap<>();
        var carIt = iterCarriersAll.int2LongEntrySet().fastIterator();
        while (carIt.hasNext()) {
            var e = carIt.next();
            int g = e.getIntKey();
            long perIter = e.getLongValue();
            state.creditPool(g, safeMul(maxIters, perIter));
            carrierPerIterMap.put(graph.resourceOf(g), perIter);
        }

        state.emit(
            new SteadyCycleLoopStep(
                state.nextStepIndex(),
                phase,
                maxIters,
                workingSeedAmounts,
                templateSteps,
                extInPerIterMap,
                extOutPerIterMap,
                carrierPerIterMap
            )
        );

        for (Map.Entry<MutableSliceState, Long> e : usedInIter.entrySet()) {
            e.getKey().remainingBatches -= safeMul(maxIters, e.getValue());
        }
        return true;
    }

    private static long maxExecutableBatchesFromPool(
        Int2LongOpenHashMap pool,
        MutableSliceState ws,
        IntOpenHashSet internalRes,
        long capBatches
    ) {
        Int2LongOpenHashMap internalPerBatch = new Int2LongOpenHashMap();
        for (int si = 0; si < ws.routes.size(); si++) {
            SlotRouteSpec sr = ws.routes.get(si);
            int g = ws.slice.chosenGlobalBySlot[si];
            if (!sr.stockOnly && internalRes.contains(g)) {
                internalPerBatch.addTo(g, sr.amountPerBatch);
            }
        }
        if (internalPerBatch.isEmpty()) {
            return capBatches;
        }
        long maxExec = capBatches;
        var it = internalPerBatch.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            long have = pool.getOrDefault(e.getIntKey(), 0L);
            long cap = have / e.getLongValue();
            if (cap < maxExec) {
                maxExec = cap;
            }
            if (maxExec <= 0L) {
                return 0L;
            }
        }
        return maxExec;
    }

    private static long computeRestoreBatchesForDeficit(
        MutableSliceState ws,
        ActiveCone cone,
        IntOpenHashSet internalRes,
        Int2LongOpenHashMap startInternal,
        Int2LongOpenHashMap simInternal
    ) {
        long needBatches = 0L;
        for (ConeOutputSlot out : ws.action.outputs()) {
            if (out.carrierReturnByproduct()) {
                continue;
            }
            int gOut = cone.globalResIds()[out.localResourceId()];
            if (!internalRes.contains(gOut)) {
                continue;
            }
            long deficit = startInternal.getOrDefault(gOut, 0L) - simInternal.getOrDefault(gOut, 0L);
            if (deficit > 0L && out.amount() > 0L) {
                needBatches = Math.max(needBatches, ceilDiv(deficit, out.amount()));
            }
        }
        return needBatches;
    }

    private static Int2LongOpenHashMap internalPerBatchConsume(
        List<SlotRouteSpec> routes,
        IntOpenHashSet internalRes
    ) {
        Int2LongOpenHashMap needs = new Int2LongOpenHashMap();
        for (SlotRouteSpec sr : routes) {
            if (sr.stockOnly) {
                continue;
            }
            int primary = -1;
            double bestW = -1.0;
            for (Map.Entry<Integer, Double> e : sr.candidateFlowWeights.entrySet()) {
                if (e.getValue() > bestW) {
                    bestW = e.getValue();
                    primary = e.getKey();
                }
            }
            if (primary >= 0 && internalRes.contains(primary)) {
                needs.addTo(primary, sr.amountPerBatch);
            }
        }
        return needs;
    }

    private static long maxExecutableBatchesFromLivePool(
        SchedulerState state,
        MutableSliceState ws,
        IntOpenHashSet internalRes
    ) {
        Int2LongOpenHashMap internalPerBatch = new Int2LongOpenHashMap();
        for (int si = 0; si < ws.routes.size(); si++) {
            SlotRouteSpec sr = ws.routes.get(si);
            int g = ws.slice.chosenGlobalBySlot[si];
            if (!sr.stockOnly && internalRes.contains(g)) {
                internalPerBatch.addTo(g, sr.amountPerBatch);
            }
        }
        if (internalPerBatch.isEmpty()) {
            return ws.remainingBatches;
        }
        long maxExec = ws.remainingBatches;
        var it = internalPerBatch.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            long have = state.livePool.getOrDefault(e.getIntKey(), 0L);
            long cap = have / e.getLongValue();
            if (cap < maxExec) {
                maxExec = cap;
            }
            if (maxExec <= 0L) {
                return 0L;
            }
        }
        return maxExec;
    }

    private static boolean pullWorkingSeedForScc(
        SchedulerState state,
        List<MutableSliceState> work,
        IntOpenHashSet internalRes,
        ExecutionPhase phase
    ) {
        for (MutableSliceState ws : work) {
            if (ws.remainingBatches <= 0L) {
                continue;
            }
            Int2LongOpenHashMap neededForOneBatch = new Int2LongOpenHashMap();
            for (int si = 0; si < ws.routes.size(); si++) {
                SlotRouteSpec sr = ws.routes.get(si);
                int g = ws.slice.chosenGlobalBySlot[si];
                if (!sr.stockOnly && internalRes.contains(g)) {
                    neededForOneBatch.addTo(g, sr.amountPerBatch);
                }
            }
            boolean allSeedable = !neededForOneBatch.isEmpty();
            var checkIt = neededForOneBatch.int2LongEntrySet().fastIterator();
            while (checkIt.hasNext()) {
                var e = checkIt.next();
                int g = e.getIntKey();
                long need = e.getLongValue();
                long have = state.livePool.getOrDefault(g, 0L);
                long shortfall = need - have;
                if (shortfall > 0L) {
                    long availStock = state.availableInitialStockFor(g);
                    boolean isBase = state.world.resourceStatus(g).baseSource();
                    if (availStock < shortfall && !isBase) {
                        allSeedable = false;
                        break;
                    }
                }
            }
            if (allSeedable) {
                var pullIt = neededForOneBatch.int2LongEntrySet().fastIterator();
                while (pullIt.hasNext()) {
                    var e = pullIt.next();
                    state.ensureAvailable(e.getIntKey(), e.getLongValue(), phase);
                }
                return true;
            }
        }
        return false;
    }

    private static void emitConcreteSlice(
        SchedulerState state,
        ActiveCone cone,
        ConeAction a,
        List<SlotRouteSpec> routes,
        ConcreteBatchSlice slice,
        long batches,
        ExecutionPhase phase
    ) {
        PurifiedRecipeGraph graph = state.world.graph();
        if (a.kind() == ActionKind.packingStockUnpack && !a.stockUnpackChain().isEmpty()) {
            long initialSourceAmount = a.consumedInputs().isEmpty()
                    ? a.stockUnpackChain().get(0).fromAmount()
                    : a.consumedInputs().get(0).amount();
            emitMultiHopStockUnpack(state, phase, a.stockUnpackChain(), initialSourceAmount, batches);
            return;
        }

        // Aggregate per-resource consumption for strict pool checks, while preserving exact per-slot SlotBindingSpecs!
        Int2LongLinkedOpenHashMap stockOnlyNeeds = new Int2LongLinkedOpenHashMap();
        Int2LongLinkedOpenHashMap normalNeeds = new Int2LongLinkedOpenHashMap();
        List<SlotBindingSpec> slotBindings = new ArrayList<>(routes.size());
        Map<ComponentStackKey, Long> consumedMap = new LinkedHashMap<>();

        for (int si = 0; si < routes.size(); si++) {
            SlotRouteSpec sr = routes.get(si);
            int chosenGlobal = slice.chosenGlobalBySlot[si];
            long totalIn = safeMul(batches, sr.amountPerBatch);
            if (sr.stockOnly) {
                stockOnlyNeeds.addTo(chosenGlobal, totalIn);
            } else {
                normalNeeds.addTo(chosenGlobal, totalIn);
            }
            ComponentStackKey chosenKey = graph.resourceOf(chosenGlobal);
            consumedMap.merge(chosenKey, totalIn, Long::sum);
            List<ComponentStackKey> candKeys = new ArrayList<>(sr.globalCandidates.length);
            for (int gCand : sr.globalCandidates) {
                candKeys.add(graph.resourceOf(gCand));
            }
            slotBindings.add(new SlotBindingSpec(sr.slotIndex, chosenKey, sr.amountPerBatch, candKeys));
        }

        var stIt = stockOnlyNeeds.int2LongEntrySet().fastIterator();
        while (stIt.hasNext()) {
            var e = stIt.next();
            state.pullStrictStock(e.getIntKey(), e.getLongValue(), phase);
        }
        var nmIt = normalNeeds.int2LongEntrySet().fastIterator();
        while (nmIt.hasNext()) {
            var e = nmIt.next();
            long combinedNeed = e.getLongValue() + stockOnlyNeeds.getOrDefault(e.getIntKey(), 0L);
            state.ensureAvailable(e.getIntKey(), combinedNeed, phase);
        }
        // Deduct all consumed inputs from livePool strictly.
        for (Map.Entry<ComponentStackKey, Long> ce : consumedMap.entrySet()) {
            int gId = graph.resourceIdOf(ce.getKey());
            state.consumeFromPool(gId, ce.getValue(), phase);
        }

        Map<ComponentStackKey, Long> producedMap = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> carrierMap = new LinkedHashMap<>();
        for (ConeOutputSlot out : a.outputs()) {
            int gOut = cone.globalResIds()[out.localResourceId()];
            long totalOut = effectiveBatchOutput(batches, out.amount(), out.chance());
            if (totalOut <= 0L) {
                continue;
            }
            state.creditPool(gOut, totalOut);
            ComponentStackKey outKey = graph.resourceOf(gOut);
            if (out.carrierReturnByproduct()) {
                carrierMap.merge(outKey, totalOut, Long::sum);
            } else {
                producedMap.merge(outKey, totalOut, Long::sum);
            }
        }

        if (a.stockOnlyOverlay()) {
            StockOverlayKind overlayKind = switch (a.kind()) {
                case packingStockUnpack -> StockOverlayKind.packingStockUnpack;
                case stockVariantConvert -> StockOverlayKind.stockVariantConvert;
                default -> StockOverlayKind.stockWakeup;
            };
            state.emit(
                new StockOverlayStep(
                    state.nextStepIndex(),
                    phase,
                    overlayKind,
                    a.recipeKey(),
                    a.systemId(),
                    batches,
                    consumedMap,
                    producedMap,
                    slotBindings
                )
            );
        } else {
            state.emit(
                new CraftBatchStep(
                    state.nextStepIndex(),
                    phase,
                    a.recipeKey(),
                    a.systemId(),
                    batches,
                    consumedMap,
                    producedMap,
                    carrierMap,
                    a.requiredChannels(),
                    a.durationTicks(),
                    a.energyFe(),
                    slotBindings,
                    state.resolveChannelBindings(a.requiredChannels())
                )
            );
        }
    }

    private static void emitMultiHopStockUnpack(
        SchedulerState state,
        ExecutionPhase phase,
        List<PackingEdge> chain,
        long initialSourceAmountPerBatch,
        long combinedBatches
    ) {
        PurifiedRecipeGraph graph = state.world.graph();
        long currentInUnits = safeMul(combinedBatches, initialSourceAmountPerBatch);
        for (int i = 0; i < chain.size(); i++) {
            PackingEdge edge = chain.get(i);
            long stepBatches = ceilDiv(currentInUnits, edge.fromAmount());
            long stepIn = safeMul(stepBatches, edge.fromAmount());
            long stepOut = safeMul(stepBatches, edge.toAmount());
            if (i == 0) {
                state.pullStrictStock(edge.fromResourceId(), stepIn, phase);
            } else {
                state.ensureAvailable(edge.fromResourceId(), stepIn, phase);
            }
            state.consumeFromPool(edge.fromResourceId(), stepIn, phase);
            state.creditPool(edge.toResourceId(), stepOut);
            ComponentStackKey fromKey = graph.resourceOf(edge.fromResourceId());
            ComponentStackKey toKey = graph.resourceOf(edge.toResourceId());
            List<SlotBindingSpec> bindings = List.of(
                new SlotBindingSpec(0, fromKey, edge.fromAmount(), List.of(fromKey))
            );
            state.emit(
                new StockOverlayStep(
                    state.nextStepIndex(),
                    phase,
                    StockOverlayKind.packingStockUnpack,
                    edge.recipe().key(),
                    edge.recipe().systemId(),
                    stepBatches,
                    Map.of(fromKey, stepIn),
                    Map.of(toKey, stepOut),
                    bindings
                )
            );
            currentInUnits = stepOut;
        }
    }

    public record SlotRouteSpec(
        int slotIndex,
        long amountPerBatch,
        boolean stockOnly,
        int[] globalCandidates,
        Map<Integer, Double> candidateFlowWeights
    ) {}

    public record ConcreteBatchSlice(long batches, int[] chosenGlobalBySlot) {}

    private static final class MutableSliceState {
        final int actionId;
        final ConeAction action;
        final List<SlotRouteSpec> routes;
        final ConcreteBatchSlice slice;
        long remainingBatches;

        MutableSliceState(
            int actionId,
            ConeAction action,
            List<SlotRouteSpec> routes,
            ConcreteBatchSlice slice,
            long remainingBatches
        ) {
            this.actionId = actionId;
            this.action = action;
            this.routes = routes;
            this.slice = slice;
            this.remainingBatches = remainingBatches;
        }
    }

    private static List<SlotRouteSpec> extractSlotRoutes(ActiveCone cone, FlowSolution sol, ConeAction a) {
        List<ConeInputSlot> slots = a.consumedInputs();
        List<SlotRouteSpec> out = new ArrayList<>(slots.size());
        for (int si = 0; si < slots.size(); si++) {
            ConeInputSlot slot = slots.get(si);
            int[] localCands = slot.localCandidates();
            int[] globalCands = new int[localCands.length];
            for (int ci = 0; ci < localCands.length; ci++) {
                globalCands[ci] = cone.globalResIds()[localCands[ci]];
            }
            Map<Integer, Double> weights = new LinkedHashMap<>(localCands.length * 2);
            if (slot.isSingle()) {
                weights.put(globalCands[0], 1.0);
            } else {
                int sKey = (a.actionId() << 10) | (si & 0x3FF);
                Integer poolIdx = sol.actionSlotToPoolIndex().get(sKey);
                Map<Integer, Double> routes = poolIdx != null ? sol.tagRouteFlowsByPool().get(poolIdx) : null;
                if (routes != null && !routes.isEmpty()) {
                    for (Map.Entry<Integer, Double> re : routes.entrySet()) {
                        if (re.getValue() > 1e-9) {
                            int gCand = cone.globalResIds()[re.getKey()];
                            weights.merge(gCand, re.getValue(), Double::sum);
                        }
                    }
                }
                if (weights.isEmpty()) {
                    if (slot.stockOnly()) {
                        for (int ci = 0; ci < localCands.length; ci++) {
                            long stk = cone.availableStock()[localCands[ci]];
                            if (stk >= slot.amount()) {
                                weights.put(globalCands[ci], (double) stk);
                            }
                        }
                    }
                    if (weights.isEmpty()) {
                        weights.put(globalCands[0], 1.0);
                    }
                }
            }
            out.add(new SlotRouteSpec(si, slot.amount(), slot.stockOnly(), globalCands, weights));
        }
        return out;
    }

    private static long computeMaxStockOnlyBatches(
        List<SlotRouteSpec> slotRoutes,
        Int2LongOpenHashMap plannedInitialStock
    ) {
        long cap = Long.MAX_VALUE;
        for (SlotRouteSpec sr : slotRoutes) {
            if (!sr.stockOnly) {
                continue;
            }
            long slotBatchCap = 0L;
            for (int gCand : sr.globalCandidates) {
                long avail = plannedInitialStock.getOrDefault(gCand, 0L);
                if (avail >= sr.amountPerBatch) {
                    slotBatchCap = safeAdd(slotBatchCap, avail / sr.amountPerBatch);
                }
            }
            cap = Math.min(cap, slotBatchCap);
        }
        return cap;
    }

    /**
     * Splits {@code totalBatches} across concrete per-slot candidate tuples honoring LP multi-candidate
     * route flow proportions and exact {@code stockOnly} per-candidate capacities.
     */
    private static List<ConcreteBatchSlice> buildConcreteSlices(
        long totalBatches,
        List<SlotRouteSpec> slotRoutes,
        Int2LongOpenHashMap plannedInitialStock
    ) {
        int slotCount = slotRoutes.size();
        if (slotCount == 0) {
            return List.of(new ConcreteBatchSlice(totalBatches, new int[0]));
        }

        // 1. Allocate exact integer batches per candidate for each slot independently (Hamilton largest-remainder).
        List<LinkedHashMap<Integer, Long>> allocBySlot = new ArrayList<>(slotCount);
        for (int si = 0; si < slotCount; si++) {
            SlotRouteSpec sr = slotRoutes.get(si);
            allocBySlot.add(allocateSlotBatches(sr, totalBatches, plannedInitialStock));
        }

        // 2. Greedily match per-slot candidate allocations into minimal concrete slices summing to totalBatches.
        List<ConcreteBatchSlice> slices = new ArrayList<>(2);
        long remaining = totalBatches;
        while (remaining > 0L) {
            int[] chosen = new int[slotCount];
            long sliceBatches = remaining;
            for (int si = 0; si < slotCount; si++) {
                LinkedHashMap<Integer, Long> map = allocBySlot.get(si);
                int pickedCand = -1;
                long pickedAvail = 0L;
                for (Map.Entry<Integer, Long> e : map.entrySet()) {
                    if (e.getValue() > 0L) {
                        pickedCand = e.getKey();
                        pickedAvail = e.getValue();
                        break;
                    }
                }
                if (pickedCand < 0) {
                    pickedCand = slotRoutes.get(si).globalCandidates[0];
                    pickedAvail = sliceBatches;
                }
                chosen[si] = pickedCand;
                if (pickedAvail < sliceBatches) {
                    sliceBatches = pickedAvail;
                }
            }
            slices.add(new ConcreteBatchSlice(sliceBatches, chosen));
            for (int si = 0; si < slotCount; si++) {
                LinkedHashMap<Integer, Long> map = allocBySlot.get(si);
                int c = chosen[si];
                long cur = map.getOrDefault(c, 0L);
                if (cur > 0L) {
                    map.put(c, Math.max(0L, cur - sliceBatches));
                }
            }
            remaining -= sliceBatches;
        }
        return slices;
    }

    private static LinkedHashMap<Integer, Long> allocateSlotBatches(
        SlotRouteSpec sr,
        long totalBatches,
        Int2LongOpenHashMap plannedInitialStock
    ) {
        LinkedHashMap<Integer, Long> alloc = new LinkedHashMap<>();
        if (sr.candidateFlowWeights.size() == 1 && !sr.stockOnly) {
            int sole = sr.candidateFlowWeights.keySet().iterator().next();
            alloc.put(sole, totalBatches);
            return alloc;
        }

        List<Integer> cands = new ArrayList<>(sr.candidateFlowWeights.keySet());
        if (sr.stockOnly) {
            // Ensure all stocked candidates in the slot are eligible if LP weights were sparse.
            for (int g : sr.globalCandidates) {
                if (!sr.candidateFlowWeights.containsKey(g) && plannedInitialStock.getOrDefault(g, 0L) >= sr.amountPerBatch) {
                    cands.add(g);
                }
            }
        }

        double weightSum = 0.0;
        for (int g : cands) {
            weightSum += Math.max(0.0, sr.candidateFlowWeights.getOrDefault(g, 0.0));
        }

        long[] caps = new long[cands.size()];
        long[] floors = new long[cands.size()];
        double[] remainders = new double[cands.size()];
        long assigned = 0L;

        for (int i = 0; i < cands.size(); i++) {
            int g = cands.get(i);
            long cap = sr.stockOnly
                    ? plannedInitialStock.getOrDefault(g, 0L) / sr.amountPerBatch
                    : totalBatches;
            caps[i] = Math.max(0L, cap);
            double w = Math.max(0.0, sr.candidateFlowWeights.getOrDefault(g, 0.0));
            double exact = weightSum > 1e-12 ? totalBatches * (w / weightSum) : 0.0;
            long fl = Math.min(caps[i], (long) Math.floor(exact + 1e-9));
            floors[i] = fl;
            remainders[i] = exact - fl;
            assigned += fl;
        }

        // Distribute integer remainder by largest fractional remainder (respecting stock caps).
        long leftover = totalBatches - assigned;
        while (leftover > 0L) {
            int bestIdx = -1;
            double bestRem = -1.0;
            for (int i = 0; i < cands.size(); i++) {
                if (floors[i] < caps[i]) {
                    if (bestIdx < 0 || remainders[i] > bestRem + 1e-12) {
                        bestIdx = i;
                        bestRem = remainders[i];
                    }
                }
            }
            if (bestIdx < 0) {
                // Fallback if total stock cap was exceeded: assign to first candidate so ensureAvailable/pullStrictStock reports cleanly.
                floors[0] += leftover;
                break;
            }
            long add = bestRem > 1e-12 ? 1L : Math.min(leftover, caps[bestIdx] - floors[bestIdx]);
            floors[bestIdx] += add;
            remainders[bestIdx] = 0.0;
            leftover -= add;
        }

        for (int i = 0; i < cands.size(); i++) {
            if (floors[i] > 0L) {
                alloc.put(cands.get(i), floors[i]);
            }
        }
        if (alloc.isEmpty()) {
            alloc.put(sr.globalCandidates[0], totalBatches);
        }
        return alloc;
    }

    public record SccCondensation(List<int[]> sccs, IntOpenHashSet hasSelfLoop) {}

    /**
     * Runs iterative Tarjan SCC on the active action dependency graph and topologically orders
     * the resulting condensation DAG deterministically (source SCCs first, sink SCCs last).
     */
    private static SccCondensation computeTarjanSccCondensation(
        ActiveCone cone,
        List<Integer> activeActionIds,
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction
    ) {
        int n = activeActionIds.size();
        int[] aids = new int[n];
        for (int i = 0; i < n; i++) {
            aids[i] = activeActionIds.get(i);
        }
        Arrays.sort(aids);
        Int2IntOpenHashMap aidToNode = new Int2IntOpenHashMap(n * 2);
        aidToNode.defaultReturnValue(-1);
        for (int i = 0; i < n; i++) {
            aidToNode.put(aids[i], i);
        }

        Int2ObjectOpenHashMap<IntArrayList> producersByGlobal = new Int2ObjectOpenHashMap<>();
        for (int i = 0; i < n; i++) {
            ConeAction a = cone.actions().get(aids[i]);
            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    producersByGlobal.computeIfAbsent(gOut, k -> new IntArrayList(2)).add(i);
                }
            }
        }

        @SuppressWarnings("unchecked")
        IntOpenHashSet[] adjSets = new IntOpenHashSet[n];
        for (int i = 0; i < n; i++) {
            adjSets[i] = new IntOpenHashSet(4);
        }
        IntOpenHashSet hasSelfLoop = new IntOpenHashSet();

        for (int consumerNode = 0; consumerNode < n; consumerNode++) {
            List<SlotRouteSpec> routes = slotRoutesByAction.get(aids[consumerNode]);
            if (routes == null) {
                continue;
            }
            for (SlotRouteSpec sr : routes) {
                if (sr.stockOnly) {
                    continue;
                }
                for (int gCand : sr.candidateFlowWeights.keySet()) {
                    IntArrayList prods = producersByGlobal.get(gCand);
                    if (prods == null) {
                        continue;
                    }
                    for (int k = 0; k < prods.size(); k++) {
                        int prodNode = prods.getInt(k);
                        if (prodNode == consumerNode) {
                            hasSelfLoop.add(aids[prodNode]);
                        } else {
                            adjSets[prodNode].add(consumerNode);
                        }
                    }
                }
            }
        }

        int[][] adj = new int[n][];
        for (int i = 0; i < n; i++) {
            int[] arr = adjSets[i].toIntArray();
            Arrays.sort(arr);
            adj[i] = arr;
        }

        // Iterative Tarjan SCC over 0..n-1.
        int[] index = new int[n];
        int[] lowlink = new int[n];
        Arrays.fill(index, -1);
        boolean[] onStack = new boolean[n];
        int[] tarjanStack = new int[n];
        int tarjanTop = 0;
        int nextIndex = 0;

        int[] callNode = new int[n];
        int[] callEdgeIdx = new int[n];
        int callTop = 0;

        int[] sccIdOfNode = new int[n];
        List<int[]> rawSccs = new ArrayList<>();

        for (int start = 0; start < n; start++) {
            if (index[start] >= 0) {
                continue;
            }
            index[start] = nextIndex;
            lowlink[start] = nextIndex;
            nextIndex++;
            tarjanStack[tarjanTop++] = start;
            onStack[start] = true;
            callNode[callTop] = start;
            callEdgeIdx[callTop] = 0;
            callTop++;

            while (callTop > 0) {
                int v = callNode[callTop - 1];
                int ei = callEdgeIdx[callTop - 1];
                int[] nbrs = adj[v];
                if (ei < nbrs.length) {
                    callEdgeIdx[callTop - 1] = ei + 1;
                    int w = nbrs[ei];
                    if (index[w] < 0) {
                        index[w] = nextIndex;
                        lowlink[w] = nextIndex;
                        nextIndex++;
                        tarjanStack[tarjanTop++] = w;
                        onStack[w] = true;
                        callNode[callTop] = w;
                        callEdgeIdx[callTop] = 0;
                        callTop++;
                    } else if (onStack[w] && index[w] < lowlink[v]) {
                        lowlink[v] = index[w];
                    }
                } else {
                    callTop--;
                    if (callTop > 0) {
                        int parent = callNode[callTop - 1];
                        if (lowlink[v] < lowlink[parent]) {
                            lowlink[parent] = lowlink[v];
                        }
                    }
                    if (lowlink[v] == index[v]) {
                        int sccId = rawSccs.size();
                        IntArrayList comp = new IntArrayList(4);
                        while (true) {
                            int w = tarjanStack[--tarjanTop];
                            onStack[w] = false;
                            sccIdOfNode[w] = sccId;
                            comp.add(aids[w]);
                            if (w == v) {
                                break;
                            }
                        }
                        int[] compArr = comp.toIntArray();
                        Arrays.sort(compArr);
                        rawSccs.add(compArr);
                    }
                }
            }
        }

        // Build condensation DAG and Kahn-sort deterministically (putting stock-only overlays later in forward order
        // so in reverse-topo rounding they consume capped stock FIRST before uncapped craft producers absorb the rest!).
        int sccCount = rawSccs.size();
        int[] inDeg = new int[sccCount];
        @SuppressWarnings("unchecked")
        IntOpenHashSet[] dagAdj = new IntOpenHashSet[sccCount];
        for (int c = 0; c < sccCount; c++) {
            dagAdj[c] = new IntOpenHashSet(4);
        }
        for (int u = 0; u < n; u++) {
            int cu = sccIdOfNode[u];
            for (int v : adj[u]) {
                int cv = sccIdOfNode[v];
                if (cu != cv && dagAdj[cu].add(cv)) {
                    inDeg[cv]++;
                }
            }
        }

        Comparator<Integer> sccOrder = Comparator
                .<Integer>comparingInt(c -> {
                    int[] arr = rawSccs.get(c.intValue());
                    return (arr.length == 1 && cone.actions().get(arr[0]).stockOnlyOverlay()) ? 1 : 0;
                })
                .thenComparing(c -> cone.actions().get(rawSccs.get(c.intValue())[0]).recipeKey());
        PriorityQueue<Integer> ready = new PriorityQueue<>(sccOrder);
        for (int c = 0; c < sccCount; c++) {
            if (inDeg[c] == 0) {
                ready.add(c);
            }
        }
        List<int[]> orderedSccs = new ArrayList<>(sccCount);
        while (!ready.isEmpty()) {
            int cur = ready.poll();
            orderedSccs.add(rawSccs.get(cur));
            var nit = dagAdj[cur].iterator();
            while (nit.hasNext()) {
                int nxt = nit.nextInt();
                if (--inDeg[nxt] == 0) {
                    ready.add(nxt);
                }
            }
        }
        return new SccCondensation(orderedSccs, hasSelfLoop);
    }

    private static long minPerBatchConsumeInScc(
        int[] sccActions,
        Map<Integer, List<SlotRouteSpec>> slotRoutesByAction,
        int globalResId
    ) {
        long minSeed = Long.MAX_VALUE;
        for (int aid : sccActions) {
            long perBatch = perBatchPrimaryConsume(slotRoutesByAction.getOrDefault(aid, List.of()), globalResId);
            if (perBatch > 0L && perBatch < minSeed) {
                minSeed = perBatch;
            }
        }
        return minSeed < Long.MAX_VALUE ? minSeed : 0L;
    }

    private static long perBatchPrimaryConsume(List<SlotRouteSpec> routes, int globalResId) {
        if (routes == null) {
            return 0L;
        }
        long sum = 0L;
        for (SlotRouteSpec sr : routes) {
            if (!sr.stockOnly && sr.candidateFlowWeights.containsKey(globalResId)) {
                sum = safeAdd(sum, sr.amountPerBatch);
            }
        }
        return sum;
    }

    private static long grossPerBatchOutput(ConeAction a, ActiveCone cone, int globalResId) {
        long sum = 0L;
        for (ConeOutputSlot out : a.outputs()) {
            if (!out.carrierReturnByproduct() && cone.globalResIds()[out.localResourceId()] == globalResId) {
                sum = safeAdd(sum, effectiveBatchOutput(1L, out.amount(), out.chance()));
            }
        }
        return sum;
    }

    private static void addDemandWithOpportunisticNetting(
        int globalResId,
        long amount,
        Int2LongLinkedOpenHashMap residualDemand,
        Int2LongOpenHashMap plannedPool,
        Int2LongOpenHashMap plannedInitialStock,
        Int2LongOpenHashMap nettedInitialStock
    ) {
        if (amount <= 0L) {
            return;
        }
        long rem = amount;
        long fromPool = plannedPool.getOrDefault(globalResId, 0L);
        if (fromPool > 0L) {
            long take = Math.min(fromPool, rem);
            plannedPool.put(globalResId, fromPool - take);
            rem -= take;
        }
        if (rem > 0L) {
            long fromStock = plannedInitialStock.getOrDefault(globalResId, 0L);
            if (fromStock > 0L) {
                long take = Math.min(fromStock, rem);
                plannedInitialStock.put(globalResId, fromStock - take);
                nettedInitialStock.addTo(globalResId, take);
                rem -= take;
            }
        }
        if (rem > 0L) {
            residualDemand.addTo(globalResId, rem);
        }
    }

    static long computeBatchesForOutput(long needed, long outAmount, float chance) {
        if (needed <= 0L) {
            return 0L;
        }
        if (Float.compare(chance, 1.0f) == 0) {
            return ceilDiv(needed, outAmount);
        }
        double expected = Math.max(1e-6, (double) outAmount * (double) chance);
        long batches = Math.max(1L, (long) Math.ceil((double) needed / expected - 1e-9));
        while (effectiveBatchOutput(batches, outAmount, chance) < needed) {
            batches++;
        }
        return batches;
    }

    static long effectiveBatchOutput(long batches, long outAmount, float chance) {
        if (batches <= 0L || outAmount <= 0L || chance <= 0.0f) {
            return 0L;
        }
        if (Float.compare(chance, 1.0f) == 0) {
            return safeMul(batches, outAmount);
        }
        return (long) Math.floor((double) batches * (double) outAmount * (double) chance + 1e-6);
    }

    private static long ceilDiv(long num, long den) {
        if (num <= 0L) return 0L;
        return (num + den - 1L) / den;
    }

    private static long safeMul(long a, long b) {
        if (a <= 0L || b <= 0L) return 0L;
        if (a > Long.MAX_VALUE / b) return Long.MAX_VALUE;
        return a * b;
    }

    private static long safeAdd(long a, long b) {
        if (a <= 0L) return Math.max(0L, b);
        if (b <= 0L) return a;
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }

    private static int resolveGlobalResId(PurifiedRecipeGraph graph, ComponentStackKey key) {
        int exact = graph.resourceIdOf(key);
        if (exact >= 0) {
            return exact;
        }
        return key.hasComponents() ? graph.resourceIdOf(key.withoutComponents()) : -1;
    }

    private static final class SchedulerState {
        final ResolvedWorldView world;
        final Int2LongOpenHashMap unconsumedInitialStock = new Int2LongOpenHashMap();
        final Int2LongOpenHashMap stage1ReservedStock = new Int2LongOpenHashMap();
        final Int2LongOpenHashMap livePool = new Int2LongOpenHashMap();
        final List<ScheduledStep> steps = new ArrayList<>();
        final Map<ComponentStackKey, Long> totalBaseAcquisitions = new LinkedHashMap<>();
        final Map<ComponentStackKey, Long> totalStockConsumed = new LinkedHashMap<>();
        final Map<ChannelKey, MachineEntry> activeMachineByChannel = new LinkedHashMap<>();
        final Map<ChannelKey, ComponentStackKey> activeItemByChannel = new LinkedHashMap<>();
        boolean enforceStage1Reservation;

        SchedulerState(ResolvedWorldView world, Map<Integer, Long> stage1ReservedByGlobal) {
            this.world = world;
            int resCount = world.graph().resourceCount();
            for (int g = 0; g < resCount; g++) {
                long s = world.resourceStatus(g).stockAmount();
                if (s > 0L) {
                    unconsumedInitialStock.put(g, s);
                }
            }
            for (Map.Entry<Integer, Long> e : stage1ReservedByGlobal.entrySet()) {
                if (e.getValue() > 0L) {
                    stage1ReservedStock.put(e.getKey().intValue(), e.getValue().longValue());
                }
            }
            for (ChannelKey ck : world.channels().keySet()) {
                Optional<OwnedChannelBinding> bindingOpt = world.ownedChannelBinding(ck);
                if (bindingOpt.isPresent()) {
                    OwnedChannelBinding binding = bindingOpt.get();
                    binding.matchedMachine().ifPresent(m -> activeMachineByChannel.put(ck, m));
                    binding.matchedItem().ifPresent(item -> activeItemByChannel.put(ck, item));
                }
            }
        }

        void registerProvisionedChannel(ProvisionChannelStep prov) {
            registerOneProvisionedChannel(prov.channel(), prov.itemConsumed());
            for (ReusableChannel extra : prov.additionalUnlockedChannels()) {
                registerOneProvisionedChannel(extra, prov.itemConsumed());
            }
        }

        private void registerOneProvisionedChannel(ReusableChannel ch, ComponentStackKey itemBuilt) {
            ChannelKey ck = ch.key();
            activeItemByChannel.put(ck, itemBuilt);
            if (ch instanceof MachineChannel mc) {
                activeMachineByChannel.put(ck, matchMachineEntryForItem(mc, itemBuilt));
            }
        }

        List<ResolvedChannelBinding> resolveChannelBindings(List<ReusableChannel> requiredChannels) {
            if (requiredChannels.isEmpty()) {
                return List.of();
            }
            List<ResolvedChannelBinding> bindings = new ArrayList<>(requiredChannels.size());
            for (ReusableChannel ch : requiredChannels) {
                ChannelKey ck = ch.key();
                MachineEntry boundMachine = activeMachineByChannel.get(ck);
                ComponentStackKey boundItem = activeItemByChannel.get(ck);
                if (ch instanceof MachineChannel mc) {
                    if (boundMachine == null && boundItem != null) {
                        boundMachine = matchMachineEntryForItem(mc, boundItem);
                    }
                    if (boundItem == null && boundMachine != null) {
                        boundItem = boundMachine.contentKey().orElse(null);
                    }
                    if (boundMachine == null && !mc.compatibleMachines().isEmpty()) {
                        boundMachine = mc.compatibleMachines().get(0);
                        boundItem = boundMachine.contentKey().orElse(null);
                    }
                } else if (ch instanceof CatalystChannel cc) {
                    if (boundItem == null && !cc.candidates().isEmpty()) {
                        boundItem = cc.candidates().get(0);
                    }
                } else if (ch instanceof ContainerChannel cont) {
                    if (boundItem == null) {
                        boundItem = cont.container();
                    }
                } else if (ch instanceof SeedChannel seed) {
                    if (boundItem == null) {
                        boundItem = seed.seed();
                    }
                }
                bindings.add(new ResolvedChannelBinding(ch, Optional.ofNullable(boundMachine), Optional.ofNullable(boundItem)));
            }
            return bindings;
        }

        private static MachineEntry matchMachineEntryForItem(MachineChannel mc, ComponentStackKey item) {
            for (MachineEntry m : mc.compatibleMachines()) {
                if (m.contentKey().map(item::equals).orElse(false)) {
                    return m;
                }
            }
            if (item.hasComponents()) {
                ComponentStackKey bare = item.withoutComponents();
                for (MachineEntry m : mc.compatibleMachines()) {
                    if (m.contentKey().map(bare::equals).orElse(false)) {
                        return m;
                    }
                }
            }
            return MachineEntry.fromKey(item);
        }

        long availableInitialStockFor(int globalResId) {
            long total = unconsumedInitialStock.getOrDefault(globalResId, 0L);
            if (!enforceStage1Reservation) {
                return total;
            }
            long reserved = stage1ReservedStock.getOrDefault(globalResId, 0L);
            return Math.max(0L, total - reserved);
        }

        Int2LongOpenHashMap snapshotAvailableInitialStock() {
            Int2LongOpenHashMap snap = new Int2LongOpenHashMap(unconsumedInitialStock.size() * 2);
            var it = unconsumedInitialStock.int2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                long avail = availableInitialStockFor(e.getIntKey());
                if (avail > 0L) {
                    snap.put(e.getIntKey(), avail);
                }
            }
            return snap;
        }

        int nextStepIndex() {
            return steps.size();
        }

        void emit(ScheduledStep step) {
            steps.add(step);
        }

        void creditPool(int globalResId, long amount) {
            if (amount > 0L) {
                livePool.addTo(globalResId, amount);
            }
        }

        void consumeFromPool(int globalResId, long amount, ExecutionPhase phase) {
            if (amount <= 0L) {
                return;
            }
            long cur = livePool.getOrDefault(globalResId, 0L);
            if (cur < amount) {
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                throw new SchedulingInfeasibleException(
                    globalResId,
                    key,
                    amount - cur,
                    phase,
                    "Live-pool deficit for " + key.displayId() + " (need=" + amount + ", have=" + cur + ")"
                );
            }
            livePool.put(globalResId, cur - amount);
        }

        void pullStrictStock(int globalResId, long needed, ExecutionPhase phase) {
            long inPool = livePool.getOrDefault(globalResId, 0L);
            long rem = needed - inPool;
            if (rem <= 0L) {
                return;
            }
            long avail = availableInitialStockFor(globalResId);
            if (avail < rem) {
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                throw new SchedulingInfeasibleException(
                    globalResId,
                    key,
                    rem - avail,
                    phase,
                    "Insufficient strict initial stock for " + key.displayId()
                            + " (need=" + rem + ", available=" + avail + ")"
                );
            }
            long curTotal = unconsumedInitialStock.getOrDefault(globalResId, 0L);
            unconsumedInitialStock.put(globalResId, curTotal - rem);
            livePool.addTo(globalResId, rem);
            ComponentStackKey key = world.graph().resourceOf(globalResId);
            totalStockConsumed.merge(key, rem, Long::sum);
            emit(new ConsumeStockStep(nextStepIndex(), phase, key, rem));
        }

        void ensureAvailable(int globalResId, long needed, ExecutionPhase phase) {
            long inPool = livePool.getOrDefault(globalResId, 0L);
            long rem = needed - inPool;
            if (rem <= 0L) {
                return;
            }
            long availStock = availableInitialStockFor(globalResId);
            if (availStock > 0L) {
                long take = Math.min(availStock, rem);
                long curTotal = unconsumedInitialStock.getOrDefault(globalResId, 0L);
                unconsumedInitialStock.put(globalResId, curTotal - take);
                livePool.addTo(globalResId, take);
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                totalStockConsumed.merge(key, take, Long::sum);
                emit(new ConsumeStockStep(nextStepIndex(), phase, key, take));
                rem -= take;
            }
            if (rem > 0L) {
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                if (!world.resourceStatus(globalResId).baseSource()) {
                    throw new SchedulingInfeasibleException(
                        globalResId,
                        key,
                        rem,
                        phase,
                        "Cannot emit AcquireBaseStep for non-baseSource resource " + key.displayId()
                                + " (shortfall=" + rem + ")"
                    );
                }
                livePool.addTo(globalResId, rem);
                totalBaseAcquisitions.merge(key, rem, Long::sum);
                emit(new AcquireBaseStep(nextStepIndex(), phase, key, rem));
            }
        }

        ExecutionGraph finish(List<ChannelProvisionPlan> provisionPlans) {
            Map<ComponentStackKey, Long> surplus = new LinkedHashMap<>();
            var it = livePool.int2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                if (e.getLongValue() > 0L) {
                    surplus.put(world.graph().resourceOf(e.getIntKey()), e.getLongValue());
                }
            }
            return new ExecutionGraph(
                steps,
                provisionPlans,
                totalBaseAcquisitions,
                totalStockConsumed,
                surplus
            );
        }
    }
}
