package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;

final class MekanismClientRegistration {

    private MekanismClientRegistration() {}

    static void registerContentRenderer(ContentRendererRegister register) {
        register.registerRenderer(MekanismTypes.chemicalStack, ChemicalStackRenderer.instance);
    }
}
