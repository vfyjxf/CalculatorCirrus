package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolveOutcome;
import dev.vfyjxf.cirrus.planning.engine.FacilityProvisioner.ProvisioningOutcome;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.InfeasibleReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.NeedsDecision;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PauseReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PlanMetrics;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.engine.UnreachableBlockerAnalyzer.BlockerAnalysis;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;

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

        // Stage 1: Consumable flow LP + honest 100% channel cost comparison + route probing.
        long t1Start = System.nanoTime();
        FlowSolveOutcome stage1 = ConsumableFlowSolver.solveConsumableFlow(
            world,
            targetDemandsByGlobal,
            query.sessionBannedRecipes(),
            query.allowInteractivePause()
        );
        long flowSolveMicros = (System.nanoTime() - t1Start) / 1_000L;

        if (!stage1.feasible() || stage1.bestSolution() == null) {
            if (stage1.pauseReason() != null && stage1.primaryFork() != null && query.allowInteractivePause()) {
                PlanMetrics m = new PlanMetrics(
                    flowSolveMicros,
                    0L,
                    0L,
                    stage1.totalPivots(),
                    stage1.cutRounds(),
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
            InfeasibleReason reason = stage1.terminalLpStatus() == Status.budgetExceeded
                    ? InfeasibleReason.budgetExceeded
                    : InfeasibleReason.lpInfeasible;
            return new Infeasible(
                reason,
                query.targets().keySet(),
                List.of(),
                List.of(),
                new PlanMetrics(
                    flowSolveMicros,
                    0L,
                    0L,
                    stage1.totalPivots(),
                    stage1.cutRounds(),
                    stage1.coneResources(),
                    stage1.coneBranches(),
                    Double.POSITIVE_INFINITY
                )
            );
        }

        // Stage 2: One-shot flat non-recursive facility provisioning.
        long t2Start = System.nanoTime();
        ProvisioningOutcome stage2 = FacilityProvisioner.provision(
            world,
            stage1.bestSolution(),
            targetDemandsByGlobal
        );
        long provisioningMicros = (System.nanoTime() - t2Start) / 1_000L;

        if (!stage2.success()) {
            return new Infeasible(
                InfeasibleReason.channelBootstrapCycle,
                query.targets().keySet(),
                stage2.cycleConflicts(),
                List.of(),
                new PlanMetrics(
                    flowSolveMicros,
                    provisioningMicros,
                    0L,
                    stage1.totalPivots() + stage2.lpPivots(),
                    stage1.cutRounds(),
                    stage1.coneResources(),
                    stage1.coneBranches(),
                    Double.POSITIVE_INFINITY
                )
            );
        }

        // Stage 3: Pure deterministic topological schedule + exact integer batch rounding.
        long t3Start = System.nanoTime();
        ExecutionGraph executionGraph = DeterministicPlanScheduler.schedule(
            world,
            stage2,
            stage1.bestSolution(),
            targetDemandsByGlobal
        );
        long schedulingMicros = (System.nanoTime() - t3Start) / 1_000L;

        PlanMetrics metrics = new PlanMetrics(
            flowSolveMicros,
            provisioningMicros,
            schedulingMicros,
            stage1.totalPivots() + stage2.lpPivots(),
            stage1.cutRounds(),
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
}
