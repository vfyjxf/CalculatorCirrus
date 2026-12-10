package dev.vfyjxf.cirrus.recipe.execution;

import dev.vfyjxf.cirrus.api.content.stock.Stock;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusCatalogAdapter;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Execution-time conditioning pass that adapts a declarative calculator {@link ProductionPlan}
 * to the live execution environment before it is lowered into {@code InteractionStep}s.
 *
 * <p>Specifically, when a facility required by a {@link ProvisionMachineStep} is already available
 * (for example, the player already has a Crafting Table open, owns the facility in
 * {@code WorldFacilityRegistry}, or carries it in live inventory while targeting another item),
 * this pass prunes the redundant {@link ProvisionMachineStep} and runs a mass-conserving
 * reverse-topological demand pass to remove dead machine-crafting subtrees and shrink any shared
 * upstream batches (such as extra planks/logs only needed to craft the redundant table).</p>
 */
public final class ExecutionPlanConditioner {

    /**
     * Live execution environment observed when lowering a {@link ProductionPlan} for execution.
     */
    public record Environment(
        Set<StackKey> availableFacilities,
        @Nullable Stock liveStock,
        Set<StackKey> targetResources
    ) {
        public static final Environment empty = new Environment(Set.of(), null, Set.of());

        public Environment {
            availableFacilities = availableFacilities == null ? Set.of() : Set.copyOf(availableFacilities);
            targetResources = targetResources == null ? Set.of() : Set.copyOf(targetResources);
        }

        public boolean isFacilityAvailable(StackKey facilityKey) {
            if (facilityKey == null) {
                return false;
            }
            if (availableFacilities.contains(facilityKey)) {
                return true;
            }
            if (liveStock != null && !targetResources.contains(facilityKey)) {
                return stockHasFacility(liveStock, facilityKey);
            }
            return false;
        }

        private static boolean stockHasFacility(Stock stock, StackKey key) {
            try {
                ContentStack<?, ?> stack = key.stack();
                return stack != null && !stack.isEmpty() && stock.countMatching(stack) > 0L;
            } catch (RuntimeException ignored) {
                return false;
            }
        }
    }

    /** Per-batch stoichiometry of a recipe used for mass-conserving upstream batch recomputation. */
    public record RecipeStoichiometry(
        List<InputRate> inputs,
        List<OutputRate> outputs,
        List<StackKey> catalysts
    ) {
        public record InputRate(@Nullable StackKey exactKey, @Nullable InputContent inputContent, long amountPerBatch) {}

        public record OutputRate(StackKey resource, long amountPerBatch) {}
    }

    @FunctionalInterface
    public interface StoichiometryResolver {
        Optional<RecipeStoichiometry> resolve(
            CompiledRecipeKey recipeKey,
            Map<Integer, SlotBinding> slotBindings,
            Map<Integer, StackKey> catalystBindings
        );
    }

    private record DemandEntry(@Nullable StackKey exactKey, @Nullable InputContent inputContent, long amount) {
        boolean matchesOutput(StackKey outputKey) {
            if (exactKey != null && exactKey.equals(outputKey)) {
                return true;
            }
            if (inputContent != null) {
                try {
                    ContentStack<?, ?> stack = outputKey.stack();
                    if (stack != null && !stack.isEmpty() && inputContent.satisfy(stack)) {
                        return true;
                    }
                } catch (RuntimeException ignored) {}
            }
            return false;
        }
    }

    private record StepDemands(List<DemandEntry> demands, boolean fullyResolved) {
        static final StepDemands unresolved = new StepDemands(List.of(), false);
        static final StepDemands emptyResolved = new StepDemands(List.of(), true);
    }

    private ExecutionPlanConditioner() {}

    public static ProductionPlan condition(
        ProductionPlan plan,
        Environment environment,
        Function<CompiledRecipeKey, Optional<RecipeEntry<?>>> recipeResolver
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(recipeResolver, "recipeResolver");
        return condition(plan, environment, defaultStoichiometryResolver(recipeResolver));
    }

