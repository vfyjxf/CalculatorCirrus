package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * A single composable, package-level static purification pass executed inside
 * {@link RecipeGraphPurifier}. Passes must have zero player-state dependency and
 * zero hardcoded mod/item wordlists.
 */
public interface GraphPurificationPass {

    Namespace id();

    PurificationPhase phase();

    int defaultOrder();

    PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config);
}
