package dev.vfyjxf.cirrus.api.ui.card;

/**
 * Semantic level-of-detail tier for step cards.
 */
public enum CardLodTier {
    /** Far zoomed-out overview showing only the machine spine and core primary output. */
    macro,
    /** Everyday DAG canvas blueprint scale with balanced multi-column IO wells. */
    standard,
    /** Zoomed-in detail scale revealing rich item labels, per-batch rates, and full extensions. */
    detail
}
