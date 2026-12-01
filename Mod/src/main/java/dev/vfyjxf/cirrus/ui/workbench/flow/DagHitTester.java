package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure hit testing for canvas nodes, inline recipe slots and bezier edges.
 */
public final class DagHitTester {

    public static final double clickSlopPx = 3.0;
    public static final float edgeTolerancePx = 6.0f;
    public static final int bezierSamples = 24;
    public static final int slotSize = 18;
    public static final int slotGap = 2;
    public static final int slotPad = 6;
    public static final int panelGap = 2;
    public static final int panelHeight = 22;
    public static final int machineWidth = 16;

    private DagHitTester() {}

    public enum SlotSide {
        input, output, catalyst
    }

    public record RectF(float x, float y, float width, float height) {

        public static RectF of(float x, float y, float width, float height) {
            return new RectF(x, y, width, height);
        }

        public float maxX() {
            return x + width;
        }

        public float maxY() {
            return y + height;
        }

        public float centerX() {
            return x + width * 0.5f;
        }

        public float centerY() {
            return y + height * 0.5f;
        }

        public boolean contains(double px, double py) {
            return px >= x && px <= x + width && py >= y && py <= y + height;
        }

        public boolean intersects(RectF other) {
            return other != null && x < other.maxX() && maxX() > other.x && y < other.maxY() && maxY() > other.y;
        }

        public RectF inflated(float amount) {
            return new RectF(x - amount, y - amount, width + amount * 2.0f, height + amount * 2.0f);
        }
    }

    public record InlineSlot(
        String stepId,
        SlotSide side,
        int index,
        RectF bounds,
        @Nullable ComponentStackKey resource
    ) {}

