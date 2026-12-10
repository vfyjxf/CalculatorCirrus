package dev.vfyjxf.cirrus.production.refinement;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ResourceEquivalence;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.TagCoverage;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.judge.PlanExecutionVerifier;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.LiftedStepFamily;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.MixPolicy;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.ResourceDomain;
import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPass.RefinementContext;
import dev.vfyjxf.cirrus.production.session.ProductionPlanningService;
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
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cirrus.ui.workbench.flow.DagRichTooltips;
import dev.vfyjxf.cirrus.ui.workbench.flow.LedgerSorting;
import dev.vfyjxf.cirrus.ui.workbench.flow.StepNodeCardRenderer;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PreparationLedgerModel;
import dev.vfyjxf.cirrus.ui.workbench.layout.PreparationLedgerModel.AcquireRow;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MappingAndPolymorphicRefinementTest {

    private static final Namespace craftSys = Namespace.ofMc("crafting");
    private static final Namespace smeltSys = Namespace.ofMc("smelting");
    private static final MachineCapabilityId handCap = new MachineCapabilityId(craftSys);
    private static final TagKey<?> logsTag = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("minecraft", "logs"));
    private static final TagKey<?> planksTag = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("minecraft", "planks"));
    private static final TagKey<?> bedsTag = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("minecraft", "beds"));

    private static MaterializedProductionPlan solveAndRefine(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query
    ) {
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan raw = new PlanMaterializer().materialize(model, belief, query, flow);
        MaterializedProductionPlan refined = PlanRefinementPipeline.defaultPipeline().refine(
            new RefinementContext(model, index, query),
            raw
        );
        PlanVerificationReport report = new PlanExecutionVerifier().verify(model, belief, index, query, flow, refined);
        assertTrue(refined.isFeasible(), "Plan must be feasible: status=" + refined.status() + " detail=" + refined.detail() + " blockers=" + refined.blockerDecisions());
        assertTrue(report.passed(), "Verifier must pass refined plan: " + report.issues());
        return refined;
    }

    private static AnalyzedProductionModel buildWoodPackModel() {
        StackKey oakLog = OfflineContentTypes.item("minecraft:oak_log");
        StackKey spruceLog = OfflineContentTypes.item("minecraft:spruce_log");
        StackKey birchLog = OfflineContentTypes.item("minecraft:birch_log");
        StackKey cinnamonLog = OfflineContentTypes.item("croptopia:cinnamon_log");
        StackKey bambooBlock = OfflineContentTypes.item("minecraft:bamboo_block");

        StackKey oakPlanks = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey sprucePlanks = OfflineContentTypes.item("minecraft:spruce_planks");
        StackKey birchPlanks = OfflineContentTypes.item("minecraft:birch_planks");
        StackKey bambooPlanks = OfflineContentTypes.item("minecraft:bamboo_planks");

        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey charcoal = OfflineContentTypes.item("minecraft:charcoal");
        StackKey oakDoor = OfflineContentTypes.item("minecraft:oak_door");
        StackKey doorBundle = OfflineContentTypes.item("test:door_and_stick_kit");

        WorldTruthSnapshot wt = WorldTruthSnapshot.builder()
                .worldSource(oakLog, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(spruceLog, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(birchLog, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(cinnamonLog, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(bambooBlock, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(wt)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int oakLogId = ub.internResource(oakLog);
        int spruceLogId = ub.internResource(spruceLog);
        int birchLogId = ub.internResource(birchLog);
        int cinnamonLogId = ub.internResource(cinnamonLog);
        int bambooBlockId = ub.internResource(bambooBlock);

        int oakPlanksId = ub.internResource(oakPlanks);
        int sprucePlanksId = ub.internResource(sprucePlanks);
        int birchPlanksId = ub.internResource(birchPlanks);
        int bambooPlanksId = ub.internResource(bambooPlanks);

        int stickId = ub.internResource(stick);
        int charcoalId = ub.internResource(charcoal);
        int oakDoorId = ub.internResource(oakDoor);
        int doorBundleId = ub.internResource(doorBundle);

        int allLogsPool = ub.internPool(
            Optional.of(logsTag),
            new int[]{oakLogId, spruceLogId, birchLogId, cinnamonLogId}
        );
        int allPlanksPool = ub.internPool(
            Optional.of(planksTag),
            new int[]{oakPlanksId, sprucePlanksId, birchPlanksId, bambooPlanksId}
        );

        // 1 -> 4 log to planks (cinnamon_log intentionally has NO plank recipe!).
        addHandCraft(ub, "minecraft:oak_planks", ub.internSingletonPool(oakLogId), 1L, oakPlanksId, 4L);
        addHandCraft(ub, "minecraft:spruce_planks", ub.internSingletonPool(spruceLogId), 1L, sprucePlanksId, 4L);
        addHandCraft(ub, "minecraft:birch_planks", ub.internSingletonPool(birchLogId), 1L, birchPlanksId, 4L);
        // 1 -> 2 bamboo_block to bamboo_planks (different ratio!).
        addHandCraft(ub, "minecraft:bamboo_planks", ub.internSingletonPool(bambooBlockId), 1L, bambooPlanksId, 2L);

        // Rule-1 consumer of #minecraft:planks.
        addHandCraft(ub, "minecraft:stick", allPlanksPool, 2L, stickId, 4L);
        // Rule-1 consumer of #minecraft:logs (includes cinnamon_log too!).
        ub.addRecipe(
            smeltSys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("minecraft", "charcoal")),
            handCap,
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            0.95,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(allLogsPool, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(charcoalId, 1L, 1.0f)),
            200L,
            0L
        );
        // Concrete-only consumer of oak_planks.
        addHandCraft(ub, "minecraft:oak_door", ub.internSingletonPool(oakPlanksId), 6L, oakDoorId, 3L);
        // Combined target requiring BOTH stick and oak_door.
        ub.addRecipe(
            craftSys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "door_and_stick_kit")),
            handCap,
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(
                new ConsumedInputSlot(ub.internSingletonPool(oakDoorId), 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internSingletonPool(stickId), 2L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(doorBundleId, 1L, 1.0f)),
            1L,
            0L
        );

        return AnalyzedProductionModel.analyze(ub.build());
    }

    @Test
    void anyLogToAnyPlankToStickExcludesCinnamonLogAndBambooRatioAndLabelsTagHonestly() {
        AnalyzedProductionModel model = buildWoodPackModel();
        assertTrue(model.mappingCatalog().mappingCount() >= 1, "Compile-time catalog must extract log->plank mapping");

        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey oakLog = OfflineContentTypes.item("minecraft:oak_log");
        StackKey spruceLog = OfflineContentTypes.item("minecraft:spruce_log");
        StackKey birchLog = OfflineContentTypes.item("minecraft:birch_log");
        StackKey cinnamonLog = OfflineContentTypes.item("croptopia:cinnamon_log");
        StackKey bambooBlock = OfflineContentTypes.item("minecraft:bamboo_block");

        MaterializedProductionPlan plan = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(stick, 16L)
        );
        PlanPolymorphismOverlay overlay = plan.polymorphismOverlay();
        assertFalse(overlay.isEmpty(), "Refinement must generalize log -> plank -> stick");
        assertEquals(
            1,
            overlay.terminalAcquireDomains().size(),
            "steps=" + plan.transientSteps() + " world=" + plan.worldResourcesAcquired()
                    + " assumed=" + plan.assumedResources() + " slots=" + overlay.stepInputSlotDomains()
        );

        ResourceDomain logDom = overlay.terminalAcquireDomains().values().iterator().next();
        assertEquals(MixPolicy.mixable, logDom.mixPolicy());
        assertEquals(3, logDom.acceptedMembers().size(), "Only the 3 logs with 1->4 plank recipes belong in domain");
        assertTrue(logDom.acceptedMembers().containsAll(List.of(oakLog, spruceLog, birchLog)));
        assertFalse(logDom.acceptedMembers().contains(cinnamonLog), "Log without plank recipe must NEVER enter domain");
        assertFalse(logDom.acceptedMembers().contains(bambooBlock), "1->2 bamboo must NOT mix into 1->4 log domain");

        TagCoverage cov = logDom.tagCoverage();
        assertNotNull(cov, "Tag coverage summary should match #minecraft:logs");
        assertEquals(logsTag, cov.tag());
        assertEquals(3, cov.matchedInTag());
        assertEquals(4, cov.totalInTag());
        assertFalse(cov.exactCover(), "3/4 coverage must NOT claim exactCover=true");

        assertEquals(1, overlay.liftedSteps().size(), "Middle plank step must be lifted into family");
        LiftedStepFamily liftedPlank = overlay.liftedSteps().values().iterator().next();
        assertEquals(3, liftedPlank.familySize());
        assertEquals(3, liftedPlank.outputDomain().acceptedMembers().size());
    }

    @Test
    void directTagTerminalCharcoalIncludesAllFourLogsAsExactTagCover() {
        AnalyzedProductionModel model = buildWoodPackModel();
        StackKey charcoal = OfflineContentTypes.item("minecraft:charcoal");
        StackKey cinnamonLog = OfflineContentTypes.item("croptopia:cinnamon_log");

        MaterializedProductionPlan plan = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(charcoal, 4L)
        );
        PlanPolymorphismOverlay overlay = plan.polymorphismOverlay();
        assertEquals(
            1,
            overlay.terminalAcquireDomains().size(),
            "steps=" + plan.transientSteps() + " world=" + plan.worldResourcesAcquired()
                    + " assumed=" + plan.assumedResources() + " slots=" + overlay.stepInputSlotDomains()
        );
        ResourceDomain dom = overlay.terminalAcquireDomains().values().iterator().next();
        assertEquals(4, dom.acceptedMembers().size(), "Charcoal accepts all 4 logs directly");
        assertTrue(dom.acceptedMembers().contains(cinnamonLog));
        assertNotNull(dom.tagCoverage());
        assertTrue(dom.tagCoverage().exactCover(), "All 4/4 members of #minecraft:logs are valid for charcoal");
    }

    @Test
    void explicitConcreteTargetAndMixedConcreteConsumerStayConcrete() {
        AnalyzedProductionModel model = buildWoodPackModel();
        StackKey oakPlanks = OfflineContentTypes.item("minecraft:oak_planks");
        MaterializedProductionPlan directPlank = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(oakPlanks, 4L)
        );
        assertTrue(
            directPlank.polymorphismOverlay().liftedSteps().isEmpty(),
            "Explicitly requested oak_planks target must NOT be lifted"
        );
        assertTrue(
            directPlank.polymorphismOverlay().terminalAcquireDomains().isEmpty(),
            "oak_planks only accepts oak_log here, so terminal stays concrete"
        );

        StackKey doorBundle = OfflineContentTypes.item("test:door_and_stick_kit");
        MaterializedProductionPlan mixedPlan = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(doorBundle, 1L)
        );
        assertTrue(
            mixedPlan.polymorphismOverlay().liftedSteps().isEmpty(),
            "Shared oak_planks feeding both stick (#planks) and oak_door (oak_planks) must intersect to concrete oak_planks"
        );
    }

    @Test
    void multiHopTaglessPullbackChainGeneralizesWithoutAnyTags() {
        StackKey rawA = OfflineContentTypes.item("mod:raw_a");
        StackKey rawB = OfflineContentTypes.item("mod:raw_b");
        StackKey rawC = OfflineContentTypes.item("mod:raw_c");
        StackKey crushedA = OfflineContentTypes.item("mod:crushed_a");
        StackKey crushedB = OfflineContentTypes.item("mod:crushed_b");
        StackKey crushedC = OfflineContentTypes.item("mod:crushed_c");
        StackKey ingotA = OfflineContentTypes.item("mod:ingot_a");
        StackKey ingotB = OfflineContentTypes.item("mod:ingot_b");
        StackKey ingotC = OfflineContentTypes.item("mod:ingot_c");
        StackKey alloy = OfflineContentTypes.item("mod:generic_alloy");

        WorldTruthSnapshot wt = WorldTruthSnapshot.builder()
                .worldSource(rawA, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(rawB, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(rawC, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(wt)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int rA = ub.internResource(rawA);
        int rB = ub.internResource(rawB);
        int rC = ub.internResource(rawC);
        int cA = ub.internResource(crushedA);
        int cB = ub.internResource(crushedB);
        int cC = ub.internResource(crushedC);
        int iA = ub.internResource(ingotA);
        int iB = ub.internResource(ingotB);
        int iC = ub.internResource(ingotC);
        int al = ub.internResource(alloy);

        // Anonymous consumer pool with NO TagKey at all!
        int anonIngotPool = ub.internPool(Optional.empty(), new int[]{iA, iB, iC});

        // 3-hop chain: raw -> 2 crushed (no tag, no hub!) -> 1 ingot -> alloy.
        addHandCraft(ub, "mod:crush_a", ub.internSingletonPool(rA), 1L, cA, 2L);
        addHandCraft(ub, "mod:crush_b", ub.internSingletonPool(rB), 1L, cB, 2L);
        addHandCraft(ub, "mod:crush_c", ub.internSingletonPool(rC), 1L, cC, 2L);

        addHandCraft(ub, "mod:smelt_a", ub.internSingletonPool(cA), 1L, iA, 1L);
        addHandCraft(ub, "mod:smelt_b", ub.internSingletonPool(cB), 1L, iB, 1L);
        addHandCraft(ub, "mod:smelt_c", ub.internSingletonPool(cC), 1L, iC, 1L);

        addHandCraft(ub, "mod:generic_alloy", anonIngotPool, 2L, al, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());

        assertTrue(
            model.mappingCatalog().mappingCount() >= 2,
            "Pullback closure must discover both crushed->ingot (depth 0) and raw->crushed (depth 1)"
        );

        MaterializedProductionPlan plan = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(alloy, 1L)
        );
        PlanPolymorphismOverlay overlay = plan.polymorphismOverlay();
        assertEquals(2, overlay.liftedSteps().size(), "Both intermediate hops must be lifted");
        assertEquals(
            1,
            overlay.terminalAcquireDomains().size(),
            "steps=" + plan.transientSteps() + " world=" + plan.worldResourcesAcquired()
                    + " assumed=" + plan.assumedResources() + " slots=" + overlay.stepInputSlotDomains()
        );
        ResourceDomain rawDom = overlay.terminalAcquireDomains().values().iterator().next();
        assertNull(rawDom.tagCoverage(), "Tagless domain must remain honest anonymous set");
        assertEquals(3, rawDom.acceptedMembers().size());
        assertTrue(rawDom.acceptedMembers().containsAll(List.of(rawA, rawB, rawC)));
    }

    @Test
    void multiUnitBatchAxisMarksUniformPerBatchWhileAuxiliaryRemainsMixable() {
        StackKey whiteWool = OfflineContentTypes.item("minecraft:white_wool");
        StackKey redWool = OfflineContentTypes.item("minecraft:red_wool");
        StackKey blueWool = OfflineContentTypes.item("minecraft:blue_wool");
        StackKey oakPlanks = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey sprucePlanks = OfflineContentTypes.item("minecraft:spruce_planks");
        StackKey whiteBed = OfflineContentTypes.item("minecraft:white_bed");
        StackKey redBed = OfflineContentTypes.item("minecraft:red_bed");
        StackKey blueBed = OfflineContentTypes.item("minecraft:blue_bed");
        StackKey campKit = OfflineContentTypes.item("test:camp_kit");

        WorldTruthSnapshot wt = WorldTruthSnapshot.builder()
                .worldSource(whiteWool, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(redWool, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(blueWool, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(oakPlanks, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(sprucePlanks, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(wt)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int wW = ub.internResource(whiteWool);
        int rW = ub.internResource(redWool);
        int bW = ub.internResource(blueWool);
        int oP = ub.internResource(oakPlanks);
        int sP = ub.internResource(sprucePlanks);
        int wB = ub.internResource(whiteBed);
        int rB = ub.internResource(redBed);
        int bB = ub.internResource(blueBed);
        int kit = ub.internResource(campKit);

        int plankPool = ub.internPool(Optional.of(planksTag), new int[]{oP, sP});
        int bedPool = ub.internPool(Optional.of(bedsTag), new int[]{wB, rB, bB});

        addBedRecipe(ub, "minecraft:white_bed", ub.internSingletonPool(wW), plankPool, wB);
        addBedRecipe(ub, "minecraft:red_bed", ub.internSingletonPool(rW), plankPool, rB);
        addBedRecipe(ub, "minecraft:blue_bed", ub.internSingletonPool(bW), plankPool, bB);
        addHandCraft(ub, "test:camp_kit", bedPool, 1L, kit, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());

        MaterializedProductionPlan plan = solveAndRefine(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(campKit, 1L)
        );
        PlanPolymorphismOverlay overlay = plan.polymorphismOverlay();
        ResourceDomain woolDom = overlay.terminalAcquireDomains().values().stream()
                .filter(d -> d.acceptedMembers().contains(whiteWool))
                .findFirst()
                .orElse(null);
        assertNotNull(woolDom, "Wool terminal should generalize across 3 colors");
        assertEquals(3, woolDom.acceptedMembers().size());
        assertEquals(MixPolicy.uniformPerBatch, woolDom.mixPolicy(), "3 wool per bed must be uniformPerBatch");

        ResourceDomain plankDom = overlay.terminalAcquireDomains().values().stream()
                .filter(d -> d.acceptedMembers().contains(oakPlanks))
                .findFirst()
                .orElse(null);
        assertNotNull(plankDom, "Auxiliary planks should still generalize");
        assertEquals(MixPolicy.mixable, plankDom.mixPolicy(), "Auxiliary #planks slot remains mixable");
    }

    @Test
    void verifierRejectsTamperedOverlayContainingInvalidLogMember() {
        AnalyzedProductionModel model = buildWoodPackModel();
        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey cinnamonLog = OfflineContentTypes.item("croptopia:cinnamon_log");
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        ProductionQuery query = ProductionQuery.transientCraft(stick, 16L);
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan refined = PlanRefinementPipeline.defaultPipeline().refine(
            new RefinementContext(model, index, query),
            new PlanMaterializer().materialize(model, belief, query, flow)
        );

        // Tamper: inject cinnamon_log (which has NO plank recipe!) into the terminal acquire domain.
        PlanPolymorphismOverlay orig = refined.polymorphismOverlay();
        Map.Entry<StackKey, ResourceDomain> entry = orig.terminalAcquireDomains().entrySet().iterator().next();
        List<StackKey> tamperedMembers = new ArrayList<>(entry.getValue().acceptedMembers());
        tamperedMembers.add(cinnamonLog);
        ResourceDomain tamperedDom = new ResourceDomain(
            entry.getKey(),
            tamperedMembers,
            entry.getValue().tagCoverage(),
            MixPolicy.mixable
        );
        MaterializedProductionPlan tampered = refined.withPolymorphismOverlay(
            new PlanPolymorphismOverlay(
                Map.of(entry.getKey(), tamperedDom),
                orig.stepInputSlotDomains(),
                orig.liftedSteps()
            )
        );

        PlanVerificationReport report = new PlanExecutionVerifier().verify(model, belief, index, query, flow, tampered);
        assertFalse(report.passed(), "Verifier must catch tampered illegal member in terminal domain");
        assertTrue(
            report.issues().stream().anyMatch(i -> "POLYMORPHISM_CONSUMER_MISMATCH".equals(i.code())),
            "Expected POLYMORPHISM_CONSUMER_MISMATCH, got " + report.issues()
        );
    }

    @Test
    void serviceAndPreparationLedgerPoolStockAcrossEquivalentLogsAndExcludeCinnamon() {
        AnalyzedProductionModel model = buildWoodPackModel();
        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey spruceLog = OfflineContentTypes.item("minecraft:spruce_log");
        StackKey birchLog = OfflineContentTypes.item("minecraft:birch_log");
        StackKey cinnamonLog = OfflineContentTypes.item("croptopia:cinnamon_log");

        ProductionPlanningService service = new ProductionPlanningService(model, new ProductionBeliefStore());
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            (res, amt, prog) -> Optional.empty(),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningResult result = service.planOnce(
            new PlanningRequest(
                List.of(new TargetDemand(stick, 16L)),
                ctx,
                PlanningProfile.defaultBalanced(),
                new PlanningBudget(Duration.ofSeconds(1), Duration.ofSeconds(3), 500, 1000, 3, 5, true, true)
            )
        );
        assertFalse(result.paretoPlans().isEmpty());
        ProductionPlan plan = result.paretoPlans().getFirst();

        AcquireStep logAcquire = null;
        CraftStep plankCraft = null;
        for (PlanStep step : plan.steps()) {
            if (step instanceof AcquireStep acq && acq.equivalence().isPresent()) {
                logAcquire = acq;
            } else if (step instanceof CraftStep cs && cs.outputEquivalence().isPresent()) {
                plankCraft = cs;
            }
        }
        assertNotNull(logAcquire, "ProductionPlan must expose AcquireStep with ResourceEquivalence");
        assertNotNull(plankCraft, "ProductionPlan must expose lifted CraftStep outputEquivalence");
        ResourceEquivalence eq = logAcquire.equivalence().orElseThrow();
        assertEquals(3, eq.acceptedMembers().size());
        assertEquals("#minecraft:logs (3/4)", eq.formatDisplayLabel());

        // Player carries 1 spruce_log + 1 birch_log + 10 cinnamon_log in inventory:
        // only spruce_log + birch_log (= 2) should count toward the 2 needed logs!
        InventorySnapshot inv = new InventorySnapshot(
            new StockLedger(Map.of(spruceLog, 1L, birchLog, 1L, cinnamonLog, 10L)),
            StockLedger.empty
        );
        PreparationLedgerModel ledger = PreparationLedgerModel.build(
            plan,
            inv,
            PreparationLedgerModel.LedgerSortKey.missingFirst,
            true,
            "#minecraft:logs"
        );
        assertEquals(1, ledger.acquireRows().size(), "Search by tag label must find generalized row");
        AcquireRow row = ledger.acquireRows().getFirst();
        assertEquals(2L, row.neededAmount());
        assertEquals(2L, row.availableStock(), "Pool stock must sum spruce(1)+birch(1) and IGNORE cinnamon(10)");
        assertEquals(0L, row.shortfall());
        assertEquals(2L, LedgerSorting.effectiveAvailable(row, inv));

        // Verify DAG card visuals & tooltip title/equivalence metadata reflect the generalized nodes.
        StepNodeCardRenderer.StepVisuals acqVisuals = StepNodeCardRenderer.resolve(logAcquire, null, null, false);
        assertNotNull(acqVisuals.outputEquivalence());
        assertTrue(eq.acceptedMembers().contains(acqVisuals.displayedPrimaryOutput()));
        DagNodeBox acqBox = new DagNodeBox(
            logAcquire.stepId(),
            logAcquire,
            0,
            0,
            null,
            0f,
            0f,
            140f,
            48f,
            false,
            List.of(),
            DagNodeBox.DiffStatus.kept
        );
        String acqTitle = StepNodeCardRenderer.titleOf(acqBox, acqVisuals, null).getString();
        assertTrue(acqTitle.contains("#minecraft:logs") || acqTitle.contains("equiv_any_tag"), "Got: " + acqTitle);
        String tipTitle = DagRichTooltips.stepTitle(logAcquire, acqVisuals, null).getString();
        assertTrue(tipTitle.contains("#minecraft:logs") || tipTitle.contains("equiv_any_tag"), "Got: " + tipTitle);

        StepNodeCardRenderer.StepVisuals craftVisuals = StepNodeCardRenderer.resolve(plankCraft, null, null, false);
        assertNotNull(craftVisuals.outputEquivalence());
        assertEquals(3, craftVisuals.outputEquivalence().acceptedMembers().size());
    }

    private static void addHandCraft(
        RecipeUniverse.Builder ub,
        String id,
        int inPool,
        long inAmt,
        int outRes,
        long outAmt
    ) {
        ub.addRecipe(
            craftSys,
            Optional.of(ResourceLocation.parse(id)),
            handCap,
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(inPool, inAmt, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(outRes, outAmt, 1.0f)),
            1L,
            0L
        );
    }

    private static void addBedRecipe(
        RecipeUniverse.Builder ub,
        String id,
        int woolPool,
        int plankPool,
        int outRes
    ) {
        ub.addRecipe(
            craftSys,
            Optional.of(ResourceLocation.parse(id)),
            handCap,
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(
                new ConsumedInputSlot(woolPool, 3L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(plankPool, 3L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(outRes, 1L, 1.0f)),
            1L,
            0L
        );
    }
}
