package dev.vfyjxf.cirrus.content.ui.tooltip;

import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Clean rule header line for non-value {@code RecipeContent} tooltips:
 * 9×9 JEI × OreUI badge on the left, localized rule title, and optional muted identifier
 * (e.g. {@code #minecraft:logs}) with zero meaningless count pills.
 */
public final class RuleHeaderTooltipComponent implements ClientTooltipComponent {

    private static final int badgeSize = 9;
    private static final int iconGap = 4;
    private static final int subGap = 6;
    private static final int titleColor = 0xFFF2F6FC;
    private static final int subtitleColor = 0xFF8C9BB0;

    private final @Nullable VisualTexture badge;
    private final Component title;
    private final @Nullable Component subtitle;
    private final int subtitleColorOverride;

    public RuleHeaderTooltipComponent(
        @Nullable VisualTexture badge,
        Component title,
        @Nullable Component subtitle
    ) {
        this(badge, title, subtitle, subtitleColor);
    }

    public RuleHeaderTooltipComponent(
        @Nullable VisualTexture badge,
        Component title,
        @Nullable Component subtitle,
        int subtitleColorOverride
    ) {
        this.badge = badge;
        this.title = title;
        this.subtitle = subtitle;
        this.subtitleColorOverride = subtitleColorOverride;
    }

    public @Nullable VisualTexture badge() {
        return badge;
    }

    public Component title() {
        return title;
    }

    public @Nullable Component subtitle() {
        return subtitle;
    }

    @Override
    public int getHeight() {
        return 11;
    }

    @Override
    public int getWidth(Font font) {
        int w = (badge != null && !badge.isEmpty()) ? (badgeSize + iconGap) : 0;
        w += font.width(title);
        if (subtitle != null && !subtitle.getString().isEmpty()) {
            w += subGap + font.width(subtitle);
        }
        return w;
    }

    @Override
    public void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource buffer) {
        int tx = mouseX + ((badge != null && !badge.isEmpty()) ? (badgeSize + iconGap) : 0);
        int ty = mouseY + 1;
        font.drawInBatch(title, tx, ty, titleColor, true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
        if (subtitle != null && !subtitle.getString().isEmpty()) {
            int sx = tx + font.width(title) + subGap;
            font.drawInBatch(
                subtitle,
                sx,
                ty,
                subtitleColorOverride,
                true,
                matrix,
                buffer,
                Font.DisplayMode.NORMAL,
                0,
                15728880
            );
        }
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        if (badge != null && !badge.isEmpty()) {
            badge.render(graphics, x, y + 1, badgeSize, badgeSize);
        }
    }
}