    public static ProductionPlan condition(
        ProductionPlan plan,
        Environment environment,
        StoichiometryResolver stoichiometryResolver
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(stoichiometryResolver, "stoichiometryResolver");

        List<PlanStep> steps = plan.steps();
        if (steps.isEmpty()) {
            return plan;
        }

        // Pass 1: find ProvisionMachineSteps already satisfied by the live execution environment.
        Set<String> satisfiedProvisionIds = new LinkedHashSet<>();
        Set<StackKey> satisfiedFacilityKeys = new LinkedHashSet<>();
        for (PlanStep step : steps) {
            if (step instanceof ProvisionMachineStep pm) {
                Optional<StackKey> keyOpt = pm.machine().contentKey();
                if (keyOpt.isPresent() && environment.isFacilityAvailable(keyOpt.get())) {
                    satisfiedProvisionIds.add(pm.stepId());
                    satisfiedFacilityKeys.add(keyOpt.get());
                }
            }
        }
        if (satisfiedProvisionIds.isEmpty()) {
            return plan;
        }

        // Index steps & dependency graph.
        Map<String, PlanStep> stepById = new LinkedHashMap<>(steps.size() * 2);
        Map<String, Set<String>> originalConsumers = new HashMap<>(steps.size() * 2);
        for (PlanStep step : steps) {
            stepById.put(step.stepId(), step);
            originalConsumers.put(step.stepId(), new LinkedHashSet<>());
        }
        for (PlanStep step : steps) {
            for (String depId : step.dependsOnStepIds()) {
                Set<String> consumers = originalConsumers.get(depId);
                if (consumers != null) {
                    consumers.add(step.stepId());
                }
            }
        }

        // Identify plan target sinks (steps that no other step in the original plan depends on,
        // excluding satisfied ProvisionMachineSteps).
        Set<String> originalSinks = new HashSet<>();
        for (PlanStep step : steps) {
            if (satisfiedProvisionIds.contains(step.stepId())) {
                continue;
            }
            Set<String> consumers = originalConsumers.get(step.stepId());
            if (consumers == null || consumers.isEmpty()) {
                originalSinks.add(step.stepId());
            }
        }

        List<PlanStep> topoOrder = topologicalOrder(steps, stepById);

        // Pass 2: reverse-topological demand propagation & mass-conserving pruning/batch shrinking.
        Set<String> keptStepIds = new HashSet<>();
        Set<String> changedStepIds = new HashSet<>(satisfiedProvisionIds);
        Map<String, Long> effectiveQuantities = new HashMap<>();
        Map<String, StepDemands> demandsByStep = new HashMap<>();

        for (int i = topoOrder.size() - 1; i >= 0; i--) {
            PlanStep step = topoOrder.get(i);
            String stepId = step.stepId();
            if (satisfiedProvisionIds.contains(stepId)) {
                continue;
            }

            boolean isSink = originalSinks.contains(stepId);
            Set<String> origConsumers = originalConsumers.getOrDefault(stepId, Set.of());
            List<String> activeConsumers = new ArrayList<>();
            boolean anyOrigConsumerChanged = false;
            for (String consumerId : origConsumers) {
                if (keptStepIds.contains(consumerId)) {
                    activeConsumers.add(consumerId);
                }
                if (changedStepIds.contains(consumerId)) {
                    anyOrigConsumerChanged = true;
                }
            }

            if (!isSink && activeConsumers.isEmpty()) {
                // Dead prerequisite subtree: no remaining step depends on this step.
                changedStepIds.add(stepId);
                continue;
            }

            if (isSink || !anyOrigConsumerChanged) {
                long origQty = stepQuantity(step);
                keptStepIds.add(stepId);
                effectiveQuantities.put(stepId, origQty);
                demandsByStep.put(stepId, computeStepDemands(step, origQty, stoichiometryResolver));
                continue;
            }

            // At least one consumer was pruned or shrunk: recompute exact needed batches/amount.
            switch (step) {
                case CraftStep craft -> {
                    long recomputed = recomputeProducerBatches(
                        craft.recipeKey(),
                        craft.slotBindings(),
                        craft.catalystBindings(),
                        craft.batches(),
                        activeConsumers,
                        stepById,
                        demandsByStep,
                        stoichiometryResolver
                    );
                    if (recomputed <= 0L) {
                        changedStepIds.add(stepId);
                    } else {
                        keptStepIds.add(stepId);
                        effectiveQuantities.put(stepId, recomputed);
                        if (recomputed < craft.batches()) {
                            changedStepIds.add(stepId);
                        }
                        demandsByStep.put(stepId, computeStepDemands(craft, recomputed, stoichiometryResolver));
                    }
                }
                case ConvertStep convert -> {
                    long recomputed = recomputeProducerBatches(
                        convert.conversionRecipeKey(),
                        convert.slotBindings(),
                        Map.of(),
                        convert.batches(),
                        activeConsumers,
                        stepById,
                        demandsByStep,
                        stoichiometryResolver
                    );
                    if (recomputed <= 0L) {
                        changedStepIds.add(stepId);
                    } else {
                        keptStepIds.add(stepId);
                        effectiveQuantities.put(stepId, recomputed);
                        if (recomputed < convert.batches()) {
                            changedStepIds.add(stepId);
                        }
                        demandsByStep.put(stepId, computeStepDemands(convert, recomputed, stoichiometryResolver));
                    }
                }
                case AcquireStep acquire -> {
                    long recomputed = recomputeAcquireAmount(
                        acquire,
                        activeConsumers,
                        stepById,
                        demandsByStep
                    );
                    if (recomputed <= 0L) {
                        changedStepIds.add(stepId);
                    } else {
                        keptStepIds.add(stepId);
                        effectiveQuantities.put(stepId, recomputed);
                        if (recomputed < acquire.amount()) {
                            changedStepIds.add(stepId);
                        }
                        demandsByStep.put(stepId, StepDemands.emptyResolved);
                    }
                }
                default -> {
                    long origQty = stepQuantity(step);
                    keptStepIds.add(stepId);
                    effectiveQuantities.put(stepId, origQty);
                    demandsByStep.put(stepId, computeStepDemands(step, origQty, stoichiometryResolver));
                }
            }
        }

        // Pass 3: rebuild steps preserving original order and stripping pruned dependency IDs.
        List<PlanStep> conditionedSteps = new ArrayList<>(keptStepIds.size());
        for (PlanStep step : steps) {
            if (!keptStepIds.contains(step.stepId())) {
                continue;
            }
            List<String> cleanedDeps = filterDeps(step.dependsOnStepIds(), keptStepIds);
            long qty = effectiveQuantities.getOrDefault(step.stepId(), stepQuantity(step));
            conditionedSteps.add(rebuildStep(step, cleanedDeps, qty));
        }

        PreparationSummary conditionedPrep = prunePreparation(plan.preparation(), satisfiedFacilityKeys);
        return new ProductionPlan(
            plan.planId(),
            plan.strategyLabelKey(),
            conditionedSteps,
            conditionedPrep,
            plan.surplusByproducts(),
            plan.totalCost(),
            plan.certificate()
        );
    }

