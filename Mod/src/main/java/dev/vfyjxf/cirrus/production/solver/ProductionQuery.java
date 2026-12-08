package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Unified production planning query supporting transient single/N-count crafting,
 * steady-state continuous production lines, and coupled factory-bootstrap + steady-state queries.
 */
public final class ProductionQuery {

    public enum PlanningMode {
        /** One-time or N-count craft including one-time machine/catalyst/seed construction. */
        transientBootstrap,
        /** Continuous throughput production line (items/fluids per second + parallel machines). */
        steadyStateLine,
        /** Simultaneously solves steady-state throughput AND the one-time transient BOM to build the line. */
        coupledBootstrapAndSteady
    }

    public enum ObjectiveProfile {
        balanced,
        minimalNewMachines,
        minimalRawResources,
        minimalSteps,
        /** One-off handcraft intent: aggressively resists new machines and foreign tech lines. */
        oneOffHandcraft,
        /** Homebound intent: avoids unowned world trips / rare drops, preferring owned stock & crafting. */
        homebound
    }

    public record SolverLimits(
        WorkBudget workBudget,
        int maxPricingRounds,
        int maxReweightRounds,
        int maxBranchNodes,
        boolean allowStockOnlySalvage,
        boolean fastHandoffOnBlocker
    ) {
        public SolverLimits(
            WorkBudget workBudget,
            int maxPricingRounds,
            int maxReweightRounds,
            int maxBranchNodes,
            boolean allowStockOnlySalvage
        ) {
            this(workBudget, maxPricingRounds, maxReweightRounds, maxBranchNodes, allowStockOnlySalvage, true);
        }

        public SolverLimits {
            Objects.requireNonNull(workBudget, "workBudget");
            if (maxPricingRounds < 0) {
                throw new IllegalArgumentException("maxPricingRounds must be >= 0");
            }
            if (maxReweightRounds < 0) {
                throw new IllegalArgumentException("maxReweightRounds must be >= 0");
            }
            if (maxBranchNodes < 0) {
                throw new IllegalArgumentException("maxBranchNodes must be >= 0");
            }
        }

        public static SolverLimits defaults() {
            return new SolverLimits(
                new WorkBudget(System.nanoTime(), 4_000_000_000L, 10_000_000_000L, 250_000L),
                4,
                3,
                16,
                true,
                true
            );
        }
    }

    private final Map<StackKey, Long> transientDemands;
    private final Map<StackKey, Double> steadyStateRatesPerSecond;
    private final PlanningMode mode;
    private final ObjectiveProfile objectiveProfile;
    private final SolverLimits limits;

    private ProductionQuery(
        Map<StackKey, Long> transientDemands,
        Map<StackKey, Double> steadyStateRatesPerSecond,
        PlanningMode mode,
        ObjectiveProfile objectiveProfile,
        SolverLimits limits
    ) {
        this.transientDemands = Collections.unmodifiableMap(new LinkedHashMap<>(transientDemands));
        this.steadyStateRatesPerSecond = Collections.unmodifiableMap(new LinkedHashMap<>(steadyStateRatesPerSecond));
        this.mode = Objects.requireNonNull(mode, "mode");
        this.objectiveProfile = Objects.requireNonNull(objectiveProfile, "objectiveProfile");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public static ProductionQuery transientCraft(StackKey target, long amount) {
        return builder().addTransientDemand(target, amount).build();
    }

    public static ProductionQuery steadyState(StackKey target, double ratePerSecond) {
        return builder().addSteadyStateRate(target, ratePerSecond).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<StackKey, Long> transientDemands() {
        return transientDemands;
    }

    public Map<StackKey, Double> steadyStateRatesPerSecond() {
        return steadyStateRatesPerSecond;
    }

    public PlanningMode mode() {
        return mode;
    }

    public ObjectiveProfile objectiveProfile() {
        return objectiveProfile;
    }

    public SolverLimits limits() {
        return limits;
    }

    public boolean hasTransient() {
        return mode == PlanningMode.transientBootstrap || mode == PlanningMode.coupledBootstrapAndSteady;
    }

    public boolean hasSteadyState() {
        return mode == PlanningMode.steadyStateLine || mode == PlanningMode.coupledBootstrapAndSteady;
    }

    public static final class Builder {

        private final Map<StackKey, Long> transientDemands = new LinkedHashMap<>();
        private final Map<StackKey, Double> steadyStateRatesPerSecond = new LinkedHashMap<>();
        private boolean coupleBootstrapForSteady;
        private ObjectiveProfile objectiveProfile = ObjectiveProfile.balanced;
        private SolverLimits limits = SolverLimits.defaults();

        private Builder() {}

        public Builder addTransientDemand(StackKey key, long amount) {
            Objects.requireNonNull(key, "key");
            if (amount <= 0L) {
                throw new IllegalArgumentException("transient demand amount must be > 0");
            }
            transientDemands.merge(key, amount, Math::addExact);
            return this;
        }

        public Builder addSteadyStateRate(StackKey key, double ratePerSecond) {
            Objects.requireNonNull(key, "key");
            if (!Double.isFinite(ratePerSecond) || ratePerSecond <= 0.0) {
                throw new IllegalArgumentException("steady-state rate must be finite and > 0");
            }
            steadyStateRatesPerSecond.merge(key, ratePerSecond, Double::sum);
            return this;
        }

        /**
         * When steady-state rates are specified without explicit transient targets, forces coupling
         * to also compute the one-time transient build BOM for all new steady-state machines/seeds.
         */
        public Builder coupleFactoryBootstrap(boolean couple) {
            this.coupleBootstrapForSteady = couple;
            return this;
        }

        public Builder objectiveProfile(ObjectiveProfile profile) {
            this.objectiveProfile = Objects.requireNonNull(profile, "profile");
            return this;
        }

        public Builder limits(SolverLimits limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
            return this;
        }

        public ProductionQuery build() {
            if (transientDemands.isEmpty() && steadyStateRatesPerSecond.isEmpty()) {
                throw new IllegalArgumentException("ProductionQuery requires at least one transient or steady target");
            }
            PlanningMode resolvedMode;
            if (!transientDemands.isEmpty() && !steadyStateRatesPerSecond.isEmpty()) {
                resolvedMode = PlanningMode.coupledBootstrapAndSteady;
            } else if (!steadyStateRatesPerSecond.isEmpty()) {
                resolvedMode = coupleBootstrapForSteady
                        ? PlanningMode.coupledBootstrapAndSteady
                        : PlanningMode.steadyStateLine;
            } else {
                resolvedMode = PlanningMode.transientBootstrap;
            }
            return new ProductionQuery(
                transientDemands,
                steadyStateRatesPerSecond,
                resolvedMode,
                objectiveProfile,
                limits
            );
        }
    }
}
