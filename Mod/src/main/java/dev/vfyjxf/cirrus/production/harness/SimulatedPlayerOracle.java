package dev.vfyjxf.cirrus.production.harness;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.ResumeContinuityReport;
import dev.vfyjxf.cirrus.production.session.DecisionAction;
import dev.vfyjxf.cirrus.production.session.ProductionSession;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic multi-turn player simulator for benchmarking interactive handoff -> decision ->
 * resume loops without human clicking.
 */
public final class SimulatedPlayerOracle {

    public enum Persona {
        /** Confirms world sources and owned facilities aggressively to test fast convergence. */
        cooperativeBuilder,
        /** Rejects wormholes and bans unknown non-root resources first to stress alternative routing. */
        strictVanillaNoWormhole
    }

    public record TurnRecord(
        int turnIndex,
        int blockersBefore,
        String chosenActionLabel,
        String chosenActionKind,
        double resumeWallMs,
        int blockersAfter,
        boolean feasibleAfter
    ) {}

    public record SimulationOutcome(
        MaterializedProductionPlan initialPlan,
        MaterializedProductionPlan finalPlan,
        ProductionBeliefSnapshot finalBelief,
        ResumeContinuityReport continuityReport,
        List<TurnRecord> turns
    ) {}

    private SimulatedPlayerOracle() {}

    public static SimulationOutcome simulate(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot initialBelief,
        ProductionQuery query,
        MaterializedProductionPlan initialPlan,
        double initialWallMs,
        Persona persona,
        int maxTurns
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(initialBelief, "initialBelief");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(initialPlan, "initialPlan");
        Objects.requireNonNull(persona, "persona");

        if (initialPlan.blockerDecisions().isEmpty() || maxTurns <= 0) {
            ResumeContinuityReport report = new ResumeContinuityReport(
                0,
                initialPlan.isFeasible(),
                false,
                initialWallMs,
                0.0,
                0.0,
                1.0
            );
            return new SimulationOutcome(initialPlan, initialPlan, initialBelief, report, List.of());
        }

        // Seed a fresh ProductionSession from the initial belief snapshot.
        ProductionBeliefStore store = new ProductionBeliefStore();
        seedStore(store, initialBelief);
        ProductionSession session = new ProductionSession(model, store, new PureJavaMipBackend());

        // Seed session active query without duplicating cold solve work unnecessarily on turn 0.
        MaterializedProductionPlan curPlan = initialPlan;
        List<TurnRecord> turns = new ArrayList<>();
        Set<Set<String>> seenBlockerSets = new HashSet<>();
        seenBlockerSets.add(blockerIdSet(initialPlan.blockerDecisions()));
        boolean pingPong = false;
        double sumResumeMs = 0.0;
        double maxResumeMs = 0.0;
        int initialBlockers = initialPlan.blockerDecisions().size();

        // Prime activeQuery in session so applyAction triggers replan.
        session.solve(query);
        curPlan = session.latestPlan() != null ? session.latestPlan() : initialPlan;

        for (int turn = 1; turn <= maxTurns; turn++) {
            List<BlockerDecision> blockers = curPlan.blockerDecisions();
            if (blockers.isEmpty()) {
                break;
            }
            DecisionAction chosen = chooseAction(blockers.getFirst(), persona);
            if (chosen == null) {
                break;
            }
            int beforeCount = blockers.size();
            long t0 = System.nanoTime();
            MaterializedProductionPlan nextPlan = session.applyAction(chosen);
            double resumeMs = (System.nanoTime() - t0) / 1_000_000.0;
            sumResumeMs += resumeMs;
            if (resumeMs > maxResumeMs) {
                maxResumeMs = resumeMs;
            }
            if (nextPlan == null) {
                break;
            }
            curPlan = nextPlan;
            int afterCount = curPlan.blockerDecisions().size();
            turns.add(
                new TurnRecord(
                    turn,
                    beforeCount,
                    chosen.label(),
                    chosen.kind().name(),
                    resumeMs,
                    afterCount,
                    curPlan.isFeasible()
                )
            );
            if (afterCount == 0) {
                break;
            }
            Set<String> nextSet = blockerIdSet(curPlan.blockerDecisions());
            if (!seenBlockerSets.add(nextSet)) {
                pingPong = true;
                break;
            }
        }

        boolean converged = curPlan.isFeasible() && curPlan.blockerDecisions().isEmpty();
        double meanResume = turns.isEmpty() ? 0.0 : sumResumeMs / turns.size();
        int finalBlockers = curPlan.blockerDecisions().size();
        double collapseRatio = initialBlockers > 0
                ? (double) (initialBlockers - finalBlockers) / initialBlockers
                : 1.0;

        ResumeContinuityReport report = new ResumeContinuityReport(
            turns.size(),
            converged,
            pingPong,
            initialWallMs,
            meanResume,
            maxResumeMs,
            collapseRatio
        );
        return new SimulationOutcome(initialPlan, curPlan, store.snapshot(), report, List.copyOf(turns));
    }

