package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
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
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.runtime.UniverseCompiledGraphView;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel.CycleArchetype;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end structural regression tests for working-capital cycle solving, exact Petri-Net seed
 * bootstrapping, native {@link CycleLoopStep} folding, and perpetual-motion / dead-cycle rejection
 * mirroring every cycle scenario in {@code LpKernelShowcase}.
 */
class WorkingCapitalCyclePlanningTest {

    private static final Namespace sysSynth = OfflineContentTypes.parseNamespace("cirrus_testmod:lp_synthesizer");
    private static final Namespace sysReactor = OfflineContentTypes.parseNamespace("cirrus_testmod:lp_reactor");

    private record Amt(ComponentStackKey key, long count) {}

    private static ComponentStackKey item(String name) {
        return OfflineContentTypes.item(ResourceLocation.parse("cirrus_testmod:" + name));
    }

    private static Amt amt(ComponentStackKey key, long count) {
        return new Amt(key, count);
    }

    private static void addHand(
        RecipeUniverse.Builder ub,
        String id,
        List<Amt> inputs,
        List<Amt> outputs
    ) {
        List<ConsumedInputSlot> inSlots = new ArrayList<>(inputs.size());
        for (Amt a : inputs) {
            int rid = ub.internResource(a.key());
            inSlots.add(new ConsumedInputSlot(ub.internSingletonPool(rid), a.count(), SlotMatchMode.identity, Optional.empty()));
        }
        List<ProducedOutputSlot> outSlots = new ArrayList<>(outputs.size());
        for (Amt a : outputs) {
            outSlots.add(new ProducedOutputSlot(ub.internResource(a.key()), a.count(), 1.0f));
        }
        ub.addRecipe(
            sysSynth,
            Optional.of(ResourceLocation.parse("cirrus_testmod:" + id)),
            new MachineCapabilityId(sysSynth),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            inSlots,
            List.of(),
            List.of(),
            outSlots,
            0L,
            0L
        );
    }

    private static void addReactor(
        RecipeUniverse.Builder ub,
        ComponentStackKey reactor,
        String id,
        List<Amt> inputs,
        List<Amt> outputs
    ) {
        List<ConsumedInputSlot> inSlots = new ArrayList<>(inputs.size());
        for (Amt a : inputs) {
            int rid = ub.internResource(a.key());
            inSlots.add(new ConsumedInputSlot(ub.internSingletonPool(rid), a.count(), SlotMatchMode.identity, Optional.empty()));
        }
        List<ProducedOutputSlot> outSlots = new ArrayList<>(outputs.size());
        for (Amt a : outputs) {
            outSlots.add(new ProducedOutputSlot(ub.internResource(a.key()), a.count(), 1.0f));
        }
        ub.addRecipe(
            sysReactor,
            Optional.of(ResourceLocation.parse("cirrus_testmod:" + id)),
            new MachineCapabilityId(sysReactor),
            List.of(MachineEntry.fromKey(reactor)),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            inSlots,
            List.of(),
            List.of(),
            outSlots,
            40L,
            0L
        );
    }

