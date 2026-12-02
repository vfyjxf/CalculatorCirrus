package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure structural & stoichiometric analyzer for {@link CycleLoopStep} subgraphs.
 *
 * <p>Classifies every loop into a concrete visual archetype (self-amplifying, regenerative cycle,
 * coupled multi-loop chemical chain, or byproduct recycle) and computes exact per-iteration and
 * total mass balances, step-to-step forward transfers, multi-track return arcs, and boundary port
 * attachments for both collapsed loop cards and expanded compound subgraph containers.
 */
public final class CycleTopologyModel {

    public enum CycleArchetype {
        selfAmplifying,
        regenerativeCycle,
        coupledChemical,
        byproductRecycle
    }

    public enum PortRole {
        seed,
        feed,
        catalyst,
        primaryOutput,
        byproduct
    }

    public record ResourceFlow(
        ComponentStackKey resource,
        long perIterAmount,
        long totalAmount,
        long seedAmount,
        boolean selfAmplified
    ) {}

    public record StepFlowSummary(
        int index,
        CraftStep step,
        @Nullable MachineEntry machine,
        long batchesPerIter,
        long totalBatches,
        Map<ComponentStackKey, Long> inputsPerIter,
        Map<ComponentStackKey, Long> outputsPerIter,
        List<ComponentStackKey> catalysts
    ) {
        public @Nullable ComponentStackKey primaryOutput() {
            return outputsPerIter.isEmpty() ? null : outputsPerIter.keySet().iterator().next();
        }
    }

    public record InternalFlowEdge(
        int fromIndex,
        int toIndex,
        @Nullable ComponentStackKey resource,
        long perIterAmount,
        long totalAmount,
        boolean returnArc,
        int trackIndex
    ) {
        public boolean isSelfLoop() {
            return returnArc && fromIndex == toIndex;
        }
    }

    public record BoundaryPort(
        PortRole role,
        ComponentStackKey resource,
        long perIterAmount,
        long totalAmount,
        int innerStepIndex
    ) {}

    public record Analysis(
        CycleArchetype archetype,
        long iterations,
        List<ResourceFlow> workingSeeds,
        List<ResourceFlow> feedInputs,
        List<ResourceFlow> netOutputs,
        List<StepFlowSummary> steps,
        List<InternalFlowEdge> forwardEdges,
        List<InternalFlowEdge> returnArcs,
        int returnTrackCount,
        List<BoundaryPort> leftPorts,
        List<BoundaryPort> rightPorts,
        List<MachineEntry> distinctMachines
    ) {
        public @Nullable ComponentStackKey primaryOutput() {
            if (!netOutputs.isEmpty()) {
                return netOutputs.get(0).resource();
            }
            if (!workingSeeds.isEmpty()) {
                return workingSeeds.get(0).resource();
            }
            for (StepFlowSummary st : steps) {
                if (st.primaryOutput() != null) {
                    return st.primaryOutput();
                }
            }
            return null;
        }

        public long primaryNetTotal() {
            return netOutputs.isEmpty() ? 0L : netOutputs.get(0).totalAmount();
        }

        public long primaryNetPerIter() {
            return netOutputs.isEmpty() ? 0L : netOutputs.get(0).perIterAmount();
        }
    }

    private CycleTopologyModel() {}

