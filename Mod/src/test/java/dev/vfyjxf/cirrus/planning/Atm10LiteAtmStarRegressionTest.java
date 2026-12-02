package dev.vfyjxf.cirrus.planning;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.BaseContract;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cirrus.planning.core.service.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import dev.vfyjxf.cirrus.planning.normalize.JeiRecipeNormalizer;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end ATM 10 Lite ATM Star and 10^11 dynamic-range Mekanism fluid-chain regressions.
 * Guards scale-free Phase-I pricing, per-row active tolerance, self-seed bootstrap masking,
 * phase-hierarchy DAG ordering, and batched machine provisioning.
 */
class Atm10LiteAtmStarRegressionTest {

    @Test
    void extreme100BillionFluidChainMatchesAtm10LiteScale() {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        ComponentStackKey water = OfflineContentTypes.fluid("minecraft:water");
        ComponentStackKey uranium = OfflineContentTypes.item("mekanism:ingot_uranium");
        ComponentStackKey fissile = OfflineContentTypes.fluid("mekanism:fissile_fuel");
        ComponentStackKey waste = OfflineContentTypes.fluid("mekanism:nuclear_waste");
        ComponentStackKey polonium = OfflineContentTypes.fluid("mekanism:polonium");
        ComponentStackKey antimatter = OfflineContentTypes.fluid("mekanism:antimatter");
        ComponentStackKey pellet = OfflineContentTypes.item("mekanism:pellet_antimatter");
        ComponentStackKey star = OfflineContentTypes.item("allthetweaks:atm_star");

        List<RawRecipeRecord> recs = List.of(
            PlanningTestSupport.rec(
                "mekanism:centrifuging",
                "mekanism:fissile",
                List.of("mekanism:isotopic_centrifuge"),
                List.of(PlanningTestSupport.slot(uranium, 1L)),
                List.of(PlanningTestSupport.out(fissile, 1000L))
            ),
            PlanningTestSupport.rec(
                "mekanismgenerators:fission",
                "mekanismgenerators:fission_water",
                List.of("mekanismgenerators:control_rod_assembly"),
                List.of(PlanningTestSupport.slot(fissile, 1L), PlanningTestSupport.slot(water, 20_000L)),
                List.of(PlanningTestSupport.out(waste, 1L))
            ),
            PlanningTestSupport.rec(
                "mekanism:activating",
                "mekanism:polonium",
                List.of("mekanism:solar_neutron_activator"),
                List.of(PlanningTestSupport.slot(waste, 5L)),
                List.of(PlanningTestSupport.out(polonium, 1L))
            ),
            PlanningTestSupport.rec(
                "mekanism:sps",
                "mekanism:antimatter",
                List.of("mekanism:sps_casing"),
                List.of(PlanningTestSupport.slot(polonium, 1000L)),
                List.of(PlanningTestSupport.out(antimatter, 1L))
            ),
            PlanningTestSupport.rec(
                "mekanism:crystallizing",
                "mekanism:antimatter_pellet",
                List.of("mekanism:chemical_crystallizer"),
                List.of(PlanningTestSupport.slot(antimatter, 1000L)),
                List.of(PlanningTestSupport.out(pellet, 1L))
            ),
            PlanningTestSupport.rec(
                "extendedcrafting:ultimate",
                "allthemods:atm_star",
                List.of("extendedcrafting:ultimate_table"),
                List.of(PlanningTestSupport.slot(pellet, 1L)),
                List.of(PlanningTestSupport.out(star, 1L))
            )
        );
        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        DefaultPlanningService svc = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(star, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(g),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = svc.planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "unmet=" + res.diagnostics().unmetResources());
        assertFalse(res.paretoPlans().isEmpty());
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(g, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : res.paretoPlans()) {
            var cert = verifier.verify(plan, req);
            assertTrue(cert.valid(), () -> "violations=" + cert.violations());
        }
    }

