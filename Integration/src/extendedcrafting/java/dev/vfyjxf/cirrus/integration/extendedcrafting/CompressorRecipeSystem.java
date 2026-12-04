package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.api.crafting.ICompressorRecipe;
import com.blakebr0.extendedcrafting.init.ModBlocks;
import com.blakebr0.extendedcrafting.init.ModRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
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
 * Strongly-typed {@link BasicVanillaSystem} for Extended Crafting {@link ICompressorRecipe}s,
 * using real {@link ICompressorRecipe#getCount(int)} bulk counts and catalyst slots.
 */
public final class CompressorRecipeSystem extends BasicVanillaSystem<ICompressorRecipe> {

    public static final Namespace systemId = Namespace.of("extendedcrafting", "compressor");

    public CompressorRecipeSystem() {
        super(systemId, ModRecipeTypes.COMPRESSOR);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModBlocks.COMPRESSOR.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ICompressorRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ICompressorRecipe> holder) {
        ICompressorRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        List<Ingredient> ingredients = recipe.getIngredients();
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ingredient = ingredients.get(i);
            if (!ingredient.isEmpty()) {
                int count = Math.max(1, recipe.getCount(i));
                InputContent content = InputContent.fromItemIngredient(ingredient, count, RecipeContent.MAX_CHANCE);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        Ingredient catalyst = recipe.getCatalyst();
        if (!catalyst.isEmpty()) {
            InputContent catalystContent = InputContent.fromItemIngredient(catalyst, 1, RecipeContent.MIN_CHANCE);
            if (!catalystContent.isEmpty()) {
                builder.namedInput(
                    "catalyst",
                    catalystContent,
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                );
            }
        }

        int powerCost = recipe.getPowerCost();
        if (powerCost > 0) {
            builder.input(InputContent.fromEnergy(powerCost));
        }

        ItemStack output = RecipeHelper.getOutput(recipe);
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
