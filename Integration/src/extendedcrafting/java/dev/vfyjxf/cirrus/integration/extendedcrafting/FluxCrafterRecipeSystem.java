package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.api.crafting.IFluxCrafterRecipe;
import com.blakebr0.extendedcrafting.crafting.recipe.ShapedFluxCrafterRecipe;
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
 * Strongly-typed {@link BasicVanillaSystem} for Extended Crafting {@link IFluxCrafterRecipe}s.
 */
public final class FluxCrafterRecipeSystem extends BasicVanillaSystem<IFluxCrafterRecipe> {

    public static final Namespace systemId = Namespace.of("extendedcrafting", "flux_crafter");

    public FluxCrafterRecipeSystem() {
        super(systemId, ModRecipeTypes.FLUX_CRAFTER);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModBlocks.FLUX_CRAFTER.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<IFluxCrafterRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<IFluxCrafterRecipe> holder) {
        IFluxCrafterRecipe recipe = holder.value();
        ItemStack output = RecipeHelper.getOutput(recipe);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        List<Ingredient> ingredients = recipe.getIngredients();
        int inputCount = 0;

        if (recipe instanceof ShapedFluxCrafterRecipe shaped && shaped.getWidth() > 0 && shaped.getHeight() > 0) {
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

        int powerRequired = recipe.getPowerRequired();
        if (powerRequired > 0) {
            builder.input(InputContent.fromEnergy(powerRequired));
        }

        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
