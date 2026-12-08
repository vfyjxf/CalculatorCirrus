package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloMetadata;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.Function;

/**
 * Optional deterministic Monte Carlo world-truth simulator (similar in spirit to JER's worldgen
 * and loot-table profiling, without generating heavy live chunks).
 *
 * <p>Combines:
 * <ol>
 *     <li><b>PlacedFeature chunk-column Monte Carlo sampling</b>: evaluates {@link CountPlacement},
 *         {@link RarityFilter}, and {@link OreConfiguration#size} over {@code chunksSampled} seeded
 *         chunk draws to measure empirical {@code expectedYieldPerChunk}, {@code hitProbability},
 *         and dimension provenance ({@code minecraft:overworld / the_nether / the_end / modded}).</li>
 *     <li><b>Weighted LootTable Monte Carlo rolling</b>: runs {@code lootRollsPerTable} seeded draws
 *         through block, mob, chest, and gameplay {@link LootTable}s to capture empirical drop
 *         expectations and rare-drop probabilities.</li>
 * </ol>
 */
public final class MonteCarloWorldTruthSimulator {

    public record SimulationConfig(
        long seed,
        int chunksSampled,
        int lootRollsPerTable
    ) {
        public static final SimulationConfig defaults = new SimulationConfig(20261208L, 128, 128);

        public SimulationConfig {
            chunksSampled = Math.max(16, chunksSampled);
            lootRollsPerTable = Math.max(16, lootRollsPerTable);
        }
    }

    private static final int maxLootDepth = 10;

    private record LootRollStats(double expectedYieldPerRoll, double hitProbability, int rolls) {}

    public WorldTruthSnapshot simulateAndMerge(
        WorldTruthSnapshot baseTruth,
        @Nullable MinecraftServer server,
        SimulationConfig config
    ) {
        Objects.requireNonNull(baseTruth, "baseTruth");
        Objects.requireNonNull(config, "config");
        if (server == null) {
            return baseTruth;
        }
        return simulateAndMerge(baseTruth, server.registryAccess(), server.reloadableRegistries(), config);
    }

    public WorldTruthSnapshot simulateAndMerge(
        WorldTruthSnapshot baseTruth,
        @Nullable RegistryAccess registryAccess,
        ReloadableServerRegistries.@Nullable Holder serverRegistries,
        SimulationConfig config
    ) {
        Objects.requireNonNull(baseTruth, "baseTruth");
        Objects.requireNonNull(config, "config");
        if (registryAccess == null && serverRegistries == null) {
            return baseTruth;
        }

        SplittableRandom rng = new SplittableRandom(config.seed());
        Set<String> dimsObserved = new LinkedHashSet<>();
        dimsObserved.add("minecraft:overworld");
        WorldTruthSnapshot.Builder mcBuilder = WorldTruthSnapshot.builder();

        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup = serverRegistries == null
                ? key -> null
                : serverRegistries::getLootTable;

        // 1. Monte Carlo PlacedFeature chunk sampling (ores, trees, surface blocks) with biome/dimension mapping.
        if (registryAccess != null) {
            Map<PlacedFeature, String> featureDims = mapPlacedFeatureDimensions(registryAccess, dimsObserved);
            simulatePlacedFeatures(
                registryAccess,
                serverRegistries,
                tableLookup,
                featureDims,
                config,
                rng,
                mcBuilder
            );
        }

        // 2. Monte Carlo LootTable sampling for mobs, chests, and archaeology/gameplay tables.
        if (serverRegistries != null) {
            simulateEntityLootTables(serverRegistries, tableLookup, config, rng, mcBuilder);
            simulateChestAndGameplayTables(serverRegistries, tableLookup, config, rng, mcBuilder);
        }

        mcBuilder.monteCarloMetadata(
            new MonteCarloMetadata(
                "cirrus_mc_sim",
                config.seed(),
                config.chunksSampled(),
                config.lootRollsPerTable(),
                dimsObserved
            )
        );
        return baseTruth.mergeWith(mcBuilder.build());
    }