    public static Analysis analyze(CycleLoopStep loop, @Nullable CompiledRecipeGraph graph) {
        Objects.requireNonNull(loop, "loop");
        long iters = Math.max(1L, loop.iterations());
        Map<ComponentStackKey, Long> seedMap = loop.workingSeedAmounts();
        Map<ComponentStackKey, Long> deltaMap = loop.netDeltaPerIteration();

        // 1. Decompose net mass balance cleanly into working seeds, net feed-in (<0), and net outputs (>0).
        List<ResourceFlow> workingSeeds = new ArrayList<>(seedMap.size());
        for (var e : seedMap.entrySet()) {
            long seedAmt = e.getValue();
            if (seedAmt <= 0L) {
                continue;
            }
            long net = deltaMap.getOrDefault(e.getKey(), 0L);
            workingSeeds.add(new ResourceFlow(e.getKey(), Math.max(0L, net), safeMul(Math.max(0L, net), iters), seedAmt, net > 0L));
        }

        List<ResourceFlow> feedInputs = new ArrayList<>();
        List<ResourceFlow> netOutputs = new ArrayList<>();
        for (var e : deltaMap.entrySet()) {
            ComponentStackKey res = e.getKey();
            long delta = e.getValue();
            if (delta < 0L) {
                long needPerIter = delta == Long.MIN_VALUE ? Long.MAX_VALUE : -delta;
                feedInputs.add(new ResourceFlow(res, needPerIter, safeMul(needPerIter, iters), seedMap.getOrDefault(res, 0L), false));
            } else if (delta > 0L) {
                long seedAmt = seedMap.getOrDefault(res, 0L);
                netOutputs.add(new ResourceFlow(res, delta, safeMul(delta, iters), seedAmt, seedAmt > 0L));
            }
        }
        // Sort net outputs: self-amplified target or largest per-iteration output first, deterministic by canonicalKey.
        netOutputs.sort(
            Comparator.comparing((ResourceFlow f) -> !f.selfAmplified())
                    .thenComparing(Comparator.comparingLong(ResourceFlow::perIterAmount).reversed())
                    .thenComparing(f -> f.resource().canonicalKey())
        );
        feedInputs.sort(
            Comparator.comparingLong(ResourceFlow::perIterAmount).reversed()
                    .thenComparing(f -> f.resource().canonicalKey())
        );

        // 2. Extract exact per-iteration I/O of every inner template CraftStep.
        List<CraftStep> template = loop.singleIterationTemplate();
        List<StepFlowSummary> steps = new ArrayList<>(template.size());
        LinkedHashSet<MachineEntry> distinctMachines = new LinkedHashSet<>();
        for (int i = 0; i < template.size(); i++) {
            CraftStep craft = template.get(i);
            CompiledRecipe recipe = graph == null ? null : graph.recipeByKey(craft.recipeKey()).orElse(null);
            long b = Math.max(1L, craft.batches());
            Map<ComponentStackKey, Long> ins = new LinkedHashMap<>();
            Map<ComponentStackKey, Long> outs = new LinkedHashMap<>();
            List<ComponentStackKey> cats = new ArrayList<>();
            for (ComponentStackKey c : craft.catalystBindings().values()) {
                if (c != null && !cats.contains(c)) {
                    cats.add(c);
                }
            }
            if (recipe != null) {
                for (InputSlot slot : recipe.inputs()) {
                    SlotBinding binding = craft.slotBindings().get(slot.slotIndex());
                    ComponentStackKey res = binding != null
                            ? binding.chosenResource()
                            : (slot.candidates().isEmpty() ? null : slot.candidates().get(0));
                    if (res != null) {
                        ins.merge(res, safeMul(slot.amountPerBatch(), b), CycleTopologyModel::safeAdd);
                    }
                }
                for (OutputSlot out : recipe.outputs()) {
                    outs.merge(out.resource(), safeMul(out.amountPerBatch(), b), CycleTopologyModel::safeAdd);
                }
            } else {
                for (SlotBinding binding : craft.slotBindings().values()) {
                    if (binding != null) {
                        ins.merge(binding.chosenResource(), b, CycleTopologyModel::safeAdd);
                    }
                }
            }
            MachineEntry machine = craft.chosenMachine().filter(m -> !m.isEmpty()).orElse(null);
            if (machine == null && recipe != null && !recipe.machineRequirement().compatibleMachines().isEmpty()) {
                MachineEntry first = recipe.machineRequirement().compatibleMachines().get(0);
                if (!first.isEmpty()) {
                    machine = first;
                }
            }
            if (machine != null) {
                distinctMachines.add(machine);
            }
            steps.add(new StepFlowSummary(i, craft, machine, b, safeMul(b, iters), Map.copyOf(ins), Map.copyOf(outs), List.copyOf(cats)));
        }

        // 3. Reconstruct exact internal forward flows (src < dst) and return arcs (src >= dst).
        List<InternalFlowEdge> rawForward = new ArrayList<>();
        List<InternalFlowEdge> rawReturn = new ArrayList<>();
        int k = steps.size();
        // Track remaining consumable need per (stepIdx, resource) and remaining producible output per (stepIdx, resource)
        // so flows are conserved rather than double-counted across multi-step chains.
        List<Map<ComponentStackKey, Long>> remOut = new ArrayList<>(k);
        List<Map<ComponentStackKey, Long>> remIn = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            remOut.add(new LinkedHashMap<>(steps.get(i).outputsPerIter()));
            remIn.add(new LinkedHashMap<>(steps.get(i).inputsPerIter()));
        }

