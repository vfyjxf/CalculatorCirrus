package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Measures and paints custom square OreUI floating rich-content tooltips directly onto {@link SceneCanvas} with full word-wrapping and zero truncation.
 */
public final class OreUiRichTooltipRenderer {

    public static final int minWidth = 158;
    public static final int maxWidth = 316;
    public static final int padX = 8;
    public static final int headerPadY = 6;
    public static final int bodyPadY = 5;
    public static final int blockGap = 4;
    public static final int lineHeight = 11;
    public static final int meterHeight = 19;
    public static final int pillsHeight = 14;
    public static final int pillRowGap = 3;
    public static final int flowSlotSize = 18;
    public static final int gridCellSize = 18;
    public static final int gridOuterPad = 3;
    public static final int gridInnerPad = 1;
    public static final int gridScrollbarGap = 2;
    public static final int gridScrollbarWidth = 6;
    public static final int listRowHeight = 16;
    public static final int recipeRowHeight = 20;
    public static final int recipeScrollRowHeight = 24;
    public static final int recipeHorizontalBarHeight = 4;
    public static final int recipeBoxPadX = 4;
    public static final int recipeSlotDim = 16;
    public static final int recipeSlotPitch = 17;
    public static final int footerPadY = 4;
    public static final int cursorOffset = 12;
    public static final int viewportMargin = 6;
    public static final int pinnedFramePad = 2;

    private OreUiRichTooltipRenderer() {}

    public record Placement(int x, int y, int width, int height) {

        public boolean contains(double px, double py) {
            return px >= x && px < x + width && py >= y && py < y + height;
        }
    }

    public record GridGeometry(
        Rect frameRect,
        Rect gridRect,
        @Nullable Rect scrollbarRect,
        int columns,
        int visibleRows,
        int totalRows,
        int maxRowOffset,
        int cellSize,
        int itemCount
    ) {

        public int maxScrollPx() {
            return Math.max(0, maxRowOffset) * Math.max(1, cellSize);
        }

        public int itemIndexAt(double px, double py, int scrollRow) {
            return itemIndexAtPx(px, py, Math.max(0, Math.min(maxRowOffset, scrollRow)) * (float) cellSize);
        }

        public int itemIndexAtPx(double px, double py, float scrollOffsetPx) {
            if (columns <= 0 || visibleRows <= 0 || cellSize <= 0 || !gridRect.contains(px, py)) {
                return -1;
            }
            int col = (int) Math.floor((px - gridRect.x()) / cellSize);
            float clampedPx = Math.max(0f, Math.min(maxScrollPx(), scrollOffsetPx));
            int row = (int) Math.floor((py - gridRect.y() + clampedPx) / cellSize);
            if (col < 0 || col >= columns || row < 0 || row >= totalRows) {
                return -1;
            }
            int index = row * columns + col;
            return index >= 0 && index < itemCount ? index : -1;
        }

        public boolean isOverScrollbar(double px, double py) {
            Rect sb = scrollbarRect;
            return sb != null && sb.contains(px, py);
        }

        public float scrollPxForPointerY(double py) {
            Rect sb = scrollbarRect;
            int maxPx = maxScrollPx();
            if (sb == null || maxPx <= 0) {
                return 0f;
            }
            int innerTop = sb.y() + 1;
            int innerH = Math.max(1, sb.height() - 2);
            int thumbH = Math.max(12, Math.round(innerH * (visibleRows / (float) Math.max(1, totalRows))));
            int travel = Math.max(1, innerH - thumbH);
            double ratio = Math.max(0.0, Math.min(1.0, (py - innerTop - thumbH * 0.5) / travel));
            return (float) (ratio * maxPx);
        }

        public int scrollRowForPointerY(double py) {
            if (maxRowOffset <= 0 || cellSize <= 0) {
                return 0;
            }
            return Math.max(0, Math.min(maxRowOffset, Math.round(scrollPxForPointerY(py) / cellSize)));
        }
    }

    public record GridRenderState(float scrollOffsetPx, int hoveredIndex, boolean scrollbarHovered, boolean scrollbarDragging) {

        public static final GridRenderState passive = new GridRenderState(0f, -1, false, false);
    }

    public record RecipeStripGeometry(
        int rowIndex,
        boolean output,
        Rect stripRect,
        @Nullable Rect scrollbarRect,
        int contentWidth,
        int maxScrollPx,
        int itemCount
    ) {

        public boolean isScrollable() {
            return maxScrollPx > 0;
        }

        public boolean containsHitArea(double px, double py) {
            return stripRect.contains(px, py) || (scrollbarRect != null && scrollbarRect.contains(px, py));
        }

        public boolean isOverScrollbar(double px, double py) {
            Rect sb = scrollbarRect;
            return sb != null && sb.contains(px, py);
        }

        public float scrollPxForPointerX(double px) {
            Rect sb = scrollbarRect;
            if (sb == null || maxScrollPx <= 0) {
                return 0f;
            }
            int innerLeft = sb.x() + 1;
            int innerW = Math.max(1, sb.width() - 2);
            int thumbW = Math.min(
                innerW,
                Math.max(Math.min(innerW, 12), Math.round(innerW * (stripRect.width() / (float) Math.max(1, contentWidth))))
            );
            int travel = Math.max(1, innerW - thumbW);
            double ratio = Math.max(0.0, Math.min(1.0, (px - innerLeft - thumbW * 0.5) / travel));
            return (float) (ratio * maxScrollPx);
        }

        public int badgeIndexAtPx(double px, double py, float scrollOffsetPx) {
            if (itemCount <= 0 || !stripRect.contains(px, py)) {
                return -1;
            }
            float clamped = Math.max(0f, Math.min(maxScrollPx, scrollOffsetPx));
            double relX = px - stripRect.x() + clamped;
            if (relX < 0.0) {
                return -1;
            }
            int idx = (int) Math.floor(relX / recipeSlotPitch);
            double offsetInPitch = relX - idx * recipeSlotPitch;
            if (idx < 0 || idx >= itemCount || offsetInPitch >= recipeSlotDim) {
                return -1;
            }
            return idx;
        }
    }

    public record RecipeMachineHit(int rowIndex, Rect rect) {}

    public record RecipeBadgeHit(int rowIndex, boolean output, int badgeIndex) {}

    public record RecipeFlowGeometry(
        Rect frameRect,
        Rect viewportRect,
        @Nullable Rect verticalScrollbarRect,
        int visibleRows,
        int totalRows,
        int rowHeight,
        int maxScrollYPx,
        int inputsColW,
        int outputsColW,
        boolean anyHorizontalScroll,
        List<RecipeStripGeometry> visibleStrips,
        List<RecipeMachineHit> visibleMachines
    ) {

        public RecipeFlowGeometry {
            visibleStrips = visibleStrips == null ? List.of() : List.copyOf(visibleStrips);
            visibleMachines = visibleMachines == null ? List.of() : List.copyOf(visibleMachines);
        }

        public boolean isVerticallyScrollable() {
            return maxScrollYPx > 0;
        }

        public boolean isOverVerticalScrollbar(double px, double py) {
            Rect sb = verticalScrollbarRect;
            return sb != null && sb.contains(px, py);
        }

        public float scrollYPxForPointerY(double py) {
            Rect sb = verticalScrollbarRect;
            if (sb == null || maxScrollYPx <= 0) {
                return 0f;
            }
            int innerTop = sb.y() + 1;
            int innerH = Math.max(1, sb.height() - 2);
            int thumbH = Math.min(
                innerH,
                Math.max(Math.min(innerH, 12), Math.round(innerH * (visibleRows / (float) Math.max(1, totalRows))))
            );
            int travel = Math.max(1, innerH - thumbH);
            double ratio = Math.max(0.0, Math.min(1.0, (py - innerTop - thumbH * 0.5) / travel));
            return (float) (ratio * maxScrollYPx);
        }

        public @Nullable RecipeStripGeometry scrollableStripAt(double px, double py) {
            for (RecipeStripGeometry strip : visibleStrips) {
                if (strip.isScrollable() && strip.containsHitArea(px, py)) {
                    return strip;
                }
            }
            return null;
        }

        public @Nullable RecipeStripGeometry horizontalScrollbarAt(double px, double py) {
            for (RecipeStripGeometry strip : visibleStrips) {
                if (strip.isOverScrollbar(px, py)) {
                    return strip;
                }
            }
            return null;
        }

        public @Nullable RecipeBadgeHit badgeAtPx(
            double px,
            double py,
            Map<Integer, Float> inputScrollX,
            Map<Integer, Float> outputScrollX
        ) {
            for (RecipeStripGeometry strip : visibleStrips) {
                if (!strip.stripRect().contains(px, py)) {
                    continue;
                }
                Map<Integer, Float> scrollMap = strip.output() ? outputScrollX : inputScrollX;
                float scrollX = scrollMap == null ? 0f : scrollMap.getOrDefault(strip.rowIndex(), 0f);
                int idx = strip.badgeIndexAtPx(px, py, scrollX);
                if (idx >= 0) {
                    return new RecipeBadgeHit(strip.rowIndex(), strip.output(), idx);
                }
            }
            return null;
        }

        public int machineRowAt(double px, double py) {
            for (RecipeMachineHit hit : visibleMachines) {
                if (hit.rect().contains(px, py)) {
                    return hit.rowIndex();
                }
            }
            return -1;
        }
    }

