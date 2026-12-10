package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import com.buuz135.industrial.recipe.StoneWorkGenerateRecipe;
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
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link StoneWorkGenerateRecipe}s.
 */
public final class StoneWorkGenerateRecipeSystem extends BasicVanillaSystem<StoneWorkGenerateRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "stone_work");

    @SuppressWarnings("unchecked")
    public StoneWorkGenerateRecipeSystem() {
        super(
            systemId,
            () -> (RecipeType<StoneWorkGenerateRecipe>) ModuleCore.STONEWORK_GENERATE_TYPE.get(),
            holder -> holder.value().output != null && !holder.value().output.isEmpty() && !holder.value().output.is(Items.BARRIER)
        );
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleResourceProduction.MATERIAL_STONEWORK_FACTORY);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<StoneWorkGenerateRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<StoneWorkGenerateRecipe> holder) {
        StoneWorkGenerateRecipe recipe = holder.value();
        if (recipe.output == null || recipe.output.isEmpty() || recipe.output.is(Items.BARRIER)) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        addFluidSlot(builder, "water", new FluidStack(Fluids.WATER, 1), recipe.waterNeed, recipe.waterConsume);
        addFluidSlot(builder, "lava", new FluidStack(Fluids.LAVA, 1), recipe.lavaNeed, recipe.lavaConsume);
        builder.output(OutputContent.fromItemStack(recipe.output));
        return ResolveResult.resolved(builder.build());
    }

    private static void addFluidSlot(
        RecipeProjection.Builder builder,
        String name,
        FluidStack unitFluid,
        int need,
        int consume
    ) {
        if (consume > 0) {
            builder.namedInput(name, InputContent.fromFluidStack(unitFluid, consume, RecipeContent.MAX_CHANCE));
        } else if (need > 0) {
            builder.namedInput(
                name,
                InputContent.fromFluidStack(unitFluid, need, RecipeContent.MIN_CHANCE),
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.catalyst)
            );
        }
    }
}
