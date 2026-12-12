package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorInputKeyMappings;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.DagEdgeStyle;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLodLevel;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltipRenderer;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Draws the five edge kinds with mitered chamfered conduits, distinct resource hues, vector arrowheads, and port jacks.
 */
public final class DagEdgeRenderer {

    public static final int particleSamples = 24;
    public static final int cardPadding = 5;
    public static final int cardRow = 11;
    public static final float controlMin = 28.0f;
    public static final float loopControlMin = 20.0f;
    public static final float loopSag = 24.0f;
    public static final int minimapSamples = 8;

    private static final String keySource = "cirrus.ui.workbench.flow.edge.source";
    private static final String keyTarget = "cirrus.ui.workbench.flow.edge.target";
    private static final String keyProduced = "cirrus.ui.workbench.flow.edge.produced";
    private static final String keyConsumed = "cirrus.ui.workbench.flow.edge.consumed";
    private static final int maxHueCacheEntries = 4096;
    private static final ConcurrentHashMap<StackKey, Integer> hueBucketCache = new ConcurrentHashMap<>();

    private DagEdgeRenderer() {}

    /**
     * Immutable precomputed polyline geometry built once per edge on layout rebuild so per-frame
     * edge rendering performs zero trim/normal/length/bbox/string-hue allocations and skips
     * off-screen segments completely.
     */
    public static final class PrecomputedPolyline {
        final float[] pts;
        private final float[] bodyPts;
        private final float[] miterX;
        private final float[] miterY;
        private final float[] offsetX;
        private final float[] offsetY;
        private final float[] cumLen;
        private final float totalLen;
        private final float minX;
        private final float minY;
        private final float maxX;
        private final float maxY;
        private final int hueBucket;
        private final float tipX;
        private final float tipY;
        private final float dirUx;
        private final float dirUy;
        private final boolean hasTerminal;

        private PrecomputedPolyline(
            float[] pts,
            float[] bodyPts,
            float[] miterX,
            float[] miterY,
            float[] offsetX,
            float[] offsetY,
            float[] cumLen,
            float totalLen,
            float minX,
            float minY,
            float maxX,
            float maxY,
            int hueBucket,
            float tipX,
            float tipY,
            float dirUx,
            float dirUy,
            boolean hasTerminal
        ) {
            this.pts = pts;
            this.bodyPts = bodyPts;
            this.miterX = miterX;
            this.miterY = miterY;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.cumLen = cumLen;
            this.totalLen = totalLen;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.hueBucket = hueBucket;
            this.tipX = tipX;
            this.tipY = tipY;
            this.dirUx = dirUx;
            this.dirUy = dirUy;
            this.hasTerminal = hasTerminal;
        }

        public static PrecomputedPolyline of(DagEdgeRoute edge, float[] pts) {
            float trim = switch (edge.kind()) {
                case machine -> 4.2f;
                case catalyst -> 4.0f;
                case autoLine, material, loopBack, cycleFeed, cycleTransfer, cycleOutput -> 7.0f;
            };
            return build(edge.resource(), pts, trim);
        }

        private static PrecomputedPolyline build(@Nullable StackKey resource, float[] pts, float trim) {
            float minX = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < pts.length; i += 2) {
                float x = pts[i];
                float y = pts[i + 1];
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
            if (!Float.isFinite(minX)) {
                minX = maxX = minY = maxY = 0f;
            }
            float[] bodyPts = trimEnd(pts, trim);
            int count = bodyPts.length / 2;
            float[] miterX = new float[count];
            float[] miterY = new float[count];
            float[] offsetX = new float[count];
            float[] offsetY = new float[count];
            float[] cumLen = new float[count];
            float walked = 0f;
            for (int i = 0; i < count; i++) {
                float px = bodyPts[i * 2];
                float py = bodyPts[i * 2 + 1];
                if (i > 0) {
                    walked += (float) Math.hypot(px - bodyPts[(i - 1) * 2], py - bodyPts[(i - 1) * 2 + 1]);
                }
                cumLen[i] = walked;
                boolean hasPrev = false;
                float pnx = 0f;
                float pny = 0f;
                if (i > 0) {
                    float dx = px - bodyPts[(i - 1) * 2];
                    float dy = py - bodyPts[(i - 1) * 2 + 1];
                    float len = (float) Math.hypot(dx, dy);
                    if (len >= 1e-4f) {
                        pnx = -dy / len;
                        pny = dx / len;
                        hasPrev = true;
                    }
                }
                boolean hasNext = false;
                float nnx = 0f;
                float nny = 0f;
                if (i + 1 < count) {
                    float dx = bodyPts[(i + 1) * 2] - px;
                    float dy = bodyPts[(i + 1) * 2 + 1] - py;
                    float len = (float) Math.hypot(dx, dy);
                    if (len >= 1e-4f) {
                        nnx = -dy / len;
                        nny = dx / len;
                        hasNext = true;
                    }
                }
                float nx;
                float ny;
                float scale = 1.0f;
                if (hasPrev && hasNext) {
                    float mx = pnx + nnx;
                    float my = pny + nny;
                    float mLen = (float) Math.hypot(mx, my);
                    if (mLen > 1e-4f) {
                        nx = mx / mLen;
                        ny = my / mLen;
                        float dot = nx * nnx + ny * nny;
                        scale = dot > 0.35f ? Math.min(1.65f, 1.0f / dot) : 1.0f;
                    } else {
                        nx = nnx;
                        ny = nny;
                    }
                } else if (hasNext) {
                    nx = nnx;
                    ny = nny;
                } else if (hasPrev) {
                    nx = pnx;
                    ny = pny;
                } else {
                    nx = 0f;
                    ny = 1f;
                }
                miterX[i] = nx * scale;
                miterY[i] = ny * scale;
                offsetX[i] = px - nx * 0.55f;
                offsetY[i] = py - ny * 0.55f;
            }
            int fullCount = pts.length / 2;
            float tipX = 0f;
            float tipY = 0f;
            float dirUx = 1f;
            float dirUy = 0f;
            boolean hasTerminal = false;
            if (fullCount >= 2) {
                tipX = pts[(fullCount - 1) * 2];
                tipY = pts[(fullCount - 1) * 2 + 1];
                for (int idx = fullCount - 2; idx >= 0; idx--) {
                    float fx = pts[idx * 2];
                    float fy = pts[idx * 2 + 1];
                    float dx = tipX - fx;
                    float dy = tipY - fy;
                    float dist = (float) Math.hypot(dx, dy);
                    if (dist >= 0.5f) {
                        dirUx = dx / dist;
                        dirUy = dy / dist;
                        hasTerminal = true;
                        break;
                    }
                }
                if (!hasTerminal) {
                    float dx = tipX - pts[0];
                    float dy = tipY - pts[1];
                    float dist = (float) Math.hypot(dx, dy);
                    if (dist >= 0.25f) {
                        dirUx = dx / dist;
                        dirUy = dy / dist;
                        hasTerminal = true;
                    }
                }
            }
            return new PrecomputedPolyline(
                pts,
                bodyPts,
                miterX,
                miterY,
                offsetX,
                offsetY,
                cumLen,
                walked,
                minX,
                minY,
                maxX,
                maxY,
                hueBucketOf(resource),
                tipX,
                tipY,
                dirUx,
                dirUy,
                hasTerminal
            );
        }

        public float[] points() {
            return pts.clone();
        }

        public float minX() {
            return minX;
        }

        public float minY() {
            return minY;
        }

        public float maxX() {
            return maxX;
        }

        public float maxY() {
            return maxY;
        }

        public boolean intersects(float visX0, float visY0, float visX1, float visY1, float margin) {
            return maxX + margin >= visX0
                    && minX - margin <= visX1
                    && maxY + margin >= visY0
                    && minY - margin <= visY1;
        }
    }

    /**
     * Precomputed trunk solder-pad junction coordinate built once when orthogonal routes change.
     */
    public record SharedTrunkJunction(float x, float y, DagEdgeRoute route) {}

    public record EdgeState(
        boolean hovered,
        boolean tracedUpstream,
        boolean tracedDownstream,
        boolean criticalPath,
        boolean dimmed
    ) {

        public static final EdgeState idle = new EdgeState(false, false, false, false, false);

        public static EdgeState of(
            boolean hovered,
            boolean upstream,
            boolean downstream,
            boolean critical,
            boolean dimmed
        ) {
            return new EdgeState(hovered, upstream, downstream, critical, dimmed);
        }
    }

