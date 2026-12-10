package dev.vfyjxf.cirrus.api.register;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.NonExtendable
public interface RecipeSystemRegister {

    void registerSystem(RecipeSystem<?> system);

    /**
     * Registers a strongly-typed extension targeting a required {@link RecipeSystemKey}.
     * Fails fast at registry build time if the target system is missing or its {@code basicType()}
     * is incompatible with {@code target.recipeClass()}.
     */
    <R> void registerExtension(RecipeSystemKey<R> target, RecipeSystemExtension<R> extension);

    /**
     * Convenience overload binding an extension directly to an already-constructed {@link RecipeSystem}.
     */
    default <R> void registerExtension(RecipeSystem<R> system, RecipeSystemExtension<R> extension) {
        registerExtension(RecipeSystemKey.ofSystem(system), extension);
    }

    /**
     * Registers a soft-dependency extension targeting an optional system id (such as a third-party mod
     * or a dynamically synced JEI system). Ignored cleanly when the target system is absent, and
     * activated automatically if the system is later synced dynamically.
     */
    <R> void registerOptionalExtension(
        Namespace systemId,
        Class<?> recipeClass,
        RecipeSystemExtension<R> extension
    );

    /**
     * Registers a tag-targeted extension automatically bound to every system carrying {@code systemTag}
     * whose {@code basicType()} is assignable to {@code recipeClass}.
     */
    <R> void registerTagExtension(
        Namespace systemTag,
        Class<?> recipeClass,
        RecipeSystemExtension<R> extension
    );
}
