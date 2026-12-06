package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.BrokenAndExploitRecipePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ExoticAndPseudoDisplayPass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.IsomorphicChannelMergePass;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeGraphPurifierTest {

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static ComponentStackKey fluid(String ns, String path) {
        return OfflineContentTypes.fluid(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static void addSimple(
        RawRecipeGraph.Builder b,
        Namespace sys,
        ResourceLocation id,
        List<MachineEntry> machines,
        boolean hand,
        RecipeEvidenceTier tier,
        List<ConsumedInputSlot> inputs,
        List<ChannelSlot> channels,
        List<OutputSlot> outputs
    ) {
        b.addRecipe(
            sys,
            Optional.of(id),
            MachineCapabilityGroups.capabilityOf(sys),
            machines,
            hand,
            tier,
            tier == RecipeEvidenceTier.tierA ? 1.0 : 0.7,
            Set.of(),
            inputs,
            channels,
            outputs,
            100L,
            200L,
            0L,
            false
        );
    }

    @Test
    void p1ConservedSelfLoopFallbackAndSeededReplicationNormalization() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        ComponentStackKey bakeware = item("pamhc2foodcore", "bakewareitem");
        ComponentStackKey flour = item("pamhc2foodcore", "flouritem");
        ComponentStackKey bread = item("minecraft", "bread");
        ComponentStackKey seed = item("mysticalagriculture", "iron_seeds");
        ComponentStackKey essence = item("mysticalagriculture", "prosperity_shard");
        TagKey<?> bakewareTag = OfflineContentTypes.tagFor(
            OfflineContentTypes.itemContentType,
            ResourceLocation.fromNamespaceAndPath("c", "tool_bakeware")
        );

        // Single-member tag conserved self-loop.
        addSimple(
            b,
            crafting,
            ResourceLocation.fromNamespaceAndPath("test", "bread_bakeware"),
            List.of(machine("minecraft", "crafting_table")),
            true,
            RecipeEvidenceTier.tierA,
            List.of(
                RawRecipeGraph.poolInput(b, Optional.of(bakewareTag), List.of(bakeware), 1L),
                RawRecipeGraph.singleInput(b, flour, 2L)
            ),
            List.of(),
            List.of(RawRecipeGraph.output(b, bread, 1L), RawRecipeGraph.output(b, bakeware, 1L))
        );

        // Legitimate seeded replication (1 seed + 4 essence -> 2 seed).
        addSimple(
            b,
            Namespace.of("mystical", "infusion"),
            ResourceLocation.fromNamespaceAndPath("test", "seed_dup"),
            List.of(machine("mystical", "altar")),
            false,
            RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, seed, 1L), RawRecipeGraph.singleInput(b, essence, 4L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, seed, 2L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        assertEquals(0, purified.auditReport().totalQuarantined());
        assertEquals(2, purified.mainRecipes().size());

        int breadId = purified.resourceIdOf(bread);
        var breadRecipe = purified.mainRecipe(purified.mainPrimaryProducersOf(breadId)[0]);
        assertEquals(1, breadRecipe.consumedInputs().size());
        assertEquals(1, breadRecipe.branches().get(0).channelSlots().size());
        assertEquals(ChannelSlotKind.catalyst, breadRecipe.branches().get(0).channelSlots().get(0).kind());

        int seedId = purified.resourceIdOf(seed);
        var seedRecipe = purified.mainRecipe(purified.mainPrimaryProducersOf(seedId)[0]);
        assertEquals(1, seedRecipe.consumedInputs().size());
        assertEquals(1L, seedRecipe.outputs().get(0).amount());
        assertEquals(ChannelSlotKind.seed, seedRecipe.branches().get(0).channelSlots().get(0).kind());
    }

    @Test
    void p2QuarantinesAmplificationBrokenTierCZeroInputMultiRowJeiAndTwoHopLoop() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace jeiDrain = Namespace.of("jei", "category/create/draining");
        Namespace jeiVillager = Namespace.of("jei", "category/jeistuff/villager_trade");
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace crushing = Namespace.of("jei", "category/mod/crushing");

        ComponentStackKey emerald = item("minecraft", "emerald");
        ComponentStackKey darkTankWater = OfflineContentTypes.itemWithComponents(
            ResourceLocation.fromNamespaceAndPath("evilcraft", "dark_tank"),
            "{\"fluid\":\"minecraft:water\"}"
        );
        ComponentStackKey water = fluid("minecraft", "water");
        ComponentStackKey bucket = item("minecraft", "bucket");
        ComponentStackKey waterBucket = item("minecraft", "water_bucket");
        ComponentStackKey ice = item("minecraft", "ice");
        ComponentStackKey packedIce = item("minecraft", "packed_ice");

        // 1. Pure perpetual motion: 1 emerald -> 2 emerald.
        addSimple(
            b,
            jeiVillager,
            ResourceLocation.fromNamespaceAndPath("test", "dup_emerald"),
            List.of(),
            false,
            RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.singleInput(b, emerald, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, emerald, 2L))
        );

        // 2. Broken tierC zero-input in draining system (normal bucket drain exists too).
        addSimple(
            b,
            jeiDrain,
            ResourceLocation.fromNamespaceAndPath("test", "normal_drain"),
            List.of(machine("create", "item_drain")),
            false,
            RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.singleInput(b, waterBucket, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, bucket, 1L), RawRecipeGraph.output(b, water, 1000L))
        );
        addSimple(
            b,
            jeiDrain,
            ResourceLocation.fromNamespaceAndPath("test", "broken_tank_drain"),
            List.of(machine("create", "item_drain")),
            false,
            RecipeEvidenceTier.tierC,
            List.of(),
            List.of(RawRecipeGraph.catalystInput(b, darkTankWater, 1L)),
            List.of(RawRecipeGraph.output(b, water, 1000L))
        );

        // 3. Corrupted JEI multi-row table (4 identical inputs -> 2 distinct outputs).
        List<ConsumedInputSlot> fourInputs = List.of(
            RawRecipeGraph.singleInput(b, item("minecraft", "wheat"), 1L),
            RawRecipeGraph.singleInput(b, item("minecraft", "carrot"), 1L),
            RawRecipeGraph.singleInput(b, item("minecraft", "potato"), 1L),
            RawRecipeGraph.singleInput(b, item("minecraft", "beetroot"), 1L)
        );
        addSimple(
            b,
            jeiVillager,
            ResourceLocation.fromNamespaceAndPath("test", "trade_row_1"),
            List.of(),
            false,
            RecipeEvidenceTier.tierC,
            fourInputs,
            List.of(),
            List.of(RawRecipeGraph.output(b, item("minecraft", "bread"), 1L))
        );
        addSimple(
            b,
            jeiVillager,
            ResourceLocation.fromNamespaceAndPath("test", "trade_row_2"),
            List.of(),
            false,
            RecipeEvidenceTier.tierC,
            fourInputs,
            List.of(),
            List.of(RawRecipeGraph.output(b, item("minecraft", "cake"), 1L))
        );

        // 4. 2-hop amplification cycle: 1 ice -> 1 packed_ice (tierC) and 1 packed_ice -> 9 ice (tierA).
        addSimple(
            b,
            crushing,
            ResourceLocation.fromNamespaceAndPath("test", "cheap_packed_ice"),
            List.of(machine("mod", "freezer")),
            false,
            RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.singleInput(b, ice, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, packedIce, 1L))
        );
        addSimple(
            b,
            crafting,
            ResourceLocation.fromNamespaceAndPath("test", "unpack_packed_ice"),
            List.of(machine("minecraft", "crafting_table")),
            true,
            RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, packedIce, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, ice, 9L))
        );
        // Give packed_ice a real crafting producer so cheap_packed_ice isn't sole producer.
        addSimple(
            b,
            crafting,
            ResourceLocation.fromNamespaceAndPath("test", "real_packed_ice"),
            List.of(machine("minecraft", "crafting_table")),
            true,
            RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, ice, 9L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, packedIce, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        var p2Audit = purified.auditReport().entryFor(BrokenAndExploitRecipePass.passId).orElseThrow();
        assertEquals(1, p2Audit.counters().get("singleRecipeAmplification"));
        assertEquals(1, p2Audit.counters().get("brokenTierCZeroInput"));
        assertEquals(2, p2Audit.counters().get("jeiMultiRowTable"));
        assertEquals(1, p2Audit.counters().get("twoHopAmplification"));
        assertEquals(4, purified.quarantined(QuarantineBucket.exploit).size());
        assertEquals(1, purified.quarantined(QuarantineBucket.suspicious).size());
    }

    @Test
    void p3DistinguishesExoticAndDisplayFromLegitimateSieveAndStonecutting() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace wandering = Namespace.of("jei", "category/trader/wandering_trade");
        Namespace pipesDisplay = Namespace.of("jei", "category/pipe_connector/supported_pipes");
        Namespace stonecutter = Namespace.of("jei", "category/mod/stonecutting");
        Namespace sieve = Namespace.of("jei", "category/exdeorum/sieve");

        ComponentStackKey emerald = item("minecraft", "emerald");
        ComponentStackKey pipeTool = item("pipe_connector", "connector");
        ComponentStackKey stone = item("minecraft", "stone");
        ComponentStackKey gravel = item("minecraft", "gravel");
        ComponentStackKey mesh = item("exdeorum", "iron_mesh");
        ComponentStackKey rawBase = item("minecraft", "cobblestone");

        // Build 18 cross-namespace items that all have normal crafting recipes.
        String[] namespaces = {"mod_a", "mod_b", "mod_c", "mod_d", "mod_e", "mod_f"};
        for (int i = 0; i < 18; i++) {
            ComponentStackKey target = item(namespaces[i % namespaces.length], "widget_" + i);
            addSimple(
                b,
                crafting,
                ResourceLocation.fromNamespaceAndPath("test", "native_" + i),
                List.of(machine("minecraft", "crafting_table")),
                true,
                RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.singleInput(b, rawBase, 2L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, target, 1L))
            );
            // Exotic trader: 1 emerald -> widget_i (with a trader machine, 0 lexical overlap, 100% alt source).
            addSimple(
                b,
                wandering,
                ResourceLocation.fromNamespaceAndPath("test", "trade_" + i),
                List.of(machine("trader", "booth")),
                false,
                RecipeEvidenceTier.tierC,
                List.of(RawRecipeGraph.singleInput(b, emerald, 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, target, 1L))
            );
            // Pseudo-display catalog: 1 connector -> widget_i, NO machine and NOT hand-craftable.
            addSimple(
                b,
                pipesDisplay,
                ResourceLocation.fromNamespaceAndPath("test", "pipe_disp_" + i),
                List.of(),
                false,
                RecipeEvidenceTier.tierC,
                List.of(RawRecipeGraph.singleInput(b, pipeTool, 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, target, 1L))
            );
            // Legitimate stonecutting: high lexical overlap ("stone_slab_0", "stone_brick_1", ...).
            ComponentStackKey stoneVar = item("minecraft", "stone_cut_" + i);
            addSimple(
                b,
                stonecutter,
                ResourceLocation.fromNamespaceAndPath("test", "cut_" + i),
                List.of(machine("minecraft", "stonecutter")),
                false,
                RecipeEvidenceTier.tierC,
                List.of(RawRecipeGraph.singleInput(b, stone, 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, stoneVar, 1L))
            );
            // Legitimate sieve: has mesh catalyst slot (channelSlots non-empty!).
            addSimple(
                b,
                sieve,
                ResourceLocation.fromNamespaceAndPath("test", "sieve_" + i),
                List.of(machine("exdeorum", "oak_sieve")),
                false,
                RecipeEvidenceTier.tierC,
                List.of(RawRecipeGraph.singleInput(b, gravel, 1L)),
                List.of(RawRecipeGraph.catalystInput(b, mesh, 1L)),
                List.of(RawRecipeGraph.output(b, target, 1L))
            );
        }

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        var p3Audit = purified.auditReport().entryFor(ExoticAndPseudoDisplayPass.passId).orElseThrow();
        assertEquals(18, p3Audit.counters().get("exoticTransmutationRecipes"));
        assertEquals(18, p3Audit.counters().get("pseudoDisplayRecipes"));
        assertTrue(purified.quarantinedBySystem(stonecutter).isEmpty());
        assertTrue(purified.quarantinedBySystem(sieve).isEmpty());
        assertEquals(18, purified.quarantined(QuarantineBucket.exoticOptIn).size());
        assertEquals(18, purified.quarantined(QuarantineBucket.display).size());
    }

    @Test
    void p4DecomposesPackingTreesAndVariantStarCliquesWithoutBreakingAnvilOrRedBed() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace smelting = Namespace.ofMc("smelting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // Packing family: raw_iron -> iron_ingot <-> iron_block, iron_ingot <-> iron_nugget, plus anvil needing iron_block.
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey ingot = item("minecraft", "iron_ingot");
        ComponentStackKey block = item("minecraft", "iron_block");
        ComponentStackKey nugget = item("minecraft", "iron_nugget");
        ComponentStackKey anvil = item("minecraft", "anvil");

        addSimple(
            b, smelting, ResourceLocation.fromNamespaceAndPath("test", "smelt_iron"), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, ingot, 1L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "pack_block"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, ingot, 9L)), List.of(), List.of(RawRecipeGraph.output(b, block, 1L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "unpack_block"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, block, 1L)), List.of(), List.of(RawRecipeGraph.output(b, ingot, 9L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "to_nuggets"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, ingot, 1L)), List.of(), List.of(RawRecipeGraph.output(b, nugget, 9L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "from_nuggets"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, nugget, 9L)), List.of(), List.of(RawRecipeGraph.output(b, ingot, 1L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "anvil"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, block, 3L), RawRecipeGraph.singleInput(b, ingot, 4L)), List.of(), List.of(RawRecipeGraph.output(b, anvil, 1L))
        );

        // Variant tag recoloring family: string -> white_wool; #wool + dye_i -> wool_i (5 colors); red_wool -> red_bed.
        ComponentStackKey string = item("minecraft", "string");
        List<ComponentStackKey> wools = List.of(
            item("minecraft", "white_wool"),
            item("minecraft", "red_wool"),
            item("minecraft", "blue_wool"),
            item("minecraft", "green_wool"),
            item("minecraft", "yellow_wool")
        );
        TagKey<?> woolTag = OfflineContentTypes.tagFor(
            OfflineContentTypes.itemContentType,
            ResourceLocation.fromNamespaceAndPath("minecraft", "wool")
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "white_wool_from_string"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, string, 4L)), List.of(), List.of(RawRecipeGraph.output(b, wools.get(0), 1L))
        );
        for (int i = 0; i < wools.size(); i++) {
            ComponentStackKey dye = item("minecraft", "dye_" + i);
            addSimple(
                b, crafting, ResourceLocation.fromNamespaceAndPath("test", "dye_wool_" + i), table, true, RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.poolInput(b, Optional.of(woolTag), wools, 1L), RawRecipeGraph.singleInput(b, dye, 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, wools.get(i), 1L))
            );
        }

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        int ingotId = purified.resourceIdOf(ingot);
        int blockId = purified.resourceIdOf(block);
        int whiteWoolId = purified.resourceIdOf(wools.get(0));
        int redWoolId = purified.resourceIdOf(wools.get(1));

        // Packing anchor MUST be iron_ingot; ingot -> block stays in MAIN; block -> ingot moved to stock overlay.
        var pf = purified.packingFamilyOf(ingotId).orElseThrow();
        assertEquals(ingotId, pf.anchorResourceId());
        assertEquals(1, purified.mainPrimaryProducersOf(blockId).length);
        assertFalse(purified.packingStockUnpackFrom(blockId).isEmpty());
        // Only raw_iron -> ingot remains as main producer of ingot (no packing cycle back to ingot!).
        assertEquals(1, purified.mainPrimaryProducersOf(ingotId).length);

        // Variant family canonical base MUST be white_wool; red_wool has height-1 star edge from white_wool!
        var vf = purified.variantFamiliesOf(redWoolId).get(0);
        assertEquals(whiteWoolId, vf.canonicalBaseResourceId());
        var redEdge = Objects.requireNonNull(vf.starEdgesByTarget().get(redWoolId));
        assertEquals(whiteWoolId, redEdge.canonicalBaseResourceId());
        assertFalse(vf.starEdgesByTarget().containsKey(whiteWoolId));
    }

    @Test
    void p5ToP10CarrierMassSinkRecyclingTerminalUpgradesMachineHygieneZeroGenAndIsomorphicMerge() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace composter = Namespace.ofMc("composting");
        Namespace furnace = Namespace.ofMc("smelting");
        Namespace mekanismSmelt = Namespace.of("mekanism", "smelting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey bucket = item("minecraft", "bucket");
        ComponentStackKey boneMeal = item("minecraft", "bone_meal");
        ComponentStackKey bone = item("minecraft", "bone");
        ComponentStackKey chestplate = item("minecraft", "iron_chestplate");
        ComponentStackKey leather = item("minecraft", "leather");

        // Native bucket craft (single output -> must NOT be flagged as carrier byproduct).
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "craft_bucket"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, iron, 3L)), List.of(), List.of(RawRecipeGraph.output(b, bucket, 1L))
        );
        // 16 multi-output recipes returning 1 bucket + dish, and 1 recipe consuming bucket.
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "fill_bucket"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, bucket, 1L)), List.of(), List.of(RawRecipeGraph.output(b, item("test", "filled_bucket"), 1L))
        );
        for (int i = 0; i < 16; i++) {
            addSimple(
                b, crafting, ResourceLocation.fromNamespaceAndPath("test", "dish_" + i), table, true, RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.singleInput(b, item("test", "milk_" + i), 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, item("test", "dish_out_" + i), 1L), RawRecipeGraph.output(b, bucket, 1L))
            );
        }

        // Mass-sink: 55 plants -> bone_meal in composting, plus native bone -> bone_meal in crafting.
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "bone_to_meal"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, bone, 1L)), List.of(), List.of(RawRecipeGraph.output(b, boneMeal, 3L))
        );
        for (int i = 0; i < 55; i++) {
            addSimple(
                b, composter, ResourceLocation.fromNamespaceAndPath("test", "compost_" + i), List.of(machine("minecraft", "composter")), false, RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.singleInput(b, item("test", "plant_" + i), 1L)), List.of(), List.of(RawRecipeGraph.output(b, boneMeal, 1L))
            );
        }

        // Recycling back-edge: iron + leather -> chestplate, and chestplate -> iron (iron has other producer).
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "make_chestplate"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, iron, 8L), RawRecipeGraph.singleInput(b, leather, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, chestplate, 1L))
        );
        addSimple(
            b, furnace, ResourceLocation.fromNamespaceAndPath("test", "melt_chestplate"), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, chestplate, 1L)), List.of(), List.of(RawRecipeGraph.output(b, iron, 1L))
        );

        // Terminal component upgrade leaf: spell_book + scroll -> spell_book[lvl3] (consumerCount == 0).
        ResourceLocation spellBookLoc = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "spell_book");
        ComponentStackKey bareBook = OfflineContentTypes.item(spellBookLoc);
        ComponentStackKey upgradedBook = OfflineContentTypes.itemWithComponents(spellBookLoc, "{\"lvl\":3}");
        addSimple(
            b, Namespace.of("irons_spellbooks", "arcane_anvil"), ResourceLocation.fromNamespaceAndPath("test", "upgrade_book"),
            List.of(machine("irons_spellbooks", "arcane_anvil")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, bareBook, 1L), RawRecipeGraph.singleInput(b, item("irons_spellbooks", "scroll"), 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, upgradedBook, 1L))
        );

        // Machine hygiene + Isomorphic merge: craftable furnace + creative_furnace (uncraftable) both on raw_iron -> iron_ingot,
        // PLUS a second system mekanism:smelting with identical stoichiometry raw_iron -> iron_ingot!
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "craft_furnace"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, item("minecraft", "cobblestone"), 8L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, furnaceItem, 1L))
        );
        addSimple(
            b, furnace, ResourceLocation.fromNamespaceAndPath("test", "smelt_iron_vanilla"),
            List.of(machine("minecraft", "furnace"), machine("test", "creative_furnace")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, iron, 1L))
        );
        addSimple(
            b, mekanismSmelt, ResourceLocation.fromNamespaceAndPath("test", "smelt_iron_mek"),
            List.of(machine("mekanism", "energized_smelter")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, iron, 1L))
        );

        // Zero-consumption generator (R6 candidate base source).
        ComponentStackKey voidOre = item("test", "void_ore");
        addSimple(
            b, Namespace.of("test", "void_miner"), ResourceLocation.fromNamespaceAndPath("test", "mine_ore"),
            List.of(machine("test", "laser_base")), false, RecipeEvidenceTier.tierA,
            List.of(), List.of(), List.of(RawRecipeGraph.output(b, voidOre, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());

        // Carrier return: bucket flagged, native bucket craft remains the sole primary producer of bucket!
        int bucketId = purified.resourceIdOf(bucket);
        assertTrue(purified.isCarrierReturnResource(bucketId));
        assertEquals(1, purified.mainPrimaryProducersOf(bucketId).length);

        // Mass sink: all 55 compost recipes moved to stock wakeup; bone -> bone_meal stays in MAIN.
        int boneMealId = purified.resourceIdOf(boneMeal);
        assertEquals(1, purified.mainPrimaryProducersOf(boneMealId).length);
        assertTrue(purified.stockWakeupRecipes().size() >= 56); // 55 compost + 1 melt_chestplate

        // Terminal upgrade indexed!
        int upgradedId = purified.resourceIdOf(upgradedBook);
        assertEquals(1, purified.terminalUpgradesForTarget(upgradedId).size());
        assertEquals(0, purified.mainPrimaryProducersOf(upgradedId).length);

        // Isomorphic merge + machine hygiene: raw_iron -> iron_ingot merged into 1 LogicalRecipe with 2 branches,
        // and creative_furnace stripped from the vanilla smelting branch!
        int ironId = purified.resourceIdOf(iron);
        assertEquals(1, purified.mainPrimaryProducersOf(ironId).length);
        var ironLogical = purified.mainRecipe(purified.mainPrimaryProducersOf(ironId)[0]);
        assertEquals(2, ironLogical.branches().size());
        var vanillaBranch = ironLogical.branches().stream()
                .filter(br -> br.systemId().equals(furnace))
                .findFirst()
                .orElseThrow();
        assertEquals(1, vanillaBranch.compatibleMachines().size());
        assertEquals(furnaceItem, vanillaBranch.compatibleMachines().get(0).contentKey().orElseThrow());

        // Zero-consumption generator marked as candidate base source!
        assertTrue(purified.isCandidateBaseSource(purified.resourceIdOf(voidOre)));
        assertEquals(1, purified.zeroConsumptionGeneratorIds().length);

        // Extensibility check: disabling IsomorphicChannelMergePass yields unmerged main recipes and marks audit disabled.
        PurificationConfig noMergeCfg = PurificationConfig.builder()
                .disablePass(IsomorphicChannelMergePass.passId)
                .build();
        PurifiedRecipeGraph unmerged = RecipeGraphPurifier.defaults().run(b.build(), noMergeCfg);
        assertFalse(unmerged.auditReport().entryFor(IsomorphicChannelMergePass.passId).orElseThrow().enabled());
        assertEquals(2, unmerged.mainPrimaryProducersOf(unmerged.resourceIdOf(iron)).length);

        // Custom pass registration works cleanly.
        Namespace customId = Namespace.of("test", "custom_audit_pass");
        GraphPurificationPass customPass = new GraphPurificationPass() {
            @Override
            public Namespace id() {
                return customId;
            }

            @Override
            public PurificationPhase phase() {
                return PurificationPhase.classify;
            }

            @Override
            public int defaultOrder() {
                return 105;
            }

            @Override
            public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
                return new PassAuditEntry(
                    customId,
                    phase(),
                    true,
                    graph.recipeCount(),
                    0,
                    0,
                    0,
                    0L,
                    List.of(),
                    List.of(),
                    Map.of("customSeen", graph.recipeCount())
                );
            }
        };
        PurifiedRecipeGraph withCustom = RecipeGraphPurifier.defaults().withPass(customPass).run(b.build());
        assertTrue(withCustom.auditReport().entryFor(customId).isPresent());
        assertEquals(b.build().recipes().size(), withCustom.auditReport().entryFor(customId).get().counters().get("customSeen"));
    }

    @Test
    void p3QuarantinesComponentVariantFanoutAndP4HandlesMultiCandidateTagPacking() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(99L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace beeCentrifuge = Namespace.of("jei", "category/productivebees/centrifuge");
        Namespace altSys = Namespace.of("minecraft", "smelting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // 1. Multi-candidate tag compression/decompression pair (like excessive_utilities 6_to_5):
        ComponentStackKey baseStone = item("minecraft", "cobbled_deepslate");
        ComponentStackKey comp5 = item("allthecompressed", "cobbled_deepslate_5x");
        ComponentStackKey comp6A = item("allthecompressed", "cobbled_deepslate_6x");
        ComponentStackKey comp6B = item("excessive_utilities", "compressed_cobbled_deepslate_6");
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "pack_5_to_6"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, comp5, 9L)), List.of(), List.of(RawRecipeGraph.output(b, comp6A, 1L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "unpack_tag_6_to_5"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.poolInput(b, Optional.empty(), List.of(comp6A, comp6B), 1L)), List.of(), List.of(RawRecipeGraph.output(b, comp5, 9L))
        );
        // Give comp5 an external producer so comp5 becomes packing anchor and 6_to_5 is oriented inward.
        addSimple(
            b, altSys, ResourceLocation.fromNamespaceAndPath("test", "ext_comp5"), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, baseStone, 9L)), List.of(), List.of(RawRecipeGraph.output(b, comp5, 1L))
        );

        // 2. Bare-ID component-variant fanout (24 distinct comb component variants across 6 output namespaces with alt producers):
        String[] outMods = {"minecraft", "mekanism", "create", "ae2", "powah", "thermal"};
        ResourceLocation combLoc = ResourceLocation.fromNamespaceAndPath("productivebees", "configurable_honeycomb");
        for (int i = 0; i < 24; i++) {
            ComponentStackKey combVariant = OfflineContentTypes.itemWithComponents(combLoc, "bee=" + i);
            ComponentStackKey prod = item(outMods[i % outMods.length], "resource_" + i);
            ComponentStackKey ore = item("test", "raw_" + i);
            addSimple(
                b, altSys, ResourceLocation.fromNamespaceAndPath("test", "alt_" + i), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.singleInput(b, ore, 1L)), List.of(), List.of(RawRecipeGraph.output(b, prod, 1L))
            );
            addSimple(
                b, beeCentrifuge, ResourceLocation.fromNamespaceAndPath("productivebees", "comb_" + i), List.of(machine("productivebees", "centrifuge")), false, RecipeEvidenceTier.tierC,
                List.of(RawRecipeGraph.singleInput(b, combVariant, 1L)), List.of(), List.of(RawRecipeGraph.output(b, prod, 1L))
            );
        }

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        assertEquals(24, purified.quarantinedBySystem(beeCentrifuge).size(), "Component-variant fanout must quarantine into exoticOptIn");
        assertEquals(
            24, purified.auditReport().entryFor(ExoticAndPseudoDisplayPass.passId).orElseThrow()
                    .counters().getOrDefault("componentVariantFanoutRecipes", 0)
        );
        assertFalse(
            purified.packingStockUnpackFrom(purified.resourceIdOf(comp6A)).isEmpty(),
            "Multi-candidate tag decompression 6_to_5 must be moved into packingStockOverlay"
        );
    }

    @Test
    void r4PreservesCrossContentTypeOneToOnePhaseConversionsInMain() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace condSys = Namespace.of("mekanism", "condensentrating");
        Namespace decondSys = Namespace.of("mekanism", "decondensentrating");
        Namespace prcSys = Namespace.of("mekanism", "reaction");
        Namespace drainSys = Namespace.of("jei", "category/create/draining");
        List<MachineEntry> rotary = List.of(machine("mekanism", "rotary_condensentrator"));

        ComponentStackKey chemEthene = OfflineContentTypes.bare(Namespace.of("mekanism", "chemical"), "mekanism:ethene");
        ComponentStackKey fluidEthene = OfflineContentTypes.fluid("mekanism:ethene");
        ComponentStackKey etheneBucket = item("mekanism", "ethene_bucket");
        ComponentStackKey biofuel = item("mekanism", "bio_fuel");

        // External producer for chemical ethene (1 producer) vs two dummy bucket-drain producers for fluid ethene.
        addSimple(
            b, prcSys, ResourceLocation.fromNamespaceAndPath("mekanism", "prc_ethene"), List.of(machine("mekanism", "prc")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, biofuel, 2L)), List.of(), List.of(RawRecipeGraph.output(b, chemEthene, 100L))
        );
        addSimple(
            b, drainSys, ResourceLocation.fromNamespaceAndPath("create", "drain_1"), List.of(machine("create", "item_drain")), false, RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.singleInput(b, etheneBucket, 1L)), List.of(), List.of(RawRecipeGraph.output(b, fluidEthene, 1000L))
        );
        addSimple(
            b, Namespace.of("test", "drain2"), ResourceLocation.fromNamespaceAndPath("test", "drain_2"), List.of(machine("test", "canning")), false, RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.singleInput(b, etheneBucket, 1L)), List.of(), List.of(RawRecipeGraph.output(b, fluidEthene, 1000L))
        );
        // 1:1 cross-content-type phase conversion: chemical <-> fluid.
        addSimple(
            b, condSys, ResourceLocation.fromNamespaceAndPath("mekanism", "rotary_cond"), rotary, false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, chemEthene, 1L)), List.of(), List.of(RawRecipeGraph.output(b, fluidEthene, 1L))
        );
        addSimple(
            b, decondSys, ResourceLocation.fromNamespaceAndPath("mekanism", "rotary_decond"), rotary, false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, fluidEthene, 1L)), List.of(), List.of(RawRecipeGraph.output(b, chemEthene, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        int flId = purified.resourceIdOf(fluidEthene);
        int chId = purified.resourceIdOf(chemEthene);
        assertTrue(purified.packingFamilyOf(flId).isEmpty(), "Cross-type 1:1 phase conversion must not be collapsed into PackingFamily");
        assertTrue(purified.packingFamilyOf(chId).isEmpty());
        boolean hasCondInMain = false;
        for (int lid : purified.mainPrimaryProducersOf(flId)) {
            if (purified.mainRecipe(lid).branches().stream().anyMatch(br -> br.systemId().equals(condSys))) {
                hasCondInMain = true;
            }
        }
        assertTrue(hasCondInMain, "chemical -> fluid condensentrating must remain active in MAIN");
    }

    @Test
    void r4MovesAllDuplicateConservedUnpackRecipesIntoPackingStockOverlay() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        ComponentStackKey heart = item("allthemodium", "piglich_heart");
        ComponentStackKey block = item("allthemodium", "piglich_heart_block");

        // 1 packing recipe + 2 distinct decompressing recipes (mirroring ATM10 Lite's mod + KubeJS recipes).
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("allthemodium", "piglich_heart_block"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, heart, 9L)), List.of(), List.of(RawRecipeGraph.output(b, block, 1L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("allthemods", "heart_decompression"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, block, 1L)), List.of(), List.of(RawRecipeGraph.output(b, heart, 9L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("allthemodium", "piglich_heart"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, block, 1L)), List.of(), List.of(RawRecipeGraph.output(b, heart, 9L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        int heartId = purified.resourceIdOf(heart);
        int blockId = purified.resourceIdOf(block);
        assertEquals(
            0,
            purified.mainPrimaryProducersOf(heartId).length,
            "All duplicate block->heart unpack recipes must move to packingStockOverlay so mob-drop leaf stays acyclic"
        );
        assertEquals(2, purified.packingStockUnpackFrom(blockId).size());
    }

    @Test
    void purifierStripsMultiCandidateSelfMultipliersAndMultiHopSisoAmplificationAndMultiUnitCarriers() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace chiselSys = Namespace.of("rechiseled", "chiseling");
        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));
        List<MachineEntry> chisel = List.of(machine("rechiseled", "chisel"));

        // 1. Multi-candidate 1-hop self-multiplier: otherflower + #dyes/yellow(yellow_dye, dandelion_dye) -> 3x yellow_dye
        ComponentStackKey otherflower = item("occultism", "otherflower");
        ComponentStackKey yellowDye = item("minecraft", "yellow_dye");
        ComponentStackKey altYellow = item("test", "alt_yellow");
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("occultism", "otherflower_to_yellow_dye"), table, true, RecipeEvidenceTier.tierA,
            List.of(
                RawRecipeGraph.singleInput(b, otherflower, 1L),
                RawRecipeGraph.poolInput(b, Optional.empty(), List.of(yellowDye, altYellow), 1L)
            ),
            List.of(),
            List.of(RawRecipeGraph.output(b, yellowDye, 3L))
        );

        // 2. Bounded multi-hop SISO amplification inside a multi-candidate chiseling recipe:
        //    3 deepslate_bricks -> 6 deepslate_tile_slab; rechiseled({deepslate_tile_slab, polished_deepslate}) -> 1 deepslate_bricks
        ComponentStackKey bricks = item("minecraft", "deepslate_bricks");
        ComponentStackKey tiles = item("minecraft", "deepslate_tiles");
        ComponentStackKey tileSlab = item("minecraft", "deepslate_tile_slab");
        ComponentStackKey polished = item("minecraft", "polished_deepslate");
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("minecraft", "bricks_to_tiles"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, bricks, 4L)), List.of(), List.of(RawRecipeGraph.output(b, tiles, 4L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("minecraft", "tiles_to_slab"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, tiles, 3L)), List.of(), List.of(RawRecipeGraph.output(b, tileSlab, 6L))
        );
        addSimple(
            b, chiselSys, ResourceLocation.fromNamespaceAndPath("rechiseled", "to_bricks"), chisel, false, RecipeEvidenceTier.tierC,
            List.of(RawRecipeGraph.poolInput(b, Optional.empty(), List.of(tileSlab, polished), 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, bricks, 1L))
        );

        // 3. Multi-unit carrier return byproduct: 4x milk_bottle + 1x bucket -> 1x milk_bucket + 4x glass_bottle
        ComponentStackKey glass = item("minecraft", "glass");
        ComponentStackKey bottle = item("minecraft", "glass_bottle");
        ComponentStackKey bucket = item("minecraft", "bucket");
        ComponentStackKey milkBucket = item("createfood", "skim_milk_bucket");
        ComponentStackKey milkBottle = item("createfood", "skim_milk_bottle");
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("minecraft", "glass_bottle"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, glass, 3L)), List.of(), List.of(RawRecipeGraph.output(b, bottle, 3L))
        );
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("createfood", "fill_milk_bottle"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, bottle, 1L), RawRecipeGraph.singleInput(b, milkBucket, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, milkBottle, 1L), RawRecipeGraph.output(b, bucket, 1L))
        );
        for (int i = 0; i < 16; i++) {
            ComponentStackKey soup = item("test", "bottle_dish_" + i);
            ComponentStackKey soupOut = item("test", "bowl_dish_" + i);
            addSimple(
                b, crafting, ResourceLocation.fromNamespaceAndPath("test", "dish_" + i), table, true, RecipeEvidenceTier.tierA,
                List.of(RawRecipeGraph.singleInput(b, soup, 1L)),
                List.of(),
                List.of(RawRecipeGraph.output(b, soupOut, 1L), RawRecipeGraph.output(b, bottle, 1L))
            );
        }
        addSimple(
            b, crafting, ResourceLocation.fromNamespaceAndPath("createfood", "skim_milk_bucket_from_bottles"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, milkBottle, 4L), RawRecipeGraph.singleInput(b, bucket, 1L)),
            List.of(),
            List.of(RawRecipeGraph.output(b, milkBucket, 1L), RawRecipeGraph.output(b, bottle, 4L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());

        // Check 1: yellow_dye stripped from #dyes/yellow slot, altYellow remains!
        int yellowId = purified.resourceIdOf(yellowDye);
        int altYellowId = purified.resourceIdOf(altYellow);
        int[] yellowProds = purified.mainPrimaryProducersOf(yellowId);
        assertEquals(1, yellowProds.length);
        var yellowSlot = purified.mainRecipe(yellowProds[0]).consumedInputs().get(1);
        assertEquals(1, yellowSlot.candidateResourceIds().length);
        assertEquals(altYellowId, yellowSlot.candidateResourceIds()[0]);

        // Check 2: deepslate_tile_slab stripped from rechiseled(-> bricks) slot, polished_deepslate remains!
        int bricksId = purified.resourceIdOf(bricks);
        int polishedId = purified.resourceIdOf(polished);
        int[] bricksProds = purified.mainPrimaryProducersOf(bricksId);
        assertEquals(1, bricksProds.length);
        var chiselIn = purified.mainRecipe(bricksProds[0]).consumedInputs().get(0);
        assertEquals(1, chiselIn.candidateResourceIds().length);
        assertEquals(polishedId, chiselIn.candidateResourceIds()[0]);

        // Check 3: 4x glass_bottle is demoted to carrierReturnByproduct (not a primary producer of glass_bottle)!
        int bottleId = purified.resourceIdOf(bottle);
        int milkBucketId = purified.resourceIdOf(milkBucket);
        assertTrue(purified.isCarrierReturnResource(bottleId));
        assertEquals(1, purified.mainPrimaryProducersOf(bottleId).length, "Only native glass_bottle craft should be a primary producer");
        int[] milkProds = purified.mainPrimaryProducersOf(milkBucketId);
        assertEquals(1, milkProds.length);
        assertTrue(
            purified.mainRecipe(milkProds[0]).outputs().get(1).carrierReturnByproduct(),
            "4x glass_bottle return must be tagged as carrierReturnByproduct"
        );
    }
}
