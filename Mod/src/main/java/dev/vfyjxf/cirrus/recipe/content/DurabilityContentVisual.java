package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.Locale;

/**
 * Unified JEI × OreUI slot presentation for {@link DurabilityContent}:
 * top-left 9×9 diagonal pickaxe badge and clean unboxed shadowed bottom-right {@code -N} cost
 * text (accent blue normally, alert red when the recipe consumes the entire tool).
 */
public final class DurabilityContentVisual {

    private static final int countText = 0xFFFFFFFF;

    private DurabilityContentVisual() {}

    /**
     * Compact durability cost text rendered inside a slot corner (e.g. {@code -1}, {@code -4}, {@code -1.2K}).
     */
    public static String formatCompactCost(int durabilityCost) {
        if (durabilityCost < 1_000) {
            return "-" + durabilityCost;
        }
        if (durabilityCost < 1_000_000) {
            return "-" + formatScaled(durabilityCost, 1_000.0, "K");
        }
        return "-" + formatScaled(durabilityCost, 1_000_000.0, "M");
    }

    /**
     * Retained for call-site compatibility; the redesigned durability badge no longer draws
     * behind-icon corner brackets.
     */
    public static void submitUnderlay(
        ContentRenderBatch batch,
        DurabilityContent content,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        // Intentionally empty: clean slot surface with 9×9 top-left pickaxe badge in overlay pass.
    }

    /**
     * Submits the 9×9 top-left pickaxe badge, bottom-right {@code -N} durability cost, and optional
     * top-right {@code ×N} tool count when {@code amount > 1}.
     */
    public static void submitOverlay(
        ContentRenderBatch batch,
        DurabilityContent content,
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
            CirrusTextures.Icon.ContentBadge.durability,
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
        String text = formatCompactCost(content.durabilityCost());

        int rawW = font != null ? Math.max(1, font.width(text)) : Math.max(1, text.length() * 6);
        float preferred = text.length() <= 2 ? 0.72f : (text.length() == 3 ? 0.62f : 0.52f);
        float scale = Math.max(0.45f, Math.min(preferred, (width - 2.0f) / rawW));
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

    private static String formatScaled(int value, double unit, String suffix) {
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
