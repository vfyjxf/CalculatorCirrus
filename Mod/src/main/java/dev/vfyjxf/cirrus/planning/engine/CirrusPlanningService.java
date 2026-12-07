package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.ScoreBreakdown;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ConflictDiagnosis;
import dev.vfyjxf.cirrus.api.planning.human.CycleBreakRule;
import dev.vfyjxf.cirrus.api.planning.human.DecisionOption;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.QuestionKey;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RejectStepFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor.RouteOptionSummary;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.human.VoIEstimate;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.RegimeSignature;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningService;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.human.LayeredHumanGuidanceStore;
import dev.vfyjxf.cirrus.planning.engine.DecisionFork.DecisionWriteback;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ResolvedChannelBinding;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SlotBindingSpec;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SteadyCycleLoopStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.ChannelCycleConflict;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.InfeasibleReason;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.NeedsDecision;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PlanMetrics;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedCompiledGraphView;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ContainerChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.SeedChannel;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfileStore;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Clean {@link PlanningService} implementation backed exclusively by the Layer 1
 * {@link PurifiedRecipeGraph}, Layer 2 {@link WorldPlanningProfileStore}, and zero-recursion
 * {@link CirrusPlanningEngine}.
 */
public final class CirrusPlanningService implements PlanningService {

    private final PurifiedRecipeGraph purifiedGraph;
    private final CompiledRecipeGraph compiledView;
    private final WorldPlanningProfileStore profileStore;
    private final HumanGuidanceStore guidanceStore;
    private final @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener;

    public CirrusPlanningService(PurifiedRecipeGraph purifiedGraph) {
        this(
            purifiedGraph,
            PurifiedCompiledGraphView.of(purifiedGraph),
            WorldPlanningProfileStore.createDetached(),
            new LayeredHumanGuidanceStore(),
            null
        );
    }

    public CirrusPlanningService(
        PurifiedRecipeGraph purifiedGraph,
        CompiledRecipeGraph compiledView,
        WorldPlanningProfileStore profileStore,
        @Nullable HumanGuidanceStore guidanceStore,
        @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener
    ) {
        this.purifiedGraph = Objects.requireNonNull(purifiedGraph, "purifiedGraph");
        this.compiledView = Objects.requireNonNull(compiledView, "compiledView");
        this.profileStore = Objects.requireNonNull(profileStore, "profileStore");
        this.guidanceStore = guidanceStore == null ? new LayeredHumanGuidanceStore() : guidanceStore;
        this.machinePersistenceListener = machinePersistenceListener;
    }

    /**
     * Lifts any custom or test {@link CompiledRecipeGraph} into a {@link PurifiedRecipeGraph}-backed
     * {@link CirrusPlanningService}.
     */
    public static CirrusPlanningService fromCompiledGraph(
        CompiledRecipeGraph graph,
        @Nullable WorldPlanningProfileStore profileStore,
        @Nullable HumanGuidanceStore guidanceStore,
        @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener
    ) {
        Objects.requireNonNull(graph, "graph");
        PurifiedRecipeGraph purified;
        if (graph instanceof PurifiedCompiledGraphView view) {
            purified = view.purifiedGraph();
        } else {
            RawRecipeGraph layer0 = liftCompiledGraphToRawGraph(graph);
            purified = RecipeGraphPurifier.defaults().run(layer0);
        }
        return new CirrusPlanningService(
            purified,
            graph,
            profileStore != null ? profileStore : WorldPlanningProfileStore.createDetached(),
            guidanceStore != null ? guidanceStore : new LayeredHumanGuidanceStore(),
            machinePersistenceListener
        );
    }

    public PurifiedRecipeGraph purifiedGraph() {
        return purifiedGraph;
    }

    public CompiledRecipeGraph compiledView() {
        return compiledView;
    }

    public WorldPlanningProfileStore profileStore() {
        return profileStore;
    }

    @Override
    public PlanningResult planOnce(PlanningRequest request) {
        Objects.requireNonNull(request, "request");
        return evaluate(request, null, Map.of(), Set.of(), null).result;
    }

    @Override
    public PlanningSession openSession(PlanningRequest initialRequest) {
        Objects.requireNonNull(initialRequest, "initialRequest");
        return new Session(initialRequest);
    }

    private record EvalOutput(
        PlanningResult result,
        Map<String, DecisionFork> forksByPromptId,
        Map<String, Map<String, DecisionWriteback>> writebacksByPromptAndOption
    ) {}

    private EvalOutput evaluate(
        PlanningRequest request,
        @Nullable WorldPlanningProfile sessionProfileOverride,
        Map<ComponentStackKey, Long> stockOverrides,
        Set<CompiledRecipeKey> extraSessionBans,
        @Nullable Set<String> dismissedPromptIds
    ) {
        WorldPlanningProfile baseProfile = sessionProfileOverride != null
                ? sessionProfileOverride
                : profileStore.activeProfile();
        WorldPlanningProfile effectiveProfile = mergeRequestContextIntoProfile(baseProfile, request);
        StrategyConfig effectiveStrategy = deriveStrategy(effectiveProfile.strategy(), request);
        PlanningInventoryView inventory = buildInventory(request.context().inventory(), stockOverrides);

        PlanningQuery.Builder qb = PlanningQuery.builder()
                .allowInteractivePause(request.budget().maxDecisionPrompts() > 0)
                .strategyOverride(effectiveStrategy);
        for (TargetDemand td : request.targets()) {
            qb.target(td.resource(), td.amount());
        }
        for (CompiledRecipeKey banned : extraSessionBans) {
            qb.banRecipeForSession(banned);
        }
        PlanningQuery query = qb.build();

        PurifiedRecipeGraph effectiveGraph = bindLivePredicatesIfNeeded(purifiedGraph, inventory);
        ResolvedWorldView world = ResolvedWorldView.resolve(effectiveGraph, effectiveProfile, inventory, effectiveStrategy);
        PlanOutcome outcome = CirrusPlanningEngine.instance().plan(world, query);

        Map<String, DecisionFork> forksByPrompt = new LinkedHashMap<>();
        Map<String, Map<String, DecisionWriteback>> writebacksByPrompt = new LinkedHashMap<>();
        PlanningResult projected = projectOutcome(
            outcome,
            world,
            request,
            effectiveStrategy,
            forksByPrompt,
            writebacksByPrompt,
            dismissedPromptIds != null ? dismissedPromptIds : Set.of()
        );

        PlanningTraceRecorder.record(compiledView, effectiveGraph, request, outcome, projected, world, inventory);
        return new EvalOutput(projected, forksByPrompt, writebacksByPrompt);
    }

    private WorldPlanningProfile mergeRequestContextIntoProfile(
        WorldPlanningProfile base,
        PlanningRequest request
    ) {
        WorldPlanningProfile.Builder b = base.toBuilder();

        for (OwnedMachineGroup owned : request.context().facilities().ownedMachines()) {
            int count = Math.max(1, owned.count());
            b.ownMachineCapability(owned.capability(), count);
            b.ownMachine(owned.machine(), count);
        }

        for (ComponentStackKey baseRes : request.context().baseBoundary().contracts().keySet()) {
            b.promoteBaseSource(baseRes);
        }
        for (ComponentStackKey baseRes : request.context().baseBoundary().certifiedNaturalResources()) {
            b.promoteBaseSource(baseRes);
        }
        for (ComponentStackKey forceExpand : request.context().baseBoundary().forceExpandResources()) {
            b.demoteBaseSource(forceExpand);
        }

        List<GuidanceRule> allRules = new ArrayList<>();
        allRules.addAll(guidanceStore.snapshotMergedView(List.of(), List.of()).allRules());
        allRules.addAll(request.context().guidance().allRules());
        applyGuidanceRulesToProfile(b, allRules);

        return b.build();
    }

