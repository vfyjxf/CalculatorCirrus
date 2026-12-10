package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable spatial grid & precomputed edge-geometry index built once per layout/route change.
 *
 * <p>Eliminates per-frame O(N)/O(E) linear scans in mouse hover hit-testing, tooltip degree
 * counting, viewport culling, and edge polyline recomputation on ATM-Star-scale plans (1,500+
 * steps / 3,000+ edges).
 */
public final class DagSpatialIndex {

    public static final DagSpatialIndex empty = new DagSpatialIndex(
        Map.of(),
        Map.of(),
        List.of(),
        new DagEdgeRenderer.PrecomputedPolyline[0],
        Map.of(),
        List.of(),
        new Long2ObjectOpenHashMap<>(0),
        new Long2ObjectOpenHashMap<>(0),
        new int[0],
        DagEdgeStyle.orthogonal
    );

    private static final float cellSize = 256.0f;
    private static final int maxEdgeCellsPerEdge = 20;

    private final Map<String, DagNodeBox> nodeById;
    private final Map<String, int[]> nodeDegrees;
    private final List<DagEdgeRoute> edges;
    private final DagEdgeRenderer.PrecomputedPolyline[] edgePolylines;
    private final Map<DagEdgeRoute, DagEdgeRenderer.PrecomputedPolyline> polyByEdge;
    private final List<DagEdgeRenderer.SharedTrunkJunction> trunkJunctions;
    private final Long2ObjectOpenHashMap<List<DagNodeBox>> nodeCells;
    private final Long2ObjectOpenHashMap<IntArrayList> edgeCells;
    private final int[] longEdgeIndices;
    private final DagEdgeStyle edgeStyle;

    private DagSpatialIndex(
        Map<String, DagNodeBox> nodeById,
        Map<String, int[]> nodeDegrees,
        List<DagEdgeRoute> edges,
        DagEdgeRenderer.PrecomputedPolyline[] edgePolylines,
        Map<DagEdgeRoute, DagEdgeRenderer.PrecomputedPolyline> polyByEdge,
        List<DagEdgeRenderer.SharedTrunkJunction> trunkJunctions,
        Long2ObjectOpenHashMap<List<DagNodeBox>> nodeCells,
        Long2ObjectOpenHashMap<IntArrayList> edgeCells,
        int[] longEdgeIndices,
        DagEdgeStyle edgeStyle
    ) {
        this.nodeById = nodeById;
        this.nodeDegrees = nodeDegrees;
        this.edges = edges;
        this.edgePolylines = edgePolylines;
        this.polyByEdge = polyByEdge;
        this.trunkJunctions = trunkJunctions;
        this.nodeCells = nodeCells;
        this.edgeCells = edgeCells;
        this.longEdgeIndices = longEdgeIndices;
        this.edgeStyle = edgeStyle;
    }

