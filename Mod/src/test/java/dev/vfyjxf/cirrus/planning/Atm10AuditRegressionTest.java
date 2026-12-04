package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline regression tests for defects uncovered in the ATM 10 Lite harness audit:
 * &lt;ol&gt;
 *   &lt;li&gt;Zero-input recipes gated by an unreachable catalyst (e.g., {@code occultism:miner}
 *       with {@code miner_ancient_eldritch}) must not be admitted as free generators in the LP
 *       and fail scheduling with {@code ERR_MISSING_CATALYST}.</li>
 *   &lt;li&gt;Resources whose only producers live in {@code optInOnly} systems (e.g., Apotheosis
 *       salvaging outputs {@code gem_dust} and {@code timeworn_fabric}) are marked dormant by
 *       {@code ConeExtractor} and must pass {@code DefaultPlanVerifier} without
 *       {@code ERR_UNACQUIRABLE_RESOURCE}.</li>
 * &lt;/ol&gt;
 */
class Atm10AuditRegressionTest {

    @Test
    void zeroInputRecipeWithUnreachableCatalystDoesNotHijackLp() {
        ComponentStackKey rawOre = PlanningTestSupport.item("alltheores:raw_aluminum");
        ComponentStackKey ingot = PlanningTestSupport.item("alltheores:aluminum_ingot");
        ComponentStackKey plate = PlanningTestSupport.item("alltheores:aluminum_plate");
        ComponentStackKey template = PlanningTestSupport.item("allthemodium:unobtainium_upgrade_smithing_template");
        ComponentStackKey diamond = PlanningTestSupport.item("minecraft:diamond");
        ComponentStackKey ancientMiner = PlanningTestSupport.item("occultism:miner_ancient_eldritch");

        List<RawRecipeRecord> records = List.of(
            // Self-duplicating template with no inventory seed -> unreachable (tier = INF).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "allthemodium:dup_template",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(template, 1L), PlanningTestSupport.slot(diamond, 7L)),
                List.of(PlanningTestSupport.out(template, 2L))
            ),
            // Unreachable miner requiring the unreachable template.
            PlanningTestSupport.rec(
                "occultism:ritual",
                "occultism:craft_ancient_miner",
                List.of("occultism:golden_sacrificial_bowl"),
                List.of(PlanningTestSupport.slot(template, 1L)),
                List.of(PlanningTestSupport.out(ancientMiner, 1L))
            ),
            // Zero-input miner recipe gated only by the unreachable ancientMiner catalyst.
            PlanningTestSupport.rec(
                "occultism:miner",
                "occultism:miner/eldritch/raw_aluminum",
                List.of("occultism:dimensional_mineshaft"),
                List.of(PlanningTestSupport.durabilityCatalyst(ancientMiner, 1, 0)),
                List.of(PlanningTestSupport.out(rawOre, 1L))
            ),
            // Normal survival ore -> rawOre -> ingot -> plate path.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "alltheores:extract_raw_aluminum",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(PlanningTestSupport.item("alltheores:aluminum_ore"), 1L)),
                List.of(PlanningTestSupport.out(rawOre, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:smelting",
                "alltheores:smelt_aluminum",
                List.of("minecraft:furnace"),
                List.of(PlanningTestSupport.slot(rawOre, 1L)),
                List.of(PlanningTestSupport.out(ingot, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "alltheores:aluminum_plate",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(ingot, 2L)),
                List.of(PlanningTestSupport.out(plate, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        PlanningResult result = PlanningTestSupport.plan(
            graph,
            plate,
            4L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable(), PlanningTestSupport.ownedFurnace()),
            List.of()
        );

        assertEquals(PlanningStatus.feasible, result.status(), "Target must remain feasible via normal smelting");
        assertFalse(result.paretoPlans().isEmpty(), "Must produce at least one certified plan");
        ProductionPlan plan = result.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "Plan certificate must be valid");
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep craft) {
                assertFalse(
                    craft.recipeKey().systemId().equals(Namespace.of("occultism", "miner")),
                    "Plan must not use unreachable-catalyst miner recipe"
                );
            }
        }
    }

    @Test
    void dormantOptInOnlyResourcePassesPlanVerification() {
        ComponentStackKey salvageableGear = PlanningTestSupport.item("minecraft:diamond_sword");
        ComponentStackKey gemDust = PlanningTestSupport.item("apotheosis:gem_dust");
        ComponentStackKey deepslate = PlanningTestSupport.item("minecraft:deepslate");
        ComponentStackKey gemFusedSlate = PlanningTestSupport.item("apotheosis:gem_fused_slate");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "apotheosis:salvaging",
                "apotheosis:salvage_gem_dust",
                List.of("apotheosis:salvaging_table"),
                List.of(PlanningTestSupport.slot(salvageableGear, 1L)),
                List.of(PlanningTestSupport.out(gemDust, 2L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "apotheosis:gem_fused_slate",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(gemDust, 2L), PlanningTestSupport.slot(deepslate, 4L)),
                List.of(PlanningTestSupport.out(gemFusedSlate, 2L))
            )
        );

        SystemAdmissionPolicy policy = DefaultSystemAdmissionPolicy.defaults()
                .withSystemOverride(Namespace.of("apotheosis", "salvaging"), SystemAdmission.optInOnly);
        CompiledRecipeGraph graph = PlanningTestSupport.compile(records, policy);

        PlanningResult slateResult = PlanningTestSupport.plan(
            graph,
            gemFusedSlate,
            2L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );
        assertEquals(PlanningStatus.feasible, slateResult.status(), "Dormant optInOnly ingredient must be acquirable");
        assertFalse(slateResult.paretoPlans().isEmpty());
        ProductionPlan slatePlan = slateResult.paretoPlans().get(0);
        assertTrue(slatePlan.certificate().valid(), "Verifier must accept AcquireStep for dormant optInOnly resource");
        assertTrue(
            slatePlan.steps().stream().anyMatch(s -> s instanceof AcquireStep a && a.resource().equals(gemDust)),
            "Plan should acquire dormant gem_dust directly"
        );

        PlanningResult directResult = PlanningTestSupport.plan(
            graph,
            gemDust,
            4L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );
        assertEquals(
            PlanningStatus.provenInfeasible,
            directResult.status(),
            "Direct target whose only producer is optInOnly must remain provenInfeasible until opted in"
        );
    }

