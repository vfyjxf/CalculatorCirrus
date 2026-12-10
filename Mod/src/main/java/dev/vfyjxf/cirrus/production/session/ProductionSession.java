package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.analytics.BeliefLedgerAnalytics;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.WorldDomainKey;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.Memento;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateBatch;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateExtractor;
import dev.vfyjxf.cirrus.production.belief.ScanObservation;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision;
import dev.vfyjxf.cirrus.production.decision.StrategicDecisionEngine;
import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPass.RefinementContext;
import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPipeline;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolverBackend;
import dev.vfyjxf.cirrus.production.solver.SolverCheckpoint;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Interactive stateful production planning session coordinating the Phase 1 algebraic model,
 * auditable {@link ProductionBeliefStore}, cached {@link BeliefReachabilityIndex}, unified
 * transient + steady-state MIP solver, scan-and-confirm batches, one-click {@link DecisionAction}s,
 * undo history, and the multi-entry {@link ProductionAnalyticsHub}.
 */
public final class ProductionSession {

    private static final int maxUndoHistory = 32;

    private final AnalyzedProductionModel model;
    private final ProductionBeliefStore beliefStore;
    private final UnifiedProductionSolver solver;
    private final PlanMaterializer materializer;
    private final SolverBackend backend;
    private final ScanCandidateExtractor scanExtractor;
    private final ProductionAnalyticsHub analyticsHub;
    private final StrategicDecisionEngine decisionEngine;

    private final Deque<Memento> undoStack = new ArrayDeque<>(maxUndoHistory);
    private @Nullable BeliefReachabilityIndex cachedReachability;
    private long cachedBeliefVersion = Long.MIN_VALUE;
    private boolean cachedAllowSalvage;

    private @Nullable ProductionQuery activeQuery;
    private @Nullable MaterializedProductionPlan latestPlan;
    private @Nullable ScanCandidateBatch latestScanBatch;
    private @Nullable SolverCheckpoint latestCheckpoint;

    public ProductionSession(AnalyzedProductionModel model) {
        this(model, new ProductionBeliefStore(), new PureJavaMipBackend());
    }

    public ProductionSession(
        AnalyzedProductionModel model,
        ProductionBeliefStore beliefStore,
        SolverBackend backend
    ) {
        this.model = Objects.requireNonNull(model, "model");
        this.beliefStore = Objects.requireNonNull(beliefStore, "beliefStore");
        this.backend = Objects.requireNonNull(backend, "backend");
        this.solver = new UnifiedProductionSolver();
        this.materializer = new PlanMaterializer();
        this.scanExtractor = new ScanCandidateExtractor();
        this.analyticsHub = new ProductionAnalyticsHub(model);
        this.decisionEngine = new StrategicDecisionEngine(this.solver);
    }

    public AnalyzedProductionModel model() {
        return model;
    }

    public ProductionBeliefStore beliefStore() {
        return beliefStore;
    }

    public ProductionAnalyticsHub analyticsHub() {
        return analyticsHub;
    }

    public @Nullable ProductionQuery activeQuery() {
        return activeQuery;
    }

    public @Nullable MaterializedProductionPlan latestPlan() {
        return latestPlan;
    }

    public @Nullable SolverCheckpoint latestCheckpoint() {
        return latestCheckpoint;
    }

    /**
     * Computes VoI-ranked strategic decisions (Tier 1 hard blockers + Tier 2 counterfactual forks,
     * base-supply suggestions, and Pareto intent pivots) for the latest solved plan.
     */
    public List<StrategicDecision> strategicDecisions() {
        MaterializedProductionPlan plan = latestPlan;
        ProductionQuery query = activeQuery;
        BeliefReachabilityIndex index = cachedReachability;
        if (plan == null || query == null || index == null) {
            return List.of();
        }
        return decisionEngine.analyze(model, index, query, plan, latestCheckpoint, backend);
    }

    public @Nullable ScanCandidateBatch latestScanBatch() {
        return latestScanBatch;
    }

    public BeliefLedgerAnalytics beliefLedger() {
        return analyticsHub.beliefLedger(beliefStore);
    }

