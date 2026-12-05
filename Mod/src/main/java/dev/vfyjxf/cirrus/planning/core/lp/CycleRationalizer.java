package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import org.jspecify.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Rationalizes continuous positive LP flows on an active strongly connected component (SCC) into a
 * minimal exact integer single-iteration template {@code m_r >= 1} that strictly preserves mass
 * conservation ({@code Delta_u >= 0} for all internal closed resources) and {@link SafeMath} bounds.
 *
 * <p>Three-stage pipeline:
 * <ol>
 *   <li>Stern-Brocot continued-fraction approximation (per-ratio denominator cap 1024, {@code lcm}
 *       guarded by {@link SafeMath} up to {@code 1_000_000}) with exact {@code long} conservation
 *       verification.</li>
 *   <li>Exact {@link BigInteger} rational RREF nullspace recovery on tightly balanced internal
 *       rows of the tiny active SCC (zero floating-point rounding drift).</li>
 *   <li>Bounded integer ceiling + greedy internal-deficit repair fallback.</li>
 * </ol>
 */
public final class CycleRationalizer {

    public static final long maxRatioDenominator = 1024L;
    public static final long maxTemplateLcm = 1_000_000L;
    private static final double cfTolerance = 1e-8;
    private static final double tightRowTol = 1e-5;

    private CycleRationalizer() {}

    public record BoundSinglyStep(
        int recipeId,
        Map<Integer, Long> inputs,
        Map<Integer, Long> outputs
    ) {}

    public record RationalizedCycle(
        long[] multipliers,
        Map<Integer, Long> netDelta,
        boolean exactRational
    ) {}

    /**
     * Converts continuous LP flows {@code flows[0..k-1] > 0} into a primitive integer multiplier
     * vector satisfying exact non-negative net balance on every resource in
     * {@code internalClosedResources}.
     */
    public static @Nullable RationalizedCycle rationalize(
        List<BoundSinglyStep> steps,
        double[] flows,
        Set<Integer> internalClosedResources
    ) {
        int k = steps.size();
        if (k == 0 || flows.length != k) {
            return null;
        }
        if (k == 1) {
            long[] m = new long[]{1L};
            Map<Integer, Long> delta = computeNetDelta(steps, m);
            if (delta == null) return null;
            return new RationalizedCycle(m, delta, true);
        }

        // Stage 1: Stern-Brocot continued-fraction recovery relative to smallest flow.
        int ref = 0;
        for (int i = 1; i < k; i++) {
            if (flows[i] < flows[ref]) {
                ref = i;
            }
        }
        double base = flows[ref];
        if (!Double.isFinite(base) || base <= 0.0) {
            return null;
        }

        long[] mults = trySternBrocot(steps, flows, base, internalClosedResources);
        if (mults != null) {
            Map<Integer, Long> delta = computeNetDelta(steps, mults);
            if (delta != null && isInternallyConserved(delta, internalClosedResources)) {
                return new RationalizedCycle(mults, delta, true);
            }
        }

        // Stage 2: Exact BigInteger RREF over tightly balanced internal rows.
        long[] exactNull = tryExactBigIntegerNullspace(steps, flows, internalClosedResources);
        if (exactNull != null) {
            Map<Integer, Long> delta = computeNetDelta(steps, exactNull);
            if (delta != null && isInternallyConserved(delta, internalClosedResources)) {
                return new RationalizedCycle(exactNull, delta, true);
            }
        }

        // Stage 3: Safe ceiling + bounded internal-deficit repair.
        long[] repaired = tryCeilingWithRepair(steps, flows, base, internalClosedResources);
        if (repaired != null) {
            Map<Integer, Long> delta = computeNetDelta(steps, repaired);
            if (delta != null && isInternallyConserved(delta, internalClosedResources)) {
                return new RationalizedCycle(repaired, delta, false);
            }
        }

        return null;
    }

