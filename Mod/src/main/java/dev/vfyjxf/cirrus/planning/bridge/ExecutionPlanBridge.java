package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.execution.InputBinding;
import dev.vfyjxf.cirrus.api.recipe.execution.OutputBinding;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

public final class ExecutionPlanBridge {

    private static final int maxUnrollCycleIters = 64;

    public enum TaskKind {
        acquire, provisionMachine, setupLine, linePull
    }

    public record TaskItem(String stepId, TaskKind kind, String subjectId, long amount) {
        public TaskItem {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(subjectId, "subjectId");
        }
    }

    public record RecipeBatch(
        String stepId,
        CompiledRecipeKey recipeKey,
        int times,
        List<InputBinding> inputs,
        List<OutputBinding> outputs,
        List<InputContent> catalysts
    ) {
        public RecipeBatch {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(recipeKey, "recipeKey");
            if (times <= 0) {
                throw new IllegalArgumentException("times must be > 0, got " + times);
            }
            inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
            outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
            catalysts = List.copyOf(Objects.requireNonNull(catalysts, "catalysts"));
        }
    }

    public record ExecutionOutline(String planId, List<RecipeBatch> batches, List<TaskItem> tasks) {
        public ExecutionOutline {
            Objects.requireNonNull(planId, "planId");
            batches = List.copyOf(Objects.requireNonNull(batches, "batches"));
            tasks = List.copyOf(Objects.requireNonNull(tasks, "tasks"));
        }
    }

    private ExecutionPlanBridge() {}