    @Test
    void atm10LiteAtmStarSolvesFeasiblyAndVerifiesWith100BillionWaterChain() throws IOException {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        Path modRoot = SystemInvariantsAndPropertyTest.locateModRoot();
        Path dataRoot = modRoot.resolve("src/testmod/resources/data/cirrus_test");

        Map<String, List<ComponentStackKey>> itemTags = loadItemTags(dataRoot.resolve("tags/item"));
        Map<String, List<MachineEntry>> systemMachines = loadSystemMachines(dataRoot.resolve("mimic_manifest.json"));
        List<RawRecipeRecord> records = loadBulkRecipes(dataRoot.resolve("bulk_recipes.json"), itemTags, systemMachines);

        ComponentStackKey atmStar = OfflineContentTypes.item("allthetweaks:atm_star");

        PlanningBudget ciSafeBudget = new PlanningBudget(
            Duration.ofMillis(1000),
            Duration.ofMillis(5000),
            4000,
            10000,
            3,
            3,
            true,
            true
        );

        // 1. Unfiltered adversarial replay (including ftbquests dupe loops and anvil self-amplifying noise).
        CompiledRecipeGraph rawGraph = new DefaultRecipeGraphCompiler()
                .compile(new RawRecipeCatalogSnapshot(1L, records), DefaultSystemAdmissionPolicy.defaults());
        PlanningRequest rawReq = new PlanningRequest(
            List.of(new TargetDemand(atmStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(rawGraph),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            ciSafeBudget
        );
        PlanningResult rawRes = new DefaultPlanningService(rawGraph, DefaultCostMetadataProvider.instance)
                .planOnce(rawReq);
        assertEquals(PlanningStatus.feasible, rawRes.status(), () -> "raw unmet=" + rawRes.diagnostics().unmetResources());
        assertFalse(rawRes.paretoPlans().isEmpty());
        DefaultPlanVerifier rawVerifier = new DefaultPlanVerifier(rawGraph, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : rawRes.paretoPlans()) {
            var cert = rawVerifier.verify(plan, rawReq);
            assertTrue(cert.valid(), () -> "Raw ATM10Lite verifier violations: " + cert.violations());
        }

        // 2. Real ATM 10 Lite profile: display-only ftbquests/anvil excluded + 100B mB water Mekanism
        // fission -> polonium -> SPS antimatter -> pellet_antimatter chain grafted into the full graph.
        List<RawRecipeRecord> fullWith100BWater = new ArrayList<>(records.size() + 8);
        for (RawRecipeRecord r : records) {
            String sys = r.systemId().toString();
            if (sys.contains("ftbquests/quest") || sys.contains("minecraft/anvil")) {
                continue;
            }
            fullWith100BWater.add(r);
        }
        ComponentStackKey water = OfflineContentTypes.fluid("minecraft:water");
        ComponentStackKey uranium = OfflineContentTypes.item("mekanism:ingot_uranium");
        ComponentStackKey fissile = OfflineContentTypes.fluid("mekanism:fissile_fuel");
        ComponentStackKey waste = OfflineContentTypes.fluid("mekanism:nuclear_waste");
        ComponentStackKey polonium = OfflineContentTypes.fluid("mekanism:polonium");
        ComponentStackKey antimatter = OfflineContentTypes.fluid("mekanism:antimatter");
        ComponentStackKey pellet = OfflineContentTypes.item("mekanism:pellet_antimatter");
        fullWith100BWater.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/centrifuging",
                "mekanism:processing/uranium/fissile_fuel",
                List.of("mekanism:isotopic_centrifuge"),
                List.of(PlanningTestSupport.slot(uranium, 1L)),
                List.of(PlanningTestSupport.out(fissile, 1000L))
            )
        );
        fullWith100BWater.add(
            PlanningTestSupport.rec(
                "jei:category/mekanismgenerators/fission",
                "mekanismgenerators:fission/water",
                List.of("mekanismgenerators:control_rod_assembly"),
                List.of(PlanningTestSupport.slot(fissile, 1L), PlanningTestSupport.slot(water, 20_000L)),
                List.of(PlanningTestSupport.out(waste, 1L))
            )
        );
        fullWith100BWater.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/activating",
                "mekanism:processing/lategame/polonium",
                List.of("mekanism:solar_neutron_activator"),
                List.of(PlanningTestSupport.slot(waste, 5L)),
                List.of(PlanningTestSupport.out(polonium, 1L))
            )
        );
        fullWith100BWater.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/sps_casing",
                "mekanism:sps/antimatter",
                List.of("mekanism:sps_casing"),
                List.of(PlanningTestSupport.slot(polonium, 1000L)),
                List.of(PlanningTestSupport.out(antimatter, 1L))
            )
        );
        fullWith100BWater.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/crystallizing",
                "mekanism:processing/lategame/antimatter_pellet/from_gas",
                List.of("mekanism:chemical_crystallizer"),
                List.of(PlanningTestSupport.slot(antimatter, 1000L)),
                List.of(PlanningTestSupport.out(pellet, 1L))
            )
        );

        CompiledRecipeGraph fullGraph = new DefaultRecipeGraphCompiler()
                .compile(new RawRecipeCatalogSnapshot(2L, fullWith100BWater), DefaultSystemAdmissionPolicy.defaults());
        PlanningRequest fullReq = new PlanningRequest(
            List.of(new TargetDemand(atmStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(fullGraph),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult fullRes = new DefaultPlanningService(fullGraph, DefaultCostMetadataProvider.instance)
                .planOnce(fullReq);
        assertEquals(PlanningStatus.feasible, fullRes.status(), () -> "unmet=" + fullRes.diagnostics().unmetResources());
        assertFalse(fullRes.paretoPlans().isEmpty());
        assertTrue(
            fullRes.paretoPlans().get(0).steps().size() < 800,
            () -> "Expected compact deduplicated ATM Star plan (< 800 steps), got "
                    + fullRes.paretoPlans().get(0).steps().size()
        );
        DefaultPlanVerifier fullVerifier = new DefaultPlanVerifier(fullGraph, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : fullRes.paretoPlans()) {
            var cert = fullVerifier.verify(plan, fullReq);
            assertTrue(cert.valid(), () -> "Full ATM10Lite+100BWater verifier violations: " + cert.violations());
        }
    }

    @Test
    void atm10LiteRealMekanismCondenserBoundaryAndCyclesSolveFeasibly() throws IOException {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        Path modRoot = SystemInvariantsAndPropertyTest.locateModRoot();
        Path dataRoot = modRoot.resolve("src/testmod/resources/data/cirrus_test");

        Map<String, List<ComponentStackKey>> itemTags = loadItemTags(dataRoot.resolve("tags/item"));
        Map<String, List<MachineEntry>> systemMachines = loadSystemMachines(dataRoot.resolve("mimic_manifest.json"));
        List<RawRecipeRecord> records = loadBulkRecipes(dataRoot.resolve("bulk_recipes.json"), itemTags, systemMachines);

        List<RawRecipeRecord> realProfile = new ArrayList<>(records.size() + 32);
        for (RawRecipeRecord r : records) {
            String sys = r.systemId().toString();
            if (sys.contains("ftbquests/quest") || sys.contains("minecraft/anvil")) {
                continue;
            }
            realProfile.add(r);
        }

        // Exact Mekanism chemical/fluid chains + steam byproduct + rotary cycles + substrate self-amplification + AE2 condenser.
        ComponentStackKey water = OfflineContentTypes.fluid("minecraft:water");
        ComponentStackKey steam = OfflineContentTypes.fluid("mekanism:steam");
        ComponentStackKey sulfurBlock = OfflineContentTypes.item("alltheores:sulfur_block");
        ComponentStackKey dustSulfur = OfflineContentTypes.item("mekanism:dust_sulfur");
        ComponentStackKey blockFluorite = OfflineContentTypes.item("mekanism:block_fluorite");
        ComponentStackKey dustFluorite = OfflineContentTypes.item("mekanism:dust_fluorite");
        ComponentStackKey sulfuricAcid = OfflineContentTypes.fluid("mekanism:sulfuric_acid");
        ComponentStackKey hydrofluoricAcid = OfflineContentTypes.fluid("mekanism:hydrofluoric_acid");
        ComponentStackKey uraniumOxide = OfflineContentTypes.fluid("mekanism:uranium_oxide");
        ComponentStackKey uraniumHex = OfflineContentTypes.fluid("mekanism:uranium_hexafluoride");
        ComponentStackKey fissile = OfflineContentTypes.fluid("mekanism:fissile_fuel");
        ComponentStackKey waste = OfflineContentTypes.fluid("mekanism:nuclear_waste");
        ComponentStackKey spentWaste = OfflineContentTypes.fluid("mekanism:spent_nuclear_waste");
        ComponentStackKey polonium = OfflineContentTypes.fluid("mekanism:polonium");
        ComponentStackKey pelletPolonium = OfflineContentTypes.item("mekanism:pellet_polonium");
        ComponentStackKey antimatter = OfflineContentTypes.fluid("mekanism:antimatter");
        ComponentStackKey pelletAntimatter = OfflineContentTypes.item("mekanism:pellet_antimatter");
        ComponentStackKey brine = OfflineContentTypes.fluid("mekanism:brine");
        ComponentStackKey lithiumFluid = OfflineContentTypes.fluid("mekanism:lithium");
        ComponentStackKey lithiumGas = OfflineContentTypes.fluid("mekanism:lithium_gas");
        ComponentStackKey dustLithium = OfflineContentTypes.item("mekanism:dust_lithium");
        ComponentStackKey hydrogen = OfflineContentTypes.fluid("mekanism:hydrogen");
        ComponentStackKey oxygen = OfflineContentTypes.fluid("mekanism:oxygen");
        ComponentStackKey ethene = OfflineContentTypes.fluid("mekanism:ethene");
        ComponentStackKey etheneLiquid = OfflineContentTypes.fluid("mekanism:ethene_liquid");
        ComponentStackKey bioFuel = OfflineContentTypes.item("mekanism:bio_fuel");
        ComponentStackKey substrate = OfflineContentTypes.item("mekanism:substrate");
        ComponentStackKey hdpePellet = OfflineContentTypes.item("mekanism:hdpe_pellet");
        ComponentStackKey singularity = OfflineContentTypes.item("ae2:singularity");
        ComponentStackKey matterBall = OfflineContentTypes.item("ae2:matter_ball");
        ComponentStackKey cell1k = OfflineContentTypes.item("ae2:cell_component_1k");
        ComponentStackKey cell64k = OfflineContentTypes.item("ae2:cell_component_64k");
        ComponentStackKey atmStar = OfflineContentTypes.item("allthetweaks:atm_star");

        // Electrolytic separator, substrate bootstrap + self-amplifying cycle, HDPE pellet
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/separating", "mekanism:separator/water",
                List.of("mekanism:electrolytic_separator"),
                List.of(PlanningTestSupport.slot(water, 2L)),
                List.of(PlanningTestSupport.out(hydrogen, 2L), PlanningTestSupport.out(oxygen, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/reaction", "mekanism:reaction/substrate/water_hydrogen",
                List.of("mekanism:pressurized_reaction_chamber"),
                List.of(PlanningTestSupport.slot(hydrogen, 100L), PlanningTestSupport.slot(water, 10L), PlanningTestSupport.slot(bioFuel, 2L)),
                List.of(PlanningTestSupport.out(ethene, 100L), PlanningTestSupport.out(substrate, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/reaction", "mekanism:reaction/substrate/water_ethene",
                List.of("mekanism:pressurized_reaction_chamber"),
                List.of(PlanningTestSupport.slot(substrate, 1L), PlanningTestSupport.slot(ethene, 100L), PlanningTestSupport.slot(water, 200L)),
                List.of(PlanningTestSupport.out(substrate, 8L), PlanningTestSupport.out(oxygen, 10L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/condensentrating", "mekanism:condensentrating/ethene",
                List.of("mekanism:rotary_condensentrator"),
                List.of(PlanningTestSupport.slot(ethene, 1L)),
                List.of(PlanningTestSupport.out(etheneLiquid, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/decondensentrating", "mekanism:decondensentrating/ethene",
                List.of("mekanism:rotary_condensentrator"),
                List.of(PlanningTestSupport.slot(etheneLiquid, 1L)),
                List.of(PlanningTestSupport.out(ethene, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/reaction", "mekanism:reaction/substrate/ethene_oxygen",
                List.of("mekanism:pressurized_reaction_chamber"),
                List.of(PlanningTestSupport.slot(oxygen, 10L), PlanningTestSupport.slot(etheneLiquid, 50L), PlanningTestSupport.slot(substrate, 1L)),
                List.of(PlanningTestSupport.out(hdpePellet, 1L))
            )
        );

        // Brine -> Lithium -> dust_lithium
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/evaporating", "mekanism:evaporating/brine",
                List.of("mekanism:thermal_evaporation_block"),
                List.of(PlanningTestSupport.slot(water, 10L)),
                List.of(PlanningTestSupport.out(brine, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/evaporating", "mekanism:evaporating/lithium",
                List.of("mekanism:thermal_evaporation_block"),
                List.of(PlanningTestSupport.slot(brine, 10L)),
                List.of(PlanningTestSupport.out(lithiumFluid, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/decondensentrating", "mekanism:decondensentrating/lithium",
                List.of("mekanism:rotary_condensentrator"),
                List.of(PlanningTestSupport.slot(lithiumFluid, 1L)),
                List.of(PlanningTestSupport.out(lithiumGas, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/crystallizing", "mekanism:crystallizing/lithium",
                List.of("mekanism:chemical_crystallizer"),
                List.of(PlanningTestSupport.slot(lithiumGas, 100L)),
                List.of(PlanningTestSupport.out(dustLithium, 1L))
            )
        );

        // Full 100B mB water Fission (+20,000 steam) -> Polonium split -> Pellet Polonium + SPS Antimatter
        realProfile.add(
            PlanningTestSupport.rec(
                "minecraft:crafting", "alltheores:crafting/sulfur/block_from_dust",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(dustSulfur, 9L)),
                List.of(PlanningTestSupport.out(sulfurBlock, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/chemical_conversion", "alltheores:chemical_conversion/sulfur_block_to_sulfuric_acid",
                List.of("mekanism:chemical_oxidizer"),
                List.of(PlanningTestSupport.slot(sulfurBlock, 1L)),
                List.of(PlanningTestSupport.out(sulfuricAcid, 18L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/dissolution", "mekanism:processing/uranium/hydrofluoric_acid",
                List.of("mekanism:chemical_dissolution_chamber"),
                List.of(PlanningTestSupport.slot(sulfuricAcid, 900L), PlanningTestSupport.slot(blockFluorite, 1L)),
                List.of(PlanningTestSupport.out(hydrofluoricAcid, 9000L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/chemical_infusing", "mekanism:processing/uranium/uranium_hexafluoride",
                List.of("mekanism:chemical_infuser"),
                List.of(PlanningTestSupport.slot(hydrofluoricAcid, 1L), PlanningTestSupport.slot(uraniumOxide, 1L)),
                List.of(PlanningTestSupport.out(uraniumHex, 2L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/centrifuging", "mekanism:processing/uranium/fissile_fuel",
                List.of("mekanism:isotopic_centrifuge"),
                List.of(PlanningTestSupport.slot(uraniumHex, 1L)),
                List.of(PlanningTestSupport.out(fissile, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanismgenerators/fission", "mekanismgenerators:fission/water",
                List.of("mekanismgenerators:control_rod_assembly"),
                List.of(PlanningTestSupport.slot(fissile, 1L), PlanningTestSupport.slot(water, 20_000L)),
                List.of(PlanningTestSupport.out(waste, 1L), PlanningTestSupport.out(steam, 20_000L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/activating", "mekanism:processing/lategame/polonium",
                List.of("mekanism:solar_neutron_activator"),
                List.of(PlanningTestSupport.slot(waste, 5L)),
                List.of(PlanningTestSupport.out(polonium, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/reaction", "mekanism:processing/lategame/polonium_pellet",
                List.of("mekanism:pressurized_reaction_chamber"),
                List.of(PlanningTestSupport.slot(polonium, 1000L), PlanningTestSupport.slot(water, 1000L), PlanningTestSupport.slot(dustFluorite, 1L)),
                List.of(PlanningTestSupport.out(spentWaste, 1000L), PlanningTestSupport.out(pelletPolonium, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/sps_casing", "mekanism:sps/antimatter",
                List.of("mekanism:sps_casing"),
                List.of(PlanningTestSupport.slot(polonium, 1000L)),
                List.of(PlanningTestSupport.out(antimatter, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/mekanism/crystallizing", "mekanism:processing/lategame/antimatter_pellet/from_gas",
                List.of("mekanism:chemical_crystallizer"),
                List.of(PlanningTestSupport.slot(antimatter, 1000L)),
                List.of(PlanningTestSupport.out(pelletAntimatter, 1L))
            )
        );
        // AE2 condenser zero-input recipes with non-degrading catalysts
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/ae2/condenser", "ae2:matter_balls",
                List.of("ae2:condenser"),
                List.of(PlanningTestSupport.durabilityCatalyst(cell1k, 0, 0)),
                List.of(PlanningTestSupport.out(matterBall, 1L))
            )
        );
        realProfile.add(
            PlanningTestSupport.rec(
                "jei:category/ae2/condenser", "ae2:singularity",
                List.of("ae2:condenser"),
                List.of(PlanningTestSupport.durabilityCatalyst(cell64k, 0, 0)),
                List.of(PlanningTestSupport.out(singularity, 1L))
            )
        );

        // Realistic DefaultDomainProfileProvider BaseBoundarySnapshot (water 1e-5 contract + certifiedNatural + protectedRare)
        TreeMap<ComponentStackKey, BaseContract> contracts = new TreeMap<>();
        contracts.put(
            OfflineContentTypes.item("minecraft:cobblestone"),
            new BaseContract(OfflineContentTypes.item("minecraft:cobblestone"), 0.5, 0.2, 0.1, 1.0, Long.MAX_VALUE, false, "cirrus:default_base")
        );
        contracts.put(
            OfflineContentTypes.item("minecraft:oak_log"),
            new BaseContract(OfflineContentTypes.item("minecraft:oak_log"), 1.0, 0.5, 0.2, 1.5, Long.MAX_VALUE, false, "cirrus:default_base")
        );
        contracts.put(
            water,
            new BaseContract(water, 1e-5, 0.0, 0.0, 0.2, Long.MAX_VALUE, false, "cirrus:default_base")
        );
        Set<ComponentStackKey> protectedRare = Set.of(
            OfflineContentTypes.item("minecraft:diamond"),
            OfflineContentTypes.item("minecraft:emerald"),
            OfflineContentTypes.item("minecraft:ancient_debris"),
            OfflineContentTypes.item("minecraft:netherite_scrap"),
            OfflineContentTypes.item("minecraft:netherite_ingot"),
            OfflineContentTypes.item("minecraft:nether_star"),
            OfflineContentTypes.item("minecraft:dragon_egg"),
            OfflineContentTypes.item("minecraft:echo_shard"),
            OfflineContentTypes.item("minecraft:blaze_rod"),
            OfflineContentTypes.item("minecraft:ender_pearl"),
            OfflineContentTypes.item("minecraft:ghast_tear")
        );
        Set<ComponentStackKey> certifiedNatural = Set.of(
            OfflineContentTypes.item("minecraft:cobblestone"),
            OfflineContentTypes.item("minecraft:cobbled_deepslate"),
            OfflineContentTypes.item("minecraft:dirt"),
            OfflineContentTypes.item("minecraft:sand"),
            OfflineContentTypes.item("minecraft:gravel"),
            OfflineContentTypes.item("minecraft:clay_ball"),
            OfflineContentTypes.item("minecraft:netherrack"),
            OfflineContentTypes.item("minecraft:soul_sand"),
            OfflineContentTypes.item("minecraft:end_stone"),
            OfflineContentTypes.item("minecraft:oak_log"),
            OfflineContentTypes.item("minecraft:mangrove_log"),
            OfflineContentTypes.item("minecraft:obsidian"),
            OfflineContentTypes.item("minecraft:crying_obsidian"),
            OfflineContentTypes.item("minecraft:amethyst_shard"),
            OfflineContentTypes.item("minecraft:coal"),
            OfflineContentTypes.item("minecraft:raw_copper"),
            OfflineContentTypes.item("minecraft:raw_iron"),
            OfflineContentTypes.item("minecraft:raw_gold"),
            OfflineContentTypes.item("minecraft:redstone"),
            OfflineContentTypes.item("minecraft:lapis_lazuli"),
            OfflineContentTypes.item("minecraft:quartz"),
            OfflineContentTypes.item("minecraft:diamond"),
            OfflineContentTypes.item("minecraft:emerald"),
            OfflineContentTypes.item("minecraft:ancient_debris"),
            OfflineContentTypes.item("minecraft:nether_star"),
            OfflineContentTypes.item("minecraft:dragon_egg"),
            OfflineContentTypes.item("minecraft:echo_shard"),
            OfflineContentTypes.item("minecraft:blaze_rod"),
            OfflineContentTypes.item("minecraft:ender_pearl"),
            OfflineContentTypes.item("minecraft:ghast_tear"),
            OfflineContentTypes.item("minecraft:string"),
            OfflineContentTypes.item("minecraft:leather"),
            OfflineContentTypes.item("minecraft:gunpowder"),
            OfflineContentTypes.item("minecraft:slime_ball"),
            OfflineContentTypes.item("minecraft:glowstone_dust"),
            OfflineContentTypes.item("minecraft:egg"),
            OfflineContentTypes.item("minecraft:milk_bucket"),
            OfflineContentTypes.item("minecraft:phantom_membrane"),
            OfflineContentTypes.item("minecraft:water_bucket"),
            OfflineContentTypes.item("minecraft:lava_bucket"),
            water,
            OfflineContentTypes.fluid("minecraft:lava")
        );
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(contracts, Set.of(), protectedRare, certifiedNatural, List.of());

        CompiledRecipeGraph realGraph = new DefaultRecipeGraphCompiler()
                .compile(new RawRecipeCatalogSnapshot(3L, realProfile), DefaultSystemAdmissionPolicy.defaults());
        PlanningRequest realReq = new PlanningRequest(
            List.of(new TargetDemand(atmStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(realGraph, boundary, DefaultHumanGuidanceView.empty()),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ).withBaseBoundary(boundary),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult realRes = new DefaultPlanningService(realGraph, DefaultCostMetadataProvider.instance)
                .planOnce(realReq);
        assertEquals(
            PlanningStatus.feasible,
            realRes.status(),
            () -> "Real ATM10Lite profile failed! status=" + realRes.status()
                    + " unmet=" + realRes.diagnostics().unmetResources()
                    + " elapsed=" + realRes.diagnostics().elapsedMillis() + "ms"
        );
        assertFalse(realRes.paretoPlans().isEmpty());
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(realGraph, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : realRes.paretoPlans()) {
            var cert = verifier.verify(plan, realReq);
            assertTrue(cert.valid(), () -> "Real ATM10Lite profile verifier violations: " + cert.violations());
        }
    }

    @Test
    void tinyPivotRatioTestDoesNotCorruptPrimalFeasibility() {
        // Row 0: 1e-11 * x0 + 1 * x1 = 1.0  (x0 represents 10^11 fluid supply, x1 expensive fallback)
        // Row 1: 1e-8  * x0 + 1 * s1 = 5000 (s1 has g = 1e-8 > pivotTol=1e-9, ratio = 5e11 > 1e11!)
        // Entering x0 MUST leave on Row 0 (step = 1e11), NOT skip Row 0 (g = 1e-11 < 1e-9) and step 5e11!
        int m = 2;
        int n = 4;
        int[] colStart = {0, 2, 3, 4, 5};
        int[] rowIdx = {0, 1, 0, 1, 0};
        double[] values = {1e-11, 1e-8, 1.0, 1.0, -1.0};
        double[] rhs = {1.0, 5000.0};
        double[] cost = {1e-12, 1000.0, 0.0, 1.0};
        double[] ub = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};

        RevisedSimplexSolver.SparseLpProblem lp = new RevisedSimplexSolver.SparseLpProblem(
            m,
            n,
            colStart,
            rowIdx,
            values,
            rhs,
            cost,
            ub
        );
        RevisedSimplexSolver.SolveResult res = RevisedSimplexSolver.solve(lp, null, null);
        assertEquals(RevisedSimplexSolver.Status.optimal, res.status());
        double[] x = res.primal();
        // Verify primal non-negativity and exact A*x = b conservation.
        for (int j = 0; j < n; j++) {
            int col = j;
            assertTrue(x[col] >= -1e-6, () -> "Negative primal x[" + col + "]=" + x[col]);
        }
        double r0 = 1e-11 * x[0] + x[1] - x[3];
        double r1 = 1e-8 * x[0] + x[2];
        assertEquals(1.0, r0, 1e-5, () -> "Row 0 residual broken: " + r0 + " x=" + Arrays.toString(x));
        assertEquals(5000.0, r1, 1e-2, () -> "Row 1 residual broken: " + r1 + " x=" + Arrays.toString(x));
        assertEquals(1e11, x[0], 1e5, () -> "Expected x0=1e11, got " + x[0]);
        assertEquals(4000.0, x[2], 1e-2, () -> "Expected s1=4000, got " + x[2]);
    }

    @Test
    void infeasiblePlanRecordsLpDiagnosticsInTrace() {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        PlanningTraceRecorder.setMode(PlanningTraceRecorder.Mode.autoOnFailure);
        ComponentStackKey target = OfflineContentTypes.item("test:target_item");
        ComponentStackKey tool = OfflineContentTypes.item("test:fragile_tool");
        ComponentStackKey ore = OfflineContentTypes.item("test:raw_ore");
        List<RawRecipeRecord> recs = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_target",
                List.of("minecraft:crafting_table"),
                List.of(
                    PlanningTestSupport.slot(ore, 1L),
                    PlanningTestSupport.durabilityCatalyst(tool, 1, 1)
                ),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );
        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        TreeMap<ComponentStackKey, BaseContract> contracts = new TreeMap<>();
        contracts.put(
            tool,
            new BaseContract(tool, 1.0, 0.0, 0.0, 0.0, 1L, false, "test:cap1")
        );
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(contracts, Set.of(), Set.of(), Set.of(ore), List.of());
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 5L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(g, boundary, DefaultHumanGuidanceView.empty()),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ).withBaseBoundary(boundary),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance).planOnce(req);
        assertEquals(PlanningStatus.provenInfeasible, res.status());
        var snap = PlanningTraceRecorder.lastTrace();
        assertTrue(snap != null, "Expected trace snapshot on failure");
        String payload = snap == null ? "" : snap.jsonPayload();
        assertTrue(payload.contains("\"lpDiagnostics\""), () -> "Missing lpDiagnostics in " + payload);
        assertTrue(payload.contains("\"topFarkasRows\""), () -> "Missing topFarkasRows in " + payload);
        assertTrue(payload.contains("test:fragile_tool"), () -> "Expected Farkas row for fragile_tool in " + payload);
    }

    @Test
    void deep260TierTreeWith100BillionWaterAndHighScalePivotSolvesCleanly() {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        ComponentStackKey water = OfflineContentTypes.fluid("minecraft:water");
        ComponentStackKey steam = OfflineContentTypes.fluid("mekanism:steam");
        ComponentStackKey uranium = OfflineContentTypes.item("mekanism:ingot_uranium");
        ComponentStackKey fissile = OfflineContentTypes.fluid("mekanism:fissile_fuel");
        ComponentStackKey waste = OfflineContentTypes.fluid("mekanism:nuclear_waste");
        ComponentStackKey polonium = OfflineContentTypes.fluid("mekanism:polonium");
        ComponentStackKey antimatter = OfflineContentTypes.fluid("mekanism:antimatter");
        ComponentStackKey pellet = OfflineContentTypes.item("mekanism:pellet_antimatter");

        List<RawRecipeRecord> recs = new ArrayList<>();
        recs.add(
            PlanningTestSupport.rec(
                "mekanism:centrifuging", "t:fissile", List.of("mekanism:isotopic_centrifuge"),
                List.of(PlanningTestSupport.slot(uranium, 1L)),
                List.of(PlanningTestSupport.out(fissile, 1L))
            )
        );
        recs.add(
            PlanningTestSupport.rec(
                "mekanismgenerators:fission", "t:fission", List.of("mekanismgenerators:control_rod_assembly"),
                List.of(PlanningTestSupport.slot(fissile, 1L), PlanningTestSupport.slot(water, 20_000L)),
                List.of(PlanningTestSupport.out(waste, 1L), PlanningTestSupport.out(steam, 20_000L))
            )
        );
        recs.add(
            PlanningTestSupport.rec(
                "mekanism:activating", "t:polonium", List.of("mekanism:solar_neutron_activator"),
                List.of(PlanningTestSupport.slot(waste, 5L)),
                List.of(PlanningTestSupport.out(polonium, 1L))
            )
        );
        recs.add(
            PlanningTestSupport.rec(
                "mekanism:sps", "t:antimatter", List.of("mekanism:sps_casing"),
                List.of(PlanningTestSupport.slot(polonium, 1000L)),
                List.of(PlanningTestSupport.out(antimatter, 1L))
            )
        );
        recs.add(
            PlanningTestSupport.rec(
                "mekanism:crystallizing", "t:pellet", List.of("mekanism:chemical_crystallizer"),
                List.of(PlanningTestSupport.slot(antimatter, 1000L)),
                List.of(PlanningTestSupport.out(pellet, 1L))
            )
        );

        // 260-step deep crafting chain (> old blandTrigger = 200) coupled to the 10^11 water chain.
        ComponentStackKey prev = OfflineContentTypes.item("test:deep_leaf");
        for (int i = 0; i < 260; i++) {
            ComponentStackKey next = OfflineContentTypes.item("test:deep_" + i);
            recs.add(
                PlanningTestSupport.rec(
                    "minecraft:crafting", "t:deep_" + i, List.of("minecraft:crafting_table"),
                    List.of(PlanningTestSupport.slot(prev, 1L)),
                    List.of(PlanningTestSupport.out(next, 1L))
                )
            );
            prev = next;
        }
        ComponentStackKey finalStar = OfflineContentTypes.item("test:deep_atm_star");
        recs.add(
            PlanningTestSupport.rec(
                "minecraft:crafting", "t:final_star", List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(prev, 1L), PlanningTestSupport.slot(pellet, 1L)),
                List.of(PlanningTestSupport.out(finalStar, 1L))
            )
        );

        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(finalStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(g),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "unmet=" + res.diagnostics().unmetResources());
        assertFalse(res.paretoPlans().isEmpty());
        var cert = new DefaultPlanVerifier(g, DefaultCostMetadataProvider.instance).verify(res.paretoPlans().get(0), req);
        assertTrue(cert.valid(), () -> "violations=" + cert.violations());
    }

    @Test
    void routeRationalityFixesDefaultStationOrderBarrierExclusionUncertifiedYieldAndMachineReuse() {
        // 1. Canonical station order preserved: crafting_table stays ahead of crafter (not overwritten by alphabetical order).
        List<MachineEntry> craftingStations = MachineCapabilityGroups.orderMachines(
            Namespace.parse("minecraft:crafting"),
            List.of(
                OfflineContentTypes.machine("minecraft:crafting_table"),
                OfflineContentTypes.machine("minecraft:crafter"),
                OfflineContentTypes.machine("avaritia:extreme_table")
            )
        );
        assertEquals(
            OfflineContentTypes.item("minecraft:crafting_table"),
            craftingStations.get(0).contentKey().orElseThrow(),
            "crafting_table must remain default station ahead of crafter"
        );
        assertEquals(
            OfflineContentTypes.item("minecraft:crafter"),
            craftingStations.get(1).contentKey().orElseThrow()
        );

        // 2. JEI placeholder recipes containing minecraft:barrier (e.g. industrialforegoing/stone_work) are excluded
        // when real crafting producers exist.
        ComponentStackKey barrier = OfflineContentTypes.item("minecraft:barrier");
        ComponentStackKey obsidian = OfflineContentTypes.item("minecraft:obsidian");
        ComponentStackKey obs2x = OfflineContentTypes.item("allthecompressed:obsidian_2x");
        ComponentStackKey obs1x = OfflineContentTypes.item("allthecompressed:obsidian_1x");
        RawRecipeRecord stoneWorkCheat = new RawRecipeRecord(
            Namespace.parse("jei:category/industrialforegoing/stone_work"),
            "jei_fallback",
            Optional.empty(),
            List.of(OfflineContentTypes.machine("industrialforegoing:material_stonework_factory")),
            List.of(
                new RawIngredientSlot(Optional.empty(), List.of(barrier), 1L, SlotMatchMode.identity, 0, 1),
                new RawIngredientSlot(Optional.empty(), List.of(obsidian), 1L, SlotMatchMode.identity, 0, 0)
            ),
            List.of(new RawOutputSlot(obs2x, 1L)),
            Map.of(),
            1L,
            Set.of(RecipeSystemTags.jeiFallback),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            0.8,
            Optional.empty(),
            false
        );
        RawRecipeRecord real1x = PlanningTestSupport.rec(
            "minecraft:crafting", "t:obs1x", List.of("minecraft:crafting_table"),
            List.of(PlanningTestSupport.slot(obsidian, 9L)),
            List.of(PlanningTestSupport.out(obs1x, 1L))
        );
        RawRecipeRecord real2x = PlanningTestSupport.rec(
            "minecraft:crafting", "t:obs2x", List.of("minecraft:crafting_table"),
            List.of(PlanningTestSupport.slot(obs1x, 9L)),
            List.of(PlanningTestSupport.out(obs2x, 1L))
        );
        var norm = JeiRecipeNormalizer.normalize(List.of(stoneWorkCheat, real1x, real2x), List.of(), List.of());
        assertTrue(
            norm.normalizedRecords().get(0).canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate),
            "JEI recipe embedding minecraft:barrier placeholder must be tagged junkOrDuplicate"
        );

        // 3. Uncertified 0-producer unpacking blocks (block_steel -> 9 steel_ingot) never undercut real natural crafting,
        // AND smelting reuses canonical minecraft:furnace without provisioning duplicate mod furnaces.
        ComponentStackKey rawIron = OfflineContentTypes.item("minecraft:raw_iron");
        ComponentStackKey ironIngot = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey coal = OfflineContentTypes.item("minecraft:coal");
        ComponentStackKey steelIngot = OfflineContentTypes.item("mekanism:ingot_steel");
        ComponentStackKey blockSteel = OfflineContentTypes.item("mekanism:block_steel");
        ComponentStackKey cobble = OfflineContentTypes.item("minecraft:cobblestone");
        ComponentStackKey furnaceItem = OfflineContentTypes.item("minecraft:furnace");
        ComponentStackKey gear = OfflineContentTypes.item("test:steel_gear");

        List<RawRecipeRecord> recs = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting", "minecraft:furnace", List.of(),
                List.of(PlanningTestSupport.slot(cobble, 8L)),
                List.of(PlanningTestSupport.out(furnaceItem, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:smelting", "minecraft:iron_ingot",
                List.of("minecraft:furnace", "industrialforegoing:resourceful_furnace"),
                List.of(PlanningTestSupport.slot(rawIron, 1L)),
                List.of(PlanningTestSupport.out(ironIngot, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting", "t:real_steel", List.of(),
                List.of(PlanningTestSupport.slot(ironIngot, 1L), PlanningTestSupport.slot(coal, 1L)),
                List.of(PlanningTestSupport.out(steelIngot, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting", "mekanism:unpack_steel", List.of(),
                List.of(PlanningTestSupport.slot(blockSteel, 1L)),
                List.of(PlanningTestSupport.out(steelIngot, 9L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting", "t:steel_gear", List.of(),
                List.of(PlanningTestSupport.slot(steelIngot, 9L)),
                List.of(PlanningTestSupport.out(gear, 1L))
            )
        );
        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(barrier),
            Set.of(rawIron, coal, cobble),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(g, boundary, DefaultHumanGuidanceView.empty());
        assertTrue(oracle.assess(barrier, 1L, ProgressionState.overworldDefault).isEmpty(), "barrier must not be acquirable");

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(gear, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                oracle,
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status());
        ProductionPlan plan = res.paretoPlans().get(0);
        List<ComponentStackKey> acquired = plan.steps().stream()
                .filter(AcquireStep.class::isInstance)
                .map(s -> ((AcquireStep) s).resource())
                .toList();
        assertFalse(acquired.isEmpty(), "plan should acquire certified natural raw materials");
        assertFalse(
            acquired.contains(blockSteel),
            "uncertified 9x unpacking block_steel must not undercut certified natural raw_iron + coal crafting"
        );
        assertTrue(acquired.contains(rawIron), "certified natural raw_iron should be chosen over block_steel");
        List<ProvisionMachineStep> provisions = plan.steps().stream()
                .filter(ProvisionMachineStep.class::isInstance)
                .map(ProvisionMachineStep.class::cast)
                .toList();
        assertEquals(1, provisions.size(), "should provision exactly one furnace");
        assertEquals(
            furnaceItem,
            provisions.get(0).machine().contentKey().orElseThrow(),
            "canonical minecraft:furnace must be chosen ahead of mod furnace"
        );
    }

    @Test
    void provisionedMachineAlsoRequiredAsCatalystDoesNotStarveCatalystVerification() {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        ComponentStackKey planks = OfflineContentTypes.item("minecraft:oak_planks");
        ComponentStackKey table = OfflineContentTypes.item("minecraft:crafting_table");
        ComponentStackKey quartz = OfflineContentTypes.item("minecraft:quartz");
        ComponentStackKey cell1k = OfflineContentTypes.item("ae2:cell_component_1k");
        ComponentStackKey cell4k = OfflineContentTypes.item("ae2:cell_component_4k");
        ComponentStackKey matterBall = OfflineContentTypes.item("ae2:matter_ball");
        ComponentStackKey crystal = OfflineContentTypes.item("test:catalyst_crystal");
        ComponentStackKey finalStar = OfflineContentTypes.item("test:dual_cat_star");

        List<RawRecipeRecord> recs = List.of(
            // Craft crafting_table (hand-craftable)
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:table",
                List.of(),
                List.of(PlanningTestSupport.slot(planks, 4L)),
                List.of(PlanningTestSupport.out(table, 1L))
            ),
            // Craft 1k cell on crafting_table (requires ProvisionMachineStep for crafting_table!)
            PlanningTestSupport.rec(
                "test:bench_crafting",
                "test:cell_1k",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(quartz, 2L)),
                List.of(PlanningTestSupport.out(cell1k, 1L))
            ),
            // Upgrade 1k cell -> 4k cell (consumes cell1k on crafting_table!)
            PlanningTestSupport.rec(
                "test:bench_crafting",
                "test:cell_4k",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(cell1k, 3L), PlanningTestSupport.slot(quartz, 1L)),
                List.of(PlanningTestSupport.out(cell4k, 1L))
            ),
            // Condenser recipe using cell1k as a catalyst
            PlanningTestSupport.rec(
                "ae2:condenser",
                "test:matter_ball",
                List.of("ae2:condenser"),
                List.of(PlanningTestSupport.durabilityCatalyst(cell1k, 0, 1), PlanningTestSupport.slot(planks, 1L)),
                List.of(PlanningTestSupport.out(matterBall, 1L))
            ),
            // Recipe that requires minecraft:crafting_table BOTH as its provisioned machine AND as a catalyst!
            PlanningTestSupport.rec(
                "test:bench_crafting",
                "test:catalyst_crystal",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.durabilityCatalyst(table, 0, 1), PlanningTestSupport.slot(quartz, 1L)),
                List.of(PlanningTestSupport.out(crystal, 1L))
            ),
            // Final target combining all branches
            PlanningTestSupport.rec(
                "test:bench_crafting",
                "test:final_star",
                List.of("minecraft:crafting_table"),
                List.of(
                    PlanningTestSupport.slot(cell4k, 1L),
                    PlanningTestSupport.slot(matterBall, 1L),
                    PlanningTestSupport.slot(crystal, 1L)
                ),
                List.of(PlanningTestSupport.out(finalStar, 1L))
            )
        );

        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(finalStar, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(g),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "unmet=" + res.diagnostics().unmetResources());
        assertFalse(res.paretoPlans().isEmpty());
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(g, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : res.paretoPlans()) {
            var cert = verifier.verify(plan, req);
            assertTrue(cert.valid(), () -> "Expected zero catalyst/preparation violations, got: " + cert.violations());
            assertTrue(
                plan.preparation().catalystsRequired().contains(table),
                "crafting_table must be declared in catalystsRequired"
            );
            assertTrue(
                plan.preparation().catalystsRequired().contains(cell1k),
                "cell_component_1k must be declared in catalystsRequired"
            );
        }
    }

    @Test
    void catalystRequiredToCraftProvisionedMachineBootstrapsAndVerifiesCleanly() {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        ComponentStackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey coal = OfflineContentTypes.item("minecraft:coal");
        ComponentStackKey press = OfflineContentTypes.item("test:inscriber_press");
        ComponentStackKey pressMaker = OfflineContentTypes.item("test:press_maker");
        ComponentStackKey smelter = OfflineContentTypes.item("test:super_smelter");
        ComponentStackKey target = OfflineContentTypes.item("test:alloy_core");

        List<RawRecipeRecord> recs = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_press_maker",
                List.of(),
                List.of(PlanningTestSupport.slot(iron, 2L)),
                List.of(PlanningTestSupport.out(pressMaker, 1L))
            ),
            // Crafting the catalyst itself requires an unowned machine (press_maker)
            PlanningTestSupport.rec(
                "test:press_making",
                "test:craft_press",
                List.of("test:press_maker"),
                List.of(PlanningTestSupport.slot(iron, 3L)),
                List.of(PlanningTestSupport.out(press, 1L))
            ),
            // Crafting the main machine (super_smelter) requires catalyst press
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "test:craft_smelter",
                List.of(),
                List.of(PlanningTestSupport.durabilityCatalyst(press, 0, 1), PlanningTestSupport.slot(iron, 4L)),
                List.of(PlanningTestSupport.out(smelter, 1L))
            ),
            // Final target uses super_smelter
            PlanningTestSupport.rec(
                "test:super_smelting",
                "test:craft_alloy",
                List.of("test:super_smelter"),
                List.of(PlanningTestSupport.slot(iron, 1L), PlanningTestSupport.slot(coal, 1L)),
                List.of(PlanningTestSupport.out(target, 1L))
            )
        );

        CompiledRecipeGraph g = PlanningTestSupport.compile(recs);
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            new PlanningContext(
                InventorySnapshot.empty,
                FacilitySnapshot.empty,
                new DefaultAcquisitionOracle(g),
                DefaultHumanGuidanceView.empty(),
                ProgressionState.overworldDefault
            ),
            PlanningProfile.forPreset(ObjectivePreset.autoSmart),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = new DefaultPlanningService(g, DefaultCostMetadataProvider.instance).planOnce(req);
        assertEquals(PlanningStatus.feasible, res.status(), () -> "unmet=" + res.diagnostics().unmetResources());
        assertFalse(res.paretoPlans().isEmpty());
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(g, DefaultCostMetadataProvider.instance);
        for (ProductionPlan plan : res.paretoPlans()) {
            var cert = verifier.verify(plan, req);
            assertTrue(cert.valid(), () -> "Nested machine+catalyst bootstrap violations: " + cert.violations());
            assertTrue(
                plan.preparation().catalystsRequired().contains(press),
                "press must be declared in catalystsRequired"
            );
        }
    }

    private static Map<String, List<ComponentStackKey>> loadItemTags(Path tagsDir) throws IOException {
        Map<String, List<ComponentStackKey>> out = new HashMap<>();
        try (Stream<Path> walk = Files.walk(tagsDir)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                String rel = tagsDir.relativize(p).toString().replace('\\', '/');
                if (!rel.endsWith(".json")) continue;
                String flat = rel.substring(0, rel.length() - 5);
                String tagId = unflatten(flat);
                JsonObject obj = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
                JsonArray vals = obj.getAsJsonArray("values");
                List<ComponentStackKey> members = new ArrayList<>();
                if (vals != null) {
                    for (JsonElement e : vals) {
                        String raw = e.getAsString();
                        if (raw.startsWith("cirrus_test:")) {
                            raw = unflatten(raw.substring("cirrus_test:".length()));
                        }
                        members.add(OfflineContentTypes.item(raw));
                    }
                }
                out.put(tagId, List.copyOf(members));
            }
        }
        return out;
    }

    private static Map<String, List<MachineEntry>> loadSystemMachines(Path manifestPath) throws IOException {
        Map<String, List<MachineEntry>> out = new LinkedHashMap<>();
        JsonObject root = JsonParser.parseString(Files.readString(manifestPath, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray systems = root.getAsJsonArray("systems");
        if (systems != null) {
            for (JsonElement el : systems) {
                JsonObject s = el.getAsJsonObject();
                String id = s.get("id").getAsString();
                if (s.has("machine") && !s.get("machine").isJsonNull()) {
                    out.put(id, List.of(OfflineContentTypes.machine(s.get("machine").getAsString())));
                } else {
                    out.put(id, List.of());
                }
            }
        }
        return out;
    }

    private static List<RawRecipeRecord> loadBulkRecipes(
        Path bulkPath,
        Map<String, List<ComponentStackKey>> itemTags,
        Map<String, List<MachineEntry>> systemMachines
    ) throws IOException {
        List<RawRecipeRecord> records = new ArrayList<>(26000);
        try (JsonReader reader = new JsonReader(new InputStreamReader(Files.newInputStream(bulkPath), StandardCharsets.UTF_8))) {
            reader.beginObject();
            while (reader.hasNext()) {
                if ("recipes".equals(reader.nextName())) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        RawRecipeRecord rec = readRecord(reader, itemTags, systemMachines);
                        if (rec != null) {
                            records.add(rec);
                        }
                    }
                    reader.endArray();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
        }
        return records;
    }

    private static @Nullable RawRecipeRecord readRecord(
        JsonReader reader,
        Map<String, List<ComponentStackKey>> itemTags,
        Map<String, List<MachineEntry>> systemMachines
    ) throws IOException {
        String sys = null;
        String id = null;
        List<RawIngredientSlot> ins = List.of();
        List<RawOutputSlot> outs = List.of();
        boolean drop = false;
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "sys" -> sys = reader.nextString();
                case "id" -> id = reader.nextString();
                case "in" -> {
                    ins = readInputs(reader, itemTags);
                    if (ins == null) drop = true;
                }
                case "out" -> {
                    outs = readOutputs(reader);
                    if (outs == null) drop = true;
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        if (drop || sys == null || ins == null || outs == null || ins.isEmpty() || outs.isEmpty()) {
            return null;
        }
        Namespace sysNs = Namespace.parse(sys);
        String source = sys.startsWith("jei:") ? "jei" : (sys.startsWith("minecraft:") ? "vanilla" : "custom");
        ResourceLocation recId = parseRecipeId(id);
        List<MachineEntry> machines = systemMachines.getOrDefault(sys, List.of());
        return new RawRecipeRecord(sysNs, source, Optional.ofNullable(recId), machines, ins, outs, Map.of());
    }

    private static @Nullable List<RawIngredientSlot> readInputs(
        JsonReader reader,
        Map<String, List<ComponentStackKey>> itemTags
    ) throws IOException {
        List<RawIngredientSlot> slots = new ArrayList<>();
        boolean invalid = false;
        reader.beginArray();
        while (reader.hasNext()) {
            reader.beginArray();
            String kind = reader.nextString();
            switch (kind) {
                case "i" -> {
                    String itemId = reader.nextString();
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    String comp = null;
                    if (reader.peek() == JsonToken.STRING) {
                        reader.nextString();
                        comp = reader.nextString();
                    }
                    if (chance < 1.0 - 1e-6 || amt <= 0L) {
                        invalid = true;
                    } else {
                        ComponentStackKey key = comp == null
                                ? OfflineContentTypes.item(itemId)
                                : OfflineContentTypes.withComponents(
                                    OfflineContentTypes.itemContentType,
                                    itemId,
                                    JsonParser.parseString("{\"c\":\"" + comp + "\"}")
                                );
                        slots.add(new RawIngredientSlot(Optional.empty(), List.of(key), amt, SlotMatchMode.identity));
                    }
                }
                case "f" -> {
                    String fluidId = reader.nextString();
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    String comp = null;
                    if (reader.peek() == JsonToken.STRING) {
                        reader.nextString();
                        comp = reader.nextString();
                    }
                    if (chance < 1.0 - 1e-6 || amt <= 0L) {
                        invalid = true;
                    } else {
                        ComponentStackKey key = comp == null
                                ? OfflineContentTypes.fluid(fluidId)
                                : OfflineContentTypes.withComponents(
                                    OfflineContentTypes.fluidContentType,
                                    fluidId,
                                    JsonParser.parseString("{\"c\":\"" + comp + "\"}")
                                );
                        slots.add(new RawIngredientSlot(Optional.empty(), List.of(key), amt, SlotMatchMode.identity));
                    }
                }
                case "t" -> {
                    String tagId = reader.nextString();
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    List<ComponentStackKey> members = itemTags.getOrDefault(tagId, List.of());
                    if (chance < 1.0 - 1e-6 || amt <= 0L || members.isEmpty()) {
                        invalid = true;
                    } else {
                        TagKey<?> tag = OfflineContentTypes.tagFor(OfflineContentTypes.itemContentType, tagId);
                        slots.add(new RawIngredientSlot(Optional.of(tag), members, amt, SlotMatchMode.identity));
                    }
                }
                case "ft" -> {
                    reader.nextString();
                    reader.nextLong();
                    reader.nextDouble();
                    invalid = true;
                }
                case "a" -> {
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    List<ComponentStackKey> choices = new ArrayList<>();
                    reader.beginArray();
                    while (reader.hasNext()) {
                        choices.add(OfflineContentTypes.item(reader.nextString()));
                    }
                    reader.endArray();
                    if (chance < 1.0 - 1e-6 || amt <= 0L || choices.isEmpty()) {
                        invalid = true;
                    } else {
                        slots.add(new RawIngredientSlot(Optional.empty(), List.copyOf(choices), amt, SlotMatchMode.identity));
                    }
                }
                default -> {
                    while (reader.hasNext()) reader.skipValue();
                    invalid = true;
                }
            }
            reader.endArray();
        }
        reader.endArray();
        return invalid ? null : slots;
    }

    private static @Nullable List<RawOutputSlot> readOutputs(JsonReader reader) throws IOException {
        List<RawOutputSlot> slots = new ArrayList<>();
        boolean invalid = false;
        reader.beginArray();
        while (reader.hasNext()) {
            reader.beginArray();
            String kind = reader.nextString();
            switch (kind) {
                case "i" -> {
                    String itemId = reader.nextString();
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    String comp = null;
                    if (reader.peek() == JsonToken.STRING) {
                        reader.nextString();
                        comp = reader.nextString();
                    }
                    if (chance < 1.0 - 1e-6 || amt <= 0L) {
                        invalid = true;
                    } else {
                        ComponentStackKey key = comp == null
                                ? OfflineContentTypes.item(itemId)
                                : OfflineContentTypes.withComponents(
                                    OfflineContentTypes.itemContentType,
                                    itemId,
                                    JsonParser.parseString("{\"c\":\"" + comp + "\"}")
                                );
                        slots.add(new RawOutputSlot(key, amt));
                    }
                }
                case "f" -> {
                    String fluidId = reader.nextString();
                    long amt = reader.nextLong();
                    double chance = reader.nextDouble();
                    String comp = null;
                    if (reader.peek() == JsonToken.STRING) {
                        reader.nextString();
                        comp = reader.nextString();
                    }
                    if (chance < 1.0 - 1e-6 || amt <= 0L) {
                        invalid = true;
                    } else {
                        ComponentStackKey key = comp == null
                                ? OfflineContentTypes.fluid(fluidId)
                                : OfflineContentTypes.withComponents(
                                    OfflineContentTypes.fluidContentType,
                                    fluidId,
                                    JsonParser.parseString("{\"c\":\"" + comp + "\"}")
                                );
                        slots.add(new RawOutputSlot(key, amt));
                    }
                }
                default -> {
                    while (reader.hasNext()) reader.skipValue();
                    invalid = true;
                }
            }
            reader.endArray();
        }
        reader.endArray();
        return invalid ? null : slots;
    }

    private static @Nullable ResourceLocation parseRecipeId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        if (raw.contains(":")) {
            return ResourceLocation.tryParse(raw);
        }
        int slash = raw.indexOf('/');
        if (slash > 0 && slash + 1 < raw.length()) {
            return ResourceLocation.tryBuild(raw.substring(0, slash), raw.substring(slash + 1));
        }
        return ResourceLocation.tryBuild("atm10", raw);
    }

    private static String unflatten(String flat) {
        int sep = flat.indexOf("__");
        if (sep < 0) return flat;
        return flat.substring(0, sep) + ":" + flat.substring(sep + 2);
    }
}
