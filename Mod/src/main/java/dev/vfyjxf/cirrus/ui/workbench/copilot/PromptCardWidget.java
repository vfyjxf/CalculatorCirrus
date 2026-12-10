package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ConflictDiagnosis;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor.RouteOptionSummary;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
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
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.taffy.style.TaffyDimension;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * Redesigned graphics-first OreUI decision card for all {@link DecisionPromptKind} archetypes:
 * compact header with inline scope toggle, visual icon strips, mini recipe flows, cutoff diagram,
 * clickable machine cluster grid, inline stock/stepper controls, expandable alternatives drawer,
 * and similar-recipe category blocker trigger — with rich hover tooltips and zero ellipsis clutter.
 */
public class PromptCardWidget extends WidgetGroup<Widget> implements OreUiTooltipProvider {

    public static final int hoverPreviewMs = 120;
    public static final int fullWidth = 296;
    public static final int compactWidth = 224;
    public static final int headerHeight = 28;
    public static final int headerIcon = 18;
    public static final int optionHeight = 20;
    public static final int pad = 6;
    public static final int footerHeight = 0;

    private static final int btnHeight = 19;
    private static final int btnGap = 4;
    private static final int sectionGap = 5;
    private static final int stripSlotSize = 18;
    private static final int stripHeight = 24;
    private static final int clusterSlotSize = 22;
    private static final int clusterSlotGap = 3;
    private static final int tagSlotSize = 22;
    private static final int tagSlotGap = 3;
    private static final int tagSearchHeight = 17;
    private static final int maxVisibleTagRows = 4;
    private static final int cutDiagramHeight = 34;
    private static final int recipeTrayHeight = 28;
    private static final int conflictRowHeight = 20;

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

    private record ActionHit(
        Rect rect,
        Runnable onClick,
        @Nullable OreUiRichTooltip tooltip,
        int previewOptionIndex
    ) {}

    private record StripScrollArea(String key, Rect rect, int maxScroll) {}

    private record ClusterTileHit(Rect rect, StackKey machineItem) {}

    private final CoPilotHost host;
    private final ResolvedPrompt prompt;
    private final boolean compact;
    private final DecisionAlternativesDrawer alternativesDrawer = new DecisionAlternativesDrawer();

    private @Nullable PreviewListener previewListener;
    private @Nullable Consumer<TagKey<?>> candidateRequestListener;
    private @Nullable Runnable heightChangeListener;
    private @Nullable CompiledRecipeGraph graph;
    private boolean persistToWorld;
    private boolean allCandidatesExpanded;
    private String tagSearchQuery = "";
    private boolean tagSearchFocused;
    private int tagScrollY;
    private @Nullable StackKey pickedTagMember;
    private int ownedMachineCount = 1;
    private long declaredStockAmount = -1L;
    private String stockInputText = "";
    private boolean stockInputFocused;
    private final Set<StackKey> checkedClusterMachines = new LinkedHashSet<>();
    private boolean clusterSelectionInitialized;
    private final Map<String, Integer> stripScrollOffsets = new LinkedHashMap<>();

    private @Nullable PreviewSubject firedPreview;
    private @Nullable String answeredOptionId;
    private int hoveredOption = -1;
    private long hoverStartedAtMs;
    private int renderedMouseX = -1;
    private int renderedMouseY = -1;
    private int pressedX = -1;
    private int pressedY = -1;
    private int lastSyncedHeight = -1;
    private int lastMeasuredRenderHeight = -1;

    // Interactive regions rebuilt during render
    private @Nullable Rect scopePillRect;
    private @Nullable Rect tagSearchRect;
    private @Nullable Rect tagSearchClearRect;
    private @Nullable Rect tagGridViewportRect;
    private @Nullable Rect stockInputRect;
    private @Nullable Rect cutDiagramRect;
    private final List<ActionHit> actionHits = new ArrayList<>();
    private final List<DecisionIcons.SlotHit> slotHits = new ArrayList<>();
    private final List<StripScrollArea> stripScrollAreas = new ArrayList<>();
    private final List<ClusterTileHit> clusterTileHits = new ArrayList<>();
    private final List<Rect> renderedOptionRects = new ArrayList<>();

