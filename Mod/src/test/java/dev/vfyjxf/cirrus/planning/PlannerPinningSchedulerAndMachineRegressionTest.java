package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests and dev-environment profiling benchmark for:
 * <ol>
 *   <li>High-penalty {@code hardPin} enforcement over much cheaper competing endgame shortcuts.</li>
 *   <li>On-demand {@code extraRoots} machine crafting when active machines exceed the initial 32-machine cone cap.</li>
 *   <li>Steep uncertified 0-producer fallback pricing in {@link DefaultAcquisitionOracle} so crafting beats
 *       spurious {@code manualGather} shortcuts when a certified natural boundary is present.</li>
 *   <li>Fast {@code PostSolveScheduler} catalyst pre-checking, forward sub-cone pruning, and cross-cutRound
 *       negative memoization on an ATM10-scale synthetic graph.</li>
 * </ol>
 */
class PlannerPinningSchedulerAndMachineRegressionTest {

    private static CompiledRecipeKey recipeById(CompiledRecipeGraph graph, ComponentStackKey output, String id) {
        return graph.producersOf(output).stream()
                .map(CompiledRecipe::key)
                .filter(k -> k.explicitRecipeId().map(ResourceLocation::toString).map(id::equals).orElse(false))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing recipe " + id));
    }

    @Test
    void hardPinBeatsMuchCheaperCompetingEndgameShortcut() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey shard = PlanningTestSupport.item("test:cheap_star_shard");
        ComponentStackKey atmStar = PlanningTestSupport.item("test:endgame_star");

