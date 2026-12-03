package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import com.buuz135.industrial.recipe.LaserDrillOreRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Industrial Foregoing {@link LaserDrillOreRecipe}s.
 */
public final class LaserDrillOreRecipeSystem extends BasicVanillaSystem<LaserDrillOreRecipe> {

    public static final Namespace systemId = Namespace.of("industrialforegoing", "laser_ore");
    public static final RecipeSystemKey<RecipeHolder<LaserDrillOreRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    @SuppressWarnings("unchecked")
    public LaserDrillOreRecipeSystem() {
        super(systemId, () -> (RecipeType<LaserDrillOreRecipe>) ModuleCore.LASER_DRILL_TYPE.get());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(ModuleResourceProduction.ORE_LASER_BASE);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<LaserDrillOreRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<LaserDrillOreRecipe> holder) {
        LaserDrillOreRecipe recipe = holder.value();
        if (recipe.output == null) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        ItemStack[] items = recipe.output.getItems();
        if (items.length == 0 || items[0].isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        if (recipe.catalyst != null && !recipe.catalyst.isEmpty()) {
            InputContent lens = InputContent.fromItemIngredient(recipe.catalyst, 1, RecipeContent.MIN_CHANCE);
            if (!lens.isEmpty()) {
                builder.namedInput(
                    "laser_lens",
                    lens,
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                );
            }
        }
        builder.input(InputContent.fromEnergy(10_000L));
        builder.output(OutputContent.fromItemStack(items[0]));
        return ResolveResult.resolved(builder.build());
    }
}
