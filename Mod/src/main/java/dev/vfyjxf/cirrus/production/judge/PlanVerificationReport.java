package dev.vfyjxf.cirrus.production.judge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Structured, JSON-serializable execution replay and solver-equivalence verification report
 * produced by {@link PlanExecutionVerifier}.
 *
 * <p>Separates hard execution/equivalence errors ({@link IssueSeverity#error}) from structural
 * sanity warnings ({@link IssueSeverity#warn}) across five independent verification stages:
 * <ol>
 *     <li>{@link CheckStage#recipeMatch}: raw {@code RecipeUniverse} stoichiometry, pools, machines, catalysts</li>
 *     <li>{@link CheckStage#forwardReplay}: stateful step-by-step inventory &amp; facility simulation</li>
 *     <li>{@link CheckStage#reverseTrace}: backward demand closure, dead-step &amp; over-batch detection</li>
 *     <li>{@link CheckStage#solverEquivalence}: quotient-space alignment between {@code SolvedFlowResult} and materialized plan</li>
 *     <li>{@link CheckStage#sanity}: independent route-sanity diagnostics (variantSwap/recycling, bulk unpack arbitrage, facility misclassifications)</li>
 * </ol>
 */
public record PlanVerificationReport(
    boolean passed,
    boolean recipeMatchOk,
    boolean forwardReplayOk,
    boolean reverseTraceOk,
    boolean solverEquivalenceOk,
    boolean sanityOk,
    ReplayMetrics metrics,
    List<VerificationIssue> issues
) {

    public enum CheckStage {
        recipeMatch,
        forwardReplay,
        reverseTrace,
        solverEquivalence,
        sanity
    }

    public enum IssueSeverity {
        error,
        warn
    }

    public record VerificationIssue(
        CheckStage stage,
        IssueSeverity severity,
        String code,
        int stepIndex,
        @Nullable String subject,
        String detail
    ) {
        public VerificationIssue {
            Objects.requireNonNull(stage, "stage");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(detail, "detail");
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("stage", stage.name());
            o.addProperty("severity", severity.name());
            o.addProperty("code", code);
            if (stepIndex >= 0) {
                o.addProperty("stepIndex", stepIndex);
            }
            if (subject != null && !subject.isEmpty()) {
                o.addProperty("subject", subject);
            }
            o.addProperty("detail", detail);
            return o;
        }
    }

    public record ReplayMetrics(
        int stepsVerified,
        long maxInventoryUnderflow,
        int unreadyFacilitySteps,
        int illegalWorldSources,
        int deadSteps,
        int reducibleBatchSteps,
        double maxBatchDriftRatio,
        double maxWorldDriftRatio,
        double costDriftRatio,
        double steadyMaxResidual,
        int macroScaleMismatchCount,
        int sanityWarningCount
    ) {
        public static final ReplayMetrics empty = new ReplayMetrics(
            0,
            0L,
            0,
            0,
            0,
            0,
            1.0,
            1.0,
            1.0,
            0.0,
            0,
            0
        );

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("stepsVerified", stepsVerified);
            o.addProperty("maxInventoryUnderflow", maxInventoryUnderflow);
            o.addProperty("unreadyFacilitySteps", unreadyFacilitySteps);
            o.addProperty("illegalWorldSources", illegalWorldSources);
            o.addProperty("deadSteps", deadSteps);
            o.addProperty("reducibleBatchSteps", reducibleBatchSteps);
            o.addProperty("maxBatchDriftRatio", round3(maxBatchDriftRatio));
            o.addProperty("maxWorldDriftRatio", round3(maxWorldDriftRatio));
            o.addProperty("costDriftRatio", round3(costDriftRatio));
            o.addProperty("steadyMaxResidual", round6(steadyMaxResidual));
            o.addProperty("macroScaleMismatchCount", macroScaleMismatchCount);
            o.addProperty("sanityWarningCount", sanityWarningCount);
            return o;
        }
    }

    public PlanVerificationReport {
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(issues, "issues");
        issues = List.copyOf(issues);
    }

    public int errorCount() {
        int count = 0;
        for (VerificationIssue issue : issues) {
            if (issue.severity() == IssueSeverity.error) {
                count++;
            }
        }
        return count;
    }

    public int warningCount() {
        int count = 0;
        for (VerificationIssue issue : issues) {
            if (issue.severity() == IssueSeverity.warn) {
                count++;
            }
        }
        return count;
    }

    public boolean hasIssueCode(String code) {
        for (VerificationIssue issue : issues) {
            if (issue.code().equals(code)) {
                return true;
            }
        }
        return false;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("passed", passed);
        o.addProperty("recipeMatchOk", recipeMatchOk);
        o.addProperty("forwardReplayOk", forwardReplayOk);
        o.addProperty("reverseTraceOk", reverseTraceOk);
        o.addProperty("solverEquivalenceOk", solverEquivalenceOk);
        o.addProperty("sanityOk", sanityOk);
        o.addProperty("errorCount", errorCount());
        o.addProperty("warningCount", warningCount());
        o.add("metrics", metrics.toJson());
        JsonArray arr = new JsonArray();
        for (VerificationIssue issue : issues) {
            arr.add(issue.toJson());
        }
        o.add("issues", arr);
        return o;
    }

    private static double round3(double v) {
        if (!Double.isFinite(v)) {
            return -1.0;
        }
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static double round6(double v) {
        if (!Double.isFinite(v)) {
            return -1.0;
        }
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }
}
