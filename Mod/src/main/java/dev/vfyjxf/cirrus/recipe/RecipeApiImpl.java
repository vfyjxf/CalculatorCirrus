package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.content.resolver.IngredientResolver;
import dev.vfyjxf.cirrus.api.recipe.content.resolver.IngredientResolverType;
import dev.vfyjxf.cirrus.api.recipe.filter.RecipeFilter;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionEffect;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.VanillaRecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.recipe.lookup.RecipeLookupIndex;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import mezz.jei.api.recipe.RecipeType;
import net.minecraft.world.item.crafting.Recipe;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.factory.Maps;
import org.eclipse.collections.api.factory.Sets;
import org.eclipse.collections.api.map.ImmutableMap;
import org.eclipse.collections.api.multimap.list.ImmutableListMultimap;
import org.eclipse.collections.api.multimap.list.MutableListMultimap;
import org.eclipse.collections.api.set.ImmutableSet;
import org.eclipse.collections.api.set.MutableSet;
import org.eclipse.collections.impl.collector.Collectors2;
import org.eclipse.collections.impl.factory.Multimaps;
import org.jetbrains.annotations.UnmodifiableView;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class RecipeApiImpl implements RecipeApi {

    private static @Nullable RecipeApiImpl instance = null;
    private static @Nullable RecipeApiImpl canonicalInstance = null;

    public static @Nullable RecipeApiImpl canonicalInstance() {
        return canonicalInstance;
    }

    public static @Nullable RecipeApi instance() {
        return instance;
    }

    private static volatile long attachEpoch;

    public static void attach(RecipeApiImpl recipeApi) {
        if (canonicalInstance == null && recipeApi.systems.containsKey(Namespace.ofMc("crafting"))) {
            canonicalInstance = recipeApi;
        }
        Checks.checkNotNull(recipeApi, "recipeApi");
        instance = recipeApi;
        attachEpoch++;
        RecipeLookupIndex.invalidateAll();
        InternalIngredientCache.invalidateAll();
    }

    /**
     * Monotonic counter bumped on every {@link #attach}. Mixed into derived
     * cache fingerprints so entries built against a previous api instance can
     * never be served after a re-attach (world join, datapack reload, or a
     * test fixture swap — contexts where the JEI catalog version does not
     * move).
     */
    public static long attachEpoch() {
        return attachEpoch;
    }

    /**
     * Merges dynamically discovered recipe systems (such as modded JEI categories that only become
     * available in {@code onRuntimeAvailable}, after {@code Cirrus.load()} has already attached
     * {@link RecipeApiImpl}) into the currently attached {@link RecipeApiImpl} without overwriting
     * any already-registered native system.
     *
     * @return number of newly added systems (0 if no instance is attached or all were already present)
     */
    public static synchronized int syncDynamicSystems(
        Map<Namespace, RecipeSystem<?>> extraSystems,
        Map<Namespace, Set<Namespace>> extraTagsBySystem,
        Map<Namespace, Set<RecipeType<?>>> extraJeiBridges
    ) {
        RecipeApiImpl current = instance;
        if (current == null || extraSystems == null || extraSystems.isEmpty()) {
            return 0;
        }
        int addedCount = 0;
        boolean changed = false;

        LinkedHashMap<Namespace, RecipeSystem<?>> mergedSystems = new LinkedHashMap<>();
        current.systems.forEachKeyValue(mergedSystems::put);
        for (Map.Entry<Namespace, RecipeSystem<?>> entry : extraSystems.entrySet()) {
            Namespace id = entry.getKey();
            RecipeSystem<?> sys = entry.getValue();
            if (id != null && sys != null && !mergedSystems.containsKey(id)) {
                mergedSystems.put(id, sys);
                addedCount++;
                changed = true;
            }
        }

        LinkedHashMap<Namespace, MutableSet<RecipeType<?>>> mergedJeiTypes = new LinkedHashMap<>();
        current.jeiRecipeTypes.forEachKeyValue((id, types) -> mergedJeiTypes.put(id, Sets.mutable.withAll(types)));
        if (extraJeiBridges != null) {
            for (Map.Entry<Namespace, Set<RecipeType<?>>> entry : extraJeiBridges.entrySet()) {
                Namespace id = entry.getKey();
                if (id == null || !mergedSystems.containsKey(id) || entry.getValue() == null) continue;
                MutableSet<RecipeType<?>> set = mergedJeiTypes.computeIfAbsent(id, ignored -> Sets.mutable.empty());
                for (RecipeType<?> rt : entry.getValue()) {
                    if (rt != null && set.add(rt)) {
                        changed = true;
                    }
                }
            }
        }

        LinkedHashMap<Namespace, MutableSet<Namespace>> mergedTagsBySys = new LinkedHashMap<>();
        current.tagsByRecipeSystem.forEachKeyValue((id, tags) -> mergedTagsBySys.put(id, Sets.mutable.withAll(tags)));
        if (extraTagsBySystem != null) {
            for (Map.Entry<Namespace, Set<Namespace>> entry : extraTagsBySystem.entrySet()) {
                Namespace id = entry.getKey();
                if (id == null || !mergedSystems.containsKey(id) || entry.getValue() == null) continue;
                MutableSet<Namespace> set = mergedTagsBySys.computeIfAbsent(id, ignored -> Sets.mutable.empty());
                for (Namespace tag : entry.getValue()) {
                    if (tag != null && set.add(tag)) {
                        changed = true;
                    }
                }
            }
        }

        if (!changed) {
            return 0;
        }

        ImmutableMap<Namespace, RecipeSystem<?>> newSystems = Maps.immutable.ofMap(mergedSystems);
        ImmutableMap<Namespace, ImmutableSet<RecipeType<?>>> newJeiTypes = mergedJeiTypes.entrySet().stream()
                .collect(Collectors2.toImmutableMap(Map.Entry::getKey, e -> e.getValue().toImmutable()));
        ImmutableMap<Namespace, ImmutableSet<Namespace>> newTagsBySys = mergedTagsBySys.entrySet().stream()
                .collect(Collectors2.toImmutableMap(Map.Entry::getKey, e -> e.getValue().toImmutable()));

        LinkedHashMap<Namespace, MutableSet<RecipeSystem<?>>> tagToSystems = new LinkedHashMap<>();
        mergedTagsBySys.forEach((sysId, tags) -> {
            RecipeSystem<?> sys = mergedSystems.get(sysId);
            if (sys == null) return;
            for (Namespace tag : tags) {
                tagToSystems.computeIfAbsent(tag, ignored -> Sets.mutable.empty()).add(sys);
            }
        });
        ImmutableMap<Namespace, ImmutableSet<RecipeSystem<?>>> newRecipeSystemTags = tagToSystems.entrySet().stream()
                .collect(Collectors2.toImmutableMap(Map.Entry::getKey, e -> e.getValue().toImmutable()));

        RecipeApiImpl merged = new RecipeApiImpl(current, newSystems, newJeiTypes, newRecipeSystemTags, newTagsBySys);
        boolean wasCanonical = canonicalInstance == current;
        attach(merged);
        if (wasCanonical) {
            canonicalInstance = merged;
        }
        return addedCount;
    }

    private final ImmutableMap<Namespace, RecipeSystem<?>> systems;
    private final ImmutableMap<Namespace, ProjectionEffect> projectionEffects;
    private final ImmutableMap<Namespace, ImmutableSet<MachineEntry>> handlerEntries;
    private final ImmutableMap<Namespace, ImmutableSet<RecipeType<?>>> jeiRecipeTypes;
    private final ImmutableMap<IngredientResolverType<?>, ImmutableSet<IngredientResolver<?>>> ingredientResolvers;
    private final ImmutableMap<RecipeApiRegistryBuilder.FilterEntryType, ImmutableSet<RecipeFilter<?>>> recipeFilters;
    private final ImmutableMap<Namespace, ImmutableSet<RecipeSystem<?>>> recipeSystemTags;
    private final ImmutableMap<Namespace, ImmutableSet<Namespace>> tagsByRecipeSystem;
    private final ImmutableListMultimap<net.minecraft.world.item.crafting.RecipeType<?>, VanillaRecipeSystem<?>> vanillaRecipeSystemsByType;
    private final ImmutableMap<Namespace, ProjectionPlugin> projectionPlugins;
    private final ImmutableMap<Namespace, ProjectionContextOption<?>> projectionContextOptions;
    private final List<RecipeApiRegistryBuilder.ExtensionBinding> extensionBindings;
    private final Map<Namespace, CompiledExtensionPlan<?>> extensionPlans;
    private static final int maxPerSystemResolveCache = 131_072;
    private final ConcurrentHashMap<IdentityKey<RecipeSystem<?>>, ConcurrentHashMap<IdentityKey<Object>, ResolveResult>> contextFreeResolveCache = new ConcurrentHashMap<>();

    public RecipeApiImpl(RecipeApiRegistryBuilder builder) {
        this.systems = Maps.immutable.ofMap(builder.recipeSystems);
        this.projectionEffects = Maps.immutable.ofMap(builder.projectionEffects);
        this.handlerEntries = builder.handlerEntries.entrySet().stream().collect(
            Collectors2.toImmutableMap(Map.Entry::getKey, entry -> Sets.immutable.withAll(entry.getValue()))
        );
        this.jeiRecipeTypes = builder.jeiRecipeTypes.entrySet().stream().collect(
            Collectors2.toImmutableMap(Map.Entry::getKey, entry -> Sets.immutable.withAll(entry.getValue()))
        );
        this.ingredientResolvers = builder.ingredientResolvers.entrySet().stream().collect(
            Collectors2.toImmutableMap(Map.Entry::getKey, entry -> Sets.immutable.withAll(entry.getValue()))
        );
        this.recipeFilters = builder.recipeFilters.entrySet().stream().collect(
            Collectors2.toImmutableMap(Map.Entry::getKey, entry -> Sets.immutable.withAll(entry.getValue()))
        );
        this.projectionPlugins = Maps.immutable.ofMap(builder.projectionPlugins);
        this.projectionContextOptions = Maps.immutable.ofMap(builder.projectionContextOptions);
        this.recipeSystemTags = builder.recipeSystemTags.entrySet().stream()
                .collect(Collectors2.toImmutableMap(Map.Entry::getKey, entry -> {
                    MutableSet<RecipeSystem<?>> tagValues = Sets.mutable.empty();
                    for (Namespace namespace : entry.getValue()) {
                        var system = findSystem(namespace);
                        if (system != null) tagValues.add(system);
                    }
                    return tagValues.toImmutable();
                }));
        Map<Namespace, MutableSet<Namespace>> reverseTags = new LinkedHashMap<>();
        builder.recipeSystemTags.forEach((tag, systemIds) -> {
            for (Namespace systemId : systemIds) {
                if (findSystem(systemId) == null) {
                    continue;
                }
                reverseTags.computeIfAbsent(systemId, ignored -> Sets.mutable.empty()).add(tag);
            }
        });
        this.tagsByRecipeSystem = reverseTags.entrySet().stream()
                .collect(Collectors2.toImmutableMap(Map.Entry::getKey, entry -> entry.getValue().toImmutable()));
        this.extensionBindings = List.copyOf(builder.recipeExtensions.values());
        this.extensionPlans = CompiledExtensionPlan.compileAll(
            builder.recipeSystems,
            toJavaTagMap(this.tagsByRecipeSystem),
            this.extensionBindings
        );
        MutableListMultimap<net.minecraft.world.item.crafting.RecipeType<?>, VanillaRecipeSystem<?>> byType = Multimaps.mutable.list.empty();
        for (RecipeSystem<?> system : builder.recipeSystems.values()) {
            if (system instanceof VanillaRecipeSystem<?> vanillaSystem) {
                byType.put(vanillaSystem.recipeType(), vanillaSystem);
            }
        }
        this.vanillaRecipeSystemsByType = byType.toImmutable();
    }

    private RecipeApiImpl(
        RecipeApiImpl base,
        ImmutableMap<Namespace, RecipeSystem<?>> systems,
        ImmutableMap<Namespace, ImmutableSet<RecipeType<?>>> jeiRecipeTypes,
        ImmutableMap<Namespace, ImmutableSet<RecipeSystem<?>>> recipeSystemTags,
        ImmutableMap<Namespace, ImmutableSet<Namespace>> tagsByRecipeSystem
    ) {
        this.systems = systems;
        this.projectionEffects = base.projectionEffects;
        this.handlerEntries = base.handlerEntries;
        this.jeiRecipeTypes = jeiRecipeTypes;
        this.ingredientResolvers = base.ingredientResolvers;
        this.recipeFilters = base.recipeFilters;
        this.projectionPlugins = base.projectionPlugins;
        this.projectionContextOptions = base.projectionContextOptions;
        this.recipeSystemTags = recipeSystemTags;
        this.tagsByRecipeSystem = tagsByRecipeSystem;
        this.extensionBindings = base.extensionBindings;
        Map<Namespace, RecipeSystem<?>> sysMap = new LinkedHashMap<>();
        systems.forEachKeyValue(sysMap::put);
        this.extensionPlans = CompiledExtensionPlan.compileAll(
            sysMap,
            toJavaTagMap(tagsByRecipeSystem),
            this.extensionBindings
        );
        this.vanillaRecipeSystemsByType = base.vanillaRecipeSystemsByType;
    }

    private static Map<Namespace, Set<Namespace>> toJavaTagMap(
        ImmutableMap<Namespace, ImmutableSet<Namespace>> tagsBySys
    ) {
        Map<Namespace, Set<Namespace>> out = new LinkedHashMap<>();
        tagsBySys.forEachKeyValue((sysId, tags) -> out.put(sysId, tags.castToSet()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private <R> CompiledExtensionPlan<R> planFor(RecipeSystem<R> system) {
        CompiledExtensionPlan<?> plan = extensionPlans.get(system.systemId());
        return plan == null ? CompiledExtensionPlan.empty() : (CompiledExtensionPlan<R>) plan;
    }

    @Override
    public boolean hasSystem(Namespace systemId) {
        return systems.containsKey(systemId);
    }

    @Override
    public RecipeSystem<?> getSystem(Namespace systemId) {
        var ret = findSystem(systemId);
        if (ret == null) {
            throw new IllegalArgumentException("No recipe system found with id: " + systemId);
        }
        return ret;
    }

    @Override
    public @Nullable RecipeSystem<?> findSystem(Namespace systemId) {
        return systems.get(systemId);
    }

    private static final ThreadLocal<SystemCacheEntry> lastSystemCache = new ThreadLocal<>();

    private record SystemCacheEntry(
        RecipeApiImpl owner,
        RecipeSystem<?> system,
        ConcurrentHashMap<IdentityKey<Object>, ResolveResult> recipes
    ) {}

    @Override
    public <R> ResolveResult resolve(ResolveContext context, RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(context, "context");
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        if (context != ResolveContext.empty() && !context.values().isEmpty()) {
            return resolveRecipe(context, system, recipe);
        }
        ConcurrentHashMap<IdentityKey<Object>, ResolveResult> perSystem;
        SystemCacheEntry last = lastSystemCache.get();
        if (last != null && last.owner == this && last.system == system) {
            perSystem = last.recipes;
        } else {
            IdentityKey<RecipeSystem<?>> systemKey = new IdentityKey<>(system);
            perSystem = contextFreeResolveCache.get(systemKey);
            if (perSystem == null) {
                perSystem = new ConcurrentHashMap<>(256);
                ConcurrentHashMap<IdentityKey<Object>, ResolveResult> existing = contextFreeResolveCache.putIfAbsent(
                    systemKey,
                    perSystem
                );
                if (existing != null) {
                    perSystem = existing;
                }
            }
            lastSystemCache.set(new SystemCacheEntry(this, system, perSystem));
        }
        IdentityKey<Object> recipeKey = new IdentityKey<>(recipe);
        ResolveResult cached = perSystem.get(recipeKey);
        if (cached != null) {
            return cached;
        }
        ResolveResult computed = resolveRecipe(context, system, recipe);
        if (computed != null && perSystem.size() < maxPerSystemResolveCache) {
            ResolveResult raced = perSystem.putIfAbsent(recipeKey, computed);
            if (raced != null) {
                return raced;
            }
        }
        return computed;
    }

    private static final class IdentityKey<T> {
        private final T value;
        private final int hash;

        private IdentityKey(T value) {
            this.value = value;
            this.hash = System.identityHashCode(value);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj || (obj instanceof IdentityKey<?> other && this.value == other.value);
        }
    }

    private <R> ResolveResult resolveRecipe(ResolveContext context, RecipeSystem<R> system, R recipe) {
        return planFor(system).resolve(context, system, recipe);
    }

    @Override
    public <R> @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(context, "context");
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        return planFor(system).routingView(context, system, recipe);
    }

    @Override
    public <R> RecipeConstraint<R> recipeConstraint(RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        return planFor(system).recipeConstraint(system, recipe);
    }

    @Override
    public <R> List<RecipeConstraintDescriptor> constraintDescriptors(RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        return planFor(system).constraintDescriptors(system, recipe);
    }

    @Override
    public <R> RecipeScreeningHints routingHints(RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        return planFor(system).routingHints(system, recipe);
    }

    @Override
    public <R> List<MachineEntry> machines(RecipeSystem<R> system, R recipe, boolean withJeiFallback) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        LinkedHashSet<MachineEntry> base = new LinkedHashSet<>();
        MachineEntry convention = system.conventionMachine();
        if (convention != null && !convention.isEmpty()) {
            base.add(convention);
        }
        getMachines(system.systemId(), withJeiFallback).forEach(entry -> {
            if (entry != null && !entry.isEmpty()) {
                base.add(entry);
            }
        });
        List<MachineEntry> baseList = base.isEmpty() ? List.of() : List.copyOf(base);
        return planFor(system).machines(system, recipe, baseList);
    }

    @Override
    public <R> List<MachineEntry> machines(RecipeSystem<R> system, R recipe, List<MachineEntry> baseMachines) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        Checks.checkNotNull(baseMachines, "baseMachines");
        return planFor(system).machines(system, recipe, baseMachines);
    }

    @Override
    public <R> RichIterable<R> allRecipes(RecipeSystem<R> system) {
        Checks.checkNotNull(system, "system");
        return planFor(system).allRecipes(system);
    }

    @Override
    public <R> List<RecipeSystemExtension<R>> matchingExtensions(RecipeSystem<R> system, R recipe) {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(recipe, "recipe");
        return planFor(system).matchingExtensions(system, recipe);
    }

    @SuppressWarnings("unchecked")
    @Override
    public @Nullable <T extends Recipe<?>> VanillaRecipeSystem<T> findVanillaSystem(
        net.minecraft.world.item.crafting.RecipeType<T> recipeType
    ) {
        var matching = vanillaRecipeSystemsByType.get(recipeType);
        return matching.isEmpty() ? null : (VanillaRecipeSystem<T>) matching.getFirst();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    public <T extends Recipe<?>> RichIterable<VanillaRecipeSystem<T>> findVanillaSystems(
        net.minecraft.world.item.crafting.RecipeType<T> recipeType
    ) {
        return (RichIterable) vanillaRecipeSystemsByType.get(recipeType);
    }

    @Override
    public RichIterable<? extends RecipeSystem<?>> getTaggedSystems(Namespace tag) {
        ImmutableSet<RecipeSystem<?>> tagValues = recipeSystemTags.get(tag);
        return tagValues == null ? Sets.immutable.empty() : tagValues;
    }

    @Override
    public RichIterable<Namespace> getSystemTags(Namespace systemId) {
        Checks.checkNotNull(systemId, "systemId");
        ImmutableSet<Namespace> tagValues = tagsByRecipeSystem.get(systemId);
        return tagValues == null ? Sets.immutable.empty() : tagValues;
    }

    @Override
    public @UnmodifiableView RichIterable<? extends RecipeSystem<?>> allSystems() {
        return systems.valuesView();
    }

    @Override
    public RichIterable<ProjectionEffect> projectionEffects() {
        return projectionEffects.valuesView();
    }

    @Override
    public @Nullable ProjectionEffect findProjectionEffect(Namespace effectId) {
        Checks.checkNotNull(effectId, "effectId");
        return projectionEffects.get(effectId);
    }

    @Override
    public RichIterable<ProjectionPlugin> projectionPlugins() {
        return projectionPlugins.valuesView();
    }

    @Override
    public @Nullable ProjectionPlugin findProjectionPlugin(Namespace id) {
        Checks.checkNotNull(id, "id");
        return projectionPlugins.get(id);
    }

    @Override
    public RichIterable<ProjectionContextOption<?>> projectionContextOptions() {
        return projectionContextOptions.valuesView();
    }

    @Override
    public @Nullable ProjectionContextOption<?> findProjectionContextOption(Namespace id) {
        Checks.checkNotNull(id, "id");
        return projectionContextOptions.get(id);
    }

    @Override
    public RichIterable<MachineEntry> getMachines(Namespace systemId, boolean withJeiFallback) {
        Checks.checkNotNull(systemId, "systemId");
        ImmutableSet<MachineEntry> entries = handlerEntries.get(systemId);
        LinkedHashSet<MachineEntry> machinesFromJei = new LinkedHashSet<>();
        if (withJeiFallback) {
            var jeiRecipeTypes = getJeiRecipeTypeForSystem(systemId);
            for (RecipeType<?> recipeType : jeiRecipeTypes) {
                try {
                    RecipeSystem.getMachinesFromJei(recipeType)
                            .collect(content -> MachineEntry.fromItemStack(content.value()))
                            .forEach(machinesFromJei::add);
                } catch (RuntimeException ignored) {
                    // JEI is a client/runtime integration. Missing runtime data must not make
                    // server-side routing or broad recipe graph construction reject recipes.
                }
            }
        }
        if (entries == null && machinesFromJei.isEmpty()) return Sets.immutable.empty();
        LinkedHashSet<MachineEntry> ret = new LinkedHashSet<>();
        if (entries != null) entries.forEach(ret::add);
        if (withJeiFallback) ret.addAll(machinesFromJei);
        return Lists.immutable.ofAll(ret);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Override
    public @UnmodifiableView <T> RichIterable<IngredientResolver<T>> getIngredientResolver(
        IngredientResolverType<T> type
    ) {
        RichIterable resolvers = ingredientResolvers.get(type);
        return resolvers == null ? Sets.immutable.empty() : resolvers;
    }

    @Override
    public @Nullable <T> IngredientResolver<T> findIngredientResolver(IngredientResolverType<T> type, T ingredient) {
        var resolvers = getIngredientResolver(type);
        for (var resolver : resolvers) {
            if (resolver.select(ingredient)) {
                return resolver;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <R> RichIterable<? extends RecipeFilter<R>> getFilter(Namespace id, RecipeSystem<R> system) {
        var filterType = new RecipeApiRegistryBuilder.FilterEntryType(id, system.systemId());
        ImmutableSet<? extends RecipeFilter<?>> filters = recipeFilters.get(filterType);
        return filters == null ? Sets.immutable.empty() : (RichIterable<? extends RecipeFilter<R>>) filters;
    }

    @Override
    public RichIterable<? extends RecipeType<?>> getJeiRecipeTypeForSystem(Namespace systemId) {
        var recipeTypes = jeiRecipeTypes.get(systemId);
        return recipeTypes == null ? Sets.immutable.empty() : recipeTypes;
    }

}
