package dev.vfyjxf.cirrus.production.session;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DecisionOption;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RejectStepFeedback;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningService;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.engine.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolverBackend;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Clean {@link PlanningService} implementation powered 100% by the next-generation
 * {@code dev.vfyjxf.cirrus.production.*} engine ({@link AnalyzedProductionModel} +
 * {@link UnifiedProductionSolver} + {@link PlanMaterializer}).
 *
 * <p>Allows the entire Cirrus workbench UI (DAG canvas, Co-Pilot decision cards, preparation ledger,
 * execution checklist, JEI bookmarks) to run directly on the unified algebraic + exact MIP engine.
 */
public final class ProductionPlanningService implements PlanningService {

    private final AnalyzedProductionModel model;
    private final ProductionBeliefStore sharedBeliefStore;
    private final SolverBackend backend;
    private final UnifiedProductionSolver solver = new UnifiedProductionSolver();
    private final PlanMaterializer materializer = new PlanMaterializer();
    private final @Nullable ProductionRuntimeHost telemetrySink;
    private final @Nullable CompiledRecipeGraph compiledView;
    private volatile @Nullable CachedReachability cachedReachability;

    private record CachedReachability(
        ProductionBeliefSnapshot belief,
        boolean allowSalvage,
        BeliefReachabilityIndex index
    ) {}

    public ProductionPlanningService(AnalyzedProductionModel model, ProductionBeliefStore sharedBeliefStore) {
        this(model, sharedBeliefStore, new PureJavaMipBackend(), ProductionRuntimeHost.shared(), null);
    }

    public ProductionPlanningService(
        AnalyzedProductionModel model,
        ProductionBeliefStore sharedBeliefStore,
        @Nullable CompiledRecipeGraph compiledView
    ) {
        this(model, sharedBeliefStore, new PureJavaMipBackend(), ProductionRuntimeHost.shared(), compiledView);
    }

    public ProductionPlanningService(
        AnalyzedProductionModel model,
        ProductionBeliefStore sharedBeliefStore,
        SolverBackend backend,
        @Nullable ProductionRuntimeHost telemetrySink
    ) {
        this(model, sharedBeliefStore, backend, telemetrySink, null);
    }

    public ProductionPlanningService(
        AnalyzedProductionModel model,
        ProductionBeliefStore sharedBeliefStore,
        SolverBackend backend,
        @Nullable ProductionRuntimeHost telemetrySink,
        @Nullable CompiledRecipeGraph compiledView
    ) {
        this.model = Objects.requireNonNull(model, "model");
        this.sharedBeliefStore = Objects.requireNonNull(sharedBeliefStore, "sharedBeliefStore");
        this.backend = Objects.requireNonNull(backend, "backend");
        this.telemetrySink = telemetrySink;
        this.compiledView = compiledView;
    }

    @Override
    public PlanningResult planOnce(PlanningRequest request) {
        Objects.requireNonNull(request, "request");
        ProductionBeliefSnapshot belief = buildBeliefSnapshot(request, sharedBeliefStore.snapshot(), List.of());
        return solveAndAdapt(request, belief).result();
    }

    @Override
    public PlanningSession openSession(PlanningRequest initialRequest) {
        Objects.requireNonNull(initialRequest, "initialRequest");
        return new Session(initialRequest);
    }

    private record AdaptedSolve(
        PlanningResult result,
        MaterializedProductionPlan rawPlan,
        Map<String, List<DecisionOption>> promptOptionsById,
        Map<String, CompiledRecipeKey> recipeByStepId
    ) {}

    private AdaptedSolve solveAndAdapt(PlanningRequest request, ProductionBeliefSnapshot belief) {
        BeliefReachabilityIndex index = getOrBuildReachability(belief, true);
        ProductionQuery query = buildQuery(request);
        SolvedFlowResult flow = solver.solve(index, query, backend);
        MaterializedProductionPlan plan = materializer.materialize(model, belief, query, flow);
        if (telemetrySink != null) {
            telemetrySink.recordLatestPlan(plan);
        }
        AdaptedSolve adapted = adaptToPlanningResult(request, plan);
        if (PlanningTraceRecorder.mode() != PlanningTraceRecorder.Mode.off) {
            PlanningTraceRecorder.recordExternal(
                request,
                adapted.result(),
                buildTracePayload(request, belief, flow, plan, adapted.result()),
                compiledView
            );
        }
        return adapted;
    }

    private JsonObject buildTracePayload(
        PlanningRequest request,
        ProductionBeliefSnapshot belief,
        SolvedFlowResult flow,
        MaterializedProductionPlan plan,
        PlanningResult adaptedResult
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("engine", "production_v2");

        JsonObject modelObj = new JsonObject();
        modelObj.addProperty("rawResources", model.universe().resourceCount());
        modelObj.addProperty("quotientClasses", model.quotientGraph().classCount());
        modelObj.addProperty("rawRecipes", model.universe().recipeCount());
        modelObj.addProperty("quotientRecipes", model.quotientGraph().recipeCount());
        modelObj.addProperty("worldTruthSources", model.universe().worldTruth().worldSources().size());
        modelObj.addProperty("completeWorldTruth", model.universe().metadataAvailability().hasWorldTruth());
        modelObj.addProperty("wormholeSystems", model.wormholeAnalysis().detectedWormholes().size());
        modelObj.addProperty("mandatoryBreeders", model.conservationAnalysis().mandatoryBreederSccs().size());
        modelObj.addProperty("thermoAnomalies", model.conservationAnalysis().findings().size());
        root.add("model", modelObj);

        JsonObject beliefObj = new JsonObject();
        beliefObj.addProperty("ownedStockCount", belief.ownedStock().size());
        beliefObj.addProperty("ownedFacilityCount", belief.ownedFacilities().size());
        beliefObj.addProperty("confirmedWorldSources", belief.confirmedWorldSources().size());
        beliefObj.addProperty("blockedWorldSources", belief.blockedWorldSources().size());
        beliefObj.addProperty("bannedResources", belief.bannedResources().size());
        beliefObj.addProperty("enabledWormholes", belief.enabledWormholeIds().size());
        beliefObj.addProperty("bannedRecipes", belief.bannedRecipes().size());
        beliefObj.addProperty("pinnedRecipes", belief.pinnedRecipes().size());
        if (!belief.bannedResources().isEmpty()) {
            JsonArray bannedArr = new JsonArray();
            for (ComponentStackKey key : belief.bannedResources()) {
                bannedArr.add(key.displayId());
            }
            beliefObj.add("bannedResourceIds", bannedArr);
        }
        root.add("belief", beliefObj);

        SolvedFlowResult.SolveTelemetry t = flow.telemetry();
        JsonObject solverObj = new JsonObject();
        solverObj.addProperty("status", flow.status().name());
        solverObj.addProperty("detail", flow.detail());
        solverObj.addProperty("backendId", t.backendId());
        if (Double.isFinite(flow.objectiveValue())) {
            solverObj.addProperty("objective", flow.objectiveValue());
        }
        solverObj.addProperty("totalMicros", t.totalMicros());
        solverObj.addProperty("reachabilityMicros", t.reachabilityMicros());
        solverObj.addProperty("phaseAMicros", t.phaseAMicros());
        solverObj.addProperty("pricingMicros", t.pricingMicros());
        solverObj.addProperty("phaseBMipMicros", t.phaseBMipMicros());
        solverObj.addProperty("rmpRows", t.rmpRows());
        solverObj.addProperty("rmpCols", t.rmpCols());
        solverObj.addProperty("rmpBinaryVars", t.rmpBinaryVars());
        solverObj.addProperty("pricingRounds", t.pricingRounds());
        solverObj.addProperty("pricedColumnsAdded", t.pricedColumnsAdded());
        solverObj.addProperty("totalLpSolves", t.totalLpSolves());
        solverObj.addProperty("totalSimplexPivots", t.totalSimplexPivots());
        solverObj.addProperty("irlpRounds", t.irlpRounds());
        solverObj.addProperty("branchNodesExplored", t.branchNodesExplored());
        solverObj.addProperty("maxLpConservationResidual", t.maxLpConservationResidual());
        root.add("solver", solverObj);

        ConservationAudit audit = plan.conservationAudit();
        JsonObject consObj = new JsonObject();
        consObj.addProperty("transientExactConserved", audit.transientExactConserved());
        consObj.addProperty("maxTransientError", audit.maxTransientError());
        consObj.addProperty("steadyConserved", audit.steadyConserved());
        consObj.addProperty("maxSteadyResidual", audit.maxSteadyResidual());
        root.add("conservation", consObj);

        JsonObject summaryObj = new JsonObject();
        summaryObj.addProperty("transientSteps", plan.transientSteps().size());
        summaryObj.addProperty("newFacilitiesToBuild", plan.newFacilitiesToBuild().size());
        summaryObj.addProperty("worldResourcesAcquired", plan.worldResourcesAcquired().size());
        summaryObj.addProperty("assumedResources", plan.assumedResources().size());
        summaryObj.addProperty("blockerCount", plan.blockerDecisions().size());
        ProductionPlan emittedPlan = !adaptedResult.paretoPlans().isEmpty()
                ? adaptedResult.paretoPlans().getFirst()
                : (!adaptedResult.conditionalPlans().isEmpty() ? adaptedResult.conditionalPlans().getFirst() : null);
        if (emittedPlan != null) {
            JsonArray targetStepArr = new JsonArray();
            boolean allVisible = true;
            for (TargetDemand td : request.targets()) {
                ComponentStackKey targetKey = td.resource();
                String matchedId = findStepProducingTarget(emittedPlan.steps(), targetKey, model.universe());
                if (matchedId != null) {
                    targetStepArr.add(matchedId);
                } else {
                    allVisible = false;
                }
            }
            summaryObj.addProperty("allTargetsVisible", allVisible);
            summaryObj.add("targetStepIds", targetStepArr);
        }
        root.add("planSummary", summaryObj);

        if (!plan.blockerDecisions().isEmpty()) {
            JsonArray blockersArr = new JsonArray();
            for (BlockerDecision bd : plan.blockerDecisions()) {
                JsonObject bo = new JsonObject();
                bo.addProperty("decisionId", bd.decisionId());
                bo.addProperty("kind", bd.kind().name());
                bo.addProperty("summary", bd.summary());
                if (bd.wormholeId() != null) {
                    bo.addProperty("wormholeId", bd.wormholeId());
                }
                bo.addProperty("assumedMacroAmount", bd.assumedMacroAmount());
                JsonArray invArr = new JsonArray();
                for (ComponentStackKey k : bd.involvedResources()) {
                    invArr.add(k.displayId());
                }
                bo.add("involvedResources", invArr);
                blockersArr.add(bo);
            }
            root.add("blockers", blockersArr);
        }

        if (!plan.assumedResources().isEmpty()) {
            JsonObject assumedObj = new JsonObject();
            int count = 0;
            for (Map.Entry<ComponentStackKey, Long> e : plan.assumedResources().entrySet()) {
                if (count++ >= 32) {
                    break;
                }
                assumedObj.addProperty(e.getKey().displayId(), e.getValue());
            }
            root.add("assumedResourcesSample", assumedObj);
        }

        if (!plan.newFacilitiesToBuild().isEmpty()) {
            JsonArray facArr = new JsonArray();
            int count = 0;
            for (ComponentStackKey k : plan.newFacilitiesToBuild()) {
                if (count++ >= 32) {
                    break;
                }
                facArr.add(k.displayId());
            }
            root.add("newFacilitiesSample", facArr);
        }
        if (!plan.worldResourcesAcquired().isEmpty()) {
            JsonObject worldObj = new JsonObject();
            int count = 0;
            for (Map.Entry<ComponentStackKey, Long> e : plan.worldResourcesAcquired().entrySet()) {
                if (count++ >= 48) {
                    break;
                }
                worldObj.addProperty(e.getKey().displayId(), e.getValue());
            }
            root.add("worldAcquiredSample", worldObj);
        }
        return root;
    }

