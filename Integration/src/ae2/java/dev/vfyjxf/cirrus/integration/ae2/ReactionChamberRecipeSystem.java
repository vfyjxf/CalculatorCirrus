package dev.vfyjxf.cirrus.integration.ae2;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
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
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
import net.pedroksl.advanced_ae.common.definitions.AAEBlocks;
import net.pedroksl.advanced_ae.recipes.ReactionChamberRecipe;
import net.pedroksl.ae2addonlib.recipes.IngredientStack;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for AdvancedAE {@link ReactionChamberRecipe}s.
 */
public final class ReactionChamberRecipeSystem extends BasicVanillaSystem<ReactionChamberRecipe> {

    public static final Namespace systemId = Namespace.of("advanced_ae", "reaction_chamber");

    public ReactionChamberRecipeSystem() {
        super(systemId, () -> ReactionChamberRecipe.TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AAEBlocks.REACTION_CHAMBER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ReactionChamberRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ReactionChamberRecipe> holder) {
        ReactionChamberRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        for (IngredientStack.Item item : recipe.getInputs()) {
            if (item != null && !item.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(
                    item.getIngredient(),
                    Math.max(1, item.getAmount()),
                    RecipeContent.MAX_CHANCE
                );
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        IngredientStack.Fluid fluid = recipe.getFluid();
        if (fluid != null && !fluid.isEmpty()) {
            InputContent fluidContent = InputContent.fromFluidIngredient(
                new SizedFluidIngredient(fluid.getIngredient(), Math.max(1, fluid.getAmount()))
            );
            if (!fluidContent.isEmpty()) {
                builder.input(fluidContent);
                inputCount++;
            }
        }

        if (recipe.getEnergy() > 0) {
            builder.input(InputContent.fromEnergy(recipe.getEnergy()));
        }

        int outputCount = 0;
        if (recipe.isItemOutput()) {
            ItemStack itemOut = recipe.getResultItem();
            if (!itemOut.isEmpty()) {
                builder.output(OutputContent.fromItemStack(itemOut));
                outputCount++;
            }
        } else {
            FluidStack fluidOut = recipe.getResultFluid();
            if (!fluidOut.isEmpty()) {
                builder.output(OutputContent.fromFluidStack(fluidOut));
                outputCount++;
            }
        }

        if (inputCount == 0 || outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }
}