    public static void drawEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion
    ) {
        drawEdge(
            canvas,
            edge,
            palette,
            lod,
            state,
            timeMs,
            reducedMotion,
            0.0f,
            0.0f,
            DagEdgeStyle.orthogonal,
            DagLayoutMode.horizontalLr,
            0.5f
        );
    }

    public static void drawEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        float offsetX,
        float offsetY
    ) {
        drawEdge(
            canvas,
            edge,
            palette,
            lod,
            state,
            timeMs,
            reducedMotion,
            offsetX,
            offsetY,
            DagEdgeStyle.orthogonal,
            DagLayoutMode.horizontalLr,
            0.5f
        );
    }

    public static void drawEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        float offsetX,
        float offsetY,
        DagEdgeStyle style,
        DagLayoutMode layoutMode
    ) {
        drawEdge(canvas, edge, palette, lod, state, timeMs, reducedMotion, offsetX, offsetY, style, layoutMode, 0.5f);
    }

    public static void drawEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        float offsetX,
        float offsetY,
        DagEdgeStyle style,
        DagLayoutMode layoutMode,
        float channelRatio
    ) {
        if (canvas == null || edge == null || palette == null) {
            return;
        }
        DagEdgeStyle routing = style == null ? DagEdgeStyle.orthogonal : style;
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        float[] pts = pathPoints(edge, routing, layout, channelRatio, offsetX, offsetY);
        drawEdgeWithPoints(canvas, edge, pts, palette, lod, state, timeMs, reducedMotion, layout, true);
    }

    /**
     * Draws an edge along an explicit precomputed world-space polyline {@code pts}.
     * Callers that defer flow pills to a collision-free overlay pass pass {@code drawInlinePill = false}
     * and invoke {@link #drawDeferredFlowPills} after all conduits are rendered.
     */
    public static void drawEdgeWithPoints(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        float[] pts,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        DagLayoutMode layoutMode,
        boolean drawInlinePill
    ) {
        drawEdgeWithPoints(
            canvas,
            edge,
            pts,
            palette,
            lod,
            state,
            timeMs,
            reducedMotion,
            layoutMode,
            drawInlinePill,
            Float.NEGATIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY,
            Float.POSITIVE_INFINITY
        );
    }

    public static void drawEdgeWithPoints(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        float[] pts,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        DagLayoutMode layoutMode,
        boolean drawInlinePill,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        drawEdgeWithPoints(
            canvas,
            edge,
            pts,
            palette,
            DagLodLevel.Blend.steady(lod),
            state,
            timeMs,
            reducedMotion,
            layoutMode,
            drawInlinePill,
            visX0,
            visY0,
            visX1,
            visY1
        );
    }

    public static void drawEdgeWithPoints(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        float[] pts,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        DagLayoutMode layoutMode,
        boolean drawInlinePill,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        if (canvas == null || edge == null || palette == null || pts == null || pts.length < 4) {
            return;
        }
        EdgeState visual = state == null ? EdgeState.idle : state;
        float trim = switch (edge.kind()) {
            case machine -> 4.2f;
            case catalyst -> 4.0f;
            case autoLine, material, loopBack, cycleFeed, cycleTransfer, cycleOutput -> visual.hovered() ? 8.2f : 7.0f;
        };
        PrecomputedPolyline poly = PrecomputedPolyline.build(edge.resource(), pts, trim);
        drawPrecomputedEdge(
            canvas,
            edge,
            poly,
            palette,
            lodBlend,
            visual,
            timeMs,
            reducedMotion,
            layoutMode,
            drawInlinePill,
            visX0,
            visY0,
            visX1,
            visY1
        );
    }

    /**
     * Zero-allocation viewport-clipped edge renderer operating directly on a {@link PrecomputedPolyline}.
     */
    public static void drawPrecomputedEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        PrecomputedPolyline poly,
        CirrusPalette palette,
        DagLodLevel lod,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        DagLayoutMode layoutMode,
        boolean drawInlinePill,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        drawPrecomputedEdge(
            canvas,
            edge,
            poly,
            palette,
            DagLodLevel.Blend.steady(lod),
            state,
            timeMs,
            reducedMotion,
            layoutMode,
            drawInlinePill,
            visX0,
            visY0,
            visX1,
            visY1
        );
    }

    public static void drawPrecomputedEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        PrecomputedPolyline poly,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        EdgeState state,
        long timeMs,
        boolean reducedMotion,
        DagLayoutMode layoutMode,
        boolean drawInlinePill,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        if (canvas == null || edge == null || palette == null || poly == null || poly.pts.length < 4) {
            return;
        }
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        EdgeState visual = state == null ? EdgeState.idle : state;
        DagLodLevel.Blend blend = lodBlend == null ? DagLodLevel.Blend.blueprint : lodBlend;
        float detailBlend = blend.detail();
        PrecomputedPolyline activePoly = poly;
        if (visual.hovered()
                && (edge.kind() == DagEdgeRoute.EdgeKind.material
                        || edge.kind() == DagEdgeRoute.EdgeKind.autoLine
                        || edge.kind().isCycleInternal())) {
            activePoly = PrecomputedPolyline.build(edge.resource(), poly.pts, 8.2f);
        }
        boolean traced = visual.tracedUpstream() || visual.tracedDownstream();
        boolean emphasized = visual.hovered() || traced;
        float idleAlpha = emphasized ? 1.0f : (edge.kind() == DagEdgeRoute.EdgeKind.machine ? 0.62f : 0.88f);
        float dim = (visual.dimmed() ? 0.13f : 1.0f) * idleAlpha;
        int color = colorOf(edge, activePoly.hueBucket, palette, visual);
        float thickness = thicknessOf(edge, detailBlend, visual) + (traced ? 0.55f : 0.0f);
        int faded = StepNodeCardRenderer.withAlpha(color, dim);
        boolean dark = OreUiPaint.isDark(palette);
        int sleeveBase = dark ? OreUiPaint.outerInk(palette) : palette.cardSurface();
        int casing = StepNodeCardRenderer.withAlpha(sleeveBase, dim * (dark ? 0.86f : 0.88f));
        int groove = StepNodeCardRenderer.withAlpha(sleeveBase, dim * 0.92f);
        int bevelRim = StepNodeCardRenderer.withAlpha(color, dim * (dark ? 0.20f : 0.14f));
        int coreHighlight = StepNodeCardRenderer.withAlpha(
            OreUiPaint.lighten(color, dark ? 0.45f : 0.28f),
            dim * (visual.hovered() ? 0.78f : 0.42f) * detailBlend
        );

        float x0 = activePoly.pts[0];
        float y0 = activePoly.pts[1];

        boolean showCriticalGlow = visual.criticalPath() && edge.kind() != DagEdgeRoute.EdgeKind.machine;
        if (showCriticalGlow || visual.hovered() || traced) {
            int glowBase = visual.hovered() ? palette.focusRing() : traced ? color : palette.edgeCriticalPath();
            float pulse = 0.88f + 0.12f * OreUiMotion.pulse01(timeMs, 1800L, reducedMotion);
            float glowAlpha = visual.hovered() ? 0.32f : traced ? 0.24f : 0.22f;
            int glow = StepNodeCardRenderer.withAlpha(glowBase, dim * glowAlpha * pulse);
            drawPrecomputedRibbon(
                canvas,
                activePoly,
                thickness + (visual.hovered() ? 4.0f : 3.0f),
                glow,
                visX0,
                visY0,
                visX1,
                visY1
            );
        }

        boolean activeFlow = visual.hovered() || showCriticalGlow || traced;

        switch (edge.kind()) {
            case material -> {
                // S01 Crisp Cased Tube: compact dark sleeve leaving breathing room between parallel bus tracks
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.6f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 0.7f, bevelRim, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness, faded, visX0, visY0, visX1, visY1);
                if (detailBlend > 0.02f && thickness >= 1.9f) {
                    drawPrecomputedGlintLine(canvas, activePoly, 0.75f, coreHighlight, visX0, visY0, visX1, visY1);
                }
            }
            case autoLine -> {
                // S02 Twin-Rail Dual Core: single dark sheath enclosing two sharp parallel rails
                drawPrecomputedRibbon(canvas, activePoly, thickness + 2.4f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.1f, faded, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, 1.35f, groove, visX0, visY0, visX1, visY1);
            }
            case catalyst -> {
                // Animated cased dash-dot conduit (non-consumed catalyst, distinct rhythm from machine dashes)
                double catalystPeriod = 5.5 + 4.5 + 2.4 + 4.5;
                long catalystCycleMs = activeFlow ? 1200L : 2100L;
                double catalystPhase = (!reducedMotion && !visual.dimmed())
                        ? (Math.floorMod(timeMs, catalystCycleMs) / (double) catalystCycleMs) * catalystPeriod
                        : 0.0;
                int catColor = StepNodeCardRenderer.withAlpha(color, dim * (activeFlow ? 0.96f : 0.84f));
                int catDotColor = StepNodeCardRenderer
                        .withAlpha(OreUiPaint.lighten(color, dark ? 0.36f : 0.18f), dim * 0.94f);
                drawPrecomputedRibbon(
                    canvas,
                    activePoly,
                    thickness + 1.5f,
                    StepNodeCardRenderer.withAlpha(sleeveBase, dim * 0.62f),
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
                drawDashDotRibbonClipped(
                    canvas,
                    activePoly,
                    Math.max(1.4f, thickness * 0.90f),
                    catColor,
                    catDotColor,
                    5.5f,
                    4.5f,
                    2.4f,
                    catalystPhase,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
            case machine -> {
                // Classic animated cased marching dash conduit (non-consumed machine dependency)
                double machinePeriod = 7.4 + 5.0;
                long machineCycleMs = activeFlow ? 1050L : 1850L;
                double machinePhase = (!reducedMotion && !visual.dimmed())
                        ? (Math.floorMod(timeMs, machineCycleMs) / (double) machineCycleMs) * machinePeriod
                        : 0.0;
                int machColor = StepNodeCardRenderer.withAlpha(color, dim * (activeFlow ? 0.95f : 0.76f));
                drawDashedRibbonClipped(
                    canvas,
                    activePoly,
                    thickness + 1.6f,
                    casing,
                    7.8f,
                    4.6f,
                    machinePhase,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
                drawDashedRibbonClipped(
                    canvas,
                    activePoly,
                    Math.max(1.3f, thickness * 0.92f),
                    machColor,
                    7.0f,
                    5.4f,
                    machinePhase,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
            case loopBack -> {
                // S05 Cased Capsule Conduit: continuous dark sheath + recessed trough + glowing capsule segments
                int trough = StepNodeCardRenderer.withAlpha(palette.recessedSurface(), dim * 0.88f);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 2.2f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 0.9f, trough, visX0, visY0, visX1, visY1);
                drawDashedRibbonClipped(
                    canvas,
                    activePoly,
                    Math.max(1.7f, thickness * 0.90f),
                    faded,
                    10.0f,
                    7.0f,
                    0.0,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
            case cycleFeed -> {
                // S04 Hairline Fiber in Wide Jacket: wide matte armored sleeve + subtle colored wash + crisp glowing fiber core
                int jacketBase = dark ? palette.cardSurface() : OreUiPaint.cardFooter(palette);
                int armoredJacket = StepNodeCardRenderer.withAlpha(jacketBase, dim * (dark ? 0.92f : 0.88f));
                int jacketWash = StepNodeCardRenderer.withAlpha(color, dim * (dark ? 0.24f : 0.18f));
                int brightFiber = StepNodeCardRenderer.withAlpha(
                    OreUiPaint.lighten(color, dark ? 0.34f : 0.12f),
                    dim
                );
                drawPrecomputedRibbon(canvas, activePoly, thickness + 2.6f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.4f, armoredJacket, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.1f, jacketWash, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(
                    canvas,
                    activePoly,
                    Math.max(1.25f, thickness * 0.56f),
                    brightFiber,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
            case cycleTransfer -> {
                // S10 Coplanar Triple-Band Waveguide: dark sheath + guard rails + dielectric trench + bright central conductor
                int guardColor = StepNodeCardRenderer.withAlpha(
                    OreUiMotion.lerpColor(color, palette.cycleLoopStep().accent(), 0.42f),
                    dim * (dark ? 0.68f : 0.58f)
                );
                int brightCore = StepNodeCardRenderer.withAlpha(
                    OreUiPaint.lighten(color, dark ? 0.28f : 0.08f),
                    dim
                );
                drawPrecomputedRibbon(canvas, activePoly, thickness + 2.8f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.6f, guardColor, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 0.3f, groove, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(
                    canvas,
                    activePoly,
                    Math.max(1.25f, thickness * 0.60f),
                    brightCore,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
            case cycleOutput -> {
                // S03 Hollow Twin-Wall Glass Conduit: dark casing + luminous glass walls + dark translucent hollow lumen
                int lumenBase = dark ? palette.canvasVoid() : palette.recessedSurface();
                int hollowLumen = StepNodeCardRenderer.withAlpha(
                    OreUiMotion.lerpColor(lumenBase, color, dark ? 0.14f : 0.10f),
                    dim * 0.94f
                );
                drawPrecomputedRibbon(canvas, activePoly, thickness + 2.4f, casing, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(canvas, activePoly, thickness + 1.1f, faded, visX0, visY0, visX1, visY1);
                drawPrecomputedRibbon(
                    canvas,
                    activePoly,
                    Math.max(1.1f, thickness * 0.54f),
                    hollowLumen,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
            }
        }

        // Motion A (Luminous Glint / optical light shuttle) along the polyline
        float glintFactor = activeFlow ? 1.0f : detailBlend;
        if (!reducedMotion && !visual.dimmed() && glintFactor > 0.02f) {
            int seed = (edge.fromStepId().hashCode() * 31) ^ edge.toStepId().hashCode();
            boolean showGlint = (edge.kind() != DagEdgeRoute.EdgeKind.machine && edge.kind() != DagEdgeRoute.EdgeKind.catalyst)
                    || visual.hovered();
            if (showGlint) {
                drawLuminousGlintClipped(
                    canvas,
                    activePoly,
                    color,
                    thickness,
                    dim * glintFactor,
                    timeMs,
                    seed,
                    activeFlow,
                    edge.kind(),
                    dark,
                    visX0,
                    visY0,
                    visX1,
                    visY1
                );
                if (edge.kind() == DagEdgeRoute.EdgeKind.autoLine) {
                    drawPrecomputedRibbon(canvas, activePoly, 1.35f, groove, visX0, visY0, visX1, visY1);
                }
            }
        }

        if (x0 + 6.0f >= visX0 && x0 - 6.0f <= visX1 && y0 + 6.0f >= visY0 && y0 - 6.0f <= visY1) {
            drawSourceJack(canvas, x0, y0, edge.kind(), palette, faded, dim);
        }
        if (activePoly.hasTerminal
                && activePoly.tipX + 14.0f >= visX0
                && activePoly.tipX - 14.0f <= visX1
                && activePoly.tipY + 14.0f >= visY0
                && activePoly.tipY - 14.0f <= visY1) {
            drawPrecomputedTargetTerminal(canvas, activePoly, edge.kind(), casing, faded, visual.hovered());
        }

        if (drawInlinePill && detailBlend > 0.05f && edge.amountFlow() > 0L) {
            boolean showInline = visual.hovered()
                    || (edge.kind() == DagEdgeRoute.EdgeKind.material && activePoly.totalLen + 7.0f >= 92.0f);
            if (showInline) {
                drawFlowPill(
                    canvas,
                    activePoly.pts,
                    edge.resource(),
                    edge.amountFlow(),
                    palette,
                    color,
                    dim * detailBlend,
                    visual.hovered(),
                    layout,
                    null,
                    null
                );
            }
        }
    }

    public static OreUiRichTooltip edgeTooltip(
        DagEdgeRoute edge,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette
    ) {
        Component title = edge.resource() == null
                ? edgeKindLabel(edge.kind())
                : StepNodeCardRenderer.nameOf(edge.resource(), resolver);
        int edgeColor = colorOf(edge, palette, EdgeState.idle);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title).icon(edge.resource())
                .badge(edgeKindLabel(edge.kind()), edgeColor)
                .subtitle(edge.fromStepId() + " \u2192 " + edge.toStepId());
        if (edge.kind().isCycleInternal() && edge.amountFlow() > 0L) {
            String flowTitleKey = switch (edge.kind()) {
                case loopBack -> "cirrus.ui.workbench.flow.node.cycle_return_arc";
                case cycleFeed -> "cirrus.ui.workbench.flow.node.cycle_port_feed";
                case cycleOutput -> "cirrus.ui.workbench.flow.node.cycle_port_out";
                default -> "cirrus.ui.workbench.flow.node.cycle_per_round";
            };
            Component rowLabel = edge.kind() == DagEdgeRoute.EdgeKind.cycleTransfer
                    ? Component.translatable("cirrus.ui.workbench.flow.edge.per_round")
                    : Component.translatable(flowTitleKey);
            builder.keyValue(
                rowLabel,
                Component.translatable(
                    "cirrus.ui.workbench.flow.node.cycle_per_round",
                    WorkbenchFormatters.formatResourceAmount(edge.resource(), edge.amountFlow())
                ),
                edgeColor
            );
            if (edge.sourceTotalProduced() > edge.amountFlow()) {
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.edge.total"),
                    Component.literal(WorkbenchFormatters.formatResourceDetailed(edge.resource(), edge.sourceTotalProduced())),
                    OreUiRichTooltip.Tone.secondary
                );
            }
        } else if (edge.amountFlow() > 0L || edge.sourceTotalProduced() > 0L) {
            double ratio = edge.sourceTotalProduced() > 0L
                    ? Math.min(1.0, (double) edge.amountFlow() / edge.sourceTotalProduced())
                    : 1.0;
            String readout = WorkbenchFormatters.formatResourceAmount(edge.resource(), edge.amountFlow()) + " / "
                    + WorkbenchFormatters.formatResourceAmount(edge.resource(), Math.max(edge.amountFlow(), edge.sourceTotalProduced()));
            builder.meter(
                Component.translatable("cirrus.ui.workbench.flow.edge.flow_share"),
                ratio,
                Component.literal(readout),
                edgeColor
            );
            if (WorkbenchFormatters.isFluid(edge.resource())) {
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.amount"),
                    Component.literal(WorkbenchFormatters.formatFluidDetailed(edge.amountFlow())),
                    OreUiRichTooltip.Tone.primary
                );
            }
        }
        builder.keyValue(
            Component.translatable(keySource, ""),
            Component.literal(edge.fromStepId()),
            palette.edgeUpstreamTrace()
        );
        builder.keyValue(
            Component.translatable(keyTarget, ""),
            Component.literal(edge.toStepId()),
            palette.edgeDownstreamTrace()
        );
        if (edge.criticalPath()) {
            builder.pills(
                OreUiRichTooltip.Pill.colored(
                    Component.translatable("cirrus.ui.workbench.flow.edge.critical_path"),
                    palette.edgeCriticalPath()
                )
            );
        }
        builder.footer(
            Component.translatable(
                "cirrus.ui.workbench.flow.tip_edge_footer",
                CalculatorInputKeyMappings.highlightDagPathDisplayName()
            )
        );
        return builder.build();
    }

    public static void drawHoverCard(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        double anchorX,
        double anchorY,
        CirrusPalette palette,
        @Nullable PlanVisualResolver resolver,
        @Nullable WorkbenchThemeMode theme,
        int viewWidth,
        int viewHeight
    ) {
        if (canvas == null || edge == null || palette == null) {
            return;
        }
        OreUiRichTooltip tooltip = edgeTooltip(edge, resolver, palette);
        OreUiRichTooltipRenderer.render(
            canvas,
            tooltip,
            (int) Math.round(anchorX),
            (int) Math.round(anchorY),
            viewWidth,
            viewHeight,
            palette
        );
    }

    public static int colorOf(DagEdgeRoute edge, CirrusPalette palette, EdgeState state) {
        return colorOf(edge, hueBucketOf(edge.resource()), palette, state);
    }

    private static int colorOf(DagEdgeRoute edge, int hueBucket, CirrusPalette palette, EdgeState state) {
        EdgeState visual = state == null ? EdgeState.idle : state;
        if (visual.hovered()) {
            return palette.focusRing();
        }
        if (visual.tracedUpstream()) {
            return palette.edgeUpstreamTrace();
        }
        if (visual.tracedDownstream()) {
            return palette.edgeDownstreamTrace();
        }
        return switch (edge.kind()) {
            case material -> hueBucket < 0 ? palette.edgeMaterial() : paletteHue(hueBucket, palette);
            case catalyst -> palette.edgeCatalyst();
            case machine -> palette.edgeMachine();
            case autoLine -> palette.linePullStep().accent();
            case loopBack -> hueBucket >= 0 ? paletteHue(hueBucket, palette) : palette.cycleLoopStep().accent();
            case cycleFeed -> edge.fromStepId().contains("/$seed/")
                    ? OreUiMotion.lerpColor(palette.cycleLoopStep().accent(), palette.costH(), 0.36f)
                    : OreUiMotion.lerpColor(
                        palette.edgeMaterial(),
                        hueBucket >= 0 ? paletteHue(hueBucket, palette) : palette.craftStep().accent(),
                        0.32f
                    );
            case cycleTransfer -> hueBucket >= 0
                    ? OreUiMotion.lerpColor(paletteHue(hueBucket, palette), palette.cycleLoopStep().accent(), 0.24f)
                    : palette.cycleLoopStep().accent();
            case cycleOutput -> edge.toStepId().contains("/$byp/")
                    ? OreUiMotion.lerpColor(palette.costS(), palette.cycleLoopStep().accent(), 0.45f)
                    : palette.costS();
        };
    }

    public static int resourceConduitColor(@Nullable StackKey resource, CirrusPalette palette) {
        int bucket = hueBucketOf(resource);
        return bucket < 0 ? palette.edgeMaterial() : paletteHue(bucket, palette);
    }

    private static int hueBucketOf(@Nullable StackKey resource) {
        if (resource == null) {
            return -1;
        }
        Integer cached = hueBucketCache.get(resource);
        if (cached != null) {
            return cached;
        }
        if (hueBucketCache.size() >= maxHueCacheEntries) {
            hueBucketCache.clear();
        }
        String id = resource.displayId().toLowerCase(Locale.ROOT);
        int bucket;
        if (id.contains("coal") || id.contains("charcoal") || id.contains("gold") || id.contains("blaze")) {
            bucket = 2;
        } else if (id.contains("redstone") || id.contains("copper") || id.contains("crimson") || id.contains("ruby")) {
            bucket = 4;
        } else if (id.contains("iron") || id.contains("steel") || id.contains("tin") || id.contains("lead")) {
            bucket = 0;
        } else if (id.contains("diamond") || id.contains("lapis") || id.contains("quartz") || id.contains("water")) {
            bucket = 5;
        } else
            if (id.contains("emerald")
                    || id.contains("plank")
                    || id.contains("wood")
                    || id.contains("log")
                    || id.contains("slime")) {
                        bucket = 1;
                    } else
                if (id.contains("amethyst") || id.contains("obsidian") || id.contains("ender") || id.contains("nether")) {
                    bucket = 3;
                } else {
                    bucket = Math.floorMod(id.hashCode(), 6);
                }
        hueBucketCache.put(resource, bucket);
        return bucket;
    }

    private static int paletteHue(int bucket, CirrusPalette palette) {
        return switch (bucket) {
            case 0 -> palette.craftStep().accent();
            case 1 -> palette.acquireStep().accent();
            case 2 -> palette.costH();
            case 3 -> palette.costC();
            case 4 -> palette.ruleHardBan();
            default -> palette.convertStep().accent();
        };
    }

    public static float thicknessOf(DagEdgeRoute edge, DagLodLevel lod, EdgeState state) {
        return thicknessOf(edge, lod == DagLodLevel.macro ? 0.0f : 1.0f, state);
    }

    public static float thicknessOf(DagEdgeRoute edge, float detailBlend, EdgeState state) {
        float macroThickness = edge.kind() == DagEdgeRoute.EdgeKind.material ? 2.4f : 1.3f;
        boolean emphasise = state != null && (state.hovered() || state.criticalPath() || state.tracedUpstream() || state.tracedDownstream());
        float detailThickness = switch (edge.kind()) {
            case material -> emphasise ? 2.9f : 2.1f;
            case catalyst -> emphasise ? 2.2f : 1.6f;
            case machine -> emphasise ? 1.9f : 1.3f;
            case autoLine -> emphasise ? 2.9f : 2.1f;
            case loopBack -> emphasise ? 2.5f : 2.0f;
            case cycleFeed -> emphasise ? 2.4f : 1.9f;
            case cycleTransfer -> emphasise ? 2.7f : 2.1f;
            case cycleOutput -> emphasise ? 2.6f : 2.0f;
        };
        return OreUiMotion.lerp(macroThickness, detailThickness, detailBlend);
    }

    public record RenderedEdgeEntry(DagEdgeRoute route, float[] points, EdgeState state) {}

    /**
     * Precomputes all static trunk solder-pad junctions once per orthogonal route rebuild so
     * steady-state rendering performs zero grouping/hash/string allocations per frame.
     */
    public static List<SharedTrunkJunction> precomputeSharedTrunkJunctions(
        List<DagEdgeRoute> edges,
        Map<DagEdgeRoute, float[]> polyRoutes,
        DagLayoutMode layoutMode
    ) {
        if (edges == null || edges.size() < 2 || polyRoutes == null || polyRoutes.isEmpty()) {
            return List.of();
        }
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        boolean vertical = layout.isVertical();
        Map<String, List<DagEdgeRoute>> groups = new LinkedHashMap<>();
        for (DagEdgeRoute r : edges) {
            if (r == null || r.kind().isCycleInternal()) {
                continue;
            }
            float[] pts = polyRoutes.get(r);
            if (pts == null || pts.length < 8) {
                continue;
            }
            String resKey = r.resource() == null ? "" : r.resource().canonicalKey();
            String key = r.fromStepId() + "|" + r.kind().name() + "|" + resKey;
            groups.computeIfAbsent(key, ignored -> new ArrayList<>(2)).add(r);
        }
        List<SharedTrunkJunction> result = new ArrayList<>();
        for (List<DagEdgeRoute> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            Map<Integer, List<float[]>> trunkIntervals = new HashMap<>();
            int[] branchTrunkKeys = new int[group.size()];
            float[] branchX = new float[group.size()];
            float[] branchY = new float[group.size()];
            for (int idx = 0; idx < group.size(); idx++) {
                float[] pts = polyRoutes.get(group.get(idx));
                int foundKey = Integer.MIN_VALUE;
                if (pts != null) {
                    int count = pts.length / 2;
                    for (int i = 1; i < count - 1; i++) {
                        float ax = pts[(i - 1) * 2];
                        float ay = pts[(i - 1) * 2 + 1];
                        float cx = pts[i * 2];
                        float cy = pts[i * 2 + 1];
                        boolean isTrunkSeg = vertical
                                ? (Math.abs(ay - cy) < 1.0f && Math.abs(ax - cx) > 6.0f)
                                : (Math.abs(ax - cx) < 1.0f && Math.abs(ay - cy) > 6.0f);
                        if (isTrunkSeg) {
                            foundKey = Math.round(vertical ? ay : ax);
                            branchX[idx] = cx;
                            branchY[idx] = cy;
                            float lo = vertical ? Math.min(ax, cx) : Math.min(ay, cy);
                            float hi = vertical ? Math.max(ax, cx) : Math.max(ay, cy);
                            trunkIntervals.computeIfAbsent(foundKey, ignored -> new ArrayList<>(2)).add(new float[]{lo, hi});
                            break;
                        }
                    }
                }
                branchTrunkKeys[idx] = foundKey;
            }
            Set<Long> seenPads = new HashSet<>();
            for (int i = 0; i < group.size(); i++) {
                int tKey = branchTrunkKeys[i];
                if (tKey == Integer.MIN_VALUE) {
                    continue;
                }
                List<float[]> segs = trunkIntervals.get(tKey);
                if (segs == null || segs.size() < 2) {
                    continue;
                }
                float bx = branchX[i];
                float by = branchY[i];
                float coord = vertical ? bx : by;
                float minExtent = Float.POSITIVE_INFINITY;
                float maxExtent = Float.NEGATIVE_INFINITY;
                for (float[] seg : segs) {
                    if (seg[0] < minExtent) minExtent = seg[0];
                    if (seg[1] > maxExtent) maxExtent = seg[1];
                }
                if (coord <= minExtent + 4.0f || coord >= maxExtent - 4.0f) {
                    continue;
                }
                long padKey = (((long) Math.round(bx * 0.5f)) << 32) ^ (Math.round(by * 0.5f) & 0xFFFFFFFFL);
                if (seenPads.add(padKey)) {
                    result.add(new SharedTrunkJunction(bx, by, group.get(i)));
                }
            }
        }
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    /**
     * Draws viewport-culled precomputed trunk junctions with zero per-frame grouping overhead.
     */
    public static void drawPrecomputedTrunkJunctions(
        SceneCanvas canvas,
        List<SharedTrunkJunction> junctions,
        @Nullable Map<DagEdgeRoute, EdgeState> stateByRoute,
        CirrusPalette palette,
        DagLodLevel lod,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        drawPrecomputedTrunkJunctions(
            canvas,
            junctions,
            stateByRoute,
            palette,
            lod == DagLodLevel.macro ? 0.0f : 1.0f,
            visX0,
            visY0,
            visX1,
            visY1
        );
    }

    public static void drawPrecomputedTrunkJunctions(
        SceneCanvas canvas,
        List<SharedTrunkJunction> junctions,
        @Nullable Map<DagEdgeRoute, EdgeState> stateByRoute,
        CirrusPalette palette,
        float detailBlend,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        float fade = OreUiMotion.clamp01(detailBlend);
        if (canvas == null || palette == null || junctions == null || junctions.isEmpty() || fade <= 0.02f) {
            return;
        }
        boolean dark = OreUiPaint.isDark(palette);
        int sleeveBase = dark ? OreUiPaint.outerInk(palette) : palette.cardSurface();
        for (int i = 0; i < junctions.size(); i++) {
            SharedTrunkJunction j = junctions.get(i);
            if (j.x() + 6.0f < visX0 || j.x() - 6.0f > visX1 || j.y() + 6.0f < visY0 || j.y() - 6.0f > visY1) {
                continue;
            }
            EdgeState visual = stateByRoute == null ? EdgeState.idle : stateByRoute.getOrDefault(j.route(), EdgeState.idle);
            float dim = (visual.dimmed() ? 0.13f : 0.92f) * fade;
            int color = colorOf(j.route(), palette, visual);
            int padRing = StepNodeCardRenderer.withAlpha(sleeveBase, dim * 0.92f);
            int padFill = StepNodeCardRenderer.withAlpha(color, dim);
            int padCore = StepNodeCardRenderer.withAlpha(OreUiPaint.lighten(color, dark ? 0.50f : 0.32f), dim * 0.90f);
            drawOctagonPad(canvas, j.x(), j.y(), 2.9f, padRing);
            drawOctagonPad(canvas, j.x(), j.y(), 1.9f, padFill);
            drawOctagonPad(canvas, j.x(), j.y(), 0.85f, padCore);
        }
    }

    /**
     * Draws solder-pad junction dots where edges sharing a common source bus peel off a shared
     * vertical or horizontal trunk segment (supports material, autoLine, machine, and catalyst buses).
     */
    public static void drawSharedTrunkJunctions(
        SceneCanvas canvas,
        List<RenderedEdgeEntry> entries,
        CirrusPalette palette,
        DagLodLevel lod,
        DagEdgeStyle style,
        DagLayoutMode layoutMode
    ) {
        if (canvas == null
                || palette == null
                || entries == null
                || entries.size() < 2
                || style != DagEdgeStyle.orthogonal
                || lod == DagLodLevel.macro) {
            return;
        }
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        boolean vertical = layout.isVertical();
        boolean dark = OreUiPaint.isDark(palette);
        int sleeveBase = dark ? OreUiPaint.outerInk(palette) : palette.cardSurface();

        // Group by shared bus identity (source step + kind + resource) + shared vertical/horizontal trunk coord.
        Map<String, List<RenderedEdgeEntry>> groups = new LinkedHashMap<>();
        for (RenderedEdgeEntry entry : entries) {
            DagEdgeRoute r = entry.route();
            if (r.kind().isCycleInternal() || entry.points().length < 8) {
                continue;
            }
            String resKey = r.resource() == null ? "" : r.resource().canonicalKey();
            String key = r.fromStepId() + "|" + r.kind().name() + "|" + resKey;
            groups.computeIfAbsent(key, ignored -> new ArrayList<>(2)).add(entry);
        }

        for (List<RenderedEdgeEntry> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            // Find shared trunk coordinates (first perpendicular segment coordinate rounded to 1px)
            Map<Integer, List<float[]>> trunkIntervals = new HashMap<>();
            List<int[]> branchTrunkKeys = new ArrayList<>(group.size());
            List<float[]> branchPoints = new ArrayList<>(group.size());
            for (RenderedEdgeEntry entry : group) {
                float[] pts = entry.points();
                // Inspect internal vertical (for LR) or horizontal (for TB) bend coordinates where branches tap off
                int foundKey = Integer.MIN_VALUE;
                float bx = 0f;
                float by = 0f;
                int count = pts.length / 2;
                for (int i = 1; i < count - 1; i++) {
                    float ax = pts[(i - 1) * 2];
                    float ay = pts[(i - 1) * 2 + 1];
                    float cx = pts[i * 2];
                    float cy = pts[i * 2 + 1];
                    boolean isTrunkSeg = vertical
                            ? (Math.abs(ay - cy) < 1.0f && Math.abs(ax - cx) > 6.0f)
                            : (Math.abs(ax - cx) < 1.0f && Math.abs(ay - cy) > 6.0f);
                    if (isTrunkSeg) {
                        foundKey = Math.round(vertical ? ay : ax);
                        bx = cx;
                        by = cy;
                        float lo = vertical ? Math.min(ax, cx) : Math.min(ay, cy);
                        float hi = vertical ? Math.max(ax, cx) : Math.max(ay, cy);
                        trunkIntervals.computeIfAbsent(foundKey, ignored -> new ArrayList<>(2)).add(new float[]{lo, hi});
                        break;
                    }
                }
                branchTrunkKeys.add(new int[]{foundKey});
                branchPoints.add(new float[]{bx, by});
            }
            Set<Long> drawnPads = new HashSet<>();
            for (int i = 0; i < group.size(); i++) {
                int tKey = branchTrunkKeys.get(i)[0];
                if (tKey == Integer.MIN_VALUE) {
                    continue;
                }
                List<float[]> segs = trunkIntervals.get(tKey);
                if (segs == null || segs.size() < 2) {
                    continue;
                }
                float[] bp = branchPoints.get(i);
                float coord = vertical ? bp[0] : bp[1];
                float minExtent = Float.POSITIVE_INFINITY;
                float maxExtent = Float.NEGATIVE_INFINITY;
                for (float[] seg : segs) {
                    minExtent = Math.min(minExtent, seg[0]);
                    maxExtent = Math.max(maxExtent, seg[1]);
                }
                boolean interiorTap = coord > minExtent + 4.0f && coord < maxExtent - 4.0f;
                if (!interiorTap) {
                    continue;
                }
                long padKey = (((long) Math.round(bp[0] * 0.5f)) << 32) ^ (Math.round(bp[1] * 0.5f) & 0xFFFFFFFFL);
                if (!drawnPads.add(padKey)) {
                    continue;
                }
                RenderedEdgeEntry entry = group.get(i);
                EdgeState visual = entry.state() == null ? EdgeState.idle : entry.state();
                float dim = visual.dimmed() ? 0.13f : 0.92f;
                int color = colorOf(entry.route(), palette, visual);
                int padRing = StepNodeCardRenderer.withAlpha(sleeveBase, dim * 0.92f);
                int padFill = StepNodeCardRenderer.withAlpha(color, dim);
                int padCore = StepNodeCardRenderer.withAlpha(OreUiPaint.lighten(color, dark ? 0.50f : 0.32f), dim * 0.90f);
                drawOctagonPad(canvas, bp[0], bp[1], 2.9f, padRing);
                drawOctagonPad(canvas, bp[0], bp[1], 1.9f, padFill);
                drawOctagonPad(canvas, bp[0], bp[1], 0.85f, padCore);
            }
        }
    }

    /**
     * Draws collision-free edge quantity pills in a dedicated top pass AFTER all wires so vertical
     * buses never slice across pills and crowded idle pills never collide with each other or cards.
     */
    public static void drawDeferredFlowPills(
        SceneCanvas canvas,
        List<RenderedEdgeEntry> entries,
        CirrusPalette palette,
        DagLodLevel lod,
        DagLayoutMode layoutMode,
        float zoom,
        @Nullable List<DagNodeBox> visibleNodes
    ) {
        drawDeferredFlowPills(canvas, entries, palette, null, lod, layoutMode, zoom, visibleNodes);
    }

    private record PendingPill(
        int x,
        int y,
        int width,
        int height,
        int bgColor,
        int borderColor,
        int textX,
        int textY,
        int textColor,
        String label,
        @Nullable ContentStack<?, ?> carrierStack,
        int carrierFallbackColor,
        boolean hasCarrierSlot,
        boolean hasLoopGlyph,
        int loopGlyphX,
        int loopGlyphY
    ) {}

    public static void drawDeferredFlowPills(
        SceneCanvas canvas,
        List<RenderedEdgeEntry> entries,
        CirrusPalette palette,
        @Nullable PlanVisualResolver resolver,
        DagLodLevel lod,
        DagLayoutMode layoutMode,
        float zoom,
        @Nullable List<DagNodeBox> visibleNodes
    ) {
        drawDeferredFlowPills(
            canvas,
            entries,
            palette,
            resolver,
            lod == DagLodLevel.macro ? 0.0f : 1.0f,
            layoutMode,
            zoom,
            visibleNodes
        );
    }

    public static void drawDeferredFlowPills(
        SceneCanvas canvas,
        List<RenderedEdgeEntry> entries,
        CirrusPalette palette,
        @Nullable PlanVisualResolver resolver,
        float detailBlend,
        DagLayoutMode layoutMode,
        float zoom,
        @Nullable List<DagNodeBox> visibleNodes
    ) {
        float detailFade = OreUiMotion.clamp01(detailBlend);
        if (canvas == null || palette == null || entries == null || entries.isEmpty() || detailFade <= 0.02f) {
            return;
        }
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        List<DagHitTester.RectF> occupied = new ArrayList<>(Math.min(64, entries.size()));
        List<PendingPill> pills = new ArrayList<>(Math.min(64, entries.size()));
        float idleZoomRamp = zoom <= 0.64f
                ? 0.0f
                : (zoom >= 0.80f ? 1.0f : (zoom - 0.64f) / 0.16f);
        float idlePillFade = idleZoomRamp * idleZoomRamp * (3.0f - 2.0f * idleZoomRamp) * detailFade;
        boolean allowIdlePills = idlePillFade > 0.02f;
        boolean hasCarrierStacks = false;

        // Pass 1: Emphasized (hovered / traced) edges always reserve pill space first.
        for (int i = 0; i < entries.size(); i++) {
            RenderedEdgeEntry entry = entries.get(i);
            DagEdgeRoute edge = entry.route();
            EdgeState st = entry.state();
            if (edge.amountFlow() <= 0L || st == null || (!st.hovered() && !st.tracedUpstream() && !st.tracedDownstream())) {
                continue;
            }
            int color = colorOf(edge, palette, st);
            float dim = (st.dimmed() ? 0.13f : 1.0f) * detailFade;
            PendingPill pill = edge.kind() == DagEdgeRoute.EdgeKind.loopBack
                    ? collectLoopCarrierPill(canvas, entry.points(), edge, resolver, palette, color, dim, st.hovered(), occupied)
                    : collectFlowPill(canvas, entry.points(), edge.resource(), edge.amountFlow(), palette, color, dim, st.hovered(), layout, occupied, null);
            if (pill != null) {
                pills.add(pill);
                if (pill.carrierStack() != null) {
                    hasCarrierStacks = true;
                }
            }
        }
        // Pass 1b: Expanded-subgraph loopBack carrier arcs always show their carrier icon + per-round badge.
        for (int i = 0; i < entries.size(); i++) {
            RenderedEdgeEntry entry = entries.get(i);
            DagEdgeRoute edge = entry.route();
            EdgeState st = entry.state();
            if (edge.kind() != DagEdgeRoute.EdgeKind.loopBack
                    || (st != null && (st.hovered() || st.tracedUpstream() || st.tracedDownstream() || st.dimmed()))) {
                continue;
            }
            if (edge.resource() == null && edge.amountFlow() <= 0L) {
                continue;
            }
            int color = colorOf(edge, palette, st == null ? EdgeState.idle : st);
            PendingPill pill = collectLoopCarrierPill(canvas, entry.points(), edge, resolver, palette, color, 0.96f * detailFade, false, occupied);
            if (pill != null) {
                pills.add(pill);
                if (pill.carrierStack() != null) {
                    hasCarrierStacks = true;
                }
            }
        }
        // Pass 2: Idle material edges only draw pills on clean unobstructed horizontal spans.
        if (allowIdlePills) {
            for (int i = 0; i < entries.size(); i++) {
                RenderedEdgeEntry entry = entries.get(i);
                DagEdgeRoute edge = entry.route();
                EdgeState st = entry.state();
                if (edge.amountFlow() <= 0L
                        || (edge.kind() != DagEdgeRoute.EdgeKind.material && edge.kind() != DagEdgeRoute.EdgeKind.cycleTransfer)
                        || (st != null && (st.hovered() || st.tracedUpstream() || st.tracedDownstream() || st.dimmed()))) {
                    continue;
                }
                int color = colorOf(edge, palette, st == null ? EdgeState.idle : st);
                PendingPill pill = collectFlowPill(
                    canvas,
                    entry.points(),
                    edge.resource(),
                    edge.amountFlow(),
                    palette,
                    color,
                    0.90f * idlePillFade,
                    false,
                    layout,
                    occupied,
                    visibleNodes
                );
                if (pill != null) {
                    pills.add(pill);
                }
            }
        }
        if (pills.isEmpty()) {
            return;
        }
        // Batched draw pass A: all pill backgrounds & borders merge into 1 colored batch (0 flushes).
        for (int i = 0; i < pills.size(); i++) {
            PendingPill p = pills.get(i);
            canvas.fill(p.x(), p.y(), p.width(), p.height(), p.bgColor());
            canvas.strokeRect(p.x(), p.y(), p.width(), p.height(), p.borderColor(), 1);
            if (p.hasCarrierSlot() && p.carrierStack() == null) {
                canvas.fill(p.x() + 3, p.y() + 2, 9, 9, p.carrierFallbackColor());
            }
            if (p.hasLoopGlyph()) {
                ChromeButtons.cycleLoop(canvas, p.loopGlyphX(), p.loopGlyphY(), p.textColor());
            }
        }
        // Batched draw pass B & C: loop-carrier icons and pill labels flush together in one unified ContentRenderBatch.
        final boolean submitCarriers = hasCarrierStacks;
        ContentRenderBatch.render(canvas, 0.0f, batch -> {
            if (submitCarriers) {
                for (int i = 0; i < pills.size(); i++) {
                    PendingPill p = pills.get(i);
                    if (p.carrierStack() != null) {
                        batch.submitStackBase(p.carrierStack(), p.x() + 2, p.y() + 1, 10, 10);
                    }
                }
            }
            for (int i = 0; i < pills.size(); i++) {
                PendingPill p = pills.get(i);
                String label = p.label();
                if (!label.isEmpty()) {
                    batch.text(label, p.textX(), p.textY(), p.textColor(), false);
                }
            }
        });
    }

    private static PendingPill collectLoopCarrierPill(
        SceneCanvas canvas,
        float[] pts,
        DagEdgeRoute edge,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int accent,
        float dim,
        boolean hovered,
        List<DagHitTester.RectF> occupied
    ) {
        // Place carrier icon + per-round badge squarely on the bottom horizontal return run
        float anchorX;
        float anchorY;
        int count = pts.length / 2;
        float bestLen = -1.0f;
        float bestX = 0f;
        float bestY = 0f;
        for (int i = 0; i < count - 1; i++) {
            float ax = pts[i * 2], ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2], by = pts[(i + 1) * 2 + 1];
            if (Math.abs(ay - by) < 1.0f) {
                float len = Math.abs(bx - ax);
                if (len > bestLen) {
                    bestLen = len;
                    bestX = (ax + bx) * 0.5f;
                    bestY = ay;
                }
            }
        }
        if (bestLen >= 0f) {
            anchorX = bestX;
            anchorY = bestY;
        } else {
            float[] sampled = samplePolyline(pts, 0.5);
            anchorX = sampled[0];
            anchorY = sampled[1];
        }
        String label = edge.amountFlow() > 0L
                ? WorkbenchFormatters.formatResourceFlow(edge.resource(), edge.amountFlow())
                : "";
        StackKey carrier = edge.resource();
        boolean hasIcon = carrier != null;
        int iconW = hasIcon ? 12 : 0;
        int loopGlyphW = 10;
        int labelW = label.isEmpty() ? 0 : canvas.font().width(label) + 2;
        int width = iconW + loopGlyphW + labelW + 6;
        int height = 13;
        int pillX = Math.round(anchorX) - width / 2;
        int pillY = Math.round(anchorY) - height / 2;
        occupied.add(new DagHitTester.RectF(pillX, pillY, width, height));
        int bg = StepNodeCardRenderer.withAlpha(palette.popoverSurface(), hovered ? 0.98f : dim * 0.94f);
        int border = StepNodeCardRenderer.withAlpha(accent, hovered ? 1.0f : dim * 0.85f);
        ContentStack<?, ?> stack = null;
        int glyphX = pillX + 3;
        if (carrier != null) {
            ContentStack<?, ?> resolved = StepNodeCardRenderer.contentStackOf(carrier, resolver);
            if (resolved != null && !resolved.isEmpty()) {
                stack = resolved;
            }
            glyphX = pillX + 14;
        }
        int textX = glyphX + loopGlyphW;
        return new PendingPill(
            pillX,
            pillY,
            width,
            height,
            bg,
            border,
            textX,
            pillY + 3,
            StepNodeCardRenderer.withAlpha(hovered ? palette.textPrimary() : accent, dim),
            label,
            stack,
            accent,
            hasIcon,
            true,
            glyphX,
            pillY + 2
        );
    }

    private static @Nullable PendingPill collectFlowPill(
        SceneCanvas canvas,
        float[] pts,
        @Nullable StackKey resource,
        long amount,
        CirrusPalette palette,
        int accent,
        float dim,
        boolean hovered,
        DagLayoutMode layoutMode,
        @Nullable List<DagHitTester.RectF> occupiedPills,
        @Nullable List<DagNodeBox> visibleNodes
    ) {
        String label = WorkbenchFormatters.formatResourceFlow(resource, amount);
        int width = canvas.font().width(label) + 6;
        int height = 11;
        float[] anchor = pickFlowPillAnchor(pts, width, layoutMode, hovered);
        if (anchor == null) {
            return null;
        }
        int pillX = Math.round(anchor[0]) - width / 2;
        int pillY = Math.round(anchor[1]) - height / 2;
        if (!hovered) {
            if (occupiedPills != null) {
                float pLoX = pillX - 2.0f;
                float pHiX = pillX + width + 2.0f;
                float pLoY = pillY - 2.0f;
                float pHiY = pillY + height + 2.0f;
                for (int i = 0; i < occupiedPills.size(); i++) {
                    DagHitTester.RectF other = occupiedPills.get(i);
                    if (pLoX < other.maxX() && pHiX > other.x() && pLoY < other.maxY() && pHiY > other.y()) {
                        return null;
                    }
                }
            }
            if (visibleNodes != null) {
                float pLoX = pillX - 1.5f;
                float pHiX = pillX + width + 1.5f;
                float pLoY = pillY - 1.5f;
                float pHiY = pillY + height + 1.5f;
                for (int i = 0; i < visibleNodes.size(); i++) {
                    DagNodeBox node = visibleNodes.get(i);
                    if (pLoX < node.maxX() && pHiX > node.x() && pLoY < node.maxY() && pHiY > node.y()) {
                        return null;
                    }
                }
            }
        }
        if (occupiedPills != null) {
            occupiedPills.add(new DagHitTester.RectF(pillX, pillY, width, height));
        }
        int bg = StepNodeCardRenderer.withAlpha(palette.popoverSurface(), hovered ? 0.98f : dim * 0.92f);
        int border = StepNodeCardRenderer.withAlpha(hovered ? accent : OreUiPaint.withAlpha(accent, 0.72f), dim);
        return new PendingPill(
            pillX,
            pillY,
            width,
            height,
            bg,
            border,
            pillX + 3,
            pillY + 2,
            StepNodeCardRenderer.withAlpha(hovered ? palette.textPrimary() : accent, dim),
            label,
            null,
            0,
            false,
            false,
            0,
            0
        );
    }

    public record TrunkBranchEntry(DagEdgeRoute route, EdgeState state, float channelRatio) {}

    /**
     * Draws solder-pad junction dots at the exact 45-degree chamfer branch origins where reusable
     * {@code machine} or {@code catalyst} edges tap off a shared source trunk midway.
     */
    public static void drawReusableTrunkJunctions(
        SceneCanvas canvas,
        List<TrunkBranchEntry> entries,
        CirrusPalette palette,
        DagLodLevel lod,
        DagEdgeStyle style,
        DagLayoutMode layoutMode
    ) {
        if (canvas == null
                || palette == null
                || entries == null
                || entries.size() < 2
                || style != DagEdgeStyle.orthogonal
                || lod == DagLodLevel.macro) {
            return;
        }
        DagLayoutMode layout = layoutMode == null ? DagLayoutMode.horizontalLr : layoutMode;
        boolean vertical = layout.isVertical();
        boolean dark = OreUiPaint.isDark(palette);
        int sleeveBase = dark ? OreUiPaint.outerInk(palette) : palette.cardSurface();

        Map<String, List<TrunkBranchEntry>> groups = new LinkedHashMap<>();
        for (TrunkBranchEntry entry : entries) {
            DagEdgeRoute r = entry.route();
            if (r.kind() != DagEdgeRoute.EdgeKind.machine && r.kind() != DagEdgeRoute.EdgeKind.catalyst) {
                continue;
            }
            String key = r.fromStepId() + "|" + r.kind().name() + "|" + Math.round(r.x0() * 2.0f) + "|" + Math.round(r.y0() * 2.0f);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
        }

        for (List<TrunkBranchEntry> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            float maxForwardDist = 0.0f;
            float maxBackwardDist = 0.0f;
            List<float[]> branchCoords = new ArrayList<>(group.size());
            List<Float> signedDists = new ArrayList<>(group.size());
            for (TrunkBranchEntry entry : group) {
                float[] pts = pathPoints(entry.route(), style, layout, entry.channelRatio(), 0.0f, 0.0f);
                if (pts.length < 4) {
                    branchCoords.add(null);
                    signedDists.add(0.0f);
                    continue;
                }
                float bx = pts[2];
                float by = pts[3];
                float signed = vertical ? (by - pts[1]) : (bx - pts[0]);
                if (signed > maxForwardDist) {
                    maxForwardDist = signed;
                }
                if (signed < maxBackwardDist) {
                    maxBackwardDist = signed;
                }
                branchCoords.add(new float[]{bx, by, pts.length > 4 ? 1.0f : 0.0f});
                signedDists.add(signed);
            }

            for (int i = 0; i < group.size(); i++) {
                float[] bc = branchCoords.get(i);
                if (bc == null || bc[2] < 0.5f) {
                    continue;
                }
                float signed = signedDists.get(i);
                boolean isMidwayTap = (signed > 2.0f && signed < maxForwardDist - 2.0f)
                        || (signed < -2.0f && signed > maxBackwardDist + 2.0f);
                if (!isMidwayTap) {
                    // Also draw a junction pad if 2+ branches split at the exact same chamfer origin
                    int sameOrigin = 0;
                    for (int j = 0; j < group.size(); j++) {
                        float[] other = branchCoords.get(j);
                        if (other != null && Math.hypot(other[0] - bc[0], other[1] - bc[1]) < 2.0) {
                            sameOrigin++;
                        }
                    }
                    if (sameOrigin < 2) {
                        continue;
                    }
                }
                TrunkBranchEntry entry = group.get(i);
                EdgeState visual = entry.state() == null ? EdgeState.idle : entry.state();
                float dim = visual.dimmed() ? 0.14f : 1.0f;
                int color = colorOf(entry.route(), palette, visual);
                int padRing = StepNodeCardRenderer.withAlpha(sleeveBase, dim * 0.94f);
                int padFill = StepNodeCardRenderer.withAlpha(color, dim);
                int padCore = StepNodeCardRenderer.withAlpha(OreUiPaint.lighten(color, dark ? 0.55f : 0.35f), dim * 0.92f);
                drawOctagonPad(canvas, bc[0], bc[1], 3.2f, padRing);
                drawOctagonPad(canvas, bc[0], bc[1], 2.1f, padFill);
                drawOctagonPad(canvas, bc[0], bc[1], 0.95f, padCore);
            }
        }
    }

    private static void drawOctagonPad(SceneCanvas canvas, float cx, float cy, float r, int color) {
        float k = r * 0.7071f;
        canvas.coloredQuad(cx - k, cy - k, cx + k, cy - k, cx + k, cy + k, cx - k, cy + k, color, color, color, color);
        canvas.coloredQuad(cx, cy - r, cx + r, cy, cx, cy + r, cx - r, cy, color, color, color, color);
    }

    private static float[] pathPoints(
        DagEdgeRoute edge,
        DagEdgeStyle routing,
        DagLayoutMode layout,
        float channelRatio,
        float offsetX,
        float offsetY
    ) {
        if (routing == DagEdgeStyle.curved) {
            int segments = 18;
            float[] pts = new float[(segments + 1) * 2];
            float x0 = edge.x0() + offsetX;
            float y0 = edge.y0() + offsetY;
            float cx0 = edge.cx0() + offsetX;
            float cy0 = edge.cy0() + offsetY;
            float cx1 = edge.cx1() + offsetX;
            float cy1 = edge.cy1() + offsetY;
            float x1 = edge.x1() + offsetX;
            float y1 = edge.y1() + offsetY;
            for (int i = 0; i <= segments; i++) {
                double t = i / (double) segments;
                pts[i * 2] = (float) DagHitTester.bezier(x0, cx0, cx1, x1, t);
                pts[i * 2 + 1] = (float) DagHitTester.bezier(y0, cy0, cy1, y1, t);
            }
            return pts;
        }
        if (routing == DagEdgeStyle.straight) {
            return DagHitTester.straightPoints(edge, layout, offsetX, offsetY);
        }
        return DagHitTester.orthogonalPoints(edge, channelRatio, layout, offsetX, offsetY);
    }

    /**
     * Zero-allocation viewport-culled mitered ribbon drawn directly from a {@link PrecomputedPolyline}.
     */
    private static void drawPrecomputedRibbon(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        float thickness,
        int color,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        int count = poly.miterX.length;
        if (count < 2 || thickness <= 0.05f) {
            return;
        }
        float half = thickness * 0.5f;
        float pad = half + 3.0f;
        float cx0 = visX0 - pad;
        float cy0 = visY0 - pad;
        float cx1 = visX1 + pad;
        float cy1 = visY1 + pad;
        float[] pts = poly.bodyPts;
        float[] mx = poly.miterX;
        float[] my = poly.miterY;
        for (int i = 0; i < count - 1; i++) {
            float ax = pts[i * 2];
            float ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2];
            float by = pts[(i + 1) * 2 + 1];
            if (Math.max(ax, bx) < cx0 || Math.min(ax, bx) > cx1 || Math.max(ay, by) < cy0 || Math.min(ay, by) > cy1) {
                continue;
            }
            float ox0 = mx[i] * half;
            float oy0 = my[i] * half;
            float ox1 = mx[i + 1] * half;
            float oy1 = my[i + 1] * half;
            canvas.coloredQuad(
                ax + ox0,
                ay + oy0,
                bx + ox1,
                by + oy1,
                bx - ox1,
                by - oy1,
                ax - ox0,
                ay - oy0,
                color,
                color,
                color,
                color
            );
        }
    }

    private static void drawPrecomputedGlintLine(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        float thickness,
        int color,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        int count = poly.offsetX.length;
        if (count < 2 || thickness <= 0.05f) {
            return;
        }
        float half = thickness * 0.5f;
        float pad = half + 3.0f;
        float cx0 = visX0 - pad;
        float cy0 = visY0 - pad;
        float cx1 = visX1 + pad;
        float cy1 = visY1 + pad;
        float[] ox = poly.offsetX;
        float[] oy = poly.offsetY;
        float[] mx = poly.miterX;
        float[] my = poly.miterY;
        for (int i = 0; i < count - 1; i++) {
            float ax = ox[i];
            float ay = oy[i];
            float bx = ox[i + 1];
            float by = oy[i + 1];
            if (Math.max(ax, bx) < cx0 || Math.min(ax, bx) > cx1 || Math.max(ay, by) < cy0 || Math.min(ay, by) > cy1) {
                continue;
            }
            float dx0 = mx[i] * half;
            float dy0 = my[i] * half;
            float dx1 = mx[i + 1] * half;
            float dy1 = my[i + 1] * half;
            canvas.coloredQuad(
                ax + dx0,
                ay + dy0,
                bx + dx1,
                by + dy1,
                bx - dx1,
                by - dy1,
                ax - dx0,
                ay - dy0,
                color,
                color,
                color,
                color
            );
        }
    }

    private static float[] trimEnd(float[] pts, float trimDistance) {
        int count = pts.length / 2;
        if (count < 2 || trimDistance <= 0.1f) {
            return pts;
        }
        double total = polylineLength(pts);
        if (total <= trimDistance + 2.0) {
            return pts;
        }
        double remaining = trimDistance;
        int endIndex = count - 1;
        while (endIndex > 0) {
            float ax = pts[(endIndex - 1) * 2];
            float ay = pts[(endIndex - 1) * 2 + 1];
            float bx = pts[endIndex * 2];
            float by = pts[endIndex * 2 + 1];
            double seg = Math.hypot(bx - ax, by - ay);
            if (seg >= remaining && seg > 1e-4) {
                double ratio = (seg - remaining) / seg;
                float[] trimmed = new float[(endIndex + 1) * 2];
                System.arraycopy(pts, 0, trimmed, 0, endIndex * 2);
                trimmed[endIndex * 2] = (float) (ax + (bx - ax) * ratio);
                trimmed[endIndex * 2 + 1] = (float) (ay + (by - ay) * ratio);
                return trimmed;
            }
            remaining -= seg;
            endIndex--;
        }
        return pts;
    }

    /**
     * Single-pass, zero-allocation, Liang-Barsky viewport-clipped dashed ribbon.
     * Completely skips off-screen portions of long cross-graph machine/catalyst wires in O(1).
     */
    private static void drawDashedRibbonClipped(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        float thickness,
        int color,
        float dash,
        float gap,
        double phaseOffset,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        int count = poly.cumLen.length;
        if (count < 2 || poly.totalLen <= 1e-3f || thickness <= 0.05f) {
            return;
        }
        double period = Math.max(2.0, dash + gap);
        double offset = phaseOffset % period;
        if (offset < 0.0) {
            offset += period;
        }
        float half = thickness * 0.5f;
        float pad = half + 3.0f;
        float cx0 = visX0 - pad;
        float cy0 = visY0 - pad;
        float cx1 = visX1 + pad;
        float cy1 = visY1 + pad;
        float[] pts = poly.bodyPts;
        float[] cum = poly.cumLen;
        for (int i = 0; i < count - 1; i++) {
            float segStart = cum[i];
            float segEnd = cum[i + 1];
            float segLen = segEnd - segStart;
            if (segLen < 1e-4f) {
                continue;
            }
            float ax = pts[i * 2];
            float ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2];
            float by = pts[(i + 1) * 2 + 1];
            float dx = bx - ax;
            float dy = by - ay;
            float t0 = 0.0f;
            float t1 = 1.0f;
            if (Float.isFinite(cx0)) {
                if (Math.abs(dx) < 1e-6f) {
                    if (ax < cx0 || ax > cx1) continue;
                } else {
                    float inv = 1.0f / dx;
                    float tx0 = (cx0 - ax) * inv;
                    float tx1 = (cx1 - ax) * inv;
                    if (tx0 > tx1) {
                        float tmp = tx0;
                        tx0 = tx1;
                        tx1 = tmp;
                    }
                    if (tx0 > t0) t0 = tx0;
                    if (tx1 < t1) t1 = tx1;
                    if (t0 > t1) continue;
                }
                if (Math.abs(dy) < 1e-6f) {
                    if (ay < cy0 || ay > cy1) continue;
                } else {
                    float inv = 1.0f / dy;
                    float ty0 = (cy0 - ay) * inv;
                    float ty1 = (cy1 - ay) * inv;
                    if (ty0 > ty1) {
                        float tmp = ty0;
                        ty0 = ty1;
                        ty1 = tmp;
                    }
                    if (ty0 > t0) t0 = ty0;
                    if (ty1 < t1) t1 = ty1;
                    if (t0 > t1) continue;
                }
            }
            double visD0 = segStart + t0 * segLen;
            double visD1 = segStart + t1 * segLen;
            float invLen = 1.0f / segLen;
            float nx = -dy * invLen * half;
            float ny = dx * invLen * half;
            double firstK = Math.floor((visD0 - offset) / period);
            for (double d = offset + firstK * period; d < visD1; d += period) {
                double s0 = Math.max(visD0, d);
                double s1 = Math.min(visD1, d + dash);
                if (s1 - s0 <= 0.35) {
                    continue;
                }
                float f0 = (float) ((s0 - segStart) * invLen);
                float f1 = (float) ((s1 - segStart) * invLen);
                float px0 = ax + dx * f0;
                float py0 = ay + dy * f0;
                float px1 = ax + dx * f1;
                float py1 = ay + dy * f1;
                canvas.coloredQuad(
                    px0 + nx,
                    py0 + ny,
                    px1 + nx,
                    py1 + ny,
                    px1 - nx,
                    py1 - ny,
                    px0 - nx,
                    py0 - ny,
                    color,
                    color,
                    color,
                    color
                );
            }
        }
    }

    /**
     * Single-pass, zero-allocation, Liang-Barsky viewport-clipped dash-dot ribbon for catalyst conduits.
     */
    private static void drawDashDotRibbonClipped(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        float thickness,
        int dashColor,
        int dotColor,
        float dash,
        float gap,
        float dot,
        double phaseOffset,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        int count = poly.cumLen.length;
        if (count < 2 || poly.totalLen <= 1e-3f || thickness <= 0.05f) {
            return;
        }
        double period = Math.max(4.0, dash + gap + dot + gap);
        double offset = phaseOffset % period;
        if (offset < 0.0) {
            offset += period;
        }
        float dashHalf = thickness * 0.5f;
        float dotHalf = (thickness + 0.7f) * 0.5f;
        float pad = dotHalf + 3.0f;
        float cx0 = visX0 - pad;
        float cy0 = visY0 - pad;
        float cx1 = visX1 + pad;
        float cy1 = visY1 + pad;
        float[] pts = poly.bodyPts;
        float[] cum = poly.cumLen;
        for (int i = 0; i < count - 1; i++) {
            float segStart = cum[i];
            float segEnd = cum[i + 1];
            float segLen = segEnd - segStart;
            if (segLen < 1e-4f) {
                continue;
            }
            float ax = pts[i * 2];
            float ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2];
            float by = pts[(i + 1) * 2 + 1];
            float dx = bx - ax;
            float dy = by - ay;
            float t0 = 0.0f;
            float t1 = 1.0f;
            if (Float.isFinite(cx0)) {
                if (Math.abs(dx) < 1e-6f) {
                    if (ax < cx0 || ax > cx1) continue;
                } else {
                    float inv = 1.0f / dx;
                    float tx0 = (cx0 - ax) * inv;
                    float tx1 = (cx1 - ax) * inv;
                    if (tx0 > tx1) {
                        float tmp = tx0;
                        tx0 = tx1;
                        tx1 = tmp;
                    }
                    if (tx0 > t0) t0 = tx0;
                    if (tx1 < t1) t1 = tx1;
                    if (t0 > t1) continue;
                }
                if (Math.abs(dy) < 1e-6f) {
                    if (ay < cy0 || ay > cy1) continue;
                } else {
                    float inv = 1.0f / dy;
                    float ty0 = (cy0 - ay) * inv;
                    float ty1 = (cy1 - ay) * inv;
                    if (ty0 > ty1) {
                        float tmp = ty0;
                        ty0 = ty1;
                        ty1 = tmp;
                    }
                    if (ty0 > t0) t0 = ty0;
                    if (ty1 < t1) t1 = ty1;
                    if (t0 > t1) continue;
                }
            }
            double visD0 = segStart + t0 * segLen;
            double visD1 = segStart + t1 * segLen;
            float invLen = 1.0f / segLen;
            float unx = -dy * invLen;
            float uny = dx * invLen;
            float dnx = unx * dashHalf;
            float dny = uny * dashHalf;
            float pnx = unx * dotHalf;
            float pny = uny * dotHalf;
            double firstK = Math.floor((visD0 - offset) / period);
            for (double d = offset + firstK * period; d < visD1; d += period) {
                double dashS0 = Math.max(visD0, d);
                double dashS1 = Math.min(visD1, d + dash);
                if (dashS1 - dashS0 > 0.35) {
                    float f0 = (float) ((dashS0 - segStart) * invLen);
                    float f1 = (float) ((dashS1 - segStart) * invLen);
                    float px0 = ax + dx * f0;
                    float py0 = ay + dy * f0;
                    float px1 = ax + dx * f1;
                    float py1 = ay + dy * f1;
                    canvas.coloredQuad(
                        px0 + dnx,
                        py0 + dny,
                        px1 + dnx,
                        py1 + dny,
                        px1 - dnx,
                        py1 - dny,
                        px0 - dnx,
                        py0 - dny,
                        dashColor,
                        dashColor,
                        dashColor,
                        dashColor
                    );
                }
                double dotS0 = Math.max(visD0, d + dash + gap);
                double dotS1 = Math.min(visD1, d + dash + gap + dot);
                if (dotS1 - dotS0 > 0.25) {
                    float f0 = (float) ((dotS0 - segStart) * invLen);
                    float f1 = (float) ((dotS1 - segStart) * invLen);
                    float px0 = ax + dx * f0;
                    float py0 = ay + dy * f0;
                    float px1 = ax + dx * f1;
                    float py1 = ay + dy * f1;
                    canvas.coloredQuad(
                        px0 + pnx,
                        py0 + pny,
                        px1 + pnx,
                        py1 + pny,
                        px1 - pnx,
                        py1 - pny,
                        px0 - pnx,
                        py0 - pny,
                        dotColor,
                        dotColor,
                        dotColor,
                        dotColor
                    );
                }
            }
        }
    }

    /**
     * Zero-allocation viewport-culled optical glint shuttle walking precomputed {@code cumLen}.
     */
    private static void drawLuminousGlintClipped(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        int baseColor,
        float coreThickness,
        float dim,
        long timeMs,
        int seed,
        boolean activeFlow,
        DagEdgeRoute.EdgeKind kind,
        boolean dark,
        float visX0,
        float visY0,
        float visX1,
        float visY1
    ) {
        float length = poly.totalLen;
        int count = poly.cumLen.length;
        if (length < 28.0f || count < 2) {
            return;
        }
        long periodMs = switch (kind) {
            case autoLine -> activeFlow ? 1350L : 1850L;
            case cycleFeed -> activeFlow ? 1200L : 1550L;
            case cycleTransfer -> activeFlow ? 1300L : 1750L;
            case cycleOutput -> activeFlow ? 1450L : 2000L;
            case catalyst -> activeFlow ? 2000L : 3100L;
            default -> activeFlow ? 1600L : 2400L;
        };
        int shuttles = activeFlow && length > 160.0f ? 2 : 1;
        float shuttleLenPx = activeFlow ? 28.0f : 22.0f;
        float fracLen = Math.min(0.24f, shuttleLenPx / length);
        int glintBody = OreUiPaint.lighten(baseColor, dark ? 0.62f : 0.42f);
        int glintHead = dark ? 0xFFFFFFFF : OreUiPaint.lighten(baseColor, 0.78f);
        float basePhase = (Math.abs(seed) % 23) / 23.0f;
        float bodyWidth = Math.max(1.3f, coreThickness * 0.82f);
        float pad = bodyWidth + 4.0f;
        float cx0 = visX0 - pad;
        float cy0 = visY0 - pad;
        float cx1 = visX1 + pad;
        float cy1 = visY1 + pad;
        float[] pts = poly.bodyPts;
        float[] cum = poly.cumLen;

        for (int s = 0; s < shuttles; s++) {
            float phase = (basePhase + (s / (float) shuttles)) % 1.0f;
            float tHead = OreUiMotion.cycle01(timeMs, periodMs, phase, false);
            float tTail = Math.max(0.0f, tHead - fracLen);
            if (tHead - tTail < 0.008f) {
                continue;
            }
            float dTail = tTail * length;
            float dHead = tHead * length;
            // Locate first segment containing dTail via fast linear scan (polylines have <= 12 verts)
            int segIdx = 0;
            while (segIdx + 1 < count - 1 && cum[segIdx + 1] < dTail) {
                segIdx++;
            }
            // Quick visibility check across segments touched by [dTail, dHead]
            boolean anyVisible = false;
            for (int k = segIdx; k < count - 1 && cum[k] <= dHead; k++) {
                float ax = pts[k * 2];
                float ay = pts[k * 2 + 1];
                float bx = pts[(k + 1) * 2];
                float by = pts[(k + 1) * 2 + 1];
                if (Math.max(ax, bx) >= cx0 && Math.min(ax, bx) <= cx1 && Math.max(ay, by) >= cy0 && Math.min(ay, by) <= cy1) {
                    anyVisible = true;
                    break;
                }
            }
            if (!anyVisible) {
                continue;
            }
            float edgeFade = Math.min(1.0f, Math.min(tHead * 7.0f, (1.0f - tHead) * 7.0f));
            float strength = dim * edgeFade * (activeFlow ? 0.88f : 0.66f);
            float span = dHead - dTail;
            int segments = 5;
            for (int step = 0; step < segments; step++) {
                float subD0 = dTail + span * (step / (float) segments);
                float subD1 = dTail + span * ((step + 1) / (float) segments);
                float ramp = (step + 1) / (float) segments;
                float half = bodyWidth * (0.55f + 0.45f * ramp) * 0.5f;
                int segColor = step == segments - 1
                        ? StepNodeCardRenderer.withAlpha(glintHead, strength * 0.92f)
                        : StepNodeCardRenderer.withAlpha(glintBody, strength * (0.18f + 0.62f * ramp * ramp));
                drawPrecomputedDistanceSlice(canvas, pts, cum, segIdx, subD0, subD1, half, segColor, cx0, cy0, cx1, cy1);
            }
        }
    }

    private static void drawPrecomputedDistanceSlice(
        SceneCanvas canvas,
        float[] pts,
        float[] cum,
        int startIdx,
        float d0,
        float d1,
        float half,
        int color,
        float cx0,
        float cy0,
        float cx1,
        float cy1
    ) {
        int count = cum.length;
        for (int i = startIdx; i < count - 1; i++) {
            float segStart = cum[i];
            if (segStart >= d1) {
                break;
            }
            float segEnd = cum[i + 1];
            if (segEnd <= d0) {
                continue;
            }
            float segLen = segEnd - segStart;
            if (segLen < 1e-4f) {
                continue;
            }
            float s0 = Math.max(segStart, d0);
            float s1 = Math.min(segEnd, d1);
            if (s1 - s0 <= 0.1f) {
                continue;
            }
            float ax = pts[i * 2];
            float ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2];
            float by = pts[(i + 1) * 2 + 1];
            float dx = bx - ax;
            float dy = by - ay;
            float invLen = 1.0f / segLen;
            float f0 = (s0 - segStart) * invLen;
            float f1 = (s1 - segStart) * invLen;
            float px0 = ax + dx * f0;
            float py0 = ay + dy * f0;
            float px1 = ax + dx * f1;
            float py1 = ay + dy * f1;
            if (Math.max(px0, px1) < cx0 || Math.min(px0, px1) > cx1 || Math.max(py0, py1) < cy0 || Math.min(py0, py1) > cy1) {
                continue;
            }
            float nx = -dy * invLen * half;
            float ny = dx * invLen * half;
            canvas.coloredQuad(
                px0 + nx,
                py0 + ny,
                px1 + nx,
                py1 + ny,
                px1 - nx,
                py1 - ny,
                px0 - nx,
                py0 - ny,
                color,
                color,
                color,
                color
            );
        }
    }

    private static void drawPrecomputedTargetTerminal(
        SceneCanvas canvas,
        PrecomputedPolyline poly,
        DagEdgeRoute.EdgeKind kind,
        int casing,
        int color,
        boolean hovered
    ) {
        float ux = poly.dirUx;
        float uy = poly.dirUy;
        float dockX = poly.tipX - ux * 1.2f;
        float dockY = poly.tipY - uy * 1.2f;
        if (kind == DagEdgeRoute.EdgeKind.machine) {
            float cx = dockX - ux * 2.0f;
            float cy = dockY - uy * 2.0f;
            drawDiamond(canvas, cx, cy, hovered ? 5.2f : 4.6f, casing);
            drawDiamond(canvas, cx, cy, hovered ? 3.8f : 3.3f, color);
            return;
        }
        if (kind == DagEdgeRoute.EdgeKind.catalyst) {
            float cx = dockX - ux * 2.0f;
            float cy = dockY - uy * 2.0f;
            float outer = hovered ? 4.4f : 3.8f;
            float mid = hovered ? 3.2f : 2.7f;
            canvas.coloredQuad(
                cx - outer,
                cy - outer,
                cx + outer,
                cy - outer,
                cx + outer,
                cy + outer,
                cx - outer,
                cy + outer,
                casing,
                casing,
                casing,
                casing
            );
            canvas.coloredQuad(
                cx - mid,
                cy - mid,
                cx + mid,
                cy - mid,
                cx + mid,
                cy + mid,
                cx - mid,
                cy + mid,
                color,
                color,
                color,
                color
            );
            return;
        }
        float len = hovered ? 10.6f : 9.2f;
        float halfBase = hovered ? 4.8f : 4.2f;
        float nx = -uy;
        float ny = ux;
        float tipOutX = dockX + ux * 0.8f;
        float tipOutY = dockY + uy * 0.8f;
        float baseOutX = tipOutX - ux * (len + 1.6f);
        float baseOutY = tipOutY - uy * (len + 1.6f);
        float hbOut = halfBase + 1.0f;
        canvas.coloredQuad(
            tipOutX,
            tipOutY,
            baseOutX + nx * hbOut,
            baseOutY + ny * hbOut,
            baseOutX - nx * hbOut,
            baseOutY - ny * hbOut,
            tipOutX,
            tipOutY,
            casing,
            casing,
            casing,
            casing
        );
        float baseX = dockX - ux * len;
        float baseY = dockY - uy * len;
        canvas.coloredQuad(
            dockX,
            dockY,
            baseX + nx * halfBase,
            baseY + ny * halfBase,
            baseX - nx * halfBase,
            baseY - ny * halfBase,
            dockX,
            dockY,
            color,
            color,
            color,
            color
        );
    }

    private static void drawSourceJack(
        SceneCanvas canvas,
        float x,
        float y,
        DagEdgeRoute.EdgeKind kind,
        CirrusPalette palette,
        int accent,
        float dim
    ) {
        int px = Math.round(x);
        int py = Math.round(y);
        int ink = StepNodeCardRenderer.withAlpha(OreUiPaint.outerInk(palette), dim);
        if (kind == DagEdgeRoute.EdgeKind.machine || kind == DagEdgeRoute.EdgeKind.catalyst) {
            // Rotated diamond jack for equipment / catalyst edges.
            drawDiamond(canvas, px, py, 3.6f, ink);
            drawDiamond(canvas, px, py, 2.3f, accent);
            return;
        }
        canvas.fill(px - 3, py - 3, 6, 6, ink);
        canvas.fill(px - 2, py - 2, 4, 4, accent);
        canvas.fill(px - 1, py - 1, 2, 2, StepNodeCardRenderer.withAlpha(OreUiPaint.lighten(accent, 0.50f), dim));
    }

    /**
     * Draws a clean, straight-backed solid isosceles triangle arrowhead.
     */
    public static void drawTriangleArrow(
        SceneCanvas canvas,
        float fromX,
        float fromY,
        float tipX,
        float tipY,
        float arrowLen,
        float halfBase,
        int color
    ) {
        float dx = tipX - fromX;
        float dy = tipY - fromY;
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.25f) {
            return;
        }
        float ux = dx / length;
        float uy = dy / length;
        float nx = -uy;
        float ny = ux;
        float baseX = tipX - ux * arrowLen;
        float baseY = tipY - uy * arrowLen;
        float leftX = baseX + nx * halfBase;
        float leftY = baseY + ny * halfBase;
        float rightX = baseX - nx * halfBase;
        float rightY = baseY - ny * halfBase;
        canvas.coloredQuad(tipX, tipY, leftX, leftY, rightX, rightY, tipX, tipY, color, color, color, color);
    }

    public static void drawStealthChevron(
        SceneCanvas canvas,
        float fromX,
        float fromY,
        float tipX,
        float tipY,
        float arrowLen,
        float halfBase,
        float notchRatio,
        int color
    ) {
        drawTriangleArrow(canvas, fromX, fromY, tipX, tipY, arrowLen, halfBase, color);
    }

    private static void drawDiamond(SceneCanvas canvas, float cx, float cy, float radius, int color) {
        canvas.coloredQuad(
            cx,
            cy - radius,
            cx + radius,
            cy,
            cx,
            cy + radius,
            cx - radius,
            cy,
            color,
            color,
            color,
            color
        );
    }

    private static void drawFlowPill(
        SceneCanvas canvas,
        float[] pts,
        @Nullable StackKey resource,
        long amount,
        CirrusPalette palette,
        int accent,
        float dim,
        boolean hovered,
        DagLayoutMode layoutMode,
        @Nullable List<DagHitTester.RectF> occupiedPills,
        @Nullable List<DagNodeBox> visibleNodes
    ) {
        PendingPill pill = collectFlowPill(
            canvas,
            pts,
            resource,
            amount,
            palette,
            accent,
            dim,
            hovered,
            layoutMode,
            occupiedPills,
            visibleNodes
        );
        if (pill == null) {
            return;
        }
        canvas.fill(pill.x(), pill.y(), pill.width(), pill.height(), pill.bgColor());
        canvas.strokeRect(pill.x(), pill.y(), pill.width(), pill.height(), pill.borderColor(), 1);
        canvas.drawString(pill.label(), pill.textX(), pill.textY(), pill.textColor(), false);
    }

    /**
     * Prefers placing flow pills on a clean horizontal segment (never inside vertical wire bundles),
     * favoring unobstructed horizontal alleys / landing stubs wide enough to frame the pill.
     */
    private static float @Nullable [] pickFlowPillAnchor(
        float[] pts,
        int pillWidth,
        DagLayoutMode layoutMode,
        boolean forceVisible
    ) {
        int count = pts.length / 2;
        if (count < 2) {
            return null;
        }
        boolean vertical = layoutMode != null && layoutMode.isVertical();
        float minLen = forceVisible ? (pillWidth + 4.0f) : (pillWidth + 18.0f);
        float bestScore = -1.0f;
        float[] bestAnchor = null;
        for (int i = 0; i < count - 1; i++) {
            float ax = pts[i * 2];
            float ay = pts[i * 2 + 1];
            float bx = pts[(i + 1) * 2];
            float by = pts[(i + 1) * 2 + 1];
            float dx = bx - ax;
            float dy = by - ay;
            float len = (float) Math.hypot(dx, dy);
            if (len < minLen) {
                continue;
            }
            boolean isPrimaryRun = vertical ? Math.abs(dx) < 1.0f : Math.abs(dy) < 1.0f;
            if (!isPrimaryRun && !forceVisible) {
                continue;
            }
            // Prefer interior horizontal bus alleys and target landing stubs over congested corridor drops.
            float score = len + (isPrimaryRun ? 1000.0f : 0.0f) + (i == count - 2 ? 120.0f : 0.0f);
            if (score > bestScore) {
                bestScore = score;
                float t = (i == count - 2 && len > pillWidth + 28.0f)
                        ? Math.max(0.25f, 1.0f - (pillWidth * 0.5f + 16.0f) / len)
                        : 0.5f;
                bestAnchor = new float[]{ax + dx * t, ay + dy * t};
            }
        }
        if (bestAnchor != null) {
            return bestAnchor;
        }
        return forceVisible ? samplePolyline(pts, 0.5) : null;
    }

    private static Component edgeKindLabel(DagEdgeRoute.EdgeKind kind) {
        return switch (kind) {
            case material -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_material");
            case catalyst -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_catalyst");
            case machine -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_machine");
            case autoLine -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_auto_line");
            case loopBack -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_return_loop");
            case cycleFeed -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_cycle_feed");
            case cycleTransfer -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_cycle_flow");
            case cycleOutput -> Component.translatable("cirrus.ui.workbench.flow.edge.kind_cycle_out");
        };
    }

    private static float polylineLength(float[] pts) {
        float total = 0f;
        int count = pts.length / 2;
        for (int index = 0; index < count - 1; index++) {
            total += (float) Math
                    .hypot(pts[(index + 1) * 2] - pts[index * 2], pts[(index + 1) * 2 + 1] - pts[index * 2 + 1]);
        }
        return total;
    }

    private static float[] samplePolyline(float[] pts, double t) {
        int count = pts.length / 2;
        if (count <= 0) {
            return new float[]{0f, 0f};
        }
        if (count == 1) {
            return new float[]{pts[0], pts[1]};
        }
        float total = polylineLength(pts);
        if (total <= 1e-4f) {
            return new float[]{pts[0], pts[1]};
        }
        double target = Math.max(0.0, Math.min(1.0, t)) * total;
        double walked = 0.0;
        for (int index = 0; index < count - 1; index++) {
            float ax = pts[index * 2];
            float ay = pts[index * 2 + 1];
            float bx = pts[(index + 1) * 2];
            float by = pts[(index + 1) * 2 + 1];
            double seg = Math.hypot(bx - ax, by - ay);
            if (walked + seg >= target && seg > 1e-5) {
                double local = (target - walked) / seg;
                return new float[]{(float) (ax + (bx - ax) * local), (float) (ay + (by - ay) * local)};
            }
            walked += seg;
        }
        return new float[]{pts[(count - 1) * 2], pts[(count - 1) * 2 + 1]};
    }

    public static DagEdgeRoute shifted(
        DagEdgeRoute edge,
        Set<String> movedStepIds,
        float dx,
        float dy,
        DagLayoutMode mode
    ) {
        if (edge == null || movedStepIds == null || movedStepIds.isEmpty()) {
            return edge;
        }
        boolean moveFrom = movedStepIds.contains(edge.fromStepId());
        boolean moveTo = movedStepIds.contains(edge.toStepId());
        if (!moveFrom && !moveTo) {
            return edge;
        }
        float fromDx = moveFrom ? dx : 0.0f;
        float fromDy = moveFrom ? dy : 0.0f;
        float toDx = moveTo ? dx : 0.0f;
        float toDy = moveTo ? dy : 0.0f;
        float x0 = edge.x0() + fromDx;
        float y0 = edge.y0() + fromDy;
        float x1 = edge.x1() + toDx;
        float y1 = edge.y1() + toDy;
        float cx0;
        float cy0;
        float cx1;
        float cy1;
        if (edge.kind() == DagEdgeRoute.EdgeKind.loopBack) {
            float bend = Math.max(loopControlMin, Math.abs(x1 - x0) * 0.25f);
            cx0 = x0 + bend;
            cy0 = y0 + loopSag;
            cx1 = x1 - bend;
            cy1 = y1 + loopSag;
        } else if (mode == DagLayoutMode.verticalTb) {
            float control = Math.max(controlMin, Math.abs(y1 - y0) * 0.48f);
            cx0 = x0;
            cy0 = y0 + control;
            cx1 = x1;
            cy1 = y1 - control;
        } else if (mode == DagLayoutMode.verticalBt) {
            float control = Math.max(controlMin, Math.abs(y1 - y0) * 0.48f);
            cx0 = x0;
            cy0 = y0 - control;
            cx1 = x1;
            cy1 = y1 + control;
        } else if (mode == DagLayoutMode.horizontalRl) {
            float control = Math.max(controlMin, Math.abs(x1 - x0) * 0.48f);
            cx0 = x0 - control;
            cy0 = y0;
            cx1 = x1 + control;
            cy1 = y1;
        } else {
            float control = Math.max(controlMin, Math.abs(x1 - x0) * 0.48f);
            cx0 = x0 + control;
            cy0 = y0;
            cx1 = x1 - control;
            cy1 = y1;
        }
        return new DagEdgeRoute(
            edge.fromStepId(),
            edge.toStepId(),
            edge.kind(),
            edge.resource(),
            edge.amountFlow(),
            edge.sourceTotalProduced(),
            x0,
            y0,
            cx0,
            cy0,
            cx1,
            cy1,
            x1,
            y1,
            edge.criticalPath(),
            edge.diffStatus()
        );
    }

    public static @Nullable DagEdgeRoute offsetEndpoint(DagEdgeRoute edge, float offsetX, float offsetY) {
        if (edge == null) {
            return null;
        }
        return new DagEdgeRoute(
            edge.fromStepId(),
            edge.toStepId(),
            edge.kind(),
            edge.resource(),
            edge.amountFlow(),
            edge.sourceTotalProduced(),
            edge.x0() + offsetX,
            edge.y0() + offsetY,
            edge.cx0() + offsetX,
            edge.cy0() + offsetY,
            edge.cx1() + offsetX,
            edge.cy1() + offsetY,
            edge.x1() + offsetX,
            edge.y1() + offsetY,
            edge.criticalPath(),
            edge.diffStatus()
        );
    }

    public static void drawMinimapEdge(
        SceneCanvas canvas,
        DagEdgeRoute edge,
        int x,
        int y,
        CirrusPalette palette,
        double scale,
        float contentMinX,
        float contentMinY
    ) {
        if (canvas == null || edge == null) {
            return;
        }
        float x0 = (float) ((edge.x0() - contentMinX) * scale) + x;
        float y0 = (float) ((edge.y0() - contentMinY) * scale) + y;
        float x1 = (float) ((edge.x1() - contentMinX) * scale) + x;
        float y1 = (float) ((edge.y1() - contentMinY) * scale) + y;
        int color = colorOf(edge, palette, EdgeState.idle);
        canvas.line(x0, y0, x1, y1, 1f, StepNodeCardRenderer.withAlpha(color, 0.55f));
    }
}