    private static void applyGuidanceRulesToProfile(
        WorldPlanningProfile.Builder b,
        List<GuidanceRule> rules
    ) {
        for (GuidanceRule rule : rules) {
            if (rule instanceof RecipeRule rr) {
                if (rr.strength() == RuleStrength.hardBan) {
                    b.banRecipe(rr.recipeKey());
                } else if (rr.strength() == RuleStrength.hardPin || rr.strength() == RuleStrength.softPrefer) {
                    b.pinRecipe(rr.recipeKey());
                }
            } else if (rule instanceof SystemRule sr) {
                if (sr.optInEnabled()) {
                    b.optInExoticSystem(sr.systemId());
                }
                if (sr.strength() == RuleStrength.hardBan) {
                    b.banSystem(sr.systemId());
                } else if (sr.strength() == RuleStrength.hardPin || sr.strength() == RuleStrength.softPrefer) {
                    b.preferSystem(sr.systemId());
                }
            } else if (rule instanceof ResourceRule resRule) {
                if (resRule.treatAsFreeBaseSource()) {
                    b.promoteBaseSource(resRule.resource());
                } else if (resRule.strength() == RuleStrength.hardBan) {
                    b.demoteBaseSource(resRule.resource());
                }
            } else if (rule instanceof TagDefaultRule tdr) {
                b.preferTagMember(tdr.tag(), tdr.preferredMember());
            } else if (rule instanceof MachineRule mr) {
                if (mr.strength() == RuleStrength.softPrefer || mr.strength() == RuleStrength.hardPin) {
                    b.ownMachine(mr.machine(), 1);
                }
            } else if (rule instanceof CycleBreakRule cbr && cbr.strength() == RuleStrength.hardBan) {
                b.banRecipe(cbr.bannedSourceRecipe());
            }
        }
    }

    private static StrategyConfig deriveStrategy(StrategyConfig profileStrategy, PlanningRequest request) {
        StrategyConfig reqStrategy = request.profile().strategy();
        long softMs = Math.max(100L, request.budget().softTimeLimit().toMillis());
        return reqStrategy.toBuilder()
                .allowBuildNewChannels(request.profile().maxMachineRecursionDepth() > 0 && reqStrategy.allowBuildNewChannels())
                .softTimeLimitMs(Math.max(reqStrategy.softTimeLimitMs(), softMs))
                .build();
    }

    private static PlanningInventoryView buildInventory(
        InventorySnapshot snapshot,
        Map<ComponentStackKey, Long> stockOverrides
    ) {
        PlanningInventoryView base = PlanningInventoryView.fromInventorySnapshot(snapshot);
        if (stockOverrides.isEmpty()) {
            return base;
        }
        PlanningInventoryView.Builder b = PlanningInventoryView.builder();
        Map<ComponentStackKey, Long> merged = new LinkedHashMap<>(base.exactEntries());
        for (Map.Entry<ComponentStackKey, Long> e : stockOverrides.entrySet()) {
            long amt = e.getValue();
            if (amt <= 0L) {
                merged.remove(e.getKey());
            } else {
                merged.put(e.getKey(), amt);
            }
        }
        for (Map.Entry<ComponentStackKey, Long> e : merged.entrySet()) {
            if (e.getValue() > 0L) {
                b.add(e.getKey(), e.getValue());
            }
        }
        return b.build();
    }

    PlanningResult projectOutcome(
        PlanOutcome outcome,
        ResolvedWorldView world,
        PlanningRequest request,
        StrategyConfig strategy,
        Map<String, DecisionFork> forksByPrompt,
        Map<String, Map<String, DecisionWriteback>> writebacksByPrompt,
        Set<String> dismissedPromptIds
    ) {
        PlanMetrics m = outcome.metrics();
        long elapsedMs = Math.max(0L, m.totalMicros() / 1_000L);
        Map<ComponentStackKey, Long> requestedTargets = new LinkedHashMap<>(request.targets().size() * 2);
        for (TargetDemand td : request.targets()) {
            requestedTargets.merge(td.resource(), td.amount(), Long::sum);
        }

        if (outcome instanceof Solved solved) {
            ProductionPlan plan = projectExecutionGraph(
                world,
                solved.plan(),
                requestedTargets,
                m,
                request.profile().profileId(),
                false,
                List.of()
            );
            if (!plan.certificate().valid()) {
                return buildVerificationFailedResult(plan.certificate(), request, elapsedMs, m);
            }
            List<DecisionPrompt> prompts = projectForks(
                solved.highlightedForks(),
                forksByPrompt,
                writebacksByPrompt,
                dismissedPromptIds,
                request.budget().maxDecisionPrompts()
            );
            PlanningDiagnostics diag = new PlanningDiagnostics(
                elapsedMs,
                m.coneResources(),
                m.coneBranches(),
                prompts.size(),
                0,
                false,
                Optional.empty()
            );
            return new PlanningResult(PlanningStatus.feasible, List.of(plan), prompts, diag);
        }

        if (outcome instanceof NeedsDecision needs) {
            List<DecisionFork> rawForks = needs.allForks().isEmpty()
                    ? List.of(needs.primaryFork())
                    : needs.allForks();
            List<DecisionPrompt> prompts = projectForks(
                rawForks,
                forksByPrompt,
                writebacksByPrompt,
                dismissedPromptIds,
                Math.max(1, request.budget().maxDecisionPrompts())
            );
            List<ProductionPlan> previews = new ArrayList<>(1);
            if (needs.bestSoFarPreview().isPresent()) {
                Solved preview = needs.bestSoFarPreview().get();
                boolean executableFallback = prompts.isEmpty();
                ProductionPlan projected = projectExecutionGraph(
                    world,
                    preview.plan(),
                    requestedTargets,
                    preview.metrics(),
                    request.profile().profileId(),
                    !executableFallback,
                    List.of("cirrus.planning.pause." + needs.reason().name())
                );
                if (executableFallback) {
                    if (!projected.certificate().valid()) {
                        return buildVerificationFailedResult(projected.certificate(), request, elapsedMs, m);
                    }
                    PlanningDiagnostics diag = new PlanningDiagnostics(
                        elapsedMs,
                        m.coneResources(),
                        m.coneBranches(),
                        0,
                        0,
                        needs.reason() == PlanOutcome.PauseReason.softTimeLimitExceeded,
                        Optional.empty()
                    );
                    return new PlanningResult(PlanningStatus.feasible, List.of(projected), List.of(), diag);
                }
                if (projected.certificate().valid()) {
                    previews.add(projected);
                }
            }
            PlanningDiagnostics diag = new PlanningDiagnostics(
                elapsedMs,
                m.coneResources(),
                m.coneBranches(),
                prompts.size(),
                0,
                needs.reason() == PlanOutcome.PauseReason.softTimeLimitExceeded,
                Optional.empty()
            );
            if (needs.reason() == PlanOutcome.PauseReason.unreachableSourceBlocker) {
                if (!prompts.isEmpty()) {
                    return new PlanningResult(PlanningStatus.conditional, List.of(), previews, prompts, diag);
                }
                // User dismissed all unreachable-source prompts: fall back to clean provenInfeasible.
                PlanningStatus infStatus = !strategy.allowBuildNewChannels()
                        ? PlanningStatus.infeasibleByHumanRules
                        : PlanningStatus.provenInfeasible;
                ConflictDiagnosis dismissedDiag = new ConflictDiagnosis(
                    needs.primaryFork().forkResource(),
                    List.of("blocker:" + needs.primaryFork().forkResource().displayId()),
                    "cirrus.planning.prompt.unreachable_resource.desc"
                );
                PlanningDiagnostics infDiagnostics = new PlanningDiagnostics(
                    elapsedMs,
                    m.coneResources(),
                    m.coneBranches(),
                    0,
                    0,
                    false,
                    Optional.of(dismissedDiag)
                );
                return new PlanningResult(infStatus, List.of(), List.of(), infDiagnostics);
            }
            PlanningStatus status = previews.isEmpty() ? PlanningStatus.noPlanWithinBudget : PlanningStatus.conditional;
            return new PlanningResult(status, List.of(), previews, prompts, diag);
        }

        Infeasible inf = (Infeasible) outcome;
        Map<ComponentStackKey, String> unmet = new LinkedHashMap<>();
        String reasonTag = inf.reason().name();
        for (ComponentStackKey target : inf.unmetTargets()) {
            unmet.put(target, reasonTag);
        }
        Optional<ConflictDiagnosis> conflict = buildConflictDiagnosis(inf, request);
        PlanningDiagnostics diag = new PlanningDiagnostics(
            elapsedMs,
            m.coneResources(),
            m.coneBranches(),
            0,
            0,
            inf.reason() == InfeasibleReason.budgetExceeded,
            conflict,
            unmet
        );
        PlanningStatus status = inf.reason() == InfeasibleReason.budgetExceeded
                ? PlanningStatus.noPlanWithinBudget
                : (inf.reason() == InfeasibleReason.buildingDisallowed
                        ? PlanningStatus.infeasibleByHumanRules
                        : PlanningStatus.provenInfeasible);
        return new PlanningResult(status, List.of(), List.of(), diag);
    }

