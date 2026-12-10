package dev.vfyjxf.cirrus.content.ui.tooltip;

import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.InteractiveTooltipComponent;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Scrollable structured list for compound sub-conditions, intersection constraints, and
 * {@code DataComponentContent} key-value entries. Never truncates with {@code +N} chips.
 */
public final class ScrollableConstraintListTooltipComponent implements InteractiveTooltipComponent {

    public record Row(
        @Nullable VisualTexture icon,
        Component label,
        @Nullable Component value,
        boolean strictAccent
    ) {}

    public static final int maxVisibleRows = 6;
    private static final int rowHeight = 12;
    private static final int iconSize = 9;
    private static final int scrollbarWidth = 3;
    private static final int scrollbarGap = 5;
    private static final int keyValueGap = 8;

    private static final int labelColor = 0xFFD9E2F2;
    private static final int valueColor = 0xFF8C9BB0;
    private static final int strictValueColor = ContentOverlayVisuals.accentBlue;
    private static final int strictBg = 0x331A6ED8;
    private static final int strictBar = ContentOverlayVisuals.accentBlue;
    private static final int trackColor = 0x66161B22;

    private final List<Row> rows;
    private final int visibleRows;
    private int scrollOffset = 0;

    public ScrollableConstraintListTooltipComponent(List<Row> rows) {
        this.rows = List.copyOf(rows);
        this.visibleRows = Math.min(maxVisibleRows, this.rows.size());
    }

    public List<Row> rows() {
        return rows;
    }

    public int scrollOffset() {
        return scrollOffset;
    }

    public int maxScrollOffset() {
        return Math.max(0, rows.size() - visibleRows);
    }

    public boolean isScrollable() {
        return rows.size() > visibleRows;
    }

    @Override
    public boolean isInteractive() {
        return isScrollable();
    }

    @Override
    public int getHeight() {
        return visibleRows <= 0 ? 0 : visibleRows * rowHeight + 2;
    }

    @Override
    public int getWidth(Font font) {
        int maxW = 0;
        for (Row row : rows) {
            int w = row.strictAccent() ? 6 : 2;
            if (row.icon() != null && !row.icon().isEmpty()) {
                w += iconSize + 4;
            }
            w += font.width(row.label());
            if (row.value() != null && !row.value().getString().isEmpty()) {
                w += keyValueGap + font.width(row.value());
            }
            w += 4;
            if (w > maxW) {
                maxW = w;
            }
        }
        return isScrollable() ? (maxW + scrollbarGap + scrollbarWidth) : maxW;
    }

    @Override
    public boolean onScroll(double localX, double localY, double scrollX, double scrollY) {
        if (!isScrollable() || scrollY == 0.0d) {
            return false;
        }
        int delta = scrollY > 0.0d ? -1 : 1;
        scrollOffset = Math.max(0, Math.min(maxScrollOffset(), scrollOffset + delta));
        return true;
    }

    @Override
    public void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource buffer) {
        if (visibleRows <= 0) {
            return;
        }
        int contentW = getWidth(font) - (isScrollable() ? (scrollbarGap + scrollbarWidth) : 0);
        int end = Math.min(rows.size(), scrollOffset + visibleRows);
        for (int i = scrollOffset; i < end; i++) {
            Row row = rows.get(i);
            int ry = mouseY + 1 + (i - scrollOffset) * rowHeight;
            int tx = mouseX + (row.strictAccent() ? 5 : 2);
            if (row.icon() != null && !row.icon().isEmpty()) {
                tx += iconSize + 4;
            }
            font.drawInBatch(row.label(), tx, ry + 2, labelColor, true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
            if (row.value() != null && !row.value().getString().isEmpty()) {
                int vw = font.width(row.value());
                int vx = mouseX + contentW - vw - 2;
                int vc = row.strictAccent() ? strictValueColor : valueColor;
                font.drawInBatch(row.value(), vx, ry + 2, vc, true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
            }
        }
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        if (visibleRows <= 0) {
            return;
        }
        int contentW = getWidth(font) - (isScrollable() ? (scrollbarGap + scrollbarWidth) : 0);
        int end = Math.min(rows.size(), scrollOffset + visibleRows);
        for (int i = scrollOffset; i < end; i++) {
            Row row = rows.get(i);
            int ry = y + 1 + (i - scrollOffset) * rowHeight;
            if (row.strictAccent()) {
                graphics.fill(x, ry, x + contentW, ry + rowHeight - 1, strictBg);
                graphics.fill(x, ry, x + 2, ry + rowHeight - 1, strictBar);
            }
            if (row.icon() != null && !row.icon().isEmpty()) {
                int ix = x + (row.strictAccent() ? 5 : 2);
                row.icon().render(graphics, ix, ry + 1, iconSize, iconSize);
            }
        }
        if (isScrollable()) {
            int trackX = x + contentW + scrollbarGap;
            int trackY = y + 1;
            int trackH = visibleRows * rowHeight - 1;
            graphics.fill(trackX, trackY, trackX + scrollbarWidth, trackY + trackH, trackColor);
            int thumbH = Math.max(8, Math.round((float) trackH * visibleRows / rows.size()));
            int maxOff = Math.max(0, trackH - thumbH);
            int thumbY = trackY + (maxScrollOffset() > 0 ? Math.round((float) maxOff * scrollOffset / maxScrollOffset()) : 0);
            graphics.fill(trackX, thumbY, trackX + scrollbarWidth, thumbY + thumbH, strictBar);
        }
    }
}
