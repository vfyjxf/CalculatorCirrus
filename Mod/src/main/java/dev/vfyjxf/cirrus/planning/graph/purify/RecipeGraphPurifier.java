package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.planning.graph.purify.pass.BrokenAndExploitRecipePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.CarrierReturnAndMassSinkPass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ConservedSelfLoopFallbackPass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ExoticAndPseudoDisplayPass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.IsomorphicChannelMergePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.MachineAlternativeHygienePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.RecyclingBackEdgePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ReversibleFamilyDecompositionPass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.TerminalComponentUpgradePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ZeroConsumptionSourceCandidatePass;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Extensible, immutable Layer 1 static purification pipeline.
 *
 * <p>Executes registered {@link GraphPurificationPass} implementations in deterministic
 * {@code (phase, effectiveOrder, passId)} order against a {@link RawRecipeGraph}, emitting per-pass
 * {@link PassAuditEntry} statistics and producing a package-level cached {@link PurifiedRecipeGraph}.
 */
public final class RecipeGraphPurifier {

    private static final RecipeGraphPurifier defaultInstance = new RecipeGraphPurifier(
        List.of(
            new ConservedSelfLoopFallbackPass(),
            new BrokenAndExploitRecipePass(),
            new ExoticAndPseudoDisplayPass(),
            new ReversibleFamilyDecompositionPass(),
            new CarrierReturnAndMassSinkPass(),
            new RecyclingBackEdgePass(),
            new TerminalComponentUpgradePass(),
            new MachineAlternativeHygienePass(),
            new ZeroConsumptionSourceCandidatePass(),
            new IsomorphicChannelMergePass()
        )
    );

    private final List<GraphPurificationPass> passes;

    private RecipeGraphPurifier(List<GraphPurificationPass> passes) {
        this.passes = List.copyOf(passes);
    }

    public static RecipeGraphPurifier defaults() {
        return defaultInstance;
    }

    public static RecipeGraphPurifier of(GraphPurificationPass... passes) {
        Objects.requireNonNull(passes, "passes");
        return new RecipeGraphPurifier(List.of(passes));
    }

    public static RecipeGraphPurifier ofAll(List<GraphPurificationPass> passes) {
        Objects.requireNonNull(passes, "passes");
        return new RecipeGraphPurifier(passes);
    }

    public List<GraphPurificationPass> passes() {
        return passes;
    }

    public RecipeGraphPurifier withPass(GraphPurificationPass pass) {
        Objects.requireNonNull(pass, "pass");
        List<GraphPurificationPass> next = new ArrayList<>(passes.size() + 1);
        for (GraphPurificationPass existing : passes) {
            if (!existing.id().equals(pass.id())) {
                next.add(existing);
            }
        }
        next.add(pass);
        return new RecipeGraphPurifier(next);
    }

    public RecipeGraphPurifier withoutPass(Namespace passId) {
        Objects.requireNonNull(passId, "passId");
        List<GraphPurificationPass> next = new ArrayList<>(passes.size());
        for (GraphPurificationPass existing : passes) {
            if (!existing.id().equals(passId)) {
                next.add(existing);
            }
        }
        return new RecipeGraphPurifier(next);
    }

    public PurifiedRecipeGraph run(RawRecipeGraph layer0) {
        return run(layer0, PurificationConfig.defaults);
    }

    public PurifiedRecipeGraph run(RawRecipeGraph layer0, PurificationConfig config) {
        Objects.requireNonNull(layer0, "layer0");
        Objects.requireNonNull(config, "config");

        long totalStartNanos = System.nanoTime();
        MutableRecipeGraph working = new MutableRecipeGraph(layer0);

        List<GraphPurificationPass> ordered = new ArrayList<>(passes);
        ordered.sort(
            Comparator.<GraphPurificationPass>comparingInt(p -> p.phase().ordinal())
                    .thenComparingInt(config::effectiveOrder)
                    .thenComparing(p -> p.id().toString())
        );

        List<PassAuditEntry> auditEntries = new ArrayList<>(ordered.size());
        for (GraphPurificationPass pass : ordered) {
            if (!config.isEnabled(pass.id())) {
                auditEntries.add(PassAuditEntry.skipped(pass));
                continue;
            }
            long passStart = System.nanoTime();
            PassAuditEntry entry = pass.run(working, config);
            long passElapsedMicros = (System.nanoTime() - passStart) / 1_000L;
            auditEntries.add(entry.withElapsedMicros(passElapsedMicros));
        }

        long totalElapsedMicros = (System.nanoTime() - totalStartNanos) / 1_000L;
        return PurifiedRecipeGraph.freeze(working, auditEntries, totalElapsedMicros);
    }
}
