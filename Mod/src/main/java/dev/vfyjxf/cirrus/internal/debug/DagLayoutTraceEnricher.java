package dev.vfyjxf.cirrus.internal.debug;

import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.ui.workbench.flow.DagHitTester;
import dev.vfyjxf.cirrus.ui.workbench.layout.CriticalPathCalculator;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Computes full DAG layout geometry, orthogonal edge routing polylines, and quantitative
 * routing-quality metrics (crossings, node-edge overlaps, long skip-edges, edge lengths)
 * for {@link dev.vfyjxf.cirrus.planning.core.service.PlanningTraceRecorder}.
 */
public final class DagLayoutTraceEnricher {

    private DagLayoutTraceEnricher() {}

    public static @Nullable Map<String, Object> enrich(CompiledRecipeGraph graph, PlanningResult result) {
        if (result == null || result.paretoPlans().isEmpty()) {
            return null;
        }
        ProductionPlan primary = result.paretoPlans().get(0);
        return buildLayoutDump(primary, graph, DagLayoutMode.horizontalLr);
    }

    public static Map<String, Object> buildLayoutDump(
        ProductionPlan plan,
        CompiledRecipeGraph graph,
        DagLayoutMode mode
    ) {
        Set<String> criticalIds = CriticalPathCalculator.compute(plan).criticalStepIds();
        PlanDagLayoutResult layout = PlanDagLayout.compute(
            plan,
            null,
            graph,
            mode,
            Set.of(),
            Map.of(),
            criticalIds
        );
        Map<DagEdgeRoute, Float> channelRatios = DagHitTester.orthogonalChannelRatios(layout.edges(), mode);
        Map<DagEdgeRoute, float[]> routedPolylines = DagHitTester.computeOrthogonalPolylines(
            layout.edges(),
            layout.nodes(),
            mode
        );

        Map<String, DagNodeBox> nodeById = new HashMap<>(layout.nodes().size() * 2);
        TreeMap<Integer, Integer> layerCounts = new TreeMap<>();
        List<Map<String, Object>> nodesArr = new ArrayList<>(layout.nodes().size());
        for (DagNodeBox node : layout.nodes()) {
            nodeById.put(node.stepId(), node);
            layerCounts.merge(node.layer(), 1, Integer::sum);
            Map<String, Object> nObj = new LinkedHashMap<>();
            nObj.put("stepId", node.stepId());
            nObj.put("kind", node.step().getClass().getSimpleName());
            nObj.put("layer", node.layer());
            nObj.put("laneIndex", node.laneIndex());
            nObj.put("x", round2(node.x()));
            nObj.put("y", round2(node.y()));
            nObj.put("width", round2(node.width()));
            nObj.put("height", round2(node.height()));
            nodesArr.add(nObj);
        }

        int edgeCount = layout.edges().size();
        float[][] polylines = new float[edgeCount][];
        int longSkipEdges = 0;
        int maxLayerSpan = 0;
        int backEdges = 0;
        double totalEdgeLength = 0.0;
        double maxEdgeLength = 0.0;
        List<Map<String, Object>> edgesArr = new ArrayList<>(edgeCount);

        for (int i = 0; i < edgeCount; i++) {
            DagEdgeRoute edge = layout.edges().get(i);
            float ratio = channelRatios.getOrDefault(edge, 0.5f);
            float[] pts = routedPolylines.getOrDefault(edge, DagHitTester.orthogonalPoints(edge, ratio, mode, 0f, 0f));
            polylines[i] = pts;

            DagNodeBox fromNode = nodeById.get(edge.fromStepId());
            DagNodeBox toNode = nodeById.get(edge.toStepId());
            int fromLayer = fromNode != null ? fromNode.layer() : -1;
            int toLayer = toNode != null ? toNode.layer() : -1;
            int layerSpan = (fromLayer >= 0 && toLayer >= 0) ? Math.abs(toLayer - fromLayer) : 0;
            if (layerSpan > 1) {
                longSkipEdges++;
            }
            if (layerSpan > maxLayerSpan) {
                maxLayerSpan = layerSpan;
            }
            if (fromLayer >= 0 && toLayer >= 0 && toLayer <= fromLayer) {
                backEdges++;
            }

            double len = polylineLength(pts);
            totalEdgeLength += len;
            if (len > maxEdgeLength) {
                maxEdgeLength = len;
            }

            Map<String, Object> eObj = new LinkedHashMap<>();
            eObj.put("fromStepId", edge.fromStepId());
            eObj.put("toStepId", edge.toStepId());
            eObj.put("kind", edge.kind().name());
            if (edge.resource() != null) {
                eObj.put("resource", edge.resource().displayId());
            }
            eObj.put("amountFlow", edge.amountFlow());
            eObj.put("criticalPath", edge.criticalPath());
            eObj.put("fromLayer", fromLayer);
            eObj.put("toLayer", toLayer);
            eObj.put("layerSpan", layerSpan);
            eObj.put("channelRatio", round3(ratio));
            eObj.put("length", round2(len));
            eObj.put("x0", round2(edge.x0()));
            eObj.put("y0", round2(edge.y0()));
            eObj.put("x1", round2(edge.x1()));
            eObj.put("y1", round2(edge.y1()));
            List<Double> ptList = new ArrayList<>(pts.length);
            for (float v : pts) {
                ptList.add(round2(v));
            }
            eObj.put("points", ptList);
            edgesArr.add(eObj);
        }

        int straightCrossings = countStraightCrossings(layout.edges());
        int orthogonalCrossings = countOrthogonalCrossings(layout.edges(), polylines);
        int nodeEdgeOverlaps = countNodeEdgeOverlaps(layout.edges(), polylines, layout.nodes());

        int maxNodesPerLayer = 0;
        Map<String, Integer> layerDistObj = new LinkedHashMap<>();
        for (var e : layerCounts.entrySet()) {
            maxNodesPerLayer = Math.max(maxNodesPerLayer, e.getValue());
            layerDistObj.put(String.valueOf(e.getKey()), e.getValue());
        }

        double contentW = Math.max(0.0, layout.contentWidth());
        double contentH = Math.max(0.0, layout.contentHeight());

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("nodeCount", layout.nodes().size());
        metrics.put("edgeCount", edgeCount);
        metrics.put("layerCount", layerCounts.size());
        metrics.put("maxNodesPerLayer", maxNodesPerLayer);
        metrics.put("contentWidth", round2(contentW));
        metrics.put("contentHeight", round2(contentH));
        metrics.put("aspectRatio", contentH > 1.0 ? round2(contentW / contentH) : 0.0);
        metrics.put("longSkipEdgeCount", longSkipEdges);
        metrics.put("maxLayerSpan", maxLayerSpan);
        metrics.put("backEdgeCount", backEdges);
        metrics.put("straightEdgeCrossingCount", straightCrossings);
        metrics.put("orthogonalEdgeCrossingCount", orthogonalCrossings);
        metrics.put("nodeEdgeOverlapCount", nodeEdgeOverlaps);
        metrics.put("totalEdgeLength", round2(totalEdgeLength));
        metrics.put("avgEdgeLength", edgeCount > 0 ? round2(totalEdgeLength / edgeCount) : 0.0);
        metrics.put("maxEdgeLength", round2(maxEdgeLength));
        metrics.put("layerDistribution", layerDistObj);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("planId", plan.planId());
        out.put("layoutMode", mode.name());
        out.put("metrics", metrics);
        out.put("nodes", nodesArr);
        out.put("edges", edgesArr);
        return out;
    }

