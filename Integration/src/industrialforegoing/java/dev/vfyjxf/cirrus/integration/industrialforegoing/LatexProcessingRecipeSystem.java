package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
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
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for Industrial Foregoing Latex Processing Unit,
 * constructed directly from {@link ModuleCore#LATEX}, {@link ModuleCore#DRY_RUBBER}, and
 * {@link ModuleCore#LATEX_PROCESSING}.
 */
public final class LatexProcessingRecipeSystem extends BasicRecipeSystem<LatexProcessingRecipeSystem.LatexProcessingRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "latex_processing");
    private static final ResourceLocation recipeId = ResourceLocation.fromNamespaceAndPath("industrialforegoing", "latex_processing/dryrubber");

    public record LatexProcessingRecipe(
        ResourceLocation id,
        FluidStack latexInput,
        FluidStack waterInput,
        long energyFe,
        ItemStack output
    ) {
        public LatexProcessingRecipe {
            latexInput = latexInput.copy();
            waterInput = waterInput.copy();
            output = output.copy();
        }
    }

    public LatexProcessingRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return LatexProcessingRecipe.class;
    }

    @Override
    public ResourceLocation getId(LatexProcessingRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable LatexProcessingRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable LatexProcessingRecipe findRecipe(ResourceLocation registryName) {
        return recipeId.equals(registryName) ? buildRecipe() : null;
    }

    @Override
    public int hash(LatexProcessingRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(LatexProcessingRecipe first, LatexProcessingRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, LatexProcessingRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, LatexProcessingRecipe recipe) {
        if (recipe.latexInput().isEmpty() || recipe.output().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .input(InputContent.fromFluidStack(recipe.latexInput()))
                .input(InputContent.fromFluidStack(recipe.waterInput()))
                .input(InputContent.fromEnergy(recipe.energyFe()))
                .output(OutputContent.fromItemStack(recipe.output()))
                .build();
        return ResolveResult.resolved(projection);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleCore.LATEX_PROCESSING);
    }

    @Override
    public @Unmodifiable RichIterable<LatexProcessingRecipe> allRecipes() {
        return Lists.immutable.withAll(List.of(buildRecipe()));
    }

    private static LatexProcessingRecipe buildRecipe() {
        return new LatexProcessingRecipe(
            recipeId,
            new FluidStack(ModuleCore.LATEX.getSourceFluid().get(), 100),
            new FluidStack(Fluids.WATER, 1000),
            4000L,
            new ItemStack(ModuleCore.DRY_RUBBER.get())
        );
    }
}
