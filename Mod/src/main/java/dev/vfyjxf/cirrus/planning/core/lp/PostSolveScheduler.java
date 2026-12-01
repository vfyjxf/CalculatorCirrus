package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedLine;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.PlanCosts;
import dev.vfyjxf.cirrus.planning.core.cost.StepCosts;
import dev.vfyjxf.cirrus.planning.core.graph.IndexedRecipeGraph;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.lang.Fnv1a64;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.select.DiverseParetoSelector;
import dev.vfyjxf.cirrus.planning.core.solve.BitmaskAndGreedySetCover;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import dev.vfyjxf.cirrus.planning.core.verify.ErrorCodes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Post-solve active-subgraph scheduler for the unified LP/IRLS planning kernel.
 *
 * <p>Extracts strictly positive LP activities, decomposes the active recipe+catalyst graph via
 * Tarjan SCC, intercepts zero-consumption perpetual-motion loops on cyclic SCCs, rationalizes
 * arbitrary-length cycles via {@link CycleRationalizer}, infers minimal {@code workingSeeds} via
 * {@link BootstrapSeedAnalyzer}, recursively bootstraps seeds/catalysts/machines in masked
 * sub-cones, optimizes shared unowned machine assignment via {@link BitmaskAndGreedySetCover}, and
 * emits a verified-ready {@link ProductionPlan} with exact Two-Pool FIFO accounting.
 */
public final class PostSolveScheduler {

    private static final int maxBootstrapDepth = 4;
    private static final VerificationCertificate pendingCert = new VerificationCertificate(
        false,
        false,
        false,
        false,
        false,
        false,
        List.of("PENDING_VERIFICATION")
    );

    private PostSolveScheduler() {}

    public record ScheduleOutcome(
        @Nullable ProductionPlan plan,
        List<Integer> dupeLocalRecipes,
        boolean dupeIsConservedContainerLoop,
        List<Integer> unseedableCycleRecipes,
        Map<ComponentStackKey, String> failureReasons
    ) {
        public static ScheduleOutcome ok(ProductionPlan plan) {
            return new ScheduleOutcome(plan, List.of(), false, List.of(), Map.of());
        }

        public static ScheduleOutcome dupe(List<Integer> offendingLocalRecipes, boolean conservedContainerLoop) {
            return new ScheduleOutcome(null, List.copyOf(offendingLocalRecipes), conservedContainerLoop, List.of(), Map.of());
        }

        public static ScheduleOutcome unseedable(Map<ComponentStackKey, String> reasons, List<Integer> cycleRecipes) {
            return new ScheduleOutcome(null, List.of(), false, List.copyOf(cycleRecipes), Map.copyOf(reasons));
        }

        public static ScheduleOutcome failed(Map<ComponentStackKey, String> reasons) {
            return new ScheduleOutcome(null, List.of(), false, List.of(), Map.copyOf(reasons));
        }
    }

    /**
     * Schedules and finalizes a {@link ProductionPlan} from an optimal LP solution.
     */
    public static ScheduleOutcome schedule(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        CostWeights effectiveWeights,
        String strategyLabel,
        @Nullable WorkBudget budget
    ) {
        return schedule(built, lpResult, effectiveWeights, strategyLabel, budget, Set.of(), false);
    }

    /**
     * Schedules and finalizes a {@link ProductionPlan} with optional recipe automation line overrides
     * (emitting {@link SetupLineStep} for requested heavy recipes when buildable).
     */
    public static ScheduleOutcome schedule(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        CostWeights effectiveWeights,
        String strategyLabel,
        @Nullable WorkBudget budget,
        Set<Integer> automatedLocalRecipes
    ) {
        return schedule(built, lpResult, effectiveWeights, strategyLabel, budget, automatedLocalRecipes, false);
    }

    /**
     * Full scheduling entry point with optional automation overrides and conserved container-return
     * fallback (only enabled when strict zero-consumption cutting left no alternative route).
     */
    public static ScheduleOutcome schedule(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        CostWeights effectiveWeights,
        String strategyLabel,
        @Nullable WorkBudget budget,
        Set<Integer> automatedLocalRecipes,
        boolean allowConservedContainerLoops
    ) {
        if (lpResult.status() != RevisedSimplexSolver.Status.optimal) {
            return ScheduleOutcome.failed(Map.of());
        }
        ConeModel cone = built.cone();
        PlanningRequest request = built.request();
        boolean ignoreStock = request.profile().modifiers().stockMode() == PreferenceModifiers.StockReferenceMode.ignore;
        long[] initStock = new long[cone.nodeCount];
        if (!ignoreStock) {
            System.arraycopy(cone.usableStock, 0, initStock, 0, cone.nodeCount);
        }
        Map<Integer, Long> rootDemands = new TreeMap<>();
        for (TargetDemand td : request.targets()) {
            int u = cone.localRes(td.resource());
            if (u < 0) {
                return ScheduleOutcome.failed(Map.of(td.resource(), PlanningFailureReasons.reasonNoSource));
            }
            rootDemands.merge(u, td.amount(), SafeMath::addSaturating);
        }

        AssemblyWorkspace ws = new AssemblyWorkspace(
            cone,
            request,
            effectiveWeights,
            built.meta(),
            initStock,
            automatedLocalRecipes == null ? Set.of() : automatedLocalRecipes,
            allowConservedContainerLoops
        );
        SubSolveOutcome sub = assembleSubproblem(built, lpResult, rootDemands, ws, budget, 0, true);
        if (!sub.dupeRecipes.isEmpty()) {
            return ScheduleOutcome.dupe(sub.dupeRecipes, sub.dupeConservedContainer);
        }
        if (!sub.ok) {
            if (!sub.unseedableRecipes.isEmpty()) {
                return ScheduleOutcome.unseedable(sub.failureReasons, sub.unseedableRecipes);
            }
            return ScheduleOutcome.failed(sub.failureReasons);
        }

        // Provision unowned machines (Set Cover + optional SetupLineStep + recursive machine crafting).
        if (!provisionAllMachines(ws, built.options(), budget)) {
            return ScheduleOutcome.failed(ws.failureReasons);
        }

        // Verify and bootstrap any remaining catalyst / degrading tool deficits.
        if (!satisfyAllCatalysts(ws, built.options(), budget)) {
            return ScheduleOutcome.failed(ws.failureReasons);
        }

        // Topologically sort all assembled steps and finalize Two-Pool FIFO ledger.
        return finalizePlan(ws, strategyLabel);
    }

    private record SubSolveOutcome(
        boolean ok,
        List<Integer> dupeRecipes,
        boolean dupeConservedContainer,
        List<Integer> unseedableRecipes,
        Map<ComponentStackKey, String> failureReasons
    ) {
        static SubSolveOutcome success() {
            return new SubSolveOutcome(true, List.of(), false, List.of(), Map.of());
        }

        static SubSolveOutcome dupe(List<Integer> recipes, boolean conservedContainer) {
            return new SubSolveOutcome(false, List.copyOf(recipes), conservedContainer, List.of(), Map.of());
        }

        static SubSolveOutcome unseedable(Map<ComponentStackKey, String> reasons, List<Integer> recipes) {
            return new SubSolveOutcome(false, List.of(), false, List.copyOf(recipes), reasons);
        }

        static SubSolveOutcome fail(Map<ComponentStackKey, String> reasons) {
            return new SubSolveOutcome(false, List.of(), false, List.of(), reasons);
        }
    }

    private static SubSolveOutcome assembleSubproblem(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        Map<Integer, Long> targetDemands,
        AssemblyWorkspace ws,
        @Nullable WorkBudget budget,
        int depth,
        boolean allowRemainders
    ) {
        ConeModel cone = built.cone();
        double[] primal = lpResult.primal();
        double[] dual = lpResult.dual();

        double maxPrimal = 0.0;
        for (double v : primal) {
            if (v > maxPrimal) maxPrimal = v;
        }
        double activeTol = Math.max(1e-9, maxPrimal * 1e-11);

        // 1. Extract Tag-pool routed flows and non-recipe source flows from LP.
        int numPools = built.tagPools().length;
        @SuppressWarnings("unchecked")
        List<PoolRoute>[] poolRoutes = (List<PoolRoute>[]) new List<?>[numPools];
        for (int p = 0; p < numPools; p++) {
            poolRoutes[p] = new ArrayList<>(2);
        }
        double[] lpStockFlow = new double[cone.nodeCount];
        double[] lpAcqFlow = new double[cone.nodeCount];
        double[] lpLineFlow = new double[cone.nodeCount];

        ConeLpBuilder.ColumnMeta[] cols = built.columns();
        for (int j = 0; j < cols.length; j++) {
            double x = primal[j];
            if (x <= activeTol) continue;
            ConeLpBuilder.ColumnMeta cm = cols[j];
            switch (cm.kind()) {
                case tagRoute -> poolRoutes[cm.primaryId()].add(new PoolRoute(cm.secondaryId(), x));
                case stock -> lpStockFlow[cm.primaryId()] += x;
                case acquire -> lpAcqFlow[cm.primaryId()] += x;
                case lineBuffered, lineStream -> lpLineFlow[cm.primaryId()] += x;
                default -> {}
            }
        }
        for (int p = 0; p < numPools; p++) {
            poolRoutes[p].sort((a, b) -> {
                int c = Double.compare(b.remaining, a.remaining);
                return c != 0 ? c : Integer.compare(a.candRes, b.candRes);
            });
        }

        // 2. Extract bound active recipe uses (splitting a recipe only if LP split its Tag slot).
        List<ActiveUse> activeUses = extractActiveUses(built, primal, activeTol, poolRoutes, ws.availStock);

        // 3. Tarjan SCC decomposition over active recipe uses (including catalyst edges,
        //    excluding weak raw-material byproduct refunds that are predominantly externally supplied).
        List<List<Integer>> sccsTopo = computeActiveSccsTopological(
            cone,
            activeUses,
            lpStockFlow,
            lpAcqFlow,
            lpLineFlow,
            ws
        );

        // 4. Exact zero-consumption perpetual-motion check on every cyclic SCC.
        for (List<Integer> scc : sccsTopo) {
            boolean isCyclic = scc.size() > 1 || hasSelfDependency(cone, activeUses.get(scc.get(0)));
            if (!isCyclic) continue;
            DupeCheckResult dupe = detectDupeInScc(cone, activeUses, scc, budget);
            if (!dupe.offendingLocalRecipes.isEmpty()) {
                if (dupe.conservedContainerOnly && ws.allowConservedContainerLoops) {
                    continue;
                }
                return SubSolveOutcome.dupe(dupe.offendingLocalRecipes, dupe.conservedContainerOnly);
            }
        }

        // Precompute LP supply contribution per resource for multi-producer proportional splitting.
        double[] totalLpSupply = new double[cone.nodeCount];
        for (int u = 0; u < cone.nodeCount; u++) {
            totalLpSupply[u] = lpStockFlow[u] + lpAcqFlow[u] + lpLineFlow[u];
        }
        int numSccs = sccsTopo.size();
        @SuppressWarnings("unchecked")
        Map<Integer, Double>[] sccLpNetOut = (Map<Integer, Double>[]) new Map<?, ?>[numSccs];
        for (int si = 0; si < numSccs; si++) {
            Map<Integer, Double> net = new HashMap<>();
            for (int ui : sccsTopo.get(si)) {
                ActiveUse au = activeUses.get(ui);
                for (var e : au.inputsPerBatch.entrySet()) {
                    net.merge(e.getKey(), -au.flow * e.getValue(), Double::sum);
                }
                for (var e : au.outputsPerBatch.entrySet()) {
                    net.merge(e.getKey(), au.flow * e.getValue(), Double::sum);
                }
            }
            Map<Integer, Double> pos = new HashMap<>();
            for (var e : net.entrySet()) {
                if (e.getValue() > activeTol) {
                    pos.put(e.getKey(), e.getValue());
                    totalLpSupply[e.getKey()] += e.getValue();
                }
            }
            sccLpNetOut[si] = pos;
        }
        double[] remainingLpSupply = totalLpSupply.clone();

        // 5. Reverse topological integer demand resolution (downstream consumer -> upstream producer).
        long[] remDemand = new long[cone.nodeCount];
        for (var e : targetDemands.entrySet()) {
            remDemand[e.getKey()] = SafeMath.addSaturating(remDemand[e.getKey()], e.getValue());
        }

        for (int si = numSccs - 1; si >= 0; si--) {
            List<Integer> scc = sccsTopo.get(si);
            Map<Integer, Double> posOut = sccLpNetOut[si];
            boolean isCyclic = scc.size() > 1 || hasSelfDependency(cone, activeUses.get(scc.get(0)));

            // Determine how much of each resource's current demand this SCC should cover.
            Map<Integer, Long> allocated = new TreeMap<>();
            for (var e : posOut.entrySet()) {
                int u = e.getKey();
                double myLp = e.getValue();
                double denom = remainingLpSupply[u];
                remainingLpSupply[u] = Math.max(0.0, denom - myLp);
                long need = remDemand[u];
                if (need <= 0L) continue;

                long take;
                if (remainingLpSupply[u] <= activeTol) {
                    take = need;
                } else {
                    double frac = denom > 0.0 ? Math.min(1.0, myLp / denom) : 1.0;
                    take = Math.round(need * frac);
                    if (take <= 0L && frac > 1e-6) {
                        take = 1L;
                    }
                    take = Math.min(need, take);
                }
                if (take > 0L) {
                    allocated.put(u, take);
                }
            }
            if (allocated.isEmpty()) {
                continue;
            }

            if (!isCyclic) {
                ActiveUse au = activeUses.get(scc.get(0));
                resolveAcyclicStep(
                    cone,
                    au,
                    allocated,
                    remDemand,
                    dual,
                    built.options().maskedLocalRecipes(),
                    ws,
                    allowRemainders && scc.size() == 1
                );
            } else {
                SubSolveOutcome cycOut = resolveCyclicScc(
                    built,
                    activeUses,
                    scc,
                    allocated,
                    remDemand,
                    lpStockFlow,
                    lpAcqFlow,
                    lpLineFlow,
                    dual,
                    ws,
                    budget,
                    depth
                );
                if (!cycOut.ok) {
                    return cycOut;
                }
            }
        }

        // 6. Satisfy remaining leaf/external demands via stock, automated lines, acquisition,
        //    and a recursive sub-LP if discrete integer batch rounding exceeded partial stock / caps.
        Map<Integer, Long> residualDeficits = new TreeMap<>();
        for (int u = 0; u < cone.nodeCount; u++) {
            long need = remDemand[u];
            if (need <= 0L) continue;

            // Respect stock preference and never consume stock reserved for catalysts or cycle working seeds.
            long freeStock = ws.freeConsumableStock(u);
            boolean preferStockFirst = lpStockFlow[u] > activeTol
                    || (lpLineFlow[u] <= activeTol && lpAcqFlow[u] <= activeTol);
            if (preferStockFirst && freeStock > 0L) {
                long use = Math.min(need, freeStock);
                ws.availStock[u] -= use;
                need -= use;
            }
            if (need > 0L && cone.bestLine[u] != null && lpLineFlow[u] > activeTol) {
                ws.linePullAmounts[u] = SafeMath.addSaturating(ws.linePullAmounts[u], need);
                need = 0L;
            }
            if (need > 0L) {
                long cap = remainingAcquireCap(cone, ws, u);
                if (cap > 0L) {
                    long take = Math.min(need, cap);
                    ws.acquireAmounts[u] = SafeMath.addSaturating(ws.acquireAmounts[u], take);
                    need -= take;
                }
            }
            if (need > 0L && cone.bestLine[u] != null) {
                ws.linePullAmounts[u] = SafeMath.addSaturating(ws.linePullAmounts[u], need);
                need = 0L;
            }
            freeStock = ws.freeConsumableStock(u);
            if (need > 0L && freeStock > 0L) {
                long use = Math.min(need, freeStock);
                ws.availStock[u] -= use;
                need -= use;
            }
            if (need > 0L) {
                if (cone.bannedRes[u]) {
                    return SubSolveOutcome.fail(Map.of(cone.resKeys[u], PlanningFailureReasons.reasonResourceBanned));
                }
                residualDeficits.put(u, need);
            }
            remDemand[u] = 0L;
        }

        if (!residualDeficits.isEmpty()) {
            if (depth >= maxBootstrapDepth || residualDeficits.equals(targetDemands)) {
                Map<ComponentStackKey, String> reasons = new TreeMap<>();
                for (int u : residualDeficits.keySet()) {
                    reasons.put(cone.resKeys[u], PlanningFailureReasons.reasonNoSource);
                }
                return SubSolveOutcome.fail(reasons);
            }
            SubSolveOutcome residualOut = bootstrapExternally(
                built,
                Set.of(),
                residualDeficits,
                ws,
                budget,
                depth + 1
            );
            if (!residualOut.ok) {
                if (!residualOut.dupeRecipes.isEmpty() || !residualOut.unseedableRecipes.isEmpty()) {
                    return residualOut;
                }
                if (!residualOut.failureReasons.isEmpty()) {
                    return residualOut;
                }
                Map<ComponentStackKey, String> reasons = new TreeMap<>();
                for (int u : residualDeficits.keySet()) {
                    reasons.put(cone.resKeys[u], PlanningFailureReasons.reasonNoSource);
                }
                return SubSolveOutcome.fail(reasons);
            }
        }

        return SubSolveOutcome.success();
    }

