package dev.vfyjxf.cirrus.api.content.ui;

import java.util.Objects;

/**
 * Declarative layout sizing and placement contract for a rendered content entry.
 *
 * @param zone            which layout region hosts the entry
 * @param preferredWidth  preferred cell or entry width in logical pixels
 * @param preferredHeight preferred cell or entry height in logical pixels
 * @param minWidth        minimum width in logical pixels
 * @param minHeight       minimum height in logical pixels
 * @param innerPadding    inset padding between cell frame and content visual
 * @param allowGridMerge  whether entries with identical group and cell size can share a grid section
 */
public record LayoutSpec(
    PlacementZone zone,
    int preferredWidth,
    int preferredHeight,
    int minWidth,
    int minHeight,
    int innerPadding,
    boolean allowGridMerge
) {

    public static final int defaultSlotSize = 18;
    public static final int defaultSlotInnerPadding = 1;

    private static final LayoutSpec standardSlotSpec = new LayoutSpec(
        PlacementZone.primaryGrid,
        defaultSlotSize,
        defaultSlotSize,
        defaultSlotSize,
        defaultSlotSize,
        defaultSlotInnerPadding,
        true
    );

    public LayoutSpec {
        zone = Objects.requireNonNull(zone, "zone");
        preferredWidth = Math.max(1, preferredWidth);
        preferredHeight = Math.max(1, preferredHeight);
        minWidth = Math.max(1, Math.min(minWidth, preferredWidth));
        minHeight = Math.max(1, Math.min(minHeight, preferredHeight));
        innerPadding = Math.max(0, innerPadding);
    }

    public static LayoutSpec standardSlot() {
        return standardSlotSpec;
    }

    public static LayoutSpec gridCell(int width, int height) {
        return gridCell(width, height, defaultSlotInnerPadding, true);
    }

    public static LayoutSpec gridCell(int width, int height, int innerPadding, boolean allowGridMerge) {
        return new LayoutSpec(PlacementZone.primaryGrid, width, height, width, height, innerPadding, allowGridMerge);
    }

    public static LayoutSpec auxiliaryStrip(int minWidth, int preferredHeight) {
        return new LayoutSpec(PlacementZone.auxiliaryStrip, minWidth, preferredHeight, minWidth, preferredHeight, 0, false);
    }

    public static LayoutSpec inlineBadge(int minWidth, int preferredHeight) {
        return new LayoutSpec(PlacementZone.inlineBadge, minWidth, preferredHeight, minWidth, preferredHeight, 0, false);
    }

    public int innerWidth() {
        return Math.max(1, preferredWidth - innerPadding * 2);
    }

    public int innerHeight() {
        return Math.max(1, preferredHeight - innerPadding * 2);
    }
}
