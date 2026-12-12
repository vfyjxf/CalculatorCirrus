package dev.vfyjxf.cirrus.ui.execution.overlay;

import dev.vfyjxf.cirrus.api.recipe.execution.driver.ExecutionDriverHandle;
import dev.vfyjxf.cirrus.api.recipe.execution.overlay.ExecutionOverlayTraceSnapshot;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.execution.cockpit.ExecutionCockpitTheme;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltipOverlayWidget;
import dev.vfyjxf.cloudlib.api.ui.base.CompositeWidget;
import dev.vfyjxf.cloudlib.api.ui.base.CoordinateSpace;
import dev.vfyjxf.cloudlib.api.ui.base.SceneLayer;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenOccupancySnapshot;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenRegionSensor;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexColumn;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.inset;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

public class ExecutionOverlayRoot extends CompositeWidget<Widget> {
    //region geometry

    private static final long openAnimDurationMs = 190L;
    //endregion

    //region state

    private final ExecutionDriverHandle driverHandle;
    private int sceneWidth;
    private int sceneHeight;
    private @Nullable TraceLayerWidget traceLayer;
    private @Nullable OreUiRichTooltipOverlayWidget tooltipLayer;
    private @Nullable MainPanel panel;
    private final Runnable openStateListener = this::applyOpenState;
    private Rect2i panelBounds;
    private boolean targetOpen;
    private float animFrom;
    private float animProgress;
    private long animStartMs;
    private boolean animating;
    private long lastStencilVersion = -1L;
    //endregion

    //region setup

    public ExecutionOverlayRoot(
        ExecutionDriverHandle driverHandle,
        Rect2i panelBounds,
        int sceneWidth,
        int sceneHeight
    ) {
        this.driverHandle = driverHandle;
        this.sceneWidth = Math.max(0, sceneWidth);
        this.sceneHeight = Math.max(0, sceneHeight);
        this.panelBounds = panelBounds;
        this.targetOpen = ExecutionOverlayOpenState.open();
        this.animProgress = targetOpen ? 1f : 0f;
        this.animFrom = animProgress;
        this.animating = false;
        applyRootBounds();

        if (targetOpen) {
            ensureContentMounted();
        }

        ExecutionOverlayOpenState.addListener(openStateListener);
        onUnmount(() -> {
            if (panel != null) {
                panel.autoSaveCheckpointOnClose();
            }
            ExecutionOverlayOpenState.removeListener(openStateListener);
        });
        applyOpenStateImmediate();
    }

    private void ensureContentMounted() {
        if (panel != null) {
            return;
        }
        TraceLayerWidget createdTraceLayer = addWidget(new TraceLayerWidget());
        createdTraceLayer.setSceneLayer(SceneLayer.floating);
        createdTraceLayer.setCoordinateSpace(CoordinateSpace.scene);
        createdTraceLayer.useStyle(
            UIStyle.of(
                positionAbsolute(),
                inset(0),
                sizeOf(sceneWidth, sceneHeight),
                UIStyles.zIndex(-100)
            )
        );
        createdTraceLayer.setInteractive(false);
        createdTraceLayer.setActive(false);

        MainPanel createdPanel = addWidget(new MainPanel(driverHandle));

        OreUiRichTooltipOverlayWidget createdTooltipLayer = addWidget(
            new OreUiRichTooltipOverlayWidget(
                () -> ExecutionCockpitTheme.palette(createdPanel),
                () -> !ExecutionOverlayOpenState.open()
            )
        );
        createdTooltipLayer.setSceneLayer(SceneLayer.floating);
        createdTooltipLayer.setCoordinateSpace(CoordinateSpace.scene);
        createdTooltipLayer.useStyle(
            UIStyle.of(positionAbsolute(), inset(0), sizeOf(sceneWidth, sceneHeight), UIStyles.zIndex(10000))
        );
        createdTooltipLayer.setInteractive(false);

        this.traceLayer = createdTraceLayer;
        this.panel = createdPanel;
        this.tooltipLayer = createdTooltipLayer;
    }
    //endregion

    //region access

    public boolean isContentMounted() {
        return panel != null;
    }

