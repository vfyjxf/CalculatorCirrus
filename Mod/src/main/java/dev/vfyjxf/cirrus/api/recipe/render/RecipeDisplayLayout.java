package dev.vfyjxf.cirrus.api.recipe.render;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Unified, immutable recipe display layout produced by {@link RecipeDisplayResolver}.
 * Supports JEI native layouts, vanilla 3x3 spatial crafting grids, and projection/fallback layouts.
 */
public record RecipeDisplayLayout(
    DisplaySource source,
    int gridCols,
    int gridRows,
    boolean hasSpatialGrid,
    List<RecipeDisplaySlot> inputSlots,
    List<RecipeDisplaySlot> outputSlots,
    List<RecipeDisplaySlot> catalystSlots,
    @Nullable Object nativeDrawable
) {

    public enum DisplaySource {
        jei,
        craftingGrid,
        projection,
        fallback
    }

    public static final RecipeDisplayLayout empty = new RecipeDisplayLayout(
        DisplaySource.fallback,
        0,
        0,
        false,
        List.of(),
        List.of(),
        List.of(),
        null
    );

    public RecipeDisplayLayout {
        gridCols = Math.max(0, gridCols);
        gridRows = Math.max(0, gridRows);
        inputSlots = List.copyOf(inputSlots);
        outputSlots = List.copyOf(outputSlots);
        catalystSlots = List.copyOf(catalystSlots);
    }

    public boolean isEmpty() {
        return inputSlots.isEmpty() && outputSlots.isEmpty() && catalystSlots.isEmpty();
    }

    public boolean notEmpty() {
        return !isEmpty();
    }

    public boolean hasNativeDrawable() {
        return nativeDrawable != null;
    }

    public @Nullable RecipeDisplaySlot inputSlotAt(int gridIndex) {
        if (gridIndex < 0) {
            return null;
        }
        for (RecipeDisplaySlot slot : inputSlots) {
            if (slot.gridIndex() == gridIndex) {
                return slot;
            }
        }
        return null;
    }
}
