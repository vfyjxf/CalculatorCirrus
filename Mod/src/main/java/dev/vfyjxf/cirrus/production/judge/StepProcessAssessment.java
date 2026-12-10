package dev.vfyjxf.cirrus.production.judge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.judge.TargetReferenceProfile.ModelIntrinsicTables;
import dev.vfyjxf.cirrus.production.judge.TargetReferenceProfile.TargetBaseline;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Process Reward Model (PRM) for production plans: evaluates EVERY individual step's rationality
 * against the graph's intrinsic reference profile so the judge pinpoints exact offending steps
 * (value-destroying detours, conversion churn, extraneous foreign-tech machines, unnecessary
 * low-trust recipes, dead orphan steps) with smooth, normalized regret.
 */
public final class StepProcessAssessment {

    public record StepScore(
        int stepIndex,
        String recipeKey,
        double stepScore01,
        double totalRegret,
        String primaryIssueCode,
        String detail
    ) {
        public StepScore {
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(primaryIssueCode, "primaryIssueCode");
            Objects.requireNonNull(detail, "detail");
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("stepIndex", stepIndex);
            o.addProperty("recipeKey", recipeKey);
            o.addProperty("score", round3(stepScore01));
            o.addProperty("regret", round3(totalRegret));
            if (!primaryIssueCode.isEmpty()) {
                o.addProperty("issue", primaryIssueCode);
                o.addProperty("detail", detail);
            }
            return o;
        }
    }

    public record ProcessSummary(
        int totalSteps,
        double meanStepScore01,
        double minStepScore01,
        double aggregateProcessScore01,
        int valueDestructionSteps,
        int conversionChurnSteps,
        int foreignTechDetourSteps,
        int tierRegretSteps,
        int orphanSteps,
        List<StepScore> worstSteps
    ) {
        public static final ProcessSummary empty = new ProcessSummary(0, 1.0, 1.0, 1.0, 0, 0, 0, 0, 0, List.of());

        public ProcessSummary {
            Objects.requireNonNull(worstSteps, "worstSteps");
            worstSteps = List.copyOf(worstSteps);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("totalSteps", totalSteps);
            o.addProperty("meanStepScore", round3(meanStepScore01));
            o.addProperty("minStepScore", round3(minStepScore01));
            o.addProperty("aggregateScore", round3(aggregateProcessScore01));
            o.addProperty("valueDestructionSteps", valueDestructionSteps);
            o.addProperty("conversionChurnSteps", conversionChurnSteps);
            o.addProperty("foreignTechDetourSteps", foreignTechDetourSteps);
            o.addProperty("tierRegretSteps", tierRegretSteps);
            o.addProperty("orphanSteps", orphanSteps);
            JsonArray arr = new JsonArray();
            for (StepScore s : worstSteps) {
                arr.add(s.toJson());
            }
            o.add("worstSteps", arr);
            return o;
        }
    }

    private StepProcessAssessment() {}

