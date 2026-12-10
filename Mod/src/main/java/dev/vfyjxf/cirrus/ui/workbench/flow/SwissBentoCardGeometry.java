package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.ui.card.CardBodyLayoutProvider;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.api.ui.card.IoTopologyMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.api.ui.card.SwissBentoBodyLayout;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeGaugeRenderer;
import net.minecraft.client.gui.Font;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Single-source-of-truth Swiss Bento geometry calculator shared across {@link StepNodeCardRenderer}
 * drawing, {@code scrollRegions}, {@code machineDisplayRegions}, and {@code hitTestSubRegion}.
 *
 * <p>Guarantees that:
 * <ul>
 *   <li>The left Swiss machine spine flanks ONLY the upper Header + IO Body (zero vertical dead space,
 *       and zero top indicator LED strip).</li>
 *   <li>Multi-column input and output wells reserve scrollbar width up-front so output wells NEVER
 *       collapse into a narrow 1-column slit.</li>
 *   <li>The ValueType strip (with {@code calculator_cirrus:time} always first) and the horizontal
 *       scrollable extension rail span the full card width underneath.</li>
 * </ul>
 */
public final class SwissBentoCardGeometry {

    public record ExtensionPlacement(CardExtensionTile tile, int relX, int width) {}

    public record CraftLayout(
        int inset,
        int cardX,
        int cardY,
        int cardW,
        int cardH,
        DagHitTester.RectF spineRect,
        DagHitTester.RectF machineSlotRect,
        DagHitTester.RectF catalystSlotRect,
        DagHitTester.RectF headerRect,
        DagHitTester.RectF bodyRect,
        IoTopologyMode topology,
        DagHitTester.RectF inputWellRect,
        int inputCols,
        float inputMaxScroll,
        DagHitTester.RectF outputWellRect,
        int outputCols,
        float outputMaxScroll,
        DagHitTester.RectF flowBridgeRect,
        boolean hasValues,
        DagHitTester.RectF valueBandRect,
        float valueMaxScroll,
        boolean hasExtensions,
        DagHitTester.RectF extensionRailRect,
        float extensionMaxScroll,
        List<ExtensionPlacement> extensionPlacements,
        StepCardRegistry.ComposedCard composed
    ) {}

    private SwissBentoCardGeometry() {}

    public static CraftLayout computeCraftLayout(
        int x,
        int y,
        int width,
        int height,
        StepCardContext context,
        StepCardRegistry.ComposedCard composed,
        @Nullable Font font
    ) {
        return computeCraftLayout(x, y, width, height, context, composed, font, 1);
    }