    public MainPanel panel() {
        ensureContentMounted();
        return Objects.requireNonNull(panel);
    }

    public Widget traceLayer() {
        ensureContentMounted();
        return Objects.requireNonNull(traceLayer);
    }

    public OreUiRichTooltipOverlayWidget tooltipLayer() {
        ensureContentMounted();
        return Objects.requireNonNull(tooltipLayer);
    }

    public Rect2i panelBounds() {
        return panelBounds;
    }

    public float openAnimationProgress() {
        stepOpenAnimation();
        return animProgress;
    }

    public Rect2i currentBounds() {
        if (!targetOpen && !animating && animProgress <= 0.001f) {
            return new Rect2i(panelBounds.getX(), panelBounds.getY(), 0, 0);
        }
        int closedX = -panelBounds.getWidth() - 8;
        int animatedX = Math.round(OreUiMotion.lerp(closedX, panelBounds.getX(), animProgress));
        return new Rect2i(animatedX, panelBounds.getY(), panelBounds.getWidth(), panelBounds.getHeight());
    }

    public List<Rect2i> exclusionBounds() {
        if (!ExecutionOverlayOpenState.open()
                || !visible()
                || panelBounds.getWidth() <= 0
                || panelBounds.getHeight() <= 0) {
            return List.of();
        }
        Screen screen = null;
        if (lifecycle().mounted()) {
            screen = context().currentScreen();
            if (!(screen instanceof AbstractContainerScreen<?>)) {
                return List.of();
            }
        }
        return List.of(ExecutionOverlayLayout.jeiExclusionBounds(screen, panelBounds));
    }
    //endregion

    //region layout

    private void applyRootBounds() {
        Rect2i bounds = currentBounds();
        useStyle(
            UIStyle.of(
                positionAbsolute(),
                flexColumn(),
                insetLeft(bounds.getX()),
                insetTop(bounds.getY()),
                sizeOf(bounds.getWidth(), bounds.getHeight())
            )
        );
    }

