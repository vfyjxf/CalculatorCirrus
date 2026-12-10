package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.recipe.FluidExtractorRecipe;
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
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link FluidExtractorRecipe}s.
 */
public final class FluidExtractorRecipeSystem extends BasicVanillaSystem<FluidExtractorRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "fluid_extractor");

    @SuppressWarnings("unchecked")
    public FluidExtractorRecipeSystem() {
        super(systemId, () -> (RecipeType<FluidExtractorRecipe>) ModuleCore.FLUID_EXTRACTOR_TYPE.get());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleCore.FLUID_EXTRACTOR);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<FluidExtractorRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<FluidExtractorRecipe> holder) {
        FluidExtractorRecipe recipe = holder.value();
        if (recipe.input == null || recipe.input.isEmpty() || recipe.output == null || recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent in = InputContent.fromItemIngredient(recipe.input);
        if (in.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(in)
                .output(OutputContent.fromFluidStack(recipe.output))
                .build();
        return ResolveResult.resolved(projection);
    }
}
