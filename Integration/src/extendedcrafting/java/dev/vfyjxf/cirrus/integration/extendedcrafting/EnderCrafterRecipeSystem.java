package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.api.crafting.IEnderCrafterRecipe;
import com.blakebr0.extendedcrafting.crafting.recipe.ShapedEnderCrafterRecipe;
import com.blakebr0.extendedcrafting.init.ModBlocks;
import com.blakebr0.extendedcrafting.init.ModRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Extended Crafting {@link IEnderCrafterRecipe}s.
 */
public final class EnderCrafterRecipeSystem extends BasicVanillaSystem<IEnderCrafterRecipe> {

    public static final Namespace systemId = Namespace.of("extendedcrafting", "ender_crafter");

    public EnderCrafterRecipeSystem() {
        super(systemId, ModRecipeTypes.ENDER_CRAFTER);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModBlocks.ENDER_CRAFTER.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<IEnderCrafterRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<IEnderCrafterRecipe> holder) {
        IEnderCrafterRecipe recipe = holder.value();
        ItemStack output = RecipeHelper.getOutput(recipe);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        List<Ingredient> ingredients = recipe.getIngredients();
        int inputCount = 0;

        if (recipe instanceof ShapedEnderCrafterRecipe shaped && shaped.getWidth() > 0 && shaped.getHeight() > 0) {
            int width = shaped.getWidth();
            int height = shaped.getHeight();
            builder.inputGrid(width, height);
            for (int i = 0; i < ingredients.size(); i++) {
                Ingredient ingredient = ingredients.get(i);
                if (!ingredient.isEmpty()) {
                    InputContent content = InputContent.fromItemIngredient(ingredient);
                    if (!content.isEmpty()) {
                        builder.inputCell(i % width, i / width, content);
                        inputCount++;
                    }
                }
            }
        } else {
            for (Ingredient ingredient : ingredients) {
                if (!ingredient.isEmpty()) {
                    InputContent content = InputContent.fromItemIngredient(ingredient);
                    if (!content.isEmpty()) {
                        builder.input(content);
                        inputCount++;
                    }
                }
            }
        }

        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        int craftingTimeSeconds = recipe.getCraftingTime();
        if (craftingTimeSeconds > 0) {
            long ticks = Math.min(Integer.MAX_VALUE, craftingTimeSeconds * 20L);
            builder.input(InputContent.fromTimeTick((int) ticks));
        }

        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
