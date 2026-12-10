package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.integration.common.meta.HasIntegrationMetadata;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationGuard;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Binds non-annotation {@link IntegrationMetadata} to a lazily constructed {@link IntegrationRegistrar}.
 * The registrar supplier is never invoked unless {@link IntegrationGuard} confirms the metadata is active,
 * guaranteeing classloading isolation for optional mod dependencies without reflection.
 */
public final class IntegrationFeature implements HasIntegrationMetadata {

    private final IntegrationMetadata metadata;
    private final Supplier<? extends IntegrationRegistrar> registrarFactory;
    private volatile boolean resolved;
    private volatile @Nullable IntegrationRegistrar cachedRegistrar;

    private IntegrationFeature(
        IntegrationMetadata metadata,
        Supplier<? extends IntegrationRegistrar> registrarFactory
    ) {
        this.metadata = Checks.checkNotNull(metadata, "metadata");
        this.registrarFactory = Checks.checkNotNull(registrarFactory, "registrarFactory");
    }

    public static IntegrationFeature of(
        IntegrationMetadata metadata,
        Supplier<? extends IntegrationRegistrar> registrarFactory
    ) {
        return new IntegrationFeature(metadata, registrarFactory);
    }

    @Override
    public IntegrationMetadata integrationMetadata() {
        return metadata;
    }

    public Optional<IntegrationRegistrar> resolve(IntegrationGuard guard) {
        if (!resolved) {
            synchronized (this) {
                if (!resolved) {
                    if (guard.isActive(metadata)) {
                        cachedRegistrar = Checks.checkNotNull(
                            registrarFactory.get(),
                            "registrar for feature " + metadata.id()
                        );
                    }
                    resolved = true;
                }
            }
        }
        return Optional.ofNullable(cachedRegistrar);
    }
}
