package dev.vfyjxf.cirrus.api.planning.plan;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

public record CraftStep(
    String stepId,
    List<String> dependsOnStepIds,
    CompiledRecipeKey recipeKey,
    long batches,
    Optional<MachineEntry> chosenMachine,
    boolean executedByAutomation,
    Map<Integer, SlotBinding> slotBindings,
    Map<Integer, StackKey> catalystBindings,
    CostVector stepCost,
    Optional<ResourceEquivalence> outputEquivalence
) implements PlanStep {

    public CraftStep(
        String stepId,
        List<String> dependsOnStepIds,
        CompiledRecipeKey recipeKey,
        long batches,
        Optional<MachineEntry> chosenMachine,
        boolean executedByAutomation,
        Map<Integer, SlotBinding> slotBindings,
        Map<Integer, StackKey> catalystBindings,
        CostVector stepCost
    ) {
        this(
            stepId,
            dependsOnStepIds,
            recipeKey,
            batches,
            chosenMachine,
            executedByAutomation,
            slotBindings,
            catalystBindings,
            stepCost,
            Optional.empty()
        );
    }

    public CraftStep {
        Objects.requireNonNull(stepId, "stepId");
        Objects.requireNonNull(dependsOnStepIds, "dependsOnStepIds");
        Objects.requireNonNull(recipeKey, "recipeKey");
        Objects.requireNonNull(chosenMachine, "chosenMachine");
        Objects.requireNonNull(slotBindings, "slotBindings");
        Objects.requireNonNull(catalystBindings, "catalystBindings");
        Objects.requireNonNull(stepCost, "stepCost");
        Objects.requireNonNull(outputEquivalence, "outputEquivalence");
        dependsOnStepIds = List.copyOf(dependsOnStepIds);
        slotBindings = sortedIntMap(slotBindings);
        catalystBindings = sortedIntMap(catalystBindings);
    }

    private static <V> Map<Integer, V> sortedIntMap(Map<Integer, V> source) {
        if (source.isEmpty()) return Map.of();
        TreeMap<Integer, V> sorted = new TreeMap<>();
        for (var e : source.entrySet()) {
            sorted.put(Objects.requireNonNull(e.getKey()), Objects.requireNonNull(e.getValue()));
        }
        return Collections.unmodifiableMap(sorted);
    }
}
