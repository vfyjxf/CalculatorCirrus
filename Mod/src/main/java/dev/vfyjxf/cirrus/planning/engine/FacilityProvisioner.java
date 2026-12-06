package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.ChannelCycleConflict;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeAction;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConePolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Stage 2: One-shot, strictly flat, non-recursive facility and reusable-channel provisioner.
 *
 * <p>Reads exclusively from the same {@link ResolvedWorldView} snapshot as Stage 1:
 * <ol>
 *     <li>Computes exact channel deficits respecting {@link PlanningMode} ({@code SingleCraft} vs
 *         future {@code TargetThroughputRate}).</li>
 *     <li>Runs upfront Kahn topological cycle detection across deficit channels and their transitive
 *         prerequisites, rejecting mutual interlocks before running any LP.</li>
 *     <li>Forbids unstocked primary targets as inputs while solving each bootstrap tier
 *         ({@code tier = 1 .. maxTier}) in a flat forward pass using ONLY channels from strictly
 *         lower tiers ({@code < tier}) and deducting consumed stock monotonically across tiers.</li>
 * </ol>
 */
public final class FacilityProvisioner {

    private FacilityProvisioner() {}

    public record TierProvisionFlow(
        int bootstrapTier,
        @Nullable FlowSolution flowSolution,
        Map<Integer, Long> tierDemandsByGlobalRes,
        List<ChannelProvisionPlan> channelsBuiltAtTier
    ) {}

    public record ProvisioningOutcome(
        boolean success,
        List<TierProvisionFlow> tierFlows,
        List<ChannelProvisionPlan> allProvisionPlans,
        List<ChannelCycleConflict> cycleConflicts,
        int lpPivots
    ) {
        public static ProvisioningOutcome empty() {
            return new ProvisioningOutcome(true, List.of(), List.of(), List.of(), 0);
        }

        public static ProvisioningOutcome failed(List<ChannelCycleConflict> conflicts, int pivots) {
            return new ProvisioningOutcome(false, List.of(), List.of(), List.copyOf(conflicts), pivots);
        }
    }

