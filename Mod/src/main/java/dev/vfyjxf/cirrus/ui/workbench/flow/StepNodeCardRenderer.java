package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.paint.WorkbenchCountBadge;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLodLevel;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeGaugeRenderer;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Draws the seven plan-step card anatomies at the three semantic zoom levels.
 */
public final class StepNodeCardRenderer {

    public static final int lod0Icon = 24;
    public static final int headerHeight = 14;
    public static final int slotLarge = 20;
    public static final int slotSmall = 18;
    public static final int machineIcon = 10;
    public static final int textInset = 7;

    private static final String keyHandCraft = "cirrus.ui.workbench.flow.node.hand_craft";
    private static final String keyAuto = "cirrus.ui.workbench.flow.node.auto";
    private static final String keyByproducts = "cirrus.ui.workbench.flow.node.byproducts";
    private static final String keyCraftedFirst = "cirrus.ui.workbench.flow.node.crafted_first";
    private static final String keyPlayerPrepared = "cirrus.ui.workbench.flow.node.player_prepared";
    private static final String keySetupLine = "cirrus.ui.workbench.flow.node.setup_line";
    private static final String keyLinePull = "cirrus.ui.workbench.flow.node.line_pull";
    private static final String keyReversible = "cirrus.ui.workbench.flow.node.reversible_pack";
    private static final String keyIterations = "cirrus.ui.workbench.flow.node.iterations";
    private static final String keyWorkingSeed = "cirrus.ui.workbench.flow.node.working_seed";
    private static final String keyNetDelta = "cirrus.ui.workbench.flow.node.net_delta";
    private static final String keyDeclareOwned = "cirrus.ui.workbench.action.declare_owned";

    private StepNodeCardRenderer() {}

    public record InputAmount(ComponentStackKey resource, long amount) {}

    public record ProjectionContextEntry(String label, String value) {}

    public record ValueTelemetry(Namespace typeId, long totalAmount, long perBatchAmount) {}

    public record CardScrollOffsets(float inputScrollY, float outputScrollY, float valueScrollX) {
        public static final CardScrollOffsets zero = new CardScrollOffsets(0.0f, 0.0f, 0.0f);
    }

    public record CardScrollRegions(
        DagHitTester.RectF inputBox,
        float inputMaxScroll,
        DagHitTester.RectF outputBox,
        float outputMaxScroll,
        DagHitTester.RectF valueBox,
        float valueMaxScroll
    ) {
        public static final CardScrollRegions none = new CardScrollRegions(
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f,
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f,
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f
        );
    }

    public record StepVisuals(
        @Nullable ComponentStackKey primaryOutput,
        List<ComponentStackKey> outputs,
        List<ComponentStackKey> inputs,
        List<InputAmount> inputAmounts,
        List<ComponentStackKey> catalysts,
        List<ValueTelemetry> recipeValues,
        @Nullable RecipeAdvisory advisory,
        @Nullable MachineEntry machine,
        boolean auto,
        boolean hardPinned,
        long batchCount,
        long count,
        long outputAmount,
        @Nullable AcquisitionKind acquisitionKind,
        @Nullable Namespace systemId,
        @Nullable String lineId,
        long iterations,
        Map<ComponentStackKey, Long> workingSeed,
        Map<ComponentStackKey, Long> netDelta,
        List<InputAmount> outputAmounts,
        List<ProjectionContextEntry> projectionContexts
    ) {

        public StepVisuals {
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            inputAmounts = inputAmounts == null ? List.of() : List.copyOf(inputAmounts);
            catalysts = catalysts == null ? List.of() : List.copyOf(catalysts);
            recipeValues = recipeValues == null ? List.of() : List.copyOf(recipeValues);
            workingSeed = workingSeed == null ? Map.of() : Map.copyOf(workingSeed);
            netDelta = netDelta == null ? Map.of() : Map.copyOf(netDelta);
            outputAmounts = outputAmounts == null ? List.of() : List.copyOf(outputAmounts);
            projectionContexts = projectionContexts == null ? List.of() : List.copyOf(projectionContexts);
        }

        public static StepVisuals empty() {
            return new StepVisuals(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                false,
                false,
                0L,
                0L,
                0L,
                null,
                null,
                null,
                0L,
                Map.of(),
                Map.of(),
                List.of(),
                List.of()
            );
        }

        public int secondaryOutputs() {
            return Math.max(0, outputs.size() - 1);
        }
    }

    public record Hotspots(DagHitTester.@Nullable RectF expandButton, DagHitTester.@Nullable RectF declareOwnedButton) {

        public static final Hotspots none = new Hotspots(null, null);
    }

    public record CardState(
        boolean hovered,
        boolean selected,
        boolean dimmed,
        boolean tracedUpstream,
        boolean tracedDownstream
    ) {

        public static final CardState idle = new CardState(false, false, false, false, false);
    }

    public static StepVisuals resolve(
        PlanStep step,
        @Nullable CompiledRecipeGraph graph,
        @Nullable ComponentStackKey inferredOutput,
        boolean hardPinned
    ) {
        if (step == null) {
            return StepVisuals.empty();
        }
        RecipeAdvisory advisory = RecipeAdvisory.none;
        List<ComponentStackKey> inputs = new ArrayList<>();
        List<InputAmount> inputAmounts = new ArrayList<>();
        List<ComponentStackKey> outputs = new ArrayList<>();
        List<InputAmount> outputAmounts = new ArrayList<>();
        List<ProjectionContextEntry> projectionContexts = new ArrayList<>();
        List<ComponentStackKey> catalysts = new ArrayList<>();
        List<ValueTelemetry> recipeValues = new ArrayList<>();
        MachineEntry machine = null;
        long batches = 0L;
        long outputAmount = countOf(step);
        switch (step) {
            case AcquireStep acquire -> outputs.add(acquire.resource());
            case LinePullStep pull -> outputs.add(pull.resource());
            case SetupLineStep setup -> {
                machine = setup.primaryMachine().isEmpty() ? null : setup.primaryMachine();
                outputs.add(setup.targetOutput());
            }
            case ProvisionMachineStep provision -> {
                machine = provision.machine().isEmpty() ? null : provision.machine();
                provision.machine().contentKey().ifPresent(outputs::add);
            }
            case CraftStep craft -> {
                batches = craft.batches();
                machine = craft.chosenMachine().filter(m -> !m.isEmpty()).orElse(null);
                for (ComponentStackKey catalyst : craft.catalystBindings().values()) {
                    if (catalyst != null && !catalysts.contains(catalyst)) {
                        catalysts.add(catalyst);
                    }
                }
                CompiledRecipe recipe = recipeOf(graph, craft.recipeKey());
                if (recipe != null) {
                    advisory = recipe.advisory();
                    if (machine == null && !recipe.machineRequirement().compatibleMachines().isEmpty()) {
                        MachineEntry first = recipe.machineRequirement().compatibleMachines().get(0);
                        if (!first.isEmpty()) {
                            machine = first;
                        }
                    }
                    collectInputs(craft.slotBindings(), recipe.inputs(), batches, inputs, inputAmounts);
                    collectRecipeValues(recipe.recipeValues(), batches, recipeValues);
                    collectOutputs(recipe.outputs(), batches, outputs, outputAmounts);
                    if (!recipe.outputs().isEmpty()) {
                        outputAmount = safeMul(recipe.outputs().get(0).amountPerBatch(), Math.max(1L, batches));
                    }
                    for (CatalystSlot slot : recipe.catalysts()) {
                        if (!slot.candidates().isEmpty() && !catalysts.contains(slot.candidates().get(0))) {
                            catalysts.add(slot.candidates().get(0));
                        }
                    }
                } else {
                    outputAmount = batches;
                }
            }
            case ConvertStep convert -> {
                batches = convert.batches();
                CompiledRecipe recipe = recipeOf(graph, convert.conversionRecipeKey());
                if (recipe != null) {
                    advisory = recipe.advisory();
                    collectInputs(convert.slotBindings(), recipe.inputs(), batches, inputs, inputAmounts);
                    collectRecipeValues(recipe.recipeValues(), batches, recipeValues);
                    collectOutputs(recipe.outputs(), batches, outputs, outputAmounts);
                    if (!recipe.outputs().isEmpty()) {
                        outputAmount = safeMul(recipe.outputs().get(0).amountPerBatch(), Math.max(1L, batches));
                    }
                } else {
                    outputAmount = batches;
                }
            }
            case CycleLoopStep loop -> {
                batches = loop.iterations();
                for (Map.Entry<ComponentStackKey, Long> seed : loop.workingSeedAmounts().entrySet()) {
                    inputs.add(seed.getKey());
                    inputAmounts.add(new InputAmount(seed.getKey(), seed.getValue()));
                }
                for (Map.Entry<ComponentStackKey, Long> delta : loop.netDeltaPerIteration().entrySet()) {
                    if (!outputs.contains(delta.getKey())) {
                        outputs.add(delta.getKey());
                    }
                    if (outputAmount <= loop.iterations()) {
                        outputAmount = safeMul(delta.getValue(), Math.max(1L, loop.iterations()));
                    }
                }
            }
        }
        ComponentStackKey primary = outputs.isEmpty() ? inferredOutput : outputs.get(0);
        normalizeAndSortRecipeValues(recipeValues, step, batches);
        return new StepVisuals(
            primary,
            outputs,
            inputs,
            inputAmounts,
            catalysts,
            recipeValues,
            advisory,
            machine,
            step instanceof CraftStep craft && craft.executedByAutomation(),
            hardPinned,
            batches,
            countOf(step),
            outputAmount,
            step instanceof AcquireStep acquire ? acquire.acquisitionKind() : null,
            step instanceof SetupLineStep setup ? setup.systemId() : systemOf(step),
            step instanceof LinePullStep pull ? pull.lineId() : null,
            step instanceof CycleLoopStep loop ? loop.iterations() : 0L,
            step instanceof CycleLoopStep loop ? loop.workingSeedAmounts() : Map.of(),
            step instanceof CycleLoopStep loop ? loop.netDeltaPerIteration() : Map.of(),
            outputAmounts,
            projectionContexts
        );
    }

