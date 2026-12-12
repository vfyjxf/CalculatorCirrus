package dev.vfyjxf.cirrus.ui.workbench.production;

import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateMetrics;
import dev.vfyjxf.cirrus.production.analytics.BeliefLedgerAnalytics;
import dev.vfyjxf.cirrus.production.analytics.PackProductionAuditReport;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.analytics.QuotientAnalytics;
import dev.vfyjxf.cirrus.production.analytics.ThermodynamicsAnalytics;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.LedgerEntry;
import dev.vfyjxf.cirrus.production.session.ProductionAnalyticsHub;
import dev.vfyjxf.cirrus.production.session.ProductionRuntimeHost;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusButtonWidget;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignItemsCenter;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignSelfStretch;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.boxSizingBorderBox;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexColumn;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexRow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.gap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;

/**
 * Multi-entry production analytics panel providing 5 first-class read-only &amp; interactive views:
 * <ol>
 *     <li><b>Audit</b>: Quotient compression &amp; MetadataAvailability</li>
 *     <li><b>Thermo</b>: Recipe regime split, Farkas conservation anomalies, salvage, breeders</li>
 *     <li><b>Wormholes</b>: Zero-hardcode detected wormhole systems with one-click Enable/Disable</li>
 *     <li><b>Beliefs</b>: Auditable belief ledger with provenance &amp; one-click Revert</li>
 *     <li><b>Plan</b>: Latest solved plan telemetry, timing breakdown, conservation check &amp; JSON export</li>
 * </ol>
 */
public final class ProductionAnalyticsPanelWidget extends WidgetGroup<Widget> {

    public enum AnalyticsTab {
        audit("tab_index"),
        thermo("tab_recipes"),
        wormholes("tab_converters"),
        beliefs("tab_saved"),
        plan("tab_plan");

        private final String langKey;

        AnalyticsTab(String langKey) {
            this.langKey = langKey;
        }

        public Component label() {
            return tr(langKey);
        }
    }

    private static Component tr(String suffix, Object... args) {
        return Component.translatable("cirrus.ui.workbench.settings.analytics." + suffix, args);
    }

    private static final int tabButtonHeight = 16;
    private static final int tableRowHeight = 15;
    private static final int maxVisibleRows = 10;

    private final ProductionRuntimeHost runtimeHost;
    private final Supplier<CirrusPalette> palette;
    private final Consumer<Component> toastSink;
    private final Consumer<String> jsonExportSink;
    private final Runnable onBeliefMutated;

    private AnalyticsTab activeTab = AnalyticsTab.audit;
    private final WidgetGroup<Widget> actionBar = new WidgetGroup<>();

    public ProductionAnalyticsPanelWidget(
        ProductionRuntimeHost runtimeHost,
        Supplier<CirrusPalette> palette,
        Consumer<Component> toastSink,
        Consumer<String> jsonExportSink
    ) {
        this(runtimeHost, palette, toastSink, jsonExportSink, () -> {});
    }

