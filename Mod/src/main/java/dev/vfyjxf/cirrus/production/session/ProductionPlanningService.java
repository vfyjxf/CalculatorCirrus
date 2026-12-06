package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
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
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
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
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolverBackend;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
    private volatile @Nullable CachedReachability cachedReachability;

    private record CachedReachability(
        ProductionBeliefSnapshot belief,
        boolean allowSalvage,
        BeliefReachabilityIndex index
    ) {}

    public ProductionPlanningService(AnalyzedProductionModel model, ProductionBeliefStore sharedBeliefStore) {
        this(model, sharedBeliefStore, new PureJavaMipBackend(), ProductionRuntimeHost.shared());
    }

    public ProductionPlanningService(
        AnalyzedProductionModel model,
        ProductionBeliefStore sharedBeliefStore,
        SolverBackend backend,
        @Nullable ProductionRuntimeHost telemetrySink
    ) {
        this.model = Objects.requireNonNull(model, "model");
        this.sharedBeliefStore = Objects.requireNonNull(sharedBeliefStore, "sharedBeliefStore");
        this.backend = Objects.requireNonNull(backend, "backend");
        this.telemetrySink = telemetrySink;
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
        ProductionQuery query = buildQuery(request);
        boolean allowSalvage = query.limits().allowStockOnlySalvage();
        BeliefReachabilityIndex index = getOrBuildReachability(belief, allowSalvage);
        SolvedFlowResult flow = solver.solve(index, query, backend);
        MaterializedProductionPlan plan = materializer.materialize(model, belief, query, flow);
        if (telemetrySink != null) {
            telemetrySink.recordLatestPlan(plan);
        }
        return adaptToPlanningResult(plan);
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
                b.blockWorldSource(rr.resource());
            }
        } else if (rule instanceof MachineRule mr) {
            mr.machine().contentKey().ifPresent(k -> {
                if (mr.strength() == RuleStrength.hardPin || mr.strength() == RuleStrength.softPrefer) {
                    b.putOwnedFacilityCount(k, 1);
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
            if (rr.strength() == RuleStrength.hardPin || rr.strength() == RuleStrength.softPrefer) {
                b.pinRecipe(rr.recipeKey());
            } else if (rr.strength() == RuleStrength.hardBan || rr.strength() == RuleStrength.softPenalize) {
                b.banRecipe(rr.recipeKey());
            }
        }
    }

    private AdaptedSolve adaptToPlanningResult(MaterializedProductionPlan plan) {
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

        List<PlanStep> steps = new ArrayList<>();
        Map<ComponentStackKey, String> producerStepByResource = new LinkedHashMap<>();

        // 1. World & assumed acquisitions -> AcquireStep.
        Map<ComponentStackKey, Long> toAcquire = new TreeMap<>();
        int acqIdx = 0;
        for (Map.Entry<ComponentStackKey, Long> e : plan.worldResourcesAcquired().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            toAcquire.merge(e.getKey(), e.getValue(), Long::sum);
            String stepId = "acq_" + (acqIdx++);
            steps.add(
                new AcquireStep(
                    stepId,
                    List.of(),
                    e.getKey(),
                    e.getValue(),
                    AcquisitionKind.manualGather,
                    new CostVector(0.5, 0.0, 0.0, 0.0, 1.0, 0.5)
                )
            );
            producerStepByResource.put(e.getKey(), stepId);
        }
        for (Map.Entry<ComponentStackKey, Long> e : plan.assumedResources().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            toAcquire.merge(e.getKey(), e.getValue(), Long::sum);
            String stepId = "acq_assumed_" + (acqIdx++);
            steps.add(
                new AcquireStep(
                    stepId,
                    List.of(),
                    e.getKey(),
                    e.getValue(),
                    AcquisitionKind.manualGather,
                    new CostVector(1.0, 0.0, 0.0, 0.0, 5.0, 1.0)
                )
            );
            producerStepByResource.putIfAbsent(e.getKey(), stepId);
        }

        // 2. Transient crafting steps -> CraftStep (with exact integer batches & DAG dependencies).
        int craftIdx = 0;
        for (TransientStep ts : plan.transientSteps()) {
            String stepId = "craft_" + (craftIdx++);
            Set<String> deps = new LinkedHashSet<>();
            Map<Integer, SlotBinding> slotBindings = new LinkedHashMap<>();
            int slotIdx = 0;
            for (ComponentStackKey inKey : ts.inputs().keySet()) {
                String prod = producerStepByResource.get(inKey);
                if (prod != null) {
                    deps.add(prod);
                }
                slotBindings.put(slotIdx++, new SlotBinding(inKey, List.of(inKey)));
            }
            Optional<MachineEntry> chosenMachine = Optional.empty();
            if (ts.requiredMachine() != null) {
                chosenMachine = Optional.of(MachineEntry.fromKey(ts.requiredMachine()));
                String facProd = producerStepByResource.get(ts.requiredMachine());
                if (facProd != null) {
                    deps.add(facProd);
                }
            }
            CostVector stepCost = new CostVector(
                ts.internalQuotientConversion() ? 0.1 : 1.0,
                0.0,
                0.0,
                0.0,
                0.0,
                ts.internalQuotientConversion() ? 0.1 : 1.0
            );
            steps.add(
                new CraftStep(
                    stepId,
                    List.copyOf(deps),
                    ts.recipeKey(),
                    ts.batches(),
                    chosenMachine,
                    false,
                    slotBindings,
                    Map.of(),
                    stepCost
                )
            );
            recipeByStepId.put(stepId, ts.recipeKey());
            for (ComponentStackKey outKey : ts.outputs().keySet()) {
                producerStepByResource.put(outKey, stepId);
            }
        }

        // 3. New facilities built -> ProvisionMachineStep.
        Map<MachineEntry, Integer> machinesToProvision = new LinkedHashMap<>();
        int facIdx = 0;
        for (ComponentStackKey facKey : plan.newFacilitiesToBuild()) {
            MachineEntry me = MachineEntry.fromKey(facKey);
            machinesToProvision.merge(me, 1, Integer::sum);
            String prodStep = producerStepByResource.get(facKey);
            List<String> deps = prodStep != null ? List.of(prodStep) : List.of();
            steps.add(
                new ProvisionMachineStep(
                    "fac_" + (facIdx++),
                    deps,
                    me,
                    Optional.empty(),
                    1,
                    prodStep != null,
                    new CostVector(0.0, 0.0, 0.0, 10.0, 0.0, 1.0)
                )
            );
        }

        // 4. Surplus byproducts.
        List<ByproductEntry> byproducts = new ArrayList<>();
        for (Map.Entry<ComponentStackKey, Long> e : plan.transientSurplus().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            String prodStep = producerStepByResource.getOrDefault(e.getKey(), "craft_0");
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
        VerificationCertificate cert = new VerificationCertificate(
            audit.transientExactConserved() && audit.steadyConserved(),
            true,
            audit.transientExactConserved(),
            true,
            audit.transientExactConserved(),
            true,
            audit.transientExactConserved()
                    ? List.of()
                    : List.of("maxTransientError=" + audit.maxTransientError())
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

        PlanningResult result = conditional
                ? new PlanningResult(PlanningStatus.conditional, List.of(), List.of(apiPlan), prompts, diag)
                : new PlanningResult(PlanningStatus.feasible, List.of(apiPlan), List.of(), prompts, diag);

        return new AdaptedSolve(result, plan, promptOptionsById, recipeByStepId);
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
                                "Mark world-obtainable",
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
            Map<ComponentStackKey, Integer> facilityOverrides
        ) {}

        private final PlanningRequest initialRequest;
        private final Deque<SessionState> undoStack = new ArrayDeque<>();
        private final Deque<SessionState> redoStack = new ArrayDeque<>();
        private SessionState currentState;
        private AdaptedSolve currentSolve;

        Session(PlanningRequest initialRequest) {
            this.initialRequest = initialRequest;
            this.currentState = new SessionState(List.of(), Map.of(), Map.of());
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
            return solveAndAdapt(initialRequest, b.build());
        }

        private SessionState applyFeedback(SessionState state, HumanFeedback feedback) {
            List<GuidanceRule> rules = new ArrayList<>(state.sessionRules());
            Map<ComponentStackKey, Long> stocks = new LinkedHashMap<>(state.stockOverrides());
            Map<ComponentStackKey, Integer> facs = new LinkedHashMap<>(state.facilityOverrides());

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
                                return applyFeedback(new SessionState(rules, stocks, facs), opt.followUp().get());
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
                rules.add(
                    new RecipeRule("pin:" + prf.recipeKey().shortString(), GuidanceScope.session, RuleStrength.hardPin, prf.recipeKey())
                );
            }

            return new SessionState(List.copyOf(rules), Map.copyOf(stocks), Map.copyOf(facs));
        }

        private void persistRulesToSharedBeliefs(List<GuidanceRule> rules) {
            for (GuidanceRule r : rules) {
                if (r instanceof ResourceRule rr && rr.treatAsFreeBaseSource()) {
                    sharedBeliefStore.confirmWorldSource(
                        rr.resource(),
                        BeliefProvenance.playerConfirmed,
                        "Confirmed via decision card"
                    );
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
                    mr.machine().contentKey().ifPresent(
                        k -> sharedBeliefStore.confirmOwnedFacility(
                            k,
                            1,
                            BeliefProvenance.playerConfirmed,
                            "Confirmed via decision card"
                        )
                    );
                }
            }
        }
    }
}
