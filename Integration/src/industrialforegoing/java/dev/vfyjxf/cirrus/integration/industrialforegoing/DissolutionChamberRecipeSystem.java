package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.recipe.DissolutionChamberRecipe;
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
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link DissolutionChamberRecipe}s.
 */
public final class DissolutionChamberRecipeSystem extends BasicVanillaSystem<DissolutionChamberRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "dissolution_chamber");

    @SuppressWarnings("unchecked")
    public DissolutionChamberRecipeSystem() {
        super(systemId, () -> (RecipeType<DissolutionChamberRecipe>) ModuleCore.DISSOLUTION_TYPE.get());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleCore.DISSOLUTION_CHAMBER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<DissolutionChamberRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<DissolutionChamberRecipe> holder) {
        DissolutionChamberRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        if (recipe.input != null) {
            for (Ingredient ingredient : recipe.input) {
                if (ingredient != null && !ingredient.isEmpty()) {
                    InputContent content = InputContent.fromItemIngredient(ingredient);
                    if (!content.isEmpty()) {
                        builder.input(content);
                        inputCount++;
                    }
                }
            }
        }
        if (recipe.inputFluid != null) {
            InputContent fluidIn = InputContent.fromFluidIngredient(recipe.inputFluid);
            if (!fluidIn.isEmpty()) {
                builder.input(fluidIn);
                inputCount++;
            }
        }
        if (recipe.processingTime > 0) {
            builder.input(InputContent.fromTimeTick(recipe.processingTime));
        }

        int outputCount = 0;
        if (recipe.output != null && recipe.output.isPresent()) {
            ItemStack itemOut = recipe.output.get();
            if (!itemOut.isEmpty()) {
                builder.output(OutputContent.fromItemStack(itemOut));
                outputCount++;
            }
        }
        if (recipe.outputFluid != null && recipe.outputFluid.isPresent()) {
            FluidStack fluidOut = recipe.outputFluid.get();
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
