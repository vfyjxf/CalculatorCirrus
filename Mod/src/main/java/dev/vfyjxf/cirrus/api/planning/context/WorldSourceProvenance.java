package dev.vfyjxf.cirrus.api.planning.context;

/**
 * Semantic provenance of a world-obtainable resource or in-world facility declared by a
 * {@link dev.vfyjxf.cirrus.api.planning.spi.WorldKnowledgeProvider} or inferred topologically
 * by the planning world view.
 */
public enum WorldSourceProvenance {

    /**
     * Common naturally occurring worldgen ores, plants, surface blocks, or bulk fluids
     * (e.g. water, lava, sky stone, certus quartz, fluorite).
     */
    naturalResource(2.0),

    /**
     * Exploration / structure / meteorite loot that has no normal crafting tree or is only
     * self-cloning once found (e.g. AE2 inscriber presses, vanilla smithing templates).
     */
    worldLoot(80.0),

    /**
     * Combat or mob-farm drops whose real effort depends on whether the player has built a
     * mob farm (moderate-high default cost; never astronomical).
     */
    mobDrop(250.0),

    /**
     * Multiblock, ritual altar, or in-world block transformation assembled directly in the
     * world without a standard crafting-table item recipe (e.g. spirit fire, budding quartz,
     * Hephaestus Forge, dragon forge).
     */
    inWorldMultiblock(300.0),

    /**
     * Gameplay loop with large hidden real-time / breeding / maturation effort absent from
     * JEI stoichiometry (e.g. bee breeding, long crystal growth); surfaced for human review.
     */
    hiddenTimeSetup(600.0),

    /**
     * Pure-topologically inferred fallback for resources whose only remaining recipes are
     * self-cloning or permanently unbootstrappable without an explicit mod integration.
     */
    inferredWorldFallback(350.0);

    private final double defaultUnitCost;

    WorldSourceProvenance(double defaultUnitCost) {
        this.defaultUnitCost = defaultUnitCost;
    }

    public double defaultUnitCost() {
        return defaultUnitCost;
    }
}
