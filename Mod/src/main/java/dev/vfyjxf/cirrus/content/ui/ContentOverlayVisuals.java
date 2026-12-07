package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * Reusable batch-native {@link ContentPresentation.OverlayRenderer} primitives for slot badges,
 * corner markers, empty placeholders, and accent strips.
 *
 * <p>All primitives submit exclusively into {@link ContentRenderBatch} passes ({@link RenderPass#underlay},
 * {@link RenderPass#overlay}, {@link RenderPass#text}) so heterogeneous cells render in one batch
 * with zero mid-batch flushes and work identically on {@code SceneCanvas} and {@code GuiGraphics}.
 */
@ApiStatus.Internal
public final class ContentOverlayVisuals {

    private static final int plateBg = 0xD811151B;
    private static final int tagAccent = 0xFF66D9EF;
    private static final int tagText = 0xFFB8F2FF;
    private static final int multiAccent = 0xFFA79BFF;
    private static final int multiText = 0xFFE3DEFF;
    private static final int mixedAccent = 0xFF6CE5C6;
    private static final int mixedText = 0xFFD2FFF3;
    private static final int fluidAccent = 0xFF4FC3F7;
    private static final int strictCompAccent = 0xFFF2B652;
    private static final int strictCompText = 0xFFFFE09E;
    private static final int partialCompAccent = 0xFFC59BFF;
    private static final int partialCompText = 0xFFEBDBFF;
    private static final int intersectAccent = 0xFF66D19E;
    private static final int intersectText = 0xFFC8FFE4;
    private static final int differenceAccent = 0xFFE57373;
    private static final int differenceText = 0xFFFFC2C2;
    private static final int customAccent = 0xFFB0BEC5;
    private static final int customText = 0xFFE6EEF2;
    private static final int chanceAccent = 0xFFFFC857;
    private static final int chanceText = 0xFFFFE4A3;

    private ContentOverlayVisuals() {}

    public static ContentPresentation.OverlayRenderer tagBadge(boolean emptyTag) {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (emptyTag) {
                submitCenterGlyph(batch, "#", x, y, width, height, tagAccent, tagText);
                return;
            }
            submitTopLeftBadge(batch, "#", x, y, width, height, tagAccent, tagText);
        };
    }

    public static ContentPresentation.OverlayRenderer candidateCountBadge(int count, boolean heterogeneous) {
        String label = count > 99 ? "99+" : String.valueOf(count);
        int accent = heterogeneous ? mixedAccent : multiAccent;
        int ink = heterogeneous ? mixedText : multiText;
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (count <= 1) {
                return;
            }
            submitTopLeftBadge(batch, label, x, y, width, height, accent, ink);
            if (heterogeneous && width >= 10 && height >= 10) {
                batch.fill(RenderPass.overlay, x, y + height - 1, width, 1, accent);
            }
        };
    }

    public static ContentPresentation.OverlayRenderer fluidContainerStrip() {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 8 || height < 8) {
                return;
            }
            batch.fill(RenderPass.underlay, x, y, width, height, 0x1E4FC3F7);
            batch.fill(RenderPass.overlay, x, y + height - 2, width, 2, fluidAccent);
            submitTopLeftBadge(batch, "~", x, y, width, height, fluidAccent, 0xFFD6F4FF);
        };
    }

    public static ContentPresentation.OverlayRenderer dataComponentBadge(boolean strict) {
        int accent = strict ? strictCompAccent : partialCompAccent;
        int ink = strict ? strictCompText : partialCompText;
        String glyph = strict ? "*" : "+";
        return (batch, content, x, y, width, height, context, hovered) -> submitTopLeftBadge(
            batch,
            glyph,
            x,
            y,
            width,
            height,
            accent,
            ink
        );
    }

    public static ContentPresentation.OverlayRenderer intersectionBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> submitTopLeftBadge(
            batch,
            "&",
            x,
            y,
            width,
            height,
            intersectAccent,
            intersectText
        );
    }

    public static ContentPresentation.OverlayRenderer differenceBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> submitTopLeftBadge(
            batch,
            "!",
            x,
            y,
            width,
            height,
            differenceAccent,
            differenceText
        );
    }

    public static ContentPresentation.OverlayRenderer fallbackComplexBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> submitTopLeftBadge(
            batch,
            "?",
            x,
            y,
            width,
            height,
            customAccent,
            customText
        );
    }

    public static ContentPresentation.OverlayRenderer chanceBadge(double chance) {
        int pct = Math.max(1, Math.min(99, (int) Math.round(chance * 100.0d)));
        String label = pct + "%";
        return (batch, content, x, y, width, height, context, hovered) -> submitTopRightBadge(
            batch,
            label,
            x,
            y,
            width,
            height,
            chanceAccent,
            chanceText
        );
    }

    public static void submitTopLeftBadge(
        ContentRenderBatch batch,
        String label,
        int x,
        int y,
        int width,
        int height,
        int accentColor,
        int textColor
    ) {
        if (label.isEmpty() || width < 10 || height < 10) {
            return;
        }
        Font font = currentFont();
        int rawW = font != null ? Math.max(1, font.width(label)) : Math.max(1, label.length() * 5);
        float preferred = label.length() <= 1 ? 0.62f : (label.length() == 2 ? 0.54f : 0.46f);
        float scale = Math.max(0.40f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;

        int plateW = Math.min(width, Math.max(4, (int) Math.ceil(scaledW + 2.0f)));
        int plateH = Math.min(height, Math.max(4, (int) Math.ceil(scaledH + 1.5f)));
        batch.fill(RenderPass.overlay, x, y, plateW, plateH, plateBg);
        batch.fill(RenderPass.overlay, x, y, plateW, 1, accentColor);
        batch.textScaled(label, x + 1.0f, y + 1.0f, scale, textColor, true);
    }

    public static void submitTopRightBadge(
        ContentRenderBatch batch,
        String label,
        int x,
        int y,
        int width,
        int height,
        int accentColor,
        int textColor
    ) {
        if (label.isEmpty() || width < 10 || height < 10) {
            return;
        }
        Font font = currentFont();
        int rawW = font != null ? Math.max(1, font.width(label)) : Math.max(1, label.length() * 5);
        float preferred = label.length() <= 2 ? 0.54f : 0.44f;
        float scale = Math.max(0.38f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;

        int plateW = Math.min(width, Math.max(4, (int) Math.ceil(scaledW + 2.0f)));
        int plateH = Math.min(height, Math.max(4, (int) Math.ceil(scaledH + 1.5f)));
        int px = x + width - plateW;
        batch.fill(RenderPass.overlay, px, y, plateW, plateH, plateBg);
        batch.fill(RenderPass.overlay, px, y, plateW, 1, accentColor);
        batch.textScaled(label, px + 1.0f, y + 1.0f, scale, textColor, true);
    }

    public static void submitCenterGlyph(
        ContentRenderBatch batch,
        String glyph,
        int x,
        int y,
        int width,
        int height,
        int accentColor,
        int textColor
    ) {
        if (glyph.isEmpty() || width < 8 || height < 8) {
            return;
        }
        batch.fill(RenderPass.underlay, x + 1, y + 1, Math.max(1, width - 2), Math.max(1, height - 2), 0x26000000 | (accentColor & 0x00FFFFFF));
        batch.fill(RenderPass.overlay, x, y, width, 1, accentColor);
        batch.fill(RenderPass.overlay, x, y + height - 1, width, 1, accentColor);
        Font font = currentFont();
        int rawW = font != null ? Math.max(1, font.width(glyph)) : Math.max(1, glyph.length() * 6);
        float scale = Math.max(0.55f, Math.min(0.85f, (width - 4.0f) / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8.0f * scale;
        float tx = x + (width - scaledW) * 0.5f;
        float ty = y + (height - scaledH) * 0.5f;
        batch.textScaled(glyph, tx, ty, scale, textColor, true);
    }

    private static @Nullable Font currentFont() {
        try {
            Minecraft mc = Minecraft.getInstance();
            return mc == null ? null : mc.font;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
