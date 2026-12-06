package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.analytics.BeliefLedgerAnalytics;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.Memento;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateBatch;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateExtractor;
import dev.vfyjxf.cirrus.production.belief.ScanObservation;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolverBackend;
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

    private final Deque<Memento> undoStack = new ArrayDeque<>(maxUndoHistory);
    private @Nullable BeliefReachabilityIndex cachedReachability;
    private long cachedBeliefVersion = Long.MIN_VALUE;
    private boolean cachedAllowSalvage;

    private @Nullable ProductionQuery activeQuery;
    private @Nullable MaterializedProductionPlan latestPlan;
    private @Nullable ScanCandidateBatch latestScanBatch;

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
        switch (action.kind()) {
            case confirmWorldSource -> {
                ComponentStackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.confirmWorldSource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case blockWorldSource -> {
                ComponentStackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.blockWorldSource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case banResource -> {
                ComponentStackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.banResource(key, BeliefProvenance.playerConfirmed, action.note());
            }
            case setOwnedStock -> {
                ComponentStackKey key = Objects.requireNonNull(action.resource(), "resource");
                beliefStore.setOwnedStock(key, action.quantity(), BeliefProvenance.playerConfirmed, action.note());
            }
            case confirmOwnedFacility -> {
                ComponentStackKey key = Objects.requireNonNull(action.resource(), "resource");
                int count = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, action.quantity()));
                beliefStore.confirmOwnedFacility(key, count, BeliefProvenance.playerConfirmed, action.note());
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
        }
        return replan();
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
            index = new BeliefReachabilityIndex(model, snap, allowSalvage);
            cachedReachability = index;
            cachedBeliefVersion = ver;
            cachedAllowSalvage = allowSalvage;
        }

        SolvedFlowResult flow = solver.solve(index, query, backend);
        MaterializedProductionPlan plan = materializer.materialize(model, index.belief(), query, flow);
        this.latestPlan = plan;
        return plan;
    }
}
