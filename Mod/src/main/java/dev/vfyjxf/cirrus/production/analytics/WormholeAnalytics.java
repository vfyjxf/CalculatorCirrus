package dev.vfyjxf.cirrus.production.analytics;

import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateMetrics;

import java.util.List;
import java.util.Objects;

/**
 * First-class read-only analytics view over zero-hardcode wormhole infrastructure detection.
 */
public record WormholeAnalytics(
    int detectedCount,
    int totalEvaluatedCount,
    int totalWormholeRecipes,
    long elapsedMicros,
    List<CandidateMetrics> detectedWormholes,
    List<CandidateMetrics> topNonWormholeCandidates
) {

    public static WormholeAnalytics from(AnalyzedProductionModel model, int nonWormholeLimit) {
        Objects.requireNonNull(model, "model");
        WormholeSystemDetector.Result wh = model.wormholeAnalysis();
        int whRecipes = 0;
        for (int rid = 0; rid < model.quotientGraph().recipeCount(); rid++) {
            if (wh.isWormholeRecipe(rid)) {
                whRecipes++;
            }
        }
        List<CandidateMetrics> nonWh = wh.allEvaluatedCandidates().stream()
                .filter(c -> !c.detectedWormhole())
                .limit(Math.max(0, nonWormholeLimit))
                .toList();
        return new WormholeAnalytics(
            wh.detectedWormholes().size(),
            wh.allEvaluatedCandidates().size(),
            whRecipes,
            wh.elapsedMicros(),
            wh.detectedWormholes(),
            nonWh
        );
    }
}