    public static ProvisioningOutcome provision(
        ResolvedWorldView world,
        FlowSolution stage1Solution,
        Map<Integer, Long> primaryTargetDemandsByGlobalRes
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(stage1Solution, "stage1Solution");
        Objects.requireNonNull(primaryTargetDemandsByGlobalRes, "primaryTargetDemandsByGlobalRes");

        PlanningMode planningMode = world.strategy().planningMode();
        boolean isThroughputMode = planningMode instanceof PlanningMode.TargetThroughputRate;

        // 1. Collect required channel counts across all active Stage 1 actions.
        Map<ChannelKey, ReusableChannel> neededChannels = new LinkedHashMap<>();
        Map<ChannelKey, Long> requiredCounts = new LinkedHashMap<>();

        for (Integer aid : stage1Solution.actionFlows().keySet()) {
            ConeAction action = stage1Solution.cone().actions().get(aid);
            for (ReusableChannel ch : action.requiredChannels()) {
                ChannelKey ck = ch.key();
                neededChannels.putIfAbsent(ck, ch);
                long need = ch.requiredCount(planningMode);
                if (isThroughputMode) {
                    requiredCounts.merge(ck, need, Long::sum);
                } else {
                    requiredCounts.merge(ck, need, Math::max);
                }
            }
        }

        // Compute net deficits against owned channels.
        Map<ChannelKey, Long> deficits = new LinkedHashMap<>();
        List<ChannelCycleConflict> immediateConflicts = new ArrayList<>();

        for (Map.Entry<ChannelKey, Long> e : requiredCounts.entrySet()) {
            ChannelKey ck = e.getKey();
            long req = e.getValue();
            ChannelStatus st = world.channelStatus(ck).orElse(null);
            if (st instanceof Owned owned) {
                long deficit = req - owned.ownedCount();
                if (deficit > 0L) {
                    deficits.put(ck, deficit);
                }
            } else if (st instanceof Provisionable) {
                deficits.put(ck, req);
            } else if (st instanceof Unbootstrappable unboot) {
                ReusableChannel ch = neededChannels.get(ck);
                ComponentStackKey item = ch != null && !ch.candidateItems().isEmpty()
                        ? ch.candidateItems().get(0)
                        : world.graph().resourceOf(0);
                immediateConflicts.add(new ChannelCycleConflict(ck, item, unboot.blockingChannels(), Set.of()));
            }
        }

        if (!immediateConflicts.isEmpty()) {
            return ProvisioningOutcome.failed(immediateConflicts, 0);
        }
        if (deficits.isEmpty()) {
            return ProvisioningOutcome.empty();
        }

        // 2. Expand transitive prerequisite channels (non-recursive BFS over Layer 2 frontier).
        Map<ChannelKey, Provisionable> provisionableByKey = new LinkedHashMap<>();
        ArrayDeque<ChannelKey> prereqQueue = new ArrayDeque<>(deficits.keySet());
        Set<ChannelKey> visitedPrereqs = new LinkedHashSet<>(deficits.keySet());

        while (!prereqQueue.isEmpty()) {
            ChannelKey ck = prereqQueue.poll();
            ChannelStatus st = world.channelStatus(ck).orElse(null);
            if (st instanceof Owned) {
                continue;
            }
            if (!(st instanceof Provisionable prov)) {
                ReusableChannel ch = world.channels().get(ck);
                ComponentStackKey item = ch != null && !ch.candidateItems().isEmpty()
                        ? ch.candidateItems().get(0)
                        : world.graph().resourceOf(0);
                return ProvisioningOutcome.failed(
                    List.of(new ChannelCycleConflict(ck, item, Set.of(ck), Set.of())),
                    0
                );
            }
            provisionableByKey.put(ck, prov);
            deficits.putIfAbsent(ck, 1L);
            for (ChannelKey prereq : prov.prerequisiteChannels()) {
                if (visitedPrereqs.add(prereq)) {
                    prereqQueue.add(prereq);
                }
            }
        }

        // 3. Upfront Kahn topological cycle detection over the needed channel dependency DAG.
        List<ChannelCycleConflict> topoCycles = detectChannelDagCycles(provisionableByKey);
        if (!topoCycles.isEmpty()) {
            return ProvisioningOutcome.failed(topoCycles, 0);
        }

        // 4. Prepare monotonic remaining stock (initial stock minus Stage 1 claimed stock)
        //    and forbid unstocked primary targets as Stage 2 inputs (catches target-dependent self-bootstrap!).
        PurifiedRecipeGraph graph = world.graph();
        Int2LongOpenHashMap remainingStock = new Int2LongOpenHashMap();
        for (int g = 0; g < graph.resourceCount(); g++) {
            long s = world.resourceStatus(g).stockAmount();
            if (s > 0L) {
                remainingStock.put(g, s);
            }
        }
        for (Map.Entry<Integer, Double> e : stage1Solution.stockConsumed().entrySet()) {
            int g = stage1Solution.cone().globalResIds()[e.getKey()];
            long used = (long) Math.ceil(e.getValue() - 1e-7);
            long cur = remainingStock.getOrDefault(g, 0L);
            remainingStock.put(g, Math.max(0L, cur - used));
        }

        IntOpenHashSet forbiddenTargets = new IntOpenHashSet();
        Set<ComponentStackKey> forbiddenTargetKeys = new LinkedHashSet<>();
        for (Integer targetGlobal : primaryTargetDemandsByGlobalRes.keySet()) {
            if (!world.resourceStatus(targetGlobal).baseSource()
                    && remainingStock.getOrDefault(targetGlobal.intValue(), 0L) <= 0L) {
                forbiddenTargets.add(targetGlobal.intValue());
                forbiddenTargetKeys.add(graph.resourceOf(targetGlobal));
            }
        }

        // 5. Group deficit channels by bootstrapTier (1 .. maxTier) and solve flat tier-by-tier!
        TreeMap<Integer, List<ChannelKey>> byTier = new TreeMap<>();
        for (Map.Entry<ChannelKey, Provisionable> e : provisionableByKey.entrySet()) {
            byTier.computeIfAbsent(e.getValue().bootstrapTier(), k -> new ArrayList<>()).add(e.getKey());
        }

        Set<ChannelKey> unlockedChannels = new LinkedHashSet<>();
        for (Map.Entry<ChannelKey, ChannelStatus> e : world.channelStatuses().entrySet()) {
            if (e.getValue().isOwned()) {
                unlockedChannels.add(e.getKey());
            }
        }

        List<TierProvisionFlow> tierFlows = new ArrayList<>(byTier.size());
        List<ChannelProvisionPlan> allPlans = new ArrayList<>(provisionableByKey.size());
        int totalPivots = 0;

        for (Map.Entry<Integer, List<ChannelKey>> tierEntry : byTier.entrySet()) {
            int tier = tierEntry.getKey();
            List<ChannelKey> tierKeys = tierEntry.getValue();

            Map<Integer, Long> tierDemands = new LinkedHashMap<>();
            Map<Integer, ChannelProvisionPlan> mergedPlanByItemGlobal = new LinkedHashMap<>();
            List<ChannelProvisionPlan> worldConstructiblePlans = new ArrayList<>();
            List<ChannelProvisionPlan> tierPlans = new ArrayList<>(tierKeys.size());

            for (ChannelKey ck : tierKeys) {
                Provisionable prov = provisionableByKey.get(ck);
                ReusableChannel ch = world.channels().get(ck);
                if (prov == null || ch == null) {
                    continue;
                }
                long qty = deficits.getOrDefault(ck, 1L);
                ComponentStackKey item = prov.cheapestItem();
                if (prov.worldConstructible()) {
                    worldConstructiblePlans.add(new ChannelProvisionPlan(ch, item, qty, tier, List.of(), true));
                    continue;
                }
                int itemGlobalId = resolveGlobalResId(graph, item);
                if (itemGlobalId < 0) {
                    return ProvisioningOutcome.failed(
                        List.of(new ChannelCycleConflict(ck, item, prov.prerequisiteChannels(), Set.of())),
                        totalPivots
                    );
                }
                if (forbiddenTargets.contains(itemGlobalId)) {
                    return ProvisioningOutcome.failed(
                        List.of(new ChannelCycleConflict(ck, item, Set.of(ck), Set.of(item))),
                        totalPivots
                    );
                }
                if (!isThroughputMode && mergedPlanByItemGlobal.containsKey(itemGlobalId)) {
                    // Single-craft mode: one physical machine/catalyst item unlocks all co-mapped capabilities!
                    ChannelProvisionPlan prev = mergedPlanByItemGlobal.get(itemGlobalId);
                    if (prev != null) {
                        List<ReusableChannel> extras = new ArrayList<>(prev.additionalUnlockedChannels().size() + 1);
                        extras.addAll(prev.additionalUnlockedChannels());
                        extras.add(ch);
                        long mergedQty = Math.max(prev.quantityToBuild(), qty);
                        ChannelProvisionPlan merged = new ChannelProvisionPlan(
                            prev.channel(),
                            prev.itemBuilt(),
                            mergedQty,
                            tier,
                            extras,
                            false
                        );
                        mergedPlanByItemGlobal.put(itemGlobalId, merged);
                        tierDemands.put(itemGlobalId, mergedQty);
                    }
                } else {
                    ChannelProvisionPlan created = new ChannelProvisionPlan(ch, graph.resourceOf(itemGlobalId), qty, tier);
                    if (!isThroughputMode) {
                        mergedPlanByItemGlobal.put(itemGlobalId, created);
                        tierDemands.put(itemGlobalId, qty);
                    } else {
                        tierDemands.merge(itemGlobalId, qty, Long::sum);
                        tierPlans.add(created);
                    }
                }
            }
            if (!isThroughputMode) {
                tierPlans.addAll(mergedPlanByItemGlobal.values());
            }

            if (tierDemands.isEmpty()) {
                if (!worldConstructiblePlans.isEmpty()) {
                    tierFlows.add(new TierProvisionFlow(tier, null, Map.of(), List.copyOf(worldConstructiblePlans)));
                    allPlans.addAll(worldConstructiblePlans);
                    unlockedChannels.addAll(tierKeys);
                }
                continue;
            }

            // Strictly flat solve using ONLY channels from tiers < tier, excluding unstocked primary targets!
            ConePolicy tierPolicy = ConePolicy.forFacilityTier(
                unlockedChannels,
                forbiddenTargets,
                remainingStock
            );
            ActiveCone tierCone = ProductionConeBuilder.build(world, tierDemands, tierPolicy);
            FlowSolution tierSol = ConsumableFlowSolver.solveFlat(tierCone, world.strategy());
            if (tierSol == null) {
                List<ChannelCycleConflict> conflicts = new ArrayList<>(tierPlans.size());
                for (ChannelProvisionPlan plan : tierPlans) {
                    Provisionable prov = provisionableByKey.get(plan.channel().key());
                    Set<ChannelKey> prereqs = prov != null ? prov.prerequisiteChannels() : Set.of();
                    conflicts.add(
                        new ChannelCycleConflict(plan.channel().key(), plan.itemBuilt(), prereqs, forbiddenTargetKeys)
                    );
                }
                return ProvisioningOutcome.failed(conflicts, totalPivots);
            }

            totalPivots += tierSol.lpPivots();
            for (Map.Entry<Integer, Double> e : tierSol.stockConsumed().entrySet()) {
                int g = tierCone.globalResIds()[e.getKey()];
                long used = (long) Math.ceil(e.getValue() - 1e-7);
                long cur = remainingStock.getOrDefault(g, 0L);
                remainingStock.put(g, Math.max(0L, cur - used));
            }

            if (!worldConstructiblePlans.isEmpty()) {
                tierPlans.addAll(worldConstructiblePlans);
            }
            tierFlows.add(new TierProvisionFlow(tier, tierSol, Map.copyOf(tierDemands), List.copyOf(tierPlans)));
            allPlans.addAll(tierPlans);
            unlockedChannels.addAll(tierKeys);
        }

        return new ProvisioningOutcome(true, List.copyOf(tierFlows), List.copyOf(allPlans), List.of(), totalPivots);
    }

