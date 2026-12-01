package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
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
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AdaptiveStepCardLayoutTest {

    @Test
    void craftCardsAdaptWidthAndHeightToActualLayersWithoutWastingSpace() {
        ComponentStackKey a = OfflineContentTypes.item("minecraft:oak_planks");
        ComponentStackKey b = OfflineContentTypes.item("minecraft:stick");
        ComponentStackKey c = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey d = OfflineContentTypes.item("minecraft:gold_ingot");
        ComponentStackKey e = OfflineContentTypes.item("minecraft:diamond");
        ComponentStackKey outMain = OfflineContentTypes.item("minecraft:netherite_ingot");
        ComponentStackKey outByp = OfflineContentTypes.item("minecraft:ash");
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
}
