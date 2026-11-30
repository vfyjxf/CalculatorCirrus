package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.register.ContentTypeRegister;

final class MekanismContentRegistration {

    private MekanismContentRegistration() {}

    static void registerContentType(ContentTypeRegister register) {
        register.registerContentType(MekanismTypes.chemical);
        register.registerTagType(MekanismTypes.chemical, MekanismTypes.chemicalTag);
        register.registerStackType(MekanismTypes.chemical, MekanismTypes.chemicalStack);
    }
}