    private BeliefReachabilityIndex getOrBuildReachability(ProductionBeliefSnapshot belief, boolean allowSalvage) {
        CachedReachability cached = cachedReachability;
        if (cached != null && cached.allowSalvage() == allowSalvage && cached.belief().equals(belief)) {
            return cached.index();
        }
        BeliefReachabilityIndex fresh = new BeliefReachabilityIndex(model, belief, allowSalvage);
        cachedReachability = new CachedReachability(belief, allowSalvage, fresh);
        return fresh;
    }

    private static ProductionQuery buildQuery(PlanningRequest request) {
        ProductionQuery.Builder qb = ProductionQuery.builder()
                .objectiveProfile(mapObjectiveProfile(request.profile()));
        for (TargetDemand td : request.targets()) {
            qb.addTransientDemand(td.resource(), td.amount());
        }
        return qb.build();
    }

    private static ObjectiveProfile mapObjectiveProfile(PlanningProfile profile) {
        return switch (profile.profileId()) {
            case "minimal_new_machines" -> ObjectiveProfile.minimalNewMachines;
            case "fast_craft", "minimal_steps" -> ObjectiveProfile.minimalSteps;
            case "conserve_materials", "minimal_raw_resources" -> ObjectiveProfile.minimalRawResources;
            default -> ObjectiveProfile.balanced;
        };
    }

    private static ProductionBeliefSnapshot buildBeliefSnapshot(
        PlanningRequest request,
        ProductionBeliefSnapshot sharedSnap,
        List<GuidanceRule> extraSessionRules
    ) {
        ProductionBeliefSnapshot.Builder b = sharedSnap.toBuilder();
        PlanningContext ctx = request.context();

        // 1. Live inventory stock (available minus reserved).
        InventorySnapshot inv = ctx.inventory();
        StockLedger avail = inv.available();
        StockLedger resv = inv.reserved();
        for (Map.Entry<ComponentStackKey, Long> e : avail.entries().entrySet()) {
            long net = e.getValue() - resv.amountOf(e.getKey());
            if (net > 0L) {
                b.putOwnedStock(e.getKey(), Math.max(sharedSnap.ownedStockAmount(e.getKey()), net));
            }
        }

        // 2. Owned facilities from FacilitySnapshot.
        FacilitySnapshot fac = ctx.facilities();
        for (OwnedMachineGroup grp : fac.ownedMachines()) {
            int count = Math.max(1, grp.count());
            grp.machine().contentKey()
                    .ifPresent(k -> b.putOwnedFacilityCount(k, Math.max(sharedSnap.ownedFacilityCount(k), count)));
        }

        // 3. Guidance rules (persisted + session + interactive refinements).
        List<GuidanceRule> allRules = new ArrayList<>();
        allRules.addAll(ctx.guidance().allRules());
        allRules.addAll(extraSessionRules);
        for (GuidanceRule rule : allRules) {
            applyGuidanceRule(rule, b);
        }
        return b.build();
    }

    private static void applyGuidanceRule(GuidanceRule rule, ProductionBeliefSnapshot.Builder b) {
        if (rule instanceof ResourceRule rr) {
            if (rr.treatAsFreeBaseSource() || rr.strength() == RuleStrength.hardPin) {
                b.confirmWorldSource(rr.resource());
            } else if (rr.strength() == RuleStrength.hardBan) {
                b.banResource(rr.resource());
            }
        } else if (rule instanceof MachineRule mr) {
            mr.machine().contentKey().ifPresent(k -> {
                if (mr.strength() == RuleStrength.hardPin || mr.strength() == RuleStrength.softPrefer) {
                    b.putOwnedFacilityCount(k, 1);
                } else if (mr.strength() == RuleStrength.hardBan) {
                    b.banResource(k);
                }
            });
        } else if (rule instanceof SystemRule sr) {
            if (sr.optInEnabled() || sr.strength() == RuleStrength.hardPin) {
                b.enableWormhole(sr.systemId().toString());
                b.preferSystem(sr.systemId());
            } else if (sr.strength() == RuleStrength.hardBan || sr.strength() == RuleStrength.softPenalize) {
                b.avoidSystem(sr.systemId());
            }
        } else if (rule instanceof ModNamespaceRule mnr) {
            if (mnr.strength() == RuleStrength.hardPin || mnr.strength() == RuleStrength.softPrefer) {
                b.enableWormhole("ns:" + mnr.modNamespace());
            }
        } else if (rule instanceof RecipeRule rr) {
            if (rr.strength() == RuleStrength.hardPin) {
                b.pinRecipe(rr.recipeKey());
            } else if (rr.strength() == RuleStrength.softPrefer) {
                b.preferRecipe(rr.recipeKey());
            } else if (rr.strength() == RuleStrength.hardBan || rr.strength() == RuleStrength.softPenalize) {
                b.banRecipe(rr.recipeKey());
            }
        }
    }

