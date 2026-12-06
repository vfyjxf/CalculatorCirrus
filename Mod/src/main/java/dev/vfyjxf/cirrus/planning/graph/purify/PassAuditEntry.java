package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Structured per-pass audit metrics and bounded samples emitted by every {@link GraphPurificationPass}.
 */
public record PassAuditEntry(
    Namespace passId,
    PurificationPhase phase,
    boolean enabled,
    int recipesMatched,
    int recipesMutated,
    int recipesMovedOutOfMain,
    int groupsCreated,
    long elapsedMicros,
    List<CompiledRecipeKey> sampleRecipes,
    List<Namespace> sampleSystems,
    Map<String, Integer> counters
) {

    public PassAuditEntry {
        Objects.requireNonNull(passId, "passId");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(sampleRecipes, "sampleRecipes");
        Objects.requireNonNull(sampleSystems, "sampleSystems");
        Objects.requireNonNull(counters, "counters");
        sampleRecipes = List.copyOf(sampleRecipes);
        sampleSystems = List.copyOf(sampleSystems);
        counters = Map.copyOf(counters);
    }

    public static PassAuditEntry skipped(GraphPurificationPass pass) {
        return new PassAuditEntry(
            pass.id(),
            pass.phase(),
            false,
            0,
            0,
            0,
            0,
            0L,
            List.of(),
            List.of(),
            Map.of()
        );
    }

    public PassAuditEntry withElapsedMicros(long micros) {
        return new PassAuditEntry(
            passId,
            phase,
            enabled,
            recipesMatched,
            recipesMutated,
            recipesMovedOutOfMain,
            groupsCreated,
            Math.max(0L, micros),
            sampleRecipes,
            sampleSystems,
            counters
        );
    }
}
