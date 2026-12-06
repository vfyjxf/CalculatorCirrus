package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Layer 1 Pass P8: Cleans redundant uncraftable / creative machine alternatives from a recipe's
 * {@code compatibleMachines} list ONLY when at least one craftable alternative exists for the same
 * recipe (with {@code withoutComponents()} fallback matching so component-bearing machines like
 * {@code encased_fan} are never falsely flagged, and multiblock machines with zero JEI craft
 * recipes are never dropped when no craftable alternative exists).
 */
public final class MachineAlternativeHygienePass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/machine_alternative_hygiene");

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
        return 80;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int recipesMutated = 0;
        int alternativesRemoved = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain()) {
                continue;
            }
            List<MachineEntry> machines = r.compatibleMachines();
            if (machines.size() < 2) {
                continue;
            }

            // Deduplicate while preserving upstream registration priority order.
            Set<MachineEntry> unique = new LinkedHashSet<>(machines);
            List<MachineEntry> craftable = new ArrayList<>(unique.size());
            List<MachineEntry> uncraftable = new ArrayList<>(unique.size());

            for (MachineEntry m : unique) {
                if (hasProducerInMain(graph, m)) {
                    craftable.add(m);
                } else {
                    uncraftable.add(m);
                }
            }

            List<MachineEntry> chosen;
            if (!craftable.isEmpty() && !uncraftable.isEmpty()) {
                chosen = craftable;
            } else if (unique.size() < machines.size()) {
                chosen = List.copyOf(unique);
            } else {
                continue;
            }

            int removed = machines.size() - chosen.size();
            if (removed > 0) {
                r.setCompatibleMachines(chosen);
                recipesMutated++;
                alternativesRemoved += removed;
                MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
                MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
            }
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("recipesMutated", recipesMutated);
        counters.put("alternativesRemoved", alternativesRemoved);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            recipesMutated,
            recipesMutated,
            0,
            0,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static boolean hasProducerInMain(MutableRecipeGraph graph, MachineEntry machine) {
        Optional<ComponentStackKey> keyOpt = machine.contentKey();
        if (keyOpt.isEmpty()) {
            return false;
        }
        ComponentStackKey key = keyOpt.get();
        int exactId = graph.resourceIdOf(key);
        if (exactId >= 0 && graph.mainProducerCount(exactId) > 0) {
            return true;
        }
        if (key.hasComponents()) {
            ComponentStackKey bare = key.withoutComponents();
            int bareId = graph.resourceIdOf(bare);
            return bareId >= 0 && graph.mainProducerCount(bareId) > 0;
        }
        return false;
    }
}