    private static PlanningResult buildVerificationFailedResult(
        VerificationCertificate cert,
        PlanningRequest request,
        long elapsedMs,
        PlanMetrics m
    ) {
        ComponentStackKey blocked = request.targets().get(0).resource();
        List<String> ids = new ArrayList<>(Math.max(1, cert.violations().size()));
        for (String v : cert.violations()) {
            ids.add("verification:" + v);
        }
        if (ids.isEmpty()) {
            ids.add("verification:certificate_invalid");
        }
        Map<ComponentStackKey, String> unmet = new LinkedHashMap<>();
        for (TargetDemand td : request.targets()) {
            unmet.put(td.resource(), "verificationFailed");
        }
        ConflictDiagnosis conflict = new ConflictDiagnosis(
            blocked,
            ids,
            "cirrus.planning.conflict.verification_failed"
        );
        PlanningDiagnostics diag = new PlanningDiagnostics(
            elapsedMs,
            m.coneResources(),
            m.coneBranches(),
            0,
            0,
            false,
            Optional.of(conflict),
            unmet
        );
        return new PlanningResult(PlanningStatus.provenInfeasible, List.of(), List.of(), diag);
    }

    private static Optional<ConflictDiagnosis> buildConflictDiagnosis(Infeasible inf, PlanningRequest request) {
        ComponentStackKey blocked = !inf.unmetTargets().isEmpty()
                ? inf.unmetTargets().iterator().next()
                : request.targets().get(0).resource();
        List<String> ids = new ArrayList<>();
        for (ChannelCycleConflict cc : inf.cycleConflicts()) {
            ids.add("cycle:" + cc.channelItem().displayId());
        }
        for (ChannelKey mk : inf.missingUnbuildableChannels()) {
            ids.add("channel:" + mk);
        }
        for (String violation : inf.verificationViolations()) {
            ids.add("verification:" + violation);
        }
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String suggestion = inf.reason() == InfeasibleReason.buildingDisallowed
                ? "cirrus.planning.conflict.allow_build_channels"
                : (!inf.verificationViolations().isEmpty()
                        ? "cirrus.planning.conflict.verification_failed"
                        : "cirrus.planning.conflict.channel_bootstrap_cycle");
        return Optional.of(new ConflictDiagnosis(blocked, ids, suggestion));
    }