    public static CraftLayout computeCraftLayout(
        int x,
        int y,
        int width,
        int height,
        StepCardContext context,
        StepCardRegistry.ComposedCard composed,
        @Nullable Font font,
        int borderInset
    ) {
        int inset = Math.max(1, borderInset);
        int innerX = x + inset;
        int innerY = y + inset;
        int innerW = Math.max(40, width - inset * 2);
        int innerBottom = y + height - Math.max(2, inset);

        boolean hasValues = !context.values().isEmpty();
        List<CardExtensionTile> extensions = composed.extensions();
        boolean hasExtensions = !extensions.isEmpty();

        int extH = hasExtensions ? SwissBentoBodyLayout.extensionRailHeight : 0;
        int valH = hasValues ? SwissBentoBodyLayout.valueBandHeight : 0;

        int extY = innerBottom - extH;
        int valY = extY - valH;
        int upperBottom = valY;
        int upperH = Math.max(36, upperBottom - innerY);

        int spineW = Math.min(SwissBentoBodyLayout.spineWidth, Math.max(26, innerW / 4));
        DagHitTester.RectF spineRect = new DagHitTester.RectF(innerX, innerY, spineW, upperH);

        // Compact full-density left spine content: machine icon (+ batch below) + optional catalyst micro-slot
        boolean hasMachine = context.activeMachine() != null && !context.activeMachine().isEmpty();
        boolean hasCatalyst = !context.catalysts().isEmpty();
        int machineBoxDim = 20;
        int batchH = 9;
        int catDim = (hasCatalyst && upperH >= 52) ? 14 : 0;
        int stackH = (hasMachine ? machineBoxDim + 2 : 0) + batchH + (catDim > 0 ? catDim + 2 : 0);
        int stackTop = innerY + Math.max(2, (upperH - stackH) / 2);
        int spineMidX = innerX + spineW / 2;

        DagHitTester.RectF machineSlotRect = hasMachine
                ? new DagHitTester.RectF(spineMidX - machineBoxDim / 2.0f, stackTop, machineBoxDim, machineBoxDim)
                : new DagHitTester.RectF(0f, 0f, 0f, 0f);
        int catY = stackTop + (hasMachine ? machineBoxDim + 2 : 0) + batchH + 2;
        DagHitTester.RectF catalystSlotRect = catDim > 0
                ? new DagHitTester.RectF(spineMidX - catDim / 2.0f, catY, catDim, catDim)
                : new DagHitTester.RectF(0f, 0f, 0f, 0f);

        // Right upper stage: slim read-only machine header + IO Bento body
        int rightX = innerX + spineW;
        int rightW = Math.max(40, innerW - spineW);
        int hdrH = SwissBentoBodyLayout.headerHeight;
        DagHitTester.RectF headerRect = new DagHitTester.RectF(rightX, innerY, rightW, hdrH);

        int bodyY = innerY + hdrH + 1;
        int bodyH = Math.max(24, upperBottom - bodyY);
        DagHitTester.RectF bodyRect = new DagHitTester.RectF(rightX, bodyY, rightW, bodyH);

        int inCount = Math.max(1, context.inputs().size());
        int outCount = Math.max(1, context.outputs().size());
        CardBodyLayoutProvider.BodyMetrics metrics = composed.bodyMetrics();
        IoTopologyMode topology = metrics.topology();

        int padX = SwissBentoBodyLayout.bodyPadX;
        int padY = SwissBentoBodyLayout.bodyPadY;
        int bx = rightX + padX;
        int by = bodyY + padY;
        int bw = Math.max(32, rightW - padX * 2);
        int bh = Math.max(20, bodyH - padY * 2);

        DagHitTester.RectF inBox;
        DagHitTester.RectF outBox;
        DagHitTester.RectF bridgeBox;

        if (topology == IoTopologyMode.dualHeavyStacked) {
            int divH = SwissBentoBodyLayout.stackedDividerHeight;
            int availH = Math.max(36, bh - divH);
            int inH = availH / 2;
            int outH = availH - inH;
            inBox = new DagHitTester.RectF(bx, by, bw, inH);
            bridgeBox = new DagHitTester.RectF(bx, by + inH, bw, divH);
            outBox = new DagHitTester.RectF(bx, by + inH + divH, bw, outH);
        } else {
            int gap = SwissBentoBodyLayout.bridgeGap;
            int usableW = Math.max(28, bw - gap);
            int inW;
            int outW;
            switch (topology) {
                case symmetricPair -> {
                    inW = usableW / 2;
                    outW = usableW - inW;
                }
                case inputHeavyHero -> {
                    int singleOutW = 28;
                    outW = Math.min(singleOutW, Math.max(24, usableW - 26));
                    inW = Math.max(24, usableW - outW);
                }
                case outputHeavySplit -> {
                    // Output dominates! Give input a compact well and let output keep 2-3+ cols even with scrollbar!
                    int desiredIn = SwissBentoBodyLayout.wellWidthFor(metrics.inputCols(), false);
                    inW = Math.min(Math.max(26, desiredIn), Math.max(26, usableW / 3 + 4));
                    outW = Math.max(46, usableW - inW);
                }
                case equalMultiOutput -> {
                    int wantIn = SwissBentoBodyLayout.wellWidthFor(metrics.inputCols(), inCount > metrics.inputCols() * metrics.inputVisibleRows());
                    int wantOut = SwissBentoBodyLayout.wellWidthFor(metrics.outputCols(), outCount > metrics.outputCols() * metrics.outputVisibleRows());
                    int totalWant = Math.max(1, wantIn + wantOut);
                    inW = Math.max(26, Math.min(usableW - 44, Math.round(usableW * (wantIn / (float) totalWant))));
                    outW = Math.max(44, usableW - inW);
                }
                default -> {
                    inW = usableW / 2;
                    outW = usableW - inW;
                }
            }
            inBox = new DagHitTester.RectF(bx, by, inW, bh);
            bridgeBox = new DagHitTester.RectF(bx + inW, by, gap, bh);
            outBox = new DagHitTester.RectF(bx + inW + gap, by, outW, bh);
        }

        GridMeasure inGrid = measureGrid(inCount, Math.round(inBox.width()), Math.round(inBox.height()));
        GridMeasure outGrid = outCount <= 1
                ? new GridMeasure(1, 0.0f)
                : measureGrid(outCount, Math.round(outBox.width()), Math.round(outBox.height()));

        DagHitTester.RectF valueBandRect = hasValues
                ? new DagHitTester.RectF(innerX, valY, innerW, valH)
                : new DagHitTester.RectF(0f, 0f, 0f, 0f);
        float valueMaxScroll = hasValues
                ? computeValueStripMaxScroll(context.values(), Math.max(8, innerW - 10), font)
                : 0.0f;

        DagHitTester.RectF extensionRailRect = hasExtensions
                ? new DagHitTester.RectF(innerX, extY, innerW, extH)
                : new DagHitTester.RectF(0f, 0f, 0f, 0f);

        List<ExtensionPlacement> placements = List.of();
        float extensionMaxScroll = 0.0f;
        if (hasExtensions) {
            ArrayList<ExtensionPlacement> built = new ArrayList<>(extensions.size());
            int cursor = 0;
            for (int i = 0; i < extensions.size(); i++) {
                CardExtensionTile tile = extensions.get(i);
                int tw = CardExtensionTileRenderer.measureRailWidth(tile, font);
                if (i > 0) {
                    cursor += CardExtensionTileRenderer.railChipGap;
                }
                built.add(new ExtensionPlacement(tile, cursor, tw));
                cursor += tw;
            }
            placements = List.copyOf(built);
            int availW = Math.max(8, innerW - 8);
            extensionMaxScroll = Math.max(0.0f, cursor - availW);
        }

        return new CraftLayout(
            inset,
            x,
            y,
            width,
            height,
            spineRect,
            machineSlotRect,
            catalystSlotRect,
            headerRect,
            bodyRect,
            topology,
            inBox,
            inGrid.cols(),
            inGrid.maxScroll(),
            outBox,
            outGrid.cols(),
            outGrid.maxScroll(),
            bridgeBox,
            hasValues,
            valueBandRect,
            valueMaxScroll,
            hasExtensions,
            extensionRailRect,
            extensionMaxScroll,
            placements,
            composed
        );
    }