    public static DagSpatialIndex build(
        PlanDagLayoutResult layout,
        DagEdgeStyle style,
        DagLayoutMode layoutMode,
        Map<DagEdgeRoute, Float> channelRatios,
        Map<DagEdgeRoute, float[]> orthogonalRoutes
    ) {
        if (layout == null || layout.isEmpty()) {
            return empty;
        }
        DagEdgeStyle routing = style == null ? DagEdgeStyle.orthogonal : style;
        DagLayoutMode mode = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        List<DagNodeBox> nodes = layout.nodes();
        List<DagEdgeRoute> edges = layout.edges();

        Map<String, DagNodeBox> nodeById = new HashMap<>(nodes.size() * 2);
        Long2ObjectOpenHashMap<List<DagNodeBox>> nodeCells = new Long2ObjectOpenHashMap<>(Math.max(16, nodes.size()));
        for (int i = 0; i < nodes.size(); i++) {
            DagNodeBox node = nodes.get(i);
            nodeById.put(node.stepId(), node);
            List<DagNodeBox> inner = node.innerLoopNodes();
            for (int j = 0; j < inner.size(); j++) {
                DagNodeBox child = inner.get(j);
                nodeById.put(child.stepId(), child);
            }
            int cX0 = cellOf(node.x());
            int cX1 = cellOf(node.maxX());
            int cY0 = cellOf(node.y());
            int cY1 = cellOf(node.maxY());
            for (int cx = cX0; cx <= cX1; cx++) {
                for (int cy = cY0; cy <= cY1; cy++) {
                    long ck = cellKey(cx, cy);
                    List<DagNodeBox> list = nodeCells.get(ck);
                    if (list == null) {
                        list = new ArrayList<>(4);
                        nodeCells.put(ck, list);
                    }
                    list.add(node);
                }
            }
        }

        Map<String, int[]> degrees = new HashMap<>(nodes.size() * 2);
        int edgeCount = edges.size();
        DagEdgeRenderer.PrecomputedPolyline[] polylines = new DagEdgeRenderer.PrecomputedPolyline[edgeCount];
        Map<DagEdgeRoute, DagEdgeRenderer.PrecomputedPolyline> polyByEdge = new IdentityHashMap<>(edgeCount);
        Long2ObjectOpenHashMap<IntArrayList> edgeCells = new Long2ObjectOpenHashMap<>(Math.max(16, edgeCount));
        IntArrayList longEdges = new IntArrayList(Math.max(8, edgeCount / 8));

        for (int i = 0; i < edgeCount; i++) {
            DagEdgeRoute edge = edges.get(i);
            degrees.computeIfAbsent(edge.toStepId(), ignored -> new int[2])[0]++;
            degrees.computeIfAbsent(edge.fromStepId(), ignored -> new int[2])[1]++;

            float[] pts = resolvePoints(edge, routing, mode, channelRatios, orthogonalRoutes);
            DagEdgeRenderer.PrecomputedPolyline poly = DagEdgeRenderer.PrecomputedPolyline.of(edge, pts);
            polylines[i] = poly;
            polyByEdge.put(edge, poly);

            int cX0 = cellOf(poly.minX());
            int cX1 = cellOf(poly.maxX());
            int cY0 = cellOf(poly.minY());
            int cY1 = cellOf(poly.maxY());
            long spanCells = (long) (cX1 - cX0 + 1) * (long) (cY1 - cY0 + 1);
            if (spanCells > maxEdgeCellsPerEdge) {
                longEdges.add(i);
            } else {
                for (int cx = cX0; cx <= cX1; cx++) {
                    for (int cy = cY0; cy <= cY1; cy++) {
                        long ck = cellKey(cx, cy);
                        IntArrayList list = edgeCells.get(ck);
                        if (list == null) {
                            list = new IntArrayList(6);
                            edgeCells.put(ck, list);
                        }
                        list.add(i);
                    }
                }
            }
        }

        int[] longArr = longEdges.toIntArray();

        List<DagEdgeRenderer.SharedTrunkJunction> junctions = routing == DagEdgeStyle.orthogonal
                ? DagEdgeRenderer.precomputeSharedTrunkJunctions(edges, orthogonalRoutes, mode)
                : List.of();

        return new DagSpatialIndex(
            nodeById,
            degrees,
            edges,
            polylines,
            polyByEdge,
            junctions,
            nodeCells,
            edgeCells,
            longArr,
            routing
        );
    }

