package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RejectStepFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionStage;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.api.ui.card.CardLodTier;
import dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.flow.CardExtensionTileRenderer;
import dev.vfyjxf.cirrus.ui.workbench.flow.StepNodeCardRenderer;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionRelative;

/**
 * Inspector of the selected step: I/O slots, catalysts, machine and five-axis costs, with equivalent-candidate swap and six feedback shortcuts.
 */
public class StepInspectorWidget extends WidgetGroup<Widget> implements OreUiTooltipProvider {

    public static final int pad = 7;
    public static final int headerBandHeight = 18;
    public static final int summaryHeight = 36;
    public static final int rowHeight = 14;
    public static final int actionHeight = 20;
    public static final int slotRowHeight = 30;
    public static final int altHeaderHeight = 22;
    public static final int altRowHeight = 44;
    public static final int maxSlotRows = 5;
    public static final int maxAltRows = 4;
    private static final int sectionCardPad = 5;
    private static final int sectionHeaderHeight = 20;
    private static final int sectionGap = 6;
    private static final int valueTelemetryRowHeight = 22;
    private static final int valueTelemetryRowGap = 3;
    private static final int pipelineHeaderHeight = 14;
    private static final int pipelineStepperHeight = 22;
    private static final int scrollbarWidth = 5;
    private static final int scrollbarReserve = 7;
    private static final int scopeFooterHeight = 25;

    public record ExtensionLayoutEntry(CardExtensionTile tile, Rect rect) {}

    public enum SlotKind {
        input, catalyst
    }

    public enum Action {
        answer, applyRules, overrideStock, declareOwned, rejectStep, pinRecipe
    }

    public record SlotRow(SlotKind kind, int slotIndex, StackKey chosen, List<StackKey> alternatives) {
        public SlotRow {
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        }
    }

    private final CoPilotHost host;
    private final InspectorProjectionCard projectionCard = new InspectorProjectionCard();
    private List<ResolvedPrompt> prompts = List.of();
    private @Nullable CompiledRecipeGraph graph;
    private boolean persistToWorld;
    private @Nullable Consumer<StackKey> recipeAssistantOpener;
    private ProjectionStage selectedPipelineStage = ProjectionStage.transform;
    private @Nullable ProjectionResult projectionTraceOverride;
    private int scrollY;
    private @Nullable String lastScrolledStepId;
    private int pressedX = -1;
    private int pressedY = -1;

