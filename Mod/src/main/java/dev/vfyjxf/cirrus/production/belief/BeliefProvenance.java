package dev.vfyjxf.cirrus.production.belief;

/**
 * Provenance of a belief entry in {@link ProductionBeliefStore}.
 *
 * <p>Explicitly rejects opaque heuristic guessing: every belief comes from either pack/runtime truth,
 * an explicit player-approved scan candidate, or a direct one-click user confirmation.
 */
public enum BeliefProvenance {
    /** Derived from authoritative pack/runtime loot or world-gen truth. */
    packTruth,
    /** Extracted by scanning player inventory, storage networks (AE2/RS), or nearby world blocks and accepted. */
    scannedCandidate,
    /** Explicitly toggled or confirmed by the player via a decision card or analytics view. */
    playerConfirmed
}
