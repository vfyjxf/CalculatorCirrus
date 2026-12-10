package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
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
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for AE2 Matter Condenser (Matter Ball &amp; Singularity),
 * referencing {@link AEBlocks} and {@link AEItems} directly.
 */
public final class CondenserRecipeSystem extends BasicRecipeSystem<CondenserRecipeSystem.CondenserRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "condenser");
    private static final ResourceLocation matterBallId = ResourceLocation.fromNamespaceAndPath("ae2", "condenser/matter_ball");
    private static final ResourceLocation singularityId = ResourceLocation.fromNamespaceAndPath("ae2", "condenser/singularity");

    private volatile @Nullable List<CondenserRecipe> cachedRecipes;
    private volatile @Nullable Map<ResourceLocation, CondenserRecipe> cachedById;

    public record CondenserRecipe(
        ResourceLocation id,
        ItemStack storageComponent,
        int matterItemCount,
        ItemStack output
    ) {
        public CondenserRecipe {
            storageComponent = storageComponent.copy();
            output = output.copy();
        }
    }

    public CondenserRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return CondenserRecipe.class;
    }

    @Override
    public ResourceLocation getId(CondenserRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable CondenserRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable CondenserRecipe findRecipe(ResourceLocation registryName) {
        ensureBuilt();
        Map<ResourceLocation, CondenserRecipe> map = cachedById;
        return map == null ? null : map.get(registryName);
    }

    @Override
    public int hash(CondenserRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(CondenserRecipe first, CondenserRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, CondenserRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, CondenserRecipe recipe) {
        if (recipe.output().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, recipe));
        if (!recipe.storageComponent().isEmpty()) {
            builder.namedInput(
                "storage_component",
                InputContent.fromItemStack(recipe.storageComponent(), 1, RecipeContent.MIN_CHANCE),
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.catalyst)
            );
        }
        builder.input(InputContent.fromItemStack(new ItemStack(Items.COBBLESTONE), recipe.matterItemCount(), RecipeContent.MAX_CHANCE));
        builder.output(OutputContent.fromItemStack(recipe.output()));
        return ResolveResult.resolved(builder.build());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEBlocks.CONDENSER);
    }

    @Override
    public @Unmodifiable RichIterable<CondenserRecipe> allRecipes() {
        ensureBuilt();
        List<CondenserRecipe> list = cachedRecipes;
        return list == null ? Lists.immutable.empty() : Lists.immutable.withAll(list);
    }

    private void ensureBuilt() {
        if (cachedRecipes != null) {
            return;
        }
        CondenserRecipe matterBall = new CondenserRecipe(
            matterBallId,
            AEItems.CELL_COMPONENT_1K.stack(),
            256,
            AEItems.MATTER_BALL.stack()
        );
        CondenserRecipe singularity = new CondenserRecipe(
            singularityId,
            AEItems.CELL_COMPONENT_64K.stack(),
            256_000,
            AEItems.SINGULARITY.stack()
        );
        Map<ResourceLocation, CondenserRecipe> byId = new LinkedHashMap<>();
        byId.put(matterBallId, matterBall);
        byId.put(singularityId, singularity);
        cachedRecipes = List.of(matterBall, singularity);
        cachedById = Map.copyOf(byId);
    }
}
