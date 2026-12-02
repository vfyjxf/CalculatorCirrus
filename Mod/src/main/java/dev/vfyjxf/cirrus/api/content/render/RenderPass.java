package dev.vfyjxf.cirrus.api.content.render;

/**
 * Deterministic ordered GPU passes executed by {@link ContentRenderBatch} for every scope.
 *
 * <p>Renderers submit geometry, sprites, models, overlays, text, or custom pass contributions into
 * the semantic pass where they belong rather than flushing mid-batch. This allows heterogeneous
 * renderers (items, fluids, Mekanism chemicals, machines, durability tools, and UI labels) to
 * share one unified multi-pass batch without breaking draw order.
 */
public enum RenderPass {
    /** Behind-icon slot washes, brackets, frames, and 2D underlay textures. */
    underlay,
    /** Flat textured quads sampled from texture atlases (fluids, chemicals, custom atlas sprites). */
    atlasSprite,
    /** Flat 2D GUI item models rendered under {@code Lighting.setupForFlatItems()}. */
    flatModel,
    /** Lit 3D GUI block/item models rendered under {@code Lighting.setupFor3DItems()}. */
    litModel,
    /** Custom BEWLR or dynamic 3D item models requiring per-entry rendering. */
    customModel,
    /** Foreground 2D overlays (durability bars, cooldown sweeps, badge plates, status markers). */
    overlay,
    /** Batched text and scaled count labels grouped by font glyph atlas page. */
    text,
    /** Post-text custom decorators (such as NeoForge {@code ItemDecoratorHandler} hooks). */
    postDecorator
}