    private static long recomputeProducerBatches(
        CompiledRecipeKey recipeKey,
        Map<Integer, SlotBinding> slotBindings,
        Map<Integer, StackKey> catalystBindings,
        long originalBatches,
        List<String> activeConsumers,
        Map<String, PlanStep> stepById,
        Map<String, StepDemands> demandsByStep,
        StoichiometryResolver stoichiometryResolver
    ) {
        if (originalBatches <= 0L) {
            return 0L;
        }
        Optional<RecipeStoichiometry> stoichOpt = stoichiometryResolver.resolve(recipeKey, slotBindings, catalystBindings);
        if (stoichOpt.isEmpty() || stoichOpt.get().outputs().isEmpty()) {
            return originalBatches;
        }
        List<RecipeStoichiometry.OutputRate> outputs = stoichOpt.get().outputs();
        for (String consumerId : activeConsumers) {
            StepDemands consumerDemands = demandsByStep.get(consumerId);
            if (consumerDemands == null || !consumerDemands.fullyResolved()) {
                return originalBatches;
            }
        }

        long maxNeededBatches = 0L;
        for (RecipeStoichiometry.OutputRate output : outputs) {
            if (output.amountPerBatch() <= 0L) {
                continue;
            }
            long totalDemand = 0L;
            for (String consumerId : activeConsumers) {
                StepDemands consumerDemands = demandsByStep.get(consumerId);
                if (consumerDemands == null) {
                    continue;
                }
                for (DemandEntry demand : consumerDemands.demands()) {
                    if (demand.matchesOutput(output.resource())) {
                        totalDemand = SafeMath.addSaturating(totalDemand, demand.amount());
                    }
                }
            }
            if (totalDemand > 0L) {
                long batches = ceilDiv(totalDemand, output.amountPerBatch());
                maxNeededBatches = Math.max(maxNeededBatches, batches);
            }
        }
        if (maxNeededBatches <= 0L) {
            // Check if any remaining consumer is a structural machine/setup step we shouldn't starve.
            for (String consumerId : activeConsumers) {
                PlanStep consumer = stepById.get(consumerId);
                if (consumer instanceof SetupLineStep || consumer instanceof CycleLoopStep) {
                    return originalBatches;
                }
            }
            return 0L;
        }
        return Math.min(originalBatches, maxNeededBatches);
    }

