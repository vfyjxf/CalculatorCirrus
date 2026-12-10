package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEBlocks;
import appeng.recipes.AERecipeTypes;
import appeng.recipes.handlers.InscriberProcessType;
import appeng.recipes.handlers.InscriberRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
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
 * Strongly-typed {@link BasicVanillaSystem} for AE2 {@link InscriberRecipe}s.
 * Top and bottom presses are modeled as non-consumed catalysts in {@link InscriberProcessType#INSCRIBE} mode.
 */
public final class InscriberRecipeSystem extends BasicVanillaSystem<InscriberRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "inscriber");

    public InscriberRecipeSystem() {
        super(systemId, () -> AERecipeTypes.INSCRIBER);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEBlocks.INSCRIBER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<InscriberRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<InscriberRecipe> holder) {
        InscriberRecipe recipe = holder.value();
        boolean inscribeMode = recipe.getProcessType() == InscriberProcessType.INSCRIBE;
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        inputCount += addSlot(builder, "top", recipe.getTopOptional(), inscribeMode);
        inputCount += addSlot(builder, "middle", recipe.getMiddleInput(), false);
        inputCount += addSlot(builder, "bottom", recipe.getBottomOptional(), inscribeMode);

        ItemStack result = recipe.getResultItem();
        if (inputCount == 0 || result.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        builder.input(InputContent.fromEnergy(1000L));
        builder.output(OutputContent.fromItemStack(result));
        return ResolveResult.resolved(builder.build());
    }

    private static int addSlot(
        RecipeProjection.Builder builder,
        String slotName,
        Ingredient ingredient,
        boolean catalyst
    ) {
        if (ingredient.isEmpty()) {
            return 0;
        }
        InputContent content = InputContent.fromItemIngredient(
            ingredient,
            1,
            catalyst ? RecipeContent.MIN_CHANCE : RecipeContent.MAX_CHANCE
        );
        if (content.isEmpty()) {
            return 0;
        }
        ProjectionTags tags = catalyst ? ProjectionTags.of(ProjectionKeys.Tags.catalyst) : ProjectionTags.empty();
        builder.namedInput(slotName, content, ProjectionAttributes.empty(), tags);
        return 1;
    }
}
