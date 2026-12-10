package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * Unified JEI × OreUI batch-native {@link ContentPresentation.OverlayRenderer} primitives.
 *
 * <p>Uses 9×9 flat pixel-art corner badges with 1px drop shadow ({@link CirrusTextures.Icon.ContentBadge})
 * and a strict three-role palette:
 * <ul>
 *   <li><b>Top-left (9×9 Semantic Badge)</b>: neutral white for general rules, single accent blue
 *       ({@code #63BCFC}) for strict component matching, and alert red ({@code #F87171}) for
 *       exclusion rules.</li>
 *   <li><b>Top-right (Probability)</b>: unboxed shadowed accent-blue percentage on probabilistic
 *       outputs only.</li>
 *   <li><b>Bottom-right (Quantity / Tool Cost)</b>: reserved exclusively for numbers.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class ContentOverlayVisuals {

    public static final int badgeSize = 9;
    public static final int accentBlue = 0xFF63BCFC;
    public static final int accentBlueLightText = 0xFF1A6ED8;
    public static final int alertRed = 0xFFF87171;
    public static final int alertRedLightText = 0xFFC62828;

    private ContentOverlayVisuals() {}

    /**
     * Renders a 9×9 top-left semantic badge texture, falling back to {@link CirrusTextures.Icon.ContentBadge#custom}
     * when {@code customBadge} is null or empty.
     */
    public static ContentPresentation.OverlayRenderer badge(@Nullable VisualTexture customBadge) {
        VisualTexture resolved = (customBadge == null || customBadge.isEmpty())
                ? CirrusTextures.Icon.ContentBadge.custom
                : customBadge;
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            submitCornerBadge(batch, resolved, x, y, 0xFFFFFFFF);
        };
    }

    /**
     * 9×9 JEI-style {@code #} tag badge for {@code TagStackContent}.
     */
    public static ContentPresentation.OverlayRenderer tagBadge(boolean emptyTag) {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            if (emptyTag) {
                submitEmptyTagPlaceholder(batch, x, y, width, height);
                return;
            }
            submitCornerBadge(batch, CirrusTextures.Icon.ContentBadge.tag, x, y, 0xFFFFFFFF);
        };
    }

    /**
     * 9×9 JEI-style {@code ≡} multi-candidate badge for interchangeable slots.
     */
    public static ContentPresentation.OverlayRenderer candidateCountBadge(int count, boolean heterogeneous) {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (count <= 1 || width < 10 || height < 10) {
                return;
            }
            submitCornerBadge(batch, CirrusTextures.Icon.ContentBadge.multi, x, y, 0xFFFFFFFF);
        };
    }

    /**
     * 9×9 flat droplet badge for {@code FluidContainerContent}.
     */
    public static ContentPresentation.OverlayRenderer fluidContainerStrip() {
        return badge(CirrusTextures.Icon.ContentBadge.fluid);
    }

    /**
     * 9×9 funnel badge for {@code DataComponentContent} (solid accent-blue funnel = strict exact
     * match, hollow white funnel = partial filter).
     */
    public static ContentPresentation.OverlayRenderer dataComponentBadge(boolean strict) {
        return badge(strict ? CirrusTextures.Icon.ContentBadge.compStrict : CirrusTextures.Icon.ContentBadge.compFilter);
    }

    /**
     * 9×9 interlocking twin-square badge for {@code IntersectionContent}.
     */
    public static ContentPresentation.OverlayRenderer intersectionBadge() {
        return badge(CirrusTextures.Icon.ContentBadge.intersect);
    }

    /**
     * 9×9 alert-red {@code ×} badge for {@code DifferenceComponent}.
     */
    public static ContentPresentation.OverlayRenderer differenceBadge() {
        return badge(CirrusTextures.Icon.ContentBadge.exclude);
    }

    /**
     * 9×9 default sliders badge for third-party or fallback {@code ComplexContent}.
     */
    public static ContentPresentation.OverlayRenderer fallbackComplexBadge() {
        return badge(CirrusTextures.Icon.ContentBadge.custom);
    }

    /**
     * Unboxed shadowed accent-blue top-right probability text for probabilistic outputs ({@code 0 < chance < 1}).
     */
    public static ContentPresentation.OverlayRenderer chanceBadge(double chance) {
        int pct = Math.max(1, Math.min(99, (int) Math.round(chance * 100.0d)));
        String label = pct + "%";
        return (batch, content, x, y, width, height, context, hovered) -> submitTopRightText(
            batch,
            label,
            x,
            y,
            width,
            height,
            accentBlue
        );
    }

    public static void submitCornerBadge(
        ContentRenderBatch batch,
        VisualTexture texture,
        int x,
        int y,
        int tintColor
    ) {
        batch.texture(RenderPass.overlay, texture, x, y, badgeSize, badgeSize, tintColor);
    }

    private static void submitEmptyTagPlaceholder(ContentRenderBatch batch, int x, int y, int width, int height) {
        int cx = x + Math.max(0, (width - badgeSize) / 2);
        int cy = y + Math.max(0, (height - badgeSize) / 2);
        batch.fill(RenderPass.underlay, x + 1, y + 1, Math.max(1, width - 2), Math.max(1, height - 2), 0x1863BCFC);
        submitCornerBadge(batch, CirrusTextures.Icon.ContentBadge.tag, cx, cy, 0xFFFFFFFF);
    }

    public static void submitTopRightText(
        ContentRenderBatch batch,
        String label,
        int x,
        int y,
        int width,
        int height,
        int textColor
    ) {
        if (label.isEmpty() || width < 10 || height < 10) {
            return;
        }
        Font font = currentFont();
        int rawW = font != null ? Math.max(1, font.width(label)) : Math.max(1, label.length() * 5);
        float preferred = label.length() <= 2 ? 0.56f : 0.48f;
        float scale = Math.max(0.38f, Math.min(preferred, (width - 2.0f) / rawW));
        float scaledW = rawW * scale;
        float tx = x + width - 0.5f - scaledW;
        float ty = y + 0.5f;
        batch.textScaled(label, tx, ty, scale, textColor, true);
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
