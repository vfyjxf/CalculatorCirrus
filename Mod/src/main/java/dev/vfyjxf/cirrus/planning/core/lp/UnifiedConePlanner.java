package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedLine;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.StageDistribution;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.PlanCosts;
import dev.vfyjxf.cirrus.planning.core.cost.StepCosts;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Unified Cone LP / IRLS + Post-Solve SCC Scheduler orchestration engine.
 *
 * <p>Replaces legacy greedy Potentials / Netting / ImprovementLoop / BatchCoupling heuristics with:
 * <ol>
 *   <li>Single-cone sparse LP construction ({@link ConeLpBuilder}) and Revised Simplex solve
 *       ({@link RevisedSimplexSolver});</li>
 *   <li>3-4 rounds of warm-started IRLS fixed-cost amortization (unowned machines, unstocked catalysts,
 *       shared trip episodes, automated line pulls, cognitive friction);</li>
 *   <li>Two-tier {@link RecipeAdvisory#lastResort} handling (standard/discouraged first, lastResort only
 *       when infeasible);</li>
 *   <li>Outer zero-consumption perpetual-motion and unseedable dead-cycle cut loop;</li>
 *   <li>Zero-Phase-I warm-started Pareto portfolio sweeps across {@link ObjectivePreset} regimes,
 *       alternative-branch probing, and optional {@code SetupLineStep} automation branches;</li>
 *   <li>LP-dual + cone fallback baseline unit price extraction for {@code MachineReadinessClassifier}
 *       and fast single-round feasibility probing for {@code ConflictMinimalCutDiagnoser}.</li>
 * </ol>
 */
public final class UnifiedConePlanner {

    private static final int defaultMaxIrlsRounds = 4;
    private static final int secondaryMaxIrlsRounds = 3;
    private static final int maxOuterCuts = 24;
    private static final double irlsActivityConvergenceRelTol = 0.15;

    private UnifiedConePlanner() {}

    public record LpAttemptDiagnostic(
        String preset,
        boolean allowLastResort,
        boolean allowConservedContainerLoops,
        int cutRound,
        int maskedRecipeCount,
        int lpRows,
        int lpCols,
        int lpNnz,
        String lpStatus,
        int lpPivots,
        long lpMs,
        long schedMs,
        double phaseOneObjective,
        double maxAbsBasic,
        List<String> topFarkasRows,
        String schedOutcome,
        Map<String, String> schedFailureReasons,
        @Nullable String cutVictimRecipe
    ) {}

    public record PortfolioOutcome(
        List<ProductionPlan> candidates,
        ConeLpBuilder.@Nullable BuiltConeLp primaryBuilt,
        RevisedSimplexSolver.@Nullable SolveResult primaryLpResult,
        Map<ComponentStackKey, String> unmetReasons,
        int irlsRoundsTotal,
        boolean refinedFully,
        List<LpAttemptDiagnostic> attemptDiagnostics
    ) {}

    public record PresetOutcome(
        @Nullable ProductionPlan bestPlan,
        List<ProductionPlan> discoveredPlans,
        ConeLpBuilder.@Nullable BuiltConeLp built,
        RevisedSimplexSolver.@Nullable SolveResult lpResult,
        Map<ComponentStackKey, String> failureReasons,
        int irlsRounds,
        boolean refinedFully,
        boolean sawConservedContainerCut,
        List<LpAttemptDiagnostic> attemptDiagnostics
    ) {}

    private static final class SharedWarmState {
        final Set<Integer> blockedRecipes = new HashSet<>();
        final Set<Integer> blockedConservedContainerRecipes = new HashSet<>();
        final Set<Integer> blockedCatalystsNoLr = new HashSet<>();
        final Set<Integer> blockedCatalystsWithLr = new HashSet<>();
        final PostSolveScheduler.SubLpCache subLpCache = new PostSolveScheduler.SubLpCache();
        ConeLpBuilder.@Nullable BuiltConeLp baseBuilt;
        RevisedSimplexSolver.@Nullable WarmStartBasis warmBasis;
        boolean baseAllowLastResort;
    }

    /**
     * Solves the primary preset followed by the multi-regime Pareto portfolio sweep and optional
     * alternative tech-branch probes, sharing the sparse constraint matrix and warm-start basis
     * across presets for low-latency zero-Phase-I re-optimization.
     */
    public static PortfolioOutcome solvePortfolio(
        ConeModel cone,
        PlanningRequest request,
        ObjectivePreset[] portfolioPresets,
        StageDistribution stage,
        CostWeights primaryEffectiveWeights,
        CostMetadataProvider meta,
        WorkBudget workBudget
    ) {
        Objects.requireNonNull(cone, "cone");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(portfolioPresets, "portfolioPresets");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(primaryEffectiveWeights, "primaryEffectiveWeights");
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(workBudget, "workBudget");

        List<ProductionPlan> rawCandidates = new ArrayList<>();
        Map<ComponentStackKey, String> unmetReasons = new TreeMap<>();
        List<LpAttemptDiagnostic> attemptDiagnostics = new ArrayList<>();
        SharedWarmState warmState = new SharedWarmState();
        int totalIrlsRounds = 0;
        boolean refinedFully = true;

        ObjectivePreset primaryPreset = request.profile().preset();
        String primaryLabel = labelForPreset(primaryPreset);
        boolean allowRefinement = request.budget().searchWorkBudget() > 0L && !workBudget.isSoftTimeExceeded();
        int primaryMaxRounds = allowRefinement ? defaultMaxIrlsRounds : 1;

        PresetOutcome primaryOut = solvePreset(
            cone,
            request,
            primaryPreset,
            primaryEffectiveWeights,
            meta,
            primaryLabel,
            Set.of(),
            warmState,
            primaryMaxRounds,
            allowRefinement,
            workBudget
        );
        totalIrlsRounds += primaryOut.irlsRounds();
        appendDiagnosticsCapped(attemptDiagnostics, primaryOut.attemptDiagnostics(), 32);
        if (!primaryOut.refinedFully() || !allowRefinement) {
            refinedFully = false;
        }
        boolean anyPlanFound = false;
        if (!primaryOut.discoveredPlans().isEmpty()) {
            anyPlanFound = true;
            if (primaryOut.bestPlan() != null) {
                rawCandidates.add(primaryOut.bestPlan());
            }
            for (ProductionPlan p : primaryOut.discoveredPlans()) {
                if (p != primaryOut.bestPlan()) {
                    rawCandidates.add(p);
                }
            }
        } else {
            unmetReasons.putAll(primaryOut.failureReasons());
        }

        // Multi-regime Pareto sweep reusing the primary sparse LP matrix & warm-start basis.
        for (ObjectivePreset preset : portfolioPresets) {
            if (preset == primaryPreset) {
                continue;
            }
            if (anyPlanFound && (workBudget.isSoftTimeExceeded() || workBudget.workCapHit())) {
                refinedFully = false;
                break;
            }
            if (workBudget.isHardTimeExceeded()) {
                refinedFully = false;
                break;
            }
            if (!workBudget.consumeWork()) {
                refinedFully = false;
                break;
            }
            CostWeights w = CostWeights.forPreset(preset)
                    .withEffectiveModifiers(preset, stage, request.profile().modifiers());
            String label = labelForPreset(preset);
            int maxRounds = (request.budget().searchWorkBudget() > 0L && !workBudget.isSoftTimeExceeded())
                    ? secondaryMaxIrlsRounds
                    : 1;
            PresetOutcome subOut = solvePreset(
                cone,
                request,
                preset,
                w,
                meta,
                label,
                Set.of(),
                warmState,
                maxRounds,
                request.budget().searchWorkBudget() > 0L,
                workBudget
            );
            totalIrlsRounds += subOut.irlsRounds();
            if (!anyPlanFound) {
                appendDiagnosticsCapped(attemptDiagnostics, subOut.attemptDiagnostics(), 32);
            }
            if (!subOut.refinedFully()) {
                refinedFully = false;
            }
            if (!subOut.discoveredPlans().isEmpty()) {
                anyPlanFound = true;
                if (subOut.bestPlan() != null) {
                    rawCandidates.add(subOut.bestPlan());
                }
                for (ProductionPlan p : subOut.discoveredPlans()) {
                    if (p != subOut.bestPlan()) {
                        rawCandidates.add(p);
                    }
                }
            } else if (!anyPlanFound && unmetReasons.isEmpty()) {
                unmetReasons.putAll(subOut.failureReasons());
            }
        }

        // Alternative tech-branch route probe when multiple plans are requested.
        if (request.budget().maxReturnedPlans() > 1
                && !rawCandidates.isEmpty()
                && !workBudget.isSoftTimeExceeded()
                && !workBudget.workCapHit()) {
            totalIrlsRounds += probeAlternativeRoutes(
                cone,
                request,
                primaryEffectiveWeights,
                meta,
                rawCandidates,
                warmState,
                workBudget
            );
        }

        return new PortfolioOutcome(
            rawCandidates,
            primaryOut.built(),
            primaryOut.lpResult(),
            unmetReasons,
            totalIrlsRounds,
            refinedFully,
            List.copyOf(attemptDiagnostics)
        );
    }

