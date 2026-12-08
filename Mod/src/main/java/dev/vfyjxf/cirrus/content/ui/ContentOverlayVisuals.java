package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * Unified Minecraft OreUI batch-native {@link ContentPresentation.OverlayRenderer} primitives.
 *
 * <p>Follows a strict three-channel OreUI slot grammar with integer pixel-art emblems (zero blurry
 * scaled ASCII punctuation, zero top-left numbers competing with bottom-right stack quantities):
 * <ul>
 *   <li><b>Top-left (Semantic Kind Emblem)</b>: crisp 1px-inked pixel-art icons communicating what
 *       kind of rule/match the slot represents (Tag tab, Stacked-Cards multi-candidate, Gem data
 *       component, Droplet fluid container, Venn intersection, Exclusion bar, Cog custom rule).</li>
 *   <li><b>Top-right (Probability)</b>: crisp OreUI chance pill on probabilistic outputs only.</li>
 *   <li><b>Bottom-right (Quantity / Tool Cost)</b>: reserved exclusively for numbers.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class ContentOverlayVisuals {

    private static final int outerInk = 0xE60E1117;
    private static final int plateBg = 0xE6222834;
    private static final int plateHi = 0x55FFFFFF;

    private static final int tagFill = 0xFF5AD0F5;
    private static final int tagHi = 0xFFB8EEFF;

    private static final int stackFront = 0xFFD9E2F2;
    private static final int stackBack = 0xFF8B99B5;
    private static final int stackMixedBack = 0xFF5AD0F5;

    private static final int fluidFill = 0xFF4FC3F7;
    private static final int fluidDeep = 0xFF1A6ED8;
    private static final int fluidHi = 0xFFD6F4FF;

    private static final int strictGem = 0xFFF6BD4B;
    private static final int strictGemHi = 0xFFFFE7A8;
    private static final int filterGem = 0xFFCBA8FF;

    private static final int intersectFill = 0xFF56DB8B;
    private static final int differenceFill = 0xFFFF858E;
    private static final int customCogFill = 0xFFAAB8CC;

    private static final int chanceAccent = 0xFFF6BD4B;
    private static final int chanceText = 0xFFFFE4A3;

    private ContentOverlayVisuals() {}

    /**
     * OreUI pixel luggage-tag tab (chamfered corner + eyelet hole) representing a {@code TagStackContent}.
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
            drawPixelTagEmblem(batch, x, y);
        };
    }

    /**
     * OreUI pixel stacked-cards corner motif representing multi-candidate / interchangeable slots
     * (never draws a bare number in top-left that could be confused with stack quantity).
     */
    public static ContentPresentation.OverlayRenderer candidateCountBadge(int count, boolean heterogeneous) {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (count <= 1 || width < 10 || height < 10) {
                return;
            }
            drawPixelStackedCardsEmblem(batch, x, y, heterogeneous);
        };
    }

    /**
     * OreUI pixel droplet emblem + crisp 2px recessed fluid meniscus along the slot bottom.
     */
    public static ContentPresentation.OverlayRenderer fluidContainerStrip() {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            drawPixelDropletEmblem(batch, x, y);
            int barW = Math.max(4, width - 2);
            int bx = x + 1;
            int by = y + height - 2;
            batch.fill(RenderPass.overlay, bx, by - 1, barW, 1, outerInk);
            batch.fill(RenderPass.overlay, bx, by, barW, 2, fluidDeep);
            batch.fill(RenderPass.overlay, bx, by, barW, 1, fluidFill);
            if (barW >= 6) {
                batch.fill(RenderPass.overlay, bx + 1, by, 2, 1, fluidHi);
            }
        };
    }

    /**
     * OreUI pixel diamond/gem emblem representing component/NBT constraints (solid gold = exact,
     * hollow violet = partial filter).
     */
    public static ContentPresentation.OverlayRenderer dataComponentBadge(boolean strict) {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            drawPixelGemEmblem(batch, x, y, strict);
        };
    }

    /**
     * OreUI interlocking twin-square (Venn AND) pixel emblem for {@code IntersectionContent}.
     */
    public static ContentPresentation.OverlayRenderer intersectionBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            drawPixelIntersectionEmblem(batch, x, y);
        };
    }

    /**
     * OreUI pixel exclusion minus shield for {@code DifferenceComponent}.
     */
    public static ContentPresentation.OverlayRenderer differenceBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            drawPixelDifferenceEmblem(batch, x, y);
        };
    }

    /**
     * OreUI pixel cog/rule emblem for third-party or fallback {@code ComplexContent}.
     */
    public static ContentPresentation.OverlayRenderer fallbackComplexBadge() {
        return (batch, content, x, y, width, height, context, hovered) -> {
            if (width < 10 || height < 10) {
                return;
            }
            drawPixelCogEmblem(batch, x, y);
        };
    }

    /**
     * Crisp OreUI top-right probability pill for probabilistic outputs ({@code 0 < chance < 1}).
     */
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

    // -------------------------------------------------------------------------
    // Crisp Integer-Aligned OreUI Pixel-Art Emblems (Top-Left Corner Channel)
    // -------------------------------------------------------------------------

    /**
     * 6x5 physical tag-tab silhouette with 1px dark ink halo and 1px eyelet hole.
     */
    private static void drawPixelTagEmblem(ContentRenderBatch batch, int x, int y) {
        batch.fill(RenderPass.overlay, x, y, 7, 6, outerInk);
        batch.fill(RenderPass.overlay, x + 2, y + 1, 4, 4, tagFill);
        batch.fill(RenderPass.overlay, x + 1, y + 2, 1, 2, tagFill);
        batch.fill(RenderPass.overlay, x + 2, y + 1, 4, 1, tagHi);
        batch.fill(RenderPass.overlay, x + 2, y + 2, 1, 1, outerInk);
    }

    /**
     * 6x6 staggered two-card stack silhouette ("multiple interchangeable candidates").
     */
    private static void drawPixelStackedCardsEmblem(ContentRenderBatch batch, int x, int y, boolean heterogeneous) {
        int back = heterogeneous ? stackMixedBack : stackBack;
        batch.fill(RenderPass.overlay, x + 2, y + 2, 5, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 3, y + 3, 3, 3, back);
        batch.fill(RenderPass.overlay, x, y, 5, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 1, y + 1, 3, 3, stackFront);
        batch.fill(RenderPass.overlay, x + 1, y + 1, 3, 1, 0xFFFFFFFF);
    }

    /**
     * 5x6 pixel water droplet emblem.
     */
    private static void drawPixelDropletEmblem(ContentRenderBatch batch, int x, int y) {
        batch.fill(RenderPass.overlay, x + 1, y, 3, 1, outerInk);
        batch.fill(RenderPass.overlay, x, y + 1, 5, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 2, y + 1, 1, 1, fluidHi);
        batch.fill(RenderPass.overlay, x + 1, y + 2, 3, 3, fluidFill);
        batch.fill(RenderPass.overlay, x + 1, y + 2, 1, 1, fluidHi);
        batch.fill(RenderPass.overlay, x + 2, y + 4, 2, 1, fluidDeep);
    }

    /**
     * 5x5 pixel gem/diamond emblem (solid gold = strict exact components, hollow violet = filter).
     */
    private static void drawPixelGemEmblem(ContentRenderBatch batch, int x, int y, boolean strict) {
        int body = strict ? strictGem : filterGem;
        batch.fill(RenderPass.overlay, x + 2, y, 3, 7, outerInk);
        batch.fill(RenderPass.overlay, x, y + 2, 7, 3, outerInk);
        batch.fill(RenderPass.overlay, x + 1, y + 1, 5, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 3, y + 1, 1, 5, body);
        batch.fill(RenderPass.overlay, x + 1, y + 3, 5, 1, body);
        batch.fill(RenderPass.overlay, x + 2, y + 2, 3, 3, body);
        if (strict) {
            batch.fill(RenderPass.overlay, x + 3, y + 2, 1, 1, strictGemHi);
        } else {
            batch.fill(RenderPass.overlay, x + 3, y + 3, 1, 1, plateBg);
        }
    }

    /**
     * 7x5 interlocking twin-square Venn emblem ("must satisfy ALL constraints").
     */
    private static void drawPixelIntersectionEmblem(ContentRenderBatch batch, int x, int y) {
        batch.fill(RenderPass.overlay, x, y, 7, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 1, y + 1, 3, 3, intersectFill);
        batch.fill(RenderPass.overlay, x + 2, y + 2, 1, 1, plateBg);
        batch.fill(RenderPass.overlay, x + 3, y + 1, 3, 3, intersectFill);
        batch.fill(RenderPass.overlay, x + 4, y + 2, 1, 1, plateBg);
        batch.fill(RenderPass.overlay, x + 3, y + 2, 1, 1, 0xFFD2FFE4);
    }

    /**
     * 6x5 crisp exclusion minus bar ("excludes variants").
     */
    private static void drawPixelDifferenceEmblem(ContentRenderBatch batch, int x, int y) {
        batch.fill(RenderPass.overlay, x, y, 6, 5, outerInk);
        batch.fill(RenderPass.overlay, x + 1, y + 1, 4, 3, plateBg);
        batch.fill(RenderPass.overlay, x + 1, y + 2, 4, 1, differenceFill);
    }

    /**
     * 5x5 steel cog cross ("custom predicate / complex rule").
     */
    private static void drawPixelCogEmblem(ContentRenderBatch batch, int x, int y) {
        batch.fill(RenderPass.overlay, x, y, 7, 7, outerInk);
        batch.fill(RenderPass.overlay, x + 3, y + 1, 1, 5, customCogFill);
        batch.fill(RenderPass.overlay, x + 1, y + 3, 5, 1, customCogFill);
        batch.fill(RenderPass.overlay, x + 2, y + 2, 3, 3, customCogFill);
        batch.fill(RenderPass.overlay, x + 3, y + 3, 1, 1, outerInk);
    }

    private static void submitEmptyTagPlaceholder(ContentRenderBatch batch, int x, int y, int width, int height) {
        int cx = x + Math.max(1, (width - 7) / 2);
        int cy = y + Math.max(1, (height - 6) / 2);
        batch.fill(RenderPass.underlay, x + 1, y + 1, Math.max(1, width - 2), Math.max(1, height - 2), 0x185AD0F5);
        drawPixelTagEmblem(batch, cx, cy);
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

        int plateW = Math.min(width, Math.max(6, (int) Math.ceil(scaledW + 3.0f)));
        int plateH = Math.min(height, Math.max(6, (int) Math.ceil(scaledH + 2.5f)));
        int px = x + width - plateW;
        batch.fill(RenderPass.overlay, px, y, plateW, plateH, outerInk);
        if (plateW > 2 && plateH > 2) {
            batch.fill(RenderPass.overlay, px + 1, y + 1, plateW - 2, plateH - 2, plateBg);
            batch.fill(RenderPass.overlay, px + 1, y + 1, plateW - 2, 1, plateHi);
            batch.fill(RenderPass.overlay, px + 1, y + plateH - 2, plateW - 2, 1, accentColor);
        }
        batch.textScaled(label, px + 1.5f, y + 1.0f, scale, textColor, true);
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
