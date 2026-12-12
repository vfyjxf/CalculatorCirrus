package dev.vfyjxf.cirrus.ui.launcher;

import com.mojang.blaze3d.systems.RenderSystem;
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
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.exclusion.CaptureCadence;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenExclusionLease;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenExclusionQuery;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenOccupancySnapshot;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenRegionSensor;
import dev.vfyjxf.cloudlib.api.ui.inworld.space.OccupancyBitmap;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.util.ScreenUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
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
import java.util.Comparator;
import java.util.List;

/**
 * OreUI-styled bottom-left quick-launch dock providing access to the Calculator workbench
 * and the Execution Overlay toggle.
 *
 * <p>Automatically positions itself in the bottom toolbar row alongside existing bottom-left widgets
 * (such as guide books or Dark Mode Everywhere) using row-exact stencil obstacle detection so upper
 * container screens never trigger false center-bar avoidance. When the bottom row is too tight for
 * the dual-button dock (for example in small windows with JEI's centered search bar), it collapses
 * into a single compact OreUI trigger button that expands a floating hover menu containing both
 * actions without ever overlapping the container GUI.
 */
public final class CirrusEdgeDockOverlay {

    public enum DockMode {
        expanded,
        compact
    }

    public record DockLayout(DockMode mode, Rect2i bounds) {}

    public static final int buttonSize = 20;
    public static final int buttonGap = 3;
    public static final int shellPadX = 4;
    public static final int shellPadTop = 3;
    public static final int shellPadBottom = 6;
    public static final int dockWidth = shellPadX * 2 + buttonSize * 2 + buttonGap;
    public static final int dockHeight = shellPadTop + buttonSize + shellPadBottom;

    public static final int compactButtonSize = 18;
    public static final int compactShellPadX = 2;
    public static final int compactShellPadTop = 2;
    public static final int compactShellPadBottom = 4;
    public static final int compactWidth = compactShellPadX * 2 + compactButtonSize;
    public static final int compactHeight = compactShellPadTop + compactButtonSize + compactShellPadBottom;

    public static final int menuGap = 3;
    public static final int menuPadX = 4;
    public static final int menuPadTop = 4;
    public static final int menuPadBottom = 6;
    public static final int menuItemHeight = 20;
    public static final int menuItemGap = 3;
    public static final int menuMinWidth = 104;
    public static final int menuMaxWidth = 180;
    public static final int menuHeight = menuPadTop + menuItemHeight * 2 + menuItemGap + menuPadBottom;

    public static final int screenMargin = 4;
    public static final int widgetGap = 4;
    public static final int tightWidgetGap = 1;
    private static final int bottomToolbarZoneVanillaPx = 28;
    private static final int maxBottomToolbarWidgetHeightVanillaPx = 36;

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
    private static boolean triggerPressed;
    private static boolean compactMenuOpen;
    private static boolean compactMenuPinned;
    private static @Nullable Screen lastRenderedScreen;
    private static @Nullable ScreenExclusionLease activeStencilLease;
    private static @Nullable Screen cachedLayoutScreen;
    private static long cachedLayoutStencilVersion = Long.MIN_VALUE;
    private static int cachedLayoutLogicalW = -1;
    private static int cachedLayoutLogicalH = -1;
    private static int cachedLayoutVanillaW = -1;
    private static int cachedLayoutVanillaH = -1;
    private static int cachedLayoutGuiLeft = Integer.MIN_VALUE;
    private static int cachedLayoutGuiTop = Integer.MIN_VALUE;
    private static int cachedLayoutGuiW = -1;
    private static int cachedLayoutGuiH = -1;
    private static int cachedLayoutWidgetSig;
    private static @Nullable DockLayout cachedLayout;
    private static final DockMotionController motion = new DockMotionController();

    public record Presentation(boolean visible, DockMode mode, Rect2i bounds, float alpha) {}

    /**
     * Delays initial dock visibility briefly until the first GPU stencil occupancy snapshot settles
     * (with a bounded safety timeout when stencil is unavailable), then fades in at the settled anchor
     * and smoothly glides on subsequent layout updates instead of teleporting.
     */
    public static final class DockMotionController {
        public static final long initialSettleTimeoutMs = 180L;
        public static final long fadeInDurationMs = 110L;
        public static final float glideSpeed = 20f;
        public static final float enterLiftPx = 3f;

        private boolean opened;
        private long openedAtNanos;
        private boolean settled;
        private long revealedAtNanos;
        private final OreUiMotion.SmoothValue smoothX = new OreUiMotion.SmoothValue();
        private final OreUiMotion.SmoothValue smoothY = new OreUiMotion.SmoothValue();
        private @Nullable Presentation lastPresented;

        public void reset() {
            opened = false;
            openedAtNanos = 0L;
            settled = false;
            revealedAtNanos = 0L;
            smoothX.reset();
            smoothY.reset();
            lastPresented = null;
        }

        public Presentation step(DockLayout target, boolean hasStencilData, long nowNanos, boolean reducedMotion) {
            if (!opened) {
                opened = true;
                openedAtNanos = nowNanos;
            }
            if (!settled) {
                long waitedMs = Math.max(0L, (nowNanos - openedAtNanos) / 1_000_000L);
                if (!hasStencilData && waitedMs < initialSettleTimeoutMs) {
                    Presentation hidden = new Presentation(false, target.mode(), target.bounds(), 0f);
                    lastPresented = hidden;
                    return hidden;
                }
                settled = true;
                revealedAtNanos = nowNanos;
                smoothX.snap(target.bounds().getX(), nowNanos);
                smoothY.snap(target.bounds().getY(), nowNanos);
            }
            long revealElapsedMs = Math.max(0L, (nowNanos - revealedAtNanos) / 1_000_000L);
            float alpha = OreUiMotion.cubicOut(revealElapsedMs, fadeInDurationMs, reducedMotion);
            float x = smoothX.update(target.bounds().getX(), glideSpeed, nowNanos, reducedMotion);
            float y = smoothY.update(target.bounds().getY(), glideSpeed, nowNanos, reducedMotion);
            int liftY = reducedMotion ? 0 : Math.round((1f - alpha) * enterLiftPx);
            Rect2i presentedBounds = new Rect2i(
                Math.round(x),
                Math.round(y) + liftY,
                target.bounds().getWidth(),
                target.bounds().getHeight()
            );
            Presentation result = new Presentation(true, target.mode(), presentedBounds, alpha);
            lastPresented = result;
            return result;
        }

        public @Nullable Presentation lastPresented() {
            return lastPresented;
        }
    }

    private CirrusEdgeDockOverlay() {}