    public static @Nullable DagNodeBox nodeAt(double worldX, double worldY, List<DagNodeBox> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return null;
        }
        for (DagNodeBox node : nodes) {
            for (DagNodeBox inner : node.innerLoopNodes()) {
                if (contains(inner, worldX, worldY)) {
                    return inner;
                }
            }
        }
        for (DagNodeBox node : nodes) {
            if (contains(node, worldX, worldY)) {
                return node;
            }
        }
        return null;
    }

    public static @Nullable DagNodeBox outerNodeOf(@Nullable DagNodeBox hit, List<DagNodeBox> nodes) {
        if (hit == null) {
            return null;
        }
        for (DagNodeBox node : nodes) {
            if (node == hit || node.stepId().equals(hit.stepId())) {
                return node;
            }
            for (DagNodeBox inner : node.innerLoopNodes()) {
                if (inner == hit || inner.stepId().equals(hit.stepId())) {
                    return node;
                }
            }
        }
        return hit;
    }

    public static boolean contains(DagNodeBox node, double worldX, double worldY) {
        return node != null
                && worldX >= node.x()
                && worldX <= node.maxX()
                && worldY >= node.y()
                && worldY <= node.maxY();
    }

    public static List<InlineSlot> inlineSlots(
        DagNodeBox node,
        List<ComponentStackKey> inputs,
        List<ComponentStackKey> outputs
    ) {
        if (node == null) {
            return List.of();
        }
        return inlineSlots(node, inputs == null ? 0 : inputs.size(), outputs == null ? 0 : outputs.size());
    }

    public static List<InlineSlot> inlineSlots(DagNodeBox node, int inputCount, int outputCount) {
        if (node == null) {
            return List.of();
        }
        int safeIn = Math.max(0, inputCount);
        int safeOut = Math.max(0, outputCount);
        List<InlineSlot> slots = new ArrayList<>(safeIn + safeOut);
        float panelY = node.maxY() + panelGap;
        float baseSlotY = panelY + (panelHeight - slotSize) * 0.5f;
        int step = slotSize + slotGap;
        // Partition available width symmetrically around center machine well so multi-input/output never overflows
        float halfSpan = Math.max(slotSize, (node.width() - slotPad * 2.0f - machineWidth - 8.0f) * 0.5f);
        int maxColsPerSide = Math.max(1, (int) Math.floor((halfSpan + slotGap) / step));
        for (int index = 0; index < safeIn; index++) {
            int col = index % maxColsPerSide;
            int row = index / maxColsPerSide;
            float x = node.x() + slotPad + col * step;
            float y = baseSlotY + row * step;
            slots.add(
                new InlineSlot(node.stepId(), SlotSide.input, index, new RectF(x, y, slotSize, slotSize), null)
            );
        }
        int outCols = Math.min(Math.max(1, safeOut), maxColsPerSide);
        for (int index = 0; index < safeOut; index++) {
            int col = index % maxColsPerSide;
            int row = index / maxColsPerSide;
            int rowCols = Math.min(outCols, safeOut - row * maxColsPerSide);
            float x = node.maxX() - slotPad - (rowCols - col) * step + slotGap;
            float y = baseSlotY + row * step;
            slots.add(
                new InlineSlot(node.stepId(), SlotSide.output, index, new RectF(x, y, slotSize, slotSize), null)
            );
        }
        return slots;
    }

    public static RectF inlinePanelBounds(DagNodeBox node) {
        if (node == null) {
            return new RectF(0, 0, 0, 0);
        }
        return new RectF(node.x(), node.maxY() + panelGap, node.width(), panelHeight);
    }

    public static RectF inlinePanelBounds(DagNodeBox node, int inputCount, int outputCount) {
        if (node == null) {
            return new RectF(0, 0, 0, 0);
        }
        int step = slotSize + slotGap;
        float halfSpan = Math.max(slotSize, (node.width() - slotPad * 2.0f - machineWidth - 8.0f) * 0.5f);
        int maxColsPerSide = Math.max(1, (int) Math.floor((halfSpan + slotGap) / step));
        int inRows = Math.max(1, (Math.max(0, inputCount) + maxColsPerSide - 1) / maxColsPerSide);
        int outRows = Math.max(1, (Math.max(0, outputCount) + maxColsPerSide - 1) / maxColsPerSide);
        int rows = Math.max(inRows, outRows);
        float height = Math.max(panelHeight, (panelHeight - slotSize) + rows * slotSize + Math.max(0, rows - 1) * slotGap);
        return new RectF(node.x(), node.maxY() + panelGap, node.width(), height);
    }

    public static RectF machineBounds(DagNodeBox node) {
        if (node == null) {
            return new RectF(0, 0, 0, 0);
        }
        RectF panel = inlinePanelBounds(node);
        return new RectF(
            panel.centerX() - machineWidth * 0.5f,
            panel.y() + (panelHeight - machineWidth) * 0.5f,
            machineWidth,
            machineWidth
        );
    }

    public static @Nullable InlineSlot slotAt(double worldX, double worldY, List<InlineSlot> slots) {
        if (slots == null) {
            return null;
        }
        for (InlineSlot slot : slots) {
            if (slot.bounds().contains(worldX, worldY)) {
                return slot;
            }
        }
        return null;
    }

    public static @Nullable DagEdgeRoute edgeAt(
        double screenX,
        double screenY,
        List<DagEdgeRoute> edges,
        DagViewport viewport,
        float tolerancePx,
        int samples
    ) {
        return edgeAt(
            screenX,
            screenY,
            edges,
            viewport,
            tolerancePx,
            samples,
            DagEdgeStyle.curved,
            DagLayoutMode.horizontalLr
        );
    }

    public static @Nullable DagEdgeRoute edgeAt(
        double screenX,
        double screenY,
        List<DagEdgeRoute> edges,
        DagViewport viewport,
        float tolerancePx,
        int samples,
        DagEdgeStyle style,
        DagLayoutMode layoutMode
    ) {
        return edgeAt(screenX, screenY, edges, viewport, tolerancePx, samples, style, layoutMode, null);
    }

    public static @Nullable DagEdgeRoute edgeAt(
        double screenX,
        double screenY,
        List<DagEdgeRoute> edges,
        DagViewport viewport,
        float tolerancePx,
        int samples,
        DagEdgeStyle style,
        DagLayoutMode layoutMode,
        @Nullable Map<DagEdgeRoute, Float> precomputedChannelRatios
    ) {
        if (edges == null || edges.isEmpty() || viewport == null) {
            return null;
        }
        DagEdgeStyle routing = style == null ? DagEdgeStyle.orthogonal : style;
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        int steps = Math.max(2, samples);
        float tolerance = Math.max(0.5f, tolerancePx);
        double worldMouseX = viewport.screenToWorldX(screenX);
        double worldMouseY = viewport.screenToWorldY(screenY);
        double worldMargin = tolerance / Math.max(0.05f, viewport.zoom()) + 28.0;
        DagEdgeRoute best = null;
        double bestDistance = Double.MAX_VALUE;
        Map<DagEdgeRoute, Float> channelRatios = routing == DagEdgeStyle.orthogonal
                ? (precomputedChannelRatios != null ? precomputedChannelRatios : orthogonalChannelRatios(edges, layout))
                : Map.of();
        for (DagEdgeRoute edge : edges) {
            float minX = Math.min(edge.x0(), edge.x1());
            float maxX = Math.max(edge.x0(), edge.x1());
            float minY = Math.min(edge.y0(), edge.y1());
            float maxY = Math.max(edge.y0(), edge.y1());
            if (routing == DagEdgeStyle.curved) {
                minX = Math.min(minX, Math.min(edge.cx0(), edge.cx1()));
                maxX = Math.max(maxX, Math.max(edge.cx0(), edge.cx1()));
                minY = Math.min(minY, Math.min(edge.cy0(), edge.cy1()));
                maxY = Math.max(maxY, Math.max(edge.cy0(), edge.cy1()));
            } else if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
                maxY += 24.0f;
            }
            if (worldMouseX < minX - worldMargin
                    || worldMouseX > maxX + worldMargin
                    || worldMouseY < minY - worldMargin
                    || worldMouseY > maxY + worldMargin) {
                continue;
            }
            if (routing == DagEdgeStyle.curved) {
                double previousX = viewport.worldToScreenX(bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), 0.0));
                double previousY = viewport.worldToScreenY(bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), 0.0));
                for (int index = 1; index <= steps; index++) {
                    double t = index / (double) steps;
                    double currentX = viewport.worldToScreenX(bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), t));
                    double currentY = viewport.worldToScreenY(bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), t));
                    double distance = distanceToSegment(screenX, screenY, previousX, previousY, currentX, currentY);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = edge;
                    }
                    previousX = currentX;
                    previousY = currentY;
                }
            } else {
                float[] pts = routing == DagEdgeStyle.orthogonal
                        ? orthogonalPoints(edge, channelRatios.getOrDefault(edge, 0.5f), layout, 0f, 0f)
                        : straightPoints(edge, layout, 0f, 0f);
                int count = pts.length / 2;
                for (int index = 0; index < count - 1; index++) {
                    double ax = viewport.worldToScreenX(pts[index * 2]);
                    double ay = viewport.worldToScreenY(pts[index * 2 + 1]);
                    double bx = viewport.worldToScreenX(pts[(index + 1) * 2]);
                    double by = viewport.worldToScreenY(pts[(index + 1) * 2 + 1]);
                    double distance = distanceToSegment(screenX, screenY, ax, ay, bx, by);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = edge;
                    }
                }
            }
        }
        return bestDistance <= tolerance ? best : null;
    }

    private static final float pcbIdealPitch = 5.5f;
    private static final float pcbCorridorInset = 12.0f;
    private static final float pcbHorizontalCorridorSpan = 62.0f;
    private static final float pcbVerticalCorridorSpan = 46.0f;
    private static final float pcbMinRatio = 0.04f;
    private static final float pcbMaxRatio = 0.96f;

    /**
     * Assigns compact PCB-style parallel tracks per target corridor using interval-graph coloring.
     * Edges from any upstream layer (adjacent or multi-layer skip, regardless of adaptive card
     * width) whose perpendicular segments overlap in the same corridor receive distinct tightly
     * spaced parallel tracks (~5.5px pitch), while non-overlapping edges reuse tracks cleanly.
     */
    public static Map<DagEdgeRoute, Float> orthogonalChannelRatios(List<DagEdgeRoute> edges, DagLayoutMode layoutMode) {
        if (edges == null || edges.isEmpty()) {
            return Map.of();
        }
        boolean vertical = layoutMode != null && layoutMode.isVertical();
        float maxCorridorSpan = vertical ? pcbVerticalCorridorSpan : pcbHorizontalCorridorSpan;
        float longSpanThreshold = vertical ? 160.0f : 240.0f;

        Map<DagEdgeRoute, Float> ratios = new IdentityHashMap<>(edges.size());
        Map<String, List<DagEdgeRoute>> corridors = new HashMap<>();
        for (DagEdgeRoute edge : edges) {
            if (edge == null) {
                continue;
            }
            if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
                ratios.put(edge, 0.5f);
                continue;
            }
            float a0 = vertical ? edge.y0() : edge.x0();
            float a1 = vertical ? edge.y1() : edge.x1();
            int dir = a1 >= a0 ? 1 : -1;
            // Group by target corridor column/row + travel direction so skip-layer and adjacent-layer
            // edges entering the same corridor coordinate their PCB parallel tracks together.
            String key = Math.round(a1 / 32.0f) + ":" + dir;
            corridors.computeIfAbsent(key, ignored -> new ArrayList<>()).add(edge);
        }

        Comparator<DagEdgeRoute> order = Comparator.comparingInt((DagEdgeRoute e) -> {
            float p0 = vertical ? e.x0() : e.y0();
            float p1 = vertical ? e.x1() : e.y1();
            return p1 >= p0 ? 0 : 1;
        }).thenComparingDouble((DagEdgeRoute e) -> {
            float p0 = vertical ? e.x0() : e.y0();
            float p1 = vertical ? e.x1() : e.y1();
            return p1 >= p0 ? p1 : -p1;
        }).thenComparingDouble((DagEdgeRoute e) -> {
            float p0 = vertical ? e.x0() : e.y0();
            float p1 = vertical ? e.x1() : e.y1();
            return Math.min(p0, p1);
        }).thenComparing(DagEdgeRoute::fromStepId).thenComparing(DagEdgeRoute::toStepId);

        for (List<DagEdgeRoute> corridor : corridors.values()) {
            if (corridor.size() <= 1) {
                ratios.put(corridor.get(0), 0.5f);
                continue;
            }
            corridor.sort(order);

            // Greedy interval-graph coloring on perpendicular intervals [min(p0, p1), max(p0, p1)].
            // Edges targeting the exact same step card also take distinct parallel lanes so fan-in
            // ribbons peel into the card cleanly without colliding.
            List<List<float[]>> trackIntervals = new ArrayList<>();
            List<Set<String>> trackTargets = new ArrayList<>();
            int[] assignedTrack = new int[corridor.size()];
            float intervalPad = 3.0f;
            for (int i = 0; i < corridor.size(); i++) {
                DagEdgeRoute edge = corridor.get(i);
                float p0 = vertical ? edge.x0() : edge.y0();
                float p1 = vertical ? edge.x1() : edge.y1();
                float lo = Math.min(p0, p1) - intervalPad;
                float hi = Math.max(p0, p1) + intervalPad;
                int chosen = -1;
                for (int t = 0; t < trackIntervals.size(); t++) {
                    boolean conflict = trackTargets.get(t).contains(edge.toStepId());
                    if (!conflict) {
                        for (float[] seg : trackIntervals.get(t)) {
                            if (lo < seg[1] && hi > seg[0]) {
                                conflict = true;
                                break;
                            }
                        }
                    }
                    if (!conflict) {
                        chosen = t;
                        break;
                    }
                }
                if (chosen < 0) {
                    chosen = trackIntervals.size();
                    trackIntervals.add(new ArrayList<>());
                    trackTargets.add(new HashSet<>());
                }
                trackIntervals.get(chosen).add(new float[]{lo, hi});
                trackTargets.get(chosen).add(edge.toStepId());
                assignedTrack[i] = chosen;
            }

            int trackCount = trackIntervals.size();
            float minAvailSpan = maxCorridorSpan;
            for (DagEdgeRoute edge : corridor) {
                float span = Math.abs(vertical ? edge.y1() - edge.y0() : edge.x1() - edge.x0());
                if (span > 24.0f) {
                    minAvailSpan = Math.min(minAvailSpan, Math.max(16.0f, span - pcbCorridorInset * 2.0f));
                }
            }
            float pitch = trackCount <= 1 ? 0.0f : Math.min(pcbIdealPitch, minAvailSpan / (float) (trackCount - 1));
            float totalBundleW = (trackCount - 1) * pitch;
            // Shared corridor anchor so adjacent-layer and skip-layer edges align on one unified PCB grid
            float bundleCenterDist = pcbCorridorInset + Math.max(totalBundleW * 0.5f, minAvailSpan * 0.5f);

            for (int i = 0; i < corridor.size(); i++) {
                DagEdgeRoute edge = corridor.get(i);
                float a0 = vertical ? edge.y0() : edge.x0();
                float a1 = vertical ? edge.y1() : edge.x1();
                float span = a1 - a0;
                float absSpan = Math.abs(span);
                if (absSpan < 2.0f) {
                    ratios.put(edge, 0.5f);
                    continue;
                }
                float sign = Math.signum(span);
                float distFromTarget = bundleCenterDist - totalBundleW * 0.5f + assignedTrack[i] * pitch;
                distFromTarget = Math.max(pcbCorridorInset, Math.min(absSpan - pcbCorridorInset, distFromTarget));
                float desiredMid = a1 - sign * distFromTarget;

                float ratio;
                if (absSpan > longSpanThreshold) {
                    ratio = 1.0f - (distFromTarget - pcbCorridorInset) / maxCorridorSpan;
                } else {
                    ratio = (desiredMid - a0) / span;
                }
                ratios.put(edge, Math.max(pcbMinRatio, Math.min(pcbMaxRatio, ratio)));
            }
        }
        return ratios;
    }

    public static float[] orthogonalPoints(DagEdgeRoute edge, DagLayoutMode layoutMode, float offsetX, float offsetY) {
        return orthogonalPoints(edge, 0.5f, layoutMode, offsetX, offsetY);
    }

    public static float[] orthogonalPoints(
        DagEdgeRoute edge,
        float channelRatio,
        DagLayoutMode layoutMode,
        float offsetX,
        float offsetY
    ) {
        float x0 = edge.x0() + offsetX;
        float y0 = edge.y0() + offsetY;
        float x1 = edge.x1() + offsetX;
        float y1 = edge.y1() + offsetY;
        if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
            float dropY = Math.max(y0, y1) + 22.0f;
            return chamferPolyline(new float[]{x0, y0, x0, dropY, x1, dropY, x1, y1}, 7.0f);
        }
        float ratio = Math.max(pcbMinRatio, Math.min(pcbMaxRatio, Float.isFinite(channelRatio) ? channelRatio : 0.5f));
        if (layoutMode != null && layoutMode.isVertical()) {
            if (Math.abs(x1 - x0) < 1.5f) {
                return new float[]{x0, y0, x1, y1};
            }
            float spanY = y1 - y0;
            float midY = Math.abs(spanY) > 160.0f
                    ? y1 - Math.signum(spanY) * (pcbCorridorInset + (1.0f - ratio) * pcbVerticalCorridorSpan)
                    : y0 + spanY * ratio;
            return chamferPolyline(new float[]{x0, y0, x0, midY, x1, midY, x1, y1}, 7.5f);
        }
        if (Math.abs(y1 - y0) < 1.5f) {
            return new float[]{x0, y0, x1, y1};
        }
        float spanX = x1 - x0;
        float midX = Math.abs(spanX) > 240.0f
                ? x1 - Math.signum(spanX) * (pcbCorridorInset + (1.0f - ratio) * pcbHorizontalCorridorSpan)
                : x0 + spanX * ratio;
        return chamferPolyline(new float[]{x0, y0, midX, y0, midX, y1, x1, y1}, 7.5f);
    }

    public static float[] straightPoints(DagEdgeRoute edge, DagLayoutMode layoutMode, float offsetX, float offsetY) {
        float x0 = edge.x0() + offsetX;
        float y0 = edge.y0() + offsetY;
        float x1 = edge.x1() + offsetX;
        float y1 = edge.y1() + offsetY;
        if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
            float dropY = Math.max(y0, y1) + 22.0f;
            return chamferPolyline(new float[]{x0, y0, x0, dropY, x1, dropY, x1, y1}, 7.0f);
        }
        if (layoutMode != null && layoutMode.isVertical()) {
            float dy = y1 - y0;
            if (Math.abs(x1 - x0) < 1.5f || Math.abs(dy) < 20.0f) {
                return new float[]{x0, y0, x1, y1};
            }
            float stub = Math.min(11.0f, Math.abs(dy) * 0.22f) * Math.signum(dy);
            return new float[]{x0, y0, x0, y0 + stub, x1, y1 - stub, x1, y1};
        }
        float dx = x1 - x0;
        if (Math.abs(y1 - y0) < 1.5f || Math.abs(dx) < 20.0f) {
            return new float[]{x0, y0, x1, y1};
        }
        float stub = Math.min(11.0f, Math.abs(dx) * 0.22f) * Math.signum(dx);
        return new float[]{x0, y0, x0 + stub, y0, x1 - stub, y1, x1, y1};
    }

    public static float[] chamferPolyline(float[] pts, float maxChamfer) {
        int count = pts.length / 2;
        if (count < 3 || maxChamfer <= 0.5f) {
            return pts;
        }
        List<Float> out = new ArrayList<>(pts.length + 8);
        out.add(pts[0]);
        out.add(pts[1]);
        for (int index = 1; index < count - 1; index++) {
            float px = pts[(index - 1) * 2];
            float py = pts[(index - 1) * 2 + 1];
            float cx = pts[index * 2];
            float cy = pts[index * 2 + 1];
            float nx = pts[(index + 1) * 2];
            float ny = pts[(index + 1) * 2 + 1];
            float dx0 = cx - px;
            float dy0 = cy - py;
            float dx1 = nx - cx;
            float dy1 = ny - cy;
            float len0 = (float) Math.hypot(dx0, dy0);
            float len1 = (float) Math.hypot(dx1, dy1);
            float chamfer = Math.min(maxChamfer, Math.min(len0, len1) * 0.38f);
            if (chamfer < 1.2f) {
                out.add(cx);
                out.add(cy);
                continue;
            }
            out.add(cx - (dx0 / len0) * chamfer);
            out.add(cy - (dy0 / len0) * chamfer);
            out.add(cx + (dx1 / len1) * chamfer);
            out.add(cy + (dy1 / len1) * chamfer);
        }
        out.add(pts[(count - 1) * 2]);
        out.add(pts[(count - 1) * 2 + 1]);
        float[] result = new float[out.size()];
        for (int i = 0; i < out.size(); i++) {
            result[i] = out.get(i);
        }
        return result;
    }

    public static boolean isClick(double deltaX, double deltaY) {
        return Math.abs(deltaX) <= clickSlopPx && Math.abs(deltaY) <= clickSlopPx;
    }

    public static float[] bezierPoint(DagEdgeRoute edge, double t) {
        double clamped = Math.max(0.0, Math.min(1.0, t));
        return new float[]{(float) bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), clamped),
                (float) bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), clamped)};
    }

    public static float pathLength(DagEdgeRoute edge, int samples) {
        if (edge == null) {
            return 0.0f;
        }
        int steps = Math.max(2, samples);
        double length = 0.0;
        double previousX = bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), 0.0);
        double previousY = bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), 0.0);
        for (int index = 1; index <= steps; index++) {
            double t = index / (double) steps;
            double currentX = bezier(edge.x0(), edge.cx0(), edge.cx1(), edge.x1(), t);
            double currentY = bezier(edge.y0(), edge.cy0(), edge.cy1(), edge.y1(), t);
            length += Math.hypot(currentX - previousX, currentY - previousY);
            previousX = currentX;
            previousY = currentY;
        }
        return (float) length;
    }

    public static double bezier(double p0, double p1, double p2, double p3, double t) {
        double inverse = 1.0 - t;
        return inverse * inverse * inverse * p0
                + 3.0 * inverse * inverse * t * p1
                + 3.0 * inverse * t * t * p2
                + t * t * t * p3;
    }

    private static double distanceToSegment(double px, double py, double x0, double y0, double x1, double y1) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double lengthSquared = dx * dx + dy * dy;
        if (lengthSquared <= 1.0e-9) {
            return Math.hypot(px - x0, py - y0);
        }
        double t = ((px - x0) * dx + (py - y0) * dy) / lengthSquared;
        double clamped = Math.max(0.0, Math.min(1.0, t));
        return Math.hypot(px - (x0 + clamped * dx), py - (y0 + clamped * dy));
    }
}
