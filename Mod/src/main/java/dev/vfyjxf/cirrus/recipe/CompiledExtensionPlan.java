package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.content.constraint.CompositeRecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.MachinePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.MutableList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Pre-sorted, aspect-bucketed execution plan of all {@link RecipeSystemExtension}s bound to one
 * {@link RecipeSystem}. Keeps unaffected aspects and non-matching recipes on zero-allocation fast paths.
 */
final class CompiledExtensionPlan<R> {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus RecipeExtension");

    @SuppressWarnings("rawtypes")
    static final CompiledExtensionPlan empty = new CompiledExtensionPlan<>(
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of()
    );

    private final List<RecipeSystemExtension<R>> all;
    private final List<RecipeSystemExtension<R>> parseOverrides;
    private final List<RecipeSystemExtension<R>> fallbackParsers;
    private final List<RecipeSystemExtension<R>> augmenters;
    private final List<RecipeSystemExtension<R>> constraintProviders;
    private final List<RecipeSystemExtension<R>> machinePolicies;
    private final List<RecipeSystemExtension<R>> hintProviders;
    private final List<RecipeSystemExtension<R>> recipeProviders;

    private CompiledExtensionPlan(
        List<RecipeSystemExtension<R>> all,
        List<RecipeSystemExtension<R>> parseOverrides,
        List<RecipeSystemExtension<R>> fallbackParsers,
        List<RecipeSystemExtension<R>> augmenters,
        List<RecipeSystemExtension<R>> constraintProviders,
        List<RecipeSystemExtension<R>> machinePolicies,
        List<RecipeSystemExtension<R>> hintProviders,
        List<RecipeSystemExtension<R>> recipeProviders
    ) {
        this.all = all;
        this.parseOverrides = parseOverrides;
        this.fallbackParsers = fallbackParsers;
        this.augmenters = augmenters;
        this.constraintProviders = constraintProviders;
        this.machinePolicies = machinePolicies;
        this.hintProviders = hintProviders;
        this.recipeProviders = recipeProviders;
    }

    @SuppressWarnings("unchecked")
    static <R> CompiledExtensionPlan<R> empty() {
        return empty;
    }