    public static void render(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (!shouldShowOn(screen)) {
            if (lastRenderedScreen != null) {
                resetTransientState();
            }
            return;
        }
        if (screen != lastRenderedScreen) {
            resetTransientState();
            lastRenderedScreen = screen;
        }
        installStencilLease();
        UiDensityPolicy policy = ExecutionOverlayClientConfig.workbenchUiDensityPolicy();
        UiViewportScale scale = UiViewportScale.resolveWindow(policy);
        int logicalW = scale.logicalWidth();
        int logicalH = scale.logicalHeight();
        if (logicalW < 120 || logicalH < 96) {
            return;
        }

        DockLayout targetLayout = resolveDockLayout(screen, scale);
        boolean hasStencilData = latestStencilBitmap(screen) != null;
        Presentation presentation = motion.step(
            targetLayout,
            hasStencilData,
            System.nanoTime(),
            OreUiMotion.reducedMotion()
        );
        if (!presentation.visible() || presentation.alpha() <= 0.01f) {
            return;
        }
        Rect2i dock = presentation.bounds();
        float alpha = presentation.alpha();

        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        WorkbenchThemeMode mode = ExecutionOverlayClientConfig.workbenchTheme();
        CirrusPalette palette = CirrusPalette.of(mode);
        CirrusThemeTextures textures = CirrusThemeTextures.declared(mode);
        boolean dark = OreUiPaint.isDark(palette);
        boolean execOpen = ExecutionOverlayOpenState.open();

        GuiGraphics graphics = event.getGuiGraphics();

        if (presentation.mode() == DockMode.expanded) {
            compactMenuOpen = false;
            compactMenuPinned = false;
            triggerPressed = false;
            renderExpandedDock(graphics, policy, dock, mouseX, mouseY, mode, textures, dark, execOpen, alpha);
            return;
        }

        Font font = Minecraft.getInstance().font;
        Component calcLabel = calculatorActionLabel();
        Component execLabel = executionActionLabel(execOpen);
        int menuWidth = computeCompactMenuWidth(font, calcLabel, execLabel);
        Rect2i menuRect = resolveCompactMenuRect(dock, logicalW, logicalH, menuWidth);

        if (contains(dock, mouseX, mouseY)) {
            compactMenuOpen = true;
        } else if (compactMenuOpen && !compactMenuPinned && !isPointInCompactMenuZone(dock, menuRect, mouseX, mouseY)) {
            compactMenuOpen = false;
        }

        renderCompactDock(
            graphics,
            policy,
            font,
            dock,
            menuRect,
            calcLabel,
            execLabel,
            mouseX,
            mouseY,
            mode,
            palette,
            textures,
            dark,
            execOpen,
            alpha
        );
    }

