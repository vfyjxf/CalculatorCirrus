package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.OreUiTextures;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.ExecutionOverlay;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorInputKeyMappings;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorScreen;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.util.ScreenUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * OreUI-styled bottom-left dual-button dock (Position A) providing quick access to the Calculator workbench
 * and the Execution Overlay toggle.
 *
 * <p>Automatically positions itself to the right of existing bottom-left screen widgets (such as guide books or
 * Dark Mode Everywhere), clears the dock shell's bottom 3D ledge, and avoids colliding with centered bottom bars.
 */
public final class CirrusEdgeDockOverlay {

    public static final int buttonSize = 20;
    public static final int buttonGap = 3;
    public static final int shellPadX = 4;
    public static final int shellPadTop = 3;
    public static final int shellPadBottom = 6;
    public static final int dockWidth = shellPadX * 2 + buttonSize * 2 + buttonGap;
    public static final int dockHeight = shellPadTop + buttonSize + shellPadBottom;
    public static final int screenMargin = 4;
    public static final int widgetGap = 4;
    private static final int bottomToolbarZoneVanillaPx = 32;

    private static final VisualTexture darkSelected = OreUiTextures.raised(
        0xFF2264BA,
        0xFF5BA0F5,
        0xFF12396E,
        OreUiTextures.Dark.outerInk,
        1,
        1
    );
    private static final VisualTexture darkSelectedHover = OreUiTextures.raised(
        0xFF2A72CE,
        0xFF72B2FF,
        0xFF164585,
        OreUiTextures.Dark.hoverOutline,
        1,
        1
    );
    private static final VisualTexture darkPressed = OreUiTextures.raised(
        OreUiTextures.Dark.buttonUpFace,
        OreUiTextures.Dark.buttonUpHighlight,
        OreUiTextures.Dark.buttonUpLedge,
        OreUiTextures.Dark.outerInk,
        1,
        1
    );
    private static final VisualTexture lightSelected = OreUiTextures.raised(
        0xFF2268C4,
        0xFF63A8F7,
        0xFF123E7A,
        0xFF0F2A4F,
        1,
        1
    );
    private static final VisualTexture lightSelectedHover = OreUiTextures.raised(
        0xFF2B76D6,
        0xFF7AB8FF,
        0xFF164A8F,
        0xFF0F2A4F,
        1,
        1
    );
    private static final VisualTexture lightPressed = OreUiTextures.raised(
        OreUiTextures.Light.buttonUpFace,
        OreUiTextures.Light.buttonUpHighlight,
        OreUiTextures.Light.buttonUpLedge,
        OreUiTextures.Light.outerInk,
        1,
        1
    );

    private static boolean calcPressed;
    private static boolean execPressed;
    private static @Nullable Screen lastRenderedScreen;

    private CirrusEdgeDockOverlay() {}

    public static void render(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (screen != lastRenderedScreen) {
            resetTransientState();
            lastRenderedScreen = screen;
        }
        if (!shouldShowOn(screen)) {
            resetTransientState();
            return;
        }
        UiDensityPolicy policy = ExecutionOverlayClientConfig.workbenchUiDensityPolicy();
        UiViewportScale scale = UiViewportScale.resolveWindow(policy);
        int logicalW = scale.logicalWidth();
        int logicalH = scale.logicalHeight();
        if (logicalW < 120 || logicalH < 96) {
            return;
        }

        Rect2i dock = resolveDockRect(screen, scale);
        Rect2i calcRect = calculatorButtonRect(dock);
        Rect2i execRect = executionButtonRect(dock);

        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());
        boolean calcHovered = contains(calcRect, mouseX, mouseY);
        boolean execHovered = contains(execRect, mouseX, mouseY);

        WorkbenchThemeMode mode = ExecutionOverlayClientConfig.workbenchTheme();
        CirrusPalette palette = CirrusPalette.of(mode);
        CirrusThemeTextures textures = CirrusThemeTextures.declared(mode);
        boolean dark = OreUiPaint.isDark(palette);
        boolean execOpen = ExecutionOverlayOpenState.open();

        GuiGraphics graphics = event.getGuiGraphics();

