package dev.vfyjxf.cirrus.production.judge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.CompiledMappingRecipe;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.MappingEntry;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.TagCoverage;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.InternalConversion;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport.CheckStage;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport.IssueSeverity;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport.ReplayMetrics;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport.VerificationIssue;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.LiftedStepFamily;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.ResourceDomain;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision.BlockerKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyMachineRequirement;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyStateStep;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.BranchKey;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Independent five-stage execution replay and solver-equivalence verifier for
 * {@link MaterializedProductionPlan}.
 *
 * <p>Unlike a static net-sum conservation check (which cannot detect causal ordering violations,
 * unready machines, illegal world acquisitions, dead upstream subtrees, or materialization drift
 * from the LP/MIP flow), this verifier independently replays the plan forward and backward against
 * the raw {@link RecipeUniverse} and cross-checks quotient-space equivalence against
 * {@link SolvedFlowResult}.
 */
public final class PlanExecutionVerifier {

    private static final double steadyTol = 1e-4;
    private static final int maxCycleReplayRounds = 4096;

    public PlanVerificationReport verify(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        @Nullable SolvedFlowResult flow,
        MaterializedProductionPlan plan
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(belief, "belief");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(plan, "plan");

        List<VerificationIssue> issues = new ArrayList<>();
        MetricsAcc acc = new MetricsAcc();

        if (!plan.isFeasible()) {
            if (plan.blockerDecisions().isEmpty()) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "INFEASIBLE_WITHOUT_BLOCKER",
                        -1,
                        null,
                        "Plan status is " + plan.status() + " without any diagnostic blocker decision"
                    )
                );
            }
            checkBlockerSanity(model, query, plan, issues, acc);
            return buildReport(issues, acc);
        }

        acc.stepsVerified = plan.transientSteps().size();

        // Stage 1: Raw RecipeUniverse stoichiometry, pool, machine, and catalyst verification.
        verifyRecipeMatch(model, plan, issues, acc);

        // Stage 1b: Post-solve polymorphism overlay soundness verification (when refined).
        if (!plan.polymorphismOverlay().isEmpty()) {
            verifyPolymorphismOverlay(model, belief, reachability, query, plan, issues);
        }

        // Stage 2: Stateful forward step-by-step execution replay (inventory, facilities, cycles, world sources).
        verifyForwardReplay(model, belief, reachability, query, plan, issues, acc);

        // Stage 3: Reverse demand closure & batch minimality check.
        verifyReverseTrace(model, query, flow, plan, issues, acc);

        // Stage 4: Quotient-space equivalence check between SolvedFlowResult and MaterializedProductionPlan.
        if (flow != null && flow.isFeasible()) {
            verifySolverEquivalence(model, belief, reachability, query, flow, plan, issues, acc);
        }

        // Stage 5: Independent route-sanity diagnostics (warnings, decoupled from hard execution errors).
        verifySanity(model, belief, query, plan, issues, acc);

        return buildReport(issues, acc);
    }

    // -------------------------------------------------------------------------
    // Stage 1: Raw RecipeUniverse stoichiometry & machine/catalyst verification
    // -------------------------------------------------------------------------

    private static void verifyRecipeMatch(
        AnalyzedProductionModel model,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        List<TransientStep> steps = plan.transientSteps();

        for (int i = 0; i < steps.size(); i++) {
            TransientStep step = steps.get(i);
            UniverseRecipe ur = uni.recipeByKey(step.recipeKey());
            if (ur == null) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "UNKNOWN_RECIPE_KEY",
                        i,
                        step.recipeKey().shortString(),
                        "Step references recipe key absent from RecipeUniverse"
                    )
                );
                continue;
            }
            long batches = step.batches();

            // 1a-1b. Verify inputs & outputs against raw recipe (handling duplicate CompiledRecipeKeys such as JEI villager trades).
            List<VerificationIssue> firstTryIssues = new ArrayList<>(4);
            verifyTransientStepInputs(uni, ur, step, i, batches, firstTryIssues);
            verifyTransientStepOutputs(uni, ur, step, i, batches, firstTryIssues);
            UniverseRecipe matchedUr = ur;
            if (!firstTryIssues.isEmpty()) {
                for (UniverseRecipe cand : uni.recipes()) {
                    if (cand.recipeId() == ur.recipeId() || !cand.key().equals(step.recipeKey())) {
                        continue;
                    }
                    List<VerificationIssue> altIssues = new ArrayList<>(4);
                    verifyTransientStepInputs(uni, cand, step, i, batches, altIssues);
                    verifyTransientStepOutputs(uni, cand, step, i, batches, altIssues);
                    if (altIssues.isEmpty()) {
                        matchedUr = cand;
                        firstTryIssues.clear();
                        break;
                    }
                }
                issues.addAll(firstTryIssues);
            }

            // 1c. Verify internalQuotientConversion flag consistency.
            if (step.internalQuotientConversion() && !isRecordedInternalConversion(qg, uni, matchedUr)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.warn,
                        "UNDECLARED_INTERNAL_CONVERSION_FLAG",
                        i,
                        step.recipeKey().shortString(),
                        "Step is flagged internalQuotientConversion=true but recipe is not an intra-class conversion edge"
                    )
                );
            }

            // 1d. Verify machine & reusable catalyst legality.
            verifyStepMachineAndCatalysts(uni, qg, matchedUr, step.requiredMachine(), step.requiredCatalysts(), i, issues);
        }

        // 1e. Verify steady-state steps & rates if present.
        if (!plan.steadySteps().isEmpty()) {
            verifySteadySteps(uni, plan, issues, acc);
        }
    }

    private static void verifyTransientStepInputs(
        RecipeUniverse uni,
        UniverseRecipe ur,
        TransientStep step,
        int stepIdx,
        long batches,
        List<VerificationIssue> issues
    ) {
        List<ConsumedInputSlot> slots = ur.consumedInputs();
        Map<StackKey, Long> remaining = new LinkedHashMap<>(step.inputs());

        // Group consumed slots by poolId so duplicate identical pools sum cleanly.
        Map<Integer, Long> requiredByPool = new LinkedHashMap<>();
        for (ConsumedInputSlot slot : slots) {
            long need = safeMul(slot.amount(), batches);
            requiredByPool.merge(slot.poolId(), need, PlanExecutionVerifier::safeAdd);
        }

        // Match singleton pools first so shared multi-candidate pools don't steal singleton allocations.
        List<Map.Entry<Integer, Long>> multiPools = new ArrayList<>();
        for (Map.Entry<Integer, Long> pe : requiredByPool.entrySet()) {
            CandidatePool pool = uni.poolOf(pe.getKey());
            if (pool.isEmpty()) {
                continue;
            }
            if (pool.isSingleton()) {
                StackKey k = uni.resourceOf(pool.singletonResourceId());
                long need = pe.getValue();
                long avail = remaining.getOrDefault(k, 0L);
                if (avail < need) {
                    issues.add(
                        new VerificationIssue(
                            CheckStage.recipeMatch,
                            IssueSeverity.error,
                            "INPUT_STOICHIOMETRY_MISMATCH",
                            stepIdx,
                            step.recipeKey().shortString(),
                            "Expected " + need + "x " + k.displayId() + " for " + batches + " batch(es), got " + avail
                        )
                    );
                }
                long left = avail - need;
                if (left <= 0L) {
                    remaining.remove(k);
                } else {
                    remaining.put(k, left);
                }
            } else {
                multiPools.add(pe);
            }
        }

        // Sort multi-candidate pools smallest-first, and within each pool prefer candidates that
        // appear in the fewest remaining pools (preventing shared items like emerald from being
        // greedily stolen from a pool where another exclusive item like sulfur_dust fits!).
        Map<StackKey, Integer> poolFreq = new HashMap<>();
        for (Map.Entry<Integer, Long> pe : multiPools) {
            for (int rid : uni.poolOf(pe.getKey()).memberIdsUnsafe()) {
                StackKey cand = uni.resourceOf(rid);
                if (remaining.containsKey(cand)) {
                    poolFreq.merge(cand, 1, Integer::sum);
                }
            }
        }
        multiPools.sort(
            (a, b) -> Integer.compare(
                uni.poolOf(a.getKey()).memberIdsUnsafe().length,
                uni.poolOf(b.getKey()).memberIdsUnsafe().length
            )
        );
        for (Map.Entry<Integer, Long> pe : multiPools) {
            CandidatePool pool = uni.poolOf(pe.getKey());
            long need = pe.getValue();
            long matched = 0L;
            List<StackKey> availCands = new ArrayList<>(4);
            for (int rid : pool.memberIdsUnsafe()) {
                StackKey cand = uni.resourceOf(rid);
                if (remaining.getOrDefault(cand, 0L) > 0L && !availCands.contains(cand)) {
                    availCands.add(cand);
                }
            }
            availCands.sort(
                (c1, c2) -> Integer.compare(
                    poolFreq.getOrDefault(c1, Integer.MAX_VALUE),
                    poolFreq.getOrDefault(c2, Integer.MAX_VALUE)
                )
            );
            for (StackKey cand : availCands) {
                if (matched >= need) {
                    break;
                }
                long avail = remaining.getOrDefault(cand, 0L);
                if (avail <= 0L) {
                    continue;
                }
                long take = Math.min(avail, need - matched);
                matched += take;
                long left = avail - take;
                if (left <= 0L) {
                    remaining.remove(cand);
                } else {
                    remaining.put(cand, left);
                }
            }
            if (matched < need) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "INPUT_STOICHIOMETRY_MISMATCH",
                        stepIdx,
                        step.recipeKey().shortString(),
                        "Pool #" + pe.getKey() + " needed " + need + " units across " + batches
                                + " batch(es), matched only " + matched
                    )
                );
            }
        }

        // Allow optional amortized durability tool consumption from ChannelRequirements.
        if (!remaining.isEmpty()) {
            for (ChannelRequirement req : ur.channelRequirements()) {
                if (req.durabilityCostPerBatch() <= 0 || req.maxDurability() <= 0) {
                    continue;
                }
                long maxTools = Math.ceilDiv(safeMul(batches, req.durabilityCostPerBatch()), req.maxDurability());
                CandidatePool pool = uni.poolOf(req.poolId());
                long consumed = 0L;
                for (int rid : pool.memberIdsUnsafe()) {
                    if (consumed >= maxTools) {
                        break;
                    }
                    StackKey cand = uni.resourceOf(rid);
                    long avail = remaining.getOrDefault(cand, 0L);
                    if (avail > 0L) {
                        long take = Math.min(avail, maxTools - consumed);
                        consumed += take;
                        long left = avail - take;
                        if (left <= 0L) {
                            remaining.remove(cand);
                        } else {
                            remaining.put(cand, left);
                        }
                    }
                }
            }
        }

        if (!remaining.isEmpty()) {
            Map.Entry<StackKey, Long> extra = remaining.entrySet().iterator().next();
            issues.add(
                new VerificationIssue(
                    CheckStage.recipeMatch,
                    IssueSeverity.error,
                    "INPUT_NOT_IN_POOL",
                    stepIdx,
                    step.recipeKey().shortString(),
                    "Step consumes unexpected/excess input " + extra.getValue() + "x " + extra.getKey().displayId()
                )
            );
        }
    }

    private static void verifyTransientStepOutputs(
        RecipeUniverse uni,
        UniverseRecipe ur,
        TransientStep step,
        int stepIdx,
        long batches,
        List<VerificationIssue> issues
    ) {
        Map<StackKey, Long> expected = new LinkedHashMap<>();
        for (ProducedOutputSlot out : ur.outputs()) {
            StackKey k = uni.resourceOf(out.resourceId());
            expected.merge(k, safeMul(out.amount(), batches), PlanExecutionVerifier::safeAdd);
        }
        for (ContainerReturnSlot ret : ur.containerReturns()) {
            StackKey k = uni.resourceOf(ret.resourceId());
            expected.merge(k, safeMul(ret.amount(), batches), PlanExecutionVerifier::safeAdd);
        }
        if (!expected.equals(step.outputs())) {
            issues.add(
                new VerificationIssue(
                    CheckStage.recipeMatch,
                    IssueSeverity.error,
                    "OUTPUT_STOICHIOMETRY_MISMATCH",
                    stepIdx,
                    step.recipeKey().shortString(),
                    "Expected outputs " + formatStackMap(expected) + " for " + batches
                            + " batch(es), got " + formatStackMap(step.outputs())
                )
            );
        }
    }

    private static boolean isRecordedInternalConversion(QuotientGraph qg, RecipeUniverse uni, UniverseRecipe ur) {
        if (ur.outputs().isEmpty()) {
            return false;
        }
        int outRes = ur.outputs().getFirst().resourceId();
        int cid = qg.classIdOfResource(outRes);
        for (InternalConversion ic : qg.classOf(cid).internalConversions()) {
            if (ic.universeRecipeId() == ur.recipeId() || ic.key().equals(ur.key())) {
                return true;
            }
        }
        return false;
    }

    private static void verifyStepMachineAndCatalysts(
        RecipeUniverse uni,
        QuotientGraph qg,
        UniverseRecipe ur,
        @Nullable StackKey requiredMachine,
        List<StackKey> requiredCatalysts,
        int stepIdx,
        List<VerificationIssue> issues
    ) {
        List<MachineEntry> compat = ur.compatibleMachines();
        if (!ur.handCraftable() && !compat.isEmpty()) {
            if (requiredMachine == null) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "MISSING_OR_ILLEGAL_MACHINE",
                        stepIdx,
                        ur.key().shortString(),
                        "Non-handcraftable recipe requires a machine but requiredMachine is null"
                    )
                );
            } else {
                boolean legal = false;
                int reqRid = uni.resourceIdOf(requiredMachine);
                int reqCid = reqRid >= 0 ? qg.classIdOfResource(reqRid) : -1;
                for (MachineEntry me : compat) {
                    if (me.contentKey().isEmpty()) {
                        continue;
                    }
                    StackKey mk = me.contentKey().get();
                    if (mk.equals(requiredMachine)) {
                        legal = true;
                        break;
                    }
                    int mRid = uni.resourceIdOf(mk);
                    if (reqCid >= 0 && mRid >= 0 && qg.classIdOfResource(mRid) == reqCid) {
                        legal = true;
                        break;
                    }
                }
                if (!legal) {
                    issues.add(
                        new VerificationIssue(
                            CheckStage.recipeMatch,
                            IssueSeverity.error,
                            "MISSING_OR_ILLEGAL_MACHINE",
                            stepIdx,
                            ur.key().shortString(),
                            "Machine " + requiredMachine.displayId() + " is not in recipe's compatibleMachines"
                        )
                    );
                }
            }
        }

        if (!ur.channelRequirements().isEmpty()) {
            IntOpenHashSet presentCatClasses = new IntOpenHashSet(requiredCatalysts.size() * 2 + 2);
            Set<StackKey> presentCatKeys = new HashSet<>(requiredCatalysts);
            for (StackKey ck : requiredCatalysts) {
                int rid = uni.resourceIdOf(ck);
                if (rid >= 0) {
                    presentCatClasses.add(qg.classIdOfResource(rid));
                }
            }
            for (ChannelRequirement req : ur.channelRequirements()) {
                if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                    continue;
                }
                CandidatePool pool = uni.poolOf(req.poolId());
                if (pool.isEmpty()) {
                    continue;
                }
                boolean satisfied = false;
                for (int rid : pool.memberIdsUnsafe()) {
                    StackKey cand = uni.resourceOf(rid);
                    if (presentCatKeys.contains(cand) || presentCatClasses.contains(qg.classIdOfResource(rid))) {
                        satisfied = true;
                        break;
                    }
                }
                if (!satisfied) {
                    issues.add(
                        new VerificationIssue(
                            CheckStage.recipeMatch,
                            IssueSeverity.error,
                            "MISSING_OR_ILLEGAL_CATALYST",
                            stepIdx,
                            ur.key().shortString(),
                            "Required reusable catalyst pool #" + req.poolId() + " is not satisfied by requiredCatalysts"
                        )
                    );
                }
            }
        }
    }

    private static void verifySteadySteps(
        RecipeUniverse uni,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        Map<StackKey, Double> balance = new LinkedHashMap<>();
        plan.steadyWorldInputRates().forEach((k, v) -> balance.merge(k, v, Double::sum));
        plan.steadyAssumedRates().forEach((k, v) -> balance.merge(k, v, Double::sum));
        for (int i = 0; i < plan.steadySteps().size(); i++) {
            SteadyStateStep ss = plan.steadySteps().get(i);
            UniverseRecipe ur = uni.recipeByKey(ss.recipeKey());
            if (ur == null) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "UNKNOWN_STEADY_RECIPE_KEY",
                        i,
                        ss.recipeKey().shortString(),
                        "Steady step references recipe key absent from RecipeUniverse"
                    )
                );
                continue;
            }
            if (ss.batchesPerSecond() < 0.0 || !Double.isFinite(ss.batchesPerSecond())) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "INVALID_STEADY_RATE",
                        i,
                        ss.recipeKey().shortString(),
                        "Steady batchesPerSecond is invalid: " + ss.batchesPerSecond()
                    )
                );
            }
            ss.outputRatesPerSecond().forEach((k, v) -> balance.merge(k, v, Double::sum));
            ss.inputRatesPerSecond().forEach((k, v) -> balance.merge(k, -v, Double::sum));
        }
        plan.steadyByproductRates().forEach((k, v) -> balance.merge(k, -v, Double::sum));

        double maxErr = 0.0;
        for (SteadyMachineRequirement sm : plan.steadyMachines()) {
            if (sm.ceilingMachinesNeeded() < Math.ceil(sm.exactMachinesNeeded() - 1e-6)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "STEADY_MACHINE_UNDERCOUNT",
                        -1,
                        sm.machine().displayId(),
                        "Ceiling machines " + sm.ceilingMachinesNeeded() + " < exact " + sm.exactMachinesNeeded()
                    )
                );
            }
        }
        for (double v : balance.values()) {
            maxErr = Math.max(maxErr, Math.abs(v));
        }
        acc.steadyMaxResidual = Math.max(acc.steadyMaxResidual, plan.conservationAudit().maxSteadyResidual());
        if (plan.conservationAudit().maxSteadyResidual() > steadyTol) {
            issues.add(
                new VerificationIssue(
                    CheckStage.forwardReplay,
                    IssueSeverity.error,
                    "STEADY_RATE_CONSERVATION_ERROR",
                    -1,
                    null,
                    String.format(
                        Locale.ROOT,
                        "Steady-state residual %.6f exceeds tolerance %.6f",
                        plan.conservationAudit().maxSteadyResidual(),
                        steadyTol
                    )
                )
            );
        }
    }

    // -------------------------------------------------------------------------
    // Stage 2: Stateful forward step-by-step execution replay
    // -------------------------------------------------------------------------

    private static void verifyForwardReplay(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();

        // 2a. Verify owned stock limits & world source legality.
        for (Map.Entry<StackKey, Long> se : plan.ownedStockUsed().entrySet()) {
            long used = se.getValue();
            long owned = belief.ownedStockAmount(se.getKey());
            if (used < 0L || used > owned) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "STOCK_OVERDRAW",
                        -1,
                        se.getKey().displayId(),
                        "Plan consumes " + used + " from owned stock, but belief only owns " + owned
                    )
                );
            }
        }

        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            if (we.getValue() <= 0L) {
                continue;
            }
            StackKey key = we.getKey();
            if (!isLegitimateWorldSource(model, belief, reachability, key)) {
                acc.illegalWorldSources++;
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "ILLEGAL_WORLD_ACQUIRE",
                        -1,
                        key.displayId(),
                        "Plan acquires " + we.getValue() + "x " + key.displayId()
                                + " from world despite it not being an eligible world source"
                    )
                );
            }
        }

        // 2b. Initialize live inventory and ready facility set.
        Map<StackKey, Long> inventory = new LinkedHashMap<>();
        plan.ownedStockUsed().forEach((k, v) -> inventory.merge(k, v, PlanExecutionVerifier::safeAdd));
        plan.worldResourcesAcquired().forEach((k, v) -> inventory.merge(k, v, PlanExecutionVerifier::safeAdd));
        plan.assumedResources().forEach((k, v) -> inventory.merge(k, v, PlanExecutionVerifier::safeAdd));

        // Working-capital cycle seeds backed by unconsumed owned stock are temporarily loaned during
        // replay (just like reusable catalysts) and must be returned in full at the end of the plan.
        Map<StackKey, Long> loanedWorkingSeeds = new LinkedHashMap<>();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                long need = se.getValue();
                if (need <= 0L) {
                    continue;
                }
                StackKey sk = se.getKey();
                long freeStock = Math.max(0L, belief.ownedStockAmount(sk) - plan.ownedStockUsed().getOrDefault(sk, 0L));
                long alreadyLoaned = loanedWorkingSeeds.getOrDefault(sk, 0L);
                long loan = Math.min(freeStock, Math.max(alreadyLoaned, need));
                if (loan > alreadyLoaned) {
                    loanedWorkingSeeds.put(sk, loan);
                }
            }
        }
        loanedWorkingSeeds.forEach((k, v) -> inventory.merge(k, v, PlanExecutionVerifier::safeAdd));

        Set<StackKey> readyFacilities = new HashSet<>();
        IntOpenHashSet readyFacilityClasses = new IntOpenHashSet();
        addReadyFacilitySet(uni, qg, belief.ownedFacilities(), readyFacilities, readyFacilityClasses);
        for (Map.Entry<StackKey, Long> se : belief.ownedStock().entrySet()) {
            if (se.getValue() > 0L) {
                addReadyFacility(uni, qg, se.getKey(), readyFacilities, readyFacilityClasses);
            }
        }
        addReadyFacilitySet(uni, qg, uni.worldTruth().inWorldFacilities(), readyFacilities, readyFacilityClasses);

        Map<StackKey, Long> unplacedNewFacilities = new LinkedHashMap<>();
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            unplacedNewFacilities.merge(fac, 1L, Long::sum);
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                if (sm.newMachinesToBuild() > 0) {
                    unplacedNewFacilities.merge(sm.machine(), (long) sm.newMachinesToBuild(), Long::sum);
                }
            }
        }

        // Index working-capital cycle loops by their earliest step index so cyclic steps fire round-by-round.
        List<TransientStep> steps = plan.transientSteps();
        Map<Integer, MaterializedCycleLoop> loopStartByIdx = new HashMap<>();
        Set<Integer> loopMemberSteps = new HashSet<>();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            int firstIdx = Integer.MAX_VALUE;
            boolean validIndices = !loop.transientStepIndices().isEmpty();
            for (int idx : loop.transientStepIndices()) {
                if (idx < 0 || idx >= steps.size()) {
                    validIndices = false;
                    break;
                }
                loopMemberSteps.add(idx);
                if (idx < firstIdx) {
                    firstIdx = idx;
                }
            }
            if (validIndices && firstIdx < steps.size()) {
                loopStartByIdx.putIfAbsent(firstIdx, loop);
            }
        }

        Set<Integer> executedSteps = new HashSet<>(steps.size() * 2 + 2);
        for (int i = 0; i < steps.size(); i++) {
            if (executedSteps.contains(i)) {
                continue;
            }
            MaterializedCycleLoop loop = loopStartByIdx.get(i);
            if (loop != null) {
                replayCycleLoop(
                    uni,
                    qg,
                    steps,
                    loop,
                    inventory,
                    readyFacilities,
                    readyFacilityClasses,
                    unplacedNewFacilities,
                    executedSteps,
                    issues,
                    acc
                );
                continue;
            }
            if (loopMemberSteps.contains(i)) {
                // Will be executed by its owning cycle loop (or if an earlier loop missed it, execute now).
                continue;
            }
            executeSingleStep(
                uni,
                qg,
                steps.get(i),
                i,
                steps.get(i).batches(),
                inventory,
                readyFacilities,
                readyFacilityClasses,
                unplacedNewFacilities,
                issues,
                acc
            );
            executedSteps.add(i);
        }

        // Execute any loop step whose owning loop wasn't triggered (defensive guard).
        for (int i = 0; i < steps.size(); i++) {
            if (!executedSteps.contains(i)) {
                executeSingleStep(
                    uni,
                    qg,
                    steps.get(i),
                    i,
                    steps.get(i).batches(),
                    inventory,
                    readyFacilities,
                    readyFacilityClasses,
                    unplacedNewFacilities,
                    issues,
                    acc
                );
                executedSteps.add(i);
            }
        }

        // 2c. Deduct final query targets and any remaining unplaced new facilities.
        for (Map.Entry<StackKey, Long> unplaced : unplacedNewFacilities.entrySet()) {
            long need = unplaced.getValue();
            if (need <= 0L) {
                continue;
            }
            long have = inventory.getOrDefault(unplaced.getKey(), 0L);
            if (have < need) {
                long shortfall = need - have;
                acc.maxInventoryUnderflow = Math.max(acc.maxInventoryUnderflow, shortfall);
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "UNBUILT_FACILITY_SHORTFALL",
                        -1,
                        unplaced.getKey().displayId(),
                        "New facility " + unplaced.getKey().displayId() + " required " + need + " but only " + have + " remained"
                    )
                );
            }
            updateInventory(inventory, unplaced.getKey(), -need);
        }

        for (Map.Entry<StackKey, Long> td : query.transientDemands().entrySet()) {
            long need = td.getValue();
            long have = inventory.getOrDefault(td.getKey(), 0L);
            if (have < need) {
                long shortfall = need - have;
                acc.maxInventoryUnderflow = Math.max(acc.maxInventoryUnderflow, shortfall);
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "FINAL_TARGET_SHORTFALL",
                        -1,
                        td.getKey().displayId(),
                        "Target " + td.getKey().displayId() + " demanded " + need + " but forward replay ended with " + have
                    )
                );
            }
            updateInventory(inventory, td.getKey(), -need);
        }

        for (Map.Entry<StackKey, Long> ls : loanedWorkingSeeds.entrySet()) {
            long need = ls.getValue();
            if (need <= 0L) {
                continue;
            }
            long have = inventory.getOrDefault(ls.getKey(), 0L);
            if (have < need) {
                long shortfall = need - have;
                acc.maxInventoryUnderflow = Math.max(acc.maxInventoryUnderflow, shortfall);
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "WORKING_SEED_NOT_RETURNED",
                        -1,
                        ls.getKey().displayId(),
                        "Working-capital seed " + ls.getKey().displayId() + " borrowed " + need
                                + " from owned stock but only " + have + " remained to return"
                    )
                );
            }
            updateInventory(inventory, ls.getKey(), -need);
        }

        // 2d. Remaining inventory must match plan.transientSurplus() exactly.
        Map<StackKey, Long> positiveRemainder = new LinkedHashMap<>();
        for (Map.Entry<StackKey, Long> e : inventory.entrySet()) {
            if (e.getValue() > 0L) {
                positiveRemainder.put(e.getKey(), e.getValue());
            } else if (e.getValue() < 0L) {
                acc.maxInventoryUnderflow = Math.max(acc.maxInventoryUnderflow, -e.getValue());
            }
        }
        Map<StackKey, Long> declaredSurplus = new LinkedHashMap<>();
        for (Map.Entry<StackKey, Long> e : plan.transientSurplus().entrySet()) {
            if (e.getValue() != 0L) {
                declaredSurplus.put(e.getKey(), e.getValue());
            }
        }
        if (!positiveRemainder.equals(declaredSurplus)) {
            issues.add(
                new VerificationIssue(
                    CheckStage.forwardReplay,
                    IssueSeverity.error,
                    "SURPLUS_LEDGER_MISMATCH",
                    -1,
                    null,
                    "Forward replay residual " + formatStackMap(positiveRemainder)
                            + " does not match declared transientSurplus " + formatStackMap(declaredSurplus)
                )
            );
        }
    }

    private static void replayCycleLoop(
        RecipeUniverse uni,
        QuotientGraph qg,
        List<TransientStep> steps,
        MaterializedCycleLoop loop,
        Map<StackKey, Long> inventory,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses,
        Map<StackKey, Long> unplacedNewFacilities,
        Set<Integer> executedSteps,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        List<Integer> idxs = loop.transientStepIndices();
        Map<Integer, Long> remBatches = new LinkedHashMap<>();
        for (int idx : idxs) {
            remBatches.put(idx, steps.get(idx).batches());
            executedSteps.add(idx);
        }

        // First ensure machines & catalysts for every step in the loop are ready before firing.
        for (int idx : idxs) {
            ensureStepFacilitiesReady(
                uni,
                qg,
                steps.get(idx),
                idx,
                inventory,
                readyFacilities,
                readyFacilityClasses,
                unplacedNewFacilities,
                issues,
                acc
            );
        }

        int rounds = 0;
        while (rounds++ < maxCycleReplayRounds) {
            boolean anyRemaining = false;
            boolean anyProgress = false;
            Map<StackKey, Long> beforeRound = new HashMap<>(inventory);
            Map<Integer, Long> firedInRound = new LinkedHashMap<>();
            Map<StackKey, Long> roundIn = new HashMap<>(8);
            for (int idx : idxs) {
                long rem = remBatches.getOrDefault(idx, 0L);
                if (rem <= 0L) {
                    continue;
                }
                anyRemaining = true;
                TransientStep step = steps.get(idx);
                long maxFire = computeMaxFireableBatches(step, rem, inventory);
                if (maxFire > 0L) {
                    for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
                        roundIn.merge(ie.getKey(), scaleExact(ie.getValue(), maxFire, step.batches()), PlanExecutionVerifier::safeAdd);
                    }
                    applyScaledStepDelta(step, maxFire, inventory);
                    remBatches.put(idx, rem - maxFire);
                    firedInRound.put(idx, maxFire);
                    anyProgress = true;
                }
            }
            if (!anyRemaining) {
                return;
            }
            if (!anyProgress) {
                // Loop stalled: apply remaining batches so downstream steps still see net balance, and report error.
                StringBuilder stalled = new StringBuilder();
                for (Map.Entry<Integer, Long> re : remBatches.entrySet()) {
                    if (re.getValue() > 0L) {
                        if (!stalled.isEmpty()) {
                            stalled.append(", ");
                        }
                        TransientStep s = steps.get(re.getKey());
                        stalled.append(s.recipeKey().shortString()).append(" rem=").append(re.getValue());
                        applyScaledStepDelta(s, re.getValue(), inventory);
                    }
                }
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "CYCLE_STALLED_MISSING_SEED",
                        idxs.getFirst(),
                        steps.get(idxs.getFirst()).recipeKey().shortString(),
                        "Working-capital cycle stalled without sufficient seed/input inventory: " + stalled
                    )
                );
                return;
            }
            // Exact O(1) integer fast-forward for identical repeating rounds (e.g. 132k bucket reuses).
            long extra = Long.MAX_VALUE;
            for (Map.Entry<Integer, Long> fe : firedInRound.entrySet()) {
                extra = Math.min(extra, remBatches.getOrDefault(fe.getKey(), 0L) / fe.getValue());
            }
            if (!firedInRound.isEmpty() && extra > 0L && extra < Long.MAX_VALUE) {
                Set<StackKey> touched = new HashSet<>(beforeRound.keySet());
                touched.addAll(inventory.keySet());
                for (StackKey tk : touched) {
                    long delta = inventory.getOrDefault(tk, 0L) - beforeRound.getOrDefault(tk, 0L);
                    if (delta < 0L) {
                        long availAfter = inventory.getOrDefault(tk, 0L);
                        long needOne = roundIn.getOrDefault(tk, 0L);
                        extra = Math.min(extra, Math.max(0L, (availAfter - needOne) / (-delta)));
                    }
                }
                if (extra > 0L) {
                    for (Map.Entry<Integer, Long> fe : firedInRound.entrySet()) {
                        remBatches.put(fe.getKey(), remBatches.getOrDefault(fe.getKey(), 0L) - fe.getValue() * extra);
                    }
                    for (StackKey tk : touched) {
                        long delta = inventory.getOrDefault(tk, 0L) - beforeRound.getOrDefault(tk, 0L);
                        if (delta != 0L) {
                            updateInventory(inventory, tk, safeMul(delta, extra));
                        }
                    }
                }
            }
        }
    }

    private static long computeMaxFireableBatches(TransientStep step, long maxAllowed, Map<StackKey, Long> inventory) {
        long totalBatches = step.batches();
        long fireable = maxAllowed;
        for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
            long totalIn = ie.getValue();
            if (totalIn <= 0L) {
                continue;
            }
            long perBatch = Math.max(1L, totalIn / totalBatches);
            long have = Math.max(0L, inventory.getOrDefault(ie.getKey(), 0L));
            fireable = Math.min(fireable, have / perBatch);
            if (fireable <= 0L) {
                return 0L;
            }
        }
        return fireable;
    }

    private static void applyScaledStepDelta(TransientStep step, long fireBatches, Map<StackKey, Long> inventory) {
        long totalBatches = step.batches();
        for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
            long delta = scaleExact(ie.getValue(), fireBatches, totalBatches);
            updateInventory(inventory, ie.getKey(), -delta);
        }
        for (Map.Entry<StackKey, Long> oe : step.outputs().entrySet()) {
            long delta = scaleExact(oe.getValue(), fireBatches, totalBatches);
            updateInventory(inventory, oe.getKey(), delta);
        }
    }

    private static void executeSingleStep(
        RecipeUniverse uni,
        QuotientGraph qg,
        TransientStep step,
        int stepIdx,
        long batches,
        Map<StackKey, Long> inventory,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses,
        Map<StackKey, Long> unplacedNewFacilities,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        ensureStepFacilitiesReady(
            uni,
            qg,
            step,
            stepIdx,
            inventory,
            readyFacilities,
            readyFacilityClasses,
            unplacedNewFacilities,
            issues,
            acc
        );

        for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
            long need = scaleExact(ie.getValue(), batches, step.batches());
            long have = inventory.getOrDefault(ie.getKey(), 0L);
            if (have < need) {
                long underflow = need - have;
                acc.maxInventoryUnderflow = Math.max(acc.maxInventoryUnderflow, underflow);
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "INVENTORY_UNDERFLOW",
                        stepIdx,
                        step.recipeKey().shortString(),
                        "Step needs " + need + "x " + ie.getKey().displayId()
                                + " before execution, but only " + have + " available (underflow=" + underflow + ")"
                    )
                );
            }
            updateInventory(inventory, ie.getKey(), -need);
        }
        for (Map.Entry<StackKey, Long> oe : step.outputs().entrySet()) {
            long prod = scaleExact(oe.getValue(), batches, step.batches());
            updateInventory(inventory, oe.getKey(), prod);
        }
    }

    private static void ensureStepFacilitiesReady(
        RecipeUniverse uni,
        QuotientGraph qg,
        TransientStep step,
        int stepIdx,
        Map<StackKey, Long> inventory,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses,
        Map<StackKey, Long> unplacedNewFacilities,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        StackKey reqMach = step.requiredMachine();
        if (reqMach != null
                && !tryAcquireReadyFacility(
                    uni,
                    qg,
                    reqMach,
                    inventory,
                    readyFacilities,
                    readyFacilityClasses,
                    unplacedNewFacilities
                )) {
            acc.unreadyFacilitySteps++;
            issues.add(
                new VerificationIssue(
                    CheckStage.forwardReplay,
                    IssueSeverity.error,
                    "FACILITY_NOT_READY_BEFORE_USE",
                    stepIdx,
                    reqMach.displayId(),
                    "Step " + step.recipeKey().shortString() + " requires machine " + reqMach.displayId()
                            + " before it is owned or crafted"
                )
            );
        }
        for (StackKey cat : step.requiredCatalysts()) {
            if (!tryAcquireReadyFacility(
                uni,
                qg,
                cat,
                inventory,
                readyFacilities,
                readyFacilityClasses,
                unplacedNewFacilities
            )) {
                acc.unreadyFacilitySteps++;
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "CATALYST_NOT_READY_BEFORE_USE",
                        stepIdx,
                        cat.displayId(),
                        "Step " + step.recipeKey().shortString() + " requires catalyst " + cat.displayId()
                                + " before it is owned or crafted"
                    )
                );
            }
        }
    }

    private static boolean tryAcquireReadyFacility(
        RecipeUniverse uni,
        QuotientGraph qg,
        StackKey fac,
        Map<StackKey, Long> inventory,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses,
        Map<StackKey, Long> unplacedNewFacilities
    ) {
        if (readyFacilities.contains(fac)) {
            return true;
        }
        int rid = uni.resourceIdOf(fac);
        int cid = rid >= 0 ? qg.classIdOfResource(rid) : -1;
        if (cid >= 0 && readyFacilityClasses.contains(cid)) {
            return true;
        }
        long unplaced = unplacedNewFacilities.getOrDefault(fac, 0L);
        long inInv = inventory.getOrDefault(fac, 0L);
        if (unplaced > 0L && inInv > 0L) {
            updateInventory(inventory, fac, -1L);
            if (unplaced == 1L) {
                unplacedNewFacilities.remove(fac);
            } else {
                unplacedNewFacilities.put(fac, unplaced - 1L);
            }
            addReadyFacility(uni, qg, fac, readyFacilities, readyFacilityClasses);
            return true;
        }
        // Check quotient-class sibling in unplacedNewFacilities & inventory.
        if (cid >= 0) {
            for (int memRid : qg.classOf(cid).memberResourceIdsUnsafe()) {
                StackKey sib = uni.resourceOf(memRid);
                long sibUnplaced = unplacedNewFacilities.getOrDefault(sib, 0L);
                long sibInv = inventory.getOrDefault(sib, 0L);
                if (sibUnplaced > 0L && sibInv > 0L) {
                    updateInventory(inventory, sib, -1L);
                    if (sibUnplaced == 1L) {
                        unplacedNewFacilities.remove(sib);
                    } else {
                        unplacedNewFacilities.put(sib, sibUnplaced - 1L);
                    }
                    addReadyFacility(uni, qg, sib, readyFacilities, readyFacilityClasses);
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLegitimateWorldSource(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        StackKey key
    ) {
        if (belief.bannedResources().contains(key) || belief.blockedWorldSources().contains(key)) {
            return false;
        }
        if (belief.confirmedWorldSources().contains(key) || belief.isBaseSupply(key)) {
            return true;
        }
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        int rid = uni.resourceIdOf(key);
        if (rid < 0) {
            return false;
        }
        int cid = qg.classIdOfResource(rid);
        if (reachability != null) {
            return reachability.isWorldSource(cid) && !reachability.isClassBanned(cid);
        }
        WorldTruthSnapshot wt = uni.worldTruth();
        if (wt.worldSources().containsKey(key) || model.creationValues().isRootClass(cid)) {
            return true;
        }
        return qg.producersOfClass(cid).length == 0;
    }

    // -------------------------------------------------------------------------
    // Stage 3: Reverse demand closure & batch minimality check
    // -------------------------------------------------------------------------

    private static void verifyReverseTrace(
        AnalyzedProductionModel model,
        ProductionQuery query,
        @Nullable SolvedFlowResult flow,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        List<TransientStep> steps = plan.transientSteps();
        if (steps.isEmpty()) {
            return;
        }

        // Build reverse closure starting from query demands + steady-coupled new machines.
        Set<StackKey> neededKeys = new HashSet<>(query.transientDemands().keySet());
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                if (sm.newMachinesToBuild() > 0) {
                    neededKeys.add(sm.machine());
                }
            }
        }

        // Index cycle loop membership so any active loop pulls in all loop steps & their working seeds.
        Map<Integer, MaterializedCycleLoop> loopByStep = new HashMap<>();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            for (int idx : loop.transientStepIndices()) {
                loopByStep.put(idx, loop);
            }
        }

        boolean[] active = new boolean[steps.size()];
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = steps.size() - 1; i >= 0; i--) {
                if (active[i]) {
                    continue;
                }
                TransientStep s = steps.get(i);
                boolean needed = false;
                for (StackKey out : s.outputs().keySet()) {
                    if (neededKeys.contains(out)) {
                        needed = true;
                        break;
                    }
                }
                if (!needed) {
                    continue;
                }
                active[i] = true;
                changed = true;
                markStepDependenciesNeeded(s, neededKeys);
                MaterializedCycleLoop loop = loopByStep.get(i);
                if (loop != null) {
                    neededKeys.addAll(loop.workingSeedAmounts().keySet());
                    for (int lIdx : loop.transientStepIndices()) {
                        if (lIdx >= 0 && lIdx < steps.size() && !active[lIdx]) {
                            active[lIdx] = true;
                            markStepDependenciesNeeded(steps.get(lIdx), neededKeys);
                        }
                    }
                }
            }
        }

        // 3a. Flag reverse-unreachable dead steps.
        for (int i = 0; i < steps.size(); i++) {
            if (!active[i]) {
                acc.deadSteps++;
                issues.add(
                    new VerificationIssue(
                        CheckStage.reverseTrace,
                        IssueSeverity.error,
                        "REVERSE_DEAD_STEP",
                        i,
                        steps.get(i).recipeKey().shortString(),
                        "Outputs " + formatStackMap(steps.get(i).outputs())
                                + " never reach any target demand or active facility"
                    )
                );
            }
        }

        // 3b. Flag built facilities never referenced by any active step (and not a direct query target).
        Set<StackKey> usedFacilities = new HashSet<>(query.transientDemands().keySet());
        for (int i = 0; i < steps.size(); i++) {
            if (!active[i]) {
                continue;
            }
            TransientStep s = steps.get(i);
            if (s.requiredMachine() != null) {
                usedFacilities.add(s.requiredMachine());
            }
            usedFacilities.addAll(s.requiredCatalysts());
        }
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            if (!usedFacilities.contains(fac)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.reverseTrace,
                        IssueSeverity.error,
                        "UNUSED_BUILT_FACILITY",
                        -1,
                        fac.displayId(),
                        "Facility " + fac.displayId() + " is listed in newFacilitiesToBuild but unused by active steps"
                    )
                );
            }
        }

        // 3c. Backward batch minimality check: can any active non-loop step reduce batches by >= 1 without shortfall?
        Map<StackKey, Long> totalSupply = new HashMap<>();
        plan.ownedStockUsed().forEach((k, v) -> totalSupply.merge(k, v, PlanExecutionVerifier::safeAdd));
        plan.worldResourcesAcquired().forEach((k, v) -> totalSupply.merge(k, v, PlanExecutionVerifier::safeAdd));
        plan.assumedResources().forEach((k, v) -> totalSupply.merge(k, v, PlanExecutionVerifier::safeAdd));
        Map<StackKey, Long> totalDemand = new HashMap<>(query.transientDemands());
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            totalDemand.merge(fac, 1L, PlanExecutionVerifier::safeAdd);
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                if (sm.newMachinesToBuild() > 0) {
                    totalDemand.merge(sm.machine(), (long) sm.newMachinesToBuild(), PlanExecutionVerifier::safeAdd);
                }
            }
        }
        for (int i = 0; i < steps.size(); i++) {
            TransientStep s = steps.get(i);
            s.outputs().forEach((k, v) -> totalSupply.merge(k, v, PlanExecutionVerifier::safeAdd));
            s.inputs().forEach((k, v) -> totalDemand.merge(k, v, PlanExecutionVerifier::safeAdd));
        }

        Map<StackKey, Long> cycleSeedReserve = new HashMap<>();
        Map<StackKey, Long> netReserve = new HashMap<>();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                cycleSeedReserve.merge(se.getKey(), se.getValue(), Math::max);
                netReserve.merge(se.getKey(), se.getValue(), Math::max);
            }
        }
        // Track strictly external (non-loop) supply for every working-capital seed so an amplifying
        // cycle's own post-start output never makes its external bootstrap producer look over-batched.
        Map<StackKey, Long> externalSeedSupply = new HashMap<>();
        if (!cycleSeedReserve.isEmpty()) {
            for (StackKey sk : cycleSeedReserve.keySet()) {
                long ext = safeAdd(
                    plan.ownedStockUsed().getOrDefault(sk, 0L),
                    safeAdd(
                        plan.worldResourcesAcquired().getOrDefault(sk, 0L),
                        plan.assumedResources().getOrDefault(sk, 0L)
                    )
                );
                externalSeedSupply.put(sk, ext);
            }
            for (int i = 0; i < steps.size(); i++) {
                if (loopByStep.containsKey(i)) {
                    continue;
                }
                for (Map.Entry<StackKey, Long> oe : steps.get(i).outputs().entrySet()) {
                    if (cycleSeedReserve.containsKey(oe.getKey())) {
                        externalSeedSupply.merge(oe.getKey(), oe.getValue(), PlanExecutionVerifier::safeAdd);
                    }
                }
            }
        }
        // Post-machine byproduct outputs excluded by causal-cycle cuts cannot justify trimming
        // an upstream producer that must supply the item before the machine exists.
        if (flow != null && !flow.excludedByproductOutputs().isEmpty()) {
            RecipeUniverse uniRev = model.universe();
            QuotientGraph qgRev = model.quotientGraph();
            Map<CompiledRecipeKey, IntOpenHashSet> excludedByKey = new HashMap<>(flow.excludedByproductOutputs().size() * 2 + 2);
            for (long pair : flow.excludedByproductOutputs()) {
                int qrid = (int) (pair >>> 32);
                int oc = (int) pair;
                if (qrid >= 0 && qrid < qgRev.recipeCount()) {
                    for (QuotientBranch br : qgRev.recipeOf(qrid).branches()) {
                        excludedByKey.computeIfAbsent(br.key(), k -> new IntOpenHashSet(2)).add(oc);
                    }
                }
            }
            for (TransientStep s : steps) {
                IntOpenHashSet exCls = excludedByKey.get(s.recipeKey());
                if (exCls == null) {
                    continue;
                }
                for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                    int rid = uniRev.resourceIdOf(oe.getKey());
                    if (rid >= 0 && exCls.contains(qgRev.classIdOfResource(rid))) {
                        netReserve.merge(oe.getKey(), oe.getValue(), PlanExecutionVerifier::safeAdd);
                    }
                }
            }
        }
        for (int i = 0; i < steps.size(); i++) {
            if (!active[i] || loopByStep.containsKey(i)) {
                continue;
            }
            TransientStep s = steps.get(i);
            if (s.batches() <= 1L || s.outputs().isEmpty()) {
                continue;
            }
            long reducible = s.batches() - 1L;
            for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                long perBatch = oe.getValue() / s.batches();
                if (perBatch <= 0L) {
                    reducible = 0L;
                    break;
                }
                long reserve = netReserve.getOrDefault(oe.getKey(), 0L);
                long excess = totalSupply.getOrDefault(oe.getKey(), 0L) - totalDemand.getOrDefault(oe.getKey(), 0L) - reserve;
                long cycleSeed = cycleSeedReserve.getOrDefault(oe.getKey(), 0L);
                if (cycleSeed > 0L) {
                    long extExcess = externalSeedSupply.getOrDefault(oe.getKey(), 0L) - cycleSeed;
                    excess = Math.min(excess, extExcess);
                }
                if (excess < perBatch) {
                    reducible = 0L;
                    break;
                }
                reducible = Math.min(reducible, excess / perBatch);
            }
            if (reducible > 0L) {
                acc.reducibleBatchSteps++;
                boolean severe = reducible >= 2L && ((double) reducible / (double) s.batches()) > 0.25;
                issues.add(
                    new VerificationIssue(
                        CheckStage.reverseTrace,
                        severe ? IssueSeverity.error : IssueSeverity.warn,
                        "OVER_BATCHED_STEP",
                        i,
                        s.recipeKey().shortString(),
                        "Step runs " + s.batches() + " batches, but at least " + reducible
                                + " batch(es) can be removed with zero downstream shortfall"
                    )
                );
            }
        }

        // 3d. Detect zero-net intra-class conversion cycles (same class packed & unpacked back to zero net change).
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        Map<Integer, Map<StackKey, Long>> convNetByClass = new HashMap<>();
        Map<Integer, Integer> convCountByClass = new HashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            TransientStep s = steps.get(i);
            if (!s.internalQuotientConversion() || s.outputs().isEmpty()) {
                continue;
            }
            StackKey outK = s.outputs().keySet().iterator().next();
            int rid = uni.resourceIdOf(outK);
            if (rid < 0) {
                continue;
            }
            int cid = qg.classIdOfResource(rid);
            convCountByClass.merge(cid, 1, Integer::sum);
            Map<StackKey, Long> net = convNetByClass.computeIfAbsent(cid, k -> new LinkedHashMap<>());
            s.inputs().forEach((k, v) -> net.merge(k, -v, Long::sum));
            s.outputs().forEach((k, v) -> net.merge(k, v, Long::sum));
        }
        for (Map.Entry<Integer, Integer> ce : convCountByClass.entrySet()) {
            if (ce.getValue() < 2) {
                continue;
            }
            Map<StackKey, Long> net = convNetByClass.get(ce.getKey());
            boolean allZero = net != null && net.values().stream().allMatch(v -> v == 0L);
            if (allZero) {
                StackKey canon = uni.resourceOf(qg.classOf(ce.getKey()).canonicalResourceId());
                issues.add(
                    new VerificationIssue(
                        CheckStage.reverseTrace,
                        IssueSeverity.warn,
                        "ZERO_NET_CONVERSION_CHAIN",
                        -1,
                        canon.displayId(),
                        ce.getValue() + " internal conversion steps in class " + canon.displayId() + " cancel to zero net change"
                    )
                );
            }
        }
    }

    private static void markStepDependenciesNeeded(TransientStep s, Set<StackKey> neededKeys) {
        neededKeys.addAll(s.inputs().keySet());
        if (s.requiredMachine() != null) {
            neededKeys.add(s.requiredMachine());
        }
        neededKeys.addAll(s.requiredCatalysts());
    }

    // -------------------------------------------------------------------------
    // Stage 4: Quotient-space equivalence between SolvedFlowResult and materialized plan
    // -------------------------------------------------------------------------

    private static void verifySolverEquivalence(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        SolvedFlowResult flow,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();

        // Map active LP BranchKeys by CompiledRecipeKey for O(|flow|) lookup.
        Map<CompiledRecipeKey, Double> lpBatchesByKey = new LinkedHashMap<>();
        for (Map.Entry<BranchKey, Double> e : flow.transientBranchBatches().entrySet()) {
            BranchKey bk = e.getKey();
            QuotientRecipe qr = qg.recipeOf(bk.quotientRecipeId());
            if (bk.branchIndex() >= 0 && bk.branchIndex() < qr.branches().size()) {
                QuotientBranch br = qr.branches().get(bk.branchIndex());
                lpBatchesByKey.merge(br.key(), e.getValue(), Double::sum);
            }
        }

        // 4a. Compare materialized integer batches vs LP continuous batches, propagating the
        //     inevitable discrete ceil(LP) cascade along the active DAG so unavoidable small-batch
        //     multi-output steps (e.g. 0.25 batch of a 4-output craft -> 4x upstream, or 0.05 batch
        //     of a 1000 mB dissolution -> 20x) are distinguished from real materializer inflation
        //     or gross fractional-LP bulk blowups (>25x single-step jump with large physical waste).
        List<TransientStep> steps = plan.transientSteps();
        Map<CompiledRecipeKey, Long> planBatchesByKey = new LinkedHashMap<>();
        for (TransientStep step : steps) {
            if (!step.internalQuotientConversion()) {
                planBatchesByKey.merge(step.recipeKey(), step.batches(), PlanExecutionVerifier::safeAdd);
            }
        }

        // Propagate discrete ceiling expectations bottom-up across the active plan DAG.
        // Any single step whose LP batch is tiny (< 0.04, i.e. >25x ceil jump) AND outputs > 64
        // normalized units is NOT excused as normal discrete rounding, so gross fractional-LP
        // bulk arbitrage (e.g. 0.0006 batches of a 6561x compressed recipe) still trips Stage 4!
        int stepCount = steps.size();
        double[] expStepBatches = new double[stepCount];
        boolean[] excusedStep = new boolean[stepCount];
        for (int i = 0; i < stepCount; i++) {
            TransientStep s = steps.get(i);
            if (s.internalQuotientConversion()) {
                expStepBatches[i] = (double) s.batches();
                excusedStep[i] = true;
                continue;
            }
            double lpB = lpBatchesByKey.getOrDefault(s.recipeKey(), 0.0);
            if (lpB <= 1e-12) {
                expStepBatches[i] = 0.0;
                continue;
            }
            double ceilLp = Math.max(1.0, Math.ceil(lpB - 1e-6));
            double singleOutNorm = 0.0;
            for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                long perB = Math.max(1L, oe.getValue() / Math.max(1L, s.batches()));
                singleOutNorm += TargetReferenceProfile.normalizedQuantity(oe.getKey(), perB);
            }
            boolean grossFractionalBulk = lpB < 0.04 && singleOutNorm > 64.0;
            expStepBatches[i] = grossFractionalBulk ? Math.max(lpB * 25.0, 1.0) : ceilLp;
            excusedStep[i] = !grossFractionalBulk;
        }
        // Bottom-up propagation of discrete input needs through active non-conversion producers.
        Map<StackKey, Double> baseExternalDemand = new LinkedHashMap<>();
        for (Map.Entry<StackKey, Long> td : query.transientDemands().entrySet()) {
            baseExternalDemand.merge(td.getKey(), (double) td.getValue(), Double::sum);
        }
        for (StackKey fk : plan.newFacilitiesToBuild()) {
            baseExternalDemand.merge(fk, 1.0, Double::sum);
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                if (sm.newMachinesToBuild() > 0) {
                    baseExternalDemand.merge(sm.machine(), (double) sm.newMachinesToBuild(), Double::sum);
                }
            }
        }
        for (int pass = 0; pass < 8; pass++) {
            boolean anyRaised = false;
            Map<StackKey, Double> expNeed = new LinkedHashMap<>(baseExternalDemand);
            Map<StackKey, Double> expSup = new LinkedHashMap<>();
            plan.ownedStockUsed().forEach((k, v) -> expSup.merge(k, (double) v, Double::sum));
            plan.assumedResources().forEach((k, v) -> expSup.merge(k, (double) v, Double::sum));
            for (int i = 0; i < stepCount; i++) {
                TransientStep s = steps.get(i);
                double eb = expStepBatches[i];
                if (eb <= 0.0) {
                    continue;
                }
                double scaleF = eb / (double) Math.max(1L, s.batches());
                for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                    expNeed.merge(ie.getKey(), ie.getValue() * scaleF, Double::sum);
                }
                for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                    expSup.merge(oe.getKey(), oe.getValue() * scaleF, Double::sum);
                }
            }
            for (int i = stepCount - 1; i >= 0; i--) {
                if (!excusedStep[i]) {
                    continue;
                }
                TransientStep s = steps.get(i);
                if (s.internalQuotientConversion() || s.outputs().isEmpty()) {
                    continue;
                }
                double lpB = lpBatchesByKey.getOrDefault(s.recipeKey(), 0.0);
                if (lpB <= 1e-12) {
                    continue;
                }
                double neededHere = expStepBatches[i];
                for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                    StackKey ok = oe.getKey();
                    double shortfall = expNeed.getOrDefault(ok, 0.0) - expSup.getOrDefault(ok, 0.0);
                    if (shortfall <= 1e-6) {
                        continue;
                    }
                    int rid = uni.resourceIdOf(ok);
                    int cid = rid >= 0 ? qg.classIdOfResource(rid) : -1;
                    double lpW = cid >= 0 ? flow.transientWorldAcquired().getOrDefault(cid, 0.0) : 0.0;
                    // Only propagate crafting expansion when this item isn't purely LP world-acquired.
                    if (lpW > 1e-6 && lpB < 1e-6) {
                        continue;
                    }
                    double perBOut = (double) oe.getValue() / (double) Math.max(1L, s.batches());
                    if (perBOut <= 1e-9) {
                        continue;
                    }
                    double addB = Math.ceil(shortfall / perBOut - 1e-6);
                    // Cap single-pass propagation by actual materialized batches so we never invent excess.
                    double candB = Math.min((double) s.batches(), expStepBatches[i] + addB);
                    if (candB > neededHere + 1e-6) {
                        neededHere = candB;
                    }
                }
                if (neededHere > expStepBatches[i] + 1e-6) {
                    double deltaF = (neededHere - expStepBatches[i]) / (double) Math.max(1L, s.batches());
                    for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                        expSup.merge(oe.getKey(), oe.getValue() * deltaF, Double::sum);
                    }
                    expStepBatches[i] = neededHere;
                    anyRaised = true;
                }
            }
            if (!anyRaised) {
                break;
            }
        }

        Map<CompiledRecipeKey, Double> expBatchesByKey = new LinkedHashMap<>();
        for (int i = 0; i < stepCount; i++) {
            TransientStep s = steps.get(i);
            if (!s.internalQuotientConversion()) {
                expBatchesByKey.merge(s.recipeKey(), expStepBatches[i], Double::sum);
            }
        }

        for (Map.Entry<CompiledRecipeKey, Long> pe : planBatchesByKey.entrySet()) {
            CompiledRecipeKey key = pe.getKey();
            long intB = pe.getValue();
            double lpB = lpBatchesByKey.getOrDefault(key, 0.0);
            if (lpB <= 1e-12) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.solverEquivalence,
                        IssueSeverity.error,
                        "PHANTOM_MATERIALIZED_BRANCH",
                        -1,
                        key.shortString(),
                        "Materialized plan executes " + intB + " batches of " + key.shortString()
                                + " which had 0 flow in SolvedFlowResult"
                    )
                );
                continue;
            }
            double ceilLp = Math.max(1.0, Math.ceil(lpB - 1e-6));
            double ratio = (double) intB / ceilLp;
            if (ratio > acc.maxBatchDriftRatio) {
                acc.maxBatchDriftRatio = ratio;
            }
            double expB = Math.max(ceilLp, expBatchesByKey.getOrDefault(key, ceilLp));
            // Allow bounded slack over the propagated discrete-ceiling expectation, while still
            // flagging unexcused gross fractional-LP blowups or materializer over-batching.
            long upperAllowed = Math.max((long) Math.ceil(expB * 1.5) + 4L, (long) Math.ceil(expB) + 16L);
            if (intB > upperAllowed) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.solverEquivalence,
                        IssueSeverity.error,
                        "SOLVER_TO_PLAN_BATCH_DRIFT",
                        -1,
                        key.shortString(),
                        String.format(
                            Locale.ROOT,
                            "Materialized batches=%d vs LP=%.3f (%.1fx ceil(LP), discreteExpected=%.1f)",
                            intB,
                            lpB,
                            ratio,
                            expB
                        )
                    )
                );
            }
        }

        // 4b. Check macroLatticeScale alignment against canonicalResourceId for all classes touched by LP/plan.
        if (reachability != null) {
            IntOpenHashSet touchedClasses = new IntOpenHashSet();
            touchedClasses.addAll(flow.transientWorldAcquired().keySet());
            touchedClasses.addAll(flow.transientSurplus().keySet());
            touchedClasses.addAll(flow.builtFacilityClasses());
            for (StackKey k : plan.worldResourcesAcquired().keySet()) {
                int rid = uni.resourceIdOf(k);
                if (rid >= 0) {
                    touchedClasses.add(qg.classIdOfResource(rid));
                }
            }
            var cIt = touchedClasses.iterator();
            while (cIt.hasNext()) {
                int cid = cIt.nextInt();
                QuotientClass qc = qg.classOf(cid);
                if (qc.memberCount() <= 1) {
                    continue;
                }
                long canonMult = qg.latticeMultiplierOfResource(qc.canonicalResourceId());
                double expectedScale = Math.max(1.0, (double) canonMult * qc.unitDivisor());
                double actualScale = reachability.macroLatticeScale(cid);
                if (Math.abs(actualScale - expectedScale) > 1e-6) {
                    acc.macroScaleMismatchCount++;
                    StackKey canonKey = uni.resourceOf(qc.canonicalResourceId());
                    issues.add(
                        new VerificationIssue(
                            CheckStage.solverEquivalence,
                            IssueSeverity.error,
                            "MACRO_SCALE_CANONICAL_MISMATCH",
                            -1,
                            canonKey.displayId(),
                            String.format(
                                Locale.ROOT,
                                "QuotientClass %s uses macroLatticeScale=%.1f instead of canonical scale=%.1f (%.1fx skew)",
                                canonKey.displayId(),
                                actualScale,
                                expectedScale,
                                actualScale / expectedScale
                            )
                        )
                    );
                }
            }
        }

        // 4c. Compare built facility classes between SolvedFlowResult and MaterializedProductionPlan.
        IntOpenHashSet planBuiltFacClasses = new IntOpenHashSet();
        for (StackKey fk : plan.newFacilitiesToBuild()) {
            int rid = uni.resourceIdOf(fk);
            if (rid >= 0) {
                planBuiltFacClasses.add(qg.classIdOfResource(rid));
            }
        }
        IntOpenHashSet coupledFacClasses = new IntOpenHashSet();
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                if (sm.newMachinesToBuild() > 0) {
                    int rid = uni.resourceIdOf(sm.machine());
                    if (rid >= 0) {
                        coupledFacClasses.add(qg.classIdOfResource(rid));
                    }
                }
            }
        }
        for (int fc : planBuiltFacClasses) {
            if (!flow.builtFacilityClasses().contains(fc)) {
                StackKey fk = uni.resourceOf(qg.classOf(fc).canonicalResourceId());
                issues.add(
                    new VerificationIssue(
                        CheckStage.solverEquivalence,
                        IssueSeverity.error,
                        "UNSOLVED_FACILITY_BUILT",
                        -1,
                        fk.displayId(),
                        "Materialized plan builds facility " + fk.displayId() + " not activated in SolvedFlowResult"
                    )
                );
            }
        }
        // Check if LP built a facility that active materialized steps still require, yet plan omitted it.
        IntOpenHashSet planUsedFacClasses = new IntOpenHashSet();
        for (TransientStep s : plan.transientSteps()) {
            if (s.requiredMachine() != null) {
                int rid = uni.resourceIdOf(s.requiredMachine());
                if (rid >= 0) {
                    planUsedFacClasses.add(qg.classIdOfResource(rid));
                }
            }
            for (StackKey cat : s.requiredCatalysts()) {
                int rid = uni.resourceIdOf(cat);
                if (rid >= 0) {
                    planUsedFacClasses.add(qg.classIdOfResource(rid));
                }
            }
        }
        for (int fc : flow.builtFacilityClasses()) {
            if (!planUsedFacClasses.contains(fc) || coupledFacClasses.contains(fc)) {
                continue;
            }
            StackKey fk = uni.resourceOf(qg.classOf(fc).canonicalResourceId());
            boolean owned = belief.ownedFacilityCount(fk) > 0
                    || belief.ownedStockAmount(fk) > 0L
                    || uni.worldTruth().inWorldFacilities().contains(fk);
            if (!owned && !planBuiltFacClasses.contains(fc)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.solverEquivalence,
                        IssueSeverity.error,
                        "DROPPED_SOLVED_FACILITY",
                        -1,
                        fk.displayId(),
                        "LP activated facility " + fk.displayId() + " used by active steps, but newFacilitiesToBuild omitted it"
                    )
                );
            }
        }

        // 4d. Compare quotient-class world acquisition totals (using canonical multiplier as ground truth).
        Int2LongOpenHashMap planWorldLat = new Int2LongOpenHashMap();
        for (Map.Entry<StackKey, Long> we : plan.worldResourcesAcquired().entrySet()) {
            int rid = uni.resourceIdOf(we.getKey());
            if (rid >= 0 && we.getValue() > 0L) {
                int cid = qg.classIdOfResource(rid);
                planWorldLat.addTo(cid, safeMul(we.getValue(), qg.latticeMultiplierOfResource(rid)));
            }
        }
        Int2DoubleOpenHashMap lpWorldCanonLat = new Int2DoubleOpenHashMap();
        for (Map.Entry<Integer, Double> we : flow.transientWorldAcquired().entrySet()) {
            if (we.getValue() > 1e-6) {
                int cid = we.getKey();
                QuotientClass qc = qg.classOf(cid);
                double canonScale = Math.max(1.0, (double) qg.latticeMultiplierOfResource(qc.canonicalResourceId()) * qc.unitDivisor());
                lpWorldCanonLat.put(cid, we.getValue() * canonScale);
            }
        }

        // Compute discrete-expected world acquisition per quotient class from propagated expStepBatches.
        Int2DoubleOpenHashMap expWorldNeedLat = new Int2DoubleOpenHashMap();
        for (Map.Entry<StackKey, Double> bd : baseExternalDemand.entrySet()) {
            int rid = uni.resourceIdOf(bd.getKey());
            if (rid >= 0) {
                expWorldNeedLat.addTo(qg.classIdOfResource(rid), bd.getValue() * qg.latticeMultiplierOfResource(rid));
            }
        }
        plan.ownedStockUsed().forEach((k, v) -> {
            int rid = uni.resourceIdOf(k);
            if (rid >= 0 && v > 0L) {
                expWorldNeedLat.addTo(qg.classIdOfResource(rid), -(double) v * qg.latticeMultiplierOfResource(rid));
            }
        });
        plan.assumedResources().forEach((k, v) -> {
            int rid = uni.resourceIdOf(k);
            if (rid >= 0 && v > 0L) {
                expWorldNeedLat.addTo(qg.classIdOfResource(rid), -(double) v * qg.latticeMultiplierOfResource(rid));
            }
        });
        for (int i = 0; i < stepCount; i++) {
            TransientStep s = steps.get(i);
            double eb = expStepBatches[i];
            if (eb <= 0.0) {
                continue;
            }
            double scaleF = eb / (double) Math.max(1L, s.batches());
            for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                int rid = uni.resourceIdOf(ie.getKey());
                if (rid >= 0) {
                    expWorldNeedLat.addTo(qg.classIdOfResource(rid), ie.getValue() * scaleF * qg.latticeMultiplierOfResource(rid));
                }
            }
            for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                int rid = uni.resourceIdOf(oe.getKey());
                if (rid >= 0) {
                    expWorldNeedLat.addTo(qg.classIdOfResource(rid), -oe.getValue() * scaleF * qg.latticeMultiplierOfResource(rid));
                }
            }
        }

        double lpCostProxy = 0.0;
        double planCostProxy = 0.0;
        WorldTruthSnapshot wt = uni.worldTruth();

        IntOpenHashSet allWorldClasses = new IntOpenHashSet(planWorldLat.keySet());
        allWorldClasses.addAll(lpWorldCanonLat.keySet());
        var wIt = allWorldClasses.iterator();
        while (wIt.hasNext()) {
            int cid = wIt.nextInt();
            QuotientClass qc = qg.classOf(cid);
            StackKey canonKey = uni.resourceOf(qc.canonicalResourceId());
            long canonMult = qg.latticeMultiplierOfResource(qc.canonicalResourceId());
            double canonScale = Math.max(1.0, (double) canonMult * qc.unitDivisor());
            double pLat = (double) planWorldLat.get(cid);
            double lLat = lpWorldCanonLat.get(cid);

            double unitDiff = wt.effectiveDifficulty(canonKey);
            if (!Double.isFinite(unitDiff)) {
                unitDiff = 1.5;
            }
            lpCostProxy += (lLat / canonScale) * unitDiff;
            planCostProxy += (pLat / canonScale) * unitDiff;

            double pCanon = pLat / canonScale;
            double lCanon = lLat / canonScale;
            double expWorldCanon = Math.max(lCanon, Math.max(0.0, expWorldNeedLat.get(cid)) / canonScale);
            if (lCanon <= 1e-6 && pCanon > Math.max(expWorldCanon * 2.0, expWorldCanon + 16.0)) {
                acc.maxWorldDriftRatio = Math.max(acc.maxWorldDriftRatio, pCanon);
                issues.add(
                    new VerificationIssue(
                        CheckStage.solverEquivalence,
                        IssueSeverity.error,
                        "WORLD_ACQUIRE_DRIFT",
                        -1,
                        canonKey.displayId(),
                        String.format(
                            Locale.ROOT,
                            "Materialized plan acquires %.1f canonical units of %s from world, but LP acquired 0 (discreteExpected=%.1f)",
                            pCanon,
                            canonKey.displayId(),
                            expWorldCanon
                        )
                    )
                );
            } else if (lCanon > 1e-6) {
                double ratio = pCanon / lCanon;
                if (ratio > acc.maxWorldDriftRatio) {
                    acc.maxWorldDriftRatio = ratio;
                }
                if (pCanon > Math.max(expWorldCanon * 2.0, expWorldCanon + 16.0)) {
                    issues.add(
                        new VerificationIssue(
                            CheckStage.solverEquivalence,
                            IssueSeverity.error,
                            "WORLD_ACQUIRE_DRIFT",
                            -1,
                            canonKey.displayId(),
                            String.format(
                                Locale.ROOT,
                                "World acquisition drifted %.1fx (plan=%.1f vs LP=%.1f, discreteExpected=%.1f canonical units of %s)",
                                ratio,
                                pCanon,
                                lCanon,
                                expWorldCanon,
                                canonKey.displayId()
                            )
                        )
                    );
                }
            }
        }

        // 4e. Compare total surplus explosion vs propagated discrete-ceiling surplus expectation.
        double lpSurplusNorm = 0.0;
        for (Map.Entry<Integer, Double> se : flow.transientSurplus().entrySet()) {
            if (se.getValue() > 1e-6) {
                lpSurplusNorm += se.getValue();
            }
        }
        double expSurplusNorm = 0.0;
        var exIt = expWorldNeedLat.int2DoubleEntrySet().fastIterator();
        while (exIt.hasNext()) {
            var ee = exIt.next();
            if (ee.getDoubleValue() < -1e-6) {
                QuotientClass qc = qg.classOf(ee.getIntKey());
                StackKey ck = uni.resourceOf(qc.canonicalResourceId());
                long cm = Math.max(1L, qg.latticeMultiplierOfResource(qc.canonicalResourceId()));
                double units = (-ee.getDoubleValue()) / (double) cm;
                expSurplusNorm += TargetReferenceProfile.normalizedQuantity(ck, Math.max(1L, Math.round(units)));
            }
        }
        double planSurplusNorm = 0.0;
        for (Map.Entry<StackKey, Long> se : plan.transientSurplus().entrySet()) {
            if (se.getValue() > 0L) {
                planSurplusNorm += TargetReferenceProfile.normalizedQuantity(se.getKey(), se.getValue());
            }
        }
        double allowedSurplus = Math.max(
            64.0,
            Math.max(lpSurplusNorm * 4.0, expSurplusNorm * 1.5) + plan.transientSteps().size() * 16.0
        );
        if (planSurplusNorm > allowedSurplus) {
            issues.add(
                new VerificationIssue(
                    CheckStage.solverEquivalence,
                    IssueSeverity.error,
                    "SURPLUS_EXPLOSION_DRIFT",
                    -1,
                    null,
                    String.format(
                        Locale.ROOT,
                        "Materialized surplus=%.1f normalized units vastly exceeds LP surplus=%.1f (allowed<=%.1f)",
                        planSurplusNorm,
                        lpSurplusNorm,
                        allowedSurplus
                    )
                )
            );
        }

        if (lpCostProxy > 1e-6 || planCostProxy > 1e-6) {
            acc.costDriftRatio = (planCostProxy + 1.0) / (lpCostProxy + 1.0);
        }
    }

    // -------------------------------------------------------------------------
    // Stage 5: Independent route-sanity diagnostics (warnings)
    // -------------------------------------------------------------------------

    private static void verifySanity(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        List<TransientStep> steps = plan.transientSteps();

        for (int i = 0; i < steps.size(); i++) {
            TransientStep step = steps.get(i);
            UniverseRecipe ur = uni.recipeByKey(step.recipeKey());
            if (ur == null) {
                continue;
            }

            boolean usesOwnedStockInput = false;
            for (StackKey inKey : step.inputs().keySet()) {
                if (plan.ownedStockUsed().getOrDefault(inKey, 0L) > 0L) {
                    usesOwnedStockInput = true;
                    break;
                }
            }

            // 5a. Flag unstocked variantSwap or recycling recipes.
            if (!usesOwnedStockInput && hasVariantSwapOrRecyclingTag(ur.categoryTags())) {
                acc.sanityWarningCount++;
                issues.add(
                    new VerificationIssue(
                        CheckStage.sanity,
                        IssueSeverity.warn,
                        "UNSTOCKED_VARIANT_OR_RECYCLING",
                        i,
                        step.recipeKey().shortString(),
                        "Recipe tagged " + ur.categoryTags() + " used without owned stock input"
                    )
                );
            }

            // 5b. Flag 1 -> N (N >= 8) unstocked single-input bulk unpacking when output has direct alternatives.
            if (!step.internalQuotientConversion()
                    && !usesOwnedStockInput
                    && ur.consumedInputs().size() == 1
                    && ur.outputs().size() == 1) {
                long inPerBatch = ur.consumedInputs().getFirst().amount();
                long outPerBatch = ur.outputs().getFirst().amount();
                if (inPerBatch > 0L && outPerBatch >= inPerBatch * 9L) {
                    StackKey inKey = step.inputs().isEmpty() ? null : step.inputs().keySet().iterator().next();
                    StackKey outKey = uni.resourceOf(ur.outputs().getFirst().resourceId());
                    int outCid = qg.classIdOfResource(ur.outputs().getFirst().resourceId());
                    boolean inFromWorld = inKey != null && plan.worldResourcesAcquired().getOrDefault(inKey, 0L) > 0L;
                    WorldSourceFact outFact = uni.worldTruth().worldSources().get(outKey);
                    boolean outIsCommonOrMultiProd = qg.producersOfClass(outCid).length >= 3
                            || (outFact != null && outFact.kind() == WorldSourceKind.blockDrop);
                    if (inKey != null && inFromWorld && outIsCommonOrMultiProd) {
                        acc.sanityWarningCount++;
                        issues.add(
                            new VerificationIssue(
                                CheckStage.sanity,
                                IssueSeverity.warn,
                                "BULK_UNPACK_ARBITRAGE",
                                i,
                                step.recipeKey().shortString(),
                                "Unpacks " + inPerBatch + "x " + inKey.displayId() + " -> " + outPerBatch + "x "
                                        + outKey.displayId() + " from world acquisition instead of direct sourcing"
                            )
                        );
                    }
                }
            }
        }

        checkBlockerSanity(model, query, plan, issues, acc);
    }

    private static void checkBlockerSanity(
        AnalyzedProductionModel model,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues,
        MetricsAcc acc
    ) {
        if (plan.blockerDecisions().isEmpty()) {
            return;
        }
        Set<StackKey> consumedKeys = new HashSet<>(query.transientDemands().keySet());
        for (TransientStep s : plan.transientSteps()) {
            consumedKeys.addAll(s.inputs().keySet());
        }
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        IntOpenHashSet consumedClasses = new IntOpenHashSet(consumedKeys.size() * 2 + 2);
        for (StackKey k : consumedKeys) {
            int rid = uni.resourceIdOf(k);
            if (rid >= 0) {
                consumedClasses.add(qg.classIdOfResource(rid));
            }
        }

        for (BlockerDecision bd : plan.blockerDecisions()) {
            if (bd.kind() != BlockerKind.unownedFacilityChain || bd.involvedResources().isEmpty()) {
                continue;
            }
            StackKey lead = bd.involvedResources().getFirst();
            int rid = uni.resourceIdOf(lead);
            int cid = rid >= 0 ? qg.classIdOfResource(rid) : -1;
            if (consumedKeys.contains(lead) || (cid >= 0 && consumedClasses.contains(cid))) {
                acc.sanityWarningCount++;
                issues.add(
                    new VerificationIssue(
                        CheckStage.sanity,
                        IssueSeverity.warn,
                        "CONSUMABLE_CLASSIFIED_AS_FACILITY",
                        -1,
                        lead.displayId(),
                        "Blocker " + bd.decisionId() + " asks to confirm " + lead.displayId()
                                + " as an owned facility even though the plan consumes it as material"
                    )
                );
            }
        }
    }

    private static boolean hasVariantSwapOrRecyclingTag(Set<Namespace> categoryTags) {
        for (Namespace tag : categoryTags) {
            String s = tag.toString().toLowerCase(Locale.ROOT);
            if (s.endsWith("variantswap")
                    || s.endsWith("variant_swap")
                    || s.endsWith("recycling")
                    || s.endsWith("salvage")) {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static void addReadyFacilitySet(
        RecipeUniverse uni,
        QuotientGraph qg,
        Set<StackKey> keys,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses
    ) {
        for (StackKey k : keys) {
            addReadyFacility(uni, qg, k, readyFacilities, readyFacilityClasses);
        }
    }

    private static void addReadyFacility(
        RecipeUniverse uni,
        QuotientGraph qg,
        StackKey key,
        Set<StackKey> readyFacilities,
        IntOpenHashSet readyFacilityClasses
    ) {
        readyFacilities.add(key);
        int rid = uni.resourceIdOf(key);
        if (rid >= 0) {
            readyFacilityClasses.add(qg.classIdOfResource(rid));
        }
    }

    private static void updateInventory(Map<StackKey, Long> inventory, StackKey key, long delta) {
        long next = safeAdd(inventory.getOrDefault(key, 0L), delta);
        if (next == 0L) {
            inventory.remove(key);
        } else {
            inventory.put(key, next);
        }
    }

    private static long scaleExact(long totalAmount, long subBatches, long totalBatches) {
        if (subBatches == totalBatches) {
            return totalAmount;
        }
        if (totalBatches <= 0L) {
            return totalAmount;
        }
        return safeMul(totalAmount / totalBatches, subBatches);
    }

    // -------------------------------------------------------------------------
    // Stage 1b: Post-solve polymorphism overlay soundness verification
    // -------------------------------------------------------------------------

    private static void verifyPolymorphismOverlay(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        @Nullable BeliefReachabilityIndex reachability,
        ProductionQuery query,
        MaterializedProductionPlan plan,
        List<VerificationIssue> issues
    ) {
        PlanPolymorphismOverlay overlay = plan.polymorphismOverlay();
        RecipeUniverse uni = model.universe();
        CompiledMappingCatalog catalog = model.mappingCatalog();
        List<TransientStep> steps = plan.transientSteps();

        // 1. Verify every lifted step family against CompiledMappingCatalog & concrete recipes.
        for (Map.Entry<Integer, LiftedStepFamily> le : overlay.liftedSteps().entrySet()) {
            int si = le.getKey();
            LiftedStepFamily lifted = le.getValue();
            if (si < 0 || si >= steps.size()) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "POLYMORPHISM_INVALID_STEP_INDEX",
                        si,
                        lifted.witnessRecipe().shortString(),
                        "LiftedStepFamily references out-of-range transient step index " + si
                    )
                );
                continue;
            }
            TransientStep step = steps.get(si);
            if (!step.recipeKey().equals(lifted.witnessRecipe())) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "POLYMORPHISM_WITNESS_MISMATCH",
                        si,
                        lifted.witnessRecipe().shortString(),
                        "LiftedStepFamily witness recipe does not match step recipe " + step.recipeKey().shortString()
                    )
                );
                continue;
            }
            if (lifted.mappingId() < 0 || lifted.mappingId() >= catalog.mappingCount()) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "POLYMORPHISM_UNKNOWN_MAPPING",
                        si,
                        lifted.witnessRecipe().shortString(),
                        "LiftedStepFamily references unknown compiled mappingId " + lifted.mappingId()
                    )
                );
                continue;
            }
            CompiledMappingRecipe mr = catalog.mappingOf(lifted.mappingId());
            IntOpenHashSet inIds = toResourceIdSet(uni, lifted.inputDomain().acceptedMembers());
            IntOpenHashSet outIds = toResourceIdSet(uni, lifted.outputDomain().acceptedMembers());

            IntOpenHashSet coveredIn = new IntOpenHashSet(inIds.size() * 2);
            IntOpenHashSet coveredOut = new IntOpenHashSet(outIds.size() * 2);
            boolean witnessCovered = false;
            for (MappingEntry e : mr.entries()) {
                UniverseRecipe candUr = uni.recipeOf(e.recipeId());
                if (belief.bannedRecipes().contains(candUr.key()) || !outIds.contains(e.outputResourceId())) {
                    continue;
                }
                int[] poolMems = uni.poolOf(e.axisPoolId()).memberIdsUnsafe();
                boolean hasIn = false;
                for (int rid : poolMems) {
                    if (inIds.contains(rid)) {
                        coveredIn.add(rid);
                        hasIn = true;
                    }
                }
                if (hasIn) {
                    coveredOut.add(e.outputResourceId());
                    if (candUr.key().equals(step.recipeKey())) {
                        witnessCovered = true;
                    }
                }
            }
            if (!witnessCovered || coveredIn.size() < inIds.size() || coveredOut.size() < outIds.size()) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "POLYMORPHISM_UNPROVEN_FAMILY_MEMBER",
                        si,
                        lifted.witnessRecipe().shortString(),
                        "Lifted family has unproven members (witness=" + witnessCovered
                                + ", coveredIn=" + coveredIn.size() + "/" + inIds.size()
                                + ", coveredOut=" + coveredOut.size() + "/" + outIds.size() + ")"
                    )
                );
            }
        }

        // 2. Verify every generalized terminal acquire domain.
        for (Map.Entry<StackKey, ResourceDomain> ae : overlay.terminalAcquireDomains().entrySet()) {
            StackKey witness = ae.getKey();
            ResourceDomain domain = ae.getValue();
            if (plan.worldResourcesAcquired().getOrDefault(witness, 0L) <= 0L) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "POLYMORPHISM_ORPHAN_TERMINAL",
                        -1,
                        witness.displayId(),
                        "Terminal acquire domain references witness absent from worldResourcesAcquired"
                    )
                );
                continue;
            }
            if (query.transientDemands().containsKey(witness)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "POLYMORPHISM_GENERALIZED_TARGET",
                        -1,
                        witness.displayId(),
                        "Explicitly requested target resource must not be generalized into an abstract terminal"
                    )
                );
                continue;
            }
            if (!domain.isGeneralized() || !domain.acceptedMembers().contains(witness)) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.forwardReplay,
                        IssueSeverity.error,
                        "POLYMORPHISM_INVALID_DOMAIN",
                        -1,
                        witness.displayId(),
                        "Terminal acquire domain must contain witness and >= 2 accepted members"
                    )
                );
                continue;
            }
            // Check world legality of every accepted member.
            for (StackKey member : domain.acceptedMembers()) {
                if (!isLegitimateWorldSource(model, belief, reachability, member)) {
                    issues.add(
                        new VerificationIssue(
                            CheckStage.forwardReplay,
                            IssueSeverity.error,
                            "POLYMORPHISM_ILLEGAL_WORLD_MEMBER",
                            -1,
                            member.displayId(),
                            "Terminal domain for " + witness.displayId() + " includes non-eligible world member "
                                    + member.displayId()
                        )
                    );
                    break;
                }
            }
            // Check every consuming transient step legally accepts every member of this terminal domain.
            int witnessRid = uni.resourceIdOf(witness);
            IntOpenHashSet domIds = toResourceIdSet(uni, domain.acceptedMembers());
            for (int si = 0; si < steps.size(); si++) {
                TransientStep step = steps.get(si);
                if (!step.inputs().containsKey(witness)) {
                    continue;
                }
                LiftedStepFamily lifted = overlay.liftedStepOf(si);
                UniverseRecipe ur = uni.recipeByKey(step.recipeKey());
                if (ur == null) {
                    continue;
                }
                for (int slotIdx = 0; slotIdx < ur.consumedInputs().size(); slotIdx++) {
                    ConsumedInputSlot slot = ur.consumedInputs().get(slotIdx);
                    CandidatePool pool = uni.poolOf(slot.poolId());
                    if (!intArrayContains(pool.memberIdsUnsafe(), witnessRid)) {
                        continue;
                    }
                    if (lifted != null && slotIdx == lifted.axisInputSlotIndex()) {
                        IntOpenHashSet liftIn = toResourceIdSet(uni, lifted.inputDomain().acceptedMembers());
                        if (!liftIn.containsAll(domIds)) {
                            issues.add(
                                new VerificationIssue(
                                    CheckStage.recipeMatch,
                                    IssueSeverity.error,
                                    "POLYMORPHISM_CONSUMER_MISMATCH",
                                    si,
                                    witness.displayId(),
                                    "Terminal domain contains member outside lifted consumer input domain"
                                )
                            );
                        }
                    } else {
                        IntOpenHashSet poolSet = new IntOpenHashSet(pool.memberIdsUnsafe());
                        if (!poolSet.containsAll(domIds)) {
                            issues.add(
                                new VerificationIssue(
                                    CheckStage.recipeMatch,
                                    IssueSeverity.error,
                                    "POLYMORPHISM_CONSUMER_MISMATCH",
                                    si,
                                    witness.displayId(),
                                    "Terminal domain contains member outside Rule-1 slot candidate pool"
                                )
                            );
                        }
                    }
                }
            }
            TagCoverage cov = domain.tagCoverage();
            if (cov != null && cov.exactCover() && cov.matchedInTag() != cov.totalInTag()) {
                issues.add(
                    new VerificationIssue(
                        CheckStage.recipeMatch,
                        IssueSeverity.error,
                        "POLYMORPHISM_INCONSISTENT_TAG_COVER",
                        -1,
                        witness.displayId(),
                        "TagCoverage marked exactCover=true with matched=" + cov.matchedInTag()
                                + " != total=" + cov.totalInTag()
                    )
                );
            }
        }
    }

    private static IntOpenHashSet toResourceIdSet(RecipeUniverse uni, List<StackKey> keys) {
        IntOpenHashSet out = new IntOpenHashSet(keys.size() * 2);
        for (StackKey k : keys) {
            int rid = uni.resourceIdOf(k);
            if (rid >= 0) {
                out.add(rid);
            }
        }
        return out;
    }

    private static boolean intArrayContains(int[] arr, int target) {
        for (int v : arr) {
            if (v == target) {
                return true;
            }
        }
        return false;
    }

    private static long safeAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return b >= 0L ? Long.MAX_VALUE / 4L : Long.MIN_VALUE / 4L;
        }
    }

    private static long safeMul(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE / 4L;
        }
    }

    private static String formatStackMap(Map<StackKey, Long> map) {
        if (map.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        int shown = 0;
        for (Map.Entry<StackKey, Long> e : map.entrySet()) {
            if (shown > 0) {
                sb.append(", ");
            }
            if (shown >= 4) {
                sb.append("...(+").append(map.size() - shown).append(')');
                break;
            }
            sb.append(e.getKey().displayId()).append('=').append(e.getValue());
            shown++;
        }
        sb.append('}');
        return sb.toString();
    }

    private static PlanVerificationReport buildReport(List<VerificationIssue> issues, MetricsAcc acc) {
        boolean recipeOk = true;
        boolean forwardOk = true;
        boolean reverseOk = true;
        boolean eqOk = true;
        boolean sanityOk = true;
        boolean passed = true;

        for (VerificationIssue issue : issues) {
            if (issue.stage() == CheckStage.sanity) {
                sanityOk = false;
            }
            if (issue.severity() == IssueSeverity.error) {
                passed = false;
                switch (issue.stage()) {
                    case recipeMatch -> recipeOk = false;
                    case forwardReplay -> forwardOk = false;
                    case reverseTrace -> reverseOk = false;
                    case solverEquivalence -> eqOk = false;
                    case sanity -> sanityOk = false;
                }
            }
        }

        ReplayMetrics metrics = new ReplayMetrics(
            acc.stepsVerified,
            acc.maxInventoryUnderflow,
            acc.unreadyFacilitySteps,
            acc.illegalWorldSources,
            acc.deadSteps,
            acc.reducibleBatchSteps,
            acc.maxBatchDriftRatio,
            acc.maxWorldDriftRatio,
            acc.costDriftRatio,
            acc.steadyMaxResidual,
            acc.macroScaleMismatchCount,
            acc.sanityWarningCount
        );
        return new PlanVerificationReport(passed, recipeOk, forwardOk, reverseOk, eqOk, sanityOk, metrics, issues);
    }

    private static final class MetricsAcc {
        int stepsVerified;
        long maxInventoryUnderflow;
        int unreadyFacilitySteps;
        int illegalWorldSources;
        int deadSteps;
        int reducibleBatchSteps;
        double maxBatchDriftRatio = 1.0;
        double maxWorldDriftRatio = 1.0;
        double costDriftRatio = 1.0;
        double steadyMaxResidual;
        int macroScaleMismatchCount;
        int sanityWarningCount;
    }
}
