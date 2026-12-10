package dev.vfyjxf.cirrus.integration.ae2;

import com.glodblock.github.extendedae.common.EAESingletons;
import com.glodblock.github.extendedae.recipe.CrystalFixerRecipe;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for ExtendedAE {@link CrystalFixerRecipe}s.
 */
public final class CrystalFixerRecipeSystem extends BasicVanillaSystem<CrystalFixerRecipe> {

    public static final Namespace systemId = Namespace.of("extendedae", "crystal_fixer");

    public CrystalFixerRecipeSystem() {
        super(systemId, () -> CrystalFixerRecipe.TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(EAESingletons.CRYSTAL_FIXER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CrystalFixerRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CrystalFixerRecipe> holder) {
        CrystalFixerRecipe recipe = holder.value();
        Item inputItem = recipe.getInput().asItem();
        Item outputItem = recipe.getOutput().asItem();
        if (inputItem == Items.AIR || outputItem == Items.AIR) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(InputContent.fromItemStack(new ItemStack(inputItem)));

        IngredientStack.Item fuel = recipe.getFuel();
        if (fuel != null && !fuel.isEmpty()) {
            InputContent fuelContent = InputContent.fromItemIngredient(
                fuel.getIngredient(),
                Math.max(1, fuel.getAmount()),
                RecipeContent.MAX_CHANCE
            );
            if (!fuelContent.isEmpty()) {
                builder.input(fuelContent);
            }
        }

        double rawChance = recipe.getChance();
        float chance = rawChance > 0.0
                ? Math.min(RecipeContent.MAX_CHANCE, (float) rawChance)
                : RecipeContent.MAX_CHANCE;
        builder.output(OutputContent.fromItemStack(new ItemStack(outputItem), 1, chance));
        return ResolveResult.resolved(builder.build());
    }
}
