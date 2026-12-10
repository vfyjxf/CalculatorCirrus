package dev.vfyjxf.cirrus.api.content.render;

/**
 * Typed extension key allowing any built-in or third-party renderer to accumulate structured state
 * in a {@link ContentRenderBatch} and flush it during a chosen {@link RenderPass}.
 *
 * <p>Instances should be declared as {@code static final} constants. {@link ContentRenderBatch}
 * pools per-key state objects across frames and invokes {@link #reset(Object)} after each flush to
 * avoid per-frame allocations.
 *
 * @param <S> mutable per-scope batch state type owned by this contributor
 */
public interface BatchPassKey<S> {

    /** Semantic render pass in which {@link #flush(BatchRenderContext, Object)} will execute. */
    RenderPass pass();

    /** Allocates a fresh mutable state container (called lazily on first use per scope). */
    S createState();

    /** Emits all accumulated entries in {@code state} during {@link #pass()}. */
    void flush(BatchRenderContext context, S state);

    /** Clears {@code state} for reuse on the next frame. */
    void reset(S state);
}
