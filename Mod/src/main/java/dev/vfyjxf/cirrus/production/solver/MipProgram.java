package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SparseLpProblem;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Sparse CSC mixed-integer linear program with continuous flow variables and a compact set of
 * 0-1 activation variables (facilities, assumptions, wormholes).
 *
 * <p>Supports exact lower-bound shifting into standard {@code 0 <= x' <= u - l} form required by
 * {@link dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver}, keeping matrix dimensions
 * invariant across branch-and-bound nodes for full warm-start basis reuse.
 */
public final class MipProgram {

    public record ShiftedLp(SparseLpProblem lp, double objectiveOffset) {}

    /**
     * Exact indicator-constraint gate attached to a 0-1 binary variable {@code y_b}:
     * <ul>
     *     <li>When {@code y_b} is free in {@code [0, 1]} (LP relaxation), {@code releaseSlackCol} stays locked at
     *         {@code 0}, keeping {@code sum(x_r) <= U_b * y_b} as a tight lower-bound relaxation.</li>
     *     <li>When {@code y_b = 0} (branched or probed OFF), all {@code controlledCols} have their upper bounds
     *         clamped directly to {@code 0} with zero Big-M leakage.</li>
     *     <li>When {@code y_b = 1} (branched or probed ON), {@code releaseSlackCol} is opened to {@code +Infinity},
     *         completely removing the artificial {@code sum(x_r) <= U_b} cap so an underestimated {@code U_b}
     *         can NEVER cause false MIP infeasibility.</li>
     * </ul>
     */
    public record IndicatorGate(
        int binaryCol,
        int activationSlackCol,
        int releaseSlackCol,
        int[] controlledCols
    ) {
        public IndicatorGate {
            controlledCols = controlledCols.clone();
        }

        public IndicatorGate(int binaryCol, int releaseSlackCol, int[] controlledCols) {
            this(binaryCol, -1, releaseSlackCol, controlledCols);
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] controlledColsUnsafe() {
            return controlledCols;
        }
    }

    private final int numRows;
    private final int numCols;
    private final int[] colStart;
    private final int[] rowIdx;
    private final double[] values;
    private final double[] rhs;
    private final double[] cost;
    private final double[] lowerBound;
    private final double[] upperBound;
    private final int[] binaryVarCols;
    private final double[] fixedChargeWeights;
    private final int[] preferredIncumbentBinaryCols;
    private final List<IndicatorGate> indicatorGates;

    public MipProgram(
        int numRows,
        int numCols,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] lowerBound,
        double[] upperBound,
        int[] binaryVarCols,
        double[] fixedChargeWeights,
        int[] preferredIncumbentBinaryCols
    ) {
        this(
            numRows,
            numCols,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            lowerBound,
            upperBound,
            binaryVarCols,
            fixedChargeWeights,
            preferredIncumbentBinaryCols,
            List.of()
        );
    }

    public MipProgram(
        int numRows,
        int numCols,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] lowerBound,
        double[] upperBound,
        int[] binaryVarCols,
        double[] fixedChargeWeights,
        int[] preferredIncumbentBinaryCols,
        List<IndicatorGate> indicatorGates
    ) {
        this(
            numRows,
            numCols,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            lowerBound,
            upperBound,
            binaryVarCols,
            fixedChargeWeights,
            preferredIncumbentBinaryCols,
            indicatorGates,
            false
        );
    }

    private MipProgram(
        int numRows,
        int numCols,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] lowerBound,
        double[] upperBound,
        int[] binaryVarCols,
        double[] fixedChargeWeights,
        int[] preferredIncumbentBinaryCols,
        List<IndicatorGate> indicatorGates,
        boolean trustOwnedArrays
    ) {
        this.numRows = numRows;
        this.numCols = numCols;
        this.colStart = trustOwnedArrays ? colStart : colStart.clone();
        this.rowIdx = trustOwnedArrays ? rowIdx : rowIdx.clone();
        this.values = trustOwnedArrays ? values : values.clone();
        this.rhs = trustOwnedArrays ? rhs : rhs.clone();
        this.cost = trustOwnedArrays ? cost : cost.clone();
        this.lowerBound = trustOwnedArrays ? lowerBound : lowerBound.clone();
        this.upperBound = trustOwnedArrays ? upperBound : upperBound.clone();
        this.binaryVarCols = trustOwnedArrays ? binaryVarCols : binaryVarCols.clone();
        this.fixedChargeWeights = trustOwnedArrays ? fixedChargeWeights : fixedChargeWeights.clone();
        this.preferredIncumbentBinaryCols = trustOwnedArrays
                ? preferredIncumbentBinaryCols
                : preferredIncumbentBinaryCols.clone();
        this.indicatorGates = List.copyOf(indicatorGates);
    }

    static MipProgram createTrusted(
        int numRows,
        int numCols,
        int[] colStart,
        int[] rowIdx,
        double[] values,
        double[] rhs,
        double[] cost,
        double[] lowerBound,
        double[] upperBound,
        int[] binaryVarCols,
        double[] fixedChargeWeights,
        int[] preferredIncumbentBinaryCols,
        List<IndicatorGate> indicatorGates
    ) {
        return new MipProgram(
            numRows,
            numCols,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            lowerBound,
            upperBound,
            binaryVarCols,
            fixedChargeWeights,
            preferredIncumbentBinaryCols,
            indicatorGates,
            true
        );
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    int[] colStartUnsafe() {
        return colStart;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    int[] rowIdxUnsafe() {
        return rowIdx;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    double[] valuesUnsafe() {
        return values;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    double[] costUnsafe() {
        return cost;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    double[] lowerBoundUnsafe() {
        return lowerBound;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    double[] upperBoundUnsafe() {
        return upperBound;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    double[] rhsUnsafe() {
        return rhs;
    }

    public int numRows() {
        return numRows;
    }

    public int numCols() {
        return numCols;
    }

    public double[] rhsCopy() {
        return rhs.clone();
    }

    public double[] costCopy() {
        return cost.clone();
    }

    public double[] lowerBoundCopy() {
        return lowerBound.clone();
    }

    public double[] upperBoundCopy() {
        return upperBound.clone();
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] binaryVarColsUnsafe() {
        return binaryVarCols;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public double[] fixedChargeWeightsUnsafe() {
        return fixedChargeWeights;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] preferredIncumbentBinaryColsUnsafe() {
        return preferredIncumbentBinaryCols;
    }

    public int binaryVarCount() {
        return binaryVarCols.length;
    }

    public List<IndicatorGate> indicatorGates() {
        return indicatorGates;
    }

    public double costAt(int col) {
        return cost[col];
    }

    /**
     * Converts {@code (overrideCost, overrideLower, overrideUpper)} into an exact shifted standard
     * LP {@code A x' = b - A l, 0 <= x' <= u - l} without altering row or column counts, enforcing
     * exact indicator-constraint semantics for every registered {@link IndicatorGate}.
     */
    public ShiftedLp toShiftedLp(double[] overrideCost, double[] overrideLower, double[] overrideUpper) {
        double[] effUpper = overrideUpper;
        if (!indicatorGates.isEmpty()) {
            boolean cloned = false;
            for (int gi = 0, gsz = indicatorGates.size(); gi < gsz; gi++) {
                IndicatorGate gate = indicatorGates.get(gi);
                int bCol = gate.binaryCol();
                double bLb = overrideLower[bCol];
                double bUb = overrideUpper[bCol];
                if (bUb <= 1e-9) {
                    if (!cloned) {
                        effUpper = overrideUpper.clone();
                        cloned = true;
                    }
                    // Indicator OFF (y_b = 0): lock release slack and directly clamp controlled recipe columns to 0.
                    int relCol = gate.releaseSlackCol();
                    effUpper[relCol] = overrideLower[relCol];
                    for (int cCol : gate.controlledColsUnsafe()) {
                        effUpper[cCol] = Math.min(effUpper[cCol], overrideLower[cCol]);
                    }
                } else if (bLb >= 1.0 - 1e-9) {
                    if (!cloned) {
                        effUpper = overrideUpper.clone();
                        cloned = true;
                    }
                    // Indicator ON (y_b = 1): release the artificial sum(x_r) <= U_b upper bound completely.
                    effUpper[gate.releaseSlackCol()] = Double.POSITIVE_INFINITY;
                }
            }
        }
        boolean anyNonZeroLower = false;
        for (int j = 0; j < numCols; j++) {
            double lb = overrideLower[j];
            if (lb != 0.0) {
                anyNonZeroLower = true;
            }
            if (effUpper[j] < lb - 1e-12) {
                throw new IllegalArgumentException("upperBound < lowerBound at col " + j);
            }
        }
        if (!anyNonZeroLower) {
            SparseLpProblem lp = new SparseLpProblem(
                numRows, numCols, colStart, rowIdx, values, rhs, overrideCost, effUpper
            );
            return new ShiftedLp(lp, 0.0);
        }
        double[] shiftedRhs = rhs.clone();
        double[] shiftedUpper = new double[numCols];
        double objOffset = 0.0;
        for (int j = 0; j < numCols; j++) {
            double lb = overrideLower[j];
            double ub = effUpper[j];
            double span = Math.max(0.0, ub - lb);
            shiftedUpper[j] = Double.isInfinite(ub) ? Double.POSITIVE_INFINITY : span;
            if (lb != 0.0) {
                objOffset += overrideCost[j] * lb;
                int start = colStart[j];
                int end = colStart[j + 1];
                for (int p = start; p < end; p++) {
                    shiftedRhs[rowIdx[p]] -= values[p] * lb;
                }
            }
        }
        SparseLpProblem lp = new SparseLpProblem(
            numRows, numCols, colStart, rowIdx, values, shiftedRhs, overrideCost, shiftedUpper
        );
        return new ShiftedLp(lp, objOffset);
    }

    public double evaluateTrueObjective(double[] primal) {
        double sum = 0.0;
        for (int j = 0; j < numCols; j++) {
            double x = primal[j];
            if (x != 0.0) {
                sum += cost[j] * x;
            }
        }
        return sum;
    }

    public static Builder builder() {
        return new Builder(64, 128);
    }

    public static Builder builder(int estRows, int estCols) {
        return new Builder(Math.max(16, estRows), Math.max(32, estCols));
    }

    public static final class Builder {

        private final DoubleArrayList rhsList;
        private final IntArrayList colStart;
        private final IntArrayList rowIdx;
        private final DoubleArrayList values;
        private final DoubleArrayList costs;
        private final DoubleArrayList lowers;
        private final DoubleArrayList uppers;
        private final IntArrayList binaryCols = new IntArrayList(32);
        private final DoubleArrayList fixedWeights = new DoubleArrayList(32);
        private final IntArrayList preferredIncumbentCols = new IntArrayList(32);
        private final List<IndicatorGate> indicatorGates = new ArrayList<>();
        private int[] orderScratch = new int[16];

        private Builder(int estRows, int estCols) {
            this.rhsList = new DoubleArrayList(estRows);
            this.colStart = new IntArrayList(estCols + 1);
            this.rowIdx = new IntArrayList(estCols * 3);
            this.values = new DoubleArrayList(estCols * 3);
            this.costs = new DoubleArrayList(estCols);
            this.lowers = new DoubleArrayList(estCols);
            this.uppers = new DoubleArrayList(estCols);
            this.colStart.add(0);
        }

        public int addRow(double rhsValue) {
            int idx = rhsList.size();
            rhsList.add(rhsValue);
            return idx;
        }

        public void addToRowRhs(int row, double delta) {
            rhsList.set(row, rhsList.getDouble(row) + delta);
        }

        public int numRows() {
            return rhsList.size();
        }

        public int numCols() {
            return costs.size();
        }

        public int addContinuousCol(double cost, double upperBound, int row, double val) {
            int col = costs.size();
            costs.add(cost);
            lowers.add(0.0);
            uppers.add(upperBound);
            if (Math.abs(val) > 1e-15) {
                rowIdx.add(row);
                values.add(val);
            }
            colStart.add(rowIdx.size());
            return col;
        }

        public int addContinuousCol(double cost, double upperBound, int r0, double v0, int r1, double v1) {
            int col = costs.size();
            costs.add(cost);
            lowers.add(0.0);
            uppers.add(upperBound);
            if (r0 == r1) {
                double sum = v0 + v1;
                if (Math.abs(sum) > 1e-15) {
                    rowIdx.add(r0);
                    values.add(sum);
                }
            } else if (r0 < r1) {
                if (Math.abs(v0) > 1e-15) {
                    rowIdx.add(r0);
                    values.add(v0);
                }
                if (Math.abs(v1) > 1e-15) {
                    rowIdx.add(r1);
                    values.add(v1);
                }
            } else {
                if (Math.abs(v1) > 1e-15) {
                    rowIdx.add(r1);
                    values.add(v1);
                }
                if (Math.abs(v0) > 1e-15) {
                    rowIdx.add(r0);
                    values.add(v0);
                }
            }
            colStart.add(rowIdx.size());
            return col;
        }

        public int addContinuousCol(
            double cost,
            double upperBound,
            int[] rows,
            double[] vals
        ) {
            return addColInternal(cost, 0.0, upperBound, rows, vals, rows.length, false, 0.0);
        }

        public int addContinuousCol(
            double cost,
            double upperBound,
            IntArrayList rows,
            DoubleArrayList vals
        ) {
            if (rows.size() != vals.size()) {
                throw new IllegalArgumentException("rows and vals length mismatch");
            }
            return addColInternal(
                cost, 0.0, upperBound, rows.elements(), vals.elements(), rows.size(), false, 0.0
            );
        }

        public void markPreferredIncumbentBinary(int col) {
            preferredIncumbentCols.add(col);
        }

        public void addIndicatorGate(int binaryCol, int releaseSlackCol, int[] controlledCols) {
            indicatorGates.add(new IndicatorGate(binaryCol, -1, releaseSlackCol, controlledCols));
        }

        public void addIndicatorGate(
            int binaryCol,
            int activationSlackCol,
            int releaseSlackCol,
            int[] controlledCols
        ) {
            indicatorGates.add(new IndicatorGate(binaryCol, activationSlackCol, releaseSlackCol, controlledCols));
        }

        public int addBinaryCol(
            double fixedChargeCost,
            int[] rows,
            double[] vals,
            String tag
        ) {
            Objects.requireNonNull(tag, "tag");
            return addColInternal(fixedChargeCost, 0.0, 1.0, rows, vals, rows.length, true, Math.max(0.0, fixedChargeCost));
        }

        public int addBinaryCol(
            double fixedChargeCost,
            IntArrayList rows,
            DoubleArrayList vals,
            String tag
        ) {
            Objects.requireNonNull(tag, "tag");
            if (rows.size() != vals.size()) {
                throw new IllegalArgumentException("rows and vals length mismatch");
            }
            return addColInternal(
                fixedChargeCost,
                0.0,
                1.0,
                rows.elements(),
                vals.elements(),
                rows.size(),
                true,
                Math.max(0.0, fixedChargeCost)
            );
        }

        private int addColInternal(
            double cost,
            double lb,
            double ub,
            int[] rows,
            double[] vals,
            int len,
            boolean isBinary,
            double fixedWeight
        ) {
            int col = costs.size();
            costs.add(cost);
            lowers.add(lb);
            uppers.add(ub);
            if (isBinary) {
                binaryCols.add(col);
                fixedWeights.add(fixedWeight);
            }
            // Fast paths for 1-row and 2-row columns (85%+ of all LP columns: zero scratch/sorting!).
            if (len == 1) {
                double v = vals[0];
                if (Math.abs(v) > 1e-15) {
                    rowIdx.add(rows[0]);
                    values.add(v);
                }
            } else if (len == 2) {
                int r0 = rows[0];
                int r1 = rows[1];
                if (r0 == r1) {
                    double v = vals[0] + vals[1];
                    if (Math.abs(v) > 1e-15) {
                        rowIdx.add(r0);
                        values.add(v);
                    }
                } else if (r0 < r1) {
                    if (Math.abs(vals[0]) > 1e-15) {
                        rowIdx.add(r0);
                        values.add(vals[0]);
                    }
                    if (Math.abs(vals[1]) > 1e-15) {
                        rowIdx.add(r1);
                        values.add(vals[1]);
                    }
                } else {
                    if (Math.abs(vals[1]) > 1e-15) {
                        rowIdx.add(r1);
                        values.add(vals[1]);
                    }
                    if (Math.abs(vals[0]) > 1e-15) {
                        rowIdx.add(r0);
                        values.add(vals[0]);
                    }
                }
            } else if (len > 2) {
                int[] order = orderScratch;
                if (order.length < len) {
                    order = new int[len];
                    orderScratch = order;
                }
                for (int i = 0; i < len; i++) {
                    order[i] = i;
                }
                for (int i = 1; i < len; i++) {
                    int key = order[i];
                    int rKey = rows[key];
                    int j = i - 1;
                    while (j >= 0 && rows[order[j]] > rKey) {
                        order[j + 1] = order[j];
                        j--;
                    }
                    order[j + 1] = key;
                }
                int prevRow = -1;
                double acc = 0.0;
                for (int i = 0; i < len; i++) {
                    int idx = order[i];
                    int r = rows[idx];
                    double v = vals[idx];
                    if (r == prevRow) {
                        acc += v;
                    } else {
                        if (prevRow >= 0 && Math.abs(acc) > 1e-15) {
                            rowIdx.add(prevRow);
                            values.add(acc);
                        }
                        prevRow = r;
                        acc = v;
                    }
                }
                if (prevRow >= 0 && Math.abs(acc) > 1e-15) {
                    rowIdx.add(prevRow);
                    values.add(acc);
                }
            }
            colStart.add(rowIdx.size());
            return col;
        }

        public MipProgram build() {
            double[] fullFixedWeights = new double[costs.size()];
            Arrays.fill(fullFixedWeights, 0.0);
            for (int i = 0; i < binaryCols.size(); i++) {
                fullFixedWeights[binaryCols.getInt(i)] = fixedWeights.getDouble(i);
            }
            return new MipProgram(
                rhsList.size(),
                costs.size(),
                colStart.toIntArray(),
                rowIdx.toIntArray(),
                values.toDoubleArray(),
                rhsList.toDoubleArray(),
                costs.toDoubleArray(),
                lowers.toDoubleArray(),
                uppers.toDoubleArray(),
                binaryCols.toIntArray(),
                fullFixedWeights,
                preferredIncumbentCols.toIntArray(),
                indicatorGates,
                true
            );
        }
    }
}
