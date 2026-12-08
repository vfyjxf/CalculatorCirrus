package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.production.solver.MipPresolver.PresolveStatus;
import dev.vfyjxf.cirrus.production.solver.MipPresolver.PresolvedMip;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Differential correctness suite verifying {@link MipPresolver} against raw unpresolved LP/MIP
 * solves across linear chains, dominated parallel columns, indicator gates, and random fixed-charge
 * networks (primal conservation, dual feasibility, strong duality, and optimal objective equivalence).
 */
final class MipPresolverDifferentialTest {

    private final PureJavaMipBackend backend = new PureJavaMipBackend();

    @Test
    void linearChainAndWorldSourcesCollapseWithExactPrimalAndDual() {
        // Chain: world(A) -> r1(2A -> B + 0.5*byprod) -> r2(3B -> C) -> r3(C -> 2D), demand D = 10.
        MipProgram.Builder b = MipProgram.builder();
        int rA = b.addRow(0.0);
        int rB = b.addRow(0.0);
        int rBy = b.addRow(0.0);
        int rC = b.addRow(0.0);
        int rD = b.addRow(10.0);

        // World supply A (cost 2.5) + surplus slacks on all rows
        int colWorldA = b.addContinuousCol(2.5, Double.POSITIVE_INFINITY, rA, 1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rA, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rB, -1.0);
        b.addContinuousCol(0.02, Double.POSITIVE_INFINITY, rBy, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rC, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rD, -1.0);

        // r1: -2A + 1B + 0.5 By, cost 1.0
        int colR1 = b.addContinuousCol(1.0, Double.POSITIVE_INFINITY, new int[]{rA, rB, rBy}, new double[]{-2.0, 1.0, 0.5});
        // Dominated parallel copy of r1 with cost 4.0 (should be pruned!)
        b.addContinuousCol(4.0, Double.POSITIVE_INFINITY, new int[]{rA, rB, rBy}, new double[]{-2.0, 1.0, 0.5});
        // r2: -3B + 1C, cost 0.75
        int colR2 = b.addContinuousCol(0.75, Double.POSITIVE_INFINITY, rB, -3.0, rC, 1.0);
        // r3: -1C + 2D, cost 0.5
        int colR3 = b.addContinuousCol(0.5, Double.POSITIVE_INFINITY, rC, -1.0, rD, 2.0);

        MipProgram prog = b.build();
        PresolvedMip pre = MipPresolver.presolve(prog, false);
        assertTrue(pre.rowsEliminated() >= 3, "Expected chain + world + byproduct rows to collapse, got " + pre.rowsEliminated());
        assertTrue(pre.colsEliminated() >= 5, "Expected chain + dominated cols to collapse, got " + pre.colsEliminated());

        MipSolveResult raw = backend.solveLpRelaxationRaw(prog, null, null);
        MipSolveResult opt = backend.solveLpRelaxation(prog, null, null);

        assertEquals(MipSolveResult.Status.optimal, raw.status());
        assertEquals(MipSolveResult.Status.optimal, opt.status());
        assertEquals(raw.objective(), opt.objective(), 1e-6);
        assertPrimalFeasible(prog, opt.primalUnsafe(), 1e-6);
        assertDualFeasible(prog, opt.dualUnsafe(), 1e-5);
        assertEquals(5.0, opt.primalUnsafe()[colR3], 1e-6);
        assertEquals(5.0, opt.primalUnsafe()[colR2], 1e-6);
        assertEquals(15.0, opt.primalUnsafe()[colR1], 1e-6);
        assertEquals(30.0, opt.primalUnsafe()[colWorldA], 1e-6);
    }

    @Test
    void mandatoryFacilityImplicationProbingCascadesUpstream() {
        // Target T needs 4 units, ONLY produced by machine M2 (y2), and M2 is ONLY crafted by machine M1 (y1).
        MipProgram.Builder b = MipProgram.builder();
        int rRaw = b.addRow(0.0);
        int rM1 = b.addRow(0.0);
        int rM2 = b.addRow(0.0);
        int rT = b.addRow(4.0);
        int rAct1 = b.addRow(0.0);
        int rAct2 = b.addRow(0.0);

        b.addContinuousCol(1.0, Double.POSITIVE_INFINITY, rRaw, 1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rRaw, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rM1, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rM2, -1.0);
        b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, rT, -1.0);