    private static void collectRecipeValues(Map<Namespace, Double> rawValues, long batches, List<ValueTelemetry> out) {
        if (rawValues == null || rawValues.isEmpty()) {
            return;
        }
        long safeBatches = Math.max(1L, batches);
        for (Map.Entry<Namespace, Double> entry : rawValues.entrySet()) {
            Double raw = entry.getValue();
            if (raw == null || !Double.isFinite(raw) || raw <= 0.0) {
                continue;
            }
            long perBatch = Math.max(1L, Math.round(raw));
            out.add(new ValueTelemetry(entry.getKey(), safeMul(perBatch, safeBatches), perBatch));
        }
    }

    private static final Namespace timeValueTypeId = Namespace.parse("calculator_cirrus:time");

    private static boolean isTimeValueType(Namespace id) {
        if (id == null) {
            return false;
        }
        String lower = id.toString().toLowerCase(Locale.ROOT);
        return lower.equals("calculator_cirrus:time")
                || lower.equals("minecraft:time")
                || lower.endsWith(":time")
                || lower.endsWith(":ticks")
                || lower.contains("duration");
    }

    private static void normalizeAndSortRecipeValues(List<ValueTelemetry> values, PlanStep step, long batches) {
        boolean hasTime = false;
        for (ValueTelemetry vt : values) {
            if (isTimeValueType(vt.typeId())) {
                hasTime = true;
                break;
            }
        }
        if (!hasTime) {
            double totalSec = step.stepCost().humanActiveSeconds() + step.stepCost().passiveWaitSeconds();
            if (totalSec > 0.05) {
                long totalTicks = Math.max(1L, Math.round(totalSec * 20.0));
                long perBatch = Math.max(1L, Math.round(totalTicks / (double) Math.max(1L, batches)));
                values.add(0, new ValueTelemetry(timeValueTypeId, totalTicks, perBatch));
            }
        }
        if (values.size() > 1) {
            List<ValueTelemetry> timeEntries = new ArrayList<>();
            List<ValueTelemetry> otherEntries = new ArrayList<>();
            for (ValueTelemetry vt : values) {
                if (isTimeValueType(vt.typeId())) {
                    timeEntries.add(vt);
                } else {
                    otherEntries.add(vt);
                }
            }
            values.clear();
            values.addAll(timeEntries);
            values.addAll(otherEntries);
        }
    }

    private static void collectOutputs(
        List<OutputSlot> slots,
        long batches,
        List<ComponentStackKey> outputs,
        List<InputAmount> outputAmounts
    ) {
        long safeBatches = Math.max(1L, batches);
        for (OutputSlot slot : slots) {
            ComponentStackKey res = slot.resource();
            if (res == null) {
                continue;
            }
            long total = safeMul(slot.amountPerBatch(), safeBatches);
            int existing = outputs.indexOf(res);
            if (existing < 0) {
                outputs.add(res);
                outputAmounts.add(new InputAmount(res, total));
            } else {
                InputAmount prev = outputAmounts.get(existing);
                outputAmounts.set(existing, new InputAmount(res, safeAdd(prev.amount(), total)));
            }
        }
    }

    private static void collectInputs(
        Map<Integer, SlotBinding> bindings,
        List<InputSlot> slots,
        long batches,
        List<ComponentStackKey> inputs,
        List<InputAmount> inputAmounts
    ) {
        long safeBatches = Math.max(1L, batches);
        for (InputSlot slot : slots) {
            ComponentStackKey chosen = resolveInput(bindings, slot);
            if (chosen == null) {
                continue;
            }
            long total = safeMul(slot.amountPerBatch(), safeBatches);
            int existing = inputs.indexOf(chosen);
            if (existing < 0) {
                inputs.add(chosen);
                inputAmounts.add(new InputAmount(chosen, total));
            } else {
                InputAmount prev = inputAmounts.get(existing);
                inputAmounts.set(existing, new InputAmount(chosen, safeAdd(prev.amount(), total)));
            }
        }
    }

    private static long safeMul(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static long safeAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    public static Hotspots draw(
        SceneCanvas canvas,
        DagNodeBox node,
        DagLodLevel lod,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        WorkbenchThemeMode theme,
        float alpha
    ) {
        return draw(canvas, node, lod, state, visuals, resolver, palette, theme, alpha, CardScrollOffsets.zero);
    }

    public static Hotspots draw(
        SceneCanvas canvas,
        DagNodeBox node,
        DagLodLevel lod,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        WorkbenchThemeMode theme,
        float alpha,
        @Nullable CardScrollOffsets scroll
    ) {
        if (canvas == null || node == null || palette == null) {
            return Hotspots.none;
        }
        DagLodLevel level = lod == null ? DagLodLevel.blueprint : lod;
        StepVisuals data = visuals == null ? StepVisuals.empty() : visuals;
        CardState visual = state == null ? CardState.idle : state;
        CardScrollOffsets scrollOffsets = scroll == null ? CardScrollOffsets.zero : scroll;
        float dim = visual.dimmed() ? 0.30f : 1.0f;
        float fade = clampAlpha(alpha) * dim;
        CirrusPalette.StepTint tint = palette.stepTint(node.step());
        WorkbenchThemeMode themeMode = theme == null ? WorkbenchThemeMode.defaultMode() : theme;
        if (level == DagLodLevel.macro) {
            drawMacro(canvas, node, visual, data, resolver, palette, tint, fade);
        } else {
            drawCard(canvas, node, visual, data, resolver, palette, tint, themeMode, fade, level, scrollOffsets);
        }
        return new Hotspots(
            node.step() instanceof CycleLoopStep ? expandButton(node) : null,
            node.step() instanceof ProvisionMachineStep ? declareOwnedButton(node) : null
        );
    }

    public static DagHitTester.RectF expandButton(DagNodeBox node) {
        return new DagHitTester.RectF(node.maxX() - 16.0f, node.y() + 2.0f, 12.0f, 11.0f);
    }

    public static DagHitTester.RectF declareOwnedButton(DagNodeBox node) {
        return new DagHitTester.RectF(
            node.x() + 7.0f,
            node.maxY() - 18.0f,
            Math.max(48.0f, node.width() - 14.0f),
            14.0f
        );
    }

    private static void drawMacro(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        float fade
    ) {
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(1, Math.round(node.width()));
        int height = Math.max(1, Math.round(node.height()));
        OreUiPaint.raisedCardWithAlpha(canvas, x, y, width, height, palette, state.hovered(), state.selected(), fade);
        StepKind frameKind = StepKind.of(node.step());
        int semanticBorder = withAlpha(
            (state.hovered() || state.selected()) ? tint.borderSelected() : tint.borderIdle(),
            fade * (state.hovered() || state.selected() ? 0.95f : 0.72f)
        );
        if (frameKind == StepKind.provision) {
            drawDashedFrame(canvas, x, y, width, height, semanticBorder);
        } else {
            canvas.strokeRect(x, y, width, height, semanticBorder, 1);
            if (frameKind == StepKind.setup || frameKind == StepKind.linePull) {
                int railColor = withAlpha(tint.accent(), fade * 0.65f);
                canvas.fill(x + 2, y + 1, Math.max(0, width - 4), 1, railColor);
                canvas.fill(x + 2, y + height - 2, Math.max(0, width - 4), 1, railColor);
            }
        }
        drawAdvisoryBorder(canvas, visuals, palette, x, y, width, height, fade);
        if (state.tracedUpstream() || state.tracedDownstream()) {
            int color = state.tracedUpstream() ? palette.edgeUpstreamTrace() : palette.edgeDownstreamTrace();
            canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(color, fade), 1);
        }

        int pad = 6;
        int slotDim = Math.min(34, Math.max(22, height - pad * 2));
        int slotX = x + pad;
        int slotY = y + Math.max(pad, (height - slotDim) / 2);
        ComponentStackKey iconRes = DagRichTooltips.primaryIconOf(node.step(), visuals);
        long amount = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
        if (amount <= 0L) {
            amount = visuals.batchCount();
        }
        OreUiPaint.slot(canvas, slotX, slotY, slotDim, palette);
        int iconDim = Math.max(16, slotDim - 4);
        drawResource(
            canvas,
            iconRes,
            resolver,
            palette,
            slotX + (slotDim - iconDim) / 2,
            slotY + (slotDim - iconDim) / 2,
            iconDim
        );

        int infoX = slotX + slotDim + 7;
        int infoW = Math.max(16, x + width - infoX - pad);
        if (infoW < 22) {
            if (amount > 1L) {
                drawBadge(canvas, amount, x + width - 3, y + height - 12, palette, fade, true);
            }
            return;
        }

        int topRowY = y + pad + 1;
        DagLocatorRulerWidget
                .drawStepKindGlyph(canvas, node.step(), infoX, topRowY + 1, withAlpha(tint.accent(), fade));
        double work = node.step().stepCost().humanActiveSeconds();
        double wait = node.step().stepCost().passiveWaitSeconds();
        double totalSec = work + wait;
        String durText = totalSec > 0.05 ? WorkbenchFormatters.formatSeconds(totalSec) : "";
        int durW = durText.isEmpty() ? 0 : ChromeText.width(canvas, Component.literal(durText)) + 4;
        if (!durText.isEmpty() && infoW >= 46) {
            ChromeText.drawRight(
                canvas,
                Component.literal(durText),
                x + width - pad,
                topRowY + 1,
                withAlpha(work >= wait ? palette.costH() : palette.costP(), fade)
            );
        }
        String countText = amount > 0L
                ? "\u00d7" + WorkbenchFormatters.formatAmount(amount)
                : DagRichTooltips.kindTag(node.step()).getString();
        Component countComp = Component.literal(countText);
        int countMaxW = Math.max(12, infoW - 12 - durW);
        ChromeText.draw(
            canvas,
            ChromeText.fit(canvas, countComp, countMaxW),
            infoX + 12,
            topRowY + 1,
            withAlpha(palette.textPrimary(), fade)
        );

        Component title = iconRes != null
                ? nameOf(iconRes, resolver)
                : node.step() instanceof ProvisionMachineStep prov
                        ? machineNameOf(prov.machine(), resolver)
                        : Component.literal(CoPilotPaint.humanizeId(node.stepId()));
        int midY = y + Math.max(topRowY - y + 13, height / 2 - 2);
        ChromeText.draw(
            canvas,
            Component.literal(ellipsize(canvas.font(), title.getString(), infoW)),
            infoX,
            midY,
            withAlpha(palette.textPrimary(), fade)
        );

        if (height >= 48) {
            int botY = y + height - pad - 9;
            String sub = visuals.machine() != null && !visuals.machine().isEmpty()
                    ? machineNameOf(visuals.machine(), resolver).getString()
                    : visuals.inputs().isEmpty()
                            ? DagRichTooltips.kindTag(node.step()).getString()
                            : visuals.inputs().size() + " in";
            ChromeText.draw(
                canvas,
                Component.literal(ellipsize(canvas.font(), sub, infoW)),
                infoX,
                botY,
                withAlpha(palette.textSecondary(), fade)
            );
        }
    }

