package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AdaptiveStepCardLayoutTest {

    @Test
    void craftCardsAdaptWidthAndHeightToActualLayersWithoutWastingSpace() {
        StackKey a = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey b = OfflineContentTypes.item("minecraft:stick");
        StackKey c = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey d = OfflineContentTypes.item("minecraft:gold_ingot");
        StackKey e = OfflineContentTypes.item("minecraft:diamond");
        StackKey outMain = OfflineContentTypes.item("minecraft:netherite_ingot");
        StackKey outByp = OfflineContentTypes.item("minecraft:ash");
        MachineRequirement noMachine = new MachineRequirement(Optional.empty(), List.of(), false);

        CompiledRecipeKey simpleKey = SpatialDagFixtures.key("minecraft:crafting", "simple_stick");
        CompiledRecipe simpleRecipe = new CompiledRecipe(
            0,
            simpleKey,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 2L, Optional.empty(), List.of(a), SlotMatchMode.identity)),
            List.of(),
            List.of(new OutputSlot(b, 4L)),
            noMachine,
            Map.of()
        );

        CompiledRecipeKey richKey = SpatialDagFixtures.key("gtceu:electric_blast_furnace", "rich_alloy");
        CompiledRecipe richRecipe = new CompiledRecipe(
            1,
            richKey,
            RecipeRole.standardProduction,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(a), SlotMatchMode.identity),
                new InputSlot(1, 2L, Optional.empty(), List.of(c), SlotMatchMode.identity),
                new InputSlot(2, 2L, Optional.empty(), List.of(d), SlotMatchMode.identity),
                new InputSlot(3, 1L, Optional.empty(), List.of(e), SlotMatchMode.identity)
            ),
            List.of(),
            List.of(new OutputSlot(outMain, 1L), new OutputSlot(outByp, 2L)),
            noMachine,
            Map.of(Namespace.parse("cirrus:energy_fe"), 48000.0),
            RecipeAdvisory.none,
            Set.of(Namespace.parse("gtceu:ev_tier"), Namespace.parse("gtceu:cleanroom")),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty()
        );

        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(simpleRecipe, richRecipe);

        CraftStep simpleStep = new CraftStep(
            "simple",
            List.of(),
            simpleKey,
            1L,
            Optional.empty(),
            false,
            Map.of(0, new SlotBinding(a, List.of())),
            Map.of(),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );
        CraftStep richStep = new CraftStep(
            "rich",
            List.of(),
            richKey,
            2L,
            Optional.empty(),
            false,
            Map.of(
                0,
                new SlotBinding(a, List.of()),
                1,
                new SlotBinding(c, List.of()),
                2,
                new SlotBinding(d, List.of()),
                3,
                new SlotBinding(e, List.of())
            ),
            Map.of(),
            new CostVector(2.0, 18.0, 0.0, 0.0, 0.0)
        );

        ProductionPlan plan = SpatialDagFixtures.plan("adaptive-cards", List.of(simpleStep, richStep), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            Set.of()
        );

        DagNodeBox simpleBox = layout.nodes().stream().filter(n -> "simple".equals(n.stepId())).findFirst().orElseThrow();
        DagNodeBox richBox = layout.nodes().stream().filter(n -> "rich".equals(n.stepId())).findFirst().orElseThrow();

        assertTrue(simpleBox.width() < richBox.width(), "multi-slot craft card should adapt wider than 1->1 card");
        assertTrue(
            simpleBox.height() < richBox.height(),
            "3-layer craft card with values & tags should expand taller than instant 1->1 card"
        );
        assertTrue(simpleBox.height() <= 54.0f, "instant 1->1 craft card should collapse empty Layer 2 & Layer 3");

        StepNodeCardRenderer.StepVisuals richVis = StepNodeCardRenderer.resolve(richStep, graph, outMain, false);
        assertEquals(2, richVis.outputAmounts().size(), "all multi-outputs should be preserved without +1 hiding");
        assertTrue(
            richVis.projectionContexts().isEmpty(),
            "systemTags/canonicalTags must NOT pollute Layer 3 projection context strip"
        );
        assertEquals(2, richVis.recipeValues().size(), "normalized time + energy_fe should both appear in ValueType strip");
        assertEquals(
            "calculator_cirrus:time",
            richVis.recipeValues().get(0).typeId().toString(),
            "time ValueType must ALWAYS be sorted first"
        );
    }

    @Test
    void craftCardPreservesMultiCandidateAndDurabilityCatalystPresentationsInDag() {
        StackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey copper = OfflineContentTypes.item("minecraft:copper_ingot");
        StackKey hammer = OfflineContentTypes.item("minecraft:iron_pickaxe");
        StackKey plate = OfflineContentTypes.item("minecraft:iron_nugget");

        CompiledRecipeKey key = SpatialDagFixtures.key("test:crafting", "plate_with_hammer");
        CompiledRecipe recipe = new CompiledRecipe(
            0,
            key,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(iron, copper), SlotMatchMode.identity)),
            List.of(new CatalystSlot(0, List.of(hammer), 4, 250)),
            List.of(new OutputSlot(plate, 1L)),
            new MachineRequirement(Optional.empty(), List.of(), false),
            Map.of()
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(recipe);
        CraftStep step = new CraftStep(
            "step_0",
            List.of(),
            key,
            2L,
            Optional.empty(),
            false,
            Map.of(0, new SlotBinding(iron, List.of())),
            Map.of(0, hammer),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );

        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(step, graph, plate, false);
        assertEquals(2, visuals.inputAmounts().size(), "DAG card should include both multi-candidate input and durability catalyst");

        StepNodeCardRenderer.InputAmount multiInput = visuals.inputAmounts().get(0);
        assertNotNull(multiInput.sourceContent(), "multi-candidate DAG slot should carry StackListContent");
        PresentationContext inCtx = PresentationContext.of(DisplaySurface.dagCard, PresentationSide.input, false, 2L, 1.0d);
        ContentPresentation multiPres = ContentPresentationRenderer
                .resolveForResource(multiInput.resource(), null, multiInput.sourceContent(), inCtx)
                .presentation();
        assertTrue(multiPres.hasOverlays());

        StepNodeCardRenderer.InputAmount durCatalyst = visuals.inputAmounts().get(1);
        assertTrue(durCatalyst.catalyst());
        assertTrue(durCatalyst.sourceContent() instanceof DurabilityContent);
        PresentationContext catCtx = PresentationContext.of(DisplaySurface.dagCard, PresentationSide.input, true, 1L, 1.0d);
        ContentPresentation durPres = ContentPresentationRenderer
                .resolveForResource(durCatalyst.resource(), null, durCatalyst.sourceContent(), catCtx)
                .presentation();
        assertTrue(durPres.hasOverlays());
        assertTrue(durPres.managesAmountOverlay());
    }

    @Test
    void craftCardMachineDisplayDefaultsToFirstCompatibleAndSupportsSwitching() {
        StackKey planks = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        MachineEntry table = OfflineContentTypes.machine("minecraft:crafting_table");
        MachineEntry crafter = OfflineContentTypes.machine("minecraft:crafter");
        MachineRequirement req = new MachineRequirement(Optional.empty(), List.of(table, crafter), true);

        CompiledRecipeKey stickKey = SpatialDagFixtures.key("minecraft:crafting", "stick_multi_station");
        CompiledRecipe stickRec = new CompiledRecipe(
            0, stickKey, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 2L, Optional.empty(), List.of(planks), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(stick, 4L)), req, Map.of()
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(stickRec);
        CraftStep step = new CraftStep(
            "s1", List.of(), stickKey, 1L, Optional.empty(), false,
            Map.of(0, new SlotBinding(planks, List.of())), Map.of(),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("multi-machine-card", List.of(step), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of()
        );
        DagNodeBox box = layout.nodes().get(0);

        StepNodeCardRenderer.StepVisuals vis = StepNodeCardRenderer.resolve(step, graph, stick, false);
        assertEquals(table, vis.machine(), "default machine display must be crafting_table (index 0)");
        assertEquals(List.of(table, crafter), vis.compatibleMachines());
        assertEquals(0, vis.activeMachineIndex());

        StepNodeCardRenderer.StepVisuals switched = vis.withActiveMachine(crafter);
        assertEquals(crafter, switched.machine());
        assertEquals(1, switched.activeMachineIndex());

        StepNodeCardRenderer.MachineDisplayRegions regions = StepNodeCardRenderer.machineDisplayRegions(box, vis, null, null);
        assertEquals(0f, regions.headerMachineBox().width(), "top-right header must NOT expose a machine switcher hotspot");
        assertTrue(regions.centerMachineBox().width() > 0f && regions.centerMachineBox().height() > 0f);
        assertTrue(regions.contains(regions.centerMachineBox().centerX(), regions.centerMachineBox().centerY()));

        OreUiRichTooltip tip = DagRichTooltips.machineSelector(box, vis, null, CirrusPalette.obsidianBlueprint, m -> {});
        assertNotNull(tip.title());
        assertNotNull(tip.subtitle());
        assertNotNull(tip.badge());

        // Granular sub-region hit-testing: center machine, flow arrow, input/output slots, and Layer 2 value pills.
        StepNodeCardRenderer.CardSubRegion machineHit = StepNodeCardRenderer.hitTestSubRegion(
            box,
            vis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            regions.centerMachineBox().centerX(),
            regions.centerMachineBox().centerY()
        );
        assertTrue(machineHit instanceof StepNodeCardRenderer.CardSubRegion.MachineAnchor);

        StepNodeCardRenderer.CardSubRegion headerHit = StepNodeCardRenderer.hitTestSubRegion(
            box,
            vis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            box.maxX() - 10f,
            box.y() + 6f
        );
        assertEquals(null, headerHit, "header must stay neutral and fall back to whole-card tooltip");

        StepNodeCardRenderer.CardScrollRegions scrollRegions = StepNodeCardRenderer.scrollRegions(box, vis, null);
        StepNodeCardRenderer.CardSubRegion flowHit = StepNodeCardRenderer.hitTestSubRegion(
            box,
            vis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            (scrollRegions.inputBox().maxX() + scrollRegions.outputBox().x()) * 0.5f,
            scrollRegions.inputBox().centerY()
        );
        assertTrue(flowHit instanceof StepNodeCardRenderer.CardSubRegion.FlowBridge);
        OreUiRichTooltip flowTip = DagRichTooltips.cardFlowTooltip(box, vis, null, CirrusPalette.obsidianBlueprint, 1, 1);
        assertNotNull(flowTip.title());
        assertTrue(!flowTip.blocks().isEmpty());

        StepNodeCardRenderer.CardSubRegion inSlotHit = StepNodeCardRenderer.hitTestSubRegion(
            box,
            vis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            scrollRegions.inputBox().centerX(),
            scrollRegions.inputBox().centerY()
        );
        assertTrue(inSlotHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        StepNodeCardRenderer.CardSubRegion.ResourceSlot inSlot = (StepNodeCardRenderer.CardSubRegion.ResourceSlot) Objects.requireNonNull(
            inSlotHit
        );
        assertEquals(StepNodeCardRenderer.SlotRole.input, inSlot.role());
        OreUiRichTooltip slotTip = DagRichTooltips.cardSlotTooltip(box, vis, inSlot, null, CirrusPalette.obsidianBlueprint);
        assertNotNull(slotTip.title());
        assertTrue(!slotTip.blocks().isEmpty());
    }

    @Test
    void sameSystemStepsShareOneDefaultMachineWhileConstrainedOrOverriddenStepsSpecialize() {
        StackKey ore = OfflineContentTypes.item("minecraft:iron_ore");
        StackKey dust = OfflineContentTypes.item("mekanism:iron_dust");
        StackKey crystal = OfflineContentTypes.item("mekanism:iron_crystal");
        StackKey alloy = OfflineContentTypes.item("mekanism:enriched_alloy");

        MachineEntry basicCrusher = OfflineContentTypes.machine("mekanism:crusher");
        MachineEntry advancedCrusher = OfflineContentTypes.machine("mekanism:advanced_crushing_factory");
        MachineEntry eliteCrusher = OfflineContentTypes.machine("mekanism:elite_crushing_factory");
        Namespace sysId = Namespace.of("mekanism", "crushing");

        MachineRequirement commonReq = new MachineRequirement(
            Optional.empty(),
            List.of(basicCrusher, advancedCrusher, eliteCrusher),
            false
        );
        // Constrained / projection-narrowed recipe requiring elite tier only
        MachineRequirement constrainedReq = new MachineRequirement(
            Optional.empty(),
            List.of(eliteCrusher),
            false
        );

        CompiledRecipeKey k1 = SpatialDagFixtures.key("mekanism:crushing", "r1");
        CompiledRecipeKey k2 = SpatialDagFixtures.key("mekanism:crushing", "r2");
        CompiledRecipeKey k3 = SpatialDagFixtures.key("mekanism:crushing", "r3_constrained");

        CompiledRecipe r1 = new CompiledRecipe(
            0, k1, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(ore), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(dust, 2L)), commonReq, Map.of()
        );
        CompiledRecipe r2 = new CompiledRecipe(
            1, k2, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(dust), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(crystal, 1L)), commonReq, Map.of()
        );
        CompiledRecipe r3 = new CompiledRecipe(
            2, k3, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(crystal), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(alloy, 1L)), constrainedReq, Map.of()
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(r1, r2, r3);

        // Even if s1 has chosenMachine=basicCrusher and s2 has empty chosenMachine, both normal steps share 1 system default.
        CraftStep s1 = new CraftStep(
            "s1", List.of(), k1, 1L, Optional.of(basicCrusher), false,
            Map.of(0, new SlotBinding(ore, List.of())), Map.of(),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );
        CraftStep s2 = new CraftStep(
            "s2", List.of("s1"), k2, 1L, Optional.empty(), false,
            Map.of(0, new SlotBinding(dust, List.of())), Map.of(),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );
        CraftStep s3 = new CraftStep(
            "s3", List.of("s2"), k3, 1L, Optional.of(eliteCrusher), false,
            Map.of(0, new SlotBinding(crystal, List.of())), Map.of(),
            new CostVector(0.0, 0.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("system-default-machines", List.of(s1, s2, s3), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of()
        );

        // Default: system default is basicCrusher; s1 & s2 share it, s3 is constrained so it stays eliteCrusher & specialized.
        Map<Namespace, MachineEntry> defaults = StepNodeCardRenderer.resolveSystemDefaultMachines(
            layout, graph, List.of(), Map.of()
        );
        assertEquals(basicCrusher, defaults.get(sysId));

        StepNodeCardRenderer.StepVisuals v1 = StepNodeCardRenderer.resolve(s1, graph, dust, false, defaults.get(sysId), null);
        StepNodeCardRenderer.StepVisuals v2 = StepNodeCardRenderer.resolve(s2, graph, crystal, false, defaults.get(sysId), null);
        StepNodeCardRenderer.StepVisuals v3 = StepNodeCardRenderer.resolve(s3, graph, alloy, false, defaults.get(sysId), null);
        assertEquals(basicCrusher, v1.machine());
        assertEquals(basicCrusher, v2.machine());
        assertFalse(v1.machineSpecialized());
        assertFalse(v2.machineSpecialized());
        assertEquals(eliteCrusher, v3.machine());
        assertTrue(v3.machineSpecialized(), "constrained recipe excluding system default must be marked specialized");

        // System-level override switches all normal steps in the same system together, while step override stays isolated.
        Map<Namespace, MachineEntry> overriddenDefaults = StepNodeCardRenderer.resolveSystemDefaultMachines(
            layout, graph, List.of(), Map.of(sysId, advancedCrusher)
        );
        assertEquals(advancedCrusher, overriddenDefaults.get(sysId));

        StepNodeCardRenderer.StepVisuals v1Sys = StepNodeCardRenderer.resolve(
            s1, graph, dust, false, overriddenDefaults.get(sysId), null
        );
        StepNodeCardRenderer.StepVisuals v2StepSpecial = StepNodeCardRenderer.resolve(
            s2, graph, crystal, false, overriddenDefaults.get(sysId), eliteCrusher
        );
        StepNodeCardRenderer.StepVisuals v3Constrained = StepNodeCardRenderer.resolve(
            s3, graph, alloy, false, overriddenDefaults.get(sysId), null
        );
        assertEquals(advancedCrusher, v1Sys.machine());
        assertFalse(v1Sys.machineSpecialized());
        assertEquals(eliteCrusher, v2StepSpecial.machine());
        assertTrue(v2StepSpecial.machineSpecialized(), "explicit step override differing from system default is specialized");
        assertEquals(eliteCrusher, v3Constrained.machine());
        assertTrue(v3Constrained.machineSpecialized());
    }
}
