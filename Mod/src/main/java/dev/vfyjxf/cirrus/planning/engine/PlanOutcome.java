package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Unified result returned by {@link CirrusPlanningEngine}.
 */
public sealed interface PlanOutcome
        permits PlanOutcome.Solved, PlanOutcome.NeedsDecision, PlanOutcome.Infeasible {

    enum PauseReason {
        /** Distinct channel routes are within {@code StrategyConfig.closeCostRatioThreshold()}. */
        closeChannelRoutes,
        /** Stage 1 cut rounds reached {@code StrategyConfig.maxCutRounds()}. */
        cutRoundsExceeded,
        /** Elapsed planning time exceeded {@code StrategyConfig.softTimeLimitMs()}. */
        softTimeLimitExceeded,
        /** Target is blocked by minimal unreachable source SCC(s) requiring human confirmation. */
        unreachableSourceBlocker
    }

    enum InfeasibleReason {
        /** Target resource does not exist in graph or is unreachable under current world snapshot. */
        unreachableTarget,
        /** Required new channel cannot be bootstrapped due to mutual interlock or dependence on primary target. */
        channelBootstrapCycle,
        /** Target requires building a new channel while {@code allowBuildNewChannels == false}. */
        buildingDisallowed,
        /** LP formulation proved infeasible after exhausting admissible routes. */
        lpInfeasible,
        /** Hard solver budget exceeded. */
        budgetExceeded
    }

    record ChannelCycleConflict(
        ChannelKey channel,
        ComponentStackKey channelItem,
        Set<ChannelKey> conflictingChannels,
        Set<ComponentStackKey> conflictingTargets
    ) {
        public ChannelCycleConflict {
            Objects.requireNonNull(channel, "channel");
            Objects.requireNonNull(channelItem, "channelItem");
            Objects.requireNonNull(conflictingChannels, "conflictingChannels");
            Objects.requireNonNull(conflictingTargets, "conflictingTargets");
            conflictingChannels = Set.copyOf(conflictingChannels);
            conflictingTargets = Set.copyOf(conflictingTargets);
        }
    }

    record PlanMetrics(
        long flowSolveMicros,
        long provisioningMicros,
        long schedulingMicros,
        int lpPivotsTotal,
        int cutRounds,
        int coneResources,
        int coneBranches,
        double honestTotalCost
    ) {
        public long totalMicros() {
            return flowSolveMicros + provisioningMicros + schedulingMicros;
        }
    }

    PlanMetrics metrics();

    record Solved(
        ExecutionGraph plan,
        List<DecisionFork> highlightedForks,
        PlanMetrics metrics
    ) implements PlanOutcome {
        public Solved {
            Objects.requireNonNull(plan, "plan");
            Objects.requireNonNull(highlightedForks, "highlightedForks");
            Objects.requireNonNull(metrics, "metrics");
            highlightedForks = List.copyOf(highlightedForks);
        }
    }

    record NeedsDecision(
        PauseReason reason,
        DecisionFork primaryFork,
        List<DecisionFork> allForks,
        Optional<Solved> bestSoFarPreview,
        PlanMetrics metrics
    ) implements PlanOutcome {
        public NeedsDecision {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(primaryFork, "primaryFork");
            Objects.requireNonNull(allForks, "allForks");
            Objects.requireNonNull(bestSoFarPreview, "bestSoFarPreview");
            Objects.requireNonNull(metrics, "metrics");
            allForks = List.copyOf(allForks);
        }
    }

    record Infeasible(
        InfeasibleReason reason,
        Set<ComponentStackKey> unmetTargets,
        List<ChannelCycleConflict> cycleConflicts,
        List<ChannelKey> missingUnbuildableChannels,
        PlanMetrics metrics,
        List<String> verificationViolations
    ) implements PlanOutcome {
        public Infeasible(
            InfeasibleReason reason,
            Set<ComponentStackKey> unmetTargets,
            List<ChannelCycleConflict> cycleConflicts,
            List<ChannelKey> missingUnbuildableChannels,
            PlanMetrics metrics
        ) {
            this(reason, unmetTargets, cycleConflicts, missingUnbuildableChannels, metrics, List.of());
        }

        public Infeasible {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(unmetTargets, "unmetTargets");
            Objects.requireNonNull(cycleConflicts, "cycleConflicts");
            Objects.requireNonNull(missingUnbuildableChannels, "missingUnbuildableChannels");
            Objects.requireNonNull(metrics, "metrics");
            Objects.requireNonNull(verificationViolations, "verificationViolations");
            unmetTargets = Set.copyOf(unmetTargets);
            cycleConflicts = List.copyOf(cycleConflicts);
            missingUnbuildableChannels = List.copyOf(missingUnbuildableChannels);
            verificationViolations = List.copyOf(verificationViolations);
        }
    }
}
