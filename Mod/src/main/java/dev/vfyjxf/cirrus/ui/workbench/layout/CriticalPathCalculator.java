package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;

public final class CriticalPathCalculator {

    private static final double minDuration = 0.5;
    private static final double slackEpsilon = 0.01;
    private static final double bottleneckPassiveThreshold = 20.0;
    private static final double roundScale = 10_000.0;
    private static final double timeEpsilon = 1e-9;

    private CriticalPathCalculator() {}

    public record GanttEntry(
        String stepId,
        PlanStep step,
        int trackIndex,
        double earliestStart,
        double activeEnd,
        double earliestFinish,
        double latestStart,
        double slack,
        boolean critical,
        @Nullable MachineEntry bottleneckMachine,
        int suggestedOwnedCount
    ) {

        public GanttEntry {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(step, "step");
            if (trackIndex < 0) {
                throw new IllegalArgumentException("trackIndex must be >= 0, got " + trackIndex);
            }
        }
    }

    public record CriticalPathSchedule(
        List<GanttEntry> entries,
        double makespanSeconds,
        double totalHumanSeconds,
        double totalPassiveSeconds,
        Set<String> criticalStepIds,
        @Nullable GanttEntry topBottleneck
    ) {

        public CriticalPathSchedule {
            Objects.requireNonNull(entries, "entries");
            Objects.requireNonNull(criticalStepIds, "criticalStepIds");
            entries = List.copyOf(entries);
            criticalStepIds = Collections.unmodifiableSet(new TreeSet<>(criticalStepIds));
        }

        public int trackCount() {
            int count = 0;
            for (GanttEntry entry : entries) {
                count = Math.max(count, entry.trackIndex() + 1);
            }
            return count;
        }
    }

    public static CriticalPathSchedule compute(@Nullable ProductionPlan plan) {
        if (plan == null) {
            return empty();
        }
        List<PlanStep> rawSteps = plan.steps();
        int rawSize = rawSteps.size();
        if (rawSize == 0) {
            return empty();
        }
        Object2IntOpenHashMap<String> idToIdx = new Object2IntOpenHashMap<>(rawSize * 2);
        idToIdx.defaultReturnValue(-1);
        PlanStep[] steps = new PlanStep[rawSize];
        String[] stepIds = new String[rawSize];
        int count = 0;
        for (int i = 0; i < rawSize; i++) {
            PlanStep step = rawSteps.get(i);
            if (step != null && idToIdx.getInt(step.stepId()) < 0) {
                idToIdx.put(step.stepId(), count);
                steps[count] = step;
                stepIds[count] = step.stepId();
                count++;
            }
        }
        if (count == 0) {
            return empty();
        }

        // Build compact primitive predecessor & successor adjacency lists.
        int[][] predIdx = new int[count][];
        IntArrayList[] succLists = new IntArrayList[count];
        for (int i = 0; i < count; i++) {
            succLists[i] = new IntArrayList(4);
        }
        IntOpenHashSet seenDep = new IntOpenHashSet(8);
        for (int i = 0; i < count; i++) {
            List<String> depIds = steps[i].dependsOnStepIds();
            if (depIds.isEmpty()) {
                predIdx[i] = new int[0];
                continue;
            }
            seenDep.clear();
            for (int di = 0, dLen = depIds.size(); di < dLen; di++) {
                String dep = depIds.get(di);
                if (dep == null) continue;
                int dIdx = idToIdx.getInt(dep);
                if (dIdx >= 0 && dIdx != i && seenDep.add(dIdx)) {
                    succLists[dIdx].add(i);
                }
            }
            predIdx[i] = seenDep.toIntArray();
        }

        // Deterministic lexicographic Kahn topological sort.
        int[] indegree = new int[count];
        PriorityQueue<Integer> ready = new PriorityQueue<>((a, b) -> stepIds[a].compareTo(stepIds[b]));
        for (int i = 0; i < count; i++) {
            int deg = predIdx[i].length;
            indegree[i] = deg;
            if (deg == 0) {
                ready.add(i);
            }
        }
        int[] order = new int[count];
        boolean[] visited = new boolean[count];
        int oPos = 0;
        while (!ready.isEmpty()) {
            int idx = ready.poll();
            order[oPos++] = idx;
            visited[idx] = true;
            IntArrayList outs = succLists[idx];
            for (int si = 0, sLen = outs.size(); si < sLen; si++) {
                int nxt = outs.getInt(si);
                if (--indegree[nxt] == 0) {
                    ready.add(nxt);
                }
            }
        }
        if (oPos < count) {
            for (int i = 0; i < count; i++) {
                if (!visited[i]) {
                    order[oPos++] = i;
                }
            }
        }

        double[] durations = new double[count];
        double[] earliestStart = new double[count];
        double[] earliestFinish = new double[count];
        double[] latestStart = new double[count];
        double[] slack = new double[count];
        for (int i = 0; i < count; i++) {
            durations[i] = LayoutGeometry.duration(steps[i]);
        }

        double makespan = 0.0;
        for (int oi = 0; oi < count; oi++) {
            int idx = order[oi];
            double start = 0.0;
            int[] ps = predIdx[idx];
            for (int pi = 0; pi < ps.length; pi++) {
                double ef = earliestFinish[ps[pi]];
                if (ef > start) start = ef;
            }
            double finish = start + durations[idx];
            earliestStart[idx] = start;
            earliestFinish[idx] = finish;
            if (finish > makespan) makespan = finish;
        }

        for (int oi = count - 1; oi >= 0; oi--) {
            int idx = order[oi];
            double finish = makespan;
            IntArrayList outs = succLists[idx];
            int sLen = outs.size();
            if (sLen > 0) {
                finish = latestStart[outs.getInt(0)];
                for (int si = 1; si < sLen; si++) {
                    double candidate = latestStart[outs.getInt(si)];
                    if (candidate < finish) finish = candidate;
                }
            }
            latestStart[idx] = finish - durations[idx];
        }

        double makespanRounded = round(makespan);
        double totalHuman = 0.0;
        double totalPassive = 0.0;
        Set<String> criticalIds = new TreeSet<>();
        boolean[] isCritical = new boolean[count];
        for (int i = 0; i < count; i++) {
            double value = latestStart[i] - earliestStart[i];
            slack[i] = value;
            if (value <= slackEpsilon) {
                criticalIds.add(stepIds[i]);
                isCritical[i] = true;
            }
            totalHuman += steps[i].stepCost().humanActiveSeconds();
            totalPassive += steps[i].stepCost().passiveWaitSeconds();
        }

        int[] tracks = assignTracks(count, stepIds, earliestStart, earliestFinish);
        List<GanttEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            PlanStep step = steps[i];
            double start = round(earliestStart[i]);
            double activeEnd = round(start + step.stepCost().humanActiveSeconds());
            double finish = round(earliestFinish[i]);
            double latest = round(latestStart[i]);
            double slackValue = round(slack[i]);
            entries.add(
                new GanttEntry(
                    stepIds[i],
                    step,
                    tracks[i],
                    start,
                    activeEnd,
                    finish,
                    latest,
                    slackValue,
                    isCritical[i],
                    LayoutGeometry.primaryMachineOf(step),
                    step.stepCost().passiveWaitSeconds() > bottleneckPassiveThreshold ? 2 : 1
                )
            );
        }
        entries.sort(
            Comparator.comparingInt(GanttEntry::trackIndex).thenComparingDouble(GanttEntry::earliestStart)
                    .thenComparing(GanttEntry::stepId)
        );

