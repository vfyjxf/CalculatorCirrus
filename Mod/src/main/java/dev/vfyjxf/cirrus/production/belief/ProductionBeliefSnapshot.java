package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of player state and confirmed production beliefs consumed by the L3 solver.
 *
 * <p>Replaces fragmented policy/stock/assumption bags with one clean, deterministic value object:
 * <ul>
 *     <li>{@link #ownedStock()}: finite on-hand items/fluids available for transient consumption &amp; stock-only salvage.</li>
 *     <li>{@link #ownedFacilities()}: machines, workbenches, and reusable catalysts already built (zero fixed build charge).</li>
 *     <li>{@link #ownedFacilityCounts()}: exact multiplicity of owned machines for steady-state parallel capacity reuse.</li>
 *     <li>{@link #confirmedWorldSources()} / {@link #blockedWorldSources()}: player-confirmed or player-rejected world acquisition sources.</li>
 *     <li>{@link #enabledWormholeIds()}: wormhole systems or mod-namespace cuts explicitly enabled by the player.</li>
 *     <li>{@link #preferredSystems()} / {@link #avoidedSystems()} / {@link #pinnedRecipes()} / {@link #bannedRecipes()}: explicit recipe/system guidance.</li>
 * </ul>
 */
public final class ProductionBeliefSnapshot {

    private static final ProductionBeliefSnapshot emptyInstance = builder().build();

    private final Map<ComponentStackKey, Long> ownedStock;
    private final Map<ComponentStackKey, Integer> ownedFacilityCounts;
    private final Set<ComponentStackKey> confirmedWorldSources;
    private final Set<ComponentStackKey> blockedWorldSources;
    private final Set<ComponentStackKey> bannedResources;
    private final Set<String> enabledWormholeIds;
    private final Set<Namespace> preferredSystems;
    private final Set<Namespace> avoidedSystems;
    private final Set<CompiledRecipeKey> pinnedRecipes;
    private final Map<ComponentStackKey, CompiledRecipeKey> pinnedResourceRecipes;
    private final Set<CompiledRecipeKey> preferredRecipes;
    private final Set<CompiledRecipeKey> bannedRecipes;

    private ProductionBeliefSnapshot(Builder builder) {
        this.ownedStock = Collections.unmodifiableMap(new LinkedHashMap<>(builder.ownedStock));
        this.ownedFacilityCounts = Collections.unmodifiableMap(new LinkedHashMap<>(builder.ownedFacilityCounts));
        this.confirmedWorldSources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.confirmedWorldSources));
        this.blockedWorldSources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.blockedWorldSources));
        this.bannedResources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.bannedResources));
        this.enabledWormholeIds = Collections.unmodifiableSet(new LinkedHashSet<>(builder.enabledWormholeIds));
        this.preferredSystems = Collections.unmodifiableSet(new LinkedHashSet<>(builder.preferredSystems));
        this.avoidedSystems = Collections.unmodifiableSet(new LinkedHashSet<>(builder.avoidedSystems));
        this.pinnedRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(builder.pinnedRecipes));
        this.pinnedResourceRecipes = Collections.unmodifiableMap(new LinkedHashMap<>(builder.pinnedResourceRecipes));
        this.preferredRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(builder.preferredRecipes));
        this.bannedRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(builder.bannedRecipes));
    }

    public static ProductionBeliefSnapshot empty() {
        return emptyInstance;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<ComponentStackKey, Long> ownedStock() {
        return ownedStock;
    }

    public long ownedStockAmount(ComponentStackKey key) {
        Long amount = ownedStock.get(key);
        return amount != null ? amount : 0L;
    }

    public Set<ComponentStackKey> ownedFacilities() {
        return ownedFacilityCounts.keySet();
    }

    public Map<ComponentStackKey, Integer> ownedFacilityCounts() {
        return ownedFacilityCounts;
    }

    public int ownedFacilityCount(ComponentStackKey key) {
        Integer count = ownedFacilityCounts.get(key);
        return count != null ? count : 0;
    }

    public boolean ownsFacility(ComponentStackKey key) {
        return ownedFacilityCount(key) > 0;
    }

    public Set<ComponentStackKey> confirmedWorldSources() {
        return confirmedWorldSources;
    }

    public Set<ComponentStackKey> blockedWorldSources() {
        return blockedWorldSources;
    }

    public Set<ComponentStackKey> bannedResources() {
        return bannedResources;
    }

    public Set<String> enabledWormholeIds() {
        return enabledWormholeIds;
    }

    public Set<Namespace> preferredSystems() {
        return preferredSystems;
    }

    public Set<Namespace> avoidedSystems() {
        return avoidedSystems;
    }

    public Set<CompiledRecipeKey> pinnedRecipes() {
        return pinnedRecipes;
    }

    public Map<ComponentStackKey, CompiledRecipeKey> pinnedResourceRecipes() {
        return pinnedResourceRecipes;
    }

    public Set<CompiledRecipeKey> preferredRecipes() {
        return preferredRecipes;
    }

    public Set<CompiledRecipeKey> bannedRecipes() {
        return bannedRecipes;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ProductionBeliefSnapshot other)) {
            return false;
        }
        return ownedStock.equals(other.ownedStock)
                && ownedFacilityCounts.equals(other.ownedFacilityCounts)
                && confirmedWorldSources.equals(other.confirmedWorldSources)
                && blockedWorldSources.equals(other.blockedWorldSources)
                && bannedResources.equals(other.bannedResources)
                && enabledWormholeIds.equals(other.enabledWormholeIds)
                && preferredSystems.equals(other.preferredSystems)
                && avoidedSystems.equals(other.avoidedSystems)
                && pinnedRecipes.equals(other.pinnedRecipes)
                && pinnedResourceRecipes.equals(other.pinnedResourceRecipes)
                && preferredRecipes.equals(other.preferredRecipes)
                && bannedRecipes.equals(other.bannedRecipes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
            ownedStock,
            ownedFacilityCounts,
            confirmedWorldSources,
            blockedWorldSources,
            bannedResources,
            enabledWormholeIds,
            preferredSystems,
            avoidedSystems,
            pinnedRecipes,
            pinnedResourceRecipes,
            preferredRecipes,
            bannedRecipes
        );
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.ownedStock.putAll(ownedStock);
        b.ownedFacilityCounts.putAll(ownedFacilityCounts);
        b.confirmedWorldSources.addAll(confirmedWorldSources);
        b.blockedWorldSources.addAll(blockedWorldSources);
        b.bannedResources.addAll(bannedResources);
        b.enabledWormholeIds.addAll(enabledWormholeIds);
        b.preferredSystems.addAll(preferredSystems);
        b.avoidedSystems.addAll(avoidedSystems);
        b.pinnedRecipes.addAll(pinnedRecipes);
        b.pinnedResourceRecipes.putAll(pinnedResourceRecipes);
        b.preferredRecipes.addAll(preferredRecipes);
        b.bannedRecipes.addAll(bannedRecipes);
        return b;
    }

    public static final class Builder {

        private final Map<ComponentStackKey, Long> ownedStock = new LinkedHashMap<>();
        private final Map<ComponentStackKey, Integer> ownedFacilityCounts = new LinkedHashMap<>();
        private final Set<ComponentStackKey> confirmedWorldSources = new LinkedHashSet<>();
        private final Set<ComponentStackKey> blockedWorldSources = new LinkedHashSet<>();
        private final Set<ComponentStackKey> bannedResources = new LinkedHashSet<>();
        private final Set<String> enabledWormholeIds = new LinkedHashSet<>();
        private final Set<Namespace> preferredSystems = new LinkedHashSet<>();
        private final Set<Namespace> avoidedSystems = new LinkedHashSet<>();
        private final Set<CompiledRecipeKey> pinnedRecipes = new LinkedHashSet<>();
        private final Map<ComponentStackKey, CompiledRecipeKey> pinnedResourceRecipes = new LinkedHashMap<>();
        private final Set<CompiledRecipeKey> preferredRecipes = new LinkedHashSet<>();
        private final Set<CompiledRecipeKey> bannedRecipes = new LinkedHashSet<>();

        private Builder() {}

        public Builder putOwnedStock(ComponentStackKey key, long amount) {
            Objects.requireNonNull(key, "key");
            if (amount > 0L) {
                ownedStock.put(key, amount);
            } else {
                ownedStock.remove(key);
            }
            return this;
        }

        public Builder addOwnedStock(ComponentStackKey key, long delta) {
            Objects.requireNonNull(key, "key");
            if (delta > 0L) {
                ownedStock.merge(key, delta, (a, b) -> Math.addExact(a, b));
            }
            return this;
        }

        public Builder addOwnedFacility(ComponentStackKey key) {
            return putOwnedFacilityCount(key, Math.max(1, ownedFacilityCounts.getOrDefault(key, 0)));
        }

        public Builder putOwnedFacilityCount(ComponentStackKey key, int count) {
            Objects.requireNonNull(key, "key");
            if (count > 0) {
                ownedFacilityCounts.put(key, count);
            } else {
                ownedFacilityCounts.remove(key);
            }
            return this;
        }

        public Builder confirmWorldSource(ComponentStackKey key) {
            Objects.requireNonNull(key, "key");
            blockedWorldSources.remove(key);
            bannedResources.remove(key);
            confirmedWorldSources.add(key);
            return this;
        }

        public Builder blockWorldSource(ComponentStackKey key) {
            Objects.requireNonNull(key, "key");
            confirmedWorldSources.remove(key);
            blockedWorldSources.add(key);
            return this;
        }

        public Builder banResource(ComponentStackKey key) {
            Objects.requireNonNull(key, "key");
            confirmedWorldSources.remove(key);
            ownedFacilityCounts.remove(key);
            bannedResources.add(key);
            return this;
        }

        public Builder enableWormhole(String wormholeId) {
            Objects.requireNonNull(wormholeId, "wormholeId");
            enabledWormholeIds.add(wormholeId);
            return this;
        }

        public Builder preferSystem(Namespace systemId) {
            Objects.requireNonNull(systemId, "systemId");
            avoidedSystems.remove(systemId);
            preferredSystems.add(systemId);
            return this;
        }

        public Builder avoidSystem(Namespace systemId) {
            Objects.requireNonNull(systemId, "systemId");
            preferredSystems.remove(systemId);
            avoidedSystems.add(systemId);
            return this;
        }

        public Builder pinRecipe(CompiledRecipeKey key) {
            Objects.requireNonNull(key, "key");
            bannedRecipes.remove(key);
            pinnedRecipes.add(key);
            return this;
        }

        public Builder pinResourceRecipe(ComponentStackKey resource, CompiledRecipeKey key) {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(key, "key");
            bannedRecipes.remove(key);
            pinnedRecipes.add(key);
            pinnedResourceRecipes.put(resource, key);
            return this;
        }

        public Builder preferRecipe(CompiledRecipeKey key) {
            Objects.requireNonNull(key, "key");
            bannedRecipes.remove(key);
            preferredRecipes.add(key);
            return this;
        }

        public Builder banRecipe(CompiledRecipeKey key) {
            Objects.requireNonNull(key, "key");
            pinnedRecipes.remove(key);
            preferredRecipes.remove(key);
            pinnedResourceRecipes.values().removeIf(key::equals);
            bannedRecipes.add(key);
            return this;
        }

        public ProductionBeliefSnapshot build() {
            return new ProductionBeliefSnapshot(this);
        }
    }
}
