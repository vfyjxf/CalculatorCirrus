package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jspecify.annotations.Nullable;

/**
 * Lightweight, theme-aware OreUI HUD toast displayed briefly at top-center of GUI screens for quick-action feedback
 * (e.g. toggling the Execution Overlay via hotkey when the Edge Dock is hidden).
 */
public final class CirrusQuickToastOverlay {

    public enum Tone {
        positive, neutral, warning
    }

    private static final long defaultDurationMs = 1500L;
    private static final long fadeOutMs = 280L;

    private static volatile @Nullable Component message;
    private static volatile Tone tone = Tone.neutral;
    private static volatile long expiresAtMs = 0L;

    private CirrusQuickToastOverlay() {}

    public static void show(Component text, Tone toastTone) {
        if (text == null) {
            return;
        }
        message = text;
        tone = toastTone == null ? Tone.neutral : toastTone;
        expiresAtMs = Util.getMillis() + defaultDurationMs;
    }

    public static void clear() {
        message = null;
        expiresAtMs = 0L;
    }

    public static void render(ScreenEvent.Render.Post event) {
        Component current = message;
        if (current == null) {
            return;
        }
        long now = Util.getMillis();
        long remaining = expiresAtMs - now;
        if (remaining <= 0L) {
            message = null;
            return;
        }
        float alpha = remaining < fadeOutMs ? Mth.clamp((float) remaining / (float) fadeOutMs, 0f, 1f) : 1f;
        if (alpha <= 0.02f) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        UiDensityPolicy policy = ExecutionOverlayClientConfig.workbenchUiDensityPolicy();
        UiViewportScale scale = UiViewportScale.resolveWindow(policy);

        WorkbenchThemeMode mode = ExecutionOverlayClientConfig.workbenchTheme();
        CirrusPalette palette = CirrusPalette.of(mode);
        boolean dark = OreUiPaint.isDark(palette);

        int accent = switch (tone) {
            case positive -> palette.diffAdded();
            case warning -> palette.costH();
            case neutral -> palette.focusRing();
        };

        int textW = font.width(current);
        int padX = 10;
        int boxW = Math.min(scale.logicalWidth() - 24, textW + padX * 2 + 4);
        int boxH = 18;
        int x = (scale.logicalWidth() - boxW) / 2;
        int y = 10;

        GuiGraphics graphics = event.getGuiGraphics();
        UiScaleScope.renderScaled(graphics, policy, activeScale -> {
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 380f);

            int border = OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), alpha);
            int bg = OreUiPaint.withAlpha(palette.popoverSurface(), alpha * (dark ? 0.94f : 0.96f));
            int accentAlpha = OreUiPaint.withAlpha(accent, alpha);
            int textAlpha = OreUiPaint.withAlpha(palette.textPrimary(), alpha);

            graphics.fill(x, y, x + boxW, y + boxH, border);
            graphics.fill(x + 1, y + 1, x + boxW - 1, y + boxH - 1, bg);
            graphics.fill(x + 1, y + 1, x + 3, y + boxH - 1, accentAlpha);

            int textX = x + 3 + (boxW - 4 - textW) / 2;
            int textY = y + (boxH - font.lineHeight) / 2;
            graphics.drawString(font, current, textX, textY, textAlpha, dark);

            graphics.pose().popPose();
        });
    }
}
