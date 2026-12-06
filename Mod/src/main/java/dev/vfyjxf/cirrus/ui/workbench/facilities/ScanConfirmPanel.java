package dev.vfyjxf.cirrus.ui.workbench.facilities;

import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.belief.ScanCandidate;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateBatch;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateExtractor;
import dev.vfyjxf.cirrus.production.belief.ScanObservation;
import dev.vfyjxf.cirrus.production.runtime.RuntimeScanCollector;
import dev.vfyjxf.cirrus.production.session.ProductionRuntimeHost;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusButtonWidget;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignItemsCenter;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexRow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.gap;

/**
 * Interactive "Scan + Ask &amp; One-Click Add" confirmation panel: scans player inventory, connected
 * storage networks, and nearby placed blocks into an explicit checkbox candidate batch so nothing
 * ever mutates production beliefs silently.
 */
public final class ScanConfirmPanel extends FacilitiesAndRulesWorkspace.Panel {

    private final ScanCandidateExtractor extractor = new ScanCandidateExtractor();
    private @Nullable ScanCandidateBatch currentBatch;
    private final Set<String> selectedIds = new LinkedHashSet<>();

    public ScanConfirmPanel(FacilitiesHost host, Supplier<CirrusPalette> palette) {
        super(host, palette);
        refresh();
    }

    public void runLiveScan() {
        ProductionRuntimeHost rt = ProductionRuntimeHost.shared();
        AnalyzedProductionModel model = rt.currentModel();
        if (model == null) {
            host().toast(Component.literal("Production model not compiled yet."));
            return;
        }
        Player player = safeClientPlayer();
        List<ScanObservation> observations = rt.scanCollector().collectAll(
            player,
            RuntimeScanCollector.defaultNearbyRadius
        );
        stageBatch(extractor.extract(model, rt.sharedBeliefStore().snapshot(), observations));
    }

    public void stageBatch(ScanCandidateBatch batch) {
        this.currentBatch = batch;
        this.selectedIds.clear();
        this.selectedIds.addAll(batch.defaultSelectedIds());
        refresh();
    }

    public void applySelected() {
        ScanCandidateBatch batch = currentBatch;
        if (batch == null || selectedIds.isEmpty()) {
            host().toast(Component.literal("No scan candidates selected."));
            return;
        }
        ProductionBeliefStore store = ProductionRuntimeHost.shared().sharedBeliefStore();
        int applied = extractor.applySelectedCandidates(store, batch, selectedIds);
        host().toast(Component.literal("Applied " + applied + " confirmed production belief(s)."));
        if (applied > 0) {
            WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
            if (shell != null) {
                shell.requestReplan();
            }
        }
        // Re-extract so applied items disappear cleanly from the pending list.
        this.currentBatch = null;
        this.selectedIds.clear();
        refresh();
    }

    @Override
    protected void buildContent() {
        WidgetGroup<Widget> controls = new WidgetGroup<>();
        controls.useStyle(flexRow(), alignItemsCenter(), gap(6));

        CirrusButtonWidget scanBtn = new CirrusButtonWidget(132, 18)
                .label(Component.literal("Scan World & Storage"))
                .onPress(this::runLiveScan);
        scanBtn.useStyle(flexShrink(0));
        controls.addWidget(scanBtn);

        CirrusButtonWidget applyBtn = new CirrusButtonWidget(112, 18)
                .label(Component.literal("Apply Checked (" + selectedIds.size() + ")"))
                .onPress(this::applySelected);
        applyBtn.useStyle(flexShrink(0));
        controls.addWidget(applyBtn);

        content().addWidget(controls);

        ScanCandidateBatch batch = currentBatch;
        if (batch == null) {
            content().addWidget(
                muted(
                    Component.literal(
                        "Click 'Scan World & Storage' to detect nearby machines, inventory/ME stocks, and optional wormhole systems."
                    )
                )
            );
            return;
        }

        content().addWidget(
            row(
                value(Component.literal("Scan Candidates")),
                muted(
                    Component.literal(
                        batch.facilityCandidateCount() + " fac · "
                                + batch.wormholeCandidateCount() + " wh · "
                                + batch.stockCandidateCount() + " stock"
                    )
                )
            )
        );

        int shown = 0;
        for (ScanCandidate candidate : batch.candidates()) {
            if (!matches(candidate.displayTitle(), candidate.reason(), candidate.suggestedKind().name())) {
                continue;
            }
            content().addWidget(candidateCard(candidate));
            shown++;
            if (shown >= 60) {
                content().addWidget(muted(Component.literal("Showing top 60 candidates — use search to filter.")));
                break;
            }
        }
        if (shown == 0) {
            content().addWidget(muted(Component.literal("Everything scanned is already confirmed in your belief ledger.")));
        }
    }

    private Widget candidateCard(ScanCandidate candidate) {
        PanelCard card = card();
        String id = candidate.candidateId();
        card.addWidget(
            row(
                value(Component.literal("[" + candidate.suggestedKind().name() + "] " + candidate.displayTitle())),
                toggle(
                    () -> selectedIds.contains(id),
                    checked -> {
                        if (checked) {
                            selectedIds.add(id);
                        } else {
                            selectedIds.remove(id);
                        }
                    }
                )
            )
        );
        card.addWidget(row(muted(Component.literal(candidate.reason()))));
        return card;
    }

    private static @Nullable Player safeClientPlayer() {
        try {
            return Minecraft.getInstance().player;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
