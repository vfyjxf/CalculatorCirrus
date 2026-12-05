package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.FlowViewMode;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchPhase;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cloudlib.ui.widget.BoxWidget;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless smoke: widgets construct, wire and answer geometry without a live scene.
 */
class SpatialDagCanvasSmokeTest {

    @Test
    void canvasWorksWithoutAHost() {
        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create();
        assertTrue(canvas.dagLayout().isEmpty());
        assertTrue(canvas.dragPreviewOffsets().isEmpty());
        assertEquals(DagViewport.defaultZoom, canvas.camera().zoom(), 0.0001f);
        canvas.clearManualOffsets();
        canvas.applySelection(Set.of("c1"));
        assertEquals(Set.of("c1"), canvas.selectedStepIds());
        assertFalse(canvas.actionBar().activeSelection(), "no selection hides the action bar");
    }

    @Test
    void canvasBuildsLayoutAndVisualsFromFakeHost() {
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr, Set.of("c2"))
        );
        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create().host(host).graph(SpatialDagFixtures.graph());
        assertEquals(3, canvas.dagLayout().nodes().size());
        assertEquals(3, canvas.visuals().size());
        assertNotNull(canvas.visuals().get("c2"));

        canvas.applySelection(Set.of("c1", "c2"));
        assertEquals(1, host.selections.size());
        assertTrue(host.selections.get(0).contains("c2"));
    }

    @Test
    void flowStageSwitchesViewsWithInjectedWidgets() {
        FlowStageWidget stage = FlowStageWidget.create();
        assertEquals(FlowViewMode.spatialDag, stage.currentView());
        assertTrue(stage.dag().visible());

        BoxWidget ledger = BoxWidget.create();
        stage.setViewWidget(FlowViewMode.preparationLedger, ledger);
        assertTrue(ledger.invisible(), "injected views start hidden");

        stage.showView(FlowViewMode.preparationLedger);
        assertEquals(FlowViewMode.preparationLedger, stage.currentView());
        assertTrue(ledger.visible());
        assertFalse(stage.dag().visible());

        stage.showView(FlowViewMode.spatialDag);
        assertTrue(stage.dag().visible());
        assertTrue(ledger.invisible());

        stage.setViewWidget(FlowViewMode.preparationLedger, null);
        assertTrue(stage.injectedViews().isEmpty());
    }

    @Test
    void canvasCyclesLayoutModeThroughTheHost() {
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(SpatialDagFixtures.chainPlan(), DagLayoutMode.horizontalLr, Set.of())
        );
        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create().host(host);
        canvas.cycleLayoutMode();
        assertEquals(DagLayoutMode.verticalTb, host.layoutModes.get(0));
    }

    @Test
    void budgetExceededWithNoPlanShowsBudgetBannerInsteadOfSatisfiedByStock() {
        ComponentStackKey target = SpatialDagFixtures.gem;
        PlanningResult emptyBudgetHit = new PlanningResult(
            PlanningStatus.noPlanWithinBudget,
            List.of(),
            List.of(),
            new PlanningDiagnostics(
                1538L,
                0,
                0,
                0,
                0,
                true,
                Optional.empty(),
                Map.of(target, "BUDGET_TRUNCATED")
            )
        );
        WorkbenchUiSnapshot snap = new WorkbenchUiSnapshot(
            "tab-budget",
            "Tab",
            WorkbenchPhase.readyBudgetHit,
            false,
            1L,
            List.of(new TargetDemand(target, 1L)),
            PlanningProfile.defaultBalanced(),
            PlanningBudget.defaultInteractive(),
            false,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            emptyBudgetHit,
            null,
            null,
            null,
            Set.of(),
            null,
            null,
            FlowViewMode.spatialDag,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            List.of(),
            List.of(),
            List.of(),
            null
        );
        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create()
                .host(new SpatialDagFixtures.RecordingHost(snap));

        assertEquals(CirrusLangs.Workbench.Flow.bannerBudgetExceeded.get(), canvas.emptyStateTitle());
        assertEquals(Component.literal(target.displayId() + " · BUDGET_TRUNCATED"), canvas.emptyStateHint());
    }

    @Test
    void conditionalPlanIsSelectedAndDisplayedWhenParetoPlansAreEmpty() {
        var plan = SpatialDagFixtures.chainPlan();
        PlanningResult conditionalOnly = new PlanningResult(
            PlanningStatus.conditional,
            List.of(),
            List.of(plan),
            List.of(),
            new PlanningDiagnostics(42L, 10, 12, 0, 1, false, Optional.empty())
        );
        WorkbenchUiSnapshot snap = new WorkbenchUiSnapshot(
            "tab-cond",
            "Tab",
            WorkbenchPhase.readyBudgetHit,
            false,
            1L,
            List.of(new TargetDemand(SpatialDagFixtures.gem, 1L)),
            PlanningProfile.defaultBalanced(),
            PlanningBudget.defaultInteractive(),
            false,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            conditionalOnly,
            conditionalOnly,
            plan.planId(),
            null,
            Set.of(),
            null,
            null,
            FlowViewMode.spatialDag,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            List.of(),
            List.of(),
            List.of(),
            null
        );
        assertEquals(1, snap.availablePlans().size());
        assertEquals(plan.planId(), snap.selectedPlan().orElseThrow().planId());

        SpatialDagCanvasWidget canvas = SpatialDagCanvasWidget.create()
                .host(new SpatialDagFixtures.RecordingHost(snap))
                .graph(SpatialDagFixtures.graph());
        assertEquals(3, canvas.dagLayout().nodes().size());
    }
}
