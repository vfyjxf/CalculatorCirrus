package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.WorldSourceProvenance;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolveResult;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SparseLpProblem;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionOption;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionWriteback;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.ForkKind;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PauseReason;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeAction;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeInputSlot;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeOutputSlot;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConePolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.QuarantinedEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.QuarantineBucket;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode.TargetThroughputRate;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Stage 1 consumable-flow LP solver backed by {@link RevisedSimplexSolver}.
 *
 * <p>Core guarantees:
 * <ul>
 *     <li>Main LP optimizes consumable material flows only; new channels pay <b>100% honest full
 *         setup cost</b> for the current task (zero hidden pre-preparation cheating).</li>
 *     <li>Dedicated stock-budget rows isolate stock-only overlays (R4 unpacking, R5/P7 mass-sinks
 *         and recycling) so crafted flow can never re-enter them and stock can never be double-spent.</li>
 *     <li>Bounded non-recursive cut rounds and soft time limits trigger immediate human-in-the-loop
 *         handoff ({@link PauseReason}) instead of unbounded spinning.</li>
 *     <li>Compares competing channel routes (including an explicit owned-channels-only baseline and
 *         alternative-channel fork probes) by exact honest total cost, pausing when competing routes
 *         are within {@link StrategyConfig#closeCostRatioThreshold()} (default 15%).</li>
 * </ul>
 */
public final class ConsumableFlowSolver {

    private static final double flowEps = 1e-6;
    private static final double decodePrimalEps = 1e-10;
    private static final double stockUseCost = 1e-6;
    private static final double tagRoutePreferredCost = 1e-7;
    private static final double tagRouteNormalCost = 1e-5;
    private static final double surplusPenalty = 1e-4;
    private static final double baseStepUnitCost = 0.25;
    private static final double preferredSystemDiscount = 0.85;
    private static final double pinnedStepCostFloor = 1e-4;
    private static final int maxFixedChargeBranchNodes = 16;
    private static final int maxFractionalRefinementRounds = 2;

    private ConsumableFlowSolver() {}

    /**
     * Concrete continuous flow solution over an {@link ActiveCone} with exact honest cost accounting.
     */
    public record FlowSolution(
        ActiveCone cone,
        Map<Integer, Double> actionFlows,
        Map<Integer, Double> stockConsumed,
        Map<Integer, Double> baseAcquired,
        Map<Integer, Map<Integer, Double>> tagRouteFlowsByPool,
        List<TagPoolDef> tagPools,
        Map<Integer, Integer> actionSlotToPoolIndex,
        Set<ChannelKey> unownedChannelsUsed,
        double materialAndStepCost,
        double honestChannelSetupCost,
        double honestTotalCost,
        int lpPivots
    ) {
        public Set<ChannelKey> allChannelsUsed() {
            Set<ChannelKey> all = new LinkedHashSet<>();
            for (Integer aid : actionFlows.keySet()) {
                for (ReusableChannel ch : cone.actions().get(aid).requiredChannels()) {
                    all.add(ch.key());
                }
            }
            return all;
        }
    }

    public record TagPoolDef(
        int poolIndex,
        int rowIndex,
        Optional<TagKey<?>> tag,
        int[] localCandidates,
        boolean stockOnly
    ) {
        public TagPoolDef(
            int poolIndex,
            int rowIndex,
            Optional<TagKey<?>> tag,
            int[] localCandidates
        ) {
            this(poolIndex, rowIndex, tag, localCandidates, false);
        }

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public TagPoolDef {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(localCandidates, "localCandidates");
        }
    }

    public record FlowSolveOutcome(
        @Nullable FlowSolution bestSolution,
        List<FlowSolution> distinctRouteCandidates,
        @Nullable PauseReason pauseReason,
        @Nullable DecisionFork primaryFork,
        List<DecisionFork> highlightedForks,
        Status terminalLpStatus,
        int totalPivots,
        int cutRounds,
        int coneResources,
        int coneBranches
    ) {
        public boolean feasible() {
            return bestSolution != null;
        }
    }

    /**
     * Full Stage 1 solve: primary flow optimization + honest channel cost verification +
     * owned-only &amp; alternative-channel probing + close-cost / early-stop fork detection.
     */
    public static FlowSolveOutcome solveConsumableFlow(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        Set<CompiledRecipeKey> sessionBannedRecipes,
        boolean allowInteractivePause
    ) {
        return solveConsumableFlow(
            world,
            targetDemandsByGlobalRes,
            sessionBannedRecipes,
            Set.of(),
            allowInteractivePause
        );
    }

    public static FlowSolveOutcome solveConsumableFlow(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        Set<CompiledRecipeKey> sessionBannedRecipes,
        Set<ChannelKey> extraMaskedChannels,
        boolean allowInteractivePause
    ) {
        StrategyConfig strategy = world.strategy();
        long startNanos = System.nanoTime();
        long softLimitNanos = strategy.softTimeLimitMs() * 1_000_000L;

        int totalPivots = 0;
        int totalCutRounds = 0;

        // 1. Primary solve with compact pruned cone; if infeasible and pruning was active, widen once cleanly.
        ConePolicy primaryPolicy = ConePolicy.forFlowSolve(
            strategy.allowBuildNewChannels(),
            sessionBannedRecipes,
            extraMaskedChannels
        );
        ActiveCone primaryCone = ProductionConeBuilder.build(world, targetDemandsByGlobalRes, primaryPolicy);
        SingleSolveOutcome primaryOut = solveConeWithCutsAndHonestRefinement(
            primaryCone,
            strategy,
            startNanos,
            softLimitNanos,
            true
        );
        totalPivots += primaryOut.pivots;
        totalCutRounds += primaryOut.cutRounds;

        if (primaryOut.solution == null
                && primaryOut.earlyStopReason == null
                && primaryPolicy.aggressiveCostPruning()
                && !isSoftTimeExceeded(startNanos, softLimitNanos)) {
            ConePolicy widePolicy = ConePolicy.forFlowSolve(
                strategy.allowBuildNewChannels(),
                sessionBannedRecipes,
                extraMaskedChannels,
                false
            );
            ActiveCone wideCone = ProductionConeBuilder.build(world, targetDemandsByGlobalRes, widePolicy);
            SingleSolveOutcome wideOut = solveConeWithCutsAndHonestRefinement(
                wideCone,
                strategy,
                startNanos,
                softLimitNanos,
                true
            );
            totalPivots += wideOut.pivots;
            totalCutRounds += wideOut.cutRounds;
            if (wideOut.solution != null || wideOut.earlyStopReason != null) {
                primaryCone = wideCone;
                primaryOut = wideOut;
            }
        }

        List<FlowSolution> candidates = new ArrayList<>(4);
        if (primaryOut.solution != null) {
            candidates.add(primaryOut.solution);
        }

        // Early-stop check (cut rounds or soft time limit exceeded).
        if (primaryOut.earlyStopReason != null) {
            List<DecisionFork> forks = buildForks(world, targetDemandsByGlobalRes, candidates, ForkKind.earlyStopChoice);
            DecisionFork primaryFork = forks.isEmpty()
                    ? buildFallbackEarlyStopFork(world, primaryCone, targetDemandsByGlobalRes, candidates)
                    : forks.get(0);
            List<DecisionFork> effectiveForks = !forks.isEmpty()
                    ? forks
                    : (primaryFork != null ? List.of(primaryFork) : List.of());
            return new FlowSolveOutcome(
                primaryOut.solution,
                List.copyOf(candidates),
                allowInteractivePause ? primaryOut.earlyStopReason : null,
                primaryFork,
                effectiveForks,
                primaryOut.status,
                totalPivots,
                totalCutRounds,
                primaryCone.resourceCount(),
                primaryCone.actions().size()
            );
        }

        if (primaryOut.solution == null) {
            return new FlowSolveOutcome(
                null,
                List.of(),
                null,
                null,
                List.of(),
                primaryOut.status,
                totalPivots,
                totalCutRounds,
                primaryCone.resourceCount(),
                primaryCone.actions().size()
            );
        }

        // 2. Owned-Channels-Only baseline probe whenever primary solution uses any unowned channel.
        //    Ensures 100% honest comparison against zero-setup routes!
        FlowSolution primarySol = primaryOut.solution;
        if (!primarySol.unownedChannelsUsed().isEmpty() && !isSoftTimeExceeded(startNanos, softLimitNanos)) {
            ConePolicy ownedOnlyPolicy = ConePolicy.forFlowSolve(false, sessionBannedRecipes, extraMaskedChannels);
            ActiveCone ownedCone = ProductionConeBuilder.build(world, targetDemandsByGlobalRes, ownedOnlyPolicy);
            SingleSolveOutcome ownedOut = solveConeWithCutsAndHonestRefinement(
                ownedCone,
                strategy,
                startNanos,
                softLimitNanos,
                false
            );
            totalPivots += ownedOut.pivots;
            if (ownedOut.solution != null && isDistinctRoute(ownedOut.solution, candidates)) {
                candidates.add(ownedOut.solution);
            }
        }

        // 3. Alternative-channel route probe: mask primary solution's dominant channel (or top multi-branch recipe)
        //    to discover close competing routes for human-in-the-loop fork highlighting / pausing.
        if (!isSoftTimeExceeded(startNanos, softLimitNanos)) {
            FlowSolution bestSoFar = selectBestByHonestCost(candidates);
            ProbeExclusion exclusion = chooseAlternativeProbeExclusion(bestSoFar, targetDemandsByGlobalRes);
            if (exclusion != null) {
                Set<CompiledRecipeKey> probeMaskedRecs = new LinkedHashSet<>(sessionBannedRecipes);
                probeMaskedRecs.addAll(exclusion.maskedRecipes);
                Set<ChannelKey> probeMaskedChs = new LinkedHashSet<>(extraMaskedChannels);
                probeMaskedChs.addAll(exclusion.maskedChannels);
                ConePolicy altPolicy = ConePolicy.forFlowSolve(
                    strategy.allowBuildNewChannels(),
                    probeMaskedRecs,
                    probeMaskedChs
                );
                ActiveCone altCone = ProductionConeBuilder.build(world, targetDemandsByGlobalRes, altPolicy);
                SingleSolveOutcome altOut = solveConeWithCutsAndHonestRefinement(
                    altCone,
                    strategy,
                    startNanos,
                    softLimitNanos,
                    true
                );
                totalPivots += altOut.pivots;
                if (altOut.solution != null && isDistinctRoute(altOut.solution, candidates)) {
                    candidates.add(altOut.solution);
                }
            }
        }

        // 4. Rank all distinct discovered routes: honor explicit user-pinned routes first, then
        //    strictly by EXACT honest total cost!
        candidates.sort(
            Comparator.comparingInt(ConsumableFlowSolver::pinnedActionCount).reversed()
                    .thenComparingDouble(FlowSolution::honestTotalCost)
        );
        FlowSolution winner = candidates.get(0);

        // 5. Strict Pareto filtering, upstream divergence attribution, and structured fork construction:
        //    - Eliminates strictly dominated alternatives (zero false pauses on dominated setups).
        //    - Filters trivial 0-setup identical-material ties and absurd >150% non-Pareto highlights.
        //    - Surfaces hidden-time / opt-in exotic shortcuts (e.g. bee centrifuge) and heavy (>=3)
        //      facility-readiness confirmations cleanly without silently hijacking normal routes.
        PauseReason pauseReason = null;
        DecisionFork primaryFork = null;
        List<DecisionFork> forks = new ArrayList<>(2);

        List<RouteTraits> rankedTraits = new ArrayList<>(candidates.size());
        for (FlowSolution sol : candidates) {
            rankedTraits.add(extractRouteTraits(world, sol));
        }
        List<RouteTraits> paretoTraits = filterParetoAndNoise(rankedTraits);
        RouteTraits winnerTraits = rankedTraits.get(0);
        boolean winnerPinnedByUser = pinnedActionCount(winner) > 0;

        if (paretoTraits.size() >= 2) {
            RouteTraits best = paretoTraits.get(0);
            RouteTraits runnerUp = paretoTraits.get(1);
            boolean channelDivergence = !best.sol.allChannelsUsed().equals(runnerUp.sol.allChannelsUsed())
                    || !best.sol.unownedChannelsUsed().equals(runnerUp.sol.unownedChannelsUsed());
            boolean sourceBoundaryTradeoff = best.unpromotedLeaves.size() != runnerUp.unpromotedLeaves.size()
                    || best.usesHiddenTimeOrExotic != runnerUp.usesHiddenTimeOrExotic;
            double gap = relativeCostGap(best.sol.honestTotalCost(), runnerUp.sol.honestTotalCost());

            boolean closeRoutes = !winnerPinnedByUser
                    && (channelDivergence || sourceBoundaryTradeoff)
                    && gap <= strategy.closeCostRatioThreshold();
            boolean heavySetupTradeoff = best.sol.unownedChannelsUsed().size() >= 3
                    && runnerUp.sol.unownedChannelsUsed().size() < best.sol.unownedChannelsUsed().size();

            ForkKind kind;
            if (sourceBoundaryTradeoff && (closeRoutes || best.usesHiddenTimeOrExotic)) {
                kind = ForkKind.sourceBoundaryChoice;
            } else if (closeRoutes) {
                kind = ForkKind.closeChannelRoutes;
            } else if (heavySetupTradeoff) {
                kind = ForkKind.facilityReadinessCheck;
            } else {
                kind = ForkKind.highlightedAlternative;
            }

            List<RouteTraits> forkEntries = filterHighlightNoise(paretoTraits, kind);
            if (forkEntries.size() >= 2) {
                List<FlowSolution> forkSolutions = new ArrayList<>(forkEntries.size());
                for (RouteTraits rt : forkEntries) {
                    forkSolutions.add(rt.sol);
                }
                List<DecisionFork> built = buildForks(world, targetDemandsByGlobalRes, forkSolutions, kind);
                forks.addAll(built);
                if (!built.isEmpty()) {
                    primaryFork = built.get(0);
                }
                boolean shouldPause = allowInteractivePause
                        && primaryFork != null
                        && !winnerPinnedByUser
                        && (closeRoutes || (kind == ForkKind.sourceBoundaryChoice && best.usesHiddenTimeOrExotic));
                if (shouldPause) {
                    pauseReason = PauseReason.closeChannelRoutes;
                }
            }
        }

        // Non-blocking opt-in exotic / hidden-time shortcut offer (e.g. Productive Bees centrifuge vs full craft)
        // when the player has not opted in and the normal route is non-trivial.
        if (forks.isEmpty() && !strategy.allowExoticTransmutation()) {
            DecisionFork exoticOffer = buildOptInExoticShortcutFork(world, targetDemandsByGlobalRes, winnerTraits);
            if (exoticOffer != null) {
                forks.add(exoticOffer);
                if (primaryFork == null) {
                    primaryFork = exoticOffer;
                }
            }
        }

        // Non-blocking heavy facility-readiness confirmation when winning route builds >= 3 new channels
        // with no lighter alternative found (lets the player one-click "I already own these facilities").
        if (forks.isEmpty() && winner.unownedChannelsUsed().size() >= 3 && !winnerPinnedByUser) {
            DecisionFork readinessFork = buildHeavyFacilityReadinessFork(world, targetDemandsByGlobalRes, winnerTraits);
            if (readinessFork != null) {
                forks.add(readinessFork);
                if (primaryFork == null) {
                    primaryFork = readinessFork;
                }
            }
        }

        return new FlowSolveOutcome(
            winner,
            List.copyOf(candidates),
            pauseReason,
            primaryFork,
            List.copyOf(forks),
            Status.optimal,
            totalPivots,
            totalCutRounds,
            primaryCone.resourceCount(),
            primaryCone.actions().size()
        );
    }

    /**
     * Flat non-recursive single LP solve used by Stage 2 facility provisioning (no channel probes,
     * no interactive pause, strictly honoring allowed channels and remaining stock).
     */
    public static @Nullable FlowSolution solveFlat(ActiveCone cone, StrategyConfig strategy) {
        long startNanos = System.nanoTime();
        long hardNanos = Math.max(strategy.softTimeLimitMs() * 2L, 2_000L) * 1_000_000L;
        SingleSolveOutcome out = solveConeWithCutsAndHonestRefinement(cone, strategy, startNanos, hardNanos, false);
        return out.solution;
    }

    //region LP construction, cuts, and honest refinement

    private record SingleSolveOutcome(
        @Nullable FlowSolution solution,
        Status status,
        @Nullable PauseReason earlyStopReason,
        int pivots,
        int cutRounds
    ) {}

    private static SingleSolveOutcome solveConeWithCutsAndHonestRefinement(
        ActiveCone cone,
        StrategyConfig strategy,
        long startNanos,
        long softLimitNanos,
        boolean performHonestRefinement
    ) {
        if (cone.resourceCount() == 0) {
            return new SingleSolveOutcome(null, Status.infeasible, null, 0, 0);
        }

        IntOpenHashSet cutActions = new IntOpenHashSet();
        List<ExternalSeedConstraint> externalSeeds = new ArrayList<>(2);
        int totalPivots = 0;
        int cutRounds = 0;
        int maxCuts = strategy.maxCutRounds();
        FlowSolution bestHonest = null;

        while (true) {
            if (cutRounds > 0 && isSoftTimeExceeded(startNanos, softLimitNanos)) {
                return new SingleSolveOutcome(
                    bestHonest,
                    Status.budgetExceeded,
                    PauseReason.softTimeLimitExceeded,
                    totalPivots,
                    cutRounds
                );
            }

            BuiltLp lp = buildSparseLp(cone, strategy, cutActions, null, externalSeeds);
            long softBudgetNanos = softLimitNanos > 0L ? softLimitNanos : 3_000_000_000L;
            long hardBudgetNanos = Math.max(softBudgetNanos * 3L, 5_000_000_000L);
            WorkBudget budget = new WorkBudget(
                startNanos,
                softBudgetNanos,
                hardBudgetNanos,
                Math.max(100_000L, (long) lp.problem.numCols() * 50L)
            );
            SolveResult res = RevisedSimplexSolver.solve(lp.problem, null, budget);
            totalPivots += res.pivots();

            if (res.status() == Status.unbounded) {
                int victim = findUnboundedRayVictim(cone, lp, res.ray(), cutActions);
                if (victim < 0 || !cutActions.add(victim)) {
                    return new SingleSolveOutcome(bestHonest, Status.unbounded, null, totalPivots, cutRounds);
                }
                cutRounds++;
                if (cutRounds >= maxCuts) {
                    return new SingleSolveOutcome(
                        bestHonest,
                        Status.unbounded,
                        PauseReason.cutRoundsExceeded,
                        totalPivots,
                        cutRounds
                    );
                }
                continue;
            }

            if (res.status() != Status.optimal) {
                PauseReason stop = res.status() == Status.budgetExceeded ? PauseReason.softTimeLimitExceeded : null;
                return new SingleSolveOutcome(bestHonest, res.status(), stop, totalPivots, cutRounds);
            }

            FlowSolution sol = decodeSolution(cone, lp, res.primal(), res.pivots(), strategy);

            // Detect residual zero-external-input positive cycles per disjoint SCC:
            // - Cut 1 provably-safe victim per disjoint exploit SCC in the same round (never breaking target reachability).
            // - For mandatory working-capital / seed-bootstrappable cycles with no safe cut, inject an external-supply
            //   LP lower-bound constraint so the seed is produced/acquired from OUTSIDE the cycle.
            // - If a cycle is completely ungrounded (neither safe cut nor external entry in cone), reject as infeasible.
            CycleResolution cycleRes = analyzeZeroExternalInputCycles(sol, cutActions, externalSeeds);
            if (cycleRes.ungrounded) {
                return new SingleSolveOutcome(bestHonest, Status.infeasible, null, totalPivots, cutRounds);
            }
            boolean madeChange = false;
            for (int i = 0; i < cycleRes.victimsToCut.size(); i++) {
                if (cutActions.add(cycleRes.victimsToCut.getInt(i))) {
                    madeChange = true;
                }
            }
            if (!cycleRes.additionalExternalSeeds.isEmpty()) {
                externalSeeds.addAll(cycleRes.additionalExternalSeeds);
                madeChange = true;
            }
            if (madeChange) {
                cutRounds++;
                if (cutRounds >= maxCuts) {
                    return new SingleSolveOutcome(
                        bestHonest != null ? bestHonest : sol,
                        Status.optimal,
                        PauseReason.cutRoundsExceeded,
                        totalPivots,
                        cutRounds
                    );
                }
                continue;
            }

            bestHonest = pickBetterHonest(bestHonest, sol);

            // Principled Fixed-Charge Branch-and-Bound over unowned channel subsets (replaces brittle IRLS),
            // warm-started from the current Simplex basis, followed by fractional-batch overhang refinement if needed.
            if (performHonestRefinement && !cone.unownedChannelBuildCosts().isEmpty() && !isSoftTimeExceeded(startNanos, softLimitNanos)) {
                FixedChargeResult fcRes = solveFixedChargeBranchAndBound(
                    cone,
                    lp,
                    strategy,
                    budget,
                    res.basis(),
                    startNanos,
                    softLimitNanos,
                    bestHonest
                );
                totalPivots += fcRes.pivots;
                bestHonest = pickBetterHonest(bestHonest, fcRes.bestSolution);
            }

            if (performHonestRefinement && bestHonest != null && hasSignificantFractionalOverhang(bestHonest)) {
                WarmStartBasis warm = res.basis();
                FlowSolution prev = bestHonest;
                for (int round = 0; round < maxFractionalRefinementRounds; round++) {
                    if (isSoftTimeExceeded(startNanos, softLimitNanos)) {
                        break;
                    }
                    Map<ChannelKey, Double> observedChannelFlow = computeObservedChannelFlow(prev);
                    Map<Integer, Double> fractionalSurcharge = computeFractionalOverhangSurcharge(prev, strategy);
                    double[] updatedCost = computeColumnCosts(cone, lp, strategy, observedChannelFlow, fractionalSurcharge);
                    SparseLpProblem reweighted = new SparseLpProblem(
                        lp.problem.numRows(),
                        lp.problem.numCols(),
                        lp.problem.colStart(),
                        lp.problem.rowIdx(),
                        lp.problem.values(),
                        lp.problem.rhs(),
                        updatedCost,
                        lp.problem.upperBound()
                    );
                    SolveResult nextRes = RevisedSimplexSolver.solve(reweighted, warm, budget);
                    totalPivots += nextRes.pivots();
                    if (nextRes.status() != Status.optimal) {
                        break;
                    }
                    FlowSolution nextSol = decodeSolution(cone, lp, nextRes.primal(), nextRes.pivots(), strategy);
                    if (hasZeroExternalInputCycle(nextSol)) {
                        break;
                    }
                    bestHonest = pickBetterHonest(bestHonest, nextSol);
                    warm = nextRes.basis();
                    if (nextSol.actionFlows().keySet().equals(prev.actionFlows().keySet())
                            && Math.abs(nextSol.honestTotalCost() - prev.honestTotalCost()) <= 1e-4) {
                        break;
                    }
                    prev = nextSol;
                }
            }

            return new SingleSolveOutcome(bestHonest, Status.optimal, null, totalPivots, cutRounds);
        }
    }

    private record FixedChargeResult(FlowSolution bestSolution, int pivots) {}

    private record FixedChargeNode(
        Set<ChannelKey> committed,
        Set<ChannelKey> forbidden,
        double lowerBound,
        double relaxationVarCost,
        FlowSolution relaxationSol,
        @Nullable WarmStartBasis basis
    ) {}

    /**
     * Exact best-first Fixed-Charge Branch-and-Bound over unowned channel subsets using valid LP
     * relaxation lower bounds ({@code varCost_opt(F) + deduplicatedSetup(C)}).
     *
     * <p>Because the relaxation LP sets undecided channel marginal charges to {@code 0.0}:
     * <ul>
     *     <li>The {@code Commit(c*)} child inherits the parent's LP optimum in {@code O(1)} without
     *         re-solving, tightening {@code lb = varCost + deduplicatedSetup(C ∪ {c*})}.</li>
     *     <li>The {@code Exclude(c*)} child zeroes upper bounds of actions requiring {@code c*} on the
     *         existing sparse matrix (zero matrix rebuild) and warm-starts from the parent basis.</li>
     *     <li>When {@code pq.peek().lowerBound >= incumbent.honestTotalCost()}, global fixed-charge
     *         optimality is mathematically proven and search terminates immediately.</li>
     * </ul>
     */
    private static FixedChargeResult solveFixedChargeBranchAndBound(
        ActiveCone cone,
        BuiltLp lp,
        StrategyConfig strategy,
        WorkBudget budget,
        @Nullable WarmStartBasis initialWarmBasis,
        long startNanos,
        long softLimitNanos,
        FlowSolution initialIncumbent
    ) {
        int pivots = 0;
        FlowSolution incumbent = initialIncumbent;
        double[] zeroChannelCosts = computeVariableOnlyColumnCosts(cone, lp, strategy);

        // Root relaxation: pure variable cost (zero fixed charge on undecided channels) -> exact global lower bound!
        SparseLpProblem rootRelaxProblem = new SparseLpProblem(
            lp.problem.numRows(),
            lp.problem.numCols(),
            lp.problem.colStart(),
            lp.problem.rowIdx(),
            lp.problem.values(),
            lp.problem.rhs(),
            zeroChannelCosts,
            lp.problem.upperBound()
        );
        SolveResult rootRes = RevisedSimplexSolver.solve(rootRelaxProblem, initialWarmBasis, budget);
        pivots += rootRes.pivots();
        if (rootRes.status() != Status.optimal) {
            return new FixedChargeResult(incumbent, pivots);
        }
        FlowSolution rootSol = decodeSolution(cone, lp, rootRes.primal(), rootRes.pivots(), strategy);
        if (!hasZeroExternalInputCycle(rootSol)) {
            incumbent = pickBetterHonest(incumbent, rootSol);
        }
        double rootVarCost = computePureVariableObjective(zeroChannelCosts, rootRes.primal());
        if (rootVarCost >= incumbent.honestTotalCost() - 1e-6 || rootSol.unownedChannelsUsed().isEmpty()) {
            return new FixedChargeResult(incumbent, pivots);
        }

        PriorityQueue<FixedChargeNode> pq = new PriorityQueue<>(
            Comparator.comparingDouble(FixedChargeNode::lowerBound)
        );
        pq.add(new FixedChargeNode(Set.of(), Set.of(), rootVarCost, rootVarCost, rootSol, rootRes.basis()));

        int maxNodes = lp.problem.numCols() > 2_000 ? 6 : maxFixedChargeBranchNodes;
        int nodesExpanded = 0;
        while (!pq.isEmpty()
                && nodesExpanded < maxNodes
                && !isSoftTimeExceeded(startNanos, softLimitNanos)) {
            FixedChargeNode node = pq.poll();
            if (node.lowerBound >= incumbent.honestTotalCost() - 1e-6) {
                // Min-heap property: all remaining nodes have lowerBound >= incumbent -> proven optimal!
                break;
            }
            nodesExpanded++;

            // Choose undecided unowned channel in node.relaxationSol with highest incremental fixed charge.
            ChannelKey branchCh = null;
            double bestDeltaSetup = -1.0;
            double committedSetup = cone.world().computeDeduplicatedChannelSetBuildCost(node.committed);
            for (ChannelKey ck : node.relaxationSol.unownedChannelsUsed()) {
                if (node.committed.contains(ck) || node.forbidden.contains(ck)) {
                    continue;
                }
                Set<ChannelKey> withCk = new LinkedHashSet<>(node.committed.size() + 1);
                withCk.addAll(node.committed);
                withCk.add(ck);
                double delta = cone.world().computeDeduplicatedChannelSetBuildCost(withCk) - committedSetup;
                if (branchCh == null
                        || delta > bestDeltaSetup + 1e-9
                        || (Math.abs(delta - bestDeltaSetup) <= 1e-9 && ck.compareTo(branchCh) < 0)) {
                    branchCh = ck;
                    bestDeltaSetup = delta;
                }
            }
            if (branchCh == null) {
                continue;
            }

            // Child 1: Commit branchCh (O(1) reuse of parent relaxation LP!).
            Set<ChannelKey> nextCommitted = new LinkedHashSet<>(node.committed.size() + 1);
            nextCommitted.addAll(node.committed);
            nextCommitted.add(branchCh);
            double commitLb = node.relaxationVarCost + cone.world().computeDeduplicatedChannelSetBuildCost(nextCommitted);
            if (commitLb < incumbent.honestTotalCost() - 1e-6) {
                pq.add(
                    new FixedChargeNode(
                        Set.copyOf(nextCommitted),
                        node.forbidden,
                        commitLb,
                        node.relaxationVarCost,
                        node.relaxationSol,
                        node.basis
                    )
                );
            }

            // Child 2: Exclude branchCh (zero out upper bounds of actions using any forbidden channel).
            Set<ChannelKey> nextForbidden = new LinkedHashSet<>(node.forbidden.size() + 1);
            nextForbidden.addAll(node.forbidden);
            nextForbidden.add(branchCh);
            double[] childBounds = lp.problem.upperBound().clone();
            boolean anyDisabled = false;
            for (int j = 0; j < lp.cols.length; j++) {
                if (lp.cols[j].kind != ColKind.action || childBounds[j] <= 0.0) {
                    continue;
                }
                ConeAction a = cone.actions().get(lp.cols[j].primaryId);
                for (ReusableChannel ch : a.unownedChannels()) {
                    if (nextForbidden.contains(ch.key())) {
                        childBounds[j] = 0.0;
                        anyDisabled = true;
                        break;
                    }
                }
            }
            if (!anyDisabled) {
                continue;
            }
            SparseLpProblem childProblem = new SparseLpProblem(
                lp.problem.numRows(),
                lp.problem.numCols(),
                lp.problem.colStart(),
                lp.problem.rowIdx(),
                lp.problem.values(),
                lp.problem.rhs(),
                zeroChannelCosts,
                childBounds
            );
            SolveResult childRes = RevisedSimplexSolver.solve(childProblem, node.basis, budget);
            pivots += childRes.pivots();
            if (childRes.status() != Status.optimal) {
                continue;
            }
            FlowSolution childSol = decodeSolution(cone, lp, childRes.primal(), childRes.pivots(), strategy);
            if (hasZeroExternalInputCycle(childSol)) {
                continue;
            }
            incumbent = pickBetterHonest(incumbent, childSol);
            double childVarCost = computePureVariableObjective(zeroChannelCosts, childRes.primal());
            double childLb = childVarCost + committedSetup;
            if (childLb < incumbent.honestTotalCost() - 1e-6 && !childSol.unownedChannelsUsed().isEmpty()) {
                pq.add(
                    new FixedChargeNode(
                        node.committed,
                        Set.copyOf(nextForbidden),
                        childLb,
                        childVarCost,
                        childSol,
                        childRes.basis()
                    )
                );
            }
        }
        return new FixedChargeResult(incumbent, pivots);
    }

    private static double[] computeVariableOnlyColumnCosts(
        ActiveCone cone,
        BuiltLp lp,
        StrategyConfig strategy
    ) {
        int numCols = lp.cols.length;
        double[] costs = new double[numCols];
        Map<TagKey<?>, ComponentStackKey> tagPrefs = cone.world().profile().preferredTagMembers();
        for (int j = 0; j < numCols; j++) {
            ColMeta meta = lp.cols[j];
            costs[j] = switch (meta.kind) {
                case stockUse -> stockUseCost;
                case stockUnusedSlack, seedExcessSlack, durabilityUnusedSlack -> 0.0;
                case baseAcquire -> baseResourceAcquisitionCost(cone, meta.primaryId, strategy);
                case surplus -> surplusPenalty;
                case tagRoute -> {
                    TagPoolDef pool = lp.tagPools.get(meta.primaryId);
                    boolean preferred = pool.tag().isPresent()
                            && cone.keyOf(meta.secondaryId).equals(tagPrefs.get(pool.tag().get()));
                    yield preferred ? tagRoutePreferredCost : tagRouteNormalCost;
                }
                case stockTagRoute -> {
                    TagPoolDef pool = lp.tagPools.get(meta.primaryId);
                    boolean preferred = pool.tag().isPresent()
                            && cone.keyOf(meta.secondaryId).equals(tagPrefs.get(pool.tag().get()));
                    yield stockUseCost + (preferred ? tagRoutePreferredCost : tagRouteNormalCost);
                }
                case action -> actionStepOperatingCost(cone, cone.actions().get(meta.primaryId), strategy);
            };
        }
        return costs;
    }

    private static double computePureVariableObjective(double[] costs, double[] primal) {
        double sum = 0.0;
        int n = Math.min(costs.length, primal.length);
        for (int j = 0; j < n; j++) {
            if (primal[j] > decodePrimalEps) {
                sum += costs[j] * primal[j];
            }
        }
        return sum;
    }

    private enum ColKind {
        action,
        stockUse,
        stockUnusedSlack,
        baseAcquire,
        tagRoute,
        stockTagRoute,
        surplus,
        seedExcessSlack,
        durabilityUnusedSlack
    }

    private record ExternalSeedConstraint(
        int seedLocalRes,
        IntOpenHashSet excludedSccActions,
        double minExternalSupply
    ) {}

    private record ColMeta(ColKind kind, int primaryId, int secondaryId) {}

    private record BuiltLp(
        SparseLpProblem problem,
        ColMeta[] cols,
        List<TagPoolDef> tagPools,
        Map<Integer, Integer> actionSlotToPoolIndex
    ) {}

    private static BuiltLp buildSparseLp(
        ActiveCone cone,
        StrategyConfig strategy,
        IntOpenHashSet cutActions,
        @Nullable Map<ChannelKey, Double> observedChannelFlow,
        List<ExternalSeedConstraint> externalSeeds
    ) {
        int resCount = cone.resourceCount();
        List<ConeAction> actions = cone.actions();

        // Identify resources participating in any stock-only overlay -> give them a dedicated stock-budget row
        // so stock can never be double-spent and crafted flow can NEVER enter stock-only overlays!
        Int2IntOpenHashMap stockBudgetRowByLocalRes = new Int2IntOpenHashMap();
        stockBudgetRowByLocalRes.defaultReturnValue(-1);
        int nextRow = resCount;

        for (ConeAction a : actions) {
            if (cutActions.contains(a.actionId())) {
                continue;
            }
            for (ConeInputSlot in : a.consumedInputs()) {
                if (!in.stockOnly()) {
                    continue;
                }
                for (int c : in.localCandidates()) {
                    if (cone.availableStock()[c] > 0L && !stockBudgetRowByLocalRes.containsKey(c)) {
                        stockBudgetRowByLocalRes.put(c, nextRow++);
                    }
                }
            }
        }

        // Create virtual Tag-Pool rows for ALL distinct multi-candidate input pools (both normal AND stockOnly!).
        List<TagPoolDef> tagPools = new ArrayList<>();
        Map<PoolKey, Integer> poolByKey = new LinkedHashMap<>();
        Map<Integer, Integer> actionSlotToPool = new LinkedHashMap<>();

        for (ConeAction a : actions) {
            if (cutActions.contains(a.actionId())) {
                continue;
            }
            List<ConeInputSlot> inputs = a.consumedInputs();
            for (int si = 0; si < inputs.size(); si++) {
                ConeInputSlot slot = inputs.get(si);
                if (slot.isSingle()) {
                    continue;
                }
                PoolKey pk = new PoolKey(
                    slot.tag(),
                    Arrays.hashCode(slot.localCandidates()),
                    slot.localCandidates(),
                    slot.stockOnly()
                );
                Integer poolIdx = poolByKey.get(pk);
                if (poolIdx == null) {
                    poolIdx = tagPools.size();
                    tagPools.add(new TagPoolDef(poolIdx, nextRow++, slot.tag(), slot.localCandidates(), slot.stockOnly()));
                    poolByKey.put(pk, poolIdx);
                }
                actionSlotToPool.put(slotKey(a.actionId(), si), poolIdx);
            }
        }

        // Durability budget rows for unbuildable Owned durability-consuming CatalystChannels so LP cannot
        // exceed finite tool durability when replacement tools cannot be crafted!
        Map<ChannelKey, Integer> durabilityCapRowByChannel = new LinkedHashMap<>();
        Map<ChannelKey, Double> durabilityCapRhsByChannel = new LinkedHashMap<>();
        for (ConeAction a : actions) {
            if (cutActions.contains(a.actionId())) {
                continue;
            }
            for (ReusableChannel ch : a.requiredChannels()) {
                if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                    ChannelKey ck = cc.key();
                    if (!durabilityCapRowByChannel.containsKey(ck)) {
                        ChannelStatus st = cone.world().channelStatus(ck).orElse(null);
                        boolean buildable = strategy.allowBuildNewChannels()
                                && cone.world().provisionableSpecOf(ck).isPresent();
                        if (st instanceof Owned owned && !buildable) {
                            durabilityCapRowByChannel.put(ck, nextRow++);
                            durabilityCapRhsByChannel.put(ck, (double) owned.ownedCount() * (double) cc.maxDurability());
                        }
                    }
                }
            }
        }

        int externalSeedRowStart = nextRow;
        nextRow += externalSeeds.size();

        int numRows = nextRow;
        double[] rhs = new double[numRows];
        for (int r = 0; r < resCount; r++) {
            rhs[r] = (double) cone.targetDemands()[r];
        }
        var sbIt = stockBudgetRowByLocalRes.int2IntEntrySet().fastIterator();
        while (sbIt.hasNext()) {
            var e = sbIt.next();
            rhs[e.getIntValue()] = (double) cone.availableStock()[e.getIntKey()];
        }
        for (Map.Entry<ChannelKey, Integer> de : durabilityCapRowByChannel.entrySet()) {
            rhs[de.getValue()] = durabilityCapRhsByChannel.getOrDefault(de.getKey(), 0.0);
        }
        for (int ei = 0; ei < externalSeeds.size(); ei++) {
            rhs[externalSeedRowStart + ei] = externalSeeds.get(ei).minExternalSupply();
        }

        List<ColMeta> colMetas = new ArrayList<>(actions.size() + resCount * 3);
        IntArrayList colStarts = new IntArrayList(actions.size() + resCount * 3 + 1);
        IntArrayList rowIndices = new IntArrayList(actions.size() * 4 + resCount * 4);
        DoubleArrayList valuesList = new DoubleArrayList(actions.size() * 4 + resCount * 4);
        DoubleArrayList upperBoundsList = new DoubleArrayList(actions.size() + resCount * 3);

        // Estimate target scale for initial honest channel amortization.
        long totalTargetScale = 0L;
        for (long d : cone.targetDemands()) {
            totalTargetScale += d;
        }
        double defaultTaskScale = Math.max(1.0, (double) totalTargetScale);

        // Reusable primitive scratch buffers for sorting & merging sparse action column entries without TreeMap churn.
        int[] colRowBuf = new int[32];
        double[] colValBuf = new double[32];

        // 1. Action columns.
        for (ConeAction a : actions) {
            if (cutActions.contains(a.actionId())) {
                continue;
            }
            int entryCount = 0;
            double upperBound = Double.POSITIVE_INFINITY;

            boolean feasibleAction = true;
            List<ConeInputSlot> inputs = a.consumedInputs();
            for (int si = 0; si < inputs.size(); si++) {
                ConeInputSlot in = inputs.get(si);
                int targetRow;
                double delta;
                if (in.stockOnly()) {
                    if (in.localCandidates().length == 0) {
                        feasibleAction = false;
                        break;
                    }
                    if (in.isSingle()) {
                        int cand = in.localCandidates()[0];
                        long avail = cone.availableStock()[cand];
                        int sRow = stockBudgetRowByLocalRes.getOrDefault(cand, -1);
                        if (sRow < 0 || avail < in.amount()) {
                            feasibleAction = false;
                            break;
                        }
                        targetRow = sRow;
                        delta = (double) in.amount();
                        upperBound = Math.min(upperBound, Math.floor((double) avail / (double) in.amount()));
                    } else {
                        // Multi-candidate stock-only slot: route through dedicated Stock-Only Tag-Pool
                        // so multiple stocked candidates can combine across batches without single-candidate truncation!
                        Integer poolIdx = actionSlotToPool.get(slotKey(a.actionId(), si));
                        if (poolIdx == null) {
                            feasibleAction = false;
                            break;
                        }
                        long totalBatchCap = 0L;
                        for (int cand : in.localCandidates()) {
                            long avail = cone.availableStock()[cand];
                            if (avail >= in.amount()) {
                                totalBatchCap += avail / in.amount();
                            }
                        }
                        if (totalBatchCap <= 0L) {
                            feasibleAction = false;
                            break;
                        }
                        targetRow = tagPools.get(poolIdx).rowIndex();
                        delta = -(double) in.amount();
                        upperBound = Math.min(upperBound, (double) totalBatchCap);
                    }
                } else if (in.isSingle()) {
                    targetRow = in.localCandidates()[0];
                    delta = -(double) in.amount();
                } else {
                    Integer poolIdx = actionSlotToPool.get(slotKey(a.actionId(), si));
                    if (poolIdx == null) {
                        continue;
                    }
                    targetRow = tagPools.get(poolIdx).rowIndex();
                    delta = -(double) in.amount();
                }
                int idx = findOrAppendRow(colRowBuf, colValBuf, entryCount, targetRow, delta);
                if (idx >= entryCount) {
                    if (entryCount == colRowBuf.length) {
                        colRowBuf = Arrays.copyOf(colRowBuf, colRowBuf.length * 2);
                        colValBuf = Arrays.copyOf(colValBuf, colValBuf.length * 2);
                    }
                    colRowBuf[entryCount] = targetRow;
                    colValBuf[entryCount] = delta;
                    entryCount++;
                }
            }
            if (!feasibleAction || upperBound <= 0.0) {
                continue;
            }

            // Record durability consumption on unbuildable owned durability-capped channels.
            for (ReusableChannel ch : a.requiredChannels()) {
                if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                    Integer dRow = durabilityCapRowByChannel.get(cc.key());
                    if (dRow != null) {
                        double durPerBatch = (double) cc.durabilityCostPerBatch();
                        int dIdx = findOrAppendRow(colRowBuf, colValBuf, entryCount, dRow, durPerBatch);
                        if (dIdx >= entryCount) {
                            if (entryCount == colRowBuf.length) {
                                colRowBuf = Arrays.copyOf(colRowBuf, colRowBuf.length * 2);
                                colValBuf = Arrays.copyOf(colValBuf, colValBuf.length * 2);
                            }
                            colRowBuf[entryCount] = dRow;
                            colValBuf[entryCount] = durPerBatch;
                            entryCount++;
                        }
                    }
                }
            }

            for (ConeOutputSlot out : a.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                double expectedYield = (double) out.amount() * (double) out.chance();
                if (expectedYield > 0.0) {
                    int outRow = out.localResourceId();
                    int idx = findOrAppendRow(colRowBuf, colValBuf, entryCount, outRow, expectedYield);
                    if (idx >= entryCount) {
                        if (entryCount == colRowBuf.length) {
                            colRowBuf = Arrays.copyOf(colRowBuf, colRowBuf.length * 2);
                            colValBuf = Arrays.copyOf(colValBuf, colValBuf.length * 2);
                        }
                        colRowBuf[entryCount] = outRow;
                        colValBuf[entryCount] = expectedYield;
                        entryCount++;
                    }
                    for (int ei = 0; ei < externalSeeds.size(); ei++) {
                        ExternalSeedConstraint esc = externalSeeds.get(ei);
                        if (esc.seedLocalRes() == outRow && !esc.excludedSccActions().contains(a.actionId())) {
                            int seedRow = externalSeedRowStart + ei;
                            int sIdx = findOrAppendRow(colRowBuf, colValBuf, entryCount, seedRow, expectedYield);
                            if (sIdx >= entryCount) {
                                if (entryCount == colRowBuf.length) {
                                    colRowBuf = Arrays.copyOf(colRowBuf, colRowBuf.length * 2);
                                    colValBuf = Arrays.copyOf(colValBuf, colValBuf.length * 2);
                                }
                                colRowBuf[entryCount] = seedRow;
                                colValBuf[entryCount] = expectedYield;
                                entryCount++;
                            }
                        }
                    }
                }
            }

            // Compact non-zero entries and insertion-sort by ascending row index for CSC invariant.
            int nz = 0;
            for (int k = 0; k < entryCount; k++) {
                if (Math.abs(colValBuf[k]) > 1e-12) {
                    colRowBuf[nz] = colRowBuf[k];
                    colValBuf[nz] = colValBuf[k];
                    nz++;
                }
            }
            if (nz == 0) {
                continue;
            }
            for (int i = 1; i < nz; i++) {
                int rKey = colRowBuf[i];
                double vKey = colValBuf[i];
                int j = i - 1;
                while (j >= 0 && colRowBuf[j] > rKey) {
                    colRowBuf[j + 1] = colRowBuf[j];
                    colValBuf[j + 1] = colValBuf[j];
                    j--;
                }
                colRowBuf[j + 1] = rKey;
                colValBuf[j + 1] = vKey;
            }

            colStarts.add(rowIndices.size());
            for (int k = 0; k < nz; k++) {
                rowIndices.add(colRowBuf[k]);
                valuesList.add(colValBuf[k]);
            }
            colMetas.add(new ColMeta(ColKind.action, a.actionId(), -1));
            upperBoundsList.add(upperBound);
        }

        // 2. Stock-use columns (+ slack for stock-budget rows).
        for (int r = 0; r < resCount; r++) {
            long stock = cone.availableStock()[r];
            if (stock <= 0L) {
                continue;
            }
            int sRow = stockBudgetRowByLocalRes.getOrDefault(r, -1);
            colStarts.add(rowIndices.size());
            rowIndices.add(r);
            valuesList.add(1.0);
            if (sRow >= 0) {
                rowIndices.add(sRow);
                valuesList.add(1.0);
            }
            for (int ei = 0; ei < externalSeeds.size(); ei++) {
                if (externalSeeds.get(ei).seedLocalRes() == r) {
                    rowIndices.add(externalSeedRowStart + ei);
                    valuesList.add(1.0);
                }
            }
            colMetas.add(new ColMeta(ColKind.stockUse, r, sRow));
            upperBoundsList.add((double) stock);

            if (sRow >= 0) {
                colStarts.add(rowIndices.size());
                rowIndices.add(sRow);
                valuesList.add(1.0);
                colMetas.add(new ColMeta(ColKind.stockUnusedSlack, r, sRow));
                upperBoundsList.add((double) stock);
            }
        }

        // 3. Base-source acquisition columns.
        for (int r = 0; r < resCount; r++) {
            if (!cone.baseSource()[r]) {
                continue;
            }
            colStarts.add(rowIndices.size());
            rowIndices.add(r);
            valuesList.add(1.0);
            for (int ei = 0; ei < externalSeeds.size(); ei++) {
                if (externalSeeds.get(ei).seedLocalRes() == r) {
                    rowIndices.add(externalSeedRowStart + ei);
                    valuesList.add(1.0);
                }
            }
            colMetas.add(new ColMeta(ColKind.baseAcquire, r, -1));
            upperBoundsList.add(Double.POSITIVE_INFINITY);
        }

        // 3b. Excess slack columns for external working-seed lower-bound rows (>= minExternalSupply).
        for (int ei = 0; ei < externalSeeds.size(); ei++) {
            colStarts.add(rowIndices.size());
            rowIndices.add(externalSeedRowStart + ei);
            valuesList.add(-1.0);
            colMetas.add(new ColMeta(ColKind.seedExcessSlack, ei, -1));
            upperBoundsList.add(Double.POSITIVE_INFINITY);
        }

        // 3c. Unused durability slack columns for unbuildable owned durability-capped channels.
        for (Map.Entry<ChannelKey, Integer> de : durabilityCapRowByChannel.entrySet()) {
            colStarts.add(rowIndices.size());
            rowIndices.add(de.getValue());
            valuesList.add(1.0);
            colMetas.add(new ColMeta(ColKind.durabilityUnusedSlack, de.getValue(), -1));
            upperBoundsList.add(durabilityCapRhsByChannel.getOrDefault(de.getKey(), 0.0));
        }

        // 4. Tag-route columns (candidate c -> virtual Tag-Pool row P; stock-only pools draw from stockBudgetRow[c]).
        for (TagPoolDef pool : tagPools) {
            if (pool.stockOnly()) {
                for (int candLocal : pool.localCandidates()) {
                    int sRow = stockBudgetRowByLocalRes.getOrDefault(candLocal, -1);
                    long stock = cone.availableStock()[candLocal];
                    if (sRow < 0 || stock <= 0L) {
                        continue;
                    }
                    colStarts.add(rowIndices.size());
                    // Maintain ascending row index order for CSC invariant!
                    if (sRow < pool.rowIndex()) {
                        rowIndices.add(sRow);
                        valuesList.add(1.0);
                        rowIndices.add(pool.rowIndex());
                        valuesList.add(1.0);
                    } else {
                        rowIndices.add(pool.rowIndex());
                        valuesList.add(1.0);
                        rowIndices.add(sRow);
                        valuesList.add(1.0);
                    }
                    colMetas.add(new ColMeta(ColKind.stockTagRoute, pool.poolIndex(), candLocal));
                    upperBoundsList.add((double) stock);
                }
            } else {
                for (int candLocal : pool.localCandidates()) {
                    colStarts.add(rowIndices.size());
                    rowIndices.add(candLocal);
                    valuesList.add(-1.0);
                    rowIndices.add(pool.rowIndex());
                    valuesList.add(1.0);
                    colMetas.add(new ColMeta(ColKind.tagRoute, pool.poolIndex(), candLocal));
                    upperBoundsList.add(Double.POSITIVE_INFINITY);
                }
            }
        }

        // 5. Surplus disposal columns (-1 in resource row r, tiny penalty).
        for (int r = 0; r < resCount; r++) {
            colStarts.add(rowIndices.size());
            rowIndices.add(r);
            valuesList.add(-1.0);
            colMetas.add(new ColMeta(ColKind.surplus, r, -1));
            upperBoundsList.add(Double.POSITIVE_INFINITY);
        }

        colStarts.add(rowIndices.size());

        int numCols = colMetas.size();
        double[] values = valuesList.toDoubleArray();
        double[] upperBounds = upperBoundsList.toDoubleArray();
        ColMeta[] colMetaArr = colMetas.toArray(new ColMeta[0]);

        BuiltLp skeleton = new BuiltLp(
            new SparseLpProblem(
                numRows,
                numCols,
                colStarts.toIntArray(),
                rowIndices.toIntArray(),
                values,
                rhs,
                new double[numCols],
                upperBounds
            ),
            colMetaArr,
            List.copyOf(tagPools),
            Map.copyOf(actionSlotToPool)
        );

        double[] costs = computeColumnCosts(cone, skeleton, strategy, observedChannelFlow, null, defaultTaskScale);
        SparseLpProblem finalProblem = new SparseLpProblem(
            numRows,
            numCols,
            skeleton.problem.colStart(),
            skeleton.problem.rowIdx(),
            skeleton.problem.values(),
            skeleton.problem.rhs(),
            costs,
            skeleton.problem.upperBound()
        );
        return new BuiltLp(finalProblem, colMetaArr, skeleton.tagPools, skeleton.actionSlotToPoolIndex);
    }

    private static double[] computeColumnCosts(
        ActiveCone cone,
        BuiltLp lp,
        StrategyConfig strategy,
        @Nullable Map<ChannelKey, Double> observedChannelFlow,
        @Nullable Map<Integer, Double> fractionalSurcharge
    ) {
        long totalTargetScale = 0L;
        for (long d : cone.targetDemands()) {
            totalTargetScale += d;
        }
        return computeColumnCosts(
            cone,
            lp,
            strategy,
            observedChannelFlow,
            fractionalSurcharge,
            Math.max(1.0, (double) totalTargetScale)
        );
    }

    private static double[] computeColumnCosts(
        ActiveCone cone,
        BuiltLp lp,
        StrategyConfig strategy,
        @Nullable Map<ChannelKey, Double> observedChannelFlow,
        @Nullable Map<Integer, Double> fractionalSurcharge,
        double defaultTaskScale
    ) {
        int numCols = lp.cols.length;
        double[] costs = new double[numCols];
        Map<TagKey<?>, ComponentStackKey> tagPrefs = cone.world().profile().preferredTagMembers();

        for (int j = 0; j < numCols; j++) {
            ColMeta meta = lp.cols[j];
            costs[j] = switch (meta.kind) {
                case stockUse -> stockUseCost;
                case stockUnusedSlack, seedExcessSlack, durabilityUnusedSlack -> 0.0;
                case baseAcquire -> baseResourceAcquisitionCost(cone, meta.primaryId, strategy);
                case surplus -> surplusPenalty;
                case tagRoute -> {
                    TagPoolDef pool = lp.tagPools.get(meta.primaryId);
                    boolean preferred = pool.tag().isPresent()
                            && cone.keyOf(meta.secondaryId).equals(tagPrefs.get(pool.tag().get()));
                    yield preferred ? tagRoutePreferredCost : tagRouteNormalCost;
                }
                case stockTagRoute -> {
                    TagPoolDef pool = lp.tagPools.get(meta.primaryId);
                    boolean preferred = pool.tag().isPresent()
                            && cone.keyOf(meta.secondaryId).equals(tagPrefs.get(pool.tag().get()));
                    yield stockUseCost + (preferred ? tagRoutePreferredCost : tagRouteNormalCost);
                }
                case action -> {
                    ConeAction a = cone.actions().get(meta.primaryId);
                    double step = actionStepOperatingCost(cone, a, strategy);
                    double channelCharge = 0.0;
                    if (!a.unownedChannels().isEmpty()) {
                        double primaryOutAmt = primaryExpectedOutputAmount(a);
                        double estRuns = Math.max(1.0, defaultTaskScale / Math.max(1.0, primaryOutAmt));
                        for (ReusableChannel ch : a.unownedChannels()) {
                            double fullSetup = cone.unownedChannelBuildCosts().getOrDefault(ch.key(), 0.0);
                            double denom = estRuns;
                            if (observedChannelFlow != null) {
                                Double obs = observedChannelFlow.get(ch.key());
                                denom = obs != null && obs > flowEps ? obs : Math.max(1.0, estRuns);
                            }
                            channelCharge += fullSetup / Math.max(1e-3, denom);
                        }
                    }
                    double extra = fractionalSurcharge != null
                            ? fractionalSurcharge.getOrDefault(a.actionId(), 0.0)
                            : 0.0;
                    yield Math.max(pinnedStepCostFloor, step + channelCharge + extra);
                }
            };
        }
        return costs;
    }

    private static double baseResourceAcquisitionCost(ActiveCone cone, int localResId, StrategyConfig strategy) {
        double baseUnit = Math.max(1e-3, strategy.materialWeight());
        int globalRes = cone.globalResIds()[localResId];
        ResolvedWorldView.ResourceStatus status = cone.world().resourceStatus(globalRes);
        double estUnit = status.estimatedUnitCost();
        if (Double.isFinite(estUnit) && estUnit > 0.0) {
            return baseUnit * estUnit;
        }
        return cone.isImplicitUnpromotedLeaf(localResId)
                ? baseUnit * strategy.unpromotedBareLeafCost()
                : baseUnit;
    }

    private static double actionStepOperatingCost(ActiveCone cone, ConeAction a, StrategyConfig strategy) {
        double base = baseStepUnitCost * strategy.stepWeight();
        if (a.pinned()) {
            return pinnedStepCostFloor;
        }
        if (a.preferredSystem()) {
            base *= preferredSystemDiscount;
        }
        if (a.stockOnlyOverlay()) {
            base *= 0.25;
        }
        // Slight preference for tierA over tierC when costs tie.
        if (a.evidenceTier() == RecipeEvidenceTier.tierC) {
            base += 0.02;
        }
        // Explicit marginal durability wear cost for durability-consuming CatalystChannels.
        double matW = Math.max(1e-3, strategy.materialWeight());
        for (ReusableChannel ch : a.requiredChannels()) {
            if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                double wearRate = cc.durabilityDepletionPerBatch();
                double toolCost = cheapestCatalystMarginalCost(cone.world(), cc);
                base += wearRate * toolCost * matW;
            }
        }
        return Math.max(pinnedStepCostFloor, base);
    }

    private static double cheapestCatalystMarginalCost(ResolvedWorldView world, CatalystChannel cc) {
        double best = Double.POSITIVE_INFINITY;
        for (ComponentStackKey cand : cc.candidates()) {
            int gid = world.graph().resourceIdOf(cand);
            if (gid >= 0) {
                double est = world.resourceStatus(gid).estimatedUnitCost();
                if (Double.isFinite(est) && est < best) {
                    best = est;
                }
            }
        }
        return Double.isFinite(best) ? Math.max(1.0, best) : 5.0;
    }

    private static double primaryExpectedOutputAmount(ConeAction a) {
        double sum = 0.0;
        for (ConeOutputSlot out : a.outputs()) {
            if (!out.carrierReturnByproduct()) {
                sum += out.amount() * (double) out.chance();
            }
        }
        return sum > 0.0 ? sum : 1.0;
    }

    private static FlowSolution decodeSolution(
        ActiveCone cone,
        BuiltLp lp,
        double[] primal,
        int pivots,
        StrategyConfig strategy
    ) {
        Map<Integer, Double> actionFlows = new LinkedHashMap<>();
        Map<Integer, Double> stockConsumed = new LinkedHashMap<>();
        Map<Integer, Double> baseAcquired = new LinkedHashMap<>();
        Map<Integer, Map<Integer, Double>> tagRoutes = new LinkedHashMap<>();
        Set<ChannelKey> unownedUsed = new LinkedHashSet<>();
        Map<ChannelKey, Long> requiredChannelCounts = new LinkedHashMap<>();
        Map<ChannelKey, Double> durabilityConsumedByChannel = new LinkedHashMap<>();
        Map<ChannelKey, CatalystChannel> durabilityCatalysts = new LinkedHashMap<>();
        PlanningMode planningMode = strategy.planningMode();
        boolean throughputMode = planningMode instanceof TargetThroughputRate;

        double matAndStepCost = 0.0;
        for (int j = 0; j < lp.cols.length; j++) {
            double val = primal[j];
            if (val <= decodePrimalEps) {
                continue;
            }
            ColMeta meta = lp.cols[j];
            switch (meta.kind) {
                case action -> {
                    ConeAction a = cone.actions().get(meta.primaryId);
                    actionFlows.put(a.actionId(), val);
                    matAndStepCost += actionStepOperatingCost(cone, a, strategy) * val;
                    for (ReusableChannel ch : a.unownedChannels()) {
                        unownedUsed.add(ch.key());
                    }
                    for (ReusableChannel ch : a.requiredChannels()) {
                        ChannelKey ck = ch.key();
                        long need = ch.requiredCount(planningMode);
                        if (throughputMode) {
                            requiredChannelCounts.merge(ck, need, Long::sum);
                        } else {
                            requiredChannelCounts.merge(ck, need, Math::max);
                        }
                        if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                            durabilityCatalysts.putIfAbsent(ck, cc);
                            durabilityConsumedByChannel.merge(ck, Math.ceil(val - 1e-6) * cc.durabilityCostPerBatch(), Double::sum);
                        }
                    }
                    for (ConeInputSlot in : a.consumedInputs()) {
                        if (in.stockOnly() && in.isSingle()) {
                            stockConsumed.merge(in.localCandidates()[0], val * in.amount(), Double::sum);
                        }
                    }
                }
                case stockUse -> stockConsumed.merge(meta.primaryId, val, Double::sum);
                case baseAcquire -> {
                    baseAcquired.merge(meta.primaryId, val, Double::sum);
                    matAndStepCost += baseResourceAcquisitionCost(cone, meta.primaryId, strategy) * val;
                }
                case tagRoute ->
                    tagRoutes.computeIfAbsent(meta.primaryId, k -> new LinkedHashMap<>())
                            .merge(meta.secondaryId, val, Double::sum);
                case stockTagRoute -> {
                    tagRoutes.computeIfAbsent(meta.primaryId, k -> new LinkedHashMap<>())
                            .merge(meta.secondaryId, val, Double::sum);
                    stockConsumed.merge(meta.secondaryId, val, Double::sum);
                }
                case stockUnusedSlack, surplus, seedExcessSlack, durabilityUnusedSlack -> {}
            }
        }

        // Factor exact integer durability tool counts into requiredChannelCounts & unownedUsed.
        for (Map.Entry<ChannelKey, Double> de : durabilityConsumedByChannel.entrySet()) {
            CatalystChannel cc = durabilityCatalysts.get(de.getKey());
            if (cc != null && cc.consumesDurability() && de.getValue() > 0.0) {
                long toolsNeeded = (long) Math.ceil(de.getValue() / (double) cc.maxDurability() - 1e-9);
                requiredChannelCounts.merge(de.getKey(), toolsNeeded, Math::max);
                ChannelStatus st = cone.world().channelStatus(de.getKey()).orElse(null);
                if (st instanceof Owned owned && toolsNeeded > owned.ownedCount()) {
                    unownedUsed.add(de.getKey());
                }
            }
        }

        // Integer-batch rounding honesty across ALL non-integer positive batch flows (no f < 1 or f < 0.5 blind spot).
        double integerOverhang = estimateIntegerBatchOverhang(cone, actionFlows, strategy);
        double effectiveMatAndStepCost = matAndStepCost + integerOverhang;

        // Exact deduplicated one-time setup cost over the transitive prerequisite closure of all deficit channels
        // (zero double/triple counting of shared prerequisites or co-mapped physical machines!).
        double honestChannelSetup = cone.world().computeDeduplicatedChannelCountsBuildCost(requiredChannelCounts);
        double honestTotal = effectiveMatAndStepCost + honestChannelSetup;

        return new FlowSolution(
            cone,
            Collections.unmodifiableMap(actionFlows),
            Collections.unmodifiableMap(stockConsumed),
            Collections.unmodifiableMap(baseAcquired),
            Collections.unmodifiableMap(tagRoutes),
            lp.tagPools,
            lp.actionSlotToPoolIndex,
            Collections.unmodifiableSet(unownedUsed),
            effectiveMatAndStepCost,
            honestChannelSetup,
            honestTotal,
            pivots
        );
    }

    private static double estimateIntegerBatchOverhang(
        ActiveCone cone,
        Map<Integer, Double> actionFlows,
        StrategyConfig strategy
    ) {
        double overhang = 0.0;
        for (Map.Entry<Integer, Double> e : actionFlows.entrySet()) {
            double f = e.getValue();
            if (f <= decodePrimalEps) {
                continue;
            }
            ConeAction a = cone.actions().get(e.getKey());
            if (a.pinned() || a.stockOnlyOverlay()) {
                continue;
            }
            double extraFraction = Math.ceil(f - 1e-6) - f;
            if (extraFraction <= 1e-4) {
                continue;
            }
            // Account uniformly for integer rounding overhang (step + input material cost) across ALL non-integer batches.
            double batchCost = actionStepOperatingCost(cone, a, strategy) + estimateActionBatchInputCost(cone, a, strategy);
            overhang += batchCost * extraFraction;
        }
        return overhang;
    }

    private static double estimateActionBatchInputCost(ActiveCone cone, ConeAction a, StrategyConfig strategy) {
        double sum = 0.0;
        double matW = Math.max(1e-3, strategy.materialWeight());
        for (ConeInputSlot in : a.consumedInputs()) {
            if (in.stockOnly()) {
                continue;
            }
            double cheapestUnit = Double.POSITIVE_INFINITY;
            for (int localCand : in.localCandidates()) {
                double est = cone.world().resourceStatus(cone.globalResIds()[localCand]).estimatedUnitCost();
                if (Double.isFinite(est) && est < cheapestUnit) {
                    cheapestUnit = est;
                }
            }
            if (Double.isFinite(cheapestUnit)) {
                sum += cheapestUnit * in.amount() * matW;
            }
        }
        return sum;
    }

    private static boolean hasSignificantFractionalOverhang(FlowSolution sol) {
        for (Map.Entry<Integer, Double> e : sol.actionFlows().entrySet()) {
            double f = e.getValue();
            if (f <= decodePrimalEps) {
                continue;
            }
            double extraFraction = Math.ceil(f - 1e-6) - f;
            if (extraFraction > 1e-3) {
                ConeAction a = sol.cone().actions().get(e.getKey());
                if (!a.pinned() && !a.stockOnlyOverlay()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<Integer, Double> computeFractionalOverhangSurcharge(
        FlowSolution sol,
        StrategyConfig strategy
    ) {
        Map<Integer, Double> surcharges = new LinkedHashMap<>();
        ActiveCone cone = sol.cone();
        for (Map.Entry<Integer, Double> e : sol.actionFlows().entrySet()) {
            double f = e.getValue();
            if (f <= decodePrimalEps) {
                continue;
            }
            ConeAction a = cone.actions().get(e.getKey());
            if (a.pinned() || a.stockOnlyOverlay()) {
                continue;
            }
            double extraFraction = Math.ceil(f - 1e-6) - f;
            if (extraFraction <= 1e-3) {
                continue;
            }
            double unitBatchCost = actionStepOperatingCost(cone, a, strategy) + estimateActionBatchInputCost(cone, a, strategy);
            double amortizedSurcharge = Math.min(1e9, (unitBatchCost * extraFraction) / Math.max(f, 1e-9));
            if (amortizedSurcharge > 1e-4) {
                surcharges.put(a.actionId(), amortizedSurcharge);
            }
        }
        return surcharges;
    }

    private static int bestStockedLocalCandidate(ActiveCone cone, ConeInputSlot in) {
        int best = -1;
        long bestStock = -1L;
        for (int c : in.localCandidates()) {
            long s = cone.availableStock()[c];
            if (s > bestStock) {
                bestStock = s;
                best = c;
            }
        }
        return best;
    }

    private static Map<ChannelKey, Double> computeObservedChannelFlow(FlowSolution sol) {
        Map<ChannelKey, Double> map = new LinkedHashMap<>();
        for (Map.Entry<Integer, Double> e : sol.actionFlows().entrySet()) {
            ConeAction a = sol.cone().actions().get(e.getKey());
            for (ReusableChannel ch : a.unownedChannels()) {
                map.merge(ch.key(), e.getValue(), Double::sum);
            }
        }
        return map;
    }

    private record CycleResolution(
        IntArrayList victimsToCut,
        List<ExternalSeedConstraint> additionalExternalSeeds,
        boolean ungrounded
    ) {
        static final CycleResolution none = new CycleResolution(new IntArrayList(0), List.of(), false);
        static final CycleResolution ungroundedCycle = new CycleResolution(new IntArrayList(0), List.of(), true);
    }

    private static int findUnboundedRayVictim(
        ActiveCone cone,
        BuiltLp lp,
        double @Nullable [] ray,
        IntOpenHashSet cutActions
    ) {
        if (ray == null) {
            return -1;
        }
        int bestAction = -1;
        boolean bestSafe = false;
        boolean bestAmp = false;
        double bestWeight = 0.0;
        for (int j = 0; j < lp.cols.length && j < ray.length; j++) {
            if (lp.cols[j].kind == ColKind.action && ray[j] > 1e-9) {
                int aid = lp.cols[j].primaryId;
                boolean safe = remainsAcyclicallyReachableWithout(cone, cutActions, aid);
                boolean amp = isNetExpandingAction(cone.actions().get(aid));
                if (bestAction < 0
                        || (safe && !bestSafe)
                        || (safe == bestSafe
                                && ((amp && !bestAmp) || (amp == bestAmp && ray[j] > bestWeight)))) {
                    bestSafe = safe;
                    bestAmp = amp;
                    bestWeight = ray[j];
                    bestAction = aid;
                }
            }
        }
        return bestAction;
    }

    private static boolean hasZeroExternalInputCycle(FlowSolution sol) {
        if (sol.actionFlows().isEmpty()) {
            return false;
        }
        IntOpenHashSet suppliedRes = new IntOpenHashSet();
        IntOpenHashSet firedActions = new IntOpenHashSet();
        computeFiredActions(sol, suppliedRes, firedActions);
        // Any active action not causally grounded from stock/base (either a zero-external-input cycle
        // OR an ungrounded Simplex numerical-tolerance ghost chain!) invalidates the solution.
        return firedActions.size() < sol.actionFlows().size();
    }

    /**
     * Analyzes all residual zero-external-input cycles in {@code sol}, partitioning {@code cyclicCore}
     * into disjoint cyclic SCCs so independent exploits are cut in a single round:
     * <ul>
     *     <li>Only cuts actions proven safe by exact forward reachability
     *         ({@link #remainsAcyclicallyReachableWithout}); never cuts an edge that breaks target reachability.</li>
     *     <li>Within each cyclic SCC, prioritizes net-amplifying edges ({@code out > in}) over 1:1 edges,
     *         then lower evidence tier, then highest LP flow.</li>
     *     <li>If a cyclic SCC has NO safe cut (mandatory working-capital / seed-bootstrapped production loop),
     *         injects a positive external working-seed demand for its cheapest externally-producible internal
     *         resource instead of turning the LP infeasible.</li>
     * </ul>
     */
    private static CycleResolution analyzeZeroExternalInputCycles(
        FlowSolution sol,
        IntOpenHashSet existingCuts,
        List<ExternalSeedConstraint> existingSeeds
    ) {
        if (sol.actionFlows().isEmpty()) {
            return CycleResolution.none;
        }
        ActiveCone cone = sol.cone();
        IntOpenHashSet suppliedRes = new IntOpenHashSet();
        IntOpenHashSet firedActions = new IntOpenHashSet();
        computeFiredActions(sol, suppliedRes, firedActions);
        if (firedActions.size() == sol.actionFlows().size()) {
            return CycleResolution.none;
        }

        IntOpenHashSet cyclicCore = peelCyclicCore(sol, suppliedRes, firedActions);
        if (cyclicCore.isEmpty()) {
            // No cycle, yet some active actions did NOT fire from stock/base: this happens when
            // Simplex's numerical feasibility tolerance (1e-7) allows a tiny flow on a high-ratio
            // decompression/fanout chain with ZERO actual producer for its root input! Cut ALL
            // provably safe unfired actions in the ghost chain in one round to avoid burning cut rounds.
            IntArrayList ghostVictims = new IntArrayList(8);
            IntOpenHashSet cumulativeCuts = new IntOpenHashSet(existingCuts);
            List<Integer> unfiredSorted = new ArrayList<>();
            for (Integer aidObj : sol.actionFlows().keySet()) {
                int aid = aidObj.intValue();
                if (!firedActions.contains(aid)) {
                    unfiredSorted.add(aid);
                }
            }
            unfiredSorted.sort(Comparator.comparingDouble(id -> sol.actionFlows().getOrDefault(id, 0.0)));
            for (int aid : unfiredSorted) {
                if (remainsAcyclicallyReachableWithout(cone, cumulativeCuts, aid)) {
                    ghostVictims.add(aid);
                    cumulativeCuts.add(aid);
                }
            }
            return ghostVictims.isEmpty()
                    ? CycleResolution.ungroundedCycle
                    : new CycleResolution(ghostVictims, List.of(), false);
        }

        // Partition cyclicCore into disjoint cyclic action SCCs.
        List<int[]> actionSccs = partitionActionCoreSccs(cone, cyclicCore, suppliedRes);
        if (actionSccs.isEmpty()) {
            return CycleResolution.ungroundedCycle;
        }
        IntArrayList victims = new IntArrayList(actionSccs.size());
        List<ExternalSeedConstraint> extraSeeds = new ArrayList<>(2);
        IntOpenHashSet cumulativeCuts = new IntOpenHashSet(existingCuts);

        for (int[] sccActions : actionSccs) {
            IntOpenHashSet sccActionSet = new IntOpenHashSet(sccActions.length * 2);
            IntOpenHashSet sccProducedRes = new IntOpenHashSet(sccActions.length * 2);
            IntOpenHashSet sccConsumedRes = new IntOpenHashSet(sccActions.length * 2);
            for (int aid : sccActions) {
                sccActionSet.add(aid);
                ConeAction act = cone.actions().get(aid);
                for (ConeOutputSlot out : act.outputs()) {
                    if (!out.carrierReturnByproduct() && !suppliedRes.contains(out.localResourceId())) {
                        sccProducedRes.add(out.localResourceId());
                    }
                }
                for (ConeInputSlot in : act.consumedInputs()) {
                    if (in.stockOnly()) {
                        continue;
                    }
                    for (int c : in.localCandidates()) {
                        if (!suppliedRes.contains(c)) {
                            sccConsumedRes.add(c);
                        }
                    }
                }
            }
            IntOpenHashSet sccInternalRes = new IntOpenHashSet(sccProducedRes.size() * 2);
            var prodIt = sccProducedRes.iterator();
            while (prodIt.hasNext()) {
                int r = prodIt.nextInt();
                if (sccConsumedRes.contains(r)) {
                    sccInternalRes.add(r);
                }
            }

            // Distinguish pure perpetual-motion / zero-external-input exploit loops (which MUST be cut)
            // from legitimate external-input working-capital regeneration loops (which consume at least
            // one non-SCC external input and are grounded cleanly via ExternalSeedConstraint!).
            boolean sccConsumesExternalInput = false;
            for (int aid : sccActions) {
                ConeAction a = cone.actions().get(aid);
                for (ConeInputSlot in : a.consumedInputs()) {
                    if (in.stockOnly()) {
                        continue;
                    }
                    boolean slotOutsideScc = true;
                    for (int c : in.localCandidates()) {
                        if (sccInternalRes.contains(c)) {
                            slotOutsideScc = false;
                            break;
                        }
                    }
                    if (slotOutsideScc) {
                        sccConsumesExternalInput = true;
                    }
                }
            }

            // If this SCC strictly consumes at least one external non-SCC input, it is a legitimate
            // working-capital (catalyst regeneration or fuel-driven amplifying) loop rather than a
            // zero-external-input perpetual-motion exploit: ground it with an ExternalSeedConstraint
            // (once per SCC) before falling back to cutting!
            if (sccConsumesExternalInput) {
                ExternalSeedConstraint seedConstraint = buildExternalSeedForScc(
                    cone,
                    cumulativeCuts,
                    sccActions,
                    sccActionSet,
                    sccInternalRes,
                    existingSeeds
                );
                if (seedConstraint != null) {
                    extraSeeds.add(seedConstraint);
                    continue;
                }
            }

            int bestVictim = -1;
            boolean bestAmp = false;
            int worstTier = Integer.MAX_VALUE;
            double highestFlow = -1.0;

            for (int aid : sccActions) {
                if (!remainsAcyclicallyReachableWithout(cone, cumulativeCuts, aid)) {
                    continue;
                }
                ConeAction a = cone.actions().get(aid);
                boolean amp = isNetAmplifyingOnInternal(a, sccInternalRes);
                int tRank = a.evidenceTier() == RecipeEvidenceTier.tierA ? 3 : (a.evidenceTier() == RecipeEvidenceTier.tierB ? 2 : 1);
                double flow = sol.actionFlows().getOrDefault(aid, 0.0);
                if (bestVictim < 0
                        || (amp && !bestAmp)
                        || (amp == bestAmp
                                && (tRank < worstTier || (tRank == worstTier && flow > highestFlow)))) {
                    bestAmp = amp;
                    worstTier = tRank;
                    highestFlow = flow;
                    bestVictim = aid;
                }
            }

            if (bestVictim >= 0) {
                victims.add(bestVictim);
                cumulativeCuts.add(bestVictim);
            } else {
                // Mandatory working-capital / seed-bootstrapped loop: find cheapest externally-reachable
                // internal resource in this SCC and require its bootstrap seed from OUTSIDE the SCC.
                ExternalSeedConstraint seedConstraint = buildExternalSeedForScc(
                    cone,
                    cumulativeCuts,
                    sccActions,
                    sccActionSet,
                    sccInternalRes,
                    existingSeeds
                );
                if (seedConstraint == null) {
                    // Completely ungrounded phantom cycle (no safe cut AND no external entry into SCC).
                    return CycleResolution.ungroundedCycle;
                }
                extraSeeds.add(seedConstraint);
            }
        }

        if (victims.isEmpty() && extraSeeds.isEmpty()) {
            return CycleResolution.ungroundedCycle;
        }
        return new CycleResolution(victims, extraSeeds, false);
    }

    private static @Nullable ExternalSeedConstraint buildExternalSeedForScc(
        ActiveCone cone,
        IntOpenHashSet cumulativeCuts,
        int[] sccActions,
        IntOpenHashSet sccActionSet,
        IntOpenHashSet sccInternalRes,
        List<ExternalSeedConstraint> existingSeeds
    ) {
        int bestSeedRes = -1;
        double bestSeedCost = Double.POSITIVE_INFINITY;
        double bestSeedAmount = 1.0;
        boolean[] reachOutside = computeForwardReachableExcluding(cone, cumulativeCuts, sccActionSet);
        var rIt = sccInternalRes.iterator();
        while (rIt.hasNext()) {
            int localRes = rIt.nextInt();
            if (!reachOutside[localRes]) {
                continue;
            }
            long maxBatchConsume = 1L;
            for (int aid : sccActions) {
                for (ConeInputSlot in : cone.actions().get(aid).consumedInputs()) {
                    if (!in.stockOnly() && Arrays.binarySearch(in.localCandidates(), localRes) >= 0) {
                        maxBatchConsume = Math.max(maxBatchConsume, in.amount());
                    }
                }
            }
            // Verify localRes can actually supply at least maxBatchConsume units from outside this SCC:
            // sub-batch stock alone (e.g. stock=1 when 1 batch requires 3) with no outside producer or
            // baseSource cannot satisfy ExternalSeedConstraint(minExternalSupply = maxBatchConsume)!
            if (!cone.baseSource()[localRes]
                    && cone.availableStock()[localRes] < maxBatchConsume
                    && !hasReachableProducerOutside(cone, localRes, cumulativeCuts, sccActionSet, reachOutside)) {
                continue;
            }
            double est = cone.world().resourceStatus(cone.globalResIds()[localRes]).estimatedUnitCost();
            if (!Double.isFinite(est)) {
                est = 1_000.0;
            }
            double score = est * maxBatchConsume;
            if (bestSeedRes < 0 || score < bestSeedCost) {
                bestSeedRes = localRes;
                bestSeedCost = score;
                bestSeedAmount = (double) maxBatchConsume;
            }
        }
        if (bestSeedRes < 0) {
            return null;
        }
        for (ExternalSeedConstraint esc : existingSeeds) {
            if (esc.seedLocalRes() == bestSeedRes
                    && esc.excludedSccActions().equals(sccActionSet)
                    && esc.minExternalSupply() >= bestSeedAmount - 1e-6) {
                return null;
            }
        }
        return new ExternalSeedConstraint(bestSeedRes, sccActionSet, bestSeedAmount);
    }

    private static boolean hasReachableProducerOutside(
        ActiveCone cone,
        int targetLocalRes,
        IntOpenHashSet cuts,
        IntOpenHashSet excludedActions,
        boolean[] reachOutside
    ) {
        for (ConeAction a : cone.actions()) {
            if (cuts.contains(a.actionId()) || excludedActions.contains(a.actionId())) {
                continue;
            }
            boolean producesTarget = false;
            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct() && out.localResourceId() == targetLocalRes) {
                    producesTarget = true;
                    break;
                }
            }
            if (!producesTarget) {
                continue;
            }
            boolean inputsReady = true;
            for (ConeInputSlot in : a.consumedInputs()) {
                boolean slotOk = false;
                for (int c : in.localCandidates()) {
                    if (in.stockOnly() ? cone.availableStock()[c] >= in.amount() : reachOutside[c]) {
                        slotOk = true;
                        break;
                    }
                }
                if (!slotOk) {
                    inputsReady = false;
                    break;
                }
            }
            if (inputsReady) {
                return true;
            }
        }
        return false;
    }

    private static void computeFiredActions(
        FlowSolution sol,
        IntOpenHashSet suppliedRes,
        IntOpenHashSet firedActions
    ) {
        ActiveCone cone = sol.cone();
        IntOpenHashSet stockOnlyRes = new IntOpenHashSet();
        for (Integer r : sol.stockConsumed().keySet()) {
            stockOnlyRes.add(r.intValue());
        }
        for (Integer r : sol.baseAcquired().keySet()) {
            suppliedRes.add(r.intValue());
        }
        boolean progress = true;
        while (progress) {
            progress = false;
            for (Integer aidObj : sol.actionFlows().keySet()) {
                int aid = aidObj.intValue();
                if (firedActions.contains(aid)) {
                    continue;
                }
                ConeAction a = cone.actions().get(aid);
                double flow = sol.actionFlows().getOrDefault(aid, 0.0);
                boolean ready = true;
                for (ConeInputSlot in : a.consumedInputs()) {
                    if (in.stockOnly()) {
                        continue;
                    }
                    double minNeededFromStock = Math.min((double) in.amount(), flow * (double) in.amount());
                    boolean anySupplied = false;
                    for (int c : in.localCandidates()) {
                        // A stock-only supply fires an action only if physical stock covers at least
                        // min(1 full batch, LP flow demand); sub-batch stock (e.g. stock=1 when flow=3 & amt=3)
                        // cannot falsely ground a cyclic SCC!
                        if (suppliedRes.contains(c)
                                || (stockOnlyRes.contains(c) && cone.availableStock()[c] + 1e-6 >= minNeededFromStock)) {
                            anySupplied = true;
                            break;
                        }
                    }
                    if (!anySupplied) {
                        ready = false;
                        break;
                    }
                }
                if (ready) {
                    firedActions.add(aid);
                    for (ConeOutputSlot out : a.outputs()) {
                        if (!out.carrierReturnByproduct()) {
                            suppliedRes.add(out.localResourceId());
                        }
                    }
                    progress = true;
                }
            }
        }
    }

    private static IntOpenHashSet peelCyclicCore(
        FlowSolution sol,
        IntOpenHashSet suppliedRes,
        IntOpenHashSet firedActions
    ) {
        ActiveCone cone = sol.cone();
        IntOpenHashSet cyclicCore = new IntOpenHashSet();
        for (Integer aidObj : sol.actionFlows().keySet()) {
            int aid = aidObj.intValue();
            if (!firedActions.contains(aid)) {
                cyclicCore.add(aid);
            }
        }
        boolean peeled = true;
        while (peeled && !cyclicCore.isEmpty()) {
            peeled = false;
            IntOpenHashSet neededByCore = new IntOpenHashSet();
            var needIt = cyclicCore.iterator();
            while (needIt.hasNext()) {
                ConeAction a = cone.actions().get(needIt.nextInt());
                for (ConeInputSlot in : a.consumedInputs()) {
                    if (in.stockOnly()) {
                        continue;
                    }
                    for (int c : in.localCandidates()) {
                        if (!suppliedRes.contains(c)) {
                            neededByCore.add(c);
                        }
                    }
                }
            }
            IntArrayList toPeel = new IntArrayList();
            var coreIt = cyclicCore.iterator();
            while (coreIt.hasNext()) {
                int aid = coreIt.nextInt();
                ConeAction a = cone.actions().get(aid);
                boolean feedsCore = false;
                for (ConeOutputSlot out : a.outputs()) {
                    if (!out.carrierReturnByproduct() && neededByCore.contains(out.localResourceId())) {
                        feedsCore = true;
                        break;
                    }
                }
                if (!feedsCore) {
                    toPeel.add(aid);
                }
            }
            if (!toPeel.isEmpty()) {
                for (int i = 0; i < toPeel.size(); i++) {
                    cyclicCore.remove(toPeel.getInt(i));
                }
                peeled = true;
            }
        }
        return cyclicCore;
    }

    /**
     * Exact forward reachability verification: returns {@code true} iff every demanded target in
     * {@code cone} remains acyclically producible from base/stock after removing {@code cutActions}
     * plus {@code extraCutActionId}.
     */
    private static boolean remainsAcyclicallyReachableWithout(
        ActiveCone cone,
        IntOpenHashSet cutActions,
        int extraCutActionId
    ) {
        int resCount = cone.resourceCount();
        boolean[] reach = new boolean[resCount];
        for (int r = 0; r < resCount; r++) {
            if (cone.baseSource()[r] || cone.availableStock()[r] > 0L) {
                reach[r] = true;
            }
        }
        List<ConeAction> actions = cone.actions();
        boolean progress = true;
        while (progress) {
            progress = false;
            for (int i = 0; i < actions.size(); i++) {
                ConeAction a = actions.get(i);
                int aid = a.actionId();
                if (aid == extraCutActionId || cutActions.contains(aid)) {
                    continue;
                }
                boolean ready = true;
                for (ConeInputSlot in : a.consumedInputs()) {
                    boolean slotOk = false;
                    for (int c : in.localCandidates()) {
                        if (in.stockOnly() ? cone.availableStock()[c] >= in.amount() : reach[c]) {
                            slotOk = true;
                            break;
                        }
                    }
                    if (!slotOk) {
                        ready = false;
                        break;
                    }
                }
                if (ready) {
                    for (ConeOutputSlot out : a.outputs()) {
                        if (!out.carrierReturnByproduct() && !reach[out.localResourceId()]) {
                            reach[out.localResourceId()] = true;
                            progress = true;
                        }
                    }
                }
            }
        }
        for (int r = 0; r < resCount; r++) {
            if (cone.targetDemands()[r] > 0L && !reach[r]) {
                return false;
            }
        }
        return true;
    }

    private static boolean[] computeForwardReachableExcluding(
        ActiveCone cone,
        IntOpenHashSet cutActions,
        IntOpenHashSet excludedActions
    ) {
        int resCount = cone.resourceCount();
        boolean[] reach = new boolean[resCount];
        for (int r = 0; r < resCount; r++) {
            if (cone.baseSource()[r] || cone.availableStock()[r] > 0L) {
                reach[r] = true;
            }
        }
        List<ConeAction> actions = cone.actions();
        boolean progress = true;
        while (progress) {
            progress = false;
            for (int i = 0; i < actions.size(); i++) {
                ConeAction a = actions.get(i);
                int aid = a.actionId();
                if (cutActions.contains(aid) || excludedActions.contains(aid)) {
                    continue;
                }
                boolean ready = true;
                for (ConeInputSlot in : a.consumedInputs()) {
                    boolean slotOk = false;
                    for (int c : in.localCandidates()) {
                        if (in.stockOnly() ? cone.availableStock()[c] >= in.amount() : reach[c]) {
                            slotOk = true;
                            break;
                        }
                    }
                    if (!slotOk) {
                        ready = false;
                        break;
                    }
                }
                if (ready) {
                    for (ConeOutputSlot out : a.outputs()) {
                        if (!out.carrierReturnByproduct() && !reach[out.localResourceId()]) {
                            reach[out.localResourceId()] = true;
                            progress = true;
                        }
                    }
                }
            }
        }
        return reach;
    }

    private static boolean isNetExpandingAction(ConeAction a) {
        double sumIn = 0.0;
        for (ConeInputSlot in : a.consumedInputs()) {
            if (!in.stockOnly()) {
                sumIn += in.amount();
            }
        }
        double sumOut = 0.0;
        for (ConeOutputSlot out : a.outputs()) {
            if (!out.carrierReturnByproduct()) {
                sumOut += out.amount() * (double) out.chance();
            }
        }
        return sumOut > sumIn + 1e-6;
    }

    private static boolean isNetAmplifyingOnInternal(ConeAction a, IntOpenHashSet internalRes) {
        double internalIn = 0.0;
        for (ConeInputSlot in : a.consumedInputs()) {
            if (in.stockOnly()) {
                continue;
            }
            for (int c : in.localCandidates()) {
                if (internalRes.contains(c)) {
                    internalIn += in.amount();
                    break;
                }
            }
        }
        double internalOut = 0.0;
        for (ConeOutputSlot out : a.outputs()) {
            if (!out.carrierReturnByproduct() && internalRes.contains(out.localResourceId())) {
                internalOut += out.amount() * (double) out.chance();
            }
        }
        return internalOut > internalIn + 1e-6;
    }

    /** Partitions active actions in {@code cyclicCore} into disjoint non-trivial cyclic SCCs via Tarjan SCC. */
    private static List<int[]> partitionActionCoreSccs(
        ActiveCone cone,
        IntOpenHashSet cyclicCore,
        IntOpenHashSet suppliedRes
    ) {
        int n = cyclicCore.size();
        int[] aids = cyclicCore.toIntArray();
        Arrays.sort(aids);

        // Build adjacency: i -> j iff action aids[i] produces an unsupplied resource consumed by aids[j].
        @SuppressWarnings("unchecked")
        IntArrayList[] adjList = new IntArrayList[n];
        for (int i = 0; i < n; i++) {
            adjList[i] = new IntArrayList(4);
        }
        Map<Integer, IntArrayList> consumersByRes = new LinkedHashMap<>();
        for (int j = 0; j < n; j++) {
            ConeAction aj = cone.actions().get(aids[j]);
            for (ConeInputSlot in : aj.consumedInputs()) {
                if (in.stockOnly()) {
                    continue;
                }
                for (int c : in.localCandidates()) {
                    if (!suppliedRes.contains(c)) {
                        consumersByRes.computeIfAbsent(c, k -> new IntArrayList(2)).add(j);
                    }
                }
            }
        }
        boolean[] hasSelfLoop = new boolean[n];
        for (int i = 0; i < n; i++) {
            ConeAction ai = cone.actions().get(aids[i]);
            for (ConeOutputSlot out : ai.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                IntArrayList cons = consumersByRes.get(out.localResourceId());
                if (cons != null) {
                    for (int k = 0; k < cons.size(); k++) {
                        int j = cons.getInt(k);
                        if (j == i) {
                            hasSelfLoop[i] = true;
                        }
                        adjList[i].add(j);
                    }
                }
            }
        }

        // Iterative Tarjan SCC on 0..n-1.
        int[] index = new int[n];
        Arrays.fill(index, -1);
        int[] low = new int[n];
        boolean[] onStack = new boolean[n];
        int[] stack = new int[n];
        int sTop = 0;
        int nextIdx = 0;
        int[] dfsNode = new int[n];
        int[] dfsEdge = new int[n];
        List<int[]> sccs = new ArrayList<>(4);

        for (int start = 0; start < n; start++) {
            if (index[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = 0;
            index[start] = nextIdx;
            low[start] = nextIdx;
            nextIdx++;
            stack[sTop++] = start;
            onStack[start] = true;

            while (dTop >= 0) {
                int u = dfsNode[dTop];
                int ei = dfsEdge[dTop];
                IntArrayList nb = adjList[u];
                if (ei < nb.size()) {
                    dfsEdge[dTop] = ei + 1;
                    int w = nb.getInt(ei);
                    if (index[w] < 0) {
                        index[w] = nextIdx;
                        low[w] = nextIdx;
                        nextIdx++;
                        stack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = 0;
                    } else if (onStack[w] && index[w] < low[u]) {
                        low[u] = index[w];
                    }
                } else {
                    if (low[u] == index[u]) {
                        IntArrayList comp = new IntArrayList(4);
                        while (true) {
                            int w = stack[--sTop];
                            onStack[w] = false;
                            comp.add(w);
                            if (w == u) {
                                break;
                            }
                        }
                        if (comp.size() >= 2 || (comp.size() == 1 && hasSelfLoop[comp.getInt(0)])) {
                            int[] compAids = new int[comp.size()];
                            for (int k = 0; k < comp.size(); k++) {
                                compAids[k] = aids[comp.getInt(k)];
                            }
                            sccs.add(compAids);
                        }
                    }
                    dTop--;
                    if (dTop >= 0) {
                        int p = dfsNode[dTop];
                        if (low[u] < low[p]) {
                            low[p] = low[u];
                        }
                    }
                }
            }
        }
        return sccs;
    }

    private static int findOrAppendRow(int[] rows, double[] vals, int count, int targetRow, double delta) {
        for (int i = 0; i < count; i++) {
            if (rows[i] == targetRow) {
                vals[i] += delta;
                return i;
            }
        }
        return count;
    }

    //endregion

    //region alternative route probing & DecisionFork construction

    private record ProbeExclusion(Set<CompiledRecipeKey> maskedRecipes, Set<ChannelKey> maskedChannels) {}

    private static @Nullable ProbeExclusion chooseAlternativeProbeExclusion(
        FlowSolution sol,
        Map<Integer, Long> targetDemandsByGlobalRes
    ) {
        ActiveCone cone = sol.cone();
        // Prefer masking the dominant non-owned channel first (if any), else the dominant machine channel,
        // else the primary recipe producing the primary target!
        if (!sol.unownedChannelsUsed().isEmpty()) {
            ChannelKey dominant = null;
            double highestSetup = -1.0;
            for (ChannelKey ck : sol.unownedChannelsUsed()) {
                double cost = cone.unownedChannelBuildCosts().getOrDefault(ck, 0.0);
                if (cost > highestSetup) {
                    highestSetup = cost;
                    dominant = ck;
                }
            }
            if (dominant != null) {
                return new ProbeExclusion(Set.of(), Set.of(dominant));
            }
        }

        Set<ChannelKey> usedChannels = sol.allChannelsUsed();
        if (!usedChannels.isEmpty()) {
            ChannelKey first = usedChannels.iterator().next();
            return new ProbeExclusion(Set.of(), Set.of(first));
        }

        // Fall back to masking the primary target-producing action to surface an alternate recipe.
        for (Integer targetGlobal : targetDemandsByGlobalRes.keySet()) {
            int targetLocal = cone.localIdOfGlobal(targetGlobal);
            if (targetLocal < 0) {
                continue;
            }
            for (Integer aid : sol.actionFlows().keySet()) {
                ConeAction a = cone.actions().get(aid);
                for (ConeOutputSlot out : a.outputs()) {
                    if (out.localResourceId() == targetLocal && !out.carrierReturnByproduct()) {
                        return new ProbeExclusion(Set.of(a.recipeKey()), Set.of());
                    }
                }
            }
        }
        return null;
    }

    private record RouteTraits(
        FlowSolution sol,
        Map<ComponentStackKey, Long> baseMaterials,
        List<ComponentStackKey> unpromotedLeaves,
        boolean usesHiddenTimeOrExotic
    ) {}

    private static RouteTraits extractRouteTraits(ResolvedWorldView world, FlowSolution sol) {
        Map<ComponentStackKey, Long> baseMats = new LinkedHashMap<>();
        List<ComponentStackKey> unpromotedLeaves = new ArrayList<>();
        boolean hiddenOrExotic = false;
        ActiveCone cone = sol.cone();

        for (Map.Entry<Integer, Double> e : sol.baseAcquired().entrySet()) {
            long qty = (long) Math.ceil(e.getValue() - 1e-7);
            if (qty <= 0L) {
                continue;
            }
            int globalRes = cone.globalResIds()[e.getKey()];
            ComponentStackKey key = cone.keyOf(e.getKey());
            baseMats.put(key, qty);
            ResolvedWorldView.ResourceStatus status = world.resourceStatus(globalRes);
            if (!status.explicitlyPromotedBase() && status.estimatedUnitCost() >= 50.0) {
                unpromotedLeaves.add(key);
            }
            if (status.worldProvenance() == WorldSourceProvenance.hiddenTimeSetup) {
                hiddenOrExotic = true;
            }
        }
        Set<Namespace> hiddenSystems = world.worldKnowledge().hiddenTimeSystems();
        for (Integer aid : sol.actionFlows().keySet()) {
            ConeAction a = cone.actions().get(aid);
            if (a.kind() == ProductionConeBuilder.ActionKind.optInExotic
                    || hiddenSystems.contains(a.systemId())) {
                hiddenOrExotic = true;
                break;
            }
        }
        return new RouteTraits(sol, baseMats, List.copyOf(unpromotedLeaves), hiddenOrExotic);
    }

    private static boolean strictlyDominates(RouteTraits a, RouteTraits b) {
        if (a.sol.honestTotalCost() > b.sol.honestTotalCost() + 1e-4) {
            return false;
        }
        if (a.sol.materialAndStepCost() > b.sol.materialAndStepCost() + 1e-4) {
            return false;
        }
        if (a.sol.unownedChannelsUsed().size() > b.sol.unownedChannelsUsed().size()) {
            return false;
        }
        if (!b.sol.unownedChannelsUsed().containsAll(a.sol.unownedChannelsUsed())) {
            return false;
        }
        if (a.unpromotedLeaves.size() > b.unpromotedLeaves.size()) {
            return false;
        }
        if (a.usesHiddenTimeOrExotic && !b.usesHiddenTimeOrExotic) {
            return false;
        }
        return a.sol.honestTotalCost() + 1e-4 < b.sol.honestTotalCost()
                || a.sol.materialAndStepCost() + 1e-4 < b.sol.materialAndStepCost()
                || a.sol.unownedChannelsUsed().size() < b.sol.unownedChannelsUsed().size()
                || a.unpromotedLeaves.size() < b.unpromotedLeaves.size()
                || (!a.usesHiddenTimeOrExotic && b.usesHiddenTimeOrExotic);
    }

    private static List<RouteTraits> filterParetoAndNoise(List<RouteTraits> ranked) {
        if (ranked.size() <= 1) {
            return ranked;
        }
        List<RouteTraits> kept = new ArrayList<>(ranked.size());
        RouteTraits winner = ranked.get(0);
        kept.add(winner);
        for (int i = 1; i < ranked.size(); i++) {
            RouteTraits cand = ranked.get(i);
            boolean dominated = false;
            for (RouteTraits prev : kept) {
                if (strictlyDominates(prev, cand)) {
                    dominated = true;
                    break;
                }
            }
            if (dominated) {
                continue;
            }
            // Drop trivial 0-unowned-channel ties with identical base materials (e.g. crafting vs stonecutting slabs).
            if (winner.sol.unownedChannelsUsed().isEmpty()
                    && cand.sol.unownedChannelsUsed().isEmpty()
                    && winner.unpromotedLeaves.isEmpty()
                    && cand.unpromotedLeaves.isEmpty()
                    && winner.usesHiddenTimeOrExotic == cand.usesHiddenTimeOrExotic
                    && winner.baseMaterials.equals(cand.baseMaterials)
                    && winner.sol.allChannelsUsed().equals(cand.sol.allChannelsUsed())) {
                continue;
            }
            kept.add(cand);
        }
        return kept;
    }

    private static List<RouteTraits> filterHighlightNoise(List<RouteTraits> pareto, ForkKind kind) {
        if (pareto.size() <= 1 || kind == ForkKind.earlyStopChoice) {
            return pareto;
        }
        RouteTraits best = pareto.get(0);
        double bestCost = best.sol.honestTotalCost();
        List<RouteTraits> out = new ArrayList<>(pareto.size());
        out.add(best);
        for (int i = 1; i < pareto.size(); i++) {
            RouteTraits alt = pareto.get(i);
            double gap = relativeCostGap(bestCost, alt.sol.honestTotalCost());
            boolean fewerUnowned = alt.sol.unownedChannelsUsed().size() < best.sol.unownedChannelsUsed().size();
            boolean fewerUnpromoted = alt.unpromotedLeaves.size() < best.unpromotedLeaves.size();
            boolean avoidsExotic = best.usesHiddenTimeOrExotic && !alt.usesHiddenTimeOrExotic;
            // Suppress absurd >150% alternatives unless they genuinely reduce new facilities or avoid unpromoted/exotic sources.
            if (gap > 1.50 && !fewerUnowned && !fewerUnpromoted && !avoidsExotic) {
                continue;
            }
            // Drop trivial 0-setup identical-material non-blocking alternatives (e.g. crafting vs stonecutting).
            if (kind == ForkKind.highlightedAlternative
                    && best.sol.unownedChannelsUsed().isEmpty()
                    && alt.sol.unownedChannelsUsed().isEmpty()
                    && best.baseMaterials.equals(alt.baseMaterials)
                    && best.unpromotedLeaves.isEmpty()
                    && alt.unpromotedLeaves.isEmpty()) {
                continue;
            }
            out.add(alt);
        }
        return out;
    }

    /**
     * Symmetric-diff upstream divergence locator: finds the concrete intermediate (or target)
     * resource where the competing solutions actually choose different recipes or channels so
     * {@code PinRoute} pins the true branching step instead of the final target.
     */
    private static int locateDivergenceResource(
        List<FlowSolution> sorted,
        int primaryGlobalRes
    ) {
        if (sorted.size() < 2) {
            return primaryGlobalRes;
        }
        FlowSolution a = sorted.get(0);
        FlowSolution b = sorted.get(1);
        ConeAction primaryA = findProducerActionForGlobal(a, primaryGlobalRes);
        ConeAction primaryB = findProducerActionForGlobal(b, primaryGlobalRes);
        if (primaryA != null && primaryB != null && !primaryA.recipeKey().equals(primaryB.recipeKey())) {
            return primaryGlobalRes;
        }

        Map<Integer, ConeAction> producersA = indexPrimaryProducersByGlobalRes(a);
        Map<Integer, ConeAction> producersB = indexPrimaryProducersByGlobalRes(b);

        Set<ChannelKey> channelSymDiff = new LinkedHashSet<>(a.allChannelsUsed());
        channelSymDiff.addAll(b.allChannelsUsed());
        Set<ChannelKey> channelIntersection = new LinkedHashSet<>(a.allChannelsUsed());
        channelIntersection.retainAll(b.allChannelsUsed());
        channelSymDiff.removeAll(channelIntersection);

        int bestDivergenceRes = -1;
        double bestScore = -1.0;

        Set<Integer> candidateGlobals = new LinkedHashSet<>(producersA.keySet());
        candidateGlobals.addAll(producersB.keySet());
        for (int gRes : candidateGlobals) {
            ConeAction actA = producersA.get(gRes);
            ConeAction actB = producersB.get(gRes);
            if (actA != null && actB != null) {
                if (actA.recipeKey().equals(actB.recipeKey())) {
                    continue;
                }
                double score = 10.0;
                if (!actA.systemId().equals(actB.systemId())) {
                    score += 5.0;
                }
                if (actionUsesAnyChannel(actA, channelSymDiff) || actionUsesAnyChannel(actB, channelSymDiff)) {
                    score += 20.0;
                }
                if (gRes == primaryGlobalRes) {
                    score += 30.0;
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestDivergenceRes = gRes;
                }
            } else if (actA != null || actB != null) {
                // One solution crafts gRes while the other acquires it directly as base/stock!
                int localA = a.cone().localIdOfGlobal(gRes);
                int localB = b.cone().localIdOfGlobal(gRes);
                boolean acquiredInOther = (actA == null && localA >= 0 && a.baseAcquired().containsKey(localA))
                        || (actB == null && localB >= 0 && b.baseAcquired().containsKey(localB));
                if (acquiredInOther) {
                    double score = 15.0;
                    ConeAction present = actA != null ? actA : actB;
                    if (present != null && actionUsesAnyChannel(present, channelSymDiff)) {
                        score += 15.0;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestDivergenceRes = gRes;
                    }
                }
            }
        }
        return bestDivergenceRes >= 0 ? bestDivergenceRes : primaryGlobalRes;
    }

    private static Map<Integer, ConeAction> indexPrimaryProducersByGlobalRes(FlowSolution sol) {
        Map<Integer, ConeAction> map = new LinkedHashMap<>();
        ActiveCone cone = sol.cone();
        for (Integer aid : sol.actionFlows().keySet()) {
            ConeAction a = cone.actions().get(aid);
            for (ConeOutputSlot out : a.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    map.putIfAbsent(cone.globalResIds()[out.localResourceId()], a);
                }
            }
        }
        return map;
    }

    private static @Nullable ConeAction findProducerActionForGlobal(FlowSolution sol, int globalRes) {
        int localTarget = sol.cone().localIdOfGlobal(globalRes);
        if (localTarget < 0) {
            return null;
        }
        for (Integer aid : sol.actionFlows().keySet()) {
            ConeAction a = sol.cone().actions().get(aid);
            for (ConeOutputSlot out : a.outputs()) {
                if (out.localResourceId() == localTarget && !out.carrierReturnByproduct()) {
                    return a;
                }
            }
        }
        return null;
    }

    private static boolean actionUsesAnyChannel(ConeAction action, Set<ChannelKey> keys) {
        if (keys.isEmpty()) {
            return false;
        }
        for (ReusableChannel ch : action.requiredChannels()) {
            if (keys.contains(ch.key())) {
                return true;
            }
        }
        return false;
    }

    private static Map<ComponentStackKey, Long> computeTopBaseMaterialDeltas(
        Map<ComponentStackKey, Long> baseline,
        Map<ComponentStackKey, Long> current,
        int maxEntries
    ) {
        Set<ComponentStackKey> allKeys = new LinkedHashSet<>(baseline.keySet());
        allKeys.addAll(current.keySet());
        List<Map.Entry<ComponentStackKey, Long>> diffs = new ArrayList<>();
        for (ComponentStackKey k : allKeys) {
            long delta = current.getOrDefault(k, 0L) - baseline.getOrDefault(k, 0L);
            if (delta != 0L) {
                diffs.add(Map.entry(k, delta));
            }
        }
        diffs.sort(
            Comparator.<Map.Entry<ComponentStackKey, Long>>comparingLong(e -> Math.abs(e.getValue()))
                    .reversed()
                    .thenComparing(Map.Entry::getKey)
        );
        Map<ComponentStackKey, Long> out = new LinkedHashMap<>();
        int limit = Math.min(maxEntries, diffs.size());
        for (int i = 0; i < limit; i++) {
            out.put(diffs.get(i).getKey(), diffs.get(i).getValue());
        }
        return out;
    }

    private static List<DecisionFork> buildForks(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        List<FlowSolution> candidates,
        ForkKind kind
    ) {
        if (candidates.size() < 2) {
            return List.of();
        }
        List<FlowSolution> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingDouble(FlowSolution::honestTotalCost));
        double bestCost = sorted.get(0).honestTotalCost();

        int primaryGlobalRes = targetDemandsByGlobalRes.keySet().iterator().next();
        int divergenceGlobalRes = locateDivergenceResource(sorted, primaryGlobalRes);
        ComponentStackKey primaryTargetKey = world.graph().resourceOf(primaryGlobalRes);
        ComponentStackKey forkRes = world.graph().resourceOf(divergenceGlobalRes);

        RouteTraits bestTraits = extractRouteTraits(world, sorted.get(0));
        List<DecisionOption> options = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            FlowSolution sol = sorted.get(i);
            RouteTraits traits = i == 0 ? bestTraits : extractRouteTraits(world, sol);
            ConeAction divAction = findProducerActionForGlobal(sol, divergenceGlobalRes);
            boolean acquiredDirectlyAsBase = divAction == null
                    && sol.cone().localIdOfGlobal(divergenceGlobalRes) >= 0
                    && sol.baseAcquired().containsKey(sol.cone().localIdOfGlobal(divergenceGlobalRes));
            if (divAction == null) {
                divAction = findRepresentativeAction(sol, primaryGlobalRes);
            }
            CompiledRecipeKey repKey = divAction != null
                    ? divAction.recipeKey()
                    : new CompiledRecipeKey(Namespace.ofMc("direct_supply"), Optional.empty(), 0L);
            Namespace sysId = acquiredDirectlyAsBase
                    ? Namespace.ofMc("direct_supply")
                    : (divAction != null ? divAction.systemId() : repKey.systemId());

            List<ReusableChannel> reqChannels = new ArrayList<>();
            List<ReusableChannel> unownedChannels = new ArrayList<>();
            Set<ChannelKey> seenReq = new LinkedHashSet<>();
            for (Integer aid : sol.actionFlows().keySet()) {
                ConeAction a = sol.cone().actions().get(aid);
                for (ReusableChannel ch : a.requiredChannels()) {
                    if (seenReq.add(ch.key())) {
                        reqChannels.add(ch);
                        if (sol.unownedChannelsUsed().contains(ch.key())) {
                            unownedChannels.add(ch);
                        }
                    }
                }
            }

            Map<ComponentStackKey, Long> materialDelta = i == 0
                    ? Map.of()
                    : computeTopBaseMaterialDeltas(bestTraits.baseMaterials, traits.baseMaterials, 4);

            DecisionWriteback primaryWriteback = acquiredDirectlyAsBase
                    ? new DecisionWriteback.PromoteBaseSource(forkRes)
                    : new DecisionWriteback.PinRoute(repKey, List.of());
            List<DecisionWriteback> alternates = new ArrayList<>(2);
            if (!unownedChannels.isEmpty()) {
                alternates.add(new DecisionWriteback.DeclareChannelsOwned(unownedChannels));
            }
            if (!acquiredDirectlyAsBase) {
                alternates.add(new DecisionWriteback.BanRoute(repKey));
            }

            options.add(
                new DecisionOption(
                    repKey,
                    sysId,
                    reqChannels,
                    unownedChannels,
                    sol.honestTotalCost(),
                    sol.materialAndStepCost(),
                    sol.honestChannelSetupCost(),
                    relativeCostGap(bestCost, sol.honestTotalCost()),
                    traits.baseMaterials,
                    materialDelta,
                    traits.unpromotedLeaves,
                    traits.usesHiddenTimeOrExotic,
                    sol.actionFlows().size(),
                    primaryWriteback,
                    alternates
                )
            );
        }

        // Guard against duplicate identical recipes when no direct-supply divergence exists.
        if (options.size() == 2
                && options.get(0).representativeRecipe().equals(options.get(1).representativeRecipe())
                && options.get(0).unownedChannelsToBuild().equals(options.get(1).unownedChannelsToBuild())
                && kind != ForkKind.earlyStopChoice) {
            return List.of();
        }

        return List.of(new DecisionFork(forkRes, primaryTargetKey, kind, options));
    }

    /**
     * When the queried target has a quarantined opt-in exotic / hidden-time shortcut (e.g.
     * Productive Bees centrifuge comb fanout) while the default craft is non-trivial, offer it
     * explicitly to the player as a non-blocking {@link ForkKind#sourceBoundaryChoice} card.
     */
    private static @Nullable DecisionFork buildOptInExoticShortcutFork(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        RouteTraits winnerTraits
    ) {
        if (targetDemandsByGlobalRes.isEmpty()) {
            return null;
        }
        FlowSolution winner = winnerTraits.sol;
        if (winner.actionFlows().size() < 4
                && winner.unownedChannelsUsed().size() < 2
                && winner.honestTotalCost() < 30.0) {
            return null;
        }
        int primaryGlobal = targetDemandsByGlobalRes.keySet().iterator().next();
        RawRecipe matchedExotic = null;
        for (QuarantinedEntry qe : world.graph().quarantined(QuarantineBucket.exoticOptIn)) {
            RawRecipe rec = qe.recipe();
            if (world.profile().bannedRecipes().contains(rec.key())
                    || world.profile().bannedSystems().contains(rec.systemId())
                    || world.profile().optInExoticSystems().contains(rec.systemId())) {
                continue;
            }
            for (OutputSlot out : rec.outputs()) {
                if (!out.carrierReturnByproduct() && out.resourceId() == primaryGlobal) {
                    matchedExotic = rec;
                    break;
                }
            }
            if (matchedExotic != null) {
                break;
            }
        }
        if (matchedExotic == null) {
            return null;
        }

        ComponentStackKey targetKey = world.graph().resourceOf(primaryGlobal);
        ConeAction winAct = findProducerActionForGlobal(winner, primaryGlobal);
        CompiledRecipeKey winRecipe = winAct != null
                ? winAct.recipeKey()
                : representativeRecipeOf(winner, primaryGlobal);
        Namespace winSys = winAct != null ? winAct.systemId() : winRecipe.systemId();

        List<ReusableChannel> winReq = new ArrayList<>();
        List<ReusableChannel> winUnowned = new ArrayList<>();
        Set<ChannelKey> seen = new LinkedHashSet<>();
        for (Integer aid : winner.actionFlows().keySet()) {
            for (ReusableChannel ch : winner.cone().actions().get(aid).requiredChannels()) {
                if (seen.add(ch.key())) {
                    winReq.add(ch);
                    if (winner.unownedChannelsUsed().contains(ch.key())) {
                        winUnowned.add(ch);
                    }
                }
            }
        }

        List<ComponentStackKey> exoticInputs = new ArrayList<>();
        for (var inSlot : matchedExotic.consumedInputs()) {
            if (inSlot.candidateResourceIds().length > 0) {
                exoticInputs.add(world.graph().resourceOf(inSlot.candidateResourceIds()[0]));
            }
        }

        DecisionOption standardOpt = new DecisionOption(
            winRecipe,
            winSys,
            winReq,
            winUnowned,
            winner.honestTotalCost(),
            winner.materialAndStepCost(),
            winner.honestChannelSetupCost(),
            0.0,
            winnerTraits.baseMaterials,
            Map.of(),
            winnerTraits.unpromotedLeaves,
            false,
            winner.actionFlows().size(),
            new DecisionWriteback.PinRoute(winRecipe, List.of()),
            winUnowned.isEmpty()
                    ? List.of()
                    : List.of(new DecisionWriteback.DeclareChannelsOwned(winUnowned))
        );
        DecisionOption exoticOpt = new DecisionOption(
            matchedExotic.key(),
            matchedExotic.systemId(),
            List.of(),
            List.of(),
            winner.honestTotalCost(),
            1.0,
            0.0,
            0.0,
            Map.of(),
            Map.of(),
            List.copyOf(exoticInputs),
            true,
            1,
            new DecisionWriteback.OptInExoticSystem(matchedExotic.systemId()),
            List.of(new DecisionWriteback.BanRoute(matchedExotic.key()))
        );
        return new DecisionFork(targetKey, targetKey, ForkKind.sourceBoundaryChoice, List.of(standardOpt, exoticOpt));
    }

    /**
     * When the winning route requires building >= 3 unowned facilities and no lighter route exists,
     * emits a non-blocking facility-readiness card allowing one-click bulk ownership declaration.
     */
    private static @Nullable DecisionFork buildHeavyFacilityReadinessFork(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        RouteTraits winnerTraits
    ) {
        if (targetDemandsByGlobalRes.isEmpty()) {
            return null;
        }
        FlowSolution winner = winnerTraits.sol;
        List<ReusableChannel> req = new ArrayList<>();
        List<ReusableChannel> unowned = new ArrayList<>();
        Set<ChannelKey> seen = new LinkedHashSet<>();
        for (Integer aid : winner.actionFlows().keySet()) {
            for (ReusableChannel ch : winner.cone().actions().get(aid).requiredChannels()) {
                if (seen.add(ch.key())) {
                    req.add(ch);
                    if (winner.unownedChannelsUsed().contains(ch.key())) {
                        unowned.add(ch);
                    }
                }
            }
        }
        if (unowned.size() < 3) {
            return null;
        }
        int primaryGlobal = targetDemandsByGlobalRes.keySet().iterator().next();
        ComponentStackKey targetKey = world.graph().resourceOf(primaryGlobal);
        ConeAction winAct = findProducerActionForGlobal(winner, primaryGlobal);
        CompiledRecipeKey winRecipe = winAct != null ? winAct.recipeKey() : representativeRecipeOf(winner, primaryGlobal);
        Namespace winSys = winAct != null ? winAct.systemId() : winRecipe.systemId();

        DecisionOption buildAllOpt = new DecisionOption(
            winRecipe,
            winSys,
            req,
            unowned,
            winner.honestTotalCost(),
            winner.materialAndStepCost(),
            winner.honestChannelSetupCost(),
            0.0,
            winnerTraits.baseMaterials,
            Map.of(),
            winnerTraits.unpromotedLeaves,
            winnerTraits.usesHiddenTimeOrExotic,
            winner.actionFlows().size(),
            new DecisionWriteback.PinRoute(winRecipe, List.of()),
            List.of()
        );
        DecisionOption alreadyOwnOpt = new DecisionOption(
            winRecipe,
            winSys,
            req,
            List.of(),
            winner.materialAndStepCost(),
            winner.materialAndStepCost(),
            0.0,
            0.0,
            winnerTraits.baseMaterials,
            Map.of(),
            winnerTraits.unpromotedLeaves,
            winnerTraits.usesHiddenTimeOrExotic,
            winner.actionFlows().size(),
            new DecisionWriteback.DeclareChannelsOwned(unowned),
            List.of()
        );
        return new DecisionFork(targetKey, targetKey, ForkKind.facilityReadinessCheck, List.of(buildAllOpt, alreadyOwnOpt));
    }

    private static @Nullable DecisionFork buildFallbackEarlyStopFork(
        ResolvedWorldView world,
        ActiveCone cone,
        Map<Integer, Long> targetDemandsByGlobalRes,
        List<FlowSolution> candidates
    ) {
        if (targetDemandsByGlobalRes.isEmpty()) {
            return null;
        }
        int primaryGlobal = targetDemandsByGlobalRes.keySet().iterator().next();
        int primaryLocal = cone.localIdOfGlobal(primaryGlobal);
        ComponentStackKey forkRes = world.graph().resourceOf(primaryGlobal);
        List<ConeAction> targetProducers = new ArrayList<>();
        for (ConeAction a : cone.actions()) {
            for (ConeOutputSlot out : a.outputs()) {
                if (out.localResourceId() == primaryLocal && !out.carrierReturnByproduct()) {
                    targetProducers.add(a);
                    break;
                }
            }
        }
        targetProducers.sort(Comparator.comparingDouble(a -> {
            double s = 0.0;
            for (ReusableChannel ch : a.unownedChannels()) {
                s += cone.unownedChannelBuildCosts().getOrDefault(ch.key(), 0.0);
            }
            return s;
        }));
        Set<String> seenSigs = new LinkedHashSet<>();
        List<DecisionOption> opts = new ArrayList<>();
        double bestCost = Double.POSITIVE_INFINITY;
        for (ConeAction a : targetProducers) {
            double setup = 0.0;
            Set<ChannelKey> unownedKeys = new LinkedHashSet<>();
            for (ReusableChannel ch : a.unownedChannels()) {
                setup += cone.unownedChannelBuildCosts().getOrDefault(ch.key(), 0.0);
                unownedKeys.add(ch.key());
            }
            String sig = a.systemId() + "|" + unownedKeys;
            if (!seenSigs.add(sig)) {
                continue;
            }
            // Drop strictly dominated options (same or superset unowned channels with higher setup and same unit cost).
            boolean dominated = false;
            for (DecisionOption existing : opts) {
                Set<ChannelKey> existingKeys = new LinkedHashSet<>();
                for (ReusableChannel ch : existing.unownedChannelsToBuild()) {
                    existingKeys.add(ch.key());
                }
                if (unownedKeys.containsAll(existingKeys) && setup >= existing.newChannelSetupCost() - 1e-6) {
                    dominated = true;
                    break;
                }
            }
            if (dominated) {
                continue;
            }
            double total = setup + 1.0;
            if (bestCost == Double.POSITIVE_INFINITY) {
                bestCost = total;
            }
            double relGap = bestCost > 1e-9 ? Math.max(0.0, (total - bestCost) / bestCost) : 0.0;
            opts.add(
                new DecisionOption(
                    a.recipeKey(),
                    a.systemId(),
                    a.requiredChannels(),
                    a.unownedChannels(),
                    total,
                    1.0,
                    setup,
                    relGap,
                    Map.of(),
                    new DecisionWriteback.PinRoute(a.recipeKey(), List.of()),
                    List.of(new DecisionWriteback.BanRoute(a.recipeKey()))
                )
            );
            if (opts.size() >= 4) {
                break;
            }
        }
        return opts.isEmpty() ? null : new DecisionFork(forkRes, ForkKind.earlyStopChoice, opts);
    }

    private static @Nullable ConeAction findRepresentativeAction(FlowSolution sol, int primaryGlobalRes) {
        int localTarget = sol.cone().localIdOfGlobal(primaryGlobalRes);
        if (localTarget >= 0) {
            for (Integer aid : sol.actionFlows().keySet()) {
                ConeAction a = sol.cone().actions().get(aid);
                for (ConeOutputSlot out : a.outputs()) {
                    if (out.localResourceId() == localTarget && !out.carrierReturnByproduct()) {
                        return a;
                    }
                }
            }
        }
        if (!sol.actionFlows().isEmpty()) {
            return sol.cone().actions().get(sol.actionFlows().keySet().iterator().next());
        }
        return null;
    }

    private static CompiledRecipeKey representativeRecipeOf(FlowSolution sol, int primaryGlobalRes) {
        ConeAction a = findRepresentativeAction(sol, primaryGlobalRes);
        if (a != null) {
            return a.recipeKey();
        }
        return new CompiledRecipeKey(Namespace.ofMc("stock"), Optional.empty(), 0L);
    }

    private static boolean isDistinctRoute(FlowSolution candidate, List<FlowSolution> existing) {
        Set<CompiledRecipeKey> candKeys = activeRecipeKeys(candidate);
        Set<ChannelKey> candChannels = candidate.allChannelsUsed();
        for (FlowSolution prev : existing) {
            if (candKeys.equals(activeRecipeKeys(prev)) && candChannels.equals(prev.allChannelsUsed())) {
                return false;
            }
        }
        return true;
    }

    private static Set<CompiledRecipeKey> activeRecipeKeys(FlowSolution sol) {
        Set<CompiledRecipeKey> keys = new LinkedHashSet<>();
        for (Integer aid : sol.actionFlows().keySet()) {
            keys.add(sol.cone().actions().get(aid).recipeKey());
        }
        return keys;
    }

    private static int pinnedActionCount(FlowSolution solution) {
        int count = 0;
        for (Integer aid : solution.actionFlows().keySet()) {
            if (solution.cone().actions().get(aid).pinned()) {
                count++;
            }
        }
        return count;
    }

    private static FlowSolution selectBestByHonestCost(List<FlowSolution> candidates) {
        FlowSolution best = candidates.get(0);
        int bestPinned = pinnedActionCount(best);
        for (int i = 1; i < candidates.size(); i++) {
            FlowSolution cur = candidates.get(i);
            int curPinned = pinnedActionCount(cur);
            if (curPinned > bestPinned
                    || (curPinned == bestPinned && cur.honestTotalCost() < best.honestTotalCost())) {
                best = cur;
                bestPinned = curPinned;
            }
        }
        return best;
    }

    private static FlowSolution pickBetterHonest(@Nullable FlowSolution a, FlowSolution b) {
        if (a == null) {
            return b;
        }
        int pa = pinnedActionCount(a);
        int pb = pinnedActionCount(b);
        if (pb != pa) {
            return pb > pa ? b : a;
        }
        return b.honestTotalCost() + 1e-6 < a.honestTotalCost() ? b : a;
    }

    private static double relativeCostGap(double bestCost, double otherCost) {
        if (otherCost <= bestCost) {
            return 0.0;
        }
        double denom = Math.max(1e-6, bestCost);
        return (otherCost - bestCost) / denom;
    }

    private static boolean isSoftTimeExceeded(long startNanos, long softLimitNanos) {
        return (System.nanoTime() - startNanos) >= softLimitNanos;
    }

    private static int slotKey(int actionId, int slotIndex) {
        return (actionId << 10) | (slotIndex & 0x3FF);
    }

    private static final class PoolKey {
        final Optional<TagKey<?>> tag;
        final int hash;
        final int[] localCandidates;
        final boolean stockOnly;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        PoolKey(Optional<TagKey<?>> tag, int hash, int[] localCandidates, boolean stockOnly) {
            this.tag = tag;
            this.hash = hash;
            this.localCandidates = localCandidates;
            this.stockOnly = stockOnly;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PoolKey that)) return false;
            return hash == that.hash
                    && stockOnly == that.stockOnly
                    && tag.equals(that.tag)
                    && Arrays.equals(localCandidates, that.localCandidates);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * tag.hashCode() + hash) + (stockOnly ? 1 : 0);
        }
    }

    //endregion
}
