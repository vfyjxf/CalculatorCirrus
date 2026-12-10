package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.GridSpec;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Native vanilla crafting recipe system.
 *
 * <p>Handles standard shaped/shapeless crafting recipes and deterministic crafting remaining items
 * (e.g. milk buckets returning empty buckets). Special {@code CustomRecipe}s are modeled cleanly
 * via {@link VanillaSpecialCraftingExtension} registered against {@link #key}.
 */
public class CraftingRecipeSystem extends BasicVanillaSystem<CraftingRecipe> {

    public static final Namespace systemId = Namespace.ofMc("crafting");
    public static final RecipeSystemKey<RecipeHolder<CraftingRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public CraftingRecipeSystem() {
        super(systemId, RecipeType.CRAFTING);
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CraftingRecipe> recipeHolder) {
        CraftingRecipe recipe = recipeHolder.value();
        GridSpec gridSpec = recipe instanceof ShapedRecipe shaped
                ? new GridSpec(shaped.getWidth(), shaped.getHeight())
                : null;
        List<Ingredient> ingredients = recipe.getIngredients();
        List<OutputContent> remainders = remainingOutputs(ingredients);
        return VanillaRecipeProjectionSupport.resolve(
            this,
            recipeHolder,
            ingredients,
            RecipeHelper.getOutput(recipe),
            gridSpec,
            List.of(),
            remainders
        );
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CraftingRecipe> recipeHolder) {
        CraftingRecipe recipe = recipeHolder.value();
        List<Ingredient> ingredients = recipe.getIngredients();
        List<OutputContent> remainders = remainingOutputs(ingredients);
        return VanillaRecipeProjectionSupport
                .routingView(ingredients, RecipeHelper.getOutput(recipe), List.of(), remainders);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE));
    }

    @Override
    public String toString() {
        return "CraftingRecipeSystem";
    }

    /**
     * Extracts deterministic container-return outputs from crafting ingredients
     * (e.g. 3 milk buckets in cake -> 3 empty buckets; 4 honey bottles in honey block -> 4 glass bottles).
     */
    static List<OutputContent> remainingOutputs(List<Ingredient> ingredients) {
        if (ingredients.isEmpty()) {
            return List.of();
        }
        List<ItemStack> merged = new ArrayList<>();
        for (Ingredient ingredient : ingredients) {
            if (ingredient == null || ingredient.isEmpty()) {
                continue;
            }
            ItemStack remainder = deterministicRemainingItem(ingredient);
            if (remainder.isEmpty()) {
                continue;
            }
            addMerged(merged, remainder);
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<OutputContent> outputs = new ArrayList<>(merged.size());
        for (ItemStack stack : merged) {
            OutputContent content = OutputContent.fromItemStack(stack);
            if (!content.isEmpty()) {
                outputs.add(content);
            }
        }
        return outputs;
    }

    private static ItemStack deterministicRemainingItem(Ingredient ingredient) {
        ItemStack[] items;
        try {
            items = ingredient.getItems();
        } catch (RuntimeException ignored) {
            return ItemStack.EMPTY;
        }
        if (items.length == 0) {
            return ItemStack.EMPTY;
        }
        ItemStack firstRemainder = safeContainerRemainder(items[0]);
        if (firstRemainder.isEmpty()) {
            return ItemStack.EMPTY;
        }
        for (int i = 1; i < items.length; i++) {
            ItemStack nextRemainder = safeContainerRemainder(items[i]);
            if (nextRemainder.isEmpty()
                    || !ItemStack.isSameItemSameComponents(firstRemainder, nextRemainder)
                    || firstRemainder.getCount() != nextRemainder.getCount()) {
                return ItemStack.EMPTY;
            }
        }
        return firstRemainder.copy();
    }

    static ItemStack safeContainerRemainder(ItemStack source) {
        if (source.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack probe = source.copy();
        ItemStack remainder;
        try {
            remainder = probe.getCraftingRemainingItem();
        } catch (RuntimeException ignored) {
            return ItemStack.EMPTY;
        }
        if (remainder.isEmpty()) {
            return ItemStack.EMPTY;
        }
        if (ItemStack.isSameItem(remainder, source)
                && source.isDamageableItem()
                && remainder.getDamageValue() != source.getDamageValue()) {
            return ItemStack.EMPTY;
        }
        return remainder;
    }

    private static void addMerged(List<ItemStack> merged, ItemStack addition) {
        for (ItemStack existing : merged) {
            if (ItemStack.isSameItemSameComponents(existing, addition)) {
                existing.grow(addition.getCount());
                return;
            }
        }
        merged.add(addition.copy());
    }
}
