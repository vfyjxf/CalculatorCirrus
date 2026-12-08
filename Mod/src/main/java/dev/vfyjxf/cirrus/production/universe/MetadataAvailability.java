package dev.vfyjxf.cirrus.production.universe;

/**
 * Declares which optional physical metadata channels were actually present when a
 * {@link RecipeUniverse} was extracted (live Minecraft runtime vs offline trace dump),
 * so downstream solvers and analytics never silently treat missing values (e.g. {@code durationTicks == 0})
 * as literal physical zeros.
 */
public record MetadataAvailability(
    boolean hasDurations,
    boolean hasEnergy,
    boolean hasChances,
    boolean hasExplicitContainerReturns,
    boolean hasWorldTruth,
    boolean hasMonteCarloEvidence
) {

    public MetadataAvailability(
        boolean hasDurations,
        boolean hasEnergy,
        boolean hasChances,
        boolean hasExplicitContainerReturns,
        boolean hasWorldTruth
    ) {
        this(hasDurations, hasEnergy, hasChances, hasExplicitContainerReturns, hasWorldTruth, false);
    }

    public static final MetadataAvailability offlineTraceDefaults = new MetadataAvailability(
        false,
        false,
        false,
        false,
        false,
        false
    );

    public static final MetadataAvailability fullRuntime = new MetadataAvailability(
        true,
        true,
        true,
        true,
        true,
        false
    );
}
