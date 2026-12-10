package dev.vfyjxf.cirrus.production.judge;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Unified composable Reward Model algebra shared by every scoring head of {@link PlanQualityJudge}:
 *
 * <ul>
 *     <li><b>Monotone Regret-to-Reward Response</b>: {@code score01 = exp(-slope * max(0, regret))}</li>
 *     <li><b>Risk-Averse Multiplicative Aggregation</b>: weighted geometric mean modulated by a
 *         smooth worst-head risk guard so a single catastrophic pathology cannot be masked by other
 *         high-scoring dimensions.</li>
 *     <li><b>Exact Additive Blame Attribution</b>: distributes lost points proportionally to each
 *         head's weighted log-loss ({@code -weight * ln(score01)}).</li>
 *     <li><b>Bradley-Terry Pairwise Preference</b>: compares two plans on the same target via
 *         {@code P(A > B) = sigmoid(beta * (R(A) - R(B)))}.</li>
 * </ul>
 */
public final class RewardModelAlgebra {

    private static final double minScoreFloor = 1e-4;
    private static final double bradleyTerryBeta = 0.18;

    public record RewardHead(
        String id,
        double weight,
        double rawRegret,
        double score01,
        double blamePoints,
        String summary
    ) {
        public RewardHead {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(summary, "summary");
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("weight", round3(weight));
            o.addProperty("regret", round3(rawRegret));
            o.addProperty("score", round2(score01 * 100.0));
            o.addProperty("blamePoints", round2(blamePoints));
            o.addProperty("summary", summary);
            return o;
        }
    }

    public record PairwiseComparison(
        double scoreDelta,
        double winProbabilityA,
        String winner,
        Map<String, Double> headScoreDeltas
    ) {}

    private RewardModelAlgebra() {}

    /**
     * Smooth monotone response mapping non-negative regret into {@code (0, 1]}.
     * {@code regret == 0 -> 1.0}; larger regret decays smoothly without brittle step cliffs.
     */
    public static double regretToScore(double regret, double slope) {
        if (!Double.isFinite(regret) || regret <= 0.0) {
            return 1.0;
        }
        return Math.max(minScoreFloor, Math.exp(-slope * regret));
    }

    /**
     * Aggregates factorized {@link RewardHead}s into a single 0–100 reward with exact per-head
     * blame attribution and worst-head risk guard.
     */
    public static AggregationResult aggregate(List<RewardHead> rawHeads, double completionFactor) {
        if (rawHeads.isEmpty()) {
            return new AggregationResult(100.0 * clamp01(completionFactor), List.of());
        }
        double weightSum = 0.0;
        double weightedLogScore = 0.0;
        double worstHead = 1.0;
        double[] weightedLosses = new double[rawHeads.size()];
        double totalWeightedLoss = 0.0;

        for (int i = 0; i < rawHeads.size(); i++) {
            RewardHead h = rawHeads.get(i);
            double w = Math.max(0.0, h.weight());
            double s = Math.max(minScoreFloor, Math.min(1.0, h.score01()));
            weightSum += w;
            double logS = Math.log(s);
            weightedLogScore += w * logS;
            if (s < worstHead) {
                worstHead = s;
            }
            double loss = -w * logS;
            weightedLosses[i] = loss;
            totalWeightedLoss += loss;
        }

        double normLogScore = weightSum > 0.0 ? weightedLogScore / weightSum : 0.0;
        double geomMean = Math.exp(normLogScore);
        // Smooth risk guard: if the worst head collapses (e.g. 0.15), it drags down the whole score
        // by up to ~35% extra, preventing linear dilution of single catastrophic flaws.
        double riskGuard = 0.45 + 0.55 * Math.sqrt(worstHead);
        double composite = 100.0 * clamp01(geomMean * riskGuard * clamp01(completionFactor));
        double totalLost = Math.max(0.0, 100.0 - composite);

        List<RewardHead> attributed = new ArrayList<>(rawHeads.size());
        for (int i = 0; i < rawHeads.size(); i++) {
            RewardHead h = rawHeads.get(i);
            double blame = totalWeightedLoss > 1e-9
                    ? totalLost * (weightedLosses[i] / totalWeightedLoss)
                    : 0.0;
            attributed.add(new RewardHead(h.id(), h.weight(), h.rawRegret(), h.score01(), blame, h.summary()));
        }
        return new AggregationResult(composite, List.copyOf(attributed));
    }

    public record AggregationResult(double compositeScore, List<RewardHead> attributedHeads) {}

    /**
     * Bradley-Terry pairwise preference evaluation between two judged plans for the same target.
     */
    public static PairwiseComparison compare(PlanQualityVerdict a, PlanQualityVerdict b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        double delta = a.compositeScore() - b.compositeScore();
        double probA = 1.0 / (1.0 + Math.exp(-bradleyTerryBeta * delta));
        String winner = Math.abs(delta) < 1.0 ? "tie" : (delta > 0.0 ? "A" : "B");
        Map<String, Double> headDeltas = new LinkedHashMap<>();
        Map<String, Double> bMap = new LinkedHashMap<>();
        for (RewardHead h : b.rewardHeads()) {
            bMap.put(h.id(), h.score01() * 100.0);
        }
        for (RewardHead h : a.rewardHeads()) {
            double bs = bMap.getOrDefault(h.id(), 0.0);
            headDeltas.put(h.id(), round2(h.score01() * 100.0 - bs));
        }
        return new PairwiseComparison(round2(delta), round3(probA), winner, headDeltas);
    }

    private static double clamp01(double v) {
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0;
    }

    private static double round2(double v) {
        return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
    }

    private static double round3(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
    }
}
