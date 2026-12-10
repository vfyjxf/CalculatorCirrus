package dev.vfyjxf.cirrus.recipe.projection;

import dev.vfyjxf.cirrus.api.recipe.projection.ChanceNormalizationMode;
import dev.vfyjxf.cirrus.api.recipe.projection.PoweredToolMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.context.BooleanProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ChoiceProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.LongProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextChoice;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;

import java.util.List;

/**
 * Built-in {@link ProjectionContextOption} definitions controlling the built-in GAS projection
 * pipeline (powered tools, tool repair, bulk probability normalization, overclocking, parallel
 * batch scaling, unbreaking reduction, and fluid container folding).
 */
public final class BuiltinProjectionOptions {

    public static final ChoiceProjectionContextOption<PoweredToolMode> poweredToolMode = new ChoiceProjectionContextOption<>(
        CirrusNamespaces.ofMod("projection_opt/powered_tool_mode"),
        ProjectionPlugin.builtin,
        ProjectionKeys.poweredToolMode,
        "cirrus.ui.projection.opt.powered_tool_mode",
        "cirrus.ui.projection.opt.powered_tool_mode.desc",
        List.of(
            new ProjectionContextChoice<>(
                PoweredToolMode.toolCharge,
                "cirrus.ui.projection.opt.powered_tool_mode.tool_charge"
            ),
            new ProjectionContextChoice<>(
                PoweredToolMode.unpackToEnergy,
                "cirrus.ui.projection.opt.powered_tool_mode.unpack_to_energy"
            )
        )
    );

