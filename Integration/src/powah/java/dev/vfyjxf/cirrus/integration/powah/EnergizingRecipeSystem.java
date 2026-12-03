package dev.vfyjxf.cirrus.integration.powah;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;
import owmii.powah.block.Blcks;
import owmii.powah.block.energizing.EnergizingRecipe;
import owmii.powah.recipe.Recipes;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Powah {@link EnergizingRecipe}s.
 */
public final class EnergizingRecipeSystem extends BasicVanillaSystem<EnergizingRecipe> {

    public static final Namespace systemId = Namespace.of("powah", "energizing");

    public EnergizingRecipeSystem() {
        super(systemId, Recipes.ENERGIZING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(Blcks.ENERGIZING_ORB.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<EnergizingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<EnergizingRecipe> holder) {
        EnergizingRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(ingredient);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        long energy = recipe.getEnergy();
        if (energy > 0L) {
            builder.input(InputContent.fromEnergy(energy));
        }

        ItemStack output = recipe.getResultItem();
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
