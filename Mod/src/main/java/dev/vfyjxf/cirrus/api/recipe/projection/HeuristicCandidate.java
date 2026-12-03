package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

/**
 * Non-intrusive heuristic discovery hint attached to a {@link RecipeProjection} during the
 * {@code prepare} stage so users (and optional high-confidence auto-apply) can discover candidate
 * durability tools, powered tool variants, fluid containers, repairs, upgrades, or bulk chance
 * recipes and configure exact values manually.
 */
public record HeuristicCandidate(
    Kind kind,
    Confidence confidence,
    Scope recommendedScope,
    @Nullable SlotAddress slotAddress,
    @Nullable ResourceLocation targetItemId,
    long suggestedValue,
    long suggestedSecondaryValue,
    String reasonKey
) {

    public enum Kind {
        /** Input slot looks like a reusable tool consuming durability per craft. */
        durabilityTool,
        /** Input slot looks like a powered/electric tool (or electric variant of a durability tool). */
        poweredTool,
        /** Input slot looks like a non-consumed catalyst. */
        catalyst,
        /** Input slot holds a filled fluid container eligible for unpacking. */
        fluidContainer,
        /** Recipe looks like a tool/equipment repair operation. */
        toolRepair,
        /** Recipe looks like a component-inheriting item upgrade. */
        componentInheritance,
        /** Recipe contains probabilistic outputs/inputs eligible for bulk chance normalization. */
        chanceNormalization
    }

    public enum Confidence {
        /** Strong structural evidence (e.g., crafting remainder returns self, paired empty bucket output). */
        high,
        /** Plausible heuristic signal needing user confirmation and manual value entry. */
        medium
    }

    public enum Scope {
        /** Best configured once per item/tag (reused across all recipes containing that item). */
        content,
        /** Specific to this recipe or slot. */
        recipe
    }

    public HeuristicCandidate {
        Checks.checkNotNull(kind, "kind");
        Checks.checkNotNull(confidence, "confidence");
        Checks.checkNotNull(recommendedScope, "recommendedScope");
        Checks.checkNotNull(reasonKey, "reasonKey");
        suggestedValue = Math.max(0L, suggestedValue);
        suggestedSecondaryValue = Math.max(0L, suggestedSecondaryValue);
    }

    public String stableKey() {
        String slotPart = slotAddress == null ? "$recipe" : slotAddress.key();
        return kind.name() + "@" + slotPart;
    }
}
