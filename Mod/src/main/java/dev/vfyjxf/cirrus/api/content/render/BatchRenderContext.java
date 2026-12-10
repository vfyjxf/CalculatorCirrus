package dev.vfyjxf.cirrus.api.content.render;

import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import org.jspecify.annotations.Nullable;

/**
 * Execution context passed to {@link BatchPassKey} contributors and custom pass callbacks when
 * {@link ContentRenderBatch} flushes a {@link RenderPass}.
 */
public interface BatchRenderContext {

    /** Active {@link GuiGraphics} with synchronized pose and scissor state for the current scope. */
    GuiGraphics graphics();

    /**
     * Multi-{@code RenderType} batching {@link MultiBufferSource} shared across the current pass.
     * Callers should submit vertices here instead of calling {@code graphics.bufferSource()} so
     * different sheets and glyph atlas pages never prematurely flush each other.
     */
    MultiBufferSource bufferSource();

    /** Non-null when this batch is being flushed through a CloudLib {@link SceneCanvas}. */
    @Nullable
    SceneCanvas canvas();

    /** Active default {@link Font}. */
    Font font();

    /** Frame partial tick delta. */
    float partialTick();

    /** Shared millisecond clock for synchronized cycling visuals. */
    long nowMillis();

    /** Inherited ARGB tint color active on the target surface. */
    int tintColor();

    /**
     * Explicitly drains the shared {@link #bufferSource()} immediately with the requested depth
     * test state. Normally unnecessary because {@link ContentRenderBatch} drains automatically at
     * pass boundaries, but available to contributors that switch GL lighting/shaders mid-pass.
     */
    void flushBuffers(boolean depthTested);
}