    private static void renderExpandedDock(
        GuiGraphics graphics,
        UiDensityPolicy policy,
        Rect2i dock,
        double mouseX,
        double mouseY,
        WorkbenchThemeMode mode,
        CirrusThemeTextures textures,
        boolean dark,
        boolean execOpen,
        float alpha
    ) {
        Rect2i calcRect = calculatorButtonRect(dock);
        Rect2i execRect = executionButtonRect(dock);
        boolean calcHovered = contains(calcRect, mouseX, mouseY);
        boolean execHovered = contains(execRect, mouseX, mouseY);

        ScreenRegionSensor.instance().runUnrecorded(graphics, () -> UiScaleScope.renderScaled(graphics, policy, activeScale -> {
            List<Component> pendingTooltip = null;
            boolean fading = alpha < 0.999f;
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 340f);
            if (fading) {
                graphics.flush();
                RenderSystem.enableBlend();
                RenderSystem.setShaderColor(1f, 1f, 1f, alpha);
            }
            try {
                textures.dockIsland().render(graphics, dock.getX(), dock.getY(), dock.getWidth(), dock.getHeight());

                ImageTexture calcIcon = resolveCalculatorIcon(calcHovered, calcPressed, mode);
                ImageTexture execIcon = resolveExecutionIcon(execHovered, execPressed, execOpen, mode);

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
            } finally {
                if (fading) {
                    graphics.flush();
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                }
                graphics.pose().popPose();
            }

            renderTooltipIfPresent(graphics, pendingTooltip, mouseX, mouseY);
        }));
    }

    private static void renderCompactDock(
        GuiGraphics graphics,
        UiDensityPolicy policy,
        Font font,
        Rect2i dock,
        Rect2i menuRect,
        Component calcLabel,
        Component execLabel,
        double mouseX,
        double mouseY,
        WorkbenchThemeMode mode,
        CirrusPalette palette,
        CirrusThemeTextures textures,
        boolean dark,
        boolean execOpen,
        float alpha
    ) {
        Rect2i triggerRect = compactTriggerButtonRect(dock);
        boolean triggerHovered = contains(triggerRect, mouseX, mouseY);
        boolean menuVisible = compactMenuOpen;
        Rect2i calcItemRect = compactMenuCalculatorRect(menuRect);
        Rect2i execItemRect = compactMenuExecutionRect(menuRect);
        boolean calcHovered = menuVisible && contains(calcItemRect, mouseX, mouseY);
        boolean execHovered = menuVisible && contains(execItemRect, mouseX, mouseY);

        ScreenRegionSensor.instance().runUnrecorded(graphics, () -> UiScaleScope.renderScaled(graphics, policy, activeScale -> {
            List<Component> pendingTooltip = null;
            boolean fading = alpha < 0.999f;
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 340f);
            if (fading) {
                graphics.flush();
                RenderSystem.enableBlend();
                RenderSystem.setShaderColor(1f, 1f, 1f, alpha);
            }
            try {
                // Compact single-button trigger island
                textures.dockIsland().render(graphics, dock.getX(), dock.getY(), dock.getWidth(), dock.getHeight());

                ImageTexture triggerIcon = resolveCalculatorIcon(triggerHovered || menuVisible, triggerPressed, mode);
                renderOreUiActionButton(
                    graphics,
                    triggerRect,
                    textures,
                    dark,
                    triggerHovered || menuVisible,
                    triggerPressed,
                    compactMenuPinned,
                    triggerIcon,
                    13
                );

                // Tiny upward chevron indicator at top-center of trigger button
                int caretColor = (triggerHovered || menuVisible)
                        ? (dark ? 0xFFEAF2FF : 0xFF1D4E89)
                        : (dark ? 0xFFB8C7DC : 0xFF4A596E);
                int caretCx = triggerRect.getX() + triggerRect.getWidth() / 2;
                int caretY = triggerRect.getY() + (triggerPressed || compactMenuPinned ? 3 : 2);
                graphics.fill(caretCx, caretY, caretCx + 1, caretY + 1, caretColor);
                graphics.fill(caretCx - 1, caretY + 1, caretCx + 2, caretY + 2, caretColor);

                // Active execution overlay status pip in bottom-right corner of trigger button
                if (execOpen) {
                    int pipX = triggerRect.getX() + triggerRect.getWidth() - 5;
                    int pipY = triggerRect.getY() + triggerRect.getHeight() - 5;
                    int border = dark ? 0xFF0E1A2B : 0xFF1A3A63;
                    int fill = 0xFF5BA0F5;
                    graphics.fill(pipX - 1, pipY - 1, pipX + 4, pipY + 4, border);
                    graphics.fill(pipX, pipY, pipX + 3, pipY + 3, fill);
                }

                // Hover-expanded floating OreUI menu holding both actions (rendered above ExecutionOverlay & JEI)
                if (menuVisible) {
                    graphics.flush();
                    graphics.pose().translate(0f, 0f, 80f);
                    // Soft drop shadow behind floating menu so it separates cleanly from container slots
                    graphics.fill(
                        menuRect.getX() + 2,
                        menuRect.getY() + 2,
                        menuRect.getX() + menuRect.getWidth() + 2,
                        menuRect.getY() + menuRect.getHeight() + 2,
                        0x66000000
                    );
                    textures.dockIsland().render(
                        graphics,
                        menuRect.getX(),
                        menuRect.getY(),
                        menuRect.getWidth(),
                        menuRect.getHeight()
                    );

                    ImageTexture calcIcon = resolveCalculatorIcon(calcHovered, calcPressed, mode);
                    ImageTexture execIcon = resolveExecutionIcon(execHovered, execPressed, execOpen, mode);

                    renderOreUiMenuActionRow(
                        graphics,
                        font,
                        calcItemRect,
                        textures,
                        palette,
                        dark,
                        calcHovered,
                        calcPressed,
                        false,
                        calcIcon,
                        calcLabel
                    );
                    renderOreUiMenuActionRow(
                        graphics,
                        font,
                        execItemRect,
                        textures,
                        palette,
                        dark,
                        execHovered,
                        execPressed,
                        execOpen,
                        execIcon,
                        execLabel
                    );

                    if (calcHovered) {
                        pendingTooltip = calculatorMenuHintTooltip();
                    }
                }
            } finally {
                if (fading) {
                    graphics.flush();
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                }
                graphics.pose().popPose();
            }

            renderTooltipIfPresent(graphics, pendingTooltip, mouseX, mouseY);
        }));
    }

    public static void mousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT || !shouldShowOn(event.getScreen())) {
            return;
        }
        Presentation presented = motion.lastPresented();
        if (presented == null || !presented.visible()) {
            return;
        }
        UiViewportScale scale = currentScale();
        DockMode mode = presented.mode();
        Rect2i dock = presented.bounds();
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        if (mode == DockMode.expanded) {
            if (contains(calculatorButtonRect(dock), mouseX, mouseY)) {
                calcPressed = true;
                execPressed = false;
                triggerPressed = false;
                event.setCanceled(true);
                return;
            }
            if (contains(executionButtonRect(dock), mouseX, mouseY)) {
                execPressed = true;
                calcPressed = false;
                triggerPressed = false;
                event.setCanceled(true);
            }
            return;
        }

        // Compact mode: check floating menu first, then trigger button
        if (compactMenuOpen) {
            Rect2i menuRect = resolveCurrentCompactMenuRect(dock, scale);
            if (contains(compactMenuCalculatorRect(menuRect), mouseX, mouseY)) {
                calcPressed = true;
                execPressed = false;
                triggerPressed = false;
                event.setCanceled(true);
                return;
            }
            if (contains(compactMenuExecutionRect(menuRect), mouseX, mouseY)) {
                execPressed = true;
                calcPressed = false;
                triggerPressed = false;
                event.setCanceled(true);
                return;
            }
            if (contains(menuRect, mouseX, mouseY)) {
                event.setCanceled(true);
                return;
            }
        }

        if (contains(compactTriggerButtonRect(dock), mouseX, mouseY) || contains(dock, mouseX, mouseY)) {
            triggerPressed = true;
            calcPressed = false;
            execPressed = false;
            compactMenuOpen = true;
            event.setCanceled(true);
            return;
        }

        // Clicked outside trigger & menu -> unpin/close menu without swallowing the container click
        if (compactMenuOpen || compactMenuPinned) {
            compactMenuOpen = false;
            compactMenuPinned = false;
        }
    }

    public static void mouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        if (!calcPressed && !execPressed && !triggerPressed) {
            return;
        }
        boolean wasCalc = calcPressed;
        boolean wasExec = execPressed;
        boolean wasTrigger = triggerPressed;
        calcPressed = false;
        execPressed = false;
        triggerPressed = false;

        if (!shouldShowOn(event.getScreen())) {
            return;
        }
        Presentation presented = motion.lastPresented();
        UiViewportScale scale = currentScale();
        DockMode mode;
        Rect2i dock;
        if (presented != null && presented.visible()) {
            mode = presented.mode();
            dock = presented.bounds();
        } else {
            DockLayout layout = resolveDockLayout(event.getScreen(), scale);
            mode = layout.mode();
            dock = layout.bounds();
        }
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        if (mode == DockMode.expanded) {
            if (wasCalc && contains(calculatorButtonRect(dock), mouseX, mouseY)) {
                CirrusUiSound.playClickSound();
                Minecraft.getInstance().setScreen(new CalculatorScreen());
            } else if (wasExec && contains(executionButtonRect(dock), mouseX, mouseY)) {
                ExecutionOverlayOpenState.toggle(ExecutionOverlay.activePlanVersion());
                CirrusUiSound.playClickSound();
            }
            event.setCanceled(true);
            return;
        }

        Rect2i menuRect = resolveCurrentCompactMenuRect(dock, scale);
        if (wasCalc && contains(compactMenuCalculatorRect(menuRect), mouseX, mouseY)) {
            compactMenuOpen = false;
            compactMenuPinned = false;
            CirrusUiSound.playClickSound();
            Minecraft.getInstance().setScreen(new CalculatorScreen());
        } else if (wasExec && contains(compactMenuExecutionRect(menuRect), mouseX, mouseY)) {
            ExecutionOverlayOpenState.toggle(ExecutionOverlay.activePlanVersion());
            CirrusUiSound.playClickSound();
        } else if (wasTrigger && (contains(compactTriggerButtonRect(dock), mouseX, mouseY) || contains(dock, mouseX, mouseY))) {
            compactMenuPinned = !compactMenuPinned;
            compactMenuOpen = true;
            CirrusUiSound.playClickSound();
        }
        event.setCanceled(true);
    }

    public static void onScreenClosing(ScreenEvent.Closing event) {
        resetTransientState();
    }

    /**
     * Returns the dock's resting bounds in {@code scale}'s logical coordinates when the dock is
     * actively displayed on {@code screen}, or {@code null} when hidden.
     * Does not include the transient hover menu in compact mode so adjacent overlays stay stable.
     */
    public static @Nullable Rect2i currentDockBounds(@Nullable Screen screen, @Nullable UiViewportScale scale) {
        if (!shouldShowOn(screen) || screen == null) {
            return null;
        }
        UiViewportScale resolved = scale != null ? scale : currentScale();
        if (resolved.logicalWidth() < 120 || resolved.logicalHeight() < 96) {
            return null;
        }
        return resolveDockLayout(screen, resolved).bounds();
    }

    // --- Pure Geometry Helpers (Unit-Testable) ---

    public static DockLayout resolveDockLayout(Screen screen, UiViewportScale scale) {
        int logicalW = scale.logicalWidth();
        int logicalH = scale.logicalHeight();
        int vanillaH = screen.height;
        int vanillaW = screen.width;
        int guiLeft = Integer.MIN_VALUE;
        int guiTop = Integer.MIN_VALUE;
        int guiW = -1;
        int guiH = -1;
        if (screen instanceof AbstractContainerScreen<?> container) {
            guiLeft = container.getGuiLeft();
            guiTop = container.getGuiTop();
            guiW = container.getXSize();
            guiH = container.getYSize();
        }
        ScreenOccupancySnapshot snapshot = ScreenRegionSensor.instance().latest(screen).orElse(null);
        ScreenOccupancySnapshot stencilSnapshot = (snapshot != null && snapshot.hasStencilData()) ? snapshot : null;
        long stencilVersion = stencilSnapshot != null ? stencilSnapshot.version() : -1L;
        int widgetSig = computeBottomWidgetSignature(screen, vanillaH);

        DockLayout cached = cachedLayout;
        if (cached != null
                && cachedLayoutScreen == screen
                && cachedLayoutStencilVersion == stencilVersion
                && cachedLayoutLogicalW == logicalW
                && cachedLayoutLogicalH == logicalH
                && cachedLayoutVanillaW == vanillaW
                && cachedLayoutVanillaH == vanillaH
                && cachedLayoutGuiLeft == guiLeft
                && cachedLayoutGuiTop == guiTop
                && cachedLayoutGuiW == guiW
                && cachedLayoutGuiH == guiH
                && cachedLayoutWidgetSig == widgetSig) {
            return cached;
        }

        List<Rect2i> bottomLeftWidgets = new ArrayList<>();
        List<Rect2i> bottomOtherWidgets = new ArrayList<>();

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
            boolean isToolbarSized = vh <= maxBottomToolbarWidgetHeightVanillaPx
                    && vy >= vanillaH - maxBottomToolbarWidgetHeightVanillaPx - 4;
            if (isToolbarSized && vx < vanillaW / 2 && vx + vw <= vanillaW / 2 + 20) {
                bottomLeftWidgets.add(logicalRect);
            } else {
                bottomOtherWidgets.add(logicalRect);
            }
        }

        Rect2i containerRect = resolveContainerRect(screen, scale);
        OccupancyBitmap bitmap = stencilSnapshot != null ? stencilSnapshot.bitmap() : null;

        DockLayout resolved;
        if (bitmap == null) {
            resolved = resolveDockLayout(
                logicalW,
                logicalH,
                bottomLeftWidgets,
                bottomOtherWidgets,
                List.of(),
                containerRect
            );
        } else {
            // First compute target bottom-toolbar vertical band without container GUI bleed-in,
            // then extract row-exact horizontal stencil obstacles strictly inside that vertical band.
            List<Rect2i> alignmentStencil = extractToolbarAlignmentObstacles(bitmap, scale, containerRect);
            int preferredX = computePreferredX(logicalW, bottomLeftWidgets, dockWidth);
            int baseY = computeBaseY(logicalH, bottomLeftWidgets, dockHeight);
            int alignedY = alignYToBottomToolbar(logicalH, baseY, preferredX, dockWidth, dockHeight, alignmentStencil);
            List<Rect2i> rowExactStencil = extractBandObstacles(
                bitmap,
                scale,
                alignedY - 2,
                alignedY + dockHeight + 2,
                bottomLeftWidgets
            );
            resolved = resolveDockLayout(
                logicalW,
                logicalH,
                bottomLeftWidgets,
                bottomOtherWidgets,
                rowExactStencil,
                alignmentStencil,
                containerRect
            );
        }

        cachedLayoutScreen = screen;
        cachedLayoutStencilVersion = stencilVersion;
        cachedLayoutLogicalW = logicalW;
        cachedLayoutLogicalH = logicalH;
        cachedLayoutVanillaW = vanillaW;
        cachedLayoutVanillaH = vanillaH;
        cachedLayoutGuiLeft = guiLeft;
        cachedLayoutGuiTop = guiTop;
        cachedLayoutGuiW = guiW;
        cachedLayoutGuiH = guiH;
        cachedLayoutWidgetSig = widgetSig;
        cachedLayout = resolved;
        return resolved;
    }

    private static int computeBottomWidgetSignature(Screen screen, int vanillaH) {
        int sig = 1;
        int cutoffY = vanillaH - bottomToolbarZoneVanillaPx;
        for (GuiEventListener listener : screen.children()) {
            if (!(listener instanceof AbstractWidget widget) || !widget.visible) {
                continue;
            }
            int vw = widget.getWidth();
            int vh = widget.getHeight();
            if (vw <= 0 || vh <= 0) {
                continue;
            }
            int vy = widget.getY();
            if (vy + vh < cutoffY) {
                continue;
            }
            sig = 31 * sig + widget.getX();
            sig = 31 * sig + vy;
            sig = 31 * sig + vw;
            sig = 31 * sig + vh;
        }
        return sig;
    }

    public static Rect2i resolveDockRect(Screen screen, UiViewportScale scale) {
        return resolveDockLayout(screen, scale).bounds();
    }

    public static Rect2i resolveDockRect(
        int logicalW,
        int logicalH,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles
    ) {
        return resolveDockLayout(logicalW, logicalH, bottomLeftWidgets, bottomCenterObstacles, List.of(), null)
                .bounds();
    }

    /**
     * Resolves the dock rectangle using the adaptive expanded/compact layout algorithm.
     */
    public static Rect2i resolveDockRect(
        int logicalW,
        int logicalH,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles,
        List<Rect2i> stencilObstacles
    ) {
        return resolveDockLayout(
            logicalW,
            logicalH,
            bottomLeftWidgets,
            bottomCenterObstacles,
            stencilObstacles,
            null
        ).bounds();
    }

    /**
     * Resolves the adaptive dock layout ({@link DockMode#expanded} or {@link DockMode#compact}):
     * <ol>
     *   <li>Try placing the full dual-button dock on the bottom toolbar row, sliding horizontally into
     *       the nearest unobstructed gap while avoiding bottom widgets, bottom-row stencil chrome, and
     *       the container GUI.</li>
     *   <li>If no unobstructed horizontal gap fits {@link #dockWidth} (e.g. small window with centered
     *       JEI search bar), collapse into a single compact trigger button ({@link #compactWidth}) in
     *       the nearest unobstructed bottom-row gap (hovering opens the action menu).</li>
     *   <li>If even the compact trigger button has no horizontal gap on the bottom row, anchor it in
     *       the left strip strictly outside {@code containerRect} directly above the bottom-left widgets
     *       so it never overlaps the container GUI.</li>
     * </ol>
     */
    public static DockLayout resolveDockLayout(
        int logicalW,
        int logicalH,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles,
        List<Rect2i> stencilObstacles,
        @Nullable Rect2i containerRect
    ) {
        return resolveDockLayout(
            logicalW,
            logicalH,
            bottomLeftWidgets,
            bottomCenterObstacles,
            stencilObstacles,
            stencilObstacles,
            containerRect
        );
    }

    private static DockLayout resolveDockLayout(
        int logicalW,
        int logicalH,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles,
        List<Rect2i> rowStencilObstacles,
        List<Rect2i> alignmentStencilObstacles,
        @Nullable Rect2i containerRect
    ) {
        // Never cross past the container GUI's right edge into the right-hand ingredient list area
        // (e.g. JEI's item panel when JEI's search bar is centered and leaves the bottom-right open).
        int horizontalRightBound = containerRect != null
                ? Math.min(logicalW - screenMargin, containerRect.getX() + containerRect.getWidth())
                : logicalW - screenMargin;

        // --- Priority 1: Full dual-button dock on the bottom toolbar row ---
        int preferredExpandedX = computePreferredX(logicalW, bottomLeftWidgets, dockWidth);
        int baseExpandedY = computeBaseY(logicalH, bottomLeftWidgets, dockHeight);
        int expandedY = alignmentStencilObstacles.isEmpty()
                ? baseExpandedY
                : alignYToBottomToolbar(
                    logicalH,
                    baseExpandedY,
                    preferredExpandedX,
                    dockWidth,
                    dockHeight,
                    alignmentStencilObstacles
                );

        List<Rect2i> expandedBandObstacles = collectBandObstacles(
            expandedY,
            dockHeight,
            bottomLeftWidgets,
            bottomCenterObstacles,
            rowStencilObstacles,
            containerRect
        );
        Rect2i expandedCandidate = new Rect2i(preferredExpandedX, expandedY, dockWidth, dockHeight);
        if (expandedCandidate.getX() + expandedCandidate.getWidth() <= horizontalRightBound
                && !collidesWithAny(expandedCandidate, expandedBandObstacles)) {
            return new DockLayout(DockMode.expanded, expandedCandidate);
        }

        Integer expandedHorizontalX = findNearestHorizontalSlot(
            horizontalRightBound,
            preferredExpandedX,
            dockWidth,
            widgetGap,
            expandedBandObstacles
        );
        if (expandedHorizontalX != null) {
            int finalY = alignmentStencilObstacles.isEmpty()
                    ? expandedY
                    : alignYToBottomToolbar(
                        logicalH,
                        expandedY,
                        expandedHorizontalX,
                        dockWidth,
                        dockHeight,
                        alignmentStencilObstacles
                    );
            Rect2i horizontalCandidate = new Rect2i(expandedHorizontalX, finalY, dockWidth, dockHeight);
            if (!collidesWithAny(horizontalCandidate, expandedBandObstacles)) {
                return new DockLayout(DockMode.expanded, horizontalCandidate);
            }
            return new DockLayout(DockMode.expanded, new Rect2i(expandedHorizontalX, expandedY, dockWidth, dockHeight));
        }

        // --- Priority 2: Compact single trigger button on the bottom toolbar row ---
        int preferredCompactX = computePreferredX(logicalW, bottomLeftWidgets, compactWidth);
        int baseCompactY = computeBaseY(logicalH, bottomLeftWidgets, compactHeight);
        int compactY = alignmentStencilObstacles.isEmpty()
                ? baseCompactY
                : alignYToBottomToolbar(
                    logicalH,
                    baseCompactY,
                    preferredCompactX,
                    compactWidth,
                    compactHeight,
                    alignmentStencilObstacles
                );

        List<Rect2i> compactBandObstacles = collectBandObstacles(
            compactY,
            compactHeight,
            bottomLeftWidgets,
            bottomCenterObstacles,
            rowStencilObstacles,
            containerRect
        );
        Rect2i compactCandidate = new Rect2i(preferredCompactX, compactY, compactWidth, compactHeight);
        if (compactCandidate.getX() + compactCandidate.getWidth() <= horizontalRightBound
                && !collidesWithAny(compactCandidate, compactBandObstacles)) {
            return new DockLayout(DockMode.compact, compactCandidate);
        }

        Integer compactHorizontalX = findNearestHorizontalSlot(
            horizontalRightBound,
            preferredCompactX,
            compactWidth,
            widgetGap,
            compactBandObstacles,
            false
        );
        if (compactHorizontalX == null) {
            compactHorizontalX = findNearestHorizontalSlot(
                horizontalRightBound,
                preferredCompactX,
                compactWidth,
                tightWidgetGap,
                compactBandObstacles,
                true
            );
        }
        if (compactHorizontalX == null) {
            compactHorizontalX = findNearestHorizontalSlot(
                horizontalRightBound,
                preferredCompactX,
                compactWidth,
                0,
                compactBandObstacles,
                true
            );
        }
        if (compactHorizontalX != null) {
            int finalCompactY = alignmentStencilObstacles.isEmpty()
                    ? compactY
                    : alignYToBottomToolbar(
                        logicalH,
                        compactY,
                        compactHorizontalX,
                        compactWidth,
                        compactHeight,
                        alignmentStencilObstacles
                    );
            Rect2i horizontalCompact = new Rect2i(compactHorizontalX, finalCompactY, compactWidth, compactHeight);
            if (!collidesWithAny(horizontalCompact, compactBandObstacles)) {
                return new DockLayout(DockMode.compact, horizontalCompact);
            }
            return new DockLayout(DockMode.compact, new Rect2i(compactHorizontalX, compactY, compactWidth, compactHeight));
        }

        // --- Priority 3: Compact trigger button stacked in the unobstructed left strip (outside containerRect) ---
        int anchorX = screenMargin;
        if (containerRect != null) {
            int leftStripMaxX = containerRect.getX() - widgetGap - compactWidth;
            if (leftStripMaxX >= screenMargin) {
                anchorX = screenMargin;
            } else {
                int rightStripX = containerRect.getX() + containerRect.getWidth() + widgetGap;
                if (rightStripX + compactWidth <= logicalW - screenMargin) {
                    anchorX = rightStripX;
                } else {
                    anchorX = screenMargin;
                }
            }
        }

        int minAnchorObstacleY = compactY;
        for (Rect2i obstacle : compactBandObstacles) {
            if (obstacle.getX() < anchorX + compactWidth && obstacle.getX() + obstacle.getWidth() > anchorX) {
                minAnchorObstacleY = Math.min(minAnchorObstacleY, obstacle.getY());
            }
        }
        if (minAnchorObstacleY == compactY && !bottomLeftWidgets.isEmpty()) {
            for (Rect2i widget : bottomLeftWidgets) {
                minAnchorObstacleY = Math.min(minAnchorObstacleY, widget.getY());
            }
        }
        int shiftedY = minAnchorObstacleY - compactHeight - widgetGap;
        if (shiftedY >= screenMargin) {
            Rect2i stacked = new Rect2i(anchorX, shiftedY, compactWidth, compactHeight);
            if (containerRect == null || !intersects(stacked, containerRect)) {
                return new DockLayout(DockMode.compact, stacked);
            }
        }

        // --- Priority 4: Extreme tiny-viewport fallback clamped at bottom-left ---
        int fallbackY = Math.max(screenMargin, logicalH - compactHeight - screenMargin);
        return new DockLayout(DockMode.compact, new Rect2i(screenMargin, fallbackY, compactWidth, compactHeight));
    }

    private static int computePreferredX(int logicalW, List<Rect2i> bottomLeftWidgets, int width) {
        int x = screenMargin;
        if (!bottomLeftWidgets.isEmpty()) {
            int maxRight = screenMargin;
            for (Rect2i widget : bottomLeftWidgets) {
                maxRight = Math.max(maxRight, widget.getX() + widget.getWidth());
            }
            x = maxRight + widgetGap;
        }
        int maxX = Math.max(screenMargin, logicalW - width - screenMargin);
        return Mth.clamp(x, screenMargin, maxX);
    }

    private static int computeBaseY(int logicalH, List<Rect2i> bottomLeftWidgets, int height) {
        int y = Math.max(screenMargin, logicalH - height - screenMargin);
        if (!bottomLeftWidgets.isEmpty()) {
            int minTop = Integer.MAX_VALUE;
            int maxBottom = 0;
            for (Rect2i widget : bottomLeftWidgets) {
                minTop = Math.min(minTop, widget.getY());
                maxBottom = Math.max(maxBottom, widget.getY() + widget.getHeight());
            }
            if (maxBottom > minTop) {
                int centered = minTop + Math.round((maxBottom - minTop - height) / 2.0f);
                y = centered;
            }
        }
        return Mth.clamp(y, screenMargin, Math.max(screenMargin, logicalH - height - 2));
    }

    private static int alignYToBottomToolbar(
        int logicalH,
        int fallbackY,
        int dockX,
        int width,
        int height,
        List<Rect2i> stencilObstacles
    ) {
        int bandTop = Math.max(0, fallbackY - height);
        int maxToolbarHeight = Math.max(height * 2, 56);
        Rect2i nearest = null;
        int nearestDist = Integer.MAX_VALUE;
        int dockRight = dockX + width;

        for (Rect2i obstacle : stencilObstacles) {
            if (obstacle == null || obstacle.getWidth() <= 0 || obstacle.getHeight() <= 0) {
                continue;
            }
            if (obstacle.getHeight() > maxToolbarHeight) {
                continue;
            }
            int obsTop = obstacle.getY();
            int obsBottom = obsTop + obstacle.getHeight();
            if (obsBottom < bandTop || obsTop > logicalH) {
                continue;
            }
            int obsLeft = obstacle.getX();
            int obsRight = obsLeft + obstacle.getWidth();
            int horizDist = obsRight < dockX ? (dockX - obsRight) : (obsLeft > dockRight ? (obsLeft - dockRight) : 0);
            if (horizDist < nearestDist) {
                nearestDist = horizDist;
                nearest = obstacle;
            }
        }
        if (nearest == null) {
            return fallbackY;
        }
        int alignedY = nearest.getY() + Math.round((nearest.getHeight() - height) / 2.0f);
        int maxY = Math.max(screenMargin, logicalH - height - screenMargin);
        return Mth.clamp(alignedY, screenMargin, maxY);
    }

    private static List<Rect2i> collectBandObstacles(
        int bandY,
        int bandHeight,
        List<Rect2i> bottomLeftWidgets,
        List<Rect2i> bottomCenterObstacles,
        List<Rect2i> stencilObstacles,
        @Nullable Rect2i containerRect
    ) {
        int bandTop = bandY - 2;
        int bandBottom = bandY + bandHeight + 2;
        List<Rect2i> out = new ArrayList<>();
        appendBandOverlaps(bottomLeftWidgets, bandTop, bandBottom, out);
        appendBandOverlaps(bottomCenterObstacles, bandTop, bandBottom, out);
        appendBandOverlaps(stencilObstacles, bandTop, bandBottom, out);
        if (containerRect != null && containerRect.getWidth() > 0 && containerRect.getHeight() > 0) {
            int top = containerRect.getY();
            int bottom = top + containerRect.getHeight();
            if (top < bandBottom && bottom > bandTop) {
                out.add(containerRect);
            }
        }
        return out;
    }

    private static void appendBandOverlaps(List<Rect2i> source, int bandTop, int bandBottom, List<Rect2i> out) {
        for (Rect2i rect : source) {
            if (rect == null || rect.getWidth() <= 0 || rect.getHeight() <= 0) {
                continue;
            }
            int top = rect.getY();
            int bottom = top + rect.getHeight();
            if (top < bandBottom && bottom > bandTop) {
                out.add(rect);
            }
        }
    }

    private static boolean collidesWithAny(Rect2i candidate, List<Rect2i> obstacles) {
        for (Rect2i obstacle : obstacles) {
            if (intersects(candidate, obstacle)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable Integer findNearestHorizontalSlot(
        int rightBound,
        int preferredX,
        int targetWidth,
        int gap,
        List<Rect2i> bandObstacles
    ) {
        return findNearestHorizontalSlot(rightBound, preferredX, targetWidth, gap, bandObstacles, false);
    }

    private static @Nullable Integer findNearestHorizontalSlot(
        int rightBound,
        int preferredX,
        int targetWidth,
        int gap,
        List<Rect2i> bandObstacles,
        boolean centerInNarrowGap
    ) {
        int leftBound = screenMargin;
        if (rightBound - leftBound < targetWidth) {
            return null;
        }

        List<int[]> blocked = new ArrayList<>(bandObstacles.size());
        for (Rect2i obstacle : bandObstacles) {
            int x0 = Math.max(leftBound, obstacle.getX() - gap);
            int x1 = Math.min(rightBound, obstacle.getX() + obstacle.getWidth() + gap);
            if (x1 > x0) {
                blocked.add(new int[]{x0, x1});
            }
        }
        blocked.sort(Comparator.comparingInt(a -> a[0]));

        List<int[]> merged = new ArrayList<>(blocked.size());
        for (int[] interval : blocked) {
            if (merged.isEmpty() || interval[0] > merged.getLast()[1]) {
                merged.add(interval);
            } else {
                merged.getLast()[1] = Math.max(merged.getLast()[1], interval[1]);
            }
        }

        Integer bestX = null;
        int bestDist = Integer.MAX_VALUE;
        int cursor = leftBound;
        for (int[] interval : merged) {
            int gapW = interval[0] - cursor;
            if (gapW >= targetWidth) {
                int candidateX = centerInNarrowGap && gapW <= targetWidth * 2
                        ? cursor + (gapW - targetWidth) / 2
                        : Mth.clamp(preferredX, cursor, interval[0] - targetWidth);
                int dist = Math.abs(candidateX - preferredX);
                if (dist < bestDist || (dist == bestDist && bestX != null && candidateX > bestX)) {
                    bestDist = dist;
                    bestX = candidateX;
                }
            }
            cursor = Math.max(cursor, interval[1]);
        }
        int tailGapW = rightBound - cursor;
        if (tailGapW >= targetWidth) {
            int candidateX = centerInNarrowGap && tailGapW <= targetWidth * 2
                    ? cursor + (tailGapW - targetWidth) / 2
                    : Mth.clamp(preferredX, cursor, rightBound - targetWidth);
            int dist = Math.abs(candidateX - preferredX);
            if (dist < bestDist || (dist == bestDist && bestX != null && candidateX > bestX)) {
                bestX = candidateX;
            }
        }
        return bestX;
    }

    private static @Nullable Rect2i resolveContainerRect(Screen screen, UiViewportScale scale) {
        if (!(screen instanceof AbstractContainerScreen<?> container)) {
            return null;
        }
        int gw = container.getXSize();
        int gh = container.getYSize();
        if (gw <= 0 || gh <= 0) {
            return null;
        }
        return toLogicalRect(container.getGuiLeft(), container.getGuiTop(), gw, gh, scale);
    }

    /**
     * Installs one persistent stencil lease filtered to container screens where the edge dock is
     * active. Avoids per-screen lease churn on GUI open/close and allows Frame 0 to capture
     * immediately before the first {@code ScreenEvent.Render.Post}.
     */
    public static void installStencilLease() {
        if (activeStencilLease != null && activeStencilLease.isActive()) {
            return;
        }
        ScreenExclusionQuery query = ScreenExclusionQuery.builder()
                .screenFilter(CirrusEdgeDockOverlay::shouldShowOn)
                .cellSize(4)
                .cadence(CaptureCadence.reactive)
                .includeKnownBounds(false)
                .includeTooltips(false)
                .build();
        activeStencilLease = ScreenRegionSensor.instance().acquire(query);
    }

    private static @Nullable OccupancyBitmap latestStencilBitmap(Screen screen) {
        ScreenOccupancySnapshot snapshot = ScreenRegionSensor.instance().latest(screen).orElse(null);
        if (snapshot == null || !snapshot.hasStencilData()) {
            return null;
        }
        return snapshot.bitmap();
    }

    /**
     * Extracts horizontal bottom-toolbar obstacle runs directly from the raw stencil
     * {@link OccupancyBitmap}, tightly bounded to the bottom toolbar height so upper container GUIs
     * (such as a Crafting Table in a small window) never merge into false center-bar obstacles.
     */
    public static List<Rect2i> extractBottomBandObstacles(OccupancyBitmap bitmap, UiViewportScale scale) {
        int bandVanillaHeight = Math.max(
            bottomToolbarZoneVanillaPx,
            (int) Math.ceil((dockHeight + screenMargin + 2) * (double) scale.renderScale())
        );
        int totalVanillaHeight = bitmap.cellsHigh() * bitmap.cellSize();
        int vanillaTop = Math.max(0, totalVanillaHeight - bandVanillaHeight);
        return extractVanillaRowBandObstacles(bitmap, scale, vanillaTop, totalVanillaHeight, List.of());
    }

    /**
     * Extracts horizontal stencil obstacles strictly inside the given logical vertical band
     * {@code [bandTopLogical, bandBottomLogical]}. Pixels above {@code bandTopLogical} (such as the
     * container screen or left execution panel) are completely ignored.
     */
    public static List<Rect2i> extractBandObstacles(
        OccupancyBitmap bitmap,
        UiViewportScale scale,
        int bandTopLogical,
        int bandBottomLogical
    ) {
        return extractBandObstacles(bitmap, scale, bandTopLogical, bandBottomLogical, List.of());
    }

    private static List<Rect2i> extractBandObstacles(
        OccupancyBitmap bitmap,
        UiViewportScale scale,
        int bandTopLogical,
        int bandBottomLogical,
        List<Rect2i> exactExcludedLogicalRects
    ) {
        int vanillaTop = scale.isIdentity()
                ? bandTopLogical
                : (int) Math.floor(scale.toMcGuiY(bandTopLogical));
        int vanillaBottom = scale.isIdentity()
                ? bandBottomLogical
                : (int) Math.ceil(scale.toMcGuiY(bandBottomLogical));
        List<Rect2i> excludedVanilla = new ArrayList<>(exactExcludedLogicalRects.size());
        for (Rect2i r : exactExcludedLogicalRects) {
            if (r != null && r.getWidth() > 0 && r.getHeight() > 0) {
                excludedVanilla.add(toVanillaRect(r, scale));
            }
        }
        return extractVanillaRowBandObstacles(bitmap, scale, vanillaTop, vanillaBottom, excludedVanilla);
    }

    private static List<Rect2i> extractToolbarAlignmentObstacles(
        OccupancyBitmap bitmap,
        UiViewportScale scale,
        @Nullable Rect2i containerRect
    ) {
        int bandVanillaHeight = Math.max(
            bottomToolbarZoneVanillaPx,
            (int) Math.ceil((dockHeight + screenMargin + 2) * (double) scale.renderScale())
        );
        int totalVanillaHeight = bitmap.cellsHigh() * bitmap.cellSize();
        int vanillaTop = Math.max(0, totalVanillaHeight - bandVanillaHeight);
        List<Rect2i> excluded = containerRect == null ? List.of() : List.of(toVanillaRect(containerRect, scale));
        return extractVanillaRowBandObstacles(bitmap, scale, vanillaTop, totalVanillaHeight, excluded);
    }

    private static List<Rect2i> extractVanillaRowBandObstacles(
        OccupancyBitmap bitmap,
        UiViewportScale scale,
        int vanillaTop,
        int vanillaBottom,
        List<Rect2i> excludedVanillaRects
    ) {
        int cellSize = bitmap.cellSize();
        int cols = bitmap.cellsWide();
        int rows = bitmap.cellsHigh();
        if (cols <= 0 || rows <= 0 || vanillaBottom <= vanillaTop) {
            return List.of();
        }
        int startRow = Mth.clamp(vanillaTop / cellSize, 0, rows);
        int endRow = Mth.clamp((vanillaBottom + cellSize - 1) / cellSize, startRow, rows);
        if (startRow >= endRow) {
            return List.of();
        }

        List<int[]> excludedCellBoxes = new ArrayList<>(excludedVanillaRects.size());
        for (Rect2i ex : excludedVanillaRects) {
            if (ex != null && ex.getWidth() > 0 && ex.getHeight() > 0) {
                excludedCellBoxes.add(
                    new int[]{
                            ex.getX() / cellSize,
                            (ex.getX() + ex.getWidth() - 1) / cellSize,
                            ex.getY() / cellSize,
                            (ex.getY() + ex.getHeight() - 1) / cellSize
                    }
                );
            }
        }

        List<Rect2i> result = new ArrayList<>();
        int cx = 0;
        while (cx < cols) {
            int colMinRow = Integer.MAX_VALUE;
            int colMaxRow = -1;
            for (int cy = startRow; cy < endRow; cy++) {
                if (isExcludedCell(cx, cy, excludedCellBoxes)) {
                    continue;
                }
                if (bitmap.isCellOccupied(cx, cy)) {
                    if (cy < colMinRow) {
                        colMinRow = cy;
                    }
                    colMaxRow = cy;
                }
            }
            if (colMaxRow < 0) {
                cx++;
                continue;
            }
            int runStart = cx;
            int runMinRow = colMinRow;
            int runMaxRow = colMaxRow;
            cx++;
            while (cx < cols) {
                int cMin = Integer.MAX_VALUE;
                int cMax = -1;
                for (int cy = startRow; cy < endRow; cy++) {
                    if (isExcludedCell(cx, cy, excludedCellBoxes)) {
                        continue;
                    }
                    if (bitmap.isCellOccupied(cx, cy)) {
                        if (cy < cMin) {
                            cMin = cy;
                        }
                        cMax = cy;
                    }
                }
                if (cMax < 0) {
                    break;
                }
                runMinRow = Math.min(runMinRow, cMin);
                runMaxRow = Math.max(runMaxRow, cMax);
                cx++;
            }
            int vx = runStart * cellSize;
            int vw = (cx - runStart) * cellSize;
            int vy = runMinRow * cellSize;
            int vh = (runMaxRow - runMinRow + 1) * cellSize;
            result.add(toLogicalRect(vx, vy, vw, vh, scale));
        }
        return result;
    }

    private static boolean isExcludedCell(int cx, int cy, List<int[]> excludedCellBoxes) {
        for (int[] box : excludedCellBoxes) {
            if (cx >= box[0] && cx <= box[1] && cy >= box[2] && cy <= box[3]) {
                return true;
            }
        }
        return false;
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

    public static Rect2i compactTriggerButtonRect(Rect2i dock) {
        return new Rect2i(
            dock.getX() + compactShellPadX,
            dock.getY() + compactShellPadTop,
            compactButtonSize,
            compactButtonSize
        );
    }

    public static Rect2i resolveCompactMenuRect(Rect2i triggerDock, int logicalW, int logicalH, int menuWidth) {
        int clampedW = Mth.clamp(menuWidth, menuMinWidth, Math.max(menuMinWidth, logicalW - screenMargin * 2));
        int maxX = Math.max(screenMargin, logicalW - clampedW - screenMargin);
        int x = Mth.clamp(triggerDock.getX(), screenMargin, maxX);

        int aboveY = triggerDock.getY() - menuGap - menuHeight;
        int y;
        if (aboveY >= screenMargin) {
            y = aboveY;
        } else {
            int belowY = triggerDock.getY() + triggerDock.getHeight() + menuGap;
            int maxY = Math.max(screenMargin, logicalH - menuHeight - screenMargin);
            y = Mth.clamp(belowY, screenMargin, maxY);
        }
        return new Rect2i(x, y, clampedW, menuHeight);
    }

    public static Rect2i compactMenuCalculatorRect(Rect2i menuRect) {
        return new Rect2i(
            menuRect.getX() + menuPadX,
            menuRect.getY() + menuPadTop,
            Math.max(buttonSize, menuRect.getWidth() - menuPadX * 2),
            menuItemHeight
        );
    }

    public static Rect2i compactMenuExecutionRect(Rect2i menuRect) {
        return new Rect2i(
            menuRect.getX() + menuPadX,
            menuRect.getY() + menuPadTop + menuItemHeight + menuItemGap,
            Math.max(buttonSize, menuRect.getWidth() - menuPadX * 2),
            menuItemHeight
        );
    }

    /**
     * Returns {@code true} when {@code (mouseX, mouseY)} is inside the compact trigger button, the
     * expanded floating menu, or the forgiving hover-bridge corridor between them.
     */
    public static boolean isPointInCompactMenuZone(Rect2i triggerDock, Rect2i menuRect, double mouseX, double mouseY) {
        if (containsWithSlack(triggerDock, mouseX, mouseY, 2) || containsWithSlack(menuRect, mouseX, mouseY, 2)) {
            return true;
        }
        int bridgeLeft = Math.min(triggerDock.getX(), menuRect.getX()) - 2;
        int bridgeRight = Math.max(
            triggerDock.getX() + triggerDock.getWidth(),
            menuRect.getX() + menuRect.getWidth()
        ) + 2;
        int bridgeTop;
        int bridgeBottom;
        if (menuRect.getY() + menuRect.getHeight() <= triggerDock.getY()) {
            bridgeTop = menuRect.getY() + menuRect.getHeight() - 1;
            bridgeBottom = triggerDock.getY() + 1;
        } else {
            bridgeTop = triggerDock.getY() + triggerDock.getHeight() - 1;
            bridgeBottom = menuRect.getY() + 1;
        }
        return mouseX >= bridgeLeft && mouseX < bridgeRight && mouseY >= bridgeTop && mouseY < bridgeBottom;
    }

    public static boolean contains(Rect2i rect, double x, double y) {
        return x >= rect.getX()
                && x < rect.getX() + rect.getWidth()
                && y >= rect.getY()
                && y < rect.getY() + rect.getHeight();
    }

    private static boolean containsWithSlack(Rect2i rect, double x, double y, int slack) {
        return x >= rect.getX() - slack
                && x < rect.getX() + rect.getWidth() + slack
                && y >= rect.getY() - slack
                && y < rect.getY() + rect.getHeight() + slack;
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

    private static Rect2i toVanillaRect(Rect2i logical, UiViewportScale scale) {
        if (scale.isIdentity()) {
            return logical;
        }
        int x0 = (int) Math.floor(scale.toMcGuiX(logical.getX()));
        int y0 = (int) Math.floor(scale.toMcGuiY(logical.getY()));
        int x1 = (int) Math.ceil(scale.toMcGuiX(logical.getX() + logical.getWidth()));
        int y1 = (int) Math.ceil(scale.toMcGuiY(logical.getY() + logical.getHeight()));
        return new Rect2i(x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0));
    }

    private static Rect2i resolveCurrentCompactMenuRect(Rect2i dock, UiViewportScale scale) {
        Font font = Minecraft.getInstance().font;
        int menuWidth = computeCompactMenuWidth(
            font,
            calculatorActionLabel(),
            executionActionLabel(ExecutionOverlayOpenState.open())
        );
        return resolveCompactMenuRect(dock, scale.logicalWidth(), scale.logicalHeight(), menuWidth);
    }

    private static int computeCompactMenuWidth(Font font, Component calcLabel, Component execLabel) {
        int textWidth = Math.max(font.width(calcLabel), font.width(execLabel));
        int contentWidth = 6 + 14 + 5 + textWidth + 8 + menuPadX * 2;
        return Mth.clamp(contentWidth, menuMinWidth, menuMaxWidth);
    }

    private static ImageTexture resolveCalculatorIcon(boolean hovered, boolean pressed, WorkbenchThemeMode mode) {
        return CirrusThemeIcons.resolve(
            pressed
                    ? CirrusTextures.Icon.calculatorSelect
                    : hovered ? CirrusTextures.Icon.calculatorHover : CirrusTextures.Icon.calculatorUnselect,
            mode
        );
    }

    private static ImageTexture resolveExecutionIcon(
        boolean hovered,
        boolean pressed,
        boolean active,
        WorkbenchThemeMode mode
    ) {
        return CirrusThemeIcons.resolve(
            (active || pressed)
                    ? CirrusTextures.Icon.Dock.executionSelect
                    : hovered ? CirrusTextures.Icon.Dock.executionHover : CirrusTextures.Icon.Dock.executionUnselect,
            mode
        );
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
        VisualTexture bg = resolveButtonBackground(textures, dark, hovered, pressed, active);

        int drawY = depressed ? rect.getY() + 1 : rect.getY();
        int drawH = depressed ? Math.max(4, rect.getHeight() - 1) : rect.getHeight();
        bg.render(graphics, rect.getX(), drawY, rect.getWidth(), drawH);

        int size = Math.max(8, Math.min(rect.getWidth() - 4, drawIconSize));
        int iconX = rect.getX() + (rect.getWidth() - size) / 2;
        int iconY = rect.getY() + (rect.getHeight() - size) / 2 + (depressed ? 1 : 0);
        icon.render(graphics, iconX, iconY, size, size);
    }

    private static void renderOreUiMenuActionRow(
        GuiGraphics graphics,
        Font font,
        Rect2i rect,
        CirrusThemeTextures textures,
        CirrusPalette palette,
        boolean dark,
        boolean hovered,
        boolean pressed,
        boolean active,
        ImageTexture icon,
        Component label
    ) {
        boolean depressed = pressed || active;
        VisualTexture bg = resolveButtonBackground(textures, dark, hovered, pressed, active);

        int drawY = depressed ? rect.getY() + 1 : rect.getY();
        int drawH = depressed ? Math.max(4, rect.getHeight() - 1) : rect.getHeight();
        bg.render(graphics, rect.getX(), drawY, rect.getWidth(), drawH);

        int iconSize = 14;
        int iconX = rect.getX() + 5;
        int iconY = rect.getY() + (rect.getHeight() - iconSize) / 2 + (depressed ? 1 : 0);
        icon.render(graphics, iconX, iconY, iconSize, iconSize);

        int textX = iconX + iconSize + 5;
        int maxTextWidth = Math.max(12, rect.getX() + rect.getWidth() - textX - 5);
        int textY = rect.getY() + (rect.getHeight() - font.lineHeight) / 2 + (depressed ? 1 : 0);
        int textColor = active ? 0xFFF4F8FF : palette.textPrimary();
        String text = font.plainSubstrByWidth(label.getString(), maxTextWidth);
        graphics.drawString(font, text, textX, textY, textColor, dark || active);
    }

    private static VisualTexture resolveButtonBackground(
        CirrusThemeTextures textures,
        boolean dark,
        boolean hovered,
        boolean pressed,
        boolean active
    ) {
        if (active) {
            if (dark) {
                return hovered ? darkSelectedHover : darkSelected;
            }
            return hovered ? lightSelectedHover : lightSelected;
        }
        if (pressed) {
            return dark ? darkPressed : lightPressed;
        }
        return hovered ? textures.buttonHover() : textures.buttonUp();
    }

    private static void renderTooltipIfPresent(
        GuiGraphics graphics,
        @Nullable List<Component> pendingTooltip,
        double mouseX,
        double mouseY
    ) {
        if (pendingTooltip == null || pendingTooltip.isEmpty()) {
            return;
        }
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

    private static Component calculatorActionLabel() {
        return CirrusLangs.Calculator.Jei.Open.tooltip.component();
    }

    private static Component executionActionLabel(boolean open) {
        return (open
                ? CirrusLangs.Execution.Overlay.Control.panelClose
                : CirrusLangs.Execution.Overlay.Control.panelOpen).component();
    }

    private static List<Component> calculatorTooltip() {
        return List.of(
            calculatorActionLabel(),
            calculatorHintLine()
        );
    }

    private static List<Component> calculatorMenuHintTooltip() {
        return List.of(calculatorHintLine());
    }

    private static Component calculatorHintLine() {
        String openKey = CalculatorInputKeyMappings.openWorkbench.getTranslatedKeyMessage().getString();
        var browseMapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        String browseKey = browseMapping.isUnbound()
                ? "-"
                : browseMapping.getTranslatedKeyMessage().getString();
        return CirrusLangs.Launcher.dockCalculatorHint.component(openKey, browseKey).withStyle(ChatFormatting.GRAY);
    }

    private static List<Component> executionTooltip(boolean open) {
        return List.of(executionActionLabel(open));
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
        triggerPressed = false;
        compactMenuOpen = false;
        compactMenuPinned = false;
        lastRenderedScreen = null;
        cachedLayoutScreen = null;
        cachedLayoutStencilVersion = Long.MIN_VALUE;
        cachedLayout = null;
        motion.reset();
    }
}
