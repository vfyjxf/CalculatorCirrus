package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionOption;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionWriteback;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.ForkKind;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ChannelProvisionPlan;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayKind;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.InfeasibleReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.NeedsDecision;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PauseReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannelKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.ThroughputConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CirrusPlanningEngineTest {

    private static final Namespace craftingSys = Namespace.ofMc("crafting");
    private static final Namespace smeltingSys = Namespace.ofMc("smelting");
    private static final Namespace crushingSys = Namespace.of("testmod", "crushing");
    private static final Namespace tier1Sys = Namespace.of("testmod", "assembler");
    private static final Namespace tier2Sys = Namespace.of("testmod", "press");
    private static final Namespace upgradeSys = Namespace.of("testmod", "arcane_anvil");

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static ComponentStackKey itemWithComp(String ns, String path, String compJson) {
        return OfflineContentTypes.itemWithComponents(ResourceLocation.fromNamespaceAndPath(ns, path), compJson);
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static ConsumedInputSlot in(int resId, long amt) {
        return new ConsumedInputSlot(Optional.empty(), new int[]{resId}, amt, SlotMatchMode.identity, Optional.empty());
    }

    private static OutputSlot out(int resId, long amt) {
        return new OutputSlot(resId, amt, 1.0f);
    }

    private static void addRecipe(
        RawRecipeGraph.Builder b,
        Namespace sys,
        String idPath,
        List<MachineEntry> machines,
        boolean hand,
        List<ConsumedInputSlot> inputs,
        List<ChannelSlot> channels,
        List<OutputSlot> outputs,
        long durationTicks
    ) {
        b.addRecipe(
            sys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", idPath)),
            MachineCapabilityGroups.capabilityOf(sys),
            machines,
            hand,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            inputs,
            channels,
            outputs,
            durationTicks,
            0L,
            0L,
            false
        );
    }

    /**
     * Strict forward execution simulator verifying every invariant of a Stage 3 {@link ExecutionGraph}:
     * <ol>
     *     <li>Step indices are strictly sequential {@code 0..N-1}.</li>
     *     <li>Initial stock is never over-consumed.</li>
     *     <li>Every craft step executes only when all required channels are already owned or previously provisioned.</li>
     *     <li>Every consumed input is present in the live pool at the exact moment it is consumed (never goes negative).</li>
     *     <li>Every primary target quantity is met in full, and remaining live pool equals {@code totalSurplusByproducts}.</li>
     *     <li>Total acquired bases and total consumed stock match the graph summary maps identically.</li>
     * </ol>
     */
    static void verifyExecutionGraphConservation(
        ExecutionGraph graph,
        ResolvedWorldView world,
        PlanningInventoryView initialInventory,
        Map<ComponentStackKey, Long> primaryTargets
    ) {
        Map<ComponentStackKey, Long> stockPool = new HashMap<>(initialInventory.exactEntries());
        Map<ComponentStackKey, Long> livePool = new HashMap<>();
        Map<ComponentStackKey, Long> talliedAcquired = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> talliedStock = new LinkedHashMap<>();
        Set<ChannelKey> readyChannels = new HashSet<>();

        for (ReusableChannel ch : world.channels().values()) {
            if (world.channelStatus(ch.key()).map(ChannelStatus::isOwned).orElse(false)) {
                readyChannels.add(ch.key());
            }
        }

        List<ScheduledStep> steps = graph.steps();
        for (int i = 0; i < steps.size(); i++) {
            ScheduledStep step = steps.get(i);
            assertEquals(i, step.stepIndex(), "Step index must be sequential");

            if (step instanceof AcquireBaseStep acq) {
                livePool.merge(acq.resource(), acq.amount(), Long::sum);
                talliedAcquired.merge(acq.resource(), acq.amount(), Long::sum);
            } else if (step instanceof ConsumeStockStep cs) {
                long avail = stockPool.getOrDefault(cs.resource(), 0L);
                assertTrue(
                    avail >= cs.amount(),
                    "Stock underflow on " + cs.resource() + ": avail=" + avail + " need=" + cs.amount()
                );
                stockPool.put(cs.resource(), avail - cs.amount());
                livePool.merge(cs.resource(), cs.amount(), Long::sum);
                talliedStock.merge(cs.resource(), cs.amount(), Long::sum);
            } else if (step instanceof StockOverlayStep ov) {
                for (Map.Entry<ComponentStackKey, Long> e : ov.consumedInputs().entrySet()) {
                    long have = livePool.getOrDefault(e.getKey(), 0L);
                    assertTrue(
                        have >= e.getValue(),
                        "Live pool underflow before stock overlay " + ov.recipeKey() + " on " + e.getKey()
                                + ": have=" + have + " need=" + e.getValue()
                    );
                    livePool.put(e.getKey(), have - e.getValue());
                }
                for (Map.Entry<ComponentStackKey, Long> e : ov.producedOutputs().entrySet()) {
                    livePool.merge(e.getKey(), e.getValue(), Long::sum);
                }
            } else if (step instanceof CraftBatchStep cb) {
                for (ReusableChannel ch : cb.requiredChannels()) {
                    assertTrue(
                        readyChannels.contains(ch.key()),
                        "Craft step " + cb.recipeKey() + " executed before channel " + ch.key() + " was available"
                    );
                }
                for (Map.Entry<ComponentStackKey, Long> e : cb.consumedInputs().entrySet()) {
                    long have = livePool.getOrDefault(e.getKey(), 0L);
                    assertTrue(
                        have >= e.getValue(),
                        "Live pool underflow before craft " + cb.recipeKey() + " on " + e.getKey()
                                + ": have=" + have + " need=" + e.getValue()
                    );
                    livePool.put(e.getKey(), have - e.getValue());
                }
                for (Map.Entry<ComponentStackKey, Long> e : cb.producedOutputs().entrySet()) {
                    livePool.merge(e.getKey(), e.getValue(), Long::sum);
                }
                for (Map.Entry<ComponentStackKey, Long> e : cb.carrierReturnByproducts().entrySet()) {
                    livePool.merge(e.getKey(), e.getValue(), Long::sum);
                }
            } else if (step instanceof ExecutionGraph.SteadyCycleLoopStep loop) {
                for (Map.Entry<ComponentStackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                    long have = livePool.getOrDefault(se.getKey(), 0L);
                    assertTrue(
                        have >= se.getValue(),
                        "Live pool underflow on working seed " + se.getKey() + ": have=" + have + " need=" + se.getValue()
                    );
                }
                for (Map.Entry<ComponentStackKey, Long> e : loop.externalConsumedInputsPerIteration().entrySet()) {
                    long need = e.getValue() * loop.iterations();
                    long have = livePool.getOrDefault(e.getKey(), 0L);
                    assertTrue(
                        have >= need,
                        "Live pool underflow before steady cycle loop on " + e.getKey() + ": have=" + have + " need=" + need
                    );
                    livePool.put(e.getKey(), have - need);
                }
                for (Map.Entry<ComponentStackKey, Long> e : loop.externalProducedOutputsPerIteration().entrySet()) {
                    livePool.merge(e.getKey(), e.getValue() * loop.iterations(), Long::sum);
                }
                for (Map.Entry<ComponentStackKey, Long> e : loop.carrierReturnByproductsPerIteration().entrySet()) {
                    livePool.merge(e.getKey(), e.getValue() * loop.iterations(), Long::sum);
                }
            } else if (step instanceof ProvisionChannelStep prov) {
                long have = livePool.getOrDefault(prov.itemConsumed(), 0L);
                assertTrue(
                    have >= prov.count(),
                    "Live pool underflow before provisioning " + prov.channel().key()
                            + " item " + prov.itemConsumed() + ": have=" + have + " need=" + prov.count()
                );
                livePool.put(prov.itemConsumed(), have - prov.count());
                readyChannels.add(prov.channel().key());
                for (ReusableChannel extra : prov.additionalUnlockedChannels()) {
                    readyChannels.add(extra.key());
                }
            }
        }

        for (Map.Entry<ComponentStackKey, Long> target : primaryTargets.entrySet()) {
            long have = livePool.getOrDefault(target.getKey(), 0L);
            assertTrue(
                have >= target.getValue(),
                "Target shortfall for " + target.getKey() + ": have=" + have + " need=" + target.getValue()
            );
            livePool.put(target.getKey(), have - target.getValue());
        }

        Map<ComponentStackKey, Long> expectedSurplus = new LinkedHashMap<>();
        for (Map.Entry<ComponentStackKey, Long> e : livePool.entrySet()) {
            if (e.getValue() > 0L) {
                expectedSurplus.put(e.getKey(), e.getValue());
            }
        }
        assertEquals(expectedSurplus, graph.totalSurplusByproducts(), "Surplus byproducts must match simulation");
        assertEquals(talliedAcquired, graph.totalBaseAcquisitions(), "Acquired bases must match simulation");
        assertEquals(talliedStock, graph.totalStockConsumed(), "Consumed stock must match simulation");
    }

    @Test
    void honestChannelPricingFavorsOwnedOnSmallOrdersAndNewMachineOnLargeOrders() {
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey baseSteel = item("testmod", "base_steel");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        ComponentStackKey crusherItem = item("testmod", "crusher");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");
        MachineEntry crusherMachine = machine("testmod", "crusher");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        int rawIronId = b.internResource(rawIron);
        int baseSteelId = b.internResource(baseSteel);
        int ironIngotId = b.internResource(ironIngot);
        int crusherId = b.internResource(crusherItem);
        b.internResource(furnaceItem);

        // Owned furnace: 1 raw_iron -> 1 iron_ingot
        addRecipe(b, smeltingSys, "smelt_iron", List.of(furnaceMachine), false, List.of(in(rawIronId, 1)), List.of(), List.of(out(ironIngotId, 1)), 200L);
        // Unowned crusher: 1 raw_iron -> 2 iron_ingot (2x material efficiency!)
        addRecipe(b, crushingSys, "crush_iron", List.of(crusherMachine), false, List.of(in(rawIronId, 1)), List.of(), List.of(out(ironIngotId, 2)), 100L);
        // Crusher built by hand from 40 base_steel
        addRecipe(b, craftingSys, "craft_crusher", List.of(), true, List.of(in(baseSteelId, 40)), List.of(), List.of(out(crusherId, 1)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(rawIron)
                .promoteBaseSource(baseSteel)
                .ownMachine(furnaceMachine, 1)
                .ownMachineCapability(MachineCapabilityGroups.capabilityOf(smeltingSys), 1)
                .build();

        // 1. Small order (10 iron_ingot): owned furnace costs ~10, building crusher costs 40 steel + 5 iron -> furnace wins cleanly!
        PlanningQuery smallQuery = PlanningQuery.nonInteractive(ironIngot, 10L);
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
        PlanOutcome smallOut = CirrusPlanningEngine.instance().plan(world, smallQuery);
        assertTrue(smallOut instanceof Solved, "Expected Solved for small order, got " + smallOut);
        Solved smallSolved = (Solved) smallOut;
        assertTrue(smallSolved.plan().provisionedChannels().isEmpty(), "Small order must NOT build expensive unowned crusher");
        assertEquals(10L, smallSolved.plan().totalBaseAcquisitions().getOrDefault(rawIron, 0L));
        assertEquals(0L, smallSolved.plan().totalBaseAcquisitions().getOrDefault(baseSteel, 0L));
        verifyExecutionGraphConservation(smallSolved.plan(), world, PlanningInventoryView.empty, smallQuery.targets());

        // 2. Large order (200 iron_ingot): furnace costs ~200, building crusher costs 40 steel + 100 iron = ~140 -> crusher wins honestly!
        PlanningQuery largeQuery = PlanningQuery.nonInteractive(ironIngot, 200L);
        PlanOutcome largeOut = CirrusPlanningEngine.instance().plan(world, largeQuery);
        assertTrue(largeOut instanceof Solved, "Expected Solved for large order, got " + largeOut);
        Solved largeSolved = (Solved) largeOut;
        assertEquals(1, largeSolved.plan().provisionedChannels().size(), "Large order must provision the crusher");
        assertEquals(100L, largeSolved.plan().totalBaseAcquisitions().getOrDefault(rawIron, 0L));
        assertEquals(40L, largeSolved.plan().totalBaseAcquisitions().getOrDefault(baseSteel, 0L));

        int provisionIdx = -1;
        int firstCrushIdx = -1;
        for (ScheduledStep s : largeSolved.plan().steps()) {
            if (s instanceof ProvisionChannelStep prov && prov.itemConsumed().equals(crusherItem)) {
                provisionIdx = prov.stepIndex();
            } else if (s instanceof CraftBatchStep cb && cb.systemId().equals(crushingSys) && firstCrushIdx < 0) {
                firstCrushIdx = cb.stepIndex();
            }
        }
        assertTrue(provisionIdx >= 0 && firstCrushIdx > provisionIdx, "ProvisionChannelStep must strictly precede crushing");
        verifyExecutionGraphConservation(largeSolved.plan(), world, PlanningInventoryView.empty, largeQuery.targets());
    }

    @Test
    void closeCostChannelRoutesTriggerInteractivePauseAndProfileWritebackResolvesImmediately() {
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey baseSteel = item("testmod", "base_steel");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey crusherItem = item("testmod", "crusher");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");
        MachineEntry crusherMachine = machine("testmod", "crusher");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(2L);
        int rawIronId = b.internResource(rawIron);
        int baseSteelId = b.internResource(baseSteel);
        int ironIngotId = b.internResource(ironIngot);
        int crusherId = b.internResource(crusherItem);

        // Owned furnace: 1 raw_iron -> 1 iron_ingot (for 60 iron -> cost ~60 + 3 = 63)
        addRecipe(b, smeltingSys, "smelt_iron", List.of(furnaceMachine), false, List.of(in(rawIronId, 1)), List.of(), List.of(out(ironIngotId, 1)), 200L);
        // Unowned crusher: 1 raw_iron -> 2 iron_ingot (for 60 iron -> 30 raw_iron + 28 setup = ~61, within 15% of 63!)
        addRecipe(b, crushingSys, "crush_iron", List.of(crusherMachine), false, List.of(in(rawIronId, 1)), List.of(), List.of(out(ironIngotId, 2)), 100L);
        addRecipe(b, craftingSys, "craft_crusher", List.of(), true, List.of(in(baseSteelId, 28)), List.of(), List.of(out(crusherId, 1)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(rawIron)
                .promoteBaseSource(baseSteel)
                .ownMachine(furnaceMachine, 1)
                .ownMachineCapability(MachineCapabilityGroups.capabilityOf(smeltingSys), 1)
                .strategy(StrategyConfig.builder().closeCostRatioThreshold(0.20).build())
                .build();

        // 1. Interactive mode pauses and presents both routes.
        PlanningQuery interactiveQuery = PlanningQuery.of(ironIngot, 60L);
        PlanOutcome pausedOut = CirrusPlanningEngine.instance().plan(purified, profile, PlanningInventoryView.empty, interactiveQuery);
        assertTrue(pausedOut instanceof NeedsDecision, "Expected interactive NeedsDecision on close-cost routes, got " + pausedOut);
        NeedsDecision needs = (NeedsDecision) pausedOut;
        assertEquals(PauseReason.closeChannelRoutes, needs.reason());
        assertTrue(needs.primaryFork().options().size() >= 2, "Expected at least 2 competing route options");
        assertTrue(needs.bestSoFarPreview().isPresent(), "Expected best-so-far preview");

        // 2. User selects the crushing option and commits writeback into Layer 2 WorldPlanningProfile.
        DecisionOption crushingOpt = needs.primaryFork().options().stream()
                .filter(o -> o.systemId().equals(crushingSys))
                .findFirst()
                .orElseThrow();
        WorldPlanningProfile updatedProfile = crushingOpt.primaryWriteback().applyTo(profile);

        // 3. Re-planning with updated profile immediately solves with the chosen route without pausing!
        ResolvedWorldView updatedWorld = ResolvedWorldView.resolve(purified, updatedProfile, PlanningInventoryView.empty);
        PlanOutcome resolvedOut = CirrusPlanningEngine.instance().plan(updatedWorld, interactiveQuery);
        assertTrue(resolvedOut instanceof Solved, "Expected immediate Solved after profile writeback, got " + resolvedOut);
        Solved resolved = (Solved) resolvedOut;
        boolean usedCrushing = resolved.plan().steps().stream()
                .anyMatch(s -> s instanceof CraftBatchStep cb && cb.systemId().equals(crushingSys));
        assertTrue(usedCrushing, "Pinned crushing route must be executed");
        verifyExecutionGraphConservation(resolved.plan(), updatedWorld, PlanningInventoryView.empty, interactiveQuery.targets());

        // 4. Non-interactive mode completes immediately with highlightedForks populated.
        PlanningQuery nonInteractiveQuery = PlanningQuery.nonInteractive(ironIngot, 60L);
        PlanOutcome nonBlockingOut = CirrusPlanningEngine.instance().plan(purified, profile, PlanningInventoryView.empty, nonInteractiveQuery);
        assertTrue(nonBlockingOut instanceof Solved, "Non-interactive query must not block");
        Solved nonBlocking = (Solved) nonBlockingOut;
        assertFalse(nonBlocking.highlightedForks().isEmpty(), "Non-interactive solve must still highlight key close-cost forks");
    }

    @Test
    void twoTierTechTreeProvisionsFlatWithoutRecursionAndStrictTopologicalOrder() {
        ComponentStackKey plank = item("minecraft", "oak_planks");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey goldIngot = item("minecraft", "gold_ingot");
        ComponentStackKey tier1Item = item("testmod", "assembler");
        ComponentStackKey tier2Item = item("testmod", "press");
        ComponentStackKey circuitPlate = item("testmod", "circuit_plate");
        MachineEntry tier1Machine = machine("testmod", "assembler");
        MachineEntry tier2Machine = machine("testmod", "press");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(3L);
        int plankId = b.internResource(plank);
        int ironId = b.internResource(ironIngot);
        int goldId = b.internResource(goldIngot);
        int tier1Id = b.internResource(tier1Item);
        int tier2Id = b.internResource(tier2Item);
        int plateId = b.internResource(circuitPlate);

        // Hand crafts tier1_assembler (Tier 1)
        addRecipe(b, craftingSys, "craft_assembler", List.of(), true, List.of(in(plankId, 4)), List.of(), List.of(out(tier1Id, 1)), 0L);
        // tier1_assembler crafts tier2_press (Tier 2)
        addRecipe(b, tier1Sys, "assemble_press", List.of(tier1Machine), false, List.of(in(ironId, 4)), List.of(), List.of(out(tier2Id, 1)), 100L);
        // tier2_press crafts circuit_plate (Primary target)
        addRecipe(b, tier2Sys, "press_plate", List.of(tier2Machine), false, List.of(in(goldId, 1)), List.of(), List.of(out(plateId, 1)), 80L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(plank)
                .promoteBaseSource(ironIngot)
                .promoteBaseSource(goldIngot)
                .build();

        PlanningQuery query = PlanningQuery.nonInteractive(circuitPlate, 5L);
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
        PlanOutcome outcome = CirrusPlanningEngine.instance().plan(world, query);
        assertTrue(outcome instanceof Solved, "Expected Solved for 2-tier tech tree, got " + outcome);
        Solved solved = (Solved) outcome;

        List<ChannelProvisionPlan> plans = solved.plan().provisionedChannels();
        assertEquals(2, plans.size(), "Must provision both Tier 1 and Tier 2 machines");
        assertEquals(1, plans.get(0).bootstrapTier());
        assertEquals(tier1Item, plans.get(0).itemBuilt());
        assertEquals(2, plans.get(1).bootstrapTier());
        assertEquals(tier2Item, plans.get(1).itemBuilt());

        int provT1Idx = -1;
        int craftT2Idx = -1;
        int provT2Idx = -1;
        int craftPlateIdx = -1;
        for (ScheduledStep s : solved.plan().steps()) {
            if (s instanceof ProvisionChannelStep p && p.itemConsumed().equals(tier1Item)) {
                provT1Idx = p.stepIndex();
            } else if (s instanceof CraftBatchStep c && c.producedOutputs().containsKey(tier2Item)) {
                craftT2Idx = c.stepIndex();
            } else if (s instanceof ProvisionChannelStep p && p.itemConsumed().equals(tier2Item)) {
                provT2Idx = p.stepIndex();
            } else if (s instanceof CraftBatchStep c && c.producedOutputs().containsKey(circuitPlate)) {
                craftPlateIdx = c.stepIndex();
            }
        }
        assertTrue(
            provT1Idx >= 0 && craftT2Idx > provT1Idx && provT2Idx > craftT2Idx && craftPlateIdx > provT2Idx,
            "Strict topological order required: provT1(" + provT1Idx + ") < craftT2(" + craftT2Idx
                    + ") < provT2(" + provT2Idx + ") < craftPlate(" + craftPlateIdx + ")"
        );
        verifyExecutionGraphConservation(solved.plan(), world, PlanningInventoryView.empty, query.targets());
    }

    @Test
    void targetDependentBootstrapMutualInterlockAndDisallowedBuildingAreRejectedCleanly() {
        ComponentStackKey baseOre = item("minecraft", "raw_iron");
        ComponentStackKey m1Item = item("testmod", "machine_a");
        ComponentStackKey m2Item = item("testmod", "machine_b");
        ComponentStackKey quantumCore = item("testmod", "quantum_core");
        MachineEntry m1 = machine("testmod", "machine_a");
        MachineEntry m2 = machine("testmod", "machine_b");

        // Case A: Target-dependent self-bootstrap (M1 needs quantum_core, quantum_core needs M1).
        RawRecipeGraph.Builder ba = RawRecipeGraph.builder(4L);
        int oreA = ba.internResource(baseOre);
        int m1A = ba.internResource(m1Item);
        int coreA = ba.internResource(quantumCore);
        addRecipe(ba, craftingSys, "craft_m1_needs_core", List.of(), true, List.of(in(coreA, 1)), List.of(), List.of(out(m1A, 1)), 0L);
        addRecipe(ba, tier1Sys, "make_core_in_m1", List.of(m1), false, List.of(in(oreA, 2)), List.of(), List.of(out(coreA, 1)), 100L);
        PurifiedRecipeGraph graphA = RecipeGraphPurifier.defaults().run(ba.build());
        WorldPlanningProfile profileA = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(baseOre)
                .build();
        PlanOutcome outA = CirrusPlanningEngine.instance().plan(graphA, profileA, PlanningInventoryView.empty, PlanningQuery.nonInteractive(quantumCore, 1L));
        assertTrue(outA instanceof Infeasible, "Target-dependent self-bootstrap must be infeasible");
        assertEquals(InfeasibleReason.channelBootstrapCycle, ((Infeasible) outA).reason());

        // Case B: Mutual interlock (M1 requires M2, M2 requires M1).
        RawRecipeGraph.Builder bb = RawRecipeGraph.builder(5L);
        int oreB = bb.internResource(baseOre);
        int m1B = bb.internResource(m1Item);
        int m2B = bb.internResource(m2Item);
        int coreB = bb.internResource(quantumCore);
        addRecipe(bb, tier2Sys, "craft_m1_in_m2", List.of(m2), false, List.of(in(oreB, 2)), List.of(), List.of(out(m1B, 1)), 100L);
        addRecipe(bb, tier1Sys, "craft_m2_in_m1", List.of(m1), false, List.of(in(oreB, 2)), List.of(), List.of(out(m2B, 1)), 100L);
        addRecipe(bb, tier1Sys, "make_core_in_m1", List.of(m1), false, List.of(in(oreB, 1)), List.of(), List.of(out(coreB, 1)), 100L);
        PurifiedRecipeGraph graphB = RecipeGraphPurifier.defaults().run(bb.build());
        PlanOutcome outB = CirrusPlanningEngine.instance().plan(graphB, profileA, PlanningInventoryView.empty, PlanningQuery.nonInteractive(quantumCore, 1L));
        assertTrue(outB instanceof Infeasible, "Mutual interlock must be infeasible");
        assertEquals(InfeasibleReason.channelBootstrapCycle, ((Infeasible) outB).reason());

        // Case C: Building disallowed by strategy.
        RawRecipeGraph.Builder bc = RawRecipeGraph.builder(6L);
        int oreC = bc.internResource(baseOre);
        int m1C = bc.internResource(m1Item);
        int coreC = bc.internResource(quantumCore);
        addRecipe(bc, craftingSys, "craft_m1_by_hand", List.of(), true, List.of(in(oreC, 4)), List.of(), List.of(out(m1C, 1)), 0L);
        addRecipe(bc, tier1Sys, "make_core_in_m1", List.of(m1), false, List.of(in(oreC, 1)), List.of(), List.of(out(coreC, 1)), 100L);
        PurifiedRecipeGraph graphC = RecipeGraphPurifier.defaults().run(bc.build());
        WorldPlanningProfile profileNoBuild = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(baseOre)
                .strategy(StrategyConfig.builder().allowBuildNewChannels(false).build())
                .build();
        PlanOutcome outC = CirrusPlanningEngine.instance().plan(graphC, profileNoBuild, PlanningInventoryView.empty, PlanningQuery.nonInteractive(quantumCore, 1L));
        assertTrue(outC instanceof Infeasible, "Unowned channel with allowBuildNewChannels=false must be infeasible");
        assertEquals(InfeasibleReason.buildingDisallowed, ((Infeasible) outC).reason());
    }

    @Test
    void futureThroughputRateModeProvisionsMultipleParallelChannels() {
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(7L);
        int cobbleId = b.internResource(cobble);
        int rawIronId = b.internResource(rawIron);
        int ironIngotId = b.internResource(ironIngot);
        int furnaceId = b.internResource(furnaceItem);

        // Furnace costs 8 cobble, takes 200 ticks (10s) per smelt.
        addRecipe(b, craftingSys, "craft_furnace", List.of(), true, List.of(in(cobbleId, 8)), List.of(), List.of(out(furnaceId, 1)), 0L);
        addRecipe(b, smeltingSys, "smelt_iron", List.of(furnaceMachine), false, List.of(in(rawIronId, 1)), List.of(), List.of(out(ironIngotId, 1)), 200L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        // Target throughput: 0.3 crafts/sec * 10s = 3 parallel furnaces!
        WorldPlanningProfile factoryProfile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .promoteBaseSource(rawIron)
                .strategy(StrategyConfig.builder().throughputConfig(new ThroughputConfig(0.3, 1)).build())
                .build();

        PlanningQuery query = PlanningQuery.nonInteractive(ironIngot, 10L);
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, factoryProfile, PlanningInventoryView.empty);
        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, query);
        assertTrue(out instanceof Solved, "Expected Solved in throughput mode, got " + out);
        Solved solved = (Solved) out;
        assertEquals(1, solved.plan().provisionedChannels().size());
        ChannelProvisionPlan plan = solved.plan().provisionedChannels().get(0);
        assertEquals(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(smeltingSys)), plan.channel().key());
        assertEquals(3L, plan.quantityToBuild(), "Throughput 0.3/s * 10s must provision 3 parallel furnaces");
        assertEquals(24L, solved.plan().totalBaseAcquisitions().getOrDefault(cobble, 0L));
        verifyExecutionGraphConservation(solved.plan(), world, PlanningInventoryView.empty, query.targets());
    }

    @Test
    void deterministicRoundingByproductNettingOverlaysAndTerminalUpgradesConserveMassExactly() {
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey ironGear = item("testmod", "iron_gear");
        ComponentStackKey mixedOre = item("testmod", "mixed_ore");
        ComponentStackKey ingotA = item("testmod", "ingot_a");
        ComponentStackKey ingotB = item("testmod", "ingot_b");
        ComponentStackKey alloyAb = item("testmod", "alloy_ab");
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey cobble1x = item("testmod", "cobble_1x");
        ComponentStackKey cobble2x = item("testmod", "cobble_2x");
        ComponentStackKey whiteWool = item("minecraft", "white_wool");
        ComponentStackKey redWool = item("minecraft", "red_wool");
        ComponentStackKey blueWool = item("minecraft", "blue_wool");
        ComponentStackKey greenWool = item("minecraft", "green_wool");
        ComponentStackKey redDye = item("minecraft", "red_dye");
        ComponentStackKey blueDye = item("minecraft", "blue_dye");
        ComponentStackKey greenDye = item("minecraft", "green_dye");
        ComponentStackKey poppy = item("minecraft", "poppy");
        ComponentStackKey plank = item("minecraft", "oak_planks");
        ComponentStackKey redBed = item("minecraft", "red_bed");
        ComponentStackKey bookL1 = itemWithComp("testmod", "spell_book", "{\"lvl\":1}");
        ComponentStackKey bookL2 = itemWithComp("testmod", "spell_book", "{\"lvl\":2}");
        ComponentStackKey bookL3 = itemWithComp("testmod", "spell_book", "{\"lvl\":3}");
        ComponentStackKey arcaneInk = item("testmod", "arcane_ink");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(8L);
        int ironId = b.internResource(ironIngot);
        int gearId = b.internResource(ironGear);
        int oreId = b.internResource(mixedOre);
        int aId = b.internResource(ingotA);
        int bId = b.internResource(ingotB);
        int alloyId = b.internResource(alloyAb);
        int cobbleId = b.internResource(cobble);
        int cobble1xId = b.internResource(cobble1x);
        int cobble2xId = b.internResource(cobble2x);
        int whiteWoolId = b.internResource(whiteWool);
        int redWoolId = b.internResource(redWool);
        int blueWoolId = b.internResource(blueWool);
        int greenWoolId = b.internResource(greenWool);
        int redDyeId = b.internResource(redDye);
        int blueDyeId = b.internResource(blueDye);
        int greenDyeId = b.internResource(greenDye);
        int poppyId = b.internResource(poppy);
        int plankId = b.internResource(plank);
        int redBedId = b.internResource(redBed);
        int bookL1Id = b.internResource(bookL1);
        int bookL2Id = b.internResource(bookL2);
        int bookL3Id = b.internResource(bookL3);
        int inkId = b.internResource(arcaneInk);

        // 1. Fractional batch rounding: 3 iron -> 2 gears
        addRecipe(b, craftingSys, "craft_gears", List.of(), true, List.of(in(ironId, 3)), List.of(), List.of(out(gearId, 2)), 0L);

        // 2. Co-product / byproduct netting: 1 mixed_ore -> 1 ingot_a + 1 ingot_b; alloy_ab needs both
        addRecipe(b, craftingSys, "split_ore", List.of(), true, List.of(in(oreId, 1)), List.of(), List.of(out(aId, 1), out(bId, 1)), 0L);
        addRecipe(b, craftingSys, "craft_alloy", List.of(), true, List.of(in(aId, 1), in(bId, 1)), List.of(), List.of(out(alloyId, 1)), 0L);

        // 3. R4 2-level reversible packing tree: cobble <-> 1x <-> 2x (9:1 each)
        addRecipe(b, craftingSys, "pack_1x", List.of(), true, List.of(in(cobbleId, 9)), List.of(), List.of(out(cobble1xId, 1)), 0L);
        addRecipe(b, craftingSys, "unpack_1x", List.of(), true, List.of(in(cobble1xId, 1)), List.of(), List.of(out(cobbleId, 9)), 0L);
        addRecipe(b, craftingSys, "pack_2x", List.of(), true, List.of(in(cobble1xId, 9)), List.of(), List.of(out(cobble2xId, 1)), 0L);
        addRecipe(b, craftingSys, "unpack_2x", List.of(), true, List.of(in(cobble2xId, 1)), List.of(), List.of(out(cobble1xId, 9)), 0L);

        // 4. R4 Variant clique (4 wool colors) + crafted red_dye from poppy + red_bed
        int[] wools = {whiteWoolId, redWoolId, blueWoolId, greenWoolId};
        int[] dyes = {redDyeId, blueDyeId, greenDyeId};
        int[] dyeTargets = {redWoolId, blueWoolId, greenWoolId};
        for (int s = 0; s < wools.length; s++) {
            for (int d = 0; d < dyes.length; d++) {
                if (wools[s] != dyeTargets[d]) {
                    addRecipe(
                        b,
                        craftingSys,
                        "dye_wool_" + s + "_" + d,
                        List.of(),
                        true,
                        List.of(in(wools[s], 1), in(dyes[d], 1)),
                        List.of(),
                        List.of(out(dyeTargets[d], 1)),
                        0L
                    );
                }
            }
        }
        addRecipe(b, craftingSys, "poppy_to_red_dye", List.of(), true, List.of(in(poppyId, 1)), List.of(), List.of(out(redDyeId, 1)), 0L);
        addRecipe(b, craftingSys, "craft_red_bed", List.of(), true, List.of(in(redWoolId, 3), in(plankId, 3)), List.of(), List.of(out(redBedId, 1)), 0L);

        // 5. P7/P8 Terminal component upgrade recipes (same item id with distinct components, zero consumers of bookL3)
        addRecipe(b, upgradeSys, "upgrade_book_l2", List.of(), true, List.of(in(bookL1Id, 1), in(inkId, 2)), List.of(), List.of(out(bookL2Id, 1)), 0L);
        addRecipe(b, upgradeSys, "upgrade_book_l3", List.of(), true, List.of(in(bookL2Id, 1), in(inkId, 4)), List.of(), List.of(out(bookL3Id, 1)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(ironIngot)
                .promoteBaseSource(mixedOre)
                .promoteBaseSource(poppy)
                .promoteBaseSource(plank)
                .promoteBaseSource(bookL1)
                .promoteBaseSource(arcaneInk)
                .build();

        // Check 1: Exact integer batch rounding (1 gear requires 1 batch = 3 iron, leaves 1 gear surplus)
        PlanningQuery gearQuery = PlanningQuery.nonInteractive(ironGear, 1L);
        ResolvedWorldView emptyWorld = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
        PlanOutcome gearOut = CirrusPlanningEngine.instance().plan(emptyWorld, gearQuery);
        assertTrue(gearOut instanceof Solved);
        Solved gearSolved = (Solved) gearOut;
        assertEquals(3L, gearSolved.plan().totalBaseAcquisitions().getOrDefault(ironIngot, 0L));
        assertEquals(1L, gearSolved.plan().totalSurplusByproducts().getOrDefault(ironGear, 0L));
        verifyExecutionGraphConservation(gearSolved.plan(), emptyWorld, PlanningInventoryView.empty, gearQuery.targets());

        // Check 2: Opportunistic byproduct netting (1 alloy_ab requires ONLY 1 mixed_ore, zero surplus)
        PlanningQuery alloyQuery = PlanningQuery.nonInteractive(alloyAb, 1L);
        PlanOutcome alloyOut = CirrusPlanningEngine.instance().plan(emptyWorld, alloyQuery);
        assertTrue(alloyOut instanceof Solved);
        Solved alloySolved = (Solved) alloyOut;
        assertEquals(1L, alloySolved.plan().totalBaseAcquisitions().getOrDefault(mixedOre, 0L));
        assertTrue(alloySolved.plan().totalSurplusByproducts().isEmpty());
        verifyExecutionGraphConservation(alloySolved.plan(), emptyWorld, PlanningInventoryView.empty, alloyQuery.targets());

        // Check 3: R4 Multi-hop stock unpacking (1 2x_cobble -> 9 1x_cobble -> 81 cobble for target 50 cobble)
        PlanningInventoryView cobbleInv = PlanningInventoryView.builder().add(cobble2x, 1L).build();
        ResolvedWorldView cobbleWorld = ResolvedWorldView.resolve(purified, profile, cobbleInv);
        PlanningQuery cobbleQuery = PlanningQuery.nonInteractive(cobble, 50L);
        PlanOutcome cobbleOut = CirrusPlanningEngine.instance().plan(cobbleWorld, cobbleQuery);
        assertTrue(cobbleOut instanceof Solved, "Expected multi-hop stock unpack Solved, got " + cobbleOut);
        Solved cobbleSolved = (Solved) cobbleOut;
        long unpackSteps = cobbleSolved.plan().steps().stream()
                .filter(s -> s instanceof StockOverlayStep ov && ov.overlayKind() == StockOverlayKind.packingStockUnpack)
                .count();
        assertEquals(2L, unpackSteps, "Expected 2 sequential unpack overlay steps (2x -> 1x -> base)");
        assertTrue(cobbleSolved.plan().totalBaseAcquisitions().isEmpty());
        assertEquals(31L, cobbleSolved.plan().totalSurplusByproducts().getOrDefault(cobble, 0L));
        verifyExecutionGraphConservation(cobbleSolved.plan(), cobbleWorld, cobbleInv, cobbleQuery.targets());

        // Check 4: R4 Stock-anchored variant dyeing with crafted dye (stocked white_wool + crafted red_dye -> red_bed)
        PlanningInventoryView woolInv = PlanningInventoryView.builder().add(whiteWool, 3L).build();
        ResolvedWorldView woolWorld = ResolvedWorldView.resolve(purified, profile, woolInv);
        PlanningQuery bedQuery = PlanningQuery.nonInteractive(redBed, 1L);
        PlanOutcome bedOut = CirrusPlanningEngine.instance().plan(woolWorld, bedQuery);
        assertTrue(bedOut instanceof Solved, "Expected red_bed Solved from stocked white_wool + crafted dye, got " + bedOut);
        Solved bedSolved = (Solved) bedOut;
        assertEquals(3L, bedSolved.plan().totalStockConsumed().getOrDefault(whiteWool, 0L));
        assertEquals(3L, bedSolved.plan().totalBaseAcquisitions().getOrDefault(poppy, 0L));
        assertEquals(3L, bedSolved.plan().totalBaseAcquisitions().getOrDefault(plank, 0L));
        verifyExecutionGraphConservation(bedSolved.plan(), woolWorld, woolInv, bedQuery.targets());

        // Check 5: P7/P8 Terminal component upgrade target (spell_book[lvl3] solved when targeted!)
        PlanningInventoryView bookInv = PlanningInventoryView.builder().add(bookL2, 1L).build();
        ResolvedWorldView bookWorld = ResolvedWorldView.resolve(purified, profile, bookInv);
        PlanningQuery bookQuery = PlanningQuery.nonInteractive(bookL3, 1L);
        PlanOutcome bookOut = CirrusPlanningEngine.instance().plan(bookWorld, bookQuery);
        assertTrue(bookOut instanceof Solved, "Expected terminal component upgrade Solved when directly targeted, got " + bookOut);
        Solved bookSolved = (Solved) bookOut;
        assertEquals(1L, bookSolved.plan().totalStockConsumed().getOrDefault(bookL2, 0L));
        assertEquals(4L, bookSolved.plan().totalBaseAcquisitions().getOrDefault(arcaneInk, 0L));
        verifyExecutionGraphConservation(bookSolved.plan(), bookWorld, bookInv, bookQuery.targets());
    }

    @Test
    void boundedCutLoopEliminatesThreeHopZeroBaseExploitAndTriggersEarlyStopWhenBudgetTiny() {
        ComponentStackKey ore = item("testmod", "honest_ore");
        ComponentStackKey itemA = item("testmod", "loop_a");
        ComponentStackKey itemB = item("testmod", "loop_b");
        ComponentStackKey itemC = item("testmod", "loop_c");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(9L);
        int oreId = b.internResource(ore);
        int aId = b.internResource(itemA);
        int bId = b.internResource(itemB);
        int cId = b.internResource(itemC);

        // Honest route: 2 ore -> 1 itemA
        addRecipe(b, craftingSys, "honest_a", List.of(), true, List.of(in(oreId, 2)), List.of(), List.of(out(aId, 1)), 0L);
        // 3-hop zero-base exploit cycle (bypasses 1-hop and 2-hop static quarantine): A -> B -> C -> 2 A
        addRecipe(b, craftingSys, "cycle_ab", List.of(), true, List.of(in(aId, 1)), List.of(), List.of(out(bId, 1)), 0L);
        addRecipe(b, craftingSys, "cycle_bc", List.of(), true, List.of(in(bId, 1)), List.of(), List.of(out(cId, 1)), 0L);
        addRecipe(b, craftingSys, "cycle_ca_dupe", List.of(), true, List.of(in(cId, 1)), List.of(), List.of(out(aId, 2)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(ore)
                .build();

        // Default maxCutRounds (8) cuts the 3-hop unbounded ray / zero-external-input cycle and delivers the honest plan!
        PlanningQuery query = PlanningQuery.nonInteractive(itemA, 5L);
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);
        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, query);
        assertTrue(out instanceof Solved, "Cut loop must cleanly eliminate 3-hop exploit cycle, got " + out);
        Solved solved = (Solved) out;
        assertEquals(10L, solved.plan().totalBaseAcquisitions().getOrDefault(ore, 0L));
        assertTrue(solved.metrics().cutRounds() >= 1, "Expected at least 1 cut round to eliminate the 3-hop cycle");
        verifyExecutionGraphConservation(solved.plan(), world, PlanningInventoryView.empty, query.targets());

        // Tiny maxCutRounds = 1 on interactive mode with TWO independent 3-hop cycles triggers cutRoundsExceeded pause.
        RawRecipeGraph.Builder b2 = RawRecipeGraph.builder(10L);
        int ore2 = b2.internResource(ore);
        int a2 = b2.internResource(itemA);
        int b2Id = b2.internResource(itemB);
        int c2Id = b2.internResource(itemC);
        int d2Id = b2.internResource(item("testmod", "loop_d"));
        int e2Id = b2.internResource(item("testmod", "loop_e"));
        addRecipe(b2, craftingSys, "honest_a2", List.of(), true, List.of(in(ore2, 2)), List.of(), List.of(out(a2, 1)), 0L);
        addRecipe(b2, craftingSys, "cycle1_ab", List.of(), true, List.of(in(a2, 1)), List.of(), List.of(out(b2Id, 1)), 0L);
        addRecipe(b2, craftingSys, "cycle1_bc", List.of(), true, List.of(in(b2Id, 1)), List.of(), List.of(out(c2Id, 1)), 0L);
        addRecipe(b2, craftingSys, "cycle1_ca", List.of(), true, List.of(in(c2Id, 1)), List.of(), List.of(out(a2, 2)), 0L);
        addRecipe(b2, craftingSys, "cycle2_ad", List.of(), true, List.of(in(a2, 1)), List.of(), List.of(out(d2Id, 1)), 0L);
        addRecipe(b2, craftingSys, "cycle2_de", List.of(), true, List.of(in(d2Id, 1)), List.of(), List.of(out(e2Id, 1)), 0L);
        addRecipe(b2, craftingSys, "cycle2_ea", List.of(), true, List.of(in(e2Id, 1)), List.of(), List.of(out(a2, 2)), 0L);

        PurifiedRecipeGraph purified2 = RecipeGraphPurifier.defaults().run(b2.build());
        WorldPlanningProfile tinyCutProfile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(ore)
                .strategy(StrategyConfig.builder().maxCutRounds(1).build())
                .build();
        PlanOutcome tinyOut = CirrusPlanningEngine.instance().plan(
            purified2,
            tinyCutProfile,
            PlanningInventoryView.empty,
            PlanningQuery.of(itemA, 5L)
        );
        assertTrue(
            tinyOut instanceof NeedsDecision nd && nd.reason() == PauseReason.cutRoundsExceeded
                    || tinyOut instanceof Infeasible,
            "Tiny maxCutRounds=1 must stop immediately on second cycle instead of looping, got " + tinyOut
        );
    }

    @Test
    void sharedStockAcrossStage2ProvisioningAndStage1PrimaryProductionNeverDoubleSpends() {
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey stone = item("minecraft", "stone");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(11L);
        int cobbleId = b.internResource(cobble);
        int stoneId = b.internResource(stone);
        int furnaceId = b.internResource(furnaceItem);

        // Furnace costs 8 cobble; smelting 1 cobble -> 1 stone requires furnace.
        addRecipe(b, craftingSys, "craft_furnace", List.of(), true, List.of(in(cobbleId, 8)), List.of(), List.of(out(furnaceId, 1)), 0L);
        addRecipe(b, smeltingSys, "smelt_stone", List.of(furnaceMachine), false, List.of(in(cobbleId, 1)), List.of(), List.of(out(stoneId, 1)), 200L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .build();

        // Player has ONLY 10 cobble in stock (8 needed for furnace + 5 needed for stone = 13 total -> must consume 10 stock + acquire 3 base!).
        PlanningInventoryView inv = PlanningInventoryView.builder().add(cobble, 10L).build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, inv);
        PlanningQuery query = PlanningQuery.nonInteractive(stone, 5L);

        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, query);
        assertTrue(out instanceof Solved, "Expected Solved, got " + out);
        Solved solved = (Solved) out;
        assertEquals(1, solved.plan().provisionedChannels().size());
        assertEquals(10L, solved.plan().totalStockConsumed().getOrDefault(cobble, 0L));
        assertEquals(3L, solved.plan().totalBaseAcquisitions().getOrDefault(cobble, 0L));
        verifyExecutionGraphConservation(solved.plan(), world, inv, query.targets());
    }

    @Test
    void physicalMachineItemIsDeduplicatedAcrossCapabilitiesAndUncraftableMachinesAreRejected() {
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey rawOre = item("testmod", "raw_ore");
        ComponentStackKey dust = item("testmod", "ore_dust");
        ComponentStackKey bar = item("testmod", "refined_bar");
        ComponentStackKey multiMachineItem = item("testmod", "universal_processor");
        ComponentStackKey ghostMachineItem = item("testmod", "uncraftable_multiblock");
        ComponentStackKey ghostOutput = item("testmod", "ghost_product");
        MachineEntry multiMachine = machine("testmod", "universal_processor");
        MachineEntry ghostMachine = machine("testmod", "uncraftable_multiblock");
        Namespace capASys = Namespace.of("testmod", "grind_mode");
        Namespace capBSys = Namespace.of("testmod", "refine_mode");
        Namespace ghostSys = Namespace.of("testmod", "ghost_mode");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(12L);
        int cobbleId = b.internResource(cobble);
        int rawId = b.internResource(rawOre);
        int dustId = b.internResource(dust);
        int barId = b.internResource(bar);
        int multiId = b.internResource(multiMachineItem);
        b.internResource(ghostMachineItem);
        int ghostOutId = b.internResource(ghostOutput);

        // One physical machine (universal_processor) serves TWO distinct capabilities (grind_mode & refine_mode).
        addRecipe(b, craftingSys, "craft_processor", List.of(), true, List.of(in(cobbleId, 6)), List.of(), List.of(out(multiId, 1)), 0L);
        addRecipe(b, capASys, "grind_ore", List.of(multiMachine), false, List.of(in(rawId, 1)), List.of(), List.of(out(dustId, 1)), 100L);
        addRecipe(b, capBSys, "refine_dust", List.of(multiMachine), false, List.of(in(dustId, 1)), List.of(), List.of(out(barId, 1)), 100L);
        // Ghost multiblock has NO crafting recipe -> must NOT be acquired as an implicit base leaf!
        addRecipe(b, ghostSys, "ghost_craft", List.of(ghostMachine), false, List.of(in(rawId, 1)), List.of(), List.of(out(ghostOutId, 1)), 100L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .promoteBaseSource(rawOre)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

        // 1. Multi-capability machine built ONLY ONCE (6 cobble total, not 12!), unlocking both capabilities!
        PlanningQuery barQuery = PlanningQuery.nonInteractive(bar, 2L);
        PlanOutcome barOut = CirrusPlanningEngine.instance().plan(world, barQuery);
        assertTrue(barOut instanceof Solved, "Expected Solved for dual-capability machine, got " + barOut);
        Solved barSolved = (Solved) barOut;
        assertEquals(1, barSolved.plan().provisionedChannels().size(), "Same physical machine must be built only ONCE");
        assertEquals(1L, barSolved.plan().provisionedChannels().get(0).quantityToBuild());
        assertEquals(1, barSolved.plan().provisionedChannels().get(0).additionalUnlockedChannels().size());
        assertEquals(6L, barSolved.plan().totalBaseAcquisitions().getOrDefault(cobble, 0L));
        verifyExecutionGraphConservation(barSolved.plan(), world, PlanningInventoryView.empty, barQuery.targets());

        // 2. Uncraftable in-world multiblock:
        //    - Undeclared without WorldKnowledgeSnapshot: NEVER silently guessed!
        //      Non-interactive rejects cleanly as Infeasible; interactive pauses with a targeted
        //      unreachableFacilityBlocker DecisionFork whose writeback unlocks and solves!
        PlanOutcome ghostUndeclaredNonInt = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(ghostOutput, 1L));
        assertTrue(ghostUndeclaredNonInt instanceof Infeasible, "Undeclared uncraftable multiblock must not be silently guessed");
        assertFalse(((Infeasible) ghostUndeclaredNonInt).missingUnbuildableChannels().isEmpty());

        PlanOutcome ghostInteractive = CirrusPlanningEngine.instance().plan(world, PlanningQuery.of(ghostOutput, 1L));
        assertTrue(ghostInteractive instanceof NeedsDecision, "Interactive mode must surface facility blocker decision, got " + ghostInteractive);
        NeedsDecision ghostNeeds = (NeedsDecision) ghostInteractive;
        assertEquals(PauseReason.unreachableSourceBlocker, ghostNeeds.reason());
        assertEquals(ForkKind.unreachableFacilityBlocker, ghostNeeds.primaryFork().kind());
        assertEquals(ghostMachineItem, ghostNeeds.primaryFork().forkResource());
        WorldPlanningProfile confirmedFacilityProfile = ghostNeeds.primaryFork().options().get(0).primaryWriteback().applyTo(profile);
        ResolvedWorldView confirmedFacilityWorld = ResolvedWorldView.resolve(purified, confirmedFacilityProfile, PlanningInventoryView.empty);
        PlanOutcome ghostAfterConfirm = CirrusPlanningEngine.instance().plan(confirmedFacilityWorld, PlanningQuery.nonInteractive(ghostOutput, 1L));
        assertTrue(ghostAfterConfirm instanceof Solved, "Confirming facility ownership must unlock ghostOutput, got " + ghostAfterConfirm);

        //    - Explicitly registered in WorldKnowledgeSnapshot as inWorldFacility: resolves cleanly as
        //      worldConstructible=true and NEVER fakes acquiring the multiblock item as a mined base material!
        WorldKnowledgeSnapshot facilityKnowledge = WorldKnowledgeSnapshot.builder()
                .inWorldFacility(ghostMachineItem)
                .build();
        ResolvedWorldView declaredWorld = ResolvedWorldView.resolve(
            purified, profile, PlanningInventoryView.empty, profile.strategy(), facilityKnowledge
        );
        PlanOutcome ghostDeclaredOut = CirrusPlanningEngine.instance().plan(declaredWorld, PlanningQuery.nonInteractive(ghostOutput, 1L));
        assertTrue(ghostDeclaredOut instanceof Solved, "Explicitly declared in-world facility must solve, got " + ghostDeclaredOut);
        Solved ghostSolved = (Solved) ghostDeclaredOut;
        assertEquals(1, ghostSolved.plan().provisionedChannels().size());
        assertTrue(ghostSolved.plan().provisionedChannels().get(0).worldConstructible());
        assertFalse(
            ghostSolved.plan().totalBaseAcquisitions().containsKey(ghostMachineItem),
            "World-constructible multiblock must NEVER be faked as a mined base material"
        );

        //    - With allowInWorldMultiblockFallbacks=false: strictly rejected even when declared in WorldKnowledgeSnapshot!
        StrategyConfig strictStrategy = StrategyConfig.builder().allowInWorldMultiblockFallbacks(false).build();
        ResolvedWorldView strictWorld = ResolvedWorldView.resolve(
            purified, profile, PlanningInventoryView.empty, strictStrategy, facilityKnowledge
        );
        PlanOutcome ghostStrictOut = CirrusPlanningEngine.instance().plan(strictWorld, PlanningQuery.nonInteractive(ghostOutput, 1L));
        assertTrue(ghostStrictOut instanceof Infeasible, "Strict mode must reject uncraftable multiblock");
        assertFalse(((Infeasible) ghostStrictOut).missingUnbuildableChannels().isEmpty());
    }

    @Test
    void selfCloningWorldLootCatalystAndParetoDominatedForkAndFractionalOverhangGuardWorkCleanly() {
        ComponentStackKey silicon = item("ae2", "silicon");
        ComponentStackKey press = item("ae2", "silicon_press");
        ComponentStackKey printed = item("ae2", "printed_silicon");
        ComponentStackKey ironBlock = item("minecraft", "iron_block");
        ComponentStackKey inscriberItem = item("ae2", "inscriber");
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey poppy = item("minecraft", "poppy");
        ComponentStackKey rawLeadBlock = item("mekanism", "block_raw_lead");
        ComponentStackKey leadIngot = item("mekanism", "ingot_lead");
        ComponentStackKey leadNugget = item("mekanism", "nugget_lead");
        ComponentStackKey redDye = item("minecraft", "red_dye");
        ComponentStackKey chiselItem = item("rechiseled", "chisel");
        ComponentStackKey stone = item("minecraft", "stone");
        ComponentStackKey smoothStone = item("minecraft", "smooth_stone");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        ComponentStackKey blastFurnace = item("minecraft", "blast_furnace");

        MachineEntry inscriberMachine = machine("ae2", "inscriber");
        MachineEntry chiselMachine = machine("rechiseled", "chisel");
        Namespace inscriberSys = Namespace.of("ae2", "inscriber");
        Namespace chiselSys = Namespace.of("rechiseled", "chiseling");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(13L);
        int siliconId = b.internResource(silicon);
        int pressId = b.internResource(press);
        int printedId = b.internResource(printed);
        int ironBlockId = b.internResource(ironBlock);
        int inscriberId = b.internResource(inscriberItem);
        int cobbleId = b.internResource(cobble);
        int poppyId = b.internResource(poppy);
        int rawLeadBlockId = b.internResource(rawLeadBlock);
        int leadIngotId = b.internResource(leadIngot);
        int leadNuggetId = b.internResource(leadNugget);
        int redDyeId = b.internResource(redDye);
        int chiselId = b.internResource(chiselItem);
        int stoneId = b.internResource(stone);
        int smoothStoneId = b.internResource(smoothStone);
        int furnaceId = b.internResource(furnaceItem);
        int blastId = b.internResource(blastFurnace);

        // 1. Self-cloning AE2 press catalyst: ONLY produced by cloning itself with iron_block!
        addRecipe(b, craftingSys, "craft_inscriber", List.of(), true, List.of(in(cobbleId, 5)), List.of(), List.of(out(inscriberId, 1)), 0L);
        addRecipe(
            b, inscriberSys, "clone_press", List.of(inscriberMachine), false,
            List.of(in(ironBlockId, 1)), List.of(RawRecipeGraph.catalystInput(b, press, 1L)), List.of(out(pressId, 1)), 40L
        );
        addRecipe(
            b, inscriberSys, "print_silicon", List.of(inscriberMachine), false,
            List.of(in(siliconId, 1)), List.of(RawRecipeGraph.catalystInput(b, press, 1L)), List.of(out(printedId, 1)), 40L
        );

        // 2. Fractional-batch overhang trap: 1 raw_lead_block -> 9 lead_ingot -> 81 lead_nugget -> 81 red_dye
        //    vs clean 1 poppy -> 1 red_dye. Single red_dye MUST pick poppy!
        addRecipe(b, craftingSys, "raw_lead_to_ingot", List.of(), true, List.of(in(rawLeadBlockId, 1)), List.of(), List.of(out(leadIngotId, 9)), 0L);
        addRecipe(b, craftingSys, "ingot_to_nugget", List.of(), true, List.of(in(leadIngotId, 1)), List.of(), List.of(out(leadNuggetId, 9)), 0L);
        addRecipe(b, craftingSys, "nugget_to_dye", List.of(), true, List.of(in(leadNuggetId, 1)), List.of(), List.of(out(redDyeId, 1)), 0L);
        addRecipe(b, craftingSys, "poppy_to_dye", List.of(), true, List.of(in(poppyId, 1)), List.of(), List.of(out(redDyeId, 1)), 0L);

        // 3. Strictly dominated route (blast_furnace with zero-setup crafting vs building rechiseled:chisel for smooth_stone):
        addRecipe(b, craftingSys, "craft_chisel", List.of(), true, List.of(in(cobbleId, 2)), List.of(), List.of(out(chiselId, 1)), 0L);
        addRecipe(b, craftingSys, "smooth_direct", List.of(), true, List.of(in(stoneId, 1)), List.of(), List.of(out(smoothStoneId, 1)), 0L);
        addRecipe(b, chiselSys, "smooth_chisel", List.of(chiselMachine), false, List.of(in(stoneId, 1)), List.of(), List.of(out(smoothStoneId, 1)), 20L);
        addRecipe(b, craftingSys, "craft_blast", List.of(), true, List.of(in(smoothStoneId, 3), in(furnaceId, 1)), List.of(), List.of(out(blastId, 1)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .promoteBaseSource(silicon)
                .promoteBaseSource(ironBlock)
                .promoteBaseSource(poppy)
                .promoteBaseSource(rawLeadBlock)
                .promoteBaseSource(stone)
                .promoteBaseSource(furnaceItem)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(
            purified, profile, PlanningInventoryView.empty, profile.strategy(), WorldKnowledgeSnapshot.empty
        );

        // Assert 1a: Undeclared self-cloning press is NOT guessed silently; interactive mode surfaces exact blocker decision!
        PlanOutcome printedUndeclaredNonInt = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(printed, 4L));
        assertTrue(printedUndeclaredNonInt instanceof Infeasible, "Undeclared self-cloning press must not be silently guessed");

        PlanOutcome printedInteractive = CirrusPlanningEngine.instance().plan(world, PlanningQuery.of(printed, 4L));
        assertTrue(printedInteractive instanceof NeedsDecision, "Expected NeedsDecision for undeclared press, got " + printedInteractive);
        NeedsDecision pressNeeds = (NeedsDecision) printedInteractive;
        assertEquals(PauseReason.unreachableSourceBlocker, pressNeeds.reason());
        assertEquals(ForkKind.unreachableResourceBlocker, pressNeeds.primaryFork().kind());
        assertEquals(press, pressNeeds.primaryFork().forkResource());
        WorldPlanningProfile pressConfirmedProfile = pressNeeds.primaryFork().options().get(0).primaryWriteback().applyTo(profile);
        ResolvedWorldView pressConfirmedWorld = ResolvedWorldView.resolve(
            purified, pressConfirmedProfile, PlanningInventoryView.empty, profile.strategy(), WorldKnowledgeSnapshot.empty
        );
        PlanOutcome printedAfterConfirm = CirrusPlanningEngine.instance().plan(pressConfirmedWorld, PlanningQuery.nonInteractive(printed, 4L));
        assertTrue(printedAfterConfirm instanceof Solved, "Confirming press as world-obtainable must solve printed_silicon, got " + printedAfterConfirm);
        Solved printedConfirmedSolved = (Solved) printedAfterConfirm;
        assertEquals(1L, printedConfirmedSolved.plan().totalBaseAcquisitions().getOrDefault(press, 0L));
        verifyExecutionGraphConservation(printedConfirmedSolved.plan(), pressConfirmedWorld, PlanningInventoryView.empty, Map.of(printed, 4L));

        // Assert 1b: Explicitly declared worldLoot press in WorldKnowledgeSnapshot solves directly!
        WorldKnowledgeSnapshot pressKnowledge = WorldKnowledgeSnapshot.builder()
                .worldLoot(press, true)
                .build();
        ResolvedWorldView knowledgeWorld = ResolvedWorldView.resolve(
            purified, profile, PlanningInventoryView.empty, profile.strategy(), pressKnowledge
        );
        PlanOutcome printedOut = CirrusPlanningEngine.instance().plan(knowledgeWorld, PlanningQuery.nonInteractive(printed, 4L));
        assertTrue(printedOut instanceof Solved, "Explicitly registered worldLoot press must unlock printed_silicon, got " + printedOut);
        Solved printedSolved = (Solved) printedOut;
        assertEquals(1L, printedSolved.plan().totalBaseAcquisitions().getOrDefault(press, 0L));
        verifyExecutionGraphConservation(printedSolved.plan(), knowledgeWorld, PlanningInventoryView.empty, Map.of(printed, 4L));

        // Assert 2: Fractional-batch overhang guard chooses 1 poppy -> 1 red_dye over 1/81 raw_lead_block chain!
        PlanOutcome dyeOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(redDye, 1L));
        assertTrue(dyeOut instanceof Solved);
        Solved dyeSolved = (Solved) dyeOut;
        assertEquals(
            1L, dyeSolved.plan().totalBaseAcquisitions().getOrDefault(poppy, 0L),
            "Single red_dye must choose 1 poppy over 1/81 raw_lead_block fractional trap"
        );
        assertEquals(0L, dyeSolved.plan().totalBaseAcquisitions().getOrDefault(rawLeadBlock, 0L));

        // Assert 3: Strictly dominated chisel route must NOT trigger an interactive NeedsDecision pause!
        PlanOutcome blastOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.of(blastFurnace, 1L));
        assertTrue(blastOut instanceof Solved, "Dominated chisel alternative must NOT trigger NeedsDecision pause, got " + blastOut);
    }

    @Test
    void breederLoopCutsRedundantFeedbackEdgeInsteadOfSoleProducer() {
        // Models Mekanism's plutonium breeder loop:
        //   uranium -> fissile_fuel (acyclic primary source)
        //   1 fissile_fuel -> 1 nuclear_waste (SOLE producer of nuclear_waste, high flow!)
        //   5 nuclear_waste -> 1 polonium -> pellet_polonium (target)
        //   5 nuclear_waste -> 1 plutonium -> 100 plutonium -> 1 fragment -> 800 fissile_fuel (+60% breeder loop!)
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");

        ComponentStackKey uranium = item("test", "raw_uranium");
        ComponentStackKey fuel = item("test", "fissile_fuel");
        ComponentStackKey waste = item("test", "nuclear_waste");
        ComponentStackKey polonium = item("test", "polonium");
        ComponentStackKey polPellet = item("test", "pellet_polonium");
        ComponentStackKey plutonium = item("test", "plutonium");
        ComponentStackKey reprocessed = item("test", "reprocessed_fragment");

        int uraniumId = b.internResource(uranium);
        int fuelId = b.internResource(fuel);
        int wasteId = b.internResource(waste);
        int poloniumId = b.internResource(polonium);
        int polPelletId = b.internResource(polPellet);
        int plutoniumId = b.internResource(plutonium);
        int reprocessedId = b.internResource(reprocessed);

        // Acyclic fuel producer
        addRecipe(b, crafting, "uranium_to_fuel", List.of(), true, List.of(in(uraniumId, 1)), List.of(), List.of(out(fuelId, 100)), 0L);
        // Sole waste producer (high flow in breeder loop)
        addRecipe(b, crafting, "fission", List.of(), true, List.of(in(fuelId, 1)), List.of(), List.of(out(wasteId, 1)), 0L);
        // Polonium target chain
        addRecipe(b, crafting, "waste_to_polonium", List.of(), true, List.of(in(wasteId, 5)), List.of(), List.of(out(poloniumId, 1)), 0L);
        addRecipe(b, crafting, "polonium_pellet", List.of(), true, List.of(in(poloniumId, 100)), List.of(), List.of(out(polPelletId, 1)), 0L);
        // Net-positive breeder feedback loop back into fuel (500 waste -> 100 plutonium -> 1 fragment -> 800 fuel!)
        addRecipe(b, crafting, "waste_to_plutonium", List.of(), true, List.of(in(wasteId, 5)), List.of(), List.of(out(plutoniumId, 1)), 0L);
        addRecipe(b, crafting, "plutonium_reprocess", List.of(), true, List.of(in(plutoniumId, 100)), List.of(), List.of(out(reprocessedId, 1)), 0L);
        addRecipe(b, crafting, "reprocess_to_fuel", List.of(), true, List.of(in(reprocessedId, 1)), List.of(), List.of(out(fuelId, 800)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(uranium)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(polPellet, 1L));
        assertTrue(out instanceof Solved, "Breeder cycle cutter must cut redundant feedback edge instead of sole fission producer, got " + out);
        Solved solved = (Solved) out;
        assertEquals(5L, solved.plan().totalBaseAcquisitions().getOrDefault(uranium, 0L));
        verifyExecutionGraphConservation(solved.plan(), world, PlanningInventoryView.empty, Map.of(polPellet, 1L));
    }

    @Test
    void minimalSourceSccsSurfaceExactHumanDecisionsAcrossCyclesAndInterlocks() {
        Namespace crafting = Namespace.ofMc("crafting");
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey essence = item("test", "arcane_essence");

        // Case A: 2-hop reset cycle (blank_rune <-> elemental runes -> lightning_upgrade_orb).
        ComponentStackKey shriving = item("test", "shriving_stone");
        ComponentStackKey blankRune = item("test", "blank_rune");
        ComponentStackKey fireRune = item("test", "fire_rune");
        ComponentStackKey lightningRune = item("test", "lightning_rune");
        ComponentStackKey arcaneRune = item("test", "arcane_rune");
        ComponentStackKey upgradeOrb = item("test", "lightning_upgrade_orb");

        RawRecipeGraph.Builder b1 = RawRecipeGraph.builder(1L);
        int cobbleId = b1.internResource(cobble);
        int essenceId = b1.internResource(essence);
        int shrivingId = b1.internResource(shriving);
        int blankId = b1.internResource(blankRune);
        int fireId = b1.internResource(fireRune);
        int lightId = b1.internResource(lightningRune);
        int arcaneId = b1.internResource(arcaneRune);
        int orbId = b1.internResource(upgradeOrb);

        addRecipe(b1, crafting, "shriving", List.of(), true, List.of(in(cobbleId, 1)), List.of(), List.of(out(shrivingId, 1)), 0L);
        addRecipe(b1, crafting, "fire_rune", List.of(), true, List.of(in(blankId, 1), in(essenceId, 4)), List.of(), List.of(out(fireId, 1)), 0L);
        addRecipe(b1, crafting, "lightning_rune", List.of(), true, List.of(in(blankId, 1), in(essenceId, 4)), List.of(), List.of(out(lightId, 1)), 0L);
        addRecipe(b1, crafting, "arcane_rune", List.of(), true, List.of(in(blankId, 1), in(essenceId, 4)), List.of(), List.of(out(arcaneId, 1)), 0L);
        addRecipe(
            b1, crafting, "uninscribe_rune", List.of(), true,
            List.of(in(shrivingId, 1), RawRecipeGraph.poolInput(b1, Optional.empty(), List.of(fireRune, lightningRune, arcaneRune), 1L)),
            List.of(),
            List.of(out(blankId, 1)),
            0L
        );
        addRecipe(b1, crafting, "upgrade_orb", List.of(), true, List.of(in(lightId, 1), in(cobbleId, 2)), List.of(), List.of(out(orbId, 1)), 0L);

        PurifiedRecipeGraph p1 = RecipeGraphPurifier.defaults().run(b1.build());
        WorldPlanningProfile prof1 = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .promoteBaseSource(essence)
                .build();
        ResolvedWorldView w1 = ResolvedWorldView.resolve(p1, prof1, PlanningInventoryView.empty, prof1.strategy(), WorldKnowledgeSnapshot.empty);

        // No silent heuristic fallback: blank_rune stays unreachable until user confirms!
        assertEquals(ResolvedWorldView.ResourceCategory.unreachable, w1.resourceStatus(p1.resourceIdOf(blankRune)).category());
        PlanOutcome out1 = CirrusPlanningEngine.instance().plan(w1, PlanningQuery.of(upgradeOrb, 1L));
        assertTrue(out1 instanceof NeedsDecision, "2-hop reset cycle must pause with minimal source SCC decision, got " + out1);
        NeedsDecision nd1 = (NeedsDecision) out1;
        assertEquals(PauseReason.unreachableSourceBlocker, nd1.reason());
        assertEquals(ForkKind.unreachableResourceBlocker, nd1.primaryFork().kind());
        assertEquals(blankRune, nd1.primaryFork().forkResource(), "Highest-fanout hub blank_rune must be chosen as SCC representative");
        assertTrue(nd1.primaryFork().options().get(0).primaryWriteback() instanceof DecisionWriteback.PromoteBaseSource);
        assertTrue(nd1.primaryFork().options().get(1).primaryWriteback() instanceof DecisionWriteback.DismissBlocker);

        WorldPlanningProfile prof1Confirmed = nd1.primaryFork().options().get(0).primaryWriteback().applyTo(prof1);
        ResolvedWorldView w1Confirmed = ResolvedWorldView.resolve(p1, prof1Confirmed, PlanningInventoryView.empty, prof1.strategy(), WorldKnowledgeSnapshot.empty);
        PlanOutcome solved1 = CirrusPlanningEngine.instance().plan(w1Confirmed, PlanningQuery.nonInteractive(upgradeOrb, 1L));
        assertTrue(solved1 instanceof Solved, "Promoting minimal source SCC blank_rune must solve upgrade_orb, got " + solved1);
        assertEquals(1L, ((Solved) solved1).plan().totalBaseAcquisitions().getOrDefault(blankRune, 0L));
        verifyExecutionGraphConservation(((Solved) solved1).plan(), w1Confirmed, PlanningInventoryView.empty, Map.of(upgradeOrb, 1L));

        // Case B: 5-hop closed unreachable cycle (c0 -> c1 -> c2 -> c3 -> c4 -> c0; c3 -> target).
        RawRecipeGraph.Builder b2 = RawRecipeGraph.builder(2L);
        ComponentStackKey[] ring = new ComponentStackKey[5];
        int[] ringIds = new int[5];
        for (int i = 0; i < 5; i++) {
            ring[i] = item("test", "ring_" + i);
            ringIds[i] = b2.internResource(ring[i]);
        }
        ComponentStackKey ringTarget = item("test", "ring_product");
        int ringTargetId = b2.internResource(ringTarget);
        for (int i = 0; i < 5; i++) {
            addRecipe(b2, crafting, "ring_step_" + i, List.of(), true, List.of(in(ringIds[i], 1)), List.of(), List.of(out(ringIds[(i + 1) % 5], 1)), 0L);
        }
        addRecipe(b2, crafting, "ring_out", List.of(), true, List.of(in(ringIds[3], 1)), List.of(), List.of(out(ringTargetId, 1)), 0L);

        PurifiedRecipeGraph p2 = RecipeGraphPurifier.defaults().run(b2.build());
        WorldPlanningProfile prof2 = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId).build();
        ResolvedWorldView w2 = ResolvedWorldView.resolve(p2, prof2, PlanningInventoryView.empty, prof2.strategy(), WorldKnowledgeSnapshot.empty);

        PlanOutcome out2 = CirrusPlanningEngine.instance().plan(w2, PlanningQuery.of(ringTarget, 1L));
        assertTrue(out2 instanceof NeedsDecision, "5-hop unreachable cycle must produce minimal source SCC decision, got " + out2);
        NeedsDecision nd2 = (NeedsDecision) out2;
        assertEquals(PauseReason.unreachableSourceBlocker, nd2.reason());
        assertEquals(ForkKind.unreachableResourceBlocker, nd2.primaryFork().kind());
        WorldPlanningProfile prof2Confirmed = nd2.primaryFork().options().get(0).primaryWriteback().applyTo(prof2);
        ResolvedWorldView w2Confirmed = ResolvedWorldView.resolve(p2, prof2Confirmed, PlanningInventoryView.empty, prof2.strategy(), WorldKnowledgeSnapshot.empty);
        PlanOutcome solved2 = CirrusPlanningEngine.instance().plan(w2Confirmed, PlanningQuery.nonInteractive(ringTarget, 1L));
        assertTrue(solved2 instanceof Solved, "Confirming 5-hop SCC representative must unlock target, got " + solved2);
        verifyExecutionGraphConservation(((Solved) solved2).plan(), w2Confirmed, PlanningInventoryView.empty, Map.of(ringTarget, 1L));

        // Case C: Mutual channel interlock (Machine A crafts Machine B, Machine B crafts Machine A, Machine A crafts target).
        RawRecipeGraph.Builder b3 = RawRecipeGraph.builder(3L);
        ComponentStackKey machAItem = item("test", "interlock_mach_a");
        ComponentStackKey machBItem = item("test", "interlock_mach_b");
        ComponentStackKey interlockOut = item("test", "interlock_product");
        MachineEntry machA = machine("test", "interlock_mach_a");
        MachineEntry machB = machine("test", "interlock_mach_b");
        Namespace sysA = Namespace.of("test", "interlock_sys_a");
        Namespace sysB = Namespace.of("test", "interlock_sys_b");
        int cobble3 = b3.internResource(cobble);
        int machAId = b3.internResource(machAItem);
        int machBId = b3.internResource(machBItem);
        int interlockOutId = b3.internResource(interlockOut);

        addRecipe(b3, sysA, "a_makes_b", List.of(machA), false, List.of(in(cobble3, 2)), List.of(), List.of(out(machBId, 1)), 40L);
        addRecipe(b3, sysB, "b_makes_a", List.of(machB), false, List.of(in(cobble3, 2)), List.of(), List.of(out(machAId, 1)), 40L);
        addRecipe(b3, sysA, "a_makes_out", List.of(machA), false, List.of(in(cobble3, 1)), List.of(), List.of(out(interlockOutId, 1)), 40L);

        PurifiedRecipeGraph p3 = RecipeGraphPurifier.defaults().run(b3.build());
        WorldPlanningProfile prof3 = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .build();
        ResolvedWorldView w3 = ResolvedWorldView.resolve(p3, prof3, PlanningInventoryView.empty, prof3.strategy(), WorldKnowledgeSnapshot.empty);

        PlanOutcome out3 = CirrusPlanningEngine.instance().plan(w3, PlanningQuery.of(interlockOut, 1L));
        assertTrue(out3 instanceof NeedsDecision, "Mutual channel interlock must surface facility blocker decision, got " + out3);
        NeedsDecision nd3 = (NeedsDecision) out3;
        assertEquals(PauseReason.unreachableSourceBlocker, nd3.reason());
        assertEquals(ForkKind.unreachableFacilityBlocker, nd3.primaryFork().kind());
        assertTrue(nd3.primaryFork().options().get(0).primaryWriteback() instanceof DecisionWriteback.DeclareChannelsOwned);

        WorldPlanningProfile prof3Confirmed = nd3.primaryFork().options().get(0).primaryWriteback().applyTo(prof3);
        ResolvedWorldView w3Confirmed = ResolvedWorldView.resolve(p3, prof3Confirmed, PlanningInventoryView.empty, prof3.strategy(), WorldKnowledgeSnapshot.empty);
        PlanOutcome solved3 = CirrusPlanningEngine.instance().plan(w3Confirmed, PlanningQuery.nonInteractive(interlockOut, 1L));
        assertTrue(solved3 instanceof Solved, "Declaring interlock facility owned must solve interlockOut, got " + solved3);
        verifyExecutionGraphConservation(((Solved) solved3).plan(), w3Confirmed, PlanningInventoryView.empty, Map.of(interlockOut, 1L));
    }

    @Test
    void mandatoryWorkingCapitalCycleInjectsBootstrapSeedInsteadOfMisCuttingToInfeasible() {
        // Models Create Aero's mechanical_botany compost breeder cycle:
        //   10 cobble -> 1 wart_block (acyclic external seed producer)
        //   1 wart_block -> 1 compost
        //   1 compost -> 100 molten_compost
        //   100 molten_compost -> 1 target_stem + 7 wart_block (net-positive working-capital cycle;
        //     cutting ANY edge destroys reachability of target_stem!)
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey wartBlock = item("test", "wart_block");
        ComponentStackKey compost = item("test", "compost");
        ComponentStackKey moltenCompost = item("test", "molten_compost");
        ComponentStackKey targetStem = item("test", "target_stem");

        int cobbleId = b.internResource(cobble);
        int wartId = b.internResource(wartBlock);
        int compostId = b.internResource(compost);
        int moltenId = b.internResource(moltenCompost);
        int targetId = b.internResource(targetStem);

        addRecipe(b, crafting, "cobble_to_wart", List.of(), true, List.of(in(cobbleId, 10)), List.of(), List.of(out(wartId, 1)), 0L);
        addRecipe(b, crafting, "wart_to_compost", List.of(), true, List.of(in(wartId, 1)), List.of(), List.of(out(compostId, 1)), 0L);
        addRecipe(b, crafting, "compost_to_molten", List.of(), true, List.of(in(compostId, 1)), List.of(), List.of(out(moltenId, 100)), 0L);
        addRecipe(b, crafting, "grow_stem", List.of(), true, List.of(in(moltenId, 100)), List.of(), List.of(out(targetId, 1), out(wartId, 7)), 0L);

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        WorldPlanningProfile profile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(cobble)
                .build();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

        PlanOutcome out = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(targetStem, 2L));
        assertTrue(out instanceof Solved, "Mandatory working-capital cycle must inject bootstrap seed instead of lpInfeasible, got " + out);
        Solved solved = (Solved) out;
        assertTrue(
            solved.plan().totalBaseAcquisitions().getOrDefault(cobble, 0L) >= 10L,
            "Working-capital cycle must acquire real bootstrap cobble seed instead of zero-input creation"
        );
        verifyExecutionGraphConservation(solved.plan(), world, PlanningInventoryView.empty, Map.of(targetStem, 2L));
    }
}
