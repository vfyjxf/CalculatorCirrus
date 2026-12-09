package dev.vfyjxf.cirrus.content.ui.tooltip;

import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Compact KV metrics + slim 3px accent progress bar for {@code DurabilityContent},
 * {@code EnergyToolContent}, and probabilistic {@code Chance} extra blocks.
 */
public final class MeterProgressTooltipComponent implements ClientTooltipComponent {

    public record MetricRow(Component label, Component value, boolean accentValue) {}

    private static final int rowHeight = 11;
    private static final int barHeight = 3;
    private static final int minWidth = 116;
    private static final int labelColor = 0xFF8C9BB0;
    private static final int valueColor = 0xFFF2F6FC;
    private static final int trackColor = 0xCC1B2029;
    private static final int trackBorder = 0x66364152;

    private final List<MetricRow> rows;
    private final float progress;
    private final boolean alert;

    public MeterProgressTooltipComponent(List<MetricRow> rows, float progress, boolean alert) {
        this.rows = List.copyOf(rows);
        this.progress = Math.max(0.0f, Math.min(1.0f, progress));
        this.alert = alert;
    }

    public List<MetricRow> rows() {
        return rows;
    }

    public float progress() {
        return progress;
    }

    public boolean alert() {
        return alert;
    }

    @Override
    public int getHeight() {
        return rows.size() * rowHeight + barHeight + 4;
    }

    @Override
    public int getWidth(Font font) {
        int maxW = minWidth;
        for (MetricRow row : rows) {
            int w = font.width(row.label()) + 12 + font.width(row.value());
            if (w > maxW) {
                maxW = w;
            }
        }
        return maxW;
    }

    @Override
    public void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource buffer) {
        int totalW = getWidth(font);
        int accent = alert ? ContentOverlayVisuals.alertRed : ContentOverlayVisuals.accentBlue;
        for (int i = 0; i < rows.size(); i++) {
            MetricRow row = rows.get(i);
            int ry = mouseY + i * rowHeight + 1;
            font.drawInBatch(row.label(), mouseX, ry, labelColor, true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
            int vw = font.width(row.value());
            int vc = row.accentValue() ? accent : valueColor;
            font.drawInBatch(row.value(), mouseX + totalW - vw, ry, vc, true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
        }
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        int totalW = getWidth(font);
        int by = y + rows.size() * rowHeight + 2;
        graphics.fill(x, by, x + totalW, by + barHeight, trackColor);
        graphics.fill(x, by, x + totalW, by + 1, trackBorder);
        int fillW = progress <= 0.0f ? 0 : Math.max(2, Math.round(totalW * progress));
        int fillColor = alert ? ContentOverlayVisuals.alertRed : ContentOverlayVisuals.accentBlue;
        if (fillW > 0) {
            graphics.fill(x, by, x + fillW, by + barHeight, fillColor);
        }
    }
}
