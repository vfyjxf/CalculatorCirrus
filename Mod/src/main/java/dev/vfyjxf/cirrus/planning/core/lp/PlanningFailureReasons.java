package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.planning.core.verify.ErrorCodes;

/**
 * Shared diagnostic reason codes reported in {@code PlanningDiagnostics.unmetResources()}.
 */
public final class PlanningFailureReasons {

    public static final String reasonNoSource = "NO_SOURCE";
    public static final String reasonHumanRule = "HUMAN_RULE";
    public static final String reasonResourceBanned = "RESOURCE_BANNED";
    public static final String reasonMachineUnbuildable = "MACHINE_UNBUILDABLE";
    public static final String reasonBudgetTruncated = "BUDGET_TRUNCATED";
    public static final String reasonExplosion = "EXPLOSION";
    public static final String reasonBatchLimitExceeded = "BATCH_LIMIT_EXCEEDED";
    public static final String reasonMissingCycleSeed = ErrorCodes.errMissingCycleSeed;
    public static final String reasonPerpetualMotionBlocked = "PERPETUAL_MOTION_BLOCKED";

    private PlanningFailureReasons() {}
}