    private static float[] resolvePoints(
        DagEdgeRoute edge,
        DagEdgeStyle style,
        DagLayoutMode mode,
        Map<DagEdgeRoute, Float> channelRatios,
        Map<DagEdgeRoute, float[]> orthogonalRoutes
    ) {
        if (style == DagEdgeStyle.orthogonal) {
            float[] cached = orthogonalRoutes == null ? null : orthogonalRoutes.get(edge);
            if (cached != null) {
                return cached;
            }
            float ratio = channelRatios == null ? 0.5f : channelRatios.getOrDefault(edge, 0.5f);
            return DagHitTester.orthogonalPoints(edge, ratio, mode, 0.0f, 0.0f);
        }
        if (style == DagEdgeStyle.straight) {
            return DagHitTester.straightPoints(edge, mode, 0.0f, 0.0f);
        }
        int segments = DagHitTester.bezierSamples;
        float[] pts = new float[(segments + 1) * 2];
        for (int i = 0; i <= segments; i++) {
            double t = i / (double) segments;
            pts[i * 2] = (float) DagHitTester.bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), t);
            pts[i * 2 + 1] = (float) DagHitTester.bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), t);
        }
        return pts;
    }

    public DagEdgeStyle edgeStyle() {
        return edgeStyle;
    }

    public @Nullable DagNodeBox nodeById(String stepId) {
        return nodeById.get(stepId);
    }

    public int upstreamCount(String stepId) {
        int[] pair = nodeDegrees.get(stepId);
        return pair == null ? 0 : pair[0];
    }

    public int downstreamCount(String stepId) {
        int[] pair = nodeDegrees.get(stepId);
        return pair == null ? 0 : pair[1];
    }

    public int edgeCount() {
        return edges.size();
    }

    public DagEdgeRoute edgeAtIndex(int index) {
        return edges.get(index);
    }

    public DagEdgeRenderer.PrecomputedPolyline polylineAtIndex(int index) {
        return edgePolylines[index];
    }

    public DagEdgeRenderer.@Nullable PrecomputedPolyline polylineOf(DagEdgeRoute edge) {
        return polyByEdge.get(edge);
    }

    public List<DagEdgeRenderer.SharedTrunkJunction> trunkJunctions() {
        return trunkJunctions;
    }

    /**
     * O(1) cell-indexed hit test matching {@link DagHitTester#nodeAt(double, double, List)}
     * precedence (inner loop nodes checked before outer nodes).
     */
    public @Nullable DagNodeBox nodeAt(double worldX, double worldY) {
        List<DagNodeBox> candidates = nodeCells.get(cellKey(cellOf((float) worldX), cellOf((float) worldY)));
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        for (int i = 0; i < candidates.size(); i++) {
            DagNodeBox node = candidates.get(i);
            List<DagNodeBox> inner = node.innerLoopNodes();
            for (int j = 0; j < inner.size(); j++) {
                DagNodeBox child = inner.get(j);
                if (DagHitTester.contains(child, worldX, worldY)) {
                    return child;
                }
            }
        }
        for (int i = 0; i < candidates.size(); i++) {
            DagNodeBox node = candidates.get(i);
            if (DagHitTester.contains(node, worldX, worldY)) {
                return node;
            }
        }
        return null;
    }

    /**
     * Cell-indexed edge hit test matching {@link DagHitTester#edgeAt} accuracy while testing only
     * nearby candidate polylines instead of scanning all edges.
     */
    public @Nullable DagEdgeRoute edgeAt(
        double screenX,
        double screenY,
        DagViewport viewport,
        float tolerancePx
    ) {
        if (edges.isEmpty() || viewport == null) {
            return null;
        }
        float tolerance = Math.max(0.5f, tolerancePx);
        double worldMouseX = viewport.screenToWorldX(screenX);
        double worldMouseY = viewport.screenToWorldY(screenY);
        double worldMargin = tolerance / Math.max(0.05f, viewport.zoom()) + 12.0;

        int cX0 = cellOf((float) (worldMouseX - worldMargin));
        int cX1 = cellOf((float) (worldMouseX + worldMargin));
        int cY0 = cellOf((float) (worldMouseY - worldMargin));
        int cY1 = cellOf((float) (worldMouseY + worldMargin));

        DagEdgeRoute best = null;
        double bestDist = Double.MAX_VALUE;

        for (int cx = cX0; cx <= cX1; cx++) {
            for (int cy = cY0; cy <= cY1; cy++) {
                IntArrayList list = edgeCells.get(cellKey(cx, cy));
                if (list == null) {
                    continue;
                }
                for (int i = 0, sz = list.size(); i < sz; i++) {
                    int idx = list.getInt(i);
                    double d = edgeDistance(idx, screenX, screenY, worldMouseX, worldMouseY, worldMargin, viewport);
                    if (d < bestDist) {
                        bestDist = d;
                        best = edges.get(idx);
                    }
                }
            }
        }
        for (int i = 0; i < longEdgeIndices.length; i++) {
            int idx = longEdgeIndices[i];
            double d = edgeDistance(idx, screenX, screenY, worldMouseX, worldMouseY, worldMargin, viewport);
            if (d < bestDist) {
                bestDist = d;
                best = edges.get(idx);
            }
        }
        return bestDist <= tolerance ? best : null;
    }

    private double edgeDistance(
        int idx,
        double screenX,
        double screenY,
        double worldMouseX,
        double worldMouseY,
        double worldMargin,
        DagViewport viewport
    ) {
        DagEdgeRenderer.PrecomputedPolyline poly = edgePolylines[idx];
        if (worldMouseX < poly.minX() - worldMargin
                || worldMouseX > poly.maxX() + worldMargin
                || worldMouseY < poly.minY() - worldMargin
                || worldMouseY > poly.maxY() + worldMargin) {
            return Double.MAX_VALUE;
        }
        float[] pts = poly.pts;
        int count = pts.length / 2;
        double best = Double.MAX_VALUE;
        for (int s = 0; s < count - 1; s++) {
            double ax = viewport.worldToScreenX(pts[s * 2]);
            double ay = viewport.worldToScreenY(pts[s * 2 + 1]);
            double bx = viewport.worldToScreenX(pts[(s + 1) * 2]);
            double by = viewport.worldToScreenY(pts[(s + 1) * 2 + 1]);
            double d = distanceToSegment(screenX, screenY, ax, ay, bx, by);
            if (d < best) {
                best = d;
            }
        }
        return best;
    }

    private static double distanceToSegment(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double lenSq = dx * dx + dy * dy;
        if (lenSq <= 1e-9) {
            return Math.hypot(px - ax, py - ay);
        }
        double t = Math.max(0.0, Math.min(1.0, ((px - ax) * dx + (py - ay) * dy) / lenSq));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    private static int cellOf(float worldCoord) {
        return (int) Math.floor(worldCoord / cellSize);
    }

    private static long cellKey(int cx, int cy) {
        return (((long) cx) << 32) ^ (cy & 0xFFFFFFFFL);
    }
}
