package dev.vfyjxf.cirrus.integration.mekanism;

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
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for Mekanism's Supercritical Phase Shifter (SPS),
 * constructed directly from {@link MekanismChemicals} and {@link MekanismBlocks}.
 */
public final class MekanismSpsRecipeSystem extends BasicRecipeSystem<MekanismSpsRecipeSystem.SpsRecipe> {

    public static final Namespace systemId = Namespace.of("mekanism", "sps");
    private static final ResourceLocation recipeId = ResourceLocation.fromNamespaceAndPath("mekanism", "sps/antimatter");

    public record SpsRecipe(
        ResourceLocation id,
        ChemicalStack inputPolonium,
        long energyFe,
        ChemicalStack outputAntimatter
    ) {}

    public MekanismSpsRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return SpsRecipe.class;
    }

    @Override
    public ResourceLocation getId(SpsRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable SpsRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable SpsRecipe findRecipe(ResourceLocation registryName) {
        return recipeId.equals(registryName) ? buildRecipe() : null;
    }

    @Override
    public int hash(SpsRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(SpsRecipe first, SpsRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, SpsRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, SpsRecipe recipe) {
        if (recipe.inputPolonium().isEmpty() || recipe.outputAntimatter().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .input(InputContent.fromStack(MekanismTypes.chemicalStack, recipe.inputPolonium()))
                .input(InputContent.fromEnergy(recipe.energyFe()))
                .output(OutputContent.fromStack(MekanismTypes.chemicalStack, recipe.outputAntimatter()))
                .build();
        return ResolveResult.resolved(projection);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MekanismBlocks.SPS_CASING);
    }

    @Override
    public @Unmodifiable RichIterable<SpsRecipe> allRecipes() {
        return Lists.immutable.withAll(List.of(buildRecipe()));
    }

    private static SpsRecipe buildRecipe() {
        return new SpsRecipe(
            recipeId,
            MekanismChemicals.POLONIUM.asStack(1000L),
            400_000_000L,
            MekanismChemicals.ANTIMATTER.asStack(1L)
        );
    }
}
