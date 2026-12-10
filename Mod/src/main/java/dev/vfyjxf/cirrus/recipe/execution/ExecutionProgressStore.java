package dev.vfyjxf.cirrus.recipe.execution;

import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSession;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionExecutionPlan;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionStep;
import dev.vfyjxf.cirrus.api.recipe.execution.view.ExecutionFlowViewModel;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.factory.Sets;
import org.eclipse.collections.api.list.ImmutableList;
import org.eclipse.collections.api.set.ImmutableSet;
import org.eclipse.collections.api.set.MutableSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * UI-independent, station-independent execution progress ledger.
 * <p>
 * Records completed crafting batches by canonical recipe identity rather than fragile raw step indices,
 * so switching between stations whose conditioned plans differ in shape (e.g. 2x2 player inventory
 * {@code ->} 3x3 crafting table where {@code crafting_table} provisioning is pruned and upstream planks
 * shrink) resumes cleanly at the exact next unfinished stage without double-counting or UI coupling.
 */
public final class ExecutionProgressStore {

    public record PlanStage(
        int stageIndex,
        int startStepIndex,
        int endStepIndex,
        String stageKey,
        int times
    ) {}

    public record ProgressSnapshot(
        long lastSelectionVersion,
        Map<String, Integer> completedByStageKey,
        boolean completed,
        long revision
    ) {
        public ProgressSnapshot {
            completedByStageKey = completedByStageKey.isEmpty() ? Map.of() : Map.copyOf(completedByStageKey);
        }

        public boolean hasProgress() {
            return completed || !completedByStageKey.isEmpty();
        }
    }

    private static final class ProgressRecord {
        long lastSelectionVersion;
        Map<String, Integer> completedByStageKey;
        boolean completed;
        long revision;

        ProgressRecord(long lastSelectionVersion, Map<String, Integer> completedByStageKey, boolean completed, long revision) {
            this.lastSelectionVersion = lastSelectionVersion;
            this.completedByStageKey = new LinkedHashMap<>(completedByStageKey);
            this.completed = completed;
            this.revision = revision;
        }
    }

    private static final class SessionBinding {
        final String progressKey;
        final long selectionVersion;
        final List<PlanStage> stages;
        Map<String, Integer> baseCompletedInSession;
        Map<String, Integer> preSessionTotals;
        int lastObservedStepIndex;

        SessionBinding(
            String progressKey,
            long selectionVersion,
            List<PlanStage> stages,
            Map<String, Integer> baseCompletedInSession,
            Map<String, Integer> preSessionTotals,
            int lastObservedStepIndex
        ) {
            this.progressKey = progressKey;
            this.selectionVersion = selectionVersion;
            this.stages = stages;
            this.baseCompletedInSession = new LinkedHashMap<>(baseCompletedInSession);
            this.preSessionTotals = new LinkedHashMap<>(preSessionTotals);
            this.lastObservedStepIndex = lastObservedStepIndex;
        }
    }

    private static final Object lock = new Object();
    private static final AtomicLong revisionCounter = new AtomicLong(1L);
    private static final Map<String, ProgressRecord> recordsByKey = new HashMap<>();
    private static final Map<InteractionExecutionPlan, SessionBinding> bindingsByPlan = Collections
            .synchronizedMap(new WeakHashMap<>());

    private ExecutionProgressStore() {}

    public static String progressKey(ExecutionTargetRecipeState.@Nullable Selection selection) {
        if (selection == null || selection.recipe() == null) {
            return "";
        }
        String base = ExecutionCheckpointStore.selectionKey(selection);
        if (base.isEmpty()) {
            return "";
        }
        ProductionPlan pinned = selection.pinnedPlan();
        if (pinned != null && pinned.planId() != null && !pinned.planId().isEmpty()) {
            return base + "@" + pinned.planId();
        }
        return base;
    }

