package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;
import dev.vfyjxf.cirrus.integration.common.ClientIntegrationRegistrar;

/**
 * Isolated client-side Mekanism registrar.
 */
final class MekanismClientRegistrar implements ClientIntegrationRegistrar {

    @Override
    public void registerContentRenderer(ContentRendererRegister register) {
        register.registerRenderer(MekanismTypes.chemicalStack, ChemicalStackRenderer.instance);
    }
}
