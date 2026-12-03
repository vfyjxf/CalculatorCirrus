package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.core.component.DataComponents;
import org.jspecify.annotations.Nullable;

/**
 * Declares how a recipe repairs a damaged tool/equipment item (e.g., vanilla anvil material repair,
 * crafting/grindstone two-tool combine repair, or modded flat/full repair stations).
 */
public record ToolRepairSpec(
    SlotAddress targetSlot,
    @Nullable SlotAddress materialSlot,
    Mode mode,
    float restoreFraction,
    int restoreFlat,
    float combineBonusFraction,
    boolean preserveComponents,
    boolean stripEnchantments,
    int maxMaterialCount
) {

    public enum Mode {
        /** Restores {@link #restoreFraction()} of max durability (plus {@link #restoreFlat()}) per repair material unit. */
        material,
        /** Combines two damaged tools' remaining durability plus {@link #combineBonusFraction()} bonus. */
        combine,
        /** Restores a fixed {@link #restoreFlat()} durability points regardless of max durability. */
        flat,
        /** Fully restores durability to 0 damage. */
        full
    }

    public ToolRepairSpec {
        Checks.checkNotNull(targetSlot, "targetSlot");
        Checks.checkNotNull(mode, "mode");
        restoreFraction = Math.max(0.0f, Math.min(1.0f, restoreFraction));
        restoreFlat = Math.max(0, restoreFlat);
        combineBonusFraction = Math.max(0.0f, Math.min(1.0f, combineBonusFraction));
        maxMaterialCount = Math.max(1, maxMaterialCount);
    }

    /**
     * Vanilla anvil material repair: each repair material restores 25% of max durability (up to 4 units),
     * preserving enchantments and other item components while recomputing damage.
     */
    public static ToolRepairSpec vanillaAnvilMaterial(SlotAddress targetSlot, SlotAddress materialSlot) {
        return new ToolRepairSpec(targetSlot, materialSlot, Mode.material, 0.25f, 0, 0.0f, true, false, 4);
    }

    /**
     * Generic material repair restoring {@code restoreFraction} of max durability per material unit.
     */
    public static ToolRepairSpec materialRepair(
        SlotAddress targetSlot,
        @Nullable SlotAddress materialSlot,
        float restoreFraction,
        boolean preserveComponents,
        int maxMaterialCount
    ) {
        return new ToolRepairSpec(
            targetSlot,
            materialSlot,
            Mode.material,
            restoreFraction,
            0,
            0.0f,
            preserveComponents,
            false,
            maxMaterialCount
        );
    }

    /**
     * Two-tool combine repair (e.g., crafting table or grindstone) with optional enchantment stripping.
     */
    public static ToolRepairSpec combineRepair(
        SlotAddress targetSlot,
        @Nullable SlotAddress secondaryToolSlot,
        float combineBonusFraction,
        boolean stripEnchantments
    ) {
        return new ToolRepairSpec(
            targetSlot,
            secondaryToolSlot,
            Mode.combine,
            0.0f,
            0,
            combineBonusFraction,
            !stripEnchantments,
            stripEnchantments,
            1
        );
    }

    /**
     * Flat durability repair (restores a fixed number of durability points).
     */
    public static ToolRepairSpec flatRepair(
        SlotAddress targetSlot,
        @Nullable SlotAddress materialSlot,
        int restoreFlat,
        boolean preserveComponents
    ) {
        return new ToolRepairSpec(
            targetSlot,
            materialSlot,
            Mode.flat,
            0.0f,
            Math.max(1, restoreFlat),
            0.0f,
            preserveComponents,
            false,
            1
        );
    }

    /**
     * Full durability restoration (resets damage to 0).
     */
    public static ToolRepairSpec fullRepair(SlotAddress targetSlot, boolean preserveComponents) {
        return new ToolRepairSpec(
            targetSlot,
            null,
            Mode.full,
            1.0f,
            0,
            0.0f,
            preserveComponents,
            false,
            1
        );
    }

    /**
     * Computes how many durability points are restored per single material unit (for {@link Mode#material})
     * or for the base operation.
     */
    public int restoredPerUnit(int maxDamage) {
        if (maxDamage <= 0) {
            return 0;
        }
        return switch (mode) {
            case full -> maxDamage;
            case flat -> Math.min(maxDamage, restoreFlat);
            case material -> {
                int fractional = Math.max(restoreFraction > 0f ? 1 : 0, (int) Math.floor(maxDamage * restoreFraction));
                yield Math.min(maxDamage, fractional + restoreFlat);
            }
            case combine -> Math.min(maxDamage, (int) Math.floor(maxDamage * combineBonusFraction) + restoreFlat);
        };
    }

    /**
     * Computes the resulting {@code DataComponents.DAMAGE} value after applying this repair to a
     * tool with {@code maxDamage} and {@code currentDamage}.
     */
    public int computeResultDamage(int maxDamage, int currentDamage, int materialUnits, int secondaryRemaining) {
        if (maxDamage <= 0 || currentDamage <= 0) {
            return 0;
        }
        int clampedCurrent = Math.min(maxDamage, currentDamage);
        return switch (mode) {
            case full -> 0;
            case flat -> Math.max(0, clampedCurrent - restoreFlat);
            case material -> {
                int perUnit = restoredPerUnit(maxDamage);
                int units = Math.max(1, Math.min(maxMaterialCount, materialUnits));
                yield Math.max(0, clampedCurrent - perUnit * units);
            }
            case combine -> {
                int primaryRemaining = Math.max(0, maxDamage - clampedCurrent);
                int bonus = (int) Math.floor(maxDamage * combineBonusFraction) + restoreFlat;
                int totalRemaining = Math.min(maxDamage, primaryRemaining + Math.max(0, secondaryRemaining) + bonus);
                yield Math.max(0, maxDamage - totalRemaining);
            }
        };
    }

    /**
     * Computes how many repair material units are needed to fully repair {@code currentDamage},
     * clamped to {@code [1, maxMaterialCount]}.
     */
    public int requiredMaterialUnits(int maxDamage, int currentDamage) {
        if (mode != Mode.material || maxDamage <= 0 || currentDamage <= 0) {
            return 1;
        }
        int perUnit = restoredPerUnit(maxDamage);
        if (perUnit <= 0) {
            return 1;
        }
        int needed = (currentDamage + perUnit - 1) / perUnit;
        return Math.max(1, Math.min(maxMaterialCount, needed));
    }

    /**
     * Derives the matching {@link ComponentInheritanceSpec} for the repaired output so downstream
     * {@code componentInheritance} preserves/strips the appropriate components while delegating
     * damage computation to the repair projection.
     */
    public ComponentInheritanceSpec toInheritanceSpec() {
        if (!preserveComponents && !stripEnchantments) {
            return ComponentInheritanceSpec.inheritOnly(targetSlot)
                    .withDamagePolicy(ComponentInheritanceSpec.DamageTransferPolicy.resetToFull);
        }
        ComponentInheritanceSpec base = stripEnchantments
                ? ComponentInheritanceSpec.inheritExcept(targetSlot, DataComponents.DAMAGE, DataComponents.ENCHANTMENTS)
                : ComponentInheritanceSpec.inheritExcept(targetSlot, DataComponents.DAMAGE);
        return base.withDamagePolicy(ComponentInheritanceSpec.DamageTransferPolicy.resetToFull);
    }
}
