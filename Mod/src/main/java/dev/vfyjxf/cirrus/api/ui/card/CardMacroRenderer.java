package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;

/**
 * Optional custom renderer for the far zoomed-out {@link CardLodTier#macro} representation of a
 * step card.
 */
@FunctionalInterface
public interface CardMacroRenderer {

    /**
     * Renders the macro view inside {@code [x, y, width, height]}. Return {@code false} to fall
     * back to the default Swiss Ticket macro view (machine spine + core primary output).
     */
    boolean render(
        SceneCanvas canvas,
        StepCardContext context,
        int x,
        int y,
        int width,
        int height,
        float alpha
    );
}
