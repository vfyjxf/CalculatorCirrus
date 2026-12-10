package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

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

    /**
     * Mod-ecosystem posture driving fixed-charge network-flow gating and foreign-tech switching.
     */
    public enum EcosystemStance {
        /** Player already has infrastructure in this mod ecosystem (discounted build charges). */
        established,
        /** Neutral default posture. */
        open,
        /** Strongly discouraged unless no clean alternative exists. */
        avoid,
        /** Hard-pruned ecosystem: no unowned facilities or non-essential routes from this mod. */
        banned
    }

    /**
     * Factorized world-access gate keyed by dimension (or {@code "*"}) and optional source kind.
     */
    public record WorldDomainKey(
        String dimension,
        @Nullable WorldSourceKind sourceKind
    ) {
        public static final String anyDimension = "*";

        public WorldDomainKey {
            Objects.requireNonNull(dimension, "dimension");
            if (dimension.isBlank()) {
                throw new IllegalArgumentException("dimension must not be blank");
            }
        }

        public String encodedId() {
            return sourceKind == null ? dimension : dimension + "|" + sourceKind.name();
        }

        public static WorldDomainKey parseEncoded(String encoded) {
            Objects.requireNonNull(encoded, "encoded");
            int sep = encoded.indexOf('|');
            if (sep < 0) {
                return new WorldDomainKey(encoded, null);
            }
            String dim = encoded.substring(0, sep);
            String kindStr = encoded.substring(sep + 1);
            WorldSourceKind kind = kindStr.isEmpty() ? null : WorldSourceKind.valueOf(kindStr);
            return new WorldDomainKey(dim, kind);
        }

        public boolean matches(String targetDim, @Nullable WorldSourceKind targetKind) {
            boolean dimOk = anyDimension.equals(dimension) || dimension.equals(targetDim);
            boolean kindOk = sourceKind == null || sourceKind == targetKind;
            return dimOk && kindOk;
        }
    }

    private static final ProductionBeliefSnapshot emptyInstance = builder().build();

    private final Map<StackKey, Long> ownedStock;
    private final Map<StackKey, Integer> ownedFacilityCounts;
    private final Set<StackKey> baseSupplyResources;
    private final Set<StackKey> confirmedWorldSources;
    private final Set<StackKey> blockedWorldSources;
    private final Set<StackKey> bannedResources;
    private final Set<String> enabledWormholeIds;
    private final Set<Namespace> preferredSystems;
    private final Set<Namespace> avoidedSystems;
    private final Map<String, EcosystemStance> ecosystemStances;
    private final Map<WorldDomainKey, Boolean> worldDomainAccess;
    private final Set<StackKey> preferredResources;
    private final Set<CompiledRecipeKey> pinnedRecipes;
    private final Map<StackKey, CompiledRecipeKey> pinnedResourceRecipes;
    private final Set<CompiledRecipeKey> preferredRecipes;
    private final Set<CompiledRecipeKey> bannedRecipes;

    private ProductionBeliefSnapshot(Builder builder) {
        this.ownedStock = Collections.unmodifiableMap(new LinkedHashMap<>(builder.ownedStock));
        this.ownedFacilityCounts = Collections.unmodifiableMap(new LinkedHashMap<>(builder.ownedFacilityCounts));
        this.baseSupplyResources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.baseSupplyResources));
        this.confirmedWorldSources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.confirmedWorldSources));
        this.blockedWorldSources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.blockedWorldSources));
        this.bannedResources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.bannedResources));
        this.enabledWormholeIds = Collections.unmodifiableSet(new LinkedHashSet<>(builder.enabledWormholeIds));
        this.preferredSystems = Collections.unmodifiableSet(new LinkedHashSet<>(builder.preferredSystems));
        this.avoidedSystems = Collections.unmodifiableSet(new LinkedHashSet<>(builder.avoidedSystems));
        this.ecosystemStances = Collections.unmodifiableMap(new LinkedHashMap<>(builder.ecosystemStances));
        this.worldDomainAccess = Collections.unmodifiableMap(new LinkedHashMap<>(builder.worldDomainAccess));
        this.preferredResources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.preferredResources));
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

    public Map<StackKey, Long> ownedStock() {
        return ownedStock;
    }

    public long ownedStockAmount(StackKey key) {
        Long amount = ownedStock.get(key);
        return amount != null ? amount : 0L;
    }

    public Set<StackKey> ownedFacilities() {
        return ownedFacilityCounts.keySet();
    }

    public Map<StackKey, Integer> ownedFacilityCounts() {
        return ownedFacilityCounts;
    }

    public int ownedFacilityCount(StackKey key) {
        Integer count = ownedFacilityCounts.get(key);
        return count != null ? count : 0;
    }

    public boolean ownsFacility(StackKey key) {
        return ownedFacilityCount(key) > 0;
    }

    /**
     * Unbounded low-friction base supply boundary (automated/abundant items where planning should stop).
     */
    public Set<StackKey> baseSupplyResources() {
        return baseSupplyResources;
    }

    public boolean isBaseSupply(StackKey key) {
        return baseSupplyResources.contains(key);
    }

    public Map<String, EcosystemStance> ecosystemStances() {
        return ecosystemStances;
    }

    public EcosystemStance ecosystemStance(String modNamespace) {
        return ecosystemStances.getOrDefault(modNamespace, EcosystemStance.open);
    }

    public Map<WorldDomainKey, Boolean> worldDomainAccess() {
        return worldDomainAccess;
    }

    /**
     * Resolves player world-domain access for a specific {@code (dimension, sourceKind)} pair,
     * preferring exact matches over wildcard matches; returns {@code null} when unspecified.
     */
    public @Nullable Boolean resolveWorldDomainAccess(String dimension, @Nullable WorldSourceKind sourceKind) {
        if (worldDomainAccess.isEmpty()) {
            return null;
        }
        if (sourceKind != null) {
            Boolean exact = worldDomainAccess.get(new WorldDomainKey(dimension, sourceKind));
            if (exact != null) {
                return exact;
            }
        }
        Boolean dimOnly = worldDomainAccess.get(new WorldDomainKey(dimension, null));
        if (dimOnly != null) {
            return dimOnly;
        }
        if (sourceKind != null) {
            Boolean kindWild = worldDomainAccess.get(new WorldDomainKey(WorldDomainKey.anyDimension, sourceKind));
            if (kindWild != null) {
                return kindWild;
            }
        }
        return worldDomainAccess.get(new WorldDomainKey(WorldDomainKey.anyDimension, null));
    }

    /**
     * Preferred material-family anchors used to deterministically break ties across QuotientGraph pools.
     */
    public Set<StackKey> preferredResources() {
        return preferredResources;
    }

    public Set<StackKey> confirmedWorldSources() {
        return confirmedWorldSources;
    }

    public Set<StackKey> blockedWorldSources() {
        return blockedWorldSources;
    }

    public Set<StackKey> bannedResources() {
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

    public Map<StackKey, CompiledRecipeKey> pinnedResourceRecipes() {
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
                && baseSupplyResources.equals(other.baseSupplyResources)
                && confirmedWorldSources.equals(other.confirmedWorldSources)
                && blockedWorldSources.equals(other.blockedWorldSources)
                && bannedResources.equals(other.bannedResources)
                && enabledWormholeIds.equals(other.enabledWormholeIds)
                && preferredSystems.equals(other.preferredSystems)
                && avoidedSystems.equals(other.avoidedSystems)
                && ecosystemStances.equals(other.ecosystemStances)
                && worldDomainAccess.equals(other.worldDomainAccess)
                && preferredResources.equals(other.preferredResources)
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
            baseSupplyResources,
            confirmedWorldSources,
            blockedWorldSources,
            bannedResources,
            enabledWormholeIds,
            preferredSystems,
            avoidedSystems,
            ecosystemStances,
            worldDomainAccess,
            preferredResources,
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
        b.baseSupplyResources.addAll(baseSupplyResources);
        b.confirmedWorldSources.addAll(confirmedWorldSources);
        b.blockedWorldSources.addAll(blockedWorldSources);
        b.bannedResources.addAll(bannedResources);
        b.enabledWormholeIds.addAll(enabledWormholeIds);
        b.preferredSystems.addAll(preferredSystems);
        b.avoidedSystems.addAll(avoidedSystems);
        b.ecosystemStances.putAll(ecosystemStances);
        b.worldDomainAccess.putAll(worldDomainAccess);
        b.preferredResources.addAll(preferredResources);
        b.pinnedRecipes.addAll(pinnedRecipes);
        b.pinnedResourceRecipes.putAll(pinnedResourceRecipes);
        b.preferredRecipes.addAll(preferredRecipes);
        b.bannedRecipes.addAll(bannedRecipes);
        return b;
    }

    public static final class Builder {

        private final Map<StackKey, Long> ownedStock = new LinkedHashMap<>();
        private final Map<StackKey, Integer> ownedFacilityCounts = new LinkedHashMap<>();
        private final Set<StackKey> baseSupplyResources = new LinkedHashSet<>();
        private final Set<StackKey> confirmedWorldSources = new LinkedHashSet<>();
        private final Set<StackKey> blockedWorldSources = new LinkedHashSet<>();
        private final Set<StackKey> bannedResources = new LinkedHashSet<>();
        private final Set<String> enabledWormholeIds = new LinkedHashSet<>();
        private final Set<Namespace> preferredSystems = new LinkedHashSet<>();
        private final Set<Namespace> avoidedSystems = new LinkedHashSet<>();
        private final Map<String, EcosystemStance> ecosystemStances = new LinkedHashMap<>();
        private final Map<WorldDomainKey, Boolean> worldDomainAccess = new LinkedHashMap<>();
        private final Set<StackKey> preferredResources = new LinkedHashSet<>();
        private final Set<CompiledRecipeKey> pinnedRecipes = new LinkedHashSet<>();
        private final Map<StackKey, CompiledRecipeKey> pinnedResourceRecipes = new LinkedHashMap<>();
        private final Set<CompiledRecipeKey> preferredRecipes = new LinkedHashSet<>();
        private final Set<CompiledRecipeKey> bannedRecipes = new LinkedHashSet<>();

        private Builder() {}

        public Builder putOwnedStock(StackKey key, long amount) {
            Objects.requireNonNull(key, "key");
            if (amount > 0L) {
                ownedStock.put(key, amount);
            } else {
                ownedStock.remove(key);
            }
            return this;
        }

        public Builder addOwnedStock(StackKey key, long delta) {
            Objects.requireNonNull(key, "key");
            if (delta > 0L) {
                ownedStock.merge(key, delta, (a, b) -> Math.addExact(a, b));
            }
            return this;
        }

        public Builder addOwnedFacility(StackKey key) {
            return putOwnedFacilityCount(key, Math.max(1, ownedFacilityCounts.getOrDefault(key, 0)));
        }

        public Builder putOwnedFacilityCount(StackKey key, int count) {
            Objects.requireNonNull(key, "key");
            if (count > 0) {
                ownedFacilityCounts.put(key, count);
            } else {
                ownedFacilityCounts.remove(key);
            }
            return this;
        }

        public Builder confirmWorldSource(StackKey key) {
            Objects.requireNonNull(key, "key");
            blockedWorldSources.remove(key);
            bannedResources.remove(key);
            confirmedWorldSources.add(key);
            return this;
        }

        public Builder blockWorldSource(StackKey key) {
            Objects.requireNonNull(key, "key");
            confirmedWorldSources.remove(key);
            blockedWorldSources.add(key);
            return this;
        }

        public Builder banResource(StackKey key) {
            Objects.requireNonNull(key, "key");
            confirmedWorldSources.remove(key);
            baseSupplyResources.remove(key);
            ownedFacilityCounts.remove(key);
            preferredResources.remove(key);
            bannedResources.add(key);
            return this;
        }

        public Builder addBaseSupply(StackKey key) {
            Objects.requireNonNull(key, "key");
            blockedWorldSources.remove(key);
            bannedResources.remove(key);
            baseSupplyResources.add(key);
            return this;
        }

        public Builder removeBaseSupply(StackKey key) {
            Objects.requireNonNull(key, "key");
            baseSupplyResources.remove(key);
            return this;
        }

        public Builder setEcosystemStance(String modNamespace, EcosystemStance stance) {
            Objects.requireNonNull(modNamespace, "modNamespace");
            Objects.requireNonNull(stance, "stance");
            if (stance == EcosystemStance.open) {
                ecosystemStances.remove(modNamespace);
            } else {
                ecosystemStances.put(modNamespace, stance);
            }
            return this;
        }

        public Builder setWorldDomainAccess(WorldDomainKey domainKey, boolean allowed) {
            Objects.requireNonNull(domainKey, "domainKey");
            worldDomainAccess.put(domainKey, allowed);
            return this;
        }

        public Builder clearWorldDomainAccess(WorldDomainKey domainKey) {
            Objects.requireNonNull(domainKey, "domainKey");
            worldDomainAccess.remove(domainKey);
            return this;
        }

        public Builder preferResource(StackKey key) {
            Objects.requireNonNull(key, "key");
            bannedResources.remove(key);
            preferredResources.add(key);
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

        public Builder pinResourceRecipe(StackKey resource, CompiledRecipeKey key) {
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
