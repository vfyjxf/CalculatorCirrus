package dev.vfyjxf.cirrus.ui.workbench.chrome;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellLayout;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellWidget;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.flow.StepNodeCardRenderer;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.state.CommandPaletteEngine;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.FlowViewMode;
import dev.vfyjxf.cirrus.ui.workbench.state.PaletteAction;
import dev.vfyjxf.cirrus.ui.workbench.state.PaletteItem;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.background;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

/**
 * Z6 global command & recipe spotlight: prefix filter chips, iconized search list, and a live right-hand recipe & decision preview pane.
 */
public class CommandPaletteOverlayWidget extends Widget implements OreUiTooltipProvider {
    public static final int queryLimit = 20;
    public static final int headerHeight = 28;
    public static final int rowHeight = 20;
    public static final int categoryRowHeight = 14;
    public static final int footerHeight = 18;
    public static final int iconSize = 12;
    public static final int pad = 10;
    public static final int scrimAlpha = 0x66;
    public static final int minPaletteHeight = headerHeight + rowHeight + footerHeight + pad;
    public static final long outsideClickGraceMillis = 120L;
    private static final int hubPreferredHeight = 276;

    public record Row(int itemIndex, @Nullable PaletteItem item, @Nullable String categoryKey) {}

    private final WorkbenchShellContext shellContext;
    private boolean open;
    private boolean listModeOverride;
    private String query = "";
    private List<PaletteItem> items = List.of();
    private int selected;
    private int scrollOffset;
    private int preferredHeight;
    private long openedAtMillis;
    private long clockOffsetMillis;
    private @Nullable Boolean reducedMotionOverride;
    private @Nullable Widget previousFocus;
    private @Nullable String pendingFocusStepId;
    private @Nullable String pendingPromptId;
    private @Nullable String lastDispatchedCommandId;
    private @Nullable Supplier<@Nullable CompiledRecipeGraph> graphSupplier;
    private @Nullable ChromeKeyRouter router;
    private final List<ModeChipHit> modeChipHits = new ArrayList<>();
    private final List<PreviewActionHit> previewActionHits = new ArrayList<>();

    private record ModeChipHit(Rect rect, String prefix) {}

    private record PreviewActionHit(Rect rect, Runnable action) {}

