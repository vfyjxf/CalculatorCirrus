package dev.vfyjxf.cirrus.api.ui.card;

/**
 * Adaptive input/output spatial arrangement computed for a craft step card.
 */
public enum IoTopologyMode {
    /** 1 input -> 1 output: balanced dual tiles with zero wasted cavity space. */
    symmetricPair,
    /** Multiple inputs -> 1 output: multi-column input bento paired with a Hero Stage primary output. */
    inputHeavyHero,
    /** Moderate equal-weight multi-output (2..3 outputs) with no forced byproduct hierarchy. */
    equalMultiOutput,
    /** Few inputs -> many outputs (>=4): compact feed paired with a wide multi-column scrollable output well. */
    outputHeavySplit,
    /** Heavy inputs (>=5) AND heavy outputs (>=4): top full-width multi-col inputs stacked above bottom full-width multi-col outputs. */
    dualHeavyStacked
}
