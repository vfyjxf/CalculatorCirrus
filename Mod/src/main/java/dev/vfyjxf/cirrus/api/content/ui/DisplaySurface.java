package dev.vfyjxf.cirrus.api.content.ui;

/**
 * Identifies the UI surface rendering a recipe/content entry so content types can adapt their
 * layout and visual form per surface (e.g. tall tank in recipe preview vs compact 18x18 slot in a
 * flat list).
 */
public enum DisplaySurface {
    recipePreview,
    tooltip,
    dagCard,
    slotList
}
