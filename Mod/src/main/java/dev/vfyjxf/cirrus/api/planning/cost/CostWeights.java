package dev.vfyjxf.cirrus.api.planning.cost;

import dev.vfyjxf.cirrus.planning.world.StrategyConfig;

import java.util.Objects;

/**
 * 6-dimensional positive decision weights aligned with Planning v3 M1.3 / M5.
 * Includes frozen unit conversion factors (kC, kS, kF) mapping CU, SU, and steps into
 * base-equivalent seconds (s_e).
 */
public record CostWeights(
    double humanActiveWeight,
    double tripActiveWeight,
    double passiveWaitWeight,
    double machineSetupWeight,
    double materialScarcityWeight,
    double cognitiveFrictionWeight,
    double capitalToSeconds,
    double scarcityToSeconds,
    double stepToSeconds
) {

    public static final double defaultCapitalToSeconds = 1.0;
    public static final double defaultScarcityToSeconds = 1.0;
    public static final double defaultStepToSeconds = 2.0;

    public CostWeights(
        double humanActiveWeight,
        double tripActiveWeight,
        double passiveWaitWeight,
        double machineSetupWeight,
        double materialScarcityWeight,
        double cognitiveFrictionWeight
    ) {
        this(
            humanActiveWeight,
            tripActiveWeight,
            passiveWaitWeight,
            machineSetupWeight,
            materialScarcityWeight,
            cognitiveFrictionWeight,
            defaultCapitalToSeconds,
            defaultScarcityToSeconds,
            defaultStepToSeconds
        );
    }

    public CostWeights(
        double humanActiveWeight,
        double passiveWaitWeight,
        double machineSetupWeight,
        double materialScarcityWeight,
        double cognitiveFrictionWeight
    ) {
        this(
            humanActiveWeight,
            humanActiveWeight * 1.4,
            passiveWaitWeight,
            machineSetupWeight,
            materialScarcityWeight,
            cognitiveFrictionWeight,
            defaultCapitalToSeconds,
            defaultScarcityToSeconds,
            defaultStepToSeconds
        );
    }

    public CostWeights {
        requireNonNegFinite(humanActiveWeight, "humanActiveWeight");
        requireNonNegFinite(tripActiveWeight, "tripActiveWeight");
        requireNonNegFinite(passiveWaitWeight, "passiveWaitWeight");
        requireNonNegFinite(machineSetupWeight, "machineSetupWeight");
        requireNonNegFinite(materialScarcityWeight, "materialScarcityWeight");
        requireNonNegFinite(cognitiveFrictionWeight, "cognitiveFrictionWeight");
        requirePosFinite(capitalToSeconds, "capitalToSeconds");
        requirePosFinite(scarcityToSeconds, "scarcityToSeconds");
        requirePosFinite(stepToSeconds, "stepToSeconds");
    }

    private static void requireNonNegFinite(double v, String name) {
        if (!Double.isFinite(v) || v < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got " + v);
        }
    }

    private static void requirePosFinite(double v, String name) {
        if (!Double.isFinite(v) || v <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and > 0, got " + v);
        }
    }

    /**
     * Converts a 6D physical CostVector into weighted base-equivalent decision seconds U(P).
     */
    public double scalarize(CostVector v) {
        return scalarizeWithAmortizedCapital(v, v.machineSetupCapital());
    }

    public double scalarizeWithAmortizedCapital(CostVector v, double effectiveCapitalUnits) {
        Objects.requireNonNull(v, "costVector");
        return humanActiveWeight * v.humanActiveSeconds()
                + tripActiveWeight * v.tripActiveSeconds()
                + passiveWaitWeight * v.passiveWaitSeconds()
                + machineSetupWeight * (effectiveCapitalUnits * capitalToSeconds)
                + materialScarcityWeight * (v.materialScarcity() * scarcityToSeconds)
                + cognitiveFrictionWeight * (v.cognitiveFriction() * stepToSeconds);
    }

    public static final CostWeights balanced = new CostWeights(1.0, 1.4, 0.25, 1.0, 1.0, 0.65);

    public static CostWeights fromStrategy(StrategyConfig strategy) {
        Objects.requireNonNull(strategy, "strategy");
        return new CostWeights(
            Math.max(0.0, strategy.stepWeight()),
            Math.max(0.0, strategy.stepWeight() * 1.4),
            0.25,
            Math.max(0.0, strategy.newChannelSetupWeight()),
            Math.max(0.0, strategy.materialWeight()),
            Math.max(0.0, strategy.stepWeight())
        );
    }
}
