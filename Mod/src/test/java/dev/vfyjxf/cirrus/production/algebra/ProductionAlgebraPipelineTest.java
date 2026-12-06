package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.analytics.PackProductionAuditReport;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionAlgebraPipelineTest {

    private static final Namespace crafting = Namespace.ofMc("crafting");
    private static final Namespace smelting = Namespace.ofMc("smelting");

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static int addStd(
        RecipeUniverse.Builder b,
        Namespace sys,
        String id,
        boolean hand,
        List<MachineEntry> mach,
        RecipeEvidenceTier tier,
        List<ConsumedInputSlot> ins,
        List<ProducedOutputSlot> outs
    ) {
        return b.addRecipe(
            sys,
            Optional.of(ResourceLocation.fromNamespaceAndPath(sys.root(), id)),
            new MachineCapabilityId(sys),
            mach,
            hand,
            tier,
            1.0,
            Set.of(),
            Set.of(),
            false,
            ins,
            List.of(),
            List.of(),
            outs,
            0L,
            0L
        );
    }

    private static ConsumedInputSlot inSingle(RecipeUniverse.Builder b, int resId, long amt) {
        return new ConsumedInputSlot(b.internSingletonPool(resId), amt, SlotMatchMode.identity, Optional.empty());
    }

    private static ConsumedInputSlot inPool(RecipeUniverse.Builder b, int[] resIds, long amt) {
        return new ConsumedInputSlot(b.internPool(Optional.empty(), resIds), amt, SlotMatchMode.identity, Optional.empty());
    }

    @Test
    void quotientCompressorMergesHandCraftableLatticeButRefusesMachineGatedAndCapsDeepCompression() {
        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        int nugget = b.internResource(item("minecraft", "iron_nugget"));
        int ingot = b.internResource(item("minecraft", "iron_ingot"));
        int block = b.internResource(item("minecraft", "iron_block"));
        int fluixCrystal = b.internResource(item("ae2", "fluix_crystal"));
        int fluixDust = b.internResource(item("ae2", "fluix_dust"));

        // 1. Hand-craftable 1:9:81 lattice merges cleanly into finest-lattice integers (nugget=1, ingot=9, block=81).
        addStd(b, crafting, "ingot_from_nugget", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, nugget, 9)), List.of(new ProducedOutputSlot(ingot, 1, 1.0f)));
        addStd(b, crafting, "nugget_from_ingot", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ingot, 1)), List.of(new ProducedOutputSlot(nugget, 9, 1.0f)));
        addStd(b, crafting, "block_from_ingot", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ingot, 9)), List.of(new ProducedOutputSlot(block, 1, 1.0f)));
        addStd(b, crafting, "ingot_from_block", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, block, 1)), List.of(new ProducedOutputSlot(ingot, 9, 1.0f)));

        // 2. Machine-gated 1:1 reversible conversion MUST NOT merge (prevents hiding required machines!).
        addStd(
            b, Namespace.of("ae2", "inscriber"), "crush_fluix", false, List.of(machine("ae2", "inscriber")),
            RecipeEvidenceTier.tierA, List.of(inSingle(b, fluixCrystal, 1)), List.of(new ProducedOutputSlot(fluixDust, 1, 1.0f))
        );
        addStd(
            b, Namespace.of("occultism", "crystallize"), "cryst_fluix", false, List.of(machine("occultism", "cryst")),
            RecipeEvidenceTier.tierA, List.of(inSingle(b, fluixDust, 1)), List.of(new ProducedOutputSlot(fluixCrystal, 1, 1.0f))
        );

        // 3. Deep 9^9 compression chain (allthecompressed style): MUST cap at maxClassRatioSpan=10_000 with zero overflow!
        int[] comp = new int[10];
        for (int i = 0; i < 10; i++) {
            comp[i] = b.internResource(item("compressed", "cobble_" + i + "x"));
        }
        for (int i = 0; i < 9; i++) {
            addStd(b, crafting, "pack_" + i, true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, comp[i], 9)), List.of(new ProducedOutputSlot(comp[i + 1], 1, 1.0f)));
            addStd(b, crafting, "unpack_" + i, true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, comp[i + 1], 1)), List.of(new ProducedOutputSlot(comp[i], 9, 1.0f)));
        }

        QuotientGraph qg = new QuotientCompressor().compress(b.build());

        // Check 1: iron lattice exact integer multipliers 1, 9, 81.
        assertEquals(qg.classIdOfResource(nugget), qg.classIdOfResource(ingot));
        assertEquals(qg.classIdOfResource(ingot), qg.classIdOfResource(block));
        assertEquals(1L, qg.latticeMultiplierOfResource(nugget));
        assertEquals(9L, qg.latticeMultiplierOfResource(ingot));
        assertEquals(81L, qg.latticeMultiplierOfResource(block));

        // Check 2: machine-gated fluix pair NOT merged and counted in analytics!
        assertNotEquals(qg.classIdOfResource(fluixCrystal), qg.classIdOfResource(fluixDust));
        assertEquals(1, qg.machineGatedPairsSkipped());

        // Check 3: 9^9 compression chain cleanly split so every class span <= 10_000 (no long overflow!).
        assertTrue(qg.ratioSpanPairsSkipped() >= 1);
        for (QuotientGraph.QuotientClass qc : qg.classes()) {
            assertTrue(qc.maxMultiplierSpan() <= QuotientCompressor.defaultMaxClassRatioSpan);
        }
    }

    @Test
    void creationValueAnalyzerPreservesMultiInputCraftingAndIsolatesTrueSalvage() {
        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        int diamond = b.internResource(item("minecraft", "diamond"));
        int chestplate = b.internResource(item("minecraft", "diamond_chestplate"));
        int rawIron = b.internResource(item("minecraft", "raw_iron"));
        int ironIngot = b.internResource(item("minecraft", "iron_ingot"));
        int ironNugget = b.internResource(item("minecraft", "iron_nugget"));
        int ironChest = b.internResource(item("minecraft", "iron_chestplate"));
        int soleOut = b.internResource(item("test", "expensive_catalyst_ash"));

        // Normal multi-input synthesis (must NEVER be marked stockOnlySalvage!)
        addStd(b, crafting, "craft_diamond_chest", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, diamond, 8)), List.of(new ProducedOutputSlot(chestplate, 1, 1.0f)));
        addStd(b, smelting, "smelt_iron", false, List.of(machine("minecraft", "furnace")), RecipeEvidenceTier.tierA, List.of(inSingle(b, rawIron, 1)), List.of(new ProducedOutputSlot(ironIngot, 1, 1.0f)));
        addStd(b, crafting, "iron_to_nugget", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ironIngot, 1)), List.of(new ProducedOutputSlot(ironNugget, 9, 1.0f)));
        addStd(b, crafting, "nugget_to_iron", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ironNugget, 9)), List.of(new ProducedOutputSlot(ironIngot, 1, 1.0f)));
        addStd(b, crafting, "craft_iron_chest", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ironIngot, 8)), List.of(new ProducedOutputSlot(ironChest, 1, 1.0f)));

        // True value-destroying salvage/recycling recipes (must be tagged stockOnlySalvage!)
        addStd(b, smelting, "salvage_diamond_chest", false, List.of(machine("minecraft", "furnace")), RecipeEvidenceTier.tierA, List.of(inSingle(b, chestplate, 1)), List.of(new ProducedOutputSlot(diamond, 1, 1.0f)));
        addStd(b, smelting, "salvage_iron_chest", false, List.of(machine("minecraft", "furnace")), RecipeEvidenceTier.tierA, List.of(inSingle(b, ironChest, 1)), List.of(new ProducedOutputSlot(ironNugget, 1, 1.0f)));

        // Sole-producer safety: melting 8 diamonds into unique ash (no other producer of ash -> must stay core!).
        addStd(b, smelting, "make_unique_ash", false, List.of(machine("minecraft", "furnace")), RecipeEvidenceTier.tierA, List.of(inSingle(b, chestplate, 1)), List.of(new ProducedOutputSlot(soleOut, 1, 1.0f)));

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        QuotientGraph qg = model.quotientGraph();

        int craftDiamondChestQr = findQrByPath(qg, "craft_diamond_chest");
        int craftIronChestQr = findQrByPath(qg, "craft_iron_chest");
        int salvageDiamondQr = findQrByPath(qg, "salvage_diamond_chest");
        int salvageIronQr = findQrByPath(qg, "salvage_iron_chest");
        int uniqueAshQr = findQrByPath(qg, "make_unique_ash");

        assertEquals(RecipeRegime.core, model.regimeOf(craftDiamondChestQr), "8 diamond -> chestplate must be core!");
        assertEquals(RecipeRegime.core, model.regimeOf(craftIronChestQr), "8 iron -> chestplate must be core!");
        assertEquals(RecipeRegime.stockOnlySalvage, model.regimeOf(salvageDiamondQr), "1 diamond chestplate -> 1 diamond must be stockOnlySalvage!");
        assertEquals(RecipeRegime.stockOnlySalvage, model.regimeOf(salvageIronQr), "1 iron chestplate -> 1 iron nugget must be stockOnlySalvage!");
        assertEquals(RecipeRegime.core, model.regimeOf(uniqueAshQr), "Sole producer of unique output must remain core!");
    }

    @Test
    void conservationAnomalyAnalyzerCatchesMultiHopAndPoolExploitsWithoutCuttingMandatoryBreeders() {
        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);

        // 1. 2-hop multi-candidate chiseling amplification (3 bricks -> 6 slab [tierA] + rechiseled({slab, stone}) -> 1 brick [tierC]).
        int stone = b.internResource(item("minecraft", "polished_deepslate"));
        int bricks = b.internResource(item("minecraft", "deepslate_bricks"));
        int slab = b.internResource(item("minecraft", "deepslate_tile_slab"));
        addStd(b, crafting, "stone_to_bricks", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, stone, 4)), List.of(new ProducedOutputSlot(bricks, 4, 1.0f)));
        addStd(b, crafting, "bricks_to_slab", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, bricks, 3)), List.of(new ProducedOutputSlot(slab, 6, 1.0f)));
        addStd(
            b, Namespace.of("rechiseled", "chiseling"), "chisel_to_bricks", false, List.of(machine("rechiseled", "chisel")),
            RecipeEvidenceTier.tierC, List.of(inPool(b, new int[]{slab, stone}, 1)), List.of(new ProducedOutputSlot(bricks, 1, 1.0f))
        );

        // 2. 3-hop pure SISO exploit (honest 2 ore -> A; exploit A -> B -> C -> 2A): cuts ONLY C -> 2A!
        int ore = b.internResource(item("test", "ore"));
        int a = b.internResource(item("test", "loop_a"));
        int bb = b.internResource(item("test", "loop_b"));
        int c = b.internResource(item("test", "loop_c"));
        addStd(b, crafting, "honest_a", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, ore, 2)), List.of(new ProducedOutputSlot(a, 1, 1.0f)));
        addStd(b, crafting, "ring_ab", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, a, 1)), List.of(new ProducedOutputSlot(bb, 1, 1.0f)));
        addStd(b, crafting, "ring_bc", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, bb, 1)), List.of(new ProducedOutputSlot(c, 1, 1.0f)));
        addStd(b, crafting, "ring_ca_dupe", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, c, 1)), List.of(new ProducedOutputSlot(a, 2, 1.0f)));

        // 3. Mandatory working-capital breeder cycle (all edges sole producers of their output -> NOT cut, classified as breeder!).
        int wart = b.internResource(item("botany", "wart"));
        int compost = b.internResource(item("botany", "compost"));
        int molten = b.internResource(item("botany", "molten"));
        int stem = b.internResource(item("botany", "crimson_stem"));
        addStd(b, crafting, "wart_to_compost", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, wart, 1)), List.of(new ProducedOutputSlot(compost, 1, 1.0f)));
        addStd(b, crafting, "compost_to_molten", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, compost, 1)), List.of(new ProducedOutputSlot(molten, 1, 1.0f)));
        addStd(b, crafting, "grow_stem", true, List.of(), RecipeEvidenceTier.tierA, List.of(inSingle(b, molten, 1)), List.of(new ProducedOutputSlot(stem, 1, 1.0f), new ProducedOutputSlot(wart, 7, 1.0f)));

        // 4. Multi-candidate tag self-multiplier (8 #glass_viewer + reagent -> 16 glass_viewer_phantom).
        int g1 = b.internResource(item("xy", "glass_clear"));
        int g2 = b.internResource(item("xy", "glass_phantom"));
        int membrane = b.internResource(item("minecraft", "phantom_membrane"));
        addStd(
            b, crafting, "xy_phantom_glass", true, List.of(), RecipeEvidenceTier.tierA,
            List.of(inPool(b, new int[]{g1, g2}, 8), inSingle(b, membrane, 1)),
            List.of(new ProducedOutputSlot(g2, 16, 1.0f))
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        QuotientGraph qg = model.quotientGraph();

        // Check 1: rechiseled tierC cut as thermodynamicAnomaly, vanilla bricks->slab stays core!
        assertEquals(RecipeRegime.thermodynamicAnomaly, model.regimeOf(findQrByPath(qg, "chisel_to_bricks")));
        assertEquals(RecipeRegime.core, model.regimeOf(findQrByPath(qg, "bricks_to_slab")));

        // Check 2: 3-hop ring cuts ONLY ring_ca_dupe, leaves honest_a / ring_ab / ring_bc intact!
        assertEquals(RecipeRegime.thermodynamicAnomaly, model.regimeOf(findQrByPath(qg, "ring_ca_dupe")));
        assertEquals(RecipeRegime.core, model.regimeOf(findQrByPath(qg, "honest_a")));
        assertEquals(RecipeRegime.core, model.regimeOf(findQrByPath(qg, "ring_ab")));
        assertEquals(RecipeRegime.core, model.regimeOf(findQrByPath(qg, "ring_bc")));

        // Check 3: mandatory breeder NOT falsely cut, recorded as MandatoryBreederScc!
        assertEquals(RecipeRegime.core, model.regimeOf(findQrByPath(qg, "grow_stem")));
        assertFalse(model.conservationAnalysis().mandatoryBreederSccs().isEmpty());

        // Check 4: multi-candidate tag self-multiplier captured in overlay annotations!
        assertEquals(1, model.conservationAnalysis().multiCandSelfOverlaps().size());

        // Check analytics report JSON builds cleanly!
        PackProductionAuditReport report = PackProductionAuditReport.build(model, 10);
        assertTrue(report.toJson().has("thermodynamics"));
    }

    @Test
    void wormholeDetectorSeparatesBeesAndEssenceNamespaceCutsFromCraftingAndMultiStageOreProcessing() {
        RecipeUniverse.Builder b = RecipeUniverse.builder(1L);
        String[] extMods = {"mod_a", "mod_b", "mod_c", "mod_d", "mod_e", "mod_f"};
        int[] extResources = new int[18];
        int[] extOres = new int[18];

        // Create 18 external resources across 6 mods (each with its own independent natural ore -> ingot smelting route).
        for (int i = 0; i < 18; i++) {
            String mod = extMods[i % extMods.length];
            extOres[i] = b.internResource(item(mod, "raw_ore_" + i));
            extResources[i] = b.internResource(item(mod, "ingot_" + i));
            addStd(
                b, smelting, "smelt_ext_" + i, false, List.of(machine("minecraft", "furnace")),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, extOres[i], 1)), List.of(new ProducedOutputSlot(extResources[i], 1, 1.0f))
            );
            // Normal crafting in minecraft:crafting (each ingot -> gear in same mod -> high NMI & low deltaH).
            int gear = b.internResource(item(mod, "gear_" + i));
            addStd(
                b, crafting, "craft_gear_" + i, true, List.of(),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, extResources[i], 4)), List.of(new ProducedOutputSlot(gear, 1, 1.0f))
            );
        }

        // 1. Multi-stage ore processing (washer -> sieve): sieve alone has 1-hop inputs in ind:*,
        //    but backward root trace recovers all 6 external ore namespaces -> MUST NOT be flagged!
        Namespace washerSys = Namespace.of("ind", "ore_washer");
        Namespace sieveSys = Namespace.of("ind", "ore_sieve");
        for (int i = 0; i < 18; i++) {
            int slurry = b.internResource(item("ind", "slurry_" + i));
            addStd(
                b, washerSys, "wash_" + i, false, List.of(machine("ind", "washer")),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, extOres[i], 1)), List.of(new ProducedOutputSlot(slurry, 1, 1.0f))
            );
            addStd(
                b, sieveSys, "sieve_" + i, false, List.of(machine("ind", "sieve")),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, slurry, 1)), List.of(new ProducedOutputSlot(extResources[i], 2, 1.0f))
            );
        }

        // 2. True wormhole system: bees:centrifuge (internal combs -> 18 external resources across 6 mods).
        Namespace beeSys = Namespace.of("bees", "centrifuge");
        for (int i = 0; i < 18; i++) {
            int comb = b.internResource(item("bees", "comb_" + i));
            addStd(
                b, beeSys, "spin_comb_" + i, false, List.of(machine("bees", "centrifuge")),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, comb, 1)), List.of(new ProducedOutputSlot(extResources[i], 1, 1.0f))
            );
        }

        // 3. True wormhole namespace cut inside minecraft:crafting: mystical:*_essence -> 18 external resources across 6 mods.
        for (int i = 0; i < 18; i++) {
            int essence = b.internResource(item("mystical", "essence_" + i));
            addStd(
                b, crafting, "essence_to_ext_" + i, true, List.of(),
                RecipeEvidenceTier.tierA, List.of(inSingle(b, essence, 8)), List.of(new ProducedOutputSlot(extResources[i], 4, 1.0f))
            );
        }

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(b.build());
        var detectedIds = model.wormholeAnalysis().detectedWormholes().stream()
                .map(WormholeSystemDetector.CandidateMetrics::identifier)
                .toList();

        assertTrue(detectedIds.contains("bees:centrifuge"), "Expected bees:centrifuge detected, got " + detectedIds);
        assertTrue(detectedIds.contains("ns:mystical"), "Expected ns:mystical namespace cut detected, got " + detectedIds);
        assertFalse(detectedIds.contains("minecraft:crafting"), "minecraft:crafting must NOT be flagged: " + detectedIds);
        assertFalse(detectedIds.contains("minecraft:smelting"), "minecraft:smelting must NOT be flagged: " + detectedIds);
        assertFalse(detectedIds.contains("ind:ore_sieve"), "Multi-stage ind:ore_sieve must NOT be flagged: " + detectedIds);
    }

    private static int findQrByPath(QuotientGraph qg, String pathSuffix) {
        for (QuotientGraph.QuotientRecipe qr : qg.recipes()) {
            for (QuotientGraph.QuotientBranch br : qr.branches()) {
                if (br.key().explicitRecipeId().map(rl -> rl.getPath().equals(pathSuffix)).orElse(false)) {
                    return qr.quotientRecipeId();
                }
            }
        }
        throw new AssertionError("QuotientRecipe not found: " + pathSuffix);
    }
}
