package dev.vfyjxf.cirrus.internal.lifecycle;

import dev.vfyjxf.cirrus.api.content.ComponentCanonicalizer;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseCatalogCache;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSideRequirement;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverLookup;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.ExecutionDriverHandle;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.ScreenContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.SideContext;
import dev.vfyjxf.cirrus.internal.integration.jei.JeiIntegration;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.bridge.WorldFacilityRegistry;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionDriverApiImpl;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionTargetRecipeState;
import dev.vfyjxf.cirrus.recipe.execution.driver.slot.CraftingTableExecutionDriver;
import dev.vfyjxf.cirrus.recipe.execution.interaction.CraftingTableLikeInteraction;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiRecipeLayoutResolver;
import dev.vfyjxf.cirrus.ui.widget.calculator.page.DatabasePage;
import dev.vfyjxf.cirrus.ui.workbench.flow.ExecutionChecklistWidget;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.util.Optional;

@OnlyIn(Dist.CLIENT)
public final class CirrusClientRuntime {

    private CirrusClientRuntime() {
        throw new AssertionError("This class should not be instantiated!");
    }

    public static void afterLoad() {
        installExecutionChecklistProbe();
        prewarmPlanningGraphAndDatabase();
    }

    private static void installExecutionChecklistProbe() {
        ExecutionChecklistWidget.ProbeSources.installInteractionResolver(entry -> {
            if (entry == null) {
                return Optional.empty();
            }
            Object raw = entry.recipe();
            boolean isCrafting = (raw instanceof RecipeHolder<?> holder && holder.value() instanceof CraftingRecipe)
                    || raw instanceof CraftingRecipe;
            if (!isCrafting) {
                return Optional.empty();
            }
            ExecutionDriverApiImpl api = ExecutionDriverApiImpl.instance();
            if (api == null) {
                return Optional.empty();
            }
            ExecutionDriverHandle handle = api.resolveClient(
                DriverLookup.of(
                    new SideContext(ExecutionSideRequirement.client),
                    new ScreenContext(CraftingScreen.class),
                    new MenuContext(CraftingMenu.class)
                )
            );
            if (handle == null) {
                return Optional.empty();
            }
            return Optional.of(CraftingTableLikeInteraction.automatic(CraftingTableExecutionDriver.interactionId));
        });
    }

    /**
     * Runs planner graph compilation FIRST and chains database catalog index prewarm immediately
     * after it finishes. This eliminates dual ForkJoinPool CPU contention on startup, makes the
     * Workbench usable immediately, and ensures 100% of JEI layouts and empty-category probes are
     * already warm in {@link JeiRecipeLayoutResolver} when the database index builds.
     */
    private static void prewarmPlanningGraphAndDatabase() {
        CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedOrCreate();
        WorldFacilityRegistry.installed().ifPresent(registry -> registry.applyRulesTo(runtime.guidanceStore()));
        ExecutionTargetRecipeState.setPlanStateSource(runtime::publishedVersion);
        Runnable runChained = () -> {
            Optional<CirrusPlanningRuntime> active = CirrusPlanningRuntime.shared();
            if (active.isPresent()) {
                active.get().reloadFromRuntimeAsync().whenComplete(
                    (snap, err) -> DatabasePage.prewarmSystemCatalogIndex("clientLifecycleLoad")
                );
            } else {
                DatabasePage.prewarmSystemCatalogIndex("clientLifecycleLoad");
            }
        };
        if (JeiIntegration.systemsReady() || JeiIntegration.jeiAbsent()) {
            runChained.run();
            return;
        }
        JeiIntegration.onSystemsReady(runChained);
    }

    public static void beforeUnload() {
        // runs on world unload AND on datapack reload (the lifecycle driver's
        // default reload action is unload-then-load); the catalog cache key only
        // fingerprints system identity — recipe content changes under stable
        // system instances on reload, so without this invalidate the prewarm
        // would hit the cache and serve the pre-reload catalog until TTL expiry
        RecipeDatabaseCatalogCache.invalidate();
        JeiRecipeLayoutResolver.clearIgnoredLayouts();
        ExecutionChecklistWidget.ProbeSources.clear();
        ExecutionTargetRecipeState.setPlanStateSource(null);
        CirrusPlanningRuntime.closeShared();
        ComponentCanonicalizer.clear();
    }
}