    public PromptCardWidget(CoPilotHost host, ResolvedPrompt prompt, boolean compact, boolean defaultPersistToWorld) {
        this.host = Objects.requireNonNull(host, "host");
        this.prompt = Objects.requireNonNull(prompt, "prompt");
        this.compact = compact;
        this.persistToWorld = defaultPersistToWorld;
        initClusterSelection();

        useStyle(
            widthOf(TaffyDimension.percent(1f)),
            minWidth(0),
            heightOf(preferredHeight()),
            flexShrink(0),
            positionRelative()
        );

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
            if (handleLeftClick(lx, ly)) {
                CirrusUiSound.playClickSound();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onMouseScrolled((mouseX, mouseY, scrollX, scrollYDelta, ctx) -> {
            FloatPos local = sceneToLocal(mouseX, mouseY);
            double lx = local.x();
            double ly = local.y();
            if (alternativesDrawer.handleScroll(lx, ly, scrollYDelta, prompt, resolvedGraph(), host)) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (kind() == DecisionPromptKind.materialFamilyAnchor
                    && tagGridViewportRect != null
                    && tagGridViewportRect.contains(lx, ly)) {
                int maxScroll = tagGridMaxScroll();
                if (maxScroll > 0) {
                    int delta = scrollYDelta > 0 ? -(tagSlotSize + tagSlotGap) : (tagSlotSize + tagSlotGap);
                    int next = Math.max(0, Math.min(maxScroll, tagScrollY + delta));
                    if (next != tagScrollY) {
                        tagScrollY = next;
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
            }
            for (StripScrollArea area : stripScrollAreas) {
                if (area.maxScroll > 0 && area.rect.contains(lx, ly)) {
                    int cur = stripScrollOffsets.getOrDefault(area.key, 0);
                    int step = stripSlotSize + 4;
                    int next = Math.max(0, Math.min(area.maxScroll, cur + (scrollYDelta > 0 ? -step : step)));
                    if (next != cur) {
                        stripScrollOffsets.put(area.key, next);
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
            }
            return EventDispatch.pass;
        });

        onKeyPressed((input, context) -> {
            if (stockInputFocused) {
                if (input.isKey(GLFW.GLFW_KEY_ESCAPE)) {
                    stockInputFocused = false;
                    return EventDispatch.consumed;
                }
                if (input.isKey(GLFW.GLFW_KEY_ENTER) || input.isKey(GLFW.GLFW_KEY_KP_ENTER)) {
                    stockInputFocused = false;
                    applyDeclaredStock();
                    return EventDispatch.consumed;
                }
                if (input.isKey(GLFW.GLFW_KEY_BACKSPACE)) {
                    if (!stockInputText.isEmpty()) {
                        stockInputText = stockInputText.substring(0, stockInputText.length() - 1);
                        syncStockFromText();
                    }
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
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
            if (stockInputFocused) {
                if (codePoint >= '0' && codePoint <= '9' && stockInputText.length() < 9) {
                    stockInputText = stockInputText + (char) codePoint;
                    syncStockFromText();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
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

    //region public API & test/host hooks

    public CoPilotHost host() {
        return host;
    }

    public ResolvedPrompt prompt() {
        return prompt;
    }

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

    public PromptCardWidget heightChangeListener(@Nullable Runnable listener) {
        this.heightChangeListener = listener;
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

    public boolean alternativesDrawerOpen() {
        return alternativesDrawer.isOpen();
    }

    public void toggleAlternativesDrawer() {
        alternativesDrawer.toggle();
        lastMeasuredRenderHeight = -1;
        syncCardHeight();
    }

    public Set<StackKey> selectedClusterMachines() {
        initClusterSelection();
        return Set.copyOf(checkedClusterMachines);
    }

    public void toggleClusterMachine(StackKey machineItem) {
        initClusterSelection();
        if (!checkedClusterMachines.remove(machineItem)) {
            checkedClusterMachines.add(machineItem);
        }
    }

    public void openSimilarRecipeBlocker() {
        Namespace sys = resolvedSystemId();
        if (sys != null) {
            host.openSimilarRecipeBlocker(sys, prompt.recipeKey(), persistToWorld);
        }
    }

    public String stockInputText() {
        ensureStockInitialized();
        return stockInputText;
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
        ensureStockInitialized();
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
        if (lastMeasuredRenderHeight > 0) {
            return lastMeasuredRenderHeight;
        }
        int drawerH = alternativesDrawer.isOpen()
                ? sectionGap + alternativesDrawer.preferredHeight(prompt, resolvedGraph(), host)
                : 0;
        return headerHeight + pad + estimateBodyHeight() + drawerH + pad + 2;
    }

    public Rect optionRect(int index) {
        if (index >= 0 && index < renderedOptionRects.size()) {
            return renderedOptionRects.get(index);
        }
        int w = Math.max(24, cardWidth() - pad * 2);
        return new Rect(pad, headerHeight + pad + Math.max(0, index) * (btnHeight + 3), w, btnHeight);
    }

    public int optionIndexAt(int localX, int localY) {
        for (int i = 0; i < renderedOptionRects.size(); i++) {
            if (renderedOptionRects.get(i).contains(localX, localY)) {
                return i;
            }
        }
        for (ActionHit hit : actionHits) {
            if (hit.previewOptionIndex >= 0 && hit.rect.contains(localX, localY)) {
                return hit.previewOptionIndex;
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
        return alternativesDrawer.alternatives(prompt, resolvedGraph(), host);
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
            if (!slot.candidates().isEmpty()) {
                inputs.add(slot.candidates().get(0));
            }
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

    //region tooltips

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        int lx = (int) localX;
        int ly = (int) localY;

        if (scopePillRect != null && scopePillRect.contains(lx, ly)) {
            return OreUiRichTooltip.builder(
                persistToWorld
                        ? CirrusLangs.Workbench.Copilot.tooltipScopeWorldTitle.get()
                        : CirrusLangs.Workbench.Copilot.tooltipScopeSessionTitle.get()
            )
                    .badge(
                        persistToWorld
                                ? CirrusLangs.Workbench.Copilot.tooltipScopeWorldBadge.get()
                                : CirrusLangs.Workbench.Copilot.tooltipScopeSessionBadge.get(),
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

        OreUiRichTooltip drawerTip = alternativesDrawer.tooltipAt(lx, ly);
        if (drawerTip != null) {
            return drawerTip;
        }

        for (DecisionIcons.SlotHit hit : slotHits) {
            if (hit.rect().contains(lx, ly)) {
                return DecisionIcons.tooltipForSlotHit(hit);
            }
        }

        for (ClusterTileHit tile : clusterTileHits) {
            if (tile.rect.contains(lx, ly)) {
                boolean checked = checkedClusterMachines.contains(tile.machineItem);
                return OreUiRichTooltip.builder(CoPilotPaint.resourceName(tile.machineItem))
                        .icon(tile.machineItem)
                        .subtitle(tile.machineItem.displayId())
                        .badge(
                            checked
                                    ? CirrusLangs.Workbench.Copilot.badgeOwned.get()
                                    : CirrusLangs.Workbench.Copilot.machineLabel.get(),
                            checked ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.muted
                        )
                        .text(CirrusLangs.Workbench.Copilot.tooltipToggleClusterTile.get(), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
        }

        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            StackKey hoveredCandidate = tagCandidateAt(lx, ly);
            if (hoveredCandidate != null) {
                String tag = prompt.tag() == null ? "-" : PlanningTagKeys.format(prompt.tag());
                OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(CoPilotPaint.resourceName(hoveredCandidate))
                        .icon(hoveredCandidate)
                        .badge("#" + tag, OreUiRichTooltip.Tone.accent)
                        .subtitle(hoveredCandidate.displayId());
                List<OreUiRichTooltip.Pill> statusPills = new ArrayList<>(2);
                if (DecisionIcons.isInBag(hoveredCandidate, host.snapshot())) {
                    statusPills.add(OreUiRichTooltip.Pill.of(CirrusLangs.Workbench.Copilot.legendBag.get(), OreUiRichTooltip.Tone.positive));
                }
                if (DecisionIcons.isBaseSupply(hoveredCandidate, host.snapshot())) {
                    statusPills.add(OreUiRichTooltip.Pill.of(CirrusLangs.Workbench.Copilot.legendSupply.get(), OreUiRichTooltip.Tone.accent));
                }
                if (!statusPills.isEmpty()) {
                    builder.pills(statusPills);
                }
                builder.text(CirrusLangs.Workbench.Copilot.tagCandidateTooltip.get(tag), OreUiRichTooltip.Tone.secondary);
                return builder.build();
            }
        }

        if (cutDiagramRect != null && cutDiagramRect.contains(lx, ly)) {
            return OreUiRichTooltip.builder(subjectDisplayName())
                    .icon(subjectResource())
                    .badge(kindLabel(), OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Workbench.Copilot.tooltipCutDiagram.get(), OreUiRichTooltip.Tone.secondary)
                    .text(subtitle(), OreUiRichTooltip.Tone.muted)
                    .build();
        }

        for (ActionHit hit : actionHits) {
            if (hit.rect.contains(lx, ly) && hit.tooltip != null) {
                return hit.tooltip;
            }
        }

        if (stockInputRect != null && stockInputRect.contains(lx, ly)) {
            return OreUiRichTooltip.builder(CirrusLangs.Workbench.Copilot.tooltipStockBarTitle.get())
                    .icon(prompt.primaryResource())
                    .text(CirrusLangs.Workbench.Copilot.tooltipStockBarDesc.get(), OreUiRichTooltip.Tone.secondary)
                    .build();
        }

        return OreUiRichTooltip.builder(headerSubjectTitle())
                .icon(subjectResource())
                .badge(kindLabel(), OreUiRichTooltip.Tone.accent)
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
        actionHits.clear();
        slotHits.clear();
        stripScrollAreas.clear();
        clusterTileHits.clear();
        renderedOptionRects.clear();
        scopePillRect = null;
        tagSearchRect = null;
        tagSearchClearRect = null;
        tagGridViewportRect = null;
        stockInputRect = null;
        cutDiagramRect = null;

        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        CirrusPalette palette = host.palette();
        OreUiPaint.raisedCard(canvas, 0, 0, w, h, palette, false, false);
        renderHeader(canvas, palette, w, mouseX, mouseY);

        int innerX = pad;
        int innerW = Math.max(40, w - pad * 2);
        int cursorY = headerHeight + pad;

        if (isRouteForkCard() && kind() == DecisionPromptKind.routeComparison) {
            cursorY = renderRouteComparisonBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
        } else {
            cursorY = switch (kind()) {
                case routeComparison -> renderRouteFallbackBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case machineAvailability -> renderMachineAvailabilityBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case facilityReadiness -> renderFacilityReadinessBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case sourceBoundaryChoice, fieldTripConfirm -> isRouteForkCard()
                        ? renderRouteComparisonBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY)
                        : renderSourceBoundaryBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case baseOrSupplyBoundary -> renderBaseSupplyBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case reusableCatalystCheck -> renderCatalystBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case materialFamilyAnchor -> renderTagAnchorBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case suspiciousJeiVerify -> renderSuspiciousRecipeBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
                case ruleConflictResolution -> renderRuleConflictBody(canvas, palette, innerX, cursorY, innerW, mouseX, mouseY);
            };
        }

        if (alternativesDrawer.isOpen()) {
            cursorY += sectionGap;
            int drawerH = alternativesDrawer.preferredHeight(prompt, resolvedGraph(), host);
            alternativesDrawer.render(canvas, innerX, cursorY, innerW, drawerH, prompt, resolvedGraph(), host, mouseX, mouseY, pressedX, pressedY);
            cursorY += drawerH;
        }

        int finalHeight = cursorY + pad + 2;
        if (finalHeight != lastMeasuredRenderHeight) {
            lastMeasuredRenderHeight = finalHeight;
            syncCardHeight();
        }
    }

    private boolean isPressed(@Nullable Rect rect, boolean hovered) {
        return hovered && rect != null && pressedX >= 0 && rect.contains(pressedX, pressedY);
    }

    private void renderHeader(SceneCanvas canvas, CirrusPalette palette, int width, int mouseX, int mouseY) {
        OreUiPaint.headerBand(canvas, 0, 0, width, headerHeight, palette, false);
        // Subtle 2px category color accent on left edge of header band
        canvas.fill(1, 1, 2, headerHeight - 1, kindAccent(palette));

        int iconX = pad + 1;
        int iconY = (headerHeight - headerIcon) / 2;
        StackKey subjectRes = subjectResource();
        int titleX;
        if (subjectRes != null) {
            CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(subjectRes, 1L), iconX, iconY, headerIcon, palette);
            titleX = iconX + headerIcon + 5;
        } else if (kind() == DecisionPromptKind.ruleConflictResolution) {
            DecisionIcons.drawConflictIcon(canvas, iconX + 1, (headerHeight - 10) / 2, palette);
            titleX = iconX + 16;
        } else {
            titleX = pad + 3;
        }

        // Right-aligned interactive Scope OreUI button (Plan / Save / Pack)
        Component scopeLabel = scopePillLabel();
        int scopeW = DecisionIcons.measureButtonWidth(canvas, scopeLabel, 30, 5);
        int scopeH = 16;
        int scopeX = Math.max(titleX + 24, width - pad - scopeW);
        int scopeY = (headerHeight - scopeH) / 2;
        scopePillRect = new Rect(scopeX, scopeY, scopeW, scopeH);
        boolean scopeHover = scopePillRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(
            canvas,
            scopePillRect,
            scopeLabel,
            persistToWorld ? DecisionIcons.ButtonTone.primary : DecisionIcons.ButtonTone.accent,
            false,
            scopeHover,
            isPressed(scopePillRect, scopeHover),
            false,
            palette
        );

        int titleMaxW = Math.max(16, scopeX - titleX - 5);
        Component subjectTitle = headerSubjectTitle();
        boolean titleHover = ChromeText.hit(mouseX, mouseY, titleX, 2, titleMaxW, headerHeight - 4);
        DecisionIcons.drawHorizontalMarqueeOrText(
            canvas,
            subjectTitle,
            titleX,
            ChromeText.centeredY(0, headerHeight, canvas),
            titleMaxW,
            headerHeight,
            palette.textPrimary(),
            titleHover
        );
    }

    // 1. Route Comparison
    private int renderRouteComparisonBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        RouteForkDescriptor fork = routeFork();
        int count = Math.min(3, fork.options().size());
        int curY = y;

        for (int i = 0; i < count; i++) {
            final int optIdx = i;
            RouteOptionSummary opt = fork.options().get(i);
            boolean isChosen = Objects.equals(answeredOptionId, opt.optionId())
                    || (opt.bulkOwnOptionId() != null && Objects.equals(answeredOptionId, opt.bulkOwnOptionId()));

            int innerX = x + 5;
            int innerW = Math.max(24, width - 10);
            List<ButtonSpec> rowButtons = buildRouteButtons(opt, optIdx, isChosen);
            int btnRowsH = measureAdaptiveButtonsHeight(canvas, rowButtons, innerW);
            boolean hasStrip = hasVisualStrip(opt);
            int cardH = 5 + 16 + (hasStrip ? stripHeight + 3 : 0) + btnRowsH + 5;

            Rect cardRect = new Rect(x, curY, width, cardH);
            renderedOptionRects.add(cardRect);
            boolean cardHovered = cardRect.contains(mouseX, mouseY);

            if (isChosen) {
                OreUiPaint.selectedToggle(canvas, x, curY, width, cardH, palette, cardHovered);
            } else {
                canvas.fill(x, curY, width, cardH, OreUiPaint.cardFooter(palette));
                canvas.strokeRect(
                    x,
                    curY,
                    width,
                    cardH,
                    cardHovered ? palette.focusRing() : (opt.recommended() ? OreUiPaint.withAlpha(palette.costS(), 0.55f) : OreUiPaint.cardDivider(palette)),
                    1
                );
            }

            int rowY = curY + 5;
            Component badgeText = routeOptionBadgeText(opt);
            int badgeW = badgeText.getString().isEmpty() ? 0 : canvas.font().width(badgeText) + 10;
            int badgeX = innerX + innerW - badgeW;
            if (badgeW > 0) {
                OreUiPaint.tagPill(canvas, badgeX, rowY, 13, badgeText, routeOptionBadgeColor(opt, palette), palette);
            }

            int sysTextX = innerX;
            StackKey repMachine = primaryMachineForRoute(opt);
            if (repMachine != null) {
                CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(repMachine, 1L), innerX, rowY, 13, palette);
                sysTextX += 16;
            }
            int sysMaxW = Math.max(16, (badgeW > 0 ? badgeX - 4 : innerX + innerW) - sysTextX);
            Component sysName = CoPilotPaint.systemDisplayName(opt.systemId());
            DecisionIcons.drawHorizontalMarqueeOrText(
                canvas,
                sysName,
                sysTextX,
                ChromeText.centeredY(rowY, 13, canvas),
                sysMaxW,
                14,
                isChosen ? palette.focusRing() : palette.textPrimary(),
                cardHovered
            );
            rowY += 16;

            if (hasStrip) {
                renderRouteScrollableStrip(canvas, palette, "route:" + i, opt, innerX, rowY, innerW, mouseX, mouseY);
                rowY += stripHeight + 3;
            }

            renderAdaptiveButtonRows(canvas, palette, rowButtons, innerX, rowY, innerW, mouseX, mouseY);
            curY += cardH + 5;
        }
        return curY - 5;
    }

    private List<ButtonSpec> buildRouteButtons(RouteOptionSummary opt, int optIdx, boolean isChosen) {
        List<ButtonSpec> specs = new ArrayList<>(3);
        boolean primarySelected = Objects.equals(answeredOptionId, opt.optionId());
        Component primaryLbl = kind() == DecisionPromptKind.sourceBoundaryChoice && opt.usesHiddenTimeOrExotic()
                ? CirrusLangs.Workbench.Copilot.btnObtainable.get()
                : CirrusLangs.Workbench.Copilot.btnUse.get();
        specs.add(
            new ButtonSpec(
                primaryLbl,
                opt.recommended() ? DecisionIcons.ButtonTone.primary : DecisionIcons.ButtonTone.neutral,
                primarySelected,
                () -> choose(optIdx),
                buildRouteOptionTooltip(opt),
                optIdx
            )
        );
        if (opt.bulkOwnOptionId() != null && !opt.unownedFacilityItems().isEmpty()) {
            String ownId = opt.bulkOwnOptionId();
            specs.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnOwnAll.get(),
                    DecisionIcons.ButtonTone.success,
                    Objects.equals(answeredOptionId, ownId),
                    () -> chooseActionId(ownId),
                    buildRouteOptionTooltip(opt),
                    optIdx
                )
            );
        }
        if (opt.banOptionId() != null) {
            String banId = opt.banOptionId();
            specs.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnBan.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, banId),
                    () -> chooseActionId(banId),
                    buildRouteOptionTooltip(opt),
                    optIdx
                )
            );
        }
        return specs;
    }

    private void renderRouteScrollableStrip(
        SceneCanvas canvas,
        CirrusPalette palette,
        String scrollKey,
        RouteOptionSummary opt,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        List<StackKey> leftItems = !opt.unownedFacilityItems().isEmpty()
                ? opt.unownedFacilityItems()
                : opt.unpromotedLeafSources();
        List<Map.Entry<StackKey, Long>> deltas = new ArrayList<>(opt.baseMaterialDelta().entrySet());
        int totalW = 0;
        if (!leftItems.isEmpty()) {
            totalW += leftItems.size() * (stripSlotSize + 2);
        }
        if (!leftItems.isEmpty() && !deltas.isEmpty()) {
            totalW += 7;
        }
        for (Map.Entry<StackKey, Long> e : deltas) {
            String txt = (e.getValue() > 0 ? "+" : "") + WorkbenchFormatters.formatCompactCount(Math.abs(e.getValue()));
            if (e.getValue() < 0) {
                txt = "-" + WorkbenchFormatters.formatCompactCount(Math.abs(e.getValue()));
            }
            totalW += 16 + canvas.font().width(txt) + 6;
        }
        int maxScroll = Math.max(0, totalW - width);
        int scrollX = Math.max(0, Math.min(maxScroll, stripScrollOffsets.getOrDefault(scrollKey, 0)));
        stripScrollOffsets.put(scrollKey, scrollX);
        Rect stripRect = new Rect(x, y, width, stripHeight);
        stripScrollAreas.add(new StripScrollArea(scrollKey, stripRect, maxScroll));

        int slotY = y + (maxScroll > 0 ? 1 : 3);
        int finalScrollX = scrollX;
        boolean inStrip = stripRect.contains(mouseX, mouseY);
        canvas.withClip(x, y, width, stripHeight - (maxScroll > 0 ? 4 : 0), () -> {
            int cx = x - finalScrollX;
            boolean unownedBorder = !opt.unownedFacilityItems().isEmpty();
            for (StackKey item : leftItems) {
                if (cx + stripSlotSize >= x && cx <= x + width) {
                    Rect r = new Rect(cx, slotY, stripSlotSize, stripSlotSize);
                    boolean hover = inStrip && r.contains(mouseX, mouseY);
                    DecisionIcons.drawSlotWithDecor(
                        canvas,
                        item,
                        1L,
                        cx,
                        slotY,
                        stripSlotSize,
                        palette,
                        hover,
                        false,
                        unownedBorder ? palette.provisionMachineStep().accent() : 0,
                        0
                    );
                    slotHits.add(
                        new DecisionIcons.SlotHit(
                            r,
                            item,
                            1L,
                            unownedBorder
                                    ? CirrusLangs.Workbench.Copilot.machineLabel.get()
                                    : CirrusLangs.Workbench.Copilot.promptKindSource.get(),
                            unownedBorder ? CirrusLangs.Workbench.Copilot.tooltipUnownedMachine.get() : null
                        )
                    );
                }
                cx += stripSlotSize + 2;
            }
            if (!leftItems.isEmpty() && !deltas.isEmpty()) {
                canvas.fill(cx + 2, slotY + 2, 1, stripSlotSize - 4, OreUiPaint.cardDivider(palette));
                cx += 7;
            }
            for (Map.Entry<StackKey, Long> e : deltas) {
                long d = e.getValue();
                String txt = (d > 0 ? "+" : "-") + WorkbenchFormatters.formatCompactCount(Math.abs(d));
                int chipW = 16 + canvas.font().width(txt) + 4;
                if (cx + chipW >= x && cx <= x + width) {
                    Rect r = new Rect(cx, slotY, chipW, stripSlotSize);
                    boolean hover = inStrip && r.contains(mouseX, mouseY);
                    CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(e.getKey(), 1L), cx, slotY + 2, 14, palette);
                    CoPilotPaint.text(
                        canvas,
                        Component.literal(txt),
                        cx + 16,
                        ChromeText.centeredY(slotY, stripSlotSize, canvas),
                        d < 0 ? palette.costS() : palette.textSecondary()
                    );
                    if (hover) {
                        canvas.strokeRect(cx, slotY, chipW, stripSlotSize, palette.focusRing(), 1);
                    }
                    slotHits.add(
                        new DecisionIcons.SlotHit(
                            r,
                            e.getKey(),
                            Math.abs(d),
                            CirrusLangs.Workbench.Copilot.delta.get(),
                            Component.literal(txt)
                        )
                    );
                }
                cx += chipW + 2;
            }
        });
        if (maxScroll > 0) {
            OreUiPaint.scrollbarHorizontal(canvas, x, y + stripHeight - 3, width, 3, scrollX, maxScroll, width, totalW, palette, 0.9f);
        }
    }

    // 2. Machine Availability (single machine or multi-machine cluster)
    private int renderMachineAvailabilityBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        List<StackKey> cluster = clusterMachines();
        if (cluster.size() >= 2) {
            return renderMachineClusterBody(canvas, palette, x, y, width, mouseX, mouseY, cluster);
        }
        int curY = y;
        // Row 1: Owned stepper plate ("Owned  - 1 +  Confirm")
        int ownedH = 26;
        Rect ownedPlate = new Rect(x, curY, width, ownedH);
        int greenAccent = palette.costS();
        canvas.fill(x, curY, width, ownedH, OreUiPaint.withAlpha(greenAccent, OreUiPaint.isDark(palette) ? 0.10f : 0.08f));
        canvas.strokeRect(x, curY, width, ownedH, OreUiPaint.withAlpha(greenAccent, 0.45f), 1);

        Component ownedLbl = CirrusLangs.Workbench.Copilot.btnOwned.get();
        Component confirmLbl = CirrusLangs.Workbench.Copilot.btnConfirm.get();
        int lblW = canvas.font().width(ownedLbl);
        int confirmW = DecisionIcons.measureButtonWidth(canvas, confirmLbl, 34, 6);
        int stepBtnW = 16;
        int countW = Math.max(18, canvas.font().width(String.valueOf(ownedMachineCount)) + 8);
        int btnY = curY + 4;
        int btnH = ownedH - 8;

        CoPilotPaint.text(
            canvas,
            ownedLbl,
            x + 6,
            ChromeText.centeredY(curY, ownedH, canvas),
            OreUiPaint.isDark(palette) ? greenAccent : palette.textPrimary()
        );

        Rect confirmRect = new Rect(x + width - 4 - confirmW, btnY, confirmW, btnH);
        int plusX = confirmRect.x() - 4 - stepBtnW;
        int countX = plusX - countW - 2;
        int minusX = countX - stepBtnW - 2;
        if (minusX < x + 6 + lblW + 4) {
            minusX = x + 6 + lblW + 4;
            countX = minusX + stepBtnW + 1;
            plusX = countX + countW + 1;
        }
        Rect minusRect = new Rect(minusX, btnY, stepBtnW, btnH);
        Rect plusRect = new Rect(plusX, btnY, stepBtnW, btnH);

        boolean minusHover = minusRect.contains(mouseX, mouseY);
        boolean plusHover = plusRect.contains(mouseX, mouseY);
        boolean confirmHover = confirmRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(canvas, minusRect, Component.literal("-"), DecisionIcons.ButtonTone.neutral, false, minusHover, isPressed(minusRect, minusHover), ownedMachineCount <= 1, palette);
        canvas.fill(countX, btnY, countW, btnH, palette.recessedSurface());
        canvas.strokeRect(countX, btnY, countW, btnH, OreUiPaint.cardDivider(palette), 1);
        DecisionIcons.drawCenteredText(canvas, Component.literal(String.valueOf(ownedMachineCount)), new Rect(countX, btnY, countW, btnH), palette.textPrimary(), false);
        DecisionIcons.drawActionButton(canvas, plusRect, Component.literal("+"), DecisionIcons.ButtonTone.neutral, false, plusHover, isPressed(plusRect, plusHover), ownedMachineCount >= 64, palette);
        DecisionIcons.drawActionButton(canvas, confirmRect, confirmLbl, DecisionIcons.ButtonTone.success, false, confirmHover, isPressed(confirmRect, confirmHover), false, palette);

        actionHits.add(new ActionHit(minusRect, () -> ownedMachineCount = Math.max(1, ownedMachineCount - 1), null, -1));
        actionHits.add(new ActionHit(plusRect, () -> ownedMachineCount = Math.min(64, ownedMachineCount + 1), null, -1));
        int ownOptIdx = findOwnOptionIndex();
        actionHits.add(new ActionHit(confirmRect, this::confirmSingleOwnedMachine, buildActionTooltip(confirmLbl, CirrusLangs.Workbench.Copilot.tooltipOwnedMachine.get()), ownOptIdx));
        if (ownOptIdx >= 0) {
            renderedOptionRects.add(ownedPlate);
        }
        curY += ownedH + sectionGap;

        // Row 2: Craft now plate ("Craft [ingredients...]  Include") if craft/accept option exists
        int craftIdx = findCraftOrAcceptOptionIndex();
        if (craftIdx >= 0) {
            List<StackKey> prereqs = machineIngredients();
            int craftH = 26;
            Rect craftPlate = new Rect(x, curY, width, craftH);
            renderedOptionRects.add(craftPlate);
            canvas.fill(x, curY, width, craftH, OreUiPaint.cardFooter(palette));
            canvas.strokeRect(x, curY, width, craftH, OreUiPaint.cardDivider(palette), 1);

            Component craftLbl = CirrusLangs.Workbench.Copilot.btnCraftNow.get();
            Component includeLbl = CirrusLangs.Workbench.Copilot.btnInclude.get();
            int incW = DecisionIcons.measureButtonWidth(canvas, includeLbl, 34, 6);
            Rect incRect = new Rect(x + width - 4 - incW, curY + 4, incW, craftH - 8);
            int craftLblX = x + 6;
            CoPilotPaint.text(canvas, craftLbl, craftLblX, ChromeText.centeredY(curY, craftH, canvas), palette.textPrimary());

            int iconsX = craftLblX + canvas.font().width(craftLbl) + 6;
            int iconsW = Math.max(0, incRect.x() - iconsX - 4);
            if (!prereqs.isEmpty() && iconsW >= stripSlotSize) {
                renderCompactIconStrip(canvas, palette, "mach_craft", prereqs, iconsX, curY + 1, iconsW, craftH - 2, mouseX, mouseY, 0);
            }
            boolean craftSelected = Objects.equals(answeredOptionId, prompt.options().get(craftIdx).raw().optionId());
            boolean incHover = incRect.contains(mouseX, mouseY);
            DecisionIcons.drawActionButton(canvas, incRect, includeLbl, DecisionIcons.ButtonTone.primary, craftSelected, incHover, isPressed(incRect, incHover), false, palette);
            actionHits.add(new ActionHit(incRect, () -> choose(craftIdx), buildOptionTooltip(craftIdx), craftIdx));
            curY += craftH + sectionGap;
        }

        // Row 3: Don't use + Alternatives toggle
        List<ButtonSpec> bottom = new ArrayList<>(2);
        int banIdx = findBanOptionIndex();
        if (banIdx >= 0) {
            bottom.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        bottom.add(buildAlternativesToggleSpec());
        curY += renderAdaptiveButtonRows(canvas, palette, bottom, x, curY, width, mouseX, mouseY);
        return curY;
    }

    private int renderMachineClusterBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY,
        List<StackKey> cluster
    ) {
        initClusterSelection();
        int curY = y;
        int trayPad = 5;
        int innerW = Math.max(clusterSlotSize, width - trayPad * 2);
        int cols = Math.max(1, (innerW + clusterSlotGap) / (clusterSlotSize + clusterSlotGap));
        int rows = Math.max(1, (cluster.size() + cols - 1) / cols);
        int gridH = rows * clusterSlotSize + Math.max(0, rows - 1) * clusterSlotGap;
        int trayH = trayPad * 2 + gridH;

        canvas.fill(x, curY, width, trayH, palette.recessedSurface());
        canvas.strokeRect(x, curY, width, trayH, OreUiPaint.cardDivider(palette), 1);

        for (int i = 0; i < cluster.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            int sx = x + trayPad + col * (clusterSlotSize + clusterSlotGap);
            int sy = curY + trayPad + row * (clusterSlotSize + clusterSlotGap);
            StackKey item = cluster.get(i);
            Rect r = new Rect(sx, sy, clusterSlotSize, clusterSlotSize);
            boolean checked = checkedClusterMachines.contains(item);
            boolean hover = r.contains(mouseX, mouseY);
            DecisionIcons.drawSlotWithDecor(
                canvas,
                item,
                1L,
                sx,
                sy,
                clusterSlotSize,
                palette,
                hover,
                checked,
                checked ? palette.costS() : 0,
                0
            );
            clusterTileHits.add(new ClusterTileHit(r, item));
        }
        curY += trayH + sectionGap;

        List<ButtonSpec> actions = new ArrayList<>(3);
        int ownAllIdx = findOwnOptionIndex();
        actions.add(
            new ButtonSpec(
                CirrusLangs.Workbench.Copilot.btnConfirmOwned.get(),
                DecisionIcons.ButtonTone.success,
                false,
                this::confirmClusterOwnedMachines,
                buildActionTooltip(CirrusLangs.Workbench.Copilot.btnConfirmOwned.get(), CirrusLangs.Workbench.Copilot.tooltipToggleClusterTile.get()),
                ownAllIdx
            )
        );
        int banIdx = findBanOptionIndex();
        if (banIdx >= 0) {
            actions.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        actions.add(buildAlternativesToggleSpec());
        curY += renderAdaptiveButtonRows(canvas, palette, actions, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 3. Facility Readiness (and Wormhole Gate)
    private int renderFacilityReadinessBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        List<StackKey> facilities = readinessFacilityItems();
        if (!facilities.isEmpty()) {
            renderCompactIconStrip(
                canvas,
                palette,
                "fac_strip",
                facilities,
                x,
                curY,
                width,
                stripHeight,
                mouseX,
                mouseY,
                palette.provisionMachineStep().accent()
            );
            curY += stripHeight + sectionGap;
        }

        int readyIdx = findReadyOptionIndex();
        int buildIdx = findBuildChainOptionIndex(readyIdx);
        int banIdx = findBanOptionIndex();

        List<ButtonSpec> actions = new ArrayList<>(3);
        if (readyIdx >= 0) {
            actions.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnReady.get(),
                    DecisionIcons.ButtonTone.success,
                    Objects.equals(answeredOptionId, prompt.options().get(readyIdx).raw().optionId()),
                    () -> choose(readyIdx),
                    buildOptionTooltip(readyIdx),
                    readyIdx
                )
            );
        }
        if (buildIdx >= 0 && buildIdx != readyIdx) {
            actions.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnBuildChain.get(),
                    DecisionIcons.ButtonTone.neutral,
                    Objects.equals(answeredOptionId, prompt.options().get(buildIdx).raw().optionId()),
                    () -> choose(buildIdx),
                    buildOptionTooltip(buildIdx),
                    buildIdx
                )
            );
        }
        if (banIdx >= 0 && banIdx != readyIdx && banIdx != buildIdx) {
            actions.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        curY += renderAdaptiveButtonRows(canvas, palette, actions, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 4. Source Boundary & Field Trip Confirm
    private int renderSourceBoundaryBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        List<StackKey> sources = clusterSubjectIcons();
        if (sources.isEmpty() && prompt.primaryResource() != null) {
            sources = List.of(prompt.primaryResource());
        }
        if (sources.size() >= 2) {
            renderCompactIconStrip(canvas, palette, "src_strip", sources, x, curY, width, stripHeight, mouseX, mouseY, 0);
            curY += stripHeight + sectionGap;
        }

        // Primary obtainable button + compact need badge if applicable
        int allowIdx = findAllowSourceOptionIndex();
        if (allowIdx >= 0) {
            long gather = gatherTotal();
            Rect allowRect = new Rect(x, curY, width, btnHeight + 2);
            renderedOptionRects.add(allowRect);
            boolean selected = Objects.equals(answeredOptionId, prompt.options().get(allowIdx).raw().optionId());
            DecisionIcons.drawActionButton(
                canvas,
                allowRect,
                CirrusLangs.Workbench.Copilot.btnObtainable.get(),
                DecisionIcons.ButtonTone.primary,
                selected,
                allowRect.contains(mouseX, mouseY),
                false,
                palette
            );
            if (gather > 0L) {
                Component needBadge = CirrusLangs.Workbench.Copilot.needAmountChip
                        .get(WorkbenchFormatters.formatResourceAmount(prompt.primaryResource(), gather));
                int nw = canvas.font().width(needBadge) + 8;
                if (width > nw + 80) {
                    OreUiPaint.tagPill(canvas, allowRect.right() - nw - 3, allowRect.y() + 4, 13, needBadge, palette.textOnAccent(), palette);
                }
            }
            actionHits.add(new ActionHit(allowRect, () -> choose(allowIdx), buildOptionTooltip(allowIdx), allowIdx));
            curY += allowRect.height() + sectionGap;
        }

        // Inline stock override bar (when primaryResource exists)
        if (prompt.primaryResource() != null) {
            curY = renderInlineStockBar(canvas, palette, x, curY, width, mouseX, mouseY);
            curY += sectionGap;
        }

        // Bottom row: Don't use + Alternatives drawer toggle
        List<ButtonSpec> bottom = new ArrayList<>(2);
        int banIdx = findBanOptionIndex();
        if (banIdx >= 0) {
            bottom.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        bottom.add(buildAlternativesToggleSpec());
        curY += renderAdaptiveButtonRows(canvas, palette, bottom, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 5. Base / Supply Cutoff (with visual scissors diagram!)
    private int renderBaseSupplyBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        // Visual Cut Diagram Tray: [upstream icons] --- ✂ -> [target icon]
        cutDiagramRect = new Rect(x, curY, width, cutDiagramHeight);
        canvas.fill(x, curY, width, cutDiagramHeight, palette.recessedSurface());
        canvas.strokeRect(x, curY, width, cutDiagramHeight, OreUiPaint.cardDivider(palette), 1);

        StackKey target = prompt.primaryResource();
        List<StackKey> upstream = upstreamCutIcons(target);
        int targetSlotSize = 22;
        int targetX = x + width - 6 - targetSlotSize;
        int targetY = curY + (cutDiagramHeight - targetSlotSize) / 2;
        if (target != null) {
            Rect tr = new Rect(targetX, targetY, targetSlotSize, targetSlotSize);
            DecisionIcons.drawSlotWithDecor(
                canvas,
                target,
                1L,
                targetX,
                targetY,
                targetSlotSize,
                palette,
                tr.contains(mouseX, mouseY),
                false,
                palette.focusRing(),
                0
            );
            slotHits.add(new DecisionIcons.SlotHit(tr, target, 1L, CirrusLangs.Workbench.Copilot.btnBaseSupply.get(), null));
        }

        // Dashed cut arrow + scissors in the middle-right
        int cutZoneW = 46;
        int cutX = Math.max(x + 6, targetX - cutZoneW - 4);
        int midY = curY + cutDiagramHeight / 2;
        int leftZoneW = Math.max(0, cutX - (x + 6) - 4);
        if (!upstream.isEmpty() && leftZoneW >= stripSlotSize) {
            renderCompactIconStrip(canvas, palette, "cut_up", upstream, x + 6, curY + 5, leftZoneW, cutDiagramHeight - 10, mouseX, mouseY, 0);
        }
        DecisionIcons.drawDashedArrowRight(canvas, cutX, targetX - 4, midY, palette.focusRing());
        // Scissors centered over the dashed cut line
        int scX = cutX + (targetX - 4 - cutX - 9) / 2;
        canvas.fill(scX - 2, midY - 6, 13, 13, palette.recessedSurface());
        DecisionIcons.drawScissors(canvas, scX, midY - 4, palette.advisoryDiscouraged());

        curY += cutDiagramHeight + sectionGap;

        // Primary: Set as Base Supply
        int baseIdx = findBaseSupplyOptionIndex();
        if (baseIdx >= 0) {
            Rect baseRect = new Rect(x, curY, width, btnHeight + 2);
            renderedOptionRects.add(baseRect);
            boolean selected = Objects.equals(answeredOptionId, prompt.options().get(baseIdx).raw().optionId());
            DecisionIcons.drawActionButton(
                canvas,
                baseRect,
                CirrusLangs.Workbench.Copilot.btnBaseSupply.get(),
                DecisionIcons.ButtonTone.primary,
                selected,
                baseRect.contains(mouseX, mouseY),
                false,
                palette
            );
            actionHits.add(new ActionHit(baseRect, () -> choose(baseIdx), buildOptionTooltip(baseIdx), baseIdx));
            curY += baseRect.height() + sectionGap;
        }

        // Inline Stock Bar
        if (target != null) {
            curY = renderInlineStockBar(canvas, palette, x, curY, width, mouseX, mouseY);
            curY += sectionGap;
        }

        // Bottom row: Keep expanded (+ Avoid if present)
        List<ButtonSpec> bottom = new ArrayList<>(2);
        int keepIdx = findKeepOptionIndex(baseIdx);
        if (keepIdx >= 0) {
            bottom.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnKeepExpanded.get(),
                    DecisionIcons.ButtonTone.neutral,
                    Objects.equals(answeredOptionId, prompt.options().get(keepIdx).raw().optionId()),
                    () -> choose(keepIdx),
                    buildOptionTooltip(keepIdx),
                    keepIdx
                )
            );
        }
        int banIdx = findBanOptionIndex();
        if (banIdx >= 0 && banIdx != keepIdx && banIdx != baseIdx) {
            bottom.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        curY += renderAdaptiveButtonRows(canvas, palette, bottom, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 6. Reusable Catalyst / Tool
    private int renderCatalystBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        int ownIdx = findOwnOptionIndex();
        if (ownIdx < 0 && !prompt.options().isEmpty()) {
            ownIdx = 0;
        }
        if (ownIdx >= 0) {
            int finalOwnIdx = ownIdx;
            Rect ownRect = new Rect(x, curY, width, btnHeight + 2);
            renderedOptionRects.add(ownRect);
            boolean selected = Objects.equals(answeredOptionId, prompt.options().get(finalOwnIdx).raw().optionId());
            DecisionIcons.drawActionButton(
                canvas,
                ownRect,
                CirrusLangs.Workbench.Copilot.btnOwnedReuse.get(),
                DecisionIcons.ButtonTone.success,
                selected,
                ownRect.contains(mouseX, mouseY),
                false,
                palette
            );
            actionHits.add(new ActionHit(ownRect, () -> choose(finalOwnIdx), buildOptionTooltip(finalOwnIdx), finalOwnIdx));
            curY += ownRect.height() + sectionGap;
        }

        int craftIdx = findCraftOrAcceptOptionIndex();
        if (craftIdx < 0 && prompt.options().size() > 1) {
            craftIdx = ownIdx == 0 ? 1 : 0;
        }
        if (craftIdx >= 0 && craftIdx != ownIdx) {
            int finalCraftIdx = craftIdx;
            int craftH = 26;
            Rect craftPlate = new Rect(x, curY, width, craftH);
            renderedOptionRects.add(craftPlate);
            canvas.fill(x, curY, width, craftH, OreUiPaint.cardFooter(palette));
            canvas.strokeRect(x, curY, width, craftH, OreUiPaint.cardDivider(palette), 1);

            Component craftLbl = CirrusLangs.Workbench.Copilot.btnCraftNow.get();
            Component incLbl = CirrusLangs.Workbench.Copilot.btnInclude.get();
            int incW = DecisionIcons.measureButtonWidth(canvas, incLbl, 34, 6);
            Rect incRect = new Rect(x + width - 4 - incW, curY + 4, incW, craftH - 8);
            CoPilotPaint.text(canvas, craftLbl, x + 6, ChromeText.centeredY(curY, craftH, canvas), palette.textPrimary());

            List<StackKey> prereqs = catalystIngredients();
            int iconsX = x + 6 + canvas.font().width(craftLbl) + 6;
            int iconsW = Math.max(0, incRect.x() - iconsX - 4);
            if (!prereqs.isEmpty() && iconsW >= stripSlotSize) {
                renderCompactIconStrip(canvas, palette, "cat_craft", prereqs, iconsX, curY + 1, iconsW, craftH - 2, mouseX, mouseY, 0);
            }
            boolean selected = Objects.equals(answeredOptionId, prompt.options().get(finalCraftIdx).raw().optionId());
            boolean incHover = incRect.contains(mouseX, mouseY);
            DecisionIcons.drawActionButton(canvas, incRect, incLbl, DecisionIcons.ButtonTone.neutral, selected, incHover, isPressed(incRect, incHover), false, palette);
            actionHits.add(new ActionHit(incRect, () -> choose(finalCraftIdx), buildOptionTooltip(finalCraftIdx), finalCraftIdx));
            curY += craftH + sectionGap;
        }

        List<ButtonSpec> bottom = new ArrayList<>(2);
        int banIdx = findBanOptionIndex();
        if (banIdx >= 0 && banIdx != ownIdx && banIdx != craftIdx) {
            bottom.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnDontUse.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        bottom.add(buildAlternativesToggleSpec());
        curY += renderAdaptiveButtonRows(canvas, palette, bottom, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 7. Tag / Material Family Anchor
    private int renderTagAnchorBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        if (showTagSearchBar()) {
            tagSearchRect = new Rect(x, curY, width, tagSearchHeight);
            OreUiPaint.searchField(canvas, x, curY, width, tagSearchHeight, palette, tagSearchFocused);
            DecisionIcons.drawSearchLoupe(canvas, x + 4, curY + 5, palette.textMuted());
            boolean hasQuery = !tagSearchQuery.isEmpty();
            Component display = hasQuery
                    ? Component.literal(tagSearchQuery)
                    : CirrusLangs.Workbench.Copilot.tagSearchPlaceholder.get();
            int textMaxW = Math.max(12, width - (hasQuery ? 30 : 18));
            DecisionIcons.drawHorizontalMarqueeOrText(
                canvas,
                display,
                x + 15,
                ChromeText.centeredY(curY, tagSearchHeight, canvas),
                textMaxW,
                tagSearchHeight,
                hasQuery ? palette.textPrimary() : palette.textMuted(),
                false
            );
            if (hasQuery) {
                tagSearchClearRect = new Rect(x + width - 15, curY + 1, 14, tagSearchHeight - 2);
                DecisionIcons.drawCross(
                    canvas,
                    tagSearchClearRect.x() + 4,
                    tagSearchClearRect.y() + 4,
                    tagSearchClearRect.contains(mouseX, mouseY) ? palette.focusRing() : palette.textMuted()
                );
            }
            curY += tagSearchHeight + 4;
        }

        List<StackKey> candidates = filteredTagCandidates();
        int viewportH = tagGridVisibleRows() * (tagSlotSize + tagSlotGap) - tagSlotGap + 6;
        tagGridViewportRect = new Rect(x, curY, width, viewportH);
        canvas.fill(x, curY, width, viewportH, palette.recessedSurface());
        canvas.strokeRect(x, curY, width, viewportH, OreUiPaint.cardDivider(palette), 1);

        if (candidates.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                CirrusLangs.Workbench.Copilot.tagNoMatch.get(),
                x + 6,
                ChromeText.centeredY(curY, viewportH, canvas),
                palette.textMuted()
            );
        } else {
            int maxScroll = tagGridMaxScroll();
            tagScrollY = Math.max(0, Math.min(maxScroll, tagScrollY));
            int cols = tagGridColumns();
            int innerX = x + 3;
            int innerY = curY + 3;
            int innerW = Math.max(tagSlotSize, width - 6 - (maxScroll > 0 ? 7 : 0));
            int innerH = Math.max(tagSlotSize, viewportH - 6);
            WorkbenchUiSnapshot snap = host.snapshot();

            canvas.withClip(innerX, innerY, innerW, innerH, () -> {
                for (int index = 0; index < candidates.size(); index++) {
                    int col = index % cols;
                    int row = index / cols;
                    int sx = innerX + col * (tagSlotSize + tagSlotGap);
                    int sy = innerY + row * (tagSlotSize + tagSlotGap) - tagScrollY;
                    if (sy + tagSlotSize < innerY || sy > innerY + innerH) {
                        continue;
                    }
                    StackKey candidate = candidates.get(index);
                    boolean hover = mouseX >= sx
                            && mouseX < sx + tagSlotSize
                            && mouseY >= sy
                            && mouseY < sy + tagSlotSize
                            && mouseY >= innerY
                            && mouseY < innerY + innerH;
                    boolean picked = Objects.equals(answeredOptionId, "pick:" + candidate.canonicalKey());
                    DecisionIcons.SlotBadge slotBadge;
                    if (picked) {
                        slotBadge = DecisionIcons.SlotBadge.checked;
                    } else if (DecisionIcons.isInBag(candidate, snap)) {
                        slotBadge = DecisionIcons.SlotBadge.bag;
                    } else if (DecisionIcons.isBaseSupply(candidate, snap)) {
                        slotBadge = DecisionIcons.SlotBadge.supply;
                    } else {
                        slotBadge = DecisionIcons.SlotBadge.none;
                    }
                    DecisionIcons.drawSlotWithBadge(
                        canvas,
                        candidate,
                        1L,
                        sx,
                        sy,
                        tagSlotSize,
                        palette,
                        hover,
                        picked ? palette.costS() : 0,
                        slotBadge
                    );
                }
            });
            if (maxScroll > 0) {
                OreUiPaint.scrollbarVertical(
                    canvas,
                    x + width - 7,
                    innerY,
                    5,
                    innerH,
                    tagScrollY,
                    maxScroll,
                    innerH,
                    innerH + maxScroll,
                    palette,
                    1.0f
                );
            }
        }
        curY += viewportH + 4;

        // Compact 1-line pixel-icon legend: bag / supply
        int legX = x + 2;
        DecisionIcons.drawBagIcon(canvas, legX, curY, palette);
        Component bagLbl = CirrusLangs.Workbench.Copilot.legendBag.get();
        CoPilotPaint.text(canvas, bagLbl, legX + 12, curY + 1, palette.textMuted());
        int supX = legX + 12 + canvas.font().width(bagLbl) + 12;
        DecisionIcons.drawSupplyIcon(canvas, supX, curY, palette);
        CoPilotPaint.text(canvas, CirrusLangs.Workbench.Copilot.legendSupply.get(), supX + 12, curY + 1, palette.textMuted());
        return curY + 12;
    }

    // 8. Suspicious / Anomaly JEI Recipe
    private int renderSuspiciousRecipeBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        CompiledRecipe recipe = resolvedRecipe();
        // Mini Recipe Flow Tray
        canvas.fill(x, curY, width, recipeTrayHeight, palette.recessedSurface());
        canvas.strokeRect(x, curY, width, recipeTrayHeight, OreUiPaint.cardDivider(palette), 1);

        int fx = x + 4;
        int slotY = curY + (recipeTrayHeight - stripSlotSize) / 2;
        Namespace sys = resolvedSystemId();
        int badgeW = 0;
        if (sys != null) {
            Component sysName = CoPilotPaint.systemDisplayName(sys);
            badgeW = Math.min(82, canvas.font().width(sysName) + 10);
            int bx = x + width - 4 - badgeW;
            OreUiPaint.tagPill(canvas, bx, curY + (recipeTrayHeight - 13) / 2, 13, CoPilotPaint.fit(canvas, sysName, Math.max(12, badgeW - 8)), palette.cycleLoopStep().accent(), palette);
        }
        int flowMaxW = Math.max(30, width - 8 - (badgeW > 0 ? badgeW + 4 : 0));
        if (recipe != null) {
            StackKey mIcon = DecisionIcons.primaryMachineIcon(recipe);
            if (mIcon != null && flowMaxW > stripSlotSize + 36) {
                Rect mr = new Rect(fx, slotY, stripSlotSize, stripSlotSize);
                DecisionIcons.drawSlotWithDecor(canvas, mIcon, 1L, fx, slotY, stripSlotSize, palette, mr.contains(mouseX, mouseY), false, 0, 0);
                slotHits.add(new DecisionIcons.SlotHit(mr, mIcon, 1L, CirrusLangs.Workbench.Copilot.machineLabel.get(), null));
                fx += stripSlotSize + 4;
                flowMaxW -= stripSlotSize + 4;
            }
            DecisionIcons.drawMiniRecipeFlow(canvas, recipe, fx, slotY, flowMaxW, stripSlotSize, palette, mouseX, mouseY, slotHits);
        } else if (sys != null) {
            CoPilotPaint.text(canvas, CoPilotPaint.systemDisplayName(sys), fx, ChromeText.centeredY(curY, recipeTrayHeight, canvas), palette.textSecondary());
        }
        curY += recipeTrayHeight + sectionGap;

        // Row 1: Allow + Ban
        int allowIdx = findAcceptRecipeOptionIndex();
        int banIdx = findBanRecipeOptionIndex();
        List<ButtonSpec> row1 = new ArrayList<>(2);
        if (allowIdx >= 0) {
            row1.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnAllow.get(),
                    DecisionIcons.ButtonTone.success,
                    Objects.equals(answeredOptionId, prompt.options().get(allowIdx).raw().optionId()),
                    () -> choose(allowIdx),
                    buildOptionTooltip(allowIdx),
                    allowIdx
                )
            );
        }
        if (banIdx >= 0) {
            row1.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnBan.get(),
                    DecisionIcons.ButtonTone.danger,
                    Objects.equals(answeredOptionId, prompt.options().get(banIdx).raw().optionId()),
                    () -> choose(banIdx),
                    buildOptionTooltip(banIdx),
                    banIdx
                )
            );
        }
        if (!row1.isEmpty()) {
            curY += renderAdaptiveButtonRows(canvas, palette, row1, x, curY, width, mouseX, mouseY) + btnGap;
        }

        // Row 2: Alternatives drawer toggle + Block Similar popover button
        List<ButtonSpec> row2 = new ArrayList<>(2);
        row2.add(buildAlternativesToggleSpec());
        if (sys != null) {
            row2.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnBlockSimilar.get(),
                    DecisionIcons.ButtonTone.warning,
                    false,
                    this::openSimilarRecipeBlocker,
                    buildActionTooltip(CirrusLangs.Workbench.Copilot.btnBlockSimilar.get(), CirrusLangs.Workbench.Copilot.tooltipBlockSimilar.get()),
                    -1
                )
            );
        }
        curY += renderAdaptiveButtonRows(canvas, palette, row2, x, curY, width, mouseX, mouseY);
        return curY;
    }

    // 9. Rule Conflict Resolution
    private int renderRuleConflictBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        List<GuidanceRule> conflicts = activeConflictRules();
        if (!conflicts.isEmpty()) {
            Component relaxLbl = CirrusLangs.Workbench.Copilot.btnRelax.get();
            int relaxW = DecisionIcons.measureButtonWidth(canvas, relaxLbl, 34, 5);
            int shown = Math.min(4, conflicts.size());
            for (int i = 0; i < shown; i++) {
                GuidanceRule rule = conflicts.get(i);
                Rect row = new Rect(x, curY, width, conflictRowHeight);
                canvas.fill(row.x(), row.y(), row.width(), row.height(), OreUiPaint.cardFooter(palette));
                canvas.strokeRect(row.x(), row.y(), row.width(), row.height(), OreUiPaint.cardDivider(palette), 1);

                Rect relaxBtn = new Rect(row.right() - relaxW - 3, row.y() + 2, relaxW, conflictRowHeight - 4);
                int textX = row.x() + 5;
                int textMaxW = Math.max(20, relaxBtn.x() - textX - 4);
                Component summary = ConflictDiagnosisOverlayWidget.typeLabel(rule).get().copy()
                        .append(Component.literal(" · " + ConflictDiagnosisOverlayWidget.subjectOf(rule)));
                DecisionIcons.drawHorizontalMarqueeOrText(
                    canvas,
                    summary,
                    textX,
                    ChromeText.centeredY(row.y(), row.height(), canvas),
                    textMaxW,
                    row.height(),
                    palette.textPrimary(),
                    row.contains(mouseX, mouseY)
                );
                boolean relaxHover = relaxBtn.contains(mouseX, mouseY);
                DecisionIcons.drawActionButton(
                    canvas,
                    relaxBtn,
                    relaxLbl,
                    DecisionIcons.ButtonTone.warning,
                    false,
                    relaxHover,
                    isPressed(relaxBtn, relaxHover),
                    false,
                    palette
                );
                String ruleId = rule.ruleId();
                actionHits.add(new ActionHit(relaxBtn, () -> host.relaxConflictRules(List.of(ruleId)), null, -1));
                curY += conflictRowHeight + 3;
            }
            List<ButtonSpec> footer = new ArrayList<>(2);
            List<String> allIds = conflicts.stream().map(GuidanceRule::ruleId).toList();
            footer.add(
                new ButtonSpec(
                    CirrusLangs.Workbench.Copilot.btnRelaxAll.get(),
                    DecisionIcons.ButtonTone.primary,
                    false,
                    () -> host.relaxConflictRules(allIds),
                    null,
                    -1
                )
            );
            if (host.snapshot().canUndo()) {
                int lastIdx = Math.max(0, host.snapshot().undoHistory().size() - 1);
                footer.add(
                    new ButtonSpec(
                        CirrusLangs.Workbench.Copilot.btnUndo.get(),
                        DecisionIcons.ButtonTone.neutral,
                        false,
                        () -> host.jumpToHistory(lastIdx),
                        null,
                        -1
                    )
                );
            }
            curY += renderAdaptiveButtonRows(canvas, palette, footer, x, curY, width, mouseX, mouseY);
            return curY;
        }
        // Fallback when conflict prompt carries explicit options instead of snapshot diagnosis
        return renderSuspiciousRecipeBody(canvas, palette, x, y, width, mouseX, mouseY);
    }

    // Fallback for routeComparison without RouteForkDescriptor
    private int renderRouteFallbackBody(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        int curY = y;
        List<StackKey> icons = clusterSubjectIcons();
        if (!icons.isEmpty()) {
            renderCompactIconStrip(canvas, palette, "route_fb", icons, x, curY, width, stripHeight, mouseX, mouseY, 0);
            curY += stripHeight + sectionGap;
        }
        List<ButtonSpec> specs = new ArrayList<>(prompt.options().size());
        for (int i = 0; i < prompt.options().size(); i++) {
            int idx = i;
            boolean chosen = Objects.equals(answeredOptionId, prompt.options().get(i).raw().optionId());
            specs.add(
                new ButtonSpec(
                    conciseOptionLabel(i),
                    i == 0 ? DecisionIcons.ButtonTone.primary : DecisionIcons.ButtonTone.neutral,
                    chosen,
                    () -> choose(idx),
                    buildOptionTooltip(idx),
                    idx
                )
            );
        }
        curY += renderAdaptiveButtonRows(canvas, palette, specs, x, curY, width, mouseX, mouseY);
        return curY;
    }

    //endregion

    //region shared visual widgets (inline stock bar, icon strips, adaptive button rows)

    private int renderInlineStockBar(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int mouseX,
        int mouseY
    ) {
        ensureStockInitialized();
        int barH = 24;
        canvas.fill(x, y, width, barH, OreUiPaint.cardFooter(palette));
        canvas.strokeRect(x, y, width, barH, OreUiPaint.cardDivider(palette), 1);

        boolean fluid = WorkbenchFormatters.isFluid(prompt.primaryResource());
        Component stockLbl = CirrusLangs.Workbench.Copilot.btnInStock.get();
        Component applyLbl = CirrusLangs.Workbench.Copilot.declareStockApply.get();
        Component step1Lbl = Component.literal(fluid ? "+1B" : "+16");
        Component step2Lbl = Component.literal(fluid ? "+10B" : "+64");

        int btnY = y + 3;
        int btnH = barH - 6;
        int applyW = DecisionIcons.measureButtonWidth(canvas, applyLbl, 30, 5);
        int s2W = DecisionIcons.measureButtonWidth(canvas, step2Lbl, 24, 4);
        int s1W = DecisionIcons.measureButtonWidth(canvas, step1Lbl, 24, 4);

        Rect applyRect = new Rect(x + width - 3 - applyW, btnY, applyW, btnH);
        Rect s2Rect = new Rect(applyRect.x() - 3 - s2W, btnY, s2W, btnH);
        Rect s1Rect = new Rect(s2Rect.x() - 3 - s1W, btnY, s1W, btnH);

        int lblX = x + 5;
        CoPilotPaint.text(canvas, stockLbl, lblX, ChromeText.centeredY(y, barH, canvas), palette.textSecondary());
        int inputX = lblX + canvas.font().width(stockLbl) + 4;
        int inputW = Math.max(28, s1Rect.x() - inputX - 4);
        stockInputRect = new Rect(inputX, btnY, inputW, btnH);

        OreUiPaint.searchField(canvas, stockInputRect.x(), stockInputRect.y(), stockInputRect.width(), stockInputRect.height(), palette, stockInputFocused);
        String shownVal = stockInputFocused ? stockInputText + "_" : (stockInputText.isEmpty() ? "0" : stockInputText);
        DecisionIcons.drawCenteredText(canvas, Component.literal(shownVal), stockInputRect, palette.textPrimary(), false);

        boolean s1Hover = s1Rect.contains(mouseX, mouseY);
        boolean s2Hover = s2Rect.contains(mouseX, mouseY);
        boolean applyHover = applyRect.contains(mouseX, mouseY);
        DecisionIcons.drawActionButton(canvas, s1Rect, step1Lbl, DecisionIcons.ButtonTone.neutral, false, s1Hover, isPressed(s1Rect, s1Hover), false, palette);
        DecisionIcons.drawActionButton(canvas, s2Rect, step2Lbl, DecisionIcons.ButtonTone.neutral, false, s2Hover, isPressed(s2Rect, s2Hover), false, palette);
        DecisionIcons.drawActionButton(canvas, applyRect, applyLbl, DecisionIcons.ButtonTone.primary, false, applyHover, isPressed(applyRect, applyHover), false, palette);

        actionHits.add(new ActionHit(s1Rect, () -> {
            declaredStockAmount = Math.max(0L, declaredStockAmount()) + (fluid ? 1_000L : 16L);
            stockInputText = Long.toString(declaredStockAmount);
        }, null, -1));
        actionHits.add(new ActionHit(s2Rect, () -> {
            declaredStockAmount = Math.max(0L, declaredStockAmount()) + (fluid ? 10_000L : 64L);
            stockInputText = Long.toString(declaredStockAmount);
        }, null, -1));
        actionHits.add(
            new ActionHit(
                applyRect,
                this::applyDeclaredStock,
                buildActionTooltip(CirrusLangs.Workbench.Copilot.tooltipStockBarTitle.get(), CirrusLangs.Workbench.Copilot.tooltipStockBarDesc.get()),
                -1
            )
        );
        return y + barH;
    }

    private void renderCompactIconStrip(
        SceneCanvas canvas,
        CirrusPalette palette,
        String scrollKey,
        List<StackKey> items,
        int x,
        int y,
        int width,
        int height,
        int mouseX,
        int mouseY,
        int slotBorderColor
    ) {
        if (items.isEmpty() || width < stripSlotSize) {
            return;
        }
        int totalW = items.size() * (stripSlotSize + 2) - 2;
        int maxScroll = Math.max(0, totalW - width);
        int scrollX = Math.max(0, Math.min(maxScroll, stripScrollOffsets.getOrDefault(scrollKey, 0)));
        stripScrollOffsets.put(scrollKey, scrollX);
        Rect area = new Rect(x, y, width, height);
        stripScrollAreas.add(new StripScrollArea(scrollKey, area, maxScroll));

        int usableH = maxScroll > 0 ? Math.max(stripSlotSize, height - 4) : height;
        int slotY = y + Math.max(0, (usableH - stripSlotSize) / 2);
        boolean inArea = area.contains(mouseX, mouseY);
        int finalScrollX = scrollX;
        canvas.withClip(x, y, width, usableH, () -> {
            int cx = x - finalScrollX;
            for (StackKey item : items) {
                if (cx + stripSlotSize >= x && cx <= x + width) {
                    Rect r = new Rect(cx, slotY, stripSlotSize, stripSlotSize);
                    boolean hover = inArea && r.contains(mouseX, mouseY);
                    DecisionIcons.drawSlotWithDecor(canvas, item, 1L, cx, slotY, stripSlotSize, palette, hover, false, slotBorderColor, 0);
                    slotHits.add(new DecisionIcons.SlotHit(r, item, 1L, null, null));
                }
                cx += stripSlotSize + 2;
            }
        });
        if (maxScroll > 0) {
            OreUiPaint.scrollbarHorizontal(canvas, x, y + height - 3, width, 3, scrollX, maxScroll, width, totalW, palette, 0.9f);
        }
    }

    private record ButtonSpec(
        Component label,
        DecisionIcons.ButtonTone tone,
        boolean selected,
        Runnable onClick,
        @Nullable OreUiRichTooltip tooltip,
        int previewOptionIndex,
        boolean isAltsToggle
    ) {
        ButtonSpec(
            Component label,
            DecisionIcons.ButtonTone tone,
            boolean selected,
            Runnable onClick,
            @Nullable OreUiRichTooltip tooltip,
            int previewOptionIndex
        ) {
            this(label, tone, selected, onClick, tooltip, previewOptionIndex, false);
        }
    }

    private ButtonSpec buildAlternativesToggleSpec() {
        return new ButtonSpec(
            CirrusLangs.Workbench.Copilot.btnAlts.get(),
            DecisionIcons.ButtonTone.neutral,
            alternativesDrawer.isOpen(),
            this::toggleAlternativesDrawer,
            buildActionTooltip(CirrusLangs.Workbench.Copilot.btnAlts.get(), CirrusLangs.Workbench.Copilot.tooltipAltsDrawer.get()),
            -1,
            true
        );
    }

    private int measureAdaptiveButtonsHeight(SceneCanvas canvas, List<ButtonSpec> specs, int maxWidth) {
        if (specs.isEmpty()) {
            return 0;
        }
        int totalNatural = 0;
        for (int i = 0; i < specs.size(); i++) {
            int extra = specs.get(i).isAltsToggle ? 11 : 0;
            totalNatural += DecisionIcons.measureButtonWidth(canvas, specs.get(i).label, 34, 6) + extra;
            if (i + 1 < specs.size()) {
                totalNatural += btnGap;
            }
        }
        if (totalNatural <= maxWidth || specs.size() == 1) {
            return btnHeight;
        }
        // Wraps cleanly onto 2 rows
        return btnHeight * 2 + btnGap;
    }

    private int renderAdaptiveButtonRows(
        SceneCanvas canvas,
        CirrusPalette palette,
        List<ButtonSpec> specs,
        int x,
        int y,
        int maxWidth,
        int mouseX,
        int mouseY
    ) {
        if (specs.isEmpty()) {
            return 0;
        }
        int[] nat = new int[specs.size()];
        int totalNat = 0;
        for (int i = 0; i < specs.size(); i++) {
            int extra = specs.get(i).isAltsToggle ? 11 : 0;
            nat[i] = DecisionIcons.measureButtonWidth(canvas, specs.get(i).label, 34, 6) + extra;
            totalNat += nat[i];
        }
        int gaps = Math.max(0, specs.size() - 1) * btnGap;
        if (totalNat + gaps <= maxWidth || specs.size() == 1) {
            renderSingleButtonRow(canvas, palette, specs, nat, 0, specs.size(), x, y, maxWidth, mouseX, mouseY);
            return btnHeight;
        }
        // Split across 2 balanced rows so NO button ever truncates!
        int split = Math.max(1, (specs.size() + 1) / 2);
        renderSingleButtonRow(canvas, palette, specs, nat, 0, split, x, y, maxWidth, mouseX, mouseY);
        renderSingleButtonRow(canvas, palette, specs, nat, split, specs.size(), x, y + btnHeight + btnGap, maxWidth, mouseX, mouseY);
        return btnHeight * 2 + btnGap;
    }

    private void renderSingleButtonRow(
        SceneCanvas canvas,
        CirrusPalette palette,
        List<ButtonSpec> specs,
        int[] nat,
        int from,
        int to,
        int x,
        int y,
        int maxWidth,
        int mouseX,
        int mouseY
    ) {
        int count = to - from;
        if (count <= 0) {
            return;
        }
        int sumNat = 0;
        for (int i = from; i < to; i++) {
            sumNat += nat[i];
        }
        int avail = Math.max(24, maxWidth - Math.max(0, count - 1) * btnGap);
        int extraPerBtn = sumNat < avail ? (avail - sumNat) / count : 0;
        int cx = x;
        for (int i = from; i < to; i++) {
            ButtonSpec spec = specs.get(i);
            int bw = i == to - 1 ? Math.max(24, x + maxWidth - cx) : nat[i] + extraPerBtn;
            Rect r = new Rect(cx, y, bw, btnHeight);
            boolean hover = r.contains(mouseX, mouseY);
            boolean pressed = isPressed(r, hover);
            if (spec.isAltsToggle) {
                OreUiPaint.oreButton(
                    canvas,
                    r.x(),
                    r.y(),
                    r.width(),
                    r.height(),
                    palette,
                    spec.selected ? OreUiPaint.ButtonTone.accent : OreUiPaint.ButtonTone.neutral,
                    pressed,
                    hover,
                    spec.selected,
                    false
                );
                int textW = canvas.font().width(spec.label);
                int groupW = textW + 10;
                int gx = r.x() + Math.max(3, (r.width() - groupW) / 2);
                int ink = spec.selected
                        ? palette.textOnAccent()
                        : OreUiPaint.buttonPrimaryTextColor(palette, hover && !pressed);
                int textY = OreUiPaint.oreButtonTextY(r.y(), r.height(), pressed || spec.selected, canvas);
                canvas.drawString(spec.label, gx, textY, ink, false);
                DecisionIcons.drawChevron(canvas, gx + textW + 3, textY + 2, alternativesDrawer.isOpen(), ink);
            } else {
                DecisionIcons.drawActionButton(canvas, r, spec.label, spec.tone, spec.selected, hover, pressed, false, palette);
            }
            if (spec.previewOptionIndex >= 0) {
                renderedOptionRects.add(r);
            }
            actionHits.add(new ActionHit(r, spec.onClick, spec.tooltip, spec.previewOptionIndex));
            cx += bw + btnGap;
        }
    }

    //endregion

    //region click handling & actions

    private boolean handleLeftClick(int lx, int ly) {
        if (scopePillRect != null && scopePillRect.contains(lx, ly)) {
            setPersistToWorld(!persistToWorld);
            return true;
        }
        if (alternativesDrawer.handleClick(
            lx,
            ly,
            prompt,
            resolvedGraph(),
            host,
            persistToWorld,
            (outTarget, altRecipe) -> answeredOptionId = "pin_alt:" + altRecipe.key().shortString()
        )) {
            return true;
        }
        if (stockInputRect != null && stockInputRect.contains(lx, ly)) {
            stockInputFocused = true;
            tagSearchFocused = false;
            if (scene() != null) scene().requestFocus(this);
            return true;
        }
        stockInputFocused = false;

        if (kind() == DecisionPromptKind.materialFamilyAnchor) {
            if (tagSearchClearRect != null && tagSearchClearRect.contains(lx, ly)) {
                tagSearchQuery = "";
                tagScrollY = 0;
                tagSearchFocused = true;
                if (scene() != null) scene().requestFocus(this);
                return true;
            }
            if (tagSearchRect != null && tagSearchRect.contains(lx, ly)) {
                tagSearchFocused = true;
                if (scene() != null) scene().requestFocus(this);
                return true;
            }
            tagSearchFocused = false;
            StackKey member = tagCandidateAt(lx, ly);
            if (member != null) {
                pickTagCandidate(member);
                return true;
            }
        } else {
            tagSearchFocused = false;
        }

        for (ClusterTileHit tile : clusterTileHits) {
            if (tile.rect.contains(lx, ly)) {
                toggleClusterMachine(tile.machineItem);
                return true;
            }
        }
        for (ActionHit hit : actionHits) {
            if (hit.rect.contains(lx, ly)) {
                hit.onClick.run();
                return true;
            }
        }
        return false;
    }

    private void confirmSingleOwnedMachine() {
        int ownIdx = findOwnOptionIndex();
        if (ownIdx >= 0 && prompt.options().get(ownIdx).raw().followUp().isPresent()) {
            choose(ownIdx);
            return;
        }
        if (prompt.primaryMachine() != null) {
            answeredOptionId = "declare_owned:" + ownedMachineCount;
            host.refine(new DeclareOwnedMachineFeedback(prompt.primaryMachine(), ownedMachineCount, persistToWorld), null);
        } else if (ownIdx >= 0) {
            choose(ownIdx);
        }
    }

    private void confirmClusterOwnedMachines() {
        List<StackKey> all = clusterMachines();
        if (checkedClusterMachines.isEmpty()) {
            return;
        }
        int ownAllIdx = findOwnOptionIndex();
        if (ownAllIdx >= 0 && checkedClusterMachines.size() == all.size()) {
            choose(ownAllIdx);
            return;
        }
        GuidanceScope scope = persistToWorld ? GuidanceScope.worldSave : GuidanceScope.session;
        List<GuidanceRule> rules = new ArrayList<>(checkedClusterMachines.size());
        for (StackKey item : checkedClusterMachines) {
            MachineEntry me = MachineEntry.fromKey(item);
            rules.add(new MachineRule("fac:" + item.displayId(), scope, RuleStrength.hardPin, me, false));
        }
        answeredOptionId = "own_cluster:" + checkedClusterMachines.size();
        host.refine(new ApplyRulesFeedback(rules, persistToWorld), null);
    }

    private void applyDeclaredStock() {
        if (prompt.primaryResource() == null) {
            return;
        }
        long amount = Math.max(0L, declaredStockAmount());
        answeredOptionId = "override_stock:" + amount;
        host.refine(new OverrideStockFeedback(prompt.primaryResource(), amount), null);
    }

    //endregion

    //region semantic helpers & domain queries

    private void initClusterSelection() {
        if (clusterSelectionInitialized) {
            return;
        }
        clusterSelectionInitialized = true;
        checkedClusterMachines.addAll(clusterMachines());
    }

    private void ensureStockInitialized() {
        if (declaredStockAmount < 0L) {
            long gather = gatherTotal();
            boolean fluid = WorkbenchFormatters.isFluid(prompt.primaryResource());
            declaredStockAmount = gather > 0L ? gather : (fluid ? 1_000L : 16L);
            stockInputText = Long.toString(declaredStockAmount);
        }
    }

    private void syncStockFromText() {
        if (stockInputText.isEmpty()) {
            declaredStockAmount = 0L;
            return;
        }
        try {
            declaredStockAmount = Math.max(0L, Long.parseLong(stockInputText));
        } catch (NumberFormatException ignored) {
            declaredStockAmount = 0L;
        }
    }

    private int estimateBodyHeight() {
        if (isRouteForkCard() && (kind() == DecisionPromptKind.routeComparison || kind() == DecisionPromptKind.sourceBoundaryChoice)) {
            int count = Math.min(3, routeFork().options().size());
            return count * 74 + Math.max(0, count - 1) * 5;
        }
        return switch (kind()) {
            case machineAvailability -> clusterMachines().size() >= 2 ? 64 : 84;
            case facilityReadiness -> 56;
            case sourceBoundaryChoice, fieldTripConfirm -> 84;
            case baseOrSupplyBoundary -> 114;
            case reusableCatalystCheck -> 84;
            case materialFamilyAnchor -> (showTagSearchBar() ? tagSearchHeight + 4 : 0)
                    + tagGridVisibleRows() * (tagSlotSize + tagSlotGap)
                    + 18;
            case suspiciousJeiVerify -> recipeTrayHeight + sectionGap + btnHeight * 2 + btnGap;
            case ruleConflictResolution -> Math.max(1, Math.min(4, activeConflictRules().size())) * (conflictRowHeight + 3) + btnHeight;
            case routeComparison -> 64;
        };
    }

    private void syncCardHeight() {
        int wanted = preferredHeight();
        if (wanted != lastSyncedHeight) {
            lastSyncedHeight = wanted;
            useStyle(heightOf(wanted));
            if (heightChangeListener != null) {
                heightChangeListener.run();
            }
        }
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
                || !opt.baseMaterialDelta().isEmpty();
    }

    private List<StackKey> clusterMachines() {
        Set<StackKey> items = new LinkedHashSet<>();
        for (ResolvedPromptOption opt : prompt.options()) {
            for (GuidanceRule rule : opt.raw().compiledRules()) {
                if (rule instanceof MachineRule mr) {
                    mr.machine().contentKey().ifPresent(items::add);
                }
            }
        }
        return List.copyOf(items);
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
            }
        }
        return List.copyOf(items);
    }

