package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.network.chat.Component;

/**
 * Structured, human-readable description of an additional constraint placed on a recipe by a
 * {@link RecipeSystemExtension} (for UI tooltips, card advisories, and planner diagnostics).
 *
 * @param id      stable identifier of the constraint kind (e.g. {@code modid:constraint/tier_table})
 * @param summary localized human-readable summary
 * @param opaque  whether the constraint cannot be fully modeled purely by static ingredient matching
 */
public record RecipeConstraintDescriptor(Namespace id, Component summary, boolean opaque) {

    public RecipeConstraintDescriptor {
        Checks.checkNotNull(id, "id");
        Checks.checkNotNull(summary, "summary");
    }

    public static RecipeConstraintDescriptor opaque(Namespace id, Component summary) {
        return new RecipeConstraintDescriptor(id, summary, true);
    }

    public static RecipeConstraintDescriptor deterministic(Namespace id, Component summary) {
        return new RecipeConstraintDescriptor(id, summary, false);
    }
}
