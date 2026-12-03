package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.api.recipe.execution.overlay.OverlayMaterialRequirement;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusControlChrome;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.maxHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;

/**
 * Live material accounting panel aligned pixel-for-pixel with PlanFlow's material dock:
 * single recessed OreUI container, header with ready/total pill, split readiness bar,
 * animated expanding search input, floating icon-only options popover trigger, and a tight
 * left-aligned 27x22 material tile grid.
 */
public final class ExecutionMaterialsPanelWidget extends Widget implements OreUiTooltipProvider {

    public static final int headerH = ExecutionCockpitTheme.sectionHeaderHeight;
    private static final int tileW = 27;
    private static final int tileH = 22;
    private static final int tileGapX = 2;
    private static final int tileGapY = 1;
    private static final int tilePitchX = tileW + tileGapX;
    private static final int tilePitchY = tileH + tileGapY;
    private static final int gridPadX = 4;
    private static final int gridPadTop = 3;
    private static final int gridPadBot = 4;
    private static final int searchCollapsedW = 14;

    public enum FilterMode {
        all, missing, ready;

        public FilterMode next() {
            return switch (this) {
                case all -> missing;
                case missing -> ready;
                case ready -> all;
            };
        }
    }

    public enum SortMode {
        shortfall, progress, required, name, stage;

        public SortMode next() {
            return switch (this) {
                case shortfall -> progress;
                case progress -> required;
                case required -> name;
                case name -> stage;
                case stage -> shortfall;
            };
        }

        public boolean defaultAscending() {
            return this == name || this == stage || this == progress;
        }
    }

    private record RowHit(Rect rect, OverlayMaterialRequirement req) {}

    private final MainPanel cockpit;
    private final OreUiMotion.SmoothValue smoothHeight = new OreUiMotion.SmoothValue();
    private final OreUiMotion.SmoothValue searchExpandAnim = new OreUiMotion.SmoothValue();
    private final List<RowHit> rowHits = new ArrayList<>();

    private boolean collapsed;
    private FilterMode filterMode = FilterMode.all;
    private SortMode sortMode = SortMode.shortfall;
    private boolean ascending;
    private boolean searchOpen;
    private String searchQuery = "";
    private int lastAppliedMaxHeight = -1;
    private boolean animatingCollapse;

    private @Nullable Rect headerRect;
    private @Nullable Rect optionsBtnRect;
    private @Nullable Rect searchRect;
    private @Nullable Rect searchClearRect;

