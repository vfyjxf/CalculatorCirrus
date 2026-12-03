package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.VoidFavorRecipe;
import com.sammy.malum.registry.common.block.MalumBlocks;
import com.sammy.malum.registry.common.recipe.MalumRecipeTypes;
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
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link VoidFavorRecipe}s (Weeping Well).
 */
public final class VoidFavorRecipeSystem extends BasicVanillaSystem<VoidFavorRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "weeping_well");

    public VoidFavorRecipeSystem() {
        super(systemId, MalumRecipeTypes.VOID_FAVOR);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.VOID_CONDUIT.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<VoidFavorRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<VoidFavorRecipe> holder) {
        VoidFavorRecipe recipe = holder.value();
        if (recipe.input == null || recipe.input.isEmpty() || recipe.result.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = InputContent.fromItemIngredient(recipe.input);
        if (input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input)
                .output(OutputContent.fromItemStack(recipe.result))
                .build();
        return ResolveResult.resolved(projection);
    }
}
