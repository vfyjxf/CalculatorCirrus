package dev.vfyjxf.cirrus.integration.extendedcrafting;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Extended Crafting integration plugin.
 */
@PluginMarker
public final class ExtendedCraftingPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/extendedcrafting");
    private static final String modId = "extendedcrafting";

    public ExtendedCraftingPlugin() {
        super(
            IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
                ExtendedCraftingRegistrar::new
            )
        );
    }
}
