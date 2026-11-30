package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisual;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rich OreUI tooltip builders for DAG nodes, stage locator blocks, selection preview controls, and flow capsule actions.
 */
public final class DagRichTooltips {

    private DagRichTooltips() {}

    public static OreUiRichTooltip stepNode(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        boolean critical,
        boolean hasBeacon,
        int upstreamCount,
        int downstreamCount
    ) {
        PlanStep step = node.step();
        CirrusPalette.StepTint tint = palette.stepTint(step);
        Component title = stepTitle(step, visuals, resolver);
        String subtitle = stepSubtitle(node, visuals, resolver);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title).icon(primaryIconOf(step, visuals))
                .subtitle(subtitle).badge(kindTag(step), tint.accent());

        // Graphical recipe / conversion flow strip when inputs or outputs exist.
        if (!visuals.inputAmounts().isEmpty() || !visuals.inputs().isEmpty()) {
            List<OreUiRichTooltip.ItemBadge> inputs = new ArrayList<>();
            if (!visuals.inputAmounts().isEmpty()) {
                for (StepNodeCardRenderer.InputAmount entry : visuals.inputAmounts()) {
                    inputs.add(
                        OreUiRichTooltip.ItemBadge.of(
                            entry.resource(),
                            entry.amount() > 0L ? "\u00d7" + WorkbenchFormatters.formatAmount(entry.amount()) : null
                        )
                    );
                }
            } else {
                for (var resource : visuals.inputs()) {
                    inputs.add(OreUiRichTooltip.ItemBadge.of(resource, null));
                }
            }
            List<OreUiRichTooltip.ItemBadge> outputs = new ArrayList<>();
            if (visuals.primaryOutput() != null) {
                long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
                outputs.add(
                    OreUiRichTooltip.ItemBadge.of(
                        visuals.primaryOutput(),
                        outAmt > 0L ? "\u00d7" + WorkbenchFormatters.formatAmount(outAmt) : null
                    )
                );
            }
            builder.itemFlow(Component.translatable("cirrus.ui.workbench.flow.tip_flow"), inputs, outputs);
        }

        // Semantic metric pills.
        List<OreUiRichTooltip.Pill> pills = new ArrayList<>();
        double wait = step.stepCost().passiveWaitSeconds();
        double equip = step.stepCost().machineSetupCapital();
        if (wait > 0.05) {
            pills.add(
                OreUiRichTooltip.Pill.of(
                    CirrusLangs.Workbench.Flow.timeWait.get(WorkbenchFormatters.formatSeconds(wait)).getString(),
                    OreUiRichTooltip.Tone.costP
                )
            );
        }
        if (equip > 0.0) {
            pills.add(OreUiRichTooltip.Pill.of("Equip " + CoPilotPaint.decimal(equip, 1), OreUiRichTooltip.Tone.costK));
        }
        if (critical) {
            pills.add(OreUiRichTooltip.Pill.colored(Component.translatable("cirrus.ui.workbench.flow.tip_critical"), palette.edgeCriticalPath()));
        }
        if (hasBeacon) {
            pills.add(OreUiRichTooltip.Pill.of("Decision !", OreUiRichTooltip.Tone.warning));
        }
        for (StepNodeCardRenderer.ValueTelemetry val : visuals.recipeValues()) {
            ValueTypeVisual visual = ValueTypeVisualRegistry.resolve(val.typeId());
            pills.add(
                OreUiRichTooltip.Pill.colored(
                    Component.literal(visual.formatCompact(val.totalAmount())),
                    visual.accentColor(palette)
                )
            );
        }
        if (!pills.isEmpty()) {
            builder.pills(pills);
        }

