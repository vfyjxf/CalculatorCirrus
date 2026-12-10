package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.Locale;

/**
 * Unified JEI × OreUI slot presentation for {@link EnergyToolContent}:
 * top-left 9×9 lightning bolt badge and clean unboxed shadowed bottom-right {@code -N} energy
 * cost text (accent blue normally, alert red when the recipe drains the full charge).
 */
public final class EnergyToolContentVisual {

    private static final int countText = 0xFFFFFFFF;

    private EnergyToolContentVisual() {}

    public static String formatCompactCost(long energyCost) {
        if (energyCost < 1_000L) {
            return "-" + energyCost;
        }
        if (energyCost < 1_000_000L) {
            return "-" + formatScaled(energyCost, 1_000.0, "K");
        }
        if (energyCost < 1_000_000_000L) {
            return "-" + formatScaled(energyCost, 1_000_000.0, "M");
        }
        return "-" + formatScaled(energyCost, 1_000_000_000.0, "G");
    }

    /**
     * Retained for call-site compatibility; the redesigned energy badge no longer draws
     * behind-icon corner brackets.
     */
    public static void submitUnderlay(
        ContentRenderBatch batch,
        EnergyToolContent content,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        // Intentionally empty: clean slot surface with 9×9 top-left lightning badge in overlay pass.
    }

    public static void submitOverlay(
        ContentRenderBatch batch,
        EnergyToolContent content,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        if (width < 10 || height < 10) {
            return;
        }
        ContentOverlayVisuals.submitCornerBadge(
            batch,
            CirrusTextures.Icon.ContentBadge.energy,
            x,
            y,
            tintColor
        );

        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;

        boolean whole = content.consumesWholeTool();
        int ink = RenderOptions.multiplyColor(
            whole ? ContentOverlayVisuals.alertRed : ContentOverlayVisuals.accentBlue,
            tintColor
        );
        String text = formatCompactCost(content.energyCost());

        int rawW = font != null ? Math.max(1, font.width(text)) : Math.max(1, text.length() * 6);
        float preferred = text.length() <= 2 ? 0.72f : (text.length() == 3 ? 0.62f : 0.52f);
        float scale = Math.max(0.42f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;

        float tx = x + width - 0.5f - scaledW;
        float ty = y + height - 1.0f - scaledH;
        batch.textScaled(text, tx, ty, scale, ink, true);

        if (content.amount() > 1L) {
            String countStr = "\u00d7" + content.amount();
            int countInk = RenderOptions.multiplyColor(countText, tintColor);
            ContentOverlayVisuals.submitTopRightText(batch, countStr, x, y, width, height, countInk);
        }
    }

    private static String formatScaled(long value, double unit, String suffix) {
        double scaled = value / unit;
        if (scaled < 10.0) {
            long tenths = Math.round(scaled * 10.0);
            if (tenths % 10L == 0L) {
                return (tenths / 10L) + suffix;
            }
            return String.format(Locale.ROOT, "%.1f%s", tenths / 10.0, suffix);
        }
        return Math.round(scaled) + suffix;
    }
}