        // Pass A: Forward intra-iteration flows (i -> j where j > i), closest producer first.
        for (int j = 1; j < k; j++) {
            Map<ComponentStackKey, Long> need = remIn.get(j);
            for (var entry : new ArrayList<>(need.entrySet())) {
                ComponentStackKey res = entry.getKey();
                long wanted = entry.getValue();
                if (wanted <= 0L) continue;
                for (int i = j - 1; i >= 0 && wanted > 0L; i--) {
                    long avail = remOut.get(i).getOrDefault(res, 0L);
                    if (avail <= 0L) continue;
                    long take = Math.min(avail, wanted);
                    remOut.get(i).put(res, avail - take);
                    wanted -= take;
                    rawForward.add(new InternalFlowEdge(i, j, res, take, safeMul(take, iters), false, 0));
                }
                need.put(res, wanted);
            }
        }

        // Pass B: Return / feedback arcs carrying carriers from step i back to step j <= i (including self-loops i == j).
        for (int j = 0; j < k; j++) {
            Map<ComponentStackKey, Long> need = remIn.get(j);
            for (var entry : new ArrayList<>(need.entrySet())) {
                ComponentStackKey res = entry.getKey();
                long wanted = entry.getValue();
                if (wanted <= 0L) continue;
                for (int i = k - 1; i >= j && wanted > 0L; i--) {
                    long avail = remOut.get(i).getOrDefault(res, 0L);
                    if (avail <= 0L) continue;
                    long take = Math.min(avail, wanted);
                    remOut.get(i).put(res, avail - take);
                    wanted -= take;
                    rawReturn.add(new InternalFlowEdge(i, j, res, take, safeMul(take, iters), true, 0));
                }
                need.put(res, wanted);
            }
        }

        // Fallback when recipe graph lacks inner recipe entries (e.g. minimal unit-test fixtures).
        if (rawReturn.isEmpty()) {
            ComponentStackKey fallbackCarrier = !workingSeeds.isEmpty()
                    ? workingSeeds.get(0).resource()
                    : (!netOutputs.isEmpty() ? netOutputs.get(0).resource() : null);
            long fallbackAmt = !workingSeeds.isEmpty() ? workingSeeds.get(0).seedAmount() : 0L;
            if (k >= 2) {
                rawReturn.add(new InternalFlowEdge(k - 1, 0, fallbackCarrier, fallbackAmt, safeMul(fallbackAmt, iters), true, 0));
            } else if (k == 1 && fallbackCarrier != null) {
                rawReturn.add(new InternalFlowEdge(0, 0, fallbackCarrier, fallbackAmt, safeMul(fallbackAmt, iters), true, 0));
            }
        }

        // Assign non-overlapping horizontal return bus tracks to return arcs (shortest span inner, longest outer).
        rawReturn.sort(
            Comparator.comparingInt((InternalFlowEdge e) -> Math.abs(e.fromIndex() - e.toIndex()))
                    .thenComparingInt(InternalFlowEdge::toIndex)
                    .thenComparing(e -> e.resource() == null ? "" : e.resource().canonicalKey())
        );
        List<List<int[]>> trackSpans = new ArrayList<>();
        List<InternalFlowEdge> trackedReturn = new ArrayList<>(rawReturn.size());
        for (InternalFlowEdge arc : rawReturn) {
            int lo = Math.min(arc.fromIndex(), arc.toIndex());
            int hi = Math.max(arc.fromIndex(), arc.toIndex());
            int chosen = -1;
            for (int t = 0; t < trackSpans.size(); t++) {
                boolean conflict = false;
                for (int[] seg : trackSpans.get(t)) {
                    if (lo <= seg[1] && hi >= seg[0]) {
                        conflict = true;
                        break;
                    }
                }
                if (!conflict) {
                    chosen = t;
                    break;
                }
            }
            if (chosen < 0) {
                chosen = trackSpans.size();
                trackSpans.add(new ArrayList<>());
            }
            trackSpans.get(chosen).add(new int[]{lo, hi});
            trackedReturn.add(
                new InternalFlowEdge(
                    arc.fromIndex(),
                    arc.toIndex(),
                    arc.resource(),
                    arc.perIterAmount(),
                    arc.totalAmount(),
                    true,
                    chosen
                )
            );
        }

