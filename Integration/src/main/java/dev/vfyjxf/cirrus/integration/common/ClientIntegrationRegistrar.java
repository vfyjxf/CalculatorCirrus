package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;
import dev.vfyjxf.cirrus.api.register.ExecutionDriverRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRendererRegister;
import dev.vfyjxf.cirrus.api.register.StorageSourceRendererRegister;

/**
 * Isolated client-side mod-specific registration target instantiated only after its
 * {@link ClientIntegrationFeature}'s metadata check succeeds.
 */
public interface ClientIntegrationRegistrar {

    default void registerContentRenderer(ContentRendererRegister register) {}

    default void registerHandlerEntryRenderer(MachineEntryRendererRegister register) {}

    default void registerStorageSourceRenderer(StorageSourceRendererRegister register) {}

    default void registerExecutionDriver(ExecutionDriverRegister register) {}
}
