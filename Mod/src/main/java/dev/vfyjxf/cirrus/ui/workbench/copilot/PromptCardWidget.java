package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor.RouteOptionSummary;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPromptOption;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.taffy.style.TaffyDimension;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.TagKey;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionRelative;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

/**
 * Modern OreUI decision card for a {@link ResolvedPrompt}: compact subject header, multi-channel
 * route comparison cards (with facility icon strips, net material diff chips, and one-click
 * ownership/ban actions) or clean legacy controls, and a tactile session/world scope bar —
 * strictly free of indicator bars or gauge meters.
 */
public class PromptCardWidget extends WidgetGroup<Widget> implements OreUiTooltipProvider {

    public static final int hoverPreviewMs = 120;
    public static final int fullWidth = 296;
    public static final int compactWidth = 224;
    public static final int headerHeight = 30;
    public static final int headerIcon = 20;
    public static final int optionHeight = 22;
    public static final int pad = 6;
    public static final int footerHeight = 22;

    private static final int routeCardHeaderH = 16;
    private static final int routeCardStripH = 22;
    private static final int routeCardActionH = 19;
    private static final int routeCardPad = 5;
    private static final int routeCardGap = 5;
    private static final int facilitySlotSize = 18;
    private static final int maxFacilityIcons = 4;

    private static final int tagSlotSize = 20;
    private static final int tagSlotGap = 3;
    private static final int tagSearchHeight = 16;
    private static final int maxVisibleTagRows = 4;
    private static final int inlineControlHeight = 16;
    private static final int altRecipeRowHeight = 18;
    private static final int wrappedOptionHeight = 32;

    public enum PreviewKind {
        banRecipe, ownMachine, buildMachine, pickVariant, treatFree
    }

    public record PreviewSubject(
        PreviewKind kind,
        Set<String> stepIds,
        @Nullable MachineEntry machine,
        @Nullable CompiledRecipeKey recipeKey,
        @Nullable StackKey resource
    ) {
        public PreviewSubject {
            stepIds = stepIds == null ? Set.of() : Set.copyOf(stepIds);
        }
    }

    public interface PreviewListener {
        void onPreview(@Nullable PreviewSubject subject);
    }

    public record RecipePreview(List<StackKey> inputs, List<StackKey> outputs) {
        public RecipePreview {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
        }

        public boolean isEmpty() {
            return inputs.isEmpty() && outputs.isEmpty();
        }
    }

    private final CoPilotHost host;
    private final ResolvedPrompt prompt;
    private final boolean compact;

    private @Nullable PreviewListener previewListener;
    private @Nullable Consumer<TagKey<?>> candidateRequestListener;
    private @Nullable CompiledRecipeGraph graph;
    private boolean persistToWorld;
    private boolean allCandidatesExpanded;
    private String tagSearchQuery = "";
    private boolean tagSearchFocused;
    private int tagScrollY;
    private @Nullable Rect tagSearchRect;
    private @Nullable Rect tagSearchClearRect;
    private @Nullable Rect tagGridViewportRect;
    private @Nullable StackKey pickedTagMember;
    private int ownedMachineCount = 1;
    private long declaredStockAmount = -1L;
    private @Nullable PreviewSubject firedPreview;
    private @Nullable String answeredOptionId;
    private int hoveredOption = -1;
    private long hoverStartedAtMs;
    private int renderedMouseX = -1;
    private int renderedMouseY = -1;
    private int[] measuredOptionHeights = new int[0];
    private int lastMeasuredWidth = -1;
    private int lastSyncedHeight = -1;

