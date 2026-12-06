package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionPlanningServiceTest {

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    @Test
    void adaptsProductionPlansPromptsRefinementAndUndoRedoThroughPlanningServiceApi() {
        ComponentStackKey a = item("testmod:alpha");
        ComponentStackKey b = item("testmod:beta");
        ComponentStackKey target = item("testmod:widget");

        ComponentStackKey stone = item("testmod:stone");
        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(stone, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        ub.internResource(stone);
        int idA = ub.internResource(a);
        int idB = ub.internResource(b);
        int idT = ub.internResource(target);
        int pA = ub.internSingletonPool(idA);
        int pB = ub.internSingletonPool(idB);

        Namespace craft = Namespace.ofMc("crafting");
        ub.addRecipe(
            craft,
            Optional.of(ResourceLocation.parse("testmod:a_to_b")),
            new MachineCapabilityId(craft),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(pA, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idB, 1L, 1.0f)),
            0L,
            0L
        );
        ub.addRecipe(
            craft,
            Optional.of(ResourceLocation.parse("testmod:b_to_a")),
            new MachineCapabilityId(craft),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(pB, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idA, 1L, 1.0f)),
            0L,
            0L
        );
        ub.addRecipe(
            craft,
            Optional.of(ResourceLocation.parse("testmod:craft_widget")),
            new MachineCapabilityId(craft),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(pA, 2L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idT, 1L, 1.0f)),
            0L,
            0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefStore beliefs = new ProductionBeliefStore();
        ProductionPlanningService service = new ProductionPlanningService(model, beliefs);

        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            (res, amt, prog) -> Optional.empty(),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 3L)),
            ctx,
            PlanningProfile.defaultBalanced(),
            new PlanningBudget(Duration.ofSeconds(1), Duration.ofSeconds(3), 500, 1000, 3, 5, true, true)
        );

        try (PlanningSession session = service.openSession(req)) {
            PlanningResult r0 = session.currentResult();
            assertEquals(PlanningStatus.conditional, r0.status());
            assertEquals(1, r0.conditionalPlans().size());
            assertFalse(r0.decisionPrompts().isEmpty());

            var prompt = r0.decisionPrompts().getFirst();
            PlanningResult r1 = session.refine(
                new AnswerPromptFeedback(prompt.promptId(), "confirm_world_source", false)
            );
            assertEquals(PlanningStatus.feasible, r1.status());
            assertEquals(1, r1.paretoPlans().size());
            assertTrue(r1.decisionPrompts().isEmpty());
            assertTrue(r1.paretoPlans().getFirst().certificate().valid());

            PlanningResult undone = session.undo();
            assertEquals(PlanningStatus.conditional, undone.status());

            PlanningResult redone = session.redo();
            assertEquals(PlanningStatus.feasible, redone.status());
        }
    }
}
