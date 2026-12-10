package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.api.crafting.ITableRecipe;
import com.blakebr0.extendedcrafting.crafting.recipe.ShapedTableRecipe;
import com.blakebr0.extendedcrafting.init.ModBlocks;
import com.blakebr0.extendedcrafting.init.ModRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.MachinePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.ItemLike;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Extended Crafting 3x3 / 5x5 / 7x7 / 9x9
 * {@link ITableRecipe}s, partitioned cleanly by tier via {@link ITableRecipe#getTier()}.
 */
public final class ExtendedTableRecipeSystem extends BasicVanillaSystem<ITableRecipe> {

    public static final Namespace basicSystemId = Namespace.of("extendedcrafting", "basic_crafting");
    public static final Namespace advancedSystemId = Namespace.of("extendedcrafting", "advanced_crafting");
    public static final Namespace eliteSystemId = Namespace.of("extendedcrafting", "elite_crafting");
    public static final Namespace ultimateSystemId = Namespace.of("extendedcrafting", "ultimate_crafting");

    public static final RecipeSystemKey<RecipeHolder<ITableRecipe>> basicKey = RecipeSystemKey.ofHolder(basicSystemId);
    public static final RecipeSystemKey<RecipeHolder<ITableRecipe>> advancedKey = RecipeSystemKey.ofHolder(advancedSystemId);
    public static final RecipeSystemKey<RecipeHolder<ITableRecipe>> eliteKey = RecipeSystemKey.ofHolder(eliteSystemId);
    public static final RecipeSystemKey<RecipeHolder<ITableRecipe>> ultimateKey = RecipeSystemKey.ofHolder(ultimateSystemId);

    private final int gridSize;
    private final Supplier<? extends ItemLike> conventionBlock;

    private ExtendedTableRecipeSystem(
        Namespace systemId,
        int tier,
        int gridSize,
        Supplier<? extends ItemLike> conventionBlock
    ) {
        super(systemId, ModRecipeTypes.TABLE, holder -> holder.value().getTier() == tier);
        this.gridSize = gridSize;
        this.conventionBlock = conventionBlock;
    }

    public static ExtendedTableRecipeSystem basic() {
        return new ExtendedTableRecipeSystem(basicSystemId, 1, 3, ModBlocks.BASIC_TABLE);
    }

    public static ExtendedTableRecipeSystem advanced() {
        return new ExtendedTableRecipeSystem(advancedSystemId, 2, 5, ModBlocks.ADVANCED_TABLE);
    }

    public static ExtendedTableRecipeSystem elite() {
        return new ExtendedTableRecipeSystem(eliteSystemId, 3, 7, ModBlocks.ELITE_TABLE);
    }

    public static ExtendedTableRecipeSystem ultimate() {
        return new ExtendedTableRecipeSystem(ultimateSystemId, 4, 9, ModBlocks.ULTIMATE_TABLE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(conventionBlock.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ITableRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ITableRecipe> holder) {
        ITableRecipe recipe = holder.value();
        ItemStack output = RecipeHelper.getOutput(recipe);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        List<Ingredient> ingredients = recipe.getIngredients();
        int width = recipe instanceof ShapedTableRecipe shaped ? Math.max(1, shaped.getWidth()) : gridSize;
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .inputGrid(gridSize, gridSize);

        int inputCount = 0;
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ingredient = ingredients.get(i);
            if (ingredient.isEmpty()) {
                continue;
            }
            InputContent content = InputContent.fromItemIngredient(ingredient);
            if (content.isEmpty()) {
                continue;
            }
            int col = i % width;
            int row = i / width;
            if (col < gridSize && row < gridSize) {
                builder.inputCell(col, row, content);
            } else {
                builder.input(content);
            }
            inputCount++;
        }

        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }

    /**
     * When {@link ITableRecipe#hasRequiredTier()} is {@code false}, higher-tier crafting tables
     * (and their auto variants) are also valid machines for the recipe.
     */
    static final class HigherTierTablePolicyExtension implements RecipeSystemExtension<RecipeHolder<ITableRecipe>> {

        private static final Namespace extId = Namespace.of("extendedcrafting", "higher_tier_table_policy");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.machinePolicy);
        }

        @Override
        public boolean matches(RecipeHolder<ITableRecipe> holder) {
            ITableRecipe recipe = holder.value();
            return !recipe.hasRequiredTier() && recipe.getTier() < 4;
        }

        @Override
        public @Nullable MachinePolicy machinePolicy(RecipeHolder<ITableRecipe> holder) {
            int tier = holder.value().getTier();
            List<MachineEntry> higherTierTables = new ArrayList<>(6);
            if (tier < 2) {
                higherTierTables.add(MachineEntries.of(ModBlocks.ADVANCED_TABLE.get()));
                higherTierTables.add(MachineEntries.of(ModBlocks.ADVANCED_AUTO_TABLE.get()));
            }
            if (tier < 3) {
                higherTierTables.add(MachineEntries.of(ModBlocks.ELITE_TABLE.get()));
                higherTierTables.add(MachineEntries.of(ModBlocks.ELITE_AUTO_TABLE.get()));
            }
            if (tier < 4) {
                higherTierTables.add(MachineEntries.of(ModBlocks.ULTIMATE_TABLE.get()));
                higherTierTables.add(MachineEntries.of(ModBlocks.ULTIMATE_AUTO_TABLE.get()));
            }
            return higherTierTables.isEmpty() ? null : MachinePolicy.add(higherTierTables);
        }
    }
}
