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
import mekanism.common.registries.MekanismChemicals;
import mekanism.generators.common.registries.GeneratorsBlocks;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for Mekanism Generators' water-cooled Fission Reactor,
 * constructed directly from {@link MekanismChemicals} and {@link GeneratorsBlocks}.
 */
public final class MekanismFissionRecipeSystem extends BasicRecipeSystem<MekanismFissionRecipeSystem.FissionRecipe> {

    public static final Namespace systemId = Namespace.of("mekanismgenerators", "fission");
    private static final ResourceLocation waterCooledId = ResourceLocation.fromNamespaceAndPath("mekanismgenerators", "fission/water_cooled");

    public record FissionRecipe(
        ResourceLocation id,
        ChemicalStack fissileFuel,
        FluidStack coolantWater,
        ChemicalStack nuclearWaste,
        ChemicalStack steamOutput
    ) {}

    public MekanismFissionRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return FissionRecipe.class;
    }

    @Override
    public ResourceLocation getId(FissionRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable FissionRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable FissionRecipe findRecipe(ResourceLocation registryName) {
        return waterCooledId.equals(registryName) ? buildRecipe() : null;
    }

    @Override
    public int hash(FissionRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(FissionRecipe first, FissionRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, FissionRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, FissionRecipe recipe) {
        if (recipe.fissileFuel().isEmpty() || recipe.nuclearWaste().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .input(InputContent.fromStack(MekanismTypes.chemicalStack, recipe.fissileFuel()))
                .input(InputContent.fromFluidStack(recipe.coolantWater()))
                .output(OutputContent.fromStack(MekanismTypes.chemicalStack, recipe.nuclearWaste()));
        if (!recipe.steamOutput().isEmpty()) {
            builder.output(OutputContent.fromStack(MekanismTypes.chemicalStack, recipe.steamOutput()));
        }
        return ResolveResult.resolved(builder.build());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(GeneratorsBlocks.FISSION_REACTOR_CASING);
    }

    @Override
    public @Unmodifiable RichIterable<FissionRecipe> allRecipes() {
        return Lists.immutable.withAll(List.of(buildRecipe()));
    }

    private static FissionRecipe buildRecipe() {
        return new FissionRecipe(
            waterCooledId,
            MekanismChemicals.FISSILE_FUEL.asStack(1L),
            new FluidStack(Fluids.WATER, 20_000),
            MekanismChemicals.NUCLEAR_WASTE.asStack(1L),
            MekanismChemicals.STEAM.asStack(20_000L)
        );
    }
}