    public ProductionAnalyticsPanelWidget(
        ProductionRuntimeHost runtimeHost,
        Supplier<CirrusPalette> palette,
        Consumer<Component> toastSink,
        Consumer<String> jsonExportSink,
        Runnable onBeliefMutated
    ) {
        this.runtimeHost = Objects.requireNonNull(runtimeHost, "runtimeHost");
        this.palette = Objects.requireNonNull(palette, "palette");
        this.toastSink = Objects.requireNonNull(toastSink, "toastSink");
        this.jsonExportSink = Objects.requireNonNull(jsonExportSink, "jsonExportSink");
        this.onBeliefMutated = Objects.requireNonNull(onBeliefMutated, "onBeliefMutated");

        useStyle(flexColumn(), alignSelfStretch(), gap(4), minWidth(0), boxSizingBorderBox());

        // Top tab bar (clean text buttons, no indicator bars).
        WidgetGroup<Widget> tabBar = new WidgetGroup<>();
        tabBar.useStyle(flexRow(), alignItemsCenter(), alignSelfStretch(), gap(3), minWidth(0));
        for (AnalyticsTab tab : AnalyticsTab.values()) {
            CirrusButtonWidget btn = new CirrusButtonWidget(56, tabButtonHeight)
                    .label(tab.label())
                    .selected(() -> activeTab == tab)
                    .onPress(() -> selectTab(tab));
            btn.useStyle(flexGrow(1), minWidth(36));
            tabBar.addWidget(btn);
        }
        addWidget(tabBar);

        AnalyticsTableView table = new AnalyticsTableView();
        table.useStyle(alignSelfStretch(), minWidth(0), heightOf(maxVisibleRows * tableRowHeight + 8));
        addWidget(table);

        actionBar.useStyle(flexRow(), alignItemsCenter(), alignSelfStretch(), gap(4), minWidth(0), minHeight(18));
        addWidget(actionBar);
        rebuildActionBar();
    }

    public AnalyticsTab activeTab() {
        return activeTab;
    }

    public void selectTab(AnalyticsTab next) {
        this.activeTab = Objects.requireNonNull(next, "next");
        rebuildActionBar();
    }

    private void rebuildActionBar() {
        actionBar.clear();
        ProductionAnalyticsHub hub = runtimeHost.currentAnalyticsHub();
        if (hub == null) {
            return;
        }
        if (activeTab == AnalyticsTab.wormholes) {
            ProductionBeliefStore store = runtimeHost.sharedBeliefStore();
            List<CandidateMetrics> wormholes = hub.wormholeAnalytics().detectedWormholes();
            int shown = 0;
            for (CandidateMetrics wm : wormholes) {
                if (shown >= 3) {
                    break;
                }
                String id = wm.identifier();
                boolean enabled = store.snapshot().enabledWormholeIds().contains(id);
                String shortId = id.length() > 16 ? id.substring(0, 16) : id;
                CirrusButtonWidget toggleBtn = new CirrusButtonWidget(96, tabButtonHeight)
                        .label(tr(enabled ? "btn_disable" : "btn_enable", shortId))
                        .onPress(() -> toggleWormhole(id));
                toggleBtn.useStyle(flexGrow(1), minWidth(64));
                actionBar.addWidget(toggleBtn);
                shown++;
            }
        } else if (activeTab == AnalyticsTab.beliefs) {
            ProductionBeliefStore store = runtimeHost.sharedBeliefStore();
            List<LedgerEntry> entries = store.allEntries();
            if (!entries.isEmpty()) {
                LedgerEntry latest = entries.getLast();
                CirrusButtonWidget revertBtn = new CirrusButtonWidget(112, tabButtonHeight)
                        .label(tr("btn_undo_latest"))
                        .onPress(() -> {
                            if (store.removeByEntryId(latest.entryId())) {
                                toastSink.accept(tr("toast_undone", latest.targetDisplayId()));
                                onBeliefMutated.run();
                                rebuildActionBar();
                            }
                        });
                revertBtn.useStyle(flexShrink(0));
                actionBar.addWidget(revertBtn);

                CirrusButtonWidget clearBtn = new CirrusButtonWidget(84, tabButtonHeight)
                        .label(tr("btn_clear_all"))
                        .onPress(() -> {
                            store.clearAll();
                            toastSink.accept(tr("toast_cleared"));
                            onBeliefMutated.run();
                            rebuildActionBar();
                        });
                clearBtn.useStyle(flexShrink(0));
                actionBar.addWidget(clearBtn);
            }
        } else {
            CirrusButtonWidget exportBtn = new CirrusButtonWidget(132, tabButtonHeight)
                    .label(tr("btn_export_json"))
                    .onPress(() -> {
                        String json = hub.exportPrettyJson(
                            runtimeHost.sharedBeliefStore(),
                            runtimeHost.latestPlan()
                        );
                        jsonExportSink.accept(json);
                    });
            exportBtn.useStyle(flexShrink(0));
            actionBar.addWidget(exportBtn);
        }
    }

