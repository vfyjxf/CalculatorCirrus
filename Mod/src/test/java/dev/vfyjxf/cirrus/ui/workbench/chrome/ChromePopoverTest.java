package dev.vfyjxf.cirrus.ui.workbench.chrome;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchIntegrationProvider;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellWidget;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchSurfaces;
import dev.vfyjxf.cirrus.ui.workbench.WorkspaceProvider;
import dev.vfyjxf.cirrus.ui.workbench.state.CommandPaletteEngine;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.SessionTabManager;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.coal;
import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.demand;
import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.goldIngot;
import static dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeTestContext.ironIngot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the real planning mode selector, Add Target -> Pick Target modal routing,
 * and cached catalog indexing for large item catalogs.
 */
class ChromePopoverTest {

    @Test
    void presetModesOnlyExposeBuiltInSolverModesAndMatchActiveIds() {
        List<StrategyPreset> presets = ChromeProfiles.availablePresets();
        assertEquals(6, presets.size());
        for (StrategyPreset preset : presets) {
            var profile = ChromeProfiles.forStrategyPreset(preset, null);
            assertTrue(
                ChromeProfiles.isPresetActive(preset, profile.profileId()),
                "active check must match " + preset.id() + " against " + profile.profileId()
            );
            assertTrue(ChromeProfiles.isPresetActive(preset, preset.id().toString()));
            assertTrue(ChromeProfiles.presetLabel(preset).getContents() instanceof TranslatableContents);
            assertTrue(ChromeProfiles.presetDescription(preset).getContents() instanceof TranslatableContents);
        }
    }

    @Test
    void targetCatalogPickerCachesLargeCatalogAndKeepsSelectedItemRecipesVisibleWhileSearching() {
        ChromeTestContext ctx = new ChromeTestContext(1280f, 720f, List.of());
        StackKey ore = OfflineContentTypes.item("minecraft:iron_ore");
        ctx.graph.add(ironIngot, coal, goldIngot, ore);
        ctx.graph.addRecipe(
            new CompiledRecipe(
                1,
                new CompiledRecipeKey(
                    Namespace.parse("minecraft:smelting"),
                    Optional.of(ResourceLocation.parse("minecraft:smelt_iron")),
                    0L
                ),
                RecipeRole.standardProduction,
                List.of(new InputSlot(0, 1L, Optional.empty(), List.of(ore), SlotMatchMode.identity)),
                List.of(),
                List.of(new OutputSlot(ironIngot, 1L)),
                new MachineRequirement(
                    Optional.empty(),
                    List.of(OfflineContentTypes.machine("minecraft:furnace")),
                    false
                ),
                Map.of()
            )
        );
        for (int i = 0; i < 1500; i++) {
            ctx.graph.add(OfflineContentTypes.item("testmod:bulk_item_" + i));
        }

        RecipeAssistantPopupWidget picker = new RecipeAssistantPopupWidget(ctx);
        picker.openTargetCatalogPicker();
        assertTrue(picker.isOpen());
        assertEquals(RecipeAssistantPopupWidget.Mode.targetCatalogPicker, picker.mode());

        // Full catalog is exposed without the legacy 1000-item truncation cap.
        List<CommandPaletteEngine.CatalogEntry> first = CommandPaletteEngine.queryCatalogEntries("", ctx.graph, Integer.MAX_VALUE);
        List<CommandPaletteEngine.CatalogEntry> second = CommandPaletteEngine.queryCatalogEntries("", ctx.graph, Integer.MAX_VALUE);
        assertSame(first, second, "unchanged graph empty-query catalog must be served from O(1) cache");
        assertTrue(first.size() >= 1504, "expected full catalog size >= 1504, got " + first.size());

        // Searching left catalog for "iron_ingot" must select ironIngot AND still show its furnace recipe
        // even though the recipe inputs ("iron_ore") / machine ("furnace") do not contain "iron_ingot".
        picker.setSearchQuery("iron_ingot");
        assertEquals(ironIngot, picker.targetResource());
        assertEquals(1, picker.candidates().size(), "target catalog search must not hide selected item recipes");

        assertTrue(picker.commitPickedTarget(false, null));
        assertFalse(picker.isOpen());
        assertEquals(List.of(demand(ironIngot, 1L)), ctx.targetCalls.get(ctx.targetCalls.size() - 1).targets());
    }

    @Test
    void clickingTopbarAddTargetOpensPickTargetModalInShell() {
        ChromeTestContext.RecordingBackend backend = new ChromeTestContext.RecordingBackend(
            ChromeTestContext::defaultResult
        );
        SessionTabManager tabs = new SessionTabManager(
            state -> new PlannerWorkbenchController(state, backend, ChromeTestContext.requestSource(), Runnable::run)
        );
        WorkspaceProvider emptyWorkspaces = new WorkspaceProvider() {
            @Override
            public Widget plannerWorkspace(WorkbenchShellContext ctx) {
                return new WidgetGroup<>();
            }

            @Override
            public Widget facilitiesWorkspace(WorkbenchShellContext ctx) {
                return new WidgetGroup<>();
            }

            @Override
            public Widget settingsWorkspace(WorkbenchShellContext ctx) {
                return new WidgetGroup<>();
            }

            @Override
            public Widget databaseWorkspace(@Nullable WorkbenchShellContext ctx) {
                return new WidgetGroup<>();
            }
        };
        WorkbenchShellWidget shell = new WorkbenchShellWidget(emptyWorkspaces, tabs, WorkbenchMode.planner);
        WorkbenchSurfaces.install(shell, new WorkbenchIntegrationProvider());
        try (ChromeTestContext.Mounted mounted = ChromeTestContext.mount(shell)) {
            shell.applyViewport(1280f, 720f);
            mounted.scene.stabilize();
            mounted.scene.layout();
            mounted.root.applyLayout();

            TopCommandDockWidget topDock = shell.children().stream()
                    .filter(TopCommandDockWidget.class::isInstance).map(TopCommandDockWidget.class::cast)
                    .findFirst().orElse(null);
            assertNotNull(topDock);
            Rect dockBounds = topDock.absoluteBounds();
            Rect targetRect = topDock.targetSlotRect();
            double clickX = dockBounds.x() + targetRect.x() + targetRect.width() / 2.0;
            double clickY = dockBounds.y() + targetRect.y() + targetRect.height() / 2.0;
            mounted.scene.mouseClicked(clickX, clickY, 0);
            assertTrue(mounted.scene.mouseReleased(clickX, clickY, 0));

            assertTrue(shell.recipeAssistant().isOpen(), "clicking Add Target must open Pick Target & Recipe modal");
            assertEquals(RecipeAssistantPopupWidget.Mode.targetCatalogPicker, shell.recipeAssistant().mode());
        } finally {
            shell.shutdown();
        }
    }
}
