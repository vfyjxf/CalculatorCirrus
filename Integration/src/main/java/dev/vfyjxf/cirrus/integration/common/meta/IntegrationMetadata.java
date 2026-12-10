package dev.vfyjxf.cirrus.integration.common.meta;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.neoforged.api.distmarker.Dist;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable, non-annotation-driven metadata descriptor for an integration plugin or feature module.
 * Declares NeoForge {@link ModDependency} constraints, algebraic {@link LoadCondition}s, and optional
 * default recipe system tags.
 */
public record IntegrationMetadata(
    Namespace id,
    Set<ModDependency> modDependencies,
    LoadCondition condition,
    Set<Namespace> defaultSystemTags
) {

    public enum Status {
        active,
        skipped,
        fatal
    }

    public record EvaluationResult(
        Namespace id,
        Status status,
        List<String> reasons
    ) {
        public EvaluationResult {
            Checks.checkNotNull(id, "id");
            Checks.checkNotNull(status, "status");
            reasons = List.copyOf(reasons);
        }

        public boolean isActive() {
            return status == Status.active;
        }

        public boolean isFatal() {
            return status == Status.fatal;
        }
    }

    public IntegrationMetadata {
        Checks.checkNotNull(id, "id");
        modDependencies = Set.copyOf(Checks.checkNotNull(modDependencies, "modDependencies"));
        Checks.checkNotNull(condition, "condition");
        defaultSystemTags = Set.copyOf(Checks.checkNotNull(defaultSystemTags, "defaultSystemTags"));
    }

    public static Builder builder(Namespace id) {
        return new Builder(id);
    }

    public EvaluationResult evaluate(ModEnvironment env) {
        Checks.checkNotNull(env, "env");
        List<String> fatalReasons = new ArrayList<>();
        List<String> skipReasons = new ArrayList<>();

        for (ModDependency dependency : modDependencies) {
            ModDependency.CheckOutcome outcome = dependency.evaluate(env);
            if (outcome instanceof ModDependency.CheckOutcome.Fatal fatal) {
                fatalReasons.add(fatal.reason());
            } else if (outcome instanceof ModDependency.CheckOutcome.Skipped skipped) {
                skipReasons.add(skipped.reason());
            }
        }

        if (!fatalReasons.isEmpty()) {
            return new EvaluationResult(id, Status.fatal, fatalReasons);
        }
        if (!skipReasons.isEmpty()) {
            return new EvaluationResult(id, Status.skipped, skipReasons);
        }
        if (!condition.test(env)) {
            return new EvaluationResult(
                id,
                Status.skipped,
                List.of("LoadCondition not satisfied: " + condition.describe())
            );
        }
        return new EvaluationResult(id, Status.active, List.of());
    }

    public static final class Builder {

        private final Namespace id;
        private final Set<ModDependency> dependencies = new LinkedHashSet<>();
        private final Set<Namespace> defaultTags = new LinkedHashSet<>();
        private LoadCondition condition = LoadCondition.always();

        private Builder(Namespace id) {
            this.id = Checks.checkNotNull(id, "id");
        }

        public Builder dependency(ModDependency dependency) {
            dependencies.add(Checks.checkNotNull(dependency, "dependency"));
            return this;
        }

        public Builder requireMod(String modId) {
            return dependency(ModDependency.required(modId));
        }

        public Builder requireMod(String modId, String versionRange) {
            return dependency(ModDependency.required(modId).withVersionRange(versionRange));
        }

        public Builder whenModLoaded(String modId) {
            return dependency(ModDependency.optionalRequired(modId));
        }

        public Builder whenModLoaded(String modId, String versionRange) {
            return dependency(ModDependency.optionalRequired(modId).withVersionRange(versionRange));
        }

        public Builder optionalMod(String modId) {
            return dependency(ModDependency.optional(modId));
        }

        public Builder condition(LoadCondition extra) {
            this.condition = this.condition.and(extra);
            return this;
        }

        public Builder dist(Dist dist) {
            return condition(LoadCondition.dist(dist));
        }

        public Builder clientOnly() {
            return condition(LoadCondition.clientOnly());
        }

        public Builder defaultTag(Namespace... tags) {
            Checks.checkNotNull(tags, "tags");
            for (Namespace tag : tags) {
                defaultTags.add(Checks.checkNotNull(tag, "tag"));
            }
            return this;
        }

        public IntegrationMetadata build() {
            return new IntegrationMetadata(id, dependencies, condition, defaultTags);
        }
    }
}
