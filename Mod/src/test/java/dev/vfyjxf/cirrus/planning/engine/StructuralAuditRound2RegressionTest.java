package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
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
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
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
import dev.vfyjxf.cirrus.planning.engine.ConsumableFlowSolver.FlowSolution;
import dev.vfyjxf.cirrus.planning.engine.DeterministicPlanScheduler.PlannedFlowPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ExecutionPhase;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SteadyCycleLoopStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PlanMetrics;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ActiveCone;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConeAction;
import dev.vfyjxf.cirrus.planning.engine.ProductionConeBuilder.ConePolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelDemandSpec;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic regression tests for all 7 structural audit round-2 invariants,
 * each certified against the upgraded world-truth {@link PlanVerifier}.
 */
class StructuralAuditRound2RegressionTest {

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
            Optional.of(ResourceLocation.fromNamespaceAndPath("audit2", idPath)),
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

    private static ConsumedInputSlot singleIn(int resId, long amt) {
        return new ConsumedInputSlot(Optional.empty(), new int[]{resId}, amt, SlotMatchMode.identity, Optional.empty());
    }

    private static PlanningRequest buildRequest(
        CirrusPlanningService service,
        ComponentStackKey target,
        long amount,
        InventorySnapshot inv,
        FacilitySnapshot fac
    ) {
        PlanningContext ctx = new PlanningContext(
            inv,
            fac,
            new DefaultAcquisitionOracle(service.compiledView()),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        return new PlanningRequest(
            List.of(new TargetDemand(target, amount)),
            ctx,
            PlanningProfile.fromStrategy("balanced", "Balanced", StrategyConfig.builder().build()),
            new PlanningBudget(Duration.ofSeconds(5), Duration.ofSeconds(10), 2000, 4000, 1, 0, false, false)
        );
    }

    @Test
    void test1_ownedInventoryAssetLedgerPreventsDoubleCountingAndIngredientConsumption() {
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace smelting = Namespace.ofMc("smelting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));
        List<MachineEntry> furnaceList = List.of(machine("minecraft", "furnace"));

        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey stick = item("minecraft", "stick");
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey hammer = item("audit2", "durability_hammer");
        ComponentStackKey plate = item("audit2", "iron_plate");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        ComponentStackKey blastFurnace = item("minecraft", "blast_furnace");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(201L);
        int rawIronId = b.internResource(rawIron);
        int ironId = b.internResource(iron);
        int stickId = b.internResource(stick);
        int cobbleId = b.internResource(cobble);
        int hammerId = b.internResource(hammer);
        int plateId = b.internResource(plate);
        int furnaceId = b.internResource(furnaceItem);
        int blastId = b.internResource(blastFurnace);

        // Smelt raw_iron -> iron in furnace.
        addRecipe(
            b,
            smelting,
            "smelt_iron",
            furnaceList,
            false,
            List.of(singleIn(rawIronId, 1L)),
            List.of(),
            List.of(new OutputSlot(ironId, 1L, 1.0f))
        );
        // Craft furnace from 8 cobble.
        addRecipe(
            b,
            crafting,
            "craft_furnace",
            table,
            true,
            List.of(singleIn(cobbleId, 8L)),
            List.of(),
            List.of(new OutputSlot(furnaceId, 1L, 1.0f))
        );
        // Craft durability hammer (maxDur=10) from 2 iron + 1 stick.
        addRecipe(
            b,
            crafting,
            "craft_hammer",
            table,
            true,
            List.of(singleIn(ironId, 2L), singleIn(stickId, 1L)),
            List.of(),
            List.of(new OutputSlot(hammerId, 1L, 1.0f))
        );
        // Hammer 1 iron -> 1 plate using 1 durability of hammer (max 10).
        addRecipe(
            b,
            crafting,
            "hammer_plate",
            table,
            true,
            List.of(singleIn(ironId, 1L)),
            List.of(
                new ChannelSlot(
                    ChannelSlotKind.catalyst,
                    Optional.empty(),
                    new int[]{hammerId},
                    1L,
                    1,
                    10,
                    Optional.empty(),
                    SlotMatchMode.identity
                )
            ),
            List.of(new OutputSlot(plateId, 1L, 1.0f))
        );
        // Craft blast_furnace from 1 furnace + 5 iron.
        addRecipe(
            b,
            crafting,
            "craft_blast",
            table,
            true,
            List.of(singleIn(furnaceId, 1L), singleIn(ironId, 5L)),
            List.of(),
            List.of(new OutputSlot(blastId, 1L, 1.0f))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                .toBuilder()
                .promoteBaseSource(rawIron)
                .promoteBaseSource(stick)
                .promoteBaseSource(cobble)
                .build();

        // Sub-case A: Inventory has 1 hammer (dur=10) and 1 furnace; task needs 25 plates -> needs 3 hammers total!
        PlanningInventoryView inv = PlanningInventoryView.builder()
                .add(hammer, 1L)
                .add(furnaceItem, 1L)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, inv);

        assertEquals(1L, world.lockedOwnedInventoryAmount(hammer), "1 inventory hammer must be locked into Owned");
        assertEquals(0L, world.resourceStatus(hammer).orElseThrow().stockAmount(), "Locked hammer cannot remain in consumable stock");
        assertEquals(1L, world.lockedOwnedInventoryAmount(furnaceItem), "1 inventory furnace must be locked into Owned");
        assertEquals(0L, world.resourceStatus(furnaceItem).orElseThrow().stockAmount(), "Locked furnace cannot remain in consumable stock");

        PlanOutcome outPlates = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(plate, 25L));
        assertTrue(outPlates instanceof Solved, "Expected Solved for 25 plates, got " + outPlates);
        ExecutionGraph plateExec = ((Solved) outPlates).plan();
        VerificationCertificate plateCert = PlanVerifier.verify(world, plateExec, Map.of(purified.resourceIdOf(plate), 25L));
        assertTrue(plateCert.valid(), "PlanVerifier must certify 25-plate plan: " + plateCert.violations());

        assertEquals(0L, plateExec.totalStockConsumed().getOrDefault(hammer, 0L), "Must NEVER consume locked inventory hammer as stock");
        long hammersProvisioned = plateExec.steps().stream()
                .filter(s -> s instanceof ProvisionChannelStep p && p.itemConsumed().equals(hammer))
                .mapToLong(s -> ((ProvisionChannelStep) s).count())
                .sum();
        assertEquals(2L, hammersProvisioned, "Must provision 2 NEW hammers (1 locked Owned + 2 newly built = 3 physical hammers)");
        long hammersCrafted = plateExec.steps().stream()
                .filter(s -> s instanceof CraftBatchStep cb && cb.producedOutputs().containsKey(hammer))
                .mapToLong(s -> ((CraftBatchStep) s).producedOutputs().get(hammer))
                .sum();
        assertEquals(2L, hammersCrafted, "Must physically craft 2 new hammers");

        // Sub-case B: Crafting blast_furnace (consumes 1 furnace + 5 iron) must NOT consume the locked Owned furnace!
        PlanOutcome outBlast = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(blastFurnace, 1L));
        assertTrue(outBlast instanceof Solved, "Expected Solved for blast_furnace, got " + outBlast);
        ExecutionGraph blastExec = ((Solved) outBlast).plan();
        VerificationCertificate blastCert = PlanVerifier.verify(world, blastExec, Map.of(purified.resourceIdOf(blastFurnace), 1L));
        assertTrue(blastCert.valid(), "PlanVerifier must certify blast_furnace plan: " + blastCert.violations());
        assertEquals(0L, blastExec.totalStockConsumed().getOrDefault(furnaceItem, 0L), "Must NOT double-spend locked Owned furnace as ingredient");
        assertEquals(8L, blastExec.totalBaseAcquisitions().getOrDefault(cobble, 0L), "Must craft a fresh furnace from 8 cobble");

        // Sub-case C: Tampered graph attempting ConsumeStockStep on locked hammer must be rejected by PlanVerifier!
        ExecutionGraph tampered = new ExecutionGraph(
            List.of(new ConsumeStockStep(0, ExecutionPhase.primaryProduction, hammer, 1L)),
            List.of(),
            Map.of(),
            Map.of(hammer, 1L),
            Map.of()
        );
        VerificationCertificate tamperedCert = PlanVerifier.verify(world, tampered, Map.of(purified.resourceIdOf(hammer), 1L));
        assertFalse(tamperedCert.valid(), "PlanVerifier must reject consuming stock that is locked into Owned");
    }

