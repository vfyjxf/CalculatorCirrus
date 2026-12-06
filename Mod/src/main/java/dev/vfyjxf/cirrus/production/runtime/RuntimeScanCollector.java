package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageApi;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageSource;
import dev.vfyjxf.cirrus.production.belief.ScanObservation;
import dev.vfyjxf.cirrus.production.belief.ScanSourceKind;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Live NeoForge scanner producing raw {@link ScanObservation}s from player inventory,
 * connected storage networks ({@link StorageApi}), and nearby placed blocks for the
 * "Scan + Ask &amp; One-Click Add" confirmation flow.
 */
public final class RuntimeScanCollector {

    public static final int defaultNearbyRadius = 12;
    public static final int maxNearbyRadius = 24;

    public List<ScanObservation> collectAll(@Nullable Player player, int nearbyRadiusBlocks) {
        List<ScanObservation> out = new ArrayList<>(64);
        out.addAll(collectPlayerInventory(player));
        out.addAll(collectStorageNetworks(player));
        out.addAll(collectNearbyBlocks(player, nearbyRadiusBlocks));
        return out;
    }

    public List<ScanObservation> collectPlayerInventory(@Nullable Player player) {
        if (player == null) {
            return List.of();
        }
        Inventory inv = player.getInventory();
        if (inv == null) {
            return List.of();
        }
        Map<ComponentStackKey, Long> counts = new LinkedHashMap<>();
        accumulateStacks(inv.items, counts);
        accumulateStacks(inv.offhand, counts);
        return toObservations(counts, ScanSourceKind.playerInventory, "Player Inventory");
    }

    public List<ScanObservation> collectStorageNetworks(@Nullable Player player) {
        Iterable<? extends StorageSource> providers;
        try {
            providers = StorageApi.instance().providers();
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
        List<ScanObservation> out = new ArrayList<>();
        for (StorageSource source : providers) {
            if (source == null || (player != null && Objects.equals(source.identifier(), player))) {
                continue;
            }
            try {
                if (!source.canProvide() || !source.accessibility().accessible()) {
                    continue;
                }
                String label = source.type() != null && source.type().id() != null
                        ? source.type().id().toString()
                        : "Storage Network";
                Map<ComponentStackKey, Long> counts = new LinkedHashMap<>();
                for (ContentVariant variant : source.contents()) {
                    if (!(variant instanceof ContentStack<?, ?> contentStack)) {
                        continue;
                    }
                    if (contentStack.isEmpty() || contentStack.amount() <= 0L) {
                        continue;
                    }
                    ComponentStackKey key = ComponentStackKey.ofNormalized(contentStack);
                    counts.merge(key, contentStack.amount(), RuntimeScanCollector::addSaturating);
                }
                out.addAll(toObservations(counts, ScanSourceKind.storageNetwork, label));
            } catch (RuntimeException | LinkageError ignored) {
                // Skip faulty external storage providers safely.
            }
        }
        return out;
    }

    public List<ScanObservation> collectNearbyBlocks(@Nullable Player player, int radiusBlocks) {
        if (player == null) {
            return List.of();
        }
        Level level = player.level();
        if (level == null) {
            return List.of();
        }
        int r = Math.max(1, Math.min(maxNearbyRadius, radiusBlocks));
        BlockPos origin = player.blockPosition();
        Map<ComponentStackKey, Long> blockCounts = new LinkedHashMap<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        int minY = Math.max(level.getMinBuildHeight(), origin.getY() - r);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, origin.getY() + r);

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int y = minY; y <= maxY; y++) {
                    cursor.set(origin.getX() + dx, y, origin.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir()) {
                        continue;
                    }
                    Block block = state.getBlock();
                    Item item = block.asItem();
                    if (item == Items.AIR) {
                        continue;
                    }
                    ComponentStackKey.fromItemStack(new ItemStack(item))
                            .ifPresent(key -> blockCounts.merge(key, 1L, RuntimeScanCollector::addSaturating));
                }
            }
        }
        return toObservations(blockCounts, ScanSourceKind.nearbyBlocks, "Nearby World (" + r + "m)");
    }

    private static void accumulateStacks(List<ItemStack> stacks, Map<ComponentStackKey, Long> counts) {
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty() || stack.getCount() <= 0) {
                continue;
            }
            ComponentStackKey.fromItemStack(stack)
                    .ifPresent(key -> counts.merge(key, (long) stack.getCount(), RuntimeScanCollector::addSaturating));
        }
    }

    private static List<ScanObservation> toObservations(
        Map<ComponentStackKey, Long> counts,
        ScanSourceKind sourceKind,
        String label
    ) {
        if (counts.isEmpty()) {
            return List.of();
        }
        List<ScanObservation> list = new ArrayList<>(counts.size());
        for (Map.Entry<ComponentStackKey, Long> e : counts.entrySet()) {
            list.add(new ScanObservation(e.getKey(), e.getValue(), sourceKind, label));
        }
        return list;
    }

    private static long addSaturating(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0L) {
            return Long.MAX_VALUE;
        }
        return r;
    }
}
