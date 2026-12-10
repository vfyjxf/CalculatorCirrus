package dev.vfyjxf.cirrus.integration.common.meta;

/**
 * Convenience trait for types that provide their own canonical {@link IntegrationMetadata} instance.
 */
public interface HasIntegrationMetadata {

    IntegrationMetadata integrationMetadata();
}
