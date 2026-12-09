package dev.vfyjxf.cirrus.ui.execution.layout;

import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.launcher.CirrusEdgeDockOverlay;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenOccupancySnapshot;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenRegionSensor;
import dev.vfyjxf.cloudlib.api.ui.inworld.space.OccupancyBitmap;
import dev.vfyjxf.cloudlib.api.ui.overlay.OverlayContext;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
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
    private static final int contiguousRowGap = 16;
    private static final int contiguousRowGapVanillaPx = 14;
    private static final float topChromeMaxHeightFraction = 0.40f;
    private static final int bottomChromeAnchorMax = 48;
    private static final float bottomChromeMinYFraction = 0.60f;
    private static final int minimumVisibleHeight = 160;
    //endregion

    private ExecutionOverlayLayout() {}

    //region bounds

    public static Rect2i panelBounds(OverlayContext context) {
        return panelBounds(context.screen(), context.width(), context.height(), UiScaleScope.current());
    }

    public static Rect2i panelBounds(@Nullable Screen screen, int screenWidth, int screenHeight) {
        return panelBounds(screen, screenWidth, screenHeight, UiScaleScope.current());
    }

    public static Rect2i panelBounds(
        @Nullable Screen screen,
        int screenWidth,
        int screenHeight,
        @Nullable UiViewportScale scale
    ) {
        boolean compactInsets = usesCompactInsets(screen);
        int stripLimit = leftStripLimit(screen, screenWidth, compactInsets, scale);
        int preferredWidth = MainPanel.preferredPanelWidth(preferredWidth(screen, screenWidth, compactInsets, scale));
        int leftInset = compactInsets ? jeiLeftInset : panelLeftInset;
        int rightInset = compactInsets ? jeiRightGap : panelRightInset;
        int boundedStrip = Math.max(0, Math.min(screenWidth, stripLimit));
        int availableWidth = Math.max(0, boundedStrip - leftInset - rightInset);
        int clampedMinWidth = Math.max(0, Math.min(MainPanel.minPanelWidth, availableWidth));
        int clampedMaxWidth = Math.max(clampedMinWidth, Math.min(MainPanel.maxPanelWidth, availableWidth));
        int width = Math.min(availableWidth, clamp(preferredWidth, clampedMinWidth, clampedMaxWidth));
        if (width <= 0 && availableWidth > 0) {
            width = availableWidth;
        }
        int x = clamp(leftInset, 0, Math.max(0, screenWidth - width));
        List<Rect2i> obstacles = collectScreenObstacles(screen, scale, x, width, screenHeight);
        return panelBoundsForStrip(
            screenWidth,
            screenHeight,
            stripLimit,
            compactInsets,
            preferredWidth,
            MainPanel.minPanelWidth,
            MainPanel.maxPanelWidth,
            obstacles
        );
    }

    public static Rect2i panelBounds(
        @Nullable Screen screen,
        int screenWidth,
        int screenHeight,
        List<Rect2i> logicalObstacles
    ) {
        boolean compactInsets = usesCompactInsets(screen);
        int stripLimit = leftStripLimit(screen, screenWidth, compactInsets, UiScaleScope.current());
        int preferredWidth = MainPanel.preferredPanelWidth(preferredWidth(screen, screenWidth, compactInsets, UiScaleScope.current()));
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

        List<Rect2i> inColumn = new ArrayList<>();
        for (Rect2i obstacle : logicalObstacles) {
            if (obstacle == null || obstacle.getWidth() <= 0 || obstacle.getHeight() <= 0) {
                continue;
            }
            int obsLeft = obstacle.getX();
            int obsRight = obsLeft + obstacle.getWidth();
            if (obsRight <= colLeft || obsLeft >= colRight) {
                continue;
            }
            inColumn.add(obstacle);
        }
        if (inColumn.isEmpty()) {
            return new VerticalClearance(baseTopInset, baseBottomInset);
        }

        // Contiguously chain top-edge chrome downward (handles 1, 2, 3+ rows of FTB sidebar icons
        // even when rows are separate rects whose lower rows start below topChromeAnchorMax).
        inColumn.sort(Comparator.comparingInt(Rect2i::getY));
        int topInset = baseTopInset;
        int topHorizon = topChromeAnchorMax;
        for (Rect2i obstacle : inColumn) {
            int obsTop = obstacle.getY();
            int obsBottom = obsTop + obstacle.getHeight();
            if (obsTop <= topHorizon && obsBottom <= maxTopBottom) {
                topInset = Math.max(topInset, obsBottom + stencilVerticalGap);
                topHorizon = Math.max(topHorizon, obsBottom + contiguousRowGap);
            }
        }

        // Contiguously chain bottom-edge chrome upward (JEI bottom buttons, mod buttons, Cirrus dock).
        inColumn.sort(Comparator.comparingInt((Rect2i r) -> r.getY() + r.getHeight()).reversed());
        int bottomInset = baseBottomInset;
        int bottomHorizon = screenHeight - bottomChromeAnchorMax;
        for (Rect2i obstacle : inColumn) {
            int obsTop = obstacle.getY();
            int obsBottom = obsTop + obstacle.getHeight();
            if (obsBottom >= bottomHorizon && obsTop >= minBottomTop) {
                int neededBottom = Math.max(0, screenHeight - obsTop) + stencilVerticalGap;
                bottomInset = Math.max(bottomInset, neededBottom);
                bottomHorizon = Math.min(bottomHorizon, obsTop - contiguousRowGap);
            }
        }
        return new VerticalClearance(topInset, bottomInset);
    }

    /**
     * Scans an exact {@link OccupancyBitmap} directly inside the left column {@code [panelX, panelX + panelWidth)}
     * to extract top and bottom chrome band rectangles, bypassing global {@code maxRects} merging so
     * unrelated right-side UI changes (such as JEI search box focus/filtering) can never alter left-strip clearance.
     */
    public static List<Rect2i> extractColumnChromeFromBitmap(
        OccupancyBitmap bitmap,
        int panelX,
        int panelWidth,
        @Nullable UiViewportScale scale
    ) {
        if (panelWidth <= 0) {
            return List.of();
        }
        int cellSize = bitmap.cellSize();
        int cols = bitmap.cellsWide();
        int rows = bitmap.cellsHigh();
        if (cols <= 0 || rows <= 0) {
            return List.of();
        }

        int vanillaX0 = scale != null && !scale.isIdentity()
                ? (int) Math.floor(scale.toMcGuiX(panelX))
                : panelX;
        int vanillaX1 = scale != null && !scale.isIdentity()
                ? (int) Math.ceil(scale.toMcGuiX(panelX + panelWidth))
                : panelX + panelWidth;
        int cx0 = Math.max(0, (vanillaX0 - 2) / cellSize);
        int cx1 = Math.min(cols - 1, Math.max(cx0, (vanillaX1 + 2 + cellSize - 1) / cellSize - 1));

        boolean[] rowOccupied = new boolean[rows];
        for (int cy = 0; cy < rows; cy++) {
            for (int cx = cx0; cx <= cx1; cx++) {
                if (bitmap.isCellOccupied(cx, cy)) {
                    rowOccupied[cy] = true;
                    break;
                }
            }
        }

        int vanillaHeight = rows * cellSize;
        int maxTopRow = Math.min(rows - 1, Math.max(0, (int) Math.ceil(vanillaHeight * topChromeMaxHeightFraction / cellSize)));
        int minBottomRow = Math.max(0, Math.min(rows - 1, (int) Math.floor(vanillaHeight * bottomChromeMinYFraction / cellSize)));

        List<Rect2i> out = new ArrayList<>(2);

        // Top contiguous scan
        int topStartRow = -1;
        int topEndRow = -1;
        int emptyGapPx = 0;
        for (int cy = 0; cy <= maxTopRow; cy++) {
            if (rowOccupied[cy]) {
                if (topStartRow < 0) {
                    topStartRow = cy;
                }
                topEndRow = cy;
                emptyGapPx = 0;
            } else if (topStartRow >= 0) {
                emptyGapPx += cellSize;
                if (emptyGapPx > contiguousRowGapVanillaPx) {
                    break;
                }
            } else if ((cy + 1) * cellSize > topChromeAnchorMax) {
                break;
            }
        }
        if (topStartRow >= 0) {
            int y0 = topStartRow * cellSize;
            int y1 = (topEndRow + 1) * cellSize;
            out.add(toLogicalColumnBand(panelX, panelWidth, y0, y1, scale));
        }

        // Bottom contiguous scan
        int bottomStartRow = -1;
        int bottomEndRow = -1;
        emptyGapPx = 0;
        for (int cy = rows - 1; cy >= minBottomRow; cy--) {
            if (rowOccupied[cy]) {
                if (bottomEndRow < 0) {
                    bottomEndRow = cy;
                }
                bottomStartRow = cy;
                emptyGapPx = 0;
            } else if (bottomEndRow >= 0) {
                emptyGapPx += cellSize;
                if (emptyGapPx > contiguousRowGapVanillaPx) {
                    break;
                }
            } else if ((rows - cy) * cellSize > bottomChromeAnchorMax) {
                break;
            }
        }
        if (bottomStartRow >= 0) {
            int y0 = bottomStartRow * cellSize;
            int y1 = (bottomEndRow + 1) * cellSize;
            out.add(toLogicalColumnBand(panelX, panelWidth, y0, y1, scale));
        }

        return out;
    }

    private static Rect2i toLogicalColumnBand(
        int panelX,
        int panelWidth,
        int vanillaY0,
        int vanillaY1,
        @Nullable UiViewportScale scale
    ) {
        if (scale == null || scale.isIdentity()) {
            return new Rect2i(panelX, vanillaY0, panelWidth, Math.max(1, vanillaY1 - vanillaY0));
        }
        int ly0 = (int) Math.floor(scale.toLogicalY(vanillaY0));
        int ly1 = (int) Math.ceil(scale.toLogicalY(vanillaY1));
        return new Rect2i(panelX, ly0, panelWidth, Math.max(1, ly1 - ly0));
    }

    /**
     * Collects left-column obstacles from the raw stencil {@link OccupancyBitmap} (bypassing global
     * {@code maxRects} merging), visible {@link AbstractWidget} children (such as FTB Library's
     * {@code SidebarGroupGuiButton}), and {@link CirrusEdgeDockOverlay}'s own bounds, all in logical {@code uiDp}.
     */
    public static List<Rect2i> collectScreenObstacles(@Nullable Screen screen, @Nullable UiViewportScale scale) {
        int logicalW = scale != null ? scale.logicalWidth() : (screen != null ? screen.width : 0);
        int logicalH = scale != null ? scale.logicalHeight() : (screen != null ? screen.height : 0);
        boolean compact = usesCompactInsets(screen);
        int stripLimit = leftStripLimit(screen, logicalW, compact, scale);
        int leftInset = compact ? jeiLeftInset : panelLeftInset;
        int rightInset = compact ? jeiRightGap : panelRightInset;
        int width = Math.max(0, Math.min(logicalW, stripLimit) - leftInset - rightInset);
        return collectScreenObstacles(screen, scale, leftInset, width, logicalH);
    }

    private static List<Rect2i> collectScreenObstacles(
        @Nullable Screen screen,
        @Nullable UiViewportScale scale,
        int panelX,
        int panelWidth,
        int logicalScreenHeight
    ) {
        if (screen == null || panelWidth <= 0) {
            return List.of();
        }
        List<Rect2i> obstacles = new ArrayList<>();

        // 1) Direct column scan on the raw stencil OccupancyBitmap (immune to right-side JEI changes)
        ScreenOccupancySnapshot snapshot = ScreenRegionSensor.instance().latest(screen).orElse(null);
        if (snapshot != null && snapshot.hasStencilData()) {
            obstacles.addAll(extractColumnChromeFromBitmap(snapshot.bitmap(), panelX, panelWidth, scale));
        }

        // 2) Visible vanilla Screen widgets (e.g. FTB Library's SidebarGroupGuiButton) as exact frame-0 guard
        for (GuiEventListener listener : screen.children()) {
            if (!(listener instanceof AbstractWidget widget) || !widget.visible) {
                continue;
            }
            int vw = widget.getWidth();
            int vh = widget.getHeight();
            if (vw <= 0 || vh <= 0) {
                continue;
            }
            int lx0 = scale != null && !scale.isIdentity() ? (int) Math.floor(scale.toLogicalX(widget.getX())) : widget.getX();
            int ly0 = scale != null && !scale.isIdentity() ? (int) Math.floor(scale.toLogicalY(widget.getY())) : widget.getY();
            int lx1 = scale != null && !scale.isIdentity()
                    ? (int) Math.ceil(scale.toLogicalX(widget.getX() + vw))
                    : widget.getX() + vw;
            int ly1 = scale != null && !scale.isIdentity()
                    ? (int) Math.ceil(scale.toLogicalY(widget.getY() + vh))
                    : widget.getY() + vh;
            if (lx1 > panelX - 2 && lx0 < panelX + panelWidth + 2 && ly1 > 0 && ly0 < logicalScreenHeight) {
                obstacles.add(new Rect2i(lx0, ly0, Math.max(1, lx1 - lx0), Math.max(1, ly1 - ly0)));
            }
        }

        // 3) Cirrus's own bottom dock (renders unrecorded to avoid self-occlusion)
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
        return leftStripLimit(screen, screenWidth, compactInsets, UiScaleScope.current());
    }

    static int leftStripLimit(
        @Nullable Screen screen,
        int screenWidth,
        boolean compactInsets,
        @Nullable UiViewportScale active
    ) {
        if (screen instanceof AbstractContainerScreen<?> containerScreen) {
            int rawGuiLeft = containerScreen.getGuiLeft();
            if (rawGuiLeft > 0) {
                int guiLeft = active != null ? active.toLogicalXInt(rawGuiLeft) : rawGuiLeft;
                return Math.min(screenWidth, guiLeft);
            }
        }
        return screenWidth;
    }

    static int preferredWidth(@Nullable Screen screen, int screenWidth, boolean compactInsets) {
        return preferredWidth(screen, screenWidth, compactInsets, UiScaleScope.current());
    }

    static int preferredWidth(
        @Nullable Screen screen,
        int screenWidth,
        boolean compactInsets,
        @Nullable UiViewportScale active
    ) {
        int stripLimit = leftStripLimit(screen, screenWidth, compactInsets, active);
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
