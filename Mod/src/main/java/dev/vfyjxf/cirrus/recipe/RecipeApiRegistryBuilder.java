package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.content.resolver.IngredientResolver;
import dev.vfyjxf.cirrus.api.recipe.content.resolver.IngredientResolverType;
import dev.vfyjxf.cirrus.api.recipe.filter.RecipeFilter;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionEffect;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.api.register.IngredientResolverRegister;
import dev.vfyjxf.cirrus.api.register.JeiRecipeTypeBridgeRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionContextOptionRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionEffectRegister;
import dev.vfyjxf.cirrus.api.register.ProjectionPluginRegister;
import dev.vfyjxf.cirrus.api.register.RecipeFilterRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import mezz.jei.api.recipe.RecipeType;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@ApiStatus.Internal
public class RecipeApiRegistryBuilder
        implements
            RecipeSystemRegister,
            ProjectionEffectRegister,
            MachineEntryRegister,
            IngredientResolverRegister,
            JeiRecipeTypeBridgeRegister,
            RecipeSystemTagRegister,
            RecipeFilterRegister,
            ProjectionPluginRegister,
            ProjectionContextOptionRegister {

    final ConcurrentHashMap<Namespace, RecipeSystem<?>> recipeSystems = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, ProjectionEffect> projectionEffects = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, Set<MachineEntry>> handlerEntries = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, Set<RecipeType<?>>> jeiRecipeTypes = new ConcurrentHashMap<>();
    final ConcurrentHashMap<IngredientResolverType<?>, Set<IngredientResolver<?>>> ingredientResolvers = new ConcurrentHashMap<>();
    final ConcurrentHashMap<FilterEntryType, Set<RecipeFilter<?>>> recipeFilters = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, Set<Namespace>> recipeSystemTags = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, ProjectionPlugin> projectionPlugins = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Namespace, ProjectionContextOption<?>> projectionContextOptions = new ConcurrentHashMap<>();
    final ConcurrentHashMap<ExtensionBindingKey, ExtensionBinding> recipeExtensions = new ConcurrentHashMap<>();

    @Override
    public void registerSystem(RecipeSystem<?> system) {
        if (recipeSystems.containsKey(system.systemId())) {
            throw new IllegalArgumentException("Recipe system with id: " + system.systemId() + " already registered");
        }
        recipeSystems.put(system.systemId(), system);
    }

    @Override
    public <R> void registerExtension(RecipeSystemKey<R> target, RecipeSystemExtension<R> extension) {
        Checks.checkNotNull(target, "target");
        Checks.checkNotNull(extension, "extension");
        putExtensionBinding(TargetKind.requiredSystem, target.systemId(), target.recipeClass(), extension);
    }

    @Override
    public <R> void registerOptionalExtension(
        Namespace systemId,
        Class<?> recipeClass,
        RecipeSystemExtension<R> extension
    ) {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(recipeClass, "recipeClass");
        Checks.checkNotNull(extension, "extension");
        putExtensionBinding(TargetKind.optionalSystem, systemId, recipeClass, extension);
    }

    @Override
    public <R> void registerTagExtension(
        Namespace systemTag,
        Class<?> recipeClass,
        RecipeSystemExtension<R> extension
    ) {
        Checks.checkNotNull(systemTag, "systemTag");
        Checks.checkNotNull(recipeClass, "recipeClass");
        Checks.checkNotNull(extension, "extension");
        putExtensionBinding(TargetKind.systemTag, systemTag, recipeClass, extension);
    }

    private <R> void putExtensionBinding(
        TargetKind kind,
        Namespace targetId,
        Class<?> recipeClass,
        RecipeSystemExtension<R> extension
    ) {
        Namespace extId = Checks.checkNotNull(extension.extensionId(), "extension.extensionId()");
        ExtensionBindingKey key = new ExtensionBindingKey(kind, targetId, extId);
        ExtensionBinding binding = new ExtensionBinding(kind, targetId, recipeClass, extension);
        ExtensionBinding existing = recipeExtensions.putIfAbsent(key, binding);
        if (existing != null) {
            throw new IllegalArgumentException(
                "Recipe system extension with id: " + extId + " already registered for " + kind + " " + targetId
            );
        }
    }

    @Override
    public void registerProjectionEffect(ProjectionEffect effect) {
        Checks.checkNotNull(effect, "effect");
        registerProjectionPlugin(effect.plugin());
        ProjectionEffect existing = projectionEffects.putIfAbsent(effect.id(), effect);
        if (existing != null && !existing.equals(effect)) {
            throw new IllegalArgumentException(
                "Projection effect with id: " + effect.id() + " already registered"
            );
        }
    }

    @Override
    public void registerProjectionPlugin(ProjectionPlugin plugin) {
        Checks.checkNotNull(plugin, "plugin");
        ProjectionPlugin existing = projectionPlugins.putIfAbsent(plugin.id(), plugin);
        if (existing != null && !existing.equals(plugin)) {
            throw new IllegalArgumentException("Projection plugin with id: " + plugin.id() + " already registered");
        }
    }

    @Override
    public void registerProjectionContextOption(ProjectionContextOption<?> option) {
        Checks.checkNotNull(option, "option");
        registerProjectionPlugin(option.plugin());
        ProjectionContextOption<?> existing = projectionContextOptions.putIfAbsent(option.id(), option);
        if (existing != null && !existing.equals(option)) {
            throw new IllegalArgumentException(
                "Projection context option with id: " + option.id() + " already registered"
            );
        }
    }

    @Override
    public void registerMachineForSystem(Namespace systemId, MachineEntry... entries) {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(entries, "entries");
        handlerEntries.computeIfAbsent(systemId, k -> ConcurrentHashMap.newKeySet()).addAll(Set.of(entries));
    }

    @Override
    public void registerMachineForSystem(Namespace systemId, Collection<? extends MachineEntry> entries) {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(entries, "entries");
        handlerEntries.computeIfAbsent(systemId, k -> ConcurrentHashMap.newKeySet()).addAll(entries);
    }

    @Override
    public void registerRecipeTypeForSystem(Namespace systemId, RecipeType<?> recipeType) {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(recipeType, "recipeType");
        jeiRecipeTypes.computeIfAbsent(systemId, k -> ConcurrentHashMap.newKeySet()).add(recipeType);
    }

    @Override
    public boolean hasRecipeTypeBridge(RecipeType<?> recipeType) {
        Checks.checkNotNull(recipeType, "recipeType");
        for (Set<RecipeType<?>> recipeTypes : jeiRecipeTypes.values()) {
            if (recipeTypes.contains(recipeType)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public <T> void registerIngredientResolver(IngredientResolverType<T> type, IngredientResolver<T> resolver) {
        Checks.checkNotNull(type, "type");
        Checks.checkNotNull(resolver, "resolver");
        ingredientResolvers.computeIfAbsent(type, k -> ConcurrentHashMap.newKeySet()).add(resolver);
    }

    @Override
    public <R> void registerFilter(Namespace filterId, Namespace systemId, RecipeFilter<R> filter) {
        Checks.checkNotNull(filterId, "filterId");
        Checks.checkNotNull(systemId, "systemId");
        recipeFilters.computeIfAbsent(new FilterEntryType(filterId, systemId), k -> ConcurrentHashMap.newKeySet())
                .add(filter);
    }

    @Override
    public void registerSystemTagEntry(Namespace tag, Namespace system) {
        Checks.checkNotNull(tag, "tag");
        Checks.checkNotNull(system, "system");
        recipeSystemTags.computeIfAbsent(tag, k -> ConcurrentHashMap.newKeySet()).add(system);
    }

    record FilterEntryType(Namespace filterId, Namespace systemId) {}

    enum TargetKind {
        requiredSystem,
        optionalSystem,
        systemTag
    }

    record ExtensionBindingKey(TargetKind targetKind, Namespace targetId, Namespace extensionId) {}

    record ExtensionBinding(
        TargetKind targetKind,
        Namespace targetId,
        Class<?> recipeClass,
        RecipeSystemExtension<?> extension
    ) {}
}