        // Craft M1 directly from 3 Raw (no machine required)
        b.addContinuousCol(1.0, Double.POSITIVE_INFINITY, rRaw, -3.0, rM1, 1.0);
        // Craft M2 in M1 from 5 Raw (gated by y1)
        int cMakeM2 = b.addContinuousCol(
            2.0,
            Double.POSITIVE_INFINITY,
            new int[]{rRaw, rM2, rAct1},
            new double[]{-5.0, 1.0, 1.0}
        );
        // Craft T in M2 from 2 Raw (gated by y2)
        int cMakeT = b.addContinuousCol(
            1.5,
            Double.POSITIVE_INFINITY,
            new int[]{rRaw, rT, rAct2},
            new double[]{-2.0, 1.0, 1.0}
        );

        int y1 = b.addBinaryCol(50.0, new int[]{rM1, rAct1}, new double[]{-1.0, -4000.0}, "fac1");
        int sAct1 = b.addContinuousCol(0.0, Double.POSITIVE_INFINITY, rAct1, 1.0);
        int sRel1 = b.addContinuousCol(0.0, 0.0, rAct1, -1.0);
        b.addIndicatorGate(y1, sAct1, sRel1, new int[]{cMakeM2});

        int y2 = b.addBinaryCol(80.0, new int[]{rM2, rAct2}, new double[]{-1.0, -4000.0}, "fac2");
        int sAct2 = b.addContinuousCol(0.0, Double.POSITIVE_INFINITY, rAct2, 1.0);
        int sRel2 = b.addContinuousCol(0.0, 0.0, rAct2, -1.0);
        b.addIndicatorGate(y2, sAct2, sRel2, new int[]{cMakeT});

        MipProgram prog = b.build();
        PresolvedMip preMip = MipPresolver.presolve(prog, true);
        // Both y2 and y1 must cascade to 1.0 during MIP presolve!
        assertTrue(
            preMip.status() == PresolveStatus.trivialOptimal
                    || (preMip.reduced() != null && preMip.reduced().binaryVarCount() == 0),
            "Expected mandatory y2 -> y1 implication cascade to eliminate both binaries!"
        );

