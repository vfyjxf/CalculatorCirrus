package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.register.ContentResolverRegister;
import dev.vfyjxf.cirrus.api.register.ContentTypeRegister;
import dev.vfyjxf.cirrus.api.register.ContentVariantRegister;
import dev.vfyjxf.cirrus.api.register.ExecutionDriverRegister;
import dev.vfyjxf.cirrus.api.register.IngredientResolverRegister;
import dev.vfyjxf.cirrus.api.register.JeiRecipeTypeBridgeRegister;
import dev.vfyjxf.cirrus.api.register.JeiTypeBridgeRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionContextOptionRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionEffectRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionPluginRegister;
import dev.vfyjxf.cirrus.api.register.RecipeContentRendererRegister;
import dev.vfyjxf.cirrus.api.register.RecipeFilterRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.api.register.StorageTypeRegister;

/**
 * Isolated mod-specific registration target instantiated only after its {@link IntegrationFeature}'s
 * {@link dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata} check succeeds.
 * Implementations may freely reference target mod classes directly without reflection or runtime mod guards.
 */
public interface IntegrationRegistrar {

    default void registerContentType(ContentTypeRegister register) {}

    default void registerContentVariant(ContentVariantRegister register) {}

    default void registerContentResolver(ContentResolverRegister register) {}

    default void registerJeiTypeBridge(JeiTypeBridgeRegister register) {}

    default void registerRecipeSystem(RecipeSystemRegister register) {}

    default void registerProjectionEffect(ProjectionEffectRegister register) {}

    default void registerProjectionPlugin(ProjectionPluginRegister register) {}

    default void registerProjectionContextOption(ProjectionContextOptionRegister register) {}

    default void registerRecipeFilter(RecipeFilterRegister register) {}

    default void registerRecipeSystemTag(RecipeSystemTagRegister register) {}

    default void registerRecipeContentRenderer(RecipeContentRendererRegister register) {}

    default void registerMachineEntry(MachineEntryRegister register) {}

    default void registerJeiRecipeTypeBridge(JeiRecipeTypeBridgeRegister register) {}

    default void registerIngredientResolver(IngredientResolverRegister register) {}

    default void registerStorageType(StorageTypeRegister register) {}

    default void registerExecutionDriver(ExecutionDriverRegister register) {}

    default void registerPlanningExtension(PlanningExtensionRegister register) {}
}
