package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.PlanningMode;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.SolveTelemetry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Fully materialized, concrete, conservation-verified production plan covering both transient
 * integer-batch crafting (including machine/catalyst construction) and steady-state continuous
 * production lines.
 */
public final class MaterializedProductionPlan {

    public record TransientStep(
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        long batches,
        Map<StackKey, Long> inputs,
        Map<StackKey, Long> outputs,
        @Nullable StackKey requiredMachine,
        List<StackKey> requiredCatalysts,
        boolean internalQuotientConversion
    ) {
        public TransientStep(
            CompiledRecipeKey recipeKey,
            Namespace systemId,
            long batches,
            Map<StackKey, Long> inputs,
            Map<StackKey, Long> outputs,
            @Nullable StackKey requiredMachine,
            boolean internalQuotientConversion
        ) {
            this(recipeKey, systemId, batches, inputs, outputs, requiredMachine, List.of(), internalQuotientConversion);
        }

        public TransientStep {
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(systemId, "systemId");
            if (batches <= 0L) {
                throw new IllegalArgumentException("batches must be > 0");
            }
            inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
            outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
            requiredCatalysts = List.copyOf(requiredCatalysts);
        }
    }

    public record SteadyStateStep(
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        double batchesPerSecond,
        Map<StackKey, Double> inputRatesPerSecond,
        Map<StackKey, Double> outputRatesPerSecond,
        @Nullable StackKey requiredMachine,
        double machineLoad,
        boolean durationUnknown
    ) {
        public SteadyStateStep {
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(systemId, "systemId");
            inputRatesPerSecond = Collections.unmodifiableMap(new LinkedHashMap<>(inputRatesPerSecond));
            outputRatesPerSecond = Collections.unmodifiableMap(new LinkedHashMap<>(outputRatesPerSecond));
        }
    }

    public record SteadyMachineRequirement(
        StackKey machine,
        double exactMachinesNeeded,
        int ceilingMachinesNeeded,
        int ownedCount,
        int newMachinesToBuild,
        boolean durationUnknown
    ) {
        public SteadyMachineRequirement {
            Objects.requireNonNull(machine, "machine");
        }
    }

    public record ConservationAudit(
        boolean transientExactConserved,
        long maxTransientError,
        boolean steadyConserved,
        double maxSteadyResidual,
        int transientResourcesChecked,
        int steadyResourcesChecked
    ) {}

    /**
     * Concrete materialized working-capital cycle referencing indices inside {@link #transientSteps()}
     * in exact Petri-Net causal firing order alongside concrete working-seed amounts.
     */
    public record MaterializedCycleLoop(
        List<Integer> transientStepIndices,
        Map<StackKey, Long> workingSeedAmounts
    ) {
        public MaterializedCycleLoop {
            transientStepIndices = List.copyOf(transientStepIndices);
            workingSeedAmounts = Collections.unmodifiableMap(new LinkedHashMap<>(workingSeedAmounts));
        }
    }

    private final SolvedFlowResult.Status status;
    private final PlanningMode mode;
    private final List<TransientStep> transientSteps;
    private final Map<StackKey, Long> ownedStockUsed;
    private final Map<StackKey, Long> worldResourcesAcquired;
    private final Map<StackKey, Long> assumedResources;
    private final Map<StackKey, Long> transientSurplus;
    private final List<StackKey> newFacilitiesToBuild;
    private final List<SteadyStateStep> steadySteps;
    private final Map<StackKey, Double> steadyWorldInputRates;
    private final Map<StackKey, Double> steadyAssumedRates;
    private final Map<StackKey, Double> steadyByproductRates;
    private final List<SteadyMachineRequirement> steadyMachines;
    private final List<BlockerDecision> blockerDecisions;
    private final ConservationAudit conservationAudit;
    private final SolveTelemetry telemetry;
    private final String detail;
    private final List<MaterializedCycleLoop> cycleLoops;
    private final PlanPolymorphismOverlay polymorphismOverlay;

    public MaterializedProductionPlan(
        SolvedFlowResult.Status status,
        PlanningMode mode,
        List<TransientStep> transientSteps,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldResourcesAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus,
        List<StackKey> newFacilitiesToBuild,
        List<SteadyStateStep> steadySteps,
        Map<StackKey, Double> steadyWorldInputRates,
        Map<StackKey, Double> steadyAssumedRates,
        Map<StackKey, Double> steadyByproductRates,
        List<SteadyMachineRequirement> steadyMachines,
        List<BlockerDecision> blockerDecisions,
        ConservationAudit conservationAudit,
        SolveTelemetry telemetry,
        String detail
    ) {
        this(
            status,
            mode,
            transientSteps,
            ownedStockUsed,
            worldResourcesAcquired,
            assumedResources,
            transientSurplus,
            newFacilitiesToBuild,
            steadySteps,
            steadyWorldInputRates,
            steadyAssumedRates,
            steadyByproductRates,
            steadyMachines,
            blockerDecisions,
            conservationAudit,
            telemetry,
            detail,
            List.of()
        );
    }

