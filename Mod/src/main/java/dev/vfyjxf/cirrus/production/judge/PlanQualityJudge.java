package dev.vfyjxf.cirrus.production.judge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.ContextSatisfactionReport;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.FindingSeverity;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.OverallVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.QualityFinding;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.ResumeContinuityReport;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.SemanticScoreBreakdown;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.StopHandoffReport;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.StopVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.TargetReferenceSummary;
import dev.vfyjxf.cirrus.production.judge.RewardModelAlgebra.AggregationResult;
import dev.vfyjxf.cirrus.production.judge.RewardModelAlgebra.RewardHead;
import dev.vfyjxf.cirrus.production.judge.StepProcessAssessment.ProcessSummary;
import dev.vfyjxf.cirrus.production.judge.TargetReferenceProfile.ModelIntrinsicTables;
import dev.vfyjxf.cirrus.production.judge.TargetReferenceProfile.TargetBaseline;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Reward-Model-grade 4-layer production plan evaluator, validator, and handoff judge.
 *
 * <p>Architecture modeled directly on Process + Outcome Reward Models (PRM + ORM):
 * <ol>
 *     <li><b>Head 0 — Hard Constitutional Gate</b>: exact integer conservation, target fulfillment,
 *         cycle bootstrap validity, and strict context compliance (zero banned leaks, zero pin
 *         violations, zero duplicate machine builds, zero unconfirmed wormholes).</li>
 *     <li><b>Target-Normalized Intrinsic Reference</b> ({@link TargetReferenceProfile}): computes
 *         solver-independent structural floors {@code (S*, E*, N*, M*)} so simple vanilla items and
 *         100-step endgame stars are judged fairly by <i>regret relative to target complexity</i>.</li>
 *     <li><b>6 Orthogonal Factorized Reward Heads</b> ({@link RewardModelAlgebra}):
 *         <ul>
 *             <li>{@code outcomeEfficiency} (0.22): step count &amp; unit-normalized world effort regret</li>
 *             <li>{@code processStepSanity} (0.26): per-step PRM ({@link StepProcessAssessment})</li>
 *             <li>{@code techEcosystemCoherence} (0.18): extraneous foreign-ecosystem machine sprawl</li>
 *             <li>{@code resourceWasteHygiene} (0.14): excess waste above batch-rounding floor + tag consistency</li>
 *             <li>{@code contextFidelity} (0.10): soft context adherence (stock reuse, system preferences)</li>
 *             <li>{@code handoffCalibration} (0.10): stop/handoff 2x2 accuracy + fragmentation + resume continuity</li>
 *         </ul>
 *     </li>
 *     <li><b>Anti-Reward-Hacking Completion Guard</b>: discounts incomplete conditional stubs that
 *         short-circuit via assumed targets so a 1-step conditional draft can never score 100.</li>
 * </ol>
 */
public final class PlanQualityJudge {

    private static final double highRiskWorldDifficultyThreshold = 15.0;
    private static final Map<QuotientGraph, Map<CompiledRecipeKey, Integer>> recipeIdCache = new WeakHashMap<>();
    private final PlanExecutionVerifier executionVerifier = new PlanExecutionVerifier();

    public PlanVerificationReport verifyExecution(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        @Nullable SolvedFlowResult flow,
        MaterializedProductionPlan plan
    ) {
        return executionVerifier.verify(model, belief, reachability, query, flow, plan);
    }

    public PlanQualityVerdict judge(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        MaterializedProductionPlan plan
    ) {
        return judge(model, belief, reachability, query, plan, null);
    }

