package dev.vfyjxf.cirrus.api.recipe.render;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Public entry point for resolving and synchronizing unified recipe displays across
 * Execution Cockpit, Recipe Database, Projection previews, and JEI/modded fallbacks.
 */
public final class RecipeContentDisplay {

    private RecipeContentDisplay() {}

    public static RecipeDisplayLayout resolve(@Nullable RecipeEntry<?> recipe) {
        return RecipeDisplayResolver.resolve(recipe, null, List.of(), List.of());
    }

    public static RecipeDisplayLayout resolve(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection
    ) {
        return RecipeDisplayResolver.resolve(recipe, projection, List.of(), List.of());
    }

    public static RecipeDisplayLayout resolve(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        List<RecipeContent> fallbackInputs,
        List<RecipeContent> fallbackOutputs
    ) {
        return RecipeDisplayResolver.resolve(recipe, projection, fallbackInputs, fallbackOutputs);
    }

    public static int synchronizedVisualIndex(int visualCount) {
        return RecipeDisplaySlot.synchronizedVisualIndex(visualCount, System.currentTimeMillis());
    }

    public static int synchronizedVisualIndex(int visualCount, long nowMs) {
        return RecipeDisplaySlot.synchronizedVisualIndex(visualCount, nowMs);
    }

    public static @Nullable ResourceLocation extractTagId(@Nullable RecipeContent content) {
        if (content instanceof TagStackContent<?> tagContent) {
            return tagContent.tagKey().location();
        }
        return null;
    }

    public static int candidateCount(@Nullable RecipeContent content) {
        if (content == null || content.isEmpty()) {
            return 0;
        }
        if (content instanceof TagStackContent<?> tagContent) {
            int valSize = tagContent.values().size();
            if (valSize > 0) {
                return valSize;
            }
        }
        if (content instanceof StackListContent listContent) {
            int listSize = listContent.size();
            if (listSize > 0) {
                return listSize;
            }
        }
        try {
            @SuppressWarnings("unchecked")
            RecipeContentRenderer<RecipeContent> renderer = (RecipeContentRenderer<RecipeContent>) RecipeContentRenderer
                    .getRenderer(content.recipeType());
            int count = renderer.visualCount(content);
            if (count > 0) {
                return count;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless tests may run without registered client renderers.
        }
        return 1;
    }

    public static RecipeDisplaySlot slotOf(
        int gridIndex,
        int col,
        int row,
        RecipeDisplaySlot.SlotRole role,
        @Nullable RecipeContent content
    ) {
        if (content == null || content.isEmpty()) {
            return RecipeDisplaySlot.empty(gridIndex, col, row, role);
        }
        return new RecipeDisplaySlot(
            gridIndex,
            col,
            row,
            role,
            content,
            extractTagId(content),
            candidateCount(content),
            content.amount()
        );
    }
}