    public @Nullable PlanTelemetryAnalytics latestPlanTelemetry() {
        return analyticsHub.planTelemetry(latestPlan);
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public int undoDepth() {
        return undoStack.size();
    }

    public MaterializedProductionPlan solve(ProductionQuery query) {
        this.activeQuery = Objects.requireNonNull(query, "query");
        return executeActiveQuery();
    }

    public @Nullable MaterializedProductionPlan replan() {
        if (activeQuery == null) {
            return null;
        }
        return executeActiveQuery();
    }

    public List<DecisionAction> blockerActions() {
        MaterializedProductionPlan plan = latestPlan;
        if (plan == null || plan.blockerDecisions().isEmpty()) {
            return List.of();
        }
        List<DecisionAction> all = new ArrayList<>();
        for (BlockerDecision blocker : plan.blockerDecisions()) {
            all.addAll(DecisionAction.optionsForBlocker(blocker));
        }
        return List.copyOf(all);
    }

    public @Nullable MaterializedProductionPlan applyAction(DecisionAction action) {
        Objects.requireNonNull(action, "action");
        pushUndoMemento();
        applyActionMutation(action);
        return replan();
    }

    private void applyActionMutation(DecisionAction action) {
        switch (action.kind()) {
            case confirmWorldSource -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.confirmWorldSource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case blockWorldSource -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.blockWorldSource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case banResource -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.banResource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case setOwnedStock -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.setOwnedStock(key, action.quantity(), BeliefProvenance.playerConfirmed, action.note());
            }
            case confirmOwnedFacility -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                int count = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, action.quantity()));
                beliefStore.confirmOwnedFacility(key, count, BeliefProvenance.playerConfirmed, action.note());
            }
            case setBaseSupply -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.setBaseSupply(key, true, BeliefProvenance.playerConfirmed, action.note());
            }
            case removeBaseSupply -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.setBaseSupply(key, false, BeliefProvenance.playerConfirmed, action.note());
            }
            case enableWormhole -> {
                String whId = Objects.requireNonNull(action.targetId(), "targetId");
                beliefStore.enableWormhole(whId, BeliefProvenance.playerConfirmed, action.note());
            }
            case disableWormhole -> {
                String whId = Objects.requireNonNull(action.targetId(), "targetId");
                beliefStore.disableWormhole(whId);
            }
            case preferSystem -> {
                Namespace sys = Objects.requireNonNull(action.systemId(), "systemId");
                beliefStore.preferSystem(sys, BeliefProvenance.playerConfirmed, action.note());
            }
            case avoidSystem -> {
                Namespace sys = Objects.requireNonNull(action.systemId(), "systemId");
                beliefStore.avoidSystem(sys, BeliefProvenance.playerConfirmed, action.note());
            }
            case setEcosystemStance -> {
                String encoded = Objects.requireNonNull(action.targetId(), "targetId");
                int eq = encoded.indexOf('=');
                String ns = eq > 0 ? encoded.substring(0, eq) : encoded;
                EcosystemStance stance = eq > 0
                        ? EcosystemStance.valueOf(encoded.substring(eq + 1))
                        : EcosystemStance.values()[(int) Math.clamp(action.quantity(), 0, EcosystemStance.values().length - 1)];
                beliefStore.setEcosystemStance(ns, stance, BeliefProvenance.playerConfirmed, action.note());
            }
            case setWorldDomainAccess -> {
                String encoded = Objects.requireNonNull(action.targetId(), "targetId");
                WorldDomainKey domKey = WorldDomainKey.parseEncoded(encoded);
                beliefStore.setWorldDomainAccess(domKey, action.quantity() > 0L, BeliefProvenance.playerConfirmed, action.note());
            }
            case preferResource -> {
                StackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.preferResource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case setObjectiveProfile -> {
                ProductionQuery cur = activeQuery;
                if (cur != null) {
                    ObjectiveProfile profile = action.targetId() != null
                            ? ObjectiveProfile.valueOf(action.targetId())
                            : ObjectiveProfile.values()[(int) Math.clamp(action.quantity(), 0, ObjectiveProfile.values().length - 1)];
                    ProductionQuery.Builder qb = ProductionQuery.builder()
                            .objectiveProfile(profile)
                            .limits(cur.limits());
                    cur.transientDemands().forEach(qb::addTransientDemand);
                    cur.steadyStateRatesPerSecond().forEach(qb::addSteadyStateRate);
                    if (cur.mode() == ProductionQuery.PlanningMode.coupledBootstrapAndSteady) {
                        qb.coupleFactoryBootstrap(true);
                    }
                    this.activeQuery = qb.build();
                }
            }
            case pinRecipe -> {
                CompiledRecipeKey rk = Objects.requireNonNull(action.recipeKey(), "recipeKey");
                beliefStore.pinRecipe(rk, BeliefProvenance.playerConfirmed, action.note());
            }
            case banRecipe -> {
                CompiledRecipeKey rk = Objects.requireNonNull(action.recipeKey(), "recipeKey");
                beliefStore.banRecipe(rk, BeliefProvenance.playerConfirmed, action.note());
            }
            case removeBeliefEntry -> {
                String entryId = Objects.requireNonNull(action.targetId(), "targetId");
                beliefStore.removeByEntryId(entryId);
            }
            case batch -> {
                for (DecisionAction sub : action.subActions()) {
                    applyActionMutation(sub);
                }
            }
        }
    }

    /**
     * Scans raw observations into a checkbox candidate batch WITHOUT silently mutating beliefs.
     */
    public ScanCandidateBatch scanObservations(List<ScanObservation> observations) {
        Objects.requireNonNull(observations, "observations");
        ScanCandidateBatch batch = scanExtractor.extract(model, beliefStore.snapshot(), observations);
        this.latestScanBatch = batch;
        return batch;
    }

    /**
     * Applies ONLY the explicitly checked candidate IDs from the latest scan batch and replans.
     *
     * @return number of belief entries applied
     */
    public int applyScanSelection(Set<String> selectedCandidateIds) {
        Objects.requireNonNull(selectedCandidateIds, "selectedCandidateIds");
        ScanCandidateBatch batch = this.latestScanBatch;
        if (batch == null || batch.isEmpty() || selectedCandidateIds.isEmpty()) {
            return 0;
        }
        pushUndoMemento();
        int applied = scanExtractor.applySelectedCandidates(beliefStore, batch, selectedCandidateIds);
        if (applied == 0) {
            undoStack.pollFirst();
            return 0;
        }
        if (activeQuery != null) {
            executeActiveQuery();
        }
        return applied;
    }

    public boolean undoLastBeliefChange() {
        Memento prev = undoStack.pollFirst();
        if (prev == null) {
            return false;
        }
        beliefStore.restore(prev);
        if (activeQuery != null) {
            executeActiveQuery();
        }
        return true;
    }

    public String exportAnalyticsJson() {
        return analyticsHub.exportPrettyJson(beliefStore, latestPlan);
    }

    private void pushUndoMemento() {
        undoStack.addFirst(beliefStore.captureMemento());
        while (undoStack.size() > maxUndoHistory) {
            undoStack.removeLast();
        }
    }

    private MaterializedProductionPlan executeActiveQuery() {
        ProductionQuery query = Objects.requireNonNull(activeQuery, "activeQuery");
        boolean allowSalvage = query.limits().allowStockOnlySalvage();
        long ver = beliefStore.version();

        BeliefReachabilityIndex index = cachedReachability;
        if (index == null || cachedBeliefVersion != ver || cachedAllowSalvage != allowSalvage) {
            ProductionBeliefSnapshot snap = beliefStore.snapshot();
            index = BeliefReachabilityIndex.applyBeliefDelta(index, model, snap, allowSalvage);
            cachedReachability = index;
            cachedBeliefVersion = ver;
            cachedAllowSalvage = allowSalvage;
        }

        SolvedFlowResult flow = solver.resumeFromCheckpoint(latestCheckpoint, index, query, backend);
        this.latestCheckpoint = flow.checkpoint();
        MaterializedProductionPlan rawPlan = materializer.materialize(model, index.belief(), query, flow);
        MaterializedProductionPlan plan = PlanRefinementPipeline.defaultPipeline().refine(
            new RefinementContext(model, index, query),
            rawPlan
        );
        this.latestPlan = plan;
        return plan;
    }
}
