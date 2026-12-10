package dev.vfyjxf.cirrus.ui.workbench.chrome;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.database.CustomRecipeDatabase;
import dev.vfyjxf.cirrus.api.recipe.database.FileRecipeDatabaseRepository;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseWorkspace;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.widget.NumberInputWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.page.DatabasePage;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchBreakpoint;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellLayout;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellWidget;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.flow.ExecutionChecklistWidget;
import dev.vfyjxf.cirrus.ui.workbench.flow.FlowStageWidget;
import dev.vfyjxf.cirrus.ui.workbench.flow.PreparationLedgerWidget;
import dev.vfyjxf.cirrus.ui.workbench.flow.SpatialDagCanvasWidget;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.FlowViewMode;
import dev.vfyjxf.cirrus.ui.workbench.state.PaletteItem;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.SceneContext;
import dev.vfyjxf.cloudlib.api.ui.base.SceneHandle;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import dev.vfyjxf.cloudlib.api.ui.texture.ColorTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.ui.widget.TextFieldWidget;
import dev.vfyjxf.cloudlib.ui.widget.ToggleWidget;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignItemsCenter;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.background;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayFlex;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayNone;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexBasisPx;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexNoWrap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexRow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.gap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.padding;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

/**
 * Z2 top command dock: target slot, search preview, count, preset, live inventory, undo/redo, refine duration and send to execution.
 */
public class TopCommandDockWidget extends WidgetGroup<Widget> implements OreUiTooltipProvider {
    public static final int chipGap = 4;
    public static final int chipPad = 4;
    public static final int presetCellWidth = 34;
    public static final int previewRow = 14;
    public static final int previewWidth = 260;
    public static final int previewLimit = 5;

    private final WorkbenchShellContext shellContext;
    private final ChromeKeyRouter router;
    private final TextFieldWidget search;
    private final NumberInputWidget count;
    private final ToggleWidget liveStock;
    private final ChromeSlot targetSlot = new ChromeSlot();
    private final ChromeSlot databaseSlot = new ChromeSlot();
    private final ChromeSlot searchToggleSlot = new ChromeSlot();
    private final ChromeSlot presetSlot = new ChromeSlot();
    private final ChromeSlot undoSlot = new ChromeSlot();
    private final ChromeSlot redoSlot = new ChromeSlot();
    private final ChromeSlot elapsedSlot = new ChromeSlot();
    private final ChromeSlot sendSlot = new ChromeSlot();
    private final ChromeSlot moreSlot = new ChromeSlot();
    private final Runnable themeListener = this::syncThemeColors;

    private @Nullable WorkbenchBreakpoint appliedBreakpoint;
    private float appliedDockWidth;
    private float appliedDockHeight;
    private static final long searchAnimDurationMillis = 160L;

    private boolean presetMenuOpen;
    private boolean searchExpanded;
    private boolean pressingSearchToggle;
    private boolean pressingSend;
    private boolean searchExpandedAtTogglePress;
    private long lastSearchBlurCollapseMillis;
    private float searchAnimStart;
    private float searchAnimProgress;
    private float searchAnimTarget;
    private long searchAnimStartMillis;
    private String activeSearchQuery = "";
    private List<String> matchedPlanStepIds = List.of();
    private int matchedPlanStepCursor;
    private boolean syncingCount;
    private @Nullable DatabaseSwitcherPopup databasePopup;

