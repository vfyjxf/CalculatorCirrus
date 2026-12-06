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
        int releaseSlackCol,
        int[] controlledCols
    ) {
        public IndicatorGate {
            controlledCols = controlledCols.clone();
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
        this.numRows = numRows;
        this.numCols = numCols;
        this.colStart = colStart.clone();
        this.rowIdx = rowIdx.clone();
        this.values = values.clone();
        this.rhs = rhs.clone();
        this.cost = cost.clone();
        this.lowerBound = lowerBound.clone();
        this.upperBound = upperBound.clone();
        this.binaryVarCols = binaryVarCols.clone();
        this.fixedChargeWeights = fixedChargeWeights.clone();
        this.preferredIncumbentBinaryCols = preferredIncumbentBinaryCols.clone();
        this.indicatorGates = List.copyOf(indicatorGates);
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
            effUpper = overrideUpper.clone();
            for (IndicatorGate gate : indicatorGates) {
                int bCol = gate.binaryCol();
                double bLb = overrideLower[bCol];
                double bUb = overrideUpper[bCol];
                if (bUb <= 1e-9) {
                    // Indicator OFF (y_b = 0): lock release slack and directly clamp controlled recipe columns to 0.
                    int relCol = gate.releaseSlackCol();
                    effUpper[relCol] = overrideLower[relCol];
                    for (int cCol : gate.controlledColsUnsafe()) {
                        effUpper[cCol] = Math.min(effUpper[cCol], overrideLower[cCol]);
                    }
                } else if (bLb >= 1.0 - 1e-9) {
                    // Indicator ON (y_b = 1): release the artificial sum(x_r) <= U_b upper bound completely.
                    effUpper[gate.releaseSlackCol()] = Double.POSITIVE_INFINITY;
                }
            }
        }
        double[] shiftedRhs = rhs.clone();
        double[] shiftedUpper = new double[numCols];
        double objOffset = 0.0;
        for (int j = 0; j < numCols; j++) {
            double lb = overrideLower[j];
            double ub = effUpper[j];
            if (ub < lb - 1e-12) {
                throw new IllegalArgumentException("upperBound < lowerBound at col " + j);
            }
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
        return new Builder();
    }

    public static final class Builder {

        private final DoubleArrayList rhsList = new DoubleArrayList(64);
        private final IntArrayList colStart = new IntArrayList(128);
        private final IntArrayList rowIdx = new IntArrayList(512);
        private final DoubleArrayList values = new DoubleArrayList(512);
        private final DoubleArrayList costs = new DoubleArrayList(128);
        private final DoubleArrayList lowers = new DoubleArrayList(128);
        private final DoubleArrayList uppers = new DoubleArrayList(128);
        private final IntArrayList binaryCols = new IntArrayList(32);
        private final DoubleArrayList fixedWeights = new DoubleArrayList(32);
        private final IntArrayList preferredIncumbentCols = new IntArrayList(32);
        private final List<IndicatorGate> indicatorGates = new ArrayList<>();
        private final List<String> colTags = new ArrayList<>();

        private Builder() {
            colStart.add(0);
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

        public int addContinuousCol(
            double cost,
            double upperBound,
            int[] rows,
            double[] vals
        ) {
            return addColInternal(cost, 0.0, upperBound, rows, vals, false, 0.0, "");
        }

        public int addContinuousCol(
            double cost,
            double upperBound,
            IntArrayList rows,
            DoubleArrayList vals
        ) {
            return addColInternal(
                cost, 0.0, upperBound, rows.toIntArray(), vals.toDoubleArray(), false, 0.0, ""
            );
        }

        public void markPreferredIncumbentBinary(int col) {
            preferredIncumbentCols.add(col);
        }

        public void addIndicatorGate(int binaryCol, int releaseSlackCol, int[] controlledCols) {
            indicatorGates.add(new IndicatorGate(binaryCol, releaseSlackCol, controlledCols));
        }

        public int addBinaryCol(
            double fixedChargeCost,
            int[] rows,
            double[] vals,
            String tag
        ) {
            Objects.requireNonNull(tag, "tag");
            return addColInternal(fixedChargeCost, 0.0, 1.0, rows, vals, true, Math.max(0.0, fixedChargeCost), tag);
        }

        public int addBinaryCol(
            double fixedChargeCost,
            IntArrayList rows,
            DoubleArrayList vals,
            String tag
        ) {
            Objects.requireNonNull(tag, "tag");
            return addColInternal(
                fixedChargeCost,
                0.0,
                1.0,
                rows.toIntArray(),
                vals.toDoubleArray(),
                true,
                Math.max(0.0, fixedChargeCost),
                tag
            );
        }

        private int addColInternal(
            double cost,
            double lb,
            double ub,
            int[] rows,
            double[] vals,
            boolean isBinary,
            double fixedWeight,
            String tag
        ) {
            if (rows.length != vals.length) {
                throw new IllegalArgumentException("rows and vals length mismatch");
            }
            int col = costs.size();
            costs.add(cost);
            lowers.add(lb);
            uppers.add(ub);
            colTags.add(tag);
            if (isBinary) {
                binaryCols.add(col);
                fixedWeights.add(fixedWeight);
            }
            // Merge any duplicate row indices inside the same column so CSC entries are unique.
            if (rows.length > 0) {
                int[] order = new int[rows.length];
                for (int i = 0; i < rows.length; i++) {
                    order[i] = i;
                }
                // Insertion sort (columns typically have 1..8 nonzeros).
                for (int i = 1; i < order.length; i++) {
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
                for (int idx : order) {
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
                indicatorGates
            );
        }
    }
}
