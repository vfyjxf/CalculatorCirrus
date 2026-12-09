package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleChamberGeometry;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeGaugeRenderer;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisual;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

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
        return stepNode(node, visuals, resolver, palette, critical, hasBeacon, upstreamCount, downstreamCount, null);
    }

    public static OreUiRichTooltip stepNode(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        boolean critical,
        boolean hasBeacon,
        int upstreamCount,
        int downstreamCount,
        @Nullable Consumer<MachineEntry> onPickMachine
    ) {
        return stepNode(node, visuals, resolver, palette, critical, hasBeacon, upstreamCount, downstreamCount, onPickMachine, true);
    }

    public static OreUiRichTooltip stepNode(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        boolean critical,
        boolean hasBeacon,
        int upstreamCount,
        int downstreamCount,
        @Nullable Consumer<MachineEntry> onPickMachine,
        boolean includeInteractiveMachineGrid
    ) {
        PlanStep step = node.step();
        CycleTopologyModel.Analysis cycleAnalysis = visuals.cycleAnalysis();
        if (step instanceof CycleLoopStep loop && cycleAnalysis != null) {
            return cycleStepNode(
                node,
                loop,
                cycleAnalysis,
                visuals,
                resolver,
                palette,
                critical,
                hasBeacon
            );
        }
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
                            entry.displayedResource(),
                            entry.amount() > 0L ? WorkbenchFormatters.formatResourceFlow(entry.resource(), entry.amount()) : null
                        )
                    );
                }
            } else {
                for (var resource : visuals.inputs()) {
                    inputs.add(OreUiRichTooltip.ItemBadge.of(resource, null));
                }
            }
            List<OreUiRichTooltip.ItemBadge> outputs = new ArrayList<>();
            if (!visuals.outputAmounts().isEmpty()) {
                for (StepNodeCardRenderer.InputAmount entry : visuals.outputAmounts()) {
                    outputs.add(
                        OreUiRichTooltip.ItemBadge.of(
                            entry.displayedResource(),
                            entry.amount() > 0L ? WorkbenchFormatters.formatResourceFlow(entry.resource(), entry.amount()) : null
                        )
                    );
                }
            } else if (visuals.primaryOutput() != null) {
                long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
                outputs.add(
                    OreUiRichTooltip.ItemBadge.of(
                        visuals.displayedPrimaryOutput(),
                        outAmt > 0L ? WorkbenchFormatters.formatResourceFlow(visuals.primaryOutput(), outAmt) : null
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
        if (visuals.outputEquivalence() != null && visuals.outputEquivalence().isGeneralized()) {
            pills.add(
                OreUiRichTooltip.Pill.colored(
                    StepNodeCardRenderer.formatEquivalencePill(visuals.outputEquivalence()),
                    tint.accent()
                )
            );
        }
        if (!pills.isEmpty()) {
            builder.pills(pills);
        }

        if (visuals.outputEquivalence() != null && visuals.outputEquivalence().isGeneralized()) {
            var eq = visuals.outputEquivalence();
            if (eq.displayTag().isPresent()) {
                String tagStr = "#" + eq.displayTag().get().location();
                Component tagSummary = eq.isExactTagCover()
                        ? Component.translatable("cirrus.ui.workbench.flow.node.equiv_tip_tag_exact", tagStr)
                        : Component.translatable(
                            "cirrus.ui.workbench.flow.node.equiv_tip_tag_partial",
                            tagStr,
                            eq.tagMatchedCount(),
                            eq.tagTotalCount()
                        );
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.node.equiv_tip_section"),
                    tagSummary,
                    OreUiRichTooltip.Tone.accent
                );
            }
            Component mixSummary = Component.translatable(
                eq.uniformPerBatch()
                        ? "cirrus.ui.workbench.flow.node.equiv_tip_uniform"
                        : "cirrus.ui.workbench.flow.node.equiv_tip_mixable",
                eq.acceptedMembers().size()
            );
            builder.text(mixSummary, OreUiRichTooltip.Tone.secondary);
            List<OreUiRichTooltip.ItemEntry> previewEntries = new ArrayList<>();
            for (StackKey member : eq.acceptedMembers()) {
                previewEntries.add(
                    OreUiRichTooltip.ItemEntry.of(
                        member,
                        StepNodeCardRenderer.nameOf(member, resolver),
                        Component.empty(),
                        OreUiRichTooltip.Tone.primary
                    )
                );
                if (previewEntries.size() >= 6) {
                    break;
                }
            }
            if (!previewEntries.isEmpty()) {
                builder.itemList(null, previewEntries, 6);
            }
        }

        if (visuals.machine() != null && !visuals.machine().isEmpty()) {
            Component machineLabel = StepNodeCardRenderer.machineNameOf(visuals.machine(), resolver);
            if (visuals.machineSpecialized()) {
                machineLabel = Component.literal(machineLabel.getString() + " \u00b7 *");
            }
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.machine"),
                machineLabel,
                visuals.machineSpecialized() ? OreUiRichTooltip.Tone.warning : OreUiRichTooltip.Tone.primary
            );
        }
        builder.keyValue(
            Component.translatable("cirrus.ui.workbench.flow.tip_topology"),
            Component.literal("\u2191 " + upstreamCount + " in \u00b7 \u2193 " + downstreamCount + " out"),
            OreUiRichTooltip.Tone.secondary
        );
        boolean addedMachineGrid = includeInteractiveMachineGrid
                && appendCompatibleMachineGrid(builder, visuals, resolver, 10, 3, onPickMachine);
        builder.footer(
            Component.translatable(
                addedMachineGrid
                        ? "cirrus.ui.workbench.flow.tip_machine_footer"
                        : "cirrus.ui.workbench.flow.tip_step_footer"
            )
        );
        return builder.build();
    }

    private static OreUiRichTooltip cycleStepNode(
        DagNodeBox node,
        CycleLoopStep loop,
        CycleTopologyModel.Analysis cycle,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        boolean critical,
        boolean hasBeacon
    ) {
        CirrusPalette.StepTint tint = palette.stepTint(loop);
        Component title = stepTitle(loop, visuals, resolver);
        String roundsSummary = Component.translatable(
            "cirrus.ui.workbench.flow.node.cycle_steps_rounds",
            WorkbenchFormatters.formatAmount(cycle.iterations()),
            cycle.steps().size()
        ).getString();
        String subtitle = String.format("Stage %02d \u00b7 %s", node.layer() + 1, roundsSummary);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title)
                .icon(cycle.primaryOutput())
                .subtitle(subtitle)
                .badge(StepNodeCardRenderer.cycleArchetypeLabel(cycle.archetype()), tint.accent());

        // 1. Graphical Net Mass Balance: External Feeds -> Net Outputs
        if (!cycle.feedInputs().isEmpty() || !cycle.netOutputs().isEmpty()) {
            List<OreUiRichTooltip.ItemBadge> feedBadges = new ArrayList<>();
            for (CycleTopologyModel.ResourceFlow feed : cycle.feedInputs()) {
                feedBadges.add(
                    OreUiRichTooltip.ItemBadge.of(
                        StepNodeCardRenderer.contentStackOf(feed.resource(), resolver),
                        Component.literal(WorkbenchFormatters.formatResourceFlow(feed.resource(), feed.totalAmount()))
                    )
                );
            }
            List<OreUiRichTooltip.ItemBadge> outBadges = new ArrayList<>();
            for (CycleTopologyModel.ResourceFlow out : cycle.netOutputs()) {
                outBadges.add(
                    OreUiRichTooltip.ItemBadge.of(
                        StepNodeCardRenderer.contentStackOf(out.resource(), resolver),
                        Component.literal(WorkbenchFormatters.formatResourceFlow(out.resource(), out.totalAmount()))
                    )
                );
            }
            builder.itemFlow(Component.translatable("cirrus.ui.workbench.flow.tip_flow"), feedBadges, outBadges);
        }

        // 2. Essential cycle metric pills (wait / equip / critical / decision)
        List<OreUiRichTooltip.Pill> pills = new ArrayList<>();
        double wait = loop.stepCost().passiveWaitSeconds();
        double equip = loop.stepCost().machineSetupCapital();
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
            pills.add(
                OreUiRichTooltip.Pill.colored(
                    Component.translatable("cirrus.ui.workbench.flow.tip_critical"),
                    palette.edgeCriticalPath()
                )
            );
        }
        if (hasBeacon) {
            pills.add(OreUiRichTooltip.Pill.of("Decision !", OreUiRichTooltip.Tone.warning));
        }
        if (!pills.isEmpty()) {
            builder.pills(pills);
        }

        // 3. Bookmark-style graphical single-iteration recipe rows (zero truncated name walls,
        //    with Shift-pin + vertical & per-row horizontal scroll support for long/wide loops)
        boolean hasInteractiveFlow = false;
        if (!cycle.steps().isEmpty()) {
            List<OreUiRichTooltip.RecipeRow> stepRows = new ArrayList<>(cycle.steps().size());
            List<List<Map.Entry<StackKey, Long>>> rowInputSpecs = new ArrayList<>(cycle.steps().size());
            List<List<Map.Entry<StackKey, Long>>> rowOutputSpecs = new ArrayList<>(cycle.steps().size());
            List<@Nullable MachineEntry> rowMachines = new ArrayList<>(cycle.steps().size());
            for (CycleTopologyModel.StepFlowSummary summary : cycle.steps()) {
                List<OreUiRichTooltip.ItemBadge> ins = new ArrayList<>(summary.inputsPerIter().size());
                List<Map.Entry<StackKey, Long>> inSpecs = new ArrayList<>(summary.inputsPerIter().size());
                for (var e : summary.inputsPerIter().entrySet()) {
                    StackKey res = e.getKey();
                    long amt = e.getValue();
                    inSpecs.add(Map.entry(res, amt));
                    Component countLabel = amt > 1L || WorkbenchFormatters.isFluid(res)
                            ? Component.literal(WorkbenchFormatters.formatResourceFlow(res, amt))
                            : null;
                    ins.add(OreUiRichTooltip.ItemBadge.of(StepNodeCardRenderer.contentStackOf(res, resolver), countLabel));
                }
                List<OreUiRichTooltip.ItemBadge> outs = new ArrayList<>(summary.outputsPerIter().size());
                List<Map.Entry<StackKey, Long>> outSpecs = new ArrayList<>(summary.outputsPerIter().size());
                for (var e : summary.outputsPerIter().entrySet()) {
                    StackKey res = e.getKey();
                    long amt = e.getValue();
                    outSpecs.add(Map.entry(res, amt));
                    Component countLabel = amt > 1L || WorkbenchFormatters.isFluid(res)
                            ? Component.literal(WorkbenchFormatters.formatResourceFlow(res, amt))
                            : null;
                    outs.add(OreUiRichTooltip.ItemBadge.of(StepNodeCardRenderer.contentStackOf(res, resolver), countLabel));
                }
                MachineEntry machine = summary.machine();
                StackKey machineKey = machine == null || machine.isEmpty()
                        ? null
                        : machine.contentKey().orElse(null);
                ContentStack<?, ?> machineStack = machineKey == null
                        ? null
                        : StepNodeCardRenderer.contentStackOf(machineKey, resolver);
                Component trailing = Component.literal("\u00d7" + WorkbenchFormatters.formatAmount(summary.batchesPerIter()));
                stepRows.add(
                    OreUiRichTooltip.RecipeRow.of(
                        Component.literal("#" + (summary.index() + 1)),
                        ins,
                        machineStack,
                        outs,
                        trailing,
                        OreUiRichTooltip.Tone.secondary
                    )
                );
                rowInputSpecs.add(List.copyOf(inSpecs));
                rowOutputSpecs.add(List.copyOf(outSpecs));
                rowMachines.add(machine);
            }
            final List<List<Map.Entry<StackKey, Long>>> inSpecsSnap = List.copyOf(rowInputSpecs);
            final List<List<Map.Entry<StackKey, Long>>> outSpecsSnap = List.copyOf(rowOutputSpecs);
            final List<@Nullable MachineEntry> machinesSnap = rowMachines;
            final long totalIterations = Math.max(1L, cycle.iterations());
            OreUiRichTooltip.RecipeFlowInteraction flowInteraction = new OreUiRichTooltip.RecipeFlowInteraction() {
                @Override
                public @Nullable OreUiRichTooltip tooltipForBadge(
                    int rowIndex,
                    boolean output,
                    int badgeIndex,
                    OreUiRichTooltip.ItemBadge badge
                ) {
                    var rowsList = output ? outSpecsSnap : inSpecsSnap;
                    if (rowIndex < 0 || rowIndex >= rowsList.size()) {
                        return null;
                    }
                    var entries = rowsList.get(rowIndex);
                    if (badgeIndex < 0 || badgeIndex >= entries.size()) {
                        return null;
                    }
                    var spec = entries.get(badgeIndex);
                    StackKey res = spec.getKey();
                    long perIter = spec.getValue();
                    OreUiRichTooltip.Builder sub = OreUiRichTooltip.builder(StepNodeCardRenderer.nameOf(res, resolver))
                            .subtitle(res.displayId())
                            .badge(
                                output ? "OUT" : "IN",
                                output ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                            );
                    if (badge.stack() != null && !badge.stack().isEmpty()) {
                        sub.icon(badge.stack());
                    } else {
                        sub.icon(res);
                    }
                    sub.keyValue(
                        Component.literal("#" + (rowIndex + 1)),
                        Component.translatable(
                            "cirrus.ui.workbench.flow.node.cycle_per_round",
                            WorkbenchFormatters.formatResourceFlow(res, perIter)
                        ),
                        output ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.primary
                    );
                    if (totalIterations > 1L) {
                        long totalAmt;
                        try {
                            totalAmt = Math.multiplyExact(perIter, totalIterations);
                        } catch (ArithmeticException overflow) {
                            totalAmt = Long.MAX_VALUE;
                        }
                        sub.keyValue(
                            Component.literal("\u00d7" + WorkbenchFormatters.formatAmount(totalIterations)),
                            Component.literal(WorkbenchFormatters.formatResourceFlow(res, totalAmt)),
                            OreUiRichTooltip.Tone.secondary
                        );
                    }
                    return sub.build();
                }

                @Override
                public @Nullable OreUiRichTooltip tooltipForMachine(int rowIndex, @Nullable ContentStack<?, ?> machineStack) {
                    if (rowIndex < 0 || rowIndex >= machinesSnap.size()) {
                        return null;
                    }
                    MachineEntry m = machinesSnap.get(rowIndex);
                    if (m == null || m.isEmpty()) {
                        return null;
                    }
                    OreUiRichTooltip.Builder sub = OreUiRichTooltip.builder(StepNodeCardRenderer.machineNameOf(m, resolver))
                            .badge("#" + (rowIndex + 1), OreUiRichTooltip.Tone.accent);
                    if (machineStack != null && !machineStack.isEmpty()) {
                        sub.icon(machineStack);
                    }
                    StackKey key = m.contentKey().orElse(null);
                    sub.subtitle(key != null ? key.displayId() : m.canonicalKey());
                    return sub.build();
                }
            };
            builder.recipeFlowRows(
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_pipeline_heading", cycle.steps().size()),
                stepRows,
                8,
                flowInteraction
            );
            hasInteractiveFlow = true;
        }

        builder.footer(
            Component.translatable(
                node.expandedLoop()
                        ? (hasInteractiveFlow
                                ? "cirrus.ui.workbench.flow.node.cycle_collapse_pin_hint"
                                : "cirrus.ui.workbench.flow.node.cycle_collapse_hint")
                        : (hasInteractiveFlow
                                ? "cirrus.ui.workbench.flow.node.cycle_expand_pin_hint"
                                : "cirrus.ui.workbench.flow.node.cycle_expand_hint")
            )
        );
        return builder.build();
    }

    /**
     * Dedicated tooltip for chrome zones inside an expanded {@link CycleLoopStep} subgraph
     * (terminal bay headers and return-carrier bus strip).
     */
    public static @Nullable OreUiRichTooltip expandedCycleChromeTooltip(
        DagNodeBox node,
        StepNodeCardRenderer.ExpandedCycleChromeRegion region,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette
    ) {
        CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
        if (cycle == null || region == StepNodeCardRenderer.ExpandedCycleChromeRegion.header) {
            return null;
        }
        return switch (region) {
            case feedBayHeader -> cyclePortBayTooltip(
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_feed_heading"),
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_port_feed"),
                OreUiRichTooltip.Tone.accent,
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_bay_feed_desc"),
                CycleChamberGeometry.feedPortsOf(cycle),
                resolver,
                true
            );
            case catalystBayHeader -> cyclePortBayTooltip(
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_seed_heading"),
                Component.translatable("cirrus.ui.workbench.flow.sub.role_catalyst"),
                OreUiRichTooltip.Tone.warning,
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_bay_catalyst_desc"),
                CycleChamberGeometry.catalystPortsOf(cycle),
                resolver,
                false
            );
            case outputBayHeader -> cyclePortBayTooltip(
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_output_heading"),
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_port_out"),
                OreUiRichTooltip.Tone.positive,
                Component.translatable("cirrus.ui.workbench.flow.node.cycle_bay_output_desc"),
                cycle.rightPorts(),
                resolver,
                true
            );
            case returnBusHeader -> cycleReturnBusTooltip(cycle, resolver, palette);
            case header -> null;
        };
    }

    private static OreUiRichTooltip cyclePortBayTooltip(
        Component title,
        Component badge,
        OreUiRichTooltip.Tone tone,
        Component description,
        List<CycleTopologyModel.BoundaryPort> ports,
        @Nullable PlanVisualResolver resolver,
        boolean showTotalAmount
    ) {
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title)
                .badge(badge, tone)
                .text(description, OreUiRichTooltip.Tone.secondary);
        List<OreUiRichTooltip.ItemEntry> entries = new ArrayList<>(ports.size());
        for (CycleTopologyModel.BoundaryPort port : ports) {
            long amount = showTotalAmount ? port.totalAmount() : port.perIterAmount();
            Component trailing = amount > 0L
                    ? Component.literal(WorkbenchFormatters.formatResourceFlow(port.resource(), amount))
                    : null;
            entries.add(
                new OreUiRichTooltip.ItemEntry(
                    StepNodeCardRenderer.contentStackOf(port.resource(), resolver),
                    StepNodeCardRenderer.nameOf(port.resource(), resolver),
                    trailing,
                    tone,
                    null
                )
            );
        }
        builder.itemList(null, entries, 8);
        return builder.build();
    }

    private static OreUiRichTooltip cycleReturnBusTooltip(
        CycleTopologyModel.Analysis cycle,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette
    ) {
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(
            Component.translatable("cirrus.ui.workbench.flow.node.cycle_return_arc")
        )
                .badge(Component.literal(cycle.returnTrackCount() + "×"), palette.costC())
                .text(
                    Component.translatable("cirrus.ui.workbench.flow.node.cycle_return_bus_desc"),
                    OreUiRichTooltip.Tone.secondary
                );
        Map<StackKey, Long> carriers = new LinkedHashMap<>();
        for (CycleTopologyModel.InternalFlowEdge arc : cycle.returnArcs()) {
            if (arc.resource() != null) {
                carriers.merge(arc.resource(), arc.perIterAmount(), Long::sum);
            }
        }
        List<OreUiRichTooltip.ItemEntry> entries = new ArrayList<>(carriers.size());
        for (Map.Entry<StackKey, Long> entry : carriers.entrySet()) {
            Component trailing = Component.translatable(
                "cirrus.ui.workbench.flow.node.cycle_per_round",
                WorkbenchFormatters.formatResourceFlow(entry.getKey(), entry.getValue())
            );
            entries.add(
                OreUiRichTooltip.ItemEntry.of(
                    StepNodeCardRenderer.contentStackOf(entry.getKey(), resolver),
                    StepNodeCardRenderer.nameOf(entry.getKey(), resolver),
                    trailing,
                    palette.costC()
                )
            );
        }
        builder.itemList(null, entries, 8);
        return builder.build();
    }

    /**
     * Granular tooltip for an individual resource slot inside a DAG card (input, output, catalyst, seed, feed, acquire).
     */
    public static OreUiRichTooltip cardSlotTooltip(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        StepNodeCardRenderer.CardSubRegion.ResourceSlot slot,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette
    ) {
        StackKey res = slot.resource();
        Component name = StepNodeCardRenderer.nameOf(res, resolver);
        ContentStack<?, ?> stack = StepNodeCardRenderer.contentStackOf(res, resolver);
        Component roleBadge = switch (slot.role()) {
            case input -> Component.translatable("cirrus.ui.workbench.flow.sub.role_input");
            case output -> Component.translatable("cirrus.ui.workbench.flow.sub.role_output");
            case catalyst -> Component.translatable("cirrus.ui.workbench.flow.sub.role_catalyst");
            case seed -> Component.translatable("cirrus.ui.workbench.flow.sub.role_seed");
            case feed -> Component.translatable("cirrus.ui.workbench.flow.sub.role_feed");
            case acquireTarget -> Component.translatable("cirrus.ui.workbench.flow.sub.role_acquire");
            case linePullTarget -> Component.translatable("cirrus.ui.workbench.flow.sub.role_pull");
        };
        OreUiRichTooltip.Tone roleTone = switch (slot.role()) {
            case output -> OreUiRichTooltip.Tone.positive;
            case catalyst -> OreUiRichTooltip.Tone.warning;
            case seed -> OreUiRichTooltip.Tone.costC;
            default -> OreUiRichTooltip.Tone.accent;
        };
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(name)
                .subtitle(res.displayId())
                .badge(roleBadge, roleTone);
        if (stack != null && !stack.isEmpty()) {
            builder.icon(stack);
        } else {
            builder.icon(res);
        }
        builder.keyValue(
            Component.translatable("cirrus.ui.workbench.flow.sub.amount"),
            Component.literal(WorkbenchFormatters.formatResourceDetailed(res, slot.amount())),
            OreUiRichTooltip.Tone.primary
        );
        long batches = visuals.batchCount();
        if (batches > 1L
                && (slot.role() == StepNodeCardRenderer.SlotRole.input
                        || slot.role() == StepNodeCardRenderer.SlotRole.output)) {
            long perBatch = Math.max(1L, Math.round((double) slot.amount() / batches));
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.per_batch"),
                Component.literal(WorkbenchFormatters.formatResourceDetailed(res, perBatch)),
                OreUiRichTooltip.Tone.secondary
            );
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.batches"),
                Component.literal("\u00d7" + WorkbenchFormatters.formatAmount(batches)),
                OreUiRichTooltip.Tone.accent
            );
        }
        builder.keyValue(
            Component.translatable("cirrus.ui.workbench.database.mod_label"),
            Component.literal(res.namespace()),
            OreUiRichTooltip.Tone.secondary
        );
        appendPresentationMetadata(builder, visuals, slot);
        return builder.build();
    }

    private static void appendPresentationMetadata(
        OreUiRichTooltip.Builder builder,
        StepNodeCardRenderer.StepVisuals visuals,
        StepNodeCardRenderer.CardSubRegion.ResourceSlot slot
    ) {
        StepNodeCardRenderer.InputAmount matched = findSlotEntry(visuals, slot);
        if (matched == null || matched.sourceContent() == null || matched.sourceContent() == RecipeContent.empty()) {
            return;
        }
        RecipeContent sourceContent = matched.sourceContent();
        PresentationSide side = slot.role() == StepNodeCardRenderer.SlotRole.output
                ? PresentationSide.output
                : PresentationSide.input;
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.dagCard,
            side,
            matched.catalyst() || slot.role() == StepNodeCardRenderer.SlotRole.catalyst,
            slot.amount(),
            sourceContent.chance()
        );
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(sourceContent, ctx);
        Tooltip augmented = presentation.resolveTooltip(sourceContent, ctx, null);
        if (augmented == null) {
            return;
        }
        for (TooltipEntry entry : augmented.flatEntries()) {
            if (entry instanceof TooltipEntry.TextEntry(var text)) {
                builder.text(text, OreUiRichTooltip.Tone.secondary);
            }
        }
    }

    private static StepNodeCardRenderer.@Nullable InputAmount findSlotEntry(
        StepNodeCardRenderer.StepVisuals visuals,
        StepNodeCardRenderer.CardSubRegion.ResourceSlot slot
    ) {
        List<StepNodeCardRenderer.InputAmount> list = slot.role() == StepNodeCardRenderer.SlotRole.output
                ? visuals.outputAmounts()
                : visuals.inputAmounts();
        if (slot.index() >= 0 && slot.index() < list.size()) {
            StepNodeCardRenderer.InputAmount candidate = list.get(slot.index());
            if (candidate.resource().equals(slot.resource())) {
                return candidate;
            }
        }
        for (StepNodeCardRenderer.InputAmount candidate : list) {
            if (candidate.resource().equals(slot.resource())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Granular tooltip for the center flow bridge (pixel arrow / conversion arrow / cycle balance core).
     */
    public static OreUiRichTooltip cardFlowTooltip(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int upstreamCount,
        int downstreamCount
    ) {
        PlanStep step = node.step();
        CirrusPalette.StepTint tint = palette.stepTint(step);
        Component title = switch (step) {
            case ConvertStep ignored -> Component.translatable("cirrus.ui.workbench.flow.sub.convert_title");
            case CycleLoopStep ignored -> Component.translatable("cirrus.ui.workbench.flow.sub.cycle_title");
            default -> Component.translatable("cirrus.ui.workbench.flow.sub.flow_title");
        };
        long count = step instanceof CycleLoopStep ? visuals.iterations() : visuals.batchCount();
        Component badge = CirrusLangs.Workbench.Flow.batchesSuffix.get(WorkbenchFormatters.formatAmount(Math.max(1L, count)));
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title)
                .icon(primaryIconOf(step, visuals))
                .subtitle(stepSubtitle(node, visuals, resolver))
                .badge(badge, tint.accent());

        List<OreUiRichTooltip.ItemBadge> ins = new ArrayList<>();
        List<OreUiRichTooltip.ItemBadge> outs = new ArrayList<>();
        if (step instanceof CycleLoopStep && visuals.cycleAnalysis() != null) {
            CycleTopologyModel.Analysis cycle = visuals.cycleAnalysis();
            for (CycleTopologyModel.ResourceFlow f : cycle.feedInputs()) {
                ins.add(OreUiRichTooltip.ItemBadge.of(f.resource(), WorkbenchFormatters.formatResourceFlow(f.resource(), f.totalAmount())));
            }
            for (CycleTopologyModel.ResourceFlow o : cycle.netOutputs()) {
                outs.add(OreUiRichTooltip.ItemBadge.of(o.resource(), WorkbenchFormatters.formatResourceFlow(o.resource(), o.totalAmount())));
            }
        } else {
            for (StepNodeCardRenderer.InputAmount entry : visuals.inputAmounts()) {
                ins.add(OreUiRichTooltip.ItemBadge.of(entry.resource(), WorkbenchFormatters.formatResourceFlow(entry.resource(), entry.amount())));
            }
            if (!visuals.outputAmounts().isEmpty()) {
                for (StepNodeCardRenderer.InputAmount entry : visuals.outputAmounts()) {
                    outs.add(OreUiRichTooltip.ItemBadge.of(entry.resource(), WorkbenchFormatters.formatResourceFlow(entry.resource(), entry.amount())));
                }
            } else if (visuals.primaryOutput() != null) {
                long outAmt = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
                outs.add(OreUiRichTooltip.ItemBadge.of(visuals.primaryOutput(), WorkbenchFormatters.formatResourceFlow(visuals.primaryOutput(), outAmt)));
            }
        }
        if (!ins.isEmpty() || !outs.isEmpty()) {
            builder.itemFlow(Component.translatable("cirrus.ui.workbench.flow.tip_flow"), ins, outs);
        }
        if (!visuals.catalysts().isEmpty()) {
            List<OreUiRichTooltip.ItemEntry> catRows = new ArrayList<>(visuals.catalysts().size());
            for (StackKey cat : visuals.catalysts()) {
                catRows.add(
                    OreUiRichTooltip.ItemEntry.of(
                        StepNodeCardRenderer.contentStackOf(cat, resolver),
                        StepNodeCardRenderer.nameOf(cat, resolver),
                        Component.translatable("cirrus.ui.workbench.flow.sub.role_catalyst"),
                        palette.edgeCatalyst()
                    )
                );
            }
            builder.itemList(Component.translatable("cirrus.ui.workbench.flow.sub.catalysts"), catRows, 4);
        }
        if (visuals.machine() != null && !visuals.machine().isEmpty()) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.machine"),
                StepNodeCardRenderer.machineNameOf(visuals.machine(), resolver),
                OreUiRichTooltip.Tone.primary
            );
        }
        double totalSec = step.stepCost().humanActiveSeconds() + step.stepCost().passiveWaitSeconds();
        if (totalSec > 0.05) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.time_total"),
                Component.literal(WorkbenchFormatters.formatSeconds(totalSec)),
                OreUiRichTooltip.Tone.costP
            );
        }
        builder.keyValue(
            Component.translatable("cirrus.ui.workbench.flow.tip_topology"),
            Component.literal("\u2191 " + upstreamCount + " in \u00b7 \u2193 " + downstreamCount + " out"),
            OreUiRichTooltip.Tone.secondary
        );
        return builder.build();
    }

    /**
     * Granular tooltip for a Layer 2 value/time telemetry pill inside a CraftStep card.
     */
    public static OreUiRichTooltip cardValueTooltip(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        StepNodeCardRenderer.ValueTelemetry telemetry,
        CirrusPalette palette
    ) {
        String typeId = telemetry.typeId().toString();
        if ("calculator_cirrus:time".equals(typeId) || typeId.endsWith(":time")) {
            double active = node.step().stepCost().humanActiveSeconds();
            double wait = node.step().stepCost().passiveWaitSeconds();
            ValueTypeVisual visual = ValueTypeVisualRegistry.resolve(telemetry.typeId());
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.sub.time_title"))
                    .subtitle(typeId)
                    .badge(Component.literal(visual.formatCompact(telemetry.totalAmount())), visual.accentColor(palette));
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.time_total"),
                Component.literal(visual.formatDetailed(telemetry.totalAmount())),
                OreUiRichTooltip.Tone.costP
            );
            long batches = Math.max(1L, visuals.batchCount());
            if (batches > 1L && telemetry.perBatchAmount() > 0L) {
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.per_batch"),
                    Component.literal(visual.formatDetailed(telemetry.perBatchAmount())),
                    OreUiRichTooltip.Tone.secondary
                );
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.batches"),
                    Component.literal("\u00d7" + WorkbenchFormatters.formatAmount(batches)),
                    OreUiRichTooltip.Tone.accent
                );
            }
            if (active > 0.05) {
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.time_active"),
                    Component.literal(WorkbenchFormatters.formatSeconds(active)),
                    OreUiRichTooltip.Tone.costH
                );
            }
            if (wait > 0.05) {
                builder.keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.time_wait"),
                    Component.literal(WorkbenchFormatters.formatSeconds(wait)),
                    OreUiRichTooltip.Tone.costP
                );
            }
            return builder.build();
        }
        ValueTypeVisual visual = ValueTypeVisualRegistry.resolve(telemetry.typeId());
        ValueTypeGaugeRenderer.ValueEntry entry = new ValueTypeGaugeRenderer.ValueEntry(
            typeId,
            telemetry.totalAmount(),
            ValueTypeGaugeRenderer.Direction.neutral,
            1.0f
        );
        OreUiRichTooltip base = ValueTypeGaugeRenderer.richTooltipFor(entry, palette);
        long batches = Math.max(1L, visuals.batchCount());
        if (batches <= 1L || telemetry.perBatchAmount() <= 0L) {
            return base;
        }
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(visual.displayName())
                .subtitle(typeId)
                .badge(Component.literal(visual.unit()), visual.accentColor(palette))
                .keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.amount"),
                    Component.literal(visual.formatDetailed(telemetry.totalAmount())),
                    OreUiRichTooltip.Tone.costH
                )
                .keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.per_batch"),
                    Component.literal(visual.formatDetailed(telemetry.perBatchAmount())),
                    OreUiRichTooltip.Tone.secondary
                )
                .keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.batches"),
                    Component.literal("\u00d7" + WorkbenchFormatters.formatAmount(batches)),
                    OreUiRichTooltip.Tone.accent
                );
        return builder.build();
    }

    public static OreUiRichTooltip cardStepTimeTooltip(
        DagNodeBox node,
        double activeSeconds,
        double waitSeconds,
        CirrusPalette palette
    ) {
        double total = Math.max(0.0, activeSeconds) + Math.max(0.0, waitSeconds);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.sub.time_title"))
                .badge(Component.literal(WorkbenchFormatters.formatSeconds(total)), OreUiRichTooltip.Tone.costP)
                .keyValue(
                    Component.translatable("cirrus.ui.workbench.flow.sub.time_total"),
                    Component.literal(WorkbenchFormatters.formatSeconds(total)),
                    OreUiRichTooltip.Tone.primary
                );
        if (activeSeconds > 0.05) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.time_active"),
                Component.literal(WorkbenchFormatters.formatSeconds(activeSeconds)),
                OreUiRichTooltip.Tone.costH
            );
        }
        if (waitSeconds > 0.05) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.time_wait"),
                Component.literal(WorkbenchFormatters.formatSeconds(waitSeconds)),
                OreUiRichTooltip.Tone.costP
            );
        }
        return builder.build();
    }

    public static OreUiRichTooltip cardAdvisoryTooltip(
        DagNodeBox node,
        RecipeAdvisory advisory,
        CirrusPalette palette
    ) {
        int color = advisory == RecipeAdvisory.lastResort ? palette.advisoryLastResort() : palette.advisoryDiscouraged();
        return OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.sub.advisory_title"))
                .badge(Component.literal(CoPilotPaint.humanizeId(advisory.name())), color)
                .subtitle(node.stepId())
                .build();
    }

    public static OreUiRichTooltip cardContextTooltip(
        DagNodeBox node,
        StepNodeCardRenderer.ProjectionContextEntry entry,
        CirrusPalette palette
    ) {
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(Component.translatable("cirrus.ui.workbench.flow.sub.context_title"))
                .badge(Component.literal(entry.label()), OreUiRichTooltip.Tone.accent);
        if (!entry.value().isEmpty()) {
            builder.keyValue(Component.literal(entry.label()), Component.literal(entry.value()), OreUiRichTooltip.Tone.primary);
        }
        return builder.build();
    }

    public static OreUiRichTooltip cardExtensionTooltip(
        DagNodeBox node,
        CardExtensionTile tile,
        CirrusPalette palette
    ) {
        int accent = tile.accentColor() != 0 ? tile.accentColor() : palette.focusRing();
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(tile.title())
                .subtitle(tile.id().toString())
                .badge(
                    tile.detail().getString().isEmpty() ? tile.title() : tile.detail(),
                    accent
                );
        if (tile instanceof CardExtensionTile.ContentSlotTile slot) {
            builder.icon(slot.resource());
        } else
            if (tile instanceof CardExtensionTile.TierStepperTile stepper
                    && stepper.activeIndex() >= 0
                    && stepper.activeIndex() < stepper.tiers().size()) {
                        builder.keyValue(
                            Component.literal("Tier"),
                            Component.literal(stepper.tiers().get(stepper.activeIndex())),
                            OreUiRichTooltip.Tone.primary
                        );
                    }
        if (tile.onClick() != null) {
            builder.footer(Component.literal("Click to run extension action"));
        }
        return builder.build();
    }

    /**
     * Builds the dedicated JEI-style interactive machine selector tooltip shown when hovering a
     * CraftStep card's center machine display.
     */
    public static OreUiRichTooltip machineSelector(
        DagNodeBox node,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        @Nullable Consumer<MachineEntry> onPickMachine
    ) {
        MachineEntry active = visuals.machine();
        if ((active == null || active.isEmpty()) && !visuals.compatibleMachines().isEmpty()) {
            active = visuals.compatibleMachines().get(0);
        }
        int total = visuals.compatibleMachines().size();
        Component title = active != null && !active.isEmpty()
                ? StepNodeCardRenderer.machineNameOf(active, resolver)
                : Component.translatable("cirrus.ui.workbench.database.machine");
        String badge;
        OreUiRichTooltip.Tone badgeTone;
        if (visuals.machineSpecialized()) {
            badge = "STEP SPECIAL";
            badgeTone = OreUiRichTooltip.Tone.warning;
        } else if (total > 1) {
            badge = "SYSTEM \u00b7 " + total;
            badgeTone = OreUiRichTooltip.Tone.positive;
        } else {
            badge = "MACHINE";
            badgeTone = OreUiRichTooltip.Tone.accent;
        }
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title).badge(badge, badgeTone);
        if (active != null && !active.isEmpty()) {
            StackKey key = active.contentKey().orElse(null);
            if (key != null) {
                ContentStack<?, ?> stack = StepNodeCardRenderer.contentStackOf(key, resolver);
                if (stack != null && !stack.isEmpty()) {
                    builder.icon(stack);
                } else {
                    builder.icon(key);
                }
                builder.subtitle(key.displayId());
            } else {
                builder.subtitle(active.canonicalKey());
            }
        }
        if (visuals.systemId() != null) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.system_label"),
                Component.literal(CoPilotPaint.humanizeId(visuals.systemId().toString())),
                OreUiRichTooltip.Tone.accent
            );
        }
        boolean addedGrid = appendCompatibleMachineGrid(builder, visuals, resolver, 10, 4, onPickMachine);
        builder.footer(
            Component.translatable(
                addedGrid
                        ? "cirrus.ui.workbench.flow.tip_machine_footer"
                        : "cirrus.ui.workbench.flow.tip_step_footer"
            )
        );
        return builder.build();
    }

    private static boolean appendCompatibleMachineGrid(
        OreUiRichTooltip.Builder builder,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable PlanVisualResolver resolver,
        int maxColumns,
        int maxRows,
        @Nullable Consumer<MachineEntry> onPickMachine
    ) {
        List<MachineEntry> compat = visuals.compatibleMachines();
        if (compat.size() <= 1) {
            return false;
        }
        List<MachineEntry> entries = new ArrayList<>(compat.size());
        List<ContentStack<?, ?>> stacks = new ArrayList<>(compat.size());
        int resolvedActiveIdx = 0;
        MachineEntry active = visuals.machine();
        for (MachineEntry entry : compat) {
            StackKey key = entry.contentKey().orElse(null);
            ContentStack<?, ?> stack = key == null ? null : StepNodeCardRenderer.contentStackOf(key, resolver);
            if (stack != null && !stack.isEmpty()) {
                if (entry.equals(active)) {
                    resolvedActiveIdx = entries.size();
                }
                entries.add(entry);
                stacks.add(stack);
            }
        }
        if (stacks.size() <= 1) {
            return false;
        }
        final List<MachineEntry> machineSnapshot = List.copyOf(entries);
        final List<ContentStack<?, ?>> stackSnapshot = List.copyOf(stacks);
        final int activeIdx = resolvedActiveIdx;
        final String sysLabel = visuals.systemId() == null
                ? ""
                : CoPilotPaint.humanizeId(visuals.systemId().toString());
        OreUiRichTooltip.GridInteraction interaction = new OreUiRichTooltip.GridInteraction() {
            @Override
            public @Nullable OreUiRichTooltip tooltipForItem(int index, ContentStack<?, ?> item) {
                if (index < 0 || index >= machineSnapshot.size()) {
                    return null;
                }
                return buildMachineCandidateSubTooltip(
                    machineSnapshot.get(index),
                    stackSnapshot.get(index),
                    resolver,
                    index,
                    machineSnapshot.size(),
                    index == activeIdx,
                    sysLabel
                );
            }

            @Override
            public void onItemClick(int index, ContentStack<?, ?> item) {
                if (onPickMachine != null && index >= 0 && index < machineSnapshot.size()) {
                    onPickMachine.accept(machineSnapshot.get(index));
                }
            }
        };
        builder.itemGrid(
            Component.translatable("cirrus.ui.workbench.database.machines_heading", stackSnapshot.size()),
            stackSnapshot,
            maxColumns,
            maxRows,
            activeIdx,
            interaction
        );
        return true;
    }

    private static OreUiRichTooltip buildMachineCandidateSubTooltip(
        MachineEntry machine,
        ContentStack<?, ?> stack,
        @Nullable PlanVisualResolver resolver,
        int index,
        int totalMachines,
        boolean activeInCard,
        String systemLabel
    ) {
        String badge = activeInCard
                ? "ACTIVE \u00b7 #" + (index + 1) + "/" + Math.max(1, totalMachines)
                : "#" + (index + 1) + "/" + Math.max(1, totalMachines);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(StepNodeCardRenderer.machineNameOf(machine, resolver))
                .icon(stack)
                .badge(badge, activeInCard ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent);
        StackKey key = machine.contentKey().orElse(null);
        if (key != null) {
            builder.subtitle(key.displayId());
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.mod_label"),
                Component.literal(key.namespace()),
                OreUiRichTooltip.Tone.secondary
            );
        }
        if (systemLabel != null && !systemLabel.isBlank()) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.database.system_label"),
                Component.literal(systemLabel),
                OreUiRichTooltip.Tone.accent
            );
        }
        builder.footer(Component.translatable("cirrus.ui.workbench.database.filter_machine_footer"));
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

    public static @Nullable StackKey primaryIconOf(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        if (visuals.displayedPrimaryOutput() != null) {
            return visuals.displayedPrimaryOutput();
        }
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
        Component base;
        if (step instanceof AcquireStep acquire
                && acquire.equivalence().isPresent()
                && acquire.equivalence().get().isGeneralized()) {
            base = StepNodeCardRenderer.formatEquivalenceTitle(acquire.equivalence().get(), resolver);
        } else
            if (step instanceof CraftStep craft
                    && craft.outputEquivalence().isPresent()
                    && craft.outputEquivalence().get().isGeneralized()) {
                        base = StepNodeCardRenderer.formatEquivalenceTitle(craft.outputEquivalence().get(), resolver);
                    } else {
                        base = icon == null
                                ? Component.literal(CoPilotPaint.humanizeId(step.stepId()))
                                : resolver != null ? StepNodeCardRenderer.nameOf(icon, resolver) : CoPilotPaint.resourceName(icon);
                    }
        long amt = visuals.outputAmount() > 0L ? visuals.outputAmount() : visuals.count();
        if (amt > 1L || (amt > 0L && WorkbenchFormatters.isFluid(icon))) {
            return base.copy().append(Component.literal(" " + WorkbenchFormatters.formatResourceFlow(icon, amt)));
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
            String baseSub = stage + " \u00b7 " + CoPilotPaint.humanizeId(acquire.acquisitionKind().name());
            if (acquire.equivalence().isPresent() && acquire.equivalence().get().isGeneralized()) {
                return baseSub + " \u00b7 "
                        + StepNodeCardRenderer.formatEquivalencePill(acquire.equivalence().get()).getString();
            }
            return baseSub;
        }
        if (node.step() instanceof CraftStep craft
                && craft.outputEquivalence().isPresent()
                && craft.outputEquivalence().get().isGeneralized()) {
            return stage + " \u00b7 "
                    + Component.translatable(
                        "cirrus.ui.workbench.flow.node.equiv_pill_family",
                        craft.outputEquivalence().get().acceptedMembers().size()
                    ).getString();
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
