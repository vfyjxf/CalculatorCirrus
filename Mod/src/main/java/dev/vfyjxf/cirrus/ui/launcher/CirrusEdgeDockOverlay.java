package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.ExecutionOverlay;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorInputKeyMappings;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorScreen;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.overlay.ScreenBoundsResolver;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.util.ScreenUtil;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * OreUI-styled collapsible magnetic side-tab attached flush to any of the 4 outer borders (left, right, top, bottom)
 * of the active Minecraft/modded GUI via CloudLib's {@link ScreenBoundsResolver}.
 *
 * <p>Supports 2D dragging around the GUI with live magnetic snapping to the nearest border, automatically reports
 * its vanilla-space footprint to JEI's {@code IGlobalGuiHandler} exclusion areas, and uses low-saturation 2-tone
 * theme icons matching the workbench left mode rail.
 */
public final class CirrusEdgeDockOverlay {

    public static final int collapsedWidth = 10;
    public static final int collapsedHeight = 44;
    public static final int expandedWidth = 34;
    public static final int expandedHeight = 58;
    public static final int buttonSize = 22;
    public static final int buttonGap = 4;
    public static final int gripWidth = 7;
    private static final int guiEdgeMargin = 6;
    private static final int borderOverlapPx = 2;
    private static final int hoverHysteresis = 5;
    private static final float expandSpeedPerSec = 7.5f;
    private static final float defaultAnchorRatio = 0.08f;
    private static final double dragThresholdPx = 3.5;

    private static final ScreenBoundsResolver.Provider jeiBoundsProvider = CirrusEdgeDockOverlay::resolveJeiBounds;
    private static boolean providerRegistered;

    private static ScreenBoundsResolver.Edge preferredEdge = ScreenBoundsResolver.Edge.right;
    private static float anchorRatio = defaultAnchorRatio;
    private static float expandProgress = 0f;
    private static long lastFrameMs = -1L;

    private static boolean calcPressed;
    private static boolean execPressed;
    private static boolean dragging;
    private static boolean dragMoved;
    private static double dragStartX;
    private static double dragStartY;
    private static volatile @Nullable Rect2i lastVanillaExclusionRect;
    private static @Nullable Screen lastRenderedScreen;

    private CirrusEdgeDockOverlay() {}

    public static void ensureBoundsProviderRegistered() {
        if (!providerRegistered) {
            providerRegistered = true;
            ScreenBoundsResolver.registerProvider(jeiBoundsProvider);
        }
    }