    public record GridMeasure(int cols, float maxScroll) {}

    public static GridMeasure measureGrid(int count, int boxW, int boxH) {
        if (count <= 0) {
            return new GridMeasure(1, 0.0f);
        }
        int pad = SwissBentoBodyLayout.wellPad;
        int innerW = Math.max(SwissBentoBodyLayout.slotDim, boxW - pad * 2);
        int innerH = Math.max(SwissBentoBodyLayout.slotDim, boxH - pad * 2);
        int cell = SwissBentoBodyLayout.slotDim;
        int gap = SwissBentoBodyLayout.slotGap;
        int step = SwissBentoBodyLayout.slotPitch;

        int colsNoBar = Math.max(1, (innerW + gap) / step);
        int rowsNoBar = (count + colsNoBar - 1) / colsNoBar;
        int contentHNoBar = rowsNoBar * cell + Math.max(0, rowsNoBar - 1) * gap;
        if (contentHNoBar <= innerH) {
            return new GridMeasure(colsNoBar, 0.0f);
        }
        int barReserve = SwissBentoBodyLayout.scrollbarReserve;
        int colsWithBar = Math.max(1, (Math.max(cell, innerW - barReserve) + gap) / step);
        int rowsWithBar = (count + colsWithBar - 1) / colsWithBar;
        int contentH = rowsWithBar * cell + Math.max(0, rowsWithBar - 1) * gap;
        return new GridMeasure(colsWithBar, Math.max(0.0f, contentH - innerH));
    }

    private static float computeValueStripMaxScroll(
        List<StepCardContext.ValueMetric> values,
        int maxWidth,
        @Nullable Font font
    ) {
        if (values == null || values.isEmpty()) {
            return 0.0f;
        }
        int totalW = 0;
        for (int i = 0; i < values.size(); i++) {
            StepCardContext.ValueMetric metric = values.get(i);
            ValueTypeGaugeRenderer.ValueEntry entry = new ValueTypeGaugeRenderer.ValueEntry(
                metric.typeId().toString(),
                metric.totalAmount(),
                ValueTypeGaugeRenderer.Direction.neutral,
                1.0f
            );
            int pw = ValueTypeGaugeRenderer.measureDagPillWidth(font, entry);
            if (i > 0) {
                totalW += ValueTypeGaugeRenderer.dagPillGap;
            }
            totalW += pw;
        }
        return Math.max(0.0f, totalW - maxWidth);
    }
}
