package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic, fully verified execution DAG emitted by Stage 3.
 *
 * <p>All steps are topologically ordered with integer batch counts: facility provisioning steps
 * (Tier 1 .. Tier K) execute strictly before the recipes that depend on those channels, and
 * opportunistic stock/byproduct consumption is reconciled deterministically with zero rollback.
 */
public record ExecutionGraph(
    List<ScheduledStep> steps,
    List<ChannelProvisionPlan> provisionedChannels,
    Map<ComponentStackKey, Long> totalBaseAcquisitions,
    Map<ComponentStackKey, Long> totalStockConsumed,
    Map<ComponentStackKey, Long> totalSurplusByproducts
) {

    public enum ExecutionPhase {
        /** Stage 2 one-shot facility / catalyst / seed provisioning. */
        facilityProvisioning,
        /** Stage 1 consumable material production for the primary target. */
        primaryProduction
    }

    public record ChannelProvisionPlan(
        ReusableChannel channel,
        ComponentStackKey itemBuilt,
        long quantityToBuild,
        int bootstrapTier,
        List<ReusableChannel> additionalUnlockedChannels,
        boolean worldConstructible
    ) {
        public ChannelProvisionPlan(
            ReusableChannel channel,
            ComponentStackKey itemBuilt,
            long quantityToBuild,
            int bootstrapTier
        ) {
            this(channel, itemBuilt, quantityToBuild, bootstrapTier, List.of(), false);
        }

        public ChannelProvisionPlan(
            ReusableChannel channel,
            ComponentStackKey itemBuilt,
            long quantityToBuild,
            int bootstrapTier,
            List<ReusableChannel> additionalUnlockedChannels
        ) {
            this(channel, itemBuilt, quantityToBuild, bootstrapTier, additionalUnlockedChannels, false);
        }

        public ChannelProvisionPlan {
            Objects.requireNonNull(channel, "channel");
            Objects.requireNonNull(itemBuilt, "itemBuilt");
            Objects.requireNonNull(additionalUnlockedChannels, "additionalUnlockedChannels");
            if (quantityToBuild <= 0L) {
                throw new IllegalArgumentException("quantityToBuild must be > 0");
            }
            if (bootstrapTier < 1) {
                throw new IllegalArgumentException("bootstrapTier must be >= 1");
            }
            additionalUnlockedChannels = List.copyOf(additionalUnlockedChannels);
        }
    }

    public sealed interface ScheduledStep
            permits AcquireBaseStep, ConsumeStockStep, StockOverlayStep, CraftBatchStep, ProvisionChannelStep {

        int stepIndex();

        ExecutionPhase phase();
    }

    public record AcquireBaseStep(
        int stepIndex,
        ExecutionPhase phase,
        ComponentStackKey resource,
        long amount
    ) implements ScheduledStep {
        public AcquireBaseStep {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(resource, "resource");
            if (amount <= 0L) {
                throw new IllegalArgumentException("AcquireBaseStep amount must be > 0");
            }
        }
    }

    public record ConsumeStockStep(
        int stepIndex,
        ExecutionPhase phase,
        ComponentStackKey resource,
        long amount
    ) implements ScheduledStep {
        public ConsumeStockStep {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(resource, "resource");
            if (amount <= 0L) {
                throw new IllegalArgumentException("ConsumeStockStep amount must be > 0");
            }
        }
    }

    public enum StockOverlayKind {
        packingStockUnpack,
        stockWakeup,
        stockVariantConvert
    }

    public record StockOverlayStep(
        int stepIndex,
        ExecutionPhase phase,
        StockOverlayKind overlayKind,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        long batches,
        Map<ComponentStackKey, Long> consumedInputs,
        Map<ComponentStackKey, Long> producedOutputs
    ) implements ScheduledStep {
        public StockOverlayStep {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(overlayKind, "overlayKind");
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(consumedInputs, "consumedInputs");
            Objects.requireNonNull(producedOutputs, "producedOutputs");
            if (batches <= 0L) {
                throw new IllegalArgumentException("StockOverlayStep batches must be > 0");
            }
            consumedInputs = Collections.unmodifiableMap(new LinkedHashMap<>(consumedInputs));
            producedOutputs = Collections.unmodifiableMap(new LinkedHashMap<>(producedOutputs));
        }
    }

    public record CraftBatchStep(
        int stepIndex,
        ExecutionPhase phase,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        long batches,
        Map<ComponentStackKey, Long> consumedInputs,
        Map<ComponentStackKey, Long> producedOutputs,
        Map<ComponentStackKey, Long> carrierReturnByproducts,
        List<ReusableChannel> requiredChannels,
        long durationTicksPerBatch,
        long energyFePerBatch
    ) implements ScheduledStep {
        public CraftBatchStep {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(consumedInputs, "consumedInputs");
            Objects.requireNonNull(producedOutputs, "producedOutputs");
            Objects.requireNonNull(carrierReturnByproducts, "carrierReturnByproducts");
            Objects.requireNonNull(requiredChannels, "requiredChannels");
            if (batches <= 0L) {
                throw new IllegalArgumentException("CraftBatchStep batches must be > 0");
            }
            consumedInputs = Collections.unmodifiableMap(new LinkedHashMap<>(consumedInputs));
            producedOutputs = Collections.unmodifiableMap(new LinkedHashMap<>(producedOutputs));
            carrierReturnByproducts = Collections.unmodifiableMap(new LinkedHashMap<>(carrierReturnByproducts));
            requiredChannels = List.copyOf(requiredChannels);
        }
    }

    public record ProvisionChannelStep(
        int stepIndex,
        ReusableChannel channel,
        ComponentStackKey itemConsumed,
        long count,
        int bootstrapTier,
        List<ReusableChannel> additionalUnlockedChannels,
        boolean worldConstructible
    ) implements ScheduledStep {
        public ProvisionChannelStep(
            int stepIndex,
            ReusableChannel channel,
            ComponentStackKey itemConsumed,
            long count,
            int bootstrapTier
        ) {
            this(stepIndex, channel, itemConsumed, count, bootstrapTier, List.of(), false);
        }

        public ProvisionChannelStep(
            int stepIndex,
            ReusableChannel channel,
            ComponentStackKey itemConsumed,
            long count,
            int bootstrapTier,
            List<ReusableChannel> additionalUnlockedChannels
        ) {
            this(stepIndex, channel, itemConsumed, count, bootstrapTier, additionalUnlockedChannels, false);
        }

        public ProvisionChannelStep {
            Objects.requireNonNull(channel, "channel");
            Objects.requireNonNull(itemConsumed, "itemConsumed");
            Objects.requireNonNull(additionalUnlockedChannels, "additionalUnlockedChannels");
            if (count <= 0L) {
                throw new IllegalArgumentException("ProvisionChannelStep count must be > 0");
            }
            if (bootstrapTier < 1) {
                throw new IllegalArgumentException("bootstrapTier must be >= 1");
            }
            additionalUnlockedChannels = List.copyOf(additionalUnlockedChannels);
        }

        @Override
        public ExecutionPhase phase() {
            return ExecutionPhase.facilityProvisioning;
        }
    }

    public ExecutionGraph {
        Objects.requireNonNull(steps, "steps");
        Objects.requireNonNull(provisionedChannels, "provisionedChannels");
        Objects.requireNonNull(totalBaseAcquisitions, "totalBaseAcquisitions");
        Objects.requireNonNull(totalStockConsumed, "totalStockConsumed");
        Objects.requireNonNull(totalSurplusByproducts, "totalSurplusByproducts");
        steps = List.copyOf(steps);
        provisionedChannels = List.copyOf(provisionedChannels);
        totalBaseAcquisitions = Collections.unmodifiableMap(new LinkedHashMap<>(totalBaseAcquisitions));
        totalStockConsumed = Collections.unmodifiableMap(new LinkedHashMap<>(totalStockConsumed));
        totalSurplusByproducts = Collections.unmodifiableMap(new LinkedHashMap<>(totalSurplusByproducts));
    }
}
