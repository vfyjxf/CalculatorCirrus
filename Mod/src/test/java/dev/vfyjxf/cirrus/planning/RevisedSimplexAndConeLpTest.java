package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.ConeLpBuilder;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.durabilityCatalyst;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class RevisedSimplexAndConeLpTest {

    @Test
    void mixedScaleFluid144000MbAndItemsSolveAccurately() {
        ComponentStackKey molten = fluid("mod:molten_alloy");
        ComponentStackKey ingot = item("mod:alloy_ingot");
        ComponentStackKey superCore = item("mod:super_core");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "cast_ingot",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(molten, 144_000L)),
                    List.of(out(ingot, 1L))
                ),
                rec(
                    "minecraft:crafting",
                    "make_core",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(ingot, 3L)),
                    List.of(out(superCore, 1L))
                )
            )
        );
        PlanningRequest req = buildReq(g, List.of(new TargetDemand(superCore, 5L)), InventorySnapshot.empty, List.of());
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            req.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );

        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(built.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());

        double moltenAcq = sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(molten));
        assertEquals(5.0 * 3.0 * 144_000.0, moltenAcq, 1e-3);
    }

    @Test
    void sevenTimesCompressedChainExactScale() {
        ComponentStackKey rawOre = item("mod:raw_ore");
        ComponentStackKey ingot = item("mod:ingot");
        List<RawRecipeRecord> recs = new ArrayList<>();
        recs.add(
            rec(
                "minecraft:crafting",
                "smelt",
                List.of("minecraft:crafting_table"),
                List.of(slot(rawOre, 1)),
                List.of(out(ingot, 1))
            )
        );
        ComponentStackKey prev = ingot;
        for (int tier = 1; tier <= 7; tier++) {
            ComponentStackKey cur = item("mod:comp_" + tier);
            recs.add(
                rec(
                    "minecraft:crafting",
                    "pack_" + tier,
                    List.of("minecraft:crafting_table"),
                    List.of(slot(prev, 9)),
                    List.of(out(cur, 1))
                )
            );
            recs.add(
                rec(
                    "minecraft:crafting",
                    "unpack_" + tier,
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cur, 1)),
                    List.of(out(prev, 9))
                )
            );
            prev = cur;
        }
        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        PlanningRequest req = buildReq(g, List.of(new TargetDemand(prev, 1L)), InventorySnapshot.empty, List.of());
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            req.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );

        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(built.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        double rawAcq = sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(rawOre));
        assertEquals(4_782_969.0, rawAcq, 1e-2);
    }

    @Test
    void bealeDegenerateCyclingLpTerminatesCleanlyAtOptimum() {
        // Beale's classic cycling example:
        // min  -0.75 x1 + 20 x2 - 0.5 x3 + 6 x4
        // s.t.  0.25 x1 - 8 x2 - x3 + 9 x4 + s1 = 0
        //       0.50 x1 - 12 x2 - 0.5 x3 + 3 x4 + s2 = 0
        //       x3 + s3 = 1
        // Optimal value is -1.25 at (x1=1, x2=0, x3=1, x4=0).
        int[] colStart = {0, 2, 4, 7, 9, 10, 11, 12};
        int[] rowIdx = {0, 1, 0, 1, 0, 1, 2, 0, 1, 0, 1, 2};
        double[] values = {0.25, 0.5, -8.0, -12.0, -1.0, -0.5, 1.0, 9.0, 3.0, 1.0, 1.0, 1.0};
        double[] rhs = {0.0, 0.0, 1.0};
        double[] cost = {-0.75, 20.0, -0.5, 6.0, 0.0, 0.0, 0.0};
        double[] ub = {
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY
        };

        RevisedSimplexSolver.SparseLpProblem lp = new RevisedSimplexSolver.SparseLpProblem(
            3,
            7,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            ub
        );
        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(lp, null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        assertEquals(-1.25, res.objective(), 1e-6);
        assertEquals(1.0, res.primal()[0], 1e-6);
        assertEquals(1.0, res.primal()[2], 1e-6);
    }

    @Test
    void perpetualMotionRayDetectedWhileFreeBaseLoopRemainsLegal() {
        // 1. True zero-consumption dupe loop: r0: A -> 2B, r1: B -> A
        // S = [ -1,  1 ] (row 0 = A)
        //     [  2, -1 ] (row 1 = B)
        int[] dupeStart = {0, 2, 4};
        int[] dupeRows = {0, 1, 0, 1};
        double[] dupeVals = {-1.0, 2.0, 1.0, -1.0};
        RevisedSimplexSolver.RayResult dupeRes = RevisedSimplexSolver.detectPositiveZeroConsumptionRay(
            2,
            2,
            dupeStart,
            dupeRows,
            dupeVals,
            null
        );
        assertTrue(dupeRes.found(), "True zero-consumption dupe loop must be detected");
        assertTrue(dupeRes.totalPositiveNet() > 0.5);
        assertTrue(dupeRes.recipeWeights()[0] > 0.0 && dupeRes.recipeWeights()[1] > 0.0);

        // 2. Legal freeBase catalytic loop: r0: A + water(freeBase) -> B + steam, r1: B -> A
        // Rows: 0=A, 1=B, 2=water(freeBase), 3=steam
        int[] legalStart = {0, 4, 6};
        int[] legalRows = {0, 1, 2, 3, 0, 1};
        double[] legalVals = {-1.0, 1.0, -1.0, 1.0, 1.0, -1.0};
        RevisedSimplexSolver.RayResult legalRes = RevisedSimplexSolver.detectPositiveZeroConsumptionRay(
            4,
            2,
            legalStart,
            legalRows,
            legalVals,
            null
        );
        assertFalse(legalRes.found(), "Legal freeBase-consuming cycle must NOT be falsely flagged as dupe loop");
    }

    @Test
    void crossBranchByproductMutualFeedingAchievesGlobalOptimum() {
        // Target: 10 P1 + 10 P2.
        // Direct expensive routes: rawA(10) -> P1(1), rawB(10) -> P2(1).
        // Coupled synergy routes:
        //   syn1: rawA(1) -> P1(1) + bypB(1)
        //   syn2: rawB(1) + bypB(1) -> P2(1) + bypA(1)
        //   useBypA: bypA(1) -> P1(1)
        // Global LP optimum uses syn1(5) + syn2(10) + useBypA(5) => only 5 rawA + 10 rawB!
        // Wait: syn2 consumes 1 bypB per batch so syn1(10) produces 10 P1 + 10 bypB -> syn2(10) makes 10 P2 + 10 bypA!
        // Better mutual synergy:
        //   br1: raw(1) -> P1(1) + bypB(2)
        //   br2: bypB(1) -> P2(1)
        //   directP2: raw(5) -> P2(1)
        //   Target: 4 P1 + 8 P2 -> LP runs br1(4) (cost 4 raw) + br2(8) (0 extra raw) instead of buying 40 raw!
        ComponentStackKey raw = item("mod:raw_ore");
        ComponentStackKey p1 = item("mod:prod_1");
        ComponentStackKey p2 = item("mod:prod_2");
        ComponentStackKey bypB = item("mod:byproduct_b");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "coupled_p1",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(raw, 1)),
                    List.of(out(p1, 1), out(bypB, 2))
                ),
                rec(
                    "minecraft:crafting",
                    "refine_byp",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(bypB, 1)),
                    List.of(out(p2, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "direct_p2",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(raw, 5)),
                    List.of(out(p2, 1))
                )
            )
        );

        PlanningRequest req = buildReq(
            g,
            List.of(new TargetDemand(p1, 4L), new TargetDemand(p2, 8L)),
            InventorySnapshot.empty,
            List.of()
        );
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            CostWeights.forPreset(ObjectivePreset.frugalMaterials),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );

        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(built.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        double rawAcq = sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(raw));
        assertEquals(4.0, rawAcq, 1e-6, "LP should feed all 8 bypB from branch 1 into branch 2 using only 4 raw");
    }

    @Test
    void tagSlotGlobalOptimizationSelectsCheapestMemberAndWarmStartReusesBasis() {
        ComponentStackKey cheapPlank = item("mod:cheap_plank");
        ComponentStackKey costlyPlank = item("mod:costly_plank");
        ComponentStackKey chest = item("mod:chest");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "make_chest",
                    List.of("minecraft:crafting_table"),
                    List.of(tagSlot("c:planks", List.of(costlyPlank, cheapPlank), 8)),
                    List.of(out(chest, 1))
                )
            )
        );
        AcquisitionOracle oracle = (k, amt, prog) -> {
            if (k.equals(cheapPlank)) {
                return Optional.of(new AcquisitionOption(AcquisitionKind.baseSupply, 1.0, 0.0, 0.0, 0.5, "cheap"));
            }
            if (k.equals(costlyPlank)) {
                return Optional.of(new AcquisitionOption(AcquisitionKind.manualGather, 20.0, 0.0, 40.0, 50.0, "costly"));
            }
            return Optional.empty();
        };
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(chest, 4L)),
            new PlanningContext(
                InventorySnapshot.empty,
                fac(ownedCraftingTable()),
                oracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            req.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );

        RevisedSimplexSolver.SolveResult r1 = RevisedSimplexSolver.solve(built.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, r1.status());
        assertNotNull(r1.basis());

        double cheapUsed = sumByKindAndRes(built, r1.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(cheapPlank));
        double costlyUsed = sumByKindAndRes(built, r1.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(costlyPlank));
        assertEquals(32.0, cheapUsed, 1e-6);
        assertEquals(0.0, costlyUsed, 1e-6);

        // Warm-start with different Pareto preset weights must finish cleanly with <= r1 pivots.
        ConeLpBuilder.BuiltConeLp rebuilt = ConeLpBuilder.recomputeCosts(
            built,
            CostWeights.forPreset(ObjectivePreset.frugalMaterials),
            built.extractIrlsState(r1.primal(), r1.dual())
        );
        RevisedSimplexSolver.SolveResult r2 = RevisedSimplexSolver.solve(rebuilt.problem(), r1.basis(), null);
        assertEquals(RevisedSimplexSolver.Status.optimal, r2.status());
        assertTrue(r2.pivots() <= r1.pivots(), "Warm start should reuse optimal basis without full restart");
    }

    @Test
    void boundedAcquisitionAndDurabilityWearRespectedInLp() {
        ComponentStackKey ore = item("mod:limited_ore");
        ComponentStackKey hammer = item("mod:hammer");
        ComponentStackKey plate = item("mod:plate");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "hammer_plate",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(ore, 1), durabilityCatalyst(hammer, 1, 10)),
                    List.of(out(plate, 1))
                )
            )
        );
        AcquisitionOracle cappedOracle = (k, amt, prog) -> {
            if (k.equals(ore)) {
                return Optional.of(
                    new AcquisitionOption(AcquisitionKind.baseSupply, 1.0, 0.0, 0.0, 0.5, 1.0, 0.0, 5L, "", "ore")
                );
            }
            if (k.equals(hammer)) {
                return Optional.of(new AcquisitionOption(AcquisitionKind.baseSupply, 5.0, 0.0, 0.0, 2.0, "hammer"));
            }
            return Optional.empty();
        };

        // Demand 5 plates: within ore cap (5), requires 0.5 hammer wear.
        PlanningRequest okReq = new PlanningRequest(
            List.of(new TargetDemand(plate, 5L)),
            new PlanningContext(
                InventorySnapshot.empty,
                fac(ownedCraftingTable()),
                cappedOracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        ConeModel okCone = new ConeExtractor(g).extract(okReq, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp okLp = ConeLpBuilder.build(
            okCone,
            okReq,
            okReq.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );
        RevisedSimplexSolver.SolveResult okRes = RevisedSimplexSolver.solve(okLp.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, okRes.status());
        assertEquals(0.5, sumByKindAndRes(okLp, okRes.primal(), ConeLpBuilder.ColumnKind.acquire, okCone.localRes(hammer)), 1e-6);

        // Demand 10 plates: exceeds guaranteedQuantity = 5 => infeasible!
        PlanningRequest overReq = new PlanningRequest(
            List.of(new TargetDemand(plate, 10L)),
            okReq.context(),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        ConeModel overCone = new ConeExtractor(g).extract(overReq, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp overLp = ConeLpBuilder.build(
            overCone,
            overReq,
            overReq.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );
        RevisedSimplexSolver.SolveResult overRes = RevisedSimplexSolver.solve(overLp.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.infeasible, overRes.status());
    }

    @Test
    void freeBaseResourceStaysInStoichiometryAndProtectedStockAvoidsTagBurn() {
        ComponentStackKey water = fluid("minecraft:water");
        ComponentStackKey ice = item("minecraft:ice");
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey diamond = item("minecraft:diamond");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph g = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "freeze",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(water, 1000L)),
                    List.of(out(ice, 1L))
                ),
                rec(
                    "minecraft:crafting",
                    "make_widget",
                    List.of("minecraft:crafting_table"),
                    List.of(tagSlot("c:gems_or_metals", List.of(diamond, iron), 1L), slot(ice, 1L)),
                    List.of(out(widget, 1L))
                )
            )
        );
        InventorySnapshot inv = new InventorySnapshot(
            new StockLedger(Map.of(diamond, 10L)),
            StockLedger.empty,
            Map.of(),
            Map.of(),
            Set.of(),
            Set.of(diamond)
        );
        PlanningProfile strictProfile = PlanningProfile.defaultBalanced()
                .withModifiers(PreferenceModifiers.defaults.withStockMode(PreferenceModifiers.StockReferenceMode.protectedStrict));
        var guidance = DefaultHumanGuidanceView.of(
            List.of(new ResourceRule("free_water", GuidanceScope.worldSave, RuleStrength.softPrefer, water, true))
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(widget, 3L)),
            new PlanningContext(
                inv,
                fac(ownedCraftingTable()),
                new DefaultAcquisitionOracle(g, guidance),
                guidance,
                ProgressionState.overworldDefault
            ),
            strictProfile,
            PlanningBudget.defaultInteractive()
        );
        ConeModel cone = new ConeExtractor(g).extract(req, Set.of(), testBudget());
        ConeLpBuilder.BuiltConeLp built = ConeLpBuilder.build(
            cone,
            req,
            req.profile().weights(),
            DefaultCostMetadataProvider.instance,
            ConeLpBuilder.BuildOptions.defaults,
            ConeLpBuilder.IrlsState.initial
        );
        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(built.problem(), null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        assertEquals(0.0, sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.stock, cone.localRes(diamond)), 1e-6);
        assertEquals(3.0, sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(iron)), 1e-6);
        assertEquals(3000.0, sumByKindAndRes(built, res.primal(), ConeLpBuilder.ColumnKind.acquire, cone.localRes(water)), 1e-6);
    }

    private static WorkBudget testBudget() {
        return new WorkBudget(System.nanoTime(), 5_000_000_000L, 10_000_000_000L, 100_000L);
    }

    private static PlanningRequest buildReq(
        CompiledRecipeGraph g,
        List<TargetDemand> targets,
        InventorySnapshot inv,
        List<GuidanceRule> rules
    ) {
        var guidance = DefaultHumanGuidanceView.of(rules);
        return new PlanningRequest(
            targets,
            new PlanningContext(
                inv,
                fac(ownedCraftingTable()),
                new DefaultAcquisitionOracle(g, guidance),
                guidance,
                ProgressionState.overworldDefault
            ),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
    }

    private static double sumByKindAndRes(
        ConeLpBuilder.BuiltConeLp built,
        double[] primal,
        ConeLpBuilder.ColumnKind kind,
        int localRes
    ) {
        double sum = 0.0;
        ConeLpBuilder.ColumnMeta[] cols = built.columns();
        for (int j = 0; j < cols.length; j++) {
            if (cols[j].kind() == kind && cols[j].primaryId() == localRes) {
                sum += primal[j];
            }
        }
        return sum;
    }
}
