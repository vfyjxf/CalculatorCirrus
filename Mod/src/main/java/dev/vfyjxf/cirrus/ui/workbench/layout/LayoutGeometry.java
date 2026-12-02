package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.TreeMap;

final class LayoutGeometry {

    static final float layerGap = 86.0f;
    static final float maxLayerGap = 280.0f;
    static final float nodeGap = 24.0f;
    static final float rowGap = 72.0f;
    static final float colGap = 24.0f;

    static final float acquireWidth = 148.0f;
    static final float acquireHeight = 46.0f;
    static final float craftMinWidth = 148.0f;
    static final float craftMaxWidth = 256.0f;
    static final float craftWidth = 176.0f;
    static final float craftHeight = 62.0f;
    static final float convertWidth = 148.0f;
    static final float convertHeight = 46.0f;
    static final float cycleCollapsedWidth = 244.0f;
    static final float cycleCollapsedHeight = 104.0f;
    static final float provisionWidth = 164.0f;
    static final float provisionHeight = 58.0f;
    static final float setupWidth = 174.0f;
    static final float setupHeight = 56.0f;
    static final float linePullWidth = 154.0f;
    static final float linePullHeight = 48.0f;

    static final float innerCardWidth = 168.0f;
    static final float innerCardHeight = 64.0f;
    static final float innerCardGap = 74.0f;
    static final float innerRowGap = 60.0f;
    static final float innerPadding = CycleChamberGeometry.sidePadding;
    static final float innerTopBar = CycleChamberGeometry.topBarHeight;
    static final float innerBoundaryRail = CycleChamberGeometry.terminalBayWidth
            + CycleChamberGeometry.terminalCorridorGap;
    static final float innerReturnTrackPitch = CycleChamberGeometry.returnTrackPitch;
    static final int innerMaxCols = 4;

    static final float swimlanePadding = 10.0f;
    static final float swimlaneGap = 12.0f;

    private static final float roundScale = 100.0f;

    private LayoutGeometry() {}

    record NodeSize(float width, float height, boolean expanded) {}

    static float round(double value) {
        if (!Double.isFinite(value)) {
            return 0.0f;
        }
        return (float) (Math.round(value * roundScale) / roundScale);
    }

    static double duration(PlanStep step) {
        double h = step.stepCost().humanActiveSeconds();
        double p = step.stepCost().passiveWaitSeconds();
        return Math.max(0.5, h + p);
    }

    static NodeSize sizeOf(PlanStep step, boolean expand) {
        return sizeOf(step, null, expand);
    }

    static NodeSize sizeOf(PlanStep step, @Nullable CompiledRecipeGraph graph, boolean expand) {
        return switch (step) {
            case AcquireStep ignored -> new NodeSize(acquireWidth, acquireHeight, false);
            case LinePullStep ignored -> new NodeSize(linePullWidth, linePullHeight, false);
            case ProvisionMachineStep ignored -> new NodeSize(provisionWidth, provisionHeight, false);
            case SetupLineStep ignored -> new NodeSize(setupWidth, setupHeight, false);
            case CraftStep craft -> adaptiveCraftSize(craft, graph);
            case ConvertStep ignored -> new NodeSize(convertWidth, convertHeight, false);
            case CycleLoopStep loop -> expand && !loop.singleIterationTemplate().isEmpty()
                    ? expandedLoopSize(loop, graph)
                    : new NodeSize(cycleCollapsedWidth, cycleCollapsedHeight, false);
        };
    }

    private static NodeSize adaptiveCraftSize(CraftStep craft, @Nullable CompiledRecipeGraph graph) {
        CompiledRecipe recipe = graph == null ? null : graph.recipeByKey(craft.recipeKey()).orElse(null);
        int inCount = recipe != null ? Math.max(1, recipe.inputs().size()) : Math.max(1, craft.slotBindings().size());
        int outCount = recipe != null ? Math.max(1, recipe.outputs().size()) : 1;
        double sec = craft.stepCost().humanActiveSeconds() + craft.stepCost().passiveWaitSeconds();
        boolean hasDuration = sec > 0.05;
        boolean hasValues = (recipe != null && !recipe.recipeValues().isEmpty()) || hasDuration;
        boolean hasProjectionContext = recipe != null && hasProjectionContext(recipe);

        // Adaptive width based on actual input & output columns (compact 1->1, expands up to 4x3 + scroll for ATM Star!)
        int inCols = inCount <= 1 ? 1 : (inCount <= 2 ? 2 : (inCount <= 6 ? 3 : 4));
        int outCols = outCount <= 1 ? 1 : 2;
        int inRows = inCount <= inCols ? 1 : (inCount <= inCols * 2 ? 2 : 3);
        int outRows = outCount <= outCols ? 1 : 2;
        float slotPitch = 20.0f;
        float inScrollExtra = inCount > inCols * inRows ? 6.0f : 0.0f;
        float outScrollExtra = outCount > outCols * outRows ? 6.0f : 0.0f;
        float centerBridge = 34.0f;
        float horizontalPad = 24.0f;
        float framePad = 6.0f + (outCount > 1 ? 6.0f : 0.0f);
        float computedWidth = horizontalPad
                + framePad
                + inCols * slotPitch
                + inScrollExtra
                + centerBridge
                + outCols * slotPitch
                + outScrollExtra;
        if (hasValues) {
            computedWidth = Math.max(computedWidth, 164.0f);
        }
        float width = Math.max(craftMinWidth, Math.min(craftMaxWidth, computedWidth));

        // Adaptive height: each of the 3 layers only takes height when it actually has content!
        int contentRows = Math.max(inRows, outRows);
        float headerH = 15.0f;
        float layer1H = contentRows == 1 ? 28.0f : (contentRows == 2 ? 48.0f : 68.0f);
        float layer2H = hasValues ? 19.0f : 0.0f;
        float layer3H = hasProjectionContext ? 16.0f : 0.0f;
        float height = headerH + layer1H + layer2H + layer3H + 5.0f;
        return new NodeSize(width, height, false);
    }

