package dev.vfyjxf.cirrus.api.planning.human;

/**
 * High-leverage human-in-the-loop decision classes strictly grounded in unobservable
 * real-world context or planning ambiguities.
 */
public enum DecisionPromptKind {
    /** Machine and facility availability / ownership confirmation. */
    machineAvailability,
    /** Base stop-here boundary or automated supply line confirmation. */
    baseOrSupplyBoundary,
    /** Non-consumable mold, template, tool, or catalytic bootstrap seed check. */
    reusableCatalystCheck,
    /** Dominant material family / high-impact tag anchor selection. */
    materialFamilyAnchor,
    /** Unverified JEI recipe executability confirmation (+ bulk similar-recipe filter). */
    suspiciousJeiVerify,
    /** High-cost field-trip manual gathering confirmation. */
    fieldTripConfirm,
    /** Minimal unsatisfiable human-rule conflict resolution. */
    ruleConflictResolution,
    /** Multi-channel / competing process route comparison (Pareto-filtered). */
    routeComparison,
    /** World-loot, mob-drop, hidden-time, or opt-in exotic shortcut vs standard crafting. */
    sourceBoundaryChoice,
    /** Heavy multi-facility readiness confirmation (declare existing facilities owned in one click). */
    facilityReadiness
}
