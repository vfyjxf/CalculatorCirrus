package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cloudlib.util.Checks;

/**
 * User-authored (or modpack-authored) projection override rule that can be bound at either:
 * <ul>
 *     <li><strong>Content level</strong> (by item {@code ResourceLocation} or item tag — applies
 *         across every recipe using that tool/container); or</li>
 *     <li><strong>Recipe / Slot level</strong> (by {@code systemId#recipeId} + {@link SlotAddress#key()}
 *         or {@code "$recipe"} — overrides a specific recipe slot or recipe-wide behavior).</li>
 * </ul>
 *
 * <p>Injected at the start of the {@code prepare} stage so manual rules, heuristic discoveries,
 * and native mod integrations all share the exact same GAS projection pipeline.
 */
public record ProjectionRuleOverride(
    Action action,
    long value,
    long secondaryValue
) {

    public enum Action {
        /** Mark input slot as a durability-consuming tool with {@link #value()} durability per craft. */
        durabilityTool,
        /** Mark input slot as a powered/electric tool consuming {@link #value()} FE (optional {@link #secondaryValue()} capacity). */
        poweredTool,
        /**
         * Mark input slot as an electric variant of a durability tool: consumes {@link #value()} base
         * durability converted at {@link #secondaryValue()} FE per durability point.
         */
        durabilityToEnergy,
        /** Mark input slot as a non-consumed catalyst ({@code chance = 0}). */
        catalyst,
        /** Mark input slot as a fluid container eligible for unpacking. */
        fluidContainer,
        /** Mark input slot as an upgrade base slot propagating data components to the output. */
        componentInheritance,
        /** Mark input slot as a tool repair target (material repair with {@link #value()}% restore per material). */
        toolRepair,
        /** Recipe-level rule: tag the recipe with {@link ProjectionKeys.Tags#guaranteedOutput}. */
        guaranteedOutput,
        /** Explicitly dismiss heuristic discovery hints for this slot/item/recipe. */
        dismiss
    }

    public ProjectionRuleOverride {
        Checks.checkNotNull(action, "action");
        value = Math.max(0L, value);
        secondaryValue = Math.max(0L, secondaryValue);
    }

    public static ProjectionRuleOverride durabilityTool(int durabilityCost) {
        return new ProjectionRuleOverride(Action.durabilityTool, Math.max(1, durabilityCost), 0L);
    }

    public static ProjectionRuleOverride poweredTool(long energyCost) {
        return new ProjectionRuleOverride(Action.poweredTool, Math.max(1L, energyCost), 0L);
    }

    public static ProjectionRuleOverride poweredTool(long energyCost, long explicitCapacity) {
        return new ProjectionRuleOverride(Action.poweredTool, Math.max(1L, energyCost), Math.max(0L, explicitCapacity));
    }

    public static ProjectionRuleOverride durabilityToEnergy(int durabilityCost, long fePerDurability) {
        return new ProjectionRuleOverride(Action.durabilityToEnergy, Math.max(1, durabilityCost), Math.max(1L, fePerDurability));
    }

    public static ProjectionRuleOverride catalyst() {
        return new ProjectionRuleOverride(Action.catalyst, 0L, 0L);
    }

    public static ProjectionRuleOverride fluidContainer() {
        return new ProjectionRuleOverride(Action.fluidContainer, 0L, 0L);
    }

    public static ProjectionRuleOverride componentInheritance() {
        return new ProjectionRuleOverride(Action.componentInheritance, 0L, 0L);
    }

    public static ProjectionRuleOverride toolRepair(int restorePercent) {
        int clamped = Math.max(1, Math.min(100, restorePercent));
        return new ProjectionRuleOverride(Action.toolRepair, clamped, 0L);
    }

    public static ProjectionRuleOverride guaranteedOutput() {
        return new ProjectionRuleOverride(Action.guaranteedOutput, 0L, 0L);
    }

    public static ProjectionRuleOverride dismiss() {
        return new ProjectionRuleOverride(Action.dismiss, 0L, 0L);
    }
}
