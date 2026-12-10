package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Tunable configuration for {@link RecipeGraphPurifier}, supporting per-pass enable/disable toggles,
 * custom ordering overrides, and pure-topological thresholds (zero hardcoded mod/item lists).
 */
public record PurificationConfig(
    Set<Namespace> disabledPasses,
    Map<Namespace, Integer> orderOverrides,
    int massSinkThreshold,
    int carrierReturnMinRecipes,
    double carrierReturnSecondaryRatio,
    int exoticMinOutputs,
    double exoticShareThreshold,
    double exoticMaxLexicalOverlap,
    double exoticMinAltSourceRatio,
    double exoticHighShareThreshold,
    int exoticHighShareMinNamespaces,
    double exoticHighShareMinAltRatio,
    int exoticMachinelessMinNamespaces,
    double exoticMachinelessMinAltRatio,
    int exoticComponentFanoutMinVariants,
    int exoticComponentFanoutMinNamespaces,
    double exoticComponentFanoutMinAltRatio,
    int multiRowJeiMinInputs,
    int variantCliqueMinMembers,
    int sampleLimitPerPass
) {

    public static final PurificationConfig defaults = builder().build();

    public PurificationConfig {
        Objects.requireNonNull(disabledPasses, "disabledPasses");
        Objects.requireNonNull(orderOverrides, "orderOverrides");
        disabledPasses = Set.copyOf(disabledPasses);
        orderOverrides = Map.copyOf(orderOverrides);
        if (massSinkThreshold < 2) {
            throw new IllegalArgumentException("massSinkThreshold must be >= 2");
        }
        if (carrierReturnMinRecipes < 1) {
            throw new IllegalArgumentException("carrierReturnMinRecipes must be >= 1");
        }
        if (exoticMinOutputs < 2) {
            throw new IllegalArgumentException("exoticMinOutputs must be >= 2");
        }
        if (exoticComponentFanoutMinVariants < 2) {
            throw new IllegalArgumentException("exoticComponentFanoutMinVariants must be >= 2");
        }
        if (exoticComponentFanoutMinNamespaces < 1) {
            throw new IllegalArgumentException("exoticComponentFanoutMinNamespaces must be >= 1");
        }
        if (multiRowJeiMinInputs < 2) {
            throw new IllegalArgumentException("multiRowJeiMinInputs must be >= 2");
        }
        if (variantCliqueMinMembers < 2) {
            throw new IllegalArgumentException("variantCliqueMinMembers must be >= 2");
        }
        if (sampleLimitPerPass < 0) {
            throw new IllegalArgumentException("sampleLimitPerPass must be >= 0");
        }
    }

    public boolean isEnabled(Namespace passId) {
        return !disabledPasses.contains(passId);
    }

    public int effectiveOrder(GraphPurificationPass pass) {
        Integer override = orderOverrides.get(pass.id());
        return override != null ? override : pass.defaultOrder();
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Set<Namespace> disabledPasses = new LinkedHashSet<>();
        private final Map<Namespace, Integer> orderOverrides = new LinkedHashMap<>();
        private int massSinkThreshold = 50;
        private int carrierReturnMinRecipes = 15;
        private double carrierReturnSecondaryRatio = 0.70;
        private int exoticMinOutputs = 15;
        private double exoticShareThreshold = 0.35;
        private double exoticMaxLexicalOverlap = 0.20;
        private double exoticMinAltSourceRatio = 0.50;
        private double exoticHighShareThreshold = 0.80;
        private int exoticHighShareMinNamespaces = 5;
        private double exoticHighShareMinAltRatio = 0.90;
        private int exoticMachinelessMinNamespaces = 3;
        private double exoticMachinelessMinAltRatio = 0.85;
        private int exoticComponentFanoutMinVariants = 20;
        private int exoticComponentFanoutMinNamespaces = 4;
        private double exoticComponentFanoutMinAltRatio = 0.60;
        private int multiRowJeiMinInputs = 4;
        private int variantCliqueMinMembers = 4;
        private int sampleLimitPerPass = 8;

        private Builder() {}

        private Builder(PurificationConfig source) {
            this.disabledPasses.addAll(source.disabledPasses);
            this.orderOverrides.putAll(source.orderOverrides);
            this.massSinkThreshold = source.massSinkThreshold;
            this.carrierReturnMinRecipes = source.carrierReturnMinRecipes;
            this.carrierReturnSecondaryRatio = source.carrierReturnSecondaryRatio;
            this.exoticMinOutputs = source.exoticMinOutputs;
            this.exoticShareThreshold = source.exoticShareThreshold;
            this.exoticMaxLexicalOverlap = source.exoticMaxLexicalOverlap;
            this.exoticMinAltSourceRatio = source.exoticMinAltSourceRatio;
            this.exoticHighShareThreshold = source.exoticHighShareThreshold;
            this.exoticHighShareMinNamespaces = source.exoticHighShareMinNamespaces;
            this.exoticHighShareMinAltRatio = source.exoticHighShareMinAltRatio;
            this.exoticMachinelessMinNamespaces = source.exoticMachinelessMinNamespaces;
            this.exoticMachinelessMinAltRatio = source.exoticMachinelessMinAltRatio;
            this.exoticComponentFanoutMinVariants = source.exoticComponentFanoutMinVariants;
            this.exoticComponentFanoutMinNamespaces = source.exoticComponentFanoutMinNamespaces;
            this.exoticComponentFanoutMinAltRatio = source.exoticComponentFanoutMinAltRatio;
            this.multiRowJeiMinInputs = source.multiRowJeiMinInputs;
            this.variantCliqueMinMembers = source.variantCliqueMinMembers;
            this.sampleLimitPerPass = source.sampleLimitPerPass;
        }

        public Builder disablePass(Namespace passId) {
            disabledPasses.add(Objects.requireNonNull(passId, "passId"));
            return this;
        }

        public Builder enablePass(Namespace passId) {
            disabledPasses.remove(Objects.requireNonNull(passId, "passId"));
            return this;
        }

        public Builder setPassEnabled(Namespace passId, boolean enabled) {
            return enabled ? enablePass(passId) : disablePass(passId);
        }

        public Builder orderOverride(Namespace passId, int order) {
            orderOverrides.put(Objects.requireNonNull(passId, "passId"), order);
            return this;
        }

        public Builder massSinkThreshold(int value) {
            this.massSinkThreshold = value;
            return this;
        }

        public Builder carrierReturnMinRecipes(int value) {
            this.carrierReturnMinRecipes = value;
            return this;
        }

        public Builder carrierReturnSecondaryRatio(double value) {
            this.carrierReturnSecondaryRatio = value;
            return this;
        }

        public Builder exoticMinOutputs(int value) {
            this.exoticMinOutputs = value;
            return this;
        }

        public Builder exoticShareThreshold(double value) {
            this.exoticShareThreshold = value;
            return this;
        }

        public Builder exoticMaxLexicalOverlap(double value) {
            this.exoticMaxLexicalOverlap = value;
            return this;
        }

        public Builder exoticMinAltSourceRatio(double value) {
            this.exoticMinAltSourceRatio = value;
            return this;
        }

        public Builder exoticComponentFanoutMinVariants(int value) {
            this.exoticComponentFanoutMinVariants = value;
            return this;
        }

        public Builder exoticComponentFanoutMinNamespaces(int value) {
            this.exoticComponentFanoutMinNamespaces = value;
            return this;
        }

        public Builder exoticComponentFanoutMinAltRatio(double value) {
            this.exoticComponentFanoutMinAltRatio = value;
            return this;
        }

        public Builder multiRowJeiMinInputs(int value) {
            this.multiRowJeiMinInputs = value;
            return this;
        }

        public Builder variantCliqueMinMembers(int value) {
            this.variantCliqueMinMembers = value;
            return this;
        }

        public Builder sampleLimitPerPass(int value) {
            this.sampleLimitPerPass = value;
            return this;
        }

        public PurificationConfig build() {
            return new PurificationConfig(
                Collections.unmodifiableSet(new LinkedHashSet<>(disabledPasses)),
                Collections.unmodifiableMap(new LinkedHashMap<>(orderOverrides)),
                massSinkThreshold,
                carrierReturnMinRecipes,
                carrierReturnSecondaryRatio,
                exoticMinOutputs,
                exoticShareThreshold,
                exoticMaxLexicalOverlap,
                exoticMinAltSourceRatio,
                exoticHighShareThreshold,
                exoticHighShareMinNamespaces,
                exoticHighShareMinAltRatio,
                exoticMachinelessMinNamespaces,
                exoticMachinelessMinAltRatio,
                exoticComponentFanoutMinVariants,
                exoticComponentFanoutMinNamespaces,
                exoticComponentFanoutMinAltRatio,
                multiRowJeiMinInputs,
                variantCliqueMinMembers,
                sampleLimitPerPass
            );
        }
    }
}
