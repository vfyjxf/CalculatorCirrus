package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolveResult;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolverScratch;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.production.solver.MipProgram.IndicatorGate;
import dev.vfyjxf.cirrus.production.solver.MipProgram.ShiftedLp;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

/**
 * Pure-Java MIP/LP backend built on warm-started {@link RevisedSimplexSolver}.
 *
 * <p>Pipeline:
 * <ol>
 *     <li>Root LP relaxation with optional basis warm-start.</li>
 *     <li>Fast round-up incumbent probe (fixing active fractional binaries to {@code 1}) to obtain
 *         an immediate feasible upper bound for branch-and-bound pruning.</li>
 *     <li>Concave Iteratively Reweighted LP (IRLP, {@code c_b <- F_b / (x_b + delta)}) for
 *         {@code <= maxReweightRounds} warm-started rounds to sharpen fractional facility variables
 *         toward {@code {0, 1}}.</li>
 *     <li>Best-first Branch-and-Bound ONLY on the compact set of remaining fractional 0-1 facility/
 *         assumption variables ({@code <= maxBranchNodes} warm-started LP nodes). Continuous recipe
 *         batch counts are never branched on; exact integer rounding happens in {@code PlanMaterializer}.</li>
 * </ol>
 */
public final class PureJavaMipBackend implements SolverBackend {

    public static final String id = "pure_java_revised_simplex_mip";

    private static final double binaryIntTol = 1e-8;
    private static final double activeBinaryProbeTol = 1e-9;
    private static final double irlpDelta = 0.05;
    private static final double optimalityGapTol = 1e-5;

    private record BranchNode(
        double parentLowerBound,
        double[] lower,
        double[] upper,
        @Nullable WarmStartBasis warmStart
    ) {}

    @Override
    public String backendId() {
        return id;
    }

    @Override
    public MipSolveResult solveLpRelaxation(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget
    ) {
        // Keep column-generation LP relaxations in original space so warm-started witness/lifted
        // bases preserve exact, non-collapsed Simplex shadow prices (presolving surplus slacks can
        // collapse degenerate duals to -c_slack = -1e-4 and blind dual pricing). Full industrial
        // MIP Presolve runs inside solveMip where 20-60 IRLP/B&B LPs share the reduced model.
        return solveLpRelaxationRaw(program, warmStart, budget);
    }

    MipSolveResult solveLpRelaxationRaw(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget
    ) {
        Objects.requireNonNull(program, "program");
        long t0 = System.nanoTime();
        double[] cost = program.costUnsafe();
        double[] lb = program.lowerBoundUnsafe();
        double[] ub = program.upperBoundUnsafe();
        SolveResult res = solveShifted(program, cost, lb, ub, warmStart, budget, null);
        long micros = (System.nanoTime() - t0) / 1_000L;
        if (res.status() != Status.optimal) {
            return new MipSolveResult(
                mapStatus(res.status()),
                res.objective(),
                new double[program.numCols()],
                res.dual(),
                res.basis(),
                1,
                res.pivots(),
                0,
                0,
                0,
                micros,
                id,
                res.failureDetail()
            );
        }
        double[] primal = unshiftPrimal(res.primal(), lb);
        int frac = countFractionalBinaries(program, primal);
        return new MipSolveResult(
            MipSolveResult.Status.optimal,
            program.evaluateTrueObjective(primal),
            primal,
            res.dual(),
            res.basis(),
            1,
            res.pivots(),
            0,
            0,
            frac,
            micros,
            id,
            ""
        );
    }

    @Override
    public MipSolveResult solveMip(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        int maxReweightRounds,
        int maxBranchNodes,
        @Nullable WorkBudget budget
    ) {
        return solveMip(program, warmStart, null, maxReweightRounds, maxBranchNodes, budget);
    }

    @Override
    public MipSolveResult solveMip(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        @Nullable MipSolveResult rootLpHint,
        int maxReweightRounds,
        int maxBranchNodes,
        @Nullable WorkBudget budget
    ) {
        Objects.requireNonNull(program, "program");
        if (program.binaryVarCount() == 0 || (maxReweightRounds <= 0 && maxBranchNodes <= 0)) {
            if (rootLpHint != null && rootLpHint.isFeasible()) {
                return rootLpHint;
            }
            return solveLpRelaxation(program, warmStart, budget);
        }

        // Fast path: if rootLpHint is already 100% integer-feasible with no saturated indicators,
        // skip presolve overhead and return immediately.
        if (rootLpHint != null
                && rootLpHint.status() == MipSolveResult.Status.optimal
                && rootLpHint.primalUnsafe().length == program.numCols()
                && rootLpHint.dualUnsafe().length == program.numRows()
                && countFractionalBinaries(program, rootLpHint.primalUnsafe()) == 0
                && !hasSaturatedIndicatorGate(program, rootLpHint.primalUnsafe())) {
            return solveMipRaw(program, warmStart, rootLpHint, maxReweightRounds, maxBranchNodes, budget);
        }

        long t0 = System.nanoTime();
        MipPresolver.PresolvedMip pre = MipPresolver.presolve(program, true);
        if (pre.status() == MipPresolver.PresolveStatus.trivialOptimal) {
            double[] primal = snapBinaries(program, pre.postsolvePrimal(new double[0]));
            double[] dual = pre.postsolveDual(new double[0]);
            long micros = (System.nanoTime() - t0) / 1_000L;
            return new MipSolveResult(
                MipSolveResult.Status.optimal,
                program.evaluateTrueObjective(primal),
                primal,
                dual,
                pre.liftBasisToOriginal(null),
                0,
                0,
                0,
                0,
                0,
                micros,
                id,
                ""
            );
        }
        if (pre.status() == MipPresolver.PresolveStatus.infeasible) {
            if (!program.indicatorGates().isEmpty()) {
                return solveMipRaw(program, warmStart, rootLpHint, maxReweightRounds, maxBranchNodes, budget);
            }
            long micros = (System.nanoTime() - t0) / 1_000L;
            return new MipSolveResult(
                MipSolveResult.Status.infeasible,
                Double.NaN,
                new double[program.numCols()],
                new double[program.numRows()],
                null,
                0,
                0,
                0,
                0,
                0,
                micros,
                id,
                pre.detail()
            );
        }
        MipProgram reduced = pre.reduced();
        if (reduced != null && pre.isReduced()) {
            WarmStartBasis projWarm = pre.projectWarmStart(warmStart);
            MipSolveResult projRootHint = null;
            if (rootLpHint != null
                    && rootLpHint.status() == MipSolveResult.Status.optimal
                    && pre.isPrimalConsistentWithTightenedBounds(rootLpHint.primalUnsafe())) {
                WarmStartBasis hintBasis = pre.projectWarmStart(
                    rootLpHint.basis() != null ? rootLpHint.basis() : warmStart
                );
                if (hintBasis != null) {
                    double[] projPrimal = pre.projectPrimal(rootLpHint.primalUnsafe());
                    double[] projDual = pre.projectDual(rootLpHint.dualUnsafe());
                    projRootHint = new MipSolveResult(
                        MipSolveResult.Status.optimal,
                        reduced.evaluateTrueObjective(projPrimal),
                        projPrimal,
                        projDual,
                        hintBasis,
                        0,
                        0,
                        0,
                        0,
                        countFractionalBinaries(reduced, projPrimal),
                        0L,
                        id,
                        ""
                    );
                }
            }
            MipSolveResult sub = solveMipRaw(
                reduced,
                projWarm,
                projRootHint,
                maxReweightRounds,
                maxBranchNodes,
                budget
            );
            if (sub.status() == MipSolveResult.Status.numericalError) {
                return solveMipRaw(program, null, null, maxReweightRounds, maxBranchNodes, budget);
            }
            long micros = (System.nanoTime() - t0) / 1_000L;
            if (!sub.isFeasible()) {
                return new MipSolveResult(
                    sub.status(),
                    sub.objective(),
                    new double[program.numCols()],
                    new double[program.numRows()],
                    null,
                    sub.lpSolves(),
                    sub.totalPivots(),
                    sub.irlpRounds(),
                    sub.branchNodesExplored(),
                    sub.fractionalBinaryCount(),
                    micros,
                    id,
                    sub.detail()
                );
            }
            double[] primal = snapBinaries(program, pre.postsolvePrimal(sub.primalUnsafe()));
            if (maxPrimalResidual(program, primal) > 0.05) {
                return solveMipRaw(program, warmStart, rootLpHint, maxReweightRounds, maxBranchNodes, budget);
            }
            double[] dual = pre.postsolveDual(sub.dualUnsafe());
            return new MipSolveResult(
                sub.status(),
                program.evaluateTrueObjective(primal),
                primal,
                dual,
                pre.liftBasisToOriginal(sub.basis()),
                sub.lpSolves(),
                sub.totalPivots(),
                sub.irlpRounds(),
                sub.branchNodesExplored(),
                countFractionalBinaries(program, primal),
                micros,
                id,
                sub.detail()
            );
        }
        return solveMipRaw(program, warmStart, rootLpHint, maxReweightRounds, maxBranchNodes, budget);
    }

