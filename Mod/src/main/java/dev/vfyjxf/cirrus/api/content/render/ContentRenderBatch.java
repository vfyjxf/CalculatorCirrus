package dev.vfyjxf.cirrus.api.content.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentVisual;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Unified, reusable, clip-aware, multi-pass rendering batch for all Cirrus visual domains
 * ({@link ContentKind}, {@link ContentStack}, {@link RecipeContent}, {@link RecipeContentVisual},
 * {@link MachineEntry}), 2D overlays, atlas sprites, text, and third-party {@link BatchPassKey}
 * contributors.
 *
 * <p>Key design guarantees:
 * <ul>
 *   <li><b>Zero mid-batch flushes</b>: heterogeneous renderers (e.g. items, fluids, Mekanism
 *       chemicals, machines, durability-cost tools, and CJK/ASCII text) submit into semantic
 *       {@link RenderPass} buckets and flush together in deterministic Z-order.</li>
 *   <li><b>Atlas &amp; RenderType consolidation</b>: flat sprites sharing an atlas (such as fluids
 *       and chemicals on {@code BLOCK_ATLAS}) merge into a single quad draw call; models and text
 *       render through {@link MultiTypeBatchBufferSource} so each unique {@code RenderType} or
 *       font glyph atlas page draws once per pass.</li>
 *   <li><b>Fine-grained controllability</b>: every submission accepts {@link RenderOptions}
 *       controlling base/count/overlay/decorator passes, custom count labels/formatters, tint,
 *       Z-offset, 2D fast-path culling, and explicit visual variant indices.</li>
 *   <li><b>Typed extensibility</b>: third-party renderers register {@link BatchPassKey}s via
 *       {@link #stateFor(BatchPassKey)} to participate in any {@link RenderPass} with pooled
 *       per-scope state and zero casting hacks.</li>
 *   <li><b>Dual target support</b>: flushes cleanly to either CloudLib {@link SceneCanvas} or
 *       vanilla {@link GuiGraphics} (JEI, tooltips, vanilla screens).</li>
 * </ul>
 */
public final class ContentRenderBatch {

    public static final int textAlphaFloor = 4;
    private static final int passCount = RenderPass.values().length;

    private static final ContentRenderBatch sharedImmediate = new ContentRenderBatch();
    private static boolean sharedImmediateInUse;

    private final Scope rootScope = new Scope(0, 0, 0, 0, false);
    private final List<Scope> clippedScopes = new ArrayList<>(4);
    private final Matrix4f scratchMatrix = new Matrix4f();
    private Scope activeScope = rootScope;
    private long nowMillis;
    private int submittedItems;
    private RenderBatchStats lastFlushStats = RenderBatchStats.empty;

    public ContentRenderBatch() {
        this.nowMillis = System.currentTimeMillis();
    }

    public static ContentRenderBatch create() {
        return new ContentRenderBatch();
    }

    public static ContentRenderBatch create(long nowMillis) {
        ContentRenderBatch batch = new ContentRenderBatch();
        batch.nowMillis = nowMillis;
        return batch;
    }

    /**
     * Convenience scoped helper for single-frame or one-off rendering onto a {@link SceneCanvas}
     * with default {@code partialTick = 0f}, reusing a render-thread pooled batch instance.
     */
    public static void render(@Nullable SceneCanvas canvas, Consumer<ContentRenderBatch> recorder) {
        render(canvas, 0.0f, recorder);
    }

    /**
     * Convenience scoped helper for single-frame or one-off rendering onto a {@link SceneCanvas},
     * reusing a render-thread pooled batch instance when not entered re-entrantly.
     */
    public static void render(@Nullable SceneCanvas canvas, float partialTick, Consumer<ContentRenderBatch> recorder) {
        if (canvas == null) {
            return;
        }
        ContentRenderBatch batch = acquireImmediate();
        try {
            batch.begin();
            recorder.accept(batch);
            batch.flush(canvas, partialTick);
        } finally {
            releaseImmediate(batch);
        }
    }

    /**
     * Convenience scoped helper for single-frame or one-off rendering onto raw {@link GuiGraphics}
     * with default {@code partialTick = 0f}, reusing a render-thread pooled batch instance.
     */
    public static void render(@Nullable GuiGraphics graphics, Consumer<ContentRenderBatch> recorder) {
        render(graphics, 0.0f, recorder);
    }

    /**
     * Convenience scoped helper for single-frame or one-off rendering onto raw {@link GuiGraphics},
     * reusing a render-thread pooled batch instance when not entered re-entrantly.
     */
    public static void render(@Nullable GuiGraphics graphics, float partialTick, Consumer<ContentRenderBatch> recorder) {
        if (graphics == null) {
            return;
        }
        ContentRenderBatch batch = acquireImmediate();
        try {
            batch.begin();
            recorder.accept(batch);
            batch.flush(graphics, partialTick);
        } finally {
            releaseImmediate(batch);
        }
    }

    public static void renderContent(
        @Nullable SceneCanvas canvas,
        @Nullable ContentKind<?> content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (canvas == null || content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(canvas, 0.0f, batch -> batch.submitContent(content, x, y, width, height, options));
    }

    public static void renderContent(
        @Nullable SceneCanvas canvas,
        @Nullable ContentKind<?> content,
        int x,
        int y,
        int width,
        int height
    ) {
        renderContent(canvas, content, x, y, width, height, RenderOptions.defaults);
    }

    public static void renderContent(
        @Nullable GuiGraphics graphics,
        @Nullable ContentKind<?> content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (graphics == null || content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(graphics, 0.0f, batch -> batch.submitContent(content, x, y, width, height, options));
    }

    public static void renderContent(
        @Nullable GuiGraphics graphics,
        @Nullable ContentKind<?> content,
        int x,
        int y,
        int width,
        int height
    ) {
        renderContent(graphics, content, x, y, width, height, RenderOptions.defaults);
    }

    public static void renderStack(
        @Nullable SceneCanvas canvas,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (canvas == null || stack == null || stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(canvas, 0.0f, batch -> batch.submitStack(stack, x, y, width, height, options));
    }

    public static void renderStack(
        @Nullable SceneCanvas canvas,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height
    ) {
        renderStack(canvas, stack, x, y, width, height, RenderOptions.decorated);
    }

    public static void renderStackBase(
        @Nullable SceneCanvas canvas,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height
    ) {
        renderStack(canvas, stack, x, y, width, height, RenderOptions.baseOnly);
    }

    public static void renderStack(
        @Nullable GuiGraphics graphics,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (graphics == null || stack == null || stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(graphics, 0.0f, batch -> batch.submitStack(stack, x, y, width, height, options));
    }

    public static void renderStack(
        @Nullable GuiGraphics graphics,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height
    ) {
        renderStack(graphics, stack, x, y, width, height, RenderOptions.decorated);
    }

    public static void renderStackBase(
        @Nullable GuiGraphics graphics,
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height
    ) {
        renderStack(graphics, stack, x, y, width, height, RenderOptions.baseOnly);
    }

    public static void renderRecipeContent(
        @Nullable SceneCanvas canvas,
        @Nullable RecipeContent content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (canvas == null || content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(canvas, 0.0f, batch -> batch.submitRecipeContent(content, x, y, width, height, options));
    }

    public static void renderRecipeContent(
        @Nullable SceneCanvas canvas,
        @Nullable RecipeContent content,
        int x,
        int y,
        int width,
        int height
    ) {
        renderRecipeContent(canvas, content, x, y, width, height, RenderOptions.baseOnly);
    }

    public static void renderRecipeContent(
        @Nullable GuiGraphics graphics,
        @Nullable RecipeContent content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (graphics == null || content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(graphics, 0.0f, batch -> batch.submitRecipeContent(content, x, y, width, height, options));
    }

    public static void renderRecipeContent(
        @Nullable GuiGraphics graphics,
        @Nullable RecipeContent content,
        int x,
        int y,
        int width,
        int height
    ) {
        renderRecipeContent(graphics, content, x, y, width, height, RenderOptions.baseOnly);
    }

    public static void renderMachine(
        @Nullable SceneCanvas canvas,
        @Nullable MachineEntry machine,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (canvas == null || machine == null || machine.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(canvas, 0.0f, batch -> batch.submitMachine(machine, x, y, width, height, options));
    }

    public static void renderMachine(
        @Nullable SceneCanvas canvas,
        @Nullable MachineEntry machine,
        int x,
        int y,
        int width,
        int height
    ) {
        renderMachine(canvas, machine, x, y, width, height, RenderOptions.baseOnly);
    }

    public static void renderMachine(
        @Nullable GuiGraphics graphics,
        @Nullable MachineEntry machine,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (graphics == null || machine == null || machine.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        render(graphics, 0.0f, batch -> batch.submitMachine(machine, x, y, width, height, options));
    }

    public static void renderMachine(
        @Nullable GuiGraphics graphics,
        @Nullable MachineEntry machine,
        int x,
        int y,
        int width,
        int height
    ) {
        renderMachine(graphics, machine, x, y, width, height, RenderOptions.baseOnly);
    }

    private static ContentRenderBatch acquireImmediate() {
        if (!sharedImmediateInUse) {
            sharedImmediateInUse = true;
            return sharedImmediate;
        }
        return new ContentRenderBatch();
    }

    private static void releaseImmediate(ContentRenderBatch batch) {
        batch.clear();
        if (batch == sharedImmediate) {
            sharedImmediateInUse = false;
        }
    }

    /** Resets the batch for a new frame using {@link System#currentTimeMillis()} as the cycling clock. */
    public ContentRenderBatch begin() {
        return begin(System.currentTimeMillis());
    }

    /** Resets the batch for a new frame with an explicit synchronized millisecond clock. */
    public ContentRenderBatch begin(long nowMillis) {
        clear();
        this.nowMillis = nowMillis;
        return this;
    }

    /** Updates the synchronized cycling clock used for multi-variant contents without clearing. */
    public ContentRenderBatch withClock(long nowMillis) {
        this.nowMillis = nowMillis;
        return this;
    }

    public long nowMillis() {
        return nowMillis;
    }

    public void clear() {
        rootScope.reset();
        for (int i = 0; i < clippedScopes.size(); i++) {
            clippedScopes.get(i).reset();
        }
        clippedScopes.clear();
        activeScope = rootScope;
        submittedItems = 0;
    }

    public boolean isEmpty() {
        if (!rootScope.isEmpty()) {
            return false;
        }
        for (int i = 0; i < clippedScopes.size(); i++) {
            if (!clippedScopes.get(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public int submittedCount() {
        return submittedItems;
    }

    public int fillCount() {
        int total = rootScope.fillCount();
        for (int i = 0; i < clippedScopes.size(); i++) {
            total += clippedScopes.get(i).fillCount();
        }
        return total;
    }

    public int textureCount() {
        int total = rootScope.textureCount();
        for (int i = 0; i < clippedScopes.size(); i++) {
            total += clippedScopes.get(i).textureCount();
        }
        return total;
    }

    public int atlasSpriteCount() {
        int total = rootScope.atlasSprites.size();
        for (int i = 0; i < clippedScopes.size(); i++) {
            total += clippedScopes.get(i).atlasSprites.size();
        }
        return total;
    }

    public int textCount() {
        int total = rootScope.textCount();
        for (int i = 0; i < clippedScopes.size(); i++) {
            total += clippedScopes.get(i).textCount();
        }
        return total;
    }

    public int clippedScopeCount() {
        return clippedScopes.size();
    }

    public boolean isInsideClip() {
        return activeScope.clipped;
    }

    public RenderBatchStats lastFlushStats() {
        return lastFlushStats;
    }

    //region domain submission

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void submitContent(
        @Nullable ContentKind<?> content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        ContentRenderer renderer = ContentRenderer.getContentRenderer(content);
        submittedItems++;
        renderer.submit(this, content, x, y, width, height, options == null ? RenderOptions.defaults : options);
    }

    public void submitContent(@Nullable ContentKind<?> content, int x, int y, int width, int height) {
        submitContent(content, x, y, width, height, RenderOptions.defaults);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void submitStack(
        @Nullable ContentStack<?, ?> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (stack == null || stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        StackRenderer renderer = StackRenderer.getStackRenderer(stack);
        submittedItems++;
        renderer.submit(this, stack, x, y, width, height, options == null ? RenderOptions.defaults : options);
    }

    public void submitStack(@Nullable ContentStack<?, ?> stack, int x, int y, int width, int height) {
        submitStack(stack, x, y, width, height, RenderOptions.decorated);
    }

    public void submitStackBase(@Nullable ContentStack<?, ?> stack, int x, int y, int width, int height) {
        submitStack(stack, x, y, width, height, RenderOptions.baseOnly);
    }

    public void submitRecipeContent(
        @Nullable RecipeContent content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        RenderOptions opts = options == null ? RenderOptions.baseOnly : options;
        submitRecipeContent(content, opts.visualIndex(), x, y, width, height, opts);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void submitRecipeContent(
        @Nullable RecipeContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (content == null || content.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        RecipeContentRenderer renderer = RecipeContentRenderer.getRenderer(content);
        int count = renderer.visualCount(content);
        if (count <= 0) {
            return;
        }
        int resolvedIndex = visualIndex >= 0
                ? Math.floorMod(visualIndex, count)
                : (count == 1 ? 0 : (int) ((nowMillis / 1000L) % count));
        submittedItems++;
        renderer.submit(
            this,
            content,
            resolvedIndex,
            x,
            y,
            width,
            height,
            options == null ? RenderOptions.baseOnly : options
        );
    }

    public void submitVisual(
        @Nullable RecipeContentVisual visual,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (visual == null || visual.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        RenderOptions opts = options == null ? RenderOptions.baseOnly : options;
        ContentStack<?, ?> stack = opts.hasExplicitVisualIndex()
                ? visual.stack(opts.visualIndex())
                : visual.currentStack(nowMillis);
        submitStack(stack, x, y, width, height, opts);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void submitMachine(
        @Nullable MachineEntry machine,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (machine == null || machine.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        MachineEntryRenderer renderer = MachineEntryRenderer.getRenderer(machine);
        submittedItems++;
        renderer.submit(this, machine, x, y, width, height, options == null ? RenderOptions.baseOnly : options);
    }

    public void submitMachineBase(@Nullable MachineEntry machine, int x, int y, int width, int height) {
        submitMachine(machine, x, y, width, height, RenderOptions.baseOnly);
    }

    //endregion

    //region batched primitives & typed pass extensions

    /**
     * Submits a solid 2D quad into {@link RenderPass#underlay} or {@link RenderPass#overlay}.
     */
    public void fill(RenderPass pass, int x, int y, int width, int height, int argb) {
        if (width <= 0 || height <= 0 || ((argb >>> 24) & 0xFF) == 0) {
            return;
        }
        FillCmd cmd = new FillCmd(x, y, width, height, argb);
        if (pass == RenderPass.underlay) {
            activeScope.underlayFills.add(cmd);
        } else if (pass == RenderPass.overlay) {
            activeScope.overlayFills.add(cmd);
        } else {
            throw new IllegalArgumentException("fill() only supports underlay or overlay pass, got: " + pass);
        }
    }

    /**
     * Submits a CloudLib {@link VisualTexture} into {@link RenderPass#underlay} or
     * {@link RenderPass#overlay} so consecutive icons stay batched cleanly.
     */
    public void texture(
        RenderPass pass,
        @Nullable VisualTexture texture,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        if (texture == null
                || texture.isEmpty()
                || width <= 0
                || height <= 0
                || ((tintColor >>> 24) & 0xFF) < textAlphaFloor) {
            return;
        }
        TextureCmd cmd = new TextureCmd(texture, x, y, width, height, tintColor);
        if (pass == RenderPass.underlay) {
            activeScope.underlayTextures.add(cmd);
        } else if (pass == RenderPass.overlay) {
            activeScope.overlayTextures.add(cmd);
        } else {
            throw new IllegalArgumentException("texture() only supports underlay or overlay pass, got: " + pass);
        }
    }

    /**
     * Submits a textured quad sampled from a texture atlas (e.g. {@code InventoryMenu.BLOCK_ATLAS})
     * into {@link RenderPass#atlasSprite}. All sprites sharing the same {@code atlasLocation} merge
     * into a single GPU draw call (including mixed fluids, Mekanism chemicals, and custom sprites).
     */
    public void atlasSprite(
        ResourceLocation atlasLocation,
        TextureAtlasSprite sprite,
        int x,
        int y,
        int width,
        int height,
        int argb,
        float zOffset
    ) {
        if (width <= 0 || height <= 0 || ((argb >>> 24) & 0xFF) == 0) {
            return;
        }
        activeScope.addAtlasSprite(new AtlasSpriteCmd(atlasLocation, sprite, x, y, width, height, argb, zOffset));
    }

    public void text(@Nullable String text, int x, int y, int color, boolean dropShadow) {
        text(text, x, y, color, dropShadow, null);
    }

    public void text(
        @Nullable String text,
        int x,
        int y,
        int color,
        boolean dropShadow,
        @Nullable Font fontOverride
    ) {
        if (text == null || text.isEmpty() || ((color >>> 24) & 0xFF) < textAlphaFloor) {
            return;
        }
        activeScope.texts.add(new TextCmd(text, null, x, y, color, dropShadow, fontOverride));
    }

    public void text(@Nullable Component text, int x, int y, int color, boolean dropShadow) {
        text(text, x, y, color, dropShadow, null);
    }

    public void text(
        @Nullable Component text,
        int x,
        int y,
        int color,
        boolean dropShadow,
        @Nullable Font fontOverride
    ) {
        if (text == null || ((color >>> 24) & 0xFF) < textAlphaFloor) {
            return;
        }
        activeScope.texts.add(new TextCmd(null, text.getVisualOrderText(), x, y, color, dropShadow, fontOverride));
    }

    public void text(
        @Nullable FormattedCharSequence seq,
        int x,
        int y,
        int color,
        boolean dropShadow,
        @Nullable Font fontOverride
    ) {
        if (seq == null || ((color >>> 24) & 0xFF) < textAlphaFloor) {
            return;
        }
        activeScope.texts.add(new TextCmd(null, seq, x, y, color, dropShadow, fontOverride));
    }

    public void textScaled(
        @Nullable String text,
        float tx,
        float ty,
        float scale,
        int color,
        boolean dropShadow
    ) {
        textScaled(text, tx, ty, scale, color, dropShadow, 0, null);
    }

    /**
     * Submits a scaled text label into {@link RenderPass#text} without per-item {@code PoseStack}
     * allocation. When {@code haloColor != 0}, draws a 4-direction 1px crisp halo behind the ink.
     */
    public void textScaled(
        @Nullable String text,
        float tx,
        float ty,
        float scale,
        int color,
        boolean dropShadow,
        int haloColor,
        @Nullable Font fontOverride
    ) {
        if (text == null || text.isEmpty() || scale <= 0.0f || ((color >>> 24) & 0xFF) < textAlphaFloor) {
            return;
        }
        activeScope.scaledTexts.add(new ScaledTextCmd(text, tx, ty, scale, color, dropShadow, haloColor, fontOverride));
    }

    /**
     * Convenience helper for standard bottom-right item/fluid slot count text at any slot size
     * (handles both 16x16 vanilla placement and arbitrary scaled slot dimensions cleanly in batch).
     */
    public void slotCountText(
        @Nullable String label,
        int slotX,
        int slotY,
        int slotWidth,
        int slotHeight,
        @Nullable Font fontOverride,
        int color,
        boolean dropShadow
    ) {
        if (label == null || label.isEmpty() || slotWidth <= 0 || slotHeight <= 0) {
            return;
        }
        Font font = fontOverride != null ? fontOverride : defaultFont();
        if (font == null) {
            return;
        }
        int textW = font.width(label);
        if (slotWidth == 16 && slotHeight == 16) {
            text(label, slotX + 17 - textW, slotY + 9, color, dropShadow, fontOverride);
            return;
        }
        float scale = Math.min(slotWidth / 16.0f, slotHeight / 16.0f);
        float tx = slotX + 17.0f * (slotWidth / 16.0f) - textW * scale;
        float ty = slotY + 9.0f * (slotHeight / 16.0f);
        textScaled(label, tx, ty, scale, color, dropShadow, 0, fontOverride);
    }

    /**
     * Records a custom draw callback to execute during the given {@link RenderPass} without
     * breaking prior batched passes.
     */
    public void custom(RenderPass pass, Consumer<BatchRenderContext> draw) {
        Objects.requireNonNull(pass, "pass");
        Objects.requireNonNull(draw, "draw");
        activeScope.addCustom(pass, draw);
    }

    /**
     * Returns the pooled mutable state container for a typed {@link BatchPassKey} within the
     * current clip scope, marking that contributor active for the upcoming flush.
     */
    public <S> S stateFor(BatchPassKey<S> key) {
        Objects.requireNonNull(key, "key");
        return activeScope.stateFor(key);
    }

    /**
     * Defers arbitrary chrome (such as fallback vector emblems inside a clipped card region) to run
     * inside the active clip scope's {@link RenderPass#underlay}; runs immediately when unclipped.
     */
    public void addClippedChrome(Runnable draw) {
        Objects.requireNonNull(draw, "draw");
        if (activeScope.clipped) {
            activeScope.underlayChrome.add(draw);
        } else {
            draw.run();
        }
    }

    /**
     * Records a clipped child scope whose passes flush cleanly under {@code canvas.withClip} or
     * {@code graphics.enableScissor} without breaking the outer unclipped batch.
     */
    public void withClip(int clipX, int clipY, int clipW, int clipH, Runnable recorder) {
        Scope previous = activeScope;
        Scope child = new Scope(clipX, clipY, clipW, clipH, true);
        activeScope = child;
        try {
            recorder.run();
        } finally {
            activeScope = previous;
        }
        if (!child.isEmpty()) {
            clippedScopes.add(child);
        }
    }

    //endregion

    //region flush

    /**
     * Flushes all unclipped and clipped scopes onto a CloudLib {@link SceneCanvas} with default
     * {@code partialTick = 0f}, then resets the batch for reuse.
     */
    public void flush(@Nullable SceneCanvas canvas) {
        flush(canvas, 0.0f);
    }

    /**
     * Flushes all unclipped and clipped scopes onto a CloudLib {@link SceneCanvas} in deterministic
     * {@link RenderPass} order, then resets the batch for reuse.
     */
    public void flush(@Nullable SceneCanvas canvas, float partialTick) {
        if (canvas == null || isEmpty()) {
            lastFlushStats = RenderBatchStats.empty;
            clear();
            return;
        }
        FlushCounter counter = new FlushCounter();
        try {
            if (!rootScope.isEmpty()) {
                flushScopeOnCanvas(canvas, rootScope, partialTick, counter);
            }
            for (int i = 0; i < clippedScopes.size(); i++) {
                Scope child = clippedScopes.get(i);
                canvas.withClip(
                    child.clipX,
                    child.clipY,
                    child.clipW,
                    child.clipH,
                    () -> flushScopeOnCanvas(canvas, child, partialTick, counter)
                );
            }
            lastFlushStats = counter.toStats(submittedItems);
        } finally {
            clear();
        }
    }

    /**
     * Flushes all unclipped and clipped scopes onto raw {@link GuiGraphics} with default
     * {@code partialTick = 0f}, then resets the batch for reuse.
     */
    public void flush(@Nullable GuiGraphics graphics) {
        flush(graphics, 0.0f);
    }

    /**
     * Flushes all unclipped and clipped scopes onto raw {@link GuiGraphics} (e.g. JEI categories,
     * tooltips, or vanilla screens) in deterministic {@link RenderPass} order, then resets the batch.
     */
    public void flush(@Nullable GuiGraphics graphics, float partialTick) {
        if (graphics == null || isEmpty()) {
            lastFlushStats = RenderBatchStats.empty;
            clear();
            return;
        }
        FlushCounter counter = new FlushCounter();
        try {
            if (!rootScope.isEmpty()) {
                flushScopeOnGraphics(graphics, rootScope, partialTick, counter);
            }
            for (int i = 0; i < clippedScopes.size(); i++) {
                Scope child = clippedScopes.get(i);
                graphics.enableScissor(child.clipX, child.clipY, child.clipX + child.clipW, child.clipY + child.clipH);
                try {
                    flushScopeOnGraphics(graphics, child, partialTick, counter);
                } finally {
                    graphics.disableScissor();
                }
            }
            lastFlushStats = counter.toStats(submittedItems);
        } finally {
            clear();
        }
    }

    private void flushScopeOnCanvas(SceneCanvas canvas, Scope scope, float partialTick, FlushCounter counter) {
        counter.scopes++;
        int tint = canvas.currentColor();
        Font font = canvas.font();

        // 1. Underlay chrome, fills, and GUI textures stay on SceneCanvas's own 2D quad batch.
        for (int i = 0; i < scope.underlayChrome.size(); i++) {
            scope.underlayChrome.get(i).run();
        }
        for (int i = 0; i < scope.underlayFills.size(); i++) {
            FillCmd f = scope.underlayFills.get(i);
            canvas.fill(f.x(), f.y(), f.width(), f.height(), f.argb());
        }
        flushCanvasTextures(canvas, scope.underlayTextures);
        if (scope.hasPassWork(RenderPass.underlay)) {
            canvas.render(graphics -> {
                MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
                try {
                    RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, canvas, font, partialTick, nowMillis, tint);
                    scope.flushPass(RenderPass.underlay, ctx);
                    multiBuf.endBatch(false);
                } finally {
                    multiBuf.release();
                }
            });
        }

        // 2. Atlas sprites + flat/lit/custom models share ONE SceneCanvas.renderLayered() depth clear.
        boolean hasAtlas = !scope.atlasSprites.isEmpty() || scope.hasPassWork(RenderPass.atlasSprite);
        boolean hasFlat = scope.hasPassWork(RenderPass.flatModel);
        boolean hasLit = scope.hasPassWork(RenderPass.litModel);
        boolean hasCustom = scope.hasPassWork(RenderPass.customModel);
        if (hasAtlas || hasFlat || hasLit || hasCustom) {
            canvas.renderLayered(
                graphics -> flushLayeredPasses(
                    graphics,
                    canvas,
                    font,
                    tint,
                    scope,
                    partialTick,
                    hasAtlas,
                    hasFlat,
                    hasLit,
                    hasCustom,
                    counter
                )
            );
        }

        // 3. Foreground 2D overlay fills & textures sit on top of the layered depth reset.
        for (int i = 0; i < scope.overlayFills.size(); i++) {
            FillCmd f = scope.overlayFills.get(i);
            canvas.fill(f.x(), f.y(), f.width(), f.height(), f.argb());
        }
        flushCanvasTextures(canvas, scope.overlayTextures);

        // 4. Overlay contributors + multi-RenderType text pass + post-decorators in ONE canvas.render().
        boolean hasOverlayCustom = scope.hasPassWork(RenderPass.overlay);
        boolean hasText = !scope.texts.isEmpty() || !scope.scaledTexts.isEmpty() || scope.hasPassWork(RenderPass.text);
        boolean hasPost = scope.hasPassWork(RenderPass.postDecorator);
        if (hasOverlayCustom || hasText || hasPost) {
            canvas.render(graphics -> {
                MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
                try {
                    RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, canvas, font, partialTick, nowMillis, tint);
                    if (hasOverlayCustom) {
                        scope.flushPass(RenderPass.overlay, ctx);
                        multiBuf.endBatch(false);
                    }
                    if (hasText) {
                        emitTexts(graphics.pose().last().pose(), font, multiBuf, tint, scope, counter);
                        scope.flushPass(RenderPass.text, ctx);
                        multiBuf.endBatch(false);
                    }
                    if (hasPost) {
                        scope.flushPass(RenderPass.postDecorator, ctx);
                        multiBuf.endBatch(false);
                        graphics.flush();
                    }
                } finally {
                    multiBuf.release();
                }
            });
        }
    }

    private void flushScopeOnGraphics(GuiGraphics graphics, Scope scope, float partialTick, FlushCounter counter) {
        counter.scopes++;
        Font font = defaultFont();
        int tint = currentShaderTint();

        // 1. Underlay
        for (int i = 0; i < scope.underlayChrome.size(); i++) {
            scope.underlayChrome.get(i).run();
        }
        for (int i = 0; i < scope.underlayFills.size(); i++) {
            FillCmd f = scope.underlayFills.get(i);
            graphics.fill(f.x(), f.y(), f.x() + f.width(), f.y() + f.height(), f.argb());
        }
        flushGraphicsTextures(graphics, scope.underlayTextures);
        boolean hasUnderlayCustom = scope.hasPassWork(RenderPass.underlay);
        if (!scope.underlayFills.isEmpty() || !scope.underlayTextures.isEmpty() || hasUnderlayCustom) {
            graphics.flush();
        }
        if (hasUnderlayCustom && font != null) {
            MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
            try {
                RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, null, font, partialTick, nowMillis, tint);
                scope.flushPass(RenderPass.underlay, ctx);
                multiBuf.endBatch(false);
            } finally {
                multiBuf.release();
            }
        }

        // 2. Atlas sprites + flat/lit/custom models
        boolean hasAtlas = !scope.atlasSprites.isEmpty() || scope.hasPassWork(RenderPass.atlasSprite);
        boolean hasFlat = scope.hasPassWork(RenderPass.flatModel);
        boolean hasLit = scope.hasPassWork(RenderPass.litModel);
        boolean hasCustom = scope.hasPassWork(RenderPass.customModel);
        if (hasAtlas || hasFlat || hasLit || hasCustom) {
            graphics.flush();
            flushLayeredPasses(
                graphics,
                null,
                font,
                tint,
                scope,
                partialTick,
                hasAtlas,
                hasFlat,
                hasLit,
                hasCustom,
                counter
            );
        }

        // 3. Overlay + Text + PostDecorator (translated above item model Z=150)
        boolean hasOverlay = !scope.overlayFills.isEmpty()
                || !scope.overlayTextures.isEmpty()
                || scope.hasPassWork(RenderPass.overlay);
        boolean hasText = !scope.texts.isEmpty() || !scope.scaledTexts.isEmpty() || scope.hasPassWork(RenderPass.text);
        boolean hasPost = scope.hasPassWork(RenderPass.postDecorator);
        if (hasOverlay) {
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(0.0f, 0.0f, 200.0f);
            try {
                for (int i = 0; i < scope.overlayFills.size(); i++) {
                    FillCmd f = scope.overlayFills.get(i);
                    graphics.fill(f.x(), f.y(), f.x() + f.width(), f.y() + f.height(), f.argb());
                }
                flushGraphicsTextures(graphics, scope.overlayTextures);
                graphics.flush();
                if (scope.hasPassWork(RenderPass.overlay) && font != null) {
                    MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
                    try {
                        RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, null, font, partialTick, nowMillis, tint);
                        scope.flushPass(RenderPass.overlay, ctx);
                        multiBuf.endBatch(false);
                    } finally {
                        multiBuf.release();
                    }
                }
            } finally {
                pose.popPose();
            }
        }
        if (hasText && font != null) {
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(0.0f, 0.0f, 210.0f);
            MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
            try {
                RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, null, font, partialTick, nowMillis, tint);
                emitTexts(pose.last().pose(), font, multiBuf, tint, scope, counter);
                scope.flushPass(RenderPass.text, ctx);
                multiBuf.endBatch(false);
            } finally {
                multiBuf.release();
                pose.popPose();
            }
        }
        if (hasPost && font != null) {
            MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
            try {
                RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, null, font, partialTick, nowMillis, tint);
                scope.flushPass(RenderPass.postDecorator, ctx);
                multiBuf.endBatch(false);
                graphics.flush();
            } finally {
                multiBuf.release();
            }
        }
    }

    private void flushLayeredPasses(
        GuiGraphics graphics,
        @Nullable SceneCanvas canvas,
        @Nullable Font font,
        int tint,
        Scope scope,
        float partialTick,
        boolean hasAtlas,
        boolean hasFlat,
        boolean hasLit,
        boolean hasCustom,
        FlushCounter counter
    ) {
        RenderSystem.enableDepthTest();
        MultiTypeBatchBufferSource multiBuf = MultiTypeBatchBufferSource.acquire();
        try {
            Font safeFont = font != null ? font : Objects.requireNonNull(defaultFont());
            RenderContextImpl ctx = new RenderContextImpl(graphics, multiBuf, canvas, safeFont, partialTick, nowMillis, tint);
            if (hasAtlas) {
                flushAtlasSprites(graphics, tint, scope, counter);
                if (scope.hasPassWork(RenderPass.atlasSprite)) {
                    scope.flushPass(RenderPass.atlasSprite, ctx);
                    multiBuf.endBatch(true);
                }
            }
            if (hasFlat) {
                Lighting.setupForFlatItems();
                scope.flushPass(RenderPass.flatModel, ctx);
                multiBuf.endBatch(true);
            }
            if (hasLit) {
                Lighting.setupFor3DItems();
                scope.flushPass(RenderPass.litModel, ctx);
                multiBuf.endBatch(true);
            }
            if (hasCustom) {
                Lighting.setupFor3DItems();
                scope.flushPass(RenderPass.customModel, ctx);
                multiBuf.endBatch(true);
                graphics.flush();
            }
        } finally {
            Lighting.setupForFlatItems();
            multiBuf.release();
        }
    }

    private static void flushAtlasSprites(GuiGraphics graphics, int inheritedTint, Scope scope, FlushCounter counter) {
        List<AtlasSpriteCmd> sprites = scope.atlasSprites;
        if (sprites.isEmpty()) {
            return;
        }
        Matrix4f matrix = graphics.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);

        if (scope.singleAtlas) {
            ResourceLocation atlas = Objects.requireNonNull(scope.firstAtlas);
            drawAtlasBatch(atlas, sprites, matrix, inheritedTint);
            counter.atlasBatches++;
            return;
        }
        Map<ResourceLocation, List<AtlasSpriteCmd>> grouped = new LinkedHashMap<>(4);
        for (int i = 0; i < sprites.size(); i++) {
            AtlasSpriteCmd cmd = sprites.get(i);
            grouped.computeIfAbsent(cmd.atlasLocation(), ignored -> new ArrayList<>(16)).add(cmd);
        }
        for (Map.Entry<ResourceLocation, List<AtlasSpriteCmd>> entry : grouped.entrySet()) {
            drawAtlasBatch(entry.getKey(), entry.getValue(), matrix, inheritedTint);
            counter.atlasBatches++;
        }
    }

    private static void drawAtlasBatch(
        ResourceLocation atlas,
        List<AtlasSpriteCmd> cmds,
        Matrix4f matrix,
        int inheritedTint
    ) {
        RenderSystem.setShaderTexture(0, atlas);
        BufferBuilder buffer = Tesselator.getInstance()
                .begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        for (int i = 0; i < cmds.size(); i++) {
            AtlasSpriteCmd cmd = cmds.get(i);
            int argb = RenderOptions.multiplyColor(cmd.argb(), inheritedTint);
            float a = ((argb >>> 24) & 0xFF) / 255.0f;
            float r = ((argb >>> 16) & 0xFF) / 255.0f;
            float g = ((argb >>> 8) & 0xFF) / 255.0f;
            float b = (argb & 0xFF) / 255.0f;
            TextureAtlasSprite sprite = cmd.sprite();
            float u0 = sprite.getU0();
            float u1 = sprite.getU1();
            float v0 = sprite.getV0();
            float v1 = sprite.getV1();
            float x0 = cmd.x();
            float y0 = cmd.y();
            float x1 = x0 + cmd.width();
            float y1 = y0 + cmd.height();
            float z = cmd.zOffset();
            buffer.addVertex(matrix, x0, y0, z).setColor(r, g, b, a).setUv(u0, v0);
            buffer.addVertex(matrix, x0, y1, z).setColor(r, g, b, a).setUv(u0, v1);
            buffer.addVertex(matrix, x1, y1, z).setColor(r, g, b, a).setUv(u1, v1);
            buffer.addVertex(matrix, x1, y0, z).setColor(r, g, b, a).setUv(u1, v0);
        }
        try (MeshData mesh = buffer.build()) {
            if (mesh != null) {
                BufferUploader.drawWithShader(mesh);
            }
        }
    }

    private void emitTexts(
        Matrix4f baseMatrix,
        Font defaultFont,
        MultiTypeBatchBufferSource multiBuf,
        int tint,
        Scope scope,
        FlushCounter counter
    ) {
        List<TextCmd> textList = scope.texts;
        for (int i = 0; i < textList.size(); i++) {
            TextCmd cmd = textList.get(i);
            int color = RenderOptions.multiplyColor(cmd.color(), tint);
            if (((color >>> 24) & 0xFF) < textAlphaFloor) {
                continue;
            }
            Font font = cmd.font() != null ? cmd.font() : defaultFont;
            if (cmd.plain() != null) {
                font.drawInBatch(
                    cmd.plain(),
                    cmd.x(),
                    cmd.y(),
                    color,
                    cmd.dropShadow(),
                    baseMatrix,
                    multiBuf,
                    Font.DisplayMode.NORMAL,
                    0,
                    LightTexture.FULL_BRIGHT
                );
                counter.textDraws++;
            } else if (cmd.seq() != null) {
                font.drawInBatch(
                    cmd.seq(),
                    cmd.x(),
                    cmd.y(),
                    color,
                    cmd.dropShadow(),
                    baseMatrix,
                    multiBuf,
                    Font.DisplayMode.NORMAL,
                    0,
                    LightTexture.FULL_BRIGHT
                );
                counter.textDraws++;
            }
        }

        List<ScaledTextCmd> scaledList = scope.scaledTexts;
        for (int i = 0; i < scaledList.size(); i++) {
            ScaledTextCmd cmd = scaledList.get(i);
            Font font = cmd.font() != null ? cmd.font() : defaultFont;
            scratchMatrix.set(baseMatrix)
                    .translate(cmd.tx(), cmd.ty(), 0.0f)
                    .scale(cmd.scale(), cmd.scale(), 1.0f);
            if (cmd.haloColor() != 0) {
                int halo = RenderOptions.multiplyColor(cmd.haloColor(), tint);
                if (((halo >>> 24) & 0xFF) >= textAlphaFloor) {
                    font.drawInBatch(cmd.text(), -1, 0, halo, false, scratchMatrix, multiBuf, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                    font.drawInBatch(cmd.text(), 1, 0, halo, false, scratchMatrix, multiBuf, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                    font.drawInBatch(cmd.text(), 0, -1, halo, false, scratchMatrix, multiBuf, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                    font.drawInBatch(cmd.text(), 0, 1, halo, false, scratchMatrix, multiBuf, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                }
            }
            int ink = RenderOptions.multiplyColor(cmd.color(), tint);
            if (((ink >>> 24) & 0xFF) >= textAlphaFloor) {
                font.drawInBatch(
                    cmd.text(),
                    0,
                    0,
                    ink,
                    cmd.dropShadow(),
                    scratchMatrix,
                    multiBuf,
                    Font.DisplayMode.NORMAL,
                    0,
                    LightTexture.FULL_BRIGHT
                );
                counter.textDraws++;
            }
        }
    }

    private static void flushCanvasTextures(SceneCanvas canvas, List<TextureCmd> texList) {
        if (texList.isEmpty()) {
            return;
        }
        int prevTint = canvas.currentColor();
        int appliedTint = prevTint;
        try {
            for (int i = 0; i < texList.size(); i++) {
                TextureCmd cmd = texList.get(i);
                int targetTint = SceneCanvas.multiplyColor(cmd.tintColor(), prevTint);
                if (targetTint != appliedTint) {
                    canvas.color(targetTint);
                    appliedTint = targetTint;
                }
                canvas.texture(cmd.texture(), cmd.x(), cmd.y(), cmd.width(), cmd.height());
            }
        } finally {
            if (appliedTint != prevTint) {
                canvas.color(prevTint);
            }
        }
    }

    private static void flushGraphicsTextures(GuiGraphics graphics, List<TextureCmd> texList) {
        if (texList.isEmpty()) {
            return;
        }
        for (int i = 0; i < texList.size(); i++) {
            TextureCmd cmd = texList.get(i);
            int c = cmd.tintColor();
            if (c != 0xFFFFFFFF) {
                float a = ((c >>> 24) & 0xFF) / 255.0f;
                float r = ((c >>> 16) & 0xFF) / 255.0f;
                float g = ((c >>> 8) & 0xFF) / 255.0f;
                float b = (c & 0xFF) / 255.0f;
                RenderSystem.enableBlend();
                RenderSystem.setShaderColor(r, g, b, a);
                cmd.texture().render(graphics, cmd.x(), cmd.y(), cmd.width(), cmd.height());
                RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            } else {
                cmd.texture().render(graphics, cmd.x(), cmd.y(), cmd.width(), cmd.height());
            }
        }
    }

    private static @Nullable Font defaultFont() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.font;
    }

    private static int currentShaderTint() {
        float[] sc = RenderSystem.getShaderColor();
        if (sc.length < 4) {
            return 0xFFFFFFFF;
        }
        int r = Math.max(0, Math.min(255, Math.round(sc[0] * 255.0f)));
        int g = Math.max(0, Math.min(255, Math.round(sc[1] * 255.0f)));
        int b = Math.max(0, Math.min(255, Math.round(sc[2] * 255.0f)));
        int a = Math.max(0, Math.min(255, Math.round(sc[3] * 255.0f)));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    //endregion

    //region records & internal scope state

    public record RenderBatchStats(int submittedItems, int scopesFlushed, int atlasBatches, int textDraws) {
        public static final RenderBatchStats empty = new RenderBatchStats(0, 0, 0, 0);
    }

    private static final class FlushCounter {
        int scopes;
        int atlasBatches;
        int textDraws;

        RenderBatchStats toStats(int submitted) {
            return new RenderBatchStats(submitted, scopes, atlasBatches, textDraws);
        }
    }

    private record FillCmd(int x, int y, int width, int height, int argb) {}

    private record TextureCmd(VisualTexture texture, int x, int y, int width, int height, int tintColor) {}

    private record AtlasSpriteCmd(
        ResourceLocation atlasLocation,
        TextureAtlasSprite sprite,
        int x,
        int y,
        int width,
        int height,
        int argb,
        float zOffset
    ) {}

    private record TextCmd(
        @Nullable String plain,
        @Nullable FormattedCharSequence seq,
        int x,
        int y,
        int color,
        boolean dropShadow,
        @Nullable Font font
    ) {}

    private record ScaledTextCmd(
        String text,
        float tx,
        float ty,
        float scale,
        int color,
        boolean dropShadow,
        int haloColor,
        @Nullable Font font
    ) {}

    private static final class Contribution<S> {
        final BatchPassKey<S> key;
        final S state;
        boolean active;

        Contribution(BatchPassKey<S> key, S state) {
            this.key = key;
            this.state = state;
        }

        void flush(BatchRenderContext context) {
            key.flush(context, state);
        }

        void reset() {
            if (active) {
                key.reset(state);
                active = false;
            }
        }
    }

    private static final class RenderContextImpl implements BatchRenderContext {
        private final GuiGraphics graphics;
        private final MultiTypeBatchBufferSource bufferSource;
        private final @Nullable SceneCanvas canvas;
        private final Font font;
        private final float partialTick;
        private final long nowMillis;
        private final int tintColor;

        RenderContextImpl(
            GuiGraphics graphics,
            MultiTypeBatchBufferSource bufferSource,
            @Nullable SceneCanvas canvas,
            Font font,
            float partialTick,
            long nowMillis,
            int tintColor
        ) {
            this.graphics = graphics;
            this.bufferSource = bufferSource;
            this.canvas = canvas;
            this.font = font;
            this.partialTick = partialTick;
            this.nowMillis = nowMillis;
            this.tintColor = tintColor;
        }

        @Override
        public GuiGraphics graphics() {
            return graphics;
        }

        @Override
        public MultiBufferSource bufferSource() {
            return bufferSource;
        }

        @Override
        public @Nullable SceneCanvas canvas() {
            return canvas;
        }

        @Override
        public Font font() {
            return font;
        }

        @Override
        public float partialTick() {
            return partialTick;
        }

        @Override
        public long nowMillis() {
            return nowMillis;
        }

        @Override
        public int tintColor() {
            return tintColor;
        }

        @Override
        public void flushBuffers(boolean depthTested) {
            bufferSource.endBatch(depthTested);
        }
    }

    private static final class Scope {
        final int clipX;
        final int clipY;
        final int clipW;
        final int clipH;
        final boolean clipped;

        final List<Runnable> underlayChrome = new ArrayList<>(2);
        final List<FillCmd> underlayFills = new ArrayList<>(8);
        final List<TextureCmd> underlayTextures = new ArrayList<>(32);
        final List<AtlasSpriteCmd> atlasSprites = new ArrayList<>(16);
        final List<FillCmd> overlayFills = new ArrayList<>(8);
        final List<TextureCmd> overlayTextures = new ArrayList<>(4);
        final List<TextCmd> texts = new ArrayList<>(128);
        final List<ScaledTextCmd> scaledTexts = new ArrayList<>(64);

        @Nullable
        ResourceLocation firstAtlas;
        boolean singleAtlas = true;

        final Map<BatchPassKey<?>, Contribution<?>> contributionPool = new HashMap<>(8);
        @SuppressWarnings("unchecked")
        final @Nullable List<Contribution<?>>[] activeContributions = (List<Contribution<?>>[]) new List<?>[passCount];
        @SuppressWarnings("unchecked")
        final @Nullable List<Consumer<BatchRenderContext>>[] customCallbacks = (List<Consumer<BatchRenderContext>>[]) new List<?>[passCount];
        int activePassMask;

        Scope(int clipX, int clipY, int clipW, int clipH, boolean clipped) {
            this.clipX = clipX;
            this.clipY = clipY;
            this.clipW = clipW;
            this.clipH = clipH;
            this.clipped = clipped;
        }

        void addAtlasSprite(AtlasSpriteCmd cmd) {
            if (atlasSprites.isEmpty()) {
                firstAtlas = cmd.atlasLocation();
                singleAtlas = true;
            } else if (singleAtlas && !cmd.atlasLocation().equals(firstAtlas)) {
                singleAtlas = false;
            }
            atlasSprites.add(cmd);
        }

        @SuppressWarnings("unchecked")
        <S> S stateFor(BatchPassKey<S> key) {
            Contribution<S> contrib = (Contribution<S>) contributionPool.get(key);
            if (contrib == null) {
                contrib = new Contribution<>(key, key.createState());
                contributionPool.put(key, contrib);
            }
            if (!contrib.active) {
                contrib.active = true;
                int ord = key.pass().ordinal();
                List<Contribution<?>> list = activeContributions[ord];
                if (list == null) {
                    list = new ArrayList<>(4);
                    activeContributions[ord] = list;
                }
                list.add(contrib);
                activePassMask |= (1 << ord);
            }
            return contrib.state;
        }

        void addCustom(RenderPass pass, Consumer<BatchRenderContext> draw) {
            int ord = pass.ordinal();
            List<Consumer<BatchRenderContext>> list = customCallbacks[ord];
            if (list == null) {
                list = new ArrayList<>(4);
                customCallbacks[ord] = list;
            }
            list.add(draw);
            activePassMask |= (1 << ord);
        }

        boolean hasPassWork(RenderPass pass) {
            return (activePassMask & (1 << pass.ordinal())) != 0;
        }

        void flushPass(RenderPass pass, BatchRenderContext ctx) {
            int ord = pass.ordinal();
            List<Contribution<?>> contribs = activeContributions[ord];
            if (contribs != null) {
                for (int i = 0; i < contribs.size(); i++) {
                    contribs.get(i).flush(ctx);
                }
            }
            List<Consumer<BatchRenderContext>> callbacks = customCallbacks[ord];
            if (callbacks != null) {
                for (int i = 0; i < callbacks.size(); i++) {
                    callbacks.get(i).accept(ctx);
                }
            }
        }

        int fillCount() {
            return underlayFills.size() + overlayFills.size();
        }

        int textureCount() {
            return underlayTextures.size() + overlayTextures.size();
        }

        int textCount() {
            return texts.size() + scaledTexts.size();
        }

        boolean isEmpty() {
            return activePassMask == 0
                    && underlayChrome.isEmpty()
                    && underlayFills.isEmpty()
                    && underlayTextures.isEmpty()
                    && atlasSprites.isEmpty()
                    && overlayFills.isEmpty()
                    && overlayTextures.isEmpty()
                    && texts.isEmpty()
                    && scaledTexts.isEmpty();
        }

        void reset() {
            underlayChrome.clear();
            underlayFills.clear();
            underlayTextures.clear();
            atlasSprites.clear();
            firstAtlas = null;
            singleAtlas = true;
            overlayFills.clear();
            overlayTextures.clear();
            texts.clear();
            scaledTexts.clear();
            if (activePassMask != 0) {
                for (int ord = 0; ord < passCount; ord++) {
                    if ((activePassMask & (1 << ord)) == 0) {
                        continue;
                    }
                    List<Contribution<?>> contribs = activeContributions[ord];
                    if (contribs != null) {
                        for (int i = 0; i < contribs.size(); i++) {
                            contribs.get(i).reset();
                        }
                        contribs.clear();
                    }
                    List<Consumer<BatchRenderContext>> callbacks = customCallbacks[ord];
                    if (callbacks != null) {
                        callbacks.clear();
                    }
                }
                activePassMask = 0;
            }
        }
    }

    //endregion
}
