package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Top-level OreUI popover for selectively or wholesale banning recipes belonging to the
 * same recipe category/system.
 */
public class SimilarRecipeBlockPopoverWidget extends Widget implements OreUiTooltipProvider {

    public static final int preferredWidth = 376;
    public static final int preferredHeight = 316;
    private static final int pad = 8;
    private static final int headerHeight = 34;
    private static final int toolbarHeight = 22;
    private static final int footerHeight = 28;
    private static final int rowHeight = 28;
    private static final int rowGap = 3;

    private record RowHit(Rect rowRect, Rect checkRect, CompiledRecipe recipe, boolean inUse) {}

    private final WorkbenchShellContext shellContext;
    private @Nullable Namespace systemId;
    private @Nullable CompiledRecipeKey highlightRecipe;
    private @Nullable CompiledRecipeGraph graphOverride;
    private @Nullable WorkbenchUiSnapshot snapshotOverride;
    private boolean persistToWorld = true;
    private String filterQuery = "";
    private boolean filterFocused;
    private int scrollY;
    private final Set<CompiledRecipeKey> selectedKeys = new LinkedHashSet<>();

    private @Nullable Rect closeRect;
    private @Nullable Rect filterRect;
    private @Nullable Rect filterClearRect;
    private @Nullable Rect selectAllRect;
    private @Nullable Rect clearAllRect;
    private @Nullable Rect listViewportRect;
    private @Nullable Rect cancelRect;
    private @Nullable Rect blockSelectedRect;
    private @Nullable Rect blockCategoryRect;
    private int pressedX = -1;
    private int pressedY = -1;
    private final List<RowHit> rowHits = new ArrayList<>();
    private final List<DecisionIcons.SlotHit> slotHits = new ArrayList<>();

