package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * First-class semantic and constraint extension attached to an existing {@link RecipeSystem}
 * (or to all systems carrying a given system tag) without altering the recipe's system ownership.
 *
 * <p>Extensions execute in a deterministic 3-phase pipeline:
 * <ol>
 *   <li><b>Phase 1 ({@link ExtensionAspect#parseOverride})</b>: exclusive parse takeover before
 *       {@link RecipeSystem#resolveFallback}, or fallback parsing when {@link ExtensionOrder#isFallback()}.</li>
 *   <li><b>Phase 2 ({@link ExtensionAspect#projectionAugment})</b>: incremental projection augmentation
 *       applied in order to the resolved {@link RecipeProjection}.</li>
 *   <li><b>Phase 3 ({@link ExtensionAspect#recipeConstraint}, {@link ExtensionAspect#machinePolicy},
 *       {@link ExtensionAspect#screeningHints})</b>: composable per-recipe constraints, machine policies,
 *       and screening hints.</li>
 * </ol>
 *
 * <p>Optional {@link ExtensionAspect#recipeProvider} extensions may also contribute additional recipes
 * enumerated through {@code RecipeApi#allRecipes(RecipeSystem)}.
 *
 * @param <R> recipe representation type handled by the target system
 */
public interface RecipeSystemExtension<R> {

    /** Globally unique extension identifier used for ordering dependencies and diagnostics. */
    Namespace extensionId();

    /** Execution ordering priority and explicit {@code before}/{@code after} dependencies. */
    default ExtensionOrder order() {
        return ExtensionOrder.standard();
    }

    /** Declares which extension aspects this implementation participates in. */
    Set<ExtensionAspect> aspects();

    /**
     * Fast O(1) pre-filter deciding whether this extension applies to {@code recipe}.
     *
     * <p>Recipes for which no extension matches remain on the zero-allocation fast path.
     */
    boolean matches(R recipe);

    /**
     * Phase 1 hook: optionally take over parsing or explicitly reject {@code recipe}.
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#parseOverride}.
     */
    default ParseDecision resolveOverride(ExtensionContext<R> context, R recipe) {
        return ParseDecision.pass();
    }

    /**
     * Optional fast-path view for deterministic {@link ExtensionAspect#parseOverride} extensions
     * when no {@link ExtensionAspect#projectionAugment} extension also matches {@code recipe}.
     * Returning {@code null} routes the recipe through the full Phase 1 + Phase 2 projection pipeline.
     */
    default @Nullable RoutingRecipeView routingViewOverride(ExtensionContext<R> context, R recipe) {
        return null;
    }

    /**
     * Phase 2 hook: incrementally transform an already-resolved {@link RecipeProjection}.
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#projectionAugment}.
     */
    default RecipeProjection augment(ExtensionContext<R> context, R recipe, RecipeProjection current) {
        return current;
    }

    /**
     * Phase 3 hook: contribute a combined or replacement {@code RecipeConstraint} and/or structured
     * {@link RecipeConstraintDescriptor}s for {@code recipe}.
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#recipeConstraint}.
     */
    default @Nullable ConstraintContribution<R> recipeConstraint(R recipe) {
        return null;
    }

    /**
     * Phase 3 hook: customize compatible machines for {@code recipe} (restrict, add, exclude, filter,
     * or override convention machine).
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#machinePolicy}.
     */
    default @Nullable MachinePolicy machinePolicy(R recipe) {
        return null;
    }

    /**
     * Phase 3 hook: contribute additional {@link RecipeScreeningHints} merged onto {@code recipe}.
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#screeningHints}.
     */
    default RecipeScreeningHints screeningHints(R recipe) {
        return RecipeScreeningHints.empty();
    }

    /**
     * Optional recipe provider hook contributing additional recipes to {@code system}.
     * Only invoked when {@link #aspects()} includes {@link ExtensionAspect#recipeProvider}.
     */
    default Iterable<R> additionalRecipes(RecipeSystem<R> system) {
        return List.of();
    }
}
