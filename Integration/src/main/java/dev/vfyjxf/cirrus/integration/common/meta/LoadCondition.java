package dev.vfyjxf.cirrus.integration.common.meta;

import dev.vfyjxf.cloudlib.util.Checks;
import net.neoforged.api.distmarker.Dist;

import java.util.Arrays;
import java.util.function.Predicate;

/**
 * Composable, non-annotation-driven runtime activation predicate evaluated against {@link ModEnvironment}.
 */
public interface LoadCondition {

    boolean test(ModEnvironment env);

    String describe();

    default LoadCondition and(LoadCondition other) {
        Checks.checkNotNull(other, "other");
        if (this == always()) {
            return other;
        }
        if (other == always()) {
            return this;
        }
        LoadCondition self = this;
        return new LoadCondition() {
            @Override
            public boolean test(ModEnvironment env) {
                return self.test(env) && other.test(env);
            }

            @Override
            public String describe() {
                return "(" + self.describe() + " && " + other.describe() + ")";
            }
        };
    }

    default LoadCondition or(LoadCondition other) {
        Checks.checkNotNull(other, "other");
        LoadCondition self = this;
        return new LoadCondition() {
            @Override
            public boolean test(ModEnvironment env) {
                return self.test(env) || other.test(env);
            }

            @Override
            public String describe() {
                return "(" + self.describe() + " || " + other.describe() + ")";
            }
        };
    }

    default LoadCondition negate() {
        LoadCondition self = this;
        return new LoadCondition() {
            @Override
            public boolean test(ModEnvironment env) {
                return !self.test(env);
            }

            @Override
            public String describe() {
                return "!(" + self.describe() + ")";
            }
        };
    }

    static LoadCondition always() {
        return Always.instance;
    }

    static LoadCondition modLoaded(String modId) {
        Checks.checkNotNull(modId, "modId");
        return custom("modLoaded(" + modId + ")", env -> env.isModLoaded(modId));
    }

    static LoadCondition allMods(String... modIds) {
        Checks.checkNotNull(modIds, "modIds");
        String[] copy = modIds.clone();
        return custom("allMods" + Arrays.toString(copy), env -> {
            for (String id : copy) {
                if (!env.isModLoaded(id)) {
                    return false;
                }
            }
            return true;
        });
    }

    static LoadCondition anyMod(String... modIds) {
        Checks.checkNotNull(modIds, "modIds");
        String[] copy = modIds.clone();
        return custom("anyMod" + Arrays.toString(copy), env -> {
            for (String id : copy) {
                if (env.isModLoaded(id)) {
                    return true;
                }
            }
            return false;
        });
    }

    static LoadCondition dist(Dist requiredDist) {
        Checks.checkNotNull(requiredDist, "requiredDist");
        return custom("dist(" + requiredDist + ")", env -> env.dist() == requiredDist);
    }

    static LoadCondition clientOnly() {
        return dist(Dist.CLIENT);
    }

    static LoadCondition custom(String description, Predicate<ModEnvironment> predicate) {
        Checks.checkNotNull(description, "description");
        Checks.checkNotNull(predicate, "predicate");
        return new LoadCondition() {
            @Override
            public boolean test(ModEnvironment env) {
                return predicate.test(env);
            }

            @Override
            public String describe() {
                return description;
            }
        };
    }

    enum Always implements LoadCondition {
        instance;

        @Override
        public boolean test(ModEnvironment env) {
            return true;
        }

        @Override
        public String describe() {
            return "always";
        }
    }
}
