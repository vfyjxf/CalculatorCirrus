package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.runtime.MonteCarloWorldTruthSimulator;
import dev.vfyjxf.cirrus.production.runtime.RuntimeLootTruthExtractor;
import dev.vfyjxf.cirrus.production.runtime.RuntimeScanCollector;
import dev.vfyjxf.cirrus.production.runtime.RuntimeUniverseAdapter;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe runtime host holding the latest published {@link AnalyzedProductionModel},
 * shared world {@link ProductionBeliefStore}, and live scan/session helpers for UI and commands.
 */
public final class ProductionRuntimeHost {

    private static final ProductionRuntimeHost sharedInstance = new ProductionRuntimeHost();

    private final RuntimeUniverseAdapter universeAdapter = new RuntimeUniverseAdapter();
    private final RuntimeLootTruthExtractor lootTruthExtractor = new RuntimeLootTruthExtractor();
    private final MonteCarloWorldTruthSimulator monteCarloSimulator = new MonteCarloWorldTruthSimulator();
    private final RuntimeScanCollector scanCollector = new RuntimeScanCollector();
    private final ProductionBeliefStore sharedBeliefStore = new ProductionBeliefStore();
    private final AtomicReference<@Nullable AnalyzedProductionModel> publishedModel = new AtomicReference<>();
    private final AtomicReference<@Nullable ProductionAnalyticsHub> publishedAnalytics = new AtomicReference<>();
    private final AtomicReference<@Nullable MaterializedProductionPlan> latestPlan = new AtomicReference<>();

    public static ProductionRuntimeHost shared() {
        return sharedInstance;
    }

    public AnalyzedProductionModel publishFromCatalog(
        RawRecipeCatalogSnapshot catalogSnapshot,
        @Nullable MinecraftServer server
    ) {
        return publishFromCatalog(
            catalogSnapshot,
            server,
            Boolean.getBoolean("cirrus.worldTruth.monteCarlo")
        );
    }

    public AnalyzedProductionModel publishFromCatalog(
        RawRecipeCatalogSnapshot catalogSnapshot,
        @Nullable MinecraftServer server,
        boolean includeMonteCarloTruth
    ) {
        Objects.requireNonNull(catalogSnapshot, "catalogSnapshot");
        WorldTruthSnapshot truth = lootTruthExtractor.extract(server);
        if (includeMonteCarloTruth && server != null) {
            truth = monteCarloSimulator.simulateAndMerge(
                truth,
                server,
                MonteCarloWorldTruthSimulator.SimulationConfig.defaults
            );
        }
        // When a server is available, RuntimeLootTruthExtractor parses full CONFIGURED_FEATURE,
        // NOISE_SETTINGS/SurfaceRules, and recursive LootTable pools via NeoForge Access Transformers.
        boolean completeTruth = server != null && !truth.worldSources().isEmpty();
        RecipeUniverse universe = universeAdapter.adapt(catalogSnapshot, truth, completeTruth);
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        publishModel(model);
        return model;
    }

    public WorldTruthSnapshot extractWorldTruthWithMonteCarlo(
        @Nullable MinecraftServer server,
        MonteCarloWorldTruthSimulator.SimulationConfig config
    ) {
        WorldTruthSnapshot base = lootTruthExtractor.extract(server);
        return server != null ? monteCarloSimulator.simulateAndMerge(base, server, config) : base;
    }

    public AnalyzedProductionModel publishFromCatalog(
        RawRecipeCatalogSnapshot catalogSnapshot,
        WorldTruthSnapshot worldTruth
    ) {
        Objects.requireNonNull(catalogSnapshot, "catalogSnapshot");
        Objects.requireNonNull(worldTruth, "worldTruth");
        RecipeUniverse universe = universeAdapter.adapt(catalogSnapshot, worldTruth);
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        publishModel(model);
        return model;
    }

    public void publishModel(AnalyzedProductionModel model) {
        AnalyzedProductionModel nonNull = Objects.requireNonNull(model, "model");
        BeliefReachabilityIndex.warmModelTables(nonNull);
        publishedModel.set(nonNull);
        publishedAnalytics.set(new ProductionAnalyticsHub(nonNull));
    }

    public @Nullable AnalyzedProductionModel currentModel() {
        return publishedModel.get();
    }

    public @Nullable ProductionAnalyticsHub currentAnalyticsHub() {
        return publishedAnalytics.get();
    }

    public void recordLatestPlan(@Nullable MaterializedProductionPlan plan) {
        latestPlan.set(plan);
    }

    public @Nullable MaterializedProductionPlan latestPlan() {
        return latestPlan.get();
    }

    public ProductionBeliefStore sharedBeliefStore() {
        return sharedBeliefStore;
    }

    public RuntimeScanCollector scanCollector() {
        return scanCollector;
    }

    public @Nullable ProductionSession openSession() {
        AnalyzedProductionModel model = publishedModel.get();
        if (model == null) {
            return null;
        }
        return new ProductionSession(model, sharedBeliefStore, new PureJavaMipBackend());
    }

    public int scanNearbyAndStage(ProductionSession session, @Nullable Player player, int radiusBlocks) {
        Objects.requireNonNull(session, "session");
        var obs = scanCollector.collectAll(player, radiusBlocks);
        return session.scanObservations(obs).candidates().size();
    }
}
