package dev.vfyjxf.cirrus.ui.execution.layout;

import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.launcher.CirrusEdgeDockOverlay;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenOccupancySnapshot;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenRegionSensor;
import dev.vfyjxf.cloudlib.api.ui.overlay.OverlayContext;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public final class ExecutionOverlayLayout {
    //region constants

    private static final int panelLeftInset = 2;
    private static final int panelRightInset = 2;
    private static final int panelTopInset = 2;
    private static final int panelBottomInset = 2;
    // Mirrors JEI BookmarkOverlay: BORDER_MARGIN=6, BUTTON_SIZE=20, plus 8dp clearance above JEI's bottom buttons.
    public static final int jeiLeftInset = 6;
    public static final int jeiRightGap = 6;
    public static final int jeiTopInset = 6;
    public static final int jeiBottomButtonVanillaHeight = 26;
    public static final int jeiBottomClearanceGap = 8;
    public static final int jeiBottomInset = jeiBottomButtonVanillaHeight + jeiBottomClearanceGap;
    public static final int stencilVerticalGap = 4;
    private static final int topChromeAnchorMax = 28;
    private static final float topChromeMaxHeightFraction = 0.35f;
    private static final int bottomChromeAnchorMax = 48;
    private static final float bottomChromeMinYFraction = 0.65f;
    private static final int minimumVisibleHeight = 160;
    //endregion

    private ExecutionOverlayLayout() {}

    //region bounds

    public static Rect2i panelBounds(OverlayContext context) {
        return panelBounds(context.screen(), context.width(), context.height());
    }

    public static Rect2i panelBounds(@Nullable Screen screen, int screenWidth, int screenHeight) {
        List<Rect2i> obstacles = collectScreenObstacles(screen, UiScaleScope.current());
        return panelBounds(screen, screenWidth, screenHeight, obstacles);
    }

    public static Rect2i panelBounds(
        @Nullable Screen screen,
        int screenWidth,
        int screenHeight,
        List<Rect2i> logicalObstacles
    ) {
        boolean compactInsets = usesCompactInsets(screen);
        int stripLimit = leftStripLimit(screen, screenWidth, compactInsets);
        int preferredWidth = MainPanel.preferredPanelWidth(preferredWidth(screen, screenWidth, compactInsets));
        return panelBoundsForStrip(
            screenWidth,
            screenHeight,
            stripLimit,
            compactInsets,
            preferredWidth,
            MainPanel.minPanelWidth,
            MainPanel.maxPanelWidth,
            logicalObstacles
        );
    }

    public static Rect2i panelBounds(
        int screenWidth,
        int screenHeight,
        boolean compactInsets,
        int preferredWidth,
        int minWidth,
        int maxWidth
    ) {
        return panelBoundsForStrip(
            screenWidth,
            screenHeight,
            screenWidth,
            compactInsets,
            preferredWidth,
            minWidth,
            maxWidth,
            List.of()
        );
    }

    public static Rect2i panelBoundsForStrip(
        int screenWidth,
        int screenHeight,
        int stripLimitWidth,
        boolean compactInsets,
        int preferredWidth,
        int minWidth,
        int maxWidth
    ) {
        return panelBoundsForStrip(
            screenWidth,
            screenHeight,
            stripLimitWidth,
            compactInsets,
            preferredWidth,
            minWidth,
            maxWidth,
            List.of()
        );
    }

    /**
     * Computes panel bounds inside the left strip while clearing top-anchored chrome (such as FTB
     * Library sidebar buttons) and bottom-anchored buttons (such as JEI bottom buttons and the
     * Cirrus edge dock) detected via stencil sensing.
     */
    public static Rect2i panelBoundsForStrip(
        int screenWidth,
        int screenHeight,
        int stripLimitWidth,
        boolean compactInsets,
        int preferredWidth,
        int minWidth,
        int maxWidth,
        List<Rect2i> logicalObstacles
    ) {
        int leftInset = compactInsets ? jeiLeftInset : panelLeftInset;
        int rightInset = compactInsets ? jeiRightGap : panelRightInset;
        int topInset = compactInsets ? jeiTopInset : panelTopInset;
        int bottomInset = compactInsets ? resolvedJeiBottomInset(UiScaleScope.current()) : panelBottomInset;

        int boundedStrip = Math.max(0, Math.min(screenWidth, stripLimitWidth));
        int availableWidth = Math.max(0, boundedStrip - leftInset - rightInset);
        int clampedMinWidth = Math.max(0, Math.min(minWidth, availableWidth));
        int clampedMaxWidth = Math.max(clampedMinWidth, Math.min(maxWidth, availableWidth));
        int resolvedWidth = clamp(preferredWidth, clampedMinWidth, clampedMaxWidth);

        int width = Math.min(availableWidth, resolvedWidth);
        if (width <= 0 && availableWidth > 0) {
            width = availableWidth;
        }

        int x = clamp(leftInset, 0, Math.max(0, screenWidth - width));
        if (logicalObstacles != null && !logicalObstacles.isEmpty() && width > 0 && screenHeight > 0) {
            VerticalClearance clearance = resolveVerticalClearance(
                screenHeight,
                x,
                width,
                topInset,
                bottomInset,
                logicalObstacles
            );
            topInset = clearance.topInset();
            bottomInset = clearance.bottomInset();
        }

        int reservedBottomInset = bottomInset;
        int maxHeightAfterTopInset = Math.max(0, screenHeight - topInset);
        if (maxHeightAfterTopInset <= minimumVisibleHeight) {
            reservedBottomInset = Math.min(bottomInset, Math.max(0, maxHeightAfterTopInset - 80));
        } else {
            reservedBottomInset = Math.min(bottomInset, Math.max(0, maxHeightAfterTopInset - minimumVisibleHeight));
        }

        int height = Math.max(0, screenHeight - topInset - reservedBottomInset);
        if (height <= 0 && screenHeight > 0) {
            topInset = Math.min(topInset, Math.max(0, screenHeight - minimumVisibleHeight));
            height = Math.max(0, screenHeight - topInset);
        }

        int y = clamp(topInset, 0, Math.max(0, screenHeight - height));
        return new Rect2i(x, y, width, height);
    }

    public record VerticalClearance(int topInset, int bottomInset) {}

    /**
     * Resolves top and bottom vertical clearances for a panel column {@code [panelX, panelX + panelWidth)}
     * from logical-space screen obstacles. Only top-edge chrome (e.g. FTB Library buttons) pushes the
     * top down, and only bottom-edge chrome (e.g. JEI/mod bottom buttons and the Cirrus dock) pushes
     * the bottom up; middle-band content is ignored to avoid collapsing the panel.
     */
    public static VerticalClearance resolveVerticalClearance(
        int screenHeight,
        int panelX,
        int panelWidth,
        int baseTopInset,
        int baseBottomInset,
        List<Rect2i> logicalObstacles
    ) {
        if (screenHeight <= 0 || panelWidth <= 0 || logicalObstacles.isEmpty()) {
            return new VerticalClearance(baseTopInset, baseBottomInset);
        }
        int colLeft = panelX - 2;
        int colRight = panelX + panelWidth + 2;
        int maxTopBottom = Math.round(screenHeight * topChromeMaxHeightFraction);
        int minBottomTop = Math.round(screenHeight * bottomChromeMinYFraction);

        int topInset = baseTopInset;
        int bottomInset = baseBottomInset;

        for (Rect2i obstacle : logicalObstacles) {
            if (obstacle == null || obstacle.getWidth() <= 0 || obstacle.getHeight() <= 0) {
                continue;
            }
            int obsLeft = obstacle.getX();
            int obsRight = obsLeft + obstacle.getWidth();
            if (obsRight <= colLeft || obsLeft >= colRight) {
                continue;
            }
            int obsTop = obstacle.getY();
            int obsBottom = obsTop + obstacle.getHeight();

            if (obsTop <= topChromeAnchorMax && obsBottom <= maxTopBottom) {
                topInset = Math.max(topInset, obsBottom + stencilVerticalGap);
            } else if (obsBottom >= screenHeight - bottomChromeAnchorMax && obsTop >= minBottomTop) {
                int neededBottom = Math.max(0, screenHeight - obsTop) + stencilVerticalGap;
                bottomInset = Math.max(bottomInset, neededBottom);
            }
        }
        return new VerticalClearance(topInset, bottomInset);
    }

    /**
     * Collects stencil-detected screen obstacles together with {@link CirrusEdgeDockOverlay}'s own
     * bounds (since the dock renders unrecorded to avoid self-occlusion), all in logical {@code uiDp}.
     */
    public static List<Rect2i> collectScreenObstacles(@Nullable Screen screen, @Nullable UiViewportScale scale) {
        if (screen == null) {
            return List.of();
        }
        List<Rect2i> obstacles = new ArrayList<>();
        ScreenOccupancySnapshot snapshot = ScreenRegionSensor.instance().latest(screen).orElse(null);
        if (snapshot != null && snapshot.hasStencilData() && !snapshot.isEmpty()) {
            obstacles.addAll(scale != null ? snapshot.rect2isInScale(scale) : snapshot.rect2is());
        }
        Rect2i dock = CirrusEdgeDockOverlay.currentDockBounds(screen, scale);
        if (dock != null) {
            obstacles.add(dock);
        }
        return obstacles;
    }

    /**
     * Returns the JEI exclusion area covering the occupied left bookmark content strip above the bottom button bar.
     */
    public static int resolvedJeiBottomInset(@Nullable UiViewportScale active) {
        if (active == null || active.isIdentity()) {
            return jeiBottomInset;
        }
        int vanillaButtonsLogical = (int) Math.ceil(jeiBottomButtonVanillaHeight / (double) active.renderScale());
        return Math.max(jeiBottomInset, vanillaButtonsLogical + jeiBottomClearanceGap);
    }

    public static Rect2i jeiExclusionBounds(@Nullable Screen screen, Rect2i panelBounds) {
        if (panelBounds.getWidth() <= 0 || panelBounds.getHeight() <= 0) {
            return panelBounds;
        }
        int exclusionRight = panelBounds.getX() + panelBounds.getWidth() + jeiRightGap;
        if (screen instanceof AbstractContainerScreen<?> containerScreen && containerScreen.getGuiLeft() > 0) {
            UiViewportScale active = UiScaleScope.current();
            int logicalGuiLeft = active != null
                    ? active.toLogicalXInt(containerScreen.getGuiLeft())
                    : containerScreen.getGuiLeft();
            exclusionRight = Math.max(exclusionRight, logicalGuiLeft);
        }
        int exclusionBottom = panelBounds.getY() + panelBounds.getHeight();
        return new Rect2i(0, 0, exclusionRight, exclusionBottom);
    }
    //endregion

    //region screen heuristics

    static boolean usesCompactInsets(@Nullable Screen screen) {
        return usesCompactInsets(screen == null ? null : screen.getClass());
    }

    static boolean usesCompactInsets(@Nullable Class<? extends Screen> screenClass) {
        if (screenClass == null) {
            return false;
        }
        if ("mezz.jei.gui.recipes.RecipesGui".equals(screenClass.getName())) {
            return true;
        }
        return AbstractContainerScreen.class.isAssignableFrom(screenClass);
    }

    static int leftStripLimit(@Nullable Screen screen, int screenWidth, boolean compactInsets) {
        if (screen instanceof AbstractContainerScreen<?> containerScreen) {
            int rawGuiLeft = containerScreen.getGuiLeft();
            if (rawGuiLeft > 0) {
                UiViewportScale active = UiScaleScope.current();
                int guiLeft = active != null ? active.toLogicalXInt(rawGuiLeft) : rawGuiLeft;
                return Math.min(screenWidth, guiLeft);
            }
        }
        return screenWidth;
    }

    static int preferredWidth(@Nullable Screen screen, int screenWidth, boolean compactInsets) {
        int stripLimit = leftStripLimit(screen, screenWidth, compactInsets);
        int leftInset = compactInsets ? jeiLeftInset : panelLeftInset;
        int rightInset = compactInsets ? jeiRightGap : panelRightInset;
        return Math.max(0, stripLimit - leftInset - rightInset);
    }
    //endregion

    //region internal

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }
    //endregion
}