    public static final BooleanProjectionContextOption convertPoweredDurabilityTools = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/convert_powered_durability_tools"),
        ProjectionPlugin.builtin,
        ProjectionKeys.convertPoweredDurabilityTools,
        "cirrus.ui.projection.opt.convert_powered_durability",
        "cirrus.ui.projection.opt.convert_powered_durability.desc"
    );

    public static final LongProjectionContextOption fePerDurability = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/fe_per_durability"),
        ProjectionPlugin.builtin,
        ProjectionKeys.fePerDurability,
        "cirrus.ui.projection.opt.fe_per_durability",
        "cirrus.ui.projection.opt.fe_per_durability.desc",
        10L,
        100_000L,
        50L
    );

    public static final BooleanProjectionContextOption autoApplyHighConfidenceHeuristics = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/auto_apply_high_confidence_heuristics"),
        ProjectionPlugin.builtin,
        ProjectionKeys.autoApplyHighConfidenceHeuristics,
        "cirrus.ui.projection.opt.auto_apply_heuristics",
        "cirrus.ui.projection.opt.auto_apply_heuristics.desc"
    );

    public static final BooleanProjectionContextOption repairAutoScaleMaterial = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/repair_auto_scale_material"),
        ProjectionPlugin.builtin,
        ProjectionKeys.repairAutoScaleMaterial,
        "cirrus.ui.projection.opt.repair_auto_scale_material",
        "cirrus.ui.projection.opt.repair_auto_scale_material.desc"
    );

    public static final ChoiceProjectionContextOption<ChanceNormalizationMode> chanceNormalizationMode = new ChoiceProjectionContextOption<>(
        CirrusNamespaces.ofMod("projection_opt/chance_normalization_mode"),
        ProjectionPlugin.builtin,
        ProjectionKeys.chanceNormalizationMode,
        "cirrus.ui.projection.opt.chance_mode",
        "cirrus.ui.projection.opt.chance_mode.desc",
        List.of(
            new ProjectionContextChoice<>(
                ChanceNormalizationMode.off,
                "cirrus.ui.projection.opt.chance_mode.off"
            ),
            new ProjectionContextChoice<>(
                ChanceNormalizationMode.strip,
                "cirrus.ui.projection.opt.chance_mode.strip"
            ),
            new ProjectionContextChoice<>(
                ChanceNormalizationMode.average,
                "cirrus.ui.projection.opt.chance_mode.average"
            )
        )
    );

    public static final LongProjectionContextOption chanceMinBatchSize = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/chance_min_batch_size"),
        ProjectionPlugin.builtin,
        ProjectionKeys.chanceMinBatchSize,
        "cirrus.ui.projection.opt.chance_min_batch",
        "cirrus.ui.projection.opt.chance_min_batch.desc",
        1L,
        4096L,
        16L
    );

    public static final LongProjectionContextOption chanceMinPercent = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/chance_min_percent"),
        ProjectionPlugin.builtin,
        ProjectionKeys.chanceMinPercent,
        "cirrus.ui.projection.opt.chance_min_percent",
        "cirrus.ui.projection.opt.chance_min_percent.desc",
        0L,
        99L,
        5L
    );

    public static final LongProjectionContextOption chanceMaxBatchScale = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/chance_max_batch_scale"),
        ProjectionPlugin.builtin,
        ProjectionKeys.chanceMaxBatchScale,
        "cirrus.ui.projection.opt.chance_max_scale",
        "cirrus.ui.projection.opt.chance_max_scale.desc",
        1L,
        1000L,
        10L
    );

    public static final LongProjectionContextOption speedMultiplierPercent = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/speed_multiplier_percent"),
        ProjectionPlugin.builtin,
        ProjectionKeys.speedMultiplierPercent,
        "cirrus.ui.projection.opt.speed_multiplier",
        "cirrus.ui.projection.opt.speed_multiplier.desc",
        25L,
        1600L,
        25L
    );

    public static final LongProjectionContextOption energyMultiplierPercent = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/energy_multiplier_percent"),
        ProjectionPlugin.builtin,
        ProjectionKeys.energyMultiplierPercent,
        "cirrus.ui.projection.opt.energy_multiplier",
        "cirrus.ui.projection.opt.energy_multiplier.desc",
        25L,
        1600L,
        25L
    );

    public static final LongProjectionContextOption parallelBatchCount = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/parallel_batch_count"),
        ProjectionPlugin.builtin,
        ProjectionKeys.parallelBatchCount,
        "cirrus.ui.projection.opt.parallel_batch",
        "cirrus.ui.projection.opt.parallel_batch.desc",
        1L,
        64L,
        1L
    );

    public static final LongProjectionContextOption toolUnbreakingLevel = new LongProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/tool_unbreaking_level"),
        ProjectionPlugin.builtin,
        ProjectionKeys.toolUnbreakingLevel,
        "cirrus.ui.projection.opt.tool_unbreaking",
        "cirrus.ui.projection.opt.tool_unbreaking.desc",
        0L,
        3L,
        1L
    );

    public static final BooleanProjectionContextOption unbreakableToolAsCatalyst = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/unbreakable_tool_as_catalyst"),
        ProjectionPlugin.builtin,
        ProjectionKeys.unbreakableToolAsCatalyst,
        "cirrus.ui.projection.opt.unbreakable_catalyst",
        "cirrus.ui.projection.opt.unbreakable_catalyst.desc"
    );

    public static final BooleanProjectionContextOption autoFoldFluidContainers = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/auto_fold_fluid_containers"),
        ProjectionPlugin.builtin,
        ProjectionKeys.autoFoldFluidContainers,
        "cirrus.ui.projection.opt.auto_fold_fluid_containers",
        "cirrus.ui.projection.opt.auto_fold_fluid_containers.desc"
    );

    public static final BooleanProjectionContextOption autoFoldConservedSelfLoops = new BooleanProjectionContextOption(
        CirrusNamespaces.ofMod("projection_opt/auto_fold_conserved_self_loops"),
        ProjectionPlugin.builtin,
        ProjectionKeys.autoFoldConservedSelfLoops,
        "cirrus.ui.projection.opt.auto_fold_conserved_self_loops",
        "cirrus.ui.projection.opt.auto_fold_conserved_self_loops.desc"
    );

    public static List<ProjectionContextOption<?>> all() {
        return List.of(
            poweredToolMode,
            convertPoweredDurabilityTools,
            fePerDurability,
            autoApplyHighConfidenceHeuristics,
            repairAutoScaleMaterial,
            chanceNormalizationMode,
            chanceMinBatchSize,
            chanceMinPercent,
            chanceMaxBatchScale,
            speedMultiplierPercent,
            energyMultiplierPercent,
            parallelBatchCount,
            toolUnbreakingLevel,
            unbreakableToolAsCatalyst,
            autoFoldFluidContainers,
            autoFoldConservedSelfLoops
        );
    }

    private BuiltinProjectionOptions() {}
}
