package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.ResourceEquivalence;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.ui.card.CardBodyLayoutProvider;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.api.ui.card.CardLodTier;
import dev.vfyjxf.cirrus.api.ui.card.CardMacroRenderer;
import dev.vfyjxf.cirrus.api.ui.card.CardSpineBadge;
import dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode;
import dev.vfyjxf.cirrus.api.ui.card.IoTopologyMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeButtons;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleChamberGeometry;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel.Analysis;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel.CycleArchetype;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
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
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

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
    private static final int cycleFooterHeight = 18;
    private static final int cycleMachineIconSize = 12;
    private static final int cycleMachineIconGap = 3;
    private static final int cycleMachinePlatePadX = 3;
    private static final int cycleMachinePlateHeight = 14;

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
    private static final String keyCycleSelfAmp = "cirrus.ui.workbench.flow.node.cycle_self_amp";
    private static final String keyCycleRegen = "cirrus.ui.workbench.flow.node.cycle_regen";
    private static final String keyCycleCoupled = "cirrus.ui.workbench.flow.node.cycle_coupled";
    private static final String keyCycleRecycle = "cirrus.ui.workbench.flow.node.cycle_recycle";
    private static final String keyCycleStepsRounds = "cirrus.ui.workbench.flow.node.cycle_steps_rounds";
    private static final String keyCyclePerRound = "cirrus.ui.workbench.flow.node.cycle_per_round";
    private static final String keyCycleSeedGrowth = "cirrus.ui.workbench.flow.node.cycle_seed_growth";
    private static final String keyCycleSeedConserved = "cirrus.ui.workbench.flow.node.cycle_seed_conserved";
    private static final String keyCyclePortFeed = "cirrus.ui.workbench.flow.node.cycle_port_feed";
    private static final String keyCyclePortOut = "cirrus.ui.workbench.flow.node.cycle_port_out";
    private static final String keyCyclePortByp = "cirrus.ui.workbench.flow.node.cycle_port_byp";
    private static final String keyCycleReturnArc = "cirrus.ui.workbench.flow.node.cycle_return_arc";
    private static final String keyDeclareOwned = "cirrus.ui.workbench.action.declare_owned";

    private static @Nullable DagRenderBatch activeBatch;
    private static boolean suppressResourceDraws;

    private StepNodeCardRenderer() {}

    /**
     * Executes card rendering with a shared {@link DagRenderBatch} so all 2D card chrome stays in
     * one canvas batch while stacks and text defer to single batched passes.
     */
    public static void withBatch(@Nullable DagRenderBatch batch, Runnable action) {
        DagRenderBatch previous = activeBatch;
        activeBatch = batch;
        try {
            action.run();
        } finally {
            activeBatch = previous;
        }
    }

    private static void emitText(SceneCanvas canvas, String text, int x, int y, int color) {
        if (activeBatch != null) {
            activeBatch.addText(text, x, y, color, false);
        } else {
            canvas.drawString(text, x, y, color, false);
        }
    }

    private static void emitText(SceneCanvas canvas, Component text, int x, int y, int color) {
        if (activeBatch != null) {
            activeBatch.addText(text, x, y, color, false);
        } else {
            canvas.drawString(text, x, y, color, false);
        }
    }

    private static void emitSlotAmount(
        SceneCanvas canvas,
        int slotX,
        int slotY,
        int slotSize,
        @Nullable StackKey resource,
        long amount,
        CirrusPalette palette
    ) {
        if (suppressResourceDraws) {
            return;
        }
        if (activeBatch != null) {
            activeBatch.addScaledSlotAmount(canvas.font(), slotX, slotY, slotSize, resource, amount, palette);
        } else {
            OreUiSlotAmount.drawInSlot(canvas, resource, slotX, slotY, slotSize, amount, palette);
        }
    }

    public enum SlotRole {
        input, output, catalyst, seed, feed, acquireTarget, linePullTarget
    }

    public sealed interface CardSubRegion {
        record CardHeader() implements CardSubRegion {}

        record EquivalenceBadge(ResourceEquivalence equivalence) implements CardSubRegion {}

        record MachineAnchor(MachineEntry machine) implements CardSubRegion {}

        record FlowBridge() implements CardSubRegion {}

        record ResourceSlot(StackKey resource, long amount, SlotRole role, int index) implements CardSubRegion {}

        record ValuePill(ValueTelemetry telemetry, int index) implements CardSubRegion {}

        record StepTime(double activeSeconds, double waitSeconds) implements CardSubRegion {}

        record AdvisoryTag(RecipeAdvisory advisory) implements CardSubRegion {}

        record ContextTag(ProjectionContextEntry entry) implements CardSubRegion {}

        record ExtensionTile(CardExtensionTile tile, int index) implements CardSubRegion {}
    }

    public record InputAmount(
        StackKey resource,
        long amount,
        @Nullable RecipeContent sourceContent,
        boolean catalyst,
        List<StackKey> alternatives,
        @Nullable String tagLabel
    ) {
        public InputAmount {
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        }

        public InputAmount(StackKey resource, long amount) {
            this(resource, amount, null, false, List.of(), null);
        }

        public InputAmount(StackKey resource, long amount, @Nullable RecipeContent sourceContent) {
            this(resource, amount, sourceContent, false, List.of(), null);
        }

        public InputAmount(StackKey resource, long amount, @Nullable RecipeContent sourceContent, boolean catalyst) {
            this(resource, amount, sourceContent, catalyst, List.of(), null);
        }

        public InputAmount(
            StackKey resource,
            long amount,
            @Nullable RecipeContent sourceContent,
            boolean catalyst,
            List<StackKey> alternatives
        ) {
            this(resource, amount, sourceContent, catalyst, alternatives, null);
        }

        public StackKey displayedResource() {
            if (alternatives.size() >= 2) {
                return alternatives.get((int) Math.floorMod(System.currentTimeMillis() / 1000L, alternatives.size()));
            }
            return resource;
        }
    }

    private static final int maxProjectionCacheSize = 2048;
    private static final ConcurrentHashMap<CompiledRecipeKey, Optional<RecipeProjection>> projectionCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<CompiledRecipeKey, Optional<ProjectionResult>> projectionTraceCache = new ConcurrentHashMap<>();

    public record ProjectionContextEntry(String label, String value) {}

    public record ValueTelemetry(Namespace typeId, long totalAmount, long perBatchAmount) {}

    public record CardScrollOffsets(float inputScrollY, float outputScrollY, float valueScrollX, float extensionScrollX) {
        public static final CardScrollOffsets zero = new CardScrollOffsets(0.0f, 0.0f, 0.0f, 0.0f);

        public CardScrollOffsets(float inputScrollY, float outputScrollY, float valueScrollX) {
            this(inputScrollY, outputScrollY, valueScrollX, 0.0f);
        }
    }

    public record CardScrollRegions(
        DagHitTester.RectF inputBox,
        float inputMaxScroll,
        DagHitTester.RectF outputBox,
        float outputMaxScroll,
        DagHitTester.RectF valueBox,
        float valueMaxScroll,
        DagHitTester.RectF extensionBox,
        float extensionMaxScroll
    ) {
        public static final CardScrollRegions none = new CardScrollRegions(
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f,
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f,
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f,
            new DagHitTester.RectF(0, 0, 0, 0),
            0.0f
        );

        public CardScrollRegions(
            DagHitTester.RectF inputBox,
            float inputMaxScroll,
            DagHitTester.RectF outputBox,
            float outputMaxScroll,
            DagHitTester.RectF valueBox,
            float valueMaxScroll
        ) {
            this(
                inputBox,
                inputMaxScroll,
                outputBox,
                outputMaxScroll,
                valueBox,
                valueMaxScroll,
                new DagHitTester.RectF(0, 0, 0, 0),
                0.0f
            );
        }
    }

    public record StepVisuals(
        @Nullable StackKey primaryOutput,
        List<StackKey> outputs,
        List<StackKey> inputs,
        List<InputAmount> inputAmounts,
        List<StackKey> catalysts,
        List<ValueTelemetry> recipeValues,
        @Nullable RecipeAdvisory advisory,
        @Nullable MachineEntry machine,
        List<MachineEntry> compatibleMachines,
        boolean machineSpecialized,
        boolean auto,
        boolean hardPinned,
        long batchCount,
        long count,
        long outputAmount,
        @Nullable AcquisitionKind acquisitionKind,
        @Nullable Namespace systemId,
        @Nullable String lineId,
        long iterations,
        Map<StackKey, Long> workingSeed,
        Map<StackKey, Long> netDelta,
        List<InputAmount> outputAmounts,
        List<ProjectionContextEntry> projectionContexts,
        @Nullable Analysis cycleAnalysis,
        @Nullable ResourceEquivalence outputEquivalence
    ) {

        public StepVisuals(
            @Nullable StackKey primaryOutput,
            List<StackKey> outputs,
            List<StackKey> inputs,
            List<InputAmount> inputAmounts,
            List<StackKey> catalysts,
            List<ValueTelemetry> recipeValues,
            @Nullable RecipeAdvisory advisory,
            @Nullable MachineEntry machine,
            List<MachineEntry> compatibleMachines,
            boolean machineSpecialized,
            boolean auto,
            boolean hardPinned,
            long batchCount,
            long count,
            long outputAmount,
            @Nullable AcquisitionKind acquisitionKind,
            @Nullable Namespace systemId,
            @Nullable String lineId,
            long iterations,
            Map<StackKey, Long> workingSeed,
            Map<StackKey, Long> netDelta,
            List<InputAmount> outputAmounts,
            List<ProjectionContextEntry> projectionContexts,
            @Nullable Analysis cycleAnalysis
        ) {
            this(
                primaryOutput,
                outputs,
                inputs,
                inputAmounts,
                catalysts,
                recipeValues,
                advisory,
                machine,
                compatibleMachines,
                machineSpecialized,
                auto,
                hardPinned,
                batchCount,
                count,
                outputAmount,
                acquisitionKind,
                systemId,
                lineId,
                iterations,
                workingSeed,
                netDelta,
                outputAmounts,
                projectionContexts,
                cycleAnalysis,
                null
            );
        }

        public @Nullable StackKey displayedPrimaryOutput() {
            if (outputEquivalence != null && outputEquivalence.isGeneralized()) {
                List<StackKey> members = outputEquivalence.acceptedMembers();
                return members.get((int) Math.floorMod(System.currentTimeMillis() / 1000L, members.size()));
            }
            return primaryOutput;
        }

        public StepVisuals {
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            inputAmounts = inputAmounts == null ? List.of() : List.copyOf(inputAmounts);
            catalysts = catalysts == null ? List.of() : List.copyOf(catalysts);
            recipeValues = recipeValues == null ? List.of() : List.copyOf(recipeValues);
            compatibleMachines = compatibleMachines == null ? List.of() : List.copyOf(compatibleMachines);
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
                List.of(),
                false,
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
                List.of(),
                null
            );
        }

        public int activeMachineIndex() {
            if (compatibleMachines.isEmpty() || machine == null) {
                return 0;
            }
            int idx = compatibleMachines.indexOf(machine);
            return Math.max(0, idx);
        }

        public StepVisuals withActiveMachine(@Nullable MachineEntry selected) {
            return withActiveMachine(selected, machineSpecialized);
        }

        public StepVisuals withActiveMachine(@Nullable MachineEntry selected, boolean specialized) {
            if (selected == null || selected.isEmpty()) {
                return this;
            }
            List<MachineEntry> nextCompat = compatibleMachines.contains(selected)
                    ? compatibleMachines
                    : buildCompatList(selected, compatibleMachines);
            return new StepVisuals(
                primaryOutput,
                outputs,
                inputs,
                inputAmounts,
                catalysts,
                recipeValues,
                advisory,
                selected,
                nextCompat,
                specialized,
                auto,
                hardPinned,
                batchCount,
                count,
                outputAmount,
                acquisitionKind,
                systemId,
                lineId,
                iterations,
                workingSeed,
                netDelta,
                outputAmounts,
                projectionContexts,
                cycleAnalysis,
                outputEquivalence
            );
        }

        private static List<MachineEntry> buildCompatList(MachineEntry selected, List<MachineEntry> existing) {
            List<MachineEntry> out = new ArrayList<>(existing.size() + 1);
            out.add(selected);
            out.addAll(existing);
            return List.copyOf(out);
        }

        public int secondaryOutputs() {
            return Math.max(0, outputs.size() - 1);
        }
    }

    public record MachineDisplayRegions(
        DagHitTester.RectF headerMachineBox,
        DagHitTester.RectF centerMachineBox
    ) {
        public static final MachineDisplayRegions none = new MachineDisplayRegions(
            new DagHitTester.RectF(0f, 0f, 0f, 0f),
            new DagHitTester.RectF(0f, 0f, 0f, 0f)
        );

        public boolean contains(double wx, double wy) {
            return (headerMachineBox.width() > 0f && headerMachineBox.height() > 0f && headerMachineBox.contains(wx, wy))
                    || (centerMachineBox.width() > 0f && centerMachineBox.height() > 0f && centerMachineBox.contains(wx, wy));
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
        boolean tracedDownstream,
        boolean expandHovered,
        boolean focusHovered,
        int cycleStepIndex,
        long cycleBatchesPerIter
    ) {

        public CardState(
            boolean hovered,
            boolean selected,
            boolean dimmed,
            boolean tracedUpstream,
            boolean tracedDownstream,
            boolean expandHovered,
            boolean focusHovered
        ) {
            this(hovered, selected, dimmed, tracedUpstream, tracedDownstream, expandHovered, focusHovered, -1, 1L);
        }

        public CardState(
            boolean hovered,
            boolean selected,
            boolean dimmed,
            boolean tracedUpstream,
            boolean tracedDownstream
        ) {
            this(hovered, selected, dimmed, tracedUpstream, tracedDownstream, false, false, -1, 1L);
        }

        public CardState withCycleStep(int stepIndex, long batchesPerIter) {
            return new CardState(
                hovered,
                selected,
                dimmed,
                tracedUpstream,
                tracedDownstream,
                expandHovered,
                focusHovered,
                stepIndex,
                Math.max(1L, batchesPerIter)
            );
        }

        public static final CardState idle = new CardState(false, false, false, false, false, false, false);
    }

    /**
     * Resolves a single canonical default machine per {@link Namespace} recipe system / category
     * across all steps in {@code layout}. By default, every unconstrained step in the same system
     * shares this machine; only steps with explicit per-step overrides, recipe-level
     * {@code MachineConstraint}s, or projection-narrowed compatible machine sets diverge.
     */
    public static Map<Namespace, MachineEntry> resolveSystemDefaultMachines(
        PlanDagLayoutResult layout,
        @Nullable CompiledRecipeGraph graph,
        @Nullable List<GuidanceRule> rules,
        @Nullable Map<Namespace, MachineEntry> systemOverrides
    ) {
        if (layout == null || layout.isEmpty()) {
            return Map.of();
        }
        Map<Namespace, MachineEntry> setupBySystem = new LinkedHashMap<>();
        Map<Namespace, Map<MachineEntry, Integer>> compatCountBySystem = new LinkedHashMap<>();
        Map<Namespace, Map<MachineEntry, Integer>> maxCompatRankBySystem = new LinkedHashMap<>();
        Map<Namespace, Map<MachineEntry, Integer>> chosenCountBySystem = new LinkedHashMap<>();
        Map<Namespace, MachineEntry> firstCompatBySystem = new LinkedHashMap<>();

        for (DagNodeBox node : layout.nodes()) {
            collectSystemMachineStats(
                node.step(),
                graph,
                setupBySystem,
                compatCountBySystem,
                maxCompatRankBySystem,
                chosenCountBySystem,
                firstCompatBySystem
            );
            for (DagNodeBox inner : node.innerLoopNodes()) {
                collectSystemMachineStats(
                    inner.step(),
                    graph,
                    setupBySystem,
                    compatCountBySystem,
                    maxCompatRankBySystem,
                    chosenCountBySystem,
                    firstCompatBySystem
                );
            }
        }

        List<MachineEntry> hardPinnedMachines = new ArrayList<>();
        List<MachineEntry> softPreferredMachines = new ArrayList<>();
        if (rules != null) {
            for (GuidanceRule rule : rules) {
                if (rule instanceof MachineRule mr && mr.willingToBuildNew() && !mr.machine().isEmpty()) {
                    if (mr.strength() == RuleStrength.hardPin) {
                        hardPinnedMachines.add(mr.machine());
                    } else if (mr.strength() == RuleStrength.softPrefer) {
                        softPreferredMachines.add(mr.machine());
                    }
                }
            }
        }

        LinkedHashSet<Namespace> allSystems = new LinkedHashSet<>();
        allSystems.addAll(setupBySystem.keySet());
        allSystems.addAll(compatCountBySystem.keySet());
        allSystems.addAll(chosenCountBySystem.keySet());
        allSystems.addAll(firstCompatBySystem.keySet());
        if (systemOverrides != null) {
            allSystems.addAll(systemOverrides.keySet());
        }

        Map<Namespace, MachineEntry> defaults = new LinkedHashMap<>(allSystems.size());
        for (Namespace sysId : allSystems) {
            Map<MachineEntry, Integer> compatCounts = compatCountBySystem.getOrDefault(sysId, Map.of());
            MachineEntry override = systemOverrides == null ? null : systemOverrides.get(sysId);
            if (override != null
                    && !override.isEmpty()
                    && (compatCounts.isEmpty() || compatCounts.containsKey(override))) {
                defaults.put(sysId, override);
                continue;
            }
            MachineEntry setupMachine = setupBySystem.get(sysId);
            if (setupMachine != null && !setupMachine.isEmpty()) {
                defaults.put(sysId, setupMachine);
                continue;
            }
            MachineEntry rulePreferred = pickBestRuleMachine(hardPinnedMachines, compatCounts);
            if (rulePreferred == null) {
                rulePreferred = pickBestRuleMachine(softPreferredMachines, compatCounts);
            }
            if (rulePreferred != null) {
                defaults.put(sysId, rulePreferred);
                continue;
            }
            Map<MachineEntry, Integer> chosenCounts = chosenCountBySystem.get(sysId);
            Map<MachineEntry, Integer> maxRanks = maxCompatRankBySystem.getOrDefault(sysId, Map.of());
            if (chosenCounts != null && !chosenCounts.isEmpty()) {
                MachineEntry bestChosen = null;
                int bestChosenFreq = -1;
                int bestRank = Integer.MAX_VALUE;
                int bestCompatCoverage = -1;
                for (Map.Entry<MachineEntry, Integer> e : chosenCounts.entrySet()) {
                    MachineEntry cand = e.getKey();
                    int freq = e.getValue();
                    int rank = maxRanks.getOrDefault(cand, Integer.MAX_VALUE);
                    int coverage = compatCounts.getOrDefault(cand, 0);
                    if (freq > bestChosenFreq
                            || (freq == bestChosenFreq && rank < bestRank)
                            || (freq == bestChosenFreq && rank == bestRank && coverage > bestCompatCoverage)) {
                        bestChosen = cand;
                        bestChosenFreq = freq;
                        bestRank = rank;
                        bestCompatCoverage = coverage;
                    }
                }
                if (bestChosen != null) {
                    defaults.put(sysId, bestChosen);
                    continue;
                }
            }
            MachineEntry first = firstCompatBySystem.get(sysId);
            if (first != null && !first.isEmpty()) {
                defaults.put(sysId, first);
            }
        }
        return defaults;
    }

    private static @Nullable MachineEntry pickBestRuleMachine(
        List<MachineEntry> preferred,
        Map<MachineEntry, Integer> compatCounts
    ) {
        if (preferred.isEmpty() || compatCounts.isEmpty()) {
            return null;
        }
        MachineEntry best = null;
        int bestCoverage = -1;
        for (MachineEntry cand : preferred) {
            Integer coverage = compatCounts.get(cand);
            if (coverage != null && coverage > bestCoverage) {
                best = cand;
                bestCoverage = coverage;
            }
        }
        return best;
    }

    private static void collectSystemMachineStats(
        PlanStep step,
        @Nullable CompiledRecipeGraph graph,
        Map<Namespace, MachineEntry> setupBySystem,
        Map<Namespace, Map<MachineEntry, Integer>> compatCountBySystem,
        Map<Namespace, Map<MachineEntry, Integer>> maxCompatRankBySystem,
        Map<Namespace, Map<MachineEntry, Integer>> chosenCountBySystem,
        Map<Namespace, MachineEntry> firstCompatBySystem
    ) {
        if (step instanceof SetupLineStep setup && !setup.primaryMachine().isEmpty()) {
            setupBySystem.putIfAbsent(setup.systemId(), setup.primaryMachine());
            return;
        }
        if (!(step instanceof CraftStep craft)) {
            return;
        }
        Namespace sysId = craft.recipeKey().systemId();
        CompiledRecipe recipe = recipeOf(graph, craft.recipeKey());
        if (recipe != null) {
            Map<MachineEntry, Integer> compatCounts = compatCountBySystem.computeIfAbsent(
                sysId,
                ignored -> new LinkedHashMap<>()
            );
            Map<MachineEntry, Integer> maxRanks = maxCompatRankBySystem.computeIfAbsent(
                sysId,
                ignored -> new LinkedHashMap<>()
            );
            List<MachineEntry> compat = recipe.machineRequirement().compatibleMachines();
            for (int rank = 0; rank < compat.size(); rank++) {
                MachineEntry cand = compat.get(rank);
                if (cand != null && !cand.isEmpty()) {
                    compatCounts.merge(cand, 1, Integer::sum);
                    maxRanks.merge(cand, rank, Math::max);
                    if (cand.constraint().isEmpty()) {
                        firstCompatBySystem.putIfAbsent(sysId, cand);
                    }
                }
            }
            if (!firstCompatBySystem.containsKey(sysId)) {
                for (MachineEntry cand : compat) {
                    if (cand != null && !cand.isEmpty()) {
                        firstCompatBySystem.put(sysId, cand);
                        break;
                    }
                }
            }
        }
        MachineEntry chosen = craft.chosenMachine().filter(m -> !m.isEmpty()).orElse(null);
        if (chosen != null && chosen.constraint().isEmpty()) {
            chosenCountBySystem.computeIfAbsent(sysId, ignored -> new LinkedHashMap<>())
                    .merge(chosen, 1, Integer::sum);
        }
    }

    public static StepVisuals resolve(
        PlanStep step,
        @Nullable CompiledRecipeGraph graph,
        @Nullable StackKey inferredOutput,
        boolean hardPinned
    ) {
        return resolve(step, graph, inferredOutput, hardPinned, null, null);
    }

    public static StepVisuals resolve(
        PlanStep step,
        @Nullable CompiledRecipeGraph graph,
        @Nullable StackKey inferredOutput,
        boolean hardPinned,
        @Nullable MachineEntry systemDefaultMachine,
        @Nullable MachineEntry stepMachineOverride
    ) {
        if (step == null) {
            return StepVisuals.empty();
        }
        RecipeAdvisory advisory = RecipeAdvisory.none;
        List<StackKey> inputs = new ArrayList<>();
        List<InputAmount> inputAmounts = new ArrayList<>();
        List<StackKey> outputs = new ArrayList<>();
        List<InputAmount> outputAmounts = new ArrayList<>();
        List<ProjectionContextEntry> projectionContexts = new ArrayList<>();
        List<StackKey> catalysts = new ArrayList<>();
        List<ValueTelemetry> recipeValues = new ArrayList<>();
        MachineEntry machine = null;
        List<MachineEntry> compatibleMachines = List.of();
        boolean machineSpecialized = false;
        CycleTopologyModel.Analysis cycleAnalysis = null;
        long batches = 0L;
        long outputAmount = countOf(step);
        switch (step) {
            case AcquireStep acquire -> outputs.add(acquire.resource());
            case LinePullStep pull -> outputs.add(pull.resource());
            case SetupLineStep setup -> {
                machine = setup.primaryMachine().isEmpty() ? null : setup.primaryMachine();
                compatibleMachines = machine == null ? List.of() : List.of(machine);
                outputs.add(setup.targetOutput());
            }
            case ProvisionMachineStep provision -> {
                machine = provision.machine().isEmpty() ? null : provision.machine();
                compatibleMachines = machine == null ? List.of() : List.of(machine);
                provision.machine().contentKey().ifPresent(outputs::add);
            }
            case CraftStep craft -> {
                batches = craft.batches();
                MachineEntry plannedMachine = craft.chosenMachine().filter(m -> !m.isEmpty()).orElse(null);
                for (StackKey catalyst : craft.catalystBindings().values()) {
                    if (catalyst != null && !catalysts.contains(catalyst)) {
                        catalysts.add(catalyst);
                    }
                }
                CompiledRecipe recipe = recipeOf(graph, craft.recipeKey());
                if (recipe != null) {
                    advisory = recipe.advisory();
                    LinkedHashSet<MachineEntry> compatSet = new LinkedHashSet<>();
                    for (MachineEntry candidate : recipe.machineRequirement().compatibleMachines()) {
                        if (candidate != null && !candidate.isEmpty()) {
                            compatSet.add(candidate);
                        }
                    }
                    if (plannedMachine != null && !compatSet.contains(plannedMachine)) {
                        List<MachineEntry> merged = new ArrayList<>(compatSet.size() + 1);
                        merged.add(plannedMachine);
                        merged.addAll(compatSet);
                        compatibleMachines = List.copyOf(merged);
                    } else {
                        compatibleMachines = List.copyOf(compatSet);
                    }
                    boolean constrainedMachine = plannedMachine != null && !plannedMachine.constraint().isEmpty();
                    boolean systemDefaultCompatible = systemDefaultMachine != null
                            && !systemDefaultMachine.isEmpty()
                            && compatibleMachines.contains(systemDefaultMachine);
                    if (stepMachineOverride != null
                            && !stepMachineOverride.isEmpty()
                            && compatibleMachines.contains(stepMachineOverride)) {
                        machine = stepMachineOverride;
                        machineSpecialized = systemDefaultMachine == null
                                || !stepMachineOverride.equals(systemDefaultMachine);
                    } else if (constrainedMachine) {
                        machine = plannedMachine;
                        machineSpecialized = true;
                    } else if (systemDefaultCompatible) {
                        machine = systemDefaultMachine;
                        machineSpecialized = false;
                    } else
                        if (systemDefaultMachine != null
                                && !systemDefaultMachine.isEmpty()
                                && !compatibleMachines.isEmpty()) {
                                    // Recipe constraints or projection narrowed compatibleMachines to exclude the system default.
                                    machine = plannedMachine != null ? plannedMachine : compatibleMachines.get(0);
                                    machineSpecialized = true;
                                } else
                            if (plannedMachine != null) {
                                machine = plannedMachine;
                            } else if (!compatibleMachines.isEmpty()) {
                                machine = compatibleMachines.get(0);
                            }
                    RecipeProjection originalProjection = resolveOriginalProjection(craft.recipeKey());
                    collectInputs(
                        craft.slotBindings(),
                        recipe.inputs(),
                        originalProjection,
                        batches,
                        inputs,
                        inputAmounts
                    );
                    collectRecipeValues(recipe.recipeValues(), batches, recipeValues);
                    collectOutputs(
                        recipe.outputs(),
                        originalProjection,
                        batches,
                        craft.outputEquivalence().orElse(null),
                        outputs,
                        outputAmounts
                    );
                    if (!recipe.outputs().isEmpty()) {
                        outputAmount = safeMul(recipe.outputs().get(0).amountPerBatch(), Math.max(1L, batches));
                    }
                    collectCatalysts(
                        craft.catalystBindings(),
                        recipe.catalysts(),
                        originalProjection,
                        inputs,
                        inputAmounts,
                        catalysts
                    );
                } else {
                    machine = plannedMachine;
                    if (machine != null) {
                        compatibleMachines = List.of(machine);
                    }
                    outputAmount = batches;
                }
            }
            case ConvertStep convert -> {
                batches = convert.batches();
                CompiledRecipe recipe = recipeOf(graph, convert.conversionRecipeKey());
                if (recipe != null) {
                    advisory = recipe.advisory();
                    RecipeProjection originalProjection = resolveOriginalProjection(convert.conversionRecipeKey());
                    collectInputs(
                        convert.slotBindings(),
                        recipe.inputs(),
                        originalProjection,
                        batches,
                        inputs,
                        inputAmounts
                    );
                    collectRecipeValues(recipe.recipeValues(), batches, recipeValues);
                    collectOutputs(recipe.outputs(), originalProjection, batches, null, outputs, outputAmounts);
                    if (!recipe.outputs().isEmpty()) {
                        outputAmount = safeMul(recipe.outputs().get(0).amountPerBatch(), Math.max(1L, batches));
                    }
                } else {
                    outputAmount = batches;
                }
            }
            case CycleLoopStep loop -> {
                batches = loop.iterations();
                cycleAnalysis = CycleTopologyModel.analyze(loop, graph);
                for (CycleTopologyModel.ResourceFlow feed : cycleAnalysis.feedInputs()) {
                    inputs.add(feed.resource());
                    inputAmounts.add(new InputAmount(feed.resource(), feed.totalAmount()));
                }
                if (inputs.isEmpty()) {
                    for (CycleTopologyModel.ResourceFlow seed : cycleAnalysis.workingSeeds()) {
                        inputs.add(seed.resource());
                        inputAmounts.add(new InputAmount(seed.resource(), seed.seedAmount()));
                    }
                }
                for (CycleTopologyModel.ResourceFlow out : cycleAnalysis.netOutputs()) {
                    outputs.add(out.resource());
                    outputAmounts.add(new InputAmount(out.resource(), out.totalAmount()));
                }
                if (outputs.isEmpty() && !cycleAnalysis.workingSeeds().isEmpty()) {
                    CycleTopologyModel.ResourceFlow fallback = cycleAnalysis.workingSeeds().get(0);
                    outputs.add(fallback.resource());
                    outputAmounts.add(new InputAmount(fallback.resource(), fallback.seedAmount()));
                }
                outputAmount = cycleAnalysis.primaryNetTotal() > 0L
                        ? cycleAnalysis.primaryNetTotal()
                        : Math.max(1L, loop.iterations());
                if (!cycleAnalysis.distinctMachines().isEmpty()) {
                    compatibleMachines = cycleAnalysis.distinctMachines();
                    machine = compatibleMachines.get(0);
                }
            }
        }
        StackKey primary = outputs.isEmpty() ? inferredOutput : outputs.get(0);
        normalizeAndSortRecipeValues(recipeValues, step, batches);
        ResourceEquivalence outputEq = switch (step) {
            case AcquireStep acquire -> acquire.equivalence().orElse(null);
            case CraftStep craft -> craft.outputEquivalence().orElse(null);
            default -> null;
        };
        return new StepVisuals(
            primary,
            outputs,
            inputs,
            inputAmounts,
            catalysts,
            recipeValues,
            advisory,
            machine,
            compatibleMachines,
            machineSpecialized,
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
            projectionContexts,
            cycleAnalysis,
            outputEq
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
        @Nullable RecipeProjection originalProjection,
        long batches,
        @Nullable ResourceEquivalence primaryOutputEquivalence,
        List<StackKey> outputs,
        List<InputAmount> outputAmounts
    ) {
        long safeBatches = Math.max(1L, batches);
        for (int i = 0; i < slots.size(); i++) {
            OutputSlot slot = slots.get(i);
            StackKey res = slot.resource();
            if (res == null) {
                continue;
            }
            long total = safeMul(slot.amountPerBatch(), safeBatches);
            List<StackKey> outAlts = (i == 0 && primaryOutputEquivalence != null && primaryOutputEquivalence.isGeneralized())
                    ? primaryOutputEquivalence.acceptedMembers()
                    : List.of();
            String outTagLabel = (i == 0 && primaryOutputEquivalence != null && primaryOutputEquivalence.isGeneralized())
                    ? formatEquivalenceTagLabel(primaryOutputEquivalence)
                    : null;
            RecipeContent sourceContent = !outAlts.isEmpty()
                    ? synthesizeStackListContent(outAlts, total)
                    : matchOriginalOutput(originalProjection, i, res, total);
            if (sourceContent == null) {
                sourceContent = matchOriginalOutput(originalProjection, i, res, total);
            }
            int existing = outputs.indexOf(res);
            if (existing < 0) {
                outputs.add(res);
                outputAmounts.add(new InputAmount(res, total, sourceContent, false, outAlts, outTagLabel));
            } else {
                InputAmount prev = outputAmounts.get(existing);
                List<StackKey> mergedAlts = !prev.alternatives().isEmpty() ? prev.alternatives() : outAlts;
                String mergedTag = prev.tagLabel() != null ? prev.tagLabel() : outTagLabel;
                outputAmounts.set(
                    existing,
                    new InputAmount(
                        res,
                        safeAdd(prev.amount(), total),
                        prev.sourceContent() != null ? prev.sourceContent() : sourceContent,
                        false,
                        mergedAlts,
                        mergedTag
                    )
                );
            }
        }
    }

    private static void collectInputs(
        Map<Integer, SlotBinding> bindings,
        List<InputSlot> slots,
        @Nullable RecipeProjection originalProjection,
        long batches,
        List<StackKey> inputs,
        List<InputAmount> inputAmounts
    ) {
        long safeBatches = Math.max(1L, batches);
        for (InputSlot slot : slots) {
            StackKey chosen = resolveInput(bindings, slot);
            if (chosen == null) {
                continue;
            }
            long total = safeMul(slot.amountPerBatch(), safeBatches);
            SlotBinding binding = bindings.get(slot.slotIndex());
            List<StackKey> bindingAlts = (binding != null && binding.equivalentAlternatives().size() >= 2)
                    ? binding.equivalentAlternatives()
                    : List.of();
            String slotTagLabel = resolveInputTagLabel(slot, bindingAlts);
            RecipeContent sourceContent = !bindingAlts.isEmpty()
                    ? synthesizeStackListContent(bindingAlts, total)
                    : resolveSlotSourceContent(originalProjection, slot, chosen, total);
            if (sourceContent == null) {
                sourceContent = resolveSlotSourceContent(originalProjection, slot, chosen, total);
            }
            int existing = inputs.indexOf(chosen);
            if (existing < 0) {
                inputs.add(chosen);
                inputAmounts.add(new InputAmount(chosen, total, sourceContent, false, bindingAlts, slotTagLabel));
            } else {
                InputAmount prev = inputAmounts.get(existing);
                outputOrMergeInput(inputAmounts, existing, chosen, prev, total, sourceContent, bindingAlts, slotTagLabel);
            }
        }
    }

    private static @Nullable String formatEquivalenceTagLabel(ResourceEquivalence eq) {
        if (eq.displayTag().isEmpty()) {
            return null;
        }
        String tag = "#" + eq.displayTag().get().location();
        return eq.isExactTagCover()
                ? tag
                : tag + " (" + eq.tagMatchedCount() + "/" + eq.tagTotalCount() + ")";
    }

    private static @Nullable String resolveInputTagLabel(InputSlot slot, List<StackKey> bindingAlts) {
        if (slot.tagKey().isEmpty()) {
            return null;
        }
        String tag = "#" + slot.tagKey().get().location();
        if (!bindingAlts.isEmpty() && !slot.candidates().isEmpty() && bindingAlts.size() < slot.candidates().size()) {
            return tag + " (" + bindingAlts.size() + "/" + slot.candidates().size() + ")";
        }
        return tag;
    }

    private static @Nullable RecipeContent synthesizeStackListContent(List<StackKey> members, long totalAmount) {
        if (members.size() < 2) {
            return null;
        }
        int limit = Math.min(256, members.size());
        List<ContentStack<?, ?>> stacks = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            ContentStack<?, ?> stack = CoPilotPaint.stackOf(members.get(i), 1L);
            if (stack != null && stack.notEmpty()) {
                stacks.add(stack);
            }
        }
        return stacks.size() >= 2
                ? InputContent.fromStackList(stacks, Math.max(1L, totalAmount), RecipeContent.MAX_CHANCE)
                : null;
    }

    private static void outputOrMergeInput(
        List<InputAmount> inputAmounts,
        int existing,
        StackKey chosen,
        InputAmount prev,
        long delta,
        @Nullable RecipeContent sourceContent,
        List<StackKey> bindingAlts,
        @Nullable String slotTagLabel
    ) {
        long mergedAmount = safeAdd(prev.amount(), delta);
        RecipeContent mergedContent = prev.sourceContent() != null ? prev.sourceContent() : sourceContent;
        if (mergedContent != null && mergedContent.notEmpty() && mergedAmount > 0L) {
            mergedContent = mergedContent.copyWithAmount(mergedAmount);
        }
        List<StackKey> mergedAlts = !prev.alternatives().isEmpty() ? prev.alternatives() : bindingAlts;
        String mergedTag = prev.tagLabel() != null ? prev.tagLabel() : slotTagLabel;
        inputAmounts.set(
            existing,
            new InputAmount(chosen, mergedAmount, mergedContent, prev.catalyst(), mergedAlts, mergedTag)
        );
    }

    private static void collectCatalysts(
        Map<Integer, StackKey> catalystBindings,
        List<CatalystSlot> catalystSlots,
        @Nullable RecipeProjection originalProjection,
        List<StackKey> inputs,
        List<InputAmount> inputAmounts,
        List<StackKey> catalysts
    ) {
        for (CatalystSlot slot : catalystSlots) {
            StackKey chosen = catalystBindings.get(slot.slotIndex());
            if (chosen == null && !slot.candidates().isEmpty()) {
                chosen = slot.candidates().get(0);
            }
            if (chosen == null) {
                continue;
            }
            if (!catalysts.contains(chosen)) {
                catalysts.add(chosen);
            }
            RecipeContent sourceContent = resolveCatalystSourceContent(originalProjection, slot, chosen);
            if (sourceContent != null && !inputs.contains(chosen)) {
                inputs.add(chosen);
                inputAmounts.add(new InputAmount(chosen, 1L, sourceContent, true));
            }
        }
    }

    private static @Nullable RecipeProjection resolveOriginalProjection(@Nullable CompiledRecipeKey key) {
        if (key == null) {
            return null;
        }
        Optional<RecipeProjection> cached = projectionCache.get(key);
        if (cached != null) {
            return cached.orElse(null);
        }
        RecipeProjection resolved = null;
        try {
            Optional<RecipeEntry<?>> entry = CirrusPlanningRuntime.shared().flatMap(rt -> rt.resolveRecipeEntry(key));
            if (entry.isPresent()) {
                resolved = entry.get().resolve();
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (projectionCache.size() < maxProjectionCacheSize) {
            projectionCache.putIfAbsent(key, Optional.ofNullable(resolved));
        }
        return resolved;
    }

    /**
     * Resolves and caches a traced {@link ProjectionResult} for {@code key} so inspector views
     * can display the recipe's {@code Prepare -> Transform -> Finalize -> Validate} pipeline steps.
     */
    public static @Nullable ProjectionResult resolveProjectionTrace(@Nullable CompiledRecipeKey key) {
        if (key == null) {
            return null;
        }
        Optional<ProjectionResult> cached = projectionTraceCache.get(key);
        if (cached != null) {
            return cached.orElse(null);
        }
        RecipeProjection original = resolveOriginalProjection(key);
        ProjectionResult traced = null;
        if (original != null) {
            try {
                traced = ProjectionPipeline.fromRegistry().trace(new ExecutionContext(), original);
            } catch (RuntimeException | LinkageError ignored) {
                traced = null;
            }
        }
        if (projectionTraceCache.size() < maxProjectionCacheSize) {
            projectionTraceCache.putIfAbsent(key, Optional.ofNullable(traced));
        }
        return traced;
    }

    private static @Nullable RecipeContent resolveSlotSourceContent(
        @Nullable RecipeProjection projection,
        InputSlot slot,
        StackKey chosen,
        long totalAmount
    ) {
        ContentStack<?, ?> chosenStack = CoPilotPaint.stackOf(chosen, Math.max(1L, totalAmount));
        if (projection != null && !projection.inputs().isEmpty()) {
            var projInputs = projection.inputs();
            if (slot.slotIndex() >= 0 && slot.slotIndex() < projInputs.size()) {
                InputContent direct = projInputs.get(slot.slotIndex()).content();
                if (direct != null
                        && direct != RecipeContent.empty()
                        && (chosenStack == null || chosenStack.isEmpty() || direct.satisfy(chosenStack))) {
                    return direct.copyWithAmount(Math.max(1L, totalAmount));
                }
            }
            if (chosenStack != null && chosenStack.notEmpty()) {
                for (ProjectionSlot<InputContent> projSlot : projInputs) {
                    InputContent candidate = projSlot.content();
                    if (candidate != null && candidate != RecipeContent.empty() && candidate.satisfy(chosenStack)) {
                        return candidate.copyWithAmount(Math.max(1L, totalAmount));
                    }
                }
            }
        }
        if (slot.tagKey().isPresent()) {
            RecipeContent tagContent = synthesizeTagContent(slot.tagKey().get(), chosen, totalAmount);
            if (tagContent != null) {
                return tagContent;
            }
        }
        if (slot.candidates().size() > 1) {
            List<ContentStack<?, ?>> stacks = new ArrayList<>(slot.candidates().size());
            for (StackKey candidate : slot.candidates()) {
                ContentStack<?, ?> stack = CoPilotPaint.stackOf(candidate, 1L);
                if (stack != null && stack.notEmpty()) {
                    stacks.add(stack);
                }
            }
            if (stacks.size() > 1) {
                return InputContent.fromStackList(stacks, Math.max(1L, totalAmount), RecipeContent.MAX_CHANCE);
            }
        }
        return null;
    }

    private static @Nullable RecipeContent resolveCatalystSourceContent(
        @Nullable RecipeProjection projection,
        CatalystSlot slot,
        StackKey chosen
    ) {
        ContentStack<?, ?> chosenStack = CoPilotPaint.stackOf(chosen, 1L);
        if (projection != null && !projection.inputs().isEmpty() && chosenStack != null && chosenStack.notEmpty()) {
            for (ProjectionSlot<InputContent> projSlot : projection.inputs()) {
                InputContent candidate = projSlot.content();
                if (candidate != null && candidate != RecipeContent.empty() && candidate.satisfy(chosenStack)) {
                    if (candidate.notConsumed() || candidate instanceof DurabilityContent || slot.durabilityCostPerBatch() > 0) {
                        return candidate;
                    }
                }
            }
        }
        if (slot.durabilityCostPerBatch() > 0 && chosenStack != null && chosenStack.notEmpty()) {
            InputContent base = InputContent.fromStack(chosenStack);
            InputContent durability = DurabilityContent.from(base, slot.durabilityCostPerBatch(), 1L, RecipeContent.MAX_CHANCE);
            if (durability != RecipeContent.empty()) {
                return durability;
            }
        }
        return null;
    }

    private static @Nullable RecipeContent matchOriginalOutput(
        @Nullable RecipeProjection projection,
        int index,
        StackKey res,
        long totalAmount
    ) {
        if (projection == null || projection.outputs().isEmpty()) {
            return null;
        }
        ContentStack<?, ?> stack = CoPilotPaint.stackOf(res, Math.max(1L, totalAmount));
        var projOutputs = projection.outputs();
        if (index >= 0 && index < projOutputs.size()) {
            OutputContent direct = projOutputs.get(index).content();
            if (direct != null
                    && direct != RecipeContent.empty()
                    && (stack == null || stack.isEmpty() || direct.satisfy(stack))) {
                return direct.copyWithAmount(Math.max(1L, totalAmount));
            }
        }
        if (stack != null && stack.notEmpty()) {
            for (ProjectionSlot<OutputContent> projSlot : projOutputs) {
                OutputContent candidate = projSlot.content();
                if (candidate != null && candidate != RecipeContent.empty() && candidate.satisfy(stack)) {
                    return candidate.copyWithAmount(Math.max(1L, totalAmount));
                }
            }
        }
        return null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static @Nullable RecipeContent synthesizeTagContent(
        TagKey<?> tagKey,
        StackKey chosen,
        long amount
    ) {
        try {
            ContentApi api = ContentApi.instance();
            if (!api.hasContentType(chosen.contentTypeId())) {
                return null;
            }
            ContentType contentType = api.getContentType(chosen.contentTypeId());
            if (!api.hasTagType(contentType)) {
                return null;
            }
            TagType tagType = api.getTagType(contentType);
            return InputContent.fromTag(tagType, (TagKey) tagKey, Math.max(1L, amount));
        } catch (RuntimeException | LinkageError ignored) {
            return null;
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

    public static void drawWithoutHotspots(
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
        drawWithoutHotspots(
            canvas,
            node,
            DagLodLevel.Blend.steady(lod),
            state,
            visuals,
            resolver,
            palette,
            theme,
            alpha,
            scroll
        );
    }

    public static void drawWithoutHotspots(
        SceneCanvas canvas,
        DagNodeBox node,
        DagLodLevel.Blend lodBlend,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        WorkbenchThemeMode theme,
        float alpha,
        @Nullable CardScrollOffsets scroll
    ) {
        if (canvas == null || node == null || palette == null) {
            return;
        }
        DagLodLevel.Blend blend = lodBlend == null ? DagLodLevel.Blend.blueprint : lodBlend;
        StepVisuals data = visuals == null ? StepVisuals.empty() : visuals;
        CardState visual = state == null ? CardState.idle : state;
        CardScrollOffsets scrollOffsets = scroll == null ? CardScrollOffsets.zero : scroll;
        float dim = visual.dimmed() ? 0.30f : 1.0f;
        float fade = clampAlpha(alpha) * dim;
        CirrusPalette.StepTint tint = palette.stepTint(node.step());
        WorkbenchThemeMode themeMode = theme == null ? WorkbenchThemeMode.defaultMode() : theme;
        float detail = blend.detail();
        float micro = blend.micro();
        if (detail <= 0.02f) {
            drawMacro(canvas, node, visual, data, resolver, palette, tint, fade);
            return;
        }
        if (detail >= 0.98f) {
            drawCard(canvas, node, visual, data, resolver, palette, tint, themeMode, fade, micro, scrollOffsets);
            return;
        }
        // Smooth macro <-> blueprint crossfade: render shared card plate once at full opacity so
        // the card never dips translucent, then crossfade interior layers with clean stack handoff.
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(1, Math.round(node.width()));
        int height = Math.max(1, Math.round(node.height()));
        drawSharedCardShell(canvas, visual, data, palette, x, y, width, height, fade);
        float macroFade = fade * (1.0f - detail);
        float detailFade = fade * detail;
        boolean prevSuppress = suppressResourceDraws;
        try {
            drawMacroSemanticBorder(canvas, node, visual, tint, x, y, width, height, macroFade);
            suppressResourceDraws = detail >= 0.50f;
            drawMacroContent(canvas, node, data, resolver, palette, tint, x, y, width, height, macroFade);
            suppressResourceDraws = detail < 0.50f;
            drawCardContent(
                canvas,
                node,
                visual,
                data,
                resolver,
                palette,
                tint,
                themeMode,
                x,
                y,
                width,
                height,
                detailFade,
                micro,
                scrollOffsets
            );
        } finally {
            suppressResourceDraws = prevSuppress;
        }
        drawMicroRecipeAccent(canvas, tint, x, y, width, height, fade * micro);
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
        drawWithoutHotspots(canvas, node, lod, state, visuals, resolver, palette, theme, alpha, scroll);
        return new Hotspots(
            node.step() instanceof CycleLoopStep ? expandButton(node) : null,
            node.step() instanceof ProvisionMachineStep ? declareOwnedButton(node) : null
        );
    }

    public static DagHitTester.RectF expandButton(DagNodeBox node) {
        int inset = node.expandedLoop() ? 2 : 1;
        int btnSize = 16;
        int rightPad = 6;
        int topPad = (CycleChamberGeometry.cycleHeaderHeight - btnSize) / 2;
        return new DagHitTester.RectF(
            node.maxX() - inset - rightPad - btnSize,
            node.y() + inset + topPad,
            btnSize,
            btnSize
        );
    }

    public static DagHitTester.RectF focusLoopButton(DagNodeBox node) {
        DagHitTester.RectF expand = expandButton(node);
        int gap = 4;
        return new DagHitTester.RectF(
            expand.x() - gap - expand.width(),
            expand.y(),
            expand.width(),
            expand.height()
        );
    }

    /**
     * Centered bottom-footer machine plate bounds for a collapsed {@link CycleLoopStep} card.
     */
    public static DagHitTester.RectF cycleMachinePlate(DagNodeBox node, int machineCount) {
        int shown = Math.max(0, Math.min(3, machineCount));
        if (shown == 0) {
            return new DagHitTester.RectF(0.0f, 0.0f, 0.0f, 0.0f);
        }
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        int capBottom = y + height - 3;
        int footerY = capBottom - cycleFooterHeight;
        int groupW = shown * cycleMachineIconSize + (shown - 1) * cycleMachineIconGap;
        int plateW = groupW + cycleMachinePlatePadX * 2;
        int plateX = x + (width - plateW) / 2;
        int plateY = footerY + 2;
        return new DagHitTester.RectF(plateX, plateY, plateW, cycleMachinePlateHeight);
    }

    public static Component cycleArchetypeLabel(@Nullable CycleArchetype archetype) {
        if (archetype == null) {
            return Component.translatable(keyCycleRegen);
        }
        return switch (archetype) {
            case selfAmplifying -> Component.translatable(keyCycleSelfAmp);
            case regenerativeCycle -> Component.translatable(keyCycleRegen);
            case coupledChemical -> Component.translatable(keyCycleCoupled);
            case byproductRecycle -> Component.translatable(keyCycleRecycle);
        };
    }

    public static DagHitTester.RectF declareOwnedButton(DagNodeBox node) {
        return new DagHitTester.RectF(
            node.x() + 7.0f,
            node.maxY() - 18.0f,
            Math.max(48.0f, node.width() - 14.0f),
            14.0f
        );
    }

    private static void drawSharedCardShell(
        SceneCanvas canvas,
        CardState state,
        StepVisuals visuals,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        OreUiPaint.raisedCardWithAlpha(canvas, x, y, width, height, palette, state.hovered(), state.selected(), fade);
        drawAdvisoryBorder(canvas, visuals, palette, x, y, width, height, fade);
        if (state.tracedUpstream() || state.tracedDownstream()) {
            int color = state.tracedUpstream() ? palette.edgeUpstreamTrace() : palette.edgeDownstreamTrace();
            canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(color, fade), 1);
        }
    }

    private static void drawMacroSemanticBorder(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        CirrusPalette.StepTint tint,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        if (fade <= 0.01f) {
            return;
        }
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
    }

    public static StepCardContext buildCardContext(
        PlanStep step,
        StepVisuals visuals,
        @Nullable CompiledRecipeGraph graph,
        CardLodTier lod,
        CardSurfaceMode surface,
        boolean darkTheme
    ) {
        CompiledRecipe recipe = null;
        if (graph != null) {
            if (step instanceof CraftStep craft) {
                recipe = recipeOf(graph, craft.recipeKey());
            } else if (step instanceof ConvertStep convert) {
                recipe = recipeOf(graph, convert.conversionRecipeKey());
            }
        }
        long batches = Math.max(1L, visuals.batchCount());
        List<StepCardContext.ResourceEntry> inEntries = new ArrayList<>(visuals.inputAmounts().size());
        for (InputAmount in : visuals.inputAmounts()) {
            long perBatch = Math.max(1L, in.amount() / batches);
            inEntries.add(new StepCardContext.ResourceEntry(in.resource(), in.amount(), perBatch, in.sourceContent(), in.catalyst()));
        }
        List<InputAmount> resolvedOut = resolvedOutputs(visuals);
        List<StepCardContext.ResourceEntry> outEntries = new ArrayList<>(resolvedOut.size());
        for (InputAmount out : resolvedOut) {
            long perBatch = Math.max(1L, out.amount() / batches);
            outEntries.add(new StepCardContext.ResourceEntry(out.resource(), out.amount(), perBatch, out.sourceContent(), out.catalyst()));
        }
        List<StepCardContext.ValueMetric> valueMetrics = new ArrayList<>(visuals.recipeValues().size());
        for (ValueTelemetry vt : visuals.recipeValues()) {
            valueMetrics.add(new StepCardContext.ValueMetric(vt.typeId(), vt.totalAmount(), vt.perBatchAmount()));
        }
        return new StepCardContext(
            step,
            recipe,
            graph,
            inEntries,
            outEntries,
            visuals.catalysts(),
            valueMetrics,
            visuals.machine(),
            visuals.compatibleMachines(),
            visuals.machineSpecialized(),
            visuals.advisory() == null ? RecipeAdvisory.none : visuals.advisory(),
            batches,
            lod,
            surface,
            darkTheme
        );
    }

    static void drawInlineMiniResource(
        SceneCanvas canvas,
        @Nullable StackKey resource,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int size
    ) {
        drawResource(canvas, resource, resolver, palette, x, y, size);
    }

    private static void drawMicroRecipeAccent(
        SceneCanvas canvas,
        CirrusPalette.StepTint tint,
        int x,
        int y,
        int width,
        int height,
        float microAlpha
    ) {
        if (microAlpha <= 0.01f) {
            return;
        }
        canvas.strokeRect(x - 1, y - 1, width + 2, height + 2, withAlpha(tint.borderSelected(), microAlpha * 0.85f), 1);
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
        drawSharedCardShell(canvas, state, visuals, palette, x, y, width, height, fade);
        drawMacroSemanticBorder(canvas, node, state, tint, x, y, width, height, fade);
        drawMacroContent(canvas, node, visuals, resolver, palette, tint, x, y, width, height, fade);
    }

    private static void drawMacroContent(
        SceneCanvas canvas,
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        StepCardContext macroCtx = buildCardContext(
            node.step(),
            visuals,
            null,
            CardLodTier.macro,
            CardSurfaceMode.dagCardRail,
            OreUiPaint.isDark(palette)
        );
        CardMacroRenderer customMacro = StepCardRegistry.instance().resolveMacroRenderer(macroCtx);
        if (customMacro != null && customMacro.render(canvas, macroCtx, x, y, width, height, fade)) {
            return;
        }

        // Pure Swiss Ticket Macro: compact left machine spine (zero indicator bars) + core primary output ONLY
        int inset = 1;
        int innerX = x + inset;
        int innerY = y + inset;
        int innerW = Math.max(20, width - inset * 2);
        int innerH = Math.max(20, height - inset * 2);

        MachineEntry machine = visuals.machine();
        boolean hasMachine = machine != null && !machine.isEmpty();
        int spineW = hasMachine ? Math.min(34, Math.max(24, innerW / 4)) : 0;

        if (spineW > 0 && machine != null) {
            canvas.fill(innerX, innerY, spineW, innerH, withAlpha(OreUiPaint.cardFooter(palette), fade));
            canvas.fill(innerX + spineW - 1, innerY, 1, innerH, withAlpha(OreUiPaint.cardDivider(palette), fade));
            int mDim = Math.min(20, Math.max(14, innerH - 18));
            int mx = innerX + (spineW - 1 - mDim) / 2;
            long batches = Math.max(1L, visuals.batchCount());
            boolean showBatch = batches > 1L && innerH >= 38;
            int totalH = mDim + (showBatch ? 11 : 0);
            int my = innerY + Math.max(2, (innerH - totalH) / 2);
            drawSlot(canvas, palette, mx, my, mDim, fade);
            drawResource(canvas, machine.contentKey().orElse(null), resolver, palette, mx + 1, my + 1, Math.max(10, mDim - 2));
            if (showBatch) {
                String batchText = "\u00d7" + WorkbenchFormatters.formatAmount(batches);
                String fitted = ellipsize(canvas.font(), batchText, Math.max(12, spineW - 4));
                int bw = canvas.font().width(fitted);
                emitText(
                    canvas,
                    fitted,
                    innerX + Math.max(1, (spineW - 1 - bw) / 2),
                    my + mDim + 2,
                    withAlpha(tint.accent(), fade)
                );
            }
        }

        int rightX = innerX + spineW;
        int rightW = Math.max(20, innerW - spineW);
        int pad = 6;
        int slotDim = Math.min(32, Math.max(20, innerH - pad * 2));
        int slotX = rightX + pad;
        int slotY = innerY + Math.max(pad / 2, (innerH - slotDim) / 2);

        StackKey iconRes = visuals.displayedPrimaryOutput() != null
                ? visuals.displayedPrimaryOutput()
                : DagRichTooltips.primaryIconOf(node.step(), visuals);
        long amount = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
        if (amount <= 0L) {
            amount = Math.max(1L, visuals.batchCount());
        }
        drawSlot(canvas, palette, slotX, slotY, slotDim, fade);
        canvas.strokeRect(slotX, slotY, slotDim, slotDim, withAlpha(tint.accent(), fade * 0.72f), 1);
        int iconDim = Math.max(14, slotDim - 4);
        drawResource(
            canvas,
            iconRes,
            resolver,
            palette,
            slotX + (slotDim - iconDim) / 2,
            slotY + (slotDim - iconDim) / 2,
            iconDim
        );

        int infoX = slotX + slotDim + 6;
        int infoW = Math.max(10, rightX + rightW - infoX - pad);
        if (infoW < 18) {
            if (amount > 1L) {
                drawBadge(canvas, amount, rightX + rightW - 3, innerY + innerH - 12, palette, fade, true);
            }
            return;
        }

        List<InputAmount> outs = resolvedOutputs(visuals);
        String qtyText = "\u00d7" + WorkbenchFormatters.formatAmount(amount);
        if (outs.size() > 1) {
            qtyText = qtyText + " +" + (outs.size() - 1);
        }
        Component title = (visuals.outputEquivalence() != null && visuals.outputEquivalence().isGeneralized())
                ? formatEquivalenceTitle(visuals.outputEquivalence(), resolver)
                : iconRes != null
                        ? nameOf(iconRes, resolver)
                        : node.step() instanceof ProvisionMachineStep prov
                                ? machineNameOf(prov.machine(), resolver)
                                : Component.literal(CoPilotPaint.humanizeId(node.stepId()));

        int lineGap = 11;
        int blockY = innerY + Math.max(3, (innerH - (lineGap + 9)) / 2);
        emitText(
            canvas,
            ellipsize(canvas.font(), qtyText, infoW),
            infoX,
            blockY,
            withAlpha(palette.textPrimary(), fade)
        );
        emitText(
            canvas,
            ellipsize(canvas.font(), title.getString(), infoW),
            infoX,
            blockY + lineGap,
            withAlpha(palette.textSecondary(), fade)
        );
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
        float microBlend,
        CardScrollOffsets scroll
    ) {
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(1, Math.round(node.width()));
        int height = Math.max(1, Math.round(node.height()));
        drawSharedCardShell(canvas, state, visuals, palette, x, y, width, height, fade);
        drawCardContent(
            canvas,
            node,
            state,
            visuals,
            resolver,
            palette,
            tint,
            theme,
            x,
            y,
            width,
            height,
            fade,
            microBlend,
            scroll
        );
        drawMicroRecipeAccent(canvas, tint, x, y, width, height, fade * microBlend);
    }

    private static void drawCardContent(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        WorkbenchThemeMode theme,
        int x,
        int y,
        int width,
        int height,
        float fade,
        float microBlend,
        CardScrollOffsets scroll
    ) {
        StepKind kind = StepKind.of(node.step());
        if (kind == StepKind.craft) {
            drawCraftCard(
                canvas,
                node,
                state,
                visuals,
                resolver,
                palette,
                tint,
                theme,
                x,
                y,
                width,
                height,
                fade,
                microBlend,
                scroll
            );
            return;
        }
        int inset = (state.selected() && OreUiPaint.isDark(palette)) ? 2 : 1;
        int innerW = Math.max(0, width - inset * 2);
        int headerY = y + inset;
        int activeHeaderH = kind == StepKind.cycleLoop ? CycleChamberGeometry.cycleHeaderHeight : headerHeight;
        drawBand(canvas, x + inset, headerY, innerW, activeHeaderH, palette, fade, true);

        drawHeaderContent(
            canvas,
            node,
            kind,
            state,
            visuals,
            resolver,
            palette,
            tint,
            x + inset,
            headerY,
            innerW,
            activeHeaderH,
            fade
        );

        int bodyTop = headerY + activeHeaderH + 2;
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
            case craft -> {}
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
                fade,
                scroll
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
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        int x,
        int y,
        int width,
        int bandHeight,
        float fade
    ) {
        int textY = ChromeText.centeredY(y, bandHeight, canvas);
        int leftX = x + (kind == StepKind.cycleLoop ? 7 : 5);
        Component kindLabel;
        int labelX = leftX;
        if (kind != StepKind.cycleLoop && state.cycleStepIndex() >= 0) {
            String seqText = state.cycleBatchesPerIter() > 1L
                    ? "#" + (state.cycleStepIndex() + 1) + "\u00b7\u00d7" + WorkbenchFormatters.formatAmount(state.cycleBatchesPerIter())
                    : "#" + (state.cycleStepIndex() + 1);
            int seqAccent = palette.cycleLoopStep().accent();
            int pillH = Math.max(10, bandHeight - 4);
            int pillY = y + Math.max(1, (bandHeight - pillH) / 2);
            int pillW = canvas.font().width(seqText) + 6;
            canvas.fill(leftX, pillY, pillW, pillH, withAlpha(seqAccent, fade * 0.22f));
            canvas.strokeRect(leftX, pillY, pillW, pillH, withAlpha(seqAccent, fade * 0.78f), 1);
            emitText(canvas, seqText, leftX + 3, ChromeText.centeredY(pillY, pillH, canvas), withAlpha(seqAccent, fade));
            labelX = leftX + pillW + 4;
        }
        if (kind == StepKind.cycleLoop) {
            ChromeButtons.cycleLoop(canvas, leftX, y + (bandHeight - 8) / 2, withAlpha(tint.accent(), fade));
            labelX = leftX + 12;
            kindLabel = visuals.cycleAnalysis() != null
                    ? cycleArchetypeLabel(visuals.cycleAnalysis().archetype())
                    : kindLabel(kind);
        } else {
            kindLabel = kindLabel(kind);
        }
        emitText(canvas, kindLabel, labelX, textY, withAlpha(tint.accent(), fade));
        int afterKind = labelX + canvas.font().width(kindLabel) + 4;
        if (visuals.hardPinned()) {
            ChromeButtons.lock(canvas, afterKind, y + (bandHeight - 7) / 2, 7, withAlpha(palette.ruleHardPin(), fade));
            afterKind += 10;
        }
        int rightEdge = x + width - 5;
        int rightMaxW = Math.max(8, rightEdge - afterKind);
        switch (kind) {
            case acquire -> {
                Component source = acquireLabel(visuals.acquisitionKind());
                String fitted = ellipsize(canvas.font(), source.getString(), rightMaxW);
                emitText(
                    canvas,
                    fitted,
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(acquireColor(visuals.acquisitionKind(), palette), fade)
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
                    emitText(
                        canvas,
                        autoLabel,
                        pillX + 3,
                        ChromeText.centeredY(y + 2, headerHeight - 4, canvas),
                        withAlpha(palette.costS(), fade)
                    );
                    cursorRight = pillX - 4;
                }
                int machineMaxW = Math.max(8, cursorRight - afterKind - 13);
                MachineEntry activeMachine = visuals.machine();
                boolean hasActiveMachine = activeMachine != null && !activeMachine.isEmpty();
                Component machine = !hasActiveMachine
                        ? Component.translatable(keyHandCraft)
                        : machineNameOf(activeMachine, resolver);
                String fitted = ellipsize(canvas.font(), machine.getString(), machineMaxW);
                int textStartX = cursorRight - canvas.font().width(fitted);
                boolean drawIcon = hasActiveMachine && textStartX - 13 >= afterKind;
                if (drawIcon && activeMachine != null) {
                    drawResource(
                        canvas,
                        activeMachine.contentKey().orElse(null),
                        resolver,
                        palette,
                        textStartX - 13,
                        y + Math.max(1, (headerHeight - 10) / 2),
                        10
                    );
                }
                emitText(
                    canvas,
                    fitted,
                    textStartX,
                    textY,
                    withAlpha(palette.textSecondary(), fade)
                );
            }
            case convert -> {
                Component label = Component.translatable(keyReversible);
                String fitted = ellipsize(canvas.font(), label.getString(), rightMaxW);
                emitText(
                    canvas,
                    fitted,
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade)
                );
            }
            case cycleLoop -> {
                WorkbenchThemeMode themeMode = OreUiPaint.themeOf(palette);
                DagHitTester.RectF expand = expandButton(node);
                int bx = Math.round(expand.x());
                int by = Math.round(expand.y());
                int bw = Math.round(expand.width());
                int bh = Math.round(expand.height());
                boolean expandHovered = state != null && state.expandHovered();
                if (fade < 0.99f) {
                    canvas.color(withAlpha(0xFFFFFFFF, fade));
                }
                OreUiPaint.raisedButton(canvas, bx, by, bw, bh, palette, false, expandHovered, false, false);
                var expandIcon = CirrusThemeIcons.resolve(
                    node.expandedLoop()
                            ? CirrusTextures.Icon.Workbench.loopCollapse
                            : CirrusTextures.Icon.Workbench.loopExpand,
                    themeMode
                );
                int expandIconX = bx + (bw - expandIcon.width()) / 2;
                int expandIconY = by + Math.max(1, (bh - 2 - expandIcon.height()) / 2);
                canvas.texture(expandIcon, expandIconX, expandIconY, expandIcon.width(), expandIcon.height());
                if (fade < 0.99f) {
                    canvas.resetColor();
                }
                int textRight = bx - 6;
                if (node.expandedLoop()) {
                    DagHitTester.RectF focusBtn = focusLoopButton(node);
                    int fx = Math.round(focusBtn.x());
                    int fy = Math.round(focusBtn.y());
                    int fw = Math.round(focusBtn.width());
                    int fh = Math.round(focusBtn.height());
                    boolean focusHovered = state != null && state.focusHovered();
                    if (fade < 0.99f) {
                        canvas.color(withAlpha(0xFFFFFFFF, fade));
                    }
                    OreUiPaint.raisedButton(canvas, fx, fy, fw, fh, palette, false, focusHovered, false, false);
                    var focusIcon = CirrusThemeIcons.resolve(CirrusTextures.Icon.Workbench.loopFocus, themeMode);
                    int focusIconX = fx + (fw - focusIcon.width()) / 2;
                    int focusIconY = fy + Math.max(1, (fh - 2 - focusIcon.height()) / 2);
                    canvas.texture(focusIcon, focusIconX, focusIconY, focusIcon.width(), focusIcon.height());
                    if (fade < 0.99f) {
                        canvas.resetColor();
                    }
                    textRight = fx - 6;
                }
                int innerCount = node.step() instanceof CycleLoopStep loop ? loop.singleIterationTemplate().size() : 0;
                Component rounds = innerCount > 0
                        ? Component.translatable(
                            keyCycleStepsRounds,
                            WorkbenchFormatters.formatAmount(visuals.iterations()),
                            innerCount
                        )
                        : Component.translatable(keyIterations, WorkbenchFormatters.formatAmount(visuals.iterations()));
                int maxW = Math.max(8, textRight - afterKind);
                String fitted = ellipsize(canvas.font(), rounds.getString(), maxW);
                emitText(
                    canvas,
                    fitted,
                    textRight - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade)
                );
            }
            case provision -> {
                ProvisionMachineStep provision = (ProvisionMachineStep) node.step();
                Component status = provision.craftedByPredecessorSteps()
                        ? Component.translatable(keyCraftedFirst)
                        : Component.translatable(keyPlayerPrepared);
                String fitted = ellipsize(canvas.font(), status.getString(), rightMaxW);
                emitText(
                    canvas,
                    fitted,
                    rightEdge - canvas.font().width(fitted),
                    textY,
                    withAlpha(palette.textSecondary(), fade)
                );
            }
            case setup -> {
                if (visuals.systemId() != null) {
                    String fitted = ellipsize(
                        canvas.font(),
                        CoPilotPaint.humanizeId(visuals.systemId().toString()),
                        rightMaxW
                    );
                    emitText(
                        canvas,
                        fitted,
                        rightEdge - canvas.font().width(fitted),
                        textY,
                        withAlpha(palette.textSecondary(), fade)
                    );
                }
            }
            case linePull -> {
                if (visuals.lineId() != null) {
                    String fitted = ellipsize(canvas.font(), CoPilotPaint.humanizeId(visuals.lineId()), rightMaxW);
                    emitText(
                        canvas,
                        fitted,
                        rightEdge - canvas.font().width(fitted),
                        textY,
                        withAlpha(palette.textSecondary(), fade)
                    );
                }
            }
        }
    }

    private record AcquireCardGeometry(
        DagHitTester.RectF slotRect,
        DagHitTester.RectF titleRect,
        int row1Y,
        int row2Y,
        int textX,
        int textW,
        String qtyText,
        DagHitTester.@Nullable RectF equivPillRect,
        @Nullable Component equivPillLabel,
        DagHitTester.@Nullable RectF timeRect,
        Component timeLabel
    ) {}

    private static AcquireCardGeometry computeAcquireCardGeometry(
        DagNodeBox node,
        StepVisuals visuals,
        int x,
        int bodyTop,
        int width,
        int bodyHeight,
        @Nullable Font font
    ) {
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyHeight - slotSmall) / 2);
        DagHitTester.RectF slotRect = new DagHitTester.RectF(slotX, slotY, slotSmall, slotSmall);
        int textX = slotX + slotSmall + 6;
        int row2Right = x + width - textInset;
        int textW = Math.max(8, row2Right - textX);
        int row1Y = bodyTop + Math.max(2, (bodyHeight - 20) / 2);
        int row2Y = row1Y + 12;
        DagHitTester.RectF titleRect = new DagHitTester.RectF(textX, row1Y, textW, 9);

        long amount = Math.max(1L, visuals.count());
        String qty = WorkbenchFormatters.formatResourceFlow(visuals.primaryOutput(), amount);
        int afterQty = textX + textWidth(font, qty) + 4;

        ResourceEquivalence eq = visuals.outputEquivalence();
        boolean generalized = eq != null && eq.isGeneralized();
        DagHitTester.RectF equivPillRect = null;
        Component equivPillLabel = null;
        if (generalized && eq != null) {
            Component pill = formatEquivalencePill(eq);
            int pillW = textWidth(font, pill) + 6;
            int pillH = 10;
            if (afterQty + pillW <= row2Right) {
                equivPillRect = new DagHitTester.RectF(afterQty, row2Y - 1, pillW, pillH);
                equivPillLabel = pill;
                afterQty += pillW + 4;
            }
        }

        Component time = formatStepTime(node);
        DagHitTester.RectF timeRect = null;
        if (!time.getString().isEmpty()) {
            int timeW = textWidth(font, time);
            if (afterQty + 2 + timeW <= row2Right) {
                timeRect = new DagHitTester.RectF(row2Right - timeW, row2Y, timeW, 9);
            }
        }
        return new AcquireCardGeometry(
            slotRect,
            titleRect,
            row1Y,
            row2Y,
            textX,
            textW,
            qty,
            equivPillRect,
            equivPillLabel,
            timeRect,
            time
        );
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
        AcquireCardGeometry geom = computeAcquireCardGeometry(node, visuals, x, bodyTop, width, bodyHeight, canvas.font());
        int slotX = Math.round(geom.slotRect().x());
        int slotY = Math.round(geom.slotRect().y());
        ResourceEquivalence eq = visuals.outputEquivalence();
        boolean generalized = eq != null && eq.isGeneralized();
        drawSlot(canvas, palette, slotX, slotY, slotSmall, fade);
        if (generalized) {
            canvas.strokeRect(slotX, slotY, slotSmall, slotSmall, withAlpha(tint.accent(), fade * 0.75f), 1);
        }
        drawResource(canvas, visuals.displayedPrimaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotSmall - 2);
        Component title = titleOf(node, visuals, resolver);
        emitText(
            canvas,
            ellipsize(canvas.font(), title.getString(), geom.textW()),
            geom.textX(),
            geom.row1Y(),
            withAlpha(palette.textPrimary(), fade)
        );
        emitText(canvas, geom.qtyText(), geom.textX(), geom.row2Y(), withAlpha(tint.accent(), fade));
        if (geom.equivPillRect() != null && geom.equivPillLabel() != null) {
            int pillX = Math.round(geom.equivPillRect().x());
            int pillY = Math.round(geom.equivPillRect().y());
            int pillW = Math.round(geom.equivPillRect().width());
            int pillH = Math.round(geom.equivPillRect().height());
            canvas.fill(pillX, pillY, pillW, pillH, withAlpha(tint.accent(), fade * 0.20f));
            canvas.strokeRect(pillX, pillY, pillW, pillH, withAlpha(tint.accent(), fade * 0.65f), 1);
            emitText(canvas, geom.equivPillLabel(), pillX + 3, geom.row2Y(), withAlpha(tint.accent(), fade));
        }
        if (geom.timeRect() != null) {
            emitText(
                canvas,
                geom.timeLabel(),
                Math.round(geom.timeRect().x()),
                geom.row2Y(),
                withAlpha(palette.textMuted(), fade)
            );
        }
    }

    public static CardScrollRegions scrollRegions(
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable Font font
    ) {
        if (node == null || visuals == null) {
            return CardScrollRegions.none;
        }
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        if (node.step() instanceof CycleLoopStep && !node.expandedLoop()) {
            int inset = 1;
            int bodyTop = y + inset + CycleChamberGeometry.cycleHeaderHeight + 2;
            int capBottom = y + height - 3;
            CycleBodyGeometry geom = computeCycleBodyGeometry(x, bodyTop, width, capBottom);
            List<InputAmount> feedEntries = cycleFeedEntries(visuals);
            List<InputAmount> outEntries = cycleOutEntries(visuals);
            CycleWellLayout feedLay = computeCycleWellLayout(
                feedEntries.size(),
                geom.leftX(),
                geom.wellTop(),
                geom.sideW(),
                geom.wellH()
            );
            CycleWellLayout outLay = computeCycleWellLayout(
                outEntries.size(),
                geom.rightX(),
                geom.wellTop(),
                geom.sideW(),
                geom.wellH()
            );
            DagHitTester.RectF feedBox = new DagHitTester.RectF(geom.leftX(), geom.wellTop(), geom.sideW(), geom.wellH());
            DagHitTester.RectF outBox = new DagHitTester.RectF(geom.rightX(), geom.wellTop(), geom.sideW(), geom.wellH());
            return new CardScrollRegions(
                feedBox,
                feedLay.maxScroll(),
                outBox,
                outLay.maxScroll(),
                new DagHitTester.RectF(0, 0, 0, 0),
                0.0f
            );
        }
        if (!(node.step() instanceof CraftStep)) {
            return CardScrollRegions.none;
        }
        StepCardContext ctx = buildCardContext(
            node.step(),
            visuals,
            null,
            CardLodTier.standard,
            CardSurfaceMode.dagCardRail,
            true
        );
        SwissBentoCardGeometry.CraftLayout lay = SwissBentoCardGeometry.computeCraftLayout(
            x,
            y,
            width,
            height,
            ctx,
            StepCardRegistry.instance().compose(ctx),
            font
        );
        return new CardScrollRegions(
            lay.inputWellRect(),
            lay.inputMaxScroll(),
            lay.outputWellRect(),
            lay.outputMaxScroll(),
            lay.valueBandRect(),
            lay.valueMaxScroll(),
            lay.extensionRailRect(),
            lay.extensionMaxScroll()
        );
    }

    public static MachineDisplayRegions machineDisplayRegions(
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        @Nullable Font font
    ) {
        if (node == null
                || visuals == null
                || !(node.step() instanceof CraftStep)
                || (visuals.machine() == null && visuals.compatibleMachines().isEmpty())) {
            return MachineDisplayRegions.none;
        }
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        // Header machine label is intentionally read-only so accidental hover/scroll over the header never switches machines.
        DagHitTester.RectF headerBox = new DagHitTester.RectF(0f, 0f, 0f, 0f);
        StepCardContext ctx = buildCardContext(
            node.step(),
            visuals,
            null,
            CardLodTier.standard,
            CardSurfaceMode.dagCardRail,
            true
        );
        SwissBentoCardGeometry.CraftLayout lay = SwissBentoCardGeometry.computeCraftLayout(
            x,
            y,
            width,
            height,
            ctx,
            StepCardRegistry.instance().compose(ctx),
            font
        );
        return new MachineDisplayRegions(headerBox, lay.machineSlotRect());
    }

    /**
     * Hit-tests granular interactive/tooltip sub-regions inside a DAG card using the exact same geometry
     * and scroll offsets as rendering. Returns {@code null} when the pointer is over neutral card chrome.
     */
    public enum ExpandedCycleChromeRegion {
        header,
        feedBayHeader,
        catalystBayHeader,
        outputBayHeader,
        returnBusHeader
    }

    /**
     * World-space bounds of an expanded {@link CycleLoopStep} compound chamber's top header bar.
     */
    public static DagHitTester.RectF expandedCycleHeaderBounds(DagNodeBox node) {
        return new DagHitTester.RectF(
            node.x(),
            node.y(),
            Math.max(24.0f, node.width()),
            CycleChamberGeometry.topBarHeight + 1.0f
        );
    }

    /**
     * Hit-tests the dedicated chrome tooltip zones of an expanded {@link CycleLoopStep} subgraph
     * (top header bar, terminal bay headers, and bottom return-carrier strip label).
     * Returns {@code null} over blank chamber interior so hovering empty space never triggers a tooltip.
     */
    public static @Nullable ExpandedCycleChromeRegion hitTestExpandedCycleChrome(
        DagNodeBox node,
        StepVisuals visuals,
        float worldX,
        float worldY
    ) {
        if (node == null || !node.expandedLoop() || !(node.step() instanceof CycleLoopStep)) {
            return null;
        }
        if (expandedCycleHeaderBounds(node).contains(worldX, worldY)) {
            return ExpandedCycleChromeRegion.header;
        }
        CycleTopologyModel.Analysis cycle = visuals == null ? null : visuals.cycleAnalysis();
        if (cycle == null) {
            return null;
        }
        CycleChamberGeometry.ChamberLayout chamber = CycleChamberGeometry.compute(node, cycle);
        if (hitBayHeader(chamber.leftBay(), worldX, worldY)) {
            return ExpandedCycleChromeRegion.feedBayHeader;
        }
        if (hitBayHeader(chamber.catalystBay(), worldX, worldY)) {
            return ExpandedCycleChromeRegion.catalystBayHeader;
        }
        if (hitBayHeader(chamber.rightBay(), worldX, worldY)) {
            return ExpandedCycleChromeRegion.outputBayHeader;
        }
        if (chamber.busHeight() > 12 && !cycle.returnArcs().isEmpty()) {
            float labelX = Math.round(node.x()) + 6.0f;
            float labelY = chamber.busTop() + 1.0f;
            if (worldX >= labelX && worldX <= labelX + 108.0f && worldY >= labelY && worldY <= labelY + 14.0f) {
                return ExpandedCycleChromeRegion.returnBusHeader;
            }
        }
        return null;
    }

    private static boolean hitBayHeader(CycleChamberGeometry.@Nullable BayRect bay, float worldX, float worldY) {
        if (bay == null) {
            return false;
        }
        return worldX >= bay.x()
                && worldX <= bay.maxX()
                && worldY >= bay.y()
                && worldY <= bay.y() + CycleChamberGeometry.terminalHeaderHeight + 1;
    }

    public static @Nullable CardSubRegion hitTestSubRegion(
        DagNodeBox node,
        StepVisuals visuals,
        CardScrollOffsets scroll,
        @Nullable Font font,
        float worldX,
        float worldY
    ) {
        if (node == null || visuals == null) {
            return null;
        }
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        if (worldX < x || worldX > x + width || worldY < y || worldY > y + height) {
            return null;
        }
        CardScrollOffsets safeScroll = scroll == null ? CardScrollOffsets.zero : scroll;
        StepKind kind = StepKind.of(node.step());
        if (kind == StepKind.craft) {
            return hitTestCraftSubRegion(node, visuals, safeScroll, font, x, y, width, height, worldX, worldY);
        }
        int inset = (kind == StepKind.cycleLoop && node.expandedLoop()) ? 2 : 1;
        int activeHeaderH = kind == StepKind.cycleLoop ? CycleChamberGeometry.cycleHeaderHeight : headerHeight;
        int headerY = y + inset;
        int bodyTop = headerY + activeHeaderH + 2;
        int capBottom = y + height - 3;
        int bodyH = Math.max(16, capBottom - bodyTop);
        if (worldY < bodyTop) {
            if (!(kind == StepKind.cycleLoop && node.expandedLoop())
                    && worldX >= x + inset
                    && worldX <= x + width - inset
                    && worldY >= headerY
                    && worldY <= headerY + activeHeaderH) {
                return new CardSubRegion.CardHeader();
            }
            return null;
        }

        return switch (kind) {
            case craft -> null;
            case acquire -> hitTestAcquireCard(node, visuals, x, bodyTop, width, bodyH, font, worldX, worldY);
            case linePull -> hitTestLinePullCard(node, visuals, x, bodyTop, width, bodyH, font, worldX, worldY);
            case convert -> hitTestConvertSubRegion(visuals, x, bodyTop, width, capBottom, worldX, worldY);
            case cycleLoop -> node.expandedLoop()
                    ? hitTestExpandedCycleBaySlot(node, visuals, worldX, worldY)
                    : hitTestCycleSubRegion(node, visuals, safeScroll, font, x, bodyTop, width, capBottom, worldX, worldY);
            case provision -> hitTestProvisionSubRegion(node, font, x, bodyTop, width, worldX, worldY);
            case setup -> hitTestSetupSubRegion(node, visuals, font, x, bodyTop, width, capBottom, worldX, worldY);
        };
    }

    private static @Nullable CardSubRegion hitTestExpandedCycleBaySlot(
        DagNodeBox node,
        StepVisuals visuals,
        float worldX,
        float worldY
    ) {
        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        if (cycle == null) {
            return null;
        }
        CycleChamberGeometry.ChamberLayout chamber = CycleChamberGeometry.compute(node, cycle);
        int dim = CycleChamberGeometry.terminalSlotSize;
        for (int i = 0; i < chamber.leftAnchors().size(); i++) {
            CycleChamberGeometry.PortAnchor a = chamber.leftAnchors().get(i);
            if (worldX >= a.itemX() && worldX <= a.itemX() + dim && worldY >= a.itemY() && worldY <= a.itemY() + dim) {
                return new CardSubRegion.ResourceSlot(a.port().resource(), a.port().perIterAmount(), SlotRole.feed, i);
            }
        }
        for (int i = 0; i < chamber.catalystAnchors().size(); i++) {
            CycleChamberGeometry.PortAnchor a = chamber.catalystAnchors().get(i);
            if (worldX >= a.itemX() && worldX <= a.itemX() + dim && worldY >= a.itemY() && worldY <= a.itemY() + dim) {
                SlotRole role = a.port().role() == CycleTopologyModel.PortRole.seed ? SlotRole.seed : SlotRole.catalyst;
                return new CardSubRegion.ResourceSlot(a.port().resource(), a.port().perIterAmount(), role, i);
            }
        }
        for (int i = 0; i < chamber.rightAnchors().size(); i++) {
            CycleChamberGeometry.PortAnchor a = chamber.rightAnchors().get(i);
            if (worldX >= a.itemX() && worldX <= a.itemX() + dim && worldY >= a.itemY() && worldY <= a.itemY() + dim) {
                return new CardSubRegion.ResourceSlot(a.port().resource(), a.port().totalAmount(), SlotRole.output, i);
            }
        }
        return null;
    }

    /**
     * Exact world-space bounds of the single centered slot inside a Swiss Bento input/output well.
     * Shared by both {@link #drawSingleBentoSlot} and {@link #hitTestCraftSubRegion}.
     */
    static DagHitTester.RectF singleBentoSlotRect(DagHitTester.RectF wellRect) {
        int x = Math.round(wellRect.x());
        int y = Math.round(wellRect.y());
        int width = Math.round(wellRect.width());
        int height = Math.round(wellRect.height());
        int slotDim = (width >= 22 && height >= 22) ? 20 : 18;
        int sx = x + Math.max(0, (width - slotDim) / 2);
        int sy = y + Math.max(0, (height - slotDim) / 2);
        return new DagHitTester.RectF(sx, sy, slotDim, slotDim);
    }

    /**
     * Tight world-space hit-box centered on the pixel chevron inside the IO flow bridge.
     */
    static DagHitTester.RectF flowBridgeHitRect(DagHitTester.RectF bridgeRect, IoTopologyMode topology) {
        float cx = Math.round(bridgeRect.x()) + Math.round(bridgeRect.width()) / 2.0f;
        float cy = Math.round(bridgeRect.y()) + Math.round(bridgeRect.height()) / 2.0f;
        if (topology == IoTopologyMode.dualHeavyStacked) {
            float hitW = Math.min(bridgeRect.width(), 24.0f);
            float hitH = Math.min(bridgeRect.height(), 10.0f);
            return new DagHitTester.RectF(cx - hitW * 0.5f, cy - hitH * 0.5f, hitW, hitH);
        }
        float hitW = Math.min(bridgeRect.width(), 14.0f);
        float hitH = Math.min(bridgeRect.height(), 16.0f);
        return new DagHitTester.RectF(cx - hitW * 0.5f, cy - hitH * 0.5f, hitW, hitH);
    }

    /**
     * Exact world-space bounds of the {@code Family · N} equivalence pill inside a CraftStep header,
     * or {@code null} when the step is not generalized or the pill does not fit.
     */
    static DagHitTester.@Nullable RectF craftHeaderFamilyPillRect(
        SwissBentoCardGeometry.CraftLayout lay,
        StepVisuals visuals,
        int cycleSeqWidth,
        @Nullable Font font
    ) {
        ResourceEquivalence craftEq = visuals.outputEquivalence();
        if (craftEq == null || !craftEq.isGeneralized()) {
            return null;
        }
        int hx = Math.round(lay.headerRect().x());
        int hy = Math.round(lay.headerRect().y());
        int hw = Math.round(lay.headerRect().width());
        int hh = Math.round(lay.headerRect().height());
        int cursorLeft = hx + 4 + Math.max(0, cycleSeqWidth) + (visuals.hardPinned() ? 9 : 0);
        int cursorRight = hx + hw - 4;
        if (visuals.auto()) {
            Component autoLabel = Component.translatable(keyAuto);
            int autoW = textWidth(font, autoLabel) + 4;
            if (cursorRight - autoW - 4 > cursorLeft) {
                cursorRight = cursorRight - autoW - 3;
            }
        }
        Component famLabel = Component.translatable(
            "cirrus.ui.workbench.flow.node.equiv_pill_family",
            craftEq.acceptedMembers().size()
        );
        int pillW = textWidth(font, famLabel) + 4;
        if (cursorRight - pillW - 4 > cursorLeft) {
            int pillX = cursorRight - pillW;
            return new DagHitTester.RectF(pillX, hy + 2, pillW, Math.max(8, hh - 4));
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestCraftSubRegion(
        DagNodeBox node,
        StepVisuals visuals,
        CardScrollOffsets scroll,
        @Nullable Font font,
        int x,
        int y,
        int width,
        int height,
        float worldX,
        float worldY
    ) {
        StepCardContext ctx = buildCardContext(
            node.step(),
            visuals,
            null,
            CardLodTier.standard,
            CardSurfaceMode.dagCardRail,
            true
        );
        SwissBentoCardGeometry.CraftLayout lay = SwissBentoCardGeometry.computeCraftLayout(
            x,
            y,
            width,
            height,
            ctx,
            StepCardRegistry.instance().compose(ctx),
            font
        );

        // Header: dedicated [Family · N] pill gets its own interactive equivalence tooltip; rest of header shows step summary.
        if (lay.headerRect().contains(worldX, worldY)) {
            ResourceEquivalence craftEq = visuals.outputEquivalence();
            DagHitTester.RectF famPill = craftHeaderFamilyPillRect(lay, visuals, 0, font);
            if (craftEq != null && famPill != null && famPill.contains(worldX, worldY)) {
                return new CardSubRegion.EquivalenceBadge(craftEq);
            }
            return new CardSubRegion.CardHeader();
        }

        // Left Swiss Machine Spine: machine anchor & compact catalyst slot (blank spine area returns null).
        MachineEntry machine = visuals.machine();
        if (machine != null && !machine.isEmpty() && lay.machineSlotRect().contains(worldX, worldY)) {
            return new CardSubRegion.MachineAnchor(machine);
        }
        if (!visuals.catalysts().isEmpty() && lay.catalystSlotRect().contains(worldX, worldY)) {
            return new CardSubRegion.ResourceSlot(visuals.catalysts().get(0), 1L, SlotRole.catalyst, 0);
        }

        // IO Body: tight chevron flow bridge, exact slot bounds inside input/output wells.
        if (flowBridgeHitRect(lay.flowBridgeRect(), lay.topology()).contains(worldX, worldY)) {
            return new CardSubRegion.FlowBridge();
        }
        List<InputAmount> inList = visuals.inputAmounts();
        List<InputAmount> outList = resolvedOutputs(visuals);
        if (lay.inputWellRect().contains(worldX, worldY)) {
            if (lay.topology() == IoTopologyMode.symmetricPair && !inList.isEmpty()) {
                if (singleBentoSlotRect(lay.inputWellRect()).contains(worldX, worldY)) {
                    InputAmount first = inList.get(0);
                    return new CardSubRegion.ResourceSlot(first.resource(), first.amount(), SlotRole.input, 0);
                }
                return null;
            }
            CardSubRegion inHit = hitTestSlotGrid(
                inList,
                SlotRole.input,
                Math.round(lay.inputWellRect().x()),
                Math.round(lay.inputWellRect().y()),
                Math.round(lay.inputWellRect().width()),
                Math.round(lay.inputWellRect().height()),
                inList.size() <= 1,
                true,
                scroll.inputScrollY(),
                worldX,
                worldY
            );
            if (inHit != null) {
                return inHit;
            }
        }
        if (lay.outputWellRect().contains(worldX, worldY)) {
            if (outList.size() == 1) {
                if (singleBentoSlotRect(lay.outputWellRect()).contains(worldX, worldY)) {
                    InputAmount only = outList.get(0);
                    return new CardSubRegion.ResourceSlot(only.resource(), only.amount(), SlotRole.output, 0);
                }
                return null;
            }
            CardSubRegion outHit = hitTestSlotGrid(
                outList,
                SlotRole.output,
                Math.round(lay.outputWellRect().x()),
                Math.round(lay.outputWellRect().y()),
                Math.round(lay.outputWellRect().width()),
                Math.round(lay.outputWellRect().height()),
                false,
                true,
                scroll.outputScrollY(),
                worldX,
                worldY
            );
            if (outHit != null) {
                return outHit;
            }
        }

        // Full-width unified ValueType band (Time ALWAYS #1): exact pill X/Y & horizontal clip bounds only!
        if (lay.hasValues() && lay.valueBandRect().contains(worldX, worldY)) {
            int vx = Math.round(lay.valueBandRect().x());
            int vy = Math.round(lay.valueBandRect().y());
            int vw = Math.round(lay.valueBandRect().width());
            int vh = Math.round(lay.valueBandRect().height());
            int innerLeft = vx + 5;
            int stripW = Math.max(8, vw - 10);
            int stripH = Math.min(ValueTypeGaugeRenderer.dagPillHeight, vh - 3);
            List<ValueTelemetry> values = visuals.recipeValues();
            if (!values.isEmpty() && stripW >= 20) {
                int[] widths = new int[values.size()];
                int totalW = 0;
                for (int i = 0; i < values.size(); i++) {
                    ValueTelemetry t = values.get(i);
                    ValueTypeGaugeRenderer.ValueEntry entry = new ValueTypeGaugeRenderer.ValueEntry(
                        t.typeId().toString(),
                        t.totalAmount(),
                        ValueTypeGaugeRenderer.Direction.neutral,
                        1.0f
                    );
                    int pw = ValueTypeGaugeRenderer.measureDagPillWidth(font, entry);
                    widths[i] = pw;
                    if (i > 0) {
                        totalW += ValueTypeGaugeRenderer.dagPillGap;
                    }
                    totalW += pw;
                }
                boolean scrollable = totalW > stripW;
                int pillY = vy + 2;
                int pillH = scrollable ? Math.max(9, stripH - 4) : stripH;
                if (worldY >= pillY && worldY <= pillY + pillH && worldX >= innerLeft && worldX <= innerLeft + stripW) {
                    int maxScroll = Math.max(0, totalW - stripW);
                    float clamped = Math.max(0.0f, Math.min(maxScroll, scroll.valueScrollX()));
                    int cursor = innerLeft - Math.round(clamped);
                    for (int i = 0; i < values.size(); i++) {
                        int pw = widths[i];
                        int clippedLeft = Math.max(innerLeft, cursor);
                        int clippedRight = Math.min(innerLeft + stripW, cursor + pw);
                        if (clippedRight > clippedLeft && worldX >= clippedLeft && worldX <= clippedRight) {
                            return new CardSubRegion.ValuePill(values.get(i), i);
                        }
                        cursor += pw + ValueTypeGaugeRenderer.dagPillGap;
                    }
                }
            }
            return null;
        }

        // Full-width horizontal scrollable Extension Rail (Growing API tiles): exact tile X/Y & clip bounds only!
        if (lay.hasExtensions() && lay.extensionRailRect().contains(worldX, worldY)) {
            int rx = Math.round(lay.extensionRailRect().x());
            int ry = Math.round(lay.extensionRailRect().y());
            int rw = Math.round(lay.extensionRailRect().width());
            int rh = Math.round(lay.extensionRailRect().height());
            int railLeft = rx + 4;
            int innerW = Math.max(8, rw - 8);
            boolean scrollable = lay.extensionMaxScroll() > 0.5f;
            int barH = scrollable ? 3 : 0;
            int chipH = Math.max(11, Math.min(CardExtensionTileRenderer.railChipHeight, rh - 3 - barH));
            int chipY = ry + 2;
            if (worldY >= chipY && worldY <= chipY + chipH && worldX >= railLeft && worldX <= railLeft + innerW) {
                float clamped = Math.max(0.0f, Math.min(lay.extensionMaxScroll(), scroll.extensionScrollX()));
                int scrollPx = Math.round(clamped);
                List<SwissBentoCardGeometry.ExtensionPlacement> placements = lay.extensionPlacements();
                for (int i = 0; i < placements.size(); i++) {
                    SwissBentoCardGeometry.ExtensionPlacement p = placements.get(i);
                    int tx = railLeft + p.relX() - scrollPx;
                    int clippedLeft = Math.max(railLeft, tx);
                    int clippedRight = Math.min(railLeft + innerW, tx + p.width());
                    if (clippedRight > clippedLeft && worldX >= clippedLeft && worldX <= clippedRight) {
                        if (p.tile().id().equals(StepCardRegistry.builtinAdvisoryExtensionId)
                                && visuals.advisory() != null
                                && visuals.advisory() != RecipeAdvisory.none) {
                            return new CardSubRegion.AdvisoryTag(visuals.advisory());
                        }
                        return new CardSubRegion.ExtensionTile(p.tile(), i);
                    }
                }
            }
            return null;
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestSlotGrid(
        List<InputAmount> entries,
        SlotRole role,
        int x,
        int y,
        int width,
        int height,
        boolean centerSingle,
        boolean drawFrame,
        float scrollY,
        float worldX,
        float worldY
    ) {
        if (entries == null || entries.isEmpty() || width < 14 || height < 14) {
            return null;
        }
        int pad = drawFrame ? 3 : 0;
        int innerX = x + pad;
        int innerY = y + pad;
        int innerW = Math.max(18, width - pad * 2);
        int innerH = Math.max(18, height - pad * 2);
        if (worldX < innerX || worldX > innerX + innerW || worldY < innerY || worldY > innerY + innerH) {
            return null;
        }
        int cellDim = 18;
        int gap = 2;
        int step = cellDim + gap;
        int cols = Math.max(1, (innerW + gap) / step);
        int rows = (entries.size() + cols - 1) / cols;
        int contentH = rows * cellDim + Math.max(0, rows - 1) * gap;
        boolean scrollable = drawFrame && contentH > innerH;
        int barW = 5;
        int barGap = 2;
        if (scrollable) {
            cols = Math.max(1, (Math.max(18, innerW - barW - barGap) + gap) / step);
            rows = (entries.size() + cols - 1) / cols;
            contentH = rows * cellDim + Math.max(0, rows - 1) * gap;
        }
        int contentW = scrollable ? Math.max(18, innerW - barW - barGap) : innerW;
        if (worldX > innerX + contentW) {
            return null;
        }
        int maxScroll = Math.max(0, contentH - innerH);
        float clampedScroll = Math.max(0.0f, Math.min(maxScroll, scrollY));
        int scrollPx = Math.round(clampedScroll);
        int startY = scrollable ? innerY - scrollPx : innerY + Math.max(0, (innerH - contentH) / 2);

        for (int i = 0; i < entries.size(); i++) {
            int row = i / cols;
            int col = i % cols;
            int sy = startY + row * step;
            if (sy + cellDim < innerY || sy > innerY + innerH) {
                continue;
            }
            int sx = (centerSingle && entries.size() == 1)
                    ? innerX + Math.max(0, (contentW - cellDim) / 2)
                    : innerX + col * step;
            if (worldX >= sx && worldX <= sx + cellDim && worldY >= sy && worldY <= sy + cellDim) {
                InputAmount item = entries.get(i);
                return new CardSubRegion.ResourceSlot(item.resource(), item.amount(), role, i);
            }
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestAcquireCard(
        DagNodeBox node,
        StepVisuals visuals,
        int x,
        int bodyTop,
        int width,
        int bodyHeight,
        @Nullable Font font,
        float worldX,
        float worldY
    ) {
        AcquireCardGeometry geom = computeAcquireCardGeometry(node, visuals, x, bodyTop, width, bodyHeight, font);
        if (visuals.primaryOutput() != null && geom.slotRect().contains(worldX, worldY)) {
            return new CardSubRegion.ResourceSlot(visuals.primaryOutput(), Math.max(1L, visuals.count()), SlotRole.acquireTarget, 0);
        }
        ResourceEquivalence eq = visuals.outputEquivalence();
        if (eq != null && eq.isGeneralized() && geom.equivPillRect() != null && geom.equivPillRect().contains(worldX, worldY)) {
            return new CardSubRegion.EquivalenceBadge(eq);
        }
        if (geom.timeRect() != null && geom.timeRect().contains(worldX, worldY)) {
            return new CardSubRegion.StepTime(
                node.step().stepCost().humanActiveSeconds(),
                node.step().stepCost().passiveWaitSeconds()
            );
        }
        if (geom.titleRect().contains(worldX, worldY)) {
            return new CardSubRegion.CardHeader();
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestLinePullCard(
        DagNodeBox node,
        StepVisuals visuals,
        int x,
        int bodyTop,
        int width,
        int bodyHeight,
        @Nullable Font font,
        float worldX,
        float worldY
    ) {
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyHeight - slotSmall) / 2);
        if (visuals.primaryOutput() != null
                && worldX >= slotX
                && worldX <= slotX + slotSmall
                && worldY >= slotY
                && worldY <= slotY + slotSmall) {
            return new CardSubRegion.ResourceSlot(visuals.primaryOutput(), Math.max(1L, visuals.count()), SlotRole.linePullTarget, 0);
        }
        int textX = slotX + slotSmall + 6;
        int rightEdge = x + width - textInset;
        int textW = Math.max(8, rightEdge - textX);
        if (worldX >= textX && worldX <= textX + textW && worldY >= bodyTop + 6 && worldY <= bodyTop + 15) {
            return new CardSubRegion.CardHeader();
        }
        Component time = formatStepTime(node);
        if (!time.getString().isEmpty()) {
            long amount = Math.max(1L, visuals.count());
            String qty = WorkbenchFormatters.formatResourceFlow(visuals.primaryOutput(), amount);
            int timeW = textWidth(font, time);
            if (textX + textWidth(font, qty) + 6 + timeW <= rightEdge) {
                int timeX = rightEdge - timeW;
                if (worldX >= timeX && worldX <= rightEdge && worldY >= bodyTop + 21 && worldY <= bodyTop + 30) {
                    return new CardSubRegion.StepTime(
                        node.step().stepCost().humanActiveSeconds(),
                        node.step().stepCost().passiveWaitSeconds()
                    );
                }
            }
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestConvertSubRegion(
        StepVisuals visuals,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        float worldX,
        float worldY
    ) {
        int bodyH = Math.max(20, capBottom - bodyTop);
        int slotY = bodyTop + Math.max(1, (bodyH - slotSmall) / 2);
        int leftX = x + textInset;
        int rightX = x + width - textInset - slotSmall;
        StackKey inRes = visuals.inputs().isEmpty() ? null : visuals.inputs().get(0);
        long inAmt = visuals.inputAmounts().isEmpty() ? Math.max(1L, visuals.batchCount()) : visuals.inputAmounts().get(0).amount();
        long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : Math.max(1L, visuals.batchCount());
        if (inRes != null && worldX >= leftX && worldX <= leftX + slotSmall && worldY >= slotY && worldY <= slotY + slotSmall) {
            return new CardSubRegion.ResourceSlot(inRes, inAmt, SlotRole.input, 0);
        }
        if (visuals.primaryOutput() != null
                && worldX >= rightX
                && worldX <= rightX + slotSmall
                && worldY >= slotY
                && worldY <= slotY + slotSmall) {
            return new CardSubRegion.ResourceSlot(visuals.primaryOutput(), outAmt, SlotRole.output, 0);
        }
        float midX = x + width * 0.5f;
        float midY = bodyTop + bodyH * 0.5f;
        if (worldX >= midX - 9.0f && worldX <= midX + 9.0f && worldY >= midY - 7.0f && worldY <= midY + 7.0f) {
            return new CardSubRegion.FlowBridge();
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestCycleSubRegion(
        DagNodeBox node,
        StepVisuals visuals,
        CardScrollOffsets scroll,
        @Nullable Font font,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        float worldX,
        float worldY
    ) {
        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        CycleBodyGeometry geom = computeCycleBodyGeometry(x, bodyTop, width, capBottom);
        if (worldY >= geom.footerY()) {
            int machineCount = cycle == null ? 0 : Math.min(3, cycle.distinctMachines().size());
            int plateLeft = geom.centerX() + geom.centerW() / 2;
            if (cycle != null && machineCount > 0) {
                DagHitTester.RectF plate = cycleMachinePlate(node, machineCount);
                plateLeft = Math.round(plate.x());
                if (plate.contains(worldX, worldY)) {
                    int pitch = cycleMachineIconSize + cycleMachineIconGap;
                    int idx = Math.max(
                        0,
                        Math.min(machineCount - 1, (int) ((worldX - (plate.x() + cycleMachinePlatePadX)) / pitch))
                    );
                    return new CardSubRegion.MachineAnchor(cycle.distinctMachines().get(idx));
                }
            }
            Component time = formatStepTime(node);
            if (!time.getString().isEmpty()) {
                int leftEdge = x + textInset;
                int rightEdge = x + width - textInset;
                int timeMaxW;
                if (machineCount > 0) {
                    timeMaxW = Math.max(8, plateLeft - 4 - leftEdge);
                } else {
                    String rightFoot = (cycle != null && cycle.primaryNetPerIter() > 0L)
                            ? "+" + Component.translatable(
                                keyCyclePerRound,
                                WorkbenchFormatters.formatAmount(cycle.primaryNetPerIter())
                            ).getString()
                            : "";
                    int rawRightW = rightFoot.isEmpty() ? 0 : textWidth(font, rightFoot) + 6;
                    timeMaxW = Math.max(8, rightEdge - leftEdge - rawRightW);
                }
                int exactTimeW = Math.min(timeMaxW, textWidth(font, time));
                int footTextY = geom.footerY() + 1 + Math.max(0, (cycleFooterHeight - 1 - 9) / 2);
                if (worldX >= leftEdge
                        && worldX <= leftEdge + exactTimeW
                        && worldY >= footTextY
                        && worldY <= footTextY + 9) {
                    return new CardSubRegion.StepTime(
                        node.step().stepCost().humanActiveSeconds(),
                        node.step().stepCost().passiveWaitSeconds()
                    );
                }
            }
            return null;
        }

        if (cycle != null) {
            List<InputAmount> feedEntries = cycleFeedEntries(visuals);
            CardSubRegion feedHit = hitTestCycleWell(
                feedEntries,
                SlotRole.feed,
                geom.leftX(),
                geom.wellTop(),
                geom.sideW(),
                geom.wellH(),
                scroll.inputScrollY(),
                worldX,
                worldY
            );
            if (feedHit != null) {
                return feedHit;
            }
            List<InputAmount> outEntries = cycleOutEntries(visuals);
            CardSubRegion outHit = hitTestCycleWell(
                outEntries,
                SlotRole.output,
                geom.rightX(),
                geom.wellTop(),
                geom.sideW(),
                geom.wellH(),
                scroll.outputScrollY(),
                worldX,
                worldY
            );
            if (outHit != null) {
                return outHit;
            }
            int centerMidX = geom.centerX() + geom.centerW() / 2;
            int seedY = geom.wellTop() + 2;
            if (!cycle.workingSeeds().isEmpty()) {
                int shownSeeds = Math.min(2, cycle.workingSeeds().size());
                int sDim = 16;
                int sGap = 3;
                int totalSW = shownSeeds * sDim + (shownSeeds - 1) * sGap;
                int sx = centerMidX - totalSW / 2;
                for (int i = 0; i < shownSeeds; i++) {
                    int curX = sx + i * (sDim + sGap);
                    if (worldX >= curX && worldX <= curX + sDim && worldY >= seedY && worldY <= seedY + sDim) {
                        CycleTopologyModel.ResourceFlow seed = cycle.workingSeeds().get(i);
                        return new CardSubRegion.ResourceSlot(seed.resource(), seed.seedAmount(), SlotRole.seed, i);
                    }
                }
            }
            if (worldX >= geom.centerX()
                    && worldX <= geom.centerX() + geom.centerW()
                    && worldY >= seedY + 18
                    && worldY <= geom.wellTop() + geom.wellH()) {
                return new CardSubRegion.FlowBridge();
            }
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestCycleWell(
        List<InputAmount> entries,
        SlotRole role,
        int x,
        int y,
        int width,
        int height,
        float scrollY,
        float worldX,
        float worldY
    ) {
        if (entries.isEmpty()) {
            return null;
        }
        CycleWellLayout lay = computeCycleWellLayout(entries.size(), x, y, width, height);
        if (worldX < lay.innerX()
                || worldX > lay.innerX() + lay.contentW()
                || worldY < lay.innerY()
                || worldY > lay.innerY() + lay.innerH()) {
            return null;
        }
        float clampedScroll = Math.max(0.0f, Math.min(lay.maxScroll(), scrollY));
        int startY = lay.scrollable() ? lay.innerY() - Math.round(clampedScroll) : lay.baseStartY();
        for (int i = 0; i < entries.size(); i++) {
            int c = i % lay.cols();
            int r = i / lay.cols();
            int sx = lay.startX() + c * lay.step();
            int sy = startY + r * lay.step();
            if (sy + lay.cell() <= lay.innerY() || sy >= lay.innerY() + lay.innerH()) {
                continue;
            }
            if (worldX >= sx && worldX <= sx + lay.cell() && worldY >= sy && worldY <= sy + lay.cell()) {
                InputAmount item = entries.get(i);
                return new CardSubRegion.ResourceSlot(item.resource(), item.amount(), role, i);
            }
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestProvisionSubRegion(
        DagNodeBox node,
        @Nullable Font font,
        int x,
        int bodyTop,
        int width,
        float worldX,
        float worldY
    ) {
        ProvisionMachineStep provision = (ProvisionMachineStep) node.step();
        DagHitTester.RectF owned = declareOwnedButton(node);
        int oy = Math.round(owned.y());
        int bodyH = Math.max(22, oy - 3 - bodyTop);
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyH - slotLarge) / 2);
        if (worldX >= slotX && worldX <= slotX + slotLarge && worldY >= slotY && worldY <= slotY + slotLarge) {
            return new CardSubRegion.MachineAnchor(provision.machine());
        }
        int textX = slotX + slotLarge + 6;
        int rightEdge = x + width - textInset;
        int textW = Math.max(8, rightEdge - textX);
        if (worldX >= textX && worldX <= textX + textW && worldY >= bodyTop + 4 && worldY <= bodyTop + 13) {
            return new CardSubRegion.CardHeader();
        }
        Component time = formatStepTime(node);
        if (!time.getString().isEmpty()) {
            Component buildCount = CirrusLangs.Workbench.Flow.buildCount
                    .get(WorkbenchFormatters.formatAmount(provision.countToBuild()));
            int timeW = textWidth(font, time);
            if (textX + textWidth(font, buildCount) + 6 + timeW <= rightEdge) {
                int timeX = rightEdge - timeW;
                if (worldX >= timeX && worldX <= rightEdge && worldY >= bodyTop + 17 && worldY <= bodyTop + 26) {
                    return new CardSubRegion.StepTime(
                        node.step().stepCost().humanActiveSeconds(),
                        node.step().stepCost().passiveWaitSeconds()
                    );
                }
            }
        }
        return null;
    }

    private static @Nullable CardSubRegion hitTestSetupSubRegion(
        DagNodeBox node,
        StepVisuals visuals,
        @Nullable Font font,
        int x,
        int bodyTop,
        int width,
        int capBottom,
        float worldX,
        float worldY
    ) {
        int footerH = 16;
        int footerY = capBottom - footerH;
        int bodyH = Math.max(22, footerY - bodyTop);
        int slotX = x + textInset;
        int slotY = bodyTop + Math.max(2, (bodyH - slotLarge) / 2);
        if (visuals.primaryOutput() != null
                && worldX >= slotX
                && worldX <= slotX + slotLarge
                && worldY >= slotY
                && worldY <= slotY + slotLarge) {
            return new CardSubRegion.ResourceSlot(visuals.primaryOutput(), Math.max(1L, visuals.count()), SlotRole.output, 0);
        }
        int textX = slotX + slotLarge + 6;
        int rightEdge = x + width - textInset;
        int textW = Math.max(8, rightEdge - textX);
        if (worldX >= textX && worldX <= textX + textW && worldY >= bodyTop + 4 && worldY <= bodyTop + 13) {
            return new CardSubRegion.CardHeader();
        }
        Component time = formatStepTime(node);
        if (!time.getString().isEmpty()) {
            int exactTimeW = Math.min(Math.max(8, width - textInset * 2), textWidth(font, time));
            int footTextY = footerY + 1 + Math.max(0, (footerH - 1 - 9) / 2);
            if (worldX >= x + textInset
                    && worldX <= x + textInset + exactTimeW
                    && worldY >= footTextY
                    && worldY <= footTextY + 9) {
                return new CardSubRegion.StepTime(
                    node.step().stepCost().humanActiveSeconds(),
                    node.step().stepCost().passiveWaitSeconds()
                );
            }
        }
        return null;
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

    private static void drawCraftCard(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        WorkbenchThemeMode theme,
        int x,
        int y,
        int width,
        int height,
        float fade,
        float microBlend,
        CardScrollOffsets scroll
    ) {
        boolean detailMode = microBlend >= 0.5f;
        CardLodTier lodTier = detailMode ? CardLodTier.detail : CardLodTier.standard;
        StepCardContext cardCtx = buildCardContext(
            node.step(),
            visuals,
            null,
            lodTier,
            CardSurfaceMode.dagCardRail,
            OreUiPaint.isDark(palette)
        );
        StepCardRegistry.ComposedCard composed = StepCardRegistry.instance().compose(cardCtx);
        SwissBentoCardGeometry.CraftLayout lay = SwissBentoCardGeometry.computeCraftLayout(
            x,
            y,
            width,
            height,
            cardCtx,
            composed,
            canvas.font()
        );

        // ===== 1. Left Compact Swiss Machine Spine (flanks ONLY Header + IO Body; ZERO top indicator bar!) =====
        int spX = Math.round(lay.spineRect().x());
        int spY = Math.round(lay.spineRect().y());
        int spW = Math.round(lay.spineRect().width());
        int spH = Math.round(lay.spineRect().height());
        canvas.fill(spX, spY, spW, spH, withAlpha(OreUiPaint.cardFooter(palette), fade));
        canvas.fill(spX + spW - 1, spY, 1, spH, withAlpha(OreUiPaint.cardDivider(palette), fade));

        MachineEntry machine = visuals.machine();
        boolean hasMachine = machine != null && !machine.isEmpty();
        int batchY = spY + Math.max(4, (spH - 9) / 2);
        if (hasMachine && machine != null && lay.machineSlotRect().width() > 0f) {
            int mx = Math.round(lay.machineSlotRect().x());
            int my = Math.round(lay.machineSlotRect().y());
            int mDim = Math.round(lay.machineSlotRect().width());
            drawSlot(canvas, palette, mx, my, mDim, fade);
            if (visuals.machineSpecialized()) {
                canvas.strokeRect(mx, my, mDim, mDim, withAlpha(tint.accent(), fade * 0.86f), 1);
            } else if (state.hovered() && visuals.compatibleMachines().size() > 1) {
                canvas.strokeRect(mx, my, mDim, mDim, withAlpha(palette.focusRing(), fade * 0.80f), 1);
            }
            drawResource(canvas, machine.contentKey().orElse(null), resolver, palette, mx + 2, my + 2, Math.max(12, mDim - 4));
            batchY = my + mDim + 2;
        }
        String batchText = "\u00d7" + WorkbenchFormatters.formatAmount(Math.max(1L, visuals.batchCount()));
        String fittedBatch = ellipsize(canvas.font(), batchText, Math.max(12, spW - 4));
        int bw = canvas.font().width(fittedBatch);
        emitText(
            canvas,
            fittedBatch,
            spX + Math.max(1, (spW - 1 - bw) / 2),
            batchY,
            withAlpha(tint.accent(), fade)
        );
        if (!visuals.catalysts().isEmpty() && lay.catalystSlotRect().width() > 0f) {
            int cx = Math.round(lay.catalystSlotRect().x());
            int cy = Math.round(lay.catalystSlotRect().y());
            int cDim = Math.round(lay.catalystSlotRect().width());
            drawSlot(canvas, palette, cx, cy, cDim, fade);
            canvas.strokeRect(cx, cy, cDim, cDim, withAlpha(palette.edgeCatalyst(), fade * 0.78f), 1);
            drawResource(canvas, visuals.catalysts().get(0), resolver, palette, cx + 1, cy + 1, Math.max(10, cDim - 2));
        } else if (!composed.spineBadges().isEmpty() && batchY + 12 < spY + spH - 2) {
            CardSpineBadge badge = composed.spineBadges().get(0);
            String txt = ellipsize(canvas.font(), badge.compactText(), Math.max(10, spW - 4));
            int tw = canvas.font().width(txt);
            int accent = badge.accentColor() != 0 ? badge.accentColor() : tint.accent();
            emitText(canvas, txt, spX + Math.max(1, (spW - 1 - tw) / 2), batchY + 10, withAlpha(accent, fade));
        }

        // ===== 2. Right Slim Read-Only Machine Header =====
        int hx = Math.round(lay.headerRect().x());
        int hy = Math.round(lay.headerRect().y());
        int hw = Math.round(lay.headerRect().width());
        int hh = Math.round(lay.headerRect().height());
        drawBand(canvas, hx, hy, hw, hh, palette, fade, true);
        int hdrTextY = ChromeText.centeredY(hy, hh, canvas);
        int cursorLeft = hx + 4;
        int cycleSeqWidth = 0;
        if (state.cycleStepIndex() >= 0) {
            String seqText = state.cycleBatchesPerIter() > 1L
                    ? "#" + (state.cycleStepIndex() + 1) + "\u00b7\u00d7" + WorkbenchFormatters.formatAmount(state.cycleBatchesPerIter())
                    : "#" + (state.cycleStepIndex() + 1);
            int pillW = canvas.font().width(seqText) + 4;
            int seqAccent = palette.cycleLoopStep().accent();
            canvas.fill(cursorLeft, hy + 2, pillW, Math.max(8, hh - 4), withAlpha(seqAccent, fade * 0.22f));
            canvas.strokeRect(cursorLeft, hy + 2, pillW, Math.max(8, hh - 4), withAlpha(seqAccent, fade * 0.75f), 1);
            emitText(canvas, seqText, cursorLeft + 2, hdrTextY, withAlpha(seqAccent, fade));
            cycleSeqWidth = pillW + 3;
            cursorLeft += cycleSeqWidth;
        }
        if (visuals.hardPinned()) {
            ChromeButtons.lock(canvas, cursorLeft, hy + (hh - 7) / 2, 7, withAlpha(palette.ruleHardPin(), fade));
            cursorLeft += 9;
        }
        int cursorRight = hx + hw - 4;
        List<InputAmount> inList = visuals.inputAmounts();
        List<InputAmount> outList = resolvedOutputs(visuals);
        if (visuals.auto()) {
            Component autoLabel = Component.translatable(keyAuto);
            int pillW = canvas.font().width(autoLabel) + 4;
            if (cursorRight - pillW - 4 > cursorLeft) {
                int pillX = cursorRight - pillW;
                canvas.fill(pillX, hy + 2, pillW, Math.max(8, hh - 4), withAlpha(palette.costS(), fade * 0.22f));
                canvas.strokeRect(pillX, hy + 2, pillW, Math.max(8, hh - 4), withAlpha(palette.costS(), fade * 0.68f), 1);
                emitText(canvas, autoLabel, pillX + 2, hdrTextY, withAlpha(palette.costS(), fade));
                cursorRight = pillX - 3;
            }
        }
        ResourceEquivalence craftEq = visuals.outputEquivalence();
        DagHitTester.RectF famPill = craftHeaderFamilyPillRect(lay, visuals, cycleSeqWidth, canvas.font());
        if (craftEq != null && famPill != null) {
            Component famLabel = Component.translatable(
                "cirrus.ui.workbench.flow.node.equiv_pill_family",
                craftEq.acceptedMembers().size()
            );
            int pillX = Math.round(famPill.x());
            int pillY = Math.round(famPill.y());
            int pillW = Math.round(famPill.width());
            int pillH = Math.round(famPill.height());
            canvas.fill(pillX, pillY, pillW, pillH, withAlpha(tint.accent(), fade * 0.22f));
            canvas.strokeRect(pillX, pillY, pillW, pillH, withAlpha(tint.accent(), fade * 0.68f), 1);
            emitText(canvas, famLabel, pillX + 2, hdrTextY, withAlpha(tint.accent(), fade));
            cursorRight = pillX - 3;
        }
        Component headerTitle = hasMachine && machine != null
                ? machineNameOf(machine, resolver)
                : Component.translatable(keyHandCraft);
        int titleAvail = Math.max(8, cursorRight - cursorLeft);
        emitText(
            canvas,
            ellipsize(canvas.font(), headerTitle.getString(), titleAvail),
            cursorLeft,
            hdrTextY,
            withAlpha(palette.textPrimary(), fade)
        );

        // ===== 3. Right IO Body (Custom Growing API Body OR Built-in 5-Topology Swiss Bento) =====
        CardBodyLayoutProvider.RenderContext bodyRenderCtx = new CardBodyLayoutProvider.RenderContext(
            canvas,
            cardCtx,
            Math.round(lay.bodyRect().x()),
            Math.round(lay.bodyRect().y()),
            Math.round(lay.bodyRect().width()),
            Math.round(lay.bodyRect().height()),
            fade,
            scroll.inputScrollY(),
            scroll.outputScrollY()
        );
        if (!composed.bodyProvider().render(bodyRenderCtx)) {
            drawSwissBentoIoBody(canvas, lay, inList, outList, resolver, palette, tint, fade, scroll);
        }

        // ===== 4. Full-Width Unified ValueType Band (Time ALWAYS #1!) =====
        if (lay.hasValues()) {
            int vx = Math.round(lay.valueBandRect().x());
            int vy = Math.round(lay.valueBandRect().y());
            int vw = Math.round(lay.valueBandRect().width());
            int vh = Math.round(lay.valueBandRect().height());
            drawBand(canvas, vx, vy, vw, vh, palette, fade, false);
            drawDagValueStrip(
                canvas,
                visuals.recipeValues(),
                vx + 5,
                vy + 2,
                Math.max(8, vw - 10),
                Math.min(ValueTypeGaugeRenderer.dagPillHeight, vh - 3),
                palette,
                theme,
                scroll.valueScrollX(),
                fade
            );
        }

        // ===== 5. Full-Width Horizontal Scrollable Extension Rail (Growing API Tiles; ZERO expand button) =====
        if (lay.hasExtensions()) {
            drawExtensionRail(
                canvas,
                lay,
                cardCtx,
                resolver,
                palette,
                scroll.extensionScrollX(),
                fade
            );
        }
    }

    private static void drawSwissBentoIoBody(
        SceneCanvas canvas,
        SwissBentoCardGeometry.CraftLayout lay,
        List<InputAmount> inList,
        List<InputAmount> outList,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        CirrusPalette.StepTint tint,
        float fade,
        CardScrollOffsets scroll
    ) {
        int ix = Math.round(lay.inputWellRect().x());
        int iy = Math.round(lay.inputWellRect().y());
        int iw = Math.round(lay.inputWellRect().width());
        int ih = Math.round(lay.inputWellRect().height());
        int ox = Math.round(lay.outputWellRect().x());
        int oy = Math.round(lay.outputWellRect().y());
        int ow = Math.round(lay.outputWellRect().width());
        int oh = Math.round(lay.outputWellRect().height());
        int brX = Math.round(lay.flowBridgeRect().x());
        int brY = Math.round(lay.flowBridgeRect().y());
        int brW = Math.round(lay.flowBridgeRect().width());
        int brH = Math.round(lay.flowBridgeRect().height());

        if (lay.topology() == IoTopologyMode.symmetricPair && !inList.isEmpty() && !outList.isEmpty()) {
            drawSingleBentoSlot(canvas, inList.get(0), PresentationSide.input, resolver, palette, ix, iy, iw, ih, fade);
            drawPixelChevronRight(canvas, brX + brW / 2, brY + brH / 2, withAlpha(tint.accent(), fade));
            drawSingleBentoSlot(canvas, outList.get(0), PresentationSide.output, resolver, palette, ox, oy, ow, oh, fade);
            return;
        }

        // Input well (always multi-column scrollable when needed)
        drawAdaptiveSlotGrid(
            canvas,
            inList,
            PresentationSide.input,
            resolver,
            palette,
            ix,
            iy,
            iw,
            ih,
            inList.size() <= 1,
            true,
            scroll.inputScrollY(),
            fade
        );

        // Flow conduit
        if (lay.topology() == IoTopologyMode.dualHeavyStacked) {
            int midY = brY + brH / 2;
            int lineColor = withAlpha(OreUiPaint.cardDivider(palette), fade * 0.85f);
            int midX = brX + brW / 2;
            if (brW > 20) {
                canvas.fill(brX + 2, midY, Math.max(0, brW / 2 - 8), 1, lineColor);
                canvas.fill(midX + 6, midY, Math.max(0, brW / 2 - 8), 1, lineColor);
            }
            drawPixelChevronDown(canvas, midX, midY, withAlpha(tint.accent(), fade));
        } else {
            drawPixelChevronRight(canvas, brX + brW / 2, brY + brH / 2, withAlpha(tint.accent(), fade));
        }

        // Output well: clean OreUI slot for single output, matching calm recessed multi-col well for multi-output
        if (outList.size() == 1) {
            drawSingleBentoSlot(canvas, outList.get(0), PresentationSide.output, resolver, palette, ox, oy, ow, oh, fade);
        } else {
            drawAdaptiveSlotGrid(
                canvas,
                outList,
                PresentationSide.output,
                resolver,
                palette,
                ox,
                oy,
                ow,
                oh,
                false,
                true,
                scroll.outputScrollY(),
                fade
            );
        }
    }

    private static void drawSingleBentoSlot(
        SceneCanvas canvas,
        InputAmount entry,
        PresentationSide side,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        float fade
    ) {
        DagHitTester.RectF slotRect = singleBentoSlotRect(new DagHitTester.RectF(x, y, width, height));
        int sx = Math.round(slotRect.x());
        int sy = Math.round(slotRect.y());
        int slotDim = Math.round(slotRect.width());
        drawSlot(canvas, palette, sx, sy, slotDim, fade);
        drawInputAmountSlot(canvas, entry, side, resolver, palette, sx, sy, slotDim);
    }

    private static void drawPixelChevronRight(SceneCanvas canvas, int cx, int cy, int color) {
        canvas.fill(cx - 2, cy - 3, 1, 7, color);
        canvas.fill(cx - 1, cy - 2, 1, 5, color);
        canvas.fill(cx, cy - 1, 1, 3, color);
        canvas.fill(cx + 1, cy, 1, 1, color);
    }

    private static void drawPixelChevronDown(SceneCanvas canvas, int cx, int cy, int color) {
        canvas.fill(cx - 3, cy - 2, 7, 1, color);
        canvas.fill(cx - 2, cy - 1, 5, 1, color);
        canvas.fill(cx - 1, cy, 3, 1, color);
        canvas.fill(cx, cy + 1, 1, 1, color);
    }

    private static void drawExtensionRail(
        SceneCanvas canvas,
        SwissBentoCardGeometry.CraftLayout lay,
        StepCardContext cardCtx,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        float scrollX,
        float fade
    ) {
        int rx = Math.round(lay.extensionRailRect().x());
        int ry = Math.round(lay.extensionRailRect().y());
        int rw = Math.round(lay.extensionRailRect().width());
        int rh = Math.round(lay.extensionRailRect().height());
        if (rw < 16 || rh < 12) {
            return;
        }
        canvas.fill(rx, ry, rw, 1, withAlpha(OreUiPaint.cardDivider(palette), fade));
        canvas.fill(rx, ry + 1, rw, Math.max(0, rh - 1), withAlpha(palette.recessedSurface(), fade * 0.92f));

        int padX = 4;
        int innerX = rx + padX;
        int innerW = Math.max(8, rw - padX * 2);
        boolean scrollable = lay.extensionMaxScroll() > 0.5f;
        int barH = scrollable ? 3 : 0;
        int chipH = Math.max(11, Math.min(CardExtensionTileRenderer.railChipHeight, rh - 3 - barH));
        int chipY = ry + 2;
        float clampedScroll = Math.max(0.0f, Math.min(lay.extensionMaxScroll(), scrollX));
        int scrollPx = Math.round(clampedScroll);

        Runnable drawTiles = () -> {
            for (SwissBentoCardGeometry.ExtensionPlacement p : lay.extensionPlacements()) {
                int tx = innerX + p.relX() - scrollPx;
                if (tx + p.width() <= innerX || tx >= innerX + innerW) {
                    continue;
                }
                CardExtensionTileRenderer.drawRailTile(
                    canvas,
                    p.tile(),
                    cardCtx,
                    resolver,
                    palette,
                    tx,
                    chipY,
                    p.width(),
                    chipH,
                    fade,
                    false
                );
            }
        };

        if (scrollable) {
            canvas.withClip(innerX, chipY, innerW, chipH, drawTiles);
            int totalW = innerW + Math.round(lay.extensionMaxScroll());
            OreUiPaint.scrollbarHorizontal(
                canvas,
                innerX,
                ry + rh - barH - 1,
                innerW,
                barH,
                clampedScroll,
                lay.extensionMaxScroll(),
                innerW,
                totalW,
                palette,
                fade
            );
        } else {
            drawTiles.run();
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
        PresentationSide side,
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
        int barW = 5;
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

        if (scrollable && activeBatch != null) {
            boolean hasStraddling = false;
            for (int i = 0; i < entries.size(); i++) {
                int row = i / finalCols;
                int sy = finalStartY + row * step;
                if (sy + cellDim <= innerY || sy >= innerY + innerH) {
                    continue;
                }
                if (sy < innerY || sy + cellDim > innerY + innerH) {
                    hasStraddling = true;
                    continue;
                }
                int col = i % finalCols;
                int sx = (centerSingle && entries.size() == 1)
                        ? innerX + Math.max(0, (contentW - cellDim) / 2)
                        : innerX + col * step;
                InputAmount item = entries.get(i);
                drawInputAmountSlot(canvas, item, side, resolver, palette, sx, sy, cellDim);
            }
            if (hasStraddling) {
                activeBatch.withDeferredClip(innerX, innerY, contentW, innerH, () -> {
                    for (int i = 0; i < entries.size(); i++) {
                        int row = i / finalCols;
                        int sy = finalStartY + row * step;
                        if (sy + cellDim <= innerY || sy >= innerY + innerH) {
                            continue;
                        }
                        if (sy >= innerY && sy + cellDim <= innerY + innerH) {
                            continue;
                        }
                        int col = i % finalCols;
                        int sx = (centerSingle && entries.size() == 1)
                                ? innerX + Math.max(0, (contentW - cellDim) / 2)
                                : innerX + col * step;
                        InputAmount item = entries.get(i);
                        drawInputAmountSlot(canvas, item, side, resolver, palette, sx, sy, cellDim);
                    }
                });
            }
            int trackX = x + width - pad - barW;
            OreUiPaint.scrollbarVertical(
                canvas,
                trackX,
                innerY,
                barW,
                innerH,
                clampedScroll,
                maxScroll,
                innerH,
                contentH,
                palette,
                fade
            );
            return;
        }

        Runnable renderItems = () -> {
            for (int i = 0; i < entries.size(); i++) {
                int row = i / finalCols;
                int col = i % finalCols;
                int sy = finalStartY + row * step;
                if (sy + cellDim <= innerY || sy >= innerY + innerH) {
                    continue;
                }
                int sx;
                if (centerSingle && entries.size() == 1) {
                    sx = innerX + Math.max(0, (contentW - cellDim) / 2);
                } else {
                    sx = innerX + col * step;
                }
                InputAmount item = entries.get(i);
                drawInputAmountSlot(canvas, item, side, resolver, palette, sx, sy, cellDim);
            }
        };

        if (scrollable) {
            canvas.withClip(innerX, innerY, contentW, innerH, renderItems);
            int trackX = x + width - pad - barW;
            OreUiPaint.scrollbarVertical(
                canvas,
                trackX,
                innerY,
                barW,
                innerH,
                clampedScroll,
                maxScroll,
                innerH,
                contentH,
                palette,
                fade
            );
        } else {
            renderItems.run();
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
        int barH = 4;
        int pillH = scrollable ? Math.max(9, height - barH) : height;

        DagRenderBatch batch = activeBatch;
        if (batch != null) {
            ValueTypeGaugeRenderer.TextSink textSink = batch::addText;
            ValueTypeGaugeRenderer.IconSink iconSink = (tex, ix, iy, sz, tintColor) -> batch
                    .addTexture(tex, ix, iy, sz, sz, tintColor);
            if (!scrollable) {
                int cursor = x - scrollPx;
                for (int i = 0; i < entries.length; i++) {
                    int pw = widths[i];
                    if (cursor + pw > x && cursor < x + maxWidth) {
                        ValueTypeGaugeRenderer.drawDagPill(
                            canvas,
                            entries[i],
                            cursor,
                            y,
                            pw,
                            pillH,
                            palette,
                            theme,
                            fade,
                            textSink,
                            iconSink
                        );
                    }
                    cursor += pw + ValueTypeGaugeRenderer.dagPillGap;
                }
                return;
            }
            boolean hasStraddling = false;
            int cursor = x - scrollPx;
            for (int i = 0; i < entries.length; i++) {
                int pw = widths[i];
                if (cursor + pw > x && cursor < x + maxWidth) {
                    if (cursor < x || cursor + pw > x + maxWidth) {
                        hasStraddling = true;
                    } else {
                        ValueTypeGaugeRenderer.drawDagPill(
                            canvas,
                            entries[i],
                            cursor,
                            y,
                            pw,
                            pillH,
                            palette,
                            theme,
                            fade,
                            textSink,
                            iconSink
                        );
                    }
                }
                cursor += pw + ValueTypeGaugeRenderer.dagPillGap;
            }
            if (hasStraddling) {
                batch.withDeferredClip(x, y, maxWidth, pillH, () -> {
                    int c = x - scrollPx;
                    for (int i = 0; i < entries.length; i++) {
                        int pw = widths[i];
                        if (c + pw > x && c < x + maxWidth && (c < x || c + pw > x + maxWidth)) {
                            int px = c;
                            ValueTypeGaugeRenderer.ValueEntry pillEntry = entries[i];
                            batch.addClippedChrome(
                                () -> ValueTypeGaugeRenderer.drawDagPillChrome(
                                    canvas,
                                    pillEntry,
                                    px,
                                    y,
                                    pw,
                                    pillH,
                                    palette,
                                    theme,
                                    fade,
                                    false
                                )
                            );
                            ValueTypeGaugeRenderer.emitDagPillDeferred(
                                canvas,
                                pillEntry,
                                px,
                                y,
                                pw,
                                pillH,
                                palette,
                                theme,
                                fade,
                                textSink,
                                iconSink
                            );
                        }
                        c += pw + ValueTypeGaugeRenderer.dagPillGap;
                    }
                });
            }
            int barY = y + height - barH;
            OreUiPaint.scrollbarHorizontal(
                canvas,
                x,
                barY,
                maxWidth,
                barH,
                clampedScroll,
                maxScroll,
                maxWidth,
                totalW,
                palette,
                fade
            );
            return;
        }

        Runnable renderPills = () -> {
            int cursor = x - scrollPx;
            for (int i = 0; i < entries.length; i++) {
                int pw = widths[i];
                if (cursor + pw > x && cursor < x + maxWidth) {
                    ValueTypeGaugeRenderer.drawDagPill(canvas, entries[i], cursor, y, pw, pillH, palette, theme, fade, null, null);
                }
                cursor += pw + ValueTypeGaugeRenderer.dagPillGap;
            }
        };

        if (scrollable) {
            canvas.withClip(x, y, maxWidth, pillH, renderPills);
            int barY = y + height - barH;
            OreUiPaint.scrollbarHorizontal(
                canvas,
                x,
                barY,
                maxWidth,
                barH,
                clampedScroll,
                maxScroll,
                maxWidth,
                totalW,
                palette,
                fade
            );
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
            emitText(canvas, Component.translatable(keyHandCraft), x, textY, withAlpha(palette.textMuted(), fade));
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
            drawInputAmountSlot(canvas, entry, PresentationSide.input, resolver, palette, cursor, slotY, slotDim);
            cursor += step;
        }
        if (overflow) {
            drawSlot(canvas, palette, cursor, slotY, slotDim, fade);
            String more = "+" + (inputs.size() - shown);
            int mw = canvas.font().width(more);
            emitText(
                canvas,
                more,
                cursor + Math.max(1, (slotDim - mw) / 2),
                ChromeText.centeredY(slotY, slotDim, canvas),
                withAlpha(palette.focusRing(), fade)
            );
        } else if (inputs.size() == 1 && cursor + 18 < x + width) {
            InputAmount only = inputs.get(0);
            String singleName = only.alternatives().size() >= 2
                    ? Component.translatable(
                        "cirrus.ui.workbench.flow.node.equiv_any_named",
                        nameOf(only.resource(), resolver).getString(),
                        only.alternatives().size()
                    ).getString()
                    : nameOf(only.resource(), resolver).getString();
            String fitted = ellipsize(canvas.font(), singleName, x + width - cursor - 5);
            emitText(canvas, fitted, cursor + 5, textY, withAlpha(palette.textSecondary(), fade));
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
        StackKey inRes = visuals.inputs().isEmpty() ? null : visuals.inputs().get(0);
        long inAmt = visuals.inputAmounts().isEmpty() ? Math.max(1L, visuals.batchCount()) : visuals.inputAmounts().get(0).amount();
        long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : Math.max(1L, visuals.batchCount());

        drawSlot(canvas, palette, leftX, slotY, slotSmall, fade);
        drawResource(canvas, inRes, resolver, palette, leftX + 1, slotY + 1, slotSmall - 2);
        emitSlotAmount(canvas, leftX, slotY, slotSmall, inRes, inAmt, palette);

        drawSlot(canvas, palette, rightX, slotY, slotSmall, fade);
        canvas.strokeRect(rightX, slotY, slotSmall, slotSmall, withAlpha(tint.accent(), fade * 0.78f), 1);
        drawResource(canvas, visuals.displayedPrimaryOutput(), resolver, palette, rightX + 1, slotY + 1, slotSmall - 2);
        emitSlotAmount(canvas, rightX, slotY, slotSmall, visuals.primaryOutput(), outAmt, palette);

        String glyph = "⇄";
        int gw = canvas.font().width(glyph);
        emitText(
            canvas,
            glyph,
            x + (width - gw) / 2,
            ChromeText.centeredY(bodyTop, bodyH, canvas),
            withAlpha(tint.accent(), fade)
        );
    }

    private record CycleBodyGeometry(
        int footerY,
        int leftX,
        int centerX,
        int rightX,
        int sideW,
        int centerW,
        int wellTop,
        int wellH
    ) {}

    private record CycleWellLayout(
        int innerX,
        int innerY,
        int innerW,
        int innerH,
        int contentW,
        int contentH,
        int cols,
        int cell,
        int step,
        int startX,
        int baseStartY,
        boolean scrollable,
        float maxScroll,
        int barW
    ) {}

    private static CycleBodyGeometry computeCycleBodyGeometry(int x, int bodyTop, int width, int capBottom) {
        int footerY = capBottom - cycleFooterHeight;
        int bodyH = Math.max(28, footerY - bodyTop);
        int pad = 6;
        int innerLeft = x + pad;
        int innerRight = x + width - pad;
        int availW = Math.max(60, innerRight - innerLeft);
        int centerW = Math.min(78, Math.max(58, availW / 3));
        int sideW = Math.max(26, (availW - centerW - 8) / 2);
        int leftX = innerLeft;
        int centerX = leftX + sideW + 4;
        int rightX = innerRight - sideW;
        int wellTop = bodyTop + 1;
        int wellH = Math.max(24, bodyH - 3);
        return new CycleBodyGeometry(footerY, leftX, centerX, rightX, sideW, centerW, wellTop, wellH);
    }

    private static List<InputAmount> cycleFeedEntries(StepVisuals visuals) {
        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        if (cycle == null || cycle.feedInputs().isEmpty()) {
            return List.of();
        }
        List<InputAmount> feedEntries = new ArrayList<>(cycle.feedInputs().size());
        for (CycleTopologyModel.ResourceFlow f : cycle.feedInputs()) {
            feedEntries.add(new InputAmount(f.resource(), f.totalAmount()));
        }
        return List.copyOf(feedEntries);
    }

    private static List<InputAmount> cycleOutEntries(StepVisuals visuals) {
        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        if (cycle != null) {
            if (cycle.netOutputs().isEmpty()) {
                return List.of();
            }
            List<InputAmount> outEntries = new ArrayList<>(cycle.netOutputs().size());
            for (CycleTopologyModel.ResourceFlow o : cycle.netOutputs()) {
                outEntries.add(new InputAmount(o.resource(), o.totalAmount()));
            }
            return List.copyOf(outEntries);
        }
        if (visuals.primaryOutput() != null) {
            return List.of(new InputAmount(visuals.primaryOutput(), Math.max(1L, visuals.outputAmount())));
        }
        return List.of();
    }

    private static CycleWellLayout computeCycleWellLayout(int count, int wellX, int wellY, int wellW, int wellH) {
        int innerX = wellX + 2;
        int innerY = wellY + 11;
        int innerW = Math.max(18, wellW - 4);
        int innerH = Math.max(14, wellH - 13);
        int cell = 18;
        int gap = 2;
        int step = cell + gap;
        int barW = 5;
        int barGap = 2;
        if (count <= 0) {
            return new CycleWellLayout(
                innerX,
                innerY,
                innerW,
                innerH,
                innerW,
                0,
                1,
                cell,
                step,
                innerX,
                innerY,
                false,
                0.0f,
                barW
            );
        }
        int colsNoBar = Math.max(1, (innerW + gap) / step);
        int rowsNoBar = (count + colsNoBar - 1) / colsNoBar;
        int contentHNoBar = rowsNoBar * cell + Math.max(0, rowsNoBar - 1) * gap;
        boolean scrollable = contentHNoBar > innerH;
        int contentW = scrollable ? Math.max(18, innerW - barW - barGap) : innerW;
        int cols = scrollable ? Math.max(1, (contentW + gap) / step) : colsNoBar;
        int rows = (count + cols - 1) / cols;
        int contentH = rows * cell + Math.max(0, rows - 1) * gap;
        float maxScroll = scrollable ? Math.max(0.0f, contentH - innerH) : 0.0f;
        int usedCols = Math.min(cols, count);
        int usedW = usedCols * cell + Math.max(0, usedCols - 1) * gap;
        int startX = innerX + Math.max(0, (contentW - usedW) / 2);
        int baseStartY = scrollable ? innerY : innerY + Math.max(0, (innerH - contentH) / 2);
        return new CycleWellLayout(
            innerX,
            innerY,
            innerW,
            innerH,
            contentW,
            contentH,
            cols,
            cell,
            step,
            startX,
            baseStartY,
            scrollable,
            maxScroll,
            barW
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
        float fade,
        CardScrollOffsets scroll
    ) {
        if (node.expandedLoop()) {
            return;
        }
        // Subtle double-bevel accent corners to distinguish closed-loop cards at a glance
        int cycleHdrH = CycleChamberGeometry.cycleHeaderHeight;
        canvas.strokeRect(
            x + 1,
            bodyTop - cycleHdrH - 2,
            Math.max(1, width - 2),
            Math.max(1, capBottom - bodyTop + cycleHdrH + 4),
            withAlpha(tint.accent(), fade * 0.45f),
            1
        );

        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        int footerH = cycleFooterHeight;
        CycleBodyGeometry geom = computeCycleBodyGeometry(x, bodyTop, width, capBottom);
        int footerY = geom.footerY();
        int centerW = geom.centerW();
        int sideW = geom.sideW();
        int leftX = geom.leftX();
        int centerX = geom.centerX();
        int rightX = geom.rightX();
        int wellTop = geom.wellTop();
        int wellH = geom.wellH();

        // Left well: Net Feed Inputs (delta < 0) with adaptive vertical scroll when overflowing
        List<InputAmount> feedEntries = cycleFeedEntries(visuals);
        drawCycleWell(
            canvas,
            feedEntries,
            Component.translatable(keyCyclePortFeed),
            resolver,
            palette,
            palette.textMuted(),
            leftX,
            wellTop,
            sideW,
            wellH,
            scroll.inputScrollY(),
            fade
        );

        // Right well: Net Outputs & Byproducts (delta > 0 only!) with adaptive vertical scroll when overflowing
        List<InputAmount> outEntries = cycleOutEntries(visuals);
        drawCycleWell(
            canvas,
            outEntries,
            Component.translatable(keyCyclePortOut),
            resolver,
            palette,
            tint.accent(),
            rightX,
            wellTop,
            sideW,
            wellH,
            scroll.outputScrollY(),
            fade
        );

        // Center Core: Working Seed / Circulating Carrier Ring + Loop Arrow + Archetype Rate
        int centerMidX = centerX + centerW / 2;
        int seedY = wellTop + 2;
        if (cycle != null && !cycle.workingSeeds().isEmpty()) {
            int shownSeeds = Math.min(2, cycle.workingSeeds().size());
            int sDim = 16;
            int sGap = 3;
            int totalSW = shownSeeds * sDim + (shownSeeds - 1) * sGap;
            int sx = centerMidX - totalSW / 2;
            for (int i = 0; i < shownSeeds; i++) {
                CycleTopologyModel.ResourceFlow seed = cycle.workingSeeds().get(i);
                int curX = sx + i * (sDim + sGap);
                canvas.fill(curX, seedY, sDim, sDim, withAlpha(palette.recessedSurface(), fade * 0.92f));
                canvas.strokeRect(curX, seedY, sDim, sDim, withAlpha(tint.accent(), fade * 0.88f), 1);
                drawResource(canvas, seed.resource(), resolver, palette, curX + 1, seedY + 1, sDim - 2);
                emitSlotAmount(canvas, curX, seedY, sDim, seed.resource(), seed.seedAmount(), palette);
            }
        } else {
            ChromeButtons.cycleLoop(canvas, centerMidX - 4, seedY + 4, withAlpha(tint.accent(), fade));
        }

        int arrowY = seedY + 20;
        drawPixelArrow(canvas, centerMidX, arrowY, withAlpha(tint.accent(), fade * 0.92f), palette, fade);

        // Semantic rate line under arrow (tailored to cycle archetype!)
        String rateText = "";
        if (cycle != null) {
            if (cycle.archetype() == CycleTopologyModel.CycleArchetype.selfAmplifying && !cycle.workingSeeds().isEmpty()) {
                CycleTopologyModel.ResourceFlow s = cycle.workingSeeds().get(0);
                rateText = Component.translatable(
                    keyCycleSeedGrowth,
                    WorkbenchFormatters.formatAmount(s.seedAmount()),
                    WorkbenchFormatters.formatAmount(s.perIterAmount())
                ).getString();
            } else if (!cycle.workingSeeds().isEmpty()) {
                CycleTopologyModel.ResourceFlow s = cycle.workingSeeds().get(0);
                rateText = Component.translatable(
                    keyCycleSeedConserved,
                    WorkbenchFormatters.formatAmount(s.seedAmount())
                ).getString();
            } else if (cycle.primaryNetPerIter() > 0L) {
                rateText = "+" + Component.translatable(
                    keyCyclePerRound,
                    WorkbenchFormatters.formatAmount(cycle.primaryNetPerIter())
                ).getString();
            }
        }
        if (!rateText.isEmpty()) {
            String fittedRate = ellipsize(canvas.font(), rateText, centerW + 4);
            emitText(
                canvas,
                fittedRate,
                centerMidX - canvas.font().width(fittedRate) / 2,
                Math.min(footerY - 10, arrowY + 12),
                withAlpha(tint.accent(), fade)
            );
        }

        // Footer Band: [Left: time telemetry] [Center: machine plate] [Right: +N/round net rate]
        drawBand(canvas, x + inset, footerY, Math.max(0, width - inset * 2), footerH, palette, fade, false);
        int footTextY = ChromeText.centeredY(footerY + 1, footerH - 1, canvas);
        int leftEdge = x + textInset;
        int rightEdge = x + width - textInset;
        int maxIcons = cycle == null ? 0 : Math.min(3, cycle.distinctMachines().size());
        int plateLeft = centerMidX;
        int plateRight = centerMidX;
        if (cycle != null && maxIcons > 0) {
            DagHitTester.RectF plate = cycleMachinePlate(node, maxIcons);
            int px = Math.round(plate.x());
            int py = Math.round(plate.y());
            int pw = Math.round(plate.width());
            int ph = Math.round(plate.height());
            plateLeft = px;
            plateRight = px + pw;
            canvas.fill(px, py, pw, ph, withAlpha(palette.recessedSurface(), fade * 0.90f));
            canvas.strokeRect(px, py, pw, ph, withAlpha(OreUiPaint.cardDivider(palette), fade * 0.85f), 1);
            int iconY = py + (ph - cycleMachineIconSize) / 2;
            for (int i = 0; i < maxIcons; i++) {
                MachineEntry m = cycle.distinctMachines().get(i);
                int iconX = px + cycleMachinePlatePadX + i * (cycleMachineIconSize + cycleMachineIconGap);
                drawResource(canvas, m.contentKey().orElse(null), resolver, palette, iconX, iconY, cycleMachineIconSize);
            }
        }
        String rightFoot = "";
        if (cycle != null && cycle.primaryNetPerIter() > 0L) {
            rightFoot = "+" + Component.translatable(
                keyCyclePerRound,
                WorkbenchFormatters.formatAmount(cycle.primaryNetPerIter())
            ).getString();
        }
        int timeMaxW;
        int rightMaxW;
        if (maxIcons > 0) {
            timeMaxW = Math.max(8, plateLeft - 4 - leftEdge);
            rightMaxW = Math.max(8, rightEdge - (plateRight + 4));
        } else {
            int rawRightW = rightFoot.isEmpty() ? 0 : canvas.font().width(rightFoot) + 6;
            timeMaxW = Math.max(8, rightEdge - leftEdge - rawRightW);
            rightMaxW = Math.max(8, rightEdge - leftEdge);
        }
        Component time = formatStepTime(node);
        emitText(
            canvas,
            ellipsize(canvas.font(), time.getString(), timeMaxW),
            leftEdge,
            footTextY,
            withAlpha(palette.textMuted(), fade)
        );
        if (!rightFoot.isEmpty()) {
            String fittedRight = ellipsize(canvas.font(), rightFoot, rightMaxW);
            emitText(
                canvas,
                fittedRight,
                rightEdge - canvas.font().width(fittedRight),
                footTextY,
                withAlpha(palette.costS(), fade)
            );
        }
    }

    private static void drawCycleWell(
        SceneCanvas canvas,
        List<InputAmount> entries,
        Component heading,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int accent,
        int x,
        int y,
        int width,
        int height,
        float scrollY,
        float fade
    ) {
        canvas.fill(x, y, width, height, withAlpha(palette.recessedSurface(), fade * 0.88f));
        canvas.strokeRect(x, y, width, height, withAlpha(accent, fade * 0.50f), 1);
        String tag = ellipsize(canvas.font(), heading.getString(), Math.max(8, width - 4));
        emitText(canvas, tag, x + 3, y + 2, withAlpha(accent, fade * 0.90f));

        CycleWellLayout lay = computeCycleWellLayout(entries.size(), x, y, width, height);
        if (entries.isEmpty()) {
            String dash = "\u2014";
            emitText(
                canvas,
                dash,
                x + (width - canvas.font().width(dash)) / 2,
                lay.innerY() + Math.max(0, (lay.innerH() - 8) / 2),
                withAlpha(palette.textMuted(), fade * 0.70f)
            );
            return;
        }
        float clampedScroll = Math.max(0.0f, Math.min(lay.maxScroll(), scrollY));
        int finalStartY = lay.scrollable() ? lay.innerY() - Math.round(clampedScroll) : lay.baseStartY();

        if (lay.scrollable() && activeBatch != null) {
            boolean hasStraddling = false;
            for (int i = 0; i < entries.size(); i++) {
                int r = i / lay.cols();
                int sy = finalStartY + r * lay.step();
                if (sy + lay.cell() <= lay.innerY() || sy >= lay.innerY() + lay.innerH()) {
                    continue;
                }
                if (sy < lay.innerY() || sy + lay.cell() > lay.innerY() + lay.innerH()) {
                    hasStraddling = true;
                    continue;
                }
                int c = i % lay.cols();
                int sx = lay.startX() + c * lay.step();
                InputAmount item = entries.get(i);
                drawInputAmountSlot(canvas, item, PresentationSide.neutral, resolver, palette, sx, sy, lay.cell());
            }
            if (hasStraddling) {
                activeBatch.withDeferredClip(lay.innerX(), lay.innerY(), lay.contentW(), lay.innerH(), () -> {
                    for (int i = 0; i < entries.size(); i++) {
                        int r = i / lay.cols();
                        int sy = finalStartY + r * lay.step();
                        if (sy + lay.cell() <= lay.innerY() || sy >= lay.innerY() + lay.innerH()) {
                            continue;
                        }
                        if (sy >= lay.innerY() && sy + lay.cell() <= lay.innerY() + lay.innerH()) {
                            continue;
                        }
                        int c = i % lay.cols();
                        int sx = lay.startX() + c * lay.step();
                        InputAmount item = entries.get(i);
                        drawInputAmountSlot(canvas, item, PresentationSide.neutral, resolver, palette, sx, sy, lay.cell());
                    }
                });
            }
            int trackX = x + width - 2 - lay.barW();
            OreUiPaint.scrollbarVertical(
                canvas,
                trackX,
                lay.innerY(),
                lay.barW(),
                lay.innerH(),
                clampedScroll,
                lay.maxScroll(),
                lay.innerH(),
                lay.contentH(),
                palette,
                fade
            );
            return;
        }

        Runnable renderItems = () -> {
            for (int i = 0; i < entries.size(); i++) {
                int c = i % lay.cols();
                int r = i / lay.cols();
                int sx = lay.startX() + c * lay.step();
                int sy = finalStartY + r * lay.step();
                if (sy + lay.cell() <= lay.innerY() || sy >= lay.innerY() + lay.innerH()) {
                    continue;
                }
                InputAmount item = entries.get(i);
                drawInputAmountSlot(canvas, item, PresentationSide.neutral, resolver, palette, sx, sy, lay.cell());
            }
        };

        if (lay.scrollable()) {
            canvas.withClip(lay.innerX(), lay.innerY(), lay.contentW(), lay.innerH(), renderItems);
            int trackX = x + width - 2 - lay.barW();
            OreUiPaint.scrollbarVertical(
                canvas,
                trackX,
                lay.innerY(),
                lay.barW(),
                lay.innerH(),
                clampedScroll,
                lay.maxScroll(),
                lay.innerH(),
                lay.contentH(),
                palette,
                fade
            );
        } else {
            renderItems.run();
        }
    }

    /**
     * Draws an expanded {@link CycleLoopStep} compound subgraph chamber: recessed technical backdrop,
     * header with archetype + mass balance summary + focus/collapse controls, left SEED/FEED & right
     * OUT/BYP boundary ports, and internal step-to-step forward flow conduits.
     *
     * <p>Rendered BEFORE main edges so multi-track {@code loopBack} return arcs draw cleanly inside
     * the bottom return-bus channel, while inner step cards draw ON TOP afterwards.
     */
    public static void drawExpandedCycleContainer(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        DagLodLevel lod,
        float alpha
    ) {
        drawExpandedCycleContainer(
            canvas,
            node,
            state,
            visuals,
            resolver,
            palette,
            DagLodLevel.Blend.steady(lod),
            alpha
        );
    }

    public static void drawExpandedCycleContainer(
        SceneCanvas canvas,
        DagNodeBox node,
        CardState state,
        StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        DagLodLevel.Blend lodBlend,
        float alpha
    ) {
        if (canvas == null || node == null || palette == null || !node.expandedLoop()) {
            return;
        }
        DagLodLevel.Blend blend = lodBlend == null ? DagLodLevel.Blend.blueprint : lodBlend;
        float detailBlend = blend.detail();
        float fade = clampAlpha(alpha) * (state != null && state.dimmed() ? 0.30f : 1.0f);
        float detailFade = fade * detailBlend;
        CirrusPalette.StepTint tint = palette.stepTint(node.step());
        int x = Math.round(node.x());
        int y = Math.round(node.y());
        int width = Math.max(24, Math.round(node.width()));
        int height = Math.max(24, Math.round(node.height()));
        int inset = 2;
        int innerW = Math.max(0, width - inset * 2);
        int hdrH = CycleChamberGeometry.cycleHeaderHeight;

        // 1. Chamber backdrop + subtle blueprint dot-grid + accented compound frame
        canvas.fill(x, y, width, height, withAlpha(palette.recessedSurface(), fade * 0.94f));
        if (detailBlend > 0.02f) {
            int dotColor = withAlpha(tint.accent(), detailFade * 0.14f);
            for (int gx = x + 12; gx < x + width - 8; gx += 16) {
                for (int gy = y + CycleChamberGeometry.topBarHeight + 8; gy < y + height - 8; gy += 16) {
                    canvas.fill(gx, gy, 1, 1, dotColor);
                }
            }
        }
        int frameColor = state != null && (state.hovered() || state.selected())
                ? tint.borderSelected()
                : tint.accent();
        canvas.strokeRect(x, y, width, height, withAlpha(frameColor, fade * 0.90f), 2);
        if (blend.micro() > 0.01f) {
            canvas.strokeRect(
                x - 1,
                y - 1,
                width + 2,
                height + 2,
                withAlpha(tint.borderSelected(), fade * blend.micro() * 0.65f),
                1
            );
        }

        // 2. Top header bar (archetype + rounds + focus/collapse)
        int headerY = y + inset;
        drawBand(canvas, x + inset, headerY, innerW, hdrH, palette, fade, true);
        drawHeaderContent(
            canvas,
            node,
            StepKind.cycleLoop,
            state == null ? CardState.idle : state,
            visuals,
            resolver,
            palette,
            tint,
            x + inset,
            headerY,
            innerW,
            hdrH,
            fade
        );

        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        List<DagNodeBox> inner = node.innerLoopNodes();
        if (cycle == null || inner.isEmpty()) {
            return;
        }

        CycleChamberGeometry.ChamberLayout chamber = CycleChamberGeometry.compute(node, cycle);

        // 3. Bottom return-bus channel (always visible structural zone; label smoothly fades with LOD)
        int busTop = chamber.busTop();
        int busH = chamber.busHeight();
        if (busH > 12) {
            canvas.fill(x + inset, busTop, innerW, busH, withAlpha(tint.accent(), fade * 0.06f));
            canvas.fill(x + inset, busTop, innerW, 1, withAlpha(tint.accent(), fade * 0.28f));
            if (detailBlend > 0.02f) {
                ChromeButtons.cycleLoop(canvas, x + 8, busTop + 4, withAlpha(tint.accent(), detailFade * 0.78f));
                Component returnLabel = Component.translatable(keyCycleReturnArc);
                emitText(canvas, returnLabel, x + 19, busTop + 4, withAlpha(tint.accent(), detailFade * 0.65f));
            }
        }

        // 4. Dedicated Left (external feed), Catalyst (non-consumed/reusable), and Right (net output) Bays — ALWAYS visible across ALL LODs!
        //    Clean neutral frames + graphical icons; no colored edge bars or per-cell boxes.
        //    All internal/boundary conduits are real routed DagEdgeRoutes rendered by DagEdgeRenderer.
        if (chamber.leftBay() != null && !chamber.leftAnchors().isEmpty()) {
            drawExpandedTerminalBay(
                canvas,
                chamber.leftBay(),
                chamber.leftAnchors(),
                TerminalBayKind.feedImport,
                resolver,
                palette,
                fade
            );
        }
        if (chamber.catalystBay() != null && !chamber.catalystAnchors().isEmpty()) {
            drawExpandedTerminalBay(
                canvas,
                chamber.catalystBay(),
                chamber.catalystAnchors(),
                TerminalBayKind.catalystReusable,
                resolver,
                palette,
                fade
            );
        }
        if (chamber.rightBay() != null && !chamber.rightAnchors().isEmpty()) {
            drawExpandedTerminalBay(
                canvas,
                chamber.rightBay(),
                chamber.rightAnchors(),
                TerminalBayKind.outputExport,
                resolver,
                palette,
                fade
            );
        }
    }

    private enum TerminalBayKind {
        feedImport,
        catalystReusable,
        outputExport
    }

    private static void drawExpandedTerminalBay(
        SceneCanvas canvas,
        CycleChamberGeometry.BayRect bay,
        List<CycleChamberGeometry.PortAnchor> anchors,
        TerminalBayKind kind,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        float fade
    ) {
        int bx = bay.x();
        int by = bay.y();
        int bw = bay.width();
        int bh = bay.height();
        int hdrH = CycleChamberGeometry.terminalHeaderHeight;

        // Clean neutral outer bay container frame & recessed well (no colored edge stripes, no per-cell boxes)
        canvas.fill(bx, by, bw, bh, withAlpha(palette.cardSurface(), fade * 0.76f));
        canvas.fill(bx + 1, by + hdrH + 1, Math.max(0, bw - 2), Math.max(0, bh - hdrH - 2), withAlpha(palette.recessedSurface(), fade * 0.90f));
        canvas.fill(bx + 1, by + 1, Math.max(0, bw - 2), hdrH, withAlpha(OreUiPaint.cardFooter(palette), fade * 0.94f));
        canvas.fill(bx + 1, by + hdrH, Math.max(0, bw - 2), 1, withAlpha(OreUiPaint.cardDivider(palette), fade * 0.85f));
        canvas.strokeRect(bx, by, bw, bh, withAlpha(OreUiPaint.cardDivider(palette), fade * 0.92f), 1);

        // Graphical directional/reusable icon centered in the bay header (always visible across all LODs)
        int iconX = bx + Math.max(2, (bw - 9) / 2);
        int iconColor = withAlpha(palette.textSecondary(), fade * 0.92f);
        switch (kind) {
            case feedImport -> ChromeButtons.portImport(canvas, iconX, by + 1 + Math.max(1, (hdrH - 7) / 2), iconColor);
            case catalystReusable -> ChromeButtons.catalystInfinity(canvas, iconX, by + 1 + Math.max(1, (hdrH - 5) / 2), iconColor);
            case outputExport -> ChromeButtons.portExport(canvas, iconX, by + 1 + Math.max(1, (hdrH - 7) / 2), iconColor);
        }

        int slotDim = CycleChamberGeometry.terminalSlotSize;
        boolean drawJacks = kind != TerminalBayKind.catalystReusable;
        int jackRim = withAlpha(OreUiPaint.outerInk(palette), fade * 0.88f);
        int jackCore = withAlpha(palette.textSecondary(), fade * 0.90f);
        for (int i = 0; i < anchors.size(); i++) {
            CycleChamberGeometry.PortAnchor a = anchors.get(i);
            CycleTopologyModel.BoundaryPort port = a.port();
            if (a.sectionSplitBefore()) {
                int divY = a.itemY() - CycleChamberGeometry.terminalSectionGap / 2;
                canvas.fill(bx + 6, divY, Math.max(0, bw - 12), 1, withAlpha(OreUiPaint.cardDivider(palette), fade * 0.75f));
            }

            // Clean borderless resource icon + amount inside the recessed bay
            drawResource(canvas, port.resource(), resolver, palette, a.itemX() + 1, a.itemY() + 1, slotDim - 2);
            long qty = kind == TerminalBayKind.outputExport ? port.totalAmount() : port.perIterAmount();
            emitSlotAmount(canvas, a.itemX(), a.itemY(), slotDim, port.resource(), qty, palette);

            if (drawJacks) {
                // Crisp neutral port jack socket on the bay's inner conduit wall aligned 1:1 with the real DagEdgeRoute
                int jx = Math.round(a.jackX());
                int jy = Math.round(a.jackY());
                canvas.fill(jx - 2, jy - 2, 4, 4, jackRim);
                canvas.fill(jx - 1, jy - 1, 2, 2, jackCore);
            }
        }
    }

    /**
     * Draws a crisp {@code #1} / {@code #2 · ×N} sequence index badge cleanly above the top-left of an
     * inner step card inside an expanded cycle container (zero overlap with the card's header text).
     */
    public static void drawInnerCycleStepBadge(
        SceneCanvas canvas,
        DagNodeBox innerBox,
        int stepIndex,
        long batchesPerIter,
        CirrusPalette palette,
        float alpha
    ) {
        if (canvas == null || innerBox == null || palette == null) {
            return;
        }
        float fade = clampAlpha(alpha);
        String label = batchesPerIter > 1L
                ? "#" + (stepIndex + 1) + " \u00b7 \u00d7" + WorkbenchFormatters.formatAmount(batchesPerIter)
                : "#" + (stepIndex + 1);
        int w = canvas.font().width(label) + 6;
        int h = 11;
        int bx = Math.round(innerBox.x());
        int by = Math.round(innerBox.y()) - h - 1;
        int accent = palette.cycleLoopStep().accent();
        canvas.fill(bx, by, w, h, withAlpha(palette.popoverSurface(), fade * 0.96f));
        canvas.strokeRect(bx, by, w, h, withAlpha(accent, fade * 0.88f), 1);
        emitText(canvas, label, bx + 3, by + 2, withAlpha(accent, fade));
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
        emitText(
            canvas,
            ellipsize(canvas.font(), title.getString(), textW),
            textX,
            bodyTop + 4,
            withAlpha(palette.textPrimary(), fade)
        );
        Component buildCount = CirrusLangs.Workbench.Flow.buildCount
                .get(WorkbenchFormatters.formatAmount(provision.countToBuild()));
        emitText(canvas, buildCount, textX, bodyTop + 17, withAlpha(tint.accent(), fade));
        Component time = formatStepTime(node);
        int timeW = canvas.font().width(time);
        if (textX + canvas.font().width(buildCount) + 6 + timeW <= x + width - textInset) {
            emitText(canvas, time, x + width - textInset - timeW, bodyTop + 17, withAlpha(palette.textMuted(), fade));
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
        emitText(
            canvas,
            ownedText,
            ox + Math.max(3, (ow - textWBtn) / 2),
            ChromeText.centeredY(oy, oh - 1, canvas),
            withAlpha(palette.textOnAccent(), fade)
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
        drawResource(canvas, visuals.displayedPrimaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotLarge - 2);
        int textX = slotX + slotLarge + 6;
        int textW = Math.max(8, x + width - textInset - textX);
        Component title = titleOf(node, visuals, resolver);
        emitText(
            canvas,
            ellipsize(canvas.font(), title.getString(), textW),
            textX,
            bodyTop + 4,
            withAlpha(palette.textPrimary(), fade)
        );
        Component label = Component.translatable(keySetupLine);
        emitText(
            canvas,
            ellipsize(canvas.font(), label.getString(), textW),
            textX,
            bodyTop + 17,
            withAlpha(tint.accent(), fade)
        );
        drawBand(canvas, x + inset, footerY, Math.max(0, width - inset * 2), footerH, palette, fade, false);
        Component time = formatStepTime(node);
        emitText(
            canvas,
            ellipsize(canvas.font(), time.getString(), Math.max(8, width - textInset * 2)),
            x + textInset,
            ChromeText.centeredY(footerY + 1, footerH - 1, canvas),
            withAlpha(palette.textMuted(), fade)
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
        drawResource(canvas, visuals.displayedPrimaryOutput(), resolver, palette, slotX + 1, slotY + 1, slotSmall - 2);
        int textX = slotX + slotSmall + 6;
        int textW = Math.max(8, x + width - textInset - textX);
        Component title = titleOf(node, visuals, resolver);
        emitText(
            canvas,
            ellipsize(canvas.font(), title.getString(), textW),
            textX,
            bodyTop + 6,
            withAlpha(palette.textPrimary(), fade)
        );
        long amount = Math.max(1L, visuals.count());
        String qty = WorkbenchFormatters.formatResourceFlow(visuals.primaryOutput(), amount);
        emitText(canvas, qty, textX, bodyTop + 21, withAlpha(tint.accent(), fade));
        Component time = formatStepTime(node);
        int timeW = canvas.font().width(time);
        if (textX + canvas.font().width(qty) + 6 + timeW <= x + width - textInset) {
            emitText(canvas, time, x + width - textInset - timeW, bodyTop + 21, withAlpha(palette.textMuted(), fade));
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
        if (activeBatch != null) {
            String label = WorkbenchCountBadge.abbreviate(count);
            int textW = canvas.font().width(label);
            int badgeWidth = textW + 6;
            int bx = rightX - badgeWidth;
            canvas.fill(bx, y, badgeWidth, 9, withAlpha(palette.textOnDark(), fade));
            activeBatch.addText(label, bx + badgeWidth - 3 - textW, y + 1, withAlpha(palette.textOnAccent(), fade), false);
            return;
        }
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

    private static void drawInputAmountSlot(
        SceneCanvas canvas,
        InputAmount item,
        PresentationSide side,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int slotX,
        int slotY,
        int slotDim
    ) {
        StackKey displayKey = item.displayedResource();
        ContentPresentation presentation = drawPresentedResource(
            canvas,
            displayKey,
            item.sourceContent(),
            item.amount(),
            side,
            item.catalyst(),
            resolver,
            palette,
            slotX + 1,
            slotY + 1,
            slotDim - 2
        );
        if (!presentation.managesAmountOverlay()) {
            emitSlotAmount(canvas, slotX, slotY, slotDim, item.resource(), item.amount(), palette);
        }
    }

    private static void drawResource(
        SceneCanvas canvas,
        @Nullable StackKey resource,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int size
    ) {
        drawPresentedResource(
            canvas,
            resource,
            null,
            1L,
            PresentationSide.neutral,
            false,
            resolver,
            palette,
            x,
            y,
            size
        );
    }

    private static ContentPresentation drawPresentedResource(
        SceneCanvas canvas,
        @Nullable StackKey resource,
        @Nullable RecipeContent sourceContent,
        long amount,
        PresentationSide side,
        boolean catalyst,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int size
    ) {
        if (suppressResourceDraws) {
            return ContentPresentation.standardSlot(
                catalyst ? PresentationGroups.catalyst : PresentationGroups.unknown
            );
        }
        ContentStack<?, ?> stack = contentStackOf(resource, resolver);
        double chance = sourceContent != null && sourceContent != RecipeContent.empty()
                ? sourceContent.chance()
                : 1.0d;
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.dagCard,
            side,
            catalyst,
            Math.max(1L, amount),
            chance
        );
        ContentPresentationRenderer.ResolvedResource resolved = ContentPresentationRenderer.resolveForResource(
            resource,
            stack,
            sourceContent,
            ctx
        );
        ContentPresentation presentation = resolved.presentation();
        RecipeContent content = resolved.content();

        ContentPresentation.SurfaceRenderer surfaceRenderer = presentation.surfaceRenderer();
        if (surfaceRenderer != null) {
            DagRenderBatch batch = activeBatch;
            if (batch != null) {
                batch.addClippedChrome(() -> surfaceRenderer.render(canvas, content, x, y, size, size, ctx, false, 0.0f));
                if (presentation.hasOverlays() && content != RecipeContent.empty()) {
                    presentation.submitOverlays(batch.innerBatch(), content, x, y, size, size, ctx, false);
                }
            } else {
                surfaceRenderer.render(canvas, content, x, y, size, size, ctx, false, 0.0f);
                if (presentation.hasOverlays() && content != RecipeContent.empty()) {
                    ContentRenderBatch.render(
                        canvas,
                        0.0f,
                        b -> presentation.submitOverlays(b, content, x, y, size, size, ctx, false)
                    );
                }
            }
            return presentation;
        }

        int drawSize = Math.min(16, size);
        int ox = x + Math.max(0, (size - drawSize) / 2);
        int oy = y + Math.max(0, (size - drawSize) / 2);
        boolean submittedBase = false;
        if (sourceContent != null && ExecutionOverlayContentHelper.hasRenderableVisual(sourceContent)) {
            if (activeBatch != null) {
                activeBatch.addRecipeContent(sourceContent, ox, oy, drawSize, RenderOptions.baseOnly);
            } else {
                ContentRenderBatch.render(
                    canvas,
                    0.0f,
                    b -> b.submitRecipeContent(sourceContent, ox, oy, drawSize, drawSize, RenderOptions.baseOnly)
                );
            }
            submittedBase = true;
        } else if (stack != null && !stack.isEmpty()) {
            if (activeBatch != null) {
                activeBatch.addStack(stack, ox, oy, drawSize);
            } else {
                CoPilotPaint.renderStackBase(canvas, stack, ox, oy, drawSize);
            }
            submittedBase = true;
        }

        boolean submittedOverlays = false;
        if (presentation.hasOverlays() && content != RecipeContent.empty()) {
            if (activeBatch != null) {
                presentation.submitOverlays(activeBatch.innerBatch(), content, ox, oy, drawSize, drawSize, ctx, false);
            } else {
                ContentRenderBatch.render(
                    canvas,
                    0.0f,
                    b -> presentation.submitOverlays(b, content, ox, oy, drawSize, drawSize, ctx, false)
                );
            }
            submittedOverlays = true;
        }

        if (!submittedBase && !submittedOverlays && resource != null) {
            DagRenderBatch batch = activeBatch;
            ValueTypeGaugeRenderer.IconSink iconSink = (batch == null || batch.isInsideClip())
                    ? null
                    : (tex, ix, iy, sz, tintColor) -> batch.addTexture(tex, ix, iy, sz, sz, tintColor);
            Runnable fallback = () -> {
                if (ValueTypeVisualRegistry.isValueResourceKey(resource)) {
                    ValueTypeGaugeRenderer.drawMiniEmblem(
                        canvas,
                        resource.contentTypeId().toString(),
                        x,
                        y,
                        size,
                        palette,
                        OreUiPaint.themeOf(palette),
                        1.0f,
                        iconSink
                    );
                } else {
                    canvas.fill(x, y, size, size, presentation.group().accentColor());
                }
            };
            if (batch != null) {
                batch.addClippedChrome(fallback);
            } else {
                fallback.run();
            }
        }
        return presentation;
    }

    public static @Nullable ContentStack<?, ?> contentStackOf(
        @Nullable StackKey resource,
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

    public static Component formatEquivalenceTitle(
        ResourceEquivalence equivalence,
        @Nullable PlanVisualResolver resolver
    ) {
        if (equivalence.displayTag().isPresent()) {
            String tagStr = "#" + equivalence.displayTag().get().location();
            if (equivalence.isExactTagCover()) {
                return Component.translatable("cirrus.ui.workbench.flow.node.equiv_any_tag", tagStr);
            }
            return Component.translatable(
                "cirrus.ui.workbench.flow.node.equiv_any_tag_partial",
                tagStr,
                equivalence.tagMatchedCount(),
                equivalence.tagTotalCount()
            );
        }
        StackKey witness = equivalence.acceptedMembers().getFirst();
        String baseName = nameOf(witness, resolver).getString();
        return Component.translatable(
            "cirrus.ui.workbench.flow.node.equiv_any_named",
            baseName,
            equivalence.acceptedMembers().size()
        );
    }

    public static Component formatEquivalencePill(ResourceEquivalence equivalence) {
        String key = equivalence.uniformPerBatch()
                ? "cirrus.ui.workbench.flow.node.equiv_pill_uniform"
                : "cirrus.ui.workbench.flow.node.equiv_pill_mixable";
        return Component.translatable(key, equivalence.acceptedMembers().size());
    }

    public static Component titleOf(DagNodeBox node, StepVisuals visuals, @Nullable PlanVisualResolver resolver) {
        if (visuals != null && visuals.outputEquivalence() != null && visuals.outputEquivalence().isGeneralized()) {
            return formatEquivalenceTitle(visuals.outputEquivalence(), resolver);
        }
        StackKey resource = visuals == null ? null : visuals.primaryOutput();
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

    public static Component nameOf(@Nullable StackKey resource, @Nullable PlanVisualResolver resolver) {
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
        StackKey key = machine.contentKey().orElse(null);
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

    private static @Nullable StackKey resolveInput(Map<Integer, SlotBinding> bindings, InputSlot slot) {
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

    private static int textWidth(@Nullable Font font, Component component) {
        if (component == null) {
            return 0;
        }
        if (font != null) {
            return font.width(component);
        }
        String str = component.getString();
        // Headless unit tests without loaded lang tables resolve TranslatableContents to raw dot-separated keys;
        // estimate using the trailing key segment so pill visibility matches real localized text length.
        if (str.startsWith("cirrus.") && str.indexOf(' ') < 0) {
            int lastDot = str.lastIndexOf('.');
            String tail = lastDot >= 0 ? str.substring(lastDot + 1) : str;
            return Math.min(12, Math.max(4, tail.length())) * 6;
        }
        return estimateTextWidth(str);
    }

    private static int textWidth(@Nullable Font font, String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return font != null ? font.width(text) : estimateTextWidth(text);
    }

    private static int estimateTextWidth(String text) {
        int w = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            w += (script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) ? 9 : 6;
            i += Character.charCount(cp);
        }
        return w;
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