    private void toggleWormhole(String wormholeId) {
        ProductionBeliefStore store = runtimeHost.sharedBeliefStore();
        if (store.snapshot().enabledWormholeIds().contains(wormholeId)) {
            store.disableWormhole(wormholeId);
            toastSink.accept(tr("toast_conv_disabled", wormholeId));
        } else {
            store.enableWormhole(wormholeId, BeliefProvenance.playerConfirmed, "Toggled in Diagnostics");
            toastSink.accept(tr("toast_conv_enabled", wormholeId));
        }
        onBeliefMutated.run();
        rebuildActionBar();
    }

    private record DisplayRow(Component label, Component value) {}

    private List<DisplayRow> currentRows() {
        ProductionAnalyticsHub hub = runtimeHost.currentAnalyticsHub();
        if (hub == null) {
            return List.of(new DisplayRow(tr("waiting_label"), tr("waiting_value")));
        }
        return switch (activeTab) {
            case audit -> buildAuditRows(hub);
            case thermo -> buildThermoRows(hub);
            case wormholes -> buildWormholeRows(hub);
            case beliefs -> buildBeliefRows(hub);
            case plan -> buildPlanRows(hub);
        };
    }

    private List<DisplayRow> buildAuditRows(ProductionAnalyticsHub hub) {
        PackProductionAuditReport audit = hub.packAudit();
        QuotientAnalytics q = audit.quotient();
        var meta = audit.metadataAvailability();
        List<DisplayRow> rows = new ArrayList<>();
        rows.add(
            new DisplayRow(
                tr("audit_analysis_time"),
                Component.literal(String.format(Locale.ROOT, "%.1f ms", audit.totalAnalysisMicros() / 1_000.0))
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_items_grouped"),
                Component.literal(q.rawResourceCount() + " -> " + q.quotientClassCount())
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_recipes_deduped"),
                Component.literal(q.rawRecipeCount() + " -> " + q.quotientRecipeCount())
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_equiv_groups"),
                Component.literal(q.multiMemberClassCount() + " / " + q.internalConversionRecipeCount())
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_pools_merged"),
                Component.literal(q.rawPoolCount() + " -> " + q.quotientPoolHubCount())
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_machine_skipped"),
                Component.literal(Integer.toString(q.machineGatedPairsSkipped()))
            )
        );
        int truthCount = hub.model().universe().worldTruth().worldSources().size();
        rows.add(
            new DisplayRow(
                tr("audit_natural_sources"),
                tr("audit_natural_value", truthCount, tr(meta.hasWorldTruth() ? "state_complete" : "state_partial"))
            )
        );
        rows.add(
            new DisplayRow(
                tr("audit_meta_flags"),
                Component.empty()
                        .append(yesNo(meta.hasDurations()))
                        .append(" / ")
                        .append(yesNo(meta.hasEnergy()))
                        .append(" / ")
                        .append(yesNo(meta.hasChances()))
            )
        );
        return rows;
    }