    private static void resolveAcyclicStep(
        ConeModel cone,
        ActiveUse au,
        Map<Integer, Long> allocated,
        long[] remDemand,
        double[] dual,
        Set<Integer> maskedLocalRecipes,
        AssemblyWorkspace ws,
        boolean allowBatchMixRemainder
    ) {
        // Compute required integer batches for the primary recipe.
        long batches = 0L;
        int primaryOut = -1;
        long primaryNeed = 0L;
        for (var e : allocated.entrySet()) {
            long per = au.outputsPerBatch.getOrDefault(e.getKey(), 0L);
            if (per <= 0L) continue;
            long b = SafeMath.ceilDiv(e.getValue(), per);
            if (b > batches) {
                batches = b;
                primaryOut = e.getKey();
                primaryNeed = e.getValue();
            }
        }
        if (batches <= 0L) return;

        // Mixed-batch remainder optimization (e.g., tc08: 4-batch + 1-batch saves raw stone vs 2x4=8).
        if (allowBatchMixRemainder
                && primaryOut >= 0
                && au.outputsPerBatch.size() == 1
                && allocated.size() == 1) {
            long outPer = au.outputsPerBatch.getOrDefault(primaryOut, 1L);
            long rem = outPer > 1L ? (primaryNeed % outPer) : 0L;
            if (rem > 0L) {
                ActiveUse alt = findCheaperRemainderRecipe(cone, au, primaryOut, rem, dual, maskedLocalRecipes, ws);
                if (alt != null) {
                    long floorB = primaryNeed / outPer;
                    long altOutPer = alt.outputsPerBatch.getOrDefault(primaryOut, 1L);
                    long altB = SafeMath.ceilDiv(rem, altOutPer);
                    if (floorB > 0L) {
                        commitCraftOrConvert(cone, au, floorB, remDemand, ws);
                    }
                    commitCraftOrConvert(cone, alt, altB, remDemand, ws);
                    return;
                }
            }
        }

        commitCraftOrConvert(cone, au, batches, remDemand, ws);
    }

    private static @Nullable ActiveUse findCheaperRemainderRecipe(
        ConeModel cone,
        ActiveUse mainUse,
        int outU,
        long remUnits,
        double[] dual,
        Set<Integer> maskedLocalRecipes,
        AssemblyWorkspace ws
    ) {
        long mainOutPer = mainUse.outputsPerBatch.getOrDefault(outU, 1L);
        if (mainOutPer <= 1L || remUnits <= 0L || remUnits >= mainOutPer) {
            return null;
        }
        double mainExtraCost = estimateOneBatchFullCost(cone, mainUse, dual, ws);
        if (!Double.isFinite(mainExtraCost)) {
            return null;
        }
        ActiveUse bestAlt = null;
        double bestAltCost = mainExtraCost - 1e-6;

        for (int r = 0; r < cone.recipeCount; r++) {
            if (r == mainUse.localRecipe || !cone.lpRecActive[r] || maskedLocalRecipes.contains(r)) continue;
            if (cone.recAdvisory[r] != RecipeAdvisory.none && !cone.recPinned[r]) {
                continue;
            }
            if (cone.outStart[r + 1] - cone.outStart[r] != 1) continue;
            if (cone.outRes[cone.outStart[r]] != outU) continue;
            long altOut = cone.outAmount[cone.outStart[r]];
            if (altOut <= 0L || altOut >= mainOutPer) continue;
            // Only consider owned/handcraftable machines so remainder swap never forces a new machine build.
            if (!cone.recHandCraftable[r]
                    && !cone.recCompatMachines[r].isEmpty()
                    && !ws.isOwnedMachine(r)) {
                continue;
            }
            ActiveUse cand = buildSimpleUse(cone, r, mainUse.inputsPerBatch.keySet(), ws);
            if (cand == null) continue;
            // Require every candidate input to be reachable and either shared with mainUse or directly available.
            boolean inputsValid = true;
            for (int iu : cand.inputsPerBatch.keySet()) {
                if (cone.bannedRes[iu] || cone.tier[iu] >= ConeModel.infTier) {
                    inputsValid = false;
                    break;
                }
                boolean sharedWithMain = mainUse.inputsPerBatch.containsKey(iu);
                boolean directLeaf = cone.freeBase[iu]
                        || cone.bestLine[iu] != null
                        || remainingAcquireCap(cone, ws, iu) > 0L
                        || ws.freeConsumableStock(iu) > 0L;
                if (!sharedWithMain && !directLeaf) {
                    inputsValid = false;
                    break;
                }
            }
            if (!inputsValid) continue;
            double unitBatchCost = estimateOneBatchFullCost(cone, cand, dual, ws);
            if (!Double.isFinite(unitBatchCost)) continue;
            long altBatches = SafeMath.ceilDiv(remUnits, altOut);
            double altCost = altBatches * unitBatchCost;
            if (altCost < bestAltCost) {
                bestAltCost = altCost;
                bestAlt = cand;
            }
        }
        return bestAlt;
    }

    private static double estimateOneBatchFullCost(
        ConeModel cone,
        ActiveUse au,
        double[] dual,
        AssemblyWorkspace ws
    ) {
        CompiledRecipe rec = cone.recObjects[au.localRecipe];
        Optional<MachineEntry> mach = Optional.ofNullable(au.chosenMachine);
        boolean auto = ws.facilities.automatedRecipe(rec.key()).isPresent();
        double cost = ws.weights.scalarize(StepCosts.craftCost(rec, 1L, mach, auto, ws.facilities, ws.meta));
        for (var e : au.inputsPerBatch.entrySet()) {
            int iu = e.getKey();
            long amt = e.getValue();
            double unit;
            if (iu < dual.length && Double.isFinite(dual[iu]) && dual[iu] > 1e-6) {
                unit = dual[iu];
            } else if (cone.freeBase[iu]) {
                unit = 0.0;
            } else if (cone.acquireOption[iu] != null) {
                unit = ws.weights.scalarize(StepCosts.acquireUnitEstimate(cone.resKeys[iu], cone.acquireOption[iu], amt, false));
            } else {
                return Double.POSITIVE_INFINITY;
            }
            cost += unit * amt;
        }
        return cost;
    }