    public static Optional<RecipeEntry<?>> resolveEntry(
        CompiledRecipeGraph graph,
        CompiledRecipeKey key,
        List<RecipeEntry<?>> entriesBySourceRef
    ) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(key, "key");
        if (entriesBySourceRef == null || entriesBySourceRef.isEmpty()) {
            return Optional.empty();
        }
        Optional<CompiledRecipe> compiled = graph.recipeByKey(key);
        if (compiled.isEmpty()) {
            return Optional.empty();
        }
        long ref = graph.sourceRefOf(compiled.get().compactId());
        if (ref <= 0L || ref > entriesBySourceRef.size()) {
            return Optional.empty();
        }
        return Optional.ofNullable(entriesBySourceRef.get((int) (ref - 1L)));
    }

    public static Optional<CompiledRecipeKey> resolveRecipeKey(
        CompiledRecipeGraph graph,
        @Nullable RecipeEntry<?> entry,
        List<RecipeEntry<?>> entriesBySourceRef
    ) {
        Objects.requireNonNull(graph, "graph");
        if (entry == null) {
            return Optional.empty();
        }
        ResourceLocation safeId = safeRecipeId(entry);
        List<RecipeEntry<?>> entries = entriesBySourceRef == null ? List.of() : entriesBySourceRef;

        // Fast path: narrow via output producers first (O(producers) instead of O(all recipes)).
        Optional<CirrusCatalogAdapter.RecipeContentSource> contentSource = safeContentSource(entry);
        if (contentSource.isPresent()) {
            for (OutputContent output : contentSource.get().outputs()) {
                var mapped = CirrusContentBridge.mapOutput(output).slot();
                if (mapped == null) {
                    continue;
                }
                List<CompiledRecipe> producers = graph.producersOf(mapped.resource());
                if (!entries.isEmpty()) {
                    for (CompiledRecipe rec : producers) {
                        long ref = graph.sourceRefOf(rec.compactId());
                        if (ref > 0L
                                && ref <= entries.size()
                                && safeEntryEquals(entries.get((int) (ref - 1L)), entry)) {
                            return Optional.of(rec.key());
                        }
                    }
                }
                if (safeId != null) {
                    for (CompiledRecipe rec : producers) {
                        if (rec.key().explicitRecipeId().filter(safeId::equals).isPresent()) {
                            return Optional.of(rec.key());
                        }
                    }
                }
            }
        }

        // Fallback: guarded linear scan if contentSource was empty or output mapping differed.
        long targetRef = -1L;
        for (int i = 0, len = entries.size(); i < len; i++) {
            if (safeEntryEquals(entries.get(i), entry)) {
                targetRef = i + 1L;
                break;
            }
        }
        if (targetRef > 0L) {
            int total = graph.stats().compiledRecipes();
            for (int cid = 0; cid < total; cid++) {
                if (graph.sourceRefOf(cid) == targetRef) {
                    Optional<CompiledRecipe> rec = graph.recipeByCompactId(cid);
                    if (rec.isPresent()) {
                        return Optional.of(rec.get().key());
                    }
                }
            }
        }
        if (safeId != null) {
            int total = graph.stats().compiledRecipes();
            for (int cid = 0; cid < total; cid++) {
                Optional<CompiledRecipe> rec = graph.recipeByCompactId(cid);
                if (rec.isPresent() && rec.get().key().explicitRecipeId().filter(safeId::equals).isPresent()) {
                    return Optional.of(rec.get().key());
                }
            }
        }
        return Optional.empty();
    }

    private static @Nullable ResourceLocation safeRecipeId(RecipeEntry<?> entry) {
        try {
            return entry.id();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Optional<CirrusCatalogAdapter.RecipeContentSource> safeContentSource(RecipeEntry<?> entry) {
        try {
            return CirrusCatalogAdapter.contentSource(entry);
        } catch (RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    private static boolean safeEntryEquals(@Nullable RecipeEntry<?> left, @Nullable RecipeEntry<?> right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (left.system() != right.system()) {
            return false;
        }
        try {
            return left.equals(right);
        } catch (RuntimeException | LinkageError ignored) {
            return left.recipe() == right.recipe();
        }
    }

    public static ExecutionOutline buildOutline(
        ProductionPlan plan,
        Function<CompiledRecipeKey, Optional<RecipeEntry<?>>> recipeResolver
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(recipeResolver, "recipeResolver");

        List<RecipeBatch> batches = new ArrayList<>();
        List<TaskItem> tasks = new ArrayList<>();

        for (PlanStep step : plan.steps()) {
            switch (step) {
                case CraftStep cs -> appendRecipeBatches(
                    cs.stepId(),
                    cs.recipeKey(),
                    cs.batches(),
                    cs.slotBindings(),
                    cs.catalystBindings(),
                    recipeResolver,
                    batches
                );
                case ConvertStep cv -> appendRecipeBatches(
                    cv.stepId(),
                    cv.conversionRecipeKey(),
                    cv.batches(),
                    cv.slotBindings(),
                    Map.of(),
                    recipeResolver,
                    batches
                );
                case CycleLoopStep cl -> appendCycleLoop(cl, recipeResolver, batches);
                case AcquireStep ac ->
                    tasks.add(new TaskItem(ac.stepId(), TaskKind.acquire, ac.resource().displayId(), ac.amount()));
                case ProvisionMachineStep pm ->
                    tasks.add(new TaskItem(pm.stepId(), TaskKind.provisionMachine, pm.machine().canonicalKey(), pm.countToBuild()));
                case SetupLineStep sl ->
                    tasks.add(new TaskItem(sl.stepId(), TaskKind.setupLine, sl.primaryMachine().canonicalKey(), 1L));
                case LinePullStep lp ->
                    tasks.add(new TaskItem(lp.stepId(), TaskKind.linePull, lp.resource().displayId(), lp.amount()));
            }
        }
        return new ExecutionOutline(plan.planId(), batches, tasks);
    }

    private static void appendCycleLoop(
        CycleLoopStep cl,
        Function<CompiledRecipeKey, Optional<RecipeEntry<?>>> recipeResolver,
        List<RecipeBatch> out
    ) {
        List<CraftStep> template = cl.singleIterationTemplate();
        if (template.isEmpty() || cl.iterations() <= 0L) {
            return;
        }
        if (template.size() == 1) {
            CraftStep ts = template.get(0);
            long total = SafeMath.mulSaturating(ts.batches(), cl.iterations());
            appendRecipeBatches(
                cl.stepId() + ":" + ts.stepId(),
                ts.recipeKey(),
                total,
                ts.slotBindings(),
                ts.catalystBindings(),
                recipeResolver,
                out
            );
            return;
        }
        if (cl.iterations() <= maxUnrollCycleIters) {
            for (long iter = 0L; iter < cl.iterations(); iter++) {
                for (CraftStep ts : template) {
                    appendRecipeBatches(
                        cl.stepId() + "#" + iter + ":" + ts.stepId(),
                        ts.recipeKey(),
                        ts.batches(),
                        ts.slotBindings(),
                        ts.catalystBindings(),
                        recipeResolver,
                        out
                    );
                }
            }
            return;
        }
        // Interleaved chunked waves preserve multi-step cycle dependency ordering while bounding batch count.
        long baseWaveIters = cl.iterations() / maxUnrollCycleIters;
        long remainder = cl.iterations() % maxUnrollCycleIters;
        for (int wave = 0; wave < maxUnrollCycleIters; wave++) {
            long waveIters = baseWaveIters + (wave < remainder ? 1L : 0L);
            if (waveIters <= 0L) continue;
            for (CraftStep ts : template) {
                long waveBatches = SafeMath.mulSaturating(ts.batches(), waveIters);
                appendRecipeBatches(
                    cl.stepId() + "#w" + wave + ":" + ts.stepId(),
                    ts.recipeKey(),
                    waveBatches,
                    ts.slotBindings(),
                    ts.catalystBindings(),
                    recipeResolver,
                    out
                );
            }
        }
    }

    private static void appendRecipeBatches(
        String stepId,
        CompiledRecipeKey key,
        long totalBatches,
        Map<Integer, SlotBinding> slotBindings,
        Map<Integer, ComponentStackKey> catalystBindings,
        Function<CompiledRecipeKey, Optional<RecipeEntry<?>>> recipeResolver,
        List<RecipeBatch> out
    ) {
        if (totalBatches <= 0L) {
            return;
        }
        List<InputBinding> inputs = List.of();
        List<OutputBinding> outputs = List.of();
        List<InputContent> catalysts = List.of();

        Optional<RecipeEntry<?>> entry = recipeResolver.apply(key);
        if (entry.isPresent()) {
            Optional<CirrusCatalogAdapter.RecipeContentSource> srcOpt = CirrusCatalogAdapter.contentSource(entry.get());
            if (srcOpt.isPresent()) {
                CirrusCatalogAdapter.RecipeContentSource src = srcOpt.get();
                List<InputBinding> inList = new ArrayList<>();
                List<InputContent> catList = new ArrayList<>();
                Set<Integer> matchedSlots = slotBindings.isEmpty() ? Set.of() : new HashSet<>();
                Set<Integer> matchedCats = catalystBindings.isEmpty() ? Set.of() : new HashSet<>();
                int consumedIdx = 0;
                int catIdx = 0;
                for (InputContent in : src.inputs()) {
                    if (in == null || in.isEmpty() || in instanceof ValueContent<?>) continue;
                    if (in.notConsumed()) {
                        catList.add(bindCatalystInput(in, catIdx++, catalystBindings, matchedCats));
                    } else if (in.amount() > 0L) {
                        InputContent bound = bindConsumedInput(in, consumedIdx++, slotBindings, matchedSlots);
                        inList.add(new InputBinding(bound, bound.amount()));
                    }
                }
                List<OutputBinding> outList = new ArrayList<>();
                for (OutputContent o : src.outputs()) {
                    if (o instanceof StackContent<?, ?> stack && !stack.isEmpty() && stack.amount() > 0L) {
                        outList.add(new OutputBinding(stack.content(), stack.amount()));
                    }
                }
                inputs = inList;
                outputs = outList;
                catalysts = catList;
            }
        }

        long remaining = totalBatches;
        int chunk = 0;
        while (remaining > 0L) {
            int times = (int) Math.min(remaining, Integer.MAX_VALUE);
            String chunkId = chunk == 0 ? stepId : stepId + "_p" + chunk;
            out.add(new RecipeBatch(chunkId, key, times, inputs, outputs, catalysts));
            remaining -= times;
            chunk++;
        }
    }

    private static InputContent bindConsumedInput(
        InputContent rawIn,
        int preferredSlotIdx,
        Map<Integer, SlotBinding> slotBindings,
        Set<Integer> matchedSlots
    ) {
        if (slotBindings.isEmpty() || rawIn instanceof StackContent<?, ?>) {
            return rawIn;
        }
        CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(rawIn, 0);
        RawIngredientSlot rawSlot = mapped.slot();
        if (rawSlot == null || rawSlot.candidates().size() <= 1) {
            return rawIn;
        }
        ComponentStackKey chosen = matchSlotBinding(preferredSlotIdx, rawSlot.candidates(), slotBindings, matchedSlots);
        if (chosen == null) {
            return rawIn;
        }
        ContentStack<?, ?> concrete = chosen.toStack(rawIn.amount());
        if (concrete.isEmpty()) {
            return rawIn;
        }
        InputContent bound = InputContent.fromStack(concrete);
        return bound.isEmpty() ? rawIn : bound;
    }

    private static InputContent bindCatalystInput(
        InputContent rawIn,
        int preferredCatIdx,
        Map<Integer, ComponentStackKey> catalystBindings,
        Set<Integer> matchedCats
    ) {
        if (catalystBindings.isEmpty() || rawIn instanceof StackContent<?, ?>) {
            return rawIn;
        }
        CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(rawIn, 0);
        RawIngredientSlot rawSlot = mapped.slot();
        if (rawSlot == null || rawSlot.candidates().size() <= 1) {
            return rawIn;
        }
        ComponentStackKey chosen = matchCatalystBinding(preferredCatIdx, rawSlot.candidates(), catalystBindings, matchedCats);
        if (chosen == null) {
            return rawIn;
        }
        long amount = rawIn.amount() > 0L ? rawIn.amount() : 1L;
        ContentStack<?, ?> concrete = chosen.toStack(amount);
        if (concrete.isEmpty()) {
            return rawIn;
        }
        InputContent bound = InputContent.fromStack(concrete, InputContent.MIN_CHANCE);
        return bound.isEmpty() ? rawIn : bound;
    }

    private static @Nullable ComponentStackKey matchSlotBinding(
        int preferredIdx,
        List<ComponentStackKey> candidates,
        Map<Integer, SlotBinding> slotBindings,
        Set<Integer> matchedSlots
    ) {
        SlotBinding direct = slotBindings.get(preferredIdx);
        if (direct != null && !matchedSlots.contains(preferredIdx) && candidates.contains(direct.chosenResource())) {
            matchedSlots.add(preferredIdx);
            return direct.chosenResource();
        }
        for (Map.Entry<Integer, SlotBinding> e : slotBindings.entrySet()) {
            if (!matchedSlots.contains(e.getKey()) && candidates.contains(e.getValue().chosenResource())) {
                matchedSlots.add(e.getKey());
                return e.getValue().chosenResource();
            }
        }
        return null;
    }

    private static @Nullable ComponentStackKey matchCatalystBinding(
        int preferredIdx,
        List<ComponentStackKey> candidates,
        Map<Integer, ComponentStackKey> catalystBindings,
        Set<Integer> matchedCats
    ) {
        ComponentStackKey direct = catalystBindings.get(preferredIdx);
        if (direct != null && !matchedCats.contains(preferredIdx) && candidates.contains(direct)) {
            matchedCats.add(preferredIdx);
            return direct;
        }
        for (Map.Entry<Integer, ComponentStackKey> e : catalystBindings.entrySet()) {
            if (!matchedCats.contains(e.getKey()) && candidates.contains(e.getValue())) {
                matchedCats.add(e.getKey());
                return e.getValue();
            }
        }
        return null;
    }
}
