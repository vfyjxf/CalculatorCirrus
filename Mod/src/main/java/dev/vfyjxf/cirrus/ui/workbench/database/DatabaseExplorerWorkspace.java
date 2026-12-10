package dev.vfyjxf.cirrus.ui.workbench.database;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.machine.ItemMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusScroll;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorTargetRecipeState;
import dev.vfyjxf.cirrus.ui.widget.calculator.page.DatabasePage;
import dev.vfyjxf.cirrus.ui.widget.calculator.page.DatabaseViewStateStore;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchBoxWidget;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellWidget;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.effect.UIEffects;
import dev.vfyjxf.cloudlib.api.ui.scroll.ScrollState;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignSelfStretch;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayFlex;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayNone;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexBasisPx;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexColumn;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexRow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.gap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetBottom;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetRight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.padding;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeFull;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

/**
 * Master-detail Recipe Database explorer: collapsible hierarchical folder sidebar
 * ({@code Systems} folder tree, {@code Mods}, {@code Tags} technical axes), quick trait filter strip,
 * and {@link DatabasePage} results.
 */
public final class DatabaseExplorerWorkspace extends WidgetGroup<Widget> {

    public static final int sidebarExpandedWidth = 216;
    public static final int sidebarCollapsedWidth = 22;
    public static final int filterStripHeight = 24;

    public enum GroupBy {
        system, mod, tag
    }

    private final WorkbenchShellContext shellContext;
    private final DatabasePage databasePage;
    private final DatabaseViewStateStore viewStateStore;
    private final CategorySidebar sidebar;
    private final FilterStrip filterStrip;
    private final ContentFocusBanner contentFocusBanner;
    private static final int contentFocusBannerHeight = 26;
    private boolean lastHasContentFocus;

    private final WidgetGroup<Widget> mainColumn;

    private GroupBy groupBy = GroupBy.system;
    private boolean sidebarCollapsed;
    private boolean lastInSubPage;
    // Scroll position is managed smoothly by CategorySidebar.treeScrollState (ScrollEffect).
    private String sidebarSearchQuery = "";
    private final Set<String> expandedFolders = new LinkedHashSet<>();
    private final Set<String> collapsedFolders = new LinkedHashSet<>();
    private record ResolvedMachineVisual(
        ContentStack<Item, ItemStack> icon,
        @Nullable Component displayNameOverride,
        @Nullable Component interactionHint
    ) {
        Component displayName() {
            return displayNameOverride != null ? displayNameOverride : machineDisplayName(icon);
        }
    }

    private record CachedSystemMachines(
        List<ResolvedMachineVisual> visuals,
        List<ContentStack<Item, ItemStack>> icons,
        List<String> labels
    ) {
        private static final CachedSystemMachines empty = new CachedSystemMachines(List.of(), List.of(), List.of());
    }

    private final Map<String, CachedSystemMachines> systemMachineCache = new HashMap<>();
    private int cachedMachineRecipeCount = -1;
    private long cycleEpochSecond = System.currentTimeMillis() / 1000L;
    private int folderMutationVersion;
    private @Nullable List<DatabaseCategoryTree.CategoryNode> cachedFlatRoots;
    private @Nullable GroupBy cachedFlatGroupBy;
    private @Nullable String cachedFlatQuery;
    private int cachedFlatFolderVersion = -1;
    private List<DatabaseCategoryTree.FlatRow> cachedFlatRows = List.of();

    public DatabaseExplorerWorkspace(WorkbenchShellContext shellContext, DatabasePage databasePage) {
        this.shellContext = Objects.requireNonNull(shellContext, "shellContext");
        this.databasePage = Objects.requireNonNull(databasePage, "databasePage");
        this.viewStateStore = DatabaseViewStateStore.forRuntime();
        this.expandedFolders.addAll(viewStateStore.expandedTreeFolders());
        this.collapsedFolders.addAll(viewStateStore.collapsedTreeFolders());
        this.sidebarCollapsed = viewStateStore.sidebarCollapsed();
        String savedGroup = viewStateStore.sidebarGroupBy();
        if (savedGroup != null) {
            for (GroupBy candidate : GroupBy.values()) {
                if (candidate.name().equals(savedGroup)) {
                    this.groupBy = candidate;
                    break;
                }
            }
        }
        addStyleClass("workbench-database-explorer");
        useStyle(sizeFull(), flexRow(), gap(4), padding(4), minWidth(0), minHeight(0));

        this.sidebar = new CategorySidebar();
        sidebar.useStyle(
            widthOf(sidebarCollapsed ? sidebarCollapsedWidth : sidebarExpandedWidth),
            flexShrink(0),
            alignSelfStretch(),
            minHeight(0)
        );
        addWidget(sidebar);

        this.mainColumn = new WidgetGroup<>();
        mainColumn.useStyle(
            flexColumn(),
            flexGrow(1),
            flexShrink(1),
            flexBasisPx(0f),
            alignSelfStretch(),
            gap(4),
            minWidth(0),
            minHeight(0)
        );

        this.filterStrip = new FilterStrip();
        filterStrip.useStyle(heightOf(filterStripHeight), flexShrink(0), alignSelfStretch(), minWidth(0));
        mainColumn.addWidget(filterStrip);

        this.contentFocusBanner = new ContentFocusBanner();
        contentFocusBanner.setVisible(false);
        contentFocusBanner.useStyle(displayNone(), heightOf(0), flexShrink(0), alignSelfStretch(), minWidth(0));
        mainColumn.addWidget(contentFocusBanner);

        WidgetGroup<Widget> pageHost = new WidgetGroup<>();
        pageHost.useStyle(
            flexColumn(),
            flexGrow(1),
            flexShrink(1),
            flexBasisPx(0f),
            alignSelfStretch(),
            minWidth(0),
            minHeight(0)
        );
        pageHost.addWidget(databasePage);
        mainColumn.addWidget(pageHost);
        addWidget(mainColumn);

        Runnable explorerListener = this::syncSubPageChrome;
        onMount((scene, mountCtx, handle) -> {
            databasePage.addExplorerListener(explorerListener);
            syncSubPageChrome();
        });
        onUnmount(() -> databasePage.removeExplorerListener(explorerListener));
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        consumePendingContentFocus();
        syncSubPageChrome();
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
    }

    private void consumePendingContentFocus() {
        var pendingRecipe = CalculatorTargetRecipeState.consumePendingDatabaseRecipe();
        var pendingKey = CalculatorTargetRecipeState.consumePendingDatabaseRecipeKey();
        if (pendingRecipe != null || pendingKey != null) {
            boolean returnToPlanner = CalculatorTargetRecipeState.consumePendingDatabaseReturnToPlanner();
            if (returnToPlanner) {
                databasePage.openProjectionPipeline(
                    pendingRecipe,
                    pendingKey,
                    () -> shellContext.setMode(WorkbenchMode.planner)
                );
            } else {
                databasePage.openRecipeOrDefer(pendingRecipe);
            }
            return;
        }
        TargetDemand pending = CalculatorTargetRecipeState.consumePendingDatabaseContent();
        if (pending != null) {
            databasePage.setContentFocus(pending, DatabasePage.ContentFocusRole.output);
        }
    }