    private static double polylineLength(float[] pts) {
        double total = 0.0;
        int count = pts.length / 2;
        for (int i = 0; i < count - 1; i++) {
            total += Math.hypot(pts[(i + 1) * 2] - pts[i * 2], pts[(i + 1) * 2 + 1] - pts[i * 2 + 1]);
        }
        return total;
    }

    private static boolean sharesEndpoint(DagEdgeRoute a, DagEdgeRoute b) {
        return a.fromStepId().equals(b.fromStepId())
                || a.fromStepId().equals(b.toStepId())
                || a.toStepId().equals(b.fromStepId())
                || a.toStepId().equals(b.toStepId());
    }

    private static int countStraightCrossings(List<DagEdgeRoute> edges) {
        int n = edges.size();
        int crossings = 0;
        for (int i = 0; i < n; i++) {
            DagEdgeRoute a = edges.get(i);
            for (int j = i + 1; j < n; j++) {
                DagEdgeRoute b = edges.get(j);
                if (sharesEndpoint(a, b)) {
                    continue;
                }
                if (segmentsProperlyIntersect(a.x0(), a.y0(), a.x1(), a.y1(), b.x0(), b.y0(), b.x1(), b.y1())) {
                    crossings++;
                }
            }
        }
        return crossings;
    }

