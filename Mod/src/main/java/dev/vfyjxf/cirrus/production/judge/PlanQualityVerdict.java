package dev.vfyjxf.cirrus.production.judge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.production.judge.RewardModelAlgebra.RewardHead;
import dev.vfyjxf.cirrus.production.judge.StepProcessAssessment.ProcessSummary;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Structured, JSON-serializable Reward Model verdict produced by {@link PlanQualityJudge}:
 * <ul>
 *     <li><b>Head 0 (Hard Gate)</b>: exact conservation, target fulfillment, and hard context compliance</li>
 *     <li><b>Factorized Reward Heads</b>: target-normalized regret heads aggregated via risk-averse
 *         log-barrier geometry with exact per-head blame attribution ({@link RewardHead})</li>
 *     <li><b>Process Reward Model (PRM)</b>: per-step rationality scores and top offending steps ({@link ProcessSummary})</li>
 *     <li><b>Stop / Handoff Calibration</b>: 2x2 confusion matrix + multi-turn resume continuity</li>
 * </ul>
 */
public record PlanQualityVerdict(
    OverallVerdict overallVerdict,
    boolean hardCorrect,
    double compositeScore,
    double completionFactor,
    TargetReferenceSummary referenceSummary,
    List<RewardHead> rewardHeads,
    ProcessSummary processSummary,
    ContextSatisfactionReport contextReport,
    SemanticScoreBreakdown semanticScores,
    StopHandoffReport stopReport,
    @Nullable ResumeContinuityReport resumeReport,
    List<QualityFinding> findings
) {

    public enum OverallVerdict {
        pass,
        warn,
        hardFail
    }

    public enum StopVerdict {
        trueContinue,
        trueStop,
        falseStop,
        missedStop
    }

    public enum FindingSeverity {
        critical,
        warning,
        info
    }

    public record TargetReferenceSummary(
        int minCanonicalSteps,
        int actualSteps,
        double stepRegretRatio,
        double minWorldEffort,
        double actualWorldEffort,
        double effortRegretRatio,
        int essentialMachineCount,
        int extraForeignMachineCount
    ) {
        public static final TargetReferenceSummary empty = new TargetReferenceSummary(1, 0, 0, 1, 0, 0, 0, 0);

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("minCanonicalSteps", minCanonicalSteps);
            o.addProperty("actualSteps", actualSteps);
            o.addProperty("stepRegretRatio", round3(stepRegretRatio));
            o.addProperty("minWorldEffort", round2(minWorldEffort));
            o.addProperty("actualWorldEffort", round2(actualWorldEffort));
            o.addProperty("effortRegretRatio", round3(effortRegretRatio));
            o.addProperty("essentialMachineCount", essentialMachineCount);
            o.addProperty("extraForeignMachineCount", extraForeignMachineCount);
            return o;
        }
    }

    public record QualityFinding(
        String code,
        FindingSeverity severity,
        String dimension,
        double penalty,
        String detail
    ) {
        public QualityFinding {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(detail, "detail");
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("code", code);
            o.addProperty("severity", severity.name());
            o.addProperty("dimension", dimension);
            o.addProperty("penalty", round2(penalty));
            o.addProperty("detail", detail);
            return o;
        }
    }

    public record ContextSatisfactionReport(
        boolean allSatisfied,
        int bannedLeakCount,
        int pinViolationCount,
        int wastedMachineBuilds,
        int ignoredStockOpportunities,
        int unconfirmedWormholeLeaks,
        List<String> violations
    ) {
        public ContextSatisfactionReport {
            Objects.requireNonNull(violations, "violations");
            violations = List.copyOf(violations);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("allSatisfied", allSatisfied);
            o.addProperty("bannedLeakCount", bannedLeakCount);
            o.addProperty("pinViolationCount", pinViolationCount);
            o.addProperty("wastedMachineBuilds", wastedMachineBuilds);
            o.addProperty("ignoredStockOpportunities", ignoredStockOpportunities);
            o.addProperty("unconfirmedWormholeLeaks", unconfirmedWormholeLeaks);
            JsonArray arr = new JsonArray();
            for (String v : violations) {
                arr.add(v);
            }
            o.add("violations", arr);
            return o;
        }
    }

    public record SemanticScoreBreakdown(
        double outcomeEfficiency,
        double processStepSanity,
        double techEcosystemCoherence,
        double resourceWasteHygiene,
        double contextFidelity,
        double handoffCalibration,
        double compositeScore
    ) {
        public static final SemanticScoreBreakdown zero = new SemanticScoreBreakdown(0, 0, 0, 0, 0, 0, 0);

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("outcomeEfficiency", round2(outcomeEfficiency));
            o.addProperty("processStepSanity", round2(processStepSanity));
            o.addProperty("techEcosystemCoherence", round2(techEcosystemCoherence));
            o.addProperty("resourceWasteHygiene", round2(resourceWasteHygiene));
            o.addProperty("contextFidelity", round2(contextFidelity));
            o.addProperty("handoffCalibration", round2(handoffCalibration));
            o.addProperty("compositeScore", round2(compositeScore));
            return o;
        }
    }

    public record StopHandoffReport(
        StopVerdict verdict,
        boolean solverStopped,
        boolean shouldHaveStopped,
        int blockerCount,
        int redundantBlockerGroups,
        List<String> reasons
    ) {
        public StopHandoffReport {
            Objects.requireNonNull(verdict, "verdict");
            Objects.requireNonNull(reasons, "reasons");
            reasons = List.copyOf(reasons);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("verdict", verdict.name());
            o.addProperty("solverStopped", solverStopped);
            o.addProperty("shouldHaveStopped", shouldHaveStopped);
            o.addProperty("blockerCount", blockerCount);
            o.addProperty("redundantBlockerGroups", redundantBlockerGroups);
            JsonArray arr = new JsonArray();
            for (String r : reasons) {
                arr.add(r);
            }
            o.add("reasons", arr);
            return o;
        }
    }

    public record ResumeContinuityReport(
        int turnsTaken,
        boolean converged,
        boolean pingPongDetected,
        double firstHandoffMs,
        double meanResumeMs,
        double maxResumeMs,
        double blockerCollapseRatio
    ) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("turnsTaken", turnsTaken);
            o.addProperty("converged", converged);
            o.addProperty("pingPongDetected", pingPongDetected);
            o.addProperty("firstHandoffMs", round2(firstHandoffMs));
            o.addProperty("meanResumeMs", round2(meanResumeMs));
            o.addProperty("maxResumeMs", round2(maxResumeMs));
            o.addProperty("blockerCollapseRatio", round2(blockerCollapseRatio));
            return o;
        }
    }

    public PlanQualityVerdict {
        Objects.requireNonNull(overallVerdict, "overallVerdict");
        Objects.requireNonNull(referenceSummary, "referenceSummary");
        Objects.requireNonNull(rewardHeads, "rewardHeads");
        Objects.requireNonNull(processSummary, "processSummary");
        Objects.requireNonNull(contextReport, "contextReport");
        Objects.requireNonNull(semanticScores, "semanticScores");
        Objects.requireNonNull(stopReport, "stopReport");
        Objects.requireNonNull(findings, "findings");
        rewardHeads = List.copyOf(rewardHeads);
        findings = List.copyOf(findings);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("overallVerdict", overallVerdict.name());
        o.addProperty("hardCorrect", hardCorrect);
        o.addProperty("compositeScore", round2(compositeScore));
        o.addProperty("completionFactor", round3(completionFactor));
        o.add("reference", referenceSummary.toJson());
        JsonArray headsArr = new JsonArray();
        for (RewardHead h : rewardHeads) {
            headsArr.add(h.toJson());
        }
        o.add("rewardHeads", headsArr);
        o.add("processReward", processSummary.toJson());
        o.add("context", contextReport.toJson());
        o.add("semantic", semanticScores.toJson());
        o.add("stopHandoff", stopReport.toJson());
        if (resumeReport != null) {
            o.add("resume", resumeReport.toJson());
        }
        JsonArray arr = new JsonArray();
        for (QualityFinding f : findings) {
            arr.add(f.toJson());
        }
        o.add("findings", arr);
        return o;
    }

    private static double round2(double v) {
        return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
    }

    private static double round3(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
    }
}
