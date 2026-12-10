package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

/**
 * Compact Create-Ponder-style tooltip footer using minimal pixel brackets {@code [K]} and an animated charge bar.
 */
public record CirrusHoldProgressTooltipComponent(String keyLabel, float progress) implements TooltipComponent {

    public CirrusHoldProgressTooltipComponent {
        keyLabel = keyLabel == null || keyLabel.isBlank() ? "K" : keyLabel;
        progress = Mth.clamp(progress, 0f, 1f);
    }

    public static ClientTooltipComponent toClient(CirrusHoldProgressTooltipComponent component) {
        return new Client(component);
    }

    private static final class Client implements ClientTooltipComponent {
        private static final float visualScale = 0.78f;
        private static final int topPad = 2;
        private static final int rowHeight = 9;
        private static final int keyGap = 4;
        private static final int barHeight = 2;

        private final String keyLabel;
        private final float progress;
        private final Component label;

        private Client(CirrusHoldProgressTooltipComponent data) {
            this.keyLabel = data.keyLabel();
            this.progress = data.progress();
            this.label = data.progress() > 0.02f
                    ? CirrusLangs.Launcher.holdToPlanCharging.component()
                    : CirrusLangs.Launcher.holdToPlanHint.component();
        }

        private int rawBracketWidth(Font font) {
            return font.width("[") + font.width(keyLabel) + font.width("]");
        }

        private int rawWidth(Font font) {
            return rawBracketWidth(font) + keyGap + font.width(label) + 1;
        }

        private int rawHeight() {
            return rowHeight + (progress > 0.01f ? 2 + barHeight : 0);
        }

        @Override
        public int getHeight() {
            return topPad + Math.max(8, Math.round(rawHeight() * visualScale)) + 1;
        }

        @Override
        public int getWidth(Font font) {
            return Math.max(24, Math.round(rawWidth(font) * visualScale));
        }

        @Override
        public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
            CirrusPalette dark = CirrusPalette.obsidianBlueprint;
            boolean charging = progress > 0.02f;

            int bracketColor = charging ? dark.focusRing() : 0xFF6E7D96;
            int keyColor = charging ? 0xFFFFFFFF : 0xFFE6ECF5;
            int textColor = charging ? OreUiPaint.lighten(dark.focusRing(), 0.18f) : 0xFFA8B5C8;

            graphics.pose().pushPose();
            graphics.pose().translate(x, y + topPad, 0f);
            graphics.pose().scale(visualScale, visualScale, 1f);
            try {
                int cx = 0;
                graphics.drawString(font, "[", cx, 0, bracketColor, false);
                cx += font.width("[");
                graphics.drawString(font, keyLabel, cx, 0, keyColor, true);
                cx += font.width(keyLabel);
                graphics.drawString(font, "]", cx, 0, bracketColor, false);
                cx += font.width("]") + keyGap;
                graphics.drawString(font, label, cx, 0, textColor, true);

                if (progress > 0.01f) {
                    int barY = rowHeight + 2;
                    int barW = Math.max(36, rawWidth(font) - 1);
                    graphics.fill(0, barY, barW, barY + barHeight, 0xCC1E2430);
                    int fillW = Math.max(2, Math.round(barW * progress));
                    int barColor = progress >= 0.85f ? dark.diffAdded() : dark.focusRing();
                    graphics.fill(0, barY, fillW, barY + barHeight, barColor);
                    if (fillW >= 2) {
                        graphics.fill(fillW - 1, barY, fillW, barY + barHeight, 0xFFFFFFFF);
                    }
                }
            } finally {
                graphics.pose().popPose();
            }
        }
    }
}
