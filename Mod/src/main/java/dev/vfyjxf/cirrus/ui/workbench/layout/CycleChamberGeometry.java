package dev.vfyjxf.cirrus.ui.workbench.layout;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared single-source-of-truth geometry for expanded {@code CycleLoopStep} compound chambers:
 * header bar, dedicated Left (IN / SEED) & Right (OUT / BYP) terminal bays, inner card grid
 * corridors, port jack coordinates, and the bottom return-carrier channel.
 *
 * <p>Used identically by {@link LayoutGeometry}, {@link PlanDagLayout} (for emitting real routed
 * {@link DagEdgeRoute} endpoints), and {@code StepNodeCardRenderer} (for rendering the terminal
 * bay frames and port icons).
 */
public final class CycleChamberGeometry {

    public static final int cycleHeaderHeight = 22;
    public static final int massStripHeight = 0;
    public static final int topBarHeight = 2 + cycleHeaderHeight;
    public static final int sidePadding = 14;
    public static final int terminalBayWidth = 44;
    public static final int terminalCorridorGap = 42;
    public static final int terminalHeaderHeight = 14;
    public static final int terminalSlotSize = 18;
    public static final int terminalSlotGap = 4;
    public static final int terminalSectionGap = 10;
    public static final int terminalTopPad = 6;
    public static final int terminalBottomPad = 8;
    public static final int topCardMargin = 36;
    public static final int bottomCardMargin = 22;
    public static final int returnTrackPitch = 26;
    public static final int returnBusMinHeight = 42;

    private CycleChamberGeometry() {}

    public record BayRect(int x, int y, int width, int height) {
        public int maxX() {
            return x + width;
        }

        public int maxY() {
            return y + height;
        }
    }

    public record PortAnchor(
        CycleTopologyModel.BoundaryPort port,
        int itemX,
        int itemY,
        float jackX,
        float jackY,
        boolean sectionSplitBefore
    ) {}

    public record ChamberLayout(
        int bodyTop,
        int busTop,
        int busHeight,
        @Nullable BayRect leftBay,
        @Nullable BayRect rightBay,
        List<PortAnchor> leftAnchors,
        List<PortAnchor> rightAnchors
    ) {}

    public static float bayRequiredHeight(List<CycleTopologyModel.BoundaryPort> ports) {
        if (ports == null || ports.isEmpty()) {
            return 0.0f;
        }
        boolean split = hasSectionSplit(ports);
        return terminalHeaderHeight
                + terminalTopPad
                + ports.size() * terminalSlotSize
                + Math.max(0, ports.size() - 1) * terminalSlotGap
                + (split ? terminalSectionGap : 0)
                + terminalBottomPad;
    }

    /**
     * Returns only external feed ports for the expanded Left Terminal Bay (circulating seeds are
     * already depicted on the bottom return-carrier arcs and omitted from the bay).
     */
    public static List<CycleTopologyModel.BoundaryPort> feedPortsOf(CycleTopologyModel.Analysis analysis) {
        if (analysis == null || analysis.leftPorts().isEmpty()) {
            return List.of();
        }
        List<CycleTopologyModel.BoundaryPort> feeds = new ArrayList<>(analysis.leftPorts().size());
        for (CycleTopologyModel.BoundaryPort port : analysis.leftPorts()) {
            if (port.role() == CycleTopologyModel.PortRole.feed) {
                feeds.add(port);
            }
        }
        return List.copyOf(feeds);
    }

