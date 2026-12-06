package dev.vfyjxf.cirrus.production.analytics;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateMetrics;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Unified Phase 1 pack-level audit report aggregating quotient compression, thermodynamics
 * (creation values + Per-SCC Farkas anomalies + salvage + mandatory breeders), and zero-hardcode
 * wormhole detection, with direct JSON serialization for UI panels and offline benchmarking.
 */
public record PackProductionAuditReport(
    MetadataAvailability metadataAvailability,
    long totalAnalysisMicros,
    QuotientAnalytics quotient,
    ThermodynamicsAnalytics thermodynamics,
    WormholeAnalytics wormholes
) {

    public static PackProductionAuditReport build(AnalyzedProductionModel model, int topLimit) {
        Objects.requireNonNull(model, "model");
        return new PackProductionAuditReport(
            model.universe().metadataAvailability(),
            model.totalAnalysisMicros(),
            QuotientAnalytics.from(model, topLimit),
            ThermodynamicsAnalytics.from(model, topLimit),
            WormholeAnalytics.from(model, topLimit)
        );
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("totalAnalysisMs", totalAnalysisMicros / 1_000.0);

        JsonObject meta = new JsonObject();
        meta.addProperty("hasDurations", metadataAvailability.hasDurations());
        meta.addProperty("hasEnergy", metadataAvailability.hasEnergy());
        meta.addProperty("hasChances", metadataAvailability.hasChances());
        meta.addProperty("hasExplicitContainerReturns", metadataAvailability.hasExplicitContainerReturns());
        meta.addProperty("hasWorldTruth", metadataAvailability.hasWorldTruth());
        root.add("metadataAvailability", meta);

        JsonObject q = new JsonObject();
        q.addProperty("rawResources", quotient.rawResourceCount());
        q.addProperty("quotientClasses", quotient.quotientClassCount());
        q.addProperty("multiMemberClasses", quotient.multiMemberClassCount());
        q.addProperty("rawRecipes", quotient.rawRecipeCount());
        q.addProperty("quotientRecipes", quotient.quotientRecipeCount());
        q.addProperty("internalConversions", quotient.internalConversionRecipeCount());
        q.addProperty("rawPools", quotient.rawPoolCount());
        q.addProperty("quotientPoolHubs", quotient.quotientPoolHubCount());
        q.addProperty("machineGatedPairsSkipped", quotient.machineGatedPairsSkipped());
        q.addProperty("ratioSpanPairsSkipped", quotient.ratioSpanPairsSkipped());
        q.addProperty("inconsistentRatioPairsSkipped", quotient.inconsistentRatioPairsSkipped());
        q.addProperty("elapsedMs", quotient.elapsedMicros() / 1_000.0);
        root.add("quotient", q);

        JsonObject th = new JsonObject();
        th.addProperty("settledClasses", thermodynamics.settledClassCount());
        th.addProperty("rootClasses", thermodynamics.rootClassCount());
        th.addProperty("nonTrivialSccs", thermodynamics.totalNonTrivialSccs());
        th.addProperty("closedSccsAnalyzed", thermodynamics.closedSccsAnalyzed());
        th.addProperty("lpSolvesExecuted", thermodynamics.lpSolvesExecuted());
        th.addProperty("lpFallbacks", thermodynamics.lpBudgetOrSizeFallbacks());
        th.addProperty("anomalies", thermodynamics.anomalyRecipeCount());
        th.addProperty("salvageRecipes", thermodynamics.salvageRecipeCount());
        th.addProperty("mandatoryBreederSccs", thermodynamics.mandatoryBreederSccCount());
        th.addProperty("multiCandSelfOverlaps", thermodynamics.multiCandSelfOverlapCount());
        th.addProperty("creationValueMs", thermodynamics.creationValueMicros() / 1_000.0);
        th.addProperty("conservationMs", thermodynamics.conservationMicros() / 1_000.0);
        JsonObject regObj = new JsonObject();
        for (Map.Entry<RecipeRegime, Integer> e : thermodynamics.regimeCounts().entrySet()) {
            regObj.addProperty(e.getKey().name(), e.getValue());
        }
        th.add("regimes", regObj);
        JsonArray anArr = new JsonArray();
        for (ThermodynamicsAnalytics.AnomalyEntry ae : thermodynamics.topAnomalies()) {
            JsonObject o = new JsonObject();
            o.addProperty("key", ae.recipeKey().shortString());
            o.addProperty("system", ae.systemId().toString());
            o.addProperty("sccClasses", ae.sccClassCount());
            o.addProperty("surplus", ae.dualSurplusBeforeCut());
            o.addProperty("reason", ae.reason());
            anArr.add(o);
        }
        th.add("topAnomalies", anArr);
        root.add("thermodynamics", th);

        JsonObject wh = new JsonObject();
        wh.addProperty("detectedCount", wormholes.detectedCount());
        wh.addProperty("evaluatedCount", wormholes.totalEvaluatedCount());
        wh.addProperty("wormholeRecipes", wormholes.totalWormholeRecipes());
        wh.addProperty("elapsedMs", wormholes.elapsedMicros() / 1_000.0);
        wh.add("detected", serializeCandidates(wormholes.detectedWormholes()));
        wh.add("topNonWormholes", serializeCandidates(wormholes.topNonWormholeCandidates()));
        root.add("wormholes", wh);

        return root;
    }

    private static JsonArray serializeCandidates(List<CandidateMetrics> list) {
        JsonArray arr = new JsonArray();
        for (CandidateMetrics c : list) {
            JsonObject o = new JsonObject();
            o.addProperty("kind", c.kind().name());
            o.addProperty("id", c.identifier());
            o.addProperty("recipes", c.recipeCount());
            o.addProperty("extOuts", c.externalOutputClassCount());
            o.addProperty("extOutNs", c.externalOutputNamespaceCount());
            o.addProperty("hOut", c.outputNamespaceEntropy());
            o.addProperty("hIn", c.rootBoundaryEntropy());
            o.addProperty("deltaH", c.rootEntropyGain());
            o.addProperty("nmi", c.namespaceNmi());
            o.addProperty("collapsedRatio", c.collapsedRootRatio());
            o.addProperty("fanOut", c.fanOutRatio());
            o.addProperty("bypassRatio", c.bypassRedundancyRatio());
            JsonArray samples = new JsonArray();
            for (ComponentStackKey k : c.sampleExternalOutputs()) {
                samples.add(k.displayId());
            }
            o.add("sampleOutputs", samples);
            arr.add(o);
        }
        return arr;
    }
}
