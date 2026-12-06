package dev.vfyjxf.cirrus.planning.world;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;

import java.util.Objects;
import java.util.Set;

/**
 * Resolved availability state of a {@link ReusableChannel} inside a {@link ResolvedWorldView},
 * computed once via the forward stratified Channel Unlock Frontier.
 */
public sealed interface ChannelStatus
        permits ChannelStatus.Owned, ChannelStatus.Provisionable, ChannelStatus.Unbootstrappable {

    enum UnbootstrappableReason {
        /** Strategy explicitly forbids building new channels ({@code allowBuildNewChannels == false}). */
        buildingDisallowed,
        /** None of the channel's concrete machines/items have any active producer in the graph. */
        unproducibleItem,
        /** Circular bootstrap dependency (self-dependency M -> M or mutual interlock M1 <-> M2). */
        selfOrMutualInterlock
    }

    boolean isUsable();

    boolean isOwned();

    record Owned(int ownedCount, boolean inferredFromInventory) implements ChannelStatus {
        public Owned {
            if (ownedCount <= 0) {
                throw new IllegalArgumentException("ownedCount must be > 0");
            }
        }

        @Override
        public boolean isUsable() {
            return true;
        }

        @Override
        public boolean isOwned() {
            return true;
        }
    }

    record Provisionable(
        int bootstrapTier,
        Set<ChannelKey> prerequisiteChannels,
        double estimatedSetupCost,
        ComponentStackKey cheapestItem,
        boolean worldConstructible
    ) implements ChannelStatus {
        public Provisionable(
            int bootstrapTier,
            Set<ChannelKey> prerequisiteChannels,
            double estimatedSetupCost,
            ComponentStackKey cheapestItem
        ) {
            this(bootstrapTier, prerequisiteChannels, estimatedSetupCost, cheapestItem, false);
        }

        public Provisionable {
            Objects.requireNonNull(prerequisiteChannels, "prerequisiteChannels");
            Objects.requireNonNull(cheapestItem, "cheapestItem");
            prerequisiteChannels = Set.copyOf(prerequisiteChannels);
            if (bootstrapTier < 1) {
                throw new IllegalArgumentException("bootstrapTier must be >= 1");
            }
        }

        @Override
        public boolean isUsable() {
            return true;
        }

        @Override
        public boolean isOwned() {
            return false;
        }
    }

    record Unbootstrappable(
        UnbootstrappableReason reason,
        Set<ChannelKey> blockingChannels
    ) implements ChannelStatus {
        public Unbootstrappable {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(blockingChannels, "blockingChannels");
            blockingChannels = Set.copyOf(blockingChannels);
        }

        @Override
        public boolean isUsable() {
            return false;
        }

        @Override
        public boolean isOwned() {
            return false;
        }
    }
}