    public PromptCardWidget(CoPilotHost host, ResolvedPrompt prompt, boolean compact, boolean defaultPersistToWorld) {
        this.host = Objects.requireNonNull(host, "host");
        this.prompt = Objects.requireNonNull(prompt, "prompt");
        this.compact = compact;
        this.persistToWorld = defaultPersistToWorld;
        useStyle(
            widthOf(TaffyDimension.percent(1f)),
            minWidth(0),
            heightOf(preferredHeight()),
            flexShrink(0),
            positionRelative()
        );

        onMouseClick((input, clickCount, context) -> {
            FloatPos local = input.mouseRelative(this);
            int lx = (int) local.x();
            int ly = (int) local.y();
            if (input.isRightClick()) {
                if (kind() == DecisionPromptKind.materialFamilyAnchor
                        && tagSearchRect != null
                        && tagSearchRect.contains(lx, ly)) {
                    tagSearchQuery = "";
                    tagScrollY = 0;
                    CirrusUiSound.playClickSound();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            if (handleFooterClick(lx, ly)) {
                CirrusUiSound.playClickSound();
                return EventDispatch.consumed;
            }
            if (isRouteForkCard()) {
                if (handleRouteForkClick(lx, ly)) {
                    CirrusUiSound.playClickSound();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (handleLegacyBodyClick(lx, ly)) {
                CirrusUiSound.playClickSound();
                return EventDispatch.consumed;
            }
            int optIndex = optionIndexAt(lx, ly);
            if (optIndex >= 0) {
                choose(optIndex);
                CirrusUiSound.playClickSound();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onMouseScrolled((mouseX, mouseY, scrollX, scrollYDelta, ctx) -> {
            Rect viewport = tagGridViewportRect;
            if (kind() != DecisionPromptKind.materialFamilyAnchor || viewport == null) {
                return EventDispatch.pass;
            }
            FloatPos local = sceneToLocal(mouseX, mouseY);
            if (!viewport.contains(local.x(), local.y())) {
                return EventDispatch.pass;
            }
            int maxScroll = tagGridMaxScroll();
            if (maxScroll <= 0) {
                return EventDispatch.pass;
            }
            int delta = scrollYDelta > 0 ? -(tagSlotSize + tagSlotGap) : (tagSlotSize + tagSlotGap);
            int next = Math.max(0, Math.min(maxScroll, tagScrollY + delta));
            if (next == tagScrollY) {
                return EventDispatch.pass;
            }
            tagScrollY = next;
            ctx.consume();
            return EventDispatch.consumed;
        });

        onKeyPressed((input, context) -> {
            if (!tagSearchFocused || kind() != DecisionPromptKind.materialFamilyAnchor) {
                return EventDispatch.pass;
            }
            if (input.isKey(GLFW.GLFW_KEY_ESCAPE)) {
                tagSearchFocused = false;
                return EventDispatch.consumed;
            }
            if (input.isKey(GLFW.GLFW_KEY_BACKSPACE)) {
                if (!tagSearchQuery.isEmpty()) {
                    tagSearchQuery = tagSearchQuery.substring(0, tagSearchQuery.length() - 1);
                    tagScrollY = 0;
                }
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onCharTyped((codePoint, modifiers, ctx) -> {
            if (!tagSearchFocused || kind() != DecisionPromptKind.materialFamilyAnchor) {
                return EventDispatch.pass;
            }
            if (codePoint >= 32 && codePoint != 127 && tagSearchQuery.length() < 48) {
                tagSearchQuery = tagSearchQuery + Character.toString(codePoint);
                tagScrollY = 0;
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
        onTick(() -> fireHoverPreview(System.currentTimeMillis()));
    }

    public CoPilotHost host() {
        return host;
    }

    public ResolvedPrompt prompt() {
        return prompt;
    }

    //region public API & test/host hooks

    public boolean compact() {
        return compact;
    }

    public PromptCardWidget previewListener(@Nullable PreviewListener listener) {
        this.previewListener = listener;
        return this;
    }

    public PromptCardWidget candidateRequestListener(@Nullable Consumer<TagKey<?>> listener) {
        this.candidateRequestListener = listener;
        return this;
    }

    public PromptCardWidget graph(@Nullable CompiledRecipeGraph graph) {
        this.graph = graph;
        return this;
    }

    public boolean persistToWorld() {
        return persistToWorld;
    }

    public PromptCardWidget setPersistToWorld(boolean persistToWorld) {
        this.persistToWorld = persistToWorld;
        return this;
    }

    public int preferredWidth() {
        return compact ? compactWidth : fullWidth;
    }

    public @Nullable String answeredOptionId() {
        return answeredOptionId;
    }

    public boolean answered() {
        return answeredOptionId != null;
    }

    public void choose(int index) {
        if (index < 0) {
            return;
        }
        if (index >= prompt.options().size()) {
            openAllCandidates();
            return;
        }
        ResolvedPromptOption option = prompt.options().get(index);
        answeredOptionId = option.raw().optionId();
        Optional<HumanFeedback> followUp = option.raw().followUp();
        if (followUp.isPresent()) {
            host.refine(scoped(followUp.get()), null);
            return;
        }
        host.refine(new AnswerPromptFeedback(prompt.raw().promptId(), option.raw().optionId(), persistToWorld), null);
    }

    /**
     * Dispatches a secondary contextual action registered on the prompt (such as one-click bulk
     * facility ownership declaration or banning a route option).
     */
    public void chooseActionId(String actionOptionId) {
        if (actionOptionId == null || actionOptionId.isEmpty()) {
            return;
        }
        answeredOptionId = actionOptionId;
        host.refine(new AnswerPromptFeedback(prompt.raw().promptId(), actionOptionId, persistToWorld), null);
    }

    public HumanFeedback scoped(HumanFeedback feedback) {
        if (feedback instanceof DeclareOwnedMachineFeedback owned) {
            int count = kind() == DecisionPromptKind.machineAvailability
                    ? Math.max(1, ownedMachineCount)
                    : owned.ownedCount();
            return new DeclareOwnedMachineFeedback(owned.machine(), count, persistToWorld);
        }
        return feedback;
    }

    public boolean allCandidatesExpanded() {
        return allCandidatesExpanded;
    }

    public int ownedMachineCount() {
        return ownedMachineCount;
    }

    public long declaredStockAmount() {
        if (declaredStockAmount < 0L) {
            long gather = gatherTotal();
            boolean fluid = WorkbenchFormatters.isFluid(prompt.primaryResource());
            declaredStockAmount = gather > 0L ? gather : (fluid ? 1_000L : 16L);
        }
        return declaredStockAmount;
    }

    public void pickTagCandidate(StackKey member) {
        TagKey<?> tag = prompt.tag();
        if (tag == null || member == null) {
            return;
        }
        pickedTagMember = member;
        GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
        TagDefaultRule rule = new TagDefaultRule(
            "rule:tag:" + PlanningTagKeys.format(tag),
            scope,
            RuleStrength.hardPin,
            tag,
            member
        );
        answeredOptionId = "pick:" + member.canonicalKey();
        host.refine(new ApplyRulesFeedback(List.of(rule), persistToWorld), null);
    }

    public void openAllCandidates() {
        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            allCandidatesExpanded = !allCandidatesExpanded;
            syncCardHeight();
        }
        TagKey<?> tag = prompt.tag();
        if (candidateRequestListener != null && tag != null) {
            candidateRequestListener.accept(tag);
        }
    }

    public int preferredHeight() {
        if (isRouteForkCard()) {
            RouteForkDescriptor fork = routeFork();
            int y = headerHeight + pad;
            int count = Math.min(3, fork.options().size());
            for (int i = 0; i < count; i++) {
                y += routeOptionCardHeight(fork.options().get(i));
                if (i + 1 < count) {
                    y += routeCardGap;
                }
            }
            return y + pad + footerHeight + 3;
        }
        int optionsH = totalLegacyOptionsHeight();
        return legacyOptionTop() + optionsH + footerHeight + (optionsH > 0 ? 7 : 4);
    }

    public Rect optionRect(int index) {
        int width = Math.max(24, cardWidth() - pad * 2);
        if (isRouteForkCard()) {
            RouteForkDescriptor fork = routeFork();
            int count = Math.min(3, fork.options().size());
            if (index < 0 || index >= count) {
                return new Rect(pad, headerHeight + pad, width, 0);
            }
            int y = headerHeight + pad;
            for (int i = 0; i < index; i++) {
                y += routeOptionCardHeight(fork.options().get(i)) + routeCardGap;
            }
            return new Rect(pad, y, width, routeOptionCardHeight(fork.options().get(index)));
        }
        int y = legacyOptionTop();
        for (int i = 0; i < index; i++) {
            y += legacyOptionRowHeight(i);
        }
        return new Rect(pad, y, width, legacyOptionRowHeight(index) - 3);
    }

    public int optionIndexAt(int localX, int localY) {
        int count = isRouteForkCard() ? Math.min(3, routeFork().options().size()) : legacyOptionRowCount();
        for (int index = 0; index < count; index++) {
            if (optionRect(index).contains(localX, localY)) {
                return index;
            }
        }
        return -1;
    }

    public @Nullable PreviewSubject previewFor(int index) {
        if (isRouteForkCard()) {
            RouteForkDescriptor fork = routeFork();
            if (index < 0 || index >= fork.options().size()) {
                return null;
            }
            RouteOptionSummary opt = fork.options().get(index);
            MachineEntry machine = opt.unownedFacilityItems().isEmpty()
                    ? null
                    : MachineEntry.fromKey(opt.unownedFacilityItems().get(0));
            PreviewKind pk = opt.unownedFacilityItems().isEmpty()
                    ? PreviewKind.treatFree
                    : PreviewKind.buildMachine;
            return new PreviewSubject(pk, prompt.anchoredStepIds(), machine, opt.divergenceRecipe(), fork.divergenceResource());
        }
        if (index < 0 || index >= prompt.options().size()) {
            return null;
        }
        ResolvedPromptOption option = prompt.options().get(index);
        Set<String> anchors = prompt.anchoredStepIds();
        for (GuidanceRule rule : option.raw().compiledRules()) {
            if (rule instanceof MachineRule machineRule) {
                PreviewKind pk = machineRule.willingToBuildNew() ? PreviewKind.buildMachine : PreviewKind.ownMachine;
                return new PreviewSubject(pk, anchors, machineRule.machine(), null, null);
            }
        }
        if (option.raw().followUp().orElse(null) instanceof DeclareOwnedMachineFeedback owned) {
            return new PreviewSubject(PreviewKind.ownMachine, anchors, owned.machine(), null, null);
        }
        if (option.variantResource() != null) {
            return new PreviewSubject(PreviewKind.pickVariant, anchors, null, null, option.variantResource());
        }
        for (GuidanceRule rule : option.raw().compiledRules()) {
            if (rule instanceof TagDefaultRule tagDefault) {
                return new PreviewSubject(PreviewKind.pickVariant, anchors, null, null, tagDefault.preferredMember());
            }
            if (rule instanceof ResourceRule resourceRule) {
                PreviewKind pk = resourceRule.treatAsFreeBaseSource() ? PreviewKind.treatFree : PreviewKind.banRecipe;
                return new PreviewSubject(pk, anchors, null, null, resourceRule.resource());
            }
            if (rule instanceof ModNamespaceRule modRule) {
                PreviewKind pk = (modRule.strength() == RuleStrength.hardBan || modRule.strength() == RuleStrength.softPenalize)
                        ? PreviewKind.banRecipe
                        : PreviewKind.ownMachine;
                return new PreviewSubject(pk, anchors, null, null, prompt.primaryResource());
            }
        }
        if (prompt.recipeKey() != null) {
            return new PreviewSubject(PreviewKind.banRecipe, anchors, null, prompt.recipeKey(), null);
        }
        if (prompt.primaryMachine() != null) {
            return new PreviewSubject(PreviewKind.ownMachine, anchors, prompt.primaryMachine(), null, null);
        }
        if (prompt.primaryResource() != null) {
            return new PreviewSubject(PreviewKind.treatFree, anchors, null, null, prompt.primaryResource());
        }
        return null;
    }

    public @Nullable PreviewSubject fireHoverPreview(long nowMs) {
        int index = renderedMouseX < 0 ? -1 : optionIndexAt(renderedMouseX, renderedMouseY);
        return hoverUpdate(index, nowMs);
    }

    public @Nullable PreviewSubject hoverUpdate(int index, long nowMs) {
        if (index != hoveredOption) {
            hoveredOption = index;
            hoverStartedAtMs = nowMs;
            firedPreview = null;
            if (index < 0 && previewListener != null) {
                previewListener.onPreview(null);
            }
            return null;
        }
        if (index < 0 || nowMs - hoverStartedAtMs < hoverPreviewMs) {
            return null;
        }
        PreviewSubject subject = previewFor(index);
        if (subject == null || subject.equals(firedPreview)) {
            return null;
        }
        firedPreview = subject;
        if (previewListener != null) {
            previewListener.onPreview(subject);
        }
        return subject;
    }

    public int hoveredOption() {
        return hoveredOption;
    }

    public long gatherTotal() {
        StackKey resource = prompt.primaryResource();
        Optional<ProductionPlan> plan = host.snapshot().selectedPlan();
        if (resource == null || plan.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        for (PlanStep step : plan.get().steps()) {
            if (step instanceof AcquireStep acquire && acquire.resource().sameIdentity(resource)) {
                total += acquire.amount();
            }
        }
        return total;
    }

    public List<StackKey> tagCandidates() {
        Set<StackKey> candidates = new LinkedHashSet<>();
        for (ResolvedPromptOption option : prompt.options()) {
            if (option.variantResource() != null) {
                candidates.add(option.variantResource());
            }
            for (GuidanceRule rule : option.raw().compiledRules()) {
                if (rule instanceof TagDefaultRule tagDefault) {
                    candidates.add(tagDefault.preferredMember());
                }
            }
        }
        TagKey<?> tag = prompt.tag();
        CompiledRecipeGraph resolved = resolvedGraph();
        if (tag != null && resolved != null) {
            Optional<ProductionPlan> activePlan = host.snapshot().selectedPlan();
            if (activePlan.isPresent()) {
                for (PlanStep step : activePlan.get().steps()) {
                    if (step instanceof CraftStep craft) {
                        resolved.recipeByKey(craft.recipeKey())
                                .ifPresent(recipe -> collectTagSlotCandidates(recipe, tag, candidates));
                    }
                }
            }
            if (!candidates.isEmpty()) {
                StackKey seed = candidates.iterator().next();
                for (CompiledRecipe consumer : resolved.consumersOf(seed)) {
                    collectTagSlotCandidates(consumer, tag, candidates);
                }
            }
        }
        return List.copyOf(candidates);
    }

    public List<CompiledRecipe> alternativeRecipes() {
        CompiledRecipeGraph resolved = resolvedGraph();
        CompiledRecipeKey currentKey = prompt.recipeKey();
        if (resolved == null || currentKey == null) {
            return List.of();
        }
        Optional<CompiledRecipe> currentOpt = resolved.recipeByKey(currentKey);
        if (currentOpt.isEmpty() || currentOpt.get().outputs().isEmpty()) {
            return List.of();
        }
        StackKey primaryOutput = currentOpt.get().outputs().get(0).resource();
        List<CompiledRecipe> alts = new ArrayList<>();
        for (CompiledRecipe producer : resolved.producersOf(primaryOutput)) {
            if (!producer.key().equals(currentKey)) {
                alts.add(producer);
                if (alts.size() >= 2) {
                    break;
                }
            }
        }
        return List.copyOf(alts);
    }

    public RecipePreview recipePreview() {
        CompiledRecipeKey key = prompt.recipeKey();
        CompiledRecipeGraph resolved = resolvedGraph();
        if (key == null || resolved == null) {
            return new RecipePreview(List.of(), List.of());
        }
        Optional<CompiledRecipe> recipe = resolved.recipeByKey(key);
        if (recipe.isEmpty()) {
            return new RecipePreview(List.of(), List.of());
        }
        List<StackKey> inputs = new ArrayList<>();
        for (InputSlot slot : recipe.get().inputs()) {
            inputs.add(slot.candidates().get(0));
        }
        List<StackKey> outputs = new ArrayList<>();
        for (OutputSlot slot : recipe.get().outputs()) {
            outputs.add(slot.resource());
        }
        return new RecipePreview(inputs, outputs);
    }

    public @Nullable CompiledRecipeGraph resolvedGraph() {
        if (graph != null) {
            return graph;
        }
        CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedIfCreated();
        return runtime == null ? null : runtime.currentGraph().orElse(null);
    }

    //endregion

    //region tooltips (rich OreUI context on hover; zero indicator meters)

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        int lx = (int) localX;
        int ly = (int) localY;
        int footerTop = preferredHeight() - 2 - footerHeight;
        if (ly >= footerTop) {
            return OreUiRichTooltip.builder(
                persistToWorld
                        ? CirrusLangs.Workbench.Copilot.tooltipScopeWorldTitle.get()
                        : CirrusLangs.Workbench.Copilot.tooltipScopeSessionTitle.get()
            )
                    .badge(
                        (persistToWorld
                                ? CirrusLangs.Workbench.Copilot.tooltipScopeWorldBadge.get()
                                : CirrusLangs.Workbench.Copilot.tooltipScopeSessionBadge.get()).getString(),
                        persistToWorld ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                    )
                    .text(
                        persistToWorld
                                ? CirrusLangs.Workbench.Copilot.tooltipScopeWorldDesc.get()
                                : CirrusLangs.Workbench.Copilot.tooltipScopeSessionDesc.get(),
                        OreUiRichTooltip.Tone.secondary
                    )
                    .footer(CirrusLangs.Workbench.Copilot.tooltipScopeFooter.get())
                    .build();
        }

        if (isRouteForkCard()) {
            return routeForkTooltipAt(lx, ly);
        }

        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            StackKey hoveredCandidate = tagCandidateAt(lx, ly);
            if (hoveredCandidate != null) {
                String tag = prompt.tag() == null ? "-" : PlanningTagKeys.format(prompt.tag());
                return OreUiRichTooltip.builder(CoPilotPaint.resourceName(hoveredCandidate))
                        .icon(hoveredCandidate)
                        .badge("#" + tag, OreUiRichTooltip.Tone.accent)
                        .subtitle(hoveredCandidate.displayId())
                        .text(
                            CirrusLangs.Workbench.Copilot.tagCandidateTooltip.get(tag),
                            OreUiRichTooltip.Tone.secondary
                        )
                        .build();
            }
        }

        StackKey subjectIcon = subjectResource();
        Component subjectName = subjectDisplayName();
        int optIndex = optionIndexAt(lx, ly);
        if (optIndex >= 0 && optIndex < prompt.options().size()) {
            return OreUiRichTooltip.builder(optionLabel(optIndex))
                    .icon(subjectIcon)
                    .badge(kindLabel().getString(), OreUiRichTooltip.Tone.accent)
                    .subtitle(subjectName)
                    .keyValue(
                        CirrusLangs.Workbench.Copilot.tooltipRuleScope.get(),
                        persistToWorld
                                ? CirrusLangs.Workbench.Copilot.tooltipScopeWorld.get()
                                : CirrusLangs.Workbench.Copilot.tooltipScopeSession.get(),
                        persistToWorld ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                    )
                    .footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get())
                    .build();
        }

        return OreUiRichTooltip.builder(subjectName)
                .icon(subjectIcon)
                .badge(kindLabel().getString(), OreUiRichTooltip.Tone.accent)
                .subtitle(title())
                .text(subtitle(), OreUiRichTooltip.Tone.secondary)
                .footer(CirrusLangs.Workbench.Copilot.tooltipCardFooter.get())
                .build();
    }

    private OreUiRichTooltip routeForkTooltipAt(int lx, int ly) {
        RouteForkDescriptor fork = routeFork();
        int optIndex = optionIndexAt(lx, ly);
        if (optIndex >= 0 && optIndex < fork.options().size()) {
            RouteOptionSummary opt = fork.options().get(optIndex);
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(CoPilotPaint.systemDisplayName(opt.systemId()))
                    .icon(fork.divergenceResource())
                    .badge(routeOptionBadgeText(opt).getString(), routeOptionBadgeTone(opt))
                    .subtitle(CoPilotPaint.resourceName(fork.divergenceResource()));
            if (!opt.unownedFacilityItems().isEmpty()) {
                StringBuilder facs = new StringBuilder();
                for (int i = 0; i < opt.unownedFacilityItems().size(); i++) {
                    if (i > 0) facs.append(", ");
                    facs.append(CoPilotPaint.resourceName(opt.unownedFacilityItems().get(i)).getString());
                }
                builder.keyValue(
                    CirrusLangs.Workbench.Copilot.routeNewFacilities.get(opt.unownedFacilityItems().size()),
                    Component.literal(facs.toString()),
                    OreUiRichTooltip.Tone.warning
                );
            }
            if (!opt.baseMaterialDelta().isEmpty()) {
                for (Map.Entry<StackKey, Long> e : opt.baseMaterialDelta().entrySet()) {
                    long d = e.getValue();
                    String sign = d > 0 ? "+" : "";
                    builder.keyValue(
                        CoPilotPaint.resourceName(e.getKey()),
                        Component.literal(sign + d),
                        d < 0 ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.secondary
                    );
                }
            }
            if (!opt.unpromotedLeafSources().isEmpty()) {
                StringBuilder leaves = new StringBuilder();
                int cap = Math.min(3, opt.unpromotedLeafSources().size());
                for (int i = 0; i < cap; i++) {
                    if (i > 0) leaves.append(", ");
                    leaves.append(CoPilotPaint.resourceName(opt.unpromotedLeafSources().get(i)).getString());
                }
                builder.keyValue(
                    CirrusLangs.Workbench.Copilot.promptKindSource.get(),
                    Component.literal(leaves.toString()),
                    OreUiRichTooltip.Tone.warning
                );
            }
            builder.keyValue(
                CirrusLangs.Workbench.Copilot.tooltipRuleScope.get(),
                persistToWorld
                        ? CirrusLangs.Workbench.Copilot.tooltipScopeWorld.get()
                        : CirrusLangs.Workbench.Copilot.tooltipScopeSession.get(),
                persistToWorld ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
            );
            builder.footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get());
            return builder.build();
        }
        return OreUiRichTooltip.builder(headerSubjectTitle())
                .icon(fork.divergenceResource())
                .badge(kindLabel().getString(), fork.blockingPause() ? OreUiRichTooltip.Tone.warning : OreUiRichTooltip.Tone.accent)
                .subtitle(title())
                .text(subtitle(), OreUiRichTooltip.Tone.secondary)
                .footer(CirrusLangs.Workbench.Copilot.tooltipCardFooter.get())
                .build();
    }

    //endregion

    //region rendering

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        renderedMouseX = mouseX;
        renderedMouseY = mouseY;
        int width = width();
        int height = height();
        if (width <= 0 || height <= 0) {
            return;
        }
        syncDynamicMetrics(canvas, width);
        CirrusPalette palette = host.palette();

        // Outer sharp OreUI card frame
        OreUiPaint.raisedCard(canvas, 0, 0, width, height, palette, false, false);
        renderHeader(canvas, palette, width);

        if (isRouteForkCard()) {
            renderRouteForkBody(canvas, palette, width, mouseX, mouseY);
        } else {
            renderLegacyBody(canvas, palette, width, mouseX, mouseY);
            renderLegacyOptions(canvas, palette, mouseX, mouseY);
        }

        renderFooter(canvas, palette, width, mouseX, mouseY);
    }

    private void renderHeader(SceneCanvas canvas, CirrusPalette palette, int width) {
        OreUiPaint.headerBand(canvas, 0, 0, width, headerHeight, palette, false);
        int iconX = pad;
        int iconY = (headerHeight - headerIcon) / 2;
        StackKey subjectRes = subjectResource();
        if (subjectRes != null) {
            CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(subjectRes, 1L), iconX, iconY, headerIcon, palette);
        } else {
            OreUiPaint.slot(canvas, iconX, iconY, headerIcon, palette);
        }

        Component badge = kindLabel();
        int badgeW = canvas.font().width(badge) + 10;
        int badgeX = Math.max(iconX + headerIcon + 28, width - pad - badgeW);
        int badgeY = (headerHeight - 13) / 2;
        OreUiPaint.tagPill(canvas, badgeX, badgeY, 13, badge, kindAccent(palette), palette);

        int titleX = iconX + headerIcon + 6;
        int titleMaxW = Math.max(16, badgeX - titleX - 6);
        Component subjectTitle = headerSubjectTitle();
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, subjectTitle, titleMaxW),
            titleX,
            ChromeText.centeredY(0, headerHeight, canvas),
            palette.textPrimary()
        );
    }

    private void renderRouteForkBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int width,
        int mouseX,
        int mouseY
    ) {
        RouteForkDescriptor fork = routeFork();
        int count = Math.min(3, fork.options().size());
        int cardX = pad;
        int cardW = Math.max(40, width - pad * 2);
        int curY = headerHeight + pad;

        for (int i = 0; i < count; i++) {
            RouteOptionSummary opt = fork.options().get(i);
            int cardH = routeOptionCardHeight(opt);
            Rect cardRect = new Rect(cardX, curY, cardW, cardH);
            boolean cardHovered = cardRect.contains(mouseX, mouseY);
            boolean isChosen = Objects.equals(answeredOptionId, opt.optionId())
                    || (opt.bulkOwnOptionId() != null && Objects.equals(answeredOptionId, opt.bulkOwnOptionId()));

            // Crisp OreUI sub-card container (zero indicator bars!)
            if (isChosen) {
                OreUiPaint.selectedToggle(canvas, cardX, curY, cardW, cardH, palette, cardHovered);
            } else {
                canvas.fill(cardX, curY, cardW, cardH, OreUiPaint.cardFooter(palette));
                canvas.strokeRect(
                    cardX,
                    curY,
                    cardW,
                    cardH,
                    cardHovered ? palette.focusRing() : OreUiPaint.cardDivider(palette),
                    1
                );
            }

            int innerX = cardX + routeCardPad;
            int innerW = Math.max(24, cardW - routeCardPad * 2);
            int rowY = curY + routeCardPad;

            // Row 1: Process system name + single crisp badge pill
            Component badgeText = routeOptionBadgeText(opt);
            int badgeW = canvas.font().width(badgeText) + 8;
            int badgeX = Math.max(innerX + 24, innerX + innerW - badgeW);
            OreUiPaint.tagPill(canvas, badgeX, rowY, 13, badgeText, routeOptionBadgeColor(opt, palette), palette);

            Component sysName = CoPilotPaint.systemDisplayName(opt.systemId());
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, sysName, Math.max(16, badgeX - innerX - 4)),
                innerX,
                ChromeText.centeredY(rowY, 13, canvas),
                isChosen ? palette.focusRing() : palette.textPrimary()
            );
            rowY += routeCardHeaderH;

            // Row 2: Visual strip (unowned facility icons | net material diff chips)
            if (hasVisualStrip(opt)) {
                renderRouteVisualStrip(canvas, palette, opt, innerX, rowY, innerW);
                rowY += routeCardStripH;
            }

            // Row 3: Tactile OreUI action buttons (Use Route | Own All (N) | Ban)
            RouteActionRects buttons = routeActionRects(cardX, curY, cardW, cardH, opt);
            boolean primaryAnswered = Objects.equals(answeredOptionId, opt.optionId());
            Component primaryLabel = primaryActionLabel(opt);
            drawMiniButton(
                canvas,
                buttons.primary,
                primaryLabel.getString(),
                palette,
                buttons.primary.contains(mouseX, mouseY),
                primaryAnswered || opt.recommended()
            );
            if (buttons.bulkOwn != null && opt.bulkOwnOptionId() != null) {
                boolean ownAnswered = Objects.equals(answeredOptionId, opt.bulkOwnOptionId());
                Component ownLabel = CirrusLangs.Workbench.Copilot.routeOwnAll.get(opt.unownedFacilityItems().size());
                drawMiniButton(
                    canvas,
                    buttons.bulkOwn,
                    ownLabel.getString(),
                    palette,
                    buttons.bulkOwn.contains(mouseX, mouseY),
                    ownAnswered
                );
            }
            if (buttons.ban != null && opt.banOptionId() != null) {
                boolean banAnswered = Objects.equals(answeredOptionId, opt.banOptionId());
                drawMiniButton(
                    canvas,
                    buttons.ban,
                    CirrusLangs.Workbench.Copilot.routeBan.get().getString(),
                    palette,
                    buttons.ban.contains(mouseX, mouseY),
                    banAnswered
                );
            }

            curY += cardH + routeCardGap;
        }
    }

    private void renderRouteVisualStrip(
        SceneCanvas canvas,
        CirrusPalette palette,
        RouteOptionSummary opt,
        int x,
        int y,
        int width
    ) {
        int cursor = x;
        int limit = x + width;
        List<StackKey> slotItems = !opt.unownedFacilityItems().isEmpty()
                ? opt.unownedFacilityItems()
                : opt.unpromotedLeafSources();
        boolean hasLeftIcons = !slotItems.isEmpty();

        if (hasLeftIcons) {
            int shown = Math.min(maxFacilityIcons, slotItems.size());
            for (int i = 0; i < shown; i++) {
                if (cursor + facilitySlotSize > limit - 24) {
                    break;
                }
                CoPilotPaint.renderSlotItem(
                    canvas,
                    CoPilotPaint.stackOf(slotItems.get(i), 1L),
                    cursor,
                    y + 1,
                    facilitySlotSize,
                    palette
                );
                cursor += facilitySlotSize + 2;
            }
            if (slotItems.size() > shown) {
                Component more = Component.literal("+" + (slotItems.size() - shown));
                int moreW = canvas.font().width(more) + 4;
                if (cursor + moreW <= limit) {
                    CoPilotPaint.text(
                        canvas,
                        more,
                        cursor + 1,
                        ChromeText.centeredY(y, routeCardStripH, canvas),
                        palette.textSecondary()
                    );
                    cursor += moreW + 2;
                }
            }
        }

        boolean hasRightDiffs = !opt.baseMaterialDelta().isEmpty() || opt.craftStepCount() > 0;
        if (hasLeftIcons && hasRightDiffs && cursor + 8 < limit) {
            cursor += 2;
            canvas.fill(cursor, y + 3, 1, routeCardStripH - 6, OreUiPaint.cardDivider(palette));
            cursor += 5;
        }

        if (!opt.baseMaterialDelta().isEmpty()) {
            int shownDiffs = 0;
            for (Map.Entry<StackKey, Long> e : opt.baseMaterialDelta().entrySet()) {
                if (shownDiffs >= 3) {
                    break;
                }
                long delta = e.getValue();
                Component txt = Component.literal((delta > 0 ? "+" : "") + delta);
                int chipW = 14 + canvas.font().width(txt) + 4;
                if (cursor + chipW > limit) {
                    break;
                }
                CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(e.getKey(), 1L), cursor, y + 4, 12, palette);
                CoPilotPaint.text(
                    canvas,
                    txt,
                    cursor + 14,
                    ChromeText.centeredY(y, routeCardStripH, canvas),
                    delta < 0 ? palette.costS() : palette.textSecondary()
                );
                cursor += chipW + 2;
                shownDiffs++;
            }
        } else if (opt.craftStepCount() > 0) {
            Component stepsLabel = CirrusLangs.Workbench.Copilot.routeSteps.get(opt.craftStepCount());
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, stepsLabel, Math.max(12, limit - cursor)),
                cursor,
                ChromeText.centeredY(y, routeCardStripH, canvas),
                palette.textSecondary()
            );
        }
    }

    private void renderFooter(SceneCanvas canvas, CirrusPalette palette, int width, int mouseX, int mouseY) {
        int footerY = preferredHeight() - 3 - footerHeight;
        OreUiPaint.footerBand(canvas, 0, footerY, width, footerHeight, palette, false);
        int segH = Math.max(15, footerHeight - 4);
        int segY = footerY + Math.max(2, (footerHeight - segH) / 2);
        int innerW = Math.max(24, width - pad * 2);
        int half = Math.max(12, (innerW - 4) / 2);
        int rightW = Math.max(12, innerW - half - 4);

        renderScopeSegment(
            canvas,
            palette,
            pad,
            segY,
            half,
            segH,
            CirrusLangs.Workbench.Copilot.scopeSession.get(),
            !persistToWorld,
            ChromeText.hit(mouseX, mouseY, pad, segY, half, segH)
        );
        renderScopeSegment(
            canvas,
            palette,
            pad + half + 4,
            segY,
            rightW,
            segH,
            CirrusLangs.Workbench.Copilot.scopeWorld.get(),
            persistToWorld,
            ChromeText.hit(mouseX, mouseY, pad + half + 4, segY, rightW, segH)
        );
    }

    private void renderScopeSegment(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        Component label,
        boolean selected,
        boolean hovered
    ) {
        if (selected) {
            OreUiPaint.selectedToggle(canvas, x, y, width, height, palette, hovered);
        } else {
            OreUiPaint.raisedButton(canvas, x, y, width, height, palette, false, hovered, false, false);
        }
        Component fitted = CoPilotPaint.fit(canvas, label, Math.max(8, width - 8));
        int textW = canvas.font().width(fitted);
        canvas.drawString(
            fitted,
            x + Math.max(4, (width - textW) / 2),
            selected ? ChromeText.centeredY(y, height, canvas) : ChromeText.centeredButtonY(y, height, canvas),
            selected ? palette.focusRing() : (hovered ? palette.textPrimary() : palette.textSecondary()),
            false
        );
    }

    //endregion

    //region legacy single-subject prompt rendering & controls (indicator-bar free)

    private int legacyBodyTop() {
        return headerHeight + pad;
    }

    private int legacyBodyHeight() {
        return switch (kind()) {
            case machineAvailability -> 8 + 14 + inlineControlHeight + 4;
            case materialFamilyAnchor -> {
                int searchSpace = showTagSearchBar() ? tagSearchHeight + 4 : 0;
                yield 8 + searchSpace + tagGridVisibleRows() * (tagSlotSize + tagSlotGap) + 4;
            }
            case baseOrSupplyBoundary, reusableCatalystCheck, fieldTripConfirm ->
                8 + 14 + inlineControlHeight + 4;
            case suspiciousJeiVerify, ruleConflictResolution ->
                8 + 18 + alternativeRecipes().size() * altRecipeRowHeight + 4;
            case routeComparison, sourceBoundaryChoice, facilityReadiness ->
                clusterSubjectIcons().size() >= 2 ? 44 : 24;
        };
    }

    private List<StackKey> clusterSubjectIcons() {
        Set<StackKey> items = new LinkedHashSet<>();
        for (ResolvedPromptOption opt : prompt.options()) {
            for (GuidanceRule rule : opt.raw().compiledRules()) {
                if (rule instanceof ResourceRule rr) {
                    items.add(rr.resource());
                } else if (rule instanceof MachineRule mr) {
                    mr.machine().contentKey().ifPresent(items::add);
                }
                if (items.size() >= 6) {
                    return List.copyOf(items);
                }
            }
        }
        return List.copyOf(items);
    }

    private int legacyOptionTop() {
        return legacyBodyTop() + legacyBodyHeight() + 5;
    }

    private int legacyOptionRowCount() {
        return kind() == DecisionPromptKind.materialFamilyAnchor ? 0 : prompt.options().size();
    }

    private int legacyOptionRowHeight(int index) {
        if (index >= 0 && index < measuredOptionHeights.length && measuredOptionHeights[index] > 0) {
            return measuredOptionHeights[index];
        }
        return optionHeight;
    }

    private int totalLegacyOptionsHeight() {
        int count = legacyOptionRowCount();
        int sum = 0;
        for (int i = 0; i < count; i++) {
            sum += legacyOptionRowHeight(i);
        }
        return sum;
    }

    private void renderLegacyBody(SceneCanvas canvas, CirrusPalette palette, int width, int mouseX, int mouseY) {
        int bodyY = legacyBodyTop();
        int bodyH = legacyBodyHeight();
        int bodyW = Math.max(24, width - pad * 2);
        canvas.fill(pad, bodyY, bodyW, bodyH, OreUiPaint.cardFooter(palette));
        canvas.strokeRect(pad, bodyY, bodyW, bodyH, OreUiPaint.cardDivider(palette), 1);

        int left = pad + 5;
        int innerW = Math.max(20, bodyW - 10);
        int contentTop = bodyY + 5;
        switch (kind()) {
            case machineAvailability -> {
                Component machine = CoPilotPaint.machineName(prompt.primaryMachine());
                CoPilotPaint.text(
                    canvas,
                    CoPilotPaint.fit(canvas, machine, innerW),
                    left,
                    contentTop,
                    palette.textPrimary()
                );
                renderOwnedMachineStepper(canvas, palette, left, contentTop + 14, innerW, mouseX, mouseY);
            }
            case materialFamilyAnchor -> {
                tagSearchRect = null;
                tagSearchClearRect = null;
                int gridTop = contentTop;
                if (showTagSearchBar()) {
                    renderTagSearchBar(canvas, palette, left, contentTop, innerW, mouseX, mouseY);
                    gridTop += tagSearchHeight + 4;
                }
                renderTagMembers(canvas, palette, left, gridTop, innerW, mouseX, mouseY);
            }
            case baseOrSupplyBoundary, reusableCatalystCheck, fieldTripConfirm -> {
                long gather = gatherTotal();
                Component summary = gather > 0L
                        ? CirrusLangs.Workbench.Copilot.needGatherLine
                                .get(WorkbenchFormatters.formatResourceAmount(prompt.primaryResource(), gather))
                        : title();
                CoPilotPaint.text(
                    canvas,
                    CoPilotPaint.fit(canvas, summary, innerW),
                    left,
                    contentTop,
                    palette.textPrimary()
                );
                renderStockOverrideBar(canvas, palette, left, contentTop + 14, innerW, mouseX, mouseY);
            }
            case suspiciousJeiVerify, ruleConflictResolution -> {
                renderRecipePreview(canvas, palette, left, contentTop, innerW);
                renderAlternativeRecipes(canvas, palette, left, contentTop + 18, innerW, mouseX, mouseY);
            }
            case routeComparison, sourceBoundaryChoice, facilityReadiness -> {
                CoPilotPaint.text(canvas, CoPilotPaint.fit(canvas, title(), innerW), left, contentTop, palette.textSecondary());
                List<StackKey> clusterIcons = clusterSubjectIcons();
                if (clusterIcons.size() >= 2) {
                    int iconY = contentTop + 14;
                    int iconX = left;
                    int maxIcons = Math.min(6, clusterIcons.size());
                    for (int ci = 0; ci < maxIcons; ci++) {
                        if (iconX + 18 > left + innerW) {
                            break;
                        }
                        CoPilotPaint.renderSlotItem(
                            canvas,
                            CoPilotPaint.stackOf(clusterIcons.get(ci), 1L),
                            iconX,
                            iconY,
                            18,
                            palette
                        );
                        iconX += 20;
                    }
                }
            }
        }
    }

    private void renderLegacyOptions(SceneCanvas canvas, CirrusPalette palette, int mouseX, int mouseY) {
        int hovered = optionIndexAt(mouseX, mouseY);
        for (int index = 0; index < legacyOptionRowCount(); index++) {
            Rect rect = optionRect(index);
            boolean isHover = index == hovered;
            boolean isAnswered = Objects.equals(answeredOptionId, prompt.options().get(index).raw().optionId());
            OreUiPaint.raisedButton(
                canvas,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                palette,
                false,
                isHover,
                isAnswered,
                false
            );
            Component label = optionLabel(index);
            int ink = isAnswered ? palette.textOnAccent() : palette.textPrimary();
            int innerW = Math.max(12, rect.width() - 12);
            int appliedReserve = isAnswered ? canvas.font().width(CirrusLangs.Workbench.Copilot.appliedOption.get()) + 10 : 0;
            int textMaxW = Math.max(12, innerW - appliedReserve);
            if (canvas.font().width(label) <= textMaxW) {
                CoPilotPaint.text(
                    canvas,
                    label,
                    rect.x() + 6,
                    ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
                    ink
                );
            } else {
                List<FormattedCharSequence> lines = wrapLines(canvas, label, textMaxW, 2);
                int totalTextH = lines.size() * 9 + Math.max(0, lines.size() - 1);
                int startY = rect.y() + Math.max(2, (rect.height() - 2 - totalTextH) / 2);
                for (int li = 0; li < lines.size(); li++) {
                    canvas.drawString(lines.get(li), rect.x() + 6, startY + li * 10, ink, false);
                }
            }
            if (isAnswered) {
                CoPilotPaint.textRight(
                    canvas,
                    CirrusLangs.Workbench.Copilot.appliedOption.get(),
                    rect.right() - 6,
                    ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
                    palette.textOnAccent()
                );
            }
        }
    }

    private void renderTagSearchBar(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        tagSearchRect = new Rect(x, y, width, tagSearchHeight);
        OreUiPaint.searchField(canvas, x, y, width, tagSearchHeight, palette, tagSearchFocused);
        boolean hasQuery = !tagSearchQuery.isEmpty();
        int textMaxW = Math.max(12, width - (hasQuery ? 20 : 8));
        Component display = hasQuery
                ? Component.literal(tagSearchQuery)
                : CirrusLangs.Workbench.Copilot.tagSearchPlaceholder.get();
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, display, textMaxW),
            x + 4,
            ChromeText.centeredY(y, tagSearchHeight, canvas),
            hasQuery ? palette.textPrimary() : palette.textMuted()
        );
        if (hasQuery) {
            Rect clear = new Rect(x + width - 14, y + 1, 13, tagSearchHeight - 2);
            tagSearchClearRect = clear;
            CoPilotPaint.text(
                canvas,
                Component.literal("×"),
                clear.x() + 3,
                ChromeText.centeredY(clear.y(), clear.height(), canvas),
                clear.contains(mouseX, mouseY) ? palette.focusRing() : palette.textMuted()
            );
        }
    }

    private void renderTagMembers(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int maxWidth,
        int mouseX,
        int mouseY
    ) {
        List<StackKey> candidates = filteredTagCandidates();
        int viewportH = tagGridVisibleRows() * (tagSlotSize + tagSlotGap);
        tagGridViewportRect = new Rect(x, y, maxWidth, viewportH);
        if (candidates.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                CirrusLangs.Workbench.Copilot.tagNoMatch.get(),
                x + 2,
                y + 4,
                palette.textMuted()
            );
            return;
        }
        int maxScroll = tagGridMaxScroll();
        tagScrollY = Math.max(0, Math.min(maxScroll, tagScrollY));
        int cols = tagGridColumns();
        canvas.withClip(x, y, maxWidth, viewportH, () -> {
            for (int index = 0; index < candidates.size(); index++) {
                int col = index % cols;
                int row = index / cols;
                int sx = x + col * (tagSlotSize + tagSlotGap);
                int sy = y + row * (tagSlotSize + tagSlotGap) - tagScrollY;
                if (sy + tagSlotSize < y || sy > y + viewportH) {
                    continue;
                }
                StackKey candidate = candidates.get(index);
                boolean hover = mouseX >= sx
                        && mouseX < sx + tagSlotSize
                        && mouseY >= sy
                        && mouseY < sy + tagSlotSize
                        && mouseY >= y
                        && mouseY < y + viewportH;
                boolean picked = Objects.equals(answeredOptionId, "pick:" + candidate.canonicalKey());
                CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(candidate, 1L), sx, sy, tagSlotSize, palette);
                if (picked) {
                    canvas.strokeRect(sx, sy, tagSlotSize, tagSlotSize, palette.costS(), 1);
                } else if (hover) {
                    canvas.strokeRect(sx, sy, tagSlotSize, tagSlotSize, palette.focusRing(), 1);
                }
            }
        });
        if (maxScroll > 0 && viewportH > 12) {
            int barW = 5;
            OreUiPaint.scrollbarVertical(
                canvas,
                x + maxWidth - barW,
                y,
                barW,
                viewportH,
                tagScrollY,
                maxScroll,
                viewportH,
                viewportH + maxScroll,
                palette,
                1.0f
            );
        }
    }

    private void renderOwnedMachineStepper(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        Rect[] controls = ownedStepperRects(x, y, width);
        drawMiniButton(canvas, controls[0], "-", palette, controls[0].contains(mouseX, mouseY), false);
        CoPilotPaint.text(
            canvas,
            Component.literal("x" + ownedMachineCount),
            controls[0].right() + 4,
            ChromeText.centeredY(y, inlineControlHeight, canvas),
            palette.textPrimary()
        );
        drawMiniButton(canvas, controls[1], "+", palette, controls[1].contains(mouseX, mouseY), false);
        Component applyLabel = CirrusLangs.Workbench.Copilot.declareOwnedAction.get(ownedMachineCount);
        drawMiniButton(canvas, controls[2], applyLabel.getString(), palette, controls[2].contains(mouseX, mouseY), false);
    }

    private Rect[] ownedStepperRects(int x, int y, int width) {
        int btnW = 16;
        int countW = 24;
        Rect minus = new Rect(x, y, btnW, inlineControlHeight);
        Rect plus = new Rect(x + btnW + countW, y, btnW, inlineControlHeight);
        int applyX = plus.right() + 4;
        int applyW = Math.max(36, x + width - applyX);
        return new Rect[]{minus, plus, new Rect(applyX, y, applyW, inlineControlHeight)};
    }

    private void renderStockOverrideBar(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        Rect[] controls = stockOverrideRects(x, y, width);
        boolean fluid = WorkbenchFormatters.isFluid(prompt.primaryResource());
        Component value = CirrusLangs.Workbench.Copilot.declareStockShort
                .get(WorkbenchFormatters.formatResourceAmount(prompt.primaryResource(), declaredStockAmount()));
        CoPilotPaint.text(
            canvas,
            CoPilotPaint.fit(canvas, value, Math.max(24, controls[0].x() - x - 4)),
            x,
            ChromeText.centeredY(y, inlineControlHeight, canvas),
            palette.textPrimary()
        );
        drawMiniButton(canvas, controls[0], fluid ? "+1B" : "+16", palette, controls[0].contains(mouseX, mouseY), false);
        drawMiniButton(canvas, controls[1], fluid ? "+10B" : "+64", palette, controls[1].contains(mouseX, mouseY), false);
        drawMiniButton(
            canvas,
            controls[2],
            CirrusLangs.Workbench.Copilot.declareStockApply.get().getString(),
            palette,
            controls[2].contains(mouseX, mouseY),
            false
        );
    }

    private Rect[] stockOverrideRects(int x, int y, int width) {
        int applyW = 36;
        int stepW = 24;
        int applyX = x + width - applyW;
        int plus64X = applyX - stepW - 3;
        int plus16X = plus64X - stepW - 3;
        return new Rect[]{
                new Rect(plus16X, y, stepW, inlineControlHeight),
                new Rect(plus64X, y, stepW, inlineControlHeight),
                new Rect(applyX, y, applyW, inlineControlHeight)
        };
    }

    private void renderRecipePreview(SceneCanvas canvas, CirrusPalette palette, int x, int y, int maxWidth) {
        RecipePreview preview = recipePreview();
        if (preview.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(
                    canvas,
                    CoPilotPaint.systemDisplayName(prompt.systemId()),
                    maxWidth
                ),
                x,
                y + 3,
                palette.textSecondary()
            );
            return;
        }
        int cursor = x;
        int limit = x + maxWidth;
        for (StackKey input : preview.inputs()) {
            if (cursor + CoPilotPaint.iconSmall > limit - 28) {
                break;
            }
            CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(input, 1L), cursor, y, CoPilotPaint.iconSmall, palette);
            cursor += CoPilotPaint.iconSmall + 1;
        }
        cursor += 2;
        if (cursor + 10 <= limit) {
            canvas.fill(cursor, y + 7, 6, 1, palette.textMuted());
            canvas.fill(cursor + 4, y + 5, 1, 5, palette.textMuted());
            cursor += 10;
        }
        for (StackKey output : preview.outputs()) {
            if (cursor + CoPilotPaint.iconSmall > limit) {
                break;
            }
            CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(output, 1L), cursor, y, CoPilotPaint.iconSmall, palette);
            cursor += CoPilotPaint.iconSmall + 1;
        }
    }

    private void renderAlternativeRecipes(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        List<CompiledRecipe> alts = alternativeRecipes();
        for (int index = 0; index < alts.size(); index++) {
            CompiledRecipe alt = alts.get(index);
            int ry = y + index * altRecipeRowHeight;
            Rect row = new Rect(x, ry, width, altRecipeRowHeight - 2);
            boolean hover = row.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(canvas, row.x(), row.y(), row.width(), row.height(), palette, false, hover, false, false);
            String label = CirrusLangs.Workbench.Copilot.switchAltRecipe.get().getString()
                    + ": " + CoPilotPaint.systemDisplayName(alt.key().systemId()).getString();
            CoPilotPaint.text(
                canvas,
                CoPilotPaint.fit(canvas, Component.literal(label), Math.max(16, row.width() - 8)),
                row.x() + 4,
                ChromeText.centeredButtonY(row.y(), row.height(), canvas),
                hover ? palette.focusRing() : palette.textSecondary()
            );
        }
    }

    //endregion

    //region click handling & geometry helpers

    private record RouteActionRects(Rect primary, @Nullable Rect bulkOwn, @Nullable Rect ban) {}

    private RouteActionRects routeActionRects(int cardX, int cardY, int cardW, int cardH, RouteOptionSummary opt) {
        int x = cardX + routeCardPad;
        int w = Math.max(32, cardW - routeCardPad * 2);
        int y = cardY + cardH - routeCardPad - routeCardActionH;
        boolean hasOwn = opt.bulkOwnOptionId() != null && !opt.unownedFacilityItems().isEmpty();
        boolean hasBan = opt.banOptionId() != null && w >= 150;
        int banW = hasBan ? 34 : 0;
        int ownW = hasOwn ? Math.min(72, Math.max(46, w / 3)) : 0;
        int gaps = (hasOwn ? 3 : 0) + (hasBan ? 3 : 0);
        int primaryW = Math.max(40, w - ownW - banW - gaps);

        Rect primary = new Rect(x, y, primaryW, routeCardActionH);
        int cursor = primary.right() + 3;
        Rect bulkOwn = null;
        if (hasOwn) {
            bulkOwn = new Rect(cursor, y, ownW, routeCardActionH);
            cursor = bulkOwn.right() + 3;
        }
        Rect ban = hasBan ? new Rect(cursor, y, Math.max(24, x + w - cursor), routeCardActionH) : null;
        return new RouteActionRects(primary, bulkOwn, ban);
    }

    private boolean handleRouteForkClick(int lx, int ly) {
        RouteForkDescriptor fork = routeFork();
        int count = Math.min(3, fork.options().size());
        int cardW = Math.max(40, cardWidth() - pad * 2);
        int curY = headerHeight + pad;
        for (int i = 0; i < count; i++) {
            RouteOptionSummary opt = fork.options().get(i);
            int cardH = routeOptionCardHeight(opt);
            Rect cardRect = new Rect(pad, curY, cardW, cardH);
            if (cardRect.contains(lx, ly)) {
                RouteActionRects buttons = routeActionRects(pad, curY, cardW, cardH, opt);
                if (buttons.bulkOwn != null && buttons.bulkOwn.contains(lx, ly) && opt.bulkOwnOptionId() != null) {
                    chooseActionId(opt.bulkOwnOptionId());
                    return true;
                }
                if (buttons.ban != null && buttons.ban.contains(lx, ly) && opt.banOptionId() != null) {
                    chooseActionId(opt.banOptionId());
                    return true;
                }
                choose(i);
                return true;
            }
            curY += cardH + routeCardGap;
        }
        return false;
    }

    private boolean handleFooterClick(int lx, int ly) {
        int footerY = preferredHeight() - 3 - footerHeight;
        int segH = Math.max(15, footerHeight - 4);
        int segY = footerY + Math.max(2, (footerHeight - segH) / 2);
        int innerW = Math.max(24, cardWidth() - pad * 2);
        int half = Math.max(12, (innerW - 4) / 2);
        int rightW = Math.max(12, innerW - half - 4);
        if (ChromeText.hit(lx, ly, pad, segY, half, segH)) {
            setPersistToWorld(false);
            return true;
        }
        if (ChromeText.hit(lx, ly, pad + half + 4, segY, rightW, segH)) {
            setPersistToWorld(true);
            return true;
        }
        return false;
    }

    private boolean handleLegacyBodyClick(int lx, int ly) {
        int left = pad + 5;
        int innerW = Math.max(20, cardWidth() - pad * 2 - 10);
        int contentTop = legacyBodyTop() + 5;
        return switch (kind()) {
            case materialFamilyAnchor -> {
                if (tagSearchClearRect != null && tagSearchClearRect.contains(lx, ly)) {
                    tagSearchQuery = "";
                    tagScrollY = 0;
                    tagSearchFocused = true;
                    if (scene() != null) scene().requestFocus(this);
                    yield true;
                }
                if (tagSearchRect != null && tagSearchRect.contains(lx, ly)) {
                    tagSearchFocused = true;
                    if (scene() != null) scene().requestFocus(this);
                    yield true;
                }
                tagSearchFocused = false;
                StackKey member = tagCandidateAt(lx, ly);
                if (member != null) {
                    pickTagCandidate(member);
                    yield true;
                }
                yield false;
            }
            case machineAvailability -> {
                Rect[] controls = ownedStepperRects(left, contentTop + 14, innerW);
                if (controls[0].contains(lx, ly)) {
                    ownedMachineCount = Math.max(1, ownedMachineCount - 1);
                    yield true;
                }
                if (controls[1].contains(lx, ly)) {
                    ownedMachineCount = Math.min(64, ownedMachineCount + 1);
                    yield true;
                }
                if (controls[2].contains(lx, ly) && prompt.primaryMachine() != null) {
                    answeredOptionId = "declare_owned:" + ownedMachineCount;
                    host.refine(new DeclareOwnedMachineFeedback(prompt.primaryMachine(), ownedMachineCount, persistToWorld), null);
                    yield true;
                }
                yield false;
            }
            case baseOrSupplyBoundary, reusableCatalystCheck, fieldTripConfirm -> {
                Rect[] controls = stockOverrideRects(left, contentTop + 14, innerW);
                boolean fluid = WorkbenchFormatters.isFluid(prompt.primaryResource());
                if (controls[0].contains(lx, ly)) {
                    declaredStockAmount = declaredStockAmount() + (fluid ? 1_000L : 16L);
                    yield true;
                }
                if (controls[1].contains(lx, ly)) {
                    declaredStockAmount = declaredStockAmount() + (fluid ? 10_000L : 64L);
                    yield true;
                }
                if (controls[2].contains(lx, ly) && prompt.primaryResource() != null) {
                    answeredOptionId = "override_stock:" + declaredStockAmount();
                    host.refine(new OverrideStockFeedback(prompt.primaryResource(), declaredStockAmount()), null);
                    yield true;
                }
                yield false;
            }
            case suspiciousJeiVerify, ruleConflictResolution -> {
                List<CompiledRecipe> alts = alternativeRecipes();
                int altStart = contentTop + 18;
                for (int index = 0; index < alts.size(); index++) {
                    Rect row = new Rect(left, altStart + index * altRecipeRowHeight, innerW, altRecipeRowHeight - 2);
                    if (row.contains(lx, ly)) {
                        CompiledRecipe alt = alts.get(index);
                        if (!alt.outputs().isEmpty()) {
                            StackKey output = alt.outputs().get(0).resource();
                            answeredOptionId = "pin_alt:" + alt.key().shortString();
                            host.refine(new PinResourceRecipeFeedback(output, alt.key(), persistToWorld), null);
                            yield true;
                        }
                    }
                }
                yield false;
            }
            case routeComparison, sourceBoundaryChoice, facilityReadiness -> false;
        };
    }

    private void drawMiniButton(
        SceneCanvas canvas,
        Rect rect,
        String label,
        CirrusPalette palette,
        boolean hover,
        boolean primary
    ) {
        OreUiPaint.raisedButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            false,
            hover,
            primary,
            false
        );
        Component fitted = CoPilotPaint.fit(canvas, Component.literal(label), Math.max(6, rect.width() - 6));
        int tw = canvas.font().width(fitted);
        canvas.drawString(
            fitted,
            rect.x() + Math.max(3, (rect.width() - tw) / 2),
            ChromeText.centeredButtonY(rect.y(), rect.height(), canvas),
            primary ? palette.textOnAccent() : (hover ? palette.focusRing() : palette.textPrimary()),
            false
        );
    }

    private void syncDynamicMetrics(SceneCanvas canvas, int width) {
        if (isRouteForkCard()) {
            int wanted = preferredHeight();
            if (wanted != lastSyncedHeight) {
                lastSyncedHeight = wanted;
                syncCardHeight();
            }
            return;
        }
        int count = legacyOptionRowCount();
        if (width == lastMeasuredWidth && measuredOptionHeights.length == count) {
            return;
        }
        int[] optHeights = new int[count];
        Arrays.fill(optHeights, optionHeight);
        int optInnerW = Math.max(24, width - pad * 2 - 12);
        for (int i = 0; i < count; i++) {
            if (canvas.font().width(optionLabel(i)) > optInnerW) {
                optHeights[i] = wrappedOptionHeight;
            }
        }
        measuredOptionHeights = optHeights;
        lastMeasuredWidth = width;
        int wanted = preferredHeight();
        if (wanted != lastSyncedHeight) {
            lastSyncedHeight = wanted;
            syncCardHeight();
        }
    }

    private void syncCardHeight() {
        useStyle(heightOf(preferredHeight()));
    }

    private int cardWidth() {
        int current = width();
        return current > 0 ? current : preferredWidth();
    }

    private DecisionPromptKind kind() {
        return prompt.raw().kind();
    }

    private boolean isRouteForkCard() {
        return prompt.raw().routeFork().isPresent() && !prompt.raw().routeFork().get().options().isEmpty();
    }

    private RouteForkDescriptor routeFork() {
        return prompt.raw().routeFork().orElseThrow();
    }

    private static boolean hasVisualStrip(RouteOptionSummary opt) {
        return !opt.unownedFacilityItems().isEmpty()
                || !opt.unpromotedLeafSources().isEmpty()
                || !opt.baseMaterialDelta().isEmpty()
                || opt.craftStepCount() > 0;
    }

    private static int routeOptionCardHeight(RouteOptionSummary opt) {
        return routeCardPad * 2 + routeCardHeaderH + (hasVisualStrip(opt) ? routeCardStripH : 0) + routeCardActionH + 2;
    }

    private Component routeOptionBadgeText(RouteOptionSummary opt) {
        if (opt.usesHiddenTimeOrExotic()) {
            return CirrusLangs.Workbench.Copilot.routeHiddenShortcut.get();
        }
        if (opt.recommended()) {
            return CirrusLangs.Workbench.Copilot.routeRecommended.get();
        }
        if (opt.unownedFacilityItems().isEmpty()) {
            return CirrusLangs.Workbench.Copilot.routeOwnedOnly.get();
        }
        int pct = (int) Math.round(opt.relativeGapToBest() * 100.0);
        if (pct > 0) {
            return Component.literal("+" + pct + "%");
        }
        return CirrusLangs.Workbench.Copilot.routeNewFacilities.get(opt.unownedFacilityItems().size());
    }

    private int routeOptionBadgeColor(RouteOptionSummary opt, CirrusPalette palette) {
        if (opt.usesHiddenTimeOrExotic()) {
            return palette.costH();
        }
        if (opt.recommended()) {
            return palette.costS();
        }
        if (opt.unownedFacilityItems().isEmpty()) {
            return palette.focusRing();
        }
        return palette.textSecondary();
    }

    private OreUiRichTooltip.Tone routeOptionBadgeTone(RouteOptionSummary opt) {
        if (opt.usesHiddenTimeOrExotic()) {
            return OreUiRichTooltip.Tone.warning;
        }
        if (opt.recommended()) {
            return OreUiRichTooltip.Tone.positive;
        }
        return OreUiRichTooltip.Tone.accent;
    }

    private Component primaryActionLabel(RouteOptionSummary opt) {
        if (kind() == DecisionPromptKind.facilityReadiness && opt.unownedFacilityItems().isEmpty()) {
            return Component.translatable("cirrus.planning.prompt.option.already_own_facilities");
        }
        if (opt.usesHiddenTimeOrExotic()) {
            return Component.translatable("cirrus.planning.prompt.option.exotic_shortcut");
        }
        return CirrusLangs.Workbench.Copilot.routeApply.get();
    }

    private Component headerSubjectTitle() {
        if (isRouteForkCard()) {
            RouteForkDescriptor fork = routeFork();
            Component divName = CoPilotPaint.resourceName(fork.divergenceResource());
            if (fork.divergesUpstreamFromTarget()) {
                return divName.copy()
                        .append(Component.literal(" · "))
                        .append(CirrusLangs.Workbench.Copilot.routeForTarget.get(CoPilotPaint.resourceName(fork.primaryTarget())));
            }
            return divName;
        }
        return subjectDisplayName();
    }

    private Component subjectDisplayName() {
        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            return Component.literal("#" + (prompt.tag() == null ? "-" : PlanningTagKeys.format(prompt.tag())));
        }
        if (prompt.primaryResource() != null) {
            return CoPilotPaint.resourceName(prompt.primaryResource());
        }
        if (prompt.primaryMachine() != null) {
            return CoPilotPaint.machineName(prompt.primaryMachine());
        }
        RecipePreview preview = recipePreview();
        if (!preview.outputs().isEmpty()) {
            return CoPilotPaint.resourceName(preview.outputs().get(0));
        }
        CompiledRecipeKey key = prompt.recipeKey();
        if (key != null) {
            return CoPilotPaint.systemDisplayName(key.systemId());
        }
        return title();
    }

    private Component kindLabel() {
        return switch (kind()) {
            case machineAvailability -> CirrusLangs.Workbench.Copilot.promptKindMachine.get();
            case materialFamilyAnchor -> CirrusLangs.Workbench.Copilot.promptKindTag.get();
            case baseOrSupplyBoundary -> CirrusLangs.Workbench.Copilot.promptKindLeaf.get();
            case reusableCatalystCheck -> CirrusLangs.Workbench.Copilot.promptKindCatalyst.get();
            case fieldTripConfirm -> CirrusLangs.Workbench.Copilot.promptKindTrip.get();
            case suspiciousJeiVerify, ruleConflictResolution -> CirrusLangs.Workbench.Copilot.promptKindRecipe.get();
            case routeComparison -> CirrusLangs.Workbench.Copilot.promptKindRoute.get();
            case sourceBoundaryChoice -> CirrusLangs.Workbench.Copilot.promptKindSource.get();
            case facilityReadiness -> CirrusLangs.Workbench.Copilot.promptKindReadiness.get();
        };
    }

    private int kindAccent(CirrusPalette palette) {
        return switch (kind()) {
            case machineAvailability, facilityReadiness -> palette.provisionMachineStep().accent();
            case materialFamilyAnchor, routeComparison -> palette.craftStep().accent();
            case baseOrSupplyBoundary, reusableCatalystCheck, fieldTripConfirm, sourceBoundaryChoice ->
                palette.acquireStep().accent();
            case suspiciousJeiVerify, ruleConflictResolution -> palette.cycleLoopStep().accent();
        };
    }

    private Component title() {
        return Component.translatable(prompt.raw().titleKey());
    }

    private Component subtitle() {
        return Component.translatable(prompt.raw().explanationKey());
    }

    private @Nullable StackKey subjectResource() {
        if (isRouteForkCard()) {
            return routeFork().divergenceResource();
        }
        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            if (pickedTagMember != null) {
                return pickedTagMember;
            }
            List<StackKey> candidates = tagCandidates();
            if (!candidates.isEmpty()) {
                return candidates.get(0);
            }
        }
        if (prompt.primaryResource() != null) {
            return prompt.primaryResource();
        }
        if (prompt.primaryMachine() != null) {
            return prompt.primaryMachine().contentKey().orElse(null);
        }
        if (prompt.recipeKey() != null) {
            RecipePreview preview = recipePreview();
            if (!preview.outputs().isEmpty()) {
                return preview.outputs().get(0);
            }
        }
        return null;
    }

    private Component optionLabel(int index) {
        ResolvedPromptOption option = prompt.options().get(index);
        Component base = Component.translatable(option.raw().labelKey());
        if (option.variantResource() != null) {
            base = base.copy().append(Component.literal(": "))
                    .append(CoPilotPaint.resourceName(option.variantResource()));
        }
        return base;
    }

    private boolean showTagSearchBar() {
        return kind() == DecisionPromptKind.materialFamilyAnchor && tagCandidates().size() > tagGridColumns();
    }

    private List<StackKey> filteredTagCandidates() {
        List<StackKey> all = tagCandidates();
        if (tagSearchQuery.isBlank()) {
            return all;
        }
        String needle = tagSearchQuery.trim().toLowerCase(Locale.ROOT);
        List<StackKey> out = new ArrayList<>();
        for (StackKey candidate : all) {
            String id = candidate.displayId().toLowerCase(Locale.ROOT);
            String name = CoPilotPaint.resourceName(candidate).getString().toLowerCase(Locale.ROOT);
            if (id.contains(needle) || name.contains(needle)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private int tagGridColumns() {
        int innerW = Math.max(tagSlotSize, cardWidth() - pad * 2 - 14);
        return Math.max(1, (innerW + tagSlotGap) / (tagSlotSize + tagSlotGap));
    }

    private int tagGridVisibleRows() {
        int total = tagCandidates().size();
        if (total <= 0) {
            return 1;
        }
        int cols = tagGridColumns();
        int neededRows = (total + cols - 1) / cols;
        return Math.max(1, Math.min(maxVisibleTagRows, neededRows));
    }

    private int tagGridMaxScroll() {
        List<StackKey> filtered = filteredTagCandidates();
        int cols = tagGridColumns();
        int totalRows = Math.max(1, (filtered.size() + cols - 1) / cols);
        int visibleRows = tagGridVisibleRows();
        if (totalRows <= visibleRows) {
            return 0;
        }
        return (totalRows - visibleRows) * (tagSlotSize + tagSlotGap);
    }

    private @Nullable StackKey tagCandidateAt(int localX, int localY) {
        if (kind() != DecisionPromptKind.materialFamilyAnchor) {
            return null;
        }
        int x = pad + 5;
        int y = legacyBodyTop() + 5 + (showTagSearchBar() ? tagSearchHeight + 4 : 0);
        int viewportH = tagGridVisibleRows() * (tagSlotSize + tagSlotGap);
        if (localY < y || localY >= y + viewportH) {
            return null;
        }
        List<StackKey> candidates = filteredTagCandidates();
        int cols = tagGridColumns();
        for (int index = 0; index < candidates.size(); index++) {
            int col = index % cols;
            int row = index / cols;
            int sx = x + col * (tagSlotSize + tagSlotGap);
            int sy = y + row * (tagSlotSize + tagSlotGap) - tagScrollY;
            if (localX >= sx && localX < sx + tagSlotSize && localY >= sy && localY < sy + tagSlotSize) {
                return candidates.get(index);
            }
        }
        return null;
    }

    private static void collectTagSlotCandidates(
        CompiledRecipe recipe,
        TagKey<?> tag,
        Set<StackKey> out
    ) {
        for (InputSlot slot : recipe.inputs()) {
            if (slot.tagKey().isPresent() && tag.equals(slot.tagKey().get())) {
                out.addAll(slot.candidates());
            }
        }
    }

    private static List<FormattedCharSequence> wrapLines(
        SceneCanvas canvas,
        Component text,
        int maxWidth,
        int maxLines
    ) {
        if (text == null || text.getString().isEmpty()) {
            return List.of();
        }
        List<FormattedCharSequence> split = canvas.font().split(text, Math.max(36, maxWidth));
        return split.size() <= maxLines ? split : split.subList(0, maxLines);
    }

    //endregion
}
