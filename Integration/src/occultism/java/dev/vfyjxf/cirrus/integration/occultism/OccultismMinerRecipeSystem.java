package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.crafting.recipe.MinerRecipe;
import com.klikli_dev.occultism.registry.OccultismBlocks;
import com.klikli_dev.occultism.registry.OccultismItems;
import com.klikli_dev.occultism.registry.OccultismRecipes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Occultism Dimensional Mineshaft {@link MinerRecipe}s.
 * Excludes debug-only miner spirit entries directly via {@link OccultismItems#MINER_DEBUG_UNSPECIALIZED}.
 */
public final class OccultismMinerRecipeSystem extends BasicVanillaSystem<MinerRecipe> {

    public static final Namespace systemId = Namespace.of("occultism", "miner");

    public OccultismMinerRecipeSystem() {
        super(systemId, OccultismRecipes.MINER_TYPE, OccultismMinerRecipeSystem::isPlayableRecipe);
    }

    private static boolean isPlayableRecipe(RecipeHolder<MinerRecipe> holder) {
        if (holder.id().getPath().contains("debug")) {
            return false;
        }
        Item debugLamp = OccultismItems.MINER_DEBUG_UNSPECIALIZED.get();
        for (Ingredient ing : holder.value().getIngredients()) {
            ItemStack[] stacks = ing.getItems();
            if (stacks.length == 1 && stacks[0].is(debugLamp)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(OccultismBlocks.DIMENSIONAL_MINESHAFT);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<MinerRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<MinerRecipe> holder) {
        MinerRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(ingredient);
                if (!content.isEmpty()) {
                    builder.namedInput(
                        "miner_spirit_" + inputCount,
                        content,
                        ProjectionAttributes.of(ProjectionKeys.durabilityCost, 1),
                        ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                    );
                    inputCount++;
                }
            }
        }

        ItemStack output = RecipeHelper.getOutput(recipe);
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