    static Map<Namespace, CompiledExtensionPlan<?>> compileAll(
        Map<Namespace, RecipeSystem<?>> systems,
        Map<Namespace, ? extends Set<Namespace>> tagsBySystem,
        List<RecipeApiRegistryBuilder.ExtensionBinding> bindings
    ) {
        if (bindings.isEmpty()) {
            return Map.of();
        }
        Map<Namespace, List<RecipeApiRegistryBuilder.ExtensionBinding>> grouped = new LinkedHashMap<>();
        for (RecipeApiRegistryBuilder.ExtensionBinding binding : bindings) {
            switch (binding.targetKind()) {
                case requiredSystem -> {
                    RecipeSystem<?> system = systems.get(binding.targetId());
                    if (system == null) {
                        throw new IllegalArgumentException(
                            "Recipe system extension " + binding.extension().extensionId()
                                    + " targets missing system: " + binding.targetId()
                        );
                    }
                    verifyTypeCompatible(system, binding);
                    grouped.computeIfAbsent(system.systemId(), ignored -> new ArrayList<>()).add(binding);
                }
                case optionalSystem -> {
                    RecipeSystem<?> system = systems.get(binding.targetId());
                    if (system == null) {
                        continue;
                    }
                    verifyTypeCompatible(system, binding);
                    grouped.computeIfAbsent(system.systemId(), ignored -> new ArrayList<>()).add(binding);
                }
                case systemTag -> {
                    for (Map.Entry<Namespace, RecipeSystem<?>> entry : systems.entrySet()) {
                        Set<Namespace> sysTags = tagsBySystem.get(entry.getKey());
                        if (sysTags == null || !sysTags.contains(binding.targetId())) {
                            continue;
                        }
                        RecipeSystem<?> system = entry.getValue();
                        if (binding.recipeClass().isAssignableFrom(system.basicType())) {
                            grouped.computeIfAbsent(system.systemId(), ignored -> new ArrayList<>()).add(binding);
                        }
                    }
                }
            }
        }
        if (grouped.isEmpty()) {
            return Map.of();
        }
        Map<Namespace, CompiledExtensionPlan<?>> plans = new LinkedHashMap<>(grouped.size());
        for (Map.Entry<Namespace, List<RecipeApiRegistryBuilder.ExtensionBinding>> entry : grouped.entrySet()) {
            plans.put(entry.getKey(), compileGroup(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(plans);
    }

    private static void verifyTypeCompatible(
        RecipeSystem<?> system,
        RecipeApiRegistryBuilder.ExtensionBinding binding
    ) {
        if (!binding.recipeClass().isAssignableFrom(system.basicType())) {
            throw new IllegalArgumentException(
                "Recipe system extension " + binding.extension().extensionId()
                        + " expects recipe class " + binding.recipeClass().getName()
                        + " which is incompatible with system " + system.systemId()
                        + " basicType " + system.basicType().getName()
            );
        }
    }

    @SuppressWarnings("unchecked")
    private static <R> CompiledExtensionPlan<R> compileGroup(
        Namespace systemId,
        List<RecipeApiRegistryBuilder.ExtensionBinding> bindings
    ) {
        Map<Namespace, RecipeApiRegistryBuilder.ExtensionBinding> byId = new LinkedHashMap<>(bindings.size());
        for (RecipeApiRegistryBuilder.ExtensionBinding binding : bindings) {
            Namespace extId = binding.extension().extensionId();
            RecipeApiRegistryBuilder.ExtensionBinding prev = byId.putIfAbsent(extId, binding);
            if (prev != null) {
                throw new IllegalArgumentException(
                    "Duplicate recipe system extension id " + extId + " for system " + systemId
                );
            }
        }

        Map<Namespace, Set<Namespace>> edges = new HashMap<>(byId.size());
        Map<Namespace, Integer> indegree = new HashMap<>(byId.size());
        for (Namespace id : byId.keySet()) {
            edges.put(id, new HashSet<>());
            indegree.put(id, 0);
        }

        for (RecipeApiRegistryBuilder.ExtensionBinding binding : bindings) {
            Namespace id = binding.extension().extensionId();
            ExtensionOrder order = binding.extension().order();
            boolean strictDeps = binding.targetKind() == RecipeApiRegistryBuilder.TargetKind.requiredSystem;
            for (Namespace dep : order.after()) {
                if (!byId.containsKey(dep)) {
                    if (strictDeps) {
                        throw new IllegalArgumentException(
                            "Recipe system extension " + id + " for system " + systemId
                                    + " references missing dependency: " + dep
                        );
                    }
                    continue;
                }
                addEdge(dep, id, edges, indegree);
            }
            for (Namespace dependent : order.before()) {
                if (!byId.containsKey(dependent)) {
                    if (strictDeps) {
                        throw new IllegalArgumentException(
                            "Recipe system extension " + id + " for system " + systemId
                                    + " references missing dependency: " + dependent
                        );
                    }
                    continue;
                }
                addEdge(id, dependent, edges, indegree);
            }
        }

        Comparator<RecipeApiRegistryBuilder.ExtensionBinding> comparator = Comparator
                .comparingInt((RecipeApiRegistryBuilder.ExtensionBinding b) -> b.extension().order().order())
                .thenComparing(b -> b.extension().extensionId());
        PriorityQueue<RecipeApiRegistryBuilder.ExtensionBinding> queue = new PriorityQueue<>(comparator);
        for (RecipeApiRegistryBuilder.ExtensionBinding binding : bindings) {
            if (indegree.getOrDefault(binding.extension().extensionId(), 0) == 0) {
                queue.add(binding);
            }
        }

        List<RecipeSystemExtension<R>> sortedAll = new ArrayList<>(bindings.size());
        while (!queue.isEmpty()) {
            RecipeApiRegistryBuilder.ExtensionBinding current = queue.remove();
            Namespace curId = current.extension().extensionId();
            sortedAll.add((RecipeSystemExtension<R>) current.extension());
            for (Namespace target : edges.getOrDefault(curId, Set.of())) {
                int next = indegree.computeIfPresent(target, (ignored, v) -> v - 1);
                if (next == 0) {
                    queue.add(byId.get(target));
                }
            }
        }

        if (sortedAll.size() != bindings.size()) {
            throw new IllegalArgumentException("Recipe system extension dependency cycle for system: " + systemId);
        }

        List<RecipeSystemExtension<R>> parseOverrides = new ArrayList<>();
        List<RecipeSystemExtension<R>> fallbackParsers = new ArrayList<>();
        List<RecipeSystemExtension<R>> augmenters = new ArrayList<>();
        List<RecipeSystemExtension<R>> constraintProviders = new ArrayList<>();
        List<RecipeSystemExtension<R>> machinePolicies = new ArrayList<>();
        List<RecipeSystemExtension<R>> hintProviders = new ArrayList<>();
        List<RecipeSystemExtension<R>> recipeProviders = new ArrayList<>();

        for (RecipeSystemExtension<R> ext : sortedAll) {
            Set<ExtensionAspect> aspects = ext.aspects();
            if (aspects == null || aspects.isEmpty()) {
                continue;
            }
            if (aspects.contains(ExtensionAspect.parseOverride)) {
                if (ext.order().isFallback()) {
                    fallbackParsers.add(ext);
                } else {
                    parseOverrides.add(ext);
                }
            }
            if (aspects.contains(ExtensionAspect.projectionAugment)) {
                augmenters.add(ext);
            }
            if (aspects.contains(ExtensionAspect.recipeConstraint)) {
                constraintProviders.add(ext);
            }
            if (aspects.contains(ExtensionAspect.machinePolicy)) {
                machinePolicies.add(ext);
            }
            if (aspects.contains(ExtensionAspect.screeningHints)) {
                hintProviders.add(ext);
            }
            if (aspects.contains(ExtensionAspect.recipeProvider)) {
                recipeProviders.add(ext);
            }
        }

        return new CompiledExtensionPlan<>(
            List.copyOf(sortedAll),
            List.copyOf(parseOverrides),
            List.copyOf(fallbackParsers),
            List.copyOf(augmenters),
            List.copyOf(constraintProviders),
            List.copyOf(machinePolicies),
            List.copyOf(hintProviders),
            List.copyOf(recipeProviders)
        );
    }

    private static void addEdge(
        Namespace from,
        Namespace to,
        Map<Namespace, Set<Namespace>> edges,
        Map<Namespace, Integer> indegree
    ) {
        if (edges.computeIfAbsent(from, ignored -> new HashSet<>()).add(to)) {
            indegree.computeIfPresent(to, (ignored, v) -> v + 1);
        }
    }

    boolean isEmpty() {
        return all.isEmpty();
    }

    boolean hasRecipeProviders() {
        return !recipeProviders.isEmpty();
    }

    boolean hasMachinePolicies() {
        return !machinePolicies.isEmpty();
    }

    ResolveResult resolve(ResolveContext context, RecipeSystem<R> system, R recipe) {
        if (!system.claim(recipe).claimed()) {
            return ResolveResult.failed(ResolveError.unsupported);
        }
        ExtensionContext<R> extCtx = new ExtensionContext<>(system, context);

        // Phase 1A: Parse overrides (before system.resolveFallback)
        ResolveResult base = null;
        for (RecipeSystemExtension<R> ext : parseOverrides) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            ParseDecision decision = safeResolveOverride(ext, extCtx, recipe);
            if (decision instanceof ParseDecision.Resolved resolved) {
                base = ResolveResult.resolved(resolved.projection());
                break;
            }
            if (decision instanceof ParseDecision.Rejected rejected) {
                return ResolveResult.failed(rejected.error());
            }
        }

        // Phase 1B: System default parser
        if (base == null) {
            base = system.resolveFallback(context, recipe);
        }

        // Phase 1C: Fallback parsers (e.g. JEI layout fallback) when base failed
        if ((base == null || !base.resolved()) && !fallbackParsers.isEmpty()) {
            for (RecipeSystemExtension<R> ext : fallbackParsers) {
                if (!safeMatches(ext, system, recipe)) {
                    continue;
                }
                ParseDecision decision = safeResolveOverride(ext, extCtx, recipe);
                if (decision instanceof ParseDecision.Resolved resolved) {
                    base = ResolveResult.resolved(resolved.projection());
                    break;
                }
                if (decision instanceof ParseDecision.Rejected rejected) {
                    return ResolveResult.failed(rejected.error());
                }
            }
        }

        if (base == null || !base.resolved() || base.projection() == null) {
            return base == null ? ResolveResult.unsupported() : base;
        }

        // Phase 2: Incremental projection augmentation
        RecipeProjection projection = base.projection();
        for (RecipeSystemExtension<R> ext : augmenters) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            RecipeProjection next = safeAugment(ext, extCtx, recipe, projection);
            if (next != null) {
                projection = next;
            }
        }

        // Attach structured constraint descriptors when contributed by matching constraint extensions
        if (!constraintProviders.isEmpty()) {
            List<RecipeConstraintDescriptor> descriptors = constraintDescriptors(system, recipe);
            if (!descriptors.isEmpty()) {
                List<RecipeConstraintDescriptor> existing = projection.attributes().find(ProjectionKeys.constraintDescriptors);
                if (existing == null || existing.isEmpty()) {
                    projection = projection.withAttribute(ProjectionKeys.constraintDescriptors, descriptors);
                } else {
                    List<RecipeConstraintDescriptor> merged = new ArrayList<>(existing.size() + descriptors.size());
                    merged.addAll(existing);
                    for (RecipeConstraintDescriptor d : descriptors) {
                        if (!merged.contains(d)) {
                            merged.add(d);
                        }
                    }
                    projection = projection.withAttribute(ProjectionKeys.constraintDescriptors, List.copyOf(merged));
                }
            }
        }

        return ResolveResult.resolved(projection);
    }

    @Nullable
    RoutingRecipeView routingView(ResolveContext context, RecipeSystem<R> system, R recipe) {
        // Any matching augmenter requires full Phase 1 + Phase 2 projection resolution.
        for (RecipeSystemExtension<R> ext : augmenters) {
            if (safeMatches(ext, system, recipe)) {
                return null;
            }
        }
        // Any matching pre-fallback parse override owns the view (or forces full resolve if returning null).
        if (!parseOverrides.isEmpty()) {
            ExtensionContext<R> extCtx = null;
            for (RecipeSystemExtension<R> ext : parseOverrides) {
                if (!safeMatches(ext, system, recipe)) {
                    continue;
                }
                if (extCtx == null) {
                    extCtx = new ExtensionContext<>(system, context);
                }
                return safeRoutingViewOverride(ext, extCtx, recipe);
            }
        }
        return system.routingView(context, recipe);
    }

    RecipeConstraint<R> recipeConstraint(RecipeSystem<R> system, R recipe) {
        RecipeConstraint<R> base = system.getRecipeConstraint(recipe);
        if (constraintProviders.isEmpty()) {
            return base;
        }
        List<RecipeConstraint<R>> active = null;
        boolean replaced = false;
        for (RecipeSystemExtension<R> ext : constraintProviders) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            ConstraintContribution<R> contribution = safeRecipeConstraint(ext, system, recipe);
            if (contribution == null || contribution.constraint() == null) {
                continue;
            }
            if (active == null) {
                active = new ArrayList<>(2);
                if (base != null && base != RecipeConstraint.ingredientConstraint()) {
                    active.add(base);
                }
            }
            if (contribution.mode() == ConstraintContribution.Mode.replace) {
                active.clear();
                replaced = true;
            }
            active.add(contribution.constraint());
        }
        if (active == null) {
            return base;
        }
        if (active.isEmpty() && replaced) {
            return RecipeConstraint.ingredientConstraint();
        }
        return CompositeRecipeConstraint.of(active);
    }

