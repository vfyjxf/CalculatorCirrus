package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

/**
 * 2D Pareto frontier scatter plot: a square plot board, faint tick grid, frontier polyline, glowing points and axis dropdowns.
 */
public class ParetoScatterPlotWidget extends Widget {

    public static final int dotDiameter = 8;
    public static final int selectedRing = 12;
    public static final int compareRing = 10;
    public static final int gridDivisions = 4;
    public static final int headerHeight = 14;
    public static final int footerHeight = 36;
    public static final double dragThresholdPx = 3.0;

    private final CoPilotHost host;
    private ParetoGeometry.Axis xAxis = ParetoGeometry.Axis.capital;
    private ParetoGeometry.Axis yAxis = ParetoGeometry.Axis.human;
    private @Nullable AxisPopup popup;
    private boolean popupForX;
    private @Nullable String pressedPlanId;
    private @Nullable String draggingPlanId;
    private double pressX;
    private double pressY;
    private @Nullable String hoveredPlanId;

    public ParetoScatterPlotWidget(CoPilotHost host) {
        this.host = Objects.requireNonNull(host, "host");
        useStyle(flexGrow(1), flexShrink(1), minWidth(0), minHeight(0));
        onMouseClicked((input, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            if (axisButtonRect(true).contains(local.x(), local.y())
                    || axisButtonRect(false).contains(local.x(), local.y())) {
                pressedPlanId = null;
                draggingPlanId = null;
                context.consume();
                return EventDispatch.consumed;
            }
            pressedPlanId = pointAt(local.x(), local.y());
            pressX = local.x();
            pressY = local.y();
            draggingPlanId = null;
            return pressedPlanId != null ? EventDispatch.consumed : EventDispatch.pass;
        });
        onMouseClick((input, clickCount, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            if (axisButtonRect(true).contains(local.x(), local.y())) {
                togglePopup(true);
                CirrusUiSound.playClickSound();
                context.consume();
                return EventDispatch.consumed;
            }
            if (axisButtonRect(false).contains(local.x(), local.y())) {
                togglePopup(false);
                CirrusUiSound.playClickSound();
                context.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
        onMouseDragged((input, deltaX, deltaY, context) -> {
            if (pressedPlanId == null) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            if (draggingPlanId == null
                    && Math.abs(local.x() - pressX) <= dragThresholdPx
                    && Math.abs(local.y() - pressY) <= dragThresholdPx) {
                return EventDispatch.pass;
            }
            draggingPlanId = pressedPlanId;
            return EventDispatch.consumed;
        });
        onMouseReleased((input, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            String dragged = draggingPlanId;
            String pressed = pressedPlanId;
            draggingPlanId = null;
            pressedPlanId = null;
            if (dragged != null) {
                String target = compareTargetAt(local.x(), local.y(), dragged);
                if (target != null) {
                    host.setComparePlan(target);
                    CirrusUiSound.playClickSound();
                }
                return EventDispatch.consumed;
            }
            String clicked = pressed == null ? null : pointAt(local.x(), local.y());
            if (clicked != null) {
                host.selectPlan(clicked);
                CirrusUiSound.playClickSound();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
        onMouseLeave((mouseX, mouseY, context) -> hoveredPlanId = null);
        onUnmount(this::closePopup);
    }

    public CoPilotHost host() {
        return host;
    }

    public ParetoGeometry.Axis xAxis() {
        return xAxis;
    }

    public ParetoGeometry.Axis yAxis() {
        return yAxis;
    }

    public ParetoScatterPlotWidget setXAxis(ParetoGeometry.Axis axis) {
        this.xAxis = Objects.requireNonNull(axis, "axis");
        return this;
    }

    public ParetoScatterPlotWidget setYAxis(ParetoGeometry.Axis axis) {
        this.yAxis = Objects.requireNonNull(axis, "axis");
        return this;
    }

    public ParetoScatterPlotWidget swapAxes() {
        ParetoGeometry.Axis previousX = xAxis;
        xAxis = yAxis;
        yAxis = previousX;
        return this;
    }

    public List<ProductionPlan> plans() {
        WorkbenchUiSnapshot snapshot = host.snapshot();
        if (snapshot == null || snapshot.result() == null) {
            return List.of();
        }
        return snapshot.result().paretoPlans();
    }

    public List<ParetoGeometry.Point> points() {
        List<ProductionPlan> plans = plans();
        if (plans.isEmpty()) {
            return List.of();
        }
        ParetoGeometry.Extent extent = ParetoGeometry.Extent.of(plans, xAxis, yAxis).padded();
        return ParetoGeometry.projectAll(plotFrame(), extent, plans, xAxis, yAxis);
    }

    public ParetoGeometry.Extent extent() {
        List<ProductionPlan> plans = plans();
        if (plans.isEmpty()) {
            return new ParetoGeometry.Extent(0.0, 1.0, 0.0, 1.0);
        }
        return ParetoGeometry.Extent.of(plans, xAxis, yAxis).padded();
    }

    public Rect plotFrame() {
        int available = Math.min(Math.max(1, width() - 12), Math.max(1, height() - headerHeight - footerHeight - 10));
        int x = Math.max(0, (width() - available) / 2);
        int y = headerHeight + 4;
        return new Rect(x, y, available, available);
    }

    public Rect axisButtonRect(boolean forX) {
        Rect frame = plotFrame();
        int btnHeight = 18;
        int btnWidth = Math.min(76, Math.max(50, (width() - 12) / 2));
        int y = Math.min(Math.max(0, height() - btnHeight - 16), frame.bottom() + 6);
        return new Rect(forX ? 4 : btnWidth + 8, y, btnWidth, btnHeight);
    }

    public @Nullable String pointAt(double localX, double localY) {
        ParetoGeometry.Point point = ParetoGeometry.nearest(points(), localX, localY);
        return point == null ? null : point.planId();
    }

    public @Nullable String compareTargetAt(double localX, double localY, @Nullable String draggedPlanId) {
        if (draggedPlanId == null) {
            return null;
        }
        String target = pointAt(localX, localY);
        if (target == null || target.equals(draggedPlanId)) {
            return null;
        }
        return target;
    }

    public boolean popupOpen() {
        return popup != null;
    }

    public void togglePopup(boolean forX) {
        if (popup != null) {
            boolean wasSameAxis = popupForX == forX;
            closePopup();
            if (wasSameAxis) {
                return;
            }
        }
        if (!lifecycle().mounted()) {
            return;
        }
        AxisPopup next = new AxisPopup(host::palette, forX, forX ? xAxis : yAxis, axis -> {
            if (forX) {
                setXAxis(axis);
            } else {
                setYAxis(axis);
            }
            CirrusUiSound.playClickSound();
            closePopup();
        });
        boolean[] armed = {false};
        next.setClickGroup(next);
        next.onClickOutside(context -> {
            if (armed[0]) {
                scheduleClosePopup();
            }
        });
        scene().nextTick(() -> armed[0] = true);
        Rect anchor = axisButtonRect(forX);
        FloatPos anchorScene = localToScene(anchor.x(), anchor.y());
        int popupW = AxisPopup.width;
        int popupH = AxisPopup.popupHeight();
        int rootW = Math.max(popupW + 8, scene().root().width());
        int rootH = Math.max(popupH + 8, scene().root().height());
        int popupX = Math.max(4, Math.min(rootW - popupW - 4, (int) Math.round(anchorScene.x)));
        int aboveY = (int) Math.round(anchorScene.y) - popupH - 3;
        int belowY = (int) Math.round(anchorScene.y) + anchor.height() + 3;
        int popupY = aboveY >= 4 ? aboveY : Math.max(4, Math.min(rootH - popupH - 4, belowY));
        next.useStyle(positionAbsolute(), insetLeft(popupX), insetTop(popupY), sizeOf(popupW, popupH));
        addRootWidget(scene().root(), next);
        popup = next;
        popupForX = forX;
    }

    public void closePopup() {
        AxisPopup active = popup;
        popup = null;
        if (active != null && active.parent() instanceof WidgetGroup<?> group) {
            group.remove(active);
        }
    }

    private void scheduleClosePopup() {
        if (popup == null || !lifecycle().mounted()) {
            return;
        }
        scene().nextTick(this::closePopup);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addRootWidget(WidgetGroup<?> root, Widget widget) {
        ((WidgetGroup) root).addWidget(widget);
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        CirrusPalette palette = host.palette();
        int width = width();
        int height = height();
        if (width <= 0 || height <= 0) {
            return;
        }
        Rect frame = plotFrame();
        canvas.fill(0, 0, width, height, palette.recessedSurface());
        canvas.strokeRect(0, 0, width, height, palette.hairlineBorder(), 1);
        renderGrid(canvas, palette, frame);
        hoveredPlanId = pointAt(mouseX, mouseY);
        renderPoints(canvas, palette, frame, mouseX, mouseY);
        renderHeader(canvas, palette, width);
        renderFooter(canvas, palette, mouseX, mouseY);
        renderHoverCard(canvas, palette, width);
    }

    private void renderGrid(SceneCanvas canvas, CirrusPalette palette, Rect frame) {
        for (int step = 0; step <= gridDivisions; step++) {
            int x = frame.x() + frame.width() * step / gridDivisions;
            int y = frame.y() + frame.height() * step / gridDivisions;
            canvas.fill(x, frame.y(), 1, frame.height(), palette.canvasGridMinor());
            canvas.fill(frame.x(), y, frame.width(), 1, palette.canvasGridMinor());
        }
        canvas.strokeRect(frame.x(), frame.y(), frame.width(), frame.height(), palette.canvasGridMajor(), 1);
    }

    private void renderPoints(SceneCanvas canvas, CirrusPalette palette, Rect frame, int mouseX, int mouseY) {
        List<ParetoGeometry.Point> points = points();
        if (points.isEmpty()) {
            Component emptyText = ChromeText
                    .fit(canvas, CirrusLangs.Workbench.Flow.bannerNoTarget.get(), Math.max(12, frame.width() - 12));
            int tw = ChromeText.width(canvas, emptyText);
            CoPilotPaint.text(
                canvas,
                emptyText,
                frame.x() + Math.max(4, (frame.width() - tw) / 2),
                ChromeText.centeredY(frame.y(), frame.height(), canvas),
                palette.textMuted()
            );
            return;
        }
        List<ParetoGeometry.Point> ordered = ParetoGeometry.frontierOrder(points);
        for (int index = 0; index + 1 < ordered.size(); index++) {
            ParetoGeometry.Point from = ordered.get(index);
            ParetoGeometry.Point to = ordered.get(index + 1);
            canvas.line(from.px(), from.py(), to.px(), to.py(), 1.5f, (palette.focusRing() & 0x00FFFFFF) | 0x66000000);
        }
        String selectedPlanId = host.snapshot().selectedPlanId();
        String comparePlanId = host.snapshot().comparePlanId();
        for (ParetoGeometry.Point point : points) {
            boolean selected = point.planId().equals(selectedPlanId);
            boolean compared = point.planId().equals(comparePlanId);
            int ink = selected ? palette.focusRing() : palette.costS();
            canvas.circle(point.px(), point.py(), dotDiameter / 2f + 2.5f, (ink & 0x00FFFFFF) | 0x33000000);
            canvas.circle(point.px(), point.py(), dotDiameter / 2f, ink);
            if (selected) {
                canvas.circle(point.px(), point.py(), selectedRing / 2f, 0, 1.5f, palette.focusRing());
            }
            if (compared) {
                canvas.circle(point.px(), point.py(), compareRing / 2f, 0, 1.5f, palette.costH());
            }
            if (point.planId().equals(hoveredPlanId) || point.planId().equals(draggingPlanId)) {
                canvas.circle(point.px(), point.py(), selectedRing / 2f + 2f, 0, 1f, palette.textPrimary());
            }
        }
        if (points.size() == 1) {
            ProductionPlan only = plans().get(0);
            Component label = ChromeText
                    .fit(canvas, Component.translatable(only.strategyLabelKey()), Math.max(12, frame.width() - 12));
            int lw = ChromeText.width(canvas, label);
            int lx = Math.max(frame.x() + 4, Math.min(frame.right() - lw - 4, Math.round(points.get(0).px()) - lw / 2));
            int ly = Math.min(frame.bottom() - 12, Math.round(points.get(0).py()) + 10);
            CoPilotPaint.text(canvas, label, lx, ly, palette.textSecondary());
        }
    }

    private void renderHeader(SceneCanvas canvas, CirrusPalette palette, int width) {
        Component legend = CoPilotPaint.withSubject(CirrusLangs.Workbench.Pareto.yAxis, yAxis.letter());
        CoPilotPaint.text(canvas, CoPilotPaint.fit(canvas, legend, width - 10), 4, 2, palette.textSecondary());
        Component xLegend = CoPilotPaint.withSubject(CirrusLangs.Workbench.Pareto.xAxis, xAxis.shortLabel());
        CoPilotPaint.textRight(canvas, xLegend, width - 4, 2, palette.textSecondary());
    }

    private void renderFooter(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect xButton = axisButtonRect(true);
        Rect yButton = axisButtonRect(false);
        boolean xActive = popup != null && popupForX;
        boolean yActive = popup != null && !popupForX;
        renderAxisButton(canvas, palette, xButton, "X", xAxis, xButton.contains(mouseX, mouseY), xActive);
        renderAxisButton(canvas, palette, yButton, "Y", yAxis, yButton.contains(mouseX, mouseY), yActive);
        Component betterDir = ChromeText.fit(canvas, CirrusLangs.Workbench.Pareto.betterDir.get(), Math.max(24, width() - 8));
        int legendY = Math.min(Math.max(0, height() - 11), xButton.bottom() + 4);
        CoPilotPaint.text(canvas, betterDir, 4, legendY, palette.textMuted());
    }

    private void renderAxisButton(
        SceneCanvas canvas,
        CirrusPalette palette,
        Rect rect,
        String prefix,
        ParetoGeometry.Axis axis,
        boolean hover,
        boolean active
    ) {
        if (active) {
            OreUiPaint.selectedToggle(canvas, rect.x(), rect.y(), rect.width(), rect.height(), palette, hover);
        } else {
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                false,
                hover,
                false,
                false
            );
        }
        int faceH = rect.height() - (active ? 0 : 2);
        int ink = active ? palette.focusRing() : palette.textPrimary();
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(
                canvas,
                Component.literal(prefix + ": " + axis.shortLabel().getString()),
                Math.max(8, rect.width() - 18)
            ),
            rect.x() + 5,
            ChromeText.centeredY(rect.y(), faceH, canvas),
            ink
        );
        ChromeButtons.caretDown(
            canvas,
            rect.right() - 11,
            rect.y() + Math.max(2, (faceH - 4) / 2),
            active ? palette.focusRing() : palette.textSecondary()
        );
    }

    private void renderHoverCard(SceneCanvas canvas, CirrusPalette palette, int width) {
        String planId = hoveredPlanId;
        if (planId == null) {
            return;
        }
        ProductionPlan plan = null;
        for (ProductionPlan candidate : plans()) {
            if (candidate.planId().equals(planId)) {
                plan = candidate;
                break;
            }
        }
        if (plan == null) {
            return;
        }
        CostVector cost = plan.totalCost();
        int cardWidth = Math.min(width - 8, 116);
        int cardHeight = 34;
        int x = 4;
        int y = headerHeight + 2;
        canvas.fill(x, y, cardWidth, cardHeight, palette.popoverSurface());
        canvas.strokeRect(x, y, cardWidth, cardHeight, palette.focusRing(), 1);
        Component strategy = Component.translatable(plan.strategyLabelKey());
        CoPilotPaint
                .text(canvas, CoPilotPaint.fit(canvas, strategy, cardWidth - 6), x + 3, y + 2, palette.textPrimary());
        CoPilotPaint.text(
            canvas,
            Component.literal(
                costLine(ParetoGeometry.Axis.human, cost.humanActiveSeconds()) + "  "
                        + costLine(ParetoGeometry.Axis.passive, cost.passiveWaitSeconds())
            ),
            x + 3,
            y + 12,
            palette.textSecondary()
        );
        CoPilotPaint.text(
            canvas,
            Component.literal(
                costLine(ParetoGeometry.Axis.capital, cost.machineSetupCapital()) + "  "
                        + costLine(ParetoGeometry.Axis.scarcity, cost.materialScarcity())
            ),
            x + 3,
            y + 21,
            palette.textSecondary()
        );
    }

    private static String costLine(ParetoGeometry.Axis axis, double value) {
        String formatted = axis.inSeconds()
                ? (value > 0.05 ? CoPilotPaint.decimal(value, 1) + "s" : "-")
                : CoPilotPaint.decimal(value, 1);
        return axis.shortLabel().getString() + " " + formatted;
    }

    /** The axis selector popup anchored directly above the clicked X/Y axis button. */
    static final class AxisPopup extends WidgetGroup<Widget> {

        private static final int headerH = 14;
        private static final int rowHeight = 15;
        private static final int width = 88;
        private final @Nullable Supplier<CirrusPalette> paletteSupplier;
        private final boolean forX;
        private final ParetoGeometry.Axis current;
        private final Consumer<ParetoGeometry.Axis> onPick;

        static int popupHeight() {
            return headerH + rowHeight * ParetoGeometry.Axis.values().length + 4;
        }

        AxisPopup(ParetoGeometry.Axis current, Consumer<ParetoGeometry.Axis> onPick) {
            this(null, true, current, onPick);
        }

        AxisPopup(
            @Nullable Supplier<CirrusPalette> paletteSupplier,
            boolean forX,
            ParetoGeometry.Axis current,
            Consumer<ParetoGeometry.Axis> onPick
        ) {
            this.paletteSupplier = paletteSupplier;
            this.forX = forX;
            this.current = current;
            this.onPick = onPick;
            useStyle(sizeOf(width, popupHeight()));
            onMouseClick((input, clickCount, context) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                int relY = (int) local.y() - headerH - 2;
                int index = relY < 0 ? -1 : relY / rowHeight;
                ParetoGeometry.Axis[] all = ParetoGeometry.Axis.values();
                if (index >= 0 && index < all.length) {
                    onPick.accept(all[index]);
                    context.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette palette = paletteSupplier != null ? paletteSupplier.get() : CirrusUiTheme.palette(this);
            int w = width();
            int h = height();
            OreUiPaint.popover(canvas, 0, 0, w, h, palette);
            OreUiPaint.headerBand(canvas, 1, 1, w - 2, headerH, palette, false);
            Component title = Component.translatable(
                forX ? "cirrus.ui.workbench.scatter.pick_x_axis" : "cirrus.ui.workbench.scatter.pick_y_axis"
            );
            ChromeText.drawFitted(
                canvas,
                title,
                5,
                ChromeText.centeredY(1, headerH, canvas),
                Math.max(12, w - 10),
                palette.textSecondary()
            );
            ParetoGeometry.Axis[] all = ParetoGeometry.Axis.values();
            int listTop = headerH + 2;
            int hoveredRow = (mouseX >= 1 && mouseX < w - 1 && mouseY >= listTop)
                    ? (mouseY - listTop) / rowHeight
                    : -1;
            for (int index = 0; index < all.length; index++) {
                int rowY = listTop + index * rowHeight;
                boolean hover = index == hoveredRow;
                boolean selected = all[index] == current;
                if (selected) {
                    canvas.fill(2, rowY, w - 4, rowHeight - 1, OreUiPaint.withAlpha(palette.focusRing(), 0.20f));
                } else if (hover) {
                    canvas.fill(2, rowY, w - 4, rowHeight - 1, palette.cardSurfaceHover());
                }
                if (selected) {
                    canvas.fill(2, rowY + 2, 2, rowHeight - 5, palette.focusRing());
                }
                ChromeText.drawFitted(
                    canvas,
                    all[index].shortLabel(),
                    8,
                    ChromeText.centeredY(rowY, rowHeight, canvas),
                    Math.max(12, w - 14),
                    selected ? palette.focusRing() : palette.textPrimary()
                );
            }
        }
    }
}
