package dev.vfyjxf.cirrus.ui.workbench.layout;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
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
import dev.vfyjxf.cirrus.api.ui.card.CardBodyLayoutProvider;
import dev.vfyjxf.cirrus.api.ui.card.CardLodTier;
import dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.api.ui.card.SwissBentoBodyLayout;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

final class LayoutGeometry {

    static final float layerGap = 86.0f;
    static final float maxLayerGap = 280.0f;
    static final float nodeGap = 24.0f;
    static final float rowGap = 72.0f;
    static final float colGap = 24.0f;

    static final float acquireWidth = 148.0f;
    static final float acquireHeight = 46.0f;
    static final float craftMinWidth = SwissBentoBodyLayout.minCardWidth;
    static final float craftMaxWidth = SwissBentoBodyLayout.maxCardWidth;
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
        StepCardContext cardCtx = buildSizingContext(craft, recipe, graph);
        StepCardRegistry.ComposedCard composed = StepCardRegistry.instance().compose(cardCtx);
        CardBodyLayoutProvider.BodyMetrics body = composed.bodyMetrics();

        boolean hasValues = !cardCtx.values().isEmpty();
        boolean hasExtensions = composed.hasExtensions();

        float computedWidth = 2.0f + SwissBentoBodyLayout.spineWidth + body.preferredWidth();
        if (hasValues) {
            computedWidth = Math.max(computedWidth, 168.0f);
        }
        float width = Math.max(craftMinWidth, Math.min(craftMaxWidth, computedWidth));

        float upperH = SwissBentoBodyLayout.headerHeight + 1.0f + body.bodyHeight();
        float valueH = hasValues ? SwissBentoBodyLayout.valueBandHeight : 0.0f;
        float extH = hasExtensions ? SwissBentoBodyLayout.extensionRailHeight : 0.0f;
        float height = 3.0f + upperH + valueH + extH;
        return new NodeSize(width, height, false);
    }

    private static StepCardContext buildSizingContext(
        CraftStep craft,
        @Nullable CompiledRecipe recipe,
        @Nullable CompiledRecipeGraph graph
    ) {
        long batches = Math.max(1L, craft.batches());
        List<StepCardContext.ResourceEntry> inputs = new ArrayList<>();
        List<StepCardContext.ResourceEntry> outputs = new ArrayList<>();
        List<StackKey> catalysts = new ArrayList<>();
        List<StepCardContext.ValueMetric> values = new ArrayList<>();

        if (recipe != null) {
            for (InputSlot slot : recipe.inputs()) {
                var binding = craft.slotBindings().get(slot.slotIndex());
                StackKey key = binding != null
                        ? binding.chosenResource()
                        : (slot.candidates().isEmpty() ? null : slot.candidates().get(0));
                if (key != null) {
                    inputs.add(new StepCardContext.ResourceEntry(key, slot.amountPerBatch() * batches, slot.amountPerBatch(), null, false));
                }
            }
            for (OutputSlot slot : recipe.outputs()) {
                outputs.add(new StepCardContext.ResourceEntry(slot.resource(), slot.amountPerBatch() * batches, slot.amountPerBatch(), null, false));
            }
            for (StackKey cat : craft.catalystBindings().values()) {
                if (cat != null && !catalysts.contains(cat)) {
                    catalysts.add(cat);
                }
            }
            recipe.recipeValues().forEach((id, amount) -> {
                if (amount != null && Double.isFinite(amount) && amount > 0.0) {
                    long perBatch = Math.max(1L, Math.round(amount));
                    values.add(new StepCardContext.ValueMetric(id, perBatch * batches, perBatch));
                }
            });
        } else {
            for (var binding : craft.slotBindings().values()) {
                if (binding != null && binding.chosenResource() != null) {
                    inputs.add(new StepCardContext.ResourceEntry(binding.chosenResource(), batches, 1L, null, false));
                }
            }
        }
        double sec = craft.stepCost().humanActiveSeconds() + craft.stepCost().passiveWaitSeconds();
        if (sec > 0.05) {
            Namespace timeId = Namespace.parse("calculator_cirrus:time");
            boolean hasTime = values.stream().anyMatch(v -> timeId.equals(v.typeId()));
            if (!hasTime) {
                long ticks = Math.max(1L, Math.round(sec * 20.0));
                values.add(0, new StepCardContext.ValueMetric(timeId, ticks, Math.max(1L, ticks / batches)));
            }
        }
        MachineEntry machine = craft.chosenMachine().orElse(null);
        List<MachineEntry> compat = recipe == null ? List.of() : recipe.machineRequirement().compatibleMachines();
        if (machine == null && !compat.isEmpty()) {
            machine = compat.get(0);
        }
        return new StepCardContext(
            craft,
            recipe,
            graph,
            inputs,
            outputs,
            catalysts,
            values,
            machine,
            compat,
            false,
            recipe == null ? RecipeAdvisory.none : recipe.advisory(),
            batches,
            CardLodTier.standard,
            CardSurfaceMode.dagCardRail,
            true
        );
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
