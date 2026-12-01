package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PcbParallelCorridorRoutingTest {

    @Test
    void multiLayerFanInEdgesReceiveDistinctCompactPcbTracksWithoutOverlap() {
        List<DagEdgeRoute> edges = new ArrayList<>();
        // 8 edges coming from mixed upstream layers (skip-layer + adjacent-layer + varying card widths)
        // all converging into an ATM-Star-style target card at x1 = 900.
        float[] sourceXs = {180f, 420f, 445f, 680f, 700f, 740f, 760f, 800f};
        for (int i = 0; i < sourceXs.length; i++) {
            float y0 = 60f + i * 48f;
            float y1 = 220f + i * 6f;
            edges.add(
                new DagEdgeRoute(
                    "src-" + i,
                    "atm-star",
                    DagEdgeRoute.EdgeKind.material,
                    null,
                    1L,
                    1L,
                    sourceXs[i],
                    y0,
                    sourceXs[i] + 30f,
                    y0,
                    870f,
                    y1,
                    900f,
                    y1,
                    false,
                    DagNodeBox.DiffStatus.kept
                )
            );
        }

        Map<DagEdgeRoute, Float> ratios = DagHitTester.orthogonalChannelRatios(edges, DagLayoutMode.horizontalLr);
        List<Float> midXs = new ArrayList<>();
        for (DagEdgeRoute edge : edges) {
            float ratio = ratios.getOrDefault(edge, 0.5f);
            float[] pts = DagHitTester.orthogonalPoints(edge, ratio, DagLayoutMode.horizontalLr, 0f, 0f);
            // Vertical transition segment X is pts[4] (after first 45-degree chamfer)
            float midX = pts.length >= 6 ? pts[4] : pts[2];
            midXs.add(midX);
            assertTrue(midX > edge.x0() + 8f && midX < edge.x1() - 8f, "track must stay inside corridor without detour");
        }
        Collections.sort(midXs);
        for (int i = 1; i < midXs.size(); i++) {
            float gap = midXs.get(i) - midXs.get(i - 1);
            assertTrue(gap >= 4.0f, "overlapping fan-in wires must not collide (gap=" + gap + ")");
            assertTrue(gap <= 6.5f, "PCB parallel spacing should stay tight (gap=" + gap + ")");
        }
    }

    @Test
    void nonOverlappingCorridorEdgesReuseTrackCompactly() {
        DagEdgeRoute top = new DagEdgeRoute(
            "a", "t1", DagEdgeRoute.EdgeKind.material, null, 1L, 1L,
            200f, 40f, 230f, 40f, 270f, 80f, 300f, 80f, false, DagNodeBox.DiffStatus.kept
        );
        DagEdgeRoute bottom = new DagEdgeRoute(
            "b", "t2", DagEdgeRoute.EdgeKind.material, null, 1L, 1L,
            200f, 300f, 230f, 300f, 270f, 360f, 300f, 360f, false, DagNodeBox.DiffStatus.kept
        );
        Map<DagEdgeRoute, Float> ratios = DagHitTester.orthogonalChannelRatios(List.of(top, bottom), DagLayoutMode.horizontalLr);
        assertEquals(ratios.getOrDefault(top, -1f), ratios.getOrDefault(bottom, -2f), 0.001f, "disjoint Y-intervals should reuse the same PCB track");
    }
}
