package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.integration.common.meta.LoadCondition;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Apotheosis and Apothic Enchanting integration plugin.
 */
@PluginMarker
public final class ApotheosisPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/apotheosis");
    public static final Namespace enchantingId = CirrusNamespaces.ofMod("integration/apothic_enchanting");

    private static final String apotheosisModId = "apotheosis";
    private static final String apothicEnchantingModId = "apothic_enchanting";

    public ApotheosisPlugin() {
        super(
            IntegrationMetadata.builder(id)
                    .optionalMod(apotheosisModId)
                    .optionalMod(apothicEnchantingModId)
                    .condition(LoadCondition.anyMod(apotheosisModId, apothicEnchantingModId))
                    .build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(apotheosisModId).build(),
                ApotheosisRegistrar::new
            ),
            IntegrationFeature.of(
                IntegrationMetadata.builder(enchantingId).whenModLoaded(apothicEnchantingModId).build(),
                ApothicEnchantingRegistrar::new
            )
        );
    }
}