    public TopCommandDockWidget(WorkbenchShellContext context) {
        this.shellContext = Objects.requireNonNull(context, "context");
        this.router = new ChromeKeyRouter(context);
        WorkbenchShellLayout.Rect region = shellLayout().topDock();
        addStyleClass("workbench-topbar");
        defaultStyle(UIStyle.of(background(CirrusTextures.Workbench.cardSurface(context.theme()))));
        useStyle(
            positionAbsolute(),
            sizeOf(region.width(), region.height()),
            flexRow(),
            flexNoWrap(),
            alignItemsCenter(),
            gap(chipGap),
            padding(0, chipPad)
        );
        search = TextFieldWidget.create().setMaxLength(64)
                .setPlaceholder(Component.translatable("cirrus.ui.workbench.topbar.plan_search_placeholder").getString())
                .onTextChanged(this::setSearchQuery).onEnterPressed(text -> focusNextSearchMatch());
        search.onMouseClicked((input, clickCtx) -> {
            if (!input.isRightClick()) {
                return EventDispatch.pass;
            }
            if (!search.text().isEmpty()) {
                search.setText("");
                setSearchQuery("");
                CirrusUiSound.playClickSound();
            }
            clickCtx.consume();
            return EventDispatch.consumed;
        });
        search.onFocus(ignored -> updateSearchExpanded(true));
        search.onFocusLost(ignored -> {
            if (!pressingSearchToggle) {
                if (searchExpanded && search.text().isEmpty()) {
                    lastSearchBlurCollapseMillis = System.currentTimeMillis();
                }
                updateSearchExpanded(false);
            }
        });
        count = NumberInputWidget.create().setMinValue(1L).setScrollStep(1L).onValueChanged(this::onCountChanged);
        liveStock = ToggleWidget.create(loadConfiguredUseLiveStock()).onToggle(ignored -> toggleLiveStock());
        liveStock.onRender((canvas, mx, my, pt, self, ctx) -> {
            ctx.cancel();
            VisualTexture tex = liveStockTexture(liveStock.toggled(), liveStock.hovered());
            canvas.texture(tex, 0, 0, Math.max(0, liveStock.width()), Math.max(0, liveStock.height()));
        });

        addWidget(targetSlot);
        addWidget(databaseSlot);
        addWidget(searchToggleSlot);
        addWidget(search);
        addWidget(count);
        addWidget(presetSlot);
        addWidget(liveStock);
        addWidget(undoSlot);
        addWidget(redoSlot);
        addWidget(elapsedSlot);
        addWidget(sendSlot);
        addWidget(moreSlot);

        applyBreakpoint(shellContext.breakpoint(), Math.max(0f, region.width()), Math.max(0f, region.height()));
        syncThemeColors();
        syncControls();

        onLayout((widget, scope) -> applyBreakpoint(shellContext.breakpoint(), width(), height()));
        onMount((Scene scene, SceneContext sceneContext, SceneHandle handle) -> {
            shellContext.addListener(themeListener);
            syncThemeColors();
        });
        onUnmount(() -> {
            shellContext.removeListener(themeListener);
            closeDatabasePopup();
        });
        setClickGroup(this);
        onClickOutside(ignored -> {
            if (presetMenuOpen) {
                presetMenuOpen = false;
            }
            scheduleCloseDatabasePopup();
            if (searchExpanded && search.text().isEmpty() && !search.focused()) {
                collapseSearch();
            }
        });
        onMouseClicked((input, clickCtx) -> {
            if (input.isLeftClick()) {
                var local = input.mouseRelative(this);
                pressingSend = hits(sendSlot, local.x(), local.y());
                if (hits(searchToggleSlot, local.x(), local.y())) {
                    pressingSearchToggle = true;
                    searchExpandedAtTogglePress = searchExpanded;
                    clickCtx.consume();
                    return EventDispatch.consumed;
                }
            }
            pressingSearchToggle = false;
            return EventDispatch.pass;
        });
        onMouseReleased((input, ctx) -> {
            pressingSend = false;
            return EventDispatch.pass;
        });
        onMouseLeave((mx, my, ctx) -> pressingSend = false);
        onMouseClick((input, clickCount, context1) -> {
            var local = input.mouseRelative(this);
            if (databasePopup != null && !hits(databaseSlot, local.x(), local.y())) {
                closeDatabasePopup();
            }
            if (presetMenuOpen) {
                List<StrategyPreset> presets = availablePresets();
                int cell = presetCellAt(local.x(), local.y());
                if (cell >= 0 && cell < presets.size()) {
                    selectPreset(presets.get(cell));
                    context1.consume();
                    return EventDispatch.consumed;
                }
                presetMenuOpen = false;
            }
            if (!input.isLeftClick()) {
                if (hits(presetSlot, local.x(), local.y()) && openWeights()) {
                    context1.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (hits(targetSlot, local.x(), local.y())) {
                openBasket();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(databaseSlot, local.x(), local.y())) {
                toggleDatabaseMenu();
                CirrusUiSound.playClickSound();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(searchToggleSlot, local.x(), local.y())) {
                boolean recentlyCollapsedByBlur = lastSearchBlurCollapseMillis > 0L
                        && (System.currentTimeMillis() - lastSearchBlurCollapseMillis) < 250L;
                boolean shouldCollapse = (pressingSearchToggle ? searchExpandedAtTogglePress : searchExpanded)
                        || recentlyCollapsedByBlur;
                pressingSearchToggle = false;
                lastSearchBlurCollapseMillis = 0L;
                if (shouldCollapse) {
                    collapseSearch();
                    if (lifecycle().mounted() && search.focused()) {
                        scene().requestUnfocus(search);
                    }
                } else {
                    toggleSearchExpanded();
                }
                CirrusUiSound.playClickSound();
                context1.consume();
                return EventDispatch.consumed;
            }
            pressingSearchToggle = false;
            if (hits(presetSlot, local.x(), local.y())) {
                togglePresetMenu();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(undoSlot, local.x(), local.y())) {
                undo();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(redoSlot, local.x(), local.y())) {
                redo();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(sendSlot, local.x(), local.y())) {
                sendToExecution();
                context1.consume();
                return EventDispatch.consumed;
            }
            if (hits(moreSlot, local.x(), local.y())) {
                more();
                context1.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    //region layout

    public void toggleSearchExpanded() {
        if (searchExpanded) {
            collapseSearch();
        } else {
            searchExpanded = true;
            startSearchAnimation(1f);
            applySlotStyles(
                appliedBreakpoint != null ? appliedBreakpoint : shellContext.breakpoint(),
                appliedDockWidth > 0f ? appliedDockWidth : width(),
                appliedDockHeight > 0f ? appliedDockHeight : height()
            );
            if (lifecycle().mounted()) {
                scene().requestFocus(search);
            }
        }
    }

    public void collapseSearch() {
        if (!searchExpanded && search.text().isEmpty() && searchAnimProgress <= 0.001f) {
            return;
        }
        searchExpanded = false;
        if (!search.text().isEmpty()) {
            search.setText("");
        }
        activeSearchQuery = "";
        matchedPlanStepIds = List.of();
        matchedPlanStepCursor = 0;
        clearAllTabSearches();
        startSearchAnimation(0f);
        applySlotStyles(
            appliedBreakpoint != null ? appliedBreakpoint : shellContext.breakpoint(),
            appliedDockWidth > 0f ? appliedDockWidth : width(),
            appliedDockHeight > 0f ? appliedDockHeight : height()
        );
    }

    private void updateSearchExpanded(boolean focused) {
        boolean next = focused || !search.text().isEmpty();
        if (next == searchExpanded) {
            return;
        }
        searchExpanded = next;
        startSearchAnimation(next ? 1f : 0f);
        applySlotStyles(
            appliedBreakpoint != null ? appliedBreakpoint : shellContext.breakpoint(),
            appliedDockWidth > 0f ? appliedDockWidth : width(),
            appliedDockHeight > 0f ? appliedDockHeight : height()
        );
    }

    private void startSearchAnimation(float target) {
        searchAnimTarget = target;
        if (!lifecycle().mounted() || ChromeMotion.reducedMotion()) {
            searchAnimStart = target;
            searchAnimProgress = target;
            return;
        }
        searchAnimStart = searchAnimProgress;
        searchAnimStartMillis = System.currentTimeMillis();
    }

    private void stepSearchAnimation() {
        if (Math.abs(searchAnimProgress - searchAnimTarget) <= 0.001f) {
            return;
        }
        long elapsed = Math.max(0L, System.currentTimeMillis() - searchAnimStartMillis);
        float t = ChromeMotion.cubicOutProgress(elapsed, searchAnimDurationMillis, ChromeMotion.reducedMotion());
        float next = searchAnimStart + (searchAnimTarget - searchAnimStart) * t;
        if (Math.abs(next - searchAnimTarget) <= 0.005f || t >= 1f) {
            next = searchAnimTarget;
        }
        if (Math.abs(next - searchAnimProgress) > 0.001f) {
            searchAnimProgress = next;
            applySlotStyles(
                appliedBreakpoint != null ? appliedBreakpoint : shellContext.breakpoint(),
                appliedDockWidth > 0f ? appliedDockWidth : width(),
                appliedDockHeight > 0f ? appliedDockHeight : height()
            );
        }
    }

    private void applyBreakpoint(WorkbenchBreakpoint breakpoint, float measuredWidth, float measuredHeight) {
        if (breakpoint == null
                || (breakpoint == appliedBreakpoint
                        && (measuredWidth <= 0f || Math.abs(measuredWidth - appliedDockWidth) < 1f)
                        && (measuredHeight <= 0f || measuredHeight == appliedDockHeight))) {
            return;
        }
        boolean same = breakpoint == appliedBreakpoint;
        appliedBreakpoint = breakpoint;
        if (measuredWidth > 0f) {
            appliedDockWidth = measuredWidth;
        }
        if (measuredHeight > 0f) {
            appliedDockHeight = measuredHeight;
        }
        applySlotStyles(breakpoint, appliedDockWidth, appliedDockHeight);
        if (!same) {
            presetMenuOpen = false;
        }
    }

    private void applySlotStyles(WorkbenchBreakpoint breakpoint, float measuredWidth, float measuredHeight) {
        boolean compact = breakpoint == WorkbenchBreakpoint.compact;
        boolean standard = breakpoint == WorkbenchBreakpoint.standard;
        float dockWidth = measuredWidth > 0f ? measuredWidth : (compact ? 380f : (standard ? 560f : 720f));
        float availW = Math.max(60f, dockWidth - chipPad * 2f);
        boolean expanded = !compact && availW >= 260f && (searchExpanded || !search.text().isEmpty());
        float anim = !compact && availW >= 260f ? Math.max(0f, Math.min(1f, searchAnimProgress)) : 0f;
        if (expanded && anim <= 0f && (!lifecycle().mounted() || ChromeMotion.reducedMotion())) {
            anim = 1f;
            searchAnimProgress = 1f;
            searchAnimTarget = 1f;
        }
        float dockHeight = measuredHeight > 0f ? measuredHeight : breakpoint.topDockHeight();
        int chipHeight = Math.max(14, Math.min(20, Math.round(dockHeight) - 6));

        boolean showDatabase = !compact && availW >= 260f;
        boolean showSearchToggle = !compact && availW >= 220f;
        boolean showSearchInput = showSearchToggle && (expanded || anim > 0.01f);
        boolean showPreset = !compact && availW >= 340f;
        boolean showSecondary = !compact && !(standard && (expanded || anim > 0.1f)) && availW >= 460f;
        boolean showElapsed = false;
        boolean compactSend = compact || availW < 390f;

        float moreW = 18f;
        float searchToggleW = showSearchToggle ? 18f : 0f;
        float dbBaseW = availW >= 540f ? 74f : 64f;
        float dbExpandedW = 60f;
        float dbW = showDatabase ? (dbBaseW + (dbExpandedW - dbBaseW) * anim) : 0f;
        float countW = compact || availW < 300f ? 36f : 44f;
        float presetW = showPreset ? (availW < 420f ? 54f : 68f) : 0f;
        float liveW = showSecondary ? liveStockToggleWidth : 0f;
        float undoW = showSecondary ? 18f : 0f;
        float redoW = showSecondary ? 18f : 0f;
        float elapsedW = showElapsed ? 50f : 0f;
        float sendW = compactSend ? 24f : (availW < 500f ? 84f : (standard && expanded ? 90f : 108f));

        int visibleCount = 4
                + (showDatabase ? 1 : 0)
                + (showSearchToggle ? 1 : 0)
                + (showSearchInput ? 1 : 0)
                + (showPreset ? 1 : 0)
                + (showSecondary ? 3 : 0)
                + (showElapsed ? 1 : 0);
        float fixedNonTarget = dbW
                + searchToggleW
                + countW
                + presetW
                + liveW
                + undoW
                + redoW
                + elapsedW
                + sendW
                + moreW
                + Math.max(0, visibleCount - 1) * chipGap;
        float remainingForTargetAndSearch = Math.max(48f, availW - fixedNonTarget);

        float preferredTarget = compact ? 84f : (standard ? (expanded ? 96f : 124f) : 148f);
        float targetW;
        if (showSearchInput) {
            float minSearch = 92f;
            targetW = Math.max(54f, Math.min(preferredTarget, remainingForTargetAndSearch - minSearch));
            if (targetW + minSearch > remainingForTargetAndSearch) {
                targetW = Math.max(44f, remainingForTargetAndSearch * 0.45f);
            }
        } else {
            targetW = Math.max(54f, Math.min(preferredTarget + 36f, remainingForTargetAndSearch));
        }

        targetSlot.useStyle(displayFlex(), widthOf(targetW), heightOf(chipHeight), flexShrink(1), minWidth(0));
        databaseSlot.useStyle(
            showDatabase ? displayFlex() : displayNone(),
            widthOf(dbW),
            heightOf(chipHeight),
            flexShrink(0)
        );
        databaseSlot.setVisible(showDatabase);
        searchToggleSlot.useStyle(
            showSearchToggle ? displayFlex() : displayNone(),
            widthOf(searchToggleW),
            heightOf(chipHeight),
            flexShrink(0)
        );
        searchToggleSlot.setVisible(showSearchToggle);
        if (!showSearchInput) {
            search.useStyle(displayNone());
        } else if (anim >= 0.995f) {
            search.useStyle(
                displayFlex(),
                heightOf(chipHeight),
                minWidth(64),
                flexGrow(1),
                flexShrink(1),
                flexBasisPx(0f)
            );
        } else {
            float fullSearchW = Math.max(64f, remainingForTargetAndSearch - targetW);
            float animW = Math.max(4f, fullSearchW * anim);
            search.useStyle(
                displayFlex(),
                widthOf(animW),
                heightOf(chipHeight),
                minWidth(0),
                flexGrow(0),
                flexShrink(0)
            );
        }
        search.setVisible(showSearchInput);
        count.useStyle(sizeOf(countW, Math.min(chipHeight, 16f)), flexShrink(0));
        presetSlot.useStyle(
            showPreset ? displayFlex() : displayNone(),
            widthOf(presetW),
            heightOf(chipHeight),
            flexShrink(0)
        );
        presetSlot.setVisible(showPreset);
        liveStock.useStyle(
            showSecondary ? displayFlex() : displayNone(),
            sizeOf(liveStockToggleWidth, liveStockToggleHeight),
            flexShrink(0),
            background(VisualTexture.empty)
        );
        liveStock.setVisible(showSecondary);
        undoSlot.useStyle(
            showSecondary ? displayFlex() : displayNone(),
            widthOf(18f),
            heightOf(chipHeight),
            flexShrink(0)
        );
        undoSlot.setVisible(showSecondary);
        redoSlot.useStyle(
            showSecondary ? displayFlex() : displayNone(),
            widthOf(18f),
            heightOf(chipHeight),
            flexShrink(0)
        );
        redoSlot.setVisible(showSecondary);
        elapsedSlot.useStyle(
            showElapsed ? displayFlex() : displayNone(),
            widthOf(elapsedW),
            heightOf(chipHeight),
            flexShrink(0)
        );
        elapsedSlot.setVisible(showElapsed);
        sendSlot.useStyle(widthOf(sendW), heightOf(chipHeight), flexShrink(0));
        moreSlot.useStyle(widthOf(moreW), heightOf(chipHeight), flexShrink(0));
    }

    public TextFieldWidget searchField() {
        return search;
    }

    public ToggleWidget liveStockToggle() {
        return liveStock;
    }

    public Rect slotRect(Widget slot) {
        return new Rect(slot.posX(), slot.posY(), Math.max(0, slot.width()), Math.max(0, slot.height()));
    }

    public Rect targetSlotRect() {
        return slotRect(targetSlot);
    }

    public Rect searchRect() {
        return slotRect(search);
    }

    public Rect presetSlotRect() {
        return slotRect(presetSlot);
    }

    public Rect undoSlotRect() {
        return slotRect(undoSlot);
    }

    public Rect redoSlotRect() {
        return slotRect(redoSlot);
    }

    public Rect elapsedSlotRect() {
        return slotRect(elapsedSlot);
    }

    public Rect sendSlotRect() {
        return slotRect(sendSlot);
    }

    public Rect moreSlotRect() {
        return slotRect(moreSlot);
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (presetMenuOpen) {
            List<StrategyPreset> presets = availablePresets();
            int cell = presetCellAt(localX, localY);
            if (cell >= 0 && cell < presets.size()) {
                return buildPresetTooltip(presets.get(cell), true);
            }
        }
        if (databaseSlot.visible() && hits(databaseSlot, localX, localY)) {
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.database_title"))
                    .badge(activeDatabaseLabel(), OreUiRichTooltip.Tone.accent)
                    .text(Component.translatable("cirrus.ui.workbench.topbar.database_desc"), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        if (searchToggleSlot.visible() && hits(searchToggleSlot, localX, localY)) {
            OreUiRichTooltip.Builder b = OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.plan_search_title"))
                    .text(Component.translatable("cirrus.ui.workbench.topbar.plan_search_desc"), OreUiRichTooltip.Tone.secondary);
            if (!matchedPlanStepIds.isEmpty()) {
                b.badge(Component.translatable("cirrus.ui.workbench.topbar.plan_search_matches", matchedPlanStepIds.size()), OreUiRichTooltip.Tone.positive);
            }
            return b.build();
        }
        if (hits(targetSlot, localX, localY)) {
            WorkbenchUiSnapshot snapshot = shellContext.activeSnapshot();
            List<TargetDemand> targets = snapshot.targets();
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.basket_title")).badge(
                Component.translatable("cirrus.ui.workbench.topbar.targets_badge", targets.size()),
                OreUiRichTooltip.Tone.accent
            );
            if (!targets.isEmpty()) {
                builder.icon(targets.get(0).resource());
                List<OreUiRichTooltip.ItemEntry> rows = new ArrayList<>(targets.size());
                for (TargetDemand demand : targets) {
                    rows.add(
                        OreUiRichTooltip.ItemEntry.of(
                            demand.resource(),
                            CoPilotPaint.resourceName(demand.resource()),
                            Component.literal("\u00d7" + ChromeText.abbreviated(demand.amount())),
                            OreUiRichTooltip.Tone.primary
                        )
                    );
                }
                builder.itemList(Component.translatable("cirrus.ui.workbench.topbar.demands"), rows, 5);
            } else {
                builder.text(Component.translatable("cirrus.ui.workbench.topbar.no_targets"), OreUiRichTooltip.Tone.muted);
            }
            builder.footer(Component.translatable("cirrus.ui.workbench.topbar.basket_footer"));
            return builder.build();
        }
        if (hits(presetSlot, localX, localY)) {
            PlanningProfile prof = shellContext.activeSnapshot().profile();
            return buildPresetTooltip(
                new StrategyPreset(ChromeProfiles.balancedPresetId, prof.presetName(), prof.strategy()),
                false
            );
        }
        if (hits(liveStock, localX, localY)) {
            boolean enabled = liveStock.toggled();
            return OreUiRichTooltip.builder(CirrusLangs.Workbench.Topbar.liveStock.get())
                    .badge(
                        Component.translatable(enabled ? "cirrus.ui.workbench.topbar.on_badge" : "cirrus.ui.workbench.topbar.off_badge"),
                        enabled ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.muted
                    )
                    .text(
                        enabled
                                ? CirrusLangs.Workbench.Topbar.liveStockOnDesc.get()
                                : CirrusLangs.Workbench.Topbar.liveStockOffDesc.get(),
                        OreUiRichTooltip.Tone.secondary
                    ).footer(CirrusLangs.Workbench.Topbar.liveStockFooter.get().getString()).build();
        }
        if (hits(undoSlot, localX, localY)) {
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.undo_title"))
                    .badge("CTRL+Z", canUndo() ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.muted)
                    .text(
                        Component.translatable(canUndo() ? "cirrus.ui.workbench.topbar.undo_desc" : "cirrus.ui.workbench.topbar.undo_empty"),
                        OreUiRichTooltip.Tone.secondary
                    ).build();
        }
        if (hits(redoSlot, localX, localY)) {
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.redo_title"))
                    .badge("CTRL+Y", canRedo() ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.muted)
                    .text(
                        Component.translatable(canRedo() ? "cirrus.ui.workbench.topbar.redo_desc" : "cirrus.ui.workbench.topbar.redo_empty"),
                        OreUiRichTooltip.Tone.secondary
                    ).build();
        }
        if (hits(sendSlot, localX, localY)) {
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.topbar.send_title"))
                    .badge(Component.translatable("cirrus.ui.workbench.topbar.send_badge"), OreUiRichTooltip.Tone.positive)
                    .text(
                        Component.translatable("cirrus.ui.workbench.topbar.send_desc"),
                        OreUiRichTooltip.Tone.secondary
                    ).build();
        }
        return null;
    }

    private OreUiRichTooltip buildPresetTooltip(StrategyPreset preset, boolean fromExpandedCell) {
        StrategyConfig cfg = fromExpandedCell
                ? preset.config()
                : shellContext.activeSnapshot().profile().strategy();
        CostWeights weights = fromExpandedCell
                ? CostWeights.fromStrategy(cfg)
                : shellContext.activeSnapshot().profile().weights();
        double sum = Math.max(
            1e-6,
            weights.humanActiveWeight()
                    + weights.passiveWaitWeight()
                    + weights.machineSetupWeight()
                    + weights.materialScarcityWeight()
                    + weights.cognitiveFrictionWeight()
        );
        String name = preset.displayName();
        return OreUiRichTooltip.builder(fromExpandedCell ? name : "Strategy Config")
                .badge(fromExpandedCell ? "PRESET" : name, OreUiRichTooltip.Tone.costC)
                .meter(
                    "Material Weight",
                    weights.materialScarcityWeight() / sum,
                    CoPilotPaint.decimal(cfg.materialWeight(), 2),
                    OreUiRichTooltip.Tone.costS
                )
                .meter(
                    "Channel Setup",
                    weights.machineSetupWeight() / sum,
                    CoPilotPaint.decimal(cfg.newChannelSetupWeight(), 2),
                    OreUiRichTooltip.Tone.costK
                )
                .meter(
                    "Step Weight",
                    weights.cognitiveFrictionWeight() / sum,
                    CoPilotPaint.decimal(cfg.stepWeight(), 2),
                    OreUiRichTooltip.Tone.costC
                )
                .text(
                    Component.literal(
                        "Build New: " + (cfg.allowBuildNewChannels() ? "ON" : "OFF")
                                + " · Exotic: " + (cfg.allowExoticTransmutation() ? "ON" : "OFF")
                                + " · Pause Gap: " + Math.round(cfg.closeCostRatioThreshold() * 100.0) + "%"
                    ),
                    OreUiRichTooltip.Tone.secondary
                )
                .footer(
                    fromExpandedCell
                            ? "Click to apply this strategy preset"
                            : "Click to switch preset · Right-click to customize strategy"
                ).build();
    }

    public List<StrategyPreset> availablePresets() {
        return ChromeProfiles.availablePresets();
    }

    public List<Rect> presetCells() {
        List<StrategyPreset> presets = availablePresets();
        List<Rect> cells = new ArrayList<>(presets.size());
        int y = Math.max(0, (height() - 16) / 2);
        int x = Math.max(chipPad, width() - chipPad - presets.size() * presetCellWidth);
        for (int index = 0; index < presets.size(); index++) {
            cells.add(new Rect(x + index * presetCellWidth, y, presetCellWidth - 1, 16));
        }
        return cells;
    }

    public int presetCellAt(double localX, double localY) {
        List<Rect> cells = presetCells();
        for (int index = 0; index < cells.size(); index++) {
            Rect rect = cells.get(index);
            if (localX >= rect.x() && localX < rect.right() && localY >= rect.y() && localY < rect.bottom()) {
                return index;
            }
        }
        return -1;
    }

    private static boolean hits(Widget slot, double localX, double localY) {
        int width = slot.width();
        int height = slot.height();
        return width > 0
                && height > 0
                && localX >= slot.posX()
                && localX < slot.posX() + width
                && localY >= slot.posY()
                && localY < slot.posY() + height;
    }

    //endregion

    //region interactions

    public boolean openBasket() {
        TargetBasketPopoverWidget basket = ChromeLookup.find(this, TargetBasketPopoverWidget.class);
        if (basket == null) {
            return false;
        }
        if (!basket.isOpen() && shellContext instanceof WorkbenchShellWidget shell) {
            shell.closeTransientOverlays(basket);
        }
        basket.toggle();
        return true;
    }

    public boolean openWeights() {
        ProfileWeightsPopoverWidget weights = ChromeLookup.find(this, ProfileWeightsPopoverWidget.class);
        if (weights == null) {
            return false;
        }
        if (!weights.isOpen() && shellContext instanceof WorkbenchShellWidget shell) {
            shell.closeTransientOverlays(weights);
        }
        weights.toggle();
        return true;
    }

    public boolean selectPreset(@Nullable StrategyPreset preset) {
        PlannerWorkbenchController controller = shellContext.activeController();
        presetMenuOpen = false;
        if (controller == null || preset == null) {
            return false;
        }
        controller.setProfile(ChromeProfiles.forStrategyPreset(preset, shellContext.activeSnapshot().profile()));
        return true;
    }

    public boolean selectPresetById(@Nullable String presetId) {
        return selectPreset(ChromeProfiles.findPresetById(presetId));
    }

    public void togglePresetMenu() {
        boolean opening = !presetMenuOpen;
        if (opening && shellContext instanceof WorkbenchShellWidget shell) {
            shell.closeTransientOverlays(this);
        }
        presetMenuOpen = opening;
    }

    public void closePresetMenu() {
        presetMenuOpen = false;
    }

    public boolean presetMenuOpen() {
        return presetMenuOpen;
    }

    public String currentPresetId() {
        return shellContext.activeSnapshot().profile().profileId();
    }

    public boolean toggleLiveStock() {
        PlannerWorkbenchController controller = shellContext.activeController();
        boolean next = !shellContext.activeSnapshot().useLiveStock();
        liveStock.setToggled(next);
        persistConfiguredUseLiveStock(next);
        CirrusUiSound.playClickSound();
        if (controller == null) {
            return false;
        }
        controller.setUseLiveStock(next);
        return true;
    }

    public static final int liveStockToggleWidth = 50;
    public static final int liveStockToggleHeight = 22;

    private VisualTexture liveStockTexture(boolean enabled, boolean hovered) {
        ImageTexture raw = enabled
                ? (hovered ? CirrusTextures.Icon.Workbench.liveStockOnHover : CirrusTextures.Icon.Workbench.liveStockOn)
                : (hovered
                        ? CirrusTextures.Icon.Workbench.liveStockOffHover
                        : CirrusTextures.Icon.Workbench.liveStockOff);
        return CirrusThemeIcons.resolve(raw, shellContext.theme());
    }

    private static boolean loadConfiguredUseLiveStock() {
        try {
            return ExecutionOverlayClientConfig.workbenchUseLiveStock();
        } catch (RuntimeException | LinkageError ignored) {
            return ExecutionOverlayClientConfig.workbenchUseLiveStockDefault;
        }
    }

    private static void persistConfiguredUseLiveStock(boolean enabled) {
        try {
            ExecutionOverlayClientConfig.setWorkbenchUseLiveStock(enabled);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit tests run without a loaded NeoForge ModConfigSpec.
        }
    }

    public boolean undo() {
        return router.undo();
    }

    public boolean redo() {
        return router.redo();
    }

    public boolean canUndo() {
        return shellContext.activeSnapshot().canUndo();
    }

    public boolean canRedo() {
        return shellContext.activeSnapshot().canRedo();
    }

    public long elapsedMillis() {
        var result = shellContext.activeSnapshot().result();
        return result == null ? 0L : result.diagnostics().elapsedMillis();
    }

    public boolean sendToExecution() {
        WorkbenchUiSnapshot snapshot = shellContext.activeSnapshot();
        if (snapshot.selectedPlan().isEmpty()) {
            shellContext.toast(CirrusLangs.Workbench.Flow.bannerUnreachable.get());
            return false;
        }
        shellContext.sendActivePlanToExecution();
        return true;
    }

    public long primaryAmount() {
        List<TargetDemand> targets = shellContext.activeSnapshot().targets();
        return targets.isEmpty() ? 0L : targets.get(0).amount();
    }

    public boolean applyTargetAmount(long amount) {
        List<TargetDemand> targets = shellContext.activeSnapshot().targets();
        if (targets.isEmpty()) {
            return false;
        }
        PlannerWorkbenchController controller = shellContext.activeController();
        var primaryRecipe = controller != null ? controller.state().primaryRecipe() : null;
        shellContext.setTargets(ChromeTargets.withPrimaryAmount(targets, amount), primaryRecipe);
        return true;
    }

    private void onCountChanged(long value) {
        if (syncingCount) {
            return;
        }
        applyTargetAmount(value);
    }

    public List<PaletteItem> previewResults() {
        return List.of();
    }

    public List<PaletteItem> setSearchQuery(String query) {
        String text = query == null ? "" : query;
        activeSearchQuery = text;
        updatePlanSearchMatches(text);
        applySearchToActiveTab(text);
        updateSearchExpanded(search.focused());
        return List.of();
    }

    public void reapplySearchToActiveView() {
        applySearchToActiveTab(activeSearchQuery);
    }

    private FlowViewMode currentFlowViewMode() {
        if (lifecycle().mounted()) {
            FlowStageWidget stage = ChromeLookup.find(this, FlowStageWidget.class);
            if (stage != null) {
                return stage.currentView();
            }
        }
        FlowViewMode snapMode = shellContext.activeSnapshot().flowViewMode();
        return snapMode == null ? FlowViewMode.spatialDag : snapMode;
    }

    private void applySearchToActiveTab(String query) {
        if (!lifecycle().mounted()) {
            return;
        }
        String text = query == null ? "" : query;
        FlowViewMode mode = currentFlowViewMode();
        SpatialDagCanvasWidget canvas = ChromeLookup.find(this, SpatialDagCanvasWidget.class);
        PreparationLedgerWidget ledger = ChromeLookup.find(this, PreparationLedgerWidget.class);
        ExecutionChecklistWidget checklist = ChromeLookup.find(this, ExecutionChecklistWidget.class);
        if (mode == FlowViewMode.spatialDag) {
            if (canvas != null) {
                canvas.setSearchHighlightStepIds(text.isBlank() ? Set.of() : new LinkedHashSet<>(matchedPlanStepIds));
            }
        } else if (mode == FlowViewMode.preparationLedger) {
            if (canvas != null) {
                canvas.setSearchHighlightStepIds(Set.of());
            }
            if (ledger != null) {
                ledger.setQueryFromTopbar(text);
            }
        } else if (mode == FlowViewMode.executionChecklist) {
            if (canvas != null) {
                canvas.setSearchHighlightStepIds(Set.of());
            }
            if (checklist != null) {
                checklist.setSearchQuery(text);
            }
        }
    }

    private void clearAllTabSearches() {
        if (!lifecycle().mounted()) {
            return;
        }
        SpatialDagCanvasWidget canvas = ChromeLookup.find(this, SpatialDagCanvasWidget.class);
        if (canvas != null) {
            canvas.setSearchHighlightStepIds(Set.of());
        }
        PreparationLedgerWidget ledger = ChromeLookup.find(this, PreparationLedgerWidget.class);
        if (ledger != null) {
            ledger.setQueryFromTopbar("");
        }
        ExecutionChecklistWidget checklist = ChromeLookup.find(this, ExecutionChecklistWidget.class);
        if (checklist != null) {
            checklist.setSearchQuery("");
        }
    }

    public List<String> matchedPlanStepIds() {
        return matchedPlanStepIds;
    }

    private void updatePlanSearchMatches(String query) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            matchedPlanStepIds = List.of();
            matchedPlanStepCursor = 0;
            return;
        }
        ProductionPlan plan = shellContext.activeSnapshot().selectedPlan().orElse(null);
        if (plan == null) {
            matchedPlanStepIds = List.of();
            matchedPlanStepCursor = 0;
            return;
        }
        List<String> matches = new ArrayList<>();
        for (PlanStep step : plan.steps()) {
            if (matchesStep(step, needle)) {
                matches.add(step.stepId());
            }
        }
        matchedPlanStepIds = List.copyOf(matches);
        matchedPlanStepCursor = 0;
    }

    private boolean matchesStep(PlanStep step, String needle) {
        if (step.stepId().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        if (step instanceof CraftStep craft) {
            if (craft.recipeKey().toString().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
            if (craft.chosenMachine().isPresent()) {
                String machName = CoPilotPaint.machineName(craft.chosenMachine().get()).getString().toLowerCase(Locale.ROOT);
                if (machName.contains(needle)) {
                    return true;
                }
            }
            for (var binding : craft.slotBindings().values()) {
                if (matchesResource(binding.chosenResource(), needle)) {
                    return true;
                }
            }
            for (var cat : craft.catalystBindings().values()) {
                if (matchesResource(cat, needle)) {
                    return true;
                }
            }
            var graph = shellContext.activeGraph();
            if (graph != null) {
                var compiledOpt = graph.recipeByKey(craft.recipeKey());
                if (compiledOpt.isPresent()) {
                    for (var out : compiledOpt.get().outputs()) {
                        if (matchesResource(out.resource(), needle)) {
                            return true;
                        }
                    }
                }
            }
        } else if (step instanceof AcquireStep acquire) {
            return matchesResource(acquire.resource(), needle);
        } else if (step instanceof LinePullStep pull) {
            return matchesResource(pull.resource(), needle);
        } else if (step instanceof SetupLineStep setup) {
            return matchesResource(setup.targetOutput(), needle)
                    || CoPilotPaint.machineName(setup.primaryMachine()).getString().toLowerCase(Locale.ROOT).contains(needle);
        } else if (step instanceof ProvisionMachineStep provision) {
            String machName = CoPilotPaint.machineName(provision.machine()).getString().toLowerCase(Locale.ROOT);
            if (machName.contains(needle)) {
                return true;
            }
            if (provision.machine().contentKey().isPresent()
                    && matchesResource(provision.machine().contentKey().get(), needle)) {
                return true;
            }
        } else if (step instanceof ConvertStep convert) {
            if (convert.conversionRecipeKey().toString().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
            for (var binding : convert.slotBindings().values()) {
                if (matchesResource(binding.chosenResource(), needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesResource(StackKey key, String needle) {
        if (key.displayId().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        return CoPilotPaint.resourceName(key).getString().toLowerCase(Locale.ROOT).contains(needle);
    }

    private void applyPlanSearchHighlights(Set<String> stepIds) {
        if (!lifecycle().mounted()) {
            return;
        }
        SpatialDagCanvasWidget canvas = ChromeLookup.find(this, SpatialDagCanvasWidget.class);
        if (canvas != null) {
            canvas.setSearchHighlightStepIds(stepIds);
        }
    }

    public boolean focusNextSearchMatch() {
        FlowViewMode mode = currentFlowViewMode();
        if (mode != FlowViewMode.spatialDag) {
            applySearchToActiveTab(activeSearchQuery);
            return !activeSearchQuery.isBlank();
        }
        if (matchedPlanStepIds.isEmpty()) {
            return false;
        }
        String stepId = matchedPlanStepIds.get(Math.floorMod(matchedPlanStepCursor++, matchedPlanStepIds.size()));
        if (lifecycle().mounted()) {
            SpatialDagCanvasWidget canvas = ChromeLookup.find(this, SpatialDagCanvasWidget.class);
            if (canvas != null) {
                canvas.focusStep(stepId);
                return true;
            }
        }
        return true;
    }

    private static @Nullable FileRecipeDatabaseRepository databaseRepository() {
        try {
            Path root = DatabasePage.defaultRepositoryRoot();
            return new FileRecipeDatabaseRepository(root);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Component activeDatabaseLabel() {
        DatabasePage dbPage = lifecycle().mounted() ? ChromeLookup.find(this, DatabasePage.class) : null;
        if (dbPage != null) {
            CustomRecipeDatabase active = dbPage.activeDatabase();
            return active.builtin()
                    ? CirrusLangs.Calculator.Database.builtin.component()
                    : Component.literal(active.name());
        }
        FileRecipeDatabaseRepository repo = databaseRepository();
        if (repo != null) {
            CustomRecipeDatabase active = repo.loadWorkspace().activeDatabase();
            return active.builtin()
                    ? CirrusLangs.Calculator.Database.builtin.component()
                    : Component.literal(active.name());
        }
        return CirrusLangs.Calculator.Database.builtin.component();
    }

    public void toggleDatabaseMenu() {
        if (databasePopup != null) {
            closeDatabasePopup();
            return;
        }
        if (!lifecycle().mounted()) {
            return;
        }
        FileRecipeDatabaseRepository repo = databaseRepository();
        RecipeDatabaseWorkspace ws = repo != null
                ? repo.loadWorkspace()
                : new RecipeDatabaseWorkspace(List.of(CustomRecipeDatabase.builtinDatabase()), CustomRecipeDatabase.builtinId);
        DatabaseSwitcherPopup next = new DatabaseSwitcherPopup(
            shellContext::palette,
            ws.customDatabases(),
            ws.activeDatabaseId(),
            selectedId -> {
                if (repo != null) {
                    try {
                        repo.saveActiveDatabase(selectedId);
                    } catch (Exception ignored) {}
                }
                DatabasePage dbPage = ChromeLookup.find(this, DatabasePage.class);
                if (dbPage != null) {
                    dbPage.selectDatabase(selectedId);
                }
                CirrusUiSound.playClickSound();
                closeDatabasePopup();
            }
        );
        if (shellContext instanceof WorkbenchShellWidget shell) {
            shell.closeTransientOverlays(this);
        }
        boolean[] armed = {false};
        next.setClickGroup(next);
        next.onClickOutside(ctx -> {
            if (armed[0]) {
                scheduleCloseDatabasePopup();
            }
        });
        scene().nextTick(() -> armed[0] = true);
        Rect anchor = slotRect(databaseSlot);
        FloatPos anchorScene = localToScene(anchor.x(), anchor.bottom());
        int popupW = Math.max(108, anchor.width());
        int popupH = DatabaseSwitcherPopup.popupHeight(ws.customDatabases().size());
        int rootW = Math.max(popupW + 8, scene().root().width());
        int popupX = Math.max(4, Math.min(rootW - popupW - 4, (int) Math.round(anchorScene.x)));
        int popupY = Math.max(4, (int) Math.round(anchorScene.y) + 2);
        next.useStyle(positionAbsolute(), insetLeft(popupX), insetTop(popupY), sizeOf(popupW, popupH));
        addRootWidget(scene().root(), next);
        databasePopup = next;
    }

    public boolean databaseMenuOpen() {
        return databasePopup != null;
    }

    public void scheduleCloseDatabasePopup() {
        if (databasePopup == null) {
            return;
        }
        if (!lifecycle().mounted()) {
            closeDatabasePopup();
            return;
        }
        scene().nextTick(this::closeDatabasePopup);
    }

    public void closeDatabasePopup() {
        DatabaseSwitcherPopup active = databasePopup;
        databasePopup = null;
        if (active != null && active.parent() instanceof WidgetGroup<?> group) {
            group.remove(active);
        }
    }

    public boolean activatePreview(int index) {
        return activatePreview(index, false);
    }

    public boolean activatePreview(int index, boolean addToBasket) {
        shellContext.openCommandPalette();
        return false;
    }

    public boolean applyTarget(@Nullable StackKey resource, boolean addToBasket) {
        if (resource == null) {
            return false;
        }
        List<TargetDemand> current = shellContext.activeSnapshot().targets();
        List<TargetDemand> next = ChromeTargets.merged(current, resource, addToBasket);
        if (current.isEmpty() && !addToBasket && count.getValue() > 1L) {
            next = ChromeTargets.withPrimaryAmount(next, count.getValue());
        }
        shellContext.setTargets(next, null);
        return true;
    }

    public boolean more() {
        shellContext.openCommandPalette();
        return true;
    }

    public void syncControls() {
        syncCountFromSnapshot();
        liveStock.setToggled(shellContext.activeSnapshot().useLiveStock());
    }

    /** Writes the primary target amount into the count field without echoing it back as a user edit. */
    private void syncCountFromSnapshot() {
        long amount = primaryAmount();
        syncingCount = true;
        try {
            count.setValue(Math.max(1L, amount));
        } finally {
            syncingCount = false;
        }
    }

    private void syncThemeColors() {
        CirrusPalette palette = shellContext.palette();
        CirrusThemeTextures textures = CirrusThemeTextures.declared(shellContext.theme());
        search.setBackgroundTexture(textures.recessed()).setBorderTexture(new ColorTexture(0x00000000))
                .setTextColor(palette.textPrimary()).setPlaceholderColor(palette.textMuted());
        liveStock.useStyle(background(VisualTexture.empty));
        liveStock.setTextures(liveStockTexture(false, false), liveStockTexture(true, false)).setHoverTexture(null);
        syncControls();
    }

    public WorkbenchShellContext shellContext() {
        return shellContext;
    }

    //endregion

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        stepSearchAnimation();
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
        CirrusPalette palette = shellContext.palette();
        WorkbenchUiSnapshot snapshot = shellContext.activeSnapshot();
        int height = height();
        if (width() <= 0 || height <= 0) {
            return;
        }
        if (presetMenuOpen) {
            renderPresetCells(canvas, palette, mouseX, mouseY);
            return;
        }
        renderTargetSlot(canvas, palette, snapshot, mouseX, mouseY);
        renderDatabaseSlot(canvas, palette, mouseX, mouseY);
        renderSearchToggleSlot(canvas, palette, mouseX, mouseY);
        renderPresetChip(canvas, palette, mouseX, mouseY);
        renderUndoRedo(canvas, palette, snapshot, mouseX, mouseY);
        renderElapsed(canvas, palette);
        renderSend(canvas, palette, mouseX, mouseY);
        renderMore(canvas, palette, mouseX, mouseY);
    }

    private void renderTargetSlot(
        SceneCanvas canvas,
        CirrusPalette palette,
        WorkbenchUiSnapshot snapshot,
        int mouseX,
        int mouseY
    ) {
        Rect rect = targetSlotRect();
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            false,
            hovered,
            false,
            false
        );
        List<TargetDemand> targets = snapshot.targets();
        int innerTop = rect.y() + 2;
        int innerH = Math.max(10, rect.height() - 5);
        int iconDim = Math.min(12, Math.max(8, innerH - 2));
        int iconArea = 0;
        int iconY = innerTop + Math.max(0, (innerH - iconDim) / 2);
        if (!targets.isEmpty()) {
            ChromeButtons.drawMiniItem(canvas, targets.get(0).resource(), palette, rect.x() + 6, iconY, iconDim);
            iconArea = iconDim + 4;
            if (targets.size() > 1 && rect.width() >= 110) {
                ChromeButtons.drawMiniItem(
                    canvas,
                    targets.get(1).resource(),
                    palette,
                    rect.x() + 6 + iconDim + 2,
                    iconY,
                    iconDim
                );
                iconArea = iconDim * 2 + 6;
            }
        }
        Component label = targets.isEmpty()
                ? CirrusLangs.Workbench.Topbar.addTarget.get()
                : CoPilotPaint.resourceName(targets.get(0).resource());
        int chipW = targets.isEmpty()
                ? 0
                : targets.size() > 1
                        ? ChromeButtons.basketChipWidth(canvas, targets.size() - 1)
                        : ChromeButtons.countChipWidth(canvas, targets.get(0).amount());
        int badgeReserve = chipW > 0 ? chipW + 6 : 0;
        int textX = rect.x() + (iconArea > 0 ? iconArea + 6 : 6);
        ChromeText.drawFitted(
            canvas,
            label,
            textX,
            ChromeText.centeredY(innerTop, innerH, canvas),
            Math.max(0, rect.right() - textX - 5 - badgeReserve),
            palette.textPrimary()
        );
        if (!targets.isEmpty()) {
            int chipY = innerTop + Math.max(0, (innerH - 11) / 2);
            if (targets.size() > 1) {
                ChromeButtons.basketChip(canvas, targets.size() - 1, rect.right() - chipW - 5, chipY, palette);
            } else {
                ChromeButtons.countChip(
                    canvas,
                    targets.get(0).amount(),
                    rect.right() - chipW - 5,
                    chipY,
                    palette,
                    palette.focusRing(),
                    palette.focusRing()
                );
            }
        }
    }

    private void renderDatabaseSlot(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = slotRect(databaseSlot);
        if (!databaseSlot.visible() || rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        if (databasePopup != null) {
            OreUiPaint.selectedToggle(canvas, rect.x(), rect.y(), rect.width(), rect.height(), palette, hovered);
        } else {
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                false,
                hovered,
                false,
                false
            );
        }
        int faceH = rect.height() - (databasePopup != null ? 0 : 2);
        int ink = databasePopup != null
                ? OreUiPaint.selectedSoftTextColor(palette)
                : OreUiPaint.buttonTextColor(palette, hovered);
        ChromeText.drawFitted(
            canvas,
            activeDatabaseLabel(),
            rect.x() + 6,
            ChromeText.centeredY(rect.y(), faceH, canvas),
            Math.max(8, rect.width() - 20),
            ink
        );
        ChromeButtons.caretDown(
            canvas,
            rect.right() - 12,
            rect.y() + Math.max(2, (faceH - 4) / 2),
            ink
        );
    }

    private void renderSearchToggleSlot(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = slotRect(searchToggleSlot);
        if (!searchToggleSlot.visible() || rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        if (searchExpanded) {
            OreUiPaint.selectedToggle(canvas, rect.x(), rect.y(), rect.width(), rect.height(), palette, hovered);
        } else {
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                false,
                hovered,
                false,
                false
            );
        }
        boolean invertedHover = !searchExpanded && OreUiPaint.isInvertedHover(palette, hovered);
        ImageTexture rawSearch = searchExpanded && OreUiPaint.isDark(palette)
                ? CirrusTextures.Icon.searchSelected
                : CirrusTextures.Icon.search;
        ImageTexture searchIcon = CirrusThemeIcons.resolve(
            rawSearch,
            invertedHover ? WorkbenchThemeMode.obsidianBlueprint : shellContext.theme()
        );
        int ix = rect.x() + (rect.width() - searchIcon.width()) / 2;
        int iy = rect.y() + Math.max(0, (rect.height() - searchIcon.height()) / 2 + (searchExpanded ? 0 : -1));
        canvas.texture(searchIcon, ix, iy, searchIcon.width(), searchIcon.height());
    }

    private static final class DatabaseSwitcherPopup extends WidgetGroup<Widget> {
        private static final int headerH = 14;
        private static final int rowH = 16;
        private final Supplier<CirrusPalette> paletteSupplier;
        private final List<CustomRecipeDatabase> databases;
        private final String activeId;
        private final Consumer<String> onPick;

        static int popupHeight(int count) {
            return headerH + Math.max(1, count) * rowH + 4;
        }

        private DatabaseSwitcherPopup(
            Supplier<CirrusPalette> paletteSupplier,
            List<CustomRecipeDatabase> databases,
            String activeId,
            Consumer<String> onPick
        ) {
            this.paletteSupplier = paletteSupplier;
            this.databases = List.copyOf(databases);
            this.activeId = activeId;
            this.onPick = onPick;
            onMouseClick((input, clickCount, ctx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                int relY = (int) local.y() - headerH - 2;
                int idx = relY < 0 ? -1 : relY / rowH;
                if (idx >= 0 && idx < this.databases.size()) {
                    this.onPick.accept(this.databases.get(idx).id());
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette p = paletteSupplier.get();
            int w = width();
            int h = height();
            OreUiPaint.popover(canvas, 0, 0, w, h, p);
            OreUiPaint.headerBand(canvas, 1, 1, w - 2, headerH, p, false);
            ChromeText.drawFitted(
                canvas,
                Component.translatable("cirrus.ui.workbench.topbar.database_title"),
                5,
                ChromeText.centeredY(1, headerH, canvas),
                Math.max(12, w - 10),
                p.textSecondary()
            );
            int listTop = headerH + 2;
            int hoveredRow = (mouseX >= 1 && mouseX < w - 1 && mouseY >= listTop)
                    ? (mouseY - listTop) / rowH
                    : -1;
            for (int i = 0; i < databases.size(); i++) {
                CustomRecipeDatabase db = databases.get(i);
                int ry = listTop + i * rowH;
                boolean selected = db.id().equals(activeId);
                boolean rowHover = i == hoveredRow;
                if (selected) {
                    OreUiPaint.selectedSolid(canvas, 2, ry, w - 4, rowH - 1, p, rowHover);
                } else if (rowHover) {
                    OreUiPaint.raisedButton(canvas, 2, ry, w - 4, rowH - 1, p, false, true, false, false);
                }
                Component label = db.builtin()
                        ? CirrusLangs.Calculator.Database.builtin.component()
                        : Component.literal(db.name());
                ChromeText.drawFitted(
                    canvas,
                    label,
                    8,
                    ChromeText.centeredButtonY(ry, rowH - 1, canvas),
                    Math.max(12, w - 14),
                    selected ? OreUiPaint.selectedSolidTextColor(p) : OreUiPaint.buttonPrimaryTextColor(p, rowHover)
                );
            }
        }
    }

    private void renderPresetChip(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = presetSlotRect();
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            false,
            hovered,
            false,
            false
        );
        int barHeight = 2;
        int barY = rect.bottom() - barHeight - 4;
        int labelBandHeight = Math.max(8, barY - rect.y() - 2);
        ChromeText.drawFitted(
            canvas,
            CirrusLangs.Workbench.Topbar.preset.get(),
            rect.x() + 5,
            ChromeText.centeredY(rect.y() + 1, labelBandHeight, canvas),
            rect.width() - 10,
            OreUiPaint.buttonTextColor(palette, hovered)
        );
        renderWeightBar(
            canvas,
            palette,
            shellContext.activeSnapshot().profile().weights(),
            rect.x() + 5,
            barY,
            rect.width() - 10,
            barHeight
        );
    }

    private void renderPresetCells(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        List<StrategyPreset> presets = availablePresets();
        List<Rect> cells = presetCells();
        String currentId = currentPresetId();
        for (int index = 0; index < cells.size() && index < presets.size(); index++) {
            Rect rect = cells.get(index);
            StrategyPreset preset = presets.get(index);
            boolean active = preset.id().toString().equals(currentId)
                    || (preset.id().equals(ChromeProfiles.balancedPresetId)
                            && PlanningProfile.defaultPresetId.equals(currentId));
            boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
            ChromeButtons.plate(canvas, rect.x(), rect.y(), rect.width(), rect.height(), palette);
            if (active) {
                canvas.strokeRect(rect.x(), rect.y(), rect.width(), rect.height(), palette.focusRing(), 1);
            } else if (hovered) {
                canvas.fill(
                    rect.x() + 1,
                    rect.y() + 1,
                    rect.width() - 2,
                    rect.height() - 2,
                    palette.cardSurfaceHover()
                );
            }
            int barHeight = 2;
            int barY = rect.bottom() - barHeight - 1;
            ChromeText.drawFitted(
                canvas,
                Component.literal(preset.displayName()),
                rect.x() + 3,
                ChromeText.centeredY(rect.y() + 1, Math.max(8, barY - rect.y() - 2), canvas),
                Math.max(10, rect.width() - 6),
                palette.textPrimary()
            );
            renderWeightBar(
                canvas,
                palette,
                CostWeights.fromStrategy(preset.config()),
                rect.x() + 3,
                barY,
                rect.width() - 6,
                barHeight
            );
        }
    }

    private void renderWeightBar(
        SceneCanvas canvas,
        CirrusPalette palette,
        CostWeights weights,
        int x,
        int y,
        int width,
        int barHeight
    ) {
        int cellWidth = Math.max(1, width / ChromeProfiles.weightAxes);
        for (int axis = 0; axis < ChromeProfiles.weightAxes; axis++) {
            double weight = ChromeProfiles.axisWeight(weights, axis);
            int lit = Math.max(1, (int) Math.round(cellWidth * Math.min(1.0, weight / 4.0)));
            canvas.fill(x + axis * cellWidth, y, lit, barHeight, palette.costColor(axis));
        }
    }

    private void renderUndoRedo(
        SceneCanvas canvas,
        CirrusPalette palette,
        WorkbenchUiSnapshot snapshot,
        int mouseX,
        int mouseY
    ) {
        renderHistorySlot(
            canvas,
            palette,
            undoSlotRect(),
            CirrusTextures.Icon.Middle.arrowLeft,
            snapshot.canUndo(),
            mouseX,
            mouseY
        );
        renderHistorySlot(
            canvas,
            palette,
            redoSlotRect(),
            CirrusTextures.Icon.Middle.arrowRight,
            snapshot.canRedo(),
            mouseX,
            mouseY
        );
    }

    private void renderHistorySlot(
        SceneCanvas canvas,
        CirrusPalette palette,
        Rect rect,
        VisualTexture icon,
        boolean enabled,
        int mouseX,
        int mouseY
    ) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = enabled && ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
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
        int iconSize = 10;
        VisualTexture resolvedIcon = (enabled && OreUiPaint.isInvertedHover(palette, hovered) && icon instanceof ImageTexture img)
                ? CirrusThemeIcons.resolve(img, WorkbenchThemeMode.obsidianBlueprint)
                : icon;
        ChromeButtons.icon(
            canvas,
            resolvedIcon,
            rect.x() + Math.max(0, (rect.width() - iconSize) / 2),
            rect.y() + Math.max(0, (rect.height() - (enabled ? 2 : 0) - iconSize) / 2),
            iconSize,
            enabled ? 0xFFFFFFFF : OreUiPaint.withAlpha(0xFFFFFFFF, 0.35f),
            palette
        );
    }

    private void renderElapsed(SceneCanvas canvas, CirrusPalette palette) {
        Rect rect = elapsedSlotRect();
        if (rect.width() <= 0) {
            return;
        }
        long elapsed = elapsedMillis();
        boolean planning = shellContext.activeSnapshot().planningInFlight();
        Component label = Component.literal(elapsed + "ms");
        ChromeText.drawFitted(
            canvas,
            label,
            rect.x() + 8,
            ChromeText.centeredY(rect.y(), rect.height(), canvas),
            rect.width() - 10,
            planning ? palette.costH() : palette.textSecondary()
        );
        canvas.fill(
            rect.x() + 2,
            rect.y() + (rect.height() - 3) / 2,
            3,
            3,
            planning ? palette.costH() : palette.costS()
        );
    }

    private void renderSend(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = sendSlotRect();
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        boolean down = hovered && pressingSend;
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            down,
            hovered,
            true,
            false
        );
        int iconSize = 10;
        int iconX = rect.width() <= 40 ? rect.x() + Math.max(0, (rect.width() - iconSize) / 2) : rect.x() + 4;
        int shiftY = down ? 2 : 0;
        ChromeButtons.icon(
            canvas,
            CirrusThemeIcons.resolve(CirrusTextures.Icon.play, shellContext.theme()),
            iconX,
            rect.y() + Math.max(0, (rect.height() - iconSize) / 2) + shiftY,
            iconSize,
            palette.textOnAccent()
        );
        if (rect.width() > 40) {
            ChromeText.drawFitted(
                canvas,
                CirrusLangs.Workbench.Topbar.sendExecution.get(),
                rect.x() + 16,
                OreUiPaint.oreButtonTextY(rect.y(), rect.height(), down, canvas),
                rect.width() - 20,
                palette.textOnAccent()
            );
        }
    }

    private void renderMore(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = moreSlotRect();
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        boolean hovered = ChromeText.hit(mouseX, mouseY, rect.x(), rect.y(), rect.width(), rect.height());
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            false,
            hovered,
            false,
            false
        );
        int lineX = rect.x() + 4;
        int lineWidth = Math.max(2, rect.width() - 8);
        int topLine = rect.y() + Math.max(2, (rect.height() - 7) / 2);
        int moreInk = OreUiPaint.buttonTextColor(palette, hovered);
        for (int row = 0; row < 3; row++) {
            canvas.fill(lineX, topLine + row * 3, lineWidth, 1, moreInk);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addRootWidget(WidgetGroup<?> root, Widget widget) {
        ((WidgetGroup) root).addWidget(widget);
    }

    private WorkbenchShellLayout shellLayout() {
        return WorkbenchShellLayout.compute(
            shellContext.shellWidth(),
            shellContext.shellHeight(),
            shellContext.breakpoint(),
            shellContext.zenMode(),
            shellContext.leftDockWidth(),
            shellContext.rightDockWidth()
        );
    }
}