    private static void drawCard(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        WorkbenchThemeMode theme,
        float fade,
        DagLodLevel level,
        CardScrollOffsets scroll
    ) {
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(1, Math.round(node.width()));
        int height = Math.max(1, Math.round(node.height()));
        OreUiPaint.raisedCardWithAlpha(canvas, x, y, width, height, palette, state.hovered(), state.selected(), fade);
        drawAdvisoryBorder(canvas, visuals, palette, x, y, width, height, fade);
        if (state.tracedUpstream() || state.tracedDownstream()) {
            int color = state.tracedUpstream() ? palette.edgeUpstreamTrace() : palette.edgeDownstreamTrace();
            canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(color, fade), 1);
        }

        int inset = (state.selected() && OreUiPaint.isDark(palette)) ? 2 : 1;
        int innerW = Math.max(0, width - inset * 2);
        int headerY = y + inset;
        drawBand(canvas, x + inset, headerY, innerW, headerHeight, palette, fade, true);

        StepKind kind = StepKind.of(node.step());
        drawHeaderContent(canvas, node, kind, visuals, resolver, palette, tint, x + inset, headerY, innerW, fade);

        int bodyTop = headerY + headerHeight + 2;
        int capBottom = y + height - 3;
        switch (kind) {
            case acquire -> drawAcquireCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                x,
                bodyTop,
                width,
                capBottom - bodyTop,
                fade
            );
            case craft -> drawCraftCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                theme,
                x,
                bodyTop,
                width,
                capBottom,
                inset,
                fade,
                scroll
            );
            case convert -> drawConvertCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                x,
                bodyTop,
                width,
                capBottom,
                inset,
                fade
            );
            case cycleLoop -> drawCycleCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                x,
                bodyTop,
                width,
                capBottom,
                inset,
                fade
            );
            case provision ->
                drawProvisionCard(canvas, node, visuals, resolver, palette, tint, x, bodyTop, width, capBottom, fade);
            case setup -> drawSetupCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                x,
                bodyTop,
                width,
                capBottom,
                inset,
                fade
            );
            case linePull -> drawLinePullCard(
                canvas,
                node,
                visuals,
                resolver,
                palette,
                tint,
                x,
                bodyTop,
                width,
                capBottom - bodyTop,
                fade
            );
        }
        if (level == DagLodLevel.microRecipe) {
            canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(tint.borderSelected(), fade), 1);
        }
    }

    private static void drawBand(
        SceneCanvas canvas,
        int x,
        int y,
        int width,
        int height,
        CirrusPalette palette,
        float fade,
        boolean header
    ) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (header) {
            canvas.fill(x, y, width, height, withAlpha(OreUiPaint.cardFooter(palette), fade));
            canvas.fill(x, y + height, width, 1, withAlpha(OreUiPaint.cardDivider(palette), fade));
        } else {
            canvas.fill(x, y, width, 1, withAlpha(OreUiPaint.cardDivider(palette), fade));
            if (height > 1) {
                canvas.fill(x, y + 1, width, height - 1, withAlpha(OreUiPaint.cardFooter(palette), fade));
            }
        }
    }

    private static void drawHeaderContent(
        SceneCanvas canvas,
        DagNodeBox node,
        StepKind kind,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int y,
        int width,
        float fade
    ) {
        int textY = ChromeText.centeredY(y, headerHeight, canvas);
        Component kindLabel = kindLabel(kind);
        int leftX = x + 5;
        canvas.drawString(kindLabel, leftX, textY, withAlpha(tint.accent(), fade), false);
        int afterKind = leftX + canvas.font().width(kindLabel) + 4;
        if (visuals.hardPinned()) {
            ChromeButtons.lock(canvas, afterKind, y + 3, 7, withAlpha(palette.ruleHardPin(), fade));
            afterKind += 10;
        }
        int rightEdge = x + width - 5;
        int rightMaxW = Math.max(8, rightEdge - afterKind);
        switch (kind) {
            case acquire -> {
                Component source = acquireLabel(visuals.acquisitionKind());
                String fitted = ellipsize(canvas.font(), source.getString(), rightMaxW);
                canvas.drawString(
                    Component.literal(fitted),
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(acquireColor(visuals.acquisitionKind(), palette), fade),
                    false
                );
            }
            case craft -> {
                int cursorRight = rightEdge;
                if (visuals.auto()) {
                    Component autoLabel = Component.translatable(keyAuto);
                    int pillW = canvas.font().width(autoLabel) + 6;
                    int pillX = cursorRight - pillW;
                    canvas.fill(pillX, y + 2, pillW, headerHeight - 4, withAlpha(palette.costS(), fade * 0.24f));
                    canvas.strokeRect(
                        pillX,
                        y + 2,
                        pillW,
                        headerHeight - 4,
                        withAlpha(palette.costS(), fade * 0.70f),
                        1
                    );
                    canvas.drawString(
                        autoLabel,
                        pillX + 3,
                        ChromeText.centeredY(y + 2, headerHeight - 4, canvas),
                        withAlpha(palette.costS(), fade),
                        false
                    );
                    cursorRight = pillX - 4;
                }
                int machineMaxW = Math.max(8, cursorRight - afterKind - 13);
                Component machine = visuals.machine() == null || visuals.machine().isEmpty()
                        ? Component.translatable(keyHandCraft)
                        : machineNameOf(visuals.machine(), resolver);
                String fitted = ellipsize(canvas.font(), machine.getString(), machineMaxW);
                int textStartX = cursorRight - canvas.font().width(fitted);
                if (visuals.machine() != null && !visuals.machine().isEmpty() && textStartX - 13 >= afterKind) {
                    drawResource(
                        canvas,
                        visuals.machine().contentKey().orElse(null),
                        resolver,
                        palette,
                        textStartX - 13,
                        y + Math.max(1, (headerHeight - 10) / 2),
                        10
                    );
                }
                canvas.drawString(
                    Component.literal(fitted),
                    textStartX,
                    textY,
                    withAlpha(palette.textSecondary(), fade),
                    false
                );
            }
            case convert -> {
                Component label = Component.translatable(keyReversible);
                String fitted = ellipsize(canvas.font(), label.getString(), rightMaxW);
                canvas.drawString(
                    Component.literal(fitted),
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade),
                    false
                );
            }
            case cycleLoop -> {
                DagHitTester.RectF expand = expandButton(node);
                int bx = Math.round(expand.x());
                int by = Math.round(expand.y());
                int bw = Math.round(expand.width());
                int bh = Math.round(expand.height());
                canvas.fill(bx, by, bw, bh, withAlpha(palette.cardSurface(), fade));
                canvas.strokeRect(bx, by, bw, bh, withAlpha(tint.accent(), fade * 0.80f), 1);
                ChromeButtons.plus(canvas, bx + (bw - 5) / 2, by + (bh - 5) / 2, 5, withAlpha(tint.accent(), fade));
                Component rounds = Component.translatable(keyIterations, visuals.iterations());
                int maxW = Math.max(8, bx - 4 - afterKind);
                String fitted = ellipsize(canvas.font(), rounds.getString(), maxW);
                canvas.drawString(
                    Component.literal(fitted),
                    bx - 4 - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade),
                    false
                );
            }
            case provision -> {
                ProvisionMachineStep provision = (ProvisionMachineStep) node.step();
                Component status = provision.craftedByPredecessorSteps()
                        ? Component.translatable(keyCraftedFirst)
                        : Component.translatable(keyPlayerPrepared);
                String fitted = ellipsize(canvas.font(), status.getString(), rightMaxW);
                canvas.drawString(
                    Component.literal(fitted),
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade),
                    false
                );
            }
            case setup -> {
                if (visuals.systemId() != null) {
                    String fitted = ellipsize(
                        canvas.font(),
                        CoPilotPaint.humanizeId(visuals.systemId().toString()),
                        rightMaxW
                    );
                    canvas.drawString(
                        Component.literal(fitted),
                        rightEdge - canvas.font().width(fitted),
                        textY,
                        withAlpha(palette.textSecondary(), fade),
                        false
                    );
                }
            }
            case linePull -> {
                if (visuals.lineId() != null) {
                    String fitted = ellipsize(canvas.font(), CoPilotPaint.humanizeId(visuals.lineId()), rightMaxW);
                    canvas.drawString(
                        Component.literal(fitted),
                        rightEdge - canvas.font().width(fitted),
                        textY,
                        withAlpha(palette.textSecondary(), fade),
                        false
                    );
                }
            }
        }
    }

    private static void drawAcquireCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int bodyHeight,
        float fade
    ) {
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyHeight - slotSmall) / 2);
        drawSlot(canvas, palette, slotX, slotY, slotSmall, fade);
        drawResource(canvas, visuals.primaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotSmall - 2);
        int textX = slotX + slotSmall + 6;
        int textW = Math.max(8, x + width - textInset - textX);
        int row1Y = bodyTop + Math.max(2, (bodyHeight - 20) / 2);
        int row2Y = row1Y + 12;
        Component title = titleOf(node, visuals, resolver);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), title.getString(), textW)),
            textX,
            row1Y,
            withAlpha(palette.textPrimary(), fade),
            false
        );
        Component time = formatStepTime(node);
        int timeW = canvas.font().width(time);
        long amount = Math.max(1L, visuals.count());
        String qty = "×" + WorkbenchFormatters.formatAmount(amount);
        canvas.drawString(qty, textX, row2Y, withAlpha(tint.accent(), fade), false);
        if (textX + canvas.font().width(qty) + 6 + timeW <= x + width - textInset) {
            canvas.drawString(
                time,
                x + width - textInset - timeW,
                row2Y,
                withAlpha(palette.textMuted(), fade),
                false
            );
        }
    }

    public static CardScrollRegions scrollRegions(
        DagNodeBox node,
        StepVisuals visuals,
        Font font
    ) {
        if (node == null || visuals == null || !(node.step() instanceof CraftStep)) {
            return CardScrollRegions.none;
        }
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        int inset = 2;
        int bodyTop = y + inset + 15;
        int capBottom = y + height - inset;

        boolean hasValues = !visuals.recipeValues().isEmpty();
        boolean hasLayer3 = !visuals.projectionContexts().isEmpty()
                || (visuals.advisory() != null && visuals.advisory() != RecipeAdvisory.none);
        int layer3H = hasLayer3 ? 16 : 0;
        int layer2H = hasValues ? 19 : 0;
        int layer3Y = capBottom - layer3H;
        int layer2Y = layer3Y - layer2H;
        int layer1H = Math.max(24, layer2Y - bodyTop);

        int pad = 6;
        int innerLeft = x + pad;
        int innerRight = x + width - pad;
        List<InputAmount> inList = visuals.inputAmounts();
        List<InputAmount> outList = resolvedOutputs(visuals);
        int centerBridgeW = 28;
        int rightWellW = outList.size() <= 1 ? 26 : Math.min(54, Math.max(44, (width - pad * 2 - centerBridgeW) / 3));
        int rightWellX = innerRight - rightWellW;
        int leftWellW = Math.max(24, rightWellX - centerBridgeW - innerLeft - 4);

        DagHitTester.RectF inBox = new DagHitTester.RectF(innerLeft, bodyTop + 2, leftWellW, Math.max(16, layer1H - 4));
        float inMax = computeGridMaxScroll(inList.size(), leftWellW, Math.max(16, layer1H - 4), true);

        DagHitTester.RectF outBox = new DagHitTester.RectF(rightWellX, bodyTop + 2, rightWellW, Math.max(16, layer1H - 4));
        float outMax = outList.size() > 1 ? computeGridMaxScroll(outList.size(), rightWellW, Math.max(16, layer1H - 4), true) : 0.0f;

        DagHitTester.RectF valBox = hasValues
                ? new DagHitTester.RectF(innerLeft, layer2Y + 2, Math.max(8, width - pad * 2), Math.max(10, layer2H - 3))
                : new DagHitTester.RectF(0, 0, 0, 0);
        float valMax = hasValues ? computeValueStripMaxScroll(visuals.recipeValues(), Math.max(8, width - pad * 2), font) : 0.0f;

        return new CardScrollRegions(inBox, inMax, outBox, outMax, valBox, valMax);
    }

    private static List<InputAmount> resolvedOutputs(StepVisuals visuals) {
        if (!visuals.outputAmounts().isEmpty()) {
            return visuals.outputAmounts();
        }
        if (visuals.primaryOutput() != null) {
            return List.of(
                new InputAmount(
                    visuals.primaryOutput(),
                    visuals.outputAmount() > 0L ? visuals.outputAmount() : Math.max(1L, visuals.batchCount())
                )
            );
        }
        return List.of();
    }

    private static float computeGridMaxScroll(int count, int boxW, int boxH, boolean framed) {
        if (count <= 0) {
            return 0.0f;
        }
        int pad = framed ? 3 : 0;
        int innerW = Math.max(18, boxW - pad * 2);
        int innerH = Math.max(18, boxH - pad * 2);
        int cellDim = 18;
        int gap = 2;
        int step = cellDim + gap;
        int colsNoBar = Math.max(1, (innerW + gap) / step);
        int rowsNoBar = (count + colsNoBar - 1) / colsNoBar;
        int contentHNoBar = rowsNoBar * cellDim + Math.max(0, rowsNoBar - 1) * gap;
        if (contentHNoBar <= innerH) {
            return 0.0f;
        }
        int colsWithBar = Math.max(1, (Math.max(18, innerW - 6) + gap) / step);
        int rowsWithBar = (count + colsWithBar - 1) / colsWithBar;
        int contentH = rowsWithBar * cellDim + Math.max(0, rowsWithBar - 1) * gap;
        return Math.max(0.0f, contentH - innerH);
    }

    private static float computeValueStripMaxScroll(
        List<ValueTelemetry> values,
        int maxWidth,
        Font font
    ) {
        if (values == null || values.isEmpty() || font == null) {
            return 0.0f;
        }
        int totalW = 0;
        for (int i = 0; i < values.size(); i++) {
            ValueTelemetry telemetry = values.get(i);
            ValueTypeGaugeRenderer.ValueEntry entry = new ValueTypeGaugeRenderer.ValueEntry(
                telemetry.typeId().toString(),
                telemetry.totalAmount(),
                ValueTypeGaugeRenderer.Direction.neutral,
                1.0f
            );
            if (i > 0) {
                totalW += ValueTypeGaugeRenderer.dagPillGap;
            }
            totalW += ValueTypeGaugeRenderer.measureDagPillWidth(font, entry);
        }
        return Math.max(0.0f, totalW - maxWidth);
    }

    private static void drawCraftCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        WorkbenchThemeMode theme,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        int inset,
        float fade,
        CardScrollOffsets scroll
    ) {
        // Compute which adaptive layers are actually present (zero wasted space when empty!)
        boolean hasValues = !visuals.recipeValues().isEmpty();
        boolean hasLayer2 = hasValues;
        boolean hasLayer3 = !visuals.projectionContexts().isEmpty()
                || (visuals.advisory() != null && visuals.advisory() != RecipeAdvisory.none);

        int layer3H = hasLayer3 ? 16 : 0;
        int layer2H = hasValues ? 19 : 0;
        int layer3Y = capBottom - layer3H;
        int layer2Y = layer3Y - layer2H;
        int layer1H = Math.max(24, layer2Y - bodyTop);

        // ===== LAYER 1: Symmetric ContentType Zone (Framed Scrollable IN Grid <-> Pixel Arrow <-> Output) =====
        int pad = 6;
        int innerLeft = x + pad;
        int innerRight = x + width - pad;
        List<InputAmount> inList = visuals.inputAmounts();
        List<InputAmount> outList = resolvedOutputs(visuals);

        int centerBridgeW = 28;
        int rightWellW = outList.size() <= 1 ? 26 : Math.min(54, Math.max(44, (width - pad * 2 - centerBridgeW) / 3));
        int rightWellX = innerRight - rightWellW;
        int leftWellW = Math.max(24, rightWellX - centerBridgeW - innerLeft - 4);
        int centerBridgeX = innerLeft + leftWellW + 2;

        drawAdaptiveSlotGrid(
            canvas,
            inList,
            resolver,
            palette,
            innerLeft,
            bodyTop + 2,
            leftWellW,
            Math.max(16, layer1H - 4),
            false,
            true,
            scroll.inputScrollY(),
            fade
        );
        drawAdaptiveSlotGrid(
            canvas,
            outList,
            resolver,
            palette,
            rightWellX,
            bodyTop + 2,
            rightWellW,
            Math.max(16, layer1H - 4),
            outList.size() <= 1,
            outList.size() > 1,
            scroll.outputScrollY(),
            fade
        );

        // Center machine anchor + crisp integer-pixel stepped arrow (duration moved to Layer 2 ValueType #1)
        int centerMidX = centerBridgeX + centerBridgeW / 2;
        MachineEntry machine = visuals.machine();
        boolean hasMachine = machine != null && !machine.isEmpty();
        int machineDim = hasMachine ? 12 : 0;
        int arrowH = 9;
        int gapTop = hasMachine ? 3 : 0;
        int catReserve = !visuals.catalysts().isEmpty() ? 6 : 0;
        int usableH = Math.max(arrowH, layer1H - catReserve);
        int totalStackH = machineDim + gapTop + arrowH;
        int stackTopY = bodyTop + Math.max(1, (usableH - totalStackH) / 2);

        if (machine != null && !machine.isEmpty()) {
            drawResource(
                canvas,
                machine.contentKey().orElse(null),
                resolver,
                palette,
                centerMidX - machineDim / 2,
                stackTopY,
                machineDim
            );
        }
        int arrowTopY = stackTopY + machineDim + gapTop;
        drawPixelArrow(canvas, centerMidX, arrowTopY, withAlpha(tint.accent(), fade * 0.94f), palette, fade);
        if (!visuals.catalysts().isEmpty()) {
            int dots = Math.min(3, visuals.catalysts().size());
            int catColor = withAlpha(palette.edgeCatalyst(), fade);
            float startCatX = centerMidX - (dots * 6.0f - 2.0f) * 0.5f;
            float cy = Math.min(layer2Y - 2.5f, bodyTop + layer1H - 2.5f);
            for (int i = 0; i < dots; i++) {
                float cx = startCatX + i * 6.0f + 2.0f;
                canvas.coloredQuad(cx, cy - 2.0f, cx + 2.0f, cy, cx, cy + 2.0f, cx - 2.0f, cy, catColor, catColor, catColor, catColor);
            }
        }

        // ===== LAYER 2: Auto-Collapsing Scrollable ValueType Band (Time always #1) =====
        if (hasLayer2) {
            drawBand(canvas, x + inset, layer2Y, Math.max(0, width - inset * 2), layer2H, palette, fade, false);
            int contentY = layer2Y + 2;
            int contentW = Math.max(8, width - pad * 2);
            drawDagValueStrip(
                canvas,
                visuals.recipeValues(),
                innerLeft,
                contentY,
                contentW,
                Math.min(ValueTypeGaugeRenderer.dagPillHeight, layer2H - 3),
                palette,
                theme,
                scroll.valueScrollX(),
                fade
            );
        }

        // ===== LAYER 3: Auto-Collapsing Projection Context Band =====
        if (hasLayer3) {
            drawBand(canvas, x + inset, layer3Y, Math.max(0, width - inset * 2), layer3H, palette, fade, false);
            drawProjectionContextStrip(
                canvas,
                visuals.projectionContexts(),
                visuals.advisory(),
                palette,
                innerLeft,
                layer3Y + 2,
                Math.max(8, width - pad * 2),
                layer3H - 3,
                fade
            );
        }
    }

    /**
     * Crisp integer-pixel stepped arrow matching Minecraft OreUI pixel art aesthetic (16x9 px).
     */
    private static void drawPixelArrow(
        SceneCanvas canvas,
        int centerX,
        int topY,
        int color,
        CirrusPalette palette,
        float fade
    ) {
        int x0 = centerX - 8;
        int midY = topY + 4;
        int outline = withAlpha(OreUiPaint.outerInk(palette), fade * 0.70f);
        canvas.fill(x0, midY - 1 + 1, 11, 3, outline);
        canvas.fill(x0 + 11, topY + 1, 1, 9, outline);
        canvas.fill(x0 + 12, topY + 2, 1, 7, outline);
        canvas.fill(x0 + 13, topY + 3, 1, 5, outline);
        canvas.fill(x0 + 14, topY + 4, 1, 3, outline);
        canvas.fill(x0 + 15, topY + 5, 1, 1, outline);
        canvas.fill(x0, midY - 1, 11, 3, color);
        canvas.fill(x0 + 11, topY, 1, 9, color);
        canvas.fill(x0 + 12, topY + 1, 1, 7, color);
        canvas.fill(x0 + 13, topY + 2, 1, 5, color);
        canvas.fill(x0 + 14, topY + 3, 1, 3, color);
        canvas.fill(x0 + 15, topY + 4, 1, 1, color);
    }

    private static void drawAdaptiveSlotGrid(
        SceneCanvas canvas,
        List<InputAmount> entries,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        boolean centerSingle,
        boolean drawFrame,
        float scrollY,
        float fade
    ) {
        if (entries == null || entries.isEmpty() || width < 14 || height < 14) {
            return;
        }
        if (drawFrame) {
            canvas.fill(x, y, width, height, withAlpha(palette.recessedSurface(), fade * 0.86f));
            canvas.strokeRect(x, y, width, height, withAlpha(palette.hairlineBorder(), fade * 0.85f), 1);
        }
        int pad = drawFrame ? 3 : 0;
        int innerX = x + pad;
        int innerY = y + pad;
        int innerW = Math.max(18, width - pad * 2);
        int innerH = Math.max(18, height - pad * 2);

        int cellDim = 18;
        int gap = 2;
        int step = cellDim + gap;

        int cols = Math.max(1, (innerW + gap) / step);
        int rows = (entries.size() + cols - 1) / cols;
        int contentH = rows * cellDim + Math.max(0, rows - 1) * gap;
        boolean scrollable = drawFrame && contentH > innerH;
        int barW = 4;
        int barGap = 2;
        if (scrollable) {
            cols = Math.max(1, (Math.max(18, innerW - barW - barGap) + gap) / step);
            rows = (entries.size() + cols - 1) / cols;
            contentH = rows * cellDim + Math.max(0, rows - 1) * gap;
        }
        int maxScroll = Math.max(0, contentH - innerH);
        float clampedScroll = Math.max(0.0f, Math.min(maxScroll, scrollY));
        int scrollPx = Math.round(clampedScroll);
        int contentW = scrollable ? Math.max(18, innerW - barW - barGap) : innerW;
        int finalCols = cols;
        int finalStartY = scrollable ? innerY - scrollPx : innerY + Math.max(0, (innerH - contentH) / 2);

        Runnable renderItems = () -> {
            for (int i = 0; i < entries.size(); i++) {
                int row = i / finalCols;
                int col = i % finalCols;
                int sy = finalStartY + row * step;
                if (sy + cellDim < innerY - 2 || sy > innerY + innerH + 2) {
                    continue;
                }
                int sx;
                if (centerSingle && entries.size() == 1) {
                    sx = innerX + Math.max(0, (contentW - cellDim) / 2);
                } else {
                    sx = innerX + col * step;
                }
                InputAmount item = entries.get(i);
                drawResource(canvas, item.resource(), resolver, palette, sx + 1, sy + 1, cellDim - 2);
                OreUiSlotAmount.drawInSlot(canvas, sx, sy, cellDim, item.amount(), palette);
            }
        };

        if (scrollable) {
            canvas.withClip(innerX, innerY, contentW, innerH, renderItems);
            int trackX = x + width - pad - barW;
            int trackY = innerY;
            int trackH = innerH;
            canvas.fill(trackX, trackY, barW, trackH, withAlpha(OreUiPaint.meterTrack(palette), fade * 0.85f));
            int thumbH = Math.max(10, Math.round(trackH * (innerH / (float) Math.max(1, contentH))));
            int thumbTravel = Math.max(0, trackH - thumbH);
            int thumbY = trackY + Math.round(thumbTravel * (clampedScroll / Math.max(1.0f, maxScroll)));
            canvas.fill(trackX, thumbY, barW, thumbH, withAlpha(palette.textSecondary(), fade * 0.80f));
        } else {
            renderItems.run();
        }
    }

    private static void drawProjectionContextStrip(
        SceneCanvas canvas,
        List<ProjectionContextEntry> contexts,
        @Nullable RecipeAdvisory advisory,
        CirrusPalette palette,
        int x,
        int y,
        int maxWidth,
        int height,
        float fade
    ) {
        int cursor = x;
        int limitX = x + maxWidth;
        if (advisory != null && advisory != RecipeAdvisory.none) {
            String warn = CoPilotPaint.humanizeId(advisory.name());
            int pw = Math.min(limitX - cursor, canvas.font().width(warn) + 8);
            if (pw >= 16) {
                int warnColor = advisory == RecipeAdvisory.lastResort
                        ? palette.advisoryLastResort()
                        : palette.advisoryDiscouraged();
                canvas.fill(cursor, y, pw, height, withAlpha(warnColor, fade * 0.22f));
                canvas.strokeRect(cursor, y, pw, height, withAlpha(warnColor, fade * 0.72f), 1);
                canvas.drawString(
                    ellipsize(canvas.font(), warn, pw - 4),
                    cursor + 3,
                    ChromeText.centeredY(y, height, canvas),
                    withAlpha(warnColor, fade),
                    false
                );
                cursor += pw + 3;
            }
        }
        for (ProjectionContextEntry entry : contexts) {
            int avail = limitX - cursor;
            if (avail < 20) {
                break;
            }
            String display = entry.value().isEmpty() ? entry.label() : entry.label() + ": " + entry.value();
            int pw = Math.min(avail, canvas.font().width(display) + 8);
            canvas.fill(cursor, y, pw, height, withAlpha(palette.recessedSurface(), fade));
            canvas.strokeRect(cursor, y, pw, height, withAlpha(palette.hairlineBorder(), fade), 1);
            canvas.drawString(
                ellipsize(canvas.font(), display, pw - 4),
                cursor + 3,
                ChromeText.centeredY(y, height, canvas),
                withAlpha(palette.textSecondary(), fade),
                false
            );
            cursor += pw + 3;
        }
    }

    private static void drawDashedFrame(SceneCanvas canvas, int x, int y, int width, int height, int color) {
        int dash = 5;
        int step = 8;
        for (int dx = 0; dx < width; dx += step) {
            int seg = Math.min(dash, width - dx);
            canvas.fill(x + dx, y, seg, 1, color);
            canvas.fill(x + dx, y + height - 1, seg, 1, color);
        }
        for (int dy = 0; dy < height; dy += step) {
            int seg = Math.min(dash, height - dy);
            canvas.fill(x, y + dy, 1, seg, color);
            canvas.fill(x + width - 1, y + dy, 1, seg, color);
        }
    }

    private static void drawDagValueStrip(
        SceneCanvas canvas,
        List<ValueTelemetry> values,
        int x,
        int y,
        int maxWidth,
        int height,
        CirrusPalette palette,
        WorkbenchThemeMode theme,
        float fade
    ) {
        drawDagValueStrip(canvas, values, x, y, maxWidth, height, palette, theme, 0.0f, fade);
    }

    private static void drawDagValueStrip(
        SceneCanvas canvas,
        List<ValueTelemetry> values,
        int x,
        int y,
        int maxWidth,
        int height,
        CirrusPalette palette,
        WorkbenchThemeMode theme,
        float scrollX,
        float fade
    ) {
        if (values.isEmpty() || maxWidth < 20) {
            return;
        }
        int totalW = 0;
        int[] widths = new int[values.size()];
        ValueTypeGaugeRenderer.ValueEntry[] entries = new ValueTypeGaugeRenderer.ValueEntry[values.size()];
        for (int i = 0; i < values.size(); i++) {
            ValueTelemetry telemetry = values.get(i);
            ValueTypeGaugeRenderer.ValueEntry entry = new ValueTypeGaugeRenderer.ValueEntry(
                telemetry.typeId().toString(),
                telemetry.totalAmount(),
                ValueTypeGaugeRenderer.Direction.neutral,
                1.0f
            );
            entries[i] = entry;
            int w = ValueTypeGaugeRenderer.measureDagPillWidth(canvas.font(), entry);
            widths[i] = w;
            if (i > 0) {
                totalW += ValueTypeGaugeRenderer.dagPillGap;
            }
            totalW += w;
        }

        boolean scrollable = totalW > maxWidth;
        int maxScroll = Math.max(0, totalW - maxWidth);
        float clampedScroll = Math.max(0.0f, Math.min(maxScroll, scrollX));
        int scrollPx = Math.round(clampedScroll);
        int pillH = scrollable ? Math.max(10, height - 2) : height;

        Runnable renderPills = () -> {
            int cursor = x - scrollPx;
            for (int i = 0; i < entries.length; i++) {
                int pw = widths[i];
                if (cursor + pw >= x - 2 && cursor <= x + maxWidth + 2) {
                    ValueTypeGaugeRenderer.drawDagPill(canvas, entries[i], cursor, y, pw, pillH, palette, theme, fade);
                }
                cursor += pw + ValueTypeGaugeRenderer.dagPillGap;
            }
        };

        if (scrollable) {
            canvas.withClip(x, y, maxWidth, pillH, renderPills);
            int barY = y + height - 2;
            canvas.fill(x, barY, maxWidth, 2, withAlpha(OreUiPaint.meterTrack(palette), fade * 0.80f));
            int thumbW = Math.max(14, Math.round(maxWidth * (maxWidth / (float) Math.max(1, totalW))));
            int thumbTravel = Math.max(0, maxWidth - thumbW);
            int thumbX = x + Math.round(thumbTravel * (clampedScroll / Math.max(1.0f, maxScroll)));
            canvas.fill(thumbX, barY, thumbW, 2, withAlpha(palette.textSecondary(), fade * 0.80f));
        } else {
            renderPills.run();
        }
    }

    private static void drawVisualInputsFooter(
        SceneCanvas canvas,
        List<InputAmount> inputs,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        int textY = ChromeText.centeredY(y, height, canvas);
        if (inputs == null || inputs.isEmpty()) {
            canvas.drawString(
                Component.translatable(keyHandCraft),
                x,
                textY,
                withAlpha(palette.textMuted(), fade),
                false
            );
            return;
        }
        int slotDim = Math.min(15, Math.max(12, height));
        int step = slotDim - 1;
        int slotY = y + Math.max(0, (height - slotDim) / 2);
        int maxSlots = Math.max(1, (width - 1) / step);
        boolean overflow = inputs.size() > maxSlots;
        int shown = overflow ? Math.max(1, maxSlots - 1) : inputs.size();
        int cursor = x;
        for (int index = 0; index < shown; index++) {
            InputAmount entry = inputs.get(index);
            drawSlot(canvas, palette, cursor, slotY, slotDim, fade);
            drawResource(canvas, entry.resource(), resolver, palette, cursor + 1, slotY + 1, slotDim - 2);
            OreUiSlotAmount.drawInSlot(canvas, cursor, slotY, slotDim, entry.amount(), palette);
            cursor += step;
        }
        if (overflow) {
            drawSlot(canvas, palette, cursor, slotY, slotDim, fade);
            String more = "+" + (inputs.size() - shown);
            int mw = canvas.font().width(more);
            canvas.drawString(
                more,
                cursor + Math.max(1, (slotDim - mw) / 2),
                ChromeText.centeredY(slotY, slotDim, canvas),
                withAlpha(palette.focusRing(), fade),
                false
            );
        } else if (inputs.size() == 1 && cursor + 18 < x + width) {
            String singleName = nameOf(inputs.get(0).resource(), resolver).getString();
            String fitted = ellipsize(canvas.font(), singleName, x + width - cursor - 5);
            canvas.drawString(fitted, cursor + 5, textY, withAlpha(palette.textSecondary(), fade), false);
        }
    }

    private static void drawConvertCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        int inset,
        float fade
    ) {
        int bodyH = Math.max(20, capBottom - bodyTop);
        int slotY = bodyTop + Math.max(1, (bodyH - slotSmall) / 2);
        int leftX = x + textInset;
        int rightX = x + width - textInset - slotSmall;
        ComponentStackKey inRes = visuals.inputs().isEmpty() ? null : visuals.inputs().get(0);
        long inAmt = visuals.inputAmounts().isEmpty() ? Math.max(1L, visuals.batchCount()) : visuals.inputAmounts().get(0).amount();
        long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : Math.max(1L, visuals.batchCount());

        drawSlot(canvas, palette, leftX, slotY, slotSmall, fade);
        drawResource(canvas, inRes, resolver, palette, leftX + 1, slotY + 1, slotSmall - 2);
        OreUiSlotAmount.drawInSlot(canvas, leftX, slotY, slotSmall, inAmt, palette);

        drawSlot(canvas, palette, rightX, slotY, slotSmall, fade);
        canvas.strokeRect(rightX, slotY, slotSmall, slotSmall, withAlpha(tint.accent(), fade * 0.78f), 1);
        drawResource(canvas, visuals.primaryOutput(), resolver, palette, rightX + 1, slotY + 1, slotSmall - 2);
        OreUiSlotAmount.drawInSlot(canvas, rightX, slotY, slotSmall, outAmt, palette);

        String glyph = "⇄";
        int gw = canvas.font().width(glyph);
        canvas.drawString(
            glyph,
            x + (width - gw) / 2,
            ChromeText.centeredY(bodyTop, bodyH, canvas),
            withAlpha(tint.accent(), fade),
            false
        );
    }

    private static void drawCycleCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        int inset,
        float fade
    ) {
        int footerH = 16;
        int footerY = capBottom - footerH;
        int bodyH = Math.max(24, footerY - bodyTop);
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(3, (bodyH - slotLarge) / 2);
        drawSlot(canvas, palette, slotX, slotY, slotLarge, fade);
        drawResource(canvas, visuals.primaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotLarge - 2);
        int textX = slotX + slotLarge + 6;
        int textW = Math.max(8, x + width - textInset - textX);

        Component title = titleOf(node, visuals, resolver);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), title.getString(), textW)),
            textX,
            bodyTop + 4,
            withAlpha(palette.textPrimary(), fade),
            false
        );

        String seedSummary = formatInputsSummary(visuals.inputAmounts(), resolver);
        Component seedLine = seedSummary.isEmpty()
                ? Component.translatable(keyWorkingSeed)
                : Component.literal(Component.translatable(keyWorkingSeed).getString() + ": " + seedSummary);
        canvas.drawString(
            ellipsize(canvas.font(), seedLine.getString(), textW),
            textX,
            bodyTop + 17,
            withAlpha(palette.textSecondary(), fade),
            false
        );

        long net = 0L;
        for (long delta : visuals.netDelta().values()) {
            net = Math.max(net, delta);
        }
        Component netLabel = Component.translatable(keyNetDelta, WorkbenchFormatters.formatAmount(net));
        canvas.drawString(
            ellipsize(canvas.font(), netLabel.getString(), textW),
            textX,
            bodyTop + 30,
            withAlpha(tint.accent(), fade),
            false
        );

        drawBand(canvas, x + inset, footerY, Math.max(0, width - inset * 2), footerH, palette, fade, false);
        Component time = formatStepTime(node);
        canvas.drawString(
            ellipsize(canvas.font(), time.getString(), Math.max(8, width - textInset * 2)),
            x + textInset,
            ChromeText.centeredY(footerY + 1, footerH - 1, canvas),
            withAlpha(palette.textMuted(), fade),
            false
        );
    }

    private static void drawProvisionCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        float fade
    ) {
        ProvisionMachineStep provision = (ProvisionMachineStep) node.step();
        DagHitTester.RectF owned = declareOwnedButton(node);
        int ox = Math.round(owned.x());
        int oy = Math.round(owned.y());
        int ow = Math.round(owned.width());
        int oh = Math.round(owned.height());
        int bodyH = Math.max(22, oy - 3 - bodyTop);

        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyH - slotLarge) / 2);
        drawSlot(canvas, palette, slotX, slotY, slotLarge, fade);
        drawResource(
            canvas,
            provision.machine().contentKey().orElse(null),
            resolver,
            palette,
            slotX + 1,
            slotY + 1,
            slotLarge - 2
        );
        int textX = slotX + slotLarge + 6;
        int textW = Math.max(8, x + width - textInset - textX);

        Component title = machineNameOf(provision.machine(), resolver);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), title.getString(), textW)),
            textX,
            bodyTop + 4,
            withAlpha(palette.textPrimary(), fade),
            false
        );
        Component buildCount = CirrusLangs.Workbench.Flow.buildCount
                .get(WorkbenchFormatters.formatAmount(provision.countToBuild()));
        canvas.drawString(buildCount, textX, bodyTop + 17, withAlpha(tint.accent(), fade), false);
        Component time = formatStepTime(node);
        int timeW = canvas.font().width(time);
        if (textX + canvas.font().width(buildCount) + 6 + timeW <= x + width - textInset) {
            canvas.drawString(
                time,
                x + width - textInset - timeW,
                bodyTop + 17,
                withAlpha(palette.textMuted(), fade),
                false
            );
        }

        if (fade < 0.99f) {
            canvas.color(withAlpha(0xFFFFFFFF, fade));
        }
        OreUiPaint.raisedButton(canvas, ox, oy, ow, oh, palette, false, false, true, false);
        if (fade < 0.99f) {
            canvas.resetColor();
        }
        Component ownedLabel = Component.translatable(keyDeclareOwned);
        String ownedText = ellipsize(canvas.font(), ownedLabel.getString(), Math.max(4, ow - 8));
        int textWBtn = canvas.font().width(ownedText);
        canvas.drawString(
            Component.literal(ownedText),
            ox + Math.max(3, (ow - textWBtn) / 2),
            ChromeText.centeredY(oy, oh - 1, canvas),
            withAlpha(palette.textOnAccent(), fade),
            false
        );
    }

    private static void drawSetupCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        int inset,
        float fade
    ) {
        int footerH = 16;
        int footerY = capBottom - footerH;
        int bodyH = Math.max(22, footerY - bodyTop);
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyH - slotLarge) / 2);
        drawSlot(canvas, palette, slotX, slotY, slotLarge, fade);
        drawResource(canvas, visuals.primaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotLarge - 2);
        int textX = slotX + slotLarge + 6;
        int textW = Math.max(8, x + width - textInset - textX);
        Component title = titleOf(node, visuals, resolver);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), title.getString(), textW)),
            textX,
            bodyTop + 4,
            withAlpha(palette.textPrimary(), fade),
            false
        );
        Component label = Component.translatable(keySetupLine);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), label.getString(), textW)),
            textX,
            bodyTop + 17,
            withAlpha(tint.accent(), fade),
            false
        );
        drawBand(canvas, x + inset, footerY, Math.max(0, width - inset * 2), footerH, palette, fade, false);
        Component time = formatStepTime(node);
        canvas.drawString(
            ellipsize(canvas.font(), time.getString(), Math.max(8, width - textInset * 2)),
            x + textInset,
            ChromeText.centeredY(footerY + 1, footerH - 1, canvas),
            withAlpha(palette.textMuted(), fade),
            false
        );
    }

    private static void drawLinePullCard(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int bodyTop,
        int width,
        int bodyHeight,
        float fade
    ) {
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyHeight - slotSmall) / 2);
        drawSlot(canvas, palette, slotX, slotY, slotSmall, fade);
        drawResource(canvas, visuals.primaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotSmall - 2);
        int textX = slotX + slotSmall + 6;
        int textW = Math.max(8, x + width - textInset - textX);
        Component title = titleOf(node, visuals, resolver);
        canvas.drawString(
            Component.literal(ellipsize(canvas.font(), title.getString(), textW)),
            textX,
            bodyTop + 6,
            withAlpha(palette.textPrimary(), fade),
            false
        );
        long amount = Math.max(1L, visuals.count());
        String qty = "×" + WorkbenchFormatters.formatAmount(amount);
        canvas.drawString(qty, textX, bodyTop + 21, withAlpha(tint.accent(), fade), false);
        Component time = formatStepTime(node);
        int timeW = canvas.font().width(time);
        if (textX + canvas.font().width(qty) + 6 + timeW <= x + width - textInset) {
            canvas.drawString(
                time,
                x + width - textInset - timeW,
                bodyTop + 21,
                withAlpha(palette.textMuted(), fade),
                false
            );
        }
    }

    private static Component kindLabel(StepKind kind) {
        return switch (kind) {
            case acquire -> CirrusLangs.Workbench.Flow.kindAcquire.get();
            case craft -> CirrusLangs.Workbench.Flow.kindCraft.get();
            case convert -> CirrusLangs.Workbench.Flow.kindConvert.get();
            case cycleLoop -> CirrusLangs.Workbench.Flow.kindCycle.get();
            case provision -> CirrusLangs.Workbench.Flow.kindBuild.get();
            case setup -> CirrusLangs.Workbench.Flow.kindLine.get();
            case linePull -> CirrusLangs.Workbench.Flow.kindPull.get();
        };
    }

    private static Component formatStepTime(DagNodeBox node) {
        double total = node.step().stepCost().humanActiveSeconds() + node.step().stepCost().passiveWaitSeconds();
        if (total <= 0.05) {
            return Component.empty();
        }
        return Component.literal(WorkbenchFormatters.formatSeconds(total));
    }

    private static String formatInputsSummary(List<InputAmount> inputs, @Nullable PlanVisualResolver resolver) {
        if (inputs == null || inputs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(2, inputs.size());
        for (int index = 0; index < limit; index++) {
            InputAmount entry = inputs.get(index);
            if (index > 0) {
                sb.append(" + ");
            }
            sb.append(WorkbenchFormatters.formatAmount(entry.amount())).append("× ")
                    .append(nameOf(entry.resource(), resolver).getString());
        }
        if (inputs.size() > limit) {
            sb.append(" +").append(inputs.size() - limit);
        }
        return sb.toString();
    }

    private static void drawBadge(
        SceneCanvas canvas,
        long count,
        int rightX,
        int y,
        CirrusPalette palette,
        float fade,
        boolean macro
    ) {
        int badgeWidth = WorkbenchCountBadge.plateWidth(canvas.font(), count);
        WorkbenchCountBadge.draw(
            canvas,
            count,
            rightX - badgeWidth,
            y,
            withAlpha(palette.textOnAccent(), fade),
            withAlpha(palette.textOnDark(), fade)
        );
    }

    private static void drawAdvisoryBorder(
        SceneCanvas canvas,
        StepVisuals visuals,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        RecipeAdvisory advisory = visuals.advisory();
        if (advisory == null || advisory == RecipeAdvisory.none) {
            return;
        }
        int color = advisory == RecipeAdvisory.discouraged
                ? palette.advisoryDiscouraged()
                : palette.advisoryLastResort();
        canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(color, fade), 2);
    }

    private static void drawSlot(SceneCanvas canvas, CirrusPalette palette, int x, int y, int size, float fade) {
        if (fade < 0.99f) {
            canvas.color(withAlpha(0xFFFFFFFF, fade));
        }
        OreUiPaint.slot(canvas, x, y, size, palette);
        if (fade < 0.99f) {
            canvas.resetColor();
        }
    }

    private static void drawResource(
        SceneCanvas canvas,
        @Nullable ComponentStackKey resource,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int size
    ) {
        ContentStack<?, ?> stack = contentStackOf(resource, resolver);
        if (stack == null || stack.isEmpty()) {
            if (resource != null) {
                if (ValueTypeVisualRegistry.isValueResourceKey(resource)) {
                    ValueTypeGaugeRenderer.drawMiniEmblem(
                        canvas,
                        resource.contentTypeId().toString(),
                        x,
                        y,
                        size,
                        palette,
                        OreUiPaint.themeOf(palette),
                        1.0f
                    );
                } else {
                    canvas.fill(x, y, size, size, contentTypeColor(resource.contentTypeId(), palette));
                }
            }
            return;
        }
        int drawSize = Math.min(16, size);
        int ox = x + Math.max(0, (size - drawSize) / 2);
        int oy = y + Math.max(0, (size - drawSize) / 2);
        CoPilotPaint.renderStack(canvas, stack, ox, oy, drawSize);
    }

    public static @Nullable ContentStack<?, ?> contentStackOf(
        @Nullable ComponentStackKey resource,
        @Nullable PlanVisualResolver resolver
    ) {
        if (resource == null) {
            return null;
        }
        if (resolver != null) {
            ContentStack<?, ?> stack = resolver.stackOf(resource, 1L);
            if (stack != null && stack.notEmpty()) {
                return stack;
            }
        }
        return CoPilotPaint.stackOf(resource, 1L);
    }

    public static Component titleOf(DagNodeBox node, StepVisuals visuals, @Nullable PlanVisualResolver resolver) {
        ComponentStackKey resource = visuals == null ? null : visuals.primaryOutput();
        if (resource != null) {
            return nameOf(resource, resolver);
        }
        if (node.step() instanceof ProvisionMachineStep provision) {
            return machineNameOf(provision.machine(), resolver);
        }
        if (node.step() instanceof SetupLineStep setup) {
            return Component.literal(setup.systemId().toString());
        }
        if (node.step() instanceof CycleLoopStep loop) {
            return Component.translatable(keyIterations, loop.iterations());
        }
        return Component.literal(node.stepId());
    }

    public static Component nameOf(@Nullable ComponentStackKey resource, @Nullable PlanVisualResolver resolver) {
        if (resource == null) {
            return Component.empty();
        }
        if (resolver != null) {
            Component resolved = resolver.nameOf(resource);
            if (resolved != null && !resolved.getString().isBlank()) {
                String clean = CoPilotPaint.stripBrackets(resolved.getString());
                if (!looksLikeRawId(clean)) {
                    return Component.literal(clean);
                }
            }
        }
        ContentStack<?, ?> stack = contentStackOf(resource, resolver);
        if (stack != null && !stack.isEmpty()) {
            return CoPilotPaint.stackName(stack, Component.literal(CoPilotPaint.humanizeId(resource.displayId())));
        }
        return Component.literal(CoPilotPaint.humanizeId(resource.displayId()));
    }

    public static Component machineNameOf(@Nullable MachineEntry machine, @Nullable PlanVisualResolver resolver) {
        if (machine == null || machine.isEmpty()) {
            return Component.empty();
        }
        if (resolver != null) {
            Component resolved = resolver.machineNameOf(machine);
            if (resolved != null && !resolved.getString().isBlank()) {
                String clean = CoPilotPaint.stripBrackets(resolved.getString());
                if (!looksLikeRawId(clean)) {
                    return Component.literal(clean);
                }
            }
        }
        ComponentStackKey key = machine.contentKey().orElse(null);
        if (key != null) {
            ContentStack<?, ?> stack = contentStackOf(key, resolver);
            if (stack != null && !stack.isEmpty()) {
                return CoPilotPaint.stackName(stack, Component.literal(CoPilotPaint.humanizeId(key.displayId())));
            }
            return Component.literal(CoPilotPaint.humanizeId(key.displayId()));
        }
        return Component.literal(CoPilotPaint.humanizeId(machine.canonicalKey()));
    }

    private static boolean looksLikeRawId(String value) {
        return value.indexOf(':') >= 0 && value.indexOf(' ') < 0;
    }

    private static Component acquireLabel(@Nullable AcquisitionKind kind) {
        if (kind == null) {
            return CirrusLangs.Planning.Acquire.unknown.get();
        }
        return switch (kind) {
            case manualGather -> CirrusLangs.Planning.Acquire.natural.get();
            case baseSupply -> CirrusLangs.Planning.Acquire.base.get();
        };
    }

    private static int acquireColor(@Nullable AcquisitionKind kind, CirrusPalette palette) {
        if (kind == null) {
            return palette.textMuted();
        }
        return switch (kind) {
            case manualGather -> palette.textSecondary();
            case baseSupply -> palette.costS();
        };
    }

    private static @Nullable CompiledRecipe recipeOf(
        @Nullable CompiledRecipeGraph graph,
        @Nullable CompiledRecipeKey key
    ) {
        if (graph == null || key == null) {
            return null;
        }
        return graph.recipeByKey(key).orElse(null);
    }

    private static @Nullable ComponentStackKey resolveInput(Map<Integer, SlotBinding> bindings, InputSlot slot) {
        SlotBinding binding = bindings.get(slot.slotIndex());
        if (binding != null) {
            return binding.chosenResource();
        }
        return slot.candidates().isEmpty() ? null : slot.candidates().get(0);
    }

    private static long countOf(PlanStep step) {
        return switch (step) {
            case AcquireStep acquire -> acquire.amount();
            case LinePullStep pull -> pull.amount();
            case ProvisionMachineStep provision -> provision.countToBuild();
            case SetupLineStep ignored -> 0L;
            case CraftStep ignored -> 0L;
            case ConvertStep ignored -> 0L;
            case CycleLoopStep loop -> loop.iterations();
        };
    }

    private static @Nullable Namespace systemOf(PlanStep step) {
        return switch (step) {
            case CraftStep craft -> craft.recipeKey().systemId();
            case ConvertStep convert -> convert.conversionRecipeKey().systemId();
            case SetupLineStep setup -> setup.systemId();
            default -> null;
        };
    }

    private static int contentTypeColor(@Nullable Namespace contentTypeId, CirrusPalette palette) {
        if (contentTypeId == null) {
            return palette.hairlineBorder();
        }
        if (Namespace.ofMc("fluid").equals(contentTypeId)) {
            return palette.costP();
        }
        if (contentTypeId.path().contains("energy")) {
            return palette.costH();
        }
        return palette.hairlineBorder();
    }

    public static String ellipsize(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int ellipsisWidth = font.width("...");
        if (maxWidth <= ellipsisWidth) {
            return "";
        }
        return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth).stripTrailing() + "...";
    }

    public static int withAlpha(int argb, float alpha) {
        int base = (argb >>> 24) & 0xFF;
        int scaled = Math.max(0, Math.min(255, Math.round(base * clampAlpha(alpha))));
        return (scaled << 24) | (argb & 0x00FFFFFF);
    }

    private static float clampAlpha(float alpha) {
        if (!Float.isFinite(alpha)) {
            return 1.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, alpha));
    }

    private enum StepKind {
        acquire, craft, convert, cycleLoop, provision, setup, linePull;

        static StepKind of(PlanStep step) {
            return switch (step) {
                case AcquireStep ignored -> acquire;
                case CraftStep ignored -> craft;
                case ConvertStep ignored -> convert;
                case CycleLoopStep ignored -> cycleLoop;
                case ProvisionMachineStep ignored -> provision;
                case SetupLineStep ignored -> setup;
                case LinePullStep ignored -> linePull;
            };
        }

        int slotSize() {
            return this == acquire || this == linePull ? slotSmall : slotLarge;
        }
    }
}
