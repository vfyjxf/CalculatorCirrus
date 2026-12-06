package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ExecutionPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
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
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

/**
 * Stage 3: Pure deterministic scheduler (zero recipe substitution, zero nested sub-LP, zero
 * multi-pass rollback).
 *
 * <p>Performs:
 * <ol>
 *     <li>Deterministic Kahn topological ordering of active recipes per phase;</li>
 *     <li>Reverse-topological exact integer batch rounding with opportunistic stock and
 *         co-product/byproduct netting;</li>
 *     <li>Forward topological emission of Stage 2 facility provisioning (Tier 1 .. Tier K)
 *         strictly followed by Stage 1 primary production;</li>
 *     <li>Exact integer mass-conservation reconciliation producing {@link ExecutionGraph}.</li>
 * </ol>
 */
public final class DeterministicPlanScheduler {

    private DeterministicPlanScheduler() {}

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

        SchedulerState state = new SchedulerState(world);

        // Phase A: Stage 2 facility provisioning (strictly ordered Tier 1 .. Tier K).
        for (TierProvisionFlow tierFlow : stage2.tierFlows()) {
            if (tierFlow.flowSolution() != null) {
                scheduleFlowPhase(
                    state,
                    tierFlow.flowSolution(),
                    ExecutionPhase.facilityProvisioning,
                    tierFlow.tierDemandsByGlobalRes()
                );
            }
            for (ChannelProvisionPlan plan : tierFlow.channelsBuiltAtTier()) {
                if (!plan.worldConstructible()) {
                    int itemGlobal = resolveGlobalResId(world.graph(), plan.itemBuilt());
                    if (itemGlobal >= 0) {
                        state.ensureAvailable(itemGlobal, plan.quantityToBuild(), ExecutionPhase.facilityProvisioning);
                        state.consumeFromPool(itemGlobal, plan.quantityToBuild());
                    }
                }
                state.emit(
                    new ProvisionChannelStep(
                        state.nextStepIndex(),
                        plan.channel(),
                        plan.itemBuilt(),
                        plan.quantityToBuild(),
                        plan.bootstrapTier(),
                        plan.additionalUnlockedChannels(),
                        plan.worldConstructible()
                    )
                );
            }
        }

        // Phase B: Stage 1 primary consumable production.
        scheduleFlowPhase(state, stage1, ExecutionPhase.primaryProduction, primaryTargetDemandsByGlobalRes);

        // Finalize primary targets from live pool so leftover livePool equals exact surplus byproducts.
        for (Map.Entry<Integer, Long> targetEntry : primaryTargetDemandsByGlobalRes.entrySet()) {
            int gRes = targetEntry.getKey();
            long need = targetEntry.getValue();
            state.ensureAvailable(gRes, need, ExecutionPhase.primaryProduction);
            state.consumeFromPool(gRes, need);
        }

