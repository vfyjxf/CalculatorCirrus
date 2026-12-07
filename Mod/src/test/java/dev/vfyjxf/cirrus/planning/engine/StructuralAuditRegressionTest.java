package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ExecutionPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannelKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuralAuditRegressionTest {

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static ComponentStackKey itemComp(String ns, String path, String compJson) {
        return OfflineContentTypes.itemWithComponents(ResourceLocation.fromNamespaceAndPath(ns, path), compJson);
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static void addRecipe(
        RawRecipeGraph.Builder b,
        Namespace sys,
        String idPath,
        List<MachineEntry> machines,
        boolean hand,
        List<ConsumedInputSlot> inputs,
        List<ChannelSlot> channels,
        List<OutputSlot> outputs
    ) {
        b.addRecipe(
            sys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("audit", idPath)),
            MachineCapabilityGroups.capabilityOf(sys),
            machines,
            hand,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            inputs,
            channels,
            outputs,
            20L,
            100L,
            0L,
            false
        );
    }

    @Test
    void p0_1_multiCandidateSlotSplitPreservedAndVerifierRejectsIllegalBaseAcquire() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey oakLog = item("minecraft", "oak_log");
        ComponentStackKey birchLog = item("minecraft", "birch_log");
        ComponentStackKey oakPlanks = item("minecraft", "oak_planks");
        ComponentStackKey birchPlanks = item("minecraft", "birch_planks");
        ComponentStackKey crate = item("audit", "crate");
        TagKey<?> planksTag = OfflineContentTypes.tagFor(
            OfflineContentTypes.itemContentType,
            ResourceLocation.fromNamespaceAndPath("minecraft", "planks")
        );

        // Give planks normal recipes so they are NOT baseSource; player has 6 oak + 4 birch in stock.
        addRecipe(
            b, crafting, "oak_planks", table, true,
            List.of(RawRecipeGraph.singleInput(b, oakLog, 1L)), List.of(), List.of(RawRecipeGraph.output(b, oakPlanks, 4L))
        );
        addRecipe(
            b, crafting, "birch_planks", table, true,
            List.of(RawRecipeGraph.singleInput(b, birchLog, 1L)), List.of(), List.of(RawRecipeGraph.output(b, birchPlanks, 4L))
        );
        addRecipe(
            b, crafting, "make_crate", table, true,
            List.of(RawRecipeGraph.poolInput(b, Optional.of(planksTag), List.of(oakPlanks, birchPlanks), 2L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, crate, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        PlanningInventoryView inv = PlanningInventoryView.builder()
                .add(oakPlanks, 6L)
                .add(birchPlanks, 4L)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, WorldPlanningProfile.defaults(), inv);

        PlanOutcome outcome = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(crate, 5L));
        assertTrue(outcome instanceof Solved, "Expected multi-candidate split plan Solved, got " + outcome);
        Solved solved = (Solved) outcome;

        // Must split 5 batches across oak_planks (3 batches = 6) and birch_planks (2 batches = 4) with ZERO base acquisitions!
        assertTrue(solved.plan().totalBaseAcquisitions().isEmpty());
        assertEquals(6L, solved.plan().totalStockConsumed().getOrDefault(oakPlanks, 0L));
        assertEquals(4L, solved.plan().totalStockConsumed().getOrDefault(birchPlanks, 0L));

        List<CraftBatchStep> craftSteps = solved.plan().steps().stream()
                .filter(s -> s instanceof CraftBatchStep)
                .map(s -> (CraftBatchStep) s)
                .toList();
        assertEquals(2, craftSteps.size(), "Expected 2 concrete CraftBatchStep slices for split multi-candidate slot");
        for (CraftBatchStep step : craftSteps) {
            assertEquals(1, step.slotBindings().size());
            assertTrue(step.consumedInputs().containsKey(step.slotBindings().get(0).chosenResource()));
        }

        VerificationCertificate validCert = PlanVerifier.verify(
            world,
            solved.plan(),
            Map.of(purified.resourceIdOf(crate), 5L)
        );
        assertTrue(validCert.valid(), "Valid plan must pass PlanVerifier: " + validCert.violations());

        // Independent PlanVerifier must reject forged AcquireBaseStep on a non-baseSource resource!
        ExecutionGraph forged = new ExecutionGraph(
            List.of(new AcquireBaseStep(0, ExecutionPhase.primaryProduction, crate, 1L)),
            List.of(),
            Map.of(crate, 1L),
            Map.of(),
            Map.of()
        );
        VerificationCertificate forgedCert = PlanVerifier.verify(
            world,
            forged,
            Map.of(purified.resourceIdOf(crate), 1L)
        );
        assertFalse(forgedCert.valid());
        assertFalse(forgedCert.massBalanced());
        assertFalse(forgedCert.violations().isEmpty());
    }

    @Test
    void p0_2_cyclicSccFixedPointConvergesAndUnrollsCausallyForMultiStepAndSelfAmpLoops() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // Case 1: 2-step catalyst regeneration cycle (boot: 4 raw -> 1 cat0; A1: cat0 + 2 ore -> cat1 + alloy; A2: cat1 + flux -> cat0).
        ComponentStackKey raw = item("audit", "raw_cat");
        ComponentStackKey cat0 = item("audit", "cat_0");
        ComponentStackKey cat1 = item("audit", "cat_1");
        ComponentStackKey ore = item("audit", "ore");
        ComponentStackKey flux = item("audit", "flux");
        ComponentStackKey alloy = item("audit", "alloy");
        addRecipe(
            b, crafting, "boot_cat0", table, true,
            List.of(RawRecipeGraph.singleInput(b, raw, 4L)), List.of(), List.of(RawRecipeGraph.output(b, cat0, 1L))
        );
        addRecipe(
            b, crafting, "cycle_react", table, true,
            List.of(RawRecipeGraph.singleInput(b, cat0, 1L), RawRecipeGraph.singleInput(b, ore, 2L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, cat1, 1L), RawRecipeGraph.output(b, alloy, 1L))
        );
        addRecipe(
            b, crafting, "cycle_regen", table, true,
            List.of(RawRecipeGraph.singleInput(b, cat1, 1L), RawRecipeGraph.singleInput(b, flux, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, cat0, 1L))
        );

        // Case 2: 2-step fuel-driven amplifying SCC (boot: 16 shard -> 1 gem;
        //   excite: 1 gem + 1 dust -> 1 excited_gem; split: 1 excited_gem + 1 dust -> 2 gem).
        ComponentStackKey shard = item("audit", "shard");
        ComponentStackKey dust = item("audit", "dust");
        ComponentStackKey excitedGem = item("audit", "excited_gem");
        ComponentStackKey gem = item("audit", "gem");
        addRecipe(
            b, crafting, "boot_gem", table, true,
            List.of(RawRecipeGraph.singleInput(b, shard, 16L)), List.of(), List.of(RawRecipeGraph.output(b, gem, 1L))
        );
        addRecipe(
            b, crafting, "excite_gem", table, true,
            List.of(RawRecipeGraph.singleInput(b, gem, 1L), RawRecipeGraph.singleInput(b, dust, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, excitedGem, 1L))
        );
        addRecipe(
            b, crafting, "split_gem", table, true,
            List.of(RawRecipeGraph.singleInput(b, excitedGem, 1L), RawRecipeGraph.singleInput(b, dust, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, gem, 2L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        ResolvedWorldView world = ResolvedWorldView.resolve(
            purified,
            WorldPlanningProfile.defaults(),
            PlanningInventoryView.empty
        );

        // Verify Case 1: 5 alloy with 0 initial stock -> boot 1 cat0, react 5x, regen 4x, strictly causal!
        PlanOutcome alloyOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(alloy, 5L));
        assertTrue(alloyOut instanceof Solved, "Expected catalyst cycle plan Solved, got " + alloyOut);
        Solved alloySolved = (Solved) alloyOut;
        VerificationCertificate alloyCert = PlanVerifier.verify(
            world,
            alloySolved.plan(),
            Map.of(purified.resourceIdOf(alloy), 5L)
        );
        assertTrue(alloyCert.valid(), "Catalyst cycle plan must pass strict causal verification: " + alloyCert.violations());
        assertEquals(4L, alloySolved.plan().totalBaseAcquisitions().getOrDefault(raw, 0L), "steps=" + alloySolved.plan().steps());
        assertEquals(10L, alloySolved.plan().totalBaseAcquisitions().getOrDefault(ore, 0L));
        assertEquals(4L, alloySolved.plan().totalBaseAcquisitions().getOrDefault(flux, 0L));

        // Verify Case 2: 8 gem with 0 initial stock -> boot 1 gem (16 shard), dup 7x (14 dust), strictly causal!
        PlanOutcome gemOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(gem, 8L));
        assertTrue(gemOut instanceof Solved, "Expected self-amp cycle plan Solved, got " + gemOut);
        Solved gemSolved = (Solved) gemOut;
        VerificationCertificate gemCert = PlanVerifier.verify(
            world,
            gemSolved.plan(),
            Map.of(purified.resourceIdOf(gem), 8L)
        );
        assertTrue(gemCert.valid(), "Self-amp plan must pass strict causal verification: " + gemCert.violations());
        assertEquals(16L, gemSolved.plan().totalBaseAcquisitions().getOrDefault(shard, 0L));
        assertEquals(14L, gemSolved.plan().totalBaseAcquisitions().getOrDefault(dust, 0L));
    }

    @Test
    void p0_3_banningRecipeOrSystemNeverPromotesIntermediateToBaseSource() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace pressSys = Namespace.of("audit", "pressing");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey plate = item("audit", "iron_plate");
        ComponentStackKey casing = item("audit", "casing");

        addRecipe(
            b, pressSys, "press_plate", table, true,
            List.of(RawRecipeGraph.singleInput(b, iron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, plate, 1L))
        );
        addRecipe(
            b, crafting, "make_casing", table, true,
            List.of(RawRecipeGraph.singleInput(b, plate, 4L)), List.of(), List.of(RawRecipeGraph.output(b, casing, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile bannedSysProfile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .banSystem(pressSys)
                .build();

        // With 0 stock, banned intermediate MUST be unreachable and NOT baseSource!
        ResolvedWorldView emptyWorld = ResolvedWorldView.resolve(purified, bannedSysProfile, PlanningInventoryView.empty);
        var plateStEmpty = emptyWorld.resourceStatus(plate).orElseThrow();
        assertFalse(plateStEmpty.baseSource(), "Banning system must never promote intermediate to baseSource");
        assertEquals(ResourceCategory.unreachable, plateStEmpty.category());

        // With stock = 2, banned intermediate is inStock (still NOT baseSource), and requesting 4 MUST be Infeasible!
        PlanningInventoryView inv2 = PlanningInventoryView.builder().add(plate, 2L).build();
        ResolvedWorldView stockWorld = ResolvedWorldView.resolve(purified, bannedSysProfile, inv2);
        var plateStStock = stockWorld.resourceStatus(plate).orElseThrow();
        assertFalse(plateStStock.baseSource());
        assertEquals(ResourceCategory.inStock, plateStStock.category());

        PlanOutcome out = CirrusPlanningEngine.instance().plan(stockWorld, PlanningQuery.nonInteractive(casing, 1L));
        assertTrue(out instanceof Infeasible, "Must not fabricate banned intermediate beyond existing stock, got " + out);
    }

    @Test
    void p1_4_stockConservationAcrossStagesDeduplicatedFacilityCostAndDurabilityModeling() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace pressSys = Namespace.of("audit", "press");
        Namespace rollerSys = Namespace.of("audit", "roller");
        Namespace smeltSys = Namespace.ofMc("smelting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey pressItem = item("audit", "press_machine");
        ComponentStackKey rollerItem = item("audit", "roller_machine");
        ComponentStackKey rareCore = item("audit", "rare_core");
        ComponentStackKey uncraftableOrigin = item("audit", "unobtainable_origin");
        ComponentStackKey gear = item("audit", "gear");
        ComponentStackKey hammer = item("audit", "hammer");
        ComponentStackKey plate = item("audit", "hammered_plate");

        // Rare core has a banned recipe (so it is NOT baseSource, only obtainable from stock).
        addRecipe(
            b, Namespace.of("audit", "banned_core_sys"), "make_core", table, true,
            List.of(RawRecipeGraph.singleInput(b, uncraftableOrigin, 1L)), List.of(), List.of(RawRecipeGraph.output(b, rareCore, 1L))
        );
        // Tier 1 furnace (8 cobble), Tier 2 press & roller (both require furnace via iron_ingot!).
        addRecipe(
            b, crafting, "craft_furnace", table, true,
            List.of(RawRecipeGraph.singleInput(b, cobble, 8L)), List.of(), List.of(RawRecipeGraph.output(b, furnaceItem, 1L))
        );
        addRecipe(
            b, smeltSys, "smelt_iron", List.of(machine("minecraft", "furnace")), false,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, iron, 1L))
        );
        addRecipe(
            b, crafting, "craft_press", table, true,
            List.of(RawRecipeGraph.singleInput(b, iron, 4L), RawRecipeGraph.singleInput(b, rareCore, 3L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, pressItem, 1L))
        );
        addRecipe(
            b, crafting, "craft_roller", table, true,
            List.of(RawRecipeGraph.singleInput(b, iron, 4L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, rollerItem, 1L))
        );
        addRecipe(
            b, pressSys, "press_gear", List.of(machine("audit", "press_machine")), false,
            List.of(RawRecipeGraph.singleInput(b, rareCore, 2L)), List.of(), List.of(RawRecipeGraph.output(b, gear, 1L))
        );
        addRecipe(
            b, rollerSys, "roll_something", List.of(machine("audit", "roller_machine")), false,
            List.of(RawRecipeGraph.singleInput(b, iron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, item("audit", "rod"), 1L))
        );

        // Durability catalyst: hammer (maxDurability=4, cost=1/batch), crafted from 2 cobble.
        addRecipe(
            b, crafting, "craft_hammer", table, true,
            List.of(RawRecipeGraph.singleInput(b, cobble, 2L)), List.of(), List.of(RawRecipeGraph.output(b, hammer, 1L))
        );
        addRecipe(
            b, crafting, "hammer_plate", table, true,
            List.of(RawRecipeGraph.singleInput(b, cobble, 1L)),
            List.of(
                new ChannelSlot(
                    ChannelSlotKind.catalyst,
                    Optional.empty(),
                    new int[]{b.internResource(hammer)},
                    1L,
                    1,
                    4,
                    Optional.empty(),
                    SlotMatchMode.identity
                )
            ),
            List.of(RawRecipeGraph.output(b, plate, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .banSystem(Namespace.of("audit", "banned_core_sys"))
                .build();

        // 1. Unified stock conservation across Stage 1 (needs 2 rareCore) + Stage 2 (press needs 3 rareCore):
        //    With stock = 4 (< 5), MUST be Infeasible (no Stage 1/2 stock race!).
        ResolvedWorldView world4 = ResolvedWorldView.resolve(
            purified,
            profile,
            PlanningInventoryView.builder().add(rareCore, 4L).build()
        );
        PlanOutcome out4 = CirrusPlanningEngine.instance().plan(world4, PlanningQuery.nonInteractive(gear, 1L));
        assertTrue(out4 instanceof Infeasible, "4 rareCore cannot satisfy Stage 2 (3) + Stage 1 (2), got " + out4);

        // With stock = 5 (== 5), MUST be Solved with exact stock consumption = 5 and pass PlanVerifier!
        ResolvedWorldView world5 = ResolvedWorldView.resolve(
            purified,
            profile,
            PlanningInventoryView.builder().add(rareCore, 5L).build()
        );
        PlanOutcome out5 = CirrusPlanningEngine.instance().plan(world5, PlanningQuery.nonInteractive(gear, 1L));
        assertTrue(out5 instanceof Solved, "5 rareCore must satisfy Stage 2 (3) + Stage 1 (2), got " + out5);
        assertEquals(5L, ((Solved) out5).plan().totalStockConsumed().getOrDefault(rareCore, 0L));

        // 2. Deduplicated facility setup cost: press + roller share furnace prerequisite -> furnace counted ONCE!
        ChannelKey pressKey = new MachineChannelKey(MachineCapabilityGroups.capabilityOf(pressSys));
        ChannelKey rollerKey = new MachineChannelKey(MachineCapabilityGroups.capabilityOf(rollerSys));
        double pressAlone = world5.computeDeduplicatedChannelSetBuildCost(Set.of(pressKey));
        double rollerAlone = world5.computeDeduplicatedChannelSetBuildCost(Set.of(rollerKey));
        double bothTogether = world5.computeDeduplicatedChannelSetBuildCost(Set.of(pressKey, rollerKey));
        assertTrue(
            bothTogether + 1e-6 < pressAlone + rollerAlone,
            "Shared furnace prerequisite must be deduplicated (both=" + bothTogether + ", sum=" + (pressAlone + rollerAlone) + ")"
        );

        // 3. Durability catalyst: player owns 1 hammer (4 uses), target needs 10 batches -> ceil(10/4)=3 hammers -> must provision 2 more!
        PlanningInventoryView inv1Hammer = PlanningInventoryView.builder().add(hammer, 1L).build();
        ResolvedWorldView durWorld = ResolvedWorldView.resolve(purified, profile, inv1Hammer);
        PlanOutcome durOut = CirrusPlanningEngine.instance().plan(durWorld, PlanningQuery.nonInteractive(plate, 10L));
        assertTrue(durOut instanceof Solved, "Expected durability plan Solved, got " + durOut);
        Solved durSolved = (Solved) durOut;
        long provisionedHammers = durSolved.plan().steps().stream()
                .filter(s -> s instanceof ProvisionChannelStep ps && ps.itemConsumed().equals(hammer))
                .mapToLong(s -> ((ProvisionChannelStep) s).count())
                .sum();
        assertEquals(2L, provisionedHammers, "1 owned hammer (4 uses) + 2 provisioned (8 uses) needed for 10 batches");

        // With allowBuildNewChannels == false and 1 hammer (4 uses), requesting 10 batches MUST be Infeasible!
        ResolvedWorldView lockedDurWorld = ResolvedWorldView.resolve(
            purified,
            profile,
            inv1Hammer,
            StrategyConfig.builder().allowBuildNewChannels(false).build()
        );
        PlanOutcome lockedDurOut = CirrusPlanningEngine.instance().plan(lockedDurWorld, PlanningQuery.nonInteractive(plate, 10L));
        assertTrue(lockedDurOut instanceof Infeasible, "Unbuildable 1 hammer (4 uses) cannot satisfy 10 batches");
    }

    @Test
    void p1_5_layer2EstCostDoesNotMultiplyOneTimeSetupAndUpdatesWitnessAtomically() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace megaSys = Namespace.of("audit", "mega_foundry");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey rawOre = item("audit", "raw_ore");
        ComponentStackKey megaMachine = item("audit", "mega_foundry_machine");
        ComponentStackKey ingot = item("audit", "mega_ingot");
        ComponentStackKey superBlock = item("audit", "super_block");

        // Expensive one-time machine: 1000 cobble -> mega_foundry_machine.
        addRecipe(
            b, crafting, "craft_mega_foundry", table, true,
            List.of(RawRecipeGraph.singleInput(b, cobble, 1000L)), List.of(), List.of(RawRecipeGraph.output(b, megaMachine, 1L))
        );
        // Marginal 1 raw_ore -> 1 ingot inside mega_foundry.
        addRecipe(
            b, megaSys, "smelt_mega_ingot", List.of(machine("audit", "mega_foundry_machine")), false,
            List.of(RawRecipeGraph.singleInput(b, rawOre, 1L)), List.of(), List.of(RawRecipeGraph.output(b, ingot, 1L))
        );
        // Downstream: 100 ingot -> 1 super_block (must NOT multiply 1000 machine setup by 100!).
        addRecipe(
            b, crafting, "craft_super_block", table, true,
            List.of(RawRecipeGraph.singleInput(b, ingot, 100L)), List.of(), List.of(RawRecipeGraph.output(b, superBlock, 1L))
        );

        // Also test atomic witness update: expensive route vs cheaper route to target_x.
        ComponentStackKey targetX = item("audit", "target_x");
        ComponentStackKey expMat = item("audit", "exp_mat");
        addRecipe(
            b, crafting, "expensive_x", table, true,
            List.of(RawRecipeGraph.singleInput(b, expMat, 50L)), List.of(), List.of(RawRecipeGraph.output(b, targetX, 1L))
        );
        addRecipe(
            b, crafting, "cheap_x", table, true,
            List.of(RawRecipeGraph.singleInput(b, cobble, 2L)), List.of(), List.of(RawRecipeGraph.output(b, targetX, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, WorldPlanningProfile.defaults(), PlanningInventoryView.empty);

        double ingotEst = world.resourceStatus(ingot).orElseThrow().estimatedUnitCost();
        double blockEst = world.resourceStatus(superBlock).orElseThrow().estimatedUnitCost();
        assertTrue(ingotEst < 10.0, "Pure marginal cost of ingot must not include 1000 machine setup, got " + ingotEst);
        assertTrue(blockEst < 500.0, "Downstream block cost must not multiply 1000 machine setup by 100, got " + blockEst);
        assertFalse(world.estimatedPrereqChannelsOf(purified.resourceIdOf(superBlock)).isEmpty());

        CompiledRecipeKey witnessX = world.acyclicWitnessRecipeOf(purified.resourceIdOf(targetX));
        assertNotNull(witnessX);
        assertEquals(
            ResourceLocation.fromNamespaceAndPath("audit", "cheap_x"),
            witnessX.explicitRecipeId().orElseThrow(),
            "Witness recipe must atomically match the cheaper relaxed path"
        );
    }

    @Test
    void p1_6_multiCandidateStockOnlySlotAndFixedChargeBranchAndBound() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace fabSys = Namespace.of("audit", "fabricator");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // 1. Multi-candidate stock-only recycling overlay (P7 recycling back-edge via stockWakeup):
        //    ingot has normal producer raw -> ingot, plus salvage({scrapA, scrapB}, 2) -> 1 ingot,
        //    and scrapA/scrapB are crafted from ingot (so salvage moves to stockWakeup = stockOnly!).
        ComponentStackKey baseMat = item("audit", "base_mat");
        ComponentStackKey fabMachine = item("audit", "fab_machine");
        ComponentStackKey widget = item("audit", "widget");

        // Fixed-charge test: hand craft widget costs 8 base_mat; fabMachine costs 50 base_mat to build, then 1 base_mat/widget.
        addRecipe(
            b, crafting, "craft_fab", table, true,
            List.of(RawRecipeGraph.singleInput(b, baseMat, 50L)), List.of(), List.of(RawRecipeGraph.output(b, fabMachine, 1L))
        );
        addRecipe(
            b, crafting, "hand_widget", table, true,
            List.of(RawRecipeGraph.singleInput(b, baseMat, 8L)), List.of(), List.of(RawRecipeGraph.output(b, widget, 1L))
        );
        addRecipe(
            b, fabSys, "fab_widget", List.of(machine("audit", "fab_machine")), false,
            List.of(RawRecipeGraph.singleInput(b, baseMat, 1L)), List.of(), List.of(RawRecipeGraph.output(b, widget, 1L))
        );

        // Multi-candidate stock-only wakeup: 55 composting mass-sink recipes into metal (moving the entire
        // composter system to stockWakeup = stockOnly!), including one multi-candidate {scrapA, scrapB} (amt 2) -> 1 metal!
        Namespace composterSys = Namespace.ofMc("composting");
        ComponentStackKey scrapA = item("audit", "scrap_a");
        ComponentStackKey scrapB = item("audit", "scrap_b");
        ComponentStackKey metal = item("audit", "metal");
        ComponentStackKey rawMetal = item("audit", "raw_metal");
        addRecipe(
            b, crafting, "smelt_metal", table, true,
            List.of(RawRecipeGraph.singleInput(b, rawMetal, 20L)), List.of(), List.of(RawRecipeGraph.output(b, metal, 1L))
        );
        for (int i = 0; i < 54; i++) {
            addRecipe(
                b, composterSys, "compost_filler_" + i, table, true,
                List.of(RawRecipeGraph.singleInput(b, item("audit", "plant_" + i), 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, metal, 1L))
            );
        }
        addRecipe(
            b, composterSys, "recycle_scrap", table, true,
            List.of(RawRecipeGraph.poolInput(b, Optional.empty(), List.of(scrapA, scrapB), 2L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, metal, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        PlanningInventoryView inv = PlanningInventoryView.builder()
                .add(scrapA, 4L)
                .add(scrapB, 4L)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, WorldPlanningProfile.defaults(), inv);

        // Multi-candidate stock-only recycling must combine 4 scrapA (2 batches) + 4 scrapB (2 batches) = 4 metal with 0 rawMetal!
        PlanOutcome recycleOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(metal, 4L));
        assertTrue(recycleOut instanceof Solved, "Expected multi-candidate stockOnly plan Solved, got " + recycleOut);
        Solved recycleSolved = (Solved) recycleOut;
        assertEquals(0L, recycleSolved.plan().totalBaseAcquisitions().getOrDefault(rawMetal, 0L));
        assertEquals(4L, recycleSolved.plan().totalStockConsumed().getOrDefault(scrapA, 0L));
        assertEquals(4L, recycleSolved.plan().totalStockConsumed().getOrDefault(scrapB, 0L));
        long overlayCount = recycleSolved.plan().steps().stream().filter(s -> s instanceof StockOverlayStep).count();
        assertEquals(2L, overlayCount, "Expected 2 concrete StockOverlayStep slices combining scrapA and scrapB");

        // Fixed-Charge B&B: for 1 widget, hand route (8) beats fabricator (51); for 20 widgets, fabricator (70) beats hand (160)!
        PlanOutcome smallOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(widget, 1L));
        assertTrue(smallOut instanceof Solved);
        assertTrue(((Solved) smallOut).plan().provisionedChannels().isEmpty(), "1 widget should use zero-setup hand craft");

        PlanOutcome largeOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(widget, 20L));
        assertTrue(largeOut instanceof Solved);
        assertFalse(((Solved) largeOut).plan().provisionedChannels().isEmpty(), "20 widgets should build fabricator via Fixed-Charge B&B");
    }

    @Test
    void p2_7_layer1LosslessTransformsExactComponentOwnershipAndServiceLiveChannelPredicates() {
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // 1. Part A1 multi-modifier preservation, Part A2 non-clique ring rejection, Part B craft->unpack preservation,
        //    and IsomorphicChannelMerge slot-shape preservation.
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        List<ComponentStackKey> cloths = List.of(
            item("audit", "cloth_0"),
            item("audit", "cloth_1"),
            item("audit", "cloth_2"),
            item("audit", "cloth_3"),
            item("audit", "cloth_4")
        );
        ComponentStackKey dyeA = item("audit", "red_dye");
        ComponentStackKey dyeB = item("audit", "red_petal");
        ComponentStackKey fiber = item("audit", "fiber");
        addRecipe(
            b, crafting, "weave_cloth0", table, true,
            List.of(RawRecipeGraph.singleInput(b, fiber, 2L)), List.of(), List.of(RawRecipeGraph.output(b, cloths.get(0), 1L))
        );
        for (int i = 0; i < cloths.size(); i++) {
            addRecipe(
                b, crafting, "dye_cloth_" + i, table, true,
                List.of(
                    RawRecipeGraph.poolInput(b, Optional.empty(), cloths, 1L),
                    RawRecipeGraph.singleInput(b, i == 1 ? dyeA : item("audit", "dye_" + i), 1L)
                ),
                List.of(),
                List.of(RawRecipeGraph.output(b, cloths.get(i), 1L))
            );
        }
        // Second modifier recipe for cloth_1 using dyeB instead of dyeA!
        addRecipe(
            b, crafting, "dye_cloth_1_alt_mod", table, true,
            List.of(
                RawRecipeGraph.poolInput(b, Optional.empty(), cloths, 1L),
                RawRecipeGraph.singleInput(b, dyeB, 1L)
            ),
            List.of(),
            List.of(RawRecipeGraph.output(b, cloths.get(1), 1L))
        );

        // Non-clique 5-ring (average symmetric degree == 2.0, NOT a clique: r0 has no direct edge to r2!).
        List<ComponentStackKey> ring = List.of(
            item("audit", "r0"),
            item("audit", "r1"),
            item("audit", "r2"),
            item("audit", "r3"),
            item("audit", "r4")
        );
        for (int i = 0; i < ring.size(); i++) {
            int nxt = (i + 1) % ring.size();
            addRecipe(
                b, crafting, "ring_fwd_" + i, table, true,
                List.of(RawRecipeGraph.singleInput(b, ring.get(i), 1L)), List.of(), List.of(RawRecipeGraph.output(b, ring.get(nxt), 1L))
            );
            addRecipe(
                b, crafting, "ring_rev_" + i, table, true,
                List.of(RawRecipeGraph.singleInput(b, ring.get(nxt), 1L)), List.of(), List.of(RawRecipeGraph.output(b, ring.get(i), 1L))
            );
        }

        // Part B: packing pair nugget_bar <-> block_bar where block_bar has an external producer super_ore -> block_bar!
        ComponentStackKey superOre = item("audit", "super_ore");
        ComponentStackKey barIngot = item("audit", "bar_ingot");
        ComponentStackKey barBlock = item("audit", "bar_block");
        addRecipe(
            b, crafting, "pack_bar", table, true,
            List.of(RawRecipeGraph.singleInput(b, barIngot, 9L)), List.of(), List.of(RawRecipeGraph.output(b, barBlock, 1L))
        );
        addRecipe(
            b, crafting, "unpack_bar", table, true,
            List.of(RawRecipeGraph.singleInput(b, barBlock, 1L)), List.of(), List.of(RawRecipeGraph.output(b, barIngot, 9L))
        );
        addRecipe(
            b, crafting, "smelt_super_ore_to_block", table, true,
            List.of(RawRecipeGraph.singleInput(b, superOre, 1L)), List.of(), List.of(RawRecipeGraph.output(b, barBlock, 1L))
        );

        // IsomorphicChannelMerge: two recipes with different slot split shapes ([1, 1] vs [2]) must NOT be merged.
        ComponentStackKey copper = item("audit", "copper");
        ComponentStackKey wire = item("audit", "wire");
        addRecipe(
            b, crafting, "wire_two_slots", table, true,
            List.of(RawRecipeGraph.singleInput(b, copper, 1L), RawRecipeGraph.singleInput(b, copper, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, wire, 1L))
        );
        addRecipe(
            b, Namespace.of("audit", "wiremill"), "wire_one_slot", table, true,
            List.of(RawRecipeGraph.singleInput(b, copper, 2L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, wire, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());

        // Check Part A1: BOTH red_dye and red_petal star edges preserved for cloth_1!
        int cloth1Id = purified.resourceIdOf(cloths.get(1));
        var vf = purified.variantFamiliesOf(cloth1Id).get(0);
        assertEquals(2, vf.starEdgesOf(cloth1Id).size(), "Both distinct modifier recipes must be preserved in VariantFamily");

        // Check Part A2: 5-ring MUST NOT be collapsed into a fake star family!
        assertTrue(purified.variantFamiliesOf(purified.resourceIdOf(ring.get(0))).isEmpty());

        // Check Part B: crafting bar_ingot via super_ore -> bar_block -> 9 bar_ingot MUST remain feasible!
        ResolvedWorldView packWorld = ResolvedWorldView.resolve(purified, WorldPlanningProfile.defaults(), PlanningInventoryView.empty);
        PlanOutcome barOut = CirrusPlanningEngine.instance().plan(packWorld, PlanningQuery.nonInteractive(barIngot, 9L));
        assertTrue(barOut instanceof Solved, "Craft->unpack path super_ore -> bar_block -> bar_ingot must stay reachable");
        assertEquals(1L, ((Solved) barOut).plan().totalBaseAcquisitions().getOrDefault(superOre, 0L));

        // Check IsomorphicChannelMerge: 2-slot recipe and 1-slot recipe kept as 2 distinct LogicalRecipes!
        assertEquals(2, purified.mainPrimaryProducersOf(purified.resourceIdOf(wire)).length);

        // 2. Exact component semantics in checkChannelOwned + live ChannelSlot predicate binding in CirrusPlanningService!
        RawRecipeGraph.Builder b2 = RawRecipeGraph.builder(2L);
        ComponentStackKey bareWand = item("audit", "wand");
        ComponentStackKey tier2Wand = itemComp("audit", "wand", "{\"tier\":2}");
        ComponentStackKey bareCrystal = item("audit", "crystal");
        ComponentStackKey pureCrystal = itemComp("audit", "crystal", "{\"pure\":true}");
        ComponentStackKey focus = item("audit", "arcane_focus");
        ComponentStackKey relic = item("audit", "relic");

        // Exact component catalyst requirement: requires tier2Wand (identityAndComponent).
        addRecipe(
            b2, crafting, "make_focus", table, true,
            List.of(RawRecipeGraph.singleInput(b2, bareCrystal, 1L)),
            List.of(
                new ChannelSlot(
                    ChannelSlotKind.catalyst,
                    Optional.empty(),
                    new int[]{b2.internResource(tier2Wand)},
                    1L,
                    0,
                    0,
                    Optional.empty(),
                    SlotMatchMode.identityAndComponent
                )
            ),
            List.of(RawRecipeGraph.output(b2, focus, 1L))
        );

        // Live predicate on BOTH ConsumedInputSlot AND ChannelSlot (empty static candidates, matched only from player inventory!).
        SlotResourcePredicate purePred = new SlotResourcePredicate() {
            @Override
            public boolean matches(ComponentStackKey candidate) {
                return candidate.equals(pureCrystal);
            }

            @Override
            public String semanticSignature() {
                return "audit:pure_crystal";
            }
        };
        SlotResourcePredicate wandPred = new SlotResourcePredicate() {
            @Override
            public boolean matches(ComponentStackKey candidate) {
                return candidate.equals(tier2Wand);
            }

            @Override
            public String semanticSignature() {
                return "audit:tier2_wand";
            }
        };
        addRecipe(
            b2, crafting, "make_relic_pred", table, true,
            List.of(new ConsumedInputSlot(Optional.empty(), new int[0], 1L, SlotMatchMode.identityAndComponent, Optional.of(purePred))),
            List.of(new ChannelSlot(ChannelSlotKind.catalyst, Optional.empty(), new int[0], 1L, 0, 0, Optional.of(wandPred), SlotMatchMode.identityAndComponent)),
            List.of(RawRecipeGraph.output(b2, relic, 1L))
        );

        PurifiedRecipeGraph purified2 = RecipeGraphPurifier.defaults().run(b2.build());

        // Inventory with ONLY bareWand must NOT own the tier2Wand catalyst channel!
        ResolvedWorldView bareInvWorld = ResolvedWorldView.resolve(
            purified2,
            WorldPlanningProfile.defaults(),
            PlanningInventoryView.builder().add(bareWand, 1L).build()
        );
        ChannelKey wandChKey = new CatalystChannelKey(Optional.empty(), List.of(tier2Wand));
        ChannelStatus bareSt = bareInvWorld.channelStatus(wandChKey).orElseThrow();
        assertFalse(bareSt instanceof Owned, "Bare wand must NOT satisfy component-bearing tier2Wand catalyst channel");

        // Inventory with exact tier2Wand MUST own the channel!
        ResolvedWorldView exactInvWorld = ResolvedWorldView.resolve(
            purified2,
            WorldPlanningProfile.defaults(),
            PlanningInventoryView.builder().add(tier2Wand, 1L).build()
        );
        assertTrue(exactInvWorld.channelStatus(wandChKey).orElseThrow() instanceof Owned);

        // CirrusPlanningService.planOnce with live inventory holding pureCrystal + tier2Wand must bind BOTH predicates
        // and produce a verified CraftStep whose SlotBinding points directly to pureCrystal!
        CirrusPlanningService service = new CirrusPlanningService(purified2);
        InventorySnapshot liveSnap = new InventorySnapshot(
            new StockLedger(Map.of(pureCrystal, 1L, tier2Wand, 1L)),
            StockLedger.empty
        );
        PlanningContext ctx = new PlanningContext(
            liveSnap,
            FacilitySnapshot.empty,
            new DefaultAcquisitionOracle(service.compiledView()),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(relic, 1L)),
            ctx,
            PlanningProfile.fromStrategy("balanced", "Balanced", StrategyConfig.builder().build()),
            new PlanningBudget(Duration.ofSeconds(2), Duration.ofSeconds(5), 2000, 4000, 1, 0, false, false)
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), "Live ChannelSlot & InputSlot predicates must resolve cleanly");
        assertEquals(1, res.paretoPlans().size());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "Service plan certificate must be genuinely verified: " + plan.certificate().violations());

        CraftStep craftStep = plan.steps().stream()
                .filter(s -> s instanceof CraftStep)
                .map(s -> (CraftStep) s)
                .findFirst()
                .orElseThrow();
        var slot0 = craftStep.slotBindings().get(0);
        assertNotNull(slot0);
        assertEquals(pureCrystal, slot0.chosenResource());
    }
}
