package dev.vfyjxf.cirrus.production.harness;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloMetadata;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Pure-JVM Monte Carlo world-truth reference synthesizer for legacy Schema v1 offline traces
 * that lack an embedded runtime {@code worldTruth} section.
 *
 * <p>Uses zero hardcoded mod/item tables: estimates empirical chunk abundance, hit probability,
 * and source kind strictly from graph root topology (producer/consumer centrality, fluid content
 * type, and seeded Monte Carlo sampling trials) so offline benchmarks can exercise the full
 * Monte Carlo difficulty and rare-source stop-detection pathways immediately.
 */
public final class OfflineMonteCarloWorldModel {

    private OfflineMonteCarloWorldModel() {}

    public static WorldTruthSnapshot synthesizeFromUniverse(RecipeUniverse universe, long seed, int trials) {
        Objects.requireNonNull(universe, "universe");
        int resCount = universe.resourceCount();
        int recCount = universe.recipeCount();
        int[] prodCount = new int[resCount];
        int[] consCount = new int[resCount];

        for (int rid = 0; rid < recCount; rid++) {
            UniverseRecipe r = universe.recipeOf(rid);
            for (ProducedOutputSlot out : r.outputs()) {
                prodCount[out.resourceId()]++;
            }
            for (ConsumedInputSlot in : r.consumedInputs()) {
                int[] mems = universe.poolOf(in.poolId()).memberIdsUnsafe();
                for (int m : mems) {
                    consCount[m]++;
                }
            }
        }

        int safeTrials = Math.max(32, trials);
        SplittableRandom rng = new SplittableRandom(seed);
        WorldTruthSnapshot.Builder b = WorldTruthSnapshot.builder();
        Set<String> dims = new LinkedHashSet<>();
        dims.add("minecraft:overworld");

        for (int rid = 0; rid < resCount; rid++) {
            if (prodCount[rid] > 0 || consCount[rid] == 0) {
                continue;
            }
            StackKey key = universe.resourceOf(rid);
            int deg = consCount[rid];
            boolean isFluid = "minecraft:fluid".equals(key.contentTypeId().toString());
            if (isFluid) {
                double hitP = deg >= 5 ? 0.95 : 0.35;
                b.monteCarloEvidence(
                    new MonteCarloResourceEvidence(
                        key,
                        WorldSourceKind.naturalFluid,
                        "minecraft:overworld",
                        deg >= 5 ? 16.0 : 1.0,
                        1.0,
                        hitP,
                        safeTrials
                    )
                );
                if (deg >= 10) {
                    b.inWorldFacility(key);
                }
                continue;
            }

            // Monte Carlo abundance draw calibrated strictly by graph consumption centrality (deg):
            // widely consumed roots (logs/cobble/ores) sample high per-chunk density;
            // isolated 1-consumer roots sample rare/loot/dim-like scarcity so Judge stop-gates are exercised.
            double baseRate = deg >= 20 ? 18.0 : (deg >= 6 ? 4.5 : (deg >= 2 ? 1.0 : 0.08));
            double sumYield = 0.0;
            int hits = 0;
            for (int t = 0; t < safeTrials; t++) {
                double draw = -Math.log(Math.max(1e-9, 1.0 - rng.nextDouble())) * baseRate;
                int discrete = (int) Math.floor(draw);
                if (discrete > 0) {
                    hits++;
                    sumYield += discrete;
                }
            }
            double perChunk = sumYield / safeTrials;
            double hitProb = Math.max(0.005, Math.min(1.0, (double) hits / safeTrials));
            WorldSourceKind kind = deg >= 2 ? WorldSourceKind.blockDrop : WorldSourceKind.chestLoot;
            b.monteCarloEvidence(
                new MonteCarloResourceEvidence(
                    key,
                    kind,
                    "minecraft:overworld",
                    kind == WorldSourceKind.blockDrop ? perChunk : 0.0,
                    Math.max(0.05, perChunk),
                    hitProb,
                    safeTrials
                )
            );
        }

        b.monteCarloMetadata(
            new MonteCarloMetadata("offline_graph_mc_ref", seed, safeTrials, safeTrials, dims)
        );
        return b.build();
    }
}
