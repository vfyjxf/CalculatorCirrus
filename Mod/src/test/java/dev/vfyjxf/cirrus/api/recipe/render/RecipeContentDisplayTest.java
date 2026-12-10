package dev.vfyjxf.cirrus.api.recipe.render;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.paint.RecipeDisplayRenderer;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeContentDisplayTest {

    @Test
    void synchronizedVisualIndexKeepsIdenticalTagSlotsInLockstep() {
        ResourceLocation planksTag = ResourceLocation.fromNamespaceAndPath("minecraft", "planks");
        RecipeDisplaySlot slotA = new RecipeDisplaySlot(
            0, 0, 0, RecipeDisplaySlot.SlotRole.input, null, planksTag, 8, 1L
        );
        RecipeDisplaySlot slotB = new RecipeDisplaySlot(
            3, 0, 1, RecipeDisplaySlot.SlotRole.input, null, planksTag, 8, 1L
        );

        for (long t : new long[]{0L, 500L, 1000L, 2500L, 7999L, 8000L, 15432L}) {
            assertEquals(slotA.currentVisualIndex(t), slotB.currentVisualIndex(t));
            assertEquals(slotA.candidateProgressLabel(t), slotB.candidateProgressLabel(t));
        }
        assertEquals(0, slotA.currentVisualIndex(0L));
        assertEquals(1, slotA.currentVisualIndex(1000L));
        assertEquals(0, slotA.currentVisualIndex(8000L));
        assertEquals("#minecraft:planks", slotA.tagDisplayLabel());
        assertEquals("2/8", slotA.candidateProgressLabel(1000L));
    }

    @Test
    void resolverHonorsProviderPriorityAndFallsBackWhenProviderThrowsOrReturnsNull() {
        RecipeDisplayLayout customLayout = new RecipeDisplayLayout(
            RecipeDisplayLayout.DisplaySource.jei,
            3,
            3,
            true,
            List.of(RecipeDisplaySlot.empty(0, 0, 0, RecipeDisplaySlot.SlotRole.input)),
            List.of(),
            List.of(),
            "mock-jei-drawable"
        );
        RecipeDisplayResolver.Provider failingHigh = req -> {
            throw new IllegalStateException("simulated JEI unavailable");
        };
        RecipeDisplayResolver.Provider workingMid = req -> customLayout;

        RecipeDisplayResolver.registerProvider(200, failingHigh);
        RecipeDisplayResolver.registerProvider(150, workingMid);
        try {
            RecipeDisplayLayout resolved = RecipeContentDisplay.resolve(null);
            assertEquals(RecipeDisplayLayout.DisplaySource.jei, resolved.source());
            assertTrue(resolved.hasNativeDrawable());
            assertEquals("mock-jei-drawable", resolved.nativeDrawable());
        } finally {
            RecipeDisplayResolver.unregisterProvider(failingHigh);
            RecipeDisplayResolver.unregisterProvider(workingMid);
        }

        // After unregistering, empty request returns empty fallback cleanly
        RecipeDisplayLayout empty = RecipeContentDisplay.resolve(null);
        assertTrue(empty.isEmpty());
        assertNull(empty.nativeDrawable());
    }

    @Test
    void slotAmountColorsUseScheme6DualAdaptiveInks() {
        assertEquals(0xFFF8FAFC, OreUiSlotAmount.tierColor(4L, CirrusPalette.obsidianBlueprint));
        assertEquals(0xFFF5C451, OreUiSlotAmount.tierColor(1_500L, CirrusPalette.obsidianBlueprint));
        assertEquals(0xFF60C5F1, OreUiSlotAmount.tierColor(2_000_000L, CirrusPalette.obsidianBlueprint));
        assertEquals(0xFF5EE6A0, OreUiSlotAmount.readyCountColor(CirrusPalette.obsidianBlueprint));
        assertEquals(0xFFF87171, OreUiSlotAmount.missingCountColor(CirrusPalette.obsidianBlueprint));

        assertEquals(0xFF1E293B, OreUiSlotAmount.tierColor(4L, CirrusPalette.atelierStone));
        assertEquals(0xFFB45309, OreUiSlotAmount.tierColor(1_500L, CirrusPalette.atelierStone));
        assertEquals(0xFF0369A1, OreUiSlotAmount.tierColor(2_000_000L, CirrusPalette.atelierStone));
        assertEquals(0xFF15803D, OreUiSlotAmount.readyCountColor(CirrusPalette.atelierStone));
        assertEquals(0xFFDC2626, OreUiSlotAmount.missingCountColor(CirrusPalette.atelierStone));
    }

    @Test
    void candidateTooltipAttachesTagBlockAndOmitsGridWhenSingleCandidate() {
        OreUiRichTooltip tip = RecipeDisplayRenderer.buildCandidateTooltip(
            null,
            List.of(),
            0,
            "#minecraft:logs",
            2L,
            "INPUT",
            OreUiRichTooltip.Tone.accent,
            "Oak Log",
            null,
            null
        );
        assertEquals(false, tip.hasInteractiveGrid());
        assertTrue(tip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.TextLine));
        assertTrue(tip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.KeyValue));
    }
}
