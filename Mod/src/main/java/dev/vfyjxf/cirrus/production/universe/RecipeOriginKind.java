package dev.vfyjxf.cirrus.production.universe;

/**
 * Lossless structural origin classification assigned at extraction time before any algebraic
 * compression or thermodynamic analysis.
 */
public enum RecipeOriginKind {
    /** Standard crafting/processing recipe with >= 1 consumed input and >= 1 output. */
    standard,
    /** Explicit zero-consumption generator ({@code consumedInputs.isEmpty() && channelRequirements.isEmpty()}). */
    zeroInputGenerator,
    /**
     * Generator with zero consumed inputs but >= 1 non-consumed channel/catalyst slot
     * (e.g. JEI draining/fluid-extraction entries storing filled containers in catalyst slots).
     */
    catalystOnlyGenerator,
    /** Suspicious JEI display / informational page (non-craftable). */
    displayOnly,
    /** Contains at least one runtime-predicate slot with zero statically resolved candidates. */
    unsatisfiedPredicate,
    /** Broken recipe with zero positive outputs. */
    emptyOutput
}
