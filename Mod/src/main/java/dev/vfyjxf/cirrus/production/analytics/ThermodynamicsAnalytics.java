package dev.vfyjxf.cirrus.production.analytics;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.ConservationAnomalyAnalyzer;
import dev.vfyjxf.cirrus.production.algebra.ConservationAnomalyAnalyzer.AnomalyFinding;
import dev.vfyjxf.cirrus.production.algebra.ConservationAnomalyAnalyzer.MandatoryBreederScc;
import dev.vfyjxf.cirrus.production.algebra.CreationValueAnalyzer;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * First-class read-only analytics view over forward creation values, salvage classification,
 * Per-SCC Farkas anomaly cuts, mandatory breeder loops, and multi-candidate self-overlaps.
 */
public record ThermodynamicsAnalytics(
    int totalQuotientClasses,
    int settledClassCount,
    int rootClassCount,
    Map<RecipeRegime, Integer> regimeCounts,
    int totalNonTrivialSccs,
    int closedSccsAnalyzed,
    int lpSolvesExecuted,
    int lpBudgetOrSizeFallbacks,
    int anomalyRecipeCount,
    int salvageRecipeCount,
    int mandatoryBreederSccCount,
    int multiCandSelfOverlapCount,
    long creationValueMicros,
    long conservationMicros,
    List<AnomalyEntry> topAnomalies,
    List<SalvageEntry> topSalvageRecipes,
    List<BreederSccEntry> mandatoryBreeders
) {

    public record AnomalyEntry(
        int quotientRecipeId,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        int sccClassCount,
        double dualSurplusBeforeCut,
        double internalNetGain,
        String reason,
        List<ComponentStackKey> outputs
    ) {}

    public record SalvageEntry(
        int quotientRecipeId,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        double retentionRatio,
        List<ComponentStackKey> outputs
    ) {}

    public record BreederSccEntry(
        int sccId,
        int classCount,
        int recipeCount,
        double residualSurplus,
        List<ComponentStackKey> sampleClasses
    ) {}

    public static ThermodynamicsAnalytics from(AnalyzedProductionModel model, int topLimit) {
        Objects.requireNonNull(model, "model");
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse u = model.universe();
        CreationValueAnalyzer.Result val = model.creationValues();
        ConservationAnomalyAnalyzer.Result cons = model.conservationAnalysis();

        int rootCount = 0;
        for (int cid = 0; cid < qg.classCount(); cid++) {
            if (val.isRootClass(cid)) {
                rootCount++;
            }
        }

        List<AnomalyFinding> sortedFindings = new ArrayList<>(cons.findings());
        sortedFindings.sort(
            Comparator.<AnomalyFinding>comparingDouble(AnomalyFinding::dualSurplusBeforeCut).reversed()
                    .thenComparingInt(AnomalyFinding::quotientRecipeId)
        );
        int anomLimit = Math.min(Math.max(0, topLimit), sortedFindings.size());
        List<AnomalyEntry> topAnoms = new ArrayList<>(anomLimit);
        for (int i = 0; i < anomLimit; i++) {
            AnomalyFinding f = sortedFindings.get(i);
            QuotientRecipe qr = qg.recipeOf(f.quotientRecipeId());
            topAnoms.add(
                new AnomalyEntry(
                    f.quotientRecipeId(),
                    qr.primaryKey(),
                    qr.primarySystemId(),
                    f.sccClassCount(),
                    f.dualSurplusBeforeCut(),
                    f.internalNetGain(),
                    f.reason(),
                    sampleOutputs(qg, u, qr)
                )
            );
        }

        List<Integer> salvageIds = new ArrayList<>(val.salvageRecipeCount());
        for (int rid = 0; rid < qg.recipeCount(); rid++) {
            if (val.isSalvageRecipe(rid)) {
                salvageIds.add(rid);
            }
        }
        salvageIds.sort(Comparator.<Integer>comparingDouble(id -> val.retentionRatioOf(id.intValue())).thenComparingInt(Integer::intValue));
        int salLimit = Math.min(Math.max(0, topLimit), salvageIds.size());
        List<SalvageEntry> topSal = new ArrayList<>(salLimit);
        for (int i = 0; i < salLimit; i++) {
            int rid = salvageIds.get(i);
            QuotientRecipe qr = qg.recipeOf(rid);
            topSal.add(
                new SalvageEntry(
                    rid,
                    qr.primaryKey(),
                    qr.primarySystemId(),
                    val.retentionRatioOf(rid),
                    sampleOutputs(qg, u, qr)
                )
            );
        }

        List<BreederSccEntry> breeders = new ArrayList<>(cons.mandatoryBreederSccs().size());
        for (MandatoryBreederScc b : cons.mandatoryBreederSccs()) {
            List<ComponentStackKey> sample = new ArrayList<>(Math.min(6, b.classIds().length));
            for (int i = 0; i < Math.min(6, b.classIds().length); i++) {
                sample.add(u.resourceOf(qg.classOf(b.classIds()[i]).canonicalResourceId()));
            }
            breeders.add(
                new BreederSccEntry(
                    b.sccId(),
                    b.classIds().length,
                    b.recipeIds().length,
                    b.residualSurplus(),
                    List.copyOf(sample)
                )
            );
        }

        return new ThermodynamicsAnalytics(
            qg.classCount(),
            val.settledClassCount(),
            rootCount,
            model.regimeCounts(),
            cons.totalNonTrivialSccs(),
            cons.closedSccsAnalyzed(),
            cons.lpSolvesExecuted(),
            cons.lpBudgetOrSizeFallbacks(),
            cons.findings().size(),
            val.salvageRecipeCount(),
            cons.mandatoryBreederSccs().size(),
            cons.multiCandSelfOverlaps().size(),
            val.elapsedMicros(),
            cons.elapsedMicros(),
            List.copyOf(topAnoms),
            List.copyOf(topSal),
            List.copyOf(breeders)
        );
    }

    private static List<ComponentStackKey> sampleOutputs(QuotientGraph qg, RecipeUniverse u, QuotientRecipe qr) {
        List<ComponentStackKey> out = new ArrayList<>(Math.min(4, qr.outputs().size()));
        for (int i = 0; i < Math.min(4, qr.outputs().size()); i++) {
            out.add(u.resourceOf(qg.classOf(qr.outputs().get(i).classId()).canonicalResourceId()));
        }
        return List.copyOf(out);
    }
}
