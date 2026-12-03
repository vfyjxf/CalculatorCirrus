package dev.vfyjxf.cirrus.api.recipe.system;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * Strongly-typed handle identifying a registered {@link RecipeSystem} and its recipe representation type {@code R}.
 *
 * @param systemId    unique system identifier
 * @param recipeClass runtime base class of recipes handled by the system (matches {@link RecipeSystem#basicType()})
 * @param <R>         recipe representation type
 */
public record RecipeSystemKey<R>(Namespace systemId, Class<?> recipeClass) {

    public RecipeSystemKey {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(recipeClass, "recipeClass");
    }

    public static <R> RecipeSystemKey<R> of(Namespace systemId, Class<R> recipeClass) {
        return new RecipeSystemKey<>(systemId, recipeClass);
    }

    /**
     * Convenience factory for {@link VanillaRecipeSystem} targets whose recipes are {@link RecipeHolder} instances.
     */
    public static <T extends Recipe<?>> RecipeSystemKey<RecipeHolder<T>> ofHolder(Namespace systemId) {
        return new RecipeSystemKey<>(systemId, RecipeHolder.class);
    }

    public static <R> RecipeSystemKey<R> ofSystem(RecipeSystem<R> system) {
        Checks.checkNotNull(system, "system");
        return new RecipeSystemKey<>(system.systemId(), system.basicType());
    }
}