    private List<DisplayRow> buildThermoRows(ProductionAnalyticsHub hub) {
        ThermodynamicsAnalytics t = hub.thermodynamicsAnalytics();
        AnalyzedProductionModel model = hub.model();
        List<DisplayRow> rows = new ArrayList<>();
        rows.add(new DisplayRow(tr("recipe_core"), Component.literal(Integer.toString(model.regimeCounts().getOrDefault(RecipeRegime.core, 0)))));
        rows.add(new DisplayRow(tr("recipe_generators"), Component.literal(Integer.toString(model.regimeCounts().getOrDefault(RecipeRegime.generator, 0)))));
        rows.add(new DisplayRow(tr("recipe_salvage"), Component.literal(Integer.toString(t.salvageRecipeCount()))));
        rows.add(new DisplayRow(tr("recipe_anomalies"), Component.literal(Integer.toString(t.anomalyRecipeCount()))));
        rows.add(new DisplayRow(tr("recipe_loops"), Component.literal(Integer.toString(t.mandatoryBreederSccCount()))));
        rows.add(new DisplayRow(tr("recipe_converters_gated"), Component.literal(Integer.toString(model.regimeCounts().getOrDefault(RecipeRegime.wormholeInfrastructure, 0)))));
        rows.add(new DisplayRow(tr("recipe_excluded"), Component.literal(Integer.toString(model.regimeCounts().getOrDefault(RecipeRegime.excludedNonCraftable, 0)))));
        rows.add(new DisplayRow(tr("recipe_natural_roots"), Component.literal(Integer.toString(t.rootClassCount()))));
        return rows;
    }

    private List<DisplayRow> buildWormholeRows(ProductionAnalyticsHub hub) {
        List<CandidateMetrics> detected = hub.wormholeAnalytics().detectedWormholes();
        if (detected.isEmpty()) {
            return List.of(new DisplayRow(tr("conv_detected"), tr("conv_none")));
        }
        var enabledIds = runtimeHost.sharedBeliefStore().snapshot().enabledWormholeIds();
        List<DisplayRow> rows = new ArrayList<>(Math.min(maxVisibleRows, detected.size()));
        for (int i = 0; i < Math.min(maxVisibleRows, detected.size()); i++) {
            CandidateMetrics wm = detected.get(i);
            Component label = tr(enabledIds.contains(wm.identifier()) ? "conv_on" : "conv_off", wm.identifier());
            Component metric = tr(
                "conv_entry",
                wm.externalOutputClassCount(),
                wm.externalOutputNamespaceCount()
            );
            rows.add(new DisplayRow(label, metric));
        }
        return rows;
    }

    private List<DisplayRow> buildBeliefRows(ProductionAnalyticsHub hub) {
        BeliefLedgerAnalytics ledger = hub.beliefLedger(runtimeHost.sharedBeliefStore());
        if (ledger.totalEntryCount() == 0) {
            return List.of(new DisplayRow(tr("saved_empty_label"), tr("saved_empty_value")));
        }
        List<DisplayRow> rows = new ArrayList<>();
        rows.add(
            new DisplayRow(
                tr("saved_active_count"),
                Component.literal(Integer.toString(ledger.totalEntryCount()))
            )
        );
        List<LedgerEntry> entries = ledger.entries();
        int limit = Math.min(maxVisibleRows - 1, entries.size());
        for (int i = 0; i < limit; i++) {
            LedgerEntry e = entries.get(entries.size() - 1 - i);
            Component label = Component.empty()
                    .append(entryKindLabel(e.kind()))
                    .append(": ")
                    .append(Component.literal(e.targetDisplayId()));
            Component val = tr("entry_value", e.quantity(), provenanceLabel(e.provenance()));
            rows.add(new DisplayRow(label, val));
        }
        return rows;
    }

