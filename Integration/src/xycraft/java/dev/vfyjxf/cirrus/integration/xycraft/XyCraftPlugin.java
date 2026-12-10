package dev.vfyjxf.cirrus.integration.xycraft;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * XyCraft Machines integration plugin.
 */
@PluginMarker
public final class XyCraftPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/xycraft");
    private static final String modId = "xycraft_machines";

    public XyCraftPlugin() {
        super(
            IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
                XyCraftRegistrar::new
            )
        );
    }
}