        GanttEntry topBottleneck = null;
        double bestPassive = -1.0;
        for (int i = 0, sz = entries.size(); i < sz; i++) {
            GanttEntry entry = entries.get(i);
            double passive = entry.step().stepCost().passiveWaitSeconds();
            if (passive > bestPassive + timeEpsilon) {
                bestPassive = passive;
                topBottleneck = entry;
            }
        }
        if (bestPassive <= 0.0) {
            topBottleneck = null;
        }

        return new CriticalPathSchedule(
            entries,
            makespanRounded,
            round(totalHuman),
            round(totalPassive),
            criticalIds,
            topBottleneck
        );
    }

    private static CriticalPathSchedule empty() {
        return new CriticalPathSchedule(List.of(), 0.0, 0.0, 0.0, Set.of(), null);
    }

    private static double round(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.round(value * roundScale) / roundScale;
    }

    private static int[] assignTracks(
        int count,
        String[] stepIds,
        double[] earliestStart,
        double[] earliestFinish
    ) {
        Integer[] order = new Integer[count];
        for (int i = 0; i < count; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> {
            int cmp = Double.compare(earliestStart[a], earliestStart[b]);
            return cmp != 0 ? cmp : stepIds[a].compareTo(stepIds[b]);
        });
        double[] trackEnds = new double[Math.max(16, count / 4)];
        int trackCount = 0;
        int[] tracks = new int[count];
        for (int oi = 0; oi < count; oi++) {
            int idx = order[oi];
            double start = earliestStart[idx];
            int chosen = -1;
            for (int t = 0; t < trackCount; t++) {
                if (trackEnds[t] <= start + timeEpsilon) {
                    chosen = t;
                    break;
                }
            }
            if (chosen < 0) {
                chosen = trackCount++;
                if (chosen >= trackEnds.length) {
                    trackEnds = Arrays.copyOf(trackEnds, trackEnds.length * 2);
                }
            }
            trackEnds[chosen] = earliestFinish[idx];
            tracks[idx] = chosen;
        }
        return tracks;
    }
}
