package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Internal call-site cache for {@link InputContent#fromItemIngredient(Ingredient)} with default
 * amount ({@code 1}) and chance ({@link InputContent#MAX_CHANCE}).
 *
 * <p>Avoids modifying the public {@link InputContent} API while eliminating repeated ingredient
 * expansion and tag-lookup overhead across vanilla/internal recipe systems and resolvers.
 * Cleared automatically on every {@link RecipeApiImpl#attach(RecipeApiImpl)} lifecycle transition.
 */
public final class InternalIngredientCache {

    private static final int maxPlainItemEntries = 32_768;
    private static final int maxTagEntries = 16_384;
    private static final int maxIdentityEntries = 65_536;

    private static final ConcurrentHashMap<Item, InputContent> plainItemCache = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<TagKey<Item>, InputContent> tagCache = new ConcurrentHashMap<>(256);
    private static final ConcurrentHashMap<IdentityIngredientKey, InputContent> identityCache = new ConcurrentHashMap<>(1024);

    private InternalIngredientCache() {}

    /**
     * Resolves {@code ingredient} with default {@code amount = 1} and {@code chance = MAX_CHANCE},
     * serving cached immutable {@link InputContent} instances when possible.
     */
    public static InputContent fromItemIngredient(@Nullable Ingredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) {
            return InputContent.empty;
        }
        if (!ingredient.isCustom()) {
            Ingredient.Value[] values = ingredient.getValues();
            if (values.length == 1) {
                Ingredient.Value value = values[0];
                if (value instanceof Ingredient.TagValue(TagKey<Item> tag)) {
                    InputContent cached = tagCache.get(tag);
                    if (cached != null) {
                        return cached;
                    }
                    InputContent computed = InputContent.fromItemIngredient(ingredient);
                    if (tagCache.size() < maxTagEntries) {
                        InputContent raced = tagCache.putIfAbsent(tag, computed);
                        if (raced != null) {
                            return raced;
                        }
                    }
                    return computed;
                }
                if (value instanceof Ingredient.ItemValue(ItemStack stack)) {
                    if (stack.isEmpty()) {
                        return InputContent.empty;
                    }
                    if (stack.isComponentsPatchEmpty()) {
                        Item item = stack.getItem();
                        InputContent cached = plainItemCache.get(item);
                        if (cached != null) {
                            return cached;
                        }
                        InputContent computed = InputContent.fromItemIngredient(ingredient);
                        if (plainItemCache.size() < maxPlainItemEntries) {
                            InputContent raced = plainItemCache.putIfAbsent(item, computed);
                            if (raced != null) {
                                return raced;
                            }
                        }
                        return computed;
                    }
                }
            }
        }

        IdentityIngredientKey key = new IdentityIngredientKey(ingredient);
        InputContent cached = identityCache.get(key);
        if (cached != null) {
            return cached;
        }
        // Use get -> compute -> putIfAbsent instead of computeIfAbsent so nested custom
        // ingredients (e.g. DifferenceIngredient calling back into this cache) never trigger
        // ConcurrentHashMap recursive-update exceptions.
        InputContent computed = InputContent.fromItemIngredient(ingredient);
        if (identityCache.size() < maxIdentityEntries) {
            InputContent raced = identityCache.putIfAbsent(key, computed);
            if (raced != null) {
                return raced;
            }
        }
        return computed;
    }

    /** Clears all cached ingredient projections (called on API attach/reload). */
    public static void invalidateAll() {
        plainItemCache.clear();
        tagCache.clear();
        identityCache.clear();
    }

    private static final class IdentityIngredientKey {
        private final Ingredient ingredient;
        private final int hash;

        private IdentityIngredientKey(Ingredient ingredient) {
            this.ingredient = ingredient;
            this.hash = System.identityHashCode(ingredient);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj || (obj instanceof IdentityIngredientKey other && this.ingredient == other.ingredient);
        }
    }
}