    private List<StackKey> readinessFacilityItems() {
        Set<StackKey> items = new LinkedHashSet<>();
        if (isRouteForkCard()) {
            for (RouteOptionSummary opt : routeFork().options()) {
                items.addAll(opt.unownedFacilityItems());
                if (items.isEmpty()) {
                    items.addAll(opt.allFacilityItems());
                }
            }
        }
        if (items.isEmpty()) {
            items.addAll(clusterSubjectIcons());
        }
        return List.copyOf(items);
    }

    private List<StackKey> machineIngredients() {
        StackKey mKey = prompt.primaryMachine() == null ? null : prompt.primaryMachine().contentKey().orElse(null);
        return firstProducerInputs(mKey);
    }

    private List<StackKey> catalystIngredients() {
        return firstProducerInputs(prompt.primaryResource());
    }

    private List<StackKey> firstProducerInputs(@Nullable StackKey target) {
        CompiledRecipeGraph resolved = resolvedGraph();
        if (target == null || resolved == null) {
            return List.of();
        }
        List<CompiledRecipe> producers = resolved.producersOf(target);
        if (producers.isEmpty()) {
            return List.of();
        }
        Set<StackKey> ins = new LinkedHashSet<>();
        for (InputSlot slot : producers.get(0).inputs()) {
            if (!slot.candidates().isEmpty()) {
                ins.add(slot.candidates().get(0));
            }
        }
        return List.copyOf(ins);
    }

