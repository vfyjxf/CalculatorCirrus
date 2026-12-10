package dev.vfyjxf.cirrus.production.refinement;

import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;

import java.util.Objects;

/**
 * Composable post-solve refinement pass operating on a conservation-verified
 * {@link MaterializedProductionPlan}.
 */
public interface PlanRefinementPass {

    record RefinementContext(
        AnalyzedProductionModel model,
        BeliefReachabilityIndex reachability,
        ProductionQuery query
    ) {
        public RefinementContext {
            Objects.requireNonNull(model, "model");
            Objects.requireNonNull(reachability, "reachability");
            Objects.requireNonNull(query, "query");
        }
    }

    String passId();

    MaterializedProductionPlan refine(RefinementContext context, MaterializedProductionPlan plan);
}