    public CommandPaletteOverlayWidget(WorkbenchShellContext context) {
        this.shellContext = Objects.requireNonNull(context, "context");
        WorkbenchShellLayout.Rect region = shellLayout().commandPalette();
        this.preferredHeight = Math.max(minPaletteHeight, Math.round(region.height()));
        addStyleClass("workbench-palette");
        defaultStyle(UIStyle.of(background(CirrusTextures.Workbench.dockIsland(context.theme()))));
        useStyle(positionAbsolute(), sizeOf(region.width(), region.height()));
        setInteractive(true);
        setFocusable(true);
        setVisible(false);
        setClickGroup(this);
        onClickOutside(ignored -> dismissOnOutsideClick());
        onMount((scene, sceneContext, handle) -> {
            if (open) {
                scene.requestFocus(this);
            }
        });
        onKeyPressed((input, context1) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            if (!handleKeyPressed(input.key().getValue(), input.isCtrlDown(), input.isShiftDown())) {
                return EventDispatch.pass;
            }
            context1.consume();
            return EventDispatch.consumed;
        });
        onCharTyped((codePoint, modifiers, context1) -> {
            if (!open || Character.isISOControl(codePoint)) {
                return EventDispatch.pass;
            }
            appendQueryChar(codePoint);
            context1.consume();
            return EventDispatch.consumed;
        });
        onMouseClicked((input, context1) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            context1.consume();
            return EventDispatch.consumed;
        });
        onMouseClick((input, clickCount, context1) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            var local = input.mouseRelative(this);
            if (input.isRightClick()) {
                if (local.y() < headerHeight) {
                    if (!query.isEmpty()) {
                        setQueryText("");
                        CirrusUiSound.playClickSound();
                    }
                    context1.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            for (ModeChipHit chip : modeChipHits) {
                if (chip.rect().contains(local.x(), local.y())) {
                    listModeOverride = true;
                    setQueryText(chip.prefix());
                    CirrusUiSound.playClickSound();
                    context1.consume();
                    return EventDispatch.consumed;
                }
            }
            for (PreviewActionHit hit : previewActionHits) {
                if (hit.rect().contains(local.x(), local.y())) {
                    hit.action().run();
                    CirrusUiSound.playClickSound();
                    context1.consume();
                    return EventDispatch.consumed;
                }
            }
            if (isQuickHubMode()) {
                return EventDispatch.consumed;
            }
            int itemIndex = itemIndexAt(local.x(), local.y());
            if (itemIndex < 0) {
                return EventDispatch.pass;
            }
            select(itemIndex);
            activateSelected(input.isShiftDown());
            context1.consume();
            return EventDispatch.consumed;
        });
    }

    //region state

    public void open() {
        if (open) {
            return;
        }
        open = true;
        listModeOverride = false;
        openedAtMillis = clock();
        setVisible(true);
        query = "";
        selected = 0;
        scrollOffset = 0;
        refresh();
        if (lifecycle().mounted()) {
            previousFocus = scene().focusingWidget();
            scene().requestFocus(this);
        }
    }

    public void close() {
        if (!open) {
            return;
        }
        open = false;
        setVisible(false);
        WorkbenchShellLayout.Rect region = shellLayout().commandPalette();
        if (region.height() > 0f) {
            preferredHeight = Math.round(region.height());
            useStyle(heightOf(region.height()));
        }
        if (!lifecycle().mounted()) {
            previousFocus = null;
            return;
        }
        Widget restore = previousFocus;
        previousFocus = null;
        if (restore != null && restore.lifecycle().mounted()) {
            scene().requestFocus(restore);
        } else {
            scene().clearFocus();
        }
    }

    public boolean isOpen() {
        return open;
    }

    public String queryText() {
        return query;
    }

    public void setQueryText(String text) {
        query = text == null ? "" : text;
        if (!query.isEmpty()) {
            listModeOverride = true;
        }
        selected = 0;
        scrollOffset = 0;
        refresh();
    }

    public void appendQueryChar(char codePoint) {
        listModeOverride = true;
        setQueryText(query + codePoint);
    }

    public void deleteLastChar() {
        if (query.isEmpty()) {
            if (listModeOverride) {
                listModeOverride = false;
                refresh();
            }
            return;
        }
        String next = query.substring(0, query.length() - 1);
        if (next.isEmpty()) {
            listModeOverride = false;
        }
        setQueryText(next);
    }

    public void refresh() {
        items = CommandPaletteEngine.query(query, shellContext.activeSnapshot(), graph(), queryLimit);
        if (items.isEmpty()) {
            selected = 0;
            scrollOffset = 0;
        } else {
            selected = Math.max(0, Math.min(selected, items.size() - 1));
            scrollOffset = Math.max(0, Math.min(scrollOffset, selected));
        }
        if (open) {
            updateDynamicHeight();
        }
    }

    public int preferredHeight() {
        return preferredHeight;
    }

    public CommandPaletteOverlayWidget reducedMotion(@Nullable Boolean reducedMotion) {
        this.reducedMotionOverride = reducedMotion;
        return this;
    }

    public float appearProgress(long nowMillis) {
        if (!open) {
            return 0f;
        }
        boolean reduced = reducedMotionOverride != null ? reducedMotionOverride : ChromeMotion.reducedMotion();
        return ChromeMotion.cubicOutProgress(nowMillis - openedAtMillis, ChromeMotion.overlayAppearMillis, reduced);
    }

    public long clock() {
        return System.currentTimeMillis() + clockOffsetMillis;
    }

    public void advanceClock(long deltaMillis) {
        if (deltaMillis > 0L) {
            clockOffsetMillis += deltaMillis;
        }
    }

    private void dismissOnOutsideClick() {
        if (open && clock() - openedAtMillis >= outsideClickGraceMillis) {
            close();
        }
    }

    private int maxRegionHeight() {
        float regionHeight = shellLayout().commandPalette().height();
        if (regionHeight > 0f) {
            return Math.round(regionHeight);
        }
        return height() > 0 ? height() : Math.round(WorkbenchShellLayout.paletteHeight);
    }

    private void updateDynamicHeight() {
        int maxHeight = Math.max(minPaletteHeight, maxRegionHeight());
        if (query.isEmpty() && !listModeOverride) {
            int hubH = Math.max(minPaletteHeight, Math.min(maxHeight, hubPreferredHeight));
            preferredHeight = hubH;
            useStyle(heightOf(hubH));
            return;
        }
        int contentHeight;
        if (items.isEmpty()) {
            contentHeight = rowHeight + pad;
        } else {
            int maxContent = Math.max(rowHeight, maxHeight - headerHeight - footerHeight);
            int sum = 0;
            String lastCategory = null;
            for (PaletteItem item : items) {
                if (!item.categoryKey().equals(lastCategory)) {
                    if (sum + categoryRowHeight > maxContent) {
                        break;
                    }
                    sum += categoryRowHeight;
                    lastCategory = item.categoryKey();
                }
                if (sum + rowHeight > maxContent) {
                    break;
                }
                sum += rowHeight;
            }
            contentHeight = Math.max(rowHeight, sum);
        }
        int computed = Math.max(minPaletteHeight, Math.min(maxHeight, headerHeight + contentHeight + footerHeight + 6));
        preferredHeight = computed;
        useStyle(heightOf(computed));
    }

    public List<PaletteItem> results() {
        return items;
    }

    public int selectedIndex() {
        return selected;
    }

    public @Nullable PaletteItem highlightedItem() {
        if (selected < 0 || selected >= items.size()) {
            return null;
        }
        return items.get(selected);
    }

    public int scrollOffset() {
        return scrollOffset;
    }

    public void select(int index) {
        if (items.isEmpty()) {
            selected = 0;
            return;
        }
        selected = Math.max(0, Math.min(index, items.size() - 1));
        int capacity = itemCapacity();
        if (selected < scrollOffset) {
            scrollOffset = selected;
        } else if (selected >= scrollOffset + capacity) {
            scrollOffset = Math.max(0, selected - capacity + 1);
        }
    }

    public void moveSelection(int delta) {
        if (items.isEmpty()) {
            return;
        }
        if (query.isEmpty() && !listModeOverride) {
            listModeOverride = true;
            updateDynamicHeight();
        }
        int size = items.size();
        select(((selected + delta) % size + size) % size);
    }

    public @Nullable Supplier<@Nullable CompiledRecipeGraph> graphSupplier() {
        return graphSupplier;
    }

    public CommandPaletteOverlayWidget graphSupplier(@Nullable Supplier<@Nullable CompiledRecipeGraph> supplier) {
        this.graphSupplier = supplier;
        refresh();
        return this;
    }

    public CommandPaletteOverlayWidget router(@Nullable ChromeKeyRouter router) {
        this.router = router;
        return this;
    }

    public @Nullable String pendingFocusStepId() {
        return pendingFocusStepId;
    }

    public @Nullable String pendingPromptId() {
        return pendingPromptId;
    }

    public @Nullable String lastDispatchedCommandId() {
        return lastDispatchedCommandId;
    }

    public WorkbenchShellContext shellContext() {
        return shellContext;
    }

    //endregion

    //region keys

    public boolean handleKeyPressed(int keyCode, boolean ctrl, boolean shift) {
        if (!open) {
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP) {
            moveSelection(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN) {
            moveSelection(1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            activateSelected(shift);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            deleteLastChar();
            return true;
        }
        if (ctrl && keyCode == GLFW.GLFW_KEY_K) {
            close();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            return true;
        }
        ChromeKeyRouter activeRouter = router;
        return activeRouter != null
                && activeRouter.dispatch(keyCode, new ChromeShortcut.Modifiers(ctrl, shift, false), false);
    }

    public boolean activateSelected(boolean shift) {
        PaletteItem item = highlightedItem();
        if (item == null) {
            close();
            return false;
        }
        PaletteAction action = shift && item.shiftAction() != null ? item.shiftAction() : item.primaryAction();
        boolean dispatched = dispatch(action);
        close();
        return dispatched;
    }

    //endregion

    //region dispatch

    public boolean dispatch(@Nullable PaletteAction action) {
        if (action == null) {
            return false;
        }
        return switch (action) {
            case PaletteAction.SetTarget setTarget -> applyTarget(setTarget.resource(), false);
            case PaletteAction.AddToBasket add -> applyTarget(add.resource(), true);
            case PaletteAction.FocusStep focus -> {
                pendingFocusStepId = focus.stepId();
                ChromeSink.current().focusPlanStep(focus.stepId());
                shellContext.toast(CirrusLangs.Workbench.Palette.categoryCurrentNode.get());
                yield true;
            }
            case PaletteAction.ApplyFeedback feedback -> {
                PlannerWorkbenchController controller = shellContext.activeController();
                if (controller == null) {
                    yield false;
                }
                controller.refine(feedback.feedback(), null);
                yield true;
            }
            case PaletteAction.RunCommand command -> executeCommand(command.commandId());
        };
    }

    public boolean applyTarget(StackKey resource, boolean addToBasket) {
        if (resource == null) {
            return false;
        }
        List<TargetDemand> next = ChromeTargets.merged(shellContext.activeSnapshot().targets(), resource, addToBasket);
        shellContext.setTargets(next, null);
        return true;
    }

    public boolean executeCommand(@Nullable String commandId) {
        if (commandId == null || commandId.isBlank()) {
            return false;
        }
        lastDispatchedCommandId = commandId;
        if (commandId.startsWith(CommandPaletteEngine.modPreferPrefix)
                || commandId.startsWith(CommandPaletteEngine.modPenalizePrefix)
                || commandId.startsWith(CommandPaletteEngine.modBanPrefix)) {
            return applyModRule(commandId);
        }
        if (commandId.startsWith(CommandPaletteEngine.promptFocusPrefix)) {
            return focusPrompt(commandId.substring(CommandPaletteEngine.promptFocusPrefix.length()));
        }
        return switch (commandId) {
            case "view.dag" -> setFlowView(FlowViewMode.spatialDag);
            case "view.ledger" -> setFlowView(FlowViewMode.preparationLedger);
            case "view.checklist" -> setFlowView(FlowViewMode.executionChecklist);
            case "layout.lr" -> setLayout(DagLayoutMode.horizontalLr);
            case "layout.tb" -> setLayout(DagLayoutMode.verticalTb);
            case "layout.rl" -> setLayout(DagLayoutMode.horizontalRl);
            case "layout.bt" -> setLayout(DagLayoutMode.verticalBt);
            case "layout.swimlane" -> setLayout(DagLayoutMode.systemSwimlane);
            case "preset.balanced" -> applyStrategyPreset(ChromeProfiles.balancedPreset);
            case "preset.one_off" -> applyStrategyPreset(ChromeProfiles.oneOffPreset);
            case "preset.few_machines" -> applyStrategyPreset(ChromeProfiles.fewMachinesPreset);
            case "preset.save_materials" -> applyStrategyPreset(ChromeProfiles.saveMaterialsPreset);
            case "preset.stay_at_base" -> applyStrategyPreset(ChromeProfiles.stayAtBasePreset);
            case "preset.few_steps" -> applyStrategyPreset(ChromeProfiles.fewStepsPreset);
            case "theme.toggle" -> {
                shellContext.setTheme(
                    shellContext.theme() == WorkbenchThemeMode.obsidianBlueprint
                            ? WorkbenchThemeMode.atelierStone
                            : WorkbenchThemeMode.obsidianBlueprint
                );
                yield true;
            }
            case "zen.toggle" -> {
                shellContext.setZenMode(!shellContext.zenMode());
                yield true;
            }
            case "action.deepen" -> deepen();
            case "action.export_json" -> {
                ChromeSink.current().exportJson();
                shellContext.toast(CirrusLangs.Workbench.Settings.exportStats.get());
                yield true;
            }
            case "action.recompile" -> {
                shellContext.requestReplan();
                yield true;
            }
            case "history.undo" -> history(false);
            case "history.redo" -> history(true);
            case "workspace.planner" -> setMode(WorkbenchMode.planner);
            case "workspace.facilities" -> setMode(WorkbenchMode.facilities);
            case "workspace.database" -> setMode(WorkbenchMode.database);
            case "workspace.settings" -> setMode(WorkbenchMode.settings);
            default -> false;
        };
    }

    private boolean setFlowView(FlowViewMode mode) {
        PlannerWorkbenchController controller = shellContext.activeController();
        if (controller == null) {
            return false;
        }
        controller.setFlowViewMode(mode);
        return true;
    }

    private boolean setLayout(DagLayoutMode mode) {
        PlannerWorkbenchController controller = shellContext.activeController();
        if (controller == null) {
            return false;
        }
        controller.setDagLayoutMode(mode);
        return true;
    }

    private boolean applyStrategyPreset(StrategyPreset preset) {
        PlannerWorkbenchController controller = shellContext.activeController();
        if (controller == null) {
            return false;
        }
        controller.setProfile(ChromeProfiles.forStrategyPreset(preset, shellContext.activeSnapshot().profile()));
        return true;
    }

    private boolean deepen() {
        PlannerWorkbenchController controller = shellContext.activeController();
        if (controller == null) {
            return false;
        }
        controller.setBudget(ChromeProfiles.deepened(shellContext.activeSnapshot().budget()));
        return true;
    }

    private boolean history(boolean redo) {
        PlannerWorkbenchController controller = shellContext.activeController();
        WorkbenchUiSnapshot snapshot = shellContext.activeSnapshot();
        if (controller == null) {
            return false;
        }
        if (redo) {
            if (!snapshot.canRedo()) {
                return false;
            }
            controller.jumpToHistoryIndex(snapshot.undoHistory().size() + 1);
            return true;
        }
        if (!snapshot.canUndo()) {
            return false;
        }
        controller.jumpToHistoryIndex(snapshot.undoHistory().size() - 1);
        return true;
    }

    private boolean setMode(WorkbenchMode mode) {
        shellContext.setMode(mode);
        return true;
    }

    private boolean applyModRule(String commandId) {
        PlannerWorkbenchController controller = shellContext.activeController();
        if (controller == null) {
            return false;
        }
        String prefix;
        RuleStrength strength;
        if (commandId.startsWith(CommandPaletteEngine.modBanPrefix)) {
            prefix = CommandPaletteEngine.modBanPrefix;
            strength = RuleStrength.hardBan;
        } else if (commandId.startsWith(CommandPaletteEngine.modPenalizePrefix)) {
            prefix = CommandPaletteEngine.modPenalizePrefix;
            strength = RuleStrength.softPenalize;
        } else {
            prefix = CommandPaletteEngine.modPreferPrefix;
            strength = RuleStrength.softPrefer;
        }
        String namespace = commandId.substring(prefix.length()).trim();
        if (namespace.isEmpty()) {
            return false;
        }
        ModNamespaceRule rule = new ModNamespaceRule(
            "palette." + prefix + namespace,
            GuidanceScope.session,
            strength,
            namespace
        );
        controller.refine(new ApplyRulesFeedback(List.of(rule), false), null);
        return true;
    }

    private boolean focusPrompt(String promptId) {
        pendingPromptId = promptId;
        ChromeSink.current().focusCopilotPrompt(promptId);
        shellContext.setMode(WorkbenchMode.planner);
        shellContext.toast(CirrusLangs.Workbench.Palette.categoryPrompt.get());
        return true;
    }

    //endregion

    //region layout

    public int itemCapacity() {
        int effectiveHeight = open ? preferredHeight : (height() > 0 ? height() : maxRegionHeight());
        int available = Math.max(0, effectiveHeight - headerHeight - footerHeight);
        if (available >= categoryRowHeight + rowHeight) {
            return 1 + (available - categoryRowHeight) / rowHeight;
        }
        return Math.max(1, available / rowHeight);
    }

    public List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        int capacity = itemCapacity();
        String lastCategory = null;
        int index = scrollOffset;
        while (index < items.size() && rows.size() < capacity) {
            PaletteItem item = items.get(index);
            if (!item.categoryKey().equals(lastCategory)) {
                rows.add(new Row(-1, null, item.categoryKey()));
                lastCategory = item.categoryKey();
                if (rows.size() >= capacity) {
                    break;
                }
            }
            rows.add(new Row(index, item, null));
            index++;
        }
        return rows;
    }

    public int listPaneWidth() {
        int w = width();
        if (highlightedResource() == null) {
            return w;
        }
        return w >= 460 ? Math.round(w * 0.55f) : w;
    }

    private boolean isQuickHubMode() {
        return query.isEmpty() && !listModeOverride && width() >= 360;
    }

    private @Nullable StackKey highlightedResource() {
        PaletteItem item = highlightedItem();
        if (item == null) {
            return null;
        }
        if (item.iconResource() != null) {
            return item.iconResource();
        }
        if (item.primaryAction() instanceof PaletteAction.SetTarget setTarget) {
            return setTarget.resource();
        }
        if (item.primaryAction() instanceof PaletteAction.AddToBasket addBasket) {
            return addBasket.resource();
        }
        return null;
    }

    public int itemIndexAt(double localX, double localY) {
        int listW = listPaneWidth();
        if (localX < 0 || localX > listW) {
            return -1;
        }
        List<Row> rows = rows();
        int y = headerHeight;
        for (Row row : rows) {
            int currentRowHeight = row.item() == null ? categoryRowHeight : rowHeight;
            if (localY >= y && localY < y + currentRowHeight) {
                return row.item() == null ? -1 : row.itemIndex();
            }
            y += currentRowHeight;
        }
        return -1;
    }

    public static Component categoryLabel(@Nullable String categoryKey) {
        if (categoryKey == null) {
            return Component.empty();
        }
        return switch (categoryKey) {
            case CommandPaletteEngine.categoryStep -> CirrusLangs.Workbench.Palette.categoryCurrentNode.get();
            case CommandPaletteEngine.categoryResource -> CirrusLangs.Workbench.Palette.categorySetTarget.get();
            case CommandPaletteEngine.categoryCommand -> CirrusLangs.Workbench.Palette.categoryCommand.get();
            case CommandPaletteEngine.categoryPrompt -> CirrusLangs.Workbench.Palette.categoryPrompt.get();
            case CommandPaletteEngine.categoryRecent -> CirrusLangs.Workbench.Palette.categoryRecentTarget.get();
            default -> Component.literal(categoryKey);
        };
    }

    private @Nullable CompiledRecipeGraph graph() {
        Supplier<@Nullable CompiledRecipeGraph> supplier = graphSupplier;
        CompiledRecipeGraph provided = supplier == null ? null : supplier.get();
        return provided != null ? provided : shellContext.activeGraph();
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (!open) {
            return null;
        }
        for (ModeChipHit chip : modeChipHits) {
            if (chip.rect().contains((int) localX, (int) localY)) {
                Component desc = chip.prefix().isEmpty()
                        ? Component.translatable("cirrus.ui.workbench.palette.filter_all_desc")
                        : Component.translatable("cirrus.ui.workbench.palette.filter_prefix_desc", chip.prefix());
                return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.palette.quick_filter"))
                        .badge(
                            chip.prefix().isEmpty()
                                    ? Component.translatable("cirrus.ui.workbench.palette.filter_all_badge")
                                    : Component.literal(chip.prefix()),
                            OreUiRichTooltip.Tone.accent
                        )
                        .text(desc, OreUiRichTooltip.Tone.secondary).build();
            }
        }
        return null;
    }

    //endregion

    public Component footerHint() {
        PaletteItem item = highlightedItem();
        if (item == null || item.categoryKey() == null) {
            return CirrusLangs.Workbench.Palette.hintEscClose.get();
        }
        return switch (item.categoryKey()) {
            case CommandPaletteEngine.categoryCommand -> CirrusLangs.Workbench.Palette.hintCommand.get();
            case CommandPaletteEngine.categoryResource -> CirrusLangs.Workbench.Palette.hintResource.get();
            case CommandPaletteEngine.categoryPrompt -> CirrusLangs.Workbench.Palette.hintPrompt.get();
            case CommandPaletteEngine.categoryStep -> CirrusLangs.Workbench.Palette.hintStep.get();
            case CommandPaletteEngine.categoryRecent -> CirrusLangs.Workbench.Palette.hintRecent.get();
            default -> CirrusLangs.Workbench.Palette.hintEscClose.get();
        };
    }

    public Component footerRightHint() {
        PaletteItem item = highlightedItem();
        if (item == null) {
            return Component.empty();
        }
        if (CommandPaletteEngine.categoryPrompt.equals(item.categoryKey())) {
            return CirrusLangs.Workbench.Palette.hintPersistWorld.get();
        }
        return CirrusLangs.Workbench.Palette.hintEscClose.get();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        if (!open) {
            return;
        }
        CirrusPalette palette = shellContext.palette();
        int width = width();
        int height = open && preferredHeight > 0
                ? Math.min(height() > 0 ? height() : preferredHeight, preferredHeight)
                : height();
        if (width <= 0 || height <= 0) {
            return;
        }
        float progress = appearProgress(clock());
        float slideY = (1f - progress) * ChromeMotion.overlaySlidePx;
        renderScrim(canvas, palette, progress);
        canvas.pushTransform();
        canvas.translate(0f, slideY);
        try {
            OreUiPaint.popover(canvas, 0, 0, width, height, palette);
            previewActionHits.clear();
            modeChipHits.clear();
            renderHeader(canvas, palette, width, mouseX, mouseY);
            int maxBodyBottom = Math.max(headerHeight, height - footerHeight);
            if (isQuickHubMode()) {
                renderQuickHub(canvas, palette, width, headerHeight, maxBodyBottom - headerHeight, mouseX, mouseY);
            } else {
                renderSpotlightBody(canvas, palette, width, height, maxBodyBottom, mouseX, mouseY);
            }
            renderFooter(canvas, palette, height, width);
        } finally {
            canvas.popTransform();
        }
    }

    private void renderSpotlightBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int height,
        int maxBodyBottom,
        int mouseX,
        int mouseY
    ) {
        StackKey previewRes = highlightedResource();
        boolean showPreview = previewRes != null && width >= 460 && height >= headerHeight + footerHeight + 70;
        int listW = showPreview ? listPaneWidth() : width;
        List<Row> rows = rows();
        int y = headerHeight + 2;
        int hoveredIndex = itemIndexAt(mouseX, mouseY);
        for (Row row : rows) {
            if (row.item() == null) {
                if (y + categoryRowHeight > maxBodyBottom) {
                    break;
                }
                ChromeText.draw(
                    canvas,
                    categoryLabel(row.categoryKey()),
                    pad,
                    ChromeText.centeredY(y, categoryRowHeight, canvas),
                    palette.textMuted()
                );
                y += categoryRowHeight;
                continue;
            }
            if (y + rowHeight > maxBodyBottom) {
                break;
            }
            PaletteItem item = row.item();
            boolean highlighted = row.itemIndex() == selected;
            boolean hovered = row.itemIndex() == hoveredIndex;
            int rowX = pad - 4;
            int rowW = Math.max(12, listW - (pad - 4) * 2);
            int rowH = rowHeight - 2;
            if (highlighted) {
                OreUiPaint.selectedSolid(canvas, rowX, y, rowW, rowH, palette, hovered);
            } else if (hovered) {
                OreUiPaint.raisedButton(canvas, rowX, y, rowW, rowH, palette, false, true, false, false);
            }
            boolean cobaltRow = highlighted || OreUiPaint.isInvertedHover(palette, hovered);
            int tint = categoryTint(palette, item.categoryKey());
            int textX = pad + 4;
            StackKey iconRes = item.iconResource();
            if (iconRes != null) {
                ChromeButtons.drawMiniItem(canvas, iconRes, palette, textX, y + Math.max(1, (rowH - 12) / 2), 12);
                textX += 16;
            } else {
                canvas.fill(
                    textX,
                    y + Math.max(2, (rowH - 8) / 2),
                    3,
                    8,
                    cobaltRow ? palette.textOnAccent() : tint
                );
                textX += 8;
            }
            int rowTextY = (highlighted || hovered)
                    ? ChromeText.centeredButtonY(y, rowH, canvas)
                    : ChromeText.centeredY(y, rowH, canvas);
            int rightReserve = pad + 6;
            if (item.shortcutHint() != null && !item.shortcutHint().isEmpty()) {
                int capW = drawKeycap(
                    canvas,
                    palette,
                    rowX + rowW - 6,
                    y + Math.max(1, (rowH - 12) / 2),
                    item.shortcutHint(),
                    true,
                    cobaltRow
                );
                rightReserve += capW + 8;
            }
            Component itemLabel = iconRes != null
                    ? CoPilotPaint.resourceName(iconRes)
                    : CommandPaletteEngine.categoryPrompt.equals(item.categoryKey())
                            ? Component.translatable(item.displayText())
                            : Component.literal(item.displayText());
            int titleInk = highlighted
                    ? OreUiPaint.selectedSolidTextColor(palette)
                    : OreUiPaint.buttonPrimaryTextColor(palette, hovered);
            ChromeText.drawFitted(
                canvas,
                itemLabel,
                textX,
                rowTextY,
                Math.max(0, listW - textX - rightReserve),
                titleInk
            );
            y += rowHeight;
        }
        if (items.isEmpty()) {
            ChromeText.draw(
                canvas,
                CirrusLangs.Workbench.Palette.noResults.get(),
                pad,
                ChromeText.centeredY(headerHeight, Math.max(rowHeight, maxBodyBottom - headerHeight), canvas),
                palette.textDisabled()
            );
        }
        if (showPreview && previewRes != null) {
            canvas.fill(listW, headerHeight, 1, maxBodyBottom - headerHeight, OreUiPaint.cardDivider(palette));
            canvas.fill(
                listW + 1,
                headerHeight,
                Math.max(0, width - listW - 2),
                maxBodyBottom - headerHeight,
                OreUiPaint.cardFooter(palette)
            );
            renderResourcePreview(
                canvas,
                palette,
                previewRes,
                listW + 8,
                headerHeight + 7,
                Math.max(40, width - listW - 17),
                Math.max(40, maxBodyBottom - headerHeight - 14),
                mouseX,
                mouseY
            );
        }
    }

    private void renderQuickHub(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int topY,
        int bodyHeight,
        int mouseX,
        int mouseY
    ) {
        if (bodyHeight < 60) {
            return;
        }
        WorkbenchUiSnapshot snapshot = shellContext.activeSnapshot();
        int innerX = pad;
        int innerW = Math.max(80, width - pad * 2);
        int y = topY + 6;
        int bottomLimit = topY + bodyHeight - 4;

        // 1. View & Layout segmented controls
        ChromeText.draw(canvas, CirrusLangs.Workbench.Palette.Hub.sectionViewLayout.get(), innerX, y, palette.textMuted());
        y += 11;
        int row1H = 18;
        if (y + row1H <= bottomLimit) {
            FlowViewMode currentView = snapshot.flowViewMode();
            DagLayoutMode currentLayout = snapshot.dagLayoutMode();
            int gap = 4;
            int groupGap = 12;
            int viewCount = 3;
            int layoutCount = 3;
            int layoutTotalW = Math.min(138, Math.max(96, innerW / 3));
            int viewTotalW = Math.max(120, innerW - layoutTotalW - groupGap);
            int viewBtnW = Math.max(36, (viewTotalW - gap * (viewCount - 1)) / viewCount);
            int layoutBtnW = Math.max(28, (layoutTotalW - gap * (layoutCount - 1)) / layoutCount);

            record ToggleDef(Component label, String cmdId, boolean active) {}
            ToggleDef[] views = {
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.viewFlowchart.get(), "view.dag", currentView == FlowViewMode.spatialDag),
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.viewMaterials.get(), "view.ledger", currentView == FlowViewMode.preparationLedger),
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.viewChecklist.get(), "view.checklist", currentView == FlowViewMode.executionChecklist)
            };
            int vx = innerX;
            for (ToggleDef def : views) {
                Rect r = new Rect(vx, y, viewBtnW, row1H);
                renderHubToggleTile(canvas, palette, r, def.label(), def.active(), mouseX, mouseY, () -> {
                    executeCommand(def.cmdId());
                    close();
                });
                vx += viewBtnW + gap;
            }
            ToggleDef[] layouts = {
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.layoutLr.get(), "layout.lr", currentLayout == DagLayoutMode.horizontalLr),
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.layoutTb.get(), "layout.tb", currentLayout == DagLayoutMode.verticalTb),
                    new ToggleDef(CirrusLangs.Workbench.Palette.Hub.layoutLane.get(), "layout.swimlane", currentLayout == DagLayoutMode.systemSwimlane)
            };
            int lx = innerX + innerW - (layoutBtnW * layoutCount + gap * (layoutCount - 1));
            for (ToggleDef def : layouts) {
                Rect r = new Rect(lx, y, layoutBtnW, row1H);
                renderHubToggleTile(canvas, palette, r, def.label(), def.active(), mouseX, mouseY, () -> {
                    executeCommand(def.cmdId());
                    close();
                });
                lx += layoutBtnW + gap;
            }
            y += row1H + 8;
        }

        // 2. Planning Modes (the 6 real ObjectiveProfile modes)
        if (y + 52 <= bottomLimit) {
            ChromeText.draw(canvas, CirrusLangs.Workbench.Palette.Hub.sectionStrategy.get(), innerX, y, palette.textMuted());
            y += 11;
            int presetH = 18;
            int rowGap = 4;
            int colGap = 4;
            String activeProfileId = snapshot.profile().profileId();
            record StrategyTile(Component label, String cmdId, StrategyPreset preset, int dotColor) {}
            StrategyTile[] tiles = {
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategyBalanced.get(), "preset.balanced", ChromeProfiles.balancedPreset, palette.focusRing()),
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategyOneOff.get(), "preset.one_off", ChromeProfiles.oneOffPreset, palette.costH()),
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategyFewMachines.get(), "preset.few_machines", ChromeProfiles.fewMachinesPreset, palette.costK()),
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategySaveMaterials.get(), "preset.save_materials", ChromeProfiles.saveMaterialsPreset, palette.costS()),
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategyStayAtBase.get(), "preset.stay_at_base", ChromeProfiles.stayAtBasePreset, palette.costC()),
                    new StrategyTile(CirrusLangs.Workbench.Palette.Hub.strategyFewSteps.get(), "preset.few_steps", ChromeProfiles.fewStepsPreset, palette.costP())
            };
            int cols = 3;
            int tileW = Math.max(52, (innerW - colGap * (cols - 1)) / cols);
            for (int row = 0; row < 2; row++) {
                int px = innerX;
                for (int col = 0; col < cols; col++) {
                    int idx = row * cols + col;
                    if (idx >= tiles.length) {
                        break;
                    }
                    StrategyTile tile = tiles[idx];
                    int w = (col == cols - 1) ? Math.max(tileW, innerX + innerW - px) : tileW;
                    Rect r = new Rect(px, y, w, presetH);
                    boolean active = ChromeProfiles.isPresetActive(tile.preset(), activeProfileId);
                    boolean hover = r.contains(mouseX, mouseY);
                    if (active) {
                        OreUiPaint.selectedSolid(canvas, r.x(), r.y(), r.width(), r.height(), palette, hover);
                    } else {
                        OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), palette, false, hover, false, false);
                    }
                    boolean cobalt = active || OreUiPaint.isInvertedHover(palette, hover);
                    int dotY = r.y() + Math.max(2, (r.height() - (active ? 0 : 2) - 4) / 2);
                    canvas.fill(r.x() + 5, dotY, 4, 4, cobalt ? palette.textOnAccent() : tile.dotColor());
                    ChromeText.drawFitted(
                        canvas,
                        tile.label(),
                        r.x() + 12,
                        active
                                ? ChromeText.centeredY(r.y(), r.height(), canvas)
                                : ChromeText.centeredButtonY(r.y(), r.height(), canvas),
                        Math.max(12, r.width() - 15),
                        active ? OreUiPaint.selectedSolidTextColor(palette) : OreUiPaint.buttonTextColor(palette, hover)
                    );
                    previewActionHits.add(new PreviewActionHit(r, () -> {
                        executeCommand(tile.cmdId());
                        close();
                    }));
                    px += w + colGap;
                }
                y += presetH + (row == 0 ? rowGap : 8);
            }
        }

        // 3. Planner Quick Actions (2x3 spacious cards with title + subtitle + keycap)
        if (y + 42 <= bottomLimit) {
            ChromeText.draw(canvas, CirrusLangs.Workbench.Palette.Hub.sectionActions.get(), innerX, y, palette.textMuted());
            y += 11;
            record ActionTile(Component title, Component sub, String key, String cmdId) {}
            ActionTile[] actions = {
                    new ActionTile(
                        CirrusLangs.Workbench.Palette.Cmd.actionDeepen.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionDeepenSub.get(),
                        "R",
                        "action.deepen"
                    ),
                    new ActionTile(
                        CirrusLangs.Workbench.Palette.Cmd.actionExportJson.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionExportSub.get(),
                        "Ctrl+E",
                        "action.export_json"
                    ),
                    new ActionTile(
                        CirrusLangs.Workbench.Palette.Cmd.actionRecompile.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionRecompileSub.get(),
                        "F5",
                        "action.recompile"
                    ),
                    new ActionTile(
                        CirrusLangs.Workbench.Palette.Cmd.historyUndo.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionUndoSub.get(),
                        "Ctrl+Z",
                        "history.undo"
                    ),
                    new ActionTile(
                        OreUiPaint.isDark(palette)
                                ? CirrusLangs.Workbench.Palette.Hub.actionThemeLight.get()
                                : CirrusLangs.Workbench.Palette.Hub.actionThemeDark.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionThemeSub.get(),
                        "T",
                        "theme.toggle"
                    ),
                    new ActionTile(
                        CirrusLangs.Workbench.Palette.Hub.actionFocusTitle.get(),
                        CirrusLangs.Workbench.Palette.Hub.actionFocusSub.get(),
                        "Tab",
                        "zen.toggle"
                    )
            };
            int colGap = 6;
            int rowGap = 4;
            int colW = (innerW - colGap) / 2;
            int cardH = Math.min(28, Math.max(22, (bottomLimit - y - 24 - rowGap * 2) / 3));
            for (int i = 0; i < actions.length; i++) {
                int col = i % 2;
                int row = i / 2;
                int ax = innerX + col * (colW + colGap);
                int ay = y + row * (cardH + rowGap);
                if (ay + cardH > bottomLimit - 20) {
                    break;
                }
                ActionTile act = actions[i];
                Rect r = new Rect(ax, ay, col == 1 ? innerX + innerW - ax : colW, cardH);
                boolean hover = r.contains(mouseX, mouseY);
                OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), palette, false, hover, false, false);
                boolean inverted = OreUiPaint.isInvertedHover(palette, hover);
                int capW = drawKeycap(
                    canvas,
                    palette,
                    r.right() - 6,
                    r.y() + Math.max(2, (r.height() - 2 - 12) / 2),
                    act.key(),
                    true,
                    inverted
                );
                int textW = Math.max(20, r.width() - capW - 18);
                int titleInk = OreUiPaint.buttonPrimaryTextColor(palette, hover);
                int subInk = inverted ? OreUiPaint.withAlpha(palette.textOnAccent(), 0.82f) : palette.textMuted();
                if (cardH >= 26) {
                    ChromeText.drawFitted(canvas, act.title(), r.x() + 7, r.y() + 4, textW, titleInk);
                    ChromeText.drawFitted(canvas, act.sub(), r.x() + 7, r.y() + 14, textW, subInk);
                } else {
                    ChromeText.drawFitted(
                        canvas,
                        act.title(),
                        r.x() + 7,
                        ChromeText.centeredButtonY(r.y(), r.height(), canvas),
                        textW,
                        titleInk
                    );
                }
                previewActionHits.add(new PreviewActionHit(r, () -> {
                    executeCommand(act.cmdId());
                    close();
                }));
            }
            y += 3 * (cardH + rowGap) + 2;
        }

        // 4. Bottom Quick-Search Filter Strip (jumps directly into Spotlight Search Mode!)
        int chipH = 16;
        int chipY = Math.min(bottomLimit - chipH, y + 2);
        if (chipY >= topY + 6 && chipY + chipH <= bottomLimit + 2) {
            record QuickScope(Component label, String prefix) {}
            QuickScope[] quickScopes = {
                    new QuickScope(CirrusLangs.Workbench.Palette.Hub.chipTargets.get(), ""),
                    new QuickScope(CirrusLangs.Workbench.Palette.Hub.chipSteps.get(), "#"),
                    new QuickScope(CirrusLangs.Workbench.Palette.Hub.chipMods.get(), "@"),
                    new QuickScope(CirrusLangs.Workbench.Palette.Hub.chipCommands.get(), ">"),
                    new QuickScope(CirrusLangs.Workbench.Palette.Hub.chipRules.get(), "!")
            };
            int cx = innerX;
            for (QuickScope sc : quickScopes) {
                int cw = ChromeText.width(canvas, sc.label()) + 12;
                if (cx + cw > innerX + innerW) {
                    break;
                }
                Rect r = new Rect(cx, chipY, cw, chipH);
                boolean hover = r.contains(mouseX, mouseY);
                OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), palette, false, hover, false, false);
                ChromeText.draw(
                    canvas,
                    sc.label(),
                    r.x() + 6,
                    ChromeText.centeredButtonY(r.y(), r.height(), canvas),
                    OreUiPaint.buttonTextColor(palette, hover)
                );
                modeChipHits.add(new ModeChipHit(r, sc.prefix()));
                cx += cw + 5;
            }
        }
    }

    private void renderHubToggleTile(
        SceneCanvas canvas,
        CirrusPalette palette,
        Rect rect,
        Component label,
        boolean active,
        int mouseX,
        int mouseY,
        Runnable onClick
    ) {
        boolean hover = rect.contains(mouseX, mouseY);
        if (active) {
            OreUiPaint.selectedSolid(canvas, rect.x(), rect.y(), rect.width(), rect.height(), palette, hover);
        } else {
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                false,
                hover,
                false,
                false
            );
        }
        Component fitted = ChromeText.fit(canvas, label, Math.max(8, rect.width() - 8));
        int tw = ChromeText.width(canvas, fitted);
        ChromeText.draw(
            canvas,
            fitted,
            rect.x() + Math.max(4, (rect.width() - tw) / 2),
            ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
            active ? OreUiPaint.selectedSolidTextColor(palette) : OreUiPaint.buttonTextColor(palette, hover)
        );
        previewActionHits.add(new PreviewActionHit(rect, onClick));
    }

    private int drawKeycap(
        SceneCanvas canvas,
        CirrusPalette palette,
        int anchorX,
        int y,
        String text,
        boolean rightAligned,
        boolean onCobaltSurface
    ) {
        Component comp = Component.literal(text);
        int tw = ChromeText.width(canvas, comp);
        int capW = tw + 8;
        int capH = 12;
        int x = rightAligned ? anchorX - capW : anchorX;
        if (onCobaltSurface) {
            canvas.fill(x, y, capW, capH, OreUiPaint.withAlpha(0xFFFFFFFF, 0.18f));
            canvas.strokeRect(x, y, capW, capH, OreUiPaint.withAlpha(0xFFFFFFFF, 0.55f), 1);
            ChromeText.draw(canvas, comp, x + 4, ChromeText.centeredY(y, capH, canvas), palette.textOnAccent());
        } else {
            canvas.fill(x, y, capW, capH, palette.recessedSurface());
            canvas.strokeRect(x, y, capW, capH, palette.hairlineBorder(), 1);
            ChromeText.draw(canvas, comp, x + 4, ChromeText.centeredY(y, capH, canvas), palette.textSecondary());
        }
        return capW;
    }

    private void renderResourcePreview(
        SceneCanvas canvas,
        CirrusPalette palette,
        StackKey resource,
        int x,
        int y,
        int w,
        int h,
        int mouseX,
        int mouseY
    ) {
        CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(resource, 1L), x, y, 22, palette);
        ChromeText.drawFitted(
            canvas,
            CoPilotPaint.resourceName(resource),
            x + 28,
            y + 1,
            Math.max(20, w - 30),
            palette.textPrimary()
        );
        ChromeText.drawFitted(
            canvas,
            Component.literal(resource.displayId()),
            x + 28,
            y + 12,
            Math.max(20, w - 30),
            palette.textMuted()
        );

        CompiledRecipeGraph resolved = graph();
        List<CompiledRecipe> producers = resolved == null ? List.of() : resolved.producersOf(resource);
        int cy = y + 28;
        int bottomLimit = y + h - 24;
        ChromeText.drawFitted(
            canvas,
            Component.translatable("cirrus.ui.workbench.palette.recipes_count", producers.size()),
            x,
            cy,
            Math.max(20, w - 76),
            palette.textSecondary()
        );
        if (!producers.isEmpty() && shellContext instanceof WorkbenchShellWidget shell) {
            Component cmp = Component.translatable("cirrus.ui.workbench.common.compare_ellipsis");
            int cw = ChromeText.width(canvas, cmp) + 8;
            Rect cmpBtn = new Rect(x + w - cw, cy - 2, cw, 13);
            boolean cmpHover = cmpBtn.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(
                canvas,
                cmpBtn.x(),
                cmpBtn.y(),
                cmpBtn.width(),
                cmpBtn.height(),
                palette,
                false,
                cmpHover,
                false,
                false
            );
            ChromeText.draw(
                canvas,
                cmp,
                cmpBtn.x() + 4,
                ChromeText.centeredButtonY(cmpBtn.y(), cmpBtn.height(), canvas),
                OreUiPaint.buttonPrimaryTextColor(palette, cmpHover)
            );
            previewActionHits.add(new PreviewActionHit(cmpBtn, () -> {
                close();
                shell.openRecipeAssistant(resource);
            }));
        }
        cy += 14;

        int shown = Math.min(2, producers.size());
        int maxGridRows = shown <= 1 ? 3 : 2;
        for (int i = 0; i < shown; i++) {
            CompiledRecipe recipe = producers.get(i);
            List<OreUiRecipeGrid.SlotEntry> inputs = OreUiRecipeGrid.inputsOf(recipe);
            List<OreUiRecipeGrid.SlotEntry> outputs = OreUiRecipeGrid.outputsOf(recipe);
            OreUiRecipeGrid.Layout grid = OreUiRecipeGrid.measure(
                inputs.size(),
                outputs.size(),
                OreUiRecipeGrid.compactSlotSize,
                Math.max(48, w - 12),
                maxGridRows
            );
            int cardH = 22 + grid.height() + 5;
            if (cy + cardH > bottomLimit) {
                break;
            }
            Rect card = new Rect(x, cy, w, cardH);
            boolean cardHover = card.contains(mouseX, mouseY);
            OreUiPaint.raisedCard(canvas, card.x(), card.y(), card.width(), card.height(), palette, cardHover, false);
            String machine = recipe.machineRequirement().compatibleMachines().isEmpty()
                    ? Component.translatable("cirrus.ui.workbench.assistant.hand_crafting").getString()
                    : StepNodeCardRenderer
                            .machineNameOf(recipe.machineRequirement().compatibleMachines().get(0), null).getString();
            Component pinText = Component.translatable("cirrus.ui.workbench.common.pin");
            int pinW = ChromeText.width(canvas, pinText) + 10;
            Rect pinBtn = new Rect(card.right() - pinW - 4, card.y() + 3, pinW, 13);
            boolean pinHover = pinBtn.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(
                canvas,
                pinBtn.x(),
                pinBtn.y(),
                pinBtn.width(),
                pinBtn.height(),
                palette,
                false,
                pinHover,
                true,
                false
            );
            ChromeText.draw(
                canvas,
                pinText,
                pinBtn.x() + 5,
                ChromeText.centeredButtonY(pinBtn.y(), pinBtn.height(), canvas),
                palette.textOnAccent()
            );
            previewActionHits.add(new PreviewActionHit(pinBtn, () -> {
                PlannerWorkbenchController controller = shellContext.activeController();
                if (controller != null) {
                    controller.refine(new PinResourceRecipeFeedback(resource, recipe.key(), false), null);
                }
                close();
            }));

            ChromeText.drawFitted(
                canvas,
                Component.literal(machine),
                card.x() + 5,
                card.y() + 5,
                Math.max(16, pinBtn.x() - card.x() - 10),
                palette.textPrimary()
            );

            OreUiRecipeGrid.render(canvas, inputs, outputs, grid, card.x() + 6, card.y() + 20, palette);
            cy += cardH + 4;
        }
        if (producers.isEmpty()) {
            ChromeText.drawFitted(
                canvas,
                Component.translatable("cirrus.ui.workbench.palette.raw_resource"),
                x,
                cy,
                w,
                palette.textMuted()
            );
        }

        // Bottom quick-action buttons: [Set Target] [+ Basket].
        int btnY = y + h - 18;
        int halfW = Math.max(40, (w - 4) / 2);
        Rect setBtn = new Rect(x, btnY, halfW, 17);
        Rect addBtn = new Rect(x + halfW + 4, btnY, w - halfW - 4, 17);
        boolean setHover = setBtn.contains(mouseX, mouseY);
        boolean addHover = addBtn.contains(mouseX, mouseY);
        OreUiPaint.raisedButton(
            canvas,
            setBtn.x(),
            setBtn.y(),
            setBtn.width(),
            setBtn.height(),
            palette,
            false,
            setHover,
            true,
            false
        );
        Component setLbl = Component.translatable("cirrus.ui.workbench.palette.set_target");
        int setTextW = ChromeText.width(canvas, setLbl);
        int setGroupW = setTextW + 4 + 8;
        int setStartX = setBtn.x() + Math.max(3, (setBtn.width() - setGroupW) / 2);
        ChromeText.drawFitted(
            canvas,
            setLbl,
            setStartX,
            ChromeText.centeredButtonY(setBtn.y(), setBtn.height(), canvas),
            Math.max(12, setBtn.width() - 16),
            palette.textOnAccent()
        );
        if (setStartX + setTextW + 4 + 8 <= setBtn.right() - 2) {
            ChromeButtons.returnArrow(
                canvas,
                setStartX + setTextW + 4,
                setBtn.y() + Math.max(2, (setBtn.height() - 2 - 6) / 2),
                palette.textOnAccent()
            );
        }
        previewActionHits.add(new PreviewActionHit(setBtn, () -> activateSelected(false)));

        OreUiPaint.raisedButton(
            canvas,
            addBtn.x(),
            addBtn.y(),
            addBtn.width(),
            addBtn.height(),
            palette,
            false,
            addHover,
            false,
            false
        );
        Component addLbl = Component.translatable("cirrus.ui.workbench.palette.basket");
        int addTextW = ChromeText.width(canvas, addLbl);
        int addGroupW = 5 + 4 + addTextW;
        int addStartX = addBtn.x() + Math.max(3, (addBtn.width() - addGroupW) / 2);
        int addInk = OreUiPaint.buttonPrimaryTextColor(palette, addHover);
        ChromeButtons.plus(canvas, addStartX, addBtn.y() + Math.max(2, (addBtn.height() - 2 - 5) / 2), 5, addInk);
        ChromeText.drawFitted(
            canvas,
            addLbl,
            addStartX + 9,
            ChromeText.centeredButtonY(addBtn.y(), addBtn.height(), canvas),
            Math.max(12, addBtn.right() - addStartX - 11),
            addInk
        );
        previewActionHits.add(new PreviewActionHit(addBtn, () -> activateSelected(true)));
    }

    private void renderScrim(SceneCanvas canvas, CirrusPalette palette, float progress) {
        int shellWidth = Math.max(0, Math.round(shellContext.shellWidth()));
        int shellHeight = Math.max(0, Math.round(shellContext.shellHeight()));
        if (shellWidth <= 0 || shellHeight <= 0) {
            return;
        }
        int alpha = Math.max(0, Math.min(255, Math.round(scrimAlpha * progress)));
        int scrim = (palette.dropShadow() & 0x00FFFFFF) | (alpha << 24);
        canvas.fill(-posX(), -posY(), shellWidth, shellHeight, scrim);
    }

    private void renderHeader(SceneCanvas canvas, CirrusPalette palette, int width, int mouseX, int mouseY) {
        int headerBg = CirrusUiTheme.isDark(this) ? palette.recessedSurface() : palette.popoverSurface();
        canvas.fill(1, 1, width - 2, headerHeight - 1, headerBg);
        canvas.fill(1, headerHeight - 1, width - 2, 1, OreUiPaint.cardDivider(palette));

        ImageTexture searchIcon = CirrusThemeIcons.resolve(CirrusTextures.Icon.search, shellContext.theme());
        int iconY = Math.max(2, (headerHeight - searchIcon.height()) / 2);
        canvas.texture(searchIcon, pad, iconY, searchIcon.width(), searchIcon.height());
        int inputX = pad + searchIcon.width() + 7;

        int rightReserve = pad + 4;
        if (isQuickHubMode()) {
            // Clean clickable ESC keycap on right
            int escW = ChromeText.width(canvas, Component.literal("ESC")) + 10;
            Rect escRect = new Rect(width - pad - escW, (headerHeight - 14) / 2, escW, 14);
            boolean escHover = escRect.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(
                canvas,
                escRect.x(),
                escRect.y(),
                escRect.width(),
                escRect.height(),
                palette,
                false,
                escHover,
                false,
                false
            );
            ChromeText.draw(
                canvas,
                Component.literal("ESC"),
                escRect.x() + 5,
                ChromeText.centeredButtonY(escRect.y(), escRect.height(), canvas),
                OreUiPaint.buttonTextColor(palette, escHover)
            );
            previewActionHits.add(new PreviewActionHit(escRect, this::close));
            rightReserve += escW + 6;
        } else if (width >= 400) {
            // Spacious quick-filter chips in Spotlight Search Mode
            String[] modeKeys = {
                    "cirrus.ui.workbench.palette.chip_all",
                    "cirrus.ui.workbench.palette.chip_step",
                    "cirrus.ui.workbench.palette.chip_mod",
                    "cirrus.ui.workbench.palette.chip_cmd",
                    "cirrus.ui.workbench.palette.chip_rule"
            };
            String[] modePrefixes = {"", "#", "@", ">", "!"};
            Component[] modeLabels = new Component[modeKeys.length];
            for (int i = 0; i < modeKeys.length; i++) {
                modeLabels[i] = Component.translatable(modeKeys[i]);
            }
            int rx = width - pad;
            Rect[] rects = new Rect[modeKeys.length];
            int chipH = 16;
            int chipY = (headerHeight - chipH) / 2;
            for (int i = modeKeys.length - 1; i >= 0; i--) {
                int cw = ChromeText.width(canvas, modeLabels[i]) + 10;
                rx -= cw;
                rects[i] = new Rect(rx, chipY, cw, chipH);
                rx -= 4;
            }
            rightReserve = width - rx + 6;
            for (int i = 0; i < modeKeys.length; i++) {
                Rect r = rects[i];
                String prefix = modePrefixes[i];
                boolean active = prefix.isEmpty()
                        ? (query.isEmpty() || "#@>!".indexOf(query.charAt(0)) < 0)
                        : query.startsWith(prefix);
                boolean hover = r.contains(mouseX, mouseY);
                if (active) {
                    OreUiPaint.selectedSolid(canvas, r.x(), r.y(), r.width(), r.height(), palette, hover);
                } else {
                    OreUiPaint.raisedButton(
                        canvas,
                        r.x(),
                        r.y(),
                        r.width(),
                        r.height(),
                        palette,
                        false,
                        hover,
                        false,
                        false
                    );
                }
                ChromeText.draw(
                    canvas,
                    modeLabels[i],
                    r.x() + 5,
                    ChromeText.centeredButtonY(r.y(), r.height(), canvas),
                    active ? OreUiPaint.selectedSolidTextColor(palette) : OreUiPaint.buttonTextColor(palette, hover)
                );
                modeChipHits.add(new ModeChipHit(r, prefix));
            }
        }

        int inputAvail = Math.max(40, width - inputX - rightReserve);
        if (query.isEmpty()) {
            ChromeText.drawFitted(
                canvas,
                CirrusLangs.Workbench.Palette.placeholder.get(),
                inputX,
                ChromeText.centeredY(0, headerHeight, canvas),
                inputAvail,
                palette.textMuted()
            );
        } else {
            ChromeText.drawFitted(
                canvas,
                Component.literal(query),
                inputX,
                ChromeText.centeredY(0, headerHeight, canvas),
                inputAvail,
                palette.textPrimary()
            );
        }
        if (focused()) {
            int caretX = Math.min(inputX + inputAvail, inputX + ChromeText.width(canvas, Component.literal(query)));
            canvas.fill(caretX, 7, 1, headerHeight - 14, palette.focusRing());
        }
    }

    private void renderFooter(SceneCanvas canvas, CirrusPalette palette, int height, int width) {
        if (height < headerHeight + footerHeight + 1) {
            return;
        }
        int y = height - footerHeight;
        canvas.fill(1, y, width - 2, footerHeight - 1, OreUiPaint.cardFooter(palette));
        canvas.fill(1, y, width - 2, 1, OreUiPaint.cardDivider(palette));
        int textY = ChromeText.centeredY(y, footerHeight, canvas);
        Component leftHint = isQuickHubMode()
                ? Component.translatable("cirrus.ui.workbench.palette.hub_footer_hint")
                : footerHint();
        Component rightHint = footerRightHint();
        int rightWidth = ChromeText.width(canvas, rightHint);
        int leftMaxWidth = Math.max(0, width - pad * 2 - (rightWidth > 0 ? rightWidth + 8 : 0));
        ChromeText.drawFitted(canvas, leftHint, pad, textY, leftMaxWidth, palette.textSecondary());
        if (rightWidth > 0) {
            ChromeText.drawRight(canvas, rightHint, width - pad, textY, palette.textMuted());
        }
    }

    private static int categoryTint(CirrusPalette palette, String categoryKey) {
        if (categoryKey == null) {
            return palette.hairlineBorder();
        }
        return switch (categoryKey) {
            case CommandPaletteEngine.categoryStep -> palette.craftStep().accent();
            case CommandPaletteEngine.categoryResource -> palette.acquireStep().accent();
            case CommandPaletteEngine.categoryPrompt -> palette.costC();
            case CommandPaletteEngine.categoryRecent -> palette.textSecondary();
            default -> palette.focusRing();
        };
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