    private List<StackKey> upstreamCutIcons(@Nullable StackKey target) {
        if (target == null) {
            return List.of();
        }
        CompiledRecipeGraph resolved = resolvedGraph();
        ProductionPlan plan = host.snapshot().selectedPlan().orElse(null);
        Set<StackKey> upstream = new LinkedHashSet<>();
        if (plan != null && resolved != null) {
            for (PlanStep step : plan.steps()) {
                if (step instanceof CraftStep craft) {
                    Optional<CompiledRecipe> rec = resolved.recipeByKey(craft.recipeKey());
                    if (rec.isPresent() && produces(rec.get(), target)) {
                        for (InputSlot slot : rec.get().inputs()) {
                            if (!slot.candidates().isEmpty()) {
                                upstream.add(slot.candidates().get(0));
                            }
                        }
                    }
                }
            }
        }
        if (upstream.isEmpty()) {
            upstream.addAll(firstProducerInputs(target));
        }
        return List.copyOf(upstream);
    }

    private static boolean produces(CompiledRecipe recipe, StackKey target) {
        for (OutputSlot out : recipe.outputs()) {
            if (out.resource().sameIdentity(target)) {
                return true;
            }
        }
        return false;
    }

    private @Nullable CompiledRecipe resolvedRecipe() {
        CompiledRecipeKey key = prompt.recipeKey();
        CompiledRecipeGraph resolved = resolvedGraph();
        if (key == null || resolved == null) {
            return null;
        }
        return resolved.recipeByKey(key).orElse(null);
    }

