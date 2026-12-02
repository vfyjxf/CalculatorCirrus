package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.Locale;

/**
 * Dedicated OreUI slot presentation for {@link DurabilityContent}:
 * submits a subtle warm-amber durability requirement frame into {@link RenderPass#underlay} behind
 * the clean tool sprite and a crisp bottom-right {@code -N} durability-cost badge (plus top-right
 * {@code ×N} when multiple tools are required) into {@link RenderPass#overlay} and
 * {@link RenderPass#text} without forcing any mid-batch flush.
 */
public final class DurabilityContentVisual {

    private static final int amberAccent = 0xFFE6A832;
    private static final int amberWash = 0x22E6A832;
    private static final int amberBracket = 0xDDE6A832;
    private static final int amberText = 0xFFFFD166;

    private static final int consumeAllAccent = 0xFFE06452;
    private static final int consumeAllWash = 0x26E06452;
    private static final int consumeAllBracket = 0xDDE06452;
    private static final int consumeAllText = 0xFFFF9B8C;

    private static final int badgePlateBg = 0xDC11151B;
    private static final int countText = 0xFFF2F6FC;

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
     * Submits the behind-icon durability requirement wash and crisp OreUI corner brackets into
     * {@link RenderPass#underlay}.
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
        if (width < 8 || height < 8) {
            return;
        }
        boolean whole = content.consumesWholeTool();
        int wash = RenderOptions.multiplyColor(whole ? consumeAllWash : amberWash, tintColor);
        int bracket = RenderOptions.multiplyColor(whole ? consumeAllBracket : amberBracket, tintColor);

        batch.fill(RenderPass.underlay, x, y, width, height, wash);

        int arm = Math.max(2, Math.min(4, width / 4));
        // Top-left L-bracket
        batch.fill(RenderPass.underlay, x, y, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x, y, 1, arm, bracket);
        // Top-right L-bracket
        batch.fill(RenderPass.underlay, x + width - arm, y, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x + width - 1, y, 1, arm, bracket);
        // Bottom-left L-bracket (bottom-right is owned by the -N cost badge)
        batch.fill(RenderPass.underlay, x, y + height - 1, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x, y + height - arm, 1, arm, bracket);
    }

    /**
     * Submits the foreground {@code -N} durability-cost badge (and optional top-right tool count
     * when {@code amount > 1}) into {@link RenderPass#overlay} and {@link RenderPass#text}.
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
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;

        boolean whole = content.consumesWholeTool();
        int accent = RenderOptions.multiplyColor(whole ? consumeAllAccent : amberAccent, tintColor);
        int ink = RenderOptions.multiplyColor(whole ? consumeAllText : amberText, tintColor);
        int plate = RenderOptions.multiplyColor(badgePlateBg, tintColor);
        String text = formatCompactCost(content.durabilityCost());

        int rawW = font != null ? Math.max(1, font.width(text)) : Math.max(1, text.length() * 6);
        float preferred = text.length() <= 2 ? 0.72f : (text.length() == 3 ? 0.62f : 0.52f);
        float scale = Math.max(0.45f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;

        float tx = x + width - 0.5f - scaledW;
        float ty = y + height - 1.5f - scaledH;
        int bgX = Math.max(x, (int) Math.floor(tx - 1.0f));
        int bgY = Math.max(y, (int) Math.floor(ty - 0.5f));
        int bgRight = x + width;
        int bgBottom = y + height;

        if (bgRight > bgX && bgBottom > bgY) {
            batch.fill(RenderPass.overlay, bgX, bgY, bgRight - bgX, bgBottom - bgY, plate);
            batch.fill(RenderPass.overlay, bgX, bgBottom - 1, bgRight - bgX, 1, accent);
        }
        batch.textScaled(text, tx, ty, scale, ink, true);

        // When multiple tools are simultaneously required, tuck the stack count into top-right so it never clashes with -N.
        if (content.amount() > 1L) {
            String countStr = "\u00d7" + content.amount();
            int cRawW = font != null ? Math.max(1, font.width(countStr)) : Math.max(1, countStr.length() * 6);
            float cScale = Math.max(0.42f, Math.min(0.56f, (width - 3.0f) / cRawW));
            float cScaledW = cRawW * cScale;
            float cScaledH = 8.0f * cScale;
            float cx = x + width - 0.5f - cScaledW;
            float cy = y + 0.5f;
            int cBgX = Math.max(x, (int) Math.floor(cx - 1.0f));
            int cBgBottom = Math.min(y + height, (int) Math.ceil(cy + cScaledH + 0.5f));
            if (bgRight > cBgX && cBgBottom > y) {
                batch.fill(RenderPass.overlay, cBgX, y, bgRight - cBgX, cBgBottom - y, plate);
            }
            int countInk = RenderOptions.multiplyColor(countText, tintColor);
            batch.textScaled(countStr, cx, cy, cScale, countInk, true);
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
