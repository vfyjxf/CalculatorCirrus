package dev.vfyjxf.cirrus.integration.ae2;

import com.glodblock.github.extendedae.common.EAESingletons;
import com.glodblock.github.extendedae.recipe.CrystalAssemblerRecipe;
import com.glodblock.github.glodium.recipe.stack.IngredientStack;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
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
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for ExtendedAE {@link CrystalAssemblerRecipe}s.
 */
public final class CrystalAssemblerRecipeSystem extends BasicVanillaSystem<CrystalAssemblerRecipe> {

    public static final Namespace systemId = Namespace.of("extendedae", "crystal_assembler");

    public CrystalAssemblerRecipeSystem() {
        super(systemId, () -> CrystalAssemblerRecipe.TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(EAESingletons.CRYSTAL_ASSEMBLER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CrystalAssemblerRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CrystalAssemblerRecipe> holder) {
        CrystalAssemblerRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        for (IngredientStack.Item itemStack : recipe.getInputs()) {
            if (itemStack != null && !itemStack.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(
                    itemStack.getIngredient(),
                    Math.max(1, itemStack.getAmount()),
                    RecipeContent.MAX_CHANCE
                );
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        IngredientStack.Fluid fluidStack = recipe.getFluid();
        if (fluidStack != null && !fluidStack.isEmpty()) {
            InputContent fluid = InputContent.fromFluidIngredient(
                new SizedFluidIngredient(fluidStack.getIngredient(), Math.max(1, fluidStack.getAmount()))
            );
            if (!fluid.isEmpty()) {
                builder.input(fluid);
                inputCount++;
            }
        }

        if (inputCount == 0 || recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(recipe.output));
        return ResolveResult.resolved(builder.build());
    }
}
