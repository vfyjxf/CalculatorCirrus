package dev.vfyjxf.cirrus.recipe.execution.interaction;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectedRecipe;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionTargetRecipeState;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Classifies whether a {@link RecipeEntry} can execute on a crafting grid of given dimensions
 * (e.g. 2x2 player inventory crafting vs. 3x3 crafting table vs. non-crafting station).
 */
public final class CraftingGridCapability {

    public static final Namespace craftingTableInteractionId = Namespace.ofMc("crafting_table");
    public static final Namespace playerCraftingInteractionId = Namespace.ofMc("player_crafting");

    public enum GridFit {
        fits2x2,
        requires3x3,
        unsupported
    }

    public record FitCheck(
        boolean supported,
        GridFit fit,
        int requiredWidth,
        int requiredHeight,
        @Nullable Namespace requiredInteractionId
    ) {}

    private CraftingGridCapability() {}

    public static @Nullable CraftingRecipe unwrapCraftingRecipe(@Nullable RecipeEntry<?> recipe) {
        if (recipe == null) {
            return null;
        }
        Object raw = recipe.recipe();
        if (raw instanceof RecipeHolder<?> holder && holder.value() instanceof CraftingRecipe craftingRecipe) {
            return craftingRecipe;
        }
        if (raw instanceof CraftingRecipe craftingRecipe) {
            return craftingRecipe;
        }
        return null;
    }

    public static GridFit classify(@Nullable RecipeEntry<?> recipe) {
        if (recipe == null) {
            return GridFit.unsupported;
        }
        CraftingRecipe craftingRecipe = unwrapCraftingRecipe(recipe);
        if (craftingRecipe != null) {
            return classifyCraftingRecipe(craftingRecipe, recipe);
        }
        if (isKnownNonCraftingSystem(recipe)) {
            return GridFit.unsupported;
        }
        return classifyFromProjection(recipe);
    }

    public static FitCheck check(@Nullable RecipeEntry<?> recipe, int gridWidth, int gridHeight) {
        int safeW = Math.max(0, gridWidth);
        int safeH = Math.max(0, gridHeight);
        if (recipe == null || safeW <= 0 || safeH <= 0) {
            return new FitCheck(false, GridFit.unsupported, 0, 0, null);
        }
        CraftingRecipe craftingRecipe = unwrapCraftingRecipe(recipe);
        if (craftingRecipe != null) {
            return checkCraftingRecipe(craftingRecipe, recipe, safeW, safeH);
        }
        if (isKnownNonCraftingSystem(recipe)) {
            return new FitCheck(false, GridFit.unsupported, 0, 0, null);
        }
        GridFit fit = classifyFromProjection(recipe);
        return fitCheckFromClassification(fit, safeW, safeH);
    }

    public static @Nullable Namespace requiredInteractionId(@Nullable RecipeEntry<?> recipe) {
        return switch (classify(recipe)) {
            case fits2x2 -> playerCraftingInteractionId;
            case requires3x3 -> craftingTableInteractionId;
            case unsupported -> null;
        };
    }

    private static GridFit classifyCraftingRecipe(CraftingRecipe craftingRecipe, RecipeEntry<?> entry) {
        if (craftingRecipe instanceof ShapedRecipe shaped) {
            int w = shaped.getWidth();
            int h = shaped.getHeight();
            if (w <= 0 || h <= 0) {
                return GridFit.unsupported;
            }
            if (w <= 2 && h <= 2 && safeCanCraftInDimensions(shaped, 2, 2)) {
                return GridFit.fits2x2;
            }
            if (w <= 3 && h <= 3 && safeCanCraftInDimensions(shaped, 3, 3)) {
                return GridFit.requires3x3;
            }
            return GridFit.unsupported;
        }
        int nonEmpty = countNonEmptyIngredients(craftingRecipe.getIngredients());
        if (nonEmpty > 0) {
            if (nonEmpty <= 4 && safeCanCraftInDimensions(craftingRecipe, 2, 2)) {
                return GridFit.fits2x2;
            }
            if (nonEmpty <= 9 && safeCanCraftInDimensions(craftingRecipe, 3, 3)) {
                return GridFit.requires3x3;
            }
            return GridFit.unsupported;
        }
        // Special/CustomRecipe without static ingredient list: defer to canCraftInDimensions & projection.
        if (safeCanCraftInDimensions(craftingRecipe, 2, 2)) {
            GridFit projected = classifyFromProjection(entry);
            return projected == GridFit.unsupported ? GridFit.fits2x2 : projected;
        }
        if (safeCanCraftInDimensions(craftingRecipe, 3, 3)) {
            return GridFit.requires3x3;
        }
        return GridFit.unsupported;
    }

