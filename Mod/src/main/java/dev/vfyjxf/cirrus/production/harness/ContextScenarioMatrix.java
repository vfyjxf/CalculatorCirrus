package dev.vfyjxf.cirrus.production.harness;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Builds modpack-adaptive, reproducible player context scenarios for offline and in-game harnesses
 * without hardcoding mod/item IDs.
 */
public final class ContextScenarioMatrix {

    public record ContextScenario(
        String id,
        String description,
        ProductionBeliefSnapshot belief
    ) {
        public ContextScenario {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(belief, "belief");
        }
    }

    private ContextScenarioMatrix() {}

    public static List<ContextScenario> buildScenarios(
        AnalyzedProductionModel model,
        List<String> requestedIds
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(requestedIds, "requestedIds");
        List<String> ids = requestedIds.isEmpty()
                ? List.of("fresh_start", "stocked_base")
                : requestedIds;
        List<ContextScenario> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            switch (id) {
                case "fresh_start" -> out.add(
                    new ContextScenario("fresh_start", "Zero stock, zero owned facilities", ProductionBeliefSnapshot.empty())
                );
                case "stocked_base" -> out.add(buildStockedBaseScenario(model));
                case "adversarial_constraints" -> out.add(buildAdversarialScenario(model));
                default -> out.add(
                    new ContextScenario(id, "Fallback empty belief scenario", ProductionBeliefSnapshot.empty())
                );
            }
        }
        return List.copyOf(out);
    }

    /**
     * Automatically discovers the pack's top-8 most-referenced machines and top-16 natural root
     * resources (purely by graph frequency) to simulate a realistic mid-game player base.
     */
    private static ContextScenario buildStockedBaseScenario(AnalyzedProductionModel model) {
        RecipeUniverse uni = model.universe();
        int resCount = uni.resourceCount();
        int recCount = uni.recipeCount();
        int[] prodCount = new int[resCount];
        int[] consCount = new int[resCount];
        Map<StackKey, Integer> machFreq = new HashMap<>();

        for (int rid = 0; rid < recCount; rid++) {
            UniverseRecipe r = uni.recipeOf(rid);
            for (ProducedOutputSlot out : r.outputs()) {
                prodCount[out.resourceId()]++;
            }
            for (ConsumedInputSlot in : r.consumedInputs()) {
                int[] mems = uni.poolOf(in.poolId()).memberIdsUnsafe();
                if (mems.length == 1) {
                    consCount[mems[0]]++;
                }
            }
            if (!r.handCraftable()) {
                for (var me : r.compatibleMachines()) {
                    me.contentKey().ifPresent(k -> machFreq.merge(k, 1, Integer::sum));
                }
            }
        }

        ProductionBeliefSnapshot.Builder b = ProductionBeliefSnapshot.builder();
        // Top-8 most used machines owned.
        List<Map.Entry<StackKey, Integer>> sortedMach = new ArrayList<>(machFreq.entrySet());
        sortedMach.sort(
            Comparator.<Map.Entry<StackKey, Integer>>comparingInt(Map.Entry::getValue).reversed()
                    .thenComparing(e -> e.getKey().displayId())
        );
        int ownedMacs = 0;
        for (Map.Entry<StackKey, Integer> e : sortedMach) {
            if (ownedMacs++ >= 8) {
                break;
            }
            b.putOwnedFacilityCount(e.getKey(), 2);
        }

        // Top-16 high-centrality zero-producer roots stocked x64 and confirmed world-obtainable.
        List<Integer> roots = new ArrayList<>();
        for (int rid = 0; rid < resCount; rid++) {
            if (prodCount[rid] == 0 && consCount[rid] >= 5) {
                roots.add(rid);
            }
        }
        roots.sort((a, c) -> {
            int cmp = Integer.compare(consCount[c], consCount[a]);
            return cmp != 0 ? cmp : Integer.compare(a, c);
        });
        int stocked = 0;
        for (int rid : roots) {
            if (stocked++ >= 16) {
                break;
            }
            StackKey key = uni.resourceOf(rid);
            b.putOwnedStock(key, 64L);
            b.confirmWorldSource(key);
        }

        return new ContextScenario(
            "stocked_base",
            "Auto-discovered mid-game base (top 8 machines owned, top 16 roots stocked x64)",
            b.build()
        );
    }

    /**
     * Builds an adversarial context with explicit bans, pins, and owned facilities to verify
     * Layer-1 context satisfaction guarantees under strict constraints.
     */
    private static ContextScenario buildAdversarialScenario(AnalyzedProductionModel model) {
        ContextScenario base = buildStockedBaseScenario(model);
        ProductionBeliefSnapshot.Builder b = base.belief().toBuilder();
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse uni = model.universe();

        // Find a class with >= 3 distinct producers: ban one non-first branch and pin another.
        int bannedCount = 0;
        for (int cid = 0; cid < qg.classCount() && bannedCount < 3; cid++) {
            int[] prods = qg.producersOfClass(cid);
            if (prods.length >= 3) {
                QuotientGraph.QuotientRecipe qr = qg.recipeOf(prods[1]);
                if (!qr.branches().isEmpty()) {
                    CompiledRecipeKey rk = qr.branches().getFirst().key();
                    b.banRecipe(rk);
                    bannedCount++;
                }
            }
        }
        // Also ensure at least one owned resource from top roots stays stocked.
        if (uni.resourceCount() > 0 && base.belief().ownedStock().isEmpty()) {
            b.putOwnedStock(uni.resourceOf(0), 16L);
        }
        return new ContextScenario(
            "adversarial_constraints",
            "Stocked base + explicit recipe bans for Layer-1 constraint leak auditing",
            b.build()
        );
    }
}
