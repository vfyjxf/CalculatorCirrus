package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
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
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P6: Pure-topological disassembly / recycling back-edge detection.
 *
 * <p>Identifies single-solid-input recipes {@code P -> M_1, ...} that reverse a multi-solid-input
 * assembly recipe {@code M_1 + M_2 + ... -> P} (e.g. melting armor/tools back to nuggets,
 * uncrafting furniture back to planks), excluding fluid filling/draining pairs and always
 * protecting sole producers. Moves matching back-edges to {@link RecipePlacement#STOCK_WAKEUP_OVERLAY}.
 */
public final class RecyclingBackEdgePass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/recycling_back_edges");

    public static final Namespace reasonRecyclingBackEdge = CirrusNamespaces.ofMod("purify/recycling_back_edge");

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
        return 60;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        // Index forward multi-solid assembly edges: product P -> set of single-candidate solid ingredient IDs M.
        Int2ObjectOpenHashMap<IntOpenHashSet> assemblyIngredientsByProduct = new Int2ObjectOpenHashMap<>(1024);
        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.consumedInputs().size() < 2 || r.outputs().size() != 1) {
                continue;
            }
            OutputSlot out = r.outputs().get(0);
            if (!out.isDeterministic() || isFluid(graph.resourceOf(out.resourceId()))) {
                continue;
            }
            // Exclude fluid-filling recipes (where any input is a fluid).
            boolean hasFluidInput = false;
            IntOpenHashSet distinctSolidInputs = new IntOpenHashSet(r.consumedInputs().size() * 2);
            for (ConsumedInputSlot in : r.consumedInputs()) {
                int[] cands = in.candidateResourceIds();
                if (cands.length == 0) {
                    continue;
                }
                if (isFluid(graph.resourceOf(cands[0]))) {
                    hasFluidInput = true;
                    break;
                }
                // Record direct single-candidate ingredients (or small tags <= 8) as known constituents of P.
                if (cands.length <= 8) {
                    for (int cid : cands) {
                        distinctSolidInputs.add(cid);
                    }
                }
            }
            if (hasFluidInput || distinctSolidInputs.size() < 2) {
                continue;
            }
            int product = out.resourceId();
            IntOpenHashSet set = assemblyIngredientsByProduct.get(product);
            if (set == null) {
                set = new IntOpenHashSet(distinctSolidInputs.size() * 2);
                assemblyIngredientsByProduct.put(product, set);
            }
            set.addAll(distinctSolidInputs);
        }

        if (assemblyIngredientsByProduct.isEmpty()) {
            return new PassAuditEntry(
                passId,
                phase(),
                true,
                0,
                0,
                0,
                0,
                0L,
                List.of(),
                List.of(),
                Map.of("recyclingBackEdgesMoved", 0)
            );
        }

        int moved = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.consumedInputs().size() != 1 || r.outputs().isEmpty()) {
                continue;
            }
            ConsumedInputSlot in = r.consumedInputs().get(0);
            if (!in.isSingleCandidate()) {
                continue;
            }
            int sourceProduct = in.singleCandidate();
            if (isFluid(graph.resourceOf(sourceProduct))) {
                continue;
            }
            IntOpenHashSet knownIngredients = assemblyIngredientsByProduct.get(sourceProduct);
            if (knownIngredients == null || knownIngredients.isEmpty()) {
                continue;
            }

            // Every non-carrier output must be a solid item that is a known ingredient of sourceProduct.
            boolean hasPrimaryOutput = false;
            boolean allOutputsAreKnownIngredients = true;
            for (OutputSlot out : r.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                hasPrimaryOutput = true;
                int outRes = out.resourceId();
                if (isFluid(graph.resourceOf(outRes)) || !knownIngredients.contains(outRes)) {
                    allOutputsAreKnownIngredients = false;
                    break;
                }
            }
            if (!hasPrimaryOutput || !allOutputsAreKnownIngredients) {
                continue;
            }
            // Sole-producer protection: never move if this is the only way to obtain any primary output.
            if (graph.isSoleMainProducerOfAnyOutput(r)) {
                continue;
            }

            graph.moveToPlacement(r, RecipePlacement.stockWakeupOverlay, reasonRecyclingBackEdge);
            moved++;
            MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("recyclingBackEdgesMoved", moved);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            moved,
            0,
            moved,
            0,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static boolean isFluid(ComponentStackKey key) {
        return OfflineContentTypes.fluidContentType.equals(key.contentTypeId());
    }
}
