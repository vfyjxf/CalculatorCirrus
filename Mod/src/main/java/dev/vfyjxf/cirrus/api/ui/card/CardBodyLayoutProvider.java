package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;

import java.util.Objects;

/**
 * Extensible provider controlling the sizing, IO topology, and optional custom rendering of a
 * step card's main body area (right of the Swiss left machine spine).
 *
 * <p>Third-party mods can register specialized body layouts (e.g. 3x3 shaped crafting matrix,
 * sequenced assembly timeline, infusion altar) via
 * {@link dev.vfyjxf.cirrus.api.register.StepCardRegister#registerBodyLayout}.
 */
public interface CardBodyLayoutProvider {

    /**
     * Declarative geometry measurements for the step card body area.
     */
    record BodyMetrics(
        int minWidth,
        int preferredWidth,
        int bodyHeight,
        IoTopologyMode topology,
        int inputCols,
        int outputCols,
        int inputVisibleRows,
        int outputVisibleRows
    ) {
        public BodyMetrics {
            minWidth = Math.max(80, minWidth);
            preferredWidth = Math.max(minWidth, preferredWidth);
            bodyHeight = Math.max(24, bodyHeight);
            topology = Objects.requireNonNull(topology, "topology");
            inputCols = Math.max(1, inputCols);
            outputCols = Math.max(1, outputCols);
            inputVisibleRows = Math.max(1, inputVisibleRows);
            outputVisibleRows = Math.max(1, outputVisibleRows);
        }
    }

    /**
     * Canvas bounds and state passed when a provider opts to render a custom card body directly.
     */
    record RenderContext(
        SceneCanvas canvas,
        StepCardContext card,
        int x,
        int y,
        int width,
        int height,
        float alpha,
        float inputScrollY,
        float outputScrollY
    ) {}

    BodyMetrics measure(StepCardContext context);

    /**
     * Optionally renders a custom body into {@code context}. Return {@code false} to delegate
     * rendering to Cirrus's built-in Swiss Bento renderer using {@link #measure(StepCardContext)}.
     */
    default boolean render(RenderContext context) {
        return false;
    }
}
