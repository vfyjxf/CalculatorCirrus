package dev.vfyjxf.cirrus.ui.workbench.paint;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.OreUiTextures;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * Minecraft-native in-slot item count formatter and scaled corner overlay supporting values up to trillions.
 */
public final class OreUiSlotAmount {

    private OreUiSlotAmount() {}

    /**
     * Formats an item count for display inside a slot; counts of 1 or less return empty string like vanilla Minecraft.
     */
    public static String format(long amount) {
        if (amount <= 1L) {
            return "";
        }
        if (amount < 1_000L) {
            return Long.toString(amount);
        }
        if (amount < 1_000_000L) {
            return formatScaled(amount, 1_000.0, "K");
        }
        if (amount < 1_000_000_000L) {
            return formatScaled(amount, 1_000_000.0, "M");
        }
        if (amount < 1_000_000_000_000L) {
            return formatScaled(amount, 1_000_000_000.0, "G");
        }
        return formatScaled(amount, 1_000_000_000_000.0, "T");
    }

    public static String format(@Nullable ComponentStackKey resource, long amount) {
        if (WorkbenchFormatters.isFluid(resource)) {
            return formatFluid(amount);
        }
        return format(amount);
    }

    public static String format(@Nullable ContentStack<?, ?> stack, long amount) {
        if (WorkbenchFormatters.isFluid(stack)) {
            return formatFluid(amount);
        }
        return format(amount);
    }

    public static String formatFluid(long millibuckets) {
        if (millibuckets <= 0L) {
            return "";
        }
        return WorkbenchFormatters.formatFluidAmount(millibuckets);
    }

