package dev.vfyjxf.cirrus.config;

import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;

public enum CalculatorRuleSelection {
    preview, active, execution, strict, assured;

    public StrategyConfig toStrategyConfig() {
        return switch (this) {
            case preview, active -> StrategyConfig.balanced;
            case execution -> StrategyConfig.builder().stepWeight(0.80).newChannelSetupWeight(1.50).build();
            case strict -> StrategyConfig.builder().allowBuildNewChannels(false).build();
            case assured -> StrategyConfig.builder().materialWeight(2.0).closeCostRatioThreshold(0.15).build();
        };
    }

    public PlanningProfile toPlanningProfile() {
        return PlanningProfile.fromStrategy("cirrus:" + name(), name(), toStrategyConfig());
    }
}
