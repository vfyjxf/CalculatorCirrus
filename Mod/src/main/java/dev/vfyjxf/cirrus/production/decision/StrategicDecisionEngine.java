package dev.vfyjxf.cirrus.production.decision;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.CounterfactualImpact;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.DecisionCategory;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.DecisionChoice;
import dev.vfyjxf.cirrus.production.decision.StrategicDecision.HandoffTier;
import dev.vfyjxf.cirrus.production.session.DecisionAction;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cirrus.production.solver.SolverBackend;
import dev.vfyjxf.cirrus.production.solver.SolverCheckpoint;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver.CounterfactualProbeSummary;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * First-principles Value-of-Information (VoI) Strategic Decision Engine v2.
 *
 * <p>Surfaces only high-leverage, orthogonal decisions derived directly from the solver's
 * mathematical structure (zero mod/item hardcoding):
 * <ol>
 *     <li><b>Tier 1 (Hard Blocking):</b> rolled-up AND-clusters, wormhole gates, world-domain risk gates.</li>
 *     <li><b>Tier 2 (Soft Advisory, non-blocking):</b>
 *         <ul>
 *             <li>Foreign-ecosystem route fork comparison (via fast checkpoint counterfactual probe);</li>
 *             <li>High-leverage base-supply boundary suggestions (pruning deep repeated foundation subtrees);</li>
 *             <li>Pareto intent pivots (only shown when switching intent provably changes topology).</li>
 *         </ul>
 *     </li>
 * </ol>
 */
public final class StrategicDecisionEngine {

    private static final int maxSoftAdvisories = 3;

    private final UnifiedProductionSolver solver;

    public StrategicDecisionEngine(UnifiedProductionSolver solver) {
        this.solver = Objects.requireNonNull(solver, "solver");
    }

    public List<StrategicDecision> analyze(
        AnalyzedProductionModel model,
        BeliefReachabilityIndex index,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        @Nullable SolverCheckpoint checkpoint,
        SolverBackend backend
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(index, "index");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(backend, "backend");

        List<StrategicDecision> out = new ArrayList<>(6);

        // 1. Tier 1: Hard-blocking decisions (already rolled up into AND-clusters / domain gates by solver).
        for (BlockerDecision bd : plan.blockerDecisions()) {
            StrategicDecision sd = convertBlocker(bd);
            if (sd != null) {
                out.add(sd);
            }
        }

        // 2. Tier 2: Non-blocking high-leverage advisories only on feasible plans with no hard blockers.
        if (plan.isFeasible() && plan.blockerDecisions().isEmpty()) {
            List<StrategicDecision> advisories = new ArrayList<>(4);
            if (checkpoint != null && !checkpoint.isEarlyHandoff()) {
                StrategicDecision fork = detectForeignEcosystemFork(index, query, plan, checkpoint, backend);
                if (fork != null) {
                    advisories.add(fork);
                }
                StrategicDecision pivot = detectParetoIntentPivot(index, query, plan, checkpoint, backend);
                if (pivot != null) {
                    advisories.add(pivot);
                }
            }
            StrategicDecision baseSug = detectBaseSupplyTruncationCandidate(index.belief(), query, plan);
            if (baseSug != null) {
                advisories.add(baseSug);
            }
            advisories.sort((a, b) -> {
                int cmp = Double.compare(b.voiScore(), a.voiScore());
                return cmp != 0 ? cmp : a.decisionId().compareTo(b.decisionId());
            });
            for (int i = 0; i < Math.min(maxSoftAdvisories, advisories.size()); i++) {
                out.add(advisories.get(i));
            }
        }

        return List.copyOf(out);
    }

