package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolveOutcome;
import dev.vfyjxf.cirrus.planning.engine.DeterministicPlanScheduler.PlannedFlowPhase;
import dev.vfyjxf.cirrus.planning.engine.DeterministicPlanScheduler.SchedulingInfeasibleException;
import dev.vfyjxf.cirrus.planning.engine.FacilityProvisioner.ProvisioningOutcome;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.ChannelCycleConflict;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.InfeasibleReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.NeedsDecision;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PauseReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PlanMetrics;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConePolicy;
import dev.vfyjxf.cirrus.planning.engine.UnreachableBlockerAnalyzer.BlockerAnalysis;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Clean-sheet, three-stage, zero-recursion crafting planner reading exclusively from a single
 * immutable {@link ResolvedWorldView} snapshot:
 * <ol>
 *     <li><b>Stage 1</b> ({@link ConsumableFlowSolver}): consumable flow LP with 100% honest full
 *         channel setup costs, bounded cuts, and close-cost / early-stop human decision forks.</li>
 *     <li><b>Stage 2</b> ({@link FacilityProvisioner}): one-shot flat non-recursive facility
 *         and reusable-channel provisioning with upfront cycle and target-bootstrap detection.</li>
 *     <li><b>Stage 3</b> ({@link DeterministicPlanScheduler}): pure deterministic topological
 *         scheduling, exact integer batch rounding, and opportunistic stock/byproduct netting.</li>
 * </ol>
 */
public final class CirrusPlanningEngine {

    private static final CirrusPlanningEngine instance = new CirrusPlanningEngine();
    private static final int maxStage2FeedbackRounds = 8;
    private static final int maxStage1IntegerShortfallRounds = 6;

    private CirrusPlanningEngine() {}

    public static CirrusPlanningEngine instance() {
        return instance;
    }

