package dev.vfyjxf.cirrus.production.solver;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Raw quotient-space continuous/MIP solution produced by {@link UnifiedProductionSolver}
 * before exact integer rounding and intra-class lattice materialization.
 */
public final class SolvedFlowResult {

    public enum Status {
        optimal,
        optimalWithAssumptions,
        feasibleHeuristic,
        infeasible,
        budgetExceeded,
        numericalError
    }

    public record BranchKey(int quotientRecipeId, int branchIndex) {}

    public record HubTransferKey(int hubId, int memberClassId) {}

    /**
     * Verified working-capital cycle (self-amplifying loop, regenerative catalyst loop, or coupled
     * multi-acid chemical chain) that is externally feed-driven and causally seed-bootstrapped.
     */
    public record WorkingCapitalCycle(
        List<BranchKey> orderedBranches,
        Set<Integer> classIds,
        Map<Integer, Long> seedLatticeByClass,
        Set<Integer> amplifyingClasses
    ) {
        public WorkingCapitalCycle {
            orderedBranches = List.copyOf(orderedBranches);
            classIds = Collections.unmodifiableSet(new LinkedHashSet<>(classIds));
            seedLatticeByClass = Collections.unmodifiableMap(new LinkedHashMap<>(seedLatticeByClass));
            amplifyingClasses = Collections.unmodifiableSet(new LinkedHashSet<>(amplifyingClasses));
        }
    }

    public record SolveTelemetry(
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
        double maxLpConservationResidual
    ) {}

