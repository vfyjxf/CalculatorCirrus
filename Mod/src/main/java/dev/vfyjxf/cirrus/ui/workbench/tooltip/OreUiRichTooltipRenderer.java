package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Measures and paints custom square OreUI floating rich-content tooltips directly onto {@link SceneCanvas} with full word-wrapping and zero truncation.
 */
public final class OreUiRichTooltipRenderer {

    public static final int minWidth = 158;
    public static final int maxWidth = 348;
    public static final int padX = 8;
    public static final int headerPadY = 6;
    public static final int bodyPadY = 5;
    public static final int blockGap = 4;
    public static final int lineHeight = 11;
    public static final int ruleHeaderHeight = 16;
    public static final int constraintRowHeight = 20;
    public static final int constraintRowGap = 2;
    public static final int constraintRowPitch = constraintRowHeight + constraintRowGap;
    public static final int meterHeight = 19;
    public static final int framedMeterHeight = 29;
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

    public record ConstraintListGeometry(
        Rect frameRect,
        Rect viewportRect,
        @Nullable Rect scrollbarRect,
        int visibleRows,
        int totalRows,
        int rowPitch,
        int maxScrollPx,
        int[] rowTops,
        int[] rowHeights
    ) {

        public ConstraintListGeometry(
            Rect frameRect,
            Rect viewportRect,
            @Nullable Rect scrollbarRect,
            int visibleRows,
            int totalRows,
            int rowPitch,
            int maxScrollPx
        ) {
            this(
                frameRect,
                viewportRect,
                scrollbarRect,
                visibleRows,
                totalRows,
                rowPitch,
                maxScrollPx,
                uniformRowTops(totalRows, rowPitch),
                uniformRowHeights(totalRows, constraintRowHeight)
            );
        }

        private static int[] uniformRowTops(int totalRows, int rowPitch) {
            int[] out = new int[Math.max(0, totalRows)];
            for (int i = 0; i < out.length; i++) {
                out[i] = i * rowPitch;
            }
            return out;
        }

        private static int[] uniformRowHeights(int totalRows, int h) {
            int[] out = new int[Math.max(0, totalRows)];
            for (int i = 0; i < out.length; i++) {
                out[i] = h;
            }
            return out;
        }

        public boolean isScrollable() {
            return maxScrollPx > 0;
        }

        public boolean isOverScrollbar(double px, double py) {
            Rect sb = scrollbarRect;
            return sb != null && sb.contains(px, py);
        }

        public float scrollPxForPointerY(double py) {
            Rect sb = scrollbarRect;
            if (sb == null || maxScrollPx <= 0) {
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
            return (float) (ratio * maxScrollPx);
        }

        public int rowIndexAtPx(double px, double py, float scrollOffsetPx) {
            if (totalRows <= 0 || !viewportRect.contains(px, py)) {
                return -1;
            }
            float clamped = Math.max(0f, Math.min(maxScrollPx, scrollOffsetPx));
            double relY = py - viewportRect.y() + clamped;
            if (relY < 0.0) {
                return -1;
            }
            for (int i = 0; i < Math.min(totalRows, rowTops.length); i++) {
                int top = rowTops[i];
                int height = i < rowHeights.length ? rowHeights[i] : constraintRowHeight;
                if (relY >= top && relY < top + height) {
                    return i;
                }
            }
            return -1;
        }
    }

    public record ConstraintListRenderState(
        float scrollOffsetPx,
        int hoveredRow,
        boolean scrollbarHovered,
        boolean scrollbarDragging
    ) {

        public static final ConstraintListRenderState passive = new ConstraintListRenderState(0f, -1, false, false);
    }

    public record NumberSliderGeometry(
        Rect blockBounds,
        Rect trackRect,
        Rect decButtonRect,
        Rect incButtonRect,
        Rect inputRect,
        List<Rect> presetRects,
        OreUiRichTooltip.Block.NumberSlider block
    ) {

        public double valueForPointerX(double pointerX) {
            int usableX = trackRect.x() + 4;
            int usableW = Math.max(1, trackRect.width() - 8);
            double t = (pointerX - usableX) / (double) usableW;
            return block.fractionToValue(t);
        }

        public int presetIndexAt(double px, double py) {
            for (int i = 0; i < presetRects.size(); i++) {
                if (presetRects.get(i).contains(px, py)) {
                    return i;
                }
            }
            return -1;
        }
    }

    public record NumberSliderRenderState(
        boolean draggingSlider,
        boolean editingInput,
        String inputDraft,
        boolean inputInvalid,
        int mouseX,
        int mouseY
    ) {
        public static final NumberSliderRenderState passive = new NumberSliderRenderState(false, false, "", false, -1, -1);
    }

    public record RenderResult(
        Placement placement,
        @Nullable GridGeometry interactiveGrid,
        @Nullable RecipeFlowGeometry interactiveRecipeFlow,
        @Nullable ConstraintListGeometry interactiveConstraintList,
        @Nullable NumberSliderGeometry interactiveNumberSlider
    ) {

        public RenderResult(Placement placement, @Nullable GridGeometry interactiveGrid) {
            this(placement, interactiveGrid, null, null, null);
        }

        public RenderResult(
            Placement placement,
            @Nullable GridGeometry interactiveGrid,
            @Nullable RecipeFlowGeometry interactiveRecipeFlow
        ) {
            this(placement, interactiveGrid, interactiveRecipeFlow, null, null);
        }

        public RenderResult(
            Placement placement,
            @Nullable GridGeometry interactiveGrid,
            @Nullable RecipeFlowGeometry interactiveRecipeFlow,
            @Nullable ConstraintListGeometry interactiveConstraintList
        ) {
            this(placement, interactiveGrid, interactiveRecipeFlow, interactiveConstraintList, null);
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

        boolean hasIcon = tooltip.iconContent() != null
                || tooltip.iconStack() != null
                || tooltip.iconTexture() != null;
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
                case OreUiRichTooltip.Block.RuleHeader header -> {
                    int iconW = header.badge() != null && !header.badge().isEmpty() ? 13 : 0;
                    int pillW = header.pill() != null && !header.pill().getString().isEmpty()
                            ? textWidth(font, header.pill()) + 16
                            : 0;
                    yield iconW + textWidth(font, header.title()) + pillW + 8;
                }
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
                    textWidth(font, meter.label()) + textWidth(font, meter.readout()) + (meter.framed() ? 26 : 16);
                case OreUiRichTooltip.Block.ConstraintList list -> measureConstraintListWidth(list, font);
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
                case OreUiRichTooltip.Block.NumberSlider slider -> {
                    int headingW = slider.heading() == null ? 0 : textWidth(font, slider.heading()) + 64;
                    yield Math.max(232, headingW);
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
                case OreUiRichTooltip.Block.RuleHeader ignored -> ruleHeaderHeight;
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
                case OreUiRichTooltip.Block.Meter meter -> meter.framed() ? framedMeterHeight : meterHeight;
                case OreUiRichTooltip.Block.ConstraintList list -> measureConstraintListHeight(list, font, innerContentW);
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
                case OreUiRichTooltip.Block.NumberSlider slider -> {
                    int headingH = slider.heading() != null && !slider.heading().getString().isEmpty() ? 12 : 0;
                    int presetH = slider.presets().isEmpty() ? 0 : 20;
                    yield headingH + 18 + presetH + 2;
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
            ConstraintListRenderState.passive,
            NumberSliderRenderState.passive,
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
        return renderPinned(
            canvas,
            tooltip,
            lockedBox,
            gridState,
            recipeFlowState,
            ConstraintListRenderState.passive,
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
        ConstraintListRenderState constraintListState,
        @Nullable Component footerOverride,
        CirrusPalette palette
    ) {
        return renderPinned(
            canvas,
            tooltip,
            lockedBox,
            gridState,
            recipeFlowState,
            constraintListState,
            NumberSliderRenderState.passive,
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
        ConstraintListRenderState constraintListState,
        NumberSliderRenderState sliderState,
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
            constraintListState == null ? ConstraintListRenderState.passive : constraintListState,
            sliderState == null ? NumberSliderRenderState.passive : sliderState,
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
        ConstraintListRenderState constraintListState,
        NumberSliderRenderState sliderState,
        @Nullable Component footerOverride,
        boolean pinned,
        CirrusPalette palette
    ) {
        if (canvas == null || tooltip == null || tooltip.isEmpty() || palette == null) {
            return new RenderResult(new Placement(0, 0, 0, 0), null, null, null, null);
        }
        Font font = ChromeText.font(canvas);
        int dynamicMaxW = forcedBox != null
                ? Math.max(minWidth, Math.min(maxWidth, forcedBox.width()))
                : Math.min(maxWidth, Math.max(minWidth, viewWidth - viewportMargin * 2));
        Measured measured = measure(tooltip, font, dynamicMaxW);
        Placement box = forcedBox != null
                ? forcedBox
                : position(anchorX, anchorY, measured.width(), measured.height(), viewWidth, viewHeight);
        int x = box.x();
        int y = box.y();
        int w = box.width();
        int h = box.height();
        int contentW = Math.max(16, w - padX * 2);

        List<FormattedCharSequence> overrideFooterLines = List.of();
        int effectiveFooterH = measured.footerHeight();
        if (pinned && footerOverride != null && !footerOverride.getString().isEmpty()) {
            overrideFooterLines = splitLines(canvas, footerOverride, contentW);
            int neededFooterH = overrideFooterLines.size() * 10 + footerPadY * 2;
            if (neededFooterH > effectiveFooterH) {
                int extraH = neededFooterH - effectiveFooterH;
                effectiveFooterH = neededFooterH;
                h += extraH;
                box = new Placement(x, y, w, h);
            }
        }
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
        if (tooltip.iconContent() != null && !tooltip.iconContent().isEmpty()) {
            int slotY = headerY + Math.max(2, (headerH - 20) / 2);
            OreUiPaint.slot(canvas, textX, slotY, 20, palette);
            PresentationContext iconCtx = tooltip.iconPresentationContext() != null
                    ? tooltip.iconPresentationContext()
                    : PresentationContext.of(
                        DisplaySurface.recipePreview,
                        PresentationSide.neutral,
                        false,
                        tooltip.iconContent().amount(),
                        tooltip.iconContent().chance()
                    );
            ContentPresentationRenderer.renderOnCanvas(
                canvas,
                tooltip.iconContent(),
                tooltip.iconVisualIndex(),
                textX + 2,
                slotY + 2,
                16,
                16,
                iconCtx,
                false,
                0f
            );
            textX += 24;
        } else if (tooltip.iconStack() != null) {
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
        OreUiRichTooltip.Block.FooterHint footer = null;
        int drawnNonFooter = 0;
        GridGeometry interactiveGeometry = null;
        RecipeFlowGeometry interactiveRecipeFlow = null;
        ConstraintListGeometry interactiveConstraintList = null;
        NumberSliderGeometry interactiveNumberSlider = null;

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
            } else if (block instanceof OreUiRichTooltip.Block.ConstraintList list) {
                ConstraintListGeometry listGeom = drawConstraintList(
                    canvas,
                    list,
                    x + padX,
                    cursorY,
                    contentW,
                    constraintListState,
                    pinned,
                    palette
                );
                if (list.isInteractive() && interactiveConstraintList == null) {
                    interactiveConstraintList = listGeom;
                }
            } else if (block instanceof OreUiRichTooltip.Block.NumberSlider slider) {
                NumberSliderGeometry sliderGeom = drawNumberSlider(
                    canvas,
                    slider,
                    x + padX,
                    cursorY,
                    contentW,
                    bh,
                    sliderState,
                    pinned,
                    palette
                );
                if (slider.isInteractive() && interactiveNumberSlider == null) {
                    interactiveNumberSlider = sliderGeom;
                }
            } else {
                drawBlock(canvas, block, x + padX, cursorY, contentW, bh, palette);
            }
            cursorY += bh;
            drawnNonFooter++;
        }

        if ((footer != null || !overrideFooterLines.isEmpty()) && effectiveFooterH > 0) {
            int fH = effectiveFooterH;
            int footY = y + h - 3 - fH;
            canvas.fill(x + 1, footY, innerW, 1, OreUiPaint.cardDivider(palette));
            canvas.fill(x + 1, footY + 1, innerW, fH - 1, OreUiPaint.cardFooter(palette));
            if (pinned && !overrideFooterLines.isEmpty()) {
                int fy = footY + footerPadY + 1;
                for (FormattedCharSequence line : overrideFooterLines) {
                    canvas.drawString(line, x + padX, fy, palette.textSecondary(), false);
                    fy += 10;
                }
            } else if (footer != null) {
                List<FormattedCharSequence> footLines = splitLines(canvas, footer.hint(), contentW);
                int fy = footY + footerPadY + 1;
                for (FormattedCharSequence line : footLines) {
                    canvas.drawString(line, x + padX, fy, palette.textMuted(), false);
                    fy += 10;
                }
            }
        }

        return new RenderResult(
            box,
            interactiveGeometry,
            interactiveRecipeFlow,
            interactiveConstraintList,
            interactiveNumberSlider
        );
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
            case OreUiRichTooltip.Block.RuleHeader header -> drawRuleHeader(canvas, header, x, y, width, height, palette);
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
                if (meter.framed()) {
                    int fillCol = meter.fillColor(palette);
                    canvas.fill(x, y, width, height, palette.recessedSurface());
                    canvas.strokeRect(x, y, width, height, OreUiPaint.withAlpha(fillCol, 0.55f), 1);
                    int innerX = x + 6;
                    int innerW = Math.max(16, width - 12);
                    int readoutW = ChromeText.width(canvas, meter.readout());
                    Component fittedLabel = ChromeText.fit(canvas, meter.label(), Math.max(16, innerW - readoutW - 8));
                    ChromeText.draw(canvas, fittedLabel, innerX, y + 4, fillCol);
                    ChromeText.drawRight(canvas, meter.readout(), innerX + innerW, y + 4, palette.textPrimary());
                    int barY = y + 17;
                    int barH = 6;
                    OreUiPaint.flatMeter(canvas, innerX, barY, innerW, barH, meter.fraction(), fillCol, palette);
                } else {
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
            }
            case OreUiRichTooltip.Block.ConstraintList ignored -> {}
            case OreUiRichTooltip.Block.ItemFlow flow -> drawItemFlow(canvas, flow, x, y, width, palette);
            case OreUiRichTooltip.Block.ItemList list -> drawItemList(canvas, list, x, y, width, palette);
            case OreUiRichTooltip.Block.RecipeFlowRows ignored -> {}
            case OreUiRichTooltip.Block.ItemGrid ignored -> {}
            case OreUiRichTooltip.Block.NumberSlider ignored -> {}
            case OreUiRichTooltip.Block.FooterHint ignored -> {}
        }
    }

    private static NumberSliderGeometry drawNumberSlider(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.NumberSlider slider,
        int x,
        int y,
        int width,
        int height,
        NumberSliderRenderState state,
        boolean pinned,
        CirrusPalette palette
    ) {
        OreUiRichTooltip.NumberSliderInteraction interaction = slider.interaction();
        double liveValue = interaction == null ? slider.min() : slider.clamp(interaction.value());
        double fraction = slider.valueToFraction(liveValue);
        int accent = slider.tone().resolve(palette);
        int cursorY = y;

        if (slider.heading() != null && !slider.heading().getString().isEmpty()) {
            ChromeText.draw(canvas, slider.heading(), x, cursorY + 1, palette.textSecondary());
            String rangeText = formatSliderNumber(slider.min()) + "–" + formatSliderNumber(slider.max());
            ChromeText.drawRight(canvas, Component.literal(rangeText), x + width, cursorY + 1, palette.textMuted());
            cursorY += 12;
        }

        int rowH = 16;
        int btnW = 16;
        int inputW = 54;
        int gap = 3;
        int trackW = Math.max(48, width - btnW * 2 - inputW - gap * 3);

        Rect decRect = new Rect(x, cursorY, btnW, rowH);
        Rect trackRect = new Rect(decRect.right() + gap, cursorY, trackW, rowH);
        Rect incRect = new Rect(trackRect.right() + gap, cursorY, btnW, rowH);
        Rect inputRect = new Rect(incRect.right() + gap, cursorY, Math.max(36, x + width - (incRect.right() + gap)), rowH);

        boolean decHov = pinned && decRect.contains(state.mouseX(), state.mouseY());
        boolean incHov = pinned && incRect.contains(state.mouseX(), state.mouseY());
        boolean trackHov = pinned && (state.draggingSlider() || trackRect.contains(state.mouseX(), state.mouseY()));
        boolean inputHov = pinned && inputRect.contains(state.mouseX(), state.mouseY());

        // Minus button
        OreUiPaint.raisedButton(canvas, decRect.x(), decRect.y(), decRect.width(), decRect.height(), palette, false, decHov, false, false);
        ChromeText.draw(
            canvas,
            Component.literal("-"),
            decRect.x() + (decRect.width() - ChromeText.width(canvas, Component.literal("-"))) / 2,
            ChromeText.centeredButtonY(decRect.y(), decRect.height(), canvas),
            OreUiPaint.buttonTextColor(palette, decHov)
        );

        // Recessed OreUI slider track with preset ticks and 3D thumb knob
        int grooveH = 6;
        int grooveY = trackRect.y() + (trackRect.height() - grooveH) / 2;
        OreUiPaint.searchField(canvas, trackRect.x(), grooveY, trackRect.width(), grooveH, palette, trackHov);
        int fillW = Math.max(0, (int) Math.round((trackRect.width() - 2) * fraction));
        if (fillW > 0) {
            int fillColor = state.draggingSlider() ? OreUiPaint.lighten(accent, 0.14f) : accent;
            canvas.fill(trackRect.x() + 1, grooveY + 1, fillW, grooveH - 2, fillColor);
        }
        int tickCol = OreUiPaint.withAlpha(palette.textMuted(), 0.55f);
        for (OreUiRichTooltip.SliderPreset preset : slider.presets()) {
            double pt = slider.valueToFraction(preset.value());
            int tx = trackRect.x() + 4 + (int) Math.round((trackRect.width() - 8) * pt);
            canvas.fill(tx, grooveY - 2, 1, 2, tickCol);
            canvas.fill(tx, grooveY + grooveH, 1, 2, tickCol);
        }
        int knobW = 8;
        int knobH = 14;
        int knobX = trackRect.x() + (int) Math.round((trackRect.width() - knobW) * fraction);
        int knobY = trackRect.y() + (trackRect.height() - knobH) / 2;
        OreUiPaint.raisedButton(
            canvas,
            knobX,
            knobY,
            knobW,
            knobH,
            palette,
            state.draggingSlider(),
            trackHov,
            false,
            false
        );
        if (state.draggingSlider() || trackHov) {
            canvas.strokeRect(knobX, knobY, knobW, knobH, palette.focusRing(), 1);
        }

        // Plus button
        OreUiPaint.raisedButton(canvas, incRect.x(), incRect.y(), incRect.width(), incRect.height(), palette, false, incHov, false, false);
        ChromeText.draw(
            canvas,
            Component.literal("+"),
            incRect.x() + (incRect.width() - ChromeText.width(canvas, Component.literal("+"))) / 2,
            ChromeText.centeredButtonY(incRect.y(), incRect.height(), canvas),
            OreUiPaint.buttonTextColor(palette, incHov)
        );

        // Editable numeric input box
        OreUiPaint.searchField(canvas, inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), palette, state.editingInput() || inputHov);
        if (state.editingInput() && state.inputInvalid()) {
            canvas.strokeRect(inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), palette.ruleHardBan(), 1);
        }
        String displayNum = state.editingInput()
                ? state.inputDraft()
                : (interaction != null ? interaction.formatEditable(liveValue) : formatSliderNumber(liveValue));
        Component numComp = Component.literal(displayNum);
        int textY = ChromeText.centeredY(inputRect.y(), inputRect.height(), canvas);
        int textColor = state.editingInput() && state.inputInvalid()
                ? palette.ruleHardBan()
                : (state.editingInput() ? palette.textPrimary() : accent);
        ChromeText.drawFitted(canvas, numComp, inputRect.x() + 5, textY, Math.max(12, inputRect.width() - 10), textColor);
        if (state.editingInput() && ((OreUiMotion.nowMs() / 530L) % 2L == 0L)) {
            int caretX = Math.min(inputRect.right() - 4, inputRect.x() + 5 + ChromeText.width(canvas, numComp));
            canvas.fill(caretX, inputRect.y() + 3, 1, inputRect.height() - 6, palette.focusRing());
        }

        cursorY += 18;
        List<Rect> presetRects = new ArrayList<>(slider.presets().size());
        if (!slider.presets().isEmpty()) {
            cursorY += 4;
            int count = slider.presets().size();
            int pGap = 3;
            int pW = Math.max(24, (width - pGap * (count - 1)) / count);
            int px = x;
            for (int i = 0; i < count; i++) {
                OreUiRichTooltip.SliderPreset preset = slider.presets().get(i);
                int cw = (i == count - 1) ? Math.max(pW, x + width - px) : pW;
                Rect pr = new Rect(px, cursorY, cw, 16);
                presetRects.add(pr);
                boolean selected = Math.abs(liveValue - preset.value()) <= 0.05d;
                boolean hov = pinned && pr.contains(state.mouseX(), state.mouseY());
                if (selected) {
                    OreUiPaint.selectedToggle(canvas, pr.x(), pr.y(), pr.width(), pr.height(), palette, hov);
                } else {
                    OreUiPaint.raisedButton(canvas, pr.x(), pr.y(), pr.width(), pr.height(), palette, false, hov, false, false);
                }
                int lw = ChromeText.width(canvas, preset.label());
                int lx = pr.x() + Math.max(2, (pr.width() - lw) / 2);
                int ly = selected
                        ? ChromeText.centeredY(pr.y() + 1, pr.height() - 1, canvas)
                        : ChromeText.centeredButtonY(pr.y(), pr.height(), canvas);
                ChromeText.drawFitted(
                    canvas,
                    preset.label(),
                    lx,
                    ly,
                    Math.max(10, pr.width() - 4),
                    selected ? OreUiPaint.selectedSoftTextColor(palette) : OreUiPaint.buttonTextColor(palette, hov)
                );
                px += cw + pGap;
            }
        }

        return new NumberSliderGeometry(
            new Rect(x, y, width, height),
            trackRect,
            decRect,
            incRect,
            inputRect,
            List.copyOf(presetRects),
            slider
        );
    }

    public static @Nullable NumberSliderGeometry layoutNumberSlider(
        OreUiRichTooltip tooltip,
        Placement lockedBox,
        @Nullable Font font
    ) {
        if (tooltip == null || lockedBox == null) {
            return null;
        }
        int dynamicMaxW = Math.max(minWidth, Math.min(maxWidth, lockedBox.width()));
        Measured measured = measure(tooltip, font, dynamicMaxW);
        int x = lockedBox.x();
        int y = lockedBox.y();
        int contentW = Math.max(16, lockedBox.width() - padX * 2);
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
            if (block instanceof OreUiRichTooltip.Block.NumberSlider slider && slider.isInteractive()) {
                return computeNumberSliderGeometry(slider, x + padX, cursorY, contentW, bh);
            }
            cursorY += bh;
            drawnNonFooter++;
        }
        return null;
    }

    private static NumberSliderGeometry computeNumberSliderGeometry(
        OreUiRichTooltip.Block.NumberSlider slider,
        int x,
        int y,
        int width,
        int height
    ) {
        int cursorY = y;
        if (slider.heading() != null && !slider.heading().getString().isEmpty()) {
            cursorY += 12;
        }
        int rowH = 16;
        int btnW = 16;
        int inputW = 54;
        int gap = 3;
        int trackW = Math.max(48, width - btnW * 2 - inputW - gap * 3);
        Rect decRect = new Rect(x, cursorY, btnW, rowH);
        Rect trackRect = new Rect(decRect.right() + gap, cursorY, trackW, rowH);
        Rect incRect = new Rect(trackRect.right() + gap, cursorY, btnW, rowH);
        Rect inputRect = new Rect(incRect.right() + gap, cursorY, Math.max(36, x + width - (incRect.right() + gap)), rowH);
        cursorY += 18;
        List<Rect> presetRects = new ArrayList<>(slider.presets().size());
        if (!slider.presets().isEmpty()) {
            cursorY += 4;
            int count = slider.presets().size();
            int pGap = 3;
            int pW = Math.max(24, (width - pGap * (count - 1)) / count);
            int px = x;
            for (int i = 0; i < count; i++) {
                int cw = (i == count - 1) ? Math.max(pW, x + width - px) : pW;
                presetRects.add(new Rect(px, cursorY, cw, 16));
                px += cw + pGap;
            }
        }
        return new NumberSliderGeometry(
            new Rect(x, y, width, height),
            trackRect,
            decRect,
            incRect,
            inputRect,
            List.copyOf(presetRects),
            slider
        );
    }

    private static String formatSliderNumber(double value) {
        double rounded = Math.round(value * 100.0d) / 100.0d;
        if (Math.abs(rounded - Math.rint(rounded)) < 1e-6d) {
            return Long.toString(Math.round(rounded));
        }
        if (Math.abs(rounded * 10.0d - Math.rint(rounded * 10.0d)) < 1e-6d) {
            return String.format(Locale.ROOT, "%.1f", rounded);
        }
        return String.format(Locale.ROOT, "%.2f", rounded);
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
                    boolean isHover = idx == hoveredIdx;
                    boolean isActive = idx == grid.activeIndex();
                    boolean isExcluded = grid.isExcluded(idx);
                    if (isExcluded) {
                        canvas.fill(cx, cy, gridCellSize, gridCellSize, 0xDD2A1519);
                    } else {
                        OreUiPaint.slot(canvas, cx, cy, gridCellSize, palette);
                    }
                    if (isHover) {
                        canvas.fill(
                            cx + 1,
                            cy + 1,
                            gridCellSize - 2,
                            gridCellSize - 2,
                            OreUiPaint.withAlpha(isExcluded ? palette.ruleHardBan() : palette.focusRing(), 0.24f)
                        );
                    }
                    ContentStack<?, ?> stack = grid.items().get(idx);
                    CoPilotPaint.icon(canvas, stack, cx + 1, cy + 1, 16, palette);
                    if (isExcluded) {
                        canvas.fill(cx + 1, cy + 1, gridCellSize - 2, gridCellSize - 2, 0x442A1519);
                        canvas.texture(CirrusTextures.Icon.ContentBadge.exclude, cx + gridCellSize - 9, cy + 1, 9, 9);
                    }
                    if (isHover) {
                        canvas.strokeRect(
                            cx,
                            cy,
                            gridCellSize,
                            gridCellSize,
                            isExcluded ? palette.ruleHardBan() : palette.focusRing(),
                            1
                        );
                    } else if (isExcluded) {
                        canvas.strokeRect(cx, cy, gridCellSize, gridCellSize, 0xCCF87171, 1);
                    } else if (isActive) {
                        canvas.strokeRect(
                            cx,
                            cy,
                            gridCellSize,
                            gridCellSize,
                            palette.focusRing(),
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

    private static void drawRuleHeader(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.RuleHeader header,
        int x,
        int y,
        int width,
        int height,
        CirrusPalette palette
    ) {
        int cursorX = x;
        VisualTexture badge = header.badge();
        if (badge != null && !badge.isEmpty()) {
            canvas.texture(badge, cursorX, y + Math.max(0, (height - 9) / 2), 9, 9);
            cursorX += 13;
        }
        int pillReserve = 0;
        Component pill = header.pill();
        if (pill != null && !pill.getString().isEmpty()) {
            int pillColor = header.pillColor(palette);
            int titleNaturalW = ChromeText.width(canvas, header.title());
            int maxPillW = Math.max(36, Math.min(width - 28, width - Math.min(titleNaturalW, width / 2) - 16));
            Component fittedPill = ChromeText.fit(canvas, pill, Math.max(20, maxPillW - 10));
            int estPillW = ChromeText.width(canvas, fittedPill) + 10;
            int pillX = Math.max(cursorX + 20, x + width - estPillW);
            int pillY = y + Math.max(0, (height - OreUiPaint.minPillHeight) / 2);
            pillReserve = OreUiPaint.tagPill(
                canvas,
                pillX,
                pillY,
                OreUiPaint.minPillHeight,
                fittedPill,
                pillColor,
                palette
            ) + 6;
        }
        int titleAvail = Math.max(20, x + width - cursorX - pillReserve);
        Component fittedTitle = ChromeText.fit(canvas, header.title(), titleAvail);
        int ty = ChromeText.centeredY(y, height, canvas);
        int titleColor = header.pillTone() == OreUiRichTooltip.Tone.danger
                ? palette.ruleHardBan()
                : palette.textPrimary();
        ChromeText.draw(canvas, fittedTitle, cursorX, ty, titleColor);
    }

    private static int measureConstraintListWidth(OreUiRichTooltip.Block.ConstraintList list, @Nullable Font font) {
        int maxW = list.heading() != null && !list.heading().getString().isEmpty()
                ? textWidth(font, list.heading())
                : 0;
        int scrollReserve = list.isScrollable() ? gridScrollbarGap + gridScrollbarWidth : 0;
        for (OreUiRichTooltip.ConstraintRow row : list.rows()) {
            int rowW = 12;
            if (row.iconContent() != null || row.iconStack() != null) {
                rowW += 18;
            } else if (row.iconBadge() != null && !row.iconBadge().isEmpty()) {
                rowW += 13;
            }
            if (row.prefix() != null && !row.prefix().getString().isEmpty()) {
                rowW += textWidth(font, row.prefix()) + 4;
            }
            rowW += textWidth(font, row.label());
            if (row.value() != null && !row.value().getString().isEmpty()) {
                rowW += 12 + textWidth(font, row.value());
            }
            maxW = Math.max(maxW, rowW + scrollReserve);
        }
        return maxW;
    }

    private static int measureConstraintRowPrefixWidth(OreUiRichTooltip.ConstraintRow row, @Nullable Font font) {
        int left = row.strictAccent() ? 6 : 5;
        if (row.iconContent() != null || row.iconStack() != null) {
            left += 18;
        } else if (row.iconBadge() != null && !row.iconBadge().isEmpty()) {
            left += 13;
        }
        if (row.prefix() != null && !row.prefix().getString().isEmpty()) {
            left += textWidth(font, row.prefix()) + 4;
        }
        return left;
    }

    private static int measureConstraintRowHeight(
        OreUiRichTooltip.ConstraintRow row,
        @Nullable Font font,
        int rowW
    ) {
        int leftW = measureConstraintRowPrefixWidth(row, font);
        int availW = Math.max(40, rowW - leftW - 5);
        int labelW = textWidth(font, row.label());
        boolean hasVal = row.value() != null && !row.value().getString().isEmpty();
        if (!hasVal) {
            int lines = Math.max(1, wrapCount(font, row.label(), availW));
            return Math.max(constraintRowHeight, 6 + lines * 10);
        }
        int valW = textWidth(font, row.value());
        if (labelW + 8 + valW <= availW) {
            return constraintRowHeight;
        }
        int labelLines = Math.max(1, wrapCount(font, row.label(), availW));
        int valAvailW = Math.max(40, rowW - 14);
        int valLines = Math.max(1, wrapCount(font, row.value(), valAvailW));
        return Math.max(constraintRowHeight, 6 + labelLines * 10 + 1 + valLines * 10);
    }

    private static int measureConstraintListHeight(
        OreUiRichTooltip.Block.ConstraintList list,
        @Nullable Font font,
        int contentW
    ) {
        int headingH = list.heading() != null && !list.heading().getString().isEmpty() ? 11 : 0;
        int totalRows = list.rows().size();
        int visible = Math.min(list.maxVisible(), totalRows);
        if (visible <= 0) {
            return headingH;
        }
        int sbReserve = totalRows > visible ? gridScrollbarGap + gridScrollbarWidth : 0;
        int rowW = Math.max(24, contentW - sbReserve);
        int rowsH = 0;
        for (int i = 0; i < visible; i++) {
            if (i > 0) {
                rowsH += constraintRowGap;
            }
            rowsH += measureConstraintRowHeight(list.rows().get(i), font, rowW);
        }
        return headingH + rowsH + 2;
    }

    private static ConstraintListGeometry drawConstraintList(
        SceneCanvas canvas,
        OreUiRichTooltip.Block.ConstraintList list,
        int x,
        int y,
        int width,
        ConstraintListRenderState state,
        boolean pinned,
        CirrusPalette palette
    ) {
        int cursorY = y;
        if (list.heading() != null && !list.heading().getString().isEmpty()) {
            ChromeText.draw(canvas, list.heading(), x, cursorY, palette.textMuted());
            cursorY += 11;
        }
        Font font = ChromeText.font(canvas);
        int totalRows = list.rows().size();
        int visible = Math.min(list.maxVisible(), totalRows);
        boolean scrollable = totalRows > visible;
        int sbReserve = scrollable ? gridScrollbarGap + gridScrollbarWidth : 0;
        int rowW = Math.max(24, width - sbReserve);

        int[] rowTops = new int[totalRows];
        int[] rowHeights = new int[totalRows];
        int totalH = 0;
        int viewportH = 0;
        for (int i = 0; i < totalRows; i++) {
            rowTops[i] = totalH;
            int rh = measureConstraintRowHeight(list.rows().get(i), font, rowW);
            rowHeights[i] = rh;
            totalH += rh;
            if (i + 1 < totalRows) {
                totalH += constraintRowGap;
            }
            if (i < visible) {
                viewportH += rh;
                if (i + 1 < visible) {
                    viewportH += constraintRowGap;
                }
            }
        }
        int maxScrollPx = Math.max(0, totalH - viewportH);
        float clampedPx = Math.max(0f, Math.min(maxScrollPx, state.scrollOffsetPx()));

        Rect viewportRect = new Rect(x, cursorY, rowW, viewportH);
        Rect frameRect = new Rect(x, cursorY, width, viewportH);
        int hoveredRow = pinned ? state.hoveredRow() : -1;

        if (viewportH > 0) {
            canvas.pushClip(viewportRect.x(), viewportRect.y(), viewportRect.width(), viewportRect.height());
            try {
                for (int i = 0; i < totalRows; i++) {
                    int rh = rowHeights[i];
                    int ry = Math.round(cursorY + rowTops[i] - clampedPx);
                    if (ry + rh <= cursorY || ry >= cursorY + viewportH) {
                        continue;
                    }
                    OreUiRichTooltip.ConstraintRow row = list.rows().get(i);
                    boolean isHover = i == hoveredRow;
                    boolean strict = row.strictAccent();
                    int bg = isHover
                            ? OreUiPaint.withAlpha(palette.focusRing(), 0.18f)
                            : strict
                                    ? OreUiPaint.withAlpha(palette.focusRing(), 0.10f)
                                    : palette.recessedSurface();
                    int border = isHover
                            ? palette.focusRing()
                            : strict
                                    ? OreUiPaint.withAlpha(palette.focusRing(), 0.65f)
                                    : OreUiPaint.cardDivider(palette);
                    canvas.fill(x, ry, rowW, rh, bg);
                    canvas.strokeRect(x, ry, rowW, rh, border, 1);
                    if (strict) {
                        canvas.fill(x, ry, 2, rh, palette.focusRing());
                    }

                    int rx = x + (strict ? 6 : 5);
                    if (row.iconContent() != null && !row.iconContent().isEmpty()) {
                        PresentationContext iconCtx = PresentationContext.of(
                            DisplaySurface.slotList,
                            PresentationSide.neutral,
                            false,
                            row.iconContent().amount(),
                            row.iconContent().chance()
                        );
                        ContentPresentationRenderer.renderOnCanvas(
                            canvas,
                            row.iconContent(),
                            0,
                            rx,
                            ry + 3,
                            14,
                            14,
                            iconCtx,
                            false,
                            0f
                        );
                        rx += 18;
                    } else if (row.iconStack() != null && !row.iconStack().isEmpty()) {
                        CoPilotPaint.renderSlotItem(canvas, row.iconStack(), rx, ry + 3, 14, palette);
                        rx += 18;
                    } else if (row.iconBadge() != null && !row.iconBadge().isEmpty()) {
                        canvas.texture(row.iconBadge(), rx, ry + 5, 9, 9);
                        rx += 13;
                    }

                    int firstLineY = rh <= constraintRowHeight
                            ? ChromeText.centeredY(ry, rh, canvas)
                            : ry + 4;
                    if (row.prefix() != null && !row.prefix().getString().isEmpty()) {
                        ChromeText.draw(canvas, row.prefix(), rx, firstLineY, palette.focusRing());
                        rx += ChromeText.width(canvas, row.prefix()) + 4;
                    }

                    int rightEdge = x + rowW - 5;
                    int availW = Math.max(16, rightEdge - rx);
                    int labelColor = strict ? palette.focusRing() : palette.textPrimary();
                    Component val = row.value();
                    int labelW = ChromeText.width(canvas, row.label());

                    if (val == null || val.getString().isEmpty()) {
                        List<FormattedCharSequence> lines = splitLines(canvas, row.label(), availW);
                        int ly = lines.size() <= 1 ? firstLineY : ry + 4;
                        for (FormattedCharSequence seq : lines) {
                            canvas.drawString(seq, rx, ly, labelColor, false);
                            ly += 10;
                        }
                    } else if (labelW + 8 + ChromeText.width(canvas, val) <= availW) {
                        ChromeText.draw(canvas, row.label(), rx, firstLineY, labelColor);
                        ChromeText.drawRight(canvas, val, rightEdge, firstLineY, row.valueTone().resolve(palette));
                    } else {
                        List<FormattedCharSequence> labelLines = splitLines(canvas, row.label(), availW);
                        int ly = ry + 4;
                        for (FormattedCharSequence seq : labelLines) {
                            canvas.drawString(seq, rx, ly, labelColor, false);
                            ly += 10;
                        }
                        ly += 1;
                        int valX = x + (strict ? 8 : 7);
                        int valAvailW = Math.max(40, rightEdge - valX);
                        int valColor = row.valueTone().resolve(palette);
                        List<FormattedCharSequence> valLines = splitLines(canvas, val, valAvailW);
                        for (FormattedCharSequence seq : valLines) {
                            canvas.drawString(seq, valX, ly, valColor, false);
                            ly += 10;
                        }
                    }
                }
            } finally {
                canvas.popClip();
            }
        }

        Rect scrollbarRect = null;
        if (scrollable && viewportH > 0) {
            int sbX = x + rowW + gridScrollbarGap;
            scrollbarRect = new Rect(sbX, cursorY, gridScrollbarWidth, viewportH);
            OreUiPaint.scrollbarVertical(
                canvas,
                sbX,
                cursorY,
                gridScrollbarWidth,
                viewportH,
                clampedPx,
                maxScrollPx,
                visible,
                totalRows,
                palette,
                1.0f
            );
            boolean thumbActive = pinned && (state.scrollbarDragging() || state.scrollbarHovered());
            if (thumbActive) {
                canvas.strokeRect(sbX, cursorY, gridScrollbarWidth, viewportH, palette.focusRing(), 1);
            }
        }

        return new ConstraintListGeometry(
            frameRect,
            viewportRect,
            scrollbarRect,
            visible,
            totalRows,
            constraintRowPitch,
            maxScrollPx,
            rowTops,
            rowHeights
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
            Component more = Component.translatable(
                "cirrus.ui.workbench.tooltip.more_items",
                list.entries().size() - visible
            );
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
