package dev.vfyjxf.cirrus.api.recipe.execution.interaction;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Set;

public record ExecutionInteraction(Namespace interactionId, InteractionApi interactionApi) {

    public ExecutionPlanningSnapshot planningSnapshot() {
        return interactionApi.planningSnapshot();
    }

    public Set<StackKey> providedFacilities() {
        return interactionApi.providedFacilities();
    }
}
