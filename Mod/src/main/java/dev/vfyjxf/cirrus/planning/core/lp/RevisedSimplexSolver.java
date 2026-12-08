package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import org.jspecify.annotations.Nullable;

import java.lang.ref.SoftReference;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-Java sparse upper-bounded two-phase Revised Simplex solver.
 *
 * <p>Solves standard-form bounded linear programs:
 * <pre>
 *   min   c^T x
 *   s.t.  A x = b,   0 &lt;= x_j &lt;= u_j   (j = 0..n-1)
 * </pre>
 * with CSC sparse matrix storage, Ruiz power-of-2 row/column equilibration (zero mantissa rounding),
 * singleton-peeled sparse Markowitz LU factorization + bounded PFI eta updates, Devex steepest-edge
 * pricing with Harris two-pass ratio test, automatic Bland anti-cycling fallback, warm-start basis
 * reuse, Farkas infeasibility dual certificates, and exact zero-consumption ray detection.
 */
public final class RevisedSimplexSolver {

    public static final byte statusLower = 0;
    public static final byte statusUpper = 1;
    public static final byte statusBasic = 2;
    public static final byte statusFixed = 3;

    private static final double feasTol = 1e-7;
    private static final double dualTol = 1e-7;
    private static final double pivotTol = 1e-9;
    private static final double harrisTol = 1e-7;
    private static final double luPivotThreshold = 0.1;
    private static final double luZeroTol = 1e-14;
    private static final double stepDegenerateTol = 1e-12;
    private static final double phaseOneTol = 1e-6;
    private static final int blandTriggerDegeneratePivots = 250;
    private static final int budgetCheckMask = 31;

    private RevisedSimplexSolver() {}

    public enum Status {
        optimal,
        infeasible,
        unbounded,
        budgetExceeded,
        numericalError
    }

