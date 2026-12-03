package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEBlocks;
import appeng.recipes.AERecipeTypes;
import appeng.recipes.handlers.ChargerRecipe;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for AE2 {@link ChargerRecipe}s.
 */
public final class ChargerRecipeSystem extends BasicVanillaSystem<ChargerRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "charger");

    public ChargerRecipeSystem() {
        super(systemId, () -> AERecipeTypes.CHARGER);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEBlocks.CHARGER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ChargerRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ChargerRecipe> holder) {
        ChargerRecipe recipe = holder.value();
        InputContent input = InputContent.fromItemIngredient(recipe.getIngredient());
        ItemStack result = recipe.getResultItem();
        if (input.isEmpty() || result.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input)
                .input(InputContent.fromEnergy(1600L))
                .output(OutputContent.fromItemStack(result))
                .build();
        return ResolveResult.resolved(projection);
    }
}
