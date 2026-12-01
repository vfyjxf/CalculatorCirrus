package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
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

    private static final double feasTol = 1e-7;
    private static final double dualTol = 1e-7;
    private static final double pivotTol = 1e-9;
    private static final double harrisTol = 1e-7;
    private static final double luPivotThreshold = 0.1;
    private static final double luZeroTol = 1e-12;
    private static final double stepDegenerateTol = 1e-12;
    private static final double phaseOneTol = 1e-6;
    private static final int blandTriggerDegeneratePivots = 20;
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
        int pivots
    ) {}

    public record RayResult(boolean found, double[] recipeWeights, double totalPositiveNet) {}

    /**
     * Solves {@code problem} using two-phase upper-bounded Revised Simplex.
     */
    public static SolveResult solve(
        SparseLpProblem problem,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget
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

        // 1. Power-of-2 Ruiz row/column equilibration (zero mantissa rounding error).
        ScaledProblem sp = equilibrate(problem);

        // 2. Initialize solver workspace with up to m artificial variables for Phase I.
        SimplexState st = new SimplexState(sp, problem, budget);

        // 3. Try warm-start basis if dimensions match and basis is primal feasible.
        boolean warmReady = false;
        if (warmStart != null
                && warmStart.numRows() == m
                && warmStart.numCols() == n) {
            warmReady = st.tryInstallWarmStart(warmStart);
        }

        // 4. Phase I if warm-start was unavailable or primal infeasible.
        if (!warmReady) {
            st.initPhaseOneBasis();
            Status p1Status = st.runSimplex(true);
            if (p1Status == Status.budgetExceeded) {
                return new SolveResult(Status.budgetExceeded, Double.NaN, new double[n], new double[m], null, null, st.totalPivots);
            }
            if (p1Status != Status.optimal) {
                return new SolveResult(Status.numericalError, Double.NaN, new double[n], new double[m], null, null, st.totalPivots);
            }
            double p1Obj = st.phaseOneObjective();
            if (p1Obj > phaseOneTol * (1.0 + sp.rhsNorm)) {
                double[] farkasDual = st.unscaledDual(true);
                return new SolveResult(Status.infeasible, Double.POSITIVE_INFINITY, new double[n], farkasDual, null, null, st.totalPivots);
            }
            st.driveOutArtificials();
        }

        // 5. Phase II: optimize original objective.
        Status p2Status = st.runSimplex(false);
        if (p2Status == Status.optimal) {
            double[] primal = st.unscaledPrimal();
            double[] dual = st.unscaledDual(false);
            double obj = 0.0;
            for (int j = 0; j < n; j++) {
                obj += problem.cost()[j] * primal[j];
            }
            WarmStartBasis basis = st.exportWarmStart();
            return new SolveResult(Status.optimal, obj, primal, dual, null, basis, st.totalPivots);
        }
        if (p2Status == Status.unbounded) {
            double[] primal = st.unscaledPrimal();
            double[] dual = st.unscaledDual(false);
            double[] ray = st.unscaledRay();
            return new SolveResult(Status.unbounded, Double.NEGATIVE_INFINITY, primal, dual, ray, null, st.totalPivots);
        }
        return new SolveResult(p2Status, Double.NaN, new double[n], new double[m], null, null, st.totalPivots);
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

    private static ScaledProblem equilibrate(SparseLpProblem p) {
        int m = p.numRows();
        int n = p.numCols();
        int[] colStart = p.colStart();
        int[] rowIdx = p.rowIdx();
        double[] origVal = p.values();
        int nnz = origVal.length;

        int[] rowExp = new int[m];
        int[] colExp = new int[n];
        double[] rowScale = new double[m];
        double[] colScale = new double[n];
        Arrays.fill(rowScale, 1.0);
        Arrays.fill(colScale, 1.0);

        double[] rowMax = new double[m];
        for (int pass = 0; pass < 4; pass++) {
            Arrays.fill(rowMax, 0.0);
            for (int j = 0; j < n; j++) {
                double cs = colScale[j];
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    int r = rowIdx[k];
                    double av = Math.abs(origVal[k]) * rowScale[r] * cs;
                    if (av > rowMax[r]) {
                        rowMax[r] = av;
                    }
                }
            }
            for (int i = 0; i < m; i++) {
                if (rowMax[i] > 0.0) {
                    int e = -(Math.getExponent(rowMax[i]) >> 1);
                    int next = clampExp(rowExp[i] + e);
                    rowExp[i] = next;
                    rowScale[i] = Math.scalb(1.0, next);
                }
            }
            for (int j = 0; j < n; j++) {
                double cm = 0.0;
                double cs = colScale[j];
                for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                    double av = Math.abs(origVal[k]) * rowScale[rowIdx[k]] * cs;
                    if (av > cm) {
                        cm = av;
                    }
                }
                if (cm > 0.0) {
                    int e = -(Math.getExponent(cm) >> 1);
                    int next = clampExp(colExp[j] + e);
                    colExp[j] = next;
                    colScale[j] = Math.scalb(1.0, next);
                }
            }
        }

        double[] sVal = new double[nnz];
        for (int j = 0; j < n; j++) {
            double cs = colScale[j];
            for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                sVal[k] = origVal[k] * rowScale[rowIdx[k]] * cs;
            }
        }
        double[] sRhs = new double[m];
        double rhsNorm = 0.0;
        for (int i = 0; i < m; i++) {
            sRhs[i] = p.rhs()[i] * rowScale[i];
            double ar = Math.abs(sRhs[i]);
            if (ar > rhsNorm) {
                rhsNorm = ar;
            }
        }

        double[] sUb = new double[n];
        int[] costExps = new int[n];
        int costExpCount = 0;
        for (int j = 0; j < n; j++) {
            double u = p.upperBound()[j];
            sUb[j] = Double.isFinite(u) ? u / colScale[j] : Double.POSITIVE_INFINITY;
            double ac = Math.abs(p.cost()[j] * colScale[j]);
            if (ac > 1e-12 && Double.isFinite(ac)) {
                costExps[costExpCount++] = Math.getExponent(ac);
            }
        }
        double costScale = 1.0;
        if (costExpCount > 0) {
            Arrays.sort(costExps, 0, costExpCount);
            int medianExp = costExps[costExpCount / 2];
            int ce = -clampExp(medianExp);
            costScale = Math.scalb(1.0, ce);
        }
        double[] sCost = new double[n];
        for (int j = 0; j < n; j++) {
            sCost[j] = p.cost()[j] * colScale[j] * costScale;
        }
        return new ScaledProblem(m, n, colStart, rowIdx, sVal, sRhs, sCost, sUb, rowScale, colScale, costScale, rhsNorm);
    }

    private static int clampExp(int e) {
        return Math.max(-40, Math.min(40, e));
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
        private final int m;
        private final int n;
        private final int maxEta;
        private final int maxPivots;

        private int numArt;
        private final int[] artRow;
        private final double[] artSign;
        private final double[] artUb;

        private final int[] basis;
        private final byte[] status;
        private final double[] xB;
        private final double[] pi;
        private final double[] devexWeight;
        private final boolean[] devexRef;

        private final double[] workCol;
        private final double[] ftranDir;
        private final double[] btranWork;
        private final SparseBasisLu lu;

        private int totalPivots;
        private int lastUnboundedCol = -1;
        private double lastUnboundedSign = 1.0;

        SimplexState(ScaledProblem sp, SparseLpProblem orig, @Nullable WorkBudget budget) {
            this.sp = sp;
            this.orig = orig;
            this.budget = budget;
            this.m = sp.m();
            this.n = sp.n();
            this.maxEta = Math.min(64, Math.max(24, m / 5));
            this.maxPivots = Math.max(3000, Math.min(25000, 14 * m + 2 * n));

            this.artRow = new int[m];
            this.artSign = new double[m];
            this.artUb = new double[m];

            this.basis = new int[m];
            this.status = new byte[n + m];
            this.xB = new double[m];
            this.pi = new double[m];
            this.devexWeight = new double[n + m];
            this.devexRef = new boolean[n + m];
            Arrays.fill(devexWeight, 1.0);

            this.workCol = new double[m];
            this.ftranDir = new double[m];
            this.btranWork = new double[m];
            this.lu = new SparseBasisLu(m, maxEta);
        }

        boolean tryInstallWarmStart(WarmStartBasis warm) {
            int[] wb = warm.basisCols();
            byte[] ws = warm.colStatus();
            if (wb.length != m || ws.length != n) {
                return false;
            }
            numArt = 0;
            System.arraycopy(wb, 0, basis, 0, m);
            Arrays.fill(status, statusLower);
            for (int j = 0; j < n; j++) {
                byte st = ws[j];
                if (st == statusUpper && !Double.isFinite(sp.ub()[j])) {
                    return false;
                }
                status[j] = st;
            }
            if (!refactorizeBasis(false)) {
                return false;
            }
            recomputeBasicValues();
            for (int i = 0; i < m; i++) {
                int col = basis[i];
                double val = xB[i];
                double u = upperBoundOf(col);
                if (!Double.isFinite(val) || val < -feasTol || val > u + feasTol) {
                    return false;
                }
                if (val < 0.0) xB[i] = 0.0;
                else if (val > u) xB[i] = u;
            }
            resetDevex(false);
            return true;
        }

        void initPhaseOneBasis() {
            Arrays.fill(basis, -1);
            Arrays.fill(status, statusLower);
            numArt = 0;

            // Crash singleton columns that immediately satisfy a row with non-negative value.
            boolean[] rowCovered = new boolean[m];
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            double[] rhs = sp.rhs();

            for (int j = 0; j < n; j++) {
                int s = colStart[j];
                int e = colStart[j + 1];
                if (e - s != 1) continue;
                int r = rowIdx[s];
                if (rowCovered[r]) continue;
                double a = values[s];
                if (Math.abs(a) < 1e-9) continue;
                double val = rhs[r] / a;
                double u = sp.ub()[j];
                if (val >= -feasTol && val <= u + feasTol) {
                    rowCovered[r] = true;
                    basis[r] = j;
                    status[j] = statusBasic;
                    xB[r] = Math.max(0.0, Math.min(u, val));
                }
            }

            // Create artificial variables only for remaining uncovered rows.
            for (int i = 0; i < m; i++) {
                if (rowCovered[i]) continue;
                int artCol = n + numArt;
                artRow[numArt] = i;
                artSign[numArt] = rhs[i] < 0.0 ? -1.0 : 1.0;
                artUb[numArt] = Double.POSITIVE_INFINITY;
                numArt++;
                basis[i] = artCol;
                status[artCol] = statusBasic;
                xB[i] = Math.abs(rhs[i]);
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
                Arrays.fill(btranWork, 0.0);
                btranWork[i] = 1.0;
                lu.solveBtran(btranWork, pi);

                int bestEnter = -1;
                double bestAbs = 1e-7;
                for (int j = 0; j < n; j++) {
                    if (status[j] == statusBasic) continue;
                    double dot = dotColumn(j, pi);
                    double ad = Math.abs(dot);
                    if (ad > bestAbs) {
                        bestAbs = ad;
                        bestEnter = j;
                    }
                }
                if (bestEnter >= 0) {
                    extractColumn(bestEnter, workCol);
                    lu.solveFtran(workCol, ftranDir);
                    double piv = ftranDir[i];
                    if (Math.abs(piv) > 1e-7) {
                        double enterVal = status[bestEnter] == statusUpper ? upperBoundOf(bestEnter) : 0.0;
                        status[col] = statusLower;
                        basis[i] = bestEnter;
                        status[bestEnter] = statusBasic;
                        xB[i] = enterVal;
                        if (!lu.appendEta(i, ftranDir)) {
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
                    sum += Math.max(0.0, xB[i]);
                }
            }
            return sum;
        }

        Status runSimplex(boolean phaseOne) {
            int totalCols = phaseOne ? (n + numArt) : n;
            int degenerateRun = 0;
            boolean blandMode = false;
            int localPivots = 0;
            int refactorSinceCheck = 0;

            computeDuals(phaseOne);

            while (localPivots < maxPivots) {
                if ((localPivots & budgetCheckMask) == 0 && budget != null && budget.isHardTimeExceeded()) {
                    return Status.budgetExceeded;
                }

                // 1. Pricing.
                int enterCol = selectEnteringColumn(phaseOne, totalCols, blandMode);
                if (enterCol < 0) {
                    // Verify optimality on a fresh factorization before stopping.
                    if (lu.etaCount() > 0) {
                        if (!refactorizeBasis(phaseOne)) {
                            return Status.numericalError;
                        }
                        recomputeBasicValues();
                        clampBasicValues();
                        computeDuals(phaseOne);
                        enterCol = selectEnteringColumn(phaseOne, totalCols, blandMode);
                    }
                    if (enterCol < 0) {
                        return Status.optimal;
                    }
                }

                double enterSign = status[enterCol] == statusUpper ? -1.0 : 1.0;

                // 2. FTRAN: d = B^-1 a_q.
                extractColumn(enterCol, workCol);
                lu.solveFtran(workCol, ftranDir);

                // 3. Ratio test.
                double enterUb = upperBoundOf(enterCol);
                int leavePos = -1;
                boolean leaveToUpper = false;
                double step = enterUb;

                if (blandMode) {
                    int bestBasicVar = Integer.MAX_VALUE;
                    for (int i = 0; i < m; i++) {
                        double g = enterSign * ftranDir[i];
                        int bCol = basis[i];
                        if (g > pivotTol) {
                            double ratio = Math.max(0.0, xB[i]) / g;
                            if (ratio < step - 1e-12 || (Math.abs(ratio - step) <= 1e-12 && bCol < bestBasicVar)) {
                                step = ratio;
                                leavePos = i;
                                leaveToUpper = false;
                                bestBasicVar = bCol;
                            }
                        } else if (g < -pivotTol) {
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
                    // Harris two-pass ratio test.
                    double harrisBound = Double.isFinite(enterUb) ? enterUb + harrisTol : Double.POSITIVE_INFINITY;
                    for (int i = 0; i < m; i++) {
                        double g = enterSign * ftranDir[i];
                        if (g > pivotTol) {
                            double r = (Math.max(0.0, xB[i]) + harrisTol) / g;
                            if (r < harrisBound) {
                                harrisBound = r;
                            }
                        } else if (g < -pivotTol) {
                            double bu = upperBoundOf(basis[i]);
                            if (Double.isFinite(bu)) {
                                double r = (Math.max(0.0, bu - xB[i]) + harrisTol) / (-g);
                                if (r < harrisBound) {
                                    harrisBound = r;
                                }
                            }
                        }
                    }

                    if (!Double.isFinite(harrisBound)) {
                        // Potentially unbounded — confirm on fresh factorization before declaring.
                        if (lu.etaCount() > 0) {
                            if (!refactorizeBasis(phaseOne)) {
                                return Status.numericalError;
                            }
                            recomputeBasicValues();
                            clampBasicValues();
                            computeDuals(phaseOne);
                            continue;
                        }
                        lastUnboundedCol = enterCol;
                        lastUnboundedSign = enterSign;
                        return Status.unbounded;
                    }

                    // Pass 2: among rows whose exact ratio <= harrisBound, choose largest |g| for pivot stability.
                    double bestAbsPivot = -1.0;
                    double bestTrueStep = enterUb;
                    if (Double.isFinite(enterUb) && enterUb <= harrisBound) {
                        // Entering variable itself can flip bounds without basis change.
                        bestTrueStep = enterUb;
                    }
                    for (int i = 0; i < m; i++) {
                        double g = enterSign * ftranDir[i];
                        double absG = Math.abs(g);
                        if (g > pivotTol) {
                            double trueRatio = Math.max(0.0, xB[i]) / g;
                            if (trueRatio <= harrisBound && absG > bestAbsPivot) {
                                bestAbsPivot = absG;
                                bestTrueStep = trueRatio;
                                leavePos = i;
                                leaveToUpper = false;
                            }
                        } else if (g < -pivotTol) {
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
                    // If entering variable bound flip is strictly smaller than the chosen leaving row, prefer flip.
                    if (Double.isFinite(enterUb) && enterUb < bestTrueStep - feasTol) {
                        leavePos = -1;
                        step = enterUb;
                    } else {
                        step = Math.max(0.0, bestTrueStep);
                    }
                }

                if (leavePos < 0 && !Double.isFinite(step)) {
                    if (lu.etaCount() > 0) {
                        if (!refactorizeBasis(phaseOne)) {
                            return Status.numericalError;
                        }
                        recomputeBasicValues();
                        clampBasicValues();
                        computeDuals(phaseOne);
                        continue;
                    }
                    lastUnboundedCol = enterCol;
                    lastUnboundedSign = enterSign;
                    return Status.unbounded;
                }

                // 4. Update primal values & basis.
                if (leavePos < 0) {
                    // Bound flip of entering variable (no basis change).
                    double delta = enterSign * step;
                    for (int i = 0; i < m; i++) {
                        double di = ftranDir[i];
                        if (di != 0.0) {
                            xB[i] -= delta * di;
                        }
                    }
                    status[enterCol] = (status[enterCol] == statusLower) ? statusUpper : statusLower;
                } else {
                    double piv = ftranDir[leavePos];
                    if (Math.abs(piv) < 1e-10) {
                        if (lu.etaCount() > 0) {
                            if (!refactorizeBasis(phaseOne)) {
                                return Status.numericalError;
                            }
                            recomputeBasicValues();
                            clampBasicValues();
                            computeDuals(phaseOne);
                            continue;
                        }
                        return Status.numericalError;
                    }

                    double delta = enterSign * step;
                    double enterStart = status[enterCol] == statusUpper ? enterUb : 0.0;
                    for (int i = 0; i < m; i++) {
                        double di = ftranDir[i];
                        if (di != 0.0) {
                            xB[i] -= delta * di;
                        }
                    }
                    int leaveCol = basis[leavePos];
                    xB[leavePos] = enterStart + delta;
                    status[leaveCol] = leaveToUpper ? statusUpper : statusLower;
                    status[enterCol] = statusBasic;
                    basis[leavePos] = enterCol;

                    // Update approximate Devex weight for leaving variable.
                    updateDevex(enterCol, leaveCol, leavePos, piv);

                    boolean needRefactor = Math.abs(piv) < 1e-6 || !lu.appendEta(leavePos, ftranDir);
                    if (needRefactor) {
                        if (!refactorizeBasis(phaseOne)) {
                            return Status.numericalError;
                        }
                        recomputeBasicValues();
                        clampBasicValues();
                        refactorSinceCheck = 0;
                    } else {
                        refactorSinceCheck++;
                        if (refactorSinceCheck >= maxEta) {
                            if (!refactorizeBasis(phaseOne)) {
                                return Status.numericalError;
                            }
                            recomputeBasicValues();
                            clampBasicValues();
                            refactorSinceCheck = 0;
                        }
                    }
                }

                // 5. Degeneracy tracking & Bland switch (scale threshold with m so structural zero-RHS
                //    basis building on large crafting cones never falsely disables Devex steepest-edge).
                int blandTrigger = Math.max(blandTriggerDegeneratePivots, Math.min(200, m));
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
                computeDuals(phaseOne);

                if (phaseOne && phaseOneObjective() <= 1e-11) {
                    return Status.optimal;
                }
            }
            return Status.budgetExceeded;
        }

        private int selectEnteringColumn(boolean phaseOne, int totalCols, boolean blandMode) {
            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();
            double[] costs = sp.cost();
            if (blandMode) {
                for (int j = 0; j < totalCols; j++) {
                    byte st = status[j];
                    if (st == statusBasic) continue;
                    double dot;
                    if (j < n) {
                        dot = 0.0;
                        for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                            dot += values[k] * pi[rowIdx[k]];
                        }
                    } else {
                        int a = j - n;
                        dot = artSign[a] * pi[artRow[a]];
                    }
                    double c = phaseOne ? (j >= n ? 1.0 : 0.0) : (j < n ? costs[j] : 0.0);
                    double rc = c - dot;
                    if (st == statusLower && rc < -dualTol) {
                        return j;
                    }
                    if (st == statusUpper && rc > dualTol) {
                        return j;
                    }
                }
                return -1;
            }
            int bestCol = -1;
            double bestScore = 0.0;
            for (int j = 0; j < totalCols; j++) {
                byte st = status[j];
                if (st == statusBasic) continue;
                double dot;
                if (j < n) {
                    dot = 0.0;
                    for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                        dot += values[k] * pi[rowIdx[k]];
                    }
                } else {
                    int a = j - n;
                    dot = artSign[a] * pi[artRow[a]];
                }
                double c = phaseOne ? (j >= n ? 1.0 : 0.0) : (j < n ? costs[j] : 0.0);
                double rc = c - dot;
                double viol;
                if (st == statusLower && rc < -dualTol) {
                    viol = -rc;
                } else if (st == statusUpper && rc > dualTol) {
                    viol = rc;
                } else {
                    continue;
                }
                double w = Math.max(1e-4, devexWeight[j]);
                double score = (viol * viol) / w;
                if (phaseOne && j < n) {
                    // Guide Phase-I ties strongly toward low Phase-II cost columns so Phase II starts near-optimal.
                    score /= (1.0 + Math.sqrt(Math.max(0.0, costs[j])));
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestCol = j;
                }
            }
            return bestCol;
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
            for (int i = 0; i < m; i++) {
                double u = upperBoundOf(basis[i]);
                if (xB[i] < 0.0 && xB[i] >= -1e-6) {
                    xB[i] = 0.0;
                } else if (Double.isFinite(u) && xB[i] > u && xB[i] <= u + 1e-6) {
                    xB[i] = u;
                }
            }
        }

        private void resetDevex(boolean phaseOne) {
            int total = phaseOne ? (n + numArt) : n;
            for (int j = 0; j < total; j++) {
                devexRef[j] = status[j] != statusBasic;
                devexWeight[j] = 1.0;
            }
        }

        private void updateDevex(int enterCol, int leaveCol, int leavePos, double piv) {
            double normSq = devexRef[enterCol] ? 1.0 : 0.0;
            for (int i = 0; i < m; i++) {
                if (devexRef[basis[i]]) {
                    double d = ftranDir[i];
                    normSq += d * d;
                }
            }
            double invPivSq = 1.0 / (piv * piv);
            double newLeaveWeight = Math.max(1.0, normSq * invPivSq);
            devexWeight[leaveCol] = Math.min(1e12, newLeaveWeight);
            devexWeight[enterCol] = 1.0;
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
            return new WarmStartBasis(m, n, basis, realStatus);
        }
    }

    /**
     * Singleton-peeled sparse Markowitz LU factorization with bounded PFI eta updates.
     */
    private static final class SparseBasisLu {

        private final int m;
        private final int maxEta;

        // Permutation arrays: step k eliminates rowPerm[k] with basis position colPerm[k].
        private final int[] rowPerm;
        private final int[] colPerm;
        private final double[] uDiag;

        // Sparse L columns (step k eliminates original rows lRow[lStart[k]..lStart[k+1]]).
        private final int[] lStart;
        private int[] lRow;
        private double[] lVal;
        private int lSize;

        // Sparse U rows (step k has off-diagonal entries at basis positions uCol[uStart[k]..uStart[k+1]]).
        private final int[] uStart;
        private int[] uCol;
        private double[] uVal;
        private int uSize;

        // Eta file for PFI updates between refactorizations.
        private final int[] etaPivotPos;
        private final double[] etaPivotVal;
        private final int[] etaStart;
        private int[] etaIdx;
        private double[] etaVal;
        private int etaCount;
        private int etaNnz;

        // Scratch arrays for LU construction.
        private final boolean[] rowDone;
        private final boolean[] colDone;
        private final double[] denseRow;
        private final int[] touchedCols;
        private final boolean[] colInTouched;
        private final int[] rowCounts;
        private final int[] colCounts;

        // Dynamic sparse column and row-incidence storage for O(nnz) active elimination.
        private final int[][] dynColRows;
        private final double[][] dynColVals;
        private final int[] dynColLen;
        private final int[][] rowCols;
        private final int[] rowColLen;
        private int[] colSingletonQueue;
        private int sqHead;
        private int sqTail;

        SparseBasisLu(int m, int maxEta) {
            this.m = m;
            this.maxEta = maxEta;
            this.rowPerm = new int[m];
            this.colPerm = new int[m];
            this.uDiag = new double[m];
            this.lStart = new int[m + 1];
            this.lRow = new int[Math.max(16, m * 4)];
            this.lVal = new double[Math.max(16, m * 4)];
            this.uStart = new int[m + 1];
            this.uCol = new int[Math.max(16, m * 4)];
            this.uVal = new double[Math.max(16, m * 4)];

            this.etaPivotPos = new int[maxEta];
            this.etaPivotVal = new double[maxEta];
            this.etaStart = new int[maxEta + 1];
            this.etaIdx = new int[Math.max(32, maxEta * 16)];
            this.etaVal = new double[Math.max(32, maxEta * 16)];

            this.rowDone = new boolean[m];
            this.colDone = new boolean[m];
            this.denseRow = new double[m];
            this.touchedCols = new int[m];
            this.colInTouched = new boolean[m];
            this.rowCounts = new int[m];
            this.colCounts = new int[m];

            this.dynColRows = new int[m][];
            this.dynColVals = new double[m][];
            this.dynColLen = new int[m];
            this.rowCols = new int[m][];
            this.rowColLen = new int[m];
            this.colSingletonQueue = new int[Math.max(16, m * 2)];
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
            Arrays.fill(rowDone, false);
            Arrays.fill(colDone, false);
            Arrays.fill(rowCounts, 0);
            Arrays.fill(colCounts, 0);
            Arrays.fill(rowColLen, 0);

            int[] colStart = sp.colStart();
            int[] rowIdx = sp.rowIdx();
            double[] values = sp.values();

            // Load active columns of B into dynamic sparse columns + row-incidence lists.
            for (int c = 0; c < m; c++) {
                int col = basis[c];
                if (col < n) {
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

            // Eliminate m pivots: O(1) column singletons first, then Markowitz with threshold pivoting.
            for (int step = 0; step < m; step++) {
                lStart[step] = lSize;
                uStart[step] = uSize;

                int pivCol = -1;
                int pivRow = -1;
                double pivVal = 0.0;

                // Fast path 1: O(1) amortized column singleton queue (zero fill-in, dominates crafting DAGs).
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

                // Fast path 2: Markowitz minimum (rowDeg - 1) * (colDeg - 1) with threshold partial pivoting.
                if (pivCol < 0) {
                    long bestMarkowitz = Long.MAX_VALUE;
                    double bestAbs = 0.0;
                    for (int c = 0; c < m; c++) {
                        if (colDone[c]) continue;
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
                        rowCounts[r]--;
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
            return true;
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
                    rowCounts[r] = Math.max(0, rowCounts[r] - 1);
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
            int nextArt = 0;
            for (int i = 0; i < m; i++) {
                if (basis[i] >= n) {
                    nextArt = Math.max(nextArt, basis[i] - n + 1);
                }
            }
            int freeRowCursor = 0;
            for (int c = 0; c < m; c++) {
                if (colDone[c]) continue;
                while (freeRowCursor < m && rowDone[freeRowCursor]) {
                    freeRowCursor++;
                }
                if (freeRowCursor >= m || nextArt >= m) {
                    return null;
                }
                int oldCol = basis[c];
                status[oldCol] = statusLower;
                int artCol = n + nextArt;
                artRow[nextArt] = freeRowCursor;
                artSign[nextArt] = 1.0;
                artUb[nextArt] = phaseOne ? Double.POSITIVE_INFINITY : 0.0;
                nextArt++;
                basis[c] = artCol;
                status[artCol] = statusBasic;
                rowDone[freeRowCursor] = true;
                repaired[c] = true;
            }
            return repaired;
        }

        boolean appendEta(int pivotPos, double[] dir) {
            if (etaCount >= maxEta) {
                return false;
            }
            double piv = dir[pivotPos];
            if (Math.abs(piv) <= luZeroTol) {
                return false;
            }
            etaPivotPos[etaCount] = pivotPos;
            etaPivotVal[etaCount] = piv;
            etaStart[etaCount] = etaNnz;
            for (int i = 0; i < m; i++) {
                if (i == pivotPos) continue;
                double v = dir[i];
                if (Math.abs(v) > luZeroTol) {
                    ensureEtaCapacity(etaNnz + 1);
                    etaIdx[etaNnz] = i;
                    etaVal[etaNnz] = v;
                    etaNnz++;
                }
            }
            etaCount++;
            etaStart[etaCount] = etaNnz;
            return true;
        }

        /** Solves B x = rhs (input may alias denseWork, must not alias out). */
        void solveFtran(double[] rhs, double[] out) {
            System.arraycopy(rhs, 0, denseRow, 0, m);

            // 1. Forward L solve (in original row coordinates).
            for (int k = 0; k < m; k++) {
                double piv = denseRow[rowPerm[k]];
                if (piv == 0.0) continue;
                int s = lStart[k];
                int e = lStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseRow[lRow[i]] -= lVal[i] * piv;
                }
            }

            // 2. Backward U solve (writes into basis-position coordinates).
            for (int k = m - 1; k >= 0; k--) {
                double val = denseRow[rowPerm[k]];
                int s = uStart[k];
                int e = uStart[k + 1];
                for (int i = s; i < e; i++) {
                    val -= uVal[i] * out[uCol[i]];
                }
                out[colPerm[k]] = val / uDiag[k];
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
            Arrays.fill(denseRow, 0.0);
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

            // 2. Forward U^T solve.
            for (int k = 0; k < m; k++) {
                double z = denseRow[colPerm[k]] / uDiag[k];
                piOut[rowPerm[k]] = z;
                if (z == 0.0) continue;
                int s = uStart[k];
                int e = uStart[k + 1];
                for (int i = s; i < e; i++) {
                    denseRow[uCol[i]] -= uVal[i] * z;
                }
            }

            // 3. Backward L^T solve.
            for (int k = m - 1; k >= 0; k--) {
                int s = lStart[k];
                int e = lStart[k + 1];
                if (s == e) continue;
                int pr = rowPerm[k];
                double sum = piOut[pr];
                for (int i = s; i < e; i++) {
                    sum -= lVal[i] * piOut[lRow[i]];
                }
                piOut[pr] = sum;
            }
            Arrays.fill(denseRow, 0.0);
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
