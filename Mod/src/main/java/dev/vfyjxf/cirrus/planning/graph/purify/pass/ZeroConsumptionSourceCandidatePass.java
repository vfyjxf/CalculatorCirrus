package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P9 (R6): Pre-screens legitimate surviving zero-consumption generators
 * ({@code consumedInputs.isEmpty()}, e.g. cobble/basalt generators, void ore miners, fluid
 * extractors, certus growth) as Layer 2 candidate base sources without blindly marking them as
 * free raw materials.
 */
public final class ZeroConsumptionSourceCandidatePass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/zero_consumption_source_candidates");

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
        return 90;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int generatorRecipes = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || !r.consumedInputs().isEmpty()) {
                continue;
            }
            r.setCandidateBaseGenerator(true);
            generatorRecipes++;
            for (OutputSlot out : r.outputs()) {
                if (!out.carrierReturnByproduct()) {
                    graph.markCandidateBaseResource(out.resourceId());
                }
            }
            MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("zeroConsumptionGenerators", generatorRecipes);
        counters.put("candidateBaseResources", graph.candidateBaseResources().size());

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            generatorRecipes,
            generatorRecipes,
            0,
            0,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }
}
