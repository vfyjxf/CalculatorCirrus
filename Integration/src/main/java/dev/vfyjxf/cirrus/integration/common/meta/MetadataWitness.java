package dev.vfyjxf.cirrus.integration.common.meta;

/**
 * Typeclass-style external metadata witness for any integration unit {@code T}.
 * Allows attaching and checking {@link IntegrationMetadata} without annotations or forced inheritance.
 *
 * @param <T> the target plugin, feature, or component type
 */
@FunctionalInterface
public interface MetadataWitness<T> {

    IntegrationMetadata metadataOf(T target);

    static <T extends HasIntegrationMetadata> MetadataWitness<T> ofSelf() {
        return HasIntegrationMetadata::integrationMetadata;
    }
}
