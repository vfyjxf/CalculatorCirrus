package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Strongly-typed planning request targeting one or more {@link ComponentStackKey} quantities.
 */
public record PlanningQuery(
    Map<ComponentStackKey, Long> targets,
    boolean allowInteractivePause,
    Set<CompiledRecipeKey> sessionBannedRecipes,
    Optional<StrategyConfig> strategyOverride
) {

    public PlanningQuery {
        Objects.requireNonNull(targets, "targets");
        Objects.requireNonNull(sessionBannedRecipes, "sessionBannedRecipes");
        Objects.requireNonNull(strategyOverride, "strategyOverride");
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("PlanningQuery must specify at least one target");
        }
        Map<ComponentStackKey, Long> cleanTargets = new LinkedHashMap<>(targets.size() * 2);
        for (Map.Entry<ComponentStackKey, Long> e : targets.entrySet()) {
            ComponentStackKey key = Objects.requireNonNull(e.getKey(), "target key");
            Long amt = Objects.requireNonNull(e.getValue(), "target amount");
            if (amt <= 0L) {
                throw new IllegalArgumentException("Target amount must be > 0 for " + key);
            }
            cleanTargets.put(key, amt);
        }
        targets = Collections.unmodifiableMap(cleanTargets);
        sessionBannedRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(sessionBannedRecipes));
    }

    public static PlanningQuery of(ComponentStackKey target, long amount) {
        return new PlanningQuery(Map.of(target, amount), true, Set.of(), Optional.empty());
    }

    public static PlanningQuery nonInteractive(ComponentStackKey target, long amount) {
        return new PlanningQuery(Map.of(target, amount), false, Set.of(), Optional.empty());
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<ComponentStackKey, Long> targets = new LinkedHashMap<>();
        private boolean allowInteractivePause = true;
        private final Set<CompiledRecipeKey> sessionBannedRecipes = new LinkedHashSet<>();
        private Optional<StrategyConfig> strategyOverride = Optional.empty();

        private Builder() {}

        public Builder target(ComponentStackKey key, long amount) {
            Objects.requireNonNull(key, "key");
            if (amount <= 0L) {
                throw new IllegalArgumentException("Target amount must be > 0");
            }
            targets.merge(key, amount, Long::sum);
            return this;
        }

        public Builder allowInteractivePause(boolean allow) {
            this.allowInteractivePause = allow;
            return this;
        }

        public Builder banRecipeForSession(CompiledRecipeKey key) {
            sessionBannedRecipes.add(Objects.requireNonNull(key, "key"));
            return this;
        }

        public Builder strategyOverride(StrategyConfig strategy) {
            this.strategyOverride = Optional.of(Objects.requireNonNull(strategy, "strategy"));
            return this;
        }

        public PlanningQuery build() {
            return new PlanningQuery(targets, allowInteractivePause, sessionBannedRecipes, strategyOverride);
        }
    }
}