    private static @Nullable StrategicDecision convertBlocker(BlockerDecision bd) {
        List<DecisionAction> actions = DecisionAction.optionsForBlocker(bd);
        if (actions.isEmpty()) {
            return null;
        }
        DecisionCategory cat = switch (bd.kind()) {
            case wormholeGate -> DecisionCategory.wormholeGate;
            case worldDomainGate -> DecisionCategory.worldDomainGate;
            case coRequiredCluster, unownedFacilityChain, unreachableSourceScc, mandatoryBreederSeed ->
                DecisionCategory.blockerCluster;
        };
        int memberCount = Math.max(1, bd.involvedResources().size());
        double voi = switch (bd.kind()) {
            case wormholeGate -> 100.0;
            case worldDomainGate -> 92.0 + Math.min(8.0, memberCount * 2.0);
            case coRequiredCluster -> 85.0 + Math.min(15.0, memberCount * 3.0);
            case unownedFacilityChain -> 75.0;
            case mandatoryBreederSeed -> 70.0;
            case unreachableSourceScc -> 65.0;
        };
        List<DecisionChoice> choices = new ArrayList<>(actions.size());
        for (int i = 0; i < actions.size(); i++) {
            DecisionAction act = actions.get(i);
            String tag = switch (act.kind()) {
                case batch -> act.label().startsWith("Don't")
                        ? "Excludes " + memberCount + " prerequisites (forces alternative)"
                        : "Unblocks " + memberCount + " prerequisites in 1 click";
                case setWorldDomainAccess -> act.quantity() > 0L
                        ? "Unlocks domain (" + memberCount + " sources)"
                        : "Blocks domain (forces safe alternative)";
                case enableWormhole -> "Unlocks wormhole infrastructure";
                case confirmOwnedFacility -> "Zero build cost, unlocks machine chain";
                case confirmWorldSource -> "Marks world-obtainable";
                case setOwnedStock -> "Uses on-hand stock x" + act.quantity();
                case banResource -> "Forces alternative route";
                default -> act.label();
            };
            choices.add(
                new DecisionChoice(
                    bd.decisionId() + ":opt" + i,
                    act.label(),
                    act,
                    CounterfactualImpact.unblocking(act.kind() == DecisionAction.ActionKind.banResource ? 0 : memberCount, tag),
                    i == 0
                )
            );
        }
        return new StrategicDecision(
            bd.decisionId(),
            HandoffTier.hardBlocking,
            cat,
            bd.summary(),
            "Resolving this root-cause gate directly unlocks target reachability.",
            voi,
            bd.involvedResources(),
            choices
        );
    }

    private @Nullable StrategicDecision detectForeignEcosystemFork(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        SolverCheckpoint checkpoint,
        SolverBackend backend
    ) {
        if (plan.newFacilitiesToBuild().isEmpty()) {
            return null;
        }
        Set<String> nativeNs = computeNativeNamespaces(index.belief(), query);
        Map<String, List<StackKey>> foreignFacsByNs = new LinkedHashMap<>();
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            String ns = namespaceOf(fac);
            if (!nativeNs.contains(ns)) {
                foreignFacsByNs.computeIfAbsent(ns, k -> new ArrayList<>(2)).add(fac);
            }
        }
        if (foreignFacsByNs.isEmpty()) {
            return null;
        }

        CounterfactualProbeSummary alt = solver.probeCounterfactual(
            checkpoint,
            index,
            foreignFacsByNs.keySet(),
            null,
            backend
        );
        if (alt == null) {
            return null;
        }

        int curSteps = plan.transientSteps().size();
        int curNewFacs = plan.newFacilitiesToBuild().size();
        Set<String> foreignSet = foreignFacsByNs.keySet();
        String foreignLabel = String.join(", ", foreignSet);

        List<StackKey> subjects = new ArrayList<>();
        for (List<StackKey> l : foreignFacsByNs.values()) {
            subjects.addAll(l);
        }

        List<DecisionChoice> choices = new ArrayList<>(3);
        if (alt.feasible()) {
            int stepDelta = alt.activeBranches() - curSteps;
            int facDelta = alt.newFacilities() - curNewFacs;
            int ecoDelta = -foreignSet.size();
            List<DecisionAction> avoidActions = new ArrayList<>(foreignSet.size());
            for (String ns : foreignSet) {
                avoidActions.add(
                    DecisionAction.setEcosystemStance(
                        ns,
                        EcosystemStance.avoid,
                        "Route fork: avoid foreign ecosystem '" + ns + "'"
                    )
                );
            }
            DecisionAction avoidAct = avoidActions.size() == 1
                    ? avoidActions.getFirst()
                    : DecisionAction.batch("Avoid foreign mods (" + foreignLabel + ")", avoidActions, "Route fork avoid");
            choices.add(
                new DecisionChoice(
                    "fork:avoid_foreign",
                    "Stay in native tech (" + formatDelta(facDelta, "machines") + ", " + formatDelta(stepDelta, "steps") + ")",
                    avoidAct,
                    new CounterfactualImpact(
                        true,
                        stepDelta,
                        facDelta,
                        ecoDelta,
                        alt.objectiveValue(),
                        0,
                        "Avoids " + foreignSet.size() + " foreign mod(s)"
                    ),
                    facDelta < 0
                )
            );
        } else {
            // Still inform the player transparently that avoiding these foreign ecosystems has no local alternative!
            List<DecisionAction> banActions = new ArrayList<>(foreignSet.size());
            for (String ns : foreignSet) {
                banActions.add(
                    DecisionAction.setEcosystemStance(
                        ns,
                        EcosystemStance.banned,
                        "Ban foreign ecosystem '" + ns + "'"
                    )
                );
            }
            choices.add(
                new DecisionChoice(
                    "fork:avoid_unavailable",
                    "Exclude " + foreignLabel + " (no alternate route in current RMP)",
                    banActions.size() == 1
                            ? banActions.getFirst()
                            : DecisionAction.batch("Ban " + foreignLabel, banActions, "Ban foreign"),
                    CounterfactualImpact.deadEnd("Warning: likely unreachable without " + foreignLabel),
                    false
                )
            );
        }

