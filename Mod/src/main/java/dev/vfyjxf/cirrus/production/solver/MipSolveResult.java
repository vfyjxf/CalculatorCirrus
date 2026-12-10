package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Result of solving a {@link MipProgram} through a {@link SolverBackend}.
 */
public record MipSolveResult(
    Status status,
    double objective,
    double[] primal,
    double[] dual,
    @Nullable WarmStartBasis basis,
    int lpSolves,
    int totalPivots,
    int irlpRounds,
    int branchNodesExplored,
    int fractionalBinaryCount,
    long elapsedMicros,
    String backendId,
    String detail
) {
    public enum Status {
        optimal,
        feasibleHeuristic,
        infeasible,
        unbounded,
        budgetExceeded,
        numericalError
    }

    public MipSolveResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(primal, "primal");
        Objects.requireNonNull(dual, "dual");
        Objects.requireNonNull(backendId, "backendId");
        Objects.requireNonNull(detail, "detail");
        primal = primal.clone();
        dual = dual.clone();
    }

    public boolean isFeasible() {
        return status == Status.optimal || status == Status.feasibleHeuristic;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public double[] primalUnsafe() {
        return primal;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public double[] dualUnsafe() {
        return dual;
    }
}
