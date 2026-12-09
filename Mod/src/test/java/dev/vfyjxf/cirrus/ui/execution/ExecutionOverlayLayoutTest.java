package dev.vfyjxf.cirrus.ui.execution;

import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.inworld.space.OccupancyBitmap;
import net.minecraft.client.renderer.Rect2i;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionOverlayLayoutTest {

    @Test
    void jeiPanelMirrorsBookmarkOverlayAreaAndLeavesBottomControlSpace() {
        Rect2i bounds = ExecutionOverlayLayout.panelBoundsForStrip(640, 360, 232, true, 220, 172, 280);

        assertEquals(6, bounds.getX());
        assertEquals(6, bounds.getY());
        assertEquals(220, bounds.getWidth());
        assertEquals(320, bounds.getHeight());
        assertEquals(326, bounds.getY() + bounds.getHeight());
    }

    @Test
    void jeiPanelNeverSpillsPastContainerGuiLeftOnNarrowStrip() {
        Rect2i bounds = ExecutionOverlayLayout.panelBoundsForStrip(427, 240, 125, true, 113, 172, 280);

        assertEquals(6, bounds.getX());
        assertEquals(113, bounds.getWidth());
        assertTrue(bounds.getX() + bounds.getWidth() <= 125 - ExecutionOverlayLayout.jeiRightGap);
    }

    @Test
    void jeiExclusionBoundsClaimFullBookmarkStripAboveBottomButtons() {
        Rect2i panel = new Rect2i(6, 6, 220, 326);
        Rect2i exclusion = ExecutionOverlayLayout.jeiExclusionBounds(null, panel);

        assertEquals(0, exclusion.getX());
        assertEquals(0, exclusion.getY());
        assertEquals(232, exclusion.getWidth());
        assertEquals(332, exclusion.getHeight());
    }

    @Test
    void preferredWidthUsesResponsiveCockpitRange() {
        assertEquals(MainPanel.maxPanelWidth, MainPanel.preferredPanelWidth(400));
        assertEquals(220, MainPanel.preferredPanelWidth(220));
        assertEquals(150, MainPanel.preferredPanelWidth(150));
    }

    @Test
    void panelUsesPreferredWidthWhenWithinConfiguredRange() {
        Rect2i bounds = ExecutionOverlayLayout.panelBounds(320, 300, true, 150, 148, 162);

        assertEquals(150, bounds.getWidth());
        assertEquals(6, bounds.getX());
    }

    @Test
    void panelWidthNeverShrinksBelowAvailableSpaceOnNarrowScreens() {
        Rect2i bounds = ExecutionOverlayLayout.panelBounds(120, 300, true, 162, 148, 162);

        assertEquals(108, bounds.getWidth());
        assertTrue(bounds.getX() >= 0);
        assertTrue(bounds.getX() + bounds.getWidth() <= 120);
    }

    @Test
    void nonJeiPanelUsesCompactInsets() {
        Rect2i bounds = ExecutionOverlayLayout.panelBounds(320, 240, false, 162, 148, 162);

        assertEquals(2, bounds.getX());
        assertEquals(2, bounds.getY());
        assertEquals(162, bounds.getWidth());
        assertEquals(236, bounds.getHeight());
    }

    @Test
    void panelClearsTopFtbButtonsAndBottomDockObstacles() {
        // Top-left FTB Library buttons (two rows: y=[2, 42)) and bottom buttons/dock (y=[312, 356))
        List<Rect2i> obstacles = List.of(
            new Rect2i(2, 2, 120, 40),
            new Rect2i(6, 312, 90, 44)
        );
        Rect2i bounds = ExecutionOverlayLayout.panelBoundsForStrip(
            640,
            360,
            232,
            true,
            220,
            172,
            280,
            obstacles
        );

        assertEquals(42 + ExecutionOverlayLayout.stencilVerticalGap, bounds.getY());
        assertTrue(bounds.getY() + bounds.getHeight() <= 312 - ExecutionOverlayLayout.stencilVerticalGap);
    }

    @Test
    void panelIgnoresMiddleBandObstaclesAndUnrelatedRightColumnObstacles() {
        // Middle-band transient content (y=[100, 220)) and far-right obstacles (x=[420, 620)) must not shrink panel
        List<Rect2i> obstacles = List.of(
            new Rect2i(10, 100, 180, 120),
            new Rect2i(420, 4, 200, 36),
            new Rect2i(420, 320, 200, 36)
        );
        Rect2i baseline = ExecutionOverlayLayout.panelBoundsForStrip(640, 360, 232, true, 220, 172, 280);
        Rect2i withUnrelated = ExecutionOverlayLayout.panelBoundsForStrip(
            640,
            360,
            232,
            true,
            220,
            172,
            280,
            obstacles
        );

        assertEquals(baseline.getX(), withUnrelated.getX());
        assertEquals(baseline.getY(), withUnrelated.getY());
        assertEquals(baseline.getWidth(), withUnrelated.getWidth());
        assertEquals(baseline.getHeight(), withUnrelated.getHeight());
    }

    @Test
    void panelChainsMultiRowFtbIconsEvenWhenSecondRowStartsBelowTopAnchor() {
        // Row 1: y=[4, 24), Row 2: y=[32, 52) (starts below topChromeAnchorMax=28, separated by 8px gap)
        List<Rect2i> multiRowFtb = List.of(
            new Rect2i(4, 4, 40, 20),
            new Rect2i(4, 32, 40, 20)
        );
        Rect2i bounds = ExecutionOverlayLayout.panelBoundsForStrip(
            640,
            360,
            232,
            true,
            220,
            172,
            280,
            multiRowFtb
        );

        assertEquals(52 + ExecutionOverlayLayout.stencilVerticalGap, bounds.getY());
    }

    @Test
    void bitmapColumnScanClearsFtbRegardlessOfRightSideJeiSearchAndGridChanges() {
        OccupancyBitmap beforeSearchClick = new OccupancyBitmap(640, 360, 4);
        // Two rows of FTB icons at top-left
        beforeSearchClick.mark(new Rect(4, 4, 16, 16));
        beforeSearchClick.mark(new Rect(24, 4, 16, 16));
        beforeSearchClick.mark(new Rect(4, 24, 16, 16));
        // Heavy JEI right-side item grid (80 separate items) + search bar
        for (int row = 0; row < 10; row++) {
            for (int col = 0; col < 8; col++) {
                beforeSearchClick.mark(new Rect(460 + col * 18, 20 + row * 18, 16, 16));
            }
        }
        beforeSearchClick.mark(new Rect(460, 332, 140, 20));

        OccupancyBitmap afterSearchClick = new OccupancyBitmap(640, 360, 4);
        // Same FTB icons at top-left, but JEI search filtered right side down to 3 items + focused border
        afterSearchClick.mark(new Rect(4, 4, 16, 16));
        afterSearchClick.mark(new Rect(24, 4, 16, 16));
        afterSearchClick.mark(new Rect(4, 24, 16, 16));
        afterSearchClick.mark(new Rect(460, 20, 16, 16));
        afterSearchClick.mark(new Rect(478, 20, 16, 16));
        afterSearchClick.mark(new Rect(458, 330, 144, 24));

        UiViewportScale identity = UiViewportScale.identity(640, 360, 2.0);
        List<Rect2i> obsBefore = ExecutionOverlayLayout.extractColumnChromeFromBitmap(beforeSearchClick, 6, 220, identity);
        List<Rect2i> obsAfter = ExecutionOverlayLayout.extractColumnChromeFromBitmap(afterSearchClick, 6, 220, identity);

        Rect2i boundsBefore = ExecutionOverlayLayout.panelBoundsForStrip(640, 360, 232, true, 220, 172, 280, obsBefore);
        Rect2i boundsAfter = ExecutionOverlayLayout.panelBoundsForStrip(640, 360, 232, true, 220, 172, 280, obsAfter);

        assertEquals(boundsBefore.getY(), boundsAfter.getY());
        assertEquals(boundsBefore.getHeight(), boundsAfter.getHeight());
        assertTrue(boundsAfter.getY() >= 40 + ExecutionOverlayLayout.stencilVerticalGap);
    }
}