    ProductionPlan projectExecutionGraph(
        ResolvedWorldView world,
        ExecutionGraph exec,
        Map<ComponentStackKey, Long> requestedTargets,
        PlanMetrics metrics,
        String strategyLabelKey,
        boolean conditionalDraft,
        List<String> missingEvidenceKeys
    ) {
        List<PlanStep> planSteps = new ArrayList<>(exec.steps().size());
        Map<ComponentStackKey, String> producerStepByRes = new HashMap<>();
        Map<ChannelKey, String> provisionStepByChannel = new HashMap<>();
        Map<MachineEntry, Integer> machinesToProvision = new LinkedHashMap<>();
        Set<ComponentStackKey> catalystsRequired = new LinkedHashSet<>();

        double totalWaitSec = 0.0;
        double totalSetupCap = 0.0;
        double totalMatCost = 0.0;
        double totalSteps = 0.0;

        for (ScheduledStep step : exec.steps()) {
            String stepId = "s" + step.stepIndex();
            if (step instanceof AcquireBaseStep acq) {
                double mat = (double) acq.amount();
                totalMatCost += mat;
                CostVector cv = new CostVector(0.0, 0.0, 0.0, 0.0, mat, 0.1);
                planSteps.add(new AcquireStep(stepId, List.of(), acq.resource(), acq.amount(), AcquisitionKind.baseSupply, cv));
                producerStepByRes.put(acq.resource(), stepId);
            } else if (step instanceof ConsumeStockStep cs) {
                CostVector cv = CostVector.zero;
                planSteps.add(new AcquireStep(stepId, List.of(), cs.resource(), cs.amount(), AcquisitionKind.baseSupply, cv));
                producerStepByRes.put(cs.resource(), stepId);
            } else if (step instanceof StockOverlayStep ov) {
                List<String> deps = collectResourceDeps(ov.consumedInputs().keySet(), producerStepByRes);
                Map<Integer, SlotBinding> bindings = projectSlotBindings(ov.slotBindings(), ov.consumedInputs());
                CostVector cv = new CostVector(0.25, 0.0, 0.0, 0.0, 0.0, 0.5);
                totalSteps += 0.5;
                planSteps.add(new ConvertStep(stepId, deps, ov.recipeKey(), ov.batches(), bindings, cv));
                for (ComponentStackKey out : ov.producedOutputs().keySet()) {
                    producerStepByRes.put(out, stepId);
                }
            } else if (step instanceof CraftBatchStep cb) {
                List<String> deps = new ArrayList<>(collectResourceDeps(cb.consumedInputs().keySet(), producerStepByRes));
                CraftStep projectedCraft = projectCraftBatchStep(
                    world,
                    stepId,
                    deps,
                    cb,
                    provisionStepByChannel,
                    catalystsRequired
                );
                totalWaitSec += projectedCraft.stepCost().passiveWaitSeconds();
                totalSteps += 1.0;
                planSteps.add(projectedCraft);
                for (ComponentStackKey out : cb.producedOutputs().keySet()) {
                    producerStepByRes.put(out, stepId);
                }
                for (ComponentStackKey carrier : cb.carrierReturnByproducts().keySet()) {
                    producerStepByRes.put(carrier, stepId);
                }
            } else if (step instanceof SteadyCycleLoopStep loop) {
                List<String> deps = new ArrayList<>();
                for (String dep : collectResourceDeps(loop.workingSeedAmounts().keySet(), producerStepByRes)) {
                    if (!deps.contains(dep)) {
                        deps.add(dep);
                    }
                }
                for (String dep : collectResourceDeps(loop.externalConsumedInputsPerIteration().keySet(), producerStepByRes)) {
                    if (!deps.contains(dep)) {
                        deps.add(dep);
                    }
                }
                List<CraftStep> templateSteps = new ArrayList<>(loop.singleIterationTemplate().size());
                double iterWaitSec = 0.0;
                for (int ti = 0; ti < loop.singleIterationTemplate().size(); ti++) {
                    CraftBatchStep ts = loop.singleIterationTemplate().get(ti);
                    for (ReusableChannel ch : ts.requiredChannels()) {
                        String provDep = provisionStepByChannel.get(ch.key());
                        if (provDep != null && !deps.contains(provDep)) {
                            deps.add(provDep);
                        }
                    }
                    CraftStep tmpl = projectCraftBatchStep(
                        world,
                        stepId + "_t" + ti,
                        List.of(),
                        ts,
                        provisionStepByChannel,
                        catalystsRequired
                    );
                    iterWaitSec += tmpl.stepCost().passiveWaitSeconds();
                    templateSteps.add(tmpl);
                }
                Map<ComponentStackKey, Long> netDelta = new LinkedHashMap<>();
                for (Map.Entry<ComponentStackKey, Long> e : loop.externalConsumedInputsPerIteration().entrySet()) {
                    netDelta.merge(e.getKey(), -e.getValue(), Long::sum);
                }
                for (Map.Entry<ComponentStackKey, Long> e : loop.externalProducedOutputsPerIteration().entrySet()) {
                    netDelta.merge(e.getKey(), e.getValue(), Long::sum);
                }
                for (Map.Entry<ComponentStackKey, Long> e : loop.carrierReturnByproductsPerIteration().entrySet()) {
                    netDelta.merge(e.getKey(), e.getValue(), Long::sum);
                }
                String macroId = "cirrus_cycle:"
                        + loop.singleIterationTemplate().get(0).recipeKey()
                        + ":" + loop.singleIterationTemplate().size();
                double loopWait = iterWaitSec * (double) loop.iterations();
                totalWaitSec += loopWait;
                totalSteps += 1.0;
                CostVector cv = new CostVector(0.5, 0.0, loopWait, 0.0, 0.0, 1.0);
                planSteps.add(
                    new CycleLoopStep(
                        stepId,
                        deps,
                        new CompiledCycleMacroKey(macroId),
                        loop.iterations(),
                        loop.workingSeedAmounts(),
                        templateSteps,
                        netDelta,
                        cv
                    )
                );
                for (ComponentStackKey out : loop.externalProducedOutputsPerIteration().keySet()) {
                    producerStepByRes.put(out, stepId);
                }
                for (ComponentStackKey carrier : loop.carrierReturnByproductsPerIteration().keySet()) {
                    producerStepByRes.put(carrier, stepId);
                }
            } else if (step instanceof ProvisionChannelStep prov) {
                List<String> deps = collectResourceDeps(Set.of(prov.itemConsumed()), producerStepByRes);
                List<ReusableChannel> allUnlocked = new ArrayList<>(1 + prov.additionalUnlockedChannels().size());
                allUnlocked.add(prov.channel());
                allUnlocked.addAll(prov.additionalUnlockedChannels());

                List<MachineChannel> machineChannels = new ArrayList<>(2);
                boolean hasNonMachineChannel = false;
                for (ReusableChannel ch : allUnlocked) {
                    if (ch instanceof MachineChannel mc) {
                        machineChannels.add(mc);
                    } else {
                        hasNonMachineChannel = true;
                    }
                }

                if (!machineChannels.isEmpty()) {
                    MachineChannel primaryMc = machineChannels.get(0);
                    MachineEntry machine = resolveMachineEntry(primaryMc, prov.itemConsumed());
                    int count = (int) Math.min(Integer.MAX_VALUE, prov.count());
                    machinesToProvision.merge(machine, count, Integer::sum);
                    double cap = 10.0 * count;
                    totalSetupCap += cap;
                    CostVector cv = new CostVector(1.0, 0.0, 0.0, cap, 0.0, 1.0);
                    planSteps.add(
                        new ProvisionMachineStep(
                            stepId,
                            deps,
                            machine,
                            Optional.of(primaryMc.capability()),
                            count,
                            !deps.isEmpty(),
                            cv
                        )
                    );
                    for (ReusableChannel ch : allUnlocked) {
                        provisionStepByChannel.put(ch.key(), stepId);
                    }
                    if (hasNonMachineChannel) {
                        catalystsRequired.add(prov.itemConsumed());
                    }
                } else {
                    catalystsRequired.add(prov.itemConsumed());
                    String itemDep = producerStepByRes.get(prov.itemConsumed());
                    if (itemDep != null) {
                        for (ReusableChannel ch : allUnlocked) {
                            provisionStepByChannel.put(ch.key(), itemDep);
                        }
                    }
                }
            }
        }

        // Map surplus byproducts back to producing step IDs.
        List<ByproductEntry> byproducts = new ArrayList<>(exec.totalSurplusByproducts().size());
        for (Map.Entry<ComponentStackKey, Long> e : exec.totalSurplusByproducts().entrySet()) {
            if (e.getValue() > 0L) {
                String srcStep = producerStepByRes.getOrDefault(e.getKey(), "s0");
                byproducts.add(new ByproductEntry(e.getKey(), e.getValue(), srcStep));
            }
        }

        PreparationSummary prep = new PreparationSummary(
            new StockLedger(exec.totalStockConsumed()),
            new StockLedger(exec.totalBaseAcquisitions()),
            machinesToProvision,
            List.of(),
            List.copyOf(catalystsRequired)
        );
        CostVector totalCost = new CostVector(
            totalSteps * 0.5,
            0.0,
            totalWaitSec,
            totalSetupCap,
            totalMatCost,
            totalSteps
        );
        String planId = deterministicPlanId(strategyLabelKey, conditionalDraft, exec.steps());
        VerificationCertificate certificate = PlanVerifier.verifyProjectedPlan(
            world,
            exec,
            planSteps,
            requestedTargets
        );
        return new ProductionPlan(
            planId,
            strategyLabelKey,
            planSteps,
            prep,
            byproducts,
            totalCost,
            certificate,
            ScoreBreakdown.empty,
            RegimeSignature.baseline,
            conditionalDraft,
            missingEvidenceKeys
        );
    }

    private static String deterministicPlanId(
        String strategyLabelKey,
        boolean conditionalDraft,
        List<ScheduledStep> steps
    ) {
        long hash = 0xcbf29ce484222325L;
        hash = fnvMix(hash, strategyLabelKey);
        hash = fnvMix(hash, conditionalDraft ? "draft" : "final");
        for (ScheduledStep s : steps) {
            hash = fnvMix(hash, s.getClass().getSimpleName());
            hash = fnvMix(hash, Integer.toString(s.stepIndex()));
            if (s instanceof AcquireBaseStep a) {
                hash = fnvMix(hash, a.resource().canonicalKey());
                hash = fnvMix(hash, Long.toString(a.amount()));
            } else if (s instanceof ConsumeStockStep c) {
                hash = fnvMix(hash, c.resource().canonicalKey());
                hash = fnvMix(hash, Long.toString(c.amount()));
            } else if (s instanceof CraftBatchStep cb) {
                hash = fnvMix(hash, cb.recipeKey().toString());
                hash = fnvMix(hash, Long.toString(cb.batches()));
            } else if (s instanceof SteadyCycleLoopStep loop) {
                hash = fnvMix(hash, Long.toString(loop.iterations()));
                for (CraftBatchStep ts : loop.singleIterationTemplate()) {
                    hash = fnvMix(hash, ts.recipeKey().toString());
                    hash = fnvMix(hash, Long.toString(ts.batches()));
                }
            } else if (s instanceof StockOverlayStep ov) {
                hash = fnvMix(hash, ov.recipeKey().toString());
                hash = fnvMix(hash, Long.toString(ov.batches()));
            } else if (s instanceof ProvisionChannelStep pc) {
                hash = fnvMix(hash, pc.channel().key().toString());
                hash = fnvMix(hash, pc.itemConsumed().canonicalKey());
                hash = fnvMix(hash, Long.toString(pc.count()));
            }
        }
        return "plan-" + Long.toHexString(hash);
    }

    private static long fnvMix(long hash, String s) {
        long h = hash;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= 0xffL;
        return h * 0x100000001b3L;
    }

