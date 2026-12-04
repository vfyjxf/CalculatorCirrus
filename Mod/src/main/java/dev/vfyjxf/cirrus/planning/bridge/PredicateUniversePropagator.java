package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Simple-seeded incremental fixed-point propagator for non-enumerable {@link InputContent}
 * predicate recipes.
 *
 * <p>Invariant: complex predicate recipes NEVER fabricate concrete stacks and NEVER release their
 * concrete outputs into the universe until EVERY deferred predicate slot of that recipe is
 * satisfied by at least one real concrete stack in the current universe. Dead/unsatisfiable
 * complex recipes therefore cannot pollute downstream predicate recipes with phantom outputs.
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
        int n = deferred.size();
        if (n == 0) {
            return new PropagationStats(0, 0, 0, 0);
        }

        boolean[] activated = new boolean[n];
        boolean[] impossible = new boolean[n];

        // Inverted wakeup index: maps (ContentType, baseObject) / wildcard ContentType / unbounded -> waiting recipe indices.
        Map<ContentType<?>, Map<Object, List<Integer>>> objWaiters = new HashMap<>();
        Map<ContentType<?>, List<Integer>> typeWaiters = new HashMap<>();
        List<Integer> unboundedWaiters = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            DeferredEntry<T> entry = deferred.get(i);
            ContentDomain combined = ContentDomain.empty();
            boolean anyImpossibleSlot = false;
            for (InputContent pred : entry.predicateInputs()) {
                ContentDomain d = pred.contentDomain();
                if (d.isEmpty()) {
                    anyImpossibleSlot = true;
                    break;
                }
                combined = combined.union(d);
            }
            if (anyImpossibleSlot || combined.isEmpty()) {
                impossible[i] = true;
                continue;
            }
            registerWaiter(i, combined, objWaiters, typeWaiters, unboundedWaiters);
        }

        int activatedCount = 0;
        int addedOutputs = 0;
        int waves = 0;
        List<ContentStack<?, ?>> delta = new ArrayList<>();

        // Wave 0: evaluate all non-impossible deferred recipes against the Simple-Seeded universe U0.
        waves++;
        for (int i = 0; i < n; i++) {
            if (impossible[i]) {
                continue;
            }
            DeferredEntry<T> entry = deferred.get(i);
            if (allSlotsSatisfied(entry.predicateInputs(), universe)) {
                activated[i] = true;
                activatedCount++;
                addedOutputs += releaseOutputs(entry.concreteOutputs(), universe, delta);
            }
        }

        // Incremental fixed-point loop: only wake pending recipes whose ContentDomain overlaps delta.
        while (!delta.isEmpty()) {
            waves++;
            Set<Integer> woken = new LinkedHashSet<>();
            for (ContentStack<?, ?> stack : delta) {
                ContentType<?> type = stack.contentType();
                Object baseObj = stack.content();
                Map<Object, List<Integer>> byObj = objWaiters.get(type);
                if (byObj != null && baseObj != null) {
                    List<Integer> list = byObj.get(baseObj);
                    if (list != null) {
                        woken.addAll(list);
                    }
                }
                List<Integer> tw = typeWaiters.get(type);
                if (tw != null) {
                    woken.addAll(tw);
                }
                if (!unboundedWaiters.isEmpty()) {
                    woken.addAll(unboundedWaiters);
                }
            }

            List<ContentStack<?, ?>> nextDelta = new ArrayList<>();
            for (int idx : woken) {
                if (activated[idx] || impossible[idx]) {
                    continue;
                }
                DeferredEntry<T> entry = deferred.get(idx);
                if (allSlotsSatisfied(entry.predicateInputs(), universe)) {
                    activated[idx] = true;
                    activatedCount++;
                    addedOutputs += releaseOutputs(entry.concreteOutputs(), universe, nextDelta);
                }
            }
            delta = nextDelta;
        }

        return new PropagationStats(n, activatedCount, waves, addedOutputs);
    }

    private static void registerWaiter(
        int recipeIdx,
        ContentDomain domain,
        Map<ContentType<?>, Map<Object, List<Integer>>> objWaiters,
        Map<ContentType<?>, List<Integer>> typeWaiters,
        List<Integer> unboundedWaiters
    ) {
        if (domain instanceof ContentDomain.Unbounded) {
            unboundedWaiters.add(recipeIdx);
            return;
        }
        if (domain instanceof ContentDomain.ByType byType) {
            for (var e : byType.perType().entrySet()) {
                ContentType<?> type = e.getKey();
                Set<Object> objs = e.getValue();
                if (objs == null) {
                    typeWaiters.computeIfAbsent(type, k -> new ArrayList<>()).add(recipeIdx);
                } else {
                    Map<Object, List<Integer>> map = objWaiters.computeIfAbsent(type, k -> new HashMap<>());
                    for (Object obj : objs) {
                        map.computeIfAbsent(obj, k -> new ArrayList<>(2)).add(recipeIdx);
                    }
                }
            }
        }
    }

    private static boolean allSlotsSatisfied(List<InputContent> predicateInputs, ConcreteStackIndex universe) {
        for (InputContent pred : predicateInputs) {
            if (!universe.hasAnySatisfying(pred)) {
                return false;
            }
        }
        return true;
    }

    private static int releaseOutputs(
        List<ContentStack<?, ?>> outputs,
        ConcreteStackIndex universe,
        List<ContentStack<?, ?>> delta
    ) {
        int added = 0;
        for (ContentStack<?, ?> out : outputs) {
            ContentStack<?, ?> inserted = universe.addIncremental(out);
            if (inserted != null) {
                delta.add(inserted);
                added++;
            }
        }
        return added;
    }
}
