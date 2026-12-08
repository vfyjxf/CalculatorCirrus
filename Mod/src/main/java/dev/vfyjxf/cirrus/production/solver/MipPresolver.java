package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.production.solver.MipProgram.IndicatorGate;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Industrial-grade reversible LP/MIP presolver sitting cleanly between {@link MipProgram} and
 * {@link PureJavaMipBackend}.
 *
 * <p>Implements 6 exact, invertible reductions in a fast fixed-point loop:
 * <ol>
 *     <li><b>Indicator Bound Propagation &amp; MIP Implication Probing</b>: propagates
 *         {@code y_b = 0 => controlledCols = 0}, {@code y_b = 1 => releaseSlack = +Inf}, and (in MIP
 *         mode) forces {@code y_b = 1} when an equality row's positive demand can exclusively be
 *         satisfied by columns controlled by a single indicator gate.</li>
 *     <li><b>Fixed-Variable &amp; Empty-Column Folding</b>: folds columns with {@code ub == lb} or
 *         empty support into {@code rhs} and {@code objectiveOffset}.</li>
 *     <li><b>Forcing-Row Elimination</b>: fixes all columns in zero-RHS same-sign rows to {@code 0}.</li>
 *     <li><b>Singleton-Row Substitution</b>: solves 1-variable equality rows directly.</li>
 *     <li><b>Non-Negative Single-Sign Row / Linear-Chain Substitution</b>: folds single-producer
 *         chains ({@code A -> B -> C -> D}), pure world-source rows, unconsumed byproduct surplus
 *         rows, and single-member hub rows with bounded fill-in and exact primal/dual postsolve.</li>
 *     <li><b>Dominated Parallel-Column Elimination</b>: prunes strictly/weakly dominated parallel
 *         columns with identical sparse support and matching indicator-gate membership.</li>
 * </ol>
 */
public final class MipPresolver {

    private static final double eps = 1e-12;
    private static final double feasTol = 1e-7;
    private static final double pivotMin = 1e-6;
    private static final double maxScaleRatio = 1e4;
    private static final int maxSubstitutionFillProduct = 16;
    private static final int maxResultColDegree = 24;
    private static final int maxPasses = 8;

    private MipPresolver() {}

    public enum PresolveStatus {
        reduced,
        trivialOptimal,
        infeasible,
        unbounded
    }

    private sealed interface PostsolveOp permits FixedColOp, EmptyRowOp, SubstitutedPairOp {}

    private record FixedColOp(int col, double value) implements PostsolveOp {}

    private record EmptyRowOp(int row) implements PostsolveOp {}

    private record SubstitutedPairOp(
        int row,
        int pivotCol,
        double pivotCoeff,
        double rowRhs,
        int[] otherRowCols,
        double[] otherRowVals,
        int[] otherColRows,
        double[] otherColVals,
        double colCost
    ) implements PostsolveOp {}

    public static final class PresolvedMip {

        private final PresolveStatus status;
        private final MipProgram original;
        private final @Nullable MipProgram reduced;
        private final double objectiveOffset;
        private final int[] origRowToReduced;
        private final int[] reducedRowToOrig;
        private final int[] origColToReduced;
        private final int[] reducedColToOrig;
        private final double[] tightenedLb;
        private final double[] tightenedUb;
        private final List<PostsolveOp> ops;
        private final List<int[]> coverCutOrigBinaryCols;
        private final boolean anyBoundTightened;
        private final int rowsEliminated;
        private final int colsEliminated;
        private final String detail;

        private PresolvedMip(
            PresolveStatus status,
            MipProgram original,
            @Nullable MipProgram reduced,
            double objectiveOffset,
            int[] origRowToReduced,
            int[] reducedRowToOrig,
            int[] origColToReduced,
            int[] reducedColToOrig,
            double[] tightenedLb,
            double[] tightenedUb,
            List<PostsolveOp> ops,
            List<int[]> coverCutOrigBinaryCols,
            boolean anyBoundTightened,
            int rowsEliminated,
            int colsEliminated,
            String detail
        ) {
            this.status = status;
            this.original = original;
            this.reduced = reduced;
            this.objectiveOffset = objectiveOffset;
            this.origRowToReduced = origRowToReduced;
            this.reducedRowToOrig = reducedRowToOrig;
            this.origColToReduced = origColToReduced;
            this.reducedColToOrig = reducedColToOrig;
            this.tightenedLb = tightenedLb;
            this.tightenedUb = tightenedUb;
            this.ops = ops;
            this.coverCutOrigBinaryCols = coverCutOrigBinaryCols;
            this.anyBoundTightened = anyBoundTightened;
            this.rowsEliminated = rowsEliminated;
            this.colsEliminated = colsEliminated;
            this.detail = detail;
        }

        public PresolveStatus status() {
            return status;
        }

        public MipProgram original() {
            return original;
        }

        public @Nullable MipProgram reduced() {
            return reduced;
        }

        public double objectiveOffset() {
            return objectiveOffset;
        }

        public boolean isReduced() {
            return rowsEliminated > 0 || colsEliminated > 0 || anyBoundTightened || !coverCutOrigBinaryCols.isEmpty();
        }

        public int rowsEliminated() {
            return rowsEliminated;
        }

        public int colsEliminated() {
            return colsEliminated;
        }

        public String detail() {
            return detail;
        }

        /**
         * Returns true if {@code origPrimal} satisfies every bound tightening applied during presolve
         * (so an LP relaxation solution from the unpresolved problem remains a valid root hint).
         */
        public boolean isPrimalConsistentWithTightenedBounds(double[] origPrimal) {
            if (origPrimal.length != original.numCols()) {
                return false;
            }
            for (int j = 0; j < origPrimal.length; j++) {
                double x = origPrimal[j];
                if (x < tightenedLb[j] - 1e-6 || x > tightenedUb[j] + 1e-6) {
                    return false;
                }
            }
            for (int ci = 0; ci < coverCutOrigBinaryCols.size(); ci++) {
                int[] cutCols = coverCutOrigBinaryCols.get(ci);
                double sum = 0.0;
                for (int c : cutCols) {
                    sum += origPrimal[c];
                }
                if (sum < 1.0 - 1e-6) {
                    return false;
                }
            }
            return true;
        }

        public double[] projectPrimal(double[] origPrimal) {
            double[] out = new double[reducedColToOrig.length];
            for (int nj = 0; nj < reducedColToOrig.length; nj++) {
                out[nj] = origPrimal[reducedColToOrig[nj]];
            }
            return out;
        }

        public double[] projectDual(double[] origDual) {
            double[] out = new double[reducedRowToOrig.length];
            for (int ni = 0; ni < reducedRowToOrig.length; ni++) {
                out[ni] = origDual[reducedRowToOrig[ni]];
            }
            return out;
        }