        // 4. Classify archetype purely from loop stoichiometry & carrier topology.
        boolean anySelfAmp = false;
        for (ResourceFlow seed : workingSeeds) {
            if (seed.selfAmplified()) {
                anySelfAmp = true;
                break;
            }
        }
        Set<ComponentStackKey> distinctReturnCarriers = new LinkedHashSet<>();
        for (InternalFlowEdge arc : trackedReturn) {
            if (arc.resource() != null) {
                distinctReturnCarriers.add(arc.resource());
            }
        }
        CycleArchetype archetype;
        if (anySelfAmp && distinctReturnCarriers.size() <= 1) {
            archetype = CycleArchetype.selfAmplifying;
        } else if (distinctReturnCarriers.size() >= 2 || workingSeeds.size() >= 2) {
            archetype = CycleArchetype.coupledChemical;
        } else if (workingSeeds.isEmpty() || netOutputs.size() >= 2) {
            archetype = CycleArchetype.byproductRecycle;
        } else {
            archetype = CycleArchetype.regenerativeCycle;
        }

        // 5. Map boundary ports on left (SEED + FEED) and right (PRIMARY OUT + BYPRODUCTS).
        List<BoundaryPort> leftPorts = new ArrayList<>();
        for (ResourceFlow seed : workingSeeds) {
            int targetIdx = firstConsumerIndex(steps, seed.resource());
            leftPorts.add(new BoundaryPort(PortRole.seed, seed.resource(), seed.seedAmount(), seed.seedAmount(), targetIdx));
        }
        for (ResourceFlow feed : feedInputs) {
            int targetIdx = firstConsumerIndex(steps, feed.resource());
            leftPorts.add(new BoundaryPort(PortRole.feed, feed.resource(), feed.perIterAmount(), feed.totalAmount(), targetIdx));
        }
        List<BoundaryPort> rightPorts = new ArrayList<>();
        for (int i = 0; i < netOutputs.size(); i++) {
            ResourceFlow out = netOutputs.get(i);
            int srcIdx = lastProducerIndex(steps, out.resource());
            rightPorts.add(
                new BoundaryPort(
                    i == 0 ? PortRole.primaryOutput : PortRole.byproduct,
                    out.resource(),
                    out.perIterAmount(),
                    out.totalAmount(),
                    srcIdx
                )
            );
        }

        return new Analysis(
            archetype,
            iters,
            List.copyOf(workingSeeds),
            List.copyOf(feedInputs),
            List.copyOf(netOutputs),
            List.copyOf(steps),
            List.copyOf(rawForward),
            List.copyOf(trackedReturn),
            Math.max(1, trackSpans.size()),
            List.copyOf(leftPorts),
            List.copyOf(rightPorts),
            List.copyOf(distinctMachines)
        );
    }

    private static int firstConsumerIndex(List<StepFlowSummary> steps, ComponentStackKey res) {
        for (StepFlowSummary st : steps) {
            if (st.inputsPerIter().containsKey(res) || st.catalysts().contains(res)) {
                return st.index();
            }
        }
        return 0;
    }

    private static int lastProducerIndex(List<StepFlowSummary> steps, ComponentStackKey res) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i).outputsPerIter().containsKey(res)) {
                return i;
            }
        }
        return Math.max(0, steps.size() - 1);
    }

    private static long safeMul(long a, long b) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        if (a > Long.MAX_VALUE / b) {
            return Long.MAX_VALUE;
        }
        return a * b;
    }

    private static long safeAdd(long a, long b) {
        if (a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }
}