    /**
     * Stern-Brocot / continued-fraction rational approximation of {@code value > 0} with
     * denominator {@code <= maxDenom}.
     */
    public static long[] approximateFraction(double value, long maxDenom, double tol) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return new long[]{1L, 1L};
        }
        long p0 = 0L, q0 = 1L;
        long p1 = 1L, q1 = 0L;
        double x = value;

        for (int iter = 0; iter < 64; iter++) {
            double fl = Math.floor(x);
            if (fl > (double) (SafeMath.saturationLimit / Math.max(1L, Math.max(p1, q1)))) {
                break;
            }
            long a = (long) fl;
            long p2 = SafeMath.addSaturating(SafeMath.mulSaturating(a, p1), p0);
            long q2 = SafeMath.addSaturating(SafeMath.mulSaturating(a, q1), q0);
            if (q2 > maxDenom || p2 >= SafeMath.saturationLimit) {
                // Pick the best semiconvergent within maxDenom.
                long maxA = (maxDenom - q0) / Math.max(1L, q1);
                if (maxA >= 1L) {
                    long ps = SafeMath.addSaturating(SafeMath.mulSaturating(maxA, p1), p0);
                    long qs = SafeMath.addSaturating(SafeMath.mulSaturating(maxA, q1), q0);
                    if (qs > 0L
                            && qs <= maxDenom
                            && ps > 0L
                            && Math.abs((double) ps / qs - value) < Math.abs((double) p1 / Math.max(1L, q1) - value)) {
                        return reduce(ps, qs);
                    }
                }
                break;
            }
            p0 = p1;
            q0 = q1;
            p1 = p2;
            q1 = q2;
            if (q1 > 0L && Math.abs((double) p1 / q1 - value) <= tol * Math.max(1.0, value)) {
                return reduce(p1, q1);
            }
            double rem = x - a;
            if (rem <= 1e-13) {
                break;
            }
            x = 1.0 / rem;
        }
        if (q1 <= 0L || p1 <= 0L) {
            return new long[]{Math.max(1L, Math.round(value)), 1L};
        }
        return reduce(p1, q1);
    }

    private static long @Nullable [] trySternBrocot(
        List<BoundSinglyStep> steps,
        double[] flows,
        double base,
        Set<Integer> internalClosedResources
    ) {
        int k = steps.size();
        long[] nums = new long[k];
        long[] dens = new long[k];
        long commonLcm = 1L;
        for (int i = 0; i < k; i++) {
            double ratio = flows[i] / base;
            long[] frac = approximateFraction(ratio, maxRatioDenominator, cfTolerance);
            nums[i] = frac[0];
            dens[i] = frac[1];
            long nextLcm = safeLcm(commonLcm, dens[i]);
            if (nextLcm <= 0L || nextLcm > maxTemplateLcm) {
                return null;
            }
            commonLcm = nextLcm;
        }
        long[] m = new long[k];
        long g = 0L;
        for (int i = 0; i < k; i++) {
            long factor = commonLcm / dens[i];
            if (SafeMath.willOverflowMul(nums[i], factor)) {
                return null;
            }
            m[i] = nums[i] * factor;
            if (m[i] <= 0L) return null;
            g = gcd(g, m[i]);
        }
        if (g > 1L) {
            for (int i = 0; i < k; i++) {
                m[i] /= g;
            }
        }
        Map<Integer, Long> delta = computeNetDelta(steps, m);
        if (delta == null || !isInternallyConserved(delta, internalClosedResources)) {
            return null;
        }
        return m;
    }

    private static long @Nullable [] tryExactBigIntegerNullspace(
        List<BoundSinglyStep> steps,
        double[] flows,
        Set<Integer> internalClosedResources
    ) {
        int k = steps.size();
        if (k > 64 || internalClosedResources.isEmpty()) {
            return null;
        }
        // Identify tightly balanced internal rows where |sum_r x_r * S_{u,r}| <= tightRowTol * scale.
        List<Integer> tightRows = new ArrayList<>();
        for (int u : new TreeSet<>(internalClosedResources)) {
            double net = 0.0;
            double gross = 0.0;
            for (int r = 0; r < k; r++) {
                long outAmt = steps.get(r).outputs().getOrDefault(u, 0L);
                long inAmt = steps.get(r).inputs().getOrDefault(u, 0L);
                net += flows[r] * (double) (outAmt - inAmt);
                gross += flows[r] * (double) (outAmt + inAmt);
            }
            if (gross > 0.0 && Math.abs(net) <= tightRowTol * Math.max(1.0, gross)) {
                tightRows.add(u);
            }
        }
        if (tightRows.isEmpty()) {
            return null;
        }

        int mRows = tightRows.size();
        BigFrac[][] mat = new BigFrac[mRows][k];
        for (int r = 0; r < mRows; r++) {
            int u = tightRows.get(r);
            for (int c = 0; c < k; c++) {
                long coeff = steps.get(c).outputs().getOrDefault(u, 0L) - steps.get(c).inputs().getOrDefault(u, 0L);
                mat[r][c] = BigFrac.of(coeff);
            }
        }

        // Exact Gauss-Jordan RREF over Q.
        int[] pivotColForRow = new int[mRows];
        Arrays.fill(pivotColForRow, -1);
        boolean[] isPivotCol = new boolean[k];
        int pivotRow = 0;
        for (int c = 0; c < k && pivotRow < mRows; c++) {
            int sel = -1;
            for (int r = pivotRow; r < mRows; r++) {
                if (!mat[r][c].isZero()) {
                    sel = r;
                    break;
                }
            }
            if (sel < 0) continue;
            if (sel != pivotRow) {
                BigFrac[] tmp = mat[pivotRow];
                mat[pivotRow] = mat[sel];
                mat[sel] = tmp;
            }
            BigFrac piv = mat[pivotRow][c];
            for (int j = c; j < k; j++) {
                mat[pivotRow][j] = mat[pivotRow][j].div(piv);
            }
            for (int r = 0; r < mRows; r++) {
                if (r == pivotRow || mat[r][c].isZero()) continue;
                BigFrac factor = mat[r][c];
                for (int j = c; j < k; j++) {
                    mat[r][j] = mat[r][j].sub(factor.mul(mat[pivotRow][j]));
                }
            }
            pivotColForRow[pivotRow] = c;
            isPivotCol[c] = true;
            pivotRow++;
        }

        List<Integer> freeCols = new ArrayList<>();
        for (int c = 0; c < k; c++) {
            if (!isPivotCol[c]) {
                freeCols.add(c);
            }
        }
        if (freeCols.isEmpty()) {
            return null;
        }

        // Set free variables to rationalized LP flow ratios relative to first free variable.
        BigFrac[] sol = new BigFrac[k];
        double freeBase = flows[freeCols.get(0)];
        if (freeBase <= 0.0) return null;
        for (int fc : freeCols) {
            long[] frac = approximateFraction(flows[fc] / freeBase, maxRatioDenominator, cfTolerance);
            sol[fc] = BigFrac.of(frac[0], frac[1]);
        }
        // Back-substitute exact dependent pivot variables.
        for (int r = 0; r < pivotRow; r++) {
            int pc = pivotColForRow[r];
            BigFrac val = BigFrac.zero;
            for (int fc : freeCols) {
                if (!mat[r][fc].isZero()) {
                    val = val.sub(mat[r][fc].mul(sol[fc]));
                }
            }
            if (val.signum() <= 0) {
                return null;
            }
            sol[pc] = val;
        }

        // Clear denominators and reduce by GCD into primitive positive long[].
        BigInteger lcm = BigInteger.ONE;
        for (int c = 0; c < k; c++) {
            if (sol[c] == null || sol[c].signum() <= 0) return null;
            BigInteger d = sol[c].den;
            BigInteger g = lcm.gcd(d);
            lcm = lcm.divide(g).multiply(d);
            if (lcm.bitLength() > 60) return null;
        }

        BigInteger[] ints = new BigInteger[k];
        BigInteger totalGcd = BigInteger.ZERO;
        for (int c = 0; c < k; c++) {
            ints[c] = sol[c].num.multiply(lcm.divide(sol[c].den));
            totalGcd = totalGcd.gcd(ints[c]);
        }
        long[] out = new long[k];
        BigInteger limit = BigInteger.valueOf(SafeMath.saturationLimit / 16L);
        for (int c = 0; c < k; c++) {
            BigInteger reduced = totalGcd.compareTo(BigInteger.ONE) > 0 ? ints[c].divide(totalGcd) : ints[c];
            if (reduced.signum() <= 0 || reduced.compareTo(limit) > 0) {
                return null;
            }
            out[c] = reduced.longValueExact();
        }
        return out;
    }

    private static long @Nullable [] tryCeilingWithRepair(
        List<BoundSinglyStep> steps,
        double[] flows,
        double base,
        Set<Integer> internalClosedResources
    ) {
        int k = steps.size();
        long[] scales = {1L, 4L, 16L, 64L};
        int maxRepairs = Math.max(64, k * 32);
        for (long scale : scales) {
            long[] m = new long[k];
            boolean scaleOk = true;
            for (int i = 0; i < k; i++) {
                double scaled = (flows[i] / base) * (double) scale;
                if (!Double.isFinite(scaled) || scaled <= 0.0 || scaled > (double) (SafeMath.saturationLimit / 64L)) {
                    scaleOk = false;
                    break;
                }
                m[i] = Math.max(1L, (long) Math.ceil(scaled - 1e-12));
            }
            if (!scaleOk) {
                continue;
            }

            for (int round = 0; round < maxRepairs; round++) {
                Map<Integer, Long> delta = computeNetDelta(steps, m);
                if (delta == null) break;
                int deficitRes = -1;
                long deficitAmt = 0L;
                for (int u : internalClosedResources) {
                    long d = delta.getOrDefault(u, 0L);
                    if (d < 0L) {
                        deficitRes = u;
                        deficitAmt = -d;
                        break;
                    }
                }
                if (deficitRes < 0) {
                    if (!isInternallyConserved(delta, internalClosedResources)) {
                        break;
                    }
                    long g = 0L;
                    for (long v : m) g = gcd(g, v);
                    if (g > 1L) {
                        for (int i = 0; i < k; i++) m[i] /= g;
                    }
                    return m;
                }
                int bestStep = -1;
                long bestNetOut = 0L;
                double bestScore = -1.0;
                for (int r = 0; r < k; r++) {
                    BoundSinglyStep st = steps.get(r);
                    long netOut = st.outputs().getOrDefault(deficitRes, 0L)
                            - st.inputs().getOrDefault(deficitRes, 0L);
                    if (netOut <= 0L) continue;
                    long internalDrag = 0L;
                    for (var ie : st.inputs().entrySet()) {
                        if (internalClosedResources.contains(ie.getKey())) {
                            long netIn = ie.getValue() - st.outputs().getOrDefault(ie.getKey(), 0L);
                            if (netIn > 0L) {
                                internalDrag = SafeMath.addSaturating(internalDrag, netIn);
                            }
                        }
                    }
                    double score = (double) netOut / (1.0 + (double) internalDrag);
                    if (score > bestScore + 1e-12 || (Math.abs(score - bestScore) <= 1e-12 && netOut > bestNetOut)) {
                        bestScore = score;
                        bestNetOut = netOut;
                        bestStep = r;
                    }
                }
                if (bestStep < 0) {
                    break;
                }
                long add = SafeMath.ceilDiv(deficitAmt, bestNetOut);
                if (SafeMath.willOverflowAdd(m[bestStep], add)) {
                    break;
                }
                m[bestStep] += add;
            }
        }
        return null;
    }

    public static @Nullable Map<Integer, Long> computeNetDelta(List<BoundSinglyStep> steps, long[] mults) {
        Map<Integer, Long> delta = new TreeMap<>();
        for (int i = 0; i < steps.size(); i++) {
            long m = mults[i];
            if (m <= 0L) return null;
            BoundSinglyStep st = steps.get(i);
            for (var e : st.inputs().entrySet()) {
                if (SafeMath.willOverflowMul(m, e.getValue())) return null;
                long c = m * e.getValue();
                long prev = delta.getOrDefault(e.getKey(), 0L);
                if (SafeMath.willOverflowAdd(prev, -c)) return null;
                delta.put(e.getKey(), prev - c);
            }
            for (var e : st.outputs().entrySet()) {
                if (SafeMath.willOverflowMul(m, e.getValue())) return null;
                long p = m * e.getValue();
                long prev = delta.getOrDefault(e.getKey(), 0L);
                if (SafeMath.willOverflowAdd(prev, p)) return null;
                delta.put(e.getKey(), prev + p);
            }
        }
        return delta;
    }

    private static boolean isInternallyConserved(Map<Integer, Long> delta, Set<Integer> internalClosedResources) {
        for (int u : internalClosedResources) {
            if (delta.getOrDefault(u, 0L) < 0L) {
                return false;
            }
        }
        for (long v : delta.values()) {
            if (v > 0L) {
                return true;
            }
        }
        return false;
    }

    private static long[] reduce(long p, long q) {
        long g = gcd(p, q);
        return new long[]{p / g, q / g};
    }

    public static long gcd(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return Math.max(1L, x);
    }

    private static long safeLcm(long a, long b) {
        if (a <= 0L || b <= 0L) return 0L;
        long g = gcd(a, b);
        long div = a / g;
        if (SafeMath.willOverflowMul(div, b)) {
            return -1L;
        }
        return div * b;
    }

    private static final class BigFrac {
        static final BigFrac zero = new BigFrac(BigInteger.ZERO, BigInteger.ONE);

        final BigInteger num;
        final BigInteger den;

        private BigFrac(BigInteger num, BigInteger den) {
            if (den.signum() < 0) {
                num = num.negate();
                den = den.negate();
            }
            if (num.signum() == 0) {
                this.num = BigInteger.ZERO;
                this.den = BigInteger.ONE;
            } else {
                BigInteger g = num.abs().gcd(den);
                this.num = num.divide(g);
                this.den = den.divide(g);
            }
        }

        static BigFrac of(long v) {
            return v == 0L ? zero : new BigFrac(BigInteger.valueOf(v), BigInteger.ONE);
        }

        static BigFrac of(long n, long d) {
            return new BigFrac(BigInteger.valueOf(n), BigInteger.valueOf(d));
        }

        boolean isZero() {
            return num.signum() == 0;
        }

        int signum() {
            return num.signum();
        }

        BigFrac sub(BigFrac o) {
            return new BigFrac(num.multiply(o.den).subtract(o.num.multiply(den)), den.multiply(o.den));
        }

        BigFrac mul(BigFrac o) {
            return new BigFrac(num.multiply(o.num), den.multiply(o.den));
        }

        BigFrac div(BigFrac o) {
            return new BigFrac(num.multiply(o.den), den.multiply(o.num));
        }
    }
}
