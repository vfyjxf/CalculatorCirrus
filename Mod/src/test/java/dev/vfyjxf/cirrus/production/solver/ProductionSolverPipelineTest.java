package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.analytics.BeliefLedgerAnalytics;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyMachineRequirement;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionSolverPipelineTest {

    private record Amt(ComponentStackKey key, long count) {}

    private static final Namespace sysCrafting = Namespace.ofMc("crafting");
    private static final Namespace sysPress = OfflineContentTypes.parseNamespace("tech:press");
    private static final Namespace sysCrush = OfflineContentTypes.parseNamespace("tech:crush");
    private static final Namespace sysShared = OfflineContentTypes.parseNamespace("tech:universal");
    private static final Namespace sysMachA = OfflineContentTypes.parseNamespace("tech:machine_a");
    private static final Namespace sysMachB = OfflineContentTypes.parseNamespace("tech:machine_b");
    private static final Namespace sysWormhole = OfflineContentTypes.parseNamespace("whmod:extract");

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    private static Amt amt(ComponentStackKey key, long count) {
        return new Amt(key, count);
    }

    private static void addHandRecipe(
        RecipeUniverse.Builder b,
        String id,
        List<Amt> inputs,
        List<Amt> outputs
    ) {
        addMachineRecipe(b, sysCrafting, id, null, true, 0L, inputs, outputs);
    }

    private static void addMachineRecipe(
        RecipeUniverse.Builder b,
        Namespace sys,
        String id,
        @Nullable ComponentStackKey machine,
        boolean handCraftable,
        long durationTicks,
        List<Amt> inputs,
        List<Amt> outputs
    ) {
        List<ConsumedInputSlot> inSlots = new ArrayList<>(inputs.size());
        for (Amt pair : inputs) {
            int resId = b.internResource(pair.key());
            int poolId = b.internSingletonPool(resId);
            inSlots.add(new ConsumedInputSlot(poolId, pair.count(), SlotMatchMode.identity, Optional.empty()));
        }
        List<ProducedOutputSlot> outSlots = new ArrayList<>(outputs.size());
        for (Amt pair : outputs) {
            int resId = b.internResource(pair.key());
            outSlots.add(new ProducedOutputSlot(resId, pair.count(), 1.0f));
        }
        List<MachineEntry> machines = machine == null
                ? List.of()
                : List.of(OfflineContentTypes.machine(Objects.requireNonNull(machine.location())));
        b.addRecipe(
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
            List.of(),
            outSlots,
            durationTicks,
            0L
        );
    }

    private static MaterializedProductionPlan solveAndMaterialize(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query
    ) {
        UnifiedProductionSolver solver = new UnifiedProductionSolver();
        SolvedFlowResult flow = solver.solve(model, belief, query, new PureJavaMipBackend());
        return new PlanMaterializer().materialize(model, belief, query, flow);
    }

    @Test
    void transientBootstrapCraftsUnownedMachineAndPreservesExactConservation() {
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey redstone = item("minecraft:redstone");
        ComponentStackKey compressor = item("tech:compressor");
        ComponentStackKey plate = item("tech:iron_plate");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(iron);
        b.internResource(redstone);
        b.internResource(compressor);
        b.internResource(plate);
        addHandRecipe(b, "tech:compressor_recipe", List.of(amt(iron, 4), amt(redstone, 2)), List.of(amt(compressor, 1)));
        addMachineRecipe(b, sysPress, "tech:iron_plate_recipe", compressor, false, 20L, List.of(amt(iron, 1)), List.of(amt(plate, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());

        // Case 1: Unowned compressor -> must craft 1x compressor + press 3x plates (total 7 iron, 2 redstone).
        MaterializedProductionPlan unownedPlan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(plate, 3L)
        );
        assertTrue(unownedPlan.isFeasible(), "Unowned machine plan should be feasible");
        assertTrue(unownedPlan.newFacilitiesToBuild().contains(compressor), "Should schedule compressor construction");
        assertEquals(7L, unownedPlan.worldResourcesAcquired().getOrDefault(iron, 0L));
        assertEquals(2L, unownedPlan.worldResourcesAcquired().getOrDefault(redstone, 0L));
        assertTrue(unownedPlan.conservationAudit().transientExactConserved(), "Exact integer conservation must hold");
        assertEquals(0L, unownedPlan.conservationAudit().maxTransientError());

        // Case 2: Player already owns compressor -> 0 new facilities, only 3 iron needed!
        ProductionBeliefSnapshot ownedBelief = ProductionBeliefSnapshot.builder()
                .addOwnedFacility(compressor)
                .build();
        MaterializedProductionPlan ownedPlan = solveAndMaterialize(
            model,
            ownedBelief,
            ProductionQuery.transientCraft(plate, 3L)
        );
        assertTrue(ownedPlan.isFeasible());
        assertTrue(ownedPlan.newFacilitiesToBuild().isEmpty(), "Owned compressor should not be rebuilt");
        assertEquals(3L, ownedPlan.worldResourcesAcquired().getOrDefault(iron, 0L));
        assertEquals(0L, ownedPlan.worldResourcesAcquired().getOrDefault(redstone, 0L));
        assertTrue(ownedPlan.conservationAudit().transientExactConserved());
    }

    @Test
    void quotientLatticeCompressionUnpacksOwnedBlockIntoIngotsAndNuggetsConserved() {
        ComponentStackKey nugget = item("minecraft:iron_nugget");
        ComponentStackKey ingot = item("minecraft:iron_ingot");
        ComponentStackKey block = item("minecraft:iron_block");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        addHandRecipe(b, "test:nugget_to_ingot", List.of(amt(nugget, 9)), List.of(amt(ingot, 1)));
        addHandRecipe(b, "test:ingot_to_nugget", List.of(amt(ingot, 1)), List.of(amt(nugget, 9)));
        addHandRecipe(b, "test:ingot_to_block", List.of(amt(ingot, 9)), List.of(amt(block, 1)));
        addHandRecipe(b, "test:block_to_ingot", List.of(amt(block, 1)), List.of(amt(ingot, 9)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        assertEquals(
            model.quotientGraph().classIdOfResource(model.universe().resourceIdOf(nugget)),
            model.quotientGraph().classIdOfResource(model.universe().resourceIdOf(block)),
            "nugget/ingot/block must share one quotient class"
        );

        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .putOwnedStock(block, 1L)
                .build();
        ProductionQuery query = ProductionQuery.builder()
                .addTransientDemand(ingot, 3L)
                .addTransientDemand(nugget, 4L)
                .build();

        MaterializedProductionPlan plan = solveAndMaterialize(model, belief, query);
        assertTrue(plan.isFeasible());
        assertEquals(1L, plan.ownedStockUsed().getOrDefault(block, 0L), "Should unpack 1 owned iron block");
        assertTrue(plan.worldResourcesAcquired().isEmpty(), "Owned block covers 3 ingots + 4 nuggets with zero mining");
        assertTrue(
            plan.transientSteps().stream().anyMatch(MaterializedProductionPlan.TransientStep::internalQuotientConversion),
            "Should materialize explicit intra-class unpacking conversions"
        );
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(0L, plan.conservationAudit().maxTransientError());
        assertEquals(5L, plan.transientSurplus().getOrDefault(ingot, 0L));
        assertEquals(5L, plan.transientSurplus().getOrDefault(nugget, 0L));
    }

    @Test
    void steadyStateComputesParallelMachinesAndP04FloorWhenDurationUnknown() {
        ComponentStackKey rawOre = item("tech:raw_ore");
        ComponentStackKey dust = item("tech:ore_dust");
        ComponentStackKey mysteryOut = item("tech:mystery_out");
        ComponentStackKey crusher = item("tech:crusher");
        ComponentStackKey mysteryMach = item("tech:mystery_machine");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(rawOre);
        b.internResource(crusher);
        b.internResource(mysteryMach);
        // Known duration: 40 ticks = 2.0s per batch -> 2.5 batches/sec needs exactly 5.0 crushers!
        addMachineRecipe(b, sysCrush, "tech:crush_ore", crusher, false, 40L, List.of(amt(rawOre, 1)), List.of(amt(dust, 1)));
        // Unknown duration (0 ticks): 0.2 batches/sec must still enforce P0-4 floor >= 1 machine + durationUnknown=true!
        addMachineRecipe(b, sysPress, "tech:mystery_recipe", mysteryMach, false, 0L, List.of(amt(rawOre, 1)), List.of(amt(mysteryOut, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        ProductionQuery query = ProductionQuery.builder()
                .addSteadyStateRate(dust, 2.5)
                .addSteadyStateRate(mysteryOut, 0.2)
                .build();

        MaterializedProductionPlan plan = solveAndMaterialize(model, ProductionBeliefSnapshot.empty(), query);
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().steadyConserved());

        SteadyMachineRequirement crushReq = plan.steadyMachines().stream()
                .filter(m -> m.machine().equals(crusher))
                .findFirst()
                .orElseThrow();
        assertEquals(5, crushReq.ceilingMachinesNeeded(), "40 ticks * 2.5/s must require 5 parallel crushers");
        assertFalse(crushReq.durationUnknown());

        SteadyMachineRequirement mysteryReq = plan.steadyMachines().stream()
                .filter(m -> m.machine().equals(mysteryMach))
                .findFirst()
                .orElseThrow();
        assertTrue(mysteryReq.ceilingMachinesNeeded() >= 1, "P0-4 machine floor must require >= 1 active machine");
        assertTrue(mysteryReq.durationUnknown(), "Zero-tick recipe must report durationUnknown=true");

        PlanTelemetryAnalytics telemetry = PlanTelemetryAnalytics.build(plan);
        assertEquals(1, telemetry.durationUnknownMachineCount());
        assertTrue(telemetry.steadyConserved());
    }

    @Test
    void coupledBootstrapAndSteadyBuildsExactExtraMachinesMinusOwnedCount() {
        ComponentStackKey ore = item("tech:copper_ore");
        ComponentStackKey dust = item("tech:copper_dust");
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey crusher = item("tech:crusher");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(ore);
        b.internResource(iron);
        addHandRecipe(b, "tech:build_crusher", List.of(amt(iron, 5)), List.of(amt(crusher, 1)));
        // 40 ticks = 2.0s; 2.0/s needs 4 crushers total.
        addMachineRecipe(b, sysCrush, "tech:crush_copper", crusher, false, 40L, List.of(amt(ore, 1)), List.of(amt(dust, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        // Player already owns 1 crusher -> coupled plan must build exactly 3 more crushers (= 15 iron)!
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .putOwnedFacilityCount(crusher, 1)
                .build();
        ProductionQuery query = ProductionQuery.builder()
                .addSteadyStateRate(dust, 2.0)
                .coupleFactoryBootstrap(true)
                .build();

        MaterializedProductionPlan plan = solveAndMaterialize(model, belief, query);
        assertTrue(plan.isFeasible());
        assertEquals(ProductionQuery.PlanningMode.coupledBootstrapAndSteady, plan.mode());

        SteadyMachineRequirement req = plan.steadyMachines().stream()
                .filter(m -> m.machine().equals(crusher))
                .findFirst()
                .orElseThrow();
        assertEquals(4, req.ceilingMachinesNeeded());
        assertEquals(1, req.ownedCount());
        assertEquals(3, req.newMachinesToBuild());

        assertEquals(15L, plan.worldResourcesAcquired().getOrDefault(iron, 0L), "3 new crushers * 5 iron = 15 iron");
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertTrue(plan.conservationAudit().steadyConserved());
    }

    @Test
    void facilityFixedChargeSharingPrefersOneSharedMachineOverTwoSpecializedMachines() {
        ComponentStackKey raw = item("tech:raw_metal");
        ComponentStackKey outA = item("tech:part_a");
        ComponentStackKey outB = item("tech:part_b");
        ComponentStackKey machA = item("tech:specialist_a");
        ComponentStackKey machB = item("tech:specialist_b");
        ComponentStackKey machShared = item("tech:universal_press");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(raw);
        // Each machine costs 10 raw metal to build.
        addHandRecipe(b, "tech:build_a", List.of(amt(raw, 10)), List.of(amt(machA, 1)));
        addHandRecipe(b, "tech:build_b", List.of(amt(raw, 10)), List.of(amt(machB, 1)));
        addHandRecipe(b, "tech:build_shared", List.of(amt(raw, 10)), List.of(amt(machShared, 1)));

        // Specialized machines take 1 raw -> 1 part; shared machine also takes 1 raw -> 1 part.
        addMachineRecipe(b, sysMachA, "tech:a_spec", machA, false, 20L, List.of(amt(raw, 1)), List.of(amt(outA, 1)));
        addMachineRecipe(b, sysMachB, "tech:b_spec", machB, false, 20L, List.of(amt(raw, 1)), List.of(amt(outB, 1)));
        addMachineRecipe(b, sysShared, "tech:a_shared", machShared, false, 20L, List.of(amt(raw, 1)), List.of(amt(outA, 1)));
        addMachineRecipe(b, sysShared, "tech:b_shared", machShared, false, 20L, List.of(amt(raw, 1)), List.of(amt(outB, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        ProductionQuery query = ProductionQuery.builder()
                .addTransientDemand(outA, 2L)
                .addTransientDemand(outB, 2L)
                .objectiveProfile(ObjectiveProfile.minimalNewMachines)
                .build();

        MaterializedProductionPlan plan = solveAndMaterialize(model, ProductionBeliefSnapshot.empty(), query);
        assertTrue(plan.isFeasible());
        assertEquals(1, plan.newFacilitiesToBuild().size(), "MIP must share 1 universal machine instead of building 2");
        assertEquals(machShared, plan.newFacilitiesToBuild().getFirst());
        assertEquals(14L, plan.worldResourcesAcquired().getOrDefault(raw, 0L), "10 for shared machine + 4 for parts");
        assertTrue(plan.conservationAudit().transientExactConserved());
    }

    @Test
    void unreachableSourceSccSurfacesMinimalBlockerAndResolvesAfterConfirmation() {
        ComponentStackKey stone = item("minecraft:stone");
        ComponentStackKey alpha = item("modx:alpha");
        ComponentStackKey beta = item("modx:beta");
        ComponentStackKey widget = item("modx:widget");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(stone);
        b.worldTruth(
            WorldTruthSnapshot.builder()
                    .worldSource(stone, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                    .build()
        );
        b.metadataAvailability(new MetadataAvailability(false, false, false, false, true));
        // Genuine 2-node closed unreachable cycle (alpha + stone -> beta, beta + stone -> alpha) feeding widget.
        addHandRecipe(b, "modx:alpha_to_beta", List.of(amt(alpha, 1), amt(stone, 1)), List.of(amt(beta, 1)));
        addHandRecipe(b, "modx:beta_to_alpha", List.of(amt(beta, 1), amt(stone, 1)), List.of(amt(alpha, 1)));
        addHandRecipe(b, "modx:make_widget", List.of(amt(beta, 2)), List.of(amt(widget, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        ProductionBeliefStore store = new ProductionBeliefStore();

        MaterializedProductionPlan blockedPlan = solveAndMaterialize(
            model,
            store.snapshot(),
            ProductionQuery.transientCraft(widget, 1L)
        );
        assertEquals(SolvedFlowResult.Status.optimalWithAssumptions, blockedPlan.status());
        assertFalse(blockedPlan.blockerDecisions().isEmpty(), "Must surface unreachable source SCC blocker");
        assertEquals(BlockerKind.unreachableSourceScc, blockedPlan.blockerDecisions().getFirst().kind());
        assertTrue(blockedPlan.conservationAudit().transientExactConserved());

        // Player confirms the exact blocker resource surfaced by the solver -> 0 blockers on re-solve!
        ComponentStackKey surfacedBlocker = blockedPlan.blockerDecisions().getFirst().involvedResources().getFirst();
        store.confirmWorldSource(surfacedBlocker, BeliefProvenance.playerConfirmed, "Found in overworld");
        BeliefLedgerAnalytics ledger = BeliefLedgerAnalytics.build(store);
        assertEquals(1, ledger.totalEntryCount());

        MaterializedProductionPlan resolvedPlan = solveAndMaterialize(
            model,
            store.snapshot(),
            ProductionQuery.transientCraft(widget, 1L)
        );
        assertEquals(SolvedFlowResult.Status.optimal, resolvedPlan.status());
        assertTrue(resolvedPlan.blockerDecisions().isEmpty(), "Confirmed world source should clear all blockers");
        assertTrue(resolvedPlan.conservationAudit().transientExactConserved());
    }

    @Test
    void wormholeInfrastructureIsGatedUntilEnabledInBelief() {
        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        ComponentStackKey comb = item("whmod:magic_comb");
        b.internResource(comb);
        String[] mods = {"moda", "modb", "modc", "modd", "mode"};
        ComponentStackKey target = item("moda:ingot_0");
        for (int i = 0; i < 15; i++) {
            String ns = mods[i % mods.length];
            ComponentStackKey out = item(ns + ":ingot_" + i);
            ComponentStackKey rawOre = item(ns + ":ore_" + i);
            b.internResource(rawOre);
            // Normal core path: 4 raw_ore -> 1 ingot (expensive so wormhole would win if ungated!)
            addHandRecipe(b, ns + ":smelt_" + i, List.of(amt(rawOre, 4)), List.of(amt(out, 1)));
            // Wormhole path: 1 magic_comb -> 2 ingot (15 outputs across 5 external namespaces, collapsed root!)
            addMachineRecipe(b, sysWormhole, "whmod:ext_" + i, null, true, 0L, List.of(amt(comb, 1)), List.of(amt(out, 2)));
        }

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        assertFalse(model.wormholeAnalysis().detectedWormholes().isEmpty(), "Synthetic wormhole must be detected");
        String whId = model.wormholeAnalysis().detectedWormholes().getFirst().identifier();

        // Default belief: wormhole is gated -> must use core path (raw_ore), zero magic_comb!
        MaterializedProductionPlan gatedPlan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(target, 2L)
        );
        assertTrue(gatedPlan.isFeasible());
        assertEquals(0L, gatedPlan.worldResourcesAcquired().getOrDefault(comb, 0L), "Gated wormhole must not be used");
        assertTrue(gatedPlan.conservationAudit().transientExactConserved());

        // Enable wormhole in belief -> solver cleanly switches to cheaper magic_comb route!
        ProductionBeliefSnapshot enabledBelief = ProductionBeliefSnapshot.builder()
                .enableWormhole(whId)
                .build();
        MaterializedProductionPlan unlockedPlan = solveAndMaterialize(
            model,
            enabledBelief,
            ProductionQuery.transientCraft(target, 2L)
        );
        assertTrue(unlockedPlan.isFeasible());
        assertEquals(1L, unlockedPlan.worldResourcesAcquired().getOrDefault(comb, 0L), "Enabled wormhole should be used");
        assertTrue(unlockedPlan.conservationAudit().transientExactConserved());
    }

    @Test
    void stockOnlySalvageAllowedOnlyForOwnedStockAndNeverInSteadyState() {
        ComponentStackKey diamond = item("minecraft:diamond");
        ComponentStackKey chestplate = item("minecraft:diamond_chestplate");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        b.internResource(diamond);
        addHandRecipe(b, "minecraft:craft_chestplate", List.of(amt(diamond, 8)), List.of(amt(chestplate, 1)));
        addHandRecipe(b, "salvage:melt_chestplate", List.of(amt(chestplate, 1)), List.of(amt(diamond, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        // With 1 owned chestplate, transient request for 1 diamond can salvage owned stock!
        ProductionBeliefSnapshot stockBelief = ProductionBeliefSnapshot.builder()
                .putOwnedStock(chestplate, 1L)
                .build();
        MaterializedProductionPlan transPlan = solveAndMaterialize(
            model,
            stockBelief,
            ProductionQuery.transientCraft(diamond, 1L)
        );
        assertTrue(transPlan.isFeasible());
        assertEquals(1L, transPlan.ownedStockUsed().getOrDefault(chestplate, 0L), "Owned chestplate may be salvaged");
        assertTrue(transPlan.worldResourcesAcquired().isEmpty());
        assertTrue(transPlan.conservationAudit().transientExactConserved());

        // Steady-state request for 1.0 diamond/s MUST NOT salvage finite chestplate stock!
        MaterializedProductionPlan steadyPlan = solveAndMaterialize(
            model,
            stockBelief,
            ProductionQuery.steadyState(diamond, 1.0)
        );
        assertTrue(steadyPlan.isFeasible());
        assertTrue(steadyPlan.steadySteps().isEmpty(), "Steady state must not use stock-only salvage");
        assertEquals(1.0, steadyPlan.steadyWorldInputRates().getOrDefault(diamond, 0.0), 1e-6);
        assertTrue(steadyPlan.conservationAudit().steadyConserved());
    }

    @Test
    void doesNotCollapseOneToOneCyclicConversionBetweenIndependentWorldSources() {
        ComponentStackKey dirt = item("minecraft:dirt");
        ComponentStackKey grass = item("minecraft:grass_block");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(dirt, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(grass, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Mod adds pure hand-craftable 1:1 cyclic conversion: dirt <-> grass_block.
        addHandRecipe(b, "modx:fertility_bloom", List.of(amt(dirt, 1)), List.of(amt(grass, 1)));
        addHandRecipe(b, "modx:barren_wither", List.of(amt(grass, 1)), List.of(amt(dirt, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        int dirtCid = model.quotientGraph().classIdOfResource(model.universe().resourceIdOf(dirt));
        int grassCid = model.quotientGraph().classIdOfResource(model.universe().resourceIdOf(grass));
        assertTrue(dirtCid != grassCid, "Independent 1:1 world sources must remain separate quotient classes");

        MaterializedProductionPlan grassPlan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(grass, 8L)
        );
        assertEquals(SolvedFlowResult.Status.optimal, grassPlan.status());
        assertTrue(grassPlan.transientSteps().isEmpty(), "Direct world acquisition should require 0 convert steps");
        assertEquals(8L, grassPlan.worldResourcesAcquired().getOrDefault(grass, 0L));
        assertEquals(0L, grassPlan.worldResourcesAcquired().getOrDefault(dirt, 0L));
        assertTrue(grassPlan.conservationAudit().transientExactConserved());

        // If player blocks grass_block as a world source (e.g. skyblock), fertility_bloom legally converts dirt -> grass!
        ProductionBeliefSnapshot noGrassWorld = ProductionBeliefSnapshot.builder()
                .blockWorldSource(grass)
                .build();
        MaterializedProductionPlan skyblockPlan = solveAndMaterialize(
            model,
            noGrassWorld,
            ProductionQuery.transientCraft(grass, 4L)
        );
        assertEquals(SolvedFlowResult.Status.optimal, skyblockPlan.status());
        assertEquals(1, skyblockPlan.transientSteps().size());
        assertEquals(4L, skyblockPlan.worldResourcesAcquired().getOrDefault(dirt, 0L));
        assertTrue(skyblockPlan.conservationAudit().transientExactConserved());
    }

    @Test
    void sharedHighFanInFacilityDoesNotHitArtificialCapInfeasibilityDuringMip() {
        ComponentStackKey ore = item("testmod:raw_ore");
        ComponentStackKey dust = item("testmod:dust");
        ComponentStackKey plate = item("testmod:plate");
        ComponentStackKey crusher = item("testmod:crusher");
        ComponentStackKey assembler = item("testmod:assembler");
        ComponentStackKey core = item("testmod:hyper_core");

        RecipeUniverse.Builder b = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(ore, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Crusher is buildable by hand; assembler requires 600 dusts (made in crusher);
        // hyper_core requires 10 sub-parts (each needing 500 dusts -> 5,000+ crusher runs total) AND assembler.
        addHandRecipe(b, "testmod:make_crusher", List.of(amt(ore, 4)), List.of(amt(crusher, 1)));
        addMachineRecipe(b, sysCrush, "testmod:crush_ore", crusher, false, 20L, List.of(amt(ore, 1)), List.of(amt(dust, 1)));
        addHandRecipe(b, "testmod:make_plate", List.of(amt(dust, 500)), List.of(amt(plate, 1)));
        addHandRecipe(b, "testmod:make_assembler", List.of(amt(dust, 600)), List.of(amt(assembler, 1)));
        addMachineRecipe(
            b, sysPress, "testmod:make_hyper_core", assembler, false, 40L,
            List.of(amt(plate, 10)), List.of(amt(core, 1))
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(core, 1L)
        );
        assertTrue(plan.isFeasible(), "High fan-in shared facility must never return mip_infeasible");
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(5604L, plan.worldResourcesAcquired().getOrDefault(ore, 0L));
    }

    @Test
    void indicatorGateReleasesUnderestimatedCapOnBranchAndClampsControlledColsWhenOff() {
        // Construct a MipProgram where facility A has a DELIBERATELY tiny relaxation cap U_A = 10.0:
        //   row 0 (product): x_A >= 8  (x_A - 1000 * y_B - s0 = 8 -> rounding y_B to 1 demands x_A = 1008 >> U_A = 10!)
        //   row 1 (fac B act): x_B - 100 * y_B + s1 = 0, with x_B >= 1 -> in root LP y_B = 0.01 so x_A = 18? Wait:
        //   Let x_B >= 0.002 so root LP has y_B = 0.002 -> x_A = 8 + 1000*0.002 = 10.0 <= U_A = 10.0 (root LP feasible!),
        //   yet when y_B rounds to 1, x_A must jump to 1008 >> U_A = 10.0!
        //   Also add an unused facility C with a cheaper recipe x_C gated by y_C (fixed cost 500) to confirm y_C = 0 clamps x_C = 0.
        MipProgram.Builder mb = MipProgram.builder();
        int rowProd = mb.addRow(8.0); // x_A + x_C - 1000 * y_B - surplus = 8
        int rowDemandB = mb.addRow(0.2); // x_B - surplusB = 0.2
        int rowActA = mb.addRow(0.0); // x_A - 10 * y_A + slackA - relA = 0
        int rowActB = mb.addRow(0.0); // x_B - 100 * y_B + slackB - relB = 0
        int rowActC = mb.addRow(0.0); // x_C - 10 * y_C + slackC - relC = 0

        int xA = mb.addContinuousCol(1.0, Double.POSITIVE_INFINITY, new int[]{rowProd, rowActA}, new double[]{1.0, 1.0});
        int xB = mb.addContinuousCol(1.0, Double.POSITIVE_INFINITY, new int[]{rowDemandB, rowActB}, new double[]{1.0, 1.0});
        int xC = mb.addContinuousCol(0.1, Double.POSITIVE_INFINITY, new int[]{rowProd, rowActC}, new double[]{1.0, 1.0});
        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rowProd}, new double[]{-1.0});
        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rowDemandB}, new double[]{-1.0});

        int yA = mb.addBinaryCol(10.0, new int[]{rowActA}, new double[]{-10.0}, "facA");
        int yB = mb.addBinaryCol(10.0, new int[]{rowProd, rowActB}, new double[]{-1000.0, -100.0}, "facB");
        int yC = mb.addBinaryCol(5000.0, new int[]{rowActC}, new double[]{-10.0}, "facC");

        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rowActA}, new double[]{1.0});
        int relA = mb.addContinuousCol(0.0, 0.0, new int[]{rowActA}, new double[]{-1.0});
        mb.addIndicatorGate(yA, relA, new int[]{xA});

        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rowActB}, new double[]{1.0});
        int relB = mb.addContinuousCol(0.0, 0.0, new int[]{rowActB}, new double[]{-1.0});
        mb.addIndicatorGate(yB, relB, new int[]{xB});

        mb.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rowActC}, new double[]{1.0});
        int relC = mb.addContinuousCol(0.0, 0.0, new int[]{rowActC}, new double[]{-1.0});
        mb.addIndicatorGate(yC, relC, new int[]{xC});

        MipProgram prog = mb.build();
        PureJavaMipBackend backend = new PureJavaMipBackend();
        MipSolveResult res = backend.solveMip(prog, null, 4, 32, null);
        assertTrue(res.isFeasible(), "Indicator gate must release U_A=10 when y_A=1 so x_A=1008 is feasible");
        double[] p = res.primalUnsafe();
        assertEquals(1.0, p[yA], 1e-6);
        assertEquals(1.0, p[yB], 1e-6);
        assertEquals(0.0, p[yC], 1e-6, "Expensive unused facility C must stay OFF");
        assertEquals(0.0, p[xC], 1e-6, "Indicator OFF must clamp controlled column x_C to 0");
        assertEquals(1008.0, p[xA], 1e-4, "Indicator ON must allow x_A=1008 >> U_A=10");

        // Extreme case: even when U_A = 1.0 makes the root LP itself infeasible (demand 500 >> 1),
        // indicator-ON semantics still recover the exact integer feasible solution!
        MipProgram.Builder mb2 = MipProgram.builder();
        int rDem = mb2.addRow(500.0);
        int rAct = mb2.addRow(0.0);
        int rActIdle = mb2.addRow(0.0);
        int xMain = mb2.addContinuousCol(1.0, Double.POSITIVE_INFINITY, new int[]{rDem, rAct}, new double[]{1.0, 1.0});
        int xIdle = mb2.addContinuousCol(1.0, Double.POSITIVE_INFINITY, new int[]{rDem, rActIdle}, new double[]{1.0, 1.0});
        mb2.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rDem}, new double[]{-1.0});
        int yMain = mb2.addBinaryCol(10.0, new int[]{rAct}, new double[]{-1.0}, "main");
        int yIdle = mb2.addBinaryCol(500.0, new int[]{rActIdle}, new double[]{-1.0}, "idle");
        mb2.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rAct}, new double[]{1.0});
        int relMain = mb2.addContinuousCol(0.0, 0.0, new int[]{rAct}, new double[]{-1.0});
        mb2.addIndicatorGate(yMain, relMain, new int[]{xMain});
        mb2.addContinuousCol(0.0, Double.POSITIVE_INFINITY, new int[]{rActIdle}, new double[]{1.0});
        int relIdle = mb2.addContinuousCol(0.0, 0.0, new int[]{rActIdle}, new double[]{-1.0});
        mb2.addIndicatorGate(yIdle, relIdle, new int[]{xIdle});

        MipSolveResult res2 = backend.solveMip(mb2.build(), null, 4, 32, null);
        assertTrue(res2.isFeasible(), "Even when U_f=1 makes root LP infeasible, indicator ON must stay feasible");
        assertEquals(1.0, res2.primalUnsafe()[yMain], 1e-6);
        assertEquals(0.0, res2.primalUnsafe()[yIdle], 1e-6);
        assertEquals(500.0, res2.primalUnsafe()[xMain], 1e-4);
        assertEquals(0.0, res2.primalUnsafe()[xIdle], 1e-6);
    }

    @Test
    void craftableMetalsDecomposePastChestAndMobLootToRawOresWhileUncraftableLootStaysReachable() {
        ComponentStackKey rawTin = item("test:raw_tin");
        ComponentStackKey tinIngot = item("test:tin_ingot");
        ComponentStackKey tinDust = item("test:tin_dust");
        ComponentStackKey cobble = item("test:cobble");
        ComponentStackKey furnace = item("test:furnace");
        ComponentStackKey crusher = item("test:crusher");
        ComponentStackKey rarePress = item("test:rare_press");
        ComponentStackKey water = item("test:water");
        ComponentStackKey washedDust = item("test:washed_tin_dust");

        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(rawTin, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(cobble, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(water, WorldSourceKind.naturalFluid, 0.25, false)
                .inWorldFacility(water)
                // Chest loot & mob drops contain craftable processed metals AND an uncraftable press!
                .worldSource(tinIngot, WorldSourceKind.mobDrop, 2.5, false)
                .worldSource(tinDust, WorldSourceKind.chestLoot, 18.0, false)
                .worldSource(rarePress, WorldSourceKind.chestLoot, 18.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        ub.internResource(rarePress);
        ub.internResource(water);

        // Craft furnace & crusher from cobble (handcraftable).
        addHandRecipe(ub, "test:make_furnace", List.of(amt(cobble, 8)), List.of(amt(furnace, 1)));
        addHandRecipe(ub, "test:make_crusher", List.of(amt(cobble, 4)), List.of(amt(crusher, 1)));
        // Smelt raw_tin -> tin_ingot in furnace; crush tin_ingot -> tin_dust in crusher.
        addMachineRecipe(
            ub, sysPress, "test:smelt_tin", furnace, false, 200L, List.of(amt(rawTin, 1)), List.of(amt(tinIngot, 1))
        );
        addMachineRecipe(
            ub, sysCrush, "test:crush_tin", crusher, false, 100L, List.of(amt(tinIngot, 1)), List.of(amt(tinDust, 1))
        );
        // Wash tin_dust -> washed_tin_dust using in-world water (MUST NOT appear in newFacilitiesToBuild!).
        addMachineRecipe(
            ub, sysMachA, "test:wash_tin", water, false, 40L, List.of(amt(tinDust, 1)), List.of(amt(washedDust, 1))
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());

        // 1. Crafting 2x washed_tin_dust MUST decompose all the way to 2x raw_tin (NOT stop at mobDrop/chestLoot!),
        //    and MUST NOT list in-world natural water as a new facility to build!
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(washedDust, 2L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(2L, plan.worldResourcesAcquired().getOrDefault(rawTin, 0L), "Must decompose down to raw ore");
        assertEquals(0L, plan.worldResourcesAcquired().getOrDefault(tinIngot, 0L), "Must not stop at mob-dropped ingot");
        assertEquals(0L, plan.worldResourcesAcquired().getOrDefault(tinDust, 0L), "Must not stop at chest-looted dust");
        assertFalse(plan.newFacilitiesToBuild().contains(water), "Natural in-world fluid must not be a new facility");

        // 2. Uncraftable chest loot (rare_press) MUST remain reachable via Pass-2 chestLoot admission!
        MaterializedProductionPlan pressPlan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(rarePress, 1L)
        );
        assertTrue(pressPlan.isFeasible());
        assertEquals(1L, pressPlan.worldResourcesAcquired().getOrDefault(rarePress, 0L));
    }

    @Test
    void chestLootedCraftableMetalPartStillDecomposesToMissingUpstreamRawOre() {
        ComponentStackKey cobble = item("test:cobble");
        ComponentStackKey furnace = item("test:furnace");
        ComponentStackKey rawAluminum = item("test:raw_aluminum");
        ComponentStackKey aluminumIngot = item("test:aluminum_ingot");
        ComponentStackKey aluminumRod = item("test:aluminum_rod");

        // Skyblock scenario: cobble is a world source, raw_aluminum is NOT yet a world source,
        // while modded village chest loot contains processed aluminum_rod!
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(cobble, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(aluminumRod, WorldSourceKind.chestLoot, 18.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addHandRecipe(ub, "test:make_furnace", List.of(amt(cobble, 8)), List.of(amt(furnace, 1)));
        addMachineRecipe(
            ub,
            sysPress,
            "test:smelt_aluminum",
            furnace,
            false,
            200L,
            List.of(amt(rawAluminum, 1)),
            List.of(amt(aluminumIngot, 1))
        );
        addHandRecipe(ub, "test:make_aluminum_rod", List.of(amt(aluminumIngot, 2)), List.of(amt(aluminumRod, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());

        // Case A: raw_aluminum has no recipes (natural root) while aluminum_rod is in chestLoot:
        // must still craft aluminum_rod -> aluminum_ingot -> 2x raw_aluminum (zero chestLoot shortcut!).
        MaterializedProductionPlan naturalPlan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(aluminumRod, 1L)
        );
        assertEquals(SolvedFlowResult.Status.optimal, naturalPlan.status());
        assertEquals(0L, naturalPlan.worldResourcesAcquired().getOrDefault(aluminumRod, 0L));
        assertEquals(2L, naturalPlan.worldResourcesAcquired().getOrDefault(rawAluminum, 0L));
        assertTrue(naturalPlan.conservationAudit().transientExactConserved());

        // Case B: even when raw_aluminum is explicitly unreachable (e.g., skyblock world-source blocked),
        // Pass 2 must STILL NOT admit craftable aluminum_rod from chestLoot — it must decompose to raw_aluminum!
        ProductionBeliefSnapshot blockedOreBelief = ProductionBeliefSnapshot.builder()
                .blockWorldSource(rawAluminum)
                .build();
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            blockedOreBelief,
            ProductionQuery.transientCraft(aluminumRod, 1L)
        );
        assertEquals(
            SolvedFlowResult.Status.optimalWithAssumptions,
            plan.status(),
            "Craftable aluminum_rod must NOT short-circuit to optimal via chestLoot when raw_aluminum is blocked"
        );
        assertEquals(
            0L,
            plan.worldResourcesAcquired().getOrDefault(aluminumRod, 0L),
            "Must never acquire craftable aluminum_rod from chestLoot"
        );
        assertEquals(
            0L,
            plan.assumedResources().getOrDefault(aluminumRod, 0L),
            "Must decompose past aluminum_rod rather than assuming it"
        );
        assertEquals(
            2L,
            plan.assumedResources().getOrDefault(rawAluminum, 0L),
            "Must decompose all the way down to raw_aluminum as the upstream blocker"
        );
        assertTrue(
            plan.blockerDecisions().stream().anyMatch(bd -> bd.involvedResources().contains(rawAluminum)),
            "Blocker decision must surface raw_aluminum"
        );
        assertTrue(plan.conservationAudit().transientExactConserved());
    }

    @Test
    void lazyCausalCycleEliminationBreaksUnownedMachineSelfBootstrap() {
        ComponentStackKey iron = item("test:iron_ingot");
        ComponentStackKey ore = item("test:star_ore");
        ComponentStackKey blastFurnace = item("test:blast_furnace");
        ComponentStackKey starCore = item("test:star_core");
        ComponentStackKey product = item("test:final_alloy");

        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(iron, WorldSourceKind.blockDrop, 2.0, false)
                .worldSource(ore, WorldSourceKind.blockDrop, 0.5, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Legitimate bootstrap: 10 iron -> 1 blast_furnace (more expensive than paradoxical shortcut!)
        addHandRecipe(ub, "test:vanilla_blast_furnace", List.of(amt(iron, 10)), List.of(amt(blastFurnace, 1)));
        // Paradoxical shortcut: 1 star_core -> 1 blast_furnace, where star_core REQUIRES blast_furnace!
        addMachineRecipe(
            ub, sysPress, "test:blast_star_core", blastFurnace, false, 100L, List.of(amt(ore, 1)), List.of(amt(starCore, 1))
        );
        addHandRecipe(ub, "test:paradox_blast_furnace", List.of(amt(starCore, 1)), List.of(amt(blastFurnace, 1)));
        // Target requires 2 star_core (uses blast_furnace).
        addHandRecipe(ub, "test:craft_final_alloy", List.of(amt(starCore, 2)), List.of(amt(product, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(product, 1L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        List<String> recipeIds = plan.transientSteps().stream()
                .map(s -> s.recipeKey().explicitRecipeId().map(Object::toString).orElse(""))
                .toList();
        assertFalse(recipeIds.isEmpty());
        assertFalse(
            recipeIds.contains("test:paradox_blast_furnace"),
            "Causal-cycle elimination must reject paradoxical self-bootstrapping blast_furnace recipe"
        );
        assertTrue(
            recipeIds.contains("test:vanilla_blast_furnace"),
            "Must build blast_furnace cleanly from vanilla iron recipe"
        );
    }

    @Test
    void causalSafeCatalystSelectionAvoidsSelfLoopAndZeroFloatingFacilities() {
        ComponentStackKey dust = item("test:soul_dust");
        ComponentStackKey will = item("test:demonic_will");
        ComponentStackKey gemPetty = item("test:gem_petty");
        ComponentStackKey gemLesser = item("test:gem_lesser");

        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(dust, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(will, WorldSourceKind.blockDrop, 5.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int dustId = ub.internResource(dust);
        int willId = ub.internResource(will);
        int pettyId = ub.internResource(gemPetty);
        int lesserId = ub.internResource(gemLesser);
        int catPoolId = ub.internPool(Optional.empty(), new int[]{pettyId, lesserId, willId});

        // Recipe crafting gem_petty accepts a tiered catalyst pool containing gem_petty itself AND upstream will!
        ub.addRecipe(
            sysMachA,
            Optional.of(ResourceLocation.parse("test:forge_gem_petty")),
            new MachineCapabilityId(sysMachA),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(ub.internSingletonPool(dustId), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new ChannelRequirement(ChannelKind.catalyst, catPoolId, 1L, 0, 0)),
            List.of(new ProducedOutputSlot(pettyId, 1L, 1.0f)),
            40L,
            0L
        );
        addHandRecipe(ub, "test:upgrade_gem_lesser", List.of(amt(gemPetty, 2)), List.of(amt(gemLesser, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(gemLesser, 1L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        var pettyStep = plan.transientSteps().stream()
                .filter(s -> s.outputs().containsKey(gemPetty))
                .findFirst()
                .orElseThrow();
        assertFalse(
            pettyStep.requiredCatalysts().contains(gemPetty),
            "Crafting gem_petty must NOT pick gem_petty itself as its own catalyst"
        );
        assertTrue(
            pettyStep.requiredCatalysts().contains(will),
            "Must pick strictly upstream catalyst demonic_will"
        );
        // Every new facility to build must be referenced by at least one emitted TransientStep (zero floating sinks!).
        for (ComponentStackKey fac : plan.newFacilitiesToBuild()) {
            boolean used = plan.transientSteps().stream().anyMatch(
                ts -> fac.equals(ts.requiredMachine()) || ts.requiredCatalysts().contains(fac)
            );
            assertTrue(used, "Facility " + fac.displayId() + " must be used by an active step (no floating sinks)");
        }
    }

    @Test
    void hardPinnedTargetRecipeWithUnreachableDisassemblyShardExpandsCleanly() {
        ComponentStackKey star = item("test:atm_star");
        ComponentStackKey shard = item("test:atm_star_shard");
        ComponentStackKey glue = item("test:star_glue");

        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(glue, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Circular disassembly + reassembly between star and 9 shards (neither is a world source).
        addHandRecipe(ub, "test:star_to_shards", List.of(amt(star, 1)), List.of(amt(shard, 9)));
        addHandRecipe(ub, "test:star_from_shards", List.of(amt(shard, 9), amt(glue, 1)), List.of(amt(star, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        CompiledRecipeKey pinnedKey = model.universe().recipeOf(1).key();
        ProductionBeliefSnapshot belief = ProductionBeliefSnapshot.builder()
                .pinRecipe(pinnedKey)
                .build();

        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            belief,
            ProductionQuery.transientCraft(star, 1L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(1, plan.transientSteps().size(), "Pinned star_from_shards recipe must execute instead of steps=0");
        assertEquals(pinnedKey, plan.transientSteps().getFirst().recipeKey());
        assertEquals(0L, plan.assumedResources().getOrDefault(star, 0L), "Must NOT directly assume target atm_star");
        assertEquals(9L, plan.assumedResources().getOrDefault(shard, 0L), "Must assume the missing 9 shards");
    }

    @Test
    void orphanedUnifiedTagSiblingIsNeverTreatedAsWorldSource() {
        ComponentStackKey rawIron = item("minecraft:raw_iron");
        ComponentStackKey ironIngot = item("minecraft:iron_ingot");
        ComponentStackKey craftableGear = item("moda:iron_gear");
        ComponentStackKey orphanedGear = item("modb:iron_gear");
        ComponentStackKey machineFrame = item("moda:machine_frame");

        // modb:iron_gear has NO recipe (unified away) and is tagged in #c:gears/iron alongside moda:iron_gear,
        // and even appears in chestLoot — structurally it is an orphaned tag sibling, NOT a free base source!
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(rawIron, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(orphanedGear, WorldSourceKind.chestLoot, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int idRawIron = ub.internResource(rawIron);
        int idIngot = ub.internResource(ironIngot);
        int idCraftGear = ub.internResource(craftableGear);
        int idOrphanGear = ub.internResource(orphanedGear);
        int idFrame = ub.internResource(machineFrame);

        addHandRecipe(ub, "moda:smelt_iron", List.of(amt(rawIron, 1)), List.of(amt(ironIngot, 1)));
        addHandRecipe(ub, "moda:craft_iron_gear", List.of(amt(ironIngot, 4)), List.of(amt(craftableGear, 1)));

        int gearPool = ub.internPool(
            Optional.empty(),
            new int[]{idOrphanGear, idCraftGear}
        );
        ub.addRecipe(
            sysCrafting,
            Optional.of(ResourceLocation.parse("moda:machine_frame")),
            new MachineCapabilityId(sysCrafting),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(gearPool, 2L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idFrame, 1L, 1.0f)),
            0L,
            0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(machineFrame, 1L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(
            0L,
            plan.worldResourcesAcquired().getOrDefault(orphanedGear, 0L),
            "Orphaned unified tag sibling modb:iron_gear must NEVER be treated as a free world source"
        );
        assertEquals(
            8L,
            plan.worldResourcesAcquired().getOrDefault(rawIron, 0L),
            "2 gears x 4 ingots must decompose all the way down to 8 raw_iron"
        );
        assertTrue(
            plan.transientSteps().stream().anyMatch(ts -> ts.outputs().containsKey(craftableGear)),
            "Craftable sibling moda:iron_gear must be crafted"
        );
    }

    @Test
    void unattributedMachineFreeTierCRecipeLosesToVerifiedCrafting() {
        ComponentStackKey emerald = item("minecraft:emerald");
        ComponentStackKey rawIron = item("minecraft:raw_iron");
        ComponentStackKey ironIngot = item("minecraft:iron_ingot");
        ComponentStackKey ironGear = item("test:iron_gear");

        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(emerald, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(rawIron, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(truth)
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int idEmerald = ub.internResource(emerald);
        int idRawIron = ub.internResource(rawIron);
        int idIngot = ub.internResource(ironIngot);
        int idGear = ub.internResource(ironGear);

        // Verified Tier-A chain: raw_iron -> iron_ingot -> iron_gear.
        addHandRecipe(ub, "test:smelt_iron", List.of(amt(rawIron, 1)), List.of(amt(ironIngot, 1)));
        addHandRecipe(ub, "test:craft_iron_gear", List.of(amt(ironIngot, 4)), List.of(amt(ironGear, 1)));

        // Unattributed machine-free Tier-C recipe (e.g., JEI villager trade): 1 emerald -> 1 iron_gear.
        Namespace sysTrade = OfflineContentTypes.parseNamespace("jeistuff:villager_trade");
        ub.addRecipe(
            sysTrade,
            Optional.of(ResourceLocation.parse("jeistuff:trade_gear")),
            new MachineCapabilityId(sysTrade),
            List.of(),
            false,
            RecipeEvidenceTier.tierC,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(ub.internSingletonPool(idEmerald), 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idGear, 1L, 1.0f)),
            0L,
            0L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        MaterializedProductionPlan plan = solveAndMaterialize(
            model,
            ProductionBeliefSnapshot.empty(),
            ProductionQuery.transientCraft(ironGear, 1L)
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertFalse(plan.transientSteps().isEmpty());
        assertEquals(
            0L,
            plan.worldResourcesAcquired().getOrDefault(emerald, 0L),
            "Verified Tier-A crafting chain must beat unattributed machine-free Tier-C trade"
        );
        assertEquals(
            4L,
            plan.worldResourcesAcquired().getOrDefault(rawIron, 0L),
            "Must craft iron_gear from 4 raw_iron"
        );
    }
}
