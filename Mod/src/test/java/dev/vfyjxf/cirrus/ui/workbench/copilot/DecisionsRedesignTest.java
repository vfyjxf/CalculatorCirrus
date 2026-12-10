package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.OreUiTextures;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchBreakpoint;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.state.PlannerWorkbenchController;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cirrus.ui.workbench.state.SessionTabManager;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.cost;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.furnace;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.input;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.ironIngot;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.ironOre;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.key;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.option;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.prompt;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.resolved;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.smeltIron;
import static dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotTestFixtures.smelting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecisionsRedesignTest {

    private static final StackKey crusherItem = OfflineContentTypes.item("create:crushing_wheel");
    private static final StackKey pressItem = OfflineContentTypes.item("create:mechanical_press");
    private static final MachineEntry crusher = MachineEntry.fromKey(crusherItem);
    private static final MachineEntry press = MachineEntry.fromKey(pressItem);
    private static final CompiledRecipeKey blastIron = key("minecraft:blasting", "minecraft:iron_ingot_from_blasting");
    private static final CompiledRecipeKey smeltGold = key(smelting, "minecraft:gold_ingot_from_smelting");
    private static final StackKey goldIngot = OfflineContentTypes.item("minecraft:gold_ingot");
    private static final StackKey goldOre = OfflineContentTypes.item("minecraft:gold_ore");

    private static CompiledRecipe recipeOf(
        int id,
        CompiledRecipeKey rKey,
        StackKey in,
        StackKey out,
        MachineEntry machine
    ) {
        return new CompiledRecipe(
            id,
            rKey,
            RecipeRole.standardProduction,
            List.of(input(0, 1L, in)),
            List.of(),
            List.of(new OutputSlot(out, 1L)),
            new MachineRequirement(Optional.empty(), List.of(machine), false),
            Map.of()
        );
    }

    @Test
    void inlineAlternativesDrawerExpandsHeightAndListsAlternativeProducers() {
        CompiledRecipe rSmelt = recipeOf(0, smeltIron, ironOre, ironIngot, furnace);
        CompiledRecipe rBlast = recipeOf(1, blastIron, ironOre, ironIngot, press);
        CompiledRecipeGraph graph = CoPilotTestFixtures.graph(List.of(rSmelt, rBlast));

        DecisionPrompt raw = prompt(
            "prompt:unverified:" + smeltIron.shortString(),
            DecisionPromptKind.suspiciousJeiVerify,
            0.7,
            option("ban_recipe", cost(0, 0, 0, 0, 0), List.of(new RecipeRule("r1", GuidanceScope.session, RuleStrength.hardBan, smeltIron))),
            option("accept_recipe", cost(0, 0, 0, 0, 0), List.of())
        );
        ResolvedPrompt resolvedPrompt = resolved(raw, null, null, null, smeltIron, smelting, Set.of("s1"));
        CoPilotTestFixtures.FakeHost host = new CoPilotTestFixtures.FakeHost(CoPilotTestFixtures.snapshot(null));
        PromptCardWidget card = new PromptCardWidget(host, resolvedPrompt, false, false).graph(graph);

        int closedH = card.preferredHeight();
        assertFalse(card.alternativesDrawerOpen());
        assertEquals(1, card.alternativeRecipes().size());
        assertEquals(blastIron, card.alternativeRecipes().get(0).key());

        card.toggleAlternativesDrawer();
        assertTrue(card.alternativesDrawerOpen());
        assertTrue(card.preferredHeight() > closedH);
        assertNotNull(card.richTooltipAt(12, 12));
    }

    @Test
    void machineClusterGridTogglesIndividualMachines() {
        List<GuidanceRule> ownRules = List.of(
            new MachineRule("fac:crusher", GuidanceScope.worldSave, RuleStrength.hardPin, crusher, false),
            new MachineRule("fac:press", GuidanceScope.worldSave, RuleStrength.hardPin, press, false)
        );
        List<GuidanceRule> banRules = List.of(
            new MachineRule("ban:crusher", GuidanceScope.worldSave, RuleStrength.hardBan, crusher, false),
            new MachineRule("ban:press", GuidanceScope.worldSave, RuleStrength.hardBan, press, false)
        );
        DecisionPrompt raw = prompt(
            "cluster_fac:create",
            DecisionPromptKind.machineAvailability,
            0.9,
            option("confirm_cluster", cost(0, 0, 0, 0, 0), ownRules),
            option("ban_cluster", cost(0, 0, 0, 0, 0), banRules)
        );
        ResolvedPrompt resolvedPrompt = resolved(raw, null, null, null, null, null, Set.of("s1"));
        CoPilotTestFixtures.FakeHost host = new CoPilotTestFixtures.FakeHost(CoPilotTestFixtures.snapshot(null));
        PromptCardWidget card = new PromptCardWidget(host, resolvedPrompt, false, true);

        assertEquals(Set.of(crusherItem, pressItem), card.selectedClusterMachines());
        card.toggleClusterMachine(crusherItem);
        assertEquals(Set.of(pressItem), card.selectedClusterMachines());
        card.toggleClusterMachine(crusherItem);
        assertEquals(Set.of(crusherItem, pressItem), card.selectedClusterMachines());
    }

    @Test
    void similarRecipeBlockerFiltersSelectsAndDispatchesRules() {
        CompiledRecipe rIron = recipeOf(0, smeltIron, ironOre, ironIngot, furnace);
        CompiledRecipe rGold = recipeOf(1, smeltGold, goldOre, goldIngot, furnace);
        CompiledRecipe rBlast = recipeOf(2, blastIron, ironOre, ironIngot, press);
        CompiledRecipeGraph graph = CoPilotTestFixtures.graph(List.of(rIron, rGold, rBlast));

        assertEquals(2, graph.recipesInSystem(smelting).size());

        StubShellContext shell = new StubShellContext(graph);
        SimilarRecipeBlockPopoverWidget popover = new SimilarRecipeBlockPopoverWidget(shell);
        assertFalse(popover.isOpen());

        popover.open(smelting, smeltIron, true);
        assertTrue(popover.isOpen());
        assertEquals(Set.of(smeltIron), popover.selectedKeys());
        assertEquals(2, popover.filteredRecipes().size());

        popover.setFilterQuery("gold");
        assertEquals(1, popover.filteredRecipes().size());
        assertEquals(smeltGold, popover.filteredRecipes().get(0).key());

        popover.setFilterQuery("");
        popover.selectAllFiltered();
        assertEquals(Set.of(smeltIron, smeltGold), popover.selectedKeys());

        popover.clearSelection();
        assertTrue(popover.selectedKeys().isEmpty());
        assertFalse(popover.commitBlockSelected());

        popover.toggleSelection(smeltGold);
        assertTrue(popover.commitBlockSelected());
        assertFalse(popover.isOpen());

        popover.open(smelting, smeltIron, true);
        assertTrue(popover.commitBlockCategory());
        assertFalse(popover.isOpen());
    }

    @Test
    void openSimilarRecipeBlockerDelegatesToHost() {
        CoPilotTestFixtures.FakeHost host = new CoPilotTestFixtures.FakeHost(CoPilotTestFixtures.snapshot(null));
        DecisionPrompt raw = prompt(
            "prompt:unverified:" + smeltIron.shortString(),
            DecisionPromptKind.suspiciousJeiVerify,
            0.8,
            option("ban_recipe", cost(0, 0, 0, 0, 0), List.of(new RecipeRule("r1", GuidanceScope.session, RuleStrength.hardBan, smeltIron))),
            option("accept_recipe", cost(0, 0, 0, 0, 0), List.of())
        );
        ResolvedPrompt resolvedPrompt = resolved(raw, null, null, null, smeltIron, smelting, Set.of("s1"));
        PromptCardWidget card = new PromptCardWidget(host, resolvedPrompt, false, true);

        card.openSimilarRecipeBlocker();
        assertEquals(List.of(smelting), host.openedSimilarSystems);
    }

    @Test
    void oreUiPrimaryAndSemanticButtonsProvideDistinctHoverAndPressedTextures() {
        assertTrue(!OreUiTextures.Dark.ctaPrimary.equals(OreUiTextures.Dark.ctaPrimaryHover));
        assertTrue(!OreUiTextures.Dark.ctaPrimary.equals(OreUiTextures.Dark.ctaPrimaryDown));
        assertTrue(!OreUiTextures.Dark.ctaPrimaryHover.equals(OreUiTextures.Dark.ctaPrimaryDown));
        assertTrue(!OreUiTextures.Dark.ctaDanger.equals(OreUiTextures.Dark.ctaDangerHover));
        assertTrue(!OreUiTextures.Dark.ctaDanger.equals(OreUiTextures.Dark.ctaDangerDown));
        assertTrue(!OreUiTextures.Dark.ctaWarning.equals(OreUiTextures.Dark.ctaWarningHover));
        assertTrue(!OreUiTextures.Dark.ctaAccent.equals(OreUiTextures.Dark.ctaAccentHover));
        assertTrue(!OreUiTextures.Light.ctaPrimary.equals(OreUiTextures.Light.ctaPrimaryHover));
        assertTrue(!OreUiTextures.Light.ctaPrimary.equals(OreUiTextures.Light.ctaPrimaryDown));
        for (DecisionIcons.ButtonTone tone : DecisionIcons.ButtonTone.values()) {
            assertTrue(tone.toOreTone() != null);
        }
    }

    @Test
    void projectionCardHasSpaciousTraysAndNonClippingStripSpan() {
        assertTrue(InspectorProjectionCard.trayHeight >= 34);
        int span = InspectorProjectionCard.measureStripSpan(4, 2, 14);
        int expectedMin = 4 * (InspectorProjectionCard.slotSize + InspectorProjectionCard.slotGap)
                + 2
                + 14
                + 2
                + 2 * (InspectorProjectionCard.slotSize + InspectorProjectionCard.slotGap)
                - InspectorProjectionCard.slotGap;
        assertTrue(span >= expectedMin);
        assertEquals(0, InspectorProjectionCard.measureStripSpan(0, 0, 14));
    }

    private static final class StubShellContext implements WorkbenchShellContext {
        private final CompiledRecipeGraph graph;

        StubShellContext(CompiledRecipeGraph graph) {
            this.graph = graph;
        }

        @Override
        public SessionTabManager tabManager() {
            throw new UnsupportedOperationException();
        }

        @Override
        public @Nullable PlannerWorkbenchController activeController() {
            return null;
        }

        @Override
        public WorkbenchUiSnapshot activeSnapshot() {
            return CoPilotTestFixtures.snapshot(null);
        }

        @Override
        public CompiledRecipeGraph activeGraph() {
            return graph;
        }

        @Override
        public WorkbenchBreakpoint breakpoint() {
            return WorkbenchBreakpoint.wide;
        }

        @Override
        public WorkbenchThemeMode theme() {
            return WorkbenchThemeMode.obsidianBlueprint;
        }

        @Override
        public void setTheme(WorkbenchThemeMode theme) {}

        @Override
        public CirrusPalette palette() {
            return CirrusPalette.obsidianBlueprint;
        }

        @Override
        public WorkbenchMode mode() {
            return WorkbenchMode.planner;
        }

        @Override
        public void setMode(WorkbenchMode mode) {}

        @Override
        public boolean zenMode() {
            return false;
        }

        @Override
        public void setZenMode(boolean zen) {}

        @Override
        public float leftDockWidth() {
            return 220f;
        }

        @Override
        public void setLeftDockWidth(float width) {}

        @Override
        public float rightDockWidth() {
            return 280f;
        }

        @Override
        public void setRightDockWidth(float width) {}

        @Override
        public float shellWidth() {
            return 1000f;
        }

        @Override
        public float shellHeight() {
            return 600f;
        }

        @Override
        public float leftRailWidth() {
            return 40f;
        }

        @Override
        public float topChromeHeight() {
            return 58f;
        }

        @Override
        public void toast(LangEntry message) {}

        @Override
        public void toast(Component message) {}

        @Override
        public void openCommandPalette() {}

        @Override
        public void closeCommandPalette() {}

        @Override
        public boolean commandPaletteOpen() {
            return false;
        }

        @Override
        public void requestReplan() {}

        @Override
        public void setTargets(List<TargetDemand> targets, @Nullable RecipeEntry<?> primaryRecipe) {}

        @Override
        public void openTab(List<TargetDemand> targets, @Nullable RecipeEntry<?> primaryRecipe) {}

        @Override
        public void closeActiveTab() {}

        @Override
        public void sendActivePlanToExecution() {}

        @Override
        public void addListener(Runnable listener) {}

        @Override
        public void removeListener(Runnable listener) {}

        @Override
        public void shutdown() {}
    }
}