        UiScaleScope.renderScaled(graphics, policy, activeScale -> {
            List<Component> pendingTooltip = null;
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 340f);

            textures.dockIsland().render(graphics, dock.getX(), dock.getY(), dock.getWidth(), dock.getHeight());

            ImageTexture calcIcon = CirrusThemeIcons.resolve(
                calcPressed
                        ? CirrusTextures.Icon.calculatorSelect
                        : calcHovered ? CirrusTextures.Icon.calculatorHover : CirrusTextures.Icon.calculatorUnselect,
                mode
            );
            ImageTexture execIcon = CirrusThemeIcons.resolve(
                (execOpen || execPressed)
                        ? CirrusTextures.Icon.Dock.executionSelect
                        : execHovered ? CirrusTextures.Icon.Dock.executionHover : CirrusTextures.Icon.Dock.executionUnselect,
                mode
            );

            renderOreUiActionButton(
                graphics,
                calcRect,
                textures,
                dark,
                calcHovered,
                calcPressed,
                false,
                calcIcon,
                14
            );
            renderOreUiActionButton(
                graphics,
                execRect,
                textures,
                dark,
                execHovered,
                execPressed,
                execOpen,
                execIcon,
                14
            );

            if (calcHovered) {
                pendingTooltip = calculatorTooltip();
            } else if (execHovered) {
                pendingTooltip = executionTooltip(execOpen);
            }

            graphics.pose().popPose();

            if (pendingTooltip != null) {
                Tooltip tip = Tooltip.create();
                for (Component line : pendingTooltip) {
                    tip.add(line);
                }
                ScreenUtil.renderTooltip(
                    graphics,
                    tip,
                    (int) Math.round(mouseX),
                    (int) Math.round(mouseY)
                );
            }
        });
    }

    public static void mousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT || !shouldShowOn(event.getScreen())) {
            return;
        }
        UiViewportScale scale = currentScale();
        Rect2i dock = resolveDockRect(event.getScreen(), scale);
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        if (contains(calculatorButtonRect(dock), mouseX, mouseY)) {
            calcPressed = true;
            execPressed = false;
            event.setCanceled(true);
            return;
        }
        if (contains(executionButtonRect(dock), mouseX, mouseY)) {
            execPressed = true;
            calcPressed = false;
            event.setCanceled(true);
        }
    }

    public static void mouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        if (!calcPressed && !execPressed) {
            return;
        }
        boolean wasCalc = calcPressed;
        boolean wasExec = execPressed;
        calcPressed = false;
        execPressed = false;

        if (!shouldShowOn(event.getScreen())) {
            return;
        }
        UiViewportScale scale = currentScale();
        Rect2i dock = resolveDockRect(event.getScreen(), scale);
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        if (wasCalc && contains(calculatorButtonRect(dock), mouseX, mouseY)) {
            CirrusUiSound.playClickSound();
            Minecraft.getInstance().setScreen(new CalculatorScreen());
        } else if (wasExec && contains(executionButtonRect(dock), mouseX, mouseY)) {
            ExecutionOverlayOpenState.toggle(ExecutionOverlay.activePlanVersion());
            CirrusUiSound.playClickSound();
        }
        event.setCanceled(true);
    }

    public static void onScreenClosing(ScreenEvent.Closing event) {
        resetTransientState();
    }

    // --- Pure Geometry Helpers (Unit-Testable) ---

    public static Rect2i resolveDockRect(Screen screen, UiViewportScale scale) {
        int logicalW = scale.logicalWidth();
        int logicalH = scale.logicalHeight();
        List<Rect2i> bottomLeftWidgets = new ArrayList<>();
        List<Rect2i> bottomCenterObstacles = new ArrayList<>();

        int vanillaH = screen.height;
        int vanillaW = screen.width;
        for (GuiEventListener listener : screen.children()) {
            if (!(listener instanceof AbstractWidget widget) || !widget.visible) {
                continue;
            }
            int vw = widget.getWidth();
            int vh = widget.getHeight();
            if (vw <= 0 || vh <= 0) {
                continue;
            }
            int vx = widget.getX();
            int vy = widget.getY();
            if (vy + vh < vanillaH - bottomToolbarZoneVanillaPx) {
                continue;
            }
            Rect2i logicalRect = toLogicalRect(vx, vy, vw, vh, scale);
            if (vx < vanillaW / 2 && vx + vw <= vanillaW / 2 + 20) {
                bottomLeftWidgets.add(logicalRect);
            } else if (vx < (vanillaW * 3) / 4 && vx + vw > vanillaW / 4) {
                bottomCenterObstacles.add(logicalRect);
            }
        }
        return resolveDockRect(logicalW, logicalH, bottomLeftWidgets, bottomCenterObstacles);
    }

    public static Rect2i resolveDockRect(
        int logicalW,
        int logicalH,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles
    ) {
        int x = screenMargin;
        int y = Math.max(screenMargin, logicalH - dockHeight - screenMargin);

        if (!bottomLeftWidgets.isEmpty()) {
            int maxRight = screenMargin;
            int maxBottom = 0;
            for (Rect2i widget : bottomLeftWidgets) {
                maxRight = Math.max(maxRight, widget.getX() + widget.getWidth());
                maxBottom = Math.max(maxBottom, widget.getY() + widget.getHeight());
            }
            x = maxRight + widgetGap;
            if (maxBottom > 0) {
                y = Math.min(logicalH - dockHeight - 2, maxBottom - dockHeight + 2);
            }
        }

        int maxX = Math.max(screenMargin, logicalW - dockWidth - screenMargin);
        x = Mth.clamp(x, screenMargin, maxX);
        y = Mth.clamp(y, screenMargin, Math.max(screenMargin, logicalH - dockHeight - 2));

        Rect2i candidate = new Rect2i(x, y, dockWidth, dockHeight);
        for (Rect2i obstacle : bottomCenterObstacles) {
            if (intersects(candidate, obstacle)) {
                int shiftedY = obstacle.getY() - dockHeight - widgetGap;
                if (shiftedY >= screenMargin) {
                    candidate = new Rect2i(x, shiftedY, dockWidth, dockHeight);
                }
                break;
            }
        }
        return candidate;
    }

    public static Rect2i calculatorButtonRect(Rect2i dock) {
        return new Rect2i(
            dock.getX() + shellPadX,
            dock.getY() + shellPadTop,
            buttonSize,
            buttonSize
        );
    }

    public static Rect2i executionButtonRect(Rect2i dock) {
        return new Rect2i(
            dock.getX() + shellPadX + buttonSize + buttonGap,
            dock.getY() + shellPadTop,
            buttonSize,
            buttonSize
        );
    }

    public static boolean contains(Rect2i rect, double x, double y) {
        return x >= rect.getX()
                && x < rect.getX() + rect.getWidth()
                && y >= rect.getY()
                && y < rect.getY() + rect.getHeight();
    }

    private static boolean intersects(Rect2i a, Rect2i b) {
        return a.getX() < b.getX() + b.getWidth()
                && a.getX() + a.getWidth() > b.getX()
                && a.getY() < b.getY() + b.getHeight()
                && a.getY() + a.getHeight() > b.getY();
    }

    private static Rect2i toLogicalRect(int vx, int vy, int vw, int vh, UiViewportScale scale) {
        if (scale.isIdentity()) {
            return new Rect2i(vx, vy, vw, vh);
        }
        int x0 = (int) Math.floor(scale.toLogicalX(vx));
        int y0 = (int) Math.floor(scale.toLogicalY(vy));
        int x1 = (int) Math.ceil(scale.toLogicalX(vx + vw));
        int y1 = (int) Math.ceil(scale.toLogicalY(vy + vh));
        return new Rect2i(x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0));
    }

    private static void renderOreUiActionButton(
        GuiGraphics graphics,
        Rect2i rect,
        CirrusThemeTextures textures,
        boolean dark,
        boolean hovered,
        boolean pressed,
        boolean active,
        ImageTexture icon,
        int drawIconSize
    ) {
        boolean depressed = pressed || active;
        VisualTexture bg;
        if (active) {
            if (dark) {
                bg = hovered ? darkSelectedHover : darkSelected;
            } else {
                bg = hovered ? lightSelectedHover : lightSelected;
            }
        } else if (pressed) {
            bg = dark ? darkPressed : lightPressed;
        } else {
            bg = hovered ? textures.buttonHover() : textures.buttonUp();
        }

        int drawY = depressed ? rect.getY() + 1 : rect.getY();
        int drawH = depressed ? Math.max(4, rect.getHeight() - 1) : rect.getHeight();
        bg.render(graphics, rect.getX(), drawY, rect.getWidth(), drawH);

        int size = Math.max(8, Math.min(rect.getWidth() - 4, drawIconSize));
        int iconX = rect.getX() + (rect.getWidth() - size) / 2;
        int iconY = rect.getY() + (rect.getHeight() - size) / 2 + (depressed ? 1 : 0);
        icon.render(graphics, iconX, iconY, size, size);
    }

    private static List<Component> calculatorTooltip() {
        String openKey = CalculatorInputKeyMappings.openWorkbench.getTranslatedKeyMessage().getString();
        var browseMapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        String browseKey = browseMapping.isUnbound()
                ? "-"
                : browseMapping.getTranslatedKeyMessage().getString();
        return List.of(
            CirrusLangs.Calculator.Jei.Open.tooltip.component(),
            CirrusLangs.Launcher.dockCalculatorHint.component(openKey, browseKey).withStyle(ChatFormatting.GRAY)
        );
    }

    private static List<Component> executionTooltip(boolean open) {
        Component title = (open
                ? CirrusLangs.Execution.Overlay.Control.panelClose
                : CirrusLangs.Execution.Overlay.Control.panelOpen).component();
        return List.of(title);
    }

    private static boolean shouldShowOn(@Nullable Screen screen) {
        if (!ExecutionOverlayClientConfig.edgeDockEnabled()) {
            return false;
        }
        if (screen == null || screen instanceof CalculatorScreen) {
            return false;
        }
        return screen instanceof AbstractContainerScreen<?>;
    }

    private static UiViewportScale currentScale() {
        return UiViewportScale.resolveWindow(ExecutionOverlayClientConfig.workbenchUiDensityPolicy());
    }

    private static void resetTransientState() {
        calcPressed = false;
        execPressed = false;
        lastRenderedScreen = null;
    }
}
