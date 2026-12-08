package dev.vfyjxf.cirrus.api.content;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.stock.Stock;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.content.ContentApiImpl;
import dev.vfyjxf.cirrus.content.ContentRegistryBuilder;
import dev.vfyjxf.cirrus.content.type.variant.BasicVariantType;
import dev.vfyjxf.cirrus.content.type.variant.EnchantedBookVariantType;
import dev.vfyjxf.cirrus.content.type.variant.FireworkRocketVariantType;
import dev.vfyjxf.cirrus.content.type.variant.OminousBottleVariantType;
import dev.vfyjxf.cirrus.content.type.variant.PaintingVariantType;
import dev.vfyjxf.cirrus.content.type.variant.PotionVariantType;
import dev.vfyjxf.cirrus.content.type.variant.SuspiciousStewVariantType;
import dev.vfyjxf.cirrus.internal.InternalPlugin;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class StackKeyAndVariantIdentityTest {

    @Test
    void potionVariantIdentityPreservedAndNonIdentityComponentsMerged(MinecraftServer server) {
        ItemStack healingRaw = potion(Items.POTION, Potions.HEALING);
        ItemStack regenRaw = potion(Items.POTION, Potions.REGENERATION);
        ItemStack namedHealingRaw = healingRaw.copy();
        namedHealingRaw.set(DataComponents.CUSTOM_NAME, Component.literal("My Heal"));
        ItemStack splashHealingRaw = potion(Items.SPLASH_POTION, Potions.HEALING);
        ItemStack arrowHealingRaw = potion(Items.TIPPED_ARROW, Potions.HEALING);

        ContentStack<Item, ItemStack> csHealing = ContentStack.fromStack(healingRaw);
        ContentStack<Item, ItemStack> csRegen = ContentStack.fromStack(regenRaw);
        ContentStack<Item, ItemStack> csNamedHealing = ContentStack.fromStack(namedHealingRaw);
        ContentStack<Item, ItemStack> csSplashHealing = ContentStack.fromStack(splashHealingRaw);
        ContentStack<Item, ItemStack> csArrowHealing = ContentStack.fromStack(arrowHealingRaw);

        assertSame(PotionVariantType.instance, csHealing.variantType());
        assertSame(PotionVariantType.instance, csSplashHealing.variantType());
        assertSame(PotionVariantType.instance, csArrowHealing.variantType());

        StackKey kHealing = csHealing.key();
        StackKey kRegen = csRegen.key();
        StackKey kNamedHealing = csNamedHealing.key();
        StackKey kSplashHealing = csSplashHealing.key();

        assertTrue(kHealing.hasVariantIdentity());
        assertFalse(kHealing.hasExtraComponents());
        assertTrue(kHealing.isIdentityOnly());
        assertSame(kHealing, kHealing.toIdentity());

        assertNotEquals(kHealing, kRegen);
        assertFalse(kHealing.sameIdentity(kRegen));
        assertTrue(kHealing.sameKind(kRegen));

        assertTrue(kNamedHealing.hasVariantIdentity());
        assertTrue(kNamedHealing.hasExtraComponents());
        assertFalse(kNamedHealing.isIdentityOnly());
        assertNotEquals(kHealing, kNamedHealing);
        assertTrue(kNamedHealing.sameIdentity(kHealing));
        assertFalse(kNamedHealing.sameIdentity(kRegen));
        assertEquals(kHealing, kNamedHealing.toIdentity());
        assertEquals(kHealing, csNamedHealing.identityKey());

        assertTrue(kNamedHealing.matches(kHealing, MatchStrategy.identity));
        assertFalse(kNamedHealing.matches(kHealing, MatchStrategy.identityAndComponent));
        assertFalse(kHealing.matches(kRegen, MatchStrategy.identity));

        assertTrue(csNamedHealing.matches(csHealing, MatchStrategy.identity));
        assertFalse(csNamedHealing.matches(csHealing, MatchStrategy.identityAndComponent));
        assertFalse(csHealing.matches(csRegen, MatchStrategy.identity));

        // CirrusContentBridge preserves PotionVariantType identity under MatchStrategy.identity
        InputContent identityInput = InputContent.fromStack(csNamedHealing, RecipeContent.MAX_CHANCE, MatchStrategy.identity);
        CirrusContentBridge.InputMapping identityMapped = CirrusContentBridge.mapInput(identityInput, 0);
        assertNotNull(identityMapped.slot());
        assertEquals(SlotMatchMode.identity, identityMapped.slot().matchMode());
        assertEquals(List.of(kHealing), identityMapped.slot().candidates());

        // Exact component slot keeps CUSTOM_NAME
        InputContent exactInput = InputContent.fromStack(csNamedHealing, RecipeContent.MAX_CHANCE, MatchStrategy.identityAndComponent);
        CirrusContentBridge.InputMapping exactMapped = CirrusContentBridge.mapInput(exactInput, 0);
        assertNotNull(exactMapped.slot());
        assertEquals(SlotMatchMode.identityAndComponent, exactMapped.slot().matchMode());
        assertEquals(List.of(kNamedHealing), exactMapped.slot().candidates());

        // TypedStackList of pure potion variants stays SlotMatchMode.identity (no extra components)
        InputContent listInput = InputContent.fromTypedStackList(
            CirrusTypes.Contents.itemStack,
            List.of(healingRaw, splashHealingRaw),
            1
        );
        CirrusContentBridge.InputMapping listMapped = CirrusContentBridge.mapInput(listInput, 0);
        assertNotNull(listMapped.slot());
        assertEquals(SlotMatchMode.identity, listMapped.slot().matchMode());
        assertEquals(List.of(kHealing, kSplashHealing), listMapped.slot().candidates());
    }

    @Test
    void enchantedBookAndBuiltinVariantsDistinguishIdentity(MinecraftServer server) {
        var enchantRegistry = server.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        Holder<Enchantment> sharpness = enchantRegistry.getHolderOrThrow(Enchantments.SHARPNESS);
        Holder<Enchantment> unbreaking = enchantRegistry.getHolderOrThrow(Enchantments.UNBREAKING);

        ItemStack sharpBook = enchantedBook(sharpness, 5);
        ItemStack unbrBook = enchantedBook(unbreaking, 3);
        ItemStack namedSharpBook = sharpBook.copy();
        namedSharpBook.set(DataComponents.CUSTOM_NAME, Component.literal("Ancient Tome"));

        ContentStack<Item, ItemStack> csSharp = ContentStack.fromStack(sharpBook);
        ContentStack<Item, ItemStack> csUnbr = ContentStack.fromStack(unbrBook);
        ContentStack<Item, ItemStack> csNamedSharp = ContentStack.fromStack(namedSharpBook);

        assertSame(EnchantedBookVariantType.instance, csSharp.variantType());
        StackKey kSharp = csSharp.key();
        StackKey kUnbr = csUnbr.key();
        StackKey kNamedSharp = csNamedSharp.key();

        assertTrue(kSharp.hasVariantIdentity());
        assertFalse(kSharp.hasExtraComponents());
        assertNotEquals(kSharp, kUnbr);
        assertFalse(kSharp.sameIdentity(kUnbr));
        assertTrue(kNamedSharp.hasExtraComponents());
        assertEquals(kSharp, kNamedSharp.toIdentity());
        assertTrue(kNamedSharp.sameIdentity(kSharp));
        assertFalse(kNamedSharp.sameIdentity(kUnbr));

        // Firework rocket
        ItemStack rocket1 = new ItemStack(Items.FIREWORK_ROCKET);
        rocket1.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
        ItemStack rocket3 = new ItemStack(Items.FIREWORK_ROCKET);
        rocket3.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
        ContentStack<Item, ItemStack> csRocket1 = ContentStack.fromStack(rocket1);
        ContentStack<Item, ItemStack> csRocket3 = ContentStack.fromStack(rocket3);
        assertSame(FireworkRocketVariantType.instance, csRocket1.variantType());
        assertFalse(csRocket1.key().hasExtraComponents());
        assertFalse(csRocket1.key().sameIdentity(csRocket3.key()));

        // Ominous bottle
        ItemStack bottle0 = new ItemStack(Items.OMINOUS_BOTTLE);
        ItemStack bottle3 = new ItemStack(Items.OMINOUS_BOTTLE);
        bottle3.set(DataComponents.OMINOUS_BOTTLE_AMPLIFIER, 3);
        ContentStack<Item, ItemStack> csBottle0 = ContentStack.fromStack(bottle0);
        ContentStack<Item, ItemStack> csBottle3 = ContentStack.fromStack(bottle3);
        assertSame(OminousBottleVariantType.instance, csBottle0.variantType());
        assertFalse(csBottle0.key().hasExtraComponents());
        assertFalse(csBottle3.key().hasExtraComponents());
        assertFalse(csBottle0.key().sameIdentity(csBottle3.key()));

        // Painting (including plain reflexivity and extra NBT tag detection)
        ItemStack plainPainting = new ItemStack(Items.PAINTING);
        ItemStack kebabPainting = painting("minecraft:kebab", false);
        ItemStack kebabPaintingExtra = painting("minecraft:kebab", true);
        ItemStack aztecPainting = painting("minecraft:aztec", false);
        ContentStack<Item, ItemStack> csPlainPainting = ContentStack.fromStack(plainPainting);
        ContentStack<Item, ItemStack> csKebab = ContentStack.fromStack(kebabPainting);
        ContentStack<Item, ItemStack> csKebabExtra = ContentStack.fromStack(kebabPaintingExtra);
        ContentStack<Item, ItemStack> csAztec = ContentStack.fromStack(aztecPainting);
        assertSame(PaintingVariantType.instance, csPlainPainting.variantType());
        assertTrue(csPlainPainting.key().sameIdentity(csPlainPainting.key()));
        assertFalse(csKebab.key().hasExtraComponents());
        assertTrue(csKebabExtra.key().hasExtraComponents());
        assertEquals(csKebab.key(), csKebabExtra.key().toIdentity());
        assertFalse(csKebab.key().sameIdentity(csAztec.key()));

        // Suspicious stew
        ItemStack stewNight = new ItemStack(Items.SUSPICIOUS_STEW);
        stewNight.set(
            DataComponents.SUSPICIOUS_STEW_EFFECTS,
            new SuspiciousStewEffects(List.of(new SuspiciousStewEffects.Entry(MobEffects.NIGHT_VISION, 100)))
        );
        ItemStack stewJump = new ItemStack(Items.SUSPICIOUS_STEW);
        stewJump.set(
            DataComponents.SUSPICIOUS_STEW_EFFECTS,
            new SuspiciousStewEffects(List.of(new SuspiciousStewEffects.Entry(MobEffects.JUMP, 100)))
        );
        ContentStack<Item, ItemStack> csStewNight = ContentStack.fromStack(stewNight);
        ContentStack<Item, ItemStack> csStewJump = ContentStack.fromStack(stewJump);
        assertSame(SuspiciousStewVariantType.instance, csStewNight.variantType());
        assertFalse(csStewNight.key().hasExtraComponents());
        assertFalse(csStewNight.key().sameIdentity(csStewJump.key()));
    }

    @Test
    void ordinaryItemsMergeNonIdentityComponentsAndEnforceExactMatch(MinecraftServer server) {
        ItemStack plainSword = new ItemStack(Items.DIAMOND_SWORD);
        ItemStack damagedSword = new ItemStack(Items.DIAMOND_SWORD);
        damagedSword.set(DataComponents.DAMAGE, 25);
        ItemStack namedSword = new ItemStack(Items.DIAMOND_SWORD);
        namedSword.set(DataComponents.CUSTOM_NAME, Component.literal("Excalibur"));

        ContentStack<Item, ItemStack> csPlain = ContentStack.fromStack(plainSword);
        ContentStack<Item, ItemStack> csDamaged = ContentStack.fromStack(damagedSword);
        ContentStack<Item, ItemStack> csNamed = ContentStack.fromStack(namedSword);

        StackKey kPlain = csPlain.key();
        StackKey kDamaged = csDamaged.key();
        StackKey kNamed = csNamed.key();

        assertFalse(kPlain.hasVariantIdentity());
        assertFalse(kPlain.hasExtraComponents());
        assertTrue(kDamaged.hasExtraComponents());
        assertTrue(kNamed.hasExtraComponents());

        assertNotEquals(kPlain, kDamaged);
        assertNotEquals(kDamaged, kNamed);
        assertEquals(kPlain, kDamaged.toIdentity());
        assertEquals(kPlain, kNamed.toIdentity());
        assertTrue(kDamaged.sameIdentity(kPlain));
        assertTrue(kDamaged.sameIdentity(kNamed));

        // Stock tracks exact components distinctly
        Stock stock = Stock.empty();
        stock.add(csPlain.copyWithAmount(2));
        stock.add(csDamaged.copyWithAmount(1));
        stock.add(csNamed.copyWithAmount(3));
        assertEquals(2L, stock.countMatching(csPlain));
        assertEquals(1L, stock.countMatching(csDamaged));
        assertEquals(3L, stock.countMatching(csNamed));

        // PlanningInventoryView tracks both exact and merged identity counts
        PlanningInventoryView inv = PlanningInventoryView.builder()
                .add(kPlain, 2L)
                .add(kDamaged, 1L)
                .add(kNamed, 3L)
                .build();
        assertEquals(2L, inv.exactAmount(kPlain));
        assertEquals(1L, inv.exactAmount(kDamaged));
        assertEquals(6L, inv.identityAmount(kPlain));
        assertTrue(inv.hasExactOrIdentity(kPlain, 6L));
        assertFalse(inv.hasExactOrIdentity(kDamaged, 2L));

        // Bridge collapses identity-mode slot to bare sword, preserves exact-component slot
        CirrusContentBridge.InputMapping idMapped = CirrusContentBridge.mapInput(
            InputContent.fromStack(csDamaged, RecipeContent.MAX_CHANCE, MatchStrategy.identity),
            0
        );
        assertNotNull(idMapped.slot());
        assertEquals(SlotMatchMode.identity, idMapped.slot().matchMode());
        assertEquals(List.of(kPlain), idMapped.slot().candidates());

        CirrusContentBridge.InputMapping exactMapped = CirrusContentBridge.mapInput(
            InputContent.fromStack(csDamaged, RecipeContent.MAX_CHANCE, MatchStrategy.identityAndComponent),
            0
        );
        assertNotNull(exactMapped.slot());
        assertEquals(SlotMatchMode.identityAndComponent, exactMapped.slot().matchMode());
        assertEquals(List.of(kDamaged), exactMapped.slot().candidates());
    }

    @Test
    void thirdPartyVariantTypeWorksForItemAndFluid(MinecraftServer server) {
        ContentApiImpl previous = ContentApiImpl.instance();
        ContentRegistryBuilder builder = new ContentRegistryBuilder();
        InternalPlugin builtin = new InternalPlugin();
        builtin.registerContentType(builder);
        builtin.registerContentVariant(builder);

        CustomGeneItemVariantType geneVariant = new CustomGeneItemVariantType(CirrusTypes.Contents.itemStack);
        CustomFluidGradeVariantType fluidGradeVariant = new CustomFluidGradeVariantType(CirrusTypes.Contents.fluidStack);
        builder.registerVariantType(CirrusTypes.Contents.itemStack, geneVariant);
        builder.registerVariantForContent(Items.GLASS_BOTTLE, geneVariant);
        builder.registerVariantType(CirrusTypes.Contents.fluidStack, fluidGradeVariant);
        builder.registerVariantForContent(Fluids.WATER, fluidGradeVariant);

        ContentApiImpl.attach(new ContentApiImpl(builder));
        try {
            // 1. Third-party item VariantType
            ItemStack fireVial = geneVial("fire", null);
            ItemStack fireVialNamed = geneVial("fire", "Lab Vial #1");
            ItemStack iceVial = geneVial("ice", null);

            ContentStack<Item, ItemStack> csFire = ContentStack.fromStack(fireVial);
            ContentStack<Item, ItemStack> csFireNamed = ContentStack.fromStack(fireVialNamed);
            ContentStack<Item, ItemStack> csIce = ContentStack.fromStack(iceVial);

            assertSame(geneVariant, csFire.variantType());
            StackKey kFire = csFire.key();
            StackKey kFireNamed = csFireNamed.key();
            StackKey kIce = csIce.key();

            assertTrue(kFire.hasVariantIdentity());
            assertFalse(kFire.hasExtraComponents());
            assertTrue(kFireNamed.hasExtraComponents());
            assertNotEquals(kFire, kIce);
            assertFalse(kFire.sameIdentity(kIce));
            assertTrue(kFireNamed.sameIdentity(kFire));
            assertEquals(kFire, kFireNamed.toIdentity());

            // Bridge + InputSlot obey third-party VariantType under SlotMatchMode.identity
            CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(
                InputContent.fromStack(csFireNamed, RecipeContent.MAX_CHANCE, MatchStrategy.identity),
                0
            );
            assertNotNull(mapped.slot());
            assertEquals(SlotMatchMode.identity, mapped.slot().matchMode());
            assertEquals(List.of(kFire), mapped.slot().candidates());

            InputSlot slot = new InputSlot(0, 1L, Optional.empty(), mapped.slot().candidates(), SlotMatchMode.identity);
            assertTrue(slot.matchesResource(kFire));
            assertTrue(slot.matchesResource(kFireNamed));
            assertFalse(slot.matchesResource(kIce));

            // 2. Third-party fluid VariantType (verifying FluidStackType.matches respects VariantType)
            FluidStack pureWater = gradedWater("pure", null);
            FluidStack pureWaterLabeled = gradedWater("pure", "Batch A");
            FluidStack crudeWater = gradedWater("crude", null);

            ContentStack<Fluid, FluidStack> csPure = ContentStack.fromStack(pureWater);
            ContentStack<Fluid, FluidStack> csPureLabeled = ContentStack.fromStack(pureWaterLabeled);
            ContentStack<Fluid, FluidStack> csCrude = ContentStack.fromStack(crudeWater);

            assertSame(fluidGradeVariant, csPure.variantType());
            assertTrue(csPureLabeled.matches(csPure, MatchStrategy.identity));
            assertFalse(csPureLabeled.matches(csPure, MatchStrategy.identityAndComponent));
            assertFalse(csPure.matches(csCrude, MatchStrategy.identity));

            StackKey kPure = csPure.key();
            StackKey kPureLabeled = csPureLabeled.key();
            StackKey kCrude = csCrude.key();

            assertTrue(kPure.hasVariantIdentity());
            assertFalse(kPure.hasExtraComponents());
            assertTrue(kPureLabeled.hasExtraComponents());
            assertEquals(kPure, kPureLabeled.toIdentity());
            assertFalse(kPure.sameIdentity(kCrude));
        } finally {
            if (previous != null) {
                ContentApiImpl.attach(previous);
            }
        }
    }

    //region fixtures

    private static ItemStack potion(Item container, Holder<Potion> potion) {
        return PotionContents.createItemStack(container, potion);
    }

    private static ItemStack enchantedBook(Holder<Enchantment> enchantment, int level) {
        ItemStack stack = new ItemStack(Items.ENCHANTED_BOOK);
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        mutable.set(enchantment, level);
        stack.set(DataComponents.STORED_ENCHANTMENTS, mutable.toImmutable());
        return stack;
    }

    private static ItemStack painting(String variant, boolean withExtraTag) {
        ItemStack stack = new ItemStack(Items.PAINTING);
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:painting");
        tag.putString("variant", variant);
        if (withExtraTag) {
            tag.putInt("extra_marker", 42);
        }
        stack.set(DataComponents.ENTITY_DATA, CustomData.of(tag));
        return stack;
    }

    private static ItemStack geneVial(String gene, @Nullable String customName) {
        ItemStack stack = new ItemStack(Items.GLASS_BOTTLE);
        CompoundTag tag = new CompoundTag();
        tag.putString("gene", gene);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        if (customName != null) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(customName));
        }
        return stack;
    }

    private static FluidStack gradedWater(String grade, @Nullable String customName) {
        FluidStack stack = new FluidStack(Fluids.WATER, 1000);
        CompoundTag tag = new CompoundTag();
        tag.putString("grade", grade);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        if (customName != null) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(customName));
        }
        return stack;
    }

    private static final class CustomGeneItemVariantType extends BasicVariantType<Item, ItemStack> {
        CustomGeneItemVariantType(StackType<Item, ItemStack> stackType) {
            super(Namespace.of("thirdparty", "gene_vial"), stackType);
        }

        @Override
        public ItemStack copyWithIdentity(ItemStack stack) {
            ItemStack copy = new ItemStack(stack.getItem(), stack.getCount());
            String gene = geneOf(stack);
            if (gene != null) {
                CompoundTag tag = new CompoundTag();
                tag.putString("gene", gene);
                copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            }
            return copy;
        }

        @Override
        public boolean matchesVariantIdentity(ItemStack stack1, ItemStack stack2) {
            return Objects.equals(geneOf(stack1), geneOf(stack2));
        }

        @Override
        public int hashIdentity(ItemStack stack) {
            return Objects.hashCode(geneOf(stack));
        }

        @SuppressWarnings("deprecation")
        private static @Nullable String geneOf(ItemStack stack) {
            CustomData data = stack.get(DataComponents.CUSTOM_DATA);
            if (data == null || !data.getUnsafe().contains("gene")) {
                return null;
            }
            return data.getUnsafe().getString("gene");
        }
    }

    private static final class CustomFluidGradeVariantType implements VariantType<Fluid, FluidStack> {
        private final Namespace typeId = Namespace.of("thirdparty", "graded_fluid");
        private final StackType<Fluid, FluidStack> stackType;

        CustomFluidGradeVariantType(StackType<Fluid, FluidStack> stackType) {
            this.stackType = stackType;
        }

        @Override
        public Namespace typeId() {
            return typeId;
        }

        @Override
        public StackType<Fluid, FluidStack> stackType() {
            return stackType;
        }

        @Override
        public FluidStack copyWithIdentity(FluidStack stack) {
            FluidStack copy = new FluidStack(stack.getFluidHolder(), stack.getAmount());
            String grade = gradeOf(stack);
            if (grade != null) {
                CompoundTag tag = new CompoundTag();
                tag.putString("grade", grade);
                copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            }
            return copy;
        }

        @Override
        public boolean matchesVariantIdentity(FluidStack stack1, FluidStack stack2) {
            return Objects.equals(gradeOf(stack1), gradeOf(stack2));
        }

        @Override
        public int hashIdentity(FluidStack stack) {
            return Objects.hashCode(gradeOf(stack));
        }

        @SuppressWarnings("deprecation")
        private static @Nullable String gradeOf(FluidStack stack) {
            CustomData data = stack.get(DataComponents.CUSTOM_DATA);
            if (data == null || !data.getUnsafe().contains("grade")) {
                return null;
            }
            return data.getUnsafe().getString("grade");
        }
    }

    //endregion
}
