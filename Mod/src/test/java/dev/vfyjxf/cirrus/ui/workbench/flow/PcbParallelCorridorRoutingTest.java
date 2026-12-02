package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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

    @Test
    void obstacleAwareRouterAvoidsIntermediateCardsAndSharesSameSourceBus() {
        ComponentStackKey redstone = OfflineContentTypes.item("minecraft:redstone");
        CostVector zero = new CostVector(0.0, 0.0, 0.0, 0.0, 0.0);
        AcquireStep dummy = new AcquireStep("src", List.of(), redstone, 64L, AcquisitionKind.manualGather, zero);

        // Layer 0 source at y=100, Layer 1 blocker directly on y=80..140, Layer 2 targets at y=100 and y=260.
        DagNodeBox src = new DagNodeBox("src", dummy, 0, 0, "l0", 0f, 80f, 150f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept);
        DagNodeBox blocker = new DagNodeBox("mid", dummy, 1, 0, "l1", 250f, 75f, 160f, 70f, false, List.of(), DagNodeBox.DiffStatus.kept);
        DagNodeBox dstA = new DagNodeBox("dstA", dummy, 2, 0, "l2", 520f, 80f, 150f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept);
        DagNodeBox dstB = new DagNodeBox("dstB", dummy, 2, 0, "l2", 520f, 240f, 150f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept);

        DagEdgeRoute eA = new DagEdgeRoute(
            "src", "dstA", DagEdgeRoute.EdgeKind.material, redstone, 16L, 64L,
            150f, 110f, 200f, 110f, 470f, 110f, 520f, 110f, false, DagNodeBox.DiffStatus.kept
        );
        DagEdgeRoute eB = new DagEdgeRoute(
            "src", "dstB", DagEdgeRoute.EdgeKind.material, redstone, 48L, 64L,
            150f, 110f, 200f, 110f, 470f, 270f, 520f, 270f, false, DagNodeBox.DiffStatus.kept
        );
        Map<DagEdgeRoute, float[]> routed = DagHitTester.computeOrthogonalPolylines(
            List.of(eA, eB),
            List.of(src, blocker, dstA, dstB),
            DagLayoutMode.horizontalLr
        );
        float[] ptsA = Objects.requireNonNull(routed.get(eA), "eA route must exist");
        float[] ptsB = Objects.requireNonNull(routed.get(eB), "eB route must exist");
        assertTrue(ptsA.length >= 8 && ptsB.length >= 4, "blocked skip edge must route around intermediate card");
        // Verify no segment of eA intersects the blocker card interior [251..409] x [76..144]
        int segs = ptsA.length / 2 - 1;
        for (int s = 0; s < segs; s++) {
            float ax = ptsA[s * 2], ay = ptsA[s * 2 + 1];
            float bx = ptsA[(s + 1) * 2], by = ptsA[(s + 1) * 2 + 1];
            boolean hitsBlocker = Math.max(ax, bx) > 251f
                    && Math.min(ax, bx) < 409f
                    && Math.max(ay, by) > 76f
                    && Math.min(ay, by) < 144f;
            assertTrue(!hitsBlocker, "routed skip edge must not slice through intermediate blocker card");
        }

        // Same-source edges entering the same target corridor share a single vertical bus track X
        DagEdgeRoute adj1 = new DagEdgeRoute(
            "mid", "dstA", DagEdgeRoute.EdgeKind.material, redstone, 8L, 16L,
            410f, 110f, 440f, 110f, 490f, 100f, 520f, 100f, false, DagNodeBox.DiffStatus.kept
        );
        DagEdgeRoute adj2 = new DagEdgeRoute(
            "mid", "dstB", DagEdgeRoute.EdgeKind.material, redstone, 8L, 16L,
            410f, 110f, 440f, 110f, 490f, 260f, 520f, 260f, false, DagNodeBox.DiffStatus.kept
        );
        Map<DagEdgeRoute, float[]> shared = DagHitTester.computeOrthogonalPolylines(
            List.of(adj1, adj2),
            List.of(blocker, dstA, dstB),
            DagLayoutMode.horizontalLr
        );
        float[] p1 = Objects.requireNonNull(shared.get(adj1), "adj1 route must exist");
        float[] p2 = Objects.requireNonNull(shared.get(adj2), "adj2 route must exist");
        assertTrue(p1.length >= 6 && p2.length >= 6);
        assertEquals(p1[4], p2[4], 0.5f, "same-source same-resource edges in one corridor must share a single vertical bus X");
    }

    @Test
    void denseMultiSourceSkipEdgesSeparateHorizontallyWithoutCongestion() {
        CostVector zero = new CostVector(0.0, 0.0, 0.0, 0.0, 0.0);
        List<DagNodeBox> nodes = new ArrayList<>();
        List<DagEdgeRoute> edges = new ArrayList<>();

        // Layer 1 has two stacked blocker cards separated by a narrow 24px gap [160..184]
        ComponentStackKey stone = OfflineContentTypes.item("minecraft:stone");
        AcquireStep dummy = new AcquireStep("mid", List.of(), stone, 1L, AcquisitionKind.manualGather, zero);
        nodes.add(new DagNodeBox("mid-top", dummy, 1, 0, "l1", 280f, 100f, 160f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept));
        nodes.add(new DagNodeBox("mid-bot", dummy, 1, 1, "l1", 280f, 184f, 160f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept));

        // 8 distinct source steps in Layer 0 skipping across Layer 1 to Layer 2 targets at blocked Y levels
        for (int i = 0; i < 8; i++) {
            ComponentStackKey res = OfflineContentTypes.item("minecraft:item_" + i);
            AcquireStep srcStep = new AcquireStep("s" + i, List.of(), res, 1L, AcquisitionKind.manualGather, zero);
            AcquireStep dstStep = new AcquireStep("t" + i, List.of(), res, 1L, AcquisitionKind.manualGather, zero);
            float y = 105f + i * 16f;
            nodes.add(new DagNodeBox("s" + i, srcStep, 0, i, "l0", 0f, y - 20f, 150f, 40f, false, List.of(), DagNodeBox.DiffStatus.kept));
            nodes.add(new DagNodeBox("t" + i, dstStep, 2, i, "l2", 580f, y - 20f, 150f, 40f, false, List.of(), DagNodeBox.DiffStatus.kept));
            edges.add(
                new DagEdgeRoute(
                    "s" + i,
                    "t" + i,
                    DagEdgeRoute.EdgeKind.material,
                    res,
                    1L,
                    1L,
                    150f,
                    y,
                    220f,
                    y,
                    510f,
                    y,
                    580f,
                    y,
                    false,
                    DagNodeBox.DiffStatus.kept
                )
            );
        }

        Map<DagEdgeRoute, float[]> routed = DagHitTester.computeOrthogonalPolylines(edges, nodes, DagLayoutMode.horizontalLr);
        List<float[]> midHorizontalRuns = new ArrayList<>();
        for (DagEdgeRoute edge : edges) {
            float[] pts = Objects.requireNonNull(routed.get(edge), "route missing for " + edge.fromStepId());
            int count = pts.length / 2;
            boolean foundCrossRun = false;
            for (int k = 0; k < count - 1; k++) {
                float ax = pts[k * 2];
                float ay = pts[k * 2 + 1];
                float bx = pts[(k + 1) * 2];
                float by = pts[(k + 1) * 2 + 1];
                if (Math.abs(ay - by) < 0.75f && Math.min(ax, bx) <= 290f && Math.max(ax, bx) >= 430f) {
                    midHorizontalRuns.add(new float[]{Math.min(ax, bx), Math.max(ax, bx), ay});
                    foundCrossRun = true;
                }
            }
            assertTrue(foundCrossRun, "skip edge " + edge.fromStepId() + " must cross Layer 1 horizontally");
        }

        assertEquals(8, midHorizontalRuns.size());
        for (int i = 0; i < midHorizontalRuns.size(); i++) {
            for (int j = i + 1; j < midHorizontalRuns.size(); j++) {
                float[] a = midHorizontalRuns.get(i);
                float[] b = midHorizontalRuns.get(j);
                boolean xOverlap = a[0] < b[1] && a[1] > b[0];
                if (xOverlap) {
                    float yGap = Math.abs(a[2] - b[2]);
                    assertTrue(
                        yGap >= 5.0f,
                        "distinct horizontal skip runs must stay cleanly separated instead of piling up (gap=" + yGap + ")"
                    );
                }
            }
        }
    }

    @Test
    void sameRowSkipEdgesFromDifferentSourcesDoNotCollideHorizontally() {
        CostVector zero = new CostVector(0.0, 0.0, 0.0, 0.0, 0.0);
        List<DagNodeBox> nodes = new ArrayList<>();
        List<DagEdgeRoute> edges = new ArrayList<>();

        // 4 distinct sources in Layers 0..3 all emitting from the EXACT same Y=120 into Layer 5 targets in open sky.
        // Include a Layer 4 anchor node far below so Layer 3 -> Layer 5 is genuinely a multi-layer skip.
        ComponentStackKey anchorRes = OfflineContentTypes.item("minecraft:cobblestone");
        AcquireStep anchorStep = new AcquireStep("l4_anchor", List.of(), anchorRes, 1L, AcquisitionKind.manualGather, zero);
        nodes.add(new DagNodeBox("l4_anchor", anchorStep, 4, 0, "l4", 4 * 260f, 640f, 150f, 40f, false, List.of(), DagNodeBox.DiffStatus.kept));
        for (int i = 0; i < 4; i++) {
            ComponentStackKey res = OfflineContentTypes.item("minecraft:ore_" + i);
            AcquireStep srcStep = new AcquireStep("src" + i, List.of(), res, 1L, AcquisitionKind.manualGather, zero);
            AcquireStep dstStep = new AcquireStep("dst" + i, List.of(), res, 1L, AcquisitionKind.manualGather, zero);
            float sx = i * 260f;
            float sy = 100f;
            float dx = 5 * 260f;
            float dy = 220f + i * 70f;
            nodes.add(new DagNodeBox("src" + i, srcStep, i, 0, "l" + i, sx, sy, 150f, 40f, false, List.of(), DagNodeBox.DiffStatus.kept));
            nodes.add(new DagNodeBox("dst" + i, dstStep, 5, i, "l5", dx, dy, 150f, 40f, false, List.of(), DagNodeBox.DiffStatus.kept));
            edges.add(
                new DagEdgeRoute(
                    "src" + i,
                    "dst" + i,
                    DagEdgeRoute.EdgeKind.material,
                    res,
                    1L,
                    1L,
                    sx + 150f,
                    120f,
                    sx + 200f,
                    120f,
                    dx - 50f,
                    dy + 20f,
                    dx,
                    dy + 20f,
                    false,
                    DagNodeBox.DiffStatus.kept
                )
            );
        }

        Map<DagEdgeRoute, float[]> routed = DagHitTester.computeOrthogonalPolylines(edges, nodes, DagLayoutMode.horizontalLr);
        List<float[]> longHoriz = new ArrayList<>();
        for (DagEdgeRoute edge : edges) {
            float[] pts = Objects.requireNonNull(routed.get(edge));
            int count = pts.length / 2;
            for (int k = 0; k < count - 1; k++) {
                float ax = pts[k * 2];
                float ay = pts[k * 2 + 1];
                float bx = pts[(k + 1) * 2];
                float by = pts[(k + 1) * 2 + 1];
                if (Math.abs(ay - by) < 0.75f && Math.abs(bx - ax) >= 180f) {
                    longHoriz.add(new float[]{Math.min(ax, bx), Math.max(ax, bx), ay});
                }
            }
        }
        assertTrue(longHoriz.size() >= 4);
        for (int i = 0; i < longHoriz.size(); i++) {
            for (int j = i + 1; j < longHoriz.size(); j++) {
                float[] a = longHoriz.get(i);
                float[] b = longHoriz.get(j);
                if (a[0] < b[1] && a[1] > b[0]) {
                    float yGap = Math.abs(a[2] - b[2]);
                    assertTrue(yGap >= 5.0f, "overlapping same-row skip edges must not share one horizontal Y (gap=" + yGap + ")");
                }
            }
        }
    }

    @Test
    void sameSourceSkipEdgesShareOneHorizontalBusTrunk() {
        CostVector zero = new CostVector(0.0, 0.0, 0.0, 0.0, 0.0);
        ComponentStackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        AcquireStep step = new AcquireStep("iron", List.of(), iron, 64L, AcquisitionKind.manualGather, zero);

        List<DagNodeBox> nodes = List.of(
            new DagNodeBox("src", step, 0, 0, "l0", 0f, 100f, 150f, 50f, false, List.of(), DagNodeBox.DiffStatus.kept),
            new DagNodeBox("blk", step, 1, 0, "l1", 260f, 95f, 150f, 60f, false, List.of(), DagNodeBox.DiffStatus.kept),
            new DagNodeBox("t2", step, 2, 0, "l2", 520f, 100f, 150f, 50f, false, List.of(), DagNodeBox.DiffStatus.kept),
            new DagNodeBox("t3", step, 3, 0, "l3", 780f, 100f, 150f, 50f, false, List.of(), DagNodeBox.DiffStatus.kept),
            new DagNodeBox("t4", step, 4, 0, "l4", 1040f, 100f, 150f, 50f, false, List.of(), DagNodeBox.DiffStatus.kept)
        );
        List<DagEdgeRoute> edges = List.of(
            new DagEdgeRoute("src", "t2", DagEdgeRoute.EdgeKind.material, iron, 8L, 64L, 150f, 125f, 200f, 125f, 470f, 125f, 520f, 125f, false, DagNodeBox.DiffStatus.kept),
            new DagEdgeRoute("src", "t3", DagEdgeRoute.EdgeKind.material, iron, 16L, 64L, 150f, 125f, 200f, 125f, 730f, 125f, 780f, 125f, false, DagNodeBox.DiffStatus.kept),
            new DagEdgeRoute("src", "t4", DagEdgeRoute.EdgeKind.material, iron, 32L, 64L, 150f, 125f, 200f, 125f, 990f, 125f, 1040f, 125f, false, DagNodeBox.DiffStatus.kept)
        );
        Map<DagEdgeRoute, float[]> routed = DagHitTester.computeOrthogonalPolylines(edges, nodes, DagLayoutMode.horizontalLr);
        List<Float> trunkYs = new ArrayList<>();
        for (DagEdgeRoute e : edges) {
            float[] pts = Objects.requireNonNull(routed.get(e));
            int count = pts.length / 2;
            for (int k = 0; k < count - 1; k++) {
                float ax = pts[k * 2];
                float ay = pts[k * 2 + 1];
                float bx = pts[(k + 1) * 2];
                float by = pts[(k + 1) * 2 + 1];
                if (Math.abs(ay - by) < 0.75f && Math.min(ax, bx) <= 270f && Math.max(ax, bx) >= 400f) {
                    trunkYs.add(ay);
                    break;
                }
            }
        }
        assertEquals(3, trunkYs.size());
        assertEquals(trunkYs.get(0), trunkYs.get(1), 0.5f, "same-source skip edges should share one horizontal highway trunk");
        assertEquals(trunkYs.get(0), trunkYs.get(2), 0.5f, "same-source skip edges should share one horizontal highway trunk");
    }
}
