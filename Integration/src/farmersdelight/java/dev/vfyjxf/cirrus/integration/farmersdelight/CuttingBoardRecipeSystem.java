package dev.vfyjxf.cirrus.integration.farmersdelight;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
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
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;
import vectorwing.farmersdelight.common.registry.ModBlocks;
import vectorwing.farmersdelight.common.registry.ModRecipeTypes;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Farmer's Delight {@link CuttingBoardRecipe}s.
 */
public final class CuttingBoardRecipeSystem extends BasicVanillaSystem<CuttingBoardRecipe> {

    public static final Namespace systemId = Namespace.of("farmersdelight", "cutting");

    public CuttingBoardRecipeSystem() {
        super(systemId, ModRecipeTypes.CUTTING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModBlocks.CUTTING_BOARD.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CuttingBoardRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CuttingBoardRecipe> holder) {
        CuttingBoardRecipe recipe = holder.value();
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

        Ingredient tool = recipe.getTool();
        if (!tool.isEmpty()) {
            InputContent toolContent = InputContent.fromItemIngredient(tool);
            if (!toolContent.isEmpty()) {
                builder.namedInput(
                    "tool",
                    toolContent,
                    ProjectionAttributes.of(ProjectionKeys.durabilityCost, 1),
                    ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                );
            }
        }

        int outputCount = 0;
        for (ChanceResult chanceResult : recipe.getRollableResults()) {
            ItemStack stack = chanceResult.stack();
            if (!stack.isEmpty()) {
                float chance = Math.clamp(chanceResult.chance(), 0.0f, 1.0f);
                builder.output(OutputContent.fromItemStack(stack, stack.getCount(), chance > 0f ? chance : 1.0f));
                outputCount++;
            }
        }

        if (inputCount == 0 || outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }
}
