package dev.vfyjxf.cirrus.production.decision;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.WorldDomainKey;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.DecisionCategory;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.HandoffTier;
import dev.vfyjxf.cirrus.production.judge.PlanQualityJudge;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.StopVerdict;
import dev.vfyjxf.cirrus.production.session.DecisionAction;
import dev.vfyjxf.cirrus.production.session.ProductionSession;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StrategicDecisionEngineTest {

    private static StackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    private static void addMultiInputRecipe(
        RecipeUniverse.Builder ub,
        Namespace sys,
        String id,
        @Nullable StackKey machine,
        boolean handCraftable,
        Map<StackKey, Long> inputs,
        List<StackKey> reusableCatalysts,
        StackKey out,
        long outAmt
    ) {
        List<ConsumedInputSlot> inSlots = inputs.entrySet().stream().map(e -> {
            int resId = ub.internResource(e.getKey());
            int pool = ub.internSingletonPool(resId);
            return new ConsumedInputSlot(pool, e.getValue(), SlotMatchMode.identity, Optional.empty());
        }).toList();
        List<ChannelRequirement> chans = reusableCatalysts.stream().map(cat -> {
            int resId = ub.internResource(cat);
            int pool = ub.internSingletonPool(resId);
            return new ChannelRequirement(ChannelKind.catalyst, pool, 1L, 0, 0);
        }).toList();
        int outRes = ub.internResource(out);
        List<MachineEntry> machines = machine == null
                ? List.of()
                : List.of(OfflineContentTypes.machine(Objects.requireNonNull(machine.location())));
        ub.addRecipe(
            sys,
            Optional.of(ResourceLocation.parse(id)),
            new MachineCapabilityId(sys),
            machines,
            handCraftable,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            inSlots,
            List.of(),
            chans,
            List.of(new ProducedOutputSlot(outRes, outAmt, 1.0f)),
            20L,
            0L
        );
    }

    @Test
    void coRequiredFacilityClusterRollsUpAndResolvesInOneAtomicClickWithSingleUndo() {
        StackKey baseIngot = item("minecraft:iron_ingot");
        StackKey pressA = item("techmod:press_a");
        StackKey pressB = item("techmod:press_b");
        StackKey pressC = item("techmod:press_c");
        StackKey partA = item("techmod:part_a");
        StackKey partB = item("techmod:part_b");
        StackKey partC = item("techmod:part_c");
        StackKey core = item("techmod:core");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(101L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(baseIngot, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Make each press unreachable via closed self-cycles so Phase A surfaces unowned facility chains.
        StackKey shardA = item("techmod:press_a_shard");
        StackKey shardB = item("techmod:press_b_shard");
        StackKey shardC = item("techmod:press_c_shard");
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pa1", null, true, Map.of(pressA, 1L), List.of(), shardA, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pa2", null, true, Map.of(shardA, 1L), List.of(), pressA, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pb1", null, true, Map.of(pressB, 1L), List.of(), shardB, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pb2", null, true, Map.of(shardB, 1L), List.of(), pressB, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pc1", null, true, Map.of(pressC, 1L), List.of(), shardC, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:pc2", null, true, Map.of(shardC, 1L), List.of(), pressC, 1L);

        addMultiInputRecipe(ub, Namespace.of("techmod", "inscriber"), "techmod:make_a", null, true, Map.of(baseIngot, 1L), List.of(pressA), partA, 1L);
        addMultiInputRecipe(ub, Namespace.of("techmod", "inscriber"), "techmod:make_b", null, true, Map.of(baseIngot, 1L), List.of(pressB), partB, 1L);
        addMultiInputRecipe(ub, Namespace.of("techmod", "inscriber"), "techmod:make_c", null, true, Map.of(baseIngot, 1L), List.of(pressC), partC, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "techmod:make_core", null, true, Map.of(partA, 1L, partB, 1L, partC, 1L), List.of(), core, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);
        MaterializedProductionPlan initial = session.solve(ProductionQuery.transientCraft(core, 1L));

        assertEquals(1, initial.blockerDecisions().size(), "3 co-required techmod catalysts must roll up into 1 cluster");
        BlockerDecision cluster = initial.blockerDecisions().getFirst();
        assertEquals(BlockerKind.coRequiredCluster, cluster.kind());
        assertEquals(3, cluster.involvedResources().size());

        List<StrategicDecision> decisions = session.strategicDecisions();
        assertFalse(decisions.isEmpty());
        StrategicDecision top = decisions.getFirst();
        assertEquals(HandoffTier.hardBlocking, top.tier());
        assertEquals(DecisionCategory.blockerCluster, top.category());

        // Applying the recommended atomic batch resolves ALL 3 blockers in 1 click!
        MaterializedProductionPlan resolved = session.applyAction(top.choices().getFirst().action());
        assertNotNull(resolved);
        assertTrue(resolved.isFeasible());
        assertTrue(resolved.blockerDecisions().isEmpty());
        assertTrue(resolved.conservationAudit().transientExactConserved());

        // Single undo reverts the entire atomic cluster batch!
        assertTrue(session.undoLastBeliefChange());
        assertNotNull(session.latestPlan());
        assertEquals(1, session.latestPlan().blockerDecisions().size());
    }

    @Test
    void ecosystemStanceAndCounterfactualForkRespectMonotonicity() {
        StackKey rawOre = item("minecraft:raw_iron");
        StackKey ingot = item("minecraft:iron_ingot");
        StackKey foreignMachine = item("foreignmod:hyper_smelter");
        StackKey target = item("minecraft:iron_block");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(102L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawOre, WorldSourceKind.blockDrop, 12.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Native vanilla route: 1 raw -> 1 ingot (core recipe, retention ratio 0.50 >= salvage threshold)
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "minecraft:direct_ingot", null, true, Map.of(rawOre, 1L), List.of(), ingot, 1L);
        // Foreign ore-doubling machine: 1 raw -> 2 ingot
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "foreignmod:build_smelter", null, true, Map.of(rawOre, 1L), List.of(), foreignMachine, 1L);
        addMultiInputRecipe(ub, Namespace.of("foreignmod", "smelting"), "foreignmod:double_ingot", foreignMachine, false, Map.of(rawOre, 1L), List.of(), ingot, 2L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "minecraft:make_block", null, true, Map.of(ingot, 9L), List.of(), target, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);
        ProductionQuery bulkQuery = ProductionQuery.builder()
                .addTransientDemand(target, 20L)
                .objectiveProfile(ObjectiveProfile.minimalRawResources)
                .build();

        // 1. Mark foreignmod as established -> builds hyper_smelter to save 50% raw ore!
        session.solve(bulkQuery);
        MaterializedProductionPlan estPlan = session.applyAction(
            DecisionAction.setEcosystemStance("foreignmod", EcosystemStance.established, "test")
        );
        assertNotNull(estPlan);
        assertTrue(estPlan.isFeasible());
        assertTrue(estPlan.newFacilitiesToBuild().contains(foreignMachine));
        assertTrue(estPlan.worldResourcesAcquired().getOrDefault(rawOre, 0L) <= 100L);

        // 2. Mark foreignmod as banned -> strictly zero foreign machines & 100% context satisfaction!
        MaterializedProductionPlan bannedPlan = session.applyAction(
            DecisionAction.setEcosystemStance("foreignmod", EcosystemStance.banned, "test")
        );
        assertNotNull(bannedPlan);
        assertTrue(bannedPlan.isFeasible());
        assertFalse(bannedPlan.newFacilitiesToBuild().contains(foreignMachine));
        PlanQualityVerdict verdict = new PlanQualityJudge().judge(
            model,
            session.beliefStore().snapshot(),
            null,
            bulkQuery,
            bannedPlan,
            null
        );
        assertTrue(verdict.contextReport().allSatisfied());

        // 3. Reset stance to open: large bulk minimalRawResources triggers foreign machine & surfaces a
        //    non-blocking routeFork strategic decision; small oneOffHandcraft builds ZERO foreign machines!
        session.applyAction(DecisionAction.setEcosystemStance("foreignmod", EcosystemStance.open, "reset"));
        MaterializedProductionPlan bulkOpen = session.solve(bulkQuery);
        assertTrue(bulkOpen.isFeasible());
        assertTrue(bulkOpen.newFacilitiesToBuild().contains(foreignMachine));
        List<StrategicDecision> advisories = session.strategicDecisions();
        boolean hasRouteFork = advisories.stream()
                .anyMatch(d -> d.category() == DecisionCategory.routeFork && d.tier() == HandoffTier.softAdvisory);
        assertTrue(hasRouteFork, "Expected non-blocking routeFork advisory when plan introduces an unestablished foreign machine");
        MaterializedProductionPlan oneOff = session.solve(
            ProductionQuery.builder()
                    .addTransientDemand(target, 1L)
                    .objectiveProfile(ObjectiveProfile.oneOffHandcraft)
                    .build()
        );
        assertTrue(oneOff.isFeasible());
        assertFalse(
            oneOff.newFacilitiesToBuild().contains(foreignMachine),
            "oneOff unexpectedly built foreignMachine; steps=" + oneOff.transientSteps() + " world=" + oneOff.worldResourcesAcquired()
        );
    }

    @Test
    void baseSupplyBoundaryTruncatesUpstreamSubtreeCleanly() {
        StackKey r0 = item("testmod:r0");
        StackKey r1 = item("testmod:r1");
        StackKey r2 = item("testmod:r2");
        StackKey r3 = item("testmod:r3");
        StackKey r4 = item("testmod:r4");
        StackKey r5 = item("testmod:r5");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(103L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(r0, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:s1", null, true, Map.of(r0, 1L), List.of(), r1, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:s2", null, true, Map.of(r1, 1L), List.of(), r2, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:s3", null, true, Map.of(r2, 1L), List.of(), r3, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:s4", null, true, Map.of(r3, 1L), List.of(), r4, 1L);
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:s5", null, true, Map.of(r4, 1L), List.of(), r5, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);
        ProductionQuery q = ProductionQuery.transientCraft(r5, 1L);

        MaterializedProductionPlan full = session.solve(q);
        assertEquals(5, full.transientSteps().size());

        // Declaring r3 as unbounded base supply prunes the entire 3-step upstream chain!
        MaterializedProductionPlan pruned = session.applyAction(DecisionAction.setBaseSupply(r3, "automated"));
        assertNotNull(pruned);
        assertTrue(pruned.isFeasible());
        assertEquals(2, pruned.transientSteps().size());
        assertTrue(pruned.worldResourcesAcquired().containsKey(r3));
        assertFalse(pruned.worldResourcesAcquired().containsKey(r0));

        PlanQualityVerdict verdict = new PlanQualityJudge().judge(
            model,
            session.beliefStore().snapshot(),
            null,
            q,
            pruned,
            null
        );
        assertTrue(verdict.hardCorrect());
        assertTrue(verdict.contextReport().allSatisfied());
    }

    @Test
    void worldDomainGateStopsOnUnconfirmedDimensionAndResolvesOnUnlockOrBlock() {
        StackKey blazeRod = item("minecraft:blaze_rod");
        StackKey overworldCoal = item("minecraft:coal");
        StackKey fuelCore = item("testmod:fuel_core");

        MonteCarloResourceEvidence netherEv = new MonteCarloResourceEvidence(
            blazeRod,
            WorldSourceKind.mobDrop,
            "minecraft:the_nether",
            0.0,
            0.15,
            0.05,
            100
        );
        RecipeUniverse.Builder ub = RecipeUniverse.builder(104L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(blazeRod, WorldSourceKind.mobDrop, 8.0, false)
                            .worldSource(overworldCoal, WorldSourceKind.blockDrop, 2.0, false)
                            .monteCarloEvidence(netherEv)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Only nether route exists initially when coal route is absent:
        addMultiInputRecipe(ub, Namespace.ofMc("crafting"), "testmod:blaze_core", null, true, Map.of(blazeRod, 1L), List.of(), fuelCore, 1L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);
        ProductionQuery q = ProductionQuery.transientCraft(fuelCore, 1L);

        MaterializedProductionPlan initial = session.solve(q);
        assertEquals(1, initial.blockerDecisions().size());
        assertEquals(BlockerKind.worldDomainGate, initial.blockerDecisions().getFirst().kind());

        PlanQualityVerdict stopVerdict = new PlanQualityJudge().judge(
            model,
            ProductionBeliefSnapshot.empty(),
            null,
            q,
            initial,
            null
        );
        assertEquals(StopVerdict.trueStop, stopVerdict.stopReport().verdict());

        // Unlocking the Nether domain resolves the gate cleanly in 1 click!
        MaterializedProductionPlan unlocked = session.applyAction(
            DecisionAction.setWorldDomainAccess(new WorldDomainKey("minecraft:the_nether", null), true, "nether unlocked")
        );
        assertNotNull(unlocked);
        assertTrue(unlocked.isFeasible());
        assertTrue(unlocked.blockerDecisions().isEmpty());
    }

    @Test
    void preferredResourceAnchorsBreakQuotientPoolSymmetryDeterministically() {
        StackKey oak = item("minecraft:oak_planks");
        StackKey birch = item("minecraft:birch_planks");
        StackKey spruce = item("minecraft:spruce_planks");
        StackKey chest = item("minecraft:chest");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(105L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(oak, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(birch, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(spruce, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int oakId = ub.internResource(oak);
        int birchId = ub.internResource(birch);
        int spruceId = ub.internResource(spruce);
        int chestId = ub.internResource(chest);
        int planksPool = ub.internPool(Optional.empty(), new int[]{oakId, birchId, spruceId});
        ub.addRecipe(
            Namespace.ofMc("crafting"),
            Optional.of(ResourceLocation.parse("minecraft:chest")),
            new MachineCapabilityId(Namespace.ofMc("crafting")),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(planksPool, 8L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(chestId, 1L, 1.0f)),
            0L,
            0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);
        session.solve(ProductionQuery.transientCraft(chest, 1L));

        MaterializedProductionPlan anchored = session.applyAction(
            DecisionAction.preferResource(birch, "uniform birch base")
        );
        assertNotNull(anchored);
        assertTrue(anchored.isFeasible());
        assertEquals(8L, anchored.worldResourcesAcquired().getOrDefault(birch, 0L));
        assertEquals(0L, anchored.worldResourcesAcquired().getOrDefault(oak, 0L));
        assertEquals(0L, anchored.worldResourcesAcquired().getOrDefault(spruce, 0L));
    }
}