    private static @Nullable ActiveUse buildSimpleUse(
        ConeModel cone,
        int r,
        Set<Integer> preferredInputs,
        AssemblyWorkspace ws
    ) {
        int inS = cone.inStart[r], inE = cone.inStart[r + 1];
        int[] slotBinds = new int[inE - inS];
        Map<Integer, Long> ins = new TreeMap<>();
        for (int pos = inS; pos < inE; pos++) {
            int cs = cone.lpInClassStart[pos];
            int ce = cone.lpInClassStart[pos + 1];
            if (ce <= cs) return null;
            int pick = -1;
            for (int c = cs; c < ce; c++) {
                int rep = cone.lpClassRep[c];
                if (!cone.bannedRes[rep] && cone.tier[rep] < ConeModel.infTier) {
                    if (preferredInputs.contains(rep)) {
                        pick = rep;
                        break;
                    }
                    if (pick < 0 || cone.tier[rep] < cone.tier[pick]) {
                        pick = rep;
                    }
                }
            }
            if (pick < 0) return null;
            slotBinds[pos - inS] = pick;
            ins.merge(pick, cone.inAmount[pos], SafeMath::addSaturating);
        }
        int catS = cone.catStart[r], catE = cone.catStart[r + 1];
        int[] catBinds = new int[catE - catS];
        for (int cpos = catS; cpos < catE; cpos++) {
            int cs = cone.lpCatCandStart[cpos];
            int ce = cone.lpCatCandStart[cpos + 1];
            if (ce <= cs) return null;
            int pick = -1;
            for (int c = cs; c < ce; c++) {
                int cu = cone.lpCatCandRes[c];
                if (!cone.bannedRes[cu] && cone.tier[cu] < ConeModel.infTier) {
                    pick = cu;
                    break;
                }
            }
            if (pick < 0) return null;
            catBinds[cpos - catS] = pick;
        }
        Map<Integer, Long> outs = new TreeMap<>();
        for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
            outs.merge(cone.outRes[oi], cone.outAmount[oi], SafeMath::addSaturating);
        }
        MachineEntry m = ws.pickPreferredOwnedMachine(r);
        return new ActiveUse(r, 1.0, slotBinds, catBinds, ins, outs, m);
    }

    private static void commitCraftOrConvert(
        ConeModel cone,
        ActiveUse au,
        long batches,
        long[] remDemand,
        AssemblyWorkspace ws
    ) {
        if (batches <= 0L) return;
        ws.addCraft(au, batches);
        for (var e : au.outputsPerBatch.entrySet()) {
            long prod = SafeMath.mulSaturating(batches, e.getValue());
            remDemand[e.getKey()] = Math.max(0L, remDemand[e.getKey()] - prod);
        }
        for (var e : au.inputsPerBatch.entrySet()) {
            long cons = SafeMath.mulSaturating(batches, e.getValue());
            remDemand[e.getKey()] = SafeMath.addSaturating(remDemand[e.getKey()], cons);
        }
    }

    private static SubSolveOutcome resolveCyclicScc(
        ConeLpBuilder.BuiltConeLp built,
        List<ActiveUse> activeUses,
        List<Integer> scc,
        Map<Integer, Long> allocatedExports,
        long[] remDemand,
        double[] lpStockFlow,
        double[] lpAcqFlow,
        double[] lpLineFlow,
        double[] dual,
        AssemblyWorkspace ws,
        @Nullable WorkBudget budget,
        int depth
    ) {
        ConeModel cone = built.cone();
        int k = scc.size();
        List<ActiveUse> cycUses = new ArrayList<>(k);
        Set<Integer> sccRecipes = new HashSet<>(k * 2);
        List<CycleRationalizer.BoundSinglyStep> ratSteps = new ArrayList<>(k);
        double[] flows = new double[k];

        for (int i = 0; i < k; i++) {
            ActiveUse au = activeUses.get(scc.get(i));
            cycUses.add(au);
            sccRecipes.add(au.localRecipe);
            ratSteps.add(new CycleRationalizer.BoundSinglyStep(au.localRecipe, au.inputsPerBatch, au.outputsPerBatch));
            flows[i] = au.flow;
        }

        // Identify internal closed resources: touched by SCC with continuous net >= 0 and no external supply.
        Set<Integer> touchedRes = new TreeSet<>();
        Map<Integer, Double> contNet = new HashMap<>();
        for (ActiveUse au : cycUses) {
            for (var e : au.inputsPerBatch.entrySet()) {
                touchedRes.add(e.getKey());
                contNet.merge(e.getKey(), -au.flow * e.getValue(), Double::sum);
            }
            for (var e : au.outputsPerBatch.entrySet()) {
                touchedRes.add(e.getKey());
                contNet.merge(e.getKey(), au.flow * e.getValue(), Double::sum);
            }
        }
        Set<Integer> internalClosed = new TreeSet<>();
        for (int u : touchedRes) {
            double net = contNet.getOrDefault(u, 0.0);
            boolean hasExternalLpIn = lpAcqFlow[u] > 1e-8 || lpLineFlow[u] > 1e-8 || lpStockFlow[u] > 1e-8;
            if (net >= -1e-6 && !hasExternalLpIn) {
                internalClosed.add(u);
            }
        }

        // 1. Rationalize continuous LP flows into exact conserved integer template multipliers.
        CycleRationalizer.RationalizedCycle rat = CycleRationalizer.rationalize(ratSteps, flows, internalClosed);
        if (rat == null) {
            Map<ComponentStackKey, String> reasons = new TreeMap<>();
            int firstTarget = allocatedExports.keySet().iterator().next();
            reasons.put(cone.resKeys[firstTarget], "CYCLE_RATIONALIZE_FAILED");
            return SubSolveOutcome.fail(reasons);
        }

        // 2. Build BootstrapSeedAnalyzer template specs (preserving selfAmpSeeds > 1 from IndexedRecipeGraph!).
        IndexedRecipeGraph ig = cone.graph instanceof IndexedRecipeGraph indexed ? indexed : null;
        List<BootstrapSeedAnalyzer.TemplateStepSpec> specs = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            ActiveUse au = cycUses.get(i);
            Map<Integer, Long> catPresence = new TreeMap<>();
            int catS = cone.catStart[au.localRecipe];
            for (int ci = 0; ci < au.catBindings.length; ci++) {
                int cpos = catS + ci;
                int cu = au.catBindings[ci];
                if (cone.catDurCost[cpos] == 0) {
                    catPresence.merge(cu, 1L, Math::max);
                }
            }
            if (ig != null) {
                Map<ComponentStackKey, Long> selfSeeds = ig.selfAmplifyingSeedsOf(cone.recCompactId[au.localRecipe]);
                for (var se : selfSeeds.entrySet()) {
                    int su = cone.localRes(se.getKey());
                    if (su >= 0 && se.getValue() > 0L) {
                        catPresence.merge(su, se.getValue(), Math::max);
                    }
                }
            }
            specs.add(
                new BootstrapSeedAnalyzer.TemplateStepSpec(
                    i,
                    au.localRecipe,
                    rat.multipliers()[i],
                    au.inputsPerBatch,
                    au.outputsPerBatch,
                    catPresence
                )
            );
        }

        // Compute external producibility & cost hints (excluding recipes inside this SCC).
        boolean[] extProd = new boolean[cone.nodeCount];
        double[] extCost = new double[cone.nodeCount];
        Arrays.fill(extCost, Double.POSITIVE_INFINITY);
        for (int u = 0; u < cone.nodeCount; u++) {
            if (ws.availStock[u] > 0L) {
                extProd[u] = true;
                extCost[u] = 0.0;
                continue;
            }
            if (cone.bestLine[u] != null || remainingAcquireCap(cone, ws, u) > 0L) {
                extProd[u] = true;
                extCost[u] = u < dual.length && Double.isFinite(dual[u]) && dual[u] > 0.0 ? dual[u] : 5.0;
            }
        }
        for (int r = 0; r < cone.recipeCount; r++) {
            if (!cone.lpRecActive[r] || sccRecipes.contains(r) || built.options().maskedLocalRecipes().contains(r)) {
                continue;
            }
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                int outU = cone.outRes[oi];
                if (!extProd[outU]) {
                    extProd[outU] = true;
                    extCost[outU] = outU < dual.length && Double.isFinite(dual[outU]) && dual[outU] > 0.0
                            ? dual[outU]
                            : 20.0;
                }
            }
        }

        BootstrapSeedAnalyzer.AnalysisResult analysis = BootstrapSeedAnalyzer.analyze(
            specs,
            ws.availStock,
            extProd,
            extCost
        );

        boolean retainSeed = built.request().profile().retainWorkingSeed();

        // Reserve working seeds FIRST so we know exact remaining deliverable stock for exported targets.
        for (var se : analysis.workingSeeds().entrySet()) {
            ws.reservePresence(se.getKey(), se.getValue());
        }

        // If a cycle export had part of its demand left to stock in LP, but that stock is now reserved
        // as a working seed (under EITHER retainWorkingSeed = true or false, since computeIterations
        // accounts for workingSeed delivery itself!), expand this SCC's allocation so the seed is not
        // double-subtracted.
        Map<Integer, Long> effectiveExports = new TreeMap<>(allocatedExports);
        for (var e : effectiveExports.entrySet()) {
            int u = e.getKey();
            long alloc = e.getValue();
            long totalNeed = remDemand[u];
            if (totalNeed > alloc) {
                long leftover = totalNeed - alloc;
                long freeStock = ws.freeConsumableStock(u);
                if (leftover > freeStock && cone.bestLine[u] == null && remainingAcquireCap(cone, ws, u) == 0L) {
                    e.setValue(alloc + (leftover - freeStock));
                }
            }
        }

        long iters = BootstrapSeedAnalyzer.computeIterations(
            effectiveExports,
            analysis.netDeltaPerIter(),
            analysis.workingSeeds(),
            retainSeed
        );

        // Edge case: delivery-includes-seed mode where demand <= workingSeed => no CycleLoopStep needed!
        if (iters <= 0L) {
            if (depth >= maxBootstrapDepth) {
                return missingSeedFailure(cone, analysis.workingSeeds(), effectiveExports, sccRecipes);
            }
            SubSolveOutcome directOut = bootstrapExternally(built, sccRecipes, effectiveExports, ws, budget, depth + 1);
            if (!directOut.ok) {
                if (!directOut.dupeRecipes.isEmpty()) {
                    return directOut;
                }
                return missingSeedFailure(cone, analysis.workingSeeds(), effectiveExports, sccRecipes);
            }
            for (var e : effectiveExports.entrySet()) {
                remDemand[e.getKey()] = Math.max(0L, remDemand[e.getKey()] - e.getValue());
            }
            return SubSolveOutcome.success();
        }

        // 3. Bootstrap working seeds outside this SCC (using unconsumed stock/production first, then masked sub-LP).
        Map<Integer, Long> missingSeeds = new TreeMap<>();
        for (var se : analysis.workingSeeds().entrySet()) {
            int su = se.getKey();
            long needSeed = se.getValue();
            long covered = ws.netAvailableBeforeLoops(su);
            if (covered < needSeed) {
                missingSeeds.put(su, needSeed - covered);
            }
        }
        if (!missingSeeds.isEmpty()) {
            if (depth >= maxBootstrapDepth) {
                return missingSeedFailure(cone, missingSeeds, effectiveExports, sccRecipes);
            }
            SubSolveOutcome boot = bootstrapExternally(built, sccRecipes, missingSeeds, ws, budget, depth + 1);
            if (!boot.ok) {
                if (!boot.dupeRecipes.isEmpty()) {
                    return boot;
                }
                return missingSeedFailure(cone, missingSeeds, effectiveExports, sccRecipes);
            }
        }

        // 4. Commit the CycleLoopStep to workspace.
        CommittedLoop loop = new CommittedLoop(
            cycUses,
            analysis.executionOrder(),
            iters,
            analysis.workingSeeds(),
            analysis.netDeltaPerIter()
        );
        ws.committedLoops.add(loop);

        // Update remaining demands: positive net deltas + self-amplifying working seeds satisfy targets
        // (under retainWorkingSeed = false, workingSeeds also remain available for goal delivery!).
        for (var de : analysis.netDeltaPerIter().entrySet()) {
            int u = de.getKey();
            long d = de.getValue();
            if (d > 0L) {
                long totalProd = SafeMath.mulSaturating(iters, d);
                long seedContribution = retainSeed ? 0L : analysis.workingSeeds().getOrDefault(u, 0L);
                long totalAvail = SafeMath.addSaturating(totalProd, seedContribution);
                remDemand[u] = Math.max(0L, remDemand[u] - totalAvail);
            } else if (d < 0L) {
                long totalCons = SafeMath.mulSaturating(iters, -d);
                long extraPeak = analysis.extraReagentPeak().getOrDefault(u, 0L);
                remDemand[u] = SafeMath.addSaturating(remDemand[u], SafeMath.addSaturating(totalCons, extraPeak));
            }
        }
        // Note: ws.reservePresence(su, workingSeed) already excludes the working seed from
        // ws.freeConsumableStock(su), so availStock[su] stays intact for presence checks before the loop.
        return SubSolveOutcome.success();
    }

    private static SubSolveOutcome bootstrapExternally(
        ConeLpBuilder.BuiltConeLp parentBuilt,
        Set<Integer> maskedExtraRecipes,
        Map<Integer, Long> neededResources,
        AssemblyWorkspace ws,
        @Nullable WorkBudget budget,
        int nextDepth
    ) {
        Set<Integer> mergedMask = new HashSet<>(parentBuilt.options().maskedLocalRecipes());
        mergedMask.addAll(maskedExtraRecipes);

        Map<Integer, Long> remStock = new HashMap<>();
        for (int u = 0; u < ws.availStock.length; u++) {
            long free = ws.freeConsumableStock(u);
            if (free > 0L) {
                remStock.put(u, free);
            }
        }
        ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
            mergedMask,
            parentBuilt.options().allowLastResort(),
            parentBuilt.options().enforcePinnedPreference(),
            neededResources,
            remStock,
            parentBuilt.options().irlsDelta()
        );
        ConeLpBuilder.BuiltConeLp subLp = ConeLpBuilder.build(
            parentBuilt.cone(),
            parentBuilt.request(),
            ws.weights,
            ws.meta,
            subOpts,
            ConeLpBuilder.IrlsState.initial
        );
        RevisedSimplexSolver.SolveResult subRes = RevisedSimplexSolver.solve(subLp.problem(), null, budget);
        if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
            return SubSolveOutcome.fail(Map.of());
        }
        WorkspaceCheckpoint cp = ws.checkpoint();
        SubSolveOutcome out = assembleSubproblem(subLp, subRes, neededResources, ws, budget, nextDepth, false);
        if (!out.ok) {
            ws.restore(cp);
        }
        return out;
    }

    private static SubSolveOutcome missingSeedFailure(
        ConeModel cone,
        Map<Integer, Long> missingSeeds,
        Map<Integer, Long> fallbackRes,
        Set<Integer> sccRecipes
    ) {
        Map<ComponentStackKey, String> reasons = new TreeMap<>();
        for (int u : missingSeeds.keySet()) {
            reasons.put(cone.resKeys[u], ErrorCodes.errMissingCycleSeed);
        }
        if (reasons.isEmpty()) {
            for (int u : fallbackRes.keySet()) {
                reasons.put(cone.resKeys[u], ErrorCodes.errMissingCycleSeed);
            }
        }
        List<Integer> sortedCycle = new ArrayList<>(sccRecipes);
        Collections.sort(sortedCycle);
        return SubSolveOutcome.unseedable(reasons, sortedCycle);
    }

    private static boolean provisionAllMachines(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        @Nullable WorkBudget budget
    ) {
        ConeModel cone = ws.cone;
        HumanGuidanceView guidance = ws.guidance;

        // First register any explicitly requested SetupLineStep automation branches.
        if (!ws.automatedLocalRecipes.isEmpty()) {
            List<ActiveUse> allUses = new ArrayList<>();
            for (CommittedCraft cc : ws.committedCrafts) allUses.add(cc.use);
            for (CommittedLoop loop : ws.committedLoops) allUses.addAll(loop.uses);
            for (ActiveUse au : allUses) {
                int r = au.localRecipe;
                if (!ws.automatedLocalRecipes.contains(r)) continue;
                CompiledRecipe rec = cone.recObjects[r];
                if (ws.facilities.automatedRecipe(rec.key()).isPresent()) continue;
                MachineEntry primary = au.chosenMachine;
                if (primary == null || !guidance.isWillingToBuild(primary)) {
                    primary = null;
                    for (MachineEntry m : cone.recCompatMachines[r]) {
                        if (guidance.isWillingToBuild(m)) {
                            primary = m;
                            break;
                        }
                    }
                }
                if (primary != null) {
                    Namespace sysId = rec.key().systemId();
                    MachineCapabilityId cap = cone.recCapability[r] != null
                            ? cone.recCapability[r]
                            : MachineCapabilityGroups.capabilityOf(sysId);
                    ComponentStackKey primaryOut = cone.resKeys[cone.outRes[cone.outStart[r]]];
                    ws.setupLines.putIfAbsent(
                        sysId,
                        new SetupLineMeta(sysId, rec.systemTags(), primary, primaryOut, cap)
                    );
                    ws.automatedSystems.add(sysId);
                    ws.ownedMachines.add(primary);
                    ws.ownedCaps.add(cap);
                    au.chosenMachine = ws.setupLines.get(sysId).primaryMachine;
                }
            }
        }

        // Collect all active steps needing an unowned machine.
        List<MachineConsumerRef> consumers = new ArrayList<>();
        for (CommittedCraft cc : ws.committedCrafts) {
            int r = cc.use.localRecipe;
            if (!cone.recHandCraftable[r] && !cone.recCompatMachines[r].isEmpty() && !ws.isOwnedMachine(r)) {
                consumers.add(new MachineConsumerRef(r, cc.use, null));
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (ActiveUse inner : loop.uses) {
                int r = inner.localRecipe;
                if (!cone.recHandCraftable[r] && !cone.recCompatMachines[r].isEmpty() && !ws.isOwnedMachine(r)) {
                    consumers.add(new MachineConsumerRef(r, inner, loop));
                }
            }
        }
        if (consumers.isEmpty()) {
            return true;
        }

        // Exact BitmaskAndGreedySetCover over distinct unowned compatible machines.
        int k = consumers.size();
        Map<MachineEntry, BitSet> coverByMachine = new TreeMap<>(MachineEntry.comparator);
        Map<MachineEntry, Integer> sampleRecByMachine = new HashMap<>();
        for (int i = 0; i < k; i++) {
            int r = consumers.get(i).localRecipe;
            for (MachineEntry m : cone.recCompatMachines[r]) {
                if (!guidance.isWillingToBuild(m)) continue;
                coverByMachine.computeIfAbsent(m, ignored -> new BitSet(k)).set(i);
                sampleRecByMachine.putIfAbsent(m, r);
            }
        }
        List<BitmaskAndGreedySetCover.CandidateMachine> cands = new ArrayList<>(coverByMachine.size());
        for (var e : coverByMachine.entrySet()) {
            MachineEntry m = e.getKey();
            int sr = Objects.requireNonNull(sampleRecByMachine.get(m));
            CompiledRecipe rec = cone.recObjects[sr];
            double setup = ws.weights.scalarize(
                StepCosts.provisionMachineCost(m, rec.key().systemId(), rec.systemTags(), 1, ws.meta)
            );
            int mu = m.contentKey().map(cone::localRes).orElse(-1);
            double itemCost = (mu >= 0 && cone.acquireOption[mu] != null)
                    ? ws.weights.scalarize(
                        StepCosts.acquireUnitEstimate(cone.resKeys[mu], cone.acquireOption[mu], 1L, cone.freeBase[mu])
                    )
                    : setup * 1.5 + 30.0;
            cands.add(new BitmaskAndGreedySetCover.CandidateMachine(m, e.getValue(), setup + itemCost));
        }

        Set<MachineEntry> chosenCover = new BitmaskAndGreedySetCover().solve(k, cands);
        for (MachineConsumerRef ref : consumers) {
            int r = ref.localRecipe;
            MachineEntry assigned = null;
            for (MachineEntry m : cone.recCompatMachines[r]) {
                if (chosenCover.contains(m)) {
                    assigned = m;
                    break;
                }
            }
            if (assigned == null && ref.use.chosenMachine != null && guidance.isWillingToBuild(ref.use.chosenMachine)) {
                assigned = ref.use.chosenMachine;
            }
            if (assigned == null) {
                for (MachineEntry m : cone.recCompatMachines[r]) {
                    if (guidance.isWillingToBuild(m)) {
                        assigned = m;
                        break;
                    }
                }
            }
            if (assigned == null) {
                ws.failureReasons.put(cone.resKeys[cone.outRes[cone.outStart[r]]], "MACHINE_UNBUILDABLE");
                return false;
            }
            ref.use.chosenMachine = assigned;
            CompiledRecipe rec = cone.recObjects[r];
            ws.provisionedMachines.putIfAbsent(
                assigned,
                new ProvisionMeta(assigned, rec.key().systemId(), rec.systemTags(), cone.recCapability[r], r)
            );
        }

        // Recursively craft newly provisioned machine items up to maxMachineRecursionDepth.
        Set<MachineEntry> processed = new HashSet<>();
        int maxRounds = Math.max(1, Math.min(6, ws.request.profile().maxMachineRecursionDepth() + 1));
        for (int round = 0; round < maxRounds; round++) {
            List<ProvisionMeta> pending = new ArrayList<>();
            for (ProvisionMeta pm : ws.provisionedMachines.values()) {
                if (processed.add(pm.machine)) {
                    pending.add(pm);
                }
            }
            if (pending.isEmpty()) break;

            for (ProvisionMeta pm : pending) {
                int mu = pm.machine.contentKey().map(cone::localRes).orElse(-1);
                if (mu < 0 || cone.bannedRes[mu] || isSelfOutputMachine(cone, pm.triggerLocalRecipe, mu)) {
                    ws.playerPreparedMachines.add(pm.machine);
                    continue;
                }
                if (ws.freeConsumableStock(mu) > 0L) {
                    ws.availStock[mu] -= 1L;
                    continue;
                }
                // Craft 1 machine item while masking all recipes requiring pm.machine (prevents tc10 self-cycle).
                Set<Integer> machMask = new HashSet<>(baseOpts.maskedLocalRecipes());
                for (int r = 0; r < cone.recipeCount; r++) {
                    if (!cone.recHandCraftable[r]
                            && !ws.isOwnedMachine(r)
                            && cone.recCompatMachines[r].contains(pm.machine)) {
                        machMask.add(r);
                    }
                }
                Map<Integer, Long> mDemand = Map.of(mu, 1L);
                Map<Integer, Long> remStock = new HashMap<>();
                for (int u = 0; u < ws.availStock.length; u++) {
                    long free = ws.freeConsumableStock(u);
                    if (free > 0L) remStock.put(u, free);
                }
                ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                    machMask,
                    baseOpts.allowLastResort(),
                    baseOpts.enforcePinnedPreference(),
                    mDemand,
                    remStock,
                    baseOpts.irlsDelta()
                );
                ConeLpBuilder.BuiltConeLp subLp = ConeLpBuilder.build(
                    cone,
                    ws.request,
                    ws.weights,
                    ws.meta,
                    subOpts,
                    ConeLpBuilder.IrlsState.initial
                );
                RevisedSimplexSolver.SolveResult subRes = RevisedSimplexSolver.solve(subLp.problem(), null, budget);
                if (subRes.status() == RevisedSimplexSolver.Status.optimal) {
                    WorkspaceCheckpoint cp = ws.checkpoint();
                    SubSolveOutcome sub = assembleSubproblem(subLp, subRes, mDemand, ws, budget, 1, false);
                    if (!sub.ok) {
                        ws.restore(cp);
                        ws.playerPreparedMachines.add(pm.machine);
                    } else {
                        // Also register any unowned machines introduced while crafting this machine.
                        registerNewUnownedMachines(ws, guidance);
                    }
                } else {
                    ws.playerPreparedMachines.add(pm.machine);
                }
            }
        }
        return true;
    }

    private static void registerNewUnownedMachines(AssemblyWorkspace ws, HumanGuidanceView guidance) {
        ConeModel cone = ws.cone;
        for (CommittedCraft cc : ws.committedCrafts) {
            int r = cc.use.localRecipe;
            if (!cone.recHandCraftable[r] && !cone.recCompatMachines[r].isEmpty() && !ws.isOwnedMachine(r)) {
                MachineEntry m = cc.use.chosenMachine;
                if (m == null || !guidance.isWillingToBuild(m)) {
                    for (MachineEntry cand : cone.recCompatMachines[r]) {
                        if (ws.provisionedMachines.containsKey(cand) || guidance.isWillingToBuild(cand)) {
                            m = cand;
                            break;
                        }
                    }
                }
                if (m != null) {
                    cc.use.chosenMachine = m;
                    CompiledRecipe rec = cone.recObjects[r];
                    ws.provisionedMachines.putIfAbsent(
                        m,
                        new ProvisionMeta(m, rec.key().systemId(), rec.systemTags(), cone.recCapability[r], r)
                    );
                }
            }
        }
    }

    private static boolean satisfyAllCatalysts(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        @Nullable WorkBudget budget
    ) {
        ConeModel cone = ws.cone;
        Map<Integer, Long> cumDur = new HashMap<>();
        Map<Integer, Integer> maxDurByRes = new HashMap<>();
        Map<Integer, Long> minPresence = new TreeMap<>();

        for (CommittedCraft cc : ws.committedCrafts) {
            accumulateCatalysts(cone, cc.use, cc.batches, cumDur, maxDurByRes, minPresence);
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (BootstrapSeedAnalyzer.TemplateInvocation inv : loop.order) {
                ActiveUse inner = loop.uses.get(inv.stepIndex());
                long totalBatches = SafeMath.mulSaturating(inv.batches(), loop.iterations);
                accumulateCatalysts(cone, inner, totalBatches, cumDur, maxDurByRes, minPresence);
            }
        }
        for (var e : cumDur.entrySet()) {
            int cu = e.getKey();
            int maxDur = maxDurByRes.getOrDefault(cu, 1);
            long tools = SafeMath.ceilDiv(e.getValue(), Math.max(1, maxDur));
            minPresence.merge(cu, tools, Math::max);
        }

        for (var e : minPresence.entrySet()) {
            int cu = e.getKey();
            long req = e.getValue();
            long have = ws.netAvailableBeforeLoops(cu);
            if (have >= req) continue;
            long missing = req - have;

            // Try acquire/line first if direct, else solve masked sub-LP (masking recipes needing cu as catalyst).
            long acqCap = remainingAcquireCap(cone, ws, cu);
            if (cone.bestLine[cu] != null) {
                ws.linePullAmounts[cu] = SafeMath.addSaturating(ws.linePullAmounts[cu], missing);
                continue;
            }
            Set<Integer> catMask = new HashSet<>(baseOpts.maskedLocalRecipes());
            for (int r = 0; r < cone.recipeCount; r++) {
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                        if (cone.lpCatCandRes[i] == cu) {
                            catMask.add(r);
                            break;
                        }
                    }
                }
            }
            Map<Integer, Long> cDemand = Map.of(cu, missing);
            Map<Integer, Long> remStock = new HashMap<>();
            for (int u = 0; u < ws.availStock.length; u++) {
                long free = ws.freeConsumableStock(u);
                if (free > 0L) remStock.put(u, free);
            }
            ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                catMask,
                baseOpts.allowLastResort(),
                baseOpts.enforcePinnedPreference(),
                cDemand,
                remStock,
                baseOpts.irlsDelta()
            );
            ConeLpBuilder.BuiltConeLp subLp = ConeLpBuilder.build(
                cone,
                ws.request,
                ws.weights,
                ws.meta,
                subOpts,
                ConeLpBuilder.IrlsState.initial
            );
            RevisedSimplexSolver.SolveResult subRes = RevisedSimplexSolver.solve(subLp.problem(), null, budget);
            if (subRes.status() == RevisedSimplexSolver.Status.optimal) {
                WorkspaceCheckpoint cp = ws.checkpoint();
                SubSolveOutcome sub = assembleSubproblem(subLp, subRes, cDemand, ws, budget, 1, false);
                if (sub.ok) {
                    registerNewUnownedMachines(ws, ws.guidance);
                    continue;
                }
                ws.restore(cp);
            }
            if (acqCap >= missing) {
                ws.acquireAmounts[cu] = SafeMath.addSaturating(ws.acquireAmounts[cu], missing);
                continue;
            }
            ws.failureReasons.put(cone.resKeys[cu], ErrorCodes.errMissingCatalyst);
            return false;
        }
        return true;
    }

    private static void accumulateCatalysts(
        ConeModel cone,
        ActiveUse au,
        long batches,
        Map<Integer, Long> cumDur,
        Map<Integer, Integer> maxDurByRes,
        Map<Integer, Long> minPresence
    ) {
        int catS = cone.catStart[au.localRecipe];
        for (int ci = 0; ci < au.catBindings.length; ci++) {
            int cpos = catS + ci;
            int cu = au.catBindings[ci];
            int dur = cone.catDurCost[cpos];
            int maxDur = cone.catMaxDur[cpos];
            if (dur > 0 && maxDur > 0) {
                long stepDur = SafeMath.mulSaturating(batches, dur);
                cumDur.merge(cu, stepDur, SafeMath::addSaturating);
                maxDurByRes.merge(cu, maxDur, Math::min);
            } else {
                minPresence.merge(cu, 1L, Math::max);
            }
        }
    }

    private static ScheduleOutcome finalizePlan(AssemblyWorkspace ws, String strategyLabel) {
        ConeModel cone = ws.cone;
        PlanningRequest request = ws.request;
        FacilitySnapshot fac = ws.facilities;
        CostMetadataProvider meta = ws.meta;

        // Determine which resources are crafted by craft/cycle steps (for ConvertStep classification).
        Set<Integer> craftedResources = new HashSet<>();
        for (CommittedCraft cc : ws.committedCrafts) {
            craftedResources.addAll(cc.use.outputsPerBatch.keySet());
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (var e : loop.netDelta.entrySet()) {
                if (e.getValue() > 0L) craftedResources.add(e.getKey());
            }
        }

        // 1. Collect all StepNodes.
        List<FinalNode> nodes = new ArrayList<>();
        for (int u = 0; u < cone.nodeCount; u++) {
            if (ws.acquireAmounts[u] > 0L) {
                nodes.add(new FinalNode(NodeKind.acquire, u, null, null, null, null, 0, "A:" + cone.resKeys[u].canonicalKey()));
            }
            if (ws.linePullAmounts[u] > 0L) {
                nodes.add(new FinalNode(NodeKind.linePull, u, null, null, null, null, 0, "L:" + cone.resKeys[u].canonicalKey()));
            }
        }
        for (var e : ws.setupLines.entrySet()) {
            SetupLineMeta sm = e.getValue();
            nodes.add(
                new FinalNode(
                    NodeKind.setupLine,
                    -1,
                    sm.primaryMachine,
                    sm.systemId,
                    null,
                    null,
                    0,
                    "S:" + sm.systemId.toString()
                )
            );
        }
        for (var e : ws.provisionedMachines.entrySet()) {
            MachineEntry m = e.getKey();
            int mu = m.contentKey().map(cone::localRes).orElse(-1);
            int psi = (!ws.playerPreparedMachines.contains(m) && mu >= 0) ? Math.min(1000, cone.tier[mu]) : 0;
            nodes.add(new FinalNode(NodeKind.provision, mu, m, null, null, null, psi, "P:" + m.canonicalKey()));
        }
        for (int i = 0; i < ws.committedCrafts.size(); i++) {
            CommittedCraft cc = ws.committedCrafts.get(i);
            int r = cc.use.localRecipe;
            CompiledRecipe rec = cone.recObjects[r];
            boolean isConvert = rec.isReversibleConversion()
                    && cone.isConvertActive(r)
                    && cc.use.slotBindings.length == 1
                    && !craftedResources.contains(cc.use.slotBindings[0]);
            NodeKind kind = isConvert ? NodeKind.convert : NodeKind.craft;
            int psi = Math.max(1, cone.recPsi[r] < ConeModel.infTier ? cone.recPsi[r] : 1);
            String key = (isConvert ? "V:" : "C:") + rec.key().shortString() + "#" + i;
            nodes.add(new FinalNode(kind, r, null, null, cc, null, psi, key));
        }
        for (int i = 0; i < ws.committedLoops.size(); i++) {
            CommittedLoop loop = ws.committedLoops.get(i);
            int psi = 1;
            for (var e : loop.netDelta.entrySet()) {
                if (e.getValue() > 0L && cone.tier[e.getKey()] < ConeModel.infTier) {
                    psi = Math.max(psi, cone.tier[e.getKey()]);
                }
            }
            nodes.add(new FinalNode(NodeKind.cycleLoop, -1, null, null, null, loop, psi, "Y:" + i));
        }

        // 2. Build dependency DAG with cyclic-machine detachment and redundant-byproduct edge breaking if needed.
        int mCount = nodes.size();
        Set<Long> ignoredProducerEdges = new HashSet<>();
        for (int detachAttempt = 0; detachAttempt < 32; detachAttempt++) {
            @SuppressWarnings("unchecked")
            Set<Integer>[] succ = (Set<Integer>[]) new Set<?>[mCount];
            @SuppressWarnings("unchecked")
            Set<Integer>[] pred = (Set<Integer>[]) new Set<?>[mCount];
            for (int i = 0; i < mCount; i++) {
                succ[i] = new TreeSet<>();
                pred[i] = new TreeSet<>();
            }
            int[] indeg = new int[mCount];

            Map<Integer, List<Integer>> producersOf = new HashMap<>();
            Map<Integer, List<Integer>> consumersOf = new HashMap<>();
            Map<Integer, List<Integer>> presenceNeedsOf = new HashMap<>();
            Map<MachineEntry, Integer> machineProvider = new HashMap<>();
            Map<MachineEntry, List<Integer>> machineWaiters = new HashMap<>();
            Map<Namespace, Integer> systemLineProvider = new HashMap<>();
            Map<Namespace, List<Integer>> systemLineWaiters = new HashMap<>();

            for (int i = 0; i < mCount; i++) {
                FinalNode nd = nodes.get(i);
                switch (nd.kind) {
                    case acquire, linePull -> producersOf.computeIfAbsent(nd.localId, ignored -> new ArrayList<>(2)).add(i);
                    case setupLine -> {
                        Namespace sysId = Objects.requireNonNull(nd.systemId);
                        systemLineProvider.putIfAbsent(sysId, i);
                        if (nd.machine != null) {
                            machineProvider.putIfAbsent(nd.machine, i);
                        }
                    }
                    case provision -> {
                        MachineEntry m = Objects.requireNonNull(nd.machine);
                        machineProvider.putIfAbsent(m, i);
                        if (!ws.playerPreparedMachines.contains(m) && nd.localId >= 0) {
                            consumersOf.computeIfAbsent(nd.localId, ignored -> new ArrayList<>(2)).add(i);
                        }
                    }
                    case convert, craft -> {
                        CommittedCraft cc = Objects.requireNonNull(nd.craft);
                        for (int iu : cc.use.inputsPerBatch.keySet()) {
                            consumersOf.computeIfAbsent(iu, ignored -> new ArrayList<>(2)).add(i);
                        }
                        if (nd.kind == NodeKind.craft) {
                            for (int cu : cc.use.catBindings) {
                                consumersOf.computeIfAbsent(cu, ignored -> new ArrayList<>(2)).add(i);
                                presenceNeedsOf.computeIfAbsent(cu, ignored -> new ArrayList<>(2)).add(i);
                            }
                            if (cc.use.chosenMachine != null) {
                                machineWaiters.computeIfAbsent(cc.use.chosenMachine, ignored -> new ArrayList<>(2)).add(i);
                            }
                            Namespace sysId = cone.recObjects[cc.use.localRecipe].key().systemId();
                            if (ws.setupLines.containsKey(sysId)) {
                                systemLineWaiters.computeIfAbsent(sysId, ignored -> new ArrayList<>(2)).add(i);
                            }
                        }
                        for (int ou : cc.use.outputsPerBatch.keySet()) {
                            producersOf.computeIfAbsent(ou, ignored -> new ArrayList<>(2)).add(i);
                        }
                    }
                    case cycleLoop -> {
                        CommittedLoop loop = Objects.requireNonNull(nd.loop);
                        for (var e : loop.netDelta.entrySet()) {
                            if (e.getValue() > 0L) {
                                producersOf.computeIfAbsent(e.getKey(), ignored -> new ArrayList<>(2)).add(i);
                            } else if (e.getValue() < 0L) {
                                consumersOf.computeIfAbsent(e.getKey(), ignored -> new ArrayList<>(2)).add(i);
                            }
                        }
                        for (int su : loop.workingSeeds.keySet()) {
                            consumersOf.computeIfAbsent(su, ignored -> new ArrayList<>(2)).add(i);
                            presenceNeedsOf.computeIfAbsent(su, ignored -> new ArrayList<>(2)).add(i);
                        }
                        for (ActiveUse inner : loop.uses) {
                            for (int cu : inner.catBindings) {
                                consumersOf.computeIfAbsent(cu, ignored -> new ArrayList<>(2)).add(i);
                                presenceNeedsOf.computeIfAbsent(cu, ignored -> new ArrayList<>(2)).add(i);
                            }
                            if (inner.chosenMachine != null) {
                                machineWaiters.computeIfAbsent(inner.chosenMachine, ignored -> new ArrayList<>(2)).add(i);
                            }
                            Namespace sysId = cone.recObjects[inner.localRecipe].key().systemId();
                            if (ws.setupLines.containsKey(sysId)) {
                                systemLineWaiters.computeIfAbsent(sysId, ignored -> new ArrayList<>(2)).add(i);
                            }
                        }
                    }
                }
            }

            // Connect producers -> consumers (avoiding self-loops and explicitly broken redundant byproduct edges).
            for (var e : producersOf.entrySet()) {
                List<Integer> cons = consumersOf.get(e.getKey());
                if (cons == null) continue;
                for (int p : e.getValue()) {
                    for (int c : cons) {
                        if (p == c) continue;
                        long edgeKey = (((long) p) << 32) | (c & 0xFFFFFFFFL);
                        if (ignoredProducerEdges.contains(edgeKey)) continue;
                        if (succ[p].add(c)) {
                            pred[c].add(p);
                            indeg[c]++;
                        }
                    }
                }
            }
            for (var e : machineWaiters.entrySet()) {
                Integer prov = machineProvider.get(e.getKey());
                if (prov == null) continue;
                for (int c : e.getValue()) {
                    if (prov != c && succ[prov].add(c)) {
                        pred[c].add(prov);
                        indeg[c]++;
                    }
                }
            }
            for (var e : systemLineWaiters.entrySet()) {
                Integer prov = systemLineProvider.get(e.getKey());
                if (prov == null) continue;
                for (int c : e.getValue()) {
                    if (prov != c && succ[prov].add(c)) {
                        pred[c].add(prov);
                        indeg[c]++;
                    }
                }
            }

            // 3. Presence-aware Kahn sort.
            List<Integer> order = runPresenceAwareKahn(ws, nodes, succ, indeg, presenceNeedsOf);
            if (order.size() != mCount) {
                boolean detached = false;
                boolean[] inOrder = new boolean[mCount];
                for (int idx : order) inOrder[idx] = true;
                for (int i = 0; i < mCount; i++) {
                    if (!inOrder[i]
                            && nodes.get(i).kind == NodeKind.provision
                            && !ws.playerPreparedMachines.contains(nodes.get(i).machine)) {
                        ws.playerPreparedMachines.add(Objects.requireNonNull(nodes.get(i).machine));
                        detached = true;
                        break;
                    }
                }
                if (detached) continue;
                // Break redundant byproduct-to-upstream-consumer edge when another supply (stock/acquire/line/producer)
                // already feeds the resource, and let replayAndMaterialize strictly verify FIFO conservation.
                boolean brokeEdge = false;
                for (var e : producersOf.entrySet()) {
                    int resU = e.getKey();
                    List<Integer> prods = e.getValue();
                    List<Integer> cons = consumersOf.get(resU);
                    if (cons == null) continue;
                    boolean hasAlternativeSupply = ws.initialStock[resU] > 0L
                            || ws.acquireAmounts[resU] > 0L
                            || ws.linePullAmounts[resU] > 0L
                            || prods.size() > 1;
                    if (!hasAlternativeSupply) continue;
                    for (int p : prods) {
                        if (inOrder[p]) continue;
                        FinalNode pn = nodes.get(p);
                        if (pn.kind != NodeKind.craft && pn.kind != NodeKind.convert && pn.kind != NodeKind.cycleLoop) {
                            continue;
                        }
                        for (int c : cons) {
                            if (inOrder[c] || p == c || !succ[p].contains(c)) continue;
                            long edgeKey = (((long) p) << 32) | (c & 0xFFFFFFFFL);
                            if (ignoredProducerEdges.add(edgeKey)) {
                                brokeEdge = true;
                                break;
                            }
                        }
                        if (brokeEdge) break;
                    }
                    if (brokeEdge) break;
                }
                if (brokeEdge) continue;
                return ScheduleOutcome.failed(Map.of(request.targets().get(0).resource(), "SCHEDULER_CYCLE"));
            }

            // 4. Materialize PlanSteps and replay strict Two-Pool FIFO ledger.
            ScheduleOutcome builtPlan = replayAndMaterialize(ws, nodes, order, pred, fac, meta, strategyLabel);
            if (builtPlan.plan != null) {
                return builtPlan;
            }
            return builtPlan;
        }
        return ScheduleOutcome.failed(Map.of(request.targets().get(0).resource(), "SCHEDULER_DETACH_LIMIT"));
    }

    private static List<Integer> runPresenceAwareKahn(
        AssemblyWorkspace ws,
        List<FinalNode> nodes,
        Set<Integer>[] succ,
        int[] indeg,
        Map<Integer, List<Integer>> presenceNeedsOf
    ) {
        int mCount = nodes.size();
        PriorityQueue<Integer> ready = new PriorityQueue<>((a, b) -> compareNodes(nodes.get(a), nodes.get(b)));
        for (int i = 0; i < mCount; i++) {
            if (indeg[i] == 0) ready.add(i);
        }
        long[] simStock = ws.initialStock.clone();
        boolean[] scheduled = new boolean[mCount];
        List<Integer> order = new ArrayList<>(mCount);
        List<Integer> deferred = new ArrayList<>();

        while (!ready.isEmpty() || !deferred.isEmpty()) {
            int idx;
            boolean forced = false;
            if (!ready.isEmpty()) {
                idx = ready.poll();
            } else {
                deferred.sort((a, b) -> compareNodes(nodes.get(a), nodes.get(b)));
                idx = deferred.remove(0);
                forced = true;
            }
            if (!forced && wouldStarvePendingPresence(ws, nodes.get(idx), idx, simStock, presenceNeedsOf, scheduled)) {
                deferred.add(idx);
                continue;
            }
            scheduled[idx] = true;
            order.add(idx);
            advanceSimStock(ws, nodes.get(idx), simStock);
            for (int nxt : succ[idx]) {
                if (--indeg[nxt] == 0) {
                    ready.add(nxt);
                }
            }
        }
        return order;
    }

    private static ScheduleOutcome replayAndMaterialize(
        AssemblyWorkspace ws,
        List<FinalNode> nodes,
        List<Integer> order,
        Set<Integer>[] pred,
        FacilitySnapshot fac,
        CostMetadataProvider meta,
        String strategyLabel
    ) {
        ConeModel cone = ws.cone;
        PlanningRequest request = ws.request;
        int mCount = nodes.size();
        boolean ignoreStock = request.profile().modifiers().stockMode() == PreferenceModifiers.StockReferenceMode.ignore;

        String[] stepIds = new String[mCount];
        for (int pos = 0; pos < mCount; pos++) {
            stepIds[order.get(pos)] = String.format("s%03d", pos + 1);
        }

        Map<ComponentStackKey, Long> initialBefore = ignoreStock
                ? new TreeMap<>()
                : new TreeMap<>(request.context().inventory().allUsable());
        Map<ComponentStackKey, Long> initialPool = new TreeMap<>(initialBefore);
        Map<ComponentStackKey, Deque<FifoBatch>> producedPool = new TreeMap<>();

        List<PlanStep> planSteps = new ArrayList<>(mCount);
        Map<ComponentStackKey, Long> totalAcquired = new TreeMap<>();
        Map<MachineEntry, Integer> totalMachinesProv = new TreeMap<>(MachineEntry.comparator);
        Set<String> linesUsed = new TreeSet<>();
        Set<ComponentStackKey> catalystsReq = new TreeSet<>();

        for (int pos = 0; pos < mCount; pos++) {
            int ni = order.get(pos);
            FinalNode nd = nodes.get(ni);
            String sid = stepIds[ni];
            List<String> deps = new ArrayList<>(pred[ni].size());
            for (int p : pred[ni]) {
                deps.add(stepIds[p]);
            }
            deps.sort(String::compareTo);

            switch (nd.kind) {
                case acquire -> {
                    int u = nd.localId;
                    ComponentStackKey rk = cone.resKeys[u];
                    long amt = ws.acquireAmounts[u];
                    AcquisitionOption opt = cone.acquireOption[u];
                    AcquisitionKind kind = (cone.freeBase[u] || opt == null)
                            ? AcquisitionKind.baseSupply
                            : opt.kind();
                    CostVector sc = opt != null
                            ? StepCosts.acquireCost(rk, opt, amt, cone.freeBase[u])
                            : StepCosts.freeBaseCost;
                    String tripEp = (opt != null && !cone.freeBase[u]) ? opt.tripEpisodeId() : "";
                    double fixedTrip = (opt != null && !cone.freeBase[u] && kind == AcquisitionKind.manualGather)
                            ? opt.fixedTripHumanSeconds()
                            : 0.0;
                    planSteps.add(new AcquireStep(sid, deps, rk, amt, kind, sc, tripEp, fixedTrip));
                    produceFifo(producedPool, rk, amt, sid);
                    totalAcquired.merge(rk, amt, SafeMath::addSaturating);
                }
                case linePull -> {
                    int u = nd.localId;
                    ComponentStackKey rk = cone.resKeys[u];
                    long amt = ws.linePullAmounts[u];
                    AutomatedLine line = Objects.requireNonNull(cone.bestLine[u]);
                    CostVector sc = StepCosts.linePullCost(line, amt);
                    planSteps.add(new LinePullStep(sid, deps, line.lineId(), rk, amt, sc));
                    produceFifo(producedPool, rk, amt, sid);
                    linesUsed.add(line.lineId());
                }
                case setupLine -> {
                    Namespace sysId = Objects.requireNonNull(nd.systemId);
                    SetupLineMeta sm = Objects.requireNonNull(ws.setupLines.get(sysId));
                    CostVector sc = StepCosts.setupLineCost(sm.systemId, sm.systemTags, sm.capability, meta);
                    planSteps.add(new SetupLineStep(sid, deps, sm.systemId, sm.primaryMachine, sm.targetOutput, sc));
                }
                case provision -> {
                    MachineEntry m = Objects.requireNonNull(nd.machine);
                    ProvisionMeta pm = Objects.requireNonNull(ws.provisionedMachines.get(m));
                    boolean craftedFromStock = !ws.playerPreparedMachines.contains(m);
                    if (craftedFromStock) {
                        Optional<ComponentStackKey> mkOpt = m.contentKey();
                        if (mkOpt.isEmpty() || !consumeFifo(producedPool, initialPool, mkOpt.get(), 1L)) {
                            craftedFromStock = false;
                        }
                    }
                    CostVector sc = StepCosts.provisionMachineCost(m, pm.systemId, pm.systemTags, 1, meta);
                    planSteps.add(
                        new ProvisionMachineStep(
                            sid,
                            deps,
                            m,
                            Optional.ofNullable(pm.capability),
                            1,
                            craftedFromStock,
                            sc
                        )
                    );
                    totalMachinesProv.merge(m, 1, Integer::sum);
                }
                case convert -> {
                    CommittedCraft cc = Objects.requireNonNull(nd.craft);
                    int r = cc.use.localRecipe;
                    CompiledRecipe rec = cone.recObjects[r];
                    Map<Integer, SlotBinding> bindings = buildSlotBindings(cone, cc.use);
                    for (InputSlot slot : rec.inputs()) {
                        ComponentStackKey chosen = Objects.requireNonNull(bindings.get(slot.slotIndex())).chosenResource();
                        long need = SafeMath.mulSaturating(cc.batches, slot.amountPerBatch());
                        if (!consumeFifo(producedPool, initialPool, chosen, need)) {
                            return ScheduleOutcome.failed(Map.of(chosen, ErrorCodes.errNegativeStock));
                        }
                    }
                    for (OutputSlot out : rec.outputs()) {
                        produceFifo(producedPool, out.resource(), SafeMath.mulSaturating(cc.batches, out.amountPerBatch()), sid);
                    }
                    planSteps.add(new ConvertStep(sid, deps, rec.key(), cc.batches, bindings, StepCosts.convertCost));
                }
                case craft -> {
                    CommittedCraft cc = Objects.requireNonNull(nd.craft);
                    int r = cc.use.localRecipe;
                    CompiledRecipe rec = cone.recObjects[r];
                    Map<Integer, SlotBinding> bindings = buildSlotBindings(cone, cc.use);
                    Map<Integer, ComponentStackKey> catBindings = buildCatBindings(cone, cc.use);
                    for (CatalystSlot cat : rec.catalysts()) {
                        ComponentStackKey ck = Objects.requireNonNull(catBindings.get(cat.slotIndex()));
                        catalystsReq.add(ck);
                    }
                    for (InputSlot slot : rec.inputs()) {
                        ComponentStackKey chosen = Objects.requireNonNull(bindings.get(slot.slotIndex())).chosenResource();
                        long need = SafeMath.mulSaturating(cc.batches, slot.amountPerBatch());
                        if (!consumeFifo(producedPool, initialPool, chosen, need)) {
                            return ScheduleOutcome.failed(Map.of(chosen, ErrorCodes.errNegativeStock));
                        }
                    }
                    for (OutputSlot out : rec.outputs()) {
                        produceFifo(producedPool, out.resource(), SafeMath.mulSaturating(cc.batches, out.amountPerBatch()), sid);
                    }
                    Optional<MachineEntry> chosenM = Optional.ofNullable(cc.use.chosenMachine);
                    boolean auto = fac.automatedRecipe(rec.key()).isPresent()
                            || ws.automatedSystems.contains(rec.key().systemId());
                    CostVector sc = StepCosts.craftCost(rec, cc.batches, chosenM, auto, fac, meta);
                    planSteps.add(new CraftStep(sid, deps, rec.key(), cc.batches, chosenM, auto, bindings, catBindings, sc));
                }
                case cycleLoop -> {
                    CommittedLoop loop = Objects.requireNonNull(nd.loop);
                    Map<ComponentStackKey, Long> seedMap = new TreeMap<>();
                    for (var se : loop.workingSeeds.entrySet()) {
                        ComponentStackKey sk = cone.resKeys[se.getKey()];
                        seedMap.put(sk, se.getValue());
                        if (totalFifo(producedPool, initialPool, sk) < se.getValue()) {
                            return ScheduleOutcome.failed(Map.of(sk, ErrorCodes.errMissingCycleSeed));
                        }
                    }
                    List<CraftStep> template = new ArrayList<>(loop.order.size());
                    for (int k = 0; k < loop.order.size(); k++) {
                        BootstrapSeedAnalyzer.TemplateInvocation inv = loop.order.get(k);
                        ActiveUse inner = loop.uses.get(inv.stepIndex());
                        CompiledRecipe rec = cone.recObjects[inner.localRecipe];
                        Map<Integer, SlotBinding> ib = buildSlotBindings(cone, inner);
                        Map<Integer, ComponentStackKey> icb = buildCatBindings(cone, inner);
                        for (CatalystSlot cat : rec.catalysts()) {
                            catalystsReq.add(Objects.requireNonNull(icb.get(cat.slotIndex())));
                        }
                        Optional<MachineEntry> machOpt = Optional.ofNullable(inner.chosenMachine);
                        boolean auto = fac.automatedRecipe(rec.key()).isPresent()
                                || ws.automatedSystems.contains(rec.key().systemId());
                        CostVector icost = StepCosts.craftCost(rec, inv.batches(), machOpt, auto, fac, meta);
                        template.add(
                            new CraftStep(
                                sid + "_inner_" + k,
                                List.of(),
                                rec.key(),
                                inv.batches(),
                                machOpt,
                                auto,
                                ib,
                                icb,
                                icost
                            )
                        );
                    }
                    Map<ComponentStackKey, Long> deltaMap = new TreeMap<>();
                    for (var de : loop.netDelta.entrySet()) {
                        ComponentStackKey rk = cone.resKeys[de.getKey()];
                        long d = de.getValue();
                        deltaMap.put(rk, d);
                        if (d < 0L) {
                            long need = SafeMath.mulSaturating(loop.iterations, -d);
                            if (!consumeFifo(producedPool, initialPool, rk, need)) {
                                return ScheduleOutcome.failed(Map.of(rk, ErrorCodes.errCycleInsufficientReagent));
                            }
                        } else if (d > 0L) {
                            produceFifo(producedPool, rk, SafeMath.mulSaturating(loop.iterations, d), sid);
                        }
                    }
                    CompiledCycleMacroKey macroKey = canonicalDynamicMacroKey(template);
                    CostVector loopCost = StepCosts.cycleLoopCost(template, loop.iterations);
                    planSteps.add(
                        new CycleLoopStep(sid, deps, macroKey, loop.iterations, seedMap, template, deltaMap, loopCost)
                    );
                }
            }
        }

        // Consume targets from produced pool first, then initial pool.
        for (TargetDemand td : request.targets()) {
            if (!consumeFifo(producedPool, initialPool, td.resource(), td.amount())) {
                return ScheduleOutcome.failed(Map.of(td.resource(), ErrorCodes.errGoalNotMet));
            }
        }

        // Build exact surplusByproducts from remaining produced pool batches.
        List<ByproductEntry> surplus = new ArrayList<>();
        for (var e : producedPool.entrySet()) {
            for (FifoBatch batch : e.getValue()) {
                if (batch.amount > 0L) {
                    surplus.add(new ByproductEntry(e.getKey(), batch.amount, batch.stepId));
                }
            }
        }

        Map<ComponentStackKey, Long> consumedInv = new TreeMap<>();
        for (var e : initialBefore.entrySet()) {
            long rem = initialPool.getOrDefault(e.getKey(), 0L);
            long used = e.getValue() - rem;
            if (used > 0L) {
                consumedInv.put(e.getKey(), used);
            }
        }

        PreparationSummary prep = new PreparationSummary(
            new StockLedger(consumedInv),
            new StockLedger(totalAcquired),
            totalMachinesProv,
            List.copyOf(linesUsed),
            List.copyOf(catalystsReq)
        );
        CostVector totalCost = PlanCosts.aggregate(planSteps);
        ProductionPlan temp = new ProductionPlan(
            "tmp",
            strategyLabel,
            planSteps,
            prep,
            surplus,
            totalCost,
            pendingCert
        );
        String planId = "plan-" + strategyLabel + "-"
                + Long.toHexString(Fnv1a64.hashUtf8(DiverseParetoSelector.structuralKey(temp)));
        return ScheduleOutcome.ok(
            new ProductionPlan(planId, strategyLabel, planSteps, prep, surplus, totalCost, pendingCert)
        );
    }

    /**
     * Deterministic canonical dynamic macro key hashing recipe keys, multipliers, slot bindings, and
     * catalyst bindings so Tag-variant loops remain distinct in Pareto deduplication.
     */
    public static CompiledCycleMacroKey canonicalDynamicMacroKey(List<CraftStep> template) {
        long h = Fnv1a64.initial();
        h = Fnv1a64.mixString(h, "LP_CYCLE:");
        h = Fnv1a64.mixLong(h, template.size());
        for (CraftStep cs : template) {
            CompiledRecipeKey rk = cs.recipeKey();
            h = Fnv1a64.mixByte(h, '|');
            h = Fnv1a64.mixString(h, rk.systemId().toString());
            h = Fnv1a64.mixByte(h, ':');
            h = Fnv1a64.mixString(h, rk.explicitRecipeId().map(ResourceLocation::toString).orElse(""));
            h = Fnv1a64.mixByte(h, '#');
            h = Fnv1a64.mixLong(h, rk.structuralHash64());
            h = Fnv1a64.mixByte(h, '*');
            h = Fnv1a64.mixLong(h, cs.batches());
            for (var sb : cs.slotBindings().entrySet()) {
                h = Fnv1a64.mixByte(h, ',');
                h = Fnv1a64.mixLong(h, sb.getKey());
                h = Fnv1a64.mixByte(h, '=');
                h = Fnv1a64.mixString(h, sb.getValue().chosenResource().canonicalKey());
            }
            for (var cb : cs.catalystBindings().entrySet()) {
                h = Fnv1a64.mixByte(h, ';');
                h = Fnv1a64.mixLong(h, cb.getKey());
                h = Fnv1a64.mixByte(h, '=');
                h = Fnv1a64.mixString(h, cb.getValue().canonicalKey());
            }
        }
        return new CompiledCycleMacroKey(
            DefaultPlanVerifier.dynamicCycleMacroPrefix + "c" + template.size() + ":" + Long.toHexString(h)
        );
    }

    private static List<ActiveUse> extractActiveUses(
        ConeLpBuilder.BuiltConeLp built,
        double[] primal,
        double activeTol,
        List<PoolRoute>[] poolRoutes,
        long[] availStock
    ) {
        ConeModel cone = built.cone();
        ConeLpBuilder.ColumnMeta[] cols = built.columns();
        int[] slotToPool = built.slotToTagPool();
        int[] catSlotToPool = built.catSlotToTagPool();

        // Coalesce multi-machine columns of the same local recipe first.
        Map<Integer, Double> flowByRecipe = new LinkedHashMap<>();
        Map<Integer, MachineEntry> machByRecipe = new HashMap<>();
        for (int j = 0; j < cols.length; j++) {
            double x = primal[j];
            if (x <= activeTol || cols[j].kind() != ConeLpBuilder.ColumnKind.recipe) continue;
            int r = cols[j].primaryId();
            flowByRecipe.merge(r, x, Double::sum);
            if (cols[j].chosenMachine() != null) {
                machByRecipe.putIfAbsent(r, cols[j].chosenMachine());
            }
        }

        List<ActiveUse> out = new ArrayList<>(flowByRecipe.size());
        for (var e : flowByRecipe.entrySet()) {
            int r = e.getKey();
            double totalFlow = e.getValue();
            int inS = cone.inStart[r], inE = cone.inStart[r + 1];
            int catS = cone.catStart[r], catE = cone.catStart[r + 1];
            int inCount = inE - inS;
            int catCount = catE - catS;

            int[] catBinds = new int[catCount];
            for (int ci = 0; ci < catCount; ci++) {
                int cpos = catS + ci;
                int poolIdx = catSlotToPool[cpos];
                if (poolIdx >= 0 && !poolRoutes[poolIdx].isEmpty()) {
                    catBinds[ci] = poolRoutes[poolIdx].get(0).candRes;
                } else {
                    int cs = cone.lpCatCandStart[cpos], ce = cone.lpCatCandStart[cpos + 1];
                    int pick = cone.lpCatCandRes[cs];
                    for (int i = cs; i < ce; i++) {
                        int cu = cone.lpCatCandRes[i];
                        if (availStock[cu] > 0L) {
                            pick = cu;
                            break;
                        }
                        if (cone.tier[cu] < cone.tier[pick]) {
                            pick = cu;
                        }
                    }
                    catBinds[ci] = pick;
                }
            }

            Map<Integer, Long> outs = new TreeMap<>();
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                outs.merge(cone.outRes[oi], cone.outAmount[oi], SafeMath::addSaturating);
            }

            // Decompose multi-candidate Tag pools; split into multiple ActiveUses only if LP truly split a slot.
            double remFlow = totalFlow;
            int splitGuard = 0;
            while (remFlow > activeTol && splitGuard++ < 8) {
                int[] slotBinds = new int[inCount];
                double chunkFlow = remFlow;
                int[] chosenRouteIdx = new int[inCount];
                Arrays.fill(chosenRouteIdx, -1);

                for (int si = 0; si < inCount; si++) {
                    int pos = inS + si;
                    int poolIdx = slotToPool[pos];
                    if (poolIdx < 0) {
                        slotBinds[si] = cone.lpClassRep[cone.lpInClassStart[pos]];
                    } else {
                        List<PoolRoute> routes = poolRoutes[poolIdx];
                        int pickIdx = -1;
                        for (int ri = 0; ri < routes.size(); ri++) {
                            if (routes.get(ri).remaining > activeTol) {
                                pickIdx = ri;
                                break;
                            }
                        }
                        if (pickIdx >= 0) {
                            PoolRoute pr = routes.get(pickIdx);
                            slotBinds[si] = pr.candRes;
                            chosenRouteIdx[si] = pickIdx;
                            double maxBatchesFromRoute = pr.remaining / Math.max(1L, cone.inAmount[pos]);
                            if (maxBatchesFromRoute < chunkFlow - 1e-6 && routes.size() > 1 && splitGuard < 7) {
                                // Only split if there is another positive route remaining in this pool.
                                boolean anotherLeft = false;
                                for (int ri = pickIdx + 1; ri < routes.size(); ri++) {
                                    if (routes.get(ri).remaining > activeTol) {
                                        anotherLeft = true;
                                        break;
                                    }
                                }
                                if (anotherLeft && maxBatchesFromRoute > activeTol) {
                                    chunkFlow = Math.min(chunkFlow, maxBatchesFromRoute);
                                }
                            }
                        } else if (!routes.isEmpty()) {
                            slotBinds[si] = routes.get(0).candRes;
                        } else {
                            slotBinds[si] = cone.lpClassRep[cone.lpInClassStart[pos]];
                        }
                    }
                }

                Map<Integer, Long> ins = new TreeMap<>();
                for (int si = 0; si < inCount; si++) {
                    int pos = inS + si;
                    ins.merge(slotBinds[si], cone.inAmount[pos], SafeMath::addSaturating);
                    int poolIdx = slotToPool[pos];
                    if (poolIdx >= 0 && chosenRouteIdx[si] >= 0) {
                        PoolRoute pr = poolRoutes[poolIdx].get(chosenRouteIdx[si]);
                        pr.remaining = Math.max(0.0, pr.remaining - chunkFlow * cone.inAmount[pos]);
                    }
                }
                out.add(new ActiveUse(r, chunkFlow, slotBinds, catBinds.clone(), ins, outs, machByRecipe.get(r)));
                remFlow -= chunkFlow;
            }
        }
        return out;
    }

    private static List<List<Integer>> computeActiveSccsTopological(
        ConeModel cone,
        List<ActiveUse> uses,
        double[] lpStockFlow,
        double[] lpAcqFlow,
        double[] lpLineFlow,
        AssemblyWorkspace ws
    ) {
        int k = uses.size();
        if (k == 0) return List.of();
        double[] prodFlow = new double[cone.nodeCount];
        double[] consFlow = new double[cone.nodeCount];
        for (int i = 0; i < k; i++) {
            ActiveUse au = uses.get(i);
            for (var e : au.outputsPerBatch.entrySet()) {
                prodFlow[e.getKey()] += au.flow * e.getValue();
            }
            for (var e : au.inputsPerBatch.entrySet()) {
                consFlow[e.getKey()] += au.flow * e.getValue();
            }
        }
        // A resource predominantly supplied by an unlimited external leaf (acquire/line) with only a
        // minor byproduct refund (< 50% of consumption) should not fold an entire DAG into one giant SCC.
        boolean[] suppressByproductBackEdge = new boolean[cone.nodeCount];
        for (int u = 0; u < cone.nodeCount; u++) {
            double extIn = lpAcqFlow[u] + lpLineFlow[u] + lpStockFlow[u];
            if (extIn > 1e-7
                    && prodFlow[u] > 1e-7
                    && consFlow[u] > 1e-7
                    && prodFlow[u] < consFlow[u] * 0.5
                    && (cone.freeBase[u]
                            || cone.bestLine[u] != null
                            || remainingAcquireCap(cone, ws, u) >= SafeMath.saturationLimit / 2L)) {
                suppressByproductBackEdge[u] = true;
            }
        }

        Map<Integer, List<Integer>> consumersOfRes = new HashMap<>();
        for (int i = 0; i < k; i++) {
            ActiveUse au = uses.get(i);
            for (int iu : au.inputsPerBatch.keySet()) {
                if (suppressByproductBackEdge[iu]) continue;
                consumersOfRes.computeIfAbsent(iu, ignored -> new ArrayList<>(2)).add(i);
            }
            for (int cu : au.catBindings) {
                consumersOfRes.computeIfAbsent(cu, ignored -> new ArrayList<>(2)).add(i);
            }
        }
        @SuppressWarnings("unchecked")
        List<Integer>[] adj = (List<Integer>[]) new List<?>[k];
        for (int i = 0; i < k; i++) {
            TreeSet<Integer> nexts = new TreeSet<>();
            for (int ou : uses.get(i).outputsPerBatch.keySet()) {
                List<Integer> cons = consumersOfRes.get(ou);
                if (cons != null) {
                    nexts.addAll(cons);
                }
            }
            adj[i] = new ArrayList<>(nexts);
        }

        // Standard iterative Tarjan SCC.
        int[] index = new int[k];
        Arrays.fill(index, -1);
        int[] low = new int[k];
        boolean[] onStack = new boolean[k];
        int[] tarjanStack = new int[k];
        int tTop = 0;
        int curIndex = 0;
        List<List<Integer>> sccsRevTopo = new ArrayList<>();

        int[] callNode = new int[k];
        int[] callEdge = new int[k];
        for (int start = 0; start < k; start++) {
            if (index[start] != -1) continue;
            int cTop = 0;
            callNode[0] = start;
            callEdge[0] = 0;
            index[start] = low[start] = curIndex++;
            tarjanStack[tTop++] = start;
            onStack[start] = true;

            while (cTop >= 0) {
                int v = callNode[cTop];
                int ei = callEdge[cTop];
                List<Integer> outs = adj[v];
                if (ei < outs.size()) {
                    callEdge[cTop] = ei + 1;
                    int w = outs.get(ei);
                    if (index[w] == -1) {
                        index[w] = low[w] = curIndex++;
                        tarjanStack[tTop++] = w;
                        onStack[w] = true;
                        cTop++;
                        callNode[cTop] = w;
                        callEdge[cTop] = 0;
                    } else if (onStack[w]) {
                        low[v] = Math.min(low[v], index[w]);
                    }
                } else {
                    if (low[v] == index[v]) {
                        List<Integer> comp = new ArrayList<>();
                        while (true) {
                            int w = tarjanStack[--tTop];
                            onStack[w] = false;
                            comp.add(w);
                            if (w == v) break;
                        }
                        comp.sort(Integer::compareTo);
                        sccsRevTopo.add(comp);
                    }
                    cTop--;
                    if (cTop >= 0) {
                        int parent = callNode[cTop];
                        low[parent] = Math.min(low[parent], low[v]);
                    }
                }
            }
        }
        Collections.reverse(sccsRevTopo);
        return sccsRevTopo;
    }

    private static boolean hasSelfDependency(ConeModel cone, ActiveUse au) {
        for (int ou : au.outputsPerBatch.keySet()) {
            if (au.inputsPerBatch.containsKey(ou)) {
                return true;
            }
            for (int cu : au.catBindings) {
                if (cu == ou) {
                    return true;
                }
            }
        }
        if (cone.graph instanceof IndexedRecipeGraph ig) {
            return !ig.selfAmplifyingSeedsOf(cone.recCompactId[au.localRecipe]).isEmpty();
        }
        return false;
    }

    private record DupeCheckResult(List<Integer> offendingLocalRecipes, boolean conservedContainerOnly) {
        static final DupeCheckResult none = new DupeCheckResult(List.of(), false);
    }

    private static DupeCheckResult detectDupeInScc(
        ConeModel cone,
        List<ActiveUse> activeUses,
        List<Integer> scc,
        @Nullable WorkBudget budget
    ) {
        int k = scc.size();
        Map<Integer, Integer> resToRow = new LinkedHashMap<>();
        @SuppressWarnings("unchecked")
        Map<Integer, Double>[] colMaps = (Map<Integer, Double>[]) new Map<?, ?>[k];

        for (int i = 0; i < k; i++) {
            ActiveUse au = activeUses.get(scc.get(i));
            Map<Integer, Double> col = new LinkedHashMap<>();
            for (var e : au.inputsPerBatch.entrySet()) {
                int row = resToRow.computeIfAbsent(e.getKey(), ignored -> resToRow.size());
                col.merge(row, -(double) e.getValue(), Double::sum);
            }
            for (var e : au.outputsPerBatch.entrySet()) {
                int row = resToRow.computeIfAbsent(e.getKey(), ignored -> resToRow.size());
                col.merge(row, (double) e.getValue(), Double::sum);
            }
            // Include degrading tool wear as real consumption so tool-consuming loops are not flagged as free.
            int catS = cone.catStart[au.localRecipe];
            for (int ci = 0; ci < au.catBindings.length; ci++) {
                int cpos = catS + ci;
                if (cone.catDurCost[cpos] > 0 && cone.catMaxDur[cpos] > 0) {
                    int row = resToRow.computeIfAbsent(au.catBindings[ci], ignored -> resToRow.size());
                    col.merge(row, -((double) cone.catDurCost[cpos] / (double) cone.catMaxDur[cpos]), Double::sum);
                }
            }
            colMaps[i] = col;
        }

        int mRows = resToRow.size();
        int nnz = 0;
        for (int i = 0; i < k; i++) {
            for (double v : colMaps[i].values()) {
                if (Math.abs(v) > 1e-12) nnz++;
            }
        }
        int[] colStart = new int[k + 1];
        int[] rowIdx = new int[nnz];
        double[] values = new double[nnz];
        int cur = 0;
        for (int i = 0; i < k; i++) {
            colStart[i] = cur;
            for (var e : colMaps[i].entrySet()) {
                if (Math.abs(e.getValue()) > 1e-12) {
                    rowIdx[cur] = e.getKey();
                    values[cur] = e.getValue();
                    cur++;
                }
            }
        }
        colStart[k] = cur;

        RevisedSimplexSolver.RayResult ray = RevisedSimplexSolver.detectPositiveZeroConsumptionRay(
            mRows,
            k,
            colStart,
            rowIdx,
            values,
            budget
        );
        if (!ray.found()) {
            return DupeCheckResult.none;
        }
        double[] weights = ray.recipeWeights();
        double[] netByRow = new double[mRows];
        boolean[] consumedInRay = new boolean[mRows];
        List<Integer> offending = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            double wi = weights[i];
            if (wi > 1e-7) {
                ActiveUse au = activeUses.get(scc.get(i));
                offending.add(au.localRecipe);
                for (var e : colMaps[i].entrySet()) {
                    netByRow[e.getKey()] += wi * e.getValue();
                }
                for (int iu : au.inputsPerBatch.keySet()) {
                    Integer row = resToRow.get(iu);
                    if (row != null) consumedInRay[row] = true;
                }
            }
        }
        // Distinguish self-amplifying dupes (net > 0 on a resource consumed in the ray, e.g. A -> 2B -> 2A)
        // from strictly conserved container-return loops (e.g. bottle -> water_bottle -> salt + bottle).
        boolean amplifiesInternal = false;
        for (int r = 0; r < mRows; r++) {
            if (consumedInRay[r] && netByRow[r] > 1e-6) {
                amplifiesInternal = true;
                break;
            }
        }
        return new DupeCheckResult(offending, !amplifiesInternal);
    }

    private static long remainingAcquireCap(ConeModel cone, AssemblyWorkspace ws, int u) {
        if (cone.bannedRes[u]) return 0L;
        if (cone.freeBase[u] || ws.guidance.overriddenUnitCost(cone.resKeys[u]).isPresent()) {
            return SafeMath.saturationLimit;
        }
        AcquisitionOption opt = cone.acquireOption[u];
        if (opt == null) return 0L;
        if (ws.forbidTrips && opt.requiresFieldTrip()) return 0L;
        if (opt.guaranteedQuantity() >= Long.MAX_VALUE) {
            return SafeMath.saturationLimit;
        }
        return Math.max(0L, opt.guaranteedQuantity() - ws.acquireAmounts[u]);
    }

    private static boolean isSelfOutputMachine(ConeModel cone, int triggeringRecipe, int machineRes) {
        if (triggeringRecipe < 0 || machineRes < 0) return false;
        for (int oi = cone.outStart[triggeringRecipe]; oi < cone.outStart[triggeringRecipe + 1]; oi++) {
            if (cone.outRes[oi] == machineRes) {
                return true;
            }
        }
        return false;
    }

    private static Map<Integer, SlotBinding> buildSlotBindings(ConeModel cone, ActiveUse au) {
        int r = au.localRecipe;
        Map<Integer, SlotBinding> out = new TreeMap<>();
        int inS = cone.inStart[r];
        for (int i = 0; i < au.slotBindings.length; i++) {
            int pos = inS + i;
            int chosen = au.slotBindings[i];
            ComponentStackKey chosenKey = cone.resKeys[chosen];
            List<ComponentStackKey> alts = List.of();
            for (int cid = cone.lpInClassStart[pos]; cid < cone.lpInClassStart[pos + 1]; cid++) {
                if (cone.lpClassRep[cid] == chosen) {
                    int ms = cone.lpClassMemStart[cid];
                    int me = cone.lpClassMemStart[cid + 1];
                    if (me - ms > 1) {
                        List<ComponentStackKey> a = new ArrayList<>(me - ms - 1);
                        for (int j = ms; j < me; j++) {
                            if (cone.lpClassMemRes[j] != chosen) {
                                a.add(cone.resKeys[cone.lpClassMemRes[j]]);
                            }
                        }
                        alts = List.copyOf(a);
                    }
                    break;
                }
            }
            out.put(cone.inSlotIndex[pos], new SlotBinding(chosenKey, alts));
        }
        return out;
    }

    private static Map<Integer, ComponentStackKey> buildCatBindings(ConeModel cone, ActiveUse au) {
        int r = au.localRecipe;
        Map<Integer, ComponentStackKey> out = new TreeMap<>();
        int catS = cone.catStart[r];
        for (int i = 0; i < au.catBindings.length; i++) {
            out.put(cone.catSlotIndex[catS + i], cone.resKeys[au.catBindings[i]]);
        }
        return out;
    }

    private static boolean wouldStarvePendingPresence(
        AssemblyWorkspace ws,
        FinalNode nd,
        int nodeIdx,
        long[] simStock,
        Map<Integer, List<Integer>> presenceNeedsOf,
        boolean[] scheduled
    ) {
        if (presenceNeedsOf.isEmpty()) return false;
        return switch (nd.kind) {
            case provision -> {
                if (ws.playerPreparedMachines.contains(nd.machine) || nd.localId < 0) yield false;
                yield starves(ws, nd.localId, 1L, nodeIdx, simStock, presenceNeedsOf, scheduled);
            }
            case convert, craft -> {
                CommittedCraft cc = Objects.requireNonNull(nd.craft);
                for (var e : cc.use.inputsPerBatch.entrySet()) {
                    long taken = SafeMath.mulSaturating(cc.batches, e.getValue());
                    if (starves(ws, e.getKey(), taken, nodeIdx, simStock, presenceNeedsOf, scheduled)) {
                        yield true;
                    }
                }
                yield false;
            }
            case cycleLoop -> {
                CommittedLoop loop = Objects.requireNonNull(nd.loop);
                for (var e : loop.netDelta.entrySet()) {
                    if (e.getValue() < 0L) {
                        long taken = SafeMath.mulSaturating(loop.iterations, -e.getValue());
                        if (starves(ws, e.getKey(), taken, nodeIdx, simStock, presenceNeedsOf, scheduled)) {
                            yield true;
                        }
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private static boolean starves(
        AssemblyWorkspace ws,
        int u,
        long taken,
        int selfIdx,
        long[] simStock,
        Map<Integer, List<Integer>> presenceNeedsOf,
        boolean[] scheduled
    ) {
        List<Integer> waiters = presenceNeedsOf.get(u);
        long minKeep = Math.max(1L, ws.reservedPresence[u]);
        if (waiters == null || simStock[u] - taken >= minKeep) return false;
        for (int w : waiters) {
            if (w != selfIdx && !scheduled[w]) {
                return true;
            }
        }
        return false;
    }

    private static void advanceSimStock(AssemblyWorkspace ws, FinalNode nd, long[] simStock) {
        switch (nd.kind) {
            case acquire -> simStock[nd.localId] = SafeMath.addSaturating(simStock[nd.localId], ws.acquireAmounts[nd.localId]);
            case linePull -> simStock[nd.localId] = SafeMath.addSaturating(simStock[nd.localId], ws.linePullAmounts[nd.localId]);
            case setupLine -> {}
            case provision -> {
                if (!ws.playerPreparedMachines.contains(nd.machine) && nd.localId >= 0) {
                    simStock[nd.localId] -= 1L;
                }
            }
            case convert, craft -> {
                CommittedCraft cc = Objects.requireNonNull(nd.craft);
                for (var e : cc.use.inputsPerBatch.entrySet()) {
                    simStock[e.getKey()] -= SafeMath.mulSaturating(cc.batches, e.getValue());
                }
                for (var e : cc.use.outputsPerBatch.entrySet()) {
                    simStock[e.getKey()] = SafeMath.addSaturating(
                        simStock[e.getKey()],
                        SafeMath.mulSaturating(cc.batches, e.getValue())
                    );
                }
            }
            case cycleLoop -> {
                CommittedLoop loop = Objects.requireNonNull(nd.loop);
                for (var e : loop.netDelta.entrySet()) {
                    simStock[e.getKey()] = SafeMath.addSaturating(
                        simStock[e.getKey()],
                        SafeMath.mulSaturating(loop.iterations, e.getValue())
                    );
                }
            }
        }
    }

    private static int compareNodes(FinalNode a, FinalNode b) {
        int c = Integer.compare(a.psi, b.psi);
        if (c != 0) return c;
        c = Integer.compare(a.kind.rank, b.kind.rank);
        if (c != 0) return c;
        return a.tieKey.compareTo(b.tieKey);
    }

    private static void produceFifo(Map<ComponentStackKey, Deque<FifoBatch>> pool, ComponentStackKey rk, long amt, String sid) {
        if (amt <= 0L) return;
        pool.computeIfAbsent(rk, ignored -> new ArrayDeque<>()).addLast(new FifoBatch(sid, amt));
    }

    private static long totalFifo(
        Map<ComponentStackKey, Deque<FifoBatch>> prod,
        Map<ComponentStackKey, Long> init,
        ComponentStackKey rk
    ) {
        long sum = init.getOrDefault(rk, 0L);
        Deque<FifoBatch> q = prod.get(rk);
        if (q != null) {
            for (FifoBatch b : q) sum = SafeMath.addSaturating(sum, b.amount);
        }
        return sum;
    }

    private static boolean consumeFifo(
        Map<ComponentStackKey, Deque<FifoBatch>> prod,
        Map<ComponentStackKey, Long> init,
        ComponentStackKey rk,
        long need
    ) {
        if (need <= 0L) return true;
        if (totalFifo(prod, init, rk) < need) return false;
        long rem = need;
        Deque<FifoBatch> q = prod.get(rk);
        if (q != null) {
            while (rem > 0L && !q.isEmpty()) {
                FifoBatch head = q.peekFirst();
                long take = Math.min(rem, head.amount);
                head.amount -= take;
                rem -= take;
                if (head.amount == 0L) q.pollFirst();
            }
        }
        if (rem > 0L) {
            long have = init.getOrDefault(rk, 0L);
            if (have <= rem) init.remove(rk);
            else init.put(rk, have - rem);
        }
        return true;
    }

    private enum NodeKind {
        acquire(0),
        linePull(0),
        setupLine(1),
        provision(1),
        convert(2),
        craft(2),
        cycleLoop(2);

        final int rank;

        NodeKind(int rank) {
            this.rank = rank;
        }
    }

    private record FinalNode(
        NodeKind kind,
        int localId,
        @Nullable MachineEntry machine,
        @Nullable Namespace systemId,
        @Nullable CommittedCraft craft,
        @Nullable CommittedLoop loop,
        int psi,
        String tieKey
    ) {}

    private static final class PoolRoute {
        final int candRes;
        double remaining;

        PoolRoute(int candRes, double remaining) {
            this.candRes = candRes;
            this.remaining = remaining;
        }
    }

    private static final class ActiveUse {
        final int localRecipe;
        final double flow;
        final int[] slotBindings;
        final int[] catBindings;
        final Map<Integer, Long> inputsPerBatch;
        final Map<Integer, Long> outputsPerBatch;
        @Nullable
        MachineEntry chosenMachine;

        ActiveUse(
            int localRecipe,
            double flow,
            int[] slotBindings,
            int[] catBindings,
            Map<Integer, Long> inputsPerBatch,
            Map<Integer, Long> outputsPerBatch,
            @Nullable MachineEntry chosenMachine
        ) {
            this.localRecipe = localRecipe;
            this.flow = flow;
            this.slotBindings = slotBindings.clone();
            this.catBindings = catBindings.clone();
            this.inputsPerBatch = inputsPerBatch;
            this.outputsPerBatch = outputsPerBatch;
            this.chosenMachine = chosenMachine;
        }

        boolean sameBindings(ActiveUse other) {
            return localRecipe == other.localRecipe
                    && Arrays.equals(slotBindings, other.slotBindings)
                    && Arrays.equals(catBindings, other.catBindings);
        }
    }

    private static final class CommittedCraft {
        final ActiveUse use;
        long batches;

        CommittedCraft(ActiveUse use, long batches) {
            this.use = use;
            this.batches = batches;
        }
    }

    private record CommittedLoop(
        List<ActiveUse> uses,
        List<BootstrapSeedAnalyzer.TemplateInvocation> order,
        long iterations,
        Map<Integer, Long> workingSeeds,
        Map<Integer, Long> netDelta
    ) {}

    private record MachineConsumerRef(int localRecipe, ActiveUse use, @Nullable CommittedLoop loop) {}

    private record ProvisionMeta(
        MachineEntry machine,
        Namespace systemId,
        Set<Namespace> systemTags,
        @Nullable MachineCapabilityId capability,
        int triggerLocalRecipe
    ) {}

    private static final class FifoBatch {
        final String stepId;
        long amount;

        FifoBatch(String stepId, long amount) {
            this.stepId = stepId;
            this.amount = amount;
        }
    }

    private record SetupLineMeta(
        Namespace systemId,
        Set<Namespace> systemTags,
        MachineEntry primaryMachine,
        ComponentStackKey targetOutput,
        MachineCapabilityId capability
    ) {}

    private static final class WorkspaceCheckpoint {
        final long[] availStock;
        final long[] reservedPresence;
        final long[] acquireAmounts;
        final long[] linePullAmounts;
        final int craftCount;
        final long[] craftBatches;
        final int loopCount;

        WorkspaceCheckpoint(
            long[] availStock,
            long[] reservedPresence,
            long[] acquireAmounts,
            long[] linePullAmounts,
            int craftCount,
            long[] craftBatches,
            int loopCount
        ) {
            this.availStock = availStock.clone();
            this.reservedPresence = reservedPresence.clone();
            this.acquireAmounts = acquireAmounts.clone();
            this.linePullAmounts = linePullAmounts.clone();
            this.craftCount = craftCount;
            this.craftBatches = craftBatches.clone();
            this.loopCount = loopCount;
        }
    }

    private static final class AssemblyWorkspace {
        final ConeModel cone;
        final PlanningRequest request;
        final CostWeights weights;
        final CostMetadataProvider meta;
        final FacilitySnapshot facilities;
        final HumanGuidanceView guidance;
        final boolean forbidTrips;
        final Set<Integer> automatedLocalRecipes;
        final boolean allowConservedContainerLoops;
        final Set<Namespace> automatedSystems = new HashSet<>();
        final Map<Namespace, SetupLineMeta> setupLines = new LinkedHashMap<>();
        final Set<MachineEntry> ownedMachines = new HashSet<>();
        final Set<MachineCapabilityId> ownedCaps = new HashSet<>();

        final long[] initialStock;
        final long[] availStock;
        final long[] reservedPresence;
        final long[] acquireAmounts;
        final long[] linePullAmounts;
        final List<CommittedCraft> committedCrafts = new ArrayList<>();
        final List<CommittedLoop> committedLoops = new ArrayList<>();
        final Map<MachineEntry, ProvisionMeta> provisionedMachines = new TreeMap<>(MachineEntry.comparator);
        final Set<MachineEntry> playerPreparedMachines = new TreeSet<>(MachineEntry.comparator);
        final Map<ComponentStackKey, String> failureReasons = new TreeMap<>();

        AssemblyWorkspace(
            ConeModel cone,
            PlanningRequest request,
            CostWeights weights,
            CostMetadataProvider meta,
            long[] initialStock,
            Set<Integer> automatedLocalRecipes,
            boolean allowConservedContainerLoops
        ) {
            this.cone = cone;
            this.request = request;
            this.weights = weights;
            this.meta = meta;
            this.facilities = request.context().facilities();
            this.guidance = request.context().guidance();
            this.forbidTrips = request.profile().modifiers().forbidFieldTrips();
            this.automatedLocalRecipes = automatedLocalRecipes;
            this.allowConservedContainerLoops = allowConservedContainerLoops;
            this.initialStock = initialStock.clone();
            this.availStock = initialStock.clone();
            this.reservedPresence = new long[cone.nodeCount];
            this.acquireAmounts = new long[cone.nodeCount];
            this.linePullAmounts = new long[cone.nodeCount];
            for (OwnedMachineGroup g : facilities.ownedMachines()) {
                if (g.count() > 0) {
                    ownedMachines.add(g.machine());
                    ownedCaps.add(g.capability());
                }
            }
        }

        WorkspaceCheckpoint checkpoint() {
            int cc = committedCrafts.size();
            long[] batches = new long[cc];
            for (int i = 0; i < cc; i++) {
                batches[i] = committedCrafts.get(i).batches;
            }
            return new WorkspaceCheckpoint(
                availStock.clone(),
                reservedPresence.clone(),
                acquireAmounts.clone(),
                linePullAmounts.clone(),
                cc,
                batches,
                committedLoops.size()
            );
        }

        void restore(WorkspaceCheckpoint cp) {
            System.arraycopy(cp.availStock, 0, availStock, 0, availStock.length);
            System.arraycopy(cp.reservedPresence, 0, reservedPresence, 0, reservedPresence.length);
            System.arraycopy(cp.acquireAmounts, 0, acquireAmounts, 0, acquireAmounts.length);
            System.arraycopy(cp.linePullAmounts, 0, linePullAmounts, 0, linePullAmounts.length);
            while (committedCrafts.size() > cp.craftCount) {
                committedCrafts.remove(committedCrafts.size() - 1);
            }
            for (int i = 0; i < cp.craftCount; i++) {
                committedCrafts.get(i).batches = cp.craftBatches[i];
            }
            while (committedLoops.size() > cp.loopCount) {
                committedLoops.remove(committedLoops.size() - 1);
            }
        }

        void reservePresence(int u, long amount) {
            if (amount > reservedPresence[u]) {
                reservedPresence[u] = amount;
            }
        }

        long freeConsumableStock(int u) {
            return Math.max(0L, availStock[u] - reservedPresence[u]);
        }

        void addCraft(ActiveUse au, long batches) {
            for (CommittedCraft existing : committedCrafts) {
                if (existing.use.sameBindings(au)) {
                    existing.batches = SafeMath.addSaturating(existing.batches, batches);
                    return;
                }
            }
            committedCrafts.add(new CommittedCraft(au, batches));
        }

        long netAvailableBeforeLoops(int u) {
            long prod = SafeMath.addSaturating(availStock[u], SafeMath.addSaturating(acquireAmounts[u], linePullAmounts[u]));
            long cons = 0L;
            for (CommittedCraft cc : committedCrafts) {
                long outPer = cc.use.outputsPerBatch.getOrDefault(u, 0L);
                if (outPer > 0L) {
                    prod = SafeMath.addSaturating(prod, SafeMath.mulSaturating(cc.batches, outPer));
                }
                long inPer = cc.use.inputsPerBatch.getOrDefault(u, 0L);
                if (inPer > 0L) {
                    cons = SafeMath.addSaturating(cons, SafeMath.mulSaturating(cc.batches, inPer));
                }
            }
            return Math.max(0L, prod - cons);
        }

        boolean isOwnedMachine(int r) {
            MachineCapabilityId cap = cone.recCapability[r];
            if (cap != null && ownedCaps.contains(cap)) return true;
            for (MachineEntry m : cone.recCompatMachines[r]) {
                if ((m instanceof WorldInteractionMachineEntry special && !special.requiresProvisioning())
                        || ownedMachines.contains(m)
                        || facilities.ownsMachineFor(m)) {
                    return true;
                }
            }
            return false;
        }

        @Nullable
        MachineEntry pickPreferredOwnedMachine(int r) {
            for (MachineEntry m : cone.recCompatMachines[r]) {
                if ((m instanceof WorldInteractionMachineEntry special && !special.requiresProvisioning())
                        || ownedMachines.contains(m)
                        || facilities.ownsMachineFor(m)) {
                    return m;
                }
            }
            MachineCapabilityId cap = cone.recCapability[r];
            if (cap != null && ownedCaps.contains(cap)) {
                for (OwnedMachineGroup g : facilities.ownedMachines()) {
                    if (g.count() > 0 && g.capability().equals(cap)) {
                        return g.machine();
                    }
                }
                return cone.recCompatMachines[r].isEmpty() ? null : cone.recCompatMachines[r].get(0);
            }
            return null;
        }
    }
}
