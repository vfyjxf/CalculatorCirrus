package dev.vfyjxf.cirrus.recipe.system.jei;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mezz.jei.api.recipe.RecipeType;

import java.util.List;
import java.util.Set;

/**
 * Fallback {@link RecipeSystemExtension} that attempts to extract inputs/outputs via JEI's category
 * layout when a system's native {@code resolveFallback} could not parse a recipe.
 */
public final class JeiRecipeLayoutExtension<R> implements RecipeSystemExtension<R> {

    public static final Namespace id = CirrusNamespaces.ofMod("recipe/extension/jei_layout");
    private static final Set<ExtensionAspect> declaredAspects = Set.of(ExtensionAspect.parseOverride);

    private final RecipeSystem<R> system;
    private final List<RecipeType<?>> recipeTypes;

    public JeiRecipeLayoutExtension(RecipeSystem<R> system, RecipeType<?> recipeType) {
        this(system, List.of(recipeType));
    }

    public JeiRecipeLayoutExtension(RecipeSystem<R> system, List<? extends RecipeType<?>> recipeTypes) {
        this.system = system;
        this.recipeTypes = List.copyOf(recipeTypes);
    }

    @Override
    public Namespace extensionId() {
        return id;
    }

    @Override
    public ExtensionOrder order() {
        return ExtensionOrder.fallback();
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return declaredAspects;
    }

    @Override
    public boolean matches(R recipe) {
        for (RecipeType<?> recipeType : recipeTypes) {
            if (recipeType.getRecipeClass().isInstance(recipe)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ParseDecision resolveOverride(ExtensionContext<R> context, R recipe) {
        for (RecipeType<?> recipeType : recipeTypes) {
            ResolveResult result = tryResolve(recipe, recipeType);
            if (result.resolved() && result.projection() != null) {
                return ParseDecision.resolved(result.projection());
            }
        }
        return ParseDecision.pass();
    }

    @SuppressWarnings("unchecked")
    private <T> ResolveResult tryResolve(R recipe, RecipeType<T> recipeType) {
        if (!recipeType.getRecipeClass().isInstance(recipe)) {
            return ResolveResult.unsupported();
        }
        RecipeType<R> typedType = (RecipeType<R>) recipeType;
        return JeiRecipeLayoutResolver.resolve(system, recipe, typedType);
    }
}
