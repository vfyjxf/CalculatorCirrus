package dev.vfyjxf.cirrus.api.planning.context;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of mod- and domain-supplied world acquisition knowledge:
 * <ul>
 *     <li>{@link #worldResources()}: strongly-typed resources obtainable directly in-world
 *         (natural ores/fluids, meteorite/chest loot catalysts, mob drops) with calibrated
 *         provenance and default unit cost.</li>
 *     <li>{@link #inWorldFacilities()}: facilities/altars/multiblocks built or transformed
 *         in-world when they lack a standard crafting recipe.</li>
 *     <li>{@link #hiddenTimeSystems()}: recipe systems whose hidden real-time / breeding
 *         effort is absent from JEI and should be highlighted for human decision.</li>
 *     <li>{@link #containerFluidEquivalents()}: explicit container-item to bulk-fluid links
 *         (e.g. water bucket -&gt; water fluid) complementing purified fluid-unpack detection.</li>
 * </ul>
 */
public record WorldKnowledgeSnapshot(
    Map<ComponentStackKey, WorldResourceHint> worldResources,
    Set<ComponentStackKey> inWorldFacilities,
    Set<Namespace> hiddenTimeSystems,
    Map<ComponentStackKey, ComponentStackKey> containerFluidEquivalents
) {

    public static final WorldKnowledgeSnapshot empty = new WorldKnowledgeSnapshot(
        Map.of(),
        Set.of(),
        Set.of(),
        Map.of()
    );

    public record WorldResourceHint(
        ComponentStackKey resource,
        WorldSourceProvenance provenance,
        double suggestedUnitCost,
        boolean reusableCatalyst
    ) {
        public WorldResourceHint {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(provenance, "provenance");
            if (!Double.isFinite(suggestedUnitCost) || suggestedUnitCost < 0.0) {
                throw new IllegalArgumentException("suggestedUnitCost must be finite >= 0: " + suggestedUnitCost);
            }
        }
    }

    public WorldKnowledgeSnapshot {
        Objects.requireNonNull(worldResources, "worldResources");
        Objects.requireNonNull(inWorldFacilities, "inWorldFacilities");
        Objects.requireNonNull(hiddenTimeSystems, "hiddenTimeSystems");
        Objects.requireNonNull(containerFluidEquivalents, "containerFluidEquivalents");
        worldResources = Collections.unmodifiableMap(new LinkedHashMap<>(worldResources));
        inWorldFacilities = Collections.unmodifiableSet(new LinkedHashSet<>(inWorldFacilities));
        hiddenTimeSystems = Collections.unmodifiableSet(new LinkedHashSet<>(hiddenTimeSystems));
        containerFluidEquivalents = Collections.unmodifiableMap(new LinkedHashMap<>(containerFluidEquivalents));
    }

    public boolean isEmpty() {
        return worldResources.isEmpty()
                && inWorldFacilities.isEmpty()
                && hiddenTimeSystems.isEmpty()
                && containerFluidEquivalents.isEmpty();
    }

    public static WorldKnowledgeSnapshot merge(List<WorldKnowledgeSnapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        if (snapshots.isEmpty()) {
            return empty;
        }
        if (snapshots.size() == 1) {
            return snapshots.get(0);
        }
        Builder builder = builder();
        for (WorldKnowledgeSnapshot snap : snapshots) {
            if (snap == null || snap.isEmpty()) {
                continue;
            }
            builder.addAll(snap);
        }
        return builder.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<ComponentStackKey, WorldResourceHint> worldResources = new LinkedHashMap<>();
        private final Set<ComponentStackKey> inWorldFacilities = new LinkedHashSet<>();
        private final Set<Namespace> hiddenTimeSystems = new LinkedHashSet<>();
        private final Map<ComponentStackKey, ComponentStackKey> containerFluidEquivalents = new LinkedHashMap<>();

        private Builder() {}

        public Builder addAll(WorldKnowledgeSnapshot snapshot) {
            Objects.requireNonNull(snapshot, "snapshot");
            worldResources.putAll(snapshot.worldResources);
            inWorldFacilities.addAll(snapshot.inWorldFacilities);
            hiddenTimeSystems.addAll(snapshot.hiddenTimeSystems);
            containerFluidEquivalents.putAll(snapshot.containerFluidEquivalents);
            return this;
        }

        public Builder resource(
            ComponentStackKey key,
            WorldSourceProvenance provenance,
            double suggestedUnitCost,
            boolean reusableCatalyst
        ) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(provenance, "provenance");
            worldResources.put(key, new WorldResourceHint(key, provenance, suggestedUnitCost, reusableCatalyst));
            return this;
        }

        public Builder naturalResource(ComponentStackKey key) {
            return resource(key, WorldSourceProvenance.naturalResource, WorldSourceProvenance.naturalResource.defaultUnitCost(), false);
        }

        public Builder naturalFluid(ComponentStackKey fluidKey) {
            return resource(
                fluidKey,
                WorldSourceProvenance.naturalResource,
                0.001,
                false
            );
        }

        public Builder worldLoot(ComponentStackKey key, boolean reusableCatalyst) {
            return resource(
                key,
                WorldSourceProvenance.worldLoot,
                WorldSourceProvenance.worldLoot.defaultUnitCost(),
                reusableCatalyst
            );
        }

        public Builder mobDrop(ComponentStackKey key) {
            return resource(key, WorldSourceProvenance.mobDrop, WorldSourceProvenance.mobDrop.defaultUnitCost(), false);
        }

        public Builder hiddenTimeResource(ComponentStackKey key) {
            return resource(
                key,
                WorldSourceProvenance.hiddenTimeSetup,
                WorldSourceProvenance.hiddenTimeSetup.defaultUnitCost(),
                false
            );
        }

        public Builder inWorldFacility(ComponentStackKey key) {
            inWorldFacilities.add(Objects.requireNonNull(key, "key"));
            return this;
        }

        public Builder hiddenTimeSystem(Namespace systemId) {
            hiddenTimeSystems.add(Objects.requireNonNull(systemId, "systemId"));
            return this;
        }

        public Builder containerFluidEquivalent(ComponentStackKey containerItem, ComponentStackKey fluidKey) {
            containerFluidEquivalents.put(
                Objects.requireNonNull(containerItem, "containerItem"),
                Objects.requireNonNull(fluidKey, "fluidKey")
            );
            return this;
        }

        public WorldKnowledgeSnapshot build() {
            return new WorldKnowledgeSnapshot(
                worldResources,
                inWorldFacilities,
                hiddenTimeSystems,
                containerFluidEquivalents
            );
        }
    }
}
