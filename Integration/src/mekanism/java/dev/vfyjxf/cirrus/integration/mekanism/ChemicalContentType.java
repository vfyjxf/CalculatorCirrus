package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.content.type.BasicContentType;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

public final class ChemicalContentType extends BasicContentType<Chemical> {

    public static final ChemicalContentType instance = new ChemicalContentType();

    private ChemicalContentType() {
        super(Namespace.of("mekanism", "chemical"), MekanismAPI.CHEMICAL_REGISTRY.byNameCodec());
    }

    @Override
    public ResourceLocation getLocation(Chemical chemical) {
        return MekanismAPI.CHEMICAL_REGISTRY.getResourceKey(chemical)
                .map(ResourceKey::location)
                .orElseThrow(() -> new IllegalArgumentException("Unknown chemical: " + chemical));
    }

    @Override
    public ResourceKey<Registry<Chemical>> getRegistryKey() {
        return MekanismAPI.CHEMICAL_REGISTRY_NAME;
    }

    @Override
    public Holder<Chemical> getHolder(Chemical value) {
        return MekanismAPI.CHEMICAL_REGISTRY.wrapAsHolder(value);
    }

    @Override
    public boolean isEmpty(Chemical chemical) {
        return chemical == null || chemical == MekanismAPI.EMPTY_CHEMICAL;
    }

    @Override
    public boolean matches(Chemical chemical1, Chemical chemical2) {
        return chemical1 == chemical2;
    }

    @Override
    public int hash(Chemical chemical) {
        return System.identityHashCode(chemical);
    }

    @Override
    public ItemStack toItemStack(Chemical chemical) {
        return ItemStack.EMPTY;
    }

    @Override
    public String toString() {
        return "mekanism_chemical";
    }
}