    private void syncContainerBounds() {
        if (!lifecycle().mounted()) {
            return;
        }
        var screen = context().currentScreen();
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) {
            return;
        }
        UiViewportScale scale = scene().viewportScale();
        int screenW = scale.isIdentity() ? containerScreen.width : scale.logicalWidth();
        int screenH = scale.isIdentity() ? containerScreen.height : scale.logicalHeight();
        if (screenW <= 0 || screenH <= 0) {
            return;
        }
        this.sceneWidth = screenW;
        this.sceneHeight = screenH;
        Rect2i next = ExecutionOverlayLayout.panelBounds(containerScreen, screenW, screenH, scale);
        ScreenOccupancySnapshot snap = ScreenRegionSensor.instance().latest(containerScreen).orElse(null);
        lastStencilVersion = snap == null ? -1L : snap.version();
        if (next.getX() != panelBounds.getX()
                || next.getY() != panelBounds.getY()
                || next.getWidth() != panelBounds.getWidth()
                || next.getHeight() != panelBounds.getHeight()) {
            panelBounds = next;
            applyRootBounds();
            if (traceLayer != null) {
                traceLayer.useStyle(
                    UIStyle.of(positionAbsolute(), inset(0), sizeOf(screenW, screenH), UIStyles.zIndex(-100))
                );
            }
            if (tooltipLayer != null) {
                tooltipLayer.useStyle(
                    UIStyle.of(positionAbsolute(), inset(0), sizeOf(screenW, screenH), UIStyles.zIndex(1000))
                );
            }
        }
    }

    private void syncIfStencilUpdated() {
        if (!lifecycle().mounted() || !ExecutionOverlayOpenState.open()) {
            return;
        }
        Screen screen = context().currentScreen();
        if (!(screen instanceof AbstractContainerScreen<?>)) {
            return;
        }
        ScreenOccupancySnapshot snap = ScreenRegionSensor.instance().latest(screen).orElse(null);
        long version = snap == null ? -1L : snap.version();
        if (version != lastStencilVersion) {
            syncContainerBounds();
        }
    }

    private void applyOpenStateImmediate() {
        boolean open = ExecutionOverlayOpenState.open();
        targetOpen = open;
        animProgress = open ? 1f : 0f;
        animFrom = animProgress;
        animating = false;
        setVisible(open);
        setTickable(open);
        setInteractive(open);
        applyRootBounds();
        if (panel != null) {
            panel.setVisible(open);
            panel.setActive(open);
            panel.setTickable(open);
        }
        if (traceLayer != null) {
            traceLayer.setVisible(open);
            traceLayer.setActive(false);
        }
        if (tooltipLayer != null) {
            tooltipLayer.setVisible(open);
            tooltipLayer.setActive(open);
        }
    }

    private void applyOpenState() {
        boolean nextOpen = ExecutionOverlayOpenState.open();
        if (nextOpen) {
            ensureContentMounted();
            if (lifecycle().mounted()) {
                syncContainerBounds();
            }
        }
        if (nextOpen != targetOpen) {
            if (nextOpen) {
                ScreenRegionSensor.instance().invalidate();
            } else if (panel != null) {
                panel.pauseAndSaveOnHide();
            }
            stepOpenAnimation();
            animFrom = animProgress;
            targetOpen = nextOpen;
            animStartMs = OreUiMotion.nowMs();
            if (OreUiMotion.reducedMotion()) {
                animProgress = targetOpen ? 1f : 0f;
                animating = false;
            } else {
                animating = true;
            }
        }
        boolean showPanel = targetOpen || animating;
        setVisible(showPanel);
        setTickable(showPanel);
        setInteractive(targetOpen);
        applyRootBounds();
        if (panel != null) {
            panel.setVisible(showPanel);
            panel.setActive(targetOpen);
            panel.setTickable(targetOpen);
        }
        if (traceLayer != null) {
            traceLayer.setVisible(targetOpen);
            traceLayer.setActive(false);
        }
        if (tooltipLayer != null) {
            tooltipLayer.setVisible(targetOpen);
            tooltipLayer.setActive(targetOpen);
        }
    }

    private void stepOpenAnimation() {
        if (!animating) {
            return;
        }
        long elapsed = Math.max(0L, OreUiMotion.nowMs() - animStartMs);
        float t = OreUiMotion.cubicOut(elapsed, openAnimDurationMs, OreUiMotion.reducedMotion());
        animProgress = OreUiMotion.lerp(animFrom, targetOpen ? 1f : 0f, t);
        if (t >= 1f) {
            animProgress = targetOpen ? 1f : 0f;
            animating = false;
            if (!targetOpen) {
                setVisible(false);
                setTickable(false);
                if (panel != null) {
                    panel.setVisible(false);
                }
            }
        }
        applyRootBounds();
    }
    //endregion

    //region lifecycle

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        syncIfStencilUpdated();
        stepOpenAnimation();
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
    }

    @Override
    public void tick() {
        stepOpenAnimation();
        if (!ExecutionOverlayOpenState.open()) {
            return;
        }
        syncContainerBounds();
        super.tick();
    }
    //endregion

    //region trace layer

    private final class TraceLayerWidget extends Widget {

        private final SlotFlowTraceRenderer flowTraceRenderer = new SlotFlowTraceRenderer();

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            super.renderInternal(canvas, mouseX, mouseY, partialTicks);
            MainPanel activePanel = panel;
            if (!ExecutionOverlayOpenState.open() || activePanel == null || !activePanel.traceEnabled()) {
                return;
            }
            ExecutionOverlayTraceSnapshot trace = activePanel.trace();
            if (trace == null || !trace.available()) {
                return;
            }
            var screen = context().currentScreen();
            if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) {
                return;
            }
            UiViewportScale activeScale = UiScaleScope.current();
            if (activeScale != null && !activeScale.isIdentity()) {
                canvas.pushTransform();
                canvas.scale(1.0f / activeScale.renderScale());
                try {
                    flowTraceRenderer.render(canvas, containerScreen, activePanel, trace, ExecutionCockpitTheme.palette(activePanel));
                } finally {
                    canvas.popTransform();
                }
            } else {
                flowTraceRenderer.render(canvas, containerScreen, activePanel, trace, ExecutionCockpitTheme.palette(activePanel));
            }
        }
    }
    //endregion

}
