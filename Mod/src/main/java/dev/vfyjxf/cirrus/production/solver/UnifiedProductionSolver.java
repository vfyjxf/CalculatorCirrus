package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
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
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.MinimalUnreachableScc;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.ReachabilityWitness;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex.UnreachableBoundary;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.BranchKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.HubTransferKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
    private static final double activeFlowEps = 1e-6;
    private static final double phaseAAssumeEps = 1e-9;
    private static final double stockConsumptionCost = 1e-3;
    private static final double surplusSlackCost = 1e-4;
    private static final double steadyByproductSlackCost = 5e-3;
    private static final double defaultSteadyDurationSec = 1.0;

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
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, allowSalvage);
        return solve(index, query, backend);
    }

    public SolvedFlowResult solve(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        SolverBackend backend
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
        List<ComponentStackKey> unknownTargets = new ArrayList<>();

        for (Map.Entry<ComponentStackKey, Long> e : query.transientDemands().entrySet()) {
            int resId = universe.resourceIdOf(e.getKey());
            if (resId < 0) {
                unknownTargets.add(e.getKey());
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            long lattice = Math.multiplyExact(e.getValue(), graph.latticeMultiplierOfResource(resId));
            transientDemandMacro.addTo(cid, index.toMacroUnits(cid, lattice));
        }
        for (Map.Entry<ComponentStackKey, Double> e : query.steadyStateRatesPerSecond().entrySet()) {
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
            for (ComponentStackKey uk : unknownTargets) {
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

        IntOpenHashSet assumedTransientClasses = new IntOpenHashSet();
        IntOpenHashSet assumedSteadyClasses = new IntOpenHashSet();
        Set<String> phaseAEnabledWormholes = new LinkedHashSet<>();
        List<BlockerDecision> blockerDecisions = new ArrayList<>();
        int totalLpSolves = 0;
        int totalPivots = 0;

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
        ReachabilityWitness transWitness = !query.hasTransient()
                ? index.transientWitness()
                : (phaseAEnabledWormholes.isEmpty() && assumedTransientClasses.isEmpty()
                        ? index.transientWitness()
                        : computeReachabilityWithAssumptions(
                            index, true, allowSalvage, phaseAEnabledWormholes, assumedTransientClasses
                        ));
        ReachabilityWitness steadyWitness = !query.hasSteadyState()
                ? transWitness
                : (phaseAEnabledWormholes.isEmpty() && assumedSteadyClasses.isEmpty()
                        ? index.steadyWitness()
                        : computeReachabilityWithAssumptions(
                            index, false, false, phaseAEnabledWormholes, assumedSteadyClasses
                        ));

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
            true
        );

        // 5. Phase B Column Pricing Loop (exact LP dual shadow-price pricing).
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

        WarmStartBasis lastBasis = null;
        MipSolveResult lpRes = backend.solveLpRelaxation(built.program, null, budget);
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

        int maxPricingRounds = query.limits().maxPricingRounds();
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
                if (relGain < pricingConvergenceRelTol) {
                    break;
                }
            }
        }
        long pricingMicros = (System.nanoTime() - tPricing) / 1_000L;

        // 6. Final Phase B MIP solve (IRLP + light B&B with exact indicator-constraint semantics:
        // y_f = 0 directly clamps controlled recipe columns to 0; y_f = 1 releases the sum(x_r) <= U_f
        // relaxation cap so an underestimated U_f can never cause false MIP infeasibility).
        long tMip = System.nanoTime();
        MipSolveResult mipRes = backend.solveMip(
            built.program,
            lastBasis,
            query.limits().maxReweightRounds(),
            query.limits().maxBranchNodes(),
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

        // 7. Decode primal solution and verify exact LP conservation residuals.
        return decodeSolution(
            index,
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
            totalPivots
        );
    }

    private record PhaseAResult(
        boolean feasible,
        IntOpenHashSet assumedTransientClasses,
        IntOpenHashSet assumedSteadyClasses,
        Set<String> enabledWormholeIds,
        List<BlockerDecision> blockers,
        int lpSolves,
        int pivots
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
        // Direct 1-2 hop disassembly descendants of the targets (e.g. target -> shard -> target):
        // never let circular disassembly shards short-circuit Phase A waves ahead of real craft trees!
        IntOpenHashSet targetDisassemblyProducts = collectTargetDisassemblyProducts(
            index, transientTargetClasses, steadyTargetClasses
        );

        // Iteratively collect minimal unreachable source SCCs (up to 3 waves) so deep craft trees
        // like atm_star uncover true leaf blockers rather than falling back to the target itself.
        ReachabilityWitness transWitness = index.transientWitness();
        ReachabilityWitness steadyWitness = query.hasSteadyState() ? index.steadyWitness() : transWitness;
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
                    for (MinimalUnreachableScc scc : b.minimalSourceSccs()) {
                        for (int mc : scc.memberClasses()) {
                            if (index.isClassBanned(mc) || targetDisassemblyProducts.contains(mc)) {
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
                    for (MinimalUnreachableScc scc : b.minimalSourceSccs()) {
                        for (int mc : scc.memberClasses()) {
                            if (index.isClassBanned(mc) || targetDisassemblyProducts.contains(mc)) {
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
                transWitness = computeReachabilityWithAssumptions(
                    index, true, allowSalvage, candWormholes, candTransAssume
                );
            }
            if (query.hasSteadyState()) {
                steadyWitness = computeReachabilityWithAssumptions(
                    index, false, false, candWormholes, candSteadyAssume
                );
            }
        }

        // In coupled bootstrap + steady mode, any steady-state assumption must also be available to the
        // transient factory-building layer (since new steady machines may depend on the same world source).
        if (query.hasTransient() && query.hasSteadyState()) {
            candTransAssume.addAll(candSteadyAssume);
            transWitness = computeReachabilityWithAssumptions(
                index, true, allowSalvage, candWormholes, candTransAssume
            );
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
                transWitness = computeReachabilityWithAssumptions(
                    index, true, allowSalvage, candWormholes, candTransAssume
                );
            }
            if (query.hasSteadyState()) {
                steadyWitness = computeReachabilityWithAssumptions(
                    index, false, false, candWormholes, candSteadyAssume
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
        MipSolveResult res = backend.solveLpRelaxation(phaseAProg.program, null, budget);
        IntOpenHashSet selectedTrans = new IntOpenHashSet();
        IntOpenHashSet selectedSteady = new IntOpenHashSet();
        Set<String> selectedWormholes = new LinkedHashSet<>();
        List<BlockerDecision> blockers = new ArrayList<>();
        Set<Integer> emittedSccReps = new LinkedHashSet<>();

        if (res.isFeasible()) {
            double[] primal = res.primalUnsafe();
            for (Map.Entry<Integer, Integer> e : phaseAProg.transAssumeColByClass.entrySet()) {
                double val = primal[e.getValue()];
                if (val > phaseAAssumeEps) {
                    int cid = e.getKey();
                    selectedTrans.add(cid);
                    emitBlockerForClass(cid, val, sccByRepClass, graph, universe, emittedSccReps, blockers);
                }
            }
            for (Map.Entry<Integer, Integer> e : phaseAProg.steadyAssumeColByClass.entrySet()) {
                double val = primal[e.getValue()];
                if (val > phaseAAssumeEps) {
                    int cid = e.getKey();
                    selectedSteady.add(cid);
                    emitBlockerForClass(cid, val, sccByRepClass, graph, universe, emittedSccReps, blockers);
                }
            }
            // Check which candidate wormhole recipes were actually used in Phase A.
            for (Map.Entry<BranchKey, Integer> e : phaseAProg.transBranchCol.entrySet()) {
                if (primal[e.getValue()] > phaseAAssumeEps) {
                    int rid = e.getKey().quotientRecipeId();
                    if (index.model().regimeOf(rid) == RecipeRegime.wormholeInfrastructure) {
                        for (String whId : index.wormholeIdsOfRecipe(rid)) {
                            if (candWormholes.contains(whId) && selectedWormholes.add(whId)) {
                                blockers.add(
                                    new BlockerDecision(
                                        "wormhole:" + whId,
                                        BlockerKind.wormholeGate,
                                        List.of(),
                                        whId,
                                        primal[e.getValue()],
                                        "Enable wormhole infrastructure system '" + whId + "' to unlock production"
                                    )
                                );
                            }
                        }
                    }
                }
            }
            for (Map.Entry<BranchKey, Integer> e : phaseAProg.steadyBranchCol.entrySet()) {
                if (primal[e.getValue()] > phaseAAssumeEps) {
                    int rid = e.getKey().quotientRecipeId();
                    if (index.model().regimeOf(rid) == RecipeRegime.wormholeInfrastructure) {
                        for (String whId : index.wormholeIdsOfRecipe(rid)) {
                            if (candWormholes.contains(whId) && selectedWormholes.add(whId)) {
                                blockers.add(
                                    new BlockerDecision(
                                        "wormhole:" + whId,
                                        BlockerKind.wormholeGate,
                                        List.of(),
                                        whId,
                                        primal[e.getValue()],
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
                    selectedTrans, selectedWormholes, sccByRepClass, emittedSccReps, blockers
                );
            }
            if (query.hasSteadyState() && steadyTargetClasses.length > 0) {
                collectWitnessLeafAssumptions(
                    index, steadyTargetClasses, steadyWitness, candSteadyAssume, candWormholes,
                    selectedSteady, selectedWormholes, sccByRepClass, emittedSccReps, blockers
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
                        selectedTrans, selectedWormholes, sccByRepClass, emittedSccReps, blockers
                    );
                }
            }
        }

        // Mathematical closure guarantee: verify that EVERY target is genuinely reachable under
        // (selectedWormholes, selectedTrans/selectedSteady) without relying on LP relaxation values
        // that may be numerically attenuated across multi-hop facility chains. If any target is still
        // unreachable, walk the exact Phase A acyclic witness tree to collect the exact leaf blockers!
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
                    emittedSccReps,
                    blockers
                );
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
                    emittedSccReps,
                    blockers
                );
            }
        }

        return new PhaseAResult(
            true,
            selectedTrans,
            selectedSteady,
            selectedWormholes,
            blockers,
            res.lpSolves(),
            res.totalPivots()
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
                    emitBlockerForClass(cid, 1.0, sccByRepClass, graph, universe, emittedSccReps, blockers);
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
        QuotientGraph graph,
        RecipeUniverse universe,
        Set<Integer> emittedReps,
        List<BlockerDecision> blockers
    ) {
        MinimalUnreachableScc scc = sccByRepClass.get(cid);
        int rep = scc != null ? scc.memberClasses()[0] : cid;
        if (!emittedReps.add(rep)) {
            return;
        }
        List<ComponentStackKey> keys = new ArrayList<>();
        if (scc != null) {
            for (int mc : scc.memberClasses()) {
                keys.add(universe.resourceOf(graph.classOf(mc).canonicalResourceId()));
                if (keys.size() >= 6) {
                    break;
                }
            }
        } else {
            keys.add(universe.resourceOf(graph.classOf(cid).canonicalResourceId()));
        }
        BlockerKind kind = (scc != null && scc.facilityOnly())
                ? BlockerKind.unownedFacilityChain
                : BlockerKind.unreachableSourceScc;
        String label = keys.getFirst().displayId();
        String summary = scc != null && scc.memberClasses().length > 1
                ? "Unreachable source cycle (" + scc.memberClasses().length + " items, e.g. " + label
                        + "): mark one as world source or owned stock"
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
        return descendants;
    }

    private ReachabilityWitness computeReachabilityWithAssumptions(
        BeliefReachabilityIndex index,
        boolean includeStock,
        boolean allowSalvage,
        Set<String> extraWormholes,
        IntOpenHashSet extraAssumedSeeds
    ) {
        return index.computeForwardReachability(
            includeStock,
            allowSalvage,
            extraWormholes,
            extraAssumedSeeds.isEmpty() ? null : extraAssumedSeeds
        );
    }

    private static final class ActiveRmpSpace {
        final IntOpenHashSet transientClasses = new IntOpenHashSet(128);
        final IntOpenHashSet transientHubs = new IntOpenHashSet(64);
        final Map<Integer, IntOpenHashSet> transientHubMembers = new HashMap<>(64);
        final LinkedHashSet<BranchKey> transientBranches = new LinkedHashSet<>(256);

        final IntOpenHashSet steadyClasses = new IntOpenHashSet(64);
        final IntOpenHashSet steadyHubs = new IntOpenHashSet(32);
        final Map<Integer, IntOpenHashSet> steadyHubMembers = new HashMap<>(32);
        final LinkedHashSet<BranchKey> steadyBranches = new LinkedHashSet<>(128);

        /** Required facility class per branch (-1 if hand-craftable or owned/no buildable item). */
        final Map<BranchKey, Integer> branchPrimaryFacility = new HashMap<>(256);
        final Map<BranchKey, IntArrayList> branchCatalystFacilities = new HashMap<>(64);
        final IntOpenHashSet unownedTransientFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet steadyMachineFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet witnessSkeletonFacilities = new IntOpenHashSet(32);
        final IntOpenHashSet activeBreederSccs = new IntOpenHashSet(8);
        final Int2DoubleOpenHashMap facilityCapFloor = new Int2DoubleOpenHashMap(32);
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
        ActiveRmpSpace rmp = new ActiveRmpSpace();
        if (query.hasSteadyState()) {
            int[] steadySeeds = steadyDemandMacro.keySet().toIntArray();
            closeWitnessSkeleton(index, rmp, steadySeeds, false, steadyWitness);
            rmp.witnessSkeletonFacilities.addAll(rmp.steadyMachineFacilities);
            if (includeLocalAlternatives) {
                seedWitnessClosedAlternatives(index, rmp, false, false, extraWormholes, steadyWitness);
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
                seedWitnessClosedAlternatives(index, rmp, true, allowSalvage, extraWormholes, transWitness);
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
        Map<Integer, IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        int[] wRec = witness.witnessRecipe();
        int[] wBranch = witness.witnessBranch();
        int[] wFac = witness.witnessFacility();
        int[] wHubMem = witness.witnessHubMember();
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
            if (!activeBranches.add(bk)) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            QuotientBranch br = qr.branches().get(bi);
            // Always resolve the canonical cheapest reachable machine (owned first, else lowest Knuth
            // value) so every recipe sharing a machine pool consolidates onto ONE cheapest workstation
            // instead of accumulating multiple modded furnace/crafting-table variants from BFS order.
            int bestFac = selectBestFacilityClass(index, br, transientLayer, reachable);
            int facClass = bestFac >= -1 ? bestFac : wFac[cid];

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
            List<int[]> catGroups = index.reusableCatalystGroupsOf(br);
            if (!catGroups.isEmpty()) {
                IntArrayList chosenCats = new IntArrayList(catGroups.size());
                for (int[] cg : catGroups) {
                    int chosen = pickCheapestReachableClass(index, cg, transientLayer, reachable, knuthVals);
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
        ReachabilityWitness witness
    ) {
        QuotientGraph graph = index.graph();
        double[] knuthVals = index.model().creationValues().latticeUnitValueByClass();
        boolean[] reachable = witness.reachable();

        IntOpenHashSet activeClasses = transientLayer ? rmp.transientClasses : rmp.steadyClasses;
        IntOpenHashSet activeHubs = transientLayer ? rmp.transientHubs : rmp.steadyHubs;
        Map<Integer, IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        int[] skeletonSnapshot = activeClasses.toIntArray();
        IntArrayList newDepsToClose = new IntArrayList(64);
        int altsAdded = 0;

        boolean largeSkeleton = skeletonSnapshot.length > 200;
        int altCap = largeSkeleton ? 24 : maxTotalLocalAltBranches;
        for (int cid : skeletonSnapshot) {
            if (altsAdded >= altCap) {
                break;
            }
            List<ScoredBranch> candidates = new ArrayList<>(6);
            for (int rid : graph.producersOfClass(cid)) {
                if (!index.isRecipeEligible(rid, allowSalvage, extraWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (!allInputsHaveReachableMember(index, qr, transientLayer, reachable)) {
                    continue;
                }
                List<QuotientBranch> branches = qr.branches();
                for (int bi = 0; bi < branches.size(); bi++) {
                    if (activeBranches.contains(new BranchKey(rid, bi))) {
                        continue;
                    }
                    QuotientBranch br = branches.get(bi);
                    if (index.isBranchBanned(qr, br)) {
                        continue;
                    }
                    int facClass = selectBestFacilityClass(index, br, transientLayer, reachable);
                    if (facClass == -2) {
                        continue;
                    }
                    // On large trees (>200 classes), seed only zero-new-machine / pinned / salvage
                    // alternatives upfront and let warm-started dual column pricing pull in any
                    // genuinely cost-reducing new-facility alternatives without upfront RMP bloat.
                    if (largeSkeleton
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

    private void registerBranchIntoRmp(
        BeliefReachabilityIndex index,
        ActiveRmpSpace rmp,
        BranchKey bk,
        QuotientRecipe qr,
        QuotientBranch br,
        int facClass,
        boolean transientLayer,
        boolean @Nullable [] reachOverride,
        double[] knuthVals,
        IntOpenHashSet activeClasses,
        IntOpenHashSet activeHubs,
        Map<Integer, IntOpenHashSet> hubMembers,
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
        List<int[]> catGroups = index.reusableCatalystGroupsOf(br);
        if (!catGroups.isEmpty()) {
            IntArrayList chosenCats = new IntArrayList(catGroups.size());
            for (int[] cg : catGroups) {
                int chosen = pickCheapestReachableClass(index, cg, transientLayer, reachOverride, knuthVals);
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
    private record RmpTag(byte kind, int a, int b) {}

    private static final class BuiltRmpProgram {
        final MipProgram program;
        final Int2IntOpenHashMap transClassRow = new Int2IntOpenHashMap();
        final Int2IntOpenHashMap transHubRow = new Int2IntOpenHashMap();
        final Int2IntOpenHashMap steadyClassRow = new Int2IntOpenHashMap();
        final Int2IntOpenHashMap steadyHubRow = new Int2IntOpenHashMap();

        final Map<BranchKey, Integer> transBranchCol = new LinkedHashMap<>();
        final Map<HubTransferKey, Integer> transHubTransferCol = new LinkedHashMap<>();
        final Map<Integer, Integer> transStockCol = new LinkedHashMap<>();
        final Map<Integer, Integer> transWorldCol = new LinkedHashMap<>();
        final Map<Integer, Integer> transAssumeColByClass = new LinkedHashMap<>();
        final Map<Integer, Integer> transSurplusCol = new LinkedHashMap<>();
        final Map<Integer, Integer> facilityBinaryCol = new LinkedHashMap<>();

        final Map<BranchKey, Integer> steadyBranchCol = new LinkedHashMap<>();
        final Map<HubTransferKey, Integer> steadyHubTransferCol = new LinkedHashMap<>();
        final Map<Integer, Integer> steadyWorldCol = new LinkedHashMap<>();
        final Map<Integer, Integer> steadyAssumeColByClass = new LinkedHashMap<>();
        final Map<Integer, Integer> steadySurplusCol = new LinkedHashMap<>();
        final Map<Integer, Integer> steadyMachineCountCol = new LinkedHashMap<>();

        final Map<RmpTag, Integer> rowByTag;
        final List<RmpTag> rowTagByRow;
        final Map<RmpTag, Integer> colByTag;
        final List<RmpTag> colTagByCol;
        final Int2IntOpenHashMap defaultSlackColByRow;

        BuiltRmpProgram(
            MipProgram program,
            Map<RmpTag, Integer> rowByTag,
            List<RmpTag> rowTagByRow,
            Map<RmpTag, Integer> colByTag,
            List<RmpTag> colTagByCol,
            Int2IntOpenHashMap defaultSlackColByRow
        ) {
            this.program = program;
            this.rowByTag = rowByTag;
            this.rowTagByRow = rowTagByRow;
            this.colByTag = colByTag;
            this.colTagByCol = colTagByCol;
            this.defaultSlackColByRow = defaultSlackColByRow;
            transClassRow.defaultReturnValue(-1);
            transHubRow.defaultReturnValue(-1);
            steadyClassRow.defaultReturnValue(-1);
            steadyHubRow.defaultReturnValue(-1);
        }
    }

    /**
     * Exact basis lifting across pricing rounds: maps every basic variable from {@code prev} into
     * {@code next}, fills every newly added zero-RHS row with its unit-diagonal slack/transfer column,
     * and preserves non-basic upper-bound statuses so the next pricing round starts primal-feasible
     * with ~0 Phase I pivots.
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

        // 1. Lift all previous basic columns into their exact semantic counterparts in next.
        for (int i = 0; i < prevM; i++) {
            int oldCol = prevBasic[i];
            if (oldCol < 0 || oldCol >= prev.colTagByCol.size()) {
                return null;
            }
            RmpTag tag = prev.colTagByCol.get(oldCol);
            Integer mapped = next.colByTag.get(tag);
            if (mapped == null) {
                return null;
            }
            int newCol = mapped;
            if (nextStatus[newCol] == RevisedSimplexSolver.statusBasic) {
                return null;
            }
            nextBasic[write++] = newCol;
            nextStatus[newCol] = RevisedSimplexSolver.statusBasic;
        }

        // 2. Lift non-basic upper-bound statuses (e.g. saturated finite owned stock or y_f = 1).
        for (int oldCol = 0; oldCol < prevN; oldCol++) {
            if (prevStatus[oldCol] != RevisedSimplexSolver.statusUpper) {
                continue;
            }
            RmpTag tag = prev.colTagByCol.get(oldCol);
            Integer mapped = next.colByTag.get(tag);
            if (mapped != null && nextStatus[mapped] == RevisedSimplexSolver.statusLower) {
                nextStatus[mapped] = RevisedSimplexSolver.statusUpper;
            }
        }

        // 3. Cover every newly added row in next with its unit-diagonal slack / first transfer column.
        for (int r = 0; r < nextM; r++) {
            RmpTag rowTag = next.rowTagByRow.get(r);
            if (prev.rowByTag.containsKey(rowTag)) {
                continue;
            }
            int slackCol = next.defaultSlackColByRow.get(r);
            if (slackCol < 0 || nextStatus[slackCol] != RevisedSimplexSolver.statusLower) {
                return null;
            }
            if (write >= nextM) {
                return null;
            }
            nextBasic[write++] = slackCol;
            nextStatus[slackCol] = RevisedSimplexSolver.statusBasic;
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
        MipProgram.Builder mb = MipProgram.builder();
        Map<RmpTag, Integer> rowByTag = new HashMap<>(rmp.transientClasses.size() * 2 + 32);
        List<RmpTag> rowTagByRow = new ArrayList<>(rmp.transientClasses.size() + 32);
        Map<RmpTag, Integer> colByTag = new HashMap<>(rmp.transientClasses.size() * 4 + 64);
        List<RmpTag> colTagByCol = new ArrayList<>(rmp.transientClasses.size() * 2 + 64);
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
        Int2DoubleOpenHashMap facTransCapByClass = computePerFacilityTransientCaps(
            index, rmp, transientDemandMacro, query.hasSteadyState() ? totalSteadyScale : 0.0
        );
        var capFloorIt = facTransCapByClass.int2DoubleEntrySet().fastIterator();
        while (capFloorIt.hasNext()) {
            var ce = capFloorIt.next();
            double prevFloor = rmp.facilityCapFloor.getOrDefault(ce.getIntKey(), 0.0);
            double mono = Math.max(prevFloor, ce.getDoubleValue());
            ce.setValue(mono);
            rmp.facilityCapFloor.put(ce.getIntKey(), mono);
        }
        double defaultFacTransCap = 16_000.0;
        double facSteadyCap = Math.max(10_000.0, totalSteadyScale * 128.0);

        // 1. Allocate rows.
        if (query.hasTransient()) {
            var cIt = rmp.transientClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                double rhs = transientDemandMacro.getOrDefault(cid, 0.0);
                int r = recordRow(mb.addRow(rhs), new RmpTag((byte) 1, cid, 0), rowByTag, rowTagByRow);
                transClassRow.put(cid, r);
            }
            var hIt = rmp.transientHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int r = recordRow(mb.addRow(0.0), new RmpTag((byte) 2, hubId, 0), rowByTag, rowTagByRow);
                transHubRow.put(hubId, r);
            }
        }
        if (query.hasSteadyState()) {
            var cIt = rmp.steadyClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                double rhs = steadyDemandMacro.getOrDefault(cid, 0.0);
                int r = recordRow(mb.addRow(rhs), new RmpTag((byte) 3, cid, 0), rowByTag, rowTagByRow);
                steadyClassRow.put(cid, r);
            }
            var hIt = rmp.steadyHubs.iterator();
            while (hIt.hasNext()) {
                int hubId = hIt.nextInt();
                int r = recordRow(mb.addRow(0.0), new RmpTag((byte) 4, hubId, 0), rowByTag, rowTagByRow);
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
                transFacActRow.put(fc, recordRow(mb.addRow(0.0), new RmpTag((byte) 5, fc, 0), rowByTag, rowTagByRow));
            }
        }
        if (query.hasSteadyState()) {
            var fIt = rmp.steadyMachineFacilities.iterator();
            while (fIt.hasNext()) {
                int fc = fIt.nextInt();
                steadyFacCapRow.put(fc, recordRow(mb.addRow(0.0), new RmpTag((byte) 6, fc, 0), rowByTag, rowTagByRow));
                steadyFacFloorRow.put(fc, recordRow(mb.addRow(0.0), new RmpTag((byte) 7, fc, 0), rowByTag, rowTagByRow));
                steadyFacActRow.put(fc, recordRow(mb.addRow(0.0), new RmpTag((byte) 8, fc, 0), rowByTag, rowTagByRow));
                if (query.hasTransient()) {
                    int owned = index.ownedFacilityCount(fc);
                    coupledBuildRow.put(
                        fc,
                        recordRow(mb.addRow(-(double) owned), new RmpTag((byte) 9, fc, 0), rowByTag, rowTagByRow)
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
                        recordRow(mb.addRow(0.0), new RmpTag((byte) 10, bIdx, 0), rowByTag, rowTagByRow)
                    );
                    breederSeedSupplyRow.put(
                        bIdx,
                        recordRow(mb.addRow(0.0), new RmpTag((byte) 11, bIdx, 0), rowByTag, rowTagByRow)
                    );
                    // Tight root cap (released to +Inf via IndicatorGate when z_b = 1) eliminates
                    // 1e-6 * 1e6 = 1.0 Big-M leakage while remaining 100% exact for arbitrary batch sizes!
                    breederCapByScc.put(bIdx, tightBreederRootCap);
                }
            }
        }

        Map<Integer, IntArrayList> transFacControlledCols = new HashMap<>(transFacActRow.size() * 2 + 4);
        Map<Integer, IntArrayList> steadyFacControlledCols = new HashMap<>(steadyFacActRow.size() * 2 + 4);
        Map<Integer, IntArrayList> breederControlledCols = new HashMap<>(breederSeedActRow.size() * 2 + 4);

        Map<BranchKey, Integer> transBranchCol = new LinkedHashMap<>();
        Map<HubTransferKey, Integer> transHubTransferCol = new LinkedHashMap<>();
        Map<Integer, Integer> transStockCol = new LinkedHashMap<>();
        Map<Integer, Integer> transWorldCol = new LinkedHashMap<>();
        Map<Integer, Integer> transAssumeCol = new LinkedHashMap<>();
        Map<Integer, Integer> transSurplusCol = new LinkedHashMap<>();
        Map<Integer, Integer> facilityBinaryCol = new LinkedHashMap<>();

        Map<BranchKey, Integer> steadyBranchCol = new LinkedHashMap<>();
        Map<HubTransferKey, Integer> steadyHubTransferCol = new LinkedHashMap<>();
        Map<Integer, Integer> steadyWorldCol = new LinkedHashMap<>();
        Map<Integer, Integer> steadyAssumeCol = new LinkedHashMap<>();
        Map<Integer, Integer> steadySurplusCol = new LinkedHashMap<>();
        Map<Integer, Integer> steadyMachineCountCol = new LinkedHashMap<>();

        // 2. Add transient resource supply/slack columns.
        if (query.hasTransient()) {
            var cIt = rmp.transientClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                int row = transClassRow.get(cid);
                double stockMacro = index.ownedStockMacro(cid);
                if (stockMacro > 1e-12) {
                    int col = recordCol(
                        mb.addContinuousCol(
                            phaseAObjective ? 0.0 : stockConsumptionCost,
                            stockMacro,
                            new int[]{row},
                            new double[]{1.0}
                        ),
                        new RmpTag((byte) 1, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transStockCol.put(cid, col);
                }
                if (index.isWorldSource(cid)) {
                    double wCost = phaseAObjective
                            ? 0.0
                            : scaleWorldCost(index.worldAcquisitionCost(cid), query.objectiveProfile());
                    int col = recordCol(
                        mb.addContinuousCol(wCost, Double.POSITIVE_INFINITY, new int[]{row}, new double[]{1.0}),
                        new RmpTag((byte) 2, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transWorldCol.put(cid, col);
                }
                if (assumedTransClasses.contains(cid)) {
                    boolean isDirectFallback = directFallbackClasses != null && directFallbackClasses.contains(cid);
                    double aCost = phaseAObjective
                            ? (isDirectFallback ? 1000.0 : (index.hasDisabledWormholeProducer(cid) ? 50.0 : 1.0))
                            : 12.0;
                    int col = recordCol(
                        mb.addContinuousCol(aCost, Double.POSITIVE_INFINITY, new int[]{row}, new double[]{1.0}),
                        new RmpTag((byte) 3, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    transAssumeCol.put(cid, col);
                }
                // Benign excess / surplus slack (-1.0 * e_c).
                int eCol = recordCol(
                    mb.addContinuousCol(
                        phaseAObjective ? 0.0 : surplusSlackCost,
                        Double.POSITIVE_INFINITY,
                        new int[]{row},
                        new double[]{-1.0}
                    ),
                    new RmpTag((byte) 4, cid, 0),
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
                    int col = recordCol(
                        mb.addContinuousCol(
                            0.0,
                            Double.POSITIVE_INFINITY,
                            new int[]{cRow, hRow},
                            new double[]{-unitMacro, 1.0}
                        ),
                        new RmpTag((byte) 5, hubId, mc),
                        colByTag,
                        colTagByCol
                    );
                    transHubTransferCol.put(new HubTransferKey(hubId, mc), col);
                    if (!defaultSlackColByRow.containsKey(hRow)) {
                        defaultSlackColByRow.put(hRow, col);
                    }
                }
            }

            // Transient recipe branch columns.
            for (BranchKey bk : rmp.transientBranches) {
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                IntArrayList rows = new IntArrayList(8);
                DoubleArrayList vals = new DoubleArrayList(8);
                populateRecipeFlowEntries(index, qr, br, transClassRow, transHubRow, rows, vals);
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                boolean usesTransFac = fc >= 0 && transFacActRow.containsKey(fc);
                if (usesTransFac) {
                    rows.add(transFacActRow.get(fc));
                    vals.add(1.0);
                }
                IntArrayList cats = rmp.branchCatalystFacilities.get(bk);
                if (cats != null) {
                    for (int ci = 0; ci < cats.size(); ci++) {
                        int cc = cats.getInt(ci);
                        if (transFacActRow.containsKey(cc)) {
                            rows.add(transFacActRow.get(cc));
                            vals.add(1.0);
                        }
                    }
                }
                int internalBIdx = -1;
                if (!phaseAObjective && !breederSeedActRow.isEmpty()) {
                    // Gate ONLY internal breeder-SCC edges (both consuming AND producing inside the same SCC).
                    internalBIdx = internalBreederSccOfRecipe(index, graph, qr, breederSeedActRow);
                    if (internalBIdx >= 0) {
                        rows.add(breederSeedActRow.get(internalBIdx));
                        vals.add(1.0);
                    }
                }
                double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), phaseAObjective);
                int col = recordCol(
                    mb.addContinuousCol(rCost, Double.POSITIVE_INFINITY, rows, vals),
                    new RmpTag((byte) 6, bk.quotientRecipeId(), bk.branchIndex()),
                    colByTag,
                    colTagByCol
                );
                transBranchCol.put(bk, col);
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
                        mb.addContinuousCol(wCost, Double.POSITIVE_INFINITY, new int[]{row}, new double[]{1.0}),
                        new RmpTag((byte) 7, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    steadyWorldCol.put(cid, col);
                }
                if (assumedSteadyClasses.contains(cid)) {
                    boolean isDirectFallback = directFallbackClasses != null && directFallbackClasses.contains(cid);
                    double aCost = phaseAObjective
                            ? (isDirectFallback ? 1000.0 : (index.hasDisabledWormholeProducer(cid) ? 50.0 : 1.0))
                            : 12.0;
                    int col = recordCol(
                        mb.addContinuousCol(aCost, Double.POSITIVE_INFINITY, new int[]{row}, new double[]{1.0}),
                        new RmpTag((byte) 8, cid, 0),
                        colByTag,
                        colTagByCol
                    );
                    steadyAssumeCol.put(cid, col);
                }
                int eCol = recordCol(
                    mb.addContinuousCol(
                        phaseAObjective ? 0.0 : steadyByproductSlackCost,
                        Double.POSITIVE_INFINITY,
                        new int[]{row},
                        new double[]{-1.0}
                    ),
                    new RmpTag((byte) 9, cid, 0),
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
                        mb.addContinuousCol(
                            0.0,
                            Double.POSITIVE_INFINITY,
                            new int[]{cRow, hRow},
                            new double[]{-unitMacro, 1.0}
                        ),
                        new RmpTag((byte) 10, hubId, mc),
                        colByTag,
                        colTagByCol
                    );
                    steadyHubTransferCol.put(new HubTransferKey(hubId, mc), col);
                    if (!defaultSlackColByRow.containsKey(hRow)) {
                        defaultSlackColByRow.put(hRow, col);
                    }
                }
            }

            for (BranchKey bk : rmp.steadyBranches) {
                QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                IntArrayList rows = new IntArrayList(8);
                DoubleArrayList vals = new DoubleArrayList(8);
                populateRecipeFlowEntries(index, qr, br, steadyClassRow, steadyHubRow, rows, vals);
                int fc = rmp.branchPrimaryFacility.getOrDefault(bk, -1);
                boolean usesSteadyFac = fc >= 0 && steadyFacCapRow.containsKey(fc);
                if (usesSteadyFac) {
                    double durSec = br.durationTicks() > 0L
                            ? (double) br.durationTicks() / 20.0
                            : defaultSteadyDurationSec;
                    rows.add(steadyFacCapRow.get(fc));
                    vals.add(-durSec);
                    rows.add(steadyFacActRow.get(fc));
                    vals.add(1.0);
                }
                int internalBIdx = -1;
                if (!phaseAObjective && !breederSeedActRow.isEmpty()) {
                    internalBIdx = internalBreederSccOfRecipe(index, graph, qr, breederSeedActRow);
                    if (internalBIdx >= 0) {
                        rows.add(breederSeedActRow.get(internalBIdx));
                        vals.add(1.0);
                    }
                }
                double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), phaseAObjective);
                int col = recordCol(
                    mb.addContinuousCol(rCost, Double.POSITIVE_INFINITY, rows, vals),
                    new RmpTag((byte) 11, bk.quotientRecipeId(), bk.branchIndex()),
                    colByTag,
                    colTagByCol
                );
                steadyBranchCol.put(bk, col);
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
            case minimalNewMachines -> 40.0;
            case minimalSteps -> 12.0;
            case minimalRawResources -> 8.0;
            case balanced -> 18.0;
        };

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
            IntArrayList yRows = new IntArrayList(4);
            DoubleArrayList yVals = new DoubleArrayList(4);

            boolean inTransFac = transFacActRow.containsKey(fc);
            boolean inSteadyFac = steadyFacCapRow.containsKey(fc);
            boolean inCoupled = coupledBuildRow.containsKey(fc);

            int transReleaseCol = -1;
            int steadyReleaseCol = -1;
            if (inTransFac) {
                int actRow = transFacActRow.get(fc);
                double localFacCap = facTransCapByClass.getOrDefault(fc, defaultFacTransCap);
                yRows.add(actRow);
                yVals.add(-localFacCap);
                // Slack: sum x_r - U_f * y_f + slack - release = 0 (release locked at 0 in LP, +Inf when y_f = 1).
                int actSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{actRow}, new double[]{1.0}),
                    new RmpTag((byte) 12, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(actRow, actSlack);
                if (!phaseAObjective) {
                    transReleaseCol = recordCol(
                        mb.addContinuousCol(0.0, 0.0, new int[]{actRow}, new double[]{-1.0}),
                        new RmpTag((byte) 13, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                }
            }
            if (inSteadyFac) {
                int capRow = steadyFacCapRow.get(fc);
                int flrRow = steadyFacFloorRow.get(fc);
                int actRow = steadyFacActRow.get(fc);
                yRows.add(flrRow);
                yVals.add(-1.0);
                yRows.add(actRow);
                yVals.add(-facSteadyCap);

                // Parallel machine count M_f >= 0.
                IntArrayList mRows = new IntArrayList(3);
                DoubleArrayList mVals = new DoubleArrayList(3);
                mRows.add(capRow);
                mVals.add(1.0);
                mRows.add(flrRow);
                mVals.add(1.0);
                if (inCoupled) {
                    mRows.add(coupledBuildRow.get(fc));
                    mVals.add(-1.0);
                }
                double perMachineCost = phaseAObjective ? 0.0 : (facilityFixedCost * 0.25);
                int mCol = recordCol(
                    mb.addContinuousCol(perMachineCost, Double.POSITIVE_INFINITY, mRows, mVals),
                    new RmpTag((byte) 14, fc, 0),
                    colByTag,
                    colTagByCol
                );
                steadyMachineCountCol.put(fc, mCol);

                // Slacks for capacity, floor, and activity rows.
                int capSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{capRow}, new double[]{-1.0}),
                    new RmpTag((byte) 15, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(capRow, capSlack);
                int flrSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{flrRow}, new double[]{-1.0}),
                    new RmpTag((byte) 16, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(flrRow, flrSlack);
                int actSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{actRow}, new double[]{1.0}),
                    new RmpTag((byte) 17, fc, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(actRow, actSlack);
                if (!phaseAObjective) {
                    steadyReleaseCol = recordCol(
                        mb.addContinuousCol(0.0, 0.0, new int[]{actRow}, new double[]{-1.0}),
                        new RmpTag((byte) 18, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                }

                if (inCoupled) {
                    int cplRow = coupledBuildRow.get(fc);
                    int tRow = transClassRow.get(fc);
                    // extraBuild_f - M_f - slackCouple = -ownedCount  => extraBuild_f >= M_f - ownedCount
                    IntArrayList ebRows = new IntArrayList(2);
                    DoubleArrayList ebVals = new DoubleArrayList(2);
                    ebRows.add(cplRow);
                    ebVals.add(1.0);
                    if (tRow >= 0) {
                        ebRows.add(tRow);
                        ebVals.add(-1.0);
                    }
                    recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, ebRows, ebVals),
                        new RmpTag((byte) 19, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                    int cplSlack = recordCol(
                        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{cplRow}, new double[]{-1.0}),
                        new RmpTag((byte) 20, fc, 0),
                        colByTag,
                        colTagByCol
                    );
                    defaultSlackColByRow.put(cplRow, cplSlack);
                }
            }
            // Transient-only unowned facility build demand (-1.0 * y_f in transient class row).
            if (inTransFac && !inCoupled && transClassRow.containsKey(fc)) {
                yRows.add(transClassRow.get(fc));
                yVals.add(-1.0);
            }

            if (!yRows.isEmpty()) {
                double yCost = phaseAObjective
                        ? 0.0
                        : (index.ownedFacilityCount(fc) > 0 ? 0.01 : facilityFixedCost);
                int yCol = recordCol(
                    phaseAObjective
                            ? mb.addContinuousCol(yCost, 1.0, yRows, yVals)
                            : mb.addBinaryCol(yCost, yRows, yVals, "fac:" + fc),
                    new RmpTag((byte) 21, fc, 0),
                    colByTag,
                    colTagByCol
                );
                if (!phaseAObjective) {
                    if (rmp.witnessSkeletonFacilities.contains(fc)) {
                        mb.markPreferredIncumbentBinary(yCol);
                    }
                    if (transReleaseCol >= 0) {
                        IntArrayList ctrl = transFacControlledCols.get(fc);
                        mb.addIndicatorGate(yCol, transReleaseCol, ctrl != null ? ctrl.toIntArray() : new int[0]);
                    }
                    if (steadyReleaseCol >= 0) {
                        IntArrayList ctrl = steadyFacControlledCols.get(fc);
                        mb.addIndicatorGate(yCol, steadyReleaseCol, ctrl != null ? ctrl.toIntArray() : new int[0]);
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
                            mb.addContinuousCol(
                                0.0,
                                Double.POSITIVE_INFINITY,
                                new int[]{tRow, supRow},
                                new double[]{-1.0, 1.0}
                            ),
                            new RmpTag((byte) 22, bIdx, mc),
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
                        "seed_scc:" + bIdx
                    ),
                    new RmpTag((byte) 23, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                mb.markPreferredIncumbentBinary(zCol);
                int bActSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{actRow}, new double[]{1.0}),
                    new RmpTag((byte) 24, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(actRow, bActSlack);
                int breederReleaseCol = recordCol(
                    mb.addContinuousCol(0.0, 0.0, new int[]{actRow}, new double[]{-1.0}),
                    new RmpTag((byte) 25, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                IntArrayList bCtrl = breederControlledCols.get(bIdx);
                mb.addIndicatorGate(zCol, breederReleaseCol, bCtrl != null ? bCtrl.toIntArray() : new int[0]);
                int bSupSlack = recordCol(
                    mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{supRow}, new double[]{-1.0}),
                    new RmpTag((byte) 26, bIdx, 0),
                    colByTag,
                    colTagByCol
                );
                defaultSlackColByRow.put(supRow, bSupSlack);
            }
        }

        BuiltRmpProgram built = new BuiltRmpProgram(
            mb.build(),
            rowByTag,
            rowTagByRow,
            colByTag,
            colTagByCol,
            defaultSlackColByRow
        );
        built.transClassRow.putAll(transClassRow);
        built.transHubRow.putAll(transHubRow);
        built.steadyClassRow.putAll(steadyClassRow);
        built.steadyHubRow.putAll(steadyHubRow);
        built.transBranchCol.putAll(transBranchCol);
        built.transHubTransferCol.putAll(transHubTransferCol);
        built.transStockCol.putAll(transStockCol);
        built.transWorldCol.putAll(transWorldCol);
        built.transAssumeColByClass.putAll(transAssumeCol);
        built.transSurplusCol.putAll(transSurplusCol);
        built.facilityBinaryCol.putAll(facilityBinaryCol);
        built.steadyBranchCol.putAll(steadyBranchCol);
        built.steadyHubTransferCol.putAll(steadyHubTransferCol);
        built.steadyWorldCol.putAll(steadyWorldCol);
        built.steadyAssumeColByClass.putAll(steadyAssumeCol);
        built.steadySurplusCol.putAll(steadySurplusCol);
        built.steadyMachineCountCol.putAll(steadyMachineCountCol);
        return built;
    }

    private static int recordRow(
        int rowIdx,
        RmpTag tag,
        Map<RmpTag, Integer> rowByTag,
        List<RmpTag> rowTagByRow
    ) {
        rowByTag.put(tag, rowIdx);
        rowTagByRow.add(tag);
        return rowIdx;
    }

    private static int recordCol(
        int colIdx,
        RmpTag tag,
        Map<RmpTag, Integer> colByTag,
        List<RmpTag> colTagByCol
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

    private static Int2DoubleOpenHashMap computePerFacilityTransientCaps(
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

        for (int pass = 0; pass < 48; pass++) {
            boolean changed = false;
            Int2DoubleOpenHashMap passReq = new Int2DoubleOpenHashMap(classDemand.size() + 16);
            for (int rid : activeRids) {
                QuotientRecipe qr = graph.recipeOf(rid);
                double maxBatches = 0.0;
                for (QuotientOutputSlot out : qr.outputs()) {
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
                for (QuotientInputSlot in : qr.inputs()) {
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

        Int2DoubleOpenHashMap facCap = new Int2DoubleOpenHashMap(rmp.unownedTransientFacilities.size() + 8);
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
            double needed = Math.min(maxCap, Math.max(4_000.0, batches * 16.0));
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
            e.setValue(Math.min(maxCap, Math.max(4_000.0, e.getDoubleValue())));
        }
        return facCap;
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
        Map<Integer, IntOpenHashSet> hubMembers = transientLayer ? rmp.transientHubMembers : rmp.steadyHubMembers;
        LinkedHashSet<BranchKey> activeBranches = transientLayer ? rmp.transientBranches : rmp.steadyBranches;

        List<PricedCandidate> improving = new ArrayList<>(32);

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
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oRow = classRow.get(out.classId());
                    if (oRow >= 0) {
                        outDualSum += index.toMacroUnits(out.classId(), out.latticeAmount()) * dual[oRow];
                    }
                }
                for (ContainerReturnSlot ret : qr.containerReturns()) {
                    int rcId = graph.classIdOfResource(ret.resourceId());
                    int rRow = classRow.get(rcId);
                    if (rRow >= 0) {
                        long lat = ret.amount() * graph.latticeMultiplierOfResource(ret.resourceId());
                        outDualSum += index.toMacroUnits(rcId, lat) * dual[rRow];
                    }
                }
                double inDualSum = 0.0;
                boolean pricingValid = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int mc = hub.memberClassIdsUnsafe()[0];
                        double needMacro = index.toMacroUnits(mc, slot.amount() * hub.memberUnitAmountsUnsafe()[0]);
                        int mRow = classRow.get(mc);
                        double pi = mRow >= 0
                                ? dual[mRow]
                                : (index.isWorldSource(mc)
                                        ? scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile())
                                        : knuthVals[mc]);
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
                                double pi = classRow.containsKey(mc)
                                        ? dual[classRow.get(mc)]
                                        : (index.isWorldSource(mc)
                                                ? scaleWorldCost(index.worldAcquisitionCost(mc), query.objectiveProfile())
                                                : knuthVals[mc]);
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
                for (int bi = 0; bi < branches.size(); bi++) {
                    BranchKey bk = new BranchKey(rid, bi);
                    if (activeBranches.contains(bk)) {
                        continue;
                    }
                    QuotientBranch br = branches.get(bi);
                    if (index.isBranchBanned(qr, br)) {
                        continue;
                    }
                    int facClass = selectBestFacilityClass(index, br, transientLayer, reachOverride);
                    if (facClass == -2) {
                        continue;
                    }
                    double rCost = computeBranchCost(index, qr, br, query.objectiveProfile(), false);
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
        IntArrayList rows,
        DoubleArrayList vals
    ) {
        QuotientGraph graph = index.graph();
        for (QuotientOutputSlot out : qr.outputs()) {
            int r = classRow.get(out.classId());
            if (r >= 0) {
                rows.add(r);
                vals.add(index.toMacroUnits(out.classId(), out.latticeAmount()));
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            int cid = graph.classIdOfResource(ret.resourceId());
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
        int totalPivots
    ) {
        double[] primal = mipRes.primalUnsafe();
        QuotientGraph graph = index.graph();

        Map<BranchKey, Double> transBranches = new LinkedHashMap<>();
        for (Map.Entry<BranchKey, Integer> e : built.transBranchCol.entrySet()) {
            double v = primal[e.getValue()];
            if (v > activeFlowEps) {
                transBranches.put(e.getKey(), v);
            }
        }
        Map<HubTransferKey, Double> transHubs = new LinkedHashMap<>();
        for (Map.Entry<HubTransferKey, Integer> e : built.transHubTransferCol.entrySet()) {
            double v = primal[e.getValue()];
            if (v > activeFlowEps) {
                transHubs.put(e.getKey(), v);
            }
        }
        Map<Integer, Double> transStock = extractPositiveMap(built.transStockCol, primal);
        Map<Integer, Double> transWorld = extractPositiveMap(built.transWorldCol, primal);
        Map<Integer, Double> transAssume = extractPositiveMap(built.transAssumeColByClass, primal);
        Map<Integer, Double> transSurplus = extractPositiveMap(built.transSurplusCol, primal);

        Set<Integer> builtFacilities = new LinkedHashSet<>();
        for (Map.Entry<Integer, Integer> e : built.facilityBinaryCol.entrySet()) {
            if (primal[e.getValue()] > 0.5 && index.ownedFacilityCount(e.getKey()) == 0) {
                builtFacilities.add(e.getKey());
            }
        }

        Map<BranchKey, Double> steadyBranches = new LinkedHashMap<>();
        Set<Integer> durationUnknownMachines = new LinkedHashSet<>();
        for (Map.Entry<BranchKey, Integer> e : built.steadyBranchCol.entrySet()) {
            double v = primal[e.getValue()];
            if (v > activeFlowEps) {
                steadyBranches.put(e.getKey(), v);
                QuotientBranch br = graph.recipeOf(e.getKey().quotientRecipeId()).branches().get(e.getKey().branchIndex());
                if (br.durationTicks() == 0L) {
                    int[] machs = index.machineClassesOf(br);
                    if (machs.length > 0) {
                        durationUnknownMachines.add(machs[0]);
                    }
                }
            }
        }
        Map<HubTransferKey, Double> steadyHubs = new LinkedHashMap<>();
        for (Map.Entry<HubTransferKey, Integer> e : built.steadyHubTransferCol.entrySet()) {
            double v = primal[e.getValue()];
            if (v > activeFlowEps) {
                steadyHubs.put(e.getKey(), v);
            }
        }
        Map<Integer, Double> steadyWorld = extractPositiveMap(built.steadyWorldCol, primal);
        Map<Integer, Double> steadyAssume = extractPositiveMap(built.steadyAssumeColByClass, primal);
        Map<Integer, Double> steadySurplus = extractPositiveMap(built.steadySurplusCol, primal);
        Map<Integer, Double> steadyMachines = extractPositiveMap(built.steadyMachineCountCol, primal);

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
            mipRes.detail()
        );
    }

    private static Map<Integer, Double> extractPositiveMap(Map<Integer, Integer> colMap, double[] primal) {
        Map<Integer, Double> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> e : colMap.entrySet()) {
            double v = primal[e.getValue()];
            if (v > activeFlowEps) {
                out.put(e.getKey(), v);
            }
        }
        return out;
    }

    private static double computeMaxLpResidual(MipProgram prog, double[] primal) {
        double[] zero = new double[prog.numCols()];
        var shifted = prog.toShiftedLp(prog.costCopy(), zero, prog.upperBoundCopy());
        var lp = shifted.lp();
        double[] ax = new double[lp.numRows()];
        int[] cs = lp.colStart();
        int[] ri = lp.rowIdx();
        double[] vals = lp.values();
        for (int j = 0; j < lp.numCols(); j++) {
            double x = primal[j];
            if (x == 0.0) {
                continue;
            }
            for (int p = cs[j]; p < cs[j + 1]; p++) {
                ax[ri[p]] += vals[p] * x;
            }
        }
        double maxErr = 0.0;
        double[] rhs = lp.rhs();
        for (int i = 0; i < rhs.length; i++) {
            maxErr = Math.max(maxErr, Math.abs(ax[i] - rhs[i]));
        }
        return maxErr;
    }

    private static double computeBranchCost(
        BeliefReachabilityIndex index,
        QuotientRecipe qr,
        QuotientBranch br,
        ObjectiveProfile profile,
        boolean phaseAObjective
    ) {
        if (phaseAObjective) {
            // Zero Big-M Phase A: normal recipes cost 0; unconfirmed wormhole recipes cost 2.0.
            return index.model().regimeOf(qr.quotientRecipeId()) == RecipeRegime.wormholeInfrastructure ? 2.0 : 0.0;
        }
        double base = switch (profile) {
            case minimalSteps -> 0.50;
            case minimalRawResources -> 0.05;
            case minimalNewMachines -> 0.15;
            case balanced -> 0.15;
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
        if (br.handCraftable()) {
            base *= 0.85;
        }
        if (index.model().regimeOf(qr.quotientRecipeId()) == RecipeRegime.stockOnlySalvage) {
            base += 0.5;
        }
        return Math.max(0.01, base);
    }

    private static double scaleWorldCost(double baseCost, ObjectiveProfile profile) {
        return switch (profile) {
            case minimalRawResources -> baseCost * 3.0;
            case minimalSteps -> baseCost * 0.8;
            case minimalNewMachines, balanced -> baseCost;
        };
    }

    /**
     * Returns best facility class ID, {@code -1} if no buildable facility needed, or {@code -2} if
     * a machine is required but none of its compatible machines is reachable.
     */
    private static int selectBestFacilityClass(
        BeliefReachabilityIndex index,
        QuotientBranch br,
        boolean transientLayer,
        boolean @Nullable [] reachOverride
    ) {
        int[] machs = index.machineClassesOf(br);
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
        int best = pickCheapestReachableClass(index, machs, transientLayer, reachOverride, knuthVals);
        return best >= 0 ? best : -2;
    }

    private static int pickCheapestReachableClass(
        BeliefReachabilityIndex index,
        int[] classes,
        boolean transientLayer,
        boolean @Nullable [] reachOverride,
        double[] knuthVals
    ) {
        int best = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int c : classes) {
            if (index.isClassBanned(c) || !isClassReachable(index, c, transientLayer, reachOverride)) {
                continue;
            }
            if (index.ownedFacilityCount(c) > 0) {
                return c;
            }
            double cost = Double.isFinite(knuthVals[c]) ? knuthVals[c] : 1e9;
            if (cost < bestCost) {
                bestCost = cost;
                best = c;
            }
        }
        return best;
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
