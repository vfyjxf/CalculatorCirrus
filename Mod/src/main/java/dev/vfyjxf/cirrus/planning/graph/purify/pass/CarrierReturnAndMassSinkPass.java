package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipePlacement;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P5 (R5):
 * <ol>
 *     <li><b>Carrier-Return Secondary Output Classification</b>: purely topologically detects
 *         empty-container-like resources that appear as unit outputs ({@code amount == 1}) in
 *         {@code >= carrierReturnMinRecipes} multi-output recipes with ratio
 *         {@code >= carrierReturnSecondaryRatio} and are also consumed as inputs elsewhere.
 *         Marks those multi-output slots as {@code carrierReturnByproduct = true} without ever
 *         touching native single-output recipes crafting the container itself.</li>
 *     <li><b>High Fan-In Mass-Sink Isolation</b>: when a single system has
 *         {@code > massSinkThreshold} recipes converging onto one output (e.g. composting, scrap,
 *         recycling/salvage), demotes those branches to {@link RecipePlacement#STOCK_WAKEUP_OVERLAY}
 *         while preserving native producers (or keeping up to 3 simplest representatives if the
 *         mass-sink is the sole source of that output).</li>
 * </ol>
 */
public final class CarrierReturnAndMassSinkPass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/carrier_return_and_mass_sink");

    public static final Namespace reasonMassSink = CirrusNamespaces.ofMod("purify/mass_sink_stock_wakeup");

    private static final int soleSourceRepresentativesToKeep = 3;

    @Override
    public Namespace id() {
        return passId;
    }

    @Override
    public PurificationPhase phase() {
        return PurificationPhase.classify;
    }

    @Override
    public int defaultOrder() {
        return 50;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int resCount = graph.resourceCount();
        int[] totalOutOcc = new int[resCount];
        int[] unitMultiOutOcc = new int[resCount];
        boolean[] appearsAsConsumedInput = new boolean[resCount];

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain()) {
                continue;
            }
            for (ConsumedInputSlot in : r.consumedInputs()) {
                for (int cid : in.candidateResourceIds()) {
                    appearsAsConsumedInput[cid] = true;
                }
            }
            List<OutputSlot> outputs = r.outputs();
            boolean multiOut = outputs.size() >= 2;
            for (OutputSlot out : outputs) {
                int rid = out.resourceId();
                totalOutOcc[rid]++;
                if (multiOut && out.amount() == 1L) {
                    unitMultiOutOcc[rid]++;
                }
            }
        }

        int minRecipes = config.carrierReturnMinRecipes();
        double minRatio = config.carrierReturnSecondaryRatio();
        IntOpenHashSet detectedCarriers = new IntOpenHashSet();
        for (int rid = 0; rid < resCount; rid++) {
            if (appearsAsConsumedInput[rid]
                    && unitMultiOutOcc[rid] >= minRecipes
                    && (double) unitMultiOutOcc[rid] / (double) totalOutOcc[rid] >= minRatio) {
                detectedCarriers.add(rid);
                graph.markCarrierReturnResource(rid);
            }
        }

        int carrierRecipesMutated = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        if (!detectedCarriers.isEmpty()) {
            for (WorkingRecipe r : graph.allRecipes()) {
                if (!r.isInMain() || r.outputs().size() < 2) {
                    continue;
                }
                long maxCarrierReturn = Math.max(1L, totalNonFluidInputAmount(graph, r));
                List<OutputSlot> outputs = r.outputs();
                // Never mark ALL outputs of a recipe as carrier byproducts.
                int nonCarrierCount = 0;
                boolean hasCarrierSlot = false;
                for (OutputSlot out : outputs) {
                    if (out.amount() <= maxCarrierReturn && detectedCarriers.contains(out.resourceId())) {
                        hasCarrierSlot = true;
                    } else {
                        nonCarrierCount++;
                    }
                }
                if (!hasCarrierSlot || nonCarrierCount == 0) {
                    continue;
                }
                List<OutputSlot> updated = new ArrayList<>(outputs.size());
                boolean changed = false;
                for (OutputSlot out : outputs) {
                    if (out.amount() <= maxCarrierReturn
                            && detectedCarriers.contains(out.resourceId())
                            && !out.carrierReturnByproduct()) {
                        updated.add(out.asCarrierReturnByproduct());
                        changed = true;
                    } else {
                        updated.add(out);
                    }
                }
                if (changed) {
                    r.setOutputs(updated);
                    carrierRecipesMutated++;
                }
            }
            if (carrierRecipesMutated > 0) {
                graph.invalidateTopologyCache();
            }
        }

        // Part B: Mass-sink fan-in isolation (> massSinkThreshold distinct single-primary-output recipes in same system).
        int threshold = config.massSinkThreshold();
        Map<SystemOutputKey, List<WorkingRecipe>> sinkGroups = new HashMap<>(256);
        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.consumedInputs().isEmpty()) {
                continue;
            }
            int primaryOut = singlePrimaryOutput(r.outputs());
            if (primaryOut < 0) {
                continue;
            }
            sinkGroups.computeIfAbsent(new SystemOutputKey(r.systemId(), primaryOut), k -> new ArrayList<>()).add(r);
        }

        int massSinkGroups = 0;
        int massSinkMoved = 0;
        for (Map.Entry<SystemOutputKey, List<WorkingRecipe>> entry : sinkGroups.entrySet()) {
            List<WorkingRecipe> group = entry.getValue();
            if (group.size() <= threshold) {
                continue;
            }
            SystemOutputKey key = entry.getKey();
            int totalMainProducers = graph.mainProducerCount(key.outputResId);
            boolean hasExternalAlternative = totalMainProducers > group.size()
                    || graph.hasAlternativeSystemProducer(key.outputResId, key.systemId);

            int keepCount = hasExternalAlternative ? 0 : Math.min(soleSourceRepresentativesToKeep, group.size());
            if (keepCount > 0) {
                group.sort(
                    Comparator.<WorkingRecipe>comparingInt(r -> r.consumedInputs().size())
                            .thenComparingLong(CarrierReturnAndMassSinkPass::totalInputAmount)
                            .thenComparing(WorkingRecipe::key)
                );
            }

            massSinkGroups++;
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, key.systemId, sampleLimit);
            for (int i = keepCount; i < group.size(); i++) {
                WorkingRecipe r = group.get(i);
                if (r.isInMain()) {
                    graph.moveToPlacement(r, RecipePlacement.stockWakeupOverlay, reasonMassSink);
                    massSinkMoved++;
                    MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
                }
            }
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("carrierReturnResources", detectedCarriers.size());
        counters.put("carrierReturnRecipesMutated", carrierRecipesMutated);
        counters.put("massSinkGroups", massSinkGroups);
        counters.put("massSinkRecipesMoved", massSinkMoved);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            carrierRecipesMutated + massSinkMoved,
            carrierRecipesMutated,
            massSinkMoved,
            massSinkGroups,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static int singlePrimaryOutput(List<OutputSlot> outputs) {
        int found = -1;
        for (OutputSlot out : outputs) {
            if (out.carrierReturnByproduct()) {
                continue;
            }
            if (found >= 0) {
                return -1;
            }
            found = out.resourceId();
        }
        return found;
    }

    private static long totalNonFluidInputAmount(MutableRecipeGraph graph, WorkingRecipe r) {
        long sum = 0L;
        for (ConsumedInputSlot in : r.consumedInputs()) {
            int[] cands = in.candidateResourceIds();
            if (cands.length > 0 && OfflineContentTypes.fluidContentType.equals(graph.resourceOf(cands[0]).contentTypeId())) {
                continue;
            }
            sum += in.amount();
        }
        return sum;
    }

    private static long totalInputAmount(WorkingRecipe r) {
        long sum = 0L;
        for (ConsumedInputSlot in : r.consumedInputs()) {
            sum += in.amount();
        }
        return sum;
    }

    private record SystemOutputKey(Namespace systemId, int outputResId) {}
}
