package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ReusableTrunkRoutingTest {

    @Test
    void reusableMachineEdgesShareSingleSourceTrunkExit() {
        MachineEntry brewer = OfflineContentTypes.machine("minecraft:brewing_stand");
        ComponentStackKey a = OfflineContentTypes.item("minecraft:glass_bottle");
        ComponentStackKey b = OfflineContentTypes.item("minecraft:potion");
        ComponentStackKey c = OfflineContentTypes.item("minecraft:splash_potion");
        ComponentStackKey d = OfflineContentTypes.item("minecraft:lingering_potion");

        CompiledRecipeKey k1 = new CompiledRecipeKey(Namespace.parse("minecraft:brewing"), Optional.of(ResourceLocation.parse("minecraft:r1")), 1L);
        CompiledRecipeKey k2 = new CompiledRecipeKey(Namespace.parse("minecraft:brewing"), Optional.of(ResourceLocation.parse("minecraft:r2")), 2L);
        CompiledRecipeKey k3 = new CompiledRecipeKey(Namespace.parse("minecraft:brewing"), Optional.of(ResourceLocation.parse("minecraft:r3")), 3L);

        MachineRequirement req = new MachineRequirement(Optional.empty(), List.of(brewer), false);
        CompiledRecipe r1 = new CompiledRecipe(
            0, k1, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(a), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(b, 1L)), req, Map.of()
        );
        CompiledRecipe r2 = new CompiledRecipe(
            1, k2, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(b), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(c, 1L)), req, Map.of()
        );
        CompiledRecipe r3 = new CompiledRecipe(
            2, k3, RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(c), SlotMatchMode.identity)),
            List.of(), List.of(new OutputSlot(d, 1L)), req, Map.of()
        );

        CompiledRecipeGraph graph = WorkbenchLayoutFixtures.graphWith(r1, r2, r3);
        CostVector zero = new CostVector(0.0, 10.0, 0.0, 0.0, 0.0);

        List<PlanStep> steps = List.of(
            new ProvisionMachineStep("m0", List.of(), brewer, Optional.empty(), 1, false, zero),
            new CraftStep("c1", List.of("m0"), k1, 1L, Optional.of(brewer), false, Map.of(0, new SlotBinding(a, List.of())), Map.of(), zero),
            new CraftStep("c2", List.of("m0", "c1"), k2, 1L, Optional.of(brewer), false, Map.of(0, new SlotBinding(b, List.of())), Map.of(), zero),
            new CraftStep("c3", List.of("m0", "c2"), k3, 1L, Optional.of(brewer), false, Map.of(0, new SlotBinding(c, List.of())), Map.of(), zero)
        );
        ProductionPlan plan = new ProductionPlan(
            "trunk-test",
            "cirrus.strategy.balanced",
            steps,
            PreparationSummary.empty,
            List.of(),
            zero,
            new VerificationCertificate(true, true, true, true, true, true, List.of())
        );

        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            Set.of()
        );

        List<DagEdgeRoute> machineEdges = layout.edges().stream()
                .filter(e -> "m0".equals(e.fromStepId()) && e.kind() == DagEdgeRoute.EdgeKind.machine)
                .toList();
        assertEquals(3, machineEdges.size(), "all 3 consumers should have machine edges");
        Set<Float> exitYs = machineEdges.stream().map(DagEdgeRoute::y0).collect(Collectors.toSet());
        assertEquals(1, exitYs.size(), "same-direction reusable machine edges should share 1 trunk exit port");
        assertTrue(machineEdges.stream().allMatch(e -> e.x0() == machineEdges.get(0).x0()));
    }
}