    public static String recipeKey(@Nullable RecipeEntry<?> recipe) {
        if (recipe == null) {
            return "unknown";
        }
        String sys = recipe.system() == null ? "unknown" : recipe.system().systemId().toString();
        ResourceLocation id = recipe.id();
        if (id != null) {
            return sys + "/" + id;
        }
        return sys + "#" + recipe.hashCode();
    }

    /**
     * Groups an {@link InteractionExecutionPlan} into logical recipe/manual stages matching
     * {@code ExecutionStageModel}'s stage boundaries, without any UI dependency.
     */
    public static List<PlanStage> extractStages(@Nullable InteractionExecutionPlan plan) {
        if (plan == null || plan.steps().isEmpty()) {
            return List.of();
        }
        ImmutableList<InteractionStep> steps = plan.steps();
        int total = steps.size();
        List<PlanStage> out = new ArrayList<>();
        int i = 0;
        int groupStart = 0;
        int manualOrdinal = 0;
        while (i < total) {
            InteractionStep step = steps.get(i);
            if (step instanceof InteractionStep.ExecuteRecipeStep exec) {
                int end = i;
                while (end + 1 < total && steps.get(end + 1) instanceof InteractionStep.CollectOutputsStep) {
                    end++;
                }
                out.add(
                    new PlanStage(
                        out.size(),
                        groupStart,
                        end,
                        recipeKey(exec.recipe()),
                        Math.max(1, exec.times())
                    )
                );
                i = end + 1;
                groupStart = i;
                continue;
            }
            if (step instanceof InteractionStep.ManualCheckpointStep manual) {
                out.add(
                    new PlanStage(
                        out.size(),
                        groupStart,
                        i,
                        manualStageKey(manual, manualOrdinal++),
                        1
                    )
                );
                i++;
                groupStart = i;
                continue;
            }
            i++;
        }
        if (groupStart < total) {
            if (!out.isEmpty()) {
                PlanStage last = out.remove(out.size() - 1);
                out.add(new PlanStage(last.stageIndex(), last.startStepIndex(), total - 1, last.stageKey(), last.times()));
            } else {
                out.add(new PlanStage(0, 0, total - 1, "prepare_only", 1));
            }
        }
        return List.copyOf(out);
    }

    /**
     * Projects any persisted recipe-level progress for {@code selection} onto {@code freshSession}
     * (advancing its step cursor past already-completed stages) and binds the session's plan so
     * future driver step/jump/reset transitions automatically keep the ledger synchronized.
     */
    public static ExecutionSession applyAndBind(
        ExecutionTargetRecipeState.@Nullable Selection selection,
        ExecutionSession freshSession
    ) {
        String key = progressKey(selection);
        if (selection == null || key.isEmpty()) {
            return freshSession;
        }
        List<PlanStage> stages = extractStages(freshSession.plan());
        int totalSteps = freshSession.plan().steps().size();
        ExecutionSession result = freshSession;
        synchronized (lock) {
            ProgressRecord record = recordsByKey.get(key);
            if (record != null && record.completed && record.lastSelectionVersion != selection.version()) {
                // Previous run of the same recipe already finished; treat a new selection version as a fresh run.
                recordsByKey.remove(key);
                record = null;
            }
            Map<String, Integer> preTotals = Map.of();
            if (record != null) {
                preTotals = new LinkedHashMap<>(record.completedByStageKey);
                record.lastSelectionVersion = selection.version();
                if (!freshSession.paused() && totalSteps > 0) {
                    int resumeStep = resolveResumeStepIndex(record.completedByStageKey, record.completed, stages, totalSteps);
                    if (resumeStep > freshSession.nextStepIndex()) {
                        result = advanceSessionToStep(freshSession, resumeStep);
                    }
                }
            }
            Map<String, Integer> baseCompleted = completedCountsUpTo(stages, result.nextStepIndex());
            bindingsByPlan.put(
                result.plan(),
                new SessionBinding(key, selection.version(), stages, baseCompleted, preTotals, result.nextStepIndex())
            );
        }
        return result;
    }

