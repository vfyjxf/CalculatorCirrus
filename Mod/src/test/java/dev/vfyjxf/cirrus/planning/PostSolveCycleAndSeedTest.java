package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.ConeLpBuilder;
import dev.vfyjxf.cirrus.planning.core.lp.PostSolveScheduler;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import dev.vfyjxf.cirrus.planning.core.verify.ErrorCodes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.fac;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.fluid;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.generousBudget;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedCraftingTable;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.tagSlot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostSolveCycleAndSeedTest {

    @Test
    void oneStepSelfAmplifyingDeliveryIncludesSeedVsRetainWorkingSeed() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey dust = item("minecraft:redstone");
        ComponentStackKey gem = item("mod:rare_gem");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "seed_gem",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 64)),
                    List.of(out(gem, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "dup_gem",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(gem, 1), slot(dust, 1)),
                    List.of(out(gem, 2))
                )
            )
        );

        // Mode 1: Default (retainWorkingSeed = false) -> 1 seed + 7 iters = 8 gem, 0 surplus!
        PlanningRequest reqDefault = makeReq(g, gem, 8L, InventorySnapshot.empty, PlanningProfile.defaultBalanced(), List.of());
        PostSolveScheduler.ScheduleOutcome outDefault = solveAndSchedule(g, reqDefault);
        assertNotNull(outDefault.plan(), () -> "Default self-amp failed: " + outDefault.failureReasons());
        ProductionPlan planDefault = outDefault.plan();
        VerificationCertificate certDefault = new DefaultPlanVerifier(g).verify(planDefault, reqDefault);
        assertTrue(certDefault.valid(), () -> "Verifier failed: " + certDefault.violations());
        assertEquals(64L, planDefault.preparation().toAcquireFromWorld().amountOf(cobble));
        assertEquals(7L, planDefault.preparation().toAcquireFromWorld().amountOf(dust));
        CycleLoopStep loopDefault = findLoop(planDefault);
        assertEquals(7L, loopDefault.iterations());
        assertEquals(1L, loopDefault.workingSeedAmounts().get(gem));

        // Mode 2: retainWorkingSeed = true -> 1 seed + 8 iters = 9 gem -> deliver 8, retain 1 in surplus!
        PlanningRequest reqRetain = makeReq(
            g,
            gem,
            8L,
            InventorySnapshot.empty,
            PlanningProfile.defaultBalanced().withRetainWorkingSeed(true),
            List.of()
        );
        PostSolveScheduler.ScheduleOutcome outRetain = solveAndSchedule(g, reqRetain);
        assertNotNull(outRetain.plan(), () -> "Retain self-amp failed: " + outRetain.failureReasons());
        ProductionPlan planRetain = outRetain.plan();
        VerificationCertificate certRetain = new DefaultPlanVerifier(g).verify(planRetain, reqRetain);
        assertTrue(certRetain.valid(), () -> "Verifier failed: " + certRetain.violations());
        assertEquals(64L, planRetain.preparation().toAcquireFromWorld().amountOf(cobble));
        assertEquals(8L, planRetain.preparation().toAcquireFromWorld().amountOf(dust));
        CycleLoopStep loopRetain = findLoop(planRetain);
        assertEquals(8L, loopRetain.iterations());
        long gemSurplus = planRetain.surplusByproducts().stream()
                .filter(bp -> bp.resource().equals(gem))
                .mapToLong(bp -> bp.amount())
                .sum();
        assertEquals(1L, gemSurplus, "Newly crafted retained working seed must remain in Surplus");

        // Verifier must reject planDefault if audited under retainWorkingSeed = true!
        VerificationCertificate wrongMode = new DefaultPlanVerifier(g).verify(planDefault, reqRetain);
        assertFalse(wrongMode.valid(), "Verifier must reject delivery-includes-seed plan under retainWorkingSeed=true");
        assertTrue(wrongMode.violations().stream().anyMatch(v -> v.startsWith(ErrorCodes.errMissingCycleSeed)));

        // Mode 3: retainWorkingSeed = true with seed already in initial stock -> initial stock untouched!
        InventorySnapshot stockedSeed = new InventorySnapshot(new StockLedger(Map.of(gem, 1L)), StockLedger.empty);
        PlanningRequest reqStockRetain = makeReq(
            g,
            gem,
            8L,
            stockedSeed,
            PlanningProfile.defaultBalanced().withRetainWorkingSeed(true),
            List.of()
        );
        PostSolveScheduler.ScheduleOutcome outStockRetain = solveAndSchedule(g, reqStockRetain);
        assertNotNull(outStockRetain.plan());
        VerificationCertificate certStockRetain = new DefaultPlanVerifier(g).verify(outStockRetain.plan(), reqStockRetain);
        assertTrue(certStockRetain.valid(), () -> "Stocked retain failed: " + certStockRetain.violations());
        assertEquals(0L, outStockRetain.plan().preparation().consumedFromInventory().amountOf(gem));
        assertEquals(8L, outStockRetain.plan().preparation().toAcquireFromWorld().amountOf(dust));

        // Mode 4: N <= W_t under default retainWorkingSeed = false -> 0 loop iterations, omit CycleLoopStep
        PlanningRequest reqSmall = makeReq(g, gem, 1L, InventorySnapshot.empty, PlanningProfile.defaultBalanced(), List.of());
        PostSolveScheduler.ScheduleOutcome outSmall = solveAndSchedule(g, reqSmall);
        assertNotNull(outSmall.plan(), () -> "Small N<=W_t plan failed: " + outSmall.failureReasons());
        VerificationCertificate certSmall = new DefaultPlanVerifier(g).verify(outSmall.plan(), reqSmall);
        assertTrue(certSmall.valid(), () -> "Small N<=W_t verifier failed: " + certSmall.violations());
        long loopCount = outSmall.plan().steps().stream().filter(CycleLoopStep.class::isInstance).count();
        assertEquals(0L, loopCount, "When N <= W_t with retainWorkingSeed=false, no CycleLoopStep should be emitted");
    }

    @Test
    void multiSeedOneStepSelfAmplificationPreservesInAmtGreaterThanOne() {
        // 4 gem + 1 dust -> 6 gem (net +2 gem per iter, workingSeed = 4 gem!)
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey dust = item("minecraft:redstone");
        ComponentStackKey gem = item("mod:quad_gem");
        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "seed_gem",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 16)),
                    List.of(out(gem, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "dup_quad",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(gem, 4), slot(dust, 1)),
                    List.of(out(gem, 6))
                )
            )
        );
        // Need 10 gem under default mode -> seed 4 + ceil((10-4)/2)=3 iters -> 4 + 6 = 10 gem!
        PlanningRequest req = makeReq(g, gem, 10L, InventorySnapshot.empty, PlanningProfile.defaultBalanced(), List.of());
        PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
        assertNotNull(out.plan(), () -> "Quad self-amp failed: " + out.failureReasons());
        VerificationCertificate cert = new DefaultPlanVerifier(g).verify(out.plan(), req);
        assertTrue(cert.valid(), () -> "Quad self-amp verifier failed: " + cert.violations());
        CycleLoopStep loop = findLoop(out.plan());
        assertEquals(4L, loop.workingSeedAmounts().get(gem));
        assertEquals(3L, loop.iterations());
        assertEquals(3L, out.plan().preparation().toAcquireFromWorld().amountOf(dust));
    }

    @Test
    void twoStepFiveStepAndEightStepCyclesAllSolveAndVerify() {
        for (int len : new int[]{2, 5, 8}) {
            List<ComponentStackKey> carriers = new ArrayList<>();
            for (int i = 0; i < len; i++) {
                carriers.add(item("mod:c" + len + "_" + i));
            }
            ComponentStackKey reagent = item("mod:reagent_" + len);
            ComponentStackKey target = item("mod:target_" + len);
            List<RawRecipeRecord> recs = new ArrayList<>();
            for (int i = 0; i < len; i++) {
                ComponentStackKey inC = carriers.get(i);
                ComponentStackKey outC = carriers.get((i + 1) % len);
                if (i == 0) {
                    recs.add(
                        rec(
                            "minecraft:crafting",
                            "step_" + len + "_" + i,
                            List.of("minecraft:crafting_table"),
                            List.of(slot(inC, 1), slot(reagent, 1)),
                            List.of(out(outC, 1), out(target, 1))
                        )
                    );
                } else {
                    recs.add(
                        rec(
                            "minecraft:crafting",
                            "step_" + len + "_" + i,
                            List.of("minecraft:crafting_table"),
                            List.of(slot(inC, 1)),
                            List.of(out(outC, 1))
                        )
                    );
                }
            }
            CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
            InventorySnapshot inv = new InventorySnapshot(new StockLedger(Map.of(carriers.get(0), 1L)), StockLedger.empty);
            PlanningRequest req = makeReq(g, target, 6L, inv, PlanningProfile.defaultBalanced(), List.of());

            PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
            assertNotNull(out.plan(), () -> len + "-step cycle failed: " + out.failureReasons());
            VerificationCertificate cert = new DefaultPlanVerifier(g).verify(out.plan(), req);
            assertTrue(cert.valid(), () -> len + "-step cycle verifier failed: " + cert.violations());
            CycleLoopStep loop = findLoop(out.plan());
            assertEquals(len, loop.singleIterationTemplate().size());
            assertEquals(6L, loop.iterations());
            assertEquals(1L, loop.workingSeedAmounts().get(carriers.get(0)));
        }
    }

    @Test
    void twelveStepGtceuPlatinumGroupMultiAcidCoupledLoopSolvesAndVerifies() {
        // 12-step simulated GTCEu Platinum-Group Sludge line with coupled HCl + HNO3 + Aqua Regia + Cl2 loops
        // and mixed fluid (1000 mB / 144 mB) + solid item stoichiometry.
        ComponentStackKey pgs = item("gt:platinum_group_sludge");
        ComponentStackKey aquaRegia = fluid("gt:aqua_regia");
        ComponentStackKey hcl = fluid("gt:hydrochloric_acid");
        ComponentStackKey hno3 = fluid("gt:nitric_acid");
        ComponentStackKey cl2 = fluid("gt:chlorine");
        ComponentStackKey h2 = fluid("gt:hydrogen");
        ComponentStackKey o2 = fluid("gt:oxygen");
        ComponentStackKey water = fluid("minecraft:water");
        ComponentStackKey ptConc = fluid("gt:platinum_concentrate");
        ComponentStackKey nh4cl = item("gt:ammonium_chloride");
        ComponentStackKey ptSalt = item("gt:platinum_salt");
        ComponentStackKey refinedPtSalt = item("gt:refined_platinum_salt");
        ComponentStackKey ptMetallic = item("gt:platinum_metallic_powder");
        ComponentStackKey rawPt = item("gt:platinum_raw");
        ComponentStackKey platinumIngot = item("gt:platinum_ingot");
        ComponentStackKey nh3 = fluid("gt:ammonia");
        ComponentStackKey spentAcid = fluid("gt:spent_acid");
        ComponentStackKey no2 = fluid("gt:nitrogen_dioxide");
        ComponentStackKey saltDust = item("gt:salt_dust");
        ComponentStackKey naClSol = fluid("gt:brine");

        List<RawRecipeRecord> recs = List.of(
            // Step 1: Mix Aqua Regia: 2000 HCl + 1000 HNO3 -> 3000 Aqua Regia
            craft("s01_aqua_regia", List.of(slot(hcl, 2000), slot(hno3, 1000)), List.of(out(aquaRegia, 3000))),
            // Step 2: Dissolve PGS: 1 PGS + 3000 Aqua Regia -> 2000 PtConc + 1000 SpentAcid
            craft("s02_dissolve_pgs", List.of(slot(pgs, 1), slot(aquaRegia, 3000)), List.of(out(ptConc, 2000), out(spentAcid, 1000))),
            // Step 3: Precipitate PtSalt: 2000 PtConc + 2 NH4Cl -> 1 PtSalt + 1000 HCl + 1000 NO2
            craft("s03_precipitate", List.of(slot(ptConc, 2000), slot(nh4cl, 2)), List.of(out(ptSalt, 1), out(hcl, 1000), out(no2, 1000))),
            // Step 4: Wash PtSalt: 1 PtSalt + 1000 Water -> 1 RefinedPtSalt + 1000 SpentAcid
            craft("s04_wash", List.of(slot(ptSalt, 1), slot(water, 1000)), List.of(out(refinedPtSalt, 1), out(spentAcid, 1000))),
            // Step 5: Decompose RefinedPtSalt: 1 RefinedPtSalt -> 1 PtMetallic + 2000 NH3
            // (Cl2 is recovered from SpentAcid via s08+s09, coupling all 11 cycle recipes into one SCC)
            craft("s05_decompose", List.of(slot(refinedPtSalt, 1)), List.of(out(ptMetallic, 1), out(nh3, 2000))),
            // Step 6: Reduce PtMetallic: 1 PtMetallic + 1000 H2 -> 1 RawPt + 1000 HCl
            craft("s06_reduce", List.of(slot(ptMetallic, 1), slot(h2, 1000)), List.of(out(rawPt, 1), out(hcl, 1000))),
            // Step 7: Smelt RawPt: 1 RawPt -> 1 PlatinumIngot
            craft("s07_smelt_pt", List.of(slot(rawPt, 1)), List.of(out(platinumIngot, 1))),
            // Step 8: Recover Brine from SpentAcid: 2000 SpentAcid -> 1000 Brine + 1000 Water
            craft("s08_recover_brine", List.of(slot(spentAcid, 2000)), List.of(out(naClSol, 1000), out(water, 1000))),
            // Step 9: Electrolyze Brine: 1000 Brine -> 1000 Cl2 + 1 SaltDust
            craft("s09_electrolyze_brine", List.of(slot(naClSol, 1000)), List.of(out(cl2, 1000), out(saltDust, 1))),
            // Step 10: Synthesize HCl: 1000 Cl2 + 1000 H2 -> 2000 HCl
            craft("s10_synth_hcl", List.of(slot(cl2, 1000), slot(h2, 1000)), List.of(out(hcl, 2000))),
            // Step 11: Regenerate HNO3: 1000 NO2 + 1000 O2 + 1000 Water -> 1000 HNO3
            craft("s11_regen_hno3", List.of(slot(no2, 1000), slot(o2, 1000), slot(water, 1000)), List.of(out(hno3, 1000))),
            // Step 12: Regenerate NH4Cl: 1000 NH3 + 1000 HCl -> 1 NH4Cl
            craft("s12_regen_nh4cl", List.of(slot(nh3, 1000), slot(hcl, 1000)), List.of(out(nh4cl, 1)))
        );

        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        // Stock initial acid loop seeds (HCl & HNO3 & NH4Cl).
        InventorySnapshot inv = new InventorySnapshot(
            new StockLedger(Map.of(hcl, 4000L, hno3, 2000L, nh4cl, 4L)),
            StockLedger.empty
        );
        List<GuidanceRule> rules = List.of(
            new ResourceRule("free_water", GuidanceScope.worldSave, RuleStrength.softPrefer, water, true)
        );
        PlanningRequest req = makeReq(g, platinumIngot, 5L, inv, PlanningProfile.defaultBalanced(), rules);
        PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
        assertNotNull(out.plan(), () -> "12-step GTCEu loop failed: " + out.failureReasons());

        VerificationCertificate cert = new DefaultPlanVerifier(g).verify(out.plan(), req);
        assertTrue(cert.valid(), () -> "12-step GTCEu loop verifier failed: " + cert.violations());
        CycleLoopStep loop = findLoop(out.plan());
        assertTrue(loop.singleIterationTemplate().size() >= 10, "Expected large coupled GTCEu cycle template");
        assertEquals(5L, out.plan().preparation().toAcquireFromWorld().amountOf(pgs));
    }

    @Test
    void cycleContainingTagSlotSolvesAndVerifies() {
        ComponentStackKey catA = item("mod:tag_cat_a");
        ComponentStackKey catB = item("mod:tag_cat_b");
        ComponentStackKey cheapFuel = item("mod:cheap_fuel");
        ComponentStackKey rareFuel = item("mod:rare_fuel");
        ComponentStackKey prod = item("mod:tag_loop_prod");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "tag_react",
                    List.of("minecraft:crafting_table"),
                    List.of(
                        tagSlot("c:cycle_carriers", List.of(catA, rareFuel), 1),
                        tagSlot("c:fuels", List.of(cheapFuel, rareFuel), 1)
                    ),
                    List.of(out(catB, 1), out(prod, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "tag_regen",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(catB, 1)),
                    List.of(out(catA, 1))
                )
            )
        );
        InventorySnapshot inv = new InventorySnapshot(new StockLedger(Map.of(catA, 1L)), StockLedger.empty);
        PlanningRequest req = makeReq(g, prod, 4L, inv, PlanningProfile.defaultBalanced(), List.of());

        PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
        assertNotNull(out.plan(), () -> "Tag cycle failed: " + out.failureReasons());
        VerificationCertificate cert = new DefaultPlanVerifier(g).verify(out.plan(), req);
        assertTrue(cert.valid(), () -> "Tag cycle verifier failed: " + cert.violations());
        CycleLoopStep loop = findLoop(out.plan());
        assertEquals(2, loop.singleIterationTemplate().size());
        assertEquals(4L, loop.iterations());
    }

    @Test
    void sourcelessDeadCycleReportsMissingCycleSeed() {
        ComponentStackKey deadA = item("mod:dead_a");
        ComponentStackKey deadB = item("mod:dead_b");
        ComponentStackKey reagent = item("mod:dead_reagent");
        ComponentStackKey prod = item("mod:dead_prod");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "dead_1",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(deadA, 1), slot(reagent, 1)),
                    List.of(out(deadB, 1), out(prod, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "dead_2",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(deadB, 1)),
                    List.of(out(deadA, 1))
                )
            )
        );
        // Empty inventory and NO external producer/oracle for deadA or deadB!
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(prod, 3L)),
            new PlanningContext(
                InventorySnapshot.empty,
                fac(ownedCraftingTable()),
                (k, amt, prog) -> k.equals(reagent)
                        ? Optional.of(
                            new AcquisitionOption(
                                AcquisitionKind.baseSupply,
                                1.0,
                                0.0,
                                0.0,
                                0.5,
                                "reagent"
                            )
                        )
                        : Optional.empty(),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );

        PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
        assertNull(out.plan(), "Sourceless dead cycle must not produce a plan");
        assertTrue(
            out.failureReasons().values().contains(ErrorCodes.errMissingCycleSeed),
            () -> "Expected ERR_MISSING_CYCLE_SEED, got " + out.failureReasons()
        );
    }

    @Test
    void dupeLoopInterceptedByPostSolveScheduler() {
        ComponentStackKey a = item("mod:dupe_a");
        ComponentStackKey b = item("mod:dupe_b");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                craft("dupe_1", List.of(slot(a, 1)), List.of(out(b, 2))),
                craft("dupe_2", List.of(slot(b, 1)), List.of(out(a, 1)))
            )
        );
        InventorySnapshot inv = new InventorySnapshot(new StockLedger(Map.of(a, 1L)), StockLedger.empty);
        PlanningRequest req = makeReq(g, b, 10L, inv, PlanningProfile.defaultBalanced(), List.of());
        PostSolveScheduler.ScheduleOutcome out = solveAndSchedule(g, req);
        assertNull(out.plan());
        assertFalse(out.dupeLocalRecipes().isEmpty(), "Zero-consumption dupe loop must be intercepted");
    }

    private static RawRecipeRecord craft(
        String id,
        List<RawIngredientSlot> ins,
        List<RawOutputSlot> outs
    ) {
        return rec("minecraft:crafting", id, List.of("minecraft:crafting_table"), ins, outs);
    }

    private static PlanningRequest makeReq(
        CompiledRecipeGraph g,
        ComponentStackKey target,
        long amount,
        InventorySnapshot inv,
        PlanningProfile profile,
        List<GuidanceRule> rules
    ) {
        var guidance = DefaultHumanGuidanceView.of(rules);
        FacilitySnapshot fac = fac(ownedCraftingTable());
        return new PlanningRequest(
            List.of(new TargetDemand(target, amount)),
            new PlanningContext(
                inv,
                fac,
                new DefaultAcquisitionOracle(g, guidance),
                guidance,
                ProgressionState.overworldDefault
            ),
            profile,
            generousBudget()
        );
    }

    private static PostSolveScheduler.ScheduleOutcome solveAndSchedule(CompiledRecipeGraph g, PlanningRequest req) {
        WorkBudget wb = new WorkBudget(System.nanoTime(), 5_000_000_000L, 10_000_000_000L, 100_000L);
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), wb);
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            req.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );
        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(built.problem(), null, wb);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        return PostSolveScheduler.schedule(built, res, req.profile().weights(), "test_lp", wb);
    }

    private static CycleLoopStep findLoop(ProductionPlan plan) {
        return plan.steps().stream()
                .filter(CycleLoopStep.class::isInstance)
                .map(CycleLoopStep.class::cast)
                .findFirst()
                .orElseThrow();
    }
}