    public SimilarRecipeBlockPopoverWidget(WorkbenchShellContext shellContext) {
        this.shellContext = Objects.requireNonNull(shellContext, "shellContext");
        setVisible(false);

        onMouseClicked((input, context) -> {
            if (!isOpen() || !input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            pressedX = (int) local.x();
            pressedY = (int) local.y();
            return EventDispatch.pass;
        });

        onMouseReleased((input, context) -> {
            pressedX = -1;
            pressedY = -1;
            return EventDispatch.pass;
        });

        onMouseLeave((mx, my, ctx) -> {
            pressedX = -1;
            pressedY = -1;
        });

        onMouseClick((input, clickCount, context) -> {
            if (!isOpen()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            int lx = (int) local.x();
            int ly = (int) local.y();
            if (input.isRightClick()) {
                if (filterRect != null && filterRect.contains(lx, ly)) {
                    filterQuery = "";
                    scrollY = 0;
                    CirrusUiSound.playClickSound();
                    context.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.consumed;
            }
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            if (handleClick(lx, ly)) {
                CirrusUiSound.playClickSound();
            }
            context.consume();
            return EventDispatch.consumed;
        });

        onMouseScrolled((mouseX, mouseY, scrollX, scrollYDelta, ctx) -> {
            if (!isOpen() || listViewportRect == null) {
                return EventDispatch.pass;
            }
            FloatPos local = sceneToLocal(mouseX, mouseY);
            if (!listViewportRect.contains(local.x(), local.y())) {
                return EventDispatch.pass;
            }
            int maxScroll = maxListScroll();
            if (maxScroll <= 0) {
                return EventDispatch.pass;
            }
            int step = rowHeight + rowGap;
            int next = Math.max(0, Math.min(maxScroll, scrollY + (scrollYDelta > 0 ? -step : step)));
            if (next != scrollY) {
                scrollY = next;
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onKeyPressed((input, context) -> {
            if (!isOpen()) {
                return EventDispatch.pass;
            }
            if (input.isKey(GLFW.GLFW_KEY_ESCAPE)) {
                hide();
                context.consume();
                return EventDispatch.consumed;
            }
            if (filterFocused && input.isKey(GLFW.GLFW_KEY_BACKSPACE)) {
                if (!filterQuery.isEmpty()) {
                    filterQuery = filterQuery.substring(0, filterQuery.length() - 1);
                    scrollY = 0;
                }
                context.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onCharTyped((codePoint, modifiers, ctx) -> {
            if (!isOpen() || !filterFocused) {
                return EventDispatch.pass;
            }
            if (codePoint >= 32 && codePoint != 127 && filterQuery.length() < 48) {
                filterQuery = filterQuery + Character.toString(codePoint);
                scrollY = 0;
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onClickOutside(ctx -> {
            if (isOpen()) {
                hide();
            }
        });
    }

    public boolean isOpen() {
        return visible() && systemId != null;
    }

    public void open(Namespace systemId, @Nullable CompiledRecipeKey highlightRecipe, boolean persistToWorld) {
        open(systemId, highlightRecipe, null, null, persistToWorld);
    }

    public void open(
        Namespace systemId,
        @Nullable CompiledRecipeKey highlightRecipe,
        @Nullable CompiledRecipeGraph graphOverride,
        @Nullable WorkbenchUiSnapshot snapshotOverride,
        boolean persistToWorld
    ) {
        this.systemId = Objects.requireNonNull(systemId, "systemId");
        this.highlightRecipe = highlightRecipe;
        this.graphOverride = graphOverride;
        this.snapshotOverride = snapshotOverride;
        this.persistToWorld = persistToWorld;
        this.filterQuery = "";
        this.filterFocused = false;
        this.scrollY = 0;
        this.selectedKeys.clear();
        if (highlightRecipe != null) {
            this.selectedKeys.add(highlightRecipe);
        }
        setVisible(true);
    }

    public void hide() {
        setVisible(false);
        this.filterFocused = false;
        this.graphOverride = null;
        this.snapshotOverride = null;
    }

    public @Nullable Namespace systemId() {
        return systemId;
    }

    public String filterQuery() {
        return filterQuery;
    }

    public void setFilterQuery(String query) {
        this.filterQuery = query == null ? "" : query;
        this.scrollY = 0;
    }

    public Set<CompiledRecipeKey> selectedKeys() {
        return Set.copyOf(selectedKeys);
    }

    public void selectAllFiltered() {
        for (CompiledRecipe recipe : filteredRecipes()) {
            selectedKeys.add(recipe.key());
        }
    }

    public void clearSelection() {
        selectedKeys.clear();
    }

    public void toggleSelection(CompiledRecipeKey key) {
        if (!selectedKeys.remove(key)) {
            selectedKeys.add(key);
        }
    }

    public boolean commitBlockSelected() {
        if (selectedKeys.isEmpty()) {
            return false;
        }
        if (graphOverride != null) {
            shellContext.toast(CirrusLangs.Workbench.Copilot.appliedOption);
            hide();
            return true;
        }
        PlannerWorkbenchController controller = shellContext.activeController();
        GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
        List<GuidanceRule> rules = new ArrayList<>(selectedKeys.size());
        for (CompiledRecipeKey key : selectedKeys) {
            rules.add(new RecipeRule("ban_rec:" + key.shortString(), scope, RuleStrength.hardBan, key));
        }
        if (controller != null) {
            controller.refine(new ApplyRulesFeedback(rules, persistToWorld), null);
        }
        hide();
        return true;
    }

    public boolean commitBlockCategory() {
        if (systemId == null) {
            return false;
        }
        if (graphOverride != null) {
            shellContext.toast(CirrusLangs.Workbench.Copilot.appliedOption);
            hide();
            return true;
        }
        PlannerWorkbenchController controller = shellContext.activeController();
        GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
        SystemRule rule = new SystemRule("ban_sys:" + systemId, scope, RuleStrength.hardBan, systemId, false);
        if (controller != null) {
            controller.refine(new ApplyRulesFeedback(List.of(rule), persistToWorld), null);
        }
        hide();
        return true;
    }

    public List<CompiledRecipe> filteredRecipes() {
        Namespace sys = systemId;
        CompiledRecipeGraph graph = graphOverride != null ? graphOverride : shellContext.activeGraph();
        if (sys == null || graph == null) {
            return List.of();
        }
        Set<CompiledRecipeKey> activeInPlan = activePlanRecipeKeys();
        List<CompiledRecipe> all = graph.recipesInSystem(sys);
        String needle = filterQuery.trim().toLowerCase(Locale.ROOT);
        List<CompiledRecipe> out = new ArrayList<>(all.size());
        for (CompiledRecipe recipe : all) {
            if (needle.isEmpty() || matchesFilter(recipe, needle)) {
                out.add(recipe);
            }
        }
        out.sort(
            Comparator.comparing((CompiledRecipe r) -> !r.key().equals(highlightRecipe))
                    .thenComparing((CompiledRecipe r) -> !activeInPlan.contains(r.key()))
                    .thenComparing(r -> r.key().shortString())
        );
        return out;
    }

    private Set<CompiledRecipeKey> activePlanRecipeKeys() {
        Set<CompiledRecipeKey> active = new LinkedHashSet<>();
        WorkbenchUiSnapshot snap = snapshotOverride != null ? snapshotOverride : shellContext.activeSnapshot();
        ProductionPlan plan = snap.selectedPlan().orElse(null);
        if (plan != null) {
            for (PlanStep step : plan.steps()) {
                if (step instanceof CraftStep craft) {
                    active.add(craft.recipeKey());
                }
            }
        }
        return active;
    }

    private static boolean matchesFilter(CompiledRecipe recipe, String needle) {
        if (recipe.key().shortString().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        for (var out : recipe.outputs()) {
            if (out.resource().displayId().toLowerCase(Locale.ROOT).contains(needle)
                    || CoPilotPaint.resourceName(out.resource()).getString().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        for (var in : recipe.inputs()) {
            if (!in.candidates().isEmpty()) {
                StackKey first = in.candidates().get(0);
                if (first.displayId().toLowerCase(Locale.ROOT).contains(needle)
                        || CoPilotPaint.resourceName(first).getString().toLowerCase(Locale.ROOT).contains(needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private int maxListScroll() {
        if (listViewportRect == null) {
            return 0;
        }
        List<CompiledRecipe> recipes = filteredRecipes();
        int totalH = recipes.size() * rowHeight + Math.max(0, recipes.size() - 1) * rowGap;
        return Math.max(0, totalH - listViewportRect.height());
    }

    private boolean handleClick(int lx, int ly) {
        if (closeRect != null && closeRect.contains(lx, ly)) {
            hide();
            return true;
        }
        if (filterClearRect != null && filterClearRect.contains(lx, ly)) {
            filterQuery = "";
            scrollY = 0;
            filterFocused = true;
            if (scene() != null) scene().requestFocus(this);
            return true;
        }
        if (filterRect != null && filterRect.contains(lx, ly)) {
            filterFocused = true;
            if (scene() != null) scene().requestFocus(this);
            return true;
        }
        filterFocused = false;
        if (selectAllRect != null && selectAllRect.contains(lx, ly)) {
            selectAllFiltered();
            return true;
        }
        if (clearAllRect != null && clearAllRect.contains(lx, ly)) {
            clearSelection();
            return true;
        }
        if (cancelRect != null && cancelRect.contains(lx, ly)) {
            hide();
            return true;
        }
        if (blockSelectedRect != null && blockSelectedRect.contains(lx, ly)) {
            return commitBlockSelected();
        }
        if (blockCategoryRect != null && blockCategoryRect.contains(lx, ly)) {
            return commitBlockCategory();
        }
        if (listViewportRect != null && listViewportRect.contains(lx, ly)) {
            for (RowHit hit : rowHits) {
                if (hit.rowRect.contains(lx, ly)) {
                    toggleSelection(hit.recipe.key());
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        rowHits.clear();
        slotHits.clear();
        if (!isOpen()) {
            return;
        }
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        CirrusPalette palette = shellContext.palette();
        Namespace sys = Objects.requireNonNull(systemId);
        List<CompiledRecipe> recipes = filteredRecipes();
        Set<CompiledRecipeKey> activeKeys = activePlanRecipeKeys();

        // Floating OreUI panel with subtle amber/gold highlight border
        OreUiPaint.popover(canvas, 0, 0, w, h, palette);
        canvas.strokeRect(1, 1, w - 2, h - 2, palette.advisoryDiscouraged(), 1);

        // Header
        OreUiPaint.headerBand(canvas, 1, 1, w - 2, headerHeight - 1, palette, false);
        StackKey categoryIcon = recipes.isEmpty() ? null : DecisionIcons.primaryMachineIcon(recipes.get(0));
        int iconX = pad;
        int iconY = (headerHeight - 20) / 2;
        int titleX;
        if (categoryIcon != null) {
            CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(categoryIcon, 1L), iconX, iconY, 20, palette);
            titleX = iconX + 26;
        } else {
            titleX = pad;
        }

        closeRect = new Rect(w - pad - 18, (headerHeight - 18) / 2, 18, 18);
        boolean closeHover = closeRect.contains(mouseX, mouseY);
        boolean closeDown = isPressed(closeRect, closeHover);
        OreUiPaint.raisedButton(
            canvas,
            closeRect.x(),
            closeRect.y(),
            closeRect.width(),
            closeRect.height(),
            palette,
            closeDown,
            closeHover,
            false,
            false
        );
        DecisionIcons.drawCross(
            canvas,
            closeRect.x() + 6,
            closeRect.y() + (closeDown ? 7 : 5),
            OreUiPaint.buttonPrimaryTextColor(palette, closeHover && !closeDown)
        );

        int titleMaxW = Math.max(40, closeRect.x() - titleX - 6);
        Component sysTitle = CoPilotPaint.systemDisplayName(sys);
        DecisionIcons.drawHorizontalMarqueeOrText(
            canvas,
            sysTitle,
            titleX,
            6,
            titleMaxW,
            12,
            palette.textPrimary(),
            ChromeText.hit(mouseX, mouseY, titleX, 4, titleMaxW, 14)
        );
        DecisionIcons.drawHorizontalMarqueeOrText(
            canvas,
            Component.literal(sys.toString()),
            titleX,
            18,
            titleMaxW,
            12,
            palette.textMuted(),
            ChromeText.hit(mouseX, mouseY, titleX, 17, titleMaxW, 14)
        );

        // Toolbar: Filter input + Select All + Clear
        int toolY = headerHeight + 6;
        Component allLabel = CirrusLangs.Workbench.Copilot.similarSelectAll.get();
        Component clearLabel = CirrusLangs.Workbench.Copilot.similarClear.get();
        int allW = DecisionIcons.measureButtonWidth(canvas, allLabel, 32, 6);
        int clearW = DecisionIcons.measureButtonWidth(canvas, clearLabel, 32, 6);
        clearAllRect = new Rect(w - pad - clearW, toolY, clearW, toolbarHeight);
        selectAllRect = new Rect(clearAllRect.x() - 4 - allW, toolY, allW, toolbarHeight);
        int filterW = Math.max(60, selectAllRect.x() - pad - 6);
        filterRect = new Rect(pad, toolY, filterW, toolbarHeight);

        OreUiPaint.searchField(canvas, filterRect.x(), filterRect.y(), filterRect.width(), filterRect.height(), palette, filterFocused);
        DecisionIcons.drawSearchLoupe(canvas, filterRect.x() + 5, filterRect.y() + 7, palette.textMuted());
        boolean hasQuery = !filterQuery.isEmpty();
        Component displayQuery = hasQuery
                ? Component.literal(filterQuery)
                : CirrusLangs.Workbench.Copilot.similarFilterPlaceholder.get();
        int qMaxW = Math.max(20, filterRect.width() - (hasQuery ? 32 : 18));
        DecisionIcons.drawHorizontalMarqueeOrText(
            canvas,
            displayQuery,
            filterRect.x() + 16,
            ChromeText.centeredY(filterRect.y(), filterRect.height(), canvas),
            qMaxW,
            filterRect.height(),
            hasQuery ? palette.textPrimary() : palette.textMuted(),
            false
        );
        if (hasQuery) {
            filterClearRect = new Rect(filterRect.right() - 16, filterRect.y() + 2, 14, filterRect.height() - 4);
            DecisionIcons.drawCross(
                canvas,
                filterClearRect.x() + 4,
                filterClearRect.y() + 6,
                filterClearRect.contains(mouseX, mouseY) ? palette.focusRing() : palette.textMuted()
            );
        } else {
            filterClearRect = null;
        }

        boolean allHover = selectAllRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            selectAllRect,
            allLabel,
            DecisionIcons.ButtonTone.neutral,
            false,
            allHover,
            isPressed(selectAllRect, allHover),
            recipes.isEmpty(),
            palette
        );
        boolean clearHover = clearAllRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            clearAllRect,
            clearLabel,
            DecisionIcons.ButtonTone.neutral,
            false,
            clearHover,
            isPressed(clearAllRect, clearHover),
            selectedKeys.isEmpty(),
            palette
        );

        // Scrollable checklist
        int listTop = toolY + toolbarHeight + 6;
        int footerY = h - footerHeight - 2;
        int listH = Math.max(24, footerY - listTop - 6);
        listViewportRect = new Rect(pad, listTop, w - pad * 2, listH);

        canvas.fill(listViewportRect.x(), listViewportRect.y(), listViewportRect.width(), listViewportRect.height(), palette.recessedSurface());
        canvas.strokeRect(listViewportRect.x(), listViewportRect.y(), listViewportRect.width(), listViewportRect.height(), OreUiPaint.cardDivider(palette), 1);

        if (recipes.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                CirrusLangs.Workbench.Copilot.similarEmpty.get(),
                listViewportRect.x() + 8,
                ChromeText.centeredY(listViewportRect.y(), listViewportRect.height(), canvas),
                palette.textMuted()
            );
        } else {
            int totalH = recipes.size() * rowHeight + Math.max(0, recipes.size() - 1) * rowGap;
            int maxScroll = Math.max(0, totalH - (listH - 6));
            scrollY = Math.max(0, Math.min(maxScroll, scrollY));
            int sbReserve = maxScroll > 0 ? 8 : 0;
            int innerX = listViewportRect.x() + 3;
            int innerY = listViewportRect.y() + 3;
            int innerH = Math.max(12, listH - 6);
            int rowW = Math.max(40, listViewportRect.width() - 6 - sbReserve);
            Component inUseBadge = CirrusLangs.Workbench.Copilot.badgeInUse.get();
            int inUseW = canvas.font().width(inUseBadge) + 10;

            canvas.withClip(innerX, innerY, rowW, innerH, () -> {
                for (int i = 0; i < recipes.size(); i++) {
                    int ry = innerY + i * (rowHeight + rowGap) - scrollY;
                    if (ry + rowHeight < innerY || ry > innerY + innerH) {
                        continue;
                    }
                    CompiledRecipe rec = recipes.get(i);
                    boolean checked = selectedKeys.contains(rec.key());
                    boolean inUse = activeKeys.contains(rec.key());
                    Rect rowRect = new Rect(innerX, ry, rowW, rowHeight);
                    boolean hover = rowRect.contains(mouseX, mouseY) && mouseY >= innerY && mouseY < innerY + innerH;

                    int rowBg = checked
                            ? OreUiPaint.withAlpha(palette.advisoryDiscouraged(), OreUiPaint.isDark(palette) ? 0.14f : 0.10f)
                            : (hover ? palette.cardSurfaceHover() : palette.cardSurface());
                    canvas.fill(rowRect.x(), rowRect.y(), rowRect.width(), rowRect.height(), rowBg);
                    canvas.strokeRect(
                        rowRect.x(),
                        rowRect.y(),
                        rowRect.width(),
                        rowRect.height(),
                        checked ? palette.advisoryDiscouraged() : (hover ? palette.focusRing() : OreUiPaint.cardDivider(palette)),
                        1
                    );

                    Rect checkRect = new Rect(rowRect.x() + 4, rowRect.y() + (rowHeight - 14) / 2, 14, 14);
                    OreUiPaint.checkbox(canvas, checkRect.x(), checkRect.y(), 14, checked, hover, palette);

                    int flowX = checkRect.right() + 5;
                    int rightReserve = inUse ? inUseW + 6 : 6;
                    int flowMaxW = Math.min(132, Math.max(60, (rowW - (flowX - rowRect.x()) - rightReserve) / 2 + 24));
                    int usedFlow = DecisionIcons.drawMiniRecipeFlow(
                        canvas,
                        rec,
                        flowX,
                        rowRect.y() + (rowHeight - 18) / 2,
                        flowMaxW,
                        18,
                        palette,
                        hover ? mouseX : -1,
                        hover ? mouseY : -1,
                        slotHits
                    );

                    int nameX = flowX + usedFlow + 4;
                    int nameLimit = rowRect.right() - rightReserve;
                    if (nameLimit - nameX >= 28 && !rec.outputs().isEmpty()) {
                        Component outName = CoPilotPaint.resourceName(rec.outputs().get(0).resource());
                        DecisionIcons.drawHorizontalMarqueeOrText(
                            canvas,
                            outName,
                            nameX,
                            ChromeText.centeredY(rowRect.y(), rowHeight, canvas),
                            nameLimit - nameX,
                            rowHeight,
                            palette.textPrimary(),
                            hover
                        );
                    }

                    if (inUse) {
                        OreUiPaint.tagPill(
                            canvas,
                            rowRect.right() - inUseW - 3,
                            rowRect.y() + (rowHeight - 13) / 2,
                            13,
                            inUseBadge,
                            palette.focusRing(),
                            palette
                        );
                    }
                    rowHits.add(new RowHit(rowRect, checkRect, rec, inUse));
                }
            });

            if (maxScroll > 0) {
                OreUiPaint.scrollbarVertical(
                    canvas,
                    listViewportRect.right() - 7,
                    innerY,
                    5,
                    innerH,
                    scrollY,
                    maxScroll,
                    innerH,
                    totalH,
                    palette,
                    1.0f
                );
            }
        }

        // Footer: selected count + Cancel / Block Selected / Block Category
        OreUiPaint.footerBand(canvas, 1, footerY, w - 2, footerHeight, palette, false);
        String countStr = selectedKeys.size() + "/" + recipes.size();
        CoPilotPaint.text(
            canvas,
            Component.literal(countStr),
            pad,
            ChromeText.centeredY(footerY, footerHeight, canvas),
            palette.textMuted()
        );

        Component cancelLbl = CirrusLangs.Workbench.Copilot.similarCancel.get();
        Component selLbl = CirrusLangs.Workbench.Copilot.similarBlockSelected.get();
        Component catLbl = CirrusLangs.Workbench.Copilot.similarBlockCategory.get();
        int btnH = 20;
        int btnY = footerY + (footerHeight - btnH) / 2 + 1;
        int catW = DecisionIcons.measureButtonWidth(canvas, catLbl, 54, 7);
        int selW = DecisionIcons.measureButtonWidth(canvas, selLbl, 54, 7);
        int canW = DecisionIcons.measureButtonWidth(canvas, cancelLbl, 36, 6);

        blockCategoryRect = new Rect(w - pad - catW, btnY, catW, btnH);
        blockSelectedRect = new Rect(blockCategoryRect.x() - 4 - selW, btnY, selW, btnH);
        cancelRect = new Rect(blockSelectedRect.x() - 4 - canW, btnY, canW, btnH);

        boolean cancelHover = cancelRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            cancelRect,
            cancelLbl,
            DecisionIcons.ButtonTone.neutral,
            false,
            cancelHover,
            isPressed(cancelRect, cancelHover),
            false,
            palette
        );
        boolean selHover = blockSelectedRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            blockSelectedRect,
            selLbl,
            DecisionIcons.ButtonTone.danger,
            false,
            selHover,
            isPressed(blockSelectedRect, selHover),
            selectedKeys.isEmpty(),
            palette
        );
        boolean catHover = blockCategoryRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            blockCategoryRect,
            catLbl,
            DecisionIcons.ButtonTone.warning,
            false,
            catHover,
            isPressed(blockCategoryRect, catHover),
            false,
            palette
        );
    }

    private boolean isPressed(@Nullable Rect rect, boolean hovered) {
        return hovered && rect != null && pressedX >= 0 && rect.contains(pressedX, pressedY);
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (!isOpen()) {
            return null;
        }
        int lx = (int) localX;
        int ly = (int) localY;
        for (DecisionIcons.SlotHit hit : slotHits) {
            if (hit.rect().contains(lx, ly)) {
                return DecisionIcons.tooltipForSlotHit(hit);
            }
        }
        for (RowHit hit : rowHits) {
            if (hit.rowRect.contains(lx, ly)) {
                StackKey icon = hit.recipe.outputs().isEmpty() ? null : hit.recipe.outputs().get(0).resource();
                Component title = icon != null
                        ? CoPilotPaint.resourceName(icon)
                        : Component.literal(hit.recipe.key().shortString());
                OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title)
                        .icon(icon)
                        .subtitle(hit.recipe.key().shortString());
                if (hit.inUse) {
                    builder.badge(CirrusLangs.Workbench.Copilot.badgeInUse.get(), OreUiRichTooltip.Tone.accent);
                }
                return builder.build();
            }
        }
        if (blockCategoryRect != null && blockCategoryRect.contains(lx, ly) && systemId != null) {
            return OreUiRichTooltip.builder(CirrusLangs.Workbench.Copilot.similarBlockCategory.get())
                    .subtitle(systemId.toString())
                    .text(CirrusLangs.Workbench.Copilot.tooltipBlockSimilar.get(), OreUiRichTooltip.Tone.warning)
                    .build();
        }
        return null;
    }
}
