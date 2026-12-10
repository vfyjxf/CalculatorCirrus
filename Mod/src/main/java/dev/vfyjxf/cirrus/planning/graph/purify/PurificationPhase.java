package dev.vfyjxf.cirrus.planning.graph.purify;

/**
 * Execution phases for {@link GraphPurificationPass} instances inside {@link RecipeGraphPurifier}.
 */
public enum PurificationPhase {
    /** Canonicalize individual recipe semantics (conserved self-loops, seeded replication). */
    normalize,
    /** Detect and quarantine broken, exploit, display, and exotic transmutation recipes. */
    quarantine,
    /** Decompose dense reversible cycles (packing trees, variant/recolor cliques). */
    decompose,
    /** Classify byproducts, mass-sinks, back-edges, terminal leaves, machine hygiene, base candidates, and merge branches. */
    classify
}