    private static int countOrthogonalCrossings(List<DagEdgeRoute> edges, float[][] polylines) {
        int n = edges.size();
        float[] minX = new float[n];
        float[] maxX = new float[n];
        float[] minY = new float[n];
        float[] maxY = new float[n];
        for (int i = 0; i < n; i++) {
            float[] pts = polylines[i];
            float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y0 = Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            for (int k = 0; k < pts.length; k += 2) {
                x0 = Math.min(x0, pts[k]);
                x1 = Math.max(x1, pts[k]);
                y0 = Math.min(y0, pts[k + 1]);
                y1 = Math.max(y1, pts[k + 1]);
            }
            minX[i] = x0;
            maxX[i] = x1;
            minY[i] = y0;
            maxY[i] = y1;
        }
        int crossings = 0;
        for (int i = 0; i < n; i++) {
            DagEdgeRoute a = edges.get(i);
            float[] pa = polylines[i];
            int countA = pa.length / 2;
            for (int j = i + 1; j < n; j++) {
                if (maxX[i] < minX[j] || maxX[j] < minX[i] || maxY[i] < minY[j] || maxY[j] < minY[i]) {
                    continue;
                }
                DagEdgeRoute b = edges.get(j);
                if (sharesEndpoint(a, b)) {
                    continue;
                }
                float[] pb = polylines[j];
                int countB = pb.length / 2;
                for (int sa = 0; sa < countA - 1; sa++) {
                    float ax0 = pa[sa * 2], ay0 = pa[sa * 2 + 1];
                    float ax1 = pa[(sa + 1) * 2], ay1 = pa[(sa + 1) * 2 + 1];
                    for (int sb = 0; sb < countB - 1; sb++) {
                        float bx0 = pb[sb * 2], by0 = pb[sb * 2 + 1];
                        float bx1 = pb[(sb + 1) * 2], by1 = pb[(sb + 1) * 2 + 1];
                        if (segmentsProperlyIntersect(ax0, ay0, ax1, ay1, bx0, by0, bx1, by1)) {
                            crossings++;
                        }
                    }
                }
            }
        }
        return crossings;
    }

    private static int countNodeEdgeOverlaps(List<DagEdgeRoute> edges, float[][] polylines, List<DagNodeBox> nodes) {
        int overlaps = 0;
        for (int i = 0; i < edges.size(); i++) {
            DagEdgeRoute edge = edges.get(i);
            float[] pts = polylines[i];
            int segs = pts.length / 2 - 1;
            for (DagNodeBox node : nodes) {
                if (node.stepId().equals(edge.fromStepId()) || node.stepId().equals(edge.toStepId())) {
                    continue;
                }
                float rx0 = node.x() + 1.0f;
                float ry0 = node.y() + 1.0f;
                float rx1 = node.maxX() - 1.0f;
                float ry1 = node.maxY() - 1.0f;
                for (int s = 0; s < segs; s++) {
                    if (segmentIntersectsRect(
                        pts[s * 2],
                        pts[s * 2 + 1],
                        pts[(s + 1) * 2],
                        pts[(s + 1) * 2 + 1],
                        rx0,
                        ry0,
                        rx1,
                        ry1
                    )) {
                        overlaps++;
                        break;
                    }
                }
            }
        }
        return overlaps;
    }

    private static boolean segmentsProperlyIntersect(
        float ax, float ay, float bx, float by,
        float cx, float cy, float dx, float dy
    ) {
        if (Math.max(ax, bx) < Math.min(cx, dx)
                || Math.max(cx, dx) < Math.min(ax, bx)
                || Math.max(ay, by) < Math.min(cy, dy)
                || Math.max(cy, dy) < Math.min(ay, by)) {
            return false;
        }
        double d1 = cross(cx, cy, dx, dy, ax, ay);
        double d2 = cross(cx, cy, dx, dy, bx, by);
        double d3 = cross(ax, ay, bx, by, cx, cy);
        double d4 = cross(ax, ay, bx, by, dx, dy);
        return ((d1 > 1e-3 && d2 < -1e-3) || (d1 < -1e-3 && d2 > 1e-3))
                && ((d3 > 1e-3 && d4 < -1e-3) || (d3 < -1e-3 && d4 > 1e-3));
    }

    private static double cross(float ox, float oy, float ax, float ay, float bx, float by) {
        return (double) (ax - ox) * (by - oy) - (double) (ay - oy) * (bx - ox);
    }

    private static boolean segmentIntersectsRect(
        float x0, float y0, float x1, float y1,
        float rx0, float ry0, float rx1, float ry1
    ) {
        if (Math.max(x0, x1) < rx0 || Math.min(x0, x1) > rx1 || Math.max(y0, y1) < ry0 || Math.min(y0, y1) > ry1) {
            return false;
        }
        if ((x0 >= rx0 && x0 <= rx1 && y0 >= ry0 && y0 <= ry1)
                || (x1 >= rx0 && x1 <= rx1 && y1 >= ry0 && y1 <= ry1)) {
            return true;
        }
        return segmentsProperlyIntersect(x0, y0, x1, y1, rx0, ry0, rx1, ry0)
                || segmentsProperlyIntersect(x0, y0, x1, y1, rx1, ry0, rx1, ry1)
                || segmentsProperlyIntersect(x0, y0, x1, y1, rx1, ry1, rx0, ry1)
                || segmentsProperlyIntersect(x0, y0, x1, y1, rx0, ry1, rx0, ry0);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