    public ExecutionMaterialsPanelWidget(MainPanel cockpit) {
        this.cockpit = cockpit;
        setInteractive(true);
        setFocusable(true);
        applyFlexStyle();

        // Acquire keyboard focus on press for search, and consume options trigger press so MainPanel does not close-then-reopen the popover
        onMouseClicked((input, ctx) -> {
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());
            if ((searchClearRect != null && searchClearRect.contains(lx, ly))
                    || (searchRect != null && searchRect.contains(lx, ly))) {
                if (scene() != null) {
                    scene().requestFocus(this);
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (optionsBtnRect != null && optionsBtnRect.contains(lx, ly)) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onMouseClick((input, clickCount, ctx) -> {
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());

            if (input.isRightClick()) {
                if (searchRect != null && searchRect.contains(lx, ly)) {
                    if (!searchQuery.isEmpty()) {
                        searchQuery = "";
                        CirrusUiSound.playClickSound();
                    }
                    searchOpen = true;
                    if (scene() != null) {
                        scene().requestFocus(this);
                    }
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }

            if (searchClearRect != null && searchClearRect.contains(lx, ly)) {
                searchQuery = "";
                searchOpen = false;
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }

            if (searchRect != null && searchRect.contains(lx, ly)) {
                if (collapsed) {
                    setCollapsed(false);
                }
                cockpit.closeMaterialsOptionsPopover();
                searchOpen = true;
                if (scene() != null) {
                    scene().requestFocus(this);
                }
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }

            if (optionsBtnRect != null && optionsBtnRect.contains(lx, ly)) {
                if (collapsed) {
                    setCollapsed(false);
                }
                collapseEmptySearch();
                cockpit.toggleMaterialsOptionsPopover();
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }

            if (headerRect != null && headerRect.contains(lx, ly)) {
                collapseEmptySearch();
                cockpit.closeMaterialsOptionsPopover();
                setCollapsed(!collapsed);
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }

            collapseEmptySearch();
            if (cockpit.isMaterialsOptionsOpen()) {
                cockpit.closeMaterialsOptionsPopover();
            }
            return EventDispatch.pass;
        });

        onKeyPressed((input, ctx) -> {
            if (!searchOpen) {
                return EventDispatch.pass;
            }
            int key = input.key().getValue();
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (!searchQuery.isEmpty()) {
                    searchQuery = "";
                } else {
                    searchOpen = false;
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (input.isCtrlDown()) {
                    searchQuery = "";
                } else if (!searchQuery.isEmpty()) {
                    searchQuery = searchQuery.substring(0, searchQuery.length() - 1);
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                if (searchQuery.isEmpty()) {
                    searchOpen = false;
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            // Consume regular typing keys while search is active so Minecraft (E) and JEI (R/U/A) do not intercept them
            if (!input.isCtrlDown() && !input.isAltDown() && isTypingKey(key)) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onCharTyped((codePoint, modifiers, ctx) -> {
            if (!searchOpen || Character.isISOControl(codePoint)) {
                return EventDispatch.pass;
            }
            if (searchQuery.length() < 32) {
                searchQuery = searchQuery + new String(Character.toChars(codePoint));
            }
            ctx.consume();
            return EventDispatch.consumed;
        });
    }

    private static boolean isTypingKey(int key) {
        return key == GLFW.GLFW_KEY_SPACE
                || key == GLFW.GLFW_KEY_DELETE
                || (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9)
                || (key >= GLFW.GLFW_KEY_A && key <= GLFW.GLFW_KEY_Z)
                || key == GLFW.GLFW_KEY_MINUS
                || key == GLFW.GLFW_KEY_EQUAL
                || key == GLFW.GLFW_KEY_LEFT_BRACKET
                || key == GLFW.GLFW_KEY_RIGHT_BRACKET
                || key == GLFW.GLFW_KEY_SEMICOLON
                || key == GLFW.GLFW_KEY_APOSTROPHE
                || key == GLFW.GLFW_KEY_COMMA
                || key == GLFW.GLFW_KEY_PERIOD
                || key == GLFW.GLFW_KEY_SLASH
                || key == GLFW.GLFW_KEY_BACKSLASH
                || key == GLFW.GLFW_KEY_GRAVE_ACCENT;
    }

    private void collapseEmptySearch() {
        if (searchOpen && searchQuery.isEmpty()) {
            searchOpen = false;
        }
    }

    private void applyFlexStyle() {
        applyFlexStyleForCount(4);
    }

    private int gridColumns(int panelWidth) {
        int innerW = Math.max(tileW, panelWidth - gridPadX * 2);
        return Math.max(1, (innerW + tileGapX) / tilePitchX);
    }

    private void applyFlexStyleForCount(int visibleCount) {
        int effW = width() > 0 ? width() : 240;
        int cols = gridColumns(effW);
        int rows = visibleCount <= 0 ? 1 : (visibleCount + cols - 1) / cols;
        int gridBodyH = visibleCount <= 0 ? 26 : (gridPadTop + rows * tilePitchY - tileGapY + gridPadBot);
        int targetH = headerH + gridBodyH;
        int desired = collapsed ? headerH : targetH;
        if (!smoothHeight.initialized()) {
            smoothHeight.snap(desired, System.nanoTime());
        }
        float current = animatingCollapse ? smoothHeight.update(desired, 18.0f) : desired;
        int animH = Math.max(headerH, Math.min(targetH, Math.round(current)));
        if (animatingCollapse && Math.abs(current - desired) <= 0.6f) {
            animatingCollapse = false;
            animH = desired;
        }
        if (lastAppliedMaxHeight != animH) {
            lastAppliedMaxHeight = animH;
            useStyle(heightOf(animH), flexGrow(0), flexShrink(0), minHeight(animH), maxHeight(animH), minWidth(0));
        }
    }

    public boolean collapsed() {
        return collapsed;
    }

    public void setCollapsed(boolean collapsed) {
        if (this.collapsed != collapsed) {
            int currentH = height() > 0 ? height() : (this.collapsed ? headerH : 64);
            smoothHeight.snap(currentH, System.nanoTime());
            this.collapsed = collapsed;
            this.animatingCollapse = true;
            applyFlexStyle();
        }
    }

    public boolean missingOnly() {
        return filterMode == FilterMode.missing;
    }

    public void setMissingOnly(boolean missingOnly) {
        this.filterMode = missingOnly ? FilterMode.missing : FilterMode.all;
    }

    public FilterMode filterMode() {
        return filterMode;
    }

    public void setFilterMode(FilterMode filterMode) {
        this.filterMode = filterMode;
    }

    public SortMode sortMode() {
        return sortMode;
    }

    public void setSortMode(SortMode sortMode) {
        this.sortMode = sortMode;
        this.ascending = sortMode.defaultAscending();
    }

    public boolean ascending() {
        return ascending;
    }

    public void setAscending(boolean ascending) {
        this.ascending = ascending;
    }

    public boolean searchOpen() {
        return searchOpen;
    }

    public void setSearchOpen(boolean open) {
        this.searchOpen = open;
        if (!open) {
            this.searchQuery = "";
        }
        this.searchExpandAnim.snap(open ? 1f : 0f, System.nanoTime());
    }

    public String searchQuery() {
        return searchQuery;
    }

    public void setSearchQuery(String query) {
        this.searchQuery = query == null ? "" : query;
        if (!this.searchQuery.isEmpty()) {
            this.searchOpen = true;
            this.searchExpandAnim.snap(1f, System.nanoTime());
        }
    }

    public @Nullable Rect optionsAnchorInPanel(MainPanel panel) {
        if (optionsBtnRect == null || !lifecycle().mounted() || !panel.lifecycle().mounted()) {
            return null;
        }
        FloatPos sceneTL = localToScene(optionsBtnRect.x(), optionsBtnRect.y());
        FloatPos panelTL = panel.sceneToLocal(sceneTL.x(), sceneTL.y());
        return new Rect(
            (int) Math.round(panelTL.x()),
            (int) Math.round(panelTL.y()),
            optionsBtnRect.width(),
            optionsBtnRect.height()
        );
    }

    public List<OverlayMaterialRequirement> visibleMaterials() {
        return filterAndSort(
            cockpit.sortedMaterials(),
            filterMode,
            sortMode,
            ascending,
            searchQuery,
            cockpit.stageModel()
        );
    }

    public static List<OverlayMaterialRequirement> filterAndSort(
        List<OverlayMaterialRequirement> source,
        FilterMode filter,
        SortMode sort,
        boolean ascending,
        String query,
        ExecutionStageModel stageModel
    ) {
        String norm = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<OverlayMaterialRequirement> out = new ArrayList<>(source.size());
        for (OverlayMaterialRequirement req : source) {
            if (filter == FilterMode.missing && req.missing() <= 0L) {
                continue;
            }
            if (filter == FilterMode.ready && req.missing() > 0L) {
                continue;
            }
            if (!norm.isEmpty()) {
                String label = ExecutionOverlayContentHelper.label(req.material()).toLowerCase(Locale.ROOT);
                String key = ExecutionOverlayContentHelper.recipeContentKey(req.material()).toLowerCase(Locale.ROOT);
                if (!label.contains(norm) && !key.contains(norm)) {
                    continue;
                }
            }
            out.add(req);
        }

        Comparator<OverlayMaterialRequirement> cmp = switch (sort) {
            case shortfall -> Comparator.comparingLong(OverlayMaterialRequirement::missing)
                    .thenComparingLong(OverlayMaterialRequirement::required);
            case progress -> Comparator.comparingDouble(ExecutionMaterialsPanelWidget::readinessRatio)
                    .thenComparingLong(OverlayMaterialRequirement::missing);
            case required -> Comparator.comparingLong(OverlayMaterialRequirement::required)
                    .thenComparingLong(OverlayMaterialRequirement::missing);
            case name -> Comparator
                    .comparing(req -> ExecutionOverlayContentHelper.label(req.material()).toLowerCase(Locale.ROOT));
            case stage -> Comparator.comparingInt(
                (OverlayMaterialRequirement req) -> stageModel.firstStageIndexForMaterial(req.material())
            ).thenComparingLong(req -> -req.missing());
        };
        if (!ascending) {
            cmp = cmp.reversed();
        }
        out.sort(cmp);
        return out;
    }

    private static double readinessRatio(OverlayMaterialRequirement req) {
        if (req.required() <= 0L) {
            return 1.0d;
        }
        return Math.min(1.0d, req.available() / (double) req.required());
    }

    static Component filterLabel(FilterMode mode) {
        return switch (mode) {
            case all -> CirrusLangs.Execution.Cockpit.matFilterAll.get();
            case missing -> CirrusLangs.Execution.Cockpit.matFilterMissing.get();
            case ready -> CirrusLangs.Execution.Cockpit.matFilterReady.get();
        };
    }

    static Component sortLabel(SortMode mode) {
        return switch (mode) {
            case shortfall -> CirrusLangs.Execution.Cockpit.matSortShortfall.get();
            case progress -> CirrusLangs.Execution.Cockpit.matSortProgress.get();
            case required -> CirrusLangs.Execution.Cockpit.matSortRequired.get();
            case name -> CirrusLangs.Execution.Cockpit.matSortName.get();
            case stage -> CirrusLangs.Execution.Cockpit.matSortStage.get();
        };
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (searchRect != null && searchRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.matSearchTip.get())
                    .badge(searchOpen ? "TYPING" : "SEARCH", OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.matSearchTipDesc.get(), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        if (optionsBtnRect != null && optionsBtnRect.contains(localX, localY)) {
            Component summary = Component.literal(
                filterLabel(filterMode).getString()
                        + " \u00b7 "
                        + sortLabel(sortMode).getString()
                        + (ascending ? " \u2191" : " \u2193")
            );
            return OreUiRichTooltip.builder(CirrusLangs.Calculator.Jei.PlanFlow.dockMenuTitle.get())
                    .badge(cockpit.isMaterialsOptionsOpen() ? "OPEN" : "OPTIONS", OreUiRichTooltip.Tone.accent)
                    .text(summary, OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        if (headerRect != null && headerRect.contains(localX, localY)) {
            return OreUiRichTooltip
                    .builder(
                        collapsed
                                ? CirrusLangs.Execution.Cockpit.matTipExpand.get()
                                : CirrusLangs.Execution.Cockpit.matTipFold.get()
                    ).badge(collapsed ? "EXPAND" : "FOLD", OreUiRichTooltip.Tone.secondary)
                    .text(CirrusLangs.Execution.Cockpit.matTipFoldDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        for (RowHit hit : rowHits) {
            if (hit.rect().contains(localX, localY)) {
                return buildMaterialTooltip(hit.req());
            }
        }
        return null;
    }

    private OreUiRichTooltip buildMaterialTooltip(OverlayMaterialRequirement req) {
        String name = ExecutionOverlayContentHelper.label(req.material());
        var preview = RecipeContentSlotWidget.previewStack(req.material());
        OreUiRichTooltip.Builder b = OreUiRichTooltip.builder(name);
        if (preview != null) {
            b.icon(preview);
        }
        b.badge(
            req.missing() > 0L
                    ? CirrusLangs.Execution.Cockpit.matBadgeMissing.get(formatCount(req.missing()))
                    : CirrusLangs.Execution.Cockpit.matBadgeReady.get(),
            req.missing() > 0L ? OreUiRichTooltip.Tone.warning : OreUiRichTooltip.Tone.positive
        );
        b.keyValue(
            CirrusLangs.Execution.Cockpit.matKvRequired.get(),
            Component.literal(formatCount(req.required())),
            OreUiRichTooltip.Tone.primary
        );
        b.keyValue(
            CirrusLangs.Execution.Cockpit.matKvOwned.get(),
            Component.literal(formatCount(req.available())),
            OreUiRichTooltip.Tone.positive
        );
        if (req.missing() > 0L) {
            b.keyValue(
                CirrusLangs.Execution.Cockpit.matKvMissing.get(),
                Component.literal(formatCount(req.missing())),
                OreUiRichTooltip.Tone.warning
            );
        }
        int firstStage = cockpit.stageModel().firstStageIndexForMaterial(req.material());
        if (firstStage < Integer.MAX_VALUE) {
            b.keyValue(
                CirrusLangs.Execution.Cockpit.matSortStage.get(),
                Component.literal("#" + (firstStage + 1)),
                OreUiRichTooltip.Tone.accent
            );
        }
        double ratio = readinessRatio(req);
        b.meter(
            CirrusLangs.Execution.Cockpit.matKvProgress.get(),
            ratio,
            Component.literal(Math.round(ratio * 100.0) + "%"),
            req.missing() > 0L ? OreUiRichTooltip.Tone.warning : OreUiRichTooltip.Tone.positive
        );
        return b.build();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        WorkbenchThemeMode mode = ExecutionCockpitTheme.mode(this);
        CirrusPalette p = ExecutionCockpitTheme.palette(this);
        rowHits.clear();
        optionsBtnRect = null;
        searchRect = null;
        searchClearRect = null;

        // Single unified recessed OreUI dock surface matching PlanFlowRecipeCategory (no double-nested box!)
        canvas.texture(CirrusTextures.Workbench.recessed(mode), 0, 0, w, h);

        List<OverlayMaterialRequirement> shown = visibleMaterials();
        applyFlexStyleForCount(shown.size());

        List<OverlayMaterialRequirement> all = cockpit.sortedMaterials();
        int totalCount = all.size();
        int missingCount = cockpit.missingMaterialCount();
        int readyCount = Math.max(0, totalCount - missingCount);
        int headerAccent = totalCount == 0
                ? p.focusRing()
                : (missingCount == 0 ? p.costS() : (readyCount > 0 ? p.costH() : p.ruleHardBan()));

        headerRect = new Rect(0, 0, w, headerH);
        int foldRightLimit = ExecutionCockpitTheme.drawSectionHeaderChrome(
            canvas,
            0,
            0,
            w,
            headerH,
            mode,
            p,
            headerAccent,
            mode == WorkbenchThemeMode.obsidianBlueprint
                    ? CirrusTextures.Icon.databaseSelect
                    : CirrusTextures.Icon.databaseUnselect,
            collapsed,
            headerRect.contains(mouseX, mouseY),
            true
        );

        int btnY = (headerH - 14) / 2;
        int btnH = 14;
        int rightLimit = foldRightLimit;

        // 1. PlanFlow-style [wrench + caret] floating options trigger button
        int optBtnW = 22;
        if (rightLimit - optBtnW >= 68) {
            optionsBtnRect = new Rect(rightLimit - optBtnW, btnY, optBtnW, btnH);
            boolean hasActiveFilter = filterMode != FilterMode.all || sortMode != SortMode.shortfall;
            ExecutionCockpitTheme.drawMenuTriggerButton(
                canvas,
                optionsBtnRect,
                mode,
                p,
                cockpit.isMaterialsOptionsOpen() || hasActiveFilter,
                mouseX,
                mouseY
            );
            rightLimit = optionsBtnRect.x() - 3;
        }

        // 2. Independent animated expanding Search button -> stretches leftward across the header when clicked
        float targetAnim = searchOpen || !searchQuery.isEmpty() ? 1f : 0f;
        float anim = searchExpandAnim.update(targetAnim, 18f);
        int titleX = ExecutionCockpitTheme.sectionTitleX(0, true);
        int maxSearchW = Math.max(searchCollapsedW, rightLimit - titleX);
        int curSearchW = Math.round(OreUiMotion.lerp(searchCollapsedW, maxSearchW, anim));
        if (rightLimit - titleX >= searchCollapsedW) {
            int sx = Math.max(titleX, rightLimit - curSearchW);
            int sw = Math.max(searchCollapsedW, rightLimit - sx);
            searchRect = new Rect(sx, btnY, sw, btnH);
            rightLimit = searchRect.x() - 4;
        }

        // Draw title, ready/total pill, and split progress bar in remaining left space (hidden cleanly when search expands over them)
        if (rightLimit > titleX + 18) {
            Component titleComp = CirrusLangs.Execution.Cockpit.matTitle.get();
            int titleW = Math.min(Math.max(16, rightLimit - titleX), ChromeText.width(canvas, titleComp));
            ChromeText.drawFitted(
                canvas,
                titleComp,
                titleX,
                ChromeText.centeredY(0, headerH, canvas),
                titleW,
                p.textPrimary()
            );

            int cursor = titleX + titleW + 5;
            if (totalCount > 0) {
                Component statComp = Component.literal(readyCount + "/" + totalCount);
                int statColor = missingCount == 0 ? p.costS() : (readyCount > 0 ? p.costH() : p.ruleHardBan());
                int statW = ChromeText.width(canvas, statComp) + 8;
                if (cursor + statW <= rightLimit) {
                    OreUiPaint.tagPill(canvas, cursor, (headerH - 13) / 2, 13, statComp, statColor, p);
                    cursor += statW + 5;
                }
                int meterAvail = rightLimit - cursor;
                if (meterAvail >= 18) {
                    int meterW = Math.min(64, meterAvail);
                    double coverage = readyCount / (double) totalCount;
                    ExecutionCockpitTheme.drawSplitProgressBar(canvas, cursor, (headerH - 6) / 2, meterW, 6, coverage, p);
                }
            }
        }

        // Render the expanding search button / field on top
        if (searchRect != null) {
            drawExpandingSearch(canvas, mode, p, anim, mouseX, mouseY);
        }

        if (collapsed || h <= headerH + 4) {
            return;
        }

        int viewX = 1;
        int viewY = headerH;
        int viewW = Math.max(0, w - 2);
        int viewH = Math.max(0, h - viewY - 1);
        if (viewH <= 4) {
            return;
        }

        // Tight left-aligned 27x22 tile grid matching PlanFlowRecipeCategory (gapX=2, gapY=1, startX=4, startY=headerH+3)
        canvas.withClip(viewX, viewY, viewW, viewH, () -> {
            if (shown.isEmpty()) {
                Component msg;
                if (totalCount == 0) {
                    msg = CirrusLangs.Execution.Cockpit.matEmptyNone.get();
                } else if (!searchQuery.isBlank() || filterMode == FilterMode.ready) {
                    msg = CirrusLangs.Execution.Cockpit.matNoMatch.get();
                } else {
                    msg = CirrusLangs.Execution.Cockpit.matEmptyReady.get();
                }
                int mw = ChromeText.width(canvas, msg);
                ChromeText.drawFitted(
                    canvas,
                    msg,
                    Math.max(gridPadX, (w - mw) / 2),
                    ChromeText.centeredY(viewY, viewH, canvas),
                    Math.max(20, w - gridPadX * 2),
                    totalCount == 0 || !searchQuery.isBlank() ? p.textMuted() : p.costS()
                );
                return;
            }

            int cols = gridColumns(w);
            int startX = gridPadX;
            int startY = viewY + gridPadTop;
            for (int i = 0; i < shown.size(); i++) {
                int col = i % cols;
                int rowIdx = i / cols;
                int tx = startX + col * tilePitchX;
                int ty = startY + rowIdx * tilePitchY;
                Rect tileRect = new Rect(tx, ty, tileW, tileH);
                OverlayMaterialRequirement req = shown.get(i);
                drawCompactMaterialTile(canvas, mode, p, tileRect, req, mouseX, mouseY, partialTicks);
                rowHits.add(new RowHit(tileRect, req));
            }
        });
    }

    private void drawExpandingSearch(
        SceneCanvas canvas,
        WorkbenchThemeMode mode,
        CirrusPalette p,
        float anim,
        int mouseX,
        int mouseY
    ) {
        if (searchRect == null) {
            return;
        }
        boolean sHover = searchRect.contains(mouseX, mouseY);
        if (anim < 0.12f) {
            OreUiPaint.raisedButton(
                canvas,
                searchRect.x(),
                searchRect.y(),
                searchRect.width(),
                searchRect.height(),
                p,
                false,
                sHover,
                false,
                false
            );
            WorkbenchThemeMode iconMode = OreUiPaint.buttonIconTheme(p, sHover);
            canvas.texture(
                CirrusThemeIcons.resolve(
                    sHover && OreUiPaint.isDark(p) ? CirrusTextures.Icon.searchSelected : CirrusTextures.Icon.search,
                    iconMode
                ),
                searchRect.x() + CirrusControlChrome.centeredIconX(searchRect.width(), 10),
                searchRect.y() + CirrusControlChrome.centeredIconY(searchRect.height(), 10, false),
                10,
                10
            );
        } else {
            OreUiPaint.searchField(
                canvas,
                searchRect.x(),
                searchRect.y(),
                searchRect.width(),
                searchRect.height(),
                p,
                searchOpen
            );
            canvas.texture(
                CirrusThemeIcons.resolve(
                    OreUiPaint.isDark(p) ? CirrusTextures.Icon.searchSelected : CirrusTextures.Icon.search,
                    mode
                ),
                searchRect.x() + 2,
                searchRect.y() + Math.max(1, (searchRect.height() - 10) / 2),
                10,
                10
            );

            boolean showFieldContents = searchOpen || !searchQuery.isEmpty() || anim >= 0.55f;
            int clearReserve = 0;
            if (showFieldContents && searchRect.width() >= 36) {
                searchClearRect = new Rect(searchRect.right() - 13, searchRect.y() + 1, 12, searchRect.height() - 2);
                boolean cHov = searchClearRect.contains(mouseX, mouseY);
                Component xMark = Component.literal("\u00d7");
                int xw = ChromeText.width(canvas, xMark);
                ChromeText.draw(
                    canvas,
                    xMark,
                    searchClearRect.x() + Math.max(1, (searchClearRect.width() - xw) / 2),
                    ChromeText.centeredY(searchRect.y(), searchRect.height(), canvas),
                    cHov ? p.textPrimary() : p.textMuted()
                );
                clearReserve = 14;
            }

            int textX = searchRect.x() + 14;
            int textW = Math.max(0, searchRect.width() - 16 - clearReserve);
            if (showFieldContents && textW > 8) {
                boolean empty = searchQuery.isEmpty();
                Component shownText = empty
                        ? CirrusLangs.Execution.Cockpit.matSearchPlaceholder.get()
                        : Component.literal(searchQuery);
                ChromeText.drawFitted(
                    canvas,
                    shownText,
                    textX,
                    ChromeText.centeredY(searchRect.y(), searchRect.height(), canvas),
                    textW,
                    empty ? p.textMuted() : p.textPrimary()
                );
                if (searchOpen && !OreUiMotion.reducedMotion() && ((OreUiMotion.nowMs() / 530L) % 2L == 0L)) {
                    int caretX = textX + (empty ? 0 : Math.min(textW - 1, ChromeText.width(canvas, shownText)));
                    canvas.fill(caretX, searchRect.y() + 2, 1, searchRect.height() - 4, p.focusRing());
                }
            }
        }
    }

    private void drawCompactMaterialTile(
        SceneCanvas canvas,
        WorkbenchThemeMode mode,
        CirrusPalette p,
        Rect r,
        OverlayMaterialRequirement req,
        int mouseX,
        int mouseY,
        float partialTicks
    ) {
        int x = r.x();
        int y = r.y();
        int w = r.width();
        int h = r.height();
        int barH = 4;
        int slotH = Math.max(18, h - barH);
        boolean hov = r.contains(mouseX, mouseY);
        boolean ready = req.missing() <= 0L;

        canvas.texture(CirrusTextures.Workbench.slotBase(mode), x, y, w, slotH);
        if (hov) {
            canvas.fill(x + 1, y + 1, w - 2, slotH - 2, OreUiPaint.withAlpha(p.focusRing(), 0.18f));
            canvas.strokeRect(x, y, w, slotH, p.focusRing(), 1);
        }

        int itemSize = 16;
        int itemX = x + (w - itemSize) / 2;
        int itemY = y + Math.max(1, (slotH - itemSize) / 2);
        ExecutionOverlayContentHelper.renderRecipeContent(canvas, req.material(), itemX, itemY, itemSize, itemSize, partialTicks);

        int expectedInk = ready ? OreUiSlotAmount.readyCountColor(p) : OreUiSlotAmount.tierColor(req.required(), p);
        drawSlotCornerLabel(canvas, x, y, w, slotH, formatCount(req.required()), false, expectedInk, p);
        if (!ready) {
            drawSlotCornerLabel(canvas, x, y, w, slotH, "-" + formatCount(req.missing()), true, OreUiSlotAmount.missingCountColor(p), p);
        }

        ExecutionCockpitTheme.drawSplitProgressBar(canvas, x, y + slotH, w, barH, readinessRatio(req), p);
    }

    private static void drawSlotCornerLabel(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotW,
        int slotH,
        String text,
        boolean topRight,
        int ink,
        CirrusPalette p
    ) {
        if (text.isEmpty() || slotW < 14 || slotH < 14) {
            return;
        }
        Font font = canvas.font();
        int rawW = Math.max(1, font.width(text));
        float maxW = Math.max(8f, slotW - 3f);
        boolean compact = slotH <= 19;
        float preferred = compact ? (topRight ? 0.60f : 0.68f) : (topRight ? 0.66f : 0.72f);
        float scale = Math.max(0.46f, Math.min(preferred, maxW / rawW));
        float scaledW = rawW * scale;
        float scaledH = 8f * scale;
        float marginY = compact ? 1.0f : 1.5f;
        float tx = slotX + slotW - 1.5f - scaledW;
        float ty = topRight ? (slotY + marginY) : (slotY + slotH - marginY - scaledH);

        canvas.pushTransform();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        try {
            OreUiSlotAmount.drawAdaptiveText(canvas, text, ink, p);
        } finally {
            canvas.popTransform();
        }
    }

    private static String formatCount(long count) {
        if (count <= 0L) {
            return "0";
        }
        if (count == 1L) {
            return "1";
        }
        return OreUiSlotAmount.format(count);
    }
}
