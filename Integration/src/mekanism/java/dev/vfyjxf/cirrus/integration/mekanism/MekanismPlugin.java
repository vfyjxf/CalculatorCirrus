package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Mekanism & Mekanism Generators integration plugin.
 * Keeps target mod references strictly inside {@link MekanismCoreRegistrar} and
 * {@link MekanismGeneratorsRegistrar}, activated via non-annotation {@link IntegrationMetadata}.
 */
@PluginMarker
public final class MekanismPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/mekanism");
    public static final Namespace generatorsId = CirrusNamespaces.ofMod("integration/mekanismgenerators");

    private static final String mekanismModId = "mekanism";
    private static final String mekanismGeneratorsModId = "mekanismgenerators";

    public MekanismPlugin() {
        super(
            IntegrationMetadata.builder(id)
                    .whenModLoaded(mekanismModId)
                    .optionalMod(mekanismGeneratorsModId)
                    .build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id)
                        .whenModLoaded(mekanismModId)
                        .build(),
                MekanismCoreRegistrar::new
            ),
            IntegrationFeature.of(
                IntegrationMetadata.builder(generatorsId)
                        .whenModLoaded(mekanismModId)
                        .whenModLoaded(mekanismGeneratorsModId)
                        .build(),
                MekanismGeneratorsRegistrar::new
            )
        );
    }
}
