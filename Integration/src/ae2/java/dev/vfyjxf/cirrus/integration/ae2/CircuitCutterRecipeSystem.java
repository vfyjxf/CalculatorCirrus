package dev.vfyjxf.cirrus.integration.ae2;

import com.glodblock.github.extendedae.common.EAESingletons;
import com.glodblock.github.extendedae.recipe.CircuitCutterRecipe;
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
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for ExtendedAE {@link CircuitCutterRecipe}s.
 */
public final class CircuitCutterRecipeSystem extends BasicVanillaSystem<CircuitCutterRecipe> {

    public static final Namespace systemId = Namespace.of("extendedae", "circuit_cutter");

    public CircuitCutterRecipeSystem() {
        super(systemId, () -> CircuitCutterRecipe.TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(EAESingletons.CIRCUIT_CUTTER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CircuitCutterRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CircuitCutterRecipe> holder) {
        CircuitCutterRecipe recipe = holder.value();
        IngredientStack.Item rawInput = recipe.getInput();
        if (rawInput == null || rawInput.isEmpty() || recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = InputContent.fromItemIngredient(
            rawInput.getIngredient(),
            Math.max(1, rawInput.getAmount()),
            RecipeContent.MAX_CHANCE
        );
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
