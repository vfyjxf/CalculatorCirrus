package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Structured minimal root-cause decision surfaced by Phase A lexicographic abductive solving.
 *
 * <p>Replaces brittle 1-hop/2-hop world-drop heuristics: every blocker corresponds either to a
 * zero-in-degree strongly connected component of the unreachable subgraph, a mandatory breeder
 * seed requirement, an unbuildable facility chain, or a gated wormhole infrastructure system.
 */
public record BlockerDecision(
    String decisionId,
    BlockerKind kind,
    List<ComponentStackKey> involvedResources,
    @Nullable String wormholeId,
    double assumedMacroAmount,
    String summary
) {
    public enum BlockerKind {
        /** Zero-in-degree minimal unreachable source SCC (1-node missing drop or k-node interlock cycle). */
        unreachableSourceScc,
        /** Required machine or reusable catalyst whose build tree is unreachable. */
        unownedFacilityChain,
        /** Mandatory breeder SCC requiring at least one starter seed to bootstrap. */
        mandatoryBreederSeed,
        /** Unconfirmed wormhole system or mod-namespace cut that would unblock the target. */
        wormholeGate
    }

    public BlockerDecision {
        Objects.requireNonNull(decisionId, "decisionId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(involvedResources, "involvedResources");
        Objects.requireNonNull(summary, "summary");
        involvedResources = List.copyOf(involvedResources);
    }
}
