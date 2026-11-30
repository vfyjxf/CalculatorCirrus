package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;

public final class MekanismTypes {

    public static final ContentType<Chemical> chemical = ChemicalContentType.instance;
    public static final StackType<Chemical, ChemicalStack> chemicalStack = ChemicalStackType.instance;
    public static final TagType<Chemical> chemicalTag = TagType.fromRegistry(
        Namespace.of("mekanism", "tag/chemical"),
        chemical,
        MekanismAPI.CHEMICAL_REGISTRY_NAME
    );

    private MekanismTypes() {
        throw new AssertionError("This class should not be instantiated!");
    }
}