        /**
         * Projects an original-space warm-start basis onto the reduced LP when every surviving row
         * still has a clean basic column in the reduced space.
         */
        public @Nullable WarmStartBasis projectWarmStart(@Nullable WarmStartBasis origBasis) {
            if (origBasis == null || reduced == null || !coverCutOrigBinaryCols.isEmpty()) {
                return null;
            }
            int mRed = reduced.numRows();
            int nRed = reduced.numCols();
            if (mRed == 0 || nRed == 0) {
                return null;
            }
            if (origBasis.numRows() != original.numRows() || origBasis.numCols() != original.numCols()) {
                return null;
            }
            byte[] origStatus = origBasis.colStatus();
            int[] redBasic = new int[mRed];
            byte[] redStatus = new byte[nRed];
            int basicCount = 0;
            double[] redLb = reduced.lowerBoundUnsafe();
            double[] redUb = reduced.upperBoundUnsafe();
            for (int nj = 0; nj < nRed; nj++) {
                int oj = reducedColToOrig[nj];
                byte st = origStatus[oj];
                if (st == RevisedSimplexSolver.statusBasic) {
                    if (redUb[nj] - redLb[nj] <= 1e-9) {
                        redStatus[nj] = RevisedSimplexSolver.statusFixed;
                    } else if (basicCount < mRed) {
                        redBasic[basicCount++] = nj;
                        redStatus[nj] = RevisedSimplexSolver.statusBasic;
                    } else {
                        redStatus[nj] = RevisedSimplexSolver.statusLower;
                    }
                } else if (st == RevisedSimplexSolver.statusUpper && Double.isFinite(redUb[nj])) {
                    redStatus[nj] = RevisedSimplexSolver.statusUpper;
                } else if (redUb[nj] - redLb[nj] <= 1e-9) {
                    redStatus[nj] = RevisedSimplexSolver.statusFixed;
                } else {
                    redStatus[nj] = RevisedSimplexSolver.statusLower;
                }
            }
            if (basicCount != mRed) {
                return null;
            }
            return new WarmStartBasis(mRed, nRed, redBasic, redStatus);
        }

        /**
         * Lifts a reduced-space optimal basis back into a full nonsingular original-space basis
         * (promoting each substituted pivot column back to basic) so cross-round basis lifting in
         * {@link UnifiedProductionSolver} remains seamless.
         */
        public @Nullable WarmStartBasis liftBasisToOriginal(@Nullable WarmStartBasis reducedBasis) {
            if (reduced == null || !coverCutOrigBinaryCols.isEmpty()) {
                return null;
            }
            int mOrig = original.numRows();
            int nOrig = original.numCols();
            int mRed = reduced.numRows();
            if (mRed > 0 && (reducedBasis == null || reducedBasis.numRows() != mRed || reducedBasis.numCols() != reduced.numCols())) {
                return null;
            }
            // Only lift when every eliminated row has an exact substituted pivot column.
            for (int i = 0; i < ops.size(); i++) {
                if (ops.get(i) instanceof EmptyRowOp) {
                    return null;
                }
            }
            int[] origBasic = new int[mOrig];
            byte[] origStatus = new byte[nOrig];
            Arrays.fill(origStatus, RevisedSimplexSolver.statusLower);
            int basicCount = 0;

            if (reducedBasis != null && mRed > 0) {
                int[] rb = reducedBasis.basisCols();
                byte[] rs = reducedBasis.colStatus();
                for (int i = 0; i < mRed; i++) {
                    int rc = rb[i];
                    if (rc < 0 || rc >= reducedColToOrig.length) {
                        return null;
                    }
                    int oc = reducedColToOrig[rc];
                    origBasic[basicCount++] = oc;
                    origStatus[oc] = RevisedSimplexSolver.statusBasic;
                }
                for (int nj = 0; nj < reducedColToOrig.length; nj++) {
                    int oc = reducedColToOrig[nj];
                    if (origStatus[oc] != RevisedSimplexSolver.statusBasic) {
                        origStatus[oc] = rs[nj];
                    }
                }
            }

            for (int i = ops.size() - 1; i >= 0; i--) {
                PostsolveOp op = ops.get(i);
                if (op instanceof FixedColOp fop) {
                    if (origStatus[fop.col()] != RevisedSimplexSolver.statusBasic) {
                        origStatus[fop.col()] = RevisedSimplexSolver.statusFixed;
                    }
                } else if (op instanceof SubstitutedPairOp sop) {
                    if (basicCount < mOrig) {
                        origBasic[basicCount++] = sop.pivotCol();
                        origStatus[sop.pivotCol()] = RevisedSimplexSolver.statusBasic;
                    }
                }
            }

            if (basicCount != mOrig) {
                return null;
            }
            return new WarmStartBasis(mOrig, nOrig, origBasic, origStatus);
        }

        public double[] postsolvePrimal(double[] reducedPrimal) {
            int nOrig = original.numCols();
            double[] primal = new double[nOrig];
            for (int nj = 0; nj < reducedColToOrig.length; nj++) {
                primal[reducedColToOrig[nj]] = reducedPrimal[nj];
            }
            for (int i = ops.size() - 1; i >= 0; i--) {
                PostsolveOp op = ops.get(i);
                if (op instanceof FixedColOp fop) {
                    primal[fop.col()] = fop.value();
                } else if (op instanceof SubstitutedPairOp sop) {
                    double rem = sop.rowRhs();
                    int[] cols = sop.otherRowCols();
                    double[] vals = sop.otherRowVals();
                    for (int k = 0; k < cols.length; k++) {
                        rem -= vals[k] * primal[cols[k]];
                    }
                    double val = rem / sop.pivotCoeff();
                    if (val < 0.0 && val > -1e-9) {
                        val = 0.0;
                    }
                    primal[sop.pivotCol()] = val;
                }
            }
            return primal;
        }

        public double[] postsolveDual(double[] reducedDual) {
            int mOrig = original.numRows();
            double[] dual = new double[mOrig];
            for (int ni = 0; ni < reducedRowToOrig.length; ni++) {
                dual[reducedRowToOrig[ni]] = reducedDual[ni];
            }
            for (int i = ops.size() - 1; i >= 0; i--) {
                PostsolveOp op = ops.get(i);
                if (op instanceof EmptyRowOp eop) {
                    dual[eop.row()] = 0.0;
                } else if (op instanceof SubstitutedPairOp sop) {
                    double rem = sop.colCost();
                    int[] rows = sop.otherColRows();
                    double[] vals = sop.otherColVals();
                    for (int k = 0; k < rows.length; k++) {
                        rem -= vals[k] * dual[rows[k]];
                    }
                    dual[sop.row()] = rem / sop.pivotCoeff();
                }
            }
            return dual;
        }
    }

