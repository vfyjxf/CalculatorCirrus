package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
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
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ResourceEquivalence;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.ui.card.CardLodTier;
import dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.content.ui.tooltip.FluidRequirementTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.MeterProgressTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.RuleHeaderTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.ScrollableCandidateGridTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.ScrollableConstraintListTooltipComponent;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        assertTrue(
            headerHit instanceof StepNodeCardRenderer.CardSubRegion.CardHeader,
            "header must explicitly hit-test as CardHeader rather than sharing null with empty card background"
        );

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

    @Test
    void polymorphicCraftAndAcquireCardsHaveExactHitRegionsAndInteractiveCandidateTooltips() {
        StackKey oakLog = OfflineContentTypes.item("minecraft:oak_log");
        StackKey birchLog = OfflineContentTypes.item("minecraft:birch_log");
        StackKey spruceLog = OfflineContentTypes.item("minecraft:spruce_log");
        StackKey oakPlanks = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey birchPlanks = OfflineContentTypes.item("minecraft:birch_planks");
        StackKey sprucePlanks = OfflineContentTypes.item("minecraft:spruce_planks");

        List<StackKey> logMembers = List.of(oakLog, birchLog, spruceLog);
        List<StackKey> plankMembers = List.of(oakPlanks, birchPlanks, sprucePlanks);
        TagKey<?> logsTag = TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:logs"));
        TagKey<?> planksTag = TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:planks"));

        ResourceEquivalence logEq = new ResourceEquivalence(logMembers, Optional.of(logsTag), 3, 4, false);
        ResourceEquivalence plankEq = new ResourceEquivalence(plankMembers, Optional.of(planksTag), 3, 4, false);

        MachineEntry table = OfflineContentTypes.machine("minecraft:crafting_table");
        MachineEntry crafter = OfflineContentTypes.machine("minecraft:crafter");
        CompiledRecipeKey plankKey = SpatialDagFixtures.key("minecraft:crafting", "oak_planks");
        CompiledRecipe plankRec = new CompiledRecipe(
            0,
            plankKey,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.of(logsTag), List.of(oakLog, birchLog, spruceLog, OfflineContentTypes.item("minecraft:jungle_log")), SlotMatchMode.identity)),
            List.of(),
            List.of(new OutputSlot(oakPlanks, 4L)),
            new MachineRequirement(Optional.empty(), List.of(table, crafter), false),
            Map.of()
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(plankRec);

        AcquireStep acqStep = new AcquireStep(
            "acq_logs",
            List.of(),
            oakLog,
            5L,
            AcquisitionKind.manualGather,
            new CostVector(0.0, 0.5, 0.0, 0.0, 0.0),
            "",
            0.0,
            Optional.of(logEq)
        );
        CraftStep craftStep = new CraftStep(
            "craft_planks",
            List.of("acq_logs"),
            plankKey,
            2L,
            Optional.of(table),
            false,
            Map.of(0, new SlotBinding(oakLog, logMembers)),
            Map.of(),
            new CostVector(0.0, 1.0, 0.0, 0.0, 0.0),
            Optional.of(plankEq)
        );

        ProductionPlan plan = SpatialDagFixtures.plan("poly-ui-hit-test", List.of(acqStep, craftStep), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of()
        );
        DagNodeBox acqBox = layout.nodes().stream().filter(n -> "acq_logs".equals(n.stepId())).findFirst().orElseThrow();
        DagNodeBox craftBox = layout.nodes().stream().filter(n -> "craft_planks".equals(n.stepId())).findFirst().orElseThrow();

        // ===== 1. CraftStep hit-testing & interactive tooltips =====
        StepNodeCardRenderer.StepVisuals craftVis = StepNodeCardRenderer.resolve(craftStep, graph, oakPlanks, false);
        StepCardContext cardCtx = StepNodeCardRenderer.buildCardContext(
            craftStep, craftVis, null, CardLodTier.standard, CardSurfaceMode.dagCardRail, true
        );
        SwissBentoCardGeometry.CraftLayout lay = SwissBentoCardGeometry.computeCraftLayout(
            Math.round(craftBox.x()),
            Math.round(craftBox.y()),
            Math.round(craftBox.width()),
            Math.round(craftBox.height()),
            cardCtx,
            StepCardRegistry.instance().compose(cardCtx),
            null
        );

        // Blank right side of ValueType band (right of the [1s] pill) MUST return null (never fall back to step tooltip!)
        assertTrue(lay.hasValues());
        StepNodeCardRenderer.CardSubRegion valuePillHit = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.valueBandRect().x() + 14.0f,
            lay.valueBandRect().y() + 8.0f
        );
        assertTrue(valuePillHit instanceof StepNodeCardRenderer.CardSubRegion.ValuePill, "exact [1s] pill must hit ValuePill");

        StepNodeCardRenderer.CardSubRegion valueBandBlankRight = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.valueBandRect().maxX() - 10.0f,
            lay.valueBandRect().centerY()
        );
        assertNull(valueBandBlankRight, "empty space right of [1s] in value band must return null, not whole-step tooltip");

        StepNodeCardRenderer.CardSubRegion valueBandTopEdge = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.valueBandRect().x() + 14.0f,
            lay.valueBandRect().y() + 0.5f
        );
        assertNull(valueBandTopEdge, "padding above the [1s] pill must NOT trigger ValuePill");

        // Single-slot wells: exact slot center hits ResourceSlot with interactive candidate grid; blank corner returns null!
        DagHitTester.RectF inSlotRect = StepNodeCardRenderer.singleBentoSlotRect(lay.inputWellRect());
        StepNodeCardRenderer.CardSubRegion inSlotHit = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            inSlotRect.centerX(),
            inSlotRect.centerY()
        );
        assertTrue(inSlotHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        OreUiRichTooltip inSlotTip = DagRichTooltips.cardSlotTooltip(
            craftBox,
            craftVis,
            (StepNodeCardRenderer.CardSubRegion.ResourceSlot) Objects.requireNonNull(inSlotHit),
            null,
            CirrusPalette.obsidianBlueprint
        );
        assertTrue(inSlotTip.hasInteractiveGrid(), "polymorphic CraftStep input slot tooltip must have Shift-pinnable ItemGrid");
        assertEquals(3, Objects.requireNonNull(inSlotTip.interactiveGrid()).items().size());
        assertNotNull(
            Objects.requireNonNull(Objects.requireNonNull(inSlotTip.interactiveGrid()).interaction())
                    .tooltipForItem(0, Objects.requireNonNull(inSlotTip.interactiveGrid()).items().get(0))
        );

        assertTrue(lay.inputWellRect().x() + 1.0f < inSlotRect.x(), "symmetricPair well must have horizontal margin around single slot");
        StepNodeCardRenderer.CardSubRegion wellBlankHit = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.inputWellRect().x() + 1.0f,
            lay.inputWellRect().centerY()
        );
        assertNull(wellBlankHit, "empty space outside centered single slot inside well must return null");

        DagHitTester.RectF outSlotRect = StepNodeCardRenderer.singleBentoSlotRect(lay.outputWellRect());
        StepNodeCardRenderer.CardSubRegion outSlotHit = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            outSlotRect.centerX(),
            outSlotRect.centerY()
        );
        assertTrue(outSlotHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        OreUiRichTooltip outSlotTip = DagRichTooltips.cardSlotTooltip(
            craftBox,
            craftVis,
            (StepNodeCardRenderer.CardSubRegion.ResourceSlot) Objects.requireNonNull(outSlotHit),
            null,
            CirrusPalette.obsidianBlueprint
        );
        assertTrue(outSlotTip.hasInteractiveGrid(), "polymorphic CraftStep output slot tooltip must have Shift-pinnable ItemGrid");
        assertEquals(3, Objects.requireNonNull(outSlotTip.interactiveGrid()).items().size());

        // CraftStep header (both left and right) stays clean without a Family pill and hits CardHeader.
        StepNodeCardRenderer.CardSubRegion craftHeaderLeft = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.headerRect().x() + 10.0f,
            lay.headerRect().centerY()
        );
        assertTrue(craftHeaderLeft instanceof StepNodeCardRenderer.CardSubRegion.CardHeader);
        StepNodeCardRenderer.CardSubRegion craftHeaderRight = StepNodeCardRenderer.hitTestSubRegion(
            craftBox,
            craftVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            lay.headerRect().maxX() - 10.0f,
            lay.headerRect().centerY()
        );
        assertTrue(craftHeaderRight instanceof StepNodeCardRenderer.CardSubRegion.CardHeader);

        // Selected CraftStep in Dark mode uses inset=2 so header/spine/valueBand never overlap the 2px selected border.
        SwissBentoCardGeometry.CraftLayout selectedLay = SwissBentoCardGeometry.computeCraftLayout(
            Math.round(craftBox.x()),
            Math.round(craftBox.y()),
            Math.round(craftBox.width()),
            Math.round(craftBox.height()),
            cardCtx,
            StepCardRegistry.instance().compose(cardCtx),
            null,
            2
        );
        assertEquals(Math.round(craftBox.x()) + 2.0f, selectedLay.spineRect().x());
        assertEquals(Math.round(craftBox.x()) + Math.round(craftBox.width()) - 2.0f, selectedLay.headerRect().maxX());
        assertEquals(Math.round(craftBox.x()) + Math.round(craftBox.width()) - 2.0f, selectedLay.valueBandRect().maxX());

        // DagRenderBatch.clear() must refresh the underlying ContentRenderBatch clock so tag/list slots cycle.
        DagRenderBatch renderBatch = new DagRenderBatch();
        renderBatch.innerBatch().withClock(1000L);
        renderBatch.clear();
        assertTrue(renderBatch.innerBatch().nowMillis() > 1000L, "DagRenderBatch.clear() must refresh nowMillis for slot cycling");

        // ===== 2. AcquireStep hit-testing & interactive tooltips =====
        StepNodeCardRenderer.StepVisuals acqVis = StepNodeCardRenderer.resolve(acqStep, graph, oakLog, false);
        StepNodeCardRenderer.CardSubRegion acqHeaderHit = StepNodeCardRenderer.hitTestSubRegion(
            acqBox,
            acqVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            acqBox.x() + 20.0f,
            acqBox.y() + 6.0f
        );
        assertTrue(acqHeaderHit instanceof StepNodeCardRenderer.CardSubRegion.CardHeader);
        OreUiRichTooltip acqStepTip = DagRichTooltips.stepNode(
            acqBox,
            acqVis,
            null,
            CirrusPalette.obsidianBlueprint,
            false,
            false,
            0,
            1
        );
        assertTrue(acqStepTip.hasInteractiveGrid(), "generalized AcquireStep header tooltip must have Shift-pinnable ItemGrid");
        assertEquals(3, Objects.requireNonNull(acqStepTip.interactiveGrid()).items().size());

        // Left resource slot on AcquireStep must also yield interactive candidate tooltip!
        int acqBodyTop = Math.round(acqBox.y()) + 1 + 14 + 2;
        int acqBodyH = Math.max(16, Math.round(acqBox.y()) + Math.round(acqBox.height()) - 3 - acqBodyTop);
        int acqSlotX = Math.round(acqBox.x()) + 7;
        int acqSlotY = acqBodyTop + Math.max(2, (acqBodyH - 18) / 2);
        StepNodeCardRenderer.CardSubRegion acqSlotHit = StepNodeCardRenderer.hitTestSubRegion(
            acqBox,
            acqVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            acqSlotX + 9.0f,
            acqSlotY + 9.0f
        );
        assertTrue(acqSlotHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        OreUiRichTooltip acqSlotTip = DagRichTooltips.cardSlotTooltip(
            acqBox,
            acqVis,
            (StepNodeCardRenderer.CardSubRegion.ResourceSlot) Objects.requireNonNull(acqSlotHit),
            null,
            CirrusPalette.obsidianBlueprint
        );
        assertTrue(acqSlotTip.hasInteractiveGrid(), "generalized AcquireStep slot tooltip must have Shift-pinnable ItemGrid");

        // AcquireStep time hit-test must match exact rendered width (~24px for "0.5s"), NOT old hardcoded 44px!
        int acqRow2Y = acqBodyTop + Math.max(2, (acqBodyH - 20) / 2) + 12;
        StepNodeCardRenderer.CardSubRegion acqTimeFarLeft = StepNodeCardRenderer.hitTestSubRegion(
            acqBox,
            acqVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            acqBox.maxX() - 7.0f - 36.0f,
            acqRow2Y + 4.0f
        );
        assertFalse(
            acqTimeFarLeft instanceof StepNodeCardRenderer.CardSubRegion.StepTime,
            "36px left of right edge must NOT hit StepTime on AcquireStep (old hardcoded 44px bug)"
        );
    }

    @Test
    void cloudContentTooltipComponentsBridgeIntoNativeOreUiBlocks() {
        StackKey oak = OfflineContentTypes.item("minecraft:oak_log");
        StackKey birch = OfflineContentTypes.item("minecraft:birch_log");
        StackKey cinnamon = OfflineContentTypes.item("croptopia:cinnamon_log");

        Tooltip cloudTip = Tooltip.create();
        cloudTip.add(
            new RuleHeaderTooltipComponent(null, Component.literal("Durability"), Component.literal("10")),
            Tooltip.body
        );
        cloudTip.add(
            new MeterProgressTooltipComponent(
                List.of(new MeterProgressTooltipComponent.MetricRow(Component.literal("Cost"), Component.literal("10"), true)),
                0.25f,
                false
            ),
            Tooltip.body
        );
        cloudTip.add(
            new FluidRequirementTooltipComponent(
                List.of(new FluidRequirementTooltipComponent.FluidRow(oak.toStack(1L), Component.literal("Water"), "1000 mB"))
            ),
            Tooltip.body
        );
        cloudTip.add(
            new ScrollableConstraintListTooltipComponent(
                List.of(new ScrollableConstraintListTooltipComponent.Row(null, Component.literal("strict_tag"), Component.literal("true"), true))
            ),
            Tooltip.body
        );
        cloudTip.add(
            new ScrollableCandidateGridTooltipComponent(
                List.of(
                    new ScrollableCandidateGridTooltipComponent.CandidateEntry(oak.toStack(1L), ScrollableCandidateGridTooltipComponent.CellState.active),
                    new ScrollableCandidateGridTooltipComponent.CandidateEntry(birch.toStack(1L), ScrollableCandidateGridTooltipComponent.CellState.normal),
                    new ScrollableCandidateGridTooltipComponent.CandidateEntry(cinnamon.toStack(1L), ScrollableCandidateGridTooltipComponent.CellState.excluded)
                )
            ),
            Tooltip.body
        );

        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder("Slot");
        boolean addedGrid = DagRichTooltips.appendCloudTooltipToOreUi(builder, cloudTip, false, "#minecraft:logs");
        OreUiRichTooltip built = builder.build();

        assertTrue(addedGrid, "ScrollableCandidateGridTooltipComponent must bridge to an interactive OreUiRichTooltip ItemGrid");
        assertTrue(built.hasInteractiveGrid());
        OreUiRichTooltip.Block.ItemGrid grid = Objects.requireNonNull(built.interactiveGrid());
        assertEquals(3, grid.items().size());
        assertTrue(grid.isExcluded(2), "Excluded candidate index must be preserved on bridged ItemGrid");
        assertTrue(built.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.RuleHeader), "RuleHeaderTooltipComponent must bridge to RuleHeader");
        assertTrue(built.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.Meter), "MeterProgressTooltipComponent must bridge to Meter");
        assertTrue(
            built.blocks().stream().anyMatch(
                b -> b instanceof OreUiRichTooltip.Block.ConstraintList cl
                        && cl.rows().stream().anyMatch(r -> Component.literal("Water").equals(r.label()))
            ),
            "FluidRequirementTooltipComponent must bridge to ConstraintList"
        );
        assertTrue(
            built.blocks().stream().anyMatch(
                b -> b instanceof OreUiRichTooltip.Block.ConstraintList cl
                        && cl.rows().stream().anyMatch(r -> Component.literal("strict_tag").equals(r.label()) && r.strictAccent())
            ),
            "ScrollableConstraintListTooltipComponent must bridge to ConstraintList"
        );
    }

    @Test
    void worldGatherAndZeroDurationCraftStepsDoNotFabricateFakeTimes() {
        StackKey oakLog = OfflineContentTypes.item("minecraft:oak_log");
        StackKey oakPlanks = OfflineContentTypes.item("minecraft:oak_planks");
        MachineEntry table = OfflineContentTypes.machine("minecraft:crafting_table");
        CompiledRecipeKey plankKey = SpatialDagFixtures.key("minecraft:crafting", "oak_planks_instant");
        CompiledRecipe plankRec = new CompiledRecipe(
            0,
            plankKey,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(oakLog), SlotMatchMode.identity)),
            List.of(),
            List.of(new OutputSlot(oakPlanks, 4L)),
            new MachineRequirement(Optional.empty(), List.of(table), false),
            Map.of()
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(plankRec);

        // Even if a legacy CostVector carries humanActiveSeconds > 0 with passiveWaitSeconds == 0,
        // neither World Gather nor an instant Crafting Table recipe may fabricate fake time badges or pills.
        AcquireStep acq = new AcquireStep(
            "acq_oak",
            List.of(),
            oakLog,
            5L,
            AcquisitionKind.manualGather,
            new CostVector(0.5, 0.0, 0.0, 1.0, 0.5)
        );
        CraftStep craft = new CraftStep(
            "craft_planks",
            List.of("acq_oak"),
            plankKey,
            2L,
            Optional.of(table),
            false,
            Map.of(0, new SlotBinding(oakLog, List.of())),
            Map.of(),
            new CostVector(1.0, 0.0, 0.0, 0.0, 1.0)
        );

        ProductionPlan plan = SpatialDagFixtures.plan("no-fake-time", List.of(acq, craft), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of()
        );
        DagNodeBox acqBox = layout.nodes().stream().filter(n -> "acq_oak".equals(n.stepId())).findFirst().orElseThrow();
        DagNodeBox craftBox = layout.nodes().stream().filter(n -> "craft_planks".equals(n.stepId())).findFirst().orElseThrow();

        StepNodeCardRenderer.StepVisuals acqVis = StepNodeCardRenderer.resolve(acq, graph, oakLog, false);
        StepNodeCardRenderer.StepVisuals craftVis = StepNodeCardRenderer.resolve(craft, graph, oakPlanks, false);

        assertTrue(acqVis.recipeValues().isEmpty(), "World Gather must not fabricate synthetic time telemetry");
        assertTrue(craftVis.recipeValues().isEmpty(), "Instant recipe without durationTicks must not fabricate [1s] time telemetry");

        StepCardContext craftCtx = StepNodeCardRenderer.buildCardContext(
            craft, craftVis, null, CardLodTier.standard, CardSurfaceMode.dagCardRail, true
        );
        SwissBentoCardGeometry.CraftLayout craftLay = SwissBentoCardGeometry.computeCraftLayout(
            Math.round(craftBox.x()),
            Math.round(craftBox.y()),
            Math.round(craftBox.width()),
            Math.round(craftBox.height()),
            craftCtx,
            StepCardRegistry.instance().compose(craftCtx),
            null
        );
        assertFalse(craftLay.hasValues(), "Instant craft card with no real recipe values must collapse Layer 2");

        // AcquireStep must not have a StepTime hit region at bottom-right when passiveWaitSeconds == 0
        int acqBodyTop = Math.round(acqBox.y()) + 15;
        int acqBodyH = Math.max(16, Math.round(acqBox.y()) + Math.round(acqBox.height()) - 3 - acqBodyTop);
        int acqRow2Y = acqBodyTop + Math.max(2, (acqBodyH - 20) / 2) + 12;
        StepNodeCardRenderer.CardSubRegion acqRightHit = StepNodeCardRenderer.hitTestSubRegion(
            acqBox,
            acqVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            acqBox.maxX() - 10.0f,
            acqRow2Y + 4.0f
        );
        assertFalse(acqRightHit instanceof StepNodeCardRenderer.CardSubRegion.StepTime, "World Gather must not expose a fake StepTime hitbox");
    }
}
