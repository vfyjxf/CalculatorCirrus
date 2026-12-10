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
import net.minecraft.world.level.ItemLike;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for AE2 Budding Certus Quartz crystal/dust growth,
 * referencing {@link AEBlocks} and {@link AEItems} directly.
 */
public final class CertusGrowthRecipeSystem extends BasicRecipeSystem<CertusGrowthRecipeSystem.CertusGrowthRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "certus_growth");

    private volatile @Nullable List<CertusGrowthRecipe> cachedRecipes;
    private volatile @Nullable Map<ResourceLocation, CertusGrowthRecipe> cachedById;

    public record CertusGrowthRecipe(
        ResourceLocation id,
        ItemStack buddingBlock,
        ItemStack output
    ) {
        public CertusGrowthRecipe {
            buddingBlock = buddingBlock.copy();
            output = output.copy();
        }
    }

    public CertusGrowthRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return CertusGrowthRecipe.class;
    }

    @Override
    public ResourceLocation getId(CertusGrowthRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable CertusGrowthRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable CertusGrowthRecipe findRecipe(ResourceLocation registryName) {
        ensureBuilt();
        Map<ResourceLocation, CertusGrowthRecipe> map = cachedById;
        return map == null ? null : map.get(registryName);
    }

    @Override
    public int hash(CertusGrowthRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(CertusGrowthRecipe first, CertusGrowthRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, CertusGrowthRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, CertusGrowthRecipe recipe) {
        if (recipe.buddingBlock().isEmpty() || recipe.output().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .namedInput(
                    "budding",
                    InputContent.fromItemStack(recipe.buddingBlock(), 1, RecipeContent.MIN_CHANCE),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                )
                .output(OutputContent.fromItemStack(recipe.output()))
                .build();
        return ResolveResult.resolved(projection);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEBlocks.GROWTH_ACCELERATOR);
    }

    @Override
    public @Unmodifiable RichIterable<CertusGrowthRecipe> allRecipes() {
        ensureBuilt();
        List<CertusGrowthRecipe> list = cachedRecipes;
        return list == null ? Lists.immutable.empty() : Lists.immutable.withAll(list);
    }

    private void ensureBuilt() {
        if (cachedRecipes != null) {
            return;
        }
        List<CertusGrowthRecipe> list = new ArrayList<>();
        Map<ResourceLocation, CertusGrowthRecipe> byId = new LinkedHashMap<>();

        ItemStack crystal = AEItems.CERTUS_QUARTZ_CRYSTAL.stack(4);
        ItemStack dust = AEItems.CERTUS_QUARTZ_DUST.stack(1);
        addGrowth(list, byId, "flawless_budding_quartz", AEBlocks.FLAWLESS_BUDDING_QUARTZ, crystal, dust);
        addGrowth(list, byId, "flawed_budding_quartz", AEBlocks.FLAWED_BUDDING_QUARTZ, crystal, dust);
        addGrowth(list, byId, "chipped_budding_quartz", AEBlocks.CHIPPED_BUDDING_QUARTZ, crystal, dust);
        addGrowth(list, byId, "damaged_budding_quartz", AEBlocks.DAMAGED_BUDDING_QUARTZ, crystal, dust);

        cachedRecipes = List.copyOf(list);
        cachedById = Map.copyOf(byId);
    }

    private static void addGrowth(
        List<CertusGrowthRecipe> list,
        Map<ResourceLocation, CertusGrowthRecipe> byId,
        String name,
        ItemLike buddingBlock,
        ItemStack crystal,
        ItemStack dust
    ) {
        ItemStack budding = new ItemStack(buddingBlock);
        ResourceLocation crystalId = ResourceLocation.fromNamespaceAndPath("ae2", "certus_growth/" + name + "_crystal");
        CertusGrowthRecipe crystalRecipe = new CertusGrowthRecipe(crystalId, budding, crystal);
        list.add(crystalRecipe);
        byId.put(crystalId, crystalRecipe);

        ResourceLocation dustId = ResourceLocation.fromNamespaceAndPath("ae2", "certus_growth/" + name + "_dust");
        CertusGrowthRecipe dustRecipe = new CertusGrowthRecipe(dustId, budding, dust);
        list.add(dustRecipe);
        byId.put(dustId, dustRecipe);
    }
}