    private static Map<Integer, SlotBinding> projectSlotBindings(
        List<SlotBindingSpec> scheduledBindings,
        Map<ComponentStackKey, Long> consumedInputs
    ) {
        Map<Integer, SlotBinding> out = new LinkedHashMap<>();
        if (!scheduledBindings.isEmpty()) {
            for (SlotBindingSpec spec : scheduledBindings) {
                out.put(spec.slotIndex(), new SlotBinding(spec.chosenResource(), spec.candidates()));
            }
            return out;
        }
        int idx = 0;
        for (ComponentStackKey key : consumedInputs.keySet()) {
            out.put(idx++, new SlotBinding(key, List.of(key)));
        }
        return out;
    }

    private static List<String> collectResourceDeps(
        Set<ComponentStackKey> resources,
        Map<ComponentStackKey, String> producerStepByRes
    ) {
        List<String> deps = new ArrayList<>(resources.size());
        for (ComponentStackKey res : resources) {
            String dep = producerStepByRes.get(res);
            if (dep != null && !deps.contains(dep)) {
                deps.add(dep);
            }
        }
        return deps;
    }

    private static CraftStep projectCraftBatchStep(
        ResolvedWorldView world,
        String stepId,
        List<String> deps,
        CraftBatchStep cb,
        Map<ChannelKey, String> provisionStepByChannel,
        Set<ComponentStackKey> catalystsRequired
    ) {
        List<String> stepDeps = new ArrayList<>(deps);
        Optional<MachineEntry> chosenMachine = Optional.empty();
        Map<Integer, ComponentStackKey> catalystBindings = new LinkedHashMap<>();
        int catIdx = 0;

        if (!cb.channelBindings().isEmpty()) {
            for (ResolvedChannelBinding binding : cb.channelBindings()) {
                ReusableChannel ch = binding.channel();
                String provDep = provisionStepByChannel.get(ch.key());
                if (provDep != null && !stepDeps.contains(provDep)) {
                    stepDeps.add(provDep);
                }
                if (ch instanceof MachineChannel) {
                    if (chosenMachine.isEmpty() && binding.boundMachine().isPresent()) {
                        chosenMachine = binding.boundMachine();
                    }
                } else if (binding.boundItem().isPresent()) {
                    ComponentStackKey bound = binding.boundItem().get();
                    catalystBindings.put(catIdx++, bound);
                    catalystsRequired.add(bound);
                }
            }
        } else {
            for (ReusableChannel ch : cb.requiredChannels()) {
                String provDep = provisionStepByChannel.get(ch.key());
                if (provDep != null && !stepDeps.contains(provDep)) {
                    stepDeps.add(provDep);
                }
                Optional<ResolvedWorldView.OwnedChannelBinding> ownedOpt = world.ownedChannelBinding(ch.key());
                if (ch instanceof MachineChannel mc && chosenMachine.isEmpty()) {
                    if (ownedOpt.isPresent() && ownedOpt.get().matchedMachine().isPresent()) {
                        chosenMachine = ownedOpt.get().matchedMachine();
                    } else if (!mc.compatibleMachines().isEmpty()) {
                        chosenMachine = Optional.of(mc.compatibleMachines().get(0));
                    }
                } else if (ch instanceof CatalystChannel cc) {
                    ComponentStackKey cat = ownedOpt.flatMap(ResolvedWorldView.OwnedChannelBinding::matchedItem)
                            .orElse(!cc.candidates().isEmpty() ? cc.candidates().get(0) : null);
                    if (cat != null) {
                        catalystBindings.put(catIdx++, cat);
                        catalystsRequired.add(cat);
                    }
                } else if (ch instanceof ContainerChannel cont) {
                    ComponentStackKey cItem = ownedOpt.flatMap(ResolvedWorldView.OwnedChannelBinding::matchedItem)
                            .orElse(cont.container());
                    catalystBindings.put(catIdx++, cItem);
                    catalystsRequired.add(cItem);
                } else if (ch instanceof SeedChannel seed) {
                    ComponentStackKey sItem = ownedOpt.flatMap(ResolvedWorldView.OwnedChannelBinding::matchedItem)
                            .orElse(seed.seed());
                    catalystBindings.put(catIdx++, sItem);
                    catalystsRequired.add(sItem);
                }
            }
        }

        Map<Integer, SlotBinding> bindings = projectSlotBindings(cb.slotBindings(), cb.consumedInputs());
        double waitSec = cb.durationTicksPerBatch() > 0L
                ? (cb.durationTicksPerBatch() * (double) cb.batches()) / 20.0
                : 0.0;
        CostVector cv = new CostVector(0.5, 0.0, waitSec, 0.0, 0.0, 1.0);
        return new CraftStep(
            stepId,
            stepDeps,
            cb.recipeKey(),
            cb.batches(),
            chosenMachine,
            false,
            bindings,
            catalystBindings,
            cv
        );
    }

    private static MachineEntry resolveMachineEntry(MachineChannel mc, ComponentStackKey itemBuilt) {
        for (MachineEntry m : mc.compatibleMachines()) {
            if (m.contentKey().map(itemBuilt::equals).orElse(false)) {
                return m;
            }
        }
        if (itemBuilt.hasComponents()) {
            ComponentStackKey bare = itemBuilt.withoutComponents();
            for (MachineEntry m : mc.compatibleMachines()) {
                if (m.contentKey().map(bare::equals).orElse(false)) {
                    return m;
                }
            }
        }
        return mc.compatibleMachines().isEmpty()
                ? MachineEntry.fromKey(itemBuilt)
                : mc.compatibleMachines().get(0);
    }

