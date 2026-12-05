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
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
        Map<ComponentStackKey, String> failureReasons,
        List<Integer> unbootstrappableCatalystResources,
        List<Integer> unbootstrappableCatalystRecipes,
        boolean sawConservedContainerCut
    ) {
        public static ScheduleOutcome ok(ProductionPlan plan) {
            return new ScheduleOutcome(plan, List.of(), false, List.of(), Map.of(), List.of(), List.of(), false);
        }

        public static ScheduleOutcome dupe(List<Integer> offendingLocalRecipes, boolean conservedContainerLoop) {
            return new ScheduleOutcome(
                null,
                List.copyOf(offendingLocalRecipes),
                conservedContainerLoop,
                List.of(),
                Map.of(),
                List.of(),
                List.of(),
                conservedContainerLoop
            );
        }

        public static ScheduleOutcome unseedable(Map<ComponentStackKey, String> reasons, List<Integer> cycleRecipes) {
            return new ScheduleOutcome(
                null,
                List.of(),
                false,
                List.copyOf(cycleRecipes),
                Map.copyOf(reasons),
                List.of(),
                List.of(),
                false
            );
        }

        public static ScheduleOutcome missingCatalyst(
            Map<ComponentStackKey, String> reasons,
            Set<Integer> catalystResources,
            Set<Integer> catalystRecipes,
            boolean sawConservedContainerCut
        ) {
            return new ScheduleOutcome(
                null,
                List.of(),
                false,
                List.of(),
                Map.copyOf(reasons),
                List.copyOf(catalystResources),
                List.copyOf(catalystRecipes),
                sawConservedContainerCut
            );
        }

        public static ScheduleOutcome unseedableAndCatalyst(
            Map<ComponentStackKey, String> reasons,
            List<Integer> cycleRecipes,
            Set<Integer> catalystResources,
            Set<Integer> catalystRecipes,
            boolean sawConservedContainerCut
        ) {
            return new ScheduleOutcome(
                null,
                List.of(),
                false,
                List.copyOf(cycleRecipes),
                Map.copyOf(reasons),
                List.copyOf(catalystResources),
                List.copyOf(catalystRecipes),
                sawConservedContainerCut
            );
        }

        public static ScheduleOutcome failed(Map<ComponentStackKey, String> reasons) {
            return new ScheduleOutcome(null, List.of(), false, List.of(), Map.copyOf(reasons), List.of(), List.of(), false);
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
     * Cross-IRLS / cross-preset memoization and structural warm-start cache for bootstrap, machine,
     * and catalyst sub-LPs (which all build at {@link ConeLpBuilder.IrlsState#initial}).
     */
    static final class SubLpCache {

        private record StructKey(
            Set<Integer> maskedLocalRecipes,
            Set<Integer> blockedCatalysts,
            boolean allowLastResort,
            boolean enforcePinnedPreference,
            @Nullable Map<Integer, Long> overrideDemands,
            @Nullable Map<Integer, Long> overrideStock,
            double irlsDelta
        ) {}

        private record ExactKey(StructKey struct, CostWeights weights) {}

        record CachedSubLp(ConeLpBuilder.BuiltConeLp built, RevisedSimplexSolver.SolveResult result) {}

        private record FailedCatalystKey(int targetResource, boolean allowLastResort) {}

        private record FailedCatalystEntry(
            long failedAmount,
            Set<Integer> mask,
            Set<Integer> blockedCats,
            Map<Integer, Long> maxStock
        ) {}

        private record DemandKey(
            boolean allowLastResort,
            boolean enforcePinnedPreference,
            @Nullable Map<Integer, Long> overrideDemands,
            double irlsDelta,
            CostWeights weights
        ) {}

        private record ReusableEntry(
            Set<Integer> mask,
            Set<Integer> blockedCats,
            @Nullable Map<Integer, Long> stock,
            CachedSubLp cached,
            int[] activeRecipes,
            int[] activeCatalysts
        ) {}

        final Set<Integer> knownDupeRecipes = new HashSet<>();
        final Set<Integer> knownConservedContainerRecipes = new HashSet<>();
        private final Map<ExactKey, CachedSubLp> exactCache = new HashMap<>();
        private final Map<StructKey, CachedSubLp> structCache = new HashMap<>();
        private final Map<DemandKey, List<ReusableEntry>> reusableCache = new HashMap<>();
        private final Map<FailedCatalystKey, List<FailedCatalystEntry>> unbootstrappableCatalysts = new HashMap<>();

        private static boolean isStockDominated(Map<Integer, Long> current, Map<Integer, Long> recorded) {
            if (current.isEmpty()) {
                return true;
            }
            if (recorded.isEmpty() || current.size() > recorded.size()) {
                return false;
            }
            for (var e : current.entrySet()) {
                if (e.getValue() > recorded.getOrDefault(e.getKey(), 0L)) {
                    return false;
                }
            }
            return true;
        }

        boolean isKnownUnbootstrappable(
            int targetResource,
            long neededAmount,
            boolean allowLastResort,
            Set<Integer> mask,
            Set<Integer> blockedCats,
            Map<Integer, Long> remStock
        ) {
            List<FailedCatalystEntry> entries = unbootstrappableCatalysts.get(
                new FailedCatalystKey(targetResource, allowLastResort)
            );
            if (entries == null) {
                return false;
            }
            for (FailedCatalystEntry entry : entries) {
                if (neededAmount >= entry.failedAmount
                        && mask.containsAll(entry.mask)
                        && blockedCats.containsAll(entry.blockedCats)
                        && isStockDominated(remStock, entry.maxStock)) {
                    return true;
                }
            }
            return false;
        }

        void recordUnbootstrappable(
            int targetResource,
            long failedAmount,
            boolean allowLastResort,
            Set<Integer> mask,
            Set<Integer> blockedCats,
            Map<Integer, Long> remStock
        ) {
            FailedCatalystKey key = new FailedCatalystKey(targetResource, allowLastResort);
            List<FailedCatalystEntry> entries = unbootstrappableCatalysts.computeIfAbsent(key, ignored -> new ArrayList<>(2));
            if (entries.size() < 8) {
                entries.add(
                    new FailedCatalystEntry(
                        failedAmount,
                        Set.copyOf(mask),
                        Set.copyOf(blockedCats),
                        Map.copyOf(remStock)
                    )
                );
            }
        }

        CachedSubLp buildAndSolve(
            ConeModel cone,
            PlanningRequest request,
            CostWeights weights,
            CostMetadataProvider meta,
            ConeLpBuilder.BuildOptions subOpts,
            @Nullable WorkBudget budget
        ) {
            Set<Integer> mask = subOpts.maskedLocalRecipes();
            Set<Integer> blockedCats = subOpts.blockedCatalysts();
            Map<Integer, Long> demands = subOpts.overrideDemands();
            Map<Integer, Long> stock = subOpts.overrideUsableStock();
            StructKey lookupStruct = new StructKey(
                mask,
                blockedCats,
                subOpts.allowLastResort(),
                subOpts.enforcePinnedPreference(),
                demands,
                stock,
                subOpts.irlsDelta()
            );
            ExactKey lookupExact = new ExactKey(lookupStruct, weights);
            CachedSubLp exactHit = exactCache.get(lookupExact);
            if (exactHit != null) {
                return exactHit;
            }

            DemandKey lookupDemand = new DemandKey(
                subOpts.allowLastResort(),
                subOpts.enforcePinnedPreference(),
                demands,
                subOpts.irlsDelta(),
                weights
            );
            List<ReusableEntry> candidates = reusableCache.get(lookupDemand);
            if (candidates != null) {
                Map<Integer, Long> curStockMap = stock == null ? Map.of() : stock;
                for (ReusableEntry re : candidates) {
                    if (!mask.containsAll(re.mask) || !blockedCats.containsAll(re.blockedCats)) {
                        continue;
                    }
                    RevisedSimplexSolver.Status st = re.cached.result().status();
                    if (st == RevisedSimplexSolver.Status.optimal) {
                        if (!Objects.equals(stock, re.stock)) {
                            continue;
                        }
                        boolean valid = true;
                        for (int r : re.activeRecipes) {
                            if (mask.contains(r)) {
                                valid = false;
                                break;
                            }
                        }
                        if (valid && !blockedCats.isEmpty()) {
                            for (int cu : re.activeCatalysts) {
                                if (blockedCats.contains(cu)) {
                                    valid = false;
                                    break;
                                }
                            }
                        }
                        if (valid) {
                            return new CachedSubLp(re.cached.built().withOptions(subOpts), re.cached.result());
                        }
                    } else if (st == RevisedSimplexSolver.Status.infeasible) {
                        Map<Integer, Long> recStockMap = re.stock == null ? Map.of() : re.stock;
                        if (isStockDominated(curStockMap, recStockMap)) {
                            return new CachedSubLp(re.cached.built().withOptions(subOpts), re.cached.result());
                        }
                    }
                }
            }

            CachedSubLp structHit = structCache.get(lookupStruct);
            ConeLpBuilder.BuiltConeLp subLp;
            RevisedSimplexSolver.@Nullable WarmStartBasis warmBasis = null;
            if (structHit != null) {
                subLp = ConeLpBuilder.recomputeCosts(structHit.built(), weights, ConeLpBuilder.IrlsState.initial);
                warmBasis = structHit.result().basis();
            } else {
                subLp = ConeLpBuilder.build(cone, request, weights, meta, subOpts, ConeLpBuilder.IrlsState.initial);
            }
            RevisedSimplexSolver.SolveResult subRes = RevisedSimplexSolver.solve(subLp.problem(), warmBasis, budget);
            CachedSubLp entry = new CachedSubLp(subLp, subRes);
            if (subRes.status() != RevisedSimplexSolver.Status.budgetExceeded) {
                Set<Integer> frozenMask = Set.copyOf(mask);
                Set<Integer> frozenBlockedCats = Set.copyOf(blockedCats);
                Map<Integer, Long> frozenDemands = demands == null ? null : Map.copyOf(demands);
                Map<Integer, Long> frozenStock = stock == null ? null : Map.copyOf(stock);
                StructKey frozenStruct = new StructKey(
                    frozenMask,
                    frozenBlockedCats,
                    subOpts.allowLastResort(),
                    subOpts.enforcePinnedPreference(),
                    frozenDemands,
                    frozenStock,
                    subOpts.irlsDelta()
                );
                if (structHit == null || (structHit.result().basis() == null && subRes.basis() != null)) {
                    structCache.put(frozenStruct, entry);
                }
                exactCache.put(new ExactKey(frozenStruct, weights), entry);

                if (subRes.status() == RevisedSimplexSolver.Status.optimal
                        || subRes.status() == RevisedSimplexSolver.Status.infeasible) {
                    DemandKey frozenDemandKey = new DemandKey(
                        subOpts.allowLastResort(),
                        subOpts.enforcePinnedPreference(),
                        frozenDemands,
                        subOpts.irlsDelta(),
                        weights
                    );
                    List<ReusableEntry> bucket = reusableCache.computeIfAbsent(frozenDemandKey, ignored -> new ArrayList<>(4));
                    if (bucket.size() < 16) {
                        int[] actRecs;
                        int[] actCats;
                        if (subRes.status() == RevisedSimplexSolver.Status.optimal && subRes.primal() != null) {
                            IntOpenHashSet rSet = new IntOpenHashSet();
                            IntOpenHashSet cSet = new IntOpenHashSet();
                            double[] primal = subRes.primal();
                            ConeLpBuilder.ColumnMeta[] cols = subLp.columns();
                            for (int j = 0; j < cols.length; j++) {
                                if (primal[j] > 1e-12 && cols[j].kind() == ConeLpBuilder.ColumnKind.recipe) {
                                    int r = cols[j].primaryId();
                                    if (rSet.add(r)) {
                                        for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                                            for (int ci = cone.catCandStart[cpos]; ci < cone.catCandStart[cpos + 1]; ci++) {
                                                cSet.add(cone.catCandRes[ci]);
                                            }
                                            for (int ci = cone.lpCatCandStart[cpos]; ci < cone.lpCatCandStart[cpos + 1]; ci++) {
                                                cSet.add(cone.lpCatCandRes[ci]);
                                            }
                                        }
                                    }
                                }
                            }
                            actRecs = rSet.toIntArray();
                            actCats = cSet.toIntArray();
                        } else {
                            actRecs = new int[0];
                            actCats = new int[0];
                        }
                        bucket.add(new ReusableEntry(frozenMask, frozenBlockedCats, frozenStock, entry, actRecs, actCats));
                    }
                }
            }
            return entry;
        }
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
        return schedule(
            built,
            lpResult,
            effectiveWeights,
            strategyLabel,
            budget,
            automatedLocalRecipes,
            allowConservedContainerLoops,
            null
        );
    }

    static ScheduleOutcome schedule(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        CostWeights effectiveWeights,
        String strategyLabel,
        @Nullable WorkBudget budget,
        Set<Integer> automatedLocalRecipes,
        boolean allowConservedContainerLoops,
        @Nullable SubLpCache subLpCache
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
            allowConservedContainerLoops,
            subLpCache != null ? subLpCache : new SubLpCache()
        );
        SubSolveOutcome sub = assembleSubproblem(built, lpResult, rootDemands, ws, budget, 0, true, false);
        if (!sub.dupeRecipes.isEmpty()) {
            return ScheduleOutcome.dupe(sub.dupeRecipes, sub.dupeConservedContainer);
        }
        if (!sub.ok) {
            if (!ws.failedCatalystResources.isEmpty() && !sub.unseedableRecipes.isEmpty()) {
                return ScheduleOutcome.unseedableAndCatalyst(
                    sub.failureReasons,
                    sub.unseedableRecipes,
                    ws.failedCatalystResources,
                    ws.failedCatalystRecipes,
                    ws.sawConservedContainerCut
                );
            }
            if (!ws.failedCatalystResources.isEmpty()) {
                return ScheduleOutcome.missingCatalyst(
                    sub.failureReasons,
                    ws.failedCatalystResources,
                    ws.failedCatalystRecipes,
                    ws.sawConservedContainerCut
                );
            }
            if (!sub.unseedableRecipes.isEmpty()) {
                return ScheduleOutcome.unseedable(sub.failureReasons, sub.unseedableRecipes);
            }
            return ScheduleOutcome.failed(sub.failureReasons);
        }

        // Fixed-point provisioning: machines may introduce steps needing catalysts, and catalyst
        // bootstrapping may introduce unowned machines or consume stock needed by other catalysts.
        for (int pass = 0; pass < 8; pass++) {
            if (budget != null && budget.isHardTimeExceeded()) {
                return budgetExceededOutcome(request);
            }
            int beforeCrafts = ws.committedCrafts.size();
            int beforeLoops = ws.committedLoops.size();
            int beforeMachines = ws.provisionedMachines.size();
            long beforeAcq = sumArray(ws.acquireAmounts);
            long beforeLine = sumArray(ws.linePullAmounts);
            // Validate & bootstrap catalysts BEFORE crafting machines so unbootstrappable-catalyst
            // cut rounds abort immediately instead of wasting sub-LPs on dozens of unowned machines.
            if (!satisfyAllCatalysts(ws, built.options(), budget)) {
                if (budget != null
                        && budget.isHardTimeExceeded()
                        && ws.failedCatalystResources.isEmpty()
                        && ws.failedCatalystRecipes.isEmpty()) {
                    return budgetExceededOutcome(request);
                }
                if (!ws.catalystDiscoveredDupes.isEmpty()
                        && ws.failedCatalystResources.isEmpty()
                        && ws.failedCatalystRecipes.isEmpty()) {
                    return ScheduleOutcome.dupe(
                        List.copyOf(ws.catalystDiscoveredDupes),
                        ws.catalystDiscoveredConservedOnly
                    );
                }
                return ScheduleOutcome.missingCatalyst(
                    ws.failureReasons,
                    ws.failedCatalystResources,
                    ws.failedCatalystRecipes,
                    ws.sawConservedContainerCut
                );
            }
            if (budget != null && budget.isHardTimeExceeded()) {
                return budgetExceededOutcome(request);
            }
            if (!provisionAllMachines(ws, built.options(), budget)) {
                return ScheduleOutcome.failed(ws.failureReasons);
            }
            if (ws.committedCrafts.size() == beforeCrafts
                    && ws.committedLoops.size() == beforeLoops
                    && ws.provisionedMachines.size() == beforeMachines
                    && sumArray(ws.acquireAmounts) == beforeAcq
                    && sumArray(ws.linePullAmounts) == beforeLine) {
                break;
            }
        }

        // Topologically sort all assembled steps and finalize Two-Pool FIFO ledger.
        // If strict FIFO replay uncovers a transient mid-plan catalyst dip or material shortfall,
        // bootstrap the missing units into a dedicated pre-phase and re-finalize cleanly.
        for (int repair = 0; repair < 4; repair++) {
            cancelOpposingConversions(ws);
            FinalizeOutcome fin = finalizePlan(ws, strategyLabel, budget);
            if (fin.schedule.plan != null
                    || (fin.catalystDeficits.isEmpty() && fin.negativeStockDeficits.isEmpty())) {
                return fin.schedule;
            }
            if (budget != null && budget.isHardTimeExceeded()) {
                return budgetExceededOutcome(request);
            }
            for (var de : fin.catalystDeficits.entrySet()) {
                int cu = de.getKey();
                long missing = de.getValue();
                ws.reservePresence(cu, SafeMath.addSaturating(ws.reservedPresence[cu], missing));
                if (!bootstrapCatalystDeficit(ws, built.options(), budget, cu, missing)) {
                    return ScheduleOutcome.missingCatalyst(
                        ws.failureReasons,
                        ws.failedCatalystResources,
                        ws.failedCatalystRecipes,
                        ws.sawConservedContainerCut
                    );
                }
            }
            if (!fin.negativeStockDeficits.isEmpty()) {
                Map<Integer, Long> toBootstrap = new TreeMap<>();
                for (var ne : fin.negativeStockDeficits.entrySet()) {
                    int u = ne.getKey();
                    long missing = ne.getValue();
                    if (missing <= 0L) continue;
                    if (cone.bestLine[u] != null) {
                        ws.linePullAmounts[u] = SafeMath.addSaturating(ws.linePullAmounts[u], missing);
                    } else if (remainingAcquireCap(cone, ws, u) >= missing) {
                        ws.acquireAmounts[u] = SafeMath.addSaturating(ws.acquireAmounts[u], missing);
                    } else {
                        toBootstrap.put(u, missing);
                    }
                }
                if (!toBootstrap.isEmpty()) {
                    int prevPhase = ws.currentPhaseGroup;
                    int prePhase = ws.spawnChildPhase(0);
                    ws.catalystBootstrapPhases.add(prePhase);
                    ws.registerPhaseExports(prePhase, toBootstrap.keySet());
                    ws.currentPhaseGroup = prePhase;
                    SubSolveOutcome matOut;
                    try {
                        matOut = bootstrapExternally(built, Set.of(), toBootstrap, ws, budget, 1);
                    } finally {
                        ws.currentPhaseGroup = prevPhase;
                    }
                    if (!matOut.ok) {
                        return fin.schedule;
                    }
                }
            }
            if (!satisfyAllCatalysts(ws, built.options(), budget)) {
                return ScheduleOutcome.missingCatalyst(
                    ws.failureReasons,
                    ws.failedCatalystResources,
                    ws.failedCatalystRecipes,
                    ws.sawConservedContainerCut
                );
            }
            if (!provisionAllMachines(ws, built.options(), budget)) {
                return ScheduleOutcome.failed(ws.failureReasons);
            }
        }
        return finalizePlan(ws, strategyLabel, budget).schedule;
    }

    private static long sumArray(long[] arr) {
        long s = 0L;
        for (long v : arr) {
            s = SafeMath.addSaturating(s, v);
        }
        return s;
    }

    private static ScheduleOutcome budgetExceededOutcome(PlanningRequest request) {
        Map<ComponentStackKey, String> reasons = new TreeMap<>();
        if (!request.targets().isEmpty()) {
            reasons.put(request.targets().get(0).resource(), PlanningFailureReasons.reasonBudgetTruncated);
        }
        return ScheduleOutcome.failed(reasons);
    }

    private record FinalizeOutcome(
        ScheduleOutcome schedule,
        Map<Integer, Long> catalystDeficits,
        Map<Integer, Long> negativeStockDeficits
    ) {
        FinalizeOutcome(ScheduleOutcome schedule, Map<Integer, Long> catalystDeficits) {
            this(schedule, catalystDeficits, Map.of());
        }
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
        boolean allowRemainders,
        boolean isolatePhaseGroup
    ) {
        ConeModel cone = built.cone();
        double[] primal = lpResult.primal();
        double[] dual = lpResult.dual();

        int prevPhaseGroup = ws.currentPhaseGroup;
        if (isolatePhaseGroup) {
            int childPhase = ws.spawnChildPhase(prevPhaseGroup);
            ws.registerPhaseExports(childPhase, targetDemands.keySet());
            ws.currentPhaseGroup = childPhase;
        }
        try {
            return assembleSubproblemInner(built, lpResult, targetDemands, ws, budget, depth, allowRemainders, cone, primal, dual);
        } finally {
            ws.currentPhaseGroup = prevPhaseGroup;
        }
    }

    private static SubSolveOutcome assembleSubproblemInner(
        ConeLpBuilder.BuiltConeLp built,
        RevisedSimplexSolver.SolveResult lpResult,
        Map<Integer, Long> targetDemands,
        AssemblyWorkspace ws,
        @Nullable WorkBudget budget,
        int depth,
        boolean allowRemainders,
        ConeModel cone,
        double[] primal,
        double[] dual
    ) {

        // Fixed absolute activity floor (never scaled by global maxPrimal so 10^11 mB fluid
        // chains never discard 1-batch item crafts). Per-row relative filtering happens in extractActiveUses.
        double activeTol = 1e-9;

        // 1. Extract Tag-pool routed flows and non-recipe source flows from LP (lazily allocate only active pools).
        int numPools = built.tagPools().length;
        @SuppressWarnings("unchecked")
        @Nullable
        List<PoolRoute>[] poolRoutes = (List<PoolRoute>[]) new List<?>[numPools];
        double[] lpStockFlow = new double[cone.nodeCount];
        double[] lpAcqFlow = new double[cone.nodeCount];
        double[] lpLineFlow = new double[cone.nodeCount];
        double[] rowPosFlow = new double[cone.nodeCount];

        ConeLpBuilder.ColumnMeta[] cols = built.columns();
        for (int j = 0; j < cols.length; j++) {
            double x = primal[j];
            if (x <= activeTol) continue;
            ConeLpBuilder.ColumnMeta cm = cols[j];
            switch (cm.kind()) {
                case tagRoute -> {
                    int pid = cm.primaryId();
                    List<PoolRoute> routes = poolRoutes[pid];
                    if (routes == null) {
                        routes = new ArrayList<>(2);
                        poolRoutes[pid] = routes;
                    }
                    routes.add(new PoolRoute(cm.secondaryId(), x));
                }
                case stock -> {
                    lpStockFlow[cm.primaryId()] += x;
                    rowPosFlow[cm.primaryId()] += x;
                }
                case acquire -> {
                    lpAcqFlow[cm.primaryId()] += x;
                    rowPosFlow[cm.primaryId()] += x;
                }
                case lineBuffered, lineStream -> {
                    lpLineFlow[cm.primaryId()] += x;
                    rowPosFlow[cm.primaryId()] += x;
                }
                case recipe -> {
                    int r = cm.primaryId();
                    for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                        rowPosFlow[cone.outRes[oi]] += x * cone.outAmount[oi];
                    }
                }
                default -> {}
            }
        }
        for (int p = 0; p < numPools; p++) {
            List<PoolRoute> routes = poolRoutes[p];
            if (routes != null && routes.size() > 1) {
                routes.sort((a, b) -> {
                    int c = Double.compare(b.remaining, a.remaining);
                    return c != 0 ? c : Integer.compare(a.candRes, b.candRes);
                });
            }
        }

        // 2. Extract bound active recipe uses (splitting a recipe only if LP split its Tag slot).
        List<ActiveUse> activeUses = extractActiveUses(built, primal, activeTol, rowPosFlow, poolRoutes, ws);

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
        // Batch 1 deterministic victim per independent offending SCC so multi-SCC cones cut in 1 round.
        Set<Integer> nonConservedVictims = new LinkedHashSet<>();
        Set<Integer> conservedVictims = new LinkedHashSet<>();
        for (List<Integer> scc : sccsTopo) {
            boolean isCyclic = scc.size() > 1 || hasSelfDependency(cone, activeUses.get(scc.get(0)));
            if (!isCyclic) continue;
            DupeCheckResult dupe = detectDupeInScc(cone, activeUses, scc, budget);
            if (!dupe.offendingLocalRecipes.isEmpty()) {
                if (dupe.conservedContainerOnly && ws.allowConservedContainerLoops) {
                    continue;
                }
                int victim = pickCatalystSubCutVictim(
                    cone,
                    dupe.offendingLocalRecipes,
                    built.options().maskedLocalRecipes()
                );
                if (victim >= 0) {
                    if (dupe.conservedContainerOnly) {
                        conservedVictims.add(victim);
                    } else {
                        nonConservedVictims.add(victim);
                    }
                } else if (dupe.conservedContainerOnly) {
                    conservedVictims.addAll(dupe.offendingLocalRecipes);
                } else {
                    nonConservedVictims.addAll(dupe.offendingLocalRecipes);
                }
            }
        }
        if (!nonConservedVictims.isEmpty()) {
            return SubSolveOutcome.dupe(List.copyOf(nonConservedVictims), false);
        }
        if (!conservedVictims.isEmpty()) {
            return SubSolveOutcome.dupe(List.copyOf(conservedVictims), true);
        }

        // 4b. Fast Horn-SAT pre-screen of all cyclic SCCs at depth 0 before solving any sub-LP.
        // Catches all obviously unseedable cycles & unbootstrappable cycle-catalyst seeds in <5ms
        // and batches 1 deterministic victim per unseedable SCC into a single outer cut round.
        if (depth == 0) {
            SubSolveOutcome prescreen = prescreenUnseedableCyclicSccs(
                built,
                activeUses,
                sccsTopo,
                lpStockFlow,
                lpAcqFlow,
                lpLineFlow,
                dual,
                ws
            );
            if (prescreen != null) {
                return prescreen;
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

        int[] lpProdStart = cone.lpProdStart();
        int[] lpProdRecipe = cone.lpProdRecipe();
        for (int pi = lpProdStart[outU]; pi < lpProdStart[outU + 1]; pi++) {
            int r = lpProdRecipe[pi];
            if (r == mainUse.localRecipe || maskedLocalRecipes.contains(r)) continue;
            if (cone.recAdvisory[r] != RecipeAdvisory.none && !cone.recPinned[r]) {
                continue;
            }
            if (cone.outStart[r + 1] - cone.outStart[r] != 1) continue;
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
            List<Integer> sortedCycle = new ArrayList<>(k);
            for (ActiveUse au : cycUses) {
                sortedCycle.add(au.localRecipe);
            }
            Collections.sort(sortedCycle);
            int victim = pickCatalystSubCutVictim(cone, sortedCycle, built.options().maskedLocalRecipes());
            return SubSolveOutcome.unseedable(reasons, victim >= 0 ? List.of(victim) : sortedCycle);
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
                double du = built.dualOfResource(dual, u);
                extCost[u] = Double.isFinite(du) && du > 0.0 ? du : 5.0;
            }
        }
        boolean[] excludedRec = new boolean[cone.recipeCount];
        for (int r : sccRecipes) {
            if (r >= 0 && r < excludedRec.length) excludedRec[r] = true;
        }
        for (int r : built.options().maskedLocalRecipes()) {
            if (r >= 0 && r < excludedRec.length) excludedRec[r] = true;
        }
        for (int r = 0; r < cone.recipeCount; r++) {
            if (!cone.lpRecActive[r] || excludedRec[r]) {
                continue;
            }
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                int outU = cone.outRes[oi];
                if (!extProd[outU]) {
                    extProd[outU] = true;
                    double du = built.dualOfResource(dual, outU);
                    extCost[outU] = Double.isFinite(du) && du > 0.0 ? du : 20.0;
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
                return missingSeedFailure(cone, built.options(), analysis.workingSeeds(), effectiveExports, sccRecipes, cycUses, ws, depth);
            }
            Set<Integer> directMask = buildSeedBootstrapMask(cone, ig, sccRecipes, effectiveExports.keySet());
            SubSolveOutcome directOut = bootstrapExternally(built, directMask, effectiveExports, ws, budget, depth + 1);
            if (!directOut.ok) {
                if (!directOut.dupeRecipes.isEmpty()) {
                    return directOut;
                }
                return missingSeedFailure(cone, built.options(), analysis.workingSeeds(), effectiveExports, sccRecipes, cycUses, ws, depth);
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
                return missingSeedFailure(cone, built.options(), missingSeeds, effectiveExports, sccRecipes, cycUses, ws, depth);
            }
            Set<Integer> seedMask = buildSeedBootstrapMask(cone, ig, sccRecipes, missingSeeds.keySet());
            SubSolveOutcome boot = bootstrapExternally(built, seedMask, missingSeeds, ws, budget, depth + 1);
            if (!boot.ok) {
                if (!boot.dupeRecipes.isEmpty()) {
                    return boot;
                }
                return missingSeedFailure(cone, built.options(), missingSeeds, effectiveExports, sccRecipes, cycUses, ws, depth);
            }
        }

        // 4. Commit the CycleLoopStep to workspace, or unwrap into plain CraftSteps when the SCC
        // requires zero working seeds and each inner step runs once in a clean feed-forward pass.
        if (analysis.workingSeeds().isEmpty()
                && isUnwrappableSeedlessScc(cycUses, analysis.executionOrder(), analysis.netDeltaPerIter())) {
            for (BootstrapSeedAnalyzer.TemplateInvocation inv : analysis.executionOrder()) {
                long totalB = SafeMath.mulSaturating(inv.batches(), iters);
                if (totalB > 0L) {
                    ws.addCraft(cycUses.get(inv.stepIndex()), totalB);
                }
            }
            for (var de : analysis.netDeltaPerIter().entrySet()) {
                int u = de.getKey();
                long d = de.getValue();
                if (d > 0L) {
                    remDemand[u] = Math.max(0L, remDemand[u] - SafeMath.mulSaturating(iters, d));
                } else if (d < 0L) {
                    long totalCons = SafeMath.mulSaturating(iters, -d);
                    long extraPeak = analysis.extraReagentPeak().getOrDefault(u, 0L);
                    remDemand[u] = SafeMath.addSaturating(remDemand[u], SafeMath.addSaturating(totalCons, extraPeak));
                }
            }
            return SubSolveOutcome.success();
        }

        CommittedLoop loop = new CommittedLoop(
            cycUses,
            analysis.executionOrder(),
            iters,
            analysis.workingSeeds(),
            analysis.netDeltaPerIter(),
            ws.currentPhaseGroup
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

    private static boolean isUnwrappableSeedlessScc(
        List<ActiveUse> cycUses,
        List<BootstrapSeedAnalyzer.TemplateInvocation> order,
        Map<Integer, Long> netDelta
    ) {
        if (order.isEmpty()) {
            return false;
        }
        Set<Integer> seenSteps = new HashSet<>(order.size() * 2);
        for (BootstrapSeedAnalyzer.TemplateInvocation inv : order) {
            if (!seenSteps.add(inv.stepIndex())) {
                return false;
            }
        }
        // Only unwrap when no later step feeds a non-negative-net internal resource back to an earlier step.
        Set<Integer> earlierConsumed = new HashSet<>();
        for (BootstrapSeedAnalyzer.TemplateInvocation inv : order) {
            ActiveUse au = cycUses.get(inv.stepIndex());
            for (int outU : au.outputsPerBatch.keySet()) {
                if (earlierConsumed.contains(outU) && netDelta.getOrDefault(outU, 0L) >= 0L) {
                    return false;
                }
            }
            earlierConsumed.addAll(au.inputsPerBatch.keySet());
        }
        return true;
    }

    private static @Nullable SubSolveOutcome prescreenUnseedableCyclicSccs(
        ConeLpBuilder.BuiltConeLp built,
        List<ActiveUse> activeUses,
        List<List<Integer>> sccsTopo,
        double[] lpStockFlow,
        double[] lpAcqFlow,
        double[] lpLineFlow,
        double[] dual,
        AssemblyWorkspace ws
    ) {
        ConeModel cone = built.cone();
        IndexedRecipeGraph ig = cone.graph instanceof IndexedRecipeGraph indexed ? indexed : null;
        Map<Integer, Long> remStock = collectFreeStockMap(ws);
        Set<Integer> mergedBlockedCats = new HashSet<>(built.options().blockedCatalysts());
        mergedBlockedCats.addAll(ws.forbiddenCatalysts);
        Set<Integer> baseMask = new HashSet<>(built.options().maskedLocalRecipes());
        baseMask.addAll(ws.subLpCache.knownDupeRecipes);
        if (!ws.allowConservedContainerLoops) {
            baseMask.addAll(ws.subLpCache.knownConservedContainerRecipes);
        }

        Map<ComponentStackKey, String> combinedReasons = new TreeMap<>();
        Set<Integer> batchVictims = new LinkedHashSet<>();

        for (List<Integer> scc : sccsTopo) {
            boolean isCyclic = scc.size() > 1 || hasSelfDependency(cone, activeUses.get(scc.get(0)));
            if (!isCyclic) {
                continue;
            }
            int k = scc.size();
            List<ActiveUse> cycUses = new ArrayList<>(k);
            Set<Integer> sccRecipes = new HashSet<>(k * 2);
            List<CycleRationalizer.BoundSinglyStep> ratSteps = new ArrayList<>(k);
            double[] flows = new double[k];
            Set<Integer> touchedRes = new TreeSet<>();
            Map<Integer, Double> contNet = new HashMap<>();

            for (int i = 0; i < k; i++) {
                ActiveUse au = activeUses.get(scc.get(i));
                cycUses.add(au);
                sccRecipes.add(au.localRecipe);
                ratSteps.add(new CycleRationalizer.BoundSinglyStep(au.localRecipe, au.inputsPerBatch, au.outputsPerBatch));
                flows[i] = au.flow;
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

            CycleRationalizer.RationalizedCycle rat = CycleRationalizer.rationalize(ratSteps, flows, internalClosed);
            if (rat == null) {
                continue;
            }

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
                    double du = built.dualOfResource(dual, u);
                    extCost[u] = Double.isFinite(du) && du > 0.0 ? du : 5.0;
                }
            }
            for (int r = 0; r < cone.recipeCount; r++) {
                if (!cone.lpRecActive[r] || sccRecipes.contains(r) || baseMask.contains(r)) {
                    continue;
                }
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int outU = cone.outRes[oi];
                    if (!extProd[outU]) {
                        extProd[outU] = true;
                        double du = built.dualOfResource(dual, outU);
                        extCost[outU] = Double.isFinite(du) && du > 0.0 ? du : 20.0;
                    }
                }
            }

            BootstrapSeedAnalyzer.AnalysisResult analysis = BootstrapSeedAnalyzer.analyze(
                specs,
                ws.availStock,
                extProd,
                extCost
            );
            Map<Integer, Long> missingSeeds = new TreeMap<>();
            for (var se : analysis.workingSeeds().entrySet()) {
                int su = se.getKey();
                long needSeed = se.getValue();
                long covered = ws.netAvailableBeforeLoops(su);
                if (covered < needSeed) {
                    missingSeeds.put(su, needSeed - covered);
                }
            }
            if (missingSeeds.isEmpty()) {
                continue;
            }

            Set<Integer> seedMask = buildSeedBootstrapMask(cone, ig, sccRecipes, missingSeeds.keySet());
            seedMask.addAll(baseMask);
            Map<Integer, Long> unreachableSeeds = new TreeMap<>();
            for (var se : missingSeeds.entrySet()) {
                int su = se.getKey();
                if (!isTargetReachableInSubCone(
                    cone,
                    su,
                    seedMask,
                    mergedBlockedCats,
                    built.options().allowLastResort(),
                    remStock,
                    ws
                )) {
                    unreachableSeeds.put(su, se.getValue());
                }
            }
            if (unreachableSeeds.isEmpty()) {
                continue;
            }

            for (int su : unreachableSeeds.keySet()) {
                combinedReasons.put(cone.resKeys[su], ErrorCodes.errMissingCycleSeed);
            }
            boolean allUnreachableAreCatalystSeeds = true;
            Set<Integer> seedBearing = new HashSet<>();
            for (ActiveUse au : cycUses) {
                boolean touchesInputSeed = false;
                boolean touchesCatSeed = false;
                for (int su : unreachableSeeds.keySet()) {
                    if (au.inputsPerBatch.containsKey(su)) {
                        touchesInputSeed = true;
                    }
                }
                int catS = cone.catStart[au.localRecipe];
                for (int ci = 0; ci < au.catBindings.length; ci++) {
                    int cu = au.catBindings[ci];
                    if (unreachableSeeds.containsKey(cu)) {
                        touchesCatSeed = true;
                        if (isCatalystIndependentlyUnbootstrappable(ws, built.options(), cu, remStock)) {
                            ws.failedCatalystResources.add(cu);
                            ws.failedCatalystRecipes.add(au.localRecipe);
                            // Also screen sibling candidates in the same catalyst slot in <1ms so an
                            // entire unbootstrappable catalyst tag collapses in 1 outer round instead of k.
                            screenSiblingCatalystsInSlot(
                                ws,
                                built.options(),
                                catS + ci,
                                cu,
                                mergedBlockedCats,
                                remStock
                            );
                        }
                    }
                }
                if (touchesInputSeed) {
                    allUnreachableAreCatalystSeeds = false;
                }
                if (touchesInputSeed || touchesCatSeed) {
                    seedBearing.add(au.localRecipe);
                }
            }
            boolean addedGlobalSelfSeedVictims = false;
            int[] lpProdStart = cone.lpProdStart();
            int[] lpProdRecipe = cone.lpProdRecipe();
            for (int su : unreachableSeeds.keySet()) {
                if (!isTargetReachableInSubCone(
                    cone,
                    su,
                    baseMask,
                    mergedBlockedCats,
                    built.options().allowLastResort(),
                    remStock,
                    ws
                )) {
                    for (int pi = lpProdStart[su]; pi < lpProdStart[su + 1]; pi++) {
                        int r = lpProdRecipe[pi];
                        if (cone.lpRecActive[r]
                                && !baseMask.contains(r)
                                && !built.options().maskedLocalRecipes().contains(r)
                                && recipeStrictlyRequiresInput(cone, r, su)) {
                            batchVictims.add(r);
                            addedGlobalSelfSeedVictims = true;
                        }
                    }
                }
            }
            if (!addedGlobalSelfSeedVictims && (!allUnreachableAreCatalystSeeds || ws.failedCatalystResources.isEmpty())) {
                List<Integer> cands = new ArrayList<>(seedBearing.isEmpty() ? sccRecipes : seedBearing);
                Collections.sort(cands);
                int victim = pickCatalystSubCutVictim(cone, cands, built.options().maskedLocalRecipes());
                if (victim >= 0) {
                    batchVictims.add(victim);
                }
            }
        }

        if (!batchVictims.isEmpty() || !ws.failedCatalystResources.isEmpty()) {
            return SubSolveOutcome.unseedable(combinedReasons, List.copyOf(batchVictims));
        }
        return null;
    }

    private static SubSolveOutcome bootstrapExternally(
        ConeLpBuilder.BuiltConeLp parentBuilt,
        Set<Integer> maskedExtraRecipes,
        Map<Integer, Long> neededResources,
        AssemblyWorkspace ws,
        @Nullable WorkBudget budget,
        int nextDepth
    ) {
        ConeModel cone = parentBuilt.cone();
        Set<Integer> mergedMask = new HashSet<>(parentBuilt.options().maskedLocalRecipes());
        mergedMask.addAll(maskedExtraRecipes);
        mergedMask.addAll(ws.subLpCache.knownDupeRecipes);
        if (!ws.allowConservedContainerLoops) {
            mergedMask.addAll(ws.subLpCache.knownConservedContainerRecipes);
        }

        // Zero-LP fast path: if every demanded seed has no unmasked producer and can be satisfied
        // directly from free stock / automated lines / acquisition, fulfill without solving a sub-LP.
        if (tryDirectBootstrapNoProducers(cone, mergedMask, parentBuilt.options().allowLastResort(), neededResources, ws)) {
            return SubSolveOutcome.success();
        }
        if (budget != null && budget.isHardTimeExceeded()) {
            return SubSolveOutcome.fail(Map.of());
        }

        Map<Integer, Long> remStock = collectFreeStockMap(ws);
        Set<Integer> mergedBlockedCats = new HashSet<>(parentBuilt.options().blockedCatalysts());
        mergedBlockedCats.addAll(ws.forbiddenCatalysts);
        for (var e : neededResources.entrySet()) {
            if (e.getValue() > 0L
                    && !isTargetReachableInSubCone(
                        cone,
                        e.getKey(),
                        mergedMask,
                        mergedBlockedCats,
                        parentBuilt.options().allowLastResort(),
                        remStock,
                        ws
                    )) {
                return SubSolveOutcome.fail(Map.of());
            }
        }
        ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
            mergedMask,
            parentBuilt.options().allowLastResort(),
            parentBuilt.options().enforcePinnedPreference(),
            neededResources,
            remStock,
            parentBuilt.options().irlsDelta(),
            mergedBlockedCats
        );
        SubLpCache.CachedSubLp solved = ws.subLpCache.buildAndSolve(
            parentBuilt.cone(),
            parentBuilt.request(),
            ws.weights,
            ws.meta,
            subOpts,
            budget
        );
        ConeLpBuilder.BuiltConeLp subLp = solved.built();
        RevisedSimplexSolver.SolveResult subRes = solved.result();
        if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
            return SubSolveOutcome.fail(Map.of());
        }
        WorkspaceCheckpoint cp = ws.checkpoint();
        SubSolveOutcome out = assembleSubproblem(subLp, subRes, neededResources, ws, budget, nextDepth, false, true);
        if (!out.ok) {
            ws.restore(cp);
        }
        return out;
    }

    private static boolean tryDirectBootstrapNoProducers(
        ConeModel cone,
        Set<Integer> maskedRecipes,
        boolean allowLastResort,
        Map<Integer, Long> neededResources,
        AssemblyWorkspace ws
    ) {
        if (neededResources.isEmpty()) {
            return true;
        }
        int[] lpProdStart = cone.lpProdStart();
        int[] lpProdRecipe = cone.lpProdRecipe();
        for (var e : neededResources.entrySet()) {
            int u = e.getKey();
            long need = e.getValue();
            if (need <= 0L) continue;
            if (cone.bannedRes[u]) return false;
            for (int pi = lpProdStart[u]; pi < lpProdStart[u + 1]; pi++) {
                int r = lpProdRecipe[pi];
                if (maskedRecipes.contains(r)) continue;
                if (!allowLastResort && cone.recAdvisory[r] == RecipeAdvisory.lastResort && !cone.recPinned[r]) {
                    continue;
                }
                return false;
            }
            long avail = ws.freeConsumableStock(u);
            if (cone.bestLine[u] != null) {
                continue;
            }
            long acqCap = remainingAcquireCap(cone, ws, u);
            if (SafeMath.addSaturating(avail, acqCap) < need) {
                return false;
            }
        }
        for (var e : neededResources.entrySet()) {
            int u = e.getKey();
            long need = e.getValue();
            if (need <= 0L) continue;
            long fromStock = Math.min(need, ws.freeConsumableStock(u));
            if (fromStock > 0L) {
                ws.availStock[u] -= fromStock;
                need -= fromStock;
            }
            if (need > 0L && cone.bestLine[u] != null) {
                ws.linePullAmounts[u] = SafeMath.addSaturating(ws.linePullAmounts[u], need);
                need = 0L;
            }
            if (need > 0L) {
                ws.acquireAmounts[u] = SafeMath.addSaturating(ws.acquireAmounts[u], need);
            }
        }
        return true;
    }

    private static boolean isCatalystIndependentlyUnbootstrappable(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        int cu,
        Map<Integer, Long> remStock
    ) {
        ConeModel cone = ws.cone;
        if (cu < 0 || cu >= cone.nodeCount) {
            return false;
        }
        if (ws.initialStock[cu] > 0L || cone.bestLine[cu] != null || remainingAcquireCap(cone, ws, cu) > 0L) {
            return false;
        }
        Set<Integer> forbiddenSet = new HashSet<>(ws.forbiddenCatalysts);
        forbiddenSet.add(cu);
        Set<Integer> blockedCats = new HashSet<>(baseOpts.blockedCatalysts());
        blockedCats.addAll(forbiddenSet);
        Set<Integer> catMask = buildCatalystBootstrapMask(ws, baseOpts, forbiddenSet, blockedCats);
        if (ws.subLpCache.isKnownUnbootstrappable(
            cu,
            1L,
            baseOpts.allowLastResort(),
            catMask,
            blockedCats,
            remStock
        )) {
            return true;
        }
        return !isTargetReachableInSubCone(
            cone,
            cu,
            catMask,
            blockedCats,
            baseOpts.allowLastResort(),
            remStock,
            ws
        );
    }

    private static SubSolveOutcome missingSeedFailure(
        ConeModel cone,
        ConeLpBuilder.BuildOptions baseOpts,
        Map<Integer, Long> missingSeeds,
        Map<Integer, Long> fallbackRes,
        Set<Integer> sccRecipes,
        List<ActiveUse> cycUses,
        AssemblyWorkspace ws,
        int depth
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
        Set<Integer> seedSet = missingSeeds.keySet();
        Set<Integer> seedBearing = new HashSet<>();
        Map<Integer, Long> remStock = depth == 0 ? collectFreeStockMap(ws) : Map.of();
        for (ActiveUse au : cycUses) {
            boolean touchesSeed = false;
            for (int su : seedSet) {
                if (au.inputsPerBatch.containsKey(su)) {
                    touchesSeed = true;
                    break;
                }
            }
            int catS = cone.catStart[au.localRecipe];
            for (int ci = 0; ci < au.catBindings.length; ci++) {
                int cu = au.catBindings[ci];
                if (seedSet.contains(cu)) {
                    touchesSeed = true;
                    if (depth == 0
                            && remStock.getOrDefault(cu, 0L) <= 0L
                            && (isCatalystIndependentlyUnbootstrappable(ws, baseOpts, cu, remStock)
                                    || (!au.inputsPerBatch.containsKey(cu)
                                            && ws.initialStock[cu] <= 0L
                                            && cone.bestLine[cu] == null
                                            && remainingAcquireCap(cone, ws, cu) <= 0L))) {
                        ws.failedCatalystResources.add(cu);
                        ws.failedCatalystRecipes.add(au.localRecipe);
                        screenSiblingCatalystsInSlot(
                            ws,
                            baseOpts,
                            catS + ci,
                            cu,
                            baseOpts.blockedCatalysts(),
                            remStock
                        );
                    }
                }
            }
            if (touchesSeed) {
                seedBearing.add(au.localRecipe);
            }
        }
        if (depth == 0) {
            Set<Integer> batchVictims = new LinkedHashSet<>();
            int[] lpProdStart = cone.lpProdStart();
            int[] lpProdRecipe = cone.lpProdRecipe();
            for (int su : seedSet) {
                if (remStock.getOrDefault(su, 0L) > 0L) {
                    continue;
                }
                for (int pi = lpProdStart[su]; pi < lpProdStart[su + 1]; pi++) {
                    int r = lpProdRecipe[pi];
                    if (cone.lpRecActive[r]
                            && !baseOpts.maskedLocalRecipes().contains(r)
                            && recipeStrictlyRequiresInput(cone, r, su)) {
                        batchVictims.add(r);
                    }
                }
            }
            if (!batchVictims.isEmpty()) {
                return SubSolveOutcome.unseedable(reasons, List.copyOf(batchVictims));
            }
        }
        List<Integer> sortedCycle = new ArrayList<>(seedBearing.isEmpty() ? sccRecipes : seedBearing);
        Collections.sort(sortedCycle);
        int victim = pickCatalystSubCutVictim(cone, sortedCycle, Set.of());
        return SubSolveOutcome.unseedable(reasons, victim >= 0 ? List.of(victim) : sortedCycle);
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

        // Collect all active steps needing an unowned, not-yet-provisioned machine.
        List<MachineConsumerRef> consumers = new ArrayList<>();
        for (CommittedCraft cc : ws.committedCrafts) {
            int r = cc.use.localRecipe;
            if (!cone.recHandCraftable[r]
                    && !cone.recCompatMachines[r].isEmpty()
                    && !ws.isOwnedMachine(r)
                    && !ws.isCoveredByProvisioned(r, cc.use)) {
                consumers.add(new MachineConsumerRef(r, cc.use, null));
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (ActiveUse inner : loop.uses) {
                int r = inner.localRecipe;
                if (!cone.recHandCraftable[r]
                        && !cone.recCompatMachines[r].isEmpty()
                        && !ws.isOwnedMachine(r)
                        && !ws.isCoveredByProvisioned(r, inner)) {
                    consumers.add(new MachineConsumerRef(r, inner, loop));
                }
            }
        }
        if (!consumers.isEmpty()) {
            // Exact BitmaskAndGreedySetCover over distinct unowned compatible machines.
            // Preserve compatibleMachines ordering (conventionMachine / base machine first) and bias ties
            // toward canonical lower-rank / in-cone craftable machines over alphabetical mod alternatives.
            int k = consumers.size();
            Map<MachineEntry, BitSet> coverByMachine = new LinkedHashMap<>();
            Map<MachineEntry, Integer> sampleRecByMachine = new HashMap<>();
            Map<MachineEntry, Integer> bestCompatRank = new HashMap<>();
            for (int i = 0; i < k; i++) {
                int r = consumers.get(i).localRecipe;
                List<MachineEntry> compat = cone.recCompatMachines[r];
                for (int rank = 0; rank < compat.size(); rank++) {
                    MachineEntry m = compat.get(rank);
                    if (!guidance.isWillingToBuild(m)) continue;
                    coverByMachine.computeIfAbsent(m, ignored -> new BitSet(k)).set(i);
                    sampleRecByMachine.putIfAbsent(m, r);
                    bestCompatRank.merge(m, rank, Math::min);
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
                boolean inStock = mu >= 0 && ws.freeConsumableStock(mu) > 0L;
                boolean craftableInCone = mu >= 0 && cone.tier[mu] < ConeModel.infTier && cone.acquireOption[mu] == null;
                double itemCost;
                if (inStock) {
                    itemCost = 0.0;
                } else if (craftableInCone) {
                    // Craftable machine inside the cone: cheaper & preferred over uncraftable/player-prepared stations.
                    itemCost = setup * 0.5 + Math.min(20, cone.tier[mu]) * 2.0;
                } else if (mu >= 0 && cone.acquireOption[mu] != null) {
                    double acq = ws.weights.scalarize(
                        StepCosts.acquireUnitEstimate(cone.resKeys[mu], cone.acquireOption[mu], 1L, cone.freeBase[mu])
                    );
                    itemCost = cone.freeBase[mu] ? acq : Math.max(acq, setup * 1.5 + 60.0);
                } else {
                    // Out-of-cone / player-prepared station: strictly penalized below craftable canonical stations.
                    itemCost = setup * 2.0 + 120.0;
                }
                double rankBias = bestCompatRank.getOrDefault(m, 0) * 5.0;
                double totalCost = ws.provisionedMachines.containsKey(m) ? 0.0 : (setup + itemCost + rankBias);
                cands.add(new BitmaskAndGreedySetCover.CandidateMachine(m, e.getValue(), totalCost));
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
        }

        // Recursively craft newly provisioned machine items up to maxMachineRecursionDepth.
        // Batch all simultaneously reachable pending machines into ONE sub-LP per round so
        // 30+ unowned machines share intermediates cleanly and avoid 30+ cold simplex solves.
        Set<MachineEntry> processed = ws.processedMachines;
        int maxRounds = Math.max(1, Math.min(6, ws.request.profile().maxMachineRecursionDepth() + 1));
        for (int round = 0; round < maxRounds; round++) {
            if (budget != null && budget.isHardTimeExceeded()) {
                break;
            }
            List<ProvisionMeta> pending = new ArrayList<>();
            for (ProvisionMeta pm : ws.provisionedMachines.values()) {
                if (processed.add(pm.machine)) {
                    pending.add(pm);
                }
            }
            if (pending.isEmpty()) break;

            List<ProvisionMeta> toCraft = new ArrayList<>(pending.size());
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
                toCraft.add(pm);
            }
            if (toCraft.isEmpty()) continue;

            List<ProvisionMeta> fallbackSingle = toCraft;
            if (toCraft.size() > 1) {
                Map<Integer, MachineEntry> machineByRes = new HashMap<>(toCraft.size() * 2);
                for (ProvisionMeta pm : toCraft) {
                    int mu = pm.machine.contentKey().map(cone::localRes).orElse(-1);
                    if (mu >= 0) {
                        machineByRes.put(mu, pm.machine);
                    }
                }
                // Mask only direct self-cycle recipes (requiring machine M while producing M) so the
                // batched LP preserves valid cross-machine tech hierarchies (e.g. Furnace -> Infuser -> Crusher).
                Set<Integer> batchMask = new HashSet<>(baseOpts.maskedLocalRecipes());
                batchMask.addAll(ws.subLpCache.knownDupeRecipes);
                if (!ws.allowConservedContainerLoops) {
                    batchMask.addAll(ws.subLpCache.knownConservedContainerRecipes);
                }
                for (int r = 0; r < cone.recipeCount; r++) {
                    if (!cone.recHandCraftable[r] && !ws.isOwnedMachine(r)) {
                        for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                            MachineEntry selfM = machineByRes.get(cone.outRes[oi]);
                            if (selfM != null && cone.recCompatMachines[r].contains(selfM)) {
                                batchMask.add(r);
                                break;
                            }
                        }
                    }
                }
                Map<Integer, Long> remStock = collectFreeStockMap(ws);
                Set<Integer> mergedBlockedCats = new HashSet<>(baseOpts.blockedCatalysts());
                mergedBlockedCats.addAll(ws.forbiddenCatalysts);
                boolean[] reachable = computeReachableResourcesUnderMask(
                    cone,
                    batchMask,
                    mergedBlockedCats,
                    baseOpts.allowLastResort(),
                    remStock,
                    ws
                );
                Map<Integer, Long> batchDemands = new TreeMap<>();
                List<ProvisionMeta> remaining = new ArrayList<>();
                for (ProvisionMeta pm : toCraft) {
                    int mu = pm.machine.contentKey().map(cone::localRes).orElse(-1);
                    if (mu >= 0 && reachable[mu]) {
                        batchDemands.merge(mu, 1L, SafeMath::addSaturating);
                    } else {
                        remaining.add(pm);
                    }
                }
                boolean batchTimedOut = false;
                if (!batchDemands.isEmpty()) {
                    for (int machCut = 0; machCut < 6; machCut++) {
                        if (budget != null && budget.isHardTimeExceeded()) {
                            batchTimedOut = true;
                            break;
                        }
                        ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                            batchMask,
                            baseOpts.allowLastResort(),
                            baseOpts.enforcePinnedPreference(),
                            batchDemands,
                            remStock,
                            baseOpts.irlsDelta(),
                            mergedBlockedCats
                        );
                        SubLpCache.CachedSubLp solved = ws.subLpCache.buildAndSolve(
                            cone,
                            ws.request,
                            ws.weights,
                            ws.meta,
                            subOpts,
                            budget
                        );
                        ConeLpBuilder.BuiltConeLp subLp = solved.built();
                        RevisedSimplexSolver.SolveResult subRes = solved.result();
                        if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
                            if (subRes.status() == RevisedSimplexSolver.Status.budgetExceeded) {
                                batchTimedOut = true;
                            }
                            break;
                        }
                        WorkspaceCheckpoint cp = ws.checkpoint();
                        SubSolveOutcome sub = assembleSubproblem(
                            subLp,
                            subRes,
                            batchDemands,
                            ws,
                            budget,
                            1,
                            false,
                            true
                        );
                        if (sub.ok) {
                            registerNewUnownedMachines(ws, guidance);
                            fallbackSingle = remaining;
                            break;
                        }
                        ws.restore(cp);
                        if (!sub.dupeRecipes.isEmpty()) {
                            if (sub.dupeConservedContainer) {
                                ws.sawConservedContainerCut = true;
                            }
                            boolean addedAny = false;
                            for (int r : sub.dupeRecipes) {
                                if (r >= 0 && r < cone.recipeCount && batchMask.add(r)) {
                                    addedAny = true;
                                    if (sub.dupeConservedContainer) {
                                        ws.subLpCache.knownConservedContainerRecipes.add(r);
                                    } else {
                                        ws.subLpCache.knownDupeRecipes.add(r);
                                    }
                                }
                            }
                            if (addedAny) {
                                continue;
                            }
                        } else if (!sub.unseedableRecipes.isEmpty()) {
                            boolean addedAny = false;
                            for (int r : sub.unseedableRecipes) {
                                if (r >= 0 && r < cone.recipeCount && batchMask.add(r)) {
                                    addedAny = true;
                                }
                            }
                            if (addedAny) {
                                continue;
                            }
                        }
                        break;
                    }
                }
                if (batchTimedOut) {
                    break;
                }
            }

            for (ProvisionMeta pm : fallbackSingle) {
                if (budget != null && budget.isHardTimeExceeded()) {
                    break;
                }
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
                machMask.addAll(ws.subLpCache.knownDupeRecipes);
                if (!ws.allowConservedContainerLoops) {
                    machMask.addAll(ws.subLpCache.knownConservedContainerRecipes);
                }
                for (int r = 0; r < cone.recipeCount; r++) {
                    if (!cone.recHandCraftable[r]
                            && !ws.isOwnedMachine(r)
                            && cone.recCompatMachines[r].contains(pm.machine)) {
                        machMask.add(r);
                    }
                }
                Map<Integer, Long> mDemand = Map.of(mu, 1L);
                Map<Integer, Long> remStock = collectFreeStockMap(ws);
                Set<Integer> mergedBlockedCats = new HashSet<>(baseOpts.blockedCatalysts());
                mergedBlockedCats.addAll(ws.forbiddenCatalysts);
                boolean crafted = false;
                boolean singleTimedOut = false;
                for (int singleCut = 0; singleCut < 3; singleCut++) {
                    if (budget != null && budget.isHardTimeExceeded()) {
                        singleTimedOut = true;
                        break;
                    }
                    if (!isTargetReachableInSubCone(
                        cone,
                        mu,
                        machMask,
                        mergedBlockedCats,
                        baseOpts.allowLastResort(),
                        remStock,
                        ws
                    )) {
                        break;
                    }
                    ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                        machMask,
                        baseOpts.allowLastResort(),
                        baseOpts.enforcePinnedPreference(),
                        mDemand,
                        remStock,
                        baseOpts.irlsDelta(),
                        mergedBlockedCats
                    );
                    SubLpCache.CachedSubLp solved = ws.subLpCache.buildAndSolve(
                        cone,
                        ws.request,
                        ws.weights,
                        ws.meta,
                        subOpts,
                        budget
                    );
                    ConeLpBuilder.BuiltConeLp subLp = solved.built();
                    RevisedSimplexSolver.SolveResult subRes = solved.result();
                    if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
                        if (subRes.status() == RevisedSimplexSolver.Status.budgetExceeded) {
                            singleTimedOut = true;
                        }
                        break;
                    }
                    WorkspaceCheckpoint cp = ws.checkpoint();
                    SubSolveOutcome sub = assembleSubproblem(
                        subLp,
                        subRes,
                        mDemand,
                        ws,
                        budget,
                        1,
                        false,
                        true
                    );
                    if (sub.ok) {
                        registerNewUnownedMachines(ws, guidance);
                        crafted = true;
                        break;
                    }
                    ws.restore(cp);
                    if (!sub.dupeRecipes.isEmpty()) {
                        if (sub.dupeConservedContainer) {
                            ws.sawConservedContainerCut = true;
                        }
                        boolean addedAny = false;
                        for (int r : sub.dupeRecipes) {
                            if (r >= 0 && r < cone.recipeCount && machMask.add(r)) {
                                addedAny = true;
                                if (sub.dupeConservedContainer) {
                                    ws.subLpCache.knownConservedContainerRecipes.add(r);
                                } else {
                                    ws.subLpCache.knownDupeRecipes.add(r);
                                }
                            }
                        }
                        if (addedAny) {
                            continue;
                        }
                    } else if (!sub.unseedableRecipes.isEmpty()) {
                        boolean addedAny = false;
                        for (int r : sub.unseedableRecipes) {
                            if (r >= 0 && r < cone.recipeCount && machMask.add(r)) {
                                addedAny = true;
                            }
                        }
                        if (addedAny) {
                            continue;
                        }
                    }
                    break;
                }
                if (singleTimedOut) {
                    break;
                }
                if (!crafted) {
                    ws.playerPreparedMachines.add(pm.machine);
                }
            }
        }
        return true;
    }

    private static Map<Integer, Long> collectFreeStockMap(AssemblyWorkspace ws) {
        if (!ws.hasAnyInitialStock) {
            return Map.of();
        }
        Map<Integer, Long> remStock = new HashMap<>();
        for (int u = 0; u < ws.availStock.length; u++) {
            long free = ws.freeConsumableStock(u);
            if (free > 0L) remStock.put(u, free);
        }
        return remStock;
    }

    private static boolean recipeStrictlyRequiresInput(ConeModel cone, int r, int resU) {
        if (cone.graph instanceof IndexedRecipeGraph ig) {
            Map<ComponentStackKey, Long> selfSeeds = ig.selfAmplifyingSeedsOf(cone.recCompactId[r]);
            if (!selfSeeds.isEmpty()) {
                for (ComponentStackKey sk : selfSeeds.keySet()) {
                    if (cone.localRes(sk) == resU) {
                        return true;
                    }
                }
            }
        }
        for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
            boolean hasTarget = false;
            boolean hasOther = false;
            for (int c = cone.lpInClassStart[pos]; c < cone.lpInClassStart[pos + 1]; c++) {
                int rep = cone.lpClassRep[c];
                if (cone.bannedRes[rep]) {
                    continue;
                }
                if (rep == resU) {
                    hasTarget = true;
                } else {
                    hasOther = true;
                    break;
                }
            }
            if (hasTarget && !hasOther) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTargetReachableInSubCone(
        ConeModel cone,
        int targetU,
        Set<Integer> mask,
        Set<Integer> blockedCats,
        boolean allowLastResort,
        Map<Integer, Long> remStock,
        AssemblyWorkspace ws
    ) {
        if (targetU < 0 || targetU >= cone.nodeCount || cone.bannedRes[targetU]) {
            return false;
        }
        if (cone.freeBase[targetU]
                || cone.bestLine[targetU] != null
                || remStock.getOrDefault(targetU, 0L) > 0L
                || remainingAcquireCap(cone, ws, targetU) > 0L) {
            return true;
        }

        // Step 1: Backward BFS over the target's sub-cone to collect only potentially relevant nodes/recipes.
        IndexedRecipeGraph ig = cone.graph instanceof IndexedRecipeGraph indexed ? indexed : null;
        boolean[] inBackNode = new boolean[cone.nodeCount];
        boolean[] inBackRec = new boolean[cone.recipeCount];
        IntArrayList subNodes = new IntArrayList(32);
        IntArrayList subRecipes = new IntArrayList(32);
        int[] lpProdStart = cone.lpProdStart();
        int[] lpProdRecipe = cone.lpProdRecipe();

        inBackNode[targetU] = true;
        subNodes.add(targetU);
        for (int head = 0; head < subNodes.size(); head++) {
            int u = subNodes.getInt(head);
            // Trivially reachable nodes are already seeded in Step 2, so expanding their producers
            // (e.g. hundreds of base-material or ore-processing recipes) cannot improve reachability.
            if (u != targetU && isTriviallyReachable(cone, ws, remStock, u)) {
                continue;
            }
            for (int pi = lpProdStart[u]; pi < lpProdStart[u + 1]; pi++) {
                int r = lpProdRecipe[pi];
                if (inBackRec[r] || !cone.lpRecActive[r] || mask.contains(r)) {
                    continue;
                }
                if (!allowLastResort && cone.recAdvisory[r] == RecipeAdvisory.lastResort && !cone.recPinned[r]) {
                    continue;
                }
                if (!hasUnblockedCatalystCandidates(cone, r, blockedCats)) {
                    continue;
                }
                inBackRec[r] = true;
                subRecipes.add(r);
                for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                    for (int c = cone.lpInClassStart[pos]; c < cone.lpInClassStart[pos + 1]; c++) {
                        int rep = cone.lpClassRep[c];
                        if (!cone.bannedRes[rep] && !inBackNode[rep]) {
                            inBackNode[rep] = true;
                            subNodes.add(rep);
                        }
                    }
                }
                if (ig != null) {
                    Map<ComponentStackKey, Long> selfSeeds = ig.selfAmplifyingSeedsOf(cone.recCompactId[r]);
                    if (!selfSeeds.isEmpty()) {
                        for (ComponentStackKey sk : selfSeeds.keySet()) {
                            int su = cone.localRes(sk);
                            if (su >= 0 && su < cone.nodeCount && !cone.bannedRes[su] && !inBackNode[su]) {
                                inBackNode[su] = true;
                                subNodes.add(su);
                            }
                        }
                    }
                }
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    if (hasTriviallySatisfiedCatalyst(cone, cpos, blockedCats, remStock, ws)) {
                        continue;
                    }
                    int cs = cone.catCandStart[cpos];
                    int ce = cone.catCandStart[cpos + 1];
                    if (cs < ce) {
                        for (int i = cs; i < ce; i++) {
                            int cu = cone.catCandRes[i];
                            if (!cone.bannedRes[cu] && !blockedCats.contains(cu) && !inBackNode[cu]) {
                                inBackNode[cu] = true;
                                subNodes.add(cu);
                            }
                        }
                    } else {
                        for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                            int cu = cone.lpCatCandRes[i];
                            if (!cone.bannedRes[cu] && !blockedCats.contains(cu) && !inBackNode[cu]) {
                                inBackNode[cu] = true;
                                subNodes.add(cu);
                            }
                        }
                    }
                }
            }
        }
        if (subRecipes.isEmpty()) {
            return false;
        }

        // Step 2: Linear-time O(|E_sub|) Horn-SAT forward reachability over the backward sub-cone.
        int subRecCount = subRecipes.size();
        int totalSlots = 0;
        for (int i = 0; i < subRecCount; i++) {
            int r = subRecipes.getInt(i);
            totalSlots += cone.inStart[r + 1] - cone.inStart[r];
            if (ig != null) {
                Map<ComponentStackKey, Long> selfSeeds = ig.selfAmplifyingSeedsOf(cone.recCompactId[r]);
                if (!selfSeeds.isEmpty()) {
                    totalSlots += selfSeeds.size();
                }
            }
            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                if (!hasTriviallySatisfiedCatalyst(cone, cpos, blockedCats, remStock, ws)) {
                    totalSlots++;
                }
            }
        }
        int[] unsatSlots = new int[subRecCount];
        int[] slotToRec = new int[totalSlots];
        boolean[] slotSat = new boolean[totalSlots];
        Int2ObjectOpenHashMap<IntArrayList> repToSlots = new Int2ObjectOpenHashMap<>(subNodes.size() * 2);
        int slotCursor = 0;

        boolean[] reached = new boolean[cone.nodeCount];
        IntArrayList queue = new IntArrayList(subNodes.size());
        for (int i = 0; i < subNodes.size(); i++) {
            int u = subNodes.getInt(i);
            if (cone.freeBase[u]
                    || cone.bestLine[u] != null
                    || remStock.getOrDefault(u, 0L) > 0L
                    || remainingAcquireCap(cone, ws, u) > 0L) {
                reached[u] = true;
                queue.add(u);
            }
        }

        for (int ri = 0; ri < subRecCount; ri++) {
            int r = subRecipes.getInt(ri);
            int inS = cone.inStart[r];
            int inE = cone.inStart[r + 1];
            Map<ComponentStackKey, Long> selfSeeds = ig != null
                    ? ig.selfAmplifyingSeedsOf(cone.recCompactId[r])
                    : Map.of();
            int catUnsat = 0;
            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                if (!hasTriviallySatisfiedCatalyst(cone, cpos, blockedCats, remStock, ws)) {
                    catUnsat++;
                }
            }
            unsatSlots[ri] = (inE - inS) + selfSeeds.size() + catUnsat;
            if (unsatSlots[ri] == 0) {
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int ou = cone.outRes[oi];
                    if (ou == targetU) {
                        return true;
                    }
                    if (inBackNode[ou] && !cone.bannedRes[ou] && !reached[ou]) {
                        reached[ou] = true;
                        queue.add(ou);
                    }
                }
                continue;
            }
            for (int pos = inS; pos < inE; pos++) {
                int sid = slotCursor++;
                slotToRec[sid] = ri;
                for (int c = cone.lpInClassStart[pos]; c < cone.lpInClassStart[pos + 1]; c++) {
                    int rep = cone.lpClassRep[c];
                    if (!cone.bannedRes[rep]) {
                        addIntListEntry(repToSlots, rep, sid);
                    }
                }
            }
            if (!selfSeeds.isEmpty()) {
                for (ComponentStackKey sk : selfSeeds.keySet()) {
                    int sid = slotCursor++;
                    slotToRec[sid] = ri;
                    int su = cone.localRes(sk);
                    if (su >= 0 && su < cone.nodeCount && !cone.bannedRes[su]) {
                        addIntListEntry(repToSlots, su, sid);
                    }
                }
            }
            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                if (hasTriviallySatisfiedCatalyst(cone, cpos, blockedCats, remStock, ws)) {
                    continue;
                }
                int sid = slotCursor++;
                slotToRec[sid] = ri;
                int cs = cone.catCandStart[cpos];
                int ce = cone.catCandStart[cpos + 1];
                if (cs < ce) {
                    for (int i = cs; i < ce; i++) {
                        int cu = cone.catCandRes[i];
                        if (!cone.bannedRes[cu] && !blockedCats.contains(cu)) {
                            addIntListEntry(repToSlots, cu, sid);
                        }
                    }
                } else {
                    for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                        int cu = cone.lpCatCandRes[i];
                        if (!cone.bannedRes[cu] && !blockedCats.contains(cu)) {
                            addIntListEntry(repToSlots, cu, sid);
                        }
                    }
                }
            }
        }

        for (int head = 0; head < queue.size(); head++) {
            int u = queue.getInt(head);
            if (u == targetU) {
                return true;
            }
            IntArrayList slots = repToSlots.get(u);
            if (slots == null) {
                continue;
            }
            for (int si = 0, sLen = slots.size(); si < sLen; si++) {
                int sid = slots.getInt(si);
                if (slotSat[sid]) {
                    continue;
                }
                slotSat[sid] = true;
                int ri = slotToRec[sid];
                if (--unsatSlots[ri] == 0) {
                    int r = subRecipes.getInt(ri);
                    for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                        int ou = cone.outRes[oi];
                        if (ou == targetU) {
                            return true;
                        }
                        if (inBackNode[ou] && !cone.bannedRes[ou] && !reached[ou]) {
                            reached[ou] = true;
                            queue.add(ou);
                        }
                    }
                }
            }
        }
        return reached[targetU];
    }

    private static boolean isTriviallyReachable(
        ConeModel cone,
        AssemblyWorkspace ws,
        Map<Integer, Long> remStock,
        int u
    ) {
        return cone.freeBase[u]
                || cone.bestLine[u] != null
                || remStock.getOrDefault(u, 0L) > 0L
                || remainingAcquireCap(cone, ws, u) > 0L;
    }

    private static boolean hasTriviallySatisfiedCatalyst(
        ConeModel cone,
        int cpos,
        Set<Integer> blockedCats,
        Map<Integer, Long> remStock,
        AssemblyWorkspace ws
    ) {
        int cs = cone.catCandStart[cpos];
        int ce = cone.catCandStart[cpos + 1];
        if (cs < ce) {
            for (int i = cs; i < ce; i++) {
                int cu = cone.catCandRes[i];
                if (!cone.bannedRes[cu]
                        && !blockedCats.contains(cu)
                        && (ws.availStock[cu] > 0L || isTriviallyReachable(cone, ws, remStock, cu))) {
                    return true;
                }
            }
        } else {
            for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                int cu = cone.lpCatCandRes[i];
                if (!cone.bannedRes[cu]
                        && !blockedCats.contains(cu)
                        && (ws.availStock[cu] > 0L || isTriviallyReachable(cone, ws, remStock, cu))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void screenSiblingCatalystsInSlot(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        int cpos,
        int failedCu,
        Set<Integer> excludedCats,
        Map<Integer, Long> remStock
    ) {
        screenSiblingCatalystsInSlot(ws, baseOpts, cpos, failedCu, excludedCats, remStock, null);
    }

    private static void screenSiblingCatalystsInSlot(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        int cpos,
        int failedCu,
        Set<Integer> excludedCats,
        Map<Integer, Long> remStock,
        @Nullable IntOpenHashSet visitedSiblings
    ) {
        ConeModel cone = ws.cone;
        int cs = cone.catCandStart[cpos];
        int ce = cone.catCandStart[cpos + 1];
        if (cs < ce) {
            for (int si = cs; si < ce; si++) {
                int sibU = cone.catCandRes[si];
                if (sibU != failedCu
                        && !excludedCats.contains(sibU)
                        && !ws.failedCatalystResources.contains(sibU)
                        && (visitedSiblings == null || visitedSiblings.add(sibU))
                        && isCatalystIndependentlyUnbootstrappable(ws, baseOpts, sibU, remStock)) {
                    ws.failedCatalystResources.add(sibU);
                }
            }
        } else {
            for (int si = cone.lpCatCandStart[cpos]; si < cone.lpCatCandStart[cpos + 1]; si++) {
                int sibU = cone.lpCatCandRes[si];
                if (sibU != failedCu
                        && !excludedCats.contains(sibU)
                        && !ws.failedCatalystResources.contains(sibU)
                        && (visitedSiblings == null || visitedSiblings.add(sibU))
                        && isCatalystIndependentlyUnbootstrappable(ws, baseOpts, sibU, remStock)) {
                    ws.failedCatalystResources.add(sibU);
                }
            }
        }
    }

    private static void screenSiblingCatalystsInCommittedUses(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        int failedCu,
        Map<Integer, Long> remStock
    ) {
        ConeModel cone = ws.cone;
        Set<Integer> excluded = baseOpts.blockedCatalysts();
        IntOpenHashSet visitedSiblings = new IntOpenHashSet();
        for (CommittedCraft cc : ws.committedCrafts) {
            int catS = cone.catStart[cc.use.localRecipe];
            for (int ci = 0; ci < cc.use.catBindings.length; ci++) {
                if (cc.use.catBindings[ci] == failedCu) {
                    screenSiblingCatalystsInSlot(ws, baseOpts, catS + ci, failedCu, excluded, remStock, visitedSiblings);
                }
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (ActiveUse inner : loop.uses) {
                int catS = cone.catStart[inner.localRecipe];
                for (int ci = 0; ci < inner.catBindings.length; ci++) {
                    if (inner.catBindings[ci] == failedCu) {
                        screenSiblingCatalystsInSlot(ws, baseOpts, catS + ci, failedCu, excluded, remStock, visitedSiblings);
                    }
                }
            }
        }
    }

    private static boolean hasUnblockedCatalystCandidates(ConeModel cone, int r, Set<Integer> blockedCats) {
        for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
            boolean ok = false;
            int cs = cone.catCandStart[cpos];
            int ce = cone.catCandStart[cpos + 1];
            if (cs < ce) {
                for (int i = cs; i < ce; i++) {
                    int cu = cone.catCandRes[i];
                    if (!cone.bannedRes[cu] && !blockedCats.contains(cu)) {
                        ok = true;
                        break;
                    }
                }
            } else {
                for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                    int cu = cone.lpCatCandRes[i];
                    if (!cone.bannedRes[cu] && !blockedCats.contains(cu)) {
                        ok = true;
                        break;
                    }
                }
            }
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean[] computeReachableResourcesUnderMask(
        ConeModel cone,
        Set<Integer> mask,
        Set<Integer> blockedCats,
        boolean allowLastResort,
        Map<Integer, Long> remStock,
        AssemblyWorkspace ws
    ) {
        int n = cone.nodeCount;
        boolean[] reach = new boolean[n];
        for (int u = 0; u < n; u++) {
            if (cone.bannedRes[u]) continue;
            if (cone.freeBase[u]
                    || cone.bestLine[u] != null
                    || remStock.getOrDefault(u, 0L) > 0L
                    || remainingAcquireCap(cone, ws, u) > 0L) {
                reach[u] = true;
            }
        }
        boolean[] maskedRec = new boolean[cone.recipeCount];
        for (int r : mask) {
            if (r >= 0 && r < maskedRec.length) maskedRec[r] = true;
        }
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 64) {
            changed = false;
            for (int r = 0; r < cone.recipeCount; r++) {
                if (!cone.lpRecActive[r] || maskedRec[r]) continue;
                if (!allowLastResort && cone.recAdvisory[r] == RecipeAdvisory.lastResort && !cone.recPinned[r]) {
                    continue;
                }
                if (!hasUnblockedCatalystCandidates(cone, r, blockedCats)) {
                    continue;
                }
                boolean hasUnreachedOut = false;
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int ou = cone.outRes[oi];
                    if (!cone.bannedRes[ou] && !reach[ou]) {
                        hasUnreachedOut = true;
                        break;
                    }
                }
                if (!hasUnreachedOut) continue;
                boolean allIns = true;
                for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                    boolean slotOk = false;
                    for (int c = cone.lpInClassStart[pos]; c < cone.lpInClassStart[pos + 1]; c++) {
                        if (reach[cone.lpClassRep[c]]) {
                            slotOk = true;
                            break;
                        }
                    }
                    if (!slotOk) {
                        allIns = false;
                        break;
                    }
                }
                if (!allIns) continue;
                boolean allCats = true;
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    if (hasTriviallySatisfiedCatalyst(cone, cpos, blockedCats, remStock, ws)) {
                        continue;
                    }
                    boolean catOk = false;
                    int cs = cone.catCandStart[cpos];
                    int ce = cone.catCandStart[cpos + 1];
                    if (cs < ce) {
                        for (int i = cs; i < ce; i++) {
                            int cu = cone.catCandRes[i];
                            if (!cone.bannedRes[cu] && !blockedCats.contains(cu) && reach[cu]) {
                                catOk = true;
                                break;
                            }
                        }
                    } else {
                        for (int i = cone.lpCatCandStart[cpos]; i < cone.lpCatCandStart[cpos + 1]; i++) {
                            int cu = cone.lpCatCandRes[i];
                            if (!cone.bannedRes[cu] && !blockedCats.contains(cu) && reach[cu]) {
                                catOk = true;
                                break;
                            }
                        }
                    }
                    if (!catOk) {
                        allCats = false;
                        break;
                    }
                }
                if (!allCats) continue;
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int ou = cone.outRes[oi];
                    if (!cone.bannedRes[ou] && !reach[ou]) {
                        reach[ou] = true;
                        changed = true;
                    }
                }
            }
        }
        return reach;
    }

    private static void registerNewUnownedMachines(AssemblyWorkspace ws, HumanGuidanceView guidance) {
        ConeModel cone = ws.cone;
        for (CommittedCraft cc : ws.committedCrafts) {
            ensureUseMachineProvisioned(ws, cone, cc.use, guidance);
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (ActiveUse inner : loop.uses) {
                ensureUseMachineProvisioned(ws, cone, inner, guidance);
            }
        }
    }

    private static void ensureUseMachineProvisioned(
        AssemblyWorkspace ws,
        ConeModel cone,
        ActiveUse use,
        HumanGuidanceView guidance
    ) {
        int r = use.localRecipe;
        if (!cone.recHandCraftable[r] && !cone.recCompatMachines[r].isEmpty() && !ws.isOwnedMachine(r)) {
            // Always reuse an already-provisioned compatible machine first to prevent duplicate stations
            // (e.g. provisioning both minecraft:furnace and a mod furnace across main vs sub-LPs).
            MachineEntry m = null;
            for (MachineEntry cand : cone.recCompatMachines[r]) {
                if (ws.provisionedMachines.containsKey(cand)) {
                    m = cand;
                    break;
                }
            }
            if (m == null && use.chosenMachine != null && guidance.isWillingToBuild(use.chosenMachine)) {
                m = use.chosenMachine;
            }
            if (m == null) {
                for (MachineEntry cand : cone.recCompatMachines[r]) {
                    if (guidance.isWillingToBuild(cand)) {
                        m = cand;
                        break;
                    }
                }
            }
            if (m != null) {
                use.chosenMachine = m;
                CompiledRecipe rec = cone.recObjects[r];
                ws.provisionedMachines.putIfAbsent(
                    m,
                    new ProvisionMeta(m, rec.key().systemId(), rec.systemTags(), cone.recCapability[r], r)
                );
            }
        }
    }

    private static Map<Integer, Long> collectRequiredCatalysts(AssemblyWorkspace ws) {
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
        return minPresence;
    }

    private static Set<Integer> buildCatalystBootstrapMask(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        Set<Integer> forbiddenSet,
        Set<Integer> blockedCats
    ) {
        ConeModel cone = ws.cone;
        IndexedRecipeGraph ig = cone.graph instanceof IndexedRecipeGraph indexed ? indexed : null;
        Set<Integer> catMask = buildSeedBootstrapMask(
            cone,
            ig,
            baseOpts.maskedLocalRecipes(),
            forbiddenSet
        );
        catMask.addAll(ws.subLpCache.knownDupeRecipes);
        if (!ws.allowConservedContainerLoops) {
            catMask.addAll(ws.subLpCache.knownConservedContainerRecipes);
        }
        for (int r = 0; r < cone.recipeCount; r++) {
            if (catMask.contains(r)) {
                continue;
            }
            if (!hasUnblockedCatalystCandidates(cone, r, blockedCats)) {
                catMask.add(r);
            }
        }
        return catMask;
    }

    private static boolean satisfyAllCatalysts(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        @Nullable WorkBudget budget
    ) {
        ConeModel cone = ws.cone;
        Map<Integer, Long> minPresence = collectRequiredCatalysts(ws);
        if (minPresence.isEmpty()) {
            return true;
        }

        // 1. Reserve presence and handle trivial non-LP catalysts + fast <1ms Horn-SAT pre-screen.
        Map<Integer, Long> craftableBatch = new TreeMap<>();
        Map<Integer, Long> remStock = collectFreeStockMap(ws);
        boolean allOk = true;
        for (var e : minPresence.entrySet()) {
            int cu = e.getKey();
            long req = e.getValue();
            ws.reservePresence(cu, req);
            long have = ws.netAvailableForCatalyst(cu);
            if (have >= req) continue;
            long missing = req - have;
            if (cone.bestLine[cu] != null) {
                ws.linePullAmounts[cu] = SafeMath.addSaturating(ws.linePullAmounts[cu], missing);
                continue;
            }
            long acqCap = remainingAcquireCap(cone, ws, cu);
            if (ws.forbiddenCatalysts.contains(cu)) {
                if (acqCap >= missing) {
                    ws.acquireAmounts[cu] = SafeMath.addSaturating(ws.acquireAmounts[cu], missing);
                } else {
                    recordCatalystFailure(ws, cu);
                    allOk = false;
                }
                continue;
            }
            Set<Integer> forbiddenSet = new HashSet<>(ws.forbiddenCatalysts);
            forbiddenSet.add(cu);
            forbiddenSet.addAll(collectAncestorDependentCatalysts(ws, List.of(cu)));
            Set<Integer> blockedCats = new HashSet<>(baseOpts.blockedCatalysts());
            blockedCats.addAll(forbiddenSet);
            Set<Integer> catMask = buildCatalystBootstrapMask(ws, baseOpts, forbiddenSet, blockedCats);
            if (ws.subLpCache.isKnownUnbootstrappable(
                cu,
                missing,
                baseOpts.allowLastResort(),
                catMask,
                blockedCats,
                remStock
            )
                    || !isTargetReachableInSubCone(
                        cone,
                        cu,
                        catMask,
                        blockedCats,
                        baseOpts.allowLastResort(),
                        remStock,
                        ws
                    )) {
                if (acqCap >= missing) {
                    ws.acquireAmounts[cu] = SafeMath.addSaturating(ws.acquireAmounts[cu], missing);
                } else {
                    ws.subLpCache.recordUnbootstrappable(
                        cu,
                        missing,
                        baseOpts.allowLastResort(),
                        catMask,
                        blockedCats,
                        remStock
                    );
                    recordCatalystFailure(ws, cu);
                    screenSiblingCatalystsInCommittedUses(ws, baseOpts, cu, remStock);
                    allOk = false;
                }
                continue;
            }
            craftableBatch.put(cu, missing);
        }

        // If any catalyst already failed the <1ms pre-screen, abort immediately without wasting sub-LPs.
        if (!allOk) {
            return false;
        }
        if (craftableBatch.isEmpty()) {
            return true;
        }

        // 2. Batch all mutually independent reachable catalysts into ONE shared sub-LP before falling back.
        Map<Integer, Long> remainingIndividual = craftableBatch;
        if (craftableBatch.size() > 1) {
            Set<Integer> batchForbidden = new HashSet<>(ws.forbiddenCatalysts);
            batchForbidden.addAll(craftableBatch.keySet());
            batchForbidden.addAll(collectAncestorDependentCatalysts(ws, craftableBatch.keySet()));
            Set<Integer> batchBlockedCats = new HashSet<>(baseOpts.blockedCatalysts());
            batchBlockedCats.addAll(batchForbidden);
            Set<Integer> batchMask = buildCatalystBootstrapMask(ws, baseOpts, batchForbidden, batchBlockedCats);
            Map<Integer, Long> batchStock = collectFreeStockMap(ws);
            boolean[] reachable = computeReachableResourcesUnderMask(
                cone,
                batchMask,
                batchBlockedCats,
                baseOpts.allowLastResort(),
                batchStock,
                ws
            );
            Map<Integer, Long> simultaneousBatch = new TreeMap<>();
            Map<Integer, Long> dependentRemaining = new TreeMap<>();
            for (var e : craftableBatch.entrySet()) {
                if (reachable[e.getKey()]) {
                    simultaneousBatch.put(e.getKey(), e.getValue());
                } else {
                    dependentRemaining.put(e.getKey(), e.getValue());
                }
            }
            if (simultaneousBatch.size() > 1) {
                ws.forbiddenCatalysts.addAll(simultaneousBatch.keySet());
                boolean batchTimedOut = false;
                try {
                    for (int catCut = 0; catCut < 2; catCut++) {
                        if (budget != null && budget.isHardTimeExceeded()) {
                            batchTimedOut = true;
                            break;
                        }
                        ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                            batchMask,
                            baseOpts.allowLastResort(),
                            baseOpts.enforcePinnedPreference(),
                            simultaneousBatch,
                            batchStock,
                            baseOpts.irlsDelta(),
                            batchBlockedCats
                        );
                        SubLpCache.CachedSubLp solved = ws.subLpCache.buildAndSolve(
                            cone,
                            ws.request,
                            ws.weights,
                            ws.meta,
                            subOpts,
                            budget
                        );
                        ConeLpBuilder.BuiltConeLp subLp = solved.built();
                        RevisedSimplexSolver.SolveResult subRes = solved.result();
                        if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
                            if (subRes.status() == RevisedSimplexSolver.Status.budgetExceeded) {
                                batchTimedOut = true;
                            } else
                                if (subRes.status() == RevisedSimplexSolver.Status.infeasible
                                        && subRes.dual() != null) {
                                            Map<Integer, Long> farkasCulprits = new TreeMap<>();
                                            for (var se : simultaneousBatch.entrySet()) {
                                                double f = subLp.dualOfResource(subRes.dual(), se.getKey());
                                                if (Double.isFinite(f) && f > 1e-9) {
                                                    farkasCulprits.put(se.getKey(), se.getValue());
                                                }
                                            }
                                            if (!farkasCulprits.isEmpty() && farkasCulprits.size() < simultaneousBatch.size()) {
                                                remainingIndividual = farkasCulprits;
                                            }
                                        }
                            break;
                        }
                        WorkspaceCheckpoint cp = ws.checkpoint();
                        int failedCatsBefore = ws.failedCatalystResources.size();
                        int prevPhase = ws.currentPhaseGroup;
                        int catPhase = ws.spawnChildPhase(0);
                        ws.catalystBootstrapPhases.add(catPhase);
                        ws.registerPhaseExports(catPhase, simultaneousBatch.keySet());
                        ws.currentPhaseGroup = catPhase;
                        SubSolveOutcome sub;
                        try {
                            sub = assembleSubproblem(subLp, subRes, simultaneousBatch, ws, budget, 1, false, false);
                        } finally {
                            ws.currentPhaseGroup = prevPhase;
                        }
                        if (sub.ok) {
                            registerNewUnownedMachines(ws, ws.guidance);
                            remainingIndividual = dependentRemaining;
                            break;
                        }
                        ws.restore(cp);
                        if (ws.failedCatalystResources.size() > failedCatsBefore) {
                            boolean addedBlockedCat = false;
                            for (int fc : ws.failedCatalystResources) {
                                if (batchBlockedCats.add(fc)) {
                                    addedBlockedCat = true;
                                }
                            }
                            if (addedBlockedCat) {
                                for (int r = 0; r < cone.recipeCount; r++) {
                                    if (!batchMask.contains(r)
                                            && !hasUnblockedCatalystCandidates(cone, r, batchBlockedCats)) {
                                        batchMask.add(r);
                                    }
                                }
                                continue;
                            }
                        }
                        if (!sub.dupeRecipes.isEmpty()) {
                            if (sub.dupeConservedContainer) {
                                ws.sawConservedContainerCut = true;
                            }
                            boolean addedAny = false;
                            for (int r : sub.dupeRecipes) {
                                if (r >= 0 && r < cone.recipeCount && batchMask.add(r)) {
                                    addedAny = true;
                                    if (sub.dupeConservedContainer) {
                                        ws.subLpCache.knownConservedContainerRecipes.add(r);
                                    } else {
                                        ws.subLpCache.knownDupeRecipes.add(r);
                                    }
                                }
                            }
                            if (addedAny) {
                                continue;
                            }
                        } else if (!sub.unseedableRecipes.isEmpty()) {
                            boolean addedAny = false;
                            for (int r : sub.unseedableRecipes) {
                                if (r >= 0 && r < cone.recipeCount && batchMask.add(r)) {
                                    addedAny = true;
                                }
                            }
                            if (addedAny) {
                                continue;
                            }
                        }
                        break;
                    }
                } finally {
                    ws.forbiddenCatalysts.removeAll(simultaneousBatch.keySet());
                }
                if (batchTimedOut) {
                    return false;
                }
            }
        }

        // 3. Individual bootstrap for any dependent or fallback catalysts.
        long step3StartNanos = System.nanoTime();
        for (var e : remainingIndividual.entrySet()) {
            if (budget != null && budget.isHardTimeExceeded()) {
                return false;
            }
            if (!allOk && (System.nanoTime() - step3StartNanos) >= 250_000_000L) {
                return false;
            }
            int cu = e.getKey();
            long req = minPresence.getOrDefault(cu, e.getValue());
            long have = ws.netAvailableForCatalyst(cu);
            if (have >= req) continue;
            long missing = req - have;
            if (!bootstrapCatalystDeficit(ws, baseOpts, budget, cu, missing)) {
                allOk = false;
                if ((budget != null && budget.isHardTimeExceeded())
                        || !ws.catalystDiscoveredDupes.isEmpty()
                        || (System.nanoTime() - step3StartNanos) >= 250_000_000L) {
                    return false;
                }
            }
        }
        // If Farkas culprit isolation checked a strict subset and all culprits unexpectedly succeeded
        // individually (e.g. mutual dependency), finish bootstrapping any remaining catalysts in craftableBatch.
        if (allOk && remainingIndividual != craftableBatch) {
            for (var e : craftableBatch.entrySet()) {
                if (budget != null && budget.isHardTimeExceeded()) {
                    return false;
                }
                int cu = e.getKey();
                long req = minPresence.getOrDefault(cu, e.getValue());
                long have = ws.netAvailableForCatalyst(cu);
                if (have >= req) continue;
                long missing = req - have;
                if (!bootstrapCatalystDeficit(ws, baseOpts, budget, cu, missing)) {
                    allOk = false;
                    if ((budget != null && budget.isHardTimeExceeded())
                            || !ws.catalystDiscoveredDupes.isEmpty()) {
                        return false;
                    }
                }
            }
        }
        return allOk;
    }

    /**
     * Collects resources exported by already-committed sub-phases ({@code phaseGroup > 0}) that
     * (transitively) depend on any catalyst or loop working seed in {@code targetCats}. Blocking
     * these ancestor-exported resources as catalysts when bootstrapping {@code targetCats} prevents
     * mutual cross-phase catalyst deadlocks (phase A exports X needing catalyst Y while phase B
     * exports Y needing catalyst X).
     */
    private static Set<Integer> collectAncestorDependentCatalysts(
        AssemblyWorkspace ws,
        Collection<Integer> targetCats
    ) {
        if (targetCats.isEmpty() || ws.phaseExportedResources.isEmpty()) {
            return Set.of();
        }
        Int2ObjectOpenHashMap<IntOpenHashSet> needersByRes = new Int2ObjectOpenHashMap<>();
        for (CommittedCraft cc : ws.committedCrafts) {
            int pg = cc.phaseGroup;
            if (pg <= 0) continue;
            for (int cu : cc.use.catBindings) {
                IntOpenHashSet set = needersByRes.get(cu);
                if (set == null) {
                    set = new IntOpenHashSet(2);
                    needersByRes.put(cu, set);
                }
                set.add(pg);
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            int pg = loop.phaseGroup;
            if (pg <= 0) continue;
            for (ActiveUse inner : loop.uses) {
                for (int cu : inner.catBindings) {
                    IntOpenHashSet set = needersByRes.get(cu);
                    if (set == null) {
                        set = new IntOpenHashSet(2);
                        needersByRes.put(cu, set);
                    }
                    set.add(pg);
                }
            }
            for (int su : loop.workingSeeds.keySet()) {
                IntOpenHashSet set = needersByRes.get(su);
                if (set == null) {
                    set = new IntOpenHashSet(2);
                    needersByRes.put(su, set);
                }
                set.add(pg);
            }
        }
        if (needersByRes.isEmpty()) {
            return Set.of();
        }
        Set<Integer> result = new HashSet<>();
        IntOpenHashSet visitedPhases = new IntOpenHashSet();
        IntArrayList queue = new IntArrayList(targetCats.size() * 2);
        IntOpenHashSet queuedRes = new IntOpenHashSet(targetCats.size() * 2);
        for (int c : targetCats) {
            if (queuedRes.add(c)) {
                queue.add(c);
            }
        }
        for (int head = 0; head < queue.size(); head++) {
            int res = queue.getInt(head);
            IntOpenHashSet phases = needersByRes.get(res);
            if (phases == null) continue;
            for (IntIterator pit = phases.iterator(); pit.hasNext();) {
                int curPg = pit.nextInt();
                while (curPg > 0 && curPg < ws.phaseParent.size()) {
                    if (!visitedPhases.add(curPg)) {
                        break;
                    }
                    IntOpenHashSet exports = ws.phaseExportedResources.get(curPg);
                    if (exports != null) {
                        for (IntIterator eit = exports.iterator(); eit.hasNext();) {
                            int exp = eit.nextInt();
                            result.add(exp);
                            if (queuedRes.add(exp)) {
                                queue.add(exp);
                            }
                        }
                    }
                    curPg = ws.phaseParent.get(curPg);
                }
            }
        }
        return result;
    }

    private static boolean bootstrapCatalystDeficit(
        AssemblyWorkspace ws,
        ConeLpBuilder.BuildOptions baseOpts,
        @Nullable WorkBudget budget,
        int cu,
        long missing
    ) {
        ConeModel cone = ws.cone;
        long acqCap = remainingAcquireCap(cone, ws, cu);
        if (cone.bestLine[cu] != null) {
            ws.linePullAmounts[cu] = SafeMath.addSaturating(ws.linePullAmounts[cu], missing);
            return true;
        }
        if (ws.forbiddenCatalysts.contains(cu)) {
            if (acqCap >= missing) {
                ws.acquireAmounts[cu] = SafeMath.addSaturating(ws.acquireAmounts[cu], missing);
                return true;
            }
            recordCatalystFailure(ws, cu);
            return false;
        }

        boolean sawBudgetExceeded = false;
        boolean exhaustedCutLimit = false;
        boolean discoveredSubCatalystFailure = false;
        List<Integer> newlyDiscoveredDupes = new ArrayList<>();
        boolean newlyDiscoveredConservedOnly = true;

        ws.forbiddenCatalysts.add(cu);
        try {
            Set<Integer> forbiddenSet = new HashSet<>(ws.forbiddenCatalysts);
            forbiddenSet.addAll(collectAncestorDependentCatalysts(ws, List.of(cu)));
            Set<Integer> mergedBlockedCats = new HashSet<>(baseOpts.blockedCatalysts());
            mergedBlockedCats.addAll(forbiddenSet);
            Set<Integer> catMask = buildCatalystBootstrapMask(ws, baseOpts, forbiddenSet, mergedBlockedCats);

            Map<Integer, Long> cDemand = Map.of(cu, missing);
            Map<Integer, Long> remStock = collectFreeStockMap(ws);
            if (!ws.subLpCache.isKnownUnbootstrappable(
                cu,
                missing,
                baseOpts.allowLastResort(),
                catMask,
                mergedBlockedCats,
                remStock
            )) {
                Set<Integer> initialCatMask = Set.copyOf(catMask);
                final int maxCatCuts = 4;
                for (int catCut = 0; catCut < maxCatCuts; catCut++) {
                    if (budget != null && budget.isHardTimeExceeded()) {
                        sawBudgetExceeded = true;
                        break;
                    }
                    if (!isTargetReachableInSubCone(
                        cone,
                        cu,
                        catMask,
                        mergedBlockedCats,
                        baseOpts.allowLastResort(),
                        remStock,
                        ws
                    )) {
                        break;
                    }
                    ConeLpBuilder.BuildOptions subOpts = new ConeLpBuilder.BuildOptions(
                        catMask,
                        baseOpts.allowLastResort(),
                        baseOpts.enforcePinnedPreference(),
                        cDemand,
                        remStock,
                        baseOpts.irlsDelta(),
                        mergedBlockedCats
                    );
                    SubLpCache.CachedSubLp solved = ws.subLpCache.buildAndSolve(
                        cone,
                        ws.request,
                        ws.weights,
                        ws.meta,
                        subOpts,
                        budget
                    );
                    ConeLpBuilder.BuiltConeLp subLp = solved.built();
                    RevisedSimplexSolver.SolveResult subRes = solved.result();
                    if (subRes.status() != RevisedSimplexSolver.Status.optimal) {
                        if (subRes.status() == RevisedSimplexSolver.Status.budgetExceeded) {
                            sawBudgetExceeded = true;
                        }
                        break;
                    }
                    WorkspaceCheckpoint cp = ws.checkpoint();
                    int failedCatsBefore = ws.failedCatalystResources.size();
                    int prevPhase = ws.currentPhaseGroup;
                    int catPhase = ws.spawnChildPhase(0);
                    ws.catalystBootstrapPhases.add(catPhase);
                    ws.registerPhaseExports(catPhase, cDemand.keySet());
                    ws.currentPhaseGroup = catPhase;
                    SubSolveOutcome sub;
                    try {
                        sub = assembleSubproblem(subLp, subRes, cDemand, ws, budget, 1, false, false);
                    } finally {
                        ws.currentPhaseGroup = prevPhase;
                    }
                    if (sub.ok) {
                        registerNewUnownedMachines(ws, ws.guidance);
                        return true;
                    }
                    ws.restore(cp);
                    if (ws.failedCatalystResources.size() > failedCatsBefore) {
                        boolean addedBlockedCat = false;
                        for (int fc : ws.failedCatalystResources) {
                            if (mergedBlockedCats.add(fc)) {
                                addedBlockedCat = true;
                            }
                        }
                        if (addedBlockedCat) {
                            discoveredSubCatalystFailure = true;
                            for (int r = 0; r < cone.recipeCount; r++) {
                                if (!catMask.contains(r)
                                        && !hasUnblockedCatalystCandidates(cone, r, mergedBlockedCats)) {
                                    catMask.add(r);
                                }
                            }
                            if (catCut == maxCatCuts - 1) {
                                exhaustedCutLimit = true;
                            }
                            continue;
                        }
                    }
                    if (!sub.dupeRecipes.isEmpty()) {
                        if (sub.dupeConservedContainer) {
                            ws.sawConservedContainerCut = true;
                        } else {
                            newlyDiscoveredConservedOnly = false;
                        }
                        boolean addedAny = false;
                        for (int r : sub.dupeRecipes) {
                            if (r >= 0 && r < cone.recipeCount && catMask.add(r)) {
                                addedAny = true;
                                newlyDiscoveredDupes.add(r);
                                if (sub.dupeConservedContainer) {
                                    ws.subLpCache.knownConservedContainerRecipes.add(r);
                                } else {
                                    ws.subLpCache.knownDupeRecipes.add(r);
                                }
                            }
                        }
                        if (addedAny) {
                            if (catCut == maxCatCuts - 1) {
                                exhaustedCutLimit = true;
                            }
                            continue;
                        }
                    } else if (!sub.unseedableRecipes.isEmpty()) {
                        boolean addedAny = false;
                        for (int r : sub.unseedableRecipes) {
                            if (r >= 0 && r < cone.recipeCount && catMask.add(r)) {
                                addedAny = true;
                            }
                        }
                        if (addedAny) {
                            if (catCut == maxCatCuts - 1) {
                                exhaustedCutLimit = true;
                            }
                            continue;
                        }
                    }
                    break;
                }
                if (!sawBudgetExceeded
                        && !exhaustedCutLimit
                        && (budget == null || (!budget.anyTimeHit() && !budget.workCapHit()))) {
                    ws.subLpCache.recordUnbootstrappable(
                        cu,
                        missing,
                        baseOpts.allowLastResort(),
                        initialCatMask,
                        mergedBlockedCats,
                        remStock
                    );
                }
            }
        } finally {
            ws.forbiddenCatalysts.remove(cu);
        }
        if (sawBudgetExceeded || (budget != null && budget.isHardTimeExceeded())) {
            return false;
        }
        if (exhaustedCutLimit && discoveredSubCatalystFailure && !ws.failedCatalystResources.isEmpty()) {
            return false;
        }
        if (exhaustedCutLimit && !newlyDiscoveredDupes.isEmpty()) {
            ws.catalystDiscoveredDupes.addAll(newlyDiscoveredDupes);
            if (!newlyDiscoveredConservedOnly) {
                ws.catalystDiscoveredConservedOnly = false;
            }
            return false;
        }
        if (acqCap >= missing) {
            ws.acquireAmounts[cu] = SafeMath.addSaturating(ws.acquireAmounts[cu], missing);
            return true;
        }
        recordCatalystFailure(ws, cu);
        return false;
    }

    private static void recordCatalystFailure(AssemblyWorkspace ws, int cu) {
        ws.failureReasons.put(ws.cone.resKeys[cu], ErrorCodes.errMissingCatalyst);
        if (ws.initialStock[cu] <= 0L) {
            ws.failedCatalystResources.add(cu);
        }
        for (CommittedCraft cc : ws.committedCrafts) {
            for (int boundCat : cc.use.catBindings) {
                if (boundCat == cu) {
                    ws.failedCatalystRecipes.add(cc.use.localRecipe);
                    break;
                }
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (ActiveUse inner : loop.uses) {
                for (int boundCat : inner.catBindings) {
                    if (boundCat == cu) {
                        ws.failedCatalystRecipes.add(inner.localRecipe);
                        break;
                    }
                }
            }
        }
    }

    private static int pickCatalystSubCutVictim(
        ConeModel cone,
        List<Integer> candidates,
        Set<Integer> alreadyMasked
    ) {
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

    /**
     * Algebraically cancels opposing single-input single-output inverse conversions (e.g. unpacking
     * a stocked block into ingots in phase 0 while a machine-provisioning sub-phase packs ingots back
     * into a block) across phases so the assembled plan never triggers {@code ERR_ROUND_TRIP} and
     * drops redundant round-trip steps.
     */
    private static void cancelOpposingConversions(AssemblyWorkspace ws) {
        boolean changed = true;
        while (changed) {
            changed = false;
            int n = ws.committedCrafts.size();
            for (int i = 0; i < n; i++) {
                CommittedCraft c1 = ws.committedCrafts.get(i);
                if (c1.batches <= 0L
                        || c1.use.inputsPerBatch.size() != 1
                        || c1.use.outputsPerBatch.size() != 1) {
                    continue;
                }
                var in1Entry = c1.use.inputsPerBatch.entrySet().iterator().next();
                var out1Entry = c1.use.outputsPerBatch.entrySet().iterator().next();
                int in1 = in1Entry.getKey();
                int out1 = out1Entry.getKey();
                long inAmt1 = in1Entry.getValue();
                long outAmt1 = out1Entry.getValue();
                if (in1 == out1 || inAmt1 <= 0L || outAmt1 <= 0L) {
                    continue;
                }
                for (int j = i + 1; j < n && c1.batches > 0L; j++) {
                    CommittedCraft c2 = ws.committedCrafts.get(j);
                    if (c2.batches <= 0L
                            || c2.use.inputsPerBatch.size() != 1
                            || c2.use.outputsPerBatch.size() != 1) {
                        continue;
                    }
                    var in2Entry = c2.use.inputsPerBatch.entrySet().iterator().next();
                    var out2Entry = c2.use.outputsPerBatch.entrySet().iterator().next();
                    int in2 = in2Entry.getKey();
                    int out2 = out2Entry.getKey();
                    long inAmt2 = in2Entry.getValue();
                    long outAmt2 = out2Entry.getValue();
                    if (in2 != out1 || out2 != in1 || inAmt2 <= 0L || outAmt2 <= 0L) {
                        continue;
                    }
                    // Verify proportional inverse stoichiometry: inAmt1 * inAmt2 == outAmt1 * outAmt2.
                    if (!BigInteger.valueOf(inAmt1)
                            .multiply(BigInteger.valueOf(inAmt2))
                            .equals(
                                BigInteger.valueOf(outAmt1)
                                        .multiply(BigInteger.valueOf(outAmt2))
                            )) {
                        continue;
                    }
                    long g = gcdLong(inAmt1, outAmt2);
                    long step1 = outAmt2 / g;
                    long step2 = inAmt1 / g;
                    long k = Math.min(c1.batches / step1, c2.batches / step2);
                    if (k <= 0L) {
                        continue;
                    }
                    c1.batches -= k * step1;
                    c2.batches -= k * step2;
                    if (c1.phaseGroup > 0) {
                        ws.registerPhaseExports(c1.phaseGroup, Set.of(in1));
                    }
                    if (c2.phaseGroup > 0) {
                        ws.registerPhaseExports(c2.phaseGroup, Set.of(in2));
                    }
                    changed = true;
                }
            }
            if (changed) {
                ws.committedCrafts.removeIf(cc -> cc.batches <= 0L);
            }
        }
    }

    private static long gcdLong(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return x == 0L ? 1L : x;
    }

    private static FinalizeOutcome finalizePlan(
        AssemblyWorkspace ws,
        String strategyLabel,
        @Nullable WorkBudget budget
    ) {
        ConeModel cone = ws.cone;
        PlanningRequest request = ws.request;
        FacilitySnapshot fac = ws.facilities;
        CostMetadataProvider meta = ws.meta;

        // Determine which resources are crafted by craft/cycle steps (for ConvertStep classification).
        boolean[] craftedResources = new boolean[cone.nodeCount];
        for (CommittedCraft cc : ws.committedCrafts) {
            for (int ou : cc.use.outputsPerBatch.keySet()) {
                if (ou >= 0 && ou < craftedResources.length) craftedResources[ou] = true;
            }
        }
        for (CommittedLoop loop : ws.committedLoops) {
            for (var e : loop.netDelta.entrySet()) {
                if (e.getValue() > 0L) {
                    int ou = e.getKey();
                    if (ou >= 0 && ou < craftedResources.length) craftedResources[ou] = true;
                }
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
                    && !craftedResources[cc.use.slotBindings[0]];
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

        // 2. Build dependency DAG with SCC-targeted redundant-byproduct edge breaking and cyclic-machine detachment.
        // Hoist node ranks, adjacency containers, and resource producer/consumer indices outside the
        // detach loop so retries reuse buffers with zero per-attempt map/set reallocations.
        int mCount = nodes.size();
        int[] nodeRank = computeNodeRanks(nodes);
        IntOpenHashSet[] succ = new IntOpenHashSet[mCount];
        IntOpenHashSet[] pred = new IntOpenHashSet[mCount];
        for (int i = 0; i < mCount; i++) {
            succ[i] = new IntOpenHashSet(4);
            pred[i] = new IntOpenHashSet(4);
        }
        int[] indeg = new int[mCount];
        boolean[] detachedProvision = new boolean[mCount];

        Int2ObjectLinkedOpenHashMap<IntArrayList> producersOf = new Int2ObjectLinkedOpenHashMap<>();
        Int2ObjectOpenHashMap<IntArrayList> consumersOf = new Int2ObjectOpenHashMap<>();
        Int2ObjectOpenHashMap<IntArrayList> presenceNeedsOf = new Int2ObjectOpenHashMap<>();
        Map<MachineEntry, Integer> machineProvider = new HashMap<>();
        Map<MachineEntry, IntArrayList> machineWaiters = new HashMap<>();
        Map<Namespace, Integer> systemLineProvider = new HashMap<>();
        Map<Namespace, IntArrayList> systemLineWaiters = new HashMap<>();

        for (int i = 0; i < mCount; i++) {
            FinalNode nd = nodes.get(i);
            switch (nd.kind) {
                case acquire, linePull -> addIntListEntry(producersOf, nd.localId, i);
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
                    if (ws.playerPreparedMachines.contains(m)) {
                        detachedProvision[i] = true;
                    } else if (nd.localId >= 0) {
                        addIntListEntry(consumersOf, nd.localId, i);
                    }
                }
                case convert, craft -> {
                    CommittedCraft cc = Objects.requireNonNull(nd.craft);
                    for (int iu : cc.use.inputsPerBatch.keySet()) {
                        addIntListEntry(consumersOf, iu, i);
                    }
                    if (nd.kind == NodeKind.craft) {
                        for (int cu : cc.use.catBindings) {
                            addIntListEntry(consumersOf, cu, i);
                            addIntListEntry(presenceNeedsOf, cu, i);
                        }
                        if (cc.use.chosenMachine != null) {
                            machineWaiters.computeIfAbsent(cc.use.chosenMachine, ignored -> new IntArrayList(2)).add(i);
                        }
                        Namespace sysId = cone.recObjects[cc.use.localRecipe].key().systemId();
                        if (ws.setupLines.containsKey(sysId)) {
                            systemLineWaiters.computeIfAbsent(sysId, ignored -> new IntArrayList(2)).add(i);
                        }
                    }
                    for (int ou : cc.use.outputsPerBatch.keySet()) {
                        addIntListEntry(producersOf, ou, i);
                    }
                }
                case cycleLoop -> {
                    CommittedLoop loop = Objects.requireNonNull(nd.loop);
                    for (var e : loop.netDelta.entrySet()) {
                        if (e.getValue() > 0L) {
                            addIntListEntry(producersOf, e.getKey(), i);
                        } else if (e.getValue() < 0L) {
                            addIntListEntry(consumersOf, e.getKey(), i);
                        }
                    }
                    for (int su : loop.workingSeeds.keySet()) {
                        addIntListEntry(consumersOf, su, i);
                        addIntListEntry(presenceNeedsOf, su, i);
                    }
                    for (ActiveUse inner : loop.uses) {
                        for (int cu : inner.catBindings) {
                            addIntListEntry(consumersOf, cu, i);
                            addIntListEntry(presenceNeedsOf, cu, i);
                        }
                        if (inner.chosenMachine != null) {
                            machineWaiters.computeIfAbsent(inner.chosenMachine, ignored -> new IntArrayList(2)).add(i);
                        }
                        Namespace sysId = cone.recObjects[inner.localRecipe].key().systemId();
                        if (ws.setupLines.containsKey(sysId)) {
                            systemLineWaiters.computeIfAbsent(sysId, ignored -> new IntArrayList(2)).add(i);
                        }
                    }
                }
            }
        }

        int maxDetachAttempts = Math.min(64, Math.max(16, mCount));
        Set<IgnoredResEdge> ignoredResEdges = new HashSet<>();
        Set<Integer> protectedResources = new HashSet<>();
        for (int detachAttempt = 0; detachAttempt < maxDetachAttempts; detachAttempt++) {
            if (detachAttempt > 0) {
                if (budget != null && budget.isHardTimeExceeded()) {
                    return new FinalizeOutcome(budgetExceededOutcome(request), Map.of());
                }
                for (int i = 0; i < mCount; i++) {
                    succ[i].clear();
                    pred[i].clear();
                    indeg[i] = 0;
                }
            }

            // Connect producers -> consumers (respecting phase-hierarchy so main/sibling crafts never create
            // spurious back-edges into self-contained bootstrap sub-solves, while guaranteeing every consumer
            // receives sufficient quantity before execution even across phases).
            boolean hasIgnored = !ignoredResEdges.isEmpty();
            for (var it = producersOf.int2ObjectEntrySet().fastIterator(); it.hasNext();) {
                var e = it.next();
                int resU = e.getIntKey();
                IntArrayList prods = e.getValue();
                IntArrayList cons = consumersOf.get(resU);
                if (cons == null) continue;
                long externalSupply = SafeMath.addSaturating(
                    ws.initialStock[resU],
                    SafeMath.addSaturating(ws.acquireAmounts[resU], ws.linePullAmounts[resU])
                );
                int pLen = prods.size();
                int cLen = cons.size();
                for (int ci = 0; ci < cLen; ci++) {
                    int c = cons.getInt(ci);
                    if (detachedProvision[c]) continue;
                    FinalNode cn = nodes.get(c);
                    long consNeed = Math.max(1L, nodeConsumes(cn, resU));
                    long phaseCompatibleSupply = externalSupply;
                    if (phaseCompatibleSupply < consNeed) {
                        for (int pi = 0; pi < pLen; pi++) {
                            int p = prods.getInt(pi);
                            if (p != c
                                    && canPhaseFeed(ws, nodes.get(p), cn, resU)
                                    && (!hasIgnored || !ignoredResEdges.contains(new IgnoredResEdge(resU, p, c)))) {
                                phaseCompatibleSupply = SafeMath.addSaturating(
                                    phaseCompatibleSupply,
                                    nodeProduces(ws, nodes.get(p), resU)
                                );
                                if (phaseCompatibleSupply >= consNeed) {
                                    break;
                                }
                            }
                        }
                    }
                    boolean hasSufficientPhaseProd = phaseCompatibleSupply >= consNeed;
                    for (int pi = 0; pi < pLen; pi++) {
                        int p = prods.getInt(pi);
                        if (p == c) continue;
                        FinalNode pn = nodes.get(p);
                        if (!canPhaseFeed(ws, pn, cn, resU)) {
                            if (hasSufficientPhaseProd || nodeNeedsCatalyst(pn, resU)) {
                                continue;
                            }
                        }
                        if (hasIgnored && ignoredResEdges.contains(new IgnoredResEdge(resU, p, c))) continue;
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
                int provIdx = prov;
                IntArrayList waiters = e.getValue();
                for (int wi = 0, wLen = waiters.size(); wi < wLen; wi++) {
                    int c = waiters.getInt(wi);
                    if (provIdx != c && succ[provIdx].add(c)) {
                        pred[c].add(provIdx);
                        indeg[c]++;
                    }
                }
            }
            for (var e : systemLineWaiters.entrySet()) {
                Integer prov = systemLineProvider.get(e.getKey());
                if (prov == null) continue;
                int provIdx = prov;
                IntArrayList waiters = e.getValue();
                for (int wi = 0, wLen = waiters.size(); wi < wLen; wi++) {
                    int c = waiters.getInt(wi);
                    if (provIdx != c && succ[provIdx].add(c)) {
                        pred[c].add(provIdx);
                        indeg[c]++;
                    }
                }
            }

            // 3. Presence-aware Kahn sort.
            List<Integer> order = runPresenceAwareKahn(ws, nodes, nodeRank, succ, indeg, presenceNeedsOf);
            if (order.size() != mCount) {
                boolean[] inOrder = new boolean[mCount];
                for (int oi = 0, oLen = order.size(); oi < oLen; oi++) inOrder[order.get(oi)] = true;
                int[] cycleScc = findNonTrivialSccMembership(mCount, succ, inOrder);

                // Priority 1: Detach a ProvisionMachineStep ONLY if it is actually inside a non-trivial cycle SCC.
                // Detaching a cyclic machine preserves strict FIFO conservation of all material edges and never
                // touches innocent downstream machines outside the cycle.
                boolean detached = false;
                IntOpenHashSet detachedSccs = new IntOpenHashSet();
                for (int i = 0; i < mCount; i++) {
                    int sccId = cycleScc[i];
                    if (sccId >= 0
                            && !detachedSccs.contains(sccId)
                            && nodes.get(i).kind == NodeKind.provision
                            && !detachedProvision[i]
                            && !ws.playerPreparedMachines.contains(nodes.get(i).machine)) {
                        ws.playerPreparedMachines.add(Objects.requireNonNull(nodes.get(i).machine));
                        detachedProvision[i] = true;
                        detachedSccs.add(sccId);
                        detached = true;
                    }
                }
                if (detached) continue;

                // Priority 2: Batch-break redundant byproduct/multi-producer back-edges strictly INSIDE
                // each cycle SCC (one best producer per distinct (sccId, resU) per pass) while preserving
                // strict quantity sufficiency (altSupply >= consNeed) for every consumer.
                boolean brokeAny = false;
                for (var it = producersOf.int2ObjectEntrySet().fastIterator(); it.hasNext();) {
                    var e = it.next();
                    int resU = e.getIntKey();
                    if (protectedResources.contains(resU)) continue;
                    IntArrayList prods = e.getValue();
                    IntArrayList cons = consumersOf.get(resU);
                    if (cons == null) continue;
                    long externalSupply = SafeMath.addSaturating(
                        ws.initialStock[resU],
                        SafeMath.addSaturating(ws.acquireAmounts[resU], ws.linePullAmounts[resU])
                    );
                    boolean hasExternal = externalSupply > 0L;
                    int pLen = prods.size();
                    if (!hasExternal && pLen <= 1) continue;
                    int cLen = cons.size();
                    boolean curHasIgnored = !ignoredResEdges.isEmpty();
                    Int2IntOpenHashMap bestProdByScc = null;
                    Int2IntOpenHashMap bestScoreByScc = null;
                    for (int pi = 0; pi < pLen; pi++) {
                        int p = prods.getInt(pi);
                        int sccId = cycleScc[p];
                        if (sccId < 0) continue;
                        FinalNode pn = nodes.get(p);
                        if (pn.kind != NodeKind.craft && pn.kind != NodeKind.convert && pn.kind != NodeKind.cycleLoop) {
                            continue;
                        }
                        boolean hasBreakableCycleConsumer = false;
                        boolean feedsBootstrapFromMain = false;
                        int prodPhase = pn.craft != null ? pn.craft.phaseGroup : 0;
                        for (int ci = 0; ci < cLen; ci++) {
                            int c = cons.getInt(ci);
                            if (c != p
                                    && !detachedProvision[c]
                                    && cycleScc[c] == sccId
                                    && succ[p].contains(c)
                                    && (!curHasIgnored || !ignoredResEdges.contains(new IgnoredResEdge(resU, p, c)))) {
                                FinalNode cn = nodes.get(c);
                                long consNeed = Math.max(1L, nodeConsumes(cn, resU));
                                long altSupply = externalSupply;
                                if (altSupply < consNeed) {
                                    for (int opi = 0; opi < pLen; opi++) {
                                        int op = prods.getInt(opi);
                                        if (op != p
                                                && op != c
                                                && succ[op].contains(c)
                                                && (!curHasIgnored || !ignoredResEdges.contains(new IgnoredResEdge(resU, op, c)))) {
                                            altSupply = SafeMath.addSaturating(altSupply, nodeProduces(ws, nodes.get(op), resU));
                                            if (altSupply >= consNeed) {
                                                break;
                                            }
                                        }
                                    }
                                }
                                if (altSupply < consNeed) continue;
                                hasBreakableCycleConsumer = true;
                                int consPhase = cn.craft != null ? cn.craft.phaseGroup : 0;
                                if (prodPhase == 0 && consPhase > 0) {
                                    feedsBootstrapFromMain = true;
                                }
                            }
                        }
                        if (!hasBreakableCycleConsumer) continue;
                        boolean hasOutsideProd = hasExternal;
                        if (!hasOutsideProd) {
                            for (int opi = 0; opi < pLen; opi++) {
                                int op = prods.getInt(opi);
                                if (op != p && (inOrder[op] || cycleScc[op] != sccId)) {
                                    hasOutsideProd = true;
                                    break;
                                }
                            }
                        }
                        boolean isByproduct = pn.craft != null && pn.craft.use.outputsPerBatch.size() > 1;
                        int score = (feedsBootstrapFromMain ? 20_000 : 0)
                                + (hasExternal ? 10_000 : 0)
                                + (hasOutsideProd ? 5_000 : 0)
                                + (isByproduct ? 2_000 : 0)
                                + Math.min(1_000, pn.psi);
                        if (bestProdByScc == null || bestScoreByScc == null) {
                            bestProdByScc = new Int2IntOpenHashMap(2);
                            bestScoreByScc = new Int2IntOpenHashMap(2);
                            bestScoreByScc.defaultReturnValue(Integer.MIN_VALUE);
                        }
                        if (score > bestScoreByScc.get(sccId)) {
                            bestScoreByScc.put(sccId, score);
                            bestProdByScc.put(sccId, p);
                        }
                    }
                    if (bestProdByScc != null) {
                        for (var sit = bestProdByScc.int2IntEntrySet().fastIterator(); sit.hasNext();) {
                            var se = sit.next();
                            int sccId = se.getIntKey();
                            int bestProd = se.getIntValue();
                            for (int ci = 0; ci < cLen; ci++) {
                                int c = cons.getInt(ci);
                                if (c != bestProd
                                        && !detachedProvision[c]
                                        && cycleScc[c] == sccId
                                        && succ[bestProd].contains(c)) {
                                    long consNeed = Math.max(1L, nodeConsumes(nodes.get(c), resU));
                                    long altSupply = externalSupply;
                                    if (altSupply < consNeed) {
                                        for (int opi = 0; opi < pLen; opi++) {
                                            int op = prods.getInt(opi);
                                            if (op != bestProd
                                                    && op != c
                                                    && succ[op].contains(c)
                                                    && !ignoredResEdges.contains(new IgnoredResEdge(resU, op, c))) {
                                                altSupply = SafeMath.addSaturating(altSupply, nodeProduces(ws, nodes.get(op), resU));
                                                if (altSupply >= consNeed) {
                                                    break;
                                                }
                                            }
                                        }
                                    }
                                    if (altSupply >= consNeed && ignoredResEdges.add(new IgnoredResEdge(resU, bestProd, c))) {
                                        brokeAny = true;
                                    }
                                }
                            }
                        }
                    }
                }
                if (brokeAny) continue;

                // Priority 2b: If a remaining cycle SCC contains a catalyst or loop working-seed edge
                // supplied only by a downstream in-phase producer, bootstrap that catalyst/seed into a
                // dedicated pre-phase so the outer repair loop breaks the cycle cleanly.
                Map<Integer, Long> cyclicCatalystDeficits = new TreeMap<>();
                Map<Integer, Long> cyclicSeedDeficits = new TreeMap<>();
                for (var pit = presenceNeedsOf.int2ObjectEntrySet().fastIterator(); pit.hasNext();) {
                    var pe = pit.next();
                    int resU = pe.getIntKey();
                    if (ws.hasAnyPhaseExport(resU)) continue;
                    IntArrayList prods = producersOf.get(resU);
                    if (prods == null) continue;
                    IntArrayList waiters = pe.getValue();
                    for (int wi = 0, wLen = waiters.size(); wi < wLen; wi++) {
                        int c = waiters.getInt(wi);
                        int sccId = cycleScc[c];
                        if (sccId < 0) continue;
                        boolean hasCyclicProd = false;
                        for (int pi = 0, pLen = prods.size(); pi < pLen; pi++) {
                            int p = prods.getInt(pi);
                            if (p != c
                                    && cycleScc[p] == sccId
                                    && !ignoredResEdges.contains(new IgnoredResEdge(resU, p, c))) {
                                hasCyclicProd = true;
                                break;
                            }
                        }
                        if (!hasCyclicProd) continue;
                        FinalNode cn = nodes.get(c);
                        if (nodeNeedsCatalyst(cn, resU)) {
                            long need = Math.max(1L, ws.reservedPresence[resU]);
                            cyclicCatalystDeficits.merge(resU, need, Math::max);
                        } else if (cn.loop != null && cn.loop.workingSeeds.containsKey(resU)) {
                            long need = Math.max(1L, cn.loop.workingSeeds.getOrDefault(resU, 1L));
                            cyclicSeedDeficits.merge(resU, need, Math::max);
                        }
                    }
                }
                if (!cyclicCatalystDeficits.isEmpty() || !cyclicSeedDeficits.isEmpty()) {
                    return new FinalizeOutcome(
                        ScheduleOutcome.failed(Map.of(request.targets().get(0).resource(), "SCHEDULER_CYCLE")),
                        cyclicCatalystDeficits,
                        cyclicSeedDeficits
                    );
                }

                // Diagnostic detail for any unbreakable non-catalyst cycle SCC.
                int cycleNodeCount = 0;
                List<String> sampleSteps = new ArrayList<>(4);
                for (int i = 0; i < mCount; i++) {
                    if (cycleScc[i] >= 0) {
                        cycleNodeCount++;
                        if (sampleSteps.size() < 4) {
                            sampleSteps.add(nodes.get(i).tieKey + "@p" + phaseGroupOf(nodes.get(i)));
                        }
                    }
                }
                List<String> sampleRes = new ArrayList<>(4);
                for (var rit = producersOf.int2ObjectEntrySet().fastIterator(); rit.hasNext() && sampleRes.size() < 4;) {
                    var re = rit.next();
                    int resU = re.getIntKey();
                    IntArrayList prods = re.getValue();
                    IntArrayList cons = consumersOf.get(resU);
                    if (cons == null) continue;
                    boolean cyclicEdge = false;
                    for (int pi = 0, pLen = prods.size(); pi < pLen && !cyclicEdge; pi++) {
                        int p = prods.getInt(pi);
                        if (cycleScc[p] < 0) continue;
                        for (int ci = 0, cLen = cons.size(); ci < cLen; ci++) {
                            int c = cons.getInt(ci);
                            if (c != p
                                    && cycleScc[c] == cycleScc[p]
                                    && !ignoredResEdges.contains(new IgnoredResEdge(resU, p, c))) {
                                cyclicEdge = true;
                                break;
                            }
                        }
                    }
                    if (cyclicEdge) {
                        sampleRes.add(cone.resKeys[resU].canonicalKey());
                    }
                }
                int crossPhaseEdges = 0;
                int presenceEdges = 0;
                int provisionNodes = 0;
                for (int i = 0; i < mCount; i++) {
                    if (cycleScc[i] < 0) continue;
                    FinalNode ni = nodes.get(i);
                    if (ni.kind == NodeKind.provision) provisionNodes++;
                    int pi = phaseGroupOf(ni);
                    for (IntIterator sit = succ[i].iterator(); sit.hasNext();) {
                        int j = sit.nextInt();
                        if (cycleScc[j] == cycleScc[i]) {
                            if (phaseGroupOf(nodes.get(j)) != pi) crossPhaseEdges++;
                        }
                    }
                }
                for (var pit = presenceNeedsOf.int2ObjectEntrySet().fastIterator(); pit.hasNext();) {
                    var pe = pit.next();
                    int resU = pe.getIntKey();
                    IntArrayList prods = producersOf.get(resU);
                    if (prods == null) continue;
                    IntArrayList waiters = pe.getValue();
                    for (int wi = 0, wLen = waiters.size(); wi < wLen; wi++) {
                        int c = waiters.getInt(wi);
                        if (cycleScc[c] < 0) continue;
                        for (int pi = 0, pLen = prods.size(); pi < pLen; pi++) {
                            int p = prods.getInt(pi);
                            if (p != c && cycleScc[p] == cycleScc[c] && succ[p].contains(c)) {
                                presenceEdges++;
                            }
                        }
                    }
                }
                String diagReason = "SCHEDULER_CYCLE(nodes=" + cycleNodeCount
                        + ", prov=" + provisionNodes
                        + ", cat=" + presenceEdges
                        + ", xphase=" + crossPhaseEdges
                        + ", res=" + sampleRes
                        + ", steps=" + sampleSteps + ")";
                return new FinalizeOutcome(
                    ScheduleOutcome.failed(Map.of(request.targets().get(0).resource(), diagReason)),
                    Map.of()
                );
            }

            // 3b. Coalesce incomparable duplicate Craft/Convert steps in-place on the verified acyclic DAG.
            // Contracting any two identical steps with no directed path between them provably preserves
            // acyclicity while collapsing redundant phase-isolated duplicates from machine/seed sub-LPs.
            CoalescedDag coalesced = coalesceIncomparableCrafts(ws, nodes, order, succ, pred, presenceNeedsOf);
            if (coalesced != null) {
                nodes = coalesced.nodes;
                order = coalesced.order;
                pred = coalesced.pred;
            }

            // 4. Materialize PlanSteps and replay strict Two-Pool FIFO ledger.
            FinalizeOutcome fin = replayAndMaterialize(ws, nodes, order, pred, fac, meta, strategyLabel);
            if (fin.schedule.plan == null
                    && !fin.negativeStockDeficits.isEmpty()
                    && !ignoredResEdges.isEmpty()) {
                boolean restoredAny = false;
                for (int negU : fin.negativeStockDeficits.keySet()) {
                    boolean hadIgnored = ignoredResEdges.removeIf(edge -> edge.resU == negU);
                    if (hadIgnored) {
                        protectedResources.add(negU);
                        restoredAny = true;
                    }
                }
                if (restoredAny) {
                    continue;
                }
            }
            return fin;
        }
        return new FinalizeOutcome(
            ScheduleOutcome.failed(Map.of(request.targets().get(0).resource(), "SCHEDULER_DETACH_LIMIT")),
            Map.of()
        );
    }

    private static void addIntListEntry(Int2ObjectOpenHashMap<IntArrayList> map, int key, int val) {
        IntArrayList list = map.get(key);
        if (list == null) {
            list = new IntArrayList(2);
            map.put(key, list);
        }
        list.add(val);
    }

    private static void addIntListEntry(Int2ObjectLinkedOpenHashMap<IntArrayList> map, int key, int val) {
        IntArrayList list = map.get(key);
        if (list == null) {
            list = new IntArrayList(2);
            map.put(key, list);
        }
        list.add(val);
    }

    private record CoalescedDag(List<FinalNode> nodes, List<Integer> order, IntOpenHashSet[] pred) {}

    private static @Nullable CoalescedDag coalesceIncomparableCrafts(
        AssemblyWorkspace ws,
        List<FinalNode> nodes,
        List<Integer> order,
        IntOpenHashSet[] succ,
        IntOpenHashSet[] pred,
        Int2ObjectOpenHashMap<IntArrayList> presenceNeedsOf
    ) {
        int mCount = nodes.size();
        int[] recFreq = new int[ws.cone.recipeCount];
        boolean anyDupRecipe = false;
        for (int i = 0; i < mCount; i++) {
            FinalNode nd = nodes.get(i);
            if ((nd.kind == NodeKind.craft || nd.kind == NodeKind.convert) && nd.craft != null) {
                if (++recFreq[nd.craft.use.localRecipe] >= 2) {
                    anyDupRecipe = true;
                }
            }
        }
        if (!anyDupRecipe) {
            return null;
        }
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < mCount; i++) {
            FinalNode nd = nodes.get(i);
            if ((nd.kind == NodeKind.craft || nd.kind == NodeKind.convert)
                    && nd.craft != null
                    && recFreq[nd.craft.use.localRecipe] >= 2) {
                String sig = nd.kind.name() + "|" + nd.craft.use.localRecipe + "|"
                        + (nd.craft.use.chosenMachine == null ? "" : nd.craft.use.chosenMachine.canonicalKey()) + "|"
                        + Arrays.toString(nd.craft.use.slotBindings) + "|"
                        + Arrays.toString(nd.craft.use.catBindings);
                groups.computeIfAbsent(sig, ignored -> new ArrayList<>(2)).add(i);
            }
        }
        boolean hasCandidateGroup = false;
        for (List<Integer> g : groups.values()) {
            if (g.size() >= 2) {
                hasCandidateGroup = true;
                break;
            }
        }
        if (!hasCandidateGroup) {
            return null;
        }

        // Exact transitive closure on the verified acyclic DAG in reverse topological order.
        BitSet[] reach = new BitSet[mCount];
        for (int i = 0; i < mCount; i++) {
            reach[i] = new BitSet(mCount);
        }
        for (int pos = mCount - 1; pos >= 0; pos--) {
            int u = order.get(pos);
            for (IntIterator it = succ[u].iterator(); it.hasNext();) {
                int v = it.nextInt();
                reach[u].set(v);
                reach[u].or(reach[v]);
            }
        }

        int[] mergedInto = new int[mCount];
        Arrays.fill(mergedInto, -1);
        long[] mergedBatches = new long[mCount];
        for (int i = 0; i < mCount; i++) {
            FinalNode nd = nodes.get(i);
            if (nd.craft != null) {
                mergedBatches[i] = nd.craft.batches;
            }
        }
        int mergeCount = 0;
        for (List<Integer> g : groups.values()) {
            if (g.size() < 2) continue;
            List<Integer> kept = new ArrayList<>(g.size());
            for (int cand : g) {
                int target = -1;
                for (int keeper : kept) {
                    if (!reach[keeper].get(cand) && !reach[cand].get(keeper)) {
                        target = keeper;
                        break;
                    }
                }
                if (target < 0) {
                    kept.add(cand);
                    continue;
                }
                // Contract cand into target and update exact transitive closure so subsequent merges stay acyclic.
                // Never mutate ws.committedCrafts in-place so catalyst-repair retries see an untouched workspace.
                mergedBatches[target] = SafeMath.addSaturating(mergedBatches[target], mergedBatches[cand]);
                mergedInto[cand] = target;
                mergeCount++;

                BitSet unionReach = (BitSet) reach[target].clone();
                unionReach.or(reach[cand]);
                reach[target].or(unionReach);
                for (int x = 0; x < mCount; x++) {
                    if (mergedInto[x] < 0 && (reach[x].get(target) || reach[x].get(cand))) {
                        reach[x].set(target);
                        reach[x].or(unionReach);
                    }
                }
            }
        }
        if (mergeCount == 0) {
            return null;
        }

        int[] newIndex = new int[mCount];
        Arrays.fill(newIndex, -1);
        List<FinalNode> newNodes = new ArrayList<>(mCount - mergeCount);
        for (int i = 0; i < mCount; i++) {
            if (mergedInto[i] < 0) {
                newIndex[i] = newNodes.size();
                FinalNode orig = nodes.get(i);
                if (orig.craft != null && mergedBatches[i] != orig.craft.batches) {
                    CommittedCraft copy = new CommittedCraft(orig.craft.use, orig.craft.phaseGroup, mergedBatches[i]);
                    newNodes.add(
                        new FinalNode(orig.kind, orig.localId, orig.machine, orig.systemId, copy, orig.loop, orig.psi, orig.tieKey)
                    );
                } else {
                    newNodes.add(orig);
                }
            }
        }
        int newCount = newNodes.size();
        IntOpenHashSet[] newSucc = new IntOpenHashSet[newCount];
        IntOpenHashSet[] newPred = new IntOpenHashSet[newCount];
        for (int i = 0; i < newCount; i++) {
            newSucc[i] = new IntOpenHashSet(4);
            newPred[i] = new IntOpenHashSet(4);
        }
        int[] newIndeg = new int[newCount];
        for (int u = 0; u < mCount; u++) {
            int ru = mergedInto[u] < 0 ? u : mergedInto[u];
            int nu = newIndex[ru];
            for (IntIterator it = succ[u].iterator(); it.hasNext();) {
                int v = it.nextInt();
                int rv = mergedInto[v] < 0 ? v : mergedInto[v];
                int nv = newIndex[rv];
                if (nu != nv && newSucc[nu].add(nv)) {
                    newPred[nv].add(nu);
                    newIndeg[nv]++;
                }
            }
        }
        Int2ObjectOpenHashMap<IntArrayList> newPresenceNeeds = new Int2ObjectOpenHashMap<>(presenceNeedsOf.size() * 2);
        for (var it = presenceNeedsOf.int2ObjectEntrySet().fastIterator(); it.hasNext();) {
            var e = it.next();
            IntArrayList vals = e.getValue();
            IntOpenHashSet mapped = new IntOpenHashSet(vals.size());
            for (int vi = 0, vLen = vals.size(); vi < vLen; vi++) {
                int idx = vals.getInt(vi);
                int rIdx = mergedInto[idx] < 0 ? idx : mergedInto[idx];
                mapped.add(newIndex[rIdx]);
            }
            newPresenceNeeds.put(e.getIntKey(), new IntArrayList(mapped));
        }
        int[] newRanks = computeNodeRanks(newNodes);
        List<Integer> newOrder = runPresenceAwareKahn(ws, newNodes, newRanks, newSucc, newIndeg, newPresenceNeeds);
        if (newOrder.size() != newCount) {
            // Defensive guard: never lose a valid schedule.
            return null;
        }
        return new CoalescedDag(newNodes, newOrder, newPred);
    }

    private static int[] computeNodeRanks(List<FinalNode> nodes) {
        int mCount = nodes.size();
        Integer[] idx = new Integer[mCount];
        for (int i = 0; i < mCount; i++) {
            idx[i] = i;
        }
        Arrays.sort(idx, (a, b) -> compareNodes(nodes.get(a), nodes.get(b)));
        int[] rank = new int[mCount];
        for (int r = 0; r < mCount; r++) {
            rank[idx[r]] = r;
        }
        return rank;
    }

    private static List<Integer> runPresenceAwareKahn(
        AssemblyWorkspace ws,
        List<FinalNode> nodes,
        int[] nodeRank,
        IntOpenHashSet[] succ,
        int[] indeg,
        Int2ObjectOpenHashMap<IntArrayList> presenceNeedsOf
    ) {
        int mCount = nodes.size();
        PriorityQueue<Integer> ready = new PriorityQueue<>((a, b) -> Integer.compare(nodeRank[a], nodeRank[b]));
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
                deferred.sort((a, b) -> Integer.compare(nodeRank[a], nodeRank[b]));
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
            for (IntIterator it = succ[idx].iterator(); it.hasNext();) {
                int nxt = it.nextInt();
                if (--indeg[nxt] == 0) {
                    ready.add(nxt);
                }
            }
        }
        return order;
    }

    private static FinalizeOutcome replayAndMaterialize(
        AssemblyWorkspace ws,
        List<FinalNode> nodes,
        List<Integer> order,
        IntOpenHashSet[] pred,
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
        Map<ComponentStackKey, Long> cumulativeDurabilityUsed = new HashMap<>();
        Map<Integer, Long> catalystDeficits = new TreeMap<>();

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
            for (IntIterator it = pred[ni].iterator(); it.hasNext();) {
                deps.add(stepIds[it.nextInt()]);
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
                        long availNow = totalFifo(producedPool, initialPool, chosen);
                        if (!consumeFifo(producedPool, initialPool, chosen, need)) {
                            int negU = cone.localRes(chosen);
                            long deficit = Math.max(1L, need - availNow);
                            return new FinalizeOutcome(
                                ScheduleOutcome.failed(Map.of(chosen, ErrorCodes.errNegativeStock)),
                                Map.of(),
                                negU >= 0 ? Map.of(negU, deficit) : Map.of()
                            );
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
                        long minNeeded;
                        if (cat.durabilityCostPerBatch() > 0 && cat.maxDurability() > 0) {
                            long stepDur = SafeMath.mulSaturating(cc.batches, cat.durabilityCostPerBatch());
                            long cumDur = SafeMath.addSaturating(cumulativeDurabilityUsed.getOrDefault(ck, 0L), stepDur);
                            cumulativeDurabilityUsed.put(ck, cumDur);
                            minNeeded = SafeMath.ceilDiv(cumDur, cat.maxDurability());
                        } else {
                            minNeeded = 1L;
                        }
                        long haveNow = totalFifo(producedPool, initialPool, ck);
                        if (haveNow < minNeeded) {
                            int cu = cone.localRes(ck);
                            if (cu >= 0) {
                                catalystDeficits.merge(cu, minNeeded - haveNow, Math::max);
                            }
                        }
                    }
                    for (InputSlot slot : rec.inputs()) {
                        ComponentStackKey chosen = Objects.requireNonNull(bindings.get(slot.slotIndex())).chosenResource();
                        long need = SafeMath.mulSaturating(cc.batches, slot.amountPerBatch());
                        long availNow = totalFifo(producedPool, initialPool, chosen);
                        if (!consumeFifo(producedPool, initialPool, chosen, need)) {
                            int negU = cone.localRes(chosen);
                            long deficit = Math.max(1L, need - availNow);
                            return new FinalizeOutcome(
                                ScheduleOutcome.failed(Map.of(chosen, ErrorCodes.errNegativeStock)),
                                Map.of(),
                                negU >= 0 ? Map.of(negU, deficit) : Map.of()
                            );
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
                            return new FinalizeOutcome(
                                ScheduleOutcome.failed(Map.of(sk, ErrorCodes.errMissingCycleSeed)),
                                Map.of()
                            );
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
                            ComponentStackKey ck = Objects.requireNonNull(icb.get(cat.slotIndex()));
                            catalystsReq.add(ck);
                            long minNeeded;
                            if (cat.durabilityCostPerBatch() > 0 && cat.maxDurability() > 0) {
                                long totalBatches = SafeMath.mulSaturating(inv.batches(), loop.iterations);
                                long stepDur = SafeMath.mulSaturating(totalBatches, cat.durabilityCostPerBatch());
                                long cumDur = SafeMath.addSaturating(cumulativeDurabilityUsed.getOrDefault(ck, 0L), stepDur);
                                cumulativeDurabilityUsed.put(ck, cumDur);
                                minNeeded = SafeMath.ceilDiv(cumDur, cat.maxDurability());
                            } else {
                                minNeeded = 1L;
                            }
                            long haveNow = totalFifo(producedPool, initialPool, ck);
                            if (haveNow < minNeeded) {
                                int cu = cone.localRes(ck);
                                if (cu >= 0) {
                                    catalystDeficits.merge(cu, minNeeded - haveNow, Math::max);
                                }
                            }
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
                                return new FinalizeOutcome(
                                    ScheduleOutcome.failed(Map.of(rk, ErrorCodes.errCycleInsufficientReagent)),
                                    Map.of()
                                );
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

        if (!catalystDeficits.isEmpty()) {
            Map<ComponentStackKey, String> reasons = new TreeMap<>();
            for (int cu : catalystDeficits.keySet()) {
                reasons.put(cone.resKeys[cu], ErrorCodes.errMissingCatalyst);
            }
            return new FinalizeOutcome(ScheduleOutcome.failed(reasons), catalystDeficits);
        }

        // Consume targets from produced pool first, then initial pool.
        for (TargetDemand td : request.targets()) {
            if (!consumeFifo(producedPool, initialPool, td.resource(), td.amount())) {
                return new FinalizeOutcome(
                    ScheduleOutcome.failed(Map.of(td.resource(), ErrorCodes.errGoalNotMet)),
                    Map.of()
                );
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
        return new FinalizeOutcome(
            ScheduleOutcome.ok(new ProductionPlan(planId, strategyLabel, planSteps, prep, surplus, totalCost, pendingCert)),
            Map.of()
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
        double[] rowPosFlow,
        @Nullable List<PoolRoute>[] poolRoutes,
        AssemblyWorkspace ws
    ) {
        ConeModel cone = built.cone();
        ConeLpBuilder.ColumnMeta[] cols = built.columns();
        int[] slotToPool = built.slotToTagPool();
        int[] catSlotToPool = built.catSlotToTagPool();
        long[] availStock = ws.availStock;
        Set<Integer> blockedCats = built.options().blockedCatalysts();
        Set<Integer> forbiddenCats = ws.forbiddenCatalysts;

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
            // Per-row relative noise filter: reject only IEEE-754 dust (< 1e-12 of every output row's total flow)
            // while never discarding legitimate 1-batch crafts alongside 10^11 mB fluid flows.
            boolean meaningful = false;
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                int outU = cone.outRes[oi];
                double contrib = totalFlow * cone.outAmount[oi];
                if (contrib > Math.max(activeTol, 1e-12 * rowPosFlow[outU])) {
                    meaningful = true;
                    break;
                }
            }
            if (!meaningful) {
                continue;
            }
            int inS = cone.inStart[r], inE = cone.inStart[r + 1];
            int catS = cone.catStart[r], catE = cone.catStart[r + 1];
            int inCount = inE - inS;
            int catCount = catE - catS;

            int[] catBinds = new int[catCount];
            for (int ci = 0; ci < catCount; ci++) {
                int cpos = catS + ci;
                int poolIdx = catSlotToPool[cpos];
                List<PoolRoute> catRoutes = poolIdx >= 0 ? poolRoutes[poolIdx] : null;
                int routePick = -1;
                if (catRoutes != null && !catRoutes.isEmpty()) {
                    for (PoolRoute pr : catRoutes) {
                        if (!blockedCats.contains(pr.candRes) && !forbiddenCats.contains(pr.candRes)) {
                            routePick = pr.candRes;
                            break;
                        }
                    }
                }
                if (routePick >= 0) {
                    catBinds[ci] = routePick;
                } else {
                    int rcs = cone.catCandStart[cpos], rce = cone.catCandStart[cpos + 1];
                    int[] candArr = rce > rcs ? cone.catCandRes : cone.lpCatCandRes;
                    int cs = rce > rcs ? rcs : cone.lpCatCandStart[cpos];
                    int ce = rce > rcs ? rce : cone.lpCatCandStart[cpos + 1];
                    int pick = -1;
                    for (int i = cs; i < ce; i++) {
                        int cu = candArr[i];
                        if (blockedCats.contains(cu) || forbiddenCats.contains(cu)) {
                            continue;
                        }
                        if (availStock[cu] > 0L) {
                            pick = cu;
                            break;
                        }
                        if (pick < 0 || cone.tier[cu] < cone.tier[pick]) {
                            pick = cu;
                        }
                    }
                    catBinds[ci] = pick >= 0 ? pick : candArr[cs];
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
                        if (routes == null || routes.isEmpty()) {
                            slotBinds[si] = cone.lpClassRep[cone.lpInClassStart[pos]];
                        } else {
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
                            } else {
                                slotBinds[si] = routes.get(0).candRes;
                            }
                        }
                    }
                }

                Map<Integer, Long> ins = new TreeMap<>();
                for (int si = 0; si < inCount; si++) {
                    int pos = inS + si;
                    ins.merge(slotBinds[si], cone.inAmount[pos], SafeMath::addSaturating);
                    int poolIdx = slotToPool[pos];
                    if (poolIdx >= 0 && chosenRouteIdx[si] >= 0) {
                        List<PoolRoute> routes = poolRoutes[poolIdx];
                        if (routes != null) {
                            PoolRoute pr = routes.get(chosenRouteIdx[si]);
                            pr.remaining = Math.max(0.0, pr.remaining - chunkFlow * cone.inAmount[pos]);
                        }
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
                if (suppressByproductBackEdge[cu]) continue;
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
        Int2ObjectOpenHashMap<IntArrayList> presenceNeedsOf,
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
        Int2ObjectOpenHashMap<IntArrayList> presenceNeedsOf,
        boolean[] scheduled
    ) {
        IntArrayList waiters = presenceNeedsOf.get(u);
        long minKeep = Math.max(1L, ws.reservedPresence[u]);
        if (waiters == null || simStock[u] - taken >= minKeep) return false;
        for (int wi = 0, wLen = waiters.size(); wi < wLen; wi++) {
            int w = waiters.getInt(wi);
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

    private static Set<Integer> buildSeedBootstrapMask(
        ConeModel cone,
        @Nullable IndexedRecipeGraph ig,
        Set<Integer> sccRecipes,
        Set<Integer> neededSeeds
    ) {
        boolean[] inMask = new boolean[cone.recipeCount];
        Set<Integer> mask = new HashSet<>(sccRecipes);
        for (int r : sccRecipes) {
            if (r >= 0 && r < inMask.length) inMask[r] = true;
        }
        boolean[] isNeededSeed = new boolean[cone.nodeCount];
        for (int su : neededSeeds) {
            if (su >= 0 && su < isNeededSeed.length) isNeededSeed[su] = true;
        }
        for (int r = 0; r < cone.recipeCount; r++) {
            if (!cone.lpRecActive[r] || inMask[r]) continue;
            if (recipeNeedsAnySeed(cone, ig, r, isNeededSeed)) {
                inMask[r] = true;
                mask.add(r);
            }
        }
        return mask;
    }

    private static boolean recipeNeedsAnySeed(
        ConeModel cone,
        @Nullable IndexedRecipeGraph ig,
        int r,
        boolean[] isNeededSeed
    ) {
        if (ig != null) {
            Map<ComponentStackKey, Long> selfSeeds = ig.selfAmplifyingSeedsOf(cone.recCompactId[r]);
            if (!selfSeeds.isEmpty()) {
                for (ComponentStackKey sk : selfSeeds.keySet()) {
                    int su = cone.localRes(sk);
                    if (su >= 0 && su < isNeededSeed.length && isNeededSeed[su]) {
                        return true;
                    }
                }
            }
        }
        boolean outputsNeededSeed = false;
        for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
            int ou = cone.outRes[oi];
            if (ou >= 0 && ou < isNeededSeed.length && isNeededSeed[ou]) {
                outputsNeededSeed = true;
                break;
            }
        }
        for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
            int cs = cone.lpInClassStart[pos];
            int ce = cone.lpInClassStart[pos + 1];
            if (ce - cs == 1) {
                int u = cone.lpClassRep[cs];
                if (u >= 0 && u < isNeededSeed.length && isNeededSeed[u]) {
                    return true;
                }
            } else if (outputsNeededSeed) {
                for (int c = cs; c < ce; c++) {
                    int u = cone.lpClassRep[c];
                    if (u >= 0 && u < isNeededSeed.length && isNeededSeed[u]) {
                        return true;
                    }
                }
            }
        }
        for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
            int cs = cone.lpCatCandStart[cpos];
            int ce = cone.lpCatCandStart[cpos + 1];
            if (ce - cs == 1) {
                int cu = cone.lpCatCandRes[cs];
                if (cu >= 0 && cu < isNeededSeed.length && isNeededSeed[cu]) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int[] findNonTrivialSccMembership(int mCount, IntOpenHashSet[] succ, boolean[] inOrder) {
        int[] sccOf = new int[mCount];
        Arrays.fill(sccOf, -1);
        int[] index = new int[mCount];
        Arrays.fill(index, -1);
        int[] low = new int[mCount];
        boolean[] onStack = new boolean[mCount];
        int[] tStack = new int[mCount];
        int tTop = 0;
        int curIdx = 0;
        int nextScc = 0;

        IntArrayList[] adj = new IntArrayList[mCount];
        for (int i = 0; i < mCount; i++) {
            if (inOrder[i]) continue;
            IntArrayList list = new IntArrayList(succ[i].size());
            for (IntIterator it = succ[i].iterator(); it.hasNext();) {
                int w = it.nextInt();
                if (!inOrder[w]) list.add(w);
            }
            adj[i] = list;
        }

        int[] callNode = new int[mCount];
        int[] callEdge = new int[mCount];
        for (int start = 0; start < mCount; start++) {
            if (inOrder[start] || index[start] != -1) continue;
            int cTop = 0;
            callNode[0] = start;
            callEdge[0] = 0;
            index[start] = low[start] = curIdx++;
            tStack[tTop++] = start;
            onStack[start] = true;

            while (cTop >= 0) {
                int v = callNode[cTop];
                int ei = callEdge[cTop];
                IntArrayList outs = adj[v];
                if (outs != null && ei < outs.size()) {
                    callEdge[cTop] = ei + 1;
                    int w = outs.getInt(ei);
                    if (index[w] == -1) {
                        index[w] = low[w] = curIdx++;
                        tStack[tTop++] = w;
                        onStack[w] = true;
                        cTop++;
                        callNode[cTop] = w;
                        callEdge[cTop] = 0;
                    } else if (onStack[w]) {
                        low[v] = Math.min(low[v], index[w]);
                    }
                } else {
                    if (low[v] == index[v]) {
                        int compStart = tTop;
                        int count = 0;
                        while (true) {
                            int w = tStack[--tTop];
                            onStack[w] = false;
                            count++;
                            if (w == v) break;
                        }
                        if (count > 1) {
                            int id = nextScc++;
                            for (int p = tTop; p < compStart; p++) {
                                sccOf[tStack[p]] = id;
                            }
                        }
                    }
                    cTop--;
                    if (cTop >= 0) {
                        int parent = callNode[cTop];
                        low[parent] = Math.min(low[parent], low[v]);
                    }
                }
            }
        }
        return sccOf;
    }

    private static boolean canPhaseFeed(AssemblyWorkspace ws, FinalNode prod, FinalNode cons, int resU) {
        if (prod.kind == NodeKind.acquire || prod.kind == NodeKind.linePull) {
            return true;
        }
        int pGroup = phaseGroupOf(prod);
        if (cons.kind == NodeKind.provision || cons.kind == NodeKind.setupLine) {
            // Prefer dedicated machine-provisioning sub-phases over main-phase crafts; finalizePlan's
            // supply fallback still connects main-phase producers if no dedicated sub-phase supplies it.
            return pGroup > 0 && ws.isPhaseExport(pGroup, resU);
        }
        int cGroup = phaseGroupOf(cons);
        if (pGroup == cGroup) {
            if (pGroup == 0 && nodeNeedsPresence(cons, resU) && ws.hasAnyPhaseExport(resU)) {
                return false;
            }
            return true;
        }
        if (ws.isPhaseExport(pGroup, resU)) {
            if (ws.isAncestorPhase(cGroup, pGroup)) {
                return true;
            }
            // Only feed a sibling phase when the sibling consumer requires resU as a catalyst or
            // loop working seed; ordinary sibling ingredients remain isolated to their own phase
            // (with finalizePlan's !hasSufficientPhaseProd fallback if supply is genuinely lacking).
            return nodeNeedsPresence(cons, resU)
                    && !nodeNeedsPresence(prod, resU)
                    && !ws.isPhaseExport(cGroup, resU);
        }
        return false;
    }

    private static boolean nodeNeedsCatalyst(FinalNode nd, int resU) {
        if (nd.craft != null) {
            for (int cu : nd.craft.use.catBindings) {
                if (cu == resU) return true;
            }
        } else if (nd.loop != null) {
            for (ActiveUse inner : nd.loop.uses) {
                for (int cu : inner.catBindings) {
                    if (cu == resU) return true;
                }
            }
        }
        return false;
    }

    private static boolean nodeNeedsPresence(FinalNode nd, int resU) {
        if (nodeNeedsCatalyst(nd, resU)) {
            return true;
        }
        return nd.loop != null && nd.loop.workingSeeds.containsKey(resU);
    }

    private static int phaseGroupOf(FinalNode nd) {
        if (nd.craft != null) return nd.craft.phaseGroup;
        if (nd.loop != null) return nd.loop.phaseGroup;
        return 0;
    }

    private static long nodeProduces(AssemblyWorkspace ws, FinalNode nd, int resU) {
        return switch (nd.kind) {
            case acquire -> nd.localId == resU ? ws.acquireAmounts[resU] : 0L;
            case linePull -> nd.localId == resU ? ws.linePullAmounts[resU] : 0L;
            case craft, convert -> nd.craft == null
                    ? 0L
                    : SafeMath.mulSaturating(nd.craft.batches, nd.craft.use.outputsPerBatch.getOrDefault(resU, 0L));
            case cycleLoop -> {
                if (nd.loop == null) yield 0L;
                long d = nd.loop.netDelta.getOrDefault(resU, 0L);
                yield d > 0L ? SafeMath.mulSaturating(nd.loop.iterations, d) : 0L;
            }
            default -> 0L;
        };
    }

    private static long nodeConsumes(FinalNode nd, int resU) {
        return switch (nd.kind) {
            case provision -> 1L;
            case craft, convert -> {
                if (nd.craft == null) yield 0L;
                long cons = SafeMath.mulSaturating(nd.craft.batches, nd.craft.use.inputsPerBatch.getOrDefault(resU, 0L));
                if (cons <= 0L) {
                    for (int cu : nd.craft.use.catBindings) {
                        if (cu == resU) {
                            yield 1L;
                        }
                    }
                }
                yield cons;
            }
            case cycleLoop -> {
                if (nd.loop == null) yield 0L;
                long d = nd.loop.netDelta.getOrDefault(resU, 0L);
                long cons = d < 0L ? SafeMath.mulSaturating(nd.loop.iterations, -d) : 0L;
                long seed = nd.loop.workingSeeds.getOrDefault(resU, 0L);
                long need = Math.max(cons, seed);
                if (need <= 0L) {
                    for (ActiveUse inner : nd.loop.uses) {
                        for (int cu : inner.catBindings) {
                            if (cu == resU) {
                                yield 1L;
                            }
                        }
                    }
                }
                yield need;
            }
            default -> 0L;
        };
    }

    private record IgnoredResEdge(int resU, int prodNode, int consNode) {}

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
        final int phaseGroup;
        long batches;

        CommittedCraft(ActiveUse use, int phaseGroup, long batches) {
            this.use = use;
            this.phaseGroup = phaseGroup;
            this.batches = batches;
        }
    }

    private record CommittedLoop(
        List<ActiveUse> uses,
        List<BootstrapSeedAnalyzer.TemplateInvocation> order,
        long iterations,
        Map<Integer, Long> workingSeeds,
        Map<Integer, Long> netDelta,
        int phaseGroup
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
        final int phaseCount;

        WorkspaceCheckpoint(
            long[] availStock,
            long[] reservedPresence,
            long[] acquireAmounts,
            long[] linePullAmounts,
            List<CommittedCraft> committedCrafts,
            int loopCount,
            int phaseCount
        ) {
            this.availStock = availStock.clone();
            this.reservedPresence = reservedPresence.clone();
            this.acquireAmounts = acquireAmounts.clone();
            this.linePullAmounts = linePullAmounts.clone();
            this.craftCount = committedCrafts.size();
            this.craftBatches = new long[craftCount];
            for (int i = 0; i < craftCount; i++) {
                this.craftBatches[i] = committedCrafts.get(i).batches;
            }
            this.loopCount = loopCount;
            this.phaseCount = phaseCount;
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
        final SubLpCache subLpCache;
        final Set<Namespace> automatedSystems = new HashSet<>();
        final Map<Namespace, SetupLineMeta> setupLines = new LinkedHashMap<>();
        final Set<MachineEntry> ownedMachines = new HashSet<>();
        final Set<MachineCapabilityId> ownedCaps = new HashSet<>();

        final boolean hasAnyInitialStock;
        final long[] initialStock;
        final long[] availStock;
        final long[] reservedPresence;
        final long[] acquireAmounts;
        final long[] linePullAmounts;
        final List<CommittedCraft> committedCrafts = new ArrayList<>();
        final List<CommittedLoop> committedLoops = new ArrayList<>();
        final Map<MachineEntry, ProvisionMeta> provisionedMachines = new TreeMap<>(MachineEntry.comparator);
        final Set<MachineEntry> processedMachines = new HashSet<>();
        final Set<MachineEntry> playerPreparedMachines = new TreeSet<>(MachineEntry.comparator);
        final Map<ComponentStackKey, String> failureReasons = new TreeMap<>();
        final Set<Integer> forbiddenCatalysts = new HashSet<>();
        final Set<Integer> failedCatalystResources = new TreeSet<>();
        final Set<Integer> failedCatalystRecipes = new TreeSet<>();
        final Set<Integer> catalystDiscoveredDupes = new LinkedHashSet<>();
        boolean catalystDiscoveredConservedOnly = true;
        boolean sawConservedContainerCut;
        int currentPhaseGroup;
        final List<Integer> phaseParent = new ArrayList<>(List.of(-1));
        final Set<Integer> catalystBootstrapPhases = new HashSet<>();
        final Int2ObjectOpenHashMap<IntOpenHashSet> phaseExportedResources = new Int2ObjectOpenHashMap<>();

        int spawnChildPhase(int parentPhase) {
            int child = phaseParent.size();
            phaseParent.add(parentPhase);
            return child;
        }

        void registerPhaseExports(int phaseGroup, Set<Integer> resources) {
            if (phaseGroup <= 0 || resources.isEmpty()) return;
            IntOpenHashSet set = phaseExportedResources.get(phaseGroup);
            if (set == null) {
                set = new IntOpenHashSet(resources.size());
                phaseExportedResources.put(phaseGroup, set);
            }
            for (int u : resources) {
                set.add(u);
            }
        }

        boolean isPhaseExport(int phaseGroup, int resU) {
            if (phaseGroup <= 0) return false;
            IntOpenHashSet set = phaseExportedResources.get(phaseGroup);
            return set != null && set.contains(resU);
        }

        boolean hasAnyPhaseExport(int resU) {
            for (IntOpenHashSet set : phaseExportedResources.values()) {
                if (set.contains(resU)) return true;
            }
            return false;
        }

        boolean isAncestorPhase(int candidateAncestor, int nodePhase) {
            int cur = nodePhase;
            while (cur > 0 && cur < phaseParent.size()) {
                int p = phaseParent.get(cur);
                if (p == candidateAncestor) return true;
                cur = p;
            }
            return false;
        }

        AssemblyWorkspace(
            ConeModel cone,
            PlanningRequest request,
            CostWeights weights,
            CostMetadataProvider meta,
            long[] initialStock,
            Set<Integer> automatedLocalRecipes,
            boolean allowConservedContainerLoops,
            SubLpCache subLpCache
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
            this.subLpCache = subLpCache;
            boolean anyStock = false;
            for (long v : initialStock) {
                if (v > 0L) {
                    anyStock = true;
                    break;
                }
            }
            this.hasAnyInitialStock = anyStock;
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
            return new WorkspaceCheckpoint(
                availStock,
                reservedPresence,
                acquireAmounts,
                linePullAmounts,
                committedCrafts,
                committedLoops.size(),
                phaseParent.size()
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
            while (phaseParent.size() > cp.phaseCount) {
                int removed = phaseParent.size() - 1;
                phaseParent.remove(removed);
                catalystBootstrapPhases.remove(removed);
                phaseExportedResources.remove(removed);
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
                if (existing.phaseGroup == currentPhaseGroup && existing.use.sameBindings(au)) {
                    existing.batches = SafeMath.addSaturating(existing.batches, batches);
                    return;
                }
            }
            committedCrafts.add(new CommittedCraft(au, currentPhaseGroup, batches));
        }

        long netAvailableBeforeLoops(int u) {
            long prod = SafeMath.addSaturating(availStock[u], SafeMath.addSaturating(acquireAmounts[u], linePullAmounts[u]));
            long cons = 0L;
            for (CommittedCraft cc : committedCrafts) {
                if (cc.phaseGroup != currentPhaseGroup && !isAncestorPhase(currentPhaseGroup, cc.phaseGroup)) {
                    continue;
                }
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

        long netAvailableForCatalyst(int u) {
            long prod = SafeMath.addSaturating(availStock[u], SafeMath.addSaturating(acquireAmounts[u], linePullAmounts[u]));
            long cons = 0L;
            for (CommittedCraft cc : committedCrafts) {
                boolean needsAsCat = false;
                for (int cu : cc.use.catBindings) {
                    if (cu == u) {
                        needsAsCat = true;
                        break;
                    }
                }
                if (!needsAsCat) {
                    long outPer = cc.use.outputsPerBatch.getOrDefault(u, 0L);
                    if (outPer > 0L) {
                        prod = SafeMath.addSaturating(prod, SafeMath.mulSaturating(cc.batches, outPer));
                    }
                }
                long inPer = cc.use.inputsPerBatch.getOrDefault(u, 0L);
                if (inPer > 0L) {
                    cons = SafeMath.addSaturating(cons, SafeMath.mulSaturating(cc.batches, inPer));
                }
            }
            for (CommittedLoop loop : committedLoops) {
                boolean needsAsCat = false;
                for (ActiveUse inner : loop.uses) {
                    for (int cu : inner.catBindings) {
                        if (cu == u) {
                            needsAsCat = true;
                            break;
                        }
                    }
                    if (needsAsCat) break;
                }
                long delta = loop.netDelta.getOrDefault(u, 0L);
                if (delta > 0L && !needsAsCat) {
                    prod = SafeMath.addSaturating(prod, SafeMath.mulSaturating(loop.iterations, delta));
                } else if (delta < 0L) {
                    cons = SafeMath.addSaturating(cons, SafeMath.mulSaturating(loop.iterations, -delta));
                }
            }
            for (MachineEntry m : provisionedMachines.keySet()) {
                if (!playerPreparedMachines.contains(m)) {
                    int mu = m.contentKey().map(cone::localRes).orElse(-1);
                    if (mu == u) {
                        cons = SafeMath.addSaturating(cons, 1L);
                    }
                }
            }
            return Math.max(0L, prod - cons);
        }

        boolean isCoveredByProvisioned(int r, ActiveUse use) {
            if (use.chosenMachine != null && provisionedMachines.containsKey(use.chosenMachine)) {
                return true;
            }
            List<MachineEntry> compat = cone.recCompatMachines[r];
            for (int i = 0, len = compat.size(); i < len; i++) {
                MachineEntry m = compat.get(i);
                if (provisionedMachines.containsKey(m)) {
                    use.chosenMachine = m;
                    return true;
                }
            }
            return false;
        }

        boolean isOwnedMachine(int r) {
            MachineCapabilityId cap = cone.recCapability[r];
            if (cap != null && ownedCaps.contains(cap)) return true;
            List<MachineEntry> compat = cone.recCompatMachines[r];
            for (int i = 0, len = compat.size(); i < len; i++) {
                MachineEntry m = compat.get(i);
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
            List<MachineEntry> compat = cone.recCompatMachines[r];
            for (int i = 0, len = compat.size(); i < len; i++) {
                MachineEntry m = compat.get(i);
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
