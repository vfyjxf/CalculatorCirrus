package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleChamberGeometry;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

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
        return edgeAt(
            screenX,
            screenY,
            edges,
            viewport,
            tolerancePx,
            samples,
            style,
            layoutMode,
            precomputedChannelRatios,
            null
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
        DagLayoutMode layoutMode,
        @Nullable Map<DagEdgeRoute, Float> precomputedChannelRatios,
        @Nullable Map<DagEdgeRoute, float[]> precomputedPolylines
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
        Map<DagEdgeRoute, Float> channelRatios = (routing == DagEdgeStyle.orthogonal && precomputedPolylines == null)
                ? (precomputedChannelRatios != null ? precomputedChannelRatios : orthogonalChannelRatios(edges, layout))
                : Map.of();
        for (DagEdgeRoute edge : edges) {
            float[] cachedPts = (routing == DagEdgeStyle.orthogonal && precomputedPolylines != null)
                    ? precomputedPolylines.get(edge)
                    : null;
            float minX = Math.min(edge.x0(), edge.x1());
            float maxX = Math.max(edge.x0(), edge.x1());
            float minY = Math.min(edge.y0(), edge.y1());
            float maxY = Math.max(edge.y0(), edge.y1());
            if (cachedPts != null && cachedPts.length >= 4) {
                for (int k = 0; k < cachedPts.length; k += 2) {
                    minX = Math.min(minX, cachedPts[k]);
                    maxX = Math.max(maxX, cachedPts[k]);
                    minY = Math.min(minY, cachedPts[k + 1]);
                    maxY = Math.max(maxY, cachedPts[k + 1]);
                }
            } else if (routing == DagEdgeStyle.curved) {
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
                float[] pts = cachedPts != null
                        ? cachedPts
                        : (routing == DagEdgeStyle.orthogonal
                                ? orthogonalPoints(edge, channelRatios.getOrDefault(edge, 0.5f), layout, 0f, 0f)
                                : straightPoints(edge, layout, 0f, 0f));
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

    private static final float busIdealPitch = 7.5f;
    private static final float busAlleyPitch = 7.0f;
    private static final float minHorizontalTrackGap = 5.5f;
    private static final float relaxedHorizontalTrackGap = 4.5f;
    private static final float cardClearanceP = 4.5f;
    private static final float busMaxDetour = 960.0f;

    private enum RouteKind {
        straight, late3, early3, bus5, loopBack
    }

    private static final class PlannedEdgeRoute {
        final DagEdgeRoute edge;
        final String busKey;
        final float a0, p0, a1, p1;
        RouteKind routeKind;
        int fromLayerPos = -1;
        int toLayerPos = -1;
        int exitCorridorKey;
        int entryCorridorKey;
        float exitTrackA;
        float entryTrackA;
        float busP;

        PlannedEdgeRoute(DagEdgeRoute edge, String busKey, float a0, float p0, float a1, float p1) {
            this.edge = edge;
            this.busKey = busKey;
            this.a0 = a0;
            this.p0 = p0;
            this.a1 = a1;
            this.p1 = p1;
            this.routeKind = RouteKind.late3;
        }
    }

    private record HorizontalTrack(int busId, float p, float aLo, float aHi) {}

    /**
     * Global spatial registry for multi-column horizontal runs so distinct buses never overlap
     * horizontally, while same-source/same-resource edges can cleanly share a single horizontal trunk.
     */
    private static final class HorizontalTrackRegistry {
        private static final int bucketSize = 8;
        private final Int2ObjectOpenHashMap<ArrayList<HorizontalTrack>> byBand = new Int2ObjectOpenHashMap<>(256);
        private final Int2ObjectOpenHashMap<ArrayList<HorizontalTrack>> byBus = new Int2ObjectOpenHashMap<>(128);
        private final Object2IntOpenHashMap<String> busKeyToId = new Object2IntOpenHashMap<>(128);
        private int nextBusId = 1;

        HorizontalTrackRegistry() {
            busKeyToId.defaultReturnValue(-1);
        }

        int busId(String busKey) {
            int id = busKeyToId.getInt(busKey);
            if (id < 0) {
                id = nextBusId++;
                busKeyToId.put(busKey, id);
            }
            return id;
        }

        boolean hasConflict(float p, float aLo, float aHi, String busKey, float minGap) {
            return hasConflict(p, aLo, aHi, busKeyToId.getInt(busKey), minGap);
        }

        boolean hasConflict(float p, float aLo, float aHi, int busId, float minGap) {
            float lo = Math.min(aLo, aHi) - 4.0f;
            float hi = Math.max(aLo, aHi) + 4.0f;
            int minB = Math.floorDiv((int) Math.floor(p - minGap), bucketSize);
            int maxB = Math.floorDiv((int) Math.ceil(p + minGap), bucketSize);
            for (int b = minB; b <= maxB; b++) {
                ArrayList<HorizontalTrack> list = byBand.get(b);
                if (list == null) {
                    continue;
                }
                for (int i = 0, sz = list.size(); i < sz; i++) {
                    HorizontalTrack t = list.get(i);
                    if (Math.abs(t.p - p) < minGap && lo < t.aHi && hi > t.aLo && t.busId != busId) {
                        return true;
                    }
                }
            }
            return false;
        }

        float findReusableBusTrack(
            String busKey,
            float aLo,
            float aHi,
            float p0,
            float p1,
            SpanObstacles obs
        ) {
            int id = busKeyToId.getInt(busKey);
            if (id < 0) {
                return Float.NaN;
            }
            ArrayList<HorizontalTrack> existing = byBus.get(id);
            if (existing == null || existing.isEmpty()) {
                return Float.NaN;
            }
            float lo = Math.min(aLo, aHi);
            float hi = Math.max(aLo, aHi);
            float baseSpan = Math.abs(p1 - p0);
            float bestP = Float.NaN;
            float bestDetour = Float.POSITIVE_INFINITY;
            for (int i = 0, sz = existing.size(); i < sz; i++) {
                HorizontalTrack t = existing.get(i);
                if (hi < t.aLo - 360.0f || lo > t.aHi + 360.0f) {
                    continue;
                }
                float detour = (Math.abs(t.p - p0) + Math.abs(t.p - p1)) - baseSpan;
                if (detour > busMaxDetour || detour >= bestDetour) {
                    continue;
                }
                if (obs.countHits(t.p) == 0) {
                    bestDetour = detour;
                    bestP = t.p;
                }
            }
            return bestP;
        }

        float findReusableBusTrack(
            String busKey,
            float aLo,
            float aHi,
            float p0,
            float p1,
            List<DagNodeBox> intermediates,
            boolean vertical
        ) {
            int id = busKeyToId.getInt(busKey);
            if (id < 0) {
                return Float.NaN;
            }
            ArrayList<HorizontalTrack> existing = byBus.get(id);
            if (existing == null || existing.isEmpty()) {
                return Float.NaN;
            }
            float lo = Math.min(aLo, aHi);
            float hi = Math.max(aLo, aHi);
            float baseSpan = Math.abs(p1 - p0);
            float bestP = Float.NaN;
            float bestDetour = Float.POSITIVE_INFINITY;
            for (int i = 0, sz = existing.size(); i < sz; i++) {
                HorizontalTrack t = existing.get(i);
                // Only share a horizontal trunk when the spans overlap or chain closely
                if (hi < t.aLo - 360.0f || lo > t.aHi + 360.0f) {
                    continue;
                }
                float detour = (Math.abs(t.p - p0) + Math.abs(t.p - p1)) - baseSpan;
                if (detour > busMaxDetour || detour >= bestDetour) {
                    continue;
                }
                if (countPerpHits(t.p, lo, hi, intermediates, vertical) == 0) {
                    bestDetour = detour;
                    bestP = t.p;
                }
            }
            return bestP;
        }

        void register(String busKey, float p, float aLo, float aHi) {
            float lo = Math.min(aLo, aHi);
            float hi = Math.max(aLo, aHi);
            if (hi - lo < 2.0f) {
                return;
            }
            int id = busId(busKey);
            HorizontalTrack track = new HorizontalTrack(id, p, lo, hi);
            int band = Math.floorDiv(Math.round(p), bucketSize);
            ArrayList<HorizontalTrack> bandList = byBand.get(band);
            if (bandList == null) {
                bandList = new ArrayList<>(4);
                byBand.put(band, bandList);
            }
            bandList.add(track);
            ArrayList<HorizontalTrack> busList = byBus.get(id);
            if (busList == null) {
                busList = new ArrayList<>(2);
                byBus.put(id, busList);
            }
            busList.add(track);
        }
    }

    /** Pre-sorted & pre-merged obstacle intervals cached per intermediate layer span {@code [minPos, maxPos]}. */
    private static final class SpanObstacles {
        private static final float clearanceDelta = cardClearanceP - 1.5f;
        static final SpanObstacles empty = new SpanObstacles(
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            new float[0],
            new float[0],
            new float[0],
            new float[0],
            new float[0]
        );

        final float minA;
        final float maxA;
        final float[] mergedLo;
        final float[] mergedHi;
        final float[] hitLoP;
        final float[] hitHiP;
        final float[] hitPrefixMaxHi;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly") // private immutable cache owning freshly built primitive arrays
        SpanObstacles(
            float minA,
            float maxA,
            float[] mergedLo,
            float[] mergedHi,
            float[] hitLoP,
            float[] hitHiP,
            float[] hitPrefixMaxHi
        ) {
            this.minA = minA;
            this.maxA = maxA;
            this.mergedLo = mergedLo;
            this.mergedHi = mergedHi;
            this.hitLoP = hitLoP;
            this.hitHiP = hitHiP;
            this.hitPrefixMaxHi = hitPrefixMaxHi;
        }

        int countHits(float pVal) {
            int n = hitLoP.length;
            if (n == 0) {
                return 0;
            }
            int lo = 0;
            int hi = n - 1;
            int pos = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (hitLoP[mid] <= pVal) {
                    pos = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            int hits = 0;
            for (int i = pos; i >= 0; i--) {
                if (hitPrefixMaxHi[i] < pVal) {
                    break;
                }
                if (hitHiP[i] >= pVal) {
                    hits++;
                }
            }
            return hits;
        }
    }

    /** Reusable primitive scratch arrays for zero-allocation horizontal track searching. */
    private static final class TrackSearchScratch {
        final ArrayList<DagNodeBox> intermediates = new ArrayList<>(64);
        float[] blockedLo = new float[64];
        float[] blockedHi = new float[64];
        float[] mergedLo = new float[64];
        float[] mergedHi = new float[64];

        void ensureBlockedCapacity(int needed) {
            if (needed <= blockedLo.length) return;
            int cap = Math.max(needed, blockedLo.length * 2);
            blockedLo = Arrays.copyOf(blockedLo, cap);
            blockedHi = Arrays.copyOf(blockedHi, cap);
        }

        void ensureMergedCapacity(int needed) {
            if (needed <= mergedLo.length) return;
            int cap = Math.max(needed, mergedLo.length * 2);
            mergedLo = Arrays.copyOf(mergedLo, cap);
            mergedHi = Arrays.copyOf(mergedHi, cap);
        }
    }

    private record CorridorSpan(float lo, float hi) {
        float mid() {
            return (lo + hi) * 0.5f;
        }

        float width() {
            return Math.max(0.0f, hi - lo);
        }
    }

    private static final class VerticalBus {
        final String busKey;
        final List<PlannedEdgeRoute> legs = new ArrayList<>(2);
        final List<Boolean> isExit = new ArrayList<>(2);
        final List<String> targetStepIds = new ArrayList<>(2);
        float minP = Float.POSITIVE_INFINITY;
        float maxP = Float.NEGATIVE_INFINITY;
        float sumTargetP = 0.0f;
        float sumSourceP = 0.0f;
        int count = 0;

        VerticalBus(String busKey) {
            this.busKey = busKey;
        }

        void addLeg(PlannedEdgeRoute plan, boolean exitLeg, float pStart, float pEnd) {
            legs.add(plan);
            isExit.add(exitLeg);
            if (!exitLeg) {
                String tid = plan.edge.toStepId();
                if (!targetStepIds.contains(tid)) {
                    targetStepIds.add(tid);
                }
            }
            minP = Math.min(minP, Math.min(pStart, pEnd));
            maxP = Math.max(maxP, Math.max(pStart, pEnd));
            sumSourceP += pStart;
            sumTargetP += pEnd;
            count++;
        }

        float avgSourceP() {
            return count == 0 ? 0.0f : sumSourceP / count;
        }

        float avgTargetP() {
            return count == 0 ? 0.0f : sumTargetP / count;
        }
    }

    /**
     * Computes obstacle-avoiding, shared-source-bus orthogonal polylines for all edges using actual
     * column-corridor geometry and inter-row node gaps.
     *
     * <p>Key visual upgrades over fixed-corridor Z-routing:
     * <ul>
     *   <li>Same-source, same-resource edges in the same corridor share ONE vertical Manhattan bus
     *       trunk with crisp branch junctions instead of stacking N parallel duplicate wires.</li>
     *   <li>Tracks utilize the full dynamic inter-column corridor width (~7.5px ideal pitch) rather
     *       than collapsing into a fixed 62px strip.</li>
     *   <li>Multi-layer skip edges test late-drop, early-drop, and obstacle-free inter-row alleys
     *       to avoid slicing across intermediate step cards.</li>
     * </ul>
     */
    public static Map<DagEdgeRoute, float[]> computeOrthogonalPolylines(
        List<DagEdgeRoute> edges,
        List<DagNodeBox> nodes,
        DagLayoutMode layoutMode
    ) {
        if (edges == null || edges.isEmpty()) {
            return Map.of();
        }
        if (nodes == null || nodes.isEmpty()) {
            Map<DagEdgeRoute, Float> fallbackRatios = orthogonalChannelRatios(edges, layoutMode);
            Map<DagEdgeRoute, float[]> fallback = new IdentityHashMap<>(edges.size());
            for (DagEdgeRoute e : edges) {
                fallback.put(e, orthogonalPoints(e, fallbackRatios.getOrDefault(e, 0.5f), layoutMode, 0f, 0f));
            }
            return fallback;
        }
        DagLayoutMode mode = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        boolean vertical = mode.isVertical();
        boolean reversed = mode == DagLayoutMode.horizontalRl || mode == DagLayoutMode.verticalBt;

        // 1. Index node boxes and build per-layer primary-axis bands + exact card-free inter-layer corridors.
        Map<String, DagNodeBox> nodeById = new HashMap<>(nodes.size() * 2);
        TreeMap<Integer, List<DagNodeBox>> byLayer = new TreeMap<>();
        for (DagNodeBox node : nodes) {
            nodeById.put(node.stepId(), node);
            byLayer.computeIfAbsent(node.layer(), ignored -> new ArrayList<>()).add(node);
        }
        Map<Integer, float[]> layerBandA = new HashMap<>(byLayer.size() * 2);
        for (var entry : byLayer.entrySet()) {
            float lo = Float.POSITIVE_INFINITY;
            float hi = Float.NEGATIVE_INFINITY;
            for (DagNodeBox n : entry.getValue()) {
                float nLo = vertical ? n.y() : n.x();
                float nHi = vertical ? n.maxY() : n.maxX();
                if (nLo < lo) lo = nLo;
                if (nHi > hi) hi = nHi;
            }
            layerBandA.put(entry.getKey(), new float[]{lo, hi});
        }
        List<Integer> sortedLayers = new ArrayList<>(byLayer.keySet());
        int layerCount = sortedLayers.size();
        Map<Integer, Integer> layerPos = new HashMap<>(layerCount * 2);
        float[] layerMinA = new float[layerCount];
        float[] layerMaxA = new float[layerCount];
        float[][] layerNodeLoP = new float[layerCount][];
        float[][] layerNodeHiP = new float[layerCount][];
        for (int i = 0; i < layerCount; i++) {
            int layerKey = sortedLayers.get(i);
            layerPos.put(layerKey, i);
            float[] band = Objects.requireNonNull(layerBandA.get(layerKey));
            layerMinA[i] = band[0];
            layerMaxA[i] = band[1];
            List<DagNodeBox> lNodes = Objects.requireNonNull(byLayer.get(layerKey));
            int sz = lNodes.size();
            float[] loP = new float[sz];
            float[] hiP = new float[sz];
            for (int ni = 0; ni < sz; ni++) {
                DagNodeBox n = lNodes.get(ni);
                loP[ni] = (vertical ? n.x() : n.y()) - 1.5f;
                hiP[ni] = (vertical ? n.maxX() : n.maxY()) + 1.5f;
            }
            if (sz > 1) {
                sortIntervalsByLo(loP, hiP, 0, sz - 1);
            }
            layerNodeLoP[i] = loP;
            layerNodeHiP[i] = hiP;
        }
        // Corridor id = index between sortedLayers[i] and sortedLayers[i+1] (or -1 / sortedLayers.size() for outer).
        Map<Integer, CorridorSpan> corridors = new HashMap<>(sortedLayers.size() * 2);
        for (int i = 0; i < sortedLayers.size() - 1; i++) {
            float[] b0 = layerBandA.get(sortedLayers.get(i));
            float[] b1 = layerBandA.get(sortedLayers.get(i + 1));
            if (b0 == null || b1 == null) {
                continue;
            }
            float lo;
            float hi;
            if (!reversed) {
                lo = b0[1] + 10.0f;
                hi = b1[0] - 10.0f;
            } else {
                lo = b1[1] + 10.0f;
                hi = b0[0] - 10.0f;
            }
            if (hi < lo + 6.0f) {
                float mid = (lo + hi) * 0.5f;
                lo = mid - 3.0f;
                hi = mid + 3.0f;
            }
            corridors.put(i, new CorridorSpan(lo, hi));
        }

        // 2. Classify endpoints & corridors; separate multi-layer skip edges for global horizontal track allocation.
        List<PlannedEdgeRoute> plans = new ArrayList<>(edges.size());
        List<PlannedEdgeRoute> skipPlans = new ArrayList<>();
        List<DagEdgeRoute> cycleInternalEdges = new ArrayList<>();
        Map<Integer, Integer> corridorDemand = new HashMap<>();
        HorizontalTrackRegistry horizontalTracks = new HorizontalTrackRegistry();

        for (DagEdgeRoute edge : edges) {
            if (edge == null) {
                continue;
            }
            if (edge.kind() == DagEdgeRoute.EdgeKind.cycleFeed
                    || edge.kind() == DagEdgeRoute.EdgeKind.cycleTransfer
                    || edge.kind() == DagEdgeRoute.EdgeKind.cycleOutput) {
                cycleInternalEdges.add(edge);
                continue;
            }
            float a0 = vertical ? edge.y0() : edge.x0();
            float p0 = vertical ? edge.x0() : edge.y0();
            float a1 = vertical ? edge.y1() : edge.x1();
            float p1 = vertical ? edge.x1() : edge.y1();
            String resKey = edge.resource() == null ? "" : edge.resource().canonicalKey();
            String busKey = edge.fromStepId() + "|" + edge.kind().name() + "|" + resKey;
            PlannedEdgeRoute plan = new PlannedEdgeRoute(edge, busKey, a0, p0, a1, p1);
            plans.add(plan);

            if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
                plan.routeKind = RouteKind.loopBack;
                continue;
            }
            if (Math.abs(a1 - a0) < 2.0f) {
                plan.routeKind = RouteKind.straight;
                continue;
            }

            DagNodeBox fromNode = nodeById.get(edge.fromStepId());
            DagNodeBox toNode = nodeById.get(edge.toStepId());
            int fromPos = fromNode != null ? layerPos.getOrDefault(fromNode.layer(), -1) : -1;
            int toPos = toNode != null ? layerPos.getOrDefault(toNode.layer(), -1) : -1;
            plan.fromLayerPos = fromPos;
            plan.toLayerPos = toPos;

            int exitCorr;
            int entryCorr;
            if (fromPos >= 0 && toPos >= 0 && toPos > fromPos) {
                exitCorr = fromPos;
                entryCorr = toPos - 1;
            } else if (fromPos >= 0 && toPos >= 0 && fromPos > toPos) {
                exitCorr = fromPos - 1;
                entryCorr = toPos;
            } else {
                // Fallback synthetic corridor keyed by target bucket.
                int synthKey = 100_000 + Math.round(a1 / 48.0f);
                exitCorr = synthKey;
                entryCorr = synthKey;
                float lo = Math.min(a0, a1) + 10.0f;
                float hi = Math.max(a0, a1) - 10.0f;
                if (hi < lo + 6.0f) {
                    float m = (a0 + a1) * 0.5f;
                    lo = m - 3.0f;
                    hi = m + 3.0f;
                }
                corridors.putIfAbsent(synthKey, new CorridorSpan(lo, hi));
            }
            plan.exitCorridorKey = exitCorr;
            plan.entryCorridorKey = entryCorr;

            if (exitCorr == entryCorr) {
                if (Math.abs(p1 - p0) < 1.5f) {
                    plan.routeKind = RouteKind.straight;
                } else {
                    plan.routeKind = RouteKind.late3;
                    corridorDemand.merge(entryCorr, 1, Integer::sum);
                }
                continue;
            }
            skipPlans.add(plan);
        }

        // 2b. Assign obstacle-free, non-overlapping horizontal tracks to all multi-layer skip edges.
        // Longest cross-graph highways reserve their dedicated tracks first so shorter skip wires
        // nest neatly around them without piling onto the same horizontal line.
        skipPlans.sort(
            Comparator.comparingDouble((PlannedEdgeRoute r) -> -Math.abs(r.a1 - r.a0))
                    .thenComparingDouble(r -> Math.min(r.p0, r.p1))
                    .thenComparing(r -> r.busKey)
                    .thenComparing(r -> r.edge.toStepId())
        );

        TrackSearchScratch trackScratch = new TrackSearchScratch();
        Int2ObjectOpenHashMap<SpanObstacles> spanObstacleCache = new Int2ObjectOpenHashMap<>(64);
        for (PlannedEdgeRoute plan : skipPlans) {
            CorridorSpan exitSpan = corridors.getOrDefault(plan.exitCorridorKey, new CorridorSpan(plan.a0, plan.a0));
            CorridorSpan entrySpan = corridors.getOrDefault(plan.entryCorridorKey, new CorridorSpan(plan.a1, plan.a1));
            float exitMidA = exitSpan.mid();
            float entryMidA = entrySpan.mid();
            float runLo = Math.min(exitMidA, entryMidA);
            float runHi = Math.max(exitMidA, entryMidA);

            SpanObstacles fastObs = null;
            if (plan.fromLayerPos >= 0 && plan.toLayerPos >= 0 && runHi - runLo > 8.0f) {
                int minPos = Math.min(plan.fromLayerPos, plan.toLayerPos) + 1;
                int maxPos = Math.max(plan.fromLayerPos, plan.toLayerPos) - 1;
                if (minPos <= maxPos) {
                    SpanObstacles cand = getOrBuildSpanObstacles(
                        spanObstacleCache,
                        minPos,
                        maxPos,
                        layerMinA,
                        layerMaxA,
                        layerNodeLoP,
                        layerNodeHiP,
                        trackScratch
                    );
                    float lateLo = Math.min(plan.a0, entryMidA) + 2.0f;
                    float lateHi = Math.max(plan.a0, entryMidA) - 2.0f;
                    float earlyLo = Math.min(exitMidA, plan.a1) + 2.0f;
                    float earlyHi = Math.max(exitMidA, plan.a1) - 2.0f;
                    if (cand.hitLoP.length == 0
                            || (cand.minA >= runLo + 4.0f
                                    && cand.maxA <= runHi - 4.0f
                                    && cand.minA >= lateLo
                                    && cand.maxA <= lateHi
                                    && cand.minA >= earlyLo
                                    && cand.maxA <= earlyHi)) {
                        fastObs = cand;
                    }
                } else {
                    fastObs = SpanObstacles.empty;
                }
            }

            List<DagNodeBox> intermediates = fastObs != null
                    ? List.of()
                    : collectIntermediateNodes(
                        byLayer,
                        sortedLayers,
                        nodes,
                        plan.edge,
                        plan.fromLayerPos,
                        plan.toLayerPos,
                        exitMidA,
                        entryMidA,
                        vertical,
                        trackScratch.intermediates
                    );

            // First check whether an existing horizontal bus trunk for the same (source, kind, resource)
            // can be cleanly shared without hitting intermediate cards.
            float reusableP = fastObs != null
                    ? horizontalTracks.findReusableBusTrack(plan.busKey, runLo, runHi, plan.p0, plan.p1, fastObs)
                    : horizontalTracks.findReusableBusTrack(
                        plan.busKey,
                        runLo,
                        runHi,
                        plan.p0,
                        plan.p1,
                        intermediates,
                        vertical
                    );
            if (Float.isFinite(reusableP)) {
                assignHorizontalBusTrack(plan, reusableP, exitMidA, entryMidA, corridorDemand, horizontalTracks);
                continue;
            }

            int hitsLate = fastObs != null
                    ? fastObs.countHits(plan.p0)
                    : countPerpHits(plan.p0, plan.a0, entryMidA, intermediates, vertical);
            int hitsEarly = fastObs != null
                    ? fastObs.countHits(plan.p1)
                    : countPerpHits(plan.p1, exitMidA, plan.a1, intermediates, vertical);
            boolean lateFree = hitsLate == 0
                    && !horizontalTracks.hasConflict(plan.p0, plan.a0, entryMidA, plan.busKey, minHorizontalTrackGap);
            boolean earlyFree = hitsEarly == 0
                    && !horizontalTracks.hasConflict(plan.p1, exitMidA, plan.a1, plan.busKey, minHorizontalTrackGap);

            if (Math.abs(plan.p1 - plan.p0) < 1.5f
                    && hitsLate == 0
                    && !horizontalTracks.hasConflict(plan.p0, plan.a0, plan.a1, plan.busKey, minHorizontalTrackGap)) {
                plan.routeKind = RouteKind.straight;
                horizontalTracks.register(plan.busKey, plan.p0, plan.a0, plan.a1);
                continue;
            }

            if (lateFree && earlyFree) {
                int entryLoad = corridorDemand.getOrDefault(plan.entryCorridorKey, 0);
                int exitLoad = corridorDemand.getOrDefault(plan.exitCorridorKey, 0);
                if (exitLoad + 4 < entryLoad) {
                    plan.routeKind = RouteKind.early3;
                    corridorDemand.merge(plan.exitCorridorKey, 1, Integer::sum);
                    horizontalTracks.register(plan.busKey, plan.p1, exitMidA, plan.a1);
                } else {
                    plan.routeKind = RouteKind.late3;
                    corridorDemand.merge(plan.entryCorridorKey, 1, Integer::sum);
                    horizontalTracks.register(plan.busKey, plan.p0, plan.a0, entryMidA);
                }
                continue;
            }
            if (lateFree) {
                plan.routeKind = RouteKind.late3;
                corridorDemand.merge(plan.entryCorridorKey, 1, Integer::sum);
                horizontalTracks.register(plan.busKey, plan.p0, plan.a0, entryMidA);
                continue;
            }
            if (earlyFree) {
                plan.routeKind = RouteKind.early3;
                corridorDemand.merge(plan.exitCorridorKey, 1, Integer::sum);
                horizontalTracks.register(plan.busKey, plan.p1, exitMidA, plan.a1);
                continue;
            }

            // Both natural port lines either slice intermediate cards or collide with an existing
            // horizontal bus: pick the closest obstacle-free, conflict-free horizontal alley track.
            float bestP = fastObs != null
                    ? findBestObstacleFreeHorizontalTrack(
                        plan.p0,
                        plan.p1,
                        runLo,
                        runHi,
                        plan.busKey,
                        fastObs,
                        horizontalTracks
                    )
                    : findBestObstacleFreeHorizontalTrack(
                        plan.p0,
                        plan.p1,
                        runLo,
                        runHi,
                        plan.busKey,
                        intermediates,
                        vertical,
                        horizontalTracks,
                        trackScratch
                    );
            if (Float.isFinite(bestP)) {
                assignHorizontalBusTrack(plan, bestP, exitMidA, entryMidA, corridorDemand, horizontalTracks);
            } else if (hitsEarly < hitsLate) {
                plan.routeKind = RouteKind.early3;
                corridorDemand.merge(plan.exitCorridorKey, 1, Integer::sum);
                horizontalTracks.register(plan.busKey, plan.p1, exitMidA, plan.a1);
            } else {
                plan.routeKind = RouteKind.late3;
                corridorDemand.merge(plan.entryCorridorKey, 1, Integer::sum);
                horizontalTracks.register(plan.busKey, plan.p0, plan.a0, entryMidA);
            }
        }

        // 3. Group vertical legs into shared-source VerticalBuses per corridor and run interval coloring.
        Map<Integer, Map<String, VerticalBus>> corridorBuses = new HashMap<>();
        for (PlannedEdgeRoute plan : plans) {
            switch (plan.routeKind) {
                case late3 -> corridorBuses
                        .computeIfAbsent(plan.entryCorridorKey, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(plan.busKey, VerticalBus::new)
                        .addLeg(plan, false, plan.p0, plan.p1);
                case early3 -> corridorBuses
                        .computeIfAbsent(plan.exitCorridorKey, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(plan.busKey, VerticalBus::new)
                        .addLeg(plan, true, plan.p0, plan.p1);
                case bus5 -> {
                    corridorBuses
                            .computeIfAbsent(plan.exitCorridorKey, ignored -> new LinkedHashMap<>())
                            .computeIfAbsent(plan.busKey, VerticalBus::new)
                            .addLeg(plan, true, plan.p0, plan.busP);
                    corridorBuses
                            .computeIfAbsent(plan.entryCorridorKey, ignored -> new LinkedHashMap<>())
                            .computeIfAbsent(plan.busKey, VerticalBus::new)
                            .addLeg(plan, false, plan.busP, plan.p1);
                }
                default -> {}
            }
        }

        Comparator<VerticalBus> busOrder = Comparator.comparingInt((VerticalBus b) -> b.avgTargetP() >= b.avgSourceP() ? 0 : 1)
                .thenComparingDouble(b -> b.avgTargetP() >= b.avgSourceP() ? b.avgTargetP() : -b.avgTargetP())
                .thenComparingDouble(b -> b.minP)
                .thenComparing(b -> b.busKey);

        for (var corrEntry : corridorBuses.entrySet()) {
            int corrKey = corrEntry.getKey();
            List<VerticalBus> buses = new ArrayList<>(corrEntry.getValue().values());
            if (buses.isEmpty()) {
                continue;
            }
            CorridorSpan span = corridors.getOrDefault(corrKey, new CorridorSpan(0f, 40f));
            buses.sort(busOrder);

            List<List<float[]>> trackIntervals = new ArrayList<>();
            List<Set<String>> trackTargets = new ArrayList<>();
            int[] assignedTrack = new int[buses.size()];
            float pad = 4.0f;
            for (int i = 0; i < buses.size(); i++) {
                VerticalBus bus = buses.get(i);
                float lo = bus.minP - pad;
                float hi = bus.maxP + pad;
                int chosen = -1;
                for (int t = 0, tCount = trackIntervals.size(); t < tCount; t++) {
                    boolean conflict = false;
                    int tidCount = bus.targetStepIds.size();
                    if (tidCount > 0) {
                        Set<String> tTargets = trackTargets.get(t);
                        for (int ti = 0; ti < tidCount; ti++) {
                            if (tTargets.contains(bus.targetStepIds.get(ti))) {
                                conflict = true;
                                break;
                            }
                        }
                    }
                    if (!conflict) {
                        List<float[]> segs = trackIntervals.get(t);
                        for (int si = 0, sCount = segs.size(); si < sCount; si++) {
                            float[] seg = segs.get(si);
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
                trackTargets.get(chosen).addAll(bus.targetStepIds);
                assignedTrack[i] = chosen;
            }

            int trackCount = trackIntervals.size();
            float avail = Math.max(8.0f, span.width());
            float pitch = trackCount <= 1 ? 0.0f : Math.min(busIdealPitch, avail / (float) (trackCount - 1));
            float totalW = (trackCount - 1) * pitch;
            float startA = span.mid() - totalW * 0.5f;

            for (int i = 0; i < buses.size(); i++) {
                float trackA = trackCount <= 1 ? span.mid() : (startA + assignedTrack[i] * pitch);
                VerticalBus bus = buses.get(i);
                for (int li = 0; li < bus.legs.size(); li++) {
                    PlannedEdgeRoute plan = bus.legs.get(li);
                    if (bus.isExit.get(li)) {
                        plan.exitTrackA = trackA;
                    } else {
                        plan.entryTrackA = trackA;
                    }
                }
            }
        }

        // 4. Materialize chamfered world-space polylines.
        Map<DagEdgeRoute, float[]> result = new IdentityHashMap<>(plans.size() + cycleInternalEdges.size());
        for (PlannedEdgeRoute plan : plans) {
            float[] raw = buildRawPolyline(plan, vertical);
            float[] finalPts = plan.routeKind == RouteKind.straight
                    ? raw
                    : chamferPolyline(raw, plan.routeKind == RouteKind.loopBack ? 7.0f : 7.5f);
            result.put(plan.edge, finalPts);
        }
        if (!cycleInternalEdges.isEmpty()) {
            routeCycleInternalEdges(cycleInternalEdges, nodes, result);
        }
        return result;
    }

    /**
     * Dedicated obstacle-aware orthogonal corridor router for expanded {@code CycleLoopStep}
     * chambers ({@code cycleFeed}, {@code cycleTransfer}, {@code cycleOutput}). Routes every wire
     * strictly through inter-column and inter-row gutters around {@code innerLoopNodes} with track
     * separation and 45-degree PCB chamfers so wires never slice across inner cards.
     */
    private static void routeCycleInternalEdges(
        List<DagEdgeRoute> cycleEdges,
        List<DagNodeBox> nodes,
        Map<DagEdgeRoute, float[]> out
    ) {
        Map<String, DagNodeBox> expandedLoops = new HashMap<>();
        for (DagNodeBox node : nodes) {
            if (node.expandedLoop() && !node.innerLoopNodes().isEmpty()) {
                expandedLoops.put(node.stepId(), node);
            }
        }
        Map<String, List<DagEdgeRoute>> byLoop = new LinkedHashMap<>();
        for (DagEdgeRoute edge : cycleEdges) {
            String loopId = cycleLoopPrefix(edge.fromStepId());
            if (loopId == null) {
                loopId = cycleLoopPrefix(edge.toStepId());
            }
            if (loopId == null || !expandedLoops.containsKey(loopId)) {
                out.put(edge, orthogonalPoints(edge, 0.5f, DagLayoutMode.horizontalLr, 0.0f, 0.0f));
                continue;
            }
            byLoop.computeIfAbsent(loopId, ignored -> new ArrayList<>()).add(edge);
        }

        for (var entry : byLoop.entrySet()) {
            DagNodeBox loopBox = Objects.requireNonNull(expandedLoops.get(entry.getKey()));
            List<DagNodeBox> inner = loopBox.innerLoopNodes();
            Map<String, DagNodeBox> innerById = new HashMap<>(inner.size() * 2);
            TreeMap<Integer, float[]> colBoundsMap = new TreeMap<>();
            TreeMap<Integer, float[]> rowBoundsMap = new TreeMap<>();
            for (DagNodeBox card : inner) {
                innerById.put(card.stepId(), card);
                int colKey = Math.round(card.x() / 8.0f);
                float[] cb = colBoundsMap.computeIfAbsent(colKey, k -> new float[]{card.x(), card.maxX()});
                cb[0] = Math.min(cb[0], card.x());
                cb[1] = Math.max(cb[1], card.maxX());
                int rowKey = Math.round(card.y() / 8.0f);
                float[] rb = rowBoundsMap.computeIfAbsent(rowKey, k -> new float[]{card.y(), card.maxY()});
                rb[0] = Math.min(rb[0], card.y());
                rb[1] = Math.max(rb[1], card.maxY());
            }
            int colCount = colBoundsMap.size();
            int rowCount = rowBoundsMap.size();
            float[][] colBands = colBoundsMap.values().toArray(new float[0][]);
            float[][] rowBands = rowBoundsMap.values().toArray(new float[0][]);
            Map<String, Integer> cardCol = new HashMap<>(inner.size() * 2);
            Map<String, Integer> cardRow = new HashMap<>(inner.size() * 2);
            for (DagNodeBox card : inner) {
                cardCol.put(card.stepId(), nearestBandIndex(card.centerX(), colBands));
                cardRow.put(card.stepId(), nearestBandIndex(card.centerY(), rowBands));
            }

            // Build vertical corridors: [0] = left bay gutter, [1..colCount-1] = inter-col, [colCount] = right bay gutter
            // Reserve >= 16px before every card's left wall so vertical-to-horizontal entry stubs always clear chamfer + arrowhead cleanly.
            float[][] vCorridors = new float[colCount + 1][2];
            float leftBayMaxX = loopBox.x() + CycleChamberGeometry.sidePadding + CycleChamberGeometry.terminalBayWidth;
            float rightBayMinX = loopBox.maxX() - CycleChamberGeometry.sidePadding - CycleChamberGeometry.terminalBayWidth;
            vCorridors[0] = safeCorridor(leftBayMaxX + 10.0f, colBands[0][0] - 16.0f);
            for (int c = 1; c < colCount; c++) {
                vCorridors[c] = safeCorridor(colBands[c - 1][1] + 10.0f, colBands[c][0] - 16.0f);
            }
            vCorridors[colCount] = safeCorridor(colBands[colCount - 1][1] + 10.0f, rightBayMinX - 14.0f);

            // Build horizontal corridors: [0] = top gutter, [1..rowCount-1] = inter-row, [rowCount] = bottom gutter
            // Reserve 16px above every row so routed wires stay cleanly above #1..#N step badges perched over cards.
            float[][] hCorridors = new float[rowCount + 1][2];
            float topCeiling = loopBox.y() + CycleChamberGeometry.topBarHeight + 7.0f;
            hCorridors[0] = safeCorridor(topCeiling, rowBands[0][0] - 16.0f);
            for (int r = 1; r < rowCount; r++) {
                hCorridors[r] = safeCorridor(rowBands[r - 1][1] + 8.0f, rowBands[r][0] - 16.0f);
            }
            float lastRowBottom = rowBands[rowCount - 1][1];
            hCorridors[rowCount] = safeCorridor(lastRowBottom + 7.0f, lastRowBottom + CycleChamberGeometry.bottomCardMargin - 4.0f);

            List<DagEdgeRoute> edgesInLoop = entry.getValue();
            int[] vTotals = new int[colCount + 1];
            int[] hTotals = new int[rowCount + 1];
            record CyclePlan(
                DagEdgeRoute edge,
                boolean direct3,
                int exitCorr,
                int entryCorr,
                int hCorr
            ) {}
            List<CyclePlan> cyclePlans = new ArrayList<>(edgesInLoop.size());

            for (DagEdgeRoute edge : edgesInLoop) {
                DagNodeBox fromCard = innerById.get(edge.fromStepId());
                DagNodeBox toCard = innerById.get(edge.toStepId());
                int fromCol = fromCard == null ? -1 : cardCol.getOrDefault(fromCard.stepId(), 0);
                int toCol = toCard == null ? -1 : cardCol.getOrDefault(toCard.stepId(), 0);
                int fromRow = fromCard == null ? -1 : cardRow.getOrDefault(fromCard.stepId(), 0);
                int toRow = toCard == null ? -1 : cardRow.getOrDefault(toCard.stepId(), 0);

                // Check whether a direct obstacle-free 3-segment Z-route (or straight line) is cleanly possible
                int directVCorr = -1;
                if (edge.kind() == DagEdgeRoute.EdgeKind.cycleFeed && toCol == 0) {
                    directVCorr = 0;
                } else
                    if (edge.kind() == DagEdgeRoute.EdgeKind.cycleOutput
                            && fromCard != null
                            && isHorizontallyClear(edge.x0(), vCorridors[colCount][0], edge.y0(), inner, fromCard, null)) {
                                directVCorr = colCount;
                            } else
                        if (edge.kind() == DagEdgeRoute.EdgeKind.cycleTransfer
                                && fromCard != null
                                && toCard != null
                                && fromRow == toRow
                                && toCol == fromCol + 1) {
                                    directVCorr = toCol;
                                }

                if (directVCorr >= 0) {
                    float probeX = (vCorridors[directVCorr][0] + vCorridors[directVCorr][1]) * 0.5f;
                    if (isHorizontallyClear(edge.x0(), probeX, edge.y0(), inner, fromCard, toCard)
                            && isVerticallyClear(probeX, edge.y0(), edge.y1(), inner)
                            && isHorizontallyClear(probeX, edge.x1(), edge.y1(), inner, fromCard, toCard)) {
                        vTotals[directVCorr]++;
                        cyclePlans.add(new CyclePlan(edge, true, directVCorr, directVCorr, -1));
                        continue;
                    }
                }

                int exitCorr = edge.kind() == DagEdgeRoute.EdgeKind.cycleFeed
                        ? 0
                        : Math.max(0, Math.min(colCount, fromCol + 1));
                int entryCorr = edge.kind() == DagEdgeRoute.EdgeKind.cycleOutput
                        ? colCount
                        : Math.max(0, Math.min(colCount, toCol));
                int hCorr = pickCycleHorizontalCorridor(edge, fromRow, toRow, rowCount, rowBands, hCorridors);
                vTotals[exitCorr]++;
                if (entryCorr != exitCorr) {
                    vTotals[entryCorr]++;
                }
                hTotals[hCorr]++;
                cyclePlans.add(new CyclePlan(edge, false, exitCorr, entryCorr, hCorr));
            }

            int[] vUsed = new int[colCount + 1];
            int[] hUsed = new int[rowCount + 1];
            for (CyclePlan cp : cyclePlans) {
                DagEdgeRoute edge = cp.edge();
                float x0 = edge.x0();
                float y0 = edge.y0();
                float x1 = edge.x1();
                float y1 = edge.y1();
                if (cp.direct3()) {
                    if (Math.abs(y1 - y0) < 2.0f) {
                        out.put(edge, new float[]{x0, y0, x1, y1});
                    } else {
                        float midX = allocateCorridorTrack(vCorridors[cp.exitCorr()], vUsed[cp.exitCorr()]++, vTotals[cp.exitCorr()]);
                        out.put(edge, chamferPolyline(new float[]{x0, y0, midX, y0, midX, y1, x1, y1}, 5.0f));
                    }
                    continue;
                }
                float exitX = allocateCorridorTrack(vCorridors[cp.exitCorr()], vUsed[cp.exitCorr()]++, vTotals[cp.exitCorr()]);
                float entryX = cp.entryCorr() == cp.exitCorr()
                        ? exitX
                        : allocateCorridorTrack(vCorridors[cp.entryCorr()], vUsed[cp.entryCorr()]++, vTotals[cp.entryCorr()]);
                float busY = allocateCorridorTrack(hCorridors[cp.hCorr()], hUsed[cp.hCorr()]++, hTotals[cp.hCorr()]);
                float[] raw;
                if (Math.abs(entryX - exitX) < 2.0f) {
                    float midX = (exitX + entryX) * 0.5f;
                    raw = new float[]{x0, y0, midX, y0, midX, y1, x1, y1};
                } else {
                    raw = new float[]{x0, y0, exitX, y0, exitX, busY, entryX, busY, entryX, y1, x1, y1};
                }
                out.put(edge, chamferPolyline(raw, 5.0f));
            }
        }
    }

    private static @Nullable String cycleLoopPrefix(String stepId) {
        int slash = stepId.indexOf('/');
        return slash > 0 ? stepId.substring(0, slash) : null;
    }

    private static int nearestBandIndex(float coord, float[][] bands) {
        int best = 0;
        float bestDist = Float.POSITIVE_INFINITY;
        for (int i = 0; i < bands.length; i++) {
            float mid = (bands[i][0] + bands[i][1]) * 0.5f;
            float dist = Math.abs(coord - mid);
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
            }
        }
        return best;
    }

    private static float[] safeCorridor(float lo, float hi) {
        if (hi < lo + 2.0f) {
            float mid = (lo + hi) * 0.5f;
            return new float[]{mid - 1.0f, mid + 1.0f};
        }
        return new float[]{lo, hi};
    }

    private static float allocateCorridorTrack(float[] corridor, int index, int total) {
        float lo = corridor[0];
        float hi = corridor[1];
        if (total <= 1) {
            return (lo + hi) * 0.5f;
        }
        float span = Math.max(2.0f, hi - lo);
        float pitch = Math.min(7.5f, span / Math.max(1, total - 1));
        float usedSpan = pitch * (total - 1);
        float start = (lo + hi - usedSpan) * 0.5f;
        return Math.max(lo, Math.min(hi, start + index * pitch));
    }

    private static int pickCycleHorizontalCorridor(
        DagEdgeRoute edge,
        int fromRow,
        int toRow,
        int rowCount,
        float[][] rowBands,
        float[][] hCorridors
    ) {
        if (fromRow >= 0 && toRow >= 0 && fromRow != toRow) {
            return Math.min(fromRow, toRow) + 1;
        }
        if (edge.kind() == DagEdgeRoute.EdgeKind.cycleFeed && toRow >= 0) {
            float rowMid = (rowBands[toRow][0] + rowBands[toRow][1]) * 0.5f;
            if (toRow == 0) {
                return edge.y0() <= rowMid ? 0 : Math.min(rowCount, 1);
            }
            return toRow;
        }
        if (edge.kind() == DagEdgeRoute.EdgeKind.cycleOutput && fromRow >= 0) {
            float rowMid = (rowBands[fromRow][0] + rowBands[fromRow][1]) * 0.5f;
            return edge.y1() < rowMid ? fromRow : Math.min(rowCount, fromRow + 1);
        }
        int refRow = Math.max(0, fromRow >= 0 ? fromRow : (toRow >= 0 ? toRow : 0));
        float midY = (edge.y0() + edge.y1()) * 0.5f;
        int above = refRow;
        int below = Math.min(rowCount, refRow + 1);
        float aboveDist = Math.abs(midY - (hCorridors[above][0] + hCorridors[above][1]) * 0.5f);
        float belowDist = Math.abs(midY - (hCorridors[below][0] + hCorridors[below][1]) * 0.5f);
        return aboveDist <= belowDist ? above : below;
    }

    private static boolean isHorizontallyClear(
        float x0,
        float x1,
        float y,
        List<DagNodeBox> inner,
        @Nullable DagNodeBox ignoreA,
        @Nullable DagNodeBox ignoreB
    ) {
        float loX = Math.min(x0, x1) + 1.0f;
        float hiX = Math.max(x0, x1) - 1.0f;
        if (hiX <= loX) {
            return true;
        }
        for (DagNodeBox card : inner) {
            if (card == ignoreA || card == ignoreB) {
                continue;
            }
            if (y >= card.y() - 4.0f && y <= card.maxY() + 4.0f && hiX > card.x() - 3.0f && loX < card.maxX() + 3.0f) {
                return false;
            }
        }
        return true;
    }

    private static boolean isVerticallyClear(float x, float y0, float y1, List<DagNodeBox> inner) {
        float loY = Math.min(y0, y1) + 1.0f;
        float hiY = Math.max(y0, y1) - 1.0f;
        if (hiY <= loY) {
            return true;
        }
        for (DagNodeBox card : inner) {
            if (x >= card.x() - 3.0f && x <= card.maxX() + 3.0f && hiY > card.y() - 3.0f && loY < card.maxY() + 3.0f) {
                return false;
            }
        }
        return true;
    }

    private static void assignHorizontalBusTrack(
        PlannedEdgeRoute plan,
        float busP,
        float exitMidA,
        float entryMidA,
        Map<Integer, Integer> corridorDemand,
        HorizontalTrackRegistry horizontalTracks
    ) {
        boolean flatStart = Math.abs(busP - plan.p0) < 1.5f;
        boolean flatEnd = Math.abs(busP - plan.p1) < 1.5f;
        if (flatStart && flatEnd) {
            plan.routeKind = RouteKind.straight;
            horizontalTracks.register(plan.busKey, plan.p0, plan.a0, plan.a1);
            return;
        }
        if (flatStart) {
            plan.routeKind = RouteKind.late3;
            corridorDemand.merge(plan.entryCorridorKey, 1, Integer::sum);
            horizontalTracks.register(plan.busKey, plan.p0, plan.a0, entryMidA);
            return;
        }
        if (flatEnd) {
            plan.routeKind = RouteKind.early3;
            corridorDemand.merge(plan.exitCorridorKey, 1, Integer::sum);
            horizontalTracks.register(plan.busKey, plan.p1, exitMidA, plan.a1);
            return;
        }
        plan.routeKind = RouteKind.bus5;
        plan.busP = busP;
        corridorDemand.merge(plan.exitCorridorKey, 1, Integer::sum);
        corridorDemand.merge(plan.entryCorridorKey, 1, Integer::sum);
        horizontalTracks.register(plan.busKey, busP, exitMidA, entryMidA);
    }

    private static List<DagNodeBox> collectIntermediateNodes(
        TreeMap<Integer, List<DagNodeBox>> byLayer,
        List<Integer> sortedLayers,
        List<DagNodeBox> allNodes,
        DagEdgeRoute edge,
        int fromPos,
        int toPos,
        float aStart,
        float aEnd,
        boolean vertical,
        ArrayList<DagNodeBox> outBuf
    ) {
        outBuf.clear();
        float lo = Math.min(aStart, aEnd) + 4.0f;
        float hi = Math.max(aStart, aEnd) - 4.0f;
        if (hi <= lo) {
            return List.of();
        }
        if (fromPos >= 0 && toPos >= 0) {
            int minPos = Math.min(fromPos, toPos) + 1;
            int maxPos = Math.max(fromPos, toPos) - 1;
            for (int pos = minPos; pos <= maxPos; pos++) {
                List<DagNodeBox> layerNodes = byLayer.get(sortedLayers.get(pos));
                if (layerNodes == null) {
                    continue;
                }
                for (int i = 0; i < layerNodes.size(); i++) {
                    DagNodeBox n = layerNodes.get(i);
                    if (n.stepId().equals(edge.fromStepId()) || n.stepId().equals(edge.toStepId())) {
                        continue;
                    }
                    float nLo = vertical ? n.y() : n.x();
                    float nHi = vertical ? n.maxY() : n.maxX();
                    if (nHi > lo && nLo < hi) {
                        outBuf.add(n);
                    }
                }
            }
            return outBuf;
        }
        for (int i = 0, sz = allNodes.size(); i < sz; i++) {
            DagNodeBox n = allNodes.get(i);
            if (n.stepId().equals(edge.fromStepId()) || n.stepId().equals(edge.toStepId())) {
                continue;
            }
            float nLo = vertical ? n.y() : n.x();
            float nHi = vertical ? n.maxY() : n.maxX();
            if (nHi > lo && nLo < hi) {
                outBuf.add(n);
            }
        }
        return outBuf;
    }

    private static int countPerpHits(
        float pVal,
        float aStart,
        float aEnd,
        List<DagNodeBox> intermediates,
        boolean vertical
    ) {
        if (intermediates.isEmpty()) {
            return 0;
        }
        float lo = Math.min(aStart, aEnd) + 2.0f;
        float hi = Math.max(aStart, aEnd) - 2.0f;
        int hits = 0;
        for (int i = 0; i < intermediates.size(); i++) {
            DagNodeBox n = intermediates.get(i);
            float nLoA = vertical ? n.y() : n.x();
            float nHiA = vertical ? n.maxY() : n.maxX();
            if (nHiA <= lo || nLoA >= hi) {
                continue;
            }
            float nLoP = (vertical ? n.x() : n.y()) - 1.5f;
            float nHiP = (vertical ? n.maxX() : n.maxY()) + 1.5f;
            if (pVal >= nLoP && pVal <= nHiP) {
                hits++;
            }
        }
        return hits;
    }

    private static SpanObstacles getOrBuildSpanObstacles(
        Int2ObjectOpenHashMap<SpanObstacles> cache,
        int minPos,
        int maxPos,
        float[] layerMinA,
        float[] layerMaxA,
        float[][] layerNodeHitLoP,
        float[][] layerNodeHitHiP,
        TrackSearchScratch scratch
    ) {
        int key = (minPos << 16) | maxPos;
        SpanObstacles cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        int total = 0;
        float minA = Float.POSITIVE_INFINITY;
        float maxA = Float.NEGATIVE_INFINITY;
        for (int pos = minPos; pos <= maxPos; pos++) {
            total += layerNodeHitLoP[pos].length;
            if (layerMinA[pos] < minA) minA = layerMinA[pos];
            if (layerMaxA[pos] > maxA) maxA = layerMaxA[pos];
        }
        if (total == 0) {
            cache.put(key, SpanObstacles.empty);
            return SpanObstacles.empty;
        }

        // Merge pre-sorted per-layer runs in O(N log(layers)) with zero quicksort and zero extra raw arrays.
        float[] hitLoP;
        float[] hitHiP;
        if (minPos == maxPos) {
            hitLoP = layerNodeHitLoP[minPos];
            hitHiP = layerNodeHitHiP[minPos];
        } else {
            hitLoP = new float[total];
            hitHiP = new float[total];
            int runCount = maxPos - minPos + 1;
            int[] runStarts = new int[runCount + 1];
            int off = 0;
            for (int r = 0; r < runCount; r++) {
                runStarts[r] = off;
                float[] lLo = layerNodeHitLoP[minPos + r];
                float[] lHi = layerNodeHitHiP[minPos + r];
                int len = lLo.length;
                System.arraycopy(lLo, 0, hitLoP, off, len);
                System.arraycopy(lHi, 0, hitHiP, off, len);
                off += len;
            }
            runStarts[runCount] = total;

            scratch.ensureBlockedCapacity(total);
            float[] srcLo = hitLoP;
            float[] srcHi = hitHiP;
            float[] dstLo = scratch.blockedLo;
            float[] dstHi = scratch.blockedHi;
            int activeRuns = runCount;
            while (activeRuns > 1) {
                int nextRuns = 0;
                for (int r = 0; r < activeRuns; r += 2) {
                    int s0 = runStarts[r];
                    int e0 = runStarts[r + 1];
                    if (r + 1 >= activeRuns) {
                        int rem = e0 - s0;
                        System.arraycopy(srcLo, s0, dstLo, s0, rem);
                        System.arraycopy(srcHi, s0, dstHi, s0, rem);
                        runStarts[nextRuns++] = s0;
                    } else {
                        int s1 = e0;
                        int e1 = runStarts[r + 2];
                        int i0 = s0;
                        int i1 = s1;
                        int out = s0;
                        while (i0 < e0 && i1 < e1) {
                            if (srcLo[i0] <= srcLo[i1]) {
                                dstLo[out] = srcLo[i0];
                                dstHi[out] = srcHi[i0];
                                i0++;
                            } else {
                                dstLo[out] = srcLo[i1];
                                dstHi[out] = srcHi[i1];
                                i1++;
                            }
                            out++;
                        }
                        if (i0 < e0) {
                            int rem = e0 - i0;
                            System.arraycopy(srcLo, i0, dstLo, out, rem);
                            System.arraycopy(srcHi, i0, dstHi, out, rem);
                        } else if (i1 < e1) {
                            int rem = e1 - i1;
                            System.arraycopy(srcLo, i1, dstLo, out, rem);
                            System.arraycopy(srcHi, i1, dstHi, out, rem);
                        }
                        runStarts[nextRuns++] = s0;
                    }
                }
                runStarts[nextRuns] = total;
                activeRuns = nextRuns;
                float[] tmpLo = srcLo;
                srcLo = dstLo;
                dstLo = tmpLo;
                float[] tmpHi = srcHi;
                srcHi = dstHi;
                dstHi = tmpHi;
            }
            if (srcLo != hitLoP) {
                System.arraycopy(srcLo, 0, hitLoP, 0, total);
                System.arraycopy(srcHi, 0, hitHiP, 0, total);
            }
        }

        float[] hitPrefixMaxHi = new float[total];
        float runningMaxHi = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < total; i++) {
            float hh = hitHiP[i];
            if (hh > runningMaxHi) runningMaxHi = hh;
            hitPrefixMaxHi[i] = runningMaxHi;
        }

        scratch.ensureMergedCapacity(total);
        float[] tmpMLo = scratch.mergedLo;
        float[] tmpMHi = scratch.mergedHi;
        float delta = SpanObstacles.clearanceDelta;
        int mergedCount = 0;
        float curLo = hitLoP[0] - delta;
        float curHi = hitHiP[0] + delta;
        for (int i = 1; i < total; i++) {
            float bLo = hitLoP[i] - delta;
            float bHi = hitHiP[i] + delta;
            if (bLo <= curHi + 1.5f) {
                if (bHi > curHi) curHi = bHi;
            } else {
                tmpMLo[mergedCount] = curLo;
                tmpMHi[mergedCount] = curHi;
                mergedCount++;
                curLo = bLo;
                curHi = bHi;
            }
        }
        tmpMLo[mergedCount] = curLo;
        tmpMHi[mergedCount] = curHi;
        mergedCount++;

        SpanObstacles built = new SpanObstacles(
            minA,
            maxA,
            Arrays.copyOf(tmpMLo, mergedCount),
            Arrays.copyOf(tmpMHi, mergedCount),
            hitLoP,
            hitHiP,
            hitPrefixMaxHi
        );
        cache.put(key, built);
        return built;
    }

    private static float findBestObstacleFreeHorizontalTrack(
        float p0,
        float p1,
        float runLo,
        float runHi,
        String busKey,
        SpanObstacles obs,
        HorizontalTrackRegistry registry
    ) {
        float baseSpan = Math.abs(p1 - p0);
        float idealP = (p0 + p1) * 0.5f;
        int busId = registry.busId(busKey);
        float[] hLo = obs.hitLoP;
        int blockedCount = hLo.length;
        if (blockedCount == 0) {
            return findOpenSkyHorizontalTrack(p0, p1, idealP, baseSpan, runLo, runHi, busId, registry);
        }
        float[] hHi = obs.hitHiP;
        float[] mLo = obs.mergedLo;
        float[] mHi = obs.mergedHi;
        int mergedCount = mLo.length;

        // Pass 1: strict clear horizontal separation (5.5px min gap, 7.0px nominal pitch).
        float bestStrict = pickConflictFreeTrackFromMerged(
            mLo,
            mHi,
            mergedCount,
            p0,
            p1,
            runLo,
            runHi,
            busId,
            registry,
            minHorizontalTrackGap,
            busAlleyPitch,
            busMaxDetour
        );
        if (Float.isFinite(bestStrict)) {
            return bestStrict;
        }

        // Pass 2: allow relaxed 4.5px gap inside closer interior gaps or wider outer detour up to 1.8x cap.
        float bestRelaxed = pickConflictFreeTrackFromMerged(
            mLo,
            mHi,
            mergedCount,
            p0,
            p1,
            runLo,
            runHi,
            busId,
            registry,
            relaxedHorizontalTrackGap,
            5.5f,
            busMaxDetour * 1.8f
        );
        if (Float.isFinite(bestRelaxed)) {
            return bestRelaxed;
        }

        // Pass 3: minimum-overlap card boundary fallback with early sorted-range break,
        // adjacent-row deduplication, and zero-hit detour pruning BEFORE countHits.
        float searchMin = Math.min(p0, p1) - 220.0f;
        float searchMax = Math.max(p0, p1) + 220.0f;
        float delta = SpanObstacles.clearanceDelta;
        int minHits = Integer.MAX_VALUE;
        float bestFallbackScore = Float.POSITIVE_INFINITY;
        float bestFallbackP = Float.NaN;
        float prevLoBase = Float.NaN;
        for (int bi = 0; bi < blockedCount; bi++) {
            float bLo = hLo[bi] - delta;
            if (bLo - 7.0f > searchMax) {
                break;
            }
            float bHi = hHi[bi] + delta;
            if (bHi + 7.0f < searchMin) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                float baseCand = side == 0 ? (bLo - 2.0f) : (bHi + 2.0f);
                if (side == 0) {
                    if (Math.abs(baseCand - prevLoBase) < 0.01f) {
                        continue;
                    }
                    prevLoBase = baseCand;
                }
                for (int nudge = 0; nudge <= 2; nudge++) {
                    float candP = baseCand + (nudge == 0 ? 0f : (nudge == 1 ? -5.0f : 5.0f));
                    if (candP < searchMin || candP > searchMax) {
                        continue;
                    }
                    float baseDetour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
                    if (minHits == 0 && baseDetour >= bestFallbackScore) {
                        continue;
                    }
                    int h = obs.countHits(candP);
                    if (h > minHits) {
                        continue;
                    }
                    if (h == minHits && baseDetour >= bestFallbackScore) {
                        continue;
                    }
                    boolean conflict = registry.hasConflict(candP, runLo, runHi, busId, relaxedHorizontalTrackGap);
                    float score = baseDetour + (conflict ? 180.0f : 0.0f);
                    if (h < minHits || score < bestFallbackScore) {
                        minHits = h;
                        bestFallbackScore = score;
                        bestFallbackP = candP;
                    }
                }
            }
        }
        int baseHits = Math.min(obs.countHits(p0), obs.countHits(p1));
        return minHits <= baseHits ? bestFallbackP : Float.NaN;
    }

    /**
     * Finds the closest obstacle-free horizontal track coordinate {@code p} that has zero
     * collision with any existing different-bus horizontal wire overlapping {@code [runLo, runHi]}.
     *
     * <p>Interior inter-row gaps automatically spill overflow wires to adjacent open gaps or
     * unbounded outer top/bottom highways once their clean-pitch capacity is filled, preventing
     * narrow gaps from squeezing many wires into an unreadable stripe.
     */
    private static float findBestObstacleFreeHorizontalTrack(
        float p0,
        float p1,
        float runLo,
        float runHi,
        String busKey,
        List<DagNodeBox> intermediates,
        boolean vertical,
        HorizontalTrackRegistry registry,
        TrackSearchScratch scratch
    ) {
        float baseSpan = Math.abs(p1 - p0);
        float idealP = (p0 + p1) * 0.5f;
        int busId = registry.busId(busKey);

        if (intermediates.isEmpty()) {
            return findOpenSkyHorizontalTrack(p0, p1, idealP, baseSpan, runLo, runHi, busId, registry);
        }

        float loA = Math.min(runLo, runHi) + 2.0f;
        float hiA = Math.max(runLo, runHi) - 2.0f;
        int interSize = intermediates.size();
        scratch.ensureBlockedCapacity(interSize);
        float[] bLo = scratch.blockedLo;
        float[] bHi = scratch.blockedHi;
        int blockedCount = 0;
        for (int i = 0; i < interSize; i++) {
            DagNodeBox n = intermediates.get(i);
            float nLoA = vertical ? n.y() : n.x();
            float nHiA = vertical ? n.maxY() : n.maxX();
            if (nHiA <= loA || nLoA >= hiA) {
                continue;
            }
            bLo[blockedCount] = (vertical ? n.x() : n.y()) - cardClearanceP;
            bHi[blockedCount] = (vertical ? n.maxX() : n.maxY()) + cardClearanceP;
            blockedCount++;
        }
        if (blockedCount == 0) {
            return findOpenSkyHorizontalTrack(p0, p1, idealP, baseSpan, runLo, runHi, busId, registry);
        }
        sortIntervalsByLo(bLo, bHi, 0, blockedCount - 1);

        scratch.ensureMergedCapacity(blockedCount);
        float[] mLo = scratch.mergedLo;
        float[] mHi = scratch.mergedHi;
        int mergedCount = 0;
        float curLo = bLo[0];
        float curHi = bHi[0];
        for (int i = 1; i < blockedCount; i++) {
            if (bLo[i] <= curHi + 1.5f) {
                if (bHi[i] > curHi) curHi = bHi[i];
            } else {
                mLo[mergedCount] = curLo;
                mHi[mergedCount] = curHi;
                mergedCount++;
                curLo = bLo[i];
                curHi = bHi[i];
            }
        }
        mLo[mergedCount] = curLo;
        mHi[mergedCount] = curHi;
        mergedCount++;

        // Pass 1: strict clear horizontal separation (5.5px min gap, 7.0px nominal pitch).
        float bestStrict = pickConflictFreeTrackFromMerged(
            mLo,
            mHi,
            mergedCount,
            p0,
            p1,
            runLo,
            runHi,
            busId,
            registry,
            minHorizontalTrackGap,
            busAlleyPitch,
            busMaxDetour
        );
        if (Float.isFinite(bestStrict)) {
            return bestStrict;
        }

        // Pass 2: allow relaxed 4.5px gap inside closer interior gaps or wider outer detour up to 1.8x cap.
        float bestRelaxed = pickConflictFreeTrackFromMerged(
            mLo,
            mHi,
            mergedCount,
            p0,
            p1,
            runLo,
            runHi,
            busId,
            registry,
            relaxedHorizontalTrackGap,
            5.5f,
            busMaxDetour * 1.8f
        );
        if (Float.isFinite(bestRelaxed)) {
            return bestRelaxed;
        }

        // Pass 3: minimum-overlap card boundary fallback with conflict-avoidance nudge.
        // Prune by hit count and base detour BEFORE querying HorizontalTrackRegistry to avoid
        // redundant spatial checks on candidates that cannot beat the current best.
        float searchMin = Math.min(p0, p1) - 220.0f;
        float searchMax = Math.max(p0, p1) + 220.0f;
        int minHits = Integer.MAX_VALUE;
        float bestFallbackScore = Float.POSITIVE_INFINITY;
        float bestFallbackP = Float.NaN;
        for (int bi = 0; bi < blockedCount; bi++) {
            for (int side = 0; side < 2; side++) {
                float baseCand = side == 0 ? (bLo[bi] - 2.0f) : (bHi[bi] + 2.0f);
                for (int nudge = 0; nudge <= 2; nudge++) {
                    float candP = baseCand + (nudge == 0 ? 0f : (nudge == 1 ? -5.0f : 5.0f));
                    if (candP < searchMin || candP > searchMax) {
                        continue;
                    }
                    int h = countPerpHits(candP, runLo, runHi, intermediates, vertical);
                    if (h > minHits) {
                        continue;
                    }
                    float baseDetour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
                    if (h == minHits && baseDetour >= bestFallbackScore) {
                        continue;
                    }
                    boolean conflict = registry.hasConflict(candP, runLo, runHi, busId, relaxedHorizontalTrackGap);
                    float score = baseDetour + (conflict ? 180.0f : 0.0f);
                    if (h < minHits || score < bestFallbackScore) {
                        minHits = h;
                        bestFallbackScore = score;
                        bestFallbackP = candP;
                    }
                }
            }
        }
        int baseHits = Math.min(
            countPerpHits(p0, runLo, runHi, intermediates, vertical),
            countPerpHits(p1, runLo, runHi, intermediates, vertical)
        );
        return minHits <= baseHits ? bestFallbackP : Float.NaN;
    }

    private static float findOpenSkyHorizontalTrack(
        float p0,
        float p1,
        float idealP,
        float baseSpan,
        float runLo,
        float runHi,
        int busId,
        HorizontalTrackRegistry registry
    ) {
        float bestP = Float.NaN;
        float bestDetour = Float.POSITIVE_INFINITY;
        for (int ai = 0; ai < 3; ai++) {
            float anchor = ai == 0 ? p0 : (ai == 1 ? p1 : idealP);
            for (int step = 0; step <= 64; step++) {
                int cCount = step == 0 ? 1 : 2;
                for (int ci = 0; ci < cCount; ci++) {
                    float candP = step == 0
                            ? anchor
                            : (ci == 0 ? anchor - step * busAlleyPitch : anchor + step * busAlleyPitch);
                    float detour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
                    if (detour >= bestDetour) {
                        continue;
                    }
                    if (!registry.hasConflict(candP, runLo, runHi, busId, minHorizontalTrackGap)) {
                        bestDetour = detour;
                        bestP = candP;
                    }
                }
                if (Float.isFinite(bestP) && step * busAlleyPitch * 2.0f > bestDetour) {
                    break;
                }
            }
        }
        return bestP;
    }

    private static void sortIntervalsByLo(float[] lo, float[] hi, int left, int right) {
        if (right - left <= 16) {
            for (int i = left + 1; i <= right; i++) {
                float kLo = lo[i];
                float kHi = hi[i];
                int j = i - 1;
                while (j >= left && lo[j] > kLo) {
                    lo[j + 1] = lo[j];
                    hi[j + 1] = hi[j];
                    j--;
                }
                lo[j + 1] = kLo;
                hi[j + 1] = kHi;
            }
            return;
        }
        int mid = (left + right) >>> 1;
        float pivot = lo[mid];
        int i = left;
        int j = right;
        while (i <= j) {
            while (lo[i] < pivot) i++;
            while (lo[j] > pivot) j--;
            if (i <= j) {
                float tl = lo[i];
                float th = hi[i];
                lo[i] = lo[j];
                hi[i] = hi[j];
                lo[j] = tl;
                hi[j] = th;
                i++;
                j--;
            }
        }
        if (left < j) sortIntervalsByLo(lo, hi, left, j);
        if (i < right) sortIntervalsByLo(lo, hi, i, right);
    }

    private static float pickConflictFreeTrackFromMerged(
        float[] mergedLo,
        float[] mergedHi,
        int mergedCount,
        float p0,
        float p1,
        float runLo,
        float runHi,
        int busId,
        HorizontalTrackRegistry registry,
        float minGap,
        float pitch,
        float maxDetour
    ) {
        float baseSpan = Math.abs(p1 - p0);
        float minP = Math.min(p0, p1);
        float maxP = Math.max(p0, p1);
        float idealP = (p0 + p1) * 0.5f;
        float bestScore = Float.POSITIVE_INFINITY;
        float bestP = Float.NaN;

        // 1. Test every obstacle-free interior inter-row gap, probing distinct pitch-spaced lanes inside it.
        for (int i = 0; i < mergedCount - 1; i++) {
            float gLo = mergedHi[i];
            float gHi = mergedLo[i + 1];
            float span = gHi - gLo;
            if (span < 1.5f) {
                continue;
            }
            float quickDetour = gHi < minP
                    ? (minP - gHi) * 2.0f
                    : (gLo > maxP ? (gLo - maxP) * 2.0f : 0.0f);
            if (quickDetour > maxDetour || quickDetour >= bestScore) {
                continue;
            }
            float pad = Math.min(1.5f, span * 0.2f);
            float usableLo = gLo + pad;
            float usableHi = gHi - pad;
            float usable = Math.max(0.0f, usableHi - usableLo);

            int slots = Math.max(1, (int) Math.floor(usable / pitch) + 1);
            float step = slots <= 1 ? 0.0f : usable / (float) (slots - 1);
            for (int s = 0; s < slots; s++) {
                float candP = slots == 1 ? (usableLo + usableHi) * 0.5f : (usableLo + s * step);
                float detour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
                float score = detour + Math.abs(candP - idealP) * 0.02f;
                if (detour <= maxDetour && score < bestScore && !registry.hasConflict(candP, runLo, runHi, busId, minGap)) {
                    bestScore = score;
                    bestP = candP;
                }
            }
            // Also probe the point inside [usableLo, usableHi] nearest idealP for minimal bend when gap is tall.
            if (usable > pitch * 2.0f) {
                float clampedIdeal = Math.max(usableLo, Math.min(usableHi, idealP));
                float detour = (Math.abs(clampedIdeal - p0) + Math.abs(clampedIdeal - p1)) - baseSpan;
                float score = detour + Math.abs(clampedIdeal - idealP) * 0.02f;
                if (detour <= maxDetour && score < bestScore && !registry.hasConflict(clampedIdeal, runLo, runHi, busId, minGap)) {
                    bestScore = score;
                    bestP = clampedIdeal;
                }
            }
        }

        // 2. Test UNBOUNDED outer top bypass (stepping upward at full pitch until conflict-free!).
        float topBase = mergedLo[0] - 8.0f;
        for (int k = 0; k < 96; k++) {
            float candP = topBase - k * pitch;
            float detour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
            float score = detour + 12.0f + Math.abs(candP - idealP) * 0.02f;
            if (detour > maxDetour || score >= bestScore) {
                break;
            }
            if (!registry.hasConflict(candP, runLo, runHi, busId, minGap)) {
                bestScore = score;
                bestP = candP;
                break;
            }
        }

        // 3. Test UNBOUNDED outer bottom bypass (stepping downward at full pitch until conflict-free!).
        float botBase = mergedHi[mergedCount - 1] + 8.0f;
        for (int k = 0; k < 96; k++) {
            float candP = botBase + k * pitch;
            float detour = (Math.abs(candP - p0) + Math.abs(candP - p1)) - baseSpan;
            float score = detour + 12.0f + Math.abs(candP - idealP) * 0.02f;
            if (detour > maxDetour || score >= bestScore) {
                break;
            }
            if (!registry.hasConflict(candP, runLo, runHi, busId, minGap)) {
                bestScore = score;
                bestP = candP;
                break;
            }
        }

        return bestP;
    }

    private static float[] buildRawPolyline(PlannedEdgeRoute plan, boolean vertical) {
        if (plan.routeKind == RouteKind.loopBack) {
            float x0 = plan.edge.x0();
            float y0 = plan.edge.y0();
            float x1 = plan.edge.x1();
            float y1 = plan.edge.y1();
            float dropY = Math.max(Math.max(y0, y1) + 14.0f, plan.edge.cy0());
            return new float[]{x0, y0, x0, dropY, x1, dropY, x1, y1};
        }
        if (plan.routeKind == RouteKind.straight) {
            return new float[]{plan.edge.x0(), plan.edge.y0(), plan.edge.x1(), plan.edge.y1()};
        }
        if (plan.routeKind == RouteKind.late3 || plan.routeKind == RouteKind.early3) {
            float midA = plan.routeKind == RouteKind.late3 ? plan.entryTrackA : plan.exitTrackA;
            if (Math.abs(plan.p1 - plan.p0) < 1.5f) {
                return new float[]{plan.edge.x0(), plan.edge.y0(), plan.edge.x1(), plan.edge.y1()};
            }
            return vertical
                    ? new float[]{plan.p0, plan.a0, plan.p0, midA, plan.p1, midA, plan.p1, plan.a1}
                    : new float[]{plan.a0, plan.p0, midA, plan.p0, midA, plan.p1, plan.a1, plan.p1};
        }
        // 5-segment obstacle-avoiding bus route (collapsing redundant corners cleanly).
        float exitA = plan.exitTrackA;
        float entryA = plan.entryTrackA;
        float busP = plan.busP;
        if (Math.abs(entryA - exitA) < 2.0f) {
            float midA = (exitA + entryA) * 0.5f;
            return vertical
                    ? new float[]{plan.p0, plan.a0, plan.p0, midA, plan.p1, midA, plan.p1, plan.a1}
                    : new float[]{plan.a0, plan.p0, midA, plan.p0, midA, plan.p1, plan.a1, plan.p1};
        }
        boolean flatStart = Math.abs(busP - plan.p0) < 1.5f;
        boolean flatEnd = Math.abs(busP - plan.p1) < 1.5f;
        if (flatStart && flatEnd) {
            return new float[]{plan.edge.x0(), plan.edge.y0(), plan.edge.x1(), plan.edge.y1()};
        }
        if (flatStart) {
            return vertical
                    ? new float[]{plan.p0, plan.a0, plan.p0, entryA, plan.p1, entryA, plan.p1, plan.a1}
                    : new float[]{plan.a0, plan.p0, entryA, plan.p0, entryA, plan.p1, plan.a1, plan.p1};
        }
        if (flatEnd) {
            return vertical
                    ? new float[]{plan.p0, plan.a0, plan.p0, exitA, plan.p1, exitA, plan.p1, plan.a1}
                    : new float[]{plan.a0, plan.p0, exitA, plan.p0, exitA, plan.p1, plan.a1, plan.p1};
        }
        return vertical
                ? new float[]{plan.p0, plan.a0, plan.p0, exitA, busP, exitA, busP, entryA, plan.p1, entryA, plan.p1, plan.a1}
                : new float[]{plan.a0, plan.p0, exitA, plan.p0, exitA, busP, entryA, busP, entryA, plan.p1, plan.a1, plan.p1};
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
            float dropY = Math.max(Math.max(y0, y1) + 14.0f, edge.cy0() + offsetY);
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
            float dropY = Math.max(Math.max(y0, y1) + 14.0f, edge.cy0() + offsetY);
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
        float[] buf = new float[count * 4 - 4];
        int w = 0;
        buf[w++] = pts[0];
        buf[w++] = pts[1];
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
                buf[w++] = cx;
                buf[w++] = cy;
                continue;
            }
            buf[w++] = cx - (dx0 / len0) * chamfer;
            buf[w++] = cy - (dy0 / len0) * chamfer;
            buf[w++] = cx + (dx1 / len1) * chamfer;
            buf[w++] = cy + (dy1 / len1) * chamfer;
        }
        buf[w++] = pts[(count - 1) * 2];
        buf[w++] = pts[(count - 1) * 2 + 1];
        return w == buf.length ? buf : Arrays.copyOf(buf, w);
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
