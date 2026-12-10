package dev.vfyjxf.cirrus.recipe.execution;

import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded recent-path history for the Execution Overlay, preserving full multi-stage plans and optional resume progress.
 */
public final class ExecutionHistoryStore {

    public static final int maxEntries = 12;

    public record Entry(
        long id,
        RecipeEntry<?> recipe,
        int times,
        @Nullable ProductionPlan pinnedPlan,
        Component displayName,
        int stageCount,
        int savedStepIndex,
        int totalSteps,
        boolean completed,
        long recordedAtEpochMs
    ) {
        public boolean resumable() {
            return !completed && savedStepIndex > 0 && totalSteps > 0 && savedStepIndex < totalSteps;
        }
    }

    private static final Object lock = new Object();
    private static final AtomicLong idGenerator = new AtomicLong(1L);
    private static final List<Entry> entries = new ArrayList<>();
    private static final Map<Long, Map<String, Integer>> completedByEntryId = new HashMap<>();
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private ExecutionHistoryStore() {}

    public static @Nullable Entry record(
        ExecutionTargetRecipeState.@Nullable Selection selection,
        int stageCount,
        int savedStepIndex,
        int totalSteps,
        boolean completed
    ) {
        if (selection == null || selection.recipe() == null) {
            return null;
        }
        int normalizedTimes = Math.max(1, selection.times());
        int normalizedStages = Math.max(1, stageCount);
        int normalizedTotal = Math.max(0, totalSteps);
        int normalizedStep = completed || normalizedTotal <= 0
                ? 0
                : Math.max(0, Math.min(savedStepIndex, normalizedTotal - 1));
        Component name = ExecutionTargetRecipeState.displayName(selection.recipe());
        Map<String, Integer> completedStages = completed ? Map.of() : ExecutionProgressStore.snapshotCompleted(selection);
        long now = System.currentTimeMillis();
        Entry created;
        synchronized (lock) {
            entries.removeIf(existing -> {
                boolean match = existing.recipe().equals(selection.recipe())
                        && existing.times() == normalizedTimes
                        && Objects.equals(existing.pinnedPlan(), selection.pinnedPlan());
                if (match) {
                    completedByEntryId.remove(existing.id());
                }
                return match;
            });
            created = new Entry(
                idGenerator.getAndIncrement(),
                selection.recipe(),
                normalizedTimes,
                selection.pinnedPlan(),
                name,
                normalizedStages,
                normalizedStep,
                normalizedTotal,
                completed,
                now
            );
            entries.add(0, created);
            if (!completedStages.isEmpty()) {
                completedByEntryId.put(created.id(), Map.copyOf(completedStages));
            }
            while (entries.size() > maxEntries) {
                Entry evicted = entries.remove(entries.size() - 1);
                completedByEntryId.remove(evicted.id());
            }
        }
        notifyListeners();
        return created;
    }

    public static @Nullable Entry restore(long entryId) {
        Entry found = null;
        Map<String, Integer> savedStages = Map.of();
        synchronized (lock) {
            for (Entry entry : entries) {
                if (entry.id() == entryId) {
                    found = entry;
                    savedStages = completedByEntryId.getOrDefault(entryId, Map.of());
                    break;
                }
            }
        }
        if (found == null) {
            return null;
        }
        ExecutionQueueStore.enqueue(found.recipe(), found.times(), found.pinnedPlan(), found.stageCount(), true);
        ExecutionTargetRecipeState.Selection active = ExecutionTargetRecipeState.current();
        if (active != null) {
            if (found.resumable() || !savedStages.isEmpty()) {
                int approxStage = found.totalSteps() > 0
                        ? Math.min(
                            Math.max(0, found.stageCount() - 1),
                            (found.savedStepIndex() * Math.max(1, found.stageCount())) / found.totalSteps()
                        )
                        : 0;
                if (!savedStages.isEmpty()) {
                    ExecutionProgressStore.seedProgress(active, savedStages, false);
                } else {
                    ExecutionProgressStore.clear(active);
                }
                ExecutionCheckpointStore.saveCheckpoint(
                    active,
                    found.savedStepIndex(),
                    found.totalSteps(),
                    approxStage,
                    found.stageCount(),
                    savedStages
                );
            } else {
                ExecutionProgressStore.clear(active);
                ExecutionCheckpointStore.clearCheckpoint(active);
            }
        }
        return found;
    }

    public static List<Entry> entries() {
        synchronized (lock) {
            return List.copyOf(entries);
        }
    }

    public static int size() {
        synchronized (lock) {
            return entries.size();
        }
    }

    public static boolean remove(long entryId) {
        boolean removed;
        synchronized (lock) {
            removed = entries.removeIf(entry -> entry.id() == entryId);
            if (removed) {
                completedByEntryId.remove(entryId);
            }
        }
        if (removed) {
            notifyListeners();
        }
        return removed;
    }

    public static void clearAll() {
        synchronized (lock) {
            entries.clear();
            completedByEntryId.clear();
        }
        notifyListeners();
    }

    public static void addListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