    /**
     * Binds an already-positioned or suffix-rebuilt session so subsequent steps continue accumulating
     * cleanly into the existing plan ledger without losing prior completed stages.
     */
    public static void bindExistingSession(
        ExecutionTargetRecipeState.@Nullable Selection selection,
        ExecutionSession existingSession
    ) {
        String key = progressKey(selection);
        if (selection == null || key.isEmpty()) {
            return;
        }
        List<PlanStage> stages = extractStages(existingSession.plan());
        synchronized (lock) {
            ProgressRecord record = recordsByKey.get(key);
            Map<String, Integer> preTotals = record == null
                    ? Map.of()
                    : new LinkedHashMap<>(record.completedByStageKey);
            Map<String, Integer> baseCompleted = completedCountsUpTo(stages, existingSession.nextStepIndex());
            bindingsByPlan.put(
                existingSession.plan(),
                new SessionBinding(
                    key,
                    selection.version(),
                    stages,
                    baseCompleted,
                    preTotals,
                    existingSession.nextStepIndex()
                )
            );
        }
    }

    /**
     * Called directly by execution drivers whenever a step completes (manual or automatic).
     * Idempotent: calling multiple times for the same session state never double-counts.
     */
    public static void onSessionUpdated(@Nullable ExecutionSession session) {
        if (session == null) {
            return;
        }
        synchronized (lock) {
            SessionBinding binding = bindingsByPlan.get(session.plan());
            if (binding == null) {
                return;
            }
            int nextStep = session.nextStepIndex();
            Map<String, Integer> sessionCompleted = completedCountsUpTo(binding.stages, nextStep);
            Map<String, Integer> merged = new LinkedHashMap<>(binding.preSessionTotals);
            for (Map.Entry<String, Integer> entry : sessionCompleted.entrySet()) {
                int base = binding.baseCompletedInSession.getOrDefault(entry.getKey(), 0);
                int delta = Math.max(0, entry.getValue() - base);
                if (delta > 0) {
                    int pre = binding.preSessionTotals.getOrDefault(entry.getKey(), 0);
                    merged.put(entry.getKey(), pre + delta);
                }
            }
            boolean completed = session.completed() && !binding.stages.isEmpty();
            binding.lastObservedStepIndex = nextStep;
            writeRecordLocked(binding.progressKey, binding.selectionVersion, merged, completed);
        }
    }

    /**
     * Called directly by execution drivers when the user explicitly skips a stage, jumps to a stage,
     * or resumes from a checkpoint.
     */
    public static void onSessionJumped(@Nullable ExecutionSession session) {
        if (session == null) {
            return;
        }
        synchronized (lock) {
            SessionBinding binding = bindingsByPlan.get(session.plan());
            if (binding == null) {
                return;
            }
            int nextStep = session.nextStepIndex();
            Map<String, Integer> targetCompleted = completedCountsUpTo(binding.stages, nextStep);
            Map<String, Integer> merged = new LinkedHashMap<>(binding.preSessionTotals);
            if (nextStep < binding.lastObservedStepIndex) {
                // Backward jump: explicitly unwind recipes in this plan back to the jumped position.
                for (PlanStage stage : binding.stages) {
                    int count = targetCompleted.getOrDefault(stage.stageKey(), 0);
                    if (count > 0) {
                        merged.put(stage.stageKey(), count);
                    } else {
                        merged.remove(stage.stageKey());
                    }
                }
            } else {
                // Forward jump / skip: credit newly skipped stages above base without erasing pruned-station work.
                for (Map.Entry<String, Integer> entry : targetCompleted.entrySet()) {
                    int base = binding.baseCompletedInSession.getOrDefault(entry.getKey(), 0);
                    int delta = Math.max(0, entry.getValue() - base);
                    if (delta > 0) {
                        int pre = binding.preSessionTotals.getOrDefault(entry.getKey(), 0);
                        merged.put(entry.getKey(), pre + delta);
                    }
                }
            }
            boolean completed = session.completed() && !binding.stages.isEmpty();
            binding.baseCompletedInSession = new LinkedHashMap<>(targetCompleted);
            binding.preSessionTotals = new LinkedHashMap<>(merged);
            binding.lastObservedStepIndex = nextStep;
            if (merged.isEmpty() && !completed) {
                recordsByKey.remove(binding.progressKey);
            } else {
                writeRecordLocked(binding.progressKey, binding.selectionVersion, merged, completed);
            }
        }
    }

