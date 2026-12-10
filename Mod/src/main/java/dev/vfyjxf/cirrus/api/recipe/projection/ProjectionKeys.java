package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cirrus.CirrusConstants;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionEffect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Standard built-in {@link ProjectionAttributeKey}s and GAS-style {@link ProjectionTags} constants.
 */
public final class ProjectionKeys {

    /** 2D layout dimensions for input grid slots (e.g., 3x3 crafting table, 3x1 smithing table). */
    public static final ProjectionAttributeKey<GridSpec> inputGrid = attr("input_grid", GridSpec.class);

    /** 2D layout dimensions for output grid slots, when applicable. */
    public static final ProjectionAttributeKey<GridSpec> outputGrid = attr("output_grid", GridSpec.class);

    /** Positive durability cost consumed per craft on a tool/equipment input slot. */
    public static final ProjectionAttributeKey<Integer> durabilityCost = attr("durability_cost", Integer.class);

    /** Positive Forge Energy (FE) cost consumed per craft on an electric/powered tool input slot. */
    public static final ProjectionAttributeKey<Long> toolEnergyCost = attr("tool_energy_cost", Long.class);

    /** Optional explicit FE capacity override for powered tools lacking a runtime energy capability. */
    public static final ProjectionAttributeKey<Long> toolEnergyCapacity = attr("tool_energy_capacity", Long.class);

    /** Optional per-slot FE-per-durability conversion rate when an electric tool replaces a durability tool. */
    public static final ProjectionAttributeKey<Long> slotFePerDurability = attr("slot_fe_per_durability", Long.class);

    /** Declares how a recipe repairs a damaged tool/equipment slot. */
    public static final ProjectionAttributeKey<ToolRepairSpec> toolRepair = attr("tool_repair", ToolRepairSpec.class);

    /** Declares how an output slot inherits {@code DataComponentPatch} data from an input slot. */
    public static final ProjectionAttributeKey<ComponentInheritanceSpec> componentInheritance = attr(
        "component_inheritance",
        ComponentInheritanceSpec.class
    );

    /** Points an upgrade output slot to the input {@link SlotAddress} providing inherited item data. */
    public static final ProjectionAttributeKey<SlotAddress> upgradeSourceSlot = attr(
        "upgrade_source_slot",
        SlotAddress.class
    );

    /**
     * Optional dynamic override stack supplied in {@link ExecutionContext} to preview or compute
     * concrete inherited components on upgrade outputs (e.g., an enchanted diamond pickaxe).
     */
    public static final ExecutionContextKey<ItemStack> upgradeSourceStack = ExecutionContextKey.create(
        ResourceLocation.fromNamespaceAndPath(
            CirrusConstants.modId,
            "projection/ctx/upgrade_source_stack"
        ),
        ItemStack.class,
        ItemStack.EMPTY
    );

    /** Optional incoming damage value used by {@code toolRepair} when no worn stack is supplied. */
    public static final ExecutionContextKey<Long> repairInputDamage = ctxKey("repair_input_damage", Long.class, 0L);

    /** When {@code true}, {@code toolRepair} auto-scales repair material count to fully repair target damage. */
    public static final ExecutionContextKey<Boolean> repairAutoScaleMaterial = ctxKey(
        "repair_auto_scale_material",
        Boolean.class,
        true
    );

    /** Controls whether electric tools remain {@code EnergyToolContent} or unpack to catalyst + FE. */
    public static final ExecutionContextKey<PoweredToolMode> poweredToolMode = ctxKey(
        "powered_tool_mode",
        PoweredToolMode.class,
        PoweredToolMode.toolCharge
    );

    /**
     * When {@code true}, durability tool slots whose candidate tool exposes {@code IEnergyStorage}
     * (or carries powered-variant metadata) are automatically converted from durability cost into
     * equivalent Forge Energy cost ({@link #fePerDurability}).
     */
    public static final ExecutionContextKey<Boolean> convertPoweredDurabilityTools = ctxKey(
        "convert_powered_durability_tools",
        Boolean.class,
        true
    );

