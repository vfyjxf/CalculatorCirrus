package dev.vfyjxf.cirrus.integration.fluxnetworks;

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
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;
import sonar.fluxnetworks.register.RegistryBlocks;
import sonar.fluxnetworks.register.RegistryItems;

import java.util.List;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for Flux Networks in-world Flux Dust creation
 * (crushing Redstone with Obsidian against Bedrock or a Flux Block),
 * referencing {@link RegistryItems#FLUX_DUST} and {@link RegistryBlocks#FLUX_BLOCK} directly.
 */
public final class CreatingFluxRecipeSystem extends BasicRecipeSystem<CreatingFluxRecipeSystem.CreatingFluxEntry> {

    public static final Namespace systemId = Namespace.of("fluxnetworks", "creating_flux");
    private static final ResourceLocation bedrockRecipeId = ResourceLocation.fromNamespaceAndPath("fluxnetworks", "creating_flux/flux_dust");
    private static final ResourceLocation fluxBlockRecipeId = ResourceLocation.fromNamespaceAndPath("fluxnetworks", "creating_flux/flux_dust_flux_block");

    public record CreatingFluxEntry(
        ResourceLocation id,
        ItemStack input,
        Block crusherBlock,
        Block baseBlock,
        ItemStack output
    ) {
        public CreatingFluxEntry {
            input = input.copy();
            output = output.copy();
        }
    }

    public CreatingFluxRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return CreatingFluxEntry.class;
    }

    @Override
    public ResourceLocation getId(CreatingFluxEntry recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable CreatingFluxEntry findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable CreatingFluxEntry findRecipe(ResourceLocation registryName) {
        if (bedrockRecipeId.equals(registryName)) {
            return bedrockRecipe();
        }
        if (fluxBlockRecipeId.equals(registryName)) {
            return fluxBlockRecipe();
        }
        return null;
    }

    @Override
    public int hash(CreatingFluxEntry recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(CreatingFluxEntry first, CreatingFluxEntry second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, CreatingFluxEntry recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, CreatingFluxEntry recipe) {
        if (recipe.input().isEmpty() || recipe.output().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .input(InputContent.fromItemStack(recipe.input()))
                .namedInput(
                    "crusher_block",
                    InputContent.fromItemStack(new ItemStack(recipe.crusherBlock()), 1, RecipeContent.MIN_CHANCE),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                );
        if (recipe.baseBlock() != Blocks.BEDROCK) {
            builder.namedInput(
                "base_block",
                InputContent.fromItemStack(new ItemStack(recipe.baseBlock()), 1, RecipeContent.MIN_CHANCE),
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.catalyst)
            );
        }
        RecipeProjection projection = builder
                .output(OutputContent.fromItemStack(recipe.output()))
                .build();
        return ResolveResult.resolved(projection);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(Blocks.OBSIDIAN);
    }

    @Override
    public @Unmodifiable RichIterable<CreatingFluxEntry> allRecipes() {
        return Lists.immutable.withAll(List.of(bedrockRecipe(), fluxBlockRecipe()));
    }

    private static CreatingFluxEntry bedrockRecipe() {
        return new CreatingFluxEntry(
            bedrockRecipeId,
            new ItemStack(Items.REDSTONE),
            Blocks.OBSIDIAN,
            Blocks.BEDROCK,
            new ItemStack(RegistryItems.FLUX_DUST.get())
        );
    }

    private static CreatingFluxEntry fluxBlockRecipe() {
        return new CreatingFluxEntry(
            fluxBlockRecipeId,
            new ItemStack(Items.REDSTONE),
            Blocks.OBSIDIAN,
            RegistryBlocks.FLUX_BLOCK.get(),
            new ItemStack(RegistryItems.FLUX_DUST.get())
        );
    }
}
