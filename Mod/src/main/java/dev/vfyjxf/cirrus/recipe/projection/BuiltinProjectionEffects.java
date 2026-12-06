package dev.vfyjxf.cirrus.recipe.projection;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ChanceNormalizationMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.HeuristicCandidate;
import dev.vfyjxf.cirrus.api.recipe.projection.PoweredToolMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionOverrideSnapshot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionRuleOverride;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotChannel;
import dev.vfyjxf.cirrus.api.recipe.projection.TagQuery;
import dev.vfyjxf.cirrus.api.recipe.projection.ToolRepairSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ChangeReason;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionEffect;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionGuard;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionStage;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionTransaction;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionView;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.MutableLists;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.capabilities.Capabilities.FluidHandler;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in GAS {@link ProjectionEffect} implementations composing the Cirrus projection pipeline.
 */
public final class BuiltinProjectionEffects {

    public static final Namespace userRuleOverridesId = CirrusNamespaces.ofMod("recipe/user_rule_overrides");
    public static final Namespace heuristicDiscoveryId = CirrusNamespaces.ofMod("recipe/heuristic_discovery");
    public static final Namespace fluidContainerUnpackId = CirrusNamespaces.ofMod("input/fluid_container_unpack");
    public static final Namespace fluidContainerReturnFoldId = CirrusNamespaces.ofMod("input/fluid_container_return_fold");
    public static final Namespace conservedSelfLoopToCatalystId = CirrusNamespaces.ofMod("input/conserved_self_loop_to_catalyst");
    public static final Namespace nonConsumedCatalystId = CirrusNamespaces.ofMod("input/non_consumed_catalyst");
    public static final Namespace durabilityCostId = CirrusNamespaces.ofMod("input/durability_cost");
    public static final Namespace poweredToolCostId = CirrusNamespaces.ofMod("input/powered_tool_cost");
    public static final Namespace durabilityToEnergyId = CirrusNamespaces.ofMod("input/durability_to_energy");
    public static final Namespace toolRepairId = CirrusNamespaces.ofMod("recipe/tool_repair");
    public static final Namespace poweredToolToEnergyId = CirrusNamespaces.ofMod("input/powered_tool_to_energy");
    public static final Namespace unbreakableToolReductionId = CirrusNamespaces.ofMod("input/unbreakable_tool_reduction");
    public static final Namespace componentInheritanceId = CirrusNamespaces.ofMod("output/component_inheritance");
    public static final Namespace machineOverclockId = CirrusNamespaces.ofMod("recipe/machine_overclock");
    public static final Namespace parallelBatchScalingId = CirrusNamespaces.ofMod("recipe/parallel_batch_scaling");
    public static final Namespace chanceNormalizationId = CirrusNamespaces.ofMod("recipe/chance_normalization");
    public static final Namespace guaranteedOutputId = CirrusNamespaces.ofMod("output/guaranteed");

    private static final Namespace chanceBulkGuardId = CirrusNamespaces.ofMod("guard/chance_min_batch");
    private static final Namespace chanceNonEmptyOutputGuardId = CirrusNamespaces.ofMod("guard/chance_non_empty_output");

    //region prepare stage

    /**
     * Applies user-configured content-level (item / tag) and recipe/slot-level
     * {@link ProjectionRuleOverride} rules from {@link ProjectionKeys#ruleOverrides} at the very
     * beginning of {@code prepare} so manual overrides flow through the exact same pipeline as
     * native mod integrations.
     */
    public static final ProjectionEffect userRuleOverrides = ProjectionEffect.builder(userRuleOverridesId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(-20)
            .watches(ProjectionKeys.ruleOverrides)
            .when((ctx, view) -> !ctx.get(ProjectionKeys.ruleOverrides).isEmpty())
            .apply(tx -> {
                ProjectionOverrideSnapshot overrides = tx.context().get(ProjectionKeys.ruleOverrides);
                Namespace systemId = tx.recipe().systemId();
                ResourceLocation recipeId = tx.recipe().id();

                ProjectionRuleOverride recipeWide = overrides.findRecipeWide(systemId, recipeId);
                if (recipeWide != null && recipeWide.action() == ProjectionRuleOverride.Action.guaranteedOutput) {
                    tx.addTag(ProjectionKeys.Tags.guaranteedOutput);
                }

                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    ProjectionRuleOverride rule = resolveSlotOverride(overrides, systemId, recipeId, slot);
                    if (rule == null || rule.action() == ProjectionRuleOverride.Action.dismiss) {
                        continue;
                    }
                    applyRuleOverrideToSlot(tx, slot, rule);
                }
            })
            .build();