    public StepInspectorWidget(CoPilotHost host) {
        this.host = Objects.requireNonNull(host, "host");
        useStyle(flexShrink(0), positionRelative());
        onMouseClicked((input, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            pressedX = (int) local.x();
            pressedY = (int) local.y();
            return EventDispatch.pass;
        });
        onMouseReleased((input, context) -> {
            pressedX = -1;
            pressedY = -1;
            return EventDispatch.pass;
        });
        onMouseLeave((mx, my, ctx) -> {
            pressedX = -1;
            pressedY = -1;
        });
        onMouseClick((input, clickCount, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            return handleClick((int) local.x(), (int) local.y()) ? EventDispatch.consumed : EventDispatch.pass;
        });
        onMouseScrolled((mouseX, mouseY, scrollX, scrollYDelta, ctx) -> {
            FloatPos local = sceneToLocal(mouseX, mouseY);
            double lx = local.x();
            double ly = local.y();
            int vpTop = scrollViewportTop();
            int vpBottom = scrollViewportBottom();
            if (ly < vpTop || ly > vpBottom) {
                return EventDispatch.pass;
            }
            if (projectionCard.handleScroll(lx, ly + scrollY, scrollX, scrollYDelta)) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (Math.abs(scrollYDelta) <= 1e-4) {
                return EventDispatch.pass;
            }
            int maxScroll = maxScrollY();
            if (maxScroll <= 0) {
                return EventDispatch.pass;
            }
            int step = (int) Math.max(14, Math.round(Math.abs(scrollYDelta) * 22.0));
            int delta = scrollYDelta > 0 ? -step : step;
            int next = Math.max(0, Math.min(maxScroll, scrollY + delta));
            if (next != scrollY) {
                scrollY = next;
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    public StepInspectorWidget graph(@Nullable CompiledRecipeGraph graph) {
        this.graph = graph;
        return this;
    }

    public StepInspectorWidget prompts(List<ResolvedPrompt> prompts) {
        this.prompts = prompts == null ? List.of() : List.copyOf(prompts);
        return this;
    }

    public StepInspectorWidget onOpenRecipeAssistant(@Nullable Consumer<StackKey> opener) {
        this.recipeAssistantOpener = opener;
        return this;
    }

    public StepInspectorWidget projectionTraceOverride(@Nullable ProjectionResult override) {
        this.projectionTraceOverride = override;
        return this;
    }

    public ProjectionStage selectedPipelineStage() {
        return selectedPipelineStage;
    }

    public void selectPipelineStage(ProjectionStage stage) {
        this.selectedPipelineStage = Objects.requireNonNull(stage, "stage");
    }

    public StepNodeCardRenderer.@Nullable StepVisuals selectedVisuals() {
        PlanStep step = selectedStep();
        if (step == null) {
            return null;
        }
        return StepNodeCardRenderer.resolve(step, resolvedGraph(), inspectedTargetResource(), false);
    }

    public @Nullable StepCardContext selectedCardContext() {
        PlanStep step = selectedStep();
        StepNodeCardRenderer.StepVisuals visuals = selectedVisuals();
        if (step == null || visuals == null) {
            return null;
        }
        return StepNodeCardRenderer.buildCardContext(
            step,
            visuals,
            resolvedGraph(),
            CardLodTier.detail,
            CardSurfaceMode.inspectorDetail,
            OreUiPaint.isDark(host.palette())
        );
    }

    public List<CardExtensionTile> inspectorExtensions() {
        StepCardContext ctx = selectedCardContext();
        if (ctx == null) {
            return List.of();
        }
        return StepCardRegistry.instance().resolveExtensions(ctx);
    }

    public @Nullable ProjectionResult projectionTrace() {
        if (projectionTraceOverride != null) {
            return projectionTraceOverride;
        }
        PlanStep step = selectedStep();
        if (step == null) {
            return null;
        }
        return StepNodeCardRenderer.resolveProjectionTrace(recipeOf(step));
    }

    public int scrollY() {
        return scrollY;
    }

    public void setScrollY(int next) {
        this.scrollY = Math.max(0, Math.min(maxScrollY(), next));
    }

    public @Nullable Rect projectionConfigureRect() {
        return projectionCard.configureButtonRect();
    }

    private int scrollViewportTop() {
        return headerBandHeight + 1;
    }

    private int scrollViewportBottom() {
        int h = height();
        if (h <= 0) {
            return Math.max(headerBandHeight + 1, preferredHeight() - scopeFooterHeight);
        }
        return Math.max(scrollViewportTop(), h - scopeFooterHeight);
    }

    private int contentBottom() {
        return alternativesTop() + alternativesCardHeight() + 6;
    }

    private int alternativesCardHeight() {
        int altCount = alternativeRecipes().size();
        int bodyH = altCount == 0 ? 18 : altCount * altRowHeight;
        return altHeaderHeight + sectionCardPad + bodyH + sectionCardPad;
    }

    public int maxScrollY() {
        int h = height();
        if (h <= 0) {
            return 0;
        }
        int viewH = Math.max(0, scrollViewportBottom() - scrollViewportTop());
        int totalContentH = Math.max(0, contentBottom() - scrollViewportTop());
        return Math.max(0, totalContentH - viewH);
    }

    private int contentWidth() {
        int w = width();
        if (w <= 0) {
            return 0;
        }
        return maxScrollY() > 0 ? Math.max(40, w - scrollbarReserve) : w;
    }

    private void syncScrollForSelectedStep(@Nullable PlanStep step) {
        String stepId = step == null ? null : step.stepId();
        if (!Objects.equals(stepId, lastScrolledStepId)) {
            lastScrolledStepId = stepId;
            scrollY = 0;
            projectionCard.resetScroll();
        }
        scrollY = Math.max(0, Math.min(maxScrollY(), scrollY));
    }

    public Rect compareRecipesRect() {
        int top = alternativesTop() + (altHeaderHeight - 15) / 2;
        int btnW = 66;
        return new Rect(Math.max(pad + sectionCardPad, contentWidth() - pad - sectionCardPad - btnW), top, btnW, 15);
    }

    public boolean persistToWorld() {
        return persistToWorld;
    }

    public StepInspectorWidget setPersistToWorld(boolean persistToWorld) {
        this.persistToWorld = persistToWorld;
        return this;
    }

    public Rect scopeRect() {
        int w = Math.max(1, width());
        int h = height() > 0 ? height() : preferredHeight();
        return new Rect(pad, Math.max(0, h - 20), Math.max(24, w - pad * 2), 16);
    }

    public Optional<ProductionPlan> selectedPlan() {
        WorkbenchUiSnapshot snapshot = host.snapshot();
        return snapshot == null ? Optional.empty() : snapshot.selectedPlan();
    }

    public Set<String> selectedStepIds() {
        WorkbenchUiSnapshot snapshot = host.snapshot();
        return snapshot == null ? Set.of() : snapshot.selectedStepIds();
    }

    public @Nullable PlanStep selectedStep() {
        Set<String> selected = selectedStepIds();
        if (selected.isEmpty()) {
            return null;
        }
        String stepId = selected.iterator().next();
        for (PlanStep step : selectedPlan().map(ProductionPlan::steps).orElse(List.of())) {
            if (step.stepId().equals(stepId)) {
                return step;
            }
        }
        return null;
    }

    public List<SlotRow> slotRows() {
        PlanStep step = selectedStep();
        if (step == null) {
            return List.of();
        }
        List<SlotRow> rows = new ArrayList<>();
        switch (step) {
            case CraftStep craft -> {
                addSlotRows(rows, craft.slotBindings(), resolveRecipe(craft.recipeKey()));
                appendCatalystRows(rows, craft.catalystBindings());
            }
            case ConvertStep convert ->
                addSlotRows(rows, convert.slotBindings(), resolveRecipe(convert.conversionRecipeKey()));
            case CycleLoopStep loop -> {
                for (CraftStep template : loop.singleIterationTemplate()) {
                    addSlotRows(rows, template.slotBindings(), resolveRecipe(template.recipeKey()));
                }
            }
            case AcquireStep acquire -> {
                List<StackKey> alts = acquire.equivalence()
                        .filter(eq -> eq.isGeneralized())
                        .map(eq -> {
                            List<StackKey> out = new ArrayList<>();
                            for (StackKey m : eq.acceptedMembers()) {
                                if (!m.equals(acquire.resource())) {
                                    out.add(m);
                                    if (out.size() >= 8) {
                                        break;
                                    }
                                }
                            }
                            return List.copyOf(out);
                        })
                        .orElse(List.of());
                rows.add(new SlotRow(SlotKind.input, 0, acquire.resource(), alts));
            }
            default -> {}
        }
        return List.copyOf(rows.subList(0, Math.min(maxSlotRows, rows.size())));
    }

    private @Nullable CompiledRecipe resolveRecipe(@Nullable CompiledRecipeKey key) {
        CompiledRecipeGraph resolved = resolvedGraph();
        return key == null || resolved == null ? null : resolved.recipeByKey(key).orElse(null);
    }

    private void addSlotRows(List<SlotRow> rows, Map<Integer, SlotBinding> bindings, @Nullable CompiledRecipe recipe) {
        for (Map.Entry<Integer, SlotBinding> entry : bindings.entrySet()) {
            int slotIndex = entry.getKey();
            StackKey chosen = entry.getValue().chosenResource();
            List<StackKey> alts = entry.getValue().equivalentAlternatives();
            if (alts.isEmpty() && recipe != null) {
                alts = tagSlotAlternatives(recipe, slotIndex, chosen);
            }
            rows.add(new SlotRow(SlotKind.input, slotIndex, chosen, alts));
        }
    }

    private static List<StackKey> tagSlotAlternatives(
        CompiledRecipe recipe,
        int slotIndex,
        StackKey chosen
    ) {
        InputSlot slot = inputSlotByIndex(recipe, slotIndex);
        if (slot == null || slot.candidates().size() <= 1) {
            return List.of();
        }
        List<StackKey> out = new ArrayList<>();
        for (StackKey candidate : slot.candidates()) {
            if (!candidate.equals(chosen)) {
                out.add(candidate);
                if (out.size() >= 4) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable InputSlot inputSlotByIndex(@Nullable CompiledRecipe recipe, int slotIndex) {
        if (recipe == null) {
            return null;
        }
        for (InputSlot slot : recipe.inputs()) {
            if (slot.slotIndex() == slotIndex) {
                return slot;
            }
        }
        if (slotIndex >= 0 && slotIndex < recipe.inputs().size()) {
            return recipe.inputs().get(slotIndex);
        }
        return null;
    }

    private void appendCatalystRows(List<SlotRow> rows, Map<Integer, StackKey> catalysts) {
        for (Map.Entry<Integer, StackKey> entry : catalysts.entrySet()) {
            rows.add(new SlotRow(SlotKind.catalyst, entry.getKey(), entry.getValue(), List.of()));
        }
    }

    public List<Action> availableActions() {
        PlanStep step = selectedStep();
        if (step == null) {
            return List.of();
        }
        List<Action> actions = new ArrayList<>(Action.values().length);
        if (anchoredPrompt() != null) {
            actions.add(Action.answer);
        }
        if (step instanceof CraftStep || step instanceof ConvertStep) {
            actions.add(Action.applyRules);
        }
        if (step instanceof AcquireStep) {
            actions.add(Action.overrideStock);
        }
        if (machineOf(step) != null) {
            actions.add(Action.declareOwned);
        }
        actions.add(Action.rejectStep);
        if (recipeOf(step) != null && outputResource(step) != null) {
            actions.add(Action.pinRecipe);
        }
        return List.copyOf(actions);
    }

    public @Nullable ResolvedPrompt anchoredPrompt() {
        PlanStep step = selectedStep();
        if (step == null) {
            return null;
        }
        for (ResolvedPrompt prompt : prompts) {
            if (prompt.anchoredStepIds().contains(step.stepId())) {
                return prompt;
            }
        }
        return null;
    }

    public boolean perform(Action action) {
        PlanStep step = selectedStep();
        if (action == null || step == null) {
            return false;
        }
        return switch (action) {
            case answer -> answerAnchoredPrompt();
            case applyRules -> banStepRecipe(step);
            case overrideStock -> overrideStepStock(step);
            case declareOwned -> declareOwned(step);
            case rejectStep -> rejectStep(step);
            case pinRecipe -> pinStepRecipe(step);
        };
    }

    private boolean answerAnchoredPrompt() {
        ResolvedPrompt prompt = anchoredPrompt();
        if (prompt == null || prompt.options().isEmpty()) {
            return false;
        }
        host.refine(
            new AnswerPromptFeedback(prompt.raw().promptId(), prompt.options().get(0).raw().optionId(), persistToWorld),
            null
        );
        return true;
    }

    private boolean banStepRecipe(PlanStep step) {
        CompiledRecipeKey key = recipeOf(step);
        if (key == null) {
            return false;
        }
        GuidanceRule rule = new RecipeRule(
            CoPilotDnd.ruleId("ban_recipe", key.shortString()),
            CoPilotDnd.scopeFor(persistToWorld),
            RuleStrength.hardBan,
            key
        );
        host.refine(new ApplyRulesFeedback(List.of(rule), persistToWorld), null);
        return true;
    }

    private boolean overrideStepStock(PlanStep step) {
        if (!(step instanceof AcquireStep acquire)) {
            return false;
        }
        host.refine(new OverrideStockFeedback(acquire.resource(), acquire.amount()), null);
        return true;
    }

    private boolean declareOwned(PlanStep step) {
        MachineEntry machine = machineOf(step);
        if (machine == null) {
            return false;
        }
        host.refine(new DeclareOwnedMachineFeedback(machine, 1, persistToWorld), null);
        return true;
    }

    private boolean rejectStep(PlanStep step) {
        String planId = selectedPlan().map(ProductionPlan::planId).orElse("");
        if (planId.isEmpty()) {
            return false;
        }
        host.refine(new RejectStepFeedback(planId, step.stepId(), false, persistToWorld), null);
        return true;
    }

    private boolean pinStepRecipe(PlanStep step) {
        CompiledRecipeKey key = recipeOf(step);
        StackKey resource = outputResource(step);
        if (key == null || resource == null) {
            return false;
        }
        host.refine(new PinResourceRecipeFeedback(resource, key, persistToWorld), null);
        return true;
    }

    public boolean swapSlot(int slotIndex, StackKey alternative) {
        PlanStep step = selectedStep();
        if (step == null || alternative == null) {
            return false;
        }
        CompiledRecipe recipe = resolveRecipe(recipeOf(step));
        InputSlot slot = inputSlotByIndex(recipe, slotIndex);
        if (slot != null && slot.tagKey().isPresent()) {
            TagKey<?> tag = slot.tagKey().get();
            GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
            TagDefaultRule rule = new TagDefaultRule(
                "rule:tag:" + PlanningTagKeys.format(tag),
                scope,
                RuleStrength.hardPin,
                tag,
                alternative
            );
            host.refine(new ApplyRulesFeedback(List.of(rule), persistToWorld), null);
            return true;
        }
        CompiledRecipeKey key = alternativeRecipe(alternative, step);
        if (key == null) {
            return false;
        }
        host.refine(new PinResourceRecipeFeedback(alternative, key, persistToWorld), null);
        return true;
    }

    private @Nullable CompiledRecipeKey alternativeRecipe(StackKey alternative, PlanStep step) {
        CompiledRecipeGraph graph = resolvedGraph();
        if (graph != null) {
            for (CompiledRecipe producer : graph.producersOf(alternative)) {
                return producer.key();
            }
        }
        return recipeOf(step);
    }

    public @Nullable CompiledRecipeGraph resolvedGraph() {
        if (graph != null) {
            return graph;
        }
        if (graph == null) {
            CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedIfCreated();
            if (runtime != null) {
                return runtime.currentGraph().orElse(null);
            }
        }
        return null;
    }

    public @Nullable StackKey outputResource(PlanStep step) {
        StackKey direct = outputOf(step);
        if (direct != null) {
            return direct;
        }
        CompiledRecipeKey key = recipeOf(step);
        CompiledRecipeGraph resolved = resolvedGraph();
        if (key == null || resolved == null) {
            return null;
        }
        return resolved.recipeByKey(key).filter(recipe -> !recipe.outputs().isEmpty())
                .map(recipe -> recipe.outputs().get(0).resource()).orElse(null);
    }

    public static @Nullable MachineEntry machineOf(PlanStep step) {
        return switch (step) {
            case ProvisionMachineStep provision -> provision.machine();
            case CraftStep craft -> craft.chosenMachine().orElse(null);
            case SetupLineStep setup -> setup.primaryMachine();
            default -> null;
        };
    }

    public static @Nullable CompiledRecipeKey recipeOf(PlanStep step) {
        return switch (step) {
            case CraftStep craft -> craft.recipeKey();
            case ConvertStep convert -> convert.conversionRecipeKey();
            case CycleLoopStep loop ->
                loop.singleIterationTemplate().isEmpty() ? null : loop.singleIterationTemplate().get(0).recipeKey();
            default -> null;
        };
    }

    public static @Nullable StackKey outputOf(PlanStep step) {
        return switch (step) {
            case AcquireStep acquire -> acquire.resource();
            case LinePullStep pull -> pull.resource();
            case SetupLineStep setup -> setup.targetOutput();
            default -> null;
        };
    }

    public @Nullable StackKey inspectedTargetResource() {
        PlanStep step = selectedStep();
        if (step != null) {
            return outputResource(step);
        }
        WorkbenchUiSnapshot snapshot = host.snapshot();
        if (snapshot != null && !snapshot.targets().isEmpty()) {
            TargetDemand demand = snapshot.targets().get(0);
            return demand.resource();
        }
        return null;
    }

    public List<CompiledRecipe> alternativeRecipes() {
        CompiledRecipeGraph resolved = resolvedGraph();
        StackKey target = inspectedTargetResource();
        if (resolved == null || target == null) {
            return List.of();
        }
        List<CompiledRecipe> all = resolved.producersOf(target);
        return List.copyOf(all.subList(0, Math.min(maxAltRows, all.size())));
    }

    public int preferredHeight() {
        return contentBottom() + scopeFooterHeight + 4;
    }

    private int overviewCardTop() {
        return headerBandHeight + 6;
    }

    private int overviewCardHeight() {
        PlanStep step = selectedStep();
        if (step == null) {
            return 24;
        }
        int base = summaryHeight;
        int valueH = valueTelemetryBodyHeight();
        return valueH > 0 ? base + 5 + valueH + sectionCardPad : base + 4;
    }

    public int valueTelemetryTop() {
        PlanStep step = selectedStep();
        return step == null ? headerBandHeight + 28 : overviewCardTop() + summaryHeight + 4;
    }

    private int valueTelemetryBodyHeight() {
        StepNodeCardRenderer.StepVisuals vis = selectedVisuals();
        if (vis == null || vis.recipeValues().isEmpty()) {
            return 0;
        }
        int shown = Math.min(3, vis.recipeValues().size());
        return shown * valueTelemetryRowHeight + Math.max(0, shown - 1) * valueTelemetryRowGap;
    }

    public int extensionsTop() {
        PlanStep step = selectedStep();
        return step == null ? headerBandHeight + 28 : overviewCardTop() + overviewCardHeight() + sectionGap;
    }

    public List<ExtensionLayoutEntry> extensionTileLayout() {
        List<CardExtensionTile> tiles = inspectorExtensions();
        if (tiles.isEmpty()) {
            return List.of();
        }
        int innerW = Math.max(80, contentWidth() - pad * 2 - sectionCardPad * 2);
        int gap = CardExtensionTileRenderer.inspectorTileGap;
        int halfW = Math.max(36, (innerW - gap) / 2);
        int startX = pad + sectionCardPad;
        List<ExtensionLayoutEntry> out = new ArrayList<>(tiles.size());
        int cursorY = extensionsTop() + sectionHeaderHeight + sectionCardPad;
        int col = 0;
        int rowHeightMax = 0;
        for (CardExtensionTile tile : tiles) {
            int span = tile.inspectorColumnSpan() >= 2 ? 2 : 1;
            int h = CardExtensionTileRenderer.measureInspectorHeight(tile);
            if (span == 2) {
                if (col > 0) {
                    cursorY += rowHeightMax + gap;
                    col = 0;
                    rowHeightMax = 0;
                }
                out.add(new ExtensionLayoutEntry(tile, new Rect(startX, cursorY, innerW, h)));
                cursorY += h + gap;
            } else {
                int rx = col == 0 ? startX : startX + halfW + gap;
                out.add(new ExtensionLayoutEntry(tile, new Rect(rx, cursorY, halfW, h)));
                rowHeightMax = Math.max(rowHeightMax, h);
                col++;
                if (col >= 2) {
                    cursorY += rowHeightMax + gap;
                    col = 0;
                    rowHeightMax = 0;
                }
            }
        }
        return List.copyOf(out);
    }

    private int extensionsCardHeight() {
        List<ExtensionLayoutEntry> layout = extensionTileLayout();
        if (layout.isEmpty()) {
            return 0;
        }
        int maxBottom = extensionsTop() + sectionHeaderHeight + sectionCardPad;
        for (ExtensionLayoutEntry entry : layout) {
            maxBottom = Math.max(maxBottom, entry.rect().bottom());
        }
        return Math.max(0, maxBottom - extensionsTop() + sectionCardPad + 2);
    }

    private int extensionsSectionHeight() {
        int cardH = extensionsCardHeight();
        return cardH == 0 ? 0 : cardH + sectionGap;
    }

    public int pipelineTop() {
        return extensionsTop() + extensionsSectionHeight();
    }

    public Rect pipelineStageRect(ProjectionStage stage) {
        int innerW = Math.max(80, contentWidth() - pad * 2);
        int gap = 2;
        int pillW = Math.max(18, (innerW - gap * 3) / 4);
        int idx = stage.ordinal();
        return new Rect(pad + idx * (pillW + gap), pipelineTop() + pipelineHeaderHeight, pillW, pipelineStepperHeight);
    }

    private int pipelineSectionHeight() {
        ProjectionResult trace = projectionTrace();
        if (trace == null) {
            return 0;
        }
        return InspectorProjectionCard.totalHeight + sectionGap;
    }

    private int slotsCardTop() {
        PlanStep step = selectedStep();
        if (step == null) {
            return headerBandHeight + 28;
        }
        return pipelineTop() + pipelineSectionHeight();
    }

    public int slotsTop() {
        PlanStep step = selectedStep();
        if (step == null) {
            return headerBandHeight + 28;
        }
        return slotsCardTop() + sectionHeaderHeight + sectionCardPad;
    }

    private int slotsCardHeight() {
        int slots = slotRows().size();
        if (slots == 0) {
            return 0;
        }
        return sectionHeaderHeight + sectionCardPad + slots * slotRowHeight + sectionCardPad;
    }

    public Rect slotRect(int index) {
        int innerW = Math.max(1, contentWidth() - pad * 2 - sectionCardPad * 2);
        return new Rect(pad + sectionCardPad, slotsTop() + index * slotRowHeight, innerW, slotRowHeight - 3);
    }

    private int actionsCardTop() {
        int cardH = slotsCardHeight();
        return slotsCardTop() + (cardH == 0 ? 0 : cardH + sectionGap);
    }

    public int actionsTop() {
        return actionsCardTop() + sectionCardPad;
    }

    private int actionsCardHeight() {
        int actionRows = (availableActions().size() + 1) / 2;
        if (actionRows == 0) {
            return 0;
        }
        return sectionCardPad + actionRows * actionHeight + Math.max(0, actionRows - 1) * 4 + sectionCardPad + 2;
    }

    public Rect actionRect(int index) {
        int inner = Math.max(40, contentWidth() - pad * 2 - sectionCardPad * 2);
        int half = Math.max(20, (inner - 4) / 2);
        int top = actionsTop();
        int column = index % 2;
        int row = index / 2;
        return new Rect(pad + sectionCardPad + column * (half + 4), top + row * (actionHeight + 4), half, actionHeight);
    }

    public int alternativesTop() {
        int cardH = actionsCardHeight();
        return actionsCardTop() + (cardH == 0 ? 0 : cardH + sectionGap);
    }

    public Rect alternativeRect(int index) {
        return new Rect(
            pad + sectionCardPad,
            alternativesTop() + altHeaderHeight + sectionCardPad + index * altRowHeight,
            Math.max(1, contentWidth() - pad * 2 - sectionCardPad * 2),
            altRowHeight - 3
        );
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        Rect scope = scopeRect();
        if (scope.contains((int) localX, (int) localY)) {
            int half = Math.max(20, (scope.width() - 4) / 2);
            boolean hoveringWorld = localX >= scope.x() + half + 2;
            if (hoveringWorld) {
                return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.inspector.scope_world_title"))
                        .badge(
                            Component.translatable(persistToWorld ? "cirrus.ui.workbench.inspector.scope_active_badge" : "cirrus.ui.workbench.inspector.scope_saved_badge"),
                            persistToWorld ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                        )
                        .text(Component.translatable("cirrus.ui.workbench.inspector.scope_world_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.inspector.scope_world_footer"))
                        .build();
            }
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.inspector.scope_session_title"))
                    .badge(
                        Component.translatable(!persistToWorld ? "cirrus.ui.workbench.inspector.scope_active_badge" : "cirrus.ui.workbench.inspector.scope_temp_badge"),
                        !persistToWorld ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                    )
                    .text(Component.translatable("cirrus.ui.workbench.inspector.scope_session_desc"), OreUiRichTooltip.Tone.secondary)
                    .footer(Component.translatable("cirrus.ui.workbench.inspector.scope_session_footer"))
                    .build();
        }
        int lx = (int) localX;
        int ly = (int) localY;
        if (height() > 0 && (ly < scrollViewportTop() || ly > scrollViewportBottom())) {
            return null;
        }
        int contentY = ly + scrollY;
        for (ExtensionLayoutEntry entry : extensionTileLayout()) {
            if (entry.rect().contains(lx, contentY)) {
                CardExtensionTile tile = entry.tile();
                int accent = tile.accentColor() != 0 ? tile.accentColor() : host.palette().focusRing();
                OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(tile.title())
                        .subtitle(tile.id().toString())
                        .badge(tile.detail().getString().isEmpty() ? tile.title() : tile.detail(), accent);
                if (tile instanceof CardExtensionTile.ContentSlotTile slot) {
                    builder.icon(slot.resource());
                }
                if (tile.onClick() != null) {
                    builder.footer(Component.translatable("cirrus.ui.workbench.inspector.click_run_extension"));
                }
                return builder.build();
            }
        }
        ProjectionResult trace = projectionTrace();
        if (trace != null) {
            OreUiRichTooltip projTip = projectionCard.tooltipAt(lx, contentY);
            if (projTip != null) {
                return projTip;
            }
            int pTop = pipelineTop();
            if (contentY >= pTop && contentY < pTop + InspectorProjectionCard.totalHeight) {
                return OreUiRichTooltip.builder(CirrusLangs.Workbench.Copilot.projectionTitle.get())
                        .badge(
                            trace.runnable()
                                    ? Component.translatable("cirrus.ui.calculator.database.pipeline.runnable")
                                    : Component.translatable("cirrus.ui.calculator.database.pipeline.blocked"),
                            trace.runnable() ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.danger
                        )
                        .footer(CirrusLangs.Workbench.Copilot.projectionConfigureDesc.get())
                        .build();
            }
        }
        List<Action> actions = availableActions();
        for (int i = 0; i < actions.size(); i++) {
            if (actionRect(i).contains(lx, contentY)) {
                return buildActionTooltip(actions.get(i));
            }
        }
        if (recipeAssistantOpener != null && compareRecipesRect().contains(lx, contentY)) {
            return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.inspector.compare_title"))
                    .text(Component.translatable("cirrus.ui.workbench.inspector.compare_desc"), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        List<SlotRow> slots = slotRows();
        for (int i = 0; i < slots.size(); i++) {
            if (slotRect(i).contains(lx, contentY)) {
                SlotRow row = slots.get(i);
                StackKey hoveredAlt = alternativeAt(row, lx);
                if (hoveredAlt != null) {
                    return OreUiRichTooltip.builder(CoPilotPaint.resourceName(hoveredAlt)).icon(hoveredAlt)
                            .badge(Component.translatable("cirrus.ui.workbench.inspector.substitute_badge"), OreUiRichTooltip.Tone.costC)
                            .footer(Component.translatable("cirrus.ui.workbench.inspector.switch_variant_footer")).build();
                }
                OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(CoPilotPaint.resourceName(row.chosen()))
                        .icon(row.chosen())
                        .badge(row.kind().name().toUpperCase(Locale.ROOT), OreUiRichTooltip.Tone.accent).keyValue(
                            Component.translatable("cirrus.ui.workbench.inspector.slot_index"),
                            Component.literal("#" + (row.slotIndex() + 1)),
                            OreUiRichTooltip.Tone.primary
                        );
                if (!row.alternatives().isEmpty()) {
                    builder.keyValue(
                        Component.translatable("cirrus.ui.workbench.inspector.substitutes"),
                        Component.translatable("cirrus.ui.workbench.inspector.variants_count", row.alternatives().size()),
                        OreUiRichTooltip.Tone.costC
                    );
                    builder.footer(Component.translatable("cirrus.ui.workbench.inspector.switch_slot_footer"));
                }
                return builder.build();
            }
        }
        List<CompiledRecipe> alts = alternativeRecipes();
        for (int i = 0; i < alts.size(); i++) {
            if (alternativeRect(i).contains(lx, contentY)) {
                CompiledRecipe recipe = alts.get(i);
                String machine = recipe.machineRequirement().compatibleMachines().isEmpty()
                        ? Component.translatable("cirrus.ui.workbench.inspector.hand_crafting").getString()
                        : StepNodeCardRenderer
                                .machineNameOf(recipe.machineRequirement().compatibleMachines().get(0), null)
                                .getString();
                List<OreUiRichTooltip.ItemBadge> inputs = new ArrayList<>();
                for (InputSlot in : recipe.inputs()) {
                    if (!in.candidates().isEmpty()) {
                        StackKey cand = in.candidates().get(0);
                        inputs.add(
                            OreUiRichTooltip.ItemBadge.of(
                                cand,
                                (in.amountPerBatch() > 1L || WorkbenchFormatters.isFluid(cand))
                                        ? WorkbenchFormatters.formatResourceFlow(cand, in.amountPerBatch())
                                        : null
                            )
                        );
                    }
                }
                List<OreUiRichTooltip.ItemBadge> outputs = new ArrayList<>();
                for (OutputSlot out : recipe.outputs()) {
                    outputs.add(
                        OreUiRichTooltip.ItemBadge.of(
                            out.resource(),
                            (out.amountPerBatch() > 1L || WorkbenchFormatters.isFluid(out.resource()))
                                    ? WorkbenchFormatters.formatResourceFlow(out.resource(), out.amountPerBatch())
                                    : null
                        )
                    );
                }
                StackKey outKey = recipe.outputs().isEmpty() ? null : recipe.outputs().get(0).resource();
                return OreUiRichTooltip
                        .builder(
                            CoPilotPaint.humanizeId(
                                recipe.key().explicitRecipeId()
                                        .map(ResourceLocation::toString)
                                        .orElseGet(() -> recipe.key().systemId().toString())
                            )
                        ).icon(outKey).subtitle(machine).badge(Component.translatable("cirrus.ui.workbench.inspector.alt_recipe_badge"), OreUiRichTooltip.Tone.positive)
                        .itemFlow(Component.translatable("cirrus.ui.workbench.inspector.recipe"), inputs, outputs)
                        .footer(Component.translatable("cirrus.ui.workbench.basket.pin_recipe_footer")).build();
            }
        }
        return null;
    }

    private OreUiRichTooltip buildActionTooltip(Action action) {
        String keyBase = switch (action) {
            case answer -> "cirrus.ui.workbench.inspector.tip_action_answer";
            case applyRules -> "cirrus.ui.workbench.inspector.tip_action_ban";
            case overrideStock -> "cirrus.ui.workbench.inspector.tip_action_stock";
            case declareOwned -> "cirrus.ui.workbench.inspector.tip_action_owned";
            case rejectStep -> "cirrus.ui.workbench.inspector.tip_action_reject";
            case pinRecipe -> "cirrus.ui.workbench.inspector.tip_action_pin";
        };
        OreUiRichTooltip.Tone tone = switch (action) {
            case applyRules, rejectStep -> OreUiRichTooltip.Tone.warning;
            case declareOwned, pinRecipe -> OreUiRichTooltip.Tone.positive;
            default -> OreUiRichTooltip.Tone.accent;
        };
        return OreUiRichTooltip.builder(actionLabel(action))
                .badge(
                    Component.translatable(persistToWorld ? "cirrus.ui.workbench.assistant.scope_world" : "cirrus.ui.workbench.assistant.scope_plan"),
                    tone
                )
                .text(Component.translatable(keyBase), OreUiRichTooltip.Tone.secondary)
                .build();
    }

    public boolean selectAlternativeRecipe(CompiledRecipeKey recipeKey) {
        StackKey target = inspectedTargetResource();
        if (target == null || recipeKey == null) {
            return false;
        }
        host.refine(new PinResourceRecipeFeedback(target, recipeKey, persistToWorld), null);
        return true;
    }

    public boolean banAlternativeRecipe(CompiledRecipeKey recipeKey) {
        if (recipeKey == null) {
            return false;
        }
        GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
        RecipeRule banRule = new RecipeRule(
            "rule:ban_rec:" + recipeKey.shortString(),
            scope,
            RuleStrength.hardBan,
            recipeKey
        );
        host.refine(new ApplyRulesFeedback(List.of(banRule), persistToWorld), null);
        return true;
    }

    public Rect alternativeBanRect(Rect row) {
        int size = 14;
        return new Rect(row.right() - size - 4, row.y() + 4, size, size);
    }

    private boolean handleClick(int localX, int localY) {
        if (scopeRect().contains(localX, localY)) {
            setPersistToWorld(!persistToWorld);
            CirrusUiSound.playClickSound();
            return true;
        }
        if (height() > 0 && (localY < scrollViewportTop() || localY > scrollViewportBottom())) {
            return false;
        }
        int contentY = localY + scrollY;
        for (ExtensionLayoutEntry entry : extensionTileLayout()) {
            if (entry.rect().contains(localX, contentY) && entry.tile().onClick() != null) {
                CirrusUiSound.playClickSound();
                entry.tile().onClick().run();
                return true;
            }
        }
        PlanStep activeStep = selectedStep();
        CompiledRecipeKey activeRecipeKey = activeStep == null ? null : recipeOf(activeStep);
        if (projectionTrace() != null
                && activeRecipeKey != null
                && projectionCard.handleClick(localX, contentY, () -> host.openRecipeInDatabase(activeRecipeKey))) {
            CirrusUiSound.playClickSound();
            return true;
        }
        List<Action> actions = availableActions();
        for (int index = 0; index < actions.size(); index++) {
            if (actionRect(index).contains(localX, contentY)) {
                boolean handled = perform(actions.get(index));
                if (handled) {
                    CirrusUiSound.playClickSound();
                }
                return handled;
            }
        }
        if (recipeAssistantOpener != null
                && inspectedTargetResource() != null
                && compareRecipesRect().contains(localX, contentY)) {
            recipeAssistantOpener.accept(inspectedTargetResource());
            CirrusUiSound.playClickSound();
            return true;
        }
        List<CompiledRecipe> alternatives = alternativeRecipes();
        for (int index = 0; index < alternatives.size(); index++) {
            Rect row = alternativeRect(index);
            if (row.contains(localX, contentY)) {
                boolean handled = alternativeBanRect(row).contains(localX, contentY)
                        ? banAlternativeRecipe(alternatives.get(index).key())
                        : selectAlternativeRecipe(alternatives.get(index).key());
                if (handled) {
                    CirrusUiSound.playClickSound();
                }
                return handled;
            }
        }
        List<SlotRow> rows = slotRows();
        for (int index = 0; index < rows.size(); index++) {
            Rect row = slotRect(index);
            if (!row.contains(localX, contentY)) {
                continue;
            }
            StackKey alternative = alternativeAt(rows.get(index), localX);
            if (alternative != null) {
                CirrusUiSound.playClickSound();
                return swapSlot(rows.get(index).slotIndex(), alternative);
            }
        }
        return false;
    }

    private static final int altSlotDim = 18;
    private static final int altSlotGap = 3;
    private static final int maxVisibleAlternatives = 4;

    public @Nullable StackKey alternativeAt(SlotRow row, int localX) {
        if (row.alternatives().isEmpty()) {
            return null;
        }
        int altCount = Math.min(maxVisibleAlternatives, row.alternatives().size());
        int cursor = alternativesLeft(row);
        for (int i = 0; i < altCount; i++) {
            if (localX >= cursor && localX < cursor + altSlotDim) {
                return row.alternatives().get(i);
            }
            cursor += altSlotDim + altSlotGap;
        }
        return null;
    }

    public int alternativesLeft(SlotRow row) {
        int altCount = Math.min(maxVisibleAlternatives, Math.max(1, row.alternatives().size()));
        int rectRight = pad + Math.max(1, contentWidth() - pad * 2) - sectionCardPad;
        int altAreaW = altCount * (altSlotDim + altSlotGap);
        return Math.max(pad + sectionCardPad + 84, rectRight - 6 - altAreaW + altSlotGap);
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        CirrusPalette palette = host.palette();
        int width = width();
        int height = height();
        if (width <= 0 || height <= 0) {
            return;
        }
        PlanStep step = selectedStep();
        syncScrollForSelectedStep(step);
        int cw = contentWidth();
        int vpTop = scrollViewportTop();
        int vpBottom = scrollViewportBottom();
        int vpH = Math.max(0, vpBottom - vpTop);
        int dy = -scrollY;
        boolean inViewport = mouseY >= vpTop && mouseY <= vpBottom;
        int contentMouseX = inViewport ? mouseX : -1;
        int contentMouseY = inViewport ? mouseY + scrollY : -1;

        OreUiPaint.raisedCard(canvas, 0, 0, width, height, palette, false, false);
        OreUiPaint.headerBand(canvas, 0, 0, width, headerBandHeight, palette, false);
        if (step == null) {
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, CirrusLangs.Workbench.Copilot.tabInspector.get(), width - pad * 2),
                pad,
                ChromeText.centeredY(1, headerBandHeight, canvas),
                palette.textPrimary()
            );
            canvas.withClip(0, vpTop, width, vpH, () -> {
                CoPilotPaint.text(
                    canvas,
                    CoPilotPaint.fit(canvas, CirrusLangs.Workbench.Copilot.selectStepHint.get(), cw - pad * 2),
                    pad,
                    headerBandHeight + 8 + dy,
                    palette.textSecondary()
                );
                renderAlternatives(canvas, palette, null, cw, dy, contentMouseX, contentMouseY);
            });
            renderVerticalScrollbar(canvas, palette, width, vpTop, vpH);
            renderScope(canvas, palette, mouseX, mouseY);
            return;
        }
        renderHeaderTitle(canvas, palette, step, width);
        canvas.withClip(0, vpTop, width, vpH, () -> {
            renderStepSummary(canvas, palette, step, cw, dy);
            renderExtensions(canvas, palette, cw, dy, contentMouseX, contentMouseY);
            renderProjectionCard(canvas, palette, step, cw, dy, contentMouseX, contentMouseY, partialTicks);
            renderSlots(canvas, palette, cw, dy, contentMouseX, contentMouseY);
            renderActions(canvas, palette, cw, dy, contentMouseX, contentMouseY);
            renderAlternatives(canvas, palette, step, cw, dy, contentMouseX, contentMouseY);
        });
        renderVerticalScrollbar(canvas, palette, width, vpTop, vpH);
        renderScope(canvas, palette, mouseX, mouseY);
    }

    private void renderVerticalScrollbar(SceneCanvas canvas, CirrusPalette palette, int width, int vpTop, int vpH) {
        int maxScroll = maxScrollY();
        if (maxScroll <= 0 || vpH <= 12) {
            return;
        }
        OreUiPaint.scrollbarVertical(
            canvas,
            width - scrollbarWidth - 2,
            vpTop + 2,
            scrollbarWidth,
            vpH - 4,
            scrollY,
            maxScroll,
            vpH,
            vpH + maxScroll,
            palette,
            1.0f
        );
    }

    private void renderValueTelemetry(SceneCanvas canvas, CirrusPalette palette, int cardX, int cardWidth, int dy) {
        StepNodeCardRenderer.StepVisuals vis = selectedVisuals();
        if (vis == null || vis.recipeValues().isEmpty()) {
            return;
        }
        int rowX = cardX + sectionCardPad;
        int rowW = Math.max(40, cardWidth - sectionCardPad * 2);
        int top = valueTelemetryTop() + dy;
        canvas.fill(rowX, top - 3, rowW, 1, OreUiPaint.cardDivider(palette));
        List<StepNodeCardRenderer.ValueTelemetry> values = vis.recipeValues();
        int shown = Math.min(3, values.size());
        for (int i = 0; i < shown; i++) {
            StepNodeCardRenderer.ValueTelemetry vt = values.get(i);
            int ry = top + i * (valueTelemetryRowHeight + valueTelemetryRowGap);
            var visual = ValueTypeVisualRegistry.resolve(vt.typeId().toString());
            int accent = visual.accentColor(palette);
            canvas.fill(rowX, ry, rowW, valueTelemetryRowHeight, palette.recessedSurface());
            canvas.strokeRect(rowX, ry, rowW, valueTelemetryRowHeight, OreUiPaint.cardDivider(palette), 1);
            canvas.fill(rowX + 1, ry + 1, 2, valueTelemetryRowHeight - 2, accent);

            // Crisp 7x9 pixel lightning/metric icon
            drawTelemetryGlyph(canvas, rowX + 6, ry + (valueTelemetryRowHeight - 9) / 2, accent, vt.typeId().path());

            String perStr = visual.formatCompact(vt.perBatchAmount()) + "/b";
            Component perComp = Component.literal(perStr);
            int perW = canvas.font().width(perComp) + 10;
            int rightCursor = rowX + rowW - 4;
            if (rowW > 110) {
                OreUiPaint.tagPill(
                    canvas,
                    rightCursor - perW,
                    ry + (valueTelemetryRowHeight - 13) / 2,
                    13,
                    perComp,
                    palette.textSecondary(),
                    palette
                );
                rightCursor -= perW + 5;
            }
            String totalStr = visual.formatCompact(vt.totalAmount());
            Component totalComp = Component.literal(totalStr);
            int totalW = canvas.font().width(totalComp);
            CoPilotPaint.text(
                canvas,
                totalComp,
                Math.max(rowX + 48, rightCursor - totalW),
                ChromeText.centeredY(ry, valueTelemetryRowHeight, canvas),
                palette.textPrimary()
            );
            int labelX = rowX + 16;
            int labelMaxW = Math.max(16, rightCursor - totalW - labelX - 6);
            String label = CoPilotPaint.humanizeId(vt.typeId().path());
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, Component.literal(label), labelMaxW),
                labelX,
                ChromeText.centeredY(ry, valueTelemetryRowHeight, canvas),
                accent
            );
        }
    }

    private static void drawTelemetryGlyph(SceneCanvas canvas, int x, int y, int color, String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("energy") || lower.contains("fe") || lower.contains("rf") || lower.contains("eu") || lower.contains("power")) {
            // Crisp 7x9 pixel lightning bolt
            canvas.fill(x + 3, y, 2, 1, color);
            canvas.fill(x + 2, y + 1, 2, 1, color);
            canvas.fill(x + 1, y + 2, 2, 1, color);
            canvas.fill(x, y + 3, 6, 2, color);
            canvas.fill(x + 3, y + 5, 2, 1, color);
            canvas.fill(x + 2, y + 6, 2, 1, color);
            canvas.fill(x + 1, y + 7, 2, 1, color);
            canvas.fill(x + 1, y + 8, 1, 1, color);
        } else {
            // Crisp 7x7 pixel diamond glyph
            canvas.fill(x + 3, y + 1, 1, 1, color);
            canvas.fill(x + 2, y + 2, 3, 1, color);
            canvas.fill(x + 1, y + 3, 5, 2, color);
            canvas.fill(x + 2, y + 5, 3, 1, color);
            canvas.fill(x + 3, y + 6, 1, 1, color);
        }
    }

    private void renderExtensions(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int dy,
        int contentMouseX,
        int contentMouseY
    ) {
        List<ExtensionLayoutEntry> layout = extensionTileLayout();
        StepCardContext ctx = selectedCardContext();
        if (layout.isEmpty() || ctx == null) {
            return;
        }
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int cardY = extensionsTop() + dy;
        int cardH = extensionsCardHeight();
        OreUiPaint.raisedCard(canvas, cardX, cardY, cardW, cardH, palette, false, false);
        OreUiPaint.headerBand(canvas, cardX, cardY, cardW, sectionHeaderHeight, palette, false);
        canvas.fill(cardX + 1, cardY + 1, 2, sectionHeaderHeight - 1, palette.costC());
        CoPilotPaint.text(
            canvas,
            Component.translatable("cirrus.ui.workbench.inspector.extensions"),
            cardX + sectionCardPad + 2,
            ChromeText.centeredY(cardY, sectionHeaderHeight, canvas),
            palette.textPrimary()
        );
        Component countPill = Component.literal(String.valueOf(layout.size()));
        int pillW = canvas.font().width(countPill) + 10;
        OreUiPaint.tagPill(
            canvas,
            cardX + cardW - sectionCardPad - pillW,
            cardY + (sectionHeaderHeight - 13) / 2,
            13,
            countPill,
            palette.costC(),
            palette
        );
        for (ExtensionLayoutEntry entry : layout) {
            Rect r = entry.rect();
            boolean hovered = r.contains(contentMouseX, contentMouseY);
            CardExtensionTileRenderer.drawInspectorTile(
                canvas,
                entry.tile(),
                ctx,
                null,
                palette,
                r.x(),
                r.y() + dy,
                r.width(),
                r.height(),
                hovered
            );
        }
    }

    private void renderProjectionCard(
        SceneCanvas canvas,
        CirrusPalette palette,
        PlanStep step,
        int width,
        int dy,
        int contentMouseX,
        int contentMouseY,
        float partialTicks
    ) {
        ProjectionResult trace = projectionTrace();
        if (trace == null) {
            return;
        }
        int top = pipelineTop();
        int innerW = Math.max(40, width - pad * 2);
        boolean canConfigure = recipeOf(step) != null;
        int pressedContentX = pressedX >= 0 ? pressedX : -1;
        int pressedContentY = pressedY >= 0 ? pressedY - dy : -1;
        projectionCard.render(
            canvas,
            trace,
            palette,
            pad,
            top,
            dy,
            innerW,
            contentMouseX,
            contentMouseY,
            pressedContentX,
            pressedContentY,
            partialTicks,
            canConfigure
        );
    }

    private void renderScope(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        Rect rect = scopeRect();
        OreUiPaint.footerBand(canvas, 0, rect.y() - 3, width(), height() - rect.y() + 1, palette, false);
        int half = Math.max(20, (rect.width() - 4) / 2);
        renderScopeSegment(
            canvas,
            palette,
            new Rect(rect.x(), rect.y(), half, rect.height()),
            CirrusLangs.Workbench.Copilot.scopeSession.get(),
            !persistToWorld,
            mouseX,
            mouseY
        );
        renderScopeSegment(
            canvas,
            palette,
            new Rect(rect.x() + half + 4, rect.y(), half, rect.height()),
            CirrusLangs.Workbench.Copilot.scopeWorld.get(),
            persistToWorld,
            mouseX,
            mouseY
        );
    }

    private void renderScopeSegment(
        SceneCanvas canvas,
        CirrusPalette palette,
        Rect rect,
        Component label,
        boolean selected,
        int mouseX,
        int mouseY
    ) {
        boolean hover = rect.contains(mouseX, mouseY);
        if (selected) {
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
        Component fitted = CoPilotPaint.fit(canvas, label, Math.max(8, rect.width() - 6));
        int textW = canvas.font().width(fitted);
        canvas.drawString(
            fitted,
            rect.x() + Math.max(3, (rect.width() - textW) / 2),
            selected
                    ? ChromeText.centeredY(rect.y(), rect.height(), canvas)
                    : ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
            selected ? palette.focusRing() : (hover ? palette.textPrimary() : palette.textSecondary()),
            false
        );
    }

    private void renderHeaderTitle(SceneCanvas canvas, CirrusPalette palette, PlanStep step, int width) {
        CirrusPalette.StepTint tint = palette.stepTint(step);
        Component title = humanStepTitle(step);
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, title, width - pad * 2),
            pad,
            ChromeText.centeredY(1, headerBandHeight, canvas),
            tint.accent()
        );
    }

    private void renderStepSummary(SceneCanvas canvas, CirrusPalette palette, PlanStep step, int width, int dy) {
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int cardY = overviewCardTop() + dy;
        int cardH = overviewCardHeight();
        OreUiPaint.raisedCard(canvas, cardX, cardY, cardW, cardH, palette, false, false);

        int sumY = cardY + 6;
        MachineEntry machine = machineOf(step);
        StackKey iconRes = outputResource(step);
        if (iconRes == null && machine != null) {
            iconRes = machine.contentKey().orElse(null);
        }
        CoPilotPaint.renderSlotItem(
            canvas,
            iconRes == null ? null : CoPilotPaint.stackOf(iconRes, 1L),
            cardX + sectionCardPad + 1,
            sumY,
            22,
            palette
        );
        Component timingComp = plainCostLine(step);
        int timingW = canvas.font().width(timingComp) + 10;
        int rightCursor = cardX + cardW - sectionCardPad;
        if (cardW > 110) {
            OreUiPaint.tagPill(
                canvas,
                rightCursor - timingW,
                sumY + (22 - 13) / 2,
                13,
                timingComp,
                palette.textSecondary(),
                palette
            );
            rightCursor -= timingW + 5;
        }
        int textX = cardX + sectionCardPad + 28;
        int textW = Math.max(12, rightCursor - textX);
        Component line1 = machine != null
                ? StepNodeCardRenderer.machineNameOf(machine, null)
                : CirrusLangs.Workbench.Flow.nodeHandCraft.get();
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, line1, textW),
            textX,
            ChromeText.centeredY(sumY, 22, canvas),
            palette.textPrimary()
        );
        renderValueTelemetry(canvas, palette, cardX, cardW, dy);
    }

    private Component humanStepTitle(PlanStep step) {
        StackKey out = outputResource(step);
        if (out != null) {
            return CoPilotPaint.resourceName(out);
        }
        if (step instanceof ProvisionMachineStep provision) {
            return StepNodeCardRenderer.machineNameOf(provision.machine(), null);
        }
        return Component.literal(CoPilotPaint.humanizeId(step.stepId()));
    }

    private Component plainCostLine(PlanStep step) {
        double passive = step.stepCost().passiveWaitSeconds();
        if (passive > 0.05) {
            return CirrusLangs.Workbench.Flow.timeWait.get(WorkbenchFormatters.formatSeconds(passive));
        }
        return CirrusLangs.Workbench.Flow.timeInstant.get();
    }

    private void renderSlots(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int dy,
        int contentMouseX,
        int contentMouseY
    ) {
        List<SlotRow> rows = slotRows();
        if (rows.isEmpty()) {
            return;
        }
        PlanStep step = selectedStep();
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int cardY = slotsCardTop() + dy;
        int cardH = slotsCardHeight();
        OreUiPaint.raisedCard(canvas, cardX, cardY, cardW, cardH, palette, false, false);
        OreUiPaint.headerBand(canvas, cardX, cardY, cardW, sectionHeaderHeight, palette, false);
        canvas.fill(cardX + 1, cardY + 1, 2, sectionHeaderHeight - 1, palette.craftStep().accent());
        CoPilotPaint.text(
            canvas,
            CirrusLangs.Workbench.Copilot.inputsLabel.get(),
            cardX + sectionCardPad + 2,
            ChromeText.centeredY(cardY, sectionHeaderHeight, canvas),
            palette.textPrimary()
        );
        Component countPill = Component.literal(String.valueOf(rows.size()));
        int pillW = canvas.font().width(countPill) + 10;
        OreUiPaint.tagPill(
            canvas,
            cardX + cardW - sectionCardPad - pillW,
            cardY + (sectionHeaderHeight - 13) / 2,
            13,
            countPill,
            palette.textSecondary(),
            palette
        );
        for (int index = 0; index < rows.size(); index++) {
            SlotRow row = rows.get(index);
            Rect rawRect = slotRect(index);
            Rect rect = new Rect(rawRect.x(), rawRect.y() + dy, rawRect.width(), rawRect.height());
            boolean rowHover = rawRect.contains(contentMouseX, contentMouseY);
            canvas.fill(rect.x(), rect.y(), rect.width(), rect.height(), rowHover ? palette.cardSurfaceHover() : palette.recessedSurface());
            canvas.strokeRect(rect.x(), rect.y(), rect.width(), rect.height(), rowHover ? palette.focusRing() : OreUiPaint.cardDivider(palette), 1);
            int innerTop = rect.y() + 2;
            int innerH = Math.max(14, rect.height() - 4);
            int slotDim = 18;
            int slotY = innerTop + Math.max(0, (innerH - slotDim) / 2);
            long qty = slotRequiredAmount(step, row);
            OreUiSlotAmount.drawSlot(canvas, row.chosen(), qty, rect.x() + 5, slotY, slotDim, palette);
            int rightCursor = rect.right() - 5;
            if (!row.alternatives().isEmpty()) {
                int altCount = Math.min(maxVisibleAlternatives, row.alternatives().size());
                int altStart = alternativesLeft(row);
                int cursor = altStart;
                for (int altIndex = 0; altIndex < altCount; altIndex++) {
                    StackKey alternative = row.alternatives().get(altIndex);
                    OreUiSlotAmount.drawSlot(canvas, alternative, 1L, cursor, slotY, altSlotDim, palette);
                    cursor += altSlotDim + altSlotGap;
                }
                rightCursor = altStart - 5;
            }
            String sourceTag = slotSourceLabel(row);
            if (!sourceTag.isEmpty() && rightCursor - (rect.x() + 70) > 44) {
                Component tagComp = Component.literal(sourceTag);
                int tagW = canvas.font().width(tagComp) + 10;
                int tagColor = row.kind() == SlotKind.catalyst ? palette.costC() : slotSourceColor(row, palette);
                OreUiPaint.tagPill(
                    canvas,
                    rightCursor - tagW,
                    innerTop + Math.max(0, (innerH - OreUiPaint.minPillHeight) / 2),
                    OreUiPaint.minPillHeight,
                    tagComp,
                    tagColor,
                    palette
                );
                rightCursor -= tagW + 4;
            }
            int nameMaxW = Math.max(12, rightCursor - (rect.x() + 28));
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, CoPilotPaint.resourceName(row.chosen()), nameMaxW),
                rect.x() + 28,
                ChromeText.centeredY(innerTop, innerH, canvas),
                palette.textPrimary()
            );
        }
    }

    private long slotRequiredAmount(@Nullable PlanStep step, SlotRow row) {
        if (step == null) {
            return 0L;
        }
        if (step instanceof AcquireStep acquire) {
            return acquire.amount();
        }
        CompiledRecipeKey key = recipeOf(step);
        CompiledRecipeGraph resolved = resolvedGraph();
        if (key == null || resolved == null) {
            return 0L;
        }
        long batches = step instanceof CraftStep craft
                ? Math.max(1L, craft.batches())
                : step instanceof ConvertStep convert ? Math.max(1L, convert.batches()) : 1L;
        CompiledRecipe recipe = resolved.recipeByKey(key).orElse(null);
        if (recipe == null || row.slotIndex() < 0 || row.slotIndex() >= recipe.inputs().size()) {
            return 0L;
        }
        long perBatch = Math.max(1L, recipe.inputs().get(row.slotIndex()).amountPerBatch());
        try {
            return Math.multiplyExact(perBatch, batches);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private String slotSourceLabel(SlotRow row) {
        if (row.kind() == SlotKind.catalyst) {
            return "Catalyst";
        }
        ProductionPlan plan = selectedPlan().orElse(null);
        if (plan == null) {
            return "";
        }
        for (PlanStep candidate : plan.steps()) {
            StackKey out = outputResource(candidate);
            if (row.chosen().equals(out)) {
                return switch (candidate) {
                    case AcquireStep ignored -> "Gather";
                    case CraftStep ignored -> "Craft";
                    case ConvertStep ignored -> "Convert";
                    case LinePullStep ignored -> "Line";
                    default -> "Step";
                };
            }
        }
        return "Stock";
    }

    private int slotSourceColor(SlotRow row, CirrusPalette palette) {
        String label = slotSourceLabel(row);
        return switch (label) {
            case "Gather" -> palette.acquireStep().accent();
            case "Craft" -> palette.craftStep().accent();
            case "Convert" -> palette.convertStep().accent();
            case "Line" -> palette.linePullStep().accent();
            default -> palette.costS();
        };
    }

    private void renderActions(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int dy,
        int contentMouseX,
        int contentMouseY
    ) {
        List<Action> actions = availableActions();
        if (actions.isEmpty()) {
            return;
        }
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int cardY = actionsCardTop() + dy;
        int cardH = actionsCardHeight();
        OreUiPaint.raisedCard(canvas, cardX, cardY, cardW, cardH, palette, false, false);
        int primaryIndex = -1;
        for (int i = 0; i < actions.size(); i++) {
            Action a = actions.get(i);
            if (a == Action.answer || a == Action.declareOwned) {
                primaryIndex = i;
                break;
            }
        }
        if (primaryIndex < 0 && !actions.isEmpty()) {
            primaryIndex = actions.indexOf(Action.pinRecipe);
        }
        for (int index = 0; index < actions.size(); index++) {
            Rect rawRect = actionRect(index);
            Rect rect = new Rect(rawRect.x(), rawRect.y() + dy, rawRect.width(), rawRect.height());
            boolean hover = rawRect.contains(contentMouseX, contentMouseY);
            boolean down = hover && pressedX >= 0 && rawRect.contains(pressedX, pressedY - dy);
            boolean primary = index == primaryIndex;
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                down,
                hover,
                primary,
                false
            );
            Component label = CoPilotPaint.fit(canvas, actionLabel(actions.get(index)), Math.max(8, rect.width() - 10));
            int textW = canvas.font().width(label);
            CoPilotPaint.text(
                canvas,
                label,
                rect.x() + Math.max(4, (rect.width() - textW) / 2),
                OreUiPaint.oreButtonTextY(rect.y(), rect.height(), down, canvas),
                primary ? palette.textOnAccent() : OreUiPaint.buttonPrimaryTextColor(palette, hover && !down)
            );
        }
    }

    private void renderAlternatives(
        SceneCanvas canvas,
        CirrusPalette palette,
        @Nullable PlanStep step,
        int width,
        int dy,
        int contentMouseX,
        int contentMouseY
    ) {
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int top = alternativesTop() + dy;
        int cardH = alternativesCardHeight();
        OreUiPaint.raisedCard(canvas, cardX, top, cardW, cardH, palette, false, false);
        OreUiPaint.headerBand(canvas, cardX, top, cardW, altHeaderHeight, palette, false);
        canvas.fill(cardX + 1, top + 1, 2, altHeaderHeight - 1, palette.acquireStep().accent());
        List<CompiledRecipe> alternatives = alternativeRecipes();
        Component header = CirrusLangs.Workbench.Copilot.alternativeRecipes.get(alternatives.size());
        int headerX = cardX + sectionCardPad + 2;
        int headerMaxW = cardW - sectionCardPad * 2 - 4;
        if (recipeAssistantOpener != null && inspectedTargetResource() != null) {
            Rect rawCmp = compareRecipesRect();
            Rect cmpBtn = new Rect(rawCmp.x(), rawCmp.y() + dy, rawCmp.width(), rawCmp.height());
            boolean cmpHover = rawCmp.contains(contentMouseX, contentMouseY);
            boolean cmpDown = cmpHover && pressedX >= 0 && rawCmp.contains(pressedX, pressedY - dy);
            OreUiPaint.raisedButton(
                canvas,
                cmpBtn.x(),
                cmpBtn.y(),
                cmpBtn.width(),
                cmpBtn.height(),
                palette,
                cmpDown,
                cmpHover,
                false,
                false
            );
            Component cmpLabel = Component.translatable("cirrus.ui.workbench.common.compare_ellipsis");
            int lw = canvas.font().width(cmpLabel);
            CoPilotPaint.text(
                canvas,
                cmpLabel,
                cmpBtn.x() + Math.max(3, (cmpBtn.width() - lw) / 2),
                OreUiPaint.oreButtonTextY(cmpBtn.y(), cmpBtn.height(), cmpDown, canvas),
                OreUiPaint.buttonPrimaryTextColor(palette, cmpHover && !cmpDown)
            );
            headerMaxW = Math.max(16, cmpBtn.x() - headerX - 6);
        }
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, header, headerMaxW),
            headerX,
            ChromeText.centeredY(top, altHeaderHeight, canvas),
            palette.textPrimary()
        );
        if (alternatives.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, CirrusLangs.Workbench.Copilot.noAlternatives.get(), cardW - sectionCardPad * 2),
                cardX + sectionCardPad + 2,
                top + altHeaderHeight + sectionCardPad + 2,
                palette.textMuted()
            );
            return;
        }
        CompiledRecipeKey activeKey = step == null ? null : recipeOf(step);
        for (int index = 0; index < alternatives.size(); index++) {
            Rect rawRect = alternativeRect(index);
            Rect rect = new Rect(rawRect.x(), rawRect.y() + dy, rawRect.width(), rawRect.height());
            CompiledRecipe candidate = alternatives.get(index);
            boolean active = activeKey != null && activeKey.equals(candidate.key());
            boolean hover = rawRect.contains(contentMouseX, contentMouseY);
            canvas.fill(
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                hover ? palette.cardSurfaceHover() : palette.recessedSurface()
            );
            canvas.strokeRect(
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                active ? palette.costS() : (hover ? palette.focusRing() : OreUiPaint.cardDivider(palette)),
                1
            );

            Rect rawBanBtn = alternativeBanRect(rawRect);
            Rect banBtn = new Rect(rawBanBtn.x(), rawBanBtn.y() + dy, rawBanBtn.width(), rawBanBtn.height());
            boolean banHover = rawBanBtn.contains(contentMouseX, contentMouseY);
            OreUiPaint.raisedButton(
                canvas,
                banBtn.x(),
                banBtn.y(),
                banBtn.width(),
                banBtn.height(),
                palette,
                false,
                banHover,
                false,
                false
            );
            CoPilotPaint.text(
                canvas,
                Component.literal("\u2715"),
                banBtn.x() + 4,
                ChromeText.centeredButtonY(banBtn.y(), banBtn.height(), canvas),
                banHover ? palette.ruleHardBan() : palette.textMuted()
            );

            Component actionPill = active
                    ? CirrusLangs.Workbench.Copilot.activeRecipe.get()
                    : CirrusLangs.Workbench.Copilot.useRecipe.get();
            int pillW = canvas.font().width(actionPill) + 12;
            int pillX = banBtn.x() - pillW - 4;
            int pillY = rect.y() + 4;
            if (active) {
                OreUiPaint.tagPill(canvas, pillX, pillY, 13, actionPill, palette.costS(), palette);
            } else {
                OreUiPaint
                        .raisedButton(canvas, pillX, pillY, pillW, 14, palette, false, hover && !banHover, true, false);
                CoPilotPaint.text(
                    canvas,
                    actionPill,
                    pillX + 6,
                    ChromeText.centeredButtonY(pillY, 14, canvas),
                    palette.textOnAccent()
                );
            }

            int titleX = rect.x() + 6;
            if (!candidate.machineRequirement().compatibleMachines().isEmpty()) {
                MachineEntry firstMachine = candidate.machineRequirement().compatibleMachines().get(0);
                var mStack = firstMachine.contentKey().map(k -> CoPilotPaint.stackOf(k, 1L)).orElse(null);
                if (mStack != null && !mStack.isEmpty()) {
                    CoPilotPaint.renderStack(canvas, mStack, titleX, rect.y() + 4, 11);
                    titleX += 14;
                }
            }
            String machineTitle = candidate.machineRequirement().compatibleMachines().isEmpty()
                    ? CoPilotPaint.humanizeId(candidate.key().systemId().toString())
                    : StepNodeCardRenderer
                            .machineNameOf(candidate.machineRequirement().compatibleMachines().get(0), null)
                            .getString();
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, Component.literal(machineTitle), Math.max(12, pillX - titleX - 6)),
                titleX,
                rect.y() + 6,
                palette.textPrimary()
            );

            // Contiguous OreUI recipe grid with Minecraft-native in-slot numbers.
            List<OreUiRecipeGrid.SlotEntry> gridIns = OreUiRecipeGrid.inputsOf(candidate);
            List<OreUiRecipeGrid.SlotEntry> gridOuts = OreUiRecipeGrid.outputsOf(candidate);
            OreUiRecipeGrid.Layout gridLayout = OreUiRecipeGrid.measure(
                gridIns.size(),
                gridOuts.size(),
                OreUiRecipeGrid.compactSlotSize,
                Math.max(60, rect.width() - 12),
                1
            );
            OreUiRecipeGrid.render(canvas, gridIns, gridOuts, gridLayout, rect.x() + 6, rect.y() + 20, palette);
        }
    }

    private static String recipeFormulaSummary(CompiledRecipe recipe) {
        StringBuilder sb = new StringBuilder();
        int inLimit = Math.min(2, recipe.inputs().size());
        for (int index = 0; index < inLimit; index++) {
            InputSlot slot = recipe.inputs().get(index);
            if (index > 0) {
                sb.append(" + ");
            }
            StackKey inRes = slot.candidates().get(0);
            sb.append(WorkbenchFormatters.formatResourceFlow(inRes, slot.amountPerBatch())).append(' ')
                    .append(CoPilotPaint.resourceName(inRes).getString());
        }
        if (recipe.inputs().size() > inLimit) {
            sb.append(" +").append(recipe.inputs().size() - inLimit);
        }
        if (!recipe.outputs().isEmpty()) {
            OutputSlot out = recipe.outputs().get(0);
            sb.append(" → ").append(WorkbenchFormatters.formatResourceFlow(out.resource(), out.amountPerBatch())).append(' ')
                    .append(CoPilotPaint.resourceName(out.resource()).getString());
        }
        return sb.toString();
    }

    public Component actionLabel(Action action) {
        return switch (action) {
            case answer -> CirrusLangs.Workbench.Copilot.tabPrompts.get();
            case applyRules -> CirrusLangs.Workbench.Action.banRecipe.get();
            case overrideStock -> CirrusLangs.Workbench.Action.overrideStock.get();
            case declareOwned -> CirrusLangs.Workbench.Action.declareOwned.get();
            case rejectStep -> CirrusLangs.Workbench.Copilot.skip.get();
            case pinRecipe -> CirrusLangs.Workbench.Action.replaceRecipe.get();
        };
    }
}
