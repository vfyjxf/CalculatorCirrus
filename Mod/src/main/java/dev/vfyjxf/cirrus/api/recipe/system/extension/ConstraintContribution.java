package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Phase 3 constraint contribution emitted by {@link RecipeSystemExtension#recipeConstraint(Object)}.
 *
 * <p>Extensions can either {@link Mode#combine} their constraint via logical AND with the base system
 * and earlier extensions, or {@link Mode#replace} previous constraints entirely.
 */
public record ConstraintContribution<R>(
    Mode mode,
    @Nullable RecipeConstraint<R> constraint,
    List<RecipeConstraintDescriptor> descriptors
) {

    public enum Mode {
        combine,
        replace
    }

    public ConstraintContribution {
        Checks.checkNotNull(mode, "mode");
        descriptors = descriptors == null ? List.of() : List.copyOf(descriptors);
    }

    public static <R> ConstraintContribution<R> combine(
        RecipeConstraint<R> constraint,
        RecipeConstraintDescriptor... descriptors
    ) {
        Checks.checkNotNull(constraint, "constraint");
        return new ConstraintContribution<>(Mode.combine, constraint, descriptors == null ? List.of() : List.of(descriptors));
    }

    public static <R> ConstraintContribution<R> replace(
        RecipeConstraint<R> constraint,
        RecipeConstraintDescriptor... descriptors
    ) {
        Checks.checkNotNull(constraint, "constraint");
        return new ConstraintContribution<>(Mode.replace, constraint, descriptors == null ? List.of() : List.of(descriptors));
    }

    public static <R> ConstraintContribution<R> describeOnly(RecipeConstraintDescriptor... descriptors) {
        return new ConstraintContribution<>(Mode.combine, null, descriptors == null ? List.of() : List.of(descriptors));
    }
}