    List<RecipeConstraintDescriptor> constraintDescriptors(RecipeSystem<R> system, R recipe) {
        if (constraintProviders.isEmpty()) {
            return List.of();
        }
        List<RecipeConstraintDescriptor> out = null;
        for (RecipeSystemExtension<R> ext : constraintProviders) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            ConstraintContribution<R> contribution = safeRecipeConstraint(ext, system, recipe);
            if (contribution == null || contribution.descriptors().isEmpty()) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<>(contribution.descriptors().size());
            }
            if (contribution.mode() == ConstraintContribution.Mode.replace) {
                out.clear();
            }
            for (RecipeConstraintDescriptor desc : contribution.descriptors()) {
                if (!out.contains(desc)) {
                    out.add(desc);
                }
            }
        }
        return out == null || out.isEmpty() ? List.of() : List.copyOf(out);
    }

    List<MachineEntry> machines(RecipeSystem<R> system, R recipe, List<MachineEntry> baseMachines) {
        if (machinePolicies.isEmpty()) {
            return baseMachines;
        }
        List<MachineEntry> current = baseMachines;
        boolean modified = false;
        for (RecipeSystemExtension<R> ext : machinePolicies) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            MachinePolicy policy = safeMachinePolicy(ext, system, recipe);
            if (policy == null || policy == MachinePolicy.identity) {
                continue;
            }
            current = safeApplyMachinePolicy(ext, system, recipe, policy, current);
            modified = true;
        }
        return modified ? MachinePolicy.sanitize(current) : baseMachines;
    }

    RecipeScreeningHints routingHints(RecipeSystem<R> system, R recipe) {
        RecipeScreeningHints base = system.routingHints(recipe);
        if (hintProviders.isEmpty()) {
            return base == null ? RecipeScreeningHints.empty() : base;
        }
        RecipeScreeningHints merged = base == null ? RecipeScreeningHints.empty() : base;
        for (RecipeSystemExtension<R> ext : hintProviders) {
            if (!safeMatches(ext, system, recipe)) {
                continue;
            }
            RecipeScreeningHints extra = safeScreeningHints(ext, system, recipe);
            if (extra != null && !extra.isEmpty()) {
                merged = merged.merge(extra);
            }
        }
        return merged;
    }

    RichIterable<R> allRecipes(RecipeSystem<R> system) {
        RichIterable<R> base = system.allRecipes();
        if (recipeProviders.isEmpty()) {
            return base;
        }
        MutableList<R> combined = Lists.mutable.empty();
        Set<ResourceLocation> seenIds = new HashSet<>();
        if (base != null) {
            for (R r : base) {
                if (r == null) {
                    continue;
                }
                combined.add(r);
                ResourceLocation id = safeRecipeId(system, r);
                if (id != null) {
                    seenIds.add(id);
                }
            }
        }
        for (RecipeSystemExtension<R> ext : recipeProviders) {
            Iterable<R> extras = safeAdditionalRecipes(ext, system);
            if (extras == null) {
                continue;
            }
            for (R extra : extras) {
                if (extra == null) {
                    continue;
                }
                ResourceLocation id = safeRecipeId(system, extra);
                if (id != null && !seenIds.add(id)) {
                    continue;
                }
                combined.add(extra);
            }
        }
        return combined.toImmutable();
    }

    List<RecipeSystemExtension<R>> matchingExtensions(RecipeSystem<R> system, R recipe) {
        if (all.isEmpty()) {
            return List.of();
        }
        List<RecipeSystemExtension<R>> matched = new ArrayList<>();
        for (RecipeSystemExtension<R> ext : all) {
            if (safeMatches(ext, system, recipe)) {
                matched.add(ext);
            }
        }
        return matched.isEmpty() ? List.of() : List.copyOf(matched);
    }

    private static <R> boolean safeMatches(RecipeSystemExtension<R> ext, RecipeSystem<R> system, R recipe) {
        try {
            return ext.matches(recipe);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, system, recipe, "matches", e);
            return false;
        }
    }

    private static <R> ParseDecision safeResolveOverride(
        RecipeSystemExtension<R> ext,
        ExtensionContext<R> ctx,
        R recipe
    ) {
        try {
            ParseDecision decision = ext.resolveOverride(ctx, recipe);
            return decision == null ? ParseDecision.pass() : decision;
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, ctx.system(), recipe, "resolveOverride", e);
            return ParseDecision.pass();
        }
    }

    private static <R> @Nullable RoutingRecipeView safeRoutingViewOverride(
        RecipeSystemExtension<R> ext,
        ExtensionContext<R> ctx,
        R recipe
    ) {
        try {
            return ext.routingViewOverride(ctx, recipe);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, ctx.system(), recipe, "routingViewOverride", e);
            return null;
        }
    }

    private static <R> @Nullable RecipeProjection safeAugment(
        RecipeSystemExtension<R> ext,
        ExtensionContext<R> ctx,
        R recipe,
        RecipeProjection current
    ) {
        try {
            return ext.augment(ctx, recipe, current);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, ctx.system(), recipe, "augment", e);
            return current;
        }
    }

    private static <R> @Nullable ConstraintContribution<R> safeRecipeConstraint(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system,
        R recipe
    ) {
        try {
            return ext.recipeConstraint(recipe);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, system, recipe, "recipeConstraint", e);
            return null;
        }
    }

    private static <R> @Nullable MachinePolicy safeMachinePolicy(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system,
        R recipe
    ) {
        try {
            return ext.machinePolicy(recipe);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, system, recipe, "machinePolicy", e);
            return null;
        }
    }

    private static <R> List<MachineEntry> safeApplyMachinePolicy(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system,
        R recipe,
        MachinePolicy policy,
        List<MachineEntry> current
    ) {
        try {
            List<MachineEntry> next = policy.apply(current);
            return next == null ? current : next;
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, system, recipe, "machinePolicy.apply", e);
            return current;
        }
    }

    private static <R> @Nullable RecipeScreeningHints safeScreeningHints(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system,
        R recipe
    ) {
        try {
            return ext.screeningHints(recipe);
        } catch (RuntimeException | LinkageError e) {
            logExtError(ext, system, recipe, "screeningHints", e);
            return null;
        }
    }

    private static <R> @Nullable Iterable<R> safeAdditionalRecipes(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system
    ) {
        try {
            return ext.additionalRecipes(system);
        } catch (RuntimeException | LinkageError e) {
            logger.warn(
                "Recipe extension {} failed during additionalRecipes on system {}: {}",
                ext.extensionId(),
                system.systemId(),
                e.toString()
            );
            return null;
        }
    }

    private static <R> @Nullable ResourceLocation safeRecipeId(RecipeSystem<R> system, R recipe) {
        try {
            return system.getId(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static <R> void logExtError(
        RecipeSystemExtension<R> ext,
        RecipeSystem<R> system,
        R recipe,
        String hook,
        Throwable error
    ) {
        logger.warn(
            "Recipe extension {} failed in {} on system {} recipe {}: {}",
            ext.extensionId(),
            hook,
            system.systemId(),
            safeRecipeId(system, recipe),
            error.toString()
        );
    }
}