    public record RecipeFlowRenderState(
        float scrollYOffsetPx,
        Map<Integer, Float> inputScrollXByRow,
        Map<Integer, Float> outputScrollXByRow,
        @Nullable RecipeBadgeHit hoveredBadge,
        int hoveredMachineRow,
        boolean vScrollbarHovered,
        boolean vScrollbarDragging,
        int hoveredHScrollRow,
        boolean hoveredHScrollOutput,
        boolean hScrollbarDragging
    ) {

        public RecipeFlowRenderState {
            inputScrollXByRow = inputScrollXByRow == null ? Map.of() : inputScrollXByRow;
            outputScrollXByRow = outputScrollXByRow == null ? Map.of() : outputScrollXByRow;
        }

        public static final RecipeFlowRenderState passive = new RecipeFlowRenderState(
            0f,
            Map.of(),
            Map.of(),
            null,
            -1,
            false,
            false,
            -1,
            false,
            false
        );

        public float scrollXFor(int rowIndex, boolean output) {
            Map<Integer, Float> map = output ? outputScrollXByRow : inputScrollXByRow;
            return map.getOrDefault(rowIndex, 0f);
        }
    }

    public record RenderResult(
        Placement placement,
        @Nullable GridGeometry interactiveGrid,
        @Nullable RecipeFlowGeometry interactiveRecipeFlow
    ) {

        public RenderResult(Placement placement, @Nullable GridGeometry interactiveGrid) {
            this(placement, interactiveGrid, null);
        }
    }

    public record Measured(
        int width,
        int height,
        int headerHeight,
        List<Integer> blockHeights,
        boolean hasFooter,
        int footerHeight
    ) {}

    public static Placement position(
        int anchorX,
        int anchorY,
        int tipWidth,
        int tipHeight,
        int viewWidth,
        int viewHeight
    ) {
        int x = anchorX + cursorOffset;
        int y = anchorY + cursorOffset;
        if (x + tipWidth > viewWidth - viewportMargin) {
            x = anchorX - tipWidth - cursorOffset;
        }
        if (y + tipHeight > viewHeight - viewportMargin) {
            y = anchorY - tipHeight - cursorOffset;
        }
        x = Math.max(viewportMargin, Math.min(Math.max(viewportMargin, viewWidth - tipWidth - viewportMargin), x));
        y = Math.max(viewportMargin, Math.min(Math.max(viewportMargin, viewHeight - tipHeight - viewportMargin), y));
        return new Placement(x, y, tipWidth, tipHeight);
    }

    public static Measured measure(OreUiRichTooltip tooltip, @Nullable Font font) {
        return measure(tooltip, font, maxWidth);
    }

    public static Measured measure(OreUiRichTooltip tooltip, @Nullable Font font, int maxBoxWidth) {
        int effectiveMaxBox = Math.max(minWidth, Math.min(maxWidth, maxBoxWidth));
        int maxContentW = Math.max(80, effectiveMaxBox - padX * 2);

        boolean hasIcon = tooltip.iconStack() != null || tooltip.iconTexture() != null;
        boolean hasSubtitle = tooltip.subtitle() != null && !tooltip.subtitle().getString().isEmpty();
        int iconReserve = hasIcon ? 24 : 0;
        int badgeReserve = tooltip.badge() != null && !tooltip.badge().getString().isEmpty()
                ? textWidth(font, tooltip.badge()) + 16
                : 0;

        int contentWidth = minWidth - padX * 2;
        int titleLineW = iconReserve + textWidth(font, tooltip.title()) + badgeReserve;
        int subtitleLineW = hasSubtitle ? iconReserve + textWidth(font, tooltip.subtitle()) : 0;
        contentWidth = Math.max(contentWidth, Math.min(maxContentW, Math.max(titleLineW, subtitleLineW)));

        for (OreUiRichTooltip.Block block : tooltip.blocks()) {
            int wanted = switch (block) {
                case OreUiRichTooltip.Block.Divider ignored -> 0;
                case OreUiRichTooltip.Block.TextLine line -> textWidth(font, line.text());
                case OreUiRichTooltip.Block.KeyValue kv -> textWidth(font, kv.key()) + textWidth(font, kv.value()) + 16;
                case OreUiRichTooltip.Block.MetricPills pills -> {
                    int rowW = 0;
                    for (int i = 0; i < pills.pills().size(); i++) {
                        if (i > 0) {
                            rowW += 4;
                        }
                        rowW += textWidth(font, pills.pills().get(i).label()) + 10;
                    }
                    yield rowW;
                }
                case OreUiRichTooltip.Block.Meter meter ->
                    textWidth(font, meter.label()) + textWidth(font, meter.readout()) + 16;
                case OreUiRichTooltip.Block.ItemFlow flow -> measureFlowGrid(flow, maxContentW).width() + 8;
                case OreUiRichTooltip.Block.ItemList list -> {
                    int visible = Math.min(list.maxVisible(), list.entries().size());
                    int maxRow = 0;
                    for (int i = 0; i < visible; i++) {
                        OreUiRichTooltip.ItemEntry entry = list.entries().get(i);
                        int rowW = 18
                                + textWidth(font, entry.name())
                                + (entry.trailing() == null ? 0 : textWidth(font, entry.trailing()) + 12);
                        maxRow = Math.max(maxRow, rowW);
                    }
                    yield maxRow;
                }
                case OreUiRichTooltip.Block.RecipeFlowRows rows -> measureRecipeFlowRows(rows, font, maxContentW).totalWidth();
                case OreUiRichTooltip.Block.ItemGrid grid -> {
                    GridMetrics gm = measureItemGrid(grid, maxContentW);
                    int headingW = grid.heading() == null ? 0 : textWidth(font, grid.heading());
                    yield Math.max(gm.frameWidth(), headingW);
                }
                case OreUiRichTooltip.Block.FooterHint footer -> textWidth(font, footer.hint());
            };
            contentWidth = Math.max(contentWidth, Math.min(maxContentW, wanted));
        }

        int finalWidth = Math.min(effectiveMaxBox, Math.max(minWidth, contentWidth + padX * 2));
        int innerContentW = Math.max(80, finalWidth - padX * 2);

        int titleAvail = Math.max(40, innerContentW - iconReserve - badgeReserve);
        int titleLines = wrapCount(font, tooltip.title(), titleAvail);
        int subAvail = Math.max(40, innerContentW - iconReserve);
        int subLines = hasSubtitle ? wrapCount(font, tooltip.subtitle(), subAvail) : 0;
        int headerTextH = titleLines * lineHeight + (subLines > 0 ? 1 + subLines * 10 : 0);
        int headerH = Math.max(hasIcon || hasSubtitle ? 30 : 21, headerTextH + 8);

        List<Integer> heights = new ArrayList<>(tooltip.blocks().size());
        int bodyH = 0;
        boolean hasFooter = false;
        int footerH = 0;
        int nonFooterCount = 0;

        for (OreUiRichTooltip.Block block : tooltip.blocks()) {
            int bh = switch (block) {
                case OreUiRichTooltip.Block.Divider ignored -> 5;
                case OreUiRichTooltip.Block.TextLine line ->
                    Math.max(1, wrapCount(font, line.text(), innerContentW)) * lineHeight;
                case OreUiRichTooltip.Block.KeyValue kv -> {
                    int keyW = textWidth(font, kv.key());
                    int valW = textWidth(font, kv.value());
                    if (keyW + valW + 10 <= innerContentW) {
                        yield lineHeight;
                    }
                    int valLines = wrapCount(font, kv.value(), Math.max(40, innerContentW - 8));
                    yield lineHeight + valLines * 10;
                }
                case OreUiRichTooltip.Block.MetricPills pills -> measurePillRowsHeight(pills, font, innerContentW);
                case OreUiRichTooltip.Block.Meter ignored -> meterHeight;
                case OreUiRichTooltip.Block.ItemFlow flow -> {
                    OreUiRecipeGrid.Layout grid = measureFlowGrid(flow, innerContentW);
                    yield (flow.label() != null && !flow.label().getString().isEmpty() ? 11 : 0) + grid.height() + 6;
                }
                case OreUiRichTooltip.Block.ItemList list -> {
                    int visible = Math.min(list.maxVisible(), list.entries().size());
                    boolean overflow = list.entries().size() > visible;
                    int headingH = list.heading() != null && !list.heading().getString().isEmpty() ? 11 : 0;
                    yield headingH + visible * listRowHeight + (overflow ? 10 : 0);
                }
                case OreUiRichTooltip.Block.RecipeFlowRows rows -> {
                    RecipeRowsMetrics rm = measureRecipeFlowRows(rows, font, innerContentW);
                    int headingH = rows.heading() != null && !rows.heading().getString().isEmpty() ? 11 : 0;
                    yield headingH + rm.visible() * rm.rowHeight() + 2;
                }
                case OreUiRichTooltip.Block.ItemGrid grid -> {
                    GridMetrics gm = measureItemGrid(grid, innerContentW);
                    int headingH = grid.heading() != null && !grid.heading().getString().isEmpty() ? 11 : 0;
                    yield headingH + gm.frameHeight();
                }
                case OreUiRichTooltip.Block.FooterHint footer -> {
                    hasFooter = true;
                    int lines = Math.max(1, wrapCount(font, footer.hint(), innerContentW));
                    footerH = lines * 10 + footerPadY * 2;
                    yield footerH;
                }
            };
            heights.add(bh);
            if (!(block instanceof OreUiRichTooltip.Block.FooterHint)) {
                if (nonFooterCount > 0) {
                    bodyH += blockGap;
                }
                bodyH += bh;
                nonFooterCount++;
            }
        }

        int totalH = headerH + (nonFooterCount > 0 ? bodyPadY * 2 + bodyH : 2) + (hasFooter ? footerH : 0) + 3;
        return new Measured(finalWidth, totalH, headerH, List.copyOf(heights), hasFooter, footerH);
    }

