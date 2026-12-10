package dev.vfyjxf.cirrus.content.type.variant;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

public class PaintingVariantType extends BasicVariantType<Item, ItemStack> {

    public static final PaintingVariantType instance = new PaintingVariantType();

    private PaintingVariantType() {
        super(Namespace.ofMc("painting"), CirrusTypes.Contents.itemStack);
    }

    @Override
    public ItemStack copyWithIdentity(ItemStack stack) {
        if (stack.getItem() != Items.PAINTING) return ItemStack.EMPTY;
        ItemStack ret = new ItemStack(Items.PAINTING, stack.getCount());
        CustomData entityData = stack.get(DataComponents.ENTITY_DATA);
        if (entityData != null) {
            CompoundTag source = entityData.copyTag();
            Tag variant = source.get("variant");
            if (variant != null) {
                CompoundTag identityTag = new CompoundTag();
                Tag id = source.get("id");
                if (id != null) {
                    identityTag.put("id", id.copy());
                }
                identityTag.put("variant", variant.copy());
                ret.set(DataComponents.ENTITY_DATA, CustomData.of(identityTag));
            }
        }
        return ret;
    }

    @Override
    public boolean matchesVariantIdentity(ItemStack stack1, ItemStack stack2) {
        return Objects.equals(variantTag(stack1), variantTag(stack2));
    }

    @Override
    public int hashIdentity(ItemStack stack) {
        return Objects.hashCode(variantTag(stack));
    }

    @SuppressWarnings("deprecation")
    private static @Nullable Tag variantTag(ItemStack stack) {
        CustomData properties = stack.get(DataComponents.ENTITY_DATA);
        if (properties == null) return null;
        return properties.getUnsafe().get("variant");
    }
}
