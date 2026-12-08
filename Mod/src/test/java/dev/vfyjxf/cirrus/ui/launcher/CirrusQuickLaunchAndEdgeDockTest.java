package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import net.minecraft.client.renderer.Rect2i;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CirrusQuickLaunchAndEdgeDockTest {

    @Test
    void holdStateChargesDecaysAndResetsOnTargetSwitch() {
        CirrusQuickLaunchHandler.HoldState state = new CirrusQuickLaunchHandler.HoldState(400L);
        assertEquals(0f, state.progress(), 1e-4f);

        assertFalse(state.advance(true, true, 100L));
        assertEquals(0.25f, state.progress(), 1e-3f);

        assertFalse(state.advance(false, true, 50L));
        assertTrue(state.progress() < 0.25f);

        assertFalse(state.advance(true, false, 100L));
        assertEquals(0f, state.progress(), 1e-4f);

        assertFalse(state.advance(true, true, 150L));
        assertFalse(state.advance(true, true, 150L));
        assertTrue(state.advance(true, true, 120L));
        assertEquals(1f, state.progress(), 1e-4f);
    }

    @Test
    void bottomLeftDockChainsAfterExistingWidgetsAndClearsBottomLedge() {
        Rect2i emptyDock = CirrusEdgeDockOverlay.resolveDockRect(640, 360, List.of(), List.of());
        assertEquals(CirrusEdgeDockOverlay.screenMargin, emptyDock.getX());
        assertEquals(360 - CirrusEdgeDockOverlay.dockHeight - CirrusEdgeDockOverlay.screenMargin, emptyDock.getY());

        // Chained right after guide book + Dark Mode button at bottom-left
        List<Rect2i> bottomLeftWidgets = List.of(
            new Rect2i(4, 336, 20, 20),
            new Rect2i(28, 336, 68, 20)
        );
        Rect2i chainedDock = CirrusEdgeDockOverlay.resolveDockRect(640, 360, bottomLeftWidgets, List.of());
        assertEquals(28 + 68 + CirrusEdgeDockOverlay.widgetGap, chainedDock.getX());
        assertEquals(CirrusEdgeDockOverlay.dockWidth, chainedDock.getWidth());
        assertEquals(CirrusEdgeDockOverlay.dockHeight, chainedDock.getHeight());

        Rect2i calc = CirrusEdgeDockOverlay.calculatorButtonRect(chainedDock);
        Rect2i exec = CirrusEdgeDockOverlay.executionButtonRect(chainedDock);
        assertEquals(calc.getY(), exec.getY());
        assertEquals(calc.getX() + calc.getWidth() + CirrusEdgeDockOverlay.buttonGap, exec.getX());
        // Bottom padding must leave clear space above the 2px ledge + 1px highlight + 1px outer border
        int dockBottom = chainedDock.getY() + chainedDock.getHeight();
        int buttonBottom = calc.getY() + calc.getHeight();
        assertTrue(dockBottom - buttonBottom >= CirrusEdgeDockOverlay.shellPadBottom);
        assertTrue(CirrusEdgeDockOverlay.contains(calc, calc.getX() + 1, calc.getY() + 1));
        assertFalse(CirrusEdgeDockOverlay.contains(calc, exec.getX() + 1, exec.getY() + 1));
    }

    @Test
    void lightModeSlotScrimAndTierColorsRemainHighContrast() {
        int scrim = OreUiSlotAmount.slotScrimColor(0.80f);
        assertTrue(luminance(scrim) < 40);

        CirrusPalette dark = CirrusPalette.obsidianBlueprint;
        CirrusPalette light = CirrusPalette.atelierStone;
        assertTrue(luminance(OreUiSlotAmount.tierColor(1_500L, dark)) > 170);
        assertTrue(luminance(OreUiSlotAmount.tierColor(2_000_000L, dark)) > 170);
        assertTrue(luminance(OreUiSlotAmount.tierColor(1_500L, light)) < 120);
        assertTrue(luminance(OreUiSlotAmount.tierColor(2_000_000L, light)) < 120);
        assertTrue(luminance(OreUiSlotAmount.overflowBadgeColor()) > 170);
    }

    @Test
    void executionOverlayBottomInsetClearsJeiButtonsAtLargeGuiScale() {
        UiViewportScale scale4x = UiViewportScale.resolve(UiDensityPolicy.adaptive(1.25f), 1920, 1080, 4.0);
        int bottomLogical = ExecutionOverlayLayout.resolvedJeiBottomInset(scale4x);
        double bottomVanillaPx = bottomLogical * scale4x.renderScale();
        assertTrue(bottomVanillaPx >= ExecutionOverlayLayout.jeiBottomButtonVanillaHeight + 4.0);
    }

    private static int luminance(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    @Test
    void bottomLeftDockAvoidsCenteredBottomSearchBarObstacle() {
        List<Rect2i> bottomLeftWidgets = List.of(new Rect2i(4, 336, 130, 20));
        List<Rect2i> centerSearchBar = List.of(new Rect2i(130, 336, 180, 20));
        Rect2i dock = CirrusEdgeDockOverlay.resolveDockRect(440, 360, bottomLeftWidgets, centerSearchBar);
        assertTrue(dock.getY() + dock.getHeight() <= 336 - CirrusEdgeDockOverlay.widgetGap);
    }

    @Test
    void autoPeekRespectsManualDismissUntilNewPlanStarts() {
        try {
            ExecutionOverlayOpenState.resetDismissedState();
            ExecutionOverlayOpenState.setOpen(false);

            // Auto-peek opens when active plan exists
            assertTrue(ExecutionOverlayOpenState.autoPeekIfEligible(true, true, 10L));
            assertTrue(ExecutionOverlayOpenState.open());

            // User manually dismisses plan version 10 -> stays closed for version 10
            ExecutionOverlayOpenState.setOpen(false, 10L);
            assertFalse(ExecutionOverlayOpenState.autoPeekIfEligible(true, true, 10L));
            assertFalse(ExecutionOverlayOpenState.open());

            // New plan version 11 arrives -> auto-peek opens again
            assertTrue(ExecutionOverlayOpenState.autoPeekIfEligible(true, true, 11L));
            assertTrue(ExecutionOverlayOpenState.open());

            // Disabled auto-peek never opens automatically
            ExecutionOverlayOpenState.setOpen(false);
            assertFalse(ExecutionOverlayOpenState.autoPeekIfEligible(false, true, 12L));
            assertFalse(ExecutionOverlayOpenState.open());
        } finally {
            ExecutionOverlayOpenState.resetDismissedState();
            ExecutionOverlayOpenState.setOpen(true);
        }
    }
}
