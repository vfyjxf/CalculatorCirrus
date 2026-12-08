package dev.vfyjxf.cirrus.internal.integration.jei;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CirrusPlanBookmarkStoreTest {

    @BeforeEach
    void resetStore() {
        CirrusPlanBookmarkStore.resetForTests();
    }

    private static ProductionPlan samplePlan() {
        StackKey ore = OfflineContentTypes.item("minecraft:iron_ore");
        StackKey ingot = OfflineContentTypes.item("minecraft:iron_ingot");
        AcquireStep step1 = new AcquireStep("a001", List.of(), ore, 8L, AcquisitionKind.manualGather, CostVector.zero);
        AcquireStep step2 = new AcquireStep(
            "a002",
            List.of("a001"),
            ingot,
            8L,
            AcquisitionKind.manualGather,
            CostVector.zero
        );
        PreparationSummary prep = new PreparationSummary(
            StockLedger.empty,
            new StockLedger(Map.of(ore, 8L)),
            Map.of(),
            List.of(),
            List.of()
        );
        return new ProductionPlan(
            "plan-test-1",
            "balanced",
            List.of(step1, step2),
            prep,
            List.of(),
            new CostVector(5.0, 2.0, 0.0, 0.0, 1.0),
            new VerificationCertificate(true, true, true, true, true, true, List.of())
        );
    }

    @Test
    void planBookmarkRoundTripsThroughJsonWithMaterialsAndChecklistProgress() {
        ProductionPlan plan = samplePlan();
        TargetDemand target = new TargetDemand(OfflineContentTypes.item("minecraft:iron_ingot"), 8L);
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = CirrusPlanBookmarkStore
                .fromPlan(plan, List.of(target), null, Set.of("a001"), "Iron Ingot");
        CirrusPlanBookmarkStore.put(entry);

        assertTrue(CirrusPlanBookmarkStore.contains(entry.id()));
        assertEquals(Set.of("a001"), CirrusPlanBookmarkStore.checkedSteps(entry.id()));

        String json = CirrusPlanBookmarkStore.serializeToJson();
        CirrusPlanBookmarkStore.resetForTests();
        assertFalse(CirrusPlanBookmarkStore.contains(entry.id()));

        CirrusPlanBookmarkStore.loadFromJson(json);
        CirrusPlanBookmarkStore.PlanBookmarkEntry restored = CirrusPlanBookmarkStore.find(entry.id());
        assertNotNull(restored);
        assertEquals("Iron Ingot", restored.title());
        assertEquals(2, restored.totalSteps());
        assertEquals(2, restored.steps().size());
        assertEquals("a001", restored.steps().get(0).stepId());
        assertEquals(List.of("a001"), restored.steps().get(1).dependsOn());
        assertEquals(1, restored.rawMaterials().size());
        assertEquals(Set.of("a001"), restored.checkedStepIds());
        assertEquals(Set.of("a001"), CirrusPlanBookmarkStore.checkedSteps(entry.id()));
        assertTrue(PlanFlowRecipe.of(restored).registryName().getPath().startsWith("plan_flow/"));
    }

    @Test
    void checklistProgressUpdatesPersistIntoExistingBookmark() {
        ProductionPlan plan = samplePlan();
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = CirrusPlanBookmarkStore
                .fromPlan(plan, List.of(), null, Set.of(), "Progress Flow");
        CirrusPlanBookmarkStore.put(entry);

        CirrusPlanBookmarkStore.saveCheckedSteps(entry.id(), Set.of("a001"));
        CirrusPlanBookmarkStore.PlanBookmarkEntry updated = CirrusPlanBookmarkStore.find(entry.id());
        assertNotNull(updated);
        assertEquals(Set.of("a001"), updated.checkedStepIds());

        assertTrue(CirrusPlanBookmarkStore.remove(entry.id()));
        assertFalse(CirrusPlanBookmarkStore.contains(entry.id()));
    }

    @Test
    void planFlowRecipeCodecRoundTripsFullFlowWithoutExternalStore() {
        ProductionPlan plan = samplePlan();
        TargetDemand target = new TargetDemand(OfflineContentTypes.item("minecraft:iron_ingot"), 8L);
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = CirrusPlanBookmarkStore
                .fromPlan(plan, List.of(target), null, Set.of("a001"), "Iron Ingot");
        PlanFlowRecipe original = PlanFlowRecipe.of(entry);

        JsonElement encoded = PlanFlowRecipe.codec.encodeStart(JsonOps.INSTANCE, original).getOrThrow();
        CirrusPlanBookmarkStore.resetForTests();

        PlanFlowRecipe decoded = PlanFlowRecipe.codec.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(original.id(), decoded.id());
        assertEquals("Iron Ingot", decoded.latestEntry().title());
        assertEquals(8L, decoded.latestEntry().primaryAmount());
        assertEquals(1, decoded.latestEntry().rawMaterials().size());
        assertEquals(2, decoded.latestEntry().steps().size());
        assertEquals(List.of("a001"), decoded.latestEntry().steps().get(1).dependsOn());
        assertEquals(Set.of("a001"), decoded.latestEntry().checkedStepIds());
    }

    @Test
    void distinctFlowsAlwaysGetDistinctBookmarkKeysAndJeiRegistryNames() {
        StackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey gold = OfflineContentTypes.item("minecraft:gold_ingot");
        StackKey ore = OfflineContentTypes.item("minecraft:iron_ore");
        VerificationCertificate cert = new VerificationCertificate(true, true, true, true, true, true, List.of());
        PreparationSummary emptyPrep = new PreparationSummary(
            StockLedger.empty,
            StockLedger.empty,
            Map.of(),
            List.of(),
            List.of()
        );

        // Even if two plans share the exact same generic planId string, different targets/routes MUST NOT collide.
        ProductionPlan ironPlanA = new ProductionPlan(
            "prod_v2_primary",
            "balanced",
            List.of(
                new AcquireStep("s0", List.of(), ore, 4L, AcquisitionKind.manualGather, CostVector.zero),
                new CraftStep(
                    "s1",
                    List.of("s0"),
                    new CompiledRecipeKey(
                        Namespace.ofMc("smelting"),
                        Optional.of(ResourceLocation.parse("minecraft:iron_from_smelting")),
                        11L
                    ),
                    4L,
                    Optional.of(OfflineContentTypes.machine("minecraft:furnace")),
                    false,
                    Map.of(),
                    Map.of(),
                    CostVector.zero
                )
            ),
            emptyPrep,
            List.of(),
            CostVector.zero,
            cert
        );
        ProductionPlan ironPlanB = new ProductionPlan(
            "prod_v2_primary",
            "balanced",
            List.of(
                new AcquireStep("s0", List.of(), ore, 4L, AcquisitionKind.manualGather, CostVector.zero),
                new CraftStep(
                    "s1",
                    List.of("s0"),
                    new CompiledRecipeKey(
                        Namespace.ofMc("blasting"),
                        Optional.of(ResourceLocation.parse("minecraft:iron_from_blasting")),
                        22L
                    ),
                    4L,
                    Optional.of(OfflineContentTypes.machine("minecraft:blast_furnace")),
                    false,
                    Map.of(),
                    Map.of(),
                    CostVector.zero
                )
            ),
            emptyPrep,
            List.of(),
            CostVector.zero,
            cert
        );
        ProductionPlan goldPlan = new ProductionPlan(
            "prod_v2_primary",
            "balanced",
            List.of(new AcquireStep("s0", List.of(), gold, 4L, AcquisitionKind.manualGather, CostVector.zero)),
            emptyPrep,
            List.of(),
            CostVector.zero,
            cert
        );

        TargetDemand iron4 = new TargetDemand(iron, 4L);
        TargetDemand iron16 = new TargetDemand(iron, 16L);
        TargetDemand gold4 = new TargetDemand(gold, 4L);

        String keyIronA = CirrusPlanBookmarkStore.planKeyOf(ironPlanA, List.of(iron4));
        String keyIronB = CirrusPlanBookmarkStore.planKeyOf(ironPlanB, List.of(iron4));
        String keyIron16 = CirrusPlanBookmarkStore.planKeyOf(ironPlanA, List.of(iron16));
        String keyGold = CirrusPlanBookmarkStore.planKeyOf(goldPlan, List.of(gold4));

        assertNotEquals(keyIronA, keyIronB, "Same target with different recipe/machine route must produce distinct keys");
        assertNotEquals(keyIronA, keyIron16, "Same route with different target amount must produce distinct keys");
        assertNotEquals(keyIronA, keyGold, "Different targets must produce distinct keys");
        assertEquals(keyIronA, CirrusPlanBookmarkStore.planKeyOf(ironPlanA, List.of(iron4)), "Same flow must be deterministic");

        PlanFlowRecipe recA = PlanFlowRecipe.of(
            CirrusPlanBookmarkStore.fromPlan(ironPlanA, List.of(iron4), null, Set.of(), "Iron A")
        );
        PlanFlowRecipe recB = PlanFlowRecipe.of(
            CirrusPlanBookmarkStore.fromPlan(ironPlanB, List.of(iron4), null, Set.of(), "Iron B")
        );
        PlanFlowRecipe recGold = PlanFlowRecipe.of(
            CirrusPlanBookmarkStore.fromPlan(goldPlan, List.of(gold4), null, Set.of(), "Gold")
        );

        assertNotEquals(recA.registryName(), recB.registryName(), "JEI registry names must distinguish alternate routes");
        assertNotEquals(recA.registryName(), recGold.registryName(), "JEI registry names must distinguish different items");
        assertNotEquals(recA, recB);

        // Long shared-prefix IDs (>64 chars) must NEVER collide after registryName() sanitization.
        String longPrefix = "super_long_shared_mod_prefix_that_exceeds_sixty_four_characters_easily_1234567890_";
        PlanFlowRecipe long1 = new PlanFlowRecipe(longPrefix + "alpha", recA.snapshot());
        PlanFlowRecipe long2 = new PlanFlowRecipe(longPrefix + "beta", recA.snapshot());
        assertNotEquals(long1.registryName(), long2.registryName());
    }

    @Test
    void multiOutputCycleAndMultiTargetRoundTripThroughCodecAndJson() {
        StackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey slag = OfflineContentTypes.item("minecraft:cobblestone");
        StackKey gold = OfflineContentTypes.item("minecraft:gold_ingot");
        CirrusPlanBookmarkStore.StepLine step = new CirrusPlanBookmarkStore.StepLine(
            "loop_0",
            "CycleLoopStep",
            iron,
            8L,
            2L,
            OfflineContentTypes.machine("minecraft:blast_furnace"),
            false,
            1.0,
            12.0,
            List.of(),
            List.of(OfflineContentTypes.item("minecraft:iron_ore")),
            List.of(new CirrusPlanBookmarkStore.MaterialLine(OfflineContentTypes.item("minecraft:iron_ore"), 8L)),
            List.of(
                new CirrusPlanBookmarkStore.MaterialLine(iron, 8L),
                new CirrusPlanBookmarkStore.MaterialLine(slag, 2L)
            ),
            4L
        );
        CirrusPlanBookmarkStore.PlanBookmarkEntry entry = new CirrusPlanBookmarkStore.PlanBookmarkEntry(
            "multi_flow_test",
            iron,
            8L,
            "Iron +1",
            1,
            1,
            1.0,
            12.0,
            List.of(),
            List.of(step),
            Set.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(
                new CirrusPlanBookmarkStore.MaterialLine(iron, 8L),
                new CirrusPlanBookmarkStore.MaterialLine(gold, 4L)
            ),
            null
        );

        JsonElement encoded = PlanFlowRecipe.codec.encodeStart(JsonOps.INSTANCE, PlanFlowRecipe.of(entry)).getOrThrow();
        CirrusPlanBookmarkStore.resetForTests();
        PlanFlowRecipe decoded = PlanFlowRecipe.codec.parse(JsonOps.INSTANCE, encoded).getOrThrow();

        CirrusPlanBookmarkStore.PlanBookmarkEntry restored = decoded.latestEntry();
        assertEquals(2, restored.targets().size());
        assertEquals(2, restored.steps().get(0).outputs().size());
        assertEquals(4L, restored.steps().get(0).iterations());
    }
}
