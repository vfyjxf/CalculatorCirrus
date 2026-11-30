package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin;
import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.ModPlugin;
import dev.vfyjxf.cloudlib.api.plugin.PluginDependency;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.neoforged.fml.ModList;

import java.util.Set;

/**
 * Client-side optional Mekanism integration plugin for CalculatorCirrus.
 */
@PluginMarker
public final class MekanismClientPlugin implements ClientCirrusPlugin, ModPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("client/integration/mekanism");
    private static final String mekanismModId = "mekanism";

    @Override
    public Namespace pluginId() {
        return id;
    }

    @Override
    public Set<PluginDependency> dependencies() {
        return Set.of(afterBuiltin);
    }

    @Override
    public void registerContentRenderer(ContentRendererRegister register) {
        if (!ModList.get().isLoaded(mekanismModId)) {
            return;
        }
        MekanismClientRegistration.registerContentRenderer(register);
    }
}