    public MaterializedProductionPlan(
        SolvedFlowResult.Status status,
        PlanningMode mode,
        List<TransientStep> transientSteps,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldResourcesAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus,
        List<StackKey> newFacilitiesToBuild,
        List<SteadyStateStep> steadySteps,
        Map<StackKey, Double> steadyWorldInputRates,
        Map<StackKey, Double> steadyAssumedRates,
        Map<StackKey, Double> steadyByproductRates,
        List<SteadyMachineRequirement> steadyMachines,
        List<BlockerDecision> blockerDecisions,
        ConservationAudit conservationAudit,
        SolveTelemetry telemetry,
        String detail,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        this(
            status,
            mode,
            transientSteps,
            ownedStockUsed,
            worldResourcesAcquired,
            assumedResources,
            transientSurplus,
            newFacilitiesToBuild,
            steadySteps,
            steadyWorldInputRates,
            steadyAssumedRates,
            steadyByproductRates,
            steadyMachines,
            blockerDecisions,
            conservationAudit,
            telemetry,
            detail,
            cycleLoops,
            PlanPolymorphismOverlay.empty
        );
    }

    public MaterializedProductionPlan(
        SolvedFlowResult.Status status,
        PlanningMode mode,
        List<TransientStep> transientSteps,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldResourcesAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus,
        List<StackKey> newFacilitiesToBuild,
        List<SteadyStateStep> steadySteps,
        Map<StackKey, Double> steadyWorldInputRates,
        Map<StackKey, Double> steadyAssumedRates,
        Map<StackKey, Double> steadyByproductRates,
        List<SteadyMachineRequirement> steadyMachines,
        List<BlockerDecision> blockerDecisions,
        ConservationAudit conservationAudit,
        SolveTelemetry telemetry,
        String detail,
        List<MaterializedCycleLoop> cycleLoops,
        PlanPolymorphismOverlay polymorphismOverlay
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.transientSteps = List.copyOf(transientSteps);
        this.ownedStockUsed = Collections.unmodifiableMap(new LinkedHashMap<>(ownedStockUsed));
        this.worldResourcesAcquired = Collections.unmodifiableMap(new LinkedHashMap<>(worldResourcesAcquired));
        this.assumedResources = Collections.unmodifiableMap(new LinkedHashMap<>(assumedResources));
        this.transientSurplus = Collections.unmodifiableMap(new LinkedHashMap<>(transientSurplus));
        this.newFacilitiesToBuild = List.copyOf(newFacilitiesToBuild);
        this.steadySteps = List.copyOf(steadySteps);
        this.steadyWorldInputRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyWorldInputRates));
        this.steadyAssumedRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyAssumedRates));
        this.steadyByproductRates = Collections.unmodifiableMap(new LinkedHashMap<>(steadyByproductRates));
        this.steadyMachines = List.copyOf(steadyMachines);
        this.blockerDecisions = List.copyOf(blockerDecisions);
        this.conservationAudit = Objects.requireNonNull(conservationAudit, "conservationAudit");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.detail = Objects.requireNonNull(detail, "detail");
        this.cycleLoops = List.copyOf(cycleLoops);
        this.polymorphismOverlay = Objects.requireNonNull(polymorphismOverlay, "polymorphismOverlay");
    }

    public PlanPolymorphismOverlay polymorphismOverlay() {
        return polymorphismOverlay;
    }

    public MaterializedProductionPlan withPolymorphismOverlay(PlanPolymorphismOverlay overlay) {
        Objects.requireNonNull(overlay, "overlay");
        return new MaterializedProductionPlan(
            status,
            mode,
            transientSteps,
            ownedStockUsed,
            worldResourcesAcquired,
            assumedResources,
            transientSurplus,
            newFacilitiesToBuild,
            steadySteps,
            steadyWorldInputRates,
            steadyAssumedRates,
            steadyByproductRates,
            steadyMachines,
            blockerDecisions,
            conservationAudit,
            telemetry,
            detail,
            cycleLoops,
            overlay
        );
    }

    public List<MaterializedCycleLoop> cycleLoops() {
        return cycleLoops;
    }

    public SolvedFlowResult.Status status() {
        return status;
    }

    public boolean isFeasible() {
        return status == SolvedFlowResult.Status.optimal
                || status == SolvedFlowResult.Status.optimalWithAssumptions
                || status == SolvedFlowResult.Status.feasibleHeuristic;
    }

    public PlanningMode mode() {
        return mode;
    }

    public List<TransientStep> transientSteps() {
        return transientSteps;
    }

    public Map<StackKey, Long> ownedStockUsed() {
        return ownedStockUsed;
    }

    public Map<StackKey, Long> worldResourcesAcquired() {
        return worldResourcesAcquired;
    }

    public Map<StackKey, Long> assumedResources() {
        return assumedResources;
    }

    public Map<StackKey, Long> transientSurplus() {
        return transientSurplus;
    }

    public List<StackKey> newFacilitiesToBuild() {
        return newFacilitiesToBuild;
    }

    public List<SteadyStateStep> steadySteps() {
        return steadySteps;
    }

    public Map<StackKey, Double> steadyWorldInputRates() {
        return steadyWorldInputRates;
    }

    public Map<StackKey, Double> steadyAssumedRates() {
        return steadyAssumedRates;
    }

    public Map<StackKey, Double> steadyByproductRates() {
        return steadyByproductRates;
    }

    public List<SteadyMachineRequirement> steadyMachines() {
        return steadyMachines;
    }

    public List<BlockerDecision> blockerDecisions() {
        return blockerDecisions;
    }

    public ConservationAudit conservationAudit() {
        return conservationAudit;
    }

    public SolveTelemetry telemetry() {
        return telemetry;
    }

    public String detail() {
        return detail;
    }
}
