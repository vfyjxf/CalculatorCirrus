package dev.vfyjxf.cirrus.production.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.analytics.BeliefLedgerAnalytics;
import dev.vfyjxf.cirrus.production.analytics.PackProductionAuditReport;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.analytics.QuotientAnalytics;
import dev.vfyjxf.cirrus.production.analytics.ThermodynamicsAnalytics;
import dev.vfyjxf.cirrus.production.analytics.WormholeAnalytics;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Multi-entry first-class read-only analytics hub exposing all 5 production analytics views:
 * <ol>
 *     <li><b>Quotient Compression</b> ({@link #quotientAnalytics()})</li>
 *     <li><b>Pack Thermodynamics &amp; Anomalies</b> ({@link #thermodynamicsAnalytics()})</li>
 *     <li><b>Wormhole Systems</b> ({@link #wormholeAnalytics()})</li>
 *     <li><b>Belief Ledger</b> ({@link #beliefLedger(ProductionBeliefStore)})</li>
 *     <li><b>Plan Telemetry &amp; Conservation</b> ({@link #planTelemetry(MaterializedProductionPlan)})</li>
 * </ol>
 */
public final class ProductionAnalyticsHub {

    public static final int defaultTopLimit = 25;
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().create();

    private final AnalyzedProductionModel model;
    private final PackProductionAuditReport packAudit;

    public ProductionAnalyticsHub(AnalyzedProductionModel model) {
        this(model, defaultTopLimit);
    }

    public ProductionAnalyticsHub(AnalyzedProductionModel model, int topLimit) {
        this.model = Objects.requireNonNull(model, "model");
        this.packAudit = PackProductionAuditReport.build(model, Math.max(1, topLimit));
    }

    public AnalyzedProductionModel model() {
        return model;
    }

    public PackProductionAuditReport packAudit() {
        return packAudit;
    }

    public QuotientAnalytics quotientAnalytics() {
        return packAudit.quotient();
    }

    public ThermodynamicsAnalytics thermodynamicsAnalytics() {
        return packAudit.thermodynamics();
    }

    public WormholeAnalytics wormholeAnalytics() {
        return packAudit.wormholes();
    }

    public BeliefLedgerAnalytics beliefLedger(ProductionBeliefStore store) {
        return BeliefLedgerAnalytics.build(Objects.requireNonNull(store, "store"));
    }

    public @Nullable PlanTelemetryAnalytics planTelemetry(@Nullable MaterializedProductionPlan plan) {
        return plan == null ? null : PlanTelemetryAnalytics.build(plan);
    }

    public JsonObject exportJsonObject(
        ProductionBeliefStore store,
        @Nullable MaterializedProductionPlan latestPlan
    ) {
        Objects.requireNonNull(store, "store");
        JsonObject root = new JsonObject();
        root.add("packAudit", packAudit.toJson());
        root.add("beliefLedger", beliefLedger(store).toJson());
        if (latestPlan != null) {
            root.add("planTelemetry", PlanTelemetryAnalytics.build(latestPlan).toJson());
        }
        return root;
    }

    public String exportPrettyJson(
        ProductionBeliefStore store,
        @Nullable MaterializedProductionPlan latestPlan
    ) {
        return prettyGson.toJson(exportJsonObject(store, latestPlan));
    }
}
