package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.cucumber.crafting.ingredient.IngredientWithCount;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.resolver.IngredientResolver;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;

/**
 * Strongly-typed {@link IngredientResolver} for Cucumber's {@link IngredientWithCount} custom
 * ingredient (used by Extended Crafting's Quantum Compressor and custom recipes).
 */
public final class CucumberIngredientWithCountResolver implements IngredientResolver<ICustomIngredient> {

    public static final CucumberIngredientWithCountResolver instance = new CucumberIngredientWithCountResolver();

    private CucumberIngredientWithCountResolver() {}

    @Override
    public boolean select(ICustomIngredient ingredient) {
        return ingredient instanceof IngredientWithCount;
    }

    @Override
    public InputContent resolve(ICustomIngredient ingredient, long amount, float chance) {
        IngredientWithCount counted = (IngredientWithCount) ingredient;
        long resolvedAmount = amount > 1L ? amount : Math.max(1L, counted.getCount());
        ItemStack[] items = counted.getItems()
                .filter(stack -> stack != null && !stack.isEmpty())
                .map(stack -> stack.getCount() == 1 ? stack : stack.copyWithCount(1))
                .toArray(ItemStack[]::new);
        return switch (items.length) {
            case 0 -> InputContent.empty;
            case 1 -> InputContent.fromItemStack(items[0], resolvedAmount, chance);
            default -> InputContent.fromItemIngredient(Ingredient.of(items), resolvedAmount, chance);
        };
    }
}
