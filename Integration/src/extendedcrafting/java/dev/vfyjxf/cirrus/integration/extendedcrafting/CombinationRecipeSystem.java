package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.api.crafting.ICombinationRecipe;
import com.blakebr0.extendedcrafting.init.ModBlocks;
import com.blakebr0.extendedcrafting.init.ModRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Extended Crafting {@link ICombinationRecipe}s.
 */
public final class CombinationRecipeSystem extends BasicVanillaSystem<ICombinationRecipe> {

    public static final Namespace systemId = Namespace.of("extendedcrafting", "combination");

    public CombinationRecipeSystem() {
        super(systemId, ModRecipeTypes.COMBINATION);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModBlocks.CRAFTING_CORE.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ICombinationRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ICombinationRecipe> holder) {
        ICombinationRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        Ingredient coreIngredient = recipe.getInput();
        if (!coreIngredient.isEmpty()) {
            InputContent core = InputContent.fromItemIngredient(coreIngredient);
            if (!core.isEmpty()) {
                builder.namedInput("core", core);
                inputCount++;
            }
        }
        for (Ingredient pedestal : recipe.getIngredients()) {
            if (!pedestal.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(pedestal);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        int powerCost = recipe.getPowerCost();
        if (powerCost > 0) {
            builder.input(InputContent.fromEnergy(powerCost));
        }

        ItemStack output = RecipeHelper.getOutput(recipe);
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
