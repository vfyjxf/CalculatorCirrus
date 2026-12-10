package dev.vfyjxf.cirrus.api.planning.plan;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import net.minecraft.tags.TagKey;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Verified equivalence set attached to a generalized terminal {@link AcquireStep} or lifted
 * {@link CraftStep}.
 *
 * <p>{@link #acceptedMembers()} is always the exact proven truth (guaranteed to contain the step's
 * concrete witness resource). {@link #displayTag()} is strictly a post-hoc human-readable naming
 * summary accompanied by honest {@link #tagMatchedCount()}/{@link #tagTotalCount()} coverage.
 */
public record ResourceEquivalence(
    List<StackKey> acceptedMembers,
    Optional<TagKey<?>> displayTag,
    int tagMatchedCount,
    int tagTotalCount,
    boolean uniformPerBatch
) {

    public ResourceEquivalence {
        Objects.requireNonNull(acceptedMembers, "acceptedMembers");
        Objects.requireNonNull(displayTag, "displayTag");
        acceptedMembers = List.copyOf(acceptedMembers);
        if (acceptedMembers.isEmpty()) {
            throw new IllegalArgumentException("acceptedMembers must not be empty");
        }
        if (tagMatchedCount < 0 || tagTotalCount < 0) {
            throw new IllegalArgumentException("tag coverage counts must be >= 0");
        }
    }

    public boolean isGeneralized() {
        return acceptedMembers.size() >= 2;
    }

    public boolean isExactTagCover() {
        return displayTag.isPresent() && tagTotalCount > 0 && tagMatchedCount == tagTotalCount;
    }

    public boolean contains(StackKey key) {
        return acceptedMembers.contains(key);
    }

    /**
     * Compact label suffix/title for UI presentation (e.g. {@code "#minecraft:logs"} or
     * {@code "#minecraft:logs (67/71)"}).
     */
    public String formatDisplayLabel() {
        if (displayTag.isPresent()) {
            String tagStr = "#" + displayTag.get().location();
            if (isExactTagCover()) {
                return tagStr;
            }
            return tagStr + " (" + tagMatchedCount + "/" + tagTotalCount + ")";
        }
        return acceptedMembers.getFirst().displayId() + " (+" + (acceptedMembers.size() - 1) + ")";
    }
}
