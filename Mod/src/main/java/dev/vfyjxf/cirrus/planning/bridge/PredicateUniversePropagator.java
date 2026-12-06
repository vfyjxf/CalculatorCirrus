package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Simple-seeded incremental fixed-point propagator for non-enumerable {@link InputContent}
 * predicate recipes.
 *
 * <p>Invariant: complex predicate recipes NEVER fabricate concrete stacks and NEVER release their
 * concrete outputs into the universe until EVERY deferred predicate slot of that recipe is
 * satisfied by at least one real concrete stack in the current universe. Dead/unsatisfiable
 * complex recipes therefore cannot pollute downstream predicate recipes with phantom outputs.
 *
 * <p>Uses per-slot satisfaction tracking, Wave-0 predicate memoization, short-circuiting domain
 * probes, and delta-only incremental testing in waves &ge; 1 so newly added stacks never trigger
 * redundant full-universe rescans.
 */
public final class PredicateUniversePropagator {

    public record DeferredEntry<T>(
        T payload,
        List<InputContent> predicateInputs,
        List<ContentStack<?, ?>> concreteOutputs
    ) {}

    public record PropagationStats(int totalDeferred, int activatedCount, int waves, int addedOutputs) {}

    private PredicateUniversePropagator() {}

    public static <T> PropagationStats propagate(
        ConcreteStackIndex universe,
        List<DeferredEntry<T>> deferred
    ) {
        return propagate(universe, deferred, universe::hasAnySatisfying);
    }

    /**
     * Variant accepting an externally precomputed/parallelized Wave-0 predicate satisfaction oracle
     * (e.g. backed by a parallel candidate-list cache so Wave 0 and final materialization share a
     * single parallel pass when no new outputs are added in Wave 0).
     */
    public static <T> PropagationStats propagate(
        ConcreteStackIndex universe,
        List<DeferredEntry<T>> deferred,
        Predicate<InputContent> wave0MatchOracle
    ) {
        int n = deferred.size();
        if (n == 0) {
            return new PropagationStats(0, 0, 0, 0);
        }

        boolean[] activated = new boolean[n];
        boolean[] impossible = new boolean[n];
        int[] remainingUnsatisfied = new int[n];

        // Compute per-slot flat layout so waiters track individual unsatisfied slots (not whole recipes).
        int totalSlots = 0;
        for (int i = 0; i < n; i++) {
            totalSlots += deferred.get(i).predicateInputs().size();
        }
        int[] slotRecipe = new int[totalSlots];
        InputContent[] slotPredicate = new InputContent[totalSlots];
        ContentDomain[] slotDomain = new ContentDomain[totalSlots];
        boolean[] slotSatisfied = new boolean[totalSlots];

        int flat = 0;
        for (int i = 0; i < n; i++) {
            DeferredEntry<T> entry = deferred.get(i);
            List<InputContent> preds = entry.predicateInputs();
            boolean anyImpossible = false;
            int slotStart = flat;
            for (int s = 0; s < preds.size(); s++) {
                InputContent pred = preds.get(s);
                ContentDomain d = pred.contentDomain();
                slotRecipe[flat] = i;
                slotPredicate[flat] = pred;
                slotDomain[flat] = d;
                if (d.isEmpty()) {
                    anyImpossible = true;
                }
                flat++;
            }
            if (anyImpossible) {
                impossible[i] = true;
                for (int k = slotStart; k < flat; k++) {
                    slotSatisfied[k] = true;
                }
            } else {
                remainingUnsatisfied[i] = preds.size();
            }
        }

        int activatedCount = 0;
        int addedOutputs = 0;
        int waves = 0;
        List<ContentStack<?, ?>> delta = new ArrayList<>();

        // Wave 0: evaluate all non-impossible deferred recipes against U0 using short-circuiting probes
        // and predicate memoization. Only slots that remain UNSATISFIED register in the wakeup index.
        waves++;
        Map<InputContent, Boolean> wave0Cache = new HashMap<>(Math.min(Math.max(64, totalSlots), 4096));
        Map<ContentType<?>, Map<Object, List<Integer>>> objWaiters = new HashMap<>();
        Map<ContentType<?>, List<Integer>> typeWaiters = new HashMap<>();
        List<Integer> unboundedWaiters = new ArrayList<>();

        int curSlot = 0;
        for (int i = 0; i < n; i++) {
            DeferredEntry<T> entry = deferred.get(i);
            int pCount = entry.predicateInputs().size();
            if (impossible[i]) {
                curSlot += pCount;
                continue;
            }
            int unsat = 0;
            for (int s = 0; s < pCount; s++) {
                int slotId = curSlot + s;
                InputContent pred = slotPredicate[slotId];
                Boolean cached = wave0Cache.get(pred);
                boolean matched;
                if (cached != null) {
                    matched = cached;
                } else {
                    matched = wave0MatchOracle.test(pred);
                    wave0Cache.put(pred, matched);
                }
                if (matched) {
                    slotSatisfied[slotId] = true;
                } else {
                    unsat++;
                }
            }
            remainingUnsatisfied[i] = unsat;
            if (unsat == 0) {
                activated[i] = true;
                activatedCount++;
                addedOutputs += releaseOutputs(entry.concreteOutputs(), universe, delta);
            } else {
                for (int s = 0; s < pCount; s++) {
                    int slotId = curSlot + s;
                    if (!slotSatisfied[slotId]) {
                        registerWaiter(slotId, slotDomain[slotId], objWaiters, typeWaiters, unboundedWaiters);
                    }
                }
            }
            curSlot += pCount;
        }
        wave0Cache.clear();

        // Incremental fixed-point loop: since every unsatisfied slot already returned false on all of U_{k-1},
        // it can ONLY become satisfied in wave k by a concrete stack newly introduced in delta.
        while (!delta.isEmpty()) {
            waves++;
            List<ContentStack<?, ?>> nextDelta = new ArrayList<>();
            Map<InputContent, Boolean> perStackCache = new HashMap<>(32);
            for (int di = 0; di < delta.size(); di++) {
                ContentStack<?, ?> stack = delta.get(di);
                perStackCache.clear();
                ContentType<?> type = stack.contentType();
                Object baseObj = stack.content();
                Map<Object, List<Integer>> byObj = objWaiters.get(type);
                if (byObj != null && baseObj != null) {
                    List<Integer> list = byObj.get(baseObj);
                    if (list != null) {
                        for (int wi = 0; wi < list.size(); wi++) {
                            int res = testWaitingSlot(
                                list.get(wi),
                                stack,
                                deferred,
                                slotRecipe,
                                slotPredicate,
                                slotSatisfied,
                                remainingUnsatisfied,
                                activated,
                                perStackCache,
                                universe,
                                nextDelta
                            );
                            if (res >= 0) {
                                activatedCount++;
                                addedOutputs += res;
                            }
                        }
                    }
                }
                List<Integer> tw = typeWaiters.get(type);
                if (tw != null) {
                    for (int wi = 0; wi < tw.size(); wi++) {
                        int res = testWaitingSlot(
                            tw.get(wi),
                            stack,
                            deferred,
                            slotRecipe,
                            slotPredicate,
                            slotSatisfied,
                            remainingUnsatisfied,
                            activated,
                            perStackCache,
                            universe,
                            nextDelta
                        );
                        if (res >= 0) {
                            activatedCount++;
                            addedOutputs += res;
                        }
                    }
                }
                if (!unboundedWaiters.isEmpty()) {
                    for (int wi = 0; wi < unboundedWaiters.size(); wi++) {
                        int res = testWaitingSlot(
                            unboundedWaiters.get(wi),
                            stack,
                            deferred,
                            slotRecipe,
                            slotPredicate,
                            slotSatisfied,
                            remainingUnsatisfied,
                            activated,
                            perStackCache,
                            universe,
                            nextDelta
                        );
                        if (res >= 0) {
                            activatedCount++;
                            addedOutputs += res;
                        }
                    }
                }
            }
            delta = nextDelta;
        }

        return new PropagationStats(n, activatedCount, waves, addedOutputs);
    }