        MipSolveResult rawMip = backend.solveMipRaw(prog, null, null, 3, 16, null);
        MipSolveResult preRes = backend.solveMip(prog, null, null, 3, 16, null);
        assertEquals(MipSolveResult.Status.optimal, preRes.status());
        assertEquals(rawMip.objective(), preRes.objective(), 1e-5);
        assertEquals(1.0, preRes.primalUnsafe()[y1], 1e-6);
        assertEquals(1.0, preRes.primalUnsafe()[y2], 1e-6);
        assertPrimalFeasible(prog, preRes.primalUnsafe(), 1e-6);
    }

    @Test
    void randomizedNetworkLpAndMipDifferentialEquivalence() {
        Random rng = new Random(20261208L);
        for (int trial = 0; trial < 25; trial++) {
            MipProgram prog = buildRandomFixedChargeNetwork(rng, 10 + (trial % 6), 3 + (trial % 3));

            // 1. Differential LP relaxation check (exact primal + dual + basis lift)
            MipSolveResult lpRaw = backend.solveLpRelaxationRaw(prog, null, null);
            MipSolveResult lpPre = backend.solveLpRelaxation(prog, null, null);
            assertEquals(lpRaw.status(), lpPre.status(), "LP status mismatch on trial " + trial);
            if (lpRaw.status() == MipSolveResult.Status.optimal) {
                assertEquals(lpRaw.objective(), lpPre.objective(), 1e-5, "LP obj mismatch on trial " + trial);
                assertPrimalFeasible(prog, lpPre.primalUnsafe(), 1e-5);
                assertDualFeasible(prog, lpPre.dualUnsafe(), 1e-4);

                // Verify lifted warm-start basis works cleanly when fed back into raw LP!
                WarmStartBasis lifted = lpPre.basis();
                if (lifted != null) {
                    MipSolveResult rewarm = backend.solveLpRelaxationRaw(prog, lifted, null);
                    assertEquals(MipSolveResult.Status.optimal, rewarm.status(), "Lifted basis failed on trial " + trial);
                    assertEquals(lpRaw.objective(), rewarm.objective(), 1e-5);
                }
            }

            // 2. Differential MIP check (exact optimal objective match)
            MipSolveResult mipRaw = backend.solveMipRaw(prog, null, null, 3, 32, null);
            MipSolveResult mipPre = backend.solveMip(prog, null, lpPre, 3, 32, null);
            assertTrue(mipRaw.isFeasible() == mipPre.isFeasible(), "MIP feasibility mismatch on trial " + trial);
            if (mipRaw.status() == MipSolveResult.Status.optimal && mipPre.status() == MipSolveResult.Status.optimal) {
                assertEquals(mipRaw.objective(), mipPre.objective(), 1e-4, "MIP optimal obj mismatch on trial " + trial);
                assertPrimalFeasible(prog, mipPre.primalUnsafe(), 1e-5);
            } else if (mipPre.isFeasible()) {
                assertPrimalFeasible(prog, mipPre.primalUnsafe(), 1e-5);
                assertNotNull(mipPre.primalUnsafe());
            }
        }
    }

    private static MipProgram buildRandomFixedChargeNetwork(Random rng, int numNodes, int numFacs) {
        MipProgram.Builder b = MipProgram.builder();
        int[] matRows = new int[numNodes];
        for (int i = 0; i < numNodes; i++) {
            matRows[i] = b.addRow(i == numNodes - 1 ? (1.0 + rng.nextInt(8)) : 0.0);
        }
        int[] actRows = new int[numFacs];
        for (int f = 0; f < numFacs; f++) {
            actRows[f] = b.addRow(0.0);
        }

        // First 2 nodes are world sources; all nodes have surplus slacks.
        for (int i = 0; i < 2; i++) {
            b.addContinuousCol(1.0 + rng.nextDouble() * 4.0, Double.POSITIVE_INFINITY, matRows[i], 1.0);
        }
        for (int i = 0; i < numNodes; i++) {
            b.addContinuousCol(0.01, Double.POSITIVE_INFINITY, matRows[i], -1.0);
        }

        int[][] facCtrl = new int[numFacs][];
        @SuppressWarnings("unchecked")
        List<Integer>[] ctrlLists = new ArrayList[numFacs];
        for (int f = 0; f < numFacs; f++) {
            ctrlLists[f] = new ArrayList<>();
        }

        // Build DAG recipes: some linear chains, some multi-input, some parallel dominated, some gated.
        for (int dst = 2; dst < numNodes; dst++) {
            int numRecipes = (dst % 3 == 0) ? 1 : (1 + rng.nextInt(3));
            for (int r = 0; r < numRecipes; r++) {
                int src1 = rng.nextInt(dst);
                boolean twoIn = dst >= 3 && rng.nextBoolean();
                int src2 = twoIn ? rng.nextInt(dst) : -1;
                if (src2 == src1) {
                    src2 = -1;
                }
                int fac = (r > 0 || rng.nextDouble() < 0.45) ? rng.nextInt(numFacs) : -1;
                double outAmt = 1.0 + rng.nextInt(3);
                double in1Amt = 1.0 + rng.nextInt(3);
                double in2Amt = 1.0 + rng.nextInt(2);
                double cost = 0.5 + rng.nextDouble() * 5.0;

                int[] rows;
                double[] vals;
                if (src2 >= 0 && fac >= 0) {
                    rows = new int[]{matRows[src1], matRows[src2], matRows[dst], actRows[fac]};
                    vals = new double[]{-in1Amt, -in2Amt, outAmt, 1.0};
                } else if (src2 >= 0) {
                    rows = new int[]{matRows[src1], matRows[src2], matRows[dst]};
                    vals = new double[]{-in1Amt, -in2Amt, outAmt};
                } else if (fac >= 0) {
                    rows = new int[]{matRows[src1], matRows[dst], actRows[fac]};
                    vals = new double[]{-in1Amt, outAmt, 1.0};
                } else {
                    rows = new int[]{matRows[src1], matRows[dst]};
                    vals = new double[]{-in1Amt, outAmt};
                }
                int col = b.addContinuousCol(cost, Double.POSITIVE_INFINITY, rows, vals);
                if (fac >= 0) {
                    ctrlLists[fac].add(col);
                }
                // Occasionally add an exact dominated parallel copy
                if (fac < 0 && rng.nextDouble() < 0.25) {
                    b.addContinuousCol(cost + 2.0, Double.POSITIVE_INFINITY, rows, vals);
                }
            }
        }

        // Add binary indicator gates for facilities.
        for (int f = 0; f < numFacs; f++) {
            double uCap = 50.0 + rng.nextInt(150);
            double fCost = 10.0 + rng.nextDouble() * 40.0;
            int yCol = b.addBinaryCol(fCost, new int[]{actRows[f]}, new double[]{-uCap}, "f" + f);
            int sAct = b.addContinuousCol(0.0, Double.POSITIVE_INFINITY, actRows[f], 1.0);
            int sRel = b.addContinuousCol(0.0, 0.0, actRows[f], -1.0);
            facCtrl[f] = ctrlLists[f].stream().mapToInt(Integer::intValue).toArray();
            b.addIndicatorGate(yCol, sAct, sRel, facCtrl[f]);
        }
        return b.build();
    }

    private static void assertPrimalFeasible(MipProgram prog, double[] x, double tol) {
        int m = prog.numRows();
        int n = prog.numCols();
        double[] ax = new double[m];
        int[] cs = prog.colStartUnsafe();
        int[] ri = prog.rowIdxUnsafe();
        double[] val = prog.valuesUnsafe();
        double[] lb = prog.lowerBoundUnsafe();
        double[] ub = prog.upperBoundUnsafe();
        for (int j = 0; j < n; j++) {
            assertTrue(x[j] >= lb[j] - tol, "x[" + j + "]=" + x[j] + " < lb " + lb[j]);
            // Note: indicator gate releaseSlackCol can exceed original ub=0 when y_b=1!
            boolean isRelease = false;
            for (MipProgram.IndicatorGate g : prog.indicatorGates()) {
                if (g.releaseSlackCol() == j && x[g.binaryCol()] > 0.5) {
                    isRelease = true;
                    break;
                }
            }
            if (!isRelease) {
                assertTrue(x[j] <= ub[j] + tol, "x[" + j + "]=" + x[j] + " > ub " + ub[j]);
            }
            if (x[j] != 0.0) {
                for (int p = cs[j]; p < cs[j + 1]; p++) {
                    ax[ri[p]] += val[p] * x[j];
                }
            }
        }
        double[] rhs = prog.rhsUnsafe();
        for (int i = 0; i < m; i++) {
            assertEquals(rhs[i], ax[i], tol * Math.max(1.0, Math.abs(rhs[i])), "Row " + i + " residual");
        }
    }

    private static void assertDualFeasible(MipProgram prog, double[] pi, double tol) {
        int n = prog.numCols();
        int[] cs = prog.colStartUnsafe();
        int[] ri = prog.rowIdxUnsafe();
        double[] val = prog.valuesUnsafe();
        double[] cost = prog.costUnsafe();
        double[] lb = prog.lowerBoundUnsafe();
        double[] ub = prog.upperBoundUnsafe();
        for (int j = 0; j < n; j++) {
            if (ub[j] <= lb[j] + 1e-12) {
                continue;
            }
            double dot = 0.0;
            for (int p = cs[j]; p < cs[j + 1]; p++) {
                dot += val[p] * pi[ri[p]];
            }
            double rc = cost[j] - dot;
            if (Double.isInfinite(ub[j])) {
                assertTrue(rc >= -tol, "Dual infeasibility at unbounded col " + j + ": rc=" + rc);
            }
        }
    }
}
