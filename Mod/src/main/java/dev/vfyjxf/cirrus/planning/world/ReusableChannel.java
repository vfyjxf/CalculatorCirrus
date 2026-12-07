package dev.vfyjxf.cirrus.planning.world;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import net.minecraft.tags.TagKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Unified abstraction for reusable crafting channels — machines, non-consumed catalysts/tools,
 * reusable containers, and replication seeds — with first-class timing and parallelism metadata
 * supporting both single-craft unlock planning and future continuous throughput/rate planning.
 */
public sealed interface ReusableChannel
        permits ReusableChannel.MachineChannel,
        ReusableChannel.CatalystChannel,
        ReusableChannel.ContainerChannel,
        ReusableChannel.SeedChannel {

    /**
     * Strongly-typed canonical channel identity (never a raw untyped string).
     */
    sealed interface ChannelKey extends Comparable<ChannelKey>
            permits MachineChannelKey, CatalystChannelKey, ContainerChannelKey, SeedChannelKey {

        int kindOrder();
    }

    record MachineChannelKey(MachineCapabilityId capability) implements ChannelKey {
        public MachineChannelKey {
            Objects.requireNonNull(capability, "capability");
        }

        @Override
        public int kindOrder() {
            return 0;
        }

        @Override
        public int compareTo(ChannelKey other) {
            int c = Integer.compare(kindOrder(), other.kindOrder());
            if (c != 0) return c;
            return capability.compareTo(((MachineChannelKey) other).capability);
        }
    }

    record CatalystChannelKey(Optional<TagKey<?>> tag, List<ComponentStackKey> candidates) implements ChannelKey {
        public CatalystChannelKey {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(candidates, "candidates");
            List<ComponentStackKey> sorted = new ArrayList<>(candidates);
            Collections.sort(sorted);
            candidates = List.copyOf(sorted);
        }

        @Override
        public int kindOrder() {
            return 1;
        }

        @Override
        public int compareTo(ChannelKey other) {
            int c = Integer.compare(kindOrder(), other.kindOrder());
            if (c != 0) return c;
            CatalystChannelKey o = (CatalystChannelKey) other;
            if (tag.isPresent() != o.tag.isPresent()) {
                return tag.isPresent() ? -1 : 1;
            }
            if (tag.isPresent()) {
                c = tag.get().location().compareTo(o.tag.get().location());
                if (c != 0) return c;
            }
            int min = Math.min(candidates.size(), o.candidates.size());
            for (int i = 0; i < min; i++) {
                c = candidates.get(i).compareTo(o.candidates.get(i));
                if (c != 0) return c;
            }
            return Integer.compare(candidates.size(), o.candidates.size());
        }
    }

    record ContainerChannelKey(ComponentStackKey container) implements ChannelKey {
        public ContainerChannelKey {
            Objects.requireNonNull(container, "container");
        }

        @Override
        public int kindOrder() {
            return 2;
        }

        @Override
        public int compareTo(ChannelKey other) {
            int c = Integer.compare(kindOrder(), other.kindOrder());
            if (c != 0) return c;
            return container.compareTo(((ContainerChannelKey) other).container);
        }
    }

    record SeedChannelKey(ComponentStackKey seed) implements ChannelKey {
        public SeedChannelKey {
            Objects.requireNonNull(seed, "seed");
        }

        @Override
        public int kindOrder() {
            return 3;
        }

        @Override
        public int compareTo(ChannelKey other) {
            int c = Integer.compare(kindOrder(), other.kindOrder());
            if (c != 0) return c;
            return seed.compareTo(((SeedChannelKey) other).seed);
        }
    }

    /**
     * Demand specification linking a recipe branch's channel requirement to timing and parallelism.
     */
    record ChannelDemandSpec(long requiredUnitsPerCraft, long durationTicks, int parallelism) {
        public static final ChannelDemandSpec unitInstant = new ChannelDemandSpec(1L, 0L, 1);

        public ChannelDemandSpec {
            if (requiredUnitsPerCraft <= 0L) {
                throw new IllegalArgumentException("requiredUnitsPerCraft must be > 0");
            }
            durationTicks = Math.max(0L, durationTicks);
            parallelism = Math.max(1, parallelism);
        }

        public long requiredCount(PlanningMode mode) {
            Objects.requireNonNull(mode, "mode");
            return switch (mode) {
                case PlanningMode.SingleCraft ignored -> requiredUnitsPerCraft;
                case PlanningMode.TargetThroughputRate rate -> {
                    if (durationTicks <= 0L || rate.craftsPerSecond() <= 0.0) {
                        yield requiredUnitsPerCraft;
                    }
                    double occupancy = rate.craftsPerSecond() * (durationTicks / 20.0);
                    long parallelChannels = (long) Math.ceil(occupancy / (double) parallelism);
                    yield Math.max(requiredUnitsPerCraft, parallelChannels);
                }
            };
        }
    }

    /**
     * Distinguishes one-shot craft unlock planning from future continuous factory throughput planning.
     */
    sealed interface PlanningMode permits PlanningMode.SingleCraft, PlanningMode.TargetThroughputRate {
        SingleCraft singleCraft = new SingleCraft();

        record SingleCraft() implements PlanningMode {}

        record TargetThroughputRate(double craftsPerSecond) implements PlanningMode {
            public TargetThroughputRate {
                if (!Double.isFinite(craftsPerSecond) || craftsPerSecond < 0.0) {
                    throw new IllegalArgumentException("craftsPerSecond must be finite and >= 0");
                }
            }
        }
    }

    ChannelKey key();

    ChannelDemandSpec demandSpec();

    List<ComponentStackKey> candidateItems();

    default long requiredCount(PlanningMode mode) {
        return demandSpec().requiredCount(mode);
    }

    default long requiredCountForBatches(PlanningMode mode, long batches) {
        return requiredCount(mode);
    }

    record MachineChannel(
        MachineCapabilityId capability,
        List<MachineEntry> compatibleMachines,
        ChannelDemandSpec demandSpec
    ) implements ReusableChannel {
        public MachineChannel {
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(compatibleMachines, "compatibleMachines");
            Objects.requireNonNull(demandSpec, "demandSpec");
            compatibleMachines = List.copyOf(compatibleMachines);
        }

        @Override
        public ChannelKey key() {
            return new MachineChannelKey(capability);
        }

        @Override
        public List<ComponentStackKey> candidateItems() {
            List<ComponentStackKey> items = new ArrayList<>(compatibleMachines.size());
            for (MachineEntry entry : compatibleMachines) {
                entry.contentKey().ifPresent(items::add);
            }
            return List.copyOf(items);
        }
    }

    record CatalystChannel(
        Optional<TagKey<?>> tag,
        List<ComponentStackKey> candidates,
        int durabilityCostPerBatch,
        int maxDurability,
        ChannelDemandSpec demandSpec,
        SlotMatchMode matchMode
    ) implements ReusableChannel {
        public CatalystChannel(
            Optional<TagKey<?>> tag,
            List<ComponentStackKey> candidates,
            int durabilityCostPerBatch,
            int maxDurability,
            ChannelDemandSpec demandSpec
        ) {
            this(
                tag,
                candidates,
                durabilityCostPerBatch,
                maxDurability,
                demandSpec,
                inferMatchMode(candidates)
            );
        }

        public CatalystChannel {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(candidates, "candidates");
            Objects.requireNonNull(demandSpec, "demandSpec");
            Objects.requireNonNull(matchMode, "matchMode");
            candidates = List.copyOf(candidates);
            durabilityCostPerBatch = Math.max(0, durabilityCostPerBatch);
            maxDurability = Math.max(0, maxDurability);
        }

        private static SlotMatchMode inferMatchMode(List<ComponentStackKey> candidates) {
            for (ComponentStackKey c : candidates) {
                if (c.hasComponents()) {
                    return SlotMatchMode.identityAndComponent;
                }
            }
            return SlotMatchMode.identity;
        }

        @Override
        public ChannelKey key() {
            return new CatalystChannelKey(tag, candidates);
        }

        @Override
        public List<ComponentStackKey> candidateItems() {
            return candidates;
        }

        public boolean consumesDurability() {
            return durabilityCostPerBatch > 0 && maxDurability > 0;
        }

        public double durabilityDepletionPerBatch() {
            return consumesDurability() ? (double) durabilityCostPerBatch / (double) maxDurability : 0.0;
        }

        @Override
        public long requiredCountForBatches(PlanningMode mode, long batches) {
            long base = requiredCount(mode);
            if (!consumesDurability() || batches <= 0L) {
                return base;
            }
            long totalDurability = batches > Long.MAX_VALUE / durabilityCostPerBatch
                    ? Long.MAX_VALUE
                    : batches * (long) durabilityCostPerBatch;
            long toolsForDurability = (totalDurability + maxDurability - 1L) / maxDurability;
            return Math.max(base, toolsForDurability);
        }
    }

    record ContainerChannel(
        ComponentStackKey container,
        ChannelDemandSpec demandSpec,
        SlotMatchMode matchMode
    ) implements ReusableChannel {
        public ContainerChannel(ComponentStackKey container, ChannelDemandSpec demandSpec) {
            this(
                container,
                demandSpec,
                container.hasComponents() ? SlotMatchMode.identityAndComponent : SlotMatchMode.identity
            );
        }

        public ContainerChannel {
            Objects.requireNonNull(container, "container");
            Objects.requireNonNull(demandSpec, "demandSpec");
            Objects.requireNonNull(matchMode, "matchMode");
        }

        @Override
        public ChannelKey key() {
            return new ContainerChannelKey(container);
        }

        @Override
        public List<ComponentStackKey> candidateItems() {
            return List.of(container);
        }
    }

    record SeedChannel(
        ComponentStackKey seed,
        long minSeedCount,
        ChannelDemandSpec demandSpec
    ) implements ReusableChannel {
        public SeedChannel {
            Objects.requireNonNull(seed, "seed");
            Objects.requireNonNull(demandSpec, "demandSpec");
            if (minSeedCount <= 0L) {
                throw new IllegalArgumentException("minSeedCount must be > 0");
            }
        }

        @Override
        public ChannelKey key() {
            return new SeedChannelKey(seed);
        }

        @Override
        public List<ComponentStackKey> candidateItems() {
            return List.of(seed);
        }
    }
}