    /**
     * Called directly by execution drivers on explicit {@code reset()}.
     */
    public static void onSessionReset(@Nullable ExecutionSession session) {
        if (session == null) {
            return;
        }
        synchronized (lock) {
            SessionBinding binding = bindingsByPlan.get(session.plan());
            if (binding == null) {
                return;
            }
            recordsByKey.remove(binding.progressKey);
            binding.baseCompletedInSession = new LinkedHashMap<>();
            binding.preSessionTotals = new LinkedHashMap<>();
            binding.lastObservedStepIndex = 0;
        }
    }

    /**
     * Computes the exact step index to resume at for {@code plan} given recipe-level completed batch counts.
     */
    public static int resolveResumeStepIndex(
        Map<String, Integer> completedByStageKey,
        boolean planCompleted,
        @Nullable InteractionExecutionPlan plan
    ) {
        if (plan == null || plan.steps().isEmpty()) {
            return 0;
        }
        return resolveResumeStepIndex(completedByStageKey, planCompleted, extractStages(plan), plan.steps().size());
    }

    public static int resolveResumeStepIndex(
        Map<String, Integer> completedByStageKey,
        boolean planCompleted,
        List<PlanStage> stages,
        int totalSteps
    ) {
        if (totalSteps <= 0) {
            return 0;
        }
        if (planCompleted) {
            return totalSteps;
        }
        if (completedByStageKey.isEmpty() || stages.isEmpty()) {
            return 0;
        }
        Map<String, Integer> budget = new HashMap<>(completedByStageKey);
        int resumeStep = 0;
        for (PlanStage stage : stages) {
            int available = budget.getOrDefault(stage.stageKey(), 0);
            if (available >= stage.times()) {
                budget.put(stage.stageKey(), available - stage.times());
                resumeStep = Math.min(totalSteps, stage.endStepIndex() + 1);
            } else {
                break;
            }
        }
        return resumeStep;
    }

    public static Map<String, Integer> snapshotCompleted(ExecutionTargetRecipeState.@Nullable Selection selection) {
        String key = progressKey(selection);
        if (key.isEmpty()) {
            return Map.of();
        }
        synchronized (lock) {
            ProgressRecord record = recordsByKey.get(key);
            if (record == null || record.completedByStageKey.isEmpty()) {
                return Map.of();
            }
            return Map.copyOf(record.completedByStageKey);
        }
    }

    public static @Nullable ProgressSnapshot snapshot(ExecutionTargetRecipeState.@Nullable Selection selection) {
        String key = progressKey(selection);
        if (key.isEmpty()) {
            return null;
        }
        synchronized (lock) {
            ProgressRecord record = recordsByKey.get(key);
            if (record == null) {
                return null;
            }
            return new ProgressSnapshot(
                record.lastSelectionVersion,
                record.completedByStageKey,
                record.completed,
                record.revision
            );
        }
    }

    public static long revisionFor(ExecutionTargetRecipeState.@Nullable Selection selection) {
        String key = progressKey(selection);
        if (key.isEmpty()) {
            return 0L;
        }
        synchronized (lock) {
            ProgressRecord record = recordsByKey.get(key);
            return record == null ? 0L : record.revision;
        }
    }

