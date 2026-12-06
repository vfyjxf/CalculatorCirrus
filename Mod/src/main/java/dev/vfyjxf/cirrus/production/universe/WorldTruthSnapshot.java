package dev.vfyjxf.cirrus.production.universe;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of objective world-truth facts extracted from runtime registries
 * (LootTables, EntityType attributes, WorldGen, explicit container-fluid links) or provided
 * for offline testing. Contains zero hardcoded mod or item assumptions.
 */
public record WorldTruthSnapshot(
    Map<ComponentStackKey, WorldSourceFact> worldSources,
    Set<ComponentStackKey> inWorldFacilities,
    Map<ComponentStackKey, ComponentStackKey> containerFluidLinks
) {

    public static final WorldTruthSnapshot empty = new WorldTruthSnapshot(Map.of(), Set.of(), Map.of());

    public enum WorldSourceKind {
        blockDrop,
        naturalFluid,
        mobDrop,
        chestLoot,
        archaeologyOrGameplay
    }

    public record WorldSourceFact(
        ComponentStackKey resource,
        WorldSourceKind kind,
        double objectiveDifficulty,
        boolean reusableCatalyst
    ) {
        public WorldSourceFact {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(kind, "kind");
            if (!Double.isFinite(objectiveDifficulty) || objectiveDifficulty < 0.0) {
                throw new IllegalArgumentException("objectiveDifficulty must be finite >= 0: " + objectiveDifficulty);
            }
        }
    }

    public WorldTruthSnapshot {
        Objects.requireNonNull(worldSources, "worldSources");
        Objects.requireNonNull(inWorldFacilities, "inWorldFacilities");
        Objects.requireNonNull(containerFluidLinks, "containerFluidLinks");
        worldSources = Collections.unmodifiableMap(new LinkedHashMap<>(worldSources));
        inWorldFacilities = Collections.unmodifiableSet(new LinkedHashSet<>(inWorldFacilities));
        containerFluidLinks = Collections.unmodifiableMap(new LinkedHashMap<>(containerFluidLinks));
    }

    public boolean isEmpty() {
        return worldSources.isEmpty() && inWorldFacilities.isEmpty() && containerFluidLinks.isEmpty();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<ComponentStackKey, WorldSourceFact> worldSources = new LinkedHashMap<>();
        private final Set<ComponentStackKey> inWorldFacilities = new LinkedHashSet<>();
        private final Map<ComponentStackKey, ComponentStackKey> containerFluidLinks = new LinkedHashMap<>();

        private Builder() {}

        public Builder worldSource(
            ComponentStackKey resource,
            WorldSourceKind kind,
            double objectiveDifficulty,
            boolean reusableCatalyst
        ) {
            Objects.requireNonNull(resource, "resource");
            WorldSourceFact candidate = new WorldSourceFact(resource, kind, objectiveDifficulty, reusableCatalyst);
            worldSources.merge(
                resource,
                candidate,
                (existing, incoming) -> incoming.objectiveDifficulty() < existing.objectiveDifficulty()
                        ? incoming
                        : existing
            );
            return this;
        }

        public Builder inWorldFacility(ComponentStackKey facility) {
            inWorldFacilities.add(Objects.requireNonNull(facility, "facility"));
            return this;
        }

        public Builder containerFluidLink(ComponentStackKey containerItem, ComponentStackKey fluidKey) {
            containerFluidLinks.put(
                Objects.requireNonNull(containerItem, "containerItem"),
                Objects.requireNonNull(fluidKey, "fluidKey")
            );
            return this;
        }

        public WorldTruthSnapshot build() {
            return new WorldTruthSnapshot(worldSources, inWorldFacilities, containerFluidLinks);
        }
    }
}
