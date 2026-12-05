package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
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
}