    private static PlanningResult plan(
        AnalyzedProductionModel model,
        ComponentStackKey target,
        long amount,
        InventorySnapshot inventory
    ) {
        ProductionPlanningService service = new ProductionPlanningService(model, new ProductionBeliefStore());
        PlanningContext ctx = new PlanningContext(
            inventory,
            FacilitySnapshot.empty,
            (res, amt, prog) -> Optional.empty(),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        return service.planOnce(
            new PlanningRequest(
                List.of(new TargetDemand(target, amount)),
                ctx,
                PlanningProfile.defaultBalanced(),
                new PlanningBudget(Duration.ofSeconds(2), Duration.ofSeconds(5), 500, 1500, 3, 5, true, true)
            )
        );
    }

    private static void assertAllStepsConnectedToStep(ProductionPlan plan, String rootStepId) {
        Map<String, PlanStep> byId = new HashMap<>();
        for (PlanStep s : plan.steps()) {
            byId.put(s.stepId(), s);
        }
        assertNotNull(byId.get(rootStepId));
        Set<String> visited = new HashSet<>();
        ArrayDeque<String> q = new ArrayDeque<>();
        visited.add(rootStepId);
        q.add(rootStepId);
        while (!q.isEmpty()) {
            PlanStep cur = byId.get(q.poll());
            assertNotNull(cur);
            for (String dep : cur.dependsOnStepIds()) {
                assertTrue(byId.containsKey(dep), "Missing dependency step: " + dep);
                if (visited.add(dep)) {
                    q.add(dep);
                }
            }
        }
        assertEquals(plan.steps().size(), visited.size(), "Zero floating nodes allowed in cycle DAG");
    }

    @Test
    void selfAmplifyingLoopBootstrapsSeedAndEmitsCycleLoopStep() {
        ComponentStackKey rawShard = item("lp_raw_shard");
        ComponentStackKey ampDust = item("lp_amp_dust");
        ComponentStackKey gem = item("lp_self_amp_gem");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawShard, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(ampDust, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addHand(ub, "self_amp_bootstrap", List.of(amt(rawShard, 16)), List.of(amt(gem, 1)));
        addHand(ub, "self_amp_duplicate", List.of(amt(gem, 1), amt(ampDust, 2)), List.of(amt(gem, 2)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        UniverseCompiledGraphView graphView = UniverseCompiledGraphView.of(model);

        // 1. Qty = 1, stock = 0: only bootstrap runs (zero unnecessary CycleLoopStep).
        PlanningResult res1 = plan(model, gem, 1L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, res1.status());
        ProductionPlan plan1 = res1.paretoPlans().getFirst();
        assertTrue(plan1.certificate().valid());
        assertFalse(plan1.steps().isEmpty());
        assertTrue(plan1.steps().stream().noneMatch(CycleLoopStep.class::isInstance));

        // 2. Qty = 8, stock = 0: 1x bootstrap (16 raw_shard) + CycleLoopStep (7 iters, 14 amp_dust).
        PlanningResult res8 = plan(model, gem, 8L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, res8.status());
        ProductionPlan plan8 = res8.paretoPlans().getFirst();
        assertTrue(plan8.certificate().valid());
        List<CycleLoopStep> loops8 = plan8.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .toList();
        assertEquals(1, loops8.size(), "Must fold self_amp_duplicate into a native CycleLoopStep");
        CycleLoopStep loop8 = loops8.getFirst();
        assertEquals(7L, loop8.iterations());
        assertEquals(1L, loop8.workingSeedAmounts().get(gem));
        assertEquals(1L, loop8.netDeltaPerIteration().get(gem));
        assertEquals(-2L, loop8.netDeltaPerIteration().get(ampDust));
        assertEquals(1, loop8.singleIterationTemplate().size());
        assertEquals(16L, plan8.preparation().toAcquireFromWorld().entries().get(rawShard));
        assertEquals(14L, plan8.preparation().toAcquireFromWorld().entries().get(ampDust));
        assertAllStepsConnectedToStep(plan8, loop8.stepId());

        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(loop8, graphView);
        assertEquals(CycleArchetype.selfAmplifying, analysis.archetype());
        assertEquals(1, analysis.returnArcs().size());
        assertTrue(analysis.returnArcs().getFirst().isSelfLoop());

        // 3. Qty = 8, stock = 1 gem: skips bootstrap completely and runs 7x CycleLoopStep directly!
        InventorySnapshot stocked = new InventorySnapshot(new StockLedger(Map.of(gem, 1L)), StockLedger.empty);
        PlanningResult resStock = plan(model, gem, 8L, stocked);
        assertEquals(PlanningStatus.feasible, resStock.status());
        ProductionPlan planStock = resStock.paretoPlans().getFirst();
        assertTrue(planStock.certificate().valid());
        List<CycleLoopStep> loopsStock = planStock.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .toList();
        assertEquals(1, loopsStock.size());
        assertEquals(7L, loopsStock.getFirst().iterations());
        assertEquals(0L, planStock.preparation().toAcquireFromWorld().entries().getOrDefault(rawShard, 0L));
        assertEquals(14L, planStock.preparation().toAcquireFromWorld().entries().get(ampDust));
        assertFalse(planStock.steps().isEmpty());
        assertTrue(
            planStock.steps().stream().noneMatch(CraftStep.class::isInstance),
            "Owned seed must skip external bootstrap craft step"
        );
    }

    @Test
    void fiveStepRegenerativeCatalystLoopDiscoveredViaPricingAndFoldedToCycleLoopStep() {
        ComponentStackKey rawShard = item("lp_raw_shard");
        ComponentStackKey rawOre = item("lp_raw_ore");
        ComponentStackKey fluxPowder = item("lp_flux_powder");
        ComponentStackKey c0 = item("lp_cat_stage0");
        ComponentStackKey c1 = item("lp_cat_stage1");
        ComponentStackKey c2 = item("lp_cat_stage2");
        ComponentStackKey c3 = item("lp_cat_stage3");
        ComponentStackKey c4 = item("lp_cat_stage4");
        ComponentStackKey alloy = item("lp_refined_alloy");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawShard, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawOre, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(fluxPowder, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addHand(ub, "cat5_seed_bootstrap", List.of(amt(rawShard, 12)), List.of(amt(c0, 1)));
        addHand(ub, "cat5_step0_react", List.of(amt(c0, 1), amt(rawOre, 1)), List.of(amt(c1, 1), amt(alloy, 1)));
        addHand(ub, "cat5_step1_wash", List.of(amt(c1, 1)), List.of(amt(c2, 1)));
        addHand(ub, "cat5_step2_roast", List.of(amt(c2, 1)), List.of(amt(c3, 1)));
        addHand(ub, "cat5_step3_cool", List.of(amt(c3, 1)), List.of(amt(c4, 1)));
        addHand(ub, "cat5_step4_regenerate", List.of(amt(c4, 1), amt(fluxPowder, 1)), List.of(amt(c0, 1)));
        addHand(ub, "cat5_expensive_direct_fallback", List.of(amt(rawOre, 20)), List.of(amt(alloy, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        UniverseCompiledGraphView graphView = UniverseCompiledGraphView.of(model);

        PlanningResult res = plan(model, alloy, 8L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan p = res.paretoPlans().getFirst();
        assertTrue(p.certificate().valid());

        List<CycleLoopStep> loops = p.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .toList();
        assertEquals(1, loops.size(), "5-step catalyst loop must fold into 1 CycleLoopStep");
        CycleLoopStep loop = loops.getFirst();
        assertEquals(8L, loop.iterations());
        assertEquals(5, loop.singleIterationTemplate().size(), "All 5 steps must sit inside the CycleLoopStep template");
        assertEquals(1L, loop.workingSeedAmounts().get(c0));
        assertEquals(1L, loop.netDeltaPerIteration().get(alloy));
        assertEquals(-1L, loop.netDeltaPerIteration().get(rawOre));
        assertEquals(-1L, loop.netDeltaPerIteration().get(fluxPowder));
        assertEquals(12L, p.preparation().toAcquireFromWorld().entries().get(rawShard));
        assertEquals(8L, p.preparation().toAcquireFromWorld().entries().get(rawOre));
        assertEquals(8L, p.preparation().toAcquireFromWorld().entries().get(fluxPowder));
        assertAllStepsConnectedToStep(p, loop.stepId());

        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(loop, graphView);
        assertEquals(CycleArchetype.regenerativeCycle, analysis.archetype());
        assertEquals(1, analysis.returnArcs().size());
        assertEquals(c0, analysis.returnArcs().getFirst().resource());
    }

    @Test
    void coupledThreeAcidChemicalChainBootstrapsAllThreeSeedsAndWiresReactor() {
        ComponentStackKey rawShard = item("lp_raw_shard");
        ComponentStackKey rawOre = item("lp_raw_ore");
        ComponentStackKey platOre = item("lp_plat_ore");
        ComponentStackKey water = item("lp_water_cell");
        ComponentStackKey hydrogen = item("lp_hydrogen_cell");
        ComponentStackKey brine = item("lp_brine_cell");
        ComponentStackKey reactor = item("lp_chemical_reactor");
        ComponentStackKey hcl = item("lp_acid_hcl");
        ComponentStackKey hno3 = item("lp_acid_hno3");
        ComponentStackKey nh4cl = item("lp_salt_nh4cl");
        ComponentStackKey aquaRegia = item("lp_aqua_regia_mix");
        ComponentStackKey sludge = item("lp_plat_sludge");
        ComponentStackKey nitrous = item("lp_nitrous_gas");
        ComponentStackKey spentCl = item("lp_spent_chlorine");
        ComponentStackKey spentNh3 = item("lp_spent_ammonia");
        ComponentStackKey slag = item("lp_slag_byproduct");
        ComponentStackKey platinum = item("lp_platinum_ingot");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawShard, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawOre, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(platOre, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(water, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(hydrogen, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(brine, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addHand(ub, "build_chemical_reactor", List.of(amt(rawOre, 4), amt(rawShard, 2)), List.of(amt(reactor, 1)));
        addHand(ub, "seed_acid_hcl", List.of(amt(rawShard, 8)), List.of(amt(hcl, 1)));
        addHand(ub, "seed_acid_hno3", List.of(amt(rawShard, 8)), List.of(amt(hno3, 1)));
        addHand(ub, "seed_salt_nh4cl", List.of(amt(rawShard, 8)), List.of(amt(nh4cl, 1)));

        addReactor(ub, reactor, "plat_dissolve", List.of(amt(platOre, 1), amt(hcl, 2), amt(hno3, 1)), List.of(amt(aquaRegia, 1)));
        addReactor(ub, reactor, "plat_precipitate", List.of(amt(aquaRegia, 1), amt(nh4cl, 1)), List.of(amt(sludge, 1), amt(nitrous, 1)));
        addReactor(ub, reactor, "plat_calcine", List.of(amt(sludge, 1)), List.of(amt(platinum, 1), amt(spentCl, 1), amt(spentNh3, 1)));
        addReactor(ub, reactor, "regen_hno3", List.of(amt(nitrous, 1), amt(water, 1)), List.of(amt(hno3, 1)));
        addReactor(ub, reactor, "regen_hcl", List.of(amt(spentCl, 1), amt(hydrogen, 1)), List.of(amt(hcl, 2)));
        addReactor(ub, reactor, "regen_nh4cl", List.of(amt(spentNh3, 1), amt(brine, 1)), List.of(amt(nh4cl, 1), amt(slag, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        UniverseCompiledGraphView graphView = UniverseCompiledGraphView.of(model);

        PlanningResult res = plan(model, platinum, 8L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan p = res.paretoPlans().getFirst();
        assertTrue(p.certificate().valid());

        List<CycleLoopStep> loops = p.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .toList();
        assertEquals(1, loops.size(), "Coupled 3-acid platinum line must fold into 1 CycleLoopStep");
        CycleLoopStep loop = loops.getFirst();
        assertEquals(8L, loop.iterations());
        assertEquals(6, loop.singleIterationTemplate().size());
        assertEquals(2L, loop.workingSeedAmounts().get(hcl), "Petri-Net closure must require 2 HCl seed");
        assertEquals(1L, loop.workingSeedAmounts().get(hno3), "Petri-Net closure must require 1 HNO3 seed");
        assertEquals(1L, loop.workingSeedAmounts().get(nh4cl), "Petri-Net closure must require 1 NH4Cl seed");
        assertEquals(1L, loop.netDeltaPerIteration().get(platinum));
        assertEquals(1L, loop.netDeltaPerIteration().get(slag));

        // Chemical reactor ProvisionMachineStep must be connected directly to CycleLoopStep (zero floating!).
        List<ProvisionMachineStep> provs = p.steps().stream()
                .filter(ProvisionMachineStep.class::isInstance)
                .map(ProvisionMachineStep.class::cast)
                .toList();
        assertEquals(1, provs.size());
        assertTrue(loop.dependsOnStepIds().contains(provs.getFirst().stepId()));
        assertAllStepsConnectedToStep(p, loop.stepId());

        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(loop, graphView);
        assertEquals(CycleArchetype.coupledChemical, analysis.archetype());
        assertEquals(3, analysis.returnArcs().size());
    }

    @Test
    void multiCandidateFuelSlotInsideRegenerativeCycleChoosesCheapFuel() {
        ComponentStackKey rawShard = item("lp_raw_shard");
        ComponentStackKey catA = item("lp_tag_cat_a");
        ComponentStackKey catB = item("lp_tag_cat_b");
        ComponentStackKey cheapFuel = item("lp_cheap_fuel");
        ComponentStackKey expensiveFuel = item("lp_expensive_fuel");
        ComponentStackKey product = item("lp_tagged_catalyst_product");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawShard, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(cheapFuel, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        int idCatA = ub.internResource(catA);
        int idCatB = ub.internResource(catB);
        int idCheap = ub.internResource(cheapFuel);
        int idExp = ub.internResource(expensiveFuel);
        int idProd = ub.internResource(product);
        addHand(ub, "tag_cat_seed", List.of(amt(rawShard, 6)), List.of(amt(catA, 1)));
        addHand(ub, "expensive_fuel_craft", List.of(amt(rawShard, 12)), List.of(amt(expensiveFuel, 1)));
        int fuelPool = ub.internPool(Optional.empty(), new int[]{idExp, idCheap});
        ub.addRecipe(
            sysSynth,
            Optional.of(ResourceLocation.parse("cirrus_testmod:tag_cycle_react")),
            new MachineCapabilityId(sysSynth),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(
                new ConsumedInputSlot(ub.internSingletonPool(idCatA), 1L, SlotMatchMode.identity, Optional.empty()),
                new ConsumedInputSlot(fuelPool, 1L, SlotMatchMode.identity, Optional.empty())
            ),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(idCatB, 1L, 1.0f), new ProducedOutputSlot(idProd, 1L, 1.0f)),
            0L,
            0L
        );
        addHand(ub, "tag_cycle_regen", List.of(amt(catB, 1)), List.of(amt(catA, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        PlanningResult res = plan(model, product, 8L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan p = res.paretoPlans().getFirst();
        assertTrue(p.certificate().valid());

        List<CycleLoopStep> loops = p.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .toList();
        assertEquals(1, loops.size());
        CycleLoopStep loop = loops.getFirst();
        assertEquals(8L, loop.iterations());
        assertEquals(1L, loop.workingSeedAmounts().get(catA));
        assertEquals(-1L, loop.netDeltaPerIteration().get(cheapFuel));
        assertEquals(1L, loop.netDeltaPerIteration().get(product));
        assertEquals(6L, p.preparation().toAcquireFromWorld().entries().get(rawShard));
        assertEquals(8L, p.preparation().toAcquireFromWorld().entries().get(cheapFuel));
        assertAllStepsConnectedToStep(p, loop.stepId());
    }

    @Test
    void perpetualMotionDupeTrapAndSourcelessDeadCycleRemainStrictlyBlocked() {
        ComponentStackKey rawShard = item("lp_raw_shard");
        ComponentStackKey rawOre = item("lp_raw_ore");
        ComponentStackKey dupeA = item("lp_dupe_a");
        ComponentStackKey dupeB = item("lp_dupe_b");
        ComponentStackKey deadX = item("lp_dead_x");
        ComponentStackKey deadY = item("lp_dead_y");
        ComponentStackKey guardedCrystal = item("lp_guarded_crystal");
        ComponentStackKey impossibleRelic = item("lp_impossible_cycle_relic");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(rawShard, WorldSourceKind.blockDrop, 1.0, false)
                            .worldSource(rawOre, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        addHand(ub, "dupe_trap_split", List.of(amt(dupeA, 1)), List.of(amt(dupeB, 2)));
        addHand(ub, "dupe_trap_return", List.of(amt(dupeB, 1)), List.of(amt(dupeA, 1)));
        addHand(ub, "dupe_trap_exploit", List.of(amt(dupeA, 1)), List.of(amt(guardedCrystal, 1)));
        addHand(ub, "dead_cycle_step1", List.of(amt(deadX, 1)), List.of(amt(deadY, 1), amt(guardedCrystal, 1)));
        addHand(ub, "dead_cycle_relic_step1", List.of(amt(deadX, 1)), List.of(amt(deadY, 1), amt(impossibleRelic, 1)));
        addHand(ub, "dead_cycle_step2", List.of(amt(deadY, 1)), List.of(amt(deadX, 1)));
        addHand(ub, "guarded_crystal_honest", List.of(amt(rawShard, 4), amt(rawOre, 2)), List.of(amt(guardedCrystal, 1)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());

        // 1. Guarded crystal MUST use honest recipe only (never dupe trap or dead cycle).
        PlanningResult crystalRes = plan(model, guardedCrystal, 4L, InventorySnapshot.empty);
        assertEquals(PlanningStatus.feasible, crystalRes.status());
        ProductionPlan cp = crystalRes.paretoPlans().getFirst();
        assertTrue(cp.certificate().valid());
        assertFalse(cp.steps().isEmpty());
        assertTrue(cp.steps().stream().noneMatch(CycleLoopStep.class::isInstance));
        assertEquals(16L, cp.preparation().toAcquireFromWorld().entries().get(rawShard));
        assertEquals(8L, cp.preparation().toAcquireFromWorld().entries().get(rawOre));

        // 2. Sourceless dead cycle relic MUST NOT succeed as unconditionally feasible!
        PlanningResult relicRes = plan(model, impossibleRelic, 4L, InventorySnapshot.empty);
        assertNotEquals(
            PlanningStatus.feasible,
            relicRes.status(),
            "Sourceless dead cycle must NEVER be declared unconditionally feasible"
        );
    }
}