    @Test
    void baseSingleOutputRecipeNotEvictedByMultiOutputUpgradeSwaps() {
        ComponentStackKey redstone = PlanningTestSupport.item("minecraft:redstone");
        ComponentStackKey quartz = PlanningTestSupport.item("ae2:certus_quartz_crystal");
        ComponentStackKey processor = PlanningTestSupport.item("ae2:logic_processor");
        ComponentStackKey comp1k = PlanningTestSupport.item("ae2:cell_component_1k");
        ComponentStackKey comp4k = PlanningTestSupport.item("ae2:cell_component_4k");
        ComponentStackKey cell1k = PlanningTestSupport.item("ae2:item_storage_cell_1k");
        ComponentStackKey cell4k = PlanningTestSupport.item("ae2:item_storage_cell_4k");
        ComponentStackKey housing = PlanningTestSupport.item("ae2:item_cell_housing");
        ComponentStackKey target = PlanningTestSupport.item("ae2:matter_ball");

        List<RawRecipeRecord> records = new ArrayList<>();
        // 12 two-input, two-output upgrade swap recipes registered BEFORE the base crafting recipe.
        for (int i = 0; i < 12; i++) {
            ComponentStackKey cellVariant = PlanningTestSupport.item("ae2:cell_variant_" + i);
            ComponentStackKey upgradedVariant = PlanningTestSupport.item("ae2:cell_upgraded_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "ae2:upgrade/swap_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(comp4k, 1L), PlanningTestSupport.slot(cellVariant, 1L)),
                    List.of(PlanningTestSupport.out(upgradedVariant, 1L), PlanningTestSupport.out(comp1k, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "ae2:make_variant_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(comp1k, 1L), PlanningTestSupport.slot(housing, 1L)),
                    List.of(PlanningTestSupport.out(cellVariant, 1L))
                )
            );
        }
        // Core 1k -> 4k -> 1k upgrade cycle + 3-input single-output base crafting recipe for comp1k.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "ae2:network/cells/item_storage_components_cell_1k_part",
                List.of("minecraft:crafting_table"),
                List.of(
                    PlanningTestSupport.slot(redstone, 4L),
                    PlanningTestSupport.slot(quartz, 4L),
                    PlanningTestSupport.slot(processor, 1L)
                ),
                List.of(PlanningTestSupport.out(comp1k, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "ae2:network/cells/item_storage_components_cell_4k_part",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(comp1k, 3L), PlanningTestSupport.slot(redstone, 4L)),
                List.of(PlanningTestSupport.out(comp4k, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "ae2:cell_1k",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(comp1k, 1L), PlanningTestSupport.slot(housing, 1L)),
                List.of(PlanningTestSupport.out(cell1k, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "ae2:upgrade_1k_to_4k",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(comp4k, 1L), PlanningTestSupport.slot(cell1k, 1L)),
                List.of(PlanningTestSupport.out(cell4k, 1L), PlanningTestSupport.out(comp1k, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "ae2:matter_ball_via_1k",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(comp1k, 1L), PlanningTestSupport.slot(redstone, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        PlanningResult result = PlanningTestSupport.plan(
            graph,
            target,
            1L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );
        assertEquals(PlanningStatus.feasible, result.status(), "Single-output base recipe must not be evicted by upgrade swaps");
        assertFalse(result.paretoPlans().isEmpty());
        assertTrue(result.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void almostUnifiedOrphanedGearAndStorageBlockAreNotManualGathered() {
        ComponentStackKey diamond = PlanningTestSupport.item("minecraft:diamond");
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey canonicalGear = PlanningTestSupport.item("alltheores:diamond_gear");
        ComponentStackKey orphanedGear = PlanningTestSupport.item("industrialforegoing:diamond_gear");
        ComponentStackKey witherBuilder = PlanningTestSupport.item("industrialforegoing:wither_builder");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "alltheores:diamond_gear",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(diamond, 4L), PlanningTestSupport.slot(iron, 1L)),
                List.of(PlanningTestSupport.out(canonicalGear, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "industrialforegoing:wither_builder",
                List.of("minecraft:crafting_table"),
                List.of(
                    PlanningTestSupport.tagSlot(
                        "c:gears/diamond",
                        List.of(canonicalGear, orphanedGear),
                        2L
                    )
                ),
                List.of(PlanningTestSupport.out(witherBuilder, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(diamond, iron),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(
            graph,
            boundary,
            DefaultHumanGuidanceView.empty(),
            true
        );
        var orphanOpt = oracle.assess(orphanedGear, 1L, ProgressionState.overworldDefault);
        assertTrue(orphanOpt.isPresent(), "Orphaned unified gear stays available as steep last-resort fallback");
        assertTrue(
            orphanOpt.get().humanSecondsPerUnit() >= 600.0,
            "Orphaned unified gear must be priced steeply above genuine crafting"
        );

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(witherBuilder, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
                oracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );
        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid());
        assertFalse(
            plan.steps().stream().anyMatch(st -> st instanceof AcquireStep a && a.resource().equals(orphanedGear)),
            "Plan must craft canonical gear instead of manually gathering orphaned unified gear"
        );
    }

    @Test
    void flowingFluidIsCanonicalizedToSourceFluid() {
        var waterKey = CirrusContentBridge.toKey(new FluidStack(Fluids.WATER, 1000));
        var flowingWaterKey = CirrusContentBridge.toKey(new FluidStack(Fluids.FLOWING_WATER, 1000));
        assertTrue(waterKey.isPresent());
        assertEquals(waterKey, flowingWaterKey, "Flowing water must normalize to source water key");

        var lavaKey = CirrusContentBridge.toKey(new FluidStack(Fluids.LAVA, 1000));
        var flowingLavaKey = CirrusContentBridge.toKey(new FluidStack(Fluids.FLOWING_LAVA, 1000));
        assertTrue(lavaKey.isPresent());
        assertEquals(lavaKey, flowingLavaKey, "Flowing lava must normalize to source lava key");
    }
}
