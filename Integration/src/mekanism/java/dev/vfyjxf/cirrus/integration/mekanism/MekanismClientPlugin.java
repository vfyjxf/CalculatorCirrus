package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.integration.common.ClientIntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationClientPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Client-side Mekanism integration plugin registering chemical stack renderers.
 */
@PluginMarker
public final class MekanismClientPlugin extends IntegrationClientPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("client/integration/mekanism");

    public MekanismClientPlugin() {
        super(
            IntegrationMetadata.builder(id)
                    .whenModLoaded("mekanism")
                    .clientOnly()
                    .build(),
            ClientIntegrationFeature.of(
                IntegrationMetadata.builder(id)
                        .whenModLoaded("mekanism")
                        .clientOnly()
                        .build(),
                MekanismClientRegistrar::new
            )
        );
    }
}
