package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.RuneworkingRecipe;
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
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link RuneworkingRecipe}s on the Runic Workbench.
 */
public final class RuneworkingRecipeSystem extends BasicVanillaSystem<RuneworkingRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "runeworking");

    public RuneworkingRecipeSystem() {
        super(systemId, MalumRecipeTypes.RUNEWORKING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.RUNIC_WORKBENCH.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<RuneworkingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<RuneworkingRecipe> holder) {
        RuneworkingRecipe recipe = holder.value();
        if (recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        if (recipe.input != null) {
            InputContent primary = InputContent.fromItemIngredient(recipe.input);
            if (!primary.isEmpty()) {
                builder.namedInput("primary", primary);
                inputCount++;
            }
        }
        if (recipe.secondaryInput != null) {
            InputContent secondary = InputContent.fromItemIngredient(recipe.secondaryInput);
            if (!secondary.isEmpty()) {
                builder.namedInput("secondary", secondary);
                inputCount++;
            }
        }
        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        builder.output(OutputContent.fromItemStack(recipe.output));
        return ResolveResult.resolved(builder.build());
    }
}
