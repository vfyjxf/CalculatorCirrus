package dev.vfyjxf.cirrus.production.judge;

import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.OverallVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.StopVerdict;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthJsonCodec;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloMetadata;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanQualityJudgeAndWorldTruthTest {

    @Test
    void worldTruthMonteCarloJsonRoundTripAndEmpiricalDifficultyOrdering() {
        StackKey ironOre = OfflineContentTypes.item("minecraft:raw_iron");
        StackKey debris = OfflineContentTypes.item("minecraft:ancient_debris");
        StackKey water = OfflineContentTypes.bare(
            OfflineContentTypes.fluidContentType,
            ResourceLocation.parse("minecraft:water")
        );
        StackKey bucket = OfflineContentTypes.item("minecraft:water_bucket");

        WorldTruthSnapshot snap = WorldTruthSnapshot.builder()
                .worldSource(ironOre, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(debris, WorldSourceKind.blockDrop, 1.0, false)
                .inWorldFacility(water)
                .containerFluidLink(bucket, water)
                .monteCarloMetadata(
                    new MonteCarloMetadata("cirrus_mc_sim", 42L, 128, 128, Set.of("minecraft:overworld", "minecraft:the_nether"))
                )
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(ironOre, WorldSourceKind.blockDrop, "minecraft:overworld", 24.0, 1.0, 0.99, 128)
                )
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(debris, WorldSourceKind.blockDrop, "minecraft:the_nether", 0.12, 1.0, 0.08, 128)
                )
                .build();

        assertTrue(snap.hasMonteCarloEvidence());
        assertTrue(
            snap.effectiveDifficulty(debris) > snap.effectiveDifficulty(ironOre) * 4.0,
            "Rare Nether ancient debris must be significantly harder than common Overworld raw iron"
        );
        MonteCarloResourceEvidence debrisEv = snap.monteCarloEvidence().get(debris);
        MonteCarloResourceEvidence ironEv = snap.monteCarloEvidence().get(ironOre);
        assertNotNull(debrisEv);
        assertNotNull(ironEv);
        assertTrue(debrisEv.isDimensionGated());
        assertTrue(debrisEv.isRareOrLowConfidence());
        assertFalse(ironEv.isDimensionGated());

        JsonObject json = WorldTruthJsonCodec.toJson(snap);
        WorldTruthSnapshot decoded = WorldTruthJsonCodec.fromJson(json);
        assertTrue(decoded.hasMonteCarloEvidence());
        assertNotNull(decoded.monteCarloMetadata());
        assertEquals("cirrus_mc_sim", decoded.monteCarloMetadata().sourceTag());
        assertEquals(snap.inWorldFacilities(), decoded.inWorldFacilities());
        assertEquals(snap.containerFluidLinks(), decoded.containerFluidLinks());
        assertEquals(
            snap.effectiveDifficulty(debris),
            decoded.effectiveDifficulty(debris),
            1e-2
        );
    }

    @Test
    void judgeDetectsCleanPassAndMissedStopOnUnconfirmedNetherMonteCarloSource() {
        StackKey log = OfflineContentTypes.item("minecraft:oak_log");
        StackKey plank = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey netherScrap = OfflineContentTypes.item("minecraft:netherite_scrap");
        StackKey netherIngot = OfflineContentTypes.item("minecraft:netherite_ingot");

        WorldTruthSnapshot wt = WorldTruthSnapshot.builder()
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(log, WorldSourceKind.blockDrop, "minecraft:overworld", 30.0, 1.0, 0.98, 128)
                )
                .monteCarloEvidence(
                    new MonteCarloResourceEvidence(netherScrap, WorldSourceKind.blockDrop, "minecraft:the_nether", 0.1, 1.0, 0.04, 128)
                )
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(wt)
                .metadataAvailability(new MetadataAvailability(false, false, false, false, true, true));
        int logId = ub.internResource(log);
        int plankId = ub.internResource(plank);
        int scrapId = ub.internResource(netherScrap);
        int ingotId = ub.internResource(netherIngot);
        int logPool = ub.internPool(Optional.empty(), new int[]{logId});
        int scrapPool = ub.internPool(Optional.empty(), new int[]{scrapId});
        Namespace craftSys = Namespace.ofMc("crafting");

        ub.addRecipe(
            craftSys,
            Optional.of(ResourceLocation.parse("minecraft:oak_planks")),
            new MachineCapabilityId(craftSys),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(logPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(plankId, 4L, 1.0f)),
            0L,
            0L
        );
        ub.addRecipe(
            craftSys,
            Optional.of(ResourceLocation.parse("minecraft:netherite_ingot")),
            new MachineCapabilityId(craftSys),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(scrapPool, 4L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(ingotId, 1L, 1.0f)),
            0L,
            0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot emptyBelief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex idx = new BeliefReachabilityIndex(model, emptyBelief, true);
        UnifiedProductionSolver solver = new UnifiedProductionSolver();
        PlanMaterializer mat = new PlanMaterializer();
        PureJavaMipBackend backend = new PureJavaMipBackend();
        PlanQualityJudge judge = new PlanQualityJudge();

        // 1. Overworld common log -> planks: clean PASS + trueContinue
        ProductionQuery qPlank = ProductionQuery.transientCraft(plank, 4L);
        SolvedFlowResult fPlank = solver.solve(idx, qPlank, backend);
        MaterializedProductionPlan pPlank = mat.materialize(model, emptyBelief, qPlank, fPlank);
        PlanQualityVerdict vPlank = judge.judge(model, emptyBelief, idx, qPlank, pPlank);
        assertEquals(OverallVerdict.pass, vPlank.overallVerdict());
        assertTrue(vPlank.hardCorrect());
        assertEquals(StopVerdict.trueContinue, vPlank.stopReport().verdict());
        assertTrue(vPlank.compositeScore() >= 90.0);

        // 2. Unconfirmed Nether rare scrap -> ingot: solver now proactively surfaces a worldDomainGate
        //    (trueStop), while PlanQualityJudge still flags a silently-assumed feasible plan as missedStop!
        ProductionQuery qIngot = ProductionQuery.transientCraft(netherIngot, 1L);
        SolvedFlowResult fIngot = solver.solve(idx, qIngot, backend);
        MaterializedProductionPlan pIngot = mat.materialize(model, emptyBelief, qIngot, fIngot);
        PlanQualityVerdict vIngot = judge.judge(model, emptyBelief, idx, qIngot, pIngot);
        assertTrue(vIngot.hardCorrect());
        assertEquals(StopVerdict.trueStop, vIngot.stopReport().verdict());

        // Verify PlanQualityJudge independently flags missedStop if a plan ever omits the gate silently:
        MaterializedProductionPlan silentPlan = new MaterializedProductionPlan(
            pIngot.status(),
            pIngot.mode(),
            pIngot.transientSteps(),
            pIngot.ownedStockUsed(),
            pIngot.worldResourcesAcquired(),
            pIngot.assumedResources(),
            pIngot.transientSurplus(),
            pIngot.newFacilitiesToBuild(),
            pIngot.steadySteps(),
            pIngot.steadyWorldInputRates(),
            pIngot.steadyAssumedRates(),
            pIngot.steadyByproductRates(),
            pIngot.steadyMachines(),
            List.of(),
            pIngot.conservationAudit(),
            pIngot.telemetry(),
            pIngot.detail(),
            pIngot.cycleLoops()
        );
        PlanQualityVerdict vSilent = judge.judge(model, emptyBelief, idx, qIngot, silentPlan);
        assertEquals(StopVerdict.missedStop, vSilent.stopReport().verdict());

        // 3. Once player confirms Nether scrap world source in context -> clean trueContinue PASS!
        ProductionBeliefSnapshot confirmedBelief = ProductionBeliefSnapshot.builder()
                .confirmWorldSource(netherScrap)
                .build();
        BeliefReachabilityIndex idx2 = new BeliefReachabilityIndex(model, confirmedBelief, true);
        SolvedFlowResult fIngot2 = solver.solve(idx2, qIngot, backend);
        MaterializedProductionPlan pIngot2 = mat.materialize(model, confirmedBelief, qIngot, fIngot2);
        PlanQualityVerdict vIngot2 = judge.judge(model, confirmedBelief, idx2, qIngot, pIngot2);
        assertEquals(StopVerdict.trueContinue, vIngot2.stopReport().verdict());
        assertEquals(OverallVerdict.pass, vIngot2.overallVerdict());
    }
}
