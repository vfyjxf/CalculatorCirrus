package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import com.buuz135.industrial.recipe.CrusherRecipe;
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
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link CrusherRecipe}s
 * (used by the Material StoneWork Factory's crushing operation).
 */
public final class CrusherRecipeSystem extends BasicVanillaSystem<CrusherRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "crusher");

    @SuppressWarnings("unchecked")
    public CrusherRecipeSystem() {
        super(systemId, () -> (RecipeType<CrusherRecipe>) ModuleCore.CRUSHER_TYPE.get());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleResourceProduction.MATERIAL_STONEWORK_FACTORY);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CrusherRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CrusherRecipe> holder) {
        CrusherRecipe recipe = holder.value();
        if (recipe.input == null || recipe.input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = InputContent.fromItemIngredient(recipe.input);
        ItemStack output = resolveOutput(recipe);
        if (input.isEmpty() || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input)
                .output(OutputContent.fromItemStack(output))
                .build();
        return ResolveResult.resolved(projection);
    }

    private static ItemStack resolveOutput(CrusherRecipe recipe) {
        if (recipe.output != null && !recipe.output.isEmpty()) {
            ItemStack[] items = recipe.output.getItems();
            if (items.length > 0 && !items[0].isEmpty()) {
                return items[0].copy();
            }
        }
        return RecipeHelper.getOutput(recipe);
    }
}
