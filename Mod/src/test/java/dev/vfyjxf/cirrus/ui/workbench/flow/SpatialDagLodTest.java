package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.paint.WorkbenchPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLodLevel;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UI-TC-20: three semantic zoom levels and LOD-2 inline slot hit testing.
 */
class SpatialDagLodTest {

    @Test
    void zoomThresholdsSwitchLodLevels() {
        assertSame(DagLodLevel.macro, DagLodLevel.forZoom(0.35f));
        assertSame(DagLodLevel.blueprint, DagLodLevel.forZoom(0.85f));
        assertSame(DagLodLevel.microRecipe, DagLodLevel.forZoom(1.50f));
        assertSame(DagLodLevel.macro, DagLodLevel.forZoom(DagViewport.minZoom));
        assertSame(DagLodLevel.microRecipe, DagLodLevel.forZoom(DagViewport.maxZoom));
    }

    @Test
    void lod2InlineSlotsAreHitTestableBelowTheCard() {
        PlanDagLayoutResult layout = SpatialDagFixtures
                .layout(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr);
        DagNodeBox node = Objects.requireNonNull(nodeOf(layout, "c2"));
        assertNotNull(node);

        List<DagHitTester.InlineSlot> slots = DagHitTester.inlineSlots(node, 1, 1);
        assertEquals(2, slots.size());
        DagHitTester.InlineSlot input = slots.get(0);
        DagHitTester.InlineSlot output = slots.get(1);
        assertEquals(DagHitTester.SlotSide.input, input.side());
        assertEquals(DagHitTester.SlotSide.output, output.side());
        assertTrue(input.bounds().y() >= node.maxY(), "inline slots live under the card body");
        assertEquals(DagHitTester.slotSize, Math.round(input.bounds().width()));

        DagHitTester.InlineSlot hit = DagHitTester.slotAt(input.bounds().centerX(), input.bounds().centerY(), slots);
        assertEquals(input, hit);
        assertNull(DagHitTester.slotAt(input.bounds().x() - 20.0f, input.bounds().y(), slots));

        DagHitTester.RectF panel = DagHitTester.inlinePanelBounds(node);
        assertTrue(panel.y() >= node.maxY());
        assertEquals(node.width(), panel.width(), 0.001f);
        DagHitTester.RectF machine = DagHitTester.machineBounds(node);
        assertTrue(machine.centerX() > panel.x() && machine.centerX() < panel.maxX());
    }

    @Test
    void lod2SlotsResolveRealRecipeInputsAndOutputs() {
        PlanDagLayoutResult layout = SpatialDagFixtures
                .layout(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr);
        DagNodeBox node = Objects.requireNonNull(nodeOf(layout, "c2"));
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer
                .resolve(node.step(), SpatialDagFixtures.graph(), null, false);

        assertEquals(List.of(SpatialDagFixtures.ore), visuals.inputs());
        assertEquals(List.of(SpatialDagFixtures.block), visuals.outputs());
        assertEquals(SpatialDagFixtures.block, visuals.primaryOutput());
        assertEquals(OfflineContentTypes.machine("minecraft:furnace"), visuals.machine());

        List<DagHitTester.InlineSlot> slots = DagHitTester.inlineSlots(node, visuals.inputs(), visuals.outputs());
        assertEquals(2, slots.size());
    }

    @Test
    void macroAndBlueprintKeepCardBoundsFromLayout() {
        PlanDagLayoutResult layout = SpatialDagFixtures
                .layout(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr);
        DagNodeBox node = nodeOf(layout, "c1");
        assertNotNull(node);
        assertTrue(node.step() instanceof CraftStep);
        assertTrue(node.width() >= 148.0f && node.width() <= 216.0f, "adaptive craft width within bounds");
        assertTrue(node.height() >= 48.0f && node.height() <= 116.0f, "adaptive craft height within bounds");
        assertFalse(node.expandedLoop());
        assertTrue(node.innerLoopNodes().isEmpty());
    }