    public static PresolvedMip presolve(MipProgram program, boolean mipMode) {
        Objects.requireNonNull(program, "program");
        int m = program.numRows();
        int n = program.numCols();
        if (m == 0 || n == 0) {
            return identityResult(program);
        }

        int[] colStart = program.colStartUnsafe();
        int[] rowIdx = program.rowIdxUnsafe();
        double[] values = program.valuesUnsafe();

        double[] rhs = program.rhsUnsafe().clone();
        double[] cost = program.costUnsafe().clone();
        double[] lb = program.lowerBoundUnsafe().clone();
        double[] ub = program.upperBoundUnsafe().clone();
        double[] origLb = program.lowerBoundUnsafe();
        double[] origUb = program.upperBoundUnsafe();

        boolean[] isBinary = new boolean[n];
        for (int bCol : program.binaryVarColsUnsafe()) {
            isBinary[bCol] = true;
        }
        double[] fixedWeights = program.fixedChargeWeightsUnsafe().clone();

        // Build indicator gate metadata:
        // gateOwnerOfCol[c] = gate index if c is uniquely controlled by 1 gate, -1 if none, -2 if multiple.
        List<IndicatorGate> gates = program.indicatorGates();
        int gateCount = gates.size();
        int[] gateOwnerOfCol = new int[n];
        Arrays.fill(gateOwnerOfCol, -1);
        boolean[] isGateProtectedRelease = new boolean[n];
        boolean[] isGateProtectedBinary = new boolean[n];
        for (int gi = 0; gi < gateCount; gi++) {
            IndicatorGate g = gates.get(gi);
            isGateProtectedBinary[g.binaryCol()] = true;
            if (g.releaseSlackCol() >= 0) {
                isGateProtectedRelease[g.releaseSlackCol()] = true;
            }
            for (int c : g.controlledColsUnsafe()) {
                if (gateOwnerOfCol[c] == -1) {
                    gateOwnerOfCol[c] = gi;
                } else if (gateOwnerOfCol[c] != gi) {
                    gateOwnerOfCol[c] = -2;
                }
            }
        }

        // Build mutable sparse row/col adjacency.
        IntArrayList[] rowCols = new IntArrayList[m];
        DoubleArrayList[] rowVals = new DoubleArrayList[m];
        for (int i = 0; i < m; i++) {
            rowCols[i] = new IntArrayList(4);
            rowVals[i] = new DoubleArrayList(4);
        }
        IntArrayList[] colRows = new IntArrayList[n];
        DoubleArrayList[] colVals = new DoubleArrayList[n];
        for (int j = 0; j < n; j++) {
            int s = colStart[j];
            int e = colStart[j + 1];
            int deg = e - s;
            IntArrayList cr = new IntArrayList(Math.max(2, deg));
            DoubleArrayList cv = new DoubleArrayList(Math.max(2, deg));
            for (int p = s; p < e; p++) {
                double v = values[p];
                if (Math.abs(v) > eps) {
                    int r = rowIdx[p];
                    cr.add(r);
                    cv.add(v);
                    rowCols[r].add(j);
                    rowVals[r].add(v);
                }
            }
            colRows[j] = cr;
            colVals[j] = cv;
        }

        boolean[] rowAlive = new boolean[m];
        boolean[] colAlive = new boolean[n];
        Arrays.fill(rowAlive, true);
        Arrays.fill(colAlive, true);

        List<PostsolveOp> ops = new ArrayList<>(Math.min(m + n, 256));
        double[] objectiveOffset = new double[]{0.0};

        for (int pass = 0; pass < maxPasses; pass++) {
            boolean changed = false;

            // 1. Propagate IndicatorGates & (in MIP mode) probe mandatory gates from positive row demands.
            if (gateCount > 0) {
                int gateDelta = propagateIndicatorGates(
                    gates,
                    gateOwnerOfCol,
                    mipMode,
                    rowAlive,
                    colAlive,
                    rowCols,
                    rowVals,
                    rhs,
                    lb,
                    ub
                );
                if (gateDelta < 0) {
                    return terminalResult(PresolveStatus.infeasible, program, "presolve_indicator_infeasible");
                }
                if (gateDelta > 0) {
                    changed = true;
                }
            }

            // 2. Fold fixed variables (ub <= lb) and empty columns (colDeg == 0).
            for (int j = 0; j < n; j++) {
                if (!colAlive[j]) {
                    continue;
                }
                if (ub[j] < lb[j] - feasTol) {
                    return terminalResult(PresolveStatus.infeasible, program, "presolve_bound_contradiction_col_" + j);
                }
                // Protect releaseSlackCol of a still-free binary gate in MIP mode so B&B can open it to +Inf!
                if (mipMode && isGateProtectedRelease[j] && isReleaseOfFreeGate(j, gates, colAlive, lb, ub)) {
                    continue;
                }
                if (ub[j] <= lb[j] + eps) {
                    double fixVal = lb[j];
                    foldFixedColumn(j, fixVal, colAlive, rowCols, rowVals, colRows, colVals, rhs, cost, objectiveOffset, ops);
                    changed = true;
                } else if (colRows[j].isEmpty()) {
                    double fixVal;
                    if (cost[j] >= -eps) {
                        fixVal = lb[j];
                    } else if (Double.isFinite(ub[j])) {
                        fixVal = ub[j];
                    } else {
                        return terminalResult(PresolveStatus.unbounded, program, "presolve_empty_col_unbounded_" + j);
                    }
                    foldFixedColumn(j, fixVal, colAlive, rowCols, rowVals, colRows, colVals, rhs, cost, objectiveOffset, ops);
                    changed = true;
                }
            }

            // 3. Scan active rows for empty rows, forcing rows, singleton rows, and single-sign chain substitutions.
            for (int r = 0; r < m; r++) {
                if (!rowAlive[r]) {
                    continue;
                }
                IntArrayList rc = rowCols[r];
                DoubleArrayList rv = rowVals[r];
                int deg = rc.size();
                if (deg == 0) {
                    if (Math.abs(rhs[r]) > feasTol) {
                        return terminalResult(PresolveStatus.infeasible, program, "presolve_empty_row_infeasible_" + r);
                    }
                    rowAlive[r] = false;
                    ops.add(new EmptyRowOp(r));
                    changed = true;
                    continue;
                }
                if (deg == 1) {
                    int k = rc.getInt(0);
                    double a = rv.getDouble(0);
                    if (Math.abs(a) < pivotMin) {
                        continue;
                    }
                    double xVal = rhs[r] / a;
                    if (xVal < lb[k] - feasTol || xVal > ub[k] + feasTol) {
                        return terminalResult(PresolveStatus.infeasible, program, "presolve_singleton_infeasible_row_" + r);
                    }
                    if (mipMode && isBinary[k]) {
                        double nearest = xVal >= 0.5 ? 1.0 : 0.0;
                        if (Math.abs(xVal - nearest) > 1e-5) {
                            return terminalResult(PresolveStatus.infeasible, program, "presolve_binary_singleton_infeasible_" + r);
                        }
                        xVal = nearest;
                    }
                    xVal = Math.max(lb[k], Math.min(ub[k], xVal));
                    // If k is a gate binary or release slack in MIP mode, tighten bounds first and let next step propagate!
                    if (mipMode && isGateProtectedBinary[k]) {
                        lb[k] = xVal;
                        ub[k] = xVal;
                        propagateSingleBinaryGate(k, gates, colAlive, lb, ub);
                    }
                    if (mipMode && isGateProtectedRelease[k] && isReleaseOfFreeGate(k, gates, colAlive, lb, ub)) {
                        continue;
                    }
                    eliminateSubstitutedPair(
                        r,
                        k,
                        a,
                        rowAlive,
                        colAlive,
                        rowCols,
                        rowVals,
                        colRows,
                        colVals,
                        rhs,
                        cost,
                        fixedWeights,
                        isBinary,
                        objectiveOffset,
                        ops
                    );
                    changed = true;
                    continue;
                }

                // Check for Forcing Row (rhs == 0 and all nonzeros same sign with lb >= 0).
                if (Math.abs(rhs[r]) <= eps) {
                    boolean allPos = true;
                    boolean allNeg = true;
                    boolean allNonNegLb = true;
                    for (int idx = 0; idx < deg; idx++) {
                        int col = rc.getInt(idx);
                        double a = rv.getDouble(idx);
                        if (lb[col] < -eps) {
                            allNonNegLb = false;
                            break;
                        }
                        if (a <= eps) {
                            allPos = false;
                        }
                        if (a >= -eps) {
                            allNeg = false;
                        }
                    }
                    if (allNonNegLb && (allPos || allNeg)) {
                        boolean infeas = false;
                        for (int idx = 0; idx < deg; idx++) {
                            int col = rc.getInt(idx);
                            if (lb[col] > feasTol) {
                                infeas = true;
                                break;
                            }
                            if (ub[col] > eps) {
                                ub[col] = 0.0;
                                changed = true;
                            }
                        }
                        if (infeas) {
                            return terminalResult(PresolveStatus.infeasible, program, "presolve_forcing_row_infeasible_" + r);
                        }
                        continue;
                    }
                }

                // Check for Exact Non-Negative Single-Sign Row Substitution (covers pure world sources,
                // unconsumed byproduct rows, single-member hub rows, and linear crafting chains A->B->C->D).
                int posCount = 0;
                int negCount = 0;
                int posIdx = -1;
                int negIdx = -1;
                boolean allNonNegLb = true;
                for (int idx = 0; idx < deg; idx++) {
                    int col = rc.getInt(idx);
                    if (lb[col] < -eps) {
                        allNonNegLb = false;
                        break;
                    }
                    double a = rv.getDouble(idx);
                    if (a > eps) {
                        posCount++;
                        posIdx = idx;
                    } else if (a < -eps) {
                        negCount++;
                        negIdx = idx;
                    }
                }
                if (!allNonNegLb) {
                    continue;
                }
                int candIdx = -1;
                if (posCount == 1 && rhs[r] >= -eps) {
                    candIdx = posIdx;
                } else if (negCount == 1 && rhs[r] <= eps) {
                    candIdx = negIdx;
                }
                if (candIdx >= 0) {
                    int k = rc.getInt(candIdx);
                    double ak = rv.getDouble(candIdx);
                    if (canSubstituteColumn(
                        r,
                        k,
                        ak,
                        mipMode,
                        isBinary,
                        gateOwnerOfCol,
                        isGateProtectedBinary,
                        isGateProtectedRelease,
                        gates,
                        colAlive,
                        lb,
                        ub,
                        rowCols,
                        rowVals,
                        colRows,
                        colVals
                    )) {
                        eliminateSubstitutedPair(
                            r,
                            k,
                            ak,
                            rowAlive,
                            colAlive,
                            rowCols,
                            rowVals,
                            colRows,
                            colVals,
                            rhs,
                            cost,
                            fixedWeights,
                            isBinary,
                            objectiveOffset,
                            ops
                        );
                        changed = true;
                    }
                }
            }

            // 4. Dominated Parallel-Column Elimination (same sparse row support & proportional coeffs).
            int domElim = eliminateDominatedParallelCols(
                n,
                mipMode,
                colAlive,
                isBinary,
                gateOwnerOfCol,
                isGateProtectedRelease,
                gates,
                colRows,
                colVals,
                rowCols,
                rowVals,
                lb,
                ub,
                cost,
                rhs,
                objectiveOffset,
                ops
            );
            if (domElim > 0) {
                changed = true;
            }

            if (!changed) {
                break;
            }
        }

        // Count surviving rows/cols and detect any bound tightening.
        int mRed = 0;
        int[] origRowToRed = new int[m];
        Arrays.fill(origRowToRed, -1);
        for (int i = 0; i < m; i++) {
            if (rowAlive[i]) {
                origRowToRed[i] = mRed++;
            }
        }
        int[] redRowToOrig = new int[mRed];
        for (int i = 0; i < m; i++) {
            if (origRowToRed[i] >= 0) {
                redRowToOrig[origRowToRed[i]] = i;
            }
        }

        int nRed = 0;
        int[] origColToRed = new int[n];
        Arrays.fill(origColToRed, -1);
        boolean anyTightened = false;
        for (int j = 0; j < n; j++) {
            if (lb[j] > origLb[j] + 1e-9 || ub[j] < origUb[j] - 1e-9) {
                anyTightened = true;
            }
            if (colAlive[j]) {
                origColToRed[j] = nRed++;
            }
        }
        int[] redColToOrig = new int[nRed];
        for (int j = 0; j < n; j++) {
            if (origColToRed[j] >= 0) {
                redColToOrig[origColToRed[j]] = j;
            }
        }

        int rowsElim = m - mRed;
        int colsElim = n - nRed;

        if (mRed == 0 && nRed == 0) {
            return new PresolvedMip(
                PresolveStatus.trivialOptimal,
                program,
                null,
                objectiveOffset[0],
                origRowToRed,
                redRowToOrig,
                origColToRed,
                redColToOrig,
                lb,
                ub,
                ops,
                List.of(),
                anyTightened,
                rowsElim,
                colsElim,
                "presolve_solved_trivially"
            );
        }

        // If mRed == 0 but nRed > 0, fold remaining columns trivially.
        if (mRed == 0) {
            for (int j = 0; j < n; j++) {
                if (!colAlive[j]) {
                    continue;
                }
                double fixVal;
                if (cost[j] >= -eps) {
                    fixVal = lb[j];
                } else if (Double.isFinite(ub[j])) {
                    fixVal = ub[j];
                } else {
                    return terminalResult(PresolveStatus.unbounded, program, "presolve_zero_rows_unbounded_" + j);
                }
                objectiveOffset[0] += cost[j] * fixVal;
                ops.add(new FixedColOp(j, fixVal));
            }
            return new PresolvedMip(
                PresolveStatus.trivialOptimal,
                program,
                null,
                objectiveOffset[0],
                origRowToRed,
                new int[0],
                origColToRed,
                new int[0],
                lb,
                ub,
                ops,
                List.of(),
                anyTightened,
                m,
                n,
                "presolve_solved_trivially"
            );
        }

        // Extract exact Facility-Cover / Flow-Cover cuts (sum_{t=1..k} y_{b_t} >= 1) for MIP mode
        // on surviving positive-demand rows whose supply is strictly covered by 2..8 indicator gates.
        List<int[]> coverCutsOrig = mipMode && gateCount >= 2
                ? extractFacilityCoverCuts(m, n, gates, rowAlive, colAlive, rowCols, rowVals, rhs, lb, ub)
                : List.of();
        int numCuts = coverCutsOrig.size();
        int totalRowsRed = mRed + numCuts;
        int totalColsRed = nRed + numCuts;

        // Build compressed CSC MipProgram (appending any cover-cut rows and their surplus slacks).
        IntArrayList newColStart = new IntArrayList(totalColsRed + 1);
        IntArrayList newRowIdx = new IntArrayList(Math.max(16, totalColsRed * 3));
        DoubleArrayList newValues = new DoubleArrayList(Math.max(16, totalColsRed * 3));
        double[] newCost = new double[totalColsRed];
        double[] newLb = new double[totalColsRed];
        double[] newUb = new double[totalColsRed];
        double[] newFixedWeights = new double[totalColsRed];
        IntArrayList newBinCols = new IntArrayList(program.binaryVarCount());

        // Pre-index cover cut rows per surviving original binary column (ordered ascending by cut row).
        IntArrayList[] cutRowsOfOrigCol = null;
        if (numCuts > 0) {
            cutRowsOfOrigCol = new IntArrayList[n];
            for (int ci = 0; ci < numCuts; ci++) {
                int cutRowIdx = mRed + ci;
                for (int origB : coverCutsOrig.get(ci)) {
                    IntArrayList list = cutRowsOfOrigCol[origB];
                    if (list == null) {
                        list = new IntArrayList(2);
                        cutRowsOfOrigCol[origB] = list;
                    }
                    list.add(cutRowIdx);
                }
            }
        }

        newColStart.add(0);
        int[] sortScratch = new int[16];
        for (int nj = 0; nj < nRed; nj++) {
            int oj = redColToOrig[nj];
            newCost[nj] = cost[oj];
            newLb[nj] = lb[oj];
            newUb[nj] = ub[oj];
            if (isBinary[oj]) {
                newBinCols.add(nj);
                newFixedWeights[nj] = fixedWeights[oj];
            }
            IntArrayList cr = colRows[oj];
            DoubleArrayList cv = colVals[oj];
            int deg = cr.size();
            if (deg == 1) {
                int nr = origRowToRed[cr.getInt(0)];
                double v = cv.getDouble(0);
                if (nr >= 0 && Math.abs(v) > eps) {
                    newRowIdx.add(nr);
                    newValues.add(v);
                }
            } else if (deg > 1) {
                if (sortScratch.length < deg) {
                    sortScratch = new int[deg];
                }
                for (int k = 0; k < deg; k++) {
                    sortScratch[k] = k;
                }
                for (int k = 1; k < deg; k++) {
                    int key = sortScratch[k];
                    int keyRow = origRowToRed[cr.getInt(key)];
                    int p = k - 1;
                    while (p >= 0 && origRowToRed[cr.getInt(sortScratch[p])] > keyRow) {
                        sortScratch[p + 1] = sortScratch[p];
                        p--;
                    }
                    sortScratch[p + 1] = key;
                }
                for (int k = 0; k < deg; k++) {
                    int idx = sortScratch[k];
                    int nr = origRowToRed[cr.getInt(idx)];
                    double v = cv.getDouble(idx);
                    if (nr >= 0 && Math.abs(v) > eps) {
                        newRowIdx.add(nr);
                        newValues.add(v);
                    }
                }
            }
            if (cutRowsOfOrigCol != null && cutRowsOfOrigCol[oj] != null) {
                IntArrayList cutRows = cutRowsOfOrigCol[oj];
                for (int ci = 0; ci < cutRows.size(); ci++) {
                    newRowIdx.add(cutRows.getInt(ci));
                    newValues.add(1.0);
                }
            }
            newColStart.add(newRowIdx.size());
        }
        // Append surplus slack column (-1.0 * s_cov) for each cover cut: sum(y_b) - s_cov = 1.
        for (int ci = 0; ci < numCuts; ci++) {
            int sCol = nRed + ci;
            newCost[sCol] = 0.0;
            newLb[sCol] = 0.0;
            newUb[sCol] = Double.POSITIVE_INFINITY;
            newRowIdx.add(mRed + ci);
            newValues.add(-1.0);
            newColStart.add(newRowIdx.size());
        }

        double[] newRhs = new double[totalRowsRed];
        for (int ni = 0; ni < mRed; ni++) {
            newRhs[ni] = rhs[redRowToOrig[ni]];
        }
        for (int ci = 0; ci < numCuts; ci++) {
            newRhs[mRed + ci] = 1.0;
        }

        IntArrayList newPrefBins = new IntArrayList(program.preferredIncumbentBinaryColsUnsafe().length);
        for (int ob : program.preferredIncumbentBinaryColsUnsafe()) {
            int nb = origColToRed[ob];
            if (nb >= 0) {
                newPrefBins.add(nb);
            }
        }

        List<IndicatorGate> newGates = new ArrayList<>(gateCount);
        for (int gi = 0; gi < gateCount; gi++) {
            IndicatorGate g = gates.get(gi);
            int nb = origColToRed[g.binaryCol()];
            if (nb < 0) {
                continue;
            }
            int nRel = g.releaseSlackCol() >= 0 ? origColToRed[g.releaseSlackCol()] : -1;
            if (nRel < 0) {
                continue;
            }
            int nAct = g.activationSlackCol() >= 0 ? origColToRed[g.activationSlackCol()] : -1;
            int[] oldCtrl = g.controlledColsUnsafe();
            IntArrayList mappedCtrl = new IntArrayList(oldCtrl.length);
            for (int oc : oldCtrl) {
                int nc = origColToRed[oc];
                if (nc >= 0) {
                    mappedCtrl.add(nc);
                }
            }
            newGates.add(new IndicatorGate(nb, nAct, nRel, mappedCtrl.toIntArray()));
        }

        MipProgram reducedProgram = MipProgram.createTrusted(
            totalRowsRed,
            totalColsRed,
            newColStart.toIntArray(),
            newRowIdx.toIntArray(),
            newValues.toDoubleArray(),
            newRhs,
            newCost,
            newLb,
            newUb,
            newBinCols.toIntArray(),
            newFixedWeights,
            newPrefBins.toIntArray(),
            newGates
        );

        return new PresolvedMip(
            PresolveStatus.reduced,
            program,
            reducedProgram,
            objectiveOffset[0],
            origRowToRed,
            redRowToOrig,
            origColToRed,
            redColToOrig,
            lb,
            ub,
            ops,
            coverCutsOrig,
            anyTightened,
            rowsElim,
            colsElim,
            ""
        );
    }

