package dev.vfyjxf.cirrus.api.content.render;

import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.recipe.content.DurabilityContentVisual;
import dev.vfyjxf.cirrus.ui.OreUiTextures;
import net.minecraft.client.gui.GuiGraphics;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ContentRenderBatchTest {

    @Test
    void renderOptionsPresetsAndMutatorsPreservePrecedenceAndFastPaths() {
        assertTrue(RenderOptions.baseOnly.drawBase());
        assertFalse(RenderOptions.baseOnly.hasAnyDecoration());
        assertTrue(RenderOptions.decorated.hasAnyDecoration());
        assertSame(RenderOptions.decorated, RenderOptions.defaults);
        assertTrue(RenderOptions.countOnly.drawCount());
        assertFalse(RenderOptions.countOnly.drawOverlay());
        assertFalse(RenderOptions.overlayOnly.drawBase());
        assertTrue(RenderOptions.overlayOnly.drawOverlay());

        assertSame(RenderOptions.baseOnly, RenderOptions.decorated.withoutDecorations());
        RenderOptions tinted = RenderOptions.decorated.withTint(0x80FFCCAA).withZOffset(12.0f).withVisualIndex(3);
        RenderOptions stripped = tinted.withoutDecorations();
        assertFalse(stripped.hasAnyDecoration());
        assertEquals(0x80FFCCAA, stripped.tintColor());
        assertEquals(12.0f, stripped.zOffset());
        assertEquals(3, stripped.visualIndex());

        RenderOptions withOverride = RenderOptions.decorated.withCountLabel("MAX");
        assertEquals("MAX", withOverride.resolveCountLabel(64L, amt -> amt + "x"));
        RenderOptions suppressed = RenderOptions.decorated.withCountLabel("");
        assertFalse(suppressed.drawCount());
        assertEquals("", suppressed.resolveCountLabel(64L, amt -> amt + "x"));

        RenderOptions withFormatter = RenderOptions.baseOnly.withCountFormatter(amt -> amt + "mB");
        assertTrue(withFormatter.drawCount());
        assertEquals("250mB", withFormatter.resolveCountLabel(250L, amt -> "fallback"));
        assertEquals("fallback", RenderOptions.decorated.resolveCountLabel(250L, amt -> "fallback"));

        assertEquals(0xCC804020, RenderOptions.multiplyColor(0xCC804020, 0xFFFFFFFF));
        assertEquals(0x80804020, RenderOptions.multiplyColor(0xFF804020, 0x80FFFFFF));

        RenderOptions built = RenderOptions.builder()
                .baseOnly()
                .countLabel("7")
                .alpha(0.5f)
                .zOffset(4.0f)
                .fastFlatModels(false)
                .visualIndex(2)
                .build();
        assertTrue(built.drawBase());
        assertTrue(built.drawCount());
        assertFalse(built.drawOverlay());
        assertEquals("7", built.countLabelOverride());
        assertEquals(0x80FFFFFF, built.tintColor());
        assertEquals(4.0f, built.zOffset());
        assertFalse(built.fastFlatModels());
        assertEquals(2, built.visualIndex());
    }

    @Test
    void typedBatchPassKeysPoolStateResetLazilyAndIsolateClippedScopes() {
        AtomicInteger created = new AtomicInteger();
        AtomicInteger resets = new AtomicInteger();
        BatchPassKey<List<String>> key = new BatchPassKey<>() {
            @Override
            public RenderPass pass() {
                return RenderPass.overlay;
            }

            @Override
            public List<String> createState() {
                created.incrementAndGet();
                return new ArrayList<>();
            }

            @Override
            public void flush(BatchRenderContext context, List<String> state) {}

            @Override
            public void reset(List<String> state) {
                resets.incrementAndGet();
                state.clear();
            }
        };

        ContentRenderBatch batch = ContentRenderBatch.create(5_000L);
        assertEquals(5_000L, batch.nowMillis());
        assertTrue(batch.isEmpty());

        List<String> rootState = batch.stateFor(key);
        rootState.add("root-a");
        assertSame(rootState, batch.stateFor(key));
        assertEquals(1, created.get());
        assertFalse(batch.isEmpty());

        AtomicReference<List<String>> clippedRef = new AtomicReference<>();
        batch.withClip(10, 20, 80, 40, () -> {
            assertTrue(batch.isInsideClip());
            List<String> childState = batch.stateFor(key);
            clippedRef.set(childState);
            childState.add("clip-a");
        });
        assertFalse(batch.isInsideClip());
        assertNotSame(rootState, clippedRef.get());
        assertEquals(2, created.get());
        assertEquals(1, batch.clippedScopeCount());

        batch.clear();
        assertTrue(batch.isEmpty());
        assertTrue(rootState.isEmpty());
        assertEquals(2, resets.get());
        assertEquals(0, batch.clippedScopeCount());

        // Idle clear must not re-invoke reset on inactive pooled contributors.
        batch.clear();
        assertEquals(2, resets.get());

        // Subsequent frame reuses rootState with zero new state allocations.
        assertSame(rootState, batch.stateFor(key));
        assertEquals(2, created.get());
    }

    @Test
    void primitivesValidateAllowedPassesAndRespectAlphaFloor() {
        ContentRenderBatch batch = ContentRenderBatch.create();
        batch.fill(RenderPass.underlay, 0, 0, 16, 16, 0x00FFFFFF);
        assertTrue(batch.isEmpty(), "fully transparent fill should be dropped");

        batch.fill(RenderPass.underlay, 0, 0, 16, 16, 0x80FFFFFF);
        assertFalse(batch.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> batch.fill(RenderPass.flatModel, 0, 0, 8, 8, 0xFFFFFFFF));
        assertThrows(
            IllegalArgumentException.class,
            () -> batch.texture(RenderPass.text, OreUiTextures.Dark.card, 0, 0, 8, 8, 0xFFFFFFFF)
        );

        batch.text("visible", 4, 4, 0xFFFFFFFF, false);
        batch.text("below-floor", 4, 4, 0x03FFFFFF, false);
        batch.textScaled("scaled", 4.0f, 8.0f, 0.75f, 0xFFFFFFFF, false, 0xE6F1F5F9, null);
        assertEquals(2, batch.textCount());

        batch.clear();
        assertTrue(batch.isEmpty());
        assertEquals(0, batch.textCount());
    }

    @Test
    void durabilityVisualSubmitsUnderlayOverlayAndCostBadgesIntoSingleBatchWithoutFlush() {
        InputContent pickaxe = InputContent.fromStack(OfflineContentTypes.item("minecraft:diamond_pickaxe").stack());
        InputContent rawDurability = DurabilityContent.from(pickaxe, 4, 2L, 1.0f);
        assertTrue(rawDurability instanceof DurabilityContent);
        DurabilityContent durability = (DurabilityContent) rawDurability;

        ContentRenderBatch batch = ContentRenderBatch.create();
        DurabilityContentVisual.submitUnderlay(batch, durability, 10, 20, 16, 16, 0xFFFFFFFF);
        DurabilityContentVisual.submitOverlay(batch, durability, 10, 20, 16, 16, 0xFFFFFFFF);

        assertFalse(batch.isEmpty());
        assertEquals(2, batch.textCount(), "should record both -4 durability cost and x2 tool count");

        batch.clear();
        assertTrue(batch.isEmpty());
        assertEquals(0, batch.textCount());
    }

    @Test
    void staticConvenienceOverloadsReusePooledBatchAndHandleNullOrEmptyInputs() {
        AtomicInteger calls = new AtomicInteger();
        ContentRenderBatch.render((GuiGraphics) null, batch -> calls.incrementAndGet());
        assertEquals(0, calls.get(), "null surface must short-circuit before recording");

        ContentRenderBatch.renderStack((GuiGraphics) null, null, 0, 0, 16, 16);
        ContentRenderBatch.renderStackBase((GuiGraphics) null, null, 0, 0, 16, 16);
        ContentRenderBatch.renderRecipeContent((GuiGraphics) null, null, 0, 0, 16, 16);
        ContentRenderBatch.renderMachine((GuiGraphics) null, null, 0, 0, 16, 16);
        ContentRenderBatch.renderContent((GuiGraphics) null, null, 0, 0, 16, 16);
    }
}
