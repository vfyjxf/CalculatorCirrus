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
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.engine.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.runtime.UniverseCompiledGraphView;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

            // Verify every emitted CraftStep resolves 1:1 in UniverseCompiledGraphView with full inputs & outputs!
            UniverseCompiledGraphView view = UniverseCompiledGraphView.of(model);
            int craftCount = 0;
            for (PlanStep step : r1.paretoPlans().getFirst().steps()) {
                if (step instanceof CraftStep craftStep) {
                    craftCount++;
                    var compiledOpt = view.recipeByKey(craftStep.recipeKey());
                    assertTrue(compiledOpt.isPresent(), "CraftStep recipeKey must resolve in UniverseCompiledGraphView");
                    var compiled = compiledOpt.get();
                    assertFalse(compiled.inputs().isEmpty(), "CompiledRecipe must expose input slots for UI cards");
                    assertFalse(compiled.outputs().isEmpty(), "CompiledRecipe must expose output slots for UI cards");
                    assertEquals(compiled.inputs().size(), craftStep.slotBindings().size());
                }
            }
            assertTrue(craftCount > 0);

            PlanningResult undone = session.undo();
            assertEquals(PlanningStatus.conditional, undone.status());

            PlanningResult redone = session.redo();
            assertEquals(PlanningStatus.feasible, redone.status());
        }
    }

    @Test
    void banResourceOptionExcludesBlockerRouteAndRecordsTrace() {
        ComponentStackKey stone = item("testmod:stone");
        ComponentStackKey a = item("testmod:alpha");
        ComponentStackKey b = item("testmod:beta");
        ComponentStackKey c = item("testmod:gamma");
        ComponentStackKey d = item("testmod:delta");
        ComponentStackKey target = item("testmod:widget");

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
        int idC = ub.internResource(c);
        int idD = ub.internResource(d);
        int idT = ub.internResource(target);
        int pA = ub.internSingletonPool(idA);
        int pB = ub.internSingletonPool(idB);
        int pC = ub.internSingletonPool(idC);
        int pD = ub.internSingletonPool(idD);

        Namespace craft = Namespace.ofMc("crafting");
        // Unreachable cycle 1: alpha <-> beta (1 unit makes widget).
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:a_to_b")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pA, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idB, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:b_to_a")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pB, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idA, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:craft_via_a")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pA, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idT, 1L, 1.0f)), 0L, 0L
        );

        // Unreachable cycle 2: gamma <-> delta (3 units make widget, so Phase A picks alpha first).
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:c_to_d")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pC, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idD, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:d_to_c")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pD, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idC, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craft, Optional.of(ResourceLocation.parse("testmod:craft_via_c")), new MachineCapabilityId(craft),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(pC, 3L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(idT, 1L, 1.0f)), 0L, 0L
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
            List.of(new TargetDemand(target, 1L)),
            ctx,
            PlanningProfile.defaultBalanced(),
            new PlanningBudget(Duration.ofSeconds(1), Duration.ofSeconds(3), 500, 1000, 3, 5, true, true)
        );

        PlanningTraceRecorder.Mode prevMode = PlanningTraceRecorder.mode();
        PlanningTraceRecorder.setMode(PlanningTraceRecorder.Mode.autoOnFailure);
        try (PlanningSession session = service.openSession(req)) {
            PlanningResult r0 = session.currentResult();
            assertEquals(PlanningStatus.conditional, r0.status());
            var prompt0 = r0.decisionPrompts().getFirst();
            assertEquals(3, prompt0.options().size(), "Blocker prompt should offer world-source, stock, and exclude options");
            assertTrue(prompt0.options().stream().anyMatch(o -> o.optionId().equals("ban_resource")));

            // Verify PlanningTraceRecorder captured the Production v2 trace automatically.
            var trace = PlanningTraceRecorder.lastTrace();
            assertNotNull(trace, "ProductionPlanningService must record traces into PlanningTraceRecorder");
            assertTrue(trace.jsonPayload().contains("\"engine\": \"production_v2\""));
            assertTrue(trace.jsonPayload().contains("testmod:widget"));

            // Choose "Don't use" on the first cycle -> solver must ban it and route to the alternate cycle!
            String firstPromptId = prompt0.promptId();
            PlanningResult r1 = session.refine(new AnswerPromptFeedback(firstPromptId, "ban_resource", true));
            assertEquals(PlanningStatus.conditional, r1.status());
            assertFalse(r1.decisionPrompts().isEmpty());
            assertFalse(
                r1.decisionPrompts().getFirst().promptId().equals(firstPromptId),
                "Banning the first blocker cycle must route around it to the alternative cycle"
            );
            assertFalse(beliefs.snapshot().bannedResources().isEmpty(), "Persisted ban must be recorded in belief store");
        } finally {
            PlanningTraceRecorder.setMode(prevMode);
        }
    }
}