    private static long recomputeAcquireAmount(
        AcquireStep acquire,
        List<String> activeConsumers,
        Map<String, PlanStep> stepById,
        Map<String, StepDemands> demandsByStep
    ) {
        if (acquire.amount() <= 0L) {
            return 0L;
        }
        for (String consumerId : activeConsumers) {
            StepDemands consumerDemands = demandsByStep.get(consumerId);
            if (consumerDemands == null || !consumerDemands.fullyResolved()) {
                return acquire.amount();
            }
        }
        long totalDemand = 0L;
        for (String consumerId : activeConsumers) {
            StepDemands consumerDemands = demandsByStep.get(consumerId);
            if (consumerDemands == null) {
                continue;
            }
            for (DemandEntry demand : consumerDemands.demands()) {
                if (demand.matchesOutput(acquire.resource())) {
                    totalDemand = SafeMath.addSaturating(totalDemand, demand.amount());
                }
            }
        }
        if (totalDemand <= 0L) {
            for (String consumerId : activeConsumers) {
                PlanStep consumer = stepById.get(consumerId);
                if (consumer instanceof SetupLineStep || consumer instanceof CycleLoopStep) {
                    return acquire.amount();
                }
            }
            return 0L;
        }
        return Math.min(acquire.amount(), totalDemand);
    }

    private static StepDemands computeStepDemands(
        PlanStep step,
        long effectiveQty,
        StoichiometryResolver stoichiometryResolver
    ) {
        return switch (step) {
            case CraftStep craft -> computeRecipeDemands(
                craft.recipeKey(),
                craft.slotBindings(),
                craft.catalystBindings(),
                effectiveQty,
                stoichiometryResolver
            );
            case ConvertStep convert -> computeRecipeDemands(
                convert.conversionRecipeKey(),
                convert.slotBindings(),
                Map.of(),
                effectiveQty,
                stoichiometryResolver
            );
            case ProvisionMachineStep pm -> {
                Optional<StackKey> keyOpt = pm.machine().contentKey();
                if (keyOpt.isEmpty()) {
                    yield StepDemands.unresolved;
                }
                yield new StepDemands(
                    List.of(new DemandEntry(keyOpt.get(), null, Math.max(1L, pm.countToBuild()))),
                    true
                );
            }
            case AcquireStep ignored -> StepDemands.emptyResolved;
            case LinePullStep ignored -> StepDemands.emptyResolved;
            case CycleLoopStep ignored -> StepDemands.unresolved;
            case SetupLineStep ignored -> StepDemands.unresolved;
        };
    }

    private static StepDemands computeRecipeDemands(
        CompiledRecipeKey recipeKey,
        Map<Integer, SlotBinding> slotBindings,
        Map<Integer, StackKey> catalystBindings,
        long batches,
        StoichiometryResolver stoichiometryResolver
    ) {
        Optional<RecipeStoichiometry> stoichOpt = stoichiometryResolver.resolve(recipeKey, slotBindings, catalystBindings);
        if (stoichOpt.isEmpty()) {
            return StepDemands.unresolved;
        }
        RecipeStoichiometry stoich = stoichOpt.get();
        List<DemandEntry> demands = new ArrayList<>(stoich.inputs().size() + stoich.catalysts().size());
        for (RecipeStoichiometry.InputRate input : stoich.inputs()) {
            if (input.amountPerBatch() <= 0L) {
                continue;
            }
            long total = SafeMath.mulSaturating(input.amountPerBatch(), Math.max(1L, batches));
            demands.add(new DemandEntry(input.exactKey(), input.inputContent(), total));
        }
        for (StackKey catalyst : stoich.catalysts()) {
            demands.add(new DemandEntry(catalyst, null, 1L));
        }
        return new StepDemands(demands, true);
    }