    public PlanOutcome plan(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory,
        PlanningQuery query
    ) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(query, "query");
        StrategyConfig effectiveStrategy = query.strategyOverride().orElse(profile.strategy());
        ResolvedWorldView world = ResolvedWorldView.resolve(graph, profile, inventory, effectiveStrategy);
        return plan(world, query);
    }

    public PlanOutcome plan(ResolvedWorldView world, PlanningQuery query) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(query, "query");

        PurifiedRecipeGraph graph = world.graph();
        Map<Integer, Long> targetDemandsByGlobal = new LinkedHashMap<>(query.targets().size() * 2);
        Set<ComponentStackKey> unknownOrUnreachable = new LinkedHashSet<>();

        for (Map.Entry<ComponentStackKey, Long> e : query.targets().entrySet()) {
            ComponentStackKey targetKey = e.getKey();
            int gid = graph.resourceIdOf(targetKey);
            if (gid < 0) {
                unknownOrUnreachable.add(targetKey);
                continue;
            }
            ResourceCategory cat = world.resourceStatus(gid).category();
            boolean hasTerminalUpgrade = !world.terminalUpgradesForTarget(gid).isEmpty();
            if (cat == ResourceCategory.unreachable && !hasTerminalUpgrade) {
                unknownOrUnreachable.add(targetKey);
                continue;
            }
            targetDemandsByGlobal.put(gid, e.getValue());
        }

        if (!unknownOrUnreachable.isEmpty()) {
            BlockerAnalysis analysis = UnreachableBlockerAnalyzer.analyze(world, unknownOrUnreachable, 3);
            PlanMetrics zeroMetrics = new PlanMetrics(0L, 0L, 0L, 0, 0, 0, 0, Double.POSITIVE_INFINITY);
            if (query.allowInteractivePause() && !analysis.forks().isEmpty()) {
                return new NeedsDecision(
                    PauseReason.unreachableSourceBlocker,
                    analysis.forks().get(0),
                    analysis.forks(),
                    Optional.empty(),
                    zeroMetrics
                );
            }
            InfeasibleReason reason;
            List<ChannelKey> missingChannels;
            if (!world.strategy().allowBuildNewChannels() && !analysis.disallowedChannels().isEmpty()) {
                reason = InfeasibleReason.buildingDisallowed;
                missingChannels = analysis.disallowedChannels();
            } else if (!analysis.interlockedChannels().isEmpty()) {
                reason = InfeasibleReason.channelBootstrapCycle;
                missingChannels = analysis.interlockedChannels();
            } else {
                reason = InfeasibleReason.unreachableTarget;
                missingChannels = analysis.unproducibleChannels();
            }
            return new Infeasible(reason, unknownOrUnreachable, List.of(), missingChannels, zeroMetrics);
        }

        // Bounded Stage 2 -> Stage 1 Channel No-Good Cut feedback loop:
        // when Stage 2 proves a channel set cannot bootstrap under current targets/stock, mask the
        // blocking Stage 1 unowned channel(s) and re-solve Stage 1 to discover valid alternative routes!
        Set<ChannelKey> stage2BlockedChannels = new LinkedHashSet<>();
        List<ChannelCycleConflict> lastStage2Conflicts = List.of();
        long totalFlowSolveMicros = 0L;
        long totalProvisioningMicros = 0L;
        int accumulatedPivots = 0;
        int accumulatedCutRounds = 0;

        FlowSolveOutcome stage1 = null;
        List<PlannedFlowPhase> stage1Phases = null;
        ProvisioningOutcome stage2 = null;

        for (int feedbackRound = 0; feedbackRound < maxStage2FeedbackRounds; feedbackRound++) {
            // Stage 1: Consumable flow LP + honest 100% channel cost comparison + route probing.
            long t1Start = System.nanoTime();
            stage1 = ConsumableFlowSolver.solveConsumableFlow(
                world,
                targetDemandsByGlobal,
                query.sessionBannedRecipes(),
                stage2BlockedChannels,
                query.allowInteractivePause()
            );
            totalFlowSolveMicros += (System.nanoTime() - t1Start) / 1_000L;
            accumulatedPivots += stage1.totalPivots();
            accumulatedCutRounds += stage1.cutRounds();

            if (!stage1.feasible() || stage1.bestSolution() == null) {
                if (stage1.pauseReason() != null
                        && stage1.primaryFork() != null
                        && query.allowInteractivePause()
                        && lastStage2Conflicts.isEmpty()) {
                    PlanMetrics m = new PlanMetrics(
                        totalFlowSolveMicros,
                        totalProvisioningMicros,
                        0L,
                        accumulatedPivots,
                        accumulatedCutRounds,
                        stage1.coneResources(),
                        stage1.coneBranches(),
                        Double.POSITIVE_INFINITY
                    );
                    return new NeedsDecision(
                        stage1.pauseReason(),
                        stage1.primaryFork(),
                        stage1.highlightedForks(),
                        Optional.empty(),
                        m
                    );
                }
                if (!lastStage2Conflicts.isEmpty()) {
                    return new Infeasible(
                        InfeasibleReason.channelBootstrapCycle,
                        query.targets().keySet(),
                        lastStage2Conflicts,
                        List.of(),
                        new PlanMetrics(
                            totalFlowSolveMicros,
                            totalProvisioningMicros,
                            0L,
                            accumulatedPivots,
                            accumulatedCutRounds,
                            stage1.coneResources(),
                            stage1.coneBranches(),
                            Double.POSITIVE_INFINITY
                        )
                    );
                }
                InfeasibleReason reason = stage1.terminalLpStatus() == Status.budgetExceeded
                        ? InfeasibleReason.budgetExceeded
                        : InfeasibleReason.lpInfeasible;
                return new Infeasible(
                    reason,
                    query.targets().keySet(),
                    List.of(),
                    List.of(),
                    new PlanMetrics(
                        totalFlowSolveMicros,
                        totalProvisioningMicros,
                        0L,
                        accumulatedPivots,
                        accumulatedCutRounds,
                        stage1.coneResources(),
                        stage1.coneBranches(),
                        Double.POSITIVE_INFINITY
                    )
                );
            }

            // Stage 1.5: Exact integer pre-plan + non-baseSource shortfall closure BEFORE Stage 2 runs,
            // so Stage 2 receives 100% integer-exact durability, channel counts, and stock reservations!
            long t15Start = System.nanoTime();
            Stage1IntegerClosureResult closure = planAndCloseStage1IntegerPhases(
                world,
                stage1.bestSolution(),
                targetDemandsByGlobal,
                query.sessionBannedRecipes(),
                stage2BlockedChannels
            );
            totalFlowSolveMicros += (System.nanoTime() - t15Start) / 1_000L;
            accumulatedPivots += closure.extraPivots;
            if (!closure.success) {
                return new Infeasible(
                    InfeasibleReason.lpInfeasible,
                    query.targets().keySet(),
                    List.of(),
                    List.of(),
                    new PlanMetrics(
                        totalFlowSolveMicros,
                        totalProvisioningMicros,
                        0L,
                        accumulatedPivots,
                        accumulatedCutRounds,
                        stage1.coneResources(),
                        stage1.coneBranches(),
                        Double.POSITIVE_INFINITY
                    ),
                    List.of("Stage 1 integer rounding shortfall could not be closed: " + closure.failureMessage)
                );
            }
            stage1Phases = closure.orderedPhases;

            // Stage 2: Exact integer-consistent flat facility & durability provisioning.
            long t2Start = System.nanoTime();
            stage2 = FacilityProvisioner.provisionPlanned(world, stage1Phases, targetDemandsByGlobal);
            totalProvisioningMicros += (System.nanoTime() - t2Start) / 1_000L;
            accumulatedPivots += stage2.lpPivots();

            if (stage2.success()) {
                break;
            }

            lastStage2Conflicts = stage2.cycleConflicts();
            Set<ChannelKey> newCuts = extractStage1BlockingChannels(stage1Phases, stage2.cycleConflicts(), world);
            boolean addedCut = stage2BlockedChannels.addAll(newCuts);
            if (!addedCut || feedbackRound + 1 >= maxStage2FeedbackRounds) {
                return new Infeasible(
                    InfeasibleReason.channelBootstrapCycle,
                    query.targets().keySet(),
                    stage2.cycleConflicts(),
                    List.of(),
                    new PlanMetrics(
                        totalFlowSolveMicros,
                        totalProvisioningMicros,
                        0L,
                        accumulatedPivots,
                        accumulatedCutRounds,
                        stage1.coneResources(),
                        stage1.coneBranches(),
                        Double.POSITIVE_INFINITY
                    )
                );
            }
        }

        if (stage1 == null || stage1.bestSolution() == null || stage1Phases == null || stage2 == null || !stage2.success()) {
            return new Infeasible(
                InfeasibleReason.channelBootstrapCycle,
                query.targets().keySet(),
                lastStage2Conflicts,
                List.of(),
                new PlanMetrics(totalFlowSolveMicros, totalProvisioningMicros, 0L, accumulatedPivots, accumulatedCutRounds, 0, 0, Double.POSITIVE_INFINITY)
            );
        }

        // Stage 3: Pure deterministic Tarjan-SCC schedule + exact integer emission + independent verification.
        long t3Start = System.nanoTime();
        ExecutionGraph executionGraph;
        try {
            executionGraph = DeterministicPlanScheduler.schedulePlanned(
                world,
                stage2,
                stage1Phases,
                targetDemandsByGlobal
            );
        } catch (SchedulingInfeasibleException ex) {
            long schedulingMicros = (System.nanoTime() - t3Start) / 1_000L;
            return new Infeasible(
                InfeasibleReason.lpInfeasible,
                query.targets().keySet(),
                List.of(),
                List.of(),
                new PlanMetrics(
                    totalFlowSolveMicros,
                    totalProvisioningMicros,
                    schedulingMicros,
                    accumulatedPivots,
                    accumulatedCutRounds,
                    stage1.coneResources(),
                    stage1.coneBranches(),
                    Double.POSITIVE_INFINITY
                ),
                List.of(ex.getMessage() != null ? ex.getMessage() : "Stage 3 scheduling infeasible")
            );
        }
        VerificationCertificate cert = PlanVerifier.verify(world, executionGraph, targetDemandsByGlobal);
        long schedulingMicros = (System.nanoTime() - t3Start) / 1_000L;
        if (!cert.valid()) {
            return new Infeasible(
                InfeasibleReason.lpInfeasible,
                query.targets().keySet(),
                List.of(),
                List.of(),
                new PlanMetrics(
                    totalFlowSolveMicros,
                    totalProvisioningMicros,
                    schedulingMicros,
                    accumulatedPivots,
                    accumulatedCutRounds,
                    stage1.coneResources(),
                    stage1.coneBranches(),
                    Double.POSITIVE_INFINITY
                ),
                cert.violations()
            );
        }

        PlanMetrics metrics = new PlanMetrics(
            totalFlowSolveMicros,
            totalProvisioningMicros,
            schedulingMicros,
            accumulatedPivots,
            accumulatedCutRounds,
            stage1.coneResources(),
            stage1.coneBranches(),
            stage1.bestSolution().honestTotalCost()
        );
        Solved solved = new Solved(executionGraph, stage1.highlightedForks(), metrics);

        // Hybrid human-in-the-loop pause: if close channel routes or early-stop fired, pause and hand
        // the structured DecisionFork + best-so-far preview back to the caller!
        if (stage1.pauseReason() != null && stage1.primaryFork() != null && query.allowInteractivePause()) {
            return new NeedsDecision(
                stage1.pauseReason(),
                stage1.primaryFork(),
                stage1.highlightedForks(),
                Optional.of(solved),
                metrics
            );
        }

        return solved;
    }

    private record Stage1IntegerClosureResult(
        boolean success,
        List<PlannedFlowPhase> orderedPhases,
        int extraPivots,
        String failureMessage
    ) {}

    private static Stage1IntegerClosureResult planAndCloseStage1IntegerPhases(
        ResolvedWorldView world,
        FlowSolution primarySol,
        Map<Integer, Long> targetDemandsByGlobal,
        Set<CompiledRecipeKey> sessionBannedRecipes,
        Set<ChannelKey> maskedChannels
    ) {
        PurifiedRecipeGraph graph = world.graph();
        Int2LongOpenHashMap workingStock = new Int2LongOpenHashMap();
        for (int g = 0; g < graph.resourceCount(); g++) {
            long s = world.resourceStatus(g).stockAmount();
            if (s > 0L) {
                workingStock.put(g, s);
            }
        }
        PlannedFlowPhase primaryPlanned = DeterministicPlanScheduler.planFlowPhase(
            world,
            primarySol,
            targetDemandsByGlobal,
            workingStock,
            new Int2LongOpenHashMap()
        );
        List<PlannedFlowPhase> reversePhases = new ArrayList<>(2);
        reversePhases.add(primaryPlanned);
        deductStock(workingStock, primaryPlanned.exactStockConsumedByGlobal());

        Map<Integer, Long> pendingShortfalls = primaryPlanned.uncoveredNonBaseShortfallsByGlobal();
        int extraPivots = 0;
        for (int round = 0; round < maxStage1IntegerShortfallRounds && !pendingShortfalls.isEmpty(); round++) {
            ConePolicy supPolicy = ConePolicy.forFlowSolveWithStockOverride(
                world.strategy().allowBuildNewChannels(),
                sessionBannedRecipes,
                maskedChannels,
                workingStock
            );
            ActiveCone supCone = ProductionConeBuilder.build(world, pendingShortfalls, supPolicy);
            FlowSolution supSol = ConsumableFlowSolver.solveFlat(supCone, world.strategy());
            if (supSol == null) {
                int firstG = pendingShortfalls.keySet().iterator().next();
                return new Stage1IntegerClosureResult(
                    false,
                    List.of(),
                    extraPivots,
                    "No feasible producer for integer shortfall of " + graph.resourceOf(firstG).displayId()
                );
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
            int firstG = pendingShortfalls.keySet().iterator().next();
            return new Stage1IntegerClosureResult(
                false,
                List.of(),
                extraPivots,
                "Exceeded integer shortfall closure rounds on " + graph.resourceOf(firstG).displayId()
            );
        }
        Collections.reverse(reversePhases);
        return new Stage1IntegerClosureResult(true, List.copyOf(reversePhases), extraPivots, "");
    }

    private static Set<ChannelKey> extractStage1BlockingChannels(
        List<PlannedFlowPhase> stage1Phases,
        List<ChannelCycleConflict> conflicts,
        ResolvedWorldView world
    ) {
        Set<ChannelKey> conflictKeys = new LinkedHashSet<>();
        for (ChannelCycleConflict c : conflicts) {
            conflictKeys.add(c.channel());
            conflictKeys.addAll(c.conflictingChannels());
        }
        Set<ChannelKey> cuts = new LinkedHashSet<>(conflictKeys);

        // Also mask any Stage 1 unowned channel whose transitive prerequisites include a conflicting channel!
        Set<ChannelKey> stage1Unowned = new LinkedHashSet<>();
        for (PlannedFlowPhase pp : stage1Phases) {
            for (ChannelKey ck : pp.neededChannels().keySet()) {
                ChannelStatus st = world.channelStatus(ck).orElse(null);
                if (st != null && !st.isOwned()) {
                    stage1Unowned.add(ck);
                }
            }
        }
        for (ChannelKey ck : stage1Unowned) {
            if (conflictKeys.contains(ck) || dependsTransitivelyOnAny(ck, conflictKeys, world)) {
                cuts.add(ck);
            }
        }
        return cuts;
    }

    private static boolean dependsTransitivelyOnAny(
        ChannelKey root,
        Set<ChannelKey> targets,
        ResolvedWorldView world
    ) {
        ArrayDeque<ChannelKey> q = new ArrayDeque<>();
        Set<ChannelKey> visited = new LinkedHashSet<>();
        q.add(root);
        visited.add(root);
        while (!q.isEmpty()) {
            ChannelKey cur = q.poll();
            Provisionable spec = world.provisionableSpecOf(cur).orElse(null);
            if (spec == null) {
                continue;
            }
            for (ChannelKey prereq : spec.prerequisiteChannels()) {
                if (targets.contains(prereq)) {
                    return true;
                }
                if (visited.add(prereq)) {
                    q.add(prereq);
                }
            }
        }
        return false;
    }

    private static void deductStock(Int2LongOpenHashMap stock, Map<Integer, Long> consumed) {
        for (Map.Entry<Integer, Long> e : consumed.entrySet()) {
            int g = e.getKey();
            long cur = stock.getOrDefault(g, 0L);
            stock.put(g, Math.max(0L, cur - e.getValue()));
        }
    }
}