    /**
     * Solves a single objective preset with two-tier {@code lastResort} handling, dupe/unseedable
     * cycle cuts, IRLS fixed-cost refinement, and optional {@code SetupLineStep} automation probing.
     */
    public static PresetOutcome solvePreset(
        ConeModel cone,
        PlanningRequest request,
        ObjectivePreset preset,
        CostWeights weights,
        CostMetadataProvider meta,
        String strategyLabel,
        Set<Integer> externalMaskedRecipes,
        @Nullable SharedWarmState warmState,
        int maxIrlsRounds,
        boolean allowPostAutomationBranch,
        WorkBudget workBudget
    ) {
        PresetOutcome standard = solveTier(
            cone,
            request,
            preset,
            weights,
            meta,
            strategyLabel,
            externalMaskedRecipes,
            false,
            false,
            warmState,
            maxIrlsRounds,
            allowPostAutomationBranch,
            workBudget
        );
        if (standard.bestPlan() != null || workBudget.isHardTimeExceeded()) {
            return standard;
        }
        List<LpAttemptDiagnostic> mergedDiags = new ArrayList<>(standard.attemptDiagnostics());
        // If strict cutting blocked a conserved container-return world-fill loop and left no alternative,
        // retry allowing strictly conserved container loops (internal-amplifying dupes remain blocked).
        if (standard.sawConservedContainerCut()) {
            PresetOutcome containerFallback = solveTier(
                cone,
                request,
                preset,
                weights,
                meta,
                strategyLabel,
                externalMaskedRecipes,
                false,
                true,
                warmState,
                maxIrlsRounds,
                allowPostAutomationBranch,
                workBudget
            );
            if (containerFallback.bestPlan() != null) {
                return containerFallback;
            }
            appendDiagnosticsCapped(mergedDiags, containerFallback.attemptDiagnostics(), 32);
        }
        // Only fall back to lastResort tier if the cone actually contains eligible lastResort recipes.
        if (!hasUnmaskedLastResort(cone, externalMaskedRecipes)) {
            return new PresetOutcome(
                standard.bestPlan(),
                standard.discoveredPlans(),
                standard.built(),
                standard.lpResult(),
                standard.failureReasons(),
                standard.irlsRounds(),
                standard.refinedFully(),
                standard.sawConservedContainerCut(),
                List.copyOf(mergedDiags)
            );
        }
        PresetOutcome fallback = solveTier(
            cone,
            request,
            preset,
            weights,
            meta,
            strategyLabel,
            externalMaskedRecipes,
            true,
            false,
            warmState,
            maxIrlsRounds,
            allowPostAutomationBranch,
            workBudget
        );
        if (fallback.bestPlan() != null) {
            return fallback;
        }
        appendDiagnosticsCapped(mergedDiags, fallback.attemptDiagnostics(), 32);
        Map<ComponentStackKey, String> mergedReasons = new TreeMap<>(
            !fallback.failureReasons().isEmpty() ? fallback.failureReasons() : standard.failureReasons()
        );
        return new PresetOutcome(
            null,
            List.of(),
            standard.built() != null ? standard.built() : fallback.built(),
            standard.lpResult() != null ? standard.lpResult() : fallback.lpResult(),
            mergedReasons,
            standard.irlsRounds() + fallback.irlsRounds(),
            standard.refinedFully() && fallback.refinedFully(),
            standard.sawConservedContainerCut() || fallback.sawConservedContainerCut(),
            List.copyOf(mergedDiags)
        );
    }

    /**
     * Fast single-round LP + post-solve feasibility check for {@code ConflictMinimalCutDiagnoser}.
     */
    public static boolean isFeasible(
        ConeModel cone,
        PlanningRequest request,
        CostMetadataProvider meta,
        WorkBudget workBudget
    ) {
        for (TargetDemand td : request.targets()) {
            int u = cone.localRes(td.resource());
            if (u < 0 || cone.tier[u] >= ConeModel.infTier) {
                return false;
            }
        }
        PresetOutcome out = solvePreset(
            cone,
            request,
            request.profile().preset(),
            request.profile().weights(),
            meta,
            "feasibility_probe",
            Set.of(),
            null,
            1,
            false,
            workBudget
        );
        return out.bestPlan() != null;
    }

