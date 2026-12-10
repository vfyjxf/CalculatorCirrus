package dev.vfyjxf.cirrus.planning.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * Composable, transparent planning strategy configuration replacing legacy black-box presets.
 *
 * <p>Every dimension (channel building permission, material/step/setup weights, human-decision
 * closeness &amp; early-stop thresholds, exotic transmutation opt-in, overlay wakeups, and
 * optional future throughput parameters) can be toggled or tuned independently and saved as
 * user-defined {@link StrategyPreset}s.
 */
public record StrategyConfig(
    boolean allowBuildNewChannels,
    double materialWeight,
    double stepWeight,
    double newChannelSetupWeight,
    double closeCostRatioThreshold,
    int maxCutRounds,
    long softTimeLimitMs,
    boolean allowExoticTransmutation,
    boolean allowQuarantinedFallback,
    boolean allowStockWakeupOverlays,
    double unpromotedBareLeafCost,
    double unpromotedComponentLeafCost,
    boolean allowWorldObtainableFallbacks,
    boolean allowInWorldMultiblockFallbacks,
    Optional<ThroughputConfig> throughputConfig
) {

    /**
     * Reserved extension slot for future factory / continuous production-rate planning.
     */
    public record ThroughputConfig(double targetCraftsPerSecond, int defaultParallelism) {
        public static final Codec<ThroughputConfig> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                Codec.DOUBLE.fieldOf("targetCraftsPerSecond").forGetter(ThroughputConfig::targetCraftsPerSecond),
                Codec.INT.optionalFieldOf("defaultParallelism", 1).forGetter(ThroughputConfig::defaultParallelism)
            ).apply(inst, ThroughputConfig::new)
        );

        public ThroughputConfig {
            if (!Double.isFinite(targetCraftsPerSecond) || targetCraftsPerSecond < 0.0) {
                throw new IllegalArgumentException("targetCraftsPerSecond must be finite and >= 0");
            }
            defaultParallelism = Math.max(1, defaultParallelism);
        }

        public ReusableChannel.PlanningMode toPlanningMode() {
            return targetCraftsPerSecond > 0.0
                    ? new ReusableChannel.PlanningMode.TargetThroughputRate(targetCraftsPerSecond)
                    : ReusableChannel.PlanningMode.singleCraft;
        }
    }

    /**
     * User-savable named strategy configuration preset.
     */
    public record StrategyPreset(ResourceLocation id, String displayName, StrategyConfig config) {
        public static final Codec<StrategyPreset> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                ResourceLocation.CODEC.fieldOf("id").forGetter(StrategyPreset::id),
                Codec.STRING.fieldOf("displayName").forGetter(StrategyPreset::displayName),
                StrategyConfig.codec.fieldOf("config").forGetter(StrategyPreset::config)
            ).apply(inst, StrategyPreset::new)
        );

        public StrategyPreset {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(config, "config");
        }
    }

    public static final StrategyConfig balanced = builder().build();

    public static final Codec<StrategyConfig> codec = RecordCodecBuilder.create(
        inst -> inst.group(
            Codec.BOOL.optionalFieldOf("allowBuildNewChannels", true).forGetter(StrategyConfig::allowBuildNewChannels),
            Codec.DOUBLE.optionalFieldOf("materialWeight", 1.0).forGetter(StrategyConfig::materialWeight),
            Codec.DOUBLE.optionalFieldOf("stepWeight", 1.0).forGetter(StrategyConfig::stepWeight),
            Codec.DOUBLE.optionalFieldOf("newChannelSetupWeight", 1.0).forGetter(StrategyConfig::newChannelSetupWeight),
            Codec.DOUBLE.optionalFieldOf("closeCostRatioThreshold", 0.15)
                    .forGetter(StrategyConfig::closeCostRatioThreshold),
            Codec.INT.optionalFieldOf("maxCutRounds", 4).forGetter(StrategyConfig::maxCutRounds),
            Codec.LONG.optionalFieldOf("softTimeLimitMs", 400L).forGetter(StrategyConfig::softTimeLimitMs),
            Codec.BOOL.optionalFieldOf("allowExoticTransmutation", false)
                    .forGetter(StrategyConfig::allowExoticTransmutation),
            Codec.BOOL.optionalFieldOf("allowQuarantinedFallback", false)
                    .forGetter(StrategyConfig::allowQuarantinedFallback),
            Codec.BOOL.optionalFieldOf("allowStockWakeupOverlays", true)
                    .forGetter(StrategyConfig::allowStockWakeupOverlays),
            Codec.DOUBLE.optionalFieldOf("unpromotedBareLeafCost", 350.0)
                    .forGetter(StrategyConfig::unpromotedBareLeafCost),
            Codec.DOUBLE.optionalFieldOf("unpromotedComponentLeafCost", 2500.0)
                    .forGetter(StrategyConfig::unpromotedComponentLeafCost),
            Codec.BOOL.optionalFieldOf("allowWorldObtainableFallbacks", true)
                    .forGetter(StrategyConfig::allowWorldObtainableFallbacks),
            Codec.BOOL.optionalFieldOf("allowInWorldMultiblockFallbacks", true)
                    .forGetter(StrategyConfig::allowInWorldMultiblockFallbacks),
            ThroughputConfig.codec.optionalFieldOf("throughputConfig").forGetter(StrategyConfig::throughputConfig)
        ).apply(inst, StrategyConfig::new)
    );

    public StrategyConfig {
        Objects.requireNonNull(throughputConfig, "throughputConfig");
        if (!Double.isFinite(materialWeight) || materialWeight < 0.0) {
            throw new IllegalArgumentException("materialWeight must be finite and >= 0");
        }
        if (!Double.isFinite(stepWeight) || stepWeight < 0.0) {
            throw new IllegalArgumentException("stepWeight must be finite and >= 0");
        }
        if (!Double.isFinite(newChannelSetupWeight) || newChannelSetupWeight < 0.0) {
            throw new IllegalArgumentException("newChannelSetupWeight must be finite and >= 0");
        }
        if (!Double.isFinite(closeCostRatioThreshold) || closeCostRatioThreshold < 0.0 || closeCostRatioThreshold > 1.0) {
            throw new IllegalArgumentException("closeCostRatioThreshold must be in [0, 1]");
        }
        if (maxCutRounds < 1) {
            throw new IllegalArgumentException("maxCutRounds must be >= 1");
        }
        if (softTimeLimitMs < 10L) {
            throw new IllegalArgumentException("softTimeLimitMs must be >= 10");
        }
        if (!Double.isFinite(unpromotedBareLeafCost) || unpromotedBareLeafCost < 1.0) {
            throw new IllegalArgumentException("unpromotedBareLeafCost must be finite and >= 1.0");
        }
        if (!Double.isFinite(unpromotedComponentLeafCost) || unpromotedComponentLeafCost < 1.0) {
            throw new IllegalArgumentException("unpromotedComponentLeafCost must be finite and >= 1.0");
        }
    }

    public ReusableChannel.PlanningMode planningMode() {
        return throughputConfig.map(ThroughputConfig::toPlanningMode)
                .orElse(ReusableChannel.PlanningMode.singleCraft);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean allowBuildNewChannels = true;
        private double materialWeight = 1.0;
        private double stepWeight = 1.0;
        private double newChannelSetupWeight = 1.0;
        private double closeCostRatioThreshold = 0.15;
        private int maxCutRounds = 4;
        private long softTimeLimitMs = 400L;
        private boolean allowExoticTransmutation = false;
        private boolean allowQuarantinedFallback = false;
        private boolean allowStockWakeupOverlays = true;
        private double unpromotedBareLeafCost = 350.0;
        private double unpromotedComponentLeafCost = 2500.0;
        private boolean allowWorldObtainableFallbacks = true;
        private boolean allowInWorldMultiblockFallbacks = true;
        private Optional<ThroughputConfig> throughputConfig = Optional.empty();

        private Builder() {}

        private Builder(StrategyConfig src) {
            this.allowBuildNewChannels = src.allowBuildNewChannels;
            this.materialWeight = src.materialWeight;
            this.stepWeight = src.stepWeight;
            this.newChannelSetupWeight = src.newChannelSetupWeight;
            this.closeCostRatioThreshold = src.closeCostRatioThreshold;
            this.maxCutRounds = src.maxCutRounds;
            this.softTimeLimitMs = src.softTimeLimitMs;
            this.allowExoticTransmutation = src.allowExoticTransmutation;
            this.allowQuarantinedFallback = src.allowQuarantinedFallback;
            this.allowStockWakeupOverlays = src.allowStockWakeupOverlays;
            this.unpromotedBareLeafCost = src.unpromotedBareLeafCost;
            this.unpromotedComponentLeafCost = src.unpromotedComponentLeafCost;
            this.allowWorldObtainableFallbacks = src.allowWorldObtainableFallbacks;
            this.allowInWorldMultiblockFallbacks = src.allowInWorldMultiblockFallbacks;
            this.throughputConfig = src.throughputConfig;
        }

        public Builder allowBuildNewChannels(boolean value) {
            this.allowBuildNewChannels = value;
            return this;
        }

        public Builder materialWeight(double value) {
            this.materialWeight = value;
            return this;
        }

        public Builder stepWeight(double value) {
            this.stepWeight = value;
            return this;
        }

        public Builder newChannelSetupWeight(double value) {
            this.newChannelSetupWeight = value;
            return this;
        }

        public Builder closeCostRatioThreshold(double value) {
            this.closeCostRatioThreshold = value;
            return this;
        }

        public Builder maxCutRounds(int value) {
            this.maxCutRounds = value;
            return this;
        }

        public Builder softTimeLimitMs(long value) {
            this.softTimeLimitMs = value;
            return this;
        }

        public Builder allowExoticTransmutation(boolean value) {
            this.allowExoticTransmutation = value;
            return this;
        }

        public Builder allowQuarantinedFallback(boolean value) {
            this.allowQuarantinedFallback = value;
            return this;
        }

        public Builder allowStockWakeupOverlays(boolean value) {
            this.allowStockWakeupOverlays = value;
            return this;
        }

        public Builder unpromotedBareLeafCost(double value) {
            this.unpromotedBareLeafCost = value;
            return this;
        }

        public Builder unpromotedComponentLeafCost(double value) {
            this.unpromotedComponentLeafCost = value;
            return this;
        }

        public Builder allowWorldObtainableFallbacks(boolean value) {
            this.allowWorldObtainableFallbacks = value;
            return this;
        }

        public Builder allowInWorldMultiblockFallbacks(boolean value) {
            this.allowInWorldMultiblockFallbacks = value;
            return this;
        }

        public Builder throughputConfig(@Nullable ThroughputConfig value) {
            this.throughputConfig = Optional.ofNullable(value);
            return this;
        }

        public StrategyConfig build() {
            return new StrategyConfig(
                allowBuildNewChannels,
                materialWeight,
                stepWeight,
                newChannelSetupWeight,
                closeCostRatioThreshold,
                maxCutRounds,
                softTimeLimitMs,
                allowExoticTransmutation,
                allowQuarantinedFallback,
                allowStockWakeupOverlays,
                unpromotedBareLeafCost,
                unpromotedComponentLeafCost,
                allowWorldObtainableFallbacks,
                allowInWorldMultiblockFallbacks,
                throughputConfig
            );
        }
    }
}
