package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEItems;
import appeng.recipes.AERecipeTypes;
import appeng.recipes.game.StorageCellDisassemblyRecipe;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for AE2 {@link StorageCellDisassemblyRecipe}s
 * (sneak-right-clicking an empty storage cell to recover its housing and component).
 * Marked {@code targetOnly} and {@code optIn} so planners do not dismantle cells mid-chain.
 */
public final class StorageCellDisassemblyRecipeSystem extends BasicVanillaSystem<StorageCellDisassemblyRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "cell_disassembly");

    private static final RecipeScreeningHints disassemblyHints = RecipeScreeningHints.builder()
            .targetOnly()
            .penalty(400)
            .reasonKey("cirrus.screening.ae2_cell_disassembly")
            .build();

    public StorageCellDisassemblyRecipeSystem() {
        super(systemId, AERecipeTypes.CELL_DISASSEMBLY, holder -> holder.value().canDisassemble());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEItems.ITEM_CELL_HOUSING);
    }

    @Override
    public RecipeScreeningHints routingHints(RecipeHolder<StorageCellDisassemblyRecipe> recipe) {
        return disassemblyHints;
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<StorageCellDisassemblyRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<StorageCellDisassemblyRecipe> holder) {
        StorageCellDisassemblyRecipe recipe = holder.value();
        Item cell = recipe.getStorageCell();
        if (cell == Items.AIR || !recipe.canDisassemble()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .input(InputContent.fromItemStack(new ItemStack(cell)));
        int outputCount = 0;
        for (ItemStack part : recipe.getCellDisassemblyItems()) {
            if (!part.isEmpty()) {
                builder.output(OutputContent.fromItemStack(part));
                outputCount++;
            }
        }
        if (outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }
}
