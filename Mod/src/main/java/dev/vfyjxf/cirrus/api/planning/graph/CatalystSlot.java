package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record CatalystSlot(
    int slotIndex,
    List<ComponentStackKey> candidates,
    int durabilityCostPerBatch,
    int maxDurability,
    Optional<SlotResourcePredicate> predicate
) {

    public CatalystSlot(
        int slotIndex,
        List<ComponentStackKey> candidates,
        int durabilityCostPerBatch,
        int maxDurability
    ) {
        this(slotIndex, candidates, durabilityCostPerBatch, maxDurability, Optional.empty());
    }

    public CatalystSlot {
        if (slotIndex < 0) {
            throw new IllegalArgumentException("slotIndex must be >= 0, got " + slotIndex);
        }
        if (durabilityCostPerBatch < 0) {
            throw new IllegalArgumentException("durabilityCostPerBatch must be >= 0, got " + durabilityCostPerBatch);
        }
        if (maxDurability < 0) {
            throw new IllegalArgumentException("maxDurability must be >= 0, got " + maxDurability);
        }
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(predicate, "predicate");
        candidates = List.copyOf(candidates);
        if (candidates.isEmpty() && predicate.isEmpty()) {
            throw new IllegalArgumentException("CatalystSlot must have at least one candidate or a resource predicate");
        }
    }

    public boolean matchesResource(ComponentStackKey resource) {
        if (candidates.contains(resource)) {
            return true;
        }
        return predicate.isPresent() && predicate.get().matches(resource);
    }
}
