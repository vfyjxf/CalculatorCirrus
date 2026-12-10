package dev.vfyjxf.cirrus.api.recipe.content.complex;

import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;

/**
 * Unified contract for reusable tool/equipment input requirements that consume an internal resource
 * pool per craft rather than destroying the item stack immediately.
 *
 * <p>Both mechanical durability tools ({@link DurabilityContent}) and electric/powered tools
 * ({@link EnergyToolContent}) share the same capacity/cost semantics inside the projection pipeline
 * and planning bridge.
 */
public sealed interface ToolUsageContent extends ComplexContent permits DurabilityContent, EnergyToolContent {

    /**
     * The underlying tool requirement (canonical clean stack, tag, or candidate list).
     */
    InputContent ingredient();

    /**
     * Resource units consumed per craft ({@code >= 1}): durability points or FE.
     */
    long usageCost();

    /**
     * Maximum internal resource capacity of the primary tool candidate, or {@code 0} if unknown.
     */
    long maxCapacity();

    /**
     * Number of crafts one full tool can perform before exhaustion/recharge, or {@code 0} if capacity is unknown.
     */
    default long usesPerTool() {
        long max = maxCapacity();
        long cost = usageCost();
        return max > 0L && cost > 0L ? max / cost : 0L;
    }

    /**
     * Returns {@code true} when a single craft consumes the entire capacity of the primary tool.
     */
    default boolean consumesWholeTool() {
        long max = maxCapacity();
        return max > 0L && usageCost() >= max;
    }

    /**
     * Returns a copy of this tool requirement with an updated per-craft resource cost.
     */
    ToolUsageContent copyWithUsageCost(long newCost);
}