    private void syncSubPageChrome() {
        boolean inSub = databasePage.inSubPage();
        boolean hasFocus = !inSub && databasePage.contentFocus() != null;
        if (hasFocus != lastHasContentFocus) {
            lastHasContentFocus = hasFocus;
            contentFocusBanner.setVisible(hasFocus);
            contentFocusBanner.useStyle(
                hasFocus ? displayFlex() : displayNone(),
                heightOf(hasFocus ? contentFocusBannerHeight : 0),
                flexShrink(0),
                alignSelfStretch(),
                minWidth(0)
            );
        }
        if (inSub == lastInSubPage) {
            return;
        }
        lastInSubPage = inSub;
        useStyle(sizeFull(), flexRow(), gap(inSub ? 0 : 4), padding(inSub ? 0 : 4), minWidth(0), minHeight(0));
        sidebar.setVisible(!inSub);
        sidebar.useStyle(
            inSub ? displayNone() : displayFlex(),
            widthOf(inSub ? 0 : (sidebarCollapsed ? sidebarCollapsedWidth : sidebarExpandedWidth)),
            flexShrink(0),
            alignSelfStretch(),
            minHeight(0)
        );
        mainColumn.useStyle(
            flexColumn(),
            flexGrow(1),
            flexShrink(1),
            flexBasisPx(0f),
            alignSelfStretch(),
            gap(inSub ? 0 : 4),
            minWidth(0),
            minHeight(0)
        );
        filterStrip.setVisible(!inSub);
        filterStrip.useStyle(
            inSub ? displayNone() : displayFlex(),
            heightOf(inSub ? 0 : filterStripHeight),
            flexShrink(0),
            alignSelfStretch(),
            minWidth(0)
        );
    }

    public DatabasePage databasePage() {
        return databasePage;
    }

    public GroupBy groupBy() {
        return groupBy;
    }

    public void setGroupBy(GroupBy groupBy) {
        this.groupBy = Objects.requireNonNull(groupBy, "groupBy");
        viewStateStore.setSidebarGroupBy(this.groupBy.name());
        folderMutationVersion++;
        sidebar.resetTreeScroll();
    }

    public boolean sidebarCollapsed() {
        return sidebarCollapsed;
    }

    public void setSidebarCollapsed(boolean collapsed) {
        if (this.sidebarCollapsed == collapsed) {
            return;
        }
        this.sidebarCollapsed = collapsed;
        viewStateStore.setSidebarCollapsed(collapsed);
        if (!lastInSubPage) {
            sidebar.useStyle(
                widthOf(collapsed ? sidebarCollapsedWidth : sidebarExpandedWidth),
                flexShrink(0),
                alignSelfStretch(),
                minHeight(0)
            );
        }
    }

    public List<DatabaseCategoryTree.CategoryNode> activeTreeRoots() {
        return switch (groupBy) {
            case system -> databasePage.systemCategoryTree();
            case mod -> databasePage.modCategoryTree();
            case tag -> databasePage.tagCategoryTree();
        };
    }

    public List<DatabaseCategoryTree.FlatRow> activeTreeRows() {
        List<DatabaseCategoryTree.CategoryNode> roots = activeTreeRoots();
        if (roots == cachedFlatRoots
                && groupBy == cachedFlatGroupBy
                && folderMutationVersion == cachedFlatFolderVersion
                && Objects.equals(sidebarSearchQuery, cachedFlatQuery)) {
            return cachedFlatRows;
        }
        List<DatabaseCategoryTree.FlatRow> flattened = DatabaseCategoryTree.flatten(
            roots,
            expandedFolders,
            collapsedFolders,
            sidebarSearchQuery,
            this::machineLabelsForNode
        );
        cachedFlatRoots = roots;
        cachedFlatGroupBy = groupBy;
        cachedFlatQuery = sidebarSearchQuery;
        cachedFlatFolderVersion = folderMutationVersion;
        cachedFlatRows = flattened;
        return flattened;
    }

    public SearchBoxWidget sidebarSearchBox() {
        return sidebar.searchField;
    }

    List<ContentStack<Item, ItemStack>> machinesForNode(DatabaseCategoryTree.CategoryNode node) {
        return cachedMachinesForNode(node).icons();
    }

    private List<ResolvedMachineVisual> machineVisualsForNode(DatabaseCategoryTree.CategoryNode node) {
        return cachedMachinesForNode(node).visuals();
    }

    List<String> machineLabelsForNode(DatabaseCategoryTree.CategoryNode node) {
        return cachedMachinesForNode(node).labels();
    }

    private CachedSystemMachines cachedMachinesForNode(DatabaseCategoryTree.CategoryNode node) {
        if (node.kind() != DatabaseCategoryTree.NodeKind.system || !node.key().startsWith("sys:")) {
            return CachedSystemMachines.empty;
        }
        int currentTotal = databasePage.totalIndexedRecipeCount();
        if (currentTotal != cachedMachineRecipeCount) {
            systemMachineCache.clear();
            cachedMachineRecipeCount = currentTotal;
        }
        CachedSystemMachines cached = systemMachineCache.get(node.key());
        if (cached != null) {
            return cached;
        }
        Namespace systemId = Namespace.maybe(node.key().substring(4));
        if (systemId == null) {
            return CachedSystemMachines.empty;
        }
        List<ResolvedMachineVisual> resolved = resolveMachineVisualsForSystem(systemId);
        CachedSystemMachines bundle;
        if (resolved.isEmpty()) {
            bundle = CachedSystemMachines.empty;
        } else {
            List<ContentStack<Item, ItemStack>> icons = new ArrayList<>(resolved.size());
            List<String> labels = new ArrayList<>(resolved.size());
            for (ResolvedMachineVisual visual : resolved) {
                icons.add(visual.icon());
                labels.add(visual.displayName().getString());
            }
            bundle = new CachedSystemMachines(resolved, List.copyOf(icons), List.copyOf(labels));
        }
        if (!resolved.isEmpty() || currentTotal > 0) {
            systemMachineCache.put(node.key(), bundle);
        }
        return bundle;
    }

