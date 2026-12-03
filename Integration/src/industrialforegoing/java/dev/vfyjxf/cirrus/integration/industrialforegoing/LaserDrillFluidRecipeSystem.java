package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import com.buuz135.industrial.recipe.LaserDrillFluidRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link LaserDrillFluidRecipe}s.
 */
public final class LaserDrillFluidRecipeSystem extends BasicVanillaSystem<LaserDrillFluidRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "laser_fluid");
    public static final RecipeSystemKey<RecipeHolder<LaserDrillFluidRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    @SuppressWarnings("unchecked")
    public LaserDrillFluidRecipeSystem() {
        super(systemId, () -> (RecipeType<LaserDrillFluidRecipe>) ModuleCore.LASER_DRILL_FLUID_TYPE.get());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleResourceProduction.FLUID_LASER_BASE);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<LaserDrillFluidRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<LaserDrillFluidRecipe> holder) {
        LaserDrillFluidRecipe recipe = holder.value();
        if (recipe.output == null) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        FluidStack[] fluids = recipe.output.getFluids();
        if (fluids.length == 0 || fluids[0].isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        if (recipe.catalyst != null && !recipe.catalyst.isEmpty()) {
            InputContent lens = InputContent.fromItemIngredient(recipe.catalyst, 1, RecipeContent.MIN_CHANCE);
            if (!lens.isEmpty()) {
                builder.namedInput(
                    "laser_lens",
                    lens,
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                );
            }
        }
        builder.input(InputContent.fromEnergy(10_000L));
        builder.output(OutputContent.fromFluidStack(fluids[0]));
        return ResolveResult.resolved(builder.build());
    }
}