    private static List<ChannelCycleConflict> detectChannelDagCycles(Map<ChannelKey, Provisionable> nodes) {
        Map<ChannelKey, Integer> inDegree = new LinkedHashMap<>();
        Map<ChannelKey, List<ChannelKey>> dependents = new LinkedHashMap<>();
        for (ChannelKey ck : nodes.keySet()) {
            inDegree.put(ck, 0);
            dependents.put(ck, new ArrayList<>());
        }
        for (Map.Entry<ChannelKey, Provisionable> e : nodes.entrySet()) {
            ChannelKey dep = e.getKey();
            for (ChannelKey prereq : e.getValue().prerequisiteChannels()) {
                if (nodes.containsKey(prereq)) {
                    List<ChannelKey> list = dependents.get(prereq);
                    if (list != null) {
                        list.add(dep);
                    }
                    Integer cur = inDegree.get(dep);
                    inDegree.put(dep, (cur != null ? cur : 0) + 1);
                }
            }
        }
        ArrayDeque<ChannelKey> q = new ArrayDeque<>();
        for (Map.Entry<ChannelKey, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                q.add(e.getKey());
            }
        }
        int visited = 0;
        while (!q.isEmpty()) {
            ChannelKey cur = q.poll();
            visited++;
            List<ChannelKey> nexts = dependents.get(cur);
            if (nexts != null) {
                for (ChannelKey nxt : nexts) {
                    Integer deg = inDegree.get(nxt);
                    int nextDeg = (deg != null ? deg : 1) - 1;
                    inDegree.put(nxt, nextDeg);
                    if (nextDeg == 0) {
                        q.add(nxt);
                    }
                }
            }
        }
        if (visited == nodes.size()) {
            return List.of();
        }
        Set<ChannelKey> cycleSet = new LinkedHashSet<>();
        for (Map.Entry<ChannelKey, Integer> e : inDegree.entrySet()) {
            if (e.getValue() > 0) {
                cycleSet.add(e.getKey());
            }
        }
        List<ChannelCycleConflict> conflicts = new ArrayList<>(cycleSet.size());
        for (ChannelKey ck : cycleSet) {
            Provisionable p = nodes.get(ck);
            if (p != null) {
                conflicts.add(new ChannelCycleConflict(ck, p.cheapestItem(), cycleSet, Set.of()));
            }
        }
        return conflicts;
    }

    private static int resolveGlobalResId(PurifiedRecipeGraph graph, ComponentStackKey key) {
        int exact = graph.resourceIdOf(key);
        if (exact >= 0) {
            return exact;
        }
        if (key.hasComponents()) {
            return graph.resourceIdOf(key.withoutComponents());
        }
        return -1;
    }
}