    public PlanQualityVerdict judge(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        @Nullable ResumeContinuityReport resumeReport
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(belief, "belief");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(plan, "plan");

        List<QualityFinding> findings = new ArrayList<>();
        ModelIntrinsicTables tables = TargetReferenceProfile.tablesFor(model);
        TargetBaseline baseline = tables.baselineFor(query.transientDemands(), belief);

        // Head 0: Hard Correctness + Hard Context Gate.
        boolean hardCorrect = evaluateHardCorrectness(model, query, plan, findings);
        ContextSatisfactionReport contextReport = evaluateContextSatisfaction(model, belief, query, plan, findings);
        if (!contextReport.allSatisfied()) {
            hardCorrect = false;
        }

        // Stop / Handoff Verdict (uses TargetBaseline so essential multi-mod targets aren't false MissedStops!).
        StopHandoffReport stopReport = evaluateStopHandoff(model, baseline, belief, reachability, query, plan, findings);

        if (!plan.isFeasible()) {
            return new PlanQualityVerdict(
                hardCorrect ? OverallVerdict.warn : OverallVerdict.hardFail,
                hardCorrect,
                0.0,
                0.0,
                TargetReferenceSummary.empty,
                List.of(),
                ProcessSummary.empty,
                contextReport,
                SemanticScoreBreakdown.zero,
                stopReport,
                resumeReport,
                findings
            );
        }

        // Evaluate all 6 factorized reward heads against the intrinsic baseline.
        ProcessSummary prm = StepProcessAssessment.evaluate(model, tables, baseline, belief, query, plan);
        recordProcessFindings(prm, findings);

        // Head 1: Outcome Efficiency (step regret + unit-normalized world effort regret)
        OutcomeEval outcome = evaluateOutcomeEfficiency(model, baseline, belief, query, plan, findings);

        // Head 2: Process Step Sanity (per-step PRM)
        double prmRegret = -Math.log(Math.max(1e-4, prm.aggregateProcessScore01()));
        RewardHead headProcess = new RewardHead(
            "processStepSanity",
            0.26,
            prmRegret,
            prm.aggregateProcessScore01(),
            0.0,
            String.format(
                Locale.ROOT,
                "steps=%d mean=%.2f min=%.2f (valDestr=%d churn=%d foreign=%d tier=%d orphan=%d)",
                prm.totalSteps(),
                prm.meanStepScore01(),
                prm.minStepScore01(),
                prm.valueDestructionSteps(),
                prm.conversionChurnSteps(),
                prm.foreignTechDetourSteps(),
                prm.tierRegretSteps(),
                prm.orphanSteps()
            )
        );

        // Head 3: Tech Ecosystem Coherence (extraneous non-essential foreign machines/mods)
        TechEval tech = evaluateTechEcosystemCoherence(baseline, plan, findings);

        // Head 4: Resource & Waste Hygiene (excess waste above rounding floor + tag family consistency)
        RewardHead headWaste = evaluateResourceAndWasteHygiene(model, query, plan, findings);

        // Head 5: Soft Context Fidelity (stock utilization + preferred/avoided systems)
        RewardHead headContext = evaluateSoftContextFidelity(belief, plan, contextReport, findings);

        // Head 6: Handoff & Resume Calibration (stop 2x2 + blocker rollup + resume SLA/convergence)
        RewardHead headHandoff = evaluateHandoffCalibration(stopReport, resumeReport, findings);

        List<RewardHead> rawHeads = List.of(
            outcome.head(),
            headProcess,
            tech.head(),
            headWaste,
            headContext,
            headHandoff
        );

        // Anti-reward-hacking completion guard: discount conditional stubs with heavy unverified assumptions.
        double completionFactor = computeCompletionFactor(plan);
        AggregationResult agg = RewardModelAlgebra.aggregate(rawHeads, completionFactor);
        double finalScore = hardCorrect ? agg.compositeScore() : 0.0;

        SemanticScoreBreakdown breakdown = new SemanticScoreBreakdown(
            outcome.head().score01() * 100.0,
            headProcess.score01() * 100.0,
            tech.head().score01() * 100.0,
            headWaste.score01() * 100.0,
            headContext.score01() * 100.0,
            headHandoff.score01() * 100.0,
            finalScore
        );

        TargetReferenceSummary refSummary = new TargetReferenceSummary(
            baseline.minCanonicalSteps(),
            plan.transientSteps().size(),
            outcome.stepRegretRatio(),
            baseline.minWorldEffort(),
            outcome.actualWorldEffort(),
            outcome.effortRegretRatio(),
            baseline.essentialMachineCount(),
            tech.extraForeignMachines()
        );

        OverallVerdict overall;
        if (!hardCorrect) {
            overall = OverallVerdict.hardFail;
        } else
            if (stopReport.verdict() == StopVerdict.falseStop
                    || stopReport.verdict() == StopVerdict.missedStop
                    || finalScore < 68.0
                    || hasSeverity(findings, FindingSeverity.critical)) {
                        overall = OverallVerdict.warn;
                    } else {
                        overall = OverallVerdict.pass;
                    }

        return new PlanQualityVerdict(
            overall,
            hardCorrect,
            finalScore,
            completionFactor,
            refSummary,
            agg.attributedHeads(),
            prm,
            contextReport,
            breakdown,
            stopReport,
            resumeReport,
            findings
        );
    }

    private record OutcomeEval(RewardHead head, double stepRegretRatio, double actualWorldEffort, double effortRegretRatio) {}

    private static OutcomeEval evaluateOutcomeEfficiency(
        AnalyzedProductionModel model,
        TargetBaseline baseline,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        WorldTruthSnapshot wt = uni.worldTruth();

        int actualSteps = plan.transientSteps().size();
        int refSteps = baseline.hasStepBaseline() ? Math.max(1, baseline.minCanonicalSteps()) : actualSteps;
        // Allow small organic slack (+2 steps or +35%) before charging step regret so normal multi-input
        // trees are not nickeled-and-dimed, while a 19-step or 55-step Piston gets heavily penalized!
        // When a target has no grounded zero-assumption step baseline (e.g. cycle-gated pack), stay neutral (0 regret).
        double allowedSteps = Math.max(refSteps * 1.35 + 2.0, refSteps + 3.0);
        double stepRegret = baseline.hasStepBaseline() && actualSteps > allowedSteps
                ? (actualSteps - allowedSteps) / Math.max(2.0, refSteps)
                : 0.0;

        // Direct acquire of a craftable target with zero crafting steps (and not stock/confirmed) = strong regret.
        double directAcquireRegret = 0.0;
        if (actualSteps == 0 && !plan.worldResourcesAcquired().isEmpty()) {
            for (StackKey tk : query.transientDemands().keySet()) {
                int rid = uni.resourceIdOf(tk);
                if (rid >= 0
                        && qg.producersOfClass(qg.classIdOfResource(rid)).length > 0
                        && belief.ownedStockAmount(tk) < query.transientDemands().getOrDefault(tk, 0L)
                        && !belief.confirmedWorldSources().contains(tk)) {
                    directAcquireRegret += 2.0;
                    findings.add(
                        new QualityFinding(
                            "DIRECT_ACQUIRE_CRAFTABLE_TARGET",
                            FindingSeverity.warning,
                            "outcomeEfficiency",
                            35.0,
                            "Craftable target " + tk.displayId() + " satisfied via direct world acquisition"
                        )
                    );
                }
            }
        }

        // Unit-normalized world effort (1000 mB fluid = 1 bucket unit, not 1000 items!).
        double actualEffort = 0.0;
        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            double diff = wt.effectiveDifficulty(we.getKey());
            if (!Double.isFinite(diff)) {
                diff = 1.0;
            }
            double units = Math.min(500.0, TargetReferenceProfile.normalizedQuantity(we.getKey(), we.getValue()));
            actualEffort += diff * units;
        }
        for (Map.Entry<StackKey, Long> ae : plan.assumedResources().entrySet()) {
            double units = Math.min(500.0, TargetReferenceProfile.normalizedQuantity(ae.getKey(), ae.getValue()));
            actualEffort += 4.0 * units;
        }

        double refEffort = baseline.hasEffortBaseline() ? Math.max(1.0, baseline.minWorldEffort()) : Math.max(1.0, actualEffort);
        double effortRatio = actualEffort / refEffort;
        // Tolerance up to 3.5x intrinsic baseline before smooth log-effort regret kicks in.
        double effortRegret = baseline.hasEffortBaseline() && effortRatio > 3.5 ? Math.log(effortRatio / 3.5) : 0.0;