    private AdaptedSolve adaptToPlanningResult(PlanningRequest request, MaterializedProductionPlan plan) {
        Map<String, List<DecisionOption>> promptOptionsById = new LinkedHashMap<>();
        List<DecisionPrompt> prompts = buildDecisionPrompts(plan.blockerDecisions(), promptOptionsById);

        Map<String, CompiledRecipeKey> recipeByStepId = new LinkedHashMap<>();
        long elapsedMs = Math.max(0L, plan.telemetry().totalMicros() / 1_000L);
        PlanningDiagnostics diag = new PlanningDiagnostics(
            elapsedMs,
            plan.telemetry().rmpRows(),
            plan.telemetry().rmpCols(),
            0,
            0,
            plan.status() == SolvedFlowResult.Status.budgetExceeded,
            Optional.empty(),
            Map.of()
        );

        if (!plan.isFeasible()) {
            PlanningStatus st = plan.status() == SolvedFlowResult.Status.budgetExceeded
                    ? PlanningStatus.noPlanWithinBudget
                    : PlanningStatus.provenInfeasible;
            return new AdaptedSolve(
                new PlanningResult(st, List.of(), List.of(), prompts, diag),
                plan,
                promptOptionsById,
                recipeByStepId
            );
        }

        // Two-pass exact DAG wiring (eliminates floating intra-class conversion nodes, floating
        // ProvisionMachineStep leaves, and out-of-order facility edges):
        //   Pass 1: assign stable stepIds to all AcquireSteps, CraftSteps, and ProvisionMachineSteps
        //           and index ALL concrete producers before wiring any dependency edges.
        //   Pass 2: wire exact inputs -> producerStep AND CraftStep.chosenMachine -> ProvisionMachineStep
        //           (or acquiring/crafting producer), breaking any rare feedback back-edge cleanly.
        Map<ComponentStackKey, Long> toAcquire = new TreeMap<>();
        List<AcquireStep> acquireSteps = new ArrayList<>();
        Map<ComponentStackKey, List<String>> craftProducersByRes = new LinkedHashMap<>();
        Map<ComponentStackKey, List<String>> acquireProducersByRes = new LinkedHashMap<>();
        Map<ComponentStackKey, String> primaryProducerByRes = new LinkedHashMap<>();

        int acqIdx = 0;
        for (Map.Entry<ComponentStackKey, Long> e : plan.worldResourcesAcquired().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            toAcquire.merge(e.getKey(), e.getValue(), Long::sum);
            String stepId = "acq_" + (acqIdx++);
            acquireSteps.add(
                new AcquireStep(
                    stepId,
                    List.of(),
                    e.getKey(),
                    e.getValue(),
                    AcquisitionKind.manualGather,
                    new CostVector(0.5, 0.0, 0.0, 0.0, 1.0, 0.5)
                )
            );
            acquireProducersByRes.computeIfAbsent(e.getKey(), k -> new ArrayList<>(1)).add(stepId);
            primaryProducerByRes.putIfAbsent(e.getKey(), stepId);
        }
        for (Map.Entry<ComponentStackKey, Long> e : plan.assumedResources().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            toAcquire.merge(e.getKey(), e.getValue(), Long::sum);
            String stepId = "acq_assumed_" + (acqIdx++);
            acquireSteps.add(
                new AcquireStep(
                    stepId,
                    List.of(),
                    e.getKey(),
                    e.getValue(),
                    AcquisitionKind.manualGather,
                    new CostVector(1.0, 0.0, 0.0, 0.0, 5.0, 1.0)
                )
            );
            acquireProducersByRes.computeIfAbsent(e.getKey(), k -> new ArrayList<>(1)).add(stepId);
            primaryProducerByRes.putIfAbsent(e.getKey(), stepId);
        }

        RecipeUniverse universe = model.universe();
        List<TransientStep> tSteps = plan.transientSteps();
        // Identify materialized working-capital cycle loops that will be folded into native CycleLoopSteps.
        List<MaterializedCycleLoop> validLoops = new ArrayList<>(plan.cycleLoops().size());
        Map<Integer, Integer> loopIdxByTransientIdx = new HashMap<>();
        for (MaterializedCycleLoop mcl : plan.cycleLoops()) {
            List<Integer> idxs = mcl.transientStepIndices();
            if (idxs.isEmpty() || mcl.workingSeedAmounts().isEmpty()) {
                continue;
            }
            boolean usable = true;
            for (int si : idxs) {
                if (si < 0 || si >= tSteps.size() || loopIdxByTransientIdx.containsKey(si)) {
                    usable = false;
                    break;
                }
            }
            if (!usable) {
                continue;
            }
            if (idxs.size() == 1) {
                TransientStep only = tSteps.get(idxs.getFirst());
                boolean selfCyclic = false;
                for (ComponentStackKey inKey : only.inputs().keySet()) {
                    if (only.outputs().containsKey(inKey)) {
                        selfCyclic = true;
                        break;
                    }
                }
                if (!selfCyclic) {
                    continue;
                }
            }
            int lIdx = validLoops.size();
            validLoops.add(mcl);
            for (int si : idxs) {
                loopIdxByTransientIdx.put(si, lIdx);
            }
        }

        String[] craftStepIds = new String[tSteps.size()];
        for (int i = 0; i < tSteps.size(); i++) {
            String stepId = "craft_" + i;
            craftStepIds[i] = stepId;
            if (loopIdxByTransientIdx.containsKey(i)) {
                continue;
            }
            TransientStep ts = tSteps.get(i);
            UniverseRecipe ur = universe.recipeByKey(ts.recipeKey());
            Set<ComponentStackKey> pureContainerReturns = null;
            if (ur != null && !ur.containerReturns().isEmpty()) {
                pureContainerReturns = new LinkedHashSet<>(ur.containerReturns().size() * 2);
                for (RecipeUniverse.ContainerReturnSlot ret : ur.containerReturns()) {
                    pureContainerReturns.add(universe.resourceOf(ret.resourceId()));
                }
                for (RecipeUniverse.ProducedOutputSlot out : ur.outputs()) {
                    pureContainerReturns.remove(universe.resourceOf(out.resourceId()));
                }
            }
            for (ComponentStackKey outKey : ts.outputs().keySet()) {
                if (pureContainerReturns != null && pureContainerReturns.contains(outKey)) {
                    // Pure crafting remainder (e.g. empty bucket / glass bottle): do NOT index as a
                    // primary causal producer so bucket-filling steps never depend backwards on their consumers!
                    primaryProducerByRes.putIfAbsent(outKey, stepId);
                } else {
                    craftProducersByRes.computeIfAbsent(outKey, k -> new ArrayList<>(2)).add(stepId);
                    primaryProducerByRes.put(outKey, stepId);
                }
            }
        }

        // Pre-compute loop IDs & net per-iteration deltas so downstream CraftSteps and ProvisionMachineSteps
        // wire cleanly to CycleLoopStep outputs.
        String[] loopStepIds = new String[validLoops.size()];
        long[] loopIterations = new long[validLoops.size()];
        @SuppressWarnings("unchecked")
        Map<ComponentStackKey, Long>[] loopNetDeltas = new Map[validLoops.size()];
        for (int li = 0; li < validLoops.size(); li++) {
            MaterializedCycleLoop mcl = validLoops.get(li);
            String loopId = "loop_" + li;
            loopStepIds[li] = loopId;
            long iters = 0L;
            for (int si : mcl.transientStepIndices()) {
                long b = tSteps.get(si).batches();
                iters = iters == 0L ? b : gcdLong(iters, b);
            }
            if (iters <= 0L) {
                iters = 1L;
            }
            loopIterations[li] = iters;
            Map<ComponentStackKey, Long> delta = new LinkedHashMap<>();
            for (int si : mcl.transientStepIndices()) {
                TransientStep ts = tSteps.get(si);
                for (Map.Entry<ComponentStackKey, Long> inE : ts.inputs().entrySet()) {
                    delta.merge(inE.getKey(), -(inE.getValue() / iters), Math::addExact);
                }
                for (Map.Entry<ComponentStackKey, Long> outE : ts.outputs().entrySet()) {
                    delta.merge(outE.getKey(), outE.getValue() / iters, Math::addExact);
                }
            }
            delta.entrySet().removeIf(e -> e.getValue() == 0L);
            loopNetDeltas[li] = delta;
            for (Map.Entry<ComponentStackKey, Long> de : delta.entrySet()) {
                if (de.getValue() > 0L) {
                    craftProducersByRes.computeIfAbsent(de.getKey(), k -> new ArrayList<>(2)).add(loopId);
                    primaryProducerByRes.put(de.getKey(), loopId);
                }
            }
        }

        Map<MachineEntry, Integer> machinesToProvision = new LinkedHashMap<>();
        Map<ComponentStackKey, String> facProvisionStepByKey = new LinkedHashMap<>();
        List<ProvisionMachineStep> provisionSteps = new ArrayList<>();
        int facIdx = 0;
        for (ComponentStackKey facKey : plan.newFacilitiesToBuild()) {
            MachineEntry me = MachineEntry.fromKey(facKey);
            machinesToProvision.merge(me, 1, Integer::sum);
            String facStepId = "fac_" + (facIdx++);
            facProvisionStepByKey.putIfAbsent(facKey, facStepId);
            Set<String> facDeps = new LinkedHashSet<>();
            List<String> cProds = craftProducersByRes.get(facKey);
            if (cProds != null) {
                facDeps.addAll(cProds);
            }
            List<String> aProds = acquireProducersByRes.get(facKey);
            if (aProds != null) {
                facDeps.addAll(aProds);
            }
            provisionSteps.add(
                new ProvisionMachineStep(
                    facStepId,
                    List.copyOf(facDeps),
                    me,
                    Optional.empty(),
                    1,
                    !facDeps.isEmpty(),
                    new CostVector(0.0, 0.0, 0.0, 10.0, 0.0, 1.0)
                )
            );
        }

        Map<String, Integer> craftIndexById = new HashMap<>(tSteps.size() * 2);
        for (int i = 0; i < craftStepIds.length; i++) {
            craftIndexById.put(craftStepIds[i], i);
        }
        List<CraftStep> craftSteps = new ArrayList<>(tSteps.size());
        for (int i = 0; i < tSteps.size(); i++) {
            if (loopIdxByTransientIdx.containsKey(i)) {
                continue;
            }
            TransientStep ts = tSteps.get(i);
            String stepId = craftStepIds[i];
            Set<String> deps = new LinkedHashSet<>();
            for (ComponentStackKey inKey : ts.inputs().keySet()) {
                List<String> cProds = craftProducersByRes.get(inKey);
                if (cProds != null) {
                    // Wire every valid craft producer of inKey (including intra-class quotient conversions
                    // appended after the main loop so e.g. gold_ingot_from_nuggets never floats as a sink).
                    boolean addedEarlier = false;
                    for (String p : cProds) {
                        int pIdx = craftIndexById.getOrDefault(p, -1);
                        if (pIdx >= 0 && (pIdx < i || tSteps.get(pIdx).internalQuotientConversion())) {
                            if (!p.equals(stepId)) {
                                deps.add(p);
                                addedEarlier = true;
                            }
                        }
                    }
                    if (!addedEarlier) {
                        for (String p : cProds) {
                            if (!p.equals(stepId)) {
                                deps.add(p);
                            }
                        }
                    }
                }
                List<String> aProds = acquireProducersByRes.get(inKey);
                if (aProds != null) {
                    deps.addAll(aProds);
                }
            }
            UniverseRecipe ur = universe.recipeByKey(ts.recipeKey());
            Map<Integer, SlotBinding> slotBindings = buildSlotBindings(ur, universe, ts.inputs().keySet());
            Map<Integer, ComponentStackKey> catalystBindings = buildCatalystBindings(
                ur,
                universe,
                ts.requiredCatalysts(),
                facProvisionStepByKey
            );
            // Wire every non-consumed catalyst / channel facility used by this recipe to its ProvisionMachineStep
            // (using the exact catalyst resolved by the solver so tiered catalyst pools align 1:1 with zero cycles!).
            for (ComponentStackKey catKey : catalystBindings.values()) {
                String catProv = facProvisionStepByKey.get(catKey);
                if (catProv != null) {
                    deps.add(catProv);
                } else {
                    String catProd = primaryProducerByRes.get(catKey);
                    if (catProd != null && !catProd.equals(stepId)) {
                        deps.add(catProd);
                    }
                }
            }
            for (ComponentStackKey catKey : ts.requiredCatalysts()) {
                String catProv = facProvisionStepByKey.get(catKey);
                if (catProv != null) {
                    deps.add(catProv);
                }
            }
            Optional<MachineEntry> chosenMachine = Optional.empty();
            if (ts.requiredMachine() != null) {
                ComponentStackKey machKey = ts.requiredMachine();
                chosenMachine = Optional.of(MachineEntry.fromKey(machKey));
                // Link CraftStep directly to its ProvisionMachineStep (if newly built) so machine
                // provision cards are wired into the DAG instead of floating as disconnected leaves!
                String facProv = facProvisionStepByKey.get(machKey);
                if (facProv != null) {
                    deps.add(facProv);
                } else {
                    String facProd = primaryProducerByRes.get(machKey);
                    if (facProd != null && !facProd.equals(stepId)) {
                        deps.add(facProd);
                    }
                }
            }
            double waitSec = (ur != null && ur.durationTicks() > 0L)
                    ? (ur.durationTicks() * (double) ts.batches()) / 20.0
                    : 0.0;
            CostVector stepCost = new CostVector(
                ts.internalQuotientConversion() ? 0.1 : 1.0,
                0.0,
                waitSec,
                0.0,
                0.0,
                ts.internalQuotientConversion() ? 0.1 : 1.0
            );
            craftSteps.add(
                new CraftStep(
                    stepId,
                    List.copyOf(deps),
                    ts.recipeKey(),
                    ts.batches(),
                    chosenMachine,
                    false,
                    slotBindings,
                    catalystBindings,
                    stepCost
                )
            );
            recipeByStepId.put(stepId, ts.recipeKey());
        }

        // Build native CycleLoopSteps for every folded working-capital cycle (in exact Petri-Net firing order).
        List<CycleLoopStep> cycleLoopSteps = new ArrayList<>(validLoops.size());
        for (int li = 0; li < validLoops.size(); li++) {
            MaterializedCycleLoop mcl = validLoops.get(li);
            String loopId = loopStepIds[li];
            long iters = loopIterations[li];
            Map<ComponentStackKey, Long> netDelta = loopNetDeltas[li];
            List<Integer> idxs = mcl.transientStepIndices();

            List<CraftStep> template = new ArrayList<>(idxs.size());
            Set<String> loopDeps = new LinkedHashSet<>();
            double totalCraftOps = 0.0;
            double totalWaitSec = 0.0;
            StringBuilder macroSig = new StringBuilder("cycle_");
            for (int ti = 0; ti < idxs.size(); ti++) {
                int si = idxs.get(ti);
                TransientStep ts = tSteps.get(si);
                UniverseRecipe ur = universe.recipeByKey(ts.recipeKey());
                long perIterBatches = Math.max(1L, ts.batches() / iters);
                Map<Integer, SlotBinding> slotBindings = buildSlotBindings(ur, universe, ts.inputs().keySet());
                Map<Integer, ComponentStackKey> catalystBindings = buildCatalystBindings(
                    ur,
                    universe,
                    ts.requiredCatalysts(),
                    facProvisionStepByKey
                );
                for (ComponentStackKey catKey : catalystBindings.values()) {
                    String catProv = facProvisionStepByKey.get(catKey);
                    if (catProv != null) {
                        loopDeps.add(catProv);
                    } else {
                        String catProd = primaryProducerByRes.get(catKey);
                        if (catProd != null && !catProd.equals(loopId)) {
                            loopDeps.add(catProd);
                        }
                    }
                }
                for (ComponentStackKey catKey : ts.requiredCatalysts()) {
                    String catProv = facProvisionStepByKey.get(catKey);
                    if (catProv != null) {
                        loopDeps.add(catProv);
                    }
                }
                Optional<MachineEntry> chosenMachine = Optional.empty();
                if (ts.requiredMachine() != null) {
                    ComponentStackKey machKey = ts.requiredMachine();
                    chosenMachine = Optional.of(MachineEntry.fromKey(machKey));
                    String facProv = facProvisionStepByKey.get(machKey);
                    if (facProv != null) {
                        loopDeps.add(facProv);
                    } else {
                        String facProd = primaryProducerByRes.get(machKey);
                        if (facProd != null && !facProd.equals(loopId)) {
                            loopDeps.add(facProd);
                        }
                    }
                }
                double innerWait = (ur != null && ur.durationTicks() > 0L)
                        ? (ur.durationTicks() * (double) perIterBatches) / 20.0
                        : 0.0;
                totalCraftOps += (double) perIterBatches * iters;
                totalWaitSec += innerWait * iters;
                template.add(
                    new CraftStep(
                        loopId + "_t" + ti,
                        List.of(),
                        ts.recipeKey(),
                        perIterBatches,
                        chosenMachine,
                        false,
                        slotBindings,
                        catalystBindings,
                        new CostVector(1.0, 0.0, innerWait, 0.0, 0.0, 1.0)
                    )
                );
                if (ti > 0) {
                    macroSig.append('|');
                }
                macroSig.append(ts.recipeKey().explicitRecipeId().map(Object::toString).orElse(ts.recipeKey().systemId().toString()));
            }
            // Wire external bootstrap seed producers (e.g. craft_self_amp_bootstrap / craft_cat5_seed_bootstrap / acid seeds)
            // and external net-negative feed producers into loopDeps!
            for (ComponentStackKey seedKey : mcl.workingSeedAmounts().keySet()) {
                List<String> cProds = craftProducersByRes.get(seedKey);
                if (cProds != null) {
                    for (String p : cProds) {
                        if (!p.equals(loopId)) {
                            loopDeps.add(p);
                        }
                    }
                }
                List<String> aProds = acquireProducersByRes.get(seedKey);
                if (aProds != null) {
                    loopDeps.addAll(aProds);
                }
            }
            for (Map.Entry<ComponentStackKey, Long> de : netDelta.entrySet()) {
                if (de.getValue() < 0L) {
                    List<String> cProds = craftProducersByRes.get(de.getKey());
                    if (cProds != null) {
                        for (String p : cProds) {
                            if (!p.equals(loopId)) {
                                loopDeps.add(p);
                            }
                        }
                    }
                    List<String> aProds = acquireProducersByRes.get(de.getKey());
                    if (aProds != null) {
                        loopDeps.addAll(aProds);
                    }
                }
            }
            cycleLoopSteps.add(
                new CycleLoopStep(
                    loopId,
                    List.copyOf(loopDeps),
                    new CompiledCycleMacroKey(macroSig.toString()),
                    iters,
                    mcl.workingSeedAmounts(),
                    template,
                    netDelta,
                    new CostVector(Math.max(1.0, totalCraftOps), 0.0, totalWaitSec, 0.0, 0.0, Math.max(1.0, totalCraftOps))
                )
            );
            if (!template.isEmpty()) {
                recipeByStepId.put(loopId, template.getFirst().recipeKey());
            }
        }

        // Target-presence invariant: every requested target resource MUST be visibly represented
        // in the emitted DAG steps (if a target was 100% satisfied directly from ownedStockUsed
        // without any CraftStep or AcquireStep, surface an explicit baseSupply AcquireStep for it).
        for (TargetDemand td : request.targets()) {
            ComponentStackKey targetKey = td.resource();
            if (craftProducersByRes.containsKey(targetKey) || acquireProducersByRes.containsKey(targetKey)) {
                continue;
            }
            long fromStock = plan.ownedStockUsed().getOrDefault(targetKey, 0L);
            if (fromStock > 0L) {
                String stockStepId = "acq_stock_" + (acqIdx++);
                acquireSteps.add(
                    new AcquireStep(
                        stockStepId,
                        List.of(),
                        targetKey,
                        fromStock,
                        AcquisitionKind.baseSupply,
                        CostVector.zero
                    )
                );
                acquireProducersByRes.computeIfAbsent(targetKey, k -> new ArrayList<>(1)).add(stockStepId);
                primaryProducerByRes.putIfAbsent(targetKey, stockStepId);
            }
        }

        List<PlanStep> rawSteps = new ArrayList<>(
            acquireSteps.size() + provisionSteps.size() + craftSteps.size() + cycleLoopSteps.size()
        );
        rawSteps.addAll(acquireSteps);
        rawSteps.addAll(provisionSteps);
        rawSteps.addAll(craftSteps);
        rawSteps.addAll(cycleLoopSteps);
        List<PlanStep> steps = orderPlanStepsTopologically(rawSteps);

        // Verify every requested target appears in the final emitted step list before declaring success!
        boolean allTargetsVisible = true;
        List<String> certNotes = new ArrayList<>();
        for (TargetDemand td : request.targets()) {
            if (findStepProducingTarget(steps, td.resource(), universe) == null) {
                allTargetsVisible = false;
                certNotes.add("missingTargetStep=" + td.resource().displayId());
            }
        }

        // 4. Surplus byproducts.
        List<ByproductEntry> byproducts = new ArrayList<>();
        for (Map.Entry<ComponentStackKey, Long> e : plan.transientSurplus().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            String prodStep = primaryProducerByRes.getOrDefault(e.getKey(), "craft_0");
            byproducts.add(new ByproductEntry(e.getKey(), e.getValue(), prodStep));
        }

        PreparationSummary prep = new PreparationSummary(
            new StockLedger(plan.ownedStockUsed()),
            new StockLedger(toAcquire),
            machinesToProvision,
            List.of(),
            List.of()
        );
        ConservationAudit audit = plan.conservationAudit();
        if (!audit.transientExactConserved()) {
            certNotes.add("maxTransientError=" + audit.maxTransientError());
        }
        VerificationCertificate cert = new VerificationCertificate(
            audit.transientExactConserved() && audit.steadyConserved() && allTargetsVisible,
            true,
            audit.transientExactConserved() && allTargetsVisible,
            true,
            audit.transientExactConserved(),
            true,
            certNotes
        );
        CostVector totalCost = new CostVector(
            steps.size(),
            0.0,
            0.0,
            machinesToProvision.size() * 10.0,
            toAcquire.size(),
            steps.size()
        );

        boolean conditional = !plan.blockerDecisions().isEmpty();
        List<String> missingKeys = new ArrayList<>(plan.blockerDecisions().size());
        for (BlockerDecision bd : plan.blockerDecisions()) {
            missingKeys.add(bd.decisionId());
        }

        ProductionPlan apiPlan = new ProductionPlan(
            "prod_v2_primary",
            "cirrus.ui.workbench.strategy.balanced",
            steps,
            prep,
            byproducts,
            totalCost,
            cert
        );
        if (conditional) {
            apiPlan = apiPlan.asConditionalDraft(missingKeys);
        }

        if (!allTargetsVisible) {
            return new AdaptedSolve(
                new PlanningResult(PlanningStatus.provenInfeasible, List.of(), List.of(), prompts, diag),
                plan,
                promptOptionsById,
                recipeByStepId
            );
        }

        PlanningResult result = conditional
                ? new PlanningResult(PlanningStatus.conditional, List.of(), List.of(apiPlan), prompts, diag)
                : new PlanningResult(PlanningStatus.feasible, List.of(apiPlan), List.of(), prompts, diag);

        return new AdaptedSolve(result, plan, promptOptionsById, recipeByStepId);
    }

