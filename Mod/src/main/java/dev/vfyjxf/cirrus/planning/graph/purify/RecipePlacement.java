package dev.vfyjxf.cirrus.planning.graph.purify;

/**
 * Where a Layer 0 recipe lands after executing the Layer 1 static purification pipeline.
 */
public enum RecipePlacement {
    /** Active production recipe in the main graph (participates in multi-branch isomorphic merging). */
    main,
    /** Inward reversible packing/unpacking edge anchored to existing player stock. */
    packingStockOverlay,
    /** Member of a star-decomposed variant / recoloring / chiseling clique. */
    variantFamily,
    /** High fan-in mass-sink or disassembly/recycling back-edge woken up only when input is in stock. */
    stockWakeupOverlay,
    /** Terminal component-bearing upgrade leaf indexed for target-only lookup. */
    terminalUpgradeIndex,
    /** Excluded from the default main graph under a specific {@link QuarantineBucket}. */
    quarantined
}
