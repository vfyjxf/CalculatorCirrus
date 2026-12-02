package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
    public static final int terminalCorridorGap = 56;
    public static final int terminalBayStackGap = 10;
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
        @Nullable BayRect catalystBay,
        @Nullable BayRect rightBay,
        List<PortAnchor> leftAnchors,
        List<PortAnchor> catalystAnchors,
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
     * Returns only external consumed feed ports for the expanded Left Feed Bay.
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

    /**
     * Returns non-consumed catalysts (explicit recipe catalysts + circulating working carriers)
     * displayed in a dedicated Catalyst Bay beside the Input Bay without cluttering feed wires.
     */
    public static List<CycleTopologyModel.BoundaryPort> catalystPortsOf(CycleTopologyModel.Analysis analysis) {
        if (analysis == null) {
            return List.of();
        }
        List<CycleTopologyModel.BoundaryPort> result = new ArrayList<>();
        Set<ComponentStackKey> seen = new LinkedHashSet<>();
        for (CycleTopologyModel.StepFlowSummary step : analysis.steps()) {
            for (ComponentStackKey cat : step.catalysts()) {
                if (cat != null && seen.add(cat)) {
                    result.add(new CycleTopologyModel.BoundaryPort(CycleTopologyModel.PortRole.catalyst, cat, 1L, 1L, step.index()));
                }
            }
        }
        for (CycleTopologyModel.BoundaryPort port : analysis.leftPorts()) {
            if (port.role() == CycleTopologyModel.PortRole.seed && seen.add(port.resource())) {
                result.add(port);
            }
        }
        return List.copyOf(result);
    }

    public static float leftRailRequiredHeight(CycleTopologyModel.Analysis analysis) {
        float feedH = bayRequiredHeight(feedPortsOf(analysis));
        float catH = bayRequiredHeight(catalystPortsOf(analysis));
        if (feedH > 0.0f && catH > 0.0f) {
            return feedH + terminalBayStackGap + catH;
        }
        return feedH + catH;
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
        List<CycleTopologyModel.BoundaryPort> catalystPorts = catalystPortsOf(analysis);
        float feedNeed = bayRequiredHeight(leftFeedPorts);
        float catNeed = bayRequiredHeight(catalystPorts);
        float leftNeed = leftRailRequiredHeight(analysis);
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
        BayRect catalystBay = null;
        List<PortAnchor> catalystAnchors = List.of();
        int bayX = x + sidePadding;
        if (!leftFeedPorts.isEmpty() && !catalystPorts.isEmpty()) {
            int feedH = Math.max(terminalHeaderHeight + terminalSlotSize + 8, Math.round(feedNeed));
            int catH = Math.max(terminalHeaderHeight + terminalSlotSize + 8, Math.round(catNeed));
            int totalH = feedH + terminalBayStackGap + catH;
            if (totalH > bayAreaH) {
                int avail = Math.max(24, bayAreaH - terminalBayStackGap);
                feedH = Math.max(24, Math.round(avail * (feedNeed / Math.max(1.0f, feedNeed + catNeed))));
                catH = Math.max(24, avail - feedH);
                totalH = feedH + terminalBayStackGap + catH;
            }
            int startY = bayAreaTop + Math.max(0, (bayAreaH - totalH) / 2);
            leftBay = new BayRect(bayX, startY, terminalBayWidth, feedH);
            leftAnchors = buildAnchors(leftFeedPorts, leftBay, true);
            catalystBay = new BayRect(bayX, startY + feedH + terminalBayStackGap, terminalBayWidth, catH);
            catalystAnchors = buildAnchors(catalystPorts, catalystBay, true);
        } else if (!leftFeedPorts.isEmpty()) {
            int bayH = Math.min(bayAreaH, Math.max(Math.round(feedNeed), Math.min(bayAreaH, 92)));
            int bayY = bayAreaTop + Math.max(0, (bayAreaH - bayH) / 2);
            leftBay = new BayRect(bayX, bayY, terminalBayWidth, bayH);
            leftAnchors = buildAnchors(leftFeedPorts, leftBay, true);
        } else if (!catalystPorts.isEmpty()) {
            int bayH = Math.min(bayAreaH, Math.max(Math.round(catNeed), Math.min(bayAreaH, 68)));
            int bayY = bayAreaTop + Math.max(0, (bayAreaH - bayH) / 2);
            catalystBay = new BayRect(bayX, bayY, terminalBayWidth, bayH);
            catalystAnchors = buildAnchors(catalystPorts, catalystBay, true);
        }

        BayRect rightBay = null;
        List<PortAnchor> rightAnchors = List.of();
        if (!analysis.rightPorts().isEmpty()) {
            int bayH = Math.min(bayAreaH, Math.max(Math.round(rightNeed), Math.min(bayAreaH, 92)));
            int bayY = bayAreaTop + Math.max(0, (bayAreaH - bayH) / 2);
            rightBay = new BayRect(x + width - sidePadding - terminalBayWidth, bayY, terminalBayWidth, bayH);
            rightAnchors = buildAnchors(analysis.rightPorts(), rightBay, false);
        }

        return new ChamberLayout(
            bodyTop,
            busTop,
            busHeight,
            leftBay,
            catalystBay,
            rightBay,
            leftAnchors,
            catalystAnchors,
            rightAnchors
        );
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
