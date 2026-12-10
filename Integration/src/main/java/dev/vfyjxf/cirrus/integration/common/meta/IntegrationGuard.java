package dev.vfyjxf.cirrus.integration.common.meta;

import dev.vfyjxf.cloudlib.util.Checks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Evaluates {@link IntegrationMetadata} via typeclass witnesses and guards execution behind mod/environment checks.
 */
public final class IntegrationGuard {

    private static final Logger logger = LoggerFactory.getLogger(IntegrationGuard.class);

    private final ModEnvironment environment;

    private IntegrationGuard(ModEnvironment environment) {
        this.environment = Checks.checkNotNull(environment, "environment");
    }

    public static IntegrationGuard neoforge() {
        return new IntegrationGuard(ModEnvironment.neoforge());
    }

    public static IntegrationGuard of(ModEnvironment environment) {
        return new IntegrationGuard(environment);
    }

    public IntegrationMetadata.EvaluationResult evaluate(IntegrationMetadata metadata) {
        Checks.checkNotNull(metadata, "metadata");
        return metadata.evaluate(environment);
    }

    public <T> IntegrationMetadata.EvaluationResult evaluate(T target, MetadataWitness<T> witness) {
        Checks.checkNotNull(target, "target");
        Checks.checkNotNull(witness, "witness");
        return evaluate(witness.metadataOf(target));
    }

    public boolean isActive(IntegrationMetadata metadata) {
        IntegrationMetadata.EvaluationResult result = evaluate(metadata);
        if (result.isFatal()) {
            throw new IllegalStateException(
                "Fatal error checking integration " + result.id() + ": " + String.join("; ", result.reasons())
            );
        }
        if (!result.isActive()) {
            logger.debug("Skipping integration {}: {}", result.id(), String.join("; ", result.reasons()));
            return false;
        }
        return true;
    }

    public <T> boolean isActive(T target, MetadataWitness<T> witness) {
        return isActive(witness.metadataOf(target));
    }

    public void whenActive(IntegrationMetadata metadata, Runnable action) {
        Checks.checkNotNull(action, "action");
        if (isActive(metadata)) {
            action.run();
        }
    }

    public <T> void whenActive(T target, MetadataWitness<T> witness, Runnable action) {
        whenActive(witness.metadataOf(target), action);
    }

    public <R> Optional<R> supplyWhenActive(IntegrationMetadata metadata, Supplier<R> supplier) {
        Checks.checkNotNull(supplier, "supplier");
        if (!isActive(metadata)) {
            return Optional.empty();
        }
        return Optional.ofNullable(supplier.get());
    }
}