    public static ProcessSummary evaluate(
        AnalyzedProductionModel model,
        ModelIntrinsicTables tables,
        TargetBaseline baseline,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan
    ) {
        List<TransientStep> steps = plan.transientSteps();
        if (steps.isEmpty()) {
            return ProcessSummary.empty;
        }

        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();

        // Collect all downstream needed keys to detect true dead/orphan steps.
        Set<StackKey> neededKeys = new HashSet<>(query.transientDemands().keySet());
        neededKeys.addAll(plan.newFacilitiesToBuild());
        for (TransientStep s : steps) {
            neededKeys.addAll(s.inputs().keySet());
            if (s.requiredMachine() != null) {
                neededKeys.add(s.requiredMachine());
            }
            neededKeys.addAll(s.requiredCatalysts());
        }

        Set<Integer> loopSteps = new HashSet<>();
        for (MaterializedCycleLoop l : plan.cycleLoops()) {
            loopSteps.addAll(l.transientStepIndices());
        }

        // Count internal quotient conversion steps per quotient class to detect genuine conversion churn
        // (1 unpack from owned stock is normal; >= 2 chained conversions in the same class is churn!).
        Map<Integer, Integer> internalConvByClass = new HashMap<>();
        for (TransientStep s : steps) {
            if (s.internalQuotientConversion()) {
                for (StackKey out : s.outputs().keySet()) {
                    int rid = uni.resourceIdOf(out);
                    if (rid >= 0) {
                        internalConvByClass.merge(qg.classIdOfResource(rid), 1, Integer::sum);
                    }
                }
            }
        }

        Set<StackKey> newFacs = new HashSet<>(plan.newFacilitiesToBuild());
        Set<String> essNs = baseline.essentialEcosystemNamespaces();

        List<StepScore> scores = new ArrayList<>(steps.size());
        double sumScore = 0.0;
        double minScore = 1.0;
        double worstPenalty = 0.0;
        int valDestructCnt = 0;
        int churnCnt = 0;
        int foreignDetourCnt = 0;
        int tierRegretCnt = 0;
        int orphanCnt = 0;

        for (int i = 0; i < steps.size(); i++) {
            TransientStep step = steps.get(i);
            UniverseRecipe ur = uni.recipeByKey(step.recipeKey());
            double regret = 0.0;
            String topIssue = "";
            String topDetail = "";
            double topContrib = 0.0;

            // 1. Dead / orphan step check.
            boolean producesNeeded = false;
            for (StackKey out : step.outputs().keySet()) {
                if (neededKeys.contains(out)) {
                    producesNeeded = true;
                    break;
                }
            }
            if (!producesNeeded) {
                orphanCnt++;
                double r = 1.2;
                regret += r;
                if (r > topContrib) {
                    topContrib = r;
                    topIssue = "STEP_ORPHAN_OUTPUT";
                    topDetail = "Produces outputs never consumed by any downstream step or target";
                }
            }

            // 2. Value Destruction / Absurd Input-to-Output Detour (e.g. entro_shard -> wooden_stick).
            if (!loopSteps.contains(i) && !step.inputs().isEmpty() && !step.outputs().isEmpty()) {
                double inEffort = 0.0;
                double outEffort = 0.0;
                boolean allFinite = true;
                for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
                    double ue = tables.intrinsicUnitEffortOfResource(ie.getKey());
                    if (!Double.isFinite(ue)) {
                        allFinite = false;
                        break;
                    }
                    // Discount owned stock slightly so legitimate stock salvage isn't called value destruction.
                    double stockDisc = plan.ownedStockUsed().getOrDefault(ie.getKey(), 0L) > 0L ? 0.35 : 1.0;
                    inEffort += ue * (double) ie.getValue() * stockDisc;
                }
                if (allFinite) {
                    for (Map.Entry<StackKey, Long> oe : step.outputs().entrySet()) {
                        double ue = tables.intrinsicUnitEffortOfResource(oe.getKey());
                        if (!Double.isFinite(ue)) {
                            allFinite = false;
                            break;
                        }
                        outEffort += ue * (double) oe.getValue();
                    }
                }
                if (allFinite && outEffort > 0.1 && inEffort > outEffort * 4.5 && (inEffort - outEffort) > 4.0) {
                    double ratio = inEffort / outEffort;
                    double r = Math.min(2.0, 0.35 * Math.log(ratio / 3.0));
                    valDestructCnt++;
                    regret += r;
                    if (r > topContrib) {
                        topContrib = r;
                        topIssue = "STEP_VALUE_DESTRUCTION";
                        topDetail = String.format(
                            Locale.ROOT,
                            "Input effort (%.1f) is %.1fx intrinsic output value (%.1f)",
                            inEffort,
                            ratio,
                            outEffort
                        );
                    }
                }
            }

            // 3. Genuine Conversion Churn (chained internal quotient conversions without stock justification).
            if (step.internalQuotientConversion()) {
                int maxChain = 0;
                boolean usesStock = false;
                for (StackKey in : step.inputs().keySet()) {
                    if (plan.ownedStockUsed().getOrDefault(in, 0L) > 0L) {
                        usesStock = true;
                        break;
                    }
                }
                for (StackKey out : step.outputs().keySet()) {
                    int rid = uni.resourceIdOf(out);
                    if (rid >= 0) {
                        maxChain = Math.max(maxChain, internalConvByClass.getOrDefault(qg.classIdOfResource(rid), 0));
                    }
                }
                if (!usesStock && maxChain >= 2) {
                    churnCnt++;
                    double r = Math.min(1.2, 0.25 * (maxChain - 1));
                    regret += r;
                    if (r > topContrib) {
                        topContrib = r;
                        topIssue = "STEP_CONVERSION_CHURN";
                        topDetail = "Part of " + maxChain + "-step intra-class conversion churn without stock input";
                    }
                }
            }

            // 4. Extraneous Foreign-Tech Machine Detour (ONLY when machine is unowned & outside essential ecosystem!).
            if (step.requiredMachine() != null && newFacs.contains(step.requiredMachine())) {
                StackKey mach = step.requiredMachine();
                String mNs = TargetReferenceProfile.namespaceOf(mach);
                if (!"minecraft".equals(mNs) && !essNs.contains(mNs)) {
                    foreignDetourCnt++;
                    double r = 0.85;
                    regret += r;
                    if (r > topContrib) {
                        topContrib = r;
                        topIssue = "STEP_FOREIGN_TECH_DETOUR";
                        topDetail = "Builds unowned non-essential foreign machine " + mach.displayId();
                    }
                }
            }

            // 5. Relative Evidence-Tier Regret (ONLY penalize Tier-C / displayOnly when a better tier exists!).
            if (ur != null) {
                if (ur.originKind() == RecipeOriginKind.displayOnly) {
                    tierRegretCnt++;
                    double r = 1.6;
                    regret += r;
                    if (r > topContrib) {
                        topContrib = r;
                        topIssue = "STEP_DISPLAY_ONLY_JEI";
                        topDetail = "Executes display-only / suspicious JEI recipe";
                    }
                } else if (ur.evidenceTier() == RecipeEvidenceTier.tierC && !step.outputs().isEmpty()) {
                    boolean betterExists = false;
                    for (StackKey out : step.outputs().keySet()) {
                        int rid = uni.resourceIdOf(out);
                        if (rid >= 0 && tables.bestTierOfClass(qg.classIdOfResource(rid)) != RecipeEvidenceTier.tierC) {
                            betterExists = true;
                            break;
                        }
                    }
                    if (betterExists) {
                        tierRegretCnt++;
                        double r = 0.45;
                        regret += r;
                        if (r > topContrib) {
                            topContrib = r;
                            topIssue = "STEP_AVOIDABLE_TIER_C";
                            topDetail = "Used Tier-C recipe despite higher-confidence Tier-A/B producer existing";
                        }
                    }
                }
            }

            double stepScore = Math.exp(-regret);
            sumScore += stepScore;
            if (stepScore < minScore) {
                minScore = stepScore;
            }
            if (regret > worstPenalty) {
                worstPenalty = regret;
            }
            scores.add(new StepScore(i, step.recipeKey().shortString(), stepScore, regret, topIssue, topDetail));
        }

        double meanStep = sumScore / steps.size();
        // Risk-averse PRM aggregation: blends mean step rationality (65%) with worst-step bottleneck (35%),
        // so one catastrophic detour step (e.g. entro_shard -> wooden_stick) cannot hide inside 15 clean steps!
        double aggregate = Math.max(0.0, Math.min(1.0, 0.65 * meanStep + 0.35 * minScore));

        List<StepScore> worst = scores.stream()
                .filter(s -> s.totalRegret() > 0.05)
                .sorted(Comparator.comparingDouble(StepScore::stepScore01))
                .limit(5)
                .toList();

        return new ProcessSummary(
            steps.size(),
            meanStep,
            minScore,
            aggregate,
            valDestructCnt,
            churnCnt,
            foreignDetourCnt,
            tierRegretCnt,
            orphanCnt,
            worst
        );
    }

    private static double round3(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
    }
}
