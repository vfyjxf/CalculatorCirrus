package dev.vfyjxf.cirrus.api.planning.human;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Strongly-typed route comparison descriptor attached to a {@link DecisionPrompt} when the
 * planning engine surfaces a multi-channel route fork, source-boundary / hidden-time shortcut,
 * or heavy-facility readiness confirmation.
 *
 * <p>Eliminates string-parsing heuristics in UI resolvers and lets the decision workbench render
 * compact OreUI facility strips, net material diffs, and accurate DAG beacon anchors directly
 * from typed {@link ComponentStackKey} and {@link CompiledRecipeKey} references.
 */
public record RouteForkDescriptor(
    ComponentStackKey divergenceResource,
    ComponentStackKey primaryTarget,
    boolean blockingPause,
    List<RouteOptionSummary> options
) {

    public record RouteOptionSummary(
        String optionId,
        Namespace systemId,
        CompiledRecipeKey divergenceRecipe,
        List<ComponentStackKey> unownedFacilityItems,
        List<ComponentStackKey> allFacilityItems,
        Map<ComponentStackKey, Long> baseMaterialDelta,
        List<ComponentStackKey> unpromotedLeafSources,
        boolean usesHiddenTimeOrExotic,
        boolean recommended,
        double relativeGapToBest,
        double totalHonestCost,
        double newChannelSetupCost,
        int craftStepCount,
        @Nullable String bulkOwnOptionId,
        @Nullable String banOptionId
    ) {
        public RouteOptionSummary {
            Objects.requireNonNull(optionId, "optionId");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(divergenceRecipe, "divergenceRecipe");
            Objects.requireNonNull(unownedFacilityItems, "unownedFacilityItems");
            Objects.requireNonNull(allFacilityItems, "allFacilityItems");
            Objects.requireNonNull(baseMaterialDelta, "baseMaterialDelta");
            Objects.requireNonNull(unpromotedLeafSources, "unpromotedLeafSources");
            unownedFacilityItems = List.copyOf(unownedFacilityItems);
            allFacilityItems = List.copyOf(allFacilityItems);
            baseMaterialDelta = Collections.unmodifiableMap(new LinkedHashMap<>(baseMaterialDelta));
            unpromotedLeafSources = List.copyOf(unpromotedLeafSources);
        }
    }

    public RouteForkDescriptor {
        Objects.requireNonNull(divergenceResource, "divergenceResource");
        Objects.requireNonNull(primaryTarget, "primaryTarget");
        Objects.requireNonNull(options, "options");
        options = List.copyOf(options);
    }

    public boolean divergesUpstreamFromTarget() {
        return !divergenceResource.equals(primaryTarget);
    }
}