    /**
     * Seeds recipe-level progress for {@code selection} (e.g. when restoring an incomplete plan from history).
     */
    public static void seedProgress(
        ExecutionTargetRecipeState.@Nullable Selection selection,
        Map<String, Integer> completedByStageKey,
        boolean completed
    ) {
        String key = progressKey(selection);
        if (selection == null || key.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (completedByStageKey.isEmpty() && !completed) {
                recordsByKey.remove(key);
            } else {
                writeRecordLocked(key, selection.version(), completedByStageKey, completed);
            }
        }
    }

    public static void clear(ExecutionTargetRecipeState.@Nullable Selection selection) {
        String key = progressKey(selection);
        if (key.isEmpty()) {
            return;
        }
        synchronized (lock) {
            recordsByKey.remove(key);
        }
    }

    public static void clear(@Nullable RecipeEntry<?> recipe, int times, @Nullable ProductionPlan pinnedPlan) {
        if (recipe == null) {
            return;
        }
        ExecutionTargetRecipeState.Selection synthetic = new ExecutionTargetRecipeState.Selection(
            recipe,
            Math.max(1, times),
            0L,
            pinnedPlan
        );
        clear(synthetic);
    }

    public static void clearAll() {
        synchronized (lock) {
            recordsByKey.clear();
            bindingsByPlan.clear();
        }
    }

    /**
     * Produces a new {@link ExecutionSession} positioned at {@code targetStepIndex}, marking all prior
     * steps completed and deriving the corresponding {@link ExecutionFlowViewModel}.
     */
    public static ExecutionSession advanceSessionToStep(ExecutionSession session, int targetStepIndex) {
        int total = session.plan().steps().size();
        int clamped = Math.max(0, Math.min(targetStepIndex, total));
        if (clamped == session.nextStepIndex()) {
            return session;
        }
        MutableSet<InteractionStep> completed = Sets.mutable.empty();
        for (int i = 0; i < clamped; i++) {
            completed.add(session.plan().steps().get(i));
        }
        ImmutableSet<InteractionStep> immutableCompleted = completed.toImmutable();
        var runtimeState = new ExecutionFlowViewModel.RuntimeState(
            immutableCompleted,
            Sets.immutable.empty(),
            null,
            null
        );
        return new ExecutionSession(
            session.plan(),
            session.flowRoot(),
            clamped,
            immutableCompleted,
            Sets.immutable.empty(),
            null,
            null,
            null,
            ExecutionFlowViewModel.derive(session.flowRoot(), runtimeState),
            session.baselinePlanningSnapshot(),
            session.observedStockPolicy()
        );
    }

    private static void writeRecordLocked(
        String key,
        long selectionVersion,
        Map<String, Integer> completedByStageKey,
        boolean completed
    ) {
        ProgressRecord existing = recordsByKey.get(key);
        if (existing != null
                && existing.lastSelectionVersion == selectionVersion
                && existing.completed == completed
                && existing.completedByStageKey.equals(completedByStageKey)) {
            return;
        }
        recordsByKey.put(
            key,
            new ProgressRecord(selectionVersion, completedByStageKey, completed, revisionCounter.incrementAndGet())
        );
    }

    private static Map<String, Integer> completedCountsUpTo(List<PlanStage> stages, int nextStepIndex) {
        if (stages.isEmpty() || nextStepIndex <= 0) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (PlanStage stage : stages) {
            if (nextStepIndex > stage.endStepIndex()) {
                out.merge(stage.stageKey(), stage.times(), Integer::sum);
            }
        }
        return out;
    }

    private static String manualStageKey(InteractionStep.ManualCheckpointStep manual, int ordinal) {
        if (manual.guidance() != null && manual.guidance().summary() != null) {
            if (manual.guidance().summary().getContents() instanceof TranslatableContents tr) {
                return "manual:" + tr.getKey() + "#" + ordinal;
            }
            String text = manual.guidance().summary().getString();
            if (!text.isEmpty()) {
                return "manual:" + text + "#" + ordinal;
            }
        }
        return "manual#" + ordinal;
    }
}
