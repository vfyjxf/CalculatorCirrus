package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.content.type.BasicStackType;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.util.ChemicalUtil;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidType;
import org.jspecify.annotations.Nullable;

public final class ChemicalStackType extends BasicStackType<Chemical, ChemicalStack> {

    public static final ChemicalStackType instance = new ChemicalStackType();

    private ChemicalStackType() {
        super(
            Namespace.of("mekanism", "chemical_stack"),
            ChemicalContentType.instance,
            Long.MAX_VALUE,
            ChemicalStack.OPTIONAL_CODEC
        );
    }

    @Override
    public boolean isEmpty(ChemicalStack stack) {
        return stack.isEmpty();
    }

    @Override
    public Chemical getContent(ChemicalStack stack) {
        return stack.getChemical();
    }

    @Override
    public long quantity() {
        return FluidType.BUCKET_VOLUME;
    }

    @Override
    public long getAmount(ChemicalStack stack) {
        return stack.getAmount();
    }

    @Override
    public long getMaxStackSize(ChemicalStack stack) {
        return Long.MAX_VALUE;
    }

    @Override
    public DataComponentMap getComponents(ChemicalStack stack) {
        return DataComponentMap.EMPTY;
    }

    @Override
    public DataComponentPatch getComponentsPatch(ChemicalStack stack) {
        return DataComponentPatch.EMPTY;
    }

    @Override
    public boolean hasComponent(ChemicalStack stack, DataComponentType<?> componentType) {
        return false;
    }

    @Override
    public <C> @Nullable C getComponent(ChemicalStack stack, DataComponentType<? extends C> componentType) {
        return null;
    }

    @Override
    public boolean matchesIdentity(
        ChemicalStack stack1,
        ChemicalStack stack2,
        VariantType<Chemical, ChemicalStack> variantType
    ) {
        if (stack1.getChemical() != stack2.getChemical()) {
            return false;
        }
        if (stack1.isEmpty()) {
            return stack2.isEmpty();
        }
        return variantType.matchesVariantIdentity(stack1, stack2);
    }

    @Override
    public ChemicalStack copy(ChemicalStack stack) {
        return stack.copy();
    }

    @Override
    public ChemicalStack copyWithAmount(ChemicalStack stack, long amount) {
        if (amount <= 0L || stack.isEmpty()) {
            return ChemicalStack.EMPTY;
        }
        return stack.copyWithAmount(amount);
    }

    @Override
    public ChemicalStack normalize(ChemicalStack stack) {
        if (stack.isEmpty()) {
            return ChemicalStack.EMPTY;
        }
        return stack.copyWithAmount(FluidType.BUCKET_VOLUME);
    }

    @Override
    public ChemicalStack wildcard(ChemicalStack stack) {
        if (stack.isEmpty()) {
            return ChemicalStack.EMPTY;
        }
        return stack.copy();
    }

    @Override
    public ChemicalStack fromStack(ChemicalStack stack, long amount, DataComponentPatch componentPatch) {
        if (amount <= 0L || stack.isEmpty()) {
            return ChemicalStack.EMPTY;
        }
        return stack.copyWithAmount(amount);
    }

    @Override
    public ChemicalStack fromContent(Chemical content, long amount, DataComponentPatch componentPatch) {
        if (amount <= 0L || content == null || content == MekanismAPI.EMPTY_CHEMICAL) {
            return ChemicalStack.EMPTY;
        }
        return new ChemicalStack(MekanismAPI.CHEMICAL_REGISTRY.wrapAsHolder(content), amount);
    }

    @Override
    public ItemStack toItemStack(ContentStack<Chemical, ChemicalStack> stack) {
        return ChemicalUtil.getFilledVariant(MekanismBlocks.CREATIVE_CHEMICAL_TANK.getItemHolder(), stack.value().getChemicalHolder());
    }

    @Override
    public long mergeDiff(ChemicalStack stack1, ChemicalStack stack2, MatchStrategy strategy) {
        if (stack1 == stack2) {
            return 0L;
        }
        if (!matchesIdentity(stack1, stack2)) {
            return 0L;
        }
        return stack1.getAmount() - stack2.getAmount();
    }

    @Override
    public boolean matches(
        ChemicalStack stack1,
        ChemicalStack stack2,
        VariantType<Chemical, ChemicalStack> variantType,
        MatchStrategy strategy
    ) {
        if (stack1 == stack2) {
            return true;
        }
        if (strategy.withIdentity() && !matchesIdentity(stack1, stack2, variantType)) {
            return false;
        }
        return !strategy.withAmount() || stack1.getAmount() == stack2.getAmount();
    }

    @Override
    public String toString() {
        return "mekanism_chemical_stack";
    }
}