        List<RawRecipeRecord> records = new ArrayList<>();
        // Deep expensive multi-tier chain for the pinned recipe (cost >> 2_500).
        List<ComponentStackKey> topParts = new ArrayList<>();
        for (int b = 0; b < 9; b++) {
            ComponentStackKey prev = iron;
            for (int d = 0; d < 6; d++) {
                ComponentStackKey next = PlanningTestSupport.item("test:branch_" + b + "_tier_" + d);
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "test:branch_" + b + "_tier_" + d,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(prev, 4L)),
                        List.of(PlanningTestSupport.out(next, 1L))
                    )
                );
                prev = next;
            }
            topParts.add(prev);
        }
        List<RawIngredientSlot> pinnedSlots = topParts.stream()
                .map(k -> PlanningTestSupport.slot(k, 1L))
                .toList();
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:endgame_star_full",
                List.of("minecraft:crafting_table"),
                pinnedSlots,
                List.of(PlanningTestSupport.out(atmStar, 1L))
            )
        );
        // Competing 1-step cheap shortcut (analogous to atm_star_from_shards).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:endgame_star_from_shards",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(shard, 1L)),
                List.of(PlanningTestSupport.out(atmStar, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        CompiledRecipeKey fullKey = recipeById(graph, atmStar, "test:endgame_star_full");
        CompiledRecipeKey shardKey = recipeById(graph, atmStar, "test:endgame_star_from_shards");

        RecipeRule pinFull = new RecipeRule("pin-full", GuidanceScope.session, RuleStrength.hardPin, fullKey);
        PlanningResult result = PlanningTestSupport.plan(
            graph,
            atmStar,
            1L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of(pinFull)
        );

        assertEquals(PlanningStatus.feasible, result.status());
        assertFalse(result.paretoPlans().isEmpty());
        ProductionPlan plan = result.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "Pinned endgame plan must verify cleanly");
        boolean usedFull = plan.steps().stream()
                .anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(fullKey));
        boolean usedShard = plan.steps().stream()
                .anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(shardKey));
        assertTrue(usedFull, "Pinned recipe must be selected despite huge cost gap over shortcut");
        assertFalse(usedShard, "Non-pinned competing shortcut must not replace pinned recipe");
    }

    @Test
    void hardPinDoesNotSilentlyFallbackWhenPinnedUpstreamIsBroken() {
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey unobtainableDust = PlanningTestSupport.item("test:unobtainable_dust");
        ComponentStackKey target = PlanningTestSupport.item("test:pinned_star");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:pinned_star_main",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(unobtainableDust, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:pinned_star_shortcut",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(stone, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        CompiledRecipeKey mainKey = recipeById(graph, target, "test:pinned_star_main");
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(stone),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(
            List.of(new RecipeRule("pin-main", GuidanceScope.session, RuleStrength.hardPin, mainKey))
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );
        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);

        assertFalse(
            res.status() == PlanningStatus.feasible || res.status() == PlanningStatus.conditional,
            "Broken hardPin recipe must never silently fall back to competing shortcut (status=" + res.status() + ")"
        );
        assertTrue(res.paretoPlans().isEmpty(), "No fallback Pareto plan should be returned");
        assertTrue(res.conditionalPlans().isEmpty(), "No fallback conditional plan should be returned");
    }

    @Test
    void hardPinOnMultiOutputRecipeDoesNotLockByproductProducers() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey waterBucket = PlanningTestSupport.item("minecraft:water_bucket");
        ComponentStackKey bucket = PlanningTestSupport.item("minecraft:bucket");
        ComponentStackKey crystal = PlanningTestSupport.item("test:crystal");
        ComponentStackKey bucketBox = PlanningTestSupport.item("test:bucket_box");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_bucket",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 3L)),
                List.of(PlanningTestSupport.out(bucket, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:crystal_pinned_with_bucket_byproduct",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(waterBucket, 8L)),
                List.of(PlanningTestSupport.out(crystal, 1L), PlanningTestSupport.out(bucket, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:crystal_shortcut",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 1L)),
                List.of(PlanningTestSupport.out(crystal, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:bucket_box",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(bucket, 2L)),
                List.of(PlanningTestSupport.out(bucketBox, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        CompiledRecipeKey pinnedCrystal = recipeById(graph, crystal, "test:crystal_pinned_with_bucket_byproduct");
        CompiledRecipeKey craftBucket = recipeById(graph, bucket, "test:craft_bucket");
        CompiledRecipeKey shortcutCrystal = recipeById(graph, crystal, "test:crystal_shortcut");

        var guidance = DefaultHumanGuidanceView.of(
            List.of(new RecipeRule("pin-crystal", GuidanceScope.session, RuleStrength.hardPin, pinnedCrystal))
        );
        PlanningRequest req = PlanningTestSupport.request(
            graph,
            List.of(new TargetDemand(crystal, 1L), new TargetDemand(bucketBox, 1L)),
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            guidance,
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );
        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);

        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid());
        assertTrue(
            plan.steps().stream().anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(pinnedCrystal)),
            "Pinned target output recipe must be used"
        );
        assertTrue(
            plan.steps().stream().anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(craftBucket)),
            "Byproduct resource (even when sorting first alphabetically) must still allow its own normal crafting recipe"
        );
        assertFalse(
            plan.steps().stream().anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(shortcutCrystal)),
            "Competing shortcut for pinned target output must be excluded"
        );
    }

    @Test
    void singleHardPinDoesNotDisableDepthCapForUnrelatedNodes() {
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey naturalBase = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey d1 = PlanningTestSupport.item("test:d1");
        ComponentStackKey d2 = PlanningTestSupport.item("test:d2");
        ComponentStackKey d3 = PlanningTestSupport.item("test:d3");
        ComponentStackKey target = PlanningTestSupport.item("test:pinned_root");

        List<RawRecipeRecord> records = new ArrayList<>();
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:root_pinned",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(d1, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:d1_make",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(d2, 1L)),
                List.of(PlanningTestSupport.out(d1, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:d2_make",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(d3, 1L), PlanningTestSupport.slot(naturalBase, 1L)),
                List.of(PlanningTestSupport.out(d2, 1L))
            )
        );
        // 10 redundant recipes for deep node d3 (depth=3, depthCap=3).
        for (int i = 0; i < 10; i++) {
            ComponentStackKey junk = PlanningTestSupport.item("test:d3_junk_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:d3_alt_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(junk, 1L)),
                    List.of(PlanningTestSupport.out(d3, 1L))
                )
            );
        }
        // 6 redundant recipes behind a certified natural base resource.
        for (int i = 0; i < 6; i++) {
            ComponentStackKey baseJunk = PlanningTestSupport.item("test:base_junk_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:natural_base_alt_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(baseJunk, 1L)),
                    List.of(PlanningTestSupport.out(naturalBase, 1L))
                )
            );
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:d3_from_stone",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(stone, 1L)),
                List.of(PlanningTestSupport.out(d3, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        CompiledRecipeKey pinnedRoot = recipeById(graph, target, "test:root_pinned");
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(stone, naturalBase),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(
            List.of(new RecipeRule("pin-root", GuidanceScope.session, RuleStrength.hardPin, pinnedRoot))
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, true);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ).withBaseBoundary(boundary),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );
        WorkBudget wb = new WorkBudget(System.nanoTime(), 10_000_000_000L, 10_000_000_000L, 10_000L);
        ConeModel cone = new ConeExtractor(graph).extract(req, Set.of(), wb);

        // Depth-3 node d3 must stay capped at depthCap=3, and certified naturalBase must not expand its 6 junk recipes.
        int d3ProducersInCone = 0;
        int baseProducersInCone = 0;
        int d3Local = cone.localRes(d3);
        int baseLocal = cone.localRes(naturalBase);
        for (int r = 0; r < cone.recipeCount; r++) {
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                if (cone.outRes[oi] == d3Local) d3ProducersInCone++;
                if (cone.outRes[oi] == baseLocal) baseProducersInCone++;
            }
        }
        assertTrue(d3ProducersInCone <= 3, "Unrelated depth-3 node must still obey depthCap=3 (was " + d3ProducersInCone + ")");
        assertEquals(0, baseProducersInCone, "Certified natural base resource must not expand junk recipes when another recipe is pinned");
    }

    @Test
    void onDemandExtraRootsCraftsMachinesBeyondInitial32Cap() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey target = PlanningTestSupport.item("test:deep_product");

        List<RawRecipeRecord> records = new ArrayList<>();
        // 40 shallow decoy machines at depth 1 (not actually needed for target) to saturate ConeExtractor's 32-machine cap.
        for (int i = 0; i < 40; i++) {
            String machId = "test:decoy_machine_" + String.format("%02d", i);
            ComponentStackKey machItem = PlanningTestSupport.item(machId);
            ComponentStackKey decoyAlt = PlanningTestSupport.item("test:decoy_alt_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "test:decoy_sys_" + i,
                    "test:decoy_use_" + i,
                    List.of(machId),
                    List.of(PlanningTestSupport.slot(stone, 1L)),
                    List.of(PlanningTestSupport.out(decoyAlt, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:craft_" + machId.replace(':', '_'),
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 4L)),
                    List.of(PlanningTestSupport.out(machItem, 1L))
                )
            );
        }
        // 2 expensive decoy alternatives to target, each referencing 20 decoy_alt items so all 40 decoy
        // machines enter the cone at shallow depth without overflowing maxProducersPerResource on target.
        for (int g = 0; g < 2; g++) {
            List<RawIngredientSlot> decoySlots = new ArrayList<>();
            for (int j = 0; j < 20; j++) {
                int idx = g * 20 + j;
                decoySlots.add(PlanningTestSupport.slot(PlanningTestSupport.item("test:decoy_alt_" + idx), 5_000L));
            }
            decoySlots.add(PlanningTestSupport.slot(PlanningTestSupport.item("minecraft:diamond"), 50_000L));
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:target_via_decoy_group_" + g,
                    List.of("minecraft:crafting_table"),
                    decoySlots,
                    List.of(PlanningTestSupport.out(target, 1L))
                )
            );
        }

        // Actual deep 5-stage chain using 4 distinct unowned craftable machines at depth > 2.
        ComponentStackKey prev = iron;
        Set<String> expectedMachineIds = new HashSet<>();
        for (int s = 0; s < 4; s++) {
            String machId = "test:real_machine_" + s;
            expectedMachineIds.add(machId);
            ComponentStackKey machItem = PlanningTestSupport.item(machId);
            ComponentStackKey next = (s == 3) ? target : PlanningTestSupport.item("test:stage_" + s);
            // Machine itself is craftable from iron + stone.
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:craft_real_machine_" + s,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 2L), PlanningTestSupport.slot(stone, 2L)),
                    List.of(PlanningTestSupport.out(machItem, 1L))
                )
            );
            // Deep stage recipe requiring the real machine.
            records.add(
                PlanningTestSupport.rec(
                    "test:real_sys_" + s,
                    "test:real_stage_" + s,
                    List.of(machId),
                    List.of(PlanningTestSupport.slot(prev, 1L)),
                    List.of(PlanningTestSupport.out(next, 1L))
                )
            );
            prev = next;
        }

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        PlanningResult result = PlanningTestSupport.plan(
            graph,
            target,
            1L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );

        assertEquals(PlanningStatus.feasible, result.status());
        assertFalse(result.paretoPlans().isEmpty());
        ProductionPlan plan = result.paretoPlans().get(0);
        assertTrue(plan.certificate().valid());

        List<ProvisionMachineStep> provisions = plan.steps().stream()
                .filter(ProvisionMachineStep.class::isInstance)
                .map(ProvisionMachineStep.class::cast)
                .toList();
        assertEquals(4, provisions.size(), "All 4 real machines should be provisioned");
        for (ProvisionMachineStep p : provisions) {
            assertTrue(
                p.craftedByPredecessorSteps(),
                "Craftable machine " + p.machine().canonicalKey() + " must be crafted by predecessor steps"
            );
        }
    }

    @Test
    void uncertifiedZeroProducerLeafIsPricedAboveNormalCrafting() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey plate = PlanningTestSupport.item("test:iron_plate");
        ComponentStackKey gear = PlanningTestSupport.item("test:iron_gear");
        ComponentStackKey uncertifiedShortcut = PlanningTestSupport.item("test:mystery_comb_drop");
        ComponentStackKey target = PlanningTestSupport.item("test:assembly");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:iron_plate",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 2L)),
                List.of(PlanningTestSupport.out(plate, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:iron_gear",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(plate, 4L)),
                List.of(PlanningTestSupport.out(gear, 1L))
            ),
            // Legitimate multi-step crafted path.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:assembly_crafted",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(gear, 2L)),
                List.of(PlanningTestSupport.out(target, 1L))
            ),
            // Shortcut depending on an uncertified 0-producer leaf.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:assembly_mystery",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(uncertifiedShortcut, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(
            graph,
            boundary,
            DefaultHumanGuidanceView.empty(),
            true
        );
        var opt = oracle.assess(uncertifiedShortcut, 1L, ProgressionState.overworldDefault);
        assertTrue(opt.isPresent(), "Uncertified 0-producer leaf stays feasible as last resort");
        assertTrue(
            opt.get().humanSecondsPerUnit() >= 120.0,
            "Uncertified 0-producer leaf must be priced steeply above normal crafting"
        );

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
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
            plan.steps().stream().anyMatch(s -> s instanceof AcquireStep a && a.resource().equals(uncertifiedShortcut)),
            "Planner must craft gear chain rather than manual-gathering uncertified 0-producer leaf"
        );
    }

    @Test
    void atm10ScaleEndgamePinningSchedulerAndMachineProfile() {
        PlanningTestSupport.warmUpJvm();

        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey gold = PlanningTestSupport.item("minecraft:gold_ingot");
        ComponentStackKey diamond = PlanningTestSupport.item("minecraft:diamond");
        ComponentStackKey redstone = PlanningTestSupport.item("minecraft:redstone");
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey starShard = PlanningTestSupport.item("allthetweaks:atm_star_shard");
        ComponentStackKey atmStar = PlanningTestSupport.item("allthetweaks:atm_star");

        List<RawRecipeRecord> records = new ArrayList<>(6_500);

        // 1. 40 decoy unowned machines + background catalog (~5,500 recipes) with dead cycles & dupe cycles.
        for (int i = 0; i < 40; i++) {
            String decoyMach = "mod" + (i % 8) + ":decoy_station_" + i;
            ComponentStackKey decoyMachItem = PlanningTestSupport.item(decoyMach);
            ComponentStackKey decoyMat = PlanningTestSupport.item("mod" + (i % 8) + ":decoy_mat_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "mod" + (i % 8) + ":decoy_proc_" + i,
                    "mod" + (i % 8) + ":decoy_make_" + i,
                    List.of(decoyMach),
                    List.of(PlanningTestSupport.slot(stone, 2L)),
                    List.of(PlanningTestSupport.out(decoyMat, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "mod" + (i % 8) + ":craft_decoy_station_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 4L), PlanningTestSupport.slot(stone, 4L)),
                    List.of(PlanningTestSupport.out(decoyMachItem, 1L))
                )
            );
        }

        // 2. 12 unbootstrappable catalysts with multi-recipe dead loops and self-amplifying dupes
        //    competing to produce intermediates used by the ATM Star branches.
        List<ComponentStackKey> branchIntermediates = new ArrayList<>();
        for (int b = 0; b < 9; b++) {
            ComponentStackKey mid = PlanningTestSupport.item("atm:star_component_" + b);
            branchIntermediates.add(mid);
            String realMach = "atm:endgame_machine_" + b;
            ComponentStackKey realMachItem = PlanningTestSupport.item(realMach);
            // Craftable machine for this branch.
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "atm:craft_machine_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(
                        PlanningTestSupport.slot(iron, 4L),
                        PlanningTestSupport.slot(gold, 2L),
                        PlanningTestSupport.slot(redstone, 2L)
                    ),
                    List.of(PlanningTestSupport.out(realMachItem, 1L))
                )
            );

            // Real 4-step survival chain for branch b.
            ComponentStackKey base = switch (b % 4) {
                case 0 -> iron;
                case 1 -> gold;
                case 2 -> diamond;
                default -> redstone;
            };
            ComponentStackKey prev = base;
            for (int d = 0; d < 3; d++) {
                ComponentStackKey next = PlanningTestSupport.item("atm:branch_" + b + "_step_" + d);
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "atm:branch_" + b + "_step_" + d,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(prev, 2L), PlanningTestSupport.slot(stone, 1L)),
                        List.of(PlanningTestSupport.out(next, 1L))
                    )
                );
                prev = next;
            }
            records.add(
                PlanningTestSupport.rec(
                    "atm:machine_sys_" + b,
                    "atm:branch_" + b + "_final",
                    List.of(realMach),
                    List.of(PlanningTestSupport.slot(prev, 2L)),
                    List.of(PlanningTestSupport.out(mid, 1L))
                )
            );

            // Unbootstrappable catalyst shortcut that looks cheap in LP but requires a dead-cycle catalyst.
            ComponentStackKey badCat = PlanningTestSupport.item("atm:unbootstrappable_cat_" + b);
            ComponentStackKey badSeedA = PlanningTestSupport.item("atm:dead_seed_a_" + b);
            ComponentStackKey badSeedB = PlanningTestSupport.item("atm:dead_seed_b_" + b);
            // Self-amplifying dupe cycle with no external seed: badSeedA -> 2 badSeedB -> 2 badSeedA -> badCat.
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "atm:dead_cyc_a_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(badSeedA, 1L)),
                    List.of(PlanningTestSupport.out(badSeedB, 2L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "atm:dead_cyc_b_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(badSeedB, 1L)),
                    List.of(PlanningTestSupport.out(badSeedA, 1L), PlanningTestSupport.out(badCat, 1L))
                )
            );
            // Zero-input / tiny-input catalyst-gated shortcut for mid.
            records.add(
                PlanningTestSupport.rec(
                    "atm:miner_shortcut_" + b,
                    "atm:bad_cat_shortcut_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(
                        PlanningTestSupport.slot(stone, 1L),
                        PlanningTestSupport.durabilityCatalyst(badCat, 1, 0)
                    ),
                    List.of(PlanningTestSupport.out(mid, 1L))
                )
            );
        }

        // 3. Large background graph (~5,200 extra recipes connected into the cone to stress ConeLpBuilder & PostSolveScheduler).
        for (int i = 0; i < 5_200; i++) {
            ComponentStackKey in1 = (i < 50)
                    ? stone
                    : PlanningTestSupport.item("bg:item_" + (i - 50));
            ComponentStackKey out = PlanningTestSupport.item("bg:item_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "bg:rec_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(in1, 1L)),
                    List.of(PlanningTestSupport.out(out, 1L))
                )
            );
            // Connect tail bg items as very expensive alternates for branch intermediates (2 per branch, well within
            // maxProducersPerResource) so the full 5,200-recipe background graph enters the cone without displacing real machines.
            if (i >= 5_182) {
                ComponentStackKey branchTarget = branchIntermediates.get((i - 5_182) % branchIntermediates.size());
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "bg:alt_branch_" + i,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(out, 5_000L), PlanningTestSupport.slot(diamond, 5_000L)),
                        List.of(PlanningTestSupport.out(branchTarget, 1L))
                    )
                );
            }
        }

        // 4. Target ATM Star: pinned 9-branch recipe vs cheap 1-step shard shortcut.
        List<RawIngredientSlot> starInputs = branchIntermediates.stream()
                .map(k -> PlanningTestSupport.slot(k, 1L))
                .toList();
        records.add(
            PlanningTestSupport.rec(
                "create:mechanical_crafting",
                "allthetweaks:atm_star",
                List.of("minecraft:crafting_table"),
                starInputs,
                List.of(PlanningTestSupport.out(atmStar, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "extendedcrafting:table",
                "allthetweaks:atm_star_from_shards",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(starShard, 54L)),
                List.of(PlanningTestSupport.out(atmStar, 1L))
            )
        );

        long compileStart = System.nanoTime();
        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        long compileMs = (System.nanoTime() - compileStart) / 1_000_000L;

        CompiledRecipeKey fullStarKey = recipeById(graph, atmStar, "allthetweaks:atm_star");
        CompiledRecipeKey shardStarKey = recipeById(graph, atmStar, "allthetweaks:atm_star_from_shards");

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron, gold, diamond, redstone, stone),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(
            List.of(new RecipeRule("pin-atm-star", GuidanceScope.session, RuleStrength.hardPin, fullStarKey))
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, true);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(atmStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            new PlanningBudget(Duration.ofMillis(4_000), Duration.ofMillis(10_000), 10_000, 20_000, 3, 5, true, true)
        );

        long solveStart = System.nanoTime();
        PlanningResult result = new DefaultPlanningService(graph).planOnce(req);
        long solveMs = (System.nanoTime() - solveStart) / 1_000_000L;

        assertEquals(PlanningStatus.feasible, result.status(), "ATM10-scale endgame target must be feasible");
        assertFalse(result.paretoPlans().isEmpty());
        ProductionPlan plan = result.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "ATM10-scale endgame plan must be strictly verified");

        boolean usedFullStar = plan.steps().stream()
                .anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(fullStarKey));
        boolean usedShardStar = plan.steps().stream()
                .anyMatch(s -> s instanceof CraftStep cs && cs.recipeKey().equals(shardStarKey));
        List<ProvisionMachineStep> provisions = plan.steps().stream()
                .filter(ProvisionMachineStep.class::isInstance)
                .map(ProvisionMachineStep.class::cast)
                .toList();
        long craftedMachines = provisions.stream().filter(ProvisionMachineStep::craftedByPredecessorSteps).count();
        Set<ComponentStackKey> certifiedBase = Set.of(iron, gold, diamond, redstone, stone);
        long uncertifiedManualGather = plan.steps().stream()
                .filter(
                    s -> s instanceof AcquireStep a
                            && a.acquisitionKind() == AcquisitionKind.manualGather
                            && !certifiedBase.contains(a.resource())
                )
                .count();

        System.out.printf(
            "[PROFILE ATM10_ENDGAME] totalRecipes=%d compileMs=%d solveMs=%d steps=%d machines=%d/%d_crafted uncertifiedManualGather=%d usedPinned=%s%n",
            records.size(),
            compileMs,
            solveMs,
            plan.steps().size(),
            craftedMachines,
            provisions.size(),
            uncertifiedManualGather,
            usedFullStar
        );

        assertTrue(usedFullStar, "Pinned ATM Star recipe must be used");
        assertFalse(usedShardStar, "Shard shortcut must not replace pinned ATM Star recipe");
        assertEquals(9, provisions.size(), "All 9 branch machines must be provisioned");
        assertEquals(9L, craftedMachines, "All 9 branch machines must have craftedByPredecessorSteps == true");
        assertEquals(0L, uncertifiedManualGather, "No uncertified manualGather shortcuts should appear");
        assertTrue(solveMs < 3_000L, "ATM10-scale solve with unbootstrappable catalysts must finish well under 3s (was " + solveMs + "ms)");
    }

    @Test
    void batchDupeCuttingResolvesManyIndependentDupeSccsWithNonEmptyPlayerInventory() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey torch = PlanningTestSupport.item("minecraft:torch");
        ComponentStackKey target = PlanningTestSupport.item("test:multi_dupe_star");

        List<RawRecipeRecord> records = new ArrayList<>();
        List<RawIngredientSlot> targetInputs = new ArrayList<>();
        // 14 independent branches, each with its own self-amplifying dupe SCC competing with a real iron recipe.
        // Without batching 1 victim per offending SCC per round, this exceeds maxOuterCuts and fails.
        for (int b = 0; b < 14; b++) {
            ComponentStackKey prod = PlanningTestSupport.item("test:branch_prod_" + b);
            ComponentStackKey dupeA = PlanningTestSupport.item("test:dupe_a_" + b);
            ComponentStackKey dupeB = PlanningTestSupport.item("test:dupe_b_" + b);
            targetInputs.add(PlanningTestSupport.slot(prod, 1L));
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:real_branch_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 4L)),
                    List.of(PlanningTestSupport.out(prod, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:dupe_step_1_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(dupeA, 1L)),
                    List.of(PlanningTestSupport.out(dupeB, 2L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:dupe_step_2_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(dupeB, 1L)),
                    List.of(PlanningTestSupport.out(dupeA, 1L), PlanningTestSupport.out(prod, 1L))
                )
            );
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:multi_dupe_star_recipe",
                List.of("minecraft:crafting_table"),
                targetInputs,
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        // Non-empty player inventory exercises stock-dominated SubLpCache memoization.
        InventorySnapshot inv = InventorySnapshot.empty.withOverriddenStock(torch, 64L);
        PlanningResult res = PlanningTestSupport.plan(
            graph,
            target,
            1L,
            inv,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );

        assertEquals(PlanningStatus.feasible, res.status(), "14 independent dupe SCCs must be cut in batch and solved");
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void batchUnseedableCyclicSccsCutInSingleRound() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey target = PlanningTestSupport.item("test:multi_unseedable_star");

        List<RawRecipeRecord> records = new ArrayList<>();
        List<RawIngredientSlot> targetInputs = new ArrayList<>();

        // 4 independent branches with cheap unseedable cycles (2 input-seed, 2 catalyst-seed)
        // competing against valid iron recipes.
        for (int b = 0; b < 4; b++) {
            ComponentStackKey prod = PlanningTestSupport.item("test:unseed_prod_" + b);
            ComponentStackKey seed = PlanningTestSupport.item("test:unseed_seed_" + b);
            targetInputs.add(PlanningTestSupport.slot(prod, 1L));

            // Expensive valid route
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:unseed_real_" + b,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 12L)),
                    List.of(PlanningTestSupport.out(prod, 1L))
                )
            );
            if (b < 2) {
                // Cheap unseedable input-seed cycle: 1 seed + 1 iron -> 2 seed + 1 prod (no external source for seed)
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "test:unseed_input_cycle_" + b,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(seed, 1L), PlanningTestSupport.slot(iron, 1L)),
                        List.of(PlanningTestSupport.out(seed, 2L), PlanningTestSupport.out(prod, 1L))
                    )
                );
            } else {
                // Cheap unseedable catalyst-seed cycle: catalyst(seed) + 1 iron -> 1 seed + 1 prod
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "test:unseed_cat_cycle_" + b,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(iron, 1L), PlanningTestSupport.durabilityCatalyst(seed, 0, 0)),
                        List.of(PlanningTestSupport.out(seed, 1L), PlanningTestSupport.out(prod, 1L))
                    )
                );
            }
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:multi_unseedable_star_recipe",
                List.of("minecraft:crafting_table"),
                targetInputs,
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );
        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);

        assertEquals(PlanningStatus.feasible, res.status(), "All unseedable cycles must be cut cleanly");
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void batchedMachineProvisioningRetriesDupeCutWithoutDegrading() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey target = PlanningTestSupport.item("test:multi_mach_dupe_target");

        List<RawRecipeRecord> records = new ArrayList<>();
        List<RawIngredientSlot> targetInputs = new ArrayList<>();

        // 6 distinct unowned machines; their shared crafting component has a competing dupe loop.
        ComponentStackKey frame = PlanningTestSupport.item("test:shared_frame");
        ComponentStackKey dupeA = PlanningTestSupport.item("test:mach_dupe_a");
        ComponentStackKey dupeB = PlanningTestSupport.item("test:mach_dupe_b");
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:shared_frame_real",
                List.of(),
                List.of(PlanningTestSupport.slot(iron, 4L)),
                List.of(PlanningTestSupport.out(frame, 1L))
            )
        );
        // Expensive real entry into dupeA so Horn-SAT considers the dupe loop reachable
        // and the machine sub-LP actively selects the dupe loop on machCut=0 before cutting it.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mach_dupe_seed_expensive",
                List.of(),
                List.of(PlanningTestSupport.slot(iron, 100L)),
                List.of(PlanningTestSupport.out(dupeA, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mach_dupe_1",
                List.of(),
                List.of(PlanningTestSupport.slot(dupeA, 1L)),
                List.of(PlanningTestSupport.out(dupeB, 2L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mach_dupe_2",
                List.of(),
                List.of(PlanningTestSupport.slot(dupeB, 1L)),
                List.of(PlanningTestSupport.out(dupeA, 1L), PlanningTestSupport.out(frame, 1L))
            )
        );

        for (int i = 0; i < 6; i++) {
            String machId = "test:custom_machine_" + i;
            ComponentStackKey machItem = PlanningTestSupport.item(machId);
            ComponentStackKey part = PlanningTestSupport.item("test:mach_part_" + i);
            targetInputs.add(PlanningTestSupport.slot(part, 1L));

            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:craft_mach_" + i,
                    List.of(),
                    List.of(PlanningTestSupport.slot(frame, 1L), PlanningTestSupport.slot(stone, 2L)),
                    List.of(PlanningTestSupport.out(machItem, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "test:sys_" + i,
                    "test:make_part_" + i,
                    List.of(machId),
                    List.of(PlanningTestSupport.slot(stone, 1L)),
                    List.of(PlanningTestSupport.out(part, 1L))
                )
            );
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:multi_mach_dupe_target_recipe",
                List.of(),
                targetInputs,
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron, stone),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        InventorySnapshot inv = new InventorySnapshot(
            new StockLedger(Map.of(iron, 64L, stone, 64L)),
            StockLedger.empty
        );
        PlanningBudget singlePlanBudget = new PlanningBudget(
            Duration.ofMillis(4_000),
            Duration.ofMillis(10_000),
            10_000,
            20_000,
            1,
            5,
            true,
            true
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                inv,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            singlePlanBudget
        );
        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);

        assertEquals(PlanningStatus.feasible, res.status());
        assertFalse(res.paretoPlans().isEmpty());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid());
        List<ProvisionMachineStep> provisions = plan.steps().stream()
                .filter(ProvisionMachineStep.class::isInstance)
                .map(ProvisionMachineStep.class::cast)
                .toList();
        assertEquals(6, provisions.size(), "All 6 unowned machines must be provisioned");
        assertEquals(
            6L,
            provisions.stream().filter(ProvisionMachineStep::craftedByPredecessorSteps).count(),
            () -> "Batched machine sub-LP must cut the dupe and craft all 6 machines instead of demoting them; steps=" + plan.steps()
        );
    }

    @Test
    void batchedCatalystBootstrapHandlesDependentCatalystAndMultiDupeSubCone() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey target = PlanningTestSupport.item("test:multi_cat_target");

        List<RawRecipeRecord> records = new ArrayList<>();
        List<RawIngredientSlot> targetInputs = new ArrayList<>();

        // 5 independent craftable catalysts, where cat_0's sub-cone has 4 competing dupe loops
        // (exceeding the old catCut < 3 limit that falsely blacklisted craftable catalysts).
        ComponentStackKey cat0 = PlanningTestSupport.item("test:cat_0");
        ComponentStackKey cat0Core = PlanningTestSupport.item("test:cat_0_core");
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cat_0_core_real",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 8L)),
                List.of(PlanningTestSupport.out(cat0Core, 1L))
            )
        );
        for (int d = 0; d < 4; d++) {
            ComponentStackKey da = PlanningTestSupport.item("test:cat_dupe_a_" + d);
            ComponentStackKey db = PlanningTestSupport.item("test:cat_dupe_b_" + d);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:cat_dupe_1_" + d,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(da, 1L)),
                    List.of(PlanningTestSupport.out(db, 2L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:cat_dupe_2_" + d,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(db, 1L)),
                    List.of(PlanningTestSupport.out(da, 1L), PlanningTestSupport.out(cat0Core, 1L))
                )
            );
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_cat_0",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(cat0Core, 1L)),
                List.of(PlanningTestSupport.out(cat0, 1L))
            )
        );

        for (int i = 0; i < 5; i++) {
            ComponentStackKey cat = PlanningTestSupport.item("test:cat_" + i);
            ComponentStackKey prod = PlanningTestSupport.item("test:cat_prod_" + i);
            targetInputs.add(PlanningTestSupport.slot(prod, 1L));
            if (i > 0) {
                records.add(
                    PlanningTestSupport.rec(
                        "minecraft:crafting",
                        "test:craft_cat_" + i,
                        List.of("minecraft:crafting_table"),
                        List.of(PlanningTestSupport.slot(iron, 2L)),
                        List.of(PlanningTestSupport.out(cat, 1L))
                    )
                );
            }
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:use_cat_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(iron, 1L), PlanningTestSupport.durabilityCatalyst(cat, 0, 0)),
                    List.of(PlanningTestSupport.out(prod, 1L))
                )
            );
        }

        // Dependent catalyst: cat_dep requires cat_0 as a catalyst to be crafted.
        ComponentStackKey catDep = PlanningTestSupport.item("test:cat_dep");
        ComponentStackKey prodDep = PlanningTestSupport.item("test:cat_prod_dep");
        targetInputs.add(PlanningTestSupport.slot(prodDep, 1L));
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_cat_dep",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 2L), PlanningTestSupport.durabilityCatalyst(cat0, 0, 0)),
                List.of(PlanningTestSupport.out(catDep, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:use_cat_dep",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 1L), PlanningTestSupport.durabilityCatalyst(catDep, 0, 0)),
                List.of(PlanningTestSupport.out(prodDep, 1L))
            )
        );

        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:multi_cat_target_recipe",
                List.of("minecraft:crafting_table"),
                targetInputs,
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        PlanningResult res = PlanningTestSupport.plan(
            graph,
            target,
            1L,
            InventorySnapshot.empty,
            PlanningTestSupport.fac(PlanningTestSupport.ownedCraftingTable()),
            List.of()
        );

        assertEquals(PlanningStatus.feasible, res.status(), "Independent + dependent catalysts with >3 dupes must succeed");
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void cyclicByproductProducerDoesNotTriggerNegativeStockInFinalizePlan() {
        ComponentStackKey silverOre = PlanningTestSupport.item("test:raw_silver");
        ComponentStackKey leadOre = PlanningTestSupport.item("test:raw_lead");
        ComponentStackKey silverDust = PlanningTestSupport.item("test:silver_dust");
        ComponentStackKey leadDust = PlanningTestSupport.item("test:lead_dust");
        ComponentStackKey alloy = PlanningTestSupport.item("test:lead_alloy");
        ComponentStackKey target = PlanningTestSupport.item("test:byproduct_target");
        String crusherId = "test:lead_crusher";
        ComponentStackKey crusherItem = PlanningTestSupport.item(crusherId);

        List<RawRecipeRecord> records = List.of(
            // Unowned crusher requires alloy (which consumes 10 lead_dust) -> creates a machine/material cycle
            // if Priority 2 naively drops the byproduct edge raw_silver -> lead_dust.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_lead_crusher",
                List.of(),
                List.of(PlanningTestSupport.slot(alloy, 1L)),
                List.of(PlanningTestSupport.out(crusherItem, 1L))
            ),
            // Primary byproduct route: 1 raw_silver -> 1 silver_dust + 5 lead_dust (needs crusher)
            PlanningTestSupport.rec(
                "test:crushing",
                "test:crush_silver_byproduct",
                List.of(crusherId),
                List.of(PlanningTestSupport.slot(silverOre, 1L)),
                List.of(PlanningTestSupport.out(silverDust, 1L), PlanningTestSupport.out(leadDust, 5L))
            ),
            // Small direct producer of lead_dust (1 raw_lead -> 1 lead_dust)
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:hand_crush_lead",
                List.of(),
                List.of(PlanningTestSupport.slot(leadOre, 1L)),
                List.of(PlanningTestSupport.out(leadDust, 1L))
            ),
            // Alloy needs 10 lead_dust
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_lead_alloy",
                List.of(),
                List.of(PlanningTestSupport.slot(leadDust, 10L)),
                List.of(PlanningTestSupport.out(alloy, 1L))
            ),
            // Final target needs 2 silver_dust (producing 10 lead_dust as byproduct) + 1 alloy (consuming 10 lead_dust)
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_byproduct_target",
                List.of(),
                List.of(PlanningTestSupport.slot(silverDust, 2L), PlanningTestSupport.slot(alloy, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(silverOre, leadOre),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan, unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), () -> "Plan must pass strict FIFO verification: " + plan.certificate().violations());
    }

    @Test
    void unseedableCyclicSccDoesNotBlacklistIndependentlyBootstrappableCatalyst() {
        ComponentStackKey iron = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey stone = PlanningTestSupport.item("minecraft:cobblestone");
        ComponentStackKey goodCat = PlanningTestSupport.item("test:good_goo_catalyst");
        ComponentStackKey deadA = PlanningTestSupport.item("test:dead_blood_a");
        ComponentStackKey deadB = PlanningTestSupport.item("test:dead_blood_b");
        ComponentStackKey rareOre = PlanningTestSupport.item("test:rare_goo_ore");
        ComponentStackKey target = PlanningTestSupport.item("test:goo_cat_target");

        List<RawRecipeRecord> records = List.of(
            // goodCat is genuinely craftable from iron (independent of the dead cycle).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_good_goo_cat",
                List.of(),
                List.of(PlanningTestSupport.slot(iron, 4L)),
                List.of(PlanningTestSupport.out(goodCat, 1L))
            ),
            // Valid route to rareOre & target requires goodCat as a non-consumed catalyst.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:valid_goo_spread",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(stone, 8L),
                    PlanningTestSupport.durabilityCatalyst(goodCat, 1, 0)
                ),
                List.of(PlanningTestSupport.out(rareOre, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_goo_target_valid",
                List.of(),
                List.of(PlanningTestSupport.slot(rareOre, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            ),
            // Cheaper unseedable cycle that ALSO requires goodCat as a catalyst:
            // cutting this cycle must NOT blacklist goodCat globally.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:dead_goo_cyc_1",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(deadA, 1L),
                    PlanningTestSupport.durabilityCatalyst(goodCat, 1, 0)
                ),
                List.of(PlanningTestSupport.out(deadB, 2L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:dead_goo_cyc_2",
                List.of(),
                List.of(PlanningTestSupport.slot(deadB, 1L)),
                List.of(PlanningTestSupport.out(deadA, 1L), PlanningTestSupport.out(rareOre, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron, stone),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "goodCat must not be blacklisted; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void crossSubsolveCatalystAndMachinePhasesDoNotCreateSpuriousMaterialCycle() {
        ComponentStackKey rawOre = PlanningTestSupport.item("test:raw_lead_ore");
        ComponentStackKey rawDust = PlanningTestSupport.item("test:raw_lead_dust_source");
        ComponentStackKey ingot = PlanningTestSupport.item("test:lead_ingot");
        ComponentStackKey dust = PlanningTestSupport.item("test:lead_dust");
        ComponentStackKey machineItem = PlanningTestSupport.item("test:crusher_machine");
        ComponentStackKey catA = PlanningTestSupport.item("test:catalyst_alpha");
        ComponentStackKey catB = PlanningTestSupport.item("test:catalyst_beta");
        ComponentStackKey target = PlanningTestSupport.item("test:phase_isolated_target");

        List<RawRecipeRecord> records = List.of(
            // Reversible pair: ingot <-> dust, plus raw sources into each.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:smelt_raw_to_ingot",
                List.of(),
                List.of(PlanningTestSupport.slot(rawOre, 1L)),
                List.of(PlanningTestSupport.out(ingot, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:grind_raw_to_dust",
                List.of(),
                List.of(PlanningTestSupport.slot(rawDust, 1L)),
                List.of(PlanningTestSupport.out(dust, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:ingot_to_dust",
                List.of(),
                List.of(PlanningTestSupport.slot(ingot, 1L)),
                List.of(PlanningTestSupport.out(dust, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:dust_to_ingot",
                List.of(),
                List.of(PlanningTestSupport.slot(dust, 1L)),
                List.of(PlanningTestSupport.out(ingot, 1L))
            ),
            // Machine provisioning sub-LP crafts crusherMachine from ingot (and requires catB).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_crusher_machine",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(ingot, 2L),
                    PlanningTestSupport.durabilityCatalyst(catB, 1, 0)
                ),
                List.of(PlanningTestSupport.out(machineItem, 1L))
            ),
            // catB crafted from dust (sibling catalyst phase).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_cat_beta",
                List.of(),
                List.of(PlanningTestSupport.slot(dust, 2L)),
                List.of(PlanningTestSupport.out(catB, 1L))
            ),
            // catA crafted in crusherMachine (unowned!) using ingot (produced inside catA's sub-LP).
            PlanningTestSupport.rec(
                "test:crushing",
                "test:craft_cat_alpha",
                List.of("test:crusher_machine"),
                List.of(PlanningTestSupport.slot(ingot, 2L)),
                List.of(PlanningTestSupport.out(catA, 1L))
            ),
            // Main LP target needs catA (catalyst), dust, and ingot.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_phase_isolated_target",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(dust, 3L),
                    PlanningTestSupport.slot(ingot, 3L),
                    PlanningTestSupport.durabilityCatalyst(catA, 1, 0)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(rawOre, rawDust),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan without SCHEDULER_CYCLE; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), () -> "Plan must pass strict FIFO verification: " + plan.certificate().violations());
    }

    @Test
    void manyDistinctByproductMultiProducerCyclesBreakInBatchWithoutHittingDetachLimit() {
        ComponentStackKey base = PlanningTestSupport.item("test:batch_base");
        ComponentStackKey target = PlanningTestSupport.item("test:batch_final_target");
        List<RawRecipeRecord> records = new ArrayList<>();
        List<RawIngredientSlot> finalInputs = new ArrayList<>();

        // Create 80 independent pairs where stepA produces byproduct_i and consumes mid_i,
        // while stepB consumes byproduct_i (already supplied externally/by stepC) and produces mid_i.
        // Without per-(sccId, resU) batch breaking in Priority 2, 80 pairs exceed maxDetachAttempts=64.
        for (int i = 0; i < 80; i++) {
            ComponentStackKey byp = PlanningTestSupport.item("test:batch_byp_" + i);
            ComponentStackKey mid = PlanningTestSupport.item("test:batch_mid_" + i);
            ComponentStackKey out = PlanningTestSupport.item("test:batch_out_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:batch_seed_byp_" + i,
                    List.of(),
                    List.of(PlanningTestSupport.slot(base, 1L)),
                    List.of(PlanningTestSupport.out(byp, 2L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:batch_step_b_" + i,
                    List.of(),
                    List.of(PlanningTestSupport.slot(byp, 1L)),
                    List.of(PlanningTestSupport.out(mid, 1L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:batch_step_a_" + i,
                    List.of(),
                    List.of(PlanningTestSupport.slot(mid, 1L)),
                    List.of(PlanningTestSupport.out(out, 1L), PlanningTestSupport.out(byp, 1L))
                )
            );
            finalInputs.add(PlanningTestSupport.slot(out, 1L));
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:batch_craft_final",
                List.of(),
                finalInputs,
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan without SCHEDULER_DETACH_LIMIT; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void downstreamMainLpCatalystProducerBreaksCycleViaPrePhaseBootstrap() {
        ComponentStackKey base = PlanningTestSupport.item("test:cyc_cat_base");
        ComponentStackKey mid = PlanningTestSupport.item("test:cyc_cat_mid");
        ComponentStackKey cat = PlanningTestSupport.item("test:cyc_cat_tool");
        ComponentStackKey target = PlanningTestSupport.item("test:cyc_cat_target");

        List<RawRecipeRecord> records = List.of(
            // Step C needs cat as a catalyst to produce mid.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cyc_step_c",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(cat, 1, 0)
                ),
                List.of(PlanningTestSupport.out(mid, 1L))
            ),
            // Downstream step P consumes mid and produces target + cat as a byproduct.
            // Because P is in phase 0 and produces cat, netAvailableForCatalyst sees cat >= 1
            // and skips initial catalyst bootstrap; Priority 2b must detect the P -> C -> P cycle
            // and bootstrap cat via the independent base -> cat recipe into a pre-phase.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cyc_step_p_downstream",
                List.of(),
                List.of(PlanningTestSupport.slot(mid, 1L)),
                List.of(PlanningTestSupport.out(target, 1L), PlanningTestSupport.out(cat, 1L))
            ),
            // Expensive independent bootstrap route for cat (not chosen by main LP when P outputs cat).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cyc_bootstrap_cat",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 16L)),
                List.of(PlanningTestSupport.out(cat, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan via cyclic catalyst repair; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void siblingPhaseExportDoesNotCreateSpuriousIngredientBackEdge() {
        ComponentStackKey base = PlanningTestSupport.item("test:sib_base");
        ComponentStackKey dust = PlanningTestSupport.item("test:sib_dust");
        ComponentStackKey crystal = PlanningTestSupport.item("test:sib_crystal");
        ComponentStackKey target = PlanningTestSupport.item("test:sib_target");

        List<RawRecipeRecord> records = List.of(
            // Self-contained route for dust (used inside crystal's bootstrap phase).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:sib_base_to_dust",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 4L)),
                List.of(PlanningTestSupport.out(dust, 1L))
            ),
            // Crystal bootstrap: consumes dust as a normal ingredient, exports crystal.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:sib_dust_to_crystal",
                List.of(),
                List.of(PlanningTestSupport.slot(dust, 1L)),
                List.of(PlanningTestSupport.out(crystal, 1L))
            ),
            // Cheap dust extraction using crystal as a catalyst (exports dust when dust is bootstrapped as catalyst).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:sib_extract_dust_with_crystal",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(crystal, 1, 0)
                ),
                List.of(PlanningTestSupport.out(dust, 1L))
            ),
            // Target uses both crystal and dust as catalysts so both are bootstrapped into sibling phases.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:sib_final_target",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(crystal, 1, 0),
                    PlanningTestSupport.durabilityCatalyst(dust, 1, 0)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan without sibling phase cycle; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void globallyUnreachableSelfConservingSeedBatchCutsAllVariantsInSingleRound() {
        ComponentStackKey base = PlanningTestSupport.item("test:self_seed_base");
        ComponentStackKey ghostSeed = PlanningTestSupport.item("test:self_seed_unobtainable");
        ComponentStackKey ore = PlanningTestSupport.item("test:self_seed_ore");
        ComponentStackKey target = PlanningTestSupport.item("test:self_seed_target");

        List<RawRecipeRecord> records = new ArrayList<>();
        // 30 distinct cheap self-conserving seed recipes (exceeds maxOuterCuts = 24 if cut one-by-one).
        // Because ghostSeed has no reachable producer from 0 stock, all 30 must be batch-cut in 1 round.
        for (int i = 0; i < 30; i++) {
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:self_seed_variant_" + i,
                    List.of(),
                    List.of(
                        PlanningTestSupport.slot(ghostSeed, 1L),
                        PlanningTestSupport.slot(base, 1L)
                    ),
                    List.of(
                        PlanningTestSupport.out(ghostSeed, 1L),
                        PlanningTestSupport.out(ore, 10L)
                    )
                )
            );
        }
        // Legitimate expensive fallback route for ore.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:self_seed_legit_ore",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 20L)),
                List.of(PlanningTestSupport.out(ore, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:self_seed_final",
                List.of(),
                List.of(PlanningTestSupport.slot(ore, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected all 30 unseedable self-conserving variants batch-cut; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void secondaryCatalystBootstrapBlocksAncestorExportedCatalystsToAvoidMutualCycle() {
        ComponentStackKey base = PlanningTestSupport.item("test:mut_cat_base");
        ComponentStackKey catA = PlanningTestSupport.item("test:mut_cat_a");
        ComponentStackKey catB = PlanningTestSupport.item("test:mut_cat_b");
        ComponentStackKey target = PlanningTestSupport.item("test:mut_cat_target");

        List<RawRecipeRecord> records = List.of(
            // Main target needs catA as a catalyst.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mut_final",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(catA, 1, 0)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            ),
            // Phase 1 bootstraps catA using catB as a catalyst.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mut_make_cat_a",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(catB, 1, 0)
                ),
                List.of(PlanningTestSupport.out(catA, 1L))
            ),
            // Cheap cyclic trap for catB using catA as a catalyst: must be blocked because phase 1
            // (exporting catA) already depends on catB.
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mut_make_cat_b_cheap_cyclic",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    PlanningTestSupport.durabilityCatalyst(catA, 1, 0)
                ),
                List.of(PlanningTestSupport.out(catB, 1L))
            ),
            // Expensive independent route for catB (no catalyst cycle).
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mut_make_cat_b_indep",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 16L)),
                List.of(PlanningTestSupport.out(catB, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected feasible plan without mutual catalyst deadlock; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void unbootstrappableCatalystSlotBatchBlocksAllSiblingCandidatesInSingleRound() {
        ComponentStackKey base = PlanningTestSupport.item("test:cat_tag_base");
        ComponentStackKey mid = PlanningTestSupport.item("test:cat_tag_mid");
        ComponentStackKey target = PlanningTestSupport.item("test:cat_tag_target");

        List<ComponentStackKey> ghostCats = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ghostCats.add(PlanningTestSupport.item("test:cat_tag_ghost_" + i));
        }

        List<RawRecipeRecord> records = new ArrayList<>();
        // Self-looping cycle using a 30-candidate catalyst slot where none of the 30 catalysts
        // have an independent producer (exceeds maxOuterCuts = 24 if blocked one-by-one).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cat_tag_cycle_a",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    new RawIngredientSlot(Optional.empty(), ghostCats, 0L, SlotMatchMode.identity, 1, 0)
                ),
                List.of(PlanningTestSupport.out(mid, 4L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cat_tag_cycle_b",
                List.of(),
                List.of(PlanningTestSupport.slot(mid, 1L)),
                List.of(PlanningTestSupport.out(ghostCats.get(0), 1L))
            )
        );
        // Legitimate expensive fallback for mid.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cat_tag_legit_mid",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 20L)),
                List.of(PlanningTestSupport.out(mid, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cat_tag_final",
                List.of(),
                List.of(PlanningTestSupport.slot(mid, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected all 30 unbootstrappable catalyst candidates blocked in 1 round; unmet=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void crossPhaseOpposingReversiblePackingCancelsWithoutRoundTrip() {
        ComponentStackKey rawOre = PlanningTestSupport.item("test:raw_metal");
        ComponentStackKey ingot = PlanningTestSupport.item("test:metal_ingot");
        ComponentStackKey block = PlanningTestSupport.item("test:metal_block");
        ComponentStackKey pressItem = PlanningTestSupport.item("test:special_press");
        ComponentStackKey target = PlanningTestSupport.item("test:pressed_widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:pack_metal_block",
                    List.of(),
                    List.of(PlanningTestSupport.slot(ingot, 9L)),
                    List.of(PlanningTestSupport.out(block, 1L))
                ),
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:unpack_metal_block",
                    List.of(),
                    List.of(PlanningTestSupport.slot(block, 1L)),
                    List.of(PlanningTestSupport.out(ingot, 9L))
                ),
                PlanningTestSupport.rec(
                    "minecraft:smelting",
                    "test:smelt_metal",
                    List.of(),
                    List.of(PlanningTestSupport.slot(rawOre, 1L)),
                    List.of(PlanningTestSupport.out(ingot, 1L))
                ),
                // Unowned machine requires 1 metal_block to craft.
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:craft_special_press",
                    List.of(),
                    List.of(PlanningTestSupport.slot(block, 1L)),
                    List.of(PlanningTestSupport.out(pressItem, 1L))
                ),
                // Target requires 9 ingots AND the unowned special_press machine.
                PlanningTestSupport.rec(
                    "test:pressing",
                    "test:press_widget",
                    List.of("test:special_press"),
                    List.of(PlanningTestSupport.slot(ingot, 9L)),
                    List.of(PlanningTestSupport.out(target, 1L))
                )
            )
        );

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(rawOre),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        // Stock has 1 metal_block: main phase unpacks it into 9 ingots, then machine provisioning
        // sub-phase packs crafted ingots back into 1 metal_block unless cancelled across phases.
        InventorySnapshot inv = new InventorySnapshot(new StockLedger(Map.of(block, 1L)), StockLedger.empty);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                inv,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected cross-phase round-trip cancellation; diag=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), () -> "Expected valid certificate without ERR_ROUND_TRIP: " + plan.certificate().violations());
    }

    @Test
    void unseedableSelfAmplifyingSeedFamilyBatchCutsInSingleRound() {
        ComponentStackKey base = PlanningTestSupport.item("test:base_gravel");
        ComponentStackKey seed = PlanningTestSupport.item("test:ghost_resonator");
        ComponentStackKey legitOre = PlanningTestSupport.item("test:legit_ore");
        ComponentStackKey target = PlanningTestSupport.item("test:star_core");

        List<RawRecipeRecord> records = new ArrayList<>();
        List<ComponentStackKey> oreChoices = new ArrayList<>();
        // 30 sibling self-amplifying recipes (1 seed + 1 base -> 2 seed + 4 ore_i), exceeding maxOuterCuts = 24
        // if cut one-by-one. IndexedRecipeGraph nets input/output of seed into selfAmplifyingSeedsOf.
        for (int i = 0; i < 30; i++) {
            ComponentStackKey oreI = PlanningTestSupport.item("test:amp_ore_" + i);
            oreChoices.add(oreI);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:gravel_amp_" + i,
                    List.of(),
                    List.of(
                        PlanningTestSupport.slot(seed, 1L),
                        PlanningTestSupport.slot(base, 1L)
                    ),
                    List.of(
                        PlanningTestSupport.out(seed, 2L),
                        PlanningTestSupport.out(oreI, 4L)
                    )
                )
            );
        }
        oreChoices.add(legitOre);
        // Legitimate expensive fallback.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:legit_ore_craft",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 25L)),
                List.of(PlanningTestSupport.out(legitOre, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_star_core",
                List.of(),
                List.of(new RawIngredientSlot(Optional.empty(), oreChoices, 2L, SlotMatchMode.identity, 0, 0)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected all 30 self-amplifying recipes batch-cut in 1 round; diag=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void multiCandidateUnbootstrappableCatalystCycleBatchBlocksInSingleRound() {
        ComponentStackKey base = PlanningTestSupport.item("test:mcat_base");
        ComponentStackKey shard = PlanningTestSupport.item("test:mcat_shard");
        ComponentStackKey resA = PlanningTestSupport.item("test:mcat_resonator_a");
        ComponentStackKey resB = PlanningTestSupport.item("test:mcat_resonator_b");
        ComponentStackKey target = PlanningTestSupport.item("test:mcat_target");

        List<RawRecipeRecord> records = new ArrayList<>();
        // 30 cheap sibling recipes sharing a multi-candidate catalyst slot [resA, resB] that output shard.
        // Without catalyst-slot reachability in Horn-SAT, blocking only resA leaves resB unblocked so
        // Horn-SAT falsely fires these recipes, causing 1-by-1 cuts that exhaust maxOuterCuts = 24.
        for (int i = 0; i < 30; i++) {
            ComponentStackKey gravelI = PlanningTestSupport.item("test:mcat_gravel_" + i);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:mcat_extract_" + i,
                    List.of(),
                    List.of(
                        PlanningTestSupport.slot(base, 1L),
                        new RawIngredientSlot(Optional.empty(), List.of(resA, resB), 0L, SlotMatchMode.identity, 1, 0)
                    ),
                    List.of(
                        PlanningTestSupport.out(shard, 4L),
                        PlanningTestSupport.out(gravelI, 1L)
                    )
                )
            );
        }
        // resA requires shard; resB requires resA (mutually unbootstrappable cycle).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mcat_craft_res_a",
                List.of(),
                List.of(PlanningTestSupport.slot(shard, 1L)),
                List.of(PlanningTestSupport.out(resA, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mcat_craft_res_b",
                List.of(),
                List.of(PlanningTestSupport.slot(resA, 1L)),
                List.of(PlanningTestSupport.out(resB, 1L))
            )
        );
        // Expensive legitimate fallback that produces target directly from base without resonators.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mcat_fallback_target",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 40L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );
        // Cheap target route using shard (which lures LP into the 30 resonator recipes first).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:mcat_cheap_target",
                List.of(),
                List.of(PlanningTestSupport.slot(shard, 2L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "Expected multi-candidate cyclic catalysts batch-blocked in 1 round; diag=" + res.diagnostics());
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void catalystSubLpDupeExhaustionRetriesOuterCutInsteadOfPerpetualMotionBlocked() {
        ComponentStackKey base = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey target = PlanningTestSupport.item("test:cdupe_target");
        ComponentStackKey cat = PlanningTestSupport.item("test:cdupe_cat");
        ComponentStackKey core = PlanningTestSupport.item("test:cdupe_core");

        List<RawRecipeRecord> records = new ArrayList<>();
        // Legitimate fallback for core (expensive so the LP tries the 6 dupe loops first).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cdupe_core_real",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 64L)),
                List.of(PlanningTestSupport.out(core, 1L))
            )
        );
        // 6 independent dupe loops producing core (exceeds bootstrapCatalystDeficit maxCatCuts = 4,
        // forcing catalystDiscoveredDupes to be returned to UnifiedConePlanner while already recorded
        // in subLpCache.knownDupeRecipes).
        for (int d = 0; d < 6; d++) {
            ComponentStackKey da = PlanningTestSupport.item("test:cdupe_a_" + d);
            ComponentStackKey db = PlanningTestSupport.item("test:cdupe_b_" + d);
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:cdupe_loop1_" + d,
                    List.of(),
                    List.of(PlanningTestSupport.slot(da, 1L)),
                    List.of(PlanningTestSupport.out(db, 2L))
                )
            );
            records.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting",
                    "test:cdupe_loop2_" + d,
                    List.of(),
                    List.of(PlanningTestSupport.slot(db, 1L)),
                    List.of(PlanningTestSupport.out(da, 1L), PlanningTestSupport.out(core, 1L))
                )
            );
        }
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cdupe_craft_cat",
                List.of(),
                List.of(PlanningTestSupport.slot(core, 1L)),
                List.of(PlanningTestSupport.out(cat, 1L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:cdupe_craft_target",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    new RawIngredientSlot(Optional.empty(), List.of(cat), 0L, SlotMatchMode.identity, 1, 0)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Expected outer cut loop to retry after catalyst sub-LP dupe exhaustion; diag=" + res.diagnostics()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }

    @Test
    void catalystBootstrapRetriesWhenSubLpHitsUnbootstrappableSubCatalyst() {
        ComponentStackKey base = PlanningTestSupport.item("minecraft:iron_ingot");
        ComponentStackKey target = PlanningTestSupport.item("test:subcat_target");
        ComponentStackKey outerCat = PlanningTestSupport.item("test:subcat_outer");
        ComponentStackKey badSubCat = PlanningTestSupport.item("test:subcat_bad_orb");
        ComponentStackKey badShard = PlanningTestSupport.item("test:subcat_bad_shard");

        List<RawRecipeRecord> records = new ArrayList<>();
        // Unbootstrappable cyclic sub-catalyst: badShard requires badSubCat as catalyst, and badSubCat requires badShard.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:subcat_make_shard",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    new RawIngredientSlot(Optional.empty(), List.of(badSubCat), 0L, SlotMatchMode.identity, 1, 0)
                ),
                List.of(PlanningTestSupport.out(badShard, 2L))
            )
        );
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:subcat_make_bad_orb",
                List.of(),
                List.of(PlanningTestSupport.slot(badShard, 1L)),
                List.of(PlanningTestSupport.out(badSubCat, 1L))
            )
        );
        // Cheap route for outerCat that uses badShard (luring outerCat's sub-LP into badSubCat's cycle).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:subcat_outer_cheap",
                List.of(),
                List.of(PlanningTestSupport.slot(badShard, 1L)),
                List.of(PlanningTestSupport.out(outerCat, 1L))
            )
        );
        // Valid fallback route for outerCat directly from base materials.
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:subcat_outer_real",
                List.of(),
                List.of(PlanningTestSupport.slot(base, 16L)),
                List.of(PlanningTestSupport.out(outerCat, 1L))
            )
        );
        // Target requires outerCat as catalyst (with no alternate target recipe).
        records.add(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:subcat_make_target",
                List.of(),
                List.of(
                    PlanningTestSupport.slot(base, 1L),
                    new RawIngredientSlot(Optional.empty(), List.of(outerCat), 0L, SlotMatchMode.identity, 1, 0)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(records);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(base),
            List.of()
        );
        var guidance = DefaultHumanGuidanceView.of(List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, guidance, false);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            PlanningTestSupport.generousBudget()
        );

        PlanningResult res = new DefaultPlanningService(graph).planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Expected outer catalyst bootstrap to retry without badSubCat instead of banning outerCat; diag=" + res.diagnostics()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(res.paretoPlans().get(0).certificate().valid());
    }
}