    private List<DisplayRow> buildPlanRows(ProductionAnalyticsHub hub) {
        @Nullable
        MaterializedProductionPlan plan = runtimeHost.latestPlan();
        if (plan == null) {
            return List.of(new DisplayRow(tr("plan_empty_label"), tr("plan_empty_value")));
        }
        PlanTelemetryAnalytics tel = Objects.requireNonNull(hub.planTelemetry(plan));
        List<DisplayRow> rows = new ArrayList<>();
        rows.add(new DisplayRow(tr("plan_status_mode"), Component.literal(tel.status() + " / " + tel.mode())));
        rows.add(
            new DisplayRow(
                tr("plan_solve_time"),
                Component.literal(
                    tel.backendId() + " (" + String.format(Locale.ROOT, "%.1f ms", tel.totalMicros() / 1_000.0) + ")"
                )
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_stage_times"),
                Component.literal(
                    String.format(
                        Locale.ROOT,
                        "%.1f / %.1f / %.1f / %.1f ms",
                        tel.reachabilityMicros() / 1_000.0,
                        tel.phaseAMicros() / 1_000.0,
                        tel.pricingMicros() / 1_000.0,
                        tel.phaseBMipMicros() / 1_000.0
                    )
                )
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_problem_size"),
                tr("plan_problem_size_value", tel.rmpRows(), tel.rmpCols(), tel.rmpBinaryVars())
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_iterations"),
                Component.literal(
                    tel.totalLpSolves() + " / " + tel.totalSimplexPivots() + " / " + tel.branchNodesExplored()
                )
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_steps_machines"),
                Component.literal(tel.transientStepCount() + " / " + tel.newFacilitiesToBuildCount())
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_steady_machines"),
                Component.literal(tel.totalSteadyMachinesNeeded() + " (" + tel.durationUnknownMachineCount() + ")")
            )
        );
        rows.add(
            new DisplayRow(
                tr("plan_balance_check"),
                (tel.transientExactConserved() && tel.steadyConserved())
                        ? tr("plan_balance_ok")
                        : tr("plan_balance_err", tel.maxTransientError())
            )
        );
        rows.add(new DisplayRow(tr("plan_decisions"), Component.literal(Integer.toString(tel.blockerDecisionCount()))));
        return rows;
    }

    private static Component yesNo(boolean flag) {
        return tr(flag ? "flag_yes" : "flag_no");
    }

    public static Component entryKindLabel(ProductionBeliefStore.EntryKind kind) {
        return switch (kind) {
            case ownedStock -> tr("kind_owned_stock");
            case ownedFacility -> tr("kind_owned_facility");
            case baseSupply -> tr("kind_base_supply");
            case confirmedWorldSource -> tr("kind_confirmed_world_source");
            case blockedWorldSource -> tr("kind_blocked_world_source");
            case bannedResource -> tr("kind_banned_resource");
            case enabledWormhole -> tr("kind_enabled_converter");
            case preferredSystem -> tr("kind_preferred_system");
            case avoidedSystem -> tr("kind_avoided_system");
            case ecosystemStance -> tr("kind_ecosystem_stance");
            case worldDomainAccess -> tr("kind_world_domain_access");
            case preferredResource -> tr("kind_preferred_resource");
            case pinnedRecipe -> tr("kind_pinned_recipe");
            case bannedRecipe -> tr("kind_banned_recipe");
        };
    }

    private static Component provenanceLabel(BeliefProvenance provenance) {
        return switch (provenance) {
            case packTruth -> tr("prov_default");
            case scannedCandidate -> tr("prov_scanned");
            case playerConfirmed -> tr("prov_manual");
        };
    }

    private final class AnalyticsTableView extends Widget {

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette theme = palette.get();
            boolean dark = CirrusUiTheme.isDark(this);
            canvas.fill(0, 0, width(), height(), dark ? theme.recessedSurface() : theme.cardSurface());
            canvas.strokeRect(0, 0, width(), height(), theme.hairlineBorder(), 1);

            List<DisplayRow> rows = currentRows();
            for (int i = 0; i < rows.size(); i++) {
                int rowY = 4 + i * tableRowHeight;
                if (rowY + tableRowHeight > height()) {
                    break;
                }
                DisplayRow row = rows.get(i);
                int textY = ChromeText.centeredY(rowY, tableRowHeight, canvas);
                Component valComp = row.value();
                int valW = ChromeText.width(canvas, valComp);
                int maxLabelW = Math.max(0, width() - 16 - valW);
                ChromeText.drawFitted(canvas, row.label(), 6, textY, maxLabelW, theme.textSecondary());
                ChromeText.drawRight(canvas, valComp, width() - 6, textY, theme.textPrimary());
            }
        }
    }
}
