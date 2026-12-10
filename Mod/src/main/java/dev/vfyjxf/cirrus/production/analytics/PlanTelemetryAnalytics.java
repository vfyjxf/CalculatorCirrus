package dev.vfyjxf.cirrus.production.analytics;

import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyMachineRequirement;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.PlanningMode;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;

import java.util.Objects;

/**
 * First-class read-only analytics snapshot over a solved {@link MaterializedProductionPlan}.
 *
 * <p>Surfaces exact pure-Java vs native backend timing, RMP dimensions, column pricing iterations,
 * IRLP &amp; branch-and-bound telemetry, parallel machine totals, duration-unknown counts, and
 * independent concrete conservation verification.
 */
public record PlanTelemetryAnalytics(
    SolvedFlowResult.Status status,
    PlanningMode mode,
    String backendId,
    long totalMicros,
    long reachabilityMicros,
    long phaseAMicros,
    long pricingMicros,
    long phaseBMipMicros,
    int rmpRows,
    int rmpCols,
    int rmpBinaryVars,
    int pricingRounds,
    int pricedColumnsAdded,
    int totalLpSolves,
    int totalSimplexPivots,
    int irlpRounds,
    int branchNodesExplored,
    int transientStepCount,
    int internalConversionStepCount,
    int steadyStepCount,
    int newFacilitiesToBuildCount,
    int totalSteadyMachinesNeeded,
    int durationUnknownMachineCount,
    int blockerDecisionCount,
    boolean transientExactConserved,
    long maxTransientError,
    boolean steadyConserved,
    double maxSteadyResidual,
    double maxLpConservationResidual
) {

    public static PlanTelemetryAnalytics build(MaterializedProductionPlan plan) {
        Objects.requireNonNull(plan, "plan");
        SolveTelemetry t = plan.telemetry();
        ConservationAudit a = plan.conservationAudit();

        int internalConvs = 0;
        for (TransientStep s : plan.transientSteps()) {
            if (s.internalQuotientConversion()) {
                internalConvs++;
            }
        }
        int totalMachines = 0;
        int durUnknown = 0;
        for (SteadyMachineRequirement sm : plan.steadyMachines()) {
            totalMachines += sm.ceilingMachinesNeeded();
            if (sm.durationUnknown()) {
                durUnknown++;
            }
        }

        return new PlanTelemetryAnalytics(
            plan.status(),
            plan.mode(),
            t.backendId(),
            t.totalMicros(),
            t.reachabilityMicros(),
            t.phaseAMicros(),
            t.pricingMicros(),
            t.phaseBMipMicros(),
            t.rmpRows(),
            t.rmpCols(),
            t.rmpBinaryVars(),
            t.pricingRounds(),
            t.pricedColumnsAdded(),
            t.totalLpSolves(),
            t.totalSimplexPivots(),
            t.irlpRounds(),
            t.branchNodesExplored(),
            plan.transientSteps().size(),
            internalConvs,
            plan.steadySteps().size(),
            plan.newFacilitiesToBuild().size(),
            totalMachines,
            durUnknown,
            plan.blockerDecisions().size(),
            a.transientExactConserved(),
            a.maxTransientError(),
            a.steadyConserved(),
            a.maxSteadyResidual(),
            t.maxLpConservationResidual()
        );
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("status", status.name());
        o.addProperty("mode", mode.name());
        o.addProperty("backendId", backendId);
        o.addProperty("totalMs", totalMicros / 1_000.0);
        o.addProperty("reachabilityMs", reachabilityMicros / 1_000.0);
        o.addProperty("phaseAMs", phaseAMicros / 1_000.0);
        o.addProperty("pricingMs", pricingMicros / 1_000.0);
        o.addProperty("phaseBMipMs", phaseBMipMicros / 1_000.0);
        o.addProperty("rmpRows", rmpRows);
        o.addProperty("rmpCols", rmpCols);
        o.addProperty("rmpBinaryVars", rmpBinaryVars);
        o.addProperty("pricingRounds", pricingRounds);
        o.addProperty("pricedColumnsAdded", pricedColumnsAdded);
        o.addProperty("totalLpSolves", totalLpSolves);
        o.addProperty("totalSimplexPivots", totalSimplexPivots);
        o.addProperty("irlpRounds", irlpRounds);
        o.addProperty("branchNodesExplored", branchNodesExplored);
        o.addProperty("transientSteps", transientStepCount);
        o.addProperty("internalConversions", internalConversionStepCount);
        o.addProperty("steadySteps", steadyStepCount);
        o.addProperty("newFacilitiesToBuild", newFacilitiesToBuildCount);
        o.addProperty("totalSteadyMachinesNeeded", totalSteadyMachinesNeeded);
        o.addProperty("durationUnknownMachineCount", durationUnknownMachineCount);
        o.addProperty("blockerDecisions", blockerDecisionCount);
        o.addProperty("transientExactConserved", transientExactConserved);
        o.addProperty("maxTransientError", maxTransientError);
        o.addProperty("steadyConserved", steadyConserved);
        o.addProperty("maxSteadyResidual", maxSteadyResidual);
        o.addProperty("maxLpConservationResidual", maxLpConservationResidual);
        return o;
    }
}