    public record SparseLpProblem(
        int numRows,
        int numCols,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] upperBound
    ) {
        public SparseLpProblem {
            if (numRows < 0 || numCols < 0) {
                throw new IllegalArgumentException("dimensions must be >= 0");
            }
            Objects.requireNonNull(colStart, "colStart");
            Objects.requireNonNull(rowIdx, "rowIdx");
            Objects.requireNonNull(values, "values");
            Objects.requireNonNull(rhs, "rhs");
            Objects.requireNonNull(cost, "cost");
            Objects.requireNonNull(upperBound, "upperBound");
            if (colStart.length != numCols + 1) {
                throw new IllegalArgumentException("colStart length must be numCols + 1");
            }
            if (rowIdx.length != values.length) {
                throw new IllegalArgumentException("rowIdx and values length mismatch");
            }
            if (rhs.length != numRows || cost.length != numCols || upperBound.length != numCols) {
                throw new IllegalArgumentException("vector length mismatch");
            }
        }
    }

    public record WarmStartBasis(int numRows, int numCols, int[] basisCols, byte[] colStatus) {
        public WarmStartBasis {
            basisCols = basisCols.clone();
            colStatus = colStatus.clone();
        }
    }

    public record SolveResult(
        Status status,
        double objective,
        double[] primal,
        double[] dual,
        double @Nullable [] ray,
        @Nullable WarmStartBasis basis,
        int pivots,
        double phaseOneObjective,
        double maxAbsBasic,
        String failureDetail
    ) {
        public SolveResult(
            Status status,
            double objective,
            double[] primal,
            double[] dual,
            double @Nullable [] ray,
            @Nullable WarmStartBasis basis,
            int pivots
        ) {
            this(status, objective, primal, dual, ray, basis, pivots, 0.0, 0.0, "");
        }

        public SolveResult(
            Status status,
            double objective,
            double[] primal,
            double[] dual,
            double @Nullable [] ray,
            @Nullable WarmStartBasis basis,
            int pivots,
            double phaseOneObjective,
            double maxAbsBasic
        ) {
            this(status, objective, primal, dual, ray, basis, pivots, phaseOneObjective, maxAbsBasic, "");
        }
    }

    public record RayResult(boolean found, double[] recipeWeights, double totalPositiveNet) {}

    /**
     * Reusable per-thread / per-MIP workspace caching sparse LU, equilibration, and SimplexState
     * buffers across LP solves of growing or matching dimensions (eliminates ~3.0 MB/solve of
     * transient primitive array allocations).
     */
    public static final class SolverScratch {
        private @Nullable SparseBasisLu lu;
        // Equilibration scratch
        int[] rowExp = new int[0];
        int[] colExp = new int[0];
        double[] rowScale = new double[0];
        double[] colScale = new double[0];
        double[] rowMax = new double[0];
        double[] sVal = new double[0];
        double[] sRhs = new double[0];
        double[] sUb = new double[0];
        int[] costExps = new int[0];
        double[] sCost = new double[0];
        // SimplexState scratch
        int[] artRow = new int[0];
        double[] artSign = new double[0];
        double[] artUb = new double[0];
        int[] basis = new int[0];
        byte[] status = new byte[0];
        double[] xB = new double[0];
        double[] pi = new double[0];
        double[] devexWeight = new double[0];
        double[] invSqrtDevex = new double[0];
        double[] phaseOneCostFactor = new double[0];
        boolean[] devexRef = new boolean[0];
        double[] workCol = new double[0];
        double[] ftranDir = new double[0];
        int[] ftranNzIdx = new int[0];
        double[] btranWork = new double[0];
        int[] btranNzIdx = new int[0];
        int[] colRejectEpoch = new int[0];
        // Cached matrix equilibration + full scaled Row-CSR reused across MIP B&B / IRLP subproblems
        // when (colStart, rowIdx, origValues) share the same immutable CSC matrix reference.
        int cachedM = -1;
        int cachedN = -1;
        int cachedNnz = -1;
        int @Nullable [] cachedColStart;
        int @Nullable [] cachedRowIdx;
        double @Nullable [] cachedOrigValues;
        double cachedFirstVal;
        double cachedLastVal;
        int @Nullable [] cachedRowStart;
        int @Nullable [] cachedRowColIdx;
        double @Nullable [] cachedRowVals;
        // Reusable Dual Simplex + BFRT scratch arrays
        int[] dualCandCols = new int[0];
        double[] dualCandRatio = new double[0];
        double[] dualCandAbsTau = new double[0];
        double[] dualCandAlpha = new double[0];
        int[] dualCandOrder = new int[0];
        int[] dualFlipCols = new int[32];
        int[] dualColMark = new int[0];
        int[] dualTouchedCols = new int[0];
        double[] dualColDot = new double[0];
        double[] dualColSumAbs = new double[0];

        void ensureCapacity(int m, int n, int nnz) {
            if (rowExp.length < m) {
                int capM = Math.max(m, (m * 5) / 4 + 32);
                rowExp = new int[capM];
                rowScale = new double[capM];
                rowMax = new double[capM];
                sRhs = new double[capM];
                artRow = new int[capM];
                artSign = new double[capM];
                artUb = new double[capM];
                basis = new int[capM];
                xB = new double[capM];
                pi = new double[capM];
                workCol = new double[capM];
                ftranDir = new double[capM];
                ftranNzIdx = new int[capM];
                btranWork = new double[capM];
                btranNzIdx = new int[capM];
            }
            if (colExp.length < n) {
                int capN = Math.max(n, (n * 5) / 4 + 64);
                colExp = new int[capN];
                colScale = new double[capN];
                sUb = new double[capN];
                costExps = new int[capN];
                sCost = new double[capN];
            }
            int nm = n + m;
            if (status.length < nm) {
                int capNM = Math.max(nm, (nm * 5) / 4 + 64);
                status = new byte[capNM];
                devexWeight = new double[capNM];
                invSqrtDevex = new double[capNM];
                phaseOneCostFactor = new double[capNM];
                devexRef = new boolean[capNM];
                colRejectEpoch = new int[capNM];
            }
            if (sVal.length < nnz) {
                int capNnz = Math.max(nnz, (nnz * 5) / 4 + 256);
                sVal = new double[capNnz];
            }
        }

        SparseBasisLu acquireLu(int m, int maxEta) {
            SparseBasisLu existing = lu;
            if (existing != null && existing.capM >= m && existing.capMaxEta >= maxEta) {
                existing.resetFor(m, maxEta);
                return existing;
            }
            // Allocate with 25% headroom so pricing rounds (717 -> 761 -> 809 -> 858) share ONE buffer!
            int allocM = Math.max(m, (m * 5) / 4 + 32);
            int allocEta = Math.max(maxEta, 64);
            SparseBasisLu fresh = new SparseBasisLu(allocM, allocEta);
            fresh.resetFor(m, maxEta);
            this.lu = fresh;
            return fresh;
        }
    }

    private static final ThreadLocal<SoftReference<SolverScratch>> threadScratch = new ThreadLocal<>();

    private static SolverScratch threadLocalScratch() {
        SoftReference<SolverScratch> ref = threadScratch.get();
        SolverScratch s = ref != null ? ref.get() : null;
        if (s == null) {
            s = new SolverScratch();
            threadScratch.set(new SoftReference<>(s));
        }
        return s;
    }

    /**
     * Solves {@code problem} using two-phase upper-bounded Revised Simplex.
     */
    public static SolveResult solve(
        SparseLpProblem problem,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget
    ) {
        return solve(problem, warmStart, budget, threadLocalScratch());
    }

    /**
     * Solves {@code problem} using two-phase upper-bounded Revised Simplex with an optional reusable
     * {@link SolverScratch} to avoid reallocating sparse LU buffers across related MIP subproblems.
     */
    public static SolveResult solve(
        SparseLpProblem problem,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch
    ) {
        return solveInternal(problem, warmStart, budget, scratch, true, 40, false);
    }

    /**
     * Primal-only entry point for differential verification against Dual Simplex warm-starting.
     */
    public static SolveResult solvePrimalOnly(
        SparseLpProblem problem,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch
    ) {
        return solveInternal(problem, warmStart, budget, scratch, false, 40, false);
    }

    private static SolveResult solveInternal(
        SparseLpProblem problem,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget,
        @Nullable SolverScratch scratch,
        boolean allowDualWarmStart,
        int maxRuizExp,
        boolean strictRatio
    ) {
        Objects.requireNonNull(problem, "problem");
        int m = problem.numRows();
        int n = problem.numCols();
        if (m == 0) {
            return solveZeroRowProblem(problem);
        }
        if (n == 0) {
            boolean allZero = true;
            for (double v : problem.rhs()) {
                if (Math.abs(v) > feasTol) {
                    allZero = false;
                    break;
                }
            }
            double[] dual = new double[m];
            if (!allZero) {
                for (int i = 0; i < m; i++) {
                    dual[i] = Math.signum(problem.rhs()[i]);
                }
            }
            return new SolveResult(
                allZero ? Status.optimal : Status.infeasible,
                0.0,
                new double[0],
                dual,
                null,
                null,
                0
            );
        }

        // 1. Power-of-2 Ruiz row/column equilibration (zero mantissa rounding error), reusing scratch buffers.
        SolverScratch effScratch = scratch != null ? scratch : threadLocalScratch();
        effScratch.ensureCapacity(m, n, problem.values().length);
        ScaledProblem sp = equilibrate(problem, effScratch, maxRuizExp);

        // 2. Initialize solver workspace with up to m artificial variables for Phase I.
        SimplexState st = new SimplexState(sp, problem, budget, effScratch, strictRatio);

        // 3. Try warm-start basis if dimensions match:
        //    1 = primal feasible (skip Phase I completely),
        //    2 = warm basis repaired with only k targeted artificials (run fast Phase I repair),
        //    0 = unusable (fall back to lower-triangular DAG crash Phase I).
        //    When a warm basis is primal-infeasible after bound/RHS updates (e.g., B&B branching,
        //    dead-indicator pruning, or interactive hot-patch), try Bounded Dual Simplex + BFRT
        //    FIRST (0 Phase-I artificials!) with automatic fallback to Primal Simplex.
        int warmMode = 0;
        if (warmStart != null
                && warmStart.numRows() == m
                && warmStart.numCols() == n) {
            if (allowDualWarmStart) {
                SolveResult dualResult = st.trySolveDualWarmStart(warmStart);
                if (dualResult != null) {
                    return dualResult;
                }
            }
            warmMode = st.tryInstallWarmStart(warmStart);
        }

        // 4. Phase I if warm-start was unavailable or needed targeted bound repair.
        double finalP1Obj = 0.0;
        if (warmMode != 1) {
            if (warmMode == 0) {
                st.initPhaseOneBasis();
            }
            Status p1Status = st.runSimplex(true);
            finalP1Obj = st.phaseOneObjective();
            double p1MaxBasic = st.maxAbsBasicValue();
            if (p1Status == Status.budgetExceeded) {
                return new SolveResult(
                    Status.budgetExceeded,
                    Double.NaN,
                    new double[n],
                    new double[m],
                    null,
                    null,
                    st.totalPivots,
                    finalP1Obj,
                    p1MaxBasic,
                    st.lastFailureDetail.isEmpty() ? "p1_budget" : st.lastFailureDetail
                );
            }
            if (p1Status != Status.optimal) {
                if (warmStart != null) {
                    return solveInternal(problem, null, budget, effScratch, false, maxRuizExp, strictRatio);
                }
                if (maxRuizExp > 8) {
                    return solveInternal(problem, null, budget, effScratch, false, 8, true);
                }
                return new SolveResult(
                    Status.numericalError,
                    Double.NaN,
                    new double[n],
                    new double[m],
                    null,
                    null,
                    st.totalPivots,
                    finalP1Obj,
                    p1MaxBasic,
                    "p1_" + p1Status.name() + (st.lastFailureDetail.isEmpty() ? "" : ":" + st.lastFailureDetail)
                );
            }
            double p1Tol = Math.min(
                1e-3,
                Math.max(phaseOneTol * (1.0 + Math.min(1e3, sp.rhsNorm)), 1e-12 * Math.min(1e9, p1MaxBasic))
            );
            if (finalP1Obj > p1Tol || st.hasUnscaledPhaseOneViolation()) {
                double[] farkasDual = st.unscaledDual(true);
                return new SolveResult(
                    Status.infeasible,
                    Double.POSITIVE_INFINITY,
                    new double[n],
                    farkasDual,
                    null,
                    null,
                    st.totalPivots,
                    finalP1Obj,
                    p1MaxBasic,
                    ""
                );
            }
            st.driveOutArtificials();
        }

        // 5. Phase II: optimize original objective.
        Status p2Status = st.runSimplex(false);
        double p2MaxBasic = st.maxAbsBasicValue();
        if (p2Status == Status.optimal) {
            double[] primal = st.unscaledPrimal();
            if (!st.verifyUnscaledPrimalResidual(primal, 0.0, 1e-4, 1e-8)) {
                // Clean LU recompute before declaring numerical error so extreme 6561x / big-M
                // scaling chains recover exact conservation without rejecting tiny floating noise.
                if (st.recomputeCleanAndVerify(0.09, 1e-3, 1e-6)) {
                    primal = st.unscaledPrimal();
                } else {
                    // Phase II ended dual-feasible but with primal bound drift (e.g. from Harris
                    // ratio relaxation): polish directly via Bounded Dual Simplex (1-5 pivots)
                    // before falling back to cold / strict-ratio re-solve!
                    WarmStartBasis driftBasis = st.exportWarmStart();
                    SolveResult dualPolished = driftBasis != null ? st.trySolveDualWarmStart(driftBasis) : null;
                    if (dualPolished != null && dualPolished.status() == Status.optimal) {
                        return dualPolished;
                    }
                    if (warmStart != null) {
                        return solveInternal(problem, null, budget, effScratch, false, maxRuizExp, strictRatio);
                    }
                    if (!strictRatio || maxRuizExp > 8) {
                        return solveInternal(problem, null, budget, effScratch, false, 8, true);
                    }
                    return new SolveResult(
                        Status.numericalError,
                        Double.NaN,
                        new double[n],
                        new double[m],
                        null,
                        null,
                        st.totalPivots,
                        finalP1Obj,
                        p2MaxBasic,
                        "p2_unscaled_residual_exceeded:" + st.lastFailureDetail
                    );
                }
            }
            double[] dual = st.unscaledDual(false);
            double obj = 0.0;
            for (int j = 0; j < n; j++) {
                obj += problem.cost()[j] * primal[j];
            }
            WarmStartBasis basis = st.exportWarmStart();
            return new SolveResult(Status.optimal, obj, primal, dual, null, basis, st.totalPivots, finalP1Obj, p2MaxBasic, "");
        }
        if (p2Status == Status.unbounded) {
            double[] primal = st.unscaledPrimal();
            double[] dual = st.unscaledDual(false);
            double[] ray = st.unscaledRay();
            return new SolveResult(
                Status.unbounded,
                Double.NEGATIVE_INFINITY,
                primal,
                dual,
                ray,
                null,
                st.totalPivots,
                finalP1Obj,
                p2MaxBasic,
                st.lastFailureDetail
            );
        }
        return new SolveResult(
            p2Status,
            Double.NaN,
            new double[n],
            new double[m],
            null,
            null,
            st.totalPivots,
            finalP1Obj,
            p2MaxBasic,
            "p2_" + p2Status.name() + (st.lastFailureDetail.isEmpty() ? "" : ":" + st.lastFailureDetail)
        );
    }

    /**
     * Exact zero-consumption positive-output perpetual-motion detector on a stoichiometry submatrix S:
     * solves {@code min -sum(s_i) s.t. S x - s = 0, 0 <= x_j <= 1, s_i >= 0}.
     *
     * <p>Returns {@code found = true} if and only if there exists {@code x >= 0} with {@code S x >= 0}
     * and {@code sum(S x) > 0}. Keeping {@code freeBase} resource rows inside {@code S} guarantees
     * legal {@code freeBase} lines never trigger a false positive.
     */
    public static RayResult detectPositiveZeroConsumptionRay(
        int numResources,
        int numRecipes,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        @Nullable WorkBudget budget
    ) {
        if (numResources <= 0 || numRecipes <= 0) {
            return new RayResult(false, new double[0], 0.0);
        }
        int totalCols = numRecipes + numResources;
        int nnzRecipes = colStart[numRecipes];
        int[] extStart = new int[totalCols + 1];
        int[] extRow = new int[nnzRecipes + numResources];
        double[] extVal = new double[nnzRecipes + numResources];
        System.arraycopy(colStart, 0, extStart, 0, numRecipes + 1);
        System.arraycopy(rowIdx, 0, extRow, 0, nnzRecipes);
        System.arraycopy(values, 0, extVal, 0, nnzRecipes);

        double[] cost = new double[totalCols];
        double[] ub = new double[totalCols];
        for (int j = 0; j < numRecipes; j++) {
            cost[j] = 0.0;
            ub[j] = 1.0;
        }
        int cur = nnzRecipes;
        for (int i = 0; i < numResources; i++) {
            int col = numRecipes + i;
            extStart[col] = cur;
            extRow[cur] = i;
            extVal[cur] = -1.0;
            cur++;
            cost[col] = -1.0;
            ub[col] = Double.POSITIVE_INFINITY;
        }
        extStart[totalCols] = cur;

        SparseLpProblem lp = new SparseLpProblem(
            numResources,
            totalCols,
            extStart,
            extRow,
            extVal,
            new double[numResources],
            cost,
            ub
        );
        SolveResult res = solve(lp, null, budget);
        if (res.status() == Status.optimal && res.objective() < -1e-7) {
            double[] weights = Arrays.copyOf(res.primal(), numRecipes);
            return new RayResult(true, weights, -res.objective());
        }
        return new RayResult(false, new double[numRecipes], 0.0);
    }

    private static SolveResult solveZeroRowProblem(SparseLpProblem problem) {
        int n = problem.numCols();
        double[] primal = new double[n];
        double obj = 0.0;
        for (int j = 0; j < n; j++) {
            double c = problem.cost()[j];
            double u = problem.upperBound()[j];
            if (c < -dualTol) {
                if (!Double.isFinite(u)) {
                    double[] ray = new double[n];
                    ray[j] = 1.0;
                    return new SolveResult(Status.unbounded, Double.NEGATIVE_INFINITY, primal, new double[0], ray, null, 0);
                }
                primal[j] = u;
                obj += c * u;
            }
        }
        return new SolveResult(Status.optimal, obj, primal, new double[0], null, null, 0);
    }

    private record ScaledProblem(
        int m,
        int n,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] ub,
        double[] rowScale,
        double[] colScale,
        double costScale,
        double rhsNorm
    ) {}

    private static ScaledProblem equilibrate(SparseLpProblem p, SolverScratch scratch, int maxRuizExp) {
        int m = p.numRows();
        int n = p.numCols();
        int[] colStart = p.colStart();
        int[] rowIdx = p.rowIdx();
        double[] origVal = p.values();

        int[] rowExp = scratch.rowExp;
        int[] colExp = scratch.colExp;
        double[] rowScale = scratch.rowScale;
        double[] colScale = scratch.colScale;
        double[] sVal = scratch.sVal;
        int nnz = origVal.length;
        double firstVal = nnz > 0 ? origVal[0] : 0.0;
        double lastVal = nnz > 0 ? origVal[nnz - 1] : 0.0;

        boolean reuseScaling = maxRuizExp == 40
                && scratch.cachedColStart == colStart
                && scratch.cachedRowIdx == rowIdx
                && scratch.cachedOrigValues == origVal
                && scratch.cachedM == m
                && scratch.cachedN == n
                && scratch.cachedNnz == nnz
                && Double.doubleToRawLongBits(scratch.cachedFirstVal) == Double.doubleToRawLongBits(firstVal)
                && Double.doubleToRawLongBits(scratch.cachedLastVal) == Double.doubleToRawLongBits(lastVal);

        if (!reuseScaling) {
            double[] rowMax = scratch.rowMax;
            Arrays.fill(rowExp, 0, m, 0);
            Arrays.fill(colExp, 0, n, 0);
            Arrays.fill(rowScale, 0, m, 1.0);
            Arrays.fill(colScale, 0, n, 1.0);

            for (int pass = 0; pass < 4; pass++) {
                boolean anyChanged = false;
                Arrays.fill(rowMax, 0, m, 0.0);
                for (int j = 0; j < n; j++) {
                    double cs = colScale[j];
                    int end = colStart[j + 1];
                    for (int k = colStart[j]; k < end; k++) {
                        int r = rowIdx[k];
                        double av = Math.abs(origVal[k]) * rowScale[r] * cs;
                        if (av > rowMax[r]) {
                            rowMax[r] = av;
                        }
                    }
                }
                for (int i = 0; i < m; i++) {
                    double rm = rowMax[i];
                    if (rm > 0.0) {
                        int e = -(Math.getExponent(rm) >> 1);
                        if (e != 0) {
                            int prev = rowExp[i];
                            int next = clampExp(prev + e, maxRuizExp);
                            if (next != prev) {
                                rowExp[i] = next;
                                rowScale[i] = Math.scalb(1.0, next);
                                anyChanged = true;
                            }
                        }
                    }
                }
                for (int j = 0; j < n; j++) {
                    double cm = 0.0;
                    double cs = colScale[j];
                    int end = colStart[j + 1];
                    for (int k = colStart[j]; k < end; k++) {
                        double av = Math.abs(origVal[k]) * rowScale[rowIdx[k]] * cs;
                        if (av > cm) {
                            cm = av;
                        }
                    }
                    if (cm > 0.0) {
                        int e = -(Math.getExponent(cm) >> 1);
                        if (e != 0) {
                            int prev = colExp[j];
                            int next = clampExp(prev + e, maxRuizExp);
                            if (next != prev) {
                                colExp[j] = next;
                                colScale[j] = Math.scalb(1.0, next);
                                anyChanged = true;
                            }
                        }
                    }
                }
                if (!anyChanged) {
                    break;
                }
            }

            for (int j = 0; j < n; j++) {
                double cs = colScale[j];
                int end = colStart[j + 1];
                for (int k = colStart[j]; k < end; k++) {
                    sVal[k] = origVal[k] * rowScale[rowIdx[k]] * cs;
                }
            }
            if (maxRuizExp == 40) {
                scratch.cachedM = m;
                scratch.cachedN = n;
                scratch.cachedNnz = nnz;
                scratch.cachedColStart = colStart;
                scratch.cachedRowIdx = rowIdx;
                scratch.cachedOrigValues = origVal;
                scratch.cachedFirstVal = firstVal;
                scratch.cachedLastVal = lastVal;
            } else {
                scratch.cachedColStart = null;
            }
            scratch.cachedRowStart = null;
            scratch.cachedRowColIdx = null;
            scratch.cachedRowVals = null;
        }
        double[] sRhs = scratch.sRhs;
        double[] origRhs = p.rhs();
        double rhsNorm = 0.0;
        for (int i = 0; i < m; i++) {
            double sr = origRhs[i] * rowScale[i];
            sRhs[i] = sr;
            double ar = Math.abs(sr);
            if (ar > rhsNorm) {
                rhsNorm = ar;
            }
        }

        double[] sUb = scratch.sUb;
        int[] costExps = scratch.costExps;
        double[] origUb = p.upperBound();
        double[] origCost = p.cost();
        int costExpCount = 0;
        for (int j = 0; j < n; j++) {
            double u = origUb[j];
            double cs = colScale[j];
            sUb[j] = Double.isFinite(u) ? u / cs : Double.POSITIVE_INFINITY;
            double ac = Math.abs(origCost[j] * cs);
            if (ac > 1e-12 && Double.isFinite(ac)) {
                costExps[costExpCount++] = Math.getExponent(ac);
            }
        }
        double costScale = 1.0;
        if (costExpCount > 0) {
            Arrays.sort(costExps, 0, costExpCount);
            int medianExp = costExps[costExpCount / 2];
            int ce = -clampExp(medianExp, maxRuizExp);
            costScale = Math.scalb(1.0, ce);
        }
        double[] sCost = scratch.sCost;
        for (int j = 0; j < n; j++) {
            sCost[j] = origCost[j] * colScale[j] * costScale;
        }
        return new ScaledProblem(m, n, colStart, rowIdx, sVal, sRhs, sCost, sUb, rowScale, colScale, costScale, rhsNorm);
    }

    private static int clampExp(int e, int maxExp) {
        return Math.max(-maxExp, Math.min(maxExp, e));
    }

    /**
     * Mutable solver state for a single LP instance.
     *
     * <p>Real columns are indexed {@code 0 .. n-1}. Artificial columns (created on demand in Phase I)
     * are indexed {@code n .. n + numArt - 1}. Each artificial {@code a} is a singleton column in
     * {@code artRow[a]} with entry {@code artSign[a]} (+1 or -1) and upper bound {@code +Inf} during
     * Phase I (fixed to 0 after Phase I).
     */
    private static final class SimplexState {

        private final ScaledProblem sp;
        private final SparseLpProblem orig;
        private final @Nullable WorkBudget budget;
        private final SolverScratch scratch;
        private final int m;
        private final int n;
        private final int maxEta;
        private final int maxPivots;
        private final boolean strictRatio;

        private int numArt;
        private final int[] artRow;
        private final double[] artSign;
        private final double[] artUb;

        private final int[] basis;
        private final byte[] status;
        private final double[] xB;
        private final double[] pi;
        private final double[] devexWeight;
        private final double[] invSqrtDevex;
        private final double[] phaseOneCostFactor;
        private final boolean[] devexRef;

        private final double[] workCol;
        private final double[] ftranDir;
        private final int[] ftranNzIdx;
        private final double[] btranWork;
        private final int[] btranNzIdx;
        private final SparseBasisLu lu;
        private final int[] colRejectEpoch;
        private int rejectEpoch = 1;
        private static final int candListCapacity = 64;
        private final int[] candCols = new int[candListCapacity];
        private final double[] candScores = new double[candListCapacity];
        private int candCount = 0;
        private double candThreshold = 0.0;

        // Lazily-built row-CSR of A + scratch arrays for exact sparse Phase-I pricing.
        private int @Nullable [] rowStart;
        private int @Nullable [] rowColIdx;
        private double @Nullable [] rowVals;
        private int @Nullable [] piNzRows;
        private int @Nullable [] colMark;
        private int @Nullable [] touchedCols;
        private double @Nullable [] colDot;
        private double @Nullable [] colSumAbs;
        private int colMarkEpoch = 0;

        private int totalPivots;
        private int lastUnboundedCol = -1;
        private double lastUnboundedSign = 1.0;
        private String lastFailureDetail = "";

        SimplexState(
            ScaledProblem sp,
            SparseLpProblem orig,
            @Nullable WorkBudget budget,
            SolverScratch scratch,
            boolean strictRatio
        ) {
            this.sp = sp;
            this.orig = orig;
            this.budget = budget;
            this.scratch = scratch;
            this.strictRatio = strictRatio;
            this.m = sp.m();
            this.n = sp.n();
            this.maxEta = Math.min(64, Math.max(24, m / 5));
            this.maxPivots = Math.max(3000, Math.min(25000, 14 * m + 2 * n));

            this.artRow = scratch.artRow;
            this.artSign = scratch.artSign;
            this.artUb = scratch.artUb;

            this.basis = scratch.basis;
            this.status = scratch.status;
            this.xB = scratch.xB;
            this.pi = scratch.pi;
            this.devexWeight = scratch.devexWeight;
            this.invSqrtDevex = scratch.invSqrtDevex;
            this.phaseOneCostFactor = scratch.phaseOneCostFactor;
            this.devexRef = scratch.devexRef;
            int nm = n + m;
            Arrays.fill(devexWeight, 0, nm, 1.0);
            Arrays.fill(invSqrtDevex, 0, nm, 1.0);
            Arrays.fill(devexRef, 0, nm, false);
            double[] spCosts = sp.cost();
            for (int j = 0; j < n; j++) {
                double cj = spCosts[j];
                phaseOneCostFactor[j] = (Double.isFinite(cj) && cj > 0.0) ? (1.0 / (1.0 + Math.sqrt(cj))) : 1.0;
            }
            Arrays.fill(phaseOneCostFactor, n, nm, 1.0);

            this.workCol = scratch.workCol;
            this.ftranDir = scratch.ftranDir;
            this.ftranNzIdx = scratch.ftranNzIdx;
            this.btranWork = scratch.btranWork;
            this.btranNzIdx = scratch.btranNzIdx;
            Arrays.fill(workCol, 0, m, 0.0);
            Arrays.fill(ftranDir, 0, m, 0.0);
            Arrays.fill(btranWork, 0, m, 0.0);
            this.lu = scratch.acquireLu(m, maxEta);
            this.colRejectEpoch = scratch.colRejectEpoch;
            Arrays.fill(colRejectEpoch, 0, nm, 0);
        }

        /**
         * Attempts Bounded Dual Simplex with Bound-Flipping Ratio Test (BFRT) directly from a
         * warm-start basis when bounds or RHS changed (e.g. B&amp;B branching, dead-indicator cleanup,
         * or interactive user constraints). Runs with ZERO Phase-I artificials whenever the warm
         * basis is dual-feasible (after optional finite-bound nonbasic flips).
         *
         * @return an exact {@link SolveResult} ({@code optimal}, {@code infeasible}, or
         *         {@code budgetExceeded}), or {@code null} to safely fall back to Primal Simplex.
         */
        @Nullable
        SolveResult trySolveDualWarmStart(WarmStartBasis warm) {
            int[] wb = warm.basisCols();
            byte[] ws = warm.colStatus();
            if (wb.length != m || ws.length != n) {
                return null;
            }
            numArt = 0;
            Arrays.fill(status, 0, n + m, statusLower);
            double[] ubArr = sp.ub();
            // Keep ALL m warm basis columns basic (even those whose ub just became 0.0!) so LU
            // factorization preserves the exact nonsingular parent basis and dual feasibility;
            // Dual Simplex immediately pivots out any newly bound-violating basic columns.
            for (int i = 0; i < m; i++) {
                int c = wb[i];
                if (c < 0 || c >= n || status[c] == statusBasic) {
                    return null;
                }
                basis[i] = c;
                status[c] = statusBasic;
            }
            for (int j = 0; j < n; j++) {
                if (status[j] == statusBasic) {
                    continue;
                }
                if (ubArr[j] <= 0.0) {
                    status[j] = statusFixed;
                } else if (ws[j] == statusUpper && Double.isFinite(ubArr[j])) {
                    status[j] = statusUpper;
                } else {
                    status[j] = statusLower;
                }
            }

            if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                return null;
            }
            computeDuals(false);

            // Check dual feasibility with exact finite-bound nonbasic flip initialization.
            double[] costs = sp.cost();
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            for (int j = 0; j < n; j++) {
                byte st = status[j];
                if (st >= statusBasic) {
                    continue;
                }
                double dot = 0.0;
                double sumAbs = 0.0;
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    double prod = values[k] * pi[rowIdx[k]];
                    dot += prod;
                    sumAbs += Math.abs(prod);
                }
                double c = costs[j];
                double rc = c - dot;
                double dTol = Math.max(dualTol, 1e-11 * (Math.abs(c) + sumAbs));
                if (st == statusLower && rc < -dTol) {
                    if (Double.isFinite(ubArr[j])) {
                        status[j] = statusUpper;
                    } else {
                        return null;
                    }
                } else if (st == statusUpper && rc > dTol) {
                    status[j] = statusLower;
                }
            }

            recomputeBasicValues();
            // If already primal feasible (no basic violations), skip Dual Simplex loop and return optimal!
            double initTol = Math.max(feasTol, 1e-11 * maxAbsBasicValue());
            boolean anyViolation = false;
            for (int i = 0; i < m; i++) {
                double val = xB[i];
                double u = ubArr[basis[i]];
                if (!Double.isFinite(val) || val < -initTol || val > u + initTol) {
                    anyViolation = true;
                    break;
                }
            }
            if (!anyViolation) {
                clampBasicValues();
                SolveResult optRes = buildOptimalResult();
                if (verifyUnscaledPrimalResidual(optRes.primal())) {
                    return optRes;
                }
                return null;
            }

            // Ensure Row-CSR & Dual BFRT scratch buffers are allocated.
            ensureRowCsr();
            int[] rStart = Objects.requireNonNull(rowStart);
            int[] rCol = Objects.requireNonNull(rowColIdx);
            double[] rVal = Objects.requireNonNull(rowVals);
            if (scratch.dualCandCols.length < n) {
                int cap = Math.max(n, 64);
                scratch.dualCandCols = new int[cap];
                scratch.dualCandRatio = new double[cap];
                scratch.dualCandAbsTau = new double[cap];
                scratch.dualCandAlpha = new double[cap];
                scratch.dualCandOrder = new int[cap];
            }
            int[] candColsArr = scratch.dualCandCols;
            double[] candRatio = scratch.dualCandRatio;
            double[] candAbsTau = scratch.dualCandAbsTau;
            double[] candAlpha = scratch.dualCandAlpha;
            int[] candOrder = scratch.dualCandOrder;
            int[] flipCols = scratch.dualFlipCols;
            int[] cMark = Objects.requireNonNull(colMark);
            int[] tCols = Objects.requireNonNull(touchedCols);
            double[] cDot = Objects.requireNonNull(colDot);

            int dualMaxPivots = Math.min(maxPivots, Math.max(500, 6 * m + n));
            int localPivots = 0;
            int refactorSince = 0;
            int degenerateRun = 0;
            final double hardZeroTauTol = 1e-14;

            while (localPivots < dualMaxPivots) {
                if ((localPivots & budgetCheckMask) == 0 && budget != null && budget.isHardTimeExceeded()) {
                    return new SolveResult(
                        Status.budgetExceeded,
                        Double.NaN,
                        new double[n],
                        new double[m],
                        null,
                        null,
                        totalPivots,
                        0.0,
                        maxAbsBasicValue(),
                        "dual_hard_time_hit"
                    );
                }

                // 1. Select most primal-infeasible basic row (Dantzig dual pricing).
                double pTol = Math.max(feasTol, 1e-11 * maxAbsBasicValue());
                int leavePos = -1;
                boolean leaveToUpper = false;
                double maxViol = pTol;
                for (int i = 0; i < m; i++) {
                    double val = xB[i];
                    if (!Double.isFinite(val)) {
                        return null;
                    }
                    double u = ubArr[basis[i]];
                    if (val < -maxViol) {
                        maxViol = -val;
                        leavePos = i;
                        leaveToUpper = false;
                    } else if (val > u + maxViol) {
                        maxViol = val - u;
                        leavePos = i;
                        leaveToUpper = true;
                    }
                }

                if (leavePos < 0) {
                    if (lu.etaCount() > 0) {
                        if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                            return null;
                        }
                        recomputeBasicValues();
                        computeDuals(false);
                        refactorSince = 0;
                        // Re-verify primal feasibility after clean LU.
                        pTol = Math.max(feasTol, 1e-11 * maxAbsBasicValue());
                        boolean reViol = false;
                        for (int i = 0; i < m; i++) {
                            double val = xB[i];
                            double u = ubArr[basis[i]];
                            if (!Double.isFinite(val) || val < -pTol || val > u + pTol) {
                                reViol = true;
                                break;
                            }
                        }
                        if (reViol) {
                            continue;
                        }
                    }
                    // Final dual-feasibility + unscaled primal-residual verification before returning optimal.
                    if (!verifyDualFeasibleStrict()) {
                        return null;
                    }
                    clampBasicValues();
                    SolveResult optRes = buildOptimalResult();
                    if (!verifyUnscaledPrimalResidual(optRes.primal())) {
                        return null;
                    }
                    return optRes;
                }

                // 2. Hypersparse BTRAN: rho = B^{-T} e_{leavePos}.
                int btranNz = lu.solveBtranUnit(leavePos, btranWork, btranNzIdx);
                double sSign = leaveToUpper ? 1.0 : -1.0;

                // 3. Hypersparse tableau-row scatter over cached Row-CSR: alpha_j = rho^T A_j.
                int epoch = ++colMarkEpoch;
                if (epoch == Integer.MAX_VALUE) {
                    Arrays.fill(cMark, 0);
                    colMarkEpoch = 1;
                    epoch = 1;
                }
                int touchedCount = 0;
                for (int bi = 0; bi < btranNz; bi++) {
                    int r = btranNzIdx[bi];
                    double rhoR = btranWork[r];
                    int rs = rStart[r];
                    int re = rStart[r + 1];
                    for (int k = rs; k < re; k++) {
                        int j = rCol[k];
                        byte st = status[j];
                        if (st >= statusBasic) {
                            continue;
                        }
                        double prod = rVal[k] * rhoR;
                        if (cMark[j] != epoch) {
                            cMark[j] = epoch;
                            tCols[touchedCount++] = j;
                            cDot[j] = prod;
                        } else {
                            cDot[j] += prod;
                        }
                    }
                }

                // 4. Collect dual-blocking candidates (tau_j = sSign * alpha_j) using scale-relative
                //    pivot tolerance; track any sub-threshold blocking col so extreme stoichiometry
                //    chains (e.g. 6561x compressed blocks) NEVER falsely trigger infeasibility!
                double maxAbsAlpha = 0.0;
                for (int ti = 0; ti < touchedCount; ti++) {
                    double aa = Math.abs(cDot[tCols[ti]]);
                    if (aa > maxAbsAlpha) {
                        maxAbsAlpha = aa;
                    }
                }
                double effDualPivotTol = Math.max(1e-12, 1e-11 * Math.max(1.0, maxAbsAlpha));
                int cCount = 0;
                boolean dualDrifted = false;
                boolean sawTinyBlockingTau = false;
                for (int ti = 0; ti < touchedCount; ti++) {
                    int j = tCols[ti];
                    double alpha = cDot[j];
                    double tau = sSign * alpha;
                    byte st = status[j];
                    if (st == statusLower) {
                        if (tau <= effDualPivotTol) {
                            if (tau > hardZeroTauTol) {
                                sawTinyBlockingTau = true;
                            }
                            continue;
                        }
                        double rc = costs[j] - dotColumn(j, pi);
                        if (rc < -1e-4) {
                            dualDrifted = true;
                            break;
                        }
                        candColsArr[cCount] = j;
                        candRatio[cCount] = Math.max(0.0, rc) / tau;
                        candAbsTau[cCount] = tau;
                        candAlpha[cCount] = alpha;
                        candOrder[cCount] = cCount;
                        cCount++;
                    } else if (st == statusUpper) {
                        if (tau >= -effDualPivotTol) {
                            if (tau < -hardZeroTauTol) {
                                sawTinyBlockingTau = true;
                            }
                            continue;
                        }
                        double rc = costs[j] - dotColumn(j, pi);
                        if (rc > 1e-4) {
                            dualDrifted = true;
                            break;
                        }
                        candColsArr[cCount] = j;
                        candRatio[cCount] = Math.max(0.0, -rc) / (-tau);
                        candAbsTau[cCount] = -tau;
                        candAlpha[cCount] = alpha;
                        candOrder[cCount] = cCount;
                        cCount++;
                    }
                }
                if (dualDrifted) {
                    if (lu.etaCount() > 0 && lu.factorize(basis, sp, n, artRow, artSign)) {
                        recomputeBasicValues();
                        computeDuals(false);
                        refactorSince = 0;
                        if (verifyDualFeasibleStrict()) {
                            continue;
                        }
                    }
                    return null;
                }

                if (cCount == 0) {
                    if (sawTinyBlockingTau) {
                        // Tiny non-zero blocking entry exists -> let scale-free Primal Simplex decide safely!
                        return null;
                    }
                    if (lu.etaCount() > 0) {
                        if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                            return null;
                        }
                        recomputeBasicValues();
                        computeDuals(false);
                        refactorSince = 0;
                        continue;
                    }
                    // Clean LU dual unbounded ray with zero blocking cols even down to 1e-14 => primal infeasible!
                    double[] farkas = new double[m];
                    double[] rs = sp.rowScale();
                    for (int bi = 0; bi < btranNz; bi++) {
                        int r = btranNzIdx[bi];
                        farkas[r] = sSign * btranWork[r] * rs[r];
                    }
                    return new SolveResult(
                        Status.infeasible,
                        Double.POSITIVE_INFINITY,
                        new double[n],
                        farkas,
                        null,
                        null,
                        totalPivots,
                        maxViol,
                        maxAbsBasicValue(),
                        ""
                    );
                }

                // 5. Bound-Flipping Ratio Test (BFRT): select entering col + bounded flips in one step.
                int enterIdx = -1;
                int flipCount = 0;
                double remSlope = maxViol;
                if (cCount <= 32) {
                    // Insertion sort small candidate lists by ascending ratio (tie-break: larger |tau|).
                    for (int a = 1; a < cCount; a++) {
                        int key = candOrder[a];
                        double kr = candRatio[key];
                        double kt = candAbsTau[key];
                        int pos = a - 1;
                        while (pos >= 0) {
                            int prev = candOrder[pos];
                            double pr = candRatio[prev];
                            if (pr > kr + 1e-12 || (Math.abs(pr - kr) <= 1e-12 && candAbsTau[prev] < kt)) {
                                candOrder[pos + 1] = prev;
                                pos--;
                            } else {
                                break;
                            }
                        }
                        candOrder[pos + 1] = key;
                    }
                    for (int a = 0; a < cCount; a++) {
                        int idx = candOrder[a];
                        int j = candColsArr[idx];
                        double uj = ubArr[j];
                        double drop = candAbsTau[idx] * uj;
                        if (Double.isFinite(uj)
                                && flipCount < flipCols.length
                                && remSlope - drop > pTol) {
                            flipCols[flipCount++] = j;
                            remSlope -= drop;
                        } else {
                            enterIdx = idx;
                            break;
                        }
                    }
                } else {
                    // Fast iterative min-extraction for larger candidate sets (typically <= 4 flips).
                    boolean[] used = new boolean[cCount];
                    while (true) {
                        int bestIdx = -1;
                        double bestR = Double.POSITIVE_INFINITY;
                        double bestT = -1.0;
                        for (int a = 0; a < cCount; a++) {
                            if (used[a]) continue;
                            double r = candRatio[a];
                            double t = candAbsTau[a];
                            if (r < bestR - 1e-12 || (Math.abs(r - bestR) <= 1e-12 && t > bestT)) {
                                bestR = r;
                                bestT = t;
                                bestIdx = a;
                            }
                        }
                        if (bestIdx < 0) {
                            break;
                        }
                        used[bestIdx] = true;
                        int j = candColsArr[bestIdx];
                        double uj = ubArr[j];
                        double drop = bestT * uj;
                        if (Double.isFinite(uj)
                                && flipCount < flipCols.length
                                && remSlope - drop > pTol) {
                            flipCols[flipCount++] = j;
                            remSlope -= drop;
                        } else {
                            enterIdx = bestIdx;
                            break;
                        }
                    }
                }

                if (enterIdx < 0) {
                    if (sawTinyBlockingTau) {
                        return null;
                    }
                    if (lu.etaCount() > 0) {
                        if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                            return null;
                        }
                        recomputeBasicValues();
                        computeDuals(false);
                        refactorSince = 0;
                        continue;
                    }
                    // Every blocking col was finite-bounded and even flipping ALL of them leaves slope > 0 => infeasible!
                    double[] farkas = new double[m];
                    double[] rs = sp.rowScale();
                    for (int bi = 0; bi < btranNz; bi++) {
                        int r = btranNzIdx[bi];
                        farkas[r] = sSign * btranWork[r] * rs[r];
                    }
                    return new SolveResult(
                        Status.infeasible,
                        Double.POSITIVE_INFINITY,
                        new double[n],
                        farkas,
                        null,
                        null,
                        totalPivots,
                        remSlope,
                        maxAbsBasicValue(),
                        ""
                    );
                }

                int enterCol = candColsArr[enterIdx];
                double dualStep = candRatio[enterIdx];
                double expectedAlpha = candAlpha[enterIdx];

                // 6. FTRAN on entering column and pivot stability check BEFORE mutating basis/flips.
                int ftranNzCount = lu.solveFtranColumn(enterCol, sp, n, artRow, artSign, ftranDir, ftranNzIdx);
                double maxAbsDir = 0.0;
                for (int k = 0; k < ftranNzCount; k++) {
                    double ad = Math.abs(ftranDir[ftranNzIdx[k]]);
                    if (ad > maxAbsDir) maxAbsDir = ad;
                }
                double piv = ftranDir[leavePos];
                double minPiv = Math.max(1e-11, 1e-10 * Math.max(1.0, maxAbsDir));
                boolean pivMismatch = Math.abs(piv) < minPiv
                        || Math.abs(piv - expectedAlpha) > 1e-3 * Math.max(1.0, Math.abs(expectedAlpha));
                if (pivMismatch) {
                    if (lu.etaCount() > 0 && lu.factorize(basis, sp, n, artRow, artSign)) {
                        recomputeBasicValues();
                        computeDuals(false);
                        refactorSince = 0;
                        continue;
                    }
                    return null;
                }

                // 7. Apply BFRT nonbasic bound flips and update xB.
                if (flipCount > 0) {
                    for (int fi = 0; fi < flipCount; fi++) {
                        int fc = flipCols[fi];
                        status[fc] = (status[fc] == statusLower) ? statusUpper : statusLower;
                    }
                    if (flipCount == 1) {
                        int fc = flipCols[0];
                        double fSign = (status[fc] == statusUpper) ? 1.0 : -1.0;
                        double fDelta = fSign * ubArr[fc];
                        // Compute FTRAN into workCol via recompute or separate call? Wait: ftranDir holds enterCol!
                        // Safer & O(m) clean: recompute xB after basis update or only update xB before basis update.
                        recomputeBasicValues();
                    } else {
                        recomputeBasicValues();
                    }
                }

                // 8. Execute dual simplex basis exchange (leavePos <-> enterCol).
                int leaveCol = basis[leavePos];
                double leaveBound = leaveToUpper ? ubArr[leaveCol] : 0.0;
                double primalStep = (xB[leavePos] - leaveBound) / piv;
                double enterStart = (status[enterCol] == statusUpper) ? ubArr[enterCol] : 0.0;
                for (int k = 0; k < ftranNzCount; k++) {
                    int i = ftranNzIdx[k];
                    xB[i] -= primalStep * ftranDir[i];
                }
                xB[leavePos] = enterStart + primalStep;
                status[leaveCol] = (ubArr[leaveCol] <= 0.0)
                        ? statusFixed
                        : (leaveToUpper ? statusUpper : statusLower);
                status[enterCol] = statusBasic;
                basis[leavePos] = enterCol;

                // Update duals incrementally in O(btranNz): pi <- pi + (sSign * dualStep) * rho.
                double piStep = sSign * dualStep;
                if (piStep != 0.0) {
                    for (int bi = 0; bi < btranNz; bi++) {
                        int r = btranNzIdx[bi];
                        pi[r] += piStep * btranWork[r];
                    }
                }

                if (dualStep <= 1e-12 && flipCount == 0) {
                    degenerateRun++;
                    if (degenerateRun >= 200) {
                        return null;
                    }
                } else {
                    degenerateRun = 0;
                }

                boolean willRefactor = Math.abs(piv) < 1e-6 * Math.max(1.0, maxAbsDir)
                        || (refactorSince + 1) >= maxEta
                        || lu.etaCount() >= maxEta;
                boolean needRefactor = willRefactor || !lu.appendEta(leavePos, ftranDir, ftranNzIdx, ftranNzCount);
                if (needRefactor) {
                    if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                        return null;
                    }
                    recomputeBasicValues();
                    computeDuals(false);
                    refactorSince = 0;
                } else {
                    refactorSince++;
                }

                localPivots++;
                totalPivots++;
            }
            return null;
        }

        private boolean verifyDualFeasibleStrict() {
            double[] costs = sp.cost();
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            for (int j = 0; j < n; j++) {
                byte st = status[j];
                if (st >= statusBasic) {
                    continue;
                }
                double dot = 0.0;
                double sumAbs = 0.0;
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    double prod = values[k] * pi[rowIdx[k]];
                    dot += prod;
                    sumAbs += Math.abs(prod);
                }
                double c = costs[j];
                double rc = c - dot;
                double dTol = Math.max(1e-5, 1e-10 * (Math.abs(c) + sumAbs));
                if (st == statusLower && rc < -dTol) {
                    return false;
                }
                if (st == statusUpper && rc > dTol) {
                    return false;
                }
            }
            return true;
        }

        boolean recomputeCleanAndVerify(double absFloor, double relRhsTol, double relActivityTol) {
            if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                return false;
            }
            recomputeBasicValues();
            clampBasicValues();
            return verifyUnscaledPrimalResidual(unscaledPrimal(), absFloor, relRhsTol, relActivityTol);
        }

        private boolean verifyUnscaledPrimalResidual(double[] primal) {
            return verifyUnscaledPrimalResidual(primal, 0.0, 1e-4, 1e-8);
        }

        private boolean verifyUnscaledPrimalResidual(
            double[] primal,
            double absFloor,
            double relRhsTol,
            double relActivityTol
        ) {
            double[] rhs = orig.rhs();
            int[] cs = orig.colStart();
            int[] ri = orig.rowIdx();
            double[] val = orig.values();
            Arrays.fill(workCol, 0, m, 0.0);
            Arrays.fill(btranWork, 0, m, 0.0);
            for (int j = 0; j < n; j++) {
                double x = primal[j];
                if (x != 0.0) {
                    double ax = Math.abs(x);
                    for (int k = cs[j]; k < cs[j + 1]; k++) {
                        int r = ri[k];
                        double v = val[k];
                        workCol[r] += v * x;
                        btranWork[r] += Math.abs(v) * ax;
                    }
                }
            }
            boolean ok = true;
            for (int i = 0; i < m; i++) {
                double diff = Math.abs(workCol[i] - rhs[i]);
                double tol = Math.max(
                    absFloor,
                    Math.max(relRhsTol * (1.0 + Math.abs(rhs[i])), relActivityTol * btranWork[i])
                );
                if (!Double.isFinite(diff) || diff > tol) {
                    int artInBasis = 0;
                    double worstNeg = 0.0;
                    double worstOver = 0.0;
                    double[] csScale = sp.colScale();
                    double[] origUb = orig.upperBound();
                    for (int bi = 0; bi < m; bi++) {
                        int bc = basis[bi];
                        if (bc >= n) {
                            artInBasis++;
                        } else {
                            double uv = xB[bi] * csScale[bc];
                            if (uv < worstNeg) {
                                worstNeg = uv;
                            }
                            if (Double.isFinite(origUb[bc]) && uv - origUb[bc] > worstOver) {
                                worstOver = uv - origUb[bc];
                            }
                        }
                    }
                    lastFailureDetail = "row=" + i + ",diff=" + diff + ",rhs=" + rhs[i]
                            + ",act=" + btranWork[i] + ",art=" + artInBasis
                            + ",minX=" + worstNeg + ",overUb=" + worstOver;
                    ok = false;
                    break;
                }
            }
            Arrays.fill(btranWork, 0, m, 0.0);
            return ok;
        }

        private SolveResult buildOptimalResult() {
            double[] primal = unscaledPrimal();
            double[] dual = unscaledDual(false);
            double obj = 0.0;
            for (int j = 0; j < n; j++) {
                obj += orig.cost()[j] * primal[j];
            }
            WarmStartBasis exported = exportWarmStart();
            return new SolveResult(
                Status.optimal,
                obj,
                primal,
                dual,
                null,
                exported,
                totalPivots,
                0.0,
                maxAbsBasicValue(),
                ""
            );
        }

        /**
         * Installs {@code warm} as either an immediately primal-feasible Phase-II basis ({@code 1}),
         * a targeted-repair Phase-I basis keeping {@code m - k} valid basis columns and adding only
         * {@code k} artificials for newly fixed/violated rows ({@code 2}), or {@code 0} on fallback.
         */
        int tryInstallWarmStart(WarmStartBasis warm) {
            int[] wb = warm.basisCols();
            byte[] ws = warm.colStatus();
            if (wb.length != m || ws.length != n) {
                return 0;
            }
            numArt = 0;
            System.arraycopy(wb, 0, basis, 0, m);
            Arrays.fill(status, 0, n + m, statusLower);
            double[] ubArr = sp.ub();
            int fixedBasicCount = 0;
            for (int j = 0; j < n; j++) {
                byte st = ws[j];
                if (ubArr[j] <= 0.0) {
                    if (st == statusBasic) {
                        fixedBasicCount++;
                    }
                    status[j] = statusFixed;
                    continue;
                }
                if (st == statusFixed || (st == statusUpper && !Double.isFinite(ubArr[j]))) {
                    status[j] = statusLower;
                    continue;
                }
                status[j] = st;
            }

            // Fast path: zero formerly-basic columns became fixed; test direct primal feasibility.
            if (fixedBasicCount == 0 && lu.factorize(basis, sp, n, artRow, artSign)) {
                recomputeBasicValues();
                double warmTol = Math.max(feasTol, 1e-12 * maxAbsBasicValue());
                int violCount = 0;
                for (int i = 0; i < m; i++) {
                    int col = basis[i];
                    double val = xB[i];
                    double u = upperBoundOf(col);
                    if (!Double.isFinite(val) || val < -warmTol || val > u + warmTol) {
                        violCount++;
                    }
                }
                if (violCount == 0) {
                    for (int i = 0; i < m; i++) {
                        double u = upperBoundOf(basis[i]);
                        if (xB[i] < 0.0) xB[i] = 0.0;
                        else if (xB[i] > u) xB[i] = u;
                    }
                    resetDevex(false);
                    return 1;
                }
                // Targeted warm-basis repair ONLY for tiny perturbations (<= 4 violated rows, e.g. single B&B flip).
                if (violCount <= 4) {
                    for (int i = 0; i < m; i++) {
                        int col = basis[i];
                        double val = xB[i];
                        double u = upperBoundOf(col);
                        if (!Double.isFinite(val) || val < -warmTol || val > u + warmTol) {
                            if (u <= 0.0) {
                                status[col] = statusFixed;
                            } else if (Double.isFinite(val) && val > u + warmTol && Double.isFinite(u)) {
                                status[col] = statusUpper;
                            } else {
                                status[col] = statusLower;
                            }
                            basis[i] = -1;
                        }
                    }
                    return finishTargetedWarmRepair();
                }
                return 0;
            }

            // Targeted bound-fixed repair ONLY for tiny 1-4 variable flips (e.g. single B&B branch).
            // Bulk binary probes (50+ flipped binaries) crash far faster via Lower-Triangular DAG Crash!
            if (fixedBasicCount > 0 && fixedBasicCount <= 4) {
                for (int i = 0; i < m; i++) {
                    int col = basis[i];
                    if (col < 0 || col >= n || ubArr[col] <= 0.0) {
                        basis[i] = -1;
                    }
                }
                return finishTargetedWarmRepair();
            }
            return 0;
        }

        private int finishTargetedWarmRepair() {
            lu.factorize(basis, sp, n, artRow, artSign);
            boolean[] repaired = lu.repairSingularPositions(basis, status, n, artRow, artSign, artUb, true);
            if (repaired == null) {
                return 0;
            }
            int newNumArt = 0;
            for (int i = 0; i < m; i++) {
                if (basis[i] >= n) {
                    newNumArt = Math.max(newNumArt, basis[i] - n + 1);
                }
            }
            numArt = newNumArt;
            if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                return 0;
            }
            recomputeBasicValues();
            boolean anySignFlip = false;
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col >= n && xB[i] < 0.0) {
                    artSign[col - n] = -artSign[col - n];
                    xB[i] = -xB[i];
                    anySignFlip = true;
                }
            }
            if (anySignFlip) {
                if (!lu.factorize(basis, sp, n, artRow, artSign)) {
                    return 0;
                }
                recomputeBasicValues();
            }
            double warmTol = Math.max(feasTol, 1e-12 * maxAbsBasicValue());
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                double val = xB[i];
                double u = upperBoundOf(col);
                if (!Double.isFinite(val) || val < -warmTol || val > u + warmTol) {
                    return 0;
                }
                if (val < 0.0) xB[i] = 0.0;
                else if (val > u) xB[i] = u;
            }
            resetDevex(true);
            return 2;
        }

        void initPhaseOneBasis() {
            Arrays.fill(basis, 0, m, -1);
            Arrays.fill(status, 0, n + m, statusLower);
            double[] ubArr = sp.ub();
            for (int j = 0; j < n; j++) {
                if (ubArr[j] <= 0.0) {
                    status[j] = statusFixed;
                }
            }
            numArt = 0;

            // Lower-triangular DAG crash (zero LU fill-in, exact primal feasibility on pivot 0):
            // A column j with coveredCount[j] == 0 has ZERO nonzeros in all previously covered rows,
            // so crashing (r, j) in demand-driven order produces an exact nonsingular lower-triangular
            // basis B covering ~90%+ of crafting DAG rows before a single simplex pivot!
            ensureRowCsr();
            int[] rStart = rowStart;
            int[] rCol = rowColIdx;
            double[] rVal = rowVals;
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            double[] spCost = sp.cost();

            boolean[] rowCovered = new boolean[m];
            int[] coveredCount = new int[n];
            double[] remRhs = sp.rhs().clone();
            int[] activeRows = new int[m];
            boolean[] inActiveQueue = new boolean[m];
            int qHead = 0;
            int qTail = 0;
            for (int r = 0; r < m; r++) {
                if (Math.abs(remRhs[r]) > feasTol) {
                    activeRows[qTail++] = r;
                    inActiveQueue[r] = true;
                }
            }

            // Pass 1: Topological lower-triangular crash along nonzero residual rows.
            // Process rows with fewest negative-coefficient consumers (negDeg[r]) first so targets and
            // late-stage intermediates accumulate ALL downstream demands into shared raw materials BEFORE
            // raw material rows are covered! Every crashed column has coveredCount[j] == 0 -> exact
            // lower-triangular nonsingular B with zero LU fill-in and exact primal feasibility!
            if (rStart != null && rCol != null && rVal != null) {
                int[] negDeg = new int[m];
                for (int r = 0; r < m; r++) {
                    int cnt = 0;
                    for (int k = rStart[r]; k < rStart[r + 1]; k++) {
                        if (rVal[k] < -1e-9 && colStart[rCol[k] + 1] - colStart[rCol[k]] > 1) {
                            cnt++;
                        }
                    }
                    negDeg[r] = cnt;
                }
                // Min-heap of active nonzero-RHS rows keyed by negDeg[r] (smallest consumer count first).
                int[] heap = new int[m];
                int heapSize = 0;
                for (int i = 0; i < qTail; i++) {
                    int r = activeRows[i];
                    int pos = heapSize++;
                    heap[pos] = r;
                    while (pos > 0) {
                        int parent = (pos - 1) >>> 1;
                        if (negDeg[heap[parent]] <= negDeg[heap[pos]]) break;
                        int tmp = heap[parent];
                        heap[parent] = heap[pos];
                        heap[pos] = tmp;
                        pos = parent;
                    }
                }
                while (heapSize > 0) {
                    int r = heap[0];
                    int last = heap[--heapSize];
                    if (heapSize > 0) {
                        int pos = 0;
                        heap[0] = last;
                        while (true) {
                            int left = (pos << 1) + 1;
                            if (left >= heapSize) break;
                            int right = left + 1;
                            int smallest = (right < heapSize && negDeg[heap[right]] < negDeg[heap[left]]) ? right : left;
                            if (negDeg[heap[pos]] <= negDeg[heap[smallest]]) break;
                            int tmp = heap[pos];
                            heap[pos] = heap[smallest];
                            heap[smallest] = tmp;
                            pos = smallest;
                        }
                    }
                    inActiveQueue[r] = false;
                    if (rowCovered[r]) {
                        continue;
                    }
                    double rhsR = remRhs[r];
                    if (Math.abs(rhsR) <= feasTol) {
                        continue;
                    }
                    int bestJ = -1;
                    double bestCost = Double.POSITIVE_INFINITY;
                    double bestVal = 0.0;
                    int s = rStart[r];
                    int e = rStart[r + 1];
                    for (int k = s; k < e; k++) {
                        int j = rCol[k];
                        if (status[j] != statusLower || coveredCount[j] != 0) {
                            continue;
                        }
                        double a = rVal[k];
                        if (Math.abs(a) < 1e-6) {
                            continue;
                        }
                        double val = rhsR / a;
                        double u = ubArr[j];
                        if (val < -feasTol || val > u + feasTol) {
                            continue;
                        }
                        double cj = spCost[j];
                        if (bestJ < 0 || cj < bestCost) {
                            bestJ = j;
                            bestCost = cj;
                            bestVal = val;
                        }
                    }
                    if (bestJ >= 0) {
                        double xv = Math.max(0.0, Math.min(ubArr[bestJ], bestVal));
                        rowCovered[r] = true;
                        basis[r] = bestJ;
                        status[bestJ] = statusBasic;
                        xB[r] = xv;
                        // Propagate forward substitution into remaining uncovered rows of bestJ.
                        if (xv > 0.0) {
                            for (int k = colStart[bestJ]; k < colStart[bestJ + 1]; k++) {
                                int r2 = rowIdx[k];
                                if (r2 == r || rowCovered[r2]) {
                                    continue;
                                }
                                remRhs[r2] -= values[k] * xv;
                                if (!inActiveQueue[r2] && Math.abs(remRhs[r2]) > feasTol && heapSize < m) {
                                    int pos = heapSize++;
                                    heap[pos] = r2;
                                    inActiveQueue[r2] = true;
                                    while (pos > 0) {
                                        int parent = (pos - 1) >>> 1;
                                        if (negDeg[heap[parent]] <= negDeg[heap[pos]]) break;
                                        int tmp = heap[parent];
                                        heap[parent] = heap[pos];
                                        heap[pos] = tmp;
                                        pos = parent;
                                    }
                                }
                            }
                        }
                        for (int k = s; k < e; k++) {
                            coveredCount[rCol[k]]++;
                        }
                    }
                }

                // Pass 2: Crash singleton columns (slacks / world columns) on remaining zero-RHS rows.
                for (int r = 0; r < m; r++) {
                    if (rowCovered[r]) {
                        continue;
                    }
                    double rhsR = remRhs[r];
                    int s = rStart[r];
                    int e = rStart[r + 1];
                    for (int k = s; k < e; k++) {
                        int j = rCol[k];
                        if (status[j] != statusLower || coveredCount[j] != 0) {
                            continue;
                        }
                        if (colStart[j + 1] - colStart[j] != 1) {
                            continue;
                        }
                        double a = rVal[k];
                        if (Math.abs(a) < 1e-9) {
                            continue;
                        }
                        double val = rhsR / a;
                        double u = ubArr[j];
                        if (val >= -feasTol && val <= u + feasTol) {
                            rowCovered[r] = true;
                            basis[r] = j;
                            status[j] = statusBasic;
                            xB[r] = Math.max(0.0, Math.min(u, val));
                            for (int kk = s; kk < e; kk++) {
                                coveredCount[rCol[kk]]++;
                            }
                            break;
                        }
                    }
                }
            }

            // Pass 3: Create artificial variables ONLY for remaining uncovered rows with exact residual sign.
            for (int i = 0; i < m; i++) {
                if (rowCovered[i]) continue;
                int artCol = n + numArt;
                artRow[numArt] = i;
                artSign[numArt] = remRhs[i] < 0.0 ? -1.0 : 1.0;
                artUb[numArt] = Double.POSITIVE_INFINITY;
                numArt++;
                basis[i] = artCol;
                status[artCol] = statusBasic;
                xB[i] = Math.abs(remRhs[i]);
            }

            refactorizeBasis(true);
            recomputeBasicValues();
            resetDevex(true);
        }

        void driveOutArtificials() {
            // Lock all artificial variables at 0 upper bound and try pivoting basic artificials out.
            for (int a = 0; a < numArt; a++) {
                artUb[a] = 0.0;
            }
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col < n) continue;
                xB[i] = 0.0;
                // Compute row i of B^-1 via BTRAN on e_i.
                Arrays.fill(btranWork, 0, m, 0.0);
                btranWork[i] = 1.0;
                lu.solveBtran(btranWork, pi);

                int bestEnter = -1;
                double bestAbs = 1e-7;
                for (int j = 0; j < n; j++) {
                    if (status[j] >= statusBasic) continue;
                    double dot = dotColumn(j, pi);
                    double ad = Math.abs(dot);
                    if (ad > bestAbs) {
                        bestAbs = ad;
                        bestEnter = j;
                    }
                }
                if (bestEnter >= 0) {
                    int nzCount = lu.solveFtranColumn(bestEnter, sp, n, artRow, artSign, ftranDir, ftranNzIdx);
                    double piv = ftranDir[i];
                    if (Math.abs(piv) > 1e-7) {
                        double enterVal = status[bestEnter] == statusUpper ? upperBoundOf(bestEnter) : 0.0;
                        status[col] = statusLower;
                        basis[i] = bestEnter;
                        status[bestEnter] = statusBasic;
                        xB[i] = enterVal;
                        if (!lu.appendEta(i, ftranDir, ftranNzIdx, nzCount)) {
                            refactorizeBasis(false);
                        }
                    }
                }
            }
            refactorizeBasis(false);
            recomputeBasicValues();
            clampBasicValues();
            resetDevex(false);
        }

        double phaseOneObjective() {
            double sum = 0.0;
            for (int i = 0; i < m; i++) {
                if (basis[i] >= n) {
                    sum += Math.abs(xB[i]);
                }
            }
            return sum;
        }

        boolean hasUnscaledPhaseOneViolation() {
            double[] rs = sp.rowScale();
            double[] origRhs = orig.rhs();
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col >= n) {
                    int r = artRow[col - n];
                    double unscaled = Math.abs(xB[i]) / rs[r];
                    double rowTol = 1e-4 * (1.0 + Math.abs(origRhs[r]));
                    if (!Double.isFinite(unscaled) || unscaled > rowTol) {
                        return true;
                    }
                }
            }
            return false;
        }

        double phaseOneUnscaledMaxResidual() {
            double maxRes = 0.0;
            double[] rs = sp.rowScale();
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col >= n) {
                    int r = artRow[col - n];
                    double unscaled = Math.abs(xB[i]) / rs[r];
                    if (unscaled > maxRes) {
                        maxRes = unscaled;
                    }
                }
            }
            return maxRes;
        }

        double maxAbsBasicValue() {
            double max = 1.0;
            for (int i = 0; i < m; i++) {
                double av = Math.abs(xB[i]);
                if (Double.isFinite(av) && av > max) {
                    max = av;
                }
            }
            return max;
        }

        Status runSimplex(boolean phaseOne) {
            int totalCols = phaseOne ? (n + numArt) : n;
            int degenerateRun = 0;
            boolean blandMode = false;
            boolean inStrictPhaseOne = false;
            int localPivots = 0;
            int refactorSinceCheck = 0;
            rejectEpoch++;
            candCount = 0;
            candThreshold = 0.0;

            computeDuals(phaseOne);

            while (localPivots < maxPivots) {
                if ((localPivots & budgetCheckMask) == 0 && budget != null && budget.isHardTimeExceeded()) {
                    lastFailureDetail = "hard_time_hit(piv=" + localPivots + ")";
                    return Status.budgetExceeded;
                }

                // 1. Pricing.
                int enterCol = selectEnteringColumn(phaseOne, totalCols, blandMode, inStrictPhaseOne);
                if (enterCol < 0) {
                    // Verify optimality on a fresh factorization before stopping.
                    if (lu.etaCount() > 0) {
                        if (!refactorizeBasis(phaseOne)) {
                            lastFailureDetail = "lu_singular_on_pricing(piv=" + localPivots + ")";
                            return Status.numericalError;
                        }
                        totalCols = phaseOne ? (n + numArt) : n;
                        recomputeBasicValues();
                        clampBasicValues();
                        computeDuals(phaseOne);
                        candCount = 0;
                        enterCol = selectEnteringColumn(phaseOne, totalCols, blandMode, inStrictPhaseOne);
                    }
                    // Scale-free Phase-I fallback for extreme stoichiometry chains (e.g., 6561x compressed
                    // blocks or 10^11 mB fluid -> 1 item) where Ruiz row-scaling shrinks an unscaled residual
                    // below scaled p1Tol or drops exact Phase-I duals below fixed dualTol (1e-7).
                    if (enterCol < 0 && phaseOne && !inStrictPhaseOne) {
                        double p1Tol = Math.max(phaseOneTol * (1.0 + sp.rhsNorm), 1e-12 * maxAbsBasicValue());
                        if (phaseOneObjective() > p1Tol || phaseOneUnscaledMaxResidual() > 1e-5) {
                            inStrictPhaseOne = true;
                            candCount = 0;
                            enterCol = selectEnteringColumn(true, totalCols, blandMode, true);
                        }
                    }
                    if (enterCol < 0) {
                        return Status.optimal;
                    }
                }

                double enterSign = status[enterCol] == statusUpper ? -1.0 : 1.0;
                double enterRc = reducedCost(enterCol, phaseOne);

                // 2. FTRAN: d = B^-1 a_q (sparse column load + nonzero extraction).
                int ftranNzCount = lu.solveFtranColumn(enterCol, sp, n, artRow, artSign, ftranDir, ftranNzIdx);
                double maxAbsDir = 0.0;
                for (int k = 0; k < ftranNzCount; k++) {
                    double ad = Math.abs(ftranDir[ftranNzIdx[k]]);
                    if (ad > maxAbsDir) maxAbsDir = ad;
                }

                // 3. Ratio test (ensure initial activePivotTol >= minAcceptablePiv so Bland/Harris never select
                //    a row that pivot stability immediately rejects when maxAbsDir > 1e6!).
                double enterUb = upperBoundOf(enterCol);
                int leavePos = -1;
                boolean leaveToUpper = false;
                double step = enterUb;
                double tinyTol = Math.max(1e-16, 1e-15 * Math.max(1.0, maxAbsDir));
                double activePivotTol = Math.max(pivotTol, 1e-12 * Math.max(1.0, maxAbsDir));
                boolean retriedTinyPivot = false;
                boolean needFreshLuForTiny = false;
                boolean verifiedArtExit = false;

                while (true) {
                    leavePos = -1;
                    leaveToUpper = false;
                    step = enterUb;

                    if (blandMode) {
                        int bestBasicVar = Integer.MAX_VALUE;
                        for (int k = 0; k < ftranNzCount; k++) {
                            int i = ftranNzIdx[k];
                            double g = enterSign * ftranDir[i];
                            int bCol = basis[i];
                            if (g > activePivotTol) {
                                double ratio = Math.max(0.0, xB[i]) / g;
                                if (ratio < step - 1e-12 || (Math.abs(ratio - step) <= 1e-12 && bCol < bestBasicVar)) {
                                    step = ratio;
                                    leavePos = i;
                                    leaveToUpper = false;
                                    bestBasicVar = bCol;
                                }
                            } else if (g < -activePivotTol) {
                                double bu = upperBoundOf(bCol);
                                if (Double.isFinite(bu)) {
                                    double ratio = Math.max(0.0, bu - xB[i]) / (-g);
                                    if (ratio < step - 1e-12 || (Math.abs(ratio - step) <= 1e-12 && bCol < bestBasicVar)) {
                                        step = ratio;
                                        leavePos = i;
                                        leaveToUpper = true;
                                        bestBasicVar = bCol;
                                    }
                                }
                            }
                        }
                    } else {
                        // Harris two-pass ratio test over sparse nonzeros of ftranDir (0 tolerance under strictRatio).
                        double effHarrisTol = strictRatio ? 0.0 : harrisTol;
                        double harrisBound = Double.isFinite(enterUb) ? enterUb + effHarrisTol : Double.POSITIVE_INFINITY;
                        for (int k = 0; k < ftranNzCount; k++) {
                            int i = ftranNzIdx[k];
                            double g = enterSign * ftranDir[i];
                            if (g > activePivotTol) {
                                double r = (Math.max(0.0, xB[i]) + effHarrisTol) / g;
                                if (r < harrisBound) {
                                    harrisBound = r;
                                }
                            } else if (g < -activePivotTol) {
                                double bu = upperBoundOf(basis[i]);
                                if (Double.isFinite(bu)) {
                                    double r = (Math.max(0.0, bu - xB[i]) + effHarrisTol) / (-g);
                                    if (r < harrisBound) {
                                        harrisBound = r;
                                    }
                                }
                            }
                        }

                        if (Double.isFinite(harrisBound)) {
                            // Pass 2: among rows whose exact ratio <= harrisBound, choose largest |g| for pivot stability.
                            double bestAbsPivot = -1.0;
                            double bestTrueStep = enterUb;
                            if (Double.isFinite(enterUb) && enterUb <= harrisBound) {
                                bestTrueStep = enterUb;
                            }
                            for (int k = 0; k < ftranNzCount; k++) {
                                int i = ftranNzIdx[k];
                                double g = enterSign * ftranDir[i];
                                double absG = Math.abs(g);
                                if (g > activePivotTol) {
                                    double trueRatio = Math.max(0.0, xB[i]) / g;
                                    if (trueRatio <= harrisBound && absG > bestAbsPivot) {
                                        bestAbsPivot = absG;
                                        bestTrueStep = trueRatio;
                                        leavePos = i;
                                        leaveToUpper = false;
                                    }
                                } else if (g < -activePivotTol) {
                                    double bu = upperBoundOf(basis[i]);
                                    if (Double.isFinite(bu)) {
                                        double trueRatio = Math.max(0.0, bu - xB[i]) / (-g);
                                        if (trueRatio <= harrisBound && absG > bestAbsPivot) {
                                            bestAbsPivot = absG;
                                            bestTrueStep = trueRatio;
                                            leavePos = i;
                                            leaveToUpper = true;
                                        }
                                    }
                                }
                            }
                            if (Double.isFinite(enterUb) && enterUb < bestTrueStep - feasTol) {
                                leavePos = -1;
                                step = enterUb;
                            } else {
                                step = Math.max(0.0, bestTrueStep);
                            }
                        }
                    }

                    // Protect tiny-pivot rows (e.g. g = 1e-11 on a 10^11 chain): never take a huge step
                    // that drives a skipped tiny-g basic variable out of bounds, nor stop as unbounded prematurely.
                    if (!retriedTinyPivot && tinyTol < activePivotTol) {
                        boolean tinyViolated = (leavePos < 0 && !Double.isFinite(step));
                        if (!tinyViolated && Double.isFinite(step) && step > 0.0) {
                            for (int k = 0; k < ftranNzCount; k++) {
                                int i = ftranNzIdx[k];
                                double g = enterSign * ftranDir[i];
                                double ag = Math.abs(g);
                                if (ag > tinyTol && ag <= activePivotTol) {
                                    if (g > 0.0 && xB[i] - step * g < -feasTol) {
                                        tinyViolated = true;
                                        break;
                                    }
                                    if (g < 0.0) {
                                        double bu = upperBoundOf(basis[i]);
                                        if (Double.isFinite(bu) && xB[i] - step * g > bu + feasTol) {
                                            tinyViolated = true;
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                        if (tinyViolated) {
                            if (lu.etaCount() > 0) {
                                needFreshLuForTiny = true;
                                break;
                            }
                            activePivotTol = tinyTol;
                            retriedTinyPivot = true;
                            continue;
                        }
                    }
                    break;
                }

                if (needFreshLuForTiny) {
                    if (!refactorizeBasis(phaseOne)) {
                        lastFailureDetail = "lu_singular_before_tiny(piv=" + localPivots + ")";
                        return Status.numericalError;
                    }
                    totalCols = phaseOne ? (n + numArt) : n;
                    recomputeBasicValues();
                    clampBasicValues();
                    computeDuals(phaseOne);
                    continue;
                }

                if (leavePos < 0 && !Double.isFinite(step)) {
                    if (lu.etaCount() > 0) {
                        if (!refactorizeBasis(phaseOne)) {
                            lastFailureDetail = "lu_singular_on_unbounded(piv=" + localPivots + ")";
                            return Status.numericalError;
                        }
                        totalCols = phaseOne ? (n + numArt) : n;
                        recomputeBasicValues();
                        clampBasicValues();
                        computeDuals(phaseOne);
                        continue;
                    }
                    if (phaseOne) {
                        // Phase-I objective is bounded below by 0: unboundedness is mathematically impossible.
                        // Either an artificial has an exact tiny blocking pivot (< tinyTol) matching -enterRc,
                        // or enterCol is numerical BTRAN noise / degenerate zero-cost ray -> reject for this basis.
                        double artSum = 0.0;
                        int bestArtPos = -1;
                        double bestArtRatio = Double.POSITIVE_INFINITY;
                        for (int i = 0; i < m; i++) {
                            if (basis[i] >= n) {
                                double g = enterSign * ftranDir[i];
                                artSum += g;
                                if (g > 1e-300) {
                                    double r = Math.max(0.0, xB[i]) / g;
                                    if (r < bestArtRatio) {
                                        bestArtRatio = r;
                                        bestArtPos = i;
                                    }
                                }
                            }
                        }
                        double expectedDrop = -enterSign * enterRc;
                        if (bestArtPos >= 0
                                && artSum > 0.0
                                && expectedDrop > 0.0
                                && Math.abs(artSum - expectedDrop) <= 0.5 * Math.max(artSum, expectedDrop)) {
                            leavePos = bestArtPos;
                            leaveToUpper = false;
                            step = bestArtRatio;
                            verifiedArtExit = true;
                        } else {
                            colRejectEpoch[enterCol] = rejectEpoch;
                            localPivots++;
                            continue;
                        }
                    } else {
                        lastUnboundedCol = enterCol;
                        lastUnboundedSign = enterSign;
                        lastFailureDetail = String.format(
                            Locale.ROOT,
                            "unbounded(col=%d,rc=%.3e,maxDir=%.3e)",
                            enterCol,
                            enterRc,
                            maxAbsDir
                        );
                        return Status.unbounded;
                    }
                }

                // 4. Update primal values & basis.
                boolean dualUpdated = false;
                if (leavePos < 0) {
                    // Bound flip of entering variable (basis unchanged => dual vector pi is invariant).
                    double delta = enterSign * step;
                    for (int k = 0; k < ftranNzCount; k++) {
                        int i = ftranNzIdx[k];
                        xB[i] -= delta * ftranDir[i];
                    }
                    status[enterCol] = (status[enterCol] == statusLower) ? statusUpper : statusLower;
                    rejectEpoch++;
                    dualUpdated = true;
                } else {
                    double piv = ftranDir[leavePos];
                    double pivScale = (phaseOne && basis[leavePos] >= n && lu.etaCount() == 0) ? 1e-16 : 1e-15;
                    double minAcceptablePiv = Math.max(1e-16, pivScale * Math.max(1.0, maxAbsDir));
                    if (!verifiedArtExit && Math.abs(piv) < minAcceptablePiv) {
                        if (lu.etaCount() > 0) {
                            if (!refactorizeBasis(phaseOne)) {
                                lastFailureDetail = "lu_singular_on_tiny_piv(piv=" + localPivots + ")";
                                return Status.numericalError;
                            }
                            totalCols = phaseOne ? (n + numArt) : n;
                            recomputeBasicValues();
                            clampBasicValues();
                            computeDuals(phaseOne);
                            candCount = 0;
                            continue;
                        }
                        if (phaseOne) {
                            double gArt = enterSign * piv;
                            double expectedDrop = -enterSign * enterRc;
                            if (basis[leavePos] >= n
                                    && gArt > 1e-300
                                    && expectedDrop > 0.0
                                    && Math.abs(gArt - expectedDrop) <= 0.5 * Math.max(gArt, expectedDrop)) {
                                verifiedArtExit = true;
                            } else {
                                colRejectEpoch[enterCol] = rejectEpoch;
                                localPivots++;
                                continue;
                            }
                        } else {
                            colRejectEpoch[enterCol] = rejectEpoch;
                            localPivots++;
                            continue;
                        }
                    }

                    double delta = enterSign * step;
                    double enterStart = status[enterCol] == statusUpper ? enterUb : 0.0;
                    for (int k = 0; k < ftranNzCount; k++) {
                        int i = ftranNzIdx[k];
                        xB[i] -= delta * ftranDir[i];
                    }
                    int leaveCol = basis[leavePos];
                    xB[leavePos] = enterStart + delta;
                    status[leaveCol] = leaveToUpper ? statusUpper : statusLower;
                    status[enterCol] = statusBasic;
                    basis[leavePos] = enterCol;
                    rejectEpoch++;

                    // Update approximate Devex weight for leaving variable over sparse nonzeros.
                    updateDevex(enterCol, leaveCol, piv, ftranNzCount);

                    boolean willRefactor = verifiedArtExit
                            || Math.abs(piv) < 1e-6 * Math.max(1.0, maxAbsDir)
                            || (refactorSinceCheck + 1) >= maxEta
                            || lu.etaCount() >= maxEta;

                    // Incremental dual update using sparse unit-vector BTRAN (before eta append)
                    // avoids dense c_B BTRAN on every non-refactorized pivot.
                    double dualStep = enterRc / piv;
                    boolean canIncrementalDual = !willRefactor
                            && !inStrictPhaseOne
                            && Double.isFinite(dualStep)
                            && Math.abs(dualStep) <= 1e8;
                    if (canIncrementalDual) {
                        int btranNz = lu.solveBtranUnit(leavePos, btranWork, btranNzIdx);
                        for (int k = 0; k < btranNz; k++) {
                            int i = btranNzIdx[k];
                            pi[i] += dualStep * btranWork[i];
                        }
                        dualUpdated = true;
                    }

                    boolean needRefactor = willRefactor || !lu.appendEta(leavePos, ftranDir, ftranNzIdx, ftranNzCount);
                    if (needRefactor) {
                        if (!refactorizeBasis(phaseOne)) {
                            lastFailureDetail = String.format(
                                Locale.ROOT,
                                "lu_singular_after_pivot(piv=%d,col=%d,p=%.3e,maxDir=%.3e)",
                                localPivots,
                                enterCol,
                                piv,
                                maxAbsDir
                            );
                            return Status.numericalError;
                        }
                        totalCols = phaseOne ? (n + numArt) : n;
                        recomputeBasicValues();
                        clampBasicValues();
                        refactorSinceCheck = 0;
                        dualUpdated = false;
                        candCount = 0;
                    } else {
                        refactorSinceCheck++;
                    }
                }

                // 5. Degeneracy tracking & Bland switch (scale threshold with m so structural zero-RHS
                //    basis building on large crafting cones never falsely disables Devex/Harris mid-tree).
                int blandTrigger = Math.max(blandTriggerDegeneratePivots, Math.min(2000, m));
                if (step <= stepDegenerateTol) {
                    degenerateRun++;
                    if (degenerateRun >= blandTrigger) {
                        blandMode = true;
                    }
                } else {
                    degenerateRun = 0;
                    if (blandMode && step > 1e-9) {
                        blandMode = false;
                    }
                }

                localPivots++;
                totalPivots++;
                if (!dualUpdated) {
                    computeDuals(phaseOne);
                }

                if (phaseOne && phaseOneObjective() <= 1e-11 && phaseOneUnscaledMaxResidual() <= 1e-7) {
                    return Status.optimal;
                }
            }
            lastFailureDetail = "max_pivots_hit(" + maxPivots + ")";
            return Status.budgetExceeded;
        }

        private int selectEnteringColumn(boolean phaseOne, int totalCols, boolean blandMode, boolean strictPhaseOneFallback) {
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            double[] costs = sp.cost();
            boolean strictP1 = phaseOne && strictPhaseOneFallback;
            double cancelFactor = strictP1 ? 1e-14 : 1e-12;
            double baseTol = strictP1 ? 1e-300 : dualTol;

            if (blandMode) {
                for (int j = 0; j < totalCols; j++) {
                    byte st = status[j];
                    if (st >= statusBasic || colRejectEpoch[j] == rejectEpoch) continue;
                    double dot = 0.0;
                    double sumAbs = 0.0;
                    if (j < n) {
                        for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                            double prod = values[k] * pi[rowIdx[k]];
                            dot += prod;
                            sumAbs += Math.abs(prod);
                        }
                    } else {
                        int a = j - n;
                        dot = artSign[a] * pi[artRow[a]];
                        sumAbs = Math.abs(dot);
                    }
                    double c = phaseOne ? (j >= n ? 1.0 : 0.0) : costs[j];
                    double rc = c - dot;
                    double tol = Math.max(baseTol, cancelFactor * (Math.abs(c) + sumAbs));
                    if (st == statusLower && rc < -tol) {
                        return j;
                    }
                    if (st == statusUpper && rc > tol) {
                        return j;
                    }
                }
                return -1;
            }

            if (!phaseOne) {
                // Phase-II Multiple Pricing (Candidate List): re-price top K candidates from the
                // last major scan in O(K) before performing a full column scan. Guarantees exact
                // optimality because -1 is only returned after a full scan over all totalCols.
                if (candCount > 0) {
                    int bestCol = -1;
                    double bestScore = 0.0;
                    int write = 0;
                    for (int ci = 0; ci < candCount; ci++) {
                        int j = candCols[ci];
                        byte st = status[j];
                        if (st >= statusBasic || colRejectEpoch[j] == rejectEpoch) continue;
                        double dot = 0.0;
                        double sumAbs = 0.0;
                        for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                            double prod = values[k] * pi[rowIdx[k]];
                            dot += prod;
                            sumAbs += Math.abs(prod);
                        }
                        double c = costs[j];
                        double rc = c - dot;
                        double tol = Math.max(baseTol, cancelFactor * (Math.abs(c) + sumAbs));
                        double viol;
                        if (st == statusLower && rc < -tol) {
                            viol = -rc;
                        } else if (st == statusUpper && rc > tol) {
                            viol = rc;
                        } else {
                            continue;
                        }
                        double score = viol * invSqrtDevex[j];
                        candCols[write] = j;
                        candScores[write] = score;
                        write++;
                        if (score > bestScore) {
                            bestScore = score;
                            bestCol = j;
                        }
                    }
                    candCount = write;
                    if (bestCol >= 0 && bestScore >= candThreshold) {
                        return bestCol;
                    }
                }

                // Major pricing pass: scan all columns, find global best, and populate top-K list.
                byte[] colStat = this.status;
                int[] rejEp = this.colRejectEpoch;
                int curRej = this.rejectEpoch;
                double[] piArr = this.pi;
                double[] invDevex = this.invSqrtDevex;
                int[] cCols = this.candCols;
                double[] cScores = this.candScores;
                int bestCol = -1;
                double bestScore = 0.0;
                int cLen = 0;
                int minIdx = 0;
                double minScore = Double.POSITIVE_INFINITY;
                int kStart = colStart[0];
                for (int j = 0; j < totalCols; j++) {
                    int kEnd = colStart[j + 1];
                    byte st = colStat[j];
                    if (st >= statusBasic || rejEp[j] == curRej) {
                        kStart = kEnd;
                        continue;
                    }
                    double dot;
                    double sumAbs;
                    int nnz = kEnd - kStart;
                    if (nnz == 1) {
                        dot = values[kStart] * piArr[rowIdx[kStart]];
                        sumAbs = Math.abs(dot);
                    } else if (nnz == 2) {
                        double p0 = values[kStart] * piArr[rowIdx[kStart]];
                        double p1 = values[kStart + 1] * piArr[rowIdx[kStart + 1]];
                        dot = p0 + p1;
                        sumAbs = Math.abs(p0) + Math.abs(p1);
                    } else {
                        dot = 0.0;
                        sumAbs = 0.0;
                        for (int k = kStart; k < kEnd; k++) {
                            double prod = values[k] * piArr[rowIdx[k]];
                            dot += prod;
                            sumAbs += Math.abs(prod);
                        }
                    }
                    kStart = kEnd;
                    double c = costs[j];
                    double rc = c - dot;
                    double viol;
                    if (st == statusLower) {
                        if (rc >= -baseTol) continue;
                        double tol = Math.max(baseTol, cancelFactor * (Math.abs(c) + sumAbs));
                        if (rc >= -tol) continue;
                        viol = -rc;
                    } else {
                        if (rc <= baseTol) continue;
                        double tol = Math.max(baseTol, cancelFactor * (Math.abs(c) + sumAbs));
                        if (rc <= tol) continue;
                        viol = rc;
                    }
                    double score = viol * invDevex[j];
                    if (score > bestScore) {
                        bestScore = score;
                        bestCol = j;
                    }
                    if (cLen < candListCapacity) {
                        cCols[cLen] = j;
                        cScores[cLen] = score;
                        if (score < minScore) {
                            minScore = score;
                            minIdx = cLen;
                        }
                        cLen++;
                    } else if (score > minScore) {
                        cCols[minIdx] = j;
                        cScores[minIdx] = score;
                        double nm = cScores[0];
                        int ni = 0;
                        for (int ci = 1; ci < candListCapacity; ci++) {
                            if (cScores[ci] < nm) {
                                nm = cScores[ci];
                                ni = ci;
                            }
                        }
                        minScore = nm;
                        minIdx = ni;
                    }
                }
                candCount = cLen;
                candThreshold = bestScore * 0.15;
                return bestCol;
            }

            // Phase I exact pricing with precomputed low-Phase-II-cost tie guidance.
            // Uses exact sparse row-scatter when pi is sparse (typical in Phase I), guaranteeing
            // bit-for-bit identical column selection and tie-breaking to full dense pricing.
            int piNz = 0;
            if (piNzRows == null) {
                piNzRows = new int[m];
            }
            for (int r = 0; r < m; r++) {
                if (pi[r] != 0.0) {
                    piNzRows[piNz++] = r;
                }
            }

            int bestCol = -1;
            double bestScore = 0.0;
            if (piNz > 0 && piNz * 4 <= m) {
                ensureRowCsr();
                int[] rStart = Objects.requireNonNull(rowStart);
                int[] rCol = Objects.requireNonNull(rowColIdx);
                double[] rVal = Objects.requireNonNull(rowVals);
                int[] cMark = Objects.requireNonNull(colMark);
                int[] tCols = Objects.requireNonNull(touchedCols);
                double[] cDot = Objects.requireNonNull(colDot);
                double[] cSum = Objects.requireNonNull(colSumAbs);

                int epoch = ++colMarkEpoch;
                if (epoch == Integer.MAX_VALUE) {
                    Arrays.fill(cMark, 0);
                    colMarkEpoch = 1;
                    epoch = 1;
                }
                int touchedCount = 0;
                for (int piIdx = 0; piIdx < piNz; piIdx++) {
                    int r = piNzRows[piIdx];
                    double pir = pi[r];
                    int s = rStart[r];
                    int e = rStart[r + 1];
                    for (int k = s; k < e; k++) {
                        int j = rCol[k];
                        byte st = status[j];
                        if (st >= statusBasic || colRejectEpoch[j] == rejectEpoch) continue;
                        double prod = rVal[k] * pir;
                        if (cMark[j] != epoch) {
                            cMark[j] = epoch;
                            tCols[touchedCount++] = j;
                            cDot[j] = prod;
                            cSum[j] = Math.abs(prod);
                        } else {
                            cDot[j] += prod;
                            cSum[j] += Math.abs(prod);
                        }
                    }
                }
                for (int ti = 0; ti < touchedCount; ti++) {
                    int j = tCols[ti];
                    byte st = status[j];
                    double rc = -cDot[j];
                    double tol = Math.max(baseTol, cancelFactor * cSum[j]);
                    double viol;
                    if (st == statusLower && rc < -tol) {
                        viol = -rc;
                    } else if (st == statusUpper && rc > tol) {
                        viol = rc;
                    } else {
                        continue;
                    }
                    double score = viol * invSqrtDevex[j] * phaseOneCostFactor[j];
                    if (score > bestScore || (score == bestScore && bestCol >= 0 && j < bestCol)) {
                        bestScore = score;
                        bestCol = j;
                    }
                }
            } else if (piNz > 0) {
                for (int j = 0; j < n; j++) {
                    byte st = status[j];
                    if (st >= statusBasic || colRejectEpoch[j] == rejectEpoch) continue;
                    double dot = 0.0;
                    double sumAbs = 0.0;
                    for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                        double prod = values[k] * pi[rowIdx[k]];
                        dot += prod;
                        sumAbs += Math.abs(prod);
                    }
                    double rc = -dot;
                    double tol = Math.max(baseTol, cancelFactor * sumAbs);
                    double viol;
                    if (st == statusLower && rc < -tol) {
                        viol = -rc;
                    } else if (st == statusUpper && rc > tol) {
                        viol = rc;
                    } else {
                        continue;
                    }
                    double score = viol * invSqrtDevex[j] * phaseOneCostFactor[j];
                    if (score > bestScore) {
                        bestScore = score;
                        bestCol = j;
                    }
                }
            }

            // Always check artificial columns (n..totalCols-1, c = 1.0).
            for (int j = n; j < totalCols; j++) {
                byte st = status[j];
                if (st == statusBasic || colRejectEpoch[j] == rejectEpoch) continue;
                int a = j - n;
                double dot = artSign[a] * pi[artRow[a]];
                double rc = 1.0 - dot;
                double tol = Math.max(baseTol, cancelFactor * (1.0 + Math.abs(dot)));
                double viol;
                if (st == statusLower && rc < -tol) {
                    viol = -rc;
                } else if (st == statusUpper && rc > tol) {
                    viol = rc;
                } else {
                    continue;
                }
                double score = viol * invSqrtDevex[j];
                if (score > bestScore) {
                    bestScore = score;
                    bestCol = j;
                }
            }
            return bestCol;
        }

        private void ensureRowCsr() {
            if (rowStart != null) {
                return;
            }
            if (scratch.cachedRowStart != null
                    && scratch.cachedRowColIdx != null
                    && scratch.cachedRowVals != null
                    && scratch.cachedM == m
                    && scratch.cachedN == n) {
                this.rowStart = scratch.cachedRowStart;
                this.rowColIdx = scratch.cachedRowColIdx;
                this.rowVals = scratch.cachedRowVals;
            } else {
                int[] cStart = sp.colStart();
                int[] rIdx = sp.rowIdx();
                double[] vals = sp.values();
                int[] rs = new int[m + 1];
                int activeNnz = cStart[n];
                for (int k = 0; k < activeNnz; k++) {
                    rs[rIdx[k] + 1]++;
                }
                for (int r = 0; r < m; r++) {
                    rs[r + 1] += rs[r];
                }
                int[] rc = new int[activeNnz];
                double[] rv = new double[activeNnz];
                int[] cursor = Arrays.copyOf(rs, m);
                for (int j = 0; j < n; j++) {
                    int s = cStart[j];
                    int e = cStart[j + 1];
                    for (int k = s; k < e; k++) {
                        int dst = cursor[rIdx[k]]++;
                        rc[dst] = j;
                        rv[dst] = vals[k];
                    }
                }
                this.rowStart = rs;
                this.rowColIdx = rc;
                this.rowVals = rv;
                scratch.cachedRowStart = rs;
                scratch.cachedRowColIdx = rc;
                scratch.cachedRowVals = rv;
            }
            if (scratch.dualColMark.length < n) {
                int cap = Math.max(n, 64);
                scratch.dualColMark = new int[cap];
                scratch.dualTouchedCols = new int[cap];
                scratch.dualColDot = new double[cap];
                scratch.dualColSumAbs = new double[cap];
            } else {
                Arrays.fill(scratch.dualColMark, 0, n, 0);
            }
            this.colMark = scratch.dualColMark;
            this.touchedCols = scratch.dualTouchedCols;
            this.colDot = scratch.dualColDot;
            this.colSumAbs = scratch.dualColSumAbs;
            this.colMarkEpoch = 0;
        }

        private double reducedCost(int j, boolean phaseOne) {
            return costOf(j, phaseOne) - dotColumn(j, pi);
        }

        private double costOf(int j, boolean phaseOne) {
            if (phaseOne) {
                return j >= n ? 1.0 : 0.0;
            }
            return j < n ? sp.cost()[j] : 0.0;
        }

        private double upperBoundOf(int j) {
            return j < n ? sp.ub()[j] : artUb[j - n];
        }

        private double dotColumn(int j, double[] vec) {
            if (j < n) {
                int[] colStart = sp.colStart();
                int[] rowIdx = sp.rowIdx();
                double[] values = sp.values();
                double sum = 0.0;
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    sum += values[k] * vec[rowIdx[k]];
                }
                return sum;
            }
            int a = j - n;
            return artSign[a] * vec[artRow[a]];
        }

        private void extractColumn(int j, double[] out) {
            Arrays.fill(out, 0.0);
            if (j < n) {
                int[] colStart = sp.colStart();
                int[] rowIdx = sp.rowIdx();
                double[] values = sp.values();
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    out[rowIdx[k]] = values[k];
                }
            } else {
                int a = j - n;
                out[artRow[a]] = artSign[a];
            }
        }

        private void computeDuals(boolean phaseOne) {
            for (int i = 0; i < m; i++) {
                btranWork[i] = costOf(basis[i], phaseOne);
            }
            lu.solveBtran(btranWork, pi);
        }

        private void recomputeBasicValues() {
            double[] rhs = sp.rhs();
            System.arraycopy(rhs, 0, workCol, 0, m);
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            for (int j = 0; j < n; j++) {
                if (status[j] == statusUpper) {
                    double u = sp.ub()[j];
                    for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                        workCol[rowIdx[k]] -= values[k] * u;
                    }
                }
            }
            lu.solveFtran(workCol, xB);
        }

        private void clampBasicValues() {
            double clampTol = Math.max(1e-6, 1e-12 * maxAbsBasicValue());
            for (int i = 0; i < m; i++) {
                double u = upperBoundOf(basis[i]);
                if (xB[i] < 0.0 && xB[i] >= -clampTol) {
                    xB[i] = 0.0;
                } else if (Double.isFinite(u) && xB[i] > u && xB[i] <= u + clampTol) {
                    xB[i] = u;
                }
            }
        }

        private void resetDevex(boolean phaseOne) {
            int total = phaseOne ? (n + numArt) : n;
            for (int j = 0; j < total; j++) {
                devexRef[j] = status[j] < statusBasic;
                devexWeight[j] = 1.0;
                invSqrtDevex[j] = 1.0;
            }
        }

        private void updateDevex(int enterCol, int leaveCol, double piv, int ftranNzCount) {
            double normSq = devexRef[enterCol] ? 1.0 : 0.0;
            for (int k = 0; k < ftranNzCount; k++) {
                int i = ftranNzIdx[k];
                if (devexRef[basis[i]]) {
                    double d = ftranDir[i];
                    normSq += d * d;
                }
            }
            double invPivSq = 1.0 / (piv * piv);
            double newLeaveWeight = Math.min(1e12, Math.max(1.0, normSq * invPivSq));
            devexWeight[leaveCol] = newLeaveWeight;
            invSqrtDevex[leaveCol] = 1.0 / Math.sqrt(newLeaveWeight);
            devexWeight[enterCol] = 1.0;
            invSqrtDevex[enterCol] = 1.0;
        }

        private boolean refactorizeBasis(boolean phaseOne) {
            if (lu.factorize(basis, sp, n, artRow, artSign)) {
                return true;
            }
            // Repair any singular basis positions using artificial columns on uncovered rows.
            boolean[] repaired = lu.repairSingularPositions(basis, status, n, artRow, artSign, artUb, phaseOne);
            if (repaired == null) {
                return false;
            }
            int newNumArt = numArt;
            for (int i = 0; i < m; i++) {
                if (basis[i] >= n) {
                    newNumArt = Math.max(newNumArt, basis[i] - n + 1);
                }
            }
            numArt = newNumArt;
            return lu.factorize(basis, sp, n, artRow, artSign);
        }

        double[] unscaledPrimal() {
            double[] out = new double[n];
            double[] cs = sp.colScale();
            for (int j = 0; j < n; j++) {
                if (status[j] == statusUpper) {
                    out[j] = orig.upperBound()[j];
                }
            }
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col < n) {
                    double v = xB[i] * cs[col];
                    if (v < 0.0) v = 0.0;
                    double ub = orig.upperBound()[col];
                    if (Double.isFinite(ub) && v > ub) v = ub;
                    out[col] = v;
                }
            }
            return out;
        }

        double[] unscaledDual(boolean phaseOne) {
            double[] out = new double[m];
            double[] rs = sp.rowScale();
            double invCostScale = phaseOne ? 1.0 : (1.0 / sp.costScale());
            for (int i = 0; i < m; i++) {
                out[i] = pi[i] * rs[i] * invCostScale;
            }
            return out;
        }

        double[] unscaledRay() {
            double[] ray = new double[n];
            if (lastUnboundedCol < 0 || lastUnboundedCol >= n) {
                return ray;
            }
            double[] cs = sp.colScale();
            ray[lastUnboundedCol] = lastUnboundedSign * cs[lastUnboundedCol];
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                if (col < n) {
                    double v = -lastUnboundedSign * ftranDir[i] * cs[col];
                    if (Math.abs(v) > 1e-12) {
                        ray[col] = v;
                    }
                }
            }
            return ray;
        }

        @Nullable
        WarmStartBasis exportWarmStart() {
            for (int i = 0; i < m; i++) {
                if (basis[i] >= n) {
                    return null;
                }
            }
            byte[] realStatus = Arrays.copyOf(status, n);
            int[] realBasis = Arrays.copyOf(basis, m);
            return new WarmStartBasis(m, n, realBasis, realStatus);
        }
    }

    /**
     * Singleton-peeled sparse Markowitz LU factorization with bounded PFI eta updates.
     */
    private static final class SparseBasisLu {

        private final int capM;
        private final int capMaxEta;
        private int m;
        private int maxEta;

        // Permutation arrays: step k eliminates rowPerm[k] with basis position colPerm[k].
        private final int[] rowPerm;
        private final int[] colPerm;
        private final int[] rowPosOf;
        private final int[] colPosOf;
        private final double[] uDiag;

        // Sparse L columns (step k eliminates original rows lRow[lStart[k]..lStart[k+1]], step lStep[i] > k).
        private final int[] lStart;
        private int[] lRow;
        private int[] lStep;
        private double[] lVal;
        private int lSize;

        // Sparse L rows (indexed by elimination step j = rowPosOf[r], entries target step lrStep[i] < j).
        private final int[] lrStart;
        private int[] lrStep;
        private double[] lrVal;

        // Sparse U rows (step k has off-diagonal entries at basis positions uCol[uStart[k]..uStart[k+1]], step uStep[i] > k).
        private final int[] uStart;
        private int[] uCol;
        private int[] uStep;
        private double[] uVal;
        private int uSize;

        // Sparse U columns (indexed by elimination step k = colPosOf[c], entries target step ucStep[i] < k).
        private final int[] ucStart;
        private int[] ucStep;
        private double[] ucVal;

        // Eta file for PFI updates between refactorizations.
        private final int[] etaPivotPos;
        private final double[] etaPivotVal;
        private final int[] etaStart;
        private final int[] etaMinIdx;
        private final int[] etaMaxIdx;
        private int[] etaIdx;
        private double[] etaVal;
        private int etaCount;
        private int etaNnz;

        // Scratch arrays for LU construction and hypersparse Gilbert-Peierls FTRAN/BTRAN.
        private final boolean[] rowDone;
        private final boolean[] colDone;
        private final double[] denseRow;
        private final double[] denseStep;
        private final int[] touchedCols;
        private final boolean[] colInTouched;
        private final int[] rowCounts;
        private final int[] colCounts;
        private final int[] dfsMark;
        private int dfsEpoch;
        private final int[] dfsNode;
        private final int[] dfsEdge;
        private final int[] topoStack;
        private final int[] seedSteps;
        private final int[] outMark;
        private int outEpoch;
        private double @Nullable [] lastFtranOut;
        private final int[] lastFtranIdx;
        private int lastFtranCount;

        // Dynamic sparse column and row-incidence storage for O(nnz) active elimination.
        private final int[][] dynColRows;
        private final double[][] dynColVals;
        private final int[] dynColLen;
        private final int[][] rowCols;
        private final int[] rowColLen;
        private final int[] activeCols;
        private final int[] activeColPos;
        private int activeColCount;
        private int[] colSingletonQueue;
        private int sqHead;
        private int sqTail;
        private int[] rowSingletonQueue;
        private int rsqHead;
        private int rsqTail;

        SparseBasisLu(int capM, int capMaxEta) {
            this.capM = capM;
            this.capMaxEta = capMaxEta;
            this.m = capM;
            this.maxEta = capMaxEta;
            int m = capM;
            int maxEta = capMaxEta;
            this.rowPerm = new int[m];
            this.colPerm = new int[m];
            this.rowPosOf = new int[m];
            this.colPosOf = new int[m];
            this.uDiag = new double[m];
            int initLCap = Math.max(16, m);
            int initUCap = Math.max(16, m * 2);
            this.lStart = new int[m + 1];
            this.lRow = new int[initLCap];
            this.lStep = new int[0];
            this.lVal = new double[initLCap];
            this.lrStart = new int[m + 1];
            this.lrStep = new int[0];
            this.lrVal = new double[0];
            this.uStart = new int[m + 1];
            this.uCol = new int[initUCap];
            this.uStep = new int[0];
            this.uVal = new double[initUCap];
            this.ucStart = new int[m + 1];
            this.ucStep = new int[0];
            this.ucVal = new double[0];

            this.etaPivotPos = new int[maxEta];
            this.etaPivotVal = new double[maxEta];
            this.etaStart = new int[maxEta + 1];
            this.etaMinIdx = new int[maxEta];
            this.etaMaxIdx = new int[maxEta];
            int initEtaCap = Math.max(256, maxEta * 16);
            this.etaIdx = new int[initEtaCap];
            this.etaVal = new double[initEtaCap];

            this.rowDone = new boolean[m];
            this.colDone = new boolean[m];
            this.denseRow = new double[m];
            this.denseStep = new double[m];
            this.touchedCols = new int[m];
            this.colInTouched = new boolean[m];
            this.rowCounts = new int[m];
            this.colCounts = new int[m];
            this.dfsMark = new int[m];
            this.dfsNode = new int[m];
            this.dfsEdge = new int[m];
            this.topoStack = new int[m];
            this.seedSteps = new int[m];
            this.outMark = new int[m];
            this.lastFtranIdx = new int[m];

            this.dynColRows = new int[m][];
            this.dynColVals = new double[m][];
            this.dynColLen = new int[m];
            this.rowCols = new int[m][];
            this.rowColLen = new int[m];
            this.activeCols = new int[m];
            this.activeColPos = new int[m];
            this.colSingletonQueue = new int[Math.max(16, m * 2)];
            this.rowSingletonQueue = new int[Math.max(16, m * 2)];
        }

        private void pushRowCol(int r, int c) {
            int[] arr = rowCols[r];
            int len = rowColLen[r];
            if (arr == null) {
                arr = new int[4];
                rowCols[r] = arr;
            } else if (len >= arr.length) {
                arr = Arrays.copyOf(arr, arr.length * 2);
                rowCols[r] = arr;
            }
            arr[len] = c;
            rowColLen[r] = len + 1;
        }

        private void pushSingletonCol(int c) {
            if (sqTail >= colSingletonQueue.length) {
                colSingletonQueue = Arrays.copyOf(colSingletonQueue, colSingletonQueue.length * 2);
            }
            colSingletonQueue[sqTail++] = c;
        }

        private void pushSingletonRow(int r) {
            if (rsqTail >= rowSingletonQueue.length) {
                rowSingletonQueue = Arrays.copyOf(rowSingletonQueue, rowSingletonQueue.length * 2);
            }
            rowSingletonQueue[rsqTail++] = r;
        }

        void resetFor(int activeM, int activeMaxEta) {
            this.m = activeM;
            this.maxEta = activeMaxEta;
            this.etaCount = 0;
            this.etaNnz = 0;
            this.lastFtranOut = null;
            this.lastFtranCount = 0;
        }

        int etaCount() {
            return etaCount;
        }

        boolean factorize(int[] basis, ScaledProblem sp, int n, int[] artRow, double[] artSign) {
            etaCount = 0;
            etaNnz = 0;
            etaStart[0] = 0;
            lSize = 0;
            uSize = 0;
            sqHead = 0;
            sqTail = 0;
            rsqHead = 0;
            rsqTail = 0;
            lastFtranOut = null;
            lastFtranCount = 0;
            activeColCount = m;
            for (int c = 0; c < m; c++) {
                activeCols[c] = c;
                activeColPos[c] = c;
            }
            Arrays.fill(rowDone, 0, m, false);
            Arrays.fill(colDone, 0, m, false);
            Arrays.fill(rowCounts, 0, m, 0);
            Arrays.fill(colCounts, 0, m, 0);
            Arrays.fill(rowColLen, 0, m, 0);

            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();

            // Load active columns of B into dynamic sparse columns + row-incidence lists.
            for (int c = 0; c < m; c++) {
                int col = basis[c];
                if (col < 0) {
                    dynColLen[c] = 0;
                    colCounts[c] = 0;
                } else if (col < n) {
                    int s = colStart[col];
                    int e = colStart[col + 1];
                    int len = e - s;
                    int[] rArr = dynColRows[c];
                    double[] vArr = dynColVals[c];
                    if (rArr == null || rArr.length < len) {
                        rArr = new int[Math.max(4, len * 2)];
                        vArr = new double[rArr.length];
                        dynColRows[c] = rArr;
                        dynColVals[c] = vArr;
                    }
                    int w = 0;
                    for (int k = s; k < e; k++) {
                        double v = values[k];
                        if (Math.abs(v) > luZeroTol) {
                            int r = rowIdx[k];
                            rArr[w] = r;
                            vArr[w] = v;
                            rowCounts[r]++;
                            pushRowCol(r, c);
                            w++;
                        }
                    }
                    dynColLen[c] = w;
                    colCounts[c] = w;
                    if (w == 1) {
                        pushSingletonCol(c);
                    }
                } else {
                    int a = col - n;
                    int[] rArr = dynColRows[c];
                    double[] vArr = dynColVals[c];
                    if (rArr == null || rArr.length < 1) {
                        rArr = new int[4];
                        vArr = new double[4];
                        dynColRows[c] = rArr;
                        dynColVals[c] = vArr;
                    }
                    int r = artRow[a];
                    rArr[0] = r;
                    vArr[0] = artSign[a];
                    dynColLen[c] = 1;
                    colCounts[c] = 1;
                    rowCounts[r]++;
                    pushRowCol(r, c);
                    pushSingletonCol(c);
                }
            }
            for (int r = 0; r < m; r++) {
                if (rowCounts[r] == 1) {
                    pushSingletonRow(r);
                }
            }

            // Eliminate m pivots: O(1) column/row singletons first, then active-column Markowitz with threshold pivoting.
            for (int step = 0; step < m; step++) {
                lStart[step] = lSize;
                uStart[step] = uSize;

                int pivCol = -1;
                int pivRow = -1;
                double pivVal = 0.0;

                // Fast path 1a: O(1) amortized column singleton queue (zero fill-in, dominates crafting DAGs).
                while (sqHead < sqTail) {
                    int c = colSingletonQueue[sqHead++];
                    if (colDone[c] || colCounts[c] != 1) continue;
                    int len = dynColLen[c];
                    int[] rows = dynColRows[c];
                    double[] vals = dynColVals[c];
                    for (int k = 0; k < len; k++) {
                        int r = rows[k];
                        if (!rowDone[r] && Math.abs(vals[k]) > luZeroTol) {
                            pivCol = c;
                            pivRow = r;
                            pivVal = vals[k];
                            break;
                        }
                    }
                    if (pivCol >= 0) break;
                }

                // Fast path 1b: O(1) amortized row singleton queue with threshold partial pivoting (zero fill-in).
                if (pivCol < 0) {
                    while (rsqHead < rsqTail) {
                        int r = rowSingletonQueue[rsqHead++];
                        if (rowDone[r] || rowCounts[r] != 1) continue;
                        int[] incident = rowCols[r];
                        int incLen = rowColLen[r];
                        if (incident == null) continue;
                        int candCol = -1;
                        double candVal = 0.0;
                        int activeInc = 0;
                        for (int ii = 0; ii < incLen; ii++) {
                            int c = incident[ii];
                            if (colDone[c]) continue;
                            int len = dynColLen[c];
                            int[] rows = dynColRows[c];
                            double[] vals = dynColVals[c];
                            for (int k = 0; k < len; k++) {
                                if (rows[k] == r && Math.abs(vals[k]) > luZeroTol) {
                                    candCol = c;
                                    candVal = vals[k];
                                    activeInc++;
                                    break;
                                }
                            }
                            if (activeInc > 1) break;
                        }
                        if (activeInc == 1 && candCol >= 0) {
                            int len = dynColLen[candCol];
                            int[] rows = dynColRows[candCol];
                            double[] vals = dynColVals[candCol];
                            double colMax = 0.0;
                            for (int k = 0; k < len; k++) {
                                if (!rowDone[rows[k]]) {
                                    double av = Math.abs(vals[k]);
                                    if (av > colMax) colMax = av;
                                }
                            }
                            if (Math.abs(candVal) >= luPivotThreshold * colMax && colMax > luZeroTol) {
                                pivCol = candCol;
                                pivRow = r;
                                pivVal = candVal;
                                break;
                            }
                        }
                    }
                }

                // Fast path 2: Markowitz minimum (rowDeg - 1) * (colDeg - 1) over active columns only.
                if (pivCol < 0) {
                    long bestMarkowitz = Long.MAX_VALUE;
                    double bestAbs = 0.0;
                    for (int ai = 0; ai < activeColCount; ai++) {
                        int c = activeCols[ai];
                        int len = dynColLen[c];
                        int[] rows = dynColRows[c];
                        double[] vals = dynColVals[c];
                        double colMax = 0.0;
                        int activeColDeg = 0;
                        for (int k = 0; k < len; k++) {
                            if (!rowDone[rows[k]]) {
                                double av = Math.abs(vals[k]);
                                if (av > luZeroTol) {
                                    activeColDeg++;
                                    if (av > colMax) colMax = av;
                                }
                            }
                        }
                        colCounts[c] = activeColDeg;
                        if (colMax <= luZeroTol) {
                            return false; // Singular basis column.
                        }
                        double thresh = luPivotThreshold * colMax;
                        long cm1 = Math.max(0, activeColDeg - 1);
                        for (int k = 0; k < len; k++) {
                            int r = rows[k];
                            if (rowDone[r]) continue;
                            double v = vals[k];
                            double av = Math.abs(v);
                            if (av < thresh) continue;
                            long mk = cm1 * Math.max(0, rowCounts[r] - 1);
                            if (mk < bestMarkowitz || (mk == bestMarkowitz && av > bestAbs)) {
                                bestMarkowitz = mk;
                                bestAbs = av;
                                pivCol = c;
                                pivRow = r;
                                pivVal = v;
                                if (mk == 0L) break;
                            }
                        }
                        if (bestMarkowitz == 0L) break;
                    }
                }

                if (pivCol < 0 || Math.abs(pivVal) <= luZeroTol) {
                    return false;
                }

                rowPerm[step] = pivRow;
                colPerm[step] = pivCol;
                uDiag[step] = pivVal;
                rowDone[pivRow] = true;
                colDone[pivCol] = true;
                int pPos = activeColPos[pivCol];
                int lastCol = activeCols[--activeColCount];
                activeCols[pPos] = lastCol;
                activeColPos[lastCol] = pPos;

                // Collect L column (remaining active rows in pivCol).
                int pLen = dynColLen[pivCol];
                int[] pRows = dynColRows[pivCol];
                double[] pVals = dynColVals[pivCol];
                int lStepStart = lSize;
                for (int k = 0; k < pLen; k++) {
                    int r = pRows[k];
                    if (rowDone[r]) continue;
                    double v = pVals[k];
                    if (Math.abs(v) > luZeroTol) {
                        ensureLCapacity(lSize + 1);
                        lRow[lSize] = r;
                        lVal[lSize] = v / pivVal;
                        lSize++;
                        if (--rowCounts[r] == 1) {
                            pushSingletonRow(r);
                        }
                    }
                }

                // Collect U row (pivRow entries ONLY across sparse incident columns) and perform Gaussian update.
                boolean hasL = lSize > lStepStart;
                int[] incident = rowCols[pivRow];
                int incLen = rowColLen[pivRow];
                if (incident != null) {
                    for (int ii = 0; ii < incLen; ii++) {
                        int c = incident[ii];
                        if (colDone[c]) continue;
                        int len = dynColLen[c];
                        int[] rows = dynColRows[c];
                        double[] vals = dynColVals[c];
                        double uEntry = 0.0;
                        int foundIdx = -1;
                        for (int k = 0; k < len; k++) {
                            if (rows[k] == pivRow) {
                                uEntry = vals[k];
                                foundIdx = k;
                                break;
                            }
                        }
                        if (foundIdx < 0) continue;
                        // Remove pivRow from column c.
                        rows[foundIdx] = rows[len - 1];
                        vals[foundIdx] = vals[len - 1];
                        dynColLen[c] = len - 1;
                        colCounts[c]--;
                        if (Math.abs(uEntry) <= luZeroTol) {
                            if (colCounts[c] == 1) pushSingletonCol(c);
                            continue;
                        }

                        ensureUCapacity(uSize + 1);
                        uCol[uSize] = c;
                        uVal[uSize] = uEntry;
                        uSize++;

                        if (hasL) {
                            // Scatter column c into denseRow, subtract uEntry * L[:, step], gather back.
                            scatterSubtractGather(c, lStepStart, lSize, uEntry);
                        } else if (colCounts[c] == 1) {
                            pushSingletonCol(c);
                        }
                    }
                }
            }
            lStart[m] = lSize;
            uStart[m] = uSize;
            buildTransposeIndices();
            return true;
        }

        private void buildTransposeIndices() {
            for (int k = 0; k < m; k++) {
                rowPosOf[rowPerm[k]] = k;
                colPosOf[colPerm[k]] = k;
            }

            // Populate step-indexed L and U targets for hypersparse Gilbert-Peierls DFS.
            if (lStep.length < lSize) {
                lStep = new int[Math.max(lSize, lStep.length * 2)];
            }
            for (int i = 0; i < lSize; i++) {
                lStep[i] = rowPosOf[lRow[i]];
            }
            if (uStep.length < uSize) {
                uStep = new int[Math.max(uSize, uStep.length * 2)];
            }
            for (int i = 0; i < uSize; i++) {
                uStep[i] = colPosOf[uCol[i]];
            }

            // Build U column-CSC (indexed by elimination step k = colPosOf[c], targeting step ucStep[i] < k).
            Arrays.fill(ucStart, 0);
            for (int i = 0; i < uSize; i++) {
                ucStart[uStep[i] + 1]++;
            }
            for (int k = 0; k < m; k++) {
                ucStart[k + 1] += ucStart[k];
            }
            if (ucStep.length < uSize) {
                int cap = Math.max(uSize, ucStep.length * 2);
                ucStep = new int[cap];
                ucVal = new double[cap];
            }
            System.arraycopy(ucStart, 0, colCounts, 0, m);
            for (int k = 0; k < m; k++) {
                int s = uStart[k];
                int e = uStart[k + 1];
                for (int i = s; i < e; i++) {
                    int dst = colCounts[uStep[i]]++;
                    ucStep[dst] = k;
                    ucVal[dst] = uVal[i];
                }
            }

            // Build L row-CSR (indexed by elimination step j = rowPosOf[r], targeting step lrStep[i] < j).
            Arrays.fill(lrStart, 0);
            for (int i = 0; i < lSize; i++) {
                lrStart[lStep[i] + 1]++;
            }
            for (int k = 0; k < m; k++) {
                lrStart[k + 1] += lrStart[k];
            }
            if (lrStep.length < lSize) {
                int cap = Math.max(lSize, lrStep.length * 2);
                lrStep = new int[cap];
                lrVal = new double[cap];
            }
            System.arraycopy(lrStart, 0, rowCounts, 0, m);
            for (int k = 0; k < m; k++) {
                int s = lStart[k];
                int e = lStart[k + 1];
                for (int i = s; i < e; i++) {
                    int dst = rowCounts[lStep[i]]++;
                    lrStep[dst] = k;
                    lrVal[dst] = lVal[i];
                }
            }
        }

        /**
         * Gilbert-Peierls iterative post-order DFS computing exact topological reachability of
         * {@code seeds[0..seedCount-1]} in a triangular factor DAG. Popping {@code outTopo} from
         * {@code topoTop - 1} down to {@code 0} visits every parent strictly before its children.
         */
        private int computeReach(int[] seeds, int seedCount, int[] adjStart, int[] adjTarget, int[] outTopo) {
            int epoch = ++dfsEpoch;
            if (epoch == Integer.MAX_VALUE) {
                Arrays.fill(dfsMark, 0);
                dfsEpoch = 1;
                epoch = 1;
            }
            int topoTop = 0;
            for (int si = 0; si < seedCount; si++) {
                int root = seeds[si];
                if (dfsMark[root] == epoch) continue;
                int stackTop = 0;
                dfsMark[root] = epoch;
                dfsNode[0] = root;
                dfsEdge[0] = adjStart[root];
                while (stackTop >= 0) {
                    int u = dfsNode[stackTop];
                    int ei = dfsEdge[stackTop];
                    int end = adjStart[u + 1];
                    if (ei < end) {
                        dfsEdge[stackTop] = ei + 1;
                        int v = adjTarget[ei];
                        if (dfsMark[v] != epoch) {
                            dfsMark[v] = epoch;
                            stackTop++;
                            dfsNode[stackTop] = v;
                            dfsEdge[stackTop] = adjStart[v];
                        }
                    } else {
                        outTopo[topoTop++] = u;
                        stackTop--;
                    }
                }
            }
            return topoTop;
        }

        private void scatterSubtractGather(int c, int lFrom, int lTo, double uEntry) {
            int len = dynColLen[c];
            int[] rows = dynColRows[c];
            double[] vals = dynColVals[c];

            // Reuse denseRow as sparse accumulator indexed by row.
            int activeTouched = 0;
            for (int k = 0; k < len; k++) {
                int r = rows[k];
                if (!rowDone[r]) {
                    denseRow[r] = vals[k];
                    touchedCols[activeTouched++] = r;
                    colInTouched[r] = true;
                }
            }
            for (int li = lFrom; li < lTo; li++) {
                int r = lRow[li];
                double sub = uEntry * lVal[li];
                if (!colInTouched[r]) {
                    colInTouched[r] = true;
                    touchedCols[activeTouched++] = r;
                    denseRow[r] = -sub;
                    rowCounts[r]++;
                    pushRowCol(r, c);
                } else {
                    denseRow[r] -= sub;
                }
            }
            if (dynColRows[c].length < activeTouched) {
                int newCap = Math.max(activeTouched * 2, 8);
                dynColRows[c] = new int[newCap];
                dynColVals[c] = new double[newCap];
            }
            int[] outR = dynColRows[c];
            double[] outV = dynColVals[c];
            int w = 0;
            for (int i = 0; i < activeTouched; i++) {
                int r = touchedCols[i];
                colInTouched[r] = false;
                double v = denseRow[r];
                denseRow[r] = 0.0;
                if (Math.abs(v) > luZeroTol) {
                    outR[w] = r;
                    outV[w] = v;
                    w++;
                } else {
                    int rc = Math.max(0, rowCounts[r] - 1);
                    rowCounts[r] = rc;
                    if (rc == 1) {
                        pushSingletonRow(r);
                    }
                }
            }
            dynColLen[c] = w;
            colCounts[c] = w;
            if (w == 1) {
                pushSingletonCol(c);
            }
        }

        boolean @Nullable [] repairSingularPositions(
            int[] basis,
            byte[] status,
            int n,
            int[] artRow,
            double[] artSign,
            double[] artUb,
            boolean phaseOne
        ) {
            boolean[] repaired = new boolean[m];
            boolean[] artInBasis = new boolean[m];
            for (int i = 0; i < m; i++) {
                if (colDone[i] && basis[i] >= n && basis[i] - n < m) {
                    artInBasis[basis[i] - n] = true;
                }
            }
            int freeRowCursor = 0;
            int freeArtCursor = 0;
            for (int c = 0; c < m; c++) {
                if (colDone[c]) continue;
                while (freeRowCursor < m && rowDone[freeRowCursor]) {
                    freeRowCursor++;
                }
                while (freeArtCursor < m && artInBasis[freeArtCursor]) {
                    freeArtCursor++;
                }
                if (freeRowCursor >= m || freeArtCursor >= m) {
                    return null;
                }
                int oldCol = basis[c];
                if (oldCol >= 0 && status[oldCol] != statusFixed) {
                    status[oldCol] = statusLower;
                }
                int artCol = n + freeArtCursor;
                artRow[freeArtCursor] = freeRowCursor;
                artSign[freeArtCursor] = 1.0;
                artUb[freeArtCursor] = phaseOne ? Double.POSITIVE_INFINITY : 0.0;
                artInBasis[freeArtCursor] = true;
                freeArtCursor++;
                basis[c] = artCol;
                status[artCol] = statusBasic;
                rowDone[freeRowCursor] = true;
                repaired[c] = true;
            }
            return repaired;
        }

        boolean appendEta(int pivotPos, double[] dir, int[] nzIdx, int nzCount) {
            if (etaCount >= maxEta) {
                return false;
            }
            double piv = dir[pivotPos];
            if (Math.abs(piv) <= luZeroTol) {
                return false;
            }
            ensureEtaCapacity(etaNnz + nzCount);
            etaPivotPos[etaCount] = pivotPos;
            etaPivotVal[etaCount] = piv;
            etaStart[etaCount] = etaNnz;
            int minI = Integer.MAX_VALUE;
            int maxI = -1;
            for (int k = 0; k < nzCount; k++) {
                int i = nzIdx[k];
                if (i == pivotPos) continue;
                double v = dir[i];
                if (Math.abs(v) > luZeroTol) {
                    etaIdx[etaNnz] = i;
                    etaVal[etaNnz] = v;
                    etaNnz++;
                    if (i < minI) minI = i;
                    if (i > maxI) maxI = i;
                }
            }
            etaMinIdx[etaCount] = minI;
            etaMaxIdx[etaCount] = maxI;
            etaCount++;
            etaStart[etaCount] = etaNnz;
            return true;
        }

        /**
         * Hypersparse Gilbert-Peierls FTRAN solving B x = a_col in O(nnz(x) + etaCount) time
         * without scanning 0..m-1, returning the count of nonzeros written into {@code nzOut[0..nz-1]}.
         */
        @SuppressWarnings("PMD.ArrayIsStoredDirectly") // tracks caller's private scratch array identity for sparse clear
        int solveFtranColumn(
            int col,
            ScaledProblem sp,
            int n,
            int[] artRow,
            double[] artSign,
            double[] out,
            int[] nzOut
        ) {
            if (out == lastFtranOut) {
                for (int i = 0; i < lastFtranCount; i++) {
                    out[lastFtranIdx[i]] = 0.0;
                }
            } else {
                Arrays.fill(out, 0.0);
                lastFtranOut = out;
            }

            // denseStep is invariant zero upon entry; load sparse a_col directly in step coordinates.
            int seedCount = 0;
            if (col < n) {
                int[] colStart = sp.colStart();
                int[] rowIdx = sp.rowIdx();
                double[] values = sp.values();
                for (int k = colStart[col]; k < colStart[col + 1]; k++) {
                    int st = rowPosOf[rowIdx[k]];
                    denseStep[st] = values[k];
                    seedSteps[seedCount++] = st;
                }
            } else {
                int a = col - n;
                int st = rowPosOf[artRow[a]];
                denseStep[st] = artSign[a];
                seedSteps[seedCount++] = st;
            }

            // 1. Hypersparse forward L solve (Gilbert-Peierls reach over lStart/lStep).
            int lTopo = computeReach(seedSteps, seedCount, lStart, lStep, topoStack);
            for (int ti = lTopo - 1; ti >= 0; ti--) {
                int k = topoStack[ti];
                double piv = denseStep[k];
                if (piv == 0.0) continue;
                int s = lStart[k];
                int e = lStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseStep[lStep[i]] -= lVal[i] * piv;
                }
            }

            // 2. Hypersparse backward U solve (Gilbert-Peierls reach over ucStart/ucStep), clearing denseStep.
            System.arraycopy(topoStack, 0, seedSteps, 0, lTopo);
            int uTopo = computeReach(seedSteps, lTopo, ucStart, ucStep, topoStack);
            int oEpoch = ++outEpoch;
            if (oEpoch == Integer.MAX_VALUE) {
                Arrays.fill(outMark, 0);
                outEpoch = 1;
                oEpoch = 1;
            }
            int touchedOut = 0;
            for (int ti = uTopo - 1; ti >= 0; ti--) {
                int k = topoStack[ti];
                double val = denseStep[k];
                if (val == 0.0) continue;
                denseStep[k] = 0.0;
                double x = val / uDiag[k];
                int c = colPerm[k];
                out[c] = x;
                outMark[c] = oEpoch;
                lastFtranIdx[touchedOut++] = c;
                int s = ucStart[k];
                int e = ucStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseStep[ucStep[i]] -= ucVal[i] * x;
                }
            }

            // 3. Apply PFI eta updates forward, tracking any newly touched positions in lastFtranIdx.
            for (int e = 0; e < etaCount; e++) {
                int p = etaPivotPos[e];
                double t = out[p];
                if (t == 0.0) continue;
                t /= etaPivotVal[e];
                out[p] = t;
                int s = etaStart[e];
                int end = etaStart[e + 1];
                for (int i = s; i < end; i++) {
                    int idx = etaIdx[i];
                    if (outMark[idx] != oEpoch) {
                        outMark[idx] = oEpoch;
                        lastFtranIdx[touchedOut++] = idx;
                    }
                    out[idx] -= etaVal[i] * t;
                }
            }
            lastFtranCount = touchedOut;

            // 4. Compact exact nonzeros over only the touched subset.
            int nz = 0;
            for (int i = 0; i < touchedOut; i++) {
                int idx = lastFtranIdx[i];
                if (out[idx] != 0.0) {
                    nzOut[nz++] = idx;
                }
            }
            return nz;
        }

        /**
         * Hypersparse Gilbert-Peierls unit-vector BTRAN solving B^T pi = e_{unitPos} in O(nnz(pi))
         * time without scanning 0..m-1, returning nonzeros written into {@code nzOut[0..nz-1]}.
         */
        int solveBtranUnit(int unitPos, double[] piOut, int[] nzOut) {
            int oEpoch = ++outEpoch;
            if (oEpoch == Integer.MAX_VALUE) {
                Arrays.fill(outMark, 0);
                outEpoch = 1;
                oEpoch = 1;
            }
            denseRow[unitPos] = 1.0;
            outMark[unitPos] = oEpoch;
            int etaTouched = 0;
            seedSteps[etaTouched++] = colPosOf[unitPos];
            int minNz = unitPos;
            int maxNz = unitPos;

            // 1. Apply PFI eta updates backward (E^-T) with bounding-box skip and touched-seed tracking.
            for (int e = etaCount - 1; e >= 0; e--) {
                int p = etaPivotPos[e];
                double sum = denseRow[p];
                if (etaMaxIdx[e] >= minNz && etaMinIdx[e] <= maxNz) {
                    int s = etaStart[e];
                    int end = etaStart[e + 1];
                    for (int i = s; i < end; i++) {
                        sum -= etaVal[i] * denseRow[etaIdx[i]];
                    }
                }
                if (sum != 0.0) {
                    denseRow[p] = sum / etaPivotVal[e];
                    if (outMark[p] != oEpoch) {
                        outMark[p] = oEpoch;
                        seedSteps[etaTouched++] = colPosOf[p];
                    }
                    if (p < minNz) minNz = p;
                    if (p > maxNz) maxNz = p;
                } else {
                    denseRow[p] = 0.0;
                }
            }

            // 2. Hypersparse forward U^T solve (Gilbert-Peierls reach over uStart/uStep), clearing denseRow.
            int uTopo = computeReach(seedSteps, etaTouched, uStart, uStep, topoStack);
            for (int ti = uTopo - 1; ti >= 0; ti--) {
                int k = topoStack[ti];
                int pc = colPerm[k];
                double raw = denseRow[pc];
                if (raw == 0.0) continue;
                denseRow[pc] = 0.0;
                double z = raw / uDiag[k];
                denseStep[k] = z;
                int s = uStart[k];
                int e = uStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseRow[uCol[i]] -= uVal[i] * z;
                }
            }

            // 3. Hypersparse backward L^T solve (Gilbert-Peierls reach over lrStart/lrStep), clearing denseStep.
            System.arraycopy(topoStack, 0, seedSteps, 0, uTopo);
            int lTopo = computeReach(seedSteps, uTopo, lrStart, lrStep, topoStack);
            int nz = 0;
            for (int ti = lTopo - 1; ti >= 0; ti--) {
                int j = topoStack[ti];
                double z = denseStep[j];
                if (z == 0.0) continue;
                denseStep[j] = 0.0;
                int pr = rowPerm[j];
                piOut[pr] = z;
                nzOut[nz++] = pr;
                int s = lrStart[j];
                int e = lrStart[j + 1];
                for (int i = s; i < e; i++) {
                    denseStep[lrStep[i]] -= lrVal[i] * z;
                }
            }
            return nz;
        }

        /** Solves B x = rhs (input may alias denseWork, must not alias out). */
        void solveFtran(double[] rhs, double[] out) {
            if (out == lastFtranOut) {
                lastFtranOut = null;
            }
            for (int k = 0; k < m; k++) {
                denseStep[k] = rhs[rowPerm[k]];
            }

            // 1. Forward L solve (in elimination-step coordinates).
            for (int k = 0; k < m; k++) {
                double piv = denseStep[k];
                if (piv == 0.0) continue;
                int s = lStart[k];
                int e = lStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseStep[lStep[i]] -= lVal[i] * piv;
                }
            }

            // 2. Sparse column-scatter backward U solve (clears denseStep in-place).
            for (int k = m - 1; k >= 0; k--) {
                double val = denseStep[k];
                if (val == 0.0) {
                    out[colPerm[k]] = 0.0;
                    continue;
                }
                denseStep[k] = 0.0;
                double x = val / uDiag[k];
                out[colPerm[k]] = x;
                int s = ucStart[k];
                int e = ucStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseStep[ucStep[i]] -= ucVal[i] * x;
                }
            }

            // 3. Apply PFI eta updates forward.
            for (int e = 0; e < etaCount; e++) {
                int p = etaPivotPos[e];
                double t = out[p] / etaPivotVal[e];
                out[p] = t;
                if (t == 0.0) continue;
                int s = etaStart[e];
                int end = etaStart[e + 1];
                for (int i = s; i < end; i++) {
                    out[etaIdx[i]] -= etaVal[i] * t;
                }
            }
        }

        /** Solves B^T pi = cB (cB is modified in-place or copied; pi written in original row coordinates). */
        void solveBtran(double[] cB, double[] piOut) {
            System.arraycopy(cB, 0, denseRow, 0, m);

            // 1. Apply PFI eta updates backward (E^-T).
            for (int e = etaCount - 1; e >= 0; e--) {
                int p = etaPivotPos[e];
                double sum = denseRow[p];
                int s = etaStart[e];
                int end = etaStart[e + 1];
                for (int i = s; i < end; i++) {
                    sum -= etaVal[i] * denseRow[etaIdx[i]];
                }
                denseRow[p] = sum / etaPivotVal[e];
            }

            // 2. Forward U^T solve (clears denseRow in-place, writes denseStep).
            for (int k = 0; k < m; k++) {
                int pc = colPerm[k];
                double raw = denseRow[pc];
                if (raw == 0.0) {
                    continue;
                }
                denseRow[pc] = 0.0;
                double z = raw / uDiag[k];
                denseStep[k] = z;
                int s = uStart[k];
                int e = uStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseRow[uCol[i]] -= uVal[i] * z;
                }
            }

            // 3. Sparse row-scatter backward L^T solve (clears denseStep, writes piOut).
            for (int j = m - 1; j >= 0; j--) {
                double z = denseStep[j];
                denseStep[j] = 0.0;
                piOut[rowPerm[j]] = z;
                if (z == 0.0) continue;
                int s = lrStart[j];
                int e = lrStart[j + 1];
                for (int i = s; i < e; i++) {
                    denseStep[lrStep[i]] -= lrVal[i] * z;
                }
            }
        }

        private void ensureLCapacity(int needed) {
            if (needed <= lRow.length) return;
            int cap = Math.max(needed, lRow.length * 2);
            lRow = Arrays.copyOf(lRow, cap);
            lVal = Arrays.copyOf(lVal, cap);
        }

        private void ensureUCapacity(int needed) {
            if (needed <= uCol.length) return;
            int cap = Math.max(needed, uCol.length * 2);
            uCol = Arrays.copyOf(uCol, cap);
            uVal = Arrays.copyOf(uVal, cap);
        }

        private void ensureEtaCapacity(int needed) {
            if (needed <= etaIdx.length) return;
            int cap = Math.max(needed, etaIdx.length * 2);
            etaIdx = Arrays.copyOf(etaIdx, cap);
            etaVal = Arrays.copyOf(etaVal, cap);
        }
    }
}
