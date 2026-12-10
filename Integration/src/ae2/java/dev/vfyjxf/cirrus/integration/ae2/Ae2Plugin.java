package dev.vfyjxf.cirrus.integration.ae2;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Applied Energistics 2, ExtendedAE, and AdvancedAE integration plugin.
 */
@PluginMarker
public final class Ae2Plugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/ae2");
    public static final Namespace extendedAeId = CirrusNamespaces.ofMod("integration/extendedae");
    public static final Namespace advancedAeId = CirrusNamespaces.ofMod("integration/advanced_ae");

    private static final String ae2ModId = "ae2";
    private static final String extendedAeModId = "extendedae";
    private static final String advancedAeModId = "advanced_ae";

    public Ae2Plugin() {
        super(
            IntegrationMetadata.builder(id)
                    .whenModLoaded(ae2ModId)
                    .optionalMod(extendedAeModId)
                    .optionalMod(advancedAeModId)
                    .build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(ae2ModId).build(),
                Ae2CoreRegistrar::new
            ),
            IntegrationFeature.of(
                IntegrationMetadata.builder(extendedAeId)
                        .whenModLoaded(ae2ModId)
                        .whenModLoaded(extendedAeModId)
                        .build(),
                ExtendedAeRegistrar::new
            ),
            IntegrationFeature.of(
                IntegrationMetadata.builder(advancedAeId)
                        .whenModLoaded(ae2ModId)
                        .whenModLoaded(advancedAeModId)
                        .build(),
                AdvancedAeRegistrar::new
            )
        );
    }
}
