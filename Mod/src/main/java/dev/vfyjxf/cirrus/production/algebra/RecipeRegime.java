package dev.vfyjxf.cirrus.production.algebra;

/**
 * Non-destructive mathematical regime tag assigned to every {@link QuotientGraph.QuotientRecipe}.
 *
 * <p>No recipe is silently deleted; instead, every recipe receives an explicit, inspectable regime
 * controlling its default eligibility and analytics visibility.
 */
public enum RecipeRegime {
    /** Standard near-conserved crafting/processing recipe active in the default core model. */
    core,
    /** Explicit zero-input or catalyst-only generator (e.g. void generator, fluid draining). */
    generator,
    /**
     * Strictly value-destroying irreversible breakdown / salvage / composting recipe
     * ({@code V_out < 0.40 * V_in} with an independent non-salvage producer for every output),
     * eligible only for consuming surplus existing stock.
     */
    stockOnlySalvage,
    /**
     * Conservation-violating edge on the exact minimum-weight feedback cut of a zero-external-input
     * amplifying cycle (proved by Per-SCC Farkas bounded-flow dual LP). Disabled by default,
     * inspectable in analytics, and toggleable by the player.
     */
    thermodynamicAnomaly,
    /**
     * Recipe belonging to an auto-detected high-compression hidden-infrastructure shortcut system
     * or mod-namespace cut (e.g. bees, essence farming, transmutation, void/laser mining).
     */
    wormholeInfrastructure,
    /** Non-craftable display/info page, empty output, or unsatisfied runtime predicate recipe. */
    excludedNonCraftable
}
