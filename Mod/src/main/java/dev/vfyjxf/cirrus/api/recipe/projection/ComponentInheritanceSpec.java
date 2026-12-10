package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Declares how an output slot inherits and transforms {@link DataComponentPatch} data from an
 * upgrade/repair base input slot.
 *
 * <p>Supports:
 * <ul>
 *     <li>Selective inheritance ({@link Mode#all}, {@link Mode#allowList}, {@link Mode#denyList})</li>
 *     <li>Damage transfer semantics across differing max durabilities ({@link DamageTransferPolicy})</li>
 *     <li>Declarative post-inheritance component overrides/removals ({@link #outputOverrides()})</li>
 *     <li>Composable custom data mutations ({@link #mutations()}) that modify inherited or target
 *         components during upgrade projection</li>
 * </ul>
 */
public record ComponentInheritanceSpec(
    SlotAddress sourceSlot,
    Mode mode,
    Set<DataComponentType<?>> includedComponents,
    Set<DataComponentType<?>> excludedComponents,
    DamageTransferPolicy damagePolicy,
    DataComponentPatch outputOverrides,
    List<ComponentMutation> mutations
) {

    public enum Mode {
        /** Inherit all data component patches from {@link #sourceSlot()} except those explicitly overridden by output. */
        all,
        /** Inherit only data component types listed in {@link #includedComponents()}. */
        allowList,
        /** Inherit all data component patches except those listed in {@link #excludedComponents()}. */
        denyList
    }

    /**
     * Controls how {@link DataComponents#DAMAGE} transfers when upgrading between items whose
     * maximum durability may differ (e.g., Diamond Pickaxe 1561 -> Netherite Pickaxe 2031).
     */
    public enum DamageTransferPolicy {
        /** Copy the raw damage integer directly from source (vanilla smithing default). */
        preserveRaw,
        /** Copy raw damage, clamped so the upgraded item never breaks ({@code <= targetMax - 1}). */
        clampToTargetMax,
        /** Preserve the worn percentage ratio ({@code sourceDamage / sourceMax * targetMax}). */
        preserveRatio,
        /** Reset output damage to {@code 0} (fresh/repaired durability). */
        resetToFull
    }

    /**
     * Declarative or programmatic mutation executed on the upgraded output stack after component
     * inheritance has been applied.
     */
    @FunctionalInterface
    public interface ComponentMutation {

        void apply(ItemStack source, ItemStack target, ExecutionContext context);

        /**
         * Sets a concrete data component value on the upgraded output stack.
         */
        static <T> ComponentMutation set(DataComponentType<T> type, T value) {
            Checks.checkNotNull(type, "type");
            Checks.checkNotNull(value, "value");
            return (source, target, ctx) -> target.set(type, value);
        }

        /**
         * Removes a data component from the upgraded output stack even if inherited from source.
         */
        static ComponentMutation remove(DataComponentType<?> type) {
            Checks.checkNotNull(type, "type");
            return (source, target, ctx) -> target.remove(type);
        }

        /**
         * Transforms a data component value present on the output stack (or falls back to source).
         */
        static <T> ComponentMutation transform(DataComponentType<T> type, UnaryOperator<@Nullable T> transformer) {
            Checks.checkNotNull(type, "type");
            Checks.checkNotNull(transformer, "transformer");
            return (source, target, ctx) -> {
                T current = target.has(type) ? target.get(type) : source.get(type);
                T updated = transformer.apply(current);
                if (updated == null) {
                    target.remove(type);
                } else {
                    target.set(type, updated);
                }
            };
        }

        /**
         * Increments vanilla anvil prior-work penalty ({@code 2 * old + 1}).
         */
        static ComponentMutation incrementAnvilRepairCost() {
            return transform(DataComponents.REPAIR_COST, prev -> {
                int current = prev == null ? 0 : Math.max(0, prev);
                return Math.min(Integer.MAX_VALUE / 2, current * 2 + 1);
            });
        }

        /**
         * Restores up to {@code points} of damage on the output stack.
         */
        static ComponentMutation restoreDamage(int points) {
            int delta = Math.max(0, points);
            return (source, target, ctx) -> {
                if (delta > 0 && target.getDamageValue() > 0) {
                    target.setDamageValue(Math.max(0, target.getDamageValue() - delta));
                }
            };
        }
    }

    public ComponentInheritanceSpec(
        SlotAddress sourceSlot,
        Mode mode,
        Set<DataComponentType<?>> includedComponents,
        Set<DataComponentType<?>> excludedComponents
    ) {
        this(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            DamageTransferPolicy.preserveRaw,
            DataComponentPatch.EMPTY,
            List.of()
        );
    }

    public ComponentInheritanceSpec {
        Checks.checkNotNull(sourceSlot, "sourceSlot");
        Checks.checkNotNull(mode, "mode");
        includedComponents = includedComponents == null || includedComponents.isEmpty()
                ? Set.of()
                : Set.copyOf(includedComponents);
        excludedComponents = excludedComponents == null || excludedComponents.isEmpty()
                ? Set.of()
                : Set.copyOf(excludedComponents);
        damagePolicy = damagePolicy == null ? DamageTransferPolicy.preserveRaw : damagePolicy;
        outputOverrides = outputOverrides == null ? DataComponentPatch.EMPTY : outputOverrides;
        mutations = mutations == null || mutations.isEmpty() ? List.of() : List.copyOf(mutations);
    }

    public static ComponentInheritanceSpec inheritAll(SlotAddress sourceSlot) {
        return new ComponentInheritanceSpec(sourceSlot, Mode.all, Set.of(), Set.of());
    }

    public static ComponentInheritanceSpec inheritOnly(SlotAddress sourceSlot, DataComponentType<?>... included) {
        Set<DataComponentType<?>> set = collectTypes(included);
        return new ComponentInheritanceSpec(sourceSlot, Mode.allowList, set, Set.of());
    }

    public static ComponentInheritanceSpec inheritExcept(SlotAddress sourceSlot, DataComponentType<?>... excluded) {
        Set<DataComponentType<?>> set = collectTypes(excluded);
        return new ComponentInheritanceSpec(sourceSlot, Mode.denyList, Set.of(), set);
    }

    public static Builder builder(SlotAddress sourceSlot) {
        return new Builder(sourceSlot);
    }

    public ComponentInheritanceSpec withDamagePolicy(DamageTransferPolicy policy) {
        Checks.checkNotNull(policy, "policy");
        return new ComponentInheritanceSpec(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            policy,
            outputOverrides,
            mutations
        );
    }

    public <T> ComponentInheritanceSpec withOverride(DataComponentType<T> type, T value) {
        Checks.checkNotNull(type, "type");
        Checks.checkNotNull(value, "value");
        DataComponentPatch merged = mergePatch(outputOverrides, DataComponentPatch.builder().set(type, value).build());
        return new ComponentInheritanceSpec(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            damagePolicy,
            merged,
            mutations
        );
    }

    public ComponentInheritanceSpec withRemoved(DataComponentType<?> type) {
        Checks.checkNotNull(type, "type");
        DataComponentPatch merged = mergePatch(outputOverrides, DataComponentPatch.builder().remove(type).build());
        return new ComponentInheritanceSpec(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            damagePolicy,
            merged,
            mutations
        );
    }

    public ComponentInheritanceSpec withOutputOverrides(DataComponentPatch patch) {
        Checks.checkNotNull(patch, "patch");
        DataComponentPatch merged = mergePatch(outputOverrides, patch);
        return new ComponentInheritanceSpec(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            damagePolicy,
            merged,
            mutations
        );
    }

    public ComponentInheritanceSpec withMutation(ComponentMutation mutation) {
        Checks.checkNotNull(mutation, "mutation");
        List<ComponentMutation> updated = new ArrayList<>(mutations.size() + 1);
        updated.addAll(mutations);
        updated.add(mutation);
        return new ComponentInheritanceSpec(
            sourceSlot,
            mode,
            includedComponents,
            excludedComponents,
            damagePolicy,
            outputOverrides,
            updated
        );
    }

    /**
     * Returns {@code true} when this upgrade spec can modify the output stack even if the source
     * stack has no custom {@link DataComponentPatch} of its own.
     */
    public boolean hasTargetMutations() {
        return !outputOverrides.isEmpty()
                || !mutations.isEmpty()
                || damagePolicy == DamageTransferPolicy.resetToFull;
    }

    public boolean shouldInherit(DataComponentType<?> type) {
        Checks.checkNotNull(type, "type");
        return switch (mode) {
            case all -> !excludedComponents.contains(type);
            case allowList -> includedComponents.contains(type) && !excludedComponents.contains(type);
            case denyList -> !excludedComponents.contains(type);
        };
    }

    /**
     * Applies inherited data component patches, damage transfer policy, declarative overrides, and
     * custom mutations using an empty {@link ExecutionContext}.
     */
    public ItemStack applyTo(ItemStack source, ItemStack target) {
        return applyTo(source, target, new ExecutionContext());
    }

    /**
     * Applies inherited data component patches from {@code source} onto a copy of {@code target},
     * then applies {@link #damagePolicy()}, {@link #outputOverrides()}, and {@link #mutations()}.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public ItemStack applyTo(ItemStack source, ItemStack target, ExecutionContext context) {
        Checks.checkNotNull(source, "source");
        Checks.checkNotNull(target, "target");
        Checks.checkNotNull(context, "context");
        if (target.isEmpty()) {
            return target.copy();
        }
        ItemStack result = target.copy();

        if (!source.isEmpty()) {
            DataComponentPatch sourcePatch = source.getComponentsPatch();
            if (!sourcePatch.isEmpty()) {
                DataComponentPatch targetPatch = result.getComponentsPatch();
                DataComponentPatch.Builder merged = DataComponentPatch.builder();
                boolean changed = false;

                for (var entry : sourcePatch.entrySet()) {
                    DataComponentType type = entry.getKey();
                    if (type == DataComponents.DAMAGE && damagePolicy != DamageTransferPolicy.preserveRaw) {
                        continue;
                    }
                    if (!shouldInherit(type)) {
                        continue;
                    }
                    if (targetPatch.get(type) != null) {
                        continue;
                    }
                    Optional<?> value = entry.getValue();
                    if (value.isPresent()) {
                        merged.set(type, value.get());
                    } else {
                        merged.remove(type);
                    }
                    changed = true;
                }
                if (changed) {
                    result.applyComponentsAndValidate(merged.build());
                }
            }
            applyDamagePolicy(source, result);
        } else if (damagePolicy == DamageTransferPolicy.resetToFull && result.getDamageValue() > 0) {
            result.setDamageValue(0);
        }

        if (!outputOverrides.isEmpty()) {
            result.applyComponentsAndValidate(outputOverrides);
        }
        for (ComponentMutation mutation : mutations) {
            mutation.apply(source, result, context);
        }
        return result;
    }

    private void applyDamagePolicy(ItemStack source, ItemStack result) {
        if (damagePolicy == DamageTransferPolicy.preserveRaw) {
            return;
        }
        if (damagePolicy == DamageTransferPolicy.resetToFull) {
            if (result.getDamageValue() > 0) {
                result.setDamageValue(0);
            }
            return;
        }
        if (!shouldInherit(DataComponents.DAMAGE)) {
            return;
        }
        int sourceDamage = Math.max(0, source.getDamageValue());
        int targetMax = result.getMaxDamage();
        if (sourceDamage <= 0 || targetMax <= 0) {
            return;
        }
        if (damagePolicy == DamageTransferPolicy.clampToTargetMax) {
            result.setDamageValue(Math.min(sourceDamage, Math.max(0, targetMax - 1)));
        } else if (damagePolicy == DamageTransferPolicy.preserveRatio) {
            int sourceMax = source.getMaxDamage();
            if (sourceMax > 0) {
                int scaled = (int) Math.round((double) sourceDamage * targetMax / sourceMax);
                result.setDamageValue(Math.max(0, Math.min(scaled, Math.max(0, targetMax - 1))));
            }
        }
    }

    private static Set<DataComponentType<?>> collectTypes(DataComponentType<?> @Nullable [] types) {
        Set<DataComponentType<?>> set = new LinkedHashSet<>();
        if (types != null) {
            for (DataComponentType<?> type : types) {
                if (type != null) {
                    set.add(type);
                }
            }
        }
        return set;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static DataComponentPatch mergePatch(DataComponentPatch base, DataComponentPatch overlay) {
        if (base.isEmpty()) {
            return overlay;
        }
        if (overlay.isEmpty()) {
            return base;
        }
        DataComponentPatch.Builder builder = DataComponentPatch.builder();
        for (var entry : base.entrySet()) {
            DataComponentType type = entry.getKey();
            Optional<?> val = entry.getValue();
            if (val.isPresent()) {
                builder.set(type, val.get());
            } else {
                builder.remove(type);
            }
        }
        for (var entry : overlay.entrySet()) {
            DataComponentType type = entry.getKey();
            Optional<?> val = entry.getValue();
            if (val.isPresent()) {
                builder.set(type, val.get());
            } else {
                builder.remove(type);
            }
        }
        return builder.build();
    }

    public static final class Builder {
        private final SlotAddress sourceSlot;
        private Mode mode = Mode.all;
        private final Set<DataComponentType<?>> included = new LinkedHashSet<>();
        private final Set<DataComponentType<?>> excluded = new LinkedHashSet<>();
        private DamageTransferPolicy damagePolicy = DamageTransferPolicy.preserveRaw;
        private DataComponentPatch outputOverrides = DataComponentPatch.EMPTY;
        private final List<ComponentMutation> mutations = new ArrayList<>();

        private Builder(SlotAddress sourceSlot) {
            this.sourceSlot = Checks.checkNotNull(sourceSlot, "sourceSlot");
        }

        public Builder inheritAll() {
            this.mode = Mode.all;
            return this;
        }

        public Builder inheritOnly(DataComponentType<?>... types) {
            this.mode = Mode.allowList;
            this.included.addAll(collectTypes(types));
            return this;
        }

        public Builder inheritExcept(DataComponentType<?>... types) {
            this.mode = Mode.denyList;
            this.excluded.addAll(collectTypes(types));
            return this;
        }

        public Builder damagePolicy(DamageTransferPolicy policy) {
            this.damagePolicy = Checks.checkNotNull(policy, "policy");
            return this;
        }

        public <T> Builder overrideComponent(DataComponentType<T> type, T value) {
            Checks.checkNotNull(type, "type");
            Checks.checkNotNull(value, "value");
            this.outputOverrides = mergePatch(outputOverrides, DataComponentPatch.builder().set(type, value).build());
            return this;
        }

        public Builder removeComponent(DataComponentType<?> type) {
            Checks.checkNotNull(type, "type");
            this.outputOverrides = mergePatch(outputOverrides, DataComponentPatch.builder().remove(type).build());
            return this;
        }

        public Builder outputOverrides(DataComponentPatch patch) {
            this.outputOverrides = mergePatch(outputOverrides, Checks.checkNotNull(patch, "patch"));
            return this;
        }

        public Builder mutate(ComponentMutation mutation) {
            this.mutations.add(Checks.checkNotNull(mutation, "mutation"));
            return this;
        }

        public ComponentInheritanceSpec build() {
            return new ComponentInheritanceSpec(
                sourceSlot,
                mode,
                included,
                excluded,
                damagePolicy,
                outputOverrides,
                mutations
            );
        }
    }
}
