package dev.vfyjxf.cirrus.api.recipe.content.constraint;

import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cloudlib.util.Checks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Short-circuit logical AND composition of multiple {@link RecipeConstraint} delegates.
 */
public final class CompositeRecipeConstraint<R> implements RecipeConstraint<R> {

    private final List<RecipeConstraint<R>> delegates;

    private CompositeRecipeConstraint(List<RecipeConstraint<R>> delegates) {
        this.delegates = List.copyOf(delegates);
    }

    public static <R> RecipeConstraint<R> of(Collection<? extends RecipeConstraint<R>> constraints) {
        Checks.checkNotNull(constraints, "constraints");
        List<RecipeConstraint<R>> flattened = new ArrayList<>(constraints.size());
        for (RecipeConstraint<R> c : constraints) {
            if (c == null) {
                continue;
            }
            if (c instanceof CompositeRecipeConstraint<R> composite) {
                for (RecipeConstraint<R> child : composite.delegates) {
                    if (!flattened.contains(child)) {
                        flattened.add(child);
                    }
                }
            } else if (!flattened.contains(c)) {
                flattened.add(c);
            }
        }
        if (flattened.isEmpty()) {
            return RecipeConstraint.ingredientConstraint();
        }
        if (flattened.size() == 1) {
            return flattened.get(0);
        }
        return new CompositeRecipeConstraint<>(flattened);
    }

    public List<RecipeConstraint<R>> delegates() {
        return delegates;
    }

    @Override
    public boolean satisfy(RecipeEntry<R> entry, InputContent expect, ContentVariant actual) {
        for (RecipeConstraint<R> delegate : delegates) {
            if (!delegate.satisfy(entry, expect, actual)) {
                return false;
            }
        }
        return true;
    }
}
