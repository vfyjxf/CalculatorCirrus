package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin;
import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;
import dev.vfyjxf.cirrus.api.register.ExecutionDriverRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRendererRegister;
import dev.vfyjxf.cirrus.api.register.StorageSourceRendererRegister;
import dev.vfyjxf.cirrus.integration.common.meta.HasIntegrationMetadata;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationGuard;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cloudlib.api.plugin.ModPlugin;
import dev.vfyjxf.cloudlib.api.plugin.PluginDependency;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Client-side counterpart to {@link IntegrationPlugin} for {@link ClientCirrusPlugin} modules.
 */
public abstract class IntegrationClientPlugin implements ClientCirrusPlugin, ModPlugin, HasIntegrationMetadata {

    private final IntegrationMetadata metadata;
    private final List<ClientIntegrationFeature> features;
    private final IntegrationGuard guard;

    protected IntegrationClientPlugin(IntegrationMetadata metadata, ClientIntegrationFeature... features) {
        this(metadata, List.of(features), IntegrationGuard.neoforge());
    }

    protected IntegrationClientPlugin(
        IntegrationMetadata metadata,
        List<ClientIntegrationFeature> features,
        IntegrationGuard guard
    ) {
        this.metadata = Checks.checkNotNull(metadata, "metadata");
        this.features = List.copyOf(Checks.checkNotNull(features, "features"));
        this.guard = Checks.checkNotNull(guard, "guard");
    }

    @Override
    public Namespace pluginId() {
        return metadata.id();
    }

    @Override
    public IntegrationMetadata integrationMetadata() {
        return metadata;
    }

    @Override
    public Set<PluginDependency> dependencies() {
        return Set.of(afterBuiltin);
    }

    private void dispatch(Consumer<ClientIntegrationRegistrar> action) {
        if (!guard.isActive(metadata)) {
            return;
        }
        for (ClientIntegrationFeature feature : features) {
            feature.resolve(guard).ifPresent(action);
        }
    }

    @Override
    public final void registerContentRenderer(ContentRendererRegister register) {
        dispatch(r -> r.registerContentRenderer(register));
    }

    @Override
    public final void registerHandlerEntryRenderer(MachineEntryRendererRegister register) {
        dispatch(r -> r.registerHandlerEntryRenderer(register));
    }

    @Override
    public final void registerStorageSourceRenderer(StorageSourceRendererRegister register) {
        dispatch(r -> r.registerStorageSourceRenderer(register));
    }

    @Override
    public final void registerExecutionDriver(ExecutionDriverRegister register) {
        dispatch(r -> r.registerExecutionDriver(register));
    }
}