    private List<DecisionPrompt> projectForks(
        List<DecisionFork> forks,
        Map<String, DecisionFork> forksByPrompt,
        Map<String, Map<String, DecisionWriteback>> writebacksByPrompt,
        Set<String> dismissedPromptIds,
        int maxPrompts
    ) {
        if (forks.isEmpty() || maxPrompts <= 0) {
            return List.of();
        }
        List<DecisionPrompt> out = new ArrayList<>(Math.min(forks.size(), maxPrompts));
        int idx = 0;
        for (DecisionFork fork : forks) {
            if (out.size() >= maxPrompts) {
                break;
            }
            if (fork.options().size() < 2) {
                continue;
            }
            String promptId = "fork:" + fork.kind().name() + ":" + fork.forkResource().displayId() + ":" + idx++;
            if (dismissedPromptIds.contains(promptId)) {
                continue;
            }
            List<DecisionOption> opts = new ArrayList<>(Math.min(4, fork.options().size()));
            List<RouteOptionSummary> routeSummaries = new ArrayList<>(Math.min(4, fork.options().size()));
            Map<String, DecisionWriteback> wbMap = new LinkedHashMap<>();
            int limit = Math.min(4, fork.options().size());
            for (int i = 0; i < limit; i++) {
                DecisionFork.DecisionOption fo = fork.options().get(i);
                String optId = "opt-" + i + "-" + fo.systemId().path();
                wbMap.put(optId, fo.primaryWriteback());

                String bulkOwnId = null;
                String banId = null;
                for (DecisionWriteback alt : fo.alternateWritebacks()) {
                    if (alt instanceof DecisionWriteback.DeclareChannelsOwned && bulkOwnId == null) {
                        bulkOwnId = "own-" + i + "-" + fo.systemId().path();
                        wbMap.put(bulkOwnId, alt);
                    } else if (alt instanceof DecisionWriteback.BanRoute && banId == null) {
                        banId = "ban-" + i + "-" + fo.systemId().path();
                        wbMap.put(banId, alt);
                    }
                }

                List<ComponentStackKey> unownedItems = extractRepresentativeChannelItems(fo.unownedChannelsToBuild());
                List<ComponentStackKey> allItems = extractRepresentativeChannelItems(fo.requiredChannels());
                routeSummaries.add(
                    new RouteOptionSummary(
                        optId,
                        fo.systemId(),
                        fo.representativeRecipe(),
                        unownedItems,
                        allItems,
                        fo.baseMaterialDelta(),
                        fo.unpromotedLeafSources(),
                        fo.usesHiddenTimeOrExotic(),
                        i == 0,
                        fo.relativeGapToBest(),
                        fo.totalHonestCost(),
                        fo.newChannelSetupCost(),
                        fo.craftStepCount(),
                        bulkOwnId,
                        banId
                    )
                );

                List<GuidanceRule> rules = writebackToGuidanceRules(optId, fo.primaryWriteback());
                CostVector delta = new CostVector(
                    0.0,
                    0.0,
                    0.0,
                    fo.newChannelSetupCost(),
                    fo.materialAndStepCost(),
                    (double) fo.craftStepCount()
                );
                String labelKey = labelKeyForOption(fork.kind(), fo, i);
                opts.add(new DecisionOption(optId, labelKey, delta, rules));
            }
            if (opts.size() < 2) {
                continue;
            }
            DecisionPromptKind kind = switch (fork.kind()) {
                case closeChannelRoutes, highlightedAlternative, earlyStopChoice -> DecisionPromptKind.routeComparison;
                case sourceBoundaryChoice, unreachableResourceBlocker -> DecisionPromptKind.sourceBoundaryChoice;
                case facilityReadinessCheck, unreachableFacilityBlocker -> DecisionPromptKind.facilityReadiness;
            };
            String titleKey = switch (fork.kind()) {
                case earlyStopChoice -> "cirrus.planning.prompt.early_stop.title";
                case sourceBoundaryChoice -> "cirrus.planning.prompt.source_boundary.title";
                case facilityReadinessCheck -> "cirrus.planning.prompt.facility_readiness.title";
                case unreachableResourceBlocker -> "cirrus.planning.prompt.unreachable_resource.title";
                case unreachableFacilityBlocker -> "cirrus.planning.prompt.unreachable_facility.title";
                case closeChannelRoutes, highlightedAlternative -> "cirrus.planning.prompt.close_routes.title";
            };
            String explKey = switch (fork.kind()) {
                case earlyStopChoice -> "cirrus.planning.prompt.early_stop.desc";
                case sourceBoundaryChoice -> "cirrus.planning.prompt.source_boundary.desc";
                case facilityReadinessCheck -> "cirrus.planning.prompt.facility_readiness.desc";
                case unreachableResourceBlocker -> "cirrus.planning.prompt.unreachable_resource.desc";
                case unreachableFacilityBlocker -> "cirrus.planning.prompt.unreachable_facility.desc";
                case closeChannelRoutes, highlightedAlternative -> "cirrus.planning.prompt.close_routes.desc";
            };
            boolean blocking = fork.kind() == DecisionFork.ForkKind.closeChannelRoutes
                    || fork.kind() == DecisionFork.ForkKind.earlyStopChoice
                    || fork.kind() == DecisionFork.ForkKind.unreachableResourceBlocker
                    || fork.kind() == DecisionFork.ForkKind.unreachableFacilityBlocker;
            RouteForkDescriptor descriptor = new RouteForkDescriptor(
                fork.forkResource(),
                fork.primaryTarget(),
                blocking,
                routeSummaries
            );
            DecisionPrompt prompt = new DecisionPrompt(
                promptId,
                new QuestionKey(kind, fork.forkResource().displayId(), GuidanceScope.worldSave, 0L),
                kind,
                titleKey,
                explKey,
                blocking ? 0.90 : 0.65,
                VoIEstimate.zero,
                GuidanceScope.worldSave,
                opts,
                Optional.of(descriptor)
            );
            forksByPrompt.put(promptId, fork);
            writebacksByPrompt.put(promptId, wbMap);
            out.add(prompt);
        }
        return out;
    }

    private static List<ComponentStackKey> extractRepresentativeChannelItems(List<ReusableChannel> channels) {
        if (channels.isEmpty()) {
            return List.of();
        }
        Set<ComponentStackKey> items = new LinkedHashSet<>(channels.size());
        for (ReusableChannel ch : channels) {
            List<ComponentStackKey> cands = ch.candidateItems();
            if (!cands.isEmpty()) {
                items.add(cands.get(0));
            }
        }
        return List.copyOf(items);
    }

    private static String labelKeyForOption(
        DecisionFork.ForkKind kind,
        DecisionFork.DecisionOption option,
        int index
    ) {
        if (option.primaryWriteback() instanceof DecisionWriteback.DismissBlocker) {
            return "cirrus.planning.prompt.option.ignore_blocker";
        }
        if (kind == DecisionFork.ForkKind.unreachableFacilityBlocker
                && option.primaryWriteback() instanceof DecisionWriteback.DeclareChannelsOwned) {
            return "cirrus.planning.prompt.option.mark_facility_available";
        }
        if (kind == DecisionFork.ForkKind.unreachableResourceBlocker
                && option.primaryWriteback() instanceof DecisionWriteback.PromoteBaseSource) {
            return "cirrus.planning.prompt.option.mark_world_obtainable";
        }
        if (kind == DecisionFork.ForkKind.facilityReadinessCheck
                && option.primaryWriteback() instanceof DecisionWriteback.DeclareChannelsOwned) {
            return "cirrus.planning.prompt.option.already_own_facilities";
        }
        if (option.primaryWriteback() instanceof DecisionWriteback.PromoteBaseSource) {
            return "cirrus.planning.prompt.option.direct_supply";
        }
        if (option.usesHiddenTimeOrExotic()) {
            return "cirrus.planning.prompt.option.exotic_shortcut";
        }
        return index == 0 ? "cirrus.planning.prompt.option.recommended_route" : option.systemId().toString();
    }

    private static List<GuidanceRule> writebackToGuidanceRules(String prefix, DecisionWriteback wb) {
        if (wb instanceof DecisionWriteback.PinRoute pr) {
            List<GuidanceRule> rules = new ArrayList<>(1 + pr.rejectedCompetitors().size());
            rules.add(new RecipeRule(prefix + ":pin", GuidanceScope.worldSave, RuleStrength.hardPin, pr.chosenRecipe()));
            int i = 0;
            for (CompiledRecipeKey rej : pr.rejectedCompetitors()) {
                rules.add(new RecipeRule(prefix + ":ban:" + i++, GuidanceScope.worldSave, RuleStrength.hardBan, rej));
            }
            return rules;
        }
        if (wb instanceof DecisionWriteback.BanRoute br) {
            return List.of(
                new RecipeRule(prefix + ":ban", GuidanceScope.worldSave, RuleStrength.hardBan, br.rejectedRecipe())
            );
        }
        if (wb instanceof DecisionWriteback.PreferSystem ps) {
            List<GuidanceRule> rules = new ArrayList<>(1 + ps.bannedSystems().size());
            rules.add(new SystemRule(prefix + ":pref", GuidanceScope.worldSave, RuleStrength.softPrefer, ps.preferredSystem(), false));
            int i = 0;
            for (Namespace ban : ps.bannedSystems()) {
                rules.add(new SystemRule(prefix + ":ban:" + i++, GuidanceScope.worldSave, RuleStrength.hardBan, ban, false));
            }
            return rules;
        }
        if (wb instanceof DecisionWriteback.OptInExoticSystem optIn) {
            return List.of(
                new SystemRule(prefix + ":optin", GuidanceScope.worldSave, RuleStrength.softPrefer, optIn.systemId(), true)
            );
        }
        if (wb instanceof DecisionWriteback.PromoteBaseSource promote) {
            return List.of(
                new ResourceRule(prefix + ":base", GuidanceScope.worldSave, RuleStrength.hardPin, promote.resource(), true)
            );
        }
        if (wb instanceof DecisionWriteback.DeclareChannelsOwned dco) {
            List<GuidanceRule> rules = new ArrayList<>(dco.channels().size());
            int i = 0;
            for (ReusableChannel ch : dco.channels()) {
                if (ch instanceof MachineChannel mc && !mc.compatibleMachines().isEmpty()) {
                    rules.add(
                        new MachineRule(
                            prefix + ":own:" + i++,
                            GuidanceScope.worldSave,
                            RuleStrength.hardPin,
                            mc.compatibleMachines().get(0),
                            false
                        )
                    );
                }
            }
            return rules;
        }
        return List.of();
    }

