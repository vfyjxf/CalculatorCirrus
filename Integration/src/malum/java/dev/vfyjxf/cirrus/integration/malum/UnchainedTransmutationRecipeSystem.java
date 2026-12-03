package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.UnchainedTransmutationRecipe;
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
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link UnchainedTransmutationRecipe}s
 * (Soulwood / Unchained Rite block transmutation).
 */
public final class UnchainedTransmutationRecipeSystem extends BasicVanillaSystem<UnchainedTransmutationRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "spirit_transmutation");

    public UnchainedTransmutationRecipeSystem() {
        super(systemId, MalumRecipeTypes.UNCHAINED_TRANSMUTATION);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.SOULWOOD_TOTEM_BASE.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<UnchainedTransmutationRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<UnchainedTransmutationRecipe> holder) {
        UnchainedTransmutationRecipe recipe = holder.value();
        if (recipe.ingredient == null || recipe.ingredient.isEmpty() || recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = InputContent.fromItemIngredient(recipe.ingredient);
        if (input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input)
                .output(OutputContent.fromItemStack(recipe.output))
                .build();
        return ResolveResult.resolved(projection);
    }
}
