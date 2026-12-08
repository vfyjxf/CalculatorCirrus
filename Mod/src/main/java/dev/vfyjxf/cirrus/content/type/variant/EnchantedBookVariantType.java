package dev.vfyjxf.cirrus.content.type.variant;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;

public class EnchantedBookVariantType extends BasicVariantType<Item, ItemStack> {

    public static final EnchantedBookVariantType instance = new EnchantedBookVariantType();

    private EnchantedBookVariantType() {
        super(Namespace.ofMc("enchanted_book"), CirrusTypes.Contents.itemStack);
    }

    @Override
    public ItemStack copyWithIdentity(ItemStack stack) {
        if (!stack.is(Items.ENCHANTED_BOOK)) return ItemStack.EMPTY;

        int count = stack.getCount();
        var enchantments = stack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
        var ret = new ItemStack(Items.ENCHANTED_BOOK, count);
        ret.set(DataComponents.STORED_ENCHANTMENTS, enchantments);
        return ret;
    }

    @Override
    public boolean matchesVariantIdentity(ItemStack stack1, ItemStack stack2) {
        var enchantments = EnchantmentHelper.getEnchantmentsForCrafting(stack1);
        var enchantments2 = EnchantmentHelper.getEnchantmentsForCrafting(stack2);
        return enchantments.equals(enchantments2);
    }

    @Override
    public int hashIdentity(ItemStack stack) {
        return EnchantmentHelper.getEnchantmentsForCrafting(stack).hashCode();
    }

    @Override
    public boolean hasNonIdentityComponents(ItemStack stack) {
        return hasPatchOtherThan(stack, DataComponents.STORED_ENCHANTMENTS);
    }

}
