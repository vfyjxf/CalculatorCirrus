package dev.vfyjxf.cirrus.production.judge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.OverallVerdict;
import dev.vfyjxf.cirrus.production.judge.RewardModelAlgebra.PairwiseComparison;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.PlanningMode;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RewardBench-style pairwise calibration and anti-reward-hacking test suite for {@link PlanQualityJudge}.
 */
class RewardModelCalibrationTest {

    private static final SolveTelemetry dummyTelemetry = new SolveTelemetry(
        "test",
        1000L,
        100L,
        0L,
        100L,
        100L,
        4,
        6,
        0,
        0,
        0,
        1,
        1,
        0,
        0,
        0.0
    );

    private static final ConservationAudit exactAudit = new ConservationAudit(true, 0L, true, 0.0, 4, 0);

    private static MaterializedProductionPlan transientPlan(
        List<TransientStep> steps,
        Map<StackKey, Long> stockUsed,
        Map<StackKey, Long> worldAcq,
        Map<StackKey, Long> assumed,
        Map<StackKey, Long> surplus,
        List<StackKey> newFacs,
        List<BlockerDecision> blockers
    ) {
        return new MaterializedProductionPlan(
            SolvedFlowResult.Status.optimal,
            PlanningMode.transientBootstrap,
            steps,
            stockUsed,
            worldAcq,
            assumed,
            surplus,
            newFacs,
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            List.of(),
            blockers,
            exactAudit,
            dummyTelemetry,
            ""
        );
    }