    MipSolveResult solveMipRaw(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        @Nullable MipSolveResult rootLpHint,
        int maxReweightRounds,
        int maxBranchNodes,
        @Nullable WorkBudget budget
    ) {
        Objects.requireNonNull(program, "program");
        if (program.binaryVarCount() == 0 || (maxReweightRounds <= 0 && maxBranchNodes <= 0)) {
            if (rootLpHint != null && rootLpHint.isFeasible()) {
                return rootLpHint;
            }
            return solveLpRelaxation(program, warmStart, budget);
        }

        long t0 = System.nanoTime();
        int lpSolves = 0;
        int totalPivots = 0;
        int irlpRounds = 0;
        int branchNodes = 0;
        SolverScratch scratch = null;

        double[] baseCost = program.costUnsafe();
        double[] baseLb = program.lowerBoundUnsafe();
        double[] baseUb = program.upperBoundUnsafe();
        int[] binCols = program.binaryVarColsUnsafe();
        double[] fixedWeights = program.fixedChargeWeightsUnsafe();

        // 1. Reuse already-solved root LP relaxation if provided (zero redundant root solve!), else solve.
        double[] rootPrimal;
        double[] rootDual;
        @Nullable
        WarmStartBasis rootBasis;
        double rootLowerBound;
        if (rootLpHint != null
                && rootLpHint.status() == MipSolveResult.Status.optimal
                && rootLpHint.primalUnsafe().length == program.numCols()
                && rootLpHint.dualUnsafe().length == program.numRows()) {
            rootPrimal = rootLpHint.primalUnsafe();
            rootDual = rootLpHint.dualUnsafe();
            rootBasis = rootLpHint.basis() != null ? rootLpHint.basis() : warmStart;
            rootLowerBound = rootLpHint.objective();
        } else {
            SolveResult rootRes = solveShifted(program, baseCost, baseLb, baseUb, warmStart, budget, scratch);
            lpSolves++;
            totalPivots += rootRes.pivots();
            if (rootRes.status() != Status.optimal) {
                if (rootRes.status() == Status.infeasible && !program.indicatorGates().isEmpty()) {
                    MipSolveResult indicatorFallback = solveIndicatorAllOnFallback(
                        program, baseCost, baseLb, baseUb, binCols, fixedWeights, budget, t0, lpSolves, totalPivots, scratch
                    );
                    if (indicatorFallback != null) {
                        return indicatorFallback;
                    }
                }
                long micros = (System.nanoTime() - t0) / 1_000L;
                return new MipSolveResult(
                    mapStatus(rootRes.status()),
                    rootRes.objective(),
                    new double[program.numCols()],
                    rootRes.dual(),
                    rootRes.basis(),
                    lpSolves,
                    totalPivots,
                    0,
                    0,
                    0,
                    micros,
                    id,
                    rootRes.failureDetail()
                );
            }
            rootPrimal = unshiftPrimal(rootRes.primal(), baseLb);
            rootDual = rootRes.dual();
            rootBasis = rootRes.basis();
            rootLowerBound = program.evaluateTrueObjective(rootPrimal);
        }
        boolean rootIndicatorSaturated = hasSaturatedIndicatorGate(program, rootPrimal);

        int rootFrac = countFractionalBinaries(program, rootPrimal);
        if (rootFrac == 0) {
            double[] finalPrimal = snapBinaries(program, rootPrimal);
            double finalObj = rootLowerBound;
            double[] finalDual = rootDual;
            WarmStartBasis finalBasis = rootBasis;
            if (rootIndicatorSaturated) {
                double[] fixLb = baseLb.clone();
                double[] fixUb = baseUb.clone();
                for (int col : binCols) {
                    fixLb[col] = finalPrimal[col];
                    fixUb[col] = finalPrimal[col];
                }
                SolveResult relRes = solveShifted(program, baseCost, fixLb, fixUb, rootBasis, budget, scratch);
                lpSolves++;
                totalPivots += relRes.pivots();
                if (relRes.status() == Status.optimal) {
                    finalPrimal = snapBinaries(program, unshiftPrimal(relRes.primal(), fixLb));
                    finalObj = program.evaluateTrueObjective(finalPrimal);
                    finalDual = relRes.dual();
                    finalBasis = relRes.basis();
                }
            }
            long micros = (System.nanoTime() - t0) / 1_000L;
            return new MipSolveResult(
                rootIndicatorSaturated ? MipSolveResult.Status.feasibleHeuristic : MipSolveResult.Status.optimal,
                finalObj,
                finalPrimal,
                finalDual,
                finalBasis,
                lpSolves,
                totalPivots,
                0,
                0,
                0,
                micros,
                id,
                ""
            );
        }

        // Track best feasible integer-binary incumbent + global reduced-cost-fixed bounds.
        double bestIncumbentObj = Double.POSITIVE_INFINITY;
        double[] bestIncumbentPrimal = null;
        double[] bestIncumbentDual = rootDual;
        WarmStartBasis bestIncumbentBasis = rootBasis;
        long bestIncumbentSupportHash = 0L;
        double[] globalLb = baseLb.clone();
        double[] globalUb = baseUb.clone();
        double[] rootBinReducedCosts = !rootIndicatorSaturated
                ? computeBinaryReducedCosts(program, baseCost, rootDual, binCols)
                : null;
        boolean domainClosedByRcFixing = false;

        // 2a. Ultra-fast zero-binary probe ONLY when root LP activates very few facilities (<= 6 active
        // binaries > tol, NOT > 0.5 which misses U_f-scaled fractional machines like y_f = 0.002!).
        int activeBinaries = 0;
        for (int col : binCols) {
            if (rootPrimal[col] > activeBinaryProbeTol) {
                activeBinaries++;
            }
        }
        if (activeBinaries <= 6 && (budget == null || (!budget.isHardTimeExceeded() && !budget.workCapHit()))) {
            double[] zeroUb = globalUb.clone();
            boolean anyFreeBin = false;
            for (int col : binCols) {
                if (globalLb[col] <= 1e-9) {
                    zeroUb[col] = 0.0;
                    anyFreeBin = true;
                }
            }
            if (anyFreeBin) {
                SolveResult zRes = solveShifted(program, baseCost, globalLb, zeroUb, rootBasis, budget, scratch);
                lpSolves++;
                totalPivots += zRes.pivots();
                if (zRes.status() == Status.optimal) {
                    double[] zPrimal = snapBinaries(program, unshiftPrimal(zRes.primal(), globalLb));
                    double zObj = program.evaluateTrueObjective(zPrimal);
                    if (zObj < bestIncumbentObj) {
                        bestIncumbentObj = zObj;
                        bestIncumbentPrimal = zPrimal;
                        bestIncumbentDual = zRes.dual();
                        bestIncumbentBasis = zRes.basis();
                        bestIncumbentSupportHash = activeBinarySupportHash(program, zPrimal);
                        if (!applyReducedCostFixingAndPropagation(
                            program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                        )) {
                            domainClosedByRcFixing = true;
                        }
                    }
                }
            }
        }

        // 2b. Concave Iteratively Reweighted LP (IRLP) FIRST: 100% warm-started from rootBasis
        // (zero cold-start binary lockouts!) with exact binary->slack basis swap on rounded probes.
        double[] curPrimal = rootPrimal;
        WarmStartBasis curBasis = rootBasis;
        long prevSupportHash = 0L;
        for (int round = 0; round < maxReweightRounds && !domainClosedByRcFixing; round++) {
            if (budget != null && (budget.isHardTimeExceeded() || budget.workCapHit())) {
                break;
            }
            if (bestIncumbentObj <= rootLowerBound + optimalityGapTol * Math.max(1.0, Math.abs(rootLowerBound))) {
                break;
            }
            boolean hasReweightableFrac = false;
            double[] reweightedCost = baseCost.clone();
            for (int col : binCols) {
                if (globalUb[col] - globalLb[col] <= 1e-9) {
                    continue;
                }
                double x = curPrimal[col];
                double fw = fixedWeights[col];
                if (fw > 1e-9 && x > binaryIntTol && x < 1.0 - binaryIntTol) {
                    hasReweightableFrac = true;
                    reweightedCost[col] = fw / (x + irlpDelta);
                } else if (fw > 1e-9 && x <= binaryIntTol) {
                    reweightedCost[col] = fw / irlpDelta;
                }
            }
            if (!hasReweightableFrac) {
                break;
            }
            irlpRounds++;
            SolveResult rRes = solveShifted(program, reweightedCost, globalLb, globalUb, curBasis, budget, scratch);
            lpSolves++;
            totalPivots += rRes.pivots();
            if (rRes.status() != Status.optimal) {
                break;
            }
            curPrimal = unshiftPrimal(rRes.primal(), globalLb);
            curBasis = rRes.basis();
            int frac = countFractionalBinaries(program, curPrimal);
            if (frac == 0) {
                double trueObj = program.evaluateTrueObjective(curPrimal);
                if (trueObj < bestIncumbentObj) {
                    bestIncumbentObj = trueObj;
                    bestIncumbentPrimal = snapBinaries(program, curPrimal);
                    bestIncumbentDual = rRes.dual();
                    bestIncumbentBasis = curBasis;
                    bestIncumbentSupportHash = activeBinarySupportHash(program, bestIncumbentPrimal);
                    if (!applyReducedCostFixingAndPropagation(
                        program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                    )) {
                        domainClosedByRcFixing = true;
                    }
                }
                break;
            }
            long supportHash = activeBinarySupportHash(program, curPrimal);
            if ((round > 0 && supportHash == prevSupportHash)
                    || (bestIncumbentPrimal != null && supportHash == bestIncumbentSupportHash)) {
                break;
            }
            prevSupportHash = supportHash;
            if (bestIncumbentPrimal != null) {
                double activeFixedSum = 0.0;
                for (int col : binCols) {
                    if (curPrimal[col] > activeBinaryProbeTol) {
                        activeFixedSum += fixedWeights[col];
                    }
                }
                if (activeFixedSum >= bestIncumbentObj - 1e-6) {
                    continue;
                }
            }
            double prevBestObj = bestIncumbentObj;
            ProbeResult probe = probeRoundedIncumbent(program, baseCost, globalLb, globalUb, curPrimal, curBasis, budget, scratch);
            lpSolves += probe.lpSolves;
            totalPivots += probe.pivots;
            if (probe.feasible && probe.objective < bestIncumbentObj) {
                bestIncumbentObj = probe.objective;
                bestIncumbentPrimal = probe.primal;
                bestIncumbentDual = probe.dual;
                bestIncumbentBasis = probe.basis;
                bestIncumbentSupportHash = activeBinarySupportHash(program, probe.primal);
                if (!applyReducedCostFixingAndPropagation(
                    program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                )) {
                    domainClosedByRcFixing = true;
                }
            }
            if (round >= 1
                    && bestIncumbentPrimal != null
                    && prevBestObj - bestIncumbentObj <= 1e-4 * Math.max(1.0, Math.abs(prevBestObj))
                    && binCols.length >= 24) {
                break;
            }
        }

        // 2c. Witness-skeleton restricted-subspace probe ONLY if IRLP failed to find an incumbent
        // or activated strictly more facilities than the witness skeleton (avoids cold-start lockout
        // whenever IRLP already converged cleanly!).
        int[] prefBinCols = program.preferredIncumbentBinaryColsUnsafe();
        boolean needWitnessProbe = bestIncumbentPrimal == null;
        if (bestIncumbentPrimal != null && prefBinCols.length > 0 && !domainClosedByRcFixing) {
            int incActive = 0;
            for (int col : binCols) {
                if (bestIncumbentPrimal[col] > 0.5) {
                    incActive++;
                }
            }
            if (incActive > prefBinCols.length + 2) {
                needWitnessProbe = true;
            }
        }
        if (needWitnessProbe
                && !domainClosedByRcFixing
                && prefBinCols.length > 0
                && (budget == null || (!budget.isHardTimeExceeded() && !budget.workCapHit()))) {
            double[] witLb = globalLb.clone();
            double[] witUb = globalUb.clone();
            for (int col : binCols) {
                if (witUb[col] - witLb[col] > 1e-9) {
                    witLb[col] = 0.0;
                    witUb[col] = 0.0;
                }
            }
            for (int col : prefBinCols) {
                if (globalUb[col] >= 1.0 - 1e-9) {
                    witLb[col] = globalLb[col];
                    witUb[col] = globalUb[col];
                }
            }
            SolveResult wRes = solveShifted(program, baseCost, witLb, witUb, rootBasis, budget, scratch);
            lpSolves++;
            totalPivots += wRes.pivots();
            if (wRes.status() == Status.optimal) {
                double[] wPrimal = unshiftPrimal(wRes.primal(), witLb);
                if (countFractionalBinaries(program, wPrimal) == 0) {
                    double[] snapped = snapBinaries(program, wPrimal);
                    double wObj = program.evaluateTrueObjective(snapped);
                    if (wObj < bestIncumbentObj) {
                        bestIncumbentObj = wObj;
                        bestIncumbentPrimal = snapped;
                        bestIncumbentDual = wRes.dual();
                        bestIncumbentBasis = wRes.basis();
                        if (!applyReducedCostFixingAndPropagation(
                            program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                        )) {
                            domainClosedByRcFixing = true;
                        }
                    }
                } else {
                    ProbeResult wProbe = probeRoundedIncumbent(
                        program, baseCost, witLb, witUb, wPrimal, wRes.basis(), budget, scratch
                    );
                    lpSolves += wProbe.lpSolves;
                    totalPivots += wProbe.pivots;
                    if (wProbe.feasible && wProbe.objective < bestIncumbentObj) {
                        bestIncumbentObj = wProbe.objective;
                        bestIncumbentPrimal = wProbe.primal;
                        bestIncumbentDual = wProbe.dual;
                        bestIncumbentBasis = wProbe.basis;
                        if (!applyReducedCostFixingAndPropagation(
                            program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                        )) {
                            domainClosedByRcFixing = true;
                        }
                    }
                }
            }
        }

        // 2d. Immediate round-up incumbent probe ONLY if we still lack an incumbent.
        if (bestIncumbentPrimal == null && (budget == null || (!budget.isHardTimeExceeded() && !budget.workCapHit()))) {
            ProbeResult probe = probeRoundedIncumbent(program, baseCost, globalLb, globalUb, rootPrimal, rootBasis, budget, scratch);
            lpSolves += probe.lpSolves;
            totalPivots += probe.pivots;
            if (probe.feasible && probe.objective < bestIncumbentObj) {
                bestIncumbentObj = probe.objective;
                bestIncumbentPrimal = probe.primal;
                bestIncumbentDual = probe.dual;
                bestIncumbentBasis = probe.basis;
                if (!applyReducedCostFixingAndPropagation(
                    program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                )) {
                    domainClosedByRcFixing = true;
                }
            }
        }

        // If IRLP or Reduced-Cost Fixing already closed the optimality gap, prune any dead indicators and return!
        if (!rootIndicatorSaturated
                && bestIncumbentPrimal != null
                && (domainClosedByRcFixing
                        || bestIncumbentObj <= rootLowerBound + optimalityGapTol * Math.max(1.0, Math.abs(rootLowerBound)))) {
            ProbeResult pruned = pruneUnusedIndicators(
                program, baseCost, baseLb, baseUb, bestIncumbentPrimal, bestIncumbentDual, bestIncumbentBasis, budget, scratch
            );
            lpSolves += pruned.lpSolves;
            totalPivots += pruned.pivots;
            if (pruned.feasible) {
                bestIncumbentObj = pruned.objective;
                bestIncumbentPrimal = pruned.primal;
                bestIncumbentDual = pruned.dual;
                bestIncumbentBasis = pruned.basis;
            }
            long micros = (System.nanoTime() - t0) / 1_000L;
            return new MipSolveResult(
                MipSolveResult.Status.optimal,
                bestIncumbentObj,
                bestIncumbentPrimal,
                bestIncumbentDual,
                bestIncumbentBasis,
                lpSolves,
                totalPivots,
                irlpRounds,
                0,
                0,
                micros,
                id,
                ""
            );
        }

        // 4. Light best-first Branch-and-Bound ONLY on the remaining free fractional 0-1 variables.
        int freeBinCount = 0;
        for (int col : binCols) {
            if (globalUb[col] - globalLb[col] > 1e-9) {
                freeBinCount++;
            }
        }
        boolean skipBranchForLargeTightIncumbent = bestIncumbentPrimal != null
                && freeBinCount >= 24
                && bestIncumbentObj <= rootLowerBound * 1.02 + 1.0;
        PriorityQueue<BranchNode> openNodes = new PriorityQueue<>(
            Comparator.comparingDouble(BranchNode::parentLowerBound)
        );
        int rootBranchCol = skipBranchForLargeTightIncumbent
                ? -1
                : selectBranchBinary(program, rootPrimal, globalLb, globalUb);
        if (rootBranchCol >= 0 && maxBranchNodes > 0) {
            enqueueChildren(program, openNodes, rootLowerBound, globalLb, globalUb, rootBranchCol, rootBasis);
        }

        boolean provenOptimal = !skipBranchForLargeTightIncumbent && openNodes.isEmpty();
        boolean anyUnresolvedNode = skipBranchForLargeTightIncumbent;
        while (!openNodes.isEmpty() && branchNodes < maxBranchNodes && !domainClosedByRcFixing) {
            if (budget != null
                    && (budget.isHardTimeExceeded()
                            || budget.workCapHit()
                            || (bestIncumbentPrimal != null && budget.isSoftTimeExceeded()))) {
                anyUnresolvedNode = true;
                break;
            }
            BranchNode node = openNodes.poll();
            if (!rootIndicatorSaturated
                    && node.parentLowerBound() >= bestIncumbentObj - optimalityGapTol * Math.max(1.0, Math.abs(bestIncumbentObj))) {
                provenOptimal = !anyUnresolvedNode;
                break;
            }
            // Apply any tightened global reduced-cost-fixed bounds before spending an LP solve!
            if (!tightenNodeWithGlobalBounds(node.lower(), node.upper(), globalLb, globalUb)) {
                continue;
            }
            branchNodes++;
            SolveResult nRes = solveShifted(program, baseCost, node.lower(), node.upper(), node.warmStart(), budget, scratch);
            lpSolves++;
            totalPivots += nRes.pivots();
            if (nRes.status() != Status.optimal) {
                if (nRes.status() != Status.infeasible) {
                    anyUnresolvedNode = true;
                }
                continue;
            }
            double[] nPrimal = unshiftPrimal(nRes.primal(), node.lower());
            double nObj = program.evaluateTrueObjective(nPrimal);
            if (nObj >= bestIncumbentObj - optimalityGapTol * Math.max(1.0, Math.abs(bestIncumbentObj))) {
                continue;
            }
            int branchCol = selectBranchBinary(program, nPrimal, node.lower(), node.upper());
            if (branchCol < 0) {
                bestIncumbentObj = nObj;
                bestIncumbentPrimal = snapBinaries(program, nPrimal);
                bestIncumbentDual = nRes.dual();
                bestIncumbentBasis = nRes.basis();
                if (!applyReducedCostFixingAndPropagation(
                    program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                )) {
                    domainClosedByRcFixing = true;
                }
                continue;
            }
            // Cheap incumbent probe on early nodes (or all nodes for small <=16-binary MIPs) to tighten upper bound.
            if (branchNodes <= 6 || binCols.length <= 16) {
                ProbeResult probe = probeRoundedIncumbent(
                    program, baseCost, node.lower(), node.upper(), nPrimal, nRes.basis(), budget, scratch
                );
                lpSolves += probe.lpSolves;
                totalPivots += probe.pivots;
                if (probe.feasible && probe.objective < bestIncumbentObj) {
                    bestIncumbentObj = probe.objective;
                    bestIncumbentPrimal = probe.primal;
                    bestIncumbentDual = probe.dual;
                    bestIncumbentBasis = probe.basis;
                    if (!applyReducedCostFixingAndPropagation(
                        program, rootPrimal, rootBinReducedCosts, rootLowerBound, bestIncumbentObj, globalLb, globalUb
                    )) {
                        domainClosedByRcFixing = true;
                    }
                }
            }
            if (!domainClosedByRcFixing
                    && nObj < bestIncumbentObj - optimalityGapTol * Math.max(1.0, Math.abs(bestIncumbentObj))) {
                enqueueChildren(program, openNodes, nObj, node.lower(), node.upper(), branchCol, nRes.basis());
            }
        }
        if ((openNodes.isEmpty() || domainClosedByRcFixing) && !anyUnresolvedNode && !rootIndicatorSaturated) {
            provenOptimal = true;
        }

        if (bestIncumbentPrimal != null) {
            ProbeResult pruned = pruneUnusedIndicators(
                program, baseCost, baseLb, baseUb, bestIncumbentPrimal, bestIncumbentDual, bestIncumbentBasis, budget, scratch
            );
            lpSolves += pruned.lpSolves;
            totalPivots += pruned.pivots;
            if (pruned.feasible) {
                bestIncumbentObj = pruned.objective;
                bestIncumbentPrimal = pruned.primal;
                bestIncumbentDual = pruned.dual;
                bestIncumbentBasis = pruned.basis;
            }
            long micros = (System.nanoTime() - t0) / 1_000L;
            return new MipSolveResult(
                provenOptimal ? MipSolveResult.Status.optimal : MipSolveResult.Status.feasibleHeuristic,
                bestIncumbentObj,
                bestIncumbentPrimal,
                bestIncumbentDual,
                bestIncumbentBasis,
                lpSolves,
                totalPivots,
                irlpRounds,
                branchNodes,
                0,
                micros,
                id,
                provenOptimal ? "" : "branch_limit_reached_returning_incumbent"
            );
        }
        long micros = (System.nanoTime() - t0) / 1_000L;

        // If every B&B branch proved infeasible (possible when root LP had fractional binary infeasibility):
        if (provenOptimal) {
            return new MipSolveResult(
                MipSolveResult.Status.infeasible,
                Double.NaN,
                new double[program.numCols()],
                rootDual,
                rootBasis,
                lpSolves,
                totalPivots,
                irlpRounds,
                branchNodes,
                rootFrac,
                micros,
                id,
                "mip_infeasible"
            );
        }

        return new MipSolveResult(
            MipSolveResult.Status.feasibleHeuristic,
            rootLowerBound,
            rootPrimal,
            rootDual,
            rootBasis,
            lpSolves,
            totalPivots,
            irlpRounds,
            branchNodes,
            rootFrac,
            micros,
            id,
            "returning_fractional_relaxation_fallback"
        );
    }

