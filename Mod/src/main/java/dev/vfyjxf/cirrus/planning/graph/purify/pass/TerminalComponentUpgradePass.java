package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P7: Indexes terminal component-bearing upgrade leaves (e.g. enchanting/spellbook
 * anvil upgrades where a component-bearing output has zero downstream consumers and upgrades an
 * input sharing the same base content) into {@link RecipePlacement#TERMINAL_UPGRADE_INDEX} for
 * O(1) target-only lookup without bloating main-graph expansion.
 */
public final class TerminalComponentUpgradePass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/terminal_component_upgrades");

    public static final Namespace reasonTerminalUpgrade = CirrusNamespaces.ofMod("purify/terminal_component_upgrade");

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
        return 70;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int moved = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.consumedInputs().isEmpty() || r.outputs().size() != 1) {
                continue;
            }
            OutputSlot out = r.outputs().get(0);
            int outResId = out.resourceId();
            ComponentStackKey outKey = graph.resourceOf(outResId);
            if (!outKey.hasComponents()) {
                continue;
            }
            if (graph.mainConsumerCount(outResId) > 0) {
                continue;
            }
            boolean upgradesSameBaseContent = false;
            for (ConsumedInputSlot in : r.consumedInputs()) {
                for (int cid : in.candidateResourceIds()) {
                    if (cid == outResId) {
                        continue;
                    }
                    if (graph.resourceOf(cid).sameContent(outKey)) {
                        upgradesSameBaseContent = true;
                        break;
                    }
                }
                if (upgradesSameBaseContent) {
                    break;
                }
            }
            if (!upgradesSameBaseContent) {
                continue;
            }

            graph.moveToPlacement(r, RecipePlacement.terminalUpgradeIndex, reasonTerminalUpgrade);
            moved++;
            MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("terminalUpgradesIndexed", moved);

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
}
