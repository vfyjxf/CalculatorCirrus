package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Unified immutable Phase 1 algebraic &amp; thermodynamic model of a {@link RecipeUniverse}.
 *
 * <p>Combines:
 * <ol>
 *     <li>{@link QuotientCompressor} — strictly hand-craftable integer-lattice quotient + bipartite pool hubs</li>
 *     <li>{@link CreationValueAnalyzer} — Knuth monotone hypergraph creation costs &amp; salvage classification</li>
 *     <li>{@link ConservationAnomalyAnalyzer} — Per-SCC exact Farkas bounded-flow dual anomaly cut &amp; breeder SCCs</li>
 *     <li>{@link WormholeSystemDetector} — zero-hardcode 4-criterion root-adjusted wormhole infrastructure detection</li>
 * </ol>
 * Every quotient recipe receives a single non-destructive {@link RecipeRegime} tag.
 */
public final class AnalyzedProductionModel {

    private final RecipeUniverse universe;
    private final QuotientGraph quotientGraph;
    private final CreationValueAnalyzer.Result creationValues;
    private final ConservationAnomalyAnalyzer.Result conservationAnalysis;
    private final WormholeSystemDetector.Result wormholeAnalysis;
    private final CompiledMappingCatalog mappingCatalog;
    private final RecipeRegime[] regimeByQuotientRecipe;
    private final Map<RecipeRegime, Integer> regimeCounts;
    private final long quotientMicros;
    private final long totalAnalysisMicros;

    private AnalyzedProductionModel(
        RecipeUniverse universe,
        QuotientGraph quotientGraph,
        CreationValueAnalyzer.Result creationValues,
        ConservationAnomalyAnalyzer.Result conservationAnalysis,
        WormholeSystemDetector.Result wormholeAnalysis,
        CompiledMappingCatalog mappingCatalog,
        RecipeRegime[] regimeByQuotientRecipe,
        Map<RecipeRegime, Integer> regimeCounts,
        long quotientMicros,
        long totalAnalysisMicros
    ) {
        this.universe = universe;
        this.quotientGraph = quotientGraph;
        this.creationValues = creationValues;
        this.conservationAnalysis = conservationAnalysis;
        this.wormholeAnalysis = wormholeAnalysis;
        this.mappingCatalog = mappingCatalog;
        this.regimeByQuotientRecipe = regimeByQuotientRecipe;
        this.regimeCounts = regimeCounts;
        this.quotientMicros = quotientMicros;
        this.totalAnalysisMicros = totalAnalysisMicros;
    }

    public static AnalyzedProductionModel analyze(RecipeUniverse universe) {
        Objects.requireNonNull(universe, "universe");
        long tStart = System.nanoTime();

        long tQ = System.nanoTime();
        QuotientGraph qg = new QuotientCompressor().compress(universe);
        long quotientMicros = (System.nanoTime() - tQ) / 1_000L;

        CreationValueAnalyzer.Result values = new CreationValueAnalyzer().analyze(qg);
        ConservationAnomalyAnalyzer.Result conservation = new ConservationAnomalyAnalyzer().analyze(qg, values);
        WormholeSystemDetector.Result wormholes = new WormholeSystemDetector().detect(qg, values, conservation);
        CompiledMappingCatalog mappingCatalog = new MappingRecipeCompiler().compile(universe, qg);

        int qRecCount = qg.recipeCount();
        RecipeRegime[] regimes = new RecipeRegime[qRecCount];
        EnumMap<RecipeRegime, Integer> counts = new EnumMap<>(RecipeRegime.class);
        for (RecipeRegime reg : RecipeRegime.values()) {
            counts.put(reg, 0);
        }

        for (int rid = 0; rid < qRecCount; rid++) {
            QuotientRecipe qr = qg.recipeOf(rid);
            RecipeOriginKind ok = qr.originKind();
            RecipeRegime regime;
            if (ok == RecipeOriginKind.displayOnly
                    || ok == RecipeOriginKind.emptyOutput
                    || ok == RecipeOriginKind.unsatisfiedPredicate) {
                regime = RecipeRegime.excludedNonCraftable;
            } else if (conservation.isAnomaly(rid)) {
                regime = RecipeRegime.thermodynamicAnomaly;
            } else if (wormholes.isWormholeRecipe(rid)) {
                regime = RecipeRegime.wormholeInfrastructure;
            } else if (values.isSalvageRecipe(rid)) {
                regime = RecipeRegime.stockOnlySalvage;
            } else if (ok == RecipeOriginKind.zeroInputGenerator || ok == RecipeOriginKind.catalystOnlyGenerator) {
                regime = RecipeRegime.generator;
            } else {
                regime = RecipeRegime.core;
            }
            regimes[rid] = regime;
            counts.merge(regime, 1, Integer::sum);
        }

        long totalMicros = (System.nanoTime() - tStart) / 1_000L;
        return new AnalyzedProductionModel(
            universe,
            qg,
            values,
            conservation,
            wormholes,
            mappingCatalog,
            regimes,
            Map.copyOf(counts),
            quotientMicros,
            totalMicros
        );
    }

    public RecipeUniverse universe() {
        return universe;
    }

    public QuotientGraph quotientGraph() {
        return quotientGraph;
    }

    public CreationValueAnalyzer.Result creationValues() {
        return creationValues;
    }

    public ConservationAnomalyAnalyzer.Result conservationAnalysis() {
        return conservationAnalysis;
    }

    public WormholeSystemDetector.Result wormholeAnalysis() {
        return wormholeAnalysis;
    }

    public CompiledMappingCatalog mappingCatalog() {
        return mappingCatalog;
    }

    public RecipeRegime regimeOf(int quotientRecipeId) {
        return regimeByQuotientRecipe[quotientRecipeId];
    }

    public Map<RecipeRegime, Integer> regimeCounts() {
        return regimeCounts;
    }

    public long quotientMicros() {
        return quotientMicros;
    }

    public long totalAnalysisMicros() {
        return totalAnalysisMicros;
    }
}
