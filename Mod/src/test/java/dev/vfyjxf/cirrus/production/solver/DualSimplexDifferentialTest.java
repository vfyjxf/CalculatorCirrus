package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolveResult;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolverScratch;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SparseLpProblem;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Differential correctness test verifying Bounded Dual Simplex + Bound-Flipping Ratio Test (BFRT)
 * and cross-subproblem Ruiz scaling reuse against Primal Simplex across bound tightenings, RHS
 * perturbations, multi-bound flips, and infeasible branches.
 */
final class DualSimplexDifferentialTest {

    @Test
    void dualSimplexBfrtMatchesPrimalAcrossBoundedPerturbations() {
        // Problem with multiple bounded supply tiers (triggers multi-flip BFRT when demand rises
        // or cheap supply tier is tightened/banned!).
        // Row 0: x0 + x1 + x2 + x3 + x4 - s = rhs
        // 0 <= x0 <= 2 (cost 1), 0 <= x1 <= 3 (cost 2), 0 <= x2 <= 4 (cost 3),
        // 0 <= x3 <= 5 (cost 5), 0 <= x4 <= +Inf (cost 10), s >= 0 (cost 0.1).
        int[] colStart = {0, 1, 2, 3, 4, 5, 6};
        int[] rowIdx = {0, 0, 0, 0, 0, 0};
        double[] values = {1.0, 1.0, 1.0, 1.0, 1.0, -1.0};
        double[] cost = {1.0, 2.0, 3.0, 5.0, 10.0, 0.1};
        double[] ub0 = {2.0, 3.0, 4.0, 5.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};

        SolverScratch scratch = new SolverScratch();
        SparseLpProblem baseLp = new SparseLpProblem(1, 6, colStart, rowIdx, values, new double[]{1.0}, cost, ub0);
        SolveResult baseRes = RevisedSimplexSolver.solve(baseLp, null, null, scratch);
        assertEquals(Status.optimal, baseRes.status());
        WarmStartBasis basis = baseRes.basis();
        assertNotNull(basis);

        // Increase RHS from 1.0 -> 12.0 (forces BFRT to flip x0=2, x1=3, x2=4 and enter x3=3 in 1 dual pivot!).
        SparseLpProblem highRhs = new SparseLpProblem(1, 6, colStart, rowIdx, values, new double[]{12.0}, cost, ub0);
        SolveResult dualRes = RevisedSimplexSolver.solve(highRhs, basis, null, scratch);
        SolveResult primalRes = RevisedSimplexSolver.solvePrimalOnly(highRhs, basis, null, new SolverScratch());
        assertEquals(Status.optimal, dualRes.status());
        assertEquals(Status.optimal, primalRes.status());
        assertEquals(primalRes.objective(), dualRes.objective(), 1e-6);
        assertEquals(35.0, dualRes.objective(), 1e-6); // 2*1 + 3*2 + 4*3 + 3*5 = 35
        assertTrue(dualRes.pivots() <= 2, "Expected BFRT to resolve multi-bound jump in <=2 pivots, got " + dualRes.pivots());

        // Ban x0 and x1 (set ub = 0) while warm-starting from highRhs basis!
        double[] ubBanned = {0.0, 0.0, 4.0, 5.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        SparseLpProblem bannedLp = new SparseLpProblem(1, 6, colStart, rowIdx, values, new double[]{12.0}, cost, ubBanned);
        SolveResult dualBan = RevisedSimplexSolver.solve(bannedLp, dualRes.basis(), null, scratch);
        SolveResult primalBan = RevisedSimplexSolver.solvePrimalOnly(bannedLp, dualRes.basis(), null, new SolverScratch());
        assertEquals(Status.optimal, dualBan.status());
        assertEquals(primalBan.objective(), dualBan.objective(), 1e-6);
        assertEquals(67.0, dualBan.objective(), 1e-6); // 4*3 + 5*5 + 3*10 = 67

        // Make problem infeasible by capping x4 at 1.0 (max supply = 4 + 5 + 1 = 10 < 12).
        double[] ubInfeas = {0.0, 0.0, 4.0, 5.0, 1.0, Double.POSITIVE_INFINITY};
        SparseLpProblem infeasLp = new SparseLpProblem(1, 6, colStart, rowIdx, values, new double[]{12.0}, cost, ubInfeas);
        SolveResult dualInf = RevisedSimplexSolver.solve(infeasLp, dualBan.basis(), null, scratch);
        SolveResult primalInf = RevisedSimplexSolver.solvePrimalOnly(infeasLp, dualBan.basis(), null, new SolverScratch());
        assertEquals(Status.infeasible, primalInf.status());
        assertEquals(Status.infeasible, dualInf.status());
    }

    @Test
    void randomizedMultiRowBoundAndRhsUpdatesMatchPrimal() {
        Random rng = new Random(991177L);
        SolverScratch sharedScratch = new SolverScratch();
        for (int trial = 0; trial < 20; trial++) {
            int m = 6 + (trial % 5);
            int nProd = m * 3;
            int n = nProd + m; // + m surplus slacks
            int[] colStart = new int[n + 1];
            int[] rowIdx = new int[nProd * 2 + m];
            double[] values = new double[nProd * 2 + m];
            double[] cost = new double[n];
            double[] ub = new double[n];
            int cursor = 0;

            for (int j = 0; j < nProd; j++) {
                colStart[j] = cursor;
                int dst = j % m;
                if (dst == 0 || rng.nextDouble() < 0.35) {
                    rowIdx[cursor] = dst;
                    values[cursor] = 1.0 + rng.nextInt(3);
                    cursor++;
                } else {
                    int src = rng.nextInt(dst);
                    rowIdx[cursor] = src;
                    values[cursor] = -(1.0 + rng.nextInt(2));
                    cursor++;
                    rowIdx[cursor] = dst;
                    values[cursor] = 1.0 + rng.nextInt(3);
                    cursor++;
                }
                cost[j] = 1.0 + rng.nextDouble() * 10.0;
                ub[j] = rng.nextDouble() < 0.6 ? (2.0 + rng.nextInt(15)) : Double.POSITIVE_INFINITY;
            }
            for (int i = 0; i < m; i++) {
                int col = nProd + i;
                colStart[col] = cursor;
                rowIdx[cursor] = i;
                values[cursor] = -1.0;
                cursor++;
                cost[col] = 0.05;
                ub[col] = Double.POSITIVE_INFINITY;
            }
            colStart[n] = cursor;
            int[] trimmedRows = Arrays.copyOf(rowIdx, cursor);
            double[] trimmedVals = Arrays.copyOf(values, cursor);

            double[] rhs = new double[m];
            rhs[m - 1] = 4.0 + rng.nextInt(6);
            SparseLpProblem base = new SparseLpProblem(m, n, colStart, trimmedRows, trimmedVals, rhs, cost, ub);
            SolveResult r0 = RevisedSimplexSolver.solve(base, null, null, sharedScratch);
            if (r0.status() != Status.optimal || r0.basis() == null) {
                continue;
            }

            // Apply 5 successive bound tightenings & RHS shifts reusing the shared scratch & warm basis.
            WarmStartBasis curBasis = r0.basis();
            double[] curUb = ub.clone();
            double[] curRhs = rhs.clone();
            for (int step = 0; step < 5; step++) {
                if (step % 2 == 0) {
                    // Pick an active basic non-slack column and clamp its upper bound to 0 or half.
                    int targetCol = -1;
                    for (int j = 0; j < nProd; j++) {
                        if (r0.primal()[j] > 1e-5 && curUb[j] > 0.0) {
                            targetCol = j;
                            break;
                        }
                    }
                    if (targetCol >= 0) {
                        curUb[targetCol] = step == 0 ? 0.0 : Math.max(0.0, r0.primal()[targetCol] * 0.5);
                    }
                } else {
                    curRhs[m - 1] += 2.0 + rng.nextInt(5);
                }

                SparseLpProblem nextLp = new SparseLpProblem(
                    m, n, colStart, trimmedRows, trimmedVals, curRhs.clone(), cost, curUb.clone()
                );
                SolveResult dualRes = RevisedSimplexSolver.solve(nextLp, curBasis, null, sharedScratch);
                SolveResult primalRes = RevisedSimplexSolver.solvePrimalOnly(nextLp, curBasis, null, new SolverScratch());
                assertEquals(primalRes.status(), dualRes.status(), "Status mismatch trial=" + trial + " step=" + step);
                if (primalRes.status() == Status.optimal) {
                    assertEquals(primalRes.objective(), dualRes.objective(), 1e-4, "Obj mismatch trial=" + trial + " step=" + step);
                    if (dualRes.basis() != null) {
                        curBasis = dualRes.basis();
                    }
                } else {
                    break;
                }
            }
        }
    }
}
