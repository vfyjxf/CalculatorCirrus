package dev.vfyjxf.cirrus.ui.workbench.flow;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.SccTopology;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorInputKeyMappings;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellWidget;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.RightCoPilotDockWidget;
import dev.vfyjxf.cirrus.ui.workbench.layout.CriticalPathCalculator;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.layout.SwimlaneBand;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.paint.WorkbenchPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLodLevel;
import dev.vfyjxf.cirrus.ui.workbench.state.DragPayload;
import dev.vfyjxf.cirrus.ui.workbench.state.FlowViewMode;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.SessionTabState;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchPhase;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.event.context.BubbleContext;
import dev.vfyjxf.cloudlib.api.event.context.InterruptibleContext;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.InputContext;
import dev.vfyjxf.cloudlib.api.ui.base.CompositeWidget;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.event.InputEvents;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import dev.vfyjxf.cloudlib.api.ui.texture.Easing;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetZero;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeFull;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

/**
 * Z0 spatial DAG canvas: three layouts, three LODs, drag/pan/marquee input and hover tracing.
 */
public class SpatialDagCanvasWidget extends CompositeWidget<Widget> implements OreUiTooltipProvider {

    public static final int capsuleHeight = 20;
    public static final int capsuleInset = 6;
    public static final int capsuleHorizontalMargin = 8;
    public static final int capsuleChipHeight = 14;
    public static final int chipGap = 4;
    public static final int chipPadding = 4;
    public static final float guideLineWidth = 1.0f;
    public static final int guideDash = 4;
    public static final long hoverPublishIntervalMs = 40L;
    public static final long cameraEaseMillis = 180L;

    private static final String keyZoomPercent = "cirrus.ui.workbench.flow.zoom_percent";

    public enum ScrollNavigationMode {
        auto, trackpadPan, mouseZoom
    }

    private static ScrollNavigationMode scrollNavMode = ScrollNavigationMode.auto;

    private @Nullable SpatialDagHost host;
    private @Nullable PlanVisualResolver resolver;
    private @Nullable CompiledRecipeGraph graph;
    private @Nullable Supplier<@Nullable SessionTabState> tabStateSupplier;
    private @Nullable Runnable onOpenTargetPicker;
    private @Nullable Runnable onOpenGuidedDecisions;
    private WorkbenchThemeMode themeMode = WorkbenchThemeMode.defaultMode();
    private final DagViewport viewport = new DagViewport();
    private final DagDragState drag = new DagDragState();
    private final DagMinimapWidget minimap;
    private final DagLocatorRulerWidget locatorRuler;
    private final MultiSelectActionBarWidget actionBar;
    private @Nullable Consumer<FlowViewMode> onViewRequested;
    private @Nullable Consumer<String> onToggleLoopExpanded;
    private MultiSelectActionBarWidget.@Nullable FeedbackSink feedbackSink;
    private @Nullable ViewSettingsPopover viewSettingsPopover;
    private boolean embeddedInStageHeader;

    private PlanDagLayoutResult layout = PlanDagLayoutResult.empty;
    private boolean layoutDirty = true;
    private String layoutSignature = "";
    private Map<String, StepNodeCardRenderer.StepVisuals> visuals = new TreeMap<>();
    private final Map<Namespace, MachineEntry> systemMachineOverrides = new HashMap<>();
    private final Map<String, MachineEntry> stepMachineOverrides = new HashMap<>();
    private Map<Namespace, MachineEntry> resolvedSystemMachines = Map.of();
    private final Map<String, SmoothScrollAxis> cardScrollAxes = new HashMap<>();
    private Map<DagEdgeRoute, Float> cachedChannelRatios = Map.of();
    private Map<DagEdgeRoute, float[]> cachedOrthogonalRoutes = Map.of();
    private DagSpatialIndex spatialIndex = DagSpatialIndex.empty;
    private final DagRenderBatch cardRenderBatch = new DagRenderBatch();
    private final List<DagNodeBox> reusableVisibleNodes = new ArrayList<>(64);
    private @Nullable WorkbenchUiSnapshot lastCheckedSnapshot;
    private @Nullable CompiledRecipeGraph lastCheckedGraph;
    private @Nullable PlanDagLayoutResult lastSelectedNodesLayout;
    private @Nullable Set<String> lastSelectedNodesIds;
    private List<DagNodeBox> cachedSelectedNodes = List.of();
    private Map<String, FloatPos> previewOffsets = Map.of();
    private List<DagSelectionMath.GuideLine> guides = List.of();
    private Set<String> selectedStepIds = Set.of();
    private Set<String> criticalStepIds = Set.of();
    private Set<String> draggingStepIds = Set.of();
    private Map<String, String> inlineBeacons = Map.of();
    private @Nullable String hoveredStepId;
    private Set<String> searchHighlightStepIds = Set.of();
    private @Nullable DagEdgeRoute hoveredEdge;
    private @Nullable String dropHighlightStepId;
    private DagLayoutMode layoutMode = DagLayoutMode.horizontalLr;
    private @Nullable DagLayoutMode lastFittedLayoutMode;
    private DagEdgeStyle edgeStyle = ExecutionOverlayClientConfig.workbenchDefaultDagEdgeStyle();
    private int observedDefaultEdgeStyleVersion = ExecutionOverlayClientConfig.workbenchDefaultDagEdgeStyleVersion();
    private @Nullable Set<String> previewStepIds;
    private @Nullable PreviewKind previewKindValue;
    private @Nullable String autoFittedPlanId;
    private @Nullable String boundTabId;
    private @Nullable SessionTabState boundTabState;
    private boolean cameraInitializedForTab;
    private boolean minimapUserVisible = true;
    private boolean locatorUserVisible = loadConfiguredLocatorRulerVisible();
    private @Nullable String anchorStepId;
    private @Nullable StackKey anchorResource;
    private Map<String, FloatPos> lastAppliedOffsets = Map.of();
    private long frameTimeMs;
    private long lastHoverPublishMs;
    private boolean reducedMotion;
    private @Nullable Boolean reducedMotionOverride;
    private boolean cameraAnimating;
    private float camStartX;
    private float camStartY;
    private float camStartZoom = DagViewport.defaultZoom;
    private float camTargetX;
    private float camTargetY;
    private float camTargetZoom = DagViewport.defaultZoom;
    private long camAnimStartNanos;
    private long camAnimClockOffsetNanos;
    private DagSelectionMath.TraceSets traceSets = new DagSelectionMath.TraceSets(Set.of(), Set.of(), Set.of());
    private String traceFocus = "";
    private @Nullable String lockedTraceStepId;
    private @Nullable DagEdgeRoute lockedTraceEdge;
    private BooleanSupplier highlightKeyHeldSupplier = CalculatorInputKeyMappings::isHighlightDagPathDown;
    private final OreUiMotion.SmoothValue previewAnchorX = new OreUiMotion.SmoothValue();
    private final OreUiMotion.SmoothValue previewAnchorY = new OreUiMotion.SmoothValue();
    private final OreUiMotion.SmoothValue lodDetailSmoother = new OreUiMotion.SmoothValue();
    private final OreUiMotion.SmoothValue lodMicroSmoother = new OreUiMotion.SmoothValue();
    private DagLodLevel.Blend currentLodBlend = DagLodLevel.Blend.blueprint;
    private long cursorPreviewShownAtMs;
    private boolean cursorPreviewWasVertical;
    private long selectionBarShownAtMs;
    private @Nullable String selectionBarPrimaryId;
    private @Nullable String lastClickedStepId;
    private long lastClickTimeMs;
    private @Nullable String pendingFocusLoopStepId;

    private SpatialDagCanvasWidget() {
        useStyle(sizeFull(), positionAbsolute(), insetZero());
        setFocusable(true);
        setTickable(true);
        setClickGroup(this);
        onUnmount(this::closeViewSettingsPopover);
        minimap = addWidget(DagMinimapWidget.of(viewport));
        minimap.palette(this::palette).onClose(() -> setMinimapUserVisible(false)).onCameraChanged(() -> {
            cancelCameraAnimation();
            persistCameraToTabState();
        });
        locatorRuler = addWidget(DagLocatorRulerWidget.of(viewport));
        locatorRuler.setCollapsed(!locatorUserVisible);
        locatorRuler.palette(this::palette).onFocusStage(this::focusStageNodes).onFocusNode(this::focusAndSelectNode)
                .onToggleCollapsed(() -> setLocatorUserVisible(!locatorUserVisible)).onCameraChanged(() -> {
                    cancelCameraAnimation();
                    persistCameraToTabState();
                });
        actionBar = addWidget(MultiSelectActionBarWidget.create());
        actionBar.palette(this::palette).onAlign(this::applyAlign).onClearSelection(this::applySelection);
        actionBar.setVisible(false);
        onMouseClicked(this::handleMouseClicked);
        onMouseDragged(this::handleMouseDragged);
        onMouseReleased(this::handleMouseReleased);
        onMouseScrolled(this::handleMouseScrolled);
        onKeyPressed(this::handleKeyPressed);
        onEvent(
            InputEvents.onMouseMoved,
            (double mx, double my, InterruptibleContext ignored) -> handleMouseMoved(mx, my)
        );
    }

    public static SpatialDagCanvasWidget create() {
        return new SpatialDagCanvasWidget();
    }

    //region wiring

    public SpatialDagCanvasWidget host(@Nullable SpatialDagHost host) {
        this.host = host;
        layoutDirty = true;
        return this;
    }

    public SpatialDagCanvasWidget resolver(@Nullable PlanVisualResolver resolver) {
        this.resolver = resolver;
        layoutDirty = true;
        return this;
    }

    public SpatialDagCanvasWidget graph(@Nullable CompiledRecipeGraph graph) {
        this.graph = graph;
        layoutDirty = true;
        return this;
    }

    public SpatialDagCanvasWidget themeMode(@Nullable WorkbenchThemeMode themeMode) {
        this.themeMode = themeMode == null ? WorkbenchThemeMode.defaultMode() : themeMode;
        return this;
    }

    public SpatialDagCanvasWidget inlineBeacons(@Nullable Map<String, String> beacons) {
        this.inlineBeacons = beacons == null ? Map.of() : Map.copyOf(beacons);
        return this;
    }

    public SpatialDagCanvasWidget onViewRequested(@Nullable Consumer<FlowViewMode> listener) {
        this.onViewRequested = listener;
        return this;
    }

    public SpatialDagCanvasWidget onToggleLoopExpanded(@Nullable Consumer<String> listener) {
        this.onToggleLoopExpanded = listener;
        return this;
    }

    public SpatialDagCanvasWidget feedbackSink(MultiSelectActionBarWidget.@Nullable FeedbackSink sink) {
        this.feedbackSink = sink;
        actionBar.feedbackSink(sink);
        return this;
    }

    public SpatialDagCanvasWidget tabStateSupplier(@Nullable Supplier<@Nullable SessionTabState> supplier) {
        this.tabStateSupplier = supplier;
        return this;
    }

    public SpatialDagCanvasWidget onOpenTargetPicker(@Nullable Runnable listener) {
        this.onOpenTargetPicker = listener;
        return this;
    }

    public SpatialDagCanvasWidget onOpenGuidedDecisions(@Nullable Runnable listener) {
        this.onOpenGuidedDecisions = listener;
        return this;
    }

    public static ScrollNavigationMode scrollNavigationMode() {
        return scrollNavMode;
    }

    public static void setScrollNavigationMode(ScrollNavigationMode mode) {
        scrollNavMode = mode == null ? ScrollNavigationMode.auto : mode;
    }

    public boolean minimapUserVisible() {
        return minimapUserVisible;
    }

    public void setMinimapUserVisible(boolean visible) {
        this.minimapUserVisible = visible;
        minimap.setVisible(visible);
        SessionTabState state = resolveActiveTabState();
        if (state != null) {
            state.setMinimapVisible(visible);
        }
    }

    public boolean locatorUserVisible() {
        return locatorUserVisible;
    }

    public void setLocatorUserVisible(boolean visible) {
        this.locatorUserVisible = visible;
        locatorRuler.setCollapsed(!visible);
        persistConfiguredLocatorRulerVisible(visible);
        SessionTabState state = resolveActiveTabState();
        if (state != null) {
            state.setLocatorRulerVisible(visible);
        }
    }

    private static boolean loadConfiguredLocatorRulerVisible() {
        try {
            return ExecutionOverlayClientConfig.workbenchLocatorRulerVisible();
        } catch (RuntimeException | LinkageError ignored) {
            return ExecutionOverlayClientConfig.workbenchLocatorRulerVisibleDefault;
        }
    }

    private static void persistConfiguredLocatorRulerVisible(boolean visible) {
        try {
            ExecutionOverlayClientConfig.setWorkbenchLocatorRulerVisible(visible);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit tests run without a loaded NeoForge ModConfigSpec.
        }
    }

    public SpatialDagCanvasWidget embeddedInStageHeader(boolean embedded) {
        this.embeddedInStageHeader = embedded;
        return this;
    }

    public boolean embeddedInStageHeader() {
        return embeddedInStageHeader;
    }

    public boolean viewSettingsOpen() {
        return viewSettingsPopover != null;
    }

    public boolean isViewSettingsPopoverOpen() {
        return viewSettingsPopover != null;
    }

    public void closeViewSettingsPopover() {
        ViewSettingsPopover active = viewSettingsPopover;
        viewSettingsPopover = null;
        if (active != null && active.parent() instanceof WidgetGroup<?> group) {
            group.remove(active);
        }
    }

    public void toggleViewSettingsPopover() {
        if (viewSettingsPopover != null) {
            closeViewSettingsPopover();
            return;
        }
        CapsuleLayout capsule = capsuleLayout(safeMinecraftFont(), width(), height());
        Rect anchor = capsule.box();
        for (CapsuleChip chip : capsule.chips()) {
            if (chip.action() == CapsuleAction.viewMenu) {
                anchor = new Rect(
                    Math.round(chip.bounds().x()),
                    Math.round(chip.bounds().y()),
                    Math.round(chip.bounds().width()),
                    Math.round(chip.bounds().height())
                );
                break;
            }
        }
        FloatPos scenePt = localToScene(anchor.right(), anchor.bottom() + 4);
        toggleViewSettingsPopoverAt((int) Math.round(scenePt.x), (int) Math.round(scenePt.y));
    }

    public void toggleViewSettingsPopoverAt(int sceneAnchorRightX, int sceneAnchorBottomY) {
        if (viewSettingsPopover != null) {
            closeViewSettingsPopover();
            return;
        }
        if (!lifecycle().mounted() || scene() == null) {
            return;
        }
        int popW = 236;
        int popH = 212;
        int sceneW = Math.max(popW + 8, scene().root().width());
        int sceneH = Math.max(popH + 8, scene().root().height());
        Rect canvasBounds = absoluteBounds();
        int minX = canvasBounds.width() >= popW + 12 ? canvasBounds.x() + 6 : 4;
        int maxX = canvasBounds.width() >= popW + 12 ? canvasBounds.right() - popW - 6 : sceneW - popW - 4;
        int desiredX = sceneAnchorRightX - popW;
        int px = Math.max(4, Math.min(sceneW - popW - 4, Math.max(minX, Math.min(maxX, desiredX))));
        int minY = Math.max(4, canvasBounds.y() + 4);
        int py = Math.max(minY, Math.min(sceneH - popH - 4, sceneAnchorBottomY));
        ViewSettingsPopover popup = new ViewSettingsPopover(px, py, popW, popH);
        addRootWidget(scene().root(), popup);
        viewSettingsPopover = popup;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addRootWidget(WidgetGroup<?> root, Widget widget) {
        ((WidgetGroup) root).addWidget(widget);
    }

    public DagViewport camera() {
        return viewport;
    }

    public DagMinimapWidget minimap() {
        return minimap;
    }

    public DagLocatorRulerWidget locatorRuler() {
        return locatorRuler;
    }

    public MultiSelectActionBarWidget actionBar() {
        return actionBar;
    }

    public @Nullable SpatialDagHost host() {
        return host;
    }

    public Map<String, StepNodeCardRenderer.StepVisuals> visuals() {
        dagLayoutInternal();
        return visuals;
    }

    public @Nullable String hoveredStepId() {
        return hoveredStepId;
    }

    public void setSearchHighlightStepIds(Set<String> stepIds) {
        this.searchHighlightStepIds = (stepIds == null || stepIds.isEmpty()) ? Set.of() : Set.copyOf(stepIds);
    }

    public Set<String> searchHighlightStepIds() {
        return searchHighlightStepIds;
    }

    public @Nullable DagEdgeRoute hoveredEdge() {
        return hoveredEdge;
    }

    void setHighlightKeyHeldSupplier(BooleanSupplier supplier) {
        this.highlightKeyHeldSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    @Nullable
    String lockedTraceStepId() {
        return lockedTraceStepId;
    }

    @Nullable
    DagEdgeRoute lockedTraceEdge() {
        return lockedTraceEdge;
    }

    void toggleLockedTraceStep(String stepId) {
        if (Objects.equals(lockedTraceStepId, stepId)) {
            lockedTraceStepId = null;
        } else {
            lockedTraceStepId = stepId;
            lockedTraceEdge = null;
        }
        traceFocus = "";
    }

    void toggleLockedTraceEdge(DagEdgeRoute edge) {
        if (lockedTraceEdge != null && sameEdge(lockedTraceEdge, edge)) {
            lockedTraceEdge = null;
        } else {
            lockedTraceEdge = edge;
            lockedTraceStepId = null;
        }
        traceFocus = "";
    }

    void clearLockedTrace() {
        if (lockedTraceStepId != null || lockedTraceEdge != null) {
            lockedTraceStepId = null;
            lockedTraceEdge = null;
            traceFocus = "";
        }
    }

    @Nullable
    String effectiveHoveredStepIdForHighlight() {
        return highlightKeyHeldSupplier.getAsBoolean() ? hoveredStepId : null;
    }

    @Nullable
    DagEdgeRoute effectiveHoveredEdgeForHighlight() {
        return highlightKeyHeldSupplier.getAsBoolean() ? hoveredEdge : null;
    }

    @Nullable
    DagEdgeRoute activeHighlightedEdge() {
        String hoverStep = effectiveHoveredStepIdForHighlight();
        DagEdgeRoute hoverEdge = effectiveHoveredEdgeForHighlight();
        if (hoverEdge != null && hoverEdge.kind().isCycleInternal() && cycleParentOf(hoverStep) == null) {
            return hoverEdge;
        }
        if (hoverStep != null) {
            return null;
        }
        if (hoverEdge != null) {
            return hoverEdge;
        }
        if (lockedTraceStepId != null) {
            return null;
        }
        return lockedTraceEdge;
    }

    //endregion

    //region commands

    public void invalidate() {
        layoutDirty = true;
    }

    public void fitToView() {
        PlanDagLayoutResult result = dagLayoutInternal();
        if (result.isEmpty()) {
            return;
        }
        DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
        target.fit(
            result.contentMinX(),
            result.contentMinY(),
            result.contentMaxX(),
            result.contentMaxY(),
            Math.max(1, width()),
            Math.max(1, height()),
            DagViewport.defaultPadding * 2.0f
        );
        animateCameraTo(target.camX(), target.camY(), target.zoom());
    }

    public void focusHome() {
        PlanDagLayoutResult result = dagLayoutInternal();
        if (result.isEmpty()) {
            return;
        }
        DagNodeBox targetNode = findPreferredTargetNode(result, visuals);
        if (targetNode != null) {
            DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
            target.focusOn(targetNode, Math.max(1, width()), Math.max(1, height()));
            animateCameraTo(target.camX(), target.camY(), target.zoom());
        }
    }

    private @Nullable DagNodeBox findPreferredTargetNode(
        PlanDagLayoutResult result,
        Map<String, StepNodeCardRenderer.StepVisuals> nodeVisuals
    ) {
        WorkbenchUiSnapshot snapshot = host != null ? host.snapshot() : lastCheckedSnapshot;
        if (snapshot != null && !snapshot.targets().isEmpty()) {
            Set<StackKey> targetKeys = new TreeSet<>();
            for (var td : snapshot.targets()) {
                targetKeys.add(td.resource());
            }
            DagNodeBox matched = null;
            int matchedLayer = -1;
            boolean matchedPrimary = false;
            boolean matchedProducer = false;
            for (DagNodeBox node : result.nodes()) {
                StepNodeCardRenderer.StepVisuals vis = nodeVisuals.get(node.stepId());
                if (vis == null) {
                    continue;
                }
                boolean isPrimary = vis.primaryOutput() != null && targetKeys.contains(vis.primaryOutput());
                boolean isAnyOut = isPrimary;
                if (!isAnyOut) {
                    for (StackKey out : vis.outputs()) {
                        if (targetKeys.contains(out)) {
                            isAnyOut = true;
                            break;
                        }
                    }
                }
                if (!isAnyOut) {
                    continue;
                }
                boolean isProducer = node.step() instanceof CraftStep || node.step() instanceof CycleLoopStep;
                if (matched == null
                        || (isPrimary && !matchedPrimary)
                        || (isPrimary == matchedPrimary && isProducer && !matchedProducer)
                        || (isPrimary == matchedPrimary && isProducer == matchedProducer && node.layer() > matchedLayer)
                        || (isPrimary == matchedPrimary
                                && isProducer == matchedProducer
                                && node.layer() == matchedLayer
                                && node.stepId().compareTo(matched.stepId()) < 0)) {
                    matched = node;
                    matchedLayer = node.layer();
                    matchedPrimary = isPrimary;
                    matchedProducer = isProducer;
                }
            }
            if (matched != null) {
                return matched;
            }
        }
        DagNodeBox fallback = null;
        int bestLayer = -1;
        for (DagNodeBox node : result.nodes()) {
            if (node.layer() > bestLayer
                    || (node.layer() == bestLayer
                            && fallback != null
                            && node.stepId().compareTo(fallback.stepId()) < 0)) {
                bestLayer = node.layer();
                fallback = node;
            }
        }
        return fallback;
    }

    public boolean focusStep(@Nullable String stepId) {
        if (stepId == null || stepId.isBlank()) {
            return false;
        }
        DagNodeBox node = nodeById(stepId);
        if (node == null) {
            return false;
        }
        DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
        target.focusOn(node, Math.max(1, width()), Math.max(1, height()));
        animateCameraTo(target.camX(), target.camY(), target.zoom());
        return true;
    }

    public void focusStageNodes(List<DagNodeBox> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (DagNodeBox node : nodes) {
            minX = Math.min(minX, node.x());
            minY = Math.min(minY, node.y());
            maxX = Math.max(maxX, node.maxX());
            maxY = Math.max(maxY, node.maxY());
        }
        DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
        target.centerOnWorld((minX + maxX) * 0.5, (minY + maxY) * 0.5, Math.max(1, width()), Math.max(1, height()));
        animateCameraTo(target.camX(), target.camY(), target.zoom());
    }

    private void focusExpandedLoop(DagNodeBox node) {
        if (node == null) {
            return;
        }
        int viewW = Math.max(1, width());
        int viewH = Math.max(1, height());
        DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
        target.fit(node.x(), node.y(), node.maxX(), node.maxY(), viewW, viewH, 48.0f);
        float clampedZoom = Math.max(0.55f, Math.min(1.35f, target.zoom()));
        target.setZoom(clampedZoom);
        target.centerOnWorld(node.centerX(), node.centerY(), viewW, viewH);
        animateCameraTo(target.camX(), target.camY(), target.zoom());
    }

    private void focusAndSelectNode(DagNodeBox node) {
        if (node == null) {
            return;
        }
        applySelection(Set.of(node.stepId()));
        focusStep(node.stepId());
    }

    public SpatialDagCanvasWidget reducedMotion(@Nullable Boolean reducedMotion) {
        this.reducedMotionOverride = reducedMotion;
        if (reducedMotion != null) {
            this.reducedMotion = reducedMotion;
        }
        return this;
    }

    public boolean cameraAnimating() {
        return cameraAnimating;
    }

    public void cancelCameraAnimation() {
        cameraAnimating = false;
    }

    public void advanceCameraAnimation(long deltaMillis) {
        if (deltaMillis > 0L) {
            camAnimClockOffsetNanos += deltaMillis * 1_000_000L;
        }
        long nowNanos = currentAnimNanos();
        stepCameraAnimation(nowNanos);
        stepLodTransition(nowNanos);
    }

    public DagLodLevel.Blend lodBlend() {
        return currentLodBlend;
    }

    private DagLodLevel.Blend stepLodTransition(long nowNanos) {
        DagLodLevel target = DagLodLevel.forZoom(viewport.zoom());
        float detailTarget = target == DagLodLevel.macro ? 0.0f : 1.0f;
        float microTarget = target == DagLodLevel.microRecipe ? 1.0f : 0.0f;
        boolean reduced = effectiveReducedMotion();
        float detail = lodDetailSmoother.update(detailTarget, 14.0f, nowNanos, reduced);
        float micro = lodMicroSmoother.update(microTarget, 14.0f, nowNanos, reduced);
        currentLodBlend = new DagLodLevel.Blend(target, detail, micro);
        return currentLodBlend;
    }

    private void snapLodTransitionToViewport() {
        long nowNanos = currentAnimNanos();
        DagLodLevel target = DagLodLevel.forZoom(viewport.zoom());
        float detailTarget = target == DagLodLevel.macro ? 0.0f : 1.0f;
        float microTarget = target == DagLodLevel.microRecipe ? 1.0f : 0.0f;
        lodDetailSmoother.snap(detailTarget, nowNanos);
        lodMicroSmoother.snap(microTarget, nowNanos);
        currentLodBlend = new DagLodLevel.Blend(target, detailTarget, microTarget);
    }

    private void animateCameraTo(float targetX, float targetY, float targetZoom) {
        boolean instant = effectiveReducedMotion() || cameraEaseMillis <= 0L;
        float clampedZoom = DagViewport.clampZoom(targetZoom);
        if (instant) {
            cameraAnimating = false;
            viewport.setCamera(targetX, targetY);
            viewport.setZoom(clampedZoom);
            cameraInitializedForTab = true;
            persistCameraToTabState();
            return;
        }
        camStartX = viewport.camX();
        camStartY = viewport.camY();
        camStartZoom = viewport.zoom();
        camTargetX = targetX;
        camTargetY = targetY;
        camTargetZoom = clampedZoom;
        camAnimStartNanos = currentAnimNanos();
        cameraAnimating = true;
        cameraInitializedForTab = true;
        persistCameraToTabState();
    }

    private void stepCameraAnimation(long nowNanos) {
        if (!cameraAnimating) {
            return;
        }
        if (effectiveReducedMotion()) {
            viewport.setCamera(camTargetX, camTargetY);
            viewport.setZoom(camTargetZoom);
            cameraAnimating = false;
            persistCameraToTabState();
            return;
        }
        long elapsed = Math.max(0L, nowNanos - camAnimStartNanos);
        float raw = Math.min(1f, elapsed / (cameraEaseMillis * 1_000_000.0f));
        float eased = Easing.CUBIC_OUT.apply(raw);
        viewport.setCamera(camStartX + (camTargetX - camStartX) * eased, camStartY + (camTargetY - camStartY) * eased);
        viewport.setZoom(camStartZoom + (camTargetZoom - camStartZoom) * eased);
        if (raw >= 1f) {
            viewport.setCamera(camTargetX, camTargetY);
            viewport.setZoom(camTargetZoom);
            cameraAnimating = false;
            persistCameraToTabState();
        }
    }

    private boolean effectiveReducedMotion() {
        if (reducedMotionOverride != null) {
            return reducedMotionOverride;
        }
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            reducedMotion = dagHost.isReducedMotion();
        }
        return reducedMotion;
    }

    private long currentAnimNanos() {
        return System.nanoTime() + camAnimClockOffsetNanos;
    }

    public DagEdgeStyle edgeStyle() {
        return edgeStyle;
    }

    public SpatialDagCanvasWidget setEdgeStyle(DagEdgeStyle style) {
        DagEdgeStyle next = style == null ? DagEdgeStyle.orthogonal : style;
        boolean changed = this.edgeStyle != next;
        this.edgeStyle = next;
        if (changed && !layout.isEmpty()) {
            spatialIndex = DagSpatialIndex.build(layout, next, layoutMode, cachedChannelRatios, cachedOrthogonalRoutes);
        }
        SessionTabState state = resolveActiveTabState();
        if (state != null) {
            state.setDagEdgeStyle(this.edgeStyle);
        }
        return this;
    }

    public void cycleLayoutMode() {
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return;
        }
        DagLayoutMode next = switch (dagHost.snapshot().dagLayoutMode()) {
            case horizontalLr -> DagLayoutMode.verticalTb;
            case verticalTb -> DagLayoutMode.horizontalRl;
            case horizontalRl -> DagLayoutMode.verticalBt;
            case verticalBt -> DagLayoutMode.systemSwimlane;
            case systemSwimlane -> DagLayoutMode.horizontalLr;
        };
        dagHost.onSetLayoutMode(next);
        layoutDirty = true;
    }

