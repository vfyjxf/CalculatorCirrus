package dev.vfyjxf.cirrus.content.ui.tooltip;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.render.StackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import dev.vfyjxf.cirrus.internal.integration.jei.JeiPlanBookmarkBridge;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cloudlib.api.ui.tooltip.InteractiveTooltipComponent;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * Scrollable, Shift-pinnable interactive candidate grid for collection/logic {@code RecipeContent}
 * tooltips ({@code TagStackContent}, {@code StackListContent}, {@code TypedStackListContent},
 * {@code DifferenceComponent}, {@code IntersectionContent}).
 *
 * <p>Never truncates with {@code +N} chips: lists exceeding {@value #maxVisibleRows} rows render
 * a slim scrollbar and scroll smoothly via mouse wheel when pinned. Clicking a cell queries
 * recipes (left click) or uses (right click).
 */
public final class ScrollableCandidateGridTooltipComponent implements InteractiveTooltipComponent {

    public enum CellState {
        normal,
        active,
        excluded
    }

    public record CandidateEntry(ContentStack<?, ?> stack, CellState state) {}

    public static final int maxColumns = 7;
    public static final int maxVisibleRows = 3;
    private static final int cellSize = 18;
    private static final int cellGap = 2;
    private static final int step = cellSize + cellGap;
    private static final int scrollbarWidth = 3;
    private static final int scrollbarGap = 4;

    private static final int normalBg = 0xCC1B2029;
    private static final int normalBorder = 0x66404B5E;
    private static final int hoverBg = 0xDD273142;
    private static final int hoverBorder = 0xCC8CCFFF;
    private static final int activeBg = 0xCC1B2736;
    private static final int activeBorder = ContentOverlayVisuals.accentBlue;
    private static final int excludedBg = 0xDD2A1519;
    private static final int excludedBorder = 0xCCF87171;
    private static final int trackColor = 0x66161B22;
    private static final int thumbColor = ContentOverlayVisuals.accentBlue;

    private final List<CandidateEntry> entries;
    private final int columns;
    private final int totalRows;
    private final int visibleRows;
    private final BiConsumer<ContentStack<?, ?>, Integer> clickHandler;

    private int scrollRow = 0;
    private int hoveredIndex = -1;

    public ScrollableCandidateGridTooltipComponent(List<CandidateEntry> entries) {
        this(entries, ScrollableCandidateGridTooltipComponent::defaultClickAction);
    }

    public ScrollableCandidateGridTooltipComponent(
        List<CandidateEntry> entries,
        BiConsumer<ContentStack<?, ?>, Integer> clickHandler
    ) {
        this.entries = List.copyOf(entries);
        this.columns = Math.max(1, Math.min(maxColumns, this.entries.size()));
        this.totalRows = this.entries.isEmpty() ? 0 : (this.entries.size() + this.columns - 1) / this.columns;
        this.visibleRows = Math.min(maxVisibleRows, this.totalRows);
        this.clickHandler = clickHandler;
    }

    public List<CandidateEntry> entries() {
        return entries;
    }

    public int scrollRow() {
        return scrollRow;
    }

    public int maxScrollRow() {
        return Math.max(0, totalRows - visibleRows);
    }

    public boolean isScrollable() {
        return totalRows > visibleRows;
    }

    public int hoveredIndex() {
        return hoveredIndex;
    }

    @Override
    public boolean isInteractive() {
        return !entries.isEmpty();
    }

    @Override
    public boolean dismissesOnClick() {
        return true;
    }

    @Override
    public int getHeight() {
        if (visibleRows <= 0) {
            return 0;
        }
        return visibleRows * cellSize + (visibleRows - 1) * cellGap + 2;
    }

    @Override
    public int getWidth(Font font) {
        if (entries.isEmpty()) {
            return 0;
        }
        int gridW = columns * cellSize + (columns - 1) * cellGap;
        return isScrollable() ? (gridW + scrollbarGap + scrollbarWidth) : gridW;
    }

    @Override
    public boolean onScroll(double localX, double localY, double scrollX, double scrollY) {
        if (!isScrollable() || scrollY == 0.0d) {
            return false;
        }
        int delta = scrollY > 0.0d ? -1 : 1;
        int next = Math.max(0, Math.min(maxScrollRow(), scrollRow + delta));
        if (next == scrollRow) {
            return true;
        }
        scrollRow = next;
        hoveredIndex = indexAt(localX, localY);
        return true;
    }

    @Override
    public void onHover(double localX, double localY) {
        hoveredIndex = indexAt(localX, localY);
    }

    @Override
    public void onHoverExit() {
        hoveredIndex = -1;
    }

    @Override
    public boolean onClick(double localX, double localY, int button) {
        int idx = indexAt(localX, localY);
        if (idx < 0 || idx >= entries.size()) {
            return false;
        }
        ContentStack<?, ?> stack = entries.get(idx).stack();
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        clickHandler.accept(stack, button);
        return true;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Override
    public @Nullable Tooltip nestedTooltip(double localX, double localY) {
        int idx = indexAt(localX, localY);
        if (idx < 0 || idx >= entries.size()) {
            return null;
        }
        ContentStack<?, ?> stack = entries.get(idx).stack();
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        try {
            StackRenderer renderer = StackRenderer.getStackRenderer(stack);
            return renderer.getTooltip(stack, TooltipContext.create());
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        if (entries.isEmpty() || visibleRows <= 0) {
            return;
        }
        int startIndex = scrollRow * columns;
        int endIndex = Math.min(entries.size(), startIndex + visibleRows * columns);

        ContentRenderBatch.render(graphics, batch -> {
            for (int i = startIndex; i < endIndex; i++) {
                int rel = i - startIndex;
                int col = rel % columns;
                int row = rel / columns;
                int cx = x + col * step;
                int cy = y + 1 + row * step;
                CandidateEntry entry = entries.get(i);
                boolean hovered = (i == hoveredIndex);

                int bg = switch (entry.state()) {
                    case excluded -> excludedBg;
                    case active -> activeBg;
                    case normal -> hovered ? hoverBg : normalBg;
                };
                int border = switch (entry.state()) {
                    case excluded -> excludedBorder;
                    case active -> activeBorder;
                    case normal -> hovered ? hoverBorder : normalBorder;
                };

                batch.fill(RenderPass.underlay, cx, cy, cellSize, cellSize, border);
                batch.fill(RenderPass.underlay, cx + 1, cy + 1, cellSize - 2, cellSize - 2, bg);

                ContentStack<?, ?> stack = entry.stack();
                if (stack != null && !stack.isEmpty()) {
                    batch.submitStack(stack, cx + 1, cy + 1, 16, 16, RenderOptions.baseOnly);
                }

                if (entry.state() == CellState.excluded) {
                    batch.texture(
                        RenderPass.overlay,
                        CirrusTextures.Icon.ContentBadge.exclude,
                        cx + cellSize - 9,
                        cy,
                        9,
                        9,
                        0xFFFFFFFF
                    );
                }
            }
        });

        if (isScrollable()) {
            int gridW = columns * cellSize + (columns - 1) * cellGap;
            int trackX = x + gridW + scrollbarGap;
            int trackY = y + 1;
            int trackH = visibleRows * cellSize + (visibleRows - 1) * cellGap;
            graphics.fill(trackX, trackY, trackX + scrollbarWidth, trackY + trackH, trackColor);
            int thumbH = Math.max(8, Math.round((float) trackH * visibleRows / totalRows));
            int maxOffset = Math.max(0, trackH - thumbH);
            int thumbY = trackY + (maxScrollRow() > 0 ? Math.round((float) maxOffset * scrollRow / maxScrollRow()) : 0);
            graphics.fill(trackX, thumbY, trackX + scrollbarWidth, thumbY + thumbH, thumbColor);
        }
    }

    private int indexAt(double localX, double localY) {
        if (entries.isEmpty() || localX < 0 || localY < 1) {
            return -1;
        }
        int col = (int) (localX / step);
        int row = (int) ((localY - 1) / step);
        if (col < 0 || col >= columns || row < 0 || row >= visibleRows) {
            return -1;
        }
        double inCellX = localX - col * step;
        double inCellY = (localY - 1) - row * step;
        if (inCellX > cellSize || inCellY > cellSize) {
            return -1;
        }
        int idx = (scrollRow + row) * columns + col;
        return idx < entries.size() ? idx : -1;
    }

    private static void defaultClickAction(ContentStack<?, ?> stack, int button) {
        if (button == 1) {
            JeiPlanBookmarkBridge.showUsesFor(stack.key());
        } else if (button == 0) {
            JeiPlanBookmarkBridge.showRecipesFor(stack.key());
        }
    }
}
