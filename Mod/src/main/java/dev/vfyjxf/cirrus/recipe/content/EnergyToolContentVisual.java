package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.Locale;

/**
 * Dedicated OreUI slot presentation for {@link EnergyToolContent}:
 * submits a cool electric-cyan requirement frame into {@link RenderPass#underlay} behind the tool
 * sprite and a crisp bottom-right {@code -N FE} energy-cost badge into {@link RenderPass#overlay}
 * and {@link RenderPass#text}.
 */
public final class EnergyToolContentVisual {

    private static final int cyanAccent = 0xFF39C5E6;
    private static final int cyanBracket = 0xB839C5E6;
    private static final int cyanText = 0xFF8BE9FD;

    private static final int consumeAllAccent = 0xFFE06452;
    private static final int consumeAllBracket = 0xB8E06452;
    private static final int consumeAllText = 0xFFFF9B8C;

    private static final int outerInk = 0xE60E1117;
    private static final int badgePlateBg = 0xE6222834;
    private static final int countText = 0xFFF2F6FC;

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

    public static void submitUnderlay(
        ContentRenderBatch batch,
        EnergyToolContent content,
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
        int bracket = RenderOptions.multiplyColor(whole ? consumeAllBracket : cyanBracket, tintColor);

        int arm = Math.max(2, Math.min(3, width / 5));
        batch.fill(RenderPass.underlay, x, y, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x, y, 1, arm, bracket);
        batch.fill(RenderPass.underlay, x + width - arm, y, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x + width - 1, y, 1, arm, bracket);
        batch.fill(RenderPass.underlay, x, y + height - 1, arm, 1, bracket);
        batch.fill(RenderPass.underlay, x, y + height - arm, 1, arm, bracket);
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
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;

        boolean whole = content.consumesWholeTool();
        int accent = RenderOptions.multiplyColor(whole ? consumeAllAccent : cyanAccent, tintColor);
        int ink = RenderOptions.multiplyColor(whole ? consumeAllText : cyanText, tintColor);
        int plate = RenderOptions.multiplyColor(badgePlateBg, tintColor);
        String text = formatCompactCost(content.energyCost());

        int rawW = font != null ? Math.max(1, font.width(text)) : Math.max(1, text.length() * 6);
        float preferred = text.length() <= 2 ? 0.72f : (text.length() == 3 ? 0.62f : 0.52f);
        float scale = Math.max(0.42f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;

        float tx = x + width - 0.5f - scaledW;
        float ty = y + height - 1.5f - scaledH;
        int bgX = Math.max(x, (int) Math.floor(tx - 1.0f));
        int bgY = Math.max(y, (int) Math.floor(ty - 0.5f));
        int bgRight = x + width;
        int bgBottom = y + height;

        if (bgRight > bgX && bgBottom > bgY) {
            int borderInk = RenderOptions.multiplyColor(outerInk, tintColor);
            batch.fill(RenderPass.overlay, bgX, bgY, bgRight - bgX, bgBottom - bgY, borderInk);
            if (bgRight - bgX > 2 && bgBottom - bgY > 2) {
                batch.fill(RenderPass.overlay, bgX + 1, bgY + 1, bgRight - bgX - 2, bgBottom - bgY - 2, plate);
            }
            batch.fill(RenderPass.overlay, bgX, bgBottom - 1, bgRight - bgX, 1, accent);
        }
        batch.textScaled(text, tx, ty, scale, ink, true);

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
