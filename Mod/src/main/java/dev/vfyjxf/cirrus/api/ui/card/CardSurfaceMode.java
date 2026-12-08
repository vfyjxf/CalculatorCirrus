package dev.vfyjxf.cirrus.api.ui.card;

/**
 * Target UI surface hosting a composed step card or its extension tiles.
 */
public enum CardSurfaceMode {
    /** Compact horizontal scrollable extension rail embedded at the bottom of a spatial DAG card. */
    dagCardRail,
    /** Full expanded multi-column extension view inside the right-hand StepInspector or external panels. */
    inspectorDetail
}
