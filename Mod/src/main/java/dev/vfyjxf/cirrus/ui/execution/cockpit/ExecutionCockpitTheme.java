package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusControlChrome;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.style.Theme;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the live OreUI palette and shared high-contrast chrome primitives for Execution Cockpit widgets
 * across both container overlays and standalone screens.
 */
public final class ExecutionCockpitTheme {

    public static final int sectionHeaderHeight = 22;

    private ExecutionCockpitTheme() {}

    public static WorkbenchThemeMode mode(@Nullable Widget widget) {
        if (widget != null) {
            for (Widget cursor = widget; cursor != null; cursor = cursor.parent()) {
                if (cursor instanceof WorkbenchShellContext shell) {
                    return shell.theme();
                }
            }
            if (widget.lifecycle().mounted()) {
                var scene = widget.scene();
                if (scene != null) {
                    WorkbenchThemeMode explicit = explicitCirrusMode(scene.theme());
                    if (explicit != null) {
                        return explicit;
                    }
                }
            }
        }
        try {
            WorkbenchThemeMode configured = ExecutionOverlayClientConfig.workbenchTheme();
            if (configured != null) {
                return configured;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless tests run without loaded NeoForge config.
        }
        return WorkbenchThemeMode.defaultMode();
    }

    public static CirrusPalette palette(@Nullable Widget widget) {
        WorkbenchThemeMode resolved = mode(widget);
        if (widget != null && widget.lifecycle().mounted()) {
            var scene = widget.scene();
            if (scene != null && explicitCirrusMode(scene.theme()) == resolved) {
                return CirrusPalette.of(scene.theme(), resolved);
            }
        }
        return CirrusPalette.of(resolved);
    }

    /**
     * Draws a distinct, high-contrast OreUI collapsible section header bar with a 3px left accent strip,
     * subtle tonal elevation, strong bottom divider, optional 10×10 category icon, and a framed 14×14 collapse
     * chevron button on the far right.
     *
     * @return the available right X limit before the collapse chevron button (or right padding when non-collapsible)
     */
    public static int drawSectionHeaderChrome(
        SceneCanvas canvas,
        int x,
        int y,
        int w,
        int h,
        WorkbenchThemeMode mode,
        CirrusPalette p,
        int accentColor,
        @Nullable ImageTexture categoryIcon,
        boolean collapsed,
        boolean hovered,
        boolean collapsible
    ) {
        if (w <= 0 || h <= 0) {
            return x;
        }
        boolean dark = OreUiPaint.isDark(p);
        int baseBg = dark
                ? OreUiPaint.lighten(p.cardSurface(), hovered ? 0.11f : 0.06f)
                : (hovered ? OreUiPaint.cardDivider(p) : OreUiPaint.cardFooter(p));
        canvas.fill(x + 1, y + 1, Math.max(0, w - 2), Math.max(0, h - 2), baseBg);

        // Subtle top highlight hairline & clean bottom divider matching PlanFlow headerBand
        int topHighlight = dark
                ? OreUiPaint.withAlpha(OreUiPaint.lighten(p.cardSurface(), 0.24f), hovered ? 0.42f : 0.28f)
                : OreUiPaint.withAlpha(0xFFFFFFFF, hovered ? 0.65f : 0.48f);
        canvas.fill(x + 1, y + 1, Math.max(0, w - 2), 1, topHighlight);
        canvas.fill(x + 1, y + h - 1, Math.max(0, w - 2), 1, OreUiPaint.cardDivider(p));

        // Optional 10×10 category icon on the left
        if (categoryIcon != null && w >= 24) {
            int iconSize = 10;
            int ix = x + 5;
            int iy = y + (h - iconSize) / 2;
            canvas.texture(CirrusThemeIcons.resolve(categoryIcon, mode), ix, iy, iconSize, iconSize);
        }

        if (!collapsible) {
            return x + w - 6;
        }

        // Framed 14×14 OreUI collapse chevron button on the right
        int btnSize = 14;
        int btnX = x + w - 5 - btnSize;
        int btnY = y + (h - btnSize) / 2;
        OreUiPaint.raisedButton(canvas, btnX, btnY, btnSize, btnSize, p, false, hovered, false, false);
        WorkbenchThemeMode chevTheme = OreUiPaint.buttonIconTheme(p, hovered);
        ImageTexture chevIcon = collapsed
                ? CirrusTextures.Icon.arrowRight
                : (hovered && OreUiPaint.isDark(p) ? CirrusTextures.Icon.arrowDownSelected : CirrusTextures.Icon.arrowDown);
        int chevSize = 10;
        canvas.texture(
            CirrusThemeIcons.resolve(chevIcon, chevTheme),
            btnX + CirrusControlChrome.centeredIconX(btnSize, chevSize),
            btnY + CirrusControlChrome.centeredIconY(btnSize, chevSize, false),
            chevSize,
            chevSize
        );
        return btnX - 5;
    }

    /**
     * Returns the left X coordinate where the section title text should start (accounting for left accent bar and optional icon).
     */
    public static int sectionTitleX(int headerX, boolean hasIcon) {
        return headerX + (hasIcon ? 18 : 6);
    }

    /**
     * Draws a crisp 1px OreUI card border around a collapsible section container.
     */
    public static void drawSectionCardFrame(SceneCanvas canvas, int w, int h, CirrusPalette p) {
        if (w <= 1 || h <= 1) {
            return;
        }
        int border = OreUiPaint.withAlpha(OreUiPaint.outerInk(p), OreUiPaint.isDark(p) ? 0.65f : 0.34f);
        canvas.strokeRect(0, 0, w, h, border, 1);
    }

    /**
     * Draws the PlanFlow-style [wrench + caret] options menu trigger button inside a section header.
     */
    public static void drawMenuTriggerButton(
        SceneCanvas canvas,
        Rect r,
        WorkbenchThemeMode mode,
        CirrusPalette p,
        boolean open,
        int mouseX,
        int mouseY
    ) {
        boolean hov = r.contains(mouseX, mouseY);
        boolean dark = OreUiPaint.isDark(p);
        if (open) {
            OreUiPaint.selectedToggle(canvas, r.x(), r.y(), r.width(), r.height(), p, hov);
        } else {
            OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), p, false, hov, false, false);
        }
        WorkbenchThemeMode iconTheme = (!open && OreUiPaint.isInvertedHover(p, hov))
                ? WorkbenchThemeMode.obsidianBlueprint
                : mode;
        ImageTexture gear = (dark && (open || hov))
                ? CirrusTextures.Icon.settingSelected
                : CirrusTextures.Icon.setting;
        ImageTexture caret = open
                ? (dark ? CirrusTextures.Icon.arrowUpSelected : CirrusTextures.Icon.arrowUp)
                : (dark && hov ? CirrusTextures.Icon.arrowDownSelected : CirrusTextures.Icon.arrowDown);
        int iconSize = 8;
        int iy = r.y() + CirrusControlChrome.centeredIconY(r.height(), iconSize, open);
        int totalW = iconSize + 1 + iconSize;
        int startX = r.x() + Math.max(2, (r.width() - totalW) / 2);
        canvas.texture(CirrusThemeIcons.resolve(gear, iconTheme), startX, iy, iconSize, iconSize);
        canvas.texture(CirrusThemeIcons.resolve(caret, iconTheme), startX + iconSize + 1, iy, iconSize, iconSize);
    }

    /**
     * Draws a crisp OreUI raised icon-only button using an official {@link VisualTexture} icon resolved for the active theme.
     */
    public static void drawIconButton(
        SceneCanvas canvas,
        Rect r,
        WorkbenchThemeMode mode,
        CirrusPalette p,
        VisualTexture icon,
        int iconW,
        int iconH,
        boolean active,
        boolean primary,
        boolean enabled,
        int mouseX,
        int mouseY
    ) {
        boolean hov = enabled && r.contains(mouseX, mouseY);
        boolean pressed = active && !primary;
        if (pressed) {
            OreUiPaint.selectedToggle(canvas, r.x(), r.y(), r.width(), r.height(), p, hov);
        } else {
            OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), p, false, hov, primary && enabled, false);
        }
        boolean whiteIcon = (primary && enabled) || (!pressed && OreUiPaint.isInvertedHover(p, hov));
        WorkbenchThemeMode iconTheme = whiteIcon ? WorkbenchThemeMode.obsidianBlueprint : mode;
        VisualTexture resolved = icon instanceof ImageTexture img ? CirrusThemeIcons.resolve(img, iconTheme) : icon;
        int maxW = Math.max(1, r.width() - 4);
        int maxH = Math.max(1, r.height() - 4);
        int drawW = Math.min(iconW, maxW);
        int drawH = Math.min(iconH, maxH);
        int ix = r.x() + CirrusControlChrome.centeredIconX(r.width(), drawW);
        int iy = r.y() + CirrusControlChrome.centeredIconY(r.height(), drawH, pressed);
        canvas.texture(resolved, ix, iy, drawW, drawH);
        if (!enabled) {
            canvas.fill(
                r.x() + 1,
                r.y() + 1,
                Math.max(0, r.width() - 2),
                Math.max(0, r.height() - 2),
                OreUiPaint.withAlpha(p.dockSurface(), OreUiPaint.isDark(p) ? 0.52f : 0.46f)
            );
        }
    }

    /**
     * Draws a crisp 9×9 circular reset arrow glyph centered at {@code (cx, cy)}.
     */
    public static void drawResetGlyph(SceneCanvas canvas, int cx, int cy, int ink) {
        // Top arc
        canvas.fill(cx - 2, cy - 4, 5, 1, ink);
        // Right arc
        canvas.fill(cx + 3, cy - 3, 1, 6, ink);
        // Bottom arc
        canvas.fill(cx - 2, cy + 3, 5, 1, ink);
        // Left-bottom tail
        canvas.fill(cx - 3, cy + 1, 1, 2, ink);
        // Top-left arrowhead pointing down-left
        canvas.fill(cx - 3, cy - 3, 1, 2, ink);
        canvas.fill(cx - 4, cy - 2, 3, 1, ink);
        canvas.fill(cx - 3, cy - 1, 1, 1, ink);
    }

    /**
     * Draws a split green (ready) / red (missing) progress bar matching {@code PlanFlowRenderHelper.drawSplitProgressBar}.
     */
    public static void drawSplitProgressBar(
        SceneCanvas canvas,
        int x,
        int y,
        int w,
        int h,
        double haveRatio,
        CirrusPalette p
    ) {
        if (w <= 0 || h <= 0) {
            return;
        }
        canvas.fill(x, y, w, h, OreUiPaint.meterBorder(p));
        if (w <= 2 || h <= 2) {
            return;
        }
        int ix = x + 1;
        int iy = y + 1;
        int iw = w - 2;
        int ih = h - 2;
        double clamped = Double.isFinite(haveRatio) ? Math.max(0.0, Math.min(1.0, haveRatio)) : 0.0;
        int haveW = (int) Math.round(iw * clamped);
        int haveColor = p.costS();
        int missingColor = p.ruleHardBan();
        if (haveW > 0) {
            canvas.fill(ix, iy, haveW, ih, haveColor);
            if (ih >= 2) {
                canvas.fill(ix, iy, haveW, 1, OreUiPaint.lighten(haveColor, 0.22f));
            }
        }
        if (haveW < iw) {
            int remX = ix + haveW;
            int remW = iw - haveW;
            canvas.fill(remX, iy, remW, ih, missingColor);
            if (ih >= 2) {
                canvas.fill(remX, iy, remW, 1, OreUiPaint.lighten(missingColor, 0.16f));
            }
        }
    }

    private static @Nullable WorkbenchThemeMode explicitCirrusMode(@Nullable Theme theme) {
        if (theme == null) {
            return null;
        }
        ResourceLocation id = theme.id();
        if (id.equals(WorkbenchThemeMode.obsidianBlueprint.themeId()) || id.getPath().contains("obsidian_blueprint")) {
            return WorkbenchThemeMode.obsidianBlueprint;
        }
        if (id.equals(WorkbenchThemeMode.atelierStone.themeId()) || id.getPath().contains("atelier_stone")) {
            return WorkbenchThemeMode.atelierStone;
        }
        return null;
    }
}
