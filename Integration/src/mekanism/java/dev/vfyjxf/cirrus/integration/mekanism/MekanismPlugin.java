package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.plugin.CirrusPlugin;
import dev.vfyjxf.cirrus.api.register.ContentTypeRegister;
import dev.vfyjxf.cirrus.api.register.JeiTypeBridgeRegister;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.ModPlugin;
import dev.vfyjxf.cloudlib.api.plugin.PluginDependency;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.neoforged.fml.ModList;

import java.util.Set;

/**
 * Optional Mekanism integration plugin for CalculatorCirrus.
 * Guards all Mekanism/JEI class loading behind {@link ModList#isLoaded(String)} so
 * CalculatorCirrus runs cleanly when Mekanism or JEI is absent.
 */
@PluginMarker
public final class MekanismPlugin implements CirrusPlugin, ModPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/mekanism");
    private static final String mekanismModId = "mekanism";
    private static final String jeiModId = "jei";

    @Override
    public Namespace pluginId() {
        return id;
    }

    @Override
    public Set<PluginDependency> dependencies() {
        return Set.of(afterBuiltin);
    }

    @Override
    public void registerContentType(ContentTypeRegister register) {
        if (!ModList.get().isLoaded(mekanismModId)) {
            return;
        }
        MekanismContentRegistration.registerContentType(register);
    }

    @Override
    public void registerJeiTypeBridge(JeiTypeBridgeRegister register) {
        if (!ModList.get().isLoaded(mekanismModId) || !ModList.get().isLoaded(jeiModId)) {
            return;
        }
        MekanismJeiRegistration.registerJeiTypeBridge(register);
    }
}