    private static Map<PlacedFeature, String> mapPlacedFeatureDimensions(
        RegistryAccess registryAccess,
        Set<String> dimsObserved
    ) {
        Map<PlacedFeature, String> out = new IdentityHashMap<>();
        try {
            Optional<Registry<LevelStem>> stemsOpt = registryAccess.registry(Registries.LEVEL_STEM);
            if (stemsOpt.isPresent()) {
                for (Map.Entry<ResourceKey<LevelStem>, LevelStem> entry : stemsOpt.get().entrySet()) {
                    String dimId = entry.getKey().location().toString();
                    dimsObserved.add(dimId);
                    var biomeSource = entry.getValue().generator().getBiomeSource();
                    for (Holder<Biome> biomeHolder : biomeSource.possibleBiomes()) {
                        Biome biome = biomeHolder.value();
                        for (var stepSet : biome.getGenerationSettings().features()) {
                            for (Holder<PlacedFeature> pfHolder : stepSet) {
                                PlacedFeature pf = pfHolder.value();
                                out.merge(pf, dimId, MonteCarloWorldTruthSimulator::preferCloserDimension);
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Dimension stem inspection is best-effort.
        }
        return out;
    }

    private static String preferCloserDimension(String existing, String incoming) {
        if ("minecraft:overworld".equals(existing) || "minecraft:overworld".equals(incoming)) {
            return "minecraft:overworld";
        }
        if ("minecraft:the_nether".equals(existing) || "minecraft:the_nether".equals(incoming)) {
            return "minecraft:the_nether";
        }
        return existing;
    }

    private static void simulatePlacedFeatures(
        RegistryAccess registryAccess,
        ReloadableServerRegistries.@Nullable Holder serverRegistries,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        Map<PlacedFeature, String> featureDims,
        SimulationConfig config,
        SplittableRandom rng,
        WorldTruthSnapshot.Builder mcBuilder
    ) {
        try {
            Optional<Registry<PlacedFeature>> placedOpt = registryAccess.registry(Registries.PLACED_FEATURE);
            if (placedOpt.isEmpty()) {
                return;
            }
            RandomSource mcRand = RandomSource.create(config.seed() ^ 0x9e3779b97f4a7c15L);
            Map<Block, Double> totalBlocksPerChunk = new LinkedHashMap<>();
            Map<Block, Double> chunkHitProb = new LinkedHashMap<>();
            Map<Block, String> blockDim = new HashMap<>();

            int chunks = config.chunksSampled();
            for (PlacedFeature pf : placedOpt.get()) {
                String dim = featureDims.getOrDefault(pf, "minecraft:overworld");
                Map<Block, Double> veinWeights = extractFeatureBlockWeights(pf.feature().value());
                if (veinWeights.isEmpty()) {
                    continue;
                }
                double totalExpectedPlacements = 0.0;
                int chunksWithHit = 0;
                for (int c = 0; c < chunks; c++) {
                    double count = simulatePlacementCountPerChunk(pf.placement(), mcRand, rng);
                    if (count > 0.0) {
                        chunksWithHit++;
                        totalExpectedPlacements += count;
                    }
                }
                double meanPlacements = totalExpectedPlacements / chunks;
                double hitP = (double) chunksWithHit / chunks;
                if (meanPlacements <= 0.0) {
                    continue;
                }
                for (Map.Entry<Block, Double> ve : veinWeights.entrySet()) {
                    Block block = ve.getKey();
                    double perChunk = meanPlacements * ve.getValue();
                    totalBlocksPerChunk.merge(block, perChunk, Double::sum);
                    chunkHitProb.merge(block, hitP, (a, b) -> 1.0 - (1.0 - a) * (1.0 - b));
                    blockDim.merge(block, dim, MonteCarloWorldTruthSimulator::preferCloserDimension);
                }
            }

            for (Map.Entry<Block, Double> e : totalBlocksPerChunk.entrySet()) {
                Block block = e.getKey();
                double blocksPerChunk = e.getValue();
                double hitP = Math.max(0.005, Math.min(1.0, chunkHitProb.getOrDefault(block, 0.25)));
                String dim = blockDim.getOrDefault(block, "minecraft:overworld");

                Item blockItem = block.asItem();
                if (blockItem != Items.AIR) {
                    recordEvidence(
                        blockItem,
                        WorldSourceKind.blockDrop,
                        dim,
                        blocksPerChunk,
                        1.0,
                        hitP,
                        chunks,
                        mcBuilder
                    );
                }
                if (serverRegistries != null) {
                    ResourceKey<LootTable> tableKey = block.getLootTable();
                    if (tableKey != null) {
                        LootTable table = serverRegistries.getLootTable(tableKey);
                        Map<Item, LootRollStats> drops = simulateLootTableRolls(
                            table, tableLookup, config.lootRollsPerTable(), rng
                        );
                        for (Map.Entry<Item, LootRollStats> de : drops.entrySet()) {
                            LootRollStats st = de.getValue();
                            double itemPerChunk = blocksPerChunk * st.expectedYieldPerRoll();
                            double combinedHit = Math.max(0.005, Math.min(1.0, hitP * st.hitProbability()));
                            recordEvidence(
                                de.getKey(),
                                WorldSourceKind.blockDrop,
                                dim,
                                itemPerChunk,
                                st.expectedYieldPerRoll(),
                                combinedHit,
                                chunks,
                                mcBuilder
                            );
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback when placed features cannot be evaluated outside full server bootstrap.
        }
    }

    private static double simulatePlacementCountPerChunk(
        List<PlacementModifier> modifiers,
        RandomSource mcRand,
        SplittableRandom rng
    ) {
        double count = 1.0;
        for (PlacementModifier mod : modifiers) {
            if (mod instanceof CountPlacement cp) {
                // CountPlacement samples count via its IntProvider; approximate via count() if accessible, else 1..4.
                int sampled = sampleCountPlacement(cp, mcRand);
                count *= Math.max(0, sampled);
            } else if (mod instanceof RarityFilter) {
                // Standard Minecraft RarityFilter passes with probability 1 / chance.
                int chance = extractRarityChance(mod);
                if (chance > 1 && rng.nextInt(chance) != 0) {
                    return 0.0;
                }
            }
        }
        return count;
    }

    private static int sampleCountPlacement(CountPlacement cp, RandomSource rand) {
        try {
            var field = CountPlacement.class.getDeclaredField("count");
            field.setAccessible(true);
            Object provider = field.get(cp);
            if (provider instanceof IntProvider ip) {
                return ip.sample(rand);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fall back to neutral single placement per chunk.
        }
        return 1;
    }

    private static int extractRarityChance(PlacementModifier rf) {
        try {
            var field = RarityFilter.class.getDeclaredField("chance");
            field.setAccessible(true);
            return Math.max(1, field.getInt(rf));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 1;
        }
    }

    private static Map<Block, Double> extractFeatureBlockWeights(ConfiguredFeature<?, ?> cf) {
        Map<Block, Double> out = new LinkedHashMap<>();
        FeatureConfiguration cfg = cf.config();
        if (cfg instanceof OreConfiguration ore) {
            double sizeFactor = Math.max(1.0, ore.size * 0.55);
            int targetCount = Math.max(1, ore.targetStates.size());
            for (OreConfiguration.TargetBlockState ts : ore.targetStates) {
                BlockState st = ts.state;
                if (st != null && !st.isAir() && st.getBlock() != Blocks.AIR) {
                    out.merge(st.getBlock(), sizeFactor / targetCount, Double::sum);
                }
            }
        } else if (cfg instanceof TreeConfiguration) {
            // Trees yield multiple logs & leaves per placed tree.
            Set<Block> blocks = new LinkedHashSet<>();
            RuntimeLootTruthExtractor.collectConfiguredFeatureBlocks(cf, blocks);
            for (Block b : blocks) {
                out.merge(b, 5.0, Double::sum);
            }
        } else if (cfg instanceof SimpleBlockConfiguration) {
            Set<Block> blocks = new LinkedHashSet<>();
            RuntimeLootTruthExtractor.collectConfiguredFeatureBlocks(cf, blocks);
            for (Block b : blocks) {
                out.merge(b, 1.0, Double::sum);
            }
        } else {
            Set<Block> blocks = new LinkedHashSet<>();
            RuntimeLootTruthExtractor.collectConfiguredFeatureBlocks(cf, blocks);
            for (Block b : blocks) {
                out.merge(b, 2.0, Double::sum);
            }
        }
        return out;
    }

    private static void simulateEntityLootTables(
        ReloadableServerRegistries.Holder serverRegistries,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        SimulationConfig config,
        SplittableRandom rng,
        WorldTruthSnapshot.Builder mcBuilder
    ) {
        try {
            int rolls = config.lootRollsPerTable();
            for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
                if (entityType.getCategory() == MobCategory.MISC) {
                    continue;
                }
                ResourceKey<LootTable> tableKey = entityType.getDefaultLootTable();
                if (tableKey == null) {
                    continue;
                }
                LootTable table = serverRegistries.getLootTable(tableKey);
                Map<Item, LootRollStats> stats = simulateLootTableRolls(table, tableLookup, rolls, rng);
                for (Map.Entry<Item, LootRollStats> e : stats.entrySet()) {
                    LootRollStats st = e.getValue();
                    recordEvidence(
                        e.getKey(),
                        WorldSourceKind.mobDrop,
                        "",
                        0.0,
                        st.expectedYieldPerRoll(),
                        st.hitProbability(),
                        st.rolls(),
                        mcBuilder
                    );
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback.
        }
    }

    private static void simulateChestAndGameplayTables(
        ReloadableServerRegistries.Holder serverRegistries,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        SimulationConfig config,
        SplittableRandom rng,
        WorldTruthSnapshot.Builder mcBuilder
    ) {
        try {
            int rolls = config.lootRollsPerTable();
            Collection<ResourceLocation> keys = serverRegistries.getKeys(Registries.LOOT_TABLE);
            for (ResourceLocation loc : keys) {
                String path = loc.getPath();
                WorldSourceKind kind;
                if (path.startsWith("chests/")) {
                    kind = WorldSourceKind.chestLoot;
                } else if (path.startsWith("archaeology/") || path.startsWith("gameplay/")) {
                    kind = WorldSourceKind.archaeologyOrGameplay;
                } else {
                    continue;
                }
                String dimHint = inferDimensionHintFromPath(path);
                LootTable table = serverRegistries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, loc));
                Map<Item, LootRollStats> stats = simulateLootTableRolls(table, tableLookup, rolls, rng);
                for (Map.Entry<Item, LootRollStats> e : stats.entrySet()) {
                    LootRollStats st = e.getValue();
                    recordEvidence(
                        e.getKey(),
                        kind,
                        dimHint,
                        0.0,
                        st.expectedYieldPerRoll(),
                        st.hitProbability(),
                        st.rolls(),
                        mcBuilder
                    );
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback.
        }
    }

    private static String inferDimensionHintFromPath(String lootPath) {
        if (lootPath.contains("end_city")) {
            return "minecraft:the_end";
        }
        if (lootPath.contains("nether") || lootPath.contains("bastion")) {
            return "minecraft:the_nether";
        }
        return "minecraft:overworld";
    }

    private static Map<Item, LootRollStats> simulateLootTableRolls(
        @Nullable LootTable table,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        int rolls,
        SplittableRandom rng
    ) {
        if (table == null || table == LootTable.EMPTY || table.pools == null || table.pools.isEmpty()) {
            return Map.of();
        }
        Map<Item, Long> totalCounts = new LinkedHashMap<>();
        Map<Item, Integer> hitTrials = new LinkedHashMap<>();
        Map<Item, Integer> trialScratch = new HashMap<>();

        for (int r = 0; r < rolls; r++) {
            trialScratch.clear();
            Set<LootTable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            rollTableOnce(table, tableLookup, rng, trialScratch, visited, 0);
            for (Map.Entry<Item, Integer> te : trialScratch.entrySet()) {
                if (te.getValue() > 0) {
                    totalCounts.merge(te.getKey(), (long) te.getValue(), Long::sum);
                    hitTrials.merge(te.getKey(), 1, Integer::sum);
                }
            }
        }
        if (totalCounts.isEmpty()) {
            return Map.of();
        }
        Map<Item, LootRollStats> result = new LinkedHashMap<>(totalCounts.size() * 2);
        for (Map.Entry<Item, Long> e : totalCounts.entrySet()) {
            Item item = e.getKey();
            double mean = (double) e.getValue() / rolls;
            double hitP = Math.min(1.0, (double) hitTrials.getOrDefault(item, 0) / rolls);
            result.put(item, new LootRollStats(mean, hitP, rolls));
        }
        return result;
    }

    private static void rollTableOnce(
        LootTable table,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        SplittableRandom rng,
        Map<Item, Integer> sink,
        Set<LootTable> visited,
        int depth
    ) {
        if (table == LootTable.EMPTY || depth > maxLootDepth || !visited.add(table) || table.pools == null) {
            return;
        }
        for (LootPool pool : table.pools) {
            if (pool == null || pool.entries == null || pool.entries.isEmpty()) {
                continue;
            }
            List<LootPoolEntryContainer> entries = pool.entries;
            int totalWeight = 0;
            int[] weights = new int[entries.size()];
            for (int i = 0; i < entries.size(); i++) {
                int w = entryWeight(entries.get(i));
                weights[i] = w;
                totalWeight += w;
            }
            if (totalWeight <= 0) {
                continue;
            }
            int pick = rng.nextInt(totalWeight);
            int acc = 0;
            for (int i = 0; i < entries.size(); i++) {
                acc += weights[i];
                if (pick < acc) {
                    resolveSelectedEntry(entries.get(i), tableLookup, rng, sink, visited, depth + 1);
                    break;
                }
            }
        }
    }

    private static int entryWeight(LootPoolEntryContainer entry) {
        if (entry instanceof LootPoolSingletonContainer singleton) {
            try {
                var field = LootPoolSingletonContainer.class.getDeclaredField("weight");
                field.setAccessible(true);
                return Math.max(1, field.getInt(singleton));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return 1;
            }
        }
        return 1;
    }

    private static void resolveSelectedEntry(
        LootPoolEntryContainer entry,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        SplittableRandom rng,
        Map<Item, Integer> sink,
        Set<LootTable> visited,
        int depth
    ) {
        if (depth > maxLootDepth) {
            return;
        }
        if (entry instanceof LootItem lootItem) {
            if (lootItem.item != null) {
                Item item = lootItem.item.value();
                if (item != null && item != Items.AIR) {
                    sink.merge(item, 1, Integer::sum);
                }
            }
        } else if (entry instanceof TagEntry tagEntry) {
            if (tagEntry.tag != null) {
                List<Item> candidates = new ArrayList<>();
                try {
                    for (Holder<Item> h : BuiltInRegistries.ITEM.getTagOrEmpty(tagEntry.tag)) {
                        Item item = h.value();
                        if (item != null && item != Items.AIR) {
                            candidates.add(item);
                        }
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // Tag unavailable in headless tests.
                }
                if (!candidates.isEmpty()) {
                    Item chosen = candidates.get(rng.nextInt(candidates.size()));
                    sink.merge(chosen, 1, Integer::sum);
                }
            }
        } else if (entry instanceof CompositeEntryBase composite) {
            if (composite.children != null && !composite.children.isEmpty()) {
                LootPoolEntryContainer child = composite.children.get(rng.nextInt(composite.children.size()));
                resolveSelectedEntry(child, tableLookup, rng, sink, visited, depth + 1);
            }
        } else if (entry instanceof NestedLootTable nested) {
            if (nested.contents != null) {
                nested.contents.ifLeft(key -> {
                    LootTable sub = tableLookup.apply(key);
                    if (sub != null) {
                        rollTableOnce(sub, tableLookup, rng, sink, visited, depth + 1);
                    }
                });
                nested.contents.ifRight(
                    inline -> rollTableOnce(inline, tableLookup, rng, sink, visited, depth + 1)
                );
            }
        }
    }

    private static void recordEvidence(
        Item item,
        WorldSourceKind kind,
        String dim,
        double perChunk,
        double perRoll,
        double hitProb,
        int samples,
        WorldTruthSnapshot.Builder mcBuilder
    ) {
        if (item == Items.AIR) {
            return;
        }
        try {
            StackKey.fromItemStack(new ItemStack(item)).ifPresent(
                key -> mcBuilder.monteCarloEvidence(
                    new MonteCarloResourceEvidence(key, kind, dim, perChunk, perRoll, hitProb, samples)
                )
            );
        } catch (RuntimeException | LinkageError ignored) {
            // Skip items that fail stack construction outside live world.
        }
    }
}
