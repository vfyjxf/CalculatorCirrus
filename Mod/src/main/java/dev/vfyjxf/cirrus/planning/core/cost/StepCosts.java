package dev.vfyjxf.cirrus.planning.core.cost;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedLine;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedRecipeCapability;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class StepCosts {

    public static final CostVector freeBaseCost = new CostVector(0.0, 0.0, 0.0, 0.0, 0.1);
    public static final CostVector convertCost = new CostVector(1.0, 0.0, 0.0, 0.0, 0.5);

    private StepCosts() {}

    public static double unitScale(@Nullable ComponentStackKey resource) {
        if (resource == null) {
            return 1.0;
        }
        return (double) Math.max(1L, resource.stackType().quantity());
    }

    public static CostVector acquireCost(AcquisitionOption opt, long quantity, boolean treatedAsFreeBase) {
        return acquireCost(null, opt, quantity, treatedAsFreeBase);
    }

    public static CostVector acquireCost(
        @Nullable ComponentStackKey resource,
        AcquisitionOption opt,
        long quantity,
        boolean treatedAsFreeBase
    ) {
        if (treatedAsFreeBase) {
            return freeBaseCost;
        }
        double q = Math.max(0L, quantity) / unitScale(resource);
        double active = opt.fixedTripHumanSeconds() + q * opt.humanSecondsPerUnit();
        double p = q * opt.passiveSecondsPerUnit();
        double s = q * opt.scarcityPerUnit();
        if (opt.kind() == AcquisitionKind.manualGather) {
            return new CostVector(0.0, active, p, 0.0, s, 1.5);
        }
        return new CostVector(active, 0.0, p, 0.0, s, 0.5);
    }

    public static CostVector acquireUnitEstimate(AcquisitionOption opt, long demandScale, boolean treatedAsFreeBase) {
        return acquireUnitEstimate(null, opt, demandScale, treatedAsFreeBase);
    }

    public static CostVector acquireUnitEstimate(
        @Nullable ComponentStackKey resource,
        AcquisitionOption opt,
        long demandScale,
        boolean treatedAsFreeBase
    ) {
        if (treatedAsFreeBase) {
            return freeBaseCost;
        }
        double invScale = 1.0 / unitScale(resource);
        double scale = Math.max(1L, demandScale);
        double active = (opt.fixedTripHumanSeconds() / scale + opt.humanSecondsPerUnit()) * invScale;
        double p = opt.passiveSecondsPerUnit() * invScale;
        double s = opt.scarcityPerUnit() * invScale;
        if (opt.kind() == AcquisitionKind.manualGather) {
            return new CostVector(0.0, active, p, 0.0, s, (1.5 / scale) * invScale);
        }
        return new CostVector(active, 0.0, p, 0.0, s, (0.5 / scale) * invScale);
    }

    public static CostVector linePullCost(AutomatedLine line, long quantity) {
        long unbuffered = Math.max(0L, quantity - line.bufferedStock());
        double ratePerSec = line.throughputPerMinute() / 60.0;
        double p = unbuffered > 0L && ratePerSec > 0.0 ? unbuffered / ratePerSec : 0.0;
        return new CostVector(line.humanAttentionSecondsPerPull(), p, 0.0, 0.0, 0.2);
    }

    public static CostVector craftCost(
        CompiledRecipe recipe,
        long batches,
        Optional<MachineEntry> chosenMachine,
        boolean executedByAutomation,
        FacilitySnapshot facilities,
        CostMetadataProvider meta
    ) {
        double[] hpf = new double[3];
        craftCostInto(recipe, batches, chosenMachine, executedByAutomation, facilities, meta, hpf);
        return new CostVector(hpf[0], hpf[1], 0.0, 0.0, hpf[2]);
    }

    /**
     * Zero-allocation variant of {@link #craftCost} writing {@code [humanActiveSeconds,
     * passiveWaitSeconds, cognitiveFriction]} into {@code outHpf[0..2]}.
     */
    public static void craftCostInto(
        CompiledRecipe recipe,
        long batches,
        Optional<MachineEntry> chosenMachine,
        boolean executedByAutomation,
        FacilitySnapshot facilities,
        CostMetadataProvider meta,
        double[] outHpf
    ) {
        Namespace systemId = recipe.key().systemId();
        Set<Namespace> systemTags = recipe.systemTags();

        if (executedByAutomation) {
            Optional<AutomatedRecipeCapability> autoCap = facilities.automatedRecipe(recipe.key());
            double passivePerBatch = autoCap.map(AutomatedRecipeCapability::passiveSecondsPerBatch).orElseGet(
                () -> meta.estimatePassiveSecondsPerBatch(systemId, systemTags, chosenMachine, recipe.recipeValues())
            );
            int parallel = autoCap.map(AutomatedRecipeCapability::parallelCrafters).orElse(4);
            long waves = SafeMath.ceilDiv(batches, Math.max(1, parallel));
            outHpf[0] = 0.5;
            outHpf[1] = waves * passivePerBatch;
            outHpf[2] = 0.3;
            return;
        }

        OwnedMachineGroup ownedGroup = resolveOwnedGroup(recipe, chosenMachine, facilities);
        double hBase;
        double passivePerBatch = meta.estimatePassiveSecondsPerBatch(
            systemId,
            systemTags,
            chosenMachine,
            recipe.recipeValues()
        );
        if (ownedGroup != null && ownedGroup.automatedFeeding()) {
            hBase = 1.0;
        } else {
            double hPerBatch = meta.estimateHumanSecondsPerBatch(systemId, systemTags, chosenMachine, false);
            long normalizedBatches = normalizeHumanCraftBatches(recipe, batches);
            long effBatches = Math.min(normalizedBatches, 64L);
            double factor = effBatches > 1L ? (1.0 + Math.log(effBatches)) / effBatches : 1.0;
            hBase = effBatches * hPerBatch * factor;
            if (normalizedBatches > 64L) {
                long extraStacks = SafeMath.ceilDiv(normalizedBatches - 64L, 64L);
                hBase += extraStacks * (hPerBatch * 2.0);
            }
        }
        int machineCount = ownedGroup != null ? Math.max(1, ownedGroup.count()) : 1;
        double speed = ownedGroup != null ? ownedGroup.passiveSpeedMultiplier() : 1.0;
        long waves = SafeMath.ceilDiv(batches, machineCount);
        outHpf[0] = hBase;
        outHpf[1] = (waves * passivePerBatch) / speed;
        outHpf[2] = 1.0;
    }

    /**
     * Converts raw sub-unit fluid/chemical batch counts (e.g. 1 mB/batch continuous machine recipes)
     * into standard-unit equivalent batches (e.g. per bucket = 1000 mB) for manual-handling effort,
     * leaving item recipes (stackType.quantity == 1) completely unchanged.
     */
    private static long normalizeHumanCraftBatches(CompiledRecipe recipe, long batches) {
        var outputs = recipe.outputs();
        if (batches <= 1L || outputs.isEmpty()) {
            return batches;
        }
        long maxScaleDivisor = 1L;
        for (int i = 0, n = outputs.size(); i < n; i++) {
            var out = outputs.get(i);
            long stdUnit = out.resource().stackType().quantity();
            if (stdUnit <= 1L) {
                return batches;
            }
            long perBatch = Math.max(1L, out.amountPerBatch());
            if (perBatch < stdUnit) {
                long divisor = stdUnit / perBatch;
                if (divisor > maxScaleDivisor) {
                    maxScaleDivisor = divisor;
                }
            }
        }
        return maxScaleDivisor > 1L ? SafeMath.ceilDiv(batches, maxScaleDivisor) : batches;
    }

    public static double provisionMachineScalar(
        MachineEntry machine,
        Namespace systemId,
        Set<Namespace> systemTags,
        int countToBuild,
        CostMetadataProvider meta,
        CostWeights weights
    ) {
        int c = Math.max(1, countToBuild);
        double h = c * meta.estimateMachineSetupHumanSeconds(machine, systemId, systemTags);
        double k = c * meta.estimateMachineSetupCapital(machine, systemId, systemTags);
        return weights.humanActiveWeight() * h
                + weights.machineSetupWeight() * (k * weights.capitalToSeconds())
                + weights.cognitiveFrictionWeight() * (3.0 * c * weights.stepToSeconds());
    }

    public static CostVector provisionMachineCost(
        MachineEntry machine,
        Namespace systemId,
        Set<Namespace> systemTags,
        int countToBuild,
        CostMetadataProvider meta
    ) {
        int c = Math.max(1, countToBuild);
        double h = c * meta.estimateMachineSetupHumanSeconds(machine, systemId, systemTags);
        double k = c * meta.estimateMachineSetupCapital(machine, systemId, systemTags);
        return new CostVector(h, 0.0, k, 0.0, 3.0 * c);
    }

    public static CostVector provisionMachineCost(
        MachineEntry machine,
        Namespace systemId,
        int countToBuild,
        CostMetadataProvider meta
    ) {
        return provisionMachineCost(machine, systemId, Set.of(), countToBuild, meta);
    }

    public static CostVector setupLineCost(
        Namespace systemId,
        Set<Namespace> systemTags,
        MachineCapabilityId capability,
        CostMetadataProvider meta
    ) {
        double h = meta.estimateLineSetupHumanSeconds(systemId, systemTags, capability);
        double k = meta.estimateLineSetupCapital(systemId, systemTags, capability);
        return new CostVector(h, 0.0, k, 0.0, 3.0);
    }

    public static CostVector setupLineCost(Namespace systemId, MachineCapabilityId capability, CostMetadataProvider meta) {
        return setupLineCost(systemId, Set.of(), capability, meta);
    }

    public static CostVector cycleLoopCost(List<CraftStep> singleIterationTemplate, long iterations) {
        CostVector oneIter = CostVector.zero;
        for (CraftStep step : singleIterationTemplate) {
            oneIter = oneIter.addSerial(step.stepCost());
        }
        return oneIter.scaleLinear(Math.max(1L, iterations));
    }

    private static @Nullable OwnedMachineGroup resolveOwnedGroup(
        CompiledRecipe recipe,
        Optional<MachineEntry> chosenMachine,
        FacilitySnapshot facilities
    ) {
        List<OwnedMachineGroup> owned = facilities.ownedMachines();
        if (owned.isEmpty()) {
            return null;
        }
        if (chosenMachine.isPresent()) {
            MachineEntry m = chosenMachine.get();
            for (int i = 0, n = owned.size(); i < n; i++) {
                OwnedMachineGroup g = owned.get(i);
                if (g.count() > 0 && (g.machine().equals(m) || g.machine().matches(m))) {
                    return g;
                }
            }
        }
        if (recipe.machineRequirement().capabilityId().isPresent()) {
            MachineCapabilityId cap = recipe.machineRequirement().capabilityId().get();
            OwnedMachineGroup best = null;
            for (int i = 0, n = owned.size(); i < n; i++) {
                OwnedMachineGroup g = owned.get(i);
                if (g.count() > 0 && g.capability().equals(cap)) {
                    if (best == null || g.passiveSpeedMultiplier() > best.passiveSpeedMultiplier()) {
                        best = g;
                    }
                }
            }
            return best;
        }
        return null;
    }
}
