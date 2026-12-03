package dev.vfyjxf.cirrus.integration.xycraft;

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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;
import tv.soaryn.xycraft.machines.content.recipes.solidifier.SolidifierRecipe;
import tv.soaryn.xycraft.machines.content.registries.MachinesContent;
import tv.soaryn.xycraft.machines.content.registries.MachinesRecipeTypes;

/**
 * Strongly-typed {@link BasicVanillaSystem} for XyCraft Machines {@link SolidifierRecipe}s.
 */
public final class SolidifierRecipeSystem extends BasicVanillaSystem<SolidifierRecipe> {

    public static final Namespace systemId = Namespace.of("xycraft_machines", "solidifier");

    public SolidifierRecipeSystem() {
        super(systemId, MachinesRecipeTypes.Solidifier.type());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MachinesContent.Block.MachineBase);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SolidifierRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SolidifierRecipe> holder) {
        SolidifierRecipe recipe = holder.value();
        Item outputItem = recipe.result().getBlock().asItem();
        if (outputItem == Items.AIR) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        InputContent input = XyCraftRuleHelper.toConsumedRuleContent(recipe.rule());
        if (input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(input)
                .output(OutputContent.fromItemStack(new ItemStack(outputItem)))
                .build();
        return ResolveResult.resolved(projection);
    }
}
