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
import dev.vfyjxf.cirrus.planning.normalize.GovernanceOverlayApplier;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionEffects;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiRecipeLayoutResolver;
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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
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
            systemTags = (systemTags == null || systemTags.isEmpty())
                    ? Set.of()
                    : CompiledRecipe.internSystemTags(systemTags);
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

        long tCaptureStart = System.nanoTime();
        DefaultSystemAdmissionPolicy defaultPolicy = DefaultSystemAdmissionPolicy.defaults();
        ProjectionPipeline pipeline = ProjectionPipeline.fromRegistry();
        ProjectionProfileStore.CompiledContexts projectionContexts = snapshotProjectionContexts(profileStore);
        CirrusContentBridge.CaptureInterner interner = new CirrusContentBridge.CaptureInterner();

        int systemsVisited = 0;
        int systemsFailed = 0;
        List<CaptureChunkTask> tasks = new ArrayList<>();
        List<CaptureChunkResult> precomputedResults = new ArrayList<>();
        ObservedStackSink probeObservedSink = new ObservedStackSink();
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
            // Fast stratified structural skip for large zero-output JEI categories (e.g. 98k fuel/info recipes).
            if (rawSystem instanceof JeiCategoryRecipeSystem<?> jeiSystem
                    && JeiRecipeLayoutResolver.isStructurallyEmptyCategory(jeiSystem, recipeList)) {
                continue;
            }
            totalQueuedRecipes += recipeList.size();
            if (recipeList.size() < captureChunkSize * 2) {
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
            } else if (isJeiSystem) {
                // Probe head slice sequentially to preserve exact JEI circuit-breaker semantics,
                // then parallelize remaining chunks across all workers (critical for 100k-recipe JEI categories).
                int probeEnd = Math.min(recipeList.size(), jeiCircuitBreakerThreshold);
                CaptureChunkTask probeTask = new CaptureChunkTask(
                    rawSystem,
                    systemId,
                    sourceKind,
                    sysSnap.machines(),
                    sysSnap.systemTags(),
                    true,
                    isVanillaSystem,
                    recipeList,
                    0,
                    probeEnd
                );
                CaptureChunkResult probeRes = runCaptureChunk(
                    probeTask,
                    plan.attachEpoch(),
                    cancelled,
                    pipeline,
                    projectionContexts,
                    interner,
                    probeObservedSink
                );
                if (probeRes == null) {
                    return Optional.empty();
                }
                precomputedResults.add(probeRes);
                if (!probeRes.systemFailed) {
                    for (int from = probeEnd; from < recipeList.size(); from += captureChunkSize) {
                        int to = Math.min(recipeList.size(), from + captureChunkSize);
                        tasks.add(
                            new CaptureChunkTask(
                                rawSystem,
                                systemId,
                                sourceKind,
                                sysSnap.machines(),
                                sysSnap.systemTags(),
                                true,
                                isVanillaSystem,
                                recipeList,
                                from,
                                to
                            )
                        );
                    }
                }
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

        List<ObservedStackSink> workerSinks = Collections.synchronizedList(new ArrayList<>(sharedCaptureWorkers + 1));
        workerSinks.add(probeObservedSink);
        CaptureChunkResult[] parallelResults = executeCaptureTasks(
            tasks,
            totalQueuedRecipes,
            plan.attachEpoch(),
            cancelled,
            pipeline,
            projectionContexts,
            interner,
            workerSinks
        );
        if (parallelResults == null) {
            return Optional.empty();
        }
        List<CaptureChunkResult> allChunkResults = new ArrayList<>(precomputedResults.size() + parallelResults.length);
        allChunkResults.addAll(precomputedResults);
        Collections.addAll(allChunkResults, parallelResults);
        precomputedResults.clear();
        parallelResults = null;
        tasks.clear();
        long tPass1Done = System.nanoTime();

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

        for (CaptureChunkResult chunk : allChunkResults) {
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
                records.add(kept.record.materialize(sourceRef));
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
        long tPass2PropStart = System.nanoTime();
        long tPass2MatStart = tPass2PropStart;
        long tPass2Done = tPass2PropStart;
        int deferredCount = deferredRecipes == null ? 0 : deferredRecipes.size();
        int universeSize = 0;
        int propWaves = 0;
        if (deferredRecipes != null && !deferredRecipes.isEmpty()) {
            allChunkResults.clear();
            ConcreteStackIndex.Builder indexBuilder = ConcreteStackIndex.builder();
            for (ObservedStackSink sink : workerSinks) {
                sink.drainInto(indexBuilder);
            }
            workerSinks.clear();
            indexBuilder.addRegisteredResources();
            indexBuilder.addJeiRegisteredVariants();
            ConcreteStackIndex universe = indexBuilder.build();

            List<PredicateUniversePropagator.DeferredEntry<DeferredAdapted>> entries = new ArrayList<>(deferredRecipes.size());
            LinkedHashSet<InputContent> uniqueWave0Preds = new LinkedHashSet<>(deferredRecipes.size());
            for (DeferredAdapted def : deferredRecipes) {
                List<InputContent> predInputs = new ArrayList<>(def.record.deferredInputs.size());
                for (DeferredInputPosition pos : def.record.deferredInputs) {
                    InputContent pred = pos.deferred.predicateInput();
                    predInputs.add(pred);
                    uniqueWave0Preds.add(pred);
                }
                entries.add(
                    new PredicateUniversePropagator.DeferredEntry<>(
                        def,
                        predInputs,
                        def.record.concreteOutputStacks
                    )
                );
            }

            // Single-pass parallel Wave-0 candidate resolution: resolves all unique predicates across
            // all worker cores directly into interner. When Wave 0 adds zero new outputs (the 99% case:
            // waves == 1), materializeDeferredRecords hits the warm interner cache in O(1), eliminating
            // both single-threaded Wave-0 scanning AND the redundant second full-universe scan!
            if (!preResolveWave0Predicates(uniqueWave0Preds, universe, interner, plan.attachEpoch(), cancelled)) {
                return Optional.empty();
            }
            PredicateUniversePropagator.PropagationStats propStats = PredicateUniversePropagator.propagate(
                universe,
                entries,
                pred -> !interner.resolveCandidates(pred, universe).isEmpty()
            );
            if (propStats.addedOutputs() > 0) {
                // Universe grew during fixed-point propagation (waves > 1): clear Wave-0 cache so
                // materialization reflects all newly released concrete outputs on U*.
                interner.clearPredicateCandidates();
            }
            universeSize = universe.size();
            propWaves = propStats.waves();
            tPass2MatStart = System.nanoTime();

            // Final materialization pass on the converged fixed-point universe U*,
            // parallelized and sharing cached predicate candidate lists via interner.
            RawRecipeRecord[] resolvedArr = materializeDeferredRecords(
                deferredRecipes,
                universe,
                interner,
                plan.attachEpoch(),
                cancelled
            );
            if (resolvedArr == null) {
                return Optional.empty();
            }
            for (int i = 0; i < deferredRecipes.size(); i++) {
                RawRecipeRecord resolved = resolvedArr[i];
                if (resolved != null) {
                    DeferredAdapted def = deferredRecipes.get(i);
                    long sourceRef = entriesByRef.size() + 1L;
                    RawRecipeRecord finalized = new RawRecipeRecord(
                        resolved.systemId(),
                        resolved.sourceKind(),
                        resolved.explicitId(),
                        resolved.machines(),
                        resolved.inputs(),
                        resolved.outputs(),
                        resolved.recipeValues(),
                        sourceRef,
                        resolved.systemTags(),
                        resolved.canonicalTags(),
                        resolved.evidenceTier(),
                        resolved.structuralFidelity(),
                        resolved.semanticKey(),
                        resolved.hasOpaqueConstraint()
                    );
                    records.add(finalized);
                    entriesByRef.add(def.entry);
                    if (def.hintPolicy != null) {
                        systemHintPolicies.put(sourceRef, def.hintPolicy);
                    }
                } else {
                    drops.merge(DropReason.complexSlot, 1, Integer::sum);
                }
            }
            deferredRecipes.clear();
            tPass2Done = System.nanoTime();
        } else {
            allChunkResults.clear();
        }

        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != plan.attachEpoch()) {
            return Optional.empty();
        }

        // Apply explicit modpack governance patches & SPI enrichers (structural purification runs in Layer 1).
        long tNormStart = System.nanoTime();
        List<RawRecipeRecord> finalRecords = GovernanceOverlayApplier.apply(
            records,
            ModpackGovernanceRegistry.instance().activePatches(),
            PlanningExtensionRegistry.instance().recipeEnrichers()
        );
        records.clear();
        long tNormDone = System.nanoTime();

        logger.info(
            "Captured catalog: visited={}, kept={}, resolveFailed={}, deferred={}, universe={}, waves={} | pass1={}ms, propagate={}ms, materialize={}ms, normalize={}ms",
            recipesVisited,
            finalRecords.size(),
            recipesResolveFailed,
            deferredCount,
            universeSize,
            propWaves,
            (tPass1Done - tCaptureStart) / 1_000_000L,
            (tPass2MatStart - tPass2PropStart) / 1_000_000L,
            (tPass2Done - tPass2MatStart) / 1_000_000L,
            (tNormDone - tNormStart) / 1_000_000L
        );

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

    /**
     * Evaluates a single {@link RecipeEntry} through an explicit {@link ProjectionPipeline} and
     * {@link ExecutionContext} (used by headless/offline tests and custom planning contexts),
     * ensuring both {@link RoutingRecipeView} and full {@link RecipeProjection} recipes execute
     * the exact same projection effects.
     */
    public static Optional<RecipeContentSource> contentSource(
        RecipeEntry<?> entry,
        @Nullable ProjectionPipeline pipeline,
        ExecutionContext evalContext
    ) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(evalContext, "evalContext");
        try {
            return extractContentSourceWithContext(
                entry,
                entry.system() instanceof JeiCategoryRecipeSystem<?>,
                pipeline,
                evalContext,
                false
            );
        } catch (RuntimeException | LinkageError e) {
            return Optional.empty();
        }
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

        ExecutionContext evalCtx = projectionContexts != null
                ? projectionContexts.contextFor(entry.systemId(), safeEntryId(entry))
                : new ExecutionContext();

        return extractContentSourceWithContext(entry, isJeiSystem, pipeline, evalCtx, hasExplicitProjectionBinding);
    }

    private static Optional<RecipeContentSource> extractContentSourceWithContext(
        RecipeEntry<?> entry,
        boolean isJeiSystem,
        @Nullable ProjectionPipeline pipeline,
        ExecutionContext evalCtx,
        boolean forceFullResolve
    ) {
        ProjectionPipeline effectivePipeline = effectiveRoutingPipeline(pipeline, evalCtx);
        RecipeProjection projection = null;

        if (!forceFullResolve) {
            RoutingRecipeView view = routingViewUnchecked(entry);
            if (view != null) {
                List<InputContent> rawInputs = toList(view.inputs());
                List<OutputContent> rawOutputs = toList(view.outputs());
                if (effectivePipeline == null || effectivePipeline.isEmpty() || rawInputs.isEmpty() || rawOutputs.isEmpty()) {
                    return Optional.of(extractDirectContentSource(rawInputs, rawOutputs));
                }
                projection = RecipeProjection.create(entry, rawInputs, rawOutputs);
            } else if (isJeiSystem) {
                return Optional.empty();
            }
        }

        if (projection == null) {
            ResolveResult resolved = entry.resolveResult(ResolveContext.empty());
            if (resolved == null || !resolved.resolved()) {
                return Optional.empty();
            }
            projection = resolved.projection();
            if (projection == null) {
                return Optional.empty();
            }
        }

        if (effectivePipeline != null && !effectivePipeline.isEmpty()) {
            ProjectionResult evaluated = effectivePipeline.evaluate(evalCtx, projection);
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

    private static @Nullable ProjectionPipeline effectiveRoutingPipeline(
        @Nullable ProjectionPipeline pipeline,
        ExecutionContext evalCtx
    ) {
        if (pipeline == null || pipeline.isEmpty()) {
            return null;
        }
        if (!evalCtx.get(ProjectionKeys.autoApplyHighConfidenceHeuristics)) {
            return pipeline.without(BuiltinProjectionEffects.heuristicDiscoveryId);
        }
        return pipeline;
    }

    private static RecipeContentSource extractDirectContentSource(
        List<InputContent> inputs,
        List<OutputContent> outputs
    ) {
        Map<Integer, Integer> durabilityCosts = null;
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i) instanceof DurabilityContent durability && durability.durabilityCost() > 0) {
                if (durabilityCosts == null) {
                    durabilityCosts = new HashMap<>(2);
                }
                durabilityCosts.put(i, durability.durabilityCost());
            }
        }
        return new RecipeContentSource(inputs, outputs, durabilityCosts == null ? Map.of() : durabilityCosts);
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
        @Nullable ObservedStackSink observedStacks,
        CirrusContentBridge.@Nullable CaptureInterner interner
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
            CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(in, durCost, interner);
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

        List<ContentStack<?, ?>> deferredOutputStacks = deferredInputs != null
                ? new ArrayList<>(source.outputs().size())
                : null;
        for (OutputContent out : source.outputs()) {
            if (deferredOutputStacks != null) {
                CirrusContentBridge.collectConcreteOutputStacks(out, deferredOutputStacks::add);
            }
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
                List.copyOf(deferredOutputStacks),
                recipeValues == null ? Map.of() : recipeValues,
                systemTags,
                evidenceTier,
                initialFidelity,
                opaqueConstraint
            );
            return AdaptOutcome.deferred(deferred);
        }

        if (observedStacks != null) {
            for (OutputContent out : source.outputs()) {
                CirrusContentBridge.collectConcreteOutputStacks(out, observedStacks::add);
            }
        }

        PendingRecord record = new PendingRecord(
            systemId,
            sourceKind,
            Optional.ofNullable(rawId),
            machines,
            inputs,
            outputs,
            recipeValues == null ? Map.of() : recipeValues,
            systemTags,
            evidenceTier,
            initialFidelity,
            opaqueConstraint
        );
        return AdaptOutcome.kept(record);
    }

    private static boolean preResolveWave0Predicates(
        LinkedHashSet<InputContent> uniquePreds,
        ConcreteStackIndex universe,
        CirrusContentBridge.CaptureInterner interner,
        long attachEpoch,
        BooleanSupplier cancelled
    ) {
        int count = uniquePreds.size();
        if (count == 0) {
            return true;
        }
        ArrayList<InputContent> predList = new ArrayList<>(uniquePreds);
        if (count < 8 || sharedCaptureWorkers <= 1) {
            for (int i = 0; i < count; i++) {
                if ((i & 15) == 0 && (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch)) {
                    return false;
                }
                interner.resolveCandidates(predList.get(i), universe);
            }
            return true;
        }
        int workers = Math.min(sharedCaptureWorkers, count);
        AtomicInteger cursor = new AtomicInteger(0);
        try {
            ArrayList<Future<Boolean>> futures = new ArrayList<>(workers);
            for (int w = 0; w < workers; w++) {
                futures.add(sharedCapturePool.submit(() -> {
                    while (true) {
                        int idx = cursor.getAndIncrement();
                        if (idx >= count) {
                            return true;
                        }
                        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                            return false;
                        }
                        interner.resolveCandidates(predList.get(idx), universe);
                    }
                }));
            }
            boolean allOk = true;
            for (Future<Boolean> future : futures) {
                if (!Boolean.TRUE.equals(future.get())) {
                    allOk = false;
                }
            }
            return allOk;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed pre-resolving Wave-0 predicates in parallel", e.getCause());
        }
    }

    private static RawRecipeRecord @Nullable [] materializeDeferredRecords(
        List<DeferredAdapted> deferredRecipes,
        ConcreteStackIndex universe,
        CirrusContentBridge.CaptureInterner interner,
        long attachEpoch,
        BooleanSupplier cancelled
    ) {
        int count = deferredRecipes.size();
        RawRecipeRecord[] resolved = new RawRecipeRecord[count];
        if (count < 64 || sharedCaptureWorkers <= 1) {
            for (int i = 0; i < count; i++) {
                if ((i & 31) == 0 && (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch)) {
                    return null;
                }
                resolved[i] = resolveDeferredRecord(deferredRecipes.get(i).record, universe, interner, 0L);
            }
            return resolved;
        }
        int workers = Math.min(sharedCaptureWorkers, (count + 31) / 32);
        AtomicInteger cursor = new AtomicInteger(0);
        try {
            ArrayList<Future<Boolean>> futures = new ArrayList<>(workers);
            for (int w = 0; w < workers; w++) {
                futures.add(sharedCapturePool.submit(() -> {
                    while (true) {
                        int start = cursor.getAndAdd(32);
                        if (start >= count) {
                            return true;
                        }
                        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                            return false;
                        }
                        int end = Math.min(count, start + 32);
                        for (int i = start; i < end; i++) {
                            resolved[i] = resolveDeferredRecord(deferredRecipes.get(i).record, universe, interner, 0L);
                        }
                    }
                }));
            }
            boolean allOk = true;
            for (Future<Boolean> future : futures) {
                if (!Boolean.TRUE.equals(future.get())) {
                    allOk = false;
                }
            }
            return allOk ? resolved : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed materializing deferred recipes in parallel", e.getCause());
        }
    }

    private static @Nullable RawRecipeRecord resolveDeferredRecord(
        DeferredRecord deferred,
        ConcreteStackIndex universe,
        CirrusContentBridge.@Nullable CaptureInterner interner,
        long sourceRef
    ) {
        List<RawIngredientSlot> resolvedInputs = new ArrayList<>(deferred.partialInputs);
        List<RawOutputSlot> resolvedOutputs = new ArrayList<>(deferred.outputs);
        for (DeferredInputPosition pos : deferred.deferredInputs) {
            CirrusContentBridge.InputMapping mapped = CirrusContentBridge.resolveDeferredPredicate(
                pos.deferred,
                universe,
                interner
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
        TreeSet<Namespace> tags = new TreeSet<>();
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
        return CompiledRecipe.internSystemTags(tags);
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

    @SuppressWarnings("unchecked")
    private static <T> List<T> toList(Iterable<? extends T> iterable) {
        if (iterable instanceof List<? extends T> list) {
            return (List<T>) list;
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

    private record PendingRecord(
        Namespace systemId,
        String sourceKind,
        Optional<ResourceLocation> explicitId,
        List<MachineEntry> machines,
        List<RawIngredientSlot> inputs,
        List<RawOutputSlot> outputs,
        Map<Namespace, Double> recipeValues,
        Set<Namespace> systemTags,
        RecipeEvidenceTier evidenceTier,
        double initialFidelity,
        boolean opaqueConstraint
    ) {
        RawRecipeRecord materialize(long sourceRef) {
            return new RawRecipeRecord(
                systemId,
                sourceKind,
                explicitId,
                machines,
                inputs,
                outputs,
                recipeValues,
                sourceRef,
                systemTags,
                Set.of(),
                evidenceTier,
                initialFidelity,
                Optional.empty(),
                opaqueConstraint
            );
        }
    }

    private record AdaptOutcome(
        @Nullable PendingRecord record,
        @Nullable DeferredRecord deferred,
        @Nullable DropReason dropReason
    ) {
        static AdaptOutcome kept(PendingRecord record) {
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
        ProjectionProfileStore.CompiledContexts projectionContexts,
        CirrusContentBridge.CaptureInterner interner,
        List<ObservedStackSink> workerSinks
    ) {
        if (tasks.isEmpty()) {
            return new CaptureChunkResult[0];
        }
        CaptureChunkResult[] results = new CaptureChunkResult[tasks.size()];
        int workers = Math.min(tasks.size(), sharedCaptureWorkers);
        if (totalRecipes < parallelCaptureThreshold || workers <= 1) {
            ObservedStackSink localSink = new ObservedStackSink();
            workerSinks.add(localSink);
            for (int i = 0; i < tasks.size(); i++) {
                if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                    return null;
                }
                CaptureChunkResult res = runCaptureChunk(
                    tasks.get(i),
                    attachEpoch,
                    cancelled,
                    pipeline,
                    projectionContexts,
                    interner,
                    localSink
                );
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
                    ObservedStackSink localSink = new ObservedStackSink();
                    workerSinks.add(localSink);
                    while (true) {
                        int idx = nextTask.getAndIncrement();
                        if (idx >= tasks.size()) {
                            return true;
                        }
                        if (cancelled.getAsBoolean() || RecipeApiImpl.attachEpoch() != attachEpoch) {
                            return false;
                        }
                        CaptureChunkResult res = runCaptureChunk(
                            tasks.get(idx),
                            attachEpoch,
                            cancelled,
                            pipeline,
                            projectionContexts,
                            interner,
                            localSink
                        );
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

    private static final class ObservedStackSink {
        private final HashSet<ComponentStackKey> seen = new HashSet<>(1024);
        private final ArrayList<ComponentStackKey> keys = new ArrayList<>(1024);
        private final ArrayList<ContentStack<?, ?>> unique = new ArrayList<>(1024);

        void add(@Nullable ContentStack<?, ?> rawStack) {
            if (rawStack == null || rawStack.isEmpty()) {
                return;
            }
            ContentStack<?, ?> normalized = rawStack.amount() == 1L ? rawStack : rawStack.normalize();
            if (normalized.isEmpty()) {
                return;
            }
            ComponentStackKey key = normalized.componentKey();
            if (seen.add(key)) {
                keys.add(key);
                unique.add(normalized);
            }
        }

        void drainInto(ConcreteStackIndex.Builder indexBuilder) {
            for (int i = 0; i < unique.size(); i++) {
                indexBuilder.addNormalized(keys.get(i), unique.get(i));
            }
        }
    }

    private static @Nullable CaptureChunkResult runCaptureChunk(
        CaptureChunkTask task,
        long attachEpoch,
        BooleanSupplier cancelled,
        ProjectionPipeline pipeline,
        ProjectionProfileStore.CompiledContexts projectionContexts,
        CirrusContentBridge.CaptureInterner interner,
        ObservedStackSink observedStacks
    ) {
        int count = task.to - task.from;
        ArrayList<KeptAdapted> kept = new ArrayList<>(Math.min(count, 256));
        ArrayList<DeferredAdapted> deferred = null;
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
                    observedStacks,
                    interner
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

    private record KeptAdapted(PendingRecord record, RecipeEntry<?> entry, @Nullable RecipeUsePolicy hintPolicy) {}

    private record DeferredAdapted(
        DeferredRecord record,
        RecipeEntry<?> entry,
        @Nullable RecipeUsePolicy hintPolicy
    ) {}

    private record CaptureChunkResult(
        List<KeptAdapted> kept,
        @Nullable List<DeferredAdapted> deferred,
        @Nullable Set<ComponentStackKey> unresolvedOutputs,
        @Nullable EnumMap<DropReason, Integer> drops,
        int recipesVisited,
        int recipesResolveFailed,
        int recipesExceptionFailed,
        boolean systemFailed
    ) {}
}