    @Test
    void lodTransitionsAnimateSmoothlyAcrossAllThreeTiersAndRespectReducedMotion() {
        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create().reducedMotion(false);
        canvas.camera().setZoom(1.0f);
        canvas.advanceCameraAnimation(0L);
        assertEquals(1.0f, canvas.lodBlend().detail(), 0.001f);
        assertEquals(0.0f, canvas.lodBlend().micro(), 0.001f);
        assertFalse(canvas.lodBlend().isTransitioning());

        // Zoom out across macro threshold (0.50f) -> detail glides smoothly from 1.0 toward 0.0
        canvas.camera().setZoom(0.35f);
        canvas.advanceCameraAnimation(50L);
        DagLodLevel.Blend midToMacro = canvas.lodBlend();
        assertSame(DagLodLevel.macro, midToMacro.target());
        assertTrue(midToMacro.isTransitioning(), "macro transition must animate instead of snapping");
        assertTrue(midToMacro.detail() > 0.05f && midToMacro.detail() < 0.95f);

        for (int step = 0; step < 12; step++) {
            canvas.advanceCameraAnimation(50L);
        }
        assertEquals(0.0f, canvas.lodBlend().detail(), 0.01f);
        assertFalse(canvas.lodBlend().isTransitioning());

        // Zoom in across microRecipe threshold (1.20f) -> both detail and micro animate smoothly
        canvas.camera().setZoom(1.60f);
        canvas.advanceCameraAnimation(50L);
        DagLodLevel.Blend midToMicro = canvas.lodBlend();
        assertSame(DagLodLevel.microRecipe, midToMicro.target());
        assertTrue(midToMicro.isTransitioning());
        assertTrue(midToMicro.detail() > 0.05f && midToMicro.detail() < 0.95f);
        assertTrue(midToMicro.micro() > 0.05f && midToMicro.micro() < 0.95f);

        // Reduced motion snaps immediately with zero intermediate transition
        canvas.reducedMotion(true);
        canvas.camera().setZoom(0.30f);
        canvas.advanceCameraAnimation(16L);
        assertEquals(0.0f, canvas.lodBlend().detail(), 0.001f);
        assertEquals(0.0f, canvas.lodBlend().micro(), 0.001f);
        assertFalse(canvas.lodBlend().isTransitioning());
    }

    @Test
    void multiScaleGridRemainsVisibleAtMacroAndMinZoomWithContinuousFade() {
        float[] zooms = {DagViewport.minZoom, 0.30f, 0.35f, 0.48f, 0.55f, 0.85f, 1.0f, 1.40f, DagViewport.maxZoom};
        for (float zoom : zooms) {
            float peak = WorkbenchPaint.gridPeakAlpha(zoom);
            assertTrue(peak >= 0.90f, "background grid must remain clearly visible at zoom=" + zoom + ", got " + peak);
        }
        float low = WorkbenchPaint.gridTierAlpha(12.0f, 10.0f, 20.0f);
        float mid = WorkbenchPaint.gridTierAlpha(15.0f, 10.0f, 20.0f);
        float high = WorkbenchPaint.gridTierAlpha(18.0f, 10.0f, 20.0f);
        assertTrue(low > 0.0f && low < mid && mid < high && high < 1.0f, "grid octave alpha must fade smoothly");
    }

    @Test
    void edgeThicknessInterpolatesSmoothlyBetweenMacroAndBlueprintLod() {
        PlanDagLayoutResult layout = SpatialDagFixtures
                .layout(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr);
        DagEdgeRoute edge = layout.edges().get(0);
        float macroT = DagEdgeRenderer.thicknessOf(edge, 0.0f, DagEdgeRenderer.EdgeState.idle);
        float midT = DagEdgeRenderer.thicknessOf(edge, 0.5f, DagEdgeRenderer.EdgeState.idle);
        float detailT = DagEdgeRenderer.thicknessOf(edge, 1.0f, DagEdgeRenderer.EdgeState.idle);
        assertEquals((macroT + detailT) * 0.5f, midT, 0.001f);
    }

    private static @Nullable DagNodeBox nodeOf(PlanDagLayoutResult layout, String stepId) {
        for (DagNodeBox node : layout.nodes()) {
            if (node.stepId().equals(stepId)) {
                return node;
            }
        }
        return null;
    }
}