    /**
     * Parses a count or fluid label such as "×32", "1.5K", "500mB", "1.5B", or "2kB" into its raw amount
     * (items for counts, millibuckets for fluids), returning 0 when non-numeric.
     */
    public static long parseCount(@Nullable String label) {
        if (label == null || label.isBlank()) {
            return 0L;
        }
        String trimmed = label.trim();
        if (trimmed.startsWith("\u00d7") || trimmed.startsWith("x") || trimmed.startsWith("X")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return 0L;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        double mult = 1.0;
        if (upper.endsWith("MB") && trimmed.endsWith("mB")) {
            mult = 1.0;
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else if (upper.endsWith("TB")) {
            mult = 1_000_000_000_000_000.0;
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else if (upper.endsWith("GB")) {
            mult = 1_000_000_000_000.0;
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else if (upper.endsWith("MB")) {
            mult = 1_000_000_000.0;
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else if (upper.endsWith("KB")) {
            mult = 1_000_000.0;
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else {
            char last = upper.charAt(upper.length() - 1);
            if (last == 'B') {
                mult = 1_000.0;
                trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
            } else if (last == 'K') {
                mult = 1_000.0;
                trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
            } else if (last == 'M') {
                mult = 1_000_000.0;
                trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
            } else if (last == 'G') {
                mult = 1_000_000_000.0;
                trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
            } else if (last == 'T') {
                mult = 1_000_000_000_000.0;
                trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
            }
        }
        try {
            return Math.round(Double.parseDouble(trimmed) * mult);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    /**
     * Renders a recessed OreUI item slot, centered item sprite, and native bottom-right count overlay when amount > 1
     * (or fluid volume overlay when resource is a fluid).
     */
    public static void drawSlot(
        SceneCanvas canvas,
        @Nullable ComponentStackKey resource,
        long amount,
        int x,
        int y,
        int slotSize,
        CirrusPalette palette
    ) {
        ContentStack<?, ?> stack = resource == null ? null : CoPilotPaint.stackOf(resource, 1L);
        if (canvas == null || slotSize <= 0) {
            return;
        }
        OreUiPaint.slot(canvas, x, y, slotSize, palette);
        int iconSize = Math.max(8, slotSize - 2);
        int pad = Math.max(1, (slotSize - iconSize) / 2);
        if (stack != null && !stack.isEmpty()) {
            CoPilotPaint.renderStackBase(canvas, stack, x + pad, y + pad, iconSize);
        }
        drawInSlot(canvas, resource, x, y, slotSize, amount, palette);
    }

    public static void drawSlot(
        SceneCanvas canvas,
        @Nullable ContentStack<?, ?> stack,
        long amount,
        int x,
        int y,
        int slotSize,
        CirrusPalette palette
    ) {
        if (canvas == null || slotSize <= 0) {
            return;
        }
        OreUiPaint.slot(canvas, x, y, slotSize, palette);
        int iconSize = Math.max(8, slotSize - 2);
        int pad = Math.max(1, (slotSize - iconSize) / 2);
        if (stack != null && !stack.isEmpty()) {
            CoPilotPaint.renderStackBase(canvas, stack, x + pad, y + pad, iconSize);
        }
        drawInSlot(canvas, stack, x, y, slotSize, amount, palette);
    }

    /**
     * Renders a compact, dynamically scaled count badge tucked cleanly in the bottom-right corner of a slot.
     */
    public static void drawInSlot(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotSize,
        long amount,
        CirrusPalette palette
    ) {
        drawInSlotText(canvas, slotX, slotY, slotSize, format(amount), tierColor(false, amount, palette), palette);
    }

    public static void drawInSlot(
        SceneCanvas canvas,
        @Nullable ComponentStackKey resource,
        int slotX,
        int slotY,
        int slotSize,
        long amount,
        CirrusPalette palette
    ) {
        boolean fluid = WorkbenchFormatters.isFluid(resource);
        drawInSlotText(
            canvas,
            slotX,
            slotY,
            slotSize,
            fluid ? formatFluid(amount) : format(amount),
            tierColor(fluid, amount, palette),
            palette
        );
    }

    public static void drawInSlot(
        SceneCanvas canvas,
        @Nullable ContentStack<?, ?> stack,
        int slotX,
        int slotY,
        int slotSize,
        long amount,
        CirrusPalette palette
    ) {
        boolean fluid = WorkbenchFormatters.isFluid(stack);
        drawInSlotText(
            canvas,
            slotX,
            slotY,
            slotSize,
            fluid ? formatFluid(amount) : format(amount),
            tierColor(fluid, amount, palette),
            palette
        );
    }

    private static void drawInSlotText(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotSize,
        String text,
        int ink,
        CirrusPalette palette
    ) {
        if (text.isEmpty() || canvas == null || slotSize < 12) {
            return;
        }
        Font font = canvas.font();
        int rawW = Math.max(1, font.width(text));
        int rawH = 8;
        float preferredScale = preferredScale(slotSize, text.length());
        float maxW = Math.max(6f, slotSize - 2.5f);
        float scale = Math.min(preferredScale, maxW / rawW);
        scale = Math.max(0.48f, scale);

        float scaledW = rawW * scale;
        float scaledH = rawH * scale;
        float tx = slotX + slotSize - 1.5f - scaledW;
        float ty = slotY + slotSize - 1.5f - scaledH;

        canvas.pushTransform();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        try {
            drawAdaptiveText(canvas, text, ink, palette);
        } finally {
            canvas.popTransform();
        }
    }

    private static float preferredScale(int slotSize, int len) {
        if (slotSize <= 14) {
            return len <= 2 ? 0.62f : 0.52f;
        }
        if (slotSize <= 18) {
            if (len <= 2) {
                return 0.78f;
            }
            return len == 3 ? 0.66f : 0.58f;
        }
        if (len <= 2) {
            return 0.86f;
        }
        return len == 3 ? 0.74f : 0.64f;
    }

    /**
     * Deep dark scrim used behind text rendered directly over 3D item/fluid sprites so contrast stays crisp
     * on both dark and light themes (even over bright white items like iron blocks).
     */
    public static int slotScrimColor(float alpha) {
        return OreUiPaint.withAlpha(OreUiTextures.Dark.outerInk, alpha);
    }

    /**
     * Luminous on-dark accent used for "+N" extra-output badges rendered over item sprites.
     */
    public static int overflowBadgeColor() {
        return overflowBadgeColor(CirrusPalette.obsidianBlueprint);
    }

    public static int overflowBadgeColor(CirrusPalette palette) {
        return OreUiPaint.isDark(palette) ? CirrusPalette.slotCyanInkDark : CirrusPalette.slotCyanInkLight;
    }

    /**
     * Renders a compact corner badge inside an item slot without any heavy black backing box.
     */
    public static void drawCornerBadge(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotSize,
        String label,
        int ink,
        boolean topLeft
    ) {
        drawCornerBadge(canvas, slotX, slotY, slotSize, label, ink, topLeft, CirrusPalette.obsidianBlueprint);
    }

    public static void drawCornerBadge(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotSize,
        String label,
        int ink,
        boolean topLeft,
        CirrusPalette palette
    ) {
        if (label == null || label.isEmpty() || canvas == null || slotSize < 12) {
            return;
        }
        Font font = canvas.font();
        int rawW = Math.max(1, font.width(label));
        int rawH = 8;
        float preferredScale = preferredScale(slotSize, label.length());
        float maxW = Math.max(6f, slotSize - 2.5f);
        float scale = Math.max(0.48f, Math.min(preferredScale, maxW / rawW));
        float scaledW = rawW * scale;
        float scaledH = rawH * scale;
        float tx = topLeft ? slotX + 1.5f : slotX + slotSize - 1.5f - scaledW;
        float ty = topLeft ? slotY + 1.2f : slotY + slotSize - 1.5f - scaledH;

        canvas.pushTransform();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        try {
            drawAdaptiveText(canvas, label, ink, palette);
        } finally {
            canvas.popTransform();
        }
    }

    /**
     * Scheme 6 (Dual-Adaptive Ink): dark theme uses clean drop-shadowed bright ink;
     * light theme uses crisp deep ink with a subtle bright 1px halo so digits read cleanly over any item without a black box.
     */
    public static void drawAdaptiveText(SceneCanvas canvas, String text, int ink, CirrusPalette palette) {
        if (OreUiPaint.isDark(palette)) {
            canvas.drawString(text, 0, 0, ink, true);
            return;
        }
        int halo = 0xE6F1F5F9;
        canvas.drawString(text, -1, 0, halo, false);
        canvas.drawString(text, 1, 0, halo, false);
        canvas.drawString(text, 0, -1, halo, false);
        canvas.drawString(text, 0, 1, halo, false);
        canvas.drawString(text, 0, 0, ink, false);
    }

    public static void drawAdaptiveText(GuiGraphics graphics, Font font, String text, int ink, CirrusPalette palette) {
        if (OreUiPaint.isDark(palette)) {
            graphics.drawString(font, text, 0, 0, ink, true);
            return;
        }
        int halo = 0xE6F1F5F9;
        graphics.drawString(font, text, -1, 0, halo, false);
        graphics.drawString(font, text, 1, 0, halo, false);
        graphics.drawString(font, text, 0, -1, halo, false);
        graphics.drawString(font, text, 0, 1, halo, false);
        graphics.drawString(font, text, 0, 0, ink, false);
    }

    public static int tierColor(long amount, CirrusPalette palette) {
        return tierColor(false, amount, palette);
    }

    public static int tierColor(@Nullable ComponentStackKey resource, long amount, CirrusPalette palette) {
        return tierColor(WorkbenchFormatters.isFluid(resource), amount, palette);
    }

    public static int tierColor(boolean fluid, long amount, CirrusPalette palette) {
        boolean dark = OreUiPaint.isDark(palette);
        long effective = fluid ? amount / WorkbenchFormatters.millibucketsPerBucket : amount;
        if (effective >= 1_000_000L) {
            return dark ? CirrusPalette.slotCyanInkDark : CirrusPalette.slotCyanInkLight;
        }
        if (effective >= 1_000L) {
            return dark ? CirrusPalette.slotAmberInkDark : CirrusPalette.slotAmberInkLight;
        }
        return dark ? CirrusPalette.slotNeutralInkDark : CirrusPalette.slotNeutralInkLight;
    }

    public static int readyCountColor() {
        return readyCountColor(CirrusPalette.obsidianBlueprint);
    }

    public static int readyCountColor(CirrusPalette palette) {
        return OreUiPaint.isDark(palette) ? CirrusPalette.slotGreenInkDark : CirrusPalette.slotGreenInkLight;
    }

    public static int missingCountColor() {
        return missingCountColor(CirrusPalette.obsidianBlueprint);
    }

    public static int missingCountColor(CirrusPalette palette) {
        return OreUiPaint.isDark(palette) ? CirrusPalette.slotRedInkDark : CirrusPalette.slotRedInkLight;
    }

    private static String formatScaled(long amount, double unit, String suffix) {
        double scaled = amount / unit;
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
