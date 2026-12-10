package dev.vfyjxf.cirrus.integration.farmersdelight;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Farmer's Delight integration plugin.
 */
@PluginMarker
public final class FarmersDelightPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/farmersdelight");
    private static final String modId = "farmersdelight";

    public FarmersDelightPlugin() {
        super(
            IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
                FarmersDelightRegistrar::new
            )
        );
    }
}
