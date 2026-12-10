package dev.vfyjxf.cirrus.production.judge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.PlanningMode;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.BranchKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanExecutionVerifierTest {

    private static final Namespace craftSys = Namespace.ofMc("crafting");
    private static final Namespace smeltSys = Namespace.ofMc("smelting");
    private static final SolveTelemetry dummyTelemetry = new SolveTelemetry(
        "test", 100L, 10L, 0L, 10L, 10L, 2, 2, 0, 0, 0, 1, 1, 0, 0, 0.0
    );
    private static final ConservationAudit exactAudit = new ConservationAudit(true, 0L, true, 0.0, 2, 0);

    private static MaterializedProductionPlan makePlan(
        List<TransientStep> steps,
        Map<StackKey, Long> stockUsed,
        Map<StackKey, Long> worldAcq,
        Map<StackKey, Long> assumed,
        Map<StackKey, Long> surplus,
        List<StackKey> newFacs,
        List<BlockerDecision> blockers,
        List<MaterializedCycleLoop> loops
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
            "",
            loops
        );
    }

    @Test
    void cleanSolvedDagWithMachineAndContainerReturnPassesAllStages() {
        StackKey cobble = OfflineContentTypes.item("minecraft:cobblestone");
        StackKey rawIron = OfflineContentTypes.item("minecraft:raw_iron");
        StackKey ironIngot = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey furnace = OfflineContentTypes.item("minecraft:furnace");
        StackKey bucket = OfflineContentTypes.item("minecraft:bucket");
        StackKey milkBucket = OfflineContentTypes.item("minecraft:milk_bucket");
        StackKey cake = OfflineContentTypes.item("minecraft:cake");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(cobble, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawIron, WorldSourceKind.blockDrop, 2.0, false)
                            .worldSource(milkBucket, WorldSourceKind.blockDrop, 2.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int cId = ub.internResource(cobble);
        int riId = ub.internResource(rawIron);
        int iiId = ub.internResource(ironIngot);
        int fId = ub.internResource(furnace);
        int bId = ub.internResource(bucket);
        int mbId = ub.internResource(milkBucket);
        int cakeId = ub.internResource(cake);

        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:furnace")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{cId}), 8L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(fId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            smeltSys, Optional.of(ResourceLocation.parse("minecraft:iron_ingot")), new MachineCapabilityId(smeltSys),
            List.of(OfflineContentTypes.machine(furnace)), false, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{riId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(iiId, 1L, 1.0f)), 200L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:cake")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{iiId}), 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{mbId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(new ContainerReturnSlot(bId, 1L)),
            List.of(),
            List.of(new ProducedOutputSlot(cakeId, 1L, 1.0f)),
            0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(cake, 1L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);

        PlanVerificationReport report = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);
        assertTrue(report.passed(), "Expected clean plan to pass, got issues: " + report.issues());
        assertTrue(report.recipeMatchOk());
        assertTrue(report.forwardReplayOk());
        assertTrue(report.reverseTraceOk());
        assertTrue(report.solverEquivalenceOk());
        assertTrue(report.sanityOk());
    }

    @Test
    void detectsCausalUnderflowAndUnreadyFacilityDespiteZeroStaticNetSum() {
        StackKey cobble = OfflineContentTypes.item("minecraft:cobblestone");
        StackKey rawIron = OfflineContentTypes.item("minecraft:raw_iron");
        StackKey ironIngot = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey furnace = OfflineContentTypes.item("minecraft:furnace");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(cobble, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawIron, WorldSourceKind.blockDrop, 2.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int cId = ub.internResource(cobble);
        int riId = ub.internResource(rawIron);
        int iiId = ub.internResource(ironIngot);
        int fId = ub.internResource(furnace);
        int rFurn = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:furnace")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{cId}), 8L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(fId, 1L, 1.0f)), 0L, 0L
        );
        int rIron = ub.addRecipe(
            smeltSys, Optional.of(ResourceLocation.parse("minecraft:iron_ingot")), new MachineCapabilityId(smeltSys),
            List.of(OfflineContentTypes.machine(furnace)), false, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{riId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(iiId, 1L, 1.0f)), 200L, 0L
        );
        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(ironIngot, 1L);

        // Reversed order: smelts iron BEFORE crafting the furnace -> static sum == 0, forward replay MUST FAIL!
        MaterializedProductionPlan badOrder = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(rIron).key(), smeltSys, 1L, Map.of(rawIron, 1L), Map.of(ironIngot, 1L), furnace, false),
                new TransientStep(uni.recipeOf(rFurn).key(), craftSys, 1L, Map.of(cobble, 8L), Map.of(furnace, 1L), null, false)
            ),
            Map.of(),
            Map.of(cobble, 8L, rawIron, 1L),
            Map.of(),
            Map.of(),
            List.of(furnace),
            List.of(),
            List.of()
        );

        PlanVerificationReport report = new PlanExecutionVerifier().verify(model, belief, index, query, null, badOrder);
        assertFalse(report.passed());
        assertFalse(report.forwardReplayOk());
        assertTrue(report.hasIssueCode("FACILITY_NOT_READY_BEFORE_USE"), "Issues: " + report.issues());
    }

    @Test
    void detectsRecipeTamperingIllegalWorldSourceDeadSubtreeAndOverBatch() {
        StackKey log = OfflineContentTypes.item("minecraft:oak_log");
        StackKey plank = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey stick = OfflineContentTypes.item("minecraft:stick");
        StackKey deadJunk = OfflineContentTypes.item("minecraft:bowl");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(log, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int lId = ub.internResource(log);
        int pId = ub.internResource(plank);
        int sId = ub.internResource(stick);
        int jId = ub.internResource(deadJunk);
        int rPlank = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:planks")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{lId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(pId, 4L, 1.0f)), 0L, 0L
        );
        int rStick = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:stick")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{pId}), 2L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(sId, 4L, 1.0f)), 0L, 0L
        );
        int rBowl = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:bowl")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{pId}), 3L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(jId, 4L, 1.0f)), 0L, 0L
        );
        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(stick, 1L);

        // 1. Illegal world acquire of craftable planks + dead bowl step + massive over-batching of planks (10 batches -> 40 planks)
        MaterializedProductionPlan corrupt = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(rPlank).key(), craftSys, 10L, Map.of(log, 10L), Map.of(plank, 40L), null, false),
                new TransientStep(uni.recipeOf(rBowl).key(), craftSys, 1L, Map.of(plank, 3L), Map.of(deadJunk, 4L), null, false),
                new TransientStep(uni.recipeOf(rStick).key(), craftSys, 1L, Map.of(plank, 2L), Map.of(stick, 4L), null, false)
            ),
            Map.of(),
            Map.of(log, 10L, plank, 1L),
            Map.of(),
            Map.of(plank, 36L, deadJunk, 4L, stick, 3L),
            List.of(),
            List.of(),
            List.of()
        );

        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, null, corrupt);
        assertFalse(rep.passed());
        assertTrue(rep.hasIssueCode("ILLEGAL_WORLD_ACQUIRE"), "Issues: " + rep.issues());
        assertTrue(rep.hasIssueCode("REVERSE_DEAD_STEP"), "Issues: " + rep.issues());
        assertTrue(rep.hasIssueCode("OVER_BATCHED_STEP"), "Issues: " + rep.issues());

        // 2. Tampered output stoichiometry (claims 10 sticks from 1 batch instead of 4)
        MaterializedProductionPlan tampered = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(rPlank).key(), craftSys, 1L, Map.of(log, 1L), Map.of(plank, 4L), null, false),
                new TransientStep(uni.recipeOf(rStick).key(), craftSys, 1L, Map.of(plank, 2L), Map.of(stick, 10L), null, false)
            ),
            Map.of(),
            Map.of(log, 1L),
            Map.of(),
            Map.of(plank, 2L, stick, 9L),
            List.of(),
            List.of(),
            List.of()
        );
        PlanVerificationReport rep2 = new PlanExecutionVerifier().verify(model, belief, index, query, null, tampered);
        assertFalse(rep2.recipeMatchOk());
        assertTrue(rep2.hasIssueCode("OUTPUT_STOICHIOMETRY_MISMATCH"), "Issues: " + rep2.issues());
    }

    @Test
    void validatesSeededCycleLoopAndCatchesUnbootstrappedFakeCycle() {
        StackKey feed = OfflineContentTypes.item("test:feed");
        StackKey seed = OfflineContentTypes.item("test:seed");
        StackKey mid = OfflineContentTypes.item("test:mid");
        StackKey prod = OfflineContentTypes.item("test:product");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(feed, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int fId = ub.internResource(feed);
        int sId = ub.internResource(seed);
        int mId = ub.internResource(mid);
        int pId = ub.internResource(prod);

        int r1 = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("test:step1")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{sId}), 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{fId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(mId, 1L, 1.0f)), 0L, 0L
        );
        int r2 = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("test:step2")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{mId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(),
            List.of(new ProducedOutputSlot(sId, 1L, 1.0f), new ProducedOutputSlot(pId, 1L, 1.0f)),
            0L, 0L
        );
        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionBeliefSnapshot seededBelief = ProductionBeliefSnapshot.builder().addOwnedStock(seed, 1L).build();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, seededBelief, true);
        ProductionQuery query = ProductionQuery.transientCraft(prod, 3L);

        // Valid 3-round loop bootstrapped by 1 owned seed.
        MaterializedProductionPlan validLoop = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(r1).key(), craftSys, 3L, Map.of(seed, 3L, feed, 3L), Map.of(mid, 3L), null, false),
                new TransientStep(uni.recipeOf(r2).key(), craftSys, 3L, Map.of(mid, 3L), Map.of(seed, 3L, prod, 3L), null, false)
            ),
            Map.of(seed, 1L),
            Map.of(feed, 3L),
            Map.of(),
            Map.of(seed, 1L),
            List.of(),
            List.of(),
            List.of(new MaterializedCycleLoop(List.of(0, 1), Map.of(seed, 1L)))
        );
        PlanVerificationReport okRep = new PlanExecutionVerifier().verify(model, seededBelief, index, query, null, validLoop);
        assertTrue(okRep.passed(), "Expected seeded loop to pass, got: " + okRep.issues());

        // Fake loop with 0 seed: static net sum of seed is still 0 (3 - 3), but forward Petri-Net replay MUST FAIL!
        MaterializedProductionPlan fakeLoop = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(r1).key(), craftSys, 3L, Map.of(seed, 3L, feed, 3L), Map.of(mid, 3L), null, false),
                new TransientStep(uni.recipeOf(r2).key(), craftSys, 3L, Map.of(mid, 3L), Map.of(seed, 3L, prod, 3L), null, false)
            ),
            Map.of(),
            Map.of(feed, 3L),
            Map.of(),
            Map.of(),
            List.of(),
            List.of(),
            List.of(new MaterializedCycleLoop(List.of(0, 1), Map.of(seed, 1L)))
        );
        PlanVerificationReport badRep = new PlanExecutionVerifier().verify(
            model, ProductionBeliefSnapshot.empty(), null, query, null, fakeLoop
        );
        assertFalse(badRep.passed());
        assertTrue(badRep.hasIssueCode("CYCLE_STALLED_MISSING_SEED"), "Issues: " + badRep.issues());
    }

    @Test
    void detectsSolverEquivalenceDriftAndSanityWarnings() {
        StackKey raw = OfflineContentTypes.item("minecraft:cobblestone");
        StackKey giant = OfflineContentTypes.item("twilightforest:giant_cobblestone");
        StackKey slab = OfflineContentTypes.item("minecraft:cobblestone_slab");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(raw, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(giant, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int rawId = ub.internResource(raw);
        int giantId = ub.internResource(giant);
        int slabId = ub.internResource(slab);
        int rUnpack = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("twilightforest:giant_to_cobble")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(Namespace.parse("calculator_cirrus:variant_swap")), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{giantId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(rawId, 64L, 1.0f)), 0L, 0L
        );
        int rSlab = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:cobblestone_slab")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{rawId}), 3L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(slabId, 6L, 1.0f)), 0L, 0L
        );
        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        QuotientGraph qg = model.quotientGraph();
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(slab, 6L);

        // Construct a flow that ran 1 batch of slab (from direct raw), while plan inflated to 100 batches of unpack!
        int qSlabRid = qg.producersOfClass(qg.classIdOfResource(slabId))[0];
        SolvedFlowResult flow = new SolvedFlowResult(
            SolvedFlowResult.Status.optimal,
            3.0,
            Map.of(new BranchKey(qSlabRid, 0), 1.0),
            Map.of(),
            Map.of(),
            Map.of(qg.classIdOfResource(rawId), 3.0),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Set.of(),
            List.of(),
            dummyTelemetry,
            ""
        );

        BlockerDecision misclassified = new BlockerDecision(
            "fac:minecraft:cobblestone",
            BlockerKind.unownedFacilityChain,
            List.of(raw),
            null,
            3.0,
            "Misclassified consumable"
        );
        MaterializedProductionPlan driftedPlan = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(rUnpack).key(), craftSys, 1L, Map.of(giant, 1L), Map.of(raw, 64L), null, false),
                new TransientStep(uni.recipeOf(rSlab).key(), craftSys, 1L, Map.of(raw, 3L), Map.of(slab, 6L), null, false)
            ),
            Map.of(),
            Map.of(giant, 1L),
            Map.of(),
            Map.of(raw, 61L),
            List.of(),
            List.of(misclassified),
            List.of()
        );

        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, driftedPlan);
        assertFalse(rep.passed());
        assertFalse(rep.solverEquivalenceOk());
        assertTrue(rep.hasIssueCode("PHANTOM_MATERIALIZED_BRANCH"), "Issues: " + rep.issues());
        assertFalse(rep.sanityOk());
        assertTrue(rep.hasIssueCode("UNSTOCKED_VARIANT_OR_RECYCLING"), "Issues: " + rep.issues());
        assertTrue(rep.hasIssueCode("BULK_UNPACK_ARBITRAGE"), "Issues: " + rep.issues());
        assertTrue(rep.hasIssueCode("CONSUMABLE_CLASSIFIED_AS_FACILITY"), "Issues: " + rep.issues());
    }

    @Test
    void variantSwapAndRecyclingBlockedWithoutStockButDecorativeTargetStaysCraftable() {
        StackKey rawOre = OfflineContentTypes.item("minecraft:raw_iron");
        StackKey ironIngot = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey oldSword = OfflineContentTypes.item("minecraft:iron_sword");
        StackKey decorBlock = OfflineContentTypes.item("testmod:decor_iron_block");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawOre, WorldSourceKind.blockDrop, 2.0, false)
                            .worldSource(oldSword, WorldSourceKind.blockDrop, 0.5, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int rawId = ub.internResource(rawOre);
        int ingotId = ub.internResource(ironIngot);
        int swordId = ub.internResource(oldSword);
        int decorId = ub.internResource(decorBlock);

        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:smelt_iron")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{rawId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(ingotId, 1L, 1.0f)), 0L, 0L
        );
        int recycleRid = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:recycle_sword")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(Namespace.parse("calculator_cirrus:recycling")), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{swordId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(ingotId, 1L, 1.0f)), 0L, 0L
        );
        int decorRid = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:decor_variant")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(Namespace.parse("calculator_cirrus:variant_swap")), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{ingotId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(decorId, 1L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        QuotientGraph qg = model.quotientGraph();
        int recycleQrid = -1;
        int decorQrid = -1;
        for (int qrid = 0; qrid < qg.recipeCount(); qrid++) {
            for (var br : qg.recipeOf(qrid).branches()) {
                if (br.universeRecipeId() == recycleRid) {
                    recycleQrid = qrid;
                }
                if (br.universeRecipeId() == decorRid) {
                    decorQrid = qrid;
                }
            }
        }
        assertTrue(model.creationValues().isSalvageRecipe(recycleQrid), "Recycling with independent core producer must be salvage");
        assertFalse(model.creationValues().isSalvageRecipe(decorQrid), "Sole producer of decorative target must stay core");

        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        UnifiedProductionSolver solver = new UnifiedProductionSolver();
        PlanMaterializer materializer = new PlanMaterializer();
        PlanExecutionVerifier verifier = new PlanExecutionVerifier();

        ProductionQuery ingotQuery = ProductionQuery.transientCraft(ironIngot, 2L);
        SolvedFlowResult ingotFlow = solver.solve(index, ingotQuery, new PureJavaMipBackend());
        MaterializedProductionPlan ingotPlan = materializer.materialize(model, belief, ingotQuery, ingotFlow);
        PlanVerificationReport ingotRep = verifier.verify(model, belief, index, ingotQuery, ingotFlow, ingotPlan);
        assertTrue(ingotRep.passed(), "Ingot plan issues: " + ingotRep.issues());
        assertFalse(ingotRep.hasIssueCode("UNSTOCKED_VARIANT_OR_RECYCLING"));
        assertTrue(ingotPlan.worldResourcesAcquired().containsKey(rawOre), "Should mine raw_iron, got " + ingotPlan.worldResourcesAcquired());

        ProductionQuery decorQuery = ProductionQuery.transientCraft(decorBlock, 1L);
        SolvedFlowResult decorFlow = solver.solve(index, decorQuery, new PureJavaMipBackend());
        MaterializedProductionPlan decorPlan = materializer.materialize(model, belief, decorQuery, decorFlow);
        PlanVerificationReport decorRep = verifier.verify(model, belief, index, decorQuery, decorFlow, decorPlan);
        assertTrue(decorRep.passed(), "Decor plan issues: " + decorRep.issues());
    }

    @Test
    void consumedMaterialAlsoUsedAsCatalystIsNeverClassifiedAsFacilityOnly() {
        StackKey gem = OfflineContentTypes.item("testmod:rare_gem");
        StackKey stone = OfflineContentTypes.item("minecraft:stone");
        StackKey target = OfflineContentTypes.item("testmod:relic");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(stone, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int gemId = ub.internResource(gem);
        int stoneId = ub.internResource(stone);
        int targetId = ub.internResource(target);

        // One recipe consumes gem directly; another references gem as a catalyst.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:relic_consume")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{gemId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(targetId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:relic_catalyst")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{stoneId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new ChannelRequirement(ChannelKind.catalyst, ub.internPool(Optional.empty(), new int[]{gemId}), 1L, 0, 0)),
            List.of(new ProducedOutputSlot(targetId, 1L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .blockWorldSource(gem)
                .build();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);

        ProductionQuery query = ProductionQuery.transientCraft(target, 1L);
        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        assertFalse(plan.blockerDecisions().isEmpty(), "Expected unreachable blocker for rare_gem");
        for (BlockerDecision bd : plan.blockerDecisions()) {
            if (bd.involvedResources().contains(gem)) {
                assertFalse(
                    bd.kind() == BlockerKind.unownedFacilityChain,
                    "Consumed material must not be classified as unownedFacilityChain: " + bd
                );
            }
        }
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);
        assertFalse(rep.hasIssueCode("CONSUMABLE_CLASSIFIED_AS_FACILITY"), "Issues: " + rep.issues());
    }

    @Test
    void multiInputIntraClassConversionTopsUpUpstreamInsteadOfIllegalWorldAcquire() {
        StackKey log = OfflineContentTypes.item("minecraft:oak_log");
        StackKey planks = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey slab = OfflineContentTypes.item("minecraft:oak_slab");
        StackKey chest = OfflineContentTypes.item("testmod:slab_barrel");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(log, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int logId = ub.internResource(log);
        int planksId = ub.internResource(planks);
        int slabId = ub.internResource(slab);
        int chestId = ub.internResource(chest);

        // log -> 4 planks
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:oak_planks")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{logId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(planksId, 4L, 1.0f)), 0L, 0L
        );
        // 3 planks -> 6 slab AND 2 slab -> 1 planks (forms 1:2 reversible equivalence class!)
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("minecraft:oak_slab")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{planksId}), 3L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(slabId, 6L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:slab_to_planks")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{slabId}), 2L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(planksId, 1L, 1.0f)), 0L, 0L
        );
        // 4 slab -> 1 slab_barrel
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:slab_barrel")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{slabId}), 4L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(chestId, 1L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(chest, 1L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);

        assertTrue(rep.passed(), "Expected intra-class slab conversion to pass, issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("ILLEGAL_WORLD_ACQUIRE"), "Issues: " + rep.issues());
        assertFalse(plan.worldResourcesAcquired().containsKey(slab), "Must not world-acquire oak_slab: " + plan.worldResourcesAcquired());
        assertTrue(plan.worldResourcesAcquired().containsKey(log), "Expected oak_log acquisition: " + plan.worldResourcesAcquired());
    }

    @Test
    void selfAmplifyingOneStepCycleSchedulesBeforeDownstreamConsumer() {
        StackKey seed = OfflineContentTypes.item("testmod:crystal_seed");
        StackKey feed = OfflineContentTypes.item("testmod:dust");
        StackKey block = OfflineContentTypes.item("testmod:crystal_block");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(feed, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int seedId = ub.internResource(seed);
        int feedId = ub.internResource(feed);
        int blockId = ub.internResource(block);

        // 1 seed + 2 feed -> 4 seed (self-amplifying 1-step working-capital cycle: net +3 seed)
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:grow_crystal")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{seedId}), 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{feedId}), 2L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(seedId, 4L, 1.0f)), 0L, 0L
        );
        // 6 seed -> 1 crystal_block
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:crystal_block")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{seedId}), 6L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(blockId, 1L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .putOwnedStock(seed, 1L)
                .build();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(block, 1L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);

        assertTrue(rep.passed(), "Expected self-amplifying cycle to pass, issues: " + rep.issues());
        assertTrue(rep.forwardReplayOk(), "Forward replay issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("CYCLE_STALLED_MISSING_SEED"), "Issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("INVENTORY_UNDERFLOW"), "Issues: " + rep.issues());
    }

    @Test
    void lossyFluidCycleRejectsBucketLaunderingAndMultiFiresIntermediateSeed() {
        StackKey rawSalt = OfflineContentTypes.item("testmod:raw_salt");
        StackKey rawWater = OfflineContentTypes.item("testmod:raw_water");
        StackKey oreDust = OfflineContentTypes.item("testmod:ore_dust");
        StackKey bucket = OfflineContentTypes.item("testmod:bucket");
        StackKey clGas = OfflineContentTypes.item("testmod:cl_gas");
        StackKey hGas = OfflineContentTypes.item("testmod:h_gas");
        StackKey acid = OfflineContentTypes.item("testmod:acid");
        StackKey solution = OfflineContentTypes.item("testmod:solution");
        StackKey solBucket = OfflineContentTypes.item("testmod:solution_bucket");
        StackKey acidBucket = OfflineContentTypes.item("testmod:acid_bucket");
        StackKey unreachableTank = OfflineContentTypes.item("testmod:unreachable_filled_tank");
        StackKey metal = OfflineContentTypes.item("testmod:metal_tiny");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawSalt, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawWater, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(oreDust, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(bucket, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int rawSaltId = ub.internResource(rawSalt);
        int rawWaterId = ub.internResource(rawWater);
        int oreDustId = ub.internResource(oreDust);
        int bucketId = ub.internResource(bucket);
        int clId = ub.internResource(clGas);
        int hId = ub.internResource(hGas);
        int acidId = ub.internResource(acid);
        int solId = ub.internResource(solution);
        int solBucketId = ub.internResource(solBucket);
        int acidBucketId = ub.internResource(acidBucket);
        int tankId = ub.internResource(unreachableTank);
        int metalId = ub.internResource(metal);

        // External acyclic upstream producers for Cl and H gas.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:make_cl")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{rawSaltId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(clId, 10L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:make_h")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{rawWaterId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(hId, 10L, 1.0f)), 0L, 0L
        );
        // 3-step lossy chemical cycle requiring multi-firing intermediate acid (5x 20 = 100 >= 90):
        //   make_acid: 10 Cl + 10 H -> 20 acid
        //   dissolve:  90 acid + 1 ore -> 90 solution
        //   electrolyze: 10 solution -> 4 Cl + 4 H + 3 metal
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:make_acid")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{clId}), 10L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{hId}), 10L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(acidId, 20L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:dissolve_ore")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{acidId}), 90L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{oreDustId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(solId, 90L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:electrolyze_solution")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{solId}), 10L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(),
            List.of(
                new ProducedOutputSlot(clId, 4L, 1.0f),
                new ProducedOutputSlot(hId, 4L, 1.0f),
                new ProducedOutputSlot(metalId, 3L, 1.0f)
            ),
            0L, 0L
        );
        // Trap 1: downstream bucket round-trip laundering (fill -> drain) on both solution & acid.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:fill_sol_bucket")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{solId}), 10L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{bucketId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(solBucketId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:drain_sol_bucket")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{solBucketId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(),
            List.of(new ProducedOutputSlot(solId, 10L, 1.0f), new ProducedOutputSlot(bucketId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:fill_acid_bucket")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{acidId}), 10L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{bucketId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(acidBucketId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:drain_acid_bucket")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{acidBucketId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(),
            List.of(new ProducedOutputSlot(acidId, 10L, 1.0f), new ProducedOutputSlot(bucketId, 1L, 1.0f)), 0L, 0L
        );
        // Trap 2: 0-input catalyst-only generator whose filled-tank catalyst is unreachable.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:drain_unreachable_tank")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierC, 0.8, Set.of(), Set.of(), false,
            List.of(), List.of(),
            List.of(new ChannelRequirement(ChannelKind.catalyst, ub.internPool(Optional.empty(), new int[]{tankId}), 1, 0, 0)),
            List.of(new ProducedOutputSlot(solId, 10L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .blockWorldSource(unreachableTank)
                .build();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(metal, 246L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);

        assertTrue(rep.passed(), "Expected multi-firing lossy fluid cycle to pass cleanly, issues: " + rep.issues());
        assertFalse(
            plan.transientSteps().stream().anyMatch(s -> s.recipeKey().shortString().contains("bucket")),
            "Must never launder cycle seed through bucket fill/drain: " + plan.transientSteps()
        );
        assertFalse(rep.hasIssueCode("CYCLE_STALLED_MISSING_SEED"), "Issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("ILLEGAL_WORLD_ACQUIRE"), "Issues: " + rep.issues());
    }

    @Test
    void amplifyingCyclePreservesMultiBatchExternalBootstrapSeedAgainstTrim() {
        StackKey rawBiomass = OfflineContentTypes.item("testmod:biomass");
        StackKey rawCopper = OfflineContentTypes.item("testmod:raw_copper");
        StackKey water = OfflineContentTypes.item("testmod:water_unit");
        StackKey drill = OfflineContentTypes.item("testmod:drill");
        StackKey steam = OfflineContentTypes.item("testmod:steam_unit");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawBiomass, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawCopper, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int bioId = ub.internResource(rawBiomass);
        int copId = ub.internResource(rawCopper);
        int waterId = ub.internResource(water);
        int drillId = ub.internResource(drill);
        int steamId = ub.internResource(steam);

        // External bootstrap requires 5 batches (5 * 50 = 250 water) to fire make_drill once.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:press_biomass")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{bioId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(waterId, 50L, 1.0f)), 0L, 0L
        );
        // Amplifying water cycle: 250 water + 1 copper -> 1 drill; 1 drill -> 1000 water.
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:make_drill")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{waterId}), 250L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{copId}), 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(), List.of(), List.of(new ProducedOutputSlot(drillId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:pump_water")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{drillId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(waterId, 1000L, 1.0f)), 0L, 0L
        );
        // Consumer needing 3000 water -> 1 steam (forces amplifying cycle to run and leave big net water surplus).
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:boil_steam")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{waterId}), 3000L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(steamId, 1L, 1.0f)), 0L, 0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(steam, 1L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);

        assertTrue(rep.passed(), "Expected multi-batch external bootstrap seed to be preserved without false over-batching, issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("CYCLE_STALLED_MISSING_SEED"), "Issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("OVER_BATCHED_STEP"), "Issues: " + rep.issues());
    }

    @Test
    void vanillaStationPreferenceNeverViolatesReachRankOrFormsMachineBootstrapCycle() {
        StackKey ore = OfflineContentTypes.item("testmod:starcore_ore");
        StackKey starcore = OfflineContentTypes.item("testmod:starcore");
        StackKey cinder = OfflineContentTypes.item("testmod:cinder_brick");
        StackKey vanillaBlaster = OfflineContentTypes.item("minecraft:blast_furnace");
        StackKey moddedBlaster = OfflineContentTypes.item("testmod:modded_blaster");
        StackKey target = OfflineContentTypes.item("testmod:final_rune");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(ore, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(moddedBlaster, WorldSourceKind.blockDrop, 2.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int oreId = ub.internResource(ore);
        int starId = ub.internResource(starcore);
        int cinderId = ub.internResource(cinder);
        int vBlastId = ub.internResource(vanillaBlaster);
        ub.internResource(moddedBlaster);
        int targetId = ub.internResource(target);

        Namespace blastSys = Namespace.ofMc("blasting");
        // Blasting accepts BOTH craftable minecraft:blast_furnace (downstream!) and world-source modded_blaster (upstream!).
        ub.addRecipe(
            blastSys, Optional.of(ResourceLocation.parse("testmod:blast_starcore")), new MachineCapabilityId(blastSys),
            List.of(OfflineContentTypes.machine(vanillaBlaster), OfflineContentTypes.machine(moddedBlaster)),
            false, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{oreId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(starId, 1L, 1.0f)), 0L, 0L
        );
        // Cinder brick requires starcore; minecraft:blast_furnace is crafted from cinder brick (forming a trap cycle!).
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:craft_cinder")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{starId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(cinderId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:craft_blast_furnace")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{cinderId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(vBlastId, 1L, 1.0f)), 0L, 0L
        );
        ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:craft_rune")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{cinderId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(targetId, 1L, 1.0f)), 0L, 0L
        );

        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        ProductionQuery query = ProductionQuery.transientCraft(target, 1L);

        SolvedFlowResult flow = new UnifiedProductionSolver().solve(index, query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(model, belief, query, flow);
        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, flow, plan);

        assertTrue(plan.isFeasible(), "Expected feasible acyclic plan");
        assertTrue(rep.passed(), "Expected zero causal/bootstrap cycles, issues: " + rep.issues());
        assertFalse(rep.hasIssueCode("INVENTORY_UNDERFLOW"), "Issues: " + rep.issues());
        assertFalse(plan.newFacilitiesToBuild().contains(vanillaBlaster), "Must not self-bootstrap downstream blast_furnace");
    }

    @Test
    void highVolumeWorkingCapitalCycleFastForwardsExactlyWithoutRoundLimitFailure() {
        StackKey bucket = OfflineContentTypes.item("testmod:bucket");
        StackKey filled = OfflineContentTypes.item("testmod:filled_bucket");
        StackKey fluid = OfflineContentTypes.item("testmod:fluid_unit");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(bucket, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int bId = ub.internResource(bucket);
        int fId = ub.internResource(filled);
        int flId = ub.internResource(fluid);

        int rFill = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:fill")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{bId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(), List.of(new ProducedOutputSlot(fId, 1L, 1.0f)), 0L, 0L
        );
        int rDrain = ub.addRecipe(
            craftSys, Optional.of(ResourceLocation.parse("testmod:drain")), new MachineCapabilityId(craftSys),
            List.of(), true, RecipeEvidenceTier.tierA, 1.0, Set.of(), Set.of(), false,
            List.of(new ConsumedInputSlot(ub.internPool(Optional.empty(), new int[]{fId}), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(), List.of(),
            List.of(new ProducedOutputSlot(flId, 1L, 1.0f), new ProducedOutputSlot(bId, 1L, 1.0f)),
            0L, 0L
        );
        RecipeUniverse uni = ub.build();
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(uni);
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.empty();
        BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, belief, true);
        long rounds = 100_000L;
        ProductionQuery query = ProductionQuery.transientCraft(fluid, rounds);

        MaterializedProductionPlan plan = makePlan(
            List.of(
                new TransientStep(uni.recipeOf(rFill).key(), craftSys, rounds, Map.of(bucket, rounds), Map.of(filled, rounds), null, false),
                new TransientStep(uni.recipeOf(rDrain).key(), craftSys, rounds, Map.of(filled, rounds), Map.of(fluid, rounds, bucket, rounds), null, false)
            ),
            Map.of(),
            Map.of(bucket, 1L),
            Map.of(),
            Map.of(bucket, 1L),
            List.of(),
            List.of(),
            List.of(new MaterializedCycleLoop(List.of(0, 1), Map.of(bucket, 1L)))
        );

        PlanVerificationReport rep = new PlanExecutionVerifier().verify(model, belief, index, query, null, plan);
        assertTrue(rep.passed(), "Expected 100k-round working-capital cycle to pass via exact fast-forward, issues: " + rep.issues());
        assertEquals(0L, rep.metrics().maxInventoryUnderflow());
    }
}