    private static PurifiedRecipeGraph bindLivePredicatesIfNeeded(
        PurifiedRecipeGraph graph,
        PlanningInventoryView inventory
    ) {
        RawRecipeGraph base = graph.rawGraph();
        boolean hasPredicateSlot = false;
        for (RawRecipeGraph.RawRecipe rec : base.recipes()) {
            for (ConsumedInputSlot in : rec.consumedInputs()) {
                if (in.predicate().isPresent()) {
                    hasPredicateSlot = true;
                    break;
                }
            }
            if (!hasPredicateSlot) {
                for (ChannelSlot cs : rec.channelSlots()) {
                    if (cs.predicate().isPresent()) {
                        hasPredicateSlot = true;
                        break;
                    }
                }
            }
            if (hasPredicateSlot) {
                break;
            }
        }
        if (!hasPredicateSlot) {
            return graph;
        }

        // Build candidate universe from all graph resources + player's live inventory stacks.
        Set<ComponentStackKey> universe = new LinkedHashSet<>(base.resources());
        universe.addAll(inventory.stockedResources());

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(base.catalogVersion());
        b.addUnresolvedOutputs(base.unresolvedOutputs());
        for (ComponentStackKey key : universe) {
            b.internResource(key);
        }

        boolean changed = false;
        for (RawRecipeGraph.RawRecipe rec : base.recipes()) {
            List<ConsumedInputSlot> newInputs = new ArrayList<>(rec.consumedInputs().size());
            for (ConsumedInputSlot in : rec.consumedInputs()) {
                if (in.predicate().isPresent()) {
                    var pred = in.predicate().get();
                    Set<ComponentStackKey> matched = new LinkedHashSet<>();
                    for (int cid : in.candidateResourceIds()) {
                        matched.add(base.resourceOf(cid));
                    }
                    for (ComponentStackKey cand : universe) {
                        if (pred.matches(cand)) {
                            matched.add(cand);
                        }
                    }
                    int[] newCands = b.internCandidates(List.copyOf(matched));
                    if (newCands.length != in.candidateResourceIds().length) {
                        changed = true;
                    }
                    newInputs.add(new ConsumedInputSlot(in.tag(), newCands, in.amount(), in.matchMode(), in.predicate()));
                } else {
                    int[] mapped = new int[in.candidateResourceIds().length];
                    for (int i = 0; i < mapped.length; i++) {
                        mapped[i] = b.internResource(base.resourceOf(in.candidateResourceIds()[i]));
                    }
                    newInputs.add(new ConsumedInputSlot(in.tag(), mapped, in.amount(), in.matchMode(), in.predicate()));
                }
            }
            List<ChannelSlot> newChannels = new ArrayList<>(rec.channelSlots().size());
            for (ChannelSlot cs : rec.channelSlots()) {
                if (cs.predicate().isPresent()) {
                    var pred = cs.predicate().get();
                    Set<ComponentStackKey> matched = new LinkedHashSet<>();
                    for (int cid : cs.candidateResourceIds()) {
                        matched.add(base.resourceOf(cid));
                    }
                    for (ComponentStackKey cand : universe) {
                        if (pred.matches(cand)) {
                            matched.add(cand);
                        }
                    }
                    int[] newCands = b.internCandidates(List.copyOf(matched));
                    if (newCands.length != cs.candidateResourceIds().length) {
                        changed = true;
                    }
                    newChannels.add(
                        new ChannelSlot(
                            cs.kind(),
                            cs.tag(),
                            newCands,
                            cs.requiredCount(),
                            cs.durabilityCostPerBatch(),
                            cs.maxDurability(),
                            cs.predicate(),
                            cs.matchMode()
                        )
                    );
                } else {
                    int[] mapped = new int[cs.candidateResourceIds().length];
                    for (int i = 0; i < mapped.length; i++) {
                        mapped[i] = b.internResource(base.resourceOf(cs.candidateResourceIds()[i]));
                    }
                    newChannels.add(
                        new ChannelSlot(
                            cs.kind(),
                            cs.tag(),
                            mapped,
                            cs.requiredCount(),
                            cs.durabilityCostPerBatch(),
                            cs.maxDurability(),
                            cs.predicate(),
                            cs.matchMode()
                        )
                    );
                }
            }
            List<RawRecipeGraph.OutputSlot> newOutputs = new ArrayList<>(rec.outputs().size());
            for (RawRecipeGraph.OutputSlot out : rec.outputs()) {
                newOutputs.add(
                    new RawRecipeGraph.OutputSlot(
                        b.internResource(base.resourceOf(out.resourceId())),
                        out.amount(),
                        out.chance(),
                        out.carrierReturnByproduct()
                    )
                );
            }
            b.addRecipe(
                rec.systemId(),
                rec.key().explicitRecipeId(),
                rec.machineCapability(),
                rec.compatibleMachines(),
                rec.handCraftable(),
                rec.evidenceTier(),
                rec.structuralFidelity(),
                rec.systemTags(),
                newInputs,
                newChannels,
                newOutputs,
                rec.durationTicks(),
                rec.energyFe(),
                rec.sourceRef(),
                rec.excludedDisplayHint()
            );
        }
        if (!changed) {
            return graph;
        }
        return RecipeGraphPurifier.defaults().run(b.build());
    }

    private static RawRecipeGraph liftCompiledGraphToRawGraph(CompiledRecipeGraph graph) {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(graph.catalogVersion());
        b.addUnresolvedOutputs(graph.unresolvedOutputs());
        Set<CompiledRecipeKey> seen = new LinkedHashSet<>();

        for (ComponentStackKey res : graph.allProducibleResources()) {
            b.internResource(res);
            for (CompiledRecipe r : graph.producersOf(res)) {
                if (!seen.add(r.key())) {
                    continue;
                }
                List<ConsumedInputSlot> ins = new ArrayList<>(r.inputs().size());
                for (InputSlot in : r.inputs()) {
                    int[] cands = b.internCandidates(in.candidates());
                    if (cands.length > 0 || in.predicate().isPresent()) {
                        ins.add(new ConsumedInputSlot(in.tagKey(), cands, in.amountPerBatch(), in.matchMode(), in.predicate()));
                    }
                }
                List<ChannelSlot> chs = new ArrayList<>(r.catalysts().size());
                for (CatalystSlot cat : r.catalysts()) {
                    int[] cands = b.internCandidates(cat.candidates());
                    if (cands.length > 0 || cat.predicate().isPresent()) {
                        chs.add(
                            new ChannelSlot(
                                ChannelSlotKind.catalyst,
                                Optional.empty(),
                                cands,
                                1L,
                                cat.durabilityCostPerBatch(),
                                cat.maxDurability(),
                                cat.predicate()
                            )
                        );
                    }
                }
                List<RawRecipeGraph.OutputSlot> outs = new ArrayList<>(r.outputs().size());
                for (OutputSlot o : r.outputs()) {
                    outs.add(new RawRecipeGraph.OutputSlot(b.internResource(o.resource()), o.amountPerBatch(), 1.0f));
                }
                if (outs.isEmpty()) {
                    continue;
                }
                Namespace sysId = r.key().systemId();
                MachineCapabilityId cap = r.machineRequirement().capabilityId()
                        .orElseGet(() -> MachineCapabilityGroups.capabilityOf(sysId));
                long dur = Math.max(0L, Math.round(r.recipeValues().getOrDefault(RawRecipeGraph.timeValueTypeId, 0.0)));
                long fe = Math.max(0L, Math.round(r.recipeValues().getOrDefault(RawRecipeGraph.energyValueTypeId, 0.0)));
                b.addRecipe(
                    sysId,
                    r.key().explicitRecipeId(),
                    cap,
                    r.machineRequirement().compatibleMachines(),
                    r.machineRequirement().handCraftable(),
                    r.evidenceTier(),
                    r.structuralFidelity(),
                    r.systemTags(),
                    ins,
                    chs,
                    outs,
                    dur,
                    fe,
                    graph.sourceRefOf(r.compactId()),
                    false
                );
            }
        }
        return b.build();
    }