    private static List<ResolvedMachineVisual> resolveMachineVisualsForSystem(Namespace systemId) {
        List<ItemStack> uniqueStacks = new ArrayList<>();
        List<@Nullable Component> displayOverrides = new ArrayList<>();
        List<@Nullable Component> interactionHints = new ArrayList<>();
        try {
            RecipeApi api = RecipeApi.instance();
            RecipeSystem<?> system = api.findSystem(systemId);
            if (system != null) {
                appendMachineEntry(uniqueStacks, displayOverrides, interactionHints, system.conventionMachine());
            }
            for (MachineEntry entry : api.getMachines(systemId, true)) {
                appendMachineEntry(uniqueStacks, displayOverrides, interactionHints, entry);
            }
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
        if (uniqueStacks.isEmpty()) {
            return List.of();
        }
        List<ResolvedMachineVisual> out = new ArrayList<>(uniqueStacks.size());
        for (int i = 0; i < uniqueStacks.size(); i++) {
            ContentStack<Item, ItemStack> cs = ContentStack.fromStack(uniqueStacks.get(i));
            if (!cs.isEmpty()) {
                out.add(new ResolvedMachineVisual(cs, displayOverrides.get(i), interactionHints.get(i)));
            }
        }
        return List.copyOf(out);
    }

    private static void appendMachineEntry(
        List<ItemStack> out,
        List<@Nullable Component> displayOverrides,
        List<@Nullable Component> interactionHints,
        @Nullable MachineEntry entry
    ) {
        if (entry == null || entry.isEmpty()) {
            return;
        }
        ItemStack raw;
        @Nullable
        Component displayOverride = null;
        @Nullable
        Component interactionHint = null;
        if (entry instanceof WorldInteractionMachineEntry worldEntry) {
            raw = worldEntry.icon();
            displayOverride = worldEntry.displayName();
            interactionHint = worldEntry.interactionHint().orElse(null);
        } else if (entry instanceof ItemMachineEntry itemEntry) {
            raw = itemEntry.machineStack().value();
        } else {
            raw = entry.toItemStack();
        }
        if (raw == null || raw.isEmpty()) {
            return;
        }
        ItemStack copy = raw.copyWithCount(1);
        for (int i = 0; i < out.size(); i++) {
            if (ItemStack.isSameItemSameComponents(out.get(i), copy)) {
                if (displayOverrides.get(i) == null && displayOverride != null) {
                    displayOverrides.set(i, displayOverride);
                }
                if (interactionHints.get(i) == null && interactionHint != null) {
                    interactionHints.set(i, interactionHint);
                }
                return;
            }
        }
        out.add(copy);
        displayOverrides.add(displayOverride);
        interactionHints.add(interactionHint);
    }

    private static Component machineDisplayName(ContentStack<Item, ItemStack> stack) {
        try {
            Component name = stack.value().getHoverName();
            if (name != null && !name.getString().isBlank()) {
                return name;
            }
        } catch (RuntimeException ignored) {
            // Headless fallback
        }
        return Component.literal(stack.toString());
    }

    private int activeMachineIndex(int machineCount, boolean shiftHeld) {
        if (!shiftHeld) {
            cycleEpochSecond = System.currentTimeMillis() / 1000L;
        }
        return machineCount <= 1 ? 0 : (int) Math.floorMod(cycleEpochSecond, machineCount);
    }

    private static boolean isShiftHeld() {
        try {
            return Screen.hasShiftDown();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Builds the rich OreUI tooltip for a sidebar system node. When a system defines multiple
     * {@link MachineEntry} items, embeds an interactive {@link OreUiRichTooltip.Block.ItemGrid}
     * directly inside the tooltip (matching JEI's {@code TagContentTooltipComponent} +
     * {@code InteractiveIngredientTooltip}: the exact same tooltip pins in-place on {@code Shift}).
     */
    public static OreUiRichTooltip buildSystemNodeTooltip(
        DatabaseCategoryTree.CategoryNode node,
        @Nullable String breadcrumb,
        List<ContentStack<Item, ItemStack>> machines,
        int activeIndex,
        boolean shiftHeld,
        int totalRecipes
    ) {
        return buildSystemNodeTooltip(node, breadcrumb, machines, activeIndex, shiftHeld, totalRecipes, null);
    }

    public static OreUiRichTooltip buildSystemNodeTooltip(
        DatabaseCategoryTree.CategoryNode node,
        @Nullable String breadcrumb,
        List<ContentStack<Item, ItemStack>> machines,
        int activeIndex,
        boolean shiftHeld,
        int totalRecipes,
        @Nullable Consumer<ContentStack<Item, ItemStack>> onPickMachine
    ) {
        List<ResolvedMachineVisual> visuals = machines.stream()
                .map(stack -> new ResolvedMachineVisual(stack, null, null))
                .toList();
        return buildSystemNodeTooltipVisuals(
            node,
            breadcrumb,
            visuals,
            activeIndex,
            shiftHeld,
            totalRecipes,
            onPickMachine == null ? null : visual -> onPickMachine.accept(visual.icon())
        );
    }

    private static OreUiRichTooltip buildSystemNodeTooltipVisuals(
        DatabaseCategoryTree.CategoryNode node,
        @Nullable String breadcrumb,
        List<ResolvedMachineVisual> machines,
        int activeIndex,
        boolean shiftHeld,
        int totalRecipes,
        @Nullable Consumer<ResolvedMachineVisual> onPickMachine
    ) {
        int safeTotal = Math.max(1, totalRecipes);
        double share = Math.min(1.0, node.count() / (double) safeTotal);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(node.label())
                .badge(node.count() + " RECIPES", OreUiRichTooltip.Tone.accent);
        if (breadcrumb != null && !breadcrumb.isBlank()) {
            builder.subtitle(breadcrumb);
        }
        if (!machines.isEmpty()) {
            int clampedIdx = Math.floorMod(activeIndex, machines.size());
            ResolvedMachineVisual active = machines.get(clampedIdx);
            builder.icon(active.icon());
            builder.meter(
                Component.translatable("cirrus.ui.workbench.database.catalog_share"),
                share,
                Component.literal(Math.round(share * 100.0) + "%"),
                OreUiRichTooltip.Tone.positive
            );
            if (machines.size() == 1) {
                builder.itemList(
                    Component.translatable("cirrus.ui.workbench.database.machine"),
                    List.of(
                        new OreUiRichTooltip.ItemEntry(
                            active.icon(),
                            active.displayName(),
                            null,
                            OreUiRichTooltip.Tone.muted,
                            null
                        )
                    ),
                    1
                );
                if (active.interactionHint() != null) {
                    builder.text(active.interactionHint(), OreUiRichTooltip.Tone.secondary);
                }
                builder.footer(Component.translatable("cirrus.ui.workbench.database.filter_footer"));
            } else {
                List<ResolvedMachineVisual> visualSnapshot = List.copyOf(machines);
                List<ContentStack<Item, ItemStack>> iconSnapshot = visualSnapshot.stream()
                        .map(ResolvedMachineVisual::icon)
                        .toList();
                OreUiRichTooltip.GridInteraction interaction = new OreUiRichTooltip.GridInteraction() {
                    @Override
                    public @Nullable OreUiRichTooltip tooltipForItem(int index, ContentStack<?, ?> item) {
                        if (index < 0 || index >= visualSnapshot.size()) {
                            return null;
                        }
                        return buildMachineSlotTooltip(
                            iconSnapshot.get(index),
                            index,
                            visualSnapshot.size(),
                            index == clampedIdx,
                            node.label()
                        );
                    }

                    @Override
                    public void onItemClick(int index, ContentStack<?, ?> item) {
                        if (onPickMachine != null && index >= 0 && index < visualSnapshot.size()) {
                            onPickMachine.accept(visualSnapshot.get(index));
                        }
                    }
                };
                builder.itemGrid(
                    Component.translatable("cirrus.ui.workbench.database.machines_heading", iconSnapshot.size()),
                    iconSnapshot,
                    10,
                    4,
                    clampedIdx,
                    interaction
                );
                builder.footer(Component.translatable("cirrus.ui.workbench.database.pin_machine_footer"));
            }
            return builder.build();
        }
        builder.meter(
            Component.translatable("cirrus.ui.workbench.database.catalog_share"),
            share,
            Component.literal(Math.round(share * 100.0) + "%"),
            OreUiRichTooltip.Tone.positive
        );
        builder.footer(Component.translatable("cirrus.ui.workbench.database.filter_footer"));
        return builder.build();
    }

    /**
     * Builds the per-slot rich tooltip shown when hovering an individual machine inside a
     * {@code Shift}-pinned JEI-style interactive tooltip grid.
     */
    public static OreUiRichTooltip buildMachineSlotTooltip(
        ContentStack<Item, ItemStack> machine,
        int index,
        int totalMachines,
        boolean activeInCycle,
        String systemLabel
    ) {
        ItemStack stack = machine.value();
        ResourceLocation itemId = null;
        try {
            itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        } catch (RuntimeException ignored) {
            // Headless fallback
        }
        String badge = activeInCycle
                ? "ACTIVE · #" + (index + 1) + "/" + Math.max(1, totalMachines)
                : "#" + (index + 1) + "/" + Math.max(1, totalMachines);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(machineDisplayName(machine))
                .icon(machine)
                .badge(badge, activeInCycle ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent);
        if (itemId != null) {
            builder.subtitle(itemId.toString());
            builder.keyValue(Component.translatable("cirrus.ui.workbench.database.mod_label"), Component.literal(itemId.getNamespace()), OreUiRichTooltip.Tone.secondary);
        }
        builder.keyValue(Component.translatable("cirrus.ui.workbench.database.system_label"), Component.literal(systemLabel), OreUiRichTooltip.Tone.accent);
        builder.footer(Component.translatable("cirrus.ui.workbench.database.filter_machine_footer"));
        return builder.build();
    }

    public void toggleFolder(DatabaseCategoryTree.CategoryNode folder) {
        boolean currentlyExpanded = DatabaseCategoryTree.isFolderExpanded(folder, expandedFolders, collapsedFolders);
        setFolderExpanded(folder.key(), !currentlyExpanded);
    }

    public void setFolderExpanded(String folderKey, boolean expanded) {
        if (expanded) {
            collapsedFolders.remove(folderKey);
            expandedFolders.add(folderKey);
        } else {
            expandedFolders.remove(folderKey);
            collapsedFolders.add(folderKey);
        }
        viewStateStore.setTreeFolderExpanded(folderKey, expanded);
        folderMutationVersion++;
    }

    public List<DatabasePage.ExplorerCategorySummary> activeCategories() {
        List<DatabasePage.ExplorerCategorySummary> all = groupBy == GroupBy.mod
                ? databasePage.modCategories()
                : databasePage.systemCategories();
        String query = sidebarSearchQuery.trim().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            return all;
        }
        List<DatabasePage.ExplorerCategorySummary> filtered = new ArrayList<>();
        for (DatabasePage.ExplorerCategorySummary cat : all) {
            if (cat.label().toLowerCase(Locale.ROOT).contains(query)
                    || cat.namespace().toLowerCase(Locale.ROOT).contains(query)
                    || cat.key().toLowerCase(Locale.ROOT).contains(query)) {
                filtered.add(cat);
            }
        }
        return filtered;
    }

    public String sidebarSearchQuery() {
        return sidebarSearchQuery;
    }

    public void setSidebarSearchQuery(@Nullable String query) {
        this.sidebarSearchQuery = query == null ? "" : query;
        sidebar.resetTreeScroll();
        sidebar.syncSearchText(this.sidebarSearchQuery);
    }

    private String activeCategoryLabel() {
        return databasePage.categoryBreadcrumb(databasePage.activeCategoryFilter());
    }

    private final class CategorySidebar extends WidgetGroup<Widget> implements OreUiTooltipProvider {
        private static final int pad = 5;
        private static final int headerH = 22;
        private static final int switchH = 18;
        private static final int searchH = 18;
        private static final int rowH = 20;
        private static final int indentStep = 11;

        private static final int treeViewportTop = headerH + switchH + searchH + rowH + 17;

        private final OreUiMotion.SmoothValue switchIndicatorX = new OreUiMotion.SmoothValue();
        private final OreUiMotion.SmoothValue switchIndicatorW = new OreUiMotion.SmoothValue();
        private final List<CategoryRowHit> rowHits = new ArrayList<>();
        private final SearchBoxWidget searchField;
        private final ScrollState treeScrollState;
        private final WidgetGroup<Widget> treeScrollViewport;
        private final TreeContentWidget treeContent;
        private @Nullable WorkbenchThemeMode appliedScrollTheme;
        private @Nullable Rect collapseRect;
        private @Nullable Rect systemTabRect;
        private @Nullable Rect modTabRect;
        private @Nullable Rect tagTabRect;
        private @Nullable Rect allRecipesRect;
        private boolean syncingSearch;

        private record MachineIconDraw(ContentStack<Item, ItemStack> stack, int x, int y, int size) {}

        private record CategoryRowHit(
            Rect rect,
            @Nullable Rect toggleRect,
            DatabaseCategoryTree.@Nullable CategoryNode node,
            @Nullable String key,
            String label,
            int count
        ) {}

        private CategorySidebar() {
            setInteractive(true);
            DatabaseCategorySuggestionSource suggestionSource = new DatabaseCategorySuggestionSource(
                DatabaseExplorerWorkspace.this::activeTreeRoots,
                DatabaseExplorerWorkspace.this::machineLabelsForNode
            );
            searchField = new SearchBoxWidget()
                    .setPlaceholder(Component.translatable("cirrus.ui.workbench.database.filter_placeholder").getString())
                    .highlighter(DatabaseCategorySuggestionSource::highlight)
                    .suggestionSource(suggestionSource)
                    .suggestionViewport(() -> {
                        Rect bounds = DatabaseExplorerWorkspace.this.absoluteBounds();
                        if (bounds.width() > 0 && bounds.height() > 0) {
                            return bounds;
                        }
                        return new Rect(
                            0,
                            0,
                            Math.max(sidebarExpandedWidth + 80, DatabaseExplorerWorkspace.this.width()),
                            Math.max(200, DatabaseExplorerWorkspace.this.height())
                        );
                    })
                    .onQueryChanged(text -> {
                        if (!syncingSearch) {
                            sidebarSearchQuery = text == null ? "" : text;
                            resetTreeScroll();
                        }
                    })
                    .onEnterPressed(this::applyTopSearchMatch);
            searchField.useStyle(
                positionAbsolute(),
                insetLeft(pad),
                insetRight(pad),
                insetTop(headerH + switchH + 8),
                heightOf(searchH)
            );
            CirrusThemeTextures initialTextures = CirrusUiTheme.textures(this);
            treeScrollState = CirrusScroll.longVerticalState(16)
                    .smooth(true)
                    .smoothSpeed(0.35f)
                    .trackTexture(initialTextures.scrollTrack())
                    .thumbTexture(initialTextures.scrollThumb())
                    .scrollbarWidth(5)
                    .minThumbSize(14);
            treeScrollViewport = new WidgetGroup<>();
            treeScrollViewport.setInteractive(true);
            treeScrollViewport.useEffect(UIEffects.scrollable(treeScrollState));
            treeScrollViewport.useStyle(
                positionAbsolute(),
                insetLeft(pad + 2),
                insetRight(pad + 2),
                insetTop(treeViewportTop),
                insetBottom(pad + 2),
                flexColumn()
            );
            treeContent = new TreeContentWidget();
            treeScrollViewport.addWidget(treeContent);
            addWidget(treeScrollViewport);
            addWidget(searchField);
            onMount(
                (scene, context, handle) -> CirrusUiTheme.bindThemeListener(this, handle, this::syncTreeScrollTextures)
            );

            onMouseClick((input, clickCount, ctx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                if (sidebarCollapsed) {
                    setSidebarCollapsed(false);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (collapseRect != null && collapseRect.contains(local.x(), local.y())) {
                    setSidebarCollapsed(true);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (systemTabRect != null && systemTabRect.contains(local.x(), local.y())) {
                    setGroupBy(GroupBy.system);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (modTabRect != null && modTabRect.contains(local.x(), local.y())) {
                    setGroupBy(GroupBy.mod);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (tagTabRect != null && tagTabRect.contains(local.x(), local.y())) {
                    setGroupBy(GroupBy.tag);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (allRecipesRect != null && allRecipesRect.contains(local.x(), local.y())) {
                    databasePage.setActiveCategoryFilter(null);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        private void syncTreeScrollTextures() {
            WorkbenchThemeMode mode = CirrusUiTheme.mode(this);
            if (mode == appliedScrollTheme) {
                return;
            }
            appliedScrollTheme = mode;
            CirrusThemeTextures textures = CirrusUiTheme.textures(this);
            treeScrollState.trackTexture(textures.scrollTrack()).thumbTexture(textures.scrollThumb());
        }

        private void resetTreeScroll() {
            treeScrollState.resetScroll();
            treeScrollViewport.viewport().setContentOffset(0f, 0f);
        }

        private void applyTopSearchMatch(String rawQuery) {
            String trimmed = rawQuery == null ? "" : rawQuery.trim();
            if (trimmed.isEmpty()) {
                databasePage.setActiveCategoryFilter(null);
                return;
            }
            List<DatabaseCategoryTree.FlatRow> rows = activeTreeRows();
            if (rows.isEmpty()) {
                return;
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            DatabaseCategoryTree.CategoryNode best = null;
            for (DatabaseCategoryTree.FlatRow row : rows) {
                DatabaseCategoryTree.CategoryNode n = row.node();
                if (n.label().equalsIgnoreCase(trimmed)
                        || n.key().equalsIgnoreCase(trimmed)
                        || n.key().toLowerCase(Locale.ROOT).endsWith(":" + lower)) {
                    best = n;
                    break;
                }
            }
            if (best == null) {
                for (DatabaseCategoryTree.FlatRow row : rows) {
                    if (!row.node().isFolder()) {
                        best = row.node();
                        break;
                    }
                }
            }
            if (best == null) {
                best = rows.getFirst().node();
            }
            databasePage.setActiveCategoryFilter(best.key());
        }

        private void syncSearchText(String text) {
            if (!Objects.equals(searchField.text(), text)) {
                syncingSearch = true;
                try {
                    searchField.setText(text);
                } finally {
                    syncingSearch = false;
                }
            }
        }

        private boolean isInteractiveTooltipPinned() {
            return shellContext instanceof WorkbenchShellWidget shell
                    && shell.tooltipOverlay().isInteractiveTooltipPinned();
        }

        @Override
        public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
            if (sidebarCollapsed) {
                return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.database.expand_sidebar_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.badge.open"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.database.expand_sidebar_desc"), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
            if (collapseRect != null && collapseRect.contains(localX, localY)) {
                return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.database.collapse_sidebar_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.badge.fold"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.database.collapse_sidebar_desc"), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
            if (allRecipesRect != null && allRecipesRect.contains(localX, localY)) {
                int totalCount = databasePage.totalIndexedRecipeCount();
                return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.database.all_recipes"))
                        .badge(totalCount + " RECIPES", OreUiRichTooltip.Tone.accent)
                        .meter(
                            Component.translatable("cirrus.ui.workbench.database.catalog_share"),
                            1.0,
                            Component.literal("100%"),
                            OreUiRichTooltip.Tone.positive
                        )
                        .footer(Component.translatable("cirrus.ui.workbench.database.filter_footer"))
                        .build();
            }
            return null;
        }

        private @Nullable OreUiRichTooltip tooltipForRowHit(CategoryRowHit hit) {
            int total = Math.max(1, databasePage.totalIndexedRecipeCount());
            boolean shiftHeld = isShiftHeld();
            DatabaseCategoryTree.CategoryNode node = hit.node();
            if (node != null && node.kind() == DatabaseCategoryTree.NodeKind.system) {
                List<ResolvedMachineVisual> visuals = machineVisualsForNode(node);
                int activeIdx = activeMachineIndex(visuals.size(), shiftHeld || isInteractiveTooltipPinned());
                String breadcrumb = hit.key() == null ? null : databasePage.categoryBreadcrumb(hit.key());
                return buildSystemNodeTooltipVisuals(
                    node,
                    breadcrumb,
                    visuals,
                    activeIdx,
                    shiftHeld,
                    total,
                    visual -> setSidebarSearchQuery("machine:" + visual.displayName().getString())
                );
            }
            double share = Math.min(1.0, hit.count() / (double) total);
            boolean isFolder = node != null && node.isFolder();
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(hit.label())
                    .badge(
                        isFolder ? "FOLDER · " + hit.count() : hit.count() + " RECIPES",
                        OreUiRichTooltip.Tone.accent
                    );
            if (hit.key() != null) {
                builder.subtitle(databasePage.categoryBreadcrumb(hit.key()));
            }
            builder.meter(
                Component.translatable("cirrus.ui.workbench.database.catalog_share"),
                share,
                Component.literal(Math.round(share * 100.0) + "%"),
                OreUiRichTooltip.Tone.positive
            );
            if (isFolder && node != null) {
                builder.keyValue(Component.translatable("cirrus.ui.workbench.database.subcategories"), Component.literal(String.valueOf(node.children().size())), OreUiRichTooltip.Tone.secondary);
                builder.footer(Component.translatable("cirrus.ui.workbench.database.folder_footer"));
            } else {
                builder.footer(Component.translatable("cirrus.ui.workbench.database.filter_footer"));
            }
            return builder.build();
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 0 || h <= 0) {
                return;
            }
            CirrusPalette p = shellContext.palette();
            boolean tooltipPinned = isInteractiveTooltipPinned();
            int effMouseX = tooltipPinned ? Integer.MIN_VALUE : mouseX;
            int effMouseY = tooltipPinned ? Integer.MIN_VALUE : mouseY;
            syncTreeScrollTextures();
            OreUiPaint.raisedCard(canvas, 0, 0, w, h, p, false, false);

            searchField.setVisible(!sidebarCollapsed);
            treeScrollViewport.setVisible(!sidebarCollapsed);
            if (sidebarCollapsed) {
                boolean hover = effMouseX >= 0 && effMouseX < w && effMouseY >= 0 && effMouseY < h;
                OreUiPaint.raisedButton(canvas, 2, 4, Math.max(12, w - 4), 24, p, false, hover, false, false);
                ChromeButtons.doubleChevronRight(
                    canvas,
                    Math.max(4, (w - 7) / 2),
                    12,
                    hover ? p.focusRing() : p.textSecondary()
                );
                return;
            }

            // Header band
            OreUiPaint.headerBand(canvas, 0, 0, w, headerH, p, false);
            collapseRect = new Rect(w - pad - 16, 3, 16, 16);
            boolean collapseHover = collapseRect.contains(effMouseX, effMouseY);
            OreUiPaint.raisedButton(
                canvas,
                collapseRect.x(),
                collapseRect.y(),
                collapseRect.width(),
                collapseRect.height(),
                p,
                false,
                collapseHover,
                false,
                false
            );
            ChromeButtons.doubleChevronLeft(
                canvas,
                collapseRect.x() + 4,
                collapseRect.y() + 4,
                collapseHover ? p.focusRing() : p.textSecondary()
            );

            int total = databasePage.totalIndexedRecipeCount();
            Component countBadge = Component.literal(Integer.toString(total));
            int badgeW = ChromeText.width(canvas, countBadge) + 8;
            int badgeX = collapseRect.x() - badgeW - 4;
            OreUiPaint.tagPill(canvas, badgeX, 4, 13, countBadge, p.focusRing(), p);
            ChromeText.drawFitted(
                canvas,
                Component.translatable("cirrus.ui.workbench.database.categories"),
                pad + 2,
                ChromeText.centeredY(0, headerH, canvas),
                Math.max(20, badgeX - pad - 6),
                p.textPrimary()
            );

            // GroupBy 3-way segmented switch: [Systems] [Mods] [Tags]
            int swY = headerH + 4;
            int innerW = Math.max(48, w - pad * 2);
            int gapPx = 2;
            int tabW = (innerW - gapPx * 2) / 3;
            int lastW = innerW - tabW * 2 - gapPx * 2;
            systemTabRect = new Rect(pad, swY, tabW, switchH);
            modTabRect = new Rect(pad + tabW + gapPx, swY, tabW, switchH);
            tagTabRect = new Rect(pad + (tabW + gapPx) * 2, swY, lastW, switchH);
            drawSwitchTab(canvas, p, systemTabRect, Component.translatable("cirrus.ui.workbench.database.tab_systems").getString(), groupBy == GroupBy.system, effMouseX, effMouseY);
            drawSwitchTab(canvas, p, modTabRect, Component.translatable("cirrus.ui.workbench.database.tab_mods").getString(), groupBy == GroupBy.mod, effMouseX, effMouseY);
            drawSwitchTab(canvas, p, tagTabRect, Component.translatable("cirrus.ui.workbench.database.tab_tags").getString(), groupBy == GroupBy.tag, effMouseX, effMouseY);
            Rect activeTab = switch (groupBy) {
                case system -> systemTabRect;
                case mod -> modTabRect;
                case tag -> tagTabRect;
            };
            int gx = Math.round(switchIndicatorX.update(activeTab.x() + 2, 22f));
            int gw = Math.round(switchIndicatorW.update(Math.max(8, activeTab.width() - 4), 22f));
            canvas.fill(gx, activeTab.bottom() - 2, gw, 2, p.focusRing());

            // Search box spacing (SearchBoxWidget renders its own OreUI recessed chrome & popup)
            int searchY = swY + switchH + 4;

            // "All Recipes" pinned row + hierarchical folder tree
            int listTop = searchY + searchH + 4;
            int listH = Math.max(24, h - listTop - pad);
            OreUiPaint.searchField(canvas, pad, listTop, innerW, listH, p, false);

            String activeKey = databasePage.activeCategoryFilter();
            int ry = listTop + 2;
            allRecipesRect = new Rect(pad + 2, ry, innerW - 4, rowH - 1);
            drawAllRecipesRow(canvas, p, allRecipesRect, total, activeKey == null, effMouseX, effMouseY);
            ry += rowH;
            canvas.fill(pad + 4, ry, innerW - 8, 1, OreUiPaint.cardDivider(p));
            treeContent.syncContentHeight(activeTreeRows().size());
        }

        private final class TreeContentWidget extends Widget implements OreUiTooltipProvider {
            private int lastRowCount = -1;

            private TreeContentWidget() {
                setInteractive(true);
                useStyle(alignSelfStretch(), heightOf(rowH));
                onMouseClick((input, clickCount, ctx) -> {
                    if (!input.isLeftClick()) {
                        return EventDispatch.pass;
                    }
                    FloatPos local = input.mouseRelative(this);
                    for (CategoryRowHit hit : rowHits) {
                        if (hit.toggleRect() != null
                                && hit.node() != null
                                && hit.toggleRect().contains(local.x(), local.y())) {
                            toggleFolder(hit.node());
                            CirrusUiSound.playClickSound();
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        if (hit.rect().contains(local.x(), local.y())) {
                            if (hit.node() != null && hit.node().isFolder() && clickCount >= 2) {
                                toggleFolder(hit.node());
                            }
                            databasePage.setActiveCategoryFilter(hit.key());
                            CirrusUiSound.playClickSound();
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                    }
                    return EventDispatch.pass;
                });
            }

            private void syncContentHeight(int rowCount) {
                if (rowCount == lastRowCount) {
                    return;
                }
                lastRowCount = rowCount;
                int contentH = Math.max(rowH, rowCount * rowH);
                useStyle(alignSelfStretch(), heightOf(contentH));
            }

            @Override
            public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
                for (CategoryRowHit hit : rowHits) {
                    if (hit.rect().contains(localX, localY)) {
                        return tooltipForRowHit(hit);
                    }
                }
                return null;
            }

            @Override
            protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
                int w = width();
                if (w <= 0) {
                    return;
                }
                CirrusPalette p = shellContext.palette();
                boolean tooltipPinned = isInteractiveTooltipPinned();
                int effMouseX = tooltipPinned ? Integer.MIN_VALUE : mouseX;
                int effMouseY = tooltipPinned ? Integer.MIN_VALUE : mouseY;
                rowHits.clear();

                List<DatabaseCategoryTree.FlatRow> rows = activeTreeRows();
                syncContentHeight(rows.size());
                if (rows.isEmpty()) {
                    ChromeText.drawFitted(
                        canvas,
                        Component.translatable(
                            sidebarSearchQuery.isBlank()
                                    ? "cirrus.ui.workbench.database.indexing_recipes"
                                    : "cirrus.ui.workbench.database.no_matching_categories"
                        ),
                        6,
                        6,
                        Math.max(16, w - 12),
                        p.textMuted()
                    );
                    return;
                }

                String activeKey = databasePage.activeCategoryFilter();
                int viewportH = Math.max(rowH, treeScrollViewport.height());
                float scrollY = treeScrollState.scrollY();
                int firstIdx = Math.max(0, (int) Math.floor(scrollY / rowH) - 1);
                int lastIdx = Math.min(rows.size() - 1, (int) Math.ceil((scrollY + viewportH) / rowH) + 1);
                boolean showScrollbar = rows.size() * rowH > viewportH;
                int rowWidth = Math.max(16, w - (showScrollbar ? 7 : 0));
                boolean shiftHeld = isShiftHeld();
                List<MachineIconDraw> pendingMachineIcons = new ArrayList<>();

                for (int i = firstIdx; i <= lastIdx; i++) {
                    DatabaseCategoryTree.FlatRow flat = rows.get(i);
                    DatabaseCategoryTree.CategoryNode node = flat.node();
                    Rect r = new Rect(0, i * rowH, rowWidth, rowH - 1);
                    boolean selected = node.key().equals(activeKey);
                    Rect toggleRect = drawTreeRow(
                        canvas,
                        p,
                        r,
                        flat,
                        selected,
                        i,
                        effMouseX,
                        effMouseY,
                        shiftHeld || tooltipPinned,
                        pendingMachineIcons
                    );
                    rowHits.add(new CategoryRowHit(r, toggleRect, node, node.key(), node.label(), node.count()));
                }
                renderPendingMachineIcons(canvas, pendingMachineIcons, partialTicks);
            }
        }

        private static void renderPendingMachineIcons(
            SceneCanvas canvas,
            List<MachineIconDraw> draws,
            float partialTicks
        ) {
            if (draws.isEmpty()) {
                return;
            }
            try {
                ContentRenderBatch.render(canvas, partialTicks, batch -> {
                    for (int i = 0; i < draws.size(); i++) {
                        MachineIconDraw draw = draws.get(i);
                        batch.submitStackBase(draw.stack(), draw.x(), draw.y(), draw.size(), draw.size());
                    }
                });
            } catch (RuntimeException ignored) {
                // Skip icon rendering in headless unit tests.
            }
        }

        private void drawSwitchTab(
            SceneCanvas canvas,
            CirrusPalette p,
            Rect rect,
            String label,
            boolean selected,
            int mouseX,
            int mouseY
        ) {
            boolean hover = rect.contains(mouseX, mouseY);
            if (selected) {
                OreUiPaint.raisedCard(canvas, rect.x(), rect.y(), rect.width(), rect.height(), p, hover, true);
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
            }
            Component comp = ChromeText.fit(canvas, Component.literal(label), Math.max(8, rect.width() - 4));
            ChromeText.draw(
                canvas,
                comp,
                rect.x() + Math.max(2, (rect.width() - ChromeText.width(canvas, comp)) / 2),
                ChromeText.centeredY(rect.y(), rect.height() - 1, canvas),
                selected ? p.textPrimary() : p.textSecondary()
            );
        }

        private void drawAllRecipesRow(
            SceneCanvas canvas,
            CirrusPalette p,
            Rect rect,
            int count,
            boolean selected,
            int mouseX,
            int mouseY
        ) {
            boolean hover = rect.contains(mouseX, mouseY);
            if (selected) {
                canvas.fill(rect.x(), rect.y(), rect.width(), rect.height(), p.cardSurfaceSelected());
                canvas.strokeRect(rect.x(), rect.y(), rect.width(), rect.height(), p.focusRing(), 1);
            } else if (hover) {
                canvas.fill(rect.x(), rect.y(), rect.width(), rect.height(), p.cardSurfaceHover());
            }
            canvas.fill(rect.x() + 5, rect.y() + (rect.height() - 4) / 2, 4, 4, p.focusRing());
            Component cntComp = Component.literal(Integer.toString(count));
            int cntW = ChromeText.width(canvas, cntComp) + 8;
            ChromeText.drawFitted(
                canvas,
                Component.translatable("cirrus.ui.workbench.database.all_recipes"),
                rect.x() + 13,
                ChromeText.centeredY(rect.y(), rect.height(), canvas),
                Math.max(16, rect.width() - 18 - cntW),
                selected || hover ? p.textPrimary() : p.textSecondary()
            );
            ChromeText.drawRight(
                canvas,
                cntComp,
                rect.right() - 5,
                ChromeText.centeredY(rect.y(), rect.height(), canvas),
                selected ? p.focusRing() : p.textMuted()
            );
        }

        private @Nullable Rect drawTreeRow(
            SceneCanvas canvas,
            CirrusPalette p,
            Rect rect,
            DatabaseCategoryTree.FlatRow flat,
            boolean selected,
            int visualIndex,
            int mouseX,
            int mouseY,
            boolean shiftHeld,
            List<MachineIconDraw> pendingMachineIcons
        ) {
            DatabaseCategoryTree.CategoryNode node = flat.node();
            boolean hover = rect.contains(mouseX, mouseY);
            if (selected) {
                canvas.fill(rect.x(), rect.y(), rect.width(), rect.height(), p.cardSurfaceSelected());
                canvas.strokeRect(rect.x(), rect.y(), rect.width(), rect.height(), p.focusRing(), 1);
            } else if (hover) {
                canvas.fill(rect.x(), rect.y(), rect.width(), rect.height(), p.cardSurfaceHover());
            }

            int indentX = rect.x() + 3 + flat.depth() * indentStep;
            int accent = nodeAccent(p, node, visualIndex);
            Rect toggleRect = null;
            int labelX;

            if (flat.expandable()) {
                toggleRect = new Rect(indentX, rect.y(), 13, rect.height());
                boolean toggleHover = toggleRect.contains(mouseX, mouseY);
                int arrowColor = toggleHover ? p.focusRing() : p.textSecondary();
                if (flat.expanded()) {
                    ChromeButtons.caretDown(canvas, indentX + 2, rect.y() + (rect.height() - 4) / 2, arrowColor);
                } else {
                    ChromeButtons.chevronRight(canvas, indentX + 4, rect.y() + (rect.height() - 7) / 2, arrowColor);
                }
                drawFolderIcon(canvas, indentX + 13, rect.y() + (rect.height() - 7) / 2, flat.expanded(), selected ? p.focusRing() : accent);
                labelX = indentX + 24;
            } else if (node.kind() == DatabaseCategoryTree.NodeKind.system) {
                List<ContentStack<Item, ItemStack>> machines = machinesForNode(node);
                if (!machines.isEmpty()) {
                    int iconSize = 14;
                    int iconX = indentX + (flat.depth() > 0 ? 2 : 0);
                    int iconY = rect.y() + (rect.height() - iconSize) / 2;
                    int idx = activeMachineIndex(machines.size(), shiftHeld);
                    pendingMachineIcons.add(new MachineIconDraw(machines.get(idx), iconX, iconY, iconSize));
                    labelX = iconX + iconSize + 4;
                } else {
                    int dotX = indentX + (flat.depth() > 0 ? 5 : 2);
                    canvas.fill(dotX, rect.y() + (rect.height() - 4) / 2, 4, 4, selected ? p.focusRing() : accent);
                    labelX = dotX + 8;
                }
            } else {
                int dotX = indentX + (flat.depth() > 0 ? 5 : 2);
                canvas.fill(dotX, rect.y() + (rect.height() - 4) / 2, 4, 4, selected ? p.focusRing() : accent);
                labelX = dotX + 8;
            }

            Component cntComp = Component.literal(Integer.toString(node.count()));
            int cntW = ChromeText.width(canvas, cntComp) + 7;
            int maxLabelW = Math.max(14, rect.right() - cntW - labelX - 2);
            int textColor = selected
                    ? p.textPrimary()
                    : flat.expandable()
                            ? (hover ? p.textPrimary() : p.textPrimary())
                            : (hover ? p.textPrimary() : p.textSecondary());
            ChromeText.drawFitted(
                canvas,
                Component.literal(node.label()),
                labelX,
                ChromeText.centeredY(rect.y(), rect.height(), canvas),
                maxLabelW,
                textColor
            );
            ChromeText.drawRight(
                canvas,
                cntComp,
                rect.right() - 4,
                ChromeText.centeredY(rect.y(), rect.height(), canvas),
                selected ? p.focusRing() : p.textMuted()
            );
            return toggleRect;
        }

        private static void drawFolderIcon(SceneCanvas canvas, int x, int y, boolean open, int color) {
            // Crisp 8x7 folder glyph (tab on top-left + folder body, subtle hollow notch when open)
            canvas.fill(x, y, 3, 1, color);
            canvas.fill(x, y + 1, 8, 1, color);
            if (open) {
                canvas.fill(x, y + 2, 1, 5, color);
                canvas.fill(x + 7, y + 2, 1, 5, color);
                canvas.fill(x + 1, y + 6, 6, 1, color);
                canvas.fill(x + 1, y + 3, 6, 3, OreUiPaint.withAlpha(color, 0.38f));
            } else {
                canvas.fill(x, y + 2, 8, 5, color);
            }
        }

        private static int nodeAccent(CirrusPalette p, DatabaseCategoryTree.CategoryNode node, int index) {
            String key = node.key();
            if (key.startsWith("dir:minecraft") || key.startsWith("sys:minecraft:")) {
                return p.costS();
            }
            if (key.startsWith("dir:jei") || key.startsWith("sys:jei:")) {
                return p.costH();
            }
            if (key.startsWith("dir:debug") || key.contains("debug")) {
                return p.costC();
            }
            if (key.startsWith("dir:native")) {
                return p.costP();
            }
            if (key.startsWith("tagaxis:provenance")) {
                return p.focusRing();
            }
            if (key.startsWith("tagaxis:process")) {
                return p.costP();
            }
            if (key.startsWith("tagaxis:trait")) {
                return p.costS();
            }
            if (key.startsWith("tagaxis:screening")) {
                return p.costH();
            }
            return switch (index % 5) {
                case 0 -> p.costP();
                case 1 -> p.costS();
                case 2 -> p.costH();
                case 3 -> p.costK();
                default -> p.costC();
            };
        }
    }

    private final class FilterStrip extends Widget {
        private final List<Rect> traitRects = new ArrayList<>();
        private @Nullable Rect clearCatRect;
        private @Nullable Rect planTargetRect;

        private FilterStrip() {
            setInteractive(true);
            onMouseClick((input, clickCount, ctx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                if (clearCatRect != null && clearCatRect.contains(local.x(), local.y())) {
                    databasePage.setActiveCategoryFilter(null);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (planTargetRect != null && planTargetRect.contains(local.x(), local.y())) {
                    shellContext.setMode(WorkbenchMode.planner);
                    if (shellContext instanceof WorkbenchShellWidget shell) {
                        shell.openTargetCatalogPicker();
                    }
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                DatabasePage.QuickFeatureFilter[] values = DatabasePage.QuickFeatureFilter.values();
                for (int i = 0; i < traitRects.size() && i < values.length; i++) {
                    if (traitRects.get(i).contains(local.x(), local.y())) {
                        databasePage.setQuickFeatureFilter(values[i]);
                        CirrusUiSound.playClickSound();
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
                return EventDispatch.pass;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 0 || h <= 0) {
                return;
            }
            CirrusPalette p = shellContext.palette();
            traitRects.clear();
            clearCatRect = null;
            planTargetRect = null;
            OreUiPaint.raisedCard(canvas, 0, 0, w, h, p, false, false);

            int cx = 6;
            int pillY = 4;
            int pillH = Math.max(14, h - 8);
            boolean filtered = databasePage.activeCategoryFilter() != null;
            Component crumb = Component.literal(activeCategoryLabel());
            int crumbMaxW = Math.min(200, Math.max(56, w / 3));
            Component fittedCrumb = ChromeText.fit(canvas, crumb, crumbMaxW);
            int crumbW = ChromeText.width(canvas, fittedCrumb) + (filtered ? 22 : 10);
            if (filtered) {
                clearCatRect = new Rect(cx, pillY, crumbW, pillH);
                boolean hov = clearCatRect.contains(mouseX, mouseY);
                OreUiPaint.selectedToggle(canvas, cx, pillY, crumbW, pillH, p, hov);
                ChromeText.draw(
                    canvas,
                    fittedCrumb,
                    cx + 5,
                    ChromeText.centeredY(pillY + 1, pillH - 1, canvas),
                    OreUiPaint.selectedSoftTextColor(p)
                );
                ChromeButtons.cross(
                    canvas,
                    cx + crumbW - 10,
                    pillY + (pillH - 5) / 2,
                    5,
                    hov ? p.ruleHardBan() : p.textSecondary()
                );
            } else {
                OreUiPaint.tagPill(canvas, cx, pillY, pillH, fittedCrumb, p.focusRing(), p);
            }
            cx += crumbW + 8;

            // Right-side "Pick Target in Planner" button + live count
            int rightX = w - 6;
            Component planComp = Component.translatable("cirrus.ui.workbench.database.plan_target");
            int planW = ChromeText.width(canvas, planComp) + 14;
            if (rightX - planW > cx + 60) {
                planTargetRect = new Rect(rightX - planW, pillY, planW, pillH);
                boolean hov = planTargetRect.contains(mouseX, mouseY);
                OreUiPaint.raisedButton(
                    canvas,
                    planTargetRect.x(),
                    planTargetRect.y(),
                    planTargetRect.width(),
                    planTargetRect.height(),
                    p,
                    false,
                    hov,
                    true,
                    false
                );
                ChromeText.draw(
                    canvas,
                    planComp,
                    planTargetRect.x() + 7,
                    ChromeText.centeredButtonY(planTargetRect.y(), planTargetRect.height(), canvas),
                    p.textOnAccent()
                );
                rightX = planTargetRect.x() - 8;
            }
            String statStr = databasePage.visibleResultCount() + " / " + databasePage.totalIndexedRecipeCount();
            Component statComp = Component.literal(statStr);
            int statW = ChromeText.width(canvas, statComp);
            if (rightX - statW > cx + 40) {
                ChromeText
                        .drawRight(canvas, statComp, rightX, ChromeText.centeredY(pillY, pillH, canvas), p.textMuted());
                rightX -= statW + 10;
            }

            // Quick trait filter pills
            DatabasePage.QuickFeatureFilter activeFilter = databasePage.quickFeatureFilter();
            for (DatabasePage.QuickFeatureFilter filter : DatabasePage.QuickFeatureFilter.values()) {
                Component lbl = Component.literal(filter.label());
                int fw = ChromeText.width(canvas, lbl) + 12;
                if (cx + fw > rightX) {
                    break;
                }
                Rect r = new Rect(cx, pillY, fw, pillH);
                traitRects.add(r);
                boolean active = filter == activeFilter;
                boolean hov = r.contains(mouseX, mouseY);
                if (active) {
                    OreUiPaint.selectedToggle(canvas, r.x(), r.y(), r.width(), r.height(), p, hov);
                } else {
                    OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), p, false, hov, false, false);
                }
                ChromeText.draw(
                    canvas,
                    lbl,
                    r.x() + 6,
                    active
                            ? ChromeText.centeredY(r.y() + 1, r.height() - 1, canvas)
                            : ChromeText.centeredButtonY(r.y(), r.height(), canvas),
                    active ? OreUiPaint.selectedSoftTextColor(p) : OreUiPaint.buttonTextColor(p, hov)
                );
                cx += fw + 3;
            }
        }
    }

    private final class ContentFocusBanner extends Widget {
        private int roleOutX, roleOutW;
        private int roleInX, roleInW;
        private int roleAnyX, roleAnyW;
        private int planX, planW;
        private int clearX, clearW;

        ContentFocusBanner() {
            onMouseClick((input, clickCount, ctx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                TargetDemand focus = databasePage.contentFocus();
                if (focus == null) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                double mx = local.x();
                double my = local.y();
                if (my < 2 || my >= height() - 2) {
                    return EventDispatch.pass;
                }
                if (mx >= roleOutX && mx < roleOutX + roleOutW) {
                    CirrusUiSound.playClickSound();
                    databasePage.setContentFocusRole(DatabasePage.ContentFocusRole.output);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (mx >= roleInX && mx < roleInX + roleInW) {
                    CirrusUiSound.playClickSound();
                    databasePage.setContentFocusRole(DatabasePage.ContentFocusRole.input);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (mx >= roleAnyX && mx < roleAnyX + roleAnyW) {
                    CirrusUiSound.playClickSound();
                    databasePage.setContentFocusRole(DatabasePage.ContentFocusRole.any);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (mx >= planX && mx < planX + planW) {
                    CirrusUiSound.playClickSound();
                    shellContext.openTab(List.of(focus), null);
                    shellContext.setMode(WorkbenchMode.planner);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (mx >= clearX && mx < clearX + clearW) {
                    CirrusUiSound.playClickSound();
                    databasePage.clearContentFocus();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            TargetDemand focus = databasePage.contentFocus();
            if (focus == null) {
                return;
            }
            CirrusPalette palette = CirrusUiTheme.palette(this);
            Font font = canvas.font();
            int w = width();
            int h = height();

            OreUiPaint.raisedCard(canvas, 0, 0, w, h, palette, false, true);
            canvas.fill(1, 2, 2, Math.max(0, h - 4), palette.focusRing());

            int slotSize = 18;
            int slotX = 6;
            int slotY = (h - slotSize) / 2;
            OreUiPaint.slot(canvas, slotX, slotY, slotSize, palette);
            var stack = CoPilotPaint.stackOf(focus.resource(), 1L);
            if (stack != null && !stack.isEmpty()) {
                CoPilotPaint.renderStack(canvas, stack, slotX + 1, slotY + 1, 16);
            }

            // Right-side action buttons: Clear [x] and Plan
            int btnH = 18;
            int btnY = (h - btnH) / 2;
            String planLabel = CirrusLangs.Launcher.focusPlanAction.string();
            clearW = 18;
            clearX = w - 5 - clearW;
            planW = Math.max(42, font.width(planLabel) + 14);
            planX = clearX - 4 - planW;

            // Role toggle pills: Recipes (Output) | Uses (Input) | All
            String outLabel = CirrusLangs.Launcher.focusRoleOutput.string();
            String inLabel = CirrusLangs.Launcher.focusRoleInput.string();
            String anyLabel = CirrusLangs.Launcher.focusRoleAny.string();
            roleAnyW = Math.max(30, font.width(anyLabel) + 10);
            roleInW = Math.max(34, font.width(inLabel) + 10);
            roleOutW = Math.max(34, font.width(outLabel) + 10);
            roleAnyX = planX - 8 - roleAnyW;
            roleInX = roleAnyX - 2 - roleInW;
            roleOutX = roleInX - 2 - roleOutW;

            int textX = slotX + slotSize + 6;
            int textMaxW = Math.max(24, roleOutX - textX - 6);
            String title = CoPilotPaint.resourceName(focus.resource()).getString();
            String clipped = font.plainSubstrByWidth(title, textMaxW);
            canvas.drawString(clipped, textX, (h - font.lineHeight) / 2, palette.textPrimary(), false);

            DatabasePage.ContentFocusRole activeRole = databasePage.contentFocusRole();
            drawRolePill(canvas, font, roleOutX, btnY, roleOutW, btnH, outLabel, activeRole == DatabasePage.ContentFocusRole.output, mouseX, mouseY, palette);
            drawRolePill(canvas, font, roleInX, btnY, roleInW, btnH, inLabel, activeRole == DatabasePage.ContentFocusRole.input, mouseX, mouseY, palette);
            drawRolePill(canvas, font, roleAnyX, btnY, roleAnyW, btnH, anyLabel, activeRole == DatabasePage.ContentFocusRole.any, mouseX, mouseY, palette);

            boolean planHov = mouseX >= planX && mouseX < planX + planW && mouseY >= btnY && mouseY < btnY + btnH;
            OreUiPaint.raisedButton(canvas, planX, btnY, planW, btnH, palette, false, planHov, true, false);
            canvas.drawString(planLabel, planX + (planW - font.width(planLabel)) / 2, btnY + (btnH - font.lineHeight) / 2, palette.textOnAccent(), true);

            boolean clearHov = mouseX >= clearX && mouseX < clearX + clearW && mouseY >= btnY && mouseY < btnY + btnH;
            OreUiPaint.raisedButton(canvas, clearX, btnY, clearW, btnH, palette, false, clearHov, false, false);
            String xLbl = "×";
            canvas.drawString(xLbl, clearX + (clearW - font.width(xLbl)) / 2, btnY + (btnH - font.lineHeight) / 2, clearHov ? palette.diffRemoved() : palette.textSecondary(), false);
        }

        private void drawRolePill(
            SceneCanvas canvas,
            Font font,
            int x,
            int y,
            int w,
            int h,
            String label,
            boolean selected,
            int mouseX,
            int mouseY,
            CirrusPalette palette
        ) {
            boolean hovered = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
            if (selected) {
                OreUiPaint.selectedToggle(canvas, x, y, w, h, palette, hovered);
            } else {
                OreUiPaint.raisedButton(canvas, x, y, w, h, palette, false, hovered, false, false);
            }
            int ink = selected ? palette.focusRing() : palette.textSecondary();
            canvas.drawString(label, x + (w - font.width(label)) / 2, y + (h - font.lineHeight) / 2, ink, false);
        }
    }
}