        return state.finish(stage2.allProvisionPlans());
    }

    private static void scheduleFlowPhase(
        SchedulerState state,
        FlowSolution sol,
        ExecutionPhase phase,
        Map<Integer, Long> phaseDemandsGlobal
    ) {
        ActiveCone cone = sol.cone();
        List<Integer> activeActionIds = new ArrayList<>(sol.actionFlows().keySet());
        if (activeActionIds.isEmpty()) {
            for (Map.Entry<Integer, Long> e : phaseDemandsGlobal.entrySet()) {
                state.ensureAvailable(e.getKey(), e.getValue(), phase);
            }
            return;
        }

        // 1. Resolve concrete input global resource IDs for every slot of every active action from LP tag routes.
        Map<Integer, List<ConcreteInput>> resolvedInputsByAction = new LinkedHashMap<>(activeActionIds.size() * 2);
        for (int aid : activeActionIds) {
            ConeAction action = cone.actions().get(aid);
            resolvedInputsByAction.put(aid, resolveConcreteInputs(cone, sol, action));
        }

        // 2. Deterministic topological sort of active actions (producer u -> consumer v).
        List<Integer> topoOrder = topologicalSortActions(cone, activeActionIds, resolvedInputsByAction);

        // 3. Reverse-topological exact integer batch rounding (opportunistically consuming livePool + stock).
        Int2LongOpenHashMap plannedPool = new Int2LongOpenHashMap(state.livePool);
        Int2LongOpenHashMap plannedInitialStock = new Int2LongOpenHashMap(state.unconsumedInitialStock);
        Int2LongLinkedOpenHashMap residualDemand = new Int2LongLinkedOpenHashMap();

        for (Map.Entry<Integer, Long> e : phaseDemandsGlobal.entrySet()) {
            addDemandWithOpportunisticNetting(e.getKey(), e.getValue(), residualDemand, plannedPool, plannedInitialStock);
        }

        // Precompute LP output totals per global resource for proportional splitting when >1 action produces the same item.
        Int2DoubleOpenHashMap lpOutputTotalsByGlobal = new Int2DoubleOpenHashMap();
        Int2IntOpenHashMap remainingProducersByGlobal = new Int2IntOpenHashMap();
        for (int aid : topoOrder) {
            ConeAction a = cone.actions().get(aid);
            double flow = sol.actionFlows().getOrDefault(aid, 0.0);
            for (ConeOutputSlot out : a.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                int gOut = cone.globalResIds()[out.localResourceId()];
                lpOutputTotalsByGlobal.addTo(gOut, flow * out.amount() * out.chance());
                remainingProducersByGlobal.addTo(gOut, 1);
            }
        }

        Int2LongOpenHashMap batchesByAction = new Int2LongOpenHashMap(topoOrder.size() * 2);
        for (int idx = topoOrder.size() - 1; idx >= 0; idx--) {
            int aid = topoOrder.get(idx);
            ConeAction a = cone.actions().get(aid);
            double flow = sol.actionFlows().getOrDefault(aid, 0.0);
            List<ConcreteInput> concreteInputs = resolvedInputsByAction.get(aid);

            long neededBatches = 0L;
            for (ConeOutputSlot out : a.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                int gOut = cone.globalResIds()[out.localResourceId()];
                int remProds = remainingProducersByGlobal.addTo(gOut, -1) - 1;
                long remNeed = residualDemand.getOrDefault(gOut, 0L);
                if (remNeed <= 0L) {
                    continue;
                }
                long assignedNeed;
                if (remProds <= 0) {
                    assignedNeed = remNeed;
                } else {
                    double myLpOut = flow * out.amount() * out.chance();
                    double totalLpOut = Math.max(1e-9, lpOutputTotalsByGlobal.get(gOut));
                    double share = Math.min(1.0, Math.max(0.0, myLpOut / totalLpOut));
                    assignedNeed = Math.min(remNeed, (long) Math.ceil(remNeed * share - 1e-9));
                }
                long batchForOut = computeBatchesForOutput(assignedNeed, out.amount(), out.chance());
                if (batchForOut > neededBatches) {
                    neededBatches = batchForOut;
                }
            }

            if (neededBatches > 0L && concreteInputs != null) {
                long cap = Long.MAX_VALUE;
                for (ConcreteInput ci : concreteInputs) {
                    if (ci.stockOnly) {
                        long availStock = plannedInitialStock.getOrDefault(ci.globalResId, 0L);
                        cap = Math.min(cap, availStock / ci.amountPerBatch);
                    }
                }
                if (cap < Long.MAX_VALUE) {
                    neededBatches = Math.min(neededBatches, Math.max(0L, cap));
                }
            }

            if (neededBatches <= 0L) {
                continue;
            }
            batchesByAction.put(aid, neededBatches);

            // Credit all outputs against residualDemand (do NOT push future outputs into plannedPool
            // during reverse-topological sweep, because earlier actions in forward order execute BEFORE
            // this action and must never borrow byproducts that have not been produced yet!).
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

            // Propagate input demands upstream (or deduct plannedInitialStock directly for stock-only slots).
            if (concreteInputs != null) {
                for (ConcreteInput ci : concreteInputs) {
                    long totalIn = safeMul(neededBatches, ci.amountPerBatch);
                    if (ci.stockOnly) {
                        long avail = plannedInitialStock.getOrDefault(ci.globalResId, 0L);
                        plannedInitialStock.put(ci.globalResId, Math.max(0L, avail - totalIn));
                    } else {
                        addDemandWithOpportunisticNetting(
                            ci.globalResId,
                            totalIn,
                            residualDemand,
                            plannedPool,
                            plannedInitialStock
                        );
                    }
                }
            }
        }

        // 4. Forward topological emission with strict livePool conservation.
        PurifiedRecipeGraph graph = state.world.graph();
        for (int aid : topoOrder) {
            long batches = batchesByAction.getOrDefault(aid, 0L);
            if (batches <= 0L) {
                continue;
            }
            ConeAction a = cone.actions().get(aid);
            List<ConcreteInput> concreteInputs = resolvedInputsByAction.get(aid);

            if (a.kind() == ActionKind.packingStockUnpack && !a.stockUnpackChain().isEmpty()) {
                long initialSourceAmount = a.consumedInputs().isEmpty()
                        ? a.stockUnpackChain().get(0).fromAmount()
                        : a.consumedInputs().get(0).amount();
                emitMultiHopStockUnpack(state, phase, a.stockUnpackChain(), initialSourceAmount, batches);
                continue;
            }

            Map<ComponentStackKey, Long> consumedMap = new LinkedHashMap<>();
            if (concreteInputs != null) {
                for (ConcreteInput ci : concreteInputs) {
                    long totalIn = safeMul(batches, ci.amountPerBatch);
                    if (ci.stockOnly) {
                        state.pullStrictStock(ci.globalResId, totalIn, phase);
                    } else {
                        state.ensureAvailable(ci.globalResId, totalIn, phase);
                    }
                    state.consumeFromPool(ci.globalResId, totalIn);
                    consumedMap.merge(graph.resourceOf(ci.globalResId), totalIn, Long::sum);
                }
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
                        producedMap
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
                        a.energyFe()
                    )
                );
            }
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
        // Compute integer step multipliers along chain from exact gcd-combined initial source amount.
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
            state.consumeFromPool(edge.fromResourceId(), stepIn);
            state.creditPool(edge.toResourceId(), stepOut);
            state.emit(
                new StockOverlayStep(
                    state.nextStepIndex(),
                    phase,
                    StockOverlayKind.packingStockUnpack,
                    edge.recipe().key(),
                    edge.recipe().systemId(),
                    stepBatches,
                    Map.of(graph.resourceOf(edge.fromResourceId()), stepIn),
                    Map.of(graph.resourceOf(edge.toResourceId()), stepOut)
                )
            );
            currentInUnits = stepOut;
        }
    }

    private record ConcreteInput(int globalResId, long amountPerBatch, boolean stockOnly) {}

    private static List<ConcreteInput> resolveConcreteInputs(ActiveCone cone, FlowSolution sol, ConeAction a) {
        List<ConeInputSlot> slots = a.consumedInputs();
        Int2LongLinkedOpenHashMap mergedStockOnly = new Int2LongLinkedOpenHashMap(slots.size() * 2);
        Int2LongLinkedOpenHashMap mergedNormal = new Int2LongLinkedOpenHashMap(slots.size() * 2);

        for (int si = 0; si < slots.size(); si++) {
            ConeInputSlot slot = slots.get(si);
            int chosenLocal;
            if (slot.isSingle()) {
                chosenLocal = slot.localCandidates()[0];
            } else if (slot.stockOnly()) {
                chosenLocal = slot.localCandidates()[0];
                long bestStock = cone.availableStock()[chosenLocal];
                for (int ci = 1; ci < slot.localCandidates().length; ci++) {
                    int c = slot.localCandidates()[ci];
                    if (cone.availableStock()[c] > bestStock) {
                        bestStock = cone.availableStock()[c];
                        chosenLocal = c;
                    }
                }
            } else {
                int sKey = (a.actionId() << 10) | (si & 0x3FF);
                Integer poolIdx = sol.actionSlotToPoolIndex().get(sKey);
                Map<Integer, Double> routes = poolIdx != null ? sol.tagRouteFlowsByPool().get(poolIdx) : null;
                chosenLocal = slot.localCandidates()[0];
                if (routes != null && !routes.isEmpty()) {
                    double bestFlow = -1.0;
                    for (Map.Entry<Integer, Double> re : routes.entrySet()) {
                        if (re.getValue() > bestFlow) {
                            bestFlow = re.getValue();
                            chosenLocal = re.getKey();
                        }
                    }
                }
            }
            int gId = cone.globalResIds()[chosenLocal];
            if (slot.stockOnly()) {
                mergedStockOnly.addTo(gId, slot.amount());
            } else {
                mergedNormal.addTo(gId, slot.amount());
            }
        }

        List<ConcreteInput> out = new ArrayList<>(mergedStockOnly.size() + mergedNormal.size());
        var itStock = mergedStockOnly.int2LongEntrySet().fastIterator();
        while (itStock.hasNext()) {
            var e = itStock.next();
            out.add(new ConcreteInput(e.getIntKey(), e.getLongValue(), true));
        }
        var itNorm = mergedNormal.int2LongEntrySet().fastIterator();
        while (itNorm.hasNext()) {
            var e = itNorm.next();
            out.add(new ConcreteInput(e.getIntKey(), e.getLongValue(), false));
        }
        return out;
    }

    private static List<Integer> topologicalSortActions(
        ActiveCone cone,
        List<Integer> activeActionIds,
        Map<Integer, List<ConcreteInput>> inputsByAction
    ) {
        Int2ObjectOpenHashMap<List<Integer>> producersByGlobal = new Int2ObjectOpenHashMap<>();
        for (int aid : activeActionIds) {
            ConeAction a = cone.actions().get(aid);
            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    int gOut = cone.globalResIds()[out.localResourceId()];
                    producersByGlobal.computeIfAbsent(gOut, k -> new ArrayList<>(2)).add(aid);
                }
            }
        }

        Int2IntOpenHashMap inDegree = new Int2IntOpenHashMap(activeActionIds.size() * 2);
        Int2ObjectOpenHashMap<IntOpenHashSet> adj = new Int2ObjectOpenHashMap<>(activeActionIds.size() * 2);
        for (int aid : activeActionIds) {
            inDegree.put(aid, 0);
            adj.put(aid, new IntOpenHashSet());
        }

        for (int consumerId : activeActionIds) {
            List<ConcreteInput> inputs = inputsByAction.get(consumerId);
            if (inputs == null) {
                continue;
            }
            for (ConcreteInput ci : inputs) {
                if (ci.stockOnly) {
                    continue;
                }
                List<Integer> prods = producersByGlobal.get(ci.globalResId);
                if (prods == null) {
                    continue;
                }
                for (int prodId : prods) {
                    if (prodId == consumerId) {
                        continue;
                    }
                    IntOpenHashSet outs = adj.get(prodId);
                    if (outs != null && outs.add(consumerId)) {
                        inDegree.addTo(consumerId, 1);
                    }
                }
            }
        }

        // Emit stock-constrained overlays as late as possible in forward order so in reverse-topo rounding
        // they consume their capped stock share FIRST before uncapped craft producers absorb the remainder.
        Comparator<Integer> deterministicOrder = Comparator
                .<Integer>comparingInt(id -> cone.actions().get(id.intValue()).stockOnlyOverlay() ? 1 : 0)
                .thenComparing(id -> cone.actions().get(id.intValue()).recipeKey());
        PriorityQueue<Integer> ready = new PriorityQueue<>(deterministicOrder);
        for (int aid : activeActionIds) {
            if (inDegree.get(aid) == 0) {
                ready.add(aid);
            }
        }

        List<Integer> sorted = new ArrayList<>(activeActionIds.size());
        IntOpenHashSet emitted = new IntOpenHashSet(activeActionIds.size() * 2);
        IntOpenHashSet fedByEmitted = new IntOpenHashSet(activeActionIds.size() * 2);

        while (sorted.size() < activeActionIds.size()) {
            while (!ready.isEmpty()) {
                int cur = ready.poll();
                if (!emitted.add(cur)) {
                    continue;
                }
                sorted.add(cur);
                IntOpenHashSet nexts = adj.get(cur);
                if (nexts != null) {
                    var it = nexts.iterator();
                    while (it.hasNext()) {
                        int nxt = it.nextInt();
                        fedByEmitted.add(nxt);
                        int deg = inDegree.addTo(nxt, -1) - 1;
                        if (deg == 0) {
                            ready.add(nxt);
                        }
                    }
                }
            }
            if (sorted.size() >= activeActionIds.size()) {
                break;
            }
            // Deterministic causal cycle-entry selection: pick the remaining node that is ALREADY fed
            // by an emitted bootstrap action (lowest remaining inDegree), then resume Kahn's propagation
            // so working-capital loops execute in exact forward causal order!
            int bestNext = -1;
            boolean bestFed = false;
            int bestDeg = Integer.MAX_VALUE;
            for (int aid : activeActionIds) {
                if (emitted.contains(aid)) {
                    continue;
                }
                boolean fed = fedByEmitted.contains(aid);
                int deg = inDegree.get(aid);
                if (bestNext < 0
                        || (fed && !bestFed)
                        || (fed == bestFed
                                && (deg < bestDeg
                                        || (deg == bestDeg && deterministicOrder.compare(aid, bestNext) < 0)))) {
                    bestNext = aid;
                    bestFed = fed;
                    bestDeg = deg;
                }
            }
            if (bestNext < 0) {
                break;
            }
            ready.add(bestNext);
        }
        return sorted;
    }

    private static void addDemandWithOpportunisticNetting(
        int globalResId,
        long amount,
        Int2LongLinkedOpenHashMap residualDemand,
        Int2LongOpenHashMap plannedPool,
        Int2LongOpenHashMap plannedInitialStock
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
                rem -= take;
            }
        }
        if (rem > 0L) {
            residualDemand.addTo(globalResId, rem);
        }
    }

    private static long computeBatchesForOutput(long needed, long outAmount, float chance) {
        if (needed <= 0L) {
            return 0L;
        }
        if (Float.compare(chance, 1.0f) == 0) {
            return ceilDiv(needed, outAmount);
        }
        double expected = Math.max(1e-6, (double) outAmount * (double) chance);
        return Math.max(1L, (long) Math.ceil((double) needed / expected - 1e-9));
    }

    private static long effectiveBatchOutput(long batches, long outAmount, float chance) {
        if (batches <= 0L) {
            return 0L;
        }
        if (Float.compare(chance, 1.0f) == 0) {
            return safeMul(batches, outAmount);
        }
        return Math.max(1L, (long) Math.floor((double) batches * (double) outAmount * (double) chance + 1e-6));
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
        final Int2LongOpenHashMap livePool = new Int2LongOpenHashMap();
        final List<ScheduledStep> steps = new ArrayList<>();
        final Map<ComponentStackKey, Long> totalBaseAcquisitions = new LinkedHashMap<>();
        final Map<ComponentStackKey, Long> totalStockConsumed = new LinkedHashMap<>();

        SchedulerState(ResolvedWorldView world) {
            this.world = world;
            int resCount = world.graph().resourceCount();
            for (int g = 0; g < resCount; g++) {
                long s = world.resourceStatus(g).stockAmount();
                if (s > 0L) {
                    unconsumedInitialStock.put(g, s);
                }
            }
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

        void consumeFromPool(int globalResId, long amount) {
            if (amount <= 0L) {
                return;
            }
            long cur = livePool.getOrDefault(globalResId, 0L);
            livePool.put(globalResId, Math.max(0L, cur - amount));
        }

        void pullStrictStock(int globalResId, long needed, ExecutionPhase phase) {
            long inPool = livePool.getOrDefault(globalResId, 0L);
            long rem = needed - inPool;
            if (rem <= 0L) {
                return;
            }
            long avail = unconsumedInitialStock.getOrDefault(globalResId, 0L);
            long take = Math.min(avail, rem);
            if (take > 0L) {
                unconsumedInitialStock.put(globalResId, avail - take);
                livePool.addTo(globalResId, take);
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                totalStockConsumed.merge(key, take, Long::sum);
                emit(new ConsumeStockStep(nextStepIndex(), phase, key, take));
            }
        }

        void ensureAvailable(int globalResId, long needed, ExecutionPhase phase) {
            long inPool = livePool.getOrDefault(globalResId, 0L);
            long rem = needed - inPool;
            if (rem <= 0L) {
                return;
            }
            long availStock = unconsumedInitialStock.getOrDefault(globalResId, 0L);
            if (availStock > 0L) {
                long take = Math.min(availStock, rem);
                unconsumedInitialStock.put(globalResId, availStock - take);
                livePool.addTo(globalResId, take);
                ComponentStackKey key = world.graph().resourceOf(globalResId);
                totalStockConsumed.merge(key, take, Long::sum);
                emit(new ConsumeStockStep(nextStepIndex(), phase, key, take));
                rem -= take;
            }
            if (rem > 0L) {
                livePool.addTo(globalResId, rem);
                ComponentStackKey key = world.graph().resourceOf(globalResId);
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