    public static Placement render(
        SceneCanvas canvas,
        OreUiRichTooltip tooltip,
        int anchorX,
        int anchorY,
        int viewWidth,
        int viewHeight,
        CirrusPalette palette
    ) {
        return renderInternal(
            canvas,
            tooltip,
            anchorX,
            anchorY,
            viewWidth,
            viewHeight,
            null,
            GridRenderState.passive,
            RecipeFlowRenderState.passive,
            null,
            false,
            palette
        ).placement();
    }

    /**
     * Renders a JEI-style pinned interactive tooltip at its exact locked {@link Placement} with zero
     * positional or dimensional shift, drawing the subtle outer pinned highlight frame, interactive
     * grid hover/scroll state, and returning the exact laid-out {@link GridGeometry} for hit-testing.
     */
    public static RenderResult renderPinned(
        SceneCanvas canvas,
        OreUiRichTooltip tooltip,
        Placement lockedBox,
        GridRenderState gridState,
        @Nullable Component footerOverride,
        CirrusPalette palette
    ) {
        return renderPinned(
            canvas,
            tooltip,
            lockedBox,
            gridState,
            RecipeFlowRenderState.passive,
            footerOverride,
            palette
        );
    }

    public static RenderResult renderPinned(
        SceneCanvas canvas,
        OreUiRichTooltip tooltip,
        Placement lockedBox,
        GridRenderState gridState,
        RecipeFlowRenderState recipeFlowState,
        @Nullable Component footerOverride,
        CirrusPalette palette
    ) {
        return renderInternal(
            canvas,
            tooltip,
            lockedBox.x(),
            lockedBox.y(),
            lockedBox.x() + lockedBox.width() + viewportMargin,
            lockedBox.y() + lockedBox.height() + viewportMargin,
            lockedBox,
            gridState == null ? GridRenderState.passive : gridState,
            recipeFlowState == null ? RecipeFlowRenderState.passive : recipeFlowState,
            footerOverride,
            true,
            palette
        );
    }