    @Test
    void test2_stage2DurabilityAndStage3IntegerRoundingShortfallClosure() {
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace pressSys = Namespace.of("audit2", "press");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));
        List<MachineEntry> pressList = List.of(machine("audit2", "press_machine"));

        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey stick = item("minecraft", "stick");
        ComponentStackKey hammer = item("audit2", "tier1_hammer");
        ComponentStackKey plate = item("audit2", "hammered_plate");
        ComponentStackKey pressItem = item("audit2", "press_machine");
        ComponentStackKey gear = item("audit2", "precision_gear");
        ComponentStackKey widget = item("audit2", "pressed_widget");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(202L);
        int ironId = b.internResource(iron);
        int stickId = b.internResource(stick);
        int hammerId = b.internResource(hammer);
        int plateId = b.internResource(plate);
        int pressId = b.internResource(pressItem);
        int gearId = b.internResource(gear);
        int widgetId = b.internResource(widget);

        // Tier 1 hammer (maxDur=4) built by hand.
        addRecipe(
            b,
            crafting,
            "build_hammer",
            table,
            true,
            List.of(singleIn(ironId, 1L), singleIn(stickId, 1L)),
            List.of(),
            List.of(new OutputSlot(hammerId, 1L, 1.0f))
        );
        // Plate uses 1 durability of tier1_hammer (maxDur=4).
        addRecipe(
            b,
            crafting,
            "hammer_plate",
            table,
            true,
            List.of(singleIn(ironId, 1L)),
            List.of(
                new ChannelSlot(
                    ChannelSlotKind.catalyst,
                    Optional.empty(),
                    new int[]{hammerId},
                    1L,
                    1,
                    4,
                    Optional.empty(),
                    SlotMatchMode.identity
                )
            ),
            List.of(new OutputSlot(plateId, 1L, 1.0f))
        );
        // Tier 2 press_machine requires 6 hammered_plate -> Stage 2 itself consumes 6 durability (2 hammers)!
        addRecipe(
            b,
            crafting,
            "build_press",
            table,
            true,
            List.of(singleIn(plateId, 6L)),
            List.of(),
            List.of(new OutputSlot(pressId, 1L, 1.0f))
        );
        // Non-baseSource intermediate gear: 2 iron -> 1 gear.
        addRecipe(
            b,
            crafting,
            "craft_gear",
            table,
            true,
            List.of(singleIn(ironId, 2L)),
            List.of(),
            List.of(new OutputSlot(gearId, 1L, 1.0f))
        );
        // Press recipe: 4 gear -> 4 widget. Asking for 1 widget gives fractional LP demand = 0.25 batches = 1.0 gear!
        addRecipe(
            b,
            pressSys,
            "press_widget",
            pressList,
            false,
            List.of(singleIn(gearId, 4L)),
            List.of(),
            List.of(new OutputSlot(widgetId, 4L, 1.0f))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                .toBuilder()
                .promoteBaseSource(iron)
                .promoteBaseSource(stick)
                .build();

        // Inventory has 1 gear (fractional LP demand 1.0 <= stock 1 < integer batch demand 4!), 0 hammers, 0 presses!
        PlanningInventoryView inv = PlanningInventoryView.builder().add(gear, 1L).build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, inv);

        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(widget, 1L));
        assertTrue(out instanceof Solved, "Expected Solved closing BOTH Stage 2 durability and Stage 3 integer shortfall, got " + out);
        ExecutionGraph exec = ((Solved) out).plan();
        VerificationCertificate cert = PlanVerifier.verify(world, exec, Map.of(purified.resourceIdOf(widget), 1L));
        assertTrue(cert.valid(), "PlanVerifier must certify complete plan: " + cert.violations());

        long hammersProv = exec.steps().stream()
                .filter(s -> s instanceof ProvisionChannelStep p && p.itemConsumed().equals(hammer))
                .mapToLong(s -> ((ProvisionChannelStep) s).count())
                .sum();
        assertEquals(2L, hammersProv, "Stage 2 building press_machine (6 plates) must provision 2 durability hammers (cap 8 >= 6)");

        long gearsCrafted = exec.steps().stream()
                .filter(s -> s instanceof CraftBatchStep cb && cb.producedOutputs().containsKey(gear))
                .mapToLong(s -> ((CraftBatchStep) s).producedOutputs().get(gear))
                .sum();
        assertEquals(3L, gearsCrafted, "Integer rounding 4 gears - 1 stock gear must craft 3 supplementary gears");
        assertEquals(1L, exec.totalStockConsumed().getOrDefault(gear, 0L), "Should consume 1 stocked gear");
    }

    @Test
    void test3_planVerifierWorldTruthChecksAndChanceOutputAndServiceHardGate() {
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace washSys = Namespace.of("audit2", "washer");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));
        List<MachineEntry> washerList = List.of(machine("audit2", "ore_washer"));

        ComponentStackKey ore = item("audit2", "raw_ore");
        ComponentStackKey cleanOre = item("audit2", "clean_ore");
        ComponentStackKey rareDust = item("audit2", "rare_dust");
        ComponentStackKey washerItem = item("audit2", "ore_washer");
        ComponentStackKey iron = item("minecraft", "iron_ingot");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(203L);
        int oreId = b.internResource(ore);
        int cleanId = b.internResource(cleanOre);
        int rareId = b.internResource(rareDust);
        int washerId = b.internResource(washerItem);
        int ironId = b.internResource(iron);

        addRecipe(
            b,
            crafting,
            "craft_washer",
            table,
            true,
            List.of(singleIn(ironId, 4L)),
            List.of(),
            List.of(new OutputSlot(washerId, 1L, 1.0f))
        );
        // 1 raw_ore -> 1 clean_ore (100%) + 1 rare_dust (5% chance!).
        addRecipe(
            b,
            washSys,
            "wash_ore",
            washerList,
            false,
            List.of(singleIn(oreId, 1L)),
            List.of(),
            List.of(new OutputSlot(cleanId, 1L, 1.0f), new OutputSlot(rareId, 1L, 0.05f))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                .toBuilder()
                .promoteBaseSource(ore)
                .promoteBaseSource(iron)
                .ownMachine(machine("audit2", "ore_washer"), 1)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

        // Sub-case B1: 1 batch of 5% chance recipe must NOT fabricate 1 rare_dust!
        PlanOutcome cleanOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(cleanOre, 1L));
        assertTrue(cleanOut instanceof Solved, "Expected clean_ore Solved, got " + cleanOut);
        ExecutionGraph cleanExec = ((Solved) cleanOut).plan();
        assertTrue(PlanVerifier.verify(world, cleanExec, Map.of(purified.resourceIdOf(cleanOre), 1L)).valid());
        assertEquals(0L, cleanExec.totalSurplusByproducts().getOrDefault(rareDust, 0L), "1 batch at 5% chance must yield 0 rare_dust");

        // Sub-case B2: Requesting 1 rare_dust (5% chance) MUST run 20 batches!
        PlanOutcome rareOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(rareDust, 1L));
        assertTrue(rareOut instanceof Solved, "Expected rare_dust Solved, got " + rareOut);
        ExecutionGraph rareExec = ((Solved) rareOut).plan();
        assertTrue(PlanVerifier.verify(world, rareExec, Map.of(purified.resourceIdOf(rareDust), 1L)).valid());
        long washBatches = rareExec.steps().stream()
                .filter(s -> s instanceof CraftBatchStep cb && cb.producedOutputs().containsKey(rareDust))
                .mapToLong(s -> ((CraftBatchStep) s).batches())
                .sum();
        assertEquals(20L, washBatches, "1 rare_dust at 5% chance must require 20 full batches");
        assertEquals(20L, rareExec.totalBaseAcquisitions().getOrDefault(ore, 0L));

        // Sub-case A: Tamper ExecutionGraph (stoichiometry, missing channel, banned recipe) -> PlanVerifier MUST reject!
        CraftBatchStep legitCraft = cleanExec.steps().stream()
                .filter(s -> s instanceof CraftBatchStep)
                .map(s -> (CraftBatchStep) s)
                .findFirst()
                .orElseThrow();

        // Tamper 1: Inflated output stoichiometry (1 ore -> 2 clean_ore).
        CraftBatchStep inflatedCraft = new CraftBatchStep(
            legitCraft.stepIndex(),
            legitCraft.phase(),
            legitCraft.recipeKey(),
            legitCraft.systemId(),
            legitCraft.batches(),
            legitCraft.consumedInputs(),
            Map.of(cleanOre, 2L),
            Map.of(),
            legitCraft.requiredChannels(),
            legitCraft.durationTicksPerBatch(),
            legitCraft.energyFePerBatch(),
            legitCraft.slotBindings(),
            legitCraft.channelBindings()
        );
        List<ScheduledStep> inflatedSteps = new ArrayList<>(cleanExec.steps());
        inflatedSteps.set(legitCraft.stepIndex(), inflatedCraft);
        ExecutionGraph inflatedGraph = new ExecutionGraph(
            inflatedSteps,
            cleanExec.provisionedChannels(),
            cleanExec.totalBaseAcquisitions(),
            cleanExec.totalStockConsumed(),
            Map.of(cleanOre, 1L)
        );
        VerificationCertificate inflatedCert = PlanVerifier.verify(world, inflatedGraph, Map.of(purified.resourceIdOf(cleanOre), 1L));
        assertFalse(inflatedCert.valid(), "PlanVerifier must reject tampered output stoichiometry");

        // Tamper 2: Strip requiredChannels from CraftBatchStep.
        CraftBatchStep strippedChannels = new CraftBatchStep(
            legitCraft.stepIndex(),
            legitCraft.phase(),
            legitCraft.recipeKey(),
            legitCraft.systemId(),
            legitCraft.batches(),
            legitCraft.consumedInputs(),
            legitCraft.producedOutputs(),
            legitCraft.carrierReturnByproducts(),
            List.of(),
            legitCraft.durationTicksPerBatch(),
            legitCraft.energyFePerBatch(),
            legitCraft.slotBindings(),
            List.of()
        );
        List<ScheduledStep> strippedSteps = new ArrayList<>(cleanExec.steps());
        strippedSteps.set(legitCraft.stepIndex(), strippedChannels);
        ExecutionGraph strippedGraph = new ExecutionGraph(
            strippedSteps,
            cleanExec.provisionedChannels(),
            cleanExec.totalBaseAcquisitions(),
            cleanExec.totalStockConsumed(),
            cleanExec.totalSurplusByproducts()
        );
        VerificationCertificate strippedCert = PlanVerifier.verify(world, strippedGraph, Map.of(purified.resourceIdOf(cleanOre), 1L));
        assertFalse(strippedCert.valid(), "PlanVerifier must reject CraftBatchStep missing requiredChannels");
        assertFalse(strippedCert.machinesAndCatalystsSatisfied());

        // Tamper 3: Verify against a profile that bans wash_ore.
        WorldPlanningProfile bannedProfile = profile.toBuilder().banRecipe(legitCraft.recipeKey()).build();
        ResolvedWorldView bannedWorld = ResolvedWorldView.resolve(purified, bannedProfile, PlanningInventoryView.empty);
        VerificationCertificate bannedCert = PlanVerifier.verify(bannedWorld, cleanExec, Map.of(purified.resourceIdOf(cleanOre), 1L));
        assertFalse(bannedCert.valid(), "PlanVerifier must reject banned recipe in ExecutionGraph");

        // Sub-case C: CirrusPlanningService hard gate NEVER returns feasible when verifyProjectedPlan fails!
        CirrusPlanningService service = new CirrusPlanningService(purified);
        PlanningRequest req = buildRequest(service, cleanOre, 1L, InventorySnapshot.empty, FacilitySnapshot.empty);
        Solved tamperedSolved = new Solved(
            strippedGraph,
            List.of(),
            new PlanMetrics(10L, 0L, 10L, 1, 0, 2, 1, 1.0)
        );
        PlanningResult gatedResult = service.projectOutcome(
            tamperedSolved,
            world,
            req,
            world.strategy(),
            new LinkedHashMap<>(),
            new LinkedHashMap<>(),
            Set.of()
        );
        assertNotEquals(PlanningStatus.feasible, gatedResult.status(), "Service must NEVER return feasible when PlanVerifier fails");
        assertTrue(gatedResult.paretoPlans().isEmpty(), "Failed verification must not emit executable plans");
        assertTrue(gatedResult.diagnostics().conflictDiagnosis().isPresent(), "Violations must be surfaced in ConflictDiagnosis");
        assertFalse(gatedResult.diagnostics().conflictDiagnosis().get().minimalConflictRuleIds().isEmpty());
    }

    @Test
    void test4_sccSubBatchStockSeedAndSteadyState3000BatchesAndDynamicThreeProducerSplit() {
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // Sub-case A: Cycle alpha <-> beta where stock[alpha]=1 < per-batch consume 3, while beta has full seed!
        {
            ComponentStackKey ore = item("audit2", "cycle_ore");
            ComponentStackKey gold = item("audit2", "cycle_gold");
            ComponentStackKey alpha = item("audit2", "cycle_alpha");
            ComponentStackKey beta = item("audit2", "cycle_beta");
            ComponentStackKey alloy = item("audit2", "cycle_alloy");

            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2041L);
            int oreId = b.internResource(ore);
            int goldId = b.internResource(gold);
            int alphaId = b.internResource(alpha);
            int betaId = b.internResource(beta);
            int alloyId = b.internResource(alloy);

            addRecipe(
                b,
                crafting,
                "seed_beta",
                table,
                true,
                List.of(singleIn(goldId, 2L)),
                List.of(),
                List.of(new OutputSlot(betaId, 3L, 1.0f))
            );
            addRecipe(
                b,
                crafting,
                "step_a",
                table,
                true,
                List.of(singleIn(alphaId, 3L), singleIn(oreId, 1L)),
                List.of(),
                List.of(new OutputSlot(betaId, 3L, 1.0f), new OutputSlot(alloyId, 1L, 1.0f))
            );
            addRecipe(
                b,
                crafting,
                "step_b",
                table,
                true,
                List.of(singleIn(betaId, 3L)),
                List.of(),
                List.of(new OutputSlot(alphaId, 3L, 1.0f))
            );

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                    .toBuilder()
                    .promoteBaseSource(ore)
                    .promoteBaseSource(gold)
                    .build();
            // Only 1 alpha in stock (strictly less than single-batch requirement 3)!
            PlanningInventoryView inv = PlanningInventoryView.builder().add(alpha, 1L).build();
            ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, inv);

            PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(alloy, 3L));
            assertTrue(out instanceof Solved, "Expected SCC with sub-batch stock(1 < 3) to converge cleanly, got " + out);
            ExecutionGraph exec = ((Solved) out).plan();
            VerificationCertificate cert = PlanVerifier.verify(world, exec, Map.of(purified.resourceIdOf(alloy), 3L));
            assertTrue(cert.valid(), "PlanVerifier must certify sub-batch-stock SCC plan: " + cert.violations());
        }

        // Sub-case B: 1 seed running 3000 batches of steady-state cycle without 2048 crash or step explosion!
        {
            ComponentStackKey ore = item("audit2", "steady_ore");
            ComponentStackKey diamond = item("audit2", "steady_diamond");
            ComponentStackKey cat0 = item("audit2", "steady_cat0");
            ComponentStackKey cat1 = item("audit2", "steady_cat1");
            ComponentStackKey product = item("audit2", "steady_product");

            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2042L);
            int oreId = b.internResource(ore);
            int diamondId = b.internResource(diamond);
            int cat0Id = b.internResource(cat0);
            int cat1Id = b.internResource(cat1);
            int productId = b.internResource(product);

            addRecipe(
                b,
                crafting,
                "bootstrap_cat0",
                table,
                true,
                List.of(singleIn(diamondId, 10L)),
                List.of(),
                List.of(new OutputSlot(cat0Id, 1L, 1.0f))
            );
            addRecipe(
                b,
                crafting,
                "steady_react",
                table,
                true,
                List.of(singleIn(cat0Id, 1L), singleIn(oreId, 1L)),
                List.of(),
                List.of(new OutputSlot(cat1Id, 1L, 1.0f), new OutputSlot(productId, 1L, 1.0f))
            );
            addRecipe(
                b,
                crafting,
                "steady_regen",
                table,
                true,
                List.of(singleIn(cat1Id, 1L)),
                List.of(),
                List.of(new OutputSlot(cat0Id, 1L, 1.0f))
            );

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                    .toBuilder()
                    .promoteBaseSource(ore)
                    .promoteBaseSource(diamond)
                    .build();
            ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

            PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(product, 3000L));
            assertTrue(out instanceof Solved, "Expected 3000-batch steady-state cycle Solved, got " + out);
            ExecutionGraph exec = ((Solved) out).plan();
            VerificationCertificate cert = PlanVerifier.verify(world, exec, Map.of(purified.resourceIdOf(product), 3000L));
            assertTrue(cert.valid(), "PlanVerifier must inductively certify 3000-batch SteadyCycleLoopStep: " + cert.violations());
            assertTrue(exec.steps().size() <= 16, "Must not explode into thousands of steps; got " + exec.steps().size());
            SteadyCycleLoopStep loopStep = exec.steps().stream()
                    .filter(s -> s instanceof SteadyCycleLoopStep)
                    .map(s -> (SteadyCycleLoopStep) s)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected a SteadyCycleLoopStep"));
            assertTrue(
                loopStep.iterations() >= 2999L && loopStep.iterations() <= 3000L,
                "SteadyCycleLoopStep must execute ~3000 iterations (2999 + optional tail), got " + loopStep.iterations()
            );

            // Also verify CirrusPlanningService projects it cleanly to a CycleLoopStep!
            CirrusPlanningService service = new CirrusPlanningService(purified);
            PlanningRequest req = buildRequest(service, product, 3000L, InventorySnapshot.empty, FacilitySnapshot.empty);
            PlanningResult svcRes = service.projectOutcome(
                out,
                world,
                req,
                world.strategy(),
                new LinkedHashMap<>(),
                new LinkedHashMap<>(),
                Set.of()
            );
            assertEquals(PlanningStatus.feasible, svcRes.status());
            ProductionPlan projected = svcRes.paretoPlans().get(0);
            assertTrue(projected.certificate().valid(), "Projected plan with CycleLoopStep must pass PlanVerifier");
            CycleLoopStep projectedLoop = projected.steps().stream()
                    .filter(s -> s instanceof CycleLoopStep)
                    .map(s -> (CycleLoopStep) s)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected projected CycleLoopStep"));
            assertEquals(loopStep.iterations(), projectedLoop.iterations());
        }

        // Sub-case C: 3 equal-weight producers split dynamically -> exact (10, 10, 10)!
        {
            ComponentStackKey raw1 = item("audit2", "raw_1");
            ComponentStackKey raw2 = item("audit2", "raw_2");
            ComponentStackKey raw3 = item("audit2", "raw_3");
            ComponentStackKey widget = item("audit2", "split_widget");

            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2043L);
            int r1 = b.internResource(raw1);
            int r2 = b.internResource(raw2);
            int r3 = b.internResource(raw3);
            int wId = b.internResource(widget);

            addRecipe(b, crafting, "prod_1", table, true, List.of(singleIn(r1, 1L)), List.of(), List.of(new OutputSlot(wId, 1L, 1.0f)));
            addRecipe(b, crafting, "prod_2", table, true, List.of(singleIn(r2, 1L)), List.of(), List.of(new OutputSlot(wId, 1L, 1.0f)));
            addRecipe(b, crafting, "prod_3", table, true, List.of(singleIn(r3, 1L)), List.of(), List.of(new OutputSlot(wId, 1L, 1.0f)));

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                    .toBuilder()
                    .promoteBaseSource(raw1)
                    .promoteBaseSource(raw2)
                    .promoteBaseSource(raw3)
                    .build();
            ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
            int gWidget = purified.resourceIdOf(widget);
            ActiveCone cone = ProductionConeBuilder.build(
                world,
                Map.of(gWidget, 30L),
                ConePolicy.forFlowSolve(true, Set.of(), Set.of())
            );
            assertEquals(3, cone.actions().size(), "Expected 3 equal producers in cone");

            Map<Integer, Double> equalFlows = new LinkedHashMap<>();
            for (ConeAction act : cone.actions()) {
                equalFlows.put(act.actionId(), 10.0);
            }
            FlowSolution syntheticEqualSol = new FlowSolution(
                cone,
                equalFlows,
                Map.of(),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of(),
                Set.of(),
                30.0,
                0.0,
                30.0,
                0
            );
            PlannedFlowPhase planned = DeterministicPlanScheduler.planFlowPhase(
                world,
                syntheticEqualSol,
                Map.of(gWidget, 30L),
                new Int2LongOpenHashMap(),
                new Int2LongOpenHashMap()
            );
            assertEquals(3, planned.exactBatchesByAction().size());
            for (ConeAction act : cone.actions()) {
                assertEquals(
                    10L,
                    planned.exactBatchesByAction().getOrDefault(act.actionId(), 0L),
                    "3 equal-weight producers for demand 30 must split dynamically into exact (10, 10, 10)"
                );
            }
        }
    }

    @Test
    void test5_packingFamilyMainAcyclicWithBothExternalCraftUnpackAndStockUnpackReachable() {
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey rawIron = item("audit2", "raw_iron_ore");
        ComponentStackKey rawBlock = item("audit2", "raw_iron_block");
        ComponentStackKey ironBlock = item("audit2", "iron_block");
        ComponentStackKey ironIngot = item("audit2", "iron_ingot");
        ComponentStackKey ironSword = item("audit2", "iron_sword");
        ComponentStackKey ironPick = item("audit2", "iron_pickaxe");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(205L);
        int rawIronId = b.internResource(rawIron);
        int rawBlockId = b.internResource(rawBlock);
        int blockId = b.internResource(ironBlock);
        int ingotId = b.internResource(ironIngot);
        int swordId = b.internResource(ironSword);
        int pickId = b.internResource(ironPick);

        // Packing pair: 9 iron_ingot <-> 1 iron_block, with iron_ingot as the packing anchor (higher degree + producers).
        addRecipe(b, crafting, "pack_iron_block", table, true, List.of(singleIn(ingotId, 9L)), List.of(), List.of(new OutputSlot(blockId, 1L, 1.0f)));
        addRecipe(b, crafting, "unpack_iron_block", table, true, List.of(singleIn(blockId, 1L)), List.of(), List.of(new OutputSlot(ingotId, 9L, 1.0f)));
        // Normal ingot recipes so iron_ingot is unambiguously selected as the packing anchor.
        addRecipe(b, crafting, "smelt_raw_iron_alt", table, true, List.of(singleIn(rawIronId, 100L)), List.of(), List.of(new OutputSlot(ingotId, 1L, 1.0f)));
        addRecipe(b, crafting, "craft_sword", table, true, List.of(singleIn(ingotId, 2L)), List.of(), List.of(new OutputSlot(swordId, 1L, 1.0f)));
        addRecipe(b, crafting, "craft_pick", table, true, List.of(singleIn(ingotId, 3L)), List.of(), List.of(new OutputSlot(pickId, 1L, 1.0f)));
        // External MAIN producer for non-anchor iron_block!
        addRecipe(b, crafting, "smelt_raw_block", table, true, List.of(singleIn(rawBlockId, 1L)), List.of(), List.of(new OutputSlot(blockId, 1L, 1.0f)));

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        int gIngot = purified.resourceIdOf(ironIngot);
        int gBlock = purified.resourceIdOf(ironBlock);

        // 1. MAIN must NOT contain a bidirectional packing 2-cycle (unpack_iron_block moved to packingStockOverlay)!
        PackingFamily pf = purified.packingFamilyOf(gIngot).orElseThrow(() -> new AssertionError("Expected PackingFamily"));
        assertEquals(gIngot, pf.anchorResourceId(), "iron_ingot must be the packing anchor");
        assertTrue(
            pf.inwardStockEdges().stream().anyMatch(e -> e.fromResourceId() == gBlock && e.toResourceId() == gIngot),
            "Inward unpack edge iron_block -> iron_ingot must stay in inwardStockEdges"
        );
        boolean mainHasInwardUnpack = false;
        for (int lid : purified.mainPrimaryProducersOf(gIngot)) {
            var lr = purified.mainRecipe(lid);
            if (lr.consumedInputs().size() == 1
                    && lr.consumedInputs().get(0).candidateResourceIds().length == 1
                    && lr.consumedInputs().get(0).candidateResourceIds()[0] == gBlock) {
                mainHasInwardUnpack = true;
            }
        }
        assertFalse(mainHasInwardUnpack, "MAIN must have ZERO bidirectional packing 2-cycles");

        // Demote raw_iron_ore so Path A MUST use raw_iron_block -> iron_block -> unpack -> 9 iron_ingot!
        WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                .toBuilder()
                .promoteBaseSource(rawBlock)
                .demoteBaseSource(rawIron)
                .build();

        // 2. Path A ("外部合成后解包"): empty inventory, craft raw_iron_block -> iron_block -> 9 iron_ingot!
        ResolvedWorldView extWorld = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
        PlanOutcome extOut = CirrusPlanningEngine.instance().plan(extWorld, PlanningQuery.nonInteractive(ironIngot, 9L));
        assertTrue(extOut instanceof Solved, "External craft -> unpack path must remain reachable, got " + extOut);
        ExecutionGraph extExec = ((Solved) extOut).plan();
        assertTrue(PlanVerifier.verify(extWorld, extExec, Map.of(gIngot, 9L)).valid());
        assertEquals(1L, extExec.totalBaseAcquisitions().getOrDefault(rawBlock, 0L));

        // 3. Path B ("库存拆包"): inventory has 1 iron_block, external producer banned -> stock unpack succeeds!
        CompiledRecipeKey smeltKey = extExec.steps().stream()
                .filter(s -> s instanceof CraftBatchStep cb && cb.producedOutputs().containsKey(ironBlock))
                .map(s -> ((CraftBatchStep) s).recipeKey())
                .findFirst()
                .orElseThrow();
        WorldPlanningProfile bannedExtProfile = profile.toBuilder().banRecipe(smeltKey).build();
        PlanningInventoryView stockInv = PlanningInventoryView.builder().add(ironBlock, 1L).build();
        ResolvedWorldView stockWorld = ResolvedWorldView.resolve(purified, bannedExtProfile, stockInv);
        PlanOutcome stockOut = CirrusPlanningEngine.instance().plan(stockWorld, PlanningQuery.nonInteractive(ironIngot, 9L));
        assertTrue(stockOut instanceof Solved, "Stock unpack path must remain reachable, got " + stockOut);
        ExecutionGraph stockExec = ((Solved) stockOut).plan();
        assertTrue(PlanVerifier.verify(stockWorld, stockExec, Map.of(gIngot, 9L)).valid());
        assertEquals(1L, stockExec.totalStockConsumed().getOrDefault(ironBlock, 0L));
        assertTrue(
            stockExec.steps().stream().anyMatch(s -> s instanceof StockOverlayStep),
            "Stock unpack should emit StockOverlayStep"
        );
    }

    @Test
    void test6_multiHopTargetSelfBootstrapChannelCutSelectsValidAlternativeRoute() {
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace pressSys = Namespace.of("audit2", "deep_press");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));
        List<MachineEntry> pressList = List.of(machine("audit2", "deep_press_machine"));

        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey targetCore = item("audit2", "target_core");
        ComponentStackKey pressItem = item("audit2", "deep_press_machine");

        // Build an 8-hop dependency chain from press_machine -> h1 -> h2 -> ... -> h7 -> target_core
        // so that BOTH upfront multi-hop check AND Stage 2 -> Stage 1 No-Good Channel Cut feedback are exercised!
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(206L);
        int ironId = b.internResource(iron);
        int coreId = b.internResource(targetCore);
        int pressId = b.internResource(pressItem);
        int[] hops = new int[7];
        for (int i = 0; i < hops.length; i++) {
            hops[i] = b.internResource(item("audit2", "hop_" + i));
        }

        // 8-hop bootstrap chain: target_core -> hop_0 -> ... -> hop_6 -> press_machine.
        addRecipe(b, crafting, "hop_from_core", table, true, List.of(singleIn(coreId, 1L)), List.of(), List.of(new OutputSlot(hops[0], 1L, 1.0f)));
        for (int i = 1; i < hops.length; i++) {
            addRecipe(b, crafting, "hop_chain_" + i, table, true, List.of(singleIn(hops[i - 1], 1L)), List.of(), List.of(new OutputSlot(hops[i], 1L, 1.0f)));
        }
        addRecipe(b, crafting, "build_deep_press", table, true, List.of(singleIn(hops[hops.length - 1], 1L)), List.of(), List.of(new OutputSlot(pressId, 1L, 1.0f)));

        // Cheap route for target_core using unowned deep_press_machine (conflicts via 8-hop self-bootstrap!).
        addRecipe(b, pressSys, "core_cheap_machine", pressList, false, List.of(singleIn(ironId, 1L)), List.of(), List.of(new OutputSlot(coreId, 1L, 1.0f)));
        // Expensive legal hand-crafted route for target_core (no machine!).
        addRecipe(b, crafting, "core_expensive_hand", table, true, List.of(singleIn(ironId, 20L)), List.of(), List.of(new OutputSlot(coreId, 1L, 1.0f)));

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                .toBuilder()
                .promoteBaseSource(iron)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(targetCore, 1L));
        assertTrue(out instanceof Solved, "Engine must cut self-bootstrapping machine channel and pick legal hand route, got " + out);
        ExecutionGraph exec = ((Solved) out).plan();
        VerificationCertificate cert = PlanVerifier.verify(world, exec, Map.of(purified.resourceIdOf(targetCore), 1L));
        assertTrue(cert.valid(), "PlanVerifier must certify alternative route: " + cert.violations());
        assertEquals(20L, exec.totalBaseAcquisitions().getOrDefault(iron, 0L), "Must select legal hand route (20 iron)");
        assertTrue(exec.provisionedChannels().isEmpty(), "Must not provision self-bootstrapping press_machine");
    }

    @Test
    void test7_exactNonFirstMachineAndComponentCatalystBindingsAndCoMappedProvisionProjection() {
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace forgeSys = Namespace.of("audit2", "alloy_forge");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        MachineEntry machineA = machine("audit2", "bronze_forge");
        MachineEntry machineB = machine("audit2", "steel_forge");
        ComponentStackKey machineAItem = item("audit2", "bronze_forge");
        ComponentStackKey machineBItem = item("audit2", "steel_forge");
        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey gold = item("minecraft", "gold_ingot");
        ComponentStackKey orbTier1 = itemComp("audit2", "focus_orb", "{\"tier\":1}");
        ComponentStackKey orbTier2 = itemComp("audit2", "focus_orb", "{\"tier\":2}");
        ComponentStackKey alloy = item("audit2", "stellar_alloy");

        // Sub-case A: Player owns non-first machine (machineB) AND component-bearing catalyst orbTier2 matched via live predicate!
        {
            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2071L);
            int ironId = b.internResource(iron);
            int alloyId = b.internResource(alloy);
            b.internResource(machineAItem);
            b.internResource(machineBItem);
            b.internResource(orbTier1);

            SlotResourcePredicate tier2Pred = new SlotResourcePredicate() {
                @Override
                public boolean matches(ComponentStackKey key) {
                    return key.equals(orbTier2);
                }

                @Override
                public String semanticSignature() {
                    return "audit2:orb_tier2";
                }
            };
            addRecipe(
                b,
                forgeSys,
                "forge_stellar_alloy",
                List.of(machineA, machineB),
                false,
                List.of(singleIn(ironId, 2L)),
                List.of(
                    new ChannelSlot(
                        ChannelSlotKind.catalyst,
                        Optional.empty(),
                        new int[0],
                        1L,
                        0,
                        0,
                        Optional.of(tier2Pred),
                        SlotMatchMode.identityAndComponent
                    )
                ),
                List.of(new OutputSlot(alloyId, 1L, 1.0f))
            );

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            CirrusPlanningService service = new CirrusPlanningService(purified);
            service.profileStore().putProfile(
                service.profileStore().activeProfile().toBuilder().promoteBaseSource(iron).build()
            );

            InventorySnapshot inv = new InventorySnapshot(new StockLedger(Map.of(orbTier2, 1L)), StockLedger.empty);
            FacilitySnapshot fac = new FacilitySnapshot(
                List.of(new OwnedMachineGroup(machineB, MachineCapabilityGroups.capabilityOf(forgeSys), 1, 1.0, false)),
                List.of(),
                List.of(),
                Set.of()
            );
            PlanningResult res = service.planOnce(buildRequest(service, alloy, 1L, inv, fac));
            assertEquals(PlanningStatus.feasible, res.status(), "Expected feasible with owned machineB + orbTier2");
            ProductionPlan plan = res.paretoPlans().get(0);
            assertTrue(plan.certificate().valid(), "Projected plan must pass PlanVerifier: " + plan.certificate().violations());

            CraftStep craft = plan.steps().stream()
                    .filter(s -> s instanceof CraftStep)
                    .map(s -> (CraftStep) s)
                    .findFirst()
                    .orElseThrow();
            assertEquals(Optional.of(machineB), craft.chosenMachine(), "Must bind exact owned non-first machineB, NOT machineA");
            assertTrue(
                craft.catalystBindings().values().contains(orbTier2),
                "Must bind exact component-bearing orbTier2, got " + craft.catalystBindings()
            );
        }

        // Sub-case B: Unowned machine channel where 2nd machine (machineB) is cheaper to build -> must bind machineB!
        {
            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2072L);
            int ironId = b.internResource(iron);
            int goldId = b.internResource(gold);
            int maId = b.internResource(machineAItem);
            int mbId = b.internResource(machineBItem);
            int alloyId = b.internResource(alloy);

            // machineA costs 50 gold; machineB costs 2 iron.
            addRecipe(b, crafting, "build_ma", table, true, List.of(singleIn(goldId, 50L)), List.of(), List.of(new OutputSlot(maId, 1L, 1.0f)));
            addRecipe(b, crafting, "build_mb", table, true, List.of(singleIn(ironId, 2L)), List.of(), List.of(new OutputSlot(mbId, 1L, 1.0f)));
            addRecipe(b, forgeSys, "forge_alloy_b", List.of(machineA, machineB), false, List.of(singleIn(ironId, 1L)), List.of(), List.of(new OutputSlot(alloyId, 1L, 1.0f)));

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            CirrusPlanningService service = new CirrusPlanningService(purified);
            service.profileStore().putProfile(
                service.profileStore().activeProfile().toBuilder().promoteBaseSource(iron).promoteBaseSource(gold).build()
            );

            PlanningResult res = service.planOnce(buildRequest(service, alloy, 1L, InventorySnapshot.empty, FacilitySnapshot.empty));
            assertEquals(PlanningStatus.feasible, res.status());
            ProductionPlan plan = res.paretoPlans().get(0);
            assertTrue(plan.certificate().valid(), "Built non-first machine plan must pass PlanVerifier: " + plan.certificate().violations());

            ProvisionMachineStep prov = plan.steps().stream()
                    .filter(s -> s instanceof ProvisionMachineStep)
                    .map(s -> (ProvisionMachineStep) s)
                    .findFirst()
                    .orElseThrow();
            assertEquals(machineB, prov.machine(), "Must provision cheaper non-first machineB");
            CraftStep forgeStep = plan.steps().stream()
                    .filter(s -> s instanceof CraftStep cs && cs.chosenMachine().isPresent())
                    .map(s -> (CraftStep) s)
                    .findFirst()
                    .orElseThrow();
            assertEquals(Optional.of(machineB), forgeStep.chosenMachine(), "CraftStep must bind provisioned machineB, NOT machineA");
        }

        // Sub-case C: Single item (multiTool) unlocks BOTH MachineChannel AND CatalystChannel in BOTH primary/additional orders!
        {
            Namespace multiSys = Namespace.of("audit2", "multi_station");
            ComponentStackKey multiToolItem = item("audit2", "multi_tool");
            MachineEntry multiToolMachine = machine("audit2", "multi_tool");
            ComponentStackKey mid = item("audit2", "mid_part");
            ComponentStackKey fin = item("audit2", "final_part");

            RawRecipeGraph.Builder b = RawRecipeGraph.builder(2073L);
            int ironId = b.internResource(iron);
            int toolId = b.internResource(multiToolItem);
            int midId = b.internResource(mid);
            int finId = b.internResource(fin);

            addRecipe(b, crafting, "build_multi_tool", table, true, List.of(singleIn(ironId, 3L)), List.of(), List.of(new OutputSlot(toolId, 1L, 1.0f)));
            addRecipe(
                b,
                multiSys,
                "use_as_machine",
                List.of(multiToolMachine),
                false,
                List.of(singleIn(ironId, 1L)),
                List.of(),
                List.of(new OutputSlot(midId, 1L, 1.0f))
            );
            addRecipe(
                b,
                crafting,
                "use_as_catalyst",
                table,
                true,
                List.of(singleIn(midId, 1L)),
                List.of(
                    new ChannelSlot(
                        ChannelSlotKind.catalyst,
                        Optional.empty(),
                        new int[]{toolId},
                        1L,
                        0,
                        0,
                        Optional.empty(),
                        SlotMatchMode.identity
                    )
                ),
                List.of(new OutputSlot(finId, 1L, 1.0f))
            );

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
            WorldPlanningProfile profile = WorldPlanningProfile.defaults()
                    .toBuilder()
                    .promoteBaseSource(iron)
                    .build();
            ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

            MachineChannel machineCh = new MachineChannel(
                MachineCapabilityGroups.capabilityOf(multiSys),
                List.of(multiToolMachine),
                new ChannelDemandSpec(1L, 20L, 1)
            );
            CatalystChannel catalystCh = new CatalystChannel(
                Optional.empty(),
                List.of(multiToolItem),
                0,
                0,
                new ChannelDemandSpec(1L, 20L, 1),
                SlotMatchMode.identity
            );

            // Solve normally first to get genuine compiled recipe keys and valid step structure.
            PlanOutcome solvedOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(fin, 1L));
            assertTrue(solvedOut instanceof Solved, "Expected co-mapped multi-tool plan Solved, got " + solvedOut);
            ExecutionGraph baseExec = ((Solved) solvedOut).plan();
            assertTrue(PlanVerifier.verify(world, baseExec, Map.of(purified.resourceIdOf(fin), 1L)).valid());

            // Test BOTH primary/additional orderings of ProvisionChannelStep through CirrusPlanningService.projectExecutionGraph!
            CirrusPlanningService service = new CirrusPlanningService(purified);
            for (boolean machinePrimary : new boolean[]{true, false}) {
                ReusableChannel primary = machinePrimary ? machineCh : catalystCh;
                List<ReusableChannel> additional = List.of(machinePrimary ? catalystCh : machineCh);

                List<ScheduledStep> reorderedSteps = new ArrayList<>(baseExec.steps().size());
                for (ScheduledStep s : baseExec.steps()) {
                    if (s instanceof ProvisionChannelStep p) {
                        reorderedSteps.add(
                            new ProvisionChannelStep(
                                p.stepIndex(),
                                primary,
                                p.itemConsumed(),
                                p.count(),
                                p.bootstrapTier(),
                                additional,
                                p.worldConstructible()
                            )
                        );
                    } else {
                        reorderedSteps.add(s);
                    }
                }
                ExecutionGraph orderedExec = new ExecutionGraph(
                    reorderedSteps,
                    List.of(new ChannelProvisionPlan(primary, multiToolItem, 1L, 1, additional, false)),
                    baseExec.totalBaseAcquisitions(),
                    baseExec.totalStockConsumed(),
                    baseExec.totalSurplusByproducts()
                );

                ProductionPlan projected = service.projectExecutionGraph(
                    world,
                    orderedExec,
                    Map.of(fin, 1L),
                    solvedOut.metrics(),
                    "test",
                    false,
                    List.of()
                );
                assertTrue(
                    projected.certificate().valid(),
                    "Projected plan must be valid for machinePrimary=" + machinePrimary + ": " + projected.certificate().violations()
                );
                ProvisionMachineStep provStep = projected.steps().stream()
                        .filter(s -> s instanceof ProvisionMachineStep)
                        .map(s -> (ProvisionMachineStep) s)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Missing ProvisionMachineStep for machinePrimary=" + machinePrimary));
                assertEquals(
                    1,
                    projected.preparation().machinesToProvision().getOrDefault(multiToolMachine, 0),
                    "machinesToProvision must contain multi_tool for machinePrimary=" + machinePrimary
                );

                // Verify BOTH machine-using AND catalyst-using downstream CraftSteps depend on provStep.stepId()!
                List<CraftStep> downstreamCrafts = projected.steps().stream()
                        .filter(s -> s instanceof CraftStep cs && (cs.chosenMachine().isPresent() || !cs.catalystBindings().isEmpty()))
                        .map(s -> (CraftStep) s)
                        .toList();
                assertEquals(2, downstreamCrafts.size(), "Expected both machine-step and catalyst-step");
                for (CraftStep cs : downstreamCrafts) {
                    assertTrue(
                        cs.dependsOnStepIds().contains(provStep.stepId()),
                        "Downstream CraftStep " + cs.recipeKey() + " must depend on " + provStep.stepId()
                                + " (machinePrimary=" + machinePrimary + "), got deps=" + cs.dependsOnStepIds()
                    );
                }
            }
        }
    }
}