    private static boolean hasSaturatedIndicatorGate(MipProgram program, double[] primal) {
        for (IndicatorGate gate : program.indicatorGates()) {
            if (primal[gate.binaryCol()] >= 1.0 - 1e-6) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable MipSolveResult solveIndicatorAllOnFallback(
        MipProgram program,
        double[] baseCost,
        double[] baseLb,
        double[] baseUb,
        int[] binCols,
        double[] fixedWeights,
        @Nullable WorkBudget budget,
        long t0,
        int lpSolvesSoFar,
        int pivotsSoFar,
        @Nullable SolverScratch scratch
    ) {
        int lpSolves = lpSolvesSoFar;
        int totalPivots = pivotsSoFar;
        double[] fixLb = baseLb.clone();
        double[] fixUb = baseUb.clone();
        for (int col : binCols) {
            if (baseUb[col] >= 1.0 - 1e-9) {
                fixLb[col] = 1.0;
                fixUb[col] = 1.0;
            }
        }
        SolveResult res = solveShifted(program, baseCost, fixLb, fixUb, null, budget, scratch);
        lpSolves++;
        totalPivots += res.pivots();
        if (res.status() != Status.optimal) {
            return null;
        }
        double[] bestPrimal = snapBinaries(program, unshiftPrimal(res.primal(), fixLb));
        double bestObj = program.evaluateTrueObjective(bestPrimal);
        double[] bestDual = res.dual();
        WarmStartBasis bestBasis = res.basis();

        // Greedily try turning OFF up to 12 expensive gates in descending fixed-cost order FIRST
        // (so high-fixed-cost gates with low variable cost cannot steal flow from cheaper facilities),
        // then batch-prune all remaining dead indicators in 1-2 waves!
        List<IndicatorGate> orderedGates = new ArrayList<>(program.indicatorGates());
        orderedGates.sort(Comparator.comparingDouble((IndicatorGate g) -> fixedWeights[g.binaryCol()]).reversed());
        int greedyTrials = 0;
        for (IndicatorGate gate : orderedGates) {
            if (greedyTrials >= 12 || (budget != null && (budget.isHardTimeExceeded() || budget.workCapHit()))) {
                break;
            }
            int bCol = gate.binaryCol();
            if (fixLb[bCol] < 0.5 || baseLb[bCol] > 0.5) {
                continue;
            }
            boolean anyActive = false;
            for (int cCol : gate.controlledColsUnsafe()) {
                if (bestPrimal[cCol] > 1e-9) {
                    anyActive = true;
                    break;
                }
            }
            if (anyActive && fixedWeights[bCol] <= 0.0) {
                continue;
            }
            greedyTrials++;
            double[] tryLb = fixLb.clone();
            double[] tryUb = fixUb.clone();
            tryLb[bCol] = 0.0;
            tryUb[bCol] = 0.0;
            SolveResult dropRes = solveShifted(program, baseCost, tryLb, tryUb, bestBasis, budget, scratch);
            lpSolves++;
            totalPivots += dropRes.pivots();
            if (dropRes.status() == Status.optimal) {
                double[] dropPrimal = snapBinaries(program, unshiftPrimal(dropRes.primal(), tryLb));
                double dropObj = program.evaluateTrueObjective(dropPrimal);
                if (dropObj < bestObj - 1e-9) {
                    fixLb = tryLb;
                    fixUb = tryUb;
                    bestPrimal = dropPrimal;
                    bestObj = dropObj;
                    bestDual = dropRes.dual();
                    bestBasis = dropRes.basis();
                }
            }
        }
        ProbeResult batchPruned = pruneUnusedIndicators(
            program, baseCost, baseLb, baseUb, bestPrimal, bestDual, bestBasis, budget, scratch
        );
        lpSolves += batchPruned.lpSolves;
        totalPivots += batchPruned.pivots;
        if (batchPruned.feasible && batchPruned.objective < bestObj) {
            bestPrimal = batchPruned.primal;
            bestObj = batchPruned.objective;
            bestDual = batchPruned.dual;
            bestBasis = batchPruned.basis;
        }

        long micros = (System.nanoTime() - t0) / 1_000L;
        return new MipSolveResult(
            MipSolveResult.Status.feasibleHeuristic,
            bestObj,
            bestPrimal,
            bestDual,
            bestBasis,
            lpSolves,
            totalPivots,
            0,
            0,
            0,
            micros,
            id,
            "indicator_all_on_incumbent"
        );
    }

    private record ProbeResult(
        boolean feasible,
        double objective,
        double[] primal,
        double[] dual,
        @Nullable WarmStartBasis basis,
        int lpSolves,
        int pivots
    ) {}

    /**
     * Iterative round-up incumbent probe: fixes active fractional binaries ({@code > 1e-8}) to {@code 1}
     * while leaving inactive binaries free so transitive sub-machine dependencies can activate cleanly,
     * then locks all remaining inactive binaries to {@code 0} for an exact integer-binary incumbent.
     */
    private static ProbeResult probeRoundedIncumbent(
        MipProgram program,
        double[] baseCost,
        double[] lb,
        double[] ub,
        double[] candidatePrimal,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch
    ) {
        double[] fixedLb = lb.clone();
        double[] fixedUb = ub.clone();
        double[] curPrimal = candidatePrimal;
        WarmStartBasis curBasis = warmStart;
        int totalSolves = 0;
        int totalPivots = 0;

        for (int round = 0; round < 5; round++) {
            boolean newlyFixed = false;
            for (int col : program.binaryVarColsUnsafe()) {
                if (fixedUb[col] - fixedLb[col] <= 1e-9) {
                    continue;
                }
                if (curPrimal[col] > activeBinaryProbeTol) {
                    fixedLb[col] = 1.0;
                    fixedUb[col] = 1.0;
                    newlyFixed = true;
                }
            }
            for (IndicatorGate gate : program.indicatorGates()) {
                int bCol = gate.binaryCol();
                if (fixedUb[bCol] - fixedLb[bCol] <= 1e-9) {
                    continue;
                }
                if (hasActiveControlledCol(gate, curPrimal)) {
                    fixedLb[bCol] = 1.0;
                    fixedUb[bCol] = 1.0;
                    newlyFixed = true;
                }
            }
            if (!newlyFixed && countFractionalBinaries(program, curPrimal) == 0) {
                double[] snapped = snapBinaries(program, curPrimal);
                return new ProbeResult(
                    true,
                    program.evaluateTrueObjective(snapped),
                    snapped,
                    new double[program.numRows()],
                    curBasis,
                    totalSolves,
                    totalPivots
                );
            }
            SolveResult res = solveShifted(program, baseCost, fixedLb, fixedUb, curBasis, budget, scratch);
            totalSolves++;
            totalPivots += res.pivots();
            if (res.status() != Status.optimal) {
                return new ProbeResult(false, Double.POSITIVE_INFINITY, new double[0], res.dual(), res.basis(), totalSolves, totalPivots);
            }
            curPrimal = unshiftPrimal(res.primal(), fixedLb);
            curBasis = res.basis();
            if (countFractionalBinaries(program, curPrimal) == 0) {
                double[] snapped = snapBinaries(program, curPrimal);
                return new ProbeResult(
                    true,
                    program.evaluateTrueObjective(snapped),
                    snapped,
                    res.dual(),
                    curBasis,
                    totalSolves,
                    totalPivots
                );
            }
        }
        // Final lock: set any still-inactive binary to 0 (activating any gate with live controlled flow).
        for (IndicatorGate gate : program.indicatorGates()) {
            int bCol = gate.binaryCol();
            if (fixedUb[bCol] - fixedLb[bCol] > 1e-9 && hasActiveControlledCol(gate, curPrimal)) {
                fixedLb[bCol] = 1.0;
                fixedUb[bCol] = 1.0;
            }
        }
        for (int col : program.binaryVarColsUnsafe()) {
            if (fixedUb[col] - fixedLb[col] <= 1e-9) {
                continue;
            }
            if (curPrimal[col] > activeBinaryProbeTol) {
                fixedLb[col] = 1.0;
                fixedUb[col] = 1.0;
            } else {
                fixedLb[col] = 0.0;
                fixedUb[col] = 0.0;
            }
        }
        SolveResult finalRes = solveShifted(program, baseCost, fixedLb, fixedUb, curBasis, budget, scratch);
        totalSolves++;
        totalPivots += finalRes.pivots();
        if (finalRes.status() != Status.optimal) {
            return new ProbeResult(false, Double.POSITIVE_INFINITY, new double[0], finalRes.dual(), finalRes.basis(), totalSolves, totalPivots);
        }
        double[] primal = snapBinaries(program, unshiftPrimal(finalRes.primal(), fixedLb));
        double[] bestDual = finalRes.dual();
        WarmStartBasis bestBasis = finalRes.basis();

        // Exact dead-indicator cleanup (<= 2 passes): if an indicator binary y_b was fixed ON during
        // rounding but ended up with ZERO active controlled columns (e.g. flow shifted once another
        // facility's cap released), turning all such unused y_b OFF in one batch LP eliminates phantom
        // unused ProvisionMachineSteps and their entire upstream build trees while improving objective!
        for (int cleanPass = 0; cleanPass < 2; cleanPass++) {
            boolean[] binHasActiveGate = new boolean[program.numCols()];
            for (IndicatorGate gate : program.indicatorGates()) {
                int bCol = gate.binaryCol();
                if (!binHasActiveGate[bCol] && hasActiveControlledCol(gate, primal)) {
                    binHasActiveGate[bCol] = true;
                }
            }
            boolean anyDead = false;
            for (IndicatorGate gate : program.indicatorGates()) {
                int bCol = gate.binaryCol();
                if (fixedLb[bCol] > 0.5 && lb[bCol] <= 1e-9 && !binHasActiveGate[bCol]) {
                    fixedLb[bCol] = 0.0;
                    fixedUb[bCol] = 0.0;
                    anyDead = true;
                }
            }
            if (!anyDead) {
                break;
            }
            SolveResult cleanRes = solveShifted(program, baseCost, fixedLb, fixedUb, bestBasis, budget, scratch);
            totalSolves++;
            totalPivots += cleanRes.pivots();
            if (cleanRes.status() != Status.optimal) {
                break;
            }
            primal = snapBinaries(program, unshiftPrimal(cleanRes.primal(), fixedLb));
            bestDual = cleanRes.dual();
            bestBasis = cleanRes.basis();
        }

        return new ProbeResult(
            true,
            program.evaluateTrueObjective(primal),
            primal,
            bestDual,
            bestBasis,
            totalSolves,
            totalPivots
        );
    }

    /**
     * Exact fixed-point dead-indicator cleanup: iteratively turns OFF any active indicator binary
     * {@code y_b == 1} whose controlled branch columns are ALL zero, cascading through transitive
     * sub-machine build trees in one warm-started LP per wave until zero phantom facilities remain.
     */
    private static ProbeResult pruneUnusedIndicators(
        MipProgram program,
        double[] baseCost,
        double[] baseLb,
        double[] baseUb,
        double[] incumbentPrimal,
        double[] incumbentDual,
        @Nullable WarmStartBasis incumbentBasis,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch
    ) {
        List<IndicatorGate> gates = program.indicatorGates();
        if (gates.isEmpty()) {
            return new ProbeResult(false, Double.POSITIVE_INFINITY, incumbentPrimal, incumbentDual, incumbentBasis, 0, 0);
        }
        boolean[] initActive = new boolean[program.numCols()];
        for (IndicatorGate gate : gates) {
            int bCol = gate.binaryCol();
            if (!initActive[bCol] && hasActiveControlledCol(gate, incumbentPrimal)) {
                initActive[bCol] = true;
            }
        }
        boolean anyInitialDead = false;
        for (IndicatorGate gate : gates) {
            int bCol = gate.binaryCol();
            if (incumbentPrimal[bCol] > 0.5 && baseLb[bCol] <= 1e-9 && !initActive[bCol]) {
                anyInitialDead = true;
                break;
            }
        }
        if (!anyInitialDead) {
            return new ProbeResult(false, Double.POSITIVE_INFINITY, incumbentPrimal, incumbentDual, incumbentBasis, 0, 0);
        }
        double[] fixedLb = baseLb.clone();
        double[] fixedUb = baseUb.clone();
        for (int col : program.binaryVarColsUnsafe()) {
            if (incumbentPrimal[col] > 0.5) {
                fixedLb[col] = 1.0;
                fixedUb[col] = 1.0;
            } else {
                fixedLb[col] = 0.0;
                fixedUb[col] = 0.0;
            }
        }
        double[] primal = incumbentPrimal;
        double[] bestDual = incumbentDual;
        WarmStartBasis bestBasis = incumbentBasis;
        int totalSolves = 0;
        int totalPivots = 0;
        boolean updated = false;
        for (int pass = 0; pass < 8; pass++) {
            if (budget != null && (budget.isHardTimeExceeded() || budget.workCapHit())) {
                break;
            }
            boolean[] binActive = new boolean[program.numCols()];
            for (IndicatorGate gate : gates) {
                int bCol = gate.binaryCol();
                if (!binActive[bCol] && hasActiveControlledCol(gate, primal)) {
                    binActive[bCol] = true;
                }
            }
            boolean anyDead = false;
            for (IndicatorGate gate : gates) {
                int bCol = gate.binaryCol();
                if (fixedLb[bCol] > 0.5 && baseLb[bCol] <= 1e-9 && !binActive[bCol]) {
                    fixedLb[bCol] = 0.0;
                    fixedUb[bCol] = 0.0;
                    anyDead = true;
                }
            }
            if (!anyDead) {
                break;
            }
            SolveResult cleanRes = solveShifted(program, baseCost, fixedLb, fixedUb, bestBasis, budget, scratch);
            totalSolves++;
            totalPivots += cleanRes.pivots();
            if (cleanRes.status() != Status.optimal) {
                break;
            }
            primal = snapBinaries(program, unshiftPrimal(cleanRes.primal(), fixedLb));
            bestDual = cleanRes.dual();
            bestBasis = cleanRes.basis();
            updated = true;
        }
        if (!updated) {
            return new ProbeResult(false, Double.POSITIVE_INFINITY, incumbentPrimal, incumbentDual, incumbentBasis, totalSolves, totalPivots);
        }
        return new ProbeResult(
            true,
            program.evaluateTrueObjective(primal),
            primal,
            bestDual,
            bestBasis,
            totalSolves,
            totalPivots
        );
    }

    private static double[] computeBinaryReducedCosts(
        MipProgram program,
        double[] baseCost,
        double[] dual,
        int[] binCols
    ) {
        int[] colStart = program.colStartUnsafe();
        int[] rowIdx = program.rowIdxUnsafe();
        double[] values = program.valuesUnsafe();
        double[] rc = new double[binCols.length];
        for (int i = 0; i < binCols.length; i++) {
            int col = binCols[i];
            double dot = 0.0;
            int s = colStart[col];
            int e = colStart[col + 1];
            for (int p = s; p < e; p++) {
                dot += values[p] * dual[rowIdx[p]];
            }
            rc[i] = baseCost[col] - dot;
        }
        return rc;
    }

    /**
     * Lossless Reduced-Cost Fixing + Facility Implication Domain Propagation.
     *
     * <p>Using valid root dual reduced costs {@code d_j = c_j - pi^T A_j}:
     * <ul>
     *     <li>If {@code x_j = 0} and {@code z_LP + d_j > z_UB + tol}, permanently fixes {@code y_j = 0}
     *         (cascading indicator shutdown to all controlled columns).</li>
     *     <li>If {@code x_j = 1} and {@code z_LP - d_j > z_UB + tol}, permanently fixes {@code y_j = 1}
     *         (opening release slack and propagating upstream required facilities).</li>
     * </ul>
     *
     * @return {@code true} if domain remains feasible, {@code false} if domain contradiction proves
     *         no integer solution strictly better than {@code bestIncumbentObj} exists.
     */
    private static boolean applyReducedCostFixingAndPropagation(
        MipProgram program,
        double[] rootPrimal,
        double @Nullable [] rootBinReducedCosts,
        double rootLowerBound,
        double bestIncumbentObj,
        double[] globalLb,
        double[] globalUb
    ) {
        if (rootBinReducedCosts == null || !Double.isFinite(bestIncumbentObj)) {
            return true;
        }
        double gap = bestIncumbentObj - rootLowerBound;
        if (gap < 0.0) {
            return true;
        }
        double tol = 1e-5 * Math.max(1.0, Math.abs(bestIncumbentObj));
        int[] binCols = program.binaryVarColsUnsafe();
        boolean anyFixed = false;
        for (int i = 0; i < binCols.length; i++) {
            int col = binCols[i];
            if (globalUb[col] - globalLb[col] <= 1e-9) {
                continue;
            }
            double x = rootPrimal[col];
            double dj = rootBinReducedCosts[i];
            if (x <= 1e-7 && dj > gap + tol) {
                globalUb[col] = 0.0;
                anyFixed = true;
            } else if (x >= 1.0 - 1e-7 && -dj > gap + tol) {
                globalLb[col] = 1.0;
                anyFixed = true;
            }
        }
        if (!anyFixed) {
            return true;
        }
        return propagateFacilityImplications(program, globalLb, globalUb);
    }

    /**
     * Exact 0-1 domain propagation over {@link IndicatorGate}s:
     * <ul>
     *     <li>{@code y_b = 0 => releaseSlack = 0, controlledCols = 0}</li>
     *     <li>{@code y_b = 1 => releaseSlack = +Inf}</li>
     * </ul>
     *
     * @return {@code false} if any bound becomes contradictory ({@code lb > ub}).
     */
    private static boolean propagateFacilityImplications(MipProgram program, double[] lb, double[] ub) {
        List<IndicatorGate> gates = program.indicatorGates();
        if (gates.isEmpty()) {
            return true;
        }
        for (int pass = 0; pass < 3; pass++) {
            boolean changed = false;
            for (int gi = 0, gsz = gates.size(); gi < gsz; gi++) {
                IndicatorGate gate = gates.get(gi);
                int bCol = gate.binaryCol();
                if (lb[bCol] > ub[bCol] + 1e-9) {
                    return false;
                }
                if (ub[bCol] <= 1e-9) {
                    int rel = gate.releaseSlackCol();
                    if (rel >= 0 && ub[rel] > lb[rel] + 1e-12) {
                        ub[rel] = lb[rel];
                        changed = true;
                    }
                    for (int cCol : gate.controlledColsUnsafe()) {
                        if (lb[cCol] > 1e-9) {
                            return false;
                        }
                        if (ub[cCol] > lb[cCol] + 1e-12) {
                            ub[cCol] = lb[cCol];
                            changed = true;
                        }
                    }
                } else if (lb[bCol] >= 1.0 - 1e-9) {
                    int rel = gate.releaseSlackCol();
                    if (rel >= 0 && !Double.isInfinite(ub[rel])) {
                        ub[rel] = Double.POSITIVE_INFINITY;
                        changed = true;
                    }
                }
            }
            if (!changed) {
                break;
            }
        }
        return true;
    }

    private static boolean tightenNodeWithGlobalBounds(
        double[] nodeLb,
        double[] nodeUb,
        double[] globalLb,
        double[] globalUb
    ) {
        for (int j = 0; j < nodeLb.length; j++) {
            if (globalLb[j] > nodeLb[j]) {
                nodeLb[j] = globalLb[j];
            }
            if (globalUb[j] < nodeUb[j]) {
                nodeUb[j] = globalUb[j];
            }
            if (nodeLb[j] > nodeUb[j] + 1e-9) {
                return false;
            }
        }
        return true;
    }

    private static void enqueueChildren(
        MipProgram program,
        PriorityQueue<BranchNode> queue,
        double parentLb,
        double[] lb,
        double[] ub,
        int branchCol,
        @Nullable WarmStartBasis basis
    ) {
        // Branch 0: x_branchCol = 0
        if (lb[branchCol] <= 1e-9) {
            double[] lb0 = lb.clone();
            double[] ub0 = ub.clone();
            lb0[branchCol] = 0.0;
            ub0[branchCol] = 0.0;
            if (propagateFacilityImplications(program, lb0, ub0)) {
                queue.add(new BranchNode(parentLb, lb0, ub0, basis));
            }
        }

        // Branch 1: x_branchCol = 1
        if (ub[branchCol] >= 1.0 - 1e-9) {
            double[] lb1 = lb.clone();
            double[] ub1 = ub.clone();
            lb1[branchCol] = 1.0;
            ub1[branchCol] = 1.0;
            if (propagateFacilityImplications(program, lb1, ub1)) {
                queue.add(new BranchNode(parentLb, lb1, ub1, basis));
            }
        }
    }

    private static int selectBranchBinary(
        MipProgram program,
        double[] primal,
        double[] lb,
        double[] ub
    ) {
        int bestCol = -1;
        double bestScore = -1.0;
        double[] fixedWeights = program.fixedChargeWeightsUnsafe();
        for (int col : program.binaryVarColsUnsafe()) {
            if (ub[col] - lb[col] <= 1e-9) {
                continue;
            }
            double x = primal[col];
            double frac = Math.min(x, 1.0 - x);
            if (frac <= binaryIntTol) {
                continue;
            }
            double weight = Math.max(1.0, fixedWeights[col]);
            double score = frac * weight;
            if (score > bestScore) {
                bestScore = score;
                bestCol = col;
            }
        }
        if (bestCol < 0) {
            for (IndicatorGate gate : program.indicatorGates()) {
                int bCol = gate.binaryCol();
                if (ub[bCol] - lb[bCol] > 1e-9
                        && primal[bCol] < 1.0 - binaryIntTol
                        && hasActiveControlledCol(gate, primal)) {
                    return bCol;
                }
            }
        }
        return bestCol;
    }

    private static int countFractionalBinaries(MipProgram program, double[] primal) {
        int count = 0;
        for (int col : program.binaryVarColsUnsafe()) {
            double x = primal[col];
            if (x > binaryIntTol && x < 1.0 - binaryIntTol) {
                count++;
            }
        }
        for (IndicatorGate gate : program.indicatorGates()) {
            int bCol = gate.binaryCol();
            double x = primal[bCol];
            if (x <= binaryIntTol && hasActiveControlledCol(gate, primal)) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasActiveControlledCol(IndicatorGate gate, double[] primal) {
        for (int cCol : gate.controlledColsUnsafe()) {
            if (primal[cCol] > 1e-9) {
                return true;
            }
        }
        return false;
    }

    private static long activeBinarySupportHash(MipProgram program, double[] primal) {
        long h = 1469598103934665603L;
        for (int col : program.binaryVarColsUnsafe()) {
            if (primal[col] > activeBinaryProbeTol) {
                h = (h ^ col) * 1099511628211L;
            }
        }
        return h;
    }

    private static double[] snapBinaries(MipProgram program, double[] primal) {
        double[] out = primal.clone();
        for (int col : program.binaryVarColsUnsafe()) {
            out[col] = out[col] >= 0.5 ? 1.0 : 0.0;
        }
        return out;
    }

    private static SolveResult solveShifted(
        MipProgram program,
        double[] cost,
        double[] lb,
        double[] ub,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch
    ) {
        ShiftedLp shifted = program.toShiftedLp(cost, lb, ub);
        WarmStartBasis adaptedWarm = adaptWarmBasisForFixedBinaries(program, warmStart, lb, ub);
        SolveResult res = RevisedSimplexSolver.solve(shifted.lp(), adaptedWarm, budget, scratch);
        // Only retry from cold start on numerical issues (NOT genuine Phase-I infeasibility, which
        // RevisedSimplexSolver already certifies after clean LU refactorization).
        if (adaptedWarm != null && res.status() == Status.numericalError) {
            res = RevisedSimplexSolver.solve(shifted.lp(), null, budget, scratch);
        }
        return res;
    }

    /**
     * Exact pivot-free basis repair when MIP probes/IRLP/B&amp;B fix basic indicator binaries
     * {@code y_b} to {@code 1.0}: swaps each fixed basic {@code y_b} out of the basis and promotes
     * its unit-vector activation slack {@code s_act} ({@code sum x_r - U_b y_b + s_act = 0}) into
     * that exact basis position, preserving 100% primal feasibility on Pivot 0 (zero Phase-I pivots!).
     */
    private static @Nullable WarmStartBasis adaptWarmBasisForFixedBinaries(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        double[] lb,
        double[] ub
    ) {
        if (warmStart == null || program.indicatorGates().isEmpty()) {
            return warmStart;
        }
        int m = program.numRows();
        int n = program.numCols();
        if (warmStart.numRows() != m || warmStart.numCols() != n) {
            return warmStart;
        }
        byte[] origStatus = warmStart.colStatus();
        boolean anySwapNeeded = false;
        for (IndicatorGate gate : program.indicatorGates()) {
            int bCol = gate.binaryCol();
            int sCol = gate.activationSlackCol();
            if (sCol >= 0
                    && lb[bCol] >= 1.0 - 1e-9
                    && ub[bCol] - lb[bCol] <= 1e-9
                    && origStatus[bCol] == RevisedSimplexSolver.statusBasic
                    && origStatus[sCol] != RevisedSimplexSolver.statusBasic) {
                anySwapNeeded = true;
                break;
            }
        }
        if (!anySwapNeeded) {
            return warmStart;
        }
        int[] basis = warmStart.basisCols().clone();
        byte[] status = origStatus.clone();
        int[] posOfCol = new int[n];
        Arrays.fill(posOfCol, -1);
        for (int i = 0; i < m; i++) {
            int c = basis[i];
            if (c >= 0 && c < n) {
                posOfCol[c] = i;
            }
        }
        for (IndicatorGate gate : program.indicatorGates()) {
            int bCol = gate.binaryCol();
            int sCol = gate.activationSlackCol();
            if (sCol >= 0
                    && lb[bCol] >= 1.0 - 1e-9
                    && ub[bCol] - lb[bCol] <= 1e-9
                    && status[bCol] == RevisedSimplexSolver.statusBasic
                    && status[sCol] != RevisedSimplexSolver.statusBasic) {
                int pos = posOfCol[bCol];
                if (pos >= 0) {
                    basis[pos] = sCol;
                    posOfCol[bCol] = -1;
                    posOfCol[sCol] = pos;
                    status[bCol] = RevisedSimplexSolver.statusFixed;
                    status[sCol] = RevisedSimplexSolver.statusBasic;
                }
            }
        }
        return new WarmStartBasis(m, n, basis, status);
    }

    private static double maxPrimalResidual(MipProgram program, double[] primal) {
        int m = program.numRows();
        int n = program.numCols();
        double[] ax = new double[m];
        int[] cs = program.colStartUnsafe();
        int[] ri = program.rowIdxUnsafe();
        double[] vals = program.valuesUnsafe();
        for (int j = 0; j < n; j++) {
            double x = primal[j];
            if (x != 0.0) {
                for (int p = cs[j]; p < cs[j + 1]; p++) {
                    ax[ri[p]] += vals[p] * x;
                }
            }
        }
        double[] rhs = program.rhsUnsafe();
        double max = 0.0;
        for (int i = 0; i < m; i++) {
            double d = Math.abs(ax[i] - rhs[i]);
            if (d > max) {
                max = d;
            }
        }
        return max;
    }

    private static double[] unshiftPrimal(double[] shiftedPrimal, double[] lb) {
        double[] out = new double[lb.length];
        for (int j = 0; j < lb.length; j++) {
            double v = shiftedPrimal[j] + lb[j];
            out[j] = v < 1e-12 ? 0.0 : v;
        }
        return out;
    }

    private static MipSolveResult.Status mapStatus(Status status) {
        return switch (status) {
            case optimal -> MipSolveResult.Status.optimal;
            case infeasible -> MipSolveResult.Status.infeasible;
            case unbounded -> MipSolveResult.Status.unbounded;
            case budgetExceeded -> MipSolveResult.Status.budgetExceeded;
            case numericalError -> MipSolveResult.Status.numericalError;
        };
    }
}
