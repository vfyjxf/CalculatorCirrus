package dev.vfyjxf.cirrus.content.type.variant;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static net.minecraft.core.component.DataComponents.OMINOUS_BOTTLE_AMPLIFIER;

public class OminousBottleVariantType extends BasicVariantType<Item, ItemStack> {

    public static final OminousBottleVariantType instance = new OminousBottleVariantType();

    private OminousBottleVariantType() {
        super(Namespace.ofMc("ominous_bottle"), CirrusTypes.Contents.itemStack);
    }

    @Override
    public ItemStack copyWithIdentity(ItemStack stack) {
        if (stack.getItem() != Items.OMINOUS_BOTTLE) return ItemStack.EMPTY;
        ItemStack ret = new ItemStack(Items.OMINOUS_BOTTLE, stack.getCount());
        ret.set(OMINOUS_BOTTLE_AMPLIFIER, stack.getOrDefault(OMINOUS_BOTTLE_AMPLIFIER, 0));
        return ret;
    }

    @Override
    public boolean matchesVariantIdentity(ItemStack stack1, ItemStack stack2) {
        return stack1.getOrDefault(OMINOUS_BOTTLE_AMPLIFIER, 0)
                .equals(stack2.getOrDefault(OMINOUS_BOTTLE_AMPLIFIER, 0));
    }

    @Override
    public int hashIdentity(ItemStack stack) {
        return Integer.hashCode(stack.getOrDefault(OMINOUS_BOTTLE_AMPLIFIER, 0));
    }

    @Override
    public boolean hasNonIdentityComponents(ItemStack stack) {
        return hasPatchOtherThan(stack, OMINOUS_BOTTLE_AMPLIFIER);
    }
}
