package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.DeterministicPlanScheduler.PlannedFlowPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.ChannelCycleConflict;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConePolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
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

    private static final int maxDurabilityConvergencePasses = 8;
    private static final int maxTierIntegerShortfallRounds = 6;

    private FacilityProvisioner() {}

    public record TierProvisionFlow(
        int bootstrapTier,
        @Nullable FlowSolution flowSolution,
        Map<Integer, Long> tierDemandsByGlobalRes,
        List<ChannelProvisionPlan> channelsBuiltAtTier,
        List<PlannedFlowPhase> plannedPhases
    ) {
        public TierProvisionFlow(
            int bootstrapTier,
            @Nullable FlowSolution flowSolution,
            Map<Integer, Long> tierDemandsByGlobalRes,
            List<ChannelProvisionPlan> channelsBuiltAtTier
        ) {
            this(bootstrapTier, flowSolution, tierDemandsByGlobalRes, channelsBuiltAtTier, List.of());
        }

        public TierProvisionFlow {
            Objects.requireNonNull(tierDemandsByGlobalRes, "tierDemandsByGlobalRes");
            Objects.requireNonNull(channelsBuiltAtTier, "channelsBuiltAtTier");
            Objects.requireNonNull(plannedPhases, "plannedPhases");
            plannedPhases = List.copyOf(plannedPhases);
        }
    }

    public record ProvisioningOutcome(
        boolean success,
        List<TierProvisionFlow> tierFlows,
        List<ChannelProvisionPlan> allProvisionPlans,
        List<ChannelCycleConflict> cycleConflicts,
        int lpPivots,
        Map<Integer, Long> stage1ReservedStockByGlobalRes
    ) {
        public ProvisioningOutcome(
            boolean success,
            List<TierProvisionFlow> tierFlows,
            List<ChannelProvisionPlan> allProvisionPlans,
            List<ChannelCycleConflict> cycleConflicts,
            int lpPivots
        ) {
            this(success, tierFlows, allProvisionPlans, cycleConflicts, lpPivots, Map.of());
        }

        public static ProvisioningOutcome empty() {
            return new ProvisioningOutcome(true, List.of(), List.of(), List.of(), 0, Map.of());
        }

        public static ProvisioningOutcome failed(List<ChannelCycleConflict> conflicts, int pivots) {
            return new ProvisioningOutcome(false, List.of(), List.of(), List.copyOf(conflicts), pivots, Map.of());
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
        Int2LongOpenHashMap initialStock = snapshotInitialStock(world);
        PlannedFlowPhase planned = DeterministicPlanScheduler.planFlowPhase(
            world,
            stage1Solution,
            primaryTargetDemandsByGlobalRes,
            initialStock,
            new Int2LongOpenHashMap()
        );
        return provisionPlanned(world, List.of(planned), primaryTargetDemandsByGlobalRes);
    }

    /**
     * Exact integer-consistent Stage 2 provisioning operating directly on Stage 1's finalized
     * {@link PlannedFlowPhase}s. Closes BOTH Stage 1 and Stage 2 durability demands, Stage 2
     * integer-rounding shortfalls, and exact per-phase stock reservations.
     */
    public static ProvisioningOutcome provisionPlanned(
        ResolvedWorldView world,
        List<PlannedFlowPhase> stage1Phases,
        Map<Integer, Long> primaryTargetDemandsByGlobalRes
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(stage1Phases, "stage1Phases");
        Objects.requireNonNull(primaryTargetDemandsByGlobalRes, "primaryTargetDemandsByGlobalRes");

        PlanningMode planningMode = world.strategy().planningMode();
        boolean isThroughputMode = planningMode instanceof PlanningMode.TargetThroughputRate;
        PurifiedRecipeGraph graph = world.graph();

        // 1. Aggregate Stage 1 exact integer channel counts, exact integer durability, and exact integer stock!
        Map<ChannelKey, ReusableChannel> stage1Channels = new LinkedHashMap<>();
        Map<ChannelKey, Long> stage1RequiredCounts = new LinkedHashMap<>();
        Map<ChannelKey, Long> stage1Durability = new LinkedHashMap<>();
        Int2LongOpenHashMap initialStock = snapshotInitialStock(world);
        Map<Integer, Long> stage1ReservedStock = new LinkedHashMap<>();

        for (PlannedFlowPhase phase : stage1Phases) {
            for (Map.Entry<ChannelKey, ReusableChannel> ce : phase.neededChannels().entrySet()) {
                stage1Channels.putIfAbsent(ce.getKey(), ce.getValue());
            }
            for (Map.Entry<ChannelKey, Long> re : phase.exactChannelUnitsRequired().entrySet()) {
                if (isThroughputMode) {
                    stage1RequiredCounts.merge(re.getKey(), re.getValue(), Long::sum);
                } else {
                    stage1RequiredCounts.merge(re.getKey(), re.getValue(), Math::max);
                }
            }
            for (Map.Entry<ChannelKey, Long> de : phase.exactDurabilityConsumedByChannel().entrySet()) {
                stage1Durability.merge(de.getKey(), de.getValue(), SafeMath::addSaturating);
            }
            for (Map.Entry<Integer, Long> se : phase.exactStockConsumedByGlobal().entrySet()) {
                if (se.getValue() > 0L) {
                    int g = se.getKey();
                    long cap = initialStock.getOrDefault(g, 0L);
                    long sum = SafeMath.addSaturating(stage1ReservedStock.getOrDefault(g, 0L), se.getValue());
                    stage1ReservedStock.put(g, Math.min(cap, sum));
                }
            }
        }

        Int2LongOpenHashMap baseRemainingStock = new Int2LongOpenHashMap(initialStock);
        for (Map.Entry<Integer, Long> e : stage1ReservedStock.entrySet()) {
            int g = e.getKey();
            long cur = baseRemainingStock.getOrDefault(g, 0L);
            baseRemainingStock.put(g, Math.max(0L, cur - e.getValue()));
        }

        IntOpenHashSet forbiddenTargets = new IntOpenHashSet();
        Set<ComponentStackKey> forbiddenTargetKeys = new LinkedHashSet<>();
        for (Integer targetGlobal : primaryTargetDemandsByGlobalRes.keySet()) {
            if (!world.resourceStatus(targetGlobal).baseSource()
                    && baseRemainingStock.getOrDefault(targetGlobal.intValue(), 0L) <= 0L) {
                forbiddenTargets.add(targetGlobal.intValue());
                forbiddenTargetKeys.add(graph.resourceOf(targetGlobal));
            }
        }

        Set<ChannelKey> initialOwnedChannels = new LinkedHashSet<>();
        for (Map.Entry<ChannelKey, ChannelStatus> e : world.channelStatuses().entrySet()) {
            if (e.getValue().isOwned()) {
                initialOwnedChannels.add(e.getKey());
            }
        }

        // 2. Convergent durability & integer-exact tier provisioning loop:
        //    Pass 0 solves for Stage 1's exact demands; subsequent passes (if any) fold in exact integer
        //    durability consumed by Stage 2's own build steps until Stage 2 durability demands reach fixpoint!
        Map<ChannelKey, Long> stage2DurabilityNeeded = new LinkedHashMap<>();
        int totalPivots = 0;

        for (int pass = 0; pass < maxDurabilityConvergencePasses; pass++) {
            Map<ChannelKey, ReusableChannel> neededChannels = new LinkedHashMap<>(stage1Channels);
            Map<ChannelKey, Long> requiredCounts = new LinkedHashMap<>(stage1RequiredCounts);
            Map<ChannelKey, Long> combinedDurability = new LinkedHashMap<>(stage1Durability);
            for (Map.Entry<ChannelKey, Long> de : stage2DurabilityNeeded.entrySet()) {
                combinedDurability.merge(de.getKey(), de.getValue(), SafeMath::addSaturating);
                ReusableChannel ch = world.channels().get(de.getKey());
                if (ch != null) {
                    neededChannels.putIfAbsent(de.getKey(), ch);
                }
            }
            for (Map.Entry<ChannelKey, Long> de : combinedDurability.entrySet()) {
                ReusableChannel ch = neededChannels.get(de.getKey());
                if (ch == null) {
                    ch = world.channels().get(de.getKey());
                }
                if (ch instanceof CatalystChannel cc && cc.consumesDurability() && de.getValue() > 0L) {
                    long toolsForDurability = (de.getValue() + cc.maxDurability() - 1L) / cc.maxDurability();
                    requiredCounts.merge(de.getKey(), toolsForDurability, Math::max);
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
                            : graph.resourceOf(0);
                    immediateConflicts.add(new ChannelCycleConflict(ck, item, unboot.blockingChannels(), Set.of()));
                }
            }

            if (!immediateConflicts.isEmpty()) {
                return ProvisioningOutcome.failed(immediateConflicts, totalPivots);
            }
            if (deficits.isEmpty()) {
                return new ProvisioningOutcome(
                    true,
                    List.of(),
                    List.of(),
                    List.of(),
                    totalPivots,
                    Map.copyOf(stage1ReservedStock)
                );
            }

            // Expand transitive prerequisite channels (BFS over Layer 2 frontier).
            Map<ChannelKey, Provisionable> provisionableByKey = new LinkedHashMap<>();
            ArrayDeque<ChannelKey> prereqQueue = new ArrayDeque<>(deficits.keySet());
            Set<ChannelKey> visitedPrereqs = new LinkedHashSet<>(deficits.keySet());

            while (!prereqQueue.isEmpty()) {
                ChannelKey ck = prereqQueue.poll();
                boolean isDirectDeficit = deficits.containsKey(ck);
                ChannelStatus st = world.channelStatus(ck).orElse(null);
                if (st instanceof Owned && !isDirectDeficit) {
                    continue;
                }
                Provisionable prov = world.provisionableSpecOf(ck).orElse(null);
                if (prov == null) {
                    ReusableChannel ch = world.channels().get(ck);
                    ComponentStackKey item = ch != null && !ch.candidateItems().isEmpty()
                            ? ch.candidateItems().get(0)
                            : graph.resourceOf(0);
                    return ProvisioningOutcome.failed(
                        List.of(new ChannelCycleConflict(ck, item, Set.of(ck), Set.of())),
                        totalPivots
                    );
                }
                provisionableByKey.put(ck, prov);
                deficits.putIfAbsent(ck, 1L);
                for (ChannelKey prereq : prov.prerequisiteChannels()) {
                    ChannelStatus pst = world.channelStatus(prereq).orElse(null);
                    if (pst instanceof Owned) {
                        continue;
                    }
                    if (visitedPrereqs.add(prereq)) {
                        prereqQueue.add(prereq);
                    }
                }
            }

            // Upfront Kahn topological cycle detection over the needed channel dependency DAG.
            List<ChannelCycleConflict> topoCycles = detectChannelDagCycles(provisionableByKey);
            if (!topoCycles.isEmpty()) {
                return ProvisioningOutcome.failed(topoCycles, totalPivots);
            }

            // Group deficit channels by (bootstrapTier * 2 + subTier), placing durability catalysts consumed by
            // Stage 2 at subTier 0 BEFORE other channels of the same tier (subTier 1) so durability pools are
            // credited prior to crafting facilities that use them!
            TreeMap<Integer, List<ChannelKey>> bySubTier = new TreeMap<>();
            for (Map.Entry<ChannelKey, Provisionable> e : provisionableByKey.entrySet()) {
                ChannelKey ck = e.getKey();
                int tier = e.getValue().bootstrapTier();
                ReusableChannel ch = world.channels().get(ck);
                boolean isStage2DurabilityCatalyst = ch instanceof CatalystChannel cc
                        && cc.consumesDurability()
                        && stage2DurabilityNeeded.getOrDefault(ck, 0L) > 0L;
                int subKey = tier * 2 + (isStage2DurabilityCatalyst ? 0 : 1);
                bySubTier.computeIfAbsent(subKey, k -> new ArrayList<>()).add(ck);
            }

            Int2LongOpenHashMap remainingStock = new Int2LongOpenHashMap(baseRemainingStock);
            Set<ChannelKey> unlockedChannels = new LinkedHashSet<>(initialOwnedChannels);
            List<TierProvisionFlow> tierFlows = new ArrayList<>(bySubTier.size());
            List<ChannelProvisionPlan> allPlans = new ArrayList<>(provisionableByKey.size());
            Map<ChannelKey, Long> observedStage2Durability = new LinkedHashMap<>();

            for (Map.Entry<Integer, List<ChannelKey>> tierEntry : bySubTier.entrySet()) {
                int tier = tierEntry.getKey() / 2;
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
                        tierFlows.add(new TierProvisionFlow(tier, null, Map.of(), List.copyOf(worldConstructiblePlans), List.of()));
                        allPlans.addAll(worldConstructiblePlans);
                        unlockedChannels.addAll(tierKeys);
                    }
                    continue;
                }

                // Strictly flat solve using ONLY already-unlocked channels, excluding unstocked primary targets!
                ConePolicy tierPolicy = ConePolicy.forFacilityTier(unlockedChannels, forbiddenTargets, remainingStock);
                ActiveCone tierCone = ProductionConeBuilder.build(world, tierDemands, tierPolicy);
                FlowSolution tierSol = ConsumableFlowSolver.solveFlat(tierCone, world.strategy());
                if (tierSol == null) {
                    return ProvisioningOutcome.failed(
                        buildTierFailureConflicts(tierPlans, provisionableByKey, forbiddenTargetKeys),
                        totalPivots
                    );
                }
                totalPivots += tierSol.lpPivots();

                // Close any integer-rounding non-baseSource shortfalls inside this tier!
                TierIntegerClosureResult closedTier = planAndCloseTierIntegerPhases(
                    world,
                    tierSol,
                    tierDemands,
                    remainingStock,
                    unlockedChannels,
                    forbiddenTargets
                );
                totalPivots += closedTier.extraPivots;
                if (!closedTier.success) {
                    return ProvisioningOutcome.failed(
                        buildTierFailureConflicts(tierPlans, provisionableByKey, forbiddenTargetKeys),
                        totalPivots
                    );
                }

                // Deduct EXACT integer stock consumed across all phases of this tier, and accumulate EXACT durability!
                for (PlannedFlowPhase pp : closedTier.orderedPhases) {
                    for (Map.Entry<Integer, Long> se : pp.exactStockConsumedByGlobal().entrySet()) {
                        int g = se.getKey();
                        long cur = remainingStock.getOrDefault(g, 0L);
                        remainingStock.put(g, Math.max(0L, cur - se.getValue()));
                    }
                    for (Map.Entry<ChannelKey, Long> de : pp.exactDurabilityConsumedByChannel().entrySet()) {
                        observedStage2Durability.merge(de.getKey(), de.getValue(), SafeMath::addSaturating);
                    }
                }

                if (!worldConstructiblePlans.isEmpty()) {
                    tierPlans.addAll(worldConstructiblePlans);
                }
                tierFlows.add(
                    new TierProvisionFlow(
                        tier,
                        tierSol,
                        Map.copyOf(tierDemands),
                        List.copyOf(tierPlans),
                        closedTier.orderedPhases
                    )
                );
                allPlans.addAll(tierPlans);
                unlockedChannels.addAll(tierKeys);
            }

            // Check durability convergence: did Stage 2's own craft steps require more durability than provisioned?
            boolean durabilityGrew = false;
            for (Map.Entry<ChannelKey, Long> oe : observedStage2Durability.entrySet()) {
                long prev = stage2DurabilityNeeded.getOrDefault(oe.getKey(), 0L);
                if (oe.getValue() > prev) {
                    stage2DurabilityNeeded.put(oe.getKey(), oe.getValue());
                    durabilityGrew = true;
                }
            }
            if (!durabilityGrew) {
                return new ProvisioningOutcome(
                    true,
                    List.copyOf(tierFlows),
                    List.copyOf(allPlans),
                    List.of(),
                    totalPivots,
                    Map.copyOf(stage1ReservedStock)
                );
            }
        }

        // Durability convergence did not stabilize within bounded passes (e.g. self-depleting durability cycle).
        List<ChannelCycleConflict> durConflicts = new ArrayList<>();
        for (ChannelKey ck : stage2DurabilityNeeded.keySet()) {
            ReusableChannel ch = world.channels().get(ck);
            ComponentStackKey item = ch != null && !ch.candidateItems().isEmpty()
                    ? ch.candidateItems().get(0)
                    : graph.resourceOf(0);
            durConflicts.add(new ChannelCycleConflict(ck, item, stage2DurabilityNeeded.keySet(), Set.of()));
        }
        return ProvisioningOutcome.failed(durConflicts, totalPivots);
    }

    private record TierIntegerClosureResult(boolean success, List<PlannedFlowPhase> orderedPhases, int extraPivots) {}

    private static TierIntegerClosureResult planAndCloseTierIntegerPhases(
        ResolvedWorldView world,
        FlowSolution primaryTierSol,
        Map<Integer, Long> tierDemands,
        Int2LongOpenHashMap tierInitialStock,
        Set<ChannelKey> unlockedChannels,
        IntOpenHashSet forbiddenTargets
    ) {
        Int2LongOpenHashMap workingStock = new Int2LongOpenHashMap(tierInitialStock);
        PlannedFlowPhase primaryPlanned = DeterministicPlanScheduler.planFlowPhase(
            world,
            primaryTierSol,
            tierDemands,
            workingStock,
            new Int2LongOpenHashMap()
        );
        List<PlannedFlowPhase> reversePhases = new ArrayList<>(2);
        reversePhases.add(primaryPlanned);
        deductStock(workingStock, primaryPlanned.exactStockConsumedByGlobal());

        Map<Integer, Long> pendingShortfalls = primaryPlanned.uncoveredNonBaseShortfallsByGlobal();
        int extraPivots = 0;
        for (int round = 0; round < maxTierIntegerShortfallRounds && !pendingShortfalls.isEmpty(); round++) {
            ConePolicy supPolicy = ConePolicy.forFacilityTier(unlockedChannels, forbiddenTargets, workingStock);
            ActiveCone supCone = ProductionConeBuilder.build(world, pendingShortfalls, supPolicy);
            FlowSolution supSol = ConsumableFlowSolver.solveFlat(supCone, world.strategy());
            if (supSol == null) {
                return new TierIntegerClosureResult(false, List.of(), extraPivots);
            }
            extraPivots += supSol.lpPivots();
            PlannedFlowPhase supPlanned = DeterministicPlanScheduler.planFlowPhase(
                world,
                supSol,
                pendingShortfalls,
                workingStock,
                new Int2LongOpenHashMap()
            );
            reversePhases.add(supPlanned);
            deductStock(workingStock, supPlanned.exactStockConsumedByGlobal());
            pendingShortfalls = supPlanned.uncoveredNonBaseShortfallsByGlobal();
        }
        if (!pendingShortfalls.isEmpty()) {
            return new TierIntegerClosureResult(false, List.of(), extraPivots);
        }
        Collections.reverse(reversePhases);
        return new TierIntegerClosureResult(true, List.copyOf(reversePhases), extraPivots);
    }

    private static List<ChannelCycleConflict> buildTierFailureConflicts(
        List<ChannelProvisionPlan> tierPlans,
        Map<ChannelKey, Provisionable> provisionableByKey,
        Set<ComponentStackKey> forbiddenTargetKeys
    ) {
        List<ChannelCycleConflict> conflicts = new ArrayList<>(tierPlans.size());
        for (ChannelProvisionPlan plan : tierPlans) {
            Provisionable prov = provisionableByKey.get(plan.channel().key());
            Set<ChannelKey> prereqs = prov != null ? prov.prerequisiteChannels() : Set.of();
            conflicts.add(new ChannelCycleConflict(plan.channel().key(), plan.itemBuilt(), prereqs, forbiddenTargetKeys));
        }
        return conflicts;
    }

    private static Int2LongOpenHashMap snapshotInitialStock(ResolvedWorldView world) {
        PurifiedRecipeGraph graph = world.graph();
        Int2LongOpenHashMap initialStock = new Int2LongOpenHashMap();
        for (int g = 0; g < graph.resourceCount(); g++) {
            long s = world.resourceStatus(g).stockAmount();
            if (s > 0L) {
                initialStock.put(g, s);
            }
        }
        return initialStock;
    }

    private static void deductStock(Int2LongOpenHashMap stock, Map<Integer, Long> consumed) {
        for (Map.Entry<Integer, Long> e : consumed.entrySet()) {
            int g = e.getKey();
            long cur = stock.getOrDefault(g, 0L);
            stock.put(g, Math.max(0L, cur - e.getValue()));
        }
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