    private final class Session implements PlanningSession {

        private record SessionState(
            WorldPlanningProfile sessionProfile,
            Map<ComponentStackKey, Long> stockOverrides,
            Set<CompiledRecipeKey> extraSessionBans,
            Set<String> dismissedPrompts,
            EvalOutput eval
        ) {}

        private final PlanningRequest initialRequest;
        private final Deque<SessionState> undoStack = new ArrayDeque<>();
        private final Deque<SessionState> redoStack = new ArrayDeque<>();
        private SessionState current;

        private Session(PlanningRequest initialRequest) {
            this.initialRequest = initialRequest;
            WorldPlanningProfile initialProfile = profileStore.activeProfile();
            EvalOutput eval = evaluate(initialRequest, initialProfile, Map.of(), Set.of(), Set.of());
            this.current = new SessionState(initialProfile, Map.of(), Set.of(), Set.of(), eval);
        }

        @Override
        public synchronized PlanningResult currentResult() {
            return current.eval.result;
        }

        @Override
        public synchronized PlanningResult refine(HumanFeedback feedback) {
            Objects.requireNonNull(feedback, "feedback");
            undoStack.push(current);
            redoStack.clear();

            WorldPlanningProfile nextProfile = current.sessionProfile;
            Map<ComponentStackKey, Long> nextStock = new LinkedHashMap<>(current.stockOverrides);
            Set<CompiledRecipeKey> nextBans = new LinkedHashSet<>(current.extraSessionBans);
            Set<String> nextDismissed = new LinkedHashSet<>(current.dismissedPrompts);

            if (feedback instanceof AnswerPromptFeedback apf) {
                nextDismissed.add(apf.promptId());
                Map<String, DecisionWriteback> wbByOpt = current.eval.writebacksByPromptAndOption.get(apf.promptId());
                DecisionWriteback wb = wbByOpt != null ? wbByOpt.get(apf.chosenOptionId()) : null;
                if (wb != null) {
                    if (wb instanceof DecisionWriteback.PinRoute pr) {
                        nextBans.remove(pr.chosenRecipe());
                    }
                    nextProfile = wb.applyTo(nextProfile);
                    if (apf.persistToWorld()) {
                        profileStore.putProfile(wb.applyTo(profileStore.activeProfile()));
                        if (wb instanceof DecisionWriteback.DeclareChannelsOwned dco && machinePersistenceListener != null) {
                            for (ReusableChannel ch : dco.channels()) {
                                if (ch instanceof MachineChannel mc && !mc.compatibleMachines().isEmpty()) {
                                    machinePersistenceListener.accept(
                                        new DeclareOwnedMachineFeedback(mc.compatibleMachines().get(0), 1, true)
                                    );
                                }
                            }
                        }
                    }
                }
            } else if (feedback instanceof DeclareOwnedMachineFeedback dom) {
                int count = Math.max(1, dom.ownedCount());
                nextProfile = nextProfile.toBuilder().ownMachine(dom.machine(), count).build();
                if (dom.persistToWorld()) {
                    profileStore.putProfile(profileStore.activeProfile().toBuilder().ownMachine(dom.machine(), count).build());
                    if (machinePersistenceListener != null) {
                        machinePersistenceListener.accept(dom);
                    }
                }
            } else if (feedback instanceof PinResourceRecipeFeedback pin) {
                nextBans.remove(pin.recipeKey());
                nextProfile = nextProfile.toBuilder().pinRecipe(pin.recipeKey()).build();
                if (pin.persistToWorld()) {
                    profileStore.putProfile(profileStore.activeProfile().toBuilder().pinRecipe(pin.recipeKey()).build());
                }
            } else if (feedback instanceof RejectStepFeedback rej) {
                CompiledRecipeKey foundRecipe = findRecipeKeyInPlan(current.eval.result, rej.planId(), rej.stepId());
                if (foundRecipe != null) {
                    if (rej.banSystemInstead()) {
                        nextProfile = nextProfile.toBuilder().banSystem(foundRecipe.systemId()).build();
                        if (rej.persistToWorld()) {
                            profileStore.putProfile(
                                profileStore.activeProfile().toBuilder().banSystem(foundRecipe.systemId()).build()
                            );
                        }
                    } else {
                        nextBans.add(foundRecipe);
                        nextProfile = nextProfile.toBuilder().banRecipe(foundRecipe).build();
                        if (rej.persistToWorld()) {
                            profileStore.putProfile(
                                profileStore.activeProfile().toBuilder().banRecipe(foundRecipe).build()
                            );
                        }
                    }
                }
            } else if (feedback instanceof ApplyRulesFeedback arf) {
                WorldPlanningProfile.Builder pb = nextProfile.toBuilder();
                applyGuidanceRulesToProfile(pb, arf.rules());
                nextProfile = pb.build();
                if (arf.persistToWorld()) {
                    WorldPlanningProfile.Builder wb = profileStore.activeProfile().toBuilder();
                    applyGuidanceRulesToProfile(wb, arf.rules());
                    profileStore.putProfile(wb.build());
                    for (GuidanceRule r : arf.rules()) {
                        guidanceStore.putRule(r);
                    }
                }
            } else if (feedback instanceof OverrideStockFeedback osf) {
                nextStock.put(osf.resource(), Math.max(0L, osf.newAvailableAmount()));
            }

            EvalOutput nextEval = evaluate(initialRequest, nextProfile, nextStock, nextBans, nextDismissed);
            current = new SessionState(
                nextProfile,
                Map.copyOf(nextStock),
                Set.copyOf(nextBans),
                Set.copyOf(nextDismissed),
                nextEval
            );
            return current.eval.result;
        }

        @Override
        public synchronized PlanningResult undo() {
            if (!undoStack.isEmpty()) {
                redoStack.push(current);
                current = undoStack.pop();
            }
            return current.eval.result;
        }

        @Override
        public synchronized PlanningResult redo() {
            if (!redoStack.isEmpty()) {
                undoStack.push(current);
                current = redoStack.pop();
            }
            return current.eval.result;
        }

        @Override
        public synchronized void close() {
            undoStack.clear();
            redoStack.clear();
        }

        private @Nullable CompiledRecipeKey findRecipeKeyInPlan(PlanningResult res, String planId, String stepId) {
            List<ProductionPlan> allPlans = new ArrayList<>(res.paretoPlans().size() + res.conditionalPlans().size());
            allPlans.addAll(res.paretoPlans());
            allPlans.addAll(res.conditionalPlans());
            for (ProductionPlan p : allPlans) {
                if (!planId.isEmpty() && !p.planId().equals(planId)) {
                    continue;
                }
                for (PlanStep s : p.steps()) {
                    if (s.stepId().equals(stepId)) {
                        if (s instanceof CraftStep cs) {
                            return cs.recipeKey();
                        }
                        if (s instanceof ConvertStep cv) {
                            return cv.conversionRecipeKey();
                        }
                    }
                }
            }
            return null;
        }
    }
}
