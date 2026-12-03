package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apotheosis.Apoth;
import dev.shadowsoffire.apotheosis.affix.salvaging.SalvagingRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Apotheosis {@link SalvagingRecipe}s.
 * Uses guaranteed minimum salvage counts ({@link SalvagingRecipe.OutputData#min()}) and marks
 * salvaging recipes as target-only recycling paths in planning screening.
 */
public final class SalvagingRecipeSystem extends BasicVanillaSystem<SalvagingRecipe> {

    public static final Namespace systemId = Namespace.of("apotheosis", "salvaging");

    private static final RecipeScreeningHints salvagingHints = RecipeScreeningHints.builder()
            .targetOnly()
            .penalty(800)
            .reasonKey("cirrus.screening.apotheosis_salvaging")
            .build();

    public SalvagingRecipeSystem() {
        super(systemId, () -> Apoth.RecipeTypes.SALVAGING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(Apoth.Blocks.SALVAGING_TABLE.value());
    }

    @Override
    public RecipeScreeningHints routingHints(RecipeHolder<SalvagingRecipe> recipe) {
        return salvagingHints;
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SalvagingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SalvagingRecipe> holder) {
        SalvagingRecipe recipe = holder.value();
        Ingredient rawInput = recipe.getInput();
        if (rawInput.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = InputContent.fromItemIngredient(rawInput);
        if (input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input);

        int outputCount = 0;
        for (SalvagingRecipe.OutputData data : recipe.getOutputs()) {
            ItemStack stack = data.stack();
            if (stack.isEmpty()) {
                continue;
            }
            int guaranteed = data.min() > 0 ? data.min() : Math.max(1, data.max());
            builder.output(OutputContent.fromItemStack(stack, guaranteed));
            outputCount++;
        }

        if (outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }
}
