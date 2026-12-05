package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionEstimate;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.cost.StageDistribution;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.spi.AcquisitionEstimatorSpi;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.CycleRationalizer;
import dev.vfyjxf.cirrus.planning.core.lp.UnifiedConePlanner;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import dev.vfyjxf.cirrus.planning.normalize.JeiRecipeNormalizer;
import net.minecraft.resources.ResourceLocation;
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
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.itemTag;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.machine;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ns;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedCraftingTable;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalystAndCycleCutRegressionTest {

    @Test
    void unbootstrappableCatalystCutsAndSwitchesToAlternativeRoute() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey emptyVessel = item("mod:empty_vessel");
        ComponentStackKey fullVessel = item("mod:full_vessel");
        ComponentStackKey blockedCat = item("mod:conserved_only_catalyst");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // blockedCat is finite-tier in ConeExtractor via a zero-consumption conserved container loop,
                // so LP sees it as producible, but strict bootstrap rejects the perpetual loop and emits cut_missing_catalyst.
                rec(
                    "minecraft:crafting",
                    "fill_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(emptyVessel, 1)),
                    List.of(out(fullVessel, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_vessel_for_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVessel, 1)),
                    List.of(out(emptyVessel, 1), out(blockedCat, 1))
                ),
                // Cheap route uses blockedCat
                rec(
                    "minecraft:crafting",
                    "cheap_widget_with_broken_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(blockedCat)),
                    List.of(out(widget, 1))
                ),
                // Fallback route is more expensive in cobble, needs no catalyst
                rec(
                    "minecraft:crafting",
                    "alt_widget_no_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 16)),
                    List.of(out(widget, 1))
                )
            )
        );

        InventorySnapshot withVessel = new InventorySnapshot(new StockLedger(Map.of(emptyVessel, 1L)), StockLedger.empty);
        PlanningRequest req = makeRequest(graph, widget, 2L, withVessel);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph, req, new ObjectivePreset[]{
                    ObjectivePreset.autoSmart, ObjectivePreset.stayAtBase
            }
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        ProductionPlan plan = outcome.candidates().get(0);
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(plan, req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        assertEquals(32L, plan.preparation().toAcquireFromWorld().amountOf(cobble));
        assertTrue(
            outcome.attemptDiagnostics().stream().anyMatch(d -> "cut_missing_catalyst".equals(d.schedOutcome())),
            () -> "Expected cut_missing_catalyst diagnostic, got: " + outcome.attemptDiagnostics()
        );
    }

    @Test
    void multiCandidateCatalystSlotSwitchesToValidCandidateWithoutOverMaskingRecipe() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey emptyVessel = item("mod:empty_vessel");
        ComponentStackKey fullVessel = item("mod:full_vessel");
        ComponentStackKey brokenTool = item("mod:broken_tool");
        ComponentStackKey goodTool = item("mod:good_tool");
        ComponentStackKey widget = item("mod:widget");

        RawIngredientSlot toolCatSlot = new RawIngredientSlot(
            Optional.of(itemTag("mod:tools")),
            List.of(brokenTool, goodTool),
            0L,
            SlotMatchMode.identity,
            0,
            1
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // brokenTool is LP-reachable via a zero-consumption container loop (unbootstrappable in strict mode)
                rec(
                    "minecraft:crafting",
                    "fill_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(emptyVessel, 1)),
                    List.of(out(fullVessel, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_vessel_for_tool",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVessel, 1)),
                    List.of(out(emptyVessel, 1), out(brokenTool, 1))
                ),
                // goodTool is legitimately craftable from iron
                rec(
                    "minecraft:crafting",
                    "make_good_tool",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(iron, 4)),
                    List.of(out(goodTool, 1))
                ),
                // Single recipe for widget accepts either brokenTool or goodTool as catalyst
                rec(
                    "minecraft:crafting",
                    "make_widget",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 2), toolCatSlot),
                    List.of(out(widget, 1))
                )
            )
        );

        InventorySnapshot withVessel = new InventorySnapshot(new StockLedger(Map.of(emptyVessel, 1L)), StockLedger.empty);
        PlanningRequest req = makeRequest(graph, widget, 3L, withVessel);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        ProductionPlan plan = outcome.candidates().get(0);
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(plan, req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        assertEquals(
            6L,
            plan.preparation().toAcquireFromWorld().amountOf(cobble),
            () -> "steps=" + plan.steps() + ", diags=" + outcome.attemptDiagnostics()
        );
        assertEquals(
            4L,
            plan.preparation().toAcquireFromWorld().amountOf(iron),
            () -> "steps=" + plan.steps()
        );
    }

    @Test
    void catalystBootstrapLocalCutResolvesPerpetualLoopInsideCatalystSubLp() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey token = item("mod:token");
        ComponentStackKey fullToken = item("mod:full_token");
        ComponentStackKey catLens = item("mod:lens");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // Zero-consumption perpetual loop that produces catLens for free in LP relaxation
                rec(
                    "minecraft:crafting",
                    "charge_token",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(token, 1)),
                    List.of(out(fullToken, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "discharge_token_for_lens",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullToken, 1)),
                    List.of(out(token, 1), out(catLens, 1))
                ),
                // Legitimate way to craft catLens
                rec(
                    "minecraft:crafting",
                    "craft_lens_real",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(iron, 6)),
                    List.of(out(catLens, 1))
                ),
                // Target widget requires catLens as catalyst
                rec(
                    "minecraft:crafting",
                    "craft_widget",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(catLens)),
                    List.of(out(widget, 1))
                )
            )
        );

        InventorySnapshot withToken = new InventorySnapshot(new StockLedger(Map.of(token, 1L)), StockLedger.empty);
        PlanningRequest req = makeRequest(graph, widget, 2L, withToken);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        ProductionPlan plan = outcome.candidates().get(0);
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(plan, req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        assertEquals(
            2L,
            plan.preparation().toAcquireFromWorld().amountOf(cobble),
            () -> "steps=" + plan.steps() + ", diags=" + outcome.attemptDiagnostics()
        );
        assertEquals(
            6L,
            plan.preparation().toAcquireFromWorld().amountOf(iron),
            () -> "steps=" + plan.steps()
        );
    }

    @Test
    void conservedContainerCutIsCachedAcrossPresetsAndPreservesFallbackWhenOnlyRoute() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey emptyVessel = item("mod:empty_vessel");
        ComponentStackKey fullVessel = item("mod:full_vessel");
        ComponentStackKey widget = item("mod:widget");

        // Case A: Conserved container loop + valid alternative -> cut once and cached across presets
        CompiledRecipeGraph graphWithAlt = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "fill_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(emptyVessel, 1)),
                    List.of(out(fullVessel, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVessel, 1)),
                    List.of(out(emptyVessel, 1), out(widget, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "craft_widget_real",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 12)),
                    List.of(out(widget, 1))
                )
            )
        );

        InventorySnapshot withVessel = new InventorySnapshot(new StockLedger(Map.of(emptyVessel, 1L)), StockLedger.empty);
        PlanningRequest reqWithAlt = makeRequest(graphWithAlt, widget, 2L, withVessel);
        UnifiedConePlanner.PortfolioOutcome outWithAlt = solvePortfolio(
            graphWithAlt, reqWithAlt, new ObjectivePreset[]{
                    ObjectivePreset.autoSmart, ObjectivePreset.stayAtBase, ObjectivePreset.factoryScale
            }
        );

        assertFalse(outWithAlt.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outWithAlt.unmetReasons());
        long containerCuts = outWithAlt.attemptDiagnostics().stream()
                .filter(d -> "cut_conserved_container".equals(d.schedOutcome()))
                .count();
        assertTrue(containerCuts <= 1L, () -> "Conserved container cut should be cached across presets, got " + containerCuts);

        // Case B: Only route is conserved container loop -> fallback allowConservedContainerLoops=true succeeds
        CompiledRecipeGraph graphOnlyLoop = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "fill_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(emptyVessel, 1)),
                    List.of(out(fullVessel, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVessel, 1)),
                    List.of(out(emptyVessel, 1), out(widget, 1))
                )
            )
        );
        PlanningRequest reqOnlyLoop = makeRequest(graphOnlyLoop, widget, 2L, withVessel);
        UnifiedConePlanner.PortfolioOutcome outOnlyLoop = solvePortfolio(
            graphOnlyLoop,
            reqOnlyLoop,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );
        assertFalse(outOnlyLoop.candidates().isEmpty(), () -> "Fallback conserved container loop should succeed");
        VerificationCertificate certOnlyLoop = new DefaultPlanVerifier(graphOnlyLoop).verify(
            outOnlyLoop.candidates().get(0),
            reqOnlyLoop
        );
        assertTrue(certOnlyLoop.valid(), () -> "Fallback plan failed verification: " + certOnlyLoop.violations());
    }

    @Test
    void cycleRationalizerMultiScaleConservesInternalResourcesOnTightFractionalCycle() {
        List<CycleRationalizer.BoundSinglyStep> steps = List.of(
            new CycleRationalizer.BoundSinglyStep(0, Map.of(0, 3L), Map.of(1, 2L, 99, 1L)),
            new CycleRationalizer.BoundSinglyStep(1, Map.of(1, 5L), Map.of(2, 7L)),
            new CycleRationalizer.BoundSinglyStep(2, Map.of(2, 7L), Map.of(0, 10L))
        );
        double[] flows = new double[]{1.0 / 3.0, 2.0 / 15.0, 2.0 / 15.0};
        CycleRationalizer.RationalizedCycle rat = CycleRationalizer.rationalize(steps, flows, Set.of(0, 1, 2));

        assertNotNull(rat, "CycleRationalizer should rationalize tight 3-step fractional cycle");
        assertTrue(rat.netDelta().getOrDefault(0, 0L) >= 0L, "Internal resource 0 must be conserved");
        assertTrue(rat.netDelta().getOrDefault(1, 0L) >= 0L, "Internal resource 1 must be conserved");
        assertTrue(rat.netDelta().getOrDefault(2, 0L) >= 0L, "Internal resource 2 must be conserved");
        assertTrue(rat.netDelta().getOrDefault(99, 0L) > 0L, "Target export 99 must be strictly positive");
    }

    @Test
    void jeiNormalizerDoesNotFalsePositiveExplicitIdIntermediateRecipesWhileStillFlaggingSyntheticDisplays() {
        ComponentStackKey rawOre = item("minecraft:raw_gold");
        ComponentStackKey moltenGold = fluid("mod:molten_gold");
        ComponentStackKey goldNugget = item("minecraft:gold_nugget");
        ComponentStackKey nuggetMold = item("mod:nugget_mold");

        RawRecipeRecord nativeAnchor = new RawRecipeRecord(
            ns("minecraft:crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("vanilla:expensive_nugget")),
            List.of(machine("minecraft:crafting_table")),
            List.of(slot(rawOre, 9)),
            List.of(out(goldNugget, 1)),
            Map.of(),
            1L,
            Set.of(RecipeSystemTags.vanilla),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );
        RawRecipeRecord meltGold = new RawRecipeRecord(
            ns("jei:category/mod/melter"),
            "jei_fallback",
            Optional.of(ResourceLocation.parse("mod:melter/gold")),
            List.of(machine("mod:melter")),
            List.of(slot(rawOre, 1)),
            List.of(out(moltenGold, 90)),
            Map.of(),
            2L,
            Set.of(RecipeSystemTags.jeiFallback),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            1.0,
            Optional.empty(),
            false
        );
        RawRecipeRecord explicitSolidifier = new RawRecipeRecord(
            ns("jei:category/mod/solidifier"),
            "jei_fallback",
            Optional.of(ResourceLocation.parse("mod:solidifier/gold_nugget")),
            List.of(machine("mod:solidifier")),
            List.of(slot(moltenGold, 10), catalystSlot(nuggetMold)),
            List.of(out(goldNugget, 1)),
            Map.of(),
            3L,
            Set.of(RecipeSystemTags.jeiFallback),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            1.0,
            Optional.empty(),
            false
        );
        RawRecipeRecord syntheticDisplay = new RawRecipeRecord(
            ns("jei:category/mod/shop"),
            "jei_fallback",
            Optional.empty(),
            List.of(machine("mod:shop")),
            List.of(slot(rawOre, 1)),
            List.of(out(goldNugget, 1)),
            Map.of(),
            4L,
            Set.of(RecipeSystemTags.jeiFallback),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            1.0,
            Optional.empty(),
            false
        );

        var norm = JeiRecipeNormalizer.normalize(
            List.of(nativeAnchor, meltGold, explicitSolidifier, syntheticDisplay),
            List.of(),
            List.of()
        );
        RawRecipeRecord outSolidifier = norm.normalizedRecords().get(2);
        RawRecipeRecord outSynthetic = norm.normalizedRecords().get(3);

        assertFalse(
            outSolidifier.canonicalTags().contains(CanonicalRecipeTag.suspiciousJei),
            () -> "Explicit-ID intermediate JEI recipe should not be suspiciousJei, phi=" + outSolidifier.structuralFidelity()
        );
        assertTrue(
            outSolidifier.structuralFidelity() >= 0.60,
            () -> "Expected phi >= 0.60, got " + outSolidifier.structuralFidelity()
        );
        assertTrue(
            outSynthetic.canonicalTags().contains(CanonicalRecipeTag.suspiciousJei),
            () -> "Synthetic ID-less JEI display undercutting anchor must remain suspiciousJei, phi="
                    + outSynthetic.structuralFidelity()
        );
    }

    @Test
    void crossPhaseMachineProvisioningRespectsMainPhaseProducerWithoutNegativeStock() {
        ComponentStackKey rawCrystal = item("mod:raw_crystal");
        ComponentStackKey chargedCrystal = item("mod:charged_crystal");
        ComponentStackKey pressMachine = item("mod:press");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // Batch-2 producer in main phase (creates surplus chargedCrystal needed by machine provisioning)
                rec(
                    "minecraft:crafting",
                    "charge_crystal_pair",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(rawCrystal, 2)),
                    List.of(out(chargedCrystal, 2))
                ),
                // Machine item crafted from chargedCrystal (provisioned in a child phase)
                rec(
                    "minecraft:crafting",
                    "craft_press",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(chargedCrystal, 1)),
                    List.of(out(pressMachine, 1))
                ),
                // Main target crafted in unowned pressMachine, also consuming chargedCrystal
                rec(
                    "mod:pressing",
                    "press_widget",
                    List.of("mod:press"),
                    List.of(slot(chargedCrystal, 1)),
                    List.of(out(widget, 1))
                )
            )
        );

        PlanningRequest req = makeRequest(graph, widget, 1L, InventorySnapshot.empty);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        ProductionPlan plan = outcome.candidates().get(0);
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(plan, req);
        assertTrue(cert.valid(), () -> "Verifier failed (expected no ERR_NEGATIVE_STOCK): " + cert.violations());
    }

    @Test
    void blockedCatalystPropagatesIntoMachineProvisioningSubLp() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey iron = item("minecraft:iron_ingot");
        ComponentStackKey emptyVessel = item("mod:empty_vessel");
        ComponentStackKey fullVessel = item("mod:full_vessel");
        ComponentStackKey brokenCat = item("mod:broken_cat");
        ComponentStackKey specialBench = item("mod:special_bench");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // Unbootstrappable catalyst (strict mode rejects conserved container loop)
                rec(
                    "minecraft:crafting",
                    "fill_vessel",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(emptyVessel, 1)),
                    List.of(out(fullVessel, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_vessel_for_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVessel, 1)),
                    List.of(out(emptyVessel, 1), out(brokenCat, 1))
                ),
                // Cheap widget route uses brokenCat directly (triggers first cut_missing_catalyst)
                rec(
                    "minecraft:crafting",
                    "widget_via_broken_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(brokenCat)),
                    List.of(out(widget, 1))
                ),
                // Alt widget route requires unowned specialBench
                rec(
                    "mod:special",
                    "widget_via_special_bench",
                    List.of("mod:special_bench"),
                    List.of(slot(cobble, 4)),
                    List.of(out(widget, 1))
                ),
                // Cheap specialBench craft also uses brokenCat (must be blocked inside provisionAllMachines sub-LP!)
                rec(
                    "minecraft:crafting",
                    "bench_via_broken_cat",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(iron, 1), catalystSlot(brokenCat)),
                    List.of(out(specialBench, 1))
                ),
                // Real specialBench craft without brokenCat
                rec(
                    "minecraft:crafting",
                    "bench_real",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(iron, 8)),
                    List.of(out(specialBench, 1))
                )
            )
        );

        InventorySnapshot withVessel = new InventorySnapshot(new StockLedger(Map.of(emptyVessel, 1L)), StockLedger.empty);
        PlanningRequest req = makeRequest(graph, widget, 2L, withVessel);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        ProductionPlan plan = outcome.candidates().get(0);
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(plan, req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        long missingCatCuts = outcome.attemptDiagnostics().stream()
                .filter(d -> "cut_missing_catalyst".equals(d.schedOutcome()))
                .count();
        assertEquals(
            1L,
            missingCatCuts,
            () -> "Expected exactly 1 cut_missing_catalyst (blockedCatalysts propagated into sub-LP), got "
                    + outcome.attemptDiagnostics()
        );
        assertEquals(8L, plan.preparation().toAcquireFromWorld().amountOf(iron));
    }

    @Test
    void satisfyAllCatalystsBatchCollectsMultipleUnbootstrappableCatalystsInSingleCutRound() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey vesselA = item("mod:vessel_a");
        ComponentStackKey fullVesselA = item("mod:full_vessel_a");
        ComponentStackKey vesselB = item("mod:vessel_b");
        ComponentStackKey fullVesselB = item("mod:full_vessel_b");
        ComponentStackKey catA = item("mod:cat_a");
        ComponentStackKey catB = item("mod:cat_b");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                rec(
                    "minecraft:crafting",
                    "fill_a",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(vesselA, 1)),
                    List.of(out(fullVesselA, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_a",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVesselA, 1)),
                    List.of(out(vesselA, 1), out(catA, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "fill_b",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(vesselB, 1)),
                    List.of(out(fullVesselB, 1))
                ),
                rec(
                    "minecraft:crafting",
                    "drain_b",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(fullVesselB, 1)),
                    List.of(out(vesselB, 1), out(catB, 1))
                ),
                // Cheapest route needs BOTH catA and catB
                rec(
                    "minecraft:crafting",
                    "widget_both_cats",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(catA), catalystSlot(catB)),
                    List.of(out(widget, 1))
                ),
                // Second cheapest route needs only catB (must be skipped in round 2 if round 1 batch-blocked both!)
                rec(
                    "minecraft:crafting",
                    "widget_cat_b_only",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 4), catalystSlot(catB)),
                    List.of(out(widget, 1))
                ),
                // Valid route needs no catalyst
                rec(
                    "minecraft:crafting",
                    "widget_valid",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 16)),
                    List.of(out(widget, 1))
                )
            )
        );

        InventorySnapshot withVessels = new InventorySnapshot(
            new StockLedger(Map.of(vesselA, 1L, vesselB, 1L)),
            StockLedger.empty
        );
        PlanningRequest req = makeRequest(graph, widget, 2L, withVessels);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(outcome.candidates().get(0), req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        long missingCatCuts = outcome.attemptDiagnostics().stream()
                .filter(d -> "cut_missing_catalyst".equals(d.schedOutcome()))
                .count();
        assertEquals(
            1L,
            missingCatCuts,
            () -> "Expected 1 batch cut_missing_catalyst blocking both catA and catB, got " + outcome.attemptDiagnostics()
        );
    }

    @Test
    void unseedableCatalystCycleBlocksCatalystInOneCutInsteadOfCuttingEachVariant() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey unseedableCat = item("mod:unseedable_resonator");
        ComponentStackKey shard = item("mod:resonator_shard");
        ComponentStackKey widget = item("mod:widget");

        List<RawRecipeRecord> recipes = new ArrayList<>();
        // Cycle producing unseedableCat from shard, and shard from 5 variant recipes that all require unseedableCat as catalyst.
        recipes.add(
            rec(
                "minecraft:crafting",
                "assemble_resonator",
                List.of("minecraft:crafting_table"),
                List.of(slot(shard, 1)),
                List.of(out(unseedableCat, 1))
            )
        );
        for (int i = 0; i < 5; i++) {
            recipes.add(
                rec(
                    "minecraft:crafting",
                    "resonator_variant_" + i,
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(unseedableCat)),
                    List.of(out(shard, 1), out(widget, 1))
                )
            );
        }
        // Legitimate alternative without unseedableCat
        recipes.add(
            rec(
                "minecraft:crafting",
                "widget_legit",
                List.of("minecraft:crafting_table"),
                List.of(slot(cobble, 20)),
                List.of(out(widget, 1))
            )
        );

        CompiledRecipeGraph graph = PlanningTestSupport.compile(recipes);
        PlanningRequest req = makeRequest(graph, widget, 2L, InventorySnapshot.empty);
        UnifiedConePlanner.PortfolioOutcome outcome = solvePortfolio(
            graph,
            req,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );

        assertFalse(outcome.candidates().isEmpty(), () -> "Expected feasible plan, unmet=" + outcome.unmetReasons());
        VerificationCertificate cert = new DefaultPlanVerifier(graph).verify(outcome.candidates().get(0), req);
        assertTrue(cert.valid(), () -> "Verifier failed: " + cert.violations());
        long totalCuts = outcome.attemptDiagnostics().stream()
                .filter(d -> d.schedOutcome().startsWith("cut_"))
                .count();
        assertTrue(
            totalCuts <= 2L,
            () -> "Expected <= 2 cuts by blocking unseedable catalyst instead of 5 variant cuts, got "
                    + outcome.attemptDiagnostics()
        );
    }

    @Test
    void highPenaltyAcquisitionEstimatorPrefersSurvivalRouteUnlessOverriddenByPlayer() {
        ComponentStackKey cobble = item("minecraft:cobblestone");
        ComponentStackKey creativeTank = item("mekanism:creative_fluid_tank");
        ComponentStackKey widget = item("mod:widget");

        CompiledRecipeGraph graph = PlanningTestSupport.compile(
            List.of(
                // Shortcut recipe using creativeTank as catalyst
                rec(
                    "minecraft:crafting",
                    "widget_via_creative_tank",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 1), catalystSlot(creativeTank)),
                    List.of(out(widget, 1))
                ),
                // Normal survival recipe using more cobblestone
                rec(
                    "minecraft:crafting",
                    "widget_survival",
                    List.of("minecraft:crafting_table"),
                    List.of(slot(cobble, 16)),
                    List.of(out(widget, 1))
                )
            )
        );

        AcquisitionEstimatorSpi creativePenaltySpi = new AcquisitionEstimatorSpi() {
            @Override
            public String estimatorId() {
                return "test:creative_penalty";
            }

            @Override
            public int priority() {
                return 100;
            }

            @Override
            public Optional<AcquisitionEstimate> estimate(
                ComponentStackKey resource,
                long quantity,
                PlanningContext context
            ) {
                if (!resource.withoutComponents().equals(creativeTank)) {
                    return Optional.empty();
                }
                double penalty = 100_000.0 * Math.max(1L, quantity);
                return Optional.of(
                    new AcquisitionEstimate(
                        AcquisitionKind.manualGather,
                        100_000.0,
                        penalty,
                        penalty,
                        0.0,
                        100_000.0,
                        0.0,
                        Long.MAX_VALUE / 4L,
                        "test:creative",
                        "1",
                        "test",
                        estimatorId()
                    )
                );
            }
        };

        // Default policy: avoids creativeTank and picks normal survival route (16 cobble)
        var emptyGuidance = DefaultHumanGuidanceView.empty();
        var defaultOracle = new DefaultAcquisitionOracle(
            graph,
            BaseBoundarySnapshot.empty,
            emptyGuidance,
            List.of(creativePenaltySpi),
            null,
            true
        );
        PlanningContext defaultCtx = new PlanningContext(
            InventorySnapshot.empty,
            fac(ownedCraftingTable()),
            defaultOracle,
            emptyGuidance,
            ProgressionState.overworldDefault
        );
        PlanningContext boundDefaultCtx = new PlanningContext(
            InventorySnapshot.empty,
            fac(ownedCraftingTable()),
            defaultOracle.withSpiContext(defaultCtx),
            emptyGuidance,
            ProgressionState.overworldDefault
        );
        PlanningRequest defaultReq = new PlanningRequest(
            List.of(new TargetDemand(widget, 1L)),
            boundDefaultCtx,
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        UnifiedConePlanner.PortfolioOutcome defaultOut = solvePortfolio(
            graph,
            defaultReq,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );
        assertFalse(defaultOut.candidates().isEmpty());
        ProductionPlan defaultPlan = defaultOut.candidates().get(0);
        assertEquals(0L, defaultPlan.preparation().toAcquireFromWorld().amountOf(creativeTank));
        assertEquals(16L, defaultPlan.preparation().toAcquireFromWorld().amountOf(cobble));

        // Player override (treatAsFreeBaseSource on creativeTank): takes precedence over default SPI penalty
        var playerGuidance = DefaultHumanGuidanceView.of(
            List.of(new ResourceRule("override-creative", GuidanceScope.session, RuleStrength.softPrefer, creativeTank, true))
        );
        var overrideOracle = new DefaultAcquisitionOracle(
            graph,
            BaseBoundarySnapshot.empty,
            playerGuidance,
            List.of(creativePenaltySpi),
            null,
            true
        );
        PlanningContext overrideCtx = new PlanningContext(
            InventorySnapshot.empty,
            fac(ownedCraftingTable()),
            overrideOracle,
            playerGuidance,
            ProgressionState.overworldDefault
        );
        PlanningContext boundOverrideCtx = new PlanningContext(
            InventorySnapshot.empty,
            fac(ownedCraftingTable()),
            overrideOracle.withSpiContext(overrideCtx),
            playerGuidance,
            ProgressionState.overworldDefault
        );
        PlanningRequest overrideReq = new PlanningRequest(
            List.of(new TargetDemand(widget, 1L)),
            boundOverrideCtx,
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
        UnifiedConePlanner.PortfolioOutcome overrideOut = solvePortfolio(
            graph,
            overrideReq,
            new ObjectivePreset[]{ObjectivePreset.autoSmart}
        );
        assertFalse(overrideOut.candidates().isEmpty());
        ProductionPlan overridePlan = overrideOut.candidates().get(0);
        assertEquals(1L, overridePlan.preparation().toAcquireFromWorld().amountOf(creativeTank));
        assertEquals(1L, overridePlan.preparation().toAcquireFromWorld().amountOf(cobble));
    }

    private static RawIngredientSlot catalystSlot(ComponentStackKey key) {
        return new RawIngredientSlot(Optional.empty(), List.of(key), 0L, SlotMatchMode.identity, 0, 1);
    }

    private static PlanningRequest makeRequest(
        CompiledRecipeGraph graph,
        ComponentStackKey target,
        long amount,
        InventorySnapshot inv
    ) {
        FacilitySnapshot facilities = fac(ownedCraftingTable());
        var guidance = DefaultHumanGuidanceView.empty();
        PlanningContext ctx = new PlanningContext(
            inv,
            facilities,
            new DefaultAcquisitionOracle(graph, guidance),
            guidance,
            ProgressionState.overworldDefault
        );
        return new PlanningRequest(
            List.of(new TargetDemand(target, amount)),
            ctx,
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );
    }

    private static UnifiedConePlanner.PortfolioOutcome solvePortfolio(
        CompiledRecipeGraph graph,
        PlanningRequest req,
        ObjectivePreset[] presets
    ) {
        WorkBudget wb = new WorkBudget(System.nanoTime(), 10_000_000_000L, 30_000_000_000L, 200_000L);
        ConeModel cone = new ConeExtractor(graph).extract(req, Set.of(), wb);
        StageDistribution stage = StageDistribution.midBalanced;
        CostWeights primaryWeights = CostWeights.forPreset(presets[0]);
        return UnifiedConePlanner.solvePortfolio(
            cone,
            req,
            presets,
            stage,
            primaryWeights,
            DefaultCostMetadataProvider.instance,
            wb
        );
    }
}