    private static StoichiometryResolver defaultStoichiometryResolver(
        Function<CompiledRecipeKey, Optional<RecipeEntry<?>>> recipeResolver
    ) {
        return (recipeKey, slotBindings, catalystBindings) -> {
            Optional<RecipeEntry<?>> entryOpt = recipeResolver.apply(recipeKey);
            if (entryOpt.isEmpty()) {
                return Optional.empty();
            }
            Optional<CirrusCatalogAdapter.RecipeContentSource> srcOpt = CirrusCatalogAdapter.contentSource(entryOpt.get());
            if (srcOpt.isEmpty()) {
                return Optional.empty();
            }
            CirrusCatalogAdapter.RecipeContentSource src = srcOpt.get();
            List<RecipeStoichiometry.InputRate> inputs = new ArrayList<>();
            List<StackKey> catalysts = new ArrayList<>();
            int consumedIdx = 0;
            int catIdx = 0;
            for (InputContent in : src.inputs()) {
                if (in == null || in.isEmpty() || in instanceof ValueContent<?>) {
                    continue;
                }
                if (in.notConsumed()) {
                    StackKey boundCat = catalystBindings.get(catIdx++);
                    if (boundCat != null) {
                        catalysts.add(boundCat);
                    } else if (in instanceof StackContent<?, ?> sc && sc.content().notEmpty()) {
                        catalysts.add(sc.content().key());
                    }
                    continue;
                }
                long amount = in.amount();
                if (amount <= 0L) {
                    consumedIdx++;
                    continue;
                }
                SlotBinding binding = slotBindings.get(consumedIdx++);
                StackKey exactKey = null;
                if (binding != null && binding.chosenResource() != null) {
                    exactKey = binding.chosenResource();
                } else if (in instanceof StackContent<?, ?> sc && sc.content().notEmpty()) {
                    exactKey = sc.content().key();
                }
                inputs.add(new RecipeStoichiometry.InputRate(exactKey, in, amount));
            }
            List<RecipeStoichiometry.OutputRate> outputs = new ArrayList<>();
            for (OutputContent out : src.outputs()) {
                if (out == null || out.isEmpty() || out instanceof ValueContent<?>) {
                    continue;
                }
                RawOutputSlot mapped = CirrusContentBridge.mapOutput(out).slot();
                if (mapped != null && mapped.amount() > 0L) {
                    outputs.add(new RecipeStoichiometry.OutputRate(mapped.resource(), mapped.amount()));
                }
            }
            if (outputs.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new RecipeStoichiometry(inputs, outputs, catalysts));
        };
    }

