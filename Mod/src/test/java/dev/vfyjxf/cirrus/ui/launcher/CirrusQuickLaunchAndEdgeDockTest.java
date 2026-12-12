package dev.vfyjxf.cirrus.ui.launcher;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.UiDensityPolicy;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.inworld.space.OccupancyBitmap;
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
        Rect2i leftWidget = new Rect2i(4, 336, 130, 20);
        Rect2i centerSearch = new Rect2i(130, 336, 180, 20);
        Rect2i dock = CirrusEdgeDockOverlay.resolveDockRect(440, 360, List.of(leftWidget), List.of(centerSearch));
        assertFalse(rectsIntersect(dock, leftWidget));
        assertFalse(rectsIntersect(dock, centerSearch));
    }

    @Test
    void smallWindowWithRightJeiSearchBarKeepsExpandedDockUnderContainerWithoutFalseDodge() {
        // Mirrors Screenshot 1: small window (400x235 vanilla, ~930x546 logical at adaptive scale).
        // Crafting table sits above the bottom toolbar row; JEI search bar is on the RIGHT (not center).
        UiViewportScale scale = UiViewportScale.resolve(UiDensityPolicy.adaptive(1.25f), 2048, 1218, 5.0);
        int vanillaW = (int) Math.round(scale.logicalWidth() * scale.renderScale());
        int vanillaH = (int) Math.round(scale.logicalHeight() * scale.renderScale());
        OccupancyBitmap bitmap = new OccupancyBitmap(vanillaW, vanillaH, 4);

        // Crafting table GUI centered above the bottom toolbar (~35px above bottom)
        int guiW = 176;
        int guiH = 166;
        int guiLeft = (vanillaW - guiW) / 2;
        int guiTop = Math.max(8, vanillaH - guiH - 36);
        bitmap.mark(new Rect(guiLeft, guiTop, guiW, guiH));
        // Trash can sticking down on bottom-right of crafting table
        bitmap.mark(new Rect(guiLeft + guiW - 24, guiTop + guiH, 24, 20));
        // Bottom-left JEI + Dark Mode buttons
        bitmap.mark(new Rect(4, vanillaH - 24, 96, 20));
        // JEI search bar + wrench on the RIGHT (NOT centered!)
        bitmap.mark(new Rect(vanillaW - 106, vanillaH - 24, 102, 20));

        Rect2i darkModeLogical = new Rect2i(
            (int) Math.floor(scale.toLogicalX(48)),
            (int) Math.floor(scale.toLogicalY(vanillaH - 24)),
            (int) Math.ceil(scale.toLogicalX(100) - scale.toLogicalX(48)),
            (int) Math.ceil(scale.toLogicalY(vanillaH - 4) - scale.toLogicalY(vanillaH - 24))
        );
        Rect2i containerLogical = new Rect2i(
            (int) Math.floor(scale.toLogicalX(guiLeft)),
            (int) Math.floor(scale.toLogicalY(guiTop)),
            (int) Math.ceil(scale.toLogicalX(guiLeft + guiW) - scale.toLogicalX(guiLeft)),
            (int) Math.ceil(scale.toLogicalY(guiTop + guiH) - scale.toLogicalY(guiTop))
        );

        int bandTop = darkModeLogical.getY();
        int bandBottom = darkModeLogical.getY() + darkModeLogical.getHeight();
        List<Rect2i> rowStencil = CirrusEdgeDockOverlay.extractBandObstacles(bitmap, scale, bandTop, bandBottom);

        CirrusEdgeDockOverlay.DockLayout layout = CirrusEdgeDockOverlay.resolveDockLayout(
            scale.logicalWidth(),
            scale.logicalHeight(),
            List.of(darkModeLogical),
            List.of(),
            rowStencil,
            containerLogical
        );

        assertEquals(CirrusEdgeDockOverlay.DockMode.expanded, layout.mode());
        assertEquals(CirrusEdgeDockOverlay.dockWidth, layout.bounds().getWidth());
        // Must sit cleanly on the bottom row right after Dark Mode, never pushed up onto the container GUI
        assertEquals(darkModeLogical.getX() + darkModeLogical.getWidth() + CirrusEdgeDockOverlay.widgetGap, layout.bounds().getX());
        assertFalse(rectsIntersect(layout.bounds(), containerLogical));
        assertTrue(layout.bounds().getY() >= containerLogical.getY() + containerLogical.getHeight());
    }

    @Test
    void smallWindowWithCenteredJeiSearchBarCollapsesToCompactTriggerInBottomGap() {
        // Mirrors Screenshot 2: Dark Mode ends at x=235, JEI centered search bar starts at x=271 (36dp gap),
        // Crafting Table sits above at [273..650, 110..464], and bottom-right under JEI items is empty.
        Rect2i darkMode = new Rect2i(112, 492, 123, 46);
        Rect2i bookAndScroll = new Rect2i(4, 492, 100, 46);
        Rect2i jeiCenteredSearch = new Rect2i(271, 492, 379, 46);
        Rect2i containerRect = new Rect2i(273, 110, 377, 354);

        CirrusEdgeDockOverlay.DockLayout layout = CirrusEdgeDockOverlay.resolveDockLayout(
            930,
            546,
            List.of(bookAndScroll, darkMode),
            List.of(),
            List.of(bookAndScroll, darkMode, jeiCenteredSearch),
            containerRect
        );

        assertEquals(CirrusEdgeDockOverlay.DockMode.compact, layout.mode());
        assertEquals(CirrusEdgeDockOverlay.compactWidth, layout.bounds().getWidth());
        assertEquals(CirrusEdgeDockOverlay.compactHeight, layout.bounds().getHeight());
        // Fits right inside the [235..271] bottom gap without teleporting to bottom-right or overlapping container
        assertTrue(layout.bounds().getX() >= darkMode.getX() + darkMode.getWidth());
        assertTrue(layout.bounds().getX() + layout.bounds().getWidth() <= jeiCenteredSearch.getX());
        assertFalse(rectsIntersect(layout.bounds(), darkMode));
        assertFalse(rectsIntersect(layout.bounds(), jeiCenteredSearch));
        assertFalse(rectsIntersect(layout.bounds(), containerRect));
    }

    @Test
    void narrowBottomGapBetweenDarkModeAndCenteredJeiSearchCentersCompactButton() {
        // Mirrors Screenshot 3: narrow ~26dp gap between Dark Mode [112..238] and JEI centered search [264..640],
        // with cellSize=2 stencil extraction excluding Dark Mode's own exact widget bounds.
        Rect2i bookAndScroll = new Rect2i(4, 492, 100, 46);
        Rect2i darkMode = new Rect2i(112, 492, 126, 46);
        Rect2i jeiCenteredSearch = new Rect2i(264, 492, 376, 46);
        Rect2i containerRect = new Rect2i(264, 110, 376, 354);

        CirrusEdgeDockOverlay.DockLayout layout = CirrusEdgeDockOverlay.resolveDockLayout(
            930,
            546,
            List.of(bookAndScroll, darkMode),
            List.of(),
            List.of(bookAndScroll, jeiCenteredSearch),
            containerRect
        );

        assertEquals(CirrusEdgeDockOverlay.DockMode.compact, layout.mode());
        assertEquals(CirrusEdgeDockOverlay.compactWidth, layout.bounds().getWidth());
        // Must sit inside the bottom gap [238..264] rather than jumping above Book into the left strip!
        assertTrue(layout.bounds().getX() >= darkMode.getX() + darkMode.getWidth());
        assertTrue(layout.bounds().getX() + layout.bounds().getWidth() <= jeiCenteredSearch.getX());
        assertTrue(layout.bounds().getY() >= darkMode.getY());
        assertFalse(rectsIntersect(layout.bounds(), darkMode));
        assertFalse(rectsIntersect(layout.bounds(), jeiCenteredSearch));
        assertFalse(rectsIntersect(layout.bounds(), containerRect));
    }

    @Test
    void ultraTightBottomRowStacksCompactTriggerInLeftStripOutsideContainer() {
        // Zero horizontal gap between Dark Mode [4..150] and JEI centered search [152..340].
        // Container sits at [152..340, 40..220]. Compact button must stack in left strip [4..30] above Dark Mode.
        Rect2i darkMode = new Rect2i(4, 240, 146, 24);
        Rect2i jeiCenteredSearch = new Rect2i(152, 240, 188, 24);
        Rect2i containerRect = new Rect2i(152, 40, 188, 180);

        CirrusEdgeDockOverlay.DockLayout layout = CirrusEdgeDockOverlay.resolveDockLayout(
            480,
            270,
            List.of(darkMode),
            List.of(),
            List.of(darkMode, jeiCenteredSearch),
            containerRect
        );

        assertEquals(CirrusEdgeDockOverlay.DockMode.compact, layout.mode());
        assertEquals(CirrusEdgeDockOverlay.screenMargin, layout.bounds().getX());
        assertTrue(layout.bounds().getX() + layout.bounds().getWidth() <= containerRect.getX());
        assertTrue(layout.bounds().getY() + layout.bounds().getHeight() <= darkMode.getY() - CirrusEdgeDockOverlay.widgetGap);
        assertFalse(rectsIntersect(layout.bounds(), containerRect));
        assertFalse(rectsIntersect(layout.bounds(), darkMode));

        // ExecutionOverlayLayout must automatically clear the stacked compact dock in the left strip
        var clearance = ExecutionOverlayLayout.resolveVerticalClearance(
            270,
            6,
            136,
            6,
            34,
            List.of(darkMode, layout.bounds())
        );
        assertTrue(270 - clearance.bottomInset() <= layout.bounds().getY());
    }

    @Test
    void compactHoverMenuPositionsAboveTriggerWithForgivingBridgeAndClampsToViewport() {
        Rect2i trigger = new Rect2i(240, 500, CirrusEdgeDockOverlay.compactWidth, CirrusEdgeDockOverlay.compactHeight);
        Rect2i menu = CirrusEdgeDockOverlay.resolveCompactMenuRect(trigger, 930, 546, 128);

        assertTrue(menu.getY() + menu.getHeight() <= trigger.getY() - CirrusEdgeDockOverlay.menuGap);
        assertEquals(128, menu.getWidth());
        assertEquals(CirrusEdgeDockOverlay.menuHeight, menu.getHeight());

        Rect2i calcItem = CirrusEdgeDockOverlay.compactMenuCalculatorRect(menu);
        Rect2i execItem = CirrusEdgeDockOverlay.compactMenuExecutionRect(menu);
        assertFalse(rectsIntersect(calcItem, execItem));
        assertTrue(CirrusEdgeDockOverlay.contains(menu, calcItem.getX() + 1, calcItem.getY() + 1));
        assertTrue(CirrusEdgeDockOverlay.contains(menu, execItem.getX() + 1, execItem.getY() + 1));

        // Hover zone includes trigger, menu, and the gap corridor between them
        assertTrue(CirrusEdgeDockOverlay.isPointInCompactMenuZone(trigger, menu, trigger.getX() + 10, trigger.getY() + 10));
        assertTrue(CirrusEdgeDockOverlay.isPointInCompactMenuZone(trigger, menu, trigger.getX() + 10, trigger.getY() - 1));
        assertTrue(CirrusEdgeDockOverlay.isPointInCompactMenuZone(trigger, menu, menu.getX() + 50, menu.getY() + 20));
        assertFalse(CirrusEdgeDockOverlay.isPointInCompactMenuZone(trigger, menu, 10, 10));

        // Near right edge: clamps horizontally inside viewport
        Rect2i rightTrigger = new Rect2i(450, 240, CirrusEdgeDockOverlay.compactWidth, CirrusEdgeDockOverlay.compactHeight);
        Rect2i rightMenu = CirrusEdgeDockOverlay.resolveCompactMenuRect(rightTrigger, 480, 270, 128);
        assertTrue(rightMenu.getX() + rightMenu.getWidth() <= 480 - CirrusEdgeDockOverlay.screenMargin);

        // Near top edge: flips cleanly below trigger
        Rect2i topTrigger = new Rect2i(4, 6, CirrusEdgeDockOverlay.compactWidth, CirrusEdgeDockOverlay.compactHeight);
        Rect2i flippedMenu = CirrusEdgeDockOverlay.resolveCompactMenuRect(topTrigger, 480, 270, 128);
        assertTrue(flippedMenu.getY() >= topTrigger.getY() + topTrigger.getHeight() + CirrusEdgeDockOverlay.menuGap);
    }

    private static boolean rectsIntersect(Rect2i a, Rect2i b) {
        return a.getX() < b.getX() + b.getWidth()
                && a.getX() + a.getWidth() > b.getX()
                && a.getY() < b.getY() + b.getHeight()
                && a.getY() + a.getHeight() > b.getY();
    }

    @Test
    void dockShiftsRightAndVerticallyAlignsWithJeiBottomLeftButtonFromStencil() {
        // JEI bottom-left bookmark button sits higher than raw screenMargin: y=[321, 351) (center 336)
        List<Rect2i> jeiStencil = List.of(
            new Rect2i(6, 321, 20, 30),
            new Rect2i(240, 321, 160, 30)
        );
        Rect2i dock = CirrusEdgeDockOverlay.resolveDockRect(640, 360, List.of(), List.of(), jeiStencil);

        assertEquals(26 + CirrusEdgeDockOverlay.widgetGap, dock.getX());
        int expectedAlignedY = 321 + Math.round((30 - CirrusEdgeDockOverlay.dockHeight) / 2.0f);
        assertEquals(expectedAlignedY, dock.getY());
        assertTrue(dock.getX() + dock.getWidth() <= 240 - CirrusEdgeDockOverlay.widgetGap);
    }

    @Test
    void dockShiftsLeftOrRightIntoNearestUnobstructedHorizontalGap() {
        // Case 1: left edge and JEI search bar are contiguous -> shifts RIGHT past JEI [122, 342)
        Rect2i shiftedRight = CirrusEdgeDockOverlay.resolveDockRect(
            640,
            360,
            List.of(new Rect2i(4, 336, 118, 20)),
            List.of(),
            List.of(new Rect2i(122, 334, 220, 20))
        );
        assertEquals(342 + CirrusEdgeDockOverlay.widgetGap, shiftedRight.getX());

        // Case 2: preferred position (x=124) collides with wide JEI obstacle [150, 380), while a
        // closer clean gap [44, 106) exists to the LEFT -> shifts LEFT into [55, 106).
        List<Rect2i> twoLeftWidgets = List.of(
            new Rect2i(4, 336, 36, 20),
            new Rect2i(110, 336, 10, 20)
        );
        Rect2i shiftedLeft = CirrusEdgeDockOverlay.resolveDockRect(
            640,
            360,
            twoLeftWidgets,
            List.of(),
            List.of(new Rect2i(150, 334, 230, 20))
        );
        assertEquals(110 - CirrusEdgeDockOverlay.widgetGap - CirrusEdgeDockOverlay.dockWidth, shiftedLeft.getX());
        assertTrue(shiftedLeft.getX() >= 40 + CirrusEdgeDockOverlay.widgetGap);
        assertTrue(shiftedLeft.getX() + shiftedLeft.getWidth() <= 110 - CirrusEdgeDockOverlay.widgetGap);
    }

    @Test
    void dockIgnoresUpperStencilObstaclesOutsideBottomBand() {
        // FTB top-left icons at y=[4, 24) must not displace the bottom-left dock
        List<Rect2i> upperOnly = List.of(new Rect2i(4, 4, 100, 20));
        Rect2i dock = CirrusEdgeDockOverlay.resolveDockRect(640, 360, List.of(), List.of(), upperOnly);

        assertEquals(CirrusEdgeDockOverlay.screenMargin, dock.getX());
        assertEquals(360 - CirrusEdgeDockOverlay.dockHeight - CirrusEdgeDockOverlay.screenMargin, dock.getY());
    }

    @Test
    void bottomBandBitmapExtractionPreservesJeiButtonsWithoutRightGridDistortion() {
        OccupancyBitmap bitmap = new OccupancyBitmap(640, 360, 4);
        // JEI bottom-left buttons
        bitmap.mark(new Rect(6, 334, 20, 20));
        bitmap.mark(new Rect(30, 334, 20, 20));
        // JEI right-side ingredient grid (should not distort bottom-left runs)
        for (int row = 0; row < 8; row++) {
            for (int col = 0; col < 8; col++) {
                bitmap.mark(new Rect(460 + col * 18, 20 + row * 18, 16, 16));
            }
        }
        UiViewportScale identity = UiViewportScale.identity(640, 360, 2.0);
        List<Rect2i> bottomRuns = CirrusEdgeDockOverlay.extractBottomBandObstacles(bitmap, identity);
        Rect2i dock = CirrusEdgeDockOverlay.resolveDockRect(640, 360, List.of(), List.of(), bottomRuns);

        assertTrue(dock.getX() >= 50 + CirrusEdgeDockOverlay.widgetGap);
        assertTrue(dock.getX() < 200);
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
            ExecutionOverlayOpenState.setOpen(false);
        }
    }

    @Test
    void dockMotionControllerWaitsForInitialStencilThenFadesInAndGlidesSmoothly() {
        var controller = new CirrusEdgeDockOverlay.DockMotionController();
        var fallbackLayout = new CirrusEdgeDockOverlay.DockLayout(
            CirrusEdgeDockOverlay.DockMode.expanded,
            new Rect2i(6, 332, CirrusEdgeDockOverlay.dockWidth, CirrusEdgeDockOverlay.dockHeight)
        );
        var settledLayout = new CirrusEdgeDockOverlay.DockLayout(
            CirrusEdgeDockOverlay.DockMode.expanded,
            new Rect2i(74, 326, CirrusEdgeDockOverlay.dockWidth, CirrusEdgeDockOverlay.dockHeight)
        );
        long t0 = 1_000_000_000L;

        // Frame 0 & 1 without stencil data: stay hidden so dock never flashes at wrong fallback spot.
        var frame0 = controller.step(fallbackLayout, false, t0, false);
        assertFalse(frame0.visible());
        var frame1 = controller.step(fallbackLayout, false, t0 + 32_000_000L, false);
        assertFalse(frame1.visible());

        // Stencil arrives at 40ms: dock reveals directly at settled X=74 (no jump from X=6!) and fades in.
        var reveal0 = controller.step(settledLayout, true, t0 + 40_000_000L, false);
        assertTrue(reveal0.visible());
        assertEquals(74, reveal0.bounds().getX());
        assertEquals(0f, reveal0.alpha(), 0.001f);

        var revealMid = controller.step(settledLayout, true, t0 + 95_000_000L, false);
        assertTrue(revealMid.alpha() > 0.3f && revealMid.alpha() < 1f);

        var revealFull = controller.step(settledLayout, true, t0 + 200_000_000L, false);
        assertEquals(1f, revealFull.alpha(), 0.001f);
        assertEquals(74, revealFull.bounds().getX());
        assertEquals(326, revealFull.bounds().getY());

        // Subsequent position change (e.g. JEI toggled): smoothly glides instead of teleporting in 1 frame.
        var movedLayout = new CirrusEdgeDockOverlay.DockLayout(
            CirrusEdgeDockOverlay.DockMode.expanded,
            new Rect2i(140, 326, CirrusEdgeDockOverlay.dockWidth, CirrusEdgeDockOverlay.dockHeight)
        );
        var glideMid = controller.step(movedLayout, true, t0 + 230_000_000L, false);
        assertTrue(
            glideMid.bounds().getX() > 74 && glideMid.bounds().getX() < 140,
            "dock must glide smoothly between 74 and 140, got " + glideMid.bounds().getX()
        );

        // After enough frames, converges cleanly to 140.
        var glideEnd = glideMid;
        for (int i = 1; i <= 20; i++) {
            glideEnd = controller.step(movedLayout, true, t0 + 230_000_000L + i * 25_000_000L, false);
        }
        assertEquals(140, glideEnd.bounds().getX());

        // Fallback safety: if GPU stencil never arrives, reveals after initialSettleTimeoutMs.
        controller.reset();
        assertFalse(controller.step(fallbackLayout, false, t0, false).visible());
        var fallbackReveal = controller.step(
            fallbackLayout,
            false,
            t0 + CirrusEdgeDockOverlay.DockMotionController.initialSettleTimeoutMs * 1_000_000L,
            true
        );
        assertTrue(fallbackReveal.visible());
        assertEquals(1f, fallbackReveal.alpha(), 0.001f);
        assertEquals(6, fallbackReveal.bounds().getX());
    }
}