    private static boolean hasProjectionContext(CompiledRecipe recipe) {
        return recipe.advisory() != RecipeAdvisory.none;
    }

    static NodeSize expandedLoopSize(CycleLoopStep loop, @Nullable CompiledRecipeGraph graph) {
        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(loop, graph);
        int cards = Math.max(1, loop.singleIterationTemplate().size());
        int cols = Math.min(cards, innerMaxCols);
        int rows = (cards + cols - 1) / cols;
        float leftRail = expandedLeftRail(analysis);
        float rightRail = expandedRightRail(analysis);
        float gridW = cols * innerCardWidth + Math.max(0, cols - 1) * innerCardGap;
        float gridH = rows * innerCardHeight + Math.max(0, rows - 1) * innerRowGap;
        float bayNeed = Math.max(
            CycleChamberGeometry.leftRailRequiredHeight(analysis),
            CycleChamberGeometry.bayRequiredHeight(analysis.rightPorts())
        );
        float bodyH = Math.max(
            CycleChamberGeometry.topCardMargin + gridH + CycleChamberGeometry.bottomCardMargin,
            bayNeed + 28.0f
        );
        float returnBusH = Math.max(
            CycleChamberGeometry.returnBusMinHeight,
            analysis.returnTrackCount() * innerReturnTrackPitch + 20.0f
        );
        float width = Math.max(cycleCollapsedWidth, leftRail + gridW + rightRail);
        float height = innerTopBar + bodyH + returnBusH + 4.0f;
        return new NodeSize(width, height, true);
    }

    static float expandedLeftRail(CycleTopologyModel.Analysis analysis) {
        boolean hasLeft = !CycleChamberGeometry.feedPortsOf(analysis).isEmpty()
                || !CycleChamberGeometry.catalystPortsOf(analysis).isEmpty();
        return hasLeft ? (innerPadding + innerBoundaryRail) : innerPadding;
    }

    static float expandedRightRail(CycleTopologyModel.Analysis analysis) {
        return analysis.rightPorts().isEmpty() ? innerPadding : (innerPadding + innerBoundaryRail);
    }

    static int stepTypeOrdinal(PlanStep step) {
        return switch (step) {
            case AcquireStep ignored -> 0;
            case LinePullStep ignored -> 1;
            case ProvisionMachineStep ignored -> 2;
            case SetupLineStep ignored -> 3;
            case CraftStep ignored -> 4;
            case ConvertStep ignored -> 5;
            case CycleLoopStep ignored -> 6;
        };
    }

    static int compareSteps(PlanStep a, PlanStep b) {
        int byType = Integer.compare(stepTypeOrdinal(a), stepTypeOrdinal(b));
        return byType != 0 ? byType : a.stepId().compareTo(b.stepId());
    }

    @Nullable
    static Namespace systemIdOf(PlanStep step) {
        return switch (step) {
            case CraftStep craft -> craft.recipeKey().systemId();
            case ConvertStep convert -> convert.conversionRecipeKey().systemId();
            case SetupLineStep setup -> setup.systemId();
            case CycleLoopStep loop -> dominantLoopSystemId(loop);
            case AcquireStep ignored -> null;
            case LinePullStep ignored -> null;
            case ProvisionMachineStep ignored -> null;
        };
    }

    private static @Nullable Namespace dominantLoopSystemId(CycleLoopStep loop) {
        TreeMap<Namespace, Integer> counts = new TreeMap<>(Comparator.comparing(Namespace::toString));
        for (CraftStep template : loop.singleIterationTemplate()) {
            counts.merge(template.recipeKey().systemId(), 1, Integer::sum);
        }
        Namespace best = null;
        int bestCount = -1;
        for (var entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        return best;
    }

    @Nullable
    static MachineEntry primaryMachineOf(PlanStep step) {
        return switch (step) {
            case CraftStep craft -> craft.chosenMachine().orElse(null);
            case ProvisionMachineStep provision -> provision.machine();
            case SetupLineStep setup -> setup.primaryMachine();
            case AcquireStep ignored -> null;
            case LinePullStep ignored -> null;
            case ConvertStep ignored -> null;
            case CycleLoopStep ignored -> null;
        };
    }

}