    public static ChamberLayout compute(DagNodeBox loopBox, CycleTopologyModel.Analysis analysis) {
        int x = Math.round(loopBox.x());
        int y = Math.round(loopBox.y());
        int width = Math.max(48, Math.round(loopBox.width()));
        int height = Math.max(48, Math.round(loopBox.height()));
        int inset = 2;
        int bodyTop = y + topBarHeight + 1;

        float innerBottom = bodyTop + 40.0f;
        for (DagNodeBox child : loopBox.innerLoopNodes()) {
            innerBottom = Math.max(innerBottom, child.maxY());
        }
        List<CycleTopologyModel.BoundaryPort> leftFeedPorts = feedPortsOf(analysis);
        float leftNeed = bayRequiredHeight(leftFeedPorts);
        float rightNeed = bayRequiredHeight(analysis.rightPorts());
        int bayMinBottom = bodyTop + 10 + Math.round(Math.max(leftNeed, rightNeed));
        int desiredBusTop = Math.max(Math.round(innerBottom) + bottomCardMargin, bayMinBottom + 8);
        int returnBusReserve = Math.max(returnBusMinHeight, analysis.returnTrackCount() * returnTrackPitch + 18);
        int maxBusTop = y + height - inset - returnBusReserve;
        int busTop = Math.min(desiredBusTop, Math.max(bodyTop + 24, maxBusTop));
        int busHeight = Math.max(18, y + height - inset - busTop);

        int bayAreaTop = bodyTop + 10;
        int bayAreaH = Math.max(28, busTop - 10 - bayAreaTop);

        BayRect leftBay = null;
        List<PortAnchor> leftAnchors = List.of();
        if (!leftFeedPorts.isEmpty()) {
            int bayH = Math.min(bayAreaH, Math.max(Math.round(leftNeed), Math.min(bayAreaH, 92)));
            int bayY = bayAreaTop + Math.max(0, (bayAreaH - bayH) / 2);
            leftBay = new BayRect(x + sidePadding, bayY, terminalBayWidth, bayH);
            leftAnchors = buildAnchors(leftFeedPorts, leftBay, true);
        }

        BayRect rightBay = null;
        List<PortAnchor> rightAnchors = List.of();
        if (!analysis.rightPorts().isEmpty()) {
            int bayH = Math.min(bayAreaH, Math.max(Math.round(rightNeed), Math.min(bayAreaH, 92)));
            int bayY = bayAreaTop + Math.max(0, (bayAreaH - bayH) / 2);
            rightBay = new BayRect(x + width - sidePadding - terminalBayWidth, bayY, terminalBayWidth, bayH);
            rightAnchors = buildAnchors(analysis.rightPorts(), rightBay, false);
        }

        return new ChamberLayout(bodyTop, busTop, busHeight, leftBay, rightBay, leftAnchors, rightAnchors);
    }

    private static boolean hasSectionSplit(List<CycleTopologyModel.BoundaryPort> ports) {
        if (ports.size() < 2) {
            return false;
        }
        CycleTopologyModel.PortRole first = ports.get(0).role();
        for (int i = 1; i < ports.size(); i++) {
            if (ports.get(i).role() != first) {
                return true;
            }
        }
        return false;
    }

    private static List<PortAnchor> buildAnchors(
        List<CycleTopologyModel.BoundaryPort> ports,
        BayRect bay,
        boolean leftSide
    ) {
        boolean split = hasSectionSplit(ports);
        int contentH = ports.size() * terminalSlotSize
                + Math.max(0, ports.size() - 1) * terminalSlotGap
                + (split ? terminalSectionGap : 0);
        int innerTop = bay.y() + terminalHeaderHeight + 1;
        int innerH = Math.max(terminalSlotSize, bay.height() - terminalHeaderHeight - 2);
        int cursorY = innerTop + Math.max(terminalTopPad / 2, (innerH - contentH) / 2);
        int itemX = bay.x() + (bay.width() - terminalSlotSize) / 2;
        float jackX = leftSide ? bay.maxX() : bay.x();

        List<PortAnchor> anchors = new ArrayList<>(ports.size());
        CycleTopologyModel.PortRole prevRole = null;
        for (int i = 0; i < ports.size(); i++) {
            CycleTopologyModel.BoundaryPort port = ports.get(i);
            boolean splitBefore = prevRole != null && prevRole != port.role();
            if (splitBefore) {
                cursorY += terminalSectionGap;
            }
            int itemY = cursorY;
            float jackY = itemY + terminalSlotSize * 0.5f;
            anchors.add(new PortAnchor(port, itemX, itemY, jackX, jackY, splitBefore));
            cursorY += terminalSlotSize + terminalSlotGap;
            prevRole = port.role();
        }
        return List.copyOf(anchors);
    }
}
