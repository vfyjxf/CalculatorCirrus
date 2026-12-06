package dev.vfyjxf.cirrus.production.analytics;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * First-class read-only analytics view over algebraic quotient compression.
 */
public record QuotientAnalytics(
    int rawResourceCount,
    int quotientClassCount,
    int multiMemberClassCount,
    int rawRecipeCount,
    int quotientRecipeCount,
    int internalConversionRecipeCount,
    int rawPoolCount,
    int quotientPoolHubCount,
    int machineGatedPairsSkipped,
    int ratioSpanPairsSkipped,
    int inconsistentRatioPairsSkipped,
    long elapsedMicros,
    List<MergedClassSummary> topMergedClasses
) {

    public record MergedClassSummary(
        int classId,
        ComponentStackKey canonicalResource,
        int memberCount,
        long maxMultiplierSpan,
        List<String> memberSamples
    ) {}

    public static QuotientAnalytics from(AnalyzedProductionModel model, int topClassLimit) {
        Objects.requireNonNull(model, "model");
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse u = model.universe();

        List<QuotientClass> multi = new ArrayList<>();
        for (QuotientClass qc : qg.classes()) {
            if (qc.memberCount() >= 2) {
                multi.add(qc);
            }
        }
        multi.sort(
            Comparator.<QuotientClass>comparingInt(QuotientClass::memberCount).reversed()
                    .thenComparing(Comparator.comparingLong(QuotientClass::maxMultiplierSpan).reversed())
                    .thenComparingInt(QuotientClass::classId)
        );

        int limit = Math.min(Math.max(0, topClassLimit), multi.size());
        List<MergedClassSummary> top = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            QuotientClass qc = multi.get(i);
            int[] mems = qc.memberResourceIdsUnsafe();
            long[] mults = qc.memberLatticeMultipliersUnsafe();
            List<String> samples = new ArrayList<>(Math.min(8, mems.length));
            for (int k = 0; k < Math.min(8, mems.length); k++) {
                samples.add(u.resourceOf(mems[k]).displayId() + " (x" + mults[k] + ")");
            }
            top.add(
                new MergedClassSummary(
                    qc.classId(),
                    u.resourceOf(qc.canonicalResourceId()),
                    qc.memberCount(),
                    qc.maxMultiplierSpan(),
                    List.copyOf(samples)
                )
            );
        }

        return new QuotientAnalytics(
            u.resourceCount(),
            qg.classCount(),
            multi.size(),
            u.recipeCount(),
            qg.recipeCount(),
            qg.internalConversionRecipeCount(),
            u.poolCount(),
            qg.poolHubCount(),
            qg.machineGatedPairsSkipped(),
            qg.ratioSpanPairsSkipped(),
            qg.inconsistentRatioPairsSkipped(),
            model.quotientMicros(),
            List.copyOf(top)
        );
    }
}
