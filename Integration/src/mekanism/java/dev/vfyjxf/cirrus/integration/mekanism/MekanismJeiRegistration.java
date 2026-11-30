package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.register.JeiTypeBridgeRegister;
import mekanism.client.recipe_viewer.jei.MekanismJEI;

final class MekanismJeiRegistration {

    private MekanismJeiRegistration() {}

    static void registerJeiTypeBridge(JeiTypeBridgeRegister register) {
        register.registerStackTypeBridge(MekanismTypes.chemicalStack.typeId(), MekanismJEI.TYPE_CHEMICAL);
    }
}