    private static @Nullable String findStepProducingTarget(
        List<PlanStep> steps,
        ComponentStackKey targetKey,
        RecipeUniverse universe
    ) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            PlanStep s = steps.get(i);
            if (s instanceof CraftStep cs) {
                UniverseRecipe ur = universe.recipeByKey(cs.recipeKey());
                if (ur != null) {
                    for (RecipeUniverse.ProducedOutputSlot out : ur.outputs()) {
                        if (targetKey.equals(universe.resourceOf(out.resourceId()))) {
                            return cs.stepId();
                        }
                    }
                }
            } else if (s instanceof CycleLoopStep cl) {
                if (cl.netDeltaPerIteration().getOrDefault(targetKey, 0L) > 0L) {
                    return cl.stepId();
                }
            } else if (s instanceof AcquireStep as && targetKey.equals(as.resource())) {
                return as.stepId();
            }
        }
        return null;
    }

    /**
     * Orders plan steps in strict topological order (all Acquire/Craft/ProvisionMachine dependencies
     * before their consumers). When any rare residual cycle remains, computes exact Tarjan SCC
     * condensation topological order (upstream SCCs strictly before downstream/target SCCs) and
     * strips ONLY intra-SCC back-edges so downstream final targets NEVER lose upstream dependencies
     * and ALWAYS remain at the rightmost layer of the DAG!
     */
    static List<PlanStep> orderPlanStepsTopologically(List<PlanStep> rawSteps) {
        if (rawSteps.size() <= 1) {
            return rawSteps;
        }
        int n = rawSteps.size();
        Map<String, PlanStep> byId = new LinkedHashMap<>(n * 2);
        Map<String, Integer> idxOf = new HashMap<>(n * 2);
        Map<String, List<String>> succs = new HashMap<>(n * 2);
        Map<String, Integer> inDeg = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            PlanStep s = rawSteps.get(i);
            byId.put(s.stepId(), s);
            idxOf.put(s.stepId(), i);
            inDeg.put(s.stepId(), 0);
        }
        for (PlanStep s : rawSteps) {
            String sid = s.stepId();
            int validDeps = 0;
            for (String dep : s.dependsOnStepIds()) {
                if (!dep.equals(sid) && byId.containsKey(dep)) {
                    succs.computeIfAbsent(dep, k -> new ArrayList<>(2)).add(sid);
                    validDeps++;
                }
            }
            inDeg.put(sid, validDeps);
        }
        ArrayDeque<String> ready = new ArrayDeque<>(n);
        for (PlanStep s : rawSteps) {
            if (inDeg.getOrDefault(s.stepId(), 0) == 0) {
                ready.add(s.stepId());
            }
        }
        List<PlanStep> ordered = new ArrayList<>(n);
        Set<String> placed = new LinkedHashSet<>(n * 2);
        while (!ready.isEmpty()) {
            String sid = ready.poll();
            if (!placed.add(sid)) {
                continue;
            }
            ordered.add(byId.get(sid));
            List<String> next = succs.get(sid);
            if (next != null) {
                for (String nxt : next) {
                    int rem = inDeg.getOrDefault(nxt, 1) - 1;
                    inDeg.put(nxt, rem);
                    if (rem <= 0) {
                        ready.add(nxt);
                    }
                }
            }
        }
        if (placed.size() == n) {
            return ordered;
        }
        // Exact Tarjan SCC condensation topological ordering: Tarjan emits SCCs in reverse topological
        // order (sinks/final targets = sid 0, sources = sid sccCount-1). Iterating sid from sccCount-1
        // down to 0 guarantees EVERY inter-SCC edge goes strictly forward (dp < i), so ONLY true
        // intra-SCC cycle back-edges are ever stripped — final targets NEVER lose upstream edges!
        int[] dfn = new int[n];
        Arrays.fill(dfn, -1);
        int[] low = new int[n];
        boolean[] onStack = new boolean[n];
        int[] stack = new int[n];
        int[] sccOf = new int[n];
        Arrays.fill(sccOf, -1);
        int[] dfsNode = new int[n];
        int[] dfsEdge = new int[n];
        int sTop = 0;
        int nextDfn = 0;
        int sccCount = 0;
        for (int start = 0; start < n; start++) {
            if (dfn[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = 0;
            dfn[start] = low[start] = nextDfn++;
            stack[sTop++] = start;
            onStack[start] = true;
            while (dTop >= 0) {
                int u = dfsNode[dTop];
                List<String> outs = succs.getOrDefault(rawSteps.get(u).stepId(), List.of());
                int ei = dfsEdge[dTop];
                if (ei < outs.size()) {
                    dfsEdge[dTop] = ei + 1;
                    Integer wObj = idxOf.get(outs.get(ei));
                    if (wObj == null) {
                        continue;
                    }
                    int w = wObj;
                    if (dfn[w] < 0) {
                        dfn[w] = low[w] = nextDfn++;
                        stack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = 0;
                    } else if (onStack[w] && dfn[w] < low[u]) {
                        low[u] = dfn[w];
                    }
                } else {
                    if (low[u] == dfn[u]) {
                        int sid = sccCount++;
                        while (true) {
                            int w = stack[--sTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            if (w == u) {
                                break;
                            }
                        }
                    }
                    dTop--;
                    if (dTop >= 0) {
                        int p = dfsNode[dTop];
                        if (low[u] < low[p]) {
                            low[p] = low[u];
                        }
                    }
                }
            }
        }
        @SuppressWarnings("unchecked")
        List<Integer>[] membersByScc = new List[sccCount];
        for (int i = 0; i < n; i++) {
            int sid = sccOf[i];
            if (membersByScc[sid] == null) {
                membersByScc[sid] = new ArrayList<>(2);
            }
            membersByScc[sid].add(i);
        }
        List<PlanStep> sccOrdered = new ArrayList<>(n);
        for (int sid = sccCount - 1; sid >= 0; sid--) {
            List<Integer> mems = membersByScc[sid];
            if (mems != null) {
                if (mems.size() > 1) {
                    mems.sort((a, b) -> {
                        int pa = stepSccOrderPriority(rawSteps.get(a));
                        int pb = stepSccOrderPriority(rawSteps.get(b));
                        if (pa != pb) {
                            return Integer.compare(pa, pb);
                        }
                        return Integer.compare(a, b);
                    });
                }
                for (int u : mems) {
                    sccOrdered.add(rawSteps.get(u));
                }
            }
        }
        Map<String, Integer> pos = new HashMap<>(n * 2);
        for (int i = 0; i < sccOrdered.size(); i++) {
            pos.put(sccOrdered.get(i).stepId(), i);
        }
        List<PlanStep> acyclic = new ArrayList<>(n);
        for (int i = 0; i < sccOrdered.size(); i++) {
            PlanStep s = sccOrdered.get(i);
            boolean anyBack = false;
            for (String dep : s.dependsOnStepIds()) {
                Integer dp = pos.get(dep);
                if (dp != null && dp >= i) {
                    anyBack = true;
                    break;
                }
            }
            if (!anyBack) {
                acyclic.add(s);
            } else {
                List<String> cleanDeps = new ArrayList<>(s.dependsOnStepIds().size());
                for (String dep : s.dependsOnStepIds()) {
                    Integer dp = pos.get(dep);
                    if (dp != null && dp < i) {
                        cleanDeps.add(dep);
                    }
                }
                acyclic.add(withFilteredDeps(s, cleanDeps));
            }
        }
        return acyclic;
    }

    private static int stepSccOrderPriority(PlanStep step) {
        if (step instanceof AcquireStep) {
            return 0;
        }
        if (step instanceof ProvisionMachineStep) {
            return 1;
        }
        return 2;
    }

    private static PlanStep withFilteredDeps(PlanStep step, List<String> cleanDeps) {
        if (step instanceof CraftStep cs) {
            return new CraftStep(
                cs.stepId(),
                cleanDeps,
                cs.recipeKey(),
                cs.batches(),
                cs.chosenMachine(),
                cs.executedByAutomation(),
                cs.slotBindings(),
                cs.catalystBindings(),
                cs.stepCost()
            );
        }
        if (step instanceof ProvisionMachineStep ps) {
            return new ProvisionMachineStep(
                ps.stepId(),
                cleanDeps,
                ps.machine(),
                ps.satisfiedCapability(),
                ps.countToBuild(),
                !cleanDeps.isEmpty(),
                ps.stepCost()
            );
        }
        if (step instanceof CycleLoopStep cl) {
            return new CycleLoopStep(
                cl.stepId(),
                cleanDeps,
                cl.macroKey(),
                cl.iterations(),
                cl.workingSeedAmounts(),
                cl.singleIterationTemplate(),
                cl.netDeltaPerIteration(),
                cl.stepCost()
            );
        }
        return step;
    }

    private static long gcdLong(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return x;
    }

    private static Map<Integer, SlotBinding> buildSlotBindings(
        @Nullable UniverseRecipe ur,
        RecipeUniverse universe,
        Set<ComponentStackKey> consumedInputs
    ) {
        Map<Integer, SlotBinding> bindings = new LinkedHashMap<>();
        if (ur == null) {
            int slotIdx = 0;
            for (ComponentStackKey inKey : consumedInputs) {
                bindings.put(slotIdx++, new SlotBinding(inKey, List.of(inKey)));
            }
            return bindings;
        }
        List<ConsumedInputSlot> slots = ur.consumedInputs();
        for (int i = 0; i < slots.size(); i++) {
            CandidatePool pool = universe.poolOf(slots.get(i).poolId());
            int[] memberIds = pool.memberIdsUnsafe();
            if (memberIds.length == 0) {
                continue;
            }
            ComponentStackKey chosen = null;
            for (int rid : memberIds) {
                ComponentStackKey cand = universe.resourceOf(rid);
                if (consumedInputs.contains(cand)) {
                    chosen = cand;
                    break;
                }
            }
            if (chosen == null) {
                chosen = universe.resourceOf(memberIds[0]);
            }
            bindings.put(i, new SlotBinding(chosen, List.of(chosen)));
        }
        return bindings;
    }

    private static Map<Integer, ComponentStackKey> buildCatalystBindings(
        @Nullable UniverseRecipe ur,
        RecipeUniverse universe,
        List<ComponentStackKey> solverChosenCatalysts,
        Map<ComponentStackKey, String> facProvisionStepByKey
    ) {
        if (ur == null || ur.channelRequirements().isEmpty()) {
            return Map.of();
        }
        Set<ComponentStackKey> solverCatSet = solverChosenCatalysts.isEmpty()
                ? Set.of()
                : new LinkedHashSet<>(solverChosenCatalysts);
        Map<Integer, ComponentStackKey> out = new LinkedHashMap<>(ur.channelRequirements().size());
        for (int i = 0; i < ur.channelRequirements().size(); i++) {
            ChannelRequirement ch = ur.channelRequirements().get(i);
            CandidatePool pool = universe.poolOf(ch.poolId());
            int[] memberIds = pool.memberIdsUnsafe();
            if (memberIds.length == 0) {
                continue;
            }
            ComponentStackKey chosen = null;
            if (!solverCatSet.isEmpty()) {
                for (int rid : memberIds) {
                    ComponentStackKey cand = universe.resourceOf(rid);
                    if (solverCatSet.contains(cand)) {
                        chosen = cand;
                        break;
                    }
                }
            }
            if (chosen == null) {
                for (int rid : memberIds) {
                    ComponentStackKey cand = universe.resourceOf(rid);
                    if (facProvisionStepByKey.containsKey(cand)) {
                        chosen = cand;
                        break;
                    }
                }
            }
            out.put(i, chosen != null ? chosen : universe.resourceOf(memberIds[0]));
        }
        return out;
    }

    private static List<DecisionPrompt> buildDecisionPrompts(
        List<BlockerDecision> blockers,
        Map<String, List<DecisionOption>> optionsByPromptId
    ) {
        if (blockers.isEmpty()) {
            return List.of();
        }
        List<DecisionPrompt> prompts = new ArrayList<>(blockers.size());
        for (BlockerDecision bd : blockers) {
            String pid = bd.decisionId();
            List<DecisionOption> opts = new ArrayList<>(2);
            DecisionPromptKind kind = DecisionPromptKind.sourceBoundaryChoice;
            switch (bd.kind()) {
                case wormholeGate -> {
                    kind = DecisionPromptKind.facilityReadiness;
                    String whId = bd.wormholeId() != null ? bd.wormholeId() : pid;
                    GuidanceRule enableRule = whId.startsWith("ns:")
                            ? new ModNamespaceRule(
                                "wh:" + whId,
                                GuidanceScope.worldSave,
                                RuleStrength.hardPin,
                                whId.substring(3)
                            )
                            : new SystemRule(
                                "wh:" + whId,
                                GuidanceScope.worldSave,
                                RuleStrength.hardPin,
                                parseNamespaceSafe(whId),
                                true
                            );
                    opts.add(new DecisionOption("enable_wormhole", "Enable " + whId, CostVector.zero, List.of(enableRule)));
                    opts.add(new DecisionOption("keep_disabled", "Keep disabled", CostVector.zero, List.of()));
                }
                case unownedFacilityChain -> {
                    kind = DecisionPromptKind.machineAvailability;
                    if (!bd.involvedResources().isEmpty()) {
                        ComponentStackKey fac = bd.involvedResources().getFirst();
                        MachineEntry me = MachineEntry.fromKey(fac);
                        opts.add(
                            new DecisionOption(
                                "own_facility",
                                "I own " + fac.displayId(),
                                CostVector.zero,
                                List.of(
                                    new MachineRule(
                                        "fac:" + fac.displayId(),
                                        GuidanceScope.worldSave,
                                        RuleStrength.hardPin,
                                        me,
                                        false
                                    )
                                ),
                                Optional.of(new DeclareOwnedMachineFeedback(me, 1, true))
                            )
                        );
                        opts.add(
                            new DecisionOption(
                                "world_source",
                                "World-obtainable: " + fac.displayId(),
                                CostVector.zero,
                                List.of(
                                    new ResourceRule(
                                        "ws:" + fac.displayId(),
                                        GuidanceScope.worldSave,
                                        RuleStrength.hardPin,
                                        fac,
                                        true
                                    )
                                )
                            )
                        );
                        opts.add(
                            new DecisionOption(
                                "ban_facility",
                                "Don't use facility: " + fac.displayId(),
                                CostVector.zero,
                                List.of(
                                    new MachineRule(
                                        "ban_fac:" + fac.displayId(),
                                        GuidanceScope.worldSave,
                                        RuleStrength.hardBan,
                                        me,
                                        false
                                    )
                                )
                            )
                        );
                    }
                }
                case unreachableSourceScc, mandatoryBreederSeed -> {
                    kind = DecisionPromptKind.sourceBoundaryChoice;
                    if (!bd.involvedResources().isEmpty()) {
                        ComponentStackKey rep = bd.involvedResources().getFirst();
                        long qty = Math.max(1L, Math.round(Math.ceil(bd.assumedMacroAmount())));
                        opts.add(
                            new DecisionOption(
                                "confirm_world_source",
                                "World-obtainable: " + rep.displayId(),
                                CostVector.zero,
                                List.of(new ResourceRule("ws:" + rep.displayId(), GuidanceScope.worldSave, RuleStrength.hardPin, rep, true))
                            )
                        );
                        opts.add(
                            new DecisionOption(
                                "declare_stock",
                                "I have x" + qty,
                                CostVector.zero,
                                List.of(),
                                Optional.of(new OverrideStockFeedback(rep, qty))
                            )
                        );
                        List<GuidanceRule> banRules = new ArrayList<>(bd.involvedResources().size());
                        for (ComponentStackKey key : bd.involvedResources()) {
                            banRules.add(
                                new ResourceRule(
                                    "ban:" + key.displayId(),
                                    GuidanceScope.worldSave,
                                    RuleStrength.hardBan,
                                    key,
                                    false
                                )
                            );
                        }
                        opts.add(
                            new DecisionOption(
                                "ban_resource",
                                "Don't use: " + rep.displayId(),
                                CostVector.zero,
                                List.copyOf(banRules)
                            )
                        );
                    }
                }
            }
            if (opts.size() >= 2) {
                optionsByPromptId.put(pid, List.copyOf(opts));
                prompts.add(new DecisionPrompt(pid, kind, bd.summary(), bd.summary(), 0.9, opts));
            }
        }
        return prompts;
    }

    private static Namespace parseNamespaceSafe(String id) {
        int colon = id.indexOf(':');
        if (colon > 0 && colon < id.length() - 1) {
            return Namespace.of(id.substring(0, colon), id.substring(colon + 1));
        }
        return Namespace.ofMc("crafting");
    }

    private final class Session implements PlanningSession {

        private record SessionState(
            List<GuidanceRule> sessionRules,
            Map<ComponentStackKey, Long> stockOverrides,
            Map<ComponentStackKey, Integer> facilityOverrides,
            Map<ComponentStackKey, CompiledRecipeKey> pinnedResourceRecipes
        ) {}

        private final PlanningRequest initialRequest;
        private final Deque<SessionState> undoStack = new ArrayDeque<>();
        private final Deque<SessionState> redoStack = new ArrayDeque<>();
        private SessionState currentState;
        private AdaptedSolve currentSolve;

        Session(PlanningRequest initialRequest) {
            this.initialRequest = initialRequest;
            this.currentState = new SessionState(List.of(), Map.of(), Map.of(), Map.of());
            this.currentSolve = solveForState(currentState);
        }

        @Override
        public PlanningResult currentResult() {
            return currentSolve.result();
        }

        @Override
        public PlanningResult refine(HumanFeedback feedback) {
            Objects.requireNonNull(feedback, "feedback");
            undoStack.addFirst(currentState);
            redoStack.clear();
            currentState = applyFeedback(currentState, feedback);
            currentSolve = solveForState(currentState);
            return currentSolve.result();
        }

        @Override
        public PlanningResult undo() {
            SessionState prev = undoStack.pollFirst();
            if (prev == null) {
                return currentSolve.result();
            }
            redoStack.addFirst(currentState);
            currentState = prev;
            currentSolve = solveForState(currentState);
            return currentSolve.result();
        }

        @Override
        public PlanningResult redo() {
            SessionState next = redoStack.pollFirst();
            if (next == null) {
                return currentSolve.result();
            }
            undoStack.addFirst(currentState);
            currentState = next;
            currentSolve = solveForState(currentState);
            return currentSolve.result();
        }

        @Override
        public void close() {
            undoStack.clear();
            redoStack.clear();
        }

        private AdaptedSolve solveForState(SessionState state) {
            ProductionBeliefSnapshot.Builder b = buildBeliefSnapshot(
                initialRequest,
                sharedBeliefStore.snapshot(),
                state.sessionRules()
            ).toBuilder();
            state.stockOverrides().forEach(b::putOwnedStock);
            state.facilityOverrides().forEach(b::putOwnedFacilityCount);
            state.pinnedResourceRecipes().forEach(b::pinResourceRecipe);
            return solveAndAdapt(initialRequest, b.build());
        }

        private SessionState applyFeedback(SessionState state, HumanFeedback feedback) {
            List<GuidanceRule> rules = new ArrayList<>(state.sessionRules());
            Map<ComponentStackKey, Long> stocks = new LinkedHashMap<>(state.stockOverrides());
            Map<ComponentStackKey, Integer> facs = new LinkedHashMap<>(state.facilityOverrides());
            Map<ComponentStackKey, CompiledRecipeKey> pinnedByRes = new LinkedHashMap<>(state.pinnedResourceRecipes());

            if (feedback instanceof AnswerPromptFeedback apf) {
                List<DecisionOption> opts = currentSolve.promptOptionsById().get(apf.promptId());
                if (opts != null) {
                    for (DecisionOption opt : opts) {
                        if (opt.optionId().equals(apf.chosenOptionId())) {
                            rules.addAll(opt.compiledRules());
                            if (apf.persistToWorld()) {
                                persistRulesToSharedBeliefs(opt.compiledRules());
                            }
                            if (opt.followUp().isPresent()) {
                                return applyFeedback(
                                    new SessionState(rules, stocks, facs, pinnedByRes),
                                    opt.followUp().get()
                                );
                            }
                            break;
                        }
                    }
                }
            } else if (feedback instanceof ApplyRulesFeedback arf) {
                rules.addAll(arf.rules());
                if (arf.persistToWorld()) {
                    persistRulesToSharedBeliefs(arf.rules());
                }
            } else if (feedback instanceof OverrideStockFeedback osf) {
                stocks.put(osf.resource(), osf.newAvailableAmount());
                sharedBeliefStore.setOwnedStock(
                    osf.resource(),
                    osf.newAvailableAmount(),
                    BeliefProvenance.playerConfirmed,
                    "Declared stock override in planner"
                );
            } else if (feedback instanceof DeclareOwnedMachineFeedback dmf) {
                dmf.machine().contentKey().ifPresent(k -> {
                    facs.put(k, dmf.ownedCount());
                    if (dmf.persistToWorld()) {
                        sharedBeliefStore.confirmOwnedFacility(
                            k,
                            dmf.ownedCount(),
                            BeliefProvenance.playerConfirmed,
                            "Confirmed owned facility in planner"
                        );
                    }
                });
            } else if (feedback instanceof RejectStepFeedback rsf) {
                CompiledRecipeKey rk = currentSolve.recipeByStepId().get(rsf.stepId());
                if (rk != null) {
                    if (rsf.banSystemInstead()) {
                        rules.add(
                            new SystemRule(
                                "avoid:" + rk.systemId(),
                                GuidanceScope.session,
                                RuleStrength.softPenalize,
                                rk.systemId(),
                                false
                            )
                        );
                    } else {
                        rules.add(new RecipeRule("ban:" + rk.shortString(), GuidanceScope.session, RuleStrength.hardBan, rk));
                    }
                }
            } else if (feedback instanceof PinResourceRecipeFeedback prf) {
                // Replace any competing session hard-pin that already produces the same resource.
                int targetResId = model.universe().resourceIdOf(prf.resource());
                if (targetResId >= 0) {
                    rules.removeIf(r -> {
                        if (!(r instanceof RecipeRule rr) || rr.strength() != RuleStrength.hardPin) {
                            return false;
                        }
                        UniverseRecipe prev = model.universe().recipeByKey(rr.recipeKey());
                        if (prev == null || prev.outputs().isEmpty()) {
                            return false;
                        }
                        return prev.outputs().getFirst().resourceId() == targetResId;
                    });
                }
                pinnedByRes.put(prf.resource(), prf.recipeKey());
                rules.add(
                    new RecipeRule(
                        "pin:" + prf.recipeKey().shortString(),
                        prf.persistToWorld() ? GuidanceScope.worldSave : GuidanceScope.session,
                        RuleStrength.hardPin,
                        prf.recipeKey()
                    )
                );
                if (prf.persistToWorld()) {
                    sharedBeliefStore.pinRecipe(
                        prf.recipeKey(),
                        BeliefProvenance.playerConfirmed,
                        "Pinned recipe for " + prf.resource().displayId()
                    );
                }
            }

            return new SessionState(
                List.copyOf(rules),
                Map.copyOf(stocks),
                Map.copyOf(facs),
                Map.copyOf(pinnedByRes)
            );
        }

        private void persistRulesToSharedBeliefs(List<GuidanceRule> rules) {
            for (GuidanceRule r : rules) {
                if (r instanceof ResourceRule rr) {
                    if (rr.treatAsFreeBaseSource() || rr.strength() == RuleStrength.hardPin) {
                        sharedBeliefStore.confirmWorldSource(
                            rr.resource(),
                            BeliefProvenance.playerConfirmed,
                            "Confirmed via decision card"
                        );
                    } else if (rr.strength() == RuleStrength.hardBan) {
                        sharedBeliefStore.banResource(
                            rr.resource(),
                            BeliefProvenance.playerConfirmed,
                            "Excluded via decision card"
                        );
                    }
                } else if (r instanceof SystemRule sr && sr.optInEnabled()) {
                    sharedBeliefStore.enableWormhole(
                        sr.systemId().toString(),
                        BeliefProvenance.playerConfirmed,
                        "Enabled via decision card"
                    );
                } else if (r instanceof ModNamespaceRule mnr && mnr.strength() == RuleStrength.hardPin) {
                    sharedBeliefStore.enableWormhole(
                        "ns:" + mnr.modNamespace(),
                        BeliefProvenance.playerConfirmed,
                        "Enabled via decision card"
                    );
                } else if (r instanceof MachineRule mr) {
                    mr.machine().contentKey().ifPresent(k -> {
                        if (mr.strength() == RuleStrength.hardBan) {
                            sharedBeliefStore.banResource(
                                k,
                                BeliefProvenance.playerConfirmed,
                                "Excluded facility via decision card"
                            );
                        } else if (mr.strength() == RuleStrength.hardPin || mr.strength() == RuleStrength.softPrefer) {
                            sharedBeliefStore.confirmOwnedFacility(
                                k,
                                1,
                                BeliefProvenance.playerConfirmed,
                                "Confirmed via decision card"
                            );
                        }
                    });
                } else if (r instanceof RecipeRule rr) {
                    if (rr.strength() == RuleStrength.hardPin) {
                        sharedBeliefStore.pinRecipe(
                            rr.recipeKey(),
                            BeliefProvenance.playerConfirmed,
                            "Pinned recipe rule"
                        );
                    } else if (rr.strength() == RuleStrength.hardBan) {
                        sharedBeliefStore.banRecipe(
                            rr.recipeKey(),
                            BeliefProvenance.playerConfirmed,
                            "Banned recipe rule"
                        );
                    }
                }
            }
        }
    }
}