    private static RenderResult renderInternal(
        SceneCanvas canvas,
        OreUiRichTooltip tooltip,
        int anchorX,
        int anchorY,
        int viewWidth,
        int viewHeight,
        @Nullable Placement forcedBox,
        GridRenderState gridState,
        RecipeFlowRenderState recipeFlowState,
        @Nullable Component footerOverride,
        boolean pinned,
        CirrusPalette palette
    ) {
        if (canvas == null || tooltip == null || tooltip.isEmpty() || palette == null) {
            return new RenderResult(new Placement(0, 0, 0, 0), null, null);
        }
        int dynamicMaxW = forcedBox != null
                ? Math.max(minWidth, Math.min(maxWidth, forcedBox.width()))
                : Math.min(maxWidth, Math.max(minWidth, viewWidth - viewportMargin * 2));
        Measured measured = measure(tooltip, ChromeText.font(canvas), dynamicMaxW);
        Placement box = forcedBox != null
                ? forcedBox
                : position(anchorX, anchorY, measured.width(), measured.height(), viewWidth, viewHeight);
        int x = box.x();
        int y = box.y();
        int w = box.width();
        int h = box.height();
        int accent = tooltip.accent(palette);
        boolean dark = OreUiPaint.isDark(palette);

        canvas.shadow(x, y, w, h, 3f, 4f, 9f, palette.dropShadow());
        if (pinned) {
            int fx = x - pinnedFramePad;
            int fy = y - pinnedFramePad;
            int fw = w + pinnedFramePad * 2;
            int fh = h + pinnedFramePad * 2;
            canvas.fill(fx, fy, fw, fh, OreUiPaint.withAlpha(palette.focusRing(), 0.16f));
            canvas.strokeRect(fx, fy, fw, fh, OreUiPaint.withAlpha(palette.focusRing(), 0.92f), 1);
        }
        canvas.fill(x, y, w, h, OreUiPaint.outerInk(palette));
        int innerW = Math.max(1, w - 2);
        int innerH = Math.max(1, h - 2);
        canvas.fill(x + 1, y + 1, innerW, innerH, palette.popoverSurface());
        int bevelHighlight = dark
                ? OreUiPaint.lighten(palette.popoverSurface(), 0.14f)
                : OreUiPaint.lighten(palette.cardSurface(), 0.35f);
        canvas.fill(x + 1, y + 1, innerW, 1, bevelHighlight);
        canvas.fill(x + 1, y + 1, 1, Math.max(1, innerH - 2), bevelHighlight);
        int ledgeColor = dark
                ? OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), 0.72f)
                : OreUiPaint.withAlpha(palette.hairlineBorder(), 0.72f);
        canvas.fill(x + 1, y + h - 3, innerW, 2, ledgeColor);

        int headerY = y + 2;
        int headerH = measured.headerHeight();
        int headerFill = dark ? OreUiPaint.cardFooter(palette) : OreUiPaint.withAlpha(accent, 0.08f);
        canvas.fill(x + 2, headerY, Math.max(1, innerW - 1), headerH, headerFill);
        canvas.fill(x + 1, headerY + headerH, innerW, 1, OreUiPaint.cardDivider(palette));

        int textX = x + padX;
        int rightX = x + w - padX;
        if (tooltip.iconStack() != null) {
            int slotY = headerY + Math.max(2, (headerH - 20) / 2);
            CoPilotPaint.renderSlotItem(canvas, tooltip.iconStack(), textX, slotY, 20, palette);
            textX += 24;
        } else if (tooltip.iconTexture() != null) {
            int slotY = headerY + Math.max(2, (headerH - 18) / 2);
            OreUiPaint.slot(canvas, textX, slotY, 18, palette);
            var resolved = CirrusThemeIcons.resolve(tooltip.iconTexture(), OreUiPaint.themeOf(palette));
            canvas.texture(resolved, textX + 2, slotY + 2, 14, 14);
            textX += 22;
        }

        Component badge = tooltip.badge();
        Component subtitle = tooltip.subtitle();
        boolean hasSubtitle = subtitle != null && !subtitle.getString().isEmpty();
        int badgeWidth = 0;
        if (badge != null && !badge.getString().isEmpty()) {
            int estimated = ChromeText.width(canvas, badge) + 10;
            int badgeX = Math.max(textX + 24, rightX - estimated);
            int badgeY = hasSubtitle ? headerY + 3 : headerY + Math.max(2, (headerH - OreUiPaint.minPillHeight) / 2);
            badgeWidth = OreUiPaint.tagPill(canvas, badgeX, badgeY, OreUiPaint.minPillHeight, badge, accent, palette)
                    + 4;
        }

        int titleAvail = Math.max(40, rightX - textX - badgeWidth);
        List<FormattedCharSequence> titleLines = splitLines(canvas, tooltip.title(), titleAvail);
        int subAvail = Math.max(40, rightX - textX);
        List<FormattedCharSequence> subLines = hasSubtitle ? splitLines(canvas, subtitle, subAvail) : List.of();
        int totalHeaderTextH = titleLines.size() * lineHeight + (subLines.isEmpty() ? 0 : 1 + subLines.size() * 10);
        int ty = headerY + Math.max(4, (headerH - totalHeaderTextH) / 2);
        for (FormattedCharSequence line : titleLines) {
            canvas.drawString(line, textX, ty, palette.textPrimary(), false);
            ty += lineHeight;
        }
        if (!subLines.isEmpty()) {
            ty += 1;
            for (FormattedCharSequence line : subLines) {
                canvas.drawString(line, textX, ty, palette.textMuted(), false);
                ty += 10;
            }
        }

        int cursorY = headerY + headerH + 1 + bodyPadY;
        int contentW = Math.max(16, w - padX * 2);
        OreUiRichTooltip.Block.FooterHint footer = null;
        int drawnNonFooter = 0;
        GridGeometry interactiveGeometry = null;
        RecipeFlowGeometry interactiveRecipeFlow = null;

        for (int i = 0; i < tooltip.blocks().size(); i++) {
            OreUiRichTooltip.Block block = tooltip.blocks().get(i);
            int bh = measured.blockHeights().get(i);
            if (block instanceof OreUiRichTooltip.Block.FooterHint hint) {
                footer = hint;
                continue;
            }
            if (drawnNonFooter > 0) {
                cursorY += blockGap;
            }
            if (block instanceof OreUiRichTooltip.Block.ItemGrid grid) {
                GridGeometry geom = drawItemGrid(
                    canvas,
                    grid,
                    x + padX,
                    cursorY,
                    contentW,
                    gridState,
                    pinned,
                    palette
                );
                if (grid.isInteractive() && interactiveGeometry == null) {
                    interactiveGeometry = geom;
                }
            } else if (block instanceof OreUiRichTooltip.Block.RecipeFlowRows rows) {
                RecipeFlowGeometry flowGeom = drawRecipeFlowRows(
                    canvas,
                    rows,
                    x + padX,
                    cursorY,
                    contentW,
                    recipeFlowState,
                    pinned,
                    palette
                );
                if (rows.isInteractive() && interactiveRecipeFlow == null) {
                    interactiveRecipeFlow = flowGeom;
                }
            } else {
                drawBlock(canvas, block, x + padX, cursorY, contentW, bh, palette);
            }
            cursorY += bh;
            drawnNonFooter++;
        }

        if (footer != null && measured.footerHeight() > 0) {
            int fH = measured.footerHeight();
            int footY = y + h - 3 - fH;
            canvas.fill(x + 1, footY, innerW, 1, OreUiPaint.cardDivider(palette));
            canvas.fill(x + 1, footY + 1, innerW, fH - 1, OreUiPaint.cardFooter(palette));
            if (pinned && footerOverride != null && !footerOverride.getString().isEmpty()) {
                Component fitted = ChromeText.fit(canvas, footerOverride, contentW);
                ChromeText.draw(
                    canvas,
                    fitted,
                    x + padX,
                    ChromeText.centeredY(footY + 1, Math.max(10, fH - 1), canvas),
                    palette.textSecondary()
                );
            } else {
                List<FormattedCharSequence> footLines = splitLines(canvas, footer.hint(), contentW);
                int fy = footY + footerPadY + 1;
                for (FormattedCharSequence line : footLines) {
                    canvas.drawString(line, x + padX, fy, palette.textMuted(), false);
                    fy += 10;
                }
            }
        }

        return new RenderResult(box, interactiveGeometry, interactiveRecipeFlow);
    }

    private static void drawBlock(
        SceneCanvas canvas,
        OreUiRichTooltip.Block block,
        int x,
        int y,
        int width,
        int height,
        CirrusPalette palette
    ) {
        switch (block) {
            case OreUiRichTooltip.Block.Divider ignored ->
                canvas.fill(x, y + 2, width, 1, OreUiPaint.cardDivider(palette));
            case OreUiRichTooltip.Block.TextLine line -> {
                List<FormattedCharSequence> lines = splitLines(canvas, line.text(), width);
                int ly = y + Math.max(0, (height - lines.size() * lineHeight) / 2) + 1;
                int ink = line.color(palette);
                for (FormattedCharSequence seq : lines) {
                    canvas.drawString(seq, x, ly, ink, false);
                    ly += lineHeight;
                }
            }
            case OreUiRichTooltip.Block.KeyValue kv -> {
                int keyW = ChromeText.width(canvas, kv.key());
                int valW = ChromeText.width(canvas, kv.value());
                if (keyW + valW + 10 <= width) {
                    int ty = ChromeText.centeredY(y, height, canvas);
                    ChromeText.draw(canvas, kv.key(), x, ty, palette.textMuted());
                    ChromeText.drawRight(canvas, kv.value(), x + width, ty, kv.valueColor(palette));
                } else {
                    ChromeText.draw(canvas, kv.key(), x, y + 1, palette.textMuted());
                    List<FormattedCharSequence> valLines = splitLines(canvas, kv.value(), Math.max(40, width - 8));
                    int vy = y + lineHeight + 1;
                    int ink = kv.valueColor(palette);
                    for (FormattedCharSequence seq : valLines) {
                        canvas.drawString(seq, x + 8, vy, ink, false);
                        vy += 10;
                    }
                }
            }
            case OreUiRichTooltip.Block.MetricPills pills -> {
                int cursorX = x;
                int cursorY = y;
                int limitX = x + width;
                for (OreUiRichTooltip.Pill pill : pills.pills()) {
                    int estW = ChromeText.width(canvas, pill.label()) + 10;
                    if (cursorX + estW > limitX && cursorX > x) {
                        cursorX = x;
                        cursorY += OreUiPaint.minPillHeight + pillRowGap;
                    }
                    int used = OreUiPaint.tagPill(
                        canvas,
                        cursorX,
                        cursorY,
                        OreUiPaint.minPillHeight,
                        pill.label(),
                        pill.color(palette),
                        palette
                    );
                    cursorX += used + 4;
                }
            }
            case OreUiRichTooltip.Block.Meter meter -> {
                int readoutW = ChromeText.width(canvas, meter.readout());
                Component fittedLabel = ChromeText.fit(canvas, meter.label(), Math.max(16, width - readoutW - 8));
                ChromeText.draw(canvas, fittedLabel, x, y + 1, palette.textSecondary());
                ChromeText.drawRight(canvas, meter.readout(), x + width, y + 1, meter.fillColor(palette));
                int barY = y + 12;
                int barH = 6;
                OreUiPaint.flatMeter(canvas, x, barY, width, barH, meter.fraction(), meter.fillColor(palette), palette);
                int tickColor = OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), 0.35f);
                for (int q = 1; q <= 3; q++) {
                    int tx = x + 1 + (width - 2) * q / 4;
                    canvas.fill(tx, barY + 1, 1, barH - 2, tickColor);
                }
            }
            case OreUiRichTooltip.Block.ItemFlow flow -> drawItemFlow(canvas, flow, x, y, width, palette);
            case OreUiRichTooltip.Block.ItemList list -> drawItemList(canvas, list, x, y, width, palette);
            case OreUiRichTooltip.Block.RecipeFlowRows ignored -> {}
            case OreUiRichTooltip.Block.ItemGrid ignored -> {}
            case OreUiRichTooltip.Block.FooterHint ignored -> {}
        }
    }

    private record GridMetrics(
        int columns,
        int visibleRows,
        int totalRows,
        int maxRowOffset,
        int frameWidth,
        int frameHeight
    ) {}

    private static GridMetrics measureItemGrid(OreUiRichTooltip.Block.ItemGrid grid, int maxContentW) {
        int count = grid.items().size();
        int chromeW = gridOuterPad * 2 + gridInnerPad * 2;
        int maxColsFit = Math.max(1, (maxContentW - chromeW - gridScrollbarGap - gridScrollbarWidth) / gridCellSize);
        int cols = Math.min(Math.min(grid.maxColumns(), maxColsFit), Math.max(1, count));
        int totalRows = count == 0 ? 1 : (count + cols - 1) / cols;
        int visibleRows = Math.min(grid.maxRows(), Math.max(1, totalRows));
        int maxRowOffset = Math.max(0, totalRows - visibleRows);
        int scrollbarSpace = maxRowOffset > 0 ? gridScrollbarGap + gridScrollbarWidth : 0;
        int frameW = chromeW + cols * gridCellSize + scrollbarSpace;
        int frameH = gridOuterPad * 2 + gridInnerPad * 2 + visibleRows * gridCellSize;
        return new GridMetrics(cols, visibleRows, totalRows, maxRowOffset, frameW, frameH);
    }

    private static GridGeometry drawItemGrid(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.ItemGrid grid,
        int x,
        int y,
        int width,
        GridRenderState state,
        boolean pinned,
        CirrusPalette palette
    ) {
        int cursorY = y;
        if (grid.heading() != null && !grid.heading().getString().isEmpty()) {
            ChromeText.draw(canvas, grid.heading(), x, cursorY, palette.textMuted());
            cursorY += 11;
        }
        GridMetrics gm = measureItemGrid(grid, width);
        int frameW = gm.frameWidth();
        int frameH = gm.frameHeight();
        Rect frameRect = new Rect(x, cursorY, frameW, frameH);
        canvas.fill(frameRect.x(), frameRect.y(), frameRect.width(), frameRect.height(), palette.recessedSurface());
        canvas.strokeRect(
            frameRect.x(),
            frameRect.y(),
            frameRect.width(),
            frameRect.height(),
            OreUiPaint.cardDivider(palette),
            1
        );

        int gridX = x + gridOuterPad + gridInnerPad;
        int gridY = cursorY + gridOuterPad + gridInnerPad;
        int gridW = gm.columns() * gridCellSize;
        int gridH = gm.visibleRows() * gridCellSize;
        Rect gridRect = new Rect(gridX, gridY, gridW, gridH);

        float maxScrollPx = gm.maxRowOffset() * (float) gridCellSize;
        float clampedPx = Math.max(0f, Math.min(maxScrollPx, state.scrollOffsetPx()));
        int count = grid.items().size();
        int hoveredIdx = pinned ? state.hoveredIndex() : -1;

        int firstRow = Math.max(0, (int) Math.floor(clampedPx / gridCellSize));
        int lastRow = Math.min(gm.totalRows() - 1, (int) Math.ceil((clampedPx + gridH) / gridCellSize));
        canvas.pushClip(gridX, gridY, gridW, gridH);
        try {
            for (int r = firstRow; r <= lastRow; r++) {
                int cy = Math.round(gridY + r * gridCellSize - clampedPx);
                if (cy + gridCellSize <= gridY || cy >= gridY + gridH) {
                    continue;
                }
                for (int c = 0; c < gm.columns(); c++) {
                    int idx = r * gm.columns() + c;
                    if (idx >= count) {
                        break;
                    }
                    int cx = gridX + c * gridCellSize;
                    OreUiPaint.slot(canvas, cx, cy, gridCellSize, palette);
                    boolean isHover = idx == hoveredIdx;
                    boolean isActive = idx == grid.activeIndex();
                    if (isHover) {
                        canvas.fill(
                            cx + 1,
                            cy + 1,
                            gridCellSize - 2,
                            gridCellSize - 2,
                            OreUiPaint.withAlpha(palette.focusRing(), 0.24f)
                        );
                    }
                    ContentStack<?, ?> stack = grid.items().get(idx);
                    CoPilotPaint.icon(canvas, stack, cx + 1, cy + 1, 16, palette);
                    if (isHover) {
                        canvas.strokeRect(cx, cy, gridCellSize, gridCellSize, palette.focusRing(), 1);
                    } else if (isActive) {
                        canvas.strokeRect(
                            cx,
                            cy,
                            gridCellSize,
                            gridCellSize,
                            OreUiPaint.withAlpha(palette.costS(), 0.65f),
                            1
                        );
                    }
                }
            }
        } finally {
            canvas.popClip();
        }

        Rect scrollbarRect = null;
        if (gm.maxRowOffset() > 0) {
            int sbX = gridX + gridW + gridScrollbarGap;
            scrollbarRect = new Rect(sbX, gridY, gridScrollbarWidth, gridH);
            OreUiPaint.scrollbarVertical(
                canvas,
                sbX,
                gridY,
                gridScrollbarWidth,
                gridH,
                clampedPx,
                maxScrollPx,
                gm.visibleRows(),
                gm.totalRows(),
                palette,
                1.0f
            );
            boolean thumbActive = pinned && (state.scrollbarDragging() || state.scrollbarHovered());
            if (thumbActive) {
                canvas.strokeRect(sbX, gridY, gridScrollbarWidth, gridH, palette.focusRing(), 1);
            }
        }

        return new GridGeometry(
            frameRect,
            gridRect,
            scrollbarRect,
            gm.columns(),
            gm.visibleRows(),
            gm.totalRows(),
            gm.maxRowOffset(),
            gridCellSize,
            count
        );
    }

    private static int measurePillRowsHeight(OreUiRichTooltip.Block.MetricPills pills, @Nullable Font font, int width) {
        if (pills.pills().isEmpty()) {
            return pillsHeight;
        }
        int rows = 1;
        int cursorX = 0;
        for (OreUiRichTooltip.Pill pill : pills.pills()) {
            int estW = textWidth(font, pill.label()) + 10;
            if (cursorX > 0 && cursorX + estW > width) {
                rows++;
                cursorX = estW + 4;
            } else {
                cursorX += estW + 4;
            }
        }
        return rows * OreUiPaint.minPillHeight + (rows - 1) * pillRowGap;
    }

    private static void drawItemFlow(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.ItemFlow flow,
        int x,
        int y,
        int width,
        CirrusPalette palette
    ) {
        int rowY = y;
        if (flow.label() != null && !flow.label().getString().isEmpty()) {
            ChromeText.draw(canvas, flow.label(), x, rowY, palette.textMuted());
            rowY += 11;
        }
        List<OreUiRecipeGrid.SlotEntry> ins = toGridEntries(flow.inputs());
        List<OreUiRecipeGrid.SlotEntry> outs = toGridEntries(flow.outputs());
        OreUiRecipeGrid.Layout grid = OreUiRecipeGrid
                .measure(ins.size(), outs.size(), flowSlotSize, Math.max(48, width - 8), 3);
        int boxH = grid.height() + 6;
        canvas.fill(x, rowY, width, boxH, palette.recessedSurface());
        canvas.strokeRect(x, rowY, width, boxH, OreUiPaint.cardDivider(palette), 1);
        OreUiRecipeGrid.render(canvas, ins, outs, grid, x + 4, rowY + 3, palette);
    }

    private static OreUiRecipeGrid.Layout measureFlowGrid(OreUiRichTooltip.Block.ItemFlow flow, int maxContentW) {
        return OreUiRecipeGrid
                .measure(flow.inputs().size(), flow.outputs().size(), flowSlotSize, Math.max(48, maxContentW - 8), 3);
    }

    private static List<OreUiRecipeGrid.SlotEntry> toGridEntries(List<OreUiRichTooltip.ItemBadge> badges) {
        List<OreUiRecipeGrid.SlotEntry> out = new ArrayList<>(badges.size());
        for (OreUiRichTooltip.ItemBadge badge : badges) {
            long count = badge.countLabel() == null ? 1L : OreUiSlotAmount.parseCount(badge.countLabel().getString());
            out.add(OreUiRecipeGrid.SlotEntry.ofStack(badge.stack(), Math.max(1L, count)));
        }
        return List.copyOf(out);
    }

    private static void drawItemList(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.ItemList list,
        int x,
        int y,
        int width,
        CirrusPalette palette
    ) {
        int cursorY = y;
        if (list.heading() != null && !list.heading().getString().isEmpty()) {
            ChromeText.draw(canvas, list.heading(), x, cursorY, palette.textMuted());
            cursorY += 11;
        }
        int visible = Math.min(list.maxVisible(), list.entries().size());
        for (int i = 0; i < visible; i++) {
            OreUiRichTooltip.ItemEntry entry = list.entries().get(i);
            if (i % 2 == 1) {
                canvas.fill(x, cursorY, width, listRowHeight, OreUiPaint.withAlpha(palette.recessedSurface(), 0.65f));
            }
            CoPilotPaint.renderSlotItem(canvas, entry.stack(), x, cursorY + 1, 14, palette);
            int trailingW = entry.trailing() == null ? 0 : ChromeText.width(canvas, entry.trailing()) + 6;
            Component fitted = ChromeText.fit(canvas, entry.name(), Math.max(16, width - 18 - trailingW));
            int ty = ChromeText.centeredY(cursorY, listRowHeight, canvas);
            ChromeText.draw(canvas, fitted, x + 18, ty, palette.textPrimary());
            if (entry.trailing() != null && !entry.trailing().getString().isEmpty()) {
                ChromeText.drawRight(canvas, entry.trailing(), x + width - 2, ty, entry.trailingColor(palette));
            }
            cursorY += listRowHeight;
        }
        if (list.entries().size() > visible) {
            Component more = Component.literal("+" + (list.entries().size() - visible) + " more");
            ChromeText.draw(canvas, more, x + 18, cursorY + 1, palette.textMuted());
        }
    }

    public record RecipeRowsMetrics(
        int visible,
        int totalRows,
        int rowHeight,
        int prefixColW,
        int inputsColW,
        int bridgeColW,
        int outputsColW,
        int trailingColW,
        boolean hasMachine,
        boolean hasVerticalScrollbar,
        boolean anyHorizontalOverflow,
        int totalWidth
    ) {}

    public static RecipeRowsMetrics measureRecipeFlowRows(
        OreUiRichTooltip.Block.RecipeFlowRows block,
        @Nullable Font font,
        int maxContentW
    ) {
        int totalRows = block.rows().size();
        int visible = Math.min(block.maxVisible(), totalRows);
        boolean hasVerticalScrollbar = totalRows > visible;
        int vBarReserve = hasVerticalScrollbar ? gridScrollbarGap + gridScrollbarWidth + 1 : 0;

        int prefixW = 0;
        int maxNaturalInW = recipeSlotDim;
        int maxNaturalOutW = recipeSlotDim;
        int trailingW = 0;
        boolean hasMachine = false;
        for (int i = 0; i < totalRows; i++) {
            OreUiRichTooltip.RecipeRow row = block.rows().get(i);
            if (row.prefix() != null && !row.prefix().getString().isEmpty()) {
                prefixW = Math.max(prefixW, textWidth(font, row.prefix()) + 5);
            }
            maxNaturalInW = Math.max(maxNaturalInW, fullBadgeStripWidth(row.inputs().size()));
            maxNaturalOutW = Math.max(maxNaturalOutW, fullBadgeStripWidth(row.outputs().size()));
            if (row.machine() != null && !row.machine().isEmpty()) {
                hasMachine = true;
            }
            if (row.trailing() != null && !row.trailing().getString().isEmpty()) {
                trailingW = Math.max(trailingW, textWidth(font, row.trailing()));
            }
        }
        int bridgeW = hasMachine ? 32 : 16;
        int trailingReserve = trailingW > 0 ? 6 + trailingW : 0;
        int fixedW = recipeBoxPadX * 2 + vBarReserve + prefixW + bridgeW + trailingReserve;
        int stripBudget = Math.max(recipeSlotDim * 2, maxContentW - fixedW);

        int inputsColW;
        int outputsColW;
        if (maxNaturalInW + maxNaturalOutW <= stripBudget) {
            inputsColW = maxNaturalInW;
            outputsColW = maxNaturalOutW;
        } else {
            int minInFloor = Math.min(maxNaturalInW, Math.max(recipeSlotDim * 2, stripBudget / 2));
            int minOutFloor = Math.min(maxNaturalOutW, Math.max(recipeSlotDim * 2, stripBudget / 3));
            if (maxNaturalOutW <= stripBudget - minInFloor) {
                outputsColW = maxNaturalOutW;
                inputsColW = Math.max(recipeSlotDim, stripBudget - outputsColW);
            } else if (maxNaturalInW <= stripBudget - minOutFloor) {
                inputsColW = maxNaturalInW;
                outputsColW = Math.max(recipeSlotDim, stripBudget - inputsColW);
            } else {
                inputsColW = Math.max(recipeSlotDim, (stripBudget * 3) / 5);
                outputsColW = Math.max(recipeSlotDim, stripBudget - inputsColW);
            }
        }
        boolean anyHorizontalOverflow = maxNaturalInW > inputsColW || maxNaturalOutW > outputsColW;
        int rowHeight = anyHorizontalOverflow ? recipeScrollRowHeight : recipeRowHeight;
        int rowTotalW = fixedW + inputsColW + outputsColW;
        int headingW = block.heading() == null ? 0 : textWidth(font, block.heading());
        return new RecipeRowsMetrics(
            visible,
            totalRows,
            rowHeight,
            prefixW,
            inputsColW,
            bridgeW,
            outputsColW,
            trailingW,
            hasMachine,
            hasVerticalScrollbar,
            anyHorizontalOverflow,
            Math.max(rowTotalW, headingW)
        );
    }

    public static int fullBadgeStripWidth(int total) {
        if (total <= 0) {
            return recipeSlotDim;
        }
        return total * recipeSlotDim + Math.max(0, total - 1) * (recipeSlotPitch - recipeSlotDim);
    }

    /**
     * Pure layout computation for a tooltip's interactive {@link OreUiRichTooltip.Block.RecipeFlowRows}
     * at a given locked {@link Placement} and vertical scroll offset, allowing zero-frame-lag wheel
     * routing immediately on {@code Shift}-pin and headless geometry verification.
     */
    public static @Nullable RecipeFlowGeometry layoutRecipeFlow(
        OreUiRichTooltip tooltip,
        Placement lockedBox,
        @Nullable Font font,
        float scrollYPx
    ) {
        if (tooltip == null || lockedBox == null || lockedBox.width() <= 0 || lockedBox.height() <= 0) {
            return null;
        }
        int dynamicMaxW = Math.max(minWidth, Math.min(maxWidth, lockedBox.width()));
        Measured measured = measure(tooltip, font, dynamicMaxW);
        int x = lockedBox.x();
        int y = lockedBox.y();
        int w = lockedBox.width();
        int contentW = Math.max(16, w - padX * 2);
        int cursorY = y + 2 + measured.headerHeight() + 1 + bodyPadY;
        int drawnNonFooter = 0;
        for (int i = 0; i < tooltip.blocks().size(); i++) {
            OreUiRichTooltip.Block block = tooltip.blocks().get(i);
            int bh = measured.blockHeights().get(i);
            if (block instanceof OreUiRichTooltip.Block.FooterHint) {
                continue;
            }
            if (drawnNonFooter > 0) {
                cursorY += blockGap;
            }
            if (block instanceof OreUiRichTooltip.Block.RecipeFlowRows rows && rows.isInteractive()) {
                int blockY = cursorY;
                if (rows.heading() != null && !rows.heading().getString().isEmpty()) {
                    blockY += 11;
                }
                RecipeRowsMetrics m = measureRecipeFlowRows(rows, font, contentW);
                int viewportH = m.visible() * m.rowHeight();
                int boxH = viewportH + 2;
                int blockX = x + padX;
                Rect frameRect = new Rect(blockX, blockY, contentW, boxH);
                int vBarSpace = m.hasVerticalScrollbar() ? gridScrollbarGap + gridScrollbarWidth + 1 : 0;
                int viewportX = blockX + 1;
                int viewportY = blockY + 1;
                int viewportW = Math.max(16, contentW - 2 - vBarSpace);
                Rect viewportRect = new Rect(viewportX, viewportY, viewportW, viewportH);
                int innerX = blockX + recipeBoxPadX;
                int inputsX = innerX + m.prefixColW();
                int bridgeX = inputsX + m.inputsColW();
                int outputsX = bridgeX + m.bridgeColW();

                int maxScrollYPx = Math.max(0, (m.totalRows() - m.visible()) * m.rowHeight());
                float clampedScrollY = Math.max(0f, Math.min(maxScrollYPx, scrollYPx));
                int firstRow = Math.max(0, (int) Math.floor(clampedScrollY / m.rowHeight()));
                int lastRow = Math.min(m.totalRows() - 1, (int) Math.ceil((clampedScrollY + viewportH) / m.rowHeight()));

                List<RecipeStripGeometry> strips = new ArrayList<>(Math.max(4, (lastRow - firstRow + 1) * 2));
                List<RecipeMachineHit> machines = new ArrayList<>(Math.max(2, lastRow - firstRow + 1));
                for (int r = firstRow; r <= lastRow; r++) {
                    int rowY = Math.round(viewportY + r * m.rowHeight() - clampedScrollY);
                    if (rowY + m.rowHeight() <= viewportY || rowY >= viewportRect.bottom()) {
                        continue;
                    }
                    OreUiRichTooltip.RecipeRow row = rows.rows().get(r);
                    int slotY = m.anyHorizontalOverflow()
                            ? rowY + 2
                            : rowY + (m.rowHeight() - recipeSlotDim) / 2;
                    strips.add(computeStripGeometry(r, false, inputsX, slotY, m.inputsColW(), row.inputs().size(), viewportRect));
                    if (m.hasMachine() && row.machine() != null && !row.machine().isEmpty()) {
                        Rect mRect = intersectRect(new Rect(bridgeX + 2, slotY + 1, 14, 14), viewportRect);
                        if (mRect.width() > 0 && mRect.height() > 0) {
                            machines.add(new RecipeMachineHit(r, mRect));
                        }
                    }
                    strips.add(computeStripGeometry(r, true, outputsX, slotY, m.outputsColW(), row.outputs().size(), viewportRect));
                }
                Rect vBarRect = m.hasVerticalScrollbar()
                        ? new Rect(blockX + contentW - 2 - gridScrollbarWidth, viewportY, gridScrollbarWidth, viewportH)
                        : null;
                return new RecipeFlowGeometry(
                    frameRect,
                    viewportRect,
                    vBarRect,
                    m.visible(),
                    m.totalRows(),
                    m.rowHeight(),
                    maxScrollYPx,
                    m.inputsColW(),
                    m.outputsColW(),
                    m.anyHorizontalOverflow(),
                    strips,
                    machines
                );
            }
            cursorY += bh;
            drawnNonFooter++;
        }
        return null;
    }

    private static RecipeStripGeometry computeStripGeometry(
        int rowIndex,
        boolean output,
        int stripX,
        int slotY,
        int stripW,
        int itemCount,
        Rect viewportRect
    ) {
        int contentW = fullBadgeStripWidth(itemCount);
        int maxScrollX = Math.max(0, contentW - stripW);
        Rect clippedStrip = intersectRect(new Rect(stripX, slotY, stripW, recipeSlotDim), viewportRect);
        Rect barRect = null;
        if (maxScrollX > 0) {
            Rect rawBar = intersectRect(new Rect(stripX, slotY + recipeSlotDim + 1, stripW, recipeHorizontalBarHeight), viewportRect);
            if (rawBar.width() > 0 && rawBar.height() > 0) {
                barRect = rawBar;
            }
        }
        return new RecipeStripGeometry(rowIndex, output, clippedStrip, barRect, contentW, maxScrollX, itemCount);
    }

    private static RecipeFlowGeometry drawRecipeFlowRows(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.RecipeFlowRows block,
        int x,
        int y,
        int width,
        RecipeFlowRenderState state,
        boolean pinned,
        CirrusPalette palette
    ) {
        int cursorY = y;
        if (block.heading() != null && !block.heading().getString().isEmpty()) {
            ChromeText.draw(canvas, block.heading(), x, cursorY, palette.textMuted());
            cursorY += 11;
        }
        RecipeRowsMetrics m = measureRecipeFlowRows(block, ChromeText.font(canvas), width);
        int viewportH = m.visible() * m.rowHeight();
        int boxH = viewportH + 2;
        Rect frameRect = new Rect(x, cursorY, width, boxH);
        canvas.fill(x, cursorY, width, boxH, palette.recessedSurface());
        canvas.strokeRect(x, cursorY, width, boxH, OreUiPaint.cardDivider(palette), 1);

        int vBarSpace = m.hasVerticalScrollbar() ? gridScrollbarGap + gridScrollbarWidth + 1 : 0;
        int viewportX = x + 1;
        int viewportY = cursorY + 1;
        int viewportW = Math.max(16, width - 2 - vBarSpace);
        Rect viewportRect = new Rect(viewportX, viewportY, viewportW, viewportH);

        int innerX = x + recipeBoxPadX;
        int inputsX = innerX + m.prefixColW();
        int bridgeX = inputsX + m.inputsColW();
        int outputsX = bridgeX + m.bridgeColW();
        int rightEdge = viewportX + viewportW - 3;
        int divider = OreUiPaint.withAlpha(OreUiPaint.cardDivider(palette), 0.55f);
        int zebra = OreUiPaint.withAlpha(palette.cardSurface(), 0.42f);

        int maxScrollYPx = Math.max(0, (m.totalRows() - m.visible()) * m.rowHeight());
        float clampedScrollY = Math.max(0f, Math.min(maxScrollYPx, state.scrollYOffsetPx()));
        int firstRow = Math.max(0, (int) Math.floor(clampedScrollY / m.rowHeight()));
        int lastRow = Math.min(m.totalRows() - 1, (int) Math.ceil((clampedScrollY + viewportH) / m.rowHeight()));

        List<RecipeStripGeometry> visibleStrips = new ArrayList<>(Math.max(4, (lastRow - firstRow + 1) * 2));
        List<RecipeMachineHit> visibleMachines = new ArrayList<>(Math.max(2, lastRow - firstRow + 1));

        canvas.pushClip(viewportRect.x(), viewportRect.y(), viewportRect.width(), viewportRect.height());
        try {
            for (int i = firstRow; i <= lastRow; i++) {
                int rowY = Math.round(viewportY + i * m.rowHeight() - clampedScrollY);
                if (rowY + m.rowHeight() <= viewportY || rowY >= viewportRect.bottom()) {
                    continue;
                }
                OreUiRichTooltip.RecipeRow row = block.rows().get(i);
                if (i > 0) {
                    canvas.fill(viewportX, rowY, viewportW, 1, divider);
                }
                if (i % 2 == 1) {
                    canvas.fill(viewportX, rowY, viewportW, m.rowHeight(), zebra);
                }

                int slotY = m.anyHorizontalOverflow()
                        ? rowY + 2
                        : rowY + (m.rowHeight() - recipeSlotDim) / 2;
                int ty = ChromeText.centeredY(slotY, recipeSlotDim, canvas);
                if (row.prefix() != null && !row.prefix().getString().isEmpty()) {
                    ChromeText.draw(canvas, row.prefix(), innerX, ty, palette.cycleLoopStep().accent());
                }

                visibleStrips.add(
                    drawRecipeBadgeStrip(
                        canvas,
                        row.inputs(),
                        i,
                        false,
                        inputsX,
                        slotY,
                        m.inputsColW(),
                        viewportRect,
                        state,
                        pinned,
                        palette
                    )
                );

                int midY = slotY + recipeSlotDim / 2;
                if (m.hasMachine()) {
                    if (row.machine() != null && !row.machine().isEmpty()) {
                        int mx = bridgeX + 2;
                        int my = slotY + 1;
                        Rect mRect = intersectRect(new Rect(mx, my, 14, 14), viewportRect);
                        if (mRect.width() > 0 && mRect.height() > 0) {
                            visibleMachines.add(new RecipeMachineHit(i, mRect));
                        }
                        if (pinned && state.hoveredMachineRow() == i) {
                            canvas.fill(mx, my, 14, 14, OreUiPaint.withAlpha(palette.focusRing(), 0.24f));
                            canvas.strokeRect(mx, my, 14, 14, palette.focusRing(), 1);
                        }
                        CoPilotPaint.renderStack(canvas, row.machine(), bridgeX + 3, slotY + 2, 12);
                    }
                    OreUiRecipeGrid.drawRecipeArrow(canvas, bridgeX + 18, bridgeX + m.bridgeColW() - 3, midY, palette, false);
                } else {
                    OreUiRecipeGrid.drawRecipeArrow(canvas, bridgeX + 3, bridgeX + m.bridgeColW() - 3, midY, palette, false);
                }

                visibleStrips.add(
                    drawRecipeBadgeStrip(
                        canvas,
                        row.outputs(),
                        i,
                        true,
                        outputsX,
                        slotY,
                        m.outputsColW(),
                        viewportRect,
                        state,
                        pinned,
                        palette
                    )
                );

                if (row.trailing() != null && !row.trailing().getString().isEmpty()) {
                    ChromeText.drawRight(canvas, row.trailing(), rightEdge, ty, row.trailingColor(palette));
                }
            }
        } finally {
            canvas.popClip();
        }

        Rect verticalScrollbarRect = null;
        if (m.hasVerticalScrollbar()) {
            int sbX = x + width - 2 - gridScrollbarWidth;
            verticalScrollbarRect = new Rect(sbX, viewportY, gridScrollbarWidth, viewportH);
            OreUiPaint.scrollbarVertical(
                canvas,
                sbX,
                viewportY,
                gridScrollbarWidth,
                viewportH,
                clampedScrollY,
                maxScrollYPx,
                m.visible(),
                m.totalRows(),
                palette,
                1.0f
            );
            boolean thumbActive = pinned && (state.vScrollbarDragging() || state.vScrollbarHovered());
            if (thumbActive) {
                canvas.strokeRect(sbX, viewportY, gridScrollbarWidth, viewportH, palette.focusRing(), 1);
            }
        }

        return new RecipeFlowGeometry(
            frameRect,
            viewportRect,
            verticalScrollbarRect,
            m.visible(),
            m.totalRows(),
            m.rowHeight(),
            maxScrollYPx,
            m.inputsColW(),
            m.outputsColW(),
            m.anyHorizontalOverflow(),
            visibleStrips,
            visibleMachines
        );
    }

    private static RecipeStripGeometry drawRecipeBadgeStrip(
        SceneCanvas canvas,
        List<OreUiRichTooltip.ItemBadge> badges,
        int rowIndex,
        boolean output,
        int stripX,
        int slotY,
        int stripW,
        Rect viewportRect,
        RecipeFlowRenderState state,
        boolean pinned,
        CirrusPalette palette
    ) {
        int contentW = fullBadgeStripWidth(badges.size());
        int maxScrollX = Math.max(0, contentW - stripW);
        boolean scrollable = maxScrollX > 0;
        float clampedScrollX = scrollable ? Math.max(0f, Math.min(maxScrollX, state.scrollXFor(rowIndex, output))) : 0f;
        int scrollPx = Math.round(clampedScrollX);

        Rect rawStripRect = new Rect(stripX, slotY, stripW, recipeSlotDim);
        Rect clippedStripRect = intersectRect(rawStripRect, viewportRect);
        RecipeBadgeHit hovered = pinned ? state.hoveredBadge() : null;

        Runnable drawBadges = () -> {
            for (int i = 0; i < badges.size(); i++) {
                int bx = stripX + i * recipeSlotPitch - scrollPx;
                if (bx + recipeSlotDim <= stripX || bx >= stripX + stripW) {
                    continue;
                }
                boolean isHover = hovered != null
                        && hovered.rowIndex() == rowIndex
                        && hovered.output() == output
                        && hovered.badgeIndex() == i;
                if (isHover) {
                    canvas.fill(bx, slotY, recipeSlotDim, recipeSlotDim, OreUiPaint.withAlpha(palette.focusRing(), 0.24f));
                }
                OreUiRichTooltip.ItemBadge badge = badges.get(i);
                ContentStack<?, ?> stack = badge.stack();
                if (stack != null && !stack.isEmpty()) {
                    CoPilotPaint.renderStackBase(canvas, stack, bx + 1, slotY + 1, recipeSlotDim - 2);
                    long count = badge.countLabel() == null ? 1L : OreUiSlotAmount.parseCount(badge.countLabel().getString());
                    if (count > 1L || WorkbenchFormatters.isFluid(stack)) {
                        OreUiSlotAmount.drawInSlot(canvas, stack, bx, slotY, recipeSlotDim, Math.max(1L, count), palette);
                    }
                }
                if (isHover) {
                    canvas.strokeRect(bx, slotY, recipeSlotDim, recipeSlotDim, palette.focusRing(), 1);
                }
            }
        };

        if (scrollable) {
            if (clippedStripRect.width() > 0 && clippedStripRect.height() > 0) {
                canvas.pushClip(
                    clippedStripRect.x(),
                    clippedStripRect.y(),
                    clippedStripRect.width(),
                    clippedStripRect.height()
                );
                try {
                    drawBadges.run();
                } finally {
                    canvas.popClip();
                }
            }
            int barY = slotY + recipeSlotDim + 1;
            Rect barRect = intersectRect(new Rect(stripX, barY, stripW, recipeHorizontalBarHeight), viewportRect);
            if (barRect.width() > 0 && barRect.height() > 0) {
                OreUiPaint.scrollbarHorizontal(
                    canvas,
                    stripX,
                    barY,
                    stripW,
                    recipeHorizontalBarHeight,
                    clampedScrollX,
                    maxScrollX,
                    stripW,
                    contentW,
                    palette,
                    1.0f
                );
                boolean activeBar = pinned
                        && state.hoveredHScrollRow() == rowIndex
                        && state.hoveredHScrollOutput() == output;
                if (activeBar) {
                    canvas.strokeRect(stripX, barY, stripW, recipeHorizontalBarHeight, palette.focusRing(), 1);
                }
            }
            return new RecipeStripGeometry(
                rowIndex,
                output,
                clippedStripRect,
                barRect.width() > 0 && barRect.height() > 0 ? barRect : null,
                contentW,
                maxScrollX,
                badges.size()
            );
        }

        drawBadges.run();
        return new RecipeStripGeometry(
            rowIndex,
            output,
            clippedStripRect,
            null,
            contentW,
            0,
            badges.size()
        );
    }

    private static Rect intersectRect(Rect a, Rect b) {
        int x0 = Math.max(a.x(), b.x());
        int y0 = Math.max(a.y(), b.y());
        int x1 = Math.min(a.right(), b.right());
        int y1 = Math.min(a.bottom(), b.bottom());
        return new Rect(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));
    }

    private static List<FormattedCharSequence> splitLines(SceneCanvas canvas, @Nullable Component text, int maxW) {
        if (text == null || text.getString().isEmpty()) {
            return List.of();
        }
        Font font = ChromeText.font(canvas);
        if (font != null) {
            List<FormattedCharSequence> split = font.split(text, Math.max(32, maxW));
            return split.isEmpty() ? List.of(text.getVisualOrderText()) : split;
        }
        return List.of(text.getVisualOrderText());
    }

    private static int wrapCount(@Nullable Font font, @Nullable Component text, int maxW) {
        if (text == null || text.getString().isEmpty()) {
            return 0;
        }
        int safeW = Math.max(32, maxW);
        if (font != null) {
            return Math.max(1, font.split(text, safeW).size());
        }
        return Math.max(1, (int) Math.ceil(text.getString().length() * 6.0 / safeW));
    }

    private static int textWidth(@Nullable Font font, @Nullable Component text) {
        if (text == null || text.getString().isEmpty()) {
            return 0;
        }
        return font != null ? font.width(text) : text.getString().length() * 6;
    }
}