    private static List<PlanStep> topologicalOrder(List<PlanStep> steps, Map<String, PlanStep> stepById) {
        Map<String, Integer> inDegree = new HashMap<>(steps.size() * 2);
        Map<String, List<String>> dependents = new HashMap<>(steps.size() * 2);
        for (PlanStep step : steps) {
            inDegree.put(step.stepId(), 0);
            dependents.put(step.stepId(), new ArrayList<>());
        }
        for (PlanStep step : steps) {
            int deg = 0;
            for (String depId : step.dependsOnStepIds()) {
                List<String> depList = dependents.get(depId);
                if (depList != null && !depId.equals(step.stepId())) {
                    depList.add(step.stepId());
                    deg++;
                }
            }
            inDegree.put(step.stepId(), deg);
        }
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (PlanStep step : steps) {
            if (inDegree.getOrDefault(step.stepId(), 0) == 0) {
                queue.add(step.stepId());
            }
        }
        List<PlanStep> ordered = new ArrayList<>(steps.size());
        Set<String> emitted = new HashSet<>(steps.size() * 2);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (!emitted.add(id)) {
                continue;
            }
            PlanStep step = stepById.get(id);
            if (step != null) {
                ordered.add(step);
            }
            for (String nextId : dependents.getOrDefault(id, List.of())) {
                int nextDeg = inDegree.getOrDefault(nextId, 0) - 1;
                inDegree.put(nextId, nextDeg);
                if (nextDeg == 0) {
                    queue.add(nextId);
                }
            }
        }
        if (ordered.size() < steps.size()) {
            for (PlanStep step : steps) {
                if (emitted.add(step.stepId())) {
                    ordered.add(step);
                }
            }
        }
        return ordered;
    }

    private static List<String> filterDeps(List<String> deps, Set<String> keptStepIds) {
        if (deps.isEmpty()) {
            return List.of();
        }
        List<String> filtered = new ArrayList<>(deps.size());
        for (String dep : deps) {
            if (keptStepIds.contains(dep)) {
                filtered.add(dep);
            }
        }
        return filtered;
    }

    private static PlanStep rebuildStep(PlanStep step, List<String> cleanedDeps, long quantity) {
        return switch (step) {
            case CraftStep craft -> new CraftStep(
                craft.stepId(),
                cleanedDeps,
                craft.recipeKey(),
                Math.max(1L, quantity),
                craft.chosenMachine(),
                craft.executedByAutomation(),
                craft.slotBindings(),
                craft.catalystBindings(),
                craft.stepCost(),
                craft.outputEquivalence()
            );
            case ConvertStep convert -> new ConvertStep(
                convert.stepId(),
                cleanedDeps,
                convert.conversionRecipeKey(),
                Math.max(1L, quantity),
                convert.slotBindings(),
                convert.stepCost()
            );
            case AcquireStep acquire -> new AcquireStep(
                acquire.stepId(),
                cleanedDeps,
                acquire.resource(),
                Math.max(1L, quantity),
                acquire.acquisitionKind(),
                acquire.stepCost(),
                acquire.tripEpisodeId(),
                acquire.fixedTripHumanSeconds(),
                acquire.equivalence()
            );
            case ProvisionMachineStep pm -> new ProvisionMachineStep(
                pm.stepId(),
                cleanedDeps,
                pm.machine(),
                pm.satisfiedCapability(),
                pm.countToBuild(),
                !cleanedDeps.isEmpty() && pm.craftedByPredecessorSteps(),
                pm.stepCost()
            );
            case CycleLoopStep cl -> new CycleLoopStep(
                cl.stepId(),
                cleanedDeps,
                cl.macroKey(),
                cl.iterations(),
                cl.workingSeedAmounts(),
                cl.singleIterationTemplate(),
                cl.netDeltaPerIteration(),
                cl.stepCost()
            );
            case SetupLineStep sl -> new SetupLineStep(
                sl.stepId(),
                cleanedDeps,
                sl.systemId(),
                sl.primaryMachine(),
                sl.targetOutput(),
                sl.stepCost()
            );
            case LinePullStep lp -> new LinePullStep(
                lp.stepId(),
                cleanedDeps,
                lp.lineId(),
                lp.resource(),
                lp.amount(),
                lp.stepCost()
            );
        };
    }

    private static PreparationSummary prunePreparation(
        PreparationSummary prep,
        Set<StackKey> satisfiedFacilityKeys
    ) {
        if (prep.machinesToProvision().isEmpty() || satisfiedFacilityKeys.isEmpty()) {
            return prep;
        }
        Map<MachineEntry, Integer> remaining = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<MachineEntry, Integer> entry : prep.machinesToProvision().entrySet()) {
            Optional<StackKey> keyOpt = entry.getKey().contentKey();
            if (keyOpt.isPresent() && satisfiedFacilityKeys.contains(keyOpt.get())) {
                changed = true;
                continue;
            }
            remaining.put(entry.getKey(), entry.getValue());
        }
        if (!changed) {
            return prep;
        }
        return new PreparationSummary(
            prep.consumedFromInventory(),
            prep.toAcquireFromWorld(),
            remaining,
            prep.existingLinesUsed(),
            prep.catalystsRequired()
        );
    }

    private static long stepQuantity(PlanStep step) {
        return switch (step) {
            case CraftStep craft -> craft.batches();
            case ConvertStep convert -> convert.batches();
            case AcquireStep acquire -> acquire.amount();
            case ProvisionMachineStep pm -> pm.countToBuild();
            case CycleLoopStep cl -> cl.iterations();
            case LinePullStep lp -> lp.amount();
            case SetupLineStep ignored -> 1L;
        };
    }

    private static long ceilDiv(long numerator, long denominator) {
        if (numerator <= 0L || denominator <= 0L) {
            return 0L;
        }
        long q = numerator / denominator;
        long r = numerator % denominator;
        return r == 0L ? q : (q == Long.MAX_VALUE ? Long.MAX_VALUE : q + 1L);
    }
}
