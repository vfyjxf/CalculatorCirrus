package dev.vfyjxf.cirrus.api.planning.cost;

import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;

import java.util.Objects;

/**
 * Composable planning strategy profile replacing the legacy 6 black-box objective presets.
 *
 * <p>Wraps a strongly-typed {@link StrategyConfig} (checkboxes + numeric parameters + future
 * throughput rate extension) together with a user-visible preset identifier/name and synchronized
 * {@link CostWeights} for UI inspection.
 */
public record PlanningProfile(
    String profileId,
    String presetName,
    StrategyConfig strategy,
    CostWeights weights,
    PreferenceModifiers modifiers,
    double diversityThreshold,
    int maxMachineRecursionDepth,
    boolean retainWorkingSeed
) {

    public static final String defaultPresetId = "balanced";
    public static final String defaultPresetName = "Balanced";

    public PlanningProfile(
        String profileId,
        String presetName,
        StrategyConfig strategy,
        CostWeights weights
    ) {
        this(
            profileId,
            presetName,
            strategy,
            weights,
            PreferenceModifiers.defaults,
            strategy.closeCostRatioThreshold(),
            strategy.allowBuildNewChannels() ? 3 : 0,
            false
        );
    }

    public PlanningProfile(
        String profileId,
        String presetName,
        StrategyConfig strategy
    ) {
        this(profileId, presetName, strategy, CostWeights.fromStrategy(strategy));
    }

    public PlanningProfile {
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(presetName, "presetName");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(weights, "weights");
        Objects.requireNonNull(modifiers, "modifiers");
        if (!Double.isFinite(diversityThreshold) || diversityThreshold < 0.0 || diversityThreshold > 1.0) {
            throw new IllegalArgumentException("diversityThreshold must be in [0, 1], got " + diversityThreshold);
        }
        if (maxMachineRecursionDepth < 0) {
            throw new IllegalArgumentException("maxMachineRecursionDepth must be >= 0");
        }
    }

    public static PlanningProfile defaultBalanced() {
        return new PlanningProfile(defaultPresetId, defaultPresetName, StrategyConfig.balanced);
    }

    public static PlanningProfile fromPreset(StrategyPreset preset) {
        Objects.requireNonNull(preset, "preset");
        return new PlanningProfile(preset.id().toString(), preset.displayName(), preset.config());
    }

    public static PlanningProfile fromStrategy(String presetId, String presetName, StrategyConfig strategy) {
        return new PlanningProfile(presetId, presetName, strategy);
    }

    public PlanningProfile withStrategy(StrategyConfig newStrategy) {
        Objects.requireNonNull(newStrategy, "newStrategy");
        return new PlanningProfile(
            profileId,
            presetName,
            newStrategy,
            CostWeights.fromStrategy(newStrategy),
            modifiers,
            Math.max(0.0, Math.min(1.0, newStrategy.closeCostRatioThreshold())),
            newStrategy.allowBuildNewChannels() ? Math.max(1, maxMachineRecursionDepth) : 0,
            retainWorkingSeed
        );
    }

    public PlanningProfile withWeights(CostWeights newWeights) {
        Objects.requireNonNull(newWeights, "newWeights");
        StrategyConfig updatedStrategy = strategy.toBuilder()
                .materialWeight(Math.max(0.05, newWeights.materialScarcityWeight()))
                .newChannelSetupWeight(Math.max(0.05, newWeights.machineSetupWeight()))
                .stepWeight(Math.max(0.05, newWeights.cognitiveFrictionWeight()))
                .build();
        return new PlanningProfile(
            profileId,
            presetName,
            updatedStrategy,
            newWeights,
            modifiers,
            diversityThreshold,
            maxMachineRecursionDepth,
            retainWorkingSeed
        );
    }

    public PlanningProfile withModifiers(PreferenceModifiers newModifiers) {
        return new PlanningProfile(
            profileId,
            presetName,
            strategy,
            weights,
            newModifiers,
            diversityThreshold,
            maxMachineRecursionDepth,
            retainWorkingSeed
        );
    }

    public PlanningProfile withRetainWorkingSeed(boolean retain) {
        return new PlanningProfile(
            profileId,
            presetName,
            strategy,
            weights,
            modifiers,
            diversityThreshold,
            maxMachineRecursionDepth,
            retain
        );
    }
}
