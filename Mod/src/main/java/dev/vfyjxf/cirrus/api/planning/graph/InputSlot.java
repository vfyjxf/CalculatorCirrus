package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import net.minecraft.tags.TagKey;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record InputSlot(
    int slotIndex,
    long amountPerBatch,
    Optional<TagKey<?>> tagKey,
    List<StackKey> candidates,
    SlotMatchMode matchMode,
    Optional<SlotResourcePredicate> predicate
) {

    public InputSlot(
        int slotIndex,
        long amountPerBatch,
        Optional<TagKey<?>> tagKey,
        List<StackKey> candidates,
        SlotMatchMode matchMode
    ) {
        this(slotIndex, amountPerBatch, tagKey, candidates, matchMode, Optional.empty());
    }

    public InputSlot {
        if (slotIndex < 0) {
            throw new IllegalArgumentException("slotIndex must be >= 0, got " + slotIndex);
        }
        if (amountPerBatch <= 0L) {
            throw new IllegalArgumentException("amountPerBatch must be > 0, got " + amountPerBatch);
        }
        Objects.requireNonNull(tagKey, "tagKey");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(matchMode, "matchMode");
        Objects.requireNonNull(predicate, "predicate");
        candidates = List.copyOf(candidates);
        if (candidates.isEmpty() && predicate.isEmpty()) {
            throw new IllegalArgumentException("InputSlot must have at least one candidate or a resource predicate");
        }
    }

    public boolean matchesResource(StackKey resource) {
        if (candidates.contains(resource)) {
            return true;
        }
        if (matchMode == SlotMatchMode.identity
                && resource.hasExtraComponents()
                && candidates.contains(resource.toIdentity())) {
            return true;
        }
        return predicate.isPresent() && predicate.get().matches(resource);
    }
}