        List<DecisionAction> establishActions = new ArrayList<>(foreignSet.size());
        for (String ns : foreignSet) {
            establishActions.add(
                DecisionAction.setEcosystemStance(
                    ns,
                    EcosystemStance.established,
                    "Mark '" + ns + "' as established mod ecosystem"
                )
            );
        }
        DecisionAction keepAct = establishActions.size() == 1
                ? establishActions.getFirst()
                : DecisionAction.batch("Adopt " + foreignLabel + " ecosystem", establishActions, "Adopt foreign");
        choices.add(
            new DecisionChoice(
                "fork:adopt_foreign",
                "Keep route & mark " + foreignLabel + " as established",
                keepAct,
                new CounterfactualImpact(
                    true,
                    0,
                    0,
                    0,
                    0.0,
                    0,
                    "Discounts future " + foreignLabel + " machines"
                ),
                !alt.feasible()
            )
        );

        double voi = 50.0 + foreignSet.size() * 12.0 + (alt.feasible() ? 15.0 : 0.0);
        return new StrategicDecision(
            "fork:eco:" + foreignLabel,
            HandoffTier.softAdvisory,
            DecisionCategory.routeFork,
            "Foreign tech branch detected (" + foreignLabel + ", " + subjects.size() + " new machine(s))",
            alt.feasible()
                    ? "A native-ecosystem alternative exists. Pick your preferred tech direction."
                    : "Current plan introduces machines from " + foreignLabel + "; mark as established if you already play this mod.",
            voi,
            subjects,
            choices
        );
    }

    private @Nullable StrategicDecision detectParetoIntentPivot(
        BeliefReachabilityIndex index,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        SolverCheckpoint checkpoint,
        SolverBackend backend
    ) {
        if (plan.newFacilitiesToBuild().size() < 2) {
            return null;
        }
        ObjectiveProfile targetProfile = query.objectiveProfile() == ObjectiveProfile.oneOffHandcraft
                ? ObjectiveProfile.minimalRawResources
                : ObjectiveProfile.oneOffHandcraft;
        CounterfactualProbeSummary probe = solver.probeCounterfactual(
            checkpoint,
            index,
            Set.of(),
            targetProfile,
            backend
        );
        if (probe == null || !probe.feasible()) {
            return null;
        }
        int curFacs = plan.newFacilitiesToBuild().size();
        int curSteps = plan.transientSteps().size();
        int facDelta = probe.newFacilities() - curFacs;
        int stepDelta = probe.activeBranches() - curSteps;
        // Only surface an intent pivot when switching intent genuinely moves to a distinct Pareto knee!
        if (Math.abs(facDelta) < 1 && Math.abs(stepDelta) < 3) {
            return null;
        }
        DecisionAction act = DecisionAction.setObjectiveProfile(
            targetProfile,
            "Pareto intent pivot from " + query.objectiveProfile().name()
        );
        String label = targetProfile == ObjectiveProfile.oneOffHandcraft
                ? "Switch to One-Off Handcraft (" + formatDelta(facDelta, "machines") + ", " + formatDelta(stepDelta, "steps") + ")"
                : "Switch to Yield-Maximized (" + formatDelta(facDelta, "machines") + ", " + formatDelta(stepDelta, "steps") + ")";
        return new StrategicDecision(
            "intent:" + targetProfile.name(),
            HandoffTier.softAdvisory,
            DecisionCategory.intentPivot,
            "Distinct Pareto trade-off available (" + targetProfile.name() + ")",
            "Switching crafting intent changes the machine vs. resource trade-off on this plan.",
            35.0 + Math.abs(facDelta) * 8.0,
            List.of(),
            List.of(
                new DecisionChoice(
                    "intent:switch:" + targetProfile.name(),
                    label,
                    act,
                    new CounterfactualImpact(
                        true,
                        stepDelta,
                        facDelta,
                        0,
                        probe.objectiveValue(),
                        0,
                        formatDelta(facDelta, "machines")
                    ),
                    facDelta < 0
                )
            )
        );
    }

    /**
     * Identifies a single high-leverage intermediate whose upstream dependency subtree accounts for
     * >= 4 steps and >= 25% of the plan, recommending marking it as an unbounded base-supply boundary.
     */
    private static @Nullable StrategicDecision detectBaseSupplyTruncationCandidate(
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan
    ) {
        List<TransientStep> steps = plan.transientSteps();
        int totalSteps = steps.size();
        if (totalSteps < 10) {
            return null;
        }
        Map<StackKey, List<Integer>> producerSteps = new HashMap<>(totalSteps * 2);
        for (int i = 0; i < totalSteps; i++) {
            for (StackKey out : steps.get(i).outputs().keySet()) {
                producerSteps.computeIfAbsent(out, k -> new ArrayList<>(2)).add(i);
            }
        }
        Set<StackKey> targets = query.transientDemands().keySet();

        StackKey bestCandidate = null;
        int bestPrunedSteps = 0;
        for (Map.Entry<StackKey, List<Integer>> e : producerSteps.entrySet()) {
            StackKey item = e.getKey();
            if (targets.contains(item) || belief.isBaseSupply(item)) {
                continue;
            }
            // Count upstream ancestor steps reachable exclusively through this item's producer steps.
            Set<Integer> ancestors = new HashSet<>();
            ArrayDeque<Integer> q = new ArrayDeque<>(e.getValue());
            ancestors.addAll(e.getValue());
            while (!q.isEmpty()) {
                int si = q.poll();
                for (StackKey in : steps.get(si).inputs().keySet()) {
                    List<Integer> prods = producerSteps.get(in);
                    if (prods != null) {
                        for (int pi : prods) {
                            if (ancestors.add(pi)) {
                                q.add(pi);
                            }
                        }
                    }
                }
            }
            int size = ancestors.size();
            if (size >= 4 && size * 4 >= totalSteps && size < totalSteps - 1) {
                if (size > bestPrunedSteps
                        || (size == bestPrunedSteps
                                && bestCandidate != null
                                && item.displayId().compareTo(bestCandidate.displayId()) < 0)) {
                    bestPrunedSteps = size;
                    bestCandidate = item;
                }
            }
        }
        if (bestCandidate == null) {
            return null;
        }
        DecisionAction act = DecisionAction.setBaseSupply(
            bestCandidate,
            "Base supply boundary suggestion (-" + bestPrunedSteps + " steps)"
        );
        return new StrategicDecision(
            "base_supply:" + bestCandidate.displayId(),
            HandoffTier.softAdvisory,
            DecisionCategory.baseSupplySuggestion,
            "Mark '" + bestCandidate.displayId() + "' as base supply (prunes ~" + bestPrunedSteps + " steps)",
            "This intermediate's upstream crafting chain accounts for " + bestPrunedSteps + " of " + totalSteps + " steps.",
            30.0 + bestPrunedSteps * 1.5,
            List.of(bestCandidate),
            List.of(
                new DecisionChoice(
                    "base_supply:accept",
                    "Treat " + bestCandidate.displayId() + " as abundant base supply (-" + bestPrunedSteps + " steps)",
                    act,
                    new CounterfactualImpact(
                        true,
                        -bestPrunedSteps,
                        0,
                        0,
                        0.0,
                        0,
                        "Prunes ~" + bestPrunedSteps + " foundation steps"
                    ),
                    true
                )
            )
        );
    }

    private static Set<String> computeNativeNamespaces(ProductionBeliefSnapshot belief, ProductionQuery query) {
        Set<String> nativeNs = new HashSet<>(8);
        nativeNs.add("minecraft");
        for (StackKey tk : query.transientDemands().keySet()) {
            nativeNs.add(namespaceOf(tk));
        }
        for (StackKey sk : query.steadyStateRatesPerSecond().keySet()) {
            nativeNs.add(namespaceOf(sk));
        }
        for (StackKey fk : belief.ownedFacilityCounts().keySet()) {
            nativeNs.add(namespaceOf(fk));
        }
        for (Map.Entry<String, EcosystemStance> ee : belief.ecosystemStances().entrySet()) {
            if (ee.getValue() == EcosystemStance.established) {
                nativeNs.add(ee.getKey());
            }
        }
        return nativeNs;
    }

    private static String namespaceOf(StackKey key) {
        String id = key.displayId();
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "minecraft";
    }

    private static String formatDelta(int delta, String unit) {
        if (delta == 0) {
            return "same " + unit;
        }
        return (delta > 0 ? "+" : "") + delta + " " + unit;
    }
}
