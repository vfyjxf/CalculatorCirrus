package dev.vfyjxf.cirrus.planning.graph.purify;

/**
 * Quarantine categories for recipes excluded from the default Layer 1 main graph.
 */
public enum QuarantineBucket {
    /** Active in main graph or a structured on-demand overlay (not quarantined). */
    none,
    /** Net-amplifying perpetual motion loops, 2-hop amplification exploits, or corrupted JEI multi-row tables. */
    exploit,
    /** Broken zero-input recipes in non-generator systems or identity no-op recipes. */
    suspicious,
    /** Non-craftable JEI information / display catalogs. */
    display,
    /** Universal transmutation, currency shops, or wandering-trader style conversions (opt-in via strategy). */
    exoticOptIn
}