    private static @Nullable DecisionAction chooseAction(BlockerDecision blocker, Persona persona) {
        List<DecisionAction> opts = DecisionAction.optionsForBlocker(blocker);
        if (opts.isEmpty()) {
            return null;
        }
        if (persona == Persona.strictVanillaNoWormhole) {
            if (blocker.kind() == BlockerDecision.BlockerKind.wormholeGate) {
                return null;
            }
            if (blocker.kind() == BlockerDecision.BlockerKind.worldDomainGate) {
                for (DecisionAction opt : opts) {
                    if (opt.kind() == DecisionAction.ActionKind.setWorldDomainAccess && opt.quantity() == 0L) {
                        return opt;
                    }
                }
            }
            for (DecisionAction opt : opts) {
                if (opt.kind() == DecisionAction.ActionKind.banResource
                        || (opt.kind() == DecisionAction.ActionKind.batch && opt.label().startsWith("Don't"))) {
                    return opt;
                }
            }
        }
        return opts.getFirst();
    }

    private static Set<String> blockerIdSet(List<BlockerDecision> blockers) {
        Set<String> ids = new LinkedHashSet<>(blockers.size() * 2);
        for (BlockerDecision bd : blockers) {
            ids.add(bd.decisionId());
        }
        return ids;
    }

    private static void seedStore(ProductionBeliefStore store, ProductionBeliefSnapshot snap) {
        snap.ownedStock().forEach(
            (k, v) -> store.setOwnedStock(k, v, BeliefProvenance.playerConfirmed, "scenario")
        );
        snap.ownedFacilityCounts().forEach(
            (k, v) -> store.confirmOwnedFacility(k, v, BeliefProvenance.playerConfirmed, "scenario")
        );
        for (StackKey k : snap.baseSupplyResources()) {
            store.setBaseSupply(k, true, BeliefProvenance.playerConfirmed, "scenario");
        }
        snap.ecosystemStances().forEach(
            (ns, stance) -> store.setEcosystemStance(ns, stance, BeliefProvenance.playerConfirmed, "scenario")
        );
        snap.worldDomainAccess().forEach(
            (dom, allowed) -> store.setWorldDomainAccess(dom, allowed, BeliefProvenance.playerConfirmed, "scenario")
        );
        for (StackKey k : snap.preferredResources()) {
            store.preferResource(k, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (StackKey k : snap.confirmedWorldSources()) {
            store.confirmWorldSource(k, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (StackKey k : snap.blockedWorldSources()) {
            store.blockWorldSource(k, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (StackKey k : snap.bannedResources()) {
            store.banResource(k, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (String wh : snap.enabledWormholeIds()) {
            store.enableWormhole(wh, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (var rk : snap.pinnedRecipes()) {
            store.pinRecipe(rk, BeliefProvenance.playerConfirmed, "scenario");
        }
        for (var rk : snap.bannedRecipes()) {
            store.banRecipe(rk, BeliefProvenance.playerConfirmed, "scenario");
        }
    }
}
