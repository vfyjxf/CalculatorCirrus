package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfileStore;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeUsePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.VanillaRecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.planning.adapter.DropReason;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.governance.ModpackGovernanceRegistry;
import dev.vfyjxf.cirrus.planning.normalize.JeiRecipeNormalizer;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.RichIterable;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class CirrusCatalogAdapter {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus PlannerBridge");
    private static final int jeiCircuitBreakerThreshold = 8;
    private static final int captureChunkSize = 256;
    private static final int parallelCaptureThreshold = 512;
    private static final int sharedCaptureWorkers = computeSharedWorkers();
    private static final ForkJoinPool sharedCapturePool = createSharedPool();

    private static int computeSharedWorkers() {
        int cpus = Runtime.getRuntime().availableProcessors();
        return cpus <= 1 ? 1 : Math.max(2, cpus - 1);
    }

    private static ForkJoinPool createSharedPool() {
        AtomicInteger ids = new AtomicInteger(1);
        ForkJoinPool.ForkJoinWorkerThreadFactory factory = pool -> {
            ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setName("cirrus-catalog-capture-" + ids.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ForkJoinPool(sharedCaptureWorkers, factory, null, false);
    }
    private static final Namespace recyclingRole = CirrusNamespaces.ofInternal("screening/role/recycling");

    public record RecipeContentSource(
        List<InputContent> inputs,
        List<OutputContent> outputs,
        Map<Integer, Integer> durabilityCosts
    ) {
        public RecipeContentSource(List<InputContent> inputs, List<OutputContent> outputs) {
            this(inputs, outputs, Map.of());
        }

        public RecipeContentSource {
            inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
            outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
            durabilityCosts = durabilityCosts == null || durabilityCosts.isEmpty()
                    ? Map.of()
                    : Map.copyOf(durabilityCosts);
        }
    }

    public record SystemSnapshot(RecipeSystem<?> system, List<MachineEntry> machines, Set<Namespace> systemTags) {
        public SystemSnapshot(RecipeSystem<?> system, List<MachineEntry> machines) {
            this(system, machines, Set.of());
        }

        public SystemSnapshot {
            Objects.requireNonNull(system, "system");
            machines = List.copyOf(Objects.requireNonNull(machines, "machines"));
            if (systemTags == null || systemTags.isEmpty()) {
                systemTags = Set.of();
            } else {
                TreeSet<Namespace> sorted = new TreeSet<>(Comparator.comparing(Namespace::toString));
                sorted.addAll(systemTags);
                systemTags = Collections.unmodifiableSet(sorted);
            }
        }
    }

    public record SystemCapturePlan(long attachEpoch, List<SystemSnapshot> systems) {}

    public record CaptureStats(
        int systemsVisited,
        int systemsFailed,
        int recipesVisited,
        int recipesKept,
        int recipesResolveFailed,
        int recipesExceptionFailed,
        int unresolvedOutputsRecorded,
        Map<DropReason, Integer> droppedByReason
    ) {}

    public record CapturedCatalog(
        long attachEpoch,
        RawRecipeCatalogSnapshot snapshot,
        SystemAdmissionPolicy policy,
        List<RecipeEntry<?>> entriesBySourceRef,
        CaptureStats stats
    ) {}

    private final ProjectionProfileStore profileStore;

    public CirrusCatalogAdapter() {
        this(ProjectionProfileStore.instance());
    }

    public CirrusCatalogAdapter(ProjectionProfileStore profileStore) {
        this.profileStore = Objects.requireNonNull(profileStore, "profileStore");
    }

    public ProjectionProfileStore profileStore() {
        return profileStore;
    }

    public SystemCapturePlan prepareCapturePlan() {
        long epoch = RecipeApiImpl.attachEpoch();
        RecipeApi api = RecipeApi.instance();
        List<SystemSnapshot> snapshots = new ArrayList<>();
        for (RecipeSystem<?> system : api.allSystems()) {
            List<MachineEntry> machines = extractSystemMachines(api, system);
            Set<Namespace> tags = extractSystemTags(api, system);
            snapshots.add(new SystemSnapshot(system, machines, tags));
        }
        return new SystemCapturePlan(epoch, List.copyOf(snapshots));
    }

    public Optional<CapturedCatalog> capture(SystemCapturePlan plan, long catalogVersion, BooleanSupplier cancelled) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(cancelled, "cancelled");
        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != plan.attachEpoch()) {
            return Optional.empty();
        }

        DefaultSystemAdmissionPolicy defaultPolicy = DefaultSystemAdmissionPolicy.defaults();

        int systemsVisited = 0;
        int systemsFailed = 0;
        List<CaptureChunkTask> tasks = new ArrayList<>();
        int totalQueuedRecipes = 0;

        for (SystemSnapshot sysSnap : plan.systems()) {
            if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != plan.attachEpoch()) {
                return Optional.empty();
            }
            systemsVisited++;
            RecipeSystem<?> rawSystem = sysSnap.system();
            Namespace systemId = rawSystem.systemId();
            String sourceKind = sourceKindOf(rawSystem);
            if (defaultPolicy.classify(systemId, sourceKind) == SystemAdmission.excludedDisplay
                    || sysSnap.systemTags().contains(RecipeSystemTags.displayOnly)
                    || sysSnap.systemTags().contains(RecipeSystemTags.mirrorDuplicate)) {
                continue;
            }

            RichIterable<?> allRecipes;
            try {
                RecipeApi api = RecipeApiImpl.instance();
                allRecipes = api != null ? allRecipesUnchecked(api, rawSystem) : rawSystem.allRecipes();
            } catch (RuntimeException | LinkageError e) {
                systemsFailed++;
                logger.warn("Failed enumerating recipes for system {}: {}", rawSystem.systemId(), e.toString());
                continue;
            }
            if (allRecipes == null) {
                continue;
            }

            boolean isJeiSystem = rawSystem instanceof JeiCategoryRecipeSystem<?>;
            boolean isVanillaSystem = rawSystem instanceof VanillaRecipeSystem<?>
                    && "minecraft".equals(rawSystem.systemId().root());
            ArrayList<Object> recipeList = new ArrayList<>();
            for (Object rawRecipe : allRecipes) {
                if (rawRecipe != null) {
                    recipeList.add(rawRecipe);
                }
            }
            if (recipeList.isEmpty()) {
                continue;
            }
            totalQueuedRecipes += recipeList.size();
            // Preserve exact per-system sequential JEI circuit-breaker semantics; chunk large non-JEI systems
            if (isJeiSystem || recipeList.size() < captureChunkSize * 2) {
                tasks.add(
                    new CaptureChunkTask(
                        rawSystem,
                        systemId,
                        sourceKind,
                        sysSnap.machines(),
                        sysSnap.systemTags(),
                        isJeiSystem,
                        isVanillaSystem,
                        recipeList,
                        0,
                        recipeList.size()
                    )
                );
            } else {
                for (int from = 0; from < recipeList.size(); from += captureChunkSize) {
                    int to = Math.min(recipeList.size(), from + captureChunkSize);
                    tasks.add(
                        new CaptureChunkTask(
                            rawSystem,
                            systemId,
                            sourceKind,
                            sysSnap.machines(),
                            sysSnap.systemTags(),
                            false,
                            isVanillaSystem,
                            recipeList,
                            from,
                            to
                        )
                    );
                }
            }
        }

        ProjectionPipeline pipeline = ProjectionPipeline.fromRegistry();
        ProjectionProfileStore.CompiledContexts projectionContexts = snapshotProjectionContexts(profileStore);
        CaptureChunkResult[] chunkResults = executeCaptureTasks(
            tasks,
            totalQueuedRecipes,
            plan.attachEpoch(),
            cancelled,
            pipeline,
            projectionContexts
        );
        if (chunkResults == null) {
            return Optional.empty();
        }

        int estimatedKept = Math.max(64, totalQueuedRecipes);
        List<RawRecipeRecord> records = new ArrayList<>(estimatedKept);
        List<RecipeEntry<?>> entriesByRef = new ArrayList<>(estimatedKept);
        Map<Long, RecipeUsePolicy> systemHintPolicies = new HashMap<>();
        Set<ComponentStackKey> unresolvedOutputs = new TreeSet<>();
        EnumMap<DropReason, Integer> drops = new EnumMap<>(DropReason.class);
        List<DeferredAdapted> deferredRecipes = null;

        int recipesVisited = 0;
        int recipesResolveFailed = 0;
        int recipesExceptionFailed = 0;

        for (CaptureChunkResult chunk : chunkResults) {
            if (chunk == null) {
                continue;
            }
            recipesVisited += chunk.recipesVisited;
            recipesResolveFailed += chunk.recipesResolveFailed;
            recipesExceptionFailed += chunk.recipesExceptionFailed;
            if (chunk.systemFailed) {
                systemsFailed++;
            }
            if (chunk.unresolvedOutputs != null) {
                unresolvedOutputs.addAll(chunk.unresolvedOutputs);
            }
            if (chunk.drops != null) {
                for (Map.Entry<DropReason, Integer> drop : chunk.drops.entrySet()) {
                    drops.merge(drop.getKey(), drop.getValue(), Integer::sum);
                }
            }
            if (chunk.deferred != null && !chunk.deferred.isEmpty()) {
                if (deferredRecipes == null) {
                    deferredRecipes = new ArrayList<>(chunk.deferred.size());
                }
                deferredRecipes.addAll(chunk.deferred);
            }
            for (KeptAdapted kept : chunk.kept) {
                long sourceRef = entriesByRef.size() + 1L;
                RawRecipeRecord r = kept.record;
                RawRecipeRecord finalized = new RawRecipeRecord(
                    r.systemId(),
                    r.sourceKind(),
                    r.explicitId(),
                    r.machines(),
                    r.inputs(),
                    r.outputs(),
                    r.recipeValues(),
                    sourceRef,
                    r.systemTags(),
                    r.canonicalTags(),
                    r.evidenceTier(),
                    r.structuralFidelity(),
                    r.semanticKey(),
                    r.hasOpaqueConstraint()
                );
                records.add(finalized);
                entriesByRef.add(kept.entry);
                if (kept.hintPolicy != null) {
                    systemHintPolicies.put(sourceRef, kept.hintPolicy);
                }
            }
        }

        // Pass 2: Simple-seeded incremental fixed-point finitization of non-enumerable ComplexContent
        // predicate recipes. Only pure-simple recipes + base/JEI resources seed U0; deferred complex
        // recipes only release their concrete outputs into U_{k+1} once ALL of their predicate slots
        // are satisfied, preventing dead complex recipes from polluting downstream predicates.
        if (deferredRecipes != null && !deferredRecipes.isEmpty()) {
            ConcreteStackIndex.Builder indexBuilder = ConcreteStackIndex.builder();
            for (CaptureChunkResult chunk : chunkResults) {
                if (chunk != null && chunk.observedStacks != null) {
                    indexBuilder.addAll(chunk.observedStacks);
                }
            }
            indexBuilder.addRegisteredResources();
            indexBuilder.addJeiRegisteredVariants();
            ConcreteStackIndex universe = indexBuilder.build();

            List<PredicateUniversePropagator.DeferredEntry<DeferredAdapted>> entries = new ArrayList<>(deferredRecipes.size());
            for (DeferredAdapted def : deferredRecipes) {
                List<InputContent> predInputs = new ArrayList<>(def.record.deferredInputs.size());
                for (DeferredInputPosition pos : def.record.deferredInputs) {
                    predInputs.add(pos.deferred.predicateInput());
                }
                entries.add(
                    new PredicateUniversePropagator.DeferredEntry<>(
                        def,
                        predInputs,
                        def.record.concreteOutputStacks
                    )
                );
            }
            PredicateUniversePropagator.propagate(universe, entries);

            // Final materialization pass on the converged fixed-point universe U*.
            for (DeferredAdapted def : deferredRecipes) {
                if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != plan.attachEpoch()) {
                    return Optional.empty();
                }
                long sourceRef = entriesByRef.size() + 1L;
                RawRecipeRecord resolved = resolveDeferredRecord(def.record, universe, sourceRef);
                if (resolved != null) {
                    records.add(resolved);
                    entriesByRef.add(def.entry);
                    if (def.hintPolicy != null) {
                        systemHintPolicies.put(sourceRef, def.hintPolicy);
                    }
                } else {
                    drops.merge(DropReason.complexSlot, 1, Integer::sum);
                }
            }
        }

        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != plan.attachEpoch()) {
            return Optional.empty();
        }

        // Stage J1-J4 universal JEI normalization, dual-layer canonical tagging, and SPI enrichers.
        JeiRecipeNormalizer.NormalizationResult normalized = JeiRecipeNormalizer.normalize(
            records,
            ModpackGovernanceRegistry.instance().activePatches(),
            PlanningExtensionRegistry.instance().recipeEnrichers()
        );
        List<RawRecipeRecord> finalRecords = normalized.normalizedRecords();

        SystemAdmissionPolicy policy = defaultPolicy.withSystemHintPolicies(systemHintPolicies);

        RawRecipeCatalogSnapshot snapshot = new RawRecipeCatalogSnapshot(catalogVersion, finalRecords, unresolvedOutputs);
        CaptureStats stats = new CaptureStats(
            systemsVisited,
            systemsFailed,
            recipesVisited,
            finalRecords.size(),
            recipesResolveFailed,
            recipesExceptionFailed,
            unresolvedOutputs.size(),
            Collections.unmodifiableMap(drops)
        );
        return Optional.of(
            new CapturedCatalog(plan.attachEpoch(), snapshot, policy, Collections.unmodifiableList(entriesByRef), stats)
        );
    }

    public static Map<CompiledRecipeKey, RecipeEntry<?>> buildRecipeIndex(
        CompiledRecipeGraph graph,
        List<RecipeEntry<?>> entriesBySourceRef
    ) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(entriesBySourceRef, "entriesBySourceRef");
        int count = graph.stats().compiledRecipes();
        Map<CompiledRecipeKey, RecipeEntry<?>> index = new HashMap<>((int) (count / 0.75) + 16);
        for (int cid = 0; cid < count; cid++) {
            long ref = graph.sourceRefOf(cid);
            if (ref <= 0L || ref > entriesBySourceRef.size()) {
                continue;
            }
            Optional<CompiledRecipe> recipeOpt = graph.recipeByCompactId(cid);
            if (recipeOpt.isPresent()) {
                index.put(recipeOpt.get().key(), entriesBySourceRef.get((int) (ref - 1L)));
            }
        }
        return Collections.unmodifiableMap(index);
    }

    public static Optional<RecipeContentSource> contentSource(RecipeEntry<?> entry) {
        return contentSource(entry, ProjectionProfileStore.instance());
    }

    public static Optional<RecipeContentSource> contentSource(
        RecipeEntry<?> entry,
        ProjectionProfileStore profileStore
    ) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(profileStore, "profileStore");
        ProjectionPipeline pipeline = ProjectionPipeline.fromRegistry();
        ProjectionProfileStore.CompiledContexts compiledContexts = snapshotProjectionContexts(profileStore);
        return extractContentSourceSafe(
            entry,
            entry.system() instanceof JeiCategoryRecipeSystem<?>,
            pipeline,
            compiledContexts
        );
    }

    private static ProjectionProfileStore.CompiledContexts snapshotProjectionContexts(
        ProjectionProfileStore store
    ) {
        List<ProjectionPlugin> plugins = new ArrayList<>();
        List<ProjectionContextOption<?>> options = new ArrayList<>();
        try {
            RecipeApi api = RecipeApiImpl.instance();
            if (api != null) {
                for (ProjectionPlugin p : api.projectionPlugins()) {
                    plugins.add(p);
                }
                for (ProjectionContextOption<?> o : api.projectionContextOptions()) {
                    options.add(o);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return store.snapshotContexts(plugins, options);
    }

    private static Optional<RecipeContentSource> extractContentSourceSafe(
        RecipeEntry<?> entry,
        boolean isJeiSystem,
        @Nullable ProjectionPipeline pipeline,
        ProjectionProfileStore.@Nullable CompiledContexts projectionContexts
    ) {
        try {
            return extractContentSourceOrThrow(entry, isJeiSystem, pipeline, projectionContexts);
        } catch (RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }

    private static @Nullable ResourceLocation safeEntryId(RecipeEntry<?> entry) {
        try {
            return entry.id();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Optional<RecipeContentSource> extractContentSourceOrThrow(
        RecipeEntry<?> entry,
        boolean isJeiSystem,
        @Nullable ProjectionPipeline pipeline,
        ProjectionProfileStore.@Nullable CompiledContexts projectionContexts
    ) {
        boolean hasExplicitProjectionBinding = projectionContexts != null
                && pipeline != null
                && !pipeline.isEmpty()
                && projectionContexts.hasExplicitBinding(entry.systemId(), safeEntryId(entry));

        if (!hasExplicitProjectionBinding) {
            RoutingRecipeView view = routingViewUnchecked(entry);
            if (view != null) {
                List<InputContent> inputs = toList(view.inputs());
                List<OutputContent> outputs = toList(view.outputs());
                Map<Integer, Integer> durabilityCosts = null;
                for (int i = 0; i < inputs.size(); i++) {
                    if (inputs.get(i) instanceof DurabilityContent durability && durability.durabilityCost() > 0) {
                        if (durabilityCosts == null) {
                            durabilityCosts = new HashMap<>(2);
                        }
                        durabilityCosts.put(i, durability.durabilityCost());
                    }
                }
                return Optional.of(new RecipeContentSource(inputs, outputs, durabilityCosts == null ? Map.of() : durabilityCosts));
            }
            if (isJeiSystem) {
                return Optional.empty();
            }
        }
        ResolveResult resolved = entry.resolveResult(ResolveContext.empty());
        if (resolved == null || !resolved.resolved()) {
            return Optional.empty();
        }
        RecipeProjection projection = resolved.projection();
        if (projection == null) {
            return Optional.empty();
        }
        if (pipeline != null && !pipeline.isEmpty()) {
            ExecutionContext evalCtx = projectionContexts != null
                    ? projectionContexts.contextFor(entry.systemId(), safeEntryId(entry))
                    : ProjectionProfileStore.instance().snapshotContexts(List.of(), List.of()).activeContext();
            ProjectionResult evaluated = pipeline.evaluate(evalCtx, projection);
            if (!evaluated.runnable()) {
                return Optional.empty();
            }
            projection = evaluated.projected();
        }
        List<InputContent> inputs = new ArrayList<>(projection.inputs().size());
        Map<Integer, Integer> durabilityCosts = null;
        int idx = 0;
        for (ProjectionSlot<InputContent> slot : projection.inputs()) {
            InputContent content = slot.content();
            inputs.add(content);
            Integer cost;
            if (content instanceof DurabilityContent durability) {
                cost = durability.durabilityCost();
            } else {
                cost = slot.attribute(ProjectionKeys.durabilityCost);
                if (cost == null && slot.tags().has(ProjectionKeys.Tags.durabilityTool)) {
                    cost = 1;
                }
            }
            if (cost != null && cost > 0) {
                if (durabilityCosts == null) {
                    durabilityCosts = new HashMap<>(2);
                }
                durabilityCosts.put(idx, cost);
            }
            idx++;
        }
        List<OutputContent> outputs = new ArrayList<>(projection.outputs().size());
        for (ProjectionSlot<OutputContent> slot : projection.outputs()) {
            outputs.add(slot.content());
        }
        return Optional
                .of(new RecipeContentSource(inputs, outputs, durabilityCosts == null ? Map.of() : durabilityCosts));
    }

    private static @Nullable RecipeUsePolicy extractRoutingHintPolicy(RecipeEntry<?> entry) {
        try {
            RecipeScreeningHints hints = routingHintsUnchecked(entry);
            if (hints == null || hints.isEmpty()) {
                return null;
            }
            RecipeUsePolicy policy = hints.usePolicy();
            if (policy == RecipeUsePolicy.disabledByDefault || policy == RecipeUsePolicy.lastResort) {
                return policy;
            }
            if (hints.roles().contains(recyclingRole)) {
                return RecipeUsePolicy.lastResort;
            }
            return policy == RecipeUsePolicy.normal ? null : policy;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static AdaptOutcome adaptEntry(
        RecipeEntry<?> entry,
        Namespace systemId,
        String sourceKind,
        List<MachineEntry> machines,
        Set<Namespace> systemTags,
        RecipeContentSource source,
        long sourceRef,
        @Nullable List<ContentStack<?, ?>> observedStacks
    ) {
        if (source.inputs().isEmpty() || source.outputs().isEmpty()) {
            return AdaptOutcome.dropped(DropReason.emptySlotLists);
        }
        List<RawIngredientSlot> inputs = new ArrayList<>(source.inputs().size());
        List<DeferredInputPosition> deferredInputs = null;
        List<RawOutputSlot> outputs = new ArrayList<>(source.outputs().size());
        List<RawOutputSlot> catalystReturns = null;
        Map<Namespace, Double> recipeValues = null;

        for (int i = 0; i < source.inputs().size(); i++) {
            InputContent in = source.inputs().get(i);
            if (observedStacks != null) {
                CirrusContentBridge.collectConcreteInputStacks(in, observedStacks::add);
            }
            int durCost = source.durabilityCosts().getOrDefault(i, 0);
            CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(in, durCost);
            if (mapped.dropReason() != null) {
                return AdaptOutcome.dropped(mapped.dropReason());
            }
            if (mapped.deferredPredicate() != null) {
                if (deferredInputs == null) {
                    deferredInputs = new ArrayList<>(2);
                }
                deferredInputs.add(new DeferredInputPosition(inputs.size(), mapped.deferredPredicate()));
                inputs.add(null);
            } else if (mapped.valueTypeId() != null) {
                if (recipeValues == null) {
                    recipeValues = new LinkedHashMap<>();
                }
                recipeValues.merge(mapped.valueTypeId(), mapped.valueAmount(), Double::sum);
            } else if (mapped.slot() != null) {
                inputs.add(mapped.slot());
                if (mapped.catalystReturnOutput() != null) {
                    if (catalystReturns == null) {
                        catalystReturns = new ArrayList<>(2);
                    }
                    catalystReturns.add(mapped.catalystReturnOutput());
                }
            }
        }

        if (inputs.isEmpty()) {
            return AdaptOutcome.dropped(DropReason.noInputAfterValues);
        }

        List<ContentStack<?, ?>> recipeOutputStacks = new ArrayList<>(source.outputs().size());
        for (OutputContent out : source.outputs()) {
            CirrusContentBridge.collectConcreteOutputStacks(out, recipeOutputStacks::add);
            CirrusContentBridge.OutputMapping mapped = CirrusContentBridge.mapOutput(out);
            if (mapped.dropReason() != null) {
                return AdaptOutcome.dropped(mapped.dropReason());
            }
            if (mapped.valueTypeId() == null && mapped.slot() != null) {
                outputs.add(mapped.slot());
            }
        }

        if (outputs.isEmpty()) {
            return AdaptOutcome.dropped(DropReason.noOutputAfterValues);
        }
        if (catalystReturns != null) {
            outputs.addAll(catalystReturns);
        }

        ResourceLocation rawId = null;
        try {
            rawId = entry.id();
        } catch (RuntimeException | LinkageError ignored) {}

        boolean opaqueConstraint = hasOpaqueRecipeConstraint(entry);
        RecipeEvidenceTier evidenceTier = "vanilla".equals(sourceKind) || "mod_native".equals(sourceKind)
                ? RecipeEvidenceTier.tierA
                : RecipeEvidenceTier.tierC;
        double initialFidelity = evidenceTier == RecipeEvidenceTier.tierA ? (opaqueConstraint ? 0.65 : 1.0) : 0.70;

        if (deferredInputs != null) {
            // Do NOT add deferred recipe outputs to simpleSeedStacks (observedStacks);
            // PredicateUniversePropagator will release them only once all predicate slots are satisfied.
            DeferredRecord deferred = new DeferredRecord(
                systemId,
                sourceKind,
                Optional.ofNullable(rawId),
                machines,
                inputs,
                deferredInputs,
                outputs,
                List.copyOf(recipeOutputStacks),
                recipeValues == null ? Map.of() : recipeValues,
                systemTags,
                evidenceTier,
                initialFidelity,
                opaqueConstraint
            );
            return AdaptOutcome.deferred(deferred);
        }

        if (observedStacks != null && !recipeOutputStacks.isEmpty()) {
            observedStacks.addAll(recipeOutputStacks);
        }

        RawRecipeRecord record = new RawRecipeRecord(
            systemId,
            sourceKind,
            Optional.ofNullable(rawId),
            machines,
            inputs,
            outputs,
            recipeValues == null ? Map.of() : recipeValues,
            sourceRef,
            systemTags,
            Set.of(),
            evidenceTier,
            initialFidelity,
            Optional.empty(),
            opaqueConstraint
        );
        return AdaptOutcome.kept(record);
    }

    private static @Nullable RawRecipeRecord resolveDeferredRecord(
        DeferredRecord deferred,
        ConcreteStackIndex universe,
        long sourceRef
    ) {
        List<RawIngredientSlot> resolvedInputs = new ArrayList<>(deferred.partialInputs);
        List<RawOutputSlot> resolvedOutputs = new ArrayList<>(deferred.outputs);
        for (DeferredInputPosition pos : deferred.deferredInputs) {
            CirrusContentBridge.InputMapping mapped = CirrusContentBridge.resolveDeferredPredicate(
                pos.deferred,
                universe
            );
            if (mapped.dropReason() != null || mapped.slot() == null) {
                return null;
            }
            resolvedInputs.set(pos.slotIndex, mapped.slot());
            if (mapped.catalystReturnOutput() != null) {
                resolvedOutputs.add(mapped.catalystReturnOutput());
            }
        }
        for (RawIngredientSlot slot : resolvedInputs) {
            if (slot == null) {
                return null;
            }
        }
        return new RawRecipeRecord(
            deferred.systemId,
            deferred.sourceKind,
            deferred.explicitId,
            deferred.machines,
            resolvedInputs,
            resolvedOutputs,
            deferred.recipeValues,
            sourceRef,
            deferred.systemTags,
            Set.of(),
            deferred.evidenceTier,
            deferred.initialFidelity,
            Optional.empty(),
            deferred.opaqueConstraint
        );
    }

    private static void recordVanillaUnresolvedOutput(Object rawRecipe, Set<ComponentStackKey> unresolvedOutputs) {
        if (!(rawRecipe instanceof RecipeHolder<?> holder)) {
            return;
        }
        try {
            ItemStack result = RecipeHelper.getOutput(holder.value());
            CirrusContentBridge.toKey(result).ifPresent(unresolvedOutputs::add);
        } catch (RuntimeException | LinkageError ignored) {}
    }

    private static List<MachineEntry> extractSystemMachines(RecipeApi api, RecipeSystem<?> system) {
        LinkedHashSet<MachineEntry> entries = new LinkedHashSet<>();
        try {
            MachineEntry convention = system.conventionMachine();
            if (convention != null && !convention.isEmpty()) {
                entries.add(convention);
            }
        } catch (RuntimeException | LinkageError ignored) {}
        try {
            Namespace systemId = system.systemId();
            for (MachineEntry entry : api.getMachines(systemId, true)) {
                if (entry != null && !entry.isEmpty()) {
                    entries.add(entry);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return entries.isEmpty() ? List.of() : List.copyOf(entries);
    }

    private static Set<Namespace> extractSystemTags(RecipeApi api, RecipeSystem<?> system) {
        TreeSet<Namespace> tags = new TreeSet<>(Comparator.comparing(Namespace::toString));
        try {
            api.getSystemTags(system.systemId()).forEach(ns -> {
                if (ns != null) {
                    tags.add(ns);
                }
            });
        } catch (RuntimeException | LinkageError ignored) {}
        if (system instanceof VanillaRecipeSystem<?> && "minecraft".equals(system.systemId().root())) {
            tags.add(RecipeSystemTags.vanilla);
        } else if (system instanceof JeiCategoryRecipeSystem<?> || "jei".equals(system.systemId().root())) {
            tags.add(RecipeSystemTags.jeiFallback);
        } else {
            tags.add(RecipeSystemTags.modNative);
        }
        return tags.isEmpty() ? Set.of() : Collections.unmodifiableSet(tags);
    }

    @SuppressWarnings("unchecked")
    private static <R> boolean hasOpaqueRecipeConstraint(RecipeEntry<R> entry) {
        try {
            RecipeConstraint<R> constraint = entry.constraint();
            if (constraint != null && constraint != RecipeConstraint.ingredientConstraint()) {
                return true;
            }
            for (RecipeConstraintDescriptor desc : entry.constraintDescriptors()) {
                if (desc.opaque()) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static String sourceKindOf(RecipeSystem<?> system) {
        if (system instanceof VanillaRecipeSystem<?> && "minecraft".equals(system.systemId().root())) {
            return "vanilla";
        }
        if (system instanceof JeiCategoryRecipeSystem<?>) {
            return "jei_fallback";
        }
        String id = system.systemId().toString();
        return id.startsWith("jei:") ? "jei_fallback" : "mod_native";
    }

    @SuppressWarnings("unchecked")
    private static <R> RecipeEntry<R> createEntryUnchecked(RecipeSystem<?> system, Object recipe) {
        return RecipeEntry.of((RecipeSystem<R>) system, (R) recipe);
    }

    @SuppressWarnings("unchecked")
    private static <R> RichIterable<R> allRecipesUnchecked(RecipeApi api, RecipeSystem<?> system) {
        return api.allRecipes((RecipeSystem<R>) system);
    }

    @SuppressWarnings("unchecked")
    private static <R> List<MachineEntry> resolveMachinesUnchecked(
        RecipeEntry<R> entry,
        List<MachineEntry> baseMachines
    ) {
        try {
            RecipeApi api = RecipeApiImpl.instance();
            return api != null ? api.machines(entry.system(), entry.recipe(), baseMachines) : baseMachines;
        } catch (RuntimeException | LinkageError ignored) {
            return baseMachines;
        }
    }

    private static <R> @Nullable RoutingRecipeView routingViewUnchecked(RecipeEntry<R> entry) {
        return entry.routingView(ResolveContext.empty());
    }

    private static <R> @Nullable RecipeScreeningHints routingHintsUnchecked(RecipeEntry<R> entry) {
        return entry.routingHints();
    }

    private static <T> List<T> toList(Iterable<? extends T> iterable) {
        if (iterable instanceof List<? extends T> list) {
            return List.copyOf(list);
        }
        List<T> out = new ArrayList<>();
        for (T elem : iterable) {
            out.add(elem);
        }
        return out;
    }

    private record DeferredInputPosition(int slotIndex, CirrusContentBridge.DeferredPredicateSlot deferred) {}

    private record DeferredRecord(
        Namespace systemId,
        String sourceKind,
        Optional<ResourceLocation> explicitId,
        List<MachineEntry> machines,
        List<RawIngredientSlot> partialInputs,
        List<DeferredInputPosition> deferredInputs,
        List<RawOutputSlot> outputs,
        List<ContentStack<?, ?>> concreteOutputStacks,
        Map<Namespace, Double> recipeValues,
        Set<Namespace> systemTags,
        RecipeEvidenceTier evidenceTier,
        double initialFidelity,
        boolean opaqueConstraint
    ) {}

    private record AdaptOutcome(
        @Nullable RawRecipeRecord record,
        @Nullable DeferredRecord deferred,
        @Nullable DropReason dropReason
    ) {
        static AdaptOutcome kept(RawRecipeRecord record) {
            return new AdaptOutcome(record, null, null);
        }

        static AdaptOutcome deferred(DeferredRecord deferred) {
            return new AdaptOutcome(null, deferred, null);
        }

        static AdaptOutcome dropped(DropReason reason) {
            return new AdaptOutcome(null, null, reason);
        }
    }

    private static CaptureChunkResult @Nullable [] executeCaptureTasks(
        List<CaptureChunkTask> tasks,
        int totalRecipes,
        long attachEpoch,
        BooleanSupplier cancelled,
        ProjectionPipeline pipeline,
        ProjectionProfileStore.CompiledContexts projectionContexts
    ) {
        if (tasks.isEmpty()) {
            return new CaptureChunkResult[0];
        }
        CaptureChunkResult[] results = new CaptureChunkResult[tasks.size()];
        int workers = Math.min(tasks.size(), sharedCaptureWorkers);
        if (totalRecipes < parallelCaptureThreshold || workers <= 1) {
            for (int i = 0; i < tasks.size(); i++) {
                if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                    return null;
                }
                CaptureChunkResult res = runCaptureChunk(tasks.get(i), attachEpoch, cancelled, pipeline, projectionContexts);
                if (res == null) {
                    return null;
                }
                results[i] = res;
            }
            return results;
        }
        AtomicInteger nextTask = new AtomicInteger();
        try {
            ArrayList<Future<Boolean>> futures = new ArrayList<>(workers);
            for (int w = 0; w < workers; w++) {
                futures.add(sharedCapturePool.submit(() -> {
                    while (true) {
                        int idx = nextTask.getAndIncrement();
                        if (idx >= tasks.size()) {
                            return true;
                        }
                        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                            return false;
                        }
                        CaptureChunkResult res = runCaptureChunk(tasks.get(idx), attachEpoch, cancelled, pipeline, projectionContexts);
                        if (res == null) {
                            return false;
                        }
                        results[idx] = res;
                    }
                }));
            }
            boolean allOk = true;
            for (Future<Boolean> future : futures) {
                if (!Boolean.TRUE.equals(future.get())) {
                    allOk = false;
                }
            }
            return allOk ? results : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed capturing recipe catalog in parallel", e.getCause());
        }
    }

    private static @Nullable CaptureChunkResult runCaptureChunk(
        CaptureChunkTask task,
        long attachEpoch,
        BooleanSupplier cancelled,
        ProjectionPipeline pipeline,
        ProjectionProfileStore.CompiledContexts projectionContexts
    ) {
        int count = task.to - task.from;
        ArrayList<KeptAdapted> kept = new ArrayList<>(Math.min(count, 256));
        ArrayList<DeferredAdapted> deferred = null;
        ArrayList<ContentStack<?, ?>> observedStacks = new ArrayList<>(Math.min(count * 2, 512));
        Set<ComponentStackKey> unresolvedOutputs = null;
        EnumMap<DropReason, Integer> drops = null;
        int recipesVisited = 0;
        int recipesResolveFailed = 0;
        int recipesExceptionFailed = 0;
        int sysSuccesses = 0;
        int consecutiveExceptions = 0;
        boolean systemFailed = false;

        for (int idx = task.from; idx < task.to; idx++) {
            if ((idx & 31) == 0 && (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch)) {
                return null;
            }
            Object rawRecipe = task.recipes.get(idx);
            recipesVisited++;
            try {
                RecipeEntry<?> entry = createEntryUnchecked(task.system, rawRecipe);
                Optional<RecipeContentSource> sourceOpt = extractContentSourceOrThrow(
                    entry,
                    task.isJeiSystem,
                    pipeline,
                    projectionContexts
                );
                if (sourceOpt.isEmpty()) {
                    recipesResolveFailed++;
                    if (task.isVanillaSystem) {
                        if (unresolvedOutputs == null) {
                            unresolvedOutputs = new TreeSet<>();
                        }
                        recordVanillaUnresolvedOutput(rawRecipe, unresolvedOutputs);
                    }
                    continue;
                }
                List<MachineEntry> effectiveMachines = resolveMachinesUnchecked(entry, task.machines);
                AdaptOutcome adapted = adaptEntry(
                    entry,
                    task.systemId,
                    task.sourceKind,
                    effectiveMachines,
                    task.systemTags,
                    sourceOpt.get(),
                    0L,
                    observedStacks
                );
                sysSuccesses++;
                consecutiveExceptions = 0;
                if (adapted.record != null) {
                    RecipeUsePolicy hintPolicy = extractRoutingHintPolicy(entry);
                    RecipeUsePolicy effectiveHint = (hintPolicy != null && hintPolicy != RecipeUsePolicy.normal)
                            ? hintPolicy
                            : null;
                    kept.add(new KeptAdapted(adapted.record, entry, effectiveHint));
                } else if (adapted.deferred != null) {
                    RecipeUsePolicy hintPolicy = extractRoutingHintPolicy(entry);
                    RecipeUsePolicy effectiveHint = (hintPolicy != null && hintPolicy != RecipeUsePolicy.normal)
                            ? hintPolicy
                            : null;
                    if (deferred == null) {
                        deferred = new ArrayList<>(4);
                    }
                    deferred.add(new DeferredAdapted(adapted.deferred, entry, effectiveHint));
                } else if (adapted.dropReason != null) {
                    if (drops == null) {
                        drops = new EnumMap<>(DropReason.class);
                    }
                    drops.merge(adapted.dropReason, 1, Integer::sum);
                }
            } catch (RuntimeException | LinkageError e) {
                recipesExceptionFailed++;
                consecutiveExceptions++;
                if (task.isJeiSystem && sysSuccesses == 0 && consecutiveExceptions >= jeiCircuitBreakerThreshold) {
                    systemFailed = true;
                    logger.warn(
                        "Circuit-breaking JEI recipe system {} after {} consecutive exceptions: {}",
                        task.systemId,
                        consecutiveExceptions,
                        e.toString()
                    );
                    break;
                }
            }
        }
        return new CaptureChunkResult(
            kept,
            deferred,
            observedStacks,
            unresolvedOutputs,
            drops,
            recipesVisited,
            recipesResolveFailed,
            recipesExceptionFailed,
            systemFailed
        );
    }

    private record CaptureChunkTask(
        RecipeSystem<?> system,
        Namespace systemId,
        String sourceKind,
        List<MachineEntry> machines,
        Set<Namespace> systemTags,
        boolean isJeiSystem,
        boolean isVanillaSystem,
        List<Object> recipes,
        int from,
        int to
    ) {}

    private record KeptAdapted(RawRecipeRecord record, RecipeEntry<?> entry, @Nullable RecipeUsePolicy hintPolicy) {}

    private record DeferredAdapted(
        DeferredRecord record,
        RecipeEntry<?> entry,
        @Nullable RecipeUsePolicy hintPolicy
    ) {}

    private record CaptureChunkResult(
        List<KeptAdapted> kept,
        @Nullable List<DeferredAdapted> deferred,
        @Nullable List<ContentStack<?, ?>> observedStacks,
        @Nullable Set<ComponentStackKey> unresolvedOutputs,
        @Nullable EnumMap<DropReason, Integer> drops,
        int recipesVisited,
        int recipesResolveFailed,
        int recipesExceptionFailed,
        boolean systemFailed
    ) {}
}
