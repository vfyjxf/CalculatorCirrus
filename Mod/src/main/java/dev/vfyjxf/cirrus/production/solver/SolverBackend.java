package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import org.jspecify.annotations.Nullable;

/**
 * Pluggable MIP/LP solver backend SPI.
 *
 * <p>Decouples the unified production model from the underlying optimization engine so pure-Java
 * ({@link PureJavaMipBackend}) can be benchmarked directly on real modpacks and optionally paired
 * with an external native backend (e.g. HiGHS) later without changing a single line of model code.
 */
public interface SolverBackend {

    String backendId();

    /**
     * Solves only the continuous LP relaxation (ignoring binary integrality constraints).
     */
    MipSolveResult solveLpRelaxation(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        @Nullable WorkBudget budget
    );

    /**
     * Solves the mixed-integer linear program (binary integrality enforced on
     * {@link MipProgram#binaryVarColsUnsafe()}).
     */
    MipSolveResult solveMip(
        MipProgram program,
        @Nullable WarmStartBasis warmStart,
        int maxReweightRounds,
        int maxBranchNodes,
        @Nullable WorkBudget budget
    );
}
