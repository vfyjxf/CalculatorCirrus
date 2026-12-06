package dev.vfyjxf.cirrus.planning.world;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventoryTier;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageApi;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageSource;
import dev.vfyjxf.cirrus.planning.bridge.StorageInventorySnapshotAdapter;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Lightweight, strongly-typed inventory and owned-facility reference snapshot for Layer 2,
 * integrating directly with Cirrus {@link StorageApi} and {@link StorageSource} providers
 * (as well as synthetic/offline stock builders for headless testing).
 */
public final class PlanningInventoryView {

    public static final PlanningInventoryView empty = new PlanningInventoryView(Map.of(), Map.of());

    private final Map<ComponentStackKey, Long> exactStock;
    private final Map<ComponentStackKey, Long> bareStock;

    private PlanningInventoryView(Map<ComponentStackKey, Long> exactStock, Map<ComponentStackKey, Long> bareStock) {
        this.exactStock = Collections.unmodifiableMap(exactStock);
        this.bareStock = Collections.unmodifiableMap(bareStock);
    }

    public static PlanningInventoryView captureFromStorageApi(@Nullable Player player) {
        InventorySnapshot snapshot = StorageInventorySnapshotAdapter.capture(player);
        return fromInventorySnapshot(snapshot);
    }

    public static PlanningInventoryView fromStorageSources(Iterable<? extends StorageSource> sources) {
        Objects.requireNonNull(sources, "sources");
        Builder builder = builder();
        for (StorageSource source : sources) {
            if (source == null) {
                continue;
            }
            try {
                if (!source.canProvide() || !source.accessibility().accessible()) {
                    continue;
                }
                for (ContentVariant variant : source.contents()) {
                    if (variant instanceof ContentStack<?, ?> cs && !cs.isEmpty() && cs.amount() > 0L) {
                        builder.add(ComponentStackKey.ofNormalized(cs), cs.amount());
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        return builder.build();
    }

    public static PlanningInventoryView fromInventorySnapshot(InventorySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Builder builder = builder();
        for (InventoryTier tier : InventoryTier.values()) {
            if (tier == InventoryTier.remote) {
                continue;
            }
            StockLedger availLedger = snapshot.availableByTier().get(tier);
            if (availLedger == null || availLedger.isEmpty()) {
                continue;
            }
            StockLedger resLedger = snapshot.reservedByTier().get(tier);
            for (Map.Entry<ComponentStackKey, Long> e : availLedger.entries().entrySet()) {
                long reserved = resLedger != null ? resLedger.amountOf(e.getKey()) : 0L;
                long net = e.getValue() - reserved;
                if (net > 0L) {
                    builder.add(e.getKey(), net);
                }
            }
        }
        return builder.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean isEmpty() {
        return exactStock.isEmpty();
    }

    public long exactAmount(ComponentStackKey key) {
        Objects.requireNonNull(key, "key");
        return exactStock.getOrDefault(key, 0L);
    }

    /**
     * Component-stripped stock query for identity-only matching and machine ownership fallback
     * (e.g. matching a bare {@code create:encased_fan} requirement against a component-bearing copy).
     */
    public long bareAmount(ComponentStackKey key) {
        Objects.requireNonNull(key, "key");
        ComponentStackKey bare = key.hasComponents() ? key.withoutComponents() : key;
        return bareStock.getOrDefault(bare, 0L);
    }

    public boolean hasExact(ComponentStackKey key, long minAmount) {
        return exactAmount(key) >= minAmount;
    }

    public boolean hasExactOrBare(ComponentStackKey key, long minAmount) {
        if (exactAmount(key) >= minAmount) {
            return true;
        }
        return !key.hasComponents() && bareAmount(key) >= minAmount;
    }

    public Set<ComponentStackKey> stockedResources() {
        return exactStock.keySet();
    }

    public Map<ComponentStackKey, Long> exactEntries() {
        return exactStock;
    }

    public static final class Builder {
        private final Map<ComponentStackKey, Long> exact = new LinkedHashMap<>();
        private final Map<ComponentStackKey, Long> bare = new LinkedHashMap<>();

        private Builder() {}

        public Builder add(ComponentStackKey key, long amount) {
            Objects.requireNonNull(key, "key");
            if (amount <= 0L) {
                return this;
            }
            exact.merge(key, amount, SafeMath::addSaturating);
            ComponentStackKey bareKey = key.hasComponents() ? key.withoutComponents() : key;
            bare.merge(bareKey, amount, SafeMath::addSaturating);
            return this;
        }

        public PlanningInventoryView build() {
            if (exact.isEmpty()) {
                return empty;
            }
            return new PlanningInventoryView(new LinkedHashMap<>(exact), new LinkedHashMap<>(bare));
        }
    }
}
