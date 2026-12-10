package dev.vfyjxf.cirrus.integration.common.meta;

import dev.vfyjxf.cloudlib.api.plugin.PluginDependency;
import dev.vfyjxf.cloudlib.util.Checks;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import java.util.Optional;

/**
 * Declarative Minecraft mod dependency modeled after CloudLib's {@link PluginDependency},
 * expressing mod presence and optional Maven {@link VersionRange} constraints without annotations.
 */
public record ModDependency(
    String modId,
    Constraint constraint,
    @Nullable VersionRange versionRange
) {

    public enum Constraint {
        /**
         * Hard requirement: missing or incompatible mod causes a fatal initialization error.
         */
        required,
        /**
         * Soft optional dependency: missing mod does not prevent activation.
         */
        optional,
        /**
         * Feature-gating requirement: missing or incompatible mod causes this integration/feature to be skipped cleanly.
         */
        optionalRequired
    }

    public sealed interface CheckOutcome permits CheckOutcome.Satisfied, CheckOutcome.Skipped, CheckOutcome.Fatal {

        record Satisfied() implements CheckOutcome {}

        record Skipped(String reason) implements CheckOutcome {}

        record Fatal(String reason) implements CheckOutcome {}

        Satisfied satisfied = new Satisfied();
    }

    public ModDependency {
        Checks.checkNotNull(modId, "modId");
        if (modId.isBlank()) {
            throw new IllegalArgumentException("modId must not be blank");
        }
        Checks.checkNotNull(constraint, "constraint");
    }

    public static ModDependency required(String modId) {
        return new ModDependency(modId, Constraint.required, null);
    }

    public static ModDependency optionalRequired(String modId) {
        return new ModDependency(modId, Constraint.optionalRequired, null);
    }

    public static ModDependency optional(String modId) {
        return new ModDependency(modId, Constraint.optional, null);
    }

    public ModDependency withVersionRange(String versionSpec) {
        Checks.checkNotNull(versionSpec, "versionSpec");
        try {
            VersionRange parsed = VersionRange.createFromVersionSpec(versionSpec);
            return new ModDependency(modId, constraint, parsed);
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalArgumentException(
                "Invalid Maven version range '" + versionSpec + "' for mod '" + modId + "'",
                e
            );
        }
    }

    public CheckOutcome evaluate(ModEnvironment env) {
        Checks.checkNotNull(env, "env");
        if (!env.isModLoaded(modId)) {
            return switch (constraint) {
                case required -> new CheckOutcome.Fatal("Missing required mod '" + modId + "'");
                case optionalRequired -> new CheckOutcome.Skipped("Mod '" + modId + "' is not loaded");
                case optional -> CheckOutcome.satisfied;
            };
        }
        if (versionRange != null) {
            Optional<ArtifactVersion> version = env.modVersion(modId);
            if (version.isEmpty() || !versionRange.containsVersion(version.get())) {
                String actual = version.map(Object::toString).orElse("unknown");
                String msg = "Mod '" + modId + "' version " + actual + " does not satisfy " + versionRange;
                return switch (constraint) {
                    case required -> new CheckOutcome.Fatal(msg);
                    case optionalRequired -> new CheckOutcome.Skipped(msg);
                    case optional -> CheckOutcome.satisfied;
                };
            }
        }
        return CheckOutcome.satisfied;
    }
}
