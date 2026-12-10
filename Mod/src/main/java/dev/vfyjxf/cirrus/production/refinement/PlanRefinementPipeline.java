package dev.vfyjxf.cirrus.production.refinement;

import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPass.RefinementContext;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;

import java.util.List;
import java.util.Objects;

/**
 * Ordered post-solve refinement pipeline executed after {@link dev.vfyjxf.cirrus.production.solver.PlanMaterializer}.
 */
public final class PlanRefinementPipeline {

    private static final PlanRefinementPipeline defaultInstance = new PlanRefinementPipeline(
        List.of(new PolymorphicDomainRefiner())
    );

    private final List<PlanRefinementPass> passes;

    public PlanRefinementPipeline(List<PlanRefinementPass> passes) {
        Objects.requireNonNull(passes, "passes");
        this.passes = List.copyOf(passes);
    }

    public static PlanRefinementPipeline defaultPipeline() {
        return defaultInstance;
    }

    public List<PlanRefinementPass> passes() {
        return passes;
    }

    public MaterializedProductionPlan refine(RefinementContext context, MaterializedProductionPlan plan) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(plan, "plan");
        if (!plan.isFeasible()) {
            return plan;
        }
        MaterializedProductionPlan current = plan;
        for (PlanRefinementPass pass : passes) {
            current = pass.refine(context, current);
        }
        return current;
    }
}
