package dev.vfyjxf.cirrus.integration.powah;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Powah integration plugin.
 */
@PluginMarker
public final class PowahPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/powah");
    private static final String modId = "powah";

    public PowahPlugin() {
        super(
            IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
                PowahRegistrar::new
            )
        );
    }
}
