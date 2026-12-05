package dev.vfyjxf.cirrus.planning.core.service;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.MachineReadiness;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.cost.ScoreBreakdown;
import dev.vfyjxf.cirrus.api.planning.cost.StageDistribution;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.ConflictDiagnosis;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.human.PromptSuppressionLedger;
import dev.vfyjxf.cirrus.api.planning.human.QuestionKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.RegimeSignature;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningService;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.spi.DecisionDetectorExtension;
import dev.vfyjxf.cirrus.api.planning.spi.ScoringContributor;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.cone.ConeExtractor;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.cost.MachineReadinessClassifier;
import dev.vfyjxf.cirrus.planning.core.cost.StageAndCapitalModel;
import dev.vfyjxf.cirrus.planning.core.human.ConflictMinimalCutDiagnoser;
import dev.vfyjxf.cirrus.planning.core.human.DecisionPointDetector;
import dev.vfyjxf.cirrus.planning.core.human.LayeredHumanGuidanceStore;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.ConeLpBuilder;
import dev.vfyjxf.cirrus.planning.core.lp.PlanningFailureReasons;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.UnifiedConePlanner;
import dev.vfyjxf.cirrus.planning.core.select.ConditionedFrontierSelector;
import dev.vfyjxf.cirrus.planning.core.select.DiverseParetoSelector;
import dev.vfyjxf.cirrus.planning.core.select.TechBranchClusterer;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public final class DefaultPlanningService implements PlanningService {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Planner");

    private static final int coneCacheCapacity = 16;

    private static final ObjectivePreset[] portfolioPresets = {
            ObjectivePreset.autoSmart,
            ObjectivePreset.stayAtBase,
            ObjectivePreset.quickHandcraft,
            ObjectivePreset.factoryScale,
            ObjectivePreset.frugalMaterials,
            ObjectivePreset.lowCognitive
    };

    private final CompiledRecipeGraph graph;
    private final CostMetadataProvider costMetadata;
    private final HumanGuidanceStore guidanceStore;
    private final @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener;
    private final List<ScoringContributor> scoringContributors;
    private final List<DecisionDetectorExtension> decisionDetectors;
    private final ConeExtractor coneExtractor;
    private final DefaultPlanVerifier verifier;
    private final DiverseParetoSelector paretoSelector;
    private final DecisionPointDetector promptDetector;
    private final ConflictMinimalCutDiagnoser conflictDiagnoser;
    private final TechBranchClusterer.ClusterAssignment techClusters;
    private final PromptSuppressionLedger suppressionLedger = new PromptSuppressionLedger();
    private final AtomicLong queryCounter = new AtomicLong(0L);

    private final LinkedHashMap<ConeCacheKey, ConeModel> coneCache = new LinkedHashMap<>(
        coneCacheCapacity + 2,
        0.75f,
        true
    ) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ConeCacheKey, ConeModel> eldest) {
            return size() > coneCacheCapacity;
        }
    };

    public DefaultPlanningService(CompiledRecipeGraph graph) {
        this(graph, DefaultCostMetadataProvider.instance, new LayeredHumanGuidanceStore(), null, List.of(), List.of());
    }

    public DefaultPlanningService(CompiledRecipeGraph graph, CostMetadataProvider costMetadata) {
        this(graph, costMetadata, new LayeredHumanGuidanceStore(), null, List.of(), List.of());
    }

    public DefaultPlanningService(
        CompiledRecipeGraph graph,
        CostMetadataProvider costMetadata,
        HumanGuidanceStore guidanceStore,
        @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener
    ) {
        this(graph, costMetadata, guidanceStore, machinePersistenceListener, List.of(), List.of());
    }

    public DefaultPlanningService(
        CompiledRecipeGraph graph,
        CostMetadataProvider costMetadata,
        HumanGuidanceStore guidanceStore,
        @Nullable Consumer<DeclareOwnedMachineFeedback> machinePersistenceListener,
        List<ScoringContributor> scoringContributors,
        List<DecisionDetectorExtension> decisionDetectors
    ) {
        this.graph = Objects.requireNonNull(graph, "graph");
        this.costMetadata = Objects.requireNonNull(costMetadata, "costMetadata");
        this.guidanceStore = guidanceStore == null ? new LayeredHumanGuidanceStore() : guidanceStore;
        this.machinePersistenceListener = machinePersistenceListener;
        this.scoringContributors = scoringContributors == null ? List.of() : List.copyOf(scoringContributors);
        this.decisionDetectors = decisionDetectors == null ? List.of() : List.copyOf(decisionDetectors);
        this.coneExtractor = new ConeExtractor(graph);
        this.verifier = new DefaultPlanVerifier(graph, costMetadata);
        this.paretoSelector = new DiverseParetoSelector(verifier, graph);
        this.promptDetector = new DecisionPointDetector(costMetadata);
        this.conflictDiagnoser = new ConflictMinimalCutDiagnoser(graph, coneExtractor, costMetadata);
        this.techClusters = TechBranchClusterer.cluster(graph);
    }

    public CompiledRecipeGraph graph() {
        return graph;
    }

    public CostMetadataProvider costMetadata() {
        return costMetadata;
    }

    public HumanGuidanceStore guidanceStore() {
        return guidanceStore;
    }

    public PromptSuppressionLedger suppressionLedger() {
        return suppressionLedger;
    }

    void recordPromptAnswered(QuestionKey questionKey) {
        synchronized (suppressionLedger) {
            suppressionLedger.markAnsweredOrDismissed(questionKey);
        }
    }

    @Override
    public PlanningResult planOnce(PlanningRequest request) {
        Objects.requireNonNull(request, "request");
        return planOnceInternal(request, Set.of());
    }

    @Override
    public PlanningSession openSession(PlanningRequest initialRequest) {
        Objects.requireNonNull(initialRequest, "initialRequest");
        return new PlanningSessionImpl(this, initialRequest, guidanceStore, machinePersistenceListener);
    }

    PlanningResult planOnceInternal(PlanningRequest request, Set<String> dismissedPromptIds) {
        long startNanos = System.nanoTime();
        long querySeq = queryCounter.incrementAndGet();
        PlanningBudget pBudget = request.budget();
        WorkBudget workBudget = new WorkBudget(
            startNanos,
            pBudget.softTimeLimit().toNanos(),
            pBudget.hardTimeLimit().toNanos(),
            pBudget.searchWorkBudget()
        );

        // Compute stage distribution and effective 6D weights with orthogonal modifiers.
        long totalOrderQ = 0L;
        for (TargetDemand td : request.targets()) {
            totalOrderQ = SafeMath.addSaturating(totalOrderQ, td.amount());
        }
        totalOrderQ = Math.max(1L, totalOrderQ);

        double facCov = Math.min(1.0, request.context().facilities().ownedMachines().size() / 12.0);
        double netCov = request.context().inventory().hasNetworkStorage() ? 1.0 : 0.0;
        StageDistribution stage = StageAndCapitalModel.inferStage(
            facCov,
            netCov,
            totalOrderQ,
            request.profile().modifiers()
        );
        CostWeights primaryEffectiveWeights = request.profile().weights()
                .withEffectiveModifiers(request.profile().preset(), stage, request.profile().modifiers());

        // Stage 0: Cached query-cone extraction.
        ConeModel cone = getOrExtractCone(request, workBudget);

        List<ProductionPlan> rawCandidates = new ArrayList<>();
        int coupledEvaluated = 0;
        Map<ComponentStackKey, String> unmetReasons = new TreeMap<>();
        boolean refinedFully = true;
        ConeLpBuilder.@Nullable BuiltConeLp primaryLpBuilt = null;
        RevisedSimplexSolver.@Nullable SolveResult primaryLpResult = null;
        List<UnifiedConePlanner.LpAttemptDiagnostic> lpAttemptDiagnostics = List.of();

        boolean targetsReachable = areAllTargetsReachable(cone, request);
        if (targetsReachable) {
            UnifiedConePlanner.PortfolioOutcome lpOut = UnifiedConePlanner.solvePortfolio(
                cone,
                request,
                portfolioPresets,
                stage,
                primaryEffectiveWeights,
                costMetadata,
                workBudget
            );
            rawCandidates.addAll(lpOut.candidates());
            primaryLpBuilt = lpOut.primaryBuilt();
            primaryLpResult = lpOut.primaryLpResult();
            unmetReasons.putAll(lpOut.unmetReasons());
            coupledEvaluated += lpOut.irlsRoundsTotal();
            refinedFully = lpOut.refinedFully();
            lpAttemptDiagnostics = lpOut.attemptDiagnostics();

            // On-demand machine sub-cone expansion: if any chosen plan uses unowned craftable machines
            // that were omitted by ConeExtractor's initial machine cap (localRes < 0), pull those exact
            // machines into the cone as extraRoots and re-solve once so they are crafted in-plan.
            if (!rawCandidates.isEmpty() && !workBudget.isSoftTimeExceeded()) {
                Set<ComponentStackKey> missingMachines = collectMissingCraftableMachines(
                    rawCandidates,
                    cone,
                    request.context().guidance()
                );
                if (!missingMachines.isEmpty()) {
                    ConeModel expandedCone = coneExtractor.extractWithExtraRoots(
                        request,
                        missingMachines,
                        Set.of(),
                        workBudget
                    );
                    if (areAllTargetsReachable(expandedCone, request)) {
                        UnifiedConePlanner.PortfolioOutcome expandedOut = UnifiedConePlanner.solvePortfolio(
                            expandedCone,
                            request,
                            portfolioPresets,
                            stage,
                            primaryEffectiveWeights,
                            costMetadata,
                            workBudget
                        );
                        if (!expandedOut.candidates().isEmpty()) {
                            cone = expandedCone;
                            rawCandidates.clear();
                            rawCandidates.addAll(expandedOut.candidates());
                            primaryLpBuilt = expandedOut.primaryBuilt();
                            primaryLpResult = expandedOut.primaryLpResult();
                            unmetReasons.clear();
                            unmetReasons.putAll(expandedOut.unmetReasons());
                            coupledEvaluated += expandedOut.irlsRoundsTotal();
                            refinedFully = expandedOut.refinedFully();
                            lpAttemptDiagnostics = expandedOut.attemptDiagnostics();
                        }
                    }
                }
            }
        } else {
            collectUnreachableReasons(cone, request, unmetReasons);
        }

        // Compute query scale A & annotate verified candidates with ScoreBreakdown + RegimeSignature.
        double baselineScaleA = StageAndCapitalModel.queryScaleA(
            rawCandidates.isEmpty() ? 10.0 : primaryEffectiveWeights.scalarize(rawCandidates.get(0).totalCost())
        );

        Set<MachineEntry> allCandidateMachines = new TreeSet<>(MachineEntry.comparator);
        for (ProductionPlan p : rawCandidates) {
            for (PlanStep s : p.steps()) {
                if (s instanceof ProvisionMachineStep pm) {
                    allCandidateMachines.add(pm.machine());
                }
            }
        }
        Map<ComponentStackKey, Double> baselineUnitPrices = UnifiedConePlanner.extractBaselineUnitPrices(
            cone,
            primaryLpBuilt,
            primaryLpResult,
            primaryEffectiveWeights,
            costMetadata
        );
        Map<MachineEntry, Set<MachineCapabilityId>> capabilitiesByMachine = collectMachineCapabilities(cone);
        Map<MachineEntry, MachineReadiness.Classification> machineClasses = allCandidateMachines.isEmpty()
                ? Map.of()
                : MachineReadinessClassifier.classifyAll(
                    graph,
                    request.context().facilities(),
                    baselineUnitPrices,
                    baselineScaleA,
                    allCandidateMachines,
                    capabilitiesByMachine
                );

        List<ProductionPlan> feasibleAnnotated = new ArrayList<>();
        List<ProductionPlan> conditionalPlans = new ArrayList<>();
        HumanGuidanceView guidance = request.context().guidance();

        AcquisitionOracle verifierOracleOverride = null;
        if (!cone.dormantResources.isEmpty()
                && request.context().acquisitionOracle() instanceof DefaultAcquisitionOracle dao) {
            verifierOracleOverride = dao.withDormantResources(cone.dormantResources);
        }
        String firstVerifierViolation = null;
        List<String> verifierRejections = new ArrayList<>();
        for (ProductionPlan raw : rawCandidates) {
            var cert = (verifierOracleOverride != null && verifier instanceof DefaultPlanVerifier dpv)
                    ? dpv.verify(raw, request, verifierOracleOverride)
                    : verifier.verify(raw, request);
            if (!cert.valid()) {
                if (firstVerifierViolation == null && !cert.violations().isEmpty()) {
                    firstVerifierViolation = cert.violations().get(0);
                }
                String detail = describeRejectionDetails(raw, cert.violations());
                verifierRejections.add(raw.planId() + ": " + cert.violations() + detail);
                logger.warn("Planning candidate {} rejected by verifier: {}{}", raw.planId(), cert.violations(), detail);
                continue;
            }

            double amortCap = StageAndCapitalModel.amortizedCapital(
                raw.totalCost().machineSetupCapital(),
                totalOrderQ,
                stage,
                0L
            );
            double trustRaw = computeTrustRiskSeconds(raw, guidance);
            double habitRaw = computeHabitBiasSeconds(raw, request.context());
            ScoreBreakdown breakdown = ScoreBreakdown.compute(
                raw.totalCost(),
                primaryEffectiveWeights,
                amortCap,
                baselineScaleA,
                0.0,
                0.0,
                trustRaw,
                habitRaw,
                0.0
            );
            RegimeSignature regime = buildRegimeSignature(raw, machineClasses);
            List<String> missingEvidence = collectMissingEvidence(raw, guidance);
            ProductionPlan stamped = new ProductionPlan(
                raw.planId(),
                raw.strategyLabelKey(),
                raw.steps(),
                raw.preparation(),
                raw.surplusByproducts(),
                raw.totalCost(),
                cert,
                breakdown,
                regime,
                !missingEvidence.isEmpty(),
                missingEvidence
            );
            if (missingEvidence.isEmpty()) {
                feasibleAnnotated.add(stamped);
            } else {
                conditionalPlans.add(stamped);
            }
        }

        // Strict eligibility rule: certified feasible plans are selected independently from conditional drafts.
        List<ProductionPlan> selectedFeasible = feasibleAnnotated.isEmpty()
                ? List.of()
                : selectWithConditionedFrontier(feasibleAnnotated, baselineScaleA, request);

        List<ProductionPlan> selectedConditional = conditionalPlans.isEmpty()
                ? List.of()
                : selectWithConditionedFrontier(conditionalPlans, baselineScaleA, request);

        if (selectedFeasible.isEmpty() && selectedConditional.isEmpty()) {
            if (unmetReasons.isEmpty()) {
                collectUnreachableReasons(cone, request, unmetReasons);
            }
            if (unmetReasons.isEmpty() && firstVerifierViolation != null && !request.targets().isEmpty()) {
                unmetReasons.put(request.targets().get(0).resource(), "verifier:" + firstVerifierViolation);
            }
            StringBuilder unmetDetail = new StringBuilder();
            for (var entry : unmetReasons.entrySet()) {
                ComponentStackKey rk = entry.getKey();
                int lu = cone.localRes(rk);
                if (!unmetDetail.isEmpty()) unmetDetail.append(", ");
                if (lu >= 0) {
                    int activeProds = cone.prodStart[lu + 1] - cone.prodStart[lu];
                    unmetDetail.append(rk)
                            .append("=")
                            .append(entry.getValue())
                            .append("[stock=")
                            .append(cone.usableStock[lu])
                            .append(",tier=")
                            .append(cone.tier[lu])
                            .append(",activeProds=")
                            .append(activeProds)
                            .append(",graphProds=")
                            .append(graph.producersOf(rk).size())
                            .append(",inScc=")
                            .append(graph.sccTopology().isInNonTrivialScc(rk))
                            .append(",acq=")
                            .append(cone.acquireOption[lu] != null)
                            .append("]");
                } else {
                    unmetDetail.append(rk).append("=").append(entry.getValue()).append("[notInCone]");
                }
            }
            String lpDiagSummary = "";
            if (!lpAttemptDiagnostics.isEmpty()) {
                var first = lpAttemptDiagnostics.get(0);
                lpDiagSummary = " lpDiag[0]={preset=" + first.preset()
                        + ",lastResort=" + first.allowLastResort()
                        + ",cutRound=" + first.cutRound()
                        + ",dims=" + first.lpRows() + "x" + first.lpCols()
                        + ",lpStatus=" + first.lpStatus()
                        + ",pivots=" + first.lpPivots()
                        + ",p1Obj=" + first.phaseOneObjective()
                        + ",maxBasic=" + first.maxAbsBasic()
                        + ",sched=" + first.schedOutcome()
                        + ",victim=" + first.cutVictimRecipe()
                        + ",farkasTop=" + (first.topFarkasRows().isEmpty() ? "[]" : first.topFarkasRows().get(0))
                        + "}";
            }
            logger.warn(
                "Planning produced no feasible plan for targets={} (reachable={}, nodes={}, rawCandidates={}, unmet=[{}]){}",
                request.targets(),
                targetsReachable,
                cone.nodeCount,
                rawCandidates.size(),
                unmetDetail,
                lpDiagSummary
            );
            Optional<ConflictDiagnosis> conflict = conflictDiagnoser.diagnose(request, cone, unmetReasons, workBudget);
            PlanningStatus status;
            if (conflict.isPresent()) {
                status = PlanningStatus.infeasibleByHumanRules;
            } else if (cone.truncatedByBudget || workBudget.hardTimeHit() || workBudget.workCapHit()) {
                status = PlanningStatus.noPlanWithinBudget;
            } else {
                status = PlanningStatus.provenInfeasible;
            }
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            PlanningDiagnostics diag = new PlanningDiagnostics(
                elapsedMs,
                cone.nodeCount,
                cone.recipeCount,
                cone.collapsedOrCandidates,
                coupledEvaluated,
                cone.truncatedByBudget,
                conflict,
                unmetReasons
            );
            PlanningResult failResult = new PlanningResult(status, List.of(), List.of(), List.of(), diag);
            PlanningTraceRecorder.record(
                graph,
                request,
                cone,
                targetsReachable,
                rawCandidates.size(),
                verifierRejections,
                failResult,
                false,
                lpAttemptDiagnostics
            );
            return failResult;
        }

        List<ProductionPlan> promptBasis = !selectedFeasible.isEmpty() ? selectedFeasible : selectedConditional;
        List<DecisionPrompt> prompts = detectAllPrompts(
            request,
            promptBasis,
            cone,
            dismissedPromptIds,
            querySeq,
            machineClasses
        );

        PlanningStatus status = !selectedFeasible.isEmpty()
                ? PlanningStatus.feasible
                : PlanningStatus.conditional;

        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        PlanningDiagnostics diag = new PlanningDiagnostics(
            elapsedMs,
            cone.nodeCount,
            cone.recipeCount,
            cone.collapsedOrCandidates,
            coupledEvaluated,
            cone.truncatedByBudget || !refinedFully,
            Optional.empty(),
            Map.of()
        );
        PlanningResult okResult = new PlanningResult(status, selectedFeasible, selectedConditional, prompts, diag);
        if (PlanningTraceRecorder.shouldRecord(status)) {
            PlanningTraceRecorder.record(
                graph,
                request,
                cone,
                targetsReachable,
                rawCandidates.size(),
                verifierRejections,
                okResult,
                false,
                lpAttemptDiagnostics
            );
        }
        return okResult;
    }

    private List<DecisionPrompt> detectAllPrompts(
        PlanningRequest request,
        List<ProductionPlan> promptBasis,
        ConeModel cone,
        Set<String> dismissedPromptIds,
        long querySeq,
        Map<MachineEntry, MachineReadiness.Classification> machineClasses
    ) {
        List<DecisionPrompt> basePrompts;
        synchronized (suppressionLedger) {
            basePrompts = promptDetector.detect(
                request,
                promptBasis,
                cone.toQuerySubgraph(),
                graph,
                dismissedPromptIds,
                suppressionLedger,
                querySeq,
                machineClasses
            );
        }
        if (decisionDetectors.isEmpty() || request.budget().maxDecisionPrompts() <= 0) {
            return basePrompts;
        }
        Map<String, DecisionPrompt> merged = new LinkedHashMap<>();
        for (DecisionPrompt p : basePrompts) {
            merged.put(p.promptId(), p);
        }
        for (DecisionDetectorExtension ext : decisionDetectors) {
            try {
                List<DecisionPrompt> extPrompts = ext.detect(request, promptBasis, graph);
                if (extPrompts == null) continue;
                for (DecisionPrompt p : extPrompts) {
                    if (p == null || dismissedPromptIds.contains(p.promptId())) continue;
                    synchronized (suppressionLedger) {
                        if (suppressionLedger.isSuppressed(p.questionKey(), querySeq)) {
                            continue;
                        }
                    }
                    merged.putIfAbsent(p.promptId(), p);
                }
            } catch (RuntimeException ignored) {}
        }
        List<DecisionPrompt> all = new ArrayList<>(merged.values());
        all.sort(
            Comparator.comparingDouble((DecisionPrompt p) -> p.voiEstimate().netEvsiSeconds()).reversed()
                    .thenComparing(Comparator.comparingDouble(DecisionPrompt::leverageScore).reversed())
                    .thenComparingInt(p -> p.kind().ordinal())
                    .thenComparing(DecisionPrompt::promptId)
        );
        int limit = request.budget().maxDecisionPrompts();
        List<DecisionPrompt> deduped = new ArrayList<>(Math.min(limit, all.size()));
        Set<String> seenSubjects = new LinkedHashSet<>();
        for (DecisionPrompt p : all) {
            String canonical = DecisionPointDetector.canonicalSubjectKey(p, graph);
            if (!canonical.isEmpty() && !seenSubjects.add(canonical)) {
                continue;
            }
            deduped.add(p);
            if (deduped.size() >= limit) {
                break;
            }
        }
        return List.copyOf(deduped);
    }

    private List<ProductionPlan> selectWithConditionedFrontier(
        List<ProductionPlan> pool,
        double scaleA,
        PlanningRequest request
    ) {
        double[] refScales = {scaleA, scaleA, scaleA, scaleA, scaleA, 2.0};
        var sel = ConditionedFrontierSelector.select(
            pool,
            refScales,
            ConditionedFrontierSelector.defaultBoxEpsilon,
            request.budget().maxReturnedPlans(),
            graph,
            request.context().guidance()
        );
        return sel.selectedTopK().isEmpty() ? paretoSelector.select(pool, request) : sel.selectedTopK();
    }

    private double computeHabitBiasSeconds(ProductionPlan plan, PlanningContext context) {
        if (scoringContributors.isEmpty()) {
            return 0.0;
        }
        double total = 0.0;
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep cs) {
                total += recipeBias(cs, context);
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    total += recipeBias(inner, context);
                }
            } else if (step instanceof AcquireStep ac) {
                for (ScoringContributor contributor : scoringContributors) {
                    try {
                        double bias = contributor.resourceSoftBiasSeconds(ac.resource(), context);
                        if (Double.isFinite(bias) && bias > 0.0) {
                            total += bias;
                        }
                    } catch (RuntimeException ignored) {}
                }
            }
        }
        return total;
    }

    private double recipeBias(CraftStep cs, PlanningContext context) {
        Optional<CompiledRecipe> rec = graph.recipeByKey(cs.recipeKey());
        if (rec.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (ScoringContributor contributor : scoringContributors) {
            try {
                double bias = contributor.recipeSoftBiasSeconds(rec.get(), context);
                if (Double.isFinite(bias) && bias > 0.0) {
                    sum += bias;
                }
            } catch (RuntimeException ignored) {}
        }
        return sum;
    }

    private double computeTrustRiskSeconds(ProductionPlan plan, HumanGuidanceView guidance) {
        double risk = 0.0;
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep cs) {
                risk += craftTrustRisk(cs, cs.batches(), guidance);
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    long totalBatches = SafeMath.mulSaturating(inner.batches(), cl.iterations());
                    risk += craftTrustRisk(inner, totalBatches, guidance);
                }
            }
        }
        return risk;
    }

    private double craftTrustRisk(CraftStep cs, long batches, HumanGuidanceView guidance) {
        if (guidance.isRecipeTrusted(cs.recipeKey())) {
            return 0.0;
        }
        Optional<CompiledRecipe> rec = graph.recipeByKey(cs.recipeKey());
        if (rec.isEmpty()) {
            return 0.0;
        }
        double deficit = Math.max(0.0, 1.0 - rec.get().structuralFidelity());
        return deficit > 0.0 ? deficit * 15.0 * Math.min(10L, batches) : 0.0;
    }

    private List<String> collectMissingEvidence(ProductionPlan plan, HumanGuidanceView guidance) {
        List<String> missing = new ArrayList<>();
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep cs) {
                checkCraftEvidence(cs, guidance, missing);
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    checkCraftEvidence(inner, guidance, missing);
                }
            }
        }
        return missing;
    }

    private void checkCraftEvidence(CraftStep cs, HumanGuidanceView guidance, List<String> missing) {
        if (guidance.isRecipeTrusted(cs.recipeKey())) {
            return;
        }
        Optional<CompiledRecipe> rec = graph.recipeByKey(cs.recipeKey());
        if (rec.isPresent() && rec.get().isSuspiciousJei()) {
            missing.add("VERIFY_RECIPE:" + cs.recipeKey().shortString());
        }
    }

    private RegimeSignature buildRegimeSignature(
        ProductionPlan plan,
        Map<MachineEntry, MachineReadiness.Classification> machineClasses
    ) {
        Set<MachineEntry> heavyMach = new LinkedHashSet<>();
        Set<String> clusters = new LinkedHashSet<>();
        Set<String> premises = new LinkedHashSet<>();
        boolean requiresTrip = plan.totalCost().tripActiveSeconds() > 1e-6;

        for (PlanStep step : plan.steps()) {
            if (step instanceof ProvisionMachineStep pm) {
                MachineReadiness.Classification cls = machineClasses.get(pm.machine());
                if (cls == null || cls.readiness() == MachineReadiness.heavyInvestment) {
                    heavyMach.add(pm.machine());
                    premises.add("build_machine:" + pm.machine().canonicalKey());
                }
            } else if (step instanceof CraftStep cs) {
                addTechCluster(cs, clusters);
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    addTechCluster(inner, clusters);
                }
            }
        }
        return new RegimeSignature(heavyMach, clusters, requiresTrip, premises);
    }

    private void addTechCluster(CraftStep cs, Set<String> clusters) {
        Optional<CompiledRecipe> rec = graph.recipeByKey(cs.recipeKey());
        if (rec.isPresent()) {
            String clus = techClusters.clusterOf(rec.get().compactId());
            if (!TechBranchClusterer.sharedCommonCluster.equals(clus)) {
                clusters.add(clus);
            }
        }
    }

    private static Map<MachineEntry, Set<MachineCapabilityId>> collectMachineCapabilities(ConeModel cone) {
        if (cone.recipeCount == 0) {
            return Map.of();
        }
        Map<MachineEntry, Set<MachineCapabilityId>> map = new HashMap<>();
        for (int r = 0; r < cone.recipeCount; r++) {
            MachineCapabilityId cap = cone.recCapability[r];
            if (cap == null) continue;
            for (MachineEntry m : cone.recCompatMachines[r]) {
                map.computeIfAbsent(m, k -> new LinkedHashSet<>()).add(cap);
            }
        }
        return map;
    }

    private ConeModel getOrExtractCone(PlanningRequest request, WorkBudget workBudget) {
        if (!(request.context().acquisitionOracle() instanceof DefaultAcquisitionOracle dao)) {
            return coneExtractor.extract(request, Set.of(), workBudget);
        }
        PreferenceModifiers modifiers = request.profile().modifiers();
        boolean ignoreStock = modifiers.stockMode() == PreferenceModifiers.StockReferenceMode.ignore;
        ConeCacheKey key = new ConeCacheKey(
            graph.catalogVersion(),
            request.targets(),
            ignoreStock ? Map.of() : request.context().inventory().allUsable(),
            request.context().facilities(),
            request.context().guidance().allRules(),
            request.context().progression(),
            request.budget().maxSubgraphNodes(),
            request.budget().maxSubgraphRecipes(),
            request.budget().maxProducersPerResource(),
            ignoreStock,
            modifiers.forbidFieldTrips(),
            request.profile().maxMachineRecursionDepth(),
            dao
        );
        synchronized (coneCache) {
            ConeModel cached = coneCache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        ConeModel extracted = coneExtractor.extract(request, Set.of(), workBudget);
        if (!extracted.truncatedByBudget) {
            synchronized (coneCache) {
                coneCache.put(key, extracted);
            }
        }
        return extracted;
    }

    private Set<ComponentStackKey> collectMissingCraftableMachines(
        List<ProductionPlan> candidates,
        ConeModel cone,
        HumanGuidanceView guidance
    ) {
        Set<ComponentStackKey> missing = new LinkedHashSet<>();
        for (ProductionPlan plan : candidates) {
            for (PlanStep step : plan.steps()) {
                if (step instanceof ProvisionMachineStep pm && !pm.craftedByPredecessorSteps()) {
                    Optional<ComponentStackKey> mkOpt = pm.machine().contentKey();
                    if (mkOpt.isEmpty()) {
                        continue;
                    }
                    ComponentStackKey mk = mkOpt.get();
                    if (cone.localRes(mk) >= 0) {
                        continue;
                    }
                    if (guidance.isResourceBanned(mk) || guidance.isResourceTreatedAsBase(mk)) {
                        continue;
                    }
                    if (!graph.producersOf(mk).isEmpty()) {
                        missing.add(mk);
                    }
                }
            }
        }
        return missing;
    }

    private static boolean areAllTargetsReachable(ConeModel cone, PlanningRequest request) {
        for (TargetDemand td : request.targets()) {
            int u = cone.localRes(td.resource());
            if (u < 0 || cone.tier[u] >= ConeModel.infTier) {
                return false;
            }
        }
        return true;
    }

    private static void collectUnreachableReasons(
        ConeModel cone,
        PlanningRequest request,
        Map<ComponentStackKey, String> unmetReasons
    ) {
        for (TargetDemand td : request.targets()) {
            int u = cone.localRes(td.resource());
            if (u < 0) {
                unmetReasons.putIfAbsent(
                    td.resource(),
                    cone.truncatedByBudget ? PlanningFailureReasons.reasonBudgetTruncated : PlanningFailureReasons.reasonNoSource
                );
                continue;
            }
            if (cone.tier[u] < ConeModel.infTier) {
                continue;
            }
            if (cone.bannedRes[u]) {
                unmetReasons.putIfAbsent(td.resource(), PlanningFailureReasons.reasonResourceBanned);
                continue;
            }
            if (cone.blockingRuleIds.containsKey(td.resource())) {
                unmetReasons.putIfAbsent(td.resource(), PlanningFailureReasons.reasonHumanRule);
                continue;
            }
            // Walk extracted recipes in the cone from the unreachable target to surface the actual
            // missing leaf ingredient(s) rather than only reporting the top-level target.
            int before = unmetReasons.size();
            collectUnreachableLeafCauses(cone, u, unmetReasons);
            if (unmetReasons.size() == before) {
                unmetReasons.putIfAbsent(
                    td.resource(),
                    cone.truncatedByBudget ? PlanningFailureReasons.reasonBudgetTruncated : PlanningFailureReasons.reasonNoSource
                );
            }
        }
    }

    private static void collectUnreachableLeafCauses(
        ConeModel cone,
        int rootU,
        Map<ComponentStackKey, String> unmetReasons
    ) {
        // Index all extracted recipes by their outputs (including inactive ones whose inputs had infTier).
        Map<Integer, List<Integer>> extractedProds = new HashMap<>();
        for (int r = 0; r < cone.recipeCount; r++) {
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                extractedProds.computeIfAbsent(cone.outRes[oi], ignored -> new ArrayList<>(2)).add(r);
            }
        }
        ArrayDeque<Integer> q = new ArrayDeque<>();
        boolean[] visited = new boolean[cone.nodeCount];
        q.add(rootU);
        visited[rootU] = true;
        int foundLeaves = 0;
        while (!q.isEmpty() && foundLeaves < 4) {
            int cur = q.poll();
            ComponentStackKey rk = cone.resKeys[cur];
            List<Integer> prods = extractedProds.get(cur);
            if (prods == null || prods.isEmpty()) {
                String reason = cone.bannedRes[cur]
                        ? PlanningFailureReasons.reasonResourceBanned
                        : (cone.blockingRuleIds.containsKey(rk)
                                ? PlanningFailureReasons.reasonHumanRule
                                : (cone.truncatedByBudget && !cone.graph.producersOf(rk).isEmpty()
                                        ? PlanningFailureReasons.reasonBudgetTruncated
                                        : PlanningFailureReasons.reasonNoSource));
                unmetReasons.putIfAbsent(rk, reason);
                foundLeaves++;
                continue;
            }
            boolean pushedAny = false;
            for (int r : prods) {
                var rec = cone.recObjects[r];
                for (var slot : rec.inputs()) {
                    boolean anyReachable = false;
                    List<Integer> unreachableCands = new ArrayList<>();
                    for (ComponentStackKey cand : slot.candidates()) {
                        int cu = cone.localRes(cand);
                        if (cu >= 0) {
                            if (cone.tier[cu] < ConeModel.infTier) {
                                anyReachable = true;
                                break;
                            }
                            unreachableCands.add(cu);
                        }
                    }
                    if (!anyReachable) {
                        for (int cu : unreachableCands) {
                            if (!visited[cu]) {
                                visited[cu] = true;
                                q.add(cu);
                                pushedAny = true;
                            }
                        }
                    }
                }
            }
            if (!pushedAny && cur != rootU) {
                unmetReasons.putIfAbsent(
                    rk,
                    cone.truncatedByBudget ? PlanningFailureReasons.reasonBudgetTruncated : PlanningFailureReasons.reasonNoSource
                );
                foundLeaves++;
            }
        }
    }

    private static String describeRejectionDetails(ProductionPlan plan, List<String> violations) {
        if (violations.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String v : violations) {
            if (shown >= 3) break;
            String[] parts = v.split(":");
            if (parts.length < 2) continue;
            String sid = parts[1];
            for (PlanStep step : plan.steps()) {
                if (step.stepId().equals(sid)) {
                    if (step instanceof CraftStep cs) {
                        sb.append(" [").append(sid).append("=")
                                .append(cs.recipeKey().shortString())
                                .append(" cats=").append(cs.catalystBindings())
                                .append(" mach=").append(cs.chosenMachine().map(MachineEntry::canonicalKey).orElse("hand"))
                                .append(']');
                        shown++;
                    } else if (step instanceof CycleLoopStep loop) {
                        sb.append(" [").append(sid).append("=cycle:").append(loop.macroKey().macroId()).append(']');
                        shown++;
                    }
                    break;
                }
            }
        }
        return sb.toString();
    }

    private record ConeCacheKey(
        long graphVersion,
        List<TargetDemand> targets,
        Map<ComponentStackKey, Long> usableStock,
        FacilitySnapshot facilities,
        List<GuidanceRule> rules,
        ProgressionState progression,
        int maxSubgraphNodes,
        int maxSubgraphRecipes,
        int maxProducersPerResource,
        boolean ignoreStock,
        boolean forbidFieldTrips,
        int maxMachineRecursionDepth,
        DefaultAcquisitionOracle oracle
    ) {}
}
