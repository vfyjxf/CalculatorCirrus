package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionEstimate;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.spi.AcquisitionEstimatorSpi;
import mekanism.common.registries.MekanismBlocks;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

/**
 * Default low-priority acquisition policy for Mekanism creative blocks (fluid/chemical tanks,
 * energy cube, bin) regardless of stored NBT/data components.
 *
 * <p>Registered as an {@link AcquisitionEstimatorSpi} so explicit player guidance overrides
 * (treat-as-base, cost override, ban) and player inventory always take strict precedence while
 * survival routes naturally avoid acquiring creative items as free raw materials.
 */
final class MekanismCreativeAcquisitionEstimator implements AcquisitionEstimatorSpi {

    private static final double creativePenaltySeconds = 100_000.0;
    private static final double creativeScarcityPerUnit = 100_000.0;
    private static final long creativeGuaranteedCap = Long.MAX_VALUE / 4L;

    private volatile @Nullable Set<ComponentStackKey> creativeBaseKeys;

    @Override
    public String estimatorId() {
        return "integration:mekanism_creative_defaults";
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public Optional<AcquisitionEstimate> estimate(
        ComponentStackKey resource,
        long quantity,
        PlanningContext context
    ) {
        if (!creativeBaseKeys().contains(resource.withoutComponents())) {
            return Optional.empty();
        }
        long q = Math.max(1L, quantity);
        double active = creativePenaltySeconds * (double) q;
        return Optional.of(
            new AcquisitionEstimate(
                AcquisitionKind.manualGather,
                creativePenaltySeconds,
                active,
                active,
                0.0,
                creativeScarcityPerUnit,
                0.0,
                creativeGuaranteedCap,
                "mekanism:creative_default",
                "1",
                "mekanism_creative_items",
                estimatorId()
            )
        );
    }

    private Set<ComponentStackKey> creativeBaseKeys() {
        Set<ComponentStackKey> cached = creativeBaseKeys;
        if (cached != null) {
            return cached;
        }
        Set<ComponentStackKey> built = Set.of(
            ComponentStackKey.ofItem(MekanismBlocks.CREATIVE_BIN.asItem()),
            ComponentStackKey.ofItem(MekanismBlocks.CREATIVE_FLUID_TANK.asItem()),
            ComponentStackKey.ofItem(MekanismBlocks.CREATIVE_ENERGY_CUBE.asItem()),
            ComponentStackKey.ofItem(MekanismBlocks.CREATIVE_CHEMICAL_TANK.asItem())
        );
        creativeBaseKeys = built;
        return built;
    }
}
