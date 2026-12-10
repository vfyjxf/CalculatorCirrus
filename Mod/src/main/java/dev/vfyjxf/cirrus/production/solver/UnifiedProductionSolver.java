package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.WorldDomainKey;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.MinimalUnreachableScc;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.ReachabilityWitness;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.UnreachableBoundary;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.BranchKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.HubTransferKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.WorkingCapitalCycle;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.lang.ref.SoftReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Unified dual-mode (Transient Bootstrap + Steady-State Production Line) mathematical solver.
 *
 * <p>Architectural guarantees:
 * <ul>
 *     <li><b>Zero Big-M:</b> uses strict two-phase lexicographic solving — Phase A minimizes
 *         {@code O(1)}-weighted abductive blocker assumptions on exact Tarjan minimal unreachable
 *         source SCCs (and unblocking wormholes), and Phase B optimizes real production costs
 *         conditioned on the fixed minimal assumption support.</li>
 *     <li><b>Exact Column Pricing:</b> seeds a compact target-directed Restricted Master Problem
 *         (RMP) and prices omitted recipes/branches and multi-member hub candidates via exact LP
 *         dual shadow prices until convergence.</li>
 *     <li><b>Unified Transient + Steady-State Coupling:</b> handles one-time machine/catalyst/seed
 *         building ({@code y_f in {0, 1}}), mandatory breeder SCC cycle-seed gating, steady-state
 *         parallel machine capacity with P0-4 floor ({@code M_f >= y_f}), and coupled factory BOM
 *         construction ({@code extraBuild_f + owned_f >= M_f}).</li>
 * </ul>
 */
public final class UnifiedProductionSolver {

    private static final int maxLocalAltsPerClass = 2;
    private static final int maxInitialHubMembers = 3;
    private static final int maxTotalLocalAltBranches = 96;
    private static final int maxPricedColumnsPerRound = 24;
    private static final double pricingTolerance = -1e-4;
    private static final double pricingConvergenceRelTol = 1e-4;
    private static final double activeFlowEps = 1e-9;
    private static final double phaseAAssumeEps = 1e-9;
    private static final double stockConsumptionCost = 1e-3;
    private static final double surplusSlackCost = 1e-4;
    private static final double steadyByproductSlackCost = 5e-3;
    private static final double defaultSteadyDurationSec = 1.0;

    private record CachedReachability(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        boolean allowSalvage,
        BeliefReachabilityIndex index
    ) {}

    private volatile @Nullable SoftReference<CachedReachability> cachedReachabilityRef;

    public SolvedFlowResult solve(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        SolverBackend backend
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(belief, "belief");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(backend, "backend");
        boolean allowSalvage = query.limits().allowStockOnlySalvage();
        SoftReference<CachedReachability> ref = cachedReachabilityRef;
        CachedReachability cached = ref != null ? ref.get() : null;
        BeliefReachabilityIndex index;
        if (cached != null
                && cached.model() == model
                && cached.allowSalvage() == allowSalvage
                && cached.belief().equals(belief)) {
            index = cached.index();
        } else {
            BeliefReachabilityIndex prevIdx = (cached != null && cached.model() == model && cached.allowSalvage() == allowSalvage)
                    ? cached.index()
                    : null;
            index = BeliefReachabilityIndex.applyBeliefDelta(prevIdx, model, belief, allowSalvage);
            cachedReachabilityRef = new SoftReference<>(new CachedReachability(model, belief, allowSalvage, index));
        }
        return solve(index, query, backend);
    }

    /**
     * Resumes solving from a previously frozen {@link SolverCheckpoint} after an interactive belief
     * change: attempts an in-place Dual-Simplex bound/cost hot-patch when matrix structure is
     * preserved, and otherwise lifts the checkpoint's optimal basis into the updated RMP.
     */
    public SolvedFlowResult resumeFromCheckpoint(
        @Nullable SolverCheckpoint checkpoint,
        BeliefReachabilityIndex index,
        ProductionQuery query,
        SolverBackend backend
    ) {
        Objects.requireNonNull(index, "index");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(backend, "backend");
        if (checkpoint == null || !isSameQueryCore(checkpoint.query(), query)) {
            return solve(index, query, backend);
        }
        return solveInternal(index, query, backend, checkpoint);
    }

    public SolvedFlowResult solve(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        SolverBackend backend
    ) {
        return solveInternal(index, query, backend, null);
    }

    private SolvedFlowResult solveInternal(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        SolverBackend backend,
        @Nullable SolverCheckpoint resumeCheckpoint
    ) {
        Objects.requireNonNull(index, "index");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(backend, "backend");

        long tTotalStart = System.nanoTime();
        AnalyzedProductionModel model = index.model();
        QuotientGraph graph = model.quotientGraph();
        RecipeUniverse universe = model.universe();
        WorkBudget budget = query.limits().workBudget();
        boolean allowSalvage = query.limits().allowStockOnlySalvage();

        // 2. Project query demands onto quotient classes in canonical macro-units.
        Int2DoubleOpenHashMap transientDemandMacro = new Int2DoubleOpenHashMap();
        Int2DoubleOpenHashMap steadyDemandMacro = new Int2DoubleOpenHashMap();
        List<StackKey> unknownTargets = new ArrayList<>();

        for (Map.Entry<StackKey, Long> e : query.transientDemands().entrySet()) {
            int resId = universe.resourceIdOf(e.getKey());
            if (resId < 0) {
                unknownTargets.add(e.getKey());
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            long lattice = Math.multiplyExact(e.getValue(), graph.latticeMultiplierOfResource(resId));
            transientDemandMacro.addTo(cid, index.toMacroUnits(cid, lattice));
        }
        for (Map.Entry<StackKey, Double> e : query.steadyStateRatesPerSecond().entrySet()) {
            int resId = universe.resourceIdOf(e.getKey());
            if (resId < 0) {
                unknownTargets.add(e.getKey());
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            double latticeRate = e.getValue() * (double) graph.latticeMultiplierOfResource(resId);
            steadyDemandMacro.addTo(cid, latticeRate / index.macroLatticeScale(cid));
        }

        if (!unknownTargets.isEmpty()) {
            List<BlockerDecision> blockers = new ArrayList<>(unknownTargets.size());
            for (StackKey uk : unknownTargets) {
                blockers.add(
                    new BlockerDecision(
                        "unknown:" + uk.displayId(),
                        BlockerKind.unreachableSourceScc,
                        List.of(uk),
                        null,
                        1.0,
                        "Target resource is absent from the loaded recipe universe: " + uk.displayId()
                    )
                );
            }
            return failedResult(
                SolvedFlowResult.Status.infeasible,
                blockers,
                backend.backendId(),
                tTotalStart,
                index.reachabilityMicros(),
                "unknown_target_resource"
            );
        }

        int[] transientTargetClasses = transientDemandMacro.keySet().toIntArray();
        int[] steadyTargetClasses = steadyDemandMacro.keySet().toIntArray();

        // 3. Check reachability and run Phase A lexicographic abductive solve ONLY if needed.
        long tPhaseA = System.nanoTime();
        boolean needsPhaseA = false;
        for (int tc : transientTargetClasses) {
            if (!index.isTransientReachable(tc)) {
                needsPhaseA = true;
                break;
            }
        }
        if (!needsPhaseA) {
            for (int sc : steadyTargetClasses) {
                if (!index.isSteadyReachable(sc)) {
                    needsPhaseA = true;
                    break;
                }
            }
        }

        // 3b. In-place Dual-Simplex Hot-Patch fast path when resuming a feasible Phase B checkpoint
        //     under a bound/cost-only belief delta (recipe/resource ban, world block, stock edit, system preference),
        //     OR when resuming an early-handoff preview where the player confirmed a world-source/wormhole
        //     blocker while other blockers still remain (skips redundant Phase A + full RMP rebuild!).
        if (resumeCheckpoint != null && !query.hasSteadyState()) {
            if (!needsPhaseA && !resumeCheckpoint.isEarlyHandoff()) {
                SolvedFlowResult hot = tryHotPatchCheckpoint(
                    resumeCheckpoint,
                    index,
                    query,
                    backend,
                    transientDemandMacro,
                    steadyDemandMacro,
                    budget,
                    tTotalStart
                );
                if (hot != null) {
                    return hot;
                }
            } else
                if (needsPhaseA
                        && resumeCheckpoint.isEarlyHandoff()
                        && query.limits().fastHandoffOnBlocker()) {
                            SolvedFlowResult hotEarly = tryHotPatchEarlyHandoffCheckpoint(
                                resumeCheckpoint,
                                index,
                                query,
                                backend,
                                transientDemandMacro,
                                steadyDemandMacro,
                                budget,
                                tTotalStart
                            );
                            if (hotEarly != null) {
                                return hotEarly;
                            }
                        }
        }

        IntOpenHashSet assumedTransientClasses = new IntOpenHashSet();
        IntOpenHashSet assumedSteadyClasses = new IntOpenHashSet();
        Set<String> phaseAEnabledWormholes = new LinkedHashSet<>();
        List<BlockerDecision> blockerDecisions = new ArrayList<>();
        int totalLpSolves = 0;
        int totalPivots = 0;
        @Nullable
        BuiltRmpProgram phaseAProgram = null;
        @Nullable
        WarmStartBasis phaseABasis = null;
        @Nullable
        ReachabilityWitness verifiedTransWitness = null;
        @Nullable
        ReachabilityWitness verifiedSteadyWitness = null;

        if (needsPhaseA) {
            PhaseAResult phaseA = runPhaseALexicographicAbduction(
                index,
                query,
                transientDemandMacro,
                steadyDemandMacro,
                transientTargetClasses,
                steadyTargetClasses,
                allowSalvage,
                backend,
                budget
            );
            totalLpSolves += phaseA.lpSolves;
            totalPivots += phaseA.pivots;
            assumedTransientClasses.addAll(phaseA.assumedTransientClasses);
            assumedSteadyClasses.addAll(phaseA.assumedSteadyClasses);
            phaseAEnabledWormholes.addAll(phaseA.enabledWormholeIds);
            blockerDecisions.addAll(phaseA.blockers);
            phaseAProgram = phaseA.program;
            phaseABasis = phaseA.basis;
            verifiedTransWitness = phaseA.verifiedTransWitness;
            verifiedSteadyWitness = phaseA.verifiedSteadyWitness;
            if (!phaseA.feasible) {
                return failedResult(
                    SolvedFlowResult.Status.infeasible,
                    blockerDecisions,
                    backend.backendId(),
                    tTotalStart,
                    index.reachabilityMicros(),
                    "phase_a_infeasible"
                );
            }
        }
        long phaseAMicros = (System.nanoTime() - tPhaseA) / 1_000L;

        // 4. Build initial target-directed RMP space under active beliefs + Phase A support.
        //    Reuse verified Phase A witnesses directly to avoid redundant full-graph reachability walks!
        ReachabilityWitness transWitness = !query.hasTransient()
                ? index.transientWitness()
                : (verifiedTransWitness != null
                        ? verifiedTransWitness
                        : (phaseAEnabledWormholes.isEmpty() && assumedTransientClasses.isEmpty()
                                ? index.transientWitness()
                                : computeReachabilityWithAssumptions(
                                    index, true, allowSalvage, phaseAEnabledWormholes, assumedTransientClasses
                                )));
        ReachabilityWitness steadyWitness = !query.hasSteadyState()
                ? transWitness
                : (verifiedSteadyWitness != null
                        ? verifiedSteadyWitness
                        : (phaseAEnabledWormholes.isEmpty() && assumedSteadyClasses.isEmpty()
                                ? index.steadyWitness()
                                : computeReachabilityWithAssumptions(
                                    index, false, false, phaseAEnabledWormholes, assumedSteadyClasses
                                )));

        // Early-Handoff Gate: when Phase A found genuine human blockers and fastHandoffOnBlocker is
        // enabled, skip heavy Phase B alternative expansion, column pricing, and B&B search! Emit a
        // hard-correct, exact-conserved preview draft on the lean witness skeleton in <15ms and freeze
        // a SolverCheckpoint for sub-25ms hot-resume once the player resolves the blocker.
        boolean earlyHandoff = needsPhaseA
                && !blockerDecisions.isEmpty()
                && query.limits().fastHandoffOnBlocker();

        ActiveRmpSpace rmp = seedActiveRmp(
            index,
            query,
            transientDemandMacro,
            steadyDemandMacro,
            allowSalvage,
            phaseAEnabledWormholes,
            assumedTransientClasses,
            assumedSteadyClasses,
            transWitness,
            steadyWitness,
            true,
            earlyHandoff
        );

        // 5. Phase B Column Pricing Loop (exact LP dual shadow-price pricing; skipped on early handoff).
        long tPricing = System.nanoTime();
        int pricingRounds = 0;
        int pricedColumnsAdded = 0;
        BuiltRmpProgram built = buildRmpProgram(
            index,
            query,
            rmp,
            transientDemandMacro,
            steadyDemandMacro,
            assumedTransientClasses,
            assumedSteadyClasses,
            false
        );

        // Lift Phase A's (or previous checkpoint's!) optimal LP basis directly into Phase B's initial RMP
        // (or build exact witness-tree basis -> 0 Phase-I pivots for BOTH reachable and abducted targets!).
        WarmStartBasis initialPhaseBBasis = (phaseAProgram != null && phaseABasis != null)
                ? liftWarmStartBasis(phaseAProgram, built, phaseABasis)
                : null;
        if (initialPhaseBBasis == null && resumeCheckpoint != null && resumeCheckpoint.lastBasis() != null) {
            BuiltRmpProgram prevBuilt = (BuiltRmpProgram) resumeCheckpoint.builtProgramInternal();
            initialPhaseBBasis = liftWarmStartBasis(prevBuilt, built, resumeCheckpoint.lastBasis());
        }
        if (initialPhaseBBasis == null) {
            initialPhaseBBasis = buildWitnessWarmStartBasis(built, rmp, transWitness, steadyWitness);
        }
        WarmStartBasis lastBasis = null;
        MipSolveResult lpRes = backend.solveLpRelaxation(built.program, initialPhaseBBasis, budget);
        totalLpSolves += lpRes.lpSolves();
        totalPivots += lpRes.totalPivots();

        // Safety fallback: if a finite owned-stock cap or missed seed branch made the zero-assumption
        // RMP LP infeasible despite reachability, trigger Phase A abduction on the uncovered targets!
        if (!lpRes.isFeasible() && !needsPhaseA) {
            long tFallbackA = System.nanoTime();
            PhaseAResult phaseA = runPhaseALexicographicAbduction(
                index,
                query,
                transientDemandMacro,
                steadyDemandMacro,
                transientTargetClasses,
                steadyTargetClasses,
                allowSalvage,
                backend,
                budget
            );
            phaseAMicros += (System.nanoTime() - tFallbackA) / 1_000L;
            totalLpSolves += phaseA.lpSolves;
            totalPivots += phaseA.pivots;
            if (phaseA.feasible) {
                assumedTransientClasses.addAll(phaseA.assumedTransientClasses);
                assumedSteadyClasses.addAll(phaseA.assumedSteadyClasses);
                phaseAEnabledWormholes.addAll(phaseA.enabledWormholeIds);
                blockerDecisions.addAll(phaseA.blockers);
                transWitness = computeReachabilityWithAssumptions(
                    index, true, allowSalvage, phaseAEnabledWormholes, assumedTransientClasses
                );
                steadyWitness = computeReachabilityWithAssumptions(
                    index, false, false, phaseAEnabledWormholes, assumedSteadyClasses
                );
                rmp = seedActiveRmp(
                    index,
                    query,
                    transientDemandMacro,
                    steadyDemandMacro,
                    allowSalvage,
                    phaseAEnabledWormholes,
                    assumedTransientClasses,
                    assumedSteadyClasses,
                    transWitness,
                    steadyWitness,
                    true
                );
                built = buildRmpProgram(
                    index,
                    query,
                    rmp,
                    transientDemandMacro,
                    steadyDemandMacro,
                    assumedTransientClasses,
                    assumedSteadyClasses,
                    false
                );
                lpRes = backend.solveLpRelaxation(built.program, null, budget);
                totalLpSolves += lpRes.lpSolves();
                totalPivots += lpRes.totalPivots();
            }
        }

        if (!lpRes.isFeasible()) {
            return failedResult(
                mapSolveStatus(lpRes.status(), !blockerDecisions.isEmpty()),
                blockerDecisions,
                backend.backendId(),
                tTotalStart,
                index.reachabilityMicros(),
                "phase_b_lp_" + lpRes.status() + "(" + built.program.numRows() + "x" + built.program.numCols()
                        + ",bin=" + built.program.binaryVarCount() + "):" + lpRes.detail()
            );
        }
        lastBasis = lpRes.basis();
        double prevLpObj = lpRes.objective();

        int maxPricingRounds = earlyHandoff
                ? (built.program.numRows() <= 220 ? Math.min(1, query.limits().maxPricingRounds()) : 0)
                : query.limits().maxPricingRounds();
        for (int round = 0; round < maxPricingRounds; round++) {
            if (budget.isHardTimeExceeded() || budget.workCapHit()) {
                break;
            }
            int added = priceImprovingColumns(
                index,
                query,
                rmp,
                built,
                lpRes.dualUnsafe(),
                allowSalvage,
                phaseAEnabledWormholes,
                transWitness,
                steadyWitness
            );
            if (added <= 0) {
                break;
            }
            pricingRounds++;
            pricedColumnsAdded += added;
            BuiltRmpProgram prevBuilt = built;
            built = buildRmpProgram(
                index,
                query,
                rmp,
                transientDemandMacro,
                steadyDemandMacro,
                assumedTransientClasses,
                assumedSteadyClasses,
                false
            );
            WarmStartBasis liftedBasis = liftWarmStartBasis(prevBuilt, built, lastBasis);
            lpRes = backend.solveLpRelaxation(built.program, liftedBasis, budget);
            totalLpSolves += lpRes.lpSolves();
            totalPivots += lpRes.totalPivots();
            if (!lpRes.isFeasible()) {
                break;
            }
            lastBasis = lpRes.basis();
            double curLpObj = lpRes.objective();
            if (Double.isFinite(prevLpObj) && Double.isFinite(curLpObj)) {
                double relGain = (prevLpObj - curLpObj) / Math.max(1.0, Math.abs(prevLpObj));
                prevLpObj = curLpObj;
                double stopTol = (round >= 1 && built.program.numRows() >= 300) ? 5e-3 : pricingConvergenceRelTol;
                if (relGain < stopTol) {
                    break;
                }
            }
        }
        long pricingMicros = (System.nanoTime() - tPricing) / 1_000L;

        // 6. Final Phase B MIP solve reusing lpRes directly as rootLpHint (zero redundant root LP!).
        //    On early handoff, skip B&B and run <=1 fast reweight/probe pass on the lean skeleton.
        long tMip = System.nanoTime();
        int effReweightRounds = earlyHandoff ? Math.min(1, query.limits().maxReweightRounds()) : query.limits().maxReweightRounds();
        int effBranchNodes = earlyHandoff ? 0 : query.limits().maxBranchNodes();
        MipSolveResult mipRes = backend.solveMip(
            built.program,
            lastBasis,
            lpRes,
            effReweightRounds,
            effBranchNodes,
            budget
        );
        long mipMicros = (System.nanoTime() - tMip) / 1_000L;
        totalLpSolves += mipRes.lpSolves();
        totalPivots += mipRes.totalPivots();

        if (!mipRes.isFeasible()) {
            return failedResult(
                mapSolveStatus(mipRes.status(), !blockerDecisions.isEmpty()),
                blockerDecisions,
                backend.backendId(),
                tTotalStart,
                index.reachabilityMicros(),
                "phase_b_mip_failed:" + mipRes.detail()
            );
        }

        // 6b. Exact Lazy Causal-Cycle Elimination: verify the active transient MIP flow (including
        //     unowned facility/catalyst build dependencies) is 100% causally acyclic via Tarjan SCC.
        //     Classifies non-trivial SCCs into 3 exact physical types:
        //       - Type 3 (Conservation-Neutral Container Remainder, e.g. bucket/bottle returned by a
        //         multi-output consumer): bootstrap 1 unowned container via catalyst gate instead of banning!
        //       - Type 1 (Unowned Facility Bootstrap / Non-Witness Cycle): cut non-witness rank-reversing
        //         branch or non-witness hub transfer (mathematically preserves witness feasibility).
        //       - Type 2 (Amplifying Multi-Output Witness Loop): substitute an alternative producer for
        //         the cut witness output with strict residual check and atomic rollback if infeasible.
        if (query.hasTransient()) {
            int maxCausalCutRounds = earlyHandoff ? 10 : 16;
            boolean anyCausalCutApplied = false;
            for (int cutRound = 0; cutRound < maxCausalCutRounds; cutRound++) {
                if (budget.isHardTimeExceeded()
                        || budget.workCapHit()
                        || (cutRound >= 10 && budget.isSoftTimeExceeded())) {
                    break;
                }
                CausalCutBatch causalCuts = findTransientCausalFeedbackCuts(
                    index, rmp, built, mipRes, transWitness, transientDemandMacro
                );
                boolean hasContainers = !causalCuts.containerBootstraps().isEmpty();
                boolean hasByproductExcl = !causalCuts.byproductExclusions().isEmpty();
                boolean hasWorkingCycles = !causalCuts.workingCycles().isEmpty();
                boolean hasTier1 = !causalCuts.branchCuts().isEmpty() || !causalCuts.hubMemberCuts().isEmpty();
                if (!hasContainers && !hasByproductExcl && !hasWorkingCycles && !hasTier1 && causalCuts.fallbackWitnessCuts().isEmpty()) {
                    break;
                }
                List<BranchKey> appliedBranches = new ArrayList<>();
                List<long[]> appliedHubCuts = new ArrayList<>();
                List<WorkingCapitalCycle> prevWorkingCycles = new ArrayList<>(rmp.detectedWorkingCycles);
                LongOpenHashSet prevExcludedByproducts = new LongOpenHashSet(rmp.excludedByproductOutputs);
                LongOpenHashSet prevContainerRemainders = new LongOpenHashSet(rmp.detectedContainerRemainders);
                IntArrayList restoreSeeds = new IntArrayList(8);
                boolean isTier2Only = !hasContainers && !hasByproductExcl && !hasWorkingCycles && !hasTier1;

                // Legitimate Working-Capital Cycles: register exact external seed-bootstrap &
                // working-seed retention MIP gates (never ban the cycle recipes!).
                for (WorkingCapitalCycle wc : causalCuts.workingCycles()) {
                    registerOrUpdateWorkingCycle(rmp, wc);
                    // Ensure wcActRow root-LP cap never artificially clips a high-volume working-capital
                    // cycle (e.g. >64 batches of sandstone or bucket loop on endgame atm_star).
                    double[] curPrimal = mipRes.primalUnsafe();
                    for (BranchKey cbk : wc.orderedBranches()) {
                        int bCol = built.transBranchCol.get(packPair(cbk.quotientRecipeId(), cbk.branchIndex()));
                        if (bCol >= 0) {
                            double pb = curPrimal[bCol];
                            if (pb > 1e-6) {
                                rmp.branchCapFloor.merge(cbk, Math.max(64.0, pb * 2.0), Math::max);
                            }
                        }
                    }
                    for (int sc : wc.seedLatticeByClass().keySet()) {
                        rmp.transientClasses.add(sc);
                        restoreSeeds.add(sc);
                        ensureExternalSeedProducerInRmp(
                            index,
                            rmp,
                            wc,
                            sc,
                            allowSalvage,
                            phaseAEnabledWormholes,
                            transWitness,
                            restoreSeeds
                        );
                    }
                }

                // Type 3: register reusable container remainders as 1-unit bootstrap catalysts (zero bans!).
                for (ContainerBootstrap cb : causalCuts.containerBootstraps()) {
                    rmp.detectedContainerRemainders.add(packPair(cb.branch().quotientRecipeId(), cb.containerClass()));
                    int rc = cb.containerClass();
                    if (index.ownedFacilityCount(rc) == 0 && index.ownedStockLattice(rc) == 0L) {
                        IntArrayList cats = rmp.branchCatalystFacilities.computeIfAbsent(
                            cb.branch(), k -> new IntArrayList(2)
                        );
                        if (!cats.contains(rc)) {
                            cats.add(rc);
                        }
                        rmp.unownedTransientFacilities.add(rc);
                        rmp.transientClasses.add(rc);
                        restoreSeeds.add(rc);
                    }
                }
                // Multi-output machine-bootstrap byproduct exclusions: do not credit post-machine
                // byproduct outputs (e.g. soul_binder -> soul_vial or dissolution_chamber -> water)
                // toward building the machine itself; restore an acyclic upstream producer instead.
                for (ContainerBootstrap ex : causalCuts.byproductExclusions()) {
                    rmp.excludedByproductOutputs.add(packPair(ex.branch().quotientRecipeId(), ex.containerClass()));
                    rmp.transientClasses.add(ex.containerClass());
                    restoreSeeds.add(ex.containerClass());
                }

                if (hasTier1) {
                    int[] twRecT1 = transWitness.witnessRecipe();
                    int[] twBrT1 = transWitness.witnessBranch();
                    for (BranchKey cutBk : causalCuts.branchCuts()) {
                        rmp.transientBranches.remove(cutBk);
                        rmp.causalBannedBranches.add(cutBk);
                        appliedBranches.add(cutBk);
                        QuotientRecipe cqr = index.graph().recipeOf(cutBk.quotientRecipeId());
                        for (QuotientOutputSlot out : cqr.outputs()) {
                            int oc = out.classId();
                            restoreSeeds.add(oc);
                            // If an earlier Tier-2 cut already banned transWitness's producer for oc,
                            // seed a non-banned alternative producer so closeWitnessSkeleton never leaves oc orphaned.
                            int wr = twRecT1[oc];
                            if (wr >= 0 && rmp.causalBannedBranches.contains(new BranchKey(wr, twBrT1[oc]))) {
                                hasOrSeedAlternativeProducerForClass(
                                    index,
                                    rmp,
                                    cutBk,
                                    oc,
                                    allowSalvage,
                                    phaseAEnabledWormholes,
                                    transWitness,
                                    restoreSeeds
                                );
                            }
                        }
                    }
                    // Restore witness trees for EVERY class in every cut SCC plus all query targets so
                    // cutting a cyclic detour (whose immediate output may have no other producer) ALWAYS
                    // re-opens the acyclic witness path for downstream SCC classes instead of going infeasible!
                    var affIt = causalCuts.affectedSccClasses().iterator();
                    while (affIt.hasNext()) {
                        restoreSeeds.add(affIt.nextInt());
                    }
                    var demIt = transientDemandMacro.keySet().iterator();
                    while (demIt.hasNext()) {
                        restoreSeeds.add(demIt.nextInt());
                    }
                    int[] wHubMem = transWitness.witnessHubMember();
                    for (long[] hm : causalCuts.hubMemberCuts()) {
                        int hid = (int) hm[0];
                        int mc = (int) hm[1];
                        IntOpenHashSet members = rmp.transientHubMembers.get(hid);
                        if (members != null) {
                            members.remove(mc);
                        }
                        rmp.causalBannedHubMembers
                                .computeIfAbsent(hid, k -> new IntOpenHashSet(4))
                                .add(mc);
                        appliedHubCuts.add(hm);
                        int wm = wHubMem[hid];
                        if (wm >= 0) {
                            rmp.transientHubMembers
                                    .computeIfAbsent(hid, k -> new IntOpenHashSet(4))
                                    .add(wm);
                            restoreSeeds.add(wm);
                        }
                    }
                } else if (isTier2Only) {
                    // Tier 2: try each rank-reversing multi-output witness cut independently ONLY if
                    // every witness output of cutBk has a real non-banned alternative producer.
                    int[] twRec = transWitness.witnessRecipe();
                    int[] twBranch = transWitness.witnessBranch();
                    boolean tier2Accepted = false;
                    for (BranchKey cutBk : causalCuts.fallbackWitnessCuts()) {
                        if (budget.isHardTimeExceeded() || budget.workCapHit()) {
                            break;
                        }
                        QuotientRecipe cqr = index.graph().recipeOf(cutBk.quotientRecipeId());
                        IntArrayList t2Seeds = new IntArrayList(4);
                        boolean allWitnessOutputsSubstitutable = true;
                        for (QuotientOutputSlot out : cqr.outputs()) {
                            int oc = out.classId();
                            if (twRec[oc] == cutBk.quotientRecipeId() && twBranch[oc] == cutBk.branchIndex()) {
                                // Only require an alternative producer for witness outputs that are actually
                                // needed (target, active facility, actively consumed by any branch, or in the cut SCC);
                                // purely unused surplus byproducts (e.g. lead_dust) need no substitute.
                                boolean neededOut = transientDemandMacro.containsKey(oc)
                                        || causalCuts.affectedSccClasses().contains(oc)
                                        || causalCuts.activelyConsumedClasses().contains(oc)
                                        || rmp.unownedTransientFacilities.contains(oc);
                                if (!neededOut) {
                                    continue;
                                }
                                if (!hasOrSeedAlternativeProducerForClass(
                                    index, rmp, cutBk, oc, allowSalvage, phaseAEnabledWormholes, transWitness, t2Seeds
                                )) {
                                    allWitnessOutputsSubstitutable = false;
                                    break;
                                }
                            }
                        }
                        if (!allWitnessOutputsSubstitutable) {
                            continue;
                        }
                        rmp.transientBranches.remove(cutBk);
                        rmp.causalBannedBranches.add(cutBk);
                        for (QuotientOutputSlot out : cqr.outputs()) {
                            t2Seeds.add(out.classId());
                        }
                        var t2AffIt = causalCuts.affectedSccClasses().iterator();
                        while (t2AffIt.hasNext()) {
                            t2Seeds.add(t2AffIt.nextInt());
                        }
                        var t2DemIt = transientDemandMacro.keySet().iterator();
                        while (t2DemIt.hasNext()) {
                            t2Seeds.add(t2DemIt.nextInt());
                        }
                        if (!t2Seeds.isEmpty()) {
                            closeWitnessSkeleton(index, rmp, t2Seeds.toIntArray(), true, transWitness);
                        }
                        BuiltRmpProgram nextBuilt = buildRmpProgram(
                            index, query, rmp, transientDemandMacro, steadyDemandMacro,
                            assumedTransientClasses, assumedSteadyClasses, false
                        );
                        WarmStartBasis cutWarm = liftWarmStartBasis(built, nextBuilt, lastBasis);
                        long tCutLp = System.nanoTime();
                        MipSolveResult nextLp = backend.solveLpRelaxation(nextBuilt.program, cutWarm, budget);
                        boolean lpOk = nextLp.isFeasible()
                                && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                        if (!lpOk
                                && cutWarm != null
                                && nextLp.status() != MipSolveResult.Status.infeasible
                                && !budget.isHardTimeExceeded()
                                && !budget.workCapHit()) {
                            nextLp = backend.solveLpRelaxation(nextBuilt.program, null, budget);
                            lpOk = nextLp.isFeasible()
                                    && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                        }
                        pricingMicros += (System.nanoTime() - tCutLp) / 1_000L;
                        totalLpSolves += nextLp.lpSolves();
                        totalPivots += nextLp.totalPivots();
                        if (!lpOk) {
                            rmp.causalBannedBranches.remove(cutBk);
                            rmp.transientBranches.add(cutBk);
                            continue;
                        }
                        long tCutMip = System.nanoTime();
                        MipSolveResult nextMip = backend.solveMip(
                            nextBuilt.program,
                            nextLp.basis(),
                            nextLp,
                            Math.min(1, query.limits().maxReweightRounds()),
                            0,
                            budget
                        );
                        mipMicros += (System.nanoTime() - tCutMip) / 1_000L;
                        totalLpSolves += nextMip.lpSolves();
                        totalPivots += nextMip.totalPivots();
                        boolean mipOk = nextMip.isFeasible()
                                && computeMaxLpResidual(nextBuilt.program, nextMip.primalUnsafe()) <= 0.1;
                        if (!mipOk) {
                            rmp.causalBannedBranches.remove(cutBk);
                            rmp.transientBranches.add(cutBk);
                            continue;
                        }
                        built = nextBuilt;
                        lastBasis = nextLp.basis();
                        mipRes = nextMip;
                        tier2Accepted = true;
                        anyCausalCutApplied = true;
                        break;
                    }
                    if (!tier2Accepted) {
                        break;
                    }
                    continue;
                }
                if (!restoreSeeds.isEmpty()) {
                    closeWitnessSkeleton(index, rmp, restoreSeeds.toIntArray(), true, transWitness);
                }
                BuiltRmpProgram nextBuilt = buildRmpProgram(
                    index,
                    query,
                    rmp,
                    transientDemandMacro,
                    steadyDemandMacro,
                    assumedTransientClasses,
                    assumedSteadyClasses,
                    false
                );
                WarmStartBasis cutWarm = liftWarmStartBasis(built, nextBuilt, lastBasis);
                long tCutLp = System.nanoTime();
                MipSolveResult nextLp = backend.solveLpRelaxation(nextBuilt.program, cutWarm, budget);
                boolean lpOk = nextLp.isFeasible()
                        && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                if (!lpOk
                        && cutWarm != null
                        && nextLp.status() != MipSolveResult.Status.infeasible
                        && !budget.isHardTimeExceeded()
                        && !budget.workCapHit()) {
                    nextLp = backend.solveLpRelaxation(nextBuilt.program, null, budget);
                    lpOk = nextLp.isFeasible()
                            && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                }
                pricingMicros += (System.nanoTime() - tCutLp) / 1_000L;
                totalLpSolves += nextLp.lpSolves();
                totalPivots += nextLp.totalPivots();
                if (!lpOk) {
                    for (BranchKey rb : appliedBranches) {
                        rmp.causalBannedBranches.remove(rb);
                        rmp.transientBranches.add(rb);
                    }
                    for (long[] hm : appliedHubCuts) {
                        int hid = (int) hm[0];
                        int mc = (int) hm[1];
                        IntOpenHashSet bSet = rmp.causalBannedHubMembers.get(hid);
                        if (bSet != null) {
                            bSet.remove(mc);
                        }
                        rmp.transientHubMembers.computeIfAbsent(hid, k -> new IntOpenHashSet(4)).add(mc);
                    }
                    rmp.detectedWorkingCycles.clear();
                    rmp.detectedWorkingCycles.addAll(prevWorkingCycles);
                    rmp.excludedByproductOutputs.clear();
                    rmp.excludedByproductOutputs.addAll(prevExcludedByproducts);
                    rmp.detectedContainerRemainders.clear();
                    rmp.detectedContainerRemainders.addAll(prevContainerRemainders);
                    break;
                }
                long tCutMip = System.nanoTime();
                // Use fast 0-branch IRLP inside intermediate causal-cut rounds so deep multi-cycle
                // graphs clear every facility/container feedback loop cleanly without burning B&B budget
                // on still-cyclic models; do at most one optional B&B polish after all cuts converge.
                int cutReweight = Math.min(1, query.limits().maxReweightRounds());
                int cutBranch = 0;
                MipSolveResult nextMip = backend.solveMip(
                    nextBuilt.program,
                    nextLp.basis(),
                    nextLp,
                    cutReweight,
                    cutBranch,
                    budget
                );
                mipMicros += (System.nanoTime() - tCutMip) / 1_000L;
                totalLpSolves += nextMip.lpSolves();
                totalPivots += nextMip.totalPivots();
                boolean mipOk = nextMip.isFeasible()
                        && computeMaxLpResidual(nextBuilt.program, nextMip.primalUnsafe()) <= 0.1;
                if (!mipOk && !budget.isHardTimeExceeded() && !budget.workCapHit()) {
                    // Fallback to short B&B when 0-branch IRLP fails to round a newly added binary gate
                    // (including on earlyHandoff previews, so valid working-capital cycles are never rolled back).
                    int fbReweight = Math.min(2, query.limits().maxReweightRounds());
                    int fbBranch = Math.min(4, query.limits().maxBranchNodes());
                    MipSolveResult fastMip = backend.solveMip(
                        nextBuilt.program, nextLp.basis(), nextLp, fbReweight, fbBranch, budget
                    );
                    totalLpSolves += fastMip.lpSolves();
                    totalPivots += fastMip.totalPivots();
                    if (fastMip.isFeasible()
                            && computeMaxLpResidual(nextBuilt.program, fastMip.primalUnsafe()) <= 0.1) {
                        nextMip = fastMip;
                        mipOk = true;
                    }
                }
                if (!mipOk) {
                    for (BranchKey rb : appliedBranches) {
                        rmp.causalBannedBranches.remove(rb);
                        rmp.transientBranches.add(rb);
                    }
                    for (long[] hm : appliedHubCuts) {
                        int hid = (int) hm[0];
                        int mc = (int) hm[1];
                        IntOpenHashSet bSet = rmp.causalBannedHubMembers.get(hid);
                        if (bSet != null) {
                            bSet.remove(mc);
                        }
                        rmp.transientHubMembers.computeIfAbsent(hid, k -> new IntOpenHashSet(4)).add(mc);
                    }
                    rmp.detectedWorkingCycles.clear();
                    rmp.detectedWorkingCycles.addAll(prevWorkingCycles);
                    rmp.excludedByproductOutputs.clear();
                    rmp.excludedByproductOutputs.addAll(prevExcludedByproducts);
                    rmp.detectedContainerRemainders.clear();
                    rmp.detectedContainerRemainders.addAll(prevContainerRemainders);
                    break;
                }
                built = nextBuilt;
                lastBasis = nextLp.basis();
                mipRes = nextMip;
                anyCausalCutApplied = true;
            }

            // Hard Causal Acyclicity Post-Condition (Potential-Function Guarantee):
            // NEVER emit a feasible transient solution that still contains ANY unbootstrapped causal SCC
            // (material OR unowned-facility bootstrap cycle) due to round cap, budget exit, or rollback.
            // Restrict to the provably acyclic reachRank-monotone subspace (which ALWAYS contains transWitness!).
            CausalCutBatch postLoopCuts = findTransientCausalFeedbackCuts(
                index, rmp, built, mipRes, transWitness, transientDemandMacro
            );
            if (postLoopCuts.hasUnbootstrappedCycle() || !isCausalCutBatchEmpty(postLoopCuts)) {
                AcyclicFallbackSolve fallback = solveGuaranteedAcyclicFallback(
                    index,
                    query,
                    rmp,
                    transientDemandMacro,
                    steadyDemandMacro,
                    allowSalvage,
                    phaseAEnabledWormholes,
                    assumedTransientClasses,
                    assumedSteadyClasses,
                    transWitness,
                    steadyWitness,
                    backend,
                    budget
                );
                if (fallback != null) {
                    rmp = fallback.rmp();
                    built = fallback.built();
                    mipRes = fallback.mipRes();
                    lastBasis = fallback.basis();
                    totalLpSolves += fallback.lpSolves();
                    totalPivots += fallback.pivots();
                    anyCausalCutApplied = true;
                }
            }
            if (anyCausalCutApplied
                    && !earlyHandoff
                    && query.limits().maxBranchNodes() > 0
                    && mipRes.status() != MipSolveResult.Status.optimal
                    && !budget.isSoftTimeExceeded()
                    && !budget.workCapHit()) {
                long tPolishMip = System.nanoTime();
                MipSolveResult polishMip = backend.solveMip(
                    built.program,
                    lastBasis,
                    null,
                    Math.min(2, query.limits().maxReweightRounds()),
                    Math.min(4, query.limits().maxBranchNodes()),
                    budget
                );
                mipMicros += (System.nanoTime() - tPolishMip) / 1_000L;
                totalLpSolves += polishMip.lpSolves();
                totalPivots += polishMip.totalPivots();
                if (polishMip.isFeasible()
                        && polishMip.objective() < mipRes.objective() - 1e-6
                        && computeMaxLpResidual(built.program, polishMip.primalUnsafe()) <= 0.1) {
                    CausalCutBatch polishCuts = findTransientCausalFeedbackCuts(
                        index, rmp, built, polishMip, transWitness, transientDemandMacro
                    );
                    if (!polishCuts.hasUnbootstrappedCycle() && isCausalCutBatchEmpty(polishCuts)) {
                        mipRes = polishMip;
                        if (polishMip.basis() != null) {
                            lastBasis = polishMip.basis();
                        }
                    }
                }
            }

            // 6b2. Fractional high-bulk split-cut separation: when the continuous LP uses a tiny
            //      fractional batch (0 < lpB < 0.25) of a high-bulk recipe (ioPhysicalBulk >= 64,
            //      e.g. sand_4x -> glass_4x for a 4-glass side dependency inside a 5x compressed query),
            //      integer rounding would explode 6561x. Separate & ban such branches when an acyclic
            //      lower-bulk alternative exists (never touches genuine >=0.25-batch bulk demand!).
            for (int fbRound = 0; fbRound < 5; fbRound++) {
                if (budget.isHardTimeExceeded() || budget.workCapHit()) {
                    break;
                }
                double[] fbPrimal = mipRes.primalUnsafe();
                List<BranchKey> badBulk = null;
                var fbIt = built.transBranchCol.long2IntEntrySet().fastIterator();
                while (fbIt.hasNext()) {
                    var e = fbIt.next();
                    double lpB = fbPrimal[e.getIntValue()];
                    if (lpB <= activeFlowEps || lpB >= 0.25) {
                        continue;
                    }
                    BranchKey bk = new BranchKey(unpackHi(e.getLongKey()), unpackLo(e.getLongKey()));
                    QuotientRecipe qr = index.graph().recipeOf(bk.quotientRecipeId());
                    QuotientBranch br = qr.branches().get(bk.branchIndex());
                    if (index.belief().pinnedRecipes().contains(br.key())) {
                        continue;
                    }
                    double ioBulk = branchIoPhysicalBulk(index, qr);
                    if (ioBulk < 64.0 || (1.0 - lpB) * ioBulk < 48.0) {
                        continue;
                    }
                    boolean touchesDirectDemand = false;
                    for (QuotientOutputSlot out : qr.outputs()) {
                        if (transientDemandMacro.containsKey(out.classId())) {
                            touchesDirectDemand = true;
                            break;
                        }
                    }
                    if (touchesDirectDemand) {
                        continue;
                    }
                    if (badBulk == null) {
                        badBulk = new ArrayList<>(4);
                    }
                    badBulk.add(bk);
                }
                if (badBulk == null || badBulk.isEmpty()) {
                    break;
                }
                IntArrayList fbSeeds = new IntArrayList(badBulk.size() * 2 + 4);
                List<BranchKey> fbApplied = new ArrayList<>(badBulk.size());
                for (BranchKey bk : badBulk) {
                    QuotientRecipe qr = index.graph().recipeOf(bk.quotientRecipeId());
                    boolean allAltOk = true;
                    for (QuotientOutputSlot out : qr.outputs()) {
                        if (!hasOrSeedAlternativeProducerForClass(
                            index, rmp, bk, out.classId(), allowSalvage, phaseAEnabledWormholes, transWitness, fbSeeds
                        )) {
                            allAltOk = false;
                            break;
                        }
                    }
                    if (!allAltOk) {
                        continue;
                    }
                    rmp.transientBranches.remove(bk);
                    rmp.causalBannedBranches.add(bk);
                    fbApplied.add(bk);
                    for (QuotientOutputSlot out : qr.outputs()) {
                        fbSeeds.add(out.classId());
                    }
                }
                if (fbApplied.isEmpty()) {
                    break;
                }
                var fbDemIt = transientDemandMacro.keySet().iterator();
                while (fbDemIt.hasNext()) {
                    fbSeeds.add(fbDemIt.nextInt());
                }
                closeWitnessSkeleton(index, rmp, fbSeeds.toIntArray(), true, transWitness);
                BuiltRmpProgram nextBuilt = buildRmpProgram(
                    index, query, rmp, transientDemandMacro, steadyDemandMacro,
                    assumedTransientClasses, assumedSteadyClasses, false
                );
                WarmStartBasis fbWarm = liftWarmStartBasis(built, nextBuilt, lastBasis);
                long tFbLp = System.nanoTime();
                MipSolveResult nextLp = backend.solveLpRelaxation(nextBuilt.program, fbWarm, budget);
                boolean lpOk = nextLp.isFeasible()
                        && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                if (!lpOk
                        && fbWarm != null
                        && nextLp.status() != MipSolveResult.Status.infeasible
                        && !budget.isHardTimeExceeded()
                        && !budget.workCapHit()) {
                    nextLp = backend.solveLpRelaxation(nextBuilt.program, null, budget);
                    lpOk = nextLp.isFeasible()
                            && computeMaxLpResidual(nextBuilt.program, nextLp.primalUnsafe()) <= 0.1;
                }
                pricingMicros += (System.nanoTime() - tFbLp) / 1_000L;
                totalLpSolves += nextLp.lpSolves();
                totalPivots += nextLp.totalPivots();
                if (!lpOk) {
                    for (BranchKey rb : fbApplied) {
                        rmp.causalBannedBranches.remove(rb);
                        rmp.transientBranches.add(rb);
                    }
                    break;
                }
                long tFbMip = System.nanoTime();
                MipSolveResult nextMip = backend.solveMip(
                    nextBuilt.program, nextLp.basis(), nextLp, Math.min(1, query.limits().maxReweightRounds()), 0, budget
                );
                mipMicros += (System.nanoTime() - tFbMip) / 1_000L;
                totalLpSolves += nextMip.lpSolves();
                totalPivots += nextMip.totalPivots();
                boolean acceptFb = nextMip.isFeasible()
                        && computeMaxLpResidual(nextBuilt.program, nextMip.primalUnsafe()) <= 0.1;
                if (acceptFb) {
                    CausalCutBatch fbCuts = findTransientCausalFeedbackCuts(
                        index, rmp, nextBuilt, nextMip, transWitness, transientDemandMacro
                    );
                    acceptFb = !fbCuts.hasUnbootstrappedCycle() && isCausalCutBatchEmpty(fbCuts);
                }
                if (!acceptFb) {
                    for (BranchKey rb : fbApplied) {
                        rmp.causalBannedBranches.remove(rb);
                        rmp.transientBranches.add(rb);
                    }
                    break;
                }
                built = nextBuilt;
                lastBasis = nextLp.basis();
                mipRes = nextMip;
            }
        }

        // 6c. Counterfactual foreign-ecosystem trim (Step 3): when Phase B converged cleanly without
        //     blockers but silently introduced unowned machines from non-native, non-established foreign
        //     mod ecosystems, run ONE fast (<3ms) zero-matrix-rebuild Dual-Simplex counterfactual probe
        //     locking those foreign facility binaries to 0. If a clean native route exists at reasonable
        //     cost, adopt it directly to eliminate gratuitous foreign-tech sprawl!
        if (!earlyHandoff
                && blockerDecisions.isEmpty()
                && query.hasTransient()
                && !budget.isSoftTimeExceeded()
                && !budget.workCapHit()) {
            MipSolveResult trimmed = tryCounterfactualForeignTechTrim(
                index,
                query,
                rmp,
                built,
                mipRes,
                lastBasis,
                transWitness,
                transientDemandMacro,
                backend,
                budget
            );
            if (trimmed != null) {
                mipRes = trimmed;
                totalLpSolves += trimmed.lpSolves();
                totalPivots += trimmed.totalPivots();
            }
        }

        // Final unbreakable causal-acyclicity gate (covers 6b2, 6c, and all post-cut passes):
        // NEVER decode a transient flow that still contains ANY unbootstrapped causal SCC!
        if (query.hasTransient()) {
            CausalCutBatch finalCausalCheck = findTransientCausalFeedbackCuts(
                index, rmp, built, mipRes, transWitness, transientDemandMacro
            );
            if (finalCausalCheck.hasUnbootstrappedCycle() || !isCausalCutBatchEmpty(finalCausalCheck)) {
                AcyclicFallbackSolve fallback = solveGuaranteedAcyclicFallback(
                    index,
                    query,
                    rmp,
                    transientDemandMacro,
                    steadyDemandMacro,
                    allowSalvage,
                    phaseAEnabledWormholes,
                    assumedTransientClasses,
                    assumedSteadyClasses,
                    transWitness,
                    steadyWitness,
                    backend,
                    budget
                );
                if (fallback != null) {
                    rmp = fallback.rmp();
                    built = fallback.built();
                    mipRes = fallback.mipRes();
                    lastBasis = fallback.basis();
                    totalLpSolves += fallback.lpSolves();
                    totalPivots += fallback.pivots();
                }
            }
        }

        // 7. Strict numerical & target-satisfaction verification before decoding:
        //    NEVER emit a feasible/optimal plan whose LP conservation residual broke or whose
        //    requested transient target row is unsatisfied!
        double finalResidual = computeMaxLpResidual(built.program, mipRes.primalUnsafe());
        if (!Double.isFinite(finalResidual)
                || finalResidual > 0.1
                || (query.hasTransient() && !allTransientTargetsCovered(built, mipRes.primalUnsafe(), transientDemandMacro))) {
            return failedResult(
                SolvedFlowResult.Status.numericalError,
                blockerDecisions,
                backend.backendId(),
                tTotalStart,
                index.reachabilityMicros(),
                "target_coverage_or_residual_guard_failed:res=" + finalResidual
            );
        }

        // 7b. World-domain risk gate: if a clean (non-early-handoff) plan was forced to rely on an
        //     unconfirmed cross-dimension, rare MC, or chest-loot world source whose domain has NOT been
        //     explicitly unlocked by the player, surface a single factorized worldDomainGate decision
        //     instead of silently assuming rare/dimension-gated drops.
        if (!earlyHandoff && blockerDecisions.isEmpty() && query.hasTransient()) {
            List<BlockerDecision> domainGates = collectUnconfirmedWorldDomainGates(index, built, mipRes.primalUnsafe());
            if (!domainGates.isEmpty()) {
                blockerDecisions = domainGates;
            }
        }

        // 8. Decode primal solution, attach frozen SolverCheckpoint, and verify LP residuals.
        WarmStartBasis ckptBasis = mipRes.basis() != null ? mipRes.basis() : lastBasis;
        SolverCheckpoint checkpoint = new SolverCheckpoint(
            query,
            index.belief(),
            earlyHandoff,
            built,
            rmp,
            ckptBasis,
            blockerDecisions,
            mipRes.primalUnsafe(),
            mipRes.dualUnsafe()
        );
        return decodeSolution(
            index,
            rmp,
            built,
            mipRes,
            transientDemandMacro,
            steadyDemandMacro,
            blockerDecisions,
            backend.backendId(),
            tTotalStart,
            index.reachabilityMicros(),
            phaseAMicros,
            pricingMicros,
            mipMicros,
            pricingRounds,
            pricedColumnsAdded,
            totalLpSolves,
            totalPivots,
            checkpoint
        );
    }

    private static boolean isSameQueryCore(ProductionQuery a, ProductionQuery b) {
        return a.mode() == b.mode()
                && a.objectiveProfile() == b.objectiveProfile()
                && a.transientDemands().equals(b.transientDemands())
                && a.steadyStateRatesPerSecond().equals(b.steadyStateRatesPerSecond());
    }

    /**
     * Attempts an in-place Dual-Simplex bound/cost hot-patch on {@code checkpoint} when the belief
     * delta only tightened bounds (recipe/resource ban, world block, stock edit on existing stock
     * columns) or changed preference costs without adding new facilities, wormholes, or pins.
     */
    private @Nullable SolvedFlowResult tryHotPatchCheckpoint(
        SolverCheckpoint checkpoint,
        BeliefReachabilityIndex nextIndex,
        ProductionQuery query,
        SolverBackend backend,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        WorkBudget budget,
        long tTotalStart
    ) {
        ProductionBeliefSnapshot prevB = checkpoint.belief();
        ProductionBeliefSnapshot nextB = nextIndex.belief();
        if (!prevB.ownedFacilityCounts().equals(nextB.ownedFacilityCounts())
                || !prevB.enabledWormholeIds().equals(nextB.enabledWormholeIds())
                || !prevB.pinnedRecipes().equals(nextB.pinnedRecipes())
                || !prevB.pinnedResourceRecipes().equals(nextB.pinnedResourceRecipes())
                || !prevB.confirmedWorldSources().equals(nextB.confirmedWorldSources())
                || !prevB.baseSupplyResources().equals(nextB.baseSupplyResources())
                || !prevB.worldDomainAccess().equals(nextB.worldDomainAccess())
                || !prevB.ecosystemStances().equals(nextB.ecosystemStances())
                || !prevB.preferredResources().equals(nextB.preferredResources())) {
            return null;
        }
        // Only handle monotonic bans/blocks/stock edits on already-present columns.
        if (!nextB.bannedResources().containsAll(prevB.bannedResources())
                || !nextB.bannedRecipes().containsAll(prevB.bannedRecipes())
                || !nextB.blockedWorldSources().containsAll(prevB.blockedWorldSources())) {
            return null;
        }

        BuiltRmpProgram prevBuilt = (BuiltRmpProgram) checkpoint.builtProgramInternal();
        ActiveRmpSpace prevRmp = (ActiveRmpSpace) checkpoint.rmpSpaceInternal();
        MipProgram baseProg = prevBuilt.program;
        double[] newCost = baseProg.costCopy();
        double[] newLb = baseProg.lowerBoundCopy();
        double[] newUb = baseProg.upperBoundCopy();
        QuotientGraph graph = nextIndex.graph();
        RecipeUniverse universe = nextIndex.model().universe();

        // Check stock changes: every newly stocked class must already have a transStockCol in prevBuilt.
        if (!prevB.ownedStock().equals(nextB.ownedStock())) {
            for (StackKey k : nextB.ownedStock().keySet()) {
                int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, k);
                if (resId < 0) {
                    continue;
                }
                int cid = graph.classIdOfResource(resId);
                if (!prevBuilt.transStockCol.containsKey(cid)) {
                    return null;
                }
            }
            var sIt = prevBuilt.transStockCol.int2IntEntrySet().fastIterator();
            while (sIt.hasNext()) {
                var e = sIt.next();
                int cid = e.getIntKey();
                int col = e.getIntValue();
                newUb[col] = nextIndex.isBannedClass(cid) ? 0.0 : nextIndex.ownedStockMacro(cid);
            }
        }

        // Clamp newly banned recipes & banned resources & blocked world sources to ub = 0.0.
        var bIt = prevBuilt.transBranchCol.long2IntEntrySet().fastIterator();
        while (bIt.hasNext()) {
            var e = bIt.next();
            long packed = e.getLongKey();
            int rid = unpackHi(packed);
            int bi = unpackLo(packed);
            int col = e.getIntValue();
            QuotientRecipe qr = graph.recipeOf(rid);
            QuotientBranch br = qr.branches().get(bi);
            if (nextIndex.isBranchBanned(qr, bi, br) || !nextIndex.isRecipeBaseEligible(rid, query.limits().allowStockOnlySalvage())) {
                newUb[col] = 0.0;
            } else
                if (!prevB.preferredSystems().equals(nextB.preferredSystems())
                        || !prevB.avoidedSystems().equals(nextB.avoidedSystems())
                        || !prevB.preferredRecipes().equals(nextB.preferredRecipes())) {
                            newCost[col] = computeBranchCost(nextIndex, qr, br, query.objectiveProfile(), false, computeMaxQueryPhysicalDemand(nextIndex, query));
                        }
        }
        var wIt = prevBuilt.transWorldCol.int2IntEntrySet().fastIterator();
        while (wIt.hasNext()) {
            var e = wIt.next();
            int cid = e.getIntKey();
            if (!nextIndex.isWorldSource(cid) || nextIndex.isBannedClass(cid)) {
                newUb[e.getIntValue()] = 0.0;
            }
        }
        for (StackKey bk : nextB.bannedResources()) {
            if (prevB.bannedResources().contains(bk)) {
                continue;
            }
            int resId = universe.resourceIdOf(bk);
            if (resId < 0) {
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            int facCol = prevBuilt.facilityBinaryCol.get(cid);
            if (facCol >= 0) {
                newUb[facCol] = 0.0;
            }
            // Clamp any hub transfer consuming the banned class.
            var htIt = prevBuilt.transHubTransferCol.long2IntEntrySet().fastIterator();
            while (htIt.hasNext()) {
                var e = htIt.next();
                if (unpackLo(e.getLongKey()) == cid) {
                    newUb[e.getIntValue()] = 0.0;
                }
            }
        }

        // Reuse the EXACT immutable CSC matrix arrays (triggers Ruiz scaling cache hit + Dual Simplex!).
        MipProgram patchedProg = MipProgram.createTrusted(
            baseProg.numRows(),
            baseProg.numCols(),
            baseProg.colStartUnsafe(),
            baseProg.rowIdxUnsafe(),
            baseProg.valuesUnsafe(),
            baseProg.rhsUnsafe(),
            newCost,
            newLb,
            newUb,
            baseProg.binaryVarColsUnsafe(),
            baseProg.fixedChargeWeightsUnsafe(),
            baseProg.preferredIncumbentBinaryColsUnsafe(),
            baseProg.indicatorGates()
        );

        long tMip = System.nanoTime();
        MipSolveResult hotRes = backend.solveMip(
            patchedProg,
            checkpoint.lastBasis(),
            null,
            query.limits().maxReweightRounds(),
            query.limits().maxBranchNodes(),
            budget
        );
        long mipMicros = (System.nanoTime() - tMip) / 1_000L;
        if (!hotRes.isFeasible()) {
            return null;
        }
        double res = computeMaxLpResidual(patchedProg, hotRes.primalUnsafe());
        if (!Double.isFinite(res) || res > 0.1 || !allTransientTargetsCovered(prevBuilt, hotRes.primalUnsafe(), transientDemandMacro)) {
            return null;
        }
        BuiltRmpProgram patchedBuilt = new BuiltRmpProgram(
            patchedProg,
            prevBuilt.transClassRow,
            prevBuilt.transHubRow,
            prevBuilt.steadyClassRow,
            prevBuilt.steadyHubRow,
            prevBuilt.transBranchCol,
            prevBuilt.transHubTransferCol,
            prevBuilt.transStockCol,
            prevBuilt.transWorldCol,
            prevBuilt.transAssumeColByClass,
            prevBuilt.transSurplusCol,
            prevBuilt.facilityBinaryCol,
            prevBuilt.steadyBranchCol,
            prevBuilt.steadyHubTransferCol,
            prevBuilt.steadyWorldCol,
            prevBuilt.steadyAssumeColByClass,
            prevBuilt.steadySurplusCol,
            prevBuilt.steadyMachineCountCol,
            prevBuilt.rowByTag,
            prevBuilt.rowTagByRow,
            prevBuilt.colByTag,
            prevBuilt.colTagByCol,
            prevBuilt.defaultSlackColByRow
        );
        CausalCutBatch cuts = findTransientCausalFeedbackCuts(
            nextIndex, prevRmp, patchedBuilt, hotRes, nextIndex.transientWitness(), transientDemandMacro
        );
        if (!cuts.containerBootstraps().isEmpty()
                || !cuts.byproductExclusions().isEmpty()
                || !cuts.workingCycles().isEmpty()
                || !cuts.branchCuts().isEmpty()
                || !cuts.hubMemberCuts().isEmpty()
                || !cuts.fallbackWitnessCuts().isEmpty()) {
            return null;
        }
        SolverCheckpoint nextCkpt = new SolverCheckpoint(
            query,
            nextB,
            false,
            patchedBuilt,
            prevRmp,
            hotRes.basis() != null ? hotRes.basis() : checkpoint.lastBasis(),
            List.of(),
            hotRes.primalUnsafe(),
            hotRes.dualUnsafe()
        );
        return decodeSolution(
            nextIndex,
            prevRmp,
            patchedBuilt,
            hotRes,
            transientDemandMacro,
            steadyDemandMacro,
            List.of(),
            backend.backendId(),
            tTotalStart,
            nextIndex.reachabilityMicros(),
            0L,
            0L,
            mipMicros,
            0,
            0,
            hotRes.lpSolves(),
            hotRes.totalPivots(),
            nextCkpt
        );
    }

    /**
     * In-place Dual-Simplex hot-patch for multi-turn early-handoff previews when the player confirms
     * one or more world-source / wormhole blockers while other blockers still remain ({@code needsPhaseA == true}).
     * Avoids re-running Phase A abduction and rebuilding a 1000+ row RMP on intermediate clicks!
     */
    private @Nullable SolvedFlowResult tryHotPatchEarlyHandoffCheckpoint(
        SolverCheckpoint checkpoint,
        BeliefReachabilityIndex nextIndex,
        ProductionQuery query,
        SolverBackend backend,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        WorkBudget budget,
        long tTotalStart
    ) {
        List<BlockerDecision> prevBlockers = checkpoint.blockerDecisions();
        if (prevBlockers.size() <= 1) {
            return null;
        }
        ProductionBeliefSnapshot prevB = checkpoint.belief();
        ProductionBeliefSnapshot nextB = nextIndex.belief();
        // Require pure monotonic unblocking (no bans, blocks, stock edits, or pins; facilities may only grow).
        if (!prevB.ownedStock().equals(nextB.ownedStock())
                || !prevB.bannedResources().equals(nextB.bannedResources())
                || !prevB.bannedRecipes().equals(nextB.bannedRecipes())
                || !prevB.blockedWorldSources().equals(nextB.blockedWorldSources())
                || !prevB.pinnedRecipes().equals(nextB.pinnedRecipes())
                || !prevB.pinnedResourceRecipes().equals(nextB.pinnedResourceRecipes())
                || !prevB.worldDomainAccess().equals(nextB.worldDomainAccess())
                || !prevB.ecosystemStances().equals(nextB.ecosystemStances())
                || !nextB.baseSupplyResources().containsAll(prevB.baseSupplyResources())
                || !nextB.confirmedWorldSources().containsAll(prevB.confirmedWorldSources())
                || !nextB.enabledWormholeIds().containsAll(prevB.enabledWormholeIds())) {
            return null;
        }
        for (var e : prevB.ownedFacilityCounts().entrySet()) {
            if (nextB.ownedFacilityCounts().getOrDefault(e.getKey(), 0) < e.getValue()) {
                return null;
            }
        }

        BuiltRmpProgram prevBuilt = (BuiltRmpProgram) checkpoint.builtProgramInternal();
        double[] prevPrimalCheck = checkpoint.lastPrimalCopy();
        QuotientGraph graph = nextIndex.graph();
        RecipeUniverse universe = nextIndex.model().universe();
        IntOpenHashSet resolvedOwnedFacClasses = new IntOpenHashSet(4);
        if (!prevB.ownedFacilityCounts().equals(nextB.ownedFacilityCounts())) {
            if (prevPrimalCheck == null || prevPrimalCheck.length != prevBuilt.program.numCols()) {
                return null;
            }
            for (var e : nextB.ownedFacilityCounts().entrySet()) {
                int prevCnt = prevB.ownedFacilityCounts().getOrDefault(e.getKey(), 0);
                if (e.getValue() <= prevCnt) {
                    continue;
                }
                int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, e.getKey());
                if (resId < 0) {
                    return null;
                }
                int cid = graph.classIdOfResource(resId);
                int aCol = prevBuilt.transAssumeColByClass.get(cid);
                int fCol = prevBuilt.facilityBinaryCol.get(cid);
                if (aCol < 0) {
                    return null;
                }
                if (fCol >= 0 && Math.abs(prevPrimalCheck[aCol] - prevPrimalCheck[fCol]) > 1e-4) {
                    return null;
                }
                resolvedOwnedFacClasses.add(cid);
            }
        }

        List<BlockerDecision> remainingBlockers = new ArrayList<>(prevBlockers.size());
        IntOpenHashSet resolvedWorldClasses = new IntOpenHashSet(4);
        int resolvedCount = 0;
        for (BlockerDecision bd : prevBlockers) {
            boolean resolved = false;
            if (bd.kind() == BlockerDecision.BlockerKind.wormholeGate && bd.wormholeId() != null) {
                resolved = nextB.enabledWormholeIds().contains(bd.wormholeId());
            } else if (bd.kind() == BlockerDecision.BlockerKind.unownedFacilityChain) {
                for (StackKey sk : bd.involvedResources()) {
                    int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, sk);
                    if (resId < 0) {
                        continue;
                    }
                    int cid = graph.classIdOfResource(resId);
                    if (nextIndex.ownedFacilityCount(cid) > 0 && resolvedOwnedFacClasses.contains(cid)) {
                        resolved = true;
                    }
                }
            } else
                if (bd.kind() == BlockerDecision.BlockerKind.unreachableSourceScc
                        || bd.kind() == BlockerDecision.BlockerKind.mandatoryBreederSeed) {
                            for (StackKey sk : bd.involvedResources()) {
                                int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, sk);
                                if (resId < 0) {
                                    continue;
                                }
                                int cid = graph.classIdOfResource(resId);
                                if (nextIndex.isWorldSource(cid)) {
                                    resolvedWorldClasses.add(cid);
                                    resolved = true;
                                }
                            }
                        } else
                    if (bd.kind() == BlockerDecision.BlockerKind.coRequiredCluster) {
                        boolean facCluster = bd.decisionId().startsWith("cluster_fac:");
                        List<StackKey> unresolvedMembers = new ArrayList<>();
                        for (StackKey sk : bd.involvedResources()) {
                            int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, sk);
                            if (resId < 0) {
                                continue;
                            }
                            int cid = graph.classIdOfResource(resId);
                            boolean memberOk = facCluster
                                    ? (nextIndex.ownedFacilityCount(cid) > 0 && resolvedOwnedFacClasses.contains(cid))
                                    : nextIndex.isWorldSource(cid);
                            if (memberOk) {
                                if (!facCluster) {
                                    resolvedWorldClasses.add(cid);
                                }
                                resolvedCount++;
                            } else {
                                unresolvedMembers.add(sk);
                            }
                        }
                        if (unresolvedMembers.isEmpty()) {
                            resolved = true;
                        } else if (unresolvedMembers.size() < bd.involvedResources().size()) {
                            remainingBlockers.add(
                                new BlockerDecision(
                                    bd.decisionId(),
                                    unresolvedMembers.size() == 1
                                            ? (facCluster ? BlockerKind.unownedFacilityChain : BlockerKind.unreachableSourceScc)
                                            : BlockerKind.coRequiredCluster,
                                    unresolvedMembers,
                                    bd.wormholeId(),
                                    bd.assumedMacroAmount(),
                                    bd.summary(),
                                    unresolvedMembers.size()
                                )
                            );
                            continue;
                        }
                    }
            if (resolved) {
                resolvedCount++;
            } else {
                remainingBlockers.add(bd);
            }
        }
        if (resolvedCount == 0 || remainingBlockers.isEmpty()) {
            return null;
        }

        ActiveRmpSpace prevRmp = (ActiveRmpSpace) checkpoint.rmpSpaceInternal();
        MipProgram baseProg = prevBuilt.program;
        double[] newCost = baseProg.costCopy();
        double[] newLb = baseProg.lowerBoundCopy();
        double[] newUb = baseProg.upperBoundCopy();

        // Re-map every newly confirmed world-source assumed column directly into transWorldCol with
        // real world-acquisition cost (CSC matrix A is 100% identical -> Ruiz cache hit + Dual Simplex!).
        Int2IntOpenHashMap nextTransWorldCol = new Int2IntOpenHashMap(prevBuilt.transWorldCol);
        nextTransWorldCol.defaultReturnValue(-1);
        Int2IntOpenHashMap nextTransAssumeCol = new Int2IntOpenHashMap(prevBuilt.transAssumeColByClass);
        nextTransAssumeCol.defaultReturnValue(-1);

        var fResIt = resolvedOwnedFacClasses.iterator();
        while (fResIt.hasNext()) {
            int cid = fResIt.nextInt();
            int aCol = nextTransAssumeCol.remove(cid);
            if (aCol >= 0) {
                newCost[aCol] = 0.0;
            }
        }

        var rIt = resolvedWorldClasses.iterator();
        while (rIt.hasNext()) {
            int cid = rIt.nextInt();
            int aCol = nextTransAssumeCol.remove(cid);
            if (aCol >= 0) {
                newCost[aCol] = scaleWorldCost(nextIndex.worldAcquisitionCost(cid), query.objectiveProfile());
                nextTransWorldCol.put(cid, aCol);
            }
        }
        // Also handle any newly confirmed world source whose class already has an assumption column.
        for (StackKey sk : nextB.confirmedWorldSources()) {
            if (prevB.confirmedWorldSources().contains(sk)) {
                continue;
            }
            int resId = BeliefReachabilityIndex.resolveResourceIdWithIdentityFallback(universe, sk);
            if (resId < 0) {
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            int aCol = nextTransAssumeCol.remove(cid);
            if (aCol >= 0) {
                newCost[aCol] = scaleWorldCost(nextIndex.worldAcquisitionCost(cid), query.objectiveProfile());
                nextTransWorldCol.put(cid, aCol);
            }
        }

        MipProgram patchedProg = MipProgram.createTrusted(
            baseProg.numRows(),
            baseProg.numCols(),
            baseProg.colStartUnsafe(),
            baseProg.rowIdxUnsafe(),
            baseProg.valuesUnsafe(),
            baseProg.rhsUnsafe(),
            newCost,
            newLb,
            newUb,
            baseProg.binaryVarColsUnsafe(),
            baseProg.fixedChargeWeightsUnsafe(),
            baseProg.preferredIncumbentBinaryColsUnsafe(),
            baseProg.indicatorGates()
        );

        long tMip = System.nanoTime();
        MipSolveResult hotRes;
        double[] prevPrimal = checkpoint.lastPrimalCopy();
        double[] prevDual = checkpoint.lastDualCopy();
        if (prevPrimal != null
                && prevDual != null
                && prevPrimal.length == patchedProg.numCols()
                && prevDual.length == patchedProg.numRows()) {
            // Monotonic world-source/wormhole confirmation ONLY lowers column costs while leaving
            // A, rhs, lb, ub 100% unchanged: the previously verified integer-feasible primal is
            // mathematically guaranteed to remain exact-conserved and integer-feasible (0 LP solves!).
            hotRes = new MipSolveResult(
                MipSolveResult.Status.feasibleHeuristic,
                patchedProg.evaluateTrueObjective(prevPrimal),
                prevPrimal,
                prevDual,
                checkpoint.lastBasis(),
                0,
                0,
                0,
                0,
                0,
                0L,
                backend.backendId(),
                ""
            );
        } else {
            hotRes = backend.solveMip(
                patchedProg,
                checkpoint.lastBasis(),
                null,
                Math.min(1, query.limits().maxReweightRounds()),
                0,
                budget
            );
        }
        long mipMicros = (System.nanoTime() - tMip) / 1_000L;
        if (!hotRes.isFeasible()) {
            return null;
        }
        double res = computeMaxLpResidual(patchedProg, hotRes.primalUnsafe());
        if (!Double.isFinite(res) || res > 0.1 || !allTransientTargetsCovered(prevBuilt, hotRes.primalUnsafe(), transientDemandMacro)) {
            return null;
        }

        BuiltRmpProgram patchedBuilt = new BuiltRmpProgram(
            patchedProg,
            prevBuilt.transClassRow,
            prevBuilt.transHubRow,
            prevBuilt.steadyClassRow,
            prevBuilt.steadyHubRow,
            prevBuilt.transBranchCol,
            prevBuilt.transHubTransferCol,
            prevBuilt.transStockCol,
            nextTransWorldCol,
            nextTransAssumeCol,
            prevBuilt.transSurplusCol,
            prevBuilt.facilityBinaryCol,
            prevBuilt.steadyBranchCol,
            prevBuilt.steadyHubTransferCol,
            prevBuilt.steadyWorldCol,
            prevBuilt.steadyAssumeColByClass,
            prevBuilt.steadySurplusCol,
            prevBuilt.steadyMachineCountCol,
            prevBuilt.rowByTag,
            prevBuilt.rowTagByRow,
            prevBuilt.colByTag,
            prevBuilt.colTagByCol,
            prevBuilt.defaultSlackColByRow
        );
        SolverCheckpoint nextCkpt = new SolverCheckpoint(
            query,
            nextB,
            true,
            patchedBuilt,
            prevRmp,
            hotRes.basis() != null ? hotRes.basis() : checkpoint.lastBasis(),
            remainingBlockers,
            hotRes.primalUnsafe(),
            hotRes.dualUnsafe()
        );
        return decodeSolution(
            nextIndex,
            prevRmp,
            patchedBuilt,
            hotRes,
            transientDemandMacro,
            steadyDemandMacro,
            remainingBlockers,
            backend.backendId(),
            tTotalStart,
            nextIndex.reachabilityMicros(),
            0L,
            0L,
            mipMicros,
            0,
            0,
            hotRes.lpSolves(),
            hotRes.totalPivots(),
            nextCkpt
        );
    }

    private record PhaseAResult(
        boolean feasible,
        IntOpenHashSet assumedTransientClasses,
        IntOpenHashSet assumedSteadyClasses,
        Set<String> enabledWormholeIds,
        List<BlockerDecision> blockers,
        int lpSolves,
        int pivots,
        @Nullable BuiltRmpProgram program,
        @Nullable WarmStartBasis basis,
        @Nullable ReachabilityWitness verifiedTransWitness,
        @Nullable ReachabilityWitness verifiedSteadyWitness
    ) {}

    /**
     * Strict Phase A lexicographic abduction (ZERO Big-M): all normal recipe costs = 0,
     * only minimal unreachable source SCC candidates have cost = 1.0 and unblocking wormholes = 2.0.
     */
    private PhaseAResult runPhaseALexicographicAbduction(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        int[] transientTargetClasses,
        int[] steadyTargetClasses,
        boolean allowSalvage,
        SolverBackend backend,
        WorkBudget budget
    ) {
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = graph.universe();

        IntOpenHashSet candTransAssume = new IntOpenHashSet();
        IntOpenHashSet candSteadyAssume = new IntOpenHashSet();
        Set<String> candWormholes = new LinkedHashSet<>();
        Map<Integer, MinimalUnreachableScc> sccByRepClass = new LinkedHashMap<>();
        IntOpenHashSet facilityOnlyClasses = new IntOpenHashSet();
        // Direct 1-2 hop disassembly descendants of the targets (e.g. target -> shard -> target):
        // never let circular disassembly shards short-circuit Phase A waves ahead of real craft trees!
        IntOpenHashSet targetDisassemblyProducts = collectTargetDisassemblyProducts(
            index, transientTargetClasses, steadyTargetClasses
        );
        // Never allow a target class that has at least one non-banned producer to enter candAssume at
        // normal cost 1.0 inside an unreachable SCC with its own inputs (e.g. {atm_star, atm_star_shard}):
        // target classes only ever enter via fallbackTargetClasses (cost 1000.0) if all producers fail!
        IntOpenHashSet targetClassesWithProducers = new IntOpenHashSet(
            transientTargetClasses.length + steadyTargetClasses.length + 2
        );
        for (int tc : transientTargetClasses) {
            if (graph.producersOfClass(tc).length > 0) {
                targetClassesWithProducers.add(tc);
            }
        }
        for (int sc : steadyTargetClasses) {
            if (graph.producersOfClass(sc).length > 0) {
                targetClassesWithProducers.add(sc);
            }
        }

        // Iteratively collect minimal unreachable source SCCs (up to 3 waves) so deep craft trees
        // like atm_star uncover true leaf blockers rather than falling back to the target itself.
        ReachabilityWitness transWitness = index.transientWitness();
        ReachabilityWitness steadyWitness = query.hasSteadyState() ? index.steadyWitness() : transWitness;
        boolean transWitnessOwned = false;
        boolean steadyWitnessOwned = false;
        for (int wave = 0; wave < 3; wave++) {
            boolean anyNew = false;
            if (query.hasTransient() && transientTargetClasses.length > 0) {
                IntArrayList stillBlocked = new IntArrayList();
                for (int tc : transientTargetClasses) {
                    if (!transWitness.reachable()[tc]) {
                        stillBlocked.add(tc);
                    }
                }
                if (!stillBlocked.isEmpty()) {
                    UnreachableBoundary b = index.extractMinimalUnreachableSourceSccs(
                        stillBlocked.toIntArray(),
                        true,
                        allowSalvage,
                        transWitness.reachable(),
                        candWormholes
                    );
                    facilityOnlyClasses.addAll(b.facilityOnlyClasses());
                    for (MinimalUnreachableScc scc : b.minimalSourceSccs()) {
                        for (int mc : scc.memberClasses()) {
                            if (index.isClassBanned(mc)
                                    || targetDisassemblyProducts.contains(mc)
                                    || targetClassesWithProducers.contains(mc)) {
                                continue;
                            }
                            if (candTransAssume.add(mc)) {
                                anyNew = true;
                            }
                            sccByRepClass.putIfAbsent(mc, scc);
                        }
                    }
                    if (candWormholes.addAll(b.unblockingWormholeIds())) {
                        anyNew = true;
                    }
                }
            }
            if (query.hasSteadyState() && steadyTargetClasses.length > 0) {
                IntArrayList stillBlocked = new IntArrayList();
                for (int sc : steadyTargetClasses) {
                    if (!steadyWitness.reachable()[sc]) {
                        stillBlocked.add(sc);
                    }
                }
                if (!stillBlocked.isEmpty()) {
                    UnreachableBoundary b = index.extractMinimalUnreachableSourceSccs(
                        stillBlocked.toIntArray(),
                        false,
                        false,
                        steadyWitness.reachable(),
                        candWormholes
                    );
                    facilityOnlyClasses.addAll(b.facilityOnlyClasses());
                    for (MinimalUnreachableScc scc : b.minimalSourceSccs()) {
                        for (int mc : scc.memberClasses()) {
                            if (index.isClassBanned(mc)
                                    || targetDisassemblyProducts.contains(mc)
                                    || targetClassesWithProducers.contains(mc)) {
                                continue;
                            }
                            if (candSteadyAssume.add(mc)) {
                                anyNew = true;
                            }
                            sccByRepClass.putIfAbsent(mc, scc);
                        }
                    }
                    if (candWormholes.addAll(b.unblockingWormholeIds())) {
                        anyNew = true;
                    }
                }
            }
            if (!anyNew) {
                break;
            }
            if (query.hasTransient()) {
                transWitness = index.extendForwardReachability(
                    transWitness, allowSalvage, candWormholes, candTransAssume, transWitnessOwned
                );
                transWitnessOwned = true;
            }
            if (query.hasSteadyState()) {
                steadyWitness = index.extendForwardReachability(
                    steadyWitness, false, candWormholes, candSteadyAssume, steadyWitnessOwned
                );
                steadyWitnessOwned = true;
            }
        }

        // In coupled bootstrap + steady mode, any steady-state assumption must also be available to the
        // transient factory-building layer (since new steady machines may depend on the same world source).
        if (query.hasTransient() && query.hasSteadyState()) {
            candTransAssume.addAll(candSteadyAssume);
            transWitness = index.extendForwardReachability(
                transWitness, allowSalvage, candWormholes, candTransAssume, transWitnessOwned
            );
            transWitnessOwned = true;
        }

        // If any target is STILL unreachable after 3 waves, allow direct target assumption ONLY as an
        // ultra-high-cost last-resort fallback so Phase A never cheats by assuming a craftable endgame
        // target (or its circular disassembly shards) directly when real leaf blockers exist.
        IntOpenHashSet fallbackTargetClasses = new IntOpenHashSet(targetDisassemblyProducts);
        boolean addedFallback = false;
        for (int tc : transientTargetClasses) {
            if (!transWitness.reachable()[tc]) {
                candTransAssume.add(tc);
                fallbackTargetClasses.add(tc);
                addedFallback = true;
            }
        }
        for (int sc : steadyTargetClasses) {
            if (!steadyWitness.reachable()[sc]) {
                candSteadyAssume.add(sc);
                fallbackTargetClasses.add(sc);
                addedFallback = true;
            }
        }
        if (addedFallback) {
            if (query.hasTransient()) {
                transWitness = index.extendForwardReachability(
                    transWitness, allowSalvage, candWormholes, candTransAssume, transWitnessOwned
                );
            }
            if (query.hasSteadyState()) {
                steadyWitness = index.extendForwardReachability(
                    steadyWitness, false, candWormholes, candSteadyAssume, steadyWitnessOwned
                );
            }
        }

        // Phase A minimizes abductive assumption mass only: solving on the lean witness skeleton
        // avoids 3-4x LP bloat from unrelated alternative subtrees while remaining 100% feasible.
        ActiveRmpSpace rmp = seedActiveRmp(
            index,
            query,
            transientDemandMacro,
            steadyDemandMacro,
            allowSalvage,
            candWormholes,
            candTransAssume,
            candSteadyAssume,
            transWitness,
            steadyWitness,
            false
        );

        BuiltRmpProgram phaseAProg = buildRmpProgram(
            index,
            query,
            rmp,
            transientDemandMacro,
            steadyDemandMacro,
            candTransAssume,
            candSteadyAssume,
            true,
            fallbackTargetClasses
        );
        WarmStartBasis witnessWarmStart = buildWitnessWarmStartBasis(
            phaseAProg, rmp, transWitness, steadyWitness
        );
        MipSolveResult res = backend.solveLpRelaxation(phaseAProg.program, witnessWarmStart, budget);
        IntOpenHashSet selectedTrans = new IntOpenHashSet();
        IntOpenHashSet selectedSteady = new IntOpenHashSet();
        Set<String> selectedWormholes = new LinkedHashSet<>();
        List<BlockerDecision> blockers = new ArrayList<>();
        Set<Integer> emittedSccReps = new LinkedHashSet<>();

        if (res.isFeasible()) {
            double[] primal = res.primalUnsafe();
            var taIt = phaseAProg.transAssumeColByClass.int2IntEntrySet().fastIterator();
            while (taIt.hasNext()) {
                var e = taIt.next();
                double val = primal[e.getIntValue()];
                if (val > phaseAAssumeEps) {
                    int cid = e.getIntKey();
                    selectedTrans.add(cid);
                    emitBlockerForClass(
                        cid, val, sccByRepClass, facilityOnlyClasses, graph, universe, emittedSccReps, blockers
                    );
                }
            }
            var saIt = phaseAProg.steadyAssumeColByClass.int2IntEntrySet().fastIterator();
            while (saIt.hasNext()) {
                var e = saIt.next();
                double val = primal[e.getIntValue()];
                if (val > phaseAAssumeEps) {
                    int cid = e.getIntKey();
                    selectedSteady.add(cid);
                    emitBlockerForClass(
                        cid, val, sccByRepClass, facilityOnlyClasses, graph, universe, emittedSccReps, blockers
                    );
                }
            }
            // Check which candidate wormhole recipes were actually used in Phase A.
            var tbIt = phaseAProg.transBranchCol.long2IntEntrySet().fastIterator();
            while (tbIt.hasNext()) {
                var e = tbIt.next();
                int col = e.getIntValue();
                if (primal[col] > phaseAAssumeEps) {
                    int rid = unpackHi(e.getLongKey());
                    if (index.model().regimeOf(rid) == RecipeRegime.wormholeInfrastructure) {
                        for (String whId : index.wormholeIdsOfRecipe(rid)) {
                            if (candWormholes.contains(whId) && selectedWormholes.add(whId)) {
                                blockers.add(
                                    new BlockerDecision(
                                        "wormhole:" + whId,
                                        BlockerKind.wormholeGate,
                                        List.of(),
                                        whId,
                                        primal[col],
                                        "Enable wormhole infrastructure system '" + whId + "' to unlock production"
                                    )
                                );
                            }
                        }
                    }
                }
            }
            var sbIt = phaseAProg.steadyBranchCol.long2IntEntrySet().fastIterator();
            while (sbIt.hasNext()) {
                var e = sbIt.next();
                int col = e.getIntValue();
                if (primal[col] > phaseAAssumeEps) {
                    int rid = unpackHi(e.getLongKey());
                    if (index.model().regimeOf(rid) == RecipeRegime.wormholeInfrastructure) {
                        for (String whId : index.wormholeIdsOfRecipe(rid)) {
                            if (candWormholes.contains(whId) && selectedWormholes.add(whId)) {
                                blockers.add(
                                    new BlockerDecision(
                                        "wormhole:" + whId,
                                        BlockerKind.wormholeGate,
                                        List.of(),
                                        whId,
                                        primal[col],
                                        "Enable wormhole infrastructure system '" + whId + "' for steady-state production"
                                    )
                                );
                            }
                        }
                    }
                }
            }
        } else {
            // If Phase A LP hit deep compressed-block scaling or budget, fall back directly to the exact
            // acyclic witness-leaf blockers certified by transWitness / steadyWitness.
            if (query.hasTransient() && transientTargetClasses.length > 0) {
                collectWitnessLeafAssumptions(
                    index, transientTargetClasses, transWitness, candTransAssume, candWormholes,
                    selectedTrans, selectedWormholes, sccByRepClass, facilityOnlyClasses, emittedSccReps, blockers
                );
            }
            if (query.hasSteadyState() && steadyTargetClasses.length > 0) {
                collectWitnessLeafAssumptions(
                    index, steadyTargetClasses, steadyWitness, candSteadyAssume, candWormholes,
                    selectedSteady, selectedWormholes, sccByRepClass, facilityOnlyClasses, emittedSccReps, blockers
                );
            }
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            selectedTrans.addAll(selectedSteady);
            // Also verify steady machine facilities are reachable in transient layer.
            if (!rmp.steadyMachineFacilities.isEmpty()) {
                int[] machArr = rmp.steadyMachineFacilities.toIntArray();
                ReachabilityWitness checkFac = computeReachabilityWithAssumptions(
                    index, true, allowSalvage, selectedWormholes, selectedTrans
                );
                boolean facUnreached = false;
                for (int mc : machArr) {
                    if (!checkFac.reachable()[mc]) {
                        facUnreached = true;
                        break;
                    }
                }
                if (facUnreached) {
                    collectWitnessLeafAssumptions(
                        index, machArr, transWitness, candTransAssume, candWormholes,
                        selectedTrans, selectedWormholes, sccByRepClass, facilityOnlyClasses, emittedSccReps, blockers
                    );
                }
            }
        }

        // Mathematical closure guarantee: verify that EVERY target is genuinely reachable under
        // (selectedWormholes, selectedTrans/selectedSteady) without relying on LP relaxation values
        // that may be numerically attenuated across multi-hop facility chains. If any target is still
        // unreachable, walk the exact Phase A acyclic witness tree to collect the exact leaf blockers!
        @Nullable
        ReachabilityWitness verifiedTransW = null;
        @Nullable
        ReachabilityWitness verifiedSteadyW = null;
        if (query.hasTransient() && transientTargetClasses.length > 0) {
            ReachabilityWitness checkW = computeReachabilityWithAssumptions(
                index, true, allowSalvage, selectedWormholes, selectedTrans
            );
            boolean anyUnreached = false;
            for (int tc : transientTargetClasses) {
                if (!checkW.reachable()[tc]) {
                    anyUnreached = true;
                    break;
                }
            }
            if (anyUnreached) {
                collectWitnessLeafAssumptions(
                    index,
                    transientTargetClasses,
                    transWitness,
                    candTransAssume,
                    candWormholes,
                    selectedTrans,
                    selectedWormholes,
                    sccByRepClass,
                    facilityOnlyClasses,
                    emittedSccReps,
                    blockers
                );
                verifiedTransW = index.extendForwardReachability(
                    checkW, allowSalvage, selectedWormholes, selectedTrans, true
                );
            } else {
                verifiedTransW = checkW;
            }
        }
        if (query.hasSteadyState() && steadyTargetClasses.length > 0) {
            ReachabilityWitness checkW = computeReachabilityWithAssumptions(
                index, false, false, selectedWormholes, selectedSteady
            );
            boolean anyUnreached = false;
            for (int sc : steadyTargetClasses) {
                if (!checkW.reachable()[sc]) {
                    anyUnreached = true;
                    break;
                }
            }
            if (anyUnreached) {
                collectWitnessLeafAssumptions(
                    index,
                    steadyTargetClasses,
                    steadyWitness,
                    candSteadyAssume,
                    candWormholes,
                    selectedSteady,
                    selectedWormholes,
                    sccByRepClass,
                    facilityOnlyClasses,
                    emittedSccReps,
                    blockers
                );
                verifiedSteadyW = index.extendForwardReachability(
                    checkW, false, selectedWormholes, selectedSteady, true
                );
            } else {
                verifiedSteadyW = checkW;
            }
        }

        List<BlockerDecision> rolledBlockers = rollupCoRequiredBlockerClusters(blockers);
        return new PhaseAResult(
            true,
            selectedTrans,
            selectedSteady,
            selectedWormholes,
            rolledBlockers,
            res.lpSolves(),
            res.totalPivots(),
            phaseAProg,
            res.isFeasible() ? res.basis() : null,
            verifiedTransW,
            verifiedSteadyW
        );
    }

    /**
     * Rolls up co-required AND-blockers sharing the same {@code (BlockerKind, mod namespace)} into a
     * single high-leverage {@link BlockerKind#coRequiredCluster} decision card so players confirm or
     * exclude an entire related prerequisite group (e.g. 4 AE2 inscriber presses) in one atomic click
     * instead of whack-a-mole turns.
     */
    private static List<BlockerDecision> rollupCoRequiredBlockerClusters(List<BlockerDecision> raw) {
        if (raw.size() <= 1) {
            return raw;
        }
        record GroupKey(BlockerKind kind, String namespace) {}
        Map<GroupKey, List<BlockerDecision>> grouped = new LinkedHashMap<>();
        List<BlockerDecision> passthrough = new ArrayList<>();
        for (BlockerDecision bd : raw) {
            if ((bd.kind() == BlockerKind.unownedFacilityChain || bd.kind() == BlockerKind.unreachableSourceScc)
                    && !bd.involvedResources().isEmpty()) {
                String ns = namespaceOfKey(bd.involvedResources().getFirst());
                grouped.computeIfAbsent(new GroupKey(bd.kind(), ns), k -> new ArrayList<>(4)).add(bd);
            } else {
                passthrough.add(bd);
            }
        }
        List<BlockerDecision> out = new ArrayList<>(passthrough.size() + grouped.size());
        out.addAll(passthrough);
        for (Map.Entry<GroupKey, List<BlockerDecision>> ge : grouped.entrySet()) {
            List<BlockerDecision> list = ge.getValue();
            if (list.size() == 1) {
                out.add(list.getFirst());
                continue;
            }
            GroupKey gk = ge.getKey();
            Set<StackKey> uniqueLeads = new LinkedHashSet<>(list.size() * 2);
            double sumAmt = 0.0;
            for (BlockerDecision bd : list) {
                if (!bd.involvedResources().isEmpty()) {
                    uniqueLeads.add(bd.involvedResources().getFirst());
                }
                sumAmt += bd.assumedMacroAmount();
            }
            List<StackKey> members = List.copyOf(uniqueLeads);
            boolean facCluster = gk.kind() == BlockerKind.unownedFacilityChain;
            String lead = members.getFirst().displayId();
            String prefix = facCluster ? "cluster_fac:" : "cluster_src:";
            String summary = (facCluster ? "Co-required '" : "Co-required '")
                    + gk.namespace()
                    + (facCluster ? "' facilities (" : "' world sources (")
                    + members.size()
                    + " items, e.g. "
                    + lead
                    + "): confirm all at once or exclude";
            out.add(
                new BlockerDecision(
                    prefix + gk.namespace(),
                    BlockerKind.coRequiredCluster,
                    members,
                    null,
                    sumAmt,
                    summary,
                    members.size()
                )
            );
        }
        // Sort high-leverage clusters and wormhole gates first for maximum information gain per click.
        out.sort((a, b) -> {
            int pa = blockerPriority(a);
            int pb = blockerPriority(b);
            if (pa != pb) {
                return Integer.compare(pb, pa);
            }
            int sa = Integer.compare(b.involvedResources().size(), a.involvedResources().size());
            return sa != 0 ? sa : a.decisionId().compareTo(b.decisionId());
        });
        return List.copyOf(out);
    }

    private static int blockerPriority(BlockerDecision bd) {
        return switch (bd.kind()) {
            case wormholeGate -> 50;
            case worldDomainGate -> 45;
            case coRequiredCluster -> 40;
            case unownedFacilityChain -> 30;
            case mandatoryBreederSeed -> 25;
            case unreachableSourceScc -> 20;
        };
    }

    /**
     * Fast zero-matrix-rebuild counterfactual summary from an existing {@link SolverCheckpoint},
     * supporting locking foreign ecosystems or re-scoring objective intents in a few milliseconds.
     */
    public record CounterfactualProbeSummary(
        boolean feasible,
        int activeBranches,
        int newFacilities,
        Set<String> newFacilityNamespaces,
        double objectiveValue
    ) {}

    public @Nullable CounterfactualProbeSummary probeCounterfactual(
        SolverCheckpoint checkpoint,
        BeliefReachabilityIndex index,
        Set<String> lockForeignNamespaces,
        @Nullable ObjectiveProfile overrideProfile,
        SolverBackend backend
    ) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        Objects.requireNonNull(index, "index");
        Objects.requireNonNull(lockForeignNamespaces, "lockForeignNamespaces");
        Objects.requireNonNull(backend, "backend");
        if (checkpoint.isEarlyHandoff()) {
            return null;
        }
        BuiltRmpProgram prevBuilt = (BuiltRmpProgram) checkpoint.builtProgramInternal();
        MipProgram baseProg = prevBuilt.program;
        double[] newCost = baseProg.costCopy();
        double[] newUb = baseProg.upperBoundCopy();
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = index.model().universe();
        ProductionQuery query = checkpoint.query();
        ObjectiveProfile profile = overrideProfile != null ? overrideProfile : query.objectiveProfile();

        if (!lockForeignNamespaces.isEmpty()) {
            IntOpenHashSet lockedYCols = new IntOpenHashSet(8);
            var fIt = prevBuilt.facilityBinaryCol.int2IntEntrySet().fastIterator();
            while (fIt.hasNext()) {
                var e = fIt.next();
                int fc = e.getIntKey();
                if (index.ownedFacilityCount(fc) > 0) {
                    continue;
                }
                int[] resIds = graph.classOf(fc).memberResourceIdsUnsafe();
                String ns = resIds.length > 0 ? namespaceOfKey(universe.resourceOf(resIds[0])) : "minecraft";
                if (lockForeignNamespaces.contains(ns)) {
                    int yCol = e.getIntValue();
                    newUb[yCol] = 0.0;
                    lockedYCols.add(yCol);
                }
            }
            for (MipProgram.IndicatorGate gate : baseProg.indicatorGates()) {
                if (lockedYCols.contains(gate.binaryCol())) {
                    for (int cc : gate.controlledColsUnsafe()) {
                        newUb[cc] = 0.0;
                    }
                }
            }
        }
        if (overrideProfile != null && overrideProfile != query.objectiveProfile()) {
            double facFixed = switch (profile) {
                case oneOffHandcraft -> 65.0;
                case minimalNewMachines -> 40.0;
                case minimalSteps -> 12.0;
                case minimalRawResources -> 8.0;
                case homebound -> 16.0;
                case balanced -> 18.0;
            };
            Set<String> nativeNs = computeNativeEcosystemNamespaces(index, query);
            var fIt = prevBuilt.facilityBinaryCol.int2IntEntrySet().fastIterator();
            while (fIt.hasNext()) {
                var e = fIt.next();
                int fc = e.getIntKey();
                if (index.ownedFacilityCount(fc) > 0) {
                    continue;
                }
                int[] resIds = graph.classOf(fc).memberResourceIdsUnsafe();
                String ns = resIds.length > 0 ? namespaceOfKey(universe.resourceOf(resIds[0])) : "minecraft";
                double mult = nativeNs.contains(ns) ? 1.0 : (profile == ObjectiveProfile.oneOffHandcraft ? 2.5 : 1.35);
                newCost[e.getIntValue()] = facFixed * mult;
            }
            var wIt = prevBuilt.transWorldCol.int2IntEntrySet().fastIterator();
            while (wIt.hasNext()) {
                var e = wIt.next();
                newCost[e.getIntValue()] = scaleWorldCost(index.worldAcquisitionCost(e.getIntKey()), profile);
            }
            var bIt = prevBuilt.transBranchCol.long2IntEntrySet().fastIterator();
            while (bIt.hasNext()) {
                var e = bIt.next();
                long packed = e.getLongKey();
                QuotientRecipe qr = graph.recipeOf(unpackHi(packed));
                QuotientBranch br = qr.branches().get(unpackLo(packed));
                newCost[e.getIntValue()] = computeBranchCost(index, qr, br, profile, false);
            }
        }

        MipProgram probeProg = MipProgram.createTrusted(
            baseProg.numRows(),
            baseProg.numCols(),
            baseProg.colStartUnsafe(),
            baseProg.rowIdxUnsafe(),
            baseProg.valuesUnsafe(),
            baseProg.rhsUnsafe(),
            newCost,
            baseProg.lowerBoundUnsafe(),
            newUb,
            baseProg.binaryVarColsUnsafe(),
            baseProg.fixedChargeWeightsUnsafe(),
            baseProg.preferredIncumbentBinaryColsUnsafe(),
            baseProg.indicatorGates()
        );
        WorkBudget probeBudget = new WorkBudget(System.nanoTime(), 40_000_000L, 80_000_000L, 12_000L);
        MipSolveResult res = backend.solveMip(probeProg, checkpoint.lastBasis(), null, 1, 2, probeBudget);
        if (!res.isFeasible()) {
            return new CounterfactualProbeSummary(false, 0, 0, Set.of(), Double.POSITIVE_INFINITY);
        }
        double[] primal = res.primalUnsafe();
        double residual = computeMaxLpResidual(probeProg, primal);
        if (!Double.isFinite(residual) || residual > 0.1) {
            return new CounterfactualProbeSummary(false, 0, 0, Set.of(), Double.POSITIVE_INFINITY);
        }
        int activeBranches = 0;
        var bIt = prevBuilt.transBranchCol.long2IntEntrySet().fastIterator();
        while (bIt.hasNext()) {
            if (primal[bIt.next().getIntValue()] > 1e-6) {
                activeBranches++;
            }
        }
        int newFacs = 0;
        Set<String> newFacNs = new LinkedHashSet<>();
        var fIt = prevBuilt.facilityBinaryCol.int2IntEntrySet().fastIterator();
        while (fIt.hasNext()) {
            var e = fIt.next();
            if (primal[e.getIntValue()] > 0.5 && index.ownedFacilityCount(e.getIntKey()) == 0) {
                newFacs++;
                int[] resIds = graph.classOf(e.getIntKey()).memberResourceIdsUnsafe();
                if (resIds.length > 0) {
                    newFacNs.add(namespaceOfKey(universe.resourceOf(resIds[0])));
                }
            }
        }
        return new CounterfactualProbeSummary(
            true,
            activeBranches,
            newFacs,
            Set.copyOf(newFacNs),
            res.objective()
        );
    }

    private static void collectWitnessLeafAssumptions(
        BeliefReachabilityIndex index,
        int[] targetClasses,
        ReachabilityWitness witness,
        IntOpenHashSet candAssume,
        Set<String> candWormholes,
        IntOpenHashSet selectedAssume,
        Set<String> selectedWormholes,
        Map<Integer, MinimalUnreachableScc> sccByRepClass,
        IntOpenHashSet facilityOnlyClasses,
        Set<Integer> emittedSccReps,
        List<BlockerDecision> blockers
    ) {
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = graph.universe();
        int[] wRec = witness.witnessRecipe();
        int[] wBranch = witness.witnessBranch();
        int[] wFac = witness.witnessFacility();
        int[] wHubMem = witness.witnessHubMember();

        IntOpenHashSet visited = new IntOpenHashSet(64);
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        for (int tc : targetClasses) {
            if (visited.add(tc)) {
                stack.add(tc);
            }
        }
        while (!stack.isEmpty()) {
            int cid = stack.poll();
            int rid = wRec[cid];
            if (rid < 0) {
                if (candAssume.contains(cid) && selectedAssume.add(cid)) {
                    emitBlockerForClass(
                        cid, 1.0, sccByRepClass, facilityOnlyClasses, graph, universe, emittedSccReps, blockers
                    );
                }
                continue;
            }
            if (index.model().regimeOf(rid) == RecipeRegime.wormholeInfrastructure) {
                for (String whId : index.wormholeIdsOfRecipe(rid)) {
                    if (candWormholes.contains(whId) && selectedWormholes.add(whId)) {
                        blockers.add(
                            new BlockerDecision(
                                "wormhole:" + whId,
                                BlockerKind.wormholeGate,
                                List.of(),
                                whId,
                                1.0,
                                "Enable wormhole infrastructure system '" + whId + "' to unlock production"
                            )
                        );
                    }
                }
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            int fac = wFac[cid];
            if (fac >= 0 && visited.add(fac)) {
                stack.add(fac);
            }
            int bi = wBranch[cid];
            if (bi >= 0 && bi < qr.branches().size()) {
                QuotientBranch br = qr.branches().get(bi);
                for (int[] cg : index.channelClassGroupsOf(br)) {
                    for (int cc : cg) {
                        if (witness.reachable()[cc]) {
                            if (visited.add(cc)) {
                                stack.add(cc);
                            }
                            break;
                        }
                    }
                }
            }
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                int mc = hub.isSingleton() ? hub.memberClassIdsUnsafe()[0] : wHubMem[hub.hubId()];
                if (mc >= 0 && visited.add(mc)) {
                    stack.add(mc);
                }
            }
        }
    }

    private static void emitBlockerForClass(
        int cid,
        double assumedAmount,
        Map<Integer, MinimalUnreachableScc> sccByRepClass,
        IntOpenHashSet facilityOnlyClasses,
        QuotientGraph graph,
        RecipeUniverse universe,
        Set<Integer> emittedReps,
        List<BlockerDecision> blockers
    ) {
        // Always anchor the blocker decision on the exact class `cid` that Phase A LP / witness
        // actually used to unblock the target. Never overwrite `cid` with an arbitrary lexicographically
        // first member of a large SCC (which may fail to unblock `cid` in AND-hypergraphs and cause
        // non-converging prompt loops).
        if (!emittedReps.add(cid)) {
            return;
        }
        MinimalUnreachableScc scc = sccByRepClass.get(cid);
        List<StackKey> keys = new ArrayList<>();
        StackKey primaryKey = universe.resourceOf(graph.classOf(cid).canonicalResourceId());
        keys.add(primaryKey);
        if (scc != null && scc.memberClasses().length > 1) {
            for (int mc : scc.memberClasses()) {
                if (mc == cid) {
                    continue;
                }
                keys.add(universe.resourceOf(graph.classOf(mc).canonicalResourceId()));
                if (keys.size() >= 6) {
                    break;
                }
            }
        }
        boolean isFac = facilityOnlyClasses.contains(cid) || (scc != null && scc.facilityOnly());
        BlockerKind kind = isFac
                ? BlockerKind.unownedFacilityChain
                : BlockerKind.unreachableSourceScc;
        String label = primaryKey.displayId();
        String summary = scc != null && scc.memberClasses().length > 1 && !isFac
                ? "Unreachable source cycle (" + scc.memberClasses().length + " items, key: " + label
                        + "): mark as world source or owned stock"
                : (kind == BlockerKind.unownedFacilityChain
                        ? "Required facility '" + label + "' has no reachable build tree: mark as owned facility"
                        : "Missing world source '" + label + "': mark as world-obtainable or owned stock");
        blockers.add(
            new BlockerDecision(
                (kind == BlockerKind.unownedFacilityChain ? "fac:" : "scc:") + label,
                kind,
                keys,
                null,
                assumedAmount,
                summary
            )
        );
    }

    /**
     * Value-proportional Phase A assumption cost: prevents the continuous Phase A LP from cheating
     * by assuming 1 unit of a complex high-tier crafted intermediate (which saves 10-50 units of raw
     * leaf flow under flat unit cost 1.0) instead of tracing down to the true minimal leaf root causes.
     * Purely structural & zero-hardcode: uses Knuth monotone creation value + producer presence.
     */
    private static double phaseAAssumeCost(
        BeliefReachabilityIndex index,
        int cid,
        boolean isDirectFallback
    ) {
        if (isDirectFallback) {
            return 10_000.0;
        }
        QuotientGraph graph = index.graph();
        StackKey key = graph.universe().resourceOf(graph.classOf(cid).canonicalResourceId());
        double knuth = index.model().creationValues().latticeUnitValueOf(cid);
        double valueScale = (Double.isFinite(knuth) && knuth > 1.0)
                ? Math.min(200.0, knuth)
                : 1.0;
        boolean hasProducer = graph.producersOfClass(cid).length > 0;
        double base = index.hasDisabledWormholeProducer(cid) ? 50.0 : 1.0;
        // Crafted intermediates inside an unreachable SCC must cost strictly more than the sum of
        // their raw leaf inputs, and bulk-compressed classes must scale with their unpacking factor
        // so continuous Phase A cannot shrink assumed flow to 1e-9 by assuming a 9x compressed block.
        double cost = base * valueScale * (hasProducer ? 2.5 : 1.0);
        double unpack = index.unpackScale(cid);
        if (unpack > 1.0) {
            cost *= Math.min(1e10, unpack) * 1.25;
        }
        if (key.hasExtraComponents()) {
            cost *= 1.5;
        }
        if (!"minecraft".equals(namespaceOfKey(key))) {
            cost += 0.02;
        }
        return cost;
    }

    /**
     * Collects classes produced by 1-2 hop disassembly recipes consuming a target class as a singleton
     * input (e.g. {@code target -> shard -> target}) so Phase A never short-circuits real craft trees
     * via circular self-disassembly shards.
     */
    private static IntOpenHashSet collectTargetDisassemblyProducts(
        BeliefReachabilityIndex index,
        int[] transientTargetClasses,
        int[] steadyTargetClasses
    ) {
        QuotientGraph graph = index.graph();
        IntOpenHashSet targets = new IntOpenHashSet(transientTargetClasses.length + steadyTargetClasses.length + 2);
        for (int tc : transientTargetClasses) {
            targets.add(tc);
        }
        for (int sc : steadyTargetClasses) {
            targets.add(sc);
        }
        IntOpenHashSet descendants = new IntOpenHashSet(8);
        IntOpenHashSet frontier = new IntOpenHashSet(targets);
        for (int depth = 0; depth < 2 && !frontier.isEmpty(); depth++) {
            IntOpenHashSet next = new IntOpenHashSet(8);
            var fIt = frontier.iterator();
            while (fIt.hasNext()) {
                int src = fIt.nextInt();
                for (int rid : graph.directConsumersOfClass(src)) {
                    QuotientRecipe qr = graph.recipeOf(rid);
                    if (qr.inputs().size() != 1) {
                        continue;
                    }
                    QuotientPoolHub hub = graph.poolHubOf(qr.inputs().getFirst().hubId());
                    if (!hub.isSingleton() || hub.memberClassIdsUnsafe()[0] != src) {
                        continue;
                    }
                    for (QuotientOutputSlot out : qr.outputs()) {
                        int oc = out.classId();
                        if (!targets.contains(oc) && !index.isWorldSource(oc) && descendants.add(oc)) {
                            next.add(oc);
                        }
                    }
                }
            }
            frontier = next;
        }
        // Exclude inputs explicitly required by a user hard-pinned recipe for any target class
        // so pinning e.g. atm_star_from_shards expands the pinned recipe cleanly instead of assuming the target!
        if (!index.belief().pinnedRecipes().isEmpty()) {
            var tIt = targets.iterator();
            while (tIt.hasNext()) {
                int tc = tIt.nextInt();
                for (int rid : graph.producersOfClass(tc)) {
                    QuotientRecipe qr = graph.recipeOf(rid);
                    boolean isPinned = false;
                    for (QuotientBranch br : qr.branches()) {
                        if (index.belief().pinnedRecipes().contains(br.key())) {
                            isPinned = true;
                            break;
                        }
                    }
                    if (!isPinned) {
                        continue;
                    }
                    for (QuotientInputSlot slot : qr.inputs()) {
                        for (int mc : graph.poolHubOf(slot.hubId()).memberClassIdsUnsafe()) {
                            descendants.remove(mc);
                        }
                    }
                }
            }
        }
        return descendants;
    }

    private ReachabilityWitness computeReachabilityWithAssumptions(
        BeliefReachabilityIndex index,
        boolean includeStock,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet extraAssumedSeeds
    ) {
        ReachabilityWitness base = includeStock ? index.transientWitness() : index.steadyWitness();
        return index.extendForwardReachability(
            base,
            allowSalvage,
            extraWormholes,
            extraAssumedSeeds.isEmpty() ? null : extraAssumedSeeds
        );
    }

    private static final class ActiveRmpSpace {
        final IntOpenHashSet transientClasses = new IntOpenHashSet(128);
        final IntOpenHashSet transientHubs = new IntOpenHashSet(64);
        final Int2ObjectOpenHashMap<IntOpenHashSet> transientHubMembers = new Int2ObjectOpenHashMap<>(64);
        final LinkedHashSet<BranchKey> transientBranches = new LinkedHashSet<>(256);

        final IntOpenHashSet steadyClasses = new IntOpenHashSet(64);
        final IntOpenHashSet steadyHubs = new IntOpenHashSet(32);
        final Int2ObjectOpenHashMap<IntOpenHashSet> steadyHubMembers = new Int2ObjectOpenHashMap<>(32);
        final LinkedHashSet<BranchKey> steadyBranches = new LinkedHashSet<>(128);

        /** Required facility class per branch (-1 if hand-craftable or owned/no buildable item). */
        final Map<BranchKey, Integer> branchPrimaryFacility = new HashMap<>(256);
        final Map<BranchKey, IntArrayList> branchCatalystFacilities = new HashMap<>(64);
        final IntOpenHashSet unownedTransientFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet steadyMachineFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet witnessSkeletonFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet activeBreederSccs = new IntOpenHashSet(8);
        final Int2DoubleOpenHashMap facilityCapFloor = new Int2DoubleOpenHashMap(32);
        final Map<BranchKey, Double> branchCapFloor = new HashMap<>(64);
        int facilityCapBranchCount = -1;
        final Set<BranchKey> causalBannedBranches = new HashSet<>(8);
        final Int2ObjectOpenHashMap<IntOpenHashSet> causalBannedHubMembers = new Int2ObjectOpenHashMap<>(8);
        final LongOpenHashSet detectedContainerRemainders = new LongOpenHashSet(8);
        final LongOpenHashSet excludedByproductOutputs = new LongOpenHashSet(8);
        final List<WorkingCapitalCycle> detectedWorkingCycles = new ArrayList<>(4);
        boolean allowSalvage;
        Set<String> enabledWormholes = Set.of();
        @Nullable
        ReachabilityWitness activeTransWitness;
    }

    private ActiveRmpSpace seedActiveRmp(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet assumedTransClasses,
        IntOpenHashSet assumedSteadyClasses,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness,
        boolean includeLocalAlternatives
    ) {
        return seedActiveRmp(
            index,
            query,
            transientDemandMacro,
            steadyDemandMacro,
            allowSalvage,
            extraWormholes,
            assumedTransClasses,
            assumedSteadyClasses,
            transWitness,
            steadyWitness,
            includeLocalAlternatives,
            false
        );
    }

    private ActiveRmpSpace seedActiveRmp(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet assumedTransClasses,
        IntOpenHashSet assumedSteadyClasses,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness,
        boolean includeLocalAlternatives,
        boolean zeroNewMachineAltsOnly
    ) {
        ActiveRmpSpace rmp = new ActiveRmpSpace();
        rmp.allowSalvage = allowSalvage;
        rmp.enabledWormholes = extraWormholes;
        rmp.activeTransWitness = transWitness;
        if (query.hasSteadyState()) {
            int[] steadySeeds = steadyDemandMacro.keySet().toIntArray();
            closeWitnessSkeleton(index, rmp, steadySeeds, false, steadyWitness);
            rmp.witnessSkeletonFacilities.addAll(rmp.steadyMachineFacilities);
            if (includeLocalAlternatives) {
                seedWitnessClosedAlternatives(index, rmp, false, false, extraWormholes, steadyWitness, zeroNewMachineAltsOnly, steadySeeds);
            }
        }
        if (query.hasTransient()) {
            IntArrayList transSeeds = new IntArrayList(transientDemandMacro.size() + rmp.steadyMachineFacilities.size());
            var tIt = transientDemandMacro.keySet().iterator();
            while (tIt.hasNext()) {
                transSeeds.add(tIt.nextInt());
            }
            // In coupled mode, steady-state machines that exceed owned counts must also be crafted in transient!
            if (query.hasSteadyState()) {
                var fIt = rmp.steadyMachineFacilities.iterator();
                while (fIt.hasNext()) {
                    transSeeds.add(fIt.nextInt());
                }
            }
            int[] seedArr = transSeeds.toIntArray();
            closeWitnessSkeleton(index, rmp, seedArr, true, transWitness);
            rmp.witnessSkeletonFacilities.addAll(rmp.unownedTransientFacilities);
            if (includeLocalAlternatives) {
                seedWitnessClosedAlternatives(index, rmp, true, allowSalvage, extraWormholes, transWitness, zeroNewMachineAltsOnly, seedArr);
            }
        }
        return rmp;
    }

    /**
     * Traces backward along the strictly acyclic forward-reachability witness tree from {@code seedClasses}
     * all the way to world sources / owned stock / generators WITHOUT truncation, guaranteeing that the
     * Restricted Master Problem LP is 100% feasible on solve #1.
     */
    private void closeWitnessSkeleton(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        int[] seedClasses,
        boolean transientLayer,
        ReachabilityWitness witness
    ) {
        QuotientGraph graph = index.graph();
        IntOpenHashSet activeClasses = transientLayer ? rmp.transientClasses : rmp.steadyClasses;
        IntOpenHashSet activeHubs = transientLayer ? rmp.transientHubs : rmp.steadyHubs;
        Int2ObjectOpenHashMap<IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        int[] wRec = witness.witnessRecipe();
        int[] wBranch = witness.witnessBranch();
        int[] wFac = witness.witnessFacility();
        int[] wHubMem = witness.witnessHubMember();
        int[] reachRank = witness.reachRank();
        boolean[] reachable = witness.reachable();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();

        IntOpenHashSet expanded = new IntOpenHashSet(seedClasses.length * 4 + 16);
        ArrayDeque<Integer> stack = new ArrayDeque<>(seedClasses.length * 2 + 16);
        for (int cid : seedClasses) {
            activeClasses.add(cid);
            if (expanded.add(cid)) {
                stack.add(cid);
            }
        }

        while (!stack.isEmpty()) {
            int cid = stack.poll();
            int breeder = index.breederSccOfClass(cid);
            if (breeder >= 0) {
                rmp.activeBreederSccs.add(breeder);
            }
            int rid = wRec[cid];
            if (rid < 0) {
                continue; // Seed class (world source, owned stock, or owned facility).
            }
            int bi = wBranch[cid];
            BranchKey bk = new BranchKey(rid, bi);
            if (transientLayer && rmp.causalBannedBranches.contains(bk)) {
                continue;
            }
            if (!activeBranches.add(bk)) {
                // Even when bk is already in activeBranches (e.g. after a hubMemberCut), ensure its
                // witness hub member wHubMem[hubId] is present and expanded so witness feasibility holds!
                QuotientRecipe existingQr = graph.recipeOf(rid);
                for (QuotientInputSlot slot : existingQr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int mc = hub.memberClassIdsUnsafe()[0];
                        activeClasses.add(mc);
                        if (expanded.add(mc)) {
                            stack.add(mc);
                        }
                        continue;
                    }
                    int hubId = hub.hubId();
                    activeHubs.add(hubId);
                    IntOpenHashSet members = hubMembers.computeIfAbsent(hubId, k -> new IntOpenHashSet(4));
                    int wMem = wHubMem[hubId];
                    if (wMem >= 0) {
                        members.add(wMem);
                        activeClasses.add(wMem);
                        if (expanded.add(wMem)) {
                            stack.add(wMem);
                        }
                    }
                }
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            QuotientBranch br = qr.branches().get(bi);
            int minOutRank = minOutputReachRank(graph, qr, reachRank);
            // Resolve the cheapest reachable machine strictly upstream of qr's witnessed output
            // (reachRank < reachRank[cid]) so witness branches NEVER form machine self-bootstrap cycles!
            int bestFac = selectBestFacilityClass(index, qr, rid, bi, transientLayer, reachable, reachRank, reachRank[cid]);
            int facClass;
            if (bestFac == -1) {
                facClass = -1;
            } else
                if (bestFac >= 0
                        && (!transientLayer
                                || index.ownedFacilityCount(bestFac) > 0
                                || reachRank[bestFac] < reachRank[cid])) {
                                    facClass = bestFac;
                                } else {
                                    facClass = wFac[cid];
                                }

            // Outputs & container returns.
            for (QuotientOutputSlot out : qr.outputs()) {
                activeClasses.add(out.classId());
            }
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                activeClasses.add(graph.classIdOfResource(ret.resourceId()));
            }

            // Primary facility & reusable catalysts.
            rmp.branchPrimaryFacility.put(bk, facClass);
            if (facClass >= 0) {
                if (transientLayer) {
                    if (index.ownedFacilityCount(facClass) == 0) {
                        rmp.unownedTransientFacilities.add(facClass);
                        activeClasses.add(facClass);
                        if (expanded.add(facClass)) {
                            stack.add(facClass);
                        }
                    }
                } else {
                    rmp.steadyMachineFacilities.add(facClass);
                }
            }
            int[][] catGroups = index.reusableCatalystGroupsOf(rid, bi);
            if (catGroups.length > 0 || (transientLayer && !qr.containerReturns().isEmpty())) {
                IntArrayList chosenCats = new IntArrayList(catGroups.length + qr.containerReturns().size());
                for (int[] cg : catGroups) {
                    int chosen = pickCausalSafeClass(
                        index, graph, qr, cg, transientLayer, reachable, reachRank, reachRank[cid], knuthVals
                    );
                    if (chosen >= 0) {
                        chosenCats.add(chosen);
                        if (transientLayer && index.ownedFacilityCount(chosen) == 0) {
                            rmp.unownedTransientFacilities.add(chosen);
                            activeClasses.add(chosen);
                            if (expanded.add(chosen)) {
                                stack.add(chosen);
                            }
                        } else if (!transientLayer) {
                            rmp.steadyMachineFacilities.add(chosen);
                        }
                    }
                }
                // Returned containers (e.g. empty bucket / glass bottle from crafting remainder) are physically
                // 1-unit reusable bootstrap containers: require at least 1 unowned container to be crafted first
                // instead of conjuring a zero-net-flow bucket loop out of thin air!
                if (transientLayer && !qr.containerReturns().isEmpty()) {
                    for (ContainerReturnSlot ret : qr.containerReturns()) {
                        int rc = graph.classIdOfResource(ret.resourceId());
                        if (isPrimaryOutputClass(qr, rc)
                                || index.ownedFacilityCount(rc) > 0
                                || index.ownedStockLattice(rc) > 0L
                                || !isClassReachable(index, rc, true, reachable)
                                || reachRank[rc] >= minOutRank
                                || chosenCats.contains(rc)) {
                            continue;
                        }
                        chosenCats.add(rc);
                        rmp.unownedTransientFacilities.add(rc);
                        activeClasses.add(rc);
                        if (expanded.add(rc)) {
                            stack.add(rc);
                        }
                    }
                }
                if (!chosenCats.isEmpty()) {
                    rmp.branchCatalystFacilities.put(bk, chosenCats);
                }
            }
            // Durability tool consumption (pick first reachable tool class in pool!).
            for (ChannelRequirement req : br.channelRequirements()) {
                if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                    CandidatePool pool = graph.universe().poolOf(req.poolId());
                    int toolClass = pickFirstReachableFromPool(graph, pool, reachable);
                    if (toolClass >= 0) {
                        activeClasses.add(toolClass);
                        if (expanded.add(toolClass)) {
                            stack.add(toolClass);
                        }
                    }
                }
            }

            // Inputs: for multi-member hubs, ALWAYS include the exact witness member wHubMem[hubId]
            // so hub conservation is guaranteed feasible!
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    int mc = hub.memberClassIdsUnsafe()[0];
                    activeClasses.add(mc);
                    if (expanded.add(mc)) {
                        stack.add(mc);
                    }
                    continue;
                }
                int hubId = hub.hubId();
                activeHubs.add(hubId);
                IntOpenHashSet members = hubMembers.computeIfAbsent(hubId, k -> new IntOpenHashSet(4));
                int wMem = wHubMem[hubId];
                if (wMem >= 0) {
                    members.add(wMem);
                    activeClasses.add(wMem);
                    if (expanded.add(wMem)) {
                        stack.add(wMem);
                    }
                } else {
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (reachable[mc]) {
                            members.add(mc);
                            activeClasses.add(mc);
                            if (expanded.add(mc)) {
                                stack.add(mc);
                            }
                            break;
                        }
                    }
                }
                // Always include any reachable player-preferred material-family anchors in the hub
                // so deterministic symmetry-breaking can select them on solve #1 without pricing blind spots.
                if (!index.belief().preferredResources().isEmpty()) {
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (reachable[mc] && index.isPreferredResourceClass(mc) && members.add(mc)) {
                            activeClasses.add(mc);
                            if (expanded.add(mc)) {
                                stack.add(mc);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Adds a compact set of top local alternative branches (e.g. owned-machine / pinned / salvage /
     * low-Knuth alternatives) for skeleton classes, immediately closing each alternative's inputs
     * through {@link #closeWitnessSkeleton} so the RMP stays compact and 100% feasible.
     */
    private void seedWitnessClosedAlternatives(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        boolean transientLayer,
        boolean allowSalvage,
        Set<String> extraWormholes,
        ReachabilityWitness witness,
        boolean zeroNewMachineAltsOnly,
        int[] prioritySeeds
    ) {
        QuotientGraph graph = index.graph();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        boolean[] reachable = witness.reachable();

        IntOpenHashSet activeClasses = transientLayer ? rmp.transientClasses : rmp.steadyClasses;
        IntOpenHashSet activeHubs = transientLayer ? rmp.transientHubs : rmp.steadyHubs;
        Int2ObjectOpenHashMap<IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        // Visit target demand classes FIRST so altCap is never exhausted on low-level leaves before
        // checking direct shortcuts for the requested target(s)!
        int[] rawSnapshot = activeClasses.toIntArray();
        int[] skeletonSnapshot = new int[rawSnapshot.length];
        IntOpenHashSet seenOrder = new IntOpenHashSet(rawSnapshot.length);
        int ordPos = 0;
        for (int s : prioritySeeds) {
            if (activeClasses.contains(s) && seenOrder.add(s)) {
                skeletonSnapshot[ordPos++] = s;
            }
        }
        for (int c : rawSnapshot) {
            if (seenOrder.add(c)) {
                skeletonSnapshot[ordPos++] = c;
            }
        }
        IntArrayList newDepsToClose = new IntArrayList(64);
        int altsAdded = 0;

        boolean largeSkeleton = zeroNewMachineAltsOnly || skeletonSnapshot.length > 200;
        int altCap = zeroNewMachineAltsOnly ? 32 : (largeSkeleton ? 24 : maxTotalLocalAltBranches);
        for (int cid : skeletonSnapshot) {
            if (altsAdded >= altCap) {
                break;
            }
            boolean restrictNewMachines = largeSkeleton
                    || (transientLayer && rmp.unownedTransientFacilities.size() >= 36);
            List<ScoredBranch> candidates = new ArrayList<>(6);
            for (int rid : graph.producersOfClass(cid)) {
                if (!index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (!allInputsHaveReachableMember(index, qr, transientLayer, reachable)) {
                    continue;
                }
                if (zeroNewMachineAltsOnly && !allInputsZeroNewMachineLocal(graph, qr, activeClasses, witness)) {
                    continue;
                }
                List<QuotientBranch> branches = qr.branches();
                for (int bi = 0; bi < branches.size(); bi++) {
                    if (activeBranches.contains(new BranchKey(rid, bi))) {
                        continue;
                    }
                    QuotientBranch br = branches.get(bi);
                    if (index.isBranchBanned(qr, bi, br)) {
                        continue;
                    }
                    int facClass = selectBestFacilityClass(
                        index, qr, rid, bi, transientLayer, reachable, witness.reachRank(),
                        minOutputReachRank(graph, qr, witness.reachRank())
                    );
                    if (facClass == -2 || !allReusableCatalystsReachable(index, rid, bi, transientLayer, reachable)) {
                        continue;
                    }
                    // On large trees (>60 classes), early-handoff previews, or once >=24 unowned
                    // facilities are already seeded, add only zero-new-machine / pinned / salvage
                    // alternatives upfront and let warm-started dual column pricing pull in any
                    // genuinely cost-reducing new-facility alternatives without upfront RMP bloat.
                    if (restrictNewMachines
                            && facClass >= 0
                            && index.ownedFacilityCount(facClass) == 0
                            && !rmp.witnessSkeletonFacilities.contains(facClass)
                            && !index.belief().pinnedRecipes().contains(br.key())
                            && !index.belief().preferredRecipes().contains(br.key())
                            && index.model().regimeOf(rid) != RecipeRegime.stockOnlySalvage) {
                        continue;
                    }
                    double score = scoreCandidateBranch(index, qr, br, facClass, knuthVals);
                    candidates.add(new ScoredBranch(rid, bi, facClass, score));
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }
            candidates.sort(Comparator.comparingDouble(ScoredBranch::score));
            int keptForClass = 0;
            for (ScoredBranch sb : candidates) {
                if (altsAdded >= altCap) {
                    break;
                }
                if (keptForClass >= maxLocalAltsPerClass && !isPinnedOrStockSalvage(index, sb)) {
                    break;
                }
                BranchKey bk = new BranchKey(sb.rid, sb.bi);
                if (!activeBranches.add(bk)) {
                    continue;
                }
                keptForClass++;
                altsAdded++;
                QuotientRecipe qr = graph.recipeOf(sb.rid);
                QuotientBranch br = qr.branches().get(sb.bi);
                ArrayDeque<Integer> addedQ = new ArrayDeque<>(8);
                registerBranchIntoRmp(
                    index,
                    rmp,
                    bk,
                    qr,
                    br,
                    sb.facClass,
                    transientLayer,
                    reachable,
                    witness.reachRank(),
                    knuthVals,
                    activeClasses,
                    activeHubs,
                    hubMembers,
                    addedQ
                );
                while (!addedQ.isEmpty()) {
                    newDepsToClose.add(addedQ.poll());
                }
            }
        }

        if (!newDepsToClose.isEmpty()) {
            closeWitnessSkeleton(index, rmp, newDepsToClose.toIntArray(), transientLayer, witness);
        }
    }

    private static boolean allInputsZeroNewMachineLocal(
        QuotientGraph graph,
        QuotientRecipe qr,
        IntOpenHashSet activeClasses,
        ReachabilityWitness witness
    ) {
        int[] wFac = witness.witnessFacility();
        int[] wHub = witness.witnessHubMember();
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            int mc = hub.isSingleton() ? hub.memberClassIdsUnsafe()[0] : wHub[hub.hubId()];
            if (mc < 0) {
                return false;
            }
            if (!activeClasses.contains(mc) && wFac[mc] >= 0) {
                return false;
            }
        }
        return true;
    }

    private void registerBranchIntoRmp(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BranchKey bk,
        QuotientRecipe qr,
        QuotientBranch br,
        int facClass,
        boolean transientLayer,
        boolean @Nullable [] reachOverride,
        int @Nullable [] reachRank,
        double[] knuthVals,
        IntOpenHashSet activeClasses,
        IntOpenHashSet activeHubs,
        Int2ObjectOpenHashMap<IntOpenHashSet> hubMembers,
        ArrayDeque<Integer> bfs
    ) {
        QuotientGraph graph = index.graph();
        // Register outputs + container returns into activeClasses.
        for (QuotientOutputSlot out : qr.outputs()) {
            activeClasses.add(out.classId());
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            activeClasses.add(graph.classIdOfResource(ret.resourceId()));
        }

        // Register facility & reusable catalyst dependencies.
        rmp.branchPrimaryFacility.put(bk, facClass);
        if (facClass >= 0) {
            if (transientLayer) {
                if (index.ownedFacilityCount(facClass) == 0) {
                    rmp.unownedTransientFacilities.add(facClass);
                    if (activeClasses.add(facClass)) {
                        bfs.add(facClass);
                    }
                }
            } else {
                rmp.steadyMachineFacilities.add(facClass);
            }
        }
        int[][] catGroups = index.reusableCatalystGroupsOf(bk.quotientRecipeId(), bk.branchIndex());
        if (catGroups.length > 0 || (transientLayer && !qr.containerReturns().isEmpty())) {
            int minOutRank = reachRank != null ? minOutputReachRank(graph, qr, reachRank) : Integer.MAX_VALUE;
            IntArrayList chosenCats = new IntArrayList(catGroups.length + qr.containerReturns().size());
            for (int[] cg : catGroups) {
                int chosen = pickCausalSafeClass(
                    index, graph, qr, cg, transientLayer, reachOverride, reachRank, minOutRank, knuthVals
                );
                if (chosen >= 0) {
                    chosenCats.add(chosen);
                    if (transientLayer && index.ownedFacilityCount(chosen) == 0) {
                        rmp.unownedTransientFacilities.add(chosen);
                        if (activeClasses.add(chosen)) {
                            bfs.add(chosen);
                        }
                    } else if (!transientLayer) {
                        rmp.steadyMachineFacilities.add(chosen);
                    }
                }
            }
            if (transientLayer && !qr.containerReturns().isEmpty()) {
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    int rc = graph.classIdOfResource(ret.resourceId());
                    if (isPrimaryOutputClass(qr, rc)
                            || index.ownedFacilityCount(rc) > 0
                            || index.ownedStockLattice(rc) > 0L
                            || !isClassReachable(index, rc, true, reachOverride)
                            || (reachRank != null && reachRank[rc] >= minOutRank)
                            || chosenCats.contains(rc)) {
                        continue;
                    }
                    chosenCats.add(rc);
                    rmp.unownedTransientFacilities.add(rc);
                    if (activeClasses.add(rc)) {
                        bfs.add(rc);
                    }
                }
            }
            if (!chosenCats.isEmpty()) {
                rmp.branchCatalystFacilities.put(bk, chosenCats);
            }
        }
        // Register durability tool classes as active inputs if present (reachable member first).
        for (ChannelRequirement req : br.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                CandidatePool pool = graph.universe().poolOf(req.poolId());
                int toolClass = pickFirstReachableFromPool(graph, pool, reachOverride);
                if (toolClass >= 0 && activeClasses.add(toolClass)) {
                    bfs.add(toolClass);
                }
            }
        }

        // Register consumed input slots & hub members.
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int mc = hub.memberClassIdsUnsafe()[0];
                if (activeClasses.add(mc)) {
                    bfs.add(mc);
                }
                continue;
            }
            activeHubs.add(hub.hubId());
            IntOpenHashSet members = hubMembers.computeIfAbsent(hub.hubId(), k -> new IntOpenHashSet(8));
            int[] allMembers = hub.memberClassIdsUnsafe();
            if (allMembers.length <= maxInitialHubMembers) {
                for (int mc : allMembers) {
                    if (isClassReachable(index, mc, transientLayer, reachOverride)) {
                        members.add(mc);
                        if (activeClasses.add(mc)) {
                            bfs.add(mc);
                        }
                    }
                }
            } else {
                // Prioritize owned stock + world sources + cheapest Knuth members.
                List<Integer> prioritized = new ArrayList<>(maxInitialHubMembers + 4);
                int ownedAdded = 0;
                for (int mc : allMembers) {
                    if (!isClassReachable(index, mc, transientLayer, reachOverride)) {
                        continue;
                    }
                    if (transientLayer && index.ownedStockLattice(mc) > 0L && ownedAdded < 4) {
                        prioritized.add(mc);
                        ownedAdded++;
                    }
                }
                List<int[]> scored = new ArrayList<>(Math.min(allMembers.length, 64));
                for (int mc : allMembers) {
                    if (!isClassReachable(index, mc, transientLayer, reachOverride)) {
                        continue;
                    }
                    double c = index.isWorldSource(mc) ? index.worldAcquisitionCost(mc) : knuthVals[mc];
                    int rankCost = Double.isFinite(c) ? (int) Math.min(1_000_000_000.0, c * 1000.0) : Integer.MAX_VALUE;
                    scored.add(new int[]{mc, rankCost});
                }
                scored.sort(Comparator.comparingInt(a -> a[1]));
                for (int i = 0; i < Math.min(maxInitialHubMembers, scored.size()); i++) {
                    prioritized.add(scored.get(i)[0]);
                }
                for (int mc : prioritized) {
                    members.add(mc);
                    if (activeClasses.add(mc)) {
                        bfs.add(mc);
                    }
                }
            }
        }
    }

    private record ScoredBranch(int rid, int bi, int facClass, double score) {}

    /** Compact semantic identifier for rows/columns across expanded pricing-round RMPs. */
    /** Packs {@code (kind, a, b)} into a single primitive {@code long} (zero object/boxing overhead). */
    private static long packTag(byte kind, int a, int b) {
        return ((long) (kind & 0x3F) << 58)
                | (((long) a & 0x1FFFFFFFL) << 29)
                | ((long) b & 0x1FFFFFFFL);
    }

    private static byte tagKind(long tag) {
        return (byte) (tag >>> 58);
    }

    private static int tagA(long tag) {
        return (int) ((tag >>> 29) & 0x1FFFFFFFL);
    }

    private static long packPair(int hi, int lo) {
        return (((long) hi) << 32) | (lo & 0xFFFFFFFFL);
    }

    private static int unpackHi(long pair) {
        return (int) (pair >>> 32);
    }

    private static int unpackLo(long pair) {
        return (int) pair;
    }

    private static final class BuiltRmpProgram {
        final MipProgram program;
        final Int2IntOpenHashMap transClassRow;
        final Int2IntOpenHashMap transHubRow;
        final Int2IntOpenHashMap steadyClassRow;
        final Int2IntOpenHashMap steadyHubRow;

        final Long2IntOpenHashMap transBranchCol;
        final Long2IntOpenHashMap transHubTransferCol;
        final Int2IntOpenHashMap transStockCol;
        final Int2IntOpenHashMap transWorldCol;
        final Int2IntOpenHashMap transAssumeColByClass;
        final Int2IntOpenHashMap transSurplusCol;
        final Int2IntOpenHashMap facilityBinaryCol;

        final Long2IntOpenHashMap steadyBranchCol;
        final Long2IntOpenHashMap steadyHubTransferCol;
        final Int2IntOpenHashMap steadyWorldCol;
        final Int2IntOpenHashMap steadyAssumeColByClass;
        final Int2IntOpenHashMap steadySurplusCol;
        final Int2IntOpenHashMap steadyMachineCountCol;

        final Long2IntOpenHashMap rowByTag;
        final LongArrayList rowTagByRow;
        final Long2IntOpenHashMap colByTag;
        final LongArrayList colTagByCol;
        final Int2IntOpenHashMap defaultSlackColByRow;

        BuiltRmpProgram(
            MipProgram program,
            Int2IntOpenHashMap transClassRow,
            Int2IntOpenHashMap transHubRow,
            Int2IntOpenHashMap steadyClassRow,
            Int2IntOpenHashMap steadyHubRow,
            Long2IntOpenHashMap transBranchCol,
            Long2IntOpenHashMap transHubTransferCol,
            Int2IntOpenHashMap transStockCol,
            Int2IntOpenHashMap transWorldCol,
            Int2IntOpenHashMap transAssumeColByClass,
            Int2IntOpenHashMap transSurplusCol,
            Int2IntOpenHashMap facilityBinaryCol,
            Long2IntOpenHashMap steadyBranchCol,
            Long2IntOpenHashMap steadyHubTransferCol,
            Int2IntOpenHashMap steadyWorldCol,
            Int2IntOpenHashMap steadyAssumeColByClass,
            Int2IntOpenHashMap steadySurplusCol,
            Int2IntOpenHashMap steadyMachineCountCol,
            Long2IntOpenHashMap rowByTag,
            LongArrayList rowTagByRow,
            Long2IntOpenHashMap colByTag,
            LongArrayList colTagByCol,
            Int2IntOpenHashMap defaultSlackColByRow
        ) {
            this.program = program;
            this.transClassRow = transClassRow;
            this.transHubRow = transHubRow;
            this.steadyClassRow = steadyClassRow;
            this.steadyHubRow = steadyHubRow;
            this.transBranchCol = transBranchCol;
            this.transHubTransferCol = transHubTransferCol;
            this.transStockCol = transStockCol;
            this.transWorldCol = transWorldCol;
            this.transAssumeColByClass = transAssumeColByClass;
            this.transSurplusCol = transSurplusCol;
            this.facilityBinaryCol = facilityBinaryCol;
            this.steadyBranchCol = steadyBranchCol;
            this.steadyHubTransferCol = steadyHubTransferCol;
            this.steadyWorldCol = steadyWorldCol;
            this.steadyAssumeColByClass = steadyAssumeColByClass;
            this.steadySurplusCol = steadySurplusCol;
            this.steadyMachineCountCol = steadyMachineCountCol;
            this.rowByTag = rowByTag;
            this.rowTagByRow = rowTagByRow;
            this.colByTag = colByTag;
            this.colTagByCol = colTagByCol;
            this.defaultSlackColByRow = defaultSlackColByRow;
        }
    }

    /**
     * Constructs an exact, primal-feasible, lower-triangular warm-start basis directly from the
     * forward reachability witness tree via reverse-topological demand propagation so Phase A
     * (and cold-start RMP LPs) start at {@code warmMode == 1} with 0 Phase-I pivots instead of
     * ~500 cold pivots.
     */
    private static @Nullable WarmStartBasis buildWitnessWarmStartBasis(
        BuiltRmpProgram built,
        ActiveRmpSpace rmp,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness
    ) {
        MipProgram prog = built.program;
        int m = prog.numRows();
        int n = prog.numCols();
        if (m == 0 || n == 0) {
            return null;
        }
        int[] colStart = prog.colStartUnsafe();
        int[] rowIdx = prog.rowIdxUnsafe();
        double[] values = prog.valuesUnsafe();
        double[] ub = prog.upperBoundUnsafe();

        int[] twRec = transWitness.witnessRecipe();
        int[] twBranch = transWitness.witnessBranch();
        int[] twHubMem = transWitness.witnessHubMember();
        int[] swRec = steadyWitness.witnessRecipe();
        int[] swBranch = steadyWitness.witnessBranch();
        int[] swHubMem = steadyWitness.witnessHubMember();

        // 1. Identify each row's candidate witness supply column (before assigning basis status).
        int[] supCol = new int[m];
        byte[] rowKind = new byte[m];
        int[] rowId = new int[m];
        for (int r = 0; r < m; r++) {
            long rTag = built.rowTagByRow.getLong(r);
            byte kind = tagKind(rTag);
            int id = tagA(rTag);
            rowKind[r] = kind;
            rowId[r] = id;
            int col = -1;
            switch (kind) {
                case 1 -> { // transClassRow
                    if (id >= 0 && id < twRec.length && twRec[id] >= 0) {
                        int bCol = built.transBranchCol.get(packPair(twRec[id], twBranch[id]));
                        if (bCol >= 0) {
                            col = bCol;
                        }
                    }
                    if (col < 0) {
                        col = built.transWorldCol.get(id);
                    }
                    if (col < 0) {
                        col = built.transAssumeColByClass.get(id);
                    }
                    if (col < 0) {
                        col = built.transStockCol.get(id);
                    }
                }
                case 2 -> { // transHubRow
                    if (id >= 0 && id < twHubMem.length && twHubMem[id] >= 0) {
                        col = built.transHubTransferCol.get(packPair(id, twHubMem[id]));
                    }
                }
                case 3 -> { // steadyClassRow
                    if (id >= 0 && id < swRec.length && swRec[id] >= 0) {
                        int bCol = built.steadyBranchCol.get(packPair(swRec[id], swBranch[id]));
                        if (bCol >= 0) {
                            col = bCol;
                        }
                    }
                    if (col < 0) {
                        col = built.steadyWorldCol.get(id);
                    }
                    if (col < 0) {
                        col = built.steadyAssumeColByClass.get(id);
                    }
                }
                case 4 -> { // steadyHubRow
                    if (id >= 0 && id < swHubMem.length && swHubMem[id] >= 0) {
                        col = built.steadyHubTransferCol.get(packPair(id, swHubMem[id]));
                    }
                }
                case 5 -> { // transFacActRow
                    col = built.facilityBinaryCol.get(id);
                }
                default -> {
                    // Slack-only row.
                }
            }
            supCol[r] = col;
        }

        // 2. Build reverse-topological dependency in-degrees: row r -> every other row k touched by supCol[r]
        //    (skipping co-output rows sharing the exact same multi-output recipe column).
        int[] inDeg = new int[m];
        for (int r = 0; r < m; r++) {
            int col = supCol[r];
            if (col < 0) {
                continue;
            }
            int s = colStart[col];
            int e = colStart[col + 1];
            for (int p = s; p < e; p++) {
                int k = rowIdx[p];
                if (k != r && supCol[k] != col) {
                    inDeg[k]++;
                }
            }
        }

        int[] order = new int[m];
        boolean[] visited = new boolean[m];
        int qh = 0;
        int qt = 0;
        for (int r = 0; r < m; r++) {
            if (inDeg[r] == 0) {
                order[qt++] = r;
                visited[r] = true;
            }
        }
        while (qh < qt) {
            int r = order[qh++];
            int col = supCol[r];
            if (col < 0) {
                continue;
            }
            int s = colStart[col];
            int e = colStart[col + 1];
            for (int p = s; p < e; p++) {
                int k = rowIdx[p];
                if (k != r && supCol[k] != col && !visited[k] && --inDeg[k] == 0) {
                    order[qt++] = k;
                    visited[k] = true;
                }
            }
        }
        for (int r = 0; r < m; r++) {
            if (!visited[r]) {
                order[qt++] = r;
            }
        }

        // 3. Propagate exact witness demands in reverse-topological order. Any class already covered
        //    or over-supplied by byproducts (rem <= 0) puts its surplus slack basic instead of running
        //    a negative witness recipe; any multi-output recipe whose secondary output needs more batches
        //    swaps the primary output to surplus slack and propagates the extra delta.
        double[] rem = prog.rhsCopy();
        int[] basic = new int[m];
        Arrays.fill(basic, -1);
        byte[] status = new byte[n];
        int[] ownerRowOfCol = new int[n];
        Arrays.fill(ownerRowOfCol, -1);

        for (int oi = 0; oi < m; oi++) {
            int r = order[oi];
            byte kind = rowKind[r];
            int id = rowId[r];
            int chosen = -1;

            if (kind == 5) { // transFacActRow: sum(x_r) - U_f * y_f + slack = 0
                int yCol = supCol[r];
                if (yCol >= 0 && status[yCol] == RevisedSimplexSolver.statusLower) {
                    double coeff = colCoeffAtRow(colStart, rowIdx, values, yCol, r);
                    if (coeff < -1e-12) {
                        double yVal = rem[r] < -1e-12 ? (rem[r] / coeff) : 0.0;
                        if (yVal <= ub[yCol] + 1e-9) {
                            chosen = yCol;
                            if (yVal > 0.0) {
                                propagateCol(colStart, rowIdx, values, yCol, yVal, rem);
                            }
                        }
                    }
                }
            } else if (kind == 1 || kind == 3) { // transClassRow / steadyClassRow
                if (rem[r] >= -1e-12) {
                    int col = supCol[r];
                    if (col >= 0) {
                        double coeff = colCoeffAtRow(colStart, rowIdx, values, col, r);
                        if (coeff > 1e-12) {
                            if (status[col] == RevisedSimplexSolver.statusLower) {
                                double x = rem[r] > 1e-12 ? (rem[r] / coeff) : 0.0;
                                if (x <= ub[col] + 1e-9) {
                                    chosen = col;
                                    if (x > 0.0) {
                                        propagateCol(colStart, rowIdx, values, col, x, rem);
                                    }
                                } else if (Double.isFinite(ub[col]) && ub[col] > 0.0) {
                                    // Finite stock exhausted: fix stock at upper bound and cover remainder!
                                    status[col] = RevisedSimplexSolver.statusUpper;
                                    propagateCol(colStart, rowIdx, values, col, ub[col], rem);
                                }
                            } else if (rem[r] > 1e-12 && status[col] == RevisedSimplexSolver.statusBasic) {
                                int prevRow = ownerRowOfCol[col];
                                int prevSlack = prevRow >= 0 ? built.defaultSlackColByRow.get(prevRow) : -1;
                                if (prevRow >= 0
                                        && prevSlack >= 0
                                        && status[prevSlack] == RevisedSimplexSolver.statusLower) {
                                    // Co-product row needs MORE batches of the same multi-output recipe:
                                    // swap prevRow to its surplus slack and add delta batches!
                                    double dx = rem[r] / coeff;
                                    basic[prevRow] = prevSlack;
                                    status[prevSlack] = RevisedSimplexSolver.statusBasic;
                                    ownerRowOfCol[prevSlack] = prevRow;
                                    chosen = col;
                                    propagateCol(colStart, rowIdx, values, col, dx, rem);
                                }
                            }
                        }
                    }
                    // If stock was capped or witness recipe unavailable, fall back to world/assume/stock.
                    if (chosen < 0 && rem[r] > 1e-12) {
                        int fb = findFallbackSupplyCol(built, kind == 1, id, status, ub, rem[r]);
                        if (fb >= 0) {
                            double coeff = colCoeffAtRow(colStart, rowIdx, values, fb, r);
                            if (coeff > 1e-12) {
                                chosen = fb;
                                propagateCol(colStart, rowIdx, values, fb, rem[r] / coeff, rem);
                            }
                        }
                    }
                }
                // If rem[r] <= 1e-12 (zero demand or byproduct excess), fall through to surplus slack (-1.0)!
            } else if (kind == 2 || kind == 4) { // transHubRow / steadyHubRow
                int col = supCol[r];
                if (col >= 0 && status[col] == RevisedSimplexSolver.statusLower) {
                    double coeff = colCoeffAtRow(colStart, rowIdx, values, col, r);
                    if (coeff > 1e-12) {
                        chosen = col;
                        if (rem[r] > 1e-12) {
                            propagateCol(colStart, rowIdx, values, col, rem[r] / coeff, rem);
                        }
                    }
                }
            }

            if (chosen < 0) {
                int slack = built.defaultSlackColByRow.get(r);
                if (slack >= 0 && status[slack] == RevisedSimplexSolver.statusLower) {
                    chosen = slack;
                    rem[r] = 0.0;
                }
            }
            if (chosen < 0) {
                return null;
            }
            basic[r] = chosen;
            status[chosen] = RevisedSimplexSolver.statusBasic;
            ownerRowOfCol[chosen] = r;
        }
        return new WarmStartBasis(m, n, basic, status);
    }

    private static double colCoeffAtRow(int[] colStart, int[] rowIdx, double[] values, int col, int targetRow) {
        int s = colStart[col];
        int e = colStart[col + 1];
        for (int p = s; p < e; p++) {
            if (rowIdx[p] == targetRow) {
                return values[p];
            }
        }
        return 0.0;
    }

    private static void propagateCol(
        int[] colStart,
        int[] rowIdx,
        double[] values,
        int col,
        double amount,
        double[] rem
    ) {
        int s = colStart[col];
        int e = colStart[col + 1];
        for (int p = s; p < e; p++) {
            rem[rowIdx[p]] -= values[p] * amount;
        }
    }

    private static int findFallbackSupplyCol(
        BuiltRmpProgram built,
        boolean transientLayer,
        int cid,
        byte[] status,
        double[] ub,
        double needed
    ) {
        int wCol = transientLayer ? built.transWorldCol.get(cid) : built.steadyWorldCol.get(cid);
        if (wCol >= 0 && status[wCol] == RevisedSimplexSolver.statusLower) {
            return wCol;
        }
        int aCol = transientLayer ? built.transAssumeColByClass.get(cid) : built.steadyAssumeColByClass.get(cid);
        if (aCol >= 0 && status[aCol] == RevisedSimplexSolver.statusLower) {
            return aCol;
        }
        if (transientLayer) {
            int sCol = built.transStockCol.get(cid);
            if (sCol >= 0 && status[sCol] == RevisedSimplexSolver.statusLower && needed <= ub[sCol] + 1e-9) {
                return sCol;
            }
        }
        return -1;
    }

    /**
     * Exact basis lifting across Phase A -&gt; Phase B and pricing rounds: maps every basic variable
     * from {@code prev} into {@code next} (substituting dropped degenerate Phase-A assumption columns
     * with their exact counterpart surplus slack on the same row), fills newly added zero-RHS rows
     * with unit-diagonal slacks, and preserves non-basic upper-bound statuses.
     */
    private static @Nullable WarmStartBasis liftWarmStartBasis(
        BuiltRmpProgram prev,
        BuiltRmpProgram next,
        @Nullable WarmStartBasis prevBasis
    ) {
        if (prevBasis == null) {
            return null;
        }
        int prevM = prev.program.numRows();
        int prevN = prev.program.numCols();
        int nextM = next.program.numRows();
        int nextN = next.program.numCols();
        int[] prevBasic = prevBasis.basisCols();
        byte[] prevStatus = prevBasis.colStatus();
        if (prevBasic.length != prevM || prevStatus.length != prevN) {
            return null;
        }
        int[] nextBasic = new int[nextM];
        byte[] nextStatus = new byte[nextN];
        int write = 0;

        // 1. Lift all previous basic columns that exist in next (gracefully skipping dropped Phase-A
        //    only columns/rows rather than discarding the entire 700-column basis!).
        for (int i = 0; i < prevM; i++) {
            int oldCol = prevBasic[i];
            if (oldCol < 0 || oldCol >= prev.colTagByCol.size()) {
                return null;
            }
            long tag = prev.colTagByCol.getLong(oldCol);
            int newCol = next.colByTag.get(tag);
            if (newCol < 0) {
                byte kind = tagKind(tag);
                if (kind == 3) {
                    newCol = next.colByTag.get(packTag((byte) 4, tagA(tag), 0));
                } else if (kind == 8) {
                    newCol = next.colByTag.get(packTag((byte) 9, tagA(tag), 0));
                }
            }
            if (newCol >= 0 && nextStatus[newCol] != RevisedSimplexSolver.statusBasic && write < nextM) {
                nextBasic[write++] = newCol;
                nextStatus[newCol] = RevisedSimplexSolver.statusBasic;
            }
        }

        // 2. Lift non-basic upper-bound statuses (e.g. saturated finite owned stock or y_f = 1).
        for (int oldCol = 0; oldCol < prevN; oldCol++) {
            if (prevStatus[oldCol] != RevisedSimplexSolver.statusUpper) {
                continue;
            }
            long tag = prev.colTagByCol.getLong(oldCol);
            int mapped = next.colByTag.get(tag);
            if (mapped >= 0 && nextStatus[mapped] == RevisedSimplexSolver.statusLower) {
                nextStatus[mapped] = RevisedSimplexSolver.statusUpper;
            }
        }

        // 3. Cover every newly added row in next with its unit-diagonal slack / first transfer column.
        for (int r = 0; r < nextM && write < nextM; r++) {
            long rowTag = next.rowTagByRow.getLong(r);
            if (prev.rowByTag.containsKey(rowTag)) {
                continue;
            }
            int slackCol = next.defaultSlackColByRow.get(r);
            if (slackCol >= 0 && nextStatus[slackCol] == RevisedSimplexSolver.statusLower) {
                nextBasic[write++] = slackCol;
                nextStatus[slackCol] = RevisedSimplexSolver.statusBasic;
            }
        }

        // 4. If Phase A -> Phase B dropped k basic columns, fill the remaining k slots with available
        //    unit-diagonal slacks so write == nextM and RevisedSimplexSolver keeps all m - k basis cols.
        if (write < nextM) {
            for (int r = 0; r < nextM && write < nextM; r++) {
                int slackCol = next.defaultSlackColByRow.get(r);
                if (slackCol >= 0 && nextStatus[slackCol] == RevisedSimplexSolver.statusLower) {
                    nextBasic[write++] = slackCol;
                    nextStatus[slackCol] = RevisedSimplexSolver.statusBasic;
                }
            }
        }

        if (write != nextM) {
            return null;
        }
        return new WarmStartBasis(nextM, nextN, nextBasic, nextStatus);
    }

    private BuiltRmpProgram buildRmpProgram(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace rmp,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        IntOpenHashSet assumedTransClasses,
        IntOpenHashSet assumedSteadyClasses,
        boolean phaseAObjective
    ) {
        return buildRmpProgram(
            index,
            query,
            rmp,
            transientDemandMacro,
            steadyDemandMacro,
            assumedTransClasses,
            assumedSteadyClasses,
            phaseAObjective,
            null
        );
    }

    private BuiltRmpProgram buildRmpProgram(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace rmp,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        IntOpenHashSet assumedTransClasses,
        IntOpenHashSet assumedSteadyClasses,
        boolean phaseAObjective,
        @Nullable IntOpenHashSet directFallbackClasses
    ) {
        QuotientGraph graph = index.graph();
        int estRows = rmp.transientClasses.size()
                + rmp.transientHubs.size()
                + rmp.steadyClasses.size()
                + rmp.steadyHubs.size()
                + rmp.unownedTransientFacilities.size()
                + rmp.steadyMachineFacilities.size() * 4
                + 32;
        int estCols = estRows * 2 + rmp.transientBranches.size() + rmp.steadyBranches.size() + 64;
        MipProgram.Builder mb = MipProgram.builder(estRows, estCols);
        Long2IntOpenHashMap rowByTag = new Long2IntOpenHashMap(rmp.transientClasses.size() * 2 + 32);
        rowByTag.defaultReturnValue(-1);
        LongArrayList rowTagByRow = new LongArrayList(rmp.transientClasses.size() + 32);
        Long2IntOpenHashMap colByTag = new Long2IntOpenHashMap(rmp.transientClasses.size() * 4 + 64);
        colByTag.defaultReturnValue(-1);
        LongArrayList colTagByCol = new LongArrayList(rmp.transientClasses.size() * 2 + 64);
        Int2IntOpenHashMap defaultSlackColByRow = new Int2IntOpenHashMap(rmp.transientClasses.size() + 32);
        defaultSlackColByRow.defaultReturnValue(-1);

        Int2IntOpenHashMap transClassRow = new Int2IntOpenHashMap();
        transClassRow.defaultReturnValue(-1);
        Int2IntOpenHashMap transHubRow = new Int2IntOpenHashMap();
        transHubRow.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyClassRow = new Int2IntOpenHashMap();
        steadyClassRow.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyHubRow = new Int2IntOpenHashMap();
        steadyHubRow.defaultReturnValue(-1);

        // Compute tight per-facility activity upper bounds for root-LP lower-bound estimation ONLY.
        // Keep caps monotonically non-decreasing across pricing rounds so lifted warm-start bases
        // remain strictly primal-feasible. Indicator gates release sum(x_r) <= U_f when y_f = 1.
        double totalSteadyScale = 1.0;
        var sdIt = steadyDemandMacro.values().iterator();
        while (sdIt.hasNext()) {
            totalSteadyScale += sdIt.nextDouble();
        }
        double maxTransientDemand = 1.0;
        var tdScaleIt = transientDemandMacro.values().iterator();
        while (tdScaleIt.hasNext()) {
            maxTransientDemand = Math.max(maxTransientDemand, tdScaleIt.nextDouble());
        }
        Int2DoubleOpenHashMap facTransCapByClass;
        Map<BranchKey, Double> branchCapByKey;
        if (rmp.unownedTransientFacilities.isEmpty()) {
            facTransCapByClass = new Int2DoubleOpenHashMap(4);
            branchCapByKey = Map.of();
        } else
            if (!rmp.facilityCapFloor.isEmpty()
                    && rmp.facilityCapFloor.size() >= rmp.unownedTransientFacilities.size()
                    && rmp.facilityCapBranchCount == rmp.transientBranches.size()) {
                        // Reuse monotonically-valid facility & branch caps across pricing rounds when branch count is unchanged!
                        facTransCapByClass = rmp.facilityCapFloor;
                        branchCapByKey = rmp.branchCapFloor;
                    } else {
                        FacilityCapEstimates capEst = computePerFacilityTransientCaps(
                            index, rmp, transientDemandMacro, query.hasSteadyState() ? totalSteadyScale : 0.0
                        );
                        facTransCapByClass = capEst.facilityCaps();
                        var capFloorIt = facTransCapByClass.int2DoubleEntrySet().fastIterator();
                        while (capFloorIt.hasNext()) {
                            var ce = capFloorIt.next();
                            double prevFloor = rmp.facilityCapFloor.getOrDefault(ce.getIntKey(), 0.0);
                            double mono = Math.max(prevFloor, ce.getDoubleValue());
                            ce.setValue(mono);
                            rmp.facilityCapFloor.put(ce.getIntKey(), mono);
                        }
                        for (Map.Entry<BranchKey, Double> be : capEst.branchCaps().entrySet()) {
                            double prev = rmp.branchCapFloor.getOrDefault(be.getKey(), 0.0);
                            rmp.branchCapFloor.put(be.getKey(), Math.max(prev, be.getValue()));
                        }
                        rmp.facilityCapBranchCount = rmp.transientBranches.size();
                        branchCapByKey = rmp.branchCapFloor;
                    }
        double defaultFacTransCap = Math.max(16.0, maxTransientDemand * 4.0);
        double facSteadyCap = Math.max(32.0, totalSteadyScale * 16.0);

        // 1. Allocate rows.
        if (query.hasTransient()) {
            var cIt = rmp.transientClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                double rhs = transientDemandMacro.getOrDefault(cid, 0.0);
                int r = recordRow(mb.addRow(rhs), packTag((byte) 1, cid, 0), rowByTag, rowTagByRow);
                transClassRow.put(cid, r);
            }
            var hIt = rmp.transientHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int r = recordRow(mb.addRow(0.0), packTag((byte) 2, hubId, 0), rowByTag, rowTagByRow);
                transHubRow.put(hubId, r);
            }
        }
        if (query.hasSteadyState()) {
            var cIt = rmp.steadyClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                double rhs = steadyDemandMacro.getOrDefault(cid, 0.0);
                int r = recordRow(mb.addRow(rhs), packTag((byte) 3, cid, 0), rowByTag, rowTagByRow);
                steadyClassRow.put(cid, r);
            }
            var hIt = rmp.steadyHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int r = recordRow(mb.addRow(0.0), packTag((byte) 4, hubId, 0), rowByTag, rowTagByRow);
                steadyHubRow.put(hubId, r);
            }
        }

        // Facility linking rows (1 compact row per unowned transient facility, and capacity/floor rows per steady machine).
        Int2IntOpenHashMap transFacActRow = new Int2IntOpenHashMap();
        transFacActRow.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyFacCapRow = new Int2IntOpenHashMap();
        steadyFacCapRow.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyFacFloorRow = new Int2IntOpenHashMap();
        steadyFacFloorRow.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyFacActRow = new Int2IntOpenHashMap();
        steadyFacActRow.defaultReturnValue(-1);
        Int2IntOpenHashMap coupledBuildRow = new Int2IntOpenHashMap();
        coupledBuildRow.defaultReturnValue(-1);

        if (query.hasTransient()) {
            var fIt = rmp.unownedTransientFacilities.iterator();
            while (fIt.hasNext()) {
                int fc = fIt.nextInt();
                transFacActRow.put(fc, recordRow(mb.addRow(0.0), packTag((byte) 5, fc, 0), rowByTag, rowTagByRow));
            }
        }
        if (query.hasSteadyState()) {
            var fIt = rmp.steadyMachineFacilities.iterator();
            while (fIt.hasNext()) {
                int fc = fIt.nextInt();
                steadyFacCapRow.put(fc, recordRow(mb.addRow(0.0), packTag((byte) 6, fc, 0), rowByTag, rowTagByRow));
                steadyFacFloorRow.put(fc, recordRow(mb.addRow(0.0), packTag((byte) 7, fc, 0), rowByTag, rowTagByRow));
                steadyFacActRow.put(fc, recordRow(mb.addRow(0.0), packTag((byte) 8, fc, 0), rowByTag, rowTagByRow));
                if (query.hasTransient()) {
                    int owned = index.ownedFacilityCount(fc);
                    coupledBuildRow.put(
                        fc,
                        recordRow(mb.addRow(-(double) owned), packTag((byte) 9, fc, 0), rowByTag, rowTagByRow)
                    );
                }
            }
        }

        // Mandatory breeder cycle-seed gating rows (when no member of breeder SCC is owned).
        // ONLY internal breeder-SCC edges (consuming AND producing inside the same breeder SCC) are gated,
        // and ANY member of the SCC present in transClassRow can inject the 1-unit bootstrap seed!
        Int2IntOpenHashMap breederSeedActRow = new Int2IntOpenHashMap();
        breederSeedActRow.defaultReturnValue(-1);
        Int2IntOpenHashMap breederSeedSupplyRow = new Int2IntOpenHashMap();
        breederSeedSupplyRow.defaultReturnValue(-1);
        Int2DoubleOpenHashMap breederCapByScc = new Int2DoubleOpenHashMap();
        if (!phaseAObjective && !rmp.activeBreederSccs.isEmpty()) {
            var breeders = index.model().conservationAnalysis().mandatoryBreederSccs();
            double tightBreederRootCap = Math.max(32.0, Math.min(2_000.0, maxTransientDemand * 16.0));
            var bIt = rmp.activeBreederSccs.iterator();
            while (bIt.hasNext()) {
                int bIdx = bIt.nextInt();
                int[] members = breeders.get(bIdx).classIds();
                boolean hasOwnedSeed = false;
                boolean hasAnySeedRow = false;
                for (int mc : members) {
                    if (index.ownedStockLattice(mc) > 0L) {
                        hasOwnedSeed = true;
                        break;
                    }
                    if (transClassRow.containsKey(mc)) {
                        hasAnySeedRow = true;
                    }
                }
                if (!hasOwnedSeed && hasAnySeedRow) {
                    breederSeedActRow.put(
                        bIdx,
                        recordRow(mb.addRow(0.0), packTag((byte) 10, bIdx, 0), rowByTag, rowTagByRow)
                    );
                    breederSeedSupplyRow.put(
                        bIdx,
                        recordRow(mb.addRow(0.0), packTag((byte) 11, bIdx, 0), rowByTag, rowTagByRow)
                    );
                    // Tight root cap (released to +Inf via IndicatorGate when z_b = 1) eliminates
                    // 1e-6 * 1e6 = 1.0 Big-M leakage while remaining 100% exact for arbitrary batch sizes!
                    breederCapByScc.put(bIdx, tightBreederRootCap);
                }
            }
        }

        // Working-capital cycle external-seed & working-seed retention rows (strictly enforces
        // external bootstrap seed production before any cycle recipe can fire, with zero Big-M leakage).
        int wcCount = (query.hasTransient() && !phaseAObjective) ? rmp.detectedWorkingCycles.size() : 0;
        int[] wcActRows = new int[wcCount];
        double[] wcCaps = new double[wcCount];
        @SuppressWarnings("unchecked")
        List<int[]>[] wcExtRowsPerCycle = new List[wcCount];
        @SuppressWarnings("unchecked")
        List<int[]>[] wcRetRowsPerCycle = new List[wcCount];
        Int2ObjectOpenHashMap<List<int[]>> wcExtRowsByClass = wcCount > 0 ? new Int2ObjectOpenHashMap<>(wcCount * 4) : null;
        Int2ObjectOpenHashMap<IntArrayList> wcRetRowsByClass = wcCount > 0 ? new Int2ObjectOpenHashMap<>(wcCount * 4) : null;
        Map<BranchKey, IntArrayList> wcActRowsByBranch = wcCount > 0 ? new HashMap<>(wcCount * 8) : null;
        @SuppressWarnings("unchecked")
        Set<BranchKey>[] wcBranchSets = new Set[wcCount];
        IntArrayList[] wcControlledCols = new IntArrayList[wcCount];
        if (wcCount > 0 && wcExtRowsByClass != null && wcRetRowsByClass != null && wcActRowsByBranch != null) {
            double tightWcCap = Math.max(64.0, Math.min(100_000.0, maxTransientDemand * 64.0));
            for (int wi = 0; wi < wcCount; wi++) {
                WorkingCapitalCycle wc = rmp.detectedWorkingCycles.get(wi);
                Set<BranchKey> bSet = new HashSet<>(wc.orderedBranches());
                // Class-level internal gating: EVERY active RMP branch internal to wc.classIds()
                // (not just the initially-seen branch subset) shares wc's activation gate z_wi so the
                // LP cannot play whack-a-mole swapping sibling recipes (e.g. 6 bone->bone_meal crushers).
                for (BranchKey candBk : rmp.transientBranches) {
                    if (!bSet.contains(candBk)
                            && isBranchInternalToCycleClasses(graph, rmp, graph.recipeOf(candBk.quotientRecipeId()), wc.classIds())) {
                        bSet.add(candBk);
                    }
                }
                wcBranchSets[wi] = bSet;
                wcControlledCols[wi] = new IntArrayList(Math.max(4, bSet.size()));
                int actRow = recordRow(mb.addRow(0.0), packTag((byte) 12, wi, 0), rowByTag, rowTagByRow);
                wcActRows[wi] = actRow;
                double wcCap = tightWcCap;
                if (branchCapByKey != null) {
                    double sumBranchCap = 0.0;
                    for (BranchKey bk : bSet) {
                        sumBranchCap += branchCapByKey.getOrDefault(bk, 64.0);
                    }
                    if (sumBranchCap > wcCap) {
                        wcCap = Math.min(1_000_000_000.0, sumBranchCap * 2.0);
                    }
                }
                wcCaps[wi] = wcCap;
                for (BranchKey bk : bSet) {
                    wcActRowsByBranch.computeIfAbsent(bk, k -> new IntArrayList(2)).add(wi);
                }
                List<int[]> extRows = new ArrayList<>(wc.seedLatticeByClass().size());
                List<int[]> retRows = new ArrayList<>(wc.seedLatticeByClass().size());
                for (Map.Entry<Integer, Long> se : wc.seedLatticeByClass().entrySet()) {
                    int sc = se.getKey();
                    if (!transClassRow.containsKey(sc) || se.getValue() <= 0L) {
                        continue;
                    }
                    int extRow = recordRow(mb.addRow(0.0), packTag((byte) 13, wi, sc), rowByTag, rowTagByRow);
                    extRows.add(new int[]{sc, extRow});
                    wcExtRowsByClass.computeIfAbsent(sc, k -> new ArrayList<>(2)).add(new int[]{wi, extRow});
                    if (!wc.amplifyingClasses().contains(sc) && !transientDemandMacro.containsKey(sc)) {
                        int retRow = recordRow(mb.addRow(0.0), packTag((byte) 14, wi, sc), rowByTag, rowTagByRow);
                        retRows.add(new int[]{sc, retRow});
                        wcRetRowsByClass.computeIfAbsent(sc, k -> new IntArrayList(2)).add(retRow);
                    }
                }
                wcExtRowsPerCycle[wi] = extRows;
                wcRetRowsPerCycle[wi] = retRows;
            }
        }

        // Disaggregated per-branch Variable Upper Bound (VUB) rows: x_e <= u_e * y_f for unowned
        // multi-branch facilities whose aggregate cap U_f is >2.5x looser than u_e. Each VUB carries
        // an exact IndicatorGate releaseSlackCol (0 in LP relaxation, +Inf when y_f = 1).
        Map<BranchKey, Integer> branchVubRow = new HashMap<>(16);
        Int2ObjectOpenHashMap<List<BranchKey>> vubBranchesByFac = new Int2ObjectOpenHashMap<>(16);
        if (query.hasTransient() && !phaseAObjective && !transFacActRow.isEmpty()) {
            Int2IntOpenHashMap branchCountByFac = new Int2IntOpenHashMap(transFacActRow.size() + 4);
            for (BranchKey bk : rmp.transientBranches) {
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                if (fc >= 0 && transFacActRow.containsKey(fc)) {
                    branchCountByFac.addTo(fc, 1);
                }
            }
            int vubAdded = 0;
            for (BranchKey bk : rmp.transientBranches) {
                if (vubAdded >= 24) {
                    break;
                }
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                if (fc < 0 || branchCountByFac.getOrDefault(fc, 0) < 2) {
                    continue;
                }
                double aggCap = facTransCapByClass.getOrDefault(fc, defaultFacTransCap);
                double bCap = branchCapByKey.getOrDefault(bk, aggCap);
                if (bCap * 2.5 < aggCap) {
                    int vRow = recordRow(
                        mb.addRow(0.0),
                        packTag((byte) 15, bk.quotientRecipeId(), bk.branchIndex()),
                        rowByTag,
                        rowTagByRow
                    );
                    branchVubRow.put(bk, vRow);
                    vubBranchesByFac.computeIfAbsent(fc, k -> new ArrayList<>(4)).add(bk);
                    vubAdded++;
                }
            }
        }

        Int2ObjectOpenHashMap<IntArrayList> transFacControlledCols = new Int2ObjectOpenHashMap<>(transFacActRow.size() + 4);
        Int2ObjectOpenHashMap<IntArrayList> steadyFacControlledCols = new Int2ObjectOpenHashMap<>(steadyFacActRow.size() + 4);
        Int2ObjectOpenHashMap<IntArrayList> breederControlledCols = new Int2ObjectOpenHashMap<>(breederSeedActRow.size() + 4);

        Long2IntOpenHashMap transBranchCol = new Long2IntOpenHashMap(rmp.transientBranches.size() + 8);
        transBranchCol.defaultReturnValue(-1);
        Long2IntOpenHashMap transHubTransferCol = new Long2IntOpenHashMap(rmp.transientHubs.size() * 2 + 8);
        transHubTransferCol.defaultReturnValue(-1);
        Int2IntOpenHashMap transStockCol = new Int2IntOpenHashMap(16);
        transStockCol.defaultReturnValue(-1);
        Int2IntOpenHashMap transWorldCol = new Int2IntOpenHashMap(64);
        transWorldCol.defaultReturnValue(-1);
        Int2IntOpenHashMap transAssumeCol = new Int2IntOpenHashMap(assumedTransClasses.size() + 4);
        transAssumeCol.defaultReturnValue(-1);
        Int2IntOpenHashMap transSurplusCol = new Int2IntOpenHashMap(rmp.transientClasses.size() + 8);
        transSurplusCol.defaultReturnValue(-1);
        Int2IntOpenHashMap facilityBinaryCol = new Int2IntOpenHashMap(
            rmp.unownedTransientFacilities.size() + rmp.steadyMachineFacilities.size() + 8
        );
        facilityBinaryCol.defaultReturnValue(-1);

        Long2IntOpenHashMap steadyBranchCol = new Long2IntOpenHashMap(rmp.steadyBranches.size() + 4);
        steadyBranchCol.defaultReturnValue(-1);
        Long2IntOpenHashMap steadyHubTransferCol = new Long2IntOpenHashMap(rmp.steadyHubs.size() * 2 + 4);
        steadyHubTransferCol.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyWorldCol = new Int2IntOpenHashMap(16);
        steadyWorldCol.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyAssumeCol = new Int2IntOpenHashMap(assumedSteadyClasses.size() + 4);
        steadyAssumeCol.defaultReturnValue(-1);
        Int2IntOpenHashMap steadySurplusCol = new Int2IntOpenHashMap(rmp.steadyClasses.size() + 4);
        steadySurplusCol.defaultReturnValue(-1);
        Int2IntOpenHashMap steadyMachineCountCol = new Int2IntOpenHashMap(rmp.steadyMachineFacilities.size() + 4);
        steadyMachineCountCol.defaultReturnValue(-1);

        IntArrayList rowsScratch = new IntArrayList(16);
        DoubleArrayList valsScratch = new DoubleArrayList(16);

        // 2. Add transient resource supply/slack columns.
        if (query.hasTransient()) {
            var cIt = rmp.transientClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                int row = transClassRow.get(cid);
                double stockMacro = index.ownedStockMacro(cid);
                List<int[]> cidWcExtRows = wcExtRowsByClass != null ? wcExtRowsByClass.get(cid) : null;
                IntArrayList cidWcRetRows = wcRetRowsByClass != null ? wcRetRowsByClass.get(cid) : null;
                if (stockMacro > 1e-12) {
                    int col;
                    if (cidWcExtRows == null || cidWcExtRows.isEmpty()) {
                        col = mb.addContinuousCol(phaseAObjective ? 0.0 : stockConsumptionCost, stockMacro, row, 1.0);
                    } else {
                        rowsScratch.clear();
                        valsScratch.clear();
                        rowsScratch.add(row);
                        valsScratch.add(1.0);
                        for (int[] pair : cidWcExtRows) {
                            rowsScratch.add(pair[1]);
                            valsScratch.add(1.0);
                        }
                        col = mb.addContinuousCol(phaseAObjective ? 0.0 : stockConsumptionCost, stockMacro, rowsScratch, valsScratch);
                    }
                    col = recordCol(
                        col,
                        packTag((byte) 1, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transStockCol.put(cid, col);
                }
                if (index.isWorldSource(cid)) {
                    double wCost = phaseAObjective
                            ? 0.0
                            : scaleWorldCost(index.worldAcquisitionCost(cid), query.objectiveProfile());
                    int col;
                    if (cidWcExtRows == null || cidWcExtRows.isEmpty()) {
                        col = mb.addContinuousCol(wCost, Double.POSITIVE_INFINITY, row, 1.0);
                    } else {
                        rowsScratch.clear();
                        valsScratch.clear();
                        rowsScratch.add(row);
                        valsScratch.add(1.0);
                        for (int[] pair : cidWcExtRows) {
                            rowsScratch.add(pair[1]);
                            valsScratch.add(1.0);
                        }
                        col = mb.addContinuousCol(wCost, Double.POSITIVE_INFINITY, rowsScratch, valsScratch);
                    }
                    col = recordCol(
                        col,
                        packTag((byte) 2, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transWorldCol.put(cid, col);
                }
                if (assumedTransClasses.contains(cid)) {
                    boolean isDirectFallback = directFallbackClasses != null && directFallbackClasses.contains(cid);
                    double aCost = phaseAObjective
                            ? phaseAAssumeCost(index, cid, isDirectFallback)
                            : 12.0 * Math.min(1e9, index.unpackScale(cid));
                    int col;
                    if (cidWcExtRows == null || cidWcExtRows.isEmpty()) {
                        col = mb.addContinuousCol(aCost, Double.POSITIVE_INFINITY, row, 1.0);
                    } else {
                        rowsScratch.clear();
                        valsScratch.clear();
                        rowsScratch.add(row);
                        valsScratch.add(1.0);
                        for (int[] pair : cidWcExtRows) {
                            rowsScratch.add(pair[1]);
                            valsScratch.add(1.0);
                        }
                        col = mb.addContinuousCol(aCost, Double.POSITIVE_INFINITY, rowsScratch, valsScratch);
                    }
                    col = recordCol(
                        col,
                        packTag((byte) 3, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transAssumeCol.put(cid, col);
                }
                // Benign excess / surplus slack (-1.0 * e_c); also feeds working-seed retention rows if any.
                int eCol;
                if (cidWcRetRows == null || cidWcRetRows.isEmpty()) {
                    eCol = mb.addContinuousCol(phaseAObjective ? 0.0 : surplusSlackCost, Double.POSITIVE_INFINITY, row, -1.0);
                } else {
                    rowsScratch.clear();
                    valsScratch.clear();
                    rowsScratch.add(row);
                    valsScratch.add(-1.0);
                    for (int ri = 0; ri < cidWcRetRows.size(); ri++) {
                        rowsScratch.add(cidWcRetRows.getInt(ri));
                        valsScratch.add(1.0);
                    }
                    eCol = mb.addContinuousCol(phaseAObjective ? 0.0 : surplusSlackCost, Double.POSITIVE_INFINITY, rowsScratch, valsScratch);
                }
                eCol = recordCol(
                    eCol,
                    packTag((byte) 4, cid, 0),
                    colByTag,
                    colTagByCol
                );
                transSurplusCol.put(cid, eCol);
                defaultSlackColByRow.put(row, eCol);
            }

            // Multi-member transient hub transfers.
            var hIt = rmp.transientHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int hRow = transHubRow.get(hubId);
                QuotientPoolHub hub = graph.poolHubOf(hubId);
                IntOpenHashSet members = rmp.transientHubMembers.get(hubId);
                if (members == null) {
                    continue;
                }
                int[] allMembers = hub.memberClassIdsUnsafe();
                long[] unitAmts = hub.memberUnitAmountsUnsafe();
                boolean hubHasPreferredAnchor = false;
                if (!phaseAObjective && !index.belief().preferredResources().isEmpty()) {
                    for (int mc : allMembers) {
                        if (members.contains(mc) && index.isPreferredResourceClass(mc)) {
                            hubHasPreferredAnchor = true;
                            break;
                        }
                    }
                }
                for (int k = 0; k < allMembers.length; k++) {
                    int mc = allMembers[k];
                    if (!members.contains(mc)) {
                        continue;
                    }
                    int cRow = transClassRow.get(mc);
                    if (cRow < 0) {
                        continue;
                    }
                    double unitMacro = index.toMacroUnits(mc, unitAmts[k]);
                    double tieBreakCost = 0.0;
                    if (!phaseAObjective) {
                        if (hubHasPreferredAnchor) {
                            tieBreakCost = index.isPreferredResourceClass(mc) ? 0.0 : 0.04;
                        } else if (k > 0) {
                            // Tiny deterministic symmetry breaker to reduce patchwork tag mixing.
                            tieBreakCost = Math.min(0.005, k * 1e-4);
                        }
                    }
                    int col = recordCol(
                        mb.addContinuousCol(tieBreakCost, Double.POSITIVE_INFINITY, cRow, -unitMacro, hRow, 1.0),
                        packTag((byte) 5, hubId, mc),
                        colByTag,
                        colTagByCol
                    );
                    transHubTransferCol.put(packPair(hubId, mc), col);
                    if (!defaultSlackColByRow.containsKey(hRow)) {
                        defaultSlackColByRow.put(hRow, col);
                    }
                }
            }

            // Transient recipe branch columns.
            for (BranchKey bk : rmp.transientBranches) {
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                rowsScratch.clear();
                valsScratch.clear();
                populateRecipeFlowEntries(
                    index, qr, br, transClassRow, transHubRow, rmp.excludedByproductOutputs, rowsScratch, valsScratch
                );
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                boolean usesTransFac = fc >= 0 && transFacActRow.containsKey(fc);
                if (usesTransFac) {
                    rowsScratch.add(transFacActRow.get(fc));
                    valsScratch.add(1.0);
                    Integer vubRow = branchVubRow.get(bk);
                    if (vubRow != null) {
                        rowsScratch.add(vubRow);
                        valsScratch.add(1.0);
                    }
                }
                IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
                if (cats != null) {
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        if (transFacActRow.containsKey(cc)) {
                            rowsScratch.add(transFacActRow.get(cc));
                            valsScratch.add(1.0);
                        }
                    }
                }
                int internalBIdx = -1;
                if (!phaseAObjective && !breederSeedActRow.isEmpty()) {
                    // Gate ONLY internal breeder-SCC edges (both consuming AND producing inside the same SCC).
                    internalBIdx = internalBreederSccOfRecipe(index, graph, qr, breederSeedActRow);
                    if (internalBIdx >= 0) {
                        rowsScratch.add(breederSeedActRow.get(internalBIdx));
                        valsScratch.add(1.0);
                    }
                }
                IntArrayList bkWcIndices = wcActRowsByBranch != null ? wcActRowsByBranch.get(bk) : null;
                if (bkWcIndices != null) {
                    for (int wii = 0; wii < bkWcIndices.size(); wii++) {
                        int wi = bkWcIndices.getInt(wii);
                        rowsScratch.add(wcActRows[wi]);
                        valsScratch.add(1.0);
                    }
                }
                if (wcExtRowsByClass != null && !wcExtRowsByClass.isEmpty()) {
                    ReachabilityWitness wcWitness = rmp.activeTransWitness != null
                            ? rmp.activeTransWitness
                            : index.transientWitness();
                    for (QuotientOutputSlot out : qr.outputs()) {
                        int oc = out.classId();
                        List<int[]> extList = wcExtRowsByClass.get(oc);
                        if (extList == null) {
                            continue;
                        }
                        double outMacro = index.toMacroUnits(oc, out.latticeAmount());
                        for (int[] pair : extList) {
                            int wi = pair[0];
                            WorkingCapitalCycle wc = rmp.detectedWorkingCycles.get(wi);
                            if (isAcyclicExternalSeedProducer(
                                index, rmp, wcWitness, bk, oc, wc.classIds(), wcBranchSets[wi]
                            )) {
                                rowsScratch.add(pair[1]);
                                valsScratch.add(outMacro);
                            }
                        }
                    }
                    for (ContainerReturnSlot ret : qr.containerReturns()) {
                        int rc = graph.classIdOfResource(ret.resourceId());
                        List<int[]> extList = wcExtRowsByClass.get(rc);
                        if (extList == null) {
                            continue;
                        }
                        long retLat = Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId()));
                        double retMacro = index.toMacroUnits(rc, retLat);
                        for (int[] pair : extList) {
                            int wi = pair[0];
                            WorkingCapitalCycle wc = rmp.detectedWorkingCycles.get(wi);
                            if (isAcyclicExternalSeedProducer(
                                index, rmp, wcWitness, bk, rc, wc.classIds(), wcBranchSets[wi]
                            )) {
                                rowsScratch.add(pair[1]);
                                valsScratch.add(retMacro);
                            }
                        }
                    }
                }
                double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), phaseAObjective, computeMaxQueryPhysicalDemand(index, query));
                int col = recordCol(
                    mb.addContinuousCol(rCost, Double.POSITIVE_INFINITY, rowsScratch, valsScratch),
                    packTag((byte) 6, bk.quotientRecipeId(), bk.branchIndex()),
                    colByTag,
                    colTagByCol
                );
                transBranchCol.put(packPair(bk.quotientRecipeId(), bk.branchIndex()), col);
                if (!phaseAObjective) {
                    if (usesTransFac) {
                        transFacControlledCols.computeIfAbsent(fc, k -> new IntArrayList(4)).add(col);
                    }
                    if (cats != null) {
                        for (int ci = 0; ci < cats.size(); ci++) {
                            int cc = cats.getInt(ci);
                            if (transFacActRow.containsKey(cc)) {
                                transFacControlledCols.computeIfAbsent(cc, k -> new IntArrayList(4)).add(col);
                            }
                        }
                    }
                    if (internalBIdx >= 0) {
                        breederControlledCols.computeIfAbsent(internalBIdx, k -> new IntArrayList(4)).add(col);
                    }
                    if (bkWcIndices != null) {
                        for (int wii = 0; wii < bkWcIndices.size(); wii++) {
                            wcControlledCols[bkWcIndices.getInt(wii)].add(col);
                        }
                    }
                }
            }
        }

        // 3. Add steady-state columns.
        if (query.hasSteadyState()) {
            var cIt = rmp.steadyClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                int row = steadyClassRow.get(cid);
                if (index.isWorldSource(cid)) {
                    double wCost = phaseAObjective
                            ? 0.0
                            : scaleWorldCost(index.worldAcquisitionCost(cid), query.objectiveProfile());
                    int col = recordCol(
                        mb.addContinuousCol(wCost, Double.POSITIVE_INFINITY, row, 1.0),
                        packTag((byte) 7, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    steadyWorldCol.put(cid, col);
                }
                if (assumedSteadyClasses.contains(cid)) {
                    boolean isDirectFallback = directFallbackClasses != null && directFallbackClasses.contains(cid);
                    double aCost = phaseAObjective
                            ? phaseAAssumeCost(index, cid, isDirectFallback)
                            : 12.0 * Math.min(1e9, index.unpackScale(cid));
                    int col = recordCol(
                        mb.addContinuousCol(aCost, Double.POSITIVE_INFINITY, row, 1.0),
                        packTag((byte) 8, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    steadyAssumeCol.put(cid, col);
                }
                int eCol = recordCol(
                    mb.addContinuousCol(phaseAObjective ? 0.0 : steadyByproductSlackCost, Double.POSITIVE_INFINITY, row, -1.0),
                    packTag((byte) 9, cid, 0),
                    colByTag,
                    colTagByCol
                );
                steadySurplusCol.put(cid, eCol);
                defaultSlackColByRow.put(row, eCol);
            }

            var hIt = rmp.steadyHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int hRow = steadyHubRow.get(hubId);
                QuotientPoolHub hub = graph.poolHubOf(hubId);
                IntOpenHashSet members = rmp.steadyHubMembers.get(hubId);
                if (members == null) {
                    continue;
                }
                int[] allMembers = hub.memberClassIdsUnsafe();
                long[] unitAmts = hub.memberUnitAmountsUnsafe();
                for (int k = 0; k < allMembers.length; k++) {
                    int mc = allMembers[k];
                    if (!members.contains(mc)) {
                        continue;
                    }
                    int cRow = steadyClassRow.get(mc);
                    if (cRow < 0) {
                        continue;
                    }
                    double unitMacro = index.toMacroUnits(mc, unitAmts[k]);
                    int col = recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, cRow, -unitMacro, hRow, 1.0),
                        packTag((byte) 10, hubId, mc),
                        colByTag,
                        colTagByCol
                    );
                    steadyHubTransferCol.put(packPair(hubId, mc), col);
                    if (!defaultSlackColByRow.containsKey(hRow)) {
                        defaultSlackColByRow.put(hRow, col);
                    }
                }
            }

            for (BranchKey bk : rmp.steadyBranches) {
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                rowsScratch.clear();
                valsScratch.clear();
                populateRecipeFlowEntries(index, qr, br, steadyClassRow, steadyHubRow, null, rowsScratch, valsScratch);
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                boolean usesSteadyFac = fc >= 0 && steadyFacCapRow.containsKey(fc);
                if (usesSteadyFac) {
                    double durSec = br.durationTicks() > 0L
                            ? (double) br.durationTicks() / 20.0
                            : defaultSteadyDurationSec;
                    rowsScratch.add(steadyFacCapRow.get(fc));
                    valsScratch.add(-durSec);
                    rowsScratch.add(steadyFacActRow.get(fc));
                    valsScratch.add(1.0);
                }
                int internalBIdx = -1;
                if (!phaseAObjective && !breederSeedActRow.isEmpty()) {
                    internalBIdx = internalBreederSccOfRecipe(index, graph, qr, breederSeedActRow);
                    if (internalBIdx >= 0) {
                        rowsScratch.add(breederSeedActRow.get(internalBIdx));
                        valsScratch.add(1.0);
                    }
                }
                double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), phaseAObjective, computeMaxQueryPhysicalDemand(index, query));
                int col = recordCol(
                    mb.addContinuousCol(rCost, Double.POSITIVE_INFINITY, rowsScratch, valsScratch),
                    packTag((byte) 11, bk.quotientRecipeId(), bk.branchIndex()),
                    colByTag,
                    colTagByCol
                );
                steadyBranchCol.put(packPair(bk.quotientRecipeId(), bk.branchIndex()), col);
                if (!phaseAObjective) {
                    if (usesSteadyFac) {
                        steadyFacControlledCols.computeIfAbsent(fc, k -> new IntArrayList(4)).add(col);
                    }
                    if (internalBIdx >= 0) {
                        breederControlledCols.computeIfAbsent(internalBIdx, k -> new IntArrayList(4)).add(col);
                    }
                }
            }
        }

        // 4. Add binary facility activation columns y_f, steady parallel machine columns M_f, and slacks.
        double facilityFixedCost = switch (query.objectiveProfile()) {
            case oneOffHandcraft -> 65.0;
            case minimalNewMachines -> 40.0;
            case minimalSteps -> 12.0;
            case minimalRawResources -> 8.0;
            case homebound -> 16.0;
            case balanced -> 18.0;
        };
        Set<String> nativeEcosystemNamespaces = computeNativeEcosystemNamespaces(index, query);

        IntOpenHashSet allFacilityClasses = new IntOpenHashSet();
        if (query.hasTransient()) {
            allFacilityClasses.addAll(rmp.unownedTransientFacilities);
        }
        if (query.hasSteadyState()) {
            allFacilityClasses.addAll(rmp.steadyMachineFacilities);
        }

        var facIt = allFacilityClasses.iterator();
        while (facIt.hasNext()) {
            int fc = facIt.nextInt();
            rowsScratch.clear();
            valsScratch.clear();

            boolean inTransFac = transFacActRow.containsKey(fc);
            boolean inSteadyFac = steadyFacCapRow.containsKey(fc);
            boolean inCoupled = coupledBuildRow.containsKey(fc);

            int transActSlackCol = -1;
            int transReleaseCol = -1;
            int steadyActSlackCol = -1;
            int steadyReleaseCol = -1;
            List<int[]> vubGateTriples = null;
            if (inTransFac) {
                int actRow = transFacActRow.get(fc);
                double localFacCap = facTransCapByClass.getOrDefault(fc, defaultFacTransCap);
                rowsScratch.add(actRow);
                valsScratch.add(-localFacCap);
                // Slack: sum x_r - U_f * y_f + slack - release = 0 (release locked at 0 in LP, +Inf when y_f = 1).
                int actSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, actRow, 1.0),
                    packTag((byte) 12, fc, 0),
                    colByTag,
                    colTagByCol
                );
                transActSlackCol = actSlack;
                defaultSlackColByRow.put(actRow, actSlack);
                if (!phaseAObjective) {
                    transReleaseCol = recordCol(
                        mb.addContinuousCol(0.0, 0.0, actRow, -1.0),
                        packTag((byte) 13, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                    List<BranchKey> vubBranches = vubBranchesByFac.get(fc);
                    if (vubBranches != null && !vubBranches.isEmpty()) {
                        vubGateTriples = new ArrayList<>(vubBranches.size());
                        for (BranchKey vbk : vubBranches) {
                            Integer vRowObj = branchVubRow.get(vbk);
                            int bCol = transBranchCol.get(packPair(vbk.quotientRecipeId(), vbk.branchIndex()));
                            if (vRowObj == null || bCol < 0) {
                                continue;
                            }
                            int vRow = vRowObj;
                            double vCap = branchCapByKey.getOrDefault(vbk, localFacCap);
                            rowsScratch.add(vRow);
                            valsScratch.add(-vCap);
                            int vActSlack = recordCol(
                                mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, vRow, 1.0),
                                packTag((byte) 32, vbk.quotientRecipeId(), vbk.branchIndex()),
                                colByTag,
                                colTagByCol
                            );
                            defaultSlackColByRow.put(vRow, vActSlack);
                            int vRelCol = recordCol(
                                mb.addContinuousCol(0.0, 0.0, vRow, -1.0),
                                packTag((byte) 33, vbk.quotientRecipeId(), vbk.branchIndex()),
                                colByTag,
                                colTagByCol
                            );
                            vubGateTriples.add(new int[]{vActSlack, vRelCol, bCol});
                        }
                    }
                }
            }
            if (inSteadyFac) {
                int capRow = steadyFacCapRow.get(fc);
                int flrRow = steadyFacFloorRow.get(fc);
                int actRow = steadyFacActRow.get(fc);
                rowsScratch.add(flrRow);
                valsScratch.add(-1.0);
                rowsScratch.add(actRow);
                valsScratch.add(-facSteadyCap);

                // Parallel machine count M_f >= 0.
                double perMachineCost = phaseAObjective ? 0.0 : (facilityFixedCost * 0.25);
                int mCol;
                if (inCoupled) {
                    mCol = mb.addContinuousCol(
                        perMachineCost,
                        Double.POSITIVE_INFINITY,
                        new int[]{capRow, flrRow, coupledBuildRow.get(fc)},
                        new double[]{1.0, 1.0, -1.0}
                    );
                } else {
                    mCol = mb.addContinuousCol(perMachineCost, Double.POSITIVE_INFINITY, capRow, 1.0, flrRow, 1.0);
                }
                mCol = recordCol(mCol, packTag((byte) 14, fc, 0), colByTag, colTagByCol);
                steadyMachineCountCol.put(fc, mCol);

                // Slacks for capacity, floor, and activity rows.
                int capSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, capRow, -1.0),
                    packTag((byte) 15, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(capRow, capSlack);
                int flrSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, flrRow, -1.0),
                    packTag((byte) 16, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(flrRow, flrSlack);
                int actSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, actRow, 1.0),
                    packTag((byte) 17, fc, 0),
                    colByTag,
                    colTagByCol
                );
                steadyActSlackCol = actSlack;
                defaultSlackColByRow.put(actRow, actSlack);
                if (!phaseAObjective) {
                    steadyReleaseCol = recordCol(
                        mb.addContinuousCol(0.0, 0.0, actRow, -1.0),
                        packTag((byte) 18, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                }

                if (inCoupled) {
                    int cplRow = coupledBuildRow.get(fc);
                    int tRow = transClassRow.get(fc);
                    // extraBuild_f - M_f - slackCouple = -ownedCount  => extraBuild_f >= M_f - ownedCount
                    int ebCol = tRow >= 0
                            ? mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, cplRow, 1.0, tRow, -1.0)
                            : mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, cplRow, 1.0);
                    recordCol(ebCol, packTag((byte) 19, fc, 0), colByTag, colTagByCol);
                    int cplSlack = recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, cplRow, -1.0),
                        packTag((byte) 20, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                    defaultSlackColByRow.put(cplRow, cplSlack);
                }
            }
            // Transient-only unowned facility build demand (-1.0 * y_f in transient class row).
            if (inTransFac && !inCoupled && transClassRow.containsKey(fc)) {
                rowsScratch.add(transClassRow.get(fc));
                valsScratch.add(-1.0);
            }

            if (!rowsScratch.isEmpty()) {
                double yCost;
                if (phaseAObjective) {
                    yCost = 0.0;
                } else if (index.ownedFacilityCount(fc) > 0) {
                    yCost = 0.01;
                } else {
                    int[] facResIds = graph.classOf(fc).memberResourceIdsUnsafe();
                    String facNs = facResIds.length > 0
                            ? namespaceOfKey(index.model().universe().resourceOf(facResIds[0]))
                            : "minecraft";
                    EcosystemStance stance = index.ecosystemStanceOf(facNs);
                    if (stance == EcosystemStance.banned) {
                        yCost = facilityFixedCost * 50.0;
                    } else if (stance == EcosystemStance.avoid) {
                        yCost = facilityFixedCost * 6.0;
                    } else if (stance == EcosystemStance.established) {
                        yCost = facilityFixedCost * 0.45;
                    } else if (nativeEcosystemNamespaces.contains(facNs)) {
                        yCost = facilityFixedCost;
                    } else {
                        double foreignMult = query.objectiveProfile() == ObjectiveProfile.oneOffHandcraft ? 2.5 : 1.35;
                        yCost = facilityFixedCost * foreignMult;
                    }
                }
                int yCol = recordCol(
                    phaseAObjective
                            ? mb.addContinuousCol(yCost, 1.0, rowsScratch, valsScratch)
                            : mb.addBinaryCol(yCost, rowsScratch, valsScratch, "fac"),
                    packTag((byte) 21, fc, 0),
                    colByTag,
                    colTagByCol
                );
                if (!phaseAObjective) {
                    if (rmp.witnessSkeletonFacilities.contains(fc)) {
                        mb.markPreferredIncumbentBinary(yCol);
                    }
                    int[] allTransCtrl = null;
                    if (transReleaseCol >= 0) {
                        IntArrayList ctrl = transFacControlledCols.get(fc);
                        allTransCtrl = ctrl != null ? ctrl.toIntArray() : new int[0];
                        mb.addIndicatorGate(
                            yCol,
                            transActSlackCol,
                            transReleaseCol,
                            allTransCtrl
                        );
                    }
                    if (vubGateTriples != null) {
                        for (int[] triple : vubGateTriples) {
                            // Share allTransCtrl so dead-indicator pruning never turns off yCol
                            // merely because one disaggregated VUB branch is unused while sibling
                            // branches on the same facility are active!
                            int[] gateCtrl = allTransCtrl != null ? allTransCtrl : new int[]{triple[2]};
                            mb.addIndicatorGate(yCol, triple[0], triple[1], gateCtrl);
                        }
                    }
                    if (steadyReleaseCol >= 0) {
                        IntArrayList ctrl = steadyFacControlledCols.get(fc);
                        mb.addIndicatorGate(
                            yCol,
                            steadyActSlackCol,
                            steadyReleaseCol,
                            ctrl != null ? ctrl.toIntArray() : new int[0]
                        );
                    }
                }
                facilityBinaryCol.put(fc, yCol);
            }
        }

        // 5. Mandatory breeder cycle-seed binary gates (any SCC member in transClassRow can inject the seed).
        if (!breederSeedActRow.isEmpty()) {
            var breeders = index.model().conservationAnalysis().mandatoryBreederSccs();
            var bIt = breederSeedActRow.int2IntEntrySet().fastIterator();
            while (bIt.hasNext()) {
                var e = bIt.next();
                int bIdx = e.getIntKey();
                int actRow = e.getIntValue();
                int supRow = breederSeedSupplyRow.get(bIdx);
                double bCap = breederCapByScc.getOrDefault(bIdx, 256.0);
                for (int mc : breeders.get(bIdx).classIds()) {
                    int tRow = transClassRow.get(mc);
                    if (tRow >= 0) {
                        // Seed injection s_{b,mc} >= 0: consumes 1 unit of mc, supplies 1 seed to supRow.
                        recordCol(
                            mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, tRow, -1.0, supRow, 1.0),
                            packTag((byte) 22, bIdx, mc),
                            colByTag,
                            colTagByCol
                        );
                    }
                }
                int zCol = recordCol(
                    mb.addBinaryCol(
                        5.0,
                        new int[]{actRow, supRow},
                        new double[]{-bCap, -1.0},
                        "seed"
                    ),
                    packTag((byte) 23, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                mb.markPreferredIncumbentBinary(zCol);
                int bActSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, actRow, 1.0),
                    packTag((byte) 24, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(actRow, bActSlack);
                int breederReleaseCol = recordCol(
                    mb.addContinuousCol(0.0, 0.0, actRow, -1.0),
                    packTag((byte) 25, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                IntArrayList bCtrl = breederControlledCols.get(bIdx);
                mb.addIndicatorGate(zCol, bActSlack, breederReleaseCol, bCtrl != null ? bCtrl.toIntArray() : new int[0]);
                int bSupSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, supRow, -1.0),
                    packTag((byte) 26, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(supRow, bSupSlack);
            }
        }

        // 6. Working-capital cycle binary gates (enforces exact external bootstrap seeds + working-seed retention).
        if (wcCount > 0) {
            IntArrayList zRows = new IntArrayList(8);
            DoubleArrayList zVals = new DoubleArrayList(8);
            for (int wi = 0; wi < wcCount; wi++) {
                WorkingCapitalCycle wc = rmp.detectedWorkingCycles.get(wi);
                int actRow = wcActRows[wi];
                zRows.clear();
                zVals.clear();
                zRows.add(actRow);
                zVals.add(-wcCaps[wi]);
                for (int[] pair : wcExtRowsPerCycle[wi]) {
                    int sc = pair[0];
                    int extRow = pair[1];
                    double needMacro = index.toMacroUnits(sc, wc.seedLatticeByClass().getOrDefault(sc, 1L));
                    zRows.add(extRow);
                    zVals.add(-needMacro);
                }
                for (int[] pair : wcRetRowsPerCycle[wi]) {
                    int sc = pair[0];
                    int retRow = pair[1];
                    double needMacro = index.toMacroUnits(sc, wc.seedLatticeByClass().getOrDefault(sc, 1L));
                    zRows.add(retRow);
                    zVals.add(-needMacro);
                }
                int zCol = recordCol(
                    mb.addBinaryCol(0.5, zRows.toIntArray(), zVals.toDoubleArray(), "wcycle"),
                    packTag((byte) 27, wi, 0),
                    colByTag,
                    colTagByCol
                );
                mb.markPreferredIncumbentBinary(zCol);
                int actSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, actRow, 1.0),
                    packTag((byte) 28, wi, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(actRow, actSlack);
                int releaseCol = recordCol(
                    mb.addContinuousCol(0.0, 0.0, actRow, -1.0),
                    packTag((byte) 29, wi, 0),
                    colByTag,
                    colTagByCol
                );
                mb.addIndicatorGate(zCol, actSlack, releaseCol, wcControlledCols[wi].toIntArray());
                for (int[] pair : wcExtRowsPerCycle[wi]) {
                    int sc = pair[0];
                    int extRow = pair[1];
                    int extSlack = recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, extRow, -1.0),
                        packTag((byte) 30, wi, sc),
                        colByTag,
                        colTagByCol
                    );
                    defaultSlackColByRow.put(extRow, extSlack);
                }
                for (int[] pair : wcRetRowsPerCycle[wi]) {
                    int sc = pair[0];
                    int retRow = pair[1];
                    int retSlack = recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, retRow, -1.0),
                        packTag((byte) 31, wi, sc),
                        colByTag,
                        colTagByCol
                    );
                    defaultSlackColByRow.put(retRow, retSlack);
                }
            }
        }

        return new BuiltRmpProgram(
            mb.build(),
            transClassRow,
            transHubRow,
            steadyClassRow,
            steadyHubRow,
            transBranchCol,
            transHubTransferCol,
            transStockCol,
            transWorldCol,
            transAssumeCol,
            transSurplusCol,
            facilityBinaryCol,
            steadyBranchCol,
            steadyHubTransferCol,
            steadyWorldCol,
            steadyAssumeCol,
            steadySurplusCol,
            steadyMachineCountCol,
            rowByTag,
            rowTagByRow,
            colByTag,
            colTagByCol,
            defaultSlackColByRow
        );
    }

    private static int recordRow(
        int rowIdx,
        long tag,
        Long2IntOpenHashMap rowByTag,
        LongArrayList rowTagByRow
    ) {
        rowByTag.put(tag, rowIdx);
        rowTagByRow.add(tag);
        return rowIdx;
    }

    private static int recordCol(
        int colIdx,
        long tag,
        Long2IntOpenHashMap colByTag,
        LongArrayList colTagByCol
    ) {
        colByTag.put(tag, colIdx);
        colTagByCol.add(tag);
        return colIdx;
    }

    private static int internalBreederSccOfRecipe(
        BeliefReachabilityIndex index,
        QuotientGraph graph,
        QuotientRecipe qr,
        Int2IntOpenHashMap breederSeedActRow
    ) {
        for (QuotientOutputSlot out : qr.outputs()) {
            int bIdx = index.breederSccOfClass(out.classId());
            if (bIdx < 0 || !breederSeedActRow.containsKey(bIdx)) {
                continue;
            }
            for (QuotientInputSlot in : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(in.hubId());
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (index.breederSccOfClass(mc) == bIdx) {
                        return bIdx;
                    }
                }
            }
        }
        return -1;
    }

    private record FacilityCapEstimates(
        Int2DoubleOpenHashMap facilityCaps,
        Map<BranchKey, Double> branchCaps
    ) {}

    private static FacilityCapEstimates computePerFacilityTransientCaps(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        Int2DoubleOpenHashMap transientDemandMacro,
        double steadyMachineScale
    ) {
        double maxCap = 1.0e9;
        QuotientGraph graph = index.graph();
        Int2DoubleOpenHashMap classDemand = new Int2DoubleOpenHashMap(rmp.transientClasses.size() + 8);
        var tdIt = transientDemandMacro.int2DoubleEntrySet().fastIterator();
        while (tdIt.hasNext()) {
            var e = tdIt.next();
            classDemand.addTo(e.getIntKey(), Math.max(1.0, e.getDoubleValue()));
        }
        var fIt = rmp.unownedTransientFacilities.iterator();
        while (fIt.hasNext()) {
            int fc = fIt.nextInt();
            classDemand.put(fc, Math.max(classDemand.getOrDefault(fc, 0.0), 1.0 + steadyMachineScale));
        }

        // Deduplicate active transient QuotientRecipes so multi-branch recipes do not double-count fan-in.
        IntOpenHashSet uniqueRids = new IntOpenHashSet(rmp.transientBranches.size() + 8);
        for (BranchKey bk : rmp.transientBranches) {
            uniqueRids.add(bk.quotientRecipeId());
        }
        int[] activeRids = uniqueRids.toIntArray();

        // Reuse one scratch map across passes & use indexed loops (zero Iterator / Integer boxing!).
        Int2DoubleOpenHashMap passReq = new Int2DoubleOpenHashMap(classDemand.size() + 32);
        for (int pass = 0; pass < 32; pass++) {
            boolean changed = false;
            passReq.clear();
            for (int ri = 0; ri < activeRids.length; ri++) {
                QuotientRecipe qr = graph.recipeOf(activeRids[ri]);
                double maxBatches = 0.0;
                List<QuotientOutputSlot> qOuts = qr.outputs();
                for (int oi = 0; oi < qOuts.size(); oi++) {
                    QuotientOutputSlot out = qOuts.get(oi);
                    double d = classDemand.getOrDefault(out.classId(), 0.0);
                    if (d <= 0.0) {
                        continue;
                    }
                    double outMacro = index.toMacroUnits(out.classId(), out.latticeAmount());
                    if (outMacro > 1e-12) {
                        double b = d / outMacro;
                        if (b > maxBatches) {
                            maxBatches = b;
                        }
                    }
                }
                if (maxBatches <= 0.0) {
                    continue;
                }
                if (maxBatches > maxCap) {
                    maxBatches = maxCap;
                }
                List<QuotientInputSlot> qIns = qr.inputs();
                for (int ii = 0; ii < qIns.size(); ii++) {
                    QuotientInputSlot in = qIns.get(ii);
                    QuotientPoolHub hub = graph.poolHubOf(in.hubId());
                    if (hub.isSingleton()) {
                        int mc = hub.memberClassIdsUnsafe()[0];
                        double req = Math.min(
                            maxCap,
                            maxBatches * index.toMacroUnits(mc, in.amount() * hub.memberUnitAmountsUnsafe()[0])
                        );
                        double next = Math.min(maxCap, passReq.getOrDefault(mc, 0.0) + req);
                        passReq.put(mc, next);
                    } else {
                        IntOpenHashSet members = rmp.transientHubMembers.get(hub.hubId());
                        if (members == null) {
                            continue;
                        }
                        int[] allMembers = hub.memberClassIdsUnsafe();
                        long[] unitAmts = hub.memberUnitAmountsUnsafe();
                        for (int k = 0; k < allMembers.length; k++) {
                            int mc = allMembers[k];
                            if (!members.contains(mc)) {
                                continue;
                            }
                            double req = Math.min(
                                maxCap,
                                maxBatches * in.amount() * index.toMacroUnits(mc, unitAmts[k])
                            );
                            double next = Math.min(maxCap, passReq.getOrDefault(mc, 0.0) + req);
                            passReq.put(mc, next);
                        }
                    }
                }
            }
            var reqIt = passReq.int2DoubleEntrySet().fastIterator();
            while (reqIt.hasNext()) {
                var e = reqIt.next();
                int mc = e.getIntKey();
                double req = e.getDoubleValue();
                double prev = classDemand.getOrDefault(mc, 0.0);
                if (req > prev * 1.05 + 1e-6) {
                    classDemand.put(mc, req);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        // Tight demand-derived per-branch VUBs & aggregate facility caps (released to +Inf via
        // IndicatorGate when y_f = 1, so tight caps dramatically strengthen LP relaxation without
        // ever causing false MIP infeasibility!).
        Int2DoubleOpenHashMap facCap = new Int2DoubleOpenHashMap(rmp.unownedTransientFacilities.size() + 8);
        Map<BranchKey, Double> branchCaps = new HashMap<>(rmp.transientBranches.size() + 8);
        for (BranchKey bk : rmp.transientBranches) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            double batches = 1.0;
            for (QuotientOutputSlot out : qr.outputs()) {
                double d = classDemand.getOrDefault(out.classId(), 0.0);
                double outMacro = index.toMacroUnits(out.classId(), out.latticeAmount());
                if (d > 0.0 && outMacro > 1e-12) {
                    batches = Math.max(batches, d / outMacro);
                }
            }
            double needed = Math.min(maxCap, Math.max(16.0, Math.ceil(batches * 3.0 + 4.0)));
            branchCaps.put(bk, needed);
            int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
            if (fc >= 0 && rmp.unownedTransientFacilities.contains(fc)) {
                facCap.addTo(fc, needed);
            }
            IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
            if (cats != null) {
                for (int ci = 0; ci < cats.size(); ci++) {
                    int cc = cats.getInt(ci);
                    if (rmp.unownedTransientFacilities.contains(cc)) {
                        facCap.addTo(cc, needed);
                    }
                }
            }
        }
        var capIt = facCap.int2DoubleEntrySet().fastIterator();
        while (capIt.hasNext()) {
            var e = capIt.next();
            e.setValue(Math.min(maxCap, Math.max(32.0, e.getDoubleValue())));
        }
        return new FacilityCapEstimates(facCap, branchCaps);
    }

    private int priceImprovingColumns(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        double[] dual,
        boolean allowSalvage,
        Set<String> extraWormholes,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness
    ) {
        int added = 0;
        if (query.hasTransient()) {
            added += priceLayer(
                index,
                query,
                rmp,
                built.transClassRow,
                built.transHubRow,
                built.transBranchCol,
                dual,
                true,
                allowSalvage,
                extraWormholes,
                transWitness
            );
        }
        if (query.hasSteadyState()) {
            added += priceLayer(
                index,
                query,
                rmp,
                built.steadyClassRow,
                built.steadyHubRow,
                built.steadyBranchCol,
                dual,
                false,
                false,
                extraWormholes,
                steadyWitness
            );
        }
        return added;
    }

    private record PricedCandidate(boolean isHubMember, int idA, int idB, int facClass, double reducedCost) {}

    private int priceLayer(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace rmp,
        Int2IntOpenHashMap classRow,
        Int2IntOpenHashMap hubRow,
        Long2IntOpenHashMap activeBranchCols,
        double[] dual,
        boolean transientLayer,
        boolean allowSalvage,
        Set<String> extraWormholes,
        ReachabilityWitness witness
    ) {
        boolean[] reachOverride = witness.reachable();
        QuotientGraph graph = index.graph();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        IntOpenHashSet activeClasses = transientLayer ? rmp.transientClasses : rmp.steadyClasses;
        IntOpenHashSet activeHubs = transientLayer ? rmp.transientHubs : rmp.steadyHubs;
        Int2ObjectOpenHashMap<IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        List<PricedCandidate> improving = new ArrayList<>(32);

        // 0. Bounded forward dual relaxation from active surplus/cheap classes (dual[c] < knuthVals[c]).
        //    Allows exact column generation to discover multi-hop regenerative catalyst / chemical loops
        //    (e.g. 5-step cat_1 -> cat_2 -> cat_3 -> cat_4 -> cat_0) whose intermediate classes are not
        //    yet in the RMP and therefore would otherwise be over-priced by acyclic knuthVals!
        Int2DoubleOpenHashMap relaxedPi = computeForwardRelaxedDuals(
            index,
            query,
            activeClasses,
            classRow,
            dual,
            knuthVals,
            transientLayer,
            allowSalvage,
            extraWormholes,
            reachOverride
        );

        // 1. Price omitted multi-member hub candidates (rc = unit * pi_or_knuth[m] - mu_H).
        var hIt = activeHubs.iterator();
        while (hIt.hasNext()) {
            int hubId = hIt.nextInt();
            int hRowIdx = hubRow.get(hubId);
            if (hRowIdx < 0) {
                continue;
            }
            double mu = dual[hRowIdx];
            QuotientPoolHub hub = graph.poolHubOf(hubId);
            IntOpenHashSet present = hubMembers.get(hubId);
            int[] allMembers = hub.memberClassIdsUnsafe();
            long[] unitAmts = hub.memberUnitAmountsUnsafe();
            for (int k = 0; k < allMembers.length; k++) {
                int mc = allMembers[k];
                if ((present != null && present.contains(mc)) || !isClassReachable(index, mc, transientLayer, reachOverride)) {
                    continue;
                }
                double unitMacro = index.toMacroUnits(mc, unitAmts[k]);
                int cRowIdx = classRow.get(mc);
                double shadowPi;
                if (cRowIdx >= 0) {
                    shadowPi = dual[cRowIdx];
                } else if (index.isWorldSource(mc)) {
                    shadowPi = scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile());
                } else if (Double.isFinite(knuthVals[mc])) {
                    shadowPi = knuthVals[mc];
                } else {
                    continue;
                }
                double rc = unitMacro * shadowPi - mu;
                if (rc < pricingTolerance) {
                    improving.add(new PricedCandidate(true, hubId, mc, -1, rc));
                }
            }
        }

        // 2. Price omitted branches producing any active class.
        IntOpenHashSet inspectedRecipes = new IntOpenHashSet(256);
        var cIt = activeClasses.iterator();
        while (cIt.hasNext()) {
            int cid = cIt.nextInt();
            for (int rid : graph.producersOfClass(cid)) {
                if (!inspectedRecipes.add(rid) || !index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (!allInputsHaveReachableMember(index, qr, transientLayer, reachOverride)) {
                    continue;
                }
                double outDualSum = 0.0;
                List<QuotientOutputSlot> qOuts = qr.outputs();
                for (int oi = 0, oSz = qOuts.size(); oi < oSz; oi++) {
                    QuotientOutputSlot out = qOuts.get(oi);
                    int oRow = classRow.get(out.classId());
                    if (oRow >= 0) {
                        outDualSum += index.toMacroUnits(out.classId(), out.latticeAmount()) * dual[oRow];
                    }
                }
                List<ContainerReturnSlot> qRets = qr.containerReturns();
                for (int ri = 0, rSz = qRets.size(); ri < rSz; ri++) {
                    ContainerReturnSlot ret = qRets.get(ri);
                    int rcId = graph.classIdOfResource(ret.resourceId());
                    int rRow = classRow.get(rcId);
                    if (rRow >= 0) {
                        long lat = ret.amount() * graph.latticeMultiplierOfResource(ret.resourceId());
                        outDualSum += index.toMacroUnits(rcId, lat) * dual[rRow];
                    }
                }
                double inDualSum = 0.0;
                boolean pricingValid = true;
                List<QuotientInputSlot> qIns = qr.inputs();
                for (int ii = 0, iSz = qIns.size(); ii < iSz; ii++) {
                    QuotientInputSlot slot = qIns.get(ii);
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int mc = hub.memberClassIdsUnsafe()[0];
                        double needMacro = index.toMacroUnits(mc, slot.amount() * hub.memberUnitAmountsUnsafe()[0]);
                        int mRow = classRow.get(mc);
                        double pi;
                        if (mRow >= 0) {
                            pi = dual[mRow];
                        } else if (relaxedPi != null && relaxedPi.containsKey(mc)) {
                            pi = relaxedPi.get(mc);
                        } else if (index.isWorldSource(mc)) {
                            pi = scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile());
                        } else {
                            pi = knuthVals[mc];
                        }
                        if (!Double.isFinite(pi)) {
                            pricingValid = false;
                            break;
                        }
                        inDualSum += needMacro * pi;
                    } else {
                        int hRowIdx = hubRow.get(hub.hubId());
                        if (hRowIdx >= 0) {
                            inDualSum += (double) slot.amount() * dual[hRowIdx];
                        } else {
                            // Estimate hub price from its cheapest reachable member.
                            double bestMem = Double.POSITIVE_INFINITY;
                            int[] ms = hub.memberClassIdsUnsafe();
                            long[] us = hub.memberUnitAmountsUnsafe();
                            for (int k = 0; k < ms.length; k++) {
                                int mc = ms[k];
                                if (!isClassReachable(index, mc, transientLayer, reachOverride)) {
                                    continue;
                                }
                                double uM = index.toMacroUnits(mc, us[k]);
                                int mcRow = classRow.get(mc);
                                double pi;
                                if (mcRow >= 0) {
                                    pi = dual[mcRow];
                                } else if (relaxedPi != null && relaxedPi.containsKey(mc)) {
                                    pi = relaxedPi.get(mc);
                                } else if (index.isWorldSource(mc)) {
                                    pi = scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile());
                                } else {
                                    pi = knuthVals[mc];
                                }
                                if (Double.isFinite(pi)) {
                                    bestMem = Math.min(bestMem, uM * pi);
                                }
                            }
                            if (!Double.isFinite(bestMem)) {
                                pricingValid = false;
                                break;
                            }
                            inDualSum += (double) slot.amount() * bestMem;
                        }
                    }
                }
                if (!pricingValid) {
                    continue;
                }
                List<QuotientBranch> branches = qr.branches();
                for (int bi = 0, bSz = branches.size(); bi < bSz; bi++) {
                    if (activeBranchCols.containsKey(packPair(rid, bi))) {
                        continue;
                    }
                    QuotientBranch br = branches.get(bi);
                    if (index.isBranchBanned(qr, bi, br)) {
                        continue;
                    }
                    int facClass = selectBestFacilityClass(
                        index, qr, rid, bi, transientLayer, reachOverride, witness.reachRank(),
                        minOutputReachRank(graph, qr, witness.reachRank())
                    );
                    if (facClass == -2 || !allReusableCatalystsReachable(index, rid, bi, transientLayer, reachOverride)) {
                        continue;
                    }
                    double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), false, computeMaxQueryPhysicalDemand(index, query));
                    double rc = rCost + inDualSum - outDualSum;
                    if (rc < pricingTolerance) {
                        improving.add(new PricedCandidate(false, rid, bi, facClass, rc));
                    }
                }
            }
        }

        if (improving.isEmpty()) {
            return 0;
        }
        improving.sort(Comparator.comparingDouble(PricedCandidate::reducedCost));

        int added = 0;
        ArrayDeque<Integer> newlyAddedClasses = new ArrayDeque<>();
        int limit = Math.min(maxPricedColumnsPerRound, improving.size());
        for (int i = 0; i < limit; i++) {
            PricedCandidate cand = improving.get(i);
            if (cand.isHubMember) {
                int hubId = cand.idA;
                int mc = cand.idB;
                if (hubMembers.computeIfAbsent(hubId, k -> new IntOpenHashSet(8)).add(mc)) {
                    added++;
                    if (activeClasses.add(mc)) {
                        newlyAddedClasses.add(mc);
                    }
                }
            } else {
                BranchKey bk = new BranchKey(cand.idA, cand.idB);
                if (activeBranches.add(bk)) {
                    added++;
                    QuotientRecipe qr = graph.recipeOf(cand.idA);
                    registerBranchIntoRmp(
                        index,
                        rmp,
                        bk,
                        qr,
                        qr.branches().get(cand.idB),
                        cand.facClass,
                        transientLayer,
                        reachOverride,
                        witness.reachRank(),
                        knuthVals,
                        activeClasses,
                        activeHubs,
                        hubMembers,
                        newlyAddedClasses
                    );
                }
            }
        }

        // Close backward witness support for every newly introduced class (guaranteed feasible, never truncated!).
        if (!newlyAddedClasses.isEmpty()) {
            IntArrayList seeds = new IntArrayList(newlyAddedClasses.size());
            while (!newlyAddedClasses.isEmpty()) {
                seeds.add(newlyAddedClasses.poll());
            }
            closeWitnessSkeleton(index, rmp, seeds.toIntArray(), transientLayer, witness);
        }
        return added;
    }

    private void populateRecipeFlowEntries(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        QuotientBranch br,
        Int2IntOpenHashMap classRow,
        Int2IntOpenHashMap hubRow,
        @Nullable LongOpenHashSet excludedByproductOutputs,
        IntArrayList rows,
        DoubleArrayList vals
    ) {
        QuotientGraph graph = index.graph();
        int qrid = qr.quotientRecipeId();
        for (QuotientOutputSlot out : qr.outputs()) {
            int oc = out.classId();
            if (excludedByproductOutputs != null && excludedByproductOutputs.contains(packPair(qrid, oc))) {
                continue;
            }
            int r = classRow.get(oc);
            if (r >= 0) {
                rows.add(r);
                vals.add(index.toMacroUnits(oc, out.latticeAmount()));
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            int cid = graph.classIdOfResource(ret.resourceId());
            if (excludedByproductOutputs != null && excludedByproductOutputs.contains(packPair(qrid, cid))) {
                continue;
            }
            int r = classRow.get(cid);
            if (r >= 0) {
                long lat = ret.amount() * graph.latticeMultiplierOfResource(ret.resourceId());
                rows.add(r);
                vals.add(index.toMacroUnits(cid, lat));
            }
        }
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int mc = hub.memberClassIdsUnsafe()[0];
                int r = classRow.get(mc);
                if (r >= 0) {
                    double amt = index.toMacroUnits(mc, slot.amount() * hub.memberUnitAmountsUnsafe()[0]);
                    rows.add(r);
                    vals.add(-amt);
                }
            } else {
                int hRowIdx = hubRow.get(hub.hubId());
                if (hRowIdx >= 0) {
                    rows.add(hRowIdx);
                    vals.add(-(double) slot.amount());
                }
            }
        }
        // Amortized durability consumption for non-reusable tools (match an active class in classRow).
        for (ChannelRequirement req : br.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                CandidatePool pool = graph.universe().poolOf(req.poolId());
                for (int toolRes : pool.memberIdsUnsafe()) {
                    int toolClass = graph.classIdOfResource(toolRes);
                    int r = classRow.get(toolClass);
                    if (r >= 0) {
                        double frac = ((double) req.durabilityCostPerBatch() / (double) req.maxDurability())
                                * index.toMacroUnits(toolClass, graph.latticeMultiplierOfResource(toolRes));
                        rows.add(r);
                        vals.add(-frac);
                        break;
                    }
                }
            }
        }
    }

    private static int pickFirstReachableFromPool(
        QuotientGraph graph,
        CandidatePool pool,
        boolean @Nullable [] reachable
    ) {
        int[] members = pool.memberIdsUnsafe();
        if (members.length == 0) {
            return -1;
        }
        if (reachable != null) {
            for (int resId : members) {
                int cid = graph.classIdOfResource(resId);
                if (reachable[cid]) {
                    return cid;
                }
            }
        }
        return graph.classIdOfResource(members[0]);
    }

    private SolvedFlowResult decodeSolution(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        MipSolveResult mipRes,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        List<BlockerDecision> blockers,
        String backendId,
        long tTotalStart,
        long reachMicros,
        long phaseAMicros,
        long pricingMicros,
        long mipMicros,
        int pricingRounds,
        int pricedColumnsAdded,
        int totalLpSolves,
        int totalPivots,
        @Nullable SolverCheckpoint checkpoint
    ) {
        double[] primal = mipRes.primalUnsafe();
        QuotientGraph graph = index.graph();

        Map<BranchKey, Double> transBranches = new LinkedHashMap<>();
        Map<BranchKey, List<Integer>> branchCatalysts = new LinkedHashMap<>();
        Map<BranchKey, Integer> branchPrimaryFacilities = new LinkedHashMap<>();
        IntOpenHashSet usedTransientFacilityClasses = new IntOpenHashSet(32);
        var tbIt = built.transBranchCol.long2IntEntrySet().fastIterator();
        while (tbIt.hasNext()) {
            var e = tbIt.next();
            double v = primal[e.getIntValue()];
            if (v > activeFlowEps) {
                long k = e.getLongKey();
                BranchKey bk = new BranchKey(unpackHi(k), unpackLo(k));
                transBranches.put(bk, v);
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                if (fc >= 0) {
                    branchPrimaryFacilities.put(bk, fc);
                    usedTransientFacilityClasses.add(fc);
                }
                IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
                if (cats != null && !cats.isEmpty()) {
                    List<Integer> cList = new ArrayList<>(cats.size());
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        cList.add(cc);
                        usedTransientFacilityClasses.add(cc);
                    }
                    branchCatalysts.put(bk, cList);
                }
            }
        }
        Map<HubTransferKey, Double> transHubs = new LinkedHashMap<>();
        var thIt = built.transHubTransferCol.long2IntEntrySet().fastIterator();
        while (thIt.hasNext()) {
            var e = thIt.next();
            double v = primal[e.getIntValue()];
            if (v > activeFlowEps) {
                long k = e.getLongKey();
                transHubs.put(new HubTransferKey(unpackHi(k), unpackLo(k)), v);
            }
        }
        Map<Integer, Double> transStock = extractPositiveMap(built.transStockCol, primal);
        Map<Integer, Double> transWorld = extractPositiveMap(built.transWorldCol, primal);
        Map<Integer, Double> transAssume = extractPositiveMap(built.transAssumeColByClass, primal);
        Map<Integer, Double> transSurplus = extractPositiveMap(built.transSurplusCol, primal);

        Map<BranchKey, Double> steadyBranches = new LinkedHashMap<>();
        Set<Integer> durationUnknownMachines = new LinkedHashSet<>();
        var sbIt = built.steadyBranchCol.long2IntEntrySet().fastIterator();
        while (sbIt.hasNext()) {
            var e = sbIt.next();
            double v = primal[e.getIntValue()];
            if (v > activeFlowEps) {
                long k = e.getLongKey();
                int rid = unpackHi(k);
                int bi = unpackLo(k);
                steadyBranches.put(new BranchKey(rid, bi), v);
                QuotientBranch br = graph.recipeOf(rid).branches().get(bi);
                if (br.durationTicks() == 0L) {
                    int[] machs = index.machineClassesOf(rid, bi);
                    if (machs.length > 0) {
                        durationUnknownMachines.add(machs[0]);
                    }
                }
            }
        }
        Map<HubTransferKey, Double> steadyHubs = new LinkedHashMap<>();
        var shIt = built.steadyHubTransferCol.long2IntEntrySet().fastIterator();
        while (shIt.hasNext()) {
            var e = shIt.next();
            double v = primal[e.getIntValue()];
            if (v > activeFlowEps) {
                long k = e.getLongKey();
                steadyHubs.put(new HubTransferKey(unpackHi(k), unpackLo(k)), v);
            }
        }
        Map<Integer, Double> steadyWorld = extractPositiveMap(built.steadyWorldCol, primal);
        Map<Integer, Double> steadyAssume = extractPositiveMap(built.steadyAssumeColByClass, primal);
        Map<Integer, Double> steadySurplus = extractPositiveMap(built.steadySurplusCol, primal);
        Map<Integer, Double> steadyMachines = extractPositiveMap(built.steadyMachineCountCol, primal);

        // Filter builtFacilities strictly to unowned facilities genuinely referenced by at least one
        // active transient branch (primary machine or catalyst) or active steady machine.
        Set<Integer> builtFacilities = new LinkedHashSet<>();
        var fbIt = built.facilityBinaryCol.int2IntEntrySet().fastIterator();
        while (fbIt.hasNext()) {
            var e = fbIt.next();
            int fc = e.getIntKey();
            if (primal[e.getIntValue()] > 0.5
                    && index.ownedFacilityCount(fc) == 0
                    && (usedTransientFacilityClasses.contains(fc) || steadyMachines.containsKey(fc))) {
                builtFacilities.add(fc);
            }
        }

        // Independently check exact LP row conservation residual ||Ax - b||_inf.
        double maxRes = computeMaxLpResidual(built.program, primal);
        long totalMicros = (System.nanoTime() - tTotalStart) / 1_000L;

        SolvedFlowResult.Status finalStatus = mapSolveStatus(
            mipRes.status(),
            !blockers.isEmpty() || !transAssume.isEmpty() || !steadyAssume.isEmpty()
        );
        SolveTelemetry telemetry = new SolveTelemetry(
            backendId,
            totalMicros,
            reachMicros,
            phaseAMicros,
            pricingMicros,
            mipMicros,
            built.program.numRows(),
            built.program.numCols(),
            built.program.binaryVarCount(),
            pricingRounds,
            pricedColumnsAdded,
            totalLpSolves,
            totalPivots,
            mipRes.irlpRounds(),
            mipRes.branchNodesExplored(),
            maxRes
        );
        List<WorkingCapitalCycle> activeWorkingCycles = new ArrayList<>(rmp.detectedWorkingCycles.size());
        for (WorkingCapitalCycle wc : rmp.detectedWorkingCycles) {
            List<BranchKey> activeInWc = new ArrayList<>(wc.orderedBranches().size());
            Set<BranchKey> seenInWc = new HashSet<>(wc.orderedBranches().size() * 2);
            for (BranchKey bk : wc.orderedBranches()) {
                if (transBranches.getOrDefault(bk, 0.0) > activeFlowEps && seenInWc.add(bk)) {
                    activeInWc.add(bk);
                }
            }
            for (BranchKey bk : transBranches.keySet()) {
                if (transBranches.getOrDefault(bk, 0.0) > activeFlowEps
                        && !seenInWc.contains(bk)
                        && isBranchInternalToCycleClasses(graph, rmp, graph.recipeOf(bk.quotientRecipeId()), wc.classIds())) {
                    seenInWc.add(bk);
                    activeInWc.add(bk);
                }
            }
            if (!activeInWc.isEmpty()) {
                activeWorkingCycles.add(
                    new WorkingCapitalCycle(activeInWc, wc.classIds(), wc.seedLatticeByClass(), wc.amplifyingClasses())
                );
            }
        }
        Set<Long> excludedByproductsCopy = rmp.excludedByproductOutputs.isEmpty()
                ? Set.of()
                : new LinkedHashSet<>(rmp.excludedByproductOutputs);
        return new SolvedFlowResult(
            finalStatus,
            mipRes.objective(),
            transBranches,
            transHubs,
            transStock,
            transWorld,
            transAssume,
            transSurplus,
            builtFacilities,
            steadyBranches,
            steadyHubs,
            steadyWorld,
            steadyAssume,
            steadySurplus,
            steadyMachines,
            durationUnknownMachines,
            blockers,
            telemetry,
            mipRes.detail(),
            branchCatalysts,
            branchPrimaryFacilities,
            activeWorkingCycles,
            checkpoint,
            excludedByproductsCopy
        );
    }

    private record ContainerBootstrap(BranchKey branch, int containerClass) {}

    private record CausalCutBatch(
        boolean hasUnbootstrappedCycle,
        List<BranchKey> branchCuts,
        List<long[]> hubMemberCuts,
        List<BranchKey> fallbackWitnessCuts,
        List<ContainerBootstrap> containerBootstraps,
        List<ContainerBootstrap> byproductExclusions,
        List<WorkingCapitalCycle> workingCycles,
        IntOpenHashSet affectedSccClasses,
        IntOpenHashSet activelyConsumedClasses
    ) {
        static final CausalCutBatch empty = new CausalCutBatch(
            false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), new IntOpenHashSet(0), new IntOpenHashSet(0)
        );
    }

    /**
     * Checks whether {@code targetClass} has an alternative non-banned producer (excluding {@code excludedBk})
     * or seeds the best such producer into {@code rmp}. Returns {@code false} if no alternative exists.
     */
    private boolean hasOrSeedAlternativeProducerForClass(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BranchKey excludedBk,
        int targetClass,
        boolean allowSalvage,
        Set<String> extraWormholes,
        ReachabilityWitness witness,
        IntArrayList restoreSeeds
    ) {
        if (index.isWorldSource(targetClass) || index.ownedStockLattice(targetClass) > 0L) {
            return true;
        }
        QuotientGraph graph = index.graph();
        boolean[] reachable = witness.reachable();
        int[] reachRank = witness.reachRank();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        int bestRid = -1;
        int bestBi = -1;
        int bestFac = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int rid : graph.producersOfClass(targetClass)) {
            if (!index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (!allInputsHaveReachableMember(index, qr, true, reachable)) {
                continue;
            }
            List<QuotientBranch> branches = qr.branches();
            for (int bi = 0; bi < branches.size(); bi++) {
                BranchKey bk = new BranchKey(rid, bi);
                if (bk.equals(excludedBk) || rmp.causalBannedBranches.contains(bk)) {
                    continue;
                }
                if (rmp.transientBranches.contains(bk)) {
                    return true;
                }
                QuotientBranch br = branches.get(bi);
                if (index.isBranchBanned(qr, bi, br)) {
                    continue;
                }
                int facClass = selectBestFacilityClass(
                    index, qr, rid, bi, true, reachable, reachRank, minOutputReachRank(graph, qr, reachRank)
                );
                if (facClass == -2 || !allReusableCatalystsReachable(index, rid, bi, true, reachable)) {
                    continue;
                }
                double score = scoreCandidateBranch(index, qr, br, facClass, knuthVals);
                if (score < bestScore) {
                    bestScore = score;
                    bestRid = rid;
                    bestBi = bi;
                    bestFac = facClass;
                }
            }
        }
        if (bestRid >= 0) {
            BranchKey bk = new BranchKey(bestRid, bestBi);
            if (rmp.transientBranches.add(bk)) {
                QuotientRecipe qr = graph.recipeOf(bestRid);
                ArrayDeque<Integer> addedQ = new ArrayDeque<>(8);
                registerBranchIntoRmp(
                    index,
                    rmp,
                    bk,
                    qr,
                    qr.branches().get(bestBi),
                    bestFac,
                    true,
                    reachable,
                    reachRank,
                    knuthVals,
                    rmp.transientClasses,
                    rmp.transientHubs,
                    rmp.transientHubMembers,
                    addedQ
                );
                while (!addedQ.isEmpty()) {
                    restoreSeeds.add(addedQ.poll());
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Exact Tarjan SCC causal-cycle detector over the active transient MIP flow (classes + active
     * branches + unowned facility/catalyst build edges). Returns strictly feasibility-preserving
     * feedback cuts (non-witness rank-reversing branches first, or non-witness hub transfers when
     * every branch in an SCC belongs to the witness tree), mathematically guaranteeing that the
     * acyclic forward-reachability witness tree remains feasible.
     */
    private static CausalCutBatch findTransientCausalFeedbackCuts(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        MipSolveResult mipRes,
        ReachabilityWitness transWitness,
        Int2DoubleOpenHashMap transientDemandMacro
    ) {
        double[] primal = mipRes.primalUnsafe();
        QuotientGraph graph = index.graph();

        List<BranchKey> activeBranches = new ArrayList<>(64);
        var tbIt = built.transBranchCol.long2IntEntrySet().fastIterator();
        while (tbIt.hasNext()) {
            var e = tbIt.next();
            if (primal[e.getIntValue()] > activeFlowEps) {
                long k = e.getLongKey();
                activeBranches.add(new BranchKey(unpackHi(k), unpackLo(k)));
            }
        }
        if (activeBranches.isEmpty()) {
            return CausalCutBatch.empty;
        }

        IntOpenHashSet activeUnownedFacs = new IntOpenHashSet(32);
        var fbIt = built.facilityBinaryCol.int2IntEntrySet().fastIterator();
        while (fbIt.hasNext()) {
            var e = fbIt.next();
            int fc = e.getIntKey();
            if (primal[e.getIntValue()] > 0.5 && index.ownedFacilityCount(fc) == 0) {
                activeUnownedFacs.add(fc);
            }
        }

        Int2ObjectOpenHashMap<IntArrayList> activeHubMembers = new Int2ObjectOpenHashMap<>(32);
        var thIt = built.transHubTransferCol.long2IntEntrySet().fastIterator();
        while (thIt.hasNext()) {
            var e = thIt.next();
            if (primal[e.getIntValue()] > activeFlowEps) {
                long k = e.getLongKey();
                int hid = unpackHi(k);
                int mc = unpackLo(k);
                IntArrayList list = activeHubMembers.get(hid);
                if (list == null) {
                    list = new IntArrayList(4);
                    activeHubMembers.put(hid, list);
                }
                list.add(mc);
            }
        }

        // Assign dense node IDs: 0..C-1 = active classes, C..C+B-1 = active branches.
        Int2IntOpenHashMap classToNode = new Int2IntOpenHashMap(activeBranches.size() * 2 + 16);
        classToNode.defaultReturnValue(-1);
        IntArrayList nodeToClass = new IntArrayList(activeBranches.size() * 2 + 16);
        int bCount = activeBranches.size();

        // Collect directed edges (u -> v) between class nodes and branch nodes.
        IntArrayList edgeU = new IntArrayList(bCount * 5);
        IntArrayList edgeV = new IntArrayList(bCount * 5);
        int[] branchOutputClass = new int[bCount];

        // First assign class IDs so branch node indices are fixed after class count.
        for (int bi = 0; bi < bCount; bi++) {
            BranchKey bk = activeBranches.get(bi);
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                if (!classToNode.containsKey(oc)) {
                    classToNode.put(oc, nodeToClass.size());
                    nodeToClass.add(oc);
                }
            }
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rc = graph.classIdOfResource(ret.resourceId());
                if (!classToNode.containsKey(rc)) {
                    classToNode.put(rc, nodeToClass.size());
                    nodeToClass.add(rc);
                }
            }
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    int ic = hub.memberClassIdsUnsafe()[0];
                    if (!classToNode.containsKey(ic)) {
                        classToNode.put(ic, nodeToClass.size());
                        nodeToClass.add(ic);
                    }
                } else {
                    IntArrayList am = activeHubMembers.get(hub.hubId());
                    if (am != null) {
                        for (int k = 0; k < am.size(); k++) {
                            int ic = am.getInt(k);
                            if (!classToNode.containsKey(ic)) {
                                classToNode.put(ic, nodeToClass.size());
                                nodeToClass.add(ic);
                            }
                        }
                    }
                }
            }
            int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
            if (fc >= 0 && activeUnownedFacs.contains(fc) && !classToNode.containsKey(fc)) {
                classToNode.put(fc, nodeToClass.size());
                nodeToClass.add(fc);
            }
            IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
            if (cats != null) {
                for (int ci = 0; ci < cats.size(); ci++) {
                    int cc = cats.getInt(ci);
                    if (activeUnownedFacs.contains(cc) && !classToNode.containsKey(cc)) {
                        classToNode.put(cc, nodeToClass.size());
                        nodeToClass.add(cc);
                    }
                }
            }
        }

        int cCount = nodeToClass.size();
        int vCount = cCount + bCount;
        int[] outDeg = new int[vCount];
        for (int bi = 0; bi < bCount; bi++) {
            BranchKey bk = activeBranches.get(bi);
            int bNode = cCount + bi;
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            branchOutputClass[bi] = qr.outputs().isEmpty() ? -1 : qr.outputs().get(0).classId();
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                long pair = packPair(bk.quotientRecipeId(), oc);
                if (rmp.detectedContainerRemainders.contains(pair) || rmp.excludedByproductOutputs.contains(pair)) {
                    continue;
                }
                int dst = classToNode.get(oc);
                edgeU.add(bNode);
                edgeV.add(dst);
                outDeg[bNode]++;
            }
            // Include containerReturns as outgoing material edges unless already gated as a container
            // bootstrap catalyst, so zero-seed container cycles (e.g. glass_bottle <-> honey_bottle)
            // are detected by Tarjan SCC and bootstrapped via WorkingCapitalCycle!
            IntArrayList bkCatsForRet = rmp.branchCatalystFacilities.get(bk);
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rc = graph.classIdOfResource(ret.resourceId());
                long pair = packPair(bk.quotientRecipeId(), rc);
                if (rmp.detectedContainerRemainders.contains(pair) || rmp.excludedByproductOutputs.contains(pair)) {
                    continue;
                }
                if (bkCatsForRet != null && bkCatsForRet.contains(rc) && activeUnownedFacs.contains(rc)) {
                    continue;
                }
                int dst = classToNode.get(rc);
                if (dst >= 0) {
                    edgeU.add(bNode);
                    edgeV.add(dst);
                    outDeg[bNode]++;
                }
            }
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    int src = classToNode.get(hub.memberClassIdsUnsafe()[0]);
                    edgeU.add(src);
                    edgeV.add(bNode);
                    outDeg[src]++;
                } else {
                    IntArrayList am = activeHubMembers.get(hub.hubId());
                    if (am != null) {
                        for (int k = 0; k < am.size(); k++) {
                            int src = classToNode.get(am.getInt(k));
                            edgeU.add(src);
                            edgeV.add(bNode);
                            outDeg[src]++;
                        }
                    }
                }
            }
            int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
            if (fc >= 0 && activeUnownedFacs.contains(fc)) {
                int src = classToNode.get(fc);
                edgeU.add(src);
                edgeV.add(bNode);
                outDeg[src]++;
            }
            IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
            if (cats != null) {
                for (int ci = 0; ci < cats.size(); ci++) {
                    int cc = cats.getInt(ci);
                    if (activeUnownedFacs.contains(cc)) {
                        int src = classToNode.get(cc);
                        edgeU.add(src);
                        edgeV.add(bNode);
                        outDeg[src]++;
                    }
                }
            }
        }

        int[] adjStart = new int[vCount + 1];
        for (int v = 0; v < vCount; v++) {
            adjStart[v + 1] = adjStart[v] + outDeg[v];
        }
        int[] adjTo = new int[adjStart[vCount]];
        int[] adjPos = Arrays.copyOf(adjStart, vCount);
        for (int e = 0, eSz = edgeU.size(); e < eSz; e++) {
            int u = edgeU.getInt(e);
            adjTo[adjPos[u]++] = edgeV.getInt(e);
        }

        // Iterative Tarjan SCC on flat CSR.
        int[] dfn = new int[vCount];
        Arrays.fill(dfn, -1);
        int[] low = new int[vCount];
        boolean[] onStack = new boolean[vCount];
        int[] tarjanStack = new int[vCount];
        int[] dfsNode = new int[vCount];
        int[] dfsEdge = new int[vCount];
        int[] sccOf = new int[vCount];
        Arrays.fill(sccOf, -1);
        int sTop = 0;
        int nextDfn = 0;
        int sccCount = 0;
        for (int start = 0; start < vCount; start++) {
            if (dfn[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = adjStart[start];
            dfn[start] = low[start] = nextDfn++;
            tarjanStack[sTop++] = start;
            onStack[start] = true;
            while (dTop >= 0) {
                int u = dfsNode[dTop];
                int ei = dfsEdge[dTop];
                if (ei < adjStart[u + 1]) {
                    dfsEdge[dTop] = ei + 1;
                    int w = adjTo[ei];
                    if (dfn[w] < 0) {
                        dfn[w] = low[w] = nextDfn++;
                        tarjanStack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = adjStart[w];
                    } else if (onStack[w] && dfn[w] < low[u]) {
                        low[u] = dfn[w];
                    }
                } else {
                    if (low[u] == dfn[u]) {
                        int sid = sccCount++;
                        while (true) {
                            int w = tarjanStack[--sTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            if (w == u) {
                                break;
                            }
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

        int[] sccBranchCount = new int[sccCount];
        int[] sccSize = new int[sccCount];
        for (int v = 0; v < vCount; v++) {
            int s = sccOf[v];
            sccSize[s]++;
            if (v >= cCount) {
                sccBranchCount[s]++;
            }
        }

        // Fast exit: zero non-trivial causal cycles!
        boolean anyCycle = false;
        for (int s = 0; s < sccCount; s++) {
            if (sccSize[s] >= 2 && sccBranchCount[s] >= 1) {
                anyCycle = true;
                break;
            }
        }
        if (!anyCycle) {
            return CausalCutBatch.empty;
        }

        int[] twRec = transWitness.witnessRecipe();
        int[] twBranch = transWitness.witnessBranch();
        int[] wHubMem = transWitness.witnessHubMember();
        int[] reachRank = transWitness.reachRank();
        Set<CompiledRecipeKey> pinned = index.belief().pinnedRecipes();
        List<BranchKey> branchCuts = new ArrayList<>(4);
        List<long[]> hubMemberCuts = new ArrayList<>(2);
        List<BranchKey> fallbackWitnessCuts = new ArrayList<>(2);
        List<ContainerBootstrap> containerBootstraps = new ArrayList<>(4);
        List<ContainerBootstrap> byproductExclusions = new ArrayList<>(4);
        List<WorkingCapitalCycle> workingCycles = new ArrayList<>(4);
        IntOpenHashSet affectedSccClasses = new IntOpenHashSet(16);
        IntOpenHashSet activelyConsumedClasses = new IntOpenHashSet(bCount * 2 + 16);
        for (int bi = 0; bi < bCount; bi++) {
            QuotientRecipe aqr = graph.recipeOf(activeBranches.get(bi).quotientRecipeId());
            for (QuotientInputSlot slot : aqr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    activelyConsumedClasses.add(hub.memberClassIdsUnsafe()[0]);
                } else {
                    IntArrayList am = activeHubMembers.get(hub.hubId());
                    if (am != null) {
                        for (int k = 0; k < am.size(); k++) {
                            activelyConsumedClasses.add(am.getInt(k));
                        }
                    }
                }
            }
        }

        boolean anyUnbootstrappedCycle = false;
        for (int s = 0; s < sccCount; s++) {
            if (sccSize[s] < 2 || sccBranchCount[s] < 1) {
                continue;
            }
            IntOpenHashSet sccClasses = new IntOpenHashSet(sccSize[s]);
            for (int v = 0; v < cCount; v++) {
                if (sccOf[v] == s) {
                    sccClasses.add(nodeToClass.getInt(v));
                }
            }
            List<BranchKey> sccBranches = new ArrayList<>(sccBranchCount[s]);
            Set<BranchKey> sccBranchSet = new LinkedHashSet<>(sccBranchCount[s] * 2);
            boolean sccHasFacilityEdge = false;
            boolean sccHasExternalFacility = false;
            boolean sccConsumesExternalFeed = false;
            boolean sccProducesExternalOutput = false;
            Int2DoubleOpenHashMap sccNetMacro = new Int2DoubleOpenHashMap(sccClasses.size() * 2 + 4);
            for (int bi = 0; bi < bCount; bi++) {
                if (sccOf[cCount + bi] != s) {
                    continue;
                }
                BranchKey bk = activeBranches.get(bi);
                sccBranches.add(bk);
                sccBranchSet.add(bk);
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                if (fc >= 0 && activeUnownedFacs.contains(fc) && sccClasses.contains(fc)) {
                    sccHasFacilityEdge = true;
                } else if (fc >= 0 && !sccClasses.contains(fc)) {
                    sccHasExternalFacility = true;
                }
                IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
                if (cats != null) {
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        if (activeUnownedFacs.contains(cc) && sccClasses.contains(cc)) {
                            sccHasFacilityEdge = true;
                        }
                    }
                }
                int bCol = built.transBranchCol.get(packPair(bk.quotientRecipeId(), bk.branchIndex()));
                double batches = bCol >= 0 ? primal[bCol] : 0.0;
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    if (sccClasses.contains(oc)) {
                        sccNetMacro.addTo(oc, batches * index.toMacroUnits(oc, out.latticeAmount()));
                    } else {
                        sccProducesExternalOutput = true;
                    }
                }
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    int rc = graph.classIdOfResource(ret.resourceId());
                    long retLat = Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId()));
                    if (sccClasses.contains(rc)) {
                        sccNetMacro.addTo(rc, batches * index.toMacroUnits(rc, retLat));
                    } else {
                        sccProducesExternalOutput = true;
                    }
                }
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int ic = hub.memberClassIdsUnsafe()[0];
                        if (sccClasses.contains(ic)) {
                            long unitLat = hub.memberUnitAmountsUnsafe()[0];
                            sccNetMacro.addTo(ic, -batches * index.toMacroUnits(ic, (long) slot.amount() * unitLat));
                        } else {
                            sccConsumesExternalFeed = true;
                        }
                    } else {
                        IntArrayList am = activeHubMembers.get(hub.hubId());
                        boolean anyInternal = false;
                        boolean anyExternal = false;
                        if (am != null) {
                            int[] allMs = hub.memberClassIdsUnsafe();
                            long[] allUs = hub.memberUnitAmountsUnsafe();
                            for (int k = 0; k < am.size(); k++) {
                                int ic = am.getInt(k);
                                if (sccClasses.contains(ic)) {
                                    anyInternal = true;
                                    long unitLat = 1L;
                                    for (int m = 0; m < allMs.length; m++) {
                                        if (allMs[m] == ic) {
                                            unitLat = allUs[m];
                                            break;
                                        }
                                    }
                                    int hCol = built.transHubTransferCol.get(packPair(hub.hubId(), ic));
                                    double hFlow = hCol >= 0 ? primal[hCol] : batches * slot.amount();
                                    sccNetMacro.addTo(ic, -hFlow * index.toMacroUnits(ic, unitLat));
                                } else {
                                    anyExternal = true;
                                }
                            }
                        }
                        if (anyExternal || !anyInternal) {
                            sccConsumesExternalFeed = true;
                        }
                    }
                }
            }
            if (!sccHasFacilityEdge) {
                IntOpenHashSet amplifyingClasses = new IntOpenHashSet(4);
                var nIt = sccNetMacro.int2DoubleEntrySet().fastIterator();
                while (nIt.hasNext()) {
                    var ne = nIt.next();
                    if (ne.getDoubleValue() > 1e-4) {
                        amplifyingClasses.add(ne.getIntKey());
                    }
                }
                boolean anyAmplifying = !amplifyingClasses.isEmpty();
                // Legitimate Working-Capital Cycle check (self-amplifying, regenerative catalyst, or coupled chemical):
                // Must have NO internal unowned facility self-bootstrap, MUST consume at least one strictly external
                // feed (or, for non-amplifying machine-driven container loops like yellow_jar filling honey_bottle,
                // run on an external facility), MUST produce useful net output, and MUST admit a deadlock-free
                // Petri-Net firing closure from externally seedable classes!
                if ((sccConsumesExternalFeed || (sccHasExternalFacility && !anyAmplifying))
                        && (anyAmplifying || sccProducesExternalOutput)) {
                    WorkingCapitalCycle wc = tryBuildWorkingCapitalCycle(
                        index,
                        rmp,
                        transWitness,
                        sccBranches,
                        sccBranchSet,
                        sccClasses,
                        amplifyingClasses,
                        activeHubMembers
                    );
                    if (wc != null) {
                        if (isWorkingCycleAlreadyGatedAndSatisfied(
                            index, rmp, built, primal, transWitness, transientDemandMacro, wc
                        )) {
                            continue;
                        }
                        anyUnbootstrappedCycle = true;
                        workingCycles.add(wc);
                        continue;
                    }
                }
                anyUnbootstrappedCycle = true;
                // Fallback Type-3 pure conservation-neutral container remainder (only when NOT a working-capital cycle):
                // exclude the returned container output from LP credit so an acyclic upstream producer
                // builds the container before the SCC's consumer runs (never stamp a fake prerequisite
                // catalyst onto the container returner itself!).
                if (!anyAmplifying) {
                    boolean detectedContainer = false;
                    for (int bi = 0; bi < bCount; bi++) {
                        if (sccOf[cCount + bi] != s) {
                            continue;
                        }
                        BranchKey bk = activeBranches.get(bi);
                        QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                        if (qr.outputs().size() < 2) {
                            continue;
                        }
                        boolean hasExternalPrimary = false;
                        for (QuotientOutputSlot out : qr.outputs()) {
                            if (!sccClasses.contains(out.classId())) {
                                hasExternalPrimary = true;
                                break;
                            }
                        }
                        if (!hasExternalPrimary) {
                            continue;
                        }
                        int minExtOutRank = Integer.MAX_VALUE;
                        for (QuotientOutputSlot out : qr.outputs()) {
                            int oc = out.classId();
                            if (!sccClasses.contains(oc) && reachRank[oc] < minExtOutRank) {
                                minExtOutRank = reachRank[oc];
                            }
                        }
                        for (QuotientOutputSlot out : qr.outputs()) {
                            int oc = out.classId();
                            long pair = packPair(bk.quotientRecipeId(), oc);
                            if (sccClasses.contains(oc)
                                    && sccNetMacro.get(oc) <= 1e-4
                                    && !rmp.excludedByproductOutputs.contains(pair)
                                    && (twRec[oc] != bk.quotientRecipeId() || twBranch[oc] != bk.branchIndex())
                                    && reachRank[oc] < minExtOutRank) {
                                byproductExclusions.add(new ContainerBootstrap(bk, oc));
                                affectedSccClasses.addAll(sccClasses);
                                detectedContainer = true;
                            }
                        }
                    }
                    if (detectedContainer) {
                        continue;
                    }
                }
            } else {
                anyUnbootstrappedCycle = true;
            }
            BranchKey bestCut = null;
            int bestScore = Integer.MIN_VALUE;
            List<BranchKey> rankRevNonWitnessCuts = null;
            BranchKey bestWitnessFallback = null;
            int bestWitnessScore = Integer.MIN_VALUE;
            for (int bi = 0; bi < bCount; bi++) {
                if (sccOf[cCount + bi] != s) {
                    continue;
                }
                BranchKey bk = activeBranches.get(bi);
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                if (pinned.contains(br.key())) {
                    continue;
                }
                boolean isWitnessAnywhere = false;
                int minSccOutRank = Integer.MAX_VALUE;
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    if (twRec[oc] == bk.quotientRecipeId() && twBranch[oc] == bk.branchIndex()) {
                        isWitnessAnywhere = true;
                    }
                    if (sccClasses.contains(oc) && reachRank[oc] < minSccOutRank) {
                        minSccOutRank = reachRank[oc];
                    }
                }
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    int rc = graph.classIdOfResource(ret.resourceId());
                    long pair = packPair(bk.quotientRecipeId(), rc);
                    if (rmp.detectedContainerRemainders.contains(pair) || rmp.excludedByproductOutputs.contains(pair)) {
                        continue;
                    }
                    if (sccClasses.contains(rc) && reachRank[rc] < minSccOutRank) {
                        minSccOutRank = reachRank[rc];
                    }
                }
                int maxSccDepRank = -1;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int ic = hub.memberClassIdsUnsafe()[0];
                        if (sccClasses.contains(ic) && reachRank[ic] > maxSccDepRank) {
                            maxSccDepRank = reachRank[ic];
                        }
                    } else {
                        IntArrayList am = activeHubMembers.get(hub.hubId());
                        if (am != null) {
                            for (int k = 0; k < am.size(); k++) {
                                int ic = am.getInt(k);
                                if (sccClasses.contains(ic) && reachRank[ic] > maxSccDepRank) {
                                    maxSccDepRank = reachRank[ic];
                                }
                            }
                        }
                    }
                }
                boolean usesUnownedFacInScc = false;
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                if (fc >= 0 && activeUnownedFacs.contains(fc) && sccClasses.contains(fc)) {
                    usesUnownedFacInScc = true;
                    if (reachRank[fc] > maxSccDepRank) {
                        maxSccDepRank = reachRank[fc];
                    }
                }
                IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
                if (cats != null) {
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        if (activeUnownedFacs.contains(cc) && sccClasses.contains(cc)) {
                            usesUnownedFacInScc = true;
                            if (reachRank[cc] > maxSccDepRank) {
                                maxSccDepRank = reachRank[cc];
                            }
                        }
                    }
                }
                boolean isRankReversing = maxSccDepRank >= minSccOutRank && minSccOutRank < Integer.MAX_VALUE;
                boolean isGen = qr.originKind() == RecipeOriginKind.catalystOnlyGenerator
                        || qr.originKind() == RecipeOriginKind.zeroInputGenerator;
                int score = 0;
                if (isRankReversing) {
                    score += 10_000;
                }
                if (isGen && usesUnownedFacInScc) {
                    score += 3_000;
                } else if (usesUnownedFacInScc) {
                    score += 1_500;
                }
                if (!br.handCraftable()) {
                    score += 400;
                }
                if (br.evidenceTier() == RecipeEvidenceTier.tierC) {
                    score += 200;
                }
                if (!isWitnessAnywhere) {
                    if (isRankReversing) {
                        if (rankRevNonWitnessCuts == null) {
                            rankRevNonWitnessCuts = new ArrayList<>(4);
                        }
                        rankRevNonWitnessCuts.add(bk);
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestCut = bk;
                    }
                } else if (isRankReversing && score > bestWitnessScore) {
                    bestWitnessScore = score;
                    bestWitnessFallback = bk;
                }
            }
            // Batch-cut rank-reversing hub transfers closing this SCC (e.g. 11 wood types in #c:stripped_logs
            // or multiple mod plastics in #c:plastics feeding back into an upstream casing/machine recipe).
            // Removing all members m != wHubMem[hid] with reachRank[m] >= minOutRank in ONE round strictly
            // preserves witness feasibility (since reachRank[wHubMem[hid]] < minOutRank) while preventing
            // 10+ single-member peeling rounds from exhausting maxCausalCutRounds!
            boolean cutHub = false;
            IntOpenHashSet batchCutHubs = null;
            for (int bi = 0; bi < bCount; bi++) {
                if (sccOf[cCount + bi] != s) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(activeBranches.get(bi).quotientRecipeId());
                int minOutRank = minOutputReachRank(graph, qr, reachRank);
                if (minOutRank == Integer.MAX_VALUE) {
                    continue;
                }
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        continue;
                    }
                    int hid = hub.hubId();
                    int wm = wHubMem[hid];
                    if (wm < 0 || reachRank[wm] >= minOutRank) {
                        continue;
                    }
                    IntArrayList am = activeHubMembers.get(hid);
                    boolean hasActiveRankReversingInScc = false;
                    if (am != null) {
                        for (int k = 0; k < am.size(); k++) {
                            int mc = am.getInt(k);
                            if (mc != wm && sccClasses.contains(mc) && reachRank[mc] >= minOutRank) {
                                hasActiveRankReversingInScc = true;
                                break;
                            }
                        }
                    }
                    if (!hasActiveRankReversingInScc) {
                        continue;
                    }
                    if (batchCutHubs == null) {
                        batchCutHubs = new IntOpenHashSet(4);
                    }
                    if (!batchCutHubs.add(hid)) {
                        continue;
                    }
                    IntOpenHashSet rmpMems = rmp.transientHubMembers.get(hid);
                    if (rmpMems != null) {
                        var mIt = rmpMems.iterator();
                        while (mIt.hasNext()) {
                            int m = mIt.nextInt();
                            if (m != wm && reachRank[m] >= minOutRank) {
                                hubMemberCuts.add(new long[]{hid, m});
                                cutHub = true;
                            }
                        }
                    }
                    // Also ban any active SCC member of this hub in case it wasn't in rmpMems.
                    if (am != null) {
                        for (int k = 0; k < am.size(); k++) {
                            int mc = am.getInt(k);
                            if (mc != wm && sccClasses.contains(mc) && reachRank[mc] >= minOutRank) {
                                hubMemberCuts.add(new long[]{hid, mc});
                                cutHub = true;
                            }
                        }
                    }
                    affectedSccClasses.addAll(sccClasses);
                }
            }

            if (rankRevNonWitnessCuts != null && !rankRevNonWitnessCuts.isEmpty()) {
                // Batch-cut ALL non-witness rank-reversing branches closing this SCC in ONE round
                // (mathematically preserves transWitness feasibility while preventing 16-round peeling).
                branchCuts.addAll(rankRevNonWitnessCuts);
                affectedSccClasses.addAll(sccClasses);
            } else if (bestCut != null) {
                branchCuts.add(bestCut);
                affectedSccClasses.addAll(sccClasses);
            } else if (!cutHub) {
                // Every branch in this SCC is a witness branch and no rank-reversing hub edge was found ->
                // fall back to cutting any non-witness hub transfer closing the cycle, or a Tier-2 witness cut.
                for (int bi = 0; bi < bCount && !cutHub; bi++) {
                    if (sccOf[cCount + bi] != s) {
                        continue;
                    }
                    QuotientRecipe qr = graph.recipeOf(activeBranches.get(bi).quotientRecipeId());
                    for (QuotientInputSlot slot : qr.inputs()) {
                        QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                        if (hub.isSingleton()) {
                            continue;
                        }
                        int hid = hub.hubId();
                        int wm = wHubMem[hid];
                        IntArrayList am = activeHubMembers.get(hid);
                        if (am != null) {
                            for (int k = 0; k < am.size(); k++) {
                                int mc = am.getInt(k);
                                if (mc != wm && sccClasses.contains(mc)) {
                                    hubMemberCuts.add(new long[]{hid, mc});
                                    affectedSccClasses.addAll(sccClasses);
                                    cutHub = true;
                                    break;
                                }
                            }
                        }
                        if (cutHub) {
                            break;
                        }
                    }
                }
                if (!cutHub && bestWitnessFallback != null) {
                    fallbackWitnessCuts.add(bestWitnessFallback);
                    affectedSccClasses.addAll(sccClasses);
                }
                // Multi-output byproduct exclusion: when an SCC has no Tier-1 branch/hub cut and
                // contains a multi-output recipe R outputting (external primary P, internal byproduct B)
                // (e.g. soul_binder -> soul_vial, dissolution_chamber -> water -> plastic, or
                // emptying/honey_bottle -> glass_bottle), excluding B from R's LP output credit
                // breaks the causal cycle cleanly without banning R or M!
                if (!cutHub && (sccHasFacilityEdge || bestCut == null)) {
                    for (int bi = 0; bi < bCount; bi++) {
                        if (sccOf[cCount + bi] != s) {
                            continue;
                        }
                        BranchKey bk = activeBranches.get(bi);
                        QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                        int totalOuts = qr.outputs().size() + qr.containerReturns().size();
                        if (totalOuts < 2) {
                            continue;
                        }
                        boolean hasExternalOut = false;
                        for (QuotientOutputSlot out : qr.outputs()) {
                            if (!sccClasses.contains(out.classId())) {
                                hasExternalOut = true;
                                break;
                            }
                        }
                        if (!hasExternalOut) {
                            continue;
                        }
                        for (QuotientOutputSlot out : qr.outputs()) {
                            int oc = out.classId();
                            long pair = packPair(bk.quotientRecipeId(), oc);
                            if (sccClasses.contains(oc)
                                    && !rmp.excludedByproductOutputs.contains(pair)
                                    && (twRec[oc] != bk.quotientRecipeId() || twBranch[oc] != bk.branchIndex())) {
                                byproductExclusions.add(new ContainerBootstrap(bk, oc));
                                affectedSccClasses.addAll(sccClasses);
                            }
                        }
                        for (ContainerReturnSlot ret : qr.containerReturns()) {
                            int rc = graph.classIdOfResource(ret.resourceId());
                            long pair = packPair(bk.quotientRecipeId(), rc);
                            if (sccClasses.contains(rc)
                                    && !rmp.excludedByproductOutputs.contains(pair)
                                    && (twRec[rc] != bk.quotientRecipeId() || twBranch[rc] != bk.branchIndex())) {
                                byproductExclusions.add(new ContainerBootstrap(bk, rc));
                                affectedSccClasses.addAll(sccClasses);
                            }
                        }
                    }
                }
            }
        }
        return new CausalCutBatch(
            anyUnbootstrappedCycle,
            branchCuts,
            hubMemberCuts,
            fallbackWitnessCuts,
            containerBootstraps,
            byproductExclusions,
            workingCycles,
            affectedSccClasses,
            activelyConsumedClasses
        );
    }

    private static boolean isCausalCutBatchEmpty(CausalCutBatch batch) {
        return batch.branchCuts().isEmpty()
                && batch.hubMemberCuts().isEmpty()
                && batch.fallbackWitnessCuts().isEmpty()
                && batch.containerBootstraps().isEmpty()
                && batch.byproductExclusions().isEmpty()
                && batch.workingCycles().isEmpty();
    }

    private record AcyclicFallbackSolve(
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        MipSolveResult mipRes,
        @Nullable WarmStartBasis basis,
        int lpSolves,
        long pivots
    ) {}

    /**
     * Potential-function guaranteed-acyclic fallback solve.
     *
     * <p>Every branch in {@code transWitness} satisfies {@code reachRank[dep] < reachRank[out]}
     * strictly for its witnessed outputs. By constructing an RMP containing only rank-respecting
     * branches (first keeping rank-safe priced alternatives, then pure {@code transWitness}) and
     * excluding any non-witness byproduct or container return whose {@code reachRank <= maxDepRank},
     * every active edge strictly increases {@code reachRank}, making directed cycles (both material
     * and unowned-facility bootstrap cycles) mathematically impossible while guaranteeing feasibility.
     */
    private @Nullable AcyclicFallbackSolve solveGuaranteedAcyclicFallback(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace sourceRmp,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet assumedTransientClasses,
        IntOpenHashSet assumedSteadyClasses,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness,
        SolverBackend backend,
        WorkBudget budget
    ) {
        // Attempt 1: rank-monotone subspace retaining cost-optimal rank-safe alternatives from sourceRmp.
        // Attempt 2: pure transWitness DAG skeleton (100% mathematically guaranteed feasible & acyclic).
        boolean[] modes = {true, false};
        for (boolean includeRankSafeAlts : modes) {
            ActiveRmpSpace candRmp = buildPotentialMonotoneRmp(
                index,
                query,
                sourceRmp,
                transientDemandMacro,
                steadyDemandMacro,
                allowSalvage,
                extraWormholes,
                assumedTransientClasses,
                assumedSteadyClasses,
                transWitness,
                steadyWitness,
                includeRankSafeAlts
            );
            BuiltRmpProgram candBuilt = buildRmpProgram(
                index,
                query,
                candRmp,
                transientDemandMacro,
                steadyDemandMacro,
                assumedTransientClasses,
                assumedSteadyClasses,
                false
            );
            WorkBudget fbBudget = new WorkBudget(System.nanoTime(), 500_000_000L, 1_500_000_000L, 100_000L);
            MipSolveResult candLp = backend.solveLpRelaxation(candBuilt.program, null, fbBudget);
            if (!candLp.isFeasible() || computeMaxLpResidual(candBuilt.program, candLp.primalUnsafe()) > 0.1) {
                continue;
            }
            MipSolveResult candMip = backend.solveMip(
                candBuilt.program,
                candLp.basis(),
                candLp,
                Math.min(2, query.limits().maxReweightRounds()),
                Math.min(4, query.limits().maxBranchNodes()),
                fbBudget
            );
            int solves = candLp.lpSolves() + candMip.lpSolves();
            long pivs = candLp.totalPivots() + candMip.totalPivots();
            if (!candMip.isFeasible()
                    || computeMaxLpResidual(candBuilt.program, candMip.primalUnsafe()) > 0.1
                    || !allTransientTargetsCovered(candBuilt, candMip.primalUnsafe(), transientDemandMacro)) {
                continue;
            }
            CausalCutBatch check = findTransientCausalFeedbackCuts(
                index, candRmp, candBuilt, candMip, transWitness, transientDemandMacro
            );
            if (!check.hasUnbootstrappedCycle() && isCausalCutBatchEmpty(check)) {
                WarmStartBasis b = candMip.basis() != null ? candMip.basis() : candLp.basis();
                return new AcyclicFallbackSolve(candRmp, candBuilt, candMip, b, solves, pivs);
            }
        }
        return null;
    }

    private ActiveRmpSpace buildPotentialMonotoneRmp(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace sourceRmp,
        Int2DoubleOpenHashMap transientDemandMacro,
        Int2DoubleOpenHashMap steadyDemandMacro,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet assumedTransientClasses,
        IntOpenHashSet assumedSteadyClasses,
        ReachabilityWitness transWitness,
        ReachabilityWitness steadyWitness,
        boolean includeRankSafeAlts
    ) {
        ActiveRmpSpace acyclicRmp = seedActiveRmp(
            index,
            query,
            transientDemandMacro,
            steadyDemandMacro,
            allowSalvage,
            extraWormholes,
            assumedTransientClasses,
            assumedSteadyClasses,
            transWitness,
            steadyWitness,
            false,
            true
        );
        QuotientGraph graph = index.graph();
        int[] reachRank = transWitness.reachRank();
        int[] twRec = transWitness.witnessRecipe();
        int[] twBranch = transWitness.witnessBranch();
        int[] wHubMem = transWitness.witnessHubMember();

        if (includeRankSafeAlts) {
            IntArrayList extraSeeds = new IntArrayList(16);
            for (BranchKey bk : sourceRmp.transientBranches) {
                if (acyclicRmp.transientBranches.contains(bk) || sourceRmp.causalBannedBranches.contains(bk)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                int minOutRank = minOutputReachRank(graph, qr, reachRank);
                if (minOutRank == Integer.MAX_VALUE) {
                    continue;
                }
                int maxDep = computeBranchMaxDepRank(index, sourceRmp, bk, qr, reachRank, wHubMem, true);
                if (maxDep >= minOutRank) {
                    continue;
                }
                // Strictly rank-increasing branch: safe to add without violating the reachRank potential!
                acyclicRmp.transientBranches.add(bk);
                int fc = sourceRmp.branchPrimaryFacility.getOrDefault(bk, -1);
                acyclicRmp.branchPrimaryFacility.put(bk, fc);
                if (fc >= 0 && index.ownedFacilityCount(fc) == 0) {
                    acyclicRmp.unownedTransientFacilities.add(fc);
                    acyclicRmp.transientClasses.add(fc);
                    extraSeeds.add(fc);
                }
                IntArrayList cats = sourceRmp.branchCatalystFacilities.get(bk);
                if (cats != null && !cats.isEmpty()) {
                    acyclicRmp.branchCatalystFacilities.put(bk, new IntArrayList(cats));
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        if (index.ownedFacilityCount(cc) == 0) {
                            acyclicRmp.unownedTransientFacilities.add(cc);
                            acyclicRmp.transientClasses.add(cc);
                            extraSeeds.add(cc);
                        }
                    }
                }
                for (QuotientOutputSlot out : qr.outputs()) {
                    acyclicRmp.transientClasses.add(out.classId());
                }
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    acyclicRmp.transientClasses.add(graph.classIdOfResource(ret.resourceId()));
                }
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int ic = hub.memberClassIdsUnsafe()[0];
                        acyclicRmp.transientClasses.add(ic);
                        extraSeeds.add(ic);
                    } else {
                        int hid = hub.hubId();
                        acyclicRmp.transientHubs.add(hid);
                        int wm = wHubMem[hid];
                        if (wm >= 0) {
                            acyclicRmp.transientHubMembers
                                    .computeIfAbsent(hid, k -> new IntOpenHashSet(4))
                                    .add(wm);
                            acyclicRmp.transientClasses.add(wm);
                            extraSeeds.add(wm);
                        }
                    }
                }
            }
            if (!extraSeeds.isEmpty()) {
                closeWitnessSkeleton(index, acyclicRmp, extraSeeds.toIntArray(), true, transWitness);
            }
        }

        // Owned placed facilities have wRec[cid] == -1 in transWitness (not consumable inventory stock!).
        // If any such class is requested as a transient target or consumed as a material input in
        // acyclicRmp, seed a real non-banned craft producer so the acyclic fallback stays 100% feasible.
        IntOpenHashSet consumedInAcyclic = new IntOpenHashSet(transientDemandMacro.keySet());
        for (BranchKey bk : acyclicRmp.transientBranches) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    consumedInAcyclic.add(hub.memberClassIdsUnsafe()[0]);
                } else {
                    IntOpenHashSet mems = acyclicRmp.transientHubMembers.get(hub.hubId());
                    if (mems != null) {
                        consumedInAcyclic.addAll(mems);
                    }
                }
            }
        }
        IntOpenHashSet ownedFacTargetClasses = new IntOpenHashSet(4);
        IntArrayList facCraftSeeds = new IntArrayList(4);
        var conIt = consumedInAcyclic.iterator();
        while (conIt.hasNext()) {
            int cid = conIt.nextInt();
            if (twRec[cid] < 0
                    && index.ownedFacilityCount(cid) > 0
                    && index.ownedStockLattice(cid) == 0L
                    && !index.isWorldSource(cid)
                    && !assumedTransientClasses.contains(cid)) {
                ownedFacTargetClasses.add(cid);
                hasOrSeedAlternativeProducerForClass(
                    index,
                    acyclicRmp,
                    new BranchKey(-1, -1),
                    cid,
                    allowSalvage,
                    extraWormholes,
                    transWitness,
                    facCraftSeeds
                );
            }
        }
        if (!facCraftSeeds.isEmpty()) {
            closeWitnessSkeleton(index, acyclicRmp, facCraftSeeds.toIntArray(), true, transWitness);
        }

        // Enforce strict reachRank monotonicity on EVERY output and container return of EVERY branch:
        // exclude any non-witness byproduct/return whose reachRank <= maxDepRank so no back-edge can exist
        // (never exclude the seeded craft output for an owned-facility target whose reachRank was seeded artificially low).
        for (BranchKey bk : acyclicRmp.transientBranches) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            int maxDep = computeBranchMaxDepRank(index, acyclicRmp, bk, qr, reachRank, wHubMem, false);
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                boolean isWitnessOut = twRec[oc] == bk.quotientRecipeId() && twBranch[oc] == bk.branchIndex();
                if (!isWitnessOut && !ownedFacTargetClasses.contains(oc) && reachRank[oc] <= maxDep) {
                    acyclicRmp.excludedByproductOutputs.add(packPair(bk.quotientRecipeId(), oc));
                }
            }
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rc = graph.classIdOfResource(ret.resourceId());
                if (reachRank[rc] <= maxDep) {
                    acyclicRmp.excludedByproductOutputs.add(packPair(bk.quotientRecipeId(), rc));
                }
            }
        }
        return acyclicRmp;
    }

    private static int computeBranchMaxDepRank(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BranchKey bk,
        QuotientRecipe qr,
        int[] reachRank,
        int[] wHubMem,
        boolean witnessHubOnly
    ) {
        QuotientGraph graph = index.graph();
        int maxDep = -1;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int ic = hub.memberClassIdsUnsafe()[0];
                if (reachRank[ic] > maxDep) {
                    maxDep = reachRank[ic];
                }
            } else {
                int hid = hub.hubId();
                if (witnessHubOnly) {
                    int wm = wHubMem[hid];
                    if (wm < 0) {
                        return Integer.MAX_VALUE;
                    }
                    if (reachRank[wm] > maxDep) {
                        maxDep = reachRank[wm];
                    }
                } else {
                    IntOpenHashSet mems = rmp.transientHubMembers.get(hid);
                    if (mems != null) {
                        var mIt = mems.iterator();
                        while (mIt.hasNext()) {
                            int mc = mIt.nextInt();
                            if (reachRank[mc] > maxDep) {
                                maxDep = reachRank[mc];
                            }
                        }
                    }
                }
            }
        }
        int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
        if (fc >= 0 && index.ownedFacilityCount(fc) == 0 && reachRank[fc] > maxDep) {
            maxDep = reachRank[fc];
        }
        IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
        if (cats != null) {
            for (int ci = 0; ci < cats.size(); ci++) {
                int cc = cats.getInt(ci);
                if (index.ownedFacilityCount(cc) == 0 && reachRank[cc] > maxDep) {
                    maxDep = reachRank[cc];
                }
            }
        }
        return maxDep;
    }

    /**
     * Bounded forward dual relaxation from active RMP classes whose shadow price is strictly below
     * their static acyclic Knuth value (e.g. surplus catalysts or chemical byproducts). Enables exact
     * column generation to price in arbitrary-length regenerative loops in a single round.
     */
    private static @Nullable Int2DoubleOpenHashMap computeForwardRelaxedDuals(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        IntOpenHashSet activeClasses,
        Int2IntOpenHashMap classRow,
        double[] dual,
        double[] knuthVals,
        boolean transientLayer,
        boolean allowSalvage,
        Set<String> extraWormholes,
        boolean[] reachOverride
    ) {
        QuotientGraph graph = index.graph();
        Int2DoubleOpenHashMap effPi = null;
        ArrayDeque<Integer> queue = null;
        var cIt = activeClasses.iterator();
        while (cIt.hasNext()) {
            int cid = cIt.nextInt();
            int rIdx = classRow.get(cid);
            if (rIdx < 0) {
                continue;
            }
            double pi = Math.max(0.0, dual[rIdx]);
            double kv = knuthVals[cid];
            if (Double.isFinite(kv) && pi + 1e-3 < kv) {
                if (effPi == null || queue == null) {
                    effPi = new Int2DoubleOpenHashMap(64);
                    effPi.defaultReturnValue(Double.POSITIVE_INFINITY);
                    queue = new ArrayDeque<>(64);
                }
                effPi.put(cid, pi);
                queue.add(cid);
            }
        }
        if (effPi == null || queue == null) {
            return null;
        }
        int relaxations = 0;
        final int maxRelaxations = 512;
        while (!queue.isEmpty() && relaxations < maxRelaxations) {
            int u = queue.poll();
            int[] consumers = graph.directConsumersOfClass(u);
            if (consumers.length == 0 || consumers.length > 64) {
                continue;
            }
            for (int rid : consumers) {
                if (relaxations >= maxRelaxations) {
                    break;
                }
                if (!index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (qr.outputs().isEmpty() || !allInputsHaveReachableMember(index, qr, transientLayer, reachOverride)) {
                    continue;
                }
                double inCost = 0.0;
                boolean valid = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int mc = hub.memberClassIdsUnsafe()[0];
                        double unitM = index.toMacroUnits(mc, slot.amount() * hub.memberUnitAmountsUnsafe()[0]);
                        double mp = effPi.get(mc);
                        if (!Double.isFinite(mp)) {
                            int mr = classRow.get(mc);
                            mp = mr >= 0
                                    ? Math.max(0.0, dual[mr])
                                    : (index.isWorldSource(mc)
                                            ? scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile())
                                            : knuthVals[mc]);
                        }
                        if (!Double.isFinite(mp)) {
                            valid = false;
                            break;
                        }
                        inCost += unitM * mp;
                    } else {
                        double bestMem = Double.POSITIVE_INFINITY;
                        int[] ms = hub.memberClassIdsUnsafe();
                        long[] us = hub.memberUnitAmountsUnsafe();
                        for (int k = 0; k < ms.length; k++) {
                            int mc = ms[k];
                            if (!isClassReachable(index, mc, transientLayer, reachOverride)) {
                                continue;
                            }
                            double mp = effPi.get(mc);
                            if (!Double.isFinite(mp)) {
                                int mr = classRow.get(mc);
                                mp = mr >= 0
                                        ? Math.max(0.0, dual[mr])
                                        : (index.isWorldSource(mc)
                                                ? scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile())
                                                : knuthVals[mc]);
                            }
                            if (Double.isFinite(mp)) {
                                bestMem = Math.min(bestMem, index.toMacroUnits(mc, us[k]) * mp);
                            }
                        }
                        if (!Double.isFinite(bestMem)) {
                            valid = false;
                            break;
                        }
                        inCost += (double) slot.amount() * bestMem;
                    }
                }
                if (!valid) {
                    continue;
                }
                double minBranchCost = Double.POSITIVE_INFINITY;
                for (int bi = 0; bi < qr.branches().size(); bi++) {
                    QuotientBranch br = qr.branches().get(bi);
                    if (!index.isBranchBanned(qr, bi, br)) {
                        minBranchCost = Math.min(minBranchCost, computeBranchCost(index, qr, br, query.objectiveProfile(), false, computeMaxQueryPhysicalDemand(index, query)));
                    }
                }
                if (!Double.isFinite(minBranchCost)) {
                    continue;
                }
                double totalCost = inCost + minBranchCost;
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    if (classRow.containsKey(oc)) {
                        continue;
                    }
                    double outM = index.toMacroUnits(oc, out.latticeAmount());
                    if (outM <= 1e-12) {
                        continue;
                    }
                    double candPi = totalCost / outM;
                    double curPi = effPi.get(oc);
                    double bound = Double.isFinite(knuthVals[oc]) ? knuthVals[oc] : Double.POSITIVE_INFINITY;
                    if (candPi + 1e-3 < Math.min(curPi, bound)) {
                        effPi.put(oc, candPi);
                        queue.add(oc);
                        relaxations++;
                    }
                }
            }
        }
        return effPi;
    }

    /**
     * Exact Petri-Net causal firing closure for a candidate working-capital SCC.
     * Proves that every branch in {@code sccBranches} can fire causally from externally seedable
     * classes without deadlock, and computes the exact minimal working-capital seed lattice amounts
     * plus deterministic causal firing order for {@code CycleLoopStep.singleIterationTemplate()}.
     */
    private static @Nullable WorkingCapitalCycle tryBuildWorkingCapitalCycle(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        ReachabilityWitness transWitness,
        List<BranchKey> sccBranches,
        Set<BranchKey> sccBranchSet,
        IntOpenHashSet sccClasses,
        IntOpenHashSet amplifyingClasses,
        Int2ObjectOpenHashMap<IntArrayList> activeHubMembers
    ) {
        if (sccBranches.isEmpty()) {
            return null;
        }
        QuotientGraph graph = index.graph();
        int[] twRec = transWitness.witnessRecipe();
        int[] twBranch = transWitness.witnessBranch();
        boolean[] reachable = transWitness.reachable();
        int[] reachRank = transWitness.reachRank();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();

        // 1. Identify genuinely acyclic externally-seedable classes inside sccClasses.
        //    Reject sibling recipes internal to sccClasses and downstream round-trip laundering
        //    (e.g. fill_bucket(fluid) -> drain_bucket(fluid)) via strict forward witness-rank check!
        IntOpenHashSet seedable = new IntOpenHashSet(sccClasses.size());
        var scIt = sccClasses.iterator();
        while (scIt.hasNext()) {
            int cid = scIt.nextInt();
            if (index.ownedStockLattice(cid) > 0L || index.isWorldSource(cid)) {
                seedable.add(cid);
                continue;
            }
            int wr = twRec[cid];
            int wb = twBranch[cid];
            if (wr >= 0 && wb >= 0) {
                BranchKey wBk = new BranchKey(wr, wb);
                if (isAcyclicExternalSeedProducer(index, rmp, transWitness, wBk, cid, sccClasses, sccBranchSet)) {
                    seedable.add(cid);
                    continue;
                }
            }
            for (int rid : graph.producersOfClass(cid)) {
                if (!index.isRecipeEligible(rid, rmp.allowSalvage, rmp.enabledWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (!allInputsHaveReachableMember(index, qr, true, reachable)) {
                    continue;
                }
                boolean foundExt = false;
                for (int bi = 0; bi < qr.branches().size(); bi++) {
                    BranchKey cand = new BranchKey(rid, bi);
                    if (isAcyclicExternalSeedProducer(index, rmp, transWitness, cand, cid, sccClasses, sccBranchSet)) {
                        foundExt = true;
                        break;
                    }
                }
                if (foundExt) {
                    seedable.add(cid);
                    break;
                }
            }
        }
        if (seedable.isEmpty()) {
            return null;
        }

        // 2. Precompute internal inputs and outputs (in lattice units) for every branch in sccBranches.
        int m = sccBranches.size();
        @SuppressWarnings("unchecked")
        Int2LongOpenHashMap[] internalIns = new Int2LongOpenHashMap[m];
        @SuppressWarnings("unchecked")
        Int2LongOpenHashMap[] internalOuts = new Int2LongOpenHashMap[m];
        for (int i = 0; i < m; i++) {
            BranchKey bk = sccBranches.get(i);
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            Int2LongOpenHashMap inM = new Int2LongOpenHashMap(4);
            Int2LongOpenHashMap outM = new Int2LongOpenHashMap(4);
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.isSingleton()) {
                    int ic = hub.memberClassIdsUnsafe()[0];
                    if (sccClasses.contains(ic)) {
                        inM.addTo(ic, Math.multiplyExact(slot.amount(), hub.memberUnitAmountsUnsafe()[0]));
                    }
                } else {
                    IntArrayList am = activeHubMembers.get(hub.hubId());
                    if (am != null) {
                        int[] allMs = hub.memberClassIdsUnsafe();
                        long[] allUs = hub.memberUnitAmountsUnsafe();
                        for (int k = 0; k < am.size(); k++) {
                            int ic = am.getInt(k);
                            if (sccClasses.contains(ic)) {
                                long unitLat = 1L;
                                for (int idx = 0; idx < allMs.length; idx++) {
                                    if (allMs[idx] == ic) {
                                        unitLat = allUs[idx];
                                        break;
                                    }
                                }
                                inM.addTo(ic, Math.multiplyExact(slot.amount(), unitLat));
                                break;
                            }
                        }
                    }
                }
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                if (sccClasses.contains(oc)) {
                    outM.addTo(oc, out.latticeAmount());
                }
            }
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rc = graph.classIdOfResource(ret.resourceId());
                if (sccClasses.contains(rc)) {
                    outM.addTo(rc, Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId())));
                }
            }
            internalIns[i] = inM;
            internalOuts[i] = outM;
        }

        // 3. Petri-Net causal firing closure: greedily fire ready branches; when deadlocked, inject
        //    minimal externally-seedable tokens into the cheapest entry branch whose missing inputs are in seedable.
        Int2LongOpenHashMap tokens = new Int2LongOpenHashMap(sccClasses.size() * 2);
        Int2LongOpenHashMap seedNeeds = new Int2LongOpenHashMap(sccClasses.size());
        boolean[] fired = new boolean[m];
        List<BranchKey> firingOrder = new ArrayList<>(m);
        int firedCount = 0;

        for (int step = 0; step < m * 4 + 8 && firedCount < m; step++) {
            // Fire all ready unfired branches deterministically.
            boolean progress;
            do {
                progress = false;
                for (int i = 0; i < m; i++) {
                    if (fired[i]) {
                        continue;
                    }
                    boolean ready = true;
                    var it = internalIns[i].int2LongEntrySet().fastIterator();
                    while (it.hasNext()) {
                        var e = it.next();
                        if (tokens.get(e.getIntKey()) < e.getLongValue()) {
                            ready = false;
                            break;
                        }
                    }
                    if (ready) {
                        fired[i] = true;
                        firedCount++;
                        firingOrder.add(sccBranches.get(i));
                        var cIt = internalIns[i].int2LongEntrySet().fastIterator();
                        while (cIt.hasNext()) {
                            var e = cIt.next();
                            tokens.addTo(e.getIntKey(), -e.getLongValue());
                        }
                        var pIt = internalOuts[i].int2LongEntrySet().fastIterator();
                        while (pIt.hasNext()) {
                            var e = pIt.next();
                            tokens.addTo(e.getIntKey(), e.getLongValue());
                        }
                        progress = true;
                    }
                }
            } while (progress);

            if (firedCount == m) {
                break;
            }

            // Free internal token pumping: before injecting any new external seed, check if an
            // already-fired branch p can fire additional batches purely from existing tokens to
            // satisfy a missing input of some unfired branch i (e.g. 22 bone in tokens -> pump
            // bone_meal 2x to reach 9 bone_meal for bone_block with zero extra external seed!).
            boolean pumpedFree = false;
            for (int i = 0; i < m && !pumpedFree; i++) {
                if (fired[i]) {
                    continue;
                }
                var it = internalIns[i].int2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    var e = it.next();
                    int mc = e.getIntKey();
                    long miss = e.getLongValue() - tokens.get(mc);
                    if (miss <= 0L) {
                        continue;
                    }
                    for (int p = 0; p < m; p++) {
                        if (!fired[p]) {
                            continue;
                        }
                        long outPerBatch = internalOuts[p].get(mc);
                        if (outPerBatch <= 0L) {
                            continue;
                        }
                        long maxAffordable = 64L;
                        var pInIt = internalIns[p].int2LongEntrySet().fastIterator();
                        while (pInIt.hasNext()) {
                            var pe = pInIt.next();
                            long needPer = pe.getLongValue();
                            if (needPer > 0L) {
                                long avail = tokens.get(pe.getIntKey());
                                maxAffordable = Math.min(maxAffordable, avail / needPer);
                                if (maxAffordable <= 0L) {
                                    break;
                                }
                            }
                        }
                        if (maxAffordable <= 0L) {
                            continue;
                        }
                        long kFire = Math.min(maxAffordable, Math.ceilDiv(miss, outPerBatch));
                        if (kFire <= 0L) {
                            continue;
                        }
                        var pConsIt = internalIns[p].int2LongEntrySet().fastIterator();
                        while (pConsIt.hasNext()) {
                            var pe = pConsIt.next();
                            tokens.addTo(pe.getIntKey(), -Math.multiplyExact(kFire, pe.getLongValue()));
                        }
                        var pProdIt = internalOuts[p].int2LongEntrySet().fastIterator();
                        while (pProdIt.hasNext()) {
                            var pe = pProdIt.next();
                            tokens.addTo(pe.getIntKey(), Math.multiplyExact(kFire, pe.getLongValue()));
                        }
                        pumpedFree = true;
                        break;
                    }
                    if (pumpedFree) {
                        break;
                    }
                }
            }
            if (pumpedFree) {
                continue;
            }

            // Pick the best unfired branch whose missing internal inputs are ALL in seedable.
            int bestIdx = -1;
            double bestCost = Double.POSITIVE_INFINITY;
            int bestRank = Integer.MAX_VALUE;
            for (int i = 0; i < m; i++) {
                if (fired[i]) {
                    continue;
                }
                boolean allMissingSeedable = true;
                boolean anyMissing = false;
                double estCost = 0.0;
                int maxRank = 0;
                var it = internalIns[i].int2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    var e = it.next();
                    long miss = e.getLongValue() - tokens.get(e.getIntKey());
                    if (miss > 0L) {
                        anyMissing = true;
                        int mc = e.getIntKey();
                        if (!seedable.contains(mc)) {
                            allMissingSeedable = false;
                            break;
                        }
                        double kv = index.ownedStockLattice(mc) >= miss
                                ? 0.01
                                : (Double.isFinite(knuthVals[mc]) ? knuthVals[mc] : 1e5);
                        estCost += index.toMacroUnits(mc, miss) * kv;
                        if (reachRank[mc] > maxRank) {
                            maxRank = reachRank[mc];
                        }
                    }
                }
                if (allMissingSeedable && anyMissing) {
                    if (estCost < bestCost - 1e-9 || (Math.abs(estCost - bestCost) <= 1e-9 && maxRank < bestRank)) {
                        bestCost = estCost;
                        bestRank = maxRank;
                        bestIdx = i;
                    }
                }
            }
            if (bestIdx < 0) {
                // Multi-firing Petri-Net propagation: an unfired branch may need >1 batch of an
                // intermediate produced by an already-fired branch whose inputs are all seedable
                // (e.g. 9000 mB HCl = 5 batches of 2000 mB/batch HCl from seedable Cl + H).
                boolean pumpedIntermediate = false;
                for (int i = 0; i < m && !pumpedIntermediate; i++) {
                    if (fired[i]) {
                        continue;
                    }
                    var it = internalIns[i].int2LongEntrySet().fastIterator();
                    while (it.hasNext()) {
                        var e = it.next();
                        int mc = e.getIntKey();
                        long miss = e.getLongValue() - tokens.get(mc);
                        if (miss <= 0L || seedable.contains(mc)) {
                            continue;
                        }
                        for (int p = 0; p < m; p++) {
                            if (!fired[p]) {
                                continue;
                            }
                            long outPerBatch = internalOuts[p].get(mc);
                            if (outPerBatch <= 0L) {
                                continue;
                            }
                            boolean pInputsSeedable = true;
                            var pInIt = internalIns[p].int2LongEntrySet().fastIterator();
                            while (pInIt.hasNext()) {
                                var pe = pInIt.next();
                                if (!seedable.contains(pe.getIntKey()) && tokens.get(pe.getIntKey()) < pe.getLongValue()) {
                                    pInputsSeedable = false;
                                    break;
                                }
                            }
                            if (!pInputsSeedable) {
                                continue;
                            }
                            long kFire = Math.min(64L, Math.ceilDiv(miss, outPerBatch));
                            var pNeedIt = internalIns[p].int2LongEntrySet().fastIterator();
                            while (pNeedIt.hasNext()) {
                                var pe = pNeedIt.next();
                                long needTot = Math.multiplyExact(kFire, pe.getLongValue());
                                long shortfall = needTot - tokens.get(pe.getIntKey());
                                if (shortfall > 0L) {
                                    seedNeeds.addTo(pe.getIntKey(), shortfall);
                                    tokens.addTo(pe.getIntKey(), shortfall);
                                }
                            }
                            var pConsIt = internalIns[p].int2LongEntrySet().fastIterator();
                            while (pConsIt.hasNext()) {
                                var pe = pConsIt.next();
                                tokens.addTo(pe.getIntKey(), -Math.multiplyExact(kFire, pe.getLongValue()));
                            }
                            var pProdIt = internalOuts[p].int2LongEntrySet().fastIterator();
                            while (pProdIt.hasNext()) {
                                var pe = pProdIt.next();
                                tokens.addTo(pe.getIntKey(), Math.multiplyExact(kFire, pe.getLongValue()));
                            }
                            pumpedIntermediate = true;
                            break;
                        }
                        if (pumpedIntermediate) {
                            break;
                        }
                    }
                }
                if (pumpedIntermediate) {
                    continue;
                }
                // Deadlocked: an unfired branch requires an unseedable internal class -> not bootstrappable!
                return null;
            }
            var it = internalIns[bestIdx].int2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                long miss = e.getLongValue() - tokens.get(e.getIntKey());
                if (miss > 0L) {
                    seedNeeds.addTo(e.getIntKey(), miss);
                    tokens.addTo(e.getIntKey(), miss);
                }
            }
        }
        if (firedCount < m || seedNeeds.isEmpty()) {
            return null;
        }

        Map<Integer, Long> seedMap = new LinkedHashMap<>(seedNeeds.size() * 2);
        var sIt = seedNeeds.int2LongEntrySet().fastIterator();
        while (sIt.hasNext()) {
            var e = sIt.next();
            if (e.getLongValue() > 0L) {
                seedMap.put(e.getIntKey(), e.getLongValue());
            }
        }
        Set<Integer> classSet = new LinkedHashSet<>(sccClasses.size() * 2);
        var clsIt = sccClasses.iterator();
        while (clsIt.hasNext()) {
            classSet.add(clsIt.nextInt());
        }
        Set<Integer> ampSet = new LinkedHashSet<>(amplifyingClasses.size() * 2);
        var ampIt = amplifyingClasses.iterator();
        while (ampIt.hasNext()) {
            ampSet.add(ampIt.nextInt());
        }
        return new WorkingCapitalCycle(firingOrder, classSet, seedMap, ampSet);
    }

    /**
     * Returns {@code true} iff {@code qr} is internal to the cycle class set {@code cycleClasses}:
     * produces at least one class in {@code cycleClasses} AND consumes at least one class in
     * {@code cycleClasses} (via a singleton input or a hub whose active RMP members lie in {@code cycleClasses}).
     */
    private static boolean isBranchInternalToCycleClasses(
        QuotientGraph graph,
        ActiveRmpSpace rmp,
        QuotientRecipe qr,
        Set<Integer> cycleClasses
    ) {
        if (cycleClasses.isEmpty()) {
            return false;
        }
        boolean producesInCycle = false;
        for (QuotientOutputSlot out : qr.outputs()) {
            if (cycleClasses.contains(out.classId())) {
                producesInCycle = true;
                break;
            }
        }
        if (!producesInCycle) {
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                if (cycleClasses.contains(graph.classIdOfResource(ret.resourceId()))) {
                    producesInCycle = true;
                    break;
                }
            }
        }
        if (!producesInCycle) {
            return false;
        }
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                if (cycleClasses.contains(hub.memberClassIdsUnsafe()[0])) {
                    return true;
                }
            } else {
                IntOpenHashSet rmpMems = rmp.transientHubMembers.get(hub.hubId());
                if (rmpMems != null && !rmpMems.isEmpty()) {
                    boolean allInCycle = true;
                    var mIt = rmpMems.iterator();
                    while (mIt.hasNext()) {
                        if (!cycleClasses.contains(mIt.nextInt())) {
                            allInCycle = false;
                            break;
                        }
                    }
                    if (allInCycle) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Single structural predicate governing acyclic external seed producers for a working-capital
     * cycle with internal class set {@code cycleClasses} and seed class {@code seedClass}.
     *
     * <p>Prevents both sibling-recipe whack-a-mole (another recipe between the same cycle classes)
     * and downstream round-trip laundering (e.g. {@code fill_bucket(fluid) -> drain_bucket(fluid)})
     * by requiring class-disjointness from {@code cycleClasses} and strict forward witness-rank
     * precedence ({@code reachRank[dep] < reachRank[seedClass]}).
     */
    private static boolean isAcyclicExternalSeedProducer(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        ReachabilityWitness witness,
        BranchKey cand,
        int seedClass,
        Set<Integer> cycleClasses,
        @Nullable Set<BranchKey> excludedBranches
    ) {
        int rid = cand.quotientRecipeId();
        int bi = cand.branchIndex();
        if ((excludedBranches != null && excludedBranches.contains(cand))
                || rmp.causalBannedBranches.contains(cand)
                || rmp.excludedByproductOutputs.contains(packPair(rid, seedClass))) {
            return false;
        }
        QuotientGraph graph = index.graph();
        QuotientRecipe qr = graph.recipeOf(rid);
        if (bi < 0 || bi >= qr.branches().size()) {
            return false;
        }
        if (!rmp.transientBranches.contains(cand)
                && !index.isRecipeEligible(rid, rmp.allowSalvage, rmp.enabledWormholes)) {
            return false;
        }
        if (index.isBranchBanned(qr, bi, qr.branches().get(bi))) {
            return false;
        }
        // Only genuine primary/byproduct outputs (QuotientOutputSlot) can bootstrap net-new working
        // capital seeds; a ContainerReturnSlot merely returns a container that already existed inside
        // a consumed filled container (e.g. creosote_bucket -> treated_wood + returned bucket) and
        // cannot create a net-new seed out of thin air.
        boolean outputsSeed = false;
        for (QuotientOutputSlot out : qr.outputs()) {
            if (out.classId() == seedClass) {
                outputsSeed = true;
                break;
            }
        }
        if (!outputsSeed) {
            return false;
        }
        boolean[] reachable = witness.reachable();
        int[] reachRank = witness.reachRank();
        int[] twRec = witness.witnessRecipe();
        int[] twBranch = witness.witnessBranch();
        int[] wHubMem = witness.witnessHubMember();
        boolean isWitness = twRec[seedClass] == rid && twBranch[seedClass] == bi;
        int rankS = reachRank[seedClass];

        // 1. Strict input disjointness from cycleClasses & reachability/rank precedence.
        //    For multi-member hubs, reject if ANY member class is inside cycleClasses so the LP
        //    cannot launder an internal cycle class through a shared tag hub (e.g. #c:bones).
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int ic = hub.memberClassIdsUnsafe()[0];
                if (cycleClasses.contains(ic) || !reachable[ic]) {
                    return false;
                }
                if (!isWitness && rankS < Integer.MAX_VALUE && reachRank[ic] >= rankS) {
                    return false;
                }
            } else {
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (cycleClasses.contains(mc)) {
                        return false;
                    }
                }
                int wm = wHubMem[hub.hubId()];
                if (wm < 0 || !reachable[wm]) {
                    return false;
                }
                if (!isWitness && rankS < Integer.MAX_VALUE && reachRank[wm] >= rankS) {
                    return false;
                }
            }
        }

        // 2. Primary facility reachability, cycle-disjointness & strict rank precedence
        //    (works uniformly for both RMP branches and non-RMP candidate discovery).
        int fc;
        Integer rmpFac = rmp.branchPrimaryFacility.get(cand);
        if (rmpFac != null) {
            fc = rmpFac;
        } else {
            fc = selectBestFacilityClass(
                index, qr, rid, bi, true, reachable, reachRank, minOutputReachRank(graph, qr, reachRank)
            );
            if (fc == -2) {
                return false;
            }
        }
        if (fc >= 0 && index.ownedFacilityCount(fc) == 0 && index.ownedStockLattice(fc) == 0L) {
            if (cycleClasses.contains(fc) || !reachable[fc]) {
                return false;
            }
            if (!isWitness && rankS < Integer.MAX_VALUE && reachRank[fc] >= rankS) {
                return false;
            }
        }

        // 3. Reusable catalyst reachability, cycle-disjointness & strict rank precedence.
        //    Rejects catalyst-only fluid-tank draining generators whose filled tank catalyst is
        //    unreachable or downstream of seedClass (e.g. empty_evilcraft_dark_tank_of_*).
        IntArrayList rmpCats = rmp.branchCatalystFacilities.get(cand);
        if (rmpCats != null) {
            for (int ci = 0; ci < rmpCats.size(); ci++) {
                int cc = rmpCats.getInt(ci);
                if (index.ownedFacilityCount(cc) == 0 && index.ownedStockLattice(cc) == 0L) {
                    if (cycleClasses.contains(cc) || !reachable[cc]) {
                        return false;
                    }
                    if (!isWitness && rankS < Integer.MAX_VALUE && reachRank[cc] >= rankS) {
                        return false;
                    }
                }
            }
        }
        int[][] catGroups = index.reusableCatalystGroupsOf(rid, bi);
        for (int[] cg : catGroups) {
            boolean anyOk = false;
            for (int cc : cg) {
                if (index.isClassBanned(cc) || !reachable[cc]) {
                    continue;
                }
                boolean owned = index.ownedFacilityCount(cc) > 0 || index.ownedStockLattice(cc) > 0L;
                if (!owned) {
                    if (isRecipeOutputClass(graph, qr, cc) || cycleClasses.contains(cc)) {
                        continue;
                    }
                    if (!isWitness && rankS < Integer.MAX_VALUE && reachRank[cc] >= rankS) {
                        continue;
                    }
                }
                anyOk = true;
                break;
            }
            if (!anyOk) {
                return false;
            }
        }

        if (isWitness || rankS < Integer.MAX_VALUE) {
            return true;
        }
        // When seedClass is unreachable in witness (assumed/conditional preview), reject 1-hop
        // container round-trips whose singleton input is produced from a cycle class.
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (!hub.isSingleton()) {
                continue;
            }
            int ic = hub.memberClassIdsUnsafe()[0];
            if (index.ownedStockLattice(ic) > 0L || index.isWorldSource(ic)) {
                continue;
            }
            int[] prods = graph.producersOfClass(ic);
            if (prods.length == 0) {
                continue;
            }
            boolean allProdsTouchCycle = true;
            for (int prid : prods) {
                QuotientRecipe pqr = graph.recipeOf(prid);
                boolean touchesCycle = false;
                for (QuotientInputSlot pSlot : pqr.inputs()) {
                    QuotientPoolHub pHub = graph.poolHubOf(pSlot.hubId());
                    if (pHub.isSingleton() && cycleClasses.contains(pHub.memberClassIdsUnsafe()[0])) {
                        touchesCycle = true;
                        break;
                    }
                }
                if (!touchesCycle) {
                    allProdsTouchCycle = false;
                    break;
                }
            }
            if (allProdsTouchCycle) {
                return false;
            }
        }
        return true;
    }

    private static boolean isWorkingCycleAlreadyGatedAndSatisfied(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        double[] primal,
        ReachabilityWitness transWitness,
        Int2DoubleOpenHashMap transientDemandMacro,
        WorkingCapitalCycle cand
    ) {
        Set<BranchKey> candSet = new HashSet<>(cand.orderedBranches());
        WorkingCapitalCycle matchedExisting = null;
        for (WorkingCapitalCycle existing : rmp.detectedWorkingCycles) {
            if (existing.classIds().containsAll(cand.classIds())
                    || (existing.orderedBranches().size() == candSet.size()
                            && candSet.containsAll(existing.orderedBranches()))) {
                matchedExisting = existing;
                break;
            }
        }
        if (matchedExisting == null) {
            return false;
        }
        Set<Integer> cycleClasses = matchedExisting.classIds();
        if (areCycleSeedsSatisfied(
            index, rmp, built, primal, transWitness, transientDemandMacro,
            cycleClasses, candSet, cand.seedLatticeByClass(), cand.amplifyingClasses()
        )) {
            return true;
        }
        // If matchedExisting already gates a superset of cand using a different valid entry seed
        // inside cand.classIds() (e.g. matchedExisting seeded bone:1 while cand picked bone_meal:1),
        // and matchedExisting's seed is already satisfied without weakening any shared seed threshold,
        // cand is already causally bootstrapped — never stack a conflicting duplicate sub-cycle gate!
        if (!matchedExisting.seedLatticeByClass().isEmpty()
                && cand.classIds().containsAll(matchedExisting.seedLatticeByClass().keySet())) {
            boolean thresholdSafe = true;
            for (Map.Entry<Integer, Long> me : matchedExisting.seedLatticeByClass().entrySet()) {
                long candReq = cand.seedLatticeByClass().getOrDefault(me.getKey(), 0L);
                if (me.getValue() < candReq) {
                    thresholdSafe = false;
                    break;
                }
            }
            if (thresholdSafe
                    && areCycleSeedsSatisfied(
                        index, rmp, built, primal, transWitness, transientDemandMacro,
                        cycleClasses, candSet, matchedExisting.seedLatticeByClass(), matchedExisting.amplifyingClasses()
                    )) {
                return true;
            }
        }
        return false;
    }

    private static boolean areCycleSeedsSatisfied(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        double[] primal,
        ReachabilityWitness transWitness,
        Int2DoubleOpenHashMap transientDemandMacro,
        Set<Integer> cycleClasses,
        Set<BranchKey> candSet,
        Map<Integer, Long> seedLatticeByClass,
        Set<Integer> amplifyingClasses
    ) {
        QuotientGraph graph = index.graph();
        for (Map.Entry<Integer, Long> se : seedLatticeByClass.entrySet()) {
            int sc = se.getKey();
            double needMacro = index.toMacroUnits(sc, se.getValue());
            double extSup = 0.0;
            int stCol = built.transStockCol.get(sc);
            if (stCol >= 0) {
                extSup += primal[stCol];
            }
            int wCol = built.transWorldCol.get(sc);
            if (wCol >= 0) {
                extSup += primal[wCol];
            }
            int aCol = built.transAssumeColByClass.get(sc);
            if (aCol >= 0) {
                extSup += primal[aCol];
            }
            var tbIt = built.transBranchCol.long2IntEntrySet().fastIterator();
            while (tbIt.hasNext()) {
                var e = tbIt.next();
                double bVal = primal[e.getIntValue()];
                if (bVal <= activeFlowEps) {
                    continue;
                }
                BranchKey bk = new BranchKey(unpackHi(e.getLongKey()), unpackLo(e.getLongKey()));
                if (!isAcyclicExternalSeedProducer(index, rmp, transWitness, bk, sc, cycleClasses, candSet)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                for (QuotientOutputSlot out : qr.outputs()) {
                    if (out.classId() == sc) {
                        extSup += bVal * index.toMacroUnits(sc, out.latticeAmount());
                    }
                }
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    if (graph.classIdOfResource(ret.resourceId()) == sc) {
                        long retLat = Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId()));
                        extSup += bVal * index.toMacroUnits(sc, retLat);
                    }
                }
            }
            if (extSup + 1e-3 < needMacro) {
                return false;
            }
            if (!amplifyingClasses.contains(sc) && !transientDemandMacro.containsKey(sc)) {
                int surpCol = built.transSurplusCol.get(sc);
                double surp = surpCol >= 0 ? primal[surpCol] : 0.0;
                if (surp + 1e-3 < needMacro) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void registerOrUpdateWorkingCycle(ActiveRmpSpace rmp, WorkingCapitalCycle wc) {
        // Subsume any existing WorkingCapitalCycle whose classIds are a subset of wc.classIds()
        // (e.g., {bone, bone_meal} expanded to {bone, bone_meal, bone_block} once the apparent
        // seed bone_block is discovered to be looped back from bone_meal). Never merge unrelated
        // partially-overlapping cycles' seeds, since all seeds in a cycle are AND-required.
        List<Integer> subsumedIdx = null;
        for (int i = 0; i < rmp.detectedWorkingCycles.size(); i++) {
            WorkingCapitalCycle ex = rmp.detectedWorkingCycles.get(i);
            if (wc.classIds().containsAll(ex.classIds())) {
                if (subsumedIdx == null) {
                    subsumedIdx = new ArrayList<>(2);
                }
                subsumedIdx.add(i);
            }
        }
        if (subsumedIdx == null) {
            rmp.detectedWorkingCycles.add(wc);
            return;
        }
        Map<Integer, Long> mergedSeeds = new LinkedHashMap<>(wc.seedLatticeByClass());
        for (int idx : subsumedIdx) {
            WorkingCapitalCycle ex = rmp.detectedWorkingCycles.get(idx);
            if (ex.classIds().equals(wc.classIds())
                    && ex.seedLatticeByClass().keySet().equals(wc.seedLatticeByClass().keySet())) {
                for (Map.Entry<Integer, Long> se : ex.seedLatticeByClass().entrySet()) {
                    mergedSeeds.merge(se.getKey(), se.getValue(), Math::max);
                }
            }
        }
        WorkingCapitalCycle unified = new WorkingCapitalCycle(
            wc.orderedBranches(), wc.classIds(), mergedSeeds, wc.amplifyingClasses()
        );
        int keepIdx = subsumedIdx.getFirst();
        rmp.detectedWorkingCycles.set(keepIdx, unified);
        for (int k = subsumedIdx.size() - 1; k >= 1; k--) {
            rmp.detectedWorkingCycles.remove(subsumedIdx.get(k).intValue());
        }
    }

    private void ensureExternalSeedProducerInRmp(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        WorkingCapitalCycle wc,
        int seedClass,
        boolean allowSalvage,
        Set<String> extraWormholes,
        ReachabilityWitness witness,
        IntArrayList restoreSeeds
    ) {
        if (index.ownedStockLattice(seedClass) > 0L || index.isWorldSource(seedClass)) {
            return;
        }
        Set<BranchKey> cycleSet = new HashSet<>(wc.orderedBranches());
        Set<Integer> cycleClasses = wc.classIds();
        QuotientGraph graph = index.graph();
        for (BranchKey bk : rmp.transientBranches) {
            if (!isAcyclicExternalSeedProducer(index, rmp, witness, bk, seedClass, cycleClasses, cycleSet)) {
                continue;
            }
            // Only skip seeding if rmp already contains a single-output net creator of seedClass;
            // a multi-output byproduct container return (e.g. creosote_bucket -> treated_wood + bucket,
            // even when it happens to be the forward witness) may recycle an existing container with
            // zero net creation and cannot guarantee working-seed retention feasibility.
            if (graph.recipeOf(bk.quotientRecipeId()).outputs().size() == 1) {
                return;
            }
        }
        // Seed the cheapest reachable strictly-upstream acyclic net creator of seedClass into rmp
        // (preferring single-output net creators over multi-output byproduct returns).
        boolean[] reachable = witness.reachable();
        int[] reachRank = witness.reachRank();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        BranchKey bestBk = null;
        int bestFac = -2;
        boolean bestIsPrimary = false;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int rid : graph.producersOfClass(seedClass)) {
            if (!index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (!allInputsHaveReachableMember(index, qr, true, reachable)) {
                continue;
            }
            for (int bi = 0; bi < qr.branches().size(); bi++) {
                BranchKey cand = new BranchKey(rid, bi);
                if (rmp.transientBranches.contains(cand)
                        || !isAcyclicExternalSeedProducer(index, rmp, witness, cand, seedClass, cycleClasses, cycleSet)) {
                    continue;
                }
                QuotientBranch br = qr.branches().get(bi);
                if (index.isBranchBanned(qr, bi, br)) {
                    continue;
                }
                int fac = selectBestFacilityClass(
                    index, qr, rid, bi, true, reachable, reachRank, minOutputReachRank(graph, qr, reachRank)
                );
                if (fac == -2 || !allReusableCatalystsReachable(index, rid, bi, true, reachable)) {
                    continue;
                }
                if (fac >= 0 && index.ownedFacilityCount(fac) == 0 && cycleClasses.contains(fac)) {
                    continue;
                }
                boolean isPrimary = qr.outputs().size() == 1;
                double sc = scoreCandidateBranch(index, qr, br, fac, knuthVals);
                if ((isPrimary && !bestIsPrimary) || (isPrimary == bestIsPrimary && sc < bestScore)) {
                    bestIsPrimary = isPrimary;
                    bestScore = sc;
                    bestBk = cand;
                    bestFac = fac;
                }
            }
        }
        if (bestBk != null && rmp.transientBranches.add(bestBk)) {
            QuotientRecipe qr = graph.recipeOf(bestBk.quotientRecipeId());
            QuotientBranch br = qr.branches().get(bestBk.branchIndex());
            ArrayDeque<Integer> addedQ = new ArrayDeque<>(8);
            registerBranchIntoRmp(
                index,
                rmp,
                bestBk,
                qr,
                br,
                bestFac,
                true,
                reachable,
                reachRank,
                knuthVals,
                rmp.transientClasses,
                rmp.transientHubs,
                rmp.transientHubMembers,
                addedQ
            );
            while (!addedQ.isEmpty()) {
                restoreSeeds.add(addedQ.poll());
            }
        }
    }

    private static Map<Integer, Double> extractPositiveMap(Int2IntOpenHashMap colMap, double[] primal) {
        Map<Integer, Double> out = new LinkedHashMap<>();
        var it = colMap.int2IntEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            double v = primal[e.getIntValue()];
            if (v > activeFlowEps) {
                out.put(e.getIntKey(), v);
            }
        }
        return out;
    }

    private static double computeMaxLpResidual(MipProgram prog, double[] primal) {
        int m = prog.numRows();
        int n = prog.numCols();
        double[] ax = new double[m];
        int[] cs = prog.colStartUnsafe();
        int[] ri = prog.rowIdxUnsafe();
        double[] vals = prog.valuesUnsafe();
        for (int j = 0; j < n; j++) {
            double x = primal[j];
            if (x == 0.0) {
                continue;
            }
            for (int p = cs[j]; p < cs[j + 1]; p++) {
                ax[ri[p]] += vals[p] * x;
            }
        }
        double maxErr = 0.0;
        double[] rhs = prog.rhsUnsafe();
        for (int i = 0; i < m; i++) {
            maxErr = Math.max(maxErr, Math.abs(ax[i] - rhs[i]));
        }
        return maxErr;
    }

    private static double computeMaxQueryPhysicalDemand(BeliefReachabilityIndex index, ProductionQuery query) {
        double maxDem = 1.0;
        RecipeUniverse u = index.model().universe();
        QuotientGraph g = index.graph();
        for (Map.Entry<StackKey, Long> e : query.transientDemands().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            int rid = u.resourceIdOf(e.getKey());
            if (rid >= 0) {
                int cid = g.classIdOfResource(rid);
                double phys = index.toMacroUnits(cid, Math.multiplyExact(e.getValue(), g.latticeMultiplierOfResource(rid)))
                        * index.unpackScale(cid);
                if (phys > maxDem) {
                    maxDem = phys;
                }
            } else if ((double) e.getValue() > maxDem) {
                maxDem = (double) e.getValue();
            }
        }
        return maxDem;
    }

    private static double computeBranchCost(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        QuotientBranch br,
        ObjectiveProfile profile,
        boolean phaseAObjective
    ) {
        return computeBranchCost(index, qr, br, profile, phaseAObjective, 1.0);
    }

    private static double computeBranchCost(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        QuotientBranch br,
        ObjectiveProfile profile,
        boolean phaseAObjective,
        double maxQueryPhysicalDemand
    ) {
        if (phaseAObjective) {
            // Zero Big-M Phase A: normal recipes cost 0; unconfirmed wormhole recipes cost 2.0.
            return index.model().regimeOf(qr.quotientRecipeId()) == RecipeRegime.wormholeInfrastructure ? 2.0 : 0.0;
        }
        double base = switch (profile) {
            case minimalSteps -> 0.50;
            case minimalRawResources -> 0.05;
            case oneOffHandcraft -> 0.25;
            case homebound -> 0.12;
            case minimalNewMachines, balanced -> 0.15;
        };
        if (index.belief().pinnedRecipes().contains(br.key())) {
            base *= 0.1;
        } else if (index.belief().preferredRecipes().contains(br.key())) {
            base *= 0.25;
        } else if (index.belief().preferredSystems().contains(br.systemId())) {
            base *= 0.5;
        } else if (index.belief().avoidedSystems().contains(br.systemId())) {
            base *= 4.0;
        }
        String rawSys = br.systemId().toString();
        int sysColon = rawSys.indexOf(':');
        String sysNs = sysColon > 0 ? rawSys.substring(0, sysColon) : rawSys;
        if (!"minecraft".equals(sysNs)) {
            EcosystemStance ecoStance = index.ecosystemStanceOf(sysNs);
            if (ecoStance == EcosystemStance.established) {
                base *= 0.7;
            } else if (ecoStance == EcosystemStance.avoid) {
                base *= 3.5;
            }
        }
        if (br.handCraftable()) {
            base *= 0.85;
        }
        if (br.evidenceTier() == RecipeEvidenceTier.tierC) {
            // Prefer verified RecipeManager/native recipes (tierA/tierB) over JEI-scraped fallbacks,
            // and strongly penalize un-attributed machine-free tierC trade/interaction categories
            // (e.g. villager/wandering-trader) and tierC worker generators when real crafting exists.
            base += qr.originKind() == RecipeOriginKind.displayOnly ? 4.0 : 0.85;
            boolean unattributedNonHand = !br.handCraftable() && br.compatibleMachines().isEmpty();
            if (unattributedNonHand) {
                base += 4.0;
            } else
                if (qr.originKind() == RecipeOriginKind.zeroInputGenerator
                        || qr.originKind() == RecipeOriginKind.catalystOnlyGenerator) {
                            base += 2.5;
                        }
        }
        var ur = index.model().universe().recipeOf(br.universeRecipeId());
        for (var tag : ur.categoryTags()) {
            String path = tag.path();
            if ("last_resort".equalsIgnoreCase(path) || "lastResort".equalsIgnoreCase(path)) {
                base += 8.0;
            } else
                if ("discouraged".equalsIgnoreCase(path)
                        || "variantSwap".equalsIgnoreCase(path)
                        || "variant_swap".equalsIgnoreCase(path)
                        || "recycling".equalsIgnoreCase(path)
                        || "recolor".equalsIgnoreCase(path)) {
                            base += 2.5;
                        }
        }
        if (index.model().regimeOf(qr.quotientRecipeId()) == RecipeRegime.stockOnlySalvage) {
            base += 0.5;
        }
        // Scale per-batch cost with bulk-unpacking factor AND physical bulk batch size
        // (e.g. 3x/4x/7x compressed gravel->sand crushing or 4x stone smelting where om * unpackScale
        // can reach 4.78e6) so continuous LP relaxations cannot cheat via fractional batches of bulk recipes.
        double bulkScale = 1.0;
        double maxOutPhysical = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            double us = index.unpackScale(out.classId());
            if (us > bulkScale) {
                bulkScale = us;
            }
            double om = index.toMacroUnits(out.classId(), out.latticeAmount()) * us;
            if (om > maxOutPhysical) {
                maxOutPhysical = om;
            }
        }
        double maxInPhysical = 0.0;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = index.graph().poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int inCid = hub.memberClassIdsUnsafe()[0];
                double us = index.unpackScale(inCid);
                if (us > bulkScale) {
                    bulkScale = us;
                }
                double im = index.toMacroUnits(inCid, slot.amount() * hub.memberUnitAmountsUnsafe()[0]) * us;
                if (im > maxInPhysical) {
                    maxInPhysical = im;
                }
            }
        }
        double ioPhysicalBulk = Math.min(maxInPhysical, maxOutPhysical);
        if (ioPhysicalBulk >= 8.5) {
            // When a single discrete batch forces processing >= 64x base items far above the user's
            // requested demand (e.g. 3x/4x/7x compressed energizing/smelting/crushing for a 1-item query),
            // apply strong fractional-LP anti-arbitrage scaling so LP never prefers 0.0006 batches of a
            // 6561x bulk recipe over a clean 1x recipe (while genuine >=6561x queries pay zero penalty!).
            double mult = (ioPhysicalBulk >= 64.0 && ioPhysicalBulk > 4.0 * maxQueryPhysicalDemand)
                    ? 80.0
                    : 1.25;
            double penalized = Math.min(1e9, ioPhysicalBulk * mult);
            if (penalized > bulkScale) {
                bulkScale = penalized;
            }
        }
        if (bulkScale > 1.0) {
            base *= Math.min(1e9, bulkScale);
        }
        return Math.max(0.01, base);
    }

    private static double branchIoPhysicalBulk(BeliefReachabilityIndex index, QuotientRecipe qr) {
        double maxOutPhysical = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            double om = index.toMacroUnits(out.classId(), out.latticeAmount()) * index.unpackScale(out.classId());
            if (om > maxOutPhysical) {
                maxOutPhysical = om;
            }
        }
        double maxInPhysical = 0.0;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = index.graph().poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int inCid = hub.memberClassIdsUnsafe()[0];
                double im = index.toMacroUnits(inCid, slot.amount() * hub.memberUnitAmountsUnsafe()[0])
                        * index.unpackScale(inCid);
                if (im > maxInPhysical) {
                    maxInPhysical = im;
                }
            }
        }
        return Math.min(maxInPhysical, maxOutPhysical);
    }

    private static boolean allTransientTargetsCovered(
        BuiltRmpProgram built,
        double[] primal,
        Int2DoubleOpenHashMap transientDemandMacro
    ) {
        if (transientDemandMacro.isEmpty()) {
            return true;
        }
        MipProgram prog = built.program;
        int[] cs = prog.colStartUnsafe();
        int[] ri = prog.rowIdxUnsafe();
        double[] vals = prog.valuesUnsafe();
        int n = prog.numCols();
        var tIt = transientDemandMacro.int2DoubleEntrySet().fastIterator();
        while (tIt.hasNext()) {
            var e = tIt.next();
            int cid = e.getIntKey();
            double need = e.getDoubleValue();
            if (need <= 1e-9) {
                continue;
            }
            int row = built.transClassRow.get(cid);
            if (row < 0) {
                return false;
            }
            double net = 0.0;
            for (int j = 0; j < n; j++) {
                double x = primal[j];
                if (x == 0.0) {
                    continue;
                }
                for (int p = cs[j]; p < cs[j + 1]; p++) {
                    if (ri[p] == row) {
                        net += vals[p] * x;
                    }
                }
            }
            if (net < need - Math.max(1e-2, need * 1e-3)) {
                return false;
            }
        }
        return true;
    }

    private static String namespaceOfKey(StackKey key) {
        String id = key.displayId();
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "minecraft";
    }

    private static double scaleWorldCost(double baseCost, ObjectiveProfile profile) {
        return switch (profile) {
            case minimalRawResources -> baseCost * 3.0;
            case homebound -> baseCost <= 0.2 ? baseCost : baseCost * 4.5;
            case oneOffHandcraft -> baseCost * 0.85;
            case minimalSteps -> baseCost * 0.8;
            case minimalNewMachines, balanced -> baseCost;
        };
    }

    static Set<String> computeNativeEcosystemNamespaces(
        BeliefReachabilityIndex index,
        ProductionQuery query
    ) {
        Set<String> nativeNs = new HashSet<>(8);
        nativeNs.add("minecraft");
        for (StackKey tk : query.transientDemands().keySet()) {
            nativeNs.add(namespaceOfKey(tk));
        }
        for (StackKey sk : query.steadyStateRatesPerSecond().keySet()) {
            nativeNs.add(namespaceOfKey(sk));
        }
        for (StackKey fk : index.belief().ownedFacilityCounts().keySet()) {
            nativeNs.add(namespaceOfKey(fk));
        }
        for (var ns : index.belief().preferredSystems()) {
            String raw = ns.toString();
            int colon = raw.indexOf(':');
            nativeNs.add(colon > 0 ? raw.substring(0, colon) : raw);
        }
        for (Map.Entry<String, EcosystemStance> ee : index.belief().ecosystemStances().entrySet()) {
            if (ee.getValue() == EcosystemStance.established) {
                nativeNs.add(ee.getKey());
            }
        }
        return nativeNs;
    }

    /**
     * Fast zero-matrix-rebuild counterfactual probe locking unowned foreign-ecosystem facilities to 0.
     * Tries locking all non-native ecosystems first; if one foreign mod is genuinely essential (e.g.
     * an addon depending on its parent mod), greedily peels away extraneous foreign ecosystems one by one.
     */
    private static @Nullable MipSolveResult tryCounterfactualForeignTechTrim(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        MipSolveResult currentMip,
        @Nullable WarmStartBasis warmBasis,
        ReachabilityWitness transWitness,
        Int2DoubleOpenHashMap transientDemandMacro,
        SolverBackend backend,
        WorkBudget budget
    ) {
        if (!currentMip.isFeasible() || built.facilityBinaryCol.isEmpty()) {
            return null;
        }
        double[] primal = currentMip.primalUnsafe();
        Set<String> nativeNs = computeNativeEcosystemNamespaces(index, query);
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = index.model().universe();

        Map<String, Integer> foreignCountByNs = new LinkedHashMap<>(4);
        var fIt = built.facilityBinaryCol.int2IntEntrySet().fastIterator();
        while (fIt.hasNext()) {
            var e = fIt.next();
            int fc = e.getIntKey();
            int yCol = e.getIntValue();
            if (primal[yCol] <= 0.5 || index.ownedFacilityCount(fc) > 0) {
                continue;
            }
            int[] resIds = graph.classOf(fc).memberResourceIdsUnsafe();
            String ns = resIds.length > 0 ? namespaceOfKey(universe.resourceOf(resIds[0])) : "minecraft";
            if (!nativeNs.contains(ns)) {
                foreignCountByNs.merge(ns, 1, Integer::sum);
            }
        }
        if (foreignCountByNs.isEmpty()) {
            return null;
        }

        double origObj = Math.max(1.0, currentMip.objective());
        WarmStartBasis probeBasis = currentMip.basis() != null ? currentMip.basis() : warmBasis;

        // 1. Try locking ALL non-native foreign ecosystems at once.
        Set<String> allForeign = foreignCountByNs.keySet();
        MipSolveResult allClean = probeLockedEcosystems(
            index, rmp, built, allForeign, nativeNs, probeBasis, transWitness, transientDemandMacro, backend, budget
        );
        if (allClean != null) {
            double maxAcceptRatio = allForeign.size() >= 2 ? 3.5 : 1.75;
            if (allClean.objective() <= origObj * maxAcceptRatio) {
                return allClean;
            }
        }

        // 2. Greedy per-ecosystem peeling when >= 2 foreign mods are present and one is essential.
        //    Skip multi-probe peeling on very large RMPs (>450 rows) to preserve tight P95 latency.
        if (allForeign.size() < 2
                || built.program.numRows() > 450
                || budget.isSoftTimeExceeded()
                || budget.workCapHit()) {
            return null;
        }
        List<Map.Entry<String, Integer>> sortedForeign = new ArrayList<>(foreignCountByNs.entrySet());
        sortedForeign.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });

        Set<String> peeled = new LinkedHashSet<>(4);
        MipSolveResult bestPeeled = null;
        int maxTries = allForeign.size() >= 3 ? 4 : 2;
        int tries = 0;
        for (Map.Entry<String, Integer> entry : sortedForeign) {
            if (tries >= maxTries || budget.isSoftTimeExceeded() || budget.workCapHit()) {
                break;
            }
            tries++;
            String candNs = entry.getKey();
            Set<String> trial = new LinkedHashSet<>(peeled);
            trial.add(candNs);
            MipSolveResult trialRes = probeLockedEcosystems(
                index, rmp, built, trial, nativeNs,
                bestPeeled != null && bestPeeled.basis() != null ? bestPeeled.basis() : probeBasis,
                transWitness, transientDemandMacro, backend, budget
            );
            if (trialRes != null && trialRes.objective() <= origObj * 2.5) {
                peeled.add(candNs);
                bestPeeled = trialRes;
            }
        }
        return bestPeeled;
    }

    private static @Nullable MipSolveResult probeLockedEcosystems(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BuiltRmpProgram built,
        Set<String> lockedNamespaces,
        Set<String> nativeNs,
        @Nullable WarmStartBasis probeBasis,
        ReachabilityWitness transWitness,
        Int2DoubleOpenHashMap transientDemandMacro,
        SolverBackend backend,
        WorkBudget budget
    ) {
        MipProgram baseProg = built.program;
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = index.model().universe();
        double[] newUb = baseProg.upperBoundCopy();
        IntOpenHashSet lockedYCols = new IntOpenHashSet(8);
        var fIt = built.facilityBinaryCol.int2IntEntrySet().fastIterator();
        while (fIt.hasNext()) {
            var e = fIt.next();
            int fc = e.getIntKey();
            int yCol = e.getIntValue();
            if (index.ownedFacilityCount(fc) > 0) {
                continue;
            }
            int[] resIds = graph.classOf(fc).memberResourceIdsUnsafe();
            String ns = resIds.length > 0 ? namespaceOfKey(universe.resourceOf(resIds[0])) : "minecraft";
            if (!nativeNs.contains(ns) && lockedNamespaces.contains(ns)) {
                newUb[yCol] = 0.0;
                lockedYCols.add(yCol);
            }
        }
        if (lockedYCols.isEmpty()) {
            return null;
        }
        for (MipProgram.IndicatorGate gate : baseProg.indicatorGates()) {
            if (lockedYCols.contains(gate.binaryCol())) {
                for (int cc : gate.controlledColsUnsafe()) {
                    newUb[cc] = 0.0;
                }
            }
        }

        MipProgram cleanProg = MipProgram.createTrusted(
            baseProg.numRows(),
            baseProg.numCols(),
            baseProg.colStartUnsafe(),
            baseProg.rowIdxUnsafe(),
            baseProg.valuesUnsafe(),
            baseProg.rhsUnsafe(),
            baseProg.costUnsafe(),
            baseProg.lowerBoundUnsafe(),
            newUb,
            baseProg.binaryVarColsUnsafe(),
            baseProg.fixedChargeWeightsUnsafe(),
            baseProg.preferredIncumbentBinaryColsUnsafe(),
            baseProg.indicatorGates()
        );
        MipSolveResult cleanRes = backend.solveMip(cleanProg, probeBasis, null, 1, 0, budget);
        if (!cleanRes.isFeasible()) {
            return null;
        }
        double cleanResidual = computeMaxLpResidual(cleanProg, cleanRes.primalUnsafe());
        if (!Double.isFinite(cleanResidual)
                || cleanResidual > 0.1
                || !allTransientTargetsCovered(built, cleanRes.primalUnsafe(), transientDemandMacro)) {
            return null;
        }
        // Never adopt a foreign-tech trim that re-introduces a facility/causal feedback cycle!
        CausalCutBatch postCuts = findTransientCausalFeedbackCuts(
            index, rmp, built, cleanRes, transWitness, transientDemandMacro
        );
        if (postCuts.hasUnbootstrappedCycle() || !isCausalCutBatchEmpty(postCuts)) {
            return null;
        }
        return cleanRes;
    }

    /**
     * Collects factorized {@link BlockerKind#worldDomainGate} decisions when a solved plan had to
     * consume unconfirmed cross-dimension, rare MC, or chest-loot world sources.
     */
    private static List<BlockerDecision> collectUnconfirmedWorldDomainGates(
        BeliefReachabilityIndex index,
        BuiltRmpProgram built,
        double[] primal
    ) {
        if (built.transWorldCol.isEmpty()) {
            return List.of();
        }
        QuotientGraph graph = index.graph();
        RecipeUniverse universe = index.model().universe();
        WorldTruthSnapshot wt = universe.worldTruth();
        ProductionBeliefSnapshot belief = index.belief();

        Map<WorldDomainKey, List<StackKey>> gatedByDomain = new LinkedHashMap<>();
        Map<WorldDomainKey, Double> amountByDomain = new LinkedHashMap<>();
        var wIt = built.transWorldCol.int2IntEntrySet().fastIterator();
        while (wIt.hasNext()) {
            var e = wIt.next();
            double val = primal[e.getIntValue()];
            if (val <= 1e-6) {
                continue;
            }
            int cid = e.getIntKey();
            StackKey key = universe.resourceOf(graph.classOf(cid).canonicalResourceId());
            if (belief.confirmedWorldSources().contains(key)
                    || belief.isBaseSupply(key)
                    || belief.ownedStockAmount(key) > 0L) {
                continue;
            }
            MonteCarloResourceEvidence mc = wt.monteCarloEvidence().get(key);
            WorldSourceFact fact = wt.worldSources().get(key);
            boolean dimOrRare = mc != null && (mc.isDimensionGated() || mc.isRareOrLowConfidence());
            boolean highRiskFact = fact != null
                    && (fact.kind() == WorldSourceKind.chestLoot || fact.objectiveDifficulty() >= 200.0);
            if (!dimOrRare && !highRiskFact) {
                continue;
            }
            String dim = mc != null && mc.primaryDimension() != null && !mc.primaryDimension().isBlank()
                    ? mc.primaryDimension()
                    : "minecraft:overworld";
            WorldSourceKind kind = fact != null ? fact.kind() : null;
            if (Boolean.TRUE.equals(belief.resolveWorldDomainAccess(dim, kind))) {
                continue;
            }
            WorldDomainKey domKey = (mc != null && mc.isDimensionGated())
                    ? new WorldDomainKey(dim, null)
                    : new WorldDomainKey(dim, kind != null ? kind : WorldSourceKind.chestLoot);
            gatedByDomain.computeIfAbsent(domKey, k -> new ArrayList<>(4)).add(key);
            amountByDomain.merge(domKey, val, Double::sum);
        }
        if (gatedByDomain.isEmpty()) {
            return List.of();
        }
        List<BlockerDecision> out = new ArrayList<>(gatedByDomain.size());
        for (Map.Entry<WorldDomainKey, List<StackKey>> ge : gatedByDomain.entrySet()) {
            WorldDomainKey dom = ge.getKey();
            List<StackKey> items = ge.getValue();
            String lead = items.getFirst().displayId();
            String summary = items.size() == 1
                    ? "Plan relies on unconfirmed high-risk/dimension world source '" + lead
                            + "' (" + dom.encodedId() + "): confirm access or block domain"
                    : "Plan relies on " + items.size() + " unconfirmed sources in domain '"
                            + dom.encodedId() + "' (e.g. " + lead + "): confirm access or block domain";
            out.add(
                new BlockerDecision(
                    "domain:" + dom.encodedId(),
                    BlockerKind.worldDomainGate,
                    items,
                    dom.encodedId(),
                    amountByDomain.getOrDefault(dom, 1.0),
                    summary,
                    items.size()
                )
            );
        }
        return List.copyOf(out);
    }

    /**
     * Returns best facility class ID, {@code -1} if no buildable facility needed, or {@code -2} if
     * a machine is required but none of its compatible machines is reachable.
     */
    private static int selectBestFacilityClass(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        int rid,
        int bi,
        boolean transientLayer,
        boolean @Nullable [] reachOverride,
        int @Nullable [] reachRank,
        int minOutRank
    ) {
        int[] machs = index.machineClassesOf(rid, bi);
        if (machs.length == 0) {
            return -1;
        }
        // Prefer an already owned non-banned machine first.
        for (int mc : machs) {
            if (!index.isClassBanned(mc) && index.ownedFacilityCount(mc) > 0) {
                return mc;
            }
        }
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        int best = pickCausalSafeClass(
            index, index.graph(), qr, machs, transientLayer, reachOverride, reachRank, minOutRank, knuthVals
        );
        return best >= 0 ? best : -2;
    }

    private static int minOutputReachRank(QuotientGraph graph, QuotientRecipe qr, int[] reachRank) {
        int minRank = Integer.MAX_VALUE;
        for (QuotientOutputSlot out : qr.outputs()) {
            int r = reachRank[out.classId()];
            if (r < minRank) {
                minRank = r;
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            int r = reachRank[graph.classIdOfResource(ret.resourceId())];
            if (r < minRank) {
                minRank = r;
            }
        }
        return minRank;
    }

    private static boolean isPrimaryOutputClass(QuotientRecipe qr, int cid) {
        for (QuotientOutputSlot out : qr.outputs()) {
            if (out.classId() == cid) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRecipeOutputClass(QuotientGraph graph, QuotientRecipe qr, int cid) {
        for (QuotientOutputSlot out : qr.outputs()) {
            if (out.classId() == cid) {
                return true;
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            if (graph.classIdOfResource(ret.resourceId()) == cid) {
                return true;
            }
        }
        return false;
    }

    /**
     * Picks the best reachable machine/catalyst class while strictly respecting acyclic causal order:
     * <ol>
     *     <li>Already owned facility/catalyst (zero craft dependency).</li>
     *     <li>Cheapest non-self-output reachable class with {@code reachRank[c] < minOutRank}
     *         (guaranteed causally upstream of {@code qr} in the witness skeleton).</li>
     *     <li>Cheapest non-self-output reachable class (fallback for non-witness branches).</li>
     *     <li>Cheapest reachable class (last resort if every option is a self-output).</li>
     * </ol>
     */
    private static boolean allReusableCatalystsReachable(
        BeliefReachabilityIndex index,
        int rid,
        int bi,
        boolean transientLayer,
        boolean @Nullable [] reachOverride
    ) {
        int[][] catGroups = index.reusableCatalystGroupsOf(rid, bi);
        if (catGroups.length == 0) {
            return true;
        }
        QuotientGraph graph = index.graph();
        QuotientRecipe qr = graph.recipeOf(rid);
        for (int[] cg : catGroups) {
            boolean anyOk = false;
            for (int c : cg) {
                if (index.isClassBanned(c) || !isClassReachable(index, c, transientLayer, reachOverride)) {
                    continue;
                }
                // Reject self-catalytic duplication of an unowned catalyst (e.g. universal_press_duplicate
                // requiring unowned universal_press to produce universal_press): cannot bootstrap itself!
                if (transientLayer
                        && isRecipeOutputClass(graph, qr, c)
                        && index.ownedFacilityCount(c) == 0
                        && index.ownedStockLattice(c) == 0L) {
                    continue;
                }
                anyOk = true;
                break;
            }
            if (!anyOk) {
                return false;
            }
        }
        return true;
    }

    private static int pickCausalSafeClass(
        BeliefReachabilityIndex index,
        QuotientGraph graph,
        QuotientRecipe qr,
        int[] classes,
        boolean transientLayer,
        boolean @Nullable [] reachOverride,
        int @Nullable [] reachRank,
        int minOutRank,
        double[] knuthVals
    ) {
        int bestUpstream = -1;
        double bestUpstreamCost = Double.POSITIVE_INFINITY;
        int bestVanillaUpstream = -1;
        double bestVanillaUpstreamCost = Double.POSITIVE_INFINITY;
        int bestVanillaCraftable = -1;
        double bestVanillaCost = Double.POSITIVE_INFINITY;
        int bestNonSelf = -1;
        double bestNonSelfCost = Double.POSITIVE_INFINITY;
        int bestAny = -1;
        double bestAnyCost = Double.POSITIVE_INFINITY;
        for (int c : classes) {
            if (index.isClassBanned(c) || !isClassReachable(index, c, transientLayer, reachOverride)) {
                continue;
            }
            if (index.ownedFacilityCount(c) > 0) {
                return c;
            }
            double cost = Double.isFinite(knuthVals[c]) ? knuthVals[c] : 1e9;
            int[] cResIds = graph.classOf(c).memberResourceIdsUnsafe();
            StackKey repKey = cResIds.length > 0 ? index.model().universe().resourceOf(cResIds[0]) : null;
            boolean isVanillaCraftable = repKey != null
                    && "minecraft".equals(namespaceOfKey(repKey))
                    && graph.producersOfClass(c).length > 0;
            if (cost < bestAnyCost) {
                bestAnyCost = cost;
                bestAny = c;
            }
            if (!isRecipeOutputClass(graph, qr, c)) {
                if (isVanillaCraftable && cost < bestVanillaCost) {
                    bestVanillaCost = cost;
                    bestVanillaCraftable = c;
                }
                if (cost < bestNonSelfCost) {
                    bestNonSelfCost = cost;
                    bestNonSelf = c;
                }
                if (reachRank != null && reachRank[c] < minOutRank) {
                    if (cost < bestUpstreamCost) {
                        bestUpstreamCost = cost;
                        bestUpstream = c;
                    }
                    if (isVanillaCraftable && cost < bestVanillaUpstreamCost) {
                        bestVanillaUpstreamCost = cost;
                        bestVanillaUpstream = c;
                    }
                }
            }
        }
        // Only prefer a craftable vanilla station over a zero-producer modded station when the vanilla
        // station is ALSO strictly causally upstream (reachRank < minOutRank), preserving the acyclic
        // potential function on transWitness and eliminating machine self-bootstrap cycles!
        if (bestVanillaUpstream >= 0
                && (bestUpstream < 0 || graph.producersOfClass(bestUpstream).length == 0)) {
            return bestVanillaUpstream;
        }
        if (bestUpstream >= 0) {
            return bestUpstream;
        }
        if (bestVanillaCraftable >= 0) {
            return bestVanillaCraftable;
        }
        return bestNonSelf >= 0 ? bestNonSelf : bestAny;
    }

    private static double scoreCandidateBranch(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        QuotientBranch br,
        int facClass,
        double[] knuthVals
    ) {
        double score = 0.0;
        if (index.belief().pinnedRecipes().contains(br.key())) {
            score -= 1000.0;
        } else if (index.belief().preferredRecipes().contains(br.key())) {
            score -= 200.0;
        }
        if (br.handCraftable()) {
            score -= 20.0;
        } else if (facClass >= 0 && index.ownedFacilityCount(facClass) > 0) {
            score -= 15.0;
        } else if (facClass >= 0) {
            score += 30.0 + (Double.isFinite(knuthVals[facClass]) ? Math.min(500.0, knuthVals[facClass]) : 500.0);
        }
        if (index.belief().preferredSystems().contains(br.systemId())) {
            score -= 10.0;
        } else if (index.belief().avoidedSystems().contains(br.systemId())) {
            score += 80.0;
        }
        if (br.evidenceTier() == RecipeEvidenceTier.tierC) {
            score += 25.0;
            if (!br.handCraftable() && facClass < 0) {
                score += 250.0;
            } else
                if (qr.originKind() == RecipeOriginKind.zeroInputGenerator
                        || qr.originKind() == RecipeOriginKind.catalystOnlyGenerator) {
                            score += 120.0;
                        }
        }
        var scUr = index.model().universe().recipeOf(br.universeRecipeId());
        for (var tag : scUr.categoryTags()) {
            String path = tag.path();
            if ("last_resort".equalsIgnoreCase(path) || "lastResort".equalsIgnoreCase(path)) {
                score += 150.0;
            } else
                if ("discouraged".equalsIgnoreCase(path)
                        || "variantSwap".equalsIgnoreCase(path)
                        || "variant_swap".equalsIgnoreCase(path)
                        || "recycling".equalsIgnoreCase(path)
                        || "recolor".equalsIgnoreCase(path)) {
                            score += 60.0;
                        }
        }
        // Add approximate input Knuth cost per unit output.
        double inVal = 0.0;
        QuotientGraph graph = index.graph();
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            double minMem = Double.POSITIVE_INFINITY;
            int[] ms = hub.memberClassIdsUnsafe();
            long[] us = hub.memberUnitAmountsUnsafe();
            int checkLim = Math.min(ms.length, 12);
            for (int k = 0; k < checkLim; k++) {
                int mc = ms[k];
                double v = index.ownedStockLattice(mc) > 0L
                        ? 0.01
                        : (Double.isFinite(knuthVals[mc]) ? knuthVals[mc] : 1e6);
                minMem = Math.min(minMem, v * index.toMacroUnits(mc, us[k]));
            }
            inVal += (double) slot.amount() * (Double.isFinite(minMem) ? minMem : 1e6);
        }
        score += Math.min(10_000.0, inVal);
        // Strongly prefer normal 1x recipes over 2x/3x/4x/7x compressed bulk recipes when seeding the
        // initial RMP skeleton so 1x producers are never crowded out by bulk recipes.
        double maxOutPhys = 0.0;
        for (QuotientOutputSlot out : qr.outputs()) {
            double om = index.toMacroUnits(out.classId(), out.latticeAmount()) * index.unpackScale(out.classId());
            if (om > maxOutPhys) {
                maxOutPhys = om;
            }
        }
        double maxInPhys = 0.0;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                int inCid = hub.memberClassIdsUnsafe()[0];
                double im = index.toMacroUnits(inCid, slot.amount() * hub.memberUnitAmountsUnsafe()[0])
                        * index.unpackScale(inCid);
                if (im > maxInPhys) {
                    maxInPhys = im;
                }
            }
        }
        double ioPhys = Math.min(maxInPhys, maxOutPhys);
        if (ioPhys >= 8.5) {
            score += 600.0 * Math.log10(ioPhys);
        }
        return score;
    }

    private static boolean isPinnedOrStockSalvage(BeliefReachabilityIndex index, ScoredBranch sb) {
        QuotientRecipe qr = index.graph().recipeOf(sb.rid);
        var key = qr.branches().get(sb.bi).key();
        return index.belief().pinnedRecipes().contains(key)
                || index.belief().preferredRecipes().contains(key)
                || index.model().regimeOf(sb.rid) == RecipeRegime.stockOnlySalvage;
    }

    private static boolean allInputsHaveReachableMember(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        boolean transientLayer,
        boolean @Nullable [] reachOverride
    ) {
        QuotientGraph graph = index.graph();
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            boolean any = false;
            for (int mc : hub.memberClassIdsUnsafe()) {
                if (isClassReachable(index, mc, transientLayer, reachOverride)) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                return false;
            }
        }
        return true;
    }

    private static boolean isClassReachable(
        BeliefReachabilityIndex index,
        int classId,
        boolean transientLayer,
        boolean @Nullable [] reachOverride
    ) {
        if (reachOverride != null) {
            return reachOverride[classId];
        }
        return transientLayer ? index.isTransientReachable(classId) : index.isSteadyReachable(classId);
    }

    private static SolvedFlowResult.Status mapSolveStatus(MipSolveResult.Status status, boolean hasAssumptions) {
        return switch (status) {
            case optimal -> hasAssumptions
                    ? SolvedFlowResult.Status.optimalWithAssumptions
                    : SolvedFlowResult.Status.optimal;
            case feasibleHeuristic -> SolvedFlowResult.Status.feasibleHeuristic;
            case infeasible, unbounded -> SolvedFlowResult.Status.infeasible;
            case budgetExceeded -> SolvedFlowResult.Status.budgetExceeded;
            case numericalError -> SolvedFlowResult.Status.numericalError;
        };
    }

    private static SolvedFlowResult failedResult(
        SolvedFlowResult.Status status,
        List<BlockerDecision> blockers,
        String backendId,
        long tTotalStart,
        long reachMicros,
        String detail
    ) {
        long totalMicros = (System.nanoTime() - tTotalStart) / 1_000L;
        SolveTelemetry tel = new SolveTelemetry(
            backendId,
            totalMicros,
            reachMicros,
            0L,
            0L,
            0L,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            Double.NaN
        );
        return new SolvedFlowResult(
            status,
            Double.NaN,
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Set.of(),
            blockers,
            tel,
            detail
        );
    }

    public static String formatTelemetrySummary(SolveTelemetry t) {
        return String.format(
            Locale.ROOT,
            "backend=%s total=%.1fms (reach=%.1f, phaseA=%.1f, price=%.1f, mip=%.1f) rmp=%dx%d(bin=%d) price=%d(+%d) lp=%d piv=%d irlp=%d bb=%d res=%.2e",
            t.backendId(),
            t.totalMicros() / 1_000.0,
            t.reachabilityMicros() / 1_000.0,
            t.phaseAMicros() / 1_000.0,
            t.pricingMicros() / 1_000.0,
            t.phaseBMipMicros() / 1_000.0,
            t.rmpRows(),
            t.rmpCols(),
            t.rmpBinaryVars(),
            t.pricingRounds(),
            t.pricedColumnsAdded(),
            t.totalLpSolves(),
            t.totalSimplexPivots(),
            t.irlpRounds(),
            t.branchNodesExplored(),
            t.maxLpConservationResidual()
        );
    }
}