    private @Nullable Namespace resolvedSystemId() {
        if (prompt.systemId() != null) {
            return prompt.systemId();
        }
        if (prompt.recipeKey() != null) {
            return prompt.recipeKey().systemId();
        }
        for (ResolvedPromptOption opt : prompt.options()) {
            for (GuidanceRule rule : opt.raw().compiledRules()) {
                if (rule instanceof SystemRule sr) {
                    return sr.systemId();
                }
                if (rule instanceof RecipeRule rr) {
                    return rr.recipeKey().systemId();
                }
            }
        }
        return null;
    }

    private @Nullable StackKey primaryMachineForRoute(RouteOptionSummary opt) {
        if (!opt.unownedFacilityItems().isEmpty()) {
            return opt.unownedFacilityItems().get(0);
        }
        if (!opt.allFacilityItems().isEmpty()) {
            return opt.allFacilityItems().get(0);
        }
        CompiledRecipeGraph resolved = resolvedGraph();
        if (resolved != null) {
            Optional<CompiledRecipe> rec = resolved.recipeByKey(opt.divergenceRecipe());
            if (rec.isPresent()) {
                return DecisionIcons.primaryMachineIcon(rec.get());
            }
        }
        return null;
    }

    private List<GuidanceRule> activeConflictRules() {
        WorkbenchUiSnapshot snap = host.snapshot();
        if (snap == null || snap.result() == null) {
            return List.of();
        }
        PlanningDiagnostics diag = snap.result().diagnostics();
        ConflictDiagnosis conflict = diag == null ? null : diag.conflictDiagnosis().orElse(null);
        if (conflict == null) {
            return List.of();
        }
        List<GuidanceRule> out = new ArrayList<>();
        for (String id : conflict.minimalConflictRuleIds()) {
            for (GuidanceRule rule : snap.activeSessionRules()) {
                if (id.equals(rule.ruleId())) {
                    out.add(rule);
                    break;
                }
            }
        }
        return out;
    }

