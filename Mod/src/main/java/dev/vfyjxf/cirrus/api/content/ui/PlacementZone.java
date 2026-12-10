package dev.vfyjxf.cirrus.api.content.ui;

/**
 * Declares which layout region a content entry participates in.
 */
public enum PlacementZone {
    /**
     * Participates in the main input/output section grids with its declared cell dimensions.
     */
    primaryGrid,
    /**
     * Participates in the secondary horizontal strip (e.g. energy, time, heat, mana, pressure).
     */
    auxiliaryStrip,
    /**
     * Compact inline badge/pill presentation.
     */
    inlineBadge
}
