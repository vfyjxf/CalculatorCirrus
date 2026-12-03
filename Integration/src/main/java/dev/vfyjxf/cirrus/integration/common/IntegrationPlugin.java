package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.plugin.CirrusPlugin;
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
 * Base {@link CirrusPlugin} for {@code cirrus_integration} modules driven by non-annotation
 * {@link IntegrationMetadata} and classloading-isolated {@link IntegrationFeature}s.
 *
 * <p>JEI is a hard dependency of CalculatorCirrus and is assumed always present.
 */
public abstract class IntegrationPlugin implements CirrusPlugin, ModPlugin, HasIntegrationMetadata {

    private final IntegrationMetadata metadata;
    private final List<IntegrationFeature> features;
    private final IntegrationGuard guard;

    protected IntegrationPlugin(IntegrationMetadata metadata, IntegrationFeature... features) {
        this(metadata, List.of(features), IntegrationGuard.neoforge());
    }

    protected IntegrationPlugin(
        IntegrationMetadata metadata,
        List<IntegrationFeature> features,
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

    private void dispatch(Consumer<IntegrationRegistrar> action) {
        if (!guard.isActive(metadata)) {
            return;
        }
        for (IntegrationFeature feature : features) {
            feature.resolve(guard).ifPresent(action);
        }
    }

    @Override
    public final void registerContentType(ContentTypeRegister register) {
        dispatch(r -> r.registerContentType(register));
    }

    @Override
    public final void registerContentVariant(ContentVariantRegister register) {
        dispatch(r -> r.registerContentVariant(register));
    }

    @Override
    public final void registerContentResolver(ContentResolverRegister register) {
        dispatch(r -> r.registerContentResolver(register));
    }

    @Override
    public final void registerJeiTypeBridge(JeiTypeBridgeRegister register) {
        dispatch(r -> r.registerJeiTypeBridge(register));
    }

    @Override
    public final void registerRecipeSystem(RecipeSystemRegister register) {
        dispatch(r -> r.registerRecipeSystem(register));
    }

    @Override
    public final void registerProjectionEffect(ProjectionEffectRegister register) {
        dispatch(r -> r.registerProjectionEffect(register));
    }

    @Override
    public final void registerProjectionPlugin(ProjectionPluginRegister register) {
        dispatch(r -> r.registerProjectionPlugin(register));
    }

    @Override
    public final void registerProjectionContextOption(ProjectionContextOptionRegister register) {
        dispatch(r -> r.registerProjectionContextOption(register));
    }

    @Override
    public final void registerRecipeFilter(RecipeFilterRegister register) {
        dispatch(r -> r.registerRecipeFilter(register));
    }

    @Override
    public final void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        dispatch(r -> r.registerRecipeSystemTag(register));
    }

    @Override
    public final void registerRecipeContentRenderer(RecipeContentRendererRegister register) {
        dispatch(r -> r.registerRecipeContentRenderer(register));
    }

    @Override
    public final void registerMachineEntry(MachineEntryRegister register) {
        dispatch(r -> r.registerMachineEntry(register));
    }

    @Override
    public final void registerJeiRecipeTypeBridge(JeiRecipeTypeBridgeRegister register) {
        dispatch(r -> r.registerJeiRecipeTypeBridge(register));
    }

    @Override
    public final void registerIngredientResolver(IngredientResolverRegister register) {
        dispatch(r -> r.registerIngredientResolver(register));
    }

    @Override
    public final void registerStorageType(StorageTypeRegister register) {
        dispatch(r -> r.registerStorageType(register));
    }

    @Override
    public final void registerExecutionDriver(ExecutionDriverRegister register) {
        dispatch(r -> r.registerExecutionDriver(register));
    }

    @Override
    public final void registerPlanningExtension(PlanningExtensionRegister register) {
        dispatch(r -> r.registerPlanningExtension(register));
    }
}
