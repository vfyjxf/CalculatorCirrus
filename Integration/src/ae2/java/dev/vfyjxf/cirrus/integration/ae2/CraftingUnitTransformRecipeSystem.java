package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEBlocks;
import appeng.recipes.AERecipeTypes;
import appeng.recipes.game.CraftingUnitTransformRecipe;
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

/**
 * Strongly-typed {@link BasicVanillaSystem} for AE2 {@link CraftingUnitTransformRecipe}s
 * (in-world right-click upgrade of a Crafting Unit with a storage component / co-processor).
 */
public final class CraftingUnitTransformRecipeSystem extends BasicVanillaSystem<CraftingUnitTransformRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "crafting_unit_transform");

    public CraftingUnitTransformRecipeSystem() {
        super(systemId, AERecipeTypes.CRAFTING_UNIT_TRANSFORM);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEBlocks.CRAFTING_UNIT);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CraftingUnitTransformRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CraftingUnitTransformRecipe> holder) {
        CraftingUnitTransformRecipe recipe = holder.value();
        Item upgradeItem = recipe.getUpgradeItem();
        Item outputItem = recipe.getUpgradedBlock().asItem();
        if (upgradeItem == Items.AIR || outputItem == Items.AIR) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(InputContent.fromItemStack(new ItemStack(AEBlocks.CRAFTING_UNIT.asItem())))
                .input(InputContent.fromItemStack(new ItemStack(upgradeItem)))
                .output(OutputContent.fromItemStack(new ItemStack(outputItem)))
                .build();
        return ResolveResult.resolved(projection);
    }
}
