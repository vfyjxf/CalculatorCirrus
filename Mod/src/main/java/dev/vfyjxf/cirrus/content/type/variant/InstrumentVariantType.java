package dev.vfyjxf.cirrus.content.type.variant;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Objects;

public class InstrumentVariantType extends BasicVariantType<Item, ItemStack> {

    public static final InstrumentVariantType instance = new InstrumentVariantType();

    private InstrumentVariantType() {
        super(Namespace.ofMc("instrument"), CirrusTypes.Contents.itemStack);
    }

    @Override
    public ItemStack copyWithIdentity(ItemStack stack) {
        if (stack.getItem() == Items.AIR) return ItemStack.EMPTY;
        ItemStack ret = new ItemStack(stack.getItem(), stack.getCount());
        var instrument = stack.get(DataComponents.INSTRUMENT);
        if (instrument != null) {
            ret.set(DataComponents.INSTRUMENT, instrument);
        }
        return ret;
    }

    @Override
    public boolean matchesVariantIdentity(ItemStack stack1, ItemStack stack2) {
        return Objects.equals(stack1.get(DataComponents.INSTRUMENT), stack2.get(DataComponents.INSTRUMENT));
    }

    @Override
    public int hashIdentity(ItemStack stack) {
        return Objects.hashCode(stack.get(DataComponents.INSTRUMENT));
    }

    @Override
    public boolean hasNonIdentityComponents(ItemStack stack) {
        return hasPatchOtherThan(stack, DataComponents.INSTRUMENT);
    }
}