    /**
     * Extracts finite baseline unit prices for every cone resource from LP dual shadow prices,
     * backfilled via fast bottom-up cone cost relaxation for off-path machine ingredients.
     */
    public static Map<ComponentStackKey, Double> extractBaselineUnitPrices(
        ConeModel cone,
        ConeLpBuilder.@Nullable BuiltConeLp built,
        RevisedSimplexSolver.@Nullable SolveResult lpResult,
        CostWeights weights,
        CostMetadataProvider meta
    ) {
        int n = cone.nodeCount;
        if (n == 0) {
            return Map.of();
        }
        double[] price = new double[n];
        Arrays.fill(price, Double.POSITIVE_INFINITY);

        // 1. Seed leaf acquisition / line / free-base unit prices.
        for (int u = 0; u < n; u++) {
            if (cone.bannedRes[u]) {
                continue;
            }
            if (cone.freeBase[u]) {
                price[u] = 0.0;
                continue;
            }
            AcquisitionOption opt = cone.acquireOption[u];
            if (opt != null) {
                double c = weights.scalarize(StepCosts.acquireUnitEstimate(cone.resKeys[u], opt, 1L, false));
                if (Double.isFinite(c) && c >= 0.0) {
                    price[u] = Math.min(price[u], c);
                }
            }
            AutomatedLine line = cone.bestLine[u];
            if (line != null) {
                double c = weights.scalarize(StepCosts.linePullCost(line, 1L));
                if (Double.isFinite(c) && c >= 0.0) {
                    price[u] = Math.min(price[u], c);
                }
            }
        }

        // 2. Overlay exact LP shadow prices for active interior resources when finite and non-negative.
        if (built != null && lpResult != null && lpResult.dual() != null) {
            double[] dual = lpResult.dual();
            int lim = Math.min(n, dual.length);
            for (int u = 0; u < lim; u++) {
                double y = dual[u];
                if (Double.isFinite(y) && y > 1e-6 && !cone.freeBase[u]) {
                    if (!Double.isFinite(price[u]) || y < price[u]) {
                        price[u] = y;
                    }
                }
            }
        }

        // 3. Fast 4-pass bottom-up relaxation over active cone recipes so off-path machine recipes
        // have accurate finite unit prices for MachineReadinessClassifier.
        FacilitySnapshot fac = built != null ? built.request().context().facilities() : FacilitySnapshot.empty;
        for (int pass = 0; pass < 4; pass++) {
            boolean changed = false;
            for (int r = 0; r < cone.recipeCount; r++) {
                if (!cone.lpRecActive[r]) {
                    continue;
                }
                double inSum = 0.0;
                boolean ok = true;
                for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                    double bestCand = Double.POSITIVE_INFINITY;
                    int cs = cone.lpInClassStart[pos];
                    int ce = cone.lpInClassStart[pos + 1];
                    for (int c = cs; c < ce; c++) {
                        int cu = cone.lpClassRep[c];
                        if (price[cu] < bestCand) {
                            bestCand = price[cu];
                        }
                    }
                    if (!Double.isFinite(bestCand)) {
                        ok = false;
                        break;
                    }
                    inSum += bestCand * cone.inAmount[pos];
                }
                if (!ok) {
                    continue;
                }
                CompiledRecipe rec = cone.recObjects[r];
                Optional<MachineEntry> sampleM = cone.recCompatMachines[r].isEmpty()
                        ? Optional.empty()
                        : Optional.of(cone.recCompatMachines[r].get(0));
                double craftCost = weights.scalarize(StepCosts.craftCost(rec, 1L, sampleM, false, fac, meta));
                double total = inSum + (Double.isFinite(craftCost) ? craftCost : 0.0);
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int outU = cone.outRes[oi];
                    long outAmt = Math.max(1L, cone.outAmount[oi]);
                    double unit = total / (double) outAmt;
                    if (unit + 1e-9 < price[outU]) {
                        price[outU] = unit;
                        changed = true;
                    }
                }
            }
            if (!changed) {
                break;
            }
        }

        Map<ComponentStackKey, Double> prices = new HashMap<>(n * 2);
        for (int u = 0; u < n; u++) {
            if (Double.isFinite(price[u]) && price[u] >= 0.0) {
                prices.put(cone.resKeys[u], price[u]);
            } else if (cone.usableStock[u] > 0L) {
                prices.put(cone.resKeys[u], 0.15);
            }
        }
        return prices;
    }

    private static PresetOutcome solveTier(
        ConeModel cone,
        PlanningRequest request,
        ObjectivePreset preset,
        CostWeights weights,
        CostMetadataProvider meta,
        String strategyLabel,
        Set<Integer> externalMaskedRecipes,
        boolean allowLastResort,
        boolean allowConservedContainerLoops,
        @Nullable SharedWarmState warmState,
        int maxIrlsRounds,
        boolean allowPostAutomationBranch,
        WorkBudget workBudget
    ) {
        HumanGuidanceView guidance = request.context().guidance();
        Set<Integer> masked = new HashSet<>(externalMaskedRecipes);
        Set<Integer> blockedCatalysts = new HashSet<>();
        if (warmState != null && externalMaskedRecipes.isEmpty()) {
            masked.addAll(warmState.blockedRecipes);
            masked.addAll(warmState.subLpCache.knownDupeRecipes);
            if (!allowConservedContainerLoops) {
                masked.addAll(warmState.blockedConservedContainerRecipes);
                masked.addAll(warmState.subLpCache.knownConservedContainerRecipes);
                blockedCatalysts.addAll(
                    allowLastResort ? warmState.blockedCatalystsWithLr : warmState.blockedCatalystsNoLr
                );
            }
        }

        List<ProductionPlan> discovered = new ArrayList<>();
        ProductionPlan bestPlan = null;
        int bestAdv = Integer.MAX_VALUE;
        double bestScalar = Double.POSITIVE_INFINITY;
        ConeLpBuilder.BuiltConeLp bestBuilt = null;
        RevisedSimplexSolver.SolveResult bestLpResult = null;
        ConeLpBuilder.BuiltConeLp lastBuilt = null;
        RevisedSimplexSolver.SolveResult lastLpResult = null;
        Map<ComponentStackKey, String> lastFailures = new TreeMap<>();
        List<LpAttemptDiagnostic> attemptDiagnostics = new ArrayList<>();
        int irlsRoundsUsed = 0;
        boolean refinedFully = true;

        boolean sawDupeBlock = false;
        boolean sawConservedContainerCut = false;
        boolean sawUnseedableBlock = false;
        Map<ComponentStackKey, String> savedUnseedableReasons = new TreeMap<>();
        ConeLpBuilder.@Nullable BuiltConeLp cutBaseBuilt = null;

        for (int cutRound = 0; cutRound <= maxOuterCuts; cutRound++) {
            if (workBudget.isHardTimeExceeded()) {
                refinedFully = false;
                if (bestPlan == null && !request.targets().isEmpty()) {
                    lastFailures.putIfAbsent(
                        request.targets().get(0).resource(),
                        PlanningFailureReasons.reasonBudgetTruncated
                    );
                }
                break;
            }

            // Build or reuse the sparse LP matrix. When only maskedLocalRecipes grows on outer cut
            // rounds (blockedCatalysts unchanged), fix masked recipe columns' upper bounds to 0.0 in
            // O(cols) instead of rebuilding the entire sparse matrix from scratch.
            ConeLpBuilder.BuiltConeLp built;
            RevisedSimplexSolver.@Nullable WarmStartBasis basis = null;
            if (cutBaseBuilt != null
                    && cutBaseBuilt.options().allowLastResort() == allowLastResort
                    && cutBaseBuilt.options().blockedCatalysts().equals(blockedCatalysts)
                    && masked.containsAll(cutBaseBuilt.options().maskedLocalRecipes())) {
                built = cutBaseBuilt.withAdditionalMaskedRecipes(masked);
                cutBaseBuilt = built;
            } else
                if (warmState != null
                        && warmState.baseBuilt != null
                        && warmState.baseAllowLastResort == allowLastResort
                        && externalMaskedRecipes.isEmpty()
                        && warmState.baseBuilt.options().blockedCatalysts().equals(blockedCatalysts)
                        && masked.containsAll(warmState.baseBuilt.options().maskedLocalRecipes())) {
                            ConeLpBuilder.BuiltConeLp recosted = ConeLpBuilder.recomputeCosts(
                                warmState.baseBuilt,
                                weights,
                                ConeLpBuilder.IrlsState.initial
                            );
                            if (warmState.baseBuilt.options().maskedLocalRecipes().equals(masked)) {
                                built = recosted;
                                basis = warmState.warmBasis;
                            } else {
                                built = recosted.withAdditionalMaskedRecipes(masked);
                            }
                            cutBaseBuilt = built;
                        } else {
                            ConeLpBuilder.BuildOptions opts = ConeLpBuilder.BuildOptions.defaults
                                    .withMaskedRecipes(masked)
                                    .withBlockedCatalysts(blockedCatalysts)
                                    .withAllowLastResort(allowLastResort);
                            built = ConeLpBuilder.build(cone, request, weights, meta, opts, ConeLpBuilder.IrlsState.initial);
                            cutBaseBuilt = built;
                        }
            lastBuilt = built;

            if (built.problem().numCols() == 0) {
                collectConeFallbackReasons(cone, request, lastFailures);
                recordAttemptDiag(
                    attemptDiagnostics,
                    preset,
                    allowLastResort,
                    allowConservedContainerLoops,
                    cutRound,
                    masked.size(),
                    built,
                    null,
                    0L,
                    0L,
                    cone,
                    "empty_lp",
                    lastFailures,
                    -1
                );
                break;
            }

            boolean needCutAndRetry = false;
            ConeLpBuilder.IrlsState prevIrls = ConeLpBuilder.IrlsState.initial;
            int roundsLimit = Math.max(1, maxIrlsRounds);

            for (int irlsRound = 0; irlsRound < roundsLimit; irlsRound++) {
                if (irlsRound > 0 && (workBudget.isSoftTimeExceeded() || workBudget.workCapHit())) {
                    refinedFully = false;
                    break;
                }
                if (workBudget.isHardTimeExceeded()) {
                    refinedFully = false;
                    break;
                }

                long lpStartNanos = System.nanoTime();
                RevisedSimplexSolver.SolveResult lpRes = RevisedSimplexSolver.solve(built.problem(), basis, workBudget);
                long lpMs = Math.max(0L, (System.nanoTime() - lpStartNanos) / 1_000_000L);
                lastLpResult = lpRes;
                irlsRoundsUsed++;

                if (lpRes.status() != RevisedSimplexSolver.Status.optimal) {
                    if (lpRes.status() == RevisedSimplexSolver.Status.budgetExceeded) {
                        refinedFully = false;
                        if (bestPlan == null && !request.targets().isEmpty()) {
                            lastFailures.putIfAbsent(
                                request.targets().get(0).resource(),
                                PlanningFailureReasons.reasonBudgetTruncated
                            );
                        }
                    } else if (lpRes.status() == RevisedSimplexSolver.Status.numericalError) {
                        if (!request.targets().isEmpty()) {
                            lastFailures.putIfAbsent(request.targets().get(0).resource(), "LP_NUMERICAL_ERROR");
                        }
                    } else if (lpRes.status() == RevisedSimplexSolver.Status.unbounded) {
                        if (!request.targets().isEmpty()) {
                            lastFailures.putIfAbsent(request.targets().get(0).resource(), "LP_UNBOUNDED");
                        }
                    } else {
                        collectInfeasibleReasons(cone, request, lpRes, lastFailures);
                    }
                    recordAttemptDiag(
                        attemptDiagnostics,
                        preset,
                        allowLastResort,
                        allowConservedContainerLoops,
                        cutRound,
                        masked.size(),
                        built,
                        lpRes,
                        lpMs,
                        0L,
                        cone,
                        "lp_" + lpRes.status().name(),
                        lastFailures,
                        -1
                    );
                    break;
                }

                // Cache reusable matrix + basis for subsequent presets on the same structure.
                if (warmState != null
                        && externalMaskedRecipes.isEmpty()
                        && irlsRound == 0
                        && lpRes.basis() != null) {
                    warmState.baseBuilt = built;
                    warmState.warmBasis = lpRes.basis();
                    warmState.baseAllowLastResort = allowLastResort;
                }

                long schedStartNanos = System.nanoTime();
                PostSolveScheduler.ScheduleOutcome sched = PostSolveScheduler.schedule(
                    built,
                    lpRes,
                    weights,
                    strategyLabel,
                    workBudget,
                    Set.of(),
                    allowConservedContainerLoops,
                    warmState != null ? warmState.subLpCache : null
                );
                long schedMs = Math.max(0L, (System.nanoTime() - schedStartNanos) / 1_000_000L);

                if (sched.sawConservedContainerCut()) {
                    sawConservedContainerCut = true;
                }
                if (!sched.dupeLocalRecipes().isEmpty()) {
                    sawDupeBlock = true;
                    if (sched.dupeIsConservedContainerLoop()) {
                        sawConservedContainerCut = true;
                    }
                    List<Integer> victims = new ArrayList<>();
                    for (int r : sched.dupeLocalRecipes()) {
                        if (r >= 0 && r < cone.recipeCount && !masked.contains(r)) {
                            victims.add(r);
                        }
                    }
                    if (victims.isEmpty()) {
                        int fallbackVictim = pickCutVictim(cone, sched.dupeLocalRecipes(), masked);
                        if (fallbackVictim >= 0) {
                            victims.add(fallbackVictim);
                        }
                    }
                    boolean syncedIntoMasked = false;
                    if (warmState != null && externalMaskedRecipes.isEmpty()) {
                        boolean syncedSubDupes = warmState.blockedRecipes.addAll(warmState.subLpCache.knownDupeRecipes);
                        syncedIntoMasked |= masked.addAll(warmState.subLpCache.knownDupeRecipes);
                        if (!allowConservedContainerLoops) {
                            syncedSubDupes |= warmState.blockedConservedContainerRecipes.addAll(
                                warmState.subLpCache.knownConservedContainerRecipes
                            );
                            syncedIntoMasked |= masked.addAll(warmState.subLpCache.knownConservedContainerRecipes);
                        }
                        if (syncedSubDupes) {
                            warmState.baseBuilt = null;
                            warmState.warmBasis = null;
                        }
                    }
                    int firstVictim = victims.isEmpty() ? -1 : victims.get(0);
                    recordAttemptDiag(
                        attemptDiagnostics,
                        preset,
                        allowLastResort,
                        allowConservedContainerLoops,
                        cutRound,
                        masked.size(),
                        built,
                        lpRes,
                        lpMs,
                        schedMs,
                        cone,
                        sched.dupeIsConservedContainerLoop() ? "cut_conserved_container" : "cut_dupe",
                        Map.of(),
                        firstVictim
                    );
                    if (!victims.isEmpty() || syncedIntoMasked) {
                        masked.addAll(victims);
                        if (warmState != null && externalMaskedRecipes.isEmpty()) {
                            if (sched.dupeIsConservedContainerLoop()) {
                                warmState.blockedConservedContainerRecipes.addAll(victims);
                                warmState.subLpCache.knownConservedContainerRecipes.addAll(victims);
                                warmState.baseBuilt = null;
                            } else {
                                warmState.blockedRecipes.addAll(victims);
                                warmState.subLpCache.knownDupeRecipes.addAll(victims);
                                if (warmState.baseBuilt != null) {
                                    warmState.baseBuilt = warmState.baseBuilt.withAdditionalMaskedRecipes(warmState.blockedRecipes);
                                }
                            }
                            warmState.warmBasis = null;
                        }
                        needCutAndRetry = true;
                    } else if (!request.targets().isEmpty()) {
                        lastFailures.put(
                            request.targets().get(0).resource(),
                            PlanningFailureReasons.reasonPerpetualMotionBlocked
                        );
                    }
                    break;
                }

                if (warmState != null && externalMaskedRecipes.isEmpty()) {
                    boolean syncedSubDupes = warmState.blockedRecipes.addAll(warmState.subLpCache.knownDupeRecipes);
                    masked.addAll(warmState.subLpCache.knownDupeRecipes);
                    if (!allowConservedContainerLoops) {
                        syncedSubDupes |= warmState.blockedConservedContainerRecipes.addAll(
                            warmState.subLpCache.knownConservedContainerRecipes
                        );
                        masked.addAll(warmState.subLpCache.knownConservedContainerRecipes);
                    }
                    if (syncedSubDupes) {
                        warmState.baseBuilt = null;
                        warmState.warmBasis = null;
                    }
                }

                if (!sched.unseedableCycleRecipes().isEmpty()
                        || !sched.unbootstrappableCatalystResources().isEmpty()
                        || !sched.unbootstrappableCatalystRecipes().isEmpty()) {
                    List<Integer> unseedableVictims = new ArrayList<>();
                    if (!sched.unseedableCycleRecipes().isEmpty()) {
                        sawUnseedableBlock = true;
                        savedUnseedableReasons.putAll(sched.failureReasons());
                        for (int r : sched.unseedableCycleRecipes()) {
                            if (r >= 0 && r < cone.recipeCount && !masked.contains(r)) {
                                unseedableVictims.add(r);
                            }
                        }
                        if (unseedableVictims.isEmpty()) {
                            int fallbackVictim = pickCutVictim(cone, sched.unseedableCycleRecipes(), masked);
                            if (fallbackVictim >= 0) {
                                unseedableVictims.add(fallbackVictim);
                            }
                        }
                    }

                    List<Integer> newlyBlockedCats = new ArrayList<>();
                    for (int cu : sched.unbootstrappableCatalystResources()) {
                        if (blockedCatalysts.add(cu)) {
                            newlyBlockedCats.add(cu);
                        }
                    }

                    int catRecipeVictim = -1;
                    if (unseedableVictims.isEmpty()
                            && newlyBlockedCats.isEmpty()
                            && !sched.unbootstrappableCatalystRecipes().isEmpty()) {
                        catRecipeVictim = pickCutVictim(cone, sched.unbootstrappableCatalystRecipes(), masked);
                    }

                    boolean madeCut = false;
                    int diagVictim = -1;
                    if (!unseedableVictims.isEmpty()) {
                        diagVictim = unseedableVictims.get(0);
                        masked.addAll(unseedableVictims);
                        if (warmState != null && externalMaskedRecipes.isEmpty()) {
                            warmState.blockedRecipes.addAll(unseedableVictims);
                            if (warmState.baseBuilt != null) {
                                warmState.baseBuilt = warmState.baseBuilt.withAdditionalMaskedRecipes(warmState.blockedRecipes);
                            }
                            warmState.warmBasis = null;
                        }
                        madeCut = true;
                    }
                    if (!newlyBlockedCats.isEmpty()) {
                        if (warmState != null && externalMaskedRecipes.isEmpty() && !allowConservedContainerLoops) {
                            Set<Integer> targetWarmCats = allowLastResort
                                    ? warmState.blockedCatalystsWithLr
                                    : warmState.blockedCatalystsNoLr;
                            targetWarmCats.addAll(newlyBlockedCats);
                            warmState.baseBuilt = null;
                            warmState.warmBasis = null;
                        }
                        madeCut = true;
                    }
                    if (catRecipeVictim >= 0) {
                        diagVictim = catRecipeVictim;
                        masked.add(catRecipeVictim);
                        madeCut = true;
                    }

                    String outcomeTag = !unseedableVictims.isEmpty()
                            ? "cut_unseedable_cycle"
                            : "cut_missing_catalyst";
                    recordAttemptDiag(
                        attemptDiagnostics,
                        preset,
                        allowLastResort,
                        allowConservedContainerLoops,
                        cutRound,
                        masked.size(),
                        built,
                        lpRes,
                        lpMs,
                        schedMs,
                        cone,
                        outcomeTag,
                        sched.failureReasons(),
                        diagVictim
                    );
                    if (madeCut) {
                        needCutAndRetry = true;
                    } else {
                        lastFailures.putAll(sched.failureReasons());
                    }
                    break;
                }

                if (sched.plan() != null) {
                    if (irlsRound == 0) {
                        recordAttemptDiag(
                            attemptDiagnostics,
                            preset,
                            allowLastResort,
                            allowConservedContainerLoops,
                            cutRound,
                            masked.size(),
                            built,
                            lpRes,
                            lpMs,
                            schedMs,
                            cone,
                            "ok",
                            Map.of(),
                            -1
                        );
                    }
                    ProductionPlan plan = sched.plan();
                    discovered.add(plan);
                    int adv = advisoryWeight(cone, plan);
                    double scalar = PlanCosts.guidedScalar(plan, weights, guidance);
                    if (bestPlan == null
                            || isStrictlyBetter(adv, scalar, plan.steps().size(), bestAdv, bestScalar, bestPlan.steps().size())) {
                        bestPlan = plan;
                        bestAdv = adv;
                        bestScalar = scalar;
                        bestBuilt = built;
                        bestLpResult = lpRes;
                    }

                    // Advance IRLS fixed-cost amortization state if more rounds remain.
                    if (irlsRound + 1 < roundsLimit && lpRes.primal() != null && lpRes.dual() != null) {
                        ConeLpBuilder.IrlsState nextIrls = built.extractIrlsState(lpRes.primal(), lpRes.dual());
                        if (irlsRound >= 1 && isIrlsConverged(prevIrls, nextIrls)) {
                            break;
                        }
                        if (!hasAnyAmortizableFixedCosts(nextIrls)) {
                            break;
                        }
                        prevIrls = nextIrls;
                        built = ConeLpBuilder.recomputeCosts(built, weights, nextIrls);
                        basis = lpRes.basis();
                    }
                } else {
                    if (workBudget.isHardTimeExceeded()) {
                        refinedFully = false;
                        if (bestPlan == null && !request.targets().isEmpty()) {
                            lastFailures.putIfAbsent(
                                request.targets().get(0).resource(),
                                PlanningFailureReasons.reasonBudgetTruncated
                            );
                        }
                    }
                    lastFailures.putAll(sched.failureReasons());
                    recordAttemptDiag(
                        attemptDiagnostics,
                        preset,
                        allowLastResort,
                        allowConservedContainerLoops,
                        cutRound,
                        masked.size(),
                        built,
                        lpRes,
                        lpMs,
                        schedMs,
                        cone,
                        workBudget.isHardTimeExceeded() ? "budget_exceeded" : "sched_failed",
                        sched.failureReasons(),
                        -1
                    );
                    break;
                }
            }

            if (!needCutAndRetry) {
                break;
            }
        }

        // Optional post-LP A13 SetupLineStep automation branch under factoryScale / stayAtBase.
        if (allowPostAutomationBranch
                && bestPlan != null
                && bestBuilt != null
                && bestLpResult != null
                && (preset == ObjectivePreset.factoryScale || preset == ObjectivePreset.stayAtBase)
                && !workBudget.isSoftTimeExceeded()
                && !workBudget.workCapHit()) {
            List<ProductionPlan> autoBranches = probeAutomationBranches(
                cone,
                bestPlan,
                bestBuilt,
                bestLpResult,
                weights,
                meta,
                warmState != null ? warmState.subLpCache : null,
                workBudget
            );
            for (ProductionPlan ap : autoBranches) {
                discovered.add(ap);
                int adv = advisoryWeight(cone, ap);
                double scalar = PlanCosts.guidedScalar(ap, weights, guidance);
                if (isStrictlyBetter(adv, scalar, ap.steps().size(), bestAdv, bestScalar, bestPlan.steps().size())) {
                    bestPlan = ap;
                    bestAdv = adv;
                    bestScalar = scalar;
                }
            }
        }

        if (bestPlan == null && lastFailures.isEmpty()) {
            if (sawUnseedableBlock && !savedUnseedableReasons.isEmpty()) {
                lastFailures.putAll(savedUnseedableReasons);
            } else if (sawDupeBlock && !request.targets().isEmpty()) {
                lastFailures.put(
                    request.targets().get(0).resource(),
                    PlanningFailureReasons.reasonPerpetualMotionBlocked
                );
            }
        }

        return new PresetOutcome(
            bestPlan,
            discovered,
            bestBuilt != null ? bestBuilt : lastBuilt,
            bestLpResult != null ? bestLpResult : lastLpResult,
            lastFailures,
            irlsRoundsUsed,
            refinedFully,
            sawConservedContainerCut,
            List.copyOf(attemptDiagnostics)
        );
    }

    private static void appendDiagnosticsCapped(
        List<LpAttemptDiagnostic> dst,
        List<LpAttemptDiagnostic> src,
        int cap
    ) {
        for (LpAttemptDiagnostic d : src) {
            if (dst.size() >= cap) {
                break;
            }
            dst.add(d);
        }
    }

    private static void recordAttemptDiag(
        List<LpAttemptDiagnostic> out,
        ObjectivePreset preset,
        boolean allowLastResort,
        boolean allowConservedContainerLoops,
        int cutRound,
        int maskedCount,
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.@Nullable SolveResult lpRes,
        long lpMs,
        long schedMs,
        ConeModel cone,
        String schedOutcome,
        Map<ComponentStackKey, String> failureReasons,
        int cutVictimLocalRecipe
    ) {
        if (out.size() >= 32) {
            return;
        }
        var prob = built.problem();
        String lpStatus = lpRes == null
                ? "none"
                : (lpRes.failureDetail().isEmpty()
                        ? lpRes.status().name()
                        : lpRes.status().name() + ":" + lpRes.failureDetail());
        int pivots = lpRes == null ? 0 : lpRes.pivots();
        double p1Obj = lpRes == null ? 0.0 : lpRes.phaseOneObjective();
        double maxBasic = lpRes == null ? 0.0 : lpRes.maxAbsBasic();
        List<String> topFarkas = (lpRes != null && lpRes.status() == RevisedSimplexSolver.Status.infeasible)
                ? summarizeTopFarkasRows(cone, built, lpRes)
                : List.of();
        Map<String, String> failMap = new LinkedHashMap<>();
        int fc = 0;
        for (var e : failureReasons.entrySet()) {
            if (fc++ >= 8) break;
            failMap.put(e.getKey().toString(), e.getValue());
        }
        String victimDesc = null;
        if (cutVictimLocalRecipe >= 0 && cutVictimLocalRecipe < cone.recipeCount) {
            CompiledRecipe rec = cone.recObjects[cutVictimLocalRecipe];
            victimDesc = rec.key().shortString() + " [role=" + rec.role().name()
                    + ", adv=" + rec.advisory().name()
                    + ", in=" + rec.inputs().size()
                    + ", out=" + rec.outputs().size() + "]";
        }
        out.add(
            new LpAttemptDiagnostic(
                preset.name(),
                allowLastResort,
                allowConservedContainerLoops,
                cutRound,
                maskedCount,
                prob.numRows(),
                prob.numCols(),
                prob.values().length,
                lpStatus,
                pivots,
                lpMs,
                schedMs,
                p1Obj,
                maxBasic,
                topFarkas,
                schedOutcome,
                failMap,
                victimDesc
            )
        );
    }

    private static List<String> summarizeTopFarkasRows(
        ConeModel cone,
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpRes
    ) {
        double[] farkas = lpRes.dual();
        if (farkas == null || farkas.length == 0) {
            return List.of();
        }
        // Count active LP columns that positively supply each row.
        int m = built.problem().numRows();
        int[] posColCount = new int[m];
        int[] colStart = built.problem().colStart();
        int[] rowIdx = built.problem().rowIdx();
        double[] vals = built.problem().values();
        for (int j = 0; j < built.problem().numCols(); j++) {
            for (int k = colStart[j]; k < colStart[j + 1]; k++) {
                if (vals[k] > 1e-12) {
                    posColCount[rowIdx[k]]++;
                }
            }
        }
        List<Integer> nonzeroRows = new ArrayList<>();
        for (int i = 0; i < Math.min(m, farkas.length); i++) {
            if (Double.isFinite(farkas[i]) && Math.abs(farkas[i]) > 1e-15) {
                nonzeroRows.add(i);
            }
        }
        nonzeroRows.sort((a, b) -> Double.compare(Math.abs(farkas[b]), Math.abs(farkas[a])));
        int lim = Math.min(12, nonzeroRows.size());
        List<String> out = new ArrayList<>(lim);
        for (int i = 0; i < lim; i++) {
            int row = nonzeroRows.get(i);
            String fStr = String.format(Locale.ROOT, "%.4e", farkas[row]);
            if (row < cone.nodeCount) {
                String tierStr = cone.tier[row] >= ConeModel.infTier ? "INF" : Integer.toString(cone.tier[row]);
                AcquisitionOption opt = cone.acquireOption[row];
                String acqStr = opt == null
                        ? "none"
                        : (opt.kind().name() + "(ub=" + (opt.guaranteedQuantity() == Long.MAX_VALUE ? "INF" : opt.guaranteedQuantity()) + ")");
                out.add(
                    cone.resKeys[row]
                            + " (farkas=" + fStr
                            + ", tier=" + tierStr
                            + ", lpPosCols=" + posColCount[row]
                            + ", acq=" + acqStr
                            + ", free=" + cone.freeBase[row]
                            + ", banned=" + cone.bannedRes[row]
                            + ")"
                );
            } else {
                int pIdx = row - cone.nodeCount;
                ConeLpBuilder.TagPoolMeta pool = pIdx >= 0 && pIdx < built.tagPools().length ? built.tagPools()[pIdx] : null;
                String tagDesc = pool != null && pool.tag() != null ? pool.tag().location().toString() : "anon";
                int repCnt = pool != null ? pool.candidateReps().length : 0;
                out.add(
                    "tagPool[" + pIdx + ",tag=" + tagDesc + ",reps=" + repCnt + "] (farkas=" + fStr
                            + ", lpPosCols=" + posColCount[row] + ")"
                );
            }
        }
        return List.copyOf(out);
    }

    private static int probeAlternativeRoutes(
        ConeModel cone,
        PlanningRequest request,
        CostWeights effectiveWeights,
        CostMetadataProvider meta,
        List<ProductionPlan> rawCandidates,
        SharedWarmState warmState,
        WorkBudget workBudget
    ) {
        ProductionPlan anchor = rawCandidates.get(0);
        int probed = 0;
        int roundsUsed = 0;
        Set<Integer> triedLocalRecipes = new HashSet<>();

        for (int i = anchor.steps().size() - 1; i >= 0 && probed < 2; i--) {
            if (workBudget.isSoftTimeExceeded() || !workBudget.consumeWork()) {
                break;
            }
            PlanStep step = anchor.steps().get(i);
            int candidateLocalR = findAltProbeRecipe(cone, step, triedLocalRecipes);
            if (candidateLocalR < 0) {
                continue;
            }
            triedLocalRecipes.add(candidateLocalR);
            probed++;

            Set<Integer> altMask = new HashSet<>(warmState.blockedRecipes);
            altMask.add(candidateLocalR);
            PresetOutcome altOut = solvePreset(
                cone,
                request,
                request.profile().preset(),
                effectiveWeights,
                meta,
                "cirrus.strategy.alternative_branch",
                altMask,
                warmState,
                2,
                false,
                workBudget
            );
            roundsUsed += altOut.irlsRounds();
            if (altOut.bestPlan() != null) {
                rawCandidates.add(altOut.bestPlan());
            }
        }
        return roundsUsed;
    }

    private static int findAltProbeRecipe(ConeModel cone, PlanStep step, Set<Integer> alreadyTried) {
        if (step instanceof CraftStep cs) {
            return checkRecipeHasAlternative(cone, cs, alreadyTried);
        }
        if (step instanceof CycleLoopStep cl) {
            for (CraftStep inner : cl.singleIterationTemplate()) {
                int lr = checkRecipeHasAlternative(cone, inner, alreadyTried);
                if (lr >= 0) {
                    return lr;
                }
            }
        }
        return -1;
    }

    private static int checkRecipeHasAlternative(ConeModel cone, CraftStep cs, Set<Integer> alreadyTried) {
        Optional<CompiledRecipe> optRec = cone.graph.recipeByKey(cs.recipeKey());
        if (optRec.isEmpty()) {
            return -1;
        }
        int localR = cone.localRecipe(optRec.get().compactId());
        if (localR < 0 || cone.recPinned[localR] || alreadyTried.contains(localR)) {
            return -1;
        }
        for (int oi = cone.outStart[localR]; oi < cone.outStart[localR + 1]; oi++) {
            int outU = cone.outRes[oi];
            int altProducers = 0;
            for (int r = 0; r < cone.recipeCount; r++) {
                if (r == localR || !cone.lpRecActive[r]) continue;
                for (int oj = cone.outStart[r]; oj < cone.outStart[r + 1]; oj++) {
                    if (cone.outRes[oj] == outU) {
                        altProducers++;
                        break;
                    }
                }
            }
            if (altProducers > 0 || cone.acquireOption[outU] != null || cone.bestLine[outU] != null) {
                return localR;
            }
        }
        return -1;
    }

    private static List<ProductionPlan> probeAutomationBranches(
        ConeModel cone,
        ProductionPlan incumbentPlan,
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpRes,
        CostWeights weights,
        CostMetadataProvider meta,
        PostSolveScheduler.@Nullable SubLpCache subLpCache,
        WorkBudget budget
    ) {
        List<CraftStep> heavyCrafts = new ArrayList<>();
        for (PlanStep step : incumbentPlan.steps()) {
            if (step instanceof CraftStep cs && !cs.executedByAutomation()) {
                Namespace sysId = cs.recipeKey().systemId();
                Set<Namespace> sysTags = cone.graph.recipeByKey(cs.recipeKey())
                        .map(CompiledRecipe::systemTags)
                        .orElse(Set.of());
                MachineCapabilityId cap = MachineCapabilityGroups.capabilityOf(sysId);
                double setupH = meta.estimateLineSetupHumanSeconds(sysId, sysTags, cap);
                if (cs.batches() >= 32L
                        || cs.stepCost().passiveWaitSeconds() >= 120.0
                        || cs.stepCost().totalActiveSeconds() > setupH * 0.25) {
                    heavyCrafts.add(cs);
                }
            }
        }
        if (heavyCrafts.isEmpty()) {
            return List.of();
        }
        heavyCrafts.sort(
            Comparator.comparingDouble(
                (CraftStep cs) -> cs.stepCost().passiveWaitSeconds() + cs.stepCost().totalActiveSeconds() * 4.0
            ).reversed()
        );
        List<ProductionPlan> plans = new ArrayList<>();
        int tries = Math.min(3, heavyCrafts.size());
        for (int i = 0; i < tries; i++) {
            if (budget.isSoftTimeExceeded() || !budget.consumeWork()) {
                break;
            }
            CraftStep cs = heavyCrafts.get(i);
            Optional<CompiledRecipe> recOpt = cone.graph.recipeByKey(cs.recipeKey());
            if (recOpt.isEmpty()) continue;
            int lr = cone.localRecipe(recOpt.get().compactId());
            if (lr < 0 || cone.recCompatMachines[lr].isEmpty()) continue;
            PostSolveScheduler.ScheduleOutcome out = PostSolveScheduler.schedule(
                built,
                lpRes,
                weights,
                "invest_automation_line",
                budget,
                Set.of(lr),
                false,
                subLpCache
            );
            if (out.plan() != null) {
                plans.add(out.plan());
            }
        }
        return plans;
    }

    private static int pickCutVictim(ConeModel cone, List<Integer> candidates, Set<Integer> alreadyMasked) {
        int best = -1;
        double worstFidelity = Double.POSITIVE_INFINITY;
        int worstAdvisory = -1;
        boolean bestPinned = true;

        for (int r : candidates) {
            if (r < 0 || r >= cone.recipeCount || alreadyMasked.contains(r)) {
                continue;
            }
            boolean pinned = cone.recPinned[r];
            double fid = cone.recObjects[r].structuralFidelity();
            int adv = cone.recAdvisory[r].weight();
            if (best < 0
                    || (!pinned && bestPinned)
                    || (pinned == bestPinned && fid + 1e-9 < worstFidelity)
                    || (pinned == bestPinned && Math.abs(fid - worstFidelity) <= 1e-9 && adv > worstAdvisory)
                    || (pinned == bestPinned && Math.abs(fid - worstFidelity) <= 1e-9 && adv == worstAdvisory && r > best)) {
                best = r;
                bestPinned = pinned;
                worstFidelity = fid;
                worstAdvisory = adv;
            }
        }
        return best;
    }

    private static boolean hasUnmaskedLastResort(ConeModel cone, Set<Integer> masked) {
        for (int r = 0; r < cone.recipeCount; r++) {
            if (cone.lpRecActive[r]
                    && cone.recAdvisory[r] == RecipeAdvisory.lastResort
                    && !cone.recPinned[r]
                    && !masked.contains(r)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnyAmortizableFixedCosts(ConeLpBuilder.IrlsState state) {
        return !state.machineFlow().isEmpty()
                || !state.catalystFlow().isEmpty()
                || !state.tripEpisodeFlow().isEmpty()
                || !state.lineFlow().isEmpty();
    }

    private static boolean isIrlsConverged(ConeLpBuilder.IrlsState prev, ConeLpBuilder.IrlsState next) {
        return flowMapConverged(prev.machineFlow(), next.machineFlow())
                && flowMapConverged(prev.catalystFlow(), next.catalystFlow())
                && flowMapConverged(prev.tripEpisodeFlow(), next.tripEpisodeFlow())
                && flowMapConverged(prev.lineFlow(), next.lineFlow())
                && flowMapConverged(prev.recipeColFlow(), next.recipeColFlow());
    }

    private static <K> boolean flowMapConverged(Map<K, Double> prev, Map<K, Double> next) {
        if (prev.size() != next.size()) {
            return false;
        }
        for (var e : prev.entrySet()) {
            Double nv = next.get(e.getKey());
            if (nv == null) {
                return false;
            }
            double pv = e.getValue();
            double denom = Math.max(1.0, Math.max(Math.abs(pv), Math.abs(nv)));
            if (Math.abs(pv - nv) / denom > irlsActivityConvergenceRelTol) {
                return false;
            }
        }
        return true;
    }

    private static void collectInfeasibleReasons(
        ConeModel cone,
        PlanningRequest request,
        RevisedSimplexSolver.SolveResult lpRes,
        Map<ComponentStackKey, String> unmetReasons
    ) {
        double[] farkas = lpRes.dual();
        if (farkas != null && farkas.length > 0) {
            int added = 0;
            int lim = Math.min(cone.nodeCount, farkas.length);
            for (int u = 0; u < lim && added < 6; u++) {
                if (Math.abs(farkas[u]) <= 1e-6) {
                    continue;
                }
                ComponentStackKey rk = cone.resKeys[u];
                if (cone.bannedRes[u]) {
                    unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonResourceBanned);
                    added++;
                } else if (cone.blockingRuleIds.containsKey(rk)) {
                    unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonHumanRule);
                    added++;
                } else if (hasOnlyUnbuildableMachineProducers(cone, request, u)) {
                    unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonMachineUnbuildable);
                    added++;
                }
            }
        }
        if (unmetReasons.isEmpty()) {
            collectConeFallbackReasons(cone, request, unmetReasons);
        }
    }

    private static void collectConeFallbackReasons(
        ConeModel cone,
        PlanningRequest request,
        Map<ComponentStackKey, String> unmetReasons
    ) {
        for (TargetDemand td : request.targets()) {
            ComponentStackKey rk = td.resource();
            int u = cone.localRes(rk);
            if (u < 0) {
                unmetReasons.putIfAbsent(
                    rk,
                    cone.truncatedByBudget ? PlanningFailureReasons.reasonBudgetTruncated : PlanningFailureReasons.reasonNoSource
                );
            } else if (cone.bannedRes[u]) {
                unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonResourceBanned);
            } else if (cone.blockingRuleIds.containsKey(rk)) {
                unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonHumanRule);
            } else if (hasOnlyUnbuildableMachineProducers(cone, request, u)) {
                unmetReasons.putIfAbsent(rk, PlanningFailureReasons.reasonMachineUnbuildable);
            } else {
                unmetReasons.putIfAbsent(
                    rk,
                    cone.truncatedByBudget ? PlanningFailureReasons.reasonBudgetTruncated : PlanningFailureReasons.reasonNoSource
                );
            }
        }
    }

    private static boolean hasOnlyUnbuildableMachineProducers(ConeModel cone, PlanningRequest request, int u) {
        if (cone.acquireOption[u] != null || cone.freeBase[u] || cone.bestLine[u] != null || cone.usableStock[u] > 0L) {
            return false;
        }
        FacilitySnapshot fac = request.context().facilities();
        HumanGuidanceView guidance = request.context().guidance();
        boolean sawProducer = false;
        for (int r = 0; r < cone.recipeCount; r++) {
            if (!cone.lpRecActive[r]) continue;
            boolean producesU = false;
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                if (cone.outRes[oi] == u) {
                    producesU = true;
                    break;
                }
            }
            if (!producesU) continue;
            sawProducer = true;
            if (cone.recHandCraftable[r] || cone.recCompatMachines[r].isEmpty()) {
                return false;
            }
            MachineCapabilityId cap = cone.recCapability[r];
            for (var og : fac.ownedMachines()) {
                if (og.count() > 0 && cap != null && cap.equals(og.capability())) {
                    return false;
                }
            }
            for (MachineEntry m : cone.recCompatMachines[r]) {
                if (fac.ownsMachineFor(m) || guidance.isWillingToBuild(m)) {
                    return false;
                }
            }
        }
        return sawProducer;
    }

    private static int advisoryWeight(ConeModel cone, ProductionPlan plan) {
        int sum = 0;
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep cs) {
                Optional<CompiledRecipe> r = cone.graph.recipeByKey(cs.recipeKey());
                if (r.isPresent()) sum += r.get().advisory().weight();
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    Optional<CompiledRecipe> r = cone.graph.recipeByKey(inner.recipeKey());
                    if (r.isPresent()) sum += r.get().advisory().weight();
                }
            }
        }
        return sum;
    }

    private static boolean isStrictlyBetter(int advA, double sA, int stepsA, int advB, double sB, int stepsB) {
        if (advA != advB) return advA < advB;
        if (Math.abs(sA - sB) > 1e-9) return sA < sB;
        return stepsA < stepsB;
    }

    public static String labelForPreset(ObjectivePreset preset) {
        return switch (preset) {
            case autoSmart -> "cirrus.strategy.auto_smart";
            case stayAtBase -> "cirrus.strategy.stay_at_base";
            case quickHandcraft -> "cirrus.strategy.quick_handcraft";
            case factoryScale -> "cirrus.strategy.factory_scale";
            case frugalMaterials -> "cirrus.strategy.frugal_materials";
            case lowCognitive -> "cirrus.strategy.low_cognitive";
        };
    }
}
