package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.integration.common.meta.HasIntegrationMetadata;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationGuard;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Client-side counterpart to {@link IntegrationFeature}, lazily constructing a
 * {@link ClientIntegrationRegistrar} only when its {@link IntegrationMetadata} is active.
 */
public final class ClientIntegrationFeature implements HasIntegrationMetadata {

    private final IntegrationMetadata metadata;
    private final Supplier<? extends ClientIntegrationRegistrar> registrarFactory;
    private volatile boolean resolved;
    private volatile @Nullable ClientIntegrationRegistrar cachedRegistrar;

    private ClientIntegrationFeature(
        IntegrationMetadata metadata,
        Supplier<? extends ClientIntegrationRegistrar> registrarFactory
    ) {
        this.metadata = Checks.checkNotNull(metadata, "metadata");
        this.registrarFactory = Checks.checkNotNull(registrarFactory, "registrarFactory");
    }

    public static ClientIntegrationFeature of(
        IntegrationMetadata metadata,
        Supplier<? extends ClientIntegrationRegistrar> registrarFactory
    ) {
        return new ClientIntegrationFeature(metadata, registrarFactory);
    }

    @Override
    public IntegrationMetadata integrationMetadata() {
        return metadata;
    }

    public Optional<ClientIntegrationRegistrar> resolve(IntegrationGuard guard) {
        if (!resolved) {
            synchronized (this) {
                if (!resolved) {
                    if (guard.isActive(metadata)) {
                        cachedRegistrar = Checks.checkNotNull(
                            registrarFactory.get(),
                            "client registrar for feature " + metadata.id()
                        );
                    }
                    resolved = true;
                }
            }
        }
        return Optional.ofNullable(cachedRegistrar);
    }
}