    private final Status status;
    private final double objectiveValue;
    private final Map<BranchKey, Double> transientBranchBatches;
    private final Map<HubTransferKey, Double> transientHubTransfers;
    private final Map<Integer, Double> transientStockUsed;
    private final Map<Integer, Double> transientWorldAcquired;
    private final Map<Integer, Double> transientAssumed;
    private final Map<Integer, Double> transientSurplus;
    private final Set<Integer> builtFacilityClasses;
    private final Map<BranchKey, Double> steadyBranchRates;
    private final Map<HubTransferKey, Double> steadyHubTransferRates;
    private final Map<Integer, Double> steadyWorldRates;
    private final Map<Integer, Double> steadyAssumedRates;
    private final Map<Integer, Double> steadySurplusRates;
    private final Map<Integer, Double> steadyMachineCounts;
    private final Set<Integer> durationUnknownMachineClasses;
    private final List<BlockerDecision> blockerDecisions;
    private final SolveTelemetry telemetry;
    private final String detail;
    private final Map<BranchKey, List<Integer>> branchCatalystClasses;
    private final Map<BranchKey, Integer> branchPrimaryFacilityClasses;
    private final List<WorkingCapitalCycle> workingCapitalCycles;
    private final @Nullable SolverCheckpoint checkpoint;
    private final Set<Long> excludedByproductOutputs;

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail
    ) {
        this(
            status,
            objectiveValue,
            transientBranchBatches,
            transientHubTransfers,
            transientStockUsed,
            transientWorldAcquired,
            transientAssumed,
            transientSurplus,
            builtFacilityClasses,
            steadyBranchRates,
            steadyHubTransferRates,
            steadyWorldRates,
            steadyAssumedRates,
            steadySurplusRates,
            steadyMachineCounts,
            durationUnknownMachineClasses,
            blockerDecisions,
            telemetry,
            detail,
            Map.of(),
            Map.of()
        );
    }

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail,
        Map<BranchKey, List<Integer>> branchCatalystClasses
    ) {
        this(
            status,
            objectiveValue,
            transientBranchBatches,
            transientHubTransfers,
            transientStockUsed,
            transientWorldAcquired,
            transientAssumed,
            transientSurplus,
            builtFacilityClasses,
            steadyBranchRates,
            steadyHubTransferRates,
            steadyWorldRates,
            steadyAssumedRates,
            steadySurplusRates,
            steadyMachineCounts,
            durationUnknownMachineClasses,
            blockerDecisions,
            telemetry,
            detail,
            branchCatalystClasses,
            Map.of()
        );
    }

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail,
        Map<BranchKey, List<Integer>> branchCatalystClasses,
        Map<BranchKey, Integer> branchPrimaryFacilityClasses
    ) {
        this(
            status,
            objectiveValue,
            transientBranchBatches,
            transientHubTransfers,
            transientStockUsed,
            transientWorldAcquired,
            transientAssumed,
            transientSurplus,
            builtFacilityClasses,
            steadyBranchRates,
            steadyHubTransferRates,
            steadyWorldRates,
            steadyAssumedRates,
            steadySurplusRates,
            steadyMachineCounts,
            durationUnknownMachineClasses,
            blockerDecisions,
            telemetry,
            detail,
            branchCatalystClasses,
            branchPrimaryFacilityClasses,
            List.of()
        );
    }

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail,
        Map<BranchKey, List<Integer>> branchCatalystClasses,
        Map<BranchKey, Integer> branchPrimaryFacilityClasses,
        List<WorkingCapitalCycle> workingCapitalCycles
    ) {
        this(
            status,
            objectiveValue,
            transientBranchBatches,
            transientHubTransfers,
            transientStockUsed,
            transientWorldAcquired,
            transientAssumed,
            transientSurplus,
            builtFacilityClasses,
            steadyBranchRates,
            steadyHubTransferRates,
            steadyWorldRates,
            steadyAssumedRates,
            steadySurplusRates,
            steadyMachineCounts,
            durationUnknownMachineClasses,
            blockerDecisions,
            telemetry,
            detail,
            branchCatalystClasses,
            branchPrimaryFacilityClasses,
            workingCapitalCycles,
            null
        );
    }

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail,
        Map<BranchKey, List<Integer>> branchCatalystClasses,
        Map<BranchKey, Integer> branchPrimaryFacilityClasses,
        List<WorkingCapitalCycle> workingCapitalCycles,
        @Nullable SolverCheckpoint checkpoint
    ) {
        this(
            status,
            objectiveValue,
            transientBranchBatches,
            transientHubTransfers,
            transientStockUsed,
            transientWorldAcquired,
            transientAssumed,
            transientSurplus,
            builtFacilityClasses,
            steadyBranchRates,
            steadyHubTransferRates,
            steadyWorldRates,
            steadyAssumedRates,
            steadySurplusRates,
            steadyMachineCounts,
            durationUnknownMachineClasses,
            blockerDecisions,
            telemetry,
            detail,
            branchCatalystClasses,
            branchPrimaryFacilityClasses,
            workingCapitalCycles,
            checkpoint,
            Set.of()
        );
    }

    public SolvedFlowResult(
        Status status,
        double objectiveValue,
        Map<BranchKey, Double> transientBranchBatches,
        Map<HubTransferKey, Double> transientHubTransfers,
        Map<Integer, Double> transientStockUsed,
        Map<Integer, Double> transientWorldAcquired,
        Map<Integer, Double> transientAssumed,
        Map<Integer, Double> transientSurplus,
        Set<Integer> builtFacilityClasses,
        Map<BranchKey, Double> steadyBranchRates,
        Map<HubTransferKey, Double> steadyHubTransferRates,
        Map<Integer, Double> steadyWorldRates,
        Map<Integer, Double> steadyAssumedRates,
        Map<Integer, Double> steadySurplusRates,
        Map<Integer, Double> steadyMachineCounts,
        Set<Integer> durationUnknownMachineClasses,
        List<BlockerDecision> blockerDecisions,
        SolveTelemetry telemetry,
        String detail,
        Map<BranchKey, List<Integer>> branchCatalystClasses,
        Map<BranchKey, Integer> branchPrimaryFacilityClasses,
        List<WorkingCapitalCycle> workingCapitalCycles,
        @Nullable SolverCheckpoint checkpoint,
        Set<Long> excludedByproductOutputs
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.objectiveValue = objectiveValue;
        this.transientBranchBatches = Collections.unmodifiableMap(new LinkedHashMap<>(transientBranchBatches));
        this.transientHubTransfers = Collections.unmodifiableMap(new LinkedHashMap<>(transientHubTransfers));
        this.transientStockUsed = Collections.unmodifiableMap(new LinkedHashMap<>(transientStockUsed));
        this.transientWorldAcquired = Collections.unmodifiableMap(new LinkedHashMap<>(transientWorldAcquired));
        this.transientAssumed = Collections.unmodifiableMap(new LinkedHashMap<>(transientAssumed));
        this.transientSurplus = Collections.unmodifiableMap(new LinkedHashMap<>(transientSurplus));
        this.builtFacilityClasses = Collections.unmodifiableSet(new LinkedHashSet<>(builtFacilityClasses));
        this.steadyBranchRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyBranchRates));
        this.steadyHubTransferRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyHubTransferRates));
        this.steadyWorldRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyWorldRates));
        this.steadyAssumedRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyAssumedRates));
        this.steadySurplusRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadySurplusRates));
        this.steadyMachineCounts = Collections.unmodifiableMap(new LinkedHashMap<>(steadyMachineCounts));
        this.durationUnknownMachineClasses = Collections.unmodifiableSet(new LinkedHashSet<>(durationUnknownMachineClasses));
        this.blockerDecisions = List.copyOf(blockerDecisions);
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.detail = Objects.requireNonNull(detail, "detail");
        Map<BranchKey, List<Integer>> catCopy = new LinkedHashMap<>(branchCatalystClasses.size());
        for (Map.Entry<BranchKey, List<Integer>> e : branchCatalystClasses.entrySet()) {
            catCopy.put(e.getKey(), List.copyOf(e.getValue()));
        }
        this.branchCatalystClasses = Collections.unmodifiableMap(catCopy);
        this.branchPrimaryFacilityClasses = Collections.unmodifiableMap(new LinkedHashMap<>(branchPrimaryFacilityClasses));
        this.workingCapitalCycles = List.copyOf(workingCapitalCycles);
        this.checkpoint = checkpoint;
        this.excludedByproductOutputs = excludedByproductOutputs.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(excludedByproductOutputs));
    }

    public Set<Long> excludedByproductOutputs() {
        return excludedByproductOutputs;
    }

    public boolean isByproductOutputExcluded(int quotientRecipeId, int classId) {
        if (excludedByproductOutputs.isEmpty()) {
            return false;
        }
        long pair = (((long) quotientRecipeId) << 32) | (classId & 0xFFFF_FFFFL);
        return excludedByproductOutputs.contains(pair);
    }

    public @Nullable SolverCheckpoint checkpoint() {
        return checkpoint;
    }

    public List<WorkingCapitalCycle> workingCapitalCycles() {
        return workingCapitalCycles;
    }

    public Map<BranchKey, List<Integer>> branchCatalystClasses() {
        return branchCatalystClasses;
    }

    public Map<BranchKey, Integer> branchPrimaryFacilityClasses() {
        return branchPrimaryFacilityClasses;
    }

    public Status status() {
        return status;
    }

    public boolean isFeasible() {
        return status == Status.optimal
                || status == Status.optimalWithAssumptions
                || status == Status.feasibleHeuristic;
    }

    public double objectiveValue() {
        return objectiveValue;
    }

    public Map<BranchKey, Double> transientBranchBatches() {
        return transientBranchBatches;
    }

    public Map<HubTransferKey, Double> transientHubTransfers() {
        return transientHubTransfers;
    }

    public Map<Integer, Double> transientStockUsed() {
        return transientStockUsed;
    }

    public Map<Integer, Double> transientWorldAcquired() {
        return transientWorldAcquired;
    }

    public Map<Integer, Double> transientAssumed() {
        return transientAssumed;
    }

    public Map<Integer, Double> transientSurplus() {
        return transientSurplus;
    }

    public Set<Integer> builtFacilityClasses() {
        return builtFacilityClasses;
    }

    public Map<BranchKey, Double> steadyBranchRates() {
        return steadyBranchRates;
    }

    public Map<HubTransferKey, Double> steadyHubTransferRates() {
        return steadyHubTransferRates;
    }

    public Map<Integer, Double> steadyWorldRates() {
        return steadyWorldRates;
    }

    public Map<Integer, Double> steadyAssumedRates() {
        return steadyAssumedRates;
    }

    public Map<Integer, Double> steadySurplusRates() {
        return steadySurplusRates;
    }

    public Map<Integer, Double> steadyMachineCounts() {
        return steadyMachineCounts;
    }

    public Set<Integer> durationUnknownMachineClasses() {
        return durationUnknownMachineClasses;
    }

    public List<BlockerDecision> blockerDecisions() {
        return blockerDecisions;
    }

    public SolveTelemetry telemetry() {
        return telemetry;
    }

    public String detail() {
        return detail;
    }
}