    private static Optional<Rect2i> resolveJeiBounds(Screen screen) {
        try {
            IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
            if (runtime == null) {
                return Optional.empty();
            }
            Optional<IGuiProperties> props = runtime.getScreenHelper().getGuiProperties(screen);
            if (props.isEmpty()) {
                return Optional.empty();
            }
            IGuiProperties gui = props.get();
            if (gui.guiXSize() <= 0 || gui.guiYSize() <= 0) {
                return Optional.empty();
            }
            return Optional.of(new Rect2i(gui.guiLeft(), gui.guiTop(), gui.guiXSize(), gui.guiYSize()));
        } catch (RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    public static boolean isHorizontal(ScreenBoundsResolver.Edge edge) {
        return edge == ScreenBoundsResolver.Edge.top || edge == ScreenBoundsResolver.Edge.bottom;
    }

    private static int collapsedW(ScreenBoundsResolver.Edge edge) {
        return isHorizontal(edge) ? collapsedHeight : collapsedWidth;
    }

    private static int collapsedH(ScreenBoundsResolver.Edge edge) {
        return isHorizontal(edge) ? collapsedWidth : collapsedHeight;
    }

    private static int expandedW(ScreenBoundsResolver.Edge edge) {
        return isHorizontal(edge) ? expandedHeight : expandedWidth;
    }

    private static int expandedH(ScreenBoundsResolver.Edge edge) {
        return isHorizontal(edge) ? expandedWidth : expandedHeight;
    }

    public static void render(ScreenEvent.Render.Post event) {
        ensureBoundsProviderRegistered();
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

        Optional<Rect2i> guiOpt = ScreenBoundsResolver.resolveLogical(screen, scale);
        if (guiOpt.isEmpty()) {
            resetTransientState();
            return;
        }
        Rect2i guiBounds = guiOpt.get();
        List<Rect2i> exclusions = collectExclusions(screen, scale);

        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        ScreenBoundsResolver.AttachedPlacement expandedPlacement = resolvePlacementForEdge(
            guiBounds,
            preferredEdge,
            expandedW(preferredEdge),
            expandedH(preferredEdge),
            logicalW,
            logicalH,
            exclusions
        );
        ScreenBoundsResolver.Edge side = expandedPlacement.edge();
        ScreenBoundsResolver.AttachedPlacement collapsedPlacement = resolvePlacementForEdge(
            guiBounds,
            side,
            collapsedW(side),
            collapsedH(side),
            logicalW,
            logicalH,
            exclusions
        );

        boolean hoverZone = dragging
                || isInHoverZone(
                    expandProgress > 0.05f ? expandedPlacement.bounds() : collapsedPlacement.bounds(),
                    mouseX,
                    mouseY
                );
        advanceExpandAnimation(hoverZone);

        int curW = Math.round(Mth.lerp(expandProgress, collapsedW(side), expandedW(side)));
        int curH = Math.round(Mth.lerp(expandProgress, collapsedH(side), expandedH(side)));
        ScreenBoundsResolver.AttachedPlacement activePlacement = resolvePlacementForEdge(
            guiBounds,
            side,
            curW,
            curH,
            logicalW,
            logicalH,
            exclusions
        );
        Rect2i panel = activePlacement.bounds();
        side = activePlacement.edge();

        WorkbenchThemeMode mode = ExecutionOverlayClientConfig.workbenchTheme();
        CirrusPalette palette = CirrusPalette.of(mode);
        CirrusThemeTextures textures = CirrusThemeTextures.declared(mode);
        boolean dark = OreUiPaint.isDark(palette);
        boolean execOpen = ExecutionOverlayOpenState.open();

        GuiGraphics graphics = event.getGuiGraphics();
        ScreenBoundsResolver.Edge finalSide = side;
        Rect2i expandedRect = expandedPlacement.bounds();
        lastVanillaExclusionRect = toVanillaExclusionRect(panel, scale);

        UiScaleScope.renderScaled(graphics, policy, activeScale -> {
            List<Component> pendingTooltip = null;
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 340f);

            renderAttachedTabSurface(graphics, panel, finalSide, palette, dark, dragging && dragMoved);
            renderStatusAccentStrip(graphics, panel, finalSide, execOpen ? palette.diffAdded() : palette.focusRing());

            if (expandProgress < 0.35f) {
                renderCollapsedGrip(graphics, panel, finalSide, palette, dark);
            } else {
                renderExpandedDragGrip(graphics, panel, finalSide, palette);

                if (expandProgress >= 0.65f) {
                    Rect2i calcRect = calculatorButtonRect(expandedRect, finalSide);
                    Rect2i execRect = executionButtonRect(expandedRect, finalSide);

                    boolean calcHovered = contains(calcRect, mouseX, mouseY) && !dragging;
                    boolean execHovered = contains(execRect, mouseX, mouseY) && !dragging;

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
                        palette,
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
                        palette,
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
                }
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
        Optional<Rect2i> guiOpt = ScreenBoundsResolver.resolveLogical(event.getScreen(), scale);
        if (guiOpt.isEmpty()) {
            return;
        }
        Rect2i guiBounds = guiOpt.get();
        List<Rect2i> exclusions = collectExclusions(event.getScreen(), scale);
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        ScreenBoundsResolver.AttachedPlacement expanded = resolvePlacementForEdge(
            guiBounds,
            preferredEdge,
            expandedW(preferredEdge),
            expandedH(preferredEdge),
            scale.logicalWidth(),
            scale.logicalHeight(),
            exclusions
        );
        ScreenBoundsResolver.Edge side = expanded.edge();

        if (expandProgress >= 0.65f) {
            Rect2i calcRect = calculatorButtonRect(expanded.bounds(), side);
            Rect2i execRect = executionButtonRect(expanded.bounds(), side);
            if (contains(calcRect, mouseX, mouseY)) {
                calcPressed = true;
                execPressed = false;
                dragStartX = mouseX;
                dragStartY = mouseY;
                event.setCanceled(true);
                return;
            }
            if (contains(execRect, mouseX, mouseY)) {
                execPressed = true;
                calcPressed = false;
                dragStartX = mouseX;
                dragStartY = mouseY;
                event.setCanceled(true);
                return;
            }
        }

        int curW = Math.round(Mth.lerp(expandProgress, collapsedW(side), expandedW(side)));
        int curH = Math.round(Mth.lerp(expandProgress, collapsedH(side), expandedH(side)));
        Rect2i hitRect = resolvePlacementForEdge(
            guiBounds,
            side,
            curW,
            curH,
            scale.logicalWidth(),
            scale.logicalHeight(),
            exclusions
        ).bounds();
        if (contains(hitRect, mouseX, mouseY)) {
            dragging = true;
            dragMoved = false;
            dragStartX = mouseX;
            dragStartY = mouseY;
            event.setCanceled(true);
        }
    }

    public static void mouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (!shouldShowOn(event.getScreen())) {
            return;
        }
        UiViewportScale scale = currentScale();
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        // Allow initiating a drag even if the pointer started on a button once moved past threshold
        if (!dragging && (calcPressed || execPressed)) {
            if (Math.hypot(mouseX - dragStartX, mouseY - dragStartY) >= dragThresholdPx + 2.0) {
                dragging = true;
                dragMoved = true;
                calcPressed = false;
                execPressed = false;
            } else {
                event.setCanceled(true);
                return;
            }
        }
        if (!dragging) {
            return;
        }
        if (Math.hypot(mouseX - dragStartX, mouseY - dragStartY) >= dragThresholdPx) {
            dragMoved = true;
        }
        Optional<Rect2i> guiOpt = ScreenBoundsResolver.resolveLogical(event.getScreen(), scale);
        if (guiOpt.isPresent() && dragMoved) {
            Rect2i gui = guiOpt.get();
            preferredEdge = snapEdgeForPointer(gui, mouseX, mouseY);
            anchorRatio = snapAnchorRatioForPointer(gui, preferredEdge, mouseX, mouseY);
        }
        event.setCanceled(true);
    }

    public static void mouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        if (!calcPressed && !execPressed && !dragging) {
            return;
        }
        boolean wasCalc = calcPressed;
        boolean wasExec = execPressed;
        boolean wasDragging = dragging;
        calcPressed = false;
        execPressed = false;
        dragging = false;
        dragMoved = false;

        if (!shouldShowOn(event.getScreen())) {
            return;
        }
        if (wasDragging) {
            event.setCanceled(true);
            return;
        }

        UiViewportScale scale = currentScale();
        Optional<Rect2i> guiOpt = ScreenBoundsResolver.resolveLogical(event.getScreen(), scale);
        if (guiOpt.isEmpty()) {
            return;
        }
        List<Rect2i> exclusions = collectExclusions(event.getScreen(), scale);
        ScreenBoundsResolver.AttachedPlacement expanded = resolvePlacementForEdge(
            guiOpt.get(),
            preferredEdge,
            expandedW(preferredEdge),
            expandedH(preferredEdge),
            scale.logicalWidth(),
            scale.logicalHeight(),
            exclusions
        );
        double mouseX = scale.toLogicalX(event.getMouseX());
        double mouseY = scale.toLogicalY(event.getMouseY());

        if (wasCalc && contains(calculatorButtonRect(expanded.bounds(), expanded.edge()), mouseX, mouseY)) {
            CirrusUiSound.playClickSound();
            Minecraft.getInstance().setScreen(new CalculatorScreen());
        } else if (wasExec && contains(executionButtonRect(expanded.bounds(), expanded.edge()), mouseX, mouseY)) {
            ExecutionOverlayOpenState.toggle(ExecutionOverlay.activePlanVersion());
            CirrusUiSound.playClickSound();
        }
        event.setCanceled(true);
    }

    public static void onScreenClosing(ScreenEvent.Closing event) {
        resetTransientState();
    }

    // --- Pure Geometry Helpers (Unit-Testable) ---

    public static ScreenBoundsResolver.AttachedPlacement resolvePlacement(
        Rect2i guiBounds,
        int width,
        int height,
        int viewportW,
        int viewportH,
        List<Rect2i> exclusions
    ) {
        return resolvePlacementForEdge(guiBounds, preferredEdge, width, height, viewportW, viewportH, exclusions);
    }

    public static ScreenBoundsResolver.AttachedPlacement resolvePlacementForEdge(
        Rect2i guiBounds,
        ScreenBoundsResolver.Edge edge,
        int width,
        int height,
        int viewportW,
        int viewportH,
        List<Rect2i> exclusions
    ) {
        return ScreenBoundsResolver.attachToEdge(
            guiBounds,
            edge,
            width,
            height,
            anchorRatio,
            guiEdgeMargin,
            borderOverlapPx,
            viewportW,
            viewportH,
            exclusions
        );
    }

    public static Rect2i calculatorButtonRect(Rect2i expandedPanel, ScreenBoundsResolver.Edge side) {
        if (isHorizontal(side)) {
            int bx = expandedPanel.getX() + (expandedPanel.getWidth() - (buttonSize * 2 + buttonGap)) / 2;
            int by = side == ScreenBoundsResolver.Edge.top
                    ? expandedPanel.getY() + gripWidth + 2
                    : expandedPanel.getY() + 3;
            return new Rect2i(bx, by, buttonSize, buttonSize);
        }
        int bx = side == ScreenBoundsResolver.Edge.left
                ? expandedPanel.getX() + gripWidth + 2
                : expandedPanel.getX() + 3;
        int by = expandedPanel.getY() + (expandedPanel.getHeight() - (buttonSize * 2 + buttonGap)) / 2;
        return new Rect2i(bx, by, buttonSize, buttonSize);
    }

    public static Rect2i executionButtonRect(Rect2i expandedPanel, ScreenBoundsResolver.Edge side) {
        Rect2i calc = calculatorButtonRect(expandedPanel, side);
        if (isHorizontal(side)) {
            return new Rect2i(calc.getX() + buttonSize + buttonGap, calc.getY(), buttonSize, buttonSize);
        }
        return new Rect2i(calc.getX(), calc.getY() + buttonSize + buttonGap, buttonSize, buttonSize);
    }

    /**
     * Picks whichever of the 4 outer borders of {@code guiBounds} (left, right, top, bottom) is closest to the pointer.
     */
    public static ScreenBoundsResolver.Edge snapEdgeForPointer(Rect2i guiBounds, double pointerX, double pointerY) {
        double left = guiBounds.getX();
        double right = guiBounds.getX() + guiBounds.getWidth();
        double top = guiBounds.getY();
        double bottom = guiBounds.getY() + guiBounds.getHeight();

        // Distance from pointer to each of the 4 border segments of guiBounds
        double cx = Mth.clamp(pointerX, left, right);
        double cy = Mth.clamp(pointerY, top, bottom);
        double dLeft = Math.hypot(pointerX - left, pointerY - cy);
        double dRight = Math.hypot(pointerX - right, pointerY - cy);
        double dTop = Math.hypot(pointerX - cx, pointerY - top);
        double dBottom = Math.hypot(pointerX - cx, pointerY - bottom);

        double best = dRight;
        ScreenBoundsResolver.Edge edge = ScreenBoundsResolver.Edge.right;
        if (dLeft < best) {
            best = dLeft;
            edge = ScreenBoundsResolver.Edge.left;
        }
        if (dTop < best) {
            best = dTop;
            edge = ScreenBoundsResolver.Edge.top;
        }
        if (dBottom < best) {
            edge = ScreenBoundsResolver.Edge.bottom;
        }
        return edge;
    }

    public static float snapAnchorRatioForPointer(
        Rect2i guiBounds,
        ScreenBoundsResolver.Edge edge,
        double pointerX,
        double pointerY
    ) {
        if (isHorizontal(edge)) {
            int span = expandedW(edge);
            int minX = guiBounds.getX() + guiEdgeMargin + span / 2;
            int maxX = guiBounds.getX() + guiBounds.getWidth() - guiEdgeMargin - span / 2;
            if (maxX <= minX) {
                return 0.5f;
            }
            return Mth.clamp((float) ((pointerX - minX) / (double) (maxX - minX)), 0.0f, 1.0f);
        }
        int span = expandedH(edge);
        int minY = guiBounds.getY() + guiEdgeMargin + span / 2;
        int maxY = guiBounds.getY() + guiBounds.getHeight() - guiEdgeMargin - span / 2;
        if (maxY <= minY) {
            return 0.5f;
        }
        return Mth.clamp((float) ((pointerY - minY) / (double) (maxY - minY)), 0.0f, 1.0f);
    }

    public static boolean contains(Rect2i rect, double x, double y) {
        return x >= rect.getX()
                && x < rect.getX() + rect.getWidth()
                && y >= rect.getY()
                && y < rect.getY() + rect.getHeight();
    }

    private static List<Rect2i> collectExclusions(Screen screen, UiViewportScale scale) {
        ArrayList<Rect2i> list = new ArrayList<>(2);
        // ExecutionOverlay only renders on AbstractContainerScreen; do not carry its exclusion onto other screens.
        if (ExecutionOverlay.isActiveOn(screen)) {
            try (var ignored = UiScaleScope.push(scale)) {
                Rect2i execPanel = ExecutionOverlayLayout.panelBounds(screen, scale.logicalWidth(), scale.logicalHeight());
                if (execPanel.getWidth() > 0 && execPanel.getHeight() > 0) {
                    list.add(
                        new Rect2i(
                            execPanel.getX(),
                            execPanel.getY(),
                            execPanel.getWidth() + 4,
                            execPanel.getHeight()
                        )
                    );
                }
            }
        }
        return list;
    }

    private static boolean isInHoverZone(Rect2i panel, double mouseX, double mouseY) {
        return mouseX >= panel.getX() - hoverHysteresis
                && mouseX <= panel.getX() + panel.getWidth() + hoverHysteresis
                && mouseY >= panel.getY() - hoverHysteresis
                && mouseY <= panel.getY() + panel.getHeight() + hoverHysteresis;
    }

    private static void advanceExpandAnimation(boolean targetExpanded) {
        long now = Util.getMillis();
        float dt = lastFrameMs < 0L ? 0f : Math.min(0.1f, Math.max(0f, (now - lastFrameMs) / 1000f));
        lastFrameMs = now;
        if (ExecutionOverlayClientConfig.workbenchReducedMotion()) {
            expandProgress = targetExpanded ? 1f : 0f;
            return;
        }
        float step = dt * expandSpeedPerSec;
        if (targetExpanded) {
            expandProgress = Math.min(1f, expandProgress + step);
        } else {
            expandProgress = Math.max(0f, expandProgress - step);
        }
    }

    private static void renderStatusAccentStrip(
        GuiGraphics graphics,
        Rect2i panel,
        ScreenBoundsResolver.Edge side,
        int accentColor
    ) {
        int x = panel.getX();
        int y = panel.getY();
        int w = panel.getWidth();
        int h = panel.getHeight();
        switch (side) {
            case left -> graphics.fill(x + 1, y + 3, x + 3, y + h - 3, accentColor);
            case right -> graphics.fill(x + w - 3, y + 3, x + w - 1, y + h - 3, accentColor);
            case top -> graphics.fill(x + 3, y + 1, x + w - 3, y + 3, accentColor);
            case bottom -> graphics.fill(x + 3, y + h - 3, x + w - 3, y + h - 1, accentColor);
        }
    }

    private static void renderCollapsedGrip(
        GuiGraphics graphics,
        Rect2i panel,
        ScreenBoundsResolver.Edge side,
        CirrusPalette palette,
        boolean dark
    ) {
        int dotColor = dark ? palette.textMuted() : palette.textSecondary();
        if (isHorizontal(side)) {
            int midX = panel.getX() + panel.getWidth() / 2;
            int gy = side == ScreenBoundsResolver.Edge.top
                    ? panel.getY() + Math.max(4, panel.getHeight() / 2)
                    : panel.getY() + Math.max(2, panel.getHeight() / 2 - 2);
            graphics.fill(midX - 5, gy, midX - 3, gy + 2, dotColor);
            graphics.fill(midX - 1, gy, midX + 1, gy + 2, dotColor);
            graphics.fill(midX + 3, gy, midX + 5, gy + 2, dotColor);
            return;
        }
        int midY = panel.getY() + panel.getHeight() / 2;
        int gx = side == ScreenBoundsResolver.Edge.left
                ? panel.getX() + Math.max(4, panel.getWidth() / 2)
                : panel.getX() + Math.max(2, panel.getWidth() / 2 - 2);
        graphics.fill(gx, midY - 5, gx + 2, midY - 3, dotColor);
        graphics.fill(gx, midY - 1, gx + 2, midY + 1, dotColor);
        graphics.fill(gx, midY + 3, gx + 2, midY + 5, dotColor);
    }

    private static void renderExpandedDragGrip(
        GuiGraphics graphics,
        Rect2i panel,
        ScreenBoundsResolver.Edge side,
        CirrusPalette palette
    ) {
        int dotColor = OreUiPaint.withAlpha(palette.textMuted(), 0.80f);
        if (isHorizontal(side)) {
            int midX = panel.getX() + panel.getWidth() / 2;
            int gy = side == ScreenBoundsResolver.Edge.top
                    ? panel.getY() + 4
                    : panel.getY() + panel.getHeight() - 6;
            for (int dx = -6; dx <= 6; dx += 4) {
                graphics.fill(midX + dx, gy, midX + dx + 2, gy + 2, dotColor);
            }
            return;
        }
        int midY = panel.getY() + panel.getHeight() / 2;
        int gx = side == ScreenBoundsResolver.Edge.left
                ? panel.getX() + 4
                : panel.getX() + panel.getWidth() - 6;
        for (int dy = -6; dy <= 6; dy += 4) {
            graphics.fill(gx, midY + dy, gx + 2, midY + dy + 2, dotColor);
        }
    }

    private static void renderOreUiActionButton(
        GuiGraphics graphics,
        Rect2i rect,
        CirrusThemeTextures textures,
        CirrusPalette palette,
        boolean hovered,
        boolean pressed,
        boolean active,
        ImageTexture icon,
        int drawIconSize
    ) {
        VisualTexture bg = pressed
                ? textures.buttonDown()
                : hovered ? textures.buttonHover() : textures.buttonUp();
        bg.render(graphics, rect.getX(), rect.getY(), rect.getWidth(), rect.getHeight());
        if (active) {
            int accent = palette.diffAdded();
            graphics.fill(rect.getX() + 1, rect.getY() + 1, rect.getX() + rect.getWidth() - 1, rect.getY() + 2, accent);
            graphics.fill(
                rect.getX() + 1,
                rect.getY() + rect.getHeight() - 2,
                rect.getX() + rect.getWidth() - 1,
                rect.getY() + rect.getHeight() - 1,
                accent
            );
        }
        int size = Math.max(8, Math.min(rect.getWidth() - 4, drawIconSize));
        int iconX = rect.getX() + (rect.getWidth() - size) / 2;
        int iconY = rect.getY() + (rect.getHeight() - size) / 2 + (pressed ? 1 : 0);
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
            CirrusLangs.Launcher.dockCalculatorHint.component(openKey, browseKey).withStyle(ChatFormatting.GRAY),
            CirrusLangs.Launcher.dockDragHint.component().withStyle(ChatFormatting.DARK_GRAY)
        );
    }

    private static List<Component> executionTooltip(boolean open) {
        Component title = (open
                ? CirrusLangs.Execution.Overlay.Control.panelClose
                : CirrusLangs.Execution.Overlay.Control.panelOpen).component();
        return List.of(
            title,
            CirrusLangs.Launcher.dockDragHint.component().withStyle(ChatFormatting.DARK_GRAY)
        );
    }

    private static boolean shouldShowOn(@Nullable Screen screen) {
        if (!ExecutionOverlayClientConfig.edgeDockEnabled()) {
            return false;
        }
        if (screen == null || screen instanceof CalculatorScreen) {
            return false;
        }
        return ScreenBoundsResolver.resolveVanilla(screen).isPresent();
    }

    private static UiViewportScale currentScale() {
        return UiViewportScale.resolveWindow(ExecutionOverlayClientConfig.workbenchUiDensityPolicy());
    }

    private static void resetTransientState() {
        calcPressed = false;
        execPressed = false;
        dragging = false;
        dragMoved = false;
        expandProgress = 0f;
        lastFrameMs = -1L;
        lastVanillaExclusionRect = null;
        lastRenderedScreen = null;
    }

    /**
     * Returns the current edge-dock footprint in vanilla GUI pixels for JEI's {@code IGlobalGuiHandler}.
     */
    public static List<Rect2i> jeiExclusionAreas() {
        Rect2i rect = lastVanillaExclusionRect;
        if (rect == null || rect.getWidth() <= 0 || rect.getHeight() <= 0) {
            return List.of();
        }
        return List.of(rect);
    }

    static Rect2i toVanillaExclusionRect(Rect2i logicalPanel, UiViewportScale scale) {
        if (scale.isIdentity()) {
            return new Rect2i(
                Math.max(0, logicalPanel.getX() - 2),
                Math.max(0, logicalPanel.getY() - 2),
                logicalPanel.getWidth() + 4,
                logicalPanel.getHeight() + 4
            );
        }
        float rs = scale.renderScale();
        int x0 = Math.max(0, (int) Math.floor((logicalPanel.getX() - 2) * rs));
        int y0 = Math.max(0, (int) Math.floor((logicalPanel.getY() - 2) * rs));
        int x1 = (int) Math.ceil((logicalPanel.getX() + logicalPanel.getWidth() + 2) * rs);
        int y1 = (int) Math.ceil((logicalPanel.getY() + logicalPanel.getHeight() + 2) * rs);
        return new Rect2i(x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0));
    }