        if (visuals.machine() != null && !visuals.machine().isEmpty()) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.machine"),
                CoPilotPaint.machineName(visuals.machine()),
                OreUiRichTooltip.Tone.primary
            );
        }
        builder.keyValue(
            Component.translatable("cirrus.ui.workbench.flow.tip_topology"),
            Component.literal("\u2191 " + upstreamCount + " in \u00b7 \u2193 " + downstreamCount + " out"),
            OreUiRichTooltip.Tone.secondary
        );
        builder.footer(Component.translatable("cirrus.ui.workbench.flow.tip_step_footer"));
        return builder.build();
    }

    public static OreUiRichTooltip stageSummary(
        int displayStageIndex,
        List<DagNodeBox> nodes,
        Map<String, StepNodeCardRenderer.StepVisuals> visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        Set<String> criticalStepIds,
        Map<String, String> beacons,
        double planTotalTime
    ) {
        String stageCode = String.format("STAGE %02d", displayStageIndex + 1);
        String role = stageRoleLabel(nodes);
        boolean hasCritical = false;
        boolean hasBeacon = false;
        double totalWork = 0.0;
        double totalWait = 0.0;
        int accent = palette.focusRing();
        List<OreUiRichTooltip.ItemEntry> rows = new ArrayList<>(nodes.size());
        for (DagNodeBox node : nodes) {
            PlanStep step = node.step();
            StepNodeCardRenderer.StepVisuals data = visuals
                    .getOrDefault(node.stepId(), StepNodeCardRenderer.StepVisuals.empty());
            CirrusPalette.StepTint tint = palette.stepTint(step);
            if (rows.isEmpty()) {
                accent = tint.accent();
            }
            if (criticalStepIds.contains(node.stepId())) {
                hasCritical = true;
            }
            if (beacons.containsKey(node.stepId())) {
                hasBeacon = true;
            }
            totalWork += step.stepCost().humanActiveSeconds();
            totalWait += step.stepCost().passiveWaitSeconds();
            Component name = stepTitle(step, data, resolver);
            double stepWait = step.stepCost().passiveWaitSeconds();
            String trailing = stepWait > 0.05
                    ? kindShort(step) + " \u00b7 " + WorkbenchFormatters.formatSeconds(stepWait)
                    : kindShort(step);
            rows.add(
                OreUiRichTooltip.ItemEntry.of(
                    CoPilotPaint.stackOf(primaryIconOf(step, data), 1L),
                    name,
                    Component.literal(trailing),
                    tint.accent()
                )
            );
        }

        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(stageCode + " \u00b7 " + role)
                .subtitle(nodes.size() + (nodes.size() == 1 ? " step in stage" : " steps in stage")).badge(
                    hasCritical ? "CRITICAL" : nodes.size() + " STEPS",
                    hasCritical ? palette.edgeCriticalPath() : accent
                );

        builder.itemList(Component.translatable("cirrus.ui.workbench.flow.tip_steps"), rows, 5);

        List<OreUiRichTooltip.Pill> pills = new ArrayList<>();
        if (totalWait > 0.05) {
            double share = planTotalTime > 0.0 ? Math.min(1.0, totalWait / planTotalTime) : 0.0;
            builder.meter(
                Component.translatable("cirrus.ui.workbench.flow.tip_time_share"),
                share,
                Component.literal(WorkbenchFormatters.formatSeconds(totalWait) + " (" + CoPilotPaint.percent(share) + ")"),
                hasCritical ? palette.edgeCriticalPath() : accent
            );
            pills.add(
                OreUiRichTooltip.Pill.of(
                    CirrusLangs.Workbench.Flow.timeWait.get(WorkbenchFormatters.formatSeconds(totalWait)).getString(),
                    OreUiRichTooltip.Tone.costP
                )
            );
        }
        if (hasBeacon) {
            pills.add(OreUiRichTooltip.Pill.of("Needs Choice", OreUiRichTooltip.Tone.warning));
        }
        builder.pills(pills);
        builder.footer(Component.translatable("cirrus.ui.workbench.flow.tip_stage_footer"));
        return builder.build();
    }

    public static OreUiRichTooltip capsuleAction(SpatialDagCanvasWidget.CapsuleAction action) {
        return switch (action) {
            case viewDag ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.flow_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.flow_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.flow_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key1")).build();
            case viewLedger ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.ledger_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.ledger_badge"), OreUiRichTooltip.Tone.costS)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.ledger_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key2")).build();
            case viewChecklist ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.list_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.list_badge"), OreUiRichTooltip.Tone.positive)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.list_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key3")).build();
            case layoutLr -> OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.lr_title"))
                    .badge(Component.translatable("cirrus.ui.workbench.flow.cap.layout_badge"), OreUiRichTooltip.Tone.accent)
                    .text(Component.translatable("cirrus.ui.workbench.flow.cap.lr_desc"), OreUiRichTooltip.Tone.secondary)
                    .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_r")).build();
            case layoutTb ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.tb_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.layout_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.tb_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_r")).build();
            case layoutRl -> OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.rl_title"))
                    .badge(Component.translatable("cirrus.ui.workbench.flow.cap.layout_badge"), OreUiRichTooltip.Tone.accent)
                    .text(Component.translatable("cirrus.ui.workbench.flow.cap.rl_desc"), OreUiRichTooltip.Tone.secondary)
                    .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_r")).build();
            case layoutBt ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.bt_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.layout_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.bt_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_r")).build();
            case layoutSwimlane ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.lane_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.layout_badge"), OreUiRichTooltip.Tone.costC)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.lane_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_r")).build();
            case edgeOrthogonal ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.edge_ortho_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.edges_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.edge_ortho_desc"), OreUiRichTooltip.Tone.secondary)
                        .build();
            case edgeStraight ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.edge_straight_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.edges_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.edge_straight_desc"), OreUiRichTooltip.Tone.secondary)
                        .build();
            case edgeCurved ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.edge_curved_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.edges_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.edge_curved_desc"), OreUiRichTooltip.Tone.secondary)
                        .build();
            case fit ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.fit_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.fit_badge"), OreUiRichTooltip.Tone.positive)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.fit_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_f")).build();
            case zoomReadout -> OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.zoom_title"))
                    .badge(Component.translatable("cirrus.ui.workbench.flow.cap.zoom_badge"), OreUiRichTooltip.Tone.muted)
                    .text(Component.translatable("cirrus.ui.workbench.flow.cap.zoom_desc"), OreUiRichTooltip.Tone.secondary)
                    .build();
            case autoLayout ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.reset_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.reset_badge"), OreUiRichTooltip.Tone.warning)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.reset_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.key_l")).build();
            case viewMenu ->
                OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.cap.menu_title"))
                        .badge(Component.translatable("cirrus.ui.workbench.flow.cap.menu_badge"), OreUiRichTooltip.Tone.accent)
                        .text(Component.translatable("cirrus.ui.workbench.flow.cap.menu_desc"), OreUiRichTooltip.Tone.secondary)
                        .footer(Component.translatable("cirrus.ui.workbench.flow.cap.menu_footer")).build();
        };
    }

    public static @Nullable ComponentStackKey primaryIconOf(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        if (visuals.primaryOutput() != null) {
            return visuals.primaryOutput();
        }
        if (step instanceof AcquireStep acquire) {
            return acquire.resource();
        }
        if (step instanceof LinePullStep pull) {
            return pull.resource();
        }
        if (step instanceof SetupLineStep setup) {
            return setup.targetOutput();
        }
        if (step instanceof ProvisionMachineStep provision) {
            return provision.machine().contentKey().orElse(null);
        }
        if (!visuals.outputs().isEmpty()) {
            return visuals.outputs().get(0);
        }
        if (!visuals.inputs().isEmpty()) {
            return visuals.inputs().get(0);
        }
        return null;
    }

    public static Component stepTitle(
        PlanStep step,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver
    ) {
        if (step instanceof ProvisionMachineStep provision) {
            return resolver != null
                    ? resolver.machineNameOf(provision.machine())
                    : CoPilotPaint.machineName(provision.machine());
        }
        var icon = primaryIconOf(step, visuals);
        Component base = icon == null
                ? Component.literal(CoPilotPaint.humanizeId(step.stepId()))
                : resolver != null ? StepNodeCardRenderer.nameOf(icon, resolver) : CoPilotPaint.resourceName(icon);
        long amt = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
        if (amt > 1L) {
            return base.copy().append(Component.literal(" \u00d7" + WorkbenchFormatters.formatAmount(amt)));
        }
        return base;
    }

    private static String stepSubtitle(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver
    ) {
        String stage = String.format("Stage %02d", node.layer() + 1);
        if (visuals.machine() != null && !visuals.machine().isEmpty()) {
            Component mName = resolver != null
                    ? resolver.machineNameOf(visuals.machine())
                    : CoPilotPaint.machineName(visuals.machine());
            return stage + " \u00b7 " + mName.getString();
        }
        if (node.step() instanceof AcquireStep acquire) {
            return stage + " \u00b7 " + CoPilotPaint.humanizeId(acquire.acquisitionKind().name());
        }
        if (node.step() instanceof SetupLineStep setup) {
            return stage + " \u00b7 " + CoPilotPaint.humanizeId(setup.systemId().toString());
        }
        return stage + " \u00b7 " + node.stepId();
    }

    public static Component kindTag(PlanStep step) {
        return Component.literal(kindShort(step));
    }

    public static String kindShort(PlanStep step) {
        return switch (step) {
            case AcquireStep ignored -> "ACQUIRE";
            case CraftStep ignored -> "CRAFT";
            case ConvertStep ignored -> "CONVERT";
            case CycleLoopStep ignored -> "CYCLE";
            case ProvisionMachineStep ignored -> "BUILD";
            case SetupLineStep ignored -> "AUTO LINE";
            case LinePullStep ignored -> "PULL";
        };
    }

    private static String stageRoleLabel(List<DagNodeBox> nodes) {
        boolean hasAcquire = false;
        boolean hasBuild = false;
        boolean hasCraft = false;
        boolean hasLine = false;
        for (DagNodeBox node : nodes) {
            PlanStep step = node.step();
            if (step instanceof AcquireStep || step instanceof LinePullStep) {
                hasAcquire = true;
            } else if (step instanceof ProvisionMachineStep) {
                hasBuild = true;
            } else if (step instanceof SetupLineStep) {
                hasLine = true;
            } else {
                hasCraft = true;
            }
        }
        if (hasAcquire && hasBuild && !hasCraft) {
            return "Inputs & Machines";
        }
        if (hasAcquire && !hasCraft && !hasLine) {
            return "Raw Acquisition";
        }
        if (hasLine && !hasCraft) {
            return "Automation Setup";
        }
        if (hasCraft) {
            return "Processing";
        }
        return "Stage";
    }
}
