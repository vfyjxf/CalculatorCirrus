package dev.vfyjxf.cirrus.planning.normalize;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class DualTagClassifierStructuralTest {

    private static final Namespace crafting = Namespace.of("minecraft", "crafting");
    private static final Namespace smelting = Namespace.of("minecraft", "smelting");
    private static final Namespace composting = Namespace.of("minecraft", "composting");
    private static final Namespace colonyCrafter = Namespace.of("jei", "category/minecolonies/crafter");

    @Test
    void detectsLexicalRecolorButNotInitialDyeing() {
        RawRecipeRecord recolor = recipe(
            crafting,
            "native",
            "recolor_wool",
            List.of(slot(Items.RED_WOOL), slot(Items.BLUE_DYE)),
            List.of(out(Items.BLUE_WOOL, 1)),
            Set.of()
        );
        Set<CanonicalRecipeTag> recolorTags = DualTagClassifier.tagSet(DualTagClassifier.classify(recolor, false, false));
        assertTrue(recolorTags.contains(CanonicalRecipeTag.recolor));

        RawRecipeRecord normalDye = recipe(
            crafting,
            "native",
            "dye_glass",
            List.of(slot(Items.GLASS), slot(Items.BLUE_DYE)),
            List.of(out(Items.BLUE_STAINED_GLASS, 1)),
            Set.of()
        );
        Set<CanonicalRecipeTag> normalTags = DualTagClassifier.tagSet(DualTagClassifier.classify(normalDye, false, false));
        assertFalse(normalTags.contains(CanonicalRecipeTag.recolor));
        assertTrue(normalTags.contains(CanonicalRecipeTag.normalProduction));
    }

    @Test
    void detectsMultiCandidateVariantExchange() {
        RawIngredientSlot multi = new RawIngredientSlot(
            Optional.empty(),
            List.of(ComponentStackKey.ofItem(Items.STONE_BRICKS), ComponentStackKey.ofItem(Items.CRACKED_STONE_BRICKS)),
            1L,
            SlotMatchMode.identity,
            0,
            1
        );
        RawRecipeRecord swap = recipe(
            crafting,
            "native",
            "chisel_swap",
            List.of(multi),
            List.of(out(Items.CRACKED_STONE_BRICKS, 1)),
            Set.of()
        );
        Set<CanonicalRecipeTag> tags = DualTagClassifier.tagSet(DualTagClassifier.classify(swap, false, false));
        assertTrue(tags.contains(CanonicalRecipeTag.variantSwap));
    }

    @Test
    void detectsProductToBaseMaterialRecyclingButNotRawOreSmelting() {
        RawRecipeRecord salvage = recipe(
            smelting,
            "native",
            "smelt_sword",
            List.of(slot(Items.IRON_SWORD)),
            List.of(out(Items.IRON_NUGGET, 1)),
            Set.of()
        );
        Set<CanonicalRecipeTag> salvageTags = DualTagClassifier.tagSet(DualTagClassifier.classify(salvage, false, false));
        assertTrue(salvageTags.contains(CanonicalRecipeTag.recycling));

        RawRecipeRecord oreSmelt = recipe(
            smelting,
            "native",
            "smelt_raw_iron",
            List.of(slot(Items.RAW_IRON)),
            List.of(out(Items.IRON_INGOT, 1)),
            Set.of()
        );
        Set<CanonicalRecipeTag> oreTags = DualTagClassifier.tagSet(DualTagClassifier.classify(oreSmelt, false, false));
        assertFalse(oreTags.contains(CanonicalRecipeTag.recycling));
        assertTrue(oreTags.contains(CanonicalRecipeTag.normalProduction));
    }

    @Test
    void normalizerDetectsGlobalMassSinkGroups() {
        List<RawRecipeRecord> records = new ArrayList<>();
        int count = 0;
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR || item == Items.BONE_MEAL) {
                continue;
            }
            records.add(
                recipe(
                    composting,
                    "native",
                    "compost_" + count,
                    List.of(slot(item)),
                    List.of(out(Items.BONE_MEAL, 1)),
                    Set.of()
                )
            );
            count++;
            if (count >= 66) {
                break;
            }
        }
        var result = JeiRecipeNormalizer.normalize(records, List.of(), List.of());
        assertFalse(result.normalizedRecords().isEmpty());
        for (RawRecipeRecord norm : result.normalizedRecords()) {
            assertTrue(norm.canonicalTags().contains(CanonicalRecipeTag.recycling));
        }
    }

    @Test
    void normalizerSeparatesColonyMirrorFromUniqueColonyRecipe() {
        RawRecipeRecord nativeStick = recipe(
            crafting,
            "native",
            "native_stick",
            List.of(slot(Items.OAK_PLANKS)),
            List.of(out(Items.STICK, 4)),
            Set.of()
        );
        RawRecipeRecord colonyStickMirror = recipe(
            colonyCrafter,
            "jei_fallback",
            "colony_stick",
            List.of(slot(Items.OAK_PLANKS)),
            List.of(out(Items.STICK, 4)),
            Set.of(RecipeSystemTags.jeiFallback)
        );
        RawRecipeRecord colonyUnique = recipe(
            colonyCrafter,
            "jei_fallback",
            "colony_unique",
            List.of(slot(Items.WHEAT)),
            List.of(out(Items.COOKIE, 2)),
            Set.of(RecipeSystemTags.jeiFallback)
        );

        var result = JeiRecipeNormalizer.normalize(
            List.of(nativeStick, colonyStickMirror, colonyUnique),
            List.of(),
            List.of()
        );
        RawRecipeRecord normMirror = result.normalizedRecords().get(1);
        RawRecipeRecord normUnique = result.normalizedRecords().get(2);

        assertTrue(normMirror.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate));
        assertFalse(normUnique.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate));
        assertTrue(normUnique.canonicalTags().contains(CanonicalRecipeTag.variantSwap));
    }

    @Test
    void flagsDebugRecipesAsJunkOrDuplicateWithoutBlockingSpawnEggs() {
        RawRecipeRecord debugById = recipe(
            crafting,
            "native",
            "miner/debug_wand",
            List.of(slot(Items.COBBLESTONE)),
            List.of(out(Items.STONE, 1)),
            Set.of()
        );
        assertTrue(
            DualTagClassifier.tagSet(DualTagClassifier.classify(debugById, false, false))
                    .contains(CanonicalRecipeTag.junkOrDuplicate)
        );

        RawRecipeRecord spawnEggInput = recipe(
            crafting,
            "native",
            "dragon_egg_conversion",
            List.of(slot(Items.PIG_SPAWN_EGG)),
            List.of(out(Items.PORKCHOP, 1)),
            Set.of()
        );
        assertFalse(
            DualTagClassifier.tagSet(DualTagClassifier.classify(spawnEggInput, false, false))
                    .contains(CanonicalRecipeTag.junkOrDuplicate)
        );

        RawRecipeRecord debugStickInput = recipe(
            crafting,
            "native",
            "use_debug_stick",
            List.of(slot(Items.DEBUG_STICK)),
            List.of(out(Items.STICK, 1)),
            Set.of()
        );
        assertTrue(
            DualTagClassifier.tagSet(DualTagClassifier.classify(debugStickInput, false, false))
                    .contains(CanonicalRecipeTag.junkOrDuplicate)
        );
    }

    @Test
    void machineCapabilityGroupsFiltersDebugMachinesWhenRealMachineExists() {
        var furnace = MachineEntry
                .fromItemStack(new ItemStack(Items.FURNACE));
        var debugStick = MachineEntry
                .fromItemStack(new ItemStack(Items.DEBUG_STICK));

        var ordered = MachineCapabilityGroups.orderMachines(smelting, List.of(debugStick, furnace));
        assertTrue(ordered.contains(furnace));
        assertFalse(ordered.contains(debugStick));

        var onlyDebug = MachineCapabilityGroups.orderMachines(smelting, List.of(debugStick));
        assertTrue(onlyDebug.contains(debugStick));
    }

    private static RawIngredientSlot slot(Item item) {
        return new RawIngredientSlot(
            Optional.empty(),
            List.of(ComponentStackKey.ofItem(item)),
            1L,
            SlotMatchMode.identity,
            0,
            1
        );
    }

    private static RawOutputSlot out(Item item, long amount) {
        return new RawOutputSlot(ComponentStackKey.ofItem(item), amount);
    }

    private static RawRecipeRecord recipe(
        Namespace systemId,
        String sourceKind,
        String id,
        List<RawIngredientSlot> inputs,
        List<RawOutputSlot> outputs,
        Set<Namespace> systemTags
    ) {
        return new RawRecipeRecord(
            systemId,
            sourceKind,
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", id)),
            List.of(),
            inputs,
            outputs,
            Map.of(),
            1L,
            systemTags,
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );
    }
}
