package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.WarmStartBasis;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Frozen solver state captured after an early-handoff preview or full Phase B solve, enabling
 * sub-25ms interactive hot-resume via basis lifting and in-place Dual Simplex bound/cost patching.
 */
public final class SolverCheckpoint {

    private final ProductionQuery query;
    private final ProductionBeliefSnapshot belief;
    private final boolean earlyHandoff;
    private final Object builtProgram;
    private final Object rmpSpace;
    private final @Nullable WarmStartBasis lastBasis;
    private final List<BlockerDecision> blockerDecisions;
    private final double @Nullable [] lastPrimal;
    private final double @Nullable [] lastDual;

    SolverCheckpoint(
        ProductionQuery query,
        ProductionBeliefSnapshot belief,
        boolean earlyHandoff,
        Object builtProgram,
        Object rmpSpace,
        @Nullable WarmStartBasis lastBasis,
        List<BlockerDecision> blockerDecisions,
        double @Nullable [] lastPrimal,
        double @Nullable [] lastDual
    ) {
        this.query = Objects.requireNonNull(query, "query");
        this.belief = Objects.requireNonNull(belief, "belief");
        this.earlyHandoff = earlyHandoff;
        this.builtProgram = Objects.requireNonNull(builtProgram, "builtProgram");
        this.rmpSpace = Objects.requireNonNull(rmpSpace, "rmpSpace");
        this.lastBasis = lastBasis;
        this.blockerDecisions = List.copyOf(Objects.requireNonNull(blockerDecisions, "blockerDecisions"));
        this.lastPrimal = lastPrimal != null ? lastPrimal.clone() : null;
        this.lastDual = lastDual != null ? lastDual.clone() : null;
    }

    public ProductionQuery query() {
        return query;
    }

    public ProductionBeliefSnapshot belief() {
        return belief;
    }

    public boolean isEarlyHandoff() {
        return earlyHandoff;
    }

    public List<BlockerDecision> blockerDecisions() {
        return blockerDecisions;
    }

    Object builtProgramInternal() {
        return builtProgram;
    }

    Object rmpSpaceInternal() {
        return rmpSpace;
    }

    @Nullable
    WarmStartBasis lastBasis() {
        return lastBasis;
    }

    double @Nullable [] lastPrimalCopy() {
        return lastPrimal != null ? lastPrimal.clone() : null;
    }

    double @Nullable [] lastDualCopy() {
        return lastDual != null ? lastDual.clone() : null;
    }
}