    private static void renderAttachedTabSurface(
        GuiGraphics graphics,
        Rect2i panel,
        ScreenBoundsResolver.Edge side,
        CirrusPalette palette,
        boolean dark,
        boolean highlightSnap
    ) {
        int x = panel.getX();
        int y = panel.getY();
        int w = panel.getWidth();
        int h = panel.getHeight();
        if (w <= 2 || h <= 2) {
            return;
        }
        int outerInk = highlightSnap ? palette.focusRing() : OreUiPaint.outerInk(palette);
        int face = palette.dockSurface();
        int topSpec = dark ? 0xFF475266 : 0xFFE5E9F0;
        int bottomLedge = dark ? 0xFF1B202A : 0xFF9EA5B2;
        int seamShadow = dark ? 0x66000000 : 0x441A1E26;

        switch (side) {
            case right -> {
                graphics.fill(x, y, x + w - 1, y + 1, outerInk);
                graphics.fill(x, y + h - 1, x + w - 1, y + h, outerInk);
                graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, outerInk);
                graphics.fill(x, y + 1, x + w - 1, y + h - 1, face);
                graphics.fill(x, y + 1, x + w - 1, y + 2, topSpec);
                graphics.fill(x, y + h - 3, x + w - 1, y + h - 1, bottomLedge);
                graphics.fill(x, y + 1, x + 1, y + h - 1, seamShadow);
            }
            case left -> {
                graphics.fill(x + 1, y, x + w, y + 1, outerInk);
                graphics.fill(x + 1, y + h - 1, x + w, y + h, outerInk);
                graphics.fill(x, y + 1, x + 1, y + h - 1, outerInk);
                graphics.fill(x + 1, y + 1, x + w, y + h - 1, face);
                graphics.fill(x + 1, y + 1, x + w, y + 2, topSpec);
                graphics.fill(x + 1, y + h - 3, x + w, y + h - 1, bottomLedge);
                graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, seamShadow);
            }
            case top -> {
                graphics.fill(x + 1, y, x + w - 1, y + 1, outerInk);
                graphics.fill(x, y + 1, x + 1, y + h, outerInk);
                graphics.fill(x + w - 1, y + 1, x + w, y + h, outerInk);
                graphics.fill(x + 1, y + 1, x + w - 1, y + h, face);
                graphics.fill(x + 1, y + 1, x + w - 1, y + 2, topSpec);
                graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, seamShadow);
            }
            case bottom -> {
                graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, outerInk);
                graphics.fill(x, y, x + 1, y + h - 1, outerInk);
                graphics.fill(x + w - 1, y, x + w, y + h - 1, outerInk);
                graphics.fill(x + 1, y, x + w - 1, y + h - 1, face);
                graphics.fill(x + 1, y + h - 3, x + w - 1, y + h - 1, bottomLedge);
                graphics.fill(x + 1, y, x + w - 1, y + 1, seamShadow);
            }
        }
    }
}