    // Semantic option matchers (works seamlessly across both ProductionPlanningService & CirrusPlanningService)
    private int findOwnOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (opt.raw().followUp().orElse(null) instanceof DeclareOwnedMachineFeedback) {
                return i;
            }
            if (id.contains("own") || id.equals("confirm_cluster")) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r instanceof MachineRule mr && mr.strength() != RuleStrength.hardBan && !mr.willingToBuildNew()) {
                    return i;
                }
            }
        }
        return -1;
    }

    private int findCraftOrAcceptOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("build") || id.contains("craft") || id.contains("world_source")) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r instanceof MachineRule mr && mr.willingToBuildNew()) {
                    return i;
                }
            }
        }
        return -1;
    }

    private int findBanOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("ban") || id.contains("reject") || id.contains("block") || id.contains("avoid") || id.contains("stay_in_base")) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r.strength() == RuleStrength.hardBan || r.strength() == RuleStrength.softPenalize) {
                    return i;
                }
            }
        }
        return -1;
    }

    private int findReadyOptionIndex() {
        int own = findOwnOptionIndex();
        if (own >= 0) {
            return own;
        }
        for (int i = 0; i < prompt.options().size(); i++) {
            String id = prompt.options().get(i).raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("enable") || id.contains("ready") || id.contains("available")) {
                return i;
            }
        }
        return prompt.options().isEmpty() ? -1 : 0;
    }

    private int findBuildChainOptionIndex(int readyIdx) {
        int craft = findCraftOrAcceptOptionIndex();
        if (craft >= 0 && craft != readyIdx) {
            return craft;
        }
        for (int i = 0; i < prompt.options().size(); i++) {
            if (i == readyIdx) {
                continue;
            }
            String id = prompt.options().get(i).raw().optionId().toLowerCase(Locale.ROOT);
            if (!id.contains("ban")) {
                return i;
            }
        }
        return -1;
    }

    private int findAllowSourceOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("confirm") || id.contains("unlock") || id.contains("accept") || id.contains("obtain")) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r instanceof ResourceRule rr && rr.treatAsFreeBaseSource()) {
                    return i;
                }
            }
        }
        return prompt.options().isEmpty() ? -1 : 0;
    }

    private int findBaseSupplyOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("base") || id.contains("free") || id.contains("supply")) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r instanceof ResourceRule rr && rr.treatAsFreeBaseSource()) {
                    return i;
                }
            }
        }
        return prompt.options().isEmpty() ? -1 : 0;
    }

    private int findKeepOptionIndex(int excludeIdx) {
        for (int i = 0; i < prompt.options().size(); i++) {
            if (i == excludeIdx) {
                continue;
            }
            String id = prompt.options().get(i).raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("keep") || id.contains("gather") || id.contains("current")) {
                return i;
            }
        }
        for (int i = 0; i < prompt.options().size(); i++) {
            if (i != excludeIdx) {
                return i;
            }
        }
        return -1;
    }

    private int findAcceptRecipeOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            String id = prompt.options().get(i).raw().optionId().toLowerCase(Locale.ROOT);
            if (id.contains("accept") || id.contains("confirm") || id.contains("trust") || id.contains("allow")) {
                return i;
            }
        }
        return prompt.options().size() > 1 ? 1 : -1;
    }

    private int findBanRecipeOptionIndex() {
        for (int i = 0; i < prompt.options().size(); i++) {
            ResolvedPromptOption opt = prompt.options().get(i);
            String id = opt.raw().optionId().toLowerCase(Locale.ROOT);
            if (id.equals("ban_recipe") || (id.contains("ban") && !id.contains("system"))) {
                return i;
            }
            for (GuidanceRule r : opt.raw().compiledRules()) {
                if (r instanceof RecipeRule && r.strength() == RuleStrength.hardBan) {
                    return i;
                }
            }
        }
        return findBanOptionIndex();
    }

    private Component scopePillLabel() {
        if (prompt.raw().defaultScope() == GuidanceScope.modpackDefault && persistToWorld) {
            return CirrusLangs.Workbench.Copilot.scopePillPack.get();
        }
        return persistToWorld
                ? CirrusLangs.Workbench.Copilot.scopePillWorld.get()
                : CirrusLangs.Workbench.Copilot.scopePillSession.get();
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
        return Component.empty();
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

    private OreUiRichTooltip buildRouteOptionTooltip(RouteOptionSummary opt) {
        RouteForkDescriptor fork = routeFork();
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(CoPilotPaint.systemDisplayName(opt.systemId()))
                .icon(fork.divergenceResource())
                .subtitle(CoPilotPaint.resourceName(fork.divergenceResource()));
        Component badge = routeOptionBadgeText(opt);
        if (!badge.getString().isEmpty()) {
            builder.badge(badge, routeOptionBadgeTone(opt));
        }
        if (!opt.unownedFacilityItems().isEmpty()) {
            StringBuilder facs = new StringBuilder();
            for (int i = 0; i < opt.unownedFacilityItems().size(); i++) {
                if (i > 0) facs.append(", ");
                facs.append(CoPilotPaint.resourceName(opt.unownedFacilityItems().get(i)).getString());
            }
            builder.keyValue(
                CirrusLangs.Workbench.Copilot.machineLabel.get(),
                Component.literal(facs.toString()),
                OreUiRichTooltip.Tone.warning
            );
        }
        for (Map.Entry<StackKey, Long> e : opt.baseMaterialDelta().entrySet()) {
            long d = e.getValue();
            builder.keyValue(
                CoPilotPaint.resourceName(e.getKey()),
                Component.literal((d > 0 ? "+" : "") + d),
                d < 0 ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.secondary
            );
        }
        builder.footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get());
        return builder.build();
    }

    private OreUiRichTooltip buildOptionTooltip(int optIndex) {
        Component label = conciseOptionLabel(optIndex);
        return OreUiRichTooltip.builder(label)
                .icon(subjectResource())
                .badge(kindLabel(), OreUiRichTooltip.Tone.accent)
                .subtitle(subjectDisplayName())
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

    private OreUiRichTooltip buildActionTooltip(Component title, Component desc) {
        return OreUiRichTooltip.builder(title)
                .icon(subjectResource())
                .text(desc, OreUiRichTooltip.Tone.secondary)
                .footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get())
                .build();
    }

    private Component headerSubjectTitle() {
        if (isRouteForkCard()) {
            return CoPilotPaint.resourceName(routeFork().divergenceResource());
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
        List<StackKey> cluster = clusterSubjectIcons();
        if (!cluster.isEmpty()) {
            return CoPilotPaint.resourceName(cluster.get(0));
        }
        RecipePreview preview = recipePreview();
        if (!preview.outputs().isEmpty()) {
            return CoPilotPaint.resourceName(preview.outputs().get(0));
        }
        Namespace sys = resolvedSystemId();
        if (sys != null) {
            return CoPilotPaint.systemDisplayName(sys);
        }
        return kindLabel();
    }

    private Component kindLabel() {
        return switch (kind()) {
            case machineAvailability -> CirrusLangs.Workbench.Copilot.promptKindMachine.get();
            case materialFamilyAnchor -> CirrusLangs.Workbench.Copilot.promptKindTag.get();
            case baseOrSupplyBoundary -> CirrusLangs.Workbench.Copilot.promptKindLeaf.get();
            case reusableCatalystCheck -> CirrusLangs.Workbench.Copilot.promptKindCatalyst.get();
            case fieldTripConfirm -> CirrusLangs.Workbench.Copilot.promptKindTrip.get();
            case suspiciousJeiVerify -> CirrusLangs.Workbench.Copilot.promptKindRecipe.get();
            case ruleConflictResolution -> CirrusLangs.Workbench.Copilot.promptKindConflict.get();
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

    private Component subtitle() {
        return Component.translatable(prompt.raw().explanationKey());
    }

    private Component conciseOptionLabel(int index) {
        if (index < 0 || index >= prompt.options().size()) {
            return CirrusLangs.Workbench.Copilot.applyOption.get();
        }
        ResolvedPromptOption option = prompt.options().get(index);
        if (option.variantResource() != null) {
            return CoPilotPaint.resourceName(option.variantResource());
        }
        return Component.translatable(option.raw().labelKey());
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
        List<StackKey> cluster = clusterSubjectIcons();
        if (!cluster.isEmpty()) {
            return cluster.get(0);
        }
        if (prompt.recipeKey() != null) {
            RecipePreview preview = recipePreview();
            if (!preview.outputs().isEmpty()) {
                return preview.outputs().get(0);
            }
        }
        return null;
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
        if (kind() != DecisionPromptKind.materialFamilyAnchor || tagGridViewportRect == null) {
            return null;
        }
        int innerX = tagGridViewportRect.x() + 3;
        int innerY = tagGridViewportRect.y() + 3;
        int innerH = Math.max(tagSlotSize, tagGridViewportRect.height() - 6);
        if (localY < innerY || localY >= innerY + innerH) {
            return null;
        }
        List<StackKey> candidates = filteredTagCandidates();
        int cols = tagGridColumns();
        for (int index = 0; index < candidates.size(); index++) {
            int col = index % cols;
            int row = index / cols;
            int sx = innerX + col * (tagSlotSize + tagSlotGap);
            int sy = innerY + row * (tagSlotSize + tagSlotGap) - tagScrollY;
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

    //endregion
}
