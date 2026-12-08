package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Objects;

/**
 * Composable predicate matching {@link StepCardContext} instances for external step-card extensions.
 */
@FunctionalInterface
public interface StepCardPredicate {

    boolean test(StepCardContext context);

    default StepCardPredicate and(StepCardPredicate other) {
        Objects.requireNonNull(other, "other");
        return ctx -> this.test(ctx) && other.test(ctx);
    }

    default StepCardPredicate or(StepCardPredicate other) {
        Objects.requireNonNull(other, "other");
        return ctx -> this.test(ctx) || other.test(ctx);
    }

    default StepCardPredicate negate() {
        return ctx -> !this.test(ctx);
    }

    static StepCardPredicate any() {
        return ctx -> true;
    }

    static StepCardPredicate craftSteps() {
        return ctx -> ctx.step() instanceof CraftStep;
    }

    static StepCardPredicate stepType(Class<? extends PlanStep> type) {
        Objects.requireNonNull(type, "type");
        return ctx -> type.isInstance(ctx.step());
    }

    static StepCardPredicate recipeSystem(Namespace systemId) {
        Objects.requireNonNull(systemId, "systemId");
        return ctx -> Objects.equals(systemId, ctx.systemId());
    }

    static StepCardPredicate recipeSystemNamespace(String modNamespace) {
        Objects.requireNonNull(modNamespace, "modNamespace");
        return ctx -> {
            Namespace sys = ctx.systemId();
            if (sys == null) {
                return false;
            }
            String full = sys.toString();
            int colon = full.indexOf(':');
            return colon > 0 && modNamespace.equals(full.substring(0, colon));
        };
    }

    static StepCardPredicate hasValueType(Namespace valueTypeId) {
        Objects.requireNonNull(valueTypeId, "valueTypeId");
        return ctx -> ctx.hasValueType(valueTypeId);
    }

    static StepCardPredicate hasSystemTag(Namespace tag) {
        Objects.requireNonNull(tag, "tag");
        return ctx -> ctx.hasSystemTag(tag);
    }

    static StepCardPredicate hasAdvisory() {
        return ctx -> ctx.advisory() != RecipeAdvisory.none;
    }
}
