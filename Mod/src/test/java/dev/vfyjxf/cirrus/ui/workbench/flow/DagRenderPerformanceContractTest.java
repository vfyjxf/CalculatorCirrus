package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.OreUiTextures;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DagRenderPerformanceContractTest {

    @Test
    void spatialIndexMatchesBruteForceHitTestingOnAtmScaleGraph() {
        CostVector zero = new CostVector(0.0, 0.0, 0.0, 0.0, 0.0);
        int layers = 20;
        int perLayer = 75;
        List<DagNodeBox> nodes = new ArrayList<>(layers * perLayer);
        List<DagEdgeRoute> edges = new ArrayList<>(layers * perLayer * 2);

        for (int l = 0; l < layers; l++) {
            float x = l * 280.0f;
            for (int r = 0; r < perLayer; r++) {
                float y = r * 92.0f;
                String id = "n_" + l + "_" + r;
                ComponentStackKey res = OfflineContentTypes.item("minecraft:res_" + (r % 16));
                AcquireStep step = new AcquireStep(id, List.of(), res, 1L, AcquisitionKind.manualGather, zero);
                List<DagNodeBox> inner = List.of();
                boolean expanded = false;
                float w = 160.0f;
                float h = 62.0f;
                if (l == 5 && r == 10) {
                    expanded = true;
                    w = 240.0f;
                    h = 110.0f;
                    inner = List.of(
                        new DagNodeBox(
                            id + "/inner0",
                            step,
                            l,
                            r,
                            "l" + l,
                            x + 20.0f,
                            y + 30.0f,
                            80.0f,
                            48.0f,
                            false,
                            List.of(),
                            DagNodeBox.DiffStatus.kept
                        )
                    );
                }
                nodes.add(new DagNodeBox(id, step, l, r, "l" + l, x, y, w, h, expanded, inner, DagNodeBox.DiffStatus.kept));
            }
        }
        for (int l = 0; l < layers - 1; l++) {
            for (int r = 0; r < perLayer; r++) {
                DagNodeBox src = nodes.get(l * perLayer + r);
                DagNodeBox dst1 = nodes.get((l + 1) * perLayer + r);
                DagNodeBox dst2 = nodes.get((l + 1) * perLayer + ((r + 3) % perLayer));
                ComponentStackKey res = OfflineContentTypes.item("minecraft:res_" + (r % 16));
                edges.add(
                    new DagEdgeRoute(
                        src.stepId(),
                        dst1.stepId(),
                        DagEdgeRoute.EdgeKind.material,
                        res,
                        4L,
                        8L,
                        src.maxX(),
                        src.centerY(),
                        src.maxX() + 40f,
                        src.centerY(),
                        dst1.x() - 40f,
                        dst1.centerY(),
                        dst1.x(),
                        dst1.centerY(),
                        false,
                        DagNodeBox.DiffStatus.kept
                    )
                );
                edges.add(
                    new DagEdgeRoute(
                        src.stepId(),
                        dst2.stepId(),
                        DagEdgeRoute.EdgeKind.material,
                        res,
                        4L,
                        8L,
                        src.maxX(),
                        src.centerY(),
                        src.maxX() + 40f,
                        src.centerY(),
                        dst2.x() - 40f,
                        dst2.centerY(),
                        dst2.x(),
                        dst2.centerY(),
                        false,
                        DagNodeBox.DiffStatus.kept
                    )
                );
            }
        }

        PlanDagLayoutResult layout = new PlanDagLayoutResult(
            nodes,
            edges,
            List.of(),
            0f,
            0f,
            layers * 280.0f + 200f,
            perLayer * 92.0f + 200f
        );
        Map<DagEdgeRoute, Float> ratios = DagHitTester.orthogonalChannelRatios(edges, DagLayoutMode.horizontalLr);
        Map<DagEdgeRoute, float[]> polys = DagHitTester.computeOrthogonalPolylines(edges, nodes, DagLayoutMode.horizontalLr);
        DagSpatialIndex index = DagSpatialIndex.build(layout, DagEdgeStyle.orthogonal, DagLayoutMode.horizontalLr, ratios, polys);

        assertEquals(edges.size(), index.edgeCount());
        // Verify inner-loop node takes precedence over outer container
        DagNodeBox innerHit = index.nodeAt(5 * 280.0f + 40.0f, 10 * 92.0f + 50.0f);
        assertNotNull(innerHit);
        assertEquals("n_5_10/inner0", innerHit.stepId());

        // Verify outer node hit parity across sampled cards
        for (int i = 0; i < nodes.size(); i += 17) {
            DagNodeBox expected = nodes.get(i);
            if (expected.expandedLoop()) {
                continue;
            }
            DagNodeBox got = index.nodeAt(expected.centerX(), expected.centerY());
            assertEquals(expected, got, "spatial index must hit node " + expected.stepId());
        }
        assertNull(index.nodeAt(-500.0, -500.0));

        // Verify O(1) degree table matches brute-force edge counts
        DagNodeBox midNode = nodes.get(10 * perLayer + 25);
        int bruteUp = 0;
        int bruteDown = 0;
        for (DagEdgeRoute e : edges) {
            if (e.toStepId().equals(midNode.stepId())) bruteUp++;
            if (e.fromStepId().equals(midNode.stepId())) bruteDown++;
        }
        assertEquals(bruteUp, index.upstreamCount(midNode.stepId()));
        assertEquals(bruteDown, index.downstreamCount(midNode.stepId()));

        // Verify edge hit-testing matches brute-force DagHitTester.edgeAt on sampled midpoints
        DagViewport viewport = new DagViewport(0f, 0f, 1.0f);
        for (int i = 0; i < edges.size(); i += 53) {
            DagEdgeRoute target = edges.get(i);
            float[] pts = Objects.requireNonNull(polys.get(target));
            double mx = (pts[0] + pts[2]) * 0.5;
            double my = (pts[1] + pts[3]) * 0.5;
            double sx = viewport.worldToScreenX(mx);
            double sy = viewport.worldToScreenY(my);
            DagEdgeRoute brute = DagHitTester.edgeAt(
                sx,
                sy,
                edges,
                viewport,
                DagHitTester.edgeTolerancePx,
                DagHitTester.bezierSamples,
                DagEdgeStyle.orthogonal,
                DagLayoutMode.horizontalLr,
                ratios,
                polys
            );
            DagEdgeRoute fast = index.edgeAt(sx, sy, viewport, DagHitTester.edgeTolerancePx);
            assertEquals(brute, fast, "spatial edgeAt must match brute-force edgeAt at edge index " + i);
        }
    }

    @Test
    void precomputedPolylineBoundsCullOffscreenAndComputeTrunkJunctions() {
        ComponentStackKey gold = OfflineContentTypes.item("minecraft:gold_ingot");
        DagEdgeRoute e1 = new DagEdgeRoute(
            "src", "t1", DagEdgeRoute.EdgeKind.material, gold, 4L, 12L,
            100f, 100f, 150f, 100f, 250f, 40f, 300f, 40f, false, DagNodeBox.DiffStatus.kept
        );
        DagEdgeRoute e2 = new DagEdgeRoute(
            "src", "t2", DagEdgeRoute.EdgeKind.material, gold, 4L, 12L,
            100f, 100f, 150f, 100f, 250f, 120f, 300f, 120f, false, DagNodeBox.DiffStatus.kept
        );
        DagEdgeRoute e3 = new DagEdgeRoute(
            "src", "t3", DagEdgeRoute.EdgeKind.material, gold, 4L, 12L,
            100f, 100f, 150f, 100f, 250f, 220f, 300f, 220f, false, DagNodeBox.DiffStatus.kept
        );
        float[] p1 = {100f, 100f, 200f, 100f, 200f, 40f, 300f, 40f};
        float[] p2 = {100f, 100f, 200f, 100f, 200f, 120f, 300f, 120f};
        float[] p3 = {100f, 100f, 200f, 100f, 200f, 220f, 300f, 220f};

        DagEdgeRenderer.PrecomputedPolyline poly1 = DagEdgeRenderer.PrecomputedPolyline.of(e1, p1);
        assertEquals(100f, poly1.minX(), 0.01f);
        assertEquals(300f, poly1.maxX(), 0.01f);
        assertEquals(40f, poly1.minY(), 0.01f);
        assertEquals(100f, poly1.maxY(), 0.01f);
        assertTrue(poly1.intersects(180f, 20f, 240f, 80f, 8f));
        assertFalse(poly1.intersects(600f, 600f, 900f, 900f, 8f));

        List<DagEdgeRenderer.SharedTrunkJunction> junctions = DagEdgeRenderer.precomputeSharedTrunkJunctions(
            List.of(e1, e2, e3),
            Map.of(e1, p1, e2, p2, e3, p3),
            DagLayoutMode.horizontalLr
        );
        assertEquals(1, junctions.size(), "middle branch tapping off shared trunk at x=200 should yield 1 precomputed junction");
        assertEquals(200f, junctions.get(0).x(), 0.1f);
        assertEquals(120f, junctions.get(0).y(), 0.1f);
    }

    @Test
    void dagRenderBatchBuffersTextAndDeferredClipsAndFiltersNearZeroAlpha() {
        DagRenderBatch batch = new DagRenderBatch();
        assertTrue(batch.isEmpty());

        batch.addText("visible", 10, 20, 0xFFFFFFFF, false);
        batch.addText(Component.literal("comp"), 12, 24, 0xFFCCCCCC, false);
        batch.addText("invisible_alpha_floor", 10, 20, 0x02FFFFFF, false);
        assertEquals(2, batch.textCount());

        batch.addTexture(OreUiTextures.Dark.card, 4, 4, 9, 9, 0xFFFFFFFF);
        batch.addTexture(OreUiTextures.Dark.card, 4, 4, 9, 9, 0x02FFFFFF);
        assertEquals(1, batch.textureCount());

        batch.withDeferredClip(0, 0, 100, 40, () -> {
            assertTrue(batch.isInsideClip());
            batch.addText("clipped", 4, 8, 0xFFFFFFFF, false);
            batch.addTexture(OreUiTextures.Dark.card, 8, 8, 9, 9, 0xFFFFFFFF);
        });
        assertFalse(batch.isInsideClip());
        assertEquals(3, batch.textCount());
        assertEquals(2, batch.textureCount());
        assertEquals(1, batch.clippedGroupCount());
        assertFalse(batch.isEmpty());

        batch.clear();
        assertTrue(batch.isEmpty());
        assertEquals(0, batch.textCount());
        assertEquals(0, batch.stackCount());
        assertEquals(0, batch.textureCount());
        assertEquals(0, batch.clippedGroupCount());
    }
}
