package dev.vfyjxf.cirrus.api.recipe.render;

import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

/**
 * Immutable display slot within a {@link RecipeDisplayLayout}, supporting spatial 2D coordinates,
 * tag metadata, and JEI-style synchronized candidate cycling so identical tags cycle in lockstep.
 */
public record RecipeDisplaySlot(
    int gridIndex,
    int col,
    int row,
    SlotRole role,
    @Nullable RecipeContent content,
    @Nullable ResourceLocation tagId,
    int candidateCount,
    long amount
) {

    public static final long cycleIntervalMs = 1000L;

    public enum SlotRole {
        input,
        output,
        catalyst
    }

    public RecipeDisplaySlot {
        candidateCount = Math.max(0, candidateCount);
        amount = Math.max(0L, amount);
    }

    public static RecipeDisplaySlot empty(int gridIndex, int col, int row, SlotRole role) {
        return new RecipeDisplaySlot(gridIndex, col, row, role, null, null, 0, 0L);
    }

    /**
     * Computes a globally synchronized candidate index from {@code nowMs} so all slots sharing a tag
     * or identical candidate list display the same variant simultaneously (matching JEI's CycleTimer).
     */
    public static int synchronizedVisualIndex(int visualCount, long nowMs) {
        if (visualCount <= 1) {
            return 0;
        }
        long step = Math.max(0L, nowMs) / cycleIntervalMs;
        return Math.floorMod((int) step, visualCount);
    }

    public int currentVisualIndex(long nowMs) {
        return synchronizedVisualIndex(candidateCount, nowMs);
    }

    public boolean isEmpty() {
        return content == null || content.isEmpty();
    }

    public boolean notEmpty() {
        return !isEmpty();
    }

    public boolean isTagBacked() {
        return tagId != null;
    }

    public boolean hasMultipleCandidates() {
        return candidateCount > 1;
    }

    public @Nullable String tagDisplayLabel() {
        return tagId == null ? null : "#" + tagId;
    }

    public @Nullable String candidateProgressLabel(long nowMs) {
        if (candidateCount <= 1) {
            return null;
        }
        return (currentVisualIndex(nowMs) + 1) + "/" + candidateCount;
    }
}
