package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;

/**
 * Declares which semantic aspects of a {@link RecipeSystem} a {@link RecipeSystemExtension} participates in.
 *
 * <p>Aspects are indexed at registry-build time so systems and recipes unaffected by an aspect
 * stay on the zero-allocation fast path.
 */
public enum ExtensionAspect {
    /**
     * Phase 1: takes over parsing for matching recipes before the system fallback, or acts as a
     * fallback parser when registered with {@link ExtensionOrder#fallback()}.
     */
    parseOverride,
    /**
     * Phase 2: incrementally augments an already-resolved {@link RecipeProjection}
     * (adding slots, catalysts, durability costs, values, attributes, tags, or local effects).
     */
    projectionAugment,
    /**
     * Phase 3: combines or replaces {@link RecipeConstraint} and attaches structured {@link RecipeConstraintDescriptor}s.
     */
    recipeConstraint,
    /**
     * Phase 3: restricts, replaces, adds, excludes, or reorders compatible machines for matching recipes.
     */
    machinePolicy,
    /**
     * Phase 3: merges additional {@link RecipeScreeningHints}
     * (penalties, policies, roles, reason keys) onto matching recipes.
     */
    screeningHints,
    /**
     * Optional recipe enumeration hook that contributes additional recipes to the target system.
     */
    recipeProvider
}
