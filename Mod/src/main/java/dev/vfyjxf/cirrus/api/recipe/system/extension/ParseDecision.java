package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Phase 1 outcome returned by {@link RecipeSystemExtension#resolveOverride(ExtensionContext, Object)}.
 */
public sealed interface ParseDecision {

    Pass passSingleton = new Pass();

    static ParseDecision pass() {
        return passSingleton;
    }

    static ParseDecision resolved(RecipeProjection projection) {
        return new Resolved(projection);
    }

    static ParseDecision fromResolveResult(ResolveResult result) {
        Checks.checkNotNull(result, "result");
        if (result.resolved() && result.projection() != null) {
            return resolved(result.projection());
        }
        return pass();
    }

    static ParseDecision rejected(ResolveError error) {
        return new Rejected(error, null);
    }

    static ParseDecision rejected(ResolveError error, @Nullable Component reason) {
        return new Rejected(error, reason);
    }

    /** Extension declines to take over parsing; next extension or base system parser runs. */
    record Pass() implements ParseDecision {}

    /** Extension successfully parsed the recipe; Phase 2 augmenters still run on this projection. */
    record Resolved(RecipeProjection projection) implements ParseDecision {
        public Resolved {
            Checks.checkNotNull(projection, "projection");
        }
    }

    /** Extension explicitly rejects this recipe (terminates parsing immediately, skipping fallback). */
    record Rejected(ResolveError error, @Nullable Component reason) implements ParseDecision {
        public Rejected {
            Checks.checkNotNull(error, "error");
            Checks.checkArgument(error != ResolveError.none, "rejected decision requires a real ResolveError");
        }
    }
}