    private static PresolvedMip identityResult(MipProgram program) {
        int m = program.numRows();
        int n = program.numCols();
        int[] rMap = new int[m];
        for (int i = 0; i < m; i++) {
            rMap[i] = i;
        }
        int[] cMap = new int[n];
        for (int j = 0; j < n; j++) {
            cMap[j] = j;
        }
        return new PresolvedMip(
            PresolveStatus.reduced,
            program,
            program,
            0.0,
            rMap,
            rMap,
            cMap,
            cMap,
            program.lowerBoundUnsafe(),
            program.upperBoundUnsafe(),
            List.of(),
            List.of(),
            false,
            0,
            0,
            ""
        );
    }

    private static PresolvedMip terminalResult(PresolveStatus status, MipProgram program, String detail) {
        return new PresolvedMip(
            status,
            program,
            null,
            0.0,
            new int[0],
            new int[0],
            new int[0],
            new int[0],
            program.lowerBoundUnsafe(),
            program.upperBoundUnsafe(),
            List.of(),
            List.of(),
            false,
            0,
            0,
            detail
        );
    }

    /**
     * Extracts globally valid Facility-Cover / Flow-Cover cuts ({@code sum_{t=1..k} y_{b_t} >= 1})
     * for surviving positive-RHS equality rows whose positive supply cannot meet demand without
     * activating at least one of {@code 2..8} indicator gates.
     */
    private static List<int[]> extractFacilityCoverCuts(
        int m,
        int n,
        List<IndicatorGate> gates,
        boolean[] rowAlive,
        boolean[] colAlive,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        double[] rhs,
        double[] lb,
        double[] ub
    ) {
        int[] firstGateBinaryOfCol = new int[n];
        Arrays.fill(firstGateBinaryOfCol, -1);
        for (int gi = 0, gsz = gates.size(); gi < gsz; gi++) {
            IndicatorGate g = gates.get(gi);
            int b = g.binaryCol();
            if (!colAlive[b]) {
                continue;
            }
            for (int c : g.controlledColsUnsafe()) {
                if (firstGateBinaryOfCol[c] < 0) {
                    firstGateBinaryOfCol[c] = b;
                }
            }
        }
        List<int[]> cuts = new ArrayList<>(8);
        IntArrayList binScratch = new IntArrayList(8);
        for (int r = 0; r < m && cuts.size() < 16; r++) {
            if (!rowAlive[r] || rhs[r] <= 1e-7) {
                continue;
            }
            IntArrayList rc = rowCols[r];
            DoubleArrayList rv = rowVals[r];
            double maxOutside = 0.0;
            boolean outsideUnbounded = false;
            boolean alreadySatisfied = false;
            binScratch.clear();

            for (int k = 0, deg = rc.size(); k < deg; k++) {
                int c = rc.getInt(k);
                double a = rv.getDouble(k);
                if (a > eps) {
                    if (ub[c] <= eps) {
                        continue;
                    }
                    int b = firstGateBinaryOfCol[c];
                    if (b >= 0) {
                        if (lb[b] >= 1.0 - 1e-9) {
                            alreadySatisfied = true;
                            break;
                        }
                        if (!binScratch.contains(b)) {
                            binScratch.add(b);
                            if (binScratch.size() > 8) {
                                outsideUnbounded = true;
                                break;
                            }
                        }
                    } else {
                        if (Double.isInfinite(ub[c])) {
                            outsideUnbounded = true;
                            break;
                        }
                        maxOutside += a * ub[c];
                    }
                } else if (a < -eps && lb[c] < -eps) {
                    outsideUnbounded = true;
                    break;
                }
            }
            if (!alreadySatisfied && !outsideUnbounded && binScratch.size() >= 2 && maxOutside < rhs[r] - 1e-6) {
                int[] arr = binScratch.toIntArray();
                Arrays.sort(arr);
                boolean dup = false;
                for (int ci = 0; ci < cuts.size(); ci++) {
                    if (Arrays.equals(cuts.get(ci), arr)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    cuts.add(arr);
                }
            }
        }
        return cuts;
    }

    private static boolean isReleaseOfFreeGate(
        int col,
        List<IndicatorGate> gates,
        boolean[] colAlive,
        double[] lb,
        double[] ub
    ) {
        for (int gi = 0, gsz = gates.size(); gi < gsz; gi++) {
            IndicatorGate g = gates.get(gi);
            if (g.releaseSlackCol() == col) {
                int b = g.binaryCol();
                if (colAlive[b] && lb[b] < 1.0 - 1e-9 && ub[b] > 1e-9) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void propagateSingleBinaryGate(
        int bCol,
        List<IndicatorGate> gates,
        boolean[] colAlive,
        double[] lb,
        double[] ub
    ) {
        for (int gi = 0, gsz = gates.size(); gi < gsz; gi++) {
            IndicatorGate g = gates.get(gi);
            if (g.binaryCol() != bCol) {
                continue;
            }
            if (ub[bCol] <= 1e-9) {
                int rel = g.releaseSlackCol();
                if (rel >= 0 && colAlive[rel]) {
                    ub[rel] = Math.min(ub[rel], lb[rel]);
                }
                for (int c : g.controlledColsUnsafe()) {
                    if (colAlive[c]) {
                        ub[c] = Math.min(ub[c], lb[c]);
                    }
                }
            } else if (lb[bCol] >= 1.0 - 1e-9) {
                int rel = g.releaseSlackCol();
                if (rel >= 0 && colAlive[rel]) {
                    ub[rel] = Double.POSITIVE_INFINITY;
                }
            }
        }
    }

    /**
     * Propagates indicator-gate implications:
     * <ul>
     *     <li>{@code y_b = 0 => releaseSlack = 0, controlledCols = 0}</li>
     *     <li>{@code y_b = 1 => releaseSlack = +Inf}</li>
     *     <li>In MIP mode: if a row has positive demand {@code rhs[r] > 0} (or negative demand with
     *         flipped signs) that CANNOT be satisfied without using at least one controlled column
     *         of a single indicator gate {@code g}, then {@code y_g = 1} is logically forced.</li>
     * </ul>
     *
     * @return {@code > 0} if any bound tightened, {@code 0} if no change, {@code -1} if infeasible.
     */
    private static int propagateIndicatorGates(
        List<IndicatorGate> gates,
        int[] gateOwnerOfCol,
        boolean mipMode,
        boolean[] rowAlive,
        boolean[] colAlive,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        double[] rhs,
        double[] lb,
        double[] ub
    ) {
        int changes = 0;
        for (int gi = 0, gsz = gates.size(); gi < gsz; gi++) {
            IndicatorGate g = gates.get(gi);
            int b = g.binaryCol();
            if (!colAlive[b]) {
                continue;
            }
            if (ub[b] < lb[b] - feasTol) {
                return -1;
            }
            if (ub[b] <= 1e-9) {
                int rel = g.releaseSlackCol();
                if (rel >= 0 && colAlive[rel] && ub[rel] > lb[rel] + eps) {
                    ub[rel] = lb[rel];
                    changes++;
                }
                for (int c : g.controlledColsUnsafe()) {
                    if (colAlive[c] && ub[c] > lb[c] + eps) {
                        ub[c] = lb[c];
                        changes++;
                    }
                }
            } else if (lb[b] >= 1.0 - 1e-9) {
                int rel = g.releaseSlackCol();
                if (rel >= 0 && colAlive[rel] && !Double.isInfinite(ub[rel])) {
                    ub[rel] = Double.POSITIVE_INFINITY;
                    changes++;
                }
            }
        }

        if (!mipMode) {
            return changes;
        }

        // MIP implication probing: if all active positive producers of a positive-RHS row belong
        // to the SAME single indicator gate (with all non-gate positive capacity < rhs[r]), then
        // that gate's binary MUST be 1 in every integer-feasible solution!
        int m = rowAlive.length;
        for (int r = 0; r < m; r++) {
            if (!rowAlive[r] || rhs[r] <= 1e-7) {
                continue;
            }
            IntArrayList rc = rowCols[r];
            DoubleArrayList rv = rowVals[r];
            int uniqueGate = -1;
            boolean multipleGates = false;
            double maxOutsideSupply = 0.0;
            boolean outsideUnbounded = false;
            boolean anyGateSupply = false;

            for (int k = 0, deg = rc.size(); k < deg; k++) {
                int c = rc.getInt(k);
                double a = rv.getDouble(k);
                if (a > eps) {
                    if (ub[c] <= eps) {
                        continue;
                    }
                    int owner = gateOwnerOfCol[c];
                    if (owner >= 0) {
                        anyGateSupply = true;
                        if (uniqueGate == -1) {
                            uniqueGate = owner;
                        } else if (uniqueGate != owner) {
                            multipleGates = true;
                            break;
                        }
                    } else {
                        if (Double.isInfinite(ub[c])) {
                            outsideUnbounded = true;
                            break;
                        }
                        maxOutsideSupply += a * ub[c];
                    }
                } else if (a < -eps && lb[c] < -eps) {
                    // Negative lower bound could contribute positively; skip safely.
                    outsideUnbounded = true;
                    break;
                }
            }
            if (anyGateSupply && !multipleGates && !outsideUnbounded && uniqueGate >= 0) {
                if (maxOutsideSupply < rhs[r] - 1e-6) {
                    IndicatorGate g = gates.get(uniqueGate);
                    int b = g.binaryCol();
                    if (colAlive[b]) {
                        if (ub[b] < 1.0 - 1e-9) {
                            return -1;
                        }
                        if (lb[b] < 1.0 - 1e-9) {
                            lb[b] = 1.0;
                            int rel = g.releaseSlackCol();
                            if (rel >= 0 && colAlive[rel]) {
                                ub[rel] = Double.POSITIVE_INFINITY;
                            }
                            changes++;
                        }
                    }
                }
            }
        }
        return changes;
    }

    private static boolean canSubstituteColumn(
        int r,
        int k,
        double ak,
        boolean mipMode,
        boolean[] isBinary,
        int[] gateOwnerOfCol,
        boolean[] isGateProtectedBinary,
        boolean[] isGateProtectedRelease,
        List<IndicatorGate> gates,
        boolean[] colAlive,
        double[] lb,
        double[] ub,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        IntArrayList[] colRows,
        DoubleArrayList[] colVals
    ) {
        if (isBinary[k] || lb[k] > eps || !Double.isInfinite(ub[k])) {
            return false;
        }
        // In LP-pricing mode (mipMode == false), never substitute out negative-sign surplus/slack
        // columns (e.g. -1.0 * e_c): if e_c == 0 at optimality, postsolveDual would collapse pi_r
        // to -c_e (-0.0001) instead of the true positive shadow price, blinding column generation!
        if (!mipMode && ak < 0.0) {
            return false;
        }
        if (Math.abs(ak) < pivotMin) {
            return false;
        }
        if (isGateProtectedBinary[k]) {
            return false;
        }
        if (mipMode && isGateProtectedRelease[k] && isReleaseOfFreeGate(k, gates, colAlive, lb, ub)) {
            return false;
        }
        // If k is controlled by a still-free indicator gate, do not substitute k out (would break gate clamping).
        int gateOwner = gateOwnerOfCol[k];
        if (gateOwner == -2) {
            return false;
        }
        if (gateOwner >= 0) {
            int bCol = gates.get(gateOwner).binaryCol();
            if (colAlive[bCol] && lb[bCol] < 1.0 - 1e-9) {
                return false;
            }
        }

        int colDegOther = colRows[k].size() - 1;
        int rowDegOther = rowCols[r].size() - 1;
        if (colDegOther > 0) {
            if (colDegOther * rowDegOther > maxSubstitutionFillProduct) {
                return false;
            }
            // Prevent any affected column from growing dense and hurting sparse LU.
            IntArrayList rc = rowCols[r];
            for (int idx = 0; idx < rc.size(); idx++) {
                int j = rc.getInt(idx);
                if (j != k && colRows[j].size() + colDegOther > maxResultColDegree) {
                    return false;
                }
            }
        }

        // Conditioning guard: reject huge multiplier ratios that could degrade numerical stability.
        DoubleArrayList rv = rowVals[r];
        for (int idx = 0; idx < rv.size(); idx++) {
            if (Math.abs(rv.getDouble(idx) / ak) > maxScaleRatio) {
                return false;
            }
        }
        DoubleArrayList cv = colVals[k];
        for (int idx = 0; idx < cv.size(); idx++) {
            if (Math.abs(cv.getDouble(idx) / ak) > maxScaleRatio) {
                return false;
            }
        }
        return true;
    }

    private static void foldFixedColumn(
        int col,
        double fixVal,
        boolean[] colAlive,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        IntArrayList[] colRows,
        DoubleArrayList[] colVals,
        double[] rhs,
        double[] cost,
        double[] objectiveOffset,
        List<PostsolveOp> ops
    ) {
        colAlive[col] = false;
        if (fixVal != 0.0) {
            objectiveOffset[0] += cost[col] * fixVal;
        }
        IntArrayList cr = colRows[col];
        DoubleArrayList cv = colVals[col];
        for (int idx = 0, deg = cr.size(); idx < deg; idx++) {
            int r = cr.getInt(idx);
            double v = cv.getDouble(idx);
            if (fixVal != 0.0) {
                rhs[r] -= v * fixVal;
            }
            removeFromList(rowCols[r], rowVals[r], col);
        }
        cr.clear();
        cv.clear();
        ops.add(new FixedColOp(col, fixVal));
    }

    private static void eliminateSubstitutedPair(
        int r,
        int k,
        double ak,
        boolean[] rowAlive,
        boolean[] colAlive,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        IntArrayList[] colRows,
        DoubleArrayList[] colVals,
        double[] rhs,
        double[] cost,
        double[] fixedWeights,
        boolean[] isBinary,
        double[] objectiveOffset,
        List<PostsolveOp> ops
    ) {
        // Snapshot row r (excluding k) and col k (excluding r) for exact primal/dual postsolve.
        IntArrayList rc = rowCols[r];
        DoubleArrayList rv = rowVals[r];
        int otherRowCount = rc.size() - 1;
        int[] otherRowCols = new int[otherRowCount];
        double[] otherRowVals = new double[otherRowCount];
        int p = 0;
        for (int i = 0; i < rc.size(); i++) {
            int j = rc.getInt(i);
            if (j != k) {
                otherRowCols[p] = j;
                otherRowVals[p] = rv.getDouble(i);
                p++;
            }
        }

        IntArrayList cr = colRows[k];
        DoubleArrayList cv = colVals[k];
        int otherColCount = cr.size() - 1;
        int[] otherColRows = new int[otherColCount];
        double[] otherColVals = new double[otherColCount];
        int q = 0;
        for (int i = 0; i < cr.size(); i++) {
            int row = cr.getInt(i);
            if (row != r) {
                otherColRows[q] = row;
                otherColVals[q] = cv.getDouble(i);
                q++;
            }
        }

        double br = rhs[r];
        double ck = cost[k];

        // Detach row r from all its columns and col k from all its rows.
        for (int i = 0; i < otherRowCount; i++) {
            int j = otherRowCols[i];
            removeFromList(colRows[j], colVals[j], r);
        }
        for (int i = 0; i < otherColCount; i++) {
            int row = otherColRows[i];
            removeFromList(rowCols[row], rowVals[row], k);
        }
        rc.clear();
        rv.clear();
        cr.clear();
        cv.clear();
        rowAlive[r] = false;
        colAlive[k] = false;

        // Objective update: c_k * (b_r - sum_{j!=k} a_{rj} x_j) / a_{rk}.
        if (Math.abs(ck) > eps) {
            double ckOverAk = ck / ak;
            if (br != 0.0) {
                objectiveOffset[0] += ckOverAk * br;
            }
            for (int i = 0; i < otherRowCount; i++) {
                int j = otherRowCols[i];
                cost[j] -= ckOverAk * otherRowVals[i];
            }
        }

        // Row updates for every other row i in col k:
        // rhs[i] -= (a_{ik} / a_{rk}) * b_r; A[i, j] -= (a_{ik} / a_{rk}) * a_{rj}.
        for (int oi = 0; oi < otherColCount; oi++) {
            int row = otherColRows[oi];
            double mult = otherColVals[oi] / ak;
            if (br != 0.0) {
                rhs[row] -= mult * br;
            }
            for (int oj = 0; oj < otherRowCount; oj++) {
                int j = otherRowCols[oj];
                double delta = -mult * otherRowVals[oj];
                if (Math.abs(delta) > eps) {
                    addMatrixEntry(row, j, delta, rowCols, rowVals, colRows, colVals);
                }
            }
        }

        ops.add(
            new SubstitutedPairOp(
                r,
                k,
                ak,
                br,
                otherRowCols,
                otherRowVals,
                otherColRows,
                otherColVals,
                ck
            )
        );
    }

    private static int eliminateDominatedParallelCols(
        int n,
        boolean mipMode,
        boolean[] colAlive,
        boolean[] isBinary,
        int[] gateOwnerOfCol,
        boolean[] isGateProtectedRelease,
        List<IndicatorGate> gates,
        IntArrayList[] colRows,
        DoubleArrayList[] colVals,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        double[] lb,
        double[] ub,
        double[] cost,
        double[] rhs,
        double[] objectiveOffset,
        List<PostsolveOp> ops
    ) {
        Long2ObjectOpenHashMap<IntArrayList> buckets = new Long2ObjectOpenHashMap<>(Math.max(16, n / 2));
        int[] sortIdx = new int[16];
        for (int j = 0; j < n; j++) {
            if (!colAlive[j] || isBinary[j] || lb[j] > eps || gateOwnerOfCol[j] == -2) {
                continue;
            }
            if (mipMode && isGateProtectedRelease[j] && isReleaseOfFreeGate(j, gates, colAlive, lb, ub)) {
                continue;
            }
            IntArrayList cr = colRows[j];
            DoubleArrayList cv = colVals[j];
            int deg = cr.size();
            if (deg == 0 || deg > 8) {
                continue;
            }
            if (sortIdx.length < deg) {
                sortIdx = new int[deg];
            }
            sortColumnByRow(cr, deg, sortIdx);
            double v0 = cv.getDouble(sortIdx[0]);
            double absV0 = Math.abs(v0);
            if (absV0 < pivotMin) {
                continue;
            }
            long h = 1469598103934665603L;
            h = (h ^ deg) * 1099511628211L;
            h = (h ^ (v0 >= 0.0 ? 1L : -1L)) * 1099511628211L;
            h = (h ^ gateOwnerOfCol[j]) * 1099511628211L;
            for (int k = 0; k < deg; k++) {
                int idx = sortIdx[k];
                h = (h ^ cr.getInt(idx)) * 1099511628211L;
                long qRatio = Math.round((cv.getDouble(idx) / absV0) * 10_000.0);
                h = (h ^ qRatio) * 1099511628211L;
            }
            IntArrayList bucket = buckets.get(h);
            if (bucket == null) {
                bucket = new IntArrayList(2);
                buckets.put(h, bucket);
            }
            bucket.add(j);
        }

        int eliminated = 0;
        var it = buckets.values().iterator();
        while (it.hasNext()) {
            IntArrayList bucket = it.next();
            int bSize = bucket.size();
            if (bSize < 2) {
                continue;
            }
            for (int a = 0; a < bSize; a++) {
                int j1 = bucket.getInt(a);
                if (!colAlive[j1] || !Double.isInfinite(ub[j1])) {
                    continue;
                }
                for (int b = 0; b < bSize; b++) {
                    if (a == b) {
                        continue;
                    }
                    int j2 = bucket.getInt(b);
                    if (!colAlive[j2] || gateOwnerOfCol[j1] != gateOwnerOfCol[j2]) {
                        continue;
                    }
                    double alpha = positiveProportionalityFactor(colRows[j1], colVals[j1], colRows[j2], colVals[j2]);
                    if (alpha <= 0.0) {
                        continue;
                    }
                    double scaledCost1 = cost[j1] * alpha;
                    boolean dominates = scaledCost1 < cost[j2] - 1e-10
                            || (Math.abs(scaledCost1 - cost[j2]) <= 1e-10 && j1 < j2);
                    if (dominates) {
                        foldFixedColumn(
                            j2,
                            0.0,
                            colAlive,
                            rowCols,
                            rowVals,
                            colRows,
                            colVals,
                            rhs,
                            cost,
                            objectiveOffset,
                            ops
                        );
                        eliminated++;
                    }
                }
            }
        }
        return eliminated;
    }

    /**
     * Returns {@code alpha > 0} if {@code col2 == alpha * col1} on the exact same row set within
     * {@code 1e-10}, or {@code -1.0} otherwise.
     */
    private static double positiveProportionalityFactor(
        IntArrayList r1,
        DoubleArrayList v1,
        IntArrayList r2,
        DoubleArrayList v2
    ) {
        int deg = r1.size();
        if (deg == 0 || deg != r2.size()) {
            return -1.0;
        }
        double alpha = -1.0;
        for (int i = 0; i < deg; i++) {
            int row = r1.getInt(i);
            double a1 = v1.getDouble(i);
            double a2 = findValue(r2, v2, row);
            if (Double.isNaN(a2)) {
                return -1.0;
            }
            double ratio = a2 / a1;
            if (ratio <= 0.0 || !Double.isFinite(ratio)) {
                return -1.0;
            }
            if (alpha < 0.0) {
                alpha = ratio;
            } else if (Math.abs(ratio - alpha) > 1e-10 * Math.max(1.0, alpha)) {
                return -1.0;
            }
        }
        return alpha;
    }

    private static double findValue(IntArrayList keys, DoubleArrayList vals, int targetKey) {
        for (int i = 0, sz = keys.size(); i < sz; i++) {
            if (keys.getInt(i) == targetKey) {
                return vals.getDouble(i);
            }
        }
        return Double.NaN;
    }

    private static void sortColumnByRow(IntArrayList cr, int deg, int[] order) {
        for (int i = 0; i < deg; i++) {
            order[i] = i;
        }
        for (int i = 1; i < deg; i++) {
            int key = order[i];
            int keyRow = cr.getInt(key);
            int p = i - 1;
            while (p >= 0 && cr.getInt(order[p]) > keyRow) {
                order[p + 1] = order[p];
                p--;
            }
            order[p + 1] = key;
        }
    }

    private static void addMatrixEntry(
        int row,
        int col,
        double delta,
        IntArrayList[] rowCols,
        DoubleArrayList[] rowVals,
        IntArrayList[] colRows,
        DoubleArrayList[] colVals
    ) {
        IntArrayList rc = rowCols[row];
        DoubleArrayList rv = rowVals[row];
        for (int i = 0, sz = rc.size(); i < sz; i++) {
            if (rc.getInt(i) == col) {
                double nv = rv.getDouble(i) + delta;
                if (Math.abs(nv) <= eps) {
                    removeAt(rc, rv, i);
                    removeFromList(colRows[col], colVals[col], row);
                } else {
                    rv.set(i, nv);
                    updateInList(colRows[col], colVals[col], row, nv);
                }
                return;
            }
        }
        rc.add(col);
        rv.add(delta);
        colRows[col].add(row);
        colVals[col].add(delta);
    }

    private static void updateInList(IntArrayList keys, DoubleArrayList vals, int targetKey, double newVal) {
        for (int i = 0, sz = keys.size(); i < sz; i++) {
            if (keys.getInt(i) == targetKey) {
                vals.set(i, newVal);
                return;
            }
        }
        keys.add(targetKey);
        vals.add(newVal);
    }

    private static void removeFromList(IntArrayList keys, DoubleArrayList vals, int targetKey) {
        for (int i = 0, sz = keys.size(); i < sz; i++) {
            if (keys.getInt(i) == targetKey) {
                removeAt(keys, vals, i);
                return;
            }
        }
    }

    private static void removeAt(IntArrayList keys, DoubleArrayList vals, int idx) {
        int last = keys.size() - 1;
        if (idx != last) {
            keys.set(idx, keys.getInt(last));
            vals.set(idx, vals.getDouble(last));
        }
        keys.removeInt(last);
        vals.removeDouble(last);
    }
}
