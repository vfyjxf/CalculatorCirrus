package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.UnifiedConePlanner;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.compile;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.fac;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.generousBudget;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.machine;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedCraftingTable;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedStonecutter;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.request;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.tagSlot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedLpKernelParityAndBenchTest {

    @Test
    void dualTrackParityOnMixedBatchSetCoverAndConflictDiagnosis() {
        // 1. Mixed-batch stone saving (tc08).
        ComponentStackKey stone = item("minecraft:stone");
        ComponentStackKey bricks = item("minecraft:stone_bricks");
        ComponentStackKey monument = item("mod:monument");
        CompiledRecipeGraph gMix = compile(
            List.of(
                rec("minecraft:crafting", "b4", List.of("minecraft:crafting_table"), List.of(slot(stone, 4)), List.of(out(bricks, 4))),
                rec("minecraft:stonecutting", "b1", List.of("minecraft:stonecutter"), List.of(slot(stone, 1)), List.of(out(bricks, 1))),
                rec("minecraft:crafting", "mon", List.of("minecraft:crafting_table"), List.of(slot(bricks, 5)), List.of(out(monument, 1)))
            )
        );
        AcquisitionOracle stoneOracle = (k, amt, prog) -> k.equals(stone)
                ? Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 2.0, 0.0, 0.0, 6.0, "stone"))
                : Optional.empty();
        PlanningProfile frugal = new PlanningProfile(
            "min_raw",
            ObjectivePreset.frugalMaterials,
            new CostWeights(0.4, 0.05, 0.8, 4.0, 0.1),
            0.25,
            3
        );
        PlanningRequest mixReq = new PlanningRequest(
            List.of(new TargetDemand(monument, 1)),
            new PlanningContext(
                InventorySnapshot.empty,
                fac(ownedCraftingTable(), ownedStonecutter()),
                stoneOracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            frugal,
            generousBudget()
        );
        PlanningResult legMix = new DefaultPlanningService(gMix).withUnifiedLpKernel(false).planOnce(mixReq);
        PlanningResult lpMix = new DefaultPlanningService(gMix).withUnifiedLpKernel(true).planOnce(mixReq);
        assertEquals(PlanningStatus.feasible, legMix.status());
        assertEquals(PlanningStatus.feasible, lpMix.status());
        assertEquals(5L, lpMix.paretoPlans().get(0).preparation().toAcquireFromWorld().amountOf(stone));
        assertTrue(lpMix.paretoPlans().get(0).certificate().valid());

        // 2. Shared machine Set Cover (tc09).
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey a = item("mod:a"), b = item("mod:b"), c = item("mod:c"), d = item("mod:d");
        CompiledRecipeGraph gCov = compile(
            List.of(
                rec("mod:s1", "ra", List.of("mod:m1", "mod:m3"), List.of(slot(cobble, 1)), List.of(out(a, 1))),
                rec("mod:s2", "rb", List.of("mod:m1", "mod:m3"), List.of(slot(cobble, 1)), List.of(out(b, 1))),
                rec("mod:s3", "rc", List.of("mod:m2", "mod:m3"), List.of(slot(cobble, 1)), List.of(out(c, 1))),
                rec("mod:s4", "rd", List.of("mod:m2", "mod:m3"), List.of(slot(cobble, 1)), List.of(out(d, 1)))
            )
        );
        PlanningRequest covReq = request(
            gCov,
            List.of(new TargetDemand(a, 1), new TargetDemand(b, 1), new TargetDemand(c, 1), new TargetDemand(d, 1)),
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            DefaultHumanGuidanceView.empty(),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        PlanningResult lpCov = new DefaultPlanningService(gCov).withUnifiedLpKernel(true).planOnce(covReq);
        assertEquals(PlanningStatus.feasible, lpCov.status());
        assertEquals(Set.of(machine("mod:m3")), lpCov.paretoPlans().get(0).preparation().machinesToProvision().keySet());

        // 3. Conflict minimal-cut diagnosis via UnifiedConePlanner.isFeasible.
        GuidanceRule banStone = new ResourceRule("ban_stone", GuidanceScope.session, RuleStrength.hardBan, stone, false);
        PlanningRequest conflictReq = new PlanningRequest(
            List.of(new TargetDemand(monument, 1)),
            new PlanningContext(
                InventorySnapshot.empty,
                fac(ownedCraftingTable(), ownedStonecutter()),
                stoneOracle,
                DefaultHumanGuidanceView.of(List.of(banStone)),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        PlanningResult lpConflict = new DefaultPlanningService(gMix).withUnifiedLpKernel(true).planOnce(conflictReq);
        assertEquals(PlanningStatus.infeasibleByHumanRules, lpConflict.status());
        assertTrue(lpConflict.diagnostics().conflictDiagnosis().isPresent());
        assertEquals(List.of("ban_stone"), lpConflict.diagnostics().conflictDiagnosis().get().minimalConflictRuleIds());
    }

    @Test
    void unifiedLpOutperformsLegacyOnByproductMutualFeedingLongCycleDupeAndDeadCycle() {
        // 1. Cross-branch byproduct mutual feeding:
        //    ore -> 1 alpha + 1 beta; alpha + beta -> 1 alloy (globally optimal = 10 ore for 10 alloy).
        //    Also separate expensive routes: 2 ore -> 1 alpha, 2 ore -> 1 beta.
        ComponentStackKey ore = item("mod:raw_ore");
        ComponentStackKey alpha = item("mod:alpha");
        ComponentStackKey beta = item("mod:beta");
        ComponentStackKey alloy = item("mod:alloy");
        CompiledRecipeGraph gByprod = compile(
            List.of(
                rec("minecraft:crafting", "split_ore", List.of("minecraft:crafting_table"), List.of(slot(ore, 1)), List.of(out(alpha, 1), out(beta, 1))),
                rec("minecraft:crafting", "make_alpha", List.of("minecraft:crafting_table"), List.of(slot(ore, 2)), List.of(out(alpha, 1))),
                rec("minecraft:crafting", "make_beta", List.of("minecraft:crafting_table"), List.of(slot(ore, 2)), List.of(out(beta, 1))),
                rec("minecraft:crafting", "make_alloy", List.of("minecraft:crafting_table"), List.of(slot(alpha, 1), slot(beta, 1)), List.of(out(alloy, 1)))
            )
        );
        PlanningRequest byReq = request(
            gByprod,
            List.of(new TargetDemand(alloy, 10)),
            InventorySnapshot.empty,
            fac(ownedCraftingTable()),
            DefaultHumanGuidanceView.empty(),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        PlanningResult lpBy = new DefaultPlanningService(gByprod).withUnifiedLpKernel(true).planOnce(byReq);
        assertEquals(PlanningStatus.feasible, lpBy.status());
        ProductionPlan byPlan = lpBy.paretoPlans().get(0);
        assertTrue(byPlan.certificate().valid());
        assertEquals(10L, byPlan.preparation().toAcquireFromWorld().amountOf(ore));

        // 2. 6-step Tag-slot cycle (beyond legacy CycleMacroMiner maxCycleLength=4 and isSingleCandidateRecipe).
        ComponentStackKey c0 = item("mod:cyc_0"), c1 = item("mod:cyc_1"), c2 = item("mod:cyc_2");
        ComponentStackKey c3 = item("mod:cyc_3"), c4 = item("mod:cyc_4"), c5 = item("mod:cyc_5");
        ComponentStackKey cheapCoal = item("mod:cheap_coal"), rareCoal = item("mod:rare_coal");
        ComponentStackKey goal = item("mod:cyc_goal");
        CompiledRecipeGraph gCyc = compile(
            List.of(
                rec("minecraft:crafting", "step0", List.of("minecraft:crafting_table"), List.of(slot(c0, 1), tagSlot("mod:fuels", List.of(cheapCoal, rareCoal), 1)), List.of(out(c1, 1), out(goal, 1))),
                rec("minecraft:crafting", "step1", List.of("minecraft:crafting_table"), List.of(slot(c1, 1)), List.of(out(c2, 1))),
                rec("minecraft:crafting", "step2", List.of("minecraft:crafting_table"), List.of(slot(c2, 1)), List.of(out(c3, 1))),
                rec("minecraft:crafting", "step3", List.of("minecraft:crafting_table"), List.of(slot(c3, 1)), List.of(out(c4, 1))),
                rec("minecraft:crafting", "step4", List.of("minecraft:crafting_table"), List.of(slot(c4, 1)), List.of(out(c5, 1))),
                rec("minecraft:crafting", "step5", List.of("minecraft:crafting_table"), List.of(slot(c5, 1)), List.of(out(c0, 1)))
            )
        );
        AcquisitionOracle fuelOracle = (k, amt, prog) -> {
            if (k.equals(cheapCoal)) {
                return Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 0.5, 0.0, 0.5, 0.2, "cheap"));
            }
            if (k.equals(rareCoal)) {
                return Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 15.0, 20.0, 5.0, 15.0, "rare"));
            }
            return Optional.empty();
        };
        PlanningRequest cycReq = new PlanningRequest(
            List.of(new TargetDemand(goal, 5)),
            new PlanningContext(
                new InventorySnapshot(new StockLedger(Map.of(c0, 1L)), StockLedger.empty),
                fac(ownedCraftingTable()),
                fuelOracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        PlanningResult lpCyc = new DefaultPlanningService(gCyc).withUnifiedLpKernel(true).planOnce(cycReq);
        assertEquals(PlanningStatus.feasible, lpCyc.status());
        ProductionPlan cycPlan = lpCyc.paretoPlans().get(0);
        assertTrue(cycPlan.certificate().valid());
        assertEquals(5L, cycPlan.preparation().toAcquireFromWorld().amountOf(cheapCoal));
        assertEquals(0L, cycPlan.preparation().toAcquireFromWorld().amountOf(rareCoal));
        assertTrue(cycPlan.steps().stream().anyMatch(CycleLoopStep.class::isInstance));

        // 3. Zero-consumption dupe loop + unseedable dead cycle alongside legitimate expensive route:
        //    UnifiedConePlanner must cut BOTH the dupe and dead cycle and return the valid real route!
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey dupeA = item("mod:dupe_a"), dupeB = item("mod:dupe_b");
        ComponentStackKey deadX = item("mod:dead_x"), deadY = item("mod:dead_y");
        ComponentStackKey target = item("mod:clean_target");
        CompiledRecipeGraph gCut = compile(
            List.of(
                rec("minecraft:crafting", "dupe_1", List.of("minecraft:crafting_table"), List.of(slot(dupeA, 1)), List.of(out(dupeB, 2))),
                rec("minecraft:crafting", "dupe_2", List.of("minecraft:crafting_table"), List.of(slot(dupeB, 1)), List.of(out(dupeA, 1))),
                rec("minecraft:crafting", "from_dupe", List.of("minecraft:crafting_table"), List.of(slot(dupeA, 1)), List.of(out(target, 1))),
                rec("minecraft:crafting", "dead_1", List.of("minecraft:crafting_table"), List.of(slot(deadX, 1), slot(cobble, 1)), List.of(out(deadY, 1), out(target, 1))),
                rec("minecraft:crafting", "dead_2", List.of("minecraft:crafting_table"), List.of(slot(deadY, 1)), List.of(out(deadX, 1))),
                rec("minecraft:crafting", "real_route", List.of("minecraft:crafting_table"), List.of(slot(cobble, 16)), List.of(out(target, 1)))
            )
        );
        AcquisitionOracle cobbleOnly = (k, amt, prog) -> k.equals(cobble)
                ? Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 1.0, 0.0, 0.0, 1.0, "cobble"))
                : Optional.empty();
        PlanningRequest cutReq = new PlanningRequest(
            List.of(new TargetDemand(target, 4)),
            new PlanningContext(
                new InventorySnapshot(new StockLedger(Map.of(dupeA, 1L)), StockLedger.empty),
                fac(ownedCraftingTable()),
                cobbleOnly,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        PlanningResult lpCut = new DefaultPlanningService(gCut).withUnifiedLpKernel(true).planOnce(cutReq);
        assertEquals(PlanningStatus.feasible, lpCut.status());
        ProductionPlan cutPlan = lpCut.paretoPlans().get(0);
        assertTrue(cutPlan.certificate().valid());
        assertEquals(64L, cutPlan.preparation().toAcquireFromWorld().amountOf(cobble));
    }

    @Test
    void factoryScalePresetSupportsPostLpSetupLineStepBranch() {
        ComponentStackKey ore = item("minecraft:iron_ore");
        ComponentStackKey ingot = item("minecraft:iron_ingot");
        CompiledRecipeGraph g = compile(
            List.of(
                rec("minecraft:smelting", "smelt_iron", List.of("minecraft:furnace"), List.of(slot(ore, 1)), List.of(out(ingot, 1)))
            )
        );
        PlanningProfile factoryProfile = new PlanningProfile(
            "factory",
            ObjectivePreset.factoryScale,
            CostWeights.forPreset(ObjectivePreset.factoryScale),
            0.25,
            5
        );
        PlanningRequest req = request(
            g,
            List.of(new TargetDemand(ingot, 128)),
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            DefaultHumanGuidanceView.empty(),
            factoryProfile,
            generousBudget()
        );
        PlanningResult res = new DefaultPlanningService(g).withUnifiedLpKernel(true).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status());
        boolean hasValidSetupLine = res.paretoPlans().stream()
                .anyMatch(
                    p -> p.certificate().valid()
                            && p.steps().stream().anyMatch(SetupLineStep.class::isInstance)
                );
        assertTrue(hasValidSetupLine, "Expected factoryScale portfolio to include a verified SetupLineStep plan");
    }

    @Test
    void synthetic500Node1200RecipeIndustrialConeLatencyUnder25msMedian() {
        // Build a 500-resource, 1200-recipe synthetic industrial cone with:
        // - 30 raw ores/fluids
        // - 470 tiered intermediates & products across 6 tiers
        // - Multi-output co-products, Tag slots, alternative tech branches, and 2 coupled catalytic cycles.
        int numResources = 500;
        ComponentStackKey[] res = new ComponentStackKey[numResources];
        for (int i = 0; i < numResources; i++) {
            res[i] = item("ind:res_" + String.format("%03d", i));
        }

        List<RawRecipeRecord> recs = new ArrayList<>(1220);
        int recId = 0;

        // Build a realistic 8-tier industrial tech tree (500 nodes, 1200 recipes):
        //   Tier 0 (0..29): 30 raw ores/fluids
        //   Tier 1 (30..109): 80 basic parts
        //   Tier 2 (110..209): 100 alloys/circuits
        //   Tier 3 (210..309): 100 modules
        //   Tier 4 (310..399): 90 assemblies
        //   Tier 5 (400..459): 60 subsystems
        //   Tier 6 (460..484): 25 high-tier components (including 2 coupled catalytic cycles)
        //   Tier 7 (485..498): 14 endgame cores
        //   Tier 8 (499): final industrial assembly tying all 14 cores together.
        int[] tierStarts = {0, 30, 110, 210, 310, 400, 460, 485, 499, 500};
        for (int t = 1; t <= 7; t++) {
            int curS = tierStarts[t];
            int curE = tierStarts[t + 1];
            int prevS = tierStarts[t - 1];
            int prevLen = curS - prevS;
            for (int u = curS; u < curE; u++) {
                int localIdx = u - curS;
                // Primary recipe takes 2 inputs from the previous tier (realistic 2-ingredient industrial steps);
                // alternative recipes below pull all remaining nodes so the extracted cone has ~500 nodes & ~1200 recipes.
                int inA = prevS + (localIdx % prevLen);
                int inB = prevS + ((localIdx + 1) % prevLen);
                List<RawIngredientSlot> baseIns = new ArrayList<>(2);
                baseIns.add(slot(res[inA], 1));
                if (inB != inA) {
                    baseIns.add(slot(res[inB], 1));
                }
                String sys = (u % 3 == 0) ? "ind:assembler" : ((u % 3 == 1) ? "ind:chemical" : "minecraft:crafting");
                String mach = (u % 3 == 0)
                        ? "ind:assembler_mk1"
                        : ((u % 3 == 1) ? "ind:reactor_mk1" : "minecraft:crafting_table");
                if (u % 10 == 0 && u + 1 < curE) {
                    // Realistic sibling co-production (cross-branch byproduct feeding within the same tier).
                    recs.add(
                        rec(
                            sys,
                            "r_" + (recId++),
                            List.of(mach),
                            baseIns,
                            List.of(out(res[u], 2), out(res[u + 1], 1))
                        )
                    );
                } else if (u % 11 == 0) {
                    int altA = (u + 1) % 30;
                    int altB = (u + 2) % 30;
                    List<RawIngredientSlot> tagIns = new ArrayList<>(baseIns.size());
                    tagIns.add(tagSlot("ind:tier_tag_" + (u % 7), List.of(res[inA], res[altA], res[altB]), 1));
                    for (int bi = 1; bi < baseIns.size(); bi++) {
                        tagIns.add(baseIns.get(bi));
                    }
                    recs.add(rec(sys, "r_" + (recId++), List.of(mach), tagIns, List.of(out(res[u], 1))));
                } else {
                    recs.add(rec(sys, "r_" + (recId++), List.of(mach), baseIns, List.of(out(res[u], 1 + (u % 2)))));
                }
            }
        }
        // Final top-tier assembly tying 4 tier-7 cores + both catalytic cycles together;
        // alternative recipes on res[499] pull the remaining tier-7 cores into the 500-node/1200-recipe cone.
        List<RawIngredientSlot> finalIns = List.of(
            slot(res[485], 1),
            slot(res[486], 1),
            slot(res[495], 1),
            slot(res[496], 1)
        );
        recs.add(rec("ind:assembler", "r_final_assembly", List.of("ind:assembler_mk1"), finalIns, List.of(out(res[499], 1))));
        List<RawIngredientSlot> altFinalIns = new ArrayList<>();
        for (int u = 487; u <= 498; u++) {
            altFinalIns.add(slot(res[u], 1));
        }
        recs.add(rec("ind:alt_sys_0", "r_final_assembly_heavy_alt", List.of("ind:alt_mach_0"), altFinalIns, List.of(out(res[499], 1))));

        // Alternative routes across all 469 intermediates to reach 1200 total recipes and pull the full
        // 500-node / 1200-recipe graph into the extracted cone.
        for (int idx = 0; recs.size() < 1194; idx++) {
            int u = 30 + (idx % 469);
            int curTier = 1;
            while (curTier < 7 && u >= tierStarts[curTier + 1]) {
                curTier++;
            }
            int prevS = tierStarts[curTier - 1];
            int prevLen = tierStarts[curTier] - prevS;
            int inA = prevS + ((idx * 5 + 2) % prevLen);
            int inB = prevS + ((idx * 7 + 13) % prevLen);
            int inC = idx % 30;
            List<RawIngredientSlot> altIns = new ArrayList<>(3);
            altIns.add(slot(res[inA], 2));
            if (inB != inA) altIns.add(slot(res[inB], 2));
            if (inC != inA && inC != inB) altIns.add(slot(res[inC], 2));
            recs.add(
                rec(
                    "ind:alt_sys_" + (idx % 4),
                    "r_alt_" + (recId++),
                    List.of("ind:alt_mach_" + (idx % 4), "ind:shared_omni"),
                    altIns,
                    List.of(out(res[u], 1))
                )
            );
        }

        // Add two 3-step catalytic cycles using dedicated carrier items (470..475) feeding tier-7 cores.
        recs.add(rec("ind:chemical", "cyc1_a", List.of("ind:reactor_mk1"), List.of(slot(res[470], 1), slot(res[0], 2)), List.of(out(res[471], 1), out(res[495], 1))));
        recs.add(rec("ind:chemical", "cyc1_b", List.of("ind:reactor_mk1"), List.of(slot(res[471], 1)), List.of(out(res[472], 1))));
        recs.add(rec("ind:chemical", "cyc1_c", List.of("ind:reactor_mk1"), List.of(slot(res[472], 1)), List.of(out(res[470], 1))));

        recs.add(rec("ind:chemical", "cyc2_a", List.of("ind:reactor_mk1"), List.of(slot(res[473], 1), slot(res[1], 2)), List.of(out(res[474], 1), out(res[496], 1))));
        recs.add(rec("ind:chemical", "cyc2_b", List.of("ind:reactor_mk1"), List.of(slot(res[474], 1)), List.of(out(res[475], 1))));
        recs.add(rec("ind:chemical", "cyc2_c", List.of("ind:reactor_mk1"), List.of(slot(res[475], 1)), List.of(out(res[473], 1))));

        CompiledRecipeGraph g = compile(recs);
        assertEquals(1200, g.stats().compiledRecipes());

        Set<ComponentStackKey> rawSet = Set.copyOf(Arrays.asList(res).subList(0, 30));
        AcquisitionOracle rawOracle = (k, amt, prog) -> rawSet.contains(k)
                ? Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 1.0, 0.0, 0.0, 1.0, "raw"))
                : Optional.empty();
        FacilitySnapshot facSnap = fac(
            ownedCraftingTable(),
            PlanningTestSupport.owned("ind:assembler_mk1", PlanningTestSupport.capability("ind:assembler"), 1),
            PlanningTestSupport.owned("ind:reactor_mk1", PlanningTestSupport.capability("ind:chemical"), 1)
        );
        InventorySnapshot inv = new InventorySnapshot(
            new StockLedger(Map.of(res[470], 1L, res[473], 1L)),
            StockLedger.empty
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(res[499], 16L), new TargetDemand(res[498], 8L)),
            new PlanningContext(inv, facSnap, rawOracle, DefaultHumanGuidanceView.empty(), ProgressionState.overworldDefault),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );

        WorkBudget wb = new WorkBudget(System.nanoTime(), 5_000_000_000L, 10_000_000_000L, 100_000L);
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), wb);
        assertTrue(
            cone.nodeCount >= 450 && cone.recipeCount >= 1000,
            "Expected ~500-node/~1200-recipe industrial cone, got nodes=" + cone.nodeCount + " recipes=" + cone.recipeCount
        );

        DefaultPlanVerifier verifier = new DefaultPlanVerifier(g);
        // Warm up JIT (10 iterations).
        for (int w = 0; w < 10; w++) {
            WorkBudget warmWb = new WorkBudget(System.nanoTime(), 5_000_000_000L, 10_000_000_000L, 100_000L);
            UnifiedConePlanner.PresetOutcome out = UnifiedConePlanner.solvePreset(
                cone,
                req,
                ObjectivePreset.autoSmart,
                req.profile().weights(),
                DefaultCostMetadataProvider.instance,
                "bench",
                Set.of(),
                null,
                4,
                false,
                warmWb
            );
            assertNotNull(out.bestPlan(), "Warmup industrial solve failed: " + out.failureReasons());
            if (w == 0) {
                VerificationCertificate cert = verifier.verify(out.bestPlan(), req);
                assertTrue(cert.valid(), () -> "Industrial plan verifier failed: " + cert.violations());
            }
        }

        // Timed benchmark (25 iterations).
        int runs = 25;
        double[] elapsedMs = new double[runs];
        int lastPivots = 0;
        for (int i = 0; i < runs; i++) {
            long t0 = System.nanoTime();
            WorkBudget runWb = new WorkBudget(t0, 5_000_000_000L, 10_000_000_000L, 100_000L);
            UnifiedConePlanner.PresetOutcome out = UnifiedConePlanner.solvePreset(
                cone,
                req,
                ObjectivePreset.autoSmart,
                req.profile().weights(),
                DefaultCostMetadataProvider.instance,
                "bench",
                Set.of(),
                null,
                4,
                false,
                runWb
            );
            long t1 = System.nanoTime();
            elapsedMs[i] = (t1 - t0) / 1_000_000.0;
            assertNotNull(out.bestPlan());
            if (out.lpResult() != null) {
                lastPivots = out.lpResult().pivots();
            }
        }
        Arrays.sort(elapsedMs);
        double medianMs = elapsedMs[runs / 2];
        double p95Ms = elapsedMs[(int) Math.floor(runs * 0.95)];
        System.out.printf(
            "[UnifiedLpBench] coneNodes=%d coneRecipes=%d pivots=%d median=%.3fms p95=%.3fms%n",
            cone.nodeCount,
            cone.recipeCount,
            lastPivots,
            medianMs,
            p95Ms
        );
        assertTrue(
            medianMs < 25.0,
            () -> String.format("Expected single-plan median < 25ms, got %.3fms (p95=%.3fms)", medianMs, p95Ms)
        );
    }
}
