package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure mathematical tests for {@link RevisedSimplexSolver} (two-phase sparse upper-bounded simplex,
 * Beale degeneracy anti-cycling, positive zero-consumption ray detection, and warm-start basis reuse).
 */
class RevisedSimplexSolverTest {

    @Test
    void bealeDegenerateCyclingLpTerminatesCleanlyAtOptimum() {
        int[] colStart = {0, 2, 4, 7, 9, 10, 11, 12};
        int[] rowIdx = {0, 1, 0, 1, 0, 1, 2, 0, 1, 0, 1, 2};
        double[] values = {0.25, 0.5, -8.0, -12.0, -1.0, -0.5, 1.0, 9.0, 3.0, 1.0, 1.0, 1.0};
        double[] rhs = {0.0, 0.0, 1.0};
        double[] cost = {-0.75, 20.0, -0.5, 6.0, 0.0, 0.0, 0.0};
        double[] ub = {
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY
        };

        RevisedSimplexSolver.SparseLpProblem lp = new RevisedSimplexSolver.SparseLpProblem(
            3,
            7,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            ub
        );
        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(lp, null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        assertEquals(-1.25, res.objective(), 1e-6);
        assertEquals(1.0, res.primal()[0], 1e-6);
        assertEquals(1.0, res.primal()[2], 1e-6);

        // Warm-start solve with slightly perturbed cost converges cleanly using the cached basis.
        double[] cost2 = {-0.80, 20.0, -0.5, 6.0, 0.0, 0.0, 0.0};
        RevisedSimplexSolver.SparseLpProblem lp2 = new RevisedSimplexSolver.SparseLpProblem(
            3,
            7,
            colStart,
            rowIdx,
            values,
            rhs,
            cost2,
            ub
        );
        assertNotNull(res.basis());
        RevisedSimplexSolver.SolveResult warmRes = RevisedSimplexSolver.solve(lp2, res.basis(), null);
        assertEquals(RevisedSimplexSolver.Status.optimal, warmRes.status());
        assertEquals(-1.30, warmRes.objective(), 1e-6);
    }

    @Test
    void perpetualMotionRayDetectedWhileFreeBaseLoopRemainsLegal() {
        // True zero-consumption dupe loop: r0: A -> 2B, r1: B -> A
        int[] dupeStart = {0, 2, 4};
        int[] dupeRows = {0, 1, 0, 1};
        double[] dupeVals = {-1.0, 2.0, 1.0, -1.0};
        RevisedSimplexSolver.RayResult dupeRes = RevisedSimplexSolver.detectPositiveZeroConsumptionRay(
            2,
            2,
            dupeStart,
            dupeRows,
            dupeVals,
            null
        );
        assertTrue(dupeRes.found(), "True zero-consumption dupe loop must be detected");
        assertTrue(dupeRes.totalPositiveNet() > 0.5);
        assertTrue(dupeRes.recipeWeights()[0] > 0.0 && dupeRes.recipeWeights()[1] > 0.0);

        // Legal base-consuming loop: r0: A + water -> B + steam, r1: B -> A
        int[] legalStart = {0, 4, 6};
        int[] legalRows = {0, 1, 2, 3, 0, 1};
        double[] legalVals = {-1.0, 1.0, -1.0, 1.0, 1.0, -1.0};
        RevisedSimplexSolver.RayResult legalRes = RevisedSimplexSolver.detectPositiveZeroConsumptionRay(
            4,
            2,
            legalStart,
            legalRows,
            legalVals,
            null
        );
        assertFalse(legalRes.found(), "Legal base-consuming cycle must NOT be falsely flagged as dupe loop");
    }

    @Test
    void upperBoundedBoxAndInfeasibilityAreHandledExactly() {
        // min 1*x0 + 5*x1 s.t. x0 + x1 = 10, 0 <= x0 <= 4, 0 <= x1 <= 10 -> x0=4, x1=6, obj=34.
        int[] colStart = {0, 1, 2};
        int[] rowIdx = {0, 0};
        double[] values = {1.0, 1.0};
        double[] rhs = {10.0};
        double[] cost = {1.0, 5.0};
        double[] ub = {4.0, 10.0};

        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(
            new RevisedSimplexSolver.SparseLpProblem(1, 2, colStart, rowIdx, values, rhs, cost, ub),
            null,
            null
        );
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        assertEquals(4.0, res.primal()[0], 1e-6);
        assertEquals(6.0, res.primal()[1], 1e-6);
        assertEquals(34.0, res.objective(), 1e-6);

        // Infeasible box: x0 + x1 = 20 with ub = [4, 10]
        RevisedSimplexSolver.SolveResult inf = RevisedSimplexSolver.solve(
            new RevisedSimplexSolver.SparseLpProblem(1, 2, colStart, rowIdx, values, new double[]{20.0}, cost, ub),
            null,
            null
        );
        assertEquals(RevisedSimplexSolver.Status.infeasible, inf.status());
    }
}
