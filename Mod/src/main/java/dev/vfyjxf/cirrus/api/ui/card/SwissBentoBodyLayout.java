package dev.vfyjxf.cirrus.api.ui.card;

/**
 * Default Cirrus "Swiss Bento" body layout provider.
 *
 * <p>Adapts geometry dynamically across 5 recipe topologies ({@link IoTopologyMode}) while always
 * reserving scrollbar gutter width whenever a multi-column well overflows so neither inputs nor
 * outputs ever collapse down to a narrow 1-column slit.
 */
public final class SwissBentoBodyLayout implements CardBodyLayoutProvider {

    public static final SwissBentoBodyLayout instance = new SwissBentoBodyLayout();

    public static final int spineWidth = 34;
    public static final int headerHeight = 14;
    public static final int slotDim = 18;
    public static final int slotGap = 2;
    public static final int slotPitch = slotDim + slotGap;
    public static final int wellPad = 3;
    public static final int scrollbarReserve = 7;
    public static final int bridgeGap = 14;
    public static final int bodyPadX = 4;
    public static final int bodyPadY = 3;
    public static final int stackedDividerHeight = 10;
    public static final int valueBandHeight = 19;
    public static final int extensionRailHeight = 20;
    public static final int minCardWidth = 148;
    public static final int maxCardWidth = 288;

    private SwissBentoBodyLayout() {}

    public static IoTopologyMode classifyTopology(int inputCount, int outputCount) {
        int in = Math.max(1, inputCount);
        int out = Math.max(1, outputCount);
        if (in == 1 && out == 1) {
            return IoTopologyMode.symmetricPair;
        }
        if (in >= 5 && out >= 4) {
            return IoTopologyMode.dualHeavyStacked;
        }
        if (out >= 4) {
            return IoTopologyMode.outputHeavySplit;
        }
        if (out >= 2) {
            return IoTopologyMode.equalMultiOutput;
        }
        return IoTopologyMode.inputHeavyHero;
    }

    public static int wellWidthFor(int cols, boolean needsScroll) {
        int c = Math.max(1, cols);
        return wellPad * 2 + c * slotDim + Math.max(0, c - 1) * slotGap + (needsScroll ? scrollbarReserve : 0);
    }

    public static int wellHeightFor(int visibleRows) {
        int r = Math.max(1, visibleRows);
        return wellPad * 2 + r * slotDim + Math.max(0, r - 1) * slotGap;
    }

    @Override
    public BodyMetrics measure(StepCardContext context) {
        int inCount = Math.max(1, context.inputs().size());
        int outCount = Math.max(1, context.outputs().size());
        return measureCounts(inCount, outCount);
    }

    public static BodyMetrics measureCounts(int inputCount, int outputCount) {
        int inCount = Math.max(1, inputCount);
        int outCount = Math.max(1, outputCount);
        IoTopologyMode topology = classifyTopology(inCount, outCount);

        return switch (topology) {
            case symmetricPair -> {
                int bodyW = 92;
                int bodyH = 28;
                yield new BodyMetrics(bodyW, bodyW, bodyH, topology, 1, 1, 1, 1);
            }
            case inputHeavyHero -> {
                int inCols = inCount <= 2 ? 2 : (inCount <= 6 ? 3 : 4);
                int inRows = Math.min(3, (inCount + inCols - 1) / inCols);
                boolean inScroll = inCount > inCols * inRows;
                int inW = wellWidthFor(inCols, inScroll);
                int singleOutW = 28;
                int bodyW = bodyPadX * 2 + inW + bridgeGap + singleOutW;
                int bodyH = Math.max(30, bodyPadY * 2 + wellHeightFor(inRows));
                yield new BodyMetrics(bodyW, bodyW, bodyH, topology, inCols, 1, inRows, 1);
            }
            case equalMultiOutput -> {
                int inCols = inCount <= 1 ? 1 : (inCount <= 4 ? 2 : (inCount <= 9 ? 3 : 4));
                int outCols = outCount <= 2 ? 2 : (inCount <= 2 ? 3 : 2);
                int inRows = Math.min(3, (inCount + inCols - 1) / inCols);
                int outRows = Math.min(2, (outCount + outCols - 1) / outCols);
                boolean inScroll = inCount > inCols * inRows;
                boolean outScroll = outCount > outCols * outRows;
                int inW = wellWidthFor(inCols, inScroll);
                int outW = wellWidthFor(outCols, outScroll);
                int bodyW = bodyPadX * 2 + inW + bridgeGap + outW;
                int bodyH = Math.max(34, bodyPadY * 2 + wellHeightFor(Math.max(inRows, outRows)));
                yield new BodyMetrics(bodyW, bodyW, bodyH, topology, inCols, outCols, inRows, outRows);
            }
            case outputHeavySplit -> {
                int inCols = inCount <= 1 ? 1 : 2;
                int outCols = outCount <= 4 ? 2 : 3;
                int inRows = Math.min(2, (inCount + inCols - 1) / inCols);
                int outRows = Math.min(3, (outCount + outCols - 1) / outCols);
                boolean inScroll = inCount > inCols * inRows;
                boolean outScroll = outCount > outCols * outRows;
                int inW = wellWidthFor(inCols, inScroll);
                int outW = wellWidthFor(outCols, outScroll);
                int bodyW = bodyPadX * 2 + inW + bridgeGap + outW;
                int bodyH = Math.max(46, bodyPadY * 2 + wellHeightFor(Math.max(inRows, outRows)));
                yield new BodyMetrics(bodyW, bodyW, bodyH, topology, inCols, outCols, inRows, outRows);
            }
            case dualHeavyStacked -> {
                int inCols = Math.min(5, Math.max(4, (inCount + 1) / 2));
                int outCols = Math.min(5, Math.max(4, (outCount + 1) / 2));
                int inRows = Math.min(2, (inCount + inCols - 1) / inCols);
                int outRows = Math.min(2, (outCount + outCols - 1) / outCols);
                boolean inScroll = inCount > inCols * inRows;
                boolean outScroll = outCount > outCols * outRows;
                int maxCols = Math.max(inCols, outCols);
                int fullWellW = wellWidthFor(maxCols, inScroll || outScroll);
                int bodyW = bodyPadX * 2 + fullWellW;
                int bodyH = bodyPadY * 2 + wellHeightFor(inRows) + stackedDividerHeight + wellHeightFor(outRows);
                yield new BodyMetrics(bodyW, bodyW, bodyH, topology, inCols, outCols, inRows, outRows);
            }
        };
    }
}
