package dev.vfyjxf.cirrus.api.planning.plan;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record AcquireStep(
    String stepId,
    List<String> dependsOnStepIds,
    StackKey resource,
    long amount,
    AcquisitionKind acquisitionKind,
    CostVector stepCost,
    String tripEpisodeId,
    double fixedTripHumanSeconds,
    Optional<ResourceEquivalence> equivalence
) implements PlanStep {

    public AcquireStep(
        String stepId,
        List<String> dependsOnStepIds,
        StackKey resource,
        long amount,
        AcquisitionKind acquisitionKind,
        CostVector stepCost
    ) {
        this(stepId, dependsOnStepIds, resource, amount, acquisitionKind, stepCost, "", 0.0, Optional.empty());
    }

    public AcquireStep(
        String stepId,
        List<String> dependsOnStepIds,
        StackKey resource,
        long amount,
        AcquisitionKind acquisitionKind,
        CostVector stepCost,
        String tripEpisodeId,
        double fixedTripHumanSeconds
    ) {
        this(
            stepId,
            dependsOnStepIds,
            resource,
            amount,
            acquisitionKind,
            stepCost,
            tripEpisodeId,
            fixedTripHumanSeconds,
            Optional.empty()
        );
    }

    public AcquireStep {
        Objects.requireNonNull(stepId, "stepId");
        Objects.requireNonNull(dependsOnStepIds, "dependsOnStepIds");
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(acquisitionKind, "acquisitionKind");
        Objects.requireNonNull(stepCost, "stepCost");
        Objects.requireNonNull(tripEpisodeId, "tripEpisodeId");
        Objects.requireNonNull(equivalence, "equivalence");
        if (!Double.isFinite(fixedTripHumanSeconds) || fixedTripHumanSeconds < 0.0) {
            throw new IllegalArgumentException("fixedTripHumanSeconds must be finite >= 0, got " + fixedTripHumanSeconds);
        }
        dependsOnStepIds = List.copyOf(dependsOnStepIds);
    }
}
