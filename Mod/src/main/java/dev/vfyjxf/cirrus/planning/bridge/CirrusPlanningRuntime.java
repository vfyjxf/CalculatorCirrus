package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.service.PlanningService;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfileStore;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.LayeredHumanGuidanceStore;
import dev.vfyjxf.cirrus.planning.engine.CirrusPlanningEngine;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome;
import dev.vfyjxf.cirrus.planning.engine.PlanningQuery;
import dev.vfyjxf.cirrus.planning.governance.ModpackGovernanceRegistry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfileStore;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.runtime.UniverseCompiledGraphView;
import dev.vfyjxf.cirrus.production.session.ProductionPlanningService;
import dev.vfyjxf.cirrus.production.session.ProductionRuntimeHost;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class CirrusPlanningRuntime implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus PlannerRuntime");
    private static final AtomicReference<CirrusPlanningRuntime> shared = new AtomicReference<>();

    public record PublishedSnapshot(
        long version,
        long attachEpoch,
        CompiledRecipeGraph graph,
        PlanningService service,
        PlanningContextFactory contextFactory,
        List<RecipeEntry<?>> entriesBySourceRef,
        CirrusCatalogAdapter.CaptureStats captureStats,
        @Nullable PurifiedRecipeGraph purifiedGraph
    ) {
        public PublishedSnapshot(
            long version,
            long attachEpoch,
            CompiledRecipeGraph graph,
            PlanningService service,
            PlanningContextFactory contextFactory,
            List<RecipeEntry<?>> entriesBySourceRef,
            CirrusCatalogAdapter.CaptureStats captureStats
        ) {
            this(version, attachEpoch, graph, service, contextFactory, entriesBySourceRef, captureStats, null);
        }

        public Optional<RecipeEntry<?>> resolveEntry(CompiledRecipeKey key) {
            return ExecutionPlanBridge.resolveEntry(graph, key, entriesBySourceRef);
        }

        public Optional<CompiledRecipeKey> resolveRecipeKey(@Nullable RecipeEntry<?> entry) {
            return ExecutionPlanBridge.resolveRecipeKey(graph, entry, entriesBySourceRef);
        }
    }

    private final CirrusCatalogAdapter catalogAdapter;
    private final RecipeGraphPurifier graphPurifier;
    private final WorldPlanningProfileStore detachedProfileStore;
    private final CostMetadataProvider costMetadata;
    private final LayeredHumanGuidanceStore guidanceStore;
    private final Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener;
    private final ExecutorService executor;
    private final Runnable unsubscribeProjectionProfiles;

    private final AtomicReference<PublishedSnapshot> published = new AtomicReference<>();
    private final AtomicReference<@Nullable LazyLegacyPurifiedState> lazyLegacyPurified = new AtomicReference<>();
    private final AtomicLong generation = new AtomicLong(0L);

    private static final class LazyLegacyPurifiedState {
        private final long version;
        private final RawRecipeCatalogSnapshot rawCatalog;
        private final SystemAdmissionPolicy policy;
        private volatile @Nullable PurifiedRecipeGraph computed;

        private LazyLegacyPurifiedState(
            long version,
            RawRecipeCatalogSnapshot rawCatalog,
            SystemAdmissionPolicy policy
        ) {
            this.version = version;
            this.rawCatalog = rawCatalog;
            this.policy = policy;
        }
    }
    private final AtomicLong publishedVersionCounter = new AtomicLong(0L);
    private final AtomicBoolean compiling = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public CirrusPlanningRuntime() {
        this(DefaultCostMetadataProvider.instance);
    }

    public CirrusPlanningRuntime(CostMetadataProvider costMetadata) {
        this.catalogAdapter = new CirrusCatalogAdapter();
        this.graphPurifier = RecipeGraphPurifier.defaults();
        this.detachedProfileStore = WorldPlanningProfileStore.createDetached();
        this.costMetadata = Objects.requireNonNull(costMetadata, "costMetadata");
        this.guidanceStore = new LayeredHumanGuidanceStore(
            rule -> WorldFacilityRegistry.installed().ifPresent(reg -> reg.worldSaveListener().accept(rule)),
            ruleId -> WorldFacilityRegistry.installed().ifPresent(reg -> reg.removeWorldSaveRule(ruleId))
        );
        this.machinePersistenceListener = fb -> WorldFacilityRegistry.installed()
                .ifPresent(reg -> reg.machinePersistenceListener().accept(fb));
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "cirrus-planner-compiler");
            t.setDaemon(true);
            return t;
        });
        this.unsubscribeProjectionProfiles = ProjectionProfileStore.instance().addChangeListener(() -> {
            if (!closed.get() && published.get() != null) {
                reloadFromRuntimeAsync();
            }
        });
    }

    public static CirrusPlanningRuntime sharedOrCreate() {
        CirrusPlanningRuntime existing = shared.get();
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        CirrusPlanningRuntime created = new CirrusPlanningRuntime();
        if (shared.compareAndSet(existing, created)) {
            ModpackGovernanceRegistry.instance().applyRulesTo(created.guidanceStore);
            WorldFacilityRegistry.installed().ifPresent(reg -> reg.applyRulesTo(created.guidanceStore));
            return created;
        }
        created.close();
        CirrusPlanningRuntime winner = shared.get();
        return winner != null ? winner : sharedOrCreate();
    }

    public static Optional<CirrusPlanningRuntime> shared() {
        CirrusPlanningRuntime existing = shared.get();
        return (existing == null || existing.isClosed()) ? Optional.empty() : Optional.of(existing);
    }

    public static @Nullable CirrusPlanningRuntime sharedIfCreated() {
        CirrusPlanningRuntime existing = shared.get();
        return (existing == null || existing.isClosed()) ? null : existing;
    }

    public static void closeShared() {
        CirrusPlanningRuntime existing = shared.getAndSet(null);
        if (existing != null) {
            existing.close();
        }
    }

    public HumanGuidanceStore guidanceStore() {
        return guidanceStore;
    }

    public long publishedVersion() {
        PublishedSnapshot snap = published.get();
        return snap == null ? 0L : snap.version();
    }

    public Optional<PublishedSnapshot> currentSnapshot() {
        return Optional.ofNullable(published.get());
    }

    public Optional<CompiledRecipeGraph> currentGraph() {
        PublishedSnapshot snap = published.get();
        return snap == null ? Optional.empty() : Optional.of(snap.graph());
    }

    public Optional<PurifiedRecipeGraph> currentPurifiedGraph() {
        PublishedSnapshot snap = published.get();
        if (snap == null) {
            return Optional.empty();
        }
        if (snap.purifiedGraph() != null) {
            return Optional.of(snap.purifiedGraph());
        }
        LazyLegacyPurifiedState state = lazyLegacyPurified.get();
        if (state == null || state.version != snap.version()) {
            return Optional.empty();
        }
        PurifiedRecipeGraph cached = state.computed;
        if (cached != null) {
            return Optional.of(cached);
        }
        synchronized (state) {
            cached = state.computed;
            if (cached == null) {
                RawRecipeGraph layer0 = RawRecipeGraph.fromCatalog(state.rawCatalog, state.policy);
                cached = graphPurifier.run(layer0);
                state.computed = cached;
            }
            return Optional.of(cached);
        }
    }

    public WorldPlanningProfileStore activeProfileStore() {
        return WorldPlanningProfileStore.mounted().orElse(detachedProfileStore);
    }

    public Optional<PlanOutcome> plan(PlanningQuery query, @Nullable Player player) {
        Objects.requireNonNull(query, "query");
        Optional<PurifiedRecipeGraph> purified = currentPurifiedGraph();
        if (purified.isEmpty()) {
            return Optional.empty();
        }
        WorldPlanningProfile profile = activeProfileStore().activeProfile();
        PlanningInventoryView inventory = PlanningInventoryView.captureFromStorageApi(player);
        return Optional.of(CirrusPlanningEngine.instance().plan(purified.get(), profile, inventory, query));
    }

    public WorldPlanningProfile applyDecisionWriteback(DecisionFork.DecisionWriteback writeback) {
        Objects.requireNonNull(writeback, "writeback");
        WorldPlanningProfileStore store = activeProfileStore();
        WorldPlanningProfile updated = writeback.applyTo(store.activeProfile());
        store.putProfile(updated);
        return updated;
    }

    public Optional<PlanningService> currentService() {
        PublishedSnapshot snap = published.get();
        return snap == null ? Optional.empty() : Optional.of(snap.service());
    }

    public Optional<PlanningContextFactory> contextFactory() {
        PublishedSnapshot snap = published.get();
        return snap == null ? Optional.empty() : Optional.of(snap.contextFactory());
    }

    public Optional<RecipeEntry<?>> resolveRecipeEntry(CompiledRecipeKey key) {
        PublishedSnapshot snap = published.get();
        return snap == null ? Optional.empty() : snap.resolveEntry(key);
    }

    public Optional<CompiledRecipeKey> resolveRecipeKey(@Nullable RecipeEntry<?> entry) {
        PublishedSnapshot snap = published.get();
        return snap == null ? Optional.empty() : snap.resolveRecipeKey(entry);
    }

    public boolean isClosed() {
        return closed.get();
    }

    public boolean isCompiling() {
        return compiling.get();
    }

    public CompletableFuture<Optional<PublishedSnapshot>> reloadFromRuntimeAsync() {
        if (closed.get()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        CirrusCatalogAdapter.SystemCapturePlan plan;
        try {
            plan = catalogAdapter.prepareCapturePlan();
        } catch (RuntimeException | LinkageError ex) {
            logger.warn("Skipping planner reload because RecipeApi is not ready: {}", ex.toString());
            return CompletableFuture.completedFuture(Optional.empty());
        }

        long gen = generation.incrementAndGet();
        compiling.set(true);
        CompletableFuture<Optional<PublishedSnapshot>> future = new CompletableFuture<>();
        try {
            executor.execute(() -> runCompileTask(gen, plan, future));
        } catch (RuntimeException rejected) {
            if (generation.get() == gen) {
                compiling.set(false);
            }
            future.complete(Optional.empty());
        }
        return future;
    }

    private void runCompileTask(
        long gen,
        CirrusCatalogAdapter.SystemCapturePlan plan,
        CompletableFuture<Optional<PublishedSnapshot>> future
    ) {
        try {
            if (isSuperseded(gen, plan.attachEpoch())) {
                future.complete(Optional.empty());
                return;
            }
            long t0 = System.nanoTime();
            long nextCatalogVersion = publishedVersionCounter.get() + 1L;
            Optional<CirrusCatalogAdapter.CapturedCatalog> capturedOpt = catalogAdapter
                    .capture(plan, nextCatalogVersion, () -> isSuperseded(gen, plan.attachEpoch()));
            if (capturedOpt.isEmpty() || isSuperseded(gen, plan.attachEpoch())) {
                future.complete(Optional.empty());
                return;
            }
            CirrusCatalogAdapter.CapturedCatalog captured = capturedOpt.get();
            long tCaptureDone = System.nanoTime();
            if (isSuperseded(gen, plan.attachEpoch())) {
                future.complete(Optional.empty());
                return;
            }
            long version = publishedVersionCounter.incrementAndGet();
            ProductionRuntimeHost productionHost = ProductionRuntimeHost.shared();
            MinecraftServer activeServer = safeCurrentServer();
            AnalyzedProductionModel productionModel = productionHost.publishFromCatalog(
                captured.snapshot(),
                activeServer
            );
            long tModelDone = System.nanoTime();
            CompiledRecipeGraph graph = UniverseCompiledGraphView.of(productionModel, captured.policy());
            long tViewDone = System.nanoTime();
            PlanningService service = new ProductionPlanningService(
                productionModel,
                productionHost.sharedBeliefStore(),
                graph
            );
            logger.info(
                "Published Production v2 model: resources={}->{} classes, recipes={}->{}, worldTruth={} (complete={}), wormholes={}, anomalies={}",
                productionModel.universe().resourceCount(),
                productionModel.quotientGraph().classCount(),
                productionModel.universe().recipeCount(),
                productionModel.quotientGraph().recipeCount(),
                productionModel.universe().worldTruth().worldSources().size(),
                productionModel.universe().metadataAvailability().hasWorldTruth(),
                productionModel.wormholeAnalysis().detectedWormholes().size(),
                productionModel.conservationAnalysis().findings().size()
            );
            PlanningContextFactory factory = new PlanningContextFactory(graph);
            PublishedSnapshot snapshot = new PublishedSnapshot(
                version,
                captured.attachEpoch(),
                graph,
                service,
                factory,
                captured.entriesBySourceRef(),
                captured.stats(),
                null
            );
            if (isSuperseded(gen, plan.attachEpoch())) {
                future.complete(Optional.empty());
                return;
            }
            // Legacy Layer0/Layer1 PurifiedRecipeGraph is now built lazily ONLY if legacy callers invoke
            // currentPurifiedGraph(), eliminating ~24s of dead startup work on large modpacks.
            lazyLegacyPurified.set(new LazyLegacyPurifiedState(version, captured.snapshot(), captured.policy()));
            published.set(snapshot);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            long captureMs = (tCaptureDone - t0) / 1_000_000L;
            long modelMs = (tModelDone - tCaptureDone) / 1_000_000L;
            long viewMs = (tViewDone - tModelDone) / 1_000_000L;
            logger.info(
                "Published Production v2 planner graph v{} in {} ms (capture={} ms, model={} ms [quotient={} ms, analyze={} ms], view={} ms, recipes={}->{})",
                version,
                elapsedMs,
                captureMs,
                modelMs,
                productionModel.quotientMicros() / 1_000L,
                productionModel.totalAnalysisMicros() / 1_000L,
                viewMs,
                productionModel.universe().recipeCount(),
                productionModel.quotientGraph().recipeCount()
            );
            future.complete(Optional.of(snapshot));
        } catch (Throwable t) {
            logger.error("Background planner graph compilation failed", t);
            future.complete(Optional.empty());
        } finally {
            if (generation.get() == gen) {
                compiling.set(false);
            }
        }
    }

    private static @Nullable MinecraftServer safeCurrentServer() {
        try {
            return ServerLifecycleHooks.getCurrentServer();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private boolean isSuperseded(long gen, long expectedEpoch) {
        return closed.get() || generation.get() != gen || RecipeApiImpl.attachEpoch() != expectedEpoch;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        unsubscribeProjectionProfiles.run();
        generation.incrementAndGet();
        published.set(null);
        // Non-blocking shutdown so game lifecycle unload never stalls the main thread.
        executor.shutdownNow();
    }
}
