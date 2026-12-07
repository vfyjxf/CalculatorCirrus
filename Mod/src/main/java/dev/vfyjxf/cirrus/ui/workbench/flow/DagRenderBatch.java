package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Deferred multi-pass render batch for DAG cards and locator chrome, backed by the unified
 * {@link ContentRenderBatch} engine.
 *
 * <p>Allows callers to emit all 2D vector chrome directly into {@link SceneCanvas}'s colored quad
 * batch while buffering GUI icon textures, item/fluid/chemical stacks, machines, and text/count
 * overlays to flush in deterministic multi-pass order with zero mid-batch splits.
 */
public final class DagRenderBatch {

    private static final int lightHaloColor = 0xE6F1F5F9;

    private final ContentRenderBatch batch = new ContentRenderBatch();

    public ContentRenderBatch innerBatch() {
        return batch;
    }

    public void clear() {
        batch.clear();
    }

    public boolean isEmpty() {
        return batch.isEmpty();
    }

    public int textureCount() {
        return batch.textureCount();
    }

    public int clippedGroupCount() {
        return batch.clippedScopeCount();
    }

    public boolean isInsideClip() {
        return batch.isInsideClip();
    }

    public int stackCount() {
        return batch.submittedCount();
    }

    public int textCount() {
        return batch.textCount();
    }

    public void addTexture(
        @Nullable VisualTexture texture,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        batch.texture(RenderPass.underlay, texture, x, y, width, height, tintColor);
    }

    public void addStack(@Nullable ContentStack<?, ?> stack, int x, int y, int size) {
        // DAG cards & locator slots emit their own OreUI scaled counts via addScaledSlotAmount,
        // so submitting base-only avoids redundant vanilla decorate passes.
        batch.submitStackBase(stack, x, y, size, size);
    }

    public void addStack(@Nullable ContentStack<?, ?> stack, int x, int y, int size, RenderOptions options) {
        batch.submitStack(stack, x, y, size, size, options);
    }

    public void addRecipeContent(@Nullable RecipeContent content, int x, int y, int size, RenderOptions options) {
        batch.submitRecipeContent(content, x, y, size, size, options);
    }

    public void addMachine(@Nullable MachineEntry machine, int x, int y, int size) {
        batch.submitMachineBase(machine, x, y, size, size);
    }

    public void addText(@Nullable String text, int x, int y, int color, boolean dropShadow) {
        batch.text(text, x, y, color, dropShadow);
    }

    public void addText(@Nullable Component text, int x, int y, int color, boolean dropShadow) {
        batch.text(text, x, y, color, dropShadow);
    }

    public void addScaledSlotAmount(
        Font font,
        int slotX,
        int slotY,
        int slotSize,
        long amount,
        CirrusPalette palette
    ) {
        addScaledSlotAmount(font, slotX, slotY, slotSize, null, amount, palette);
    }

    public void addScaledSlotAmount(
        Font font,
        int slotX,
        int slotY,
        int slotSize,
        @Nullable ComponentStackKey resource,
        long amount,
        CirrusPalette palette
    ) {
        String text = OreUiSlotAmount.format(resource, amount);
        if (text.isEmpty() || slotSize < 12) {
            return;
        }
        int rawW = Math.max(1, font.width(text));
        int rawH = 8;
        float preferredScale = preferredSlotScale(slotSize, text.length());
        float maxW = Math.max(6f, slotSize - 2.5f);
        float scale = Math.max(0.48f, Math.min(preferredScale, maxW / rawW));
        float scaledW = rawW * scale;
        float scaledH = rawH * scale;
        float tx = slotX + slotSize - 1.5f - scaledW;
        float ty = slotY + slotSize - 1.5f - scaledH;
        int ink = OreUiSlotAmount.tierColor(resource, amount, palette);
        boolean dark = OreUiPaint.isDark(palette);
        batch.textScaled(text, tx, ty, scale, ink, dark, dark ? 0 : lightHaloColor, null);
    }

    public void addClippedChrome(Runnable draw) {
        batch.addClippedChrome(draw);
    }

    /**
     * Records a clipped sub-region (for rare scrollable slot grids or value strips) whose stacks,
     * chrome fallbacks, and text flush cleanly under {@code canvas.withClip} without breaking the
     * outer unclipped batch.
     */
    public void withDeferredClip(int clipX, int clipY, int clipW, int clipH, Runnable recorder) {
        batch.withClip(clipX, clipY, clipW, clipH, recorder);
    }

    /**
     * Flushes all buffered textures, stacks, text, scaled slot counts, and clipped sub-regions in
     * painter order, then clears the batch for reuse on the next frame.
     */
    public void flush(@Nullable SceneCanvas canvas) {
        batch.flush(canvas, 0.0f);
    }

    private static float preferredSlotScale(int slotSize, int len) {
        if (slotSize <= 14) {
            return len <= 2 ? 0.62f : 0.52f;
        }
        if (slotSize <= 18) {
            if (len <= 2) {
                return 0.78f;
            }
            return len == 3 ? 0.66f : 0.58f;
        }
        if (len <= 2) {
            return 0.86f;
        }
        return len == 3 ? 0.74f : 0.64f;
    }
}