    /**
     * Non-intrusive heuristic scanner that inspects unannotated slots/recipes and attaches
     * {@link HeuristicCandidate} hints under {@link ProjectionKeys#heuristicCandidates} so users
     * can discover candidate tools, electric variants, fluid containers, repairs, upgrades, and
     * bulk chance recipes and configure exact values manually.
     *
     * <p>When {@link ProjectionKeys#autoApplyHighConfidenceHeuristics} is enabled, high-confidence
     * candidates are also promoted automatically into standard tags/attributes.
     */
    public static final ProjectionEffect heuristicDiscovery = ProjectionEffect.builder(heuristicDiscoveryId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(-10)
            .watches(
                ProjectionKeys.autoApplyHighConfidenceHeuristics,
                ProjectionKeys.ruleOverrides
            )
            .when((ctx, view) -> !view.inputSlots().isEmpty() || !view.outputSlots().isEmpty())
            .apply(tx -> {
                ProjectionOverrideSnapshot overrides = tx.context().get(ProjectionKeys.ruleOverrides);
                Namespace systemId = tx.recipe().systemId();
                ResourceLocation recipeId = tx.recipe().id();
                boolean autoApply = tx.context().get(ProjectionKeys.autoApplyHighConfidenceHeuristics);
                boolean autoFoldFluid = tx.context().get(ProjectionKeys.autoFoldFluidContainers);

                List<HeuristicCandidate> candidates = new ArrayList<>();
                List<ProjectionSlot<InputContent>> inputs = tx.inputSlots();
                List<ProjectionSlot<OutputContent>> outputs = tx.outputSlots();

                boolean hasRepairTag = tx.view().hasTag(ProjectionKeys.Tags.toolRepair)
                        || tx.view().attributes().has(ProjectionKeys.toolRepair)
                        || inputs.stream().anyMatch(in -> in.tags().has(ProjectionKeys.Tags.toolRepair));
                boolean hasUpgradeTag = tx.view().hasTag(ProjectionKeys.Tags.componentUpgrade)
                        || outputs.stream().anyMatch(
                            out -> out.tags().has(ProjectionKeys.Tags.upgradeResult)
                                    || out.attributes().has(ProjectionKeys.componentInheritance)
                        )
                        || inputs.stream().anyMatch(in -> in.tags().has(ProjectionKeys.Tags.upgradeBase));

                for (ProjectionSlot<InputContent> input : inputs) {
                    ProjectionRuleOverride explicitRule = resolveSlotOverride(overrides, systemId, recipeId, input);
                    if (explicitRule != null) {
                        continue;
                    }
                    if (!(input.content() instanceof StackContent<?, ?> inStack) || !inStack.isItem()) {
                        continue;
                    }
                    ItemStack stack = inStack.<Item, ItemStack>cast().content().value();
                    if (stack.isEmpty()) {
                        continue;
                    }
                    Item item = stack.getItem();
                    ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(item);

                    // 1. Fluid container candidate
                    if (!input.tags().has(ProjectionKeys.Tags.fluidContainer)) {
                        FluidUnpackResult unpacked = unpackFluidContainerStack(stack);
                        if (unpacked != null) {
                            boolean pairedReturn = findMatchingContainerOutput(outputs, unpacked.emptyContainer()) != null;
                            if (pairedReturn && autoFoldFluid) {
                                continue;
                            }
                            HeuristicCandidate.Confidence conf = pairedReturn
                                    ? HeuristicCandidate.Confidence.high
                                    : HeuristicCandidate.Confidence.medium;
                            candidates.add(
                                new HeuristicCandidate(
                                    HeuristicCandidate.Kind.fluidContainer,
                                    conf,
                                    HeuristicCandidate.Scope.content,
                                    input.address(),
                                    itemId,
                                    0L,
                                    0L,
                                    pairedReturn
                                            ? "cirrus.ui.projection.heuristic.reason.fluid_pair"
                                            : "cirrus.ui.projection.heuristic.reason.fluid_container"
                                )
                            );
                            if (autoApply && conf == HeuristicCandidate.Confidence.high) {
                                tx.addSlotTag(input.address(), ProjectionKeys.Tags.fluidContainer);
                            }
                            continue;
                        }
                    }

                    if (input.amount() != 1L || input.content().notConsumed()) {
                        continue;
                    }

                    boolean alreadyTool = input.tags().has(ProjectionKeys.Tags.durabilityTool)
                            || input.attributes().has(ProjectionKeys.durabilityCost)
                            || input.tags().has(ProjectionKeys.Tags.poweredTool)
                            || input.attributes().has(ProjectionKeys.toolEnergyCost)
                            || input.tags().has(ProjectionKeys.Tags.catalyst);

                    int maxDamage = stack.getMaxDamage();
                    long maxEnergy = EnergyToolContent.resolveMaxEnergy(inStack.content());
                    boolean sameItemInOutputs = hasSameItemOutput(outputs, item);
                    boolean otherDamageableOutput = hasDifferentDamageableOutput(outputs, item);

                    // 2. Repair / Upgrade candidates
                    if (maxDamage > 0 && sameItemInOutputs && inputs.size() >= 2 && !hasRepairTag) {
                        candidates.add(
                            new HeuristicCandidate(
                                HeuristicCandidate.Kind.toolRepair,
                                HeuristicCandidate.Confidence.medium,
                                HeuristicCandidate.Scope.recipe,
                                input.address(),
                                itemId,
                                25L,
                                0L,
                                "cirrus.ui.projection.heuristic.reason.tool_repair"
                            )
                        );
                        continue;
                    }
                    if (maxDamage > 0 && otherDamageableOutput && !hasUpgradeTag) {
                        candidates.add(
                            new HeuristicCandidate(
                                HeuristicCandidate.Kind.componentInheritance,
                                HeuristicCandidate.Confidence.medium,
                                HeuristicCandidate.Scope.recipe,
                                input.address(),
                                itemId,
                                0L,
                                0L,
                                "cirrus.ui.projection.heuristic.reason.component_upgrade"
                            )
                        );
                        continue;
                    }

                    if (alreadyTool) {
                        continue;
                    }

                    // 3. Durability tool & electric tool variant candidates
                    ItemStack remainder = stack.copy().getCraftingRemainingItem();
                    boolean selfRemainder = !remainder.isEmpty() && ItemStack.isSameItem(remainder, stack);

                    if (maxDamage > 0 && !sameItemInOutputs && !otherDamageableOutput) {
                        if (selfRemainder) {
                            candidates.add(
                                new HeuristicCandidate(
                                    HeuristicCandidate.Kind.durabilityTool,
                                    HeuristicCandidate.Confidence.high,
                                    HeuristicCandidate.Scope.content,
                                    input.address(),
                                    itemId,
                                    1L,
                                    0L,
                                    "cirrus.ui.projection.heuristic.reason.self_remainder_tool"
                                )
                            );
                            if (autoApply) {
                                tx.addSlotTag(input.address(), ProjectionKeys.Tags.durabilityTool);
                                tx.putSlotAttribute(input.address(), ProjectionKeys.durabilityCost, 1);
                            }
                        } else if (item instanceof TieredItem || item instanceof ShearsItem) {
                            candidates.add(
                                new HeuristicCandidate(
                                    HeuristicCandidate.Kind.durabilityTool,
                                    HeuristicCandidate.Confidence.medium,
                                    HeuristicCandidate.Scope.content,
                                    input.address(),
                                    itemId,
                                    1L,
                                    0L,
                                    "cirrus.ui.projection.heuristic.reason.damageable_tool"
                                )
                            );
                        }
                    }

                    if (maxEnergy > 0L && !sameItemInOutputs) {
                        HeuristicCandidate.Confidence conf = selfRemainder
                                ? HeuristicCandidate.Confidence.high
                                : HeuristicCandidate.Confidence.medium;
                        long defaultFe = Math.max(1L, tx.context().get(ProjectionKeys.fePerDurability));
                        candidates.add(
                            new HeuristicCandidate(
                                HeuristicCandidate.Kind.poweredTool,
                                conf,
                                HeuristicCandidate.Scope.content,
                                input.address(),
                                itemId,
                                defaultFe,
                                maxEnergy,
                                maxDamage > 0
                                        ? "cirrus.ui.projection.heuristic.reason.powered_variant_tool"
                                        : "cirrus.ui.projection.heuristic.reason.powered_tool"
                            )
                        );
                        if (autoApply && conf == HeuristicCandidate.Confidence.high) {
                            tx.addSlotTag(input.address(), ProjectionKeys.Tags.poweredTool);
                            tx.putSlotAttribute(input.address(), ProjectionKeys.toolEnergyCost, defaultFe);
                        }
                    }
                }

                // 4. Recipe-level bulk chance normalization candidate
                ProjectionRuleOverride recipeWide = overrides.findRecipeWide(systemId, recipeId);
                boolean recipeDismissed = recipeWide != null
                        && recipeWide.action() == ProjectionRuleOverride.Action.dismiss;
                if (!recipeDismissed
                        && tx.context().get(ProjectionKeys.chanceNormalizationMode) == ChanceNormalizationMode.off
                        && hasProbabilisticSlot(tx.view(), true)) {
                    candidates.add(
                        new HeuristicCandidate(
                            HeuristicCandidate.Kind.chanceNormalization,
                            HeuristicCandidate.Confidence.medium,
                            HeuristicCandidate.Scope.recipe,
                            null,
                            null,
                            tx.context().get(ProjectionKeys.chanceMinBatchSize),
                            tx.context().get(ProjectionKeys.chanceMinPercent),
                            "cirrus.ui.projection.heuristic.reason.probabilistic_slots"
                        )
                    );
                }

                if (!candidates.isEmpty()) {
                    tx.putAttribute(ProjectionKeys.heuristicCandidates, List.copyOf(candidates));
                }
            })
            .build();

    /**
     * Unpacks tagged fluid-container input slots in place (preserving grid cell address) into
     * fluid content plus a named non-consumed {@link FluidContainerContent} requirement.
     */
    public static final ProjectionEffect fluidContainerUnpack = ProjectionEffect.builder(fluidContainerUnpackId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(0)
            .forEachSlot(
                SlotChannel.input,
                TagQuery.requireAll(ProjectionKeys.Tags.fluidContainer),
                (tx, slot) -> {
                    if (!(slot.content() instanceof StackContent<?, ?> stack) || !stack.isItem()) {
                        return;
                    }
                    ItemStack containerStack = stack.<Item, ItemStack>cast().content().value();
                    FluidUnpackResult unpacked = unpackFluidContainerStack(containerStack);
                    if (unpacked == null) {
                        return;
                    }
                    tx.setSlot(slot.address(), unpacked.fluidInput(), ChangeReason.transformed);
                    tx.addNamedInput(
                        "fluid_container/" + slot.address().shortLabel(),
                        FluidContainerContent.from(unpacked.emptyContainer(), unpacked.fluids(), 1, RecipeContent.MIN_CHANCE)
                    );
                }
            )
            .build();

    /**
     * Automatically detects paired {@code (filled FluidContainer input + matching empty container
     * output)} slots when {@link ProjectionKeys#autoFoldFluidContainers} is enabled, folding them
     * into a fluid input plus a non-consumed {@link FluidContainerContent} catalyst and removing
     * the redundant empty-container return output.
     */
    public static final ProjectionEffect fluidContainerReturnFold = ProjectionEffect.builder(fluidContainerReturnFoldId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(2)
            .watches(ProjectionKeys.autoFoldFluidContainers)
            .when(
                (ctx, view) -> ctx.get(ProjectionKeys.autoFoldFluidContainers)
                        && !view.inputSlots().isEmpty()
                        && !view.outputSlots().isEmpty()
            )
            .apply(tx -> {
                for (ProjectionSlot<InputContent> input : tx.inputSlots()) {
                    if (!(input.content() instanceof StackContent<?, ?> inStack) || !inStack.isItem()) {
                        continue;
                    }
                    ItemStack filled = inStack.<Item, ItemStack>cast().content().value();
                    FluidUnpackResult unpacked = unpackFluidContainerStack(filled);
                    if (unpacked == null || unpacked.emptyContainer().isEmpty()) {
                        continue;
                    }
                    ProjectionSlot<OutputContent> matchingOutput = findMatchingContainerOutput(
                        tx.outputSlots(),
                        unpacked.emptyContainer()
                    );
                    if (matchingOutput == null) {
                        continue;
                    }
                    long count = Math.max(1L, input.amount());
                    InputContent scaledFluid = unpacked.fluidInput()
                            .copyWithAmountAndChance(safeMultiply(unpacked.fluidInput().amount(), count), input.chance());
                    tx.setSlot(input.address(), scaledFluid, ChangeReason.transformed);
                    tx.addNamedInput(
                        "fluid_container/" + input.address().shortLabel(),
                        FluidContainerContent.from(unpacked.emptyContainer(), unpacked.fluids(), 1, RecipeContent.MIN_CHANCE)
                    );
                    long remainingOut = matchingOutput.amount() - count;
                    if (remainingOut <= 0L) {
                        tx.removeSlot(matchingOutput.address());
                    } else {
                        tx.setSlotAmount(matchingOutput.address(), remainingOut);
                    }
                }
            })
            .build();

    /**
     * Automatically folds conserved input/output self-loops ({@code in_amt == out_amt}, deterministic
     * output, matching identity &amp; data components, excluding fluid containers and repair/upgrade
     * recipes) into non-consumed catalyst slots so UI preview, {@code ProjectionDiff}, user overrides,
     * and the planning graph share one consistent representation.
     */
    public static final ProjectionEffect conservedSelfLoopToCatalyst = ProjectionEffect
            .builder(conservedSelfLoopToCatalystId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(4)
            .watches(ProjectionKeys.autoFoldConservedSelfLoops, ProjectionKeys.ruleOverrides)
            .when(
                (ctx, view) -> ctx.get(ProjectionKeys.autoFoldConservedSelfLoops)
                        && !view.inputSlots().isEmpty()
                        && !view.outputSlots().isEmpty()
            )
            .apply(BuiltinProjectionEffects::applyConservedSelfLoopFold)
            .build();

    /**
     * Normalizes input slots tagged {@link ProjectionKeys.Tags#catalyst} so their consumption chance
     * is explicitly {@link RecipeContent#MIN_CHANCE} (non-consumed catalyst).
     */
    public static final ProjectionEffect nonConsumedCatalyst = ProjectionEffect.builder(nonConsumedCatalystId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.prepare)
            .priority(5)
            .forEachSlot(
                SlotChannel.input,
                TagQuery.requireAll(ProjectionKeys.Tags.catalyst),
                (tx, slot) -> {
                    if (slot.content() instanceof InputContent input && input.consumed()) {
                        tx.setSlotChance(slot.address(), RecipeContent.MIN_CHANCE);
                    }
                }
            )
            .build();

    //endregion

    //region transform stage

    /**
     * Transforms damageable tool input slots carrying {@link ProjectionKeys#durabilityCost}
     * or tagged {@link ProjectionKeys.Tags#durabilityTool} (defaulting omitted cost to {@code 1})
     * into a dedicated {@link DurabilityContent} requirement ({@code tool with -N durability cost}).
     */
    public static final ProjectionEffect durabilityCost = ProjectionEffect.builder(durabilityCostId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(0)
            .when(
                (ctx, view) -> view.inputSlots().stream().anyMatch(
                    slot -> slot.attributes().has(ProjectionKeys.durabilityCost)
                            || slot.tags().has(ProjectionKeys.Tags.durabilityTool)
                )
            )
            .apply(tx -> {
                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    Integer rawCost = slot.attribute(ProjectionKeys.durabilityCost);
                    boolean taggedTool = slot.tags().has(ProjectionKeys.Tags.durabilityTool);
                    if (rawCost == null && !taggedTool) {
                        continue;
                    }
                    int cost = rawCost == null ? 1 : rawCost;
                    if (cost <= 0) {
                        continue;
                    }
                    InputContent current = slot.content();
                    if (!DurabilityContent.supportsDurability(current)) {
                        continue;
                    }
                    if (rawCost == null) {
                        tx.putSlotAttribute(slot.address(), ProjectionKeys.durabilityCost, cost);
                    }
                    if (!taggedTool) {
                        tx.addSlotTag(slot.address(), ProjectionKeys.Tags.durabilityTool);
                    }
                    if (current instanceof DurabilityContent existing) {
                        if (existing.durabilityCost() == cost
                                && Float.compare(existing.chance(), RecipeContent.MAX_CHANCE) == 0) {
                            continue;
                        }
                        InputContent updated = DurabilityContent.from(
                            existing.ingredient(),
                            cost,
                            existing.amount(),
                            RecipeContent.MAX_CHANCE
                        );
                        if (updated.notEmpty()) {
                            tx.setSlot(slot.address(), updated, ChangeReason.adjusted);
                        }
                        continue;
                    }
                    InputContent requirement = DurabilityContent.from(
                        current,
                        cost,
                        current.amount(),
                        RecipeContent.MAX_CHANCE
                    );
                    if (requirement.notEmpty()) {
                        tx.setSlot(slot.address(), requirement, ChangeReason.transformed);
                    }
                }
            })
            .build();

    /**
     * Transforms purely electric/powered tool input slots carrying {@link ProjectionKeys#toolEnergyCost}
     * or tagged {@link ProjectionKeys.Tags#poweredTool} (that were not already converted as durability
     * tools) into a dedicated {@link EnergyToolContent} requirement.
     */
    public static final ProjectionEffect poweredToolCost = ProjectionEffect.builder(poweredToolCostId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(2)
            .when(
                (ctx, view) -> view.inputSlots().stream().anyMatch(
                    slot -> !(slot.content() instanceof DurabilityContent)
                            && (slot.attributes().has(ProjectionKeys.toolEnergyCost)
                                    || slot.tags().has(ProjectionKeys.Tags.poweredTool))
                )
            )
            .apply(tx -> {
                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    InputContent current = slot.content();
                    if (current instanceof DurabilityContent) {
                        continue;
                    }
                    Long rawCost = slot.attribute(ProjectionKeys.toolEnergyCost);
                    boolean taggedPowered = slot.tags().has(ProjectionKeys.Tags.poweredTool);
                    if (rawCost == null && !taggedPowered) {
                        continue;
                    }
                    long cost = rawCost == null ? Math.max(1L, tx.context().get(ProjectionKeys.fePerDurability)) : rawCost;
                    if (cost <= 0L) {
                        continue;
                    }
                    Long explicitCapObj = slot.attribute(ProjectionKeys.toolEnergyCapacity);
                    long explicitCap = explicitCapObj == null ? 0L : Math.max(0L, explicitCapObj);
                    if (explicitCap <= 0L && !EnergyToolContent.supportsEnergy(current)) {
                        continue;
                    }
                    if (rawCost == null) {
                        tx.putSlotAttribute(slot.address(), ProjectionKeys.toolEnergyCost, cost);
                    }
                    if (!taggedPowered) {
                        tx.addSlotTag(slot.address(), ProjectionKeys.Tags.poweredTool);
                    }
                    if (current instanceof EnergyToolContent existing) {
                        long effectiveCap = explicitCap > 0L ? explicitCap : existing.explicitCapacity();
                        if (existing.energyCost() == cost
                                && existing.explicitCapacity() == effectiveCap
                                && Float.compare(existing.chance(), RecipeContent.MAX_CHANCE) == 0) {
                            continue;
                        }
                        InputContent updated = EnergyToolContent.from(
                            existing.ingredient(),
                            cost,
                            effectiveCap,
                            existing.amount(),
                            RecipeContent.MAX_CHANCE
                        );
                        if (updated.notEmpty()) {
                            tx.setSlot(slot.address(), updated, ChangeReason.adjusted);
                        }
                        continue;
                    }
                    InputContent requirement = EnergyToolContent.from(
                        current,
                        cost,
                        explicitCap,
                        current.amount(),
                        RecipeContent.MAX_CHANCE
                    );
                    if (requirement.notEmpty()) {
                        tx.setSlot(slot.address(), requirement, ChangeReason.transformed);
                    }
                }
            })
            .build();

    /**
     * Pipeline variant bridge ({@code DurabilityContent -> EnergyToolContent}):
     * models electric tools acting as powered variants of normal durability tools — first
     * recognized as consuming {@code N} durability by {@link #durabilityCost}, then converted into
     * equivalent Forge Energy consumption ({@code N * fePerDurability} or explicit
     * {@link ProjectionKeys#toolEnergyCost}) whenever the tool exposes {@code IEnergyStorage} or
     * carries electric-variant metadata.
     */
    public static final ProjectionEffect durabilityToEnergy = ProjectionEffect.builder(durabilityToEnergyId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(4)
            .watches(ProjectionKeys.convertPoweredDurabilityTools, ProjectionKeys.fePerDurability)
            .when(
                (ctx, view) -> ctx.get(ProjectionKeys.convertPoweredDurabilityTools)
                        && view.inputSlots().stream().anyMatch(slot -> slot.content() instanceof DurabilityContent)
            )
            .apply(tx -> {
                long defaultFePerDur = Math.max(1L, tx.context().get(ProjectionKeys.fePerDurability));

                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    if (!(slot.content() instanceof DurabilityContent durability)) {
                        continue;
                    }
                    Long explicitEnergyCost = slot.attribute(ProjectionKeys.toolEnergyCost);
                    Long slotFeRate = slot.attribute(ProjectionKeys.slotFePerDurability);
                    boolean explicitPoweredVariant = slot.tags().has(ProjectionKeys.Tags.poweredTool)
                            || explicitEnergyCost != null
                            || slotFeRate != null;
                    boolean hasRuntimeEnergy = EnergyToolContent.supportsEnergy(durability.ingredient());

                    if (!explicitPoweredVariant && !hasRuntimeEnergy) {
                        continue;
                    }

                    long effectiveRate = slotFeRate != null && slotFeRate > 0L ? slotFeRate : defaultFePerDur;
                    long energyCost = explicitEnergyCost != null && explicitEnergyCost > 0L
                            ? explicitEnergyCost
                            : safeMultiply(durability.durabilityCost(), effectiveRate);
                    if (energyCost <= 0L) {
                        continue;
                    }

                    Long explicitCapAttr = slot.attribute(ProjectionKeys.toolEnergyCapacity);
                    long explicitCap = explicitCapAttr != null && explicitCapAttr > 0L ? explicitCapAttr : 0L;
                    if (explicitCap <= 0L && !hasRuntimeEnergy && durability.maxDurability() > 0) {
                        // Derive equivalent FE capacity from base durability so usesPerTool stays invariant.
                        explicitCap = safeMultiply(durability.maxDurability(), effectiveRate);
                    }

                    InputContent converted = EnergyToolContent.from(
                        durability.ingredient(),
                        energyCost,
                        explicitCap,
                        durability.amount(),
                        durability.chance()
                    );
                    if (converted.notEmpty()) {
                        tx.setSlot(slot.address(), converted, ChangeReason.transformed);
                        tx.putSlotAttribute(slot.address(), ProjectionKeys.toolEnergyCost, energyCost);
                        if (!slot.tags().has(ProjectionKeys.Tags.poweredTool)) {
                            tx.addSlotTag(slot.address(), ProjectionKeys.Tags.poweredTool);
                        }
                    }
                }
            })
            .build();

    /**
     * Models tool/equipment repair recipes carrying {@link ProjectionKeys#toolRepair}, computing
     * resulting {@link DataComponents#DAMAGE}, optionally scaling repair material quantity for the
     * incoming wear, and attaching a compatible {@link ComponentInheritanceSpec} so downstream
     * {@link #componentInheritance} preserves or strips enchantments consistently in the pipeline.
     */
    public static final ProjectionEffect toolRepair = ProjectionEffect.builder(toolRepairId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(2)
            .watches(
                ProjectionKeys.upgradeSourceStack,
                ProjectionKeys.repairInputDamage,
                ProjectionKeys.repairAutoScaleMaterial
            )
            .when(
                (ctx, view) -> view.attributes().has(ProjectionKeys.toolRepair)
                        || view.outputSlots().stream().anyMatch(slot -> slot.attributes().has(ProjectionKeys.toolRepair))
            )
            .apply(tx -> {
                ToolRepairSpec recipeSpec = tx.view().attribute(ProjectionKeys.toolRepair);
                boolean anyRepair = false;

                for (ProjectionSlot<OutputContent> output : tx.outputSlots()) {
                    ToolRepairSpec spec = output.attribute(ProjectionKeys.toolRepair);
                    if (spec == null && recipeSpec != null && tx.outputSlots().size() == 1) {
                        spec = recipeSpec;
                    }
                    if (spec == null) {
                        continue;
                    }
                    ProjectionSlot<?> targetSlot = tx.slot(spec.targetSlot());
                    if (targetSlot == null || targetSlot.channel() != SlotChannel.input) {
                        continue;
                    }
                    anyRepair = true;

                    if (!targetSlot.tags().has(ProjectionKeys.Tags.repairTarget)) {
                        tx.addSlotTag(spec.targetSlot(), ProjectionKeys.Tags.repairTarget);
                    }
                    if (!output.tags().has(ProjectionKeys.Tags.repairResult)) {
                        tx.addSlotTag(output.address(), ProjectionKeys.Tags.repairResult);
                    }
                    if (!output.attributes().has(ProjectionKeys.componentInheritance)) {
                        tx.putSlotAttribute(output.address(), ProjectionKeys.componentInheritance, spec.toInheritanceSpec());
                    }
                    if (!spec.targetSlot().equals(output.attribute(ProjectionKeys.upgradeSourceSlot))) {
                        tx.putSlotAttribute(output.address(), ProjectionKeys.upgradeSourceSlot, spec.targetSlot());
                    }

                    ItemStack sourceStack = resolveUpgradeSourceStack(
                        tx.context().find(ProjectionKeys.upgradeSourceStack),
                        targetSlot
                    );
                    if (!(output.content() instanceof StackContent<?, ?> outStackContent) || !outStackContent.isItem()) {
                        continue;
                    }
                    ItemStack outItem = outStackContent.<Item, ItemStack>cast().content().value();
                    int maxDamage = Math.max(sourceStack.getMaxDamage(), outItem.getMaxDamage());
                    if (maxDamage <= 0) {
                        continue;
                    }

                    long ctxDamage = tx.context().get(ProjectionKeys.repairInputDamage);
                    int incomingDamage = sourceStack.getDamageValue() > 0
                            ? sourceStack.getDamageValue()
                            : (int) Math.max(0L, Math.min(maxDamage, ctxDamage));
                    if (incomingDamage <= 0) {
                        continue;
                    }

                    int materialUnits = 1;
                    int secondaryRemaining = 0;
                    SlotAddress matAddr = spec.materialSlot();
                    if (matAddr != null) {
                        ProjectionSlot<?> matSlot = tx.slot(matAddr);
                        if (matSlot != null && matSlot.channel() == SlotChannel.input) {
                            if (spec.mode() == ToolRepairSpec.Mode.material) {
                                materialUnits = (int) Math.max(1L, Math.min(spec.maxMaterialCount(), matSlot.amount()));
                                if (tx.context().get(ProjectionKeys.repairAutoScaleMaterial)) {
                                    int needed = spec.requiredMaterialUnits(maxDamage, incomingDamage);
                                    if (needed != matSlot.amount()) {
                                        tx.setSlotAmount(matAddr, needed);
                                    }
                                    materialUnits = needed;
                                }
                            } else if (spec.mode() == ToolRepairSpec.Mode.combine) {
                                ItemStack secondary = resolveUpgradeSourceStack(null, matSlot);
                                if (!secondary.isEmpty() && secondary.getMaxDamage() > 0) {
                                    secondaryRemaining = Math.max(0, secondary.getMaxDamage() - secondary.getDamageValue());
                                } else {
                                    secondaryRemaining = Math.max(0, maxDamage - incomingDamage);
                                }
                            }
                        }
                    }

                    int resultDamage = spec.computeResultDamage(maxDamage, incomingDamage, materialUnits, secondaryRemaining);
                    ComponentInheritanceSpec currentInherit = output.attribute(ProjectionKeys.componentInheritance);
                    ComponentInheritanceSpec effectiveInherit = currentInherit != null
                            ? currentInherit
                            : spec.toInheritanceSpec();
                    ComponentInheritanceSpec withResultDamage = resultDamage > 0
                            ? effectiveInherit.withOverride(DataComponents.DAMAGE, resultDamage)
                            : effectiveInherit.withDamagePolicy(ComponentInheritanceSpec.DamageTransferPolicy.resetToFull);
                    tx.putSlotAttribute(output.address(), ProjectionKeys.componentInheritance, withResultDamage);
                }

                if (anyRepair && !tx.view().hasTag(ProjectionKeys.Tags.toolRepair)) {
                    tx.addTag(ProjectionKeys.Tags.toolRepair);
                }
            })
            .build();

    /**
     * Pipeline equivalence bridge for powered tools: when {@link ProjectionKeys#poweredToolMode} is
     * {@link PoweredToolMode#unpackToEnergy}, converts each {@link EnergyToolContent} input slot
     * into a non-consumed tool catalyst plus an explicit {@code EnergyValue} (FE) input slot.
     */
    public static final ProjectionEffect poweredToolToEnergy = ProjectionEffect.builder(poweredToolToEnergyId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(6)
            .watches(ProjectionKeys.poweredToolMode)
            .when(
                (ctx, view) -> ctx.get(ProjectionKeys.poweredToolMode) == PoweredToolMode.unpackToEnergy
                        && view.inputSlots().stream().anyMatch(slot -> slot.content() instanceof EnergyToolContent)
            )
            .apply(tx -> {
                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    if (!(slot.content() instanceof EnergyToolContent powered)) {
                        continue;
                    }
                    InputContent catalystTool = powered.ingredient()
                            .copyWithAmountAndChance(powered.amount(), RecipeContent.MIN_CHANCE);
                    tx.setSlot(slot.address(), catalystTool, ChangeReason.transformed);
                    tx.addSlotTag(slot.address(), ProjectionKeys.Tags.catalyst);
                    long totalFe = safeMultiply(powered.energyCost(), powered.amount());
                    tx.addNamedInput(
                        "powered_tool_energy/" + slot.address().shortLabel(),
                        InputContent.fromEnergy(totalFe)
                    );
                }
            })
            .build();

    /**
     * Handles {@link DataComponents#UNBREAKABLE} tools and assumed Unbreaking enchantment levels
     * on {@link DurabilityContent} slots:
     * <ul>
     *     <li>Unbreakable tools promote to non-consumed catalysts when {@link ProjectionKeys#unbreakableToolAsCatalyst} is enabled.</li>
     *     <li>{@link ProjectionKeys#toolUnbreakingLevel} reduces multi-point durability costs by {@code 1 / (level + 1)}.</li>
     * </ul>
     */
    public static final ProjectionEffect unbreakableToolReduction = ProjectionEffect.builder(unbreakableToolReductionId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(8)
            .watches(ProjectionKeys.unbreakableToolAsCatalyst, ProjectionKeys.toolUnbreakingLevel)
            .when(
                (ctx, view) -> (ctx.get(ProjectionKeys.unbreakableToolAsCatalyst)
                        || ctx.get(ProjectionKeys.toolUnbreakingLevel) > 0L)
                        && view.inputSlots().stream().anyMatch(slot -> slot.content() instanceof DurabilityContent)
            )
            .apply(tx -> {
                boolean promoteUnbreakable = tx.context().get(ProjectionKeys.unbreakableToolAsCatalyst);
                long unbreakingLevel = Math.max(0L, Math.min(10L, tx.context().get(ProjectionKeys.toolUnbreakingLevel)));
                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    if (!(slot.content() instanceof DurabilityContent durability)) {
                        continue;
                    }
                    if (promoteUnbreakable && isUnbreakableTool(durability.ingredient())) {
                        InputContent catalyst = durability.ingredient()
                                .copyWithAmountAndChance(durability.amount(), RecipeContent.MIN_CHANCE);
                        tx.setSlot(slot.address(), catalyst, ChangeReason.transformed);
                        tx.addSlotTag(slot.address(), ProjectionKeys.Tags.catalyst);
                        continue;
                    }
                    if (unbreakingLevel > 0L && durability.durabilityCost() > 1) {
                        int reduced = Math.max(
                            1,
                            (int) Math.round(durability.durabilityCost() / (double) (unbreakingLevel + 1L))
                        );
                        if (reduced != durability.durabilityCost()) {
                            tx.setSlot(slot.address(), durability.copyWithUsageCost(reduced), ChangeReason.adjusted);
                            tx.putSlotAttribute(slot.address(), ProjectionKeys.durabilityCost, reduced);
                        }
                    }
                }
            })
            .build();

    /**
     * Normalizes tool/equipment/machine upgrade data-inheritance metadata and propagates
     * {@code DataComponentPatch} values, damage transfer policy, declarative overrides, and custom
     * mutations from {@link ComponentInheritanceSpec} onto matching output item stacks.
     */
    public static final ProjectionEffect componentInheritance = ProjectionEffect.builder(componentInheritanceId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(10)
            .watches(ProjectionKeys.upgradeSourceStack)
            .when(
                (ctx, view) -> view.hasTag(ProjectionKeys.Tags.componentUpgrade)
                        || view.outputSlots().stream().anyMatch(
                            slot -> slot.attributes().has(ProjectionKeys.componentInheritance)
                                    || slot.attributes().has(ProjectionKeys.upgradeSourceSlot)
                                    || slot.tags().has(ProjectionKeys.Tags.upgradeResult)
                        )
                        || view.inputSlots().stream().anyMatch(
                            slot -> slot.tags().has(ProjectionKeys.Tags.upgradeBase)
                        )
            )
            .apply(tx -> {
                SlotAddress defaultBase = findDefaultUpgradeBase(tx.inputSlots());
                boolean anyInheritanceSlot = false;

                for (ProjectionSlot<OutputContent> output : tx.outputSlots()) {
                    ComponentInheritanceSpec spec = output.attribute(ProjectionKeys.componentInheritance);
                    SlotAddress sourceAddr = spec != null
                            ? spec.sourceSlot()
                            : output.attribute(ProjectionKeys.upgradeSourceSlot);
                    boolean taggedResult = output.tags().has(ProjectionKeys.Tags.upgradeResult);
                    if (sourceAddr == null && (taggedResult || (defaultBase != null && tx.outputSlots().size() == 1))) {
                        sourceAddr = defaultBase;
                    }
                    if (sourceAddr == null) {
                        continue;
                    }
                    ProjectionSlot<?> sourceSlot = tx.slot(sourceAddr);
                    if (sourceSlot == null || sourceSlot.channel() != SlotChannel.input) {
                        continue;
                    }
                    anyInheritanceSlot = true;

                    ComponentInheritanceSpec resolvedSpec = spec != null
                            ? spec
                            : ComponentInheritanceSpec.inheritAll(sourceAddr);
                    if (spec == null) {
                        tx.putSlotAttribute(output.address(), ProjectionKeys.componentInheritance, resolvedSpec);
                    }
                    if (!sourceAddr.equals(output.attribute(ProjectionKeys.upgradeSourceSlot))) {
                        tx.putSlotAttribute(output.address(), ProjectionKeys.upgradeSourceSlot, sourceAddr);
                    }
                    if (!taggedResult) {
                        tx.addSlotTag(output.address(), ProjectionKeys.Tags.upgradeResult);
                    }
                    if (!sourceSlot.tags().has(ProjectionKeys.Tags.upgradeBase)) {
                        tx.addSlotTag(sourceAddr, ProjectionKeys.Tags.upgradeBase);
                    }

                    ItemStack sourceStack = resolveUpgradeSourceStack(
                        tx.context().find(ProjectionKeys.upgradeSourceStack),
                        sourceSlot
                    );
                    boolean hasSourcePatch = !sourceStack.isEmpty() && !sourceStack.getComponentsPatch().isEmpty();
                    if (!hasSourcePatch && !resolvedSpec.hasTargetMutations()) {
                        continue;
                    }
                    if (!(output.content() instanceof StackContent<?, ?> outStackContent) || !outStackContent.isItem()) {
                        continue;
                    }
                    ItemStack currentTarget = outStackContent.<Item, ItemStack>cast().content().value();
                    ItemStack inherited = resolvedSpec.applyTo(sourceStack, currentTarget, tx.context());
                    if (!ItemStack.isSameItemSameComponents(currentTarget, inherited)) {
                        OutputContent updated = OutputContent.fromStack(
                            ContentStack.fromStack(inherited),
                            output.chance(),
                            MatchStrategy.identityAndComponent
                        );
                        if (updated.notEmpty()) {
                            tx.setSlot(output.address(), updated, ChangeReason.transformed);
                        }
                    }
                }

                if (anyInheritanceSlot && !tx.view().hasTag(ProjectionKeys.Tags.componentUpgrade)) {
                    tx.addTag(ProjectionKeys.Tags.componentUpgrade);
                }
            })
            .build();

    /**
     * Universal machine overclocking projection: adjusts {@link CirrusTypes.Contents#time} ticks
     * according to {@link ProjectionKeys#speedMultiplierPercent} and {@link CirrusTypes.Contents#energy}
     * FE according to {@link ProjectionKeys#energyMultiplierPercent}.
     */
    public static final ProjectionEffect machineOverclock = ProjectionEffect.builder(machineOverclockId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(20)
            .watches(ProjectionKeys.speedMultiplierPercent, ProjectionKeys.energyMultiplierPercent)
            .when(
                (ctx, view) -> {
                    long speedPct = ctx.get(ProjectionKeys.speedMultiplierPercent);
                    long energyPct = ctx.get(ProjectionKeys.energyMultiplierPercent);
                    if (speedPct == 100L && energyPct == 100L) {
                        return false;
                    }
                    return view.inputSlots().stream().anyMatch(
                        slot -> slot.content() instanceof ValueContent<?> val
                                && (val.type() == CirrusTypes.Contents.time || val.type() == CirrusTypes.Contents.energy)
                    );
                }
            )
            .apply(tx -> {
                long speedPct = Math.max(10L, tx.context().get(ProjectionKeys.speedMultiplierPercent));
                long energyPct = Math.max(10L, tx.context().get(ProjectionKeys.energyMultiplierPercent));
                for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
                    if (!(slot.content() instanceof ValueContent<?> val) || val.amount() <= 0L) {
                        continue;
                    }
                    if (val.type() == CirrusTypes.Contents.time && speedPct != 100L) {
                        long adjusted = Math.max(1L, Math.round(val.amount() * 100.0 / speedPct));
                        if (adjusted != val.amount()) {
                            tx.setSlotAmount(slot.address(), adjusted);
                        }
                    } else if (val.type() == CirrusTypes.Contents.energy && energyPct != 100L) {
                        long adjusted = Math.max(1L, Math.round(val.amount() * (energyPct / 100.0)));
                        if (adjusted != val.amount()) {
                            tx.setSlotAmount(slot.address(), adjusted);
                        }
                    }
                }
            })
            .build();

    /**
     * Universal parallel/batch scaling projection: multiplies consumed inputs, outputs, energy,
     * and tool usage costs by {@link ProjectionKeys#parallelBatchCount} while keeping non-consumed
     * catalysts and parallel processing time invariant.
     */
    public static final ProjectionEffect parallelBatchScaling = ProjectionEffect.builder(parallelBatchScalingId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.transform)
            .priority(30)
            .watches(ProjectionKeys.parallelBatchCount)
            .when((ctx, view) -> ctx.get(ProjectionKeys.parallelBatchCount) > 1L)
            .apply(tx -> {
                long factor = Math.max(1L, tx.context().get(ProjectionKeys.parallelBatchCount));
                if (factor <= 1L) {
                    return;
                }
                scaleRecipeSlots(tx, factor, false);
            })
            .build();

    //endregion

    //region finalize stage

    /**
     * Special bulk probability normalization projection supporting {@link ChanceNormalizationMode#strip}
     * (remove uncertain outputs while keeping recipes valid) and {@link ChanceNormalizationMode#average}
     * (scale recipe into a bounded integer batch and replace probabilistic slots with deterministic
     * expected quantities at {@code 100%}).
     *
     * <p>Guarded by minimum bulk batch size ({@link ProjectionKeys#chanceMinBatchSize}), minimum
     * chance cutoff ({@link ProjectionKeys#chanceMinPercent}), maximum scale cap
     * ({@link ProjectionKeys#chanceMaxBatchScale}), and non-empty output safety.
     */
    public static final ProjectionEffect chanceNormalization = ProjectionEffect.builder(chanceNormalizationId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.finalize)
            .priority(-10)
            .watches(
                ProjectionKeys.chanceNormalizationMode,
                ProjectionKeys.chanceMinBatchSize,
                ProjectionKeys.chanceBatchSize,
                ProjectionKeys.chanceMinPercent,
                ProjectionKeys.chanceMaxBatchScale,
                ProjectionKeys.chanceApplyToInputs,
                ProjectionContextKeys.calculator
            )
            .when(
                (ctx, view) -> ctx.get(ProjectionKeys.chanceNormalizationMode) != ChanceNormalizationMode.off
                        && hasProbabilisticSlot(view, ctx.get(ProjectionKeys.chanceApplyToInputs))
            )
            .guard(
                ProjectionGuard.nonBlocking(
                    chanceBulkGuardId,
                    (ctx, view) -> {
                        long minBatch = Math.max(1L, ctx.get(ProjectionKeys.chanceMinBatchSize));
                        long effectiveBatch = resolveEffectiveBatchSize(ctx);
                        if (effectiveBatch < minBatch) {
                            return ProjectionGuard.Result.fail("cirrus.projection.guard.batch_below_minimum");
                        }
                        return ProjectionGuard.Result.pass();
                    }
                )
            )
            .guard(
                ProjectionGuard.nonBlocking(
                    chanceNonEmptyOutputGuardId,
                    (ctx, view) -> {
                        if (ctx.get(ProjectionKeys.chanceNormalizationMode) == ChanceNormalizationMode.strip) {
                            boolean hasGuaranteedOutput = view.outputSlots().stream()
                                    .anyMatch(slot -> slot.constantly() && !slot.content().isEmpty());
                            if (!hasGuaranteedOutput) {
                                return ProjectionGuard.Result.fail("cirrus.projection.guard.no_guaranteed_output");
                            }
                        }
                        return ProjectionGuard.Result.pass();
                    }
                )
            )
            .apply(tx -> {
                ChanceNormalizationMode mode = tx.context().get(ProjectionKeys.chanceNormalizationMode);
                boolean applyToInputs = tx.context().get(ProjectionKeys.chanceApplyToInputs);
                if (mode == ChanceNormalizationMode.strip) {
                    applyChanceStrip(tx, applyToInputs);
                } else if (mode == ChanceNormalizationMode.average) {
                    applyChanceAverage(tx, applyToInputs);
                }
            })
            .build();

    /**
     * Strips non-guaranteed (chance &lt; 1) output slots from recipes tagged
     * {@link ProjectionKeys.Tags#guaranteedOutput}.
     */
    public static final ProjectionEffect guaranteedOutput = ProjectionEffect.builder(guaranteedOutputId)
            .plugin(ProjectionPlugin.builtin)
            .stage(ProjectionStage.finalize)
            .priority(0)
            .requireTags(ProjectionKeys.Tags.guaranteedOutput)
            .when((ctx, view) -> view.outputSlots().stream().anyMatch(slot -> !slot.constantly()))
            .apply(tx -> {
                for (ProjectionSlot<OutputContent> output : tx.outputSlots()) {
                    if (!output.constantly()) {
                        tx.removeSlot(output.address());
                    }
                }
            })
            .build();

    //endregion

    //region helpers

    private static @Nullable ProjectionRuleOverride resolveSlotOverride(
        ProjectionOverrideSnapshot overrides,
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId,
        ProjectionSlot<InputContent> slot
    ) {
        if (overrides.isEmpty()) {
            return null;
        }
        ProjectionRuleOverride slotRule = overrides.findRecipeSlot(systemId, recipeId, slot.address().key());
        if (slotRule != null) {
            return slotRule;
        }
        InputContent content = slot.content() instanceof ToolUsageContent tool ? tool.ingredient() : slot.content();
        if (content instanceof StackContent<?, ?> stackContent) {
            if (stackContent.isItem()) {
                Item item = stackContent.<Item, ItemStack>cast().content().value().getItem();
                ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(item);
                ProjectionRuleOverride itemRule = overrides.findItem(itemId);
                if (itemRule != null) {
                    return itemRule;
                }
                if (!overrides.tagOverrides().isEmpty()) {
                    for (var entry : overrides.tagOverrides().entrySet()) {
                        TagKey<Item> tagKey = TagKey.create(Registries.ITEM, entry.getKey());
                        if (item.builtInRegistryHolder().is(tagKey)) {
                            return entry.getValue();
                        }
                    }
                }
            } else {
                ResourceLocation loc = stackContent.content().componentKey().location();
                if (loc != null) {
                    ProjectionRuleOverride itemRule = overrides.findItem(loc);
                    if (itemRule != null) {
                        return itemRule;
                    }
                }
            }
        } else if (content instanceof TagStackContent<?> tagContent && tagContent.type() == CirrusTypes.Contents.itemTag) {
            return overrides.findTag(tagContent.tagKey().location());
        }
        return null;
    }

    private static void applyConservedSelfLoopFold(ProjectionTransaction tx) {
        if (tx.view().hasTag(ProjectionKeys.Tags.toolRepair)
                || tx.view().attributes().has(ProjectionKeys.toolRepair)
                || tx.view().hasTag(ProjectionKeys.Tags.componentUpgrade)) {
            return;
        }
        List<ProjectionSlot<InputContent>> inputs = tx.inputSlots();
        List<ProjectionSlot<OutputContent>> outputs = tx.outputSlots();
        if (inputs.isEmpty() || outputs.isEmpty()) {
            return;
        }

        // Index deterministic StackContent outputs by exact ComponentStackKey (identity + components).
        Map<ComponentStackKey, Long> outTotals = new LinkedHashMap<>();
        Map<ComponentStackKey, List<ProjectionSlot<OutputContent>>> outSlotsByKey = new LinkedHashMap<>();
        for (ProjectionSlot<OutputContent> outSlot : outputs) {
            OutputContent outContent = outSlot.content();
            if (outContent.isEmpty() || !outSlot.constantly() || outSlot.amount() <= 0L) {
                continue;
            }
            if (outSlot.tags().has(ProjectionKeys.Tags.repairResult)
                    || outSlot.tags().has(ProjectionKeys.Tags.upgradeResult)
                    || outSlot.attributes().has(ProjectionKeys.componentInheritance)) {
                continue;
            }
            if (!(outContent instanceof StackContent<?, ?> outStack) || outStack.content().isEmpty()) {
                continue;
            }
            ComponentStackKey outKey = ComponentStackKey.ofNormalized(outStack.content());
            outTotals.merge(outKey, outSlot.amount(), BuiltinProjectionEffects::safeAdd);
            outSlotsByKey.computeIfAbsent(outKey, k -> new ArrayList<>(1)).add(outSlot);
        }
        if (outTotals.isEmpty()) {
            return;
        }

        ProjectionOverrideSnapshot overrides = tx.context().get(ProjectionKeys.ruleOverrides);
        Namespace systemId = tx.recipe().systemId();
        ResourceLocation recipeId = safeRecipeId(tx.recipe());

        int totalConsumedMaterialInputs = 0;
        Map<ComponentStackKey, Long> inTotals = new LinkedHashMap<>();
        Map<ComponentStackKey, List<ProjectionSlot<InputContent>>> inSlotsByKey = new LinkedHashMap<>();
        for (ProjectionSlot<InputContent> inSlot : inputs) {
            InputContent inContent = inSlot.content();
            if (inContent.isEmpty() || inContent instanceof ValueContent<?> || inContent.notConsumed()) {
                continue;
            }
            totalConsumedMaterialInputs++;
            if (!inSlot.constantly() || inSlot.amount() <= 0L) {
                continue;
            }
            if (inSlot.tags().has(ProjectionKeys.Tags.durabilityTool)
                    || inSlot.tags().has(ProjectionKeys.Tags.poweredTool)
                    || inSlot.tags().has(ProjectionKeys.Tags.fluidContainer)
                    || inSlot.tags().has(ProjectionKeys.Tags.repairTarget)
                    || inSlot.tags().has(ProjectionKeys.Tags.upgradeBase)
                    || inSlot.tags().has(ProjectionKeys.Tags.catalyst)
                    || inSlot.attributes().has(ProjectionKeys.durabilityCost)
                    || inSlot.attributes().has(ProjectionKeys.toolEnergyCost)) {
                continue;
            }
            ProjectionRuleOverride explicitRule = resolveSlotOverride(overrides, systemId, recipeId, inSlot);
            if (explicitRule != null && explicitRule.action() != ProjectionRuleOverride.Action.catalyst) {
                continue;
            }
            ComponentStackKey inKey = extractConservedInputKey(inContent);
            if (inKey == null || !outTotals.containsKey(inKey)) {
                continue;
            }
            inTotals.merge(inKey, inSlot.amount(), BuiltinProjectionEffects::safeAdd);
            inSlotsByKey.computeIfAbsent(inKey, k -> new ArrayList<>(1)).add(inSlot);
        }

        if (inTotals.isEmpty()) {
            return;
        }

        List<ComponentStackKey> matchedKeys = new ArrayList<>();
        int matchedInputSlots = 0;
        int matchedOutputSlots = 0;
        for (Map.Entry<ComponentStackKey, Long> e : inTotals.entrySet()) {
            ComponentStackKey key = e.getKey();
            Long outAmt = outTotals.get(key);
            List<ProjectionSlot<InputContent>> inList = inSlotsByKey.get(key);
            List<ProjectionSlot<OutputContent>> outList = outSlotsByKey.get(key);
            if (outAmt != null
                    && inList != null
                    && outList != null
                    && outAmt.longValue() == e.getValue().longValue()) {
                matchedKeys.add(key);
                matchedInputSlots += inList.size();
                matchedOutputSlots += outList.size();
            }
        }
        if (matchedKeys.isEmpty()) {
            return;
        }

        // Guard 1: never fold away all outputs of a recipe (e.g. X -> X identity no-op).
        if (outputs.size() - matchedOutputSlots <= 0) {
            return;
        }

        // Guard 2: if folding would leave zero consumed material inputs, block JEI/tierC, component-bearing
        // containers (e.g. create/draining tanks), and single-item self-loops (chance-loss crushers).
        int remainingConsumed = totalConsumedMaterialInputs - matchedInputSlots;
        if (remainingConsumed <= 0) {
            if ("jei".equals(systemId.root())) {
                return;
            }
            if (matchedKeys.size() < 2) {
                return;
            }
            for (ComponentStackKey key : matchedKeys) {
                if (key.hasComponents()) {
                    return;
                }
            }
        }

        for (ComponentStackKey key : matchedKeys) {
            List<ProjectionSlot<InputContent>> inList = inSlotsByKey.get(key);
            if (inList != null) {
                for (ProjectionSlot<InputContent> inSlot : inList) {
                    tx.setSlotChance(inSlot.address(), RecipeContent.MIN_CHANCE);
                    tx.addSlotTag(inSlot.address(), ProjectionKeys.Tags.catalyst);
                    tx.addSlotTag(inSlot.address(), ProjectionKeys.Tags.conservedSelfLoop);
                }
            }
            List<ProjectionSlot<OutputContent>> outList = outSlotsByKey.get(key);
            if (outList != null) {
                for (ProjectionSlot<OutputContent> outSlot : outList) {
                    tx.removeSlot(outSlot.address());
                }
            }
        }
    }

    private static @Nullable ComponentStackKey extractConservedInputKey(InputContent content) {
        if (content instanceof StackContent<?, ?> inStack) {
            ContentStack<?, ?> stack = inStack.content();
            if (stack.isEmpty()) {
                return null;
            }
            if (inStack.isItem()) {
                ItemStack raw = inStack.<Item, ItemStack>cast().content().value();
                if (raw.isEmpty()) {
                    return null;
                }
                if (unpackFluidContainerStack(raw) != null) {
                    return null;
                }
                if (raw.getMaxDamage() > 0 && !raw.has(DataComponents.UNBREAKABLE)) {
                    return null;
                }
            }
            return ComponentStackKey.ofNormalized(stack);
        }
        if (content instanceof TagStackContent<?> tagContent) {
            return extractSingletonTagKey(tagContent);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T, S> @Nullable ComponentStackKey extractSingletonTagKey(TagStackContent<T> tagContent) {
        var values = tagContent.values();
        if (values.size() != 1) {
            return null;
        }
        T only = values.getFirst();
        if (only == null || tagContent.contentType().isEmpty(only)) {
            return null;
        }
        if (only instanceof Item item) {
            ItemStack raw = item.getDefaultInstance();
            if (raw.isEmpty() || unpackFluidContainerStack(raw) != null) {
                return null;
            }
            if (raw.getMaxDamage() > 0 && !raw.has(DataComponents.UNBREAKABLE)) {
                return null;
            }
            return ComponentStackKey.ofItem(item);
        }
        if (only instanceof Fluid fluid) {
            return ComponentStackKey.ofFluid(fluid);
        }
        try {
            ContentApi api = ContentApi.instance();
            ContentType<T> ct = tagContent.contentType();
            if (api.hasStackType(ct)) {
                StackType<T, S> st = (StackType<T, S>) api.getStackType(ct);
                ContentStack<T, S> cs = ContentStack.fromContent(st, only, st.quantity());
                return cs.isEmpty() ? null : ComponentStackKey.ofNormalized(cs);
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return null;
    }

    private static @Nullable ResourceLocation safeRecipeId(RecipeEntry<?> entry) {
        try {
            return entry.id();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static long safeAdd(long a, long b) {
        if (a <= 0L) return b;
        if (b <= 0L) return a;
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    private static void applyRuleOverrideToSlot(
        ProjectionTransaction tx,
        ProjectionSlot<InputContent> slot,
        ProjectionRuleOverride rule
    ) {
        SlotAddress addr = slot.address();
        switch (rule.action()) {
            case durabilityTool -> {
                int cost = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, rule.value()));
                tx.addSlotTag(addr, ProjectionKeys.Tags.durabilityTool);
                tx.putSlotAttribute(addr, ProjectionKeys.durabilityCost, cost);
            }
            case poweredTool -> {
                long fe = Math.max(1L, rule.value());
                tx.addSlotTag(addr, ProjectionKeys.Tags.poweredTool);
                tx.putSlotAttribute(addr, ProjectionKeys.toolEnergyCost, fe);
                if (rule.secondaryValue() > 0L) {
                    tx.putSlotAttribute(addr, ProjectionKeys.toolEnergyCapacity, rule.secondaryValue());
                }
            }
            case durabilityToEnergy -> {
                int durCost = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, rule.value()));
                long feRate = rule.secondaryValue() > 0L
                        ? rule.secondaryValue()
                        : Math.max(1L, tx.context().get(ProjectionKeys.fePerDurability));
                tx.addSlotTag(addr, ProjectionKeys.Tags.durabilityTool);
                tx.putSlotAttribute(addr, ProjectionKeys.durabilityCost, durCost);
                tx.addSlotTag(addr, ProjectionKeys.Tags.poweredTool);
                tx.putSlotAttribute(addr, ProjectionKeys.slotFePerDurability, feRate);
            }
            case catalyst -> tx.addSlotTag(addr, ProjectionKeys.Tags.catalyst);
            case fluidContainer -> tx.addSlotTag(addr, ProjectionKeys.Tags.fluidContainer);
            case componentInheritance -> {
                tx.addSlotTag(addr, ProjectionKeys.Tags.upgradeBase);
                tx.addTag(ProjectionKeys.Tags.componentUpgrade);
            }
            case toolRepair -> {
                float restoreFraction = Math.max(0.01f, Math.min(1.0f, (rule.value() > 0L ? rule.value() : 25L) / 100.0f));
                SlotAddress materialSlot = null;
                for (ProjectionSlot<InputContent> other : tx.inputSlots()) {
                    if (!other.address().equals(addr)) {
                        materialSlot = other.address();
                        break;
                    }
                }
                ToolRepairSpec spec = ToolRepairSpec.materialRepair(addr, materialSlot, restoreFraction, true, 4);
                tx.addTag(ProjectionKeys.Tags.toolRepair);
                tx.putAttribute(ProjectionKeys.toolRepair, spec);
                tx.addSlotTag(addr, ProjectionKeys.Tags.repairTarget);
            }
            case guaranteedOutput -> tx.addTag(ProjectionKeys.Tags.guaranteedOutput);
            case dismiss -> {}
        }
    }

    private static boolean hasSameItemOutput(List<ProjectionSlot<OutputContent>> outputs, Item item) {
        for (ProjectionSlot<OutputContent> output : outputs) {
            if (output.content() instanceof StackContent<?, ?> outStack
                    && outStack.isItem()
                    && outStack.<Item, ItemStack>cast().content().value().is(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDifferentDamageableOutput(List<ProjectionSlot<OutputContent>> outputs, Item inputItem) {
        for (ProjectionSlot<OutputContent> output : outputs) {
            if (output.content() instanceof StackContent<?, ?> outStack && outStack.isItem()) {
                ItemStack outItem = outStack.<Item, ItemStack>cast().content().value();
                if (!outItem.isEmpty() && !outItem.is(inputItem) && outItem.getMaxDamage() > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private record FluidUnpackResult(
        InputContent fluidInput,
        ItemStack emptyContainer,
        List<ContentStack<Fluid, FluidStack>> fluids
    ) {}

    private static @Nullable FluidUnpackResult unpackFluidContainerStack(ItemStack containerStack) {
        if (containerStack.isEmpty()) {
            return null;
        }
        var fluidHandler = containerStack.getCapability(FluidHandler.ITEM);
        if (fluidHandler == null) {
            return null;
        }
        var fluids = MutableLists.<ContentStack<Fluid, FluidStack>>empty();
        for (int i = 0; i < fluidHandler.getTanks(); i++) {
            FluidStack fluidStack = fluidHandler.getFluidInTank(i);
            if (!fluidStack.isEmpty()) {
                fluids.add(ContentStack.fromStack(fluidStack));
            }
        }
        if (fluids.isEmpty()) {
            return null;
        }
        InputContent fluidContent;
        if (fluids.size() == 1) {
            fluidContent = InputContent.fromStack(fluids.getFirst());
        } else {
            long avgAmount = fluids.collectLong(ContentStack::amount).sum() / fluids.size();
            fluidContent = InputContent.fromStackList(fluids, Math.max(1L, avgAmount));
        }
        ItemStack emptyContainer = resolveEmptyContainer(containerStack);
        return new FluidUnpackResult(fluidContent, emptyContainer, fluids);
    }

    private static @Nullable ProjectionSlot<OutputContent> findMatchingContainerOutput(
        List<ProjectionSlot<OutputContent>> outputs,
        ItemStack emptyContainer
    ) {
        for (ProjectionSlot<OutputContent> output : outputs) {
            if (!(output.content() instanceof StackContent<?, ?> outStack) || !outStack.isItem()) {
                continue;
            }
            ItemStack candidate = outStack.<Item, ItemStack>cast().content().value();
            if (ItemStack.isSameItemSameComponents(candidate, emptyContainer)) {
                return output;
            }
        }
        return null;
    }

    private static ItemStack resolveEmptyContainer(ItemStack filled) {
        ItemStack working = filled.copyWithCount(1);
        var handler = working.getCapability(FluidHandler.ITEM);
        if (handler != null) {
            int maxDrains = Math.max(1, handler.getTanks());
            for (int i = 0; i < maxDrains; i++) {
                FluidStack drained = handler.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.EXECUTE);
                if (drained.isEmpty()) {
                    break;
                }
            }
            ItemStack drainedContainer = handler.getContainer();
            if (!drainedContainer.isEmpty()) {
                return drainedContainer.copyWithCount(1);
            }
        }
        ItemStack remainder = filled.copy().getCraftingRemainingItem();
        if (!remainder.isEmpty()) {
            return remainder.copyWithCount(1);
        }
        return working;
    }

    private static boolean isUnbreakableTool(InputContent ingredient) {
        if (ingredient instanceof StackContent<?, ?> stackContent && stackContent.isItem()) {
            return stackContent.<Item, ItemStack>cast().content().value().has(DataComponents.UNBREAKABLE);
        }
        return false;
    }

    private static @Nullable SlotAddress findDefaultUpgradeBase(List<ProjectionSlot<InputContent>> inputs) {
        for (ProjectionSlot<InputContent> input : inputs) {
            if (input.tags().has(ProjectionKeys.Tags.upgradeBase)) {
                return input.address();
            }
        }
        return null;
    }

    private static ItemStack resolveUpgradeSourceStack(
        @Nullable ItemStack contextOverride,
        ProjectionSlot<?> sourceSlot
    ) {
        if (contextOverride != null && !contextOverride.isEmpty()) {
            return contextOverride;
        }
        if (sourceSlot.content() instanceof StackContent<?, ?> stackContent && stackContent.isItem()) {
            return stackContent.<Item, ItemStack>cast().content().value();
        }
        return ItemStack.EMPTY;
    }

    private static boolean isProbabilistic(RecipeContent content) {
        float c = content.chance();
        return !content.isEmpty() && c > RecipeContent.MIN_CHANCE && c < RecipeContent.MAX_CHANCE;
    }

    private static boolean hasProbabilisticSlot(ProjectionView view, boolean includeInputs) {
        for (ProjectionSlot<OutputContent> output : view.outputSlots()) {
            if (isProbabilistic(output.content())) {
                return true;
            }
        }
        if (includeInputs) {
            for (ProjectionSlot<InputContent> input : view.inputSlots()) {
                if (isProbabilistic(input.content())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static long resolveEffectiveBatchSize(ExecutionContext ctx) {
        long explicit = ctx.get(ProjectionKeys.chanceBatchSize);
        if (explicit > 0L) {
            return explicit;
        }
        return ctx.get(ProjectionContextKeys.calculator).times();
    }

    private static void applyChanceStrip(
        ProjectionTransaction tx,
        boolean applyToInputs
    ) {
        for (ProjectionSlot<OutputContent> output : tx.outputSlots()) {
            if (isProbabilistic(output.content())) {
                tx.removeSlot(output.address());
            }
        }
        if (applyToInputs) {
            for (ProjectionSlot<InputContent> input : tx.inputSlots()) {
                if (isProbabilistic(input.content())) {
                    tx.setSlotChance(input.address(), RecipeContent.MAX_CHANCE);
                }
            }
        }
    }

    private static void applyChanceAverage(
        ProjectionTransaction tx,
        boolean applyToInputs
    ) {
        float minChance = Math.max(0.0f, Math.min(0.99f, tx.context().get(ProjectionKeys.chanceMinPercent) / 100.0f));
        long maxScale = Math.max(1L, Math.min(10_000L, tx.context().get(ProjectionKeys.chanceMaxBatchScale)));

        List<ProjectionSlot<OutputContent>> outputs = tx.outputSlots();
        List<ProjectionSlot<OutputContent>> toStrip = new ArrayList<>();
        List<ProjectionSlot<OutputContent>> toAverageOutputs = new ArrayList<>();
        int guaranteedOutputs = 0;

        for (ProjectionSlot<OutputContent> output : outputs) {
            if (output.constantly() && !output.content().isEmpty()) {
                guaranteedOutputs++;
            } else if (isProbabilistic(output.content())) {
                if (output.chance() + 1e-6f < minChance) {
                    toStrip.add(output);
                } else {
                    toAverageOutputs.add(output);
                }
            }
        }

        // Safety: never leave a recipe with zero outputs if all outputs were below minChance.
        if (guaranteedOutputs == 0 && toAverageOutputs.isEmpty() && !toStrip.isEmpty()) {
            ProjectionSlot<OutputContent> best = toStrip.getFirst();
            for (ProjectionSlot<OutputContent> candidate : toStrip) {
                if (candidate.chance() > best.chance()) {
                    best = candidate;
                }
            }
            toStrip.remove(best);
            toAverageOutputs.add(best);
        }

        for (ProjectionSlot<OutputContent> dropped : toStrip) {
            tx.removeSlot(dropped.address());
        }

        List<ProjectionSlot<InputContent>> toAverageInputs = new ArrayList<>();
        if (applyToInputs) {
            for (ProjectionSlot<InputContent> input : tx.inputSlots()) {
                if (isProbabilistic(input.content())) {
                    toAverageInputs.add(input);
                }
            }
        }

        long batchScale = 1L;
        for (ProjectionSlot<OutputContent> slot : toAverageOutputs) {
            long denom = bestDenominator(slot.chance(), maxScale);
            batchScale = cappedLcm(batchScale, denom, maxScale);
        }
        for (ProjectionSlot<InputContent> slot : toAverageInputs) {
            long denom = bestDenominator(slot.chance(), maxScale);
            batchScale = cappedLcm(batchScale, denom, maxScale);
        }

        if (batchScale > 1L) {
            scaleRecipeSlots(tx, batchScale, true);
        }

        int remainingOutputs = guaranteedOutputs + toAverageOutputs.size();
        for (ProjectionSlot<OutputContent> slot : toAverageOutputs) {
            ProjectionSlot<?> currentSlot = tx.slot(slot.address());
            if (currentSlot == null) {
                continue;
            }
            double expectedRaw = currentSlot.amount() * (double) slot.chance();
            long expected = (long) Math.floor(expectedRaw + 1e-6);
            if (expected <= 0L) {
                if (remainingOutputs > 1) {
                    tx.removeSlot(slot.address());
                    remainingOutputs--;
                    continue;
                }
                expected = 1L;
            }
            RecipeContent deterministic = currentSlot.content()
                    .copyWithAmountAndChance(expected, RecipeContent.MAX_CHANCE);
            tx.setSlot(slot.address(), deterministic, ChangeReason.transformed);
        }

        for (ProjectionSlot<InputContent> slot : toAverageInputs) {
            ProjectionSlot<?> currentSlot = tx.slot(slot.address());
            if (currentSlot == null) {
                continue;
            }
            double expectedRaw = currentSlot.amount() * (double) slot.chance();
            long expected = Math.max(1L, (long) Math.ceil(expectedRaw - 1e-6));
            RecipeContent deterministic = currentSlot.content()
                    .copyWithAmountAndChance(expected, RecipeContent.MAX_CHANCE);
            tx.setSlot(slot.address(), deterministic, ChangeReason.transformed);
        }
    }

    private static void scaleRecipeSlots(
        ProjectionTransaction tx,
        long factor,
        boolean scaleTime
    ) {
        if (factor <= 1L) {
            return;
        }
        for (ProjectionSlot<InputContent> slot : tx.inputSlots()) {
            InputContent content = slot.content();
            if (content.isEmpty() || content.notConsumed()) {
                continue;
            }
            if (content instanceof ValueContent<?> val && val.type() == CirrusTypes.Contents.time && !scaleTime) {
                continue;
            }
            if (content instanceof ToolUsageContent tool) {
                long newCost = safeMultiply(tool.usageCost(), factor);
                tx.setSlot(slot.address(), tool.copyWithUsageCost(newCost), ChangeReason.adjusted);
                if (tool instanceof DurabilityContent) {
                    tx.putSlotAttribute(
                        slot.address(),
                        ProjectionKeys.durabilityCost,
                        (int) Math.min(Integer.MAX_VALUE, newCost)
                    );
                } else if (tool instanceof EnergyToolContent) {
                    tx.putSlotAttribute(slot.address(), ProjectionKeys.toolEnergyCost, newCost);
                }
                continue;
            }
            long scaled = safeMultiply(content.amount(), factor);
            if (scaled != content.amount()) {
                tx.setSlotAmount(slot.address(), scaled);
            }
        }
        for (ProjectionSlot<OutputContent> slot : tx.outputSlots()) {
            OutputContent content = slot.content();
            if (content.isEmpty()) {
                continue;
            }
            long scaled = safeMultiply(content.amount(), factor);
            if (scaled != content.amount()) {
                tx.setSlotAmount(slot.address(), scaled);
            }
        }
    }

    private static long bestDenominator(float chance, long maxScale) {
        double target = Math.max(0.0001, Math.min(0.9999, chance));
        long bestDenom = 1L;
        double bestError = Double.MAX_VALUE;
        for (long d = 1L; d <= maxScale; d++) {
            double numer = Math.round(target * d);
            if (numer < 1.0) {
                continue;
            }
            double error = Math.abs(target - numer / d);
            if (error <= 1e-3) {
                return d;
            }
            if (error < bestError) {
                bestError = error;
                bestDenom = d;
            }
        }
        return bestDenom;
    }

    private static long cappedLcm(long a, long b, long cap) {
        if (a <= 0L || b <= 0L) {
            return 1L;
        }
        long g = gcd(a, b);
        long div = a / g;
        if (div > cap / b) {
            return cap;
        }
        return Math.min(cap, div * b);
    }

    private static long gcd(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return Math.max(1L, x);
    }

    private static long safeMultiply(long a, long b) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        if (a > Long.MAX_VALUE / b) {
            return Long.MAX_VALUE;
        }
        return a * b;
    }

    //endregion

    private BuiltinProjectionEffects() {}
}