    /**
     * Tests a single waiting unsatisfied slot against a single newly added concrete stack.
     * Returns {@code -1} if the owning recipe did not activate on this step, or the number of
     * newly released concrete outputs (&ge; 0) if this step activated the owning recipe.
     */
    private static <T> int testWaitingSlot(
        int slotId,
        ContentStack<?, ?> stack,
        List<DeferredEntry<T>> deferred,
        int[] slotRecipe,
        InputContent[] slotPredicate,
        boolean[] slotSatisfied,
        int[] remainingUnsatisfied,
        boolean[] activated,
        Map<InputContent, Boolean> perStackCache,
        ConcreteStackIndex universe,
        List<ContentStack<?, ?>> nextDelta
    ) {
        if (slotSatisfied[slotId]) {
            return -1;
        }
        int recipeIdx = slotRecipe[slotId];
        if (activated[recipeIdx]) {
            slotSatisfied[slotId] = true;
            return -1;
        }
        InputContent pred = slotPredicate[slotId];
        Boolean cached = perStackCache.get(pred);
        boolean matched;
        if (cached != null) {
            matched = cached;
        } else {
            try {
                matched = pred.satisfy(stack);
            } catch (RuntimeException | LinkageError ignored) {
                matched = false;
            }
            perStackCache.put(pred, matched);
        }
        if (!matched) {
            return -1;
        }
        slotSatisfied[slotId] = true;
        int rem = --remainingUnsatisfied[recipeIdx];
        if (rem > 0) {
            return -1;
        }
        activated[recipeIdx] = true;
        return releaseOutputs(deferred.get(recipeIdx).concreteOutputs(), universe, nextDelta);
    }

    private static void registerWaiter(
        int slotId,
        ContentDomain domain,
        Map<ContentType<?>, Map<Object, List<Integer>>> objWaiters,
        Map<ContentType<?>, List<Integer>> typeWaiters,
        List<Integer> unboundedWaiters
    ) {
        if (domain instanceof ContentDomain.Unbounded) {
            unboundedWaiters.add(slotId);
            return;
        }
        if (domain instanceof ContentDomain.ByType byType) {
            for (var e : byType.perType().entrySet()) {
                ContentType<?> type = e.getKey();
                Set<Object> objs = e.getValue();
                if (objs == null) {
                    typeWaiters.computeIfAbsent(type, k -> new ArrayList<>()).add(slotId);
                } else {
                    Map<Object, List<Integer>> map = objWaiters.computeIfAbsent(type, k -> new HashMap<>());
                    for (Object obj : objs) {
                        map.computeIfAbsent(obj, k -> new ArrayList<>(2)).add(slotId);
                    }
                }
            }
        }
    }

    private static int releaseOutputs(
        List<ContentStack<?, ?>> outputs,
        ConcreteStackIndex universe,
        List<ContentStack<?, ?>> delta
    ) {
        int added = 0;
        for (int i = 0; i < outputs.size(); i++) {
            ContentStack<?, ?> inserted = universe.addIncremental(outputs.get(i));
            if (inserted != null) {
                delta.add(inserted);
                added++;
            }
        }
        return added;
    }
}