    public void showView(FlowViewMode mode) {
        if (onViewRequested != null && mode != null) {
            onViewRequested.accept(mode);
        }
    }

    public void clearManualOffsets() {
        previewOffsets = Map.of();
        drag.cancel();
        guides = List.of();
        anchorStepId = null;
        anchorResource = null;
        SessionTabState state = resolveActiveTabState();
        if (state != null) {
            state.setAnchor(null, null);
        }
        layoutDirty = true;
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            dagHost.onClearManualOffsets();
        }
    }

    public void resetTabPlanAndRules() {
        closeViewSettingsPopover();
        cameraInitializedForTab = false;
        autoFittedPlanId = null;
        anchorStepId = null;
        anchorResource = null;
        lastFittedLayoutMode = null;
        locatorRuler.setScrollOffset(0f);
        systemMachineOverrides.clear();
        stepMachineOverrides.clear();
        resolvedSystemMachines = Map.of();
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell != null) {
            shell.resetActiveTabSession();
        } else {
            clearManualOffsets();
        }
        layoutDirty = true;
    }

    public void applySelection(Set<String> stepIds) {
        Set<String> next = stepIds == null ? Set.of() : Set.copyOf(stepIds);
        selectedStepIds = next;
        if (!next.isEmpty()) {
            String primary = next.iterator().next();
            anchorStepId = primary;
            StepNodeCardRenderer.StepVisuals v = visuals.get(primary);
            if (v != null && v.primaryOutput() != null) {
                anchorResource = v.primaryOutput();
            }
            SessionTabState state = resolveActiveTabState();
            if (state != null) {
                state.setAnchor(anchorStepId, anchorResource);
            }
        }
        layoutDirty = true;
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            dagHost.onSelectSteps(next);
        }
    }

    public void setSelectedSteps(Set<String> stepIds) {
        selectedStepIds = stepIds == null ? Set.of() : Set.copyOf(stepIds);
    }

    public Set<String> selectedStepIds() {
        return selectedStepIds;
    }

    public Map<String, FloatPos> dragPreviewOffsets() {
        return Map.copyOf(previewOffsets);
    }

    public PlanDagLayoutResult dagLayout() {
        return dagLayoutInternal();
    }

    private PlanDagLayoutResult dagLayoutInternal() {
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            WorkbenchUiSnapshot currentSnapshot = dagHost.snapshot();
            syncTabStateIfNeeded(currentSnapshot);
            if (!layoutDirty && currentSnapshot == lastCheckedSnapshot && graph == lastCheckedGraph) {
                return layout;
            }
            if (!signatureOf(currentSnapshot).equals(layoutSignature)) {
                layoutDirty = true;
            } else {
                lastCheckedSnapshot = currentSnapshot;
                lastCheckedGraph = graph;
            }
        }
        if (!layoutDirty) {
            return layout;
        }
        if (dagHost == null) {
            layout = PlanDagLayoutResult.empty;
            visuals = new TreeMap<>();
            cachedChannelRatios = Map.of();
            cachedOrthogonalRoutes = Map.of();
            spatialIndex = DagSpatialIndex.empty;
            criticalStepIds = Set.of();
            layoutSignature = "";
            lastCheckedSnapshot = null;
            lastCheckedGraph = null;
            layoutDirty = false;
            return layout;
        }
        WorkbenchUiSnapshot snapshot = dagHost.snapshot();
        boolean sameDirection = lastFittedLayoutMode == snapshot.dagLayoutMode();
        boolean offsetsChanged = !Objects.equals(lastAppliedOffsets, snapshot.manualNodeOffsets());
        AnchorSnapshot prevAnchor = (!layout.isEmpty()
                && cameraInitializedForTab
                && sameDirection
                && !offsetsChanged
                && drag.mode() != DagDragState.Mode.nodeDrag) ? captureAnchor(layout, visuals) : null;
        ProductionPlan plan = snapshot.selectedPlan().orElse(null);
        ProductionPlan compare = snapshot.comparePlan().orElse(null);
        CompiledRecipeGraph recipeGraph = graph == null ? EmptyRecipeGraph.instance : graph;
        layoutMode = snapshot.dagLayoutMode();
        criticalStepIds = plan == null ? Set.of() : CriticalPathCalculator.compute(plan).criticalStepIds();
        PlanDagLayoutResult nextLayout = PlanDagLayout.compute(
            plan,
            compare,
            recipeGraph,
            snapshot.dagLayoutMode(),
            snapshot.expandedLoopStepIds(),
            snapshot.manualNodeOffsets(),
            criticalStepIds
        );
        Map<String, StepNodeCardRenderer.StepVisuals> nextVisuals = buildVisuals(
            nextLayout,
            recipeGraph,
            snapshot.activeSessionRules()
        );
        layout = nextLayout;
        visuals = nextVisuals;
        cachedChannelRatios = DagHitTester.orthogonalChannelRatios(nextLayout.edges(), layoutMode);
        cachedOrthogonalRoutes = DagHitTester.computeOrthogonalPolylines(nextLayout.edges(), nextLayout.nodes(), layoutMode);
        spatialIndex = DagSpatialIndex.build(nextLayout, edgeStyle, layoutMode, cachedChannelRatios, cachedOrthogonalRoutes);
        lastAppliedOffsets = snapshot.manualNodeOffsets();
        layoutSignature = signatureOf(snapshot);
        pruneLockedTrace(nextLayout);
        lastCheckedSnapshot = snapshot;
        lastCheckedGraph = graph;
        layoutDirty = false;
        if (prevAnchor != null && !nextLayout.isEmpty()) {
            restoreAnchorCamera(prevAnchor, nextLayout, nextVisuals);
        }
        String focusLoopId = pendingFocusLoopStepId;
        if (focusLoopId != null && !nextLayout.isEmpty()) {
            pendingFocusLoopStepId = null;
            for (DagNodeBox node : nextLayout.nodes()) {
                if (node.stepId().equals(focusLoopId) && node.expandedLoop()) {
                    focusExpandedLoop(node);
                    break;
                }
            }
        }
        return layout;
    }

    private record AnchorSnapshot(String stepId, @Nullable StackKey resource, float worldX, float worldY) {}

    private @Nullable AnchorSnapshot captureAnchor(
        PlanDagLayoutResult current,
        Map<String, StepNodeCardRenderer.StepVisuals> currentVisuals
    ) {
        DagNodeBox chosen = null;
        if (!selectedStepIds.isEmpty()) {
            String first = selectedStepIds.iterator().next();
            for (DagNodeBox node : current.nodes()) {
                if (node.stepId().equals(first)) {
                    chosen = node;
                    break;
                }
            }
        }
        if (chosen == null && anchorStepId != null) {
            for (DagNodeBox node : current.nodes()) {
                if (node.stepId().equals(anchorStepId)) {
                    chosen = node;
                    break;
                }
            }
        }
        if (chosen == null && anchorResource != null) {
            for (DagNodeBox node : current.nodes()) {
                StepNodeCardRenderer.StepVisuals v = currentVisuals.get(node.stepId());
                if (v != null && anchorResource.equals(v.primaryOutput())) {
                    chosen = node;
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = findPreferredTargetNode(current, currentVisuals);
        }
        if (chosen == null) {
            return null;
        }
        StepNodeCardRenderer.StepVisuals v = currentVisuals.get(chosen.stepId());
        StackKey res = v == null ? anchorResource : v.primaryOutput();
        return new AnchorSnapshot(chosen.stepId(), res, chosen.centerX(), chosen.centerY());
    }

    private void restoreAnchorCamera(
        AnchorSnapshot prev,
        PlanDagLayoutResult nextLayout,
        Map<String, StepNodeCardRenderer.StepVisuals> nextVisuals
    ) {
        DagNodeBox matched = null;
        for (DagNodeBox node : nextLayout.nodes()) {
            if (node.stepId().equals(prev.stepId())) {
                matched = node;
                break;
            }
        }
        if (matched == null && prev.resource() != null) {
            for (DagNodeBox node : nextLayout.nodes()) {
                StepNodeCardRenderer.StepVisuals v = nextVisuals.get(node.stepId());
                if (v != null && prev.resource().equals(v.primaryOutput())) {
                    matched = node;
                    break;
                }
            }
        }
        if (matched == null) {
            return;
        }
        float dx = matched.centerX() - prev.worldX();
        float dy = matched.centerY() - prev.worldY();
        if (Math.abs(dx) >= 1e-4f || Math.abs(dy) >= 1e-4f) {
            cancelCameraAnimation();
            viewport.setCamera(viewport.camX() + dx, viewport.camY() + dy);
            persistCameraToTabState();
        }
        anchorStepId = matched.stepId();
        StepNodeCardRenderer.StepVisuals v = nextVisuals.get(matched.stepId());
        anchorResource = v != null && v.primaryOutput() != null ? v.primaryOutput() : prev.resource();
    }

    private @Nullable SessionTabState resolveActiveTabState() {
        if (tabStateSupplier != null) {
            return tabStateSupplier.get();
        }
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell == null) {
            return null;
        }
        PlannerWorkbenchController controller = shell.activeController();
        return controller == null ? null : controller.state();
    }

    private void syncTabStateIfNeeded(WorkbenchUiSnapshot snapshot) {
        String nextTabId = snapshot.tabId();
        SessionTabState nextState = resolveActiveTabState();
        if (Objects.equals(nextTabId, boundTabId) && nextState == boundTabState) {
            if (nextState != null && !nextState.cameraInitialized() && cameraInitializedForTab) {
                cancelCameraAnimation();
                cameraInitializedForTab = false;
                autoFittedPlanId = null;
                lastFittedLayoutMode = null;
                layoutDirty = true;
            }
            return;
        }
        if (boundTabState != null) {
            if (cameraInitializedForTab) {
                boundTabState.setCameraState(
                    cameraAnimating ? camTargetX : viewport.camX(),
                    cameraAnimating ? camTargetY : viewport.camY(),
                    cameraAnimating ? camTargetZoom : viewport.zoom()
                );
            }
            boundTabState.setDagEdgeStyle(edgeStyle);
            boundTabState.setMinimapVisible(minimapUserVisible);
            boundTabState.setLocatorRulerVisible(locatorUserVisible);
            boundTabState.setLocatorScrollOffset(locatorRuler.scrollOffset());
            boundTabState.setAnchor(anchorStepId, anchorResource);
        }
        boundTabId = nextTabId;
        boundTabState = nextState;
        closeViewSettingsPopover();
        if (nextState != null) {
            edgeStyle = nextState.dagEdgeStyle();
            minimapUserVisible = nextState.minimapVisible();
            minimap.setVisible(minimapUserVisible);
            locatorUserVisible = nextState.locatorRulerVisible();
            locatorRuler.setCollapsed(!locatorUserVisible);
            anchorStepId = nextState.anchorStepId();
            anchorResource = nextState.anchorResource();
            locatorRuler.setScrollOffset(nextState.locatorScrollOffset());
            if (nextState.cameraInitialized()) {
                cancelCameraAnimation();
                viewport.setCamera(nextState.cameraX(), nextState.cameraY());
                viewport.setZoom(nextState.cameraZoom());
                snapLodTransitionToViewport();
                cameraInitializedForTab = true;
                lastFittedLayoutMode = snapshot.dagLayoutMode();
                autoFittedPlanId = snapshot.selectedPlanId();
            } else {
                cameraInitializedForTab = false;
                autoFittedPlanId = null;
                lastFittedLayoutMode = null;
            }
        } else {
            cameraInitializedForTab = false;
            autoFittedPlanId = null;
            lastFittedLayoutMode = null;
        }
        layoutDirty = true;
    }

    private void persistCameraToTabState() {
        SessionTabState state = resolveActiveTabState();
        if (state == null || !cameraInitializedForTab) {
            return;
        }
        state.setCameraState(
            cameraAnimating ? camTargetX : viewport.camX(),
            cameraAnimating ? camTargetY : viewport.camY(),
            cameraAnimating ? camTargetZoom : viewport.zoom()
        );
        state.setAnchor(anchorStepId, anchorResource);
        state.setLocatorScrollOffset(locatorRuler.scrollOffset());
    }

    private String signatureOf(WorkbenchUiSnapshot snapshot) {
        return snapshot.tabId() + "|" + snapshot.runtimeGraphVersion() + "|" + System.identityHashCode(graph) + "|"
                + System.identityHashCode(snapshot.result()) + "|" + snapshot.dagLayoutMode() + "|"
                + snapshot.expandedLoopStepIds() + "|" + snapshot.manualNodeOffsets() + "|" + snapshot.selectedPlanId()
                + "|" + snapshot.comparePlanId() + "|" + snapshot.targets() + "|" + snapshot.phase();
    }

    private Map<String, StepNodeCardRenderer.StepVisuals> buildVisuals(
        PlanDagLayoutResult result,
        CompiledRecipeGraph recipeGraph,
        List<GuidanceRule> rules
    ) {
        if (result.isEmpty()) {
            return Map.of();
        }
        Map<String, StackKey> inferred = new TreeMap<>();
        Map<String, Long> produced = new TreeMap<>();
        for (DagEdgeRoute edge : result.edges()) {
            if (edge.kind() != DagEdgeRoute.EdgeKind.material || edge.resource() == null) {
                continue;
            }
            long amount = edge.sourceTotalProduced();
            if (amount >= produced.getOrDefault(edge.fromStepId(), -1L)) {
                produced.put(edge.fromStepId(), amount);
                inferred.put(edge.fromStepId(), edge.resource());
            }
        }
        Map<Namespace, MachineEntry> systemDefaults = StepNodeCardRenderer.resolveSystemDefaultMachines(
            result,
            recipeGraph,
            rules,
            systemMachineOverrides
        );
        resolvedSystemMachines = systemDefaults;
        Map<String, StepNodeCardRenderer.StepVisuals> out = new TreeMap<>();
        for (DagNodeBox node : result.nodes()) {
            Namespace nodeSystem = systemIdOf(node.step());
            out.put(
                node.stepId(),
                StepNodeCardRenderer.resolve(
                    node.step(),
                    recipeGraph,
                    inferred.get(node.stepId()),
                    hardPinned(node.step(), rules),
                    nodeSystem == null ? null : systemDefaults.get(nodeSystem),
                    stepMachineOverrides.get(node.stepId())
                )
            );
            for (DagNodeBox inner : node.innerLoopNodes()) {
                Namespace innerSystem = systemIdOf(inner.step());
                out.put(
                    inner.stepId(),
                    StepNodeCardRenderer.resolve(
                        inner.step(),
                        recipeGraph,
                        inferred.get(inner.stepId()),
                        hardPinned(inner.step(), rules),
                        innerSystem == null ? null : systemDefaults.get(innerSystem),
                        stepMachineOverrides.get(inner.stepId())
                    )
                );
            }
        }
        return out;
    }

    private static @Nullable Namespace systemIdOf(PlanStep step) {
        if (step instanceof CraftStep craft) {
            return craft.recipeKey().systemId();
        }
        return null;
    }

    private static boolean hardPinned(PlanStep step, List<GuidanceRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return false;
        }
        CompiledRecipeKey key = switch (step) {
            case CraftStep craft -> craft.recipeKey();
            case ConvertStep convert -> convert.conversionRecipeKey();
            default -> null;
        };
        if (key == null) {
            return false;
        }
        for (GuidanceRule rule : rules) {
            if (rule instanceof RecipeRule recipeRule
                    && recipeRule.strength() == RuleStrength.hardPin
                    && key.equals(recipeRule.recipeKey())) {
                return true;
            }
        }
        return false;
    }

    private @Nullable DagNodeBox nodeById(String stepId) {
        for (DagNodeBox node : dagLayoutInternal().nodes()) {
            if (node.stepId().equals(stepId)) {
                return node;
            }
            for (DagNodeBox inner : node.innerLoopNodes()) {
                if (inner.stepId().equals(stepId)) {
                    return inner;
                }
            }
        }
        return null;
    }

    private DagSpatialIndex activeSpatialIndex(PlanDagLayoutResult result) {
        if (result.isEmpty()) {
            spatialIndex = DagSpatialIndex.empty;
            return spatialIndex;
        }
        if (spatialIndex.edgeStyle() != edgeStyle || spatialIndex.edgeCount() != result.edges().size()) {
            spatialIndex = DagSpatialIndex.build(result, edgeStyle, layoutMode, cachedChannelRatios, cachedOrthogonalRoutes);
        }
        return spatialIndex;
    }

    public @Nullable String dropTargetAt(double sceneX, double sceneY) {
        FloatPos local = sceneToLocal(sceneX, sceneY);
        double worldX = viewport.screenToWorldX(local.x);
        double worldY = viewport.screenToWorldY(local.y);
        PlanDagLayoutResult result = dagLayoutInternal();
        DagNodeBox node = activeSpatialIndex(result).nodeAt(worldX, worldY);
        if (node == null) {
            return null;
        }
        DagNodeBox outer = DagHitTester.outerNodeOf(node, result.nodes());
        return outer == null ? node.stepId() : outer.stepId();
    }

    public void setDropHighlight(@Nullable String stepId) {
        this.dropHighlightStepId = stepId;
    }

    /**
     * Rehearses a Co-Pilot action on the canvas without touching plan state.
     */
    public void previewSteps(@Nullable Set<String> stepIds, @Nullable PreviewKind kind) {
        if (stepIds == null || stepIds.isEmpty() || kind == null) {
            previewStepIds = null;
            previewKindValue = null;
            return;
        }
        previewStepIds = Set.copyOf(stepIds);
        previewKindValue = kind;
    }

    public void clearPreview() {
        previewStepIds = null;
        previewKindValue = null;
    }

    /**
     * Returns the previewed steps that actually exist in the current layout, or {@code null} when no preview is active.
     */
    public @Nullable Set<String> previewedStepIds() {
        if (previewStepIds == null || previewKindValue == null) {
            return null;
        }
        PlanDagLayoutResult result = dagLayoutInternal();
        if (result.isEmpty()) {
            return Set.of();
        }
        Set<String> present = new TreeSet<>();
        for (DagNodeBox node : result.nodes()) {
            if (previewStepIds.contains(node.stepId())) {
                present.add(node.stepId());
            }
            for (DagNodeBox inner : node.innerLoopNodes()) {
                if (previewStepIds.contains(inner.stepId())) {
                    present.add(inner.stepId());
                }
            }
        }
        return Set.copyOf(present);
    }

    public @Nullable PreviewKind previewKind() {
        return previewKindValue;
    }

    public void onDropPayload(DragPayload payload, @Nullable String targetStepId) {
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            dagHost.onDrop(payload, targetStepId);
        }
    }

    //endregion

    //region input

    private EventDispatch handleMouseClicked(InputContext input, BubbleContext context) {
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return EventDispatch.pass;
        }
        requestCanvasFocus();
        FloatPos local = sceneToLocal(input.mouseX(), input.mouseY());
        boolean macControlRemappedClick = isMacOs()
                && input.isRightClick()
                && CalculatorInputKeyMappings.isHighlightDagPathControlBound();
        if (highlightKeyHeldSupplier.getAsBoolean() && (input.isLeftClick() || macControlRemappedClick)) {
            DagNodeBox clickedNode = nodeAtLocal(local.x, local.y);
            if (clickedNode != null) {
                toggleLockedTraceStep(clickedNode.stepId());
                if (lockedTraceStepId != null) {
                    applySelection(Set.of(lockedTraceStepId));
                }
                CirrusUiSound.playClickSound();
            } else {
                DagEdgeRoute clickedEdge = activeSpatialIndex(dagLayoutInternal())
                        .edgeAt(local.x, local.y, viewport, DagHitTester.edgeTolerancePx);
                if (clickedEdge != null) {
                    toggleLockedTraceEdge(clickedEdge);
                    CirrusUiSound.playClickSound();
                } else {
                    clearLockedTrace();
                }
            }
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isRightClick()) {
            DagNodeBox node = nodeAtLocal(local.x, local.y);
            if (node != null) {
                dagHost.onNodeContextMenu(node.stepId(), input.mouseX(), input.mouseY(), isShiftDownSafe(input));
            } else {
                dagHost.onCanvasContextMenu(input.mouseX(), input.mouseY());
            }
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isMiddleClick()) {
            cancelCameraAnimation();
            drag.press(DagDragState.Mode.panning, local.x, local.y);
            context.consume();
            return EventDispatch.consumed;
        }
        if (!input.isLeftClick()) {
            return EventDispatch.pass;
        }
        if (!embeddedInStageHeader && clickCapsule(dagHost, local.x, local.y)) {
            context.consume();
            return EventDispatch.consumed;
        }
        if (viewSettingsPopover != null) {
            closeViewSettingsPopover();
        }
        if (dagLayoutInternal().isEmpty() && clickEmptyStateCta(local.x, local.y)) {
            context.consume();
            return EventDispatch.consumed;
        }
        if (clickGuidedCheckpointBanner(local.x, local.y)) {
            context.consume();
            return EventDispatch.consumed;
        }
        if (clickSelectionPreview(local.x, local.y)) {
            context.consume();
            return EventDispatch.consumed;
        }
        DagNodeBox node = nodeAtLocal(local.x, local.y);
        if (node != null && clickHotspot(dagHost, node, local.x, local.y)) {
            context.consume();
            return EventDispatch.consumed;
        }
        if (isShiftDownSafe(input)) {
            drag.press(DagDragState.Mode.marquee, local.x, local.y);
            context.consume();
            return EventDispatch.consumed;
        }
        if (node != null) {
            long nowMs = System.currentTimeMillis();
            if (node.step() instanceof CycleLoopStep
                    && node.stepId().equals(lastClickedStepId)
                    && nowMs - lastClickTimeMs <= 450L) {
                lastClickedStepId = null;
                lastClickTimeMs = 0L;
                if (!node.expandedLoop()) {
                    pendingFocusLoopStepId = node.stepId();
                }
                CirrusUiSound.playClickSound();
                toggleLoopExpanded(dagHost, node.stepId());
                context.consume();
                return EventDispatch.consumed;
            }
            lastClickedStepId = node.stepId();
            lastClickTimeMs = nowMs;
            Set<String> nextSelection = selectionFor(node.stepId(), isShiftDownSafe(input));
            applySelection(nextSelection);
            boolean isInnerLoopCard = cycleParentOf(node.stepId()) != null;
            boolean expandedInteriorClick = false;
            if (node.expandedLoop()) {
                float[] world = viewport.screenToWorld((float) local.x, (float) local.y);
                expandedInteriorClick = !StepNodeCardRenderer.expandedCycleHeaderBounds(node)
                        .contains(world[0], world[1]);
            }
            if (isInnerLoopCard || expandedInteriorClick) {
                draggingStepIds = Set.of();
                cancelCameraAnimation();
                drag.press(DagDragState.Mode.panning, local.x, local.y);
            } else {
                draggingStepIds = Set.of(node.stepId());
                drag.press(DagDragState.Mode.nodeDrag, local.x, local.y);
                captureDragOffsets(draggingStepIds);
                drag.anchor(node.stepId());
            }
            context.consume();
            return EventDispatch.consumed;
        }
        lastClickedStepId = null;
        cancelCameraAnimation();
        drag.press(DagDragState.Mode.panning, local.x, local.y);
        context.consume();
        return EventDispatch.consumed;
    }

    private void requestCanvasFocus() {
        scene().requestFocus(this);
    }

    private Set<String> selectionFor(String stepId, boolean shift) {
        if (!shift) {
            return Set.of(stepId);
        }
        Set<String> next = new TreeSet<>(selectedStepIds);
        if (!next.add(stepId)) {
            next.remove(stepId);
        }
        return next;
    }

    private void captureDragOffsets(Set<String> stepIds) {
        Map<String, FloatPos> offsets = currentOffsets();
        for (String stepId : stepIds) {
            drag.captureOriginal(stepId, offsets.get(stepId));
        }
    }

    private Map<String, FloatPos> currentOffsets() {
        SpatialDagHost dagHost = host;
        return dagHost == null ? Map.of() : dagHost.snapshot().manualNodeOffsets();
    }

    private boolean clickHotspot(SpatialDagHost dagHost, DagNodeBox node, double localX, double localY) {
        float[] world = viewport.screenToWorld((float) localX, (float) localY);
        if (node.step() instanceof CycleLoopStep) {
            if (node.expandedLoop()) {
                DagHitTester.RectF focusBtn = StepNodeCardRenderer.focusLoopButton(node);
                if (focusBtn.contains(world[0], world[1])) {
                    CirrusUiSound.playClickSound();
                    focusExpandedLoop(node);
                    return true;
                }
            }
            DagHitTester.RectF expand = StepNodeCardRenderer.expandButton(node);
            if (expand.contains(world[0], world[1])) {
                if (!node.expandedLoop() && viewport.zoom() < 0.70f) {
                    pendingFocusLoopStepId = node.stepId();
                }
                CirrusUiSound.playClickSound();
                applySelection(Set.of(node.stepId()));
                toggleLoopExpanded(dagHost, node.stepId());
                return true;
            }
        }
        if (node.step() instanceof ProvisionMachineStep provision) {
            DagHitTester.RectF owned = StepNodeCardRenderer.declareOwnedButton(node);
            if (owned.contains(world[0], world[1]) && feedbackSink != null) {
                feedbackSink.send(new DeclareOwnedMachineFeedback(provision.machine(), 1, false));
                return true;
            }
        }
        if (node.step() instanceof CraftStep && DagLodLevel.forZoom(viewport.zoom()) != DagLodLevel.macro) {
            StepNodeCardRenderer.StepVisuals data = visuals.get(node.stepId());
            if (data != null) {
                StepNodeCardRenderer.CardSubRegion hit = StepNodeCardRenderer.hitTestSubRegion(
                    node,
                    data,
                    peekCardScrollOffsets(node.stepId()),
                    safeMinecraftFont(),
                    world[0],
                    world[1]
                );
                if (hit instanceof StepNodeCardRenderer.CardSubRegion.ExtensionTile ext && ext.tile().onClick() != null) {
                    CirrusUiSound.playClickSound();
                    ext.tile().onClick().run();
                    return true;
                }
            }
        }
        String promptId = inlineBeacons.get(node.stepId());
        if (promptId != null && beaconBounds(node).contains(world[0], world[1])) {
            dagHost.onInlineBeaconClick(promptId, node.stepId());
            return true;
        }
        return false;
    }

    private static boolean isShiftDownSafe(InputContext input) {
        return Minecraft.getInstance() != null && input.isShiftDown();
    }

    private static boolean isAltDownSafe(InputContext input) {
        return Minecraft.getInstance() != null && input.isAltDown();
    }

    private void toggleLoopExpanded(SpatialDagHost dagHost, String stepId) {
        if (onToggleLoopExpanded != null) {
            onToggleLoopExpanded.accept(stepId);
        } else {
            dagHost.onToggleLoopExpanded(stepId);
        }
        layoutDirty = true;
    }

    private static DagHitTester.RectF beaconBounds(DagNodeBox node) {
        return new DagHitTester.RectF(node.maxX() - 12.0f, node.y() - 12.0f, 12.0f, 12.0f);
    }

    private boolean clickCapsule(SpatialDagHost dagHost, double localX, double localY) {
        CapsuleLayout layout = capsuleLayout(safeMinecraftFont(), width(), height());
        for (CapsuleChip chip : layout.chips()) {
            if (chip.bounds().contains(localX, localY) && chip.action().interactive()) {
                activateCapsule(dagHost, chip.action());
                return true;
            }
        }
        return false;
    }

    private void activateCapsule(SpatialDagHost dagHost, CapsuleAction action) {
        switch (action) {
            case viewDag -> showView(FlowViewMode.spatialDag);
            case viewLedger -> showView(FlowViewMode.preparationLedger);
            case viewChecklist -> showView(FlowViewMode.executionChecklist);
            case layoutLr -> dagHost.onSetLayoutMode(DagLayoutMode.horizontalLr);
            case layoutTb -> dagHost.onSetLayoutMode(DagLayoutMode.verticalTb);
            case layoutRl -> dagHost.onSetLayoutMode(DagLayoutMode.horizontalRl);
            case layoutBt -> dagHost.onSetLayoutMode(DagLayoutMode.verticalBt);
            case layoutSwimlane -> dagHost.onSetLayoutMode(DagLayoutMode.systemSwimlane);
            case edgeOrthogonal -> setEdgeStyle(DagEdgeStyle.orthogonal);
            case edgeStraight -> setEdgeStyle(DagEdgeStyle.straight);
            case edgeCurved -> setEdgeStyle(DagEdgeStyle.curved);
            case fit -> fitToView();
            case autoLayout -> clearManualOffsets();
            case viewMenu -> toggleViewSettingsPopover();
            case zoomReadout -> {}
        }
        layoutDirty = true;
    }

    private EventDispatch handleMouseDragged(InputContext input, double deltaX, double deltaY, BubbleContext context) {
        FloatPos local = sceneToLocal(input.mouseX(), input.mouseY());
        drag.move(local.x, local.y, System.currentTimeMillis());
        if (!drag.dragging()) {
            return EventDispatch.consumed;
        }
        switch (drag.mode()) {
            case panning -> {
                cancelCameraAnimation();
                viewport.panScreen(deltaX, deltaY);
                cameraInitializedForTab = true;
                persistCameraToTabState();
            }
            case nodeDrag -> {
                updateNodeDrag(isAltDownSafe(input));
                hoverQuickDrop(input.mouseX(), input.mouseY());
            }
            default -> {}
        }
        context.consume();
        return EventDispatch.consumed;
    }

    private @Nullable StackKey draggedPrimaryResource() {
        String anchor = drag.anchorStepId();
        if (anchor == null && !draggingStepIds.isEmpty()) {
            anchor = draggingStepIds.iterator().next();
        }
        if (anchor == null) {
            return null;
        }
        StepNodeCardRenderer.StepVisuals vis = visuals.get(anchor);
        if (vis != null && vis.primaryOutput() != null) {
            return vis.primaryOutput();
        }
        DagNodeBox node = nodeById(anchor);
        if (node != null) {
            return DagRichTooltips
                    .primaryIconOf(node.step(), vis == null ? StepNodeCardRenderer.StepVisuals.empty() : vis);
        }
        return null;
    }

    private void hoverQuickDrop(double sceneX, double sceneY) {
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell instanceof WorkbenchShellWidget shellWidget) {
            RightCoPilotDockWidget dock = shellWidget.rightDockWidget();
            if (dock != null) {
                dock.hoverExternalResourceDrag(sceneX, sceneY, draggedPrimaryResource());
            }
        }
    }

    private boolean dropOnQuickDrop(double sceneX, double sceneY) {
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell instanceof WorkbenchShellWidget shellWidget) {
            RightCoPilotDockWidget dock = shellWidget.rightDockWidget();
            if (dock != null) {
                return dock.dropExternalResource(sceneX, sceneY, draggedPrimaryResource());
            }
        }
        return false;
    }

    private void clearQuickDropHover() {
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell instanceof WorkbenchShellWidget shellWidget) {
            RightCoPilotDockWidget dock = shellWidget.rightDockWidget();
            if (dock != null) {
                dock.clearExternalResourceDrag();
            }
        }
    }

    public boolean finishExternalDrag(double sceneX, double sceneY) {
        DagDragState.Mode mode = drag.mode();
        if (mode != DagDragState.Mode.nodeDrag
                && mode != DagDragState.Mode.panning
                && mode != DagDragState.Mode.marquee) {
            return false;
        }
        boolean wasDragging = drag.dragging();
        boolean consumed = false;
        if (mode == DagDragState.Mode.nodeDrag && wasDragging) {
            if (dropOnQuickDrop(sceneX, sceneY)) {
                previewOffsets = Map.of();
                consumed = true;
            } else if (host != null) {
                for (Map.Entry<String, FloatPos> entry : previewOffsets.entrySet()) {
                    host.onNodeMoved(entry.getKey(), entry.getValue());
                }
                previewOffsets = Map.of();
                layoutDirty = true;
            }
        }
        clearQuickDropHover();
        guides = List.of();
        drag.release();
        return consumed;
    }

    private void updateNodeDrag(boolean altDown) {
        if (draggingStepIds.isEmpty()) {
            return;
        }
        float rawX = drag.worldDeltaX(viewport.zoom());
        float rawY = drag.worldDeltaY(viewport.zoom());
        FloatPos snapped = DagSelectionMath.snappedOffset(rawX, rawY, DagSelectionMath.grid, !altDown);
        if (!altDown) {
            DagNodeBox anchor = nodeById(drag.anchorStepId() == null ? "" : drag.anchorStepId());
            if (anchor != null && !layout.isEmpty()) {
                List<DagHitTester.RectF> others = new ArrayList<>();
                for (DagNodeBox node : layout.nodes()) {
                    if (!draggingStepIds.contains(node.stepId())) {
                        others.add(new DagHitTester.RectF(node.x(), node.y(), node.width(), node.height()));
                    }
                }
                DagHitTester.RectF dragged = new DagHitTester.RectF(
                    anchor.x() + (float) snapped.x,
                    anchor.y() + (float) snapped.y,
                    anchor.width(),
                    anchor.height()
                );
                snapped = DagSelectionMath.magneticSnap(dragged, others, snapped, DagSelectionMath.guideThreshold);
            }
        }
        Map<String, FloatPos> original = drag.originalOffsets();
        Map<String, FloatPos> next = new TreeMap<>();
        for (String stepId : draggingStepIds) {
            FloatPos base = original.getOrDefault(stepId, new FloatPos(0.0, 0.0));
            next.put(stepId, new FloatPos(base.x + snapped.x, base.y + snapped.y));
        }
        previewOffsets = next;
        guides = computeGuides(snapped, altDown);
    }

    private List<DagSelectionMath.GuideLine> computeGuides(FloatPos snapped, boolean altDown) {
        if (altDown || layout.isEmpty() || draggingStepIds.isEmpty()) {
            return List.of();
        }
        List<DagHitTester.RectF> others = new ArrayList<>();
        for (DagNodeBox node : layout.nodes()) {
            if (!draggingStepIds.contains(node.stepId())) {
                others.add(new DagHitTester.RectF(node.x(), node.y(), node.width(), node.height()));
            }
        }
        List<DagSelectionMath.GuideLine> lines = new ArrayList<>();
        for (String stepId : draggingStepIds) {
            DagNodeBox node = nodeById(stepId);
            if (node == null) {
                continue;
            }
            DagHitTester.RectF dragged = new DagHitTester.RectF(
                node.x() + (float) snapped.x,
                node.y() + (float) snapped.y,
                node.width(),
                node.height()
            );
            lines.addAll(DagSelectionMath.guideLines(dragged, others, DagSelectionMath.guideThreshold));
        }
        return lines;
    }

    private EventDispatch handleMouseReleased(InputContext input, BubbleContext context) {
        SpatialDagHost dagHost = host;
        DagDragState.Mode mode = drag.mode();
        boolean wasDragging = drag.dragging();
        FloatPos local = sceneToLocal(input.mouseX(), input.mouseY());
        if (dagHost != null) {
            if (mode == DagDragState.Mode.marquee && wasDragging) {
                float[] press = viewport.screenToWorld((float) drag.pressScreenX(), (float) drag.pressScreenY());
                float[] release = viewport.screenToWorld((float) local.x, (float) local.y);
                applySelection(
                    DagSelectionMath
                            .marqueeSelect(press[0], press[1], release[0], release[1], dagLayoutInternal().nodes())
                );
            } else if (mode == DagDragState.Mode.nodeDrag && wasDragging) {
                if (dropOnQuickDrop(input.mouseX(), input.mouseY())) {
                    previewOffsets = Map.of();
                } else {
                    for (Map.Entry<String, FloatPos> entry : previewOffsets.entrySet()) {
                        dagHost.onNodeMoved(entry.getKey(), entry.getValue());
                    }
                    previewOffsets = Map.of();
                    layoutDirty = true;
                }
            } else if (mode == DagDragState.Mode.panning && !wasDragging) {
                if (hoveredEdge != null) {
                    String targetId = selectedStepIds.contains(hoveredEdge.toStepId())
                            ? hoveredEdge.fromStepId()
                            : hoveredEdge.toStepId();
                    applySelection(Set.of(targetId));
                    focusStep(targetId);
                } else {
                    clearLockedTrace();
                    applySelection(Set.of());
                }
            }
        }
        clearQuickDropHover();
        guides = List.of();
        drag.release();
        context.consume();
        return EventDispatch.consumed;
    }

    private static final class SmoothScrollAxis {
        private float current;
        private float target;
        private float max;

        void scrollBy(float delta, float maxScroll) {
            this.max = Math.max(0.0f, maxScroll);
            this.target = Math.max(0.0f, Math.min(this.max, this.target + delta));
        }

        float stepAndRead() {
            this.target = Math.max(0.0f, Math.min(this.max, this.target));
            if (Math.abs(this.target - this.current) < 0.4f) {
                this.current = this.target;
            } else {
                this.current += (this.target - this.current) * 0.32f;
            }
            return this.current;
        }
    }

    public static final float subRegionTooltipMinZoom = 0.72f;

    private StepNodeCardRenderer.CardScrollOffsets resolveCardScrollOffsets(String stepId) {
        SmoothScrollAxis inAxis = cardScrollAxes.get(stepId + ":in");
        SmoothScrollAxis outAxis = cardScrollAxes.get(stepId + ":out");
        SmoothScrollAxis valAxis = cardScrollAxes.get(stepId + ":val");
        SmoothScrollAxis extAxis = cardScrollAxes.get(stepId + ":ext");
        if (inAxis == null && outAxis == null && valAxis == null && extAxis == null) {
            return StepNodeCardRenderer.CardScrollOffsets.zero;
        }
        return new StepNodeCardRenderer.CardScrollOffsets(
            inAxis == null ? 0.0f : inAxis.stepAndRead(),
            outAxis == null ? 0.0f : outAxis.stepAndRead(),
            valAxis == null ? 0.0f : valAxis.stepAndRead(),
            extAxis == null ? 0.0f : extAxis.stepAndRead()
        );
    }

    private StepNodeCardRenderer.CardScrollOffsets peekCardScrollOffsets(String stepId) {
        SmoothScrollAxis inAxis = cardScrollAxes.get(stepId + ":in");
        SmoothScrollAxis outAxis = cardScrollAxes.get(stepId + ":out");
        SmoothScrollAxis valAxis = cardScrollAxes.get(stepId + ":val");
        SmoothScrollAxis extAxis = cardScrollAxes.get(stepId + ":ext");
        if (inAxis == null && outAxis == null && valAxis == null && extAxis == null) {
            return StepNodeCardRenderer.CardScrollOffsets.zero;
        }
        return new StepNodeCardRenderer.CardScrollOffsets(
            inAxis == null ? 0.0f : inAxis.current,
            outAxis == null ? 0.0f : outAxis.current,
            valAxis == null ? 0.0f : valAxis.current,
            extAxis == null ? 0.0f : extAxis.current
        );
    }

    /**
     * Sets the default machine for the entire {@link Namespace} recipe system / category of
     * {@code node}, updating all unconstrained compatible steps in that system together while
     * preserving explicitly specialized per-step overrides or constraint-narrowed recipes.
     */
    public void selectSystemMachine(DagNodeBox node, MachineEntry picked) {
        if (node == null || picked == null || picked.isEmpty()) {
            return;
        }
        String stepId = node.stepId();
        StepNodeCardRenderer.StepVisuals current = visuals.get(stepId);
        Namespace systemId = current != null ? current.systemId() : systemIdOf(node.step());
        if (systemId == null) {
            selectStepMachine(node, picked);
            return;
        }
        systemMachineOverrides.put(systemId, picked);
        stepMachineOverrides.remove(stepId);
        Map<Namespace, MachineEntry> updatedSystemDefaults = new HashMap<>(resolvedSystemMachines);
        updatedSystemDefaults.put(systemId, picked);
        resolvedSystemMachines = updatedSystemDefaults;

        Map<String, StepNodeCardRenderer.StepVisuals> mutable = visuals instanceof TreeMap<String, StepNodeCardRenderer.StepVisuals>
                ? visuals
                : new TreeMap<>(visuals);
        for (Map.Entry<String, StepNodeCardRenderer.StepVisuals> entry : mutable.entrySet()) {
            String id = entry.getKey();
            StepNodeCardRenderer.StepVisuals v = entry.getValue();
            if (!Objects.equals(systemId, v.systemId()) || stepMachineOverrides.containsKey(id)) {
                continue;
            }
            if (!v.compatibleMachines().isEmpty() && !v.compatibleMachines().contains(picked)) {
                continue;
            }
            if (!id.equals(stepId)
                    && v.machineSpecialized()
                    && v.machine() != null
                    && !v.machine().constraint().isEmpty()) {
                continue;
            }
            mutable.put(id, v.withActiveMachine(picked, false));
        }
        visuals = mutable;

        if (node.step() instanceof CraftStep craft
                && craft.chosenMachine().isPresent()
                && !picked.equals(craft.chosenMachine().get())
                && feedbackSink != null) {
            MachineRule rule = new MachineRule(
                "rule:build:" + picked.canonicalKey(),
                GuidanceScope.session,
                RuleStrength.softPrefer,
                picked,
                true
            );
            feedbackSink.send(new ApplyRulesFeedback(List.of(rule), false));
        }
    }

    /**
     * Sets a step-specific machine override (for recipes with special constraints or projections)
     * without changing the shared default machine for other steps in the same system.
     */
    public void selectStepMachine(DagNodeBox node, MachineEntry picked) {
        if (node == null || picked == null || picked.isEmpty()) {
            return;
        }
        String stepId = node.stepId();
        StepNodeCardRenderer.StepVisuals current = visuals.get(stepId);
        Namespace systemId = current != null ? current.systemId() : systemIdOf(node.step());
        MachineEntry sysDefault = systemId == null ? null : resolvedSystemMachines.get(systemId);
        boolean specialized = sysDefault == null || !picked.equals(sysDefault);
        if (specialized) {
            stepMachineOverrides.put(stepId, picked);
        } else {
            stepMachineOverrides.remove(stepId);
        }
        if (current != null) {
            Map<String, StepNodeCardRenderer.StepVisuals> mutable = visuals instanceof TreeMap<String, StepNodeCardRenderer.StepVisuals>
                    ? visuals
                    : new TreeMap<>(visuals);
            mutable.put(stepId, current.withActiveMachine(picked, specialized));
            visuals = mutable;
        }
    }

    public void clearStepMachineOverride(String stepId) {
        if (stepId == null || stepMachineOverrides.remove(stepId) == null) {
            return;
        }
        StepNodeCardRenderer.StepVisuals current = visuals.get(stepId);
        if (current != null && current.systemId() != null) {
            MachineEntry sysDefault = resolvedSystemMachines.get(current.systemId());
            if (sysDefault != null
                    && (current.compatibleMachines().isEmpty() || current.compatibleMachines().contains(sysDefault))) {
                Map<String, StepNodeCardRenderer.StepVisuals> mutable = visuals instanceof TreeMap<String, StepNodeCardRenderer.StepVisuals>
                        ? visuals
                        : new TreeMap<>(visuals);
                mutable.put(stepId, current.withActiveMachine(sysDefault, false));
                visuals = mutable;
            }
        }
        layoutDirty = true;
    }

    public Map<Namespace, MachineEntry> systemMachineOverrides() {
        return Map.copyOf(systemMachineOverrides);
    }

    public Map<String, MachineEntry> stepMachineOverrides() {
        return Map.copyOf(stepMachineOverrides);
    }

    private void handleMachineTooltipPick(DagNodeBox node, MachineEntry picked) {
        if (isAltModifierDown()) {
            selectStepMachine(node, picked);
        } else {
            selectSystemMachine(node, picked);
        }
    }

    private boolean handleCardScrollWheel(double localX, double localY, double scrollX, double scrollY) {
        PlanDagLayoutResult current = layout;
        if (current == null || current.isEmpty() || DagLodLevel.forZoom(viewport.zoom()) == DagLodLevel.macro) {
            return false;
        }
        Font font = safeMinecraftFont();
        float wx = (float) viewport.screenToWorldX(localX);
        float wy = (float) viewport.screenToWorldY(localY);
        for (int i = current.nodes().size() - 1; i >= 0; i--) {
            DagNodeBox node = current.nodes().get(i);
            if (node.step() instanceof CycleLoopStep && node.expandedLoop()) {
                List<DagNodeBox> innerNodes = node.innerLoopNodes();
                for (int j = innerNodes.size() - 1; j >= 0; j--) {
                    DagNodeBox inner = innerNodes.get(j);
                    if (tryScrollNodeCard(inner, inner, font, wx, wy, scrollX, scrollY)) {
                        return true;
                    }
                }
                continue;
            }
            if (!(node.step() instanceof CraftStep) && !(node.step() instanceof CycleLoopStep)) {
                continue;
            }
            FloatPos delta = visualDragDelta(node.stepId());
            DagNodeBox box = delta == null ? node : shifted(node, delta);
            if (wx < box.x() || wx > box.maxX() || wy < box.y() || wy > box.maxY()) {
                continue;
            }
            return tryScrollNodeCard(node, box, font, wx, wy, scrollX, scrollY);
        }
        return false;
    }

    private boolean tryScrollNodeCard(
        DagNodeBox node,
        DagNodeBox box,
        @Nullable Font font,
        float wx,
        float wy,
        double scrollX,
        double scrollY
    ) {
        if (wx < box.x() || wx > box.maxX() || wy < box.y() || wy > box.maxY()) {
            return false;
        }
        StepNodeCardRenderer.StepVisuals data = visuals.get(node.stepId());
        if (data == null) {
            return false;
        }
        StepNodeCardRenderer.CardScrollRegions regions = StepNodeCardRenderer.scrollRegions(box, data, font);
        if (regions.inputMaxScroll() > 0.5f && regions.inputBox().contains(wx, wy)) {
            cardScrollAxes.computeIfAbsent(node.stepId() + ":in", k -> new SmoothScrollAxis())
                    .scrollBy((float) (-scrollY * 18.0), regions.inputMaxScroll());
            return true;
        }
        if (regions.outputMaxScroll() > 0.5f && regions.outputBox().contains(wx, wy)) {
            cardScrollAxes.computeIfAbsent(node.stepId() + ":out", k -> new SmoothScrollAxis())
                    .scrollBy((float) (-scrollY * 18.0), regions.outputMaxScroll());
            return true;
        }
        if (regions.valueMaxScroll() > 0.5f && regions.valueBox().contains(wx, wy)) {
            double primary = Math.abs(scrollX) > 1e-4 ? -scrollX : -scrollY;
            cardScrollAxes.computeIfAbsent(node.stepId() + ":val", k -> new SmoothScrollAxis())
                    .scrollBy((float) (primary * 24.0), regions.valueMaxScroll());
            return true;
        }
        if (regions.extensionMaxScroll() > 0.5f && regions.extensionBox().contains(wx, wy)) {
            double primary = Math.abs(scrollX) > 1e-4 ? -scrollX : -scrollY;
            cardScrollAxes.computeIfAbsent(node.stepId() + ":ext", k -> new SmoothScrollAxis())
                    .scrollBy((float) (primary * 24.0), regions.extensionMaxScroll());
            return true;
        }
        return false;
    }

    private EventDispatch handleMouseScrolled(
        double mouseX,
        double mouseY,
        double scrollX,
        double scrollY,
        BubbleContext context
    ) {
        FloatPos local = sceneToLocal(mouseX, mouseY);
        if (!handleScroll(local.x, local.y, scrollX, scrollY, isZoomModifierDown(), isShiftModifierDown())) {
            return EventDispatch.pass;
        }
        context.consume();
        return EventDispatch.consumed;
    }

    public boolean handleScroll(
        double localX,
        double localY,
        double scrollX,
        double scrollY,
        boolean zoomModifierDown,
        boolean shiftDown
    ) {
        if (Math.abs(scrollX) < 1e-6 && Math.abs(scrollY) < 1e-6) {
            return false;
        }
        if (!zoomModifierDown && handleCardScrollWheel(localX, localY, scrollX, scrollY)) {
            return true;
        }
        boolean mac = isMacOs();
        boolean panMode = switch (scrollNavMode) {
            case trackpadPan -> !zoomModifierDown;
            case mouseZoom -> Math.abs(scrollX) > 1e-4 || shiftDown;
            case auto -> mac ? !zoomModifierDown : (Math.abs(scrollX) > 1e-4 || shiftDown);
        };
        if (panMode) {
            cancelCameraAnimation();
            if (!mac && scrollNavMode != ScrollNavigationMode.trackpadPan && Math.abs(scrollX) <= 1e-4 && shiftDown) {
                viewport.panScreen(scrollY * 32.0, 0.0);
            } else {
                viewport.panScreen(scrollX * 26.0, scrollY * 26.0);
            }
            cameraInitializedForTab = true;
            persistCameraToTabState();
            return true;
        }
        if (Math.abs(scrollY) < 1e-6) {
            return false;
        }
        DagViewport target = cameraAnimating
                ? new DagViewport(camTargetX, camTargetY, camTargetZoom)
                : new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
        double clampedDelta = Math.max(-4.0, Math.min(4.0, scrollY));
        double factor = Math.pow(DagViewport.wheelStep, clampedDelta);
        target.zoomAt(localX, localY, factor);
        animateCameraTo(target.camX(), target.camY(), target.zoom());
        return true;
    }

    private static boolean isMacOs() {
        try {
            return Minecraft.ON_OSX;
        } catch (RuntimeException | LinkageError ignored) {
            return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        }
    }

    public void applyPinchZoom(double localX, double localY, double magnificationDelta) {
        if (!Double.isFinite(magnificationDelta) || Math.abs(magnificationDelta) < 1e-5) {
            return;
        }
        cancelCameraAnimation();
        double clamped = Math.max(-0.5, Math.min(0.5, magnificationDelta));
        double factor = Math.exp(clamped * 1.65);
        viewport.zoomAt(localX, localY, factor);
        cameraInitializedForTab = true;
        persistCameraToTabState();
    }

    private void pollMacTrackpadPinch(int mouseX, int mouseY, int canvasWidth, int canvasHeight) {
        if (!isMacOs()) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getWindow() == null) {
                return;
            }
            double mag = MacTrackpadPinchBridge.drainMagnification(mc.getWindow().getWindow());
            if (Math.abs(mag) > 1e-5 && mouseX >= 0 && mouseX < canvasWidth && mouseY >= 0 && mouseY < canvasHeight) {
                applyPinchZoom(mouseX, mouseY, mag);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless tests run without an active GLFW window.
        }
    }

    private static boolean isZoomModifierDown() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getWindow() == null) {
                return false;
            }
            long win = mc.getWindow().getWindow();
            return InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_CONTROL)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_CONTROL)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_SUPER)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_SUPER)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_ALT)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_ALT);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean isShiftModifierDown() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getWindow() == null) {
                return false;
            }
            long win = mc.getWindow().getWindow();
            return InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_SHIFT)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_SHIFT);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean isAltModifierDown() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getWindow() == null) {
                return false;
            }
            long win = mc.getWindow().getWindow();
            return InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_ALT)
                    || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_ALT);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private void handleMouseMoved(double mouseX, double mouseY) {
        if (drag.active()) {
            return;
        }
        FloatPos local = sceneToLocal(mouseX, mouseY);
        if (!locatorRuler.scrubbing() && !isCanvasPointInLocatorRuler(local.x, local.y)) {
            locatorRuler.clearHover();
        }
        float[] world = viewport.screenToWorld((float) local.x, (float) local.y);
        PlanDagLayoutResult result = dagLayoutInternal();
        DagSpatialIndex index = activeSpatialIndex(result);
        DagNodeBox node = index.nodeAt(world[0], world[1]);
        String nextHover = node == null ? null : node.stepId();
        if (!Objects.equals(nextHover, hoveredStepId)) {
            hoveredStepId = nextHover;
            traceFocus = "";
        }
        hoveredEdge = index.edgeAt(local.x, local.y, viewport, DagHitTester.edgeTolerancePx);
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            long now = System.currentTimeMillis();
            if (now - lastHoverPublishMs > hoverPublishIntervalMs) {
                lastHoverPublishMs = now;
                dagHost.onHoverStep(hoveredStepId);
                dagHost.onHoverEdge(
                    hoveredEdge == null ? null : hoveredEdge.fromStepId(),
                    hoveredEdge == null ? null : hoveredEdge.toStepId(),
                    hoveredEdge == null ? null : hoveredEdge.resource()
                );
            }
        }
    }

    private EventDispatch handleKeyPressed(InputContext input, BubbleContext context) {
        if (input.isKey(GLFW.GLFW_KEY_ESCAPE)) {
            if (viewSettingsPopover != null) {
                closeViewSettingsPopover();
                context.consume();
                return EventDispatch.consumed;
            }
            if (drag.escape()) {
                previewOffsets = Map.of();
                guides = List.of();
                layoutDirty = true;
                context.consume();
                return EventDispatch.consumed;
            }
            if (lockedTraceStepId != null || lockedTraceEdge != null) {
                clearLockedTrace();
                context.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        }
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return EventDispatch.pass;
        }
        if (input.isKey(GLFW.GLFW_KEY_F)) {
            fitToView();
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_EQUAL) || input.isKey(GLFW.GLFW_KEY_KP_ADD)) {
            DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
            target.zoomAt(width() * 0.5, height() * 0.5, DagViewport.wheelStep * 1.12);
            animateCameraTo(target.camX(), target.camY(), target.zoom());
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_MINUS) || input.isKey(GLFW.GLFW_KEY_KP_SUBTRACT)) {
            DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
            target.zoomAt(width() * 0.5, height() * 0.5, 1.0 / (DagViewport.wheelStep * 1.12));
            animateCameraTo(target.camX(), target.camY(), target.zoom());
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_0) || input.isKey(GLFW.GLFW_KEY_KP_0)) {
            DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
            target.zoomAt(width() * 0.5, height() * 0.5, 1.0 / Math.max(0.01, viewport.zoom()));
            animateCameraTo(target.camX(), target.camY(), 1.0f);
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_HOME)) {
            focusHome();
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_L)) {
            clearManualOffsets();
            context.consume();
            return EventDispatch.consumed;
        }
        if (input.isKey(GLFW.GLFW_KEY_R)) {
            cycleLayoutMode();
            context.consume();
            return EventDispatch.consumed;
        }
        if (handleViewShortcut(input, GLFW.GLFW_KEY_1, FlowViewMode.spatialDag)
                || handleViewShortcut(input, GLFW.GLFW_KEY_2, FlowViewMode.preparationLedger)
                || handleViewShortcut(input, GLFW.GLFW_KEY_3, FlowViewMode.executionChecklist)) {
            context.consume();
            return EventDispatch.consumed;
        }
        return EventDispatch.pass;
    }

    private boolean handleViewShortcut(InputContext input, int key, FlowViewMode mode) {
        if (!input.isKey(key)) {
            return false;
        }
        showView(mode);
        return true;
    }

    //endregion

    //region tick

    @Override
    public void tick() {
        super.tick();
        frameTimeMs = System.currentTimeMillis();
        long nowNanos = currentAnimNanos();
        stepCameraAnimation(nowNanos);
        stepLodTransition(nowNanos);
        if (width() > 0 && height() > 0) {
            minimap.adaptToCanvas(width(), height());
        }
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return;
        }
        if (reducedMotionOverride == null) {
            reducedMotion = dagHost.isReducedMotion();
        }
        WorkbenchUiSnapshot snapshot = dagHost.snapshot();
        selectedStepIds = snapshot.selectedStepIds();
        hoveredStepId = snapshot.hoveredStepId();
        PlanDagLayoutResult result = dagLayoutInternal();
        minimap.theme(resolvedThemeMode()).setLayoutContent(result);
        syncLocatorRuler(result);
        actionBar.selection(selectedNodes(result));
    }

    private void syncLocatorRuler(PlanDagLayoutResult result) {
        minimap.setVisible(minimapUserVisible && width() >= 220 && height() >= 120);
        locatorRuler.setCollapsed(!locatorUserVisible);
        int topClear = embeddedInStageHeader ? 10 : (isZenMode() ? 32 : capsuleHeight + capsuleInset + 6);
        locatorRuler.syncState(
            result,
            layoutMode,
            visuals,
            resolver,
            selectedStepIds,
            criticalStepIds,
            inlineBeacons,
            width(),
            height(),
            10,
            topClear
        );
    }

    private boolean isZenMode() {
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        return shell != null && shell.zenMode();
    }

    private WorkbenchThemeMode resolvedThemeMode() {
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        return shell != null ? shell.theme() : themeMode;
    }

    private List<DagNodeBox> selectedNodes(PlanDagLayoutResult result) {
        if (selectedStepIds.isEmpty()) {
            lastSelectedNodesLayout = result;
            lastSelectedNodesIds = selectedStepIds;
            cachedSelectedNodes = List.of();
            return cachedSelectedNodes;
        }
        if (lastSelectedNodesLayout == result && Objects.equals(lastSelectedNodesIds, selectedStepIds)) {
            return cachedSelectedNodes;
        }
        DagSpatialIndex index = activeSpatialIndex(result);
        List<DagNodeBox> nodes = new ArrayList<>(selectedStepIds.size());
        for (String id : selectedStepIds) {
            DagNodeBox found = index.nodeById(id);
            if (found != null) {
                nodes.add(found);
            }
        }
        lastSelectedNodesLayout = result;
        lastSelectedNodesIds = selectedStepIds;
        cachedSelectedNodes = nodes;
        return nodes;
    }

    //endregion

    //region render

    private void syncConfiguredDefaultEdgeStyle() {
        int currentVersion = ExecutionOverlayClientConfig.workbenchDefaultDagEdgeStyleVersion();
        if (currentVersion != observedDefaultEdgeStyleVersion) {
            observedDefaultEdgeStyleVersion = currentVersion;
            setEdgeStyle(ExecutionOverlayClientConfig.workbenchDefaultDagEdgeStyle());
        }
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        syncConfiguredDefaultEdgeStyle();
        long nowNanos = currentAnimNanos();
        stepCameraAnimation(nowNanos);
        PlanDagLayoutResult result = dagLayoutInternal();
        CirrusPalette palette = palette();
        int width = width();
        int height = height();
        if (width <= 0 || height <= 0) {
            return;
        }
        pollMacTrackpadPinch(mouseX, mouseY, width, height);
        autoFitNewPlan(result, width, height);
        DagLodLevel.Blend lodBlend = stepLodTransition(nowNanos);
        syncLocatorRuler(result);
        syncLocatorRulerPointerHover(mouseX, mouseY, width, height);
        canvas.withClip(0, 0, width, height, () -> {
            canvas.fill(0, 0, width, height, palette.canvasVoid());
            WorkbenchPaint.dotGrid(canvas, width, height, viewport.camX(), viewport.camY(), viewport.zoom(), palette);
            if (!result.isEmpty()) {
                float zoom = viewport.zoom();
                float camX = viewport.camX();
                float camY = viewport.camY();
                float visX0 = viewport.visibleWorldX0();
                float visY0 = viewport.visibleWorldY0();
                float visX1 = viewport.visibleWorldX1(width);
                float visY1 = viewport.visibleWorldY1(height);
                Set<String> moved = previewOffsets.isEmpty() ? Set.of() : previewOffsets.keySet();
                float hoverWorldX = (mouseX >= 0 && mouseX < width && mouseY >= 0 && mouseY < height)
                        ? (float) viewport.screenToWorldX(mouseX)
                        : Float.NaN;
                float hoverWorldY = (mouseX >= 0 && mouseX < width && mouseY >= 0 && mouseY < height)
                        ? (float) viewport.screenToWorldY(mouseY)
                        : Float.NaN;
                canvas.pushTransform();
                canvas.translate(-camX * zoom, -camY * zoom);
                canvas.scale(zoom);
                try {
                    drawSwimlanes(canvas, result, palette, lodBlend, visX0, visY0, visX1, visY1);
                    drawLocatorHighlights(canvas, result, palette, visX0, visY0, visX1, visY1);
                    drawExpandedLoopContainers(
                        canvas,
                        result,
                        palette,
                        lodBlend,
                        visX0,
                        visY0,
                        visX1,
                        visY1,
                        hoverWorldX,
                        hoverWorldY
                    );
                    drawEdges(canvas, result, palette, lodBlend, moved, visX0, visY0, visX1, visY1);
                    drawNodes(canvas, result, palette, lodBlend, visX0, visY0, visX1, visY1, hoverWorldX, hoverWorldY);
                    drawPreviews(canvas, result, palette, visX0, visY0, visX1, visY1);
                    for (DagSelectionMath.GuideLine guide : guides) {
                        drawDashed(canvas, guide, palette);
                    }
                    drawBeacons(canvas, result, palette, visX0, visY0, visX1, visY1);
                } finally {
                    canvas.popTransform();
                }
                drawMarquee(canvas, palette);
                drawGuidedCheckpointBanner(canvas, palette, width, height, mouseX, mouseY);
                drawSelectionPreviewBar(canvas, result, palette, width, height, mouseX, mouseY);
                drawLocatorCursorPreview(canvas, palette, width, height);
            } else {
                drawEmptyStateCard(canvas, palette, width, height, mouseX, mouseY);
            }
            if (!embeddedInStageHeader) {
                drawCapsule(canvas, palette, width, height, mouseX, mouseY);
            }
        });
    }

    public Rect emptyStateBounds() {
        return emptyStateBounds(width(), height());
    }

    public Rect emptyStateBounds(int canvasWidth, int canvasHeight) {
        if (canvasWidth <= 0 || canvasHeight <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int cardW = Math.min(Math.max(140, canvasWidth - 32), 288);
        int cardH = Math.min(86, Math.max(54, canvasHeight - capsuleHeight - capsuleInset - 24));
        int x = Math.max(48, (canvasWidth - cardW) / 2);
        if (x + cardW > canvasWidth - 8) {
            x = Math.max(8, (canvasWidth - cardW) / 2);
        }
        int topStart = Math.max(48, capsuleHeight + capsuleInset + 12);
        int availableHeight = Math.max(cardH, canvasHeight - topStart - 12);
        int y = topStart + Math.max(0, (availableHeight - cardH) / 2);
        if (y + cardH > canvasHeight - 8) {
            y = Math.max(4, canvasHeight - cardH - 8);
        }
        return new Rect(x, y, Math.min(cardW, Math.max(0, canvasWidth - x - 4)), cardH);
    }

    public Rect emptyStateCtaBounds(int canvasWidth, int canvasHeight) {
        Rect card = emptyStateBounds(canvasWidth, canvasHeight);
        if (card.width() < 100 || card.height() < 70) {
            return new Rect(0, 0, 0, 0);
        }
        int btnW = Math.min(184, card.width() - 28);
        int btnH = 20;
        return new Rect(card.x() + (card.width() - btnW) / 2, card.bottom() - btnH - 8, btnW, btnH);
    }

    private boolean clickEmptyStateCta(double localX, double localY) {
        Rect cta = emptyStateCtaBounds(width(), height());
        if (cta.width() <= 0 || cta.height() <= 0) {
            return false;
        }
        if (!ChromeText.hit(localX, localY, cta.x(), cta.y(), cta.width(), cta.height())) {
            return false;
        }
        if (onOpenTargetPicker != null) {
            onOpenTargetPicker.run();
            return true;
        }
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell instanceof WorkbenchShellWidget shellWidget) {
            shellWidget.openTargetCatalogPicker();
            return true;
        }
        return false;
    }

    private void drawEmptyStateCard(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int height,
        int mouseX,
        int mouseY
    ) {
        Rect card = emptyStateBounds(width, height);
        if (card.width() <= 0 || card.height() <= 0) {
            return;
        }
        canvas.shadow(card.x(), card.y(), card.width(), card.height(), 3f, 3f, 6f, palette.dropShadow());
        OreUiPaint.raisedCard(canvas, card.x(), card.y(), card.width(), card.height(), palette, false, false);

        int iconSize = 14;
        int iconX = card.x() + (card.width() - iconSize) / 2;
        int iconY = card.y() + 8;
        var targetIcon = CirrusThemeIcons.resolve(CirrusTextures.Icon.calculatorTarget, themeMode);
        canvas.texture(targetIcon, iconX, iconY, iconSize, iconSize);

        Component title = emptyStateTitle();
        int maxTextWidth = Math.max(0, card.width() - 16);
        Component fittedTitle = ChromeText.fit(canvas, title, maxTextWidth);
        int titleX = card.x() + Math.max(8, (card.width() - ChromeText.width(canvas, fittedTitle)) / 2);
        int titleY = ChromeText.centeredY(iconY + iconSize + 3, 13, canvas);
        ChromeText.draw(canvas, fittedTitle, titleX, titleY, palette.textPrimary());

        Component hint = emptyStateHint();
        Component fittedHint = ChromeText.fit(canvas, hint, maxTextWidth);
        int hintX = card.x() + Math.max(8, (card.width() - ChromeText.width(canvas, fittedHint)) / 2);
        int hintY = ChromeText.centeredY(iconY + iconSize + 17, 13, canvas);
        ChromeText.draw(canvas, fittedHint, hintX, hintY, palette.textMuted());

        Rect cta = emptyStateCtaBounds(width, height);
        if (cta.width() > 0 && cta.height() > 0) {
            boolean hover = ChromeText.hit(mouseX, mouseY, cta.x(), cta.y(), cta.width(), cta.height());
            OreUiPaint.raisedButton(
                canvas,
                cta.x(),
                cta.y(),
                cta.width(),
                cta.height(),
                palette,
                false,
                hover,
                true,
                false
            );
            Component ctaLabel = Component.translatable("cirrus.ui.workbench.flow.choose_target_cta");
            Component fittedCta = ChromeText.fit(canvas, ctaLabel, cta.width() - 12);
            int cx = cta.x() + Math.max(6, (cta.width() - ChromeText.width(canvas, fittedCta)) / 2);
            ChromeText.draw(
                canvas,
                fittedCta,
                cx,
                ChromeText.centeredButtonY(cta.y(), cta.height(), canvas),
                palette.textOnAccent()
            );
        }
    }

    public Rect guidedCheckpointBounds(int canvasWidth, int canvasHeight) {
        if (!shouldShowGuidedCheckpoint() || canvasWidth < 220 || canvasHeight < 120) {
            return new Rect(0, 0, 0, 0);
        }
        int toastH = 26;
        int toastW = Math.min(244, Math.max(176, canvasWidth - 28));
        int x = Math.max(10, canvasWidth - toastW - 10);
        int bottomReserve = layoutMode.isVertical() ? 10 : DagLocatorRulerWidget.horizontalHeight + 16;
        int y = Math.max(10, canvasHeight - bottomReserve - toastH);
        return new Rect(x, y, toastW, toastH);
    }

    private boolean shouldShowGuidedCheckpoint() {
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return false;
        }
        var result = dagHost.snapshot().result();
        if (result == null || result.decisionPrompts().isEmpty()) {
            return false;
        }
        SessionTabState state = resolveActiveTabState();
        if (state != null && (!state.guidedPauseEnabled() || state.guidedPauseDismissed())) {
            return false;
        }
        return true;
    }

    private boolean clickGuidedCheckpointBanner(double localX, double localY) {
        Rect banner = guidedCheckpointBounds(width(), height());
        if (banner.width() <= 0 || banner.height() <= 0) {
            return false;
        }
        if (!ChromeText.hit(localX, localY, banner.x(), banner.y(), banner.width(), banner.height())) {
            return false;
        }
        int skipW = 42;
        if (localX >= banner.right() - skipW - 4) {
            SessionTabState state = resolveActiveTabState();
            if (state != null) {
                state.setGuidedPauseDismissed(true);
            }
            return true;
        }
        if (onOpenGuidedDecisions != null) {
            onOpenGuidedDecisions.run();
            return true;
        }
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell instanceof WorkbenchShellWidget shellWidget) {
            shellWidget.openGuidedDecisionWorkbench();
            return true;
        }
        return false;
    }

    private void drawGuidedCheckpointBanner(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int height,
        int mouseX,
        int mouseY
    ) {
        Rect banner = guidedCheckpointBounds(width, height);
        if (banner.width() <= 0 || banner.height() <= 0) {
            return;
        }
        SpatialDagHost dagHost = host;
        int count = dagHost == null || dagHost.snapshot().result() == null
                ? 0
                : dagHost.snapshot().result().decisionPrompts().size();
        if (count <= 0) {
            return;
        }
        canvas.shadow(banner.x(), banner.y(), banner.width(), banner.height(), 2f, 3f, 8f, palette.dropShadow());
        OreUiPaint.popover(canvas, banner.x(), banner.y(), banner.width(), banner.height(), palette);
        canvas.strokeRect(banner.x(), banner.y(), banner.width(), banner.height(), palette.costH(), 1);
        canvas.fill(banner.x() + 6, banner.y() + (banner.height() - 6) / 2, 6, 6, palette.costH());
        int skipW = 42;
        int skipX = banner.right() - skipW - 4;
        int skipY = banner.y() + 4;
        int skipH = Math.max(14, banner.height() - 8);
        boolean skipHover = ChromeText.hit(mouseX, mouseY, skipX, skipY, skipW, skipH);
        OreUiPaint.raisedButton(canvas, skipX, skipY, skipW, skipH, palette, false, skipHover, false, false);
        Component skipComp = Component.translatable("cirrus.ui.workbench.flow.btn_skip");
        ChromeText.draw(
            canvas,
            skipComp,
            skipX + Math.max(3, (skipW - ChromeText.width(canvas, skipComp)) / 2),
            ChromeText.centeredButtonY(skipY, skipH, canvas),
            skipHover ? palette.textPrimary() : palette.textSecondary()
        );
        int reviewW = 48;
        int reviewX = skipX - reviewW - 3;
        boolean reviewHover = ChromeText
                .hit(mouseX, mouseY, banner.x(), banner.y(), reviewX + reviewW - banner.x(), banner.height());
        if (reviewX > banner.x() + 56) {
            OreUiPaint.raisedButton(canvas, reviewX, skipY, reviewW, skipH, palette, false, reviewHover, true, false);
            Component revComp = Component.translatable("cirrus.ui.workbench.flow.btn_guide");
            ChromeText.draw(
                canvas,
                revComp,
                reviewX + Math.max(3, (reviewW - ChromeText.width(canvas, revComp)) / 2),
                ChromeText.centeredButtonY(skipY, skipH, canvas),
                palette.textOnAccent()
            );
        }
        int labelRight = reviewX > banner.x() + 56 ? reviewX - 5 : skipX - 5;
        Component bannerText = Component.translatable("cirrus.ui.workbench.flow.branch_choices_count", count);
        ChromeText.drawFitted(
            canvas,
            bannerText,
            banner.x() + 16,
            ChromeText.centeredY(banner.y(), banner.height(), canvas),
            Math.max(16, labelRight - (banner.x() + 16)),
            palette.costH()
        );
    }

    Component emptyStateHint() {
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            WorkbenchUiSnapshot snapshot = dagHost.snapshot();
            if (snapshot.result() == null
                    && snapshot.lastErrorMessage() != null
                    && !snapshot.lastErrorMessage().isBlank()) {
                return Component.literal(snapshot.lastErrorMessage());
            }
            boolean showUnmet = snapshot.phase() == WorkbenchPhase.unreachable
                    || (snapshot.phase() == WorkbenchPhase.readyBudgetHit && snapshot.selectedPlan().isEmpty());
            if (showUnmet && snapshot.result() != null) {
                var unmet = snapshot.result().diagnostics().unmetResources();
                if (!unmet.isEmpty()) {
                    var first = unmet.entrySet().iterator().next();
                    return Component.literal(first.getKey().displayId() + " · " + first.getValue());
                }
            }
        }
        return CirrusLangs.Workbench.Topbar.cmdPaletteHint.get();
    }

    Component emptyStateTitle() {
        SpatialDagHost dagHost = host;
        if (dagHost == null) {
            return CirrusLangs.Workbench.Flow.bannerNoTarget.get();
        }
        WorkbenchUiSnapshot snapshot = dagHost.snapshot();
        WorkbenchPhase phase = snapshot.phase();
        if (phase == null) {
            return CirrusLangs.Workbench.Flow.bannerNoTarget.get();
        }
        return switch (phase) {
            case noGraph -> CirrusLangs.Workbench.Flow.bannerCompiling.get();
            case planning -> CirrusLangs.Workbench.Flow.bannerPlanning.get();
            case idleNoTarget -> !snapshot.targets().isEmpty()
                    ? CirrusLangs.Workbench.Flow.bannerPlanning.get()
                    : CirrusLangs.Workbench.Flow.bannerNoTarget.get();
            case conflictInfeasible -> CirrusLangs.Workbench.Flow.bannerConflict.get();
            case unreachable -> CirrusLangs.Workbench.Flow.bannerUnreachable.get();
            case readyPareto,
                    readyBudgetHit -> {
                if (snapshot.targets().isEmpty()) {
                    yield CirrusLangs.Workbench.Flow.bannerNoTarget.get();
                }
                if (snapshot.selectedPlan().isPresent()) {
                    yield CirrusLangs.Workbench.Flow.bannerSatisfiedByStock.get();
                }
                yield phase == WorkbenchPhase.readyBudgetHit
                        ? CirrusLangs.Workbench.Flow.bannerBudgetExceeded.get()
                        : CirrusLangs.Workbench.Flow.bannerUnreachable.get();
            }
            default -> CirrusLangs.Workbench.Flow.bannerNoTarget.get();
        };
    }

    private void drawSwimlanes(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        if (result.swimlanes().isEmpty()) {
            return;
        }
        int fullLeft = Math.round(result.contentMinX()) - 40;
        int fullRight = fullLeft + Math.round(result.contentWidth()) + 240;
        int clampedLeft = Math.max(fullLeft, (int) Math.floor(visX0) - 40);
        int clampedRight = Math.min(fullRight, (int) Math.ceil(visX1) + 40);
        int bandWidth = clampedRight - clampedLeft;
        if (bandWidth <= 0) {
            return;
        }
        int index = 0;
        for (SwimlaneBand band : result.swimlanes()) {
            int y = Math.round(band.y());
            int height = Math.round(band.height());
            if (y + height < visY0 || y > visY1) {
                index++;
                continue;
            }
            canvas.fill(
                clampedLeft,
                y,
                bandWidth,
                height,
                StepNodeCardRenderer
                        .withAlpha((index % 2 == 0) ? palette.cardSurface() : palette.recessedSurface(), 0.22f)
            );
            canvas.fill(clampedLeft, y, bandWidth, 1, StepNodeCardRenderer.withAlpha(palette.hairlineBorder(), 0.55f));
            if (fullLeft + 160 >= visX0 && fullLeft <= visX1) {
                String title = Component.translatable(band.titleKey()).getString();
                canvas.drawString(
                    Component.literal(StepNodeCardRenderer.ellipsize(canvas.font(), title, 150)),
                    fullLeft + 6,
                    y + 6,
                    palette.textSecondary()
                );
                if (lodBlend.detail() > 0.02f && band.totalP() > 0.05) {
                    String stats = CirrusLangs.Workbench.Flow.timeWait
                            .get(WorkbenchFormatters.formatSeconds(band.totalP())).getString();
                    canvas.drawString(
                        stats,
                        fullLeft + 6,
                        y + 17,
                        StepNodeCardRenderer.withAlpha(palette.textMuted(), lodBlend.detail())
                    );
                }
            }
            index++;
        }
    }

    private record IndexedRenderedEdge(
        DagEdgeRoute route,
        DagEdgeRenderer.@Nullable PrecomputedPolyline precomputed,
        float[] points,
        DagEdgeRenderer.EdgeState state
    ) {}

    private void drawEdges(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        Set<String> moved,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        DagSpatialIndex index = activeSpatialIndex(result);
        boolean searchActive = !searchHighlightStepIds.isEmpty();
        String focusId = activeTraceFocusId();
        String focusLoopParent = cycleParentOf(focusId);
        DagEdgeRoute highlightedEdge = activeHighlightedEdge();
        boolean hoverInternalEdge = highlightedEdge != null && highlightedEdge.kind().isCycleInternal();
        boolean tracingActive = !searchActive && (focusId != null || highlightedEdge != null);
        DagSelectionMath.TraceSets trace = traceSets(result);
        Map<DagEdgeRoute, Float> channelRatios = edgeStyle == DagEdgeStyle.orthogonal ? cachedChannelRatios : Map.of();
        boolean curved = edgeStyle == DagEdgeStyle.curved;
        boolean hasMoved = !moved.isEmpty();
        float cullMargin = 32.0f;
        List<IndexedRenderedEdge> bgAuxEdges = new ArrayList<>();
        List<IndexedRenderedEdge> bgPrimaryEdges = new ArrayList<>();
        List<IndexedRenderedEdge> fgEdges = new ArrayList<>();
        List<DagEdgeRenderer.RenderedEdgeEntry> allRendered = new ArrayList<>();
        Map<DagEdgeRoute, DagEdgeRenderer.EdgeState> stateByRoute = (edgeStyle == DagEdgeStyle.orthogonal && !hasMoved)
                ? new IdentityHashMap<>()
                : null;
        int edgeCount = index.edgeCount();
        for (int ei = 0; ei < edgeCount; ei++) {
            DagEdgeRoute edge = index.edgeAtIndex(ei);
            DagEdgeRenderer.PrecomputedPolyline poly = index.polylineAtIndex(ei);
            DagEdgeRoute route = edge;
            boolean edgeMoved = false;
            float translatedDx = 0.0f;
            float translatedDy = 0.0f;
            boolean translatePrecomputed = false;
            if (hasMoved) {
                FloatPos delta = visualDragDelta(edge.fromStepId());
                if (delta == null) {
                    delta = visualDragDelta(edge.toStepId());
                }
                if (delta != null) {
                    route = DagEdgeRenderer.shifted(edge, moved, (float) delta.x, (float) delta.y, layoutMode);
                    edgeMoved = true;
                } else if (edge.kind().isCycleInternal()) {
                    int slash = edge.fromStepId().indexOf('/');
                    String loopPrefix = slash > 0 ? edge.fromStepId().substring(0, slash) : null;
                    if (loopPrefix == null) {
                        int toSlash = edge.toStepId().indexOf('/');
                        loopPrefix = toSlash > 0 ? edge.toStepId().substring(0, toSlash) : null;
                    }
                    if (loopPrefix != null) {
                        FloatPos parentDelta = visualDragDelta(loopPrefix);
                        if (parentDelta != null) {
                            translatedDx = (float) parentDelta.x;
                            translatedDy = (float) parentDelta.y;
                            route = new DagEdgeRoute(
                                edge.fromStepId(),
                                edge.toStepId(),
                                edge.kind(),
                                edge.resource(),
                                edge.amountFlow(),
                                edge.sourceTotalProduced(),
                                edge.x0() + translatedDx,
                                edge.y0() + translatedDy,
                                edge.cx0() + translatedDx,
                                edge.cy0() + translatedDy,
                                edge.cx1() + translatedDx,
                                edge.cy1() + translatedDy,
                                edge.x1() + translatedDx,
                                edge.y1() + translatedDy,
                                edge.criticalPath(),
                                edge.diffStatus()
                            );
                            edgeMoved = true;
                            translatePrecomputed = true;
                        }
                    }
                }
            }
            float[] pts;
            DagEdgeRenderer.PrecomputedPolyline activePoly;
            if (!edgeMoved) {
                if (!poly.intersects(visX0, visY0, visX1, visY1, cullMargin)) {
                    continue;
                }
                activePoly = poly;
                pts = poly.pts;
            } else if (translatePrecomputed) {
                float[] shiftedPts = new float[poly.pts.length];
                for (int pi = 0; pi < poly.pts.length; pi += 2) {
                    shiftedPts[pi] = poly.pts[pi] + translatedDx;
                    shiftedPts[pi + 1] = poly.pts[pi + 1] + translatedDy;
                }
                pts = shiftedPts;
                activePoly = null;
            } else {
                if (!edgeIntersectsViewport(route, curved, visX0, visY0, visX1, visY1, cullMargin)) {
                    continue;
                }
                float ratio = channelRatios.getOrDefault(edge, 0.5f);
                pts = resolveFallbackPoints(route, edgeStyle, layoutMode, ratio);
                activePoly = null;
            }
            boolean hovered = highlightedEdge != null && sameEdge(highlightedEdge, edge);
            boolean upstream;
            boolean downstream;
            boolean insideFocusedLoop = false;
            if (edge.kind().isCycleInternal()) {
                if (focusLoopParent != null && focusId != null) {
                    // Focusing an inner step inside a strongly connected cycle: highlight ONLY its direct
                    // incoming/outgoing wires and dim all other internal wires so connections are readable!
                    upstream = tracingActive && edge.toStepId().equals(focusId);
                    downstream = tracingActive && edge.fromStepId().equals(focusId);
                } else if (hoverInternalEdge) {
                    // Hovering an internal cycle wire: highlight ONLY that wire and dim all other internal wires.
                    upstream = false;
                    downstream = false;
                } else {
                    String edgeLoopParent = cycleParentOf(edge.fromStepId());
                    if (edgeLoopParent == null) {
                        edgeLoopParent = cycleParentOf(edge.toStepId());
                    }
                    upstream = tracingActive && edgeLoopParent != null && trace.upstream().contains(edgeLoopParent);
                    downstream = tracingActive && edgeLoopParent != null && trace.downstream().contains(edgeLoopParent);
                    insideFocusedLoop = focusId != null && focusId.equals(edgeLoopParent);
                }
            } else {
                String outerFocus = focusLoopParent != null ? focusLoopParent : focusId;
                upstream = isUpstreamTracedEdge(tracingActive, trace, outerFocus, edge);
                downstream = isDownstreamTracedEdge(tracingActive, trace, outerFocus, edge);
            }
            boolean highlighted = hovered || upstream || downstream || insideFocusedLoop;
            boolean dimmed = (tracingActive && !highlighted) || (searchActive && !hovered);
            boolean critical = edge.criticalPath()
                    || (criticalStepIds.contains(edge.fromStepId()) && criticalStepIds.contains(edge.toStepId()));
            DagEdgeRenderer.EdgeState state = new DagEdgeRenderer.EdgeState(hovered, upstream, downstream, critical, dimmed);
            if (stateByRoute != null) {
                stateByRoute.put(edge, state);
            }
            IndexedRenderedEdge item = new IndexedRenderedEdge(route, activePoly, pts, state);
            allRendered.add(new DagEdgeRenderer.RenderedEdgeEntry(route, pts, state));
            if (highlighted) {
                fgEdges.add(item);
            } else if (route.kind() == DagEdgeRoute.EdgeKind.machine || route.kind() == DagEdgeRoute.EdgeKind.catalyst) {
                bgAuxEdges.add(item);
            } else {
                bgPrimaryEdges.add(item);
            }
        }
        // Layered Z-order: aux dashed conduits -> primary material conduits -> solder junctions ->
        // highlighted/traced conduits on top -> collision-free flow pills last so wires never cut text.
        drawIndexedEdgeList(canvas, bgAuxEdges, palette, lodBlend, visX0, visY0, visX1, visY1);
        drawIndexedEdgeList(canvas, bgPrimaryEdges, palette, lodBlend, visX0, visY0, visX1, visY1);
        if (edgeStyle == DagEdgeStyle.orthogonal && allRendered.size() >= 2) {
            if (!hasMoved) {
                DagEdgeRenderer.drawPrecomputedTrunkJunctions(
                    canvas,
                    index.trunkJunctions(),
                    stateByRoute,
                    palette,
                    lodBlend.detail(),
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            } else {
                DagEdgeRenderer.drawSharedTrunkJunctions(canvas, allRendered, palette, lodBlend.target(), edgeStyle, layoutMode);
            }
        }
        drawIndexedEdgeList(canvas, fgEdges, palette, lodBlend, visX0, visY0, visX1, visY1);
        if (lodBlend.detail() > 0.02f && !allRendered.isEmpty()) {
            collectVisibleNodes(result, visX0, visY0, visX1, visY1, 8.0f, 8.0f, reusableVisibleNodes);
            DagEdgeRenderer.drawDeferredFlowPills(
                canvas,
                allRendered,
                palette,
                resolver,
                lodBlend.detail(),
                layoutMode,
                viewport.zoom(),
                reusableVisibleNodes
            );
        }
    }

    private void drawIndexedEdgeList(
        SceneCanvas canvas,
        List<IndexedRenderedEdge> list,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        for (int i = 0; i < list.size(); i++) {
            IndexedRenderedEdge item = list.get(i);
            if (item.precomputed() != null) {
                DagEdgeRenderer.drawPrecomputedEdge(
                    canvas,
                    item.route(),
                    item.precomputed(),
                    palette,
                    lodBlend,
                    item.state(),
                    frameTimeMs,
                    reducedMotion,
                    layoutMode,
                    false,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            } else {
                DagEdgeRenderer.drawEdgeWithPoints(
                    canvas,
                    item.route(),
                    item.points(),
                    palette,
                    lodBlend,
                    item.state(),
                    frameTimeMs,
                    reducedMotion,
                    layoutMode,
                    false,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
        }
    }

    private static void collectVisibleNodes(
        PlanDagLayoutResult result,
        float visX0,
        float visY0,
        float visX1,
        float visY1,
        float margin,
        float bottomExtra,
        List<DagNodeBox> out
    ) {
        out.clear();
        List<DagNodeBox> nodes = result.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            DagNodeBox node = nodes.get(i);
            if (nodeIntersectsViewport(node, visX0, visY0, visX1, visY1, margin, bottomExtra)) {
                out.add(node);
            }
        }
    }

    private static float[] resolveFallbackPoints(
        DagEdgeRoute route,
        DagEdgeStyle style,
        DagLayoutMode mode,
        float ratio
    ) {
        if (style == DagEdgeStyle.curved) {
            int segments = 18;
            float[] pts = new float[(segments + 1) * 2];
            for (int i = 0; i <= segments; i++) {
                double t = i / (double) segments;
                pts[i * 2] = (float) DagHitTester.bezier(route.x0(), route.cx0(), route.cx1(), route.x1(), t);
                pts[i * 2 + 1] = (float) DagHitTester.bezier(route.y0(), route.cy0(), route.cy1(), route.y1(), t);
            }
            return pts;
        }
        if (style == DagEdgeStyle.straight) {
            return DagHitTester.straightPoints(route, mode, 0.0f, 0.0f);
        }
        return DagHitTester.orthogonalPoints(route, ratio, mode, 0.0f, 0.0f);
    }

    private static boolean edgeIntersectsViewport(
        DagEdgeRoute route,
        boolean curved,
        float visX0,
        float visY0,
        float visX1,
        float visY1,
        float margin
    ) {
        float minX = Math.min(route.x0(), route.x1());
        float maxX = Math.max(route.x0(), route.x1());
        float minY = Math.min(route.y0(), route.y1());
        float maxY = Math.max(route.y0(), route.y1());
        if (curved) {
            minX = Math.min(minX, Math.min(route.cx0(), route.cx1()));
            maxX = Math.max(maxX, Math.max(route.cx0(), route.cx1()));
            minY = Math.min(minY, Math.min(route.cy0(), route.cy1()));
            maxY = Math.max(maxY, Math.max(route.cy0(), route.cy1()));
        } else if (route.kind() == DagEdgeRoute.EdgeKind.loopBack) {
            maxY = Math.max(maxY + 24.0f, Math.max(route.cy0(), route.cy1()) + 12.0f);
        }
        return maxX + margin >= visX0
                && minX - margin <= visX1
                && maxY + margin >= visY0
                && minY - margin <= visY1;
    }

    private static boolean nodeIntersectsViewport(
        DagNodeBox box,
        float visX0,
        float visY0,
        float visX1,
        float visY1,
        float margin,
        float bottomExtra
    ) {
        return box.maxX() + margin >= visX0
                && box.x() - margin <= visX1
                && box.maxY() + bottomExtra >= visY0
                && box.y() - margin <= visY1;
    }

    private @Nullable FloatPos visualDragDelta(String stepId) {
        FloatPos total = previewOffsets.get(stepId);
        if (total == null) {
            return null;
        }
        FloatPos base = drag.originalOffsets().get(stepId);
        if (base == null) {
            return total;
        }
        return new FloatPos(total.x - base.x, total.y - base.y);
    }

    private static boolean sameEdge(DagEdgeRoute left, DagEdgeRoute right) {
        return left.fromStepId().equals(right.fromStepId())
                && left.toStepId().equals(right.toStepId())
                && left.kind() == right.kind()
                && Objects.equals(left.resource(), right.resource());
    }

    private void drawExpandedLoopContainers(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        float visX0,
        float visY0,
        float visX1,
        float visY1,
        float hoverWorldX,
        float hoverWorldY
    ) {
        boolean searchActive = !searchHighlightStepIds.isEmpty();
        String focusId = activeTraceFocusId();
        String highlightedStepId = effectiveHoveredStepIdForHighlight();
        DagEdgeRoute highlightedEdge = activeHighlightedEdge();
        boolean tracingActive = !searchActive && (focusId != null || highlightedEdge != null);
        DagSelectionMath.TraceSets trace = traceSets(result);
        float margin = 12.0f;
        cardRenderBatch.clear();
        StepNodeCardRenderer.withBatch(cardRenderBatch, () -> {
            for (DagNodeBox node : result.nodes()) {
                if (!node.expandedLoop()) {
                    continue;
                }
                FloatPos delta = visualDragDelta(node.stepId());
                DagNodeBox box = delta == null ? node : shifted(node, delta);
                if (!nodeIntersectsViewport(box, visX0, visY0, visX1, visY1, margin, margin)) {
                    continue;
                }
                StepNodeCardRenderer.StepVisuals data = visuals
                        .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
                boolean innerFocused = (focusId != null && focusId.startsWith(node.stepId() + "/"))
                        || (highlightedEdge != null
                                && highlightedEdge.kind().isCycleInternal()
                                && (node.stepId().equals(cycleParentOf(highlightedEdge.fromStepId()))
                                        || node.stepId().equals(cycleParentOf(highlightedEdge.toStepId()))));
                boolean hovered = Objects.equals(highlightedStepId, node.stepId())
                        || Objects.equals(focusId, node.stepId())
                        || innerFocused;
                boolean selected = selectedStepIds.contains(node.stepId());
                boolean searchMatched = searchActive && searchHighlightStepIds.contains(node.stepId());
                boolean traced = tracingActive
                        && (trace.upstream().contains(node.stepId())
                                || trace.downstream().contains(node.stepId())
                                || innerFocused);
                boolean previewed = previewStepIds != null && previewStepIds.contains(node.stepId());
                boolean dimmed = (tracingActive && !hovered && !selected && !traced && !previewed)
                        || (searchActive && !searchMatched && !hovered && !selected);
                boolean expandHovered = !Float.isNaN(hoverWorldX)
                        && StepNodeCardRenderer.expandButton(box).contains(hoverWorldX, hoverWorldY);
                boolean focusHovered = !Float.isNaN(hoverWorldX)
                        && StepNodeCardRenderer.focusLoopButton(box).contains(hoverWorldX, hoverWorldY);
                StepNodeCardRenderer.CardState state = new StepNodeCardRenderer.CardState(
                    hovered,
                    selected,
                    dimmed,
                    tracingActive && trace.upstream().contains(node.stepId()),
                    tracingActive && trace.downstream().contains(node.stepId()),
                    expandHovered,
                    focusHovered
                );
                StepNodeCardRenderer.drawExpandedCycleContainer(canvas, box, state, data, resolver, palette, lodBlend, 1.0f);
            }
        });
        cardRenderBatch.flush(canvas);
    }

    private void drawNodes(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        float visX0,
        float visY0,
        float visX1,
        float visY1,
        float hoverWorldX,
        float hoverWorldY
    ) {
        boolean searchActive = !searchHighlightStepIds.isEmpty();
        String focusId = activeTraceFocusId();
        String highlightedStepId = effectiveHoveredStepIdForHighlight();
        DagEdgeRoute highlightedEdge = activeHighlightedEdge();
        boolean tracingActive = !searchActive && (focusId != null || highlightedEdge != null);
        DagSelectionMath.TraceSets trace = traceSets(result);
        WorkbenchThemeMode activeTheme = resolvedThemeMode();
        float margin = 6.0f;
        float bottomExtra = 6.0f;
        List<DagNodeBox> nodes = result.nodes();
        List<DagNodeBox> visibleCards = reusableVisibleNodes;
        visibleCards.clear();
        List<DagNodeBox> removedOverlays = null;
        for (int i = 0; i < nodes.size(); i++) {
            DagNodeBox node = nodes.get(i);
            FloatPos delta = previewOffsets.isEmpty() ? null : visualDragDelta(node.stepId());
            DagNodeBox box = delta == null ? node : shifted(node, delta);
            if (nodeIntersectsViewport(box, visX0, visY0, visX1, visY1, margin, bottomExtra)) {
                visibleCards.add(box);
                if (box.diffStatus() == DagNodeBox.DiffStatus.removed) {
                    if (removedOverlays == null) {
                        removedOverlays = new ArrayList<>(4);
                    }
                    removedOverlays.add(box);
                }
            }
        }
        boolean overlapDetected = (!lastAppliedOffsets.isEmpty() || !previewOffsets.isEmpty())
                && hasOverlappingVisibleCards(visibleCards);

        cardRenderBatch.clear();
        StepNodeCardRenderer.withBatch(cardRenderBatch, () -> {
            for (int i = 0; i < visibleCards.size(); i++) {
                DagNodeBox box = visibleCards.get(i);
                StepNodeCardRenderer.StepVisuals data = visuals
                        .getOrDefault(box.stepId(), StepNodeCardRenderer.StepVisuals.empty());
                boolean hovered = Objects.equals(highlightedStepId, box.stepId())
                        || Objects.equals(focusId, box.stepId());
                boolean selected = selectedStepIds.contains(box.stepId());
                boolean searchMatched = searchActive && searchHighlightStepIds.contains(box.stepId());
                boolean traced = tracingActive
                        && (trace.upstream().contains(box.stepId())
                                || trace.downstream().contains(box.stepId())
                                || (highlightedEdge != null
                                        && (highlightedEdge.fromStepId().equals(box.stepId())
                                                || highlightedEdge.toStepId().equals(box.stepId()))));
                boolean previewed = previewStepIds != null && previewStepIds.contains(box.stepId());
                boolean dimmed = (tracingActive && !hovered && !selected && !traced && !previewed)
                        || (searchActive && !searchMatched && !hovered && !selected);
                boolean expandHovered = !Float.isNaN(hoverWorldX)
                        && box.step() instanceof CycleLoopStep
                        && StepNodeCardRenderer.expandButton(box).contains(hoverWorldX, hoverWorldY);
                boolean focusHovered = !Float.isNaN(hoverWorldX)
                        && box.expandedLoop()
                        && StepNodeCardRenderer.focusLoopButton(box).contains(hoverWorldX, hoverWorldY);
                StepNodeCardRenderer.CardState state = new StepNodeCardRenderer.CardState(
                    hovered,
                    selected,
                    dimmed,
                    tracingActive && trace.upstream().contains(box.stepId()),
                    tracingActive && trace.downstream().contains(box.stepId()),
                    expandHovered,
                    focusHovered
                );
                StepNodeCardRenderer.CardScrollOffsets scrollOffsets = resolveCardScrollOffsets(box.stepId());
                if (!box.expandedLoop()) {
                    StepNodeCardRenderer.drawWithoutHotspots(
                        canvas,
                        box,
                        lodBlend,
                        state,
                        data,
                        resolver,
                        palette,
                        activeTheme,
                        1.0f,
                        scrollOffsets
                    );
                }
                if (searchMatched) {
                    canvas.strokeRect(
                        Math.round(box.x()) - 2,
                        Math.round(box.y()) - 2,
                        Math.round(box.width()) + 4,
                        Math.round(box.height()) + 4,
                        palette.focusRing(),
                        2
                    );
                }
                if (Objects.equals(dropHighlightStepId, box.stepId())) {
                    canvas.strokeRect(
                        Math.round(box.x()) - 2,
                        Math.round(box.y()) - 2,
                        Math.round(box.width()) + 4,
                        Math.round(box.height()) + 4,
                        palette.costS(),
                        2
                    );
                }
                if (overlapDetected && !box.expandedLoop()) {
                    cardRenderBatch.flush(canvas);
                }
                if (box.expandedLoop()) {
                    String focusLoopParent = cycleParentOf(focusId);
                    boolean focusingInnerOfThisLoop = focusId != null && box.stepId().equals(focusLoopParent);
                    boolean hoveringInternalEdgeOfThisLoop = highlightedEdge != null
                            && highlightedEdge.kind().isCycleInternal()
                            && (box.stepId().equals(cycleParentOf(highlightedEdge.fromStepId()))
                                    || box.stepId().equals(cycleParentOf(highlightedEdge.toStepId())));
                    boolean outerDimmed = tracingActive
                            && !Objects.equals(highlightedStepId, box.stepId())
                            && !Objects.equals(focusId, box.stepId())
                            && !selectedStepIds.contains(box.stepId())
                            && !trace.upstream().contains(box.stepId())
                            && !trace.downstream().contains(box.stepId())
                            && !focusingInnerOfThisLoop
                            && !hoveringInternalEdgeOfThisLoop;
                    List<DagNodeBox> innerNodes = box.innerLoopNodes();
                    for (int innerIdx = 0; innerIdx < innerNodes.size(); innerIdx++) {
                        DagNodeBox innerBox = innerNodes.get(innerIdx);
                        if (!nodeIntersectsViewport(innerBox, visX0, visY0, visX1, visY1, margin, bottomExtra)) {
                            continue;
                        }
                        boolean innerHovered = Objects.equals(highlightedStepId, innerBox.stepId())
                                || Objects.equals(focusId, innerBox.stepId());
                        boolean innerSelected = selectedStepIds.contains(innerBox.stepId());
                        boolean innerUpstream = false;
                        boolean innerDownstream = false;
                        boolean innerDimmed;
                        if (focusingInnerOfThisLoop) {
                            innerUpstream = trace.upstream().contains(innerBox.stepId());
                            innerDownstream = trace.downstream().contains(innerBox.stepId());
                            innerDimmed = !innerHovered && !innerSelected && !innerUpstream && !innerDownstream;
                        } else if (hoveringInternalEdgeOfThisLoop && highlightedEdge != null) {
                            innerUpstream = highlightedEdge.fromStepId().equals(innerBox.stepId());
                            innerDownstream = highlightedEdge.toStepId().equals(innerBox.stepId());
                            innerDimmed = !innerHovered && !innerSelected && !innerUpstream && !innerDownstream;
                        } else {
                            innerDimmed = outerDimmed && !innerHovered && !innerSelected;
                        }
                        long batchesPerIter = innerBox.step() instanceof CraftStep cs ? Math.max(1L, cs.batches()) : 1L;
                        if (data.cycleAnalysis() != null && innerIdx < data.cycleAnalysis().steps().size()) {
                            batchesPerIter = data.cycleAnalysis().steps().get(innerIdx).batchesPerIter();
                        }
                        StepNodeCardRenderer.CardState innerState = new StepNodeCardRenderer.CardState(
                            innerHovered,
                            innerSelected,
                            innerDimmed,
                            innerUpstream,
                            innerDownstream
                        ).withCycleStep(innerIdx, batchesPerIter);
                        StepNodeCardRenderer.CardScrollOffsets innerScroll = resolveCardScrollOffsets(innerBox.stepId());
                        StepNodeCardRenderer.drawWithoutHotspots(
                            canvas,
                            innerBox,
                            lodBlend,
                            innerState,
                            visuals.getOrDefault(innerBox.stepId(), StepNodeCardRenderer.StepVisuals.empty()),
                            resolver,
                            palette,
                            activeTheme,
                            0.96f,
                            innerScroll
                        );
                    }
                }
            }
        });
        cardRenderBatch.flush(canvas);
        if (removedOverlays != null) {
            int removedColor = StepNodeCardRenderer.withAlpha(palette.diffRemoved(), 0.5f);
            for (int i = 0; i < removedOverlays.size(); i++) {
                DagNodeBox box = removedOverlays.get(i);
                canvas.fill(
                    Math.round(box.x()),
                    Math.round(box.y()),
                    Math.round(box.width()),
                    Math.round(box.height()),
                    removedColor
                );
            }
        }
    }

    private static boolean hasOverlappingVisibleCards(List<DagNodeBox> boxes) {
        int n = boxes.size();
        for (int i = 0; i < n; i++) {
            DagNodeBox a = boxes.get(i);
            if (a.expandedLoop()) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                DagNodeBox b = boxes.get(j);
                if (b.expandedLoop()) {
                    continue;
                }
                if (a.x() < b.maxX() && a.maxX() > b.x() && a.y() < b.maxY() && a.maxY() > b.y()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static DagNodeBox shifted(DagNodeBox node, FloatPos offset) {
        List<DagNodeBox> inner = new ArrayList<>();
        for (DagNodeBox child : node.innerLoopNodes()) {
            inner.add(shifted(child, offset));
        }
        return new DagNodeBox(
            node.stepId(),
            node.step(),
            node.layer(),
            node.laneIndex(),
            node.swimlaneId(),
            node.x() + (float) offset.x,
            node.y() + (float) offset.y,
            node.width(),
            node.height(),
            node.expandedLoop(),
            inner,
            node.diffStatus()
        );
    }

    private void drawPreviews(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        if (previewStepIds == null || previewKindValue == null || previewStepIds.isEmpty()) {
            return;
        }
        for (DagNodeBox node : result.nodes()) {
            FloatPos delta = visualDragDelta(node.stepId());
            DagNodeBox box = delta == null ? node : shifted(node, delta);
            if (previewStepIds.contains(node.stepId())
                    && nodeIntersectsViewport(box, visX0, visY0, visX1, visY1, 10.0f, 10.0f)) {
                drawPreviewOutline(canvas, box, previewKindValue, palette);
            }
            if (node.expandedLoop()) {
                for (DagNodeBox inner : node.innerLoopNodes()) {
                    if (!previewStepIds.contains(inner.stepId())) {
                        continue;
                    }
                    DagNodeBox innerBox = delta == null ? inner : shifted(inner, delta);
                    if (nodeIntersectsViewport(innerBox, visX0, visY0, visX1, visY1, 10.0f, 10.0f)) {
                        drawPreviewOutline(canvas, innerBox, previewKindValue, palette);
                    }
                }
            }
        }
    }

    private static void drawPreviewOutline(
        SceneCanvas canvas,
        DagNodeBox box,
        PreviewKind kind,
        CirrusPalette palette
    ) {
        int x = Math.round(box.x()) - 2;
        int y = Math.round(box.y()) - 2;
        int width = Math.round(box.width()) + 4;
        int height = Math.round(box.height()) + 4;
        if (width <= 0 || height <= 0) {
            return;
        }
        switch (kind) {
            case banRecipe -> strokeDashedRect(canvas, x, y, width, height, palette.ruleHardBan());
            case ownMachine -> {
                canvas.strokeRect(x, y, width, height, palette.costS(), 2);
                int midY = y + height / 2;
                canvas.line(x + 3, midY, x + width - 3, midY, 1.5f, palette.costS());
            }
            case buildMachine -> {
                int halo = StepNodeCardRenderer.withAlpha(palette.ruleHardPin(), 0.22f);
                canvas.strokeRect(x - 4, y - 4, width + 8, height + 8, halo, 3);
                canvas.strokeRect(x, y, width, height, palette.ruleHardPin(), 2);
            }
            case pickVariant, treatFree -> strokeDashedRect(canvas, x, y, width, height, palette.advisoryDiscouraged());
        }
    }

    private static void strokeDashedRect(SceneCanvas canvas, int x, int y, int width, int height, int color) {
        int dash = 4;
        int gap = 3;
        for (int cursor = 0; cursor < width; cursor += dash + gap) {
            int length = Math.min(dash, width - cursor);
            canvas.fill(x + cursor, y, length, 1, color);
            canvas.fill(x + cursor, y + height - 1, length, 1, color);
        }
        for (int cursor = 0; cursor < height; cursor += dash + gap) {
            int length = Math.min(dash, height - cursor);
            canvas.fill(x, y + cursor, 1, length, color);
            canvas.fill(x + width - 1, y + cursor, 1, length, color);
        }
    }

    private static void drawDashed(SceneCanvas canvas, DagSelectionMath.GuideLine guide, CirrusPalette palette) {
        int lineColor = StepNodeCardRenderer.withAlpha(palette.focusRing(), 0.67f);
        double start = guide.start() - 12.0f;
        double end = guide.end() + 12.0f;
        for (double cursor = start; cursor < end; cursor += guideDash * 2.0f) {
            float segmentEnd = (float) Math.min(end, cursor + guideDash);
            if (guide.vertical()) {
                canvas.line(guide.position(), (float) cursor, guide.position(), segmentEnd, guideLineWidth, lineColor);
            } else {
                canvas.line((float) cursor, guide.position(), segmentEnd, guide.position(), guideLineWidth, lineColor);
            }
        }
    }

    private void drawBeacons(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        if (inlineBeacons.isEmpty()) {
            return;
        }
        double alpha = WorkbenchPaint.pulseAlpha(frameTimeMs, reducedMotion);
        int color = StepNodeCardRenderer.withAlpha(palette.advisoryDiscouraged(), (float) alpha);
        for (DagNodeBox node : result.nodes()) {
            if (!inlineBeacons.containsKey(node.stepId())) {
                continue;
            }
            if (!nodeIntersectsViewport(node, visX0, visY0, visX1, visY1, 12.0f, 12.0f)) {
                continue;
            }
            DagHitTester.RectF bounds = beaconBounds(node);
            canvas.circle(bounds.centerX(), bounds.centerY(), 4.0f, color);
            canvas.circle(bounds.centerX(), bounds.centerY(), 1.6f, palette.textOnDark());
        }
    }

    private void drawMarquee(SceneCanvas canvas, CirrusPalette palette) {
        if (drag.mode() != DagDragState.Mode.marquee || !drag.dragging()) {
            return;
        }
        DagHitTester.RectF rect = drag.marqueeScreenRect();
        canvas.fill(
            Math.round(rect.x()),
            Math.round(rect.y()),
            Math.round(rect.width()),
            Math.round(rect.height()),
            StepNodeCardRenderer.withAlpha(palette.focusRing(), 0.14f)
        );
        canvas.strokeRect(
            Math.round(rect.x()),
            Math.round(rect.y()),
            Math.round(rect.width()),
            Math.round(rect.height()),
            palette.focusRing(),
            1
        );
    }

    public Rect capsuleBounds() {
        return capsuleLayout(safeMinecraftFont(), width(), height()).box();
    }

    public Rect capsuleBounds(int canvasWidth, int canvasHeight) {
        return capsuleLayout(safeMinecraftFont(), canvasWidth, canvasHeight).box();
    }

    private void drawCapsule(SceneCanvas canvas, CirrusPalette palette, int width, int height, int mouseX, int mouseY) {
        CapsuleLayout capsule = capsuleLayout(ChromeText.font(canvas), width, height);
        Rect box = capsule.box();
        if (capsule.chips().isEmpty() || box.width() <= 0 || box.height() <= 0) {
            return;
        }
        OreUiPaint.popover(canvas, box.x(), box.y(), box.width(), box.height(), palette);
        for (int dividerX : capsule.dividers()) {
            canvas.fill(dividerX, box.y() + 4, 1, Math.max(1, box.height() - 8), OreUiPaint.cardDivider(palette));
        }
        for (CapsuleChip chip : capsule.chips()) {
            int chipX = Math.round(chip.bounds().x());
            int chipY = Math.round(chip.bounds().y());
            int chipWidth = Math.round(chip.bounds().width());
            int chipHeight = Math.round(chip.bounds().height());
            boolean hovered = mouseX >= chipX
                    && mouseX < chipX + chipWidth
                    && mouseY >= chipY
                    && mouseY < chipY + chipHeight;
            boolean activeChip = chip.active()
                    || (chip.action() == CapsuleAction.viewMenu && viewSettingsPopover != null);
            if (activeChip) {
                canvas.fill(chipX, chipY, chipWidth, chipHeight, palette.cardSurfaceSelected());
                canvas.strokeRect(chipX, chipY, chipWidth, chipHeight, palette.focusRing(), 1);
            } else if (hovered && chip.action().interactive()) {
                canvas.fill(chipX, chipY, chipWidth, chipHeight, palette.cardSurfaceHover());
                canvas.strokeRect(chipX, chipY, chipWidth, chipHeight, OreUiPaint.cardDivider(palette), 1);
            }
            int innerPad = Math.min(capsule.chipPad(), Math.max(1, chipWidth / 6));
            int caretReserve = chip.action() == CapsuleAction.viewMenu && chipWidth >= 28 ? 10 : 0;
            int avail = Math.max(0, chipWidth - innerPad * 2 - caretReserve);
            Component fitted = ChromeText.fit(canvas, chip.label(), avail);
            int contentW = ChromeText.width(canvas, fitted) + caretReserve;
            int textX = chipX + Math.max(innerPad, (chipWidth - contentW) / 2);
            int textInk = activeChip
                    ? palette.textPrimary()
                    : hovered ? palette.textPrimary() : palette.textSecondary();
            ChromeText.draw(canvas, fitted, textX, ChromeText.centeredY(chipY, chipHeight, canvas), textInk);
            if (caretReserve > 0) {
                ChromeButtons.caretDown(
                    canvas,
                    textX + ChromeText.width(canvas, fitted) + 3,
                    chipY + Math.max(2, (chipHeight - 4) / 2),
                    activeChip ? palette.focusRing() : textInk
                );
            }
        }
    }

    /**
     * Co-Pilot rehearsal kinds rendered as outline-only overlays on the canvas.
     */
    public enum PreviewKind {
        banRecipe, ownMachine, buildMachine, pickVariant, treatFree
    }

    public enum CapsuleAction {
        viewDag(true),
        viewLedger(true),
        viewChecklist(true),
        layoutLr(true),
        layoutTb(true),
        layoutRl(true),
        layoutBt(
            true
        ),
        layoutSwimlane(true),
        edgeOrthogonal(
            true
        ),
        edgeStraight(true),
        edgeCurved(true),
        fit(true),
        zoomReadout(false),
        autoLayout(true),
        viewMenu(true);

        private final boolean interactive;

        CapsuleAction(boolean interactive) {
            this.interactive = interactive;
        }

        public boolean interactive() {
            return interactive;
        }
    }

    public record CapsuleChip(DagHitTester.RectF bounds, CapsuleAction action, Component label, boolean active) {}

    private record CapsuleSpec(CapsuleAction action, Component label, boolean active, int group) {}

    private record CapsuleLayout(Rect box, List<CapsuleChip> chips, List<Integer> dividers, int chipPad) {}

    private void autoFitNewPlan(PlanDagLayoutResult result, int canvasWidth, int canvasHeight) {
        if (result.isEmpty()) {
            autoFittedPlanId = null;
            return;
        }
        boolean layoutChanged = lastFittedLayoutMode != null && lastFittedLayoutMode != layoutMode;
        if (cameraInitializedForTab && !layoutChanged) {
            return;
        }
        SpatialDagHost dagHost = host;
        String planId = dagHost == null ? "static" : dagHost.snapshot().selectedPlanId();
        if (planId == null || planId.isBlank()) {
            planId = "plan-" + result.nodes().size();
        }
        String fitKey = planId + "|" + layoutMode.name() + "|" + (width() / 8) + "x" + (height() / 8);
        if (fitKey.equals(autoFittedPlanId) && !layoutChanged) {
            return;
        }
        autoFittedPlanId = fitKey;
        lastFittedLayoutMode = layoutMode;
        boolean vertical = layoutMode.isVertical();
        int topReserve = embeddedInStageHeader ? 12 : capsuleHeight + capsuleInset + 10;
        int leftReserve = vertical
                ? (locatorUserVisible
                        ? DagLocatorRulerWidget.verticalWidth + 18
                        : DagLocatorRulerWidget.collapsedVerticalWidth + 14)
                : 0;
        int rightReserve = vertical && minimap.visible() ? minimap.width() + 18 : 0;
        int bottomReserve = vertical
                ? 12
                : (locatorUserVisible
                        ? DagLocatorRulerWidget.horizontalHeight + 16
                        : DagLocatorRulerWidget.collapsedHorizontalHeight + 14);
        int usableWidth = Math.max(60, canvasWidth - leftReserve - rightReserve);
        int usableHeight = Math.max(40, canvasHeight - topReserve - bottomReserve);
        viewport.fit(
            result.contentMinX(),
            result.contentMinY(),
            result.contentMaxX(),
            result.contentMaxY(),
            usableWidth,
            usableHeight,
            DagViewport.defaultPadding * 1.5f
        );
        if (viewport.zoom() > 1.0f) {
            viewport.setZoom(1.0f);
        }
        float zoom = viewport.zoom();
        float contentW = result.contentMaxX() - result.contentMinX();
        float contentH = result.contentMaxY() - result.contentMinY();
        float targetScreenLeft = leftReserve + Math.max(0f, (usableWidth - contentW * zoom) * 0.5f);
        float targetScreenTop = topReserve + Math.max(0f, (usableHeight - contentH * zoom) * 0.5f);
        viewport.setCamera(
            result.contentMinX() - targetScreenLeft / zoom,
            result.contentMinY() - targetScreenTop / zoom
        );
        cameraInitializedForTab = true;
        persistCameraToTabState();
    }

    //region locator highlights, selection preview & rich tooltips

    private void drawLocatorHighlights(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        Set<String> highlighted = locatorRuler.hoveredHighlightStepIds();
        if (highlighted.isEmpty()) {
            return;
        }
        float pulse = OreUiMotion.pulse01(OreUiMotion.nowMs(), 1300L, effectiveReducedMotion());
        int haloFill = OreUiPaint
                .withAlpha(palette.focusRing(), (OreUiPaint.isDark(palette) ? 0.11f : 0.09f) + 0.08f * pulse);
        int haloBorder = OreUiPaint.withAlpha(palette.focusRing(), 0.56f + 0.34f * pulse);
        for (DagNodeBox node : result.nodes()) {
            if (!highlighted.contains(node.stepId())) {
                continue;
            }
            if (!nodeIntersectsViewport(node, visX0, visY0, visX1, visY1, 8.0f, 8.0f)) {
                continue;
            }
            int hx = Math.round(node.x()) - 5;
            int hy = Math.round(node.y()) - 5;
            int hw = Math.round(node.width()) + 10;
            int hh = Math.round(node.height()) + 10;
            canvas.fill(hx, hy, hw, hh, haloFill);
            canvas.strokeRect(hx, hy, hw, hh, haloBorder, 1);
        }
    }

    private boolean isCanvasPointInLocatorRuler(double localX, double localY) {
        if (!locatorRuler.visible() || locatorRuler.collapsed()) {
            return false;
        }
        int rx = locatorRuler.appliedX();
        int ry = locatorRuler.appliedY();
        int rw = locatorRuler.appliedWidth();
        int rh = locatorRuler.appliedHeight();
        return rw > 0 && rh > 0 && localX >= rx && localX < rx + rw && localY >= ry && localY < ry + rh;
    }

    private void syncLocatorRulerPointerHover(int mouseX, int mouseY, int canvasWidth, int canvasHeight) {
        if (!locatorRuler.visible() || locatorRuler.collapsed() || drag.active() || viewSettingsOpen()) {
            locatorRuler.clearHover();
            return;
        }
        boolean inCanvas = mouseX >= 0 && mouseX < canvasWidth && mouseY >= 0 && mouseY < canvasHeight;
        if (!inCanvas || !isCanvasPointInLocatorRuler(mouseX, mouseY)) {
            if (!locatorRuler.scrubbing()) {
                locatorRuler.clearHover();
            }
            return;
        }
        if (lifecycle().mounted() && !locatorRuler.scrubbing()) {
            FloatPos scenePos = localToScene(mouseX, mouseY);
            Widget hit = scene().hitTest(scenePos.x, scenePos.y);
            boolean overRuler = false;
            for (Widget cursor = hit; cursor != null; cursor = cursor.parent()) {
                if (cursor == locatorRuler) {
                    overRuler = true;
                    break;
                }
            }
            if (!overRuler) {
                locatorRuler.clearHover();
                return;
            }
        }
        locatorRuler.syncPointerHover(mouseX - locatorRuler.appliedX(), mouseY - locatorRuler.appliedY());
    }

    /**
     * Renders an axis-aligned floating cursor neighborhood preview strip beside the hovered locator stage/cursor.
     */
    private void drawLocatorCursorPreview(
        SceneCanvas canvas,
        CirrusPalette palette,
        int canvasWidth,
        int canvasHeight
    ) {
        Integer hoveredIdx = locatorRuler.activePreviewStageIndex();
        if (hoveredIdx == null || !locatorRuler.visible()) {
            cursorPreviewShownAtMs = 0L;
            previewAnchorX.reset();
            previewAnchorY.reset();
            return;
        }
        List<DagLocatorRulerWidget.StageCell> cells = locatorRuler.cachedStageCells();
        if (cells.isEmpty() || hoveredIdx < 0 || hoveredIdx >= cells.size()) {
            cursorPreviewShownAtMs = 0L;
            return;
        }
        boolean vertical = locatorRuler.isVertical();
        long nowMs = OreUiMotion.nowMs();
        if (cursorPreviewShownAtMs == 0L || cursorPreviewWasVertical != vertical) {
            cursorPreviewShownAtMs = nowMs;
            cursorPreviewWasVertical = vertical;
            previewAnchorX.reset();
            previewAnchorY.reset();
        }
        float appear = OreUiMotion.cubicOut(nowMs - cursorPreviewShownAtMs, 115L, effectiveReducedMotion());
        int start = Math.max(0, hoveredIdx - 1);
        int end = Math.min(cells.size() - 1, hoveredIdx + 1);
        double planTime = locatorRuler.totalPlanTime();

        if (vertical) {
            float slideX = -(1f - appear) * 5f;
            canvas.pushTransform();
            canvas.translate(slideX, 0f);
            try {
                drawVerticalCursorNeighborhood(
                    canvas,
                    palette,
                    cells,
                    hoveredIdx,
                    start,
                    end,
                    planTime,
                    canvasWidth,
                    canvasHeight
                );
            } finally {
                canvas.popTransform();
            }
        } else {
            float slideY = (1f - appear) * 5f;
            canvas.pushTransform();
            canvas.translate(0f, slideY);
            try {
                drawHorizontalCursorNeighborhood(
                    canvas,
                    palette,
                    cells,
                    hoveredIdx,
                    start,
                    end,
                    planTime,
                    canvasWidth,
                    canvasHeight
                );
            } finally {
                canvas.popTransform();
            }
        }
    }

    private void drawHorizontalCursorNeighborhood(
        SceneCanvas canvas,
        CirrusPalette palette,
        List<DagLocatorRulerWidget.StageCell> cells,
        int hoveredIdx,
        int start,
        int end,
        double planTime,
        int canvasWidth,
        int canvasHeight
    ) {
        int count = end - start + 1;
        int focusedW = 156;
        int neighborW = 110;
        int arrowW = 14;
        int pad = 6;
        int totalW = pad * 2 + (count - 1) * arrowW;
        for (int i = start; i <= end; i++) {
            totalW += i == hoveredIdx ? focusedW : neighborW;
        }
        int maxRight = Math.max(180, canvasWidth - 10);
        int maxAllowed = Math.max(150, maxRight - 8);
        if (totalW > maxAllowed) {
            neighborW = Math.max(78, (maxAllowed - pad * 2 - focusedW - (count - 1) * arrowW) / Math.max(1, count - 1));
            totalW = pad * 2 + (count - 1) * arrowW;
            for (int i = start; i <= end; i++) {
                totalW += i == hoveredIdx ? focusedW : neighborW;
            }
        }
        int stripH = 52;
        DagLocatorRulerWidget.StageCell focusCell = cells.get(hoveredIdx);
        int targetAnchorX = locatorRuler.appliedX() + focusCell.x() + focusCell.width() / 2;
        int anchorCenterX = Math
                .round(previewAnchorX.update(targetAnchorX, 20f, System.nanoTime(), effectiveReducedMotion()));
        int stripX = Math.max(8, Math.min(Math.max(8, maxRight - totalW), anchorCenterX - totalW / 2));
        int stripY = Math.max(32, locatorRuler.appliedY() - stripH - 6);

        OreUiPaint.popover(canvas, stripX, stripY, totalW, stripH, palette);
        // Subtle downward pointer notch aimed at the hovered stage on the horizontal ruler.
        int notchX = Math.max(stripX + 10, Math.min(stripX + totalW - 10, anchorCenterX));
        DagEdgeRenderer.drawTriangleArrow(
            canvas,
            notchX,
            stripY + stripH - 2,
            notchX,
            stripY + stripH + 5,
            5.5f,
            4.5f,
            palette.focusRing()
        );

        int cx = stripX + pad;
        for (int i = start; i <= end; i++) {
            DagLocatorRulerWidget.StageCell cell = cells.get(i);
            boolean isFocused = i == hoveredIdx;
            int cw = isFocused ? focusedW : neighborW;
            drawCursorNeighborhoodCard(
                canvas,
                palette,
                cell,
                hoveredIdx,
                isFocused,
                planTime,
                cx,
                stripY + 5,
                cw,
                stripH - 10
            );
            cx += cw;
            if (i < end) {
                int midY = stripY + stripH / 2;
                canvas.fill(cx + 2, midY - 1, 5, 2, palette.focusRing());
                DagEdgeRenderer.drawTriangleArrow(
                    canvas,
                    cx + 2,
                    midY,
                    cx + arrowW - 2,
                    midY,
                    5.4f,
                    2.7f,
                    palette.focusRing()
                );
                cx += arrowW;
            }
        }
    }

    private void drawVerticalCursorNeighborhood(
        SceneCanvas canvas,
        CirrusPalette palette,
        List<DagLocatorRulerWidget.StageCell> cells,
        int hoveredIdx,
        int start,
        int end,
        double planTime,
        int canvasWidth,
        int canvasHeight
    ) {
        int count = end - start + 1;
        int stripW = Math.min(162, Math.max(126, canvasWidth - locatorRuler.appliedWidth() - 32));
        int focusedH = 44;
        int neighborH = 38;
        int arrowH = 10;
        int pad = 6;
        int stripH = pad * 2 + (count - 1) * arrowH;
        for (int i = start; i <= end; i++) {
            stripH += i == hoveredIdx ? focusedH : neighborH;
        }
        DagLocatorRulerWidget.StageCell focusCell = cells.get(hoveredIdx);
        int targetAnchorY = locatorRuler.appliedY() + focusCell.y() + focusCell.height() / 2;
        int anchorCenterY = Math
                .round(previewAnchorY.update(targetAnchorY, 20f, System.nanoTime(), effectiveReducedMotion()));
        int stripX = Math.min(canvasWidth - stripW - 8, locatorRuler.appliedX() + locatorRuler.appliedWidth() + 8);
        int stripY = Math.max(32, Math.min(Math.max(32, canvasHeight - stripH - 8), anchorCenterY - stripH / 2));

        OreUiPaint.popover(canvas, stripX, stripY, stripW, stripH, palette);
        int notchY = Math.max(stripY + 10, Math.min(stripY + stripH - 10, anchorCenterY));
        DagEdgeRenderer
                .drawTriangleArrow(canvas, stripX + 2, notchY, stripX - 5, notchY, 5.5f, 4.5f, palette.focusRing());

        int cy = stripY + pad;
        for (int i = start; i <= end; i++) {
            DagLocatorRulerWidget.StageCell cell = cells.get(i);
            boolean isFocused = i == hoveredIdx;
            int ch = isFocused ? focusedH : neighborH;
            drawCursorNeighborhoodCard(
                canvas,
                palette,
                cell,
                hoveredIdx,
                isFocused,
                planTime,
                stripX + 5,
                cy,
                stripW - 10,
                ch
            );
            cy += ch;
            if (i < end) {
                int midX = stripX + stripW / 2;
                canvas.fill(midX - 1, cy + 1, 2, 4, palette.focusRing());
                DagEdgeRenderer.drawTriangleArrow(
                    canvas,
                    midX,
                    cy + 1,
                    midX,
                    cy + arrowH - 1,
                    4.6f,
                    2.5f,
                    palette.focusRing()
                );
                cy += arrowH;
            }
        }
    }

    private void drawCursorNeighborhoodCard(
        SceneCanvas canvas,
        CirrusPalette palette,
        DagLocatorRulerWidget.StageCell cell,
        int hoveredIdx,
        boolean focused,
        double planTime,
        int x,
        int y,
        int w,
        int h
    ) {
        if (focused) {
            OreUiPaint.raisedCard(canvas, x, y, w, h, palette, false, true);
        } else {
            canvas.fill(x, y, w, h, palette.recessedSurface());
            canvas.strokeRect(x, y, w, h, OreUiPaint.cardDivider(palette), 1);
        }
        int accent = locatorRuler.dominantAccent(cell, palette);
        String rel = DagLocatorRulerWidget.relativeOffsetLabel(cell.displayIndex(), hoveredIdx);
        String hdr = String.format("%02d", cell.displayIndex() + 1) + " " + rel;
        double work = DagLocatorRulerWidget.stageWorkOf(cell);
        double wait = DagLocatorRulerWidget.stageWaitOf(cell);
        double total = work + wait;
        String dur = wait > 0.05 ? WorkbenchFormatters.formatSeconds(wait) : "";

        Component hdrComp = Component.literal(hdr);
        ChromeText.draw(canvas, hdrComp, x + 5, y + 4, focused ? palette.focusRing() : palette.textSecondary());
        int glyphX = x + 5 + ChromeText.width(canvas, hdrComp) + 4;
        PlanStep leadStep = locatorRuler.leadStepOf(cell);
        if (leadStep != null && glyphX + 10 < x + w - 30) {
            DagLocatorRulerWidget.drawStepKindGlyph(canvas, leadStep, glyphX, y + 4, accent);
        }
        ChromeText.drawRight(
            canvas,
            Component.literal(dur),
            x + w - 5,
            y + 4,
            cell.hasCritical() ? palette.edgeCriticalPath() : palette.textMuted()
        );

        int slotDim = 16;
        int step = slotDim - 1;
        int sx = x + 5;
        int sy = y + 15;
        int maxSlots = Math.max(1, (w - 30) / step);
        int shown = Math
                .min(cell.nodes().size(), cell.nodes().size() > maxSlots ? Math.max(1, maxSlots - 1) : maxSlots);
        for (int k = 0; k < shown; k++) {
            DagNodeBox node = cell.nodes().get(k);
            StepNodeCardRenderer.StepVisuals data = visuals
                    .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
            StackKey icon = DagRichTooltips.primaryIconOf(node.step(), data);
            long amt = data.outputAmount() > 0L ? data.outputAmount() : data.count();
            OreUiSlotAmount.drawSlot(canvas, icon, amt, sx, sy, slotDim, palette);
            sx += step;
        }
        int hidden = cell.nodes().size() - shown;
        if (hidden > 0 && sx + slotDim <= x + w - 4) {
            OreUiPaint.slot(canvas, sx, sy, slotDim, palette);
            Component more = Component.literal("+" + hidden);
            ChromeText.draw(
                canvas,
                more,
                sx + Math.max(1, (slotDim - ChromeText.width(canvas, more)) / 2),
                ChromeText.centeredY(sy, slotDim, canvas),
                palette.focusRing()
            );
            sx += slotDim;
        }
        if (x + w - sx >= 22) {
            String stat = cell.nodes().size() > 1
                    ? "\u00d7" + cell.nodes().size()
                    : (planTime > 0.01 ? Math.round((total / planTime) * 100.0) + "%" : "");
            if (!stat.isEmpty()) {
                ChromeText.drawRight(
                    canvas,
                    Component.literal(stat),
                    x + w - 5,
                    ChromeText.centeredY(sy, slotDim, canvas),
                    focused ? palette.textPrimary() : palette.textMuted()
                );
            }
        }

        if (h >= 38) {
            double share = planTime > 0.01 ? total / planTime : 0.0;
            DagLocatorRulerWidget.drawSplitTimeBar(
                canvas,
                x + 5,
                y + h - 7,
                Math.max(12, w - 10),
                4,
                planTime > 0.01 ? work / planTime : 0.0,
                planTime > 0.01 ? wait / planTime : 0.0,
                share,
                palette
            );
        }
    }

    private static final int previewBarHeight = 28;
    private static final int previewSlotSize = 18;
    private static final int previewSlotGap = 2;
    private static final int previewArrowW = 14;
    private static final int previewNavSize = 16;
    private static final int previewNavGap = 2;
    private static final int previewNavGroupW = previewNavSize * 3 + previewNavGap * 2;
    private static final int previewLeftPad = 6;
    private static final int previewDividerW = 9;
    private static final int previewRightPad = 5;

    public Rect selectionPreviewBounds() {
        return selectionPreviewBounds(width(), height());
    }

    private Rect selectionPreviewBounds(int canvasWidth, int canvasHeight) {
        if (selectedStepIds.isEmpty() || canvasWidth < 180 || canvasHeight < 120) {
            return new Rect(0, 0, 0, 0);
        }
        int x = layoutMode.isVertical() ? DagLocatorRulerWidget.verticalWidth + 16 : 10;
        int y = embeddedInStageHeader ? 10 : capsuleHeight + capsuleInset + 6;
        int rightReserve = minimap.visible() ? minimap.width() + 18 : 12;
        int avail = Math.max(0, canvasWidth - x - rightReserve);
        int minW = previewLeftPad + previewSlotSize + previewDividerW + previewNavGroupW + previewRightPad;
        if (avail < minW) {
            return new Rect(0, 0, 0, 0);
        }
        int contentW = desiredSelectionContentWidth();
        int desiredW = previewLeftPad + contentW + previewDividerW + previewNavGroupW + previewRightPad;
        int w = Math.max(minW, Math.min(avail, desiredW));
        return new Rect(x, y, w, previewBarHeight);
    }

    private int desiredSelectionContentWidth() {
        int selCount = selectedStepIds.size();
        if (selCount <= 0) {
            return previewSlotSize;
        }
        if (selCount > 1) {
            int shown = Math.min(4, selCount);
            int overflowW = selCount > shown ? 18 : 0;
            return shown * previewSlotSize + Math.max(0, shown - 1) * previewSlotGap + overflowW;
        }
        String primaryId = selectedStepIds.iterator().next();
        StepNodeCardRenderer.StepVisuals data = visuals
                .getOrDefault(primaryId, StepNodeCardRenderer.StepVisuals.empty());
        if (!data.inputs().isEmpty()) {
            int shownIn = Math.min(4, data.inputs().size());
            int inW = shownIn * previewSlotSize + Math.max(0, shownIn - 1) * previewSlotGap;
            int overflowW = data.inputs().size() > shownIn ? 16 : 0;
            int outW = data.primaryOutput() != null ? previewArrowW + previewSlotSize : 0;
            return inW + overflowW + outW;
        }
        return previewSlotSize;
    }

    private Rect navButtonRect(Rect card, int indexFromRight) {
        int bx = card.x()
                + card.width()
                - previewRightPad
                - (indexFromRight + 1) * previewNavSize
                - indexFromRight * previewNavGap;
        int by = card.y() + (card.height() - previewNavSize) / 2;
        return new Rect(bx, by, previewNavSize, previewNavSize);
    }

    private void drawSelectionPreviewBar(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        CirrusPalette palette,
        int canvasWidth,
        int canvasHeight,
        int mouseX,
        int mouseY
    ) {
        List<DagNodeBox> selected = selectedNodes(result);
        if (selected.isEmpty()) {
            selectionBarPrimaryId = null;
            selectionBarShownAtMs = 0L;
            return;
        }
        Rect card = selectionPreviewBounds(canvasWidth, canvasHeight);
        if (card.width() <= 0 || card.height() <= 0) {
            return;
        }
        DagNodeBox primary = selected.get(0);
        long nowMs = OreUiMotion.nowMs();
        if (!Objects.equals(selectionBarPrimaryId, primary.stepId())) {
            selectionBarPrimaryId = primary.stepId();
            selectionBarShownAtMs = nowMs;
        }
        float barEase = OreUiMotion.cubicOut(nowMs - selectionBarShownAtMs, 115L, effectiveReducedMotion());
        float barSlideY = -(1f - barEase) * 5f;
        canvas.pushTransform();
        canvas.translate(0f, barSlideY);
        try {
            drawSelectionPreviewBarBody(canvas, result, selected, primary, card, palette, mouseX, mouseY);
        } finally {
            canvas.popTransform();
        }
    }

    private void drawSelectionPreviewBarBody(
        SceneCanvas canvas,
        PlanDagLayoutResult result,
        List<DagNodeBox> selected,
        DagNodeBox primary,
        Rect card,
        CirrusPalette palette,
        int mouseX,
        int mouseY
    ) {
        StepNodeCardRenderer.StepVisuals data = visuals
                .getOrDefault(primary.stepId(), StepNodeCardRenderer.StepVisuals.empty());
        CirrusPalette.StepTint tint = palette.stepTint(primary.step());

        OreUiPaint.popover(canvas, card.x(), card.y(), card.width(), card.height(), palette);
        int highlight = OreUiPaint.isDark(palette)
                ? OreUiPaint.lighten(palette.popoverSurface(), 0.14f)
                : OreUiPaint.lighten(palette.cardSurface(), 0.35f);
        canvas.fill(card.x() + 1, card.y() + 1, card.width() - 2, 1, highlight);
        // Subtle 2px category accent strip on left edge
        canvas.fill(card.x() + 1, card.y() + 1, 2, card.height() - 2, tint.accent());

        // Quick-jump nav buttons on right: [◀ prev] [⌖ center] [▶ next].
        String prevId = adjacentStepId(result, primary.stepId(), true);
        String nextId = adjacentStepId(result, primary.stepId(), false);
        Rect nextBtn = navButtonRect(card, 0);
        Rect centerBtn = navButtonRect(card, 1);
        Rect prevBtn = navButtonRect(card, 2);
        drawNavButton(canvas, prevBtn, CirrusTextures.Icon.Middle.arrowLeft, prevId != null, mouseX, mouseY, palette);
        drawNavButton(canvas, centerBtn, CirrusTextures.Icon.locateCenter, true, mouseX, mouseY, palette);
        drawNavButton(canvas, nextBtn, CirrusTextures.Icon.Middle.arrowRight, nextId != null, mouseX, mouseY, palette);

        int dividerX = prevBtn.x() - 5;
        canvas.fill(dividerX, card.y() + 5, 1, card.height() - 10, OreUiPaint.cardDivider(palette));

        // Compact single-row recipe / output strip (zero redundant text or duplicate icon).
        int fx = card.x() + previewLeftPad;
        int flowLimit = dividerX - 4;
        int slotY = card.y() + (card.height() - previewSlotSize) / 2;

        if (selected.size() > 1) {
            int maxShown = Math.min(4, selected.size());
            int shown = 0;
            for (int i = 0; i < maxShown; i++) {
                int overflowReserve = (i + 1 < selected.size() && i + 1 == maxShown) ? 18 : 0;
                if (fx + previewSlotSize + overflowReserve > flowLimit && shown > 0) {
                    break;
                }
                DagNodeBox box = selected.get(i);
                StepNodeCardRenderer.StepVisuals boxData = visuals
                        .getOrDefault(box.stepId(), StepNodeCardRenderer.StepVisuals.empty());
                StackKey iconKey = DagRichTooltips.primaryIconOf(box.step(), boxData);
                long amt = boxData.outputAmount() > 0L ? boxData.outputAmount() : Math.max(1L, boxData.count());
                if (iconKey != null) {
                    OreUiSlotAmount.drawSlot(canvas, iconKey, amt, fx, slotY, previewSlotSize, palette);
                } else {
                    OreUiPaint.slot(canvas, fx, slotY, previewSlotSize, palette);
                }
                fx += previewSlotSize + previewSlotGap;
                shown++;
            }
            int remaining = selected.size() - shown;
            if (remaining > 0 && fx + 12 <= flowLimit) {
                ChromeText.draw(
                    canvas,
                    Component.literal("+" + remaining),
                    fx + 1,
                    ChromeText.centeredY(card.y(), card.height(), canvas),
                    palette.textMuted()
                );
            }
        } else if (!data.inputs().isEmpty()) {
            boolean hasOut = data.primaryOutput() != null;
            int outReserve = hasOut ? (previewArrowW + previewSlotSize) : 0;
            int maxIn = Math.min(4, data.inputs().size());
            int shownIn = 0;
            for (int i = 0; i < maxIn; i++) {
                int nextOverflowReserve = (data.inputs().size() > i + 1 && i + 1 == maxIn) ? 16 : 0;
                if (fx + previewSlotSize + nextOverflowReserve > flowLimit - outReserve) {
                    break;
                }
                long amt = i < data.inputAmounts().size() ? data.inputAmounts().get(i).amount() : 1L;
                OreUiSlotAmount.drawSlot(canvas, data.inputs().get(i), amt, fx, slotY, previewSlotSize, palette);
                fx += previewSlotSize + previewSlotGap;
                shownIn++;
            }
            int remainingIn = data.inputs().size() - shownIn;
            if (remainingIn > 0 && fx + 14 <= flowLimit - outReserve) {
                Component more = Component.literal("+" + remainingIn);
                ChromeText.draw(
                    canvas,
                    more,
                    fx,
                    ChromeText.centeredY(card.y(), card.height(), canvas),
                    palette.textMuted()
                );
                fx += Math.min(16, ChromeText.width(canvas, more) + 2);
            } else if (shownIn > 0) {
                fx -= previewSlotGap;
            }
            if (hasOut && fx + outReserve <= flowLimit) {
                int midY = slotY + previewSlotSize / 2;
                OreUiRecipeGrid.drawRecipeArrow(canvas, fx + 2, fx + previewArrowW - 3, midY, palette, false);
                fx += previewArrowW;
                long outAmt = data.outputAmount() > 0L ? data.outputAmount() : Math.max(1L, data.count());
                OreUiSlotAmount.drawSlot(canvas, data.primaryOutput(), outAmt, fx, slotY, previewSlotSize, palette);
            }
        } else {
            StackKey primaryIcon = DagRichTooltips.primaryIconOf(primary.step(), data);
            long outAmt = data.outputAmount() > 0L ? data.outputAmount() : Math.max(1L, data.count());
            if (primaryIcon != null) {
                OreUiSlotAmount.drawSlot(canvas, primaryIcon, outAmt, fx, slotY, previewSlotSize, palette);
            } else {
                OreUiPaint.slot(canvas, fx, slotY, previewSlotSize, palette);
            }
        }
    }

    private void drawNavButton(
        SceneCanvas canvas,
        Rect rect,
        ImageTexture icon,
        boolean enabled,
        int mouseX,
        int mouseY,
        CirrusPalette palette
    ) {
        boolean hovered = enabled
                && mouseX >= rect.x()
                && mouseX < rect.x() + rect.width()
                && mouseY >= rect.y()
                && mouseY < rect.y() + rect.height();
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            !enabled,
            hovered,
            false,
            false
        );
        int iconSize = Math.min(10, Math.max(8, Math.min(rect.width(), rect.height()) - 4));
        int faceH = rect.height() - (enabled ? 2 : 0);
        int ix = rect.x() + Math.max(0, (rect.width() - iconSize) / 2);
        int iy = rect.y() + Math.max(0, (faceH - iconSize) / 2);
        ImageTexture resolved = CirrusThemeIcons.resolve(icon, this);
        int tint = !enabled
                ? OreUiPaint.withAlpha(0xFFFFFFFF, 0.35f)
                : (hovered ? palette.focusRing() : 0xFFFFFFFF);
        ChromeButtons.icon(canvas, resolved, ix, iy, iconSize, tint, palette);
    }

    private boolean clickSelectionPreview(double localX, double localY) {
        PlanDagLayoutResult result = dagLayoutInternal();
        List<DagNodeBox> selected = selectedNodes(result);
        if (selected.isEmpty()) {
            return false;
        }
        Rect card = selectionPreviewBounds(width(), height());
        if (!ChromeText.hit(localX, localY, card.x(), card.y(), card.width(), card.height())) {
            return false;
        }
        DagNodeBox primary = selected.get(0);
        Rect nextBtn = navButtonRect(card, 0);
        Rect centerBtn = navButtonRect(card, 1);
        Rect prevBtn = navButtonRect(card, 2);
        if (ChromeText.hit(localX, localY, prevBtn.x(), prevBtn.y(), prevBtn.width(), prevBtn.height())) {
            String prevId = adjacentStepId(result, primary.stepId(), true);
            if (prevId != null) {
                applySelection(Set.of(prevId));
                focusStep(prevId);
            }
            return true;
        }
        if (ChromeText.hit(localX, localY, centerBtn.x(), centerBtn.y(), centerBtn.width(), centerBtn.height())) {
            focusStep(primary.stepId());
            return true;
        }
        if (ChromeText.hit(localX, localY, nextBtn.x(), nextBtn.y(), nextBtn.width(), nextBtn.height())) {
            String nextId = adjacentStepId(result, primary.stepId(), false);
            if (nextId != null) {
                applySelection(Set.of(nextId));
                focusStep(nextId);
            }
            return true;
        }
        focusStep(primary.stepId());
        return true;
    }

    private @Nullable String adjacentStepId(PlanDagLayoutResult result, String stepId, boolean upstream) {
        for (DagEdgeRoute edge : result.edges()) {
            if (upstream && edge.toStepId().equals(stepId)) {
                return edge.fromStepId();
            }
            if (!upstream && edge.fromStepId().equals(stepId)) {
                return edge.toStepId();
            }
        }
        return null;
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (!visible() || drag.active()) {
            return null;
        }
        PlanDagLayoutResult result = dagLayoutInternal();
        CirrusPalette palette = palette();

        if (!embeddedInStageHeader) {
            CapsuleLayout capsule = capsuleLayout(safeMinecraftFont(), width(), height());
            for (CapsuleChip chip : capsule.chips()) {
                if (chip.bounds().contains(localX, localY)) {
                    return DagRichTooltips.capsuleAction(chip.action());
                }
            }
        }

        // 2. Selection preview bar & nav buttons.
        List<DagNodeBox> selected = selectedNodes(result);
        if (!selected.isEmpty()) {
            Rect card = selectionPreviewBounds(width(), height());
            if (ChromeText.hit(localX, localY, card.x(), card.y(), card.width(), card.height())) {
                DagNodeBox primary = selected.get(0);
                Rect nextBtn = navButtonRect(card, 0);
                Rect centerBtn = navButtonRect(card, 1);
                Rect prevBtn = navButtonRect(card, 2);
                if (ChromeText.hit(localX, localY, prevBtn.x(), prevBtn.y(), prevBtn.width(), prevBtn.height())) {
                    String prevId = adjacentStepId(result, primary.stepId(), true);
                    return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.jump_prev_title"))
                            .badge(Component.translatable("cirrus.ui.workbench.flow.jump_prev_badge"), OreUiRichTooltip.Tone.accent)
                            .text(
                                prevId == null
                                        ? Component.translatable("cirrus.ui.workbench.flow.jump_prev_none")
                                        : Component.translatable("cirrus.ui.workbench.flow.jump_prev_to", prevId),
                                OreUiRichTooltip.Tone.secondary
                            ).build();
                }
                if (ChromeText
                        .hit(localX, localY, centerBtn.x(), centerBtn.y(), centerBtn.width(), centerBtn.height())) {
                    return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.recenter_title"))
                            .badge(Component.translatable("cirrus.ui.workbench.flow.recenter_badge"), OreUiRichTooltip.Tone.positive)
                            .text(Component.translatable("cirrus.ui.workbench.flow.recenter_desc"), OreUiRichTooltip.Tone.secondary)
                            .build();
                }
                if (ChromeText.hit(localX, localY, nextBtn.x(), nextBtn.y(), nextBtn.width(), nextBtn.height())) {
                    String nextId = adjacentStepId(result, primary.stepId(), false);
                    return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.jump_next_title"))
                            .badge(Component.translatable("cirrus.ui.workbench.flow.jump_next_badge"), OreUiRichTooltip.Tone.accent)
                            .text(
                                nextId == null
                                        ? Component.translatable("cirrus.ui.workbench.flow.jump_next_none")
                                        : Component.translatable("cirrus.ui.workbench.flow.jump_next_to", nextId),
                                OreUiRichTooltip.Tone.secondary
                            ).build();
                }
                return stepRichTooltip(result, primary, palette);
            }
        }

        // 3. Hovered DAG node (loop controls, return arcs inside expanded containers, or machine selector).
        DagNodeBox node = nodeAtLocal(localX, localY);
        if (node != null) {
            float wx = (float) viewport.screenToWorldX(localX);
            float wy = (float) viewport.screenToWorldY(localY);
            FloatPos delta = visualDragDelta(node.stepId());
            DagNodeBox box = delta == null ? node : shifted(node, delta);
            if (node.step() instanceof CycleLoopStep && node.expandedLoop()) {
                StepNodeCardRenderer.StepVisuals loopData = visuals
                        .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
                float zoom = viewport.zoom();
                boolean allowSubRegions = DagLodLevel.forZoom(zoom) != DagLodLevel.macro
                        && zoom >= subRegionTooltipMinZoom;
                if (StepNodeCardRenderer.focusLoopButton(box).contains(wx, wy)) {
                    return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.node.cycle_focus_hint"))
                            .badge(Component.literal("FOCUS"), OreUiRichTooltip.Tone.accent)
                            .build();
                }
                if (StepNodeCardRenderer.expandButton(box).contains(wx, wy)) {
                    return OreUiRichTooltip.builder(
                        Component.translatable("cirrus.ui.workbench.flow.node.cycle_collapse_hint")
                    ).badge(Component.literal("COLLAPSE"), OreUiRichTooltip.Tone.accent)
                            .build();
                }
                DagEdgeRoute loopEdge = activeSpatialIndex(result)
                        .edgeAt(localX, localY, viewport, DagHitTester.edgeTolerancePx);
                if (loopEdge != null && loopEdge.kind().isCycleInternal()) {
                    return DagEdgeRenderer.edgeTooltip(loopEdge, resolver, palette);
                }
                StepNodeCardRenderer.CardSubRegion baySlot = StepNodeCardRenderer.hitTestSubRegion(
                    box,
                    loopData,
                    peekCardScrollOffsets(node.stepId()),
                    safeMinecraftFont(),
                    wx,
                    wy
                );
                if (baySlot instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot slot) {
                    return DagRichTooltips.cardSlotTooltip(node, loopData, slot, resolver, palette);
                }
                StepNodeCardRenderer.ExpandedCycleChromeRegion chrome = StepNodeCardRenderer
                        .hitTestExpandedCycleChrome(box, loopData, wx, wy);
                if (chrome == StepNodeCardRenderer.ExpandedCycleChromeRegion.header) {
                    return stepRichTooltip(result, node, palette, allowSubRegions);
                }
                if (chrome != null) {
                    return DagRichTooltips.expandedCycleChromeTooltip(node, chrome, loopData, resolver, palette);
                }
                // Blank interior inside expanded loop subgraph: fall through to routed edges, or return null.
            } else {
                if (node.step() instanceof CycleLoopStep && StepNodeCardRenderer.expandButton(box).contains(wx, wy)) {
                    return OreUiRichTooltip.builder(
                        Component.translatable("cirrus.ui.workbench.flow.node.cycle_expand_hint")
                    ).badge(Component.literal("EXPAND"), OreUiRichTooltip.Tone.accent)
                            .build();
                }
                StepNodeCardRenderer.StepVisuals data = visuals
                        .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
                float zoom = viewport.zoom();
                boolean allowSubRegions = DagLodLevel.forZoom(zoom) != DagLodLevel.macro
                        && zoom >= subRegionTooltipMinZoom;
                if (allowSubRegions) {
                    StepNodeCardRenderer.CardSubRegion subRegion = StepNodeCardRenderer.hitTestSubRegion(
                        box,
                        data,
                        peekCardScrollOffsets(node.stepId()),
                        safeMinecraftFont(),
                        wx,
                        wy
                    );
                    if (subRegion == null) {
                        return null;
                    }
                    DagSpatialIndex spatialIdx = activeSpatialIndex(result);
                    int up = spatialIdx.upstreamCount(node.stepId());
                    int down = spatialIdx.downstreamCount(node.stepId());
                    return switch (subRegion) {
                        case StepNodeCardRenderer.CardSubRegion.CardHeader ignored ->
                            stepRichTooltip(result, node, palette, true);
                        case StepNodeCardRenderer.CardSubRegion.EquivalenceBadge eq ->
                            DagRichTooltips.cardEquivalenceTooltip(node, data, eq.equivalence(), resolver, palette);
                        case StepNodeCardRenderer.CardSubRegion.MachineAnchor anchor -> DagRichTooltips.machineSelector(
                            node,
                            data.machine() == null ? data.withActiveMachine(anchor.machine()) : data,
                            resolver,
                            palette,
                            picked -> handleMachineTooltipPick(node, picked)
                        );
                        case StepNodeCardRenderer.CardSubRegion.ResourceSlot slot ->
                            DagRichTooltips.cardSlotTooltip(node, data, slot, resolver, palette);
                        case StepNodeCardRenderer.CardSubRegion.FlowBridge ignored ->
                            DagRichTooltips.cardFlowTooltip(node, data, resolver, palette, up, down);
                        case StepNodeCardRenderer.CardSubRegion.ValuePill pill ->
                            DagRichTooltips.cardValueTooltip(node, data, pill.telemetry(), palette);
                        case StepNodeCardRenderer.CardSubRegion.StepTime time ->
                            DagRichTooltips.cardStepTimeTooltip(node, time.activeSeconds(), time.waitSeconds(), palette);
                        case StepNodeCardRenderer.CardSubRegion.AdvisoryTag adv ->
                            DagRichTooltips.cardAdvisoryTooltip(node, adv.advisory(), palette);
                        case StepNodeCardRenderer.CardSubRegion.ContextTag ctx ->
                            DagRichTooltips.cardContextTooltip(node, ctx.entry(), palette);
                        case StepNodeCardRenderer.CardSubRegion.ExtensionTile ext ->
                            DagRichTooltips.cardExtensionTooltip(node, ext.tile(), palette);
                    };
                }
                return stepRichTooltip(result, node, palette, false);
            }
        }

        // 4. Hovered DAG edge.
        DagEdgeRoute edge = activeSpatialIndex(result)
                .edgeAt(localX, localY, viewport, DagHitTester.edgeTolerancePx);
        if (edge != null) {
            return DagEdgeRenderer.edgeTooltip(edge, resolver, palette);
        }
        return null;
    }

    private OreUiRichTooltip stepRichTooltip(PlanDagLayoutResult result, DagNodeBox node, CirrusPalette palette) {
        return stepRichTooltip(result, node, palette, true);
    }

    private OreUiRichTooltip stepRichTooltip(
        PlanDagLayoutResult result,
        DagNodeBox node,
        CirrusPalette palette,
        boolean includeInteractiveMachineGrid
    ) {
        DagSpatialIndex index = activeSpatialIndex(result);
        int up = index.upstreamCount(node.stepId());
        int down = index.downstreamCount(node.stepId());
        StepNodeCardRenderer.StepVisuals data = visuals
                .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
        return DagRichTooltips.stepNode(
            node,
            data,
            resolver,
            palette,
            criticalStepIds.contains(node.stepId()),
            inlineBeacons.containsKey(node.stepId()),
            up,
            down,
            picked -> handleMachineTooltipPick(node, picked),
            includeInteractiveMachineGrid
        );
    }

    //endregion

    private CapsuleLayout capsuleLayout(@Nullable Font font, int canvasWidth, int canvasHeight) {
        int leftStart = isZenMode() ? 32 : capsuleHorizontalMargin;
        int rightReserve = minimap.visible() && canvasWidth >= 420
                ? Math.max(DagMinimapWidget.wideWidth, minimap.width())
                        + Math.round(DagMinimapWidget.rightClearance)
                        + capsuleHorizontalMargin
                : capsuleHorizontalMargin;
        int maxCapsuleWidth = Math.max(0, canvasWidth - leftStart - rightReserve);
        if (maxCapsuleWidth < 40 || canvasHeight <= capsuleHeight + capsuleInset) {
            return new CapsuleLayout(new Rect(0, 0, 0, 0), List.of(), List.of(), 2);
        }
        List<CapsuleSpec> fullSpecs = buildCapsuleSpecs(false);
        CapsuleLayout full = packCapsule(fullSpecs, font, leftStart, canvasHeight, maxCapsuleWidth, 5, 2, 6, false);
        if (full != null) {
            return full;
        }
        List<CapsuleSpec> compactSpecs = buildCapsuleSpecs(true);
        CapsuleLayout compact = packCapsule(
            compactSpecs,
            font,
            leftStart,
            canvasHeight,
            maxCapsuleWidth,
            3,
            2,
            5,
            false
        );
        if (compact != null) {
            return compact;
        }
        return Objects.requireNonNull(
            packCapsule(compactSpecs, font, leftStart, canvasHeight, maxCapsuleWidth, 2, 1, 3, true)
        );
    }

    private List<CapsuleSpec> buildCapsuleSpecs(boolean compact) {
        FlowViewMode view = currentViewMode();
        DagLayoutMode activeLayout = currentLayoutMode();
        String dirShort = switch (activeLayout) {
            case horizontalLr -> "LR";
            case verticalTb -> "TB";
            case horizontalRl -> "RL";
            case verticalBt -> "BT";
            case systemSwimlane -> "Lane";
        };
        int zoomPct = Math.round(viewport.zoom() * 100.0f);
        Component menuLabel = compact
                ? Component.literal(dirShort)
                : Component.literal(dirShort + " \u00b7 " + zoomPct + "%");
        return List.of(
            new CapsuleSpec(
                CapsuleAction.viewDag,
                compact ? Component.translatable("cirrus.ui.workbench.flow.tab_flow") : CirrusLangs.Workbench.Flow.dag.get(),
                view == FlowViewMode.spatialDag,
                0
            ),
            new CapsuleSpec(
                CapsuleAction.viewLedger,
                compact ? Component.translatable("cirrus.ui.workbench.flow.tab_ledger") : CirrusLangs.Workbench.Flow.ledger.get(),
                view == FlowViewMode.preparationLedger,
                0
            ),
            new CapsuleSpec(
                CapsuleAction.viewChecklist,
                compact ? Component.translatable("cirrus.ui.workbench.flow.tab_list") : CirrusLangs.Workbench.Flow.checklist.get(),
                view == FlowViewMode.executionChecklist,
                0
            ),
            new CapsuleSpec(CapsuleAction.viewMenu, menuLabel, viewSettingsPopover != null, 1)
        );
    }

    private @Nullable CapsuleLayout packCapsule(
        List<CapsuleSpec> specs,
        @Nullable Font font,
        int leftStart,
        int canvasHeight,
        int maxCapsuleWidth,
        int pad,
        int gap,
        int groupGap,
        boolean forceFit
    ) {
        int[] widths = new int[specs.size()];
        int outerPad = Math.max(3, pad);
        int total = outerPad * 2;
        int prevGroup = -1;
        for (int index = 0; index < specs.size(); index++) {
            CapsuleSpec spec = specs.get(index);
            if (prevGroup >= 0) {
                total += spec.group() != prevGroup ? groupGap : gap;
            }
            int extraCaret = spec.action() == CapsuleAction.viewMenu ? 10 : 0;
            widths[index] = Math.max(18, measureChipText(font, spec.label()) + pad * 2 + extraCaret);
            total += widths[index];
            prevGroup = spec.group();
        }
        if (total > maxCapsuleWidth) {
            if (!forceFit) {
                return null;
            }
            int fixedOverhead = total;
            for (int chipWidth : widths) {
                fixedOverhead -= chipWidth;
            }
            int availableForChips = Math.max(specs.size() * 10, maxCapsuleWidth - fixedOverhead);
            int sum = Math.max(1, total - fixedOverhead);
            total = fixedOverhead;
            for (int index = 0; index < widths.length; index++) {
                widths[index] = Math.max(10, (int) Math.floor(widths[index] * (availableForChips / (double) sum)));
                total += widths[index];
            }
            while (total > maxCapsuleWidth) {
                int widest = -1;
                for (int index = 0; index < widths.length; index++) {
                    if (widths[index] > 10 && (widest < 0 || widths[index] > widths[widest])) {
                        widest = index;
                    }
                }
                if (widest < 0) {
                    break;
                }
                widths[widest]--;
                total--;
            }
        }
        int boxWidth = Math.min(maxCapsuleWidth, total);
        int boxX = leftStart;
        int boxY = capsuleInset;
        int chipY = boxY + (capsuleHeight - capsuleChipHeight) / 2;
        int cursor = boxX + outerPad;
        List<CapsuleChip> chips = new ArrayList<>(specs.size());
        List<Integer> dividers = new ArrayList<>(2);
        prevGroup = -1;
        for (int index = 0; index < specs.size(); index++) {
            CapsuleSpec spec = specs.get(index);
            if (prevGroup >= 0) {
                if (spec.group() != prevGroup) {
                    dividers.add(cursor + groupGap / 2);
                    cursor += groupGap;
                } else {
                    cursor += gap;
                }
            }
            int chipWidth = Math.min(widths[index], Math.max(0, boxX + boxWidth - outerPad - cursor));
            if (chipWidth <= 0) {
                break;
            }
            chips.add(
                new CapsuleChip(
                    new DagHitTester.RectF(cursor, chipY, chipWidth, capsuleChipHeight),
                    spec.action(),
                    spec.label(),
                    spec.active()
                )
            );
            cursor += chipWidth;
            prevGroup = spec.group();
        }
        return new CapsuleLayout(
            new Rect(boxX, boxY, boxWidth, capsuleHeight),
            List.copyOf(chips),
            List.copyOf(dividers),
            pad
        );
    }

    private final class ViewSettingsPopover extends Widget {
        private static final int pad = 8;
        private static final int btnH = 18;
        private static final int gap = 3;
        private final long openedAtNanos = System.nanoTime();

        private ViewSettingsPopover(int x, int y, int w, int h) {
            setInteractive(true);
            useStyle(positionAbsolute(), insetLeft(x), insetTop(y), sizeOf(w, h), UIStyles.zIndex(2400));
            onClickOutside(ignored -> {
                if (System.nanoTime() - openedAtNanos < 180_000_000L) {
                    return;
                }
                if (lifecycle().mounted()) {
                    scene().nextTick(SpatialDagCanvasWidget.this::closeViewSettingsPopover);
                } else {
                    closeViewSettingsPopover();
                }
            });
            onMouseClick((input, clickCount, clickCtx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                if (handleClick((int) local.x(), (int) local.y())) {
                    clickCtx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        private Rect[] rowRects(int y, int count) {
            int innerW = Math.max(40, width() - pad * 2);
            int each = Math.max(16, (innerW - gap * (count - 1)) / count);
            Rect[] rects = new Rect[count];
            int cx = pad;
            for (int i = 0; i < count; i++) {
                int w = i == count - 1 ? Math.max(16, pad + innerW - cx) : each;
                rects[i] = new Rect(cx, y, w, btnH);
                cx += w + gap;
            }
            return rects;
        }

        private boolean handleClick(int lx, int ly) {
            SpatialDagHost dagHost = host;
            DagLayoutMode[] layouts = {DagLayoutMode.horizontalLr, DagLayoutMode.verticalTb, DagLayoutMode.horizontalRl,
                    DagLayoutMode.verticalBt, DagLayoutMode.systemSwimlane};
            Rect[] r1 = rowRects(19, layouts.length);
            for (int i = 0; i < layouts.length; i++) {
                if (r1[i].contains(lx, ly)) {
                    if (dagHost != null) {
                        dagHost.onSetLayoutMode(layouts[i]);
                    }
                    layoutDirty = true;
                    return true;
                }
            }
            DagEdgeStyle[] edges = {DagEdgeStyle.orthogonal, DagEdgeStyle.straight, DagEdgeStyle.curved};
            Rect[] r2 = rowRects(55, edges.length);
            for (int i = 0; i < edges.length; i++) {
                if (r2[i].contains(lx, ly)) {
                    setEdgeStyle(edges[i]);
                    return true;
                }
            }
            ScrollNavigationMode[] navs = {ScrollNavigationMode.auto, ScrollNavigationMode.trackpadPan,
                    ScrollNavigationMode.mouseZoom};
            Rect[] r3 = rowRects(91, navs.length);
            for (int i = 0; i < navs.length; i++) {
                if (r3[i].contains(lx, ly)) {
                    setScrollNavigationMode(navs[i]);
                    return true;
                }
            }
            Rect[] r4 = rowRects(127, 3);
            if (r4[0].contains(lx, ly)) {
                setMinimapUserVisible(!minimapUserVisible);
                return true;
            }
            if (r4[1].contains(lx, ly)) {
                setLocatorUserVisible(!locatorUserVisible);
                return true;
            }
            if (r4[2].contains(lx, ly)) {
                SessionTabState state = resolveActiveTabState();
                if (state != null) {
                    boolean next = !state.guidedPauseEnabled();
                    state.setGuidedPauseEnabled(next);
                    if (next) {
                        state.setGuidedPauseDismissed(false);
                    }
                }
                return true;
            }
            Rect[] r5 = rowRects(157, 3);
            if (r5[0].contains(lx, ly)) {
                fitToView();
                closeViewSettingsPopover();
                return true;
            }
            if (r5[1].contains(lx, ly)) {
                DagViewport target = new DagViewport(viewport.camX(), viewport.camY(), viewport.zoom());
                target.zoomAt(
                    SpatialDagCanvasWidget.this.width() * 0.5,
                    SpatialDagCanvasWidget.this.height() * 0.5,
                    1.0 / Math.max(0.01, viewport.zoom())
                );
                animateCameraTo(target.camX(), target.camY(), 1.0f);
                return true;
            }
            if (r5[2].contains(lx, ly)) {
                clearManualOffsets();
                closeViewSettingsPopover();
                return true;
            }
            Rect[] r6 = rowRects(184, 1);
            if (r6[0].contains(lx, ly)) {
                resetTabPlanAndRules();
                return true;
            }
            return false;
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            if (width() <= 0 || height() <= 0) {
                return;
            }
            CirrusPalette p = palette();
            canvas.shadow(0, 0, width(), height(), 2f, 4f, 10f, p.dropShadow());
            OreUiPaint.popover(canvas, 0, 0, width(), height(), p);

            ChromeText.draw(canvas, Component.translatable("cirrus.ui.workbench.flow.direction_label"), pad, 7, p.textMuted());
            DagLayoutMode activeLayout = currentLayoutMode();
            String[] dirLabels = {"LR", "TB", "RL", "BT", "Lane"};
            DagLayoutMode[] layouts = {DagLayoutMode.horizontalLr, DagLayoutMode.verticalTb, DagLayoutMode.horizontalRl,
                    DagLayoutMode.verticalBt, DagLayoutMode.systemSwimlane};
            Rect[] r1 = rowRects(19, layouts.length);
            for (int i = 0; i < layouts.length; i++) {
                drawOpt(canvas, r1[i], dirLabels[i], activeLayout == layouts[i], false, mouseX, mouseY, p);
            }

            ChromeText.draw(canvas, Component.translatable("cirrus.ui.workbench.flow.conduit_style_label"), pad, 43, p.textMuted());
            String[] edgeLabels = {
                    Component.translatable("cirrus.ui.workbench.flow.menu.edge_ortho").getString(),
                    Component.translatable("cirrus.ui.workbench.flow.menu.edge_straight").getString(),
                    Component.translatable("cirrus.ui.workbench.flow.menu.edge_curved").getString()
            };
            DagEdgeStyle[] edges = {DagEdgeStyle.orthogonal, DagEdgeStyle.straight, DagEdgeStyle.curved};
            Rect[] r2 = rowRects(55, edges.length);
            for (int i = 0; i < edges.length; i++) {
                drawOpt(canvas, r2[i], edgeLabels[i], edgeStyle == edges[i], false, mouseX, mouseY, p);
            }

            ChromeText.draw(
                canvas,
                Component.translatable(isMacOs() ? "cirrus.ui.workbench.flow.menu.scroll_macos" : "cirrus.ui.workbench.flow.menu.scroll_nav"),
                pad,
                79,
                p.textMuted()
            );
            String[] navLabels = {
                    Component.translatable("cirrus.ui.workbench.flow.menu.nav_auto").getString(),
                    Component.translatable("cirrus.ui.workbench.flow.menu.nav_trackpad").getString(),
                    Component.translatable("cirrus.ui.workbench.flow.menu.nav_mouse").getString()
            };
            ScrollNavigationMode[] navs = {ScrollNavigationMode.auto, ScrollNavigationMode.trackpadPan,
                    ScrollNavigationMode.mouseZoom};
            Rect[] r3 = rowRects(91, navs.length);
            for (int i = 0; i < navs.length; i++) {
                drawOpt(canvas, r3[i], navLabels[i], scrollNavMode == navs[i], false, mouseX, mouseY, p);
            }

            ChromeText.draw(canvas, Component.translatable("cirrus.ui.workbench.flow.menu.overlays"), pad, 115, p.textMuted());
            Rect[] r4 = rowRects(127, 3);
            SessionTabState state = resolveActiveTabState();
            boolean guidedOn = state == null || state.guidedPauseEnabled();
            drawOpt(
                canvas,
                r4[0],
                Component.translatable(minimapUserVisible ? "cirrus.ui.workbench.flow.menu.map_on" : "cirrus.ui.workbench.flow.menu.map_off").getString(),
                minimapUserVisible,
                false,
                mouseX,
                mouseY,
                p
            );
            drawOpt(
                canvas,
                r4[1],
                Component.translatable(locatorUserVisible ? "cirrus.ui.workbench.flow.menu.ruler_on" : "cirrus.ui.workbench.flow.menu.ruler_off").getString(),
                locatorUserVisible,
                false,
                mouseX,
                mouseY,
                p
            );
            drawOpt(
                canvas,
                r4[2],
                Component.translatable(guidedOn ? "cirrus.ui.workbench.flow.menu.pause_on" : "cirrus.ui.workbench.flow.menu.pause_off").getString(),
                guidedOn,
                false,
                mouseX,
                mouseY,
                p
            );

            canvas.fill(pad, 151, Math.max(0, width() - pad * 2), 1, OreUiPaint.cardDivider(p));
            Rect[] r5 = rowRects(157, 3);
            drawOpt(canvas, r5[0], Component.translatable("cirrus.ui.workbench.flow.menu.fit").getString(), false, false, mouseX, mouseY, p);
            drawOpt(canvas, r5[1], "100%", Math.abs(viewport.zoom() - 1.0f) < 0.03f, false, mouseX, mouseY, p);
            drawOpt(canvas, r5[2], Component.translatable("cirrus.ui.workbench.flow.menu.reset_pos").getString(), false, false, mouseX, mouseY, p);

            Rect[] r6 = rowRects(184, 1);
            drawOpt(canvas, r6[0], Component.translatable("cirrus.ui.workbench.flow.menu.reset_tab").getString(), false, true, mouseX, mouseY, p);
        }

        private void drawOpt(
            SceneCanvas canvas,
            Rect rect,
            String label,
            boolean active,
            boolean danger,
            int mouseX,
            int mouseY,
            CirrusPalette p
        ) {
            boolean hover = rect.contains(mouseX, mouseY);
            if (active) {
                OreUiPaint.selectedToggle(canvas, rect.x(), rect.y(), rect.width(), rect.height(), p, hover);
            } else {
                OreUiPaint.raisedButton(
                    canvas,
                    rect.x(),
                    rect.y(),
                    rect.width(),
                    rect.height(),
                    p,
                    false,
                    hover,
                    false,
                    false
                );
                if (danger) {
                    canvas.strokeRect(rect.x(), rect.y(), rect.width(), rect.height(), p.ruleHardBan(), 1);
                }
            }
            Component comp = ChromeText.fit(canvas, Component.literal(label), Math.max(8, rect.width() - 6));
            int tx = rect.x() + Math.max(3, (rect.width() - ChromeText.width(canvas, comp)) / 2);
            int ink = danger ? p.ruleHardBan() : active ? p.focusRing() : hover ? p.textPrimary() : p.textSecondary();
            ChromeText.draw(
                canvas,
                comp,
                tx,
                active
                        ? ChromeText.centeredY(rect.y(), rect.height(), canvas)
                        : ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
                ink
            );
        }
    }

    private static int measureChipText(@Nullable Font font, Component label) {
        String text = label == null ? "" : label.getString();
        if (text.isEmpty()) {
            return 0;
        }
        if (font != null) {
            return font.width(text);
        }
        int width = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            width += (script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) ? 9 : 6;
            i += Character.charCount(cp);
        }
        return width;
    }

    private static @Nullable Font safeMinecraftFont() {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            return minecraft == null ? null : minecraft.font;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private FlowViewMode currentViewMode() {
        SpatialDagHost dagHost = host;
        return dagHost == null ? FlowViewMode.spatialDag : dagHost.snapshot().flowViewMode();
    }

    private DagLayoutMode currentLayoutMode() {
        SpatialDagHost dagHost = host;
        return dagHost == null ? DagLayoutMode.horizontalLr : dagHost.snapshot().dagLayoutMode();
    }

    //endregion

    //region helpers

    private CirrusPalette palette() {
        SpatialDagHost dagHost = host;
        return dagHost == null ? CirrusPalette.obsidianBlueprint : dagHost.palette();
    }

    static boolean isUpstreamTracedEdge(
        boolean tracingActive,
        DagSelectionMath.TraceSets trace,
        @Nullable String outerFocusId,
        DagEdgeRoute edge
    ) {
        if (!tracingActive) {
            return false;
        }
        return trace.upstream().contains(edge.fromStepId())
                && (trace.upstream().contains(edge.toStepId())
                        || (outerFocusId != null && outerFocusId.equals(edge.toStepId())));
    }

    static boolean isDownstreamTracedEdge(
        boolean tracingActive,
        DagSelectionMath.TraceSets trace,
        @Nullable String outerFocusId,
        DagEdgeRoute edge
    ) {
        if (!tracingActive) {
            return false;
        }
        return (trace.downstream().contains(edge.fromStepId())
                || (outerFocusId != null && outerFocusId.equals(edge.fromStepId())))
                && trace.downstream().contains(edge.toStepId());
    }

    private static @Nullable String cycleParentOf(@Nullable String stepId) {
        if (stepId == null) {
            return null;
        }
        int slash = stepId.indexOf('/');
        return slash > 0 ? stepId.substring(0, slash) : null;
    }

    @Nullable
    String activeTraceFocusId() {
        String highlightedStepId = effectiveHoveredStepIdForHighlight();
        DagEdgeRoute highlightedEdge = effectiveHoveredEdgeForHighlight();
        // When hovering an internal cycle edge inside an expanded loop, the enclosing loop box also
        // contains the pointer; let the specific internal edge own the trace focus instead of the whole loop.
        if (highlightedEdge != null
                && highlightedEdge.kind().isCycleInternal()
                && cycleParentOf(highlightedStepId) == null) {
            return null;
        }
        if (highlightedStepId != null) {
            return highlightedStepId;
        }
        if (highlightedEdge != null) {
            return null;
        }
        if (lockedTraceStepId != null) {
            return lockedTraceStepId;
        }
        return null;
    }

    private void pruneLockedTrace(PlanDagLayoutResult result) {
        if (lockedTraceStepId != null && !stepIdsOf(result).contains(lockedTraceStepId)) {
            lockedTraceStepId = null;
            traceFocus = "";
        }
        if (lockedTraceEdge != null) {
            DagEdgeRoute matched = null;
            for (DagEdgeRoute edge : result.edges()) {
                if (sameEdge(lockedTraceEdge, edge)) {
                    matched = edge;
                    break;
                }
            }
            if (matched != null) {
                lockedTraceEdge = matched;
            } else {
                lockedTraceEdge = null;
                traceFocus = "";
            }
        }
    }

    static DagSelectionMath.TraceSets computeCycleAwareTraceSets(
        @Nullable String focusId,
        @Nullable DagEdgeRoute hoveredEdge,
        List<DagEdgeRoute> edges,
        Set<String> allIds
    ) {
        if (focusId != null) {
            String parentLoop = cycleParentOf(focusId);
            if (parentLoop != null) {
                List<DagEdgeRoute> outerEdges = new ArrayList<>(edges.size());
                Set<String> directUp = new TreeSet<>();
                Set<String> directDown = new TreeSet<>();
                for (DagEdgeRoute e : edges) {
                    if (e.kind().isCycleInternal()) {
                        if (e.toStepId().equals(focusId)) {
                            directUp.add(e.fromStepId());
                        }
                        if (e.fromStepId().equals(focusId)) {
                            directDown.add(e.toStepId());
                        }
                    } else {
                        outerEdges.add(e);
                    }
                }
                DagSelectionMath.TraceSets outer = DagSelectionMath.traceSets(parentLoop, outerEdges, allIds);
                Set<String> up = new TreeSet<>(outer.upstream());
                up.addAll(directUp);
                Set<String> down = new TreeSet<>(outer.downstream());
                down.addAll(directDown);
                Set<String> unrelated = new TreeSet<>(allIds);
                unrelated.remove(focusId);
                unrelated.removeAll(up);
                unrelated.removeAll(down);
                return new DagSelectionMath.TraceSets(up, down, unrelated);
            }
            return DagSelectionMath.traceSets(focusId, edges, allIds);
        }
        if (hoveredEdge != null) {
            if (hoveredEdge.kind().isCycleInternal()) {
                String parentLoop = cycleParentOf(hoveredEdge.fromStepId());
                if (parentLoop == null) {
                    parentLoop = cycleParentOf(hoveredEdge.toStepId());
                }
                Set<String> up = new TreeSet<>();
                Set<String> down = new TreeSet<>();
                if (parentLoop != null) {
                    List<DagEdgeRoute> outerEdges = new ArrayList<>(edges.size());
                    for (DagEdgeRoute e : edges) {
                        if (!e.kind().isCycleInternal()) {
                            outerEdges.add(e);
                        }
                    }
                    DagSelectionMath.TraceSets outer = DagSelectionMath.traceSets(parentLoop, outerEdges, allIds);
                    up.addAll(outer.upstream());
                    down.addAll(outer.downstream());
                }
                up.add(hoveredEdge.fromStepId());
                down.add(hoveredEdge.toStepId());
                Set<String> unrelated = new TreeSet<>(allIds);
                unrelated.removeAll(up);
                unrelated.removeAll(down);
                return new DagSelectionMath.TraceSets(up, down, unrelated);
            }
            DagSelectionMath.TraceSets fromTrace = DagSelectionMath
                    .traceSets(hoveredEdge.fromStepId(), edges, allIds);
            DagSelectionMath.TraceSets toTrace = DagSelectionMath
                    .traceSets(hoveredEdge.toStepId(), edges, allIds);
            Set<String> up = new TreeSet<>(fromTrace.upstream());
            up.add(hoveredEdge.fromStepId());
            Set<String> down = new TreeSet<>(toTrace.downstream());
            down.add(hoveredEdge.toStepId());
            Set<String> unrelated = new TreeSet<>(allIds);
            unrelated.removeAll(up);
            unrelated.removeAll(down);
            return new DagSelectionMath.TraceSets(up, down, unrelated);
        }
        return new DagSelectionMath.TraceSets(Set.of(), Set.of(), Set.of());
    }

    private DagSelectionMath.TraceSets traceSets(PlanDagLayoutResult result) {
        String focus = activeTraceFocusId();
        if (focus != null) {
            String key = "step|" + focus + "|" + layoutSignature;
            if (!key.equals(traceFocus)) {
                traceSets = computeCycleAwareTraceSets(focus, null, result.edges(), stepIdsOf(result));
                traceFocus = key;
            }
            return traceSets;
        }
        DagEdgeRoute highlightedEdge = activeHighlightedEdge();
        if (highlightedEdge != null) {
            String key = "edge|" + highlightedEdge.fromStepId() + "->" + highlightedEdge.toStepId() + "|"
                    + highlightedEdge.kind() + "|" + layoutSignature;
            if (!key.equals(traceFocus)) {
                traceSets = computeCycleAwareTraceSets(null, highlightedEdge, result.edges(), stepIdsOf(result));
                traceFocus = key;
            }
            return traceSets;
        }
        return new DagSelectionMath.TraceSets(Set.of(), Set.of(), Set.of());
    }

    private static Set<String> stepIdsOf(PlanDagLayoutResult result) {
        Set<String> ids = new TreeSet<>();
        for (DagNodeBox node : result.nodes()) {
            ids.add(node.stepId());
            for (DagNodeBox inner : node.innerLoopNodes()) {
                ids.add(inner.stepId());
            }
        }
        return ids;
    }

    private @Nullable DagNodeBox nodeAtLocal(double localX, double localY) {
        float[] world = viewport.screenToWorld((float) localX, (float) localY);
        PlanDagLayoutResult result = dagLayoutInternal();
        return activeSpatialIndex(result).nodeAt(world[0], world[1]);
    }

    private void applyAlign(DagSelectionMath.AlignKind kind) {
        Map<String, FloatPos> offsets = DagSelectionMath.alignOffsets(actionBar.selection(), kind);
        if (offsets.isEmpty()) {
            return;
        }
        SpatialDagHost dagHost = host;
        if (dagHost != null) {
            for (Map.Entry<String, FloatPos> entry : offsets.entrySet()) {
                dagHost.onNodeMoved(entry.getKey(), entry.getValue());
            }
        }
        layoutDirty = true;
    }

    //endregion

    private static final class EmptyRecipeGraph implements CompiledRecipeGraph {

        private static final EmptyRecipeGraph instance = new EmptyRecipeGraph();

        @Override
        public long catalogVersion() {
            return 0L;
        }

        @Override
        public SystemAdmission admissionOf(Namespace systemId) {
            return SystemAdmission.enabled;
        }

        @Override
        public List<CompiledRecipe> producersOf(StackKey output) {
            return List.of();
        }

        @Override
        public List<CompiledRecipe> consumersOf(StackKey input) {
            return List.of();
        }

        @Override
        public List<CompiledCycleMacro> cycleMacrosProducing(StackKey output) {
            return List.of();
        }

        @Override
        public Optional<CompiledRecipe> recipeByCompactId(int compactId) {
            return Optional.empty();
        }

        @Override
        public Optional<CompiledRecipe> recipeByKey(CompiledRecipeKey key) {
            return Optional.empty();
        }

        @Override
        public Set<StackKey> allProducibleResources() {
            return Set.of();
        }

        @Override
        public SccTopology sccTopology() {
            return new SccTopology() {
                @Override
                public int sccIdOf(StackKey resource) {
                    return 0;
                }

                @Override
                public int sccSize(int sccId) {
                    return 0;
                }

                @Override
                public boolean isInNonTrivialScc(StackKey resource) {
                    return false;
                }

                @Override
                public Set<StackKey> membersOfScc(int sccId) {
                    return Set.of();
                }

                @Override
                public int largestSccSize() {
                    return 0;
                }
            };
        }

        @Override
        public GraphCompilationStats stats() {
            return new GraphCompilationStats(0, 0, 0, 0, 0, 0, 0, 0);
        }
    }
}