    @Test
    void roundingSurplusAndFluidBucketsIncurZeroWasteRegret() {
        StackKey log = OfflineContentTypes.item("minecraft:oak_log");
        StackKey plank = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey water = OfflineContentTypes.bare(
            OfflineContentTypes.fluidContentType,
            ResourceLocation.parse("minecraft:water")
        );
        StackKey wetPlank = OfflineContentTypes.item("minecraft:wet_plank");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(log, WorldSourceKind.blockDrop, 0.8, false)
                            .worldSource(water, WorldSourceKind.naturalFluid, 0.25, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int logId = ub.internResource(log);
        int plankId = ub.internResource(plank);
        int waterId = ub.internResource(water);
        int wetId = ub.internResource(wetPlank);
        int logPool = ub.internPool(Optional.empty(), new int[]{logId});
        int plankPool = ub.internPool(Optional.empty(), new int[]{plankId});
        int waterPool = ub.internPool(Optional.empty(), new int[]{waterId});
        Namespace sys = Namespace.ofMc("crafting");
        int rid1 = ub.addRecipe(
            sys, Optional.of(ResourceLocation.parse("minecraft:planks")), new MachineCapabilityId(sys), List.of(), true,
            RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(logPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(plankId, 4L, 1.0f)), 0L, 0L
        );
        int rid2 = ub.addRecipe(
            sys, Optional.of(ResourceLocation.parse("minecraft:wet_plank")), new MachineCapabilityId(sys), List.of(), true,
            RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(plankPool, 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(waterPool, 250L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(wetId, 1L, 1.0f)), 0L, 0L
        );

        RecipeUniverse uni = ub.build();
        CompiledRecipeKey r1 = uni.recipeOf(rid1).key();
        CompiledRecipeKey r2 = uni.recipeOf(rid2).key();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionQuery query = ProductionQuery.transientCraft(wetPlank, 1L);

        // 1 log -> 4 planks (3 leftover rounding), 1 bucket water -> 750 mB leftover rounding!
        MaterializedProductionPlan cleanPlan = transientPlan(
            List.of(
                new TransientStep(r1, sys, 1L, Map.of(log, 1L), Map.of(plank, 4L), null, false),
                new TransientStep(r2, sys, 1L, Map.of(plank, 1L, water, 250L), Map.of(wetPlank, 1L), null, false)
            ),
            Map.of(),
            Map.of(log, 1L, water, 1000L),
            Map.of(),
            Map.of(plank, 3L, water, 750L),
            List.of(),
            List.of()
        );

        PlanQualityVerdict v = new PlanQualityJudge().judge(
            model,
            ProductionBeliefSnapshot.empty(),
            null,
            query,
            cleanPlan
        );
        assertEquals(OverallVerdict.pass, v.overallVerdict());
        assertTrue(v.compositeScore() >= 95.0, "Normal batch rounding + mB fluid must score >= 95, got " + v.compositeScore());
        assertEquals(100.0, v.semanticScores().resourceWasteHygiene(), 0.5);
    }

    @Test
    void pairwiseValueDestructionAndForeignTechDetourLoseDecisively() {
        StackKey log = OfflineContentTypes.item("minecraft:oak_log");
        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey rareShard = OfflineContentTypes.item("extendedae:entro_shard");
        StackKey foreignMach = OfflineContentTypes.item("securitycraft:laser_fabricator");
        StackKey foreignMach2 = OfflineContentTypes.item("immersiveengineering:metal_press");

        WorldTruthSnapshot wt = WorldTruthSnapshot.builder()
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(log, WorldSourceKind.blockDrop, "minecraft:overworld", 25.0, 1.0, 0.99, 128)
                )
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(rareShard, WorldSourceKind.chestLoot, "minecraft:the_end", 0.0, 0.2, 0.03, 128)
                )
                .worldSource(foreignMach, WorldSourceKind.blockDrop, 5.0, false)
                .worldSource(foreignMach2, WorldSourceKind.blockDrop, 5.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(wt)
                .metadataAvailability(new MetadataAvailability(false, false, false, false, true, true));
        int logId = ub.internResource(log);
        int stickId = ub.internResource(stick);
        int shardId = ub.internResource(rareShard);
        ub.internResource(foreignMach);
        ub.internResource(foreignMach2);
        int logPool = ub.internPool(Optional.empty(), new int[]{logId});
        int shardPool = ub.internPool(Optional.empty(), new int[]{shardId});
        Namespace sys = Namespace.ofMc("crafting");
        int goodRid = ub.addRecipe(
            sys, Optional.of(ResourceLocation.parse("minecraft:good_stick")), new MachineCapabilityId(sys), List.of(), true,
            RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(logPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(stickId, 4L, 1.0f)), 0L, 0L
        );
        int badRid = ub.addRecipe(
            sys, Optional.of(ResourceLocation.parse("extendedae:absurd_stick")), new MachineCapabilityId(sys),
            List.of(OfflineContentTypes.machine(foreignMach)), false,
            RecipeEvidenceTier.tierC, 0.5, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(shardPool, 2L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(stickId, 1L, 1.0f)), 0L, 0L
        );

        RecipeUniverse uni = ub.build();
        CompiledRecipeKey goodKey = uni.recipeOf(goodRid).key();
        CompiledRecipeKey badKey = uni.recipeOf(badRid).key();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionQuery query = ProductionQuery.transientCraft(stick, 1L);
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();

        MaterializedProductionPlan goodPlan = transientPlan(
            List.of(new TransientStep(goodKey, sys, 1L, Map.of(log, 1L), Map.of(stick, 4L), null, false)),
            Map.of(), Map.of(log, 1L), Map.of(), Map.of(stick, 3L), List.of(), List.of()
        );
        MaterializedProductionPlan absurdPlan = transientPlan(
            List.of(new TransientStep(badKey, sys, 1L, Map.of(rareShard, 2L), Map.of(stick, 1L), foreignMach, false)),
            Map.of(), Map.of(rareShard, 2L, foreignMach, 1L, foreignMach2, 1L), Map.of(), Map.of(),
            List.of(foreignMach, foreignMach2), List.of()
        );

        PlanQualityJudge judge = new PlanQualityJudge();
        PlanQualityVerdict vGood = judge.judge(model, belief, null, query, goodPlan);
        PlanQualityVerdict vBad = judge.judge(model, belief, null, query, absurdPlan);

        PairwiseComparison cmp = RewardModelAlgebra.compare(vGood, vBad);
        assertEquals("A", cmp.winner());
        assertTrue(
            cmp.scoreDelta() >= 45.0,
            "Expected huge margin >= 45 pts, got delta=" + cmp.scoreDelta()
                    + " (good=" + vGood.compositeScore() + ", bad=" + vBad.compositeScore() + ")"
        );
        assertTrue(cmp.winProbabilityA() > 0.99);
        assertTrue(vBad.processSummary().valueDestructionSteps() >= 1);
        assertTrue(vBad.processSummary().foreignTechDetourSteps() >= 1);
        assertFalse(vBad.processSummary().worstSteps().isEmpty());
    }

    @Test
    void addonEcosystemMachineIsNotPenalizedAndConditionalStubCannotScore100() {
        StackKey alloy = OfflineContentTypes.item("create:andesite_alloy");
        StackKey press = OfflineContentTypes.item("create:mechanical_press");
        StackKey addonGear = OfflineContentTypes.item("createcasing:brass_casing_gear");
        StackKey addonPart = OfflineContentTypes.item("createcasing:gearbox_shell");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(alloy, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(press, WorldSourceKind.blockDrop, 2.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int alloyId = ub.internResource(alloy);
        ub.internResource(press);
        int gearId = ub.internResource(addonGear);
        int partId = ub.internResource(addonPart);
        int alloyPool = ub.internPool(Optional.empty(), new int[]{alloyId});
        int gearPool = ub.internPool(Optional.empty(), new int[]{gearId});
        Namespace createPress = Namespace.of("create", "pressing");
        int rid1 = ub.addRecipe(
            createPress, Optional.of(ResourceLocation.parse("createcasing:gear")), new MachineCapabilityId(createPress),
            List.of(OfflineContentTypes.machine(press)), false,
            RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(alloyPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(gearId, 1L, 1.0f)), 0L, 0L
        );
        int rid2 = ub.addRecipe(
            createPress, Optional.of(ResourceLocation.parse("createcasing:shell")), new MachineCapabilityId(createPress),
            List.of(OfflineContentTypes.machine(press)), false,
            RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(gearPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(partId, 1L, 1.0f)), 0L, 0L
        );

        RecipeUniverse uni = ub.build();
        CompiledRecipeKey r1 = uni.recipeOf(rid1).key();
        CompiledRecipeKey r2 = uni.recipeOf(rid2).key();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionQuery query = ProductionQuery.transientCraft(addonPart, 1L);
        PlanQualityJudge judge = new PlanQualityJudge();

        // 1. Complete plan using parent ecosystem Create Mechanical Press -> zero foreign tech penalty!
        MaterializedProductionPlan completeAddonPlan = transientPlan(
            List.of(
                new TransientStep(r1, createPress, 1L, Map.of(alloy, 1L), Map.of(addonGear, 1L), press, false),
                new TransientStep(r2, createPress, 1L, Map.of(addonGear, 1L), Map.of(addonPart, 1L), press, false)
            ),
            Map.of(), Map.of(alloy, 1L, press, 1L), Map.of(), Map.of(), List.of(press), List.of()
        );
        PlanQualityVerdict vComplete = judge.judge(model, ProductionBeliefSnapshot.empty(), null, query, completeAddonPlan);
        assertEquals(0, vComplete.referenceSummary().extraForeignMachineCount());
        assertTrue(
            vComplete.compositeScore() >= 95.0,
            "Addon using parent ecosystem machine should score >= 95, got " + vComplete.compositeScore()
        );

        // 2. Anti-reward-hacking: 1-step conditional stub that assumes addonGear cannot outscore complete plan!
        MaterializedProductionPlan conditionalStub = transientPlan(
            List.of(new TransientStep(r2, createPress, 1L, Map.of(addonGear, 1L), Map.of(addonPart, 1L), press, false)),
            Map.of(), Map.of(press, 1L), Map.of(addonGear, 1L), Map.of(), List.of(press),
            List.of(new BlockerDecision("scc:gear", BlockerKind.unreachableSourceScc, List.of(addonGear), null, 1.0, "Missing gear"))
        );
        PlanQualityVerdict vStub = judge.judge(model, ProductionBeliefSnapshot.empty(), null, query, conditionalStub);
        assertTrue(vStub.completionFactor() < 0.70, "1-step conditional stub must be discounted, got " + vStub.completionFactor());
        assertTrue(vComplete.compositeScore() > vStub.compositeScore() + 20.0);

        // 3. Conversion churn (6 chained internal conversions) loses decisively to clean plan!
        List<TransientStep> churnSteps = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            churnSteps.add(new TransientStep(r1, createPress, 1L, Map.of(alloy, 1L), Map.of(addonGear, 1L), press, true));
        }
        churnSteps.add(new TransientStep(r2, createPress, 1L, Map.of(addonGear, 1L), Map.of(addonPart, 1L), press, false));
        MaterializedProductionPlan churnPlan = transientPlan(
            churnSteps,
            Map.of(), Map.of(alloy, 6L, press, 1L), Map.of(), Map.of(addonGear, 5L), List.of(press), List.of()
        );
        PlanQualityVerdict vChurn = judge.judge(model, ProductionBeliefSnapshot.empty(), null, query, churnPlan);
        assertTrue(vChurn.processSummary().conversionChurnSteps() >= 6);
        assertTrue(vComplete.compositeScore() > vChurn.compositeScore() + 20.0);
    }
}
