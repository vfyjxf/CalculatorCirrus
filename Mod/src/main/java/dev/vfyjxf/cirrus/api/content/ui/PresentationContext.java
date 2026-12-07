package dev.vfyjxf.cirrus.api.content.ui;

import java.util.Objects;

/**
 * Contextual information passed when resolving a content entry's UI presentation.
 */
public record PresentationContext(
    DisplaySurface surface,
    PresentationSide side,
    boolean catalyst,
    long amount,
    double chance
) {
    public PresentationContext {
        surface = Objects.requireNonNull(surface, "surface");
        side = Objects.requireNonNull(side, "side");
    }

    public static PresentationContext of(
        DisplaySurface surface,
        PresentationSide side,
        boolean catalyst,
        long amount,
        double chance
    ) {
        return new PresentationContext(surface, side, catalyst, amount, chance);
    }

    public static PresentationContext preview(PresentationSide side, boolean catalyst, long amount, double chance) {
        return new PresentationContext(DisplaySurface.recipePreview, side, catalyst, amount, chance);
    }

    public static PresentationContext simple(DisplaySurface surface, boolean catalyst) {
        return new PresentationContext(surface, PresentationSide.neutral, catalyst, 1L, 1.0d);
    }
}