    /** Default FE consumed per 1 point of durability when converting a powered durability tool variant. */
    public static final ExecutionContextKey<Long> fePerDurability = ctxKey("fe_per_durability", Long.class, 200L);

    /** When {@code true}, high-confidence heuristic candidates are automatically applied in {@code prepare}. */
    public static final ExecutionContextKey<Boolean> autoApplyHighConfidenceHeuristics = ctxKey(
        "auto_apply_high_confidence_heuristics",
        Boolean.class,
        false
    );

    /** User-configured content (item/tag) and recipe/slot override rules injected by {@code ProjectionProfileStore}. */
    public static final ExecutionContextKey<ProjectionOverrideSnapshot> ruleOverrides = ctxKey(
        "rule_overrides",
        ProjectionOverrideSnapshot.class,
        ProjectionOverrideSnapshot.empty()
    );

    /** Controls bulk probability handling ({@link ChanceNormalizationMode#off}, {@code strip}, {@code average}). */
    public static final ExecutionContextKey<ChanceNormalizationMode> chanceNormalizationMode = ctxKey(
        "chance_normalization_mode",
        ChanceNormalizationMode.class,
        ChanceNormalizationMode.off
    );

    /** Minimum effective batch count required before {@code chanceNormalization} activates. */
    public static final ExecutionContextKey<Long> chanceMinBatchSize = ctxKey("chance_min_batch_size", Long.class, 16L);

    /** Optional explicit bulk batch size override (0 = defer to {@code CalculatorProjectionContext.times()}). */
    public static final ExecutionContextKey<Long> chanceBatchSize = ctxKey("chance_batch_size", Long.class, 0L);

    /** Minimum chance percentage ({@code 0..99}) kept in {@code average} mode; rarer drops are stripped. */
    public static final ExecutionContextKey<Long> chanceMinPercent = ctxKey("chance_min_percent", Long.class, 5L);

    /** Maximum integer recipe scaling multiplier allowed by {@code chanceNormalization} average mode. */
    public static final ExecutionContextKey<Long> chanceMaxBatchScale = ctxKey("chance_max_batch_scale", Long.class, 100L);

    /** When {@code true}, probabilistic consumed inputs are also normalized (conservatively promoted/averaged). */
    public static final ExecutionContextKey<Boolean> chanceApplyToInputs = ctxKey(
        "chance_apply_to_inputs",
        Boolean.class,
        true
    );

    /** Machine processing speed multiplier in percent ({@code 100} = 1.0x, {@code 200} = 2.0x faster). */
    public static final ExecutionContextKey<Long> speedMultiplierPercent = ctxKey(
        "speed_multiplier_percent",
        Long.class,
        100L
    );

    /** Machine energy consumption multiplier in percent ({@code 100} = 1.0x, {@code 200} = 2.0x FE). */
    public static final ExecutionContextKey<Long> energyMultiplierPercent = ctxKey(
        "energy_multiplier_percent",
        Long.class,
        100L
    );

    /** Parallel batch processing factor ({@code 1} = disabled; scales inputs/outputs/energy, keeps time fixed). */
    public static final ExecutionContextKey<Long> parallelBatchCount = ctxKey("parallel_batch_count", Long.class, 1L);

    /** Assumed Unbreaking enchantment level ({@code 0..3}) applied to {@code DurabilityContent} tool slots. */
    public static final ExecutionContextKey<Long> toolUnbreakingLevel = ctxKey("tool_unbreaking_level", Long.class, 0L);

    /** When {@code true}, {@code Unbreakable} durability tools automatically convert into non-consumed catalysts. */
    public static final ExecutionContextKey<Boolean> unbreakableToolAsCatalyst = ctxKey(
        "unbreakable_tool_as_catalyst",
        Boolean.class,
        true
    );

    /** When {@code true}, automatically unfolds matching (filled fluid container input + empty container output) pairs. */
    public static final ExecutionContextKey<Boolean> autoFoldFluidContainers = ctxKey(
        "auto_fold_fluid_containers",
        Boolean.class,
        false
    );

