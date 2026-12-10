package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cloudlib.util.Checks;

/**
 * Execution context passed to {@link RecipeSystemExtension} resolution and augmentation hooks.
 */
public record ExtensionContext<R>(RecipeSystem<R> system, ResolveContext resolveContext) {

    public ExtensionContext {
        Checks.checkNotNull(system, "system");
        Checks.checkNotNull(resolveContext, "resolveContext");
    }

    public RecipeEntry<R> entry(R recipe) {
        return RecipeEntry.of(system, recipe);
    }
}
