package dev.vfyjxf.cirrus.internal.integration.jei;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningService;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.content.type.FluidStackType;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.bridge.PlanningContextFactory;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionQueueStore;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorScreen;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.flow.StepNodeCardRenderer;
import dev.vfyjxf.cirrus.ui.workbench.layout.PreparationLedgerModel;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IBookmarkManager;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Pure public-API bridge between Cirrus production flows and JEI's {@link IBookmarkManager}.
 */
public final class JeiPlanBookmarkBridge {

    private JeiPlanBookmarkBridge() {}

    public static boolean isPlanBookmarked(@Nullable ProductionPlan plan) {
        return isPlanBookmarked(plan, List.of());
    }

    public static boolean isPlanBookmarked(@Nullable ProductionPlan plan, List<TargetDemand> targets) {
        if (plan == null) {
            return false;
        }
        String id = CirrusPlanBookmarkStore.planKeyOf(plan, targets);
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = CirrusPlanBookmarkStore.find(id);
        if (entry == null) {
            return false;
        }
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime != null) {
            IBookmarkManager bookmarks = runtime.getGuiRuntime().getBookmarkManager();
            if (!bookmarks.contains(PlanFlowRecipeCategory.recipeType, PlanFlowRecipe.of(entry))) {
                CirrusPlanBookmarkStore.remove(id);
                return false;
            }
        }
        return true;
    }

    /**
     * Toggles a production plan flow bookmark in JEI via {@link IBookmarkManager}. Returns {@code true} if now bookmarked.
     */
    public static boolean togglePlanBookmark(
        ProductionPlan plan,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds
    ) {
        return togglePlanBookmark(plan, List.of(), null, ledger, checkedStepIds);
    }

    /**
     * Toggles a production plan flow bookmark in JEI using full workbench context (targets, compiled graph, ledger).
     */
    public static boolean togglePlanBookmark(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable CompiledRecipeGraph graph,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds
    ) {
        List<TargetDemand> safeTargets = targets == null ? List.of() : targets;
        String key = CirrusPlanBookmarkStore.planKeyOf(plan, safeTargets);
        if (isPlanBookmarked(plan, safeTargets)) {
            removePlanBookmark(key);
            return false;
        }
        return bookmarkPlan(plan, safeTargets, graph, ledger, checkedStepIds);
    }

    public static void bookmarkPlan(
        ProductionPlan plan,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds
    ) {
        bookmarkPlan(plan, List.of(), null, ledger, checkedStepIds);
    }

    public static boolean bookmarkPlan(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable CompiledRecipeGraph graph,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds
    ) {
        List<TargetDemand> safeTargets = targets == null ? List.of() : targets;
        String title = resolveDisplayTitle(plan, safeTargets, graph);
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = CirrusPlanBookmarkStore
                .fromPlan(plan, safeTargets, graph, ledger, checkedStepIds, title);
        CirrusPlanBookmarkStore.put(entry);
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime != null) {
            IBookmarkManager bookmarks = runtime.getGuiRuntime().getBookmarkManager();
            PlanFlowRecipe recipe = PlanFlowRecipe.of(entry);
            if (!bookmarks.contains(PlanFlowRecipeCategory.recipeType, recipe)) {
                boolean added = bookmarks.add(PlanFlowRecipeCategory.recipeType, recipe);
                if (!added && !bookmarks.contains(PlanFlowRecipeCategory.recipeType, recipe)) {
                    CirrusPlanBookmarkStore.remove(entry.id());
                    return false;
                }
            }
        }
        return true;
    }

    public static void removePlanBookmark(String id) {
        CirrusPlanBookmarkStore.PlanBookmarkEntry existing = CirrusPlanBookmarkStore.find(id);
        CirrusPlanBookmarkStore.remove(id);
        if (existing == null) {
            return;
        }
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime != null) {
            runtime.getGuiRuntime().getBookmarkManager()
                    .remove(PlanFlowRecipeCategory.recipeType, PlanFlowRecipe.of(existing));
        }
    }

    public static void showRecipesFor(@Nullable StackKey resource) {
        showRoleFor(resource, RecipeIngredientRole.OUTPUT);
    }

    public static void showUsesFor(@Nullable StackKey resource) {
        showRoleFor(resource, RecipeIngredientRole.INPUT);
    }

    private static void showRoleFor(@Nullable StackKey resource, RecipeIngredientRole role) {
        if (resource == null) {
            return;
        }
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime == null) {
            return;
        }
        ContentStack<?, ?> content = resolveDisplayContent(resource);
        Object ingredient = (content != null && !content.isEmpty()) ? content.value() : null;
        if (ingredient == null) {
            return;
        }
        IIngredientManager manager = runtime.getIngredientManager();
        IFocusFactory focusFactory = runtime.getJeiHelpers().getFocusFactory();
        manager.createTypedIngredient(ingredient).ifPresent(typed -> {
            runtime.getGuiRuntime().getRecipesGui().show(focusFactory.createFocus(role, typed));
        });
    }

    static void openBookmarkInWorkbench(CirrusPlanBookmarkStore.PlanBookmarkEntry entry) {
        openBookmarkInWorkbench(entry, 1);
    }

    static void openBookmarkInWorkbench(CirrusPlanBookmarkStore.PlanBookmarkEntry entry, int scaleMultiplier) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        int mult = Math.max(1, scaleMultiplier);
        List<TargetDemand> demands = scaledTargetDemands(entry, mult);
        CalculatorScreen screen = new CalculatorScreen();
        mc.setScreen(screen);
        screen.shell().tabManager().openOrFocusTab(demands, null);
    }

    static void sendBookmarkToExecution(CirrusPlanBookmarkStore.PlanBookmarkEntry entry) {
        sendBookmarkToExecution(entry, 1);
    }

    static void sendBookmarkToExecution(CirrusPlanBookmarkStore.PlanBookmarkEntry entry, int scaleMultiplier) {
        int mult = Math.max(1, scaleMultiplier);
        CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedOrCreate();
        if (runtime.currentSnapshot().isEmpty()) {
            runtime.reloadFromRuntimeAsync().thenAccept(snapOpt -> {
                if (snapOpt.isEmpty()) {
                    return;
                }
                Minecraft mc = Minecraft.getInstance();
                if (mc != null) {
                    mc.execute(() -> enqueueResolvedBookmark(entry, runtime, mult));
                }
            });
            return;
        }
        enqueueResolvedBookmark(entry, runtime, mult);
    }

    private static void enqueueResolvedBookmark(
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry,
        CirrusPlanningRuntime runtime,
        int scaleMultiplier
    ) {
        ProductionPlan plan = scaleMultiplier == 1 ? entry.livePlan() : null;
        if (plan == null) {
            plan = recomputePlanForBookmark(entry, runtime, scaleMultiplier);
        }
        if (plan == null) {
            return;
        }
        CompiledRecipeGraph graph = runtime.currentGraph().orElse(null);
        RecipeEntry<?> resolved = null;
        int resolvedTimes = 1;
        int craftStepCount = 0;
        for (int i = plan.steps().size() - 1; i >= 0; i--) {
            PlanStep step = plan.steps().get(i);
            CompiledRecipeKey key = null;
            int batches = 1;
            if (step instanceof CraftStep craft) {
                key = craft.recipeKey();
                batches = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, craft.batches()));
                craftStepCount++;
            } else if (step instanceof ConvertStep convert) {
                key = convert.conversionRecipeKey();
                batches = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, convert.batches()));
                craftStepCount++;
            }
            if (key == null) {
                continue;
            }
            RecipeEntry<?> candidate = runtime.resolveRecipeEntry(key).orElse(null);
            if (candidate == null) {
                continue;
            }
            if (resolved == null) {
                resolved = candidate;
                resolvedTimes = batches;
            }
            if (graph != null) {
                boolean matches = graph.recipeByKey(key)
                        .map(r -> r.outputs().stream().anyMatch(o -> entry.primaryResource().equals(o.resource())))
                        .orElse(false);
                if (matches) {
                    resolved = candidate;
                    resolvedTimes = batches;
                    break;
                }
            }
        }
        if (resolved == null) {
            return;
        }
        int totalCraftSteps = Math.max(1, Math.max(craftStepCount, entry.craftSteps()));
        ExecutionQueueStore.enqueue(resolved, Math.max(1, resolvedTimes), plan, totalCraftSteps, true);
        ExecutionOverlayOpenState.setOpen(true);
    }

    private static @Nullable ProductionPlan recomputePlanForBookmark(
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry,
        CirrusPlanningRuntime runtime,
        int scaleMultiplier
    ) {
        PlanningService service = runtime.currentService().orElse(null);
        PlanningContextFactory factory = runtime.contextFactory().orElse(null);
        if (service == null || factory == null) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        List<TargetDemand> targets = scaledTargetDemands(entry, Math.max(1, scaleMultiplier));
        PlanningContext rawCtx = factory.createContext(mc == null ? null : mc.player, null, runtime.guidanceStore());
        InventorySnapshot filteredInv = PlanningContextFactory.excludeTargetStock(rawCtx.inventory(), targets);
        PlanningContext ctx = rawCtx.withInventory(filteredInv);
        PlanningRequest request = new PlanningRequest(
            targets,
            ctx,
            PlanningProfile.defaultBalanced(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult result = service.planOnce(request);
        if (result.paretoPlans().isEmpty()) {
            return null;
        }
        return result.paretoPlans().get(0);
    }

    private static List<TargetDemand> scaledTargetDemands(
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry,
        int scaleMultiplier
    ) {
        int mult = Math.max(1, scaleMultiplier);
        List<CirrusPlanBookmarkStore.MaterialLine> saved = entry.targets();
        if (!saved.isEmpty()) {
            List<TargetDemand> out = new ArrayList<>(saved.size());
            for (CirrusPlanBookmarkStore.MaterialLine line : saved) {
                out.add(new TargetDemand(line.resource(), safeScale(Math.max(1L, line.needed()), mult)));
            }
            return out;
        }
        return List.of(new TargetDemand(entry.primaryResource(), safeScale(Math.max(1L, entry.primaryAmount()), mult)));
    }

    private static String resolveDisplayTitle(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable CompiledRecipeGraph explicitGraph
    ) {
        if (!targets.isEmpty()) {
            String primary = CoPilotPaint.resourceName(targets.get(0).resource()).getString();
            return targets.size() > 1 ? (primary + " +" + (targets.size() - 1)) : primary;
        }
        CompiledRecipeGraph graph = explicitGraph;
        if (graph == null) {
            CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedIfCreated();
            graph = runtime == null ? null : runtime.currentGraph().orElse(null);
        }
        for (int i = plan.steps().size() - 1; i >= 0; i--) {
            StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer
                    .resolve(plan.steps().get(i), graph, null, false);
            if (visuals.primaryOutput() != null) {
                return CoPilotPaint.resourceName(visuals.primaryOutput()).getString();
            }
        }
        return plan.planId();
    }

    static Optional<ITypedIngredient<?>> resolveTypedIngredient(@Nullable StackKey resource) {
        if (resource == null) {
            return Optional.empty();
        }
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime == null) {
            return Optional.empty();
        }
        ContentStack<?, ?> content = resolveDisplayContent(resource);
        if (content == null || content.isEmpty() || content.value() == null) {
            return Optional.empty();
        }
        Object raw = content.value();
        if (raw instanceof ItemStack itemStack) {
            ItemStack copy = itemStack.copy();
            copy.setCount(1);
            raw = copy;
        }
        try {
            return runtime.getIngredientManager().createTypedIngredient(raw).map(t -> (ITypedIngredient<?>) t);
        } catch (RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    static @Nullable ContentStack<?, ?> resolveDisplayContent(@Nullable StackKey resource) {
        if (resource == null) {
            return null;
        }
        try {
            ContentStack<?, ?> content = resource.toStack(1L);
            if (!content.isEmpty()) {
                return content;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless environments have no bound client content bridge.
        }
        return null;
    }

    static ItemStack resolveDisplayStack(StackKey resource) {
        ContentStack<?, ?> content = resolveDisplayContent(resource);
        if (content != null && content.value() instanceof ItemStack itemStack) {
            ItemStack copy = itemStack.copy();
            copy.setCount(1);
            return copy;
        }
        return new ItemStack(Items.CRAFTING_TABLE);
    }

    static PlanFlowViewModel.ResourceUnitSpec resolveUnitSpec(@Nullable StackKey resource) {
        if (resource == null) {
            return PlanFlowViewModel.ResourceUnitSpec.plain;
        }
        boolean fluidKey = isFluidContentType(resource.contentTypeId());
        ContentStack<?, ?> content = resolveDisplayContent(resource);
        if (content != null && !content.isEmpty()) {
            if (content.value() instanceof ItemStack stack) {
                return new PlanFlowViewModel.ResourceUnitSpec(
                    PlanFlowViewModel.QuantityUnitKind.itemStack,
                    Math.max(1L, stack.getMaxStackSize())
                );
            }
            if (fluidKey || content.type() instanceof FluidStackType) {
                return PlanFlowViewModel.ResourceUnitSpec.fluid;
            }
            long unitQty = content.type().quantity();
            if (unitQty > 1L) {
                return new PlanFlowViewModel.ResourceUnitSpec(PlanFlowViewModel.QuantityUnitKind.itemStack, unitQty);
            }
            return PlanFlowViewModel.ResourceUnitSpec.plain;
        }
        if (fluidKey) {
            return PlanFlowViewModel.ResourceUnitSpec.fluid;
        }
        if (ValueTypeVisualRegistry.isValueResourceKey(resource)) {
            return PlanFlowViewModel.ResourceUnitSpec.plain;
        }
        return PlanFlowViewModel.ResourceUnitSpec.defaultItem;
    }

    private static boolean isFluidContentType(@Nullable Namespace contentTypeId) {
        if (contentTypeId == null) {
            return false;
        }
        return Namespace.ofMc("fluid").equals(contentTypeId) || contentTypeId.path().contains("fluid");
    }

    private static long safeScale(long base, int mult) {
        if (mult <= 1) {
            return base;
        }
        try {
            return Math.multiplyExact(base, mult);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
