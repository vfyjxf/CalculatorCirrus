package dev.vfyjxf.cirrus.ui.workbench.chrome;

import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.workbench.state.SessionTabState;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.coal;
import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.demand;
import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.ironIngot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChromeTopDockTest {

    private static MachineRule machineRule(String ruleId) {
        return new MachineRule(
            ruleId,
            GuidanceScope.session,
            RuleStrength.softPrefer,
            OfflineContentTypes.machine("minecraft:furnace"),
            true
        );
    }

    @Test
    void presetSelectionWritesAComposableStrategyPresetProfile() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 2L)));
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);
        ctx.publishGraph();

        StrategyConfig customCfg = StrategyConfig.builder()
                .allowBuildNewChannels(false)
                .materialWeight(2.5)
                .newChannelSetupWeight(1.8)
                .build();
        StrategyPreset customPreset = new StrategyPreset(
            ResourceLocation.fromNamespaceAndPath("user", "no_machines_frugal"),
            "No Machines",
            customCfg
        );

        assertTrue(dock.selectPreset(customPreset));

        PlanningProfile profile = ctx.controller().state().profile();
        assertEquals("user:no_machines_frugal", profile.profileId());
        assertEquals("No Machines", profile.presetName());
        assertEquals(customCfg, profile.strategy());
        assertEquals(CostWeights.fromStrategy(customCfg), profile.weights());
        assertEquals("user:no_machines_frugal", dock.currentPresetId());
        assertEquals(
            customCfg,
            ctx.backend.requests.get(ctx.backend.requests.size() - 1).profile().strategy()
        );
        assertFalse(dock.selectPreset(null));
        assertEquals("user:no_machines_frugal", ctx.controller().state().profile().profileId());

        ChromeTestContext bare = new ChromeTestContext(1280f, 720f, List.of());
        bare.tabManager().closeAll();
        TopCommandDockWidget noController = new TopCommandDockWidget(bare);
        assertFalse(noController.selectPreset(ChromeProfiles.balancedPreset));
    }

    @Test
    void undoAndRedoDisabledStateFollowsTheSnapshotHistory() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 2L)));
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);
        ctx.publishGraph();

        assertFalse(dock.canUndo());
        assertFalse(dock.canRedo());
        assertFalse(dock.undo());
        assertFalse(dock.redo());
        assertEquals(0, ctx.backend.undoCallCount());
        assertEquals(0, ctx.backend.redoCallCount());

        ctx.controller().refine(new ApplyRulesFeedback(List.of(machineRule("rule-undo")), false), null);
        assertTrue(dock.canUndo());
        assertFalse(dock.canRedo());
        assertEquals(1, ctx.backend.refineCalls());

        assertTrue(dock.undo());
        assertEquals(1, ctx.backend.undoCallCount());
        assertFalse(dock.canUndo());
        assertTrue(dock.canRedo());

        assertTrue(dock.redo());
        assertEquals(1, ctx.backend.redoCallCount());
        assertTrue(dock.canUndo());
        assertFalse(dock.canRedo());
    }

    @Test
    void sendButtonNeverDispatchesWithoutAFeasiblePlan() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 2L)));
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);

        assertFalse(dock.sendToExecution());
        assertEquals(0, ctx.sendExecutionCalls);
        assertEquals(CirrusLangs.Workbench.Flow.bannerUnreachable.key(), lastToast(ctx));

        ctx.publishGraph(request -> ChromeTestContext.result(PlanningStatus.feasible, List.of()));
        assertFalse(dock.sendToExecution());
        assertEquals(0, ctx.sendExecutionCalls);

        ctx.publishGraph();
        assertTrue(dock.sendToExecution());
        assertEquals(1, ctx.sendExecutionCalls);
        assertEquals(7L, dock.elapsedMillis());
    }

    @Test
    void targetPickerToggleIsReachedThroughTheSceneLookup() {
        ChromeTestContext ctx = new ChromeTestContext();
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);
        RecipeAssistantPopupWidget picker = new RecipeAssistantPopupWidget(ctx);

        assertFalse(dock.openTargetPicker(), "an unmounted dock cannot resolve its target picker neighbour");

        try (ChromeTestContext.Mounted mounted = ChromeTestContext.mount(dock, picker)) {
            assertTrue(dock.openTargetPicker());
            assertTrue(picker.isOpen());
            assertEquals(RecipeAssistantPopupWidget.Mode.targetCatalogPicker, picker.mode());
            assertTrue(dock.openTargetPicker());
            assertFalse(picker.isOpen());
        }
    }

    @Test
    void targetAmountsAndBasketEditsGoThroughSetTargets() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 5L)));
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);

        assertEquals(5L, dock.primaryAmount());
        assertTrue(dock.applyTargetAmount(7L));
        assertEquals(List.of(demand(ironIngot, 7L)), lastTargets(ctx));

        var recipeSystem = new RecipeSystem<String>() {
            @Override
            public Namespace systemId() {
                return Namespace.parse("minecraft:crafting");
            }

            @Override
            public Class<?> basicType() {
                return String.class;
            }

            @Override
            public ResourceLocation getId(String recipe) {
                return ResourceLocation.parse("test:" + recipe);
            }

            @Override
            public String findRecipe(String uniqueId) {
                return uniqueId;
            }

            @Override
            public String findRecipe(ResourceLocation registryName) {
                return registryName.getPath();
            }

            @Override
            public int hash(String recipe) {
                return recipe.hashCode();
            }

            @Override
            public boolean sameRecipe(String r1, String r2) {
                return r1.equals(r2);
            }

            @Override
            public RichIterable<String> allRecipes() {
                return Lists.immutable.empty();
            }
        };
        var primaryRecipe = RecipeEntry.of(recipeSystem, "pinned_iron");
        ctx.setTargets(List.of(demand(ironIngot, 7L)), primaryRecipe);
        assertTrue(dock.applyTargetAmount(11L));
        assertEquals(List.of(demand(ironIngot, 11L)), lastTargets(ctx));
        assertEquals(
            primaryRecipe,
            ctx.targetCalls.get(ctx.targetCalls.size() - 1).primaryRecipe(),
            "Changing target amount in top dock must preserve primaryRecipe"
        );

        assertTrue(dock.applyTarget(coal, false));
        assertEquals(List.of(demand(coal, 1L)), lastTargets(ctx));

        assertTrue(dock.applyTarget(coal, true));
        assertEquals(List.of(demand(coal, 2L)), lastTargets(ctx));
        assertEquals(2L, dock.primaryAmount());

        assertFalse(dock.applyTarget(null, false));

        boolean previousLiveStock = ExecutionOverlayClientConfig.workbenchUseLiveStock();
        try {
            assertFalse(dock.liveStockToggle().toggled());
            assertFalse(ctx.controller().state().useLiveStock());
            assertTrue(dock.toggleLiveStock());
            assertTrue(dock.liveStockToggle().toggled());
            assertTrue(ctx.controller().state().useLiveStock());
            assertTrue(ExecutionOverlayClientConfig.workbenchUseLiveStock());
            assertTrue(dock.toggleLiveStock());
            assertFalse(dock.liveStockToggle().toggled());
            assertFalse(ctx.controller().state().useLiveStock());
            assertFalse(ExecutionOverlayClientConfig.workbenchUseLiveStock());
        } finally {
            ExecutionOverlayClientConfig.setWorkbenchUseLiveStock(previousLiveStock);
        }
    }

    @Test
    void liveStockToggleStatePersistsAcrossNewTabsAndDocks() {
        boolean previous = ExecutionOverlayClientConfig.workbenchUseLiveStock();
        try {
            ExecutionOverlayClientConfig.setWorkbenchUseLiveStock(true);
            ChromeTestContext firstCtx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 1L)));
            TopCommandDockWidget firstDock = new TopCommandDockWidget(firstCtx);
            assertTrue(firstDock.liveStockToggle().toggled());

            assertTrue(firstDock.toggleLiveStock());
            assertFalse(ExecutionOverlayClientConfig.workbenchUseLiveStock());

            SessionTabState freshTab = new SessionTabState("remember-stock-off");
            assertFalse(freshTab.useLiveStock(), "new tab must remember stock-sensitive OFF preference");

            ChromeTestContext reopenedCtx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 1L)));
            TopCommandDockWidget reopenedDock = new TopCommandDockWidget(reopenedCtx);
            assertFalse(reopenedDock.liveStockToggle().toggled(), "reopened dock must remember stock-sensitive OFF");
            assertFalse(reopenedCtx.controller().state().useLiveStock());

            assertTrue(reopenedDock.toggleLiveStock());
            assertTrue(ExecutionOverlayClientConfig.workbenchUseLiveStock());
            SessionTabState restoredTab = new SessionTabState("remember-stock-on");
            assertTrue(restoredTab.useLiveStock(), "new tab must remember stock-sensitive ON preference");
        } finally {
            ExecutionOverlayClientConfig.setWorkbenchUseLiveStock(previous);
        }
    }

    @Test
    void searchPreviewSurfacesPlanStepsAndFallsBackToThePalette() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of(demand(ironIngot, 2L)));
        ctx.graph.add(ironIngot, coal);
        ctx.publishGraph();
        TopCommandDockWidget dock = new TopCommandDockWidget(ctx);

        dock.setSearchQuery("iron");
        assertFalse(dock.matchedPlanStepIds().isEmpty());
        assertEquals("s001", dock.matchedPlanStepIds().get(0));
        assertTrue(dock.focusNextSearchMatch());

        assertFalse(dock.activatePreview(-1));
        assertEquals(1, ctx.openPaletteCalls);

        assertTrue(dock.more());
        assertEquals(2, ctx.openPaletteCalls);
    }

    private static List<TargetDemand> lastTargets(ChromeTestContext ctx) {
        return ctx.targetCalls.get(ctx.targetCalls.size() - 1).targets();
    }

    private static String lastToast(ChromeTestContext ctx) {
        return ctx.toasts.get(ctx.toasts.size() - 1);
    }
}
