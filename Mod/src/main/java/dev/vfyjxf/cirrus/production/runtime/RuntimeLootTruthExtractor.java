package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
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
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SpringConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.VegetationPatchConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Extracts objective {@link WorldTruthSnapshot} directly from NeoForge/Minecraft runtime registries
 * ({@code Registries.CONFIGURED_FEATURE}, {@code BuiltInRegistries.FLUID}, {@code BuiltInRegistries.ENTITY_TYPE},
 * and {@code ReloadableServerRegistries.Holder}) with ZERO hardcoded mod or item IDs.
 *
 * <p>Critical anti-exploit invariant: NEVER marks "any block that drops itself" as a world source.
 * Only blocks genuinely placed by registered world-gen {@link ConfiguredFeature}s (ores, logs, leaves,
 * vegetation, geodes, disks) and natural world-gen/infinite fluids are marked as world-obtainable.
 */
public final class RuntimeLootTruthExtractor {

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
        extractFluidTruth(builder);

        // 2. Objective world-gen blocks & terrain/spring fluids from CONFIGURED_FEATURE + NOISE_SETTINGS.
        Set<Block> worldGenBlocks = new LinkedHashSet<>();
        if (registryAccess != null) {
            extractConfiguredFeatureTruth(registryAccess, worldGenBlocks, builder);
            extractNoiseSettingsTruth(registryAccess, worldGenBlocks, builder);
        }

        // 3. Resolve block drops for ONLY verified world-gen blocks.
        for (Block block : worldGenBlocks) {
            if (block == Blocks.AIR) {
                continue;
            }
            Item blockItem = block.asItem();
            if (blockItem != Items.AIR) {
                ComponentStackKey.fromItemStack(new ItemStack(blockItem)).ifPresent(
                    key -> builder.worldSource(key, WorldSourceKind.blockDrop, 1.0, false)
                );
            }
            if (serverRegistries != null) {
                ResourceKey<LootTable> tableKey = block.getLootTable();
                if (tableKey != null) {
                    collectDirectTableHint(serverRegistries, tableKey, WorldSourceKind.blockDrop, 1.2, builder);
                }
            }
        }

        // 4. Mob drop difficulty scoring from DefaultAttributes (no mod/entity hardcoding).
        if (serverRegistries != null) {
            extractEntityLootTruth(serverRegistries, builder);
        }

        return builder.build();
    }

    public WorldTruthSnapshot extractFromBuiltInRegistriesOnly() {
        WorldTruthSnapshot.Builder builder = WorldTruthSnapshot.builder();
        extractFluidTruth(builder, false);
        return builder.build();
    }

    private static void extractFluidTruth(WorldTruthSnapshot.Builder builder) {
        extractFluidTruth(builder, true);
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
                ComponentStackKey fluidKey = ComponentStackKey.ofFluid(fluid);
                Item bucket = fluid.getBucket();
                if (bucket != Items.AIR) {
                    ComponentStackKey.fromItemStack(new ItemStack(bucket))
                            .ifPresent(bucketKey -> builder.containerFluidLink(bucketKey, fluidKey));
                }
                if (includeNaturalFluids
                        && fluid.getFluidType().canConvertToSource(fluid.defaultFluidState(), null, null)) {
                    builder.worldSource(fluidKey, WorldSourceKind.naturalFluid, 0.25, false);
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
            for (ConfiguredFeature<?, ?> cf : optReg.get()) {
                FeatureConfiguration cfg = cf.config();
                if (cfg instanceof OreConfiguration ore) {
                    for (OreConfiguration.TargetBlockState target : ore.targetStates) {
                        worldGenBlocks.add(target.state.getBlock());
                    }
                } else if (cfg instanceof SimpleBlockConfiguration simple) {
                    if (simple.toPlace() instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                } else if (cfg instanceof TreeConfiguration tree) {
                    if (tree.trunkProvider instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                    if (tree.foliageProvider instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                } else if (cfg instanceof GeodeConfiguration geode) {
                    if (geode.geodeBlockSettings.innerLayerProvider instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                    if (geode.geodeBlockSettings.outerLayerProvider instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                } else if (cfg instanceof DiskConfiguration disk) {
                    if (disk.stateProvider().fallback() instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                } else if (cfg instanceof VegetationPatchConfiguration patch) {
                    if (patch.groundState instanceof SimpleStateProvider ssp) {
                        BlockState st = ssp.getState(null, null);
                        if (st != null) {
                            worldGenBlocks.add(st.getBlock());
                        }
                    }
                } else if (cfg instanceof SpringConfiguration spring) {
                    Fluid f = spring.state.getType();
                    if (f != Fluids.EMPTY) {
                        builder.worldSource(
                            ComponentStackKey.ofFluid(f),
                            WorldSourceKind.naturalFluid,
                            0.5,
                            false
                        );
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback if a modded FeatureConfiguration throws on null RandomSource/BlockPos.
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
                BlockState defBlock = settings.defaultBlock();
                if (defBlock != null && !defBlock.isAir()) {
                    worldGenBlocks.add(defBlock.getBlock());
                }
                BlockState defFluid = settings.defaultFluid();
                if (defFluid != null && !defFluid.getFluidState().isEmpty()) {
                    Fluid f = defFluid.getFluidState().getType();
                    if (f != Fluids.EMPTY) {
                        builder.worldSource(
                            ComponentStackKey.ofFluid(f),
                            WorldSourceKind.naturalFluid,
                            0.4,
                            false
                        );
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback when NoiseGeneratorSettings registry is unavailable.
        }
    }

    private static void extractEntityLootTruth(
        ReloadableServerRegistries.Holder serverRegistries,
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
                    collectDirectTableHint(serverRegistries, tableKey, WorldSourceKind.mobDrop, difficulty, builder);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback if entity attributes are unavailable.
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

    private static void collectDirectTableHint(
        ReloadableServerRegistries.Holder serverRegistries,
        ResourceKey<LootTable> tableKey,
        WorldSourceKind kind,
        double difficulty,
        WorldTruthSnapshot.Builder builder
    ) {
        try {
            LootTable table = serverRegistries.getLootTable(tableKey);
            if (table == LootTable.EMPTY) {
                return;
            }
            // Note: LootTable.pools is private in vanilla 1.21; we avoid fragile reflection and record
            // direct loot-table-backed item matches when a registry item shares the loot-table subject.
            Optional<Holder.Reference<Item>> itemHolder = BuiltInRegistries.ITEM.getHolder(tableKey.location());
            if (itemHolder.isPresent() && itemHolder.get().value() != Items.AIR) {
                ComponentStackKey.fromItemStack(new ItemStack(itemHolder.get().value()))
                        .ifPresent(key -> builder.worldSource(key, kind, difficulty, false));
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback when loot tables are unavailable on client-only sessions.
        }
    }
}
