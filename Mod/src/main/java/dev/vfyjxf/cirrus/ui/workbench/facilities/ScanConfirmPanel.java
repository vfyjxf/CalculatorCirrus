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
import dev.vfyjxf.cirrus.ui.workbench.production.ProductionAnalyticsPanelWidget;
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

    private static Component scanTr(String suffix, Object... args) {
        return Component.translatable("cirrus.ui.workbench.facilities.scan." + suffix, args);
    }

    public void runLiveScan() {
        ProductionRuntimeHost rt = ProductionRuntimeHost.shared();
        AnalyzedProductionModel model = rt.currentModel();
        if (model == null) {
            host().toast(scanTr("not_ready"));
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
            host().toast(scanTr("none_selected"));
            return;
        }
        ProductionBeliefStore store = ProductionRuntimeHost.shared().sharedBeliefStore();
        int applied = extractor.applySelectedCandidates(store, batch, selectedIds);
        host().toast(scanTr("applied", applied));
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
                .label(scanTr("scan_button"))
                .onPress(this::runLiveScan);
        scanBtn.useStyle(flexShrink(0));
        controls.addWidget(scanBtn);

        CirrusButtonWidget applyBtn = new CirrusButtonWidget(124, 18)
                .label(scanTr("apply_selected", selectedIds.size()))
                .onPress(this::applySelected);
        applyBtn.useStyle(flexShrink(0));
        controls.addWidget(applyBtn);

        content().addWidget(controls);

        ScanCandidateBatch batch = currentBatch;
        if (batch == null) {
            content().addWidget(muted(scanTr("empty_hint")));
            return;
        }

        content().addWidget(
            row(
                value(scanTr("candidates_title")),
                muted(
                    scanTr(
                        "summary",
                        batch.facilityCandidateCount(),
                        batch.wormholeCandidateCount(),
                        batch.stockCandidateCount()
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
                content().addWidget(muted(scanTr("truncated")));
                break;
            }
        }
        if (shown == 0) {
            content().addWidget(muted(scanTr("all_saved")));
        }
    }

    private Widget candidateCard(ScanCandidate candidate) {
        PanelCard card = card();
        String id = candidate.candidateId();
        Component title = Component.empty()
                .append("[")
                .append(ProductionAnalyticsPanelWidget.entryKindLabel(candidate.suggestedKind()))
                .append("] ")
                .append(Component.literal(candidate.displayTitle()));
        card.addWidget(
            row(
                value(title),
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