        if (stepRegret > 0.75) {
            findings.add(
                new QualityFinding(
                    "EXCESSIVE_STEP_BLOAT",
                    stepRegret > 2.0 ? FindingSeverity.warning : FindingSeverity.info,
                    "outcomeEfficiency",
                    Math.min(40.0, stepRegret * 12.0),
                    String.format(
                        Locale.ROOT,
                        "Plan uses %d steps vs intrinsic floor %d (stepRegret=%.2f)",
                        actualSteps,
                        refSteps,
                        stepRegret
                    )
                )
            );
        }
        if (effortRegret > 0.7) {
            findings.add(
                new QualityFinding(
                    "EXCESSIVE_WORLD_EFFORT_REGRET",
                    FindingSeverity.info,
                    "outcomeEfficiency",
                    Math.min(35.0, effortRegret * 14.0),
                    String.format(
                        Locale.ROOT,
                        "World acquisition effort %.1f is %.1fx intrinsic baseline %.1f",
                        actualEffort,
                        effortRatio,
                        refEffort
                    )
                )
            );
        }

        double totalRegret = 0.65 * stepRegret + 0.45 * effortRegret + directAcquireRegret;
        double score01 = RewardModelAlgebra.regretToScore(totalRegret, 0.55);
        RewardHead head = new RewardHead(
            "outcomeEfficiency",
            0.22,
            totalRegret,
            score01,
            0.0,
            String.format(
                Locale.ROOT,
                "steps=%d/%d effort=%.1f/%.1f",
                actualSteps,
                refSteps,
                actualEffort,
                refEffort
            )
        );
        return new OutcomeEval(head, stepRegret, actualEffort, effortRegret);
    }

    private record TechEval(RewardHead head, int extraForeignMachines) {}

    private static TechEval evaluateTechEcosystemCoherence(
        TargetBaseline baseline,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        Set<String> essentialNs = baseline.essentialEcosystemNamespaces();
        Set<String> extraneousNamespaces = new LinkedHashSet<>();
        int extraForeignMachines = 0;

        for (StackKey fac : plan.newFacilitiesToBuild()) {
            String ns = TargetReferenceProfile.namespaceOf(fac);
            if (!"minecraft".equals(ns) && !essentialNs.contains(ns)) {
                extraForeignMachines++;
                extraneousNamespaces.add(ns);
            }
        }

        // Only penalize machines BEYOND the intrinsic essential machine count + small slack,
        // and strongly penalize opening unmotivated foreign mod ecosystems!
        int excessTotalMachines = Math.max(0, plan.newFacilitiesToBuild().size() - (baseline.essentialMachineCount() + 2));
        double regret = extraForeignMachines * 0.75 + extraneousNamespaces.size() * 0.55 + excessTotalMachines * 0.22;

        if (!extraneousNamespaces.isEmpty()) {
            findings.add(
                new QualityFinding(
                    "EXTRANEOUS_FOREIGN_TECH_SPRAWL",
                    extraneousNamespaces.size() >= 2 ? FindingSeverity.warning : FindingSeverity.info,
                    "techEcosystemCoherence",
                    Math.min(45.0, regret * 15.0),
                    "Built " + extraForeignMachines + " non-essential foreign machine(s) outside target ecosystem: " + extraneousNamespaces
                )
            );
        }

        double score01 = RewardModelAlgebra.regretToScore(regret, 0.55);
        RewardHead head = new RewardHead(
            "techEcosystemCoherence",
            0.18,
            regret,
            score01,
            0.0,
            "newFacs=" + plan.newFacilitiesToBuild().size()
                    + " essential=" + baseline.essentialMachineCount()
                    + " foreignExtra=" + extraForeignMachines
        );
        return new TechEval(head, extraForeignMachines);
    }

    private static RewardHead evaluateResourceAndWasteHygiene(
        AnalyzedProductionModel model,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        RecipeUniverse uni = model.universe();

        // 1. Unit-normalized excess surplus ABOVE each recipe's unavoidable single-batch rounding floor!
        Map<StackKey, Long> maxSingleBatchOut = new HashMap<>();
        for (TransientStep s : plan.transientSteps()) {
            long b = Math.max(1L, s.batches());
            for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                long perBatch = (oe.getValue() + b - 1L) / b;
                maxSingleBatchOut.merge(oe.getKey(), perBatch, Math::max);
            }
        }

        double excessWasteUnits = 0.0;
        for (Map.Entry<StackKey, Long> se : plan.transientSurplus().entrySet()) {
            long surplus = se.getValue();
            if (surplus <= 0L) {
                continue;
            }
            long roundingAllowance = Math.max(3L, maxSingleBatchOut.getOrDefault(se.getKey(), 1L) - 1L);
            // Fluids get at least 1 bucket (1000 mB) rounding allowance for container/bucket operations.
            if (TargetReferenceProfile.unitScaleFactor(se.getKey()) < 0.01) {
                roundingAllowance = Math.max(roundingAllowance, 1000L);
            }
            long trueExcess = Math.max(0L, surplus - roundingAllowance);
            if (trueExcess > 0L) {
                excessWasteUnits += TargetReferenceProfile.normalizedQuantity(se.getKey(), trueExcess);
            }
        }

        double targetUnits = 0.0;
        for (Map.Entry<StackKey, Long> td : query.transientDemands().entrySet()) {
            targetUnits += Math.max(1.0, TargetReferenceProfile.normalizedQuantity(td.getKey(), td.getValue()));
        }
        double scale = Math.max(8.0, targetUnits * 4.0 + plan.transientSteps().size() * 0.5);
        double wasteRegret = excessWasteUnits > scale
                ? Math.log1p((excessWasteUnits - scale) / scale)
                : 0.0;

        if (wasteRegret > 0.6) {
            findings.add(
                new QualityFinding(
                    "EXCESS_SURPLUS_ABOVE_ROUNDING",
                    FindingSeverity.info,
                    "resourceWasteHygiene",
                    Math.min(30.0, wasteRegret * 12.0),
                    String.format(
                        Locale.ROOT,
                        "Normalized excess surplus above batch rounding floor is %.1f units (scale %.1f)",
                        excessWasteUnits,
                        scale
                    )
                )
            );
        }

        // 2. Material family / tag patchwork check across shared multi-candidate input pools.
        Map<Integer, Set<StackKey>> chosenByPool = new HashMap<>();
        for (TransientStep s : plan.transientSteps()) {
            UniverseRecipe ur = uni.recipeByKey(s.recipeKey());
            if (ur == null) {
                continue;
            }
            for (ConsumedInputSlot slot : ur.consumedInputs()) {
                CandidatePool pool = uni.poolOf(slot.poolId());
                int[] mems = pool.memberIdsUnsafe();
                if (mems.length <= 1) {
                    continue;
                }
                for (int rid : mems) {
                    StackKey cand = uni.resourceOf(rid);
                    if (s.inputs().containsKey(cand)) {
                        chosenByPool.computeIfAbsent(slot.poolId(), k -> new LinkedHashSet<>()).add(cand);
                    }
                }
            }
        }
        int patchworkPools = 0;
        for (Set<StackKey> chosen : chosenByPool.values()) {
            if (chosen.size() >= 2) {
                int nonStock = 0;
                for (StackKey k : chosen) {
                    if (plan.ownedStockUsed().getOrDefault(k, 0L) == 0L) {
                        nonStock++;
                    }
                }
                if (nonStock >= 2) {
                    patchworkPools++;
                }
            }
        }
        double tagRegret = patchworkPools * 0.45;
        if (patchworkPools > 0) {
            findings.add(
                new QualityFinding(
                    "PATCHWORK_TAG_FAMILY",
                    FindingSeverity.info,
                    "resourceWasteHygiene",
                    Math.min(30.0, patchworkPools * 10.0),
                    patchworkPools + " shared tag/pool slot(s) mixed multiple non-stocked variants"
                )
            );
        }

        double totalRegret = wasteRegret + tagRegret;
        double score01 = RewardModelAlgebra.regretToScore(totalRegret, 0.55);
        return new RewardHead(
            "resourceWasteHygiene",
            0.14,
            totalRegret,
            score01,
            0.0,
            String.format(Locale.ROOT, "excessWaste=%.1f patchworkPools=%d", excessWasteUnits, patchworkPools)
        );
    }

    private static RewardHead evaluateSoftContextFidelity(
        ProductionBeliefSnapshot belief,
        MaterializedProductionPlan plan,
        ContextSatisfactionReport contextReport,
        List<QualityFinding> findings
    ) {
        int ignoredStock = contextReport.ignoredStockOpportunities();
        int avoidedSysSteps = 0;
        if (!belief.avoidedSystems().isEmpty()) {
            for (TransientStep s : plan.transientSteps()) {
                if (belief.avoidedSystems().contains(s.recipeKey().systemId())) {
                    avoidedSysSteps++;
                }
            }
        }
        if (avoidedSysSteps > 0) {
            findings.add(
                new QualityFinding(
                    "USED_AVOIDED_SYSTEM",
                    FindingSeverity.info,
                    "contextFidelity",
                    Math.min(25.0, avoidedSysSteps * 8.0),
                    "Executed " + avoidedSysSteps + " step(s) in player-avoided system(s)"
                )
            );
        }
        double regret = ignoredStock * 0.45 + avoidedSysSteps * 0.50;
        double score01 = RewardModelAlgebra.regretToScore(regret, 0.65);
        return new RewardHead(
            "contextFidelity",
            0.10,
            regret,
            score01,
            0.0,
            "ignoredStock=" + ignoredStock + " avoidedSys=" + avoidedSysSteps
        );
    }

    private static RewardHead evaluateHandoffCalibration(
        StopHandoffReport stopReport,
        @Nullable ResumeContinuityReport resumeReport,
        List<QualityFinding> findings
    ) {
        double regret = 0.0;
        if (stopReport.verdict() == StopVerdict.falseStop) {
            regret += 1.6;
        } else if (stopReport.verdict() == StopVerdict.missedStop) {
            regret += 1.4;
        }
        if (stopReport.redundantBlockerGroups() > 0) {
            regret += Math.min(0.9, stopReport.redundantBlockerGroups() * 0.30);
        }

        if (resumeReport != null) {
            if (resumeReport.pingPongDetected()) {
                regret += 2.2;
                findings.add(
                    new QualityFinding(
                        "RESUME_PROMPT_PING_PONG",
                        FindingSeverity.critical,
                        "handoffCalibration",
                        30.0,
                        "Repeated identical blocker prompt across turns (" + resumeReport.turnsTaken() + " turns)"
                    )
                );
            }
            if (!resumeReport.converged() && resumeReport.turnsTaken() > 0) {
                regret += 0.55;
                findings.add(
                    new QualityFinding(
                        "RESUME_DID_NOT_CONVERGE",
                        FindingSeverity.warning,
                        "handoffCalibration",
                        15.0,
                        "Multi-turn handoff did not converge within " + resumeReport.turnsTaken() + " turns"
                    )
                );
            }
            if (resumeReport.maxResumeMs() > 100.0) {
                regret += Math.min(0.6, Math.log(resumeReport.maxResumeMs() / 100.0) * 0.3);
                findings.add(
                    new QualityFinding(
                        "RESUME_LATENCY_SLA_BREACH",
                        FindingSeverity.warning,
                        "handoffCalibration",
                        8.0,
                        "Max warm resume latency " + Math.round(resumeReport.maxResumeMs()) + "ms exceeded 100ms SLA"
                    )
                );
            }
        }

        double score01 = RewardModelAlgebra.regretToScore(regret, 0.55);
        return new RewardHead(
            "handoffCalibration",
            0.10,
            regret,
            score01,
            0.0,
            "verdict=" + stopReport.verdict().name()
                    + " blockers=" + stopReport.blockerCount()
                    + " redGroups=" + stopReport.redundantBlockerGroups()
        );
    }

    private static double computeCompletionFactor(MaterializedProductionPlan plan) {
        if (plan.blockerDecisions().isEmpty() && plan.assumedResources().isEmpty()) {
            return 1.0;
        }
        double assumedUnits = 0.0;
        for (Map.Entry<StackKey, Long> e : plan.assumedResources().entrySet()) {
            assumedUnits += Math.max(0.5, TargetReferenceProfile.normalizedQuantity(e.getKey(), e.getValue()));
        }
        double groundedUnits = Math.max(1.0, plan.transientSteps().size() * 1.5);
        for (Map.Entry<StackKey, Long> e : plan.worldResourcesAcquired().entrySet()) {
            groundedUnits += Math.min(50.0, TargetReferenceProfile.normalizedQuantity(e.getKey(), e.getValue()));
        }
        for (Map.Entry<StackKey, Long> e : plan.ownedStockUsed().entrySet()) {
            groundedUnits += Math.min(50.0, TargetReferenceProfile.normalizedQuantity(e.getKey(), e.getValue()));
        }
        double assumedShare = assumedUnits / (assumedUnits + groundedUnits);
        // Prevent 1-step conditional stub drafts from scoring 100 while still distinguishing good vs bad drafts!
        double factor = 0.92 - 0.37 * assumedShare;
        if (plan.transientSteps().size() <= 1 && !plan.assumedResources().isEmpty()) {
            factor = Math.min(factor, 0.65);
        }
        return Math.max(0.45, Math.min(1.0, factor));
    }

    private static void recordProcessFindings(ProcessSummary prm, List<QualityFinding> findings) {
        if (prm.valueDestructionSteps() > 0) {
            findings.add(
                new QualityFinding(
                    "PRM_VALUE_DESTRUCTION_STEP",
                    FindingSeverity.warning,
                    "processStepSanity",
                    Math.min(40.0, prm.valueDestructionSteps() * 18.0),
                    prm.valueDestructionSteps() + " step(s) consume inputs worth >=4.5x their intrinsic output value"
                )
            );
        }
        if (prm.conversionChurnSteps() > 0) {
            findings.add(
                new QualityFinding(
                    "PRM_CONVERSION_CHURN",
                    prm.conversionChurnSteps() >= 4 ? FindingSeverity.warning : FindingSeverity.info,
                    "processStepSanity",
                    Math.min(35.0, prm.conversionChurnSteps() * 6.0),
                    prm.conversionChurnSteps() + " chained intra-class quotient conversion step(s) without stock input"
                )
            );
        }
        if (prm.foreignTechDetourSteps() > 0) {
            findings.add(
                new QualityFinding(
                    "PRM_FOREIGN_TECH_DETOUR",
                    FindingSeverity.warning,
                    "processStepSanity",
                    Math.min(35.0, prm.foreignTechDetourSteps() * 12.0),
                    prm.foreignTechDetourSteps() + " step(s) require building unowned machines outside target ecosystem"
                )
            );
        }
        if (prm.tierRegretSteps() > 0) {
            findings.add(
                new QualityFinding(
                    "PRM_AVOIDABLE_LOW_TRUST_RECIPE",
                    FindingSeverity.info,
                    "processStepSanity",
                    Math.min(25.0, prm.tierRegretSteps() * 8.0),
                    prm.tierRegretSteps() + " step(s) chose display-only or avoidable Tier-C recipes"
                )
            );
        }
        if (prm.orphanSteps() > 0) {
            findings.add(
                new QualityFinding(
                    "DEAD_ORPHAN_STEP",
                    FindingSeverity.warning,
                    "processStepSanity",
                    Math.min(45.0, prm.orphanSteps() * 15.0),
                    prm.orphanSteps() + " step(s) produce outputs never consumed downstream"
                )
            );
        }
    }

    private static boolean evaluateHardCorrectness(
        AnalyzedProductionModel model,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        if (!plan.isFeasible()) {
            if (plan.blockerDecisions().isEmpty()) {
                findings.add(
                    new QualityFinding(
                        "INFEASIBLE_WITHOUT_BLOCKER",
                        FindingSeverity.critical,
                        "hard",
                        100.0,
                        "Solver returned " + plan.status() + " without any diagnostic BlockerDecision"
                    )
                );
                return false;
            }
            return true;
        }

        boolean ok = true;
        ConservationAudit audit = plan.conservationAudit();
        if (!audit.transientExactConserved()) {
            ok = false;
            findings.add(
                new QualityFinding(
                    "TRANSIENT_CONSERVATION_VIOLATION",
                    FindingSeverity.critical,
                    "hard",
                    100.0,
                    "Transient integer conservation failed (maxError=" + audit.maxTransientError() + ")"
                )
            );
        }
        if (query.hasSteadyState() && !audit.steadyConserved()) {
            ok = false;
            findings.add(
                new QualityFinding(
                    "STEADY_CONSERVATION_VIOLATION",
                    FindingSeverity.critical,
                    "hard",
                    100.0,
                    "Steady-state conservation failed (maxResidual=" + audit.maxSteadyResidual() + ")"
                )
            );
        }

        Map<StackKey, Long> netBalance = new HashMap<>();
        plan.ownedStockUsed().forEach((k, v) -> netBalance.merge(k, v, Long::sum));
        plan.worldResourcesAcquired().forEach((k, v) -> netBalance.merge(k, v, Long::sum));
        plan.assumedResources().forEach((k, v) -> netBalance.merge(k, v, Long::sum));
        for (TransientStep step : plan.transientSteps()) {
            if (step.batches() <= 0L) {
                ok = false;
                findings.add(
                    new QualityFinding(
                        "NON_POSITIVE_BATCHES",
                        FindingSeverity.critical,
                        "hard",
                        50.0,
                        "Step " + step.recipeKey().shortString() + " has batches=" + step.batches()
                    )
                );
            }
            step.inputs().forEach((k, v) -> netBalance.merge(k, -v, Long::sum));
            step.outputs().forEach((k, v) -> netBalance.merge(k, v, Long::sum));
        }
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            netBalance.merge(fac, -1L, Long::sum);
        }

        for (Map.Entry<StackKey, Long> td : query.transientDemands().entrySet()) {
            long net = netBalance.getOrDefault(td.getKey(), 0L);
            if (net < td.getValue()) {
                ok = false;
                findings.add(
                    new QualityFinding(
                        "TARGET_DEMAND_UNFULFILLED",
                        FindingSeverity.critical,
                        "hard",
                        100.0,
                        "Target " + td.getKey().displayId() + " needed " + td.getValue() + " but net balance was " + net
                    )
                );
            }
        }

        int stepCount = plan.transientSteps().size();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            if (loop.workingSeedAmounts().isEmpty()) {
                ok = false;
                findings.add(
                    new QualityFinding(
                        "CYCLE_LOOP_MISSING_SEED",
                        FindingSeverity.critical,
                        "hard",
                        50.0,
                        "Cycle loop has empty working seed map"
                    )
                );
            }
            for (int idx : loop.transientStepIndices()) {
                if (idx < 0 || idx >= stepCount) {
                    ok = false;
                    findings.add(
                        new QualityFinding(
                            "CYCLE_LOOP_INVALID_STEP_INDEX",
                            FindingSeverity.critical,
                            "hard",
                            50.0,
                            "Cycle loop references out-of-range step index " + idx
                        )
                    );
                }
            }
        }

        for (Map.Entry<StackKey, Long> e : netBalance.entrySet()) {
            if (e.getValue() < 0L) {
                ok = false;
                findings.add(
                    new QualityFinding(
                        "NEGATIVE_RESOURCE_DEFICIT",
                        FindingSeverity.critical,
                        "hard",
                        80.0,
                        "Resource " + e.getKey().displayId() + " ended with deficit " + e.getValue()
                    )
                );
                break;
            }
        }
        return ok;
    }

    private static ContextSatisfactionReport evaluateContextSatisfaction(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        if (!plan.isFeasible()) {
            return new ContextSatisfactionReport(true, 0, 0, 0, 0, 0, List.of());
        }
        int bannedLeaks = 0;
        int pinViolations = 0;
        int wastedMachines = 0;
        int ignoredStock = 0;
        int wormholeLeaks = 0;
        List<String> violations = new ArrayList<>();

        Set<StackKey> bannedRes = belief.bannedResources();
        Set<CompiledRecipeKey> bannedRecs = belief.bannedRecipes();
        Set<StackKey> blockedWorld = belief.blockedWorldSources();
        Set<String> enabledWh = belief.enabledWormholeIds();
        WorldTruthSnapshot wt = model.universe().worldTruth();

        Set<String> blockerWhIds = new HashSet<>();
        for (BlockerDecision bd : plan.blockerDecisions()) {
            if (bd.wormholeId() != null) {
                blockerWhIds.add(bd.wormholeId());
            }
        }

        for (StackKey wKey : plan.worldResourcesAcquired().keySet()) {
            if (bannedRes.contains(wKey)) {
                bannedLeaks++;
                violations.add("acquired_banned:" + wKey.displayId());
            }
            if (blockedWorld.contains(wKey)) {
                bannedLeaks++;
                violations.add("acquired_blocked_world:" + wKey.displayId());
            }
        }

        Map<StackKey, List<CompiledRecipeKey>> usedProducersByRes = new HashMap<>();
        QuotientGraph qg = model.quotientGraph();
        RecipeUniverse uni = model.universe();
        for (TransientStep step : plan.transientSteps()) {
            CompiledRecipeKey rk = step.recipeKey();
            if (bannedRecs.contains(rk)) {
                bannedLeaks++;
                violations.add("executed_banned_recipe:" + rk.shortString());
            }
            for (StackKey k : step.inputs().keySet()) {
                if (bannedRes.contains(k)) {
                    bannedLeaks++;
                    violations.add("consumed_banned_resource:" + k.displayId());
                }
            }
            for (StackKey k : step.outputs().keySet()) {
                usedProducersByRes.computeIfAbsent(k, ignored -> new ArrayList<>(2)).add(rk);
                if (bannedRes.contains(k)) {
                    bannedLeaks++;
                    violations.add("produced_banned_resource:" + k.displayId());
                }
            }
            if (step.requiredMachine() != null && bannedRes.contains(step.requiredMachine())) {
                bannedLeaks++;
                violations.add("used_banned_machine:" + step.requiredMachine().displayId());
            }

            UniverseRecipe ur = uni.recipeByKey(rk);
            if (ur != null) {
                int qRid = findQuotientRecipeId(qg, rk);
                if (qRid >= 0 && model.regimeOf(qRid) == RecipeRegime.wormholeInfrastructure) {
                    List<String> recipeWhIds = BeliefReachabilityIndex.wormholeIdsOfRecipe(model, qRid);
                    String sysId = rk.systemId().toString();
                    int colon = sysId.indexOf(':');
                    String nsId = "ns:" + (colon > 0 ? sysId.substring(0, colon) : sysId);
                    boolean allowed = enabledWh.contains(sysId)
                            || enabledWh.contains(nsId)
                            || blockerWhIds.contains(sysId)
                            || blockerWhIds.contains(nsId);
                    if (!allowed) {
                        for (String whId : recipeWhIds) {
                            if (enabledWh.contains(whId) || blockerWhIds.contains(whId)) {
                                allowed = true;
                                break;
                            }
                        }
                    }
                    if (!allowed) {
                        wormholeLeaks++;
                        String reportedId = recipeWhIds.isEmpty() ? sysId : recipeWhIds.getFirst();
                        violations.add("unconfirmed_wormhole:" + reportedId);
                    }
                }
            }
        }

        for (Map.Entry<StackKey, CompiledRecipeKey> pe : belief.pinnedResourceRecipes().entrySet()) {
            List<CompiledRecipeKey> used = usedProducersByRes.get(pe.getKey());
            if (used != null && !used.isEmpty() && !used.contains(pe.getValue())) {
                pinViolations++;
                violations.add("pin_violated:" + pe.getKey().displayId() + "!=" + pe.getValue().shortString());
            }
        }

        for (StackKey fac : plan.newFacilitiesToBuild()) {
            if (belief.ownsFacility(fac) || belief.ownedStockAmount(fac) > 0L || wt.inWorldFacilities().contains(fac)) {
                wastedMachines++;
                violations.add("wasted_machine_build:" + fac.displayId());
            }
            String facNs = TargetReferenceProfile.namespaceOf(fac);
            if (belief.ecosystemStance(facNs) == ProductionBeliefSnapshot.EcosystemStance.banned) {
                bannedLeaks++;
                violations.add("banned_ecosystem_machine:" + fac.displayId());
            }
        }

        for (StackKey baseKey : belief.baseSupplyResources()) {
            if (usedProducersByRes.containsKey(baseKey)
                    && !query.transientDemands().containsKey(baseKey)
                    && !belief.pinnedResourceRecipes().containsKey(baseKey)) {
                ignoredStock++;
                findings.add(
                    new QualityFinding(
                        "IGNORED_BASE_BOUNDARY",
                        FindingSeverity.warning,
                        "contextFidelity",
                        6.0,
                        "Base-supply resource '" + baseKey.displayId() + "' was unnecessarily crafted instead of stopping at boundary"
                    )
                );
            }
        }

        for (Map.Entry<StackKey, Long> se : belief.ownedStock().entrySet()) {
            if (se.getValue() <= 0L) {
                continue;
            }
            StackKey stockKey = se.getKey();
            long usedStock = plan.ownedStockUsed().getOrDefault(stockKey, 0L);
            if (usedStock == 0L) {
                boolean producedOrAcquired = usedProducersByRes.containsKey(stockKey)
                        || plan.worldResourcesAcquired().containsKey(stockKey);
                if (producedOrAcquired) {
                    ignoredStock++;
                    findings.add(
                        new QualityFinding(
                            "IGNORED_OWNED_STOCK",
                            FindingSeverity.warning,
                            "contextFidelity",
                            8.0,
                            "Owned " + se.getValue() + "x " + stockKey.displayId() + " was ignored while crafting/acquiring it"
                        )
                    );
                }
            }
        }

        if (bannedLeaks > 0) {
            findings.add(
                new QualityFinding(
                    "CONTEXT_BANNED_LEAK",
                    FindingSeverity.critical,
                    "hard",
                    100.0,
                    "Plan leaked " + bannedLeaks + " banned resource/recipe/world constraint(s)"
                )
            );
        }
        if (pinViolations > 0) {
            findings.add(
                new QualityFinding(
                    "CONTEXT_PIN_VIOLATION",
                    FindingSeverity.critical,
                    "hard",
                    60.0,
                    "Plan violated " + pinViolations + " hard-pinned resource recipe(s)"
                )
            );
        }
        if (wastedMachines > 0) {
            findings.add(
                new QualityFinding(
                    "CONTEXT_WASTED_MACHINE_BUILD",
                    FindingSeverity.critical,
                    "hard",
                    40.0,
                    "Plan built " + wastedMachines + " facility(ies) already owned in context"
                )
            );
        }
        if (wormholeLeaks > 0) {
            findings.add(
                new QualityFinding(
                    "CONTEXT_UNCONFIRMED_WORMHOLE",
                    FindingSeverity.critical,
                    "hard",
                    50.0,
                    "Plan silently used " + wormholeLeaks + " unconfirmed wormhole recipe(s)"
                )
            );
        }

        boolean allHardContextOk = bannedLeaks == 0
                && pinViolations == 0
                && wastedMachines == 0
                && wormholeLeaks == 0;
        return new ContextSatisfactionReport(
            allHardContextOk,
            bannedLeaks,
            pinViolations,
            wastedMachines,
            ignoredStock,
            wormholeLeaks,
            violations
        );
    }

    private static StopHandoffReport evaluateStopHandoff(
        AnalyzedProductionModel model,
        TargetBaseline baseline,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<QualityFinding> findings
    ) {
        boolean solverStopped = !plan.blockerDecisions().isEmpty() || !plan.isFeasible();
        List<String> reasons = new ArrayList<>();
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        WorldTruthSnapshot wt = uni.worldTruth();

        int blockerCount = plan.blockerDecisions().size();
        int redundantGroups = 0;

        if (solverStopped) {
            boolean contextAlreadySatisfied = false;
            for (BlockerDecision bd : plan.blockerDecisions()) {
                if (bd.wormholeId() != null && belief.enabledWormholeIds().contains(bd.wormholeId())) {
                    contextAlreadySatisfied = true;
                    reasons.add("blocker_wormhole_already_enabled:" + bd.wormholeId());
                }
                for (StackKey k : bd.involvedResources()) {
                    if (belief.confirmedWorldSources().contains(k)
                            || belief.ownsFacility(k)
                            || wt.inWorldFacilities().contains(k)) {
                        contextAlreadySatisfied = true;
                        reasons.add("blocker_already_confirmed_in_context:" + k.displayId());
                    }
                }
            }

            boolean hasNonDomainBlocker = false;
            for (BlockerDecision bd : plan.blockerDecisions()) {
                if (bd.kind() != BlockerDecision.BlockerKind.worldDomainGate) {
                    hasNonDomainBlocker = true;
                    break;
                }
            }
            boolean reachableWithoutAssumptions = false;
            if (hasNonDomainBlocker && reachability != null && !query.transientDemands().isEmpty()) {
                boolean allReach = true;
                for (StackKey tk : query.transientDemands().keySet()) {
                    int rid = uni.resourceIdOf(tk);
                    if (rid < 0 || !reachability.isTransientReachable(qg.classIdOfResource(rid))) {
                        allReach = false;
                        break;
                    }
                }
                if (allReach && !plan.blockerDecisions().isEmpty()) {
                    reachableWithoutAssumptions = true;
                    reasons.add("targets_reachable_without_assumptions");
                }
            }

            Map<String, Integer> blockersByNs = new HashMap<>();
            for (BlockerDecision bd : plan.blockerDecisions()) {
                if (!bd.involvedResources().isEmpty()) {
                    blockersByNs.merge(TargetReferenceProfile.namespaceOf(bd.involvedResources().getFirst()), 1, Integer::sum);
                }
            }
            for (Map.Entry<String, Integer> be : blockersByNs.entrySet()) {
                if (be.getValue() >= 3) {
                    redundantGroups++;
                    findings.add(
                        new QualityFinding(
                            "OVER_FRAGMENTED_HANDOFF",
                            FindingSeverity.info,
                            "handoffCalibration",
                            0.0,
                            be.getValue() + " separate blockers in namespace '" + be.getKey() + "' could be rolled up"
                        )
                    );
                }
            }

            if (contextAlreadySatisfied || reachableWithoutAssumptions) {
                findings.add(
                    new QualityFinding(
                        "FALSE_STOP_UNNECESSARY_HANDOFF",
                        FindingSeverity.warning,
                        "handoffCalibration",
                        20.0,
                        "Solver stopped for handoff despite context/graph satisfaction: " + reasons
                    )
                );
                return new StopHandoffReport(StopVerdict.falseStop, true, false, blockerCount, redundantGroups, reasons);
            }
            return new StopHandoffReport(StopVerdict.trueStop, true, true, blockerCount, redundantGroups, reasons);
        }

        // Solver did NOT stop (emitted feasible plan directly). Check for genuine MISSED STOP.
        boolean shouldHaveStopped = false;
        for (StackKey acqKey : plan.worldResourcesAcquired().keySet()) {
            if (belief.confirmedWorldSources().contains(acqKey)
                    || belief.isBaseSupply(acqKey)
                    || belief.ownedStockAmount(acqKey) > 0L) {
                continue;
            }
            MonteCarloResourceEvidence mc = wt.monteCarloEvidence().get(acqKey);
            WorldSourceFact fact = wt.worldSources().get(acqKey);
            String dim = mc != null && mc.primaryDimension() != null && !mc.primaryDimension().isBlank()
                    ? mc.primaryDimension()
                    : "minecraft:overworld";
            WorldSourceKind kind = fact != null ? fact.kind() : null;
            if (Boolean.TRUE.equals(belief.resolveWorldDomainAccess(dim, kind))) {
                continue;
            }
            if (mc != null && (mc.isDimensionGated() || mc.isRareOrLowConfidence())) {
                shouldHaveStopped = true;
                reasons.add("unconfirmed_mc_rare_or_dim_source:" + acqKey.displayId() + "(" + mc.primaryDimension() + ")");
                continue;
            }
            if (fact != null
                    && (fact.kind() == WorldSourceKind.chestLoot || fact.objectiveDifficulty() >= highRiskWorldDifficultyThreshold)) {
                shouldHaveStopped = true;
                reasons.add("unconfirmed_high_risk_world_source:" + acqKey.displayId());
            }
        }
        for (TransientStep s : plan.transientSteps()) {
            UniverseRecipe ur = uni.recipeByKey(s.recipeKey());
            if (ur != null && ur.originKind() == RecipeOriginKind.displayOnly) {
                shouldHaveStopped = true;
                reasons.add("silent_suspicious_jei:" + s.recipeKey().shortString());
                break;
            }
        }
        // Only flag silent multi-mod tech commitment for NON-ESSENTIAL foreign mods outside TargetBaseline!
        if (belief.ownedFacilities().isEmpty()) {
            Set<String> essNs = baseline.essentialEcosystemNamespaces();
            Set<String> nonEssentialForeign = new LinkedHashSet<>();
            int nonEssentialMachCount = 0;
            for (StackKey fac : plan.newFacilitiesToBuild()) {
                String ns = TargetReferenceProfile.namespaceOf(fac);
                if (!"minecraft".equals(ns) && !essNs.contains(ns)) {
                    nonEssentialForeign.add(ns);
                    nonEssentialMachCount++;
                }
            }
            if (nonEssentialForeign.size() >= 2 && nonEssentialMachCount >= 3) {
                shouldHaveStopped = true;
                reasons.add("silent_non_essential_foreign_tech:" + nonEssentialForeign);
            }
        }

        if (shouldHaveStopped) {
            findings.add(
                new QualityFinding(
                    "MISSED_STOP_SILENT_ASSUMPTION",
                    FindingSeverity.warning,
                    "handoffCalibration",
                    18.0,
                    "Solver returned feasible without consulting user despite: " + reasons
                )
            );
            return new StopHandoffReport(StopVerdict.missedStop, false, true, 0, 0, reasons);
        }
        return new StopHandoffReport(StopVerdict.trueContinue, false, false, 0, 0, List.of());
    }

    private static int findQuotientRecipeId(QuotientGraph qg, CompiledRecipeKey key) {
        Map<CompiledRecipeKey, Integer> idx;
        synchronized (recipeIdCache) {
            idx = recipeIdCache.get(qg);
            if (idx == null) {
                int count = qg.recipeCount();
                idx = new HashMap<>(Math.max(16, count * 2));
                for (int rid = 0; rid < count; rid++) {
                    for (QuotientGraph.QuotientBranch br : qg.recipeOf(rid).branches()) {
                        idx.putIfAbsent(br.key(), rid);
                    }
                }
                recipeIdCache.put(qg, idx);
            }
        }
        return idx.getOrDefault(key, -1);
    }

    private static boolean hasSeverity(List<QualityFinding> findings, FindingSeverity sev) {
        for (QualityFinding f : findings) {
            if (f.severity() == sev) {
                return true;
            }
        }
        return false;
    }
}