    /**
     * When {@code true}, automatically folds conserved input/output self-loops
     * ({@code in_amt == out_amt}, deterministic output, non-fluid-container, not repair/upgrade)
     * into a non-consumed catalyst slot so UI preview, {@code ProjectionDiff}, user overrides,
     * and the planning graph stay consistent.
     */
    public static final ExecutionContextKey<Boolean> autoFoldConservedSelfLoops = ctxKey(
        "auto_fold_conserved_self_loops",
        Boolean.class,
        true
    );

    /** Recipe-level inline {@link ProjectionEffect}s executed alongside pipeline-registered effects. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final ProjectionAttributeKey<List<ProjectionEffect>> localEffects = attr(
        "local_effects",
        (Class) List.class
    );

    /** Structured descriptions of extra constraints imposed on a recipe by extensions. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final ProjectionAttributeKey<List<RecipeConstraintDescriptor>> constraintDescriptors = attr(
        "constraint_descriptors",
        (Class) List.class
    );

    /** Non-intrusive heuristic discovery candidates emitted during {@code prepare} for UI & auto-apply. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final ProjectionAttributeKey<List<HeuristicCandidate>> heuristicCandidates = attr(
        "heuristic_candidates",
        (Class) List.class
    );

    public static final class Tags {
        /** Marks an input slot whose item stack is a fluid container eligible for unpacking. */
        public static final Namespace fluidContainer = tag("fluid_container");

        /** Marks an input slot representing a damageable tool whose craft consumes durability. */
        public static final Namespace durabilityTool = tag("durability_tool");

        /** Marks an input slot representing a powered/electric tool whose craft consumes FE. */
        public static final Namespace poweredTool = tag("powered_tool");

        /** Marks a recipe that repairs a damaged tool/equipment item. */
        public static final Namespace toolRepair = tag("tool_repair");

        /** Marks the damaged input slot being repaired by a {@link #toolRepair} recipe. */
        public static final Namespace repairTarget = tag("repair_target");

        /** Marks the repaired output slot produced by a {@link #toolRepair} recipe. */
        public static final Namespace repairResult = tag("repair_result");

        /** Marks a recipe whose non-guaranteed (chance < 1) outputs should be stripped. */
        public static final Namespace guaranteedOutput = tag("guaranteed_output");

        /** Marks a non-consumed catalyst slot. */
        public static final Namespace catalyst = tag("catalyst");

        /** Marks a catalyst slot folded from a conserved ({@code in_amt == out_amt}) self-loop. */
        public static final Namespace conservedSelfLoop = tag("conserved_self_loop");

        /** Marks a recipe whose inputs occupy a 2D shaped grid. */
        public static final Namespace gridShaped = tag("grid_shaped");

        /** Marks a recipe whose output upgrades an input item while inheriting its data components. */
        public static final Namespace componentUpgrade = tag("component_upgrade");

        /** Marks the base input slot whose item data components are inherited by the upgrade output. */
        public static final Namespace upgradeBase = tag("upgrade_base");

        /** Marks an output slot that inherits data components from an {@link #upgradeBase} input slot. */
        public static final Namespace upgradeResult = tag("upgrade_result");

        private Tags() {}
    }

    private ProjectionKeys() {}

    private static <T> ProjectionAttributeKey<T> attr(String path, Class<T> valueType) {
        return ProjectionAttributeKey.create(CirrusNamespaces.ofMod("projection/attr/" + path), valueType);
    }

    private static Namespace tag(String path) {
        return CirrusNamespaces.ofMod("projection/tag/" + path);
    }

    private static <T> ExecutionContextKey<T> ctxKey(String path, Class<T> valueType, T defaultValue) {
        return ExecutionContextKey.create(
            ResourceLocation.fromNamespaceAndPath(CirrusConstants.modId, "projection/ctx/" + path),
            valueType,
            defaultValue
        );
    }
}