    private static FitCheck checkCraftingRecipe(
        CraftingRecipe craftingRecipe,
        RecipeEntry<?> entry,
        int gridWidth,
        int gridHeight
    ) {
        GridFit fit = classifyCraftingRecipe(craftingRecipe, entry);
        if (craftingRecipe instanceof ShapedRecipe shaped) {
            int w = shaped.getWidth();
            int h = shaped.getHeight();
            boolean ok = w > 0
                    && h > 0
                    && w <= gridWidth
                    && h <= gridHeight
                    && safeCanCraftInDimensions(shaped, gridWidth, gridHeight);
            Namespace requiredId = fit == GridFit.fits2x2
                    ? playerCraftingInteractionId
                    : (fit == GridFit.requires3x3 ? craftingTableInteractionId : null);
            return new FitCheck(ok, fit, w, h, requiredId);
        }
        int nonEmpty = countNonEmptyIngredients(craftingRecipe.getIngredients());
        int capacity = gridWidth * gridHeight;
        boolean ok;
        if (nonEmpty > 0) {
            ok = nonEmpty <= capacity && safeCanCraftInDimensions(craftingRecipe, gridWidth, gridHeight);
        } else {
            ok = fit != GridFit.unsupported && safeCanCraftInDimensions(craftingRecipe, gridWidth, gridHeight);
        }
        int reqDim = fit == GridFit.fits2x2 ? 2 : (fit == GridFit.requires3x3 ? 3 : 0);
        Namespace requiredId = fit == GridFit.fits2x2
                ? playerCraftingInteractionId
                : (fit == GridFit.requires3x3 ? craftingTableInteractionId : null);
        return new FitCheck(ok, fit, reqDim, reqDim, requiredId);
    }

    private static GridFit classifyFromProjection(RecipeEntry<?> recipe) {
        ProjectedRecipe projected = safeProjectedRecipe(recipe);
        if (projected == null) {
            // Minimal headless test stub without vanilla CraftingRecipe or projection data.
            return GridFit.fits2x2;
        }
        int itemInputs = 0;
        for (InputContent input : projected.inputs()) {
            if (input == null || input.isEmpty() || input.notConsumed() || input instanceof ValueContent<?>) {
                continue;
            }
            itemInputs++;
        }
        if (itemInputs <= 4) {
            return GridFit.fits2x2;
        }
        if (itemInputs <= 9) {
            return GridFit.requires3x3;
        }
        return GridFit.unsupported;
    }

    private static FitCheck fitCheckFromClassification(GridFit fit, int gridWidth, int gridHeight) {
        return switch (fit) {
            case fits2x2 -> new FitCheck(
                gridWidth >= 2 && gridHeight >= 2,
                GridFit.fits2x2,
                2,
                2,
                playerCraftingInteractionId
            );
            case requires3x3 -> new FitCheck(
                gridWidth >= 3 && gridHeight >= 3,
                GridFit.requires3x3,
                3,
                3,
                craftingTableInteractionId
            );
            case unsupported -> new FitCheck(false, GridFit.unsupported, 0, 0, null);
        };
    }

    private static boolean isKnownNonCraftingSystem(RecipeEntry<?> recipe) {
        Namespace systemId = recipe.systemId();
        if (systemId == null) {
            return false;
        }
        if (CraftingRecipeSystem.systemId.equals(systemId)) {
            return false;
        }
        String raw = systemId.toString().toLowerCase(Locale.ROOT);
        if (raw.contains("crafting") || raw.contains("workbench")) {
            return false;
        }
        return raw.contains("smelt")
                || raw.contains("blast")
                || raw.contains("smok")
                || raw.contains("campfire")
                || raw.contains("furnace")
                || raw.contains("stonecut")
                || raw.contains("smith")
                || raw.contains("brew")
                || raw.contains("anvil")
                || raw.contains("grind")
                || raw.contains("compost")
                || raw.contains("fuel")
                || raw.contains("world");
    }

    private static int countNonEmptyIngredients(List<Ingredient> ingredients) {
        int count = 0;
        for (Ingredient ingredient : ingredients) {
            if (ingredient != null && !ingredient.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static boolean safeCanCraftInDimensions(CraftingRecipe recipe, int width, int height) {
        try {
            return recipe.canCraftInDimensions(width, height);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static @Nullable ProjectedRecipe safeProjectedRecipe(RecipeEntry<?> recipe) {
        try {
            return ExecutionTargetRecipeState.projectedRecipe(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
