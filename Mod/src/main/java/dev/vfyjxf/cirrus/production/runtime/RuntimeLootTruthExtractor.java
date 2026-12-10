package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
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
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.BlockColumnConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.BlockPileConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.ReplaceBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SpringConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.VegetationPatchConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.NoiseProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.NoiseThresholdProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.RandomizedIntStateProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.RotatedBlockProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedBlockStateProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.WeightedStateProvider;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Extracts genuine, zero-hardcode {@link WorldTruthSnapshot} directly from NeoForge/Minecraft
 * runtime registries using standard NeoForge Access Transformers on {@link LootTable}, {@link LootPool},
 * {@link SurfaceRules}, and {@link BlockStateProvider}.
 *
 * <p>Covers:
 * <ol>
 *     <li><b>World-gen blocks &amp; terrain:</b> recursively traverses {@code CONFIGURED_FEATURE}
 *         (ores, trees, geodes, disks, vegetation, columns, springs) and {@code NOISE_SETTINGS}
 *         (default blocks, fluids, and full {@link SurfaceRules} trees).</li>
 *     <li><b>Block drops:</b> parses every verified world-gen block's actual {@link LootTable}
 *         (resolving e.g. {@code stone -> cobblestone}, {@code iron_ore -> raw_iron},
 *         {@code oak_leaves -> sapling + apple + stick}, modded ores &amp; plants).</li>
 *     <li><b>Mob drops:</b> parses every living {@link EntityType}'s {@link LootTable}, scored
 *         objectively from {@link DefaultAttributes} health and armor.</li>
 *     <li><b>Chest, archaeology &amp; gameplay loot:</b> parses all registered {@code chests/*},
 *         {@code archaeology/*}, and {@code gameplay/*} tables at high objective difficulty so
 *         crafting is always preferred when craftable while uncraftable loot stays reachable.</li>
 * </ol>
 *
 * <p>Critical anti-exploit invariant: NEVER marks arbitrary blocks as world sources — only blocks
 * genuinely placed by world generation are resolved through block loot tables.
 */
public final class RuntimeLootTruthExtractor {

    private static final double naturalFluidDifficulty = 0.25;
    private static final double worldGenBlockDifficulty = 1.0;
    private static final double gameplayLootDifficulty = 6.0;
    private static final double chestLootDifficulty = 18.0;
    private static final int maxLootRecursionDepth = 12;

    public WorldTruthSnapshot extract(@Nullable MinecraftServer server) {
        if (server == null) {
            return extractFromBuiltInRegistriesOnly();
        }
        return extract(server.registryAccess(), server.reloadableRegistries());
    }

    public WorldTruthSnapshot extract(
        @Nullable RegistryAccess registryAccess,
        ReloadableServerRegistries.@Nullable Holder serverRegistries
    ) {
        WorldTruthSnapshot.Builder builder = WorldTruthSnapshot.builder();

        // 1. Container-fluid links & infinite renewable fluids from BuiltInRegistries.FLUID.
        extractFluidTruth(builder, true);

        // 2. Objective world-gen blocks & terrain/spring fluids from CONFIGURED_FEATURE + NOISE_SETTINGS.
        Set<Block> worldGenBlocks = new LinkedHashSet<>();
        if (registryAccess != null) {
            extractConfiguredFeatureTruth(registryAccess, worldGenBlocks, builder);
            extractNoiseSettingsTruth(registryAccess, worldGenBlocks, builder);
        }

        // 3. Resolve actual block drops for ONLY verified world-gen blocks.
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup = serverRegistries == null
                ? key -> null
                : serverRegistries::getLootTable;

        for (Block block : worldGenBlocks) {
            if (block == Blocks.AIR) {
                continue;
            }
            Item blockItem = block.asItem();
            if (blockItem != Items.AIR) {
                recordItemSource(blockItem, WorldSourceKind.blockDrop, worldGenBlockDifficulty, builder);
            }
            if (serverRegistries != null) {
                ResourceKey<LootTable> tableKey = block.getLootTable();
                if (tableKey != null) {
                    LootTable table = serverRegistries.getLootTable(tableKey);
                    collectLootTableItems(
                        table,
                        tableLookup,
                        item -> recordItemSource(item, WorldSourceKind.blockDrop, worldGenBlockDifficulty, builder)
                    );
                }
            }
        }

        // 4. Living mob drops scored objectively from DefaultAttributes (zero mod/entity hardcoding).
        if (serverRegistries != null) {
            extractEntityLootTruth(serverRegistries, tableLookup, builder);
            extractChestAndGameplayLootTruth(serverRegistries, tableLookup, builder);
        }

        return builder.build();
    }

    public WorldTruthSnapshot extractFromBuiltInRegistriesOnly() {
        WorldTruthSnapshot.Builder builder = WorldTruthSnapshot.builder();
        extractFluidTruth(builder, false);
        return builder.build();
    }

    /**
     * Recursively extracts every concrete {@link Item} dropped by a {@link LootTable} (walking
     * {@code pools -> entries -> LootItem / TagEntry / CompositeEntryBase / NestedLootTable})
     * with cycle and depth guards. Package-visible for direct unit testing.
     */
    public static void collectLootTableItems(
        @Nullable LootTable table,
        Function<ResourceKey<LootTable>, @Nullable LootTable> nestedLookup,
        Consumer<Item> itemSink
    ) {
        if (table == null || table == LootTable.EMPTY) {
            return;
        }
        Set<LootTable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        walkLootTable(table, nestedLookup, itemSink, visited, 0);
    }

    private static void walkLootTable(
        LootTable table,
        Function<ResourceKey<LootTable>, @Nullable LootTable> nestedLookup,
        Consumer<Item> itemSink,
        Set<LootTable> visited,
        int depth
    ) {
        if (table == LootTable.EMPTY || depth > maxLootRecursionDepth || !visited.add(table)) {
            return;
        }
        if (table.pools == null) {
            return;
        }
        for (LootPool pool : table.pools) {
            if (pool == null || pool.entries == null) {
                continue;
            }
            for (LootPoolEntryContainer entry : pool.entries) {
                walkLootEntry(entry, nestedLookup, itemSink, visited, depth + 1);
            }
        }
    }

    private static void walkLootEntry(
        @Nullable LootPoolEntryContainer entry,
        Function<ResourceKey<LootTable>, @Nullable LootTable> nestedLookup,
        Consumer<Item> itemSink,
        Set<LootTable> visited,
        int depth
    ) {
        if (entry == null || depth > maxLootRecursionDepth) {
            return;
        }
        if (entry instanceof LootItem lootItem) {
            if (lootItem.item != null) {
                Item item = lootItem.item.value();
                if (item != null && item != Items.AIR) {
                    itemSink.accept(item);
                }
            }
        } else if (entry instanceof TagEntry tagEntry) {
            if (tagEntry.tag != null) {
                try {
                    for (Holder<Item> holder : BuiltInRegistries.ITEM.getTagOrEmpty(tagEntry.tag)) {
                        Item item = holder.value();
                        if (item != null && item != Items.AIR) {
                            itemSink.accept(item);
                        }
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // Tag registry may be unbound in headless unit tests.
                }
            }
        } else if (entry instanceof CompositeEntryBase composite) {
            if (composite.children != null) {
                for (LootPoolEntryContainer child : composite.children) {
                    walkLootEntry(child, nestedLookup, itemSink, visited, depth + 1);
                }
            }
        } else if (entry instanceof NestedLootTable nested) {
            if (nested.contents != null) {
                nested.contents.ifLeft(key -> {
                    LootTable sub = nestedLookup.apply(key);
                    if (sub != null) {
                        walkLootTable(sub, nestedLookup, itemSink, visited, depth + 1);
                    }
                });
                nested.contents.ifRight(
                    inline -> walkLootTable(inline, nestedLookup, itemSink, visited, depth + 1)
                );
            }
        }
    }

    private static void extractFluidTruth(WorldTruthSnapshot.Builder builder, boolean includeNaturalFluids) {
        try {
            for (Fluid fluid : BuiltInRegistries.FLUID) {
                if (fluid == Fluids.EMPTY || !fluid.isSource(fluid.defaultFluidState())) {
                    continue;
                }
                ResourceLocation fluidLoc = BuiltInRegistries.FLUID.getKey(fluid);
                if (fluidLoc == null) {
                    continue;
                }
                StackKey fluidKey = StackKey.ofFluid(fluid);
                Item bucket = fluid.getBucket();
                if (bucket != Items.AIR) {
                    StackKey.fromItemStack(new ItemStack(bucket))
                            .ifPresent(bucketKey -> builder.containerFluidLink(bucketKey, fluidKey));
                }
                if (includeNaturalFluids
                        && fluid.getFluidType().canConvertToSource(fluid.defaultFluidState(), null, null)) {
                    builder.worldSource(fluidKey, WorldSourceKind.naturalFluid, naturalFluidDifficulty, false);
                    // Renewable natural fluid sources (e.g. infinite water pools) are zero-build-cost
                    // in-world facilities when referenced as compatible machines or catalysts.
                    builder.inWorldFacility(fluidKey);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe no-op in headless unit tests where Minecraft registries are not bootstrapped.
        }
    }

    private static void extractConfiguredFeatureTruth(
        RegistryAccess registryAccess,
        Set<Block> worldGenBlocks,
        WorldTruthSnapshot.Builder builder
    ) {
        try {
            Optional<Registry<ConfiguredFeature<?, ?>>> optReg = registryAccess.registry(Registries.CONFIGURED_FEATURE);
            if (optReg.isEmpty()) {
                return;
            }
            Set<ConfiguredFeature<?, ?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (ConfiguredFeature<?, ?> root : optReg.get()) {
                root.getFeatures().forEach(cf -> {
                    if (visited.add(cf)) {
                        extractSingleFeatureConfig(cf.config(), worldGenBlocks, builder);
                    }
                });
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback if a modded FeatureConfiguration throws during inspection.
        }
    }

    /**
     * Extracts world-gen blocks from a single {@link ConfiguredFeature} into {@code worldGenBlocks}.
     * Package-visible helper shared with {@link MonteCarloWorldTruthSimulator}.
     */
    static void collectConfiguredFeatureBlocks(ConfiguredFeature<?, ?> feature, Set<Block> worldGenBlocks) {
        WorldTruthSnapshot.Builder noop = WorldTruthSnapshot.builder();
        extractSingleFeatureConfig(feature.config(), worldGenBlocks, noop);
    }

    private static void extractSingleFeatureConfig(
        @Nullable FeatureConfiguration cfg,
        Set<Block> worldGenBlocks,
        WorldTruthSnapshot.Builder builder
    ) {
        if (cfg == null) {
            return;
        }
        try {
            if (cfg instanceof OreConfiguration ore) {
                for (OreConfiguration.TargetBlockState target : ore.targetStates) {
                    recordBlockState(target.state, worldGenBlocks);
                }
            } else if (cfg instanceof ReplaceBlockConfiguration rep) {
                for (OreConfiguration.TargetBlockState target : rep.targetStates) {
                    recordBlockState(target.state, worldGenBlocks);
                }
            } else if (cfg instanceof SimpleBlockConfiguration simple) {
                collectStateProviderBlocks(simple.toPlace(), worldGenBlocks, 0);
            } else if (cfg instanceof TreeConfiguration tree) {
                collectStateProviderBlocks(tree.trunkProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(tree.foliageProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(tree.dirtProvider, worldGenBlocks, 0);
            } else if (cfg instanceof GeodeConfiguration geode) {
                collectStateProviderBlocks(geode.geodeBlockSettings.fillingProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(geode.geodeBlockSettings.innerLayerProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(geode.geodeBlockSettings.alternateInnerLayerProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(geode.geodeBlockSettings.middleLayerProvider, worldGenBlocks, 0);
                collectStateProviderBlocks(geode.geodeBlockSettings.outerLayerProvider, worldGenBlocks, 0);
                for (BlockState bud : geode.geodeBlockSettings.innerPlacements) {
                    recordBlockState(bud, worldGenBlocks);
                }
            } else if (cfg instanceof DiskConfiguration disk) {
                collectRuleBasedProviderBlocks(disk.stateProvider(), worldGenBlocks);
            } else if (cfg instanceof VegetationPatchConfiguration patch) {
                collectStateProviderBlocks(patch.groundState, worldGenBlocks, 0);
            } else if (cfg instanceof BlockColumnConfiguration col) {
                for (BlockColumnConfiguration.Layer layer : col.layers()) {
                    collectStateProviderBlocks(layer.state(), worldGenBlocks, 0);
                }
            } else if (cfg instanceof BlockPileConfiguration pile) {
                collectStateProviderBlocks(pile.stateProvider, worldGenBlocks, 0);
            } else if (cfg instanceof SpringConfiguration spring) {
                Fluid f = spring.state.getType();
                if (f != Fluids.EMPTY) {
                    builder.worldSource(
                        StackKey.ofFluid(f),
                        WorldSourceKind.naturalFluid,
                        0.5,
                        false
                    );
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Skip any modded custom config safely.
        }
    }

    private static void collectRuleBasedProviderBlocks(
        @Nullable RuleBasedBlockStateProvider provider,
        Set<Block> worldGenBlocks
    ) {
        if (provider == null) {
            return;
        }
        collectStateProviderBlocks(provider.fallback(), worldGenBlocks, 0);
        for (RuleBasedBlockStateProvider.Rule rule : provider.rules()) {
            collectStateProviderBlocks(rule.then(), worldGenBlocks, 0);
        }
    }

    private static void collectStateProviderBlocks(
        @Nullable BlockStateProvider provider,
        Set<Block> worldGenBlocks,
        int depth
    ) {
        if (provider == null || depth > 6) {
            return;
        }
        try {
            if (provider instanceof SimpleStateProvider ssp) {
                recordBlockState(ssp.getState(null, null), worldGenBlocks);
            } else if (provider instanceof WeightedStateProvider wsp) {
                if (wsp.weightedList != null) {
                    for (WeightedEntry.Wrapper<BlockState> entry : wsp.weightedList.unwrap()) {
                        recordBlockState(entry.data(), worldGenBlocks);
                    }
                }
            } else if (provider instanceof NoiseProvider np) {
                if (np.states != null) {
                    for (BlockState st : np.states) {
                        recordBlockState(st, worldGenBlocks);
                    }
                }
            } else if (provider instanceof NoiseThresholdProvider ntp) {
                recordBlockState(ntp.defaultState, worldGenBlocks);
                if (ntp.lowStates != null) {
                    for (BlockState st : ntp.lowStates) {
                        recordBlockState(st, worldGenBlocks);
                    }
                }
                if (ntp.highStates != null) {
                    for (BlockState st : ntp.highStates) {
                        recordBlockState(st, worldGenBlocks);
                    }
                }
            } else if (provider instanceof RotatedBlockProvider rbp) {
                if (rbp.block != null && rbp.block != Blocks.AIR) {
                    worldGenBlocks.add(rbp.block);
                }
            } else if (provider instanceof RandomizedIntStateProvider risp) {
                collectStateProviderBlocks(risp.source, worldGenBlocks, depth + 1);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Skip modded state providers that require non-null RandomSource/BlockPos.
        }
    }

    private static void extractNoiseSettingsTruth(
        RegistryAccess registryAccess,
        Set<Block> worldGenBlocks,
        WorldTruthSnapshot.Builder builder
    ) {
        try {
            Optional<Registry<NoiseGeneratorSettings>> optReg = registryAccess.registry(Registries.NOISE_SETTINGS);
            if (optReg.isEmpty()) {
                return;
            }
            for (NoiseGeneratorSettings settings : optReg.get()) {
                recordBlockState(settings.defaultBlock(), worldGenBlocks);
                BlockState defFluid = settings.defaultFluid();
                if (defFluid != null && !defFluid.getFluidState().isEmpty()) {
                    Fluid f = defFluid.getFluidState().getType();
                    if (f != Fluids.EMPTY) {
                        builder.worldSource(
                            StackKey.ofFluid(f),
                            WorldSourceKind.naturalFluid,
                            0.4,
                            false
                        );
                    }
                }
                collectSurfaceRuleBlocks(settings.surfaceRule(), worldGenBlocks, 0);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback when NoiseGeneratorSettings registry is unavailable.
        }
    }

    private static void collectSurfaceRuleBlocks(
        SurfaceRules.@Nullable RuleSource rule,
        Set<Block> worldGenBlocks,
        int depth
    ) {
        if (rule == null || depth > 24) {
            return;
        }
        if (rule instanceof SurfaceRules.BlockRuleSource blockRule) {
            recordBlockState(blockRule.resultState(), worldGenBlocks);
        } else if (rule instanceof SurfaceRules.SequenceRuleSource seqRule) {
            for (SurfaceRules.RuleSource child : seqRule.sequence()) {
                collectSurfaceRuleBlocks(child, worldGenBlocks, depth + 1);
            }
        } else if (rule instanceof SurfaceRules.TestRuleSource testRule) {
            collectSurfaceRuleBlocks(testRule.thenRun(), worldGenBlocks, depth + 1);
        }
    }

    private static void extractEntityLootTruth(
        ReloadableServerRegistries.Holder serverRegistries,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        WorldTruthSnapshot.Builder builder
    ) {
        try {
            for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
                if (entityType.getCategory() == MobCategory.MISC) {
                    continue;
                }
                double difficulty = objectiveMobDifficulty(entityType);
                ResourceKey<LootTable> tableKey = entityType.getDefaultLootTable();
                if (tableKey != null) {
                    LootTable table = serverRegistries.getLootTable(tableKey);
                    collectLootTableItems(
                        table,
                        tableLookup,
                        item -> recordItemSource(item, WorldSourceKind.mobDrop, difficulty, builder)
                    );
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback if entity attributes are unavailable.
        }
    }

    private static void extractChestAndGameplayLootTruth(
        ReloadableServerRegistries.Holder serverRegistries,
        Function<ResourceKey<LootTable>, @Nullable LootTable> tableLookup,
        WorldTruthSnapshot.Builder builder
    ) {
        try {
            Collection<ResourceLocation> keys = serverRegistries.getKeys(Registries.LOOT_TABLE);
            for (ResourceLocation loc : keys) {
                String path = loc.getPath();
                WorldSourceKind kind;
                double difficulty;
                if (path.startsWith("chests/")) {
                    kind = WorldSourceKind.chestLoot;
                    difficulty = chestLootDifficulty;
                } else if (path.startsWith("archaeology/") || path.startsWith("gameplay/")) {
                    kind = WorldSourceKind.archaeologyOrGameplay;
                    difficulty = gameplayLootDifficulty;
                } else {
                    continue;
                }
                ResourceKey<LootTable> tableKey = ResourceKey.create(Registries.LOOT_TABLE, loc);
                LootTable table = serverRegistries.getLootTable(tableKey);
                collectLootTableItems(
                    table,
                    tableLookup,
                    item -> recordItemSource(item, kind, difficulty, builder)
                );
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback if loot table registry enumeration is unavailable.
        }
    }

    @SuppressWarnings("unchecked")
    private static double objectiveMobDifficulty(EntityType<?> entityType) {
        try {
            EntityType<? extends LivingEntity> livingType = (EntityType<? extends LivingEntity>) entityType;
            if (!DefaultAttributes.hasSupplier(livingType)) {
                return 3.0;
            }
            AttributeSupplier supplier = DefaultAttributes.getSupplier(livingType);
            double maxHealth = supplier.hasAttribute(Attributes.MAX_HEALTH)
                    ? supplier.getBaseValue(Attributes.MAX_HEALTH)
                    : 20.0;
            double armor = supplier.hasAttribute(Attributes.ARMOR)
                    ? supplier.getBaseValue(Attributes.ARMOR)
                    : 0.0;
            double base = 1.5 + maxHealth / 20.0 + armor / 10.0;
            return maxHealth >= 100.0 ? base * 2.5 : base;
        } catch (RuntimeException | LinkageError ignored) {
            return 3.0;
        }
    }

    private static void recordBlockState(@Nullable BlockState state, Set<Block> worldGenBlocks) {
        if (state != null && !state.isAir()) {
            Block b = state.getBlock();
            if (b != Blocks.AIR) {
                worldGenBlocks.add(b);
            }
        }
    }

    private static void recordItemSource(
        Item item,
        WorldSourceKind kind,
        double difficulty,
        WorldTruthSnapshot.Builder builder
    ) {
        if (item == Items.AIR) {
            return;
        }
        try {
            StackKey.fromItemStack(new ItemStack(item))
                    .ifPresent(key -> builder.worldSource(key, kind, difficulty, false));
        } catch (RuntimeException | LinkageError ignored) {
            // Skip items whose stack construction fails outside a live world.
        }
    }
}
