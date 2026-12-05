package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AutomatedLine;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.cost.CostMetadataProvider;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.PassBInventoryModel;
import dev.vfyjxf.cirrus.planning.core.cost.StepCosts;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Translates a {@link ConeModel}, {@link PlanningRequest}, {@link HumanGuidanceView}, and IRLS
 * amortization state into a sparse upper-bounded linear program for {@link RevisedSimplexSolver}.
 *
 * <p>Key structural properties:
 * <ul>
 *   <li>Single-candidate input slots fold directly into the recipe stoichiometry column.</li>
 *   <li>Multi-candidate Tag/OR slots sharing an identical candidate set share one virtual Tag-pool
 *       row, compressing row count by 5x-10x while keeping Tag routing exact.</li>
 *   <li>All {@code freeBase} resources stay as explicit stoichiometry rows so perpetual-motion
 *       checks never misclassify legal {@code freeBase} production lines.</li>
 *   <li>Upper bounds encode {@code usableStock}, {@code AcquisitionOption.guaranteedQuantity}, and
 *       {@code AutomatedLine.bufferedStock} with zero extra constraint rows.</li>
 *   <li>Degrading tool catalysts contribute linear durability wear ({@code durCost / maxDur}) into
 *       the tool resource balance; unstocked non-degrading catalysts and unowned machines amortize
 *       their fixed setup costs via IRLS.</li>
 *   <li>Matrix {@code A}, RHS {@code b}, and bounds {@code u} stay invariant across IRLS rounds and
 *       Pareto weight sweeps so {@link #recomputeCosts} enables zero-Phase-I warm starts.</li>
 * </ul>
 */
public final class ConeLpBuilder {

    public static final double defaultIrlsDelta = 0.15;
    private static final double minRecipeCostFloor = 1e-4;
    private static final double surplusPenaltyBase = 1e-5;
    private static final double tagRouteBaseCost = 1e-6;
    private static final double discouragedPenalty = 5_000.0;
    private static final double lastResortPenalty = 500_000.0;
    private static final double nonPinnedCompetitorPenalty = 10_000_000.0;
    private static final int maxMachinesPerRecipeCols = 4;

    private ConeLpBuilder() {}

    public enum ColumnKind {
        recipe,
        stock,
        acquire,
        lineBuffered,
        lineStream,
        tagRoute,
        surplus
    }

    public record ColumnMeta(
        ColumnKind kind,
        int primaryId,
        int secondaryId,
        @Nullable MachineEntry chosenMachine,
        boolean machineOwned,
        int unstockedCatRes,
        @Nullable TagKey<?> routeTag
    ) {}

    public record TagPoolMeta(
        int poolIndex,
        int rowIndex,
        @Nullable TagKey<?> tag,
        int[] candidateReps
    ) {}

    public record BuildOptions(
        Set<Integer> maskedLocalRecipes,
        boolean allowLastResort,
        boolean enforcePinnedPreference,
        @Nullable Map<Integer, Long> overrideDemands,
        @Nullable Map<Integer, Long> overrideUsableStock,
        double irlsDelta,
        Set<Integer> blockedCatalysts
    ) {
        public static final BuildOptions defaults = new BuildOptions(Set.of(), false, true, null, null, defaultIrlsDelta, Set.of());

        public BuildOptions(
            Set<Integer> maskedLocalRecipes,
            boolean allowLastResort,
            boolean enforcePinnedPreference,
            @Nullable Map<Integer, Long> overrideDemands,
            @Nullable Map<Integer, Long> overrideUsableStock,
            double irlsDelta
        ) {
            this(maskedLocalRecipes, allowLastResort, enforcePinnedPreference, overrideDemands, overrideUsableStock, irlsDelta, Set.of());
        }

        public BuildOptions {
            maskedLocalRecipes = maskedLocalRecipes == null ? Set.of() : Set.copyOf(maskedLocalRecipes);
            blockedCatalysts = blockedCatalysts == null ? Set.of() : Set.copyOf(blockedCatalysts);
            if (!Double.isFinite(irlsDelta) || irlsDelta <= 0.0) {
                throw new IllegalArgumentException("irlsDelta must be > 0, got " + irlsDelta);
            }
        }

        public BuildOptions withMaskedRecipes(Set<Integer> masked) {
            return new BuildOptions(masked, allowLastResort, enforcePinnedPreference, overrideDemands, overrideUsableStock, irlsDelta, blockedCatalysts);
        }

        public BuildOptions withAllowLastResort(boolean allow) {
            return new BuildOptions(maskedLocalRecipes, allow, enforcePinnedPreference, overrideDemands, overrideUsableStock, irlsDelta, blockedCatalysts);
        }

        public BuildOptions withBlockedCatalysts(Set<Integer> blocked) {
            return new BuildOptions(maskedLocalRecipes, allowLastResort, enforcePinnedPreference, overrideDemands, overrideUsableStock, irlsDelta, blocked);
        }
    }

    public record IrlsState(
        Map<MachineEntry, Double> machineFlow,
        Map<Integer, Double> catalystFlow,
        Map<String, Double> tripEpisodeFlow,
        Map<Integer, Double> lineFlow,
        Map<Integer, Double> recipeColFlow,
        double @Nullable [] prevResourceDuals
    ) {
        public static final IrlsState initial = new IrlsState(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null);
    }

    public record BuiltConeLp(
        ConeModel cone,
        PlanningRequest request,
        CostMetadataProvider meta,
        BuildOptions options,
        RevisedSimplexSolver.SparseLpProblem problem,
        ColumnMeta[] columns,
        TagPoolMeta[] tagPools,
        int[] slotToTagPool,
        int[] catSlotToTagPool,
        boolean[] resourceHasPinnedProducer,
        Map<MachineEntry, Integer> machineConeCoverage,
        Map<Integer, Integer> unstockedCatConeCoverage,
        long demandScale,
        int[] resToRow,
        int[] rowToRes
    ) {
        public int rowOfResource(int localRes) {
            return (localRes >= 0 && localRes < resToRow.length) ? resToRow[localRes] : -1;
        }

        public int resourceOfRow(int row) {
            return (row >= 0 && row < rowToRes.length) ? rowToRes[row] : -1;
        }

        public double dualOfResource(double @Nullable [] dual, int localRes) {
            if (dual == null) {
                return Double.NaN;
            }
            int row = rowOfResource(localRes);
            return (row >= 0 && row < dual.length) ? dual[row] : Double.NaN;
        }

        public BuiltConeLp withCosts(double[] newCosts) {
            RevisedSimplexSolver.SparseLpProblem p = problem;
            RevisedSimplexSolver.SparseLpProblem updated = new RevisedSimplexSolver.SparseLpProblem(
                p.numRows(),
                p.numCols(),
                p.colStart(),
                p.rowIdx(),
                p.values(),
                p.rhs(),
                newCosts,
                p.upperBound()
            );
            return new BuiltConeLp(
                cone,
                request,
                meta,
                options,
                updated,
                columns,
                tagPools,
                slotToTagPool,
                catSlotToTagPool,
                resourceHasPinnedProducer,
                machineConeCoverage,
                unstockedCatConeCoverage,
                demandScale,
                resToRow,
                rowToRes
            );
        }

        public BuiltConeLp withOptions(BuildOptions newOptions) {
            return new BuiltConeLp(
                cone,
                request,
                meta,
                newOptions,
                problem,
                columns,
                tagPools,
                slotToTagPool,
                catSlotToTagPool,
                resourceHasPinnedProducer,
                machineConeCoverage,
                unstockedCatConeCoverage,
                demandScale,
                resToRow,
                rowToRes
            );
        }

        /**
         * Returns a lightweight copy whose masked recipe columns have their upper bound fixed to 0.0,
         * avoiding a full sparse LP matrix rebuild on outer cut rounds where only masked recipes grow.
         */
        public BuiltConeLp withAdditionalMaskedRecipes(Set<Integer> masked) {
            if (masked.equals(options.maskedLocalRecipes())) {
                return this;
            }
            RevisedSimplexSolver.SparseLpProblem p = problem;
            double[] newUb = p.upperBound().clone();
            for (int j = 0; j < columns.length; j++) {
                ColumnMeta cm = columns[j];
                if (cm.kind() == ColumnKind.recipe && masked.contains(cm.primaryId())) {
                    newUb[j] = 0.0;
                }
            }
            RevisedSimplexSolver.SparseLpProblem updated = new RevisedSimplexSolver.SparseLpProblem(
                p.numRows(),
                p.numCols(),
                p.colStart(),
                p.rowIdx(),
                p.values(),
                p.rhs(),
                p.cost(),
                newUb
            );
            return new BuiltConeLp(
                cone,
                request,
                meta,
                options.withMaskedRecipes(masked),
                updated,
                columns,
                tagPools,
                slotToTagPool,
                catSlotToTagPool,
                resourceHasPinnedProducer,
                machineConeCoverage,
                unstockedCatConeCoverage,
                demandScale,
                resToRow,
                rowToRes
            );
        }

        /**
         * Aggregates primal solution flows into an {@link IrlsState} for the next IRLS iteration.
         */
        public IrlsState extractIrlsState(double[] primal, double[] dual) {
            Map<MachineEntry, Double> machFlow = new HashMap<>();
            Map<Integer, Double> catFlow = new HashMap<>();
            Map<String, Double> tripFlow = new HashMap<>();
            Map<Integer, Double> lineFlow = new HashMap<>();
            Map<Integer, Double> recFlow = new HashMap<>();

            for (int j = 0; j < columns.length; j++) {
                double x = primal[j];
                if (x <= 1e-9) continue;
                ColumnMeta cm = columns[j];
                switch (cm.kind()) {
                    case recipe -> {
                        recFlow.put(j, x);
                        if (!cm.machineOwned() && cm.chosenMachine() != null) {
                            machFlow.merge(cm.chosenMachine(), x, Double::sum);
                        }
                        if (cm.unstockedCatRes() >= 0) {
                            catFlow.merge(cm.unstockedCatRes(), x, Double::sum);
                        }
                    }
                    case acquire -> {
                        int u = cm.primaryId();
                        AcquisitionOption opt = cone.acquireOption[u];
                        if (opt != null && !cone.freeBase[u] && opt.fixedTripHumanSeconds() > 0.0) {
                            String ep = opt.tripEpisodeId().isEmpty()
                                    ? ("res:" + cone.resKeys[u].canonicalKey())
                                    : opt.tripEpisodeId();
                            tripFlow.merge(ep, x / StepCosts.unitScale(cone.resKeys[u]), Double::sum);
                        }
                    }
                    case lineBuffered, lineStream -> lineFlow.merge(cm.primaryId(), x, Double::sum);
                    default -> {}
                }
            }
            double[] resDuals = new double[cone.nodeCount];
            int lim = Math.min(rowToRes.length, dual.length);
            for (int row = 0; row < lim; row++) {
                resDuals[rowToRes[row]] = dual[row];
            }
            return new IrlsState(machFlow, catFlow, tripFlow, lineFlow, recFlow, resDuals);
        }
    }

    /**
     * Builds the full sparse LP structure and initial objective costs.
     */
    public static BuiltConeLp build(
        ConeModel cone,
        PlanningRequest request,
        CostWeights effectiveWeights,
        CostMetadataProvider meta,
        BuildOptions options,
        IrlsState irls
    ) {
        Objects.requireNonNull(cone, "cone");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(effectiveWeights, "effectiveWeights");
        Objects.requireNonNull(meta, "meta");
        BuildOptions opts = options == null ? BuildOptions.defaults : options;
        IrlsState irlsState = irls == null ? IrlsState.initial : irls;

        FacilitySnapshot fac = request.context().facilities();
        HumanGuidanceView guidance = request.context().guidance();
        InventorySnapshot inv = request.context().inventory();
        PreferenceModifiers modifiers = request.profile().modifiers();
        PreferenceModifiers.StockReferenceMode stockMode = modifiers.stockMode();
        boolean ignoreStock = stockMode == PreferenceModifiers.StockReferenceMode.ignore;
        boolean forbidTrips = modifiers.forbidFieldTrips();

        // 1. Pre-index owned machines and capabilities.
        Set<MachineEntry> ownedMachines = new HashSet<>();
        Set<MachineCapabilityId> ownedCaps = new HashSet<>();
        List<OwnedMachineGroup> ownedGroups = fac.ownedMachines();
        for (int i = 0, len = ownedGroups.size(); i < len; i++) {
            OwnedMachineGroup g = ownedGroups.get(i);
            if (g.count() > 0) {
                ownedMachines.add(g.machine());
                ownedCaps.add(g.capability());
            }
        }

        // 2. Build demand RHS for resources and compute demand scale.
        int nodeCount = cone.nodeCount;
        double[] baseRhs = new double[nodeCount];
        long demandScale = 1L;
        if (opts.overrideDemands() != null) {
            long sum = 0L;
            for (var e : opts.overrideDemands().entrySet()) {
                int u = e.getKey();
                long amt = e.getValue();
                if (u >= 0 && u < nodeCount && amt > 0L) {
                    baseRhs[u] += (double) amt;
                    sum = SafeMath.addSaturating(sum, amt);
                }
            }
            demandScale = Math.max(1L, sum);
        } else {
            long sum = 0L;
            for (TargetDemand td : request.targets()) {
                int u = cone.localRes(td.resource());
                if (u >= 0 && td.amount() > 0L) {
                    baseRhs[u] += (double) td.amount();
                    sum = SafeMath.addSaturating(sum, td.amount());
                }
            }
            demandScale = Math.max(1L, sum);
        }

        // Single-target CycleBreakRule check (prevents transitive banned recipes from entering the LP).
        @Nullable
        ComponentStackKey soleTarget = (opts.overrideDemands() == null && request.targets().size() == 1)
                ? request.targets().get(0).resource()
                : null;

        long[] effectiveStock = new long[nodeCount];
        if (!ignoreStock) {
            if (opts.overrideUsableStock() != null) {
                for (var e : opts.overrideUsableStock().entrySet()) {
                    int u = e.getKey();
                    long v = e.getValue();
                    if (u >= 0 && u < nodeCount && v > 0L) {
                        effectiveStock[u] = v;
                    }
                }
            } else {
                System.arraycopy(cone.usableStock, 0, effectiveStock, 0, nodeCount);
            }
        }

        // 3. Identify eligible recipes, shared Tag pools, and pinned-output markers.
        //    When overrideDemands is set (PostSolveScheduler seed/machine/catalyst sub-LPs),
        //    run an exact backward BFS from the demanded resources to compact the LP strictly
        //    to the reachable sub-cone instead of rebuilding/solving the full graph.
        int recipeCount = cone.recipeCount;
        boolean[] maskedRec = new boolean[recipeCount];
        for (int mr : opts.maskedLocalRecipes()) {
            if (mr >= 0 && mr < recipeCount) {
                maskedRec[mr] = true;
            }
        }
        boolean[] blockedCat = new boolean[nodeCount];
        boolean hasBlockedCat = false;
        for (int bc : opts.blockedCatalysts()) {
            if (bc >= 0 && bc < nodeCount) {
                blockedCat[bc] = true;
                hasBlockedCat = true;
            }
        }
        // Per-recipe owned/free machine check cache: 0=unknown, 1=false, 2=true.
        byte[] recOwnedState = new byte[recipeCount];

        boolean pruneSubCone = opts.overrideDemands() != null;
        boolean[] subRecMask = null;
        int @Nullable [] subRecList = null;
        int[] resToRow = new int[nodeCount];
        int[] rowToRes;
        int activeResCount;

        if (pruneSubCone) {
            boolean[] inSubRes = new boolean[nodeCount];
            boolean[] rowNeeded = new boolean[nodeCount];
            subRecMask = new boolean[recipeCount];
            IntBuf subRecBuf = new IntBuf(256);
            int[] bfsQ = new int[nodeCount];
            int qHead = 0;
            int qTail = 0;
            for (int u = 0; u < nodeCount; u++) {
                if (baseRhs[u] > 0.0) {
                    inSubRes[u] = true;
                    rowNeeded[u] = true;
                    bfsQ[qTail++] = u;
                }
            }
            int[] lpProdStart = cone.lpProdStart();
            int[] lpProdRecipe = cone.lpProdRecipe();
            while (qHead < qTail) {
                int u = bfsQ[qHead++];
                int ps = lpProdStart[u];
                int pe = lpProdStart[u + 1];
                for (int pi = ps; pi < pe; pi++) {
                    int r = lpProdRecipe[pi];
                    if (subRecMask[r] || maskedRec[r]) continue;
                    if (!opts.allowLastResort()
                            && cone.recAdvisory[r] == RecipeAdvisory.lastResort
                            && !cone.recPinned[r]) {
                        continue;
                    }
                    List<MachineEntry> compat = cone.recCompatMachines[r];
                    if (!cone.recHandCraftable[r]
                            && !compat.isEmpty()
                            && !isOwnedOrFreeMachineCached(cone, r, fac, ownedMachines, ownedCaps, recOwnedState)) {
                        boolean anyWilling = false;
                        for (int mi = 0, mLen = compat.size(); mi < mLen; mi++) {
                            if (guidance.isWillingToBuild(compat.get(mi))) {
                                anyWilling = true;
                                break;
                            }
                        }
                        if (!anyWilling) continue;
                    }
                    subRecMask[r] = true;
                    subRecBuf.add(r);
                    for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                        int cs = cone.lpInClassStart[pos];
                        int ce = cone.lpInClassStart[pos + 1];
                        for (int c = cs; c < ce; c++) {
                            int cu = cone.lpClassRep[c];
                            if (!inSubRes[cu]) {
                                inSubRes[cu] = true;
                                rowNeeded[cu] = true;
                                bfsQ[qTail++] = cu;
                            }
                        }
                    }
                    for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                        if (cone.catDurCost[cpos] > 0 && cone.catMaxDur[cpos] > 0) {
                            int cs = cone.catCandStart[cpos];
                            int ce = cone.catCandStart[cpos + 1];
                            for (int c = cs; c < ce; c++) {
                                int cu = cone.catCandRes[c];
                                if (hasBlockedCat && blockedCat[cu]) continue;
                                if (!inSubRes[cu]) {
                                    inSubRes[cu] = true;
                                    rowNeeded[cu] = true;
                                    bfsQ[qTail++] = cu;
                                }
                            }
                        }
                    }
                    for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                        rowNeeded[cone.outRes[oi]] = true;
                    }
                }
            }
            int[] rawSubRecs = subRecBuf.toArray();
            subRecList = pruneUnreachableSubConeRecipes(
                cone,
                rawSubRecs,
                rowNeeded,
                baseRhs,
                effectiveStock,
                ignoreStock,
                forbidTrips,
                guidance,
                blockedCat,
                hasBlockedCat
            );
            Arrays.sort(subRecList);
            Arrays.fill(rowNeeded, false);
            for (int u = 0; u < nodeCount; u++) {
                if (baseRhs[u] > 0.0) {
                    rowNeeded[u] = true;
                }
            }
            for (int r : subRecList) {
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    rowNeeded[cone.outRes[oi]] = true;
                }
                for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                    for (int c = cone.lpInClassStart[pos]; c < cone.lpInClassStart[pos + 1]; c++) {
                        rowNeeded[cone.lpClassRep[c]] = true;
                    }
                }
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    if (cone.catDurCost[cpos] > 0 && cone.catMaxDur[cpos] > 0) {
                        for (int c = cone.catCandStart[cpos]; c < cone.catCandStart[cpos + 1]; c++) {
                            int cu = cone.catCandRes[c];
                            if (!hasBlockedCat || !blockedCat[cu]) {
                                rowNeeded[cu] = true;
                            }
                        }
                    }
                }
            }
            Arrays.fill(resToRow, -1);
            int count = 0;
            for (int u = 0; u < nodeCount; u++) {
                if (rowNeeded[u]) {
                    resToRow[u] = count++;
                }
            }
            activeResCount = count;
            rowToRes = new int[activeResCount];
            for (int u = 0; u < nodeCount; u++) {
                int row = resToRow[u];
                if (row >= 0) {
                    rowToRes[row] = u;
                }
            }
        } else {
            activeResCount = nodeCount;
            rowToRes = new int[nodeCount];
            for (int u = 0; u < nodeCount; u++) {
                resToRow[u] = u;
                rowToRes[u] = u;
            }
        }

        boolean[] recEligible = new boolean[recipeCount];
        int eligibleRecCount = 0;
        boolean[] resHasPinned = new boolean[nodeCount];
        int totalInSlots = cone.inStart[recipeCount];
        int totalCatSlots = cone.catStart[recipeCount];
        int[] slotToTagPool = new int[totalInSlots];
        int[] catSlotToTagPool = new int[totalCatSlots];
        Arrays.fill(slotToTagPool, -1);
        Arrays.fill(catSlotToTagPool, -1);

        Map<TagPoolKey, Integer> poolByKey = new LinkedHashMap<>();
        List<TagPoolMeta> tagPoolsList = new ArrayList<>();

        int loopLen = subRecList != null ? subRecList.length : recipeCount;
        for (int idx = 0; idx < loopLen; idx++) {
            int r = subRecList != null ? subRecList[idx] : idx;
            if (!cone.lpRecActive[r] || maskedRec[r]) {
                continue;
            }
            CompiledRecipe rec = cone.recObjects[r];
            if (!opts.allowLastResort()
                    && cone.recAdvisory[r] == RecipeAdvisory.lastResort
                    && !cone.recPinned[r]) {
                continue;
            }
            if (soleTarget != null && guidance.isRecipeBannedForTarget(soleTarget, rec.key())) {
                continue;
            }
            // Verify machine willingness for non-handcraftable recipes.
            List<MachineEntry> compat = cone.recCompatMachines[r];
            if (subRecMask == null
                    && !cone.recHandCraftable[r]
                    && !compat.isEmpty()
                    && !isOwnedOrFreeMachineCached(cone, r, fac, ownedMachines, ownedCaps, recOwnedState)) {
                boolean anyWilling = false;
                for (int mi = 0, mLen = compat.size(); mi < mLen; mi++) {
                    if (guidance.isWillingToBuild(compat.get(mi))) {
                        anyWilling = true;
                        break;
                    }
                }
                if (!anyWilling) {
                    continue;
                }
            }

            // Register multi-candidate slots into shared Tag pools.
            boolean slotsOk = true;
            for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                int cs = cone.lpInClassStart[pos];
                int ce = cone.lpInClassStart[pos + 1];
                if (ce <= cs) {
                    slotsOk = false;
                    break;
                }
                if (ce - cs > 1) {
                    int[] reps = filterSlotRepsForPool(cone, pos, cs, ce, effectiveStock, inv, stockMode);
                    if (reps.length == 0) {
                        slotsOk = false;
                        break;
                    }
                    if (reps.length > 1) {
                        int poolIdx = registerTagPool(
                            cone.inTag[pos],
                            reps,
                            activeResCount,
                            poolByKey,
                            tagPoolsList
                        );
                        slotToTagPool[pos] = poolIdx;
                    }
                }
            }
            if (!slotsOk) continue;

            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                int cs = cone.catCandStart[cpos];
                int ce = cone.catCandStart[cpos + 1];
                if (ce <= cs) {
                    slotsOk = false;
                    break;
                }
                int eligibleCount = ce - cs;
                if (hasBlockedCat) {
                    eligibleCount = 0;
                    for (int i = cs; i < ce; i++) {
                        if (!blockedCat[cone.catCandRes[i]]) {
                            eligibleCount++;
                        }
                    }
                    if (eligibleCount == 0) {
                        slotsOk = false;
                        break;
                    }
                }
                if (cone.catDurCost[cpos] > 0 && cone.catMaxDur[cpos] > 0 && eligibleCount > 1) {
                    int[] cands;
                    if (hasBlockedCat && eligibleCount < ce - cs) {
                        cands = new int[eligibleCount];
                        int w = 0;
                        for (int i = cs; i < ce; i++) {
                            int cu = cone.catCandRes[i];
                            if (!blockedCat[cu]) cands[w++] = cu;
                        }
                    } else {
                        cands = Arrays.copyOfRange(cone.catCandRes, cs, ce);
                    }
                    Arrays.sort(cands);
                    int poolIdx = registerTagPool(null, cands, activeResCount, poolByKey, tagPoolsList);
                    catSlotToTagPool[cpos] = poolIdx;
                }
            }
            if (!slotsOk) continue;

            recEligible[r] = true;
            eligibleRecCount++;
            if (cone.recPinned[r]) {
                int outS = cone.outStart[r];
                int outE = cone.outStart[r + 1];
                boolean singleOut = (outE - outS) == 1;
                for (int oi = outS; oi < outE; oi++) {
                    int outU = cone.outRes[oi];
                    if (singleOut || baseRhs[outU] > 0.0) {
                        resHasPinned[outU] = true;
                    }
                }
            }
        }

        int numPools = tagPoolsList.size();
        int numRows = activeResCount + numPools;
        double[] rhs = new double[numRows];
        for (int row = 0; row < activeResCount; row++) {
            rhs[row] = baseRhs[rowToRes[row]];
        }

        // 4. Assemble sparse CSC columns (tight initial capacity from exact eligible recipe count).
        int estCols = eligibleRecCount + activeResCount * 2 + numPools * 2 + 16;
        int estNnz = eligibleRecCount * 4 + activeResCount * 2 + numPools * 4 + 32;
        List<ColumnMeta> colMetas = new ArrayList<>(estCols);
        IntBuf colStartBuf = new IntBuf(estCols + 1);
        IntBuf rowIdxBuf = new IntBuf(estNnz);
        DoubleBuf valBuf = new DoubleBuf(estNnz);
        DoubleBuf ubBuf = new DoubleBuf(estCols);

        Map<MachineEntry, Integer> machineCoverage = new HashMap<>();
        Map<Integer, Integer> unstockedCatCoverage = new HashMap<>();

        // 4a. Recipe columns using zero-allocation primitive row accumulator.
        int[] rowMark = new int[numRows];
        int[] rowPos = new int[numRows];
        int[] accRows = new int[32];
        double[] accVals = new double[32];
        int markEpoch = 0;

        for (int idx = 0; idx < loopLen; idx++) {
            int r = subRecList != null ? subRecList[idx] : idx;
            if (!recEligible[r]) continue;
            if (opts.enforcePinnedPreference()
                    && !cone.recPinned[r]
                    && isDisplacedByPinnedProducer(cone, r, resHasPinned, baseRhs)) {
                continue;
            }
            markEpoch++;
            int accLen = 0;

            // Outputs (+)
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                int row = resToRow[cone.outRes[oi]];
                if (row < 0) continue;
                double delta = (double) cone.outAmount[oi];
                if (rowMark[row] != markEpoch) {
                    if (accLen == accRows.length) {
                        accRows = Arrays.copyOf(accRows, accRows.length * 2);
                        accVals = Arrays.copyOf(accVals, accVals.length * 2);
                    }
                    rowMark[row] = markEpoch;
                    rowPos[row] = accLen;
                    accRows[accLen] = row;
                    accVals[accLen] = delta;
                    accLen++;
                } else {
                    accVals[rowPos[row]] += delta;
                }
            }

            // Inputs (-)
            for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                int poolIdx = slotToTagPool[pos];
                int row;
                if (poolIdx >= 0) {
                    row = activeResCount + poolIdx;
                } else {
                    int cs = cone.lpInClassStart[pos];
                    int ce = cone.lpInClassStart[pos + 1];
                    int singleRep;
                    if (ce - cs == 1) {
                        singleRep = cone.lpClassRep[cs];
                    } else {
                        int[] reps = filterSlotRepsForPool(cone, pos, cs, ce, effectiveStock, inv, stockMode);
                        singleRep = reps[0];
                    }
                    row = resToRow[singleRep];
                }
                if (row < 0) continue;
                double delta = -(double) cone.inAmount[pos];
                if (rowMark[row] != markEpoch) {
                    if (accLen == accRows.length) {
                        accRows = Arrays.copyOf(accRows, accRows.length * 2);
                        accVals = Arrays.copyOf(accVals, accVals.length * 2);
                    }
                    rowMark[row] = markEpoch;
                    rowPos[row] = accLen;
                    accRows[accLen] = row;
                    accVals[accLen] = delta;
                    accLen++;
                } else {
                    accVals[rowPos[row]] += delta;
                }
            }

            // Catalysts: degrading tool wear (-) & non-degrading unstocked catalyst tracking.
            int primaryUnstockedCat = -1;
            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                int dur = cone.catDurCost[cpos];
                int maxDur = cone.catMaxDur[cpos];
                int cs = cone.catCandStart[cpos];
                int ce = cone.catCandStart[cpos + 1];
                if (dur > 0 && maxDur > 0) {
                    double wear = (double) dur / (double) maxDur;
                    int poolIdx = catSlotToTagPool[cpos];
                    int singleCat = cone.catCandRes[cs];
                    if (poolIdx < 0 && hasBlockedCat) {
                        for (int i = cs; i < ce; i++) {
                            if (!blockedCat[cone.catCandRes[i]]) {
                                singleCat = cone.catCandRes[i];
                                break;
                            }
                        }
                    }
                    int row = poolIdx >= 0 ? (activeResCount + poolIdx) : resToRow[singleCat];
                    if (row >= 0) {
                        if (rowMark[row] != markEpoch) {
                            if (accLen == accRows.length) {
                                accRows = Arrays.copyOf(accRows, accRows.length * 2);
                                accVals = Arrays.copyOf(accVals, accVals.length * 2);
                            }
                            rowMark[row] = markEpoch;
                            rowPos[row] = accLen;
                            accRows[accLen] = row;
                            accVals[accLen] = -wear;
                            accLen++;
                        } else {
                            accVals[rowPos[row]] -= wear;
                        }
                    }
                } else {
                    boolean anyStocked = false;
                    int bestCand = -1;
                    for (int i = cs; i < ce; i++) {
                        int cu = cone.catCandRes[i];
                        if (hasBlockedCat && blockedCat[cu]) continue;
                        if (effectiveStock[cu] > 0L) {
                            anyStocked = true;
                            break;
                        }
                        if (bestCand < 0 || cone.tier[cu] < cone.tier[bestCand]) {
                            bestCand = cu;
                        }
                    }
                    if (!anyStocked && bestCand >= 0 && primaryUnstockedCat < 0) {
                        primaryUnstockedCat = bestCand;
                    }
                }
            }

            // Compact non-zeros in-place (removes exact zeros when a multi-slot recipe cancels itself).
            int entryCount = 0;
            for (int i = 0; i < accLen; i++) {
                double v = accVals[i];
                if (Math.abs(v) > 1e-12) {
                    accRows[entryCount] = accRows[i];
                    accVals[entryCount] = v;
                    entryCount++;
                }
            }
            if (entryCount == 0) continue;

            // Machine variants: 1 column if owned/handcraftable/machine-less; up to maxMachinesPerRecipeCols for unowned.
            if (cone.recHandCraftable[r]
                    || cone.recCompatMachines[r].isEmpty()
                    || isOwnedOrFreeMachineCached(cone, r, fac, ownedMachines, ownedCaps, recOwnedState)) {
                MachineEntry ownedM = pickOwnedMachine(cone, r, fac, ownedMachines, ownedCaps);
                appendColumn(
                    colStartBuf,
                    rowIdxBuf,
                    valBuf,
                    ubBuf,
                    accRows,
                    accVals,
                    entryCount,
                    Double.POSITIVE_INFINITY
                );
                colMetas.add(new ColumnMeta(ColumnKind.recipe, r, -1, ownedM, true, primaryUnstockedCat, null));
                if (primaryUnstockedCat >= 0) {
                    unstockedCatCoverage.merge(primaryUnstockedCat, 1, Integer::sum);
                }
            } else {
                int added = 0;
                List<MachineEntry> compat = cone.recCompatMachines[r];
                for (int mi = 0, mLen = compat.size(); mi < mLen; mi++) {
                    if (added >= maxMachinesPerRecipeCols) break;
                    MachineEntry m = compat.get(mi);
                    if (!guidance.isWillingToBuild(m)) continue;
                    appendColumn(
                        colStartBuf,
                        rowIdxBuf,
                        valBuf,
                        ubBuf,
                        accRows,
                        accVals,
                        entryCount,
                        Double.POSITIVE_INFINITY
                    );
                    colMetas.add(new ColumnMeta(ColumnKind.recipe, r, added, m, false, primaryUnstockedCat, null));
                    machineCoverage.merge(m, 1, Integer::sum);
                    if (primaryUnstockedCat >= 0) {
                        unstockedCatCoverage.merge(primaryUnstockedCat, 1, Integer::sum);
                    }
                    added++;
                }
            }
        }

        // 4b. Stock columns (0 <= u_i <= usableStock[i]).
        if (!ignoreStock) {
            for (int row = 0; row < activeResCount; row++) {
                int u = rowToRes[row];
                if (cone.bannedRes[u] || effectiveStock[u] <= 0L) continue;
                appendSingleton(colStartBuf, rowIdxBuf, valBuf, ubBuf, row, 1.0, (double) effectiveStock[u]);
                colMetas.add(new ColumnMeta(ColumnKind.stock, u, -1, null, true, -1, null));
            }
        }

        // 4c. Acquire columns (0 <= a_i <= guaranteedQuantity).
        for (int row = 0; row < activeResCount; row++) {
            int u = rowToRes[row];
            if (cone.bannedRes[u]) continue;
            AcquisitionOption opt = cone.acquireOption[u];
            boolean freeOrOverride = cone.freeBase[u] || guidance.overriddenUnitCost(cone.resKeys[u]).isPresent();
            if (!freeOrOverride && opt == null) continue;
            if (!freeOrOverride && forbidTrips && opt != null && opt.requiresFieldTrip()) continue;
            double ub = Double.POSITIVE_INFINITY;
            if (!freeOrOverride && opt != null && opt.guaranteedQuantity() < Long.MAX_VALUE) {
                if (opt.guaranteedQuantity() <= 0L) continue;
                ub = (double) opt.guaranteedQuantity();
            }
            appendSingleton(colStartBuf, rowIdxBuf, valBuf, ubBuf, row, 1.0, ub);
            colMetas.add(new ColumnMeta(ColumnKind.acquire, u, -1, null, true, -1, null));
        }

        // 4d. AutomatedLine columns (buffered + continuous stream).
        for (int row = 0; row < activeResCount; row++) {
            int u = rowToRes[row];
            if (cone.bannedRes[u]) continue;
            AutomatedLine line = cone.bestLine[u];
            if (line == null) continue;
            if (line.bufferedStock() > 0L) {
                appendSingleton(colStartBuf, rowIdxBuf, valBuf, ubBuf, row, 1.0, (double) line.bufferedStock());
                colMetas.add(new ColumnMeta(ColumnKind.lineBuffered, u, 0, null, true, -1, null));
            }
            if (line.throughputPerMinute() > 0.0) {
                appendSingleton(colStartBuf, rowIdxBuf, valBuf, ubBuf, row, 1.0, Double.POSITIVE_INFINITY);
                colMetas.add(new ColumnMeta(ColumnKind.lineStream, u, 0, null, true, -1, null));
            }
        }

        // 4e. Shared Tag-pool routing columns (z_{p,c}: -1 in resource c, +1 in tag pool row).
        for (TagPoolMeta pool : tagPoolsList) {
            int poolRow = pool.rowIndex();
            for (int candU : pool.candidateReps()) {
                int candRow = resToRow[candU];
                if (candRow < 0) continue;
                colStartBuf.add(rowIdxBuf.size);
                rowIdxBuf.add(candRow);
                valBuf.add(-1.0);
                rowIdxBuf.add(poolRow);
                valBuf.add(1.0);
                ubBuf.add(Double.POSITIVE_INFINITY);
                colMetas.add(new ColumnMeta(ColumnKind.tagRoute, pool.poolIndex(), candU, null, true, -1, pool.tag()));
            }
        }

        // 4f. Surplus columns (-1 on every resource row and Tag-pool row).
        for (int row = 0; row < numRows; row++) {
            appendSingleton(colStartBuf, rowIdxBuf, valBuf, ubBuf, row, -1.0, Double.POSITIVE_INFINITY);
            colMetas.add(new ColumnMeta(ColumnKind.surplus, row, -1, null, true, -1, null));
        }

        colStartBuf.add(rowIdxBuf.size);
        int numCols = colMetas.size();
        ColumnMeta[] colArray = colMetas.toArray(new ColumnMeta[0]);
        TagPoolMeta[] poolArray = tagPoolsList.toArray(new TagPoolMeta[0]);

        RevisedSimplexSolver.SparseLpProblem skeleton = new RevisedSimplexSolver.SparseLpProblem(
            numRows,
            numCols,
            colStartBuf.toArray(),
            rowIdxBuf.toArray(),
            valBuf.toArray(),
            rhs,
            new double[numCols],
            ubBuf.toArray()
        );
        BuiltConeLp built = new BuiltConeLp(
            cone,
            request,
            meta,
            opts,
            skeleton,
            colArray,
            poolArray,
            slotToTagPool,
            catSlotToTagPool,
            resHasPinned,
            machineCoverage,
            unstockedCatCoverage,
            demandScale,
            resToRow,
            rowToRes
        );
        double[] costs = computeCostVector(built, effectiveWeights, irlsState);
        return built.withCosts(costs);
    }

    /**
     * Recomputes only the objective vector {@code c} for an existing {@link BuiltConeLp}, preserving
     * matrix {@code A}, RHS {@code b}, and bounds {@code u} for zero-Phase-I warm starts.
     */
    public static BuiltConeLp recomputeCosts(
        BuiltConeLp built,
        CostWeights effectiveWeights,
        IrlsState irlsState
    ) {
        double[] newCosts = computeCostVector(built, effectiveWeights, irlsState == null ? IrlsState.initial : irlsState);
        return built.withCosts(newCosts);
    }

    private static double[] computeCostVector(
        BuiltConeLp built,
        CostWeights weights,
        IrlsState irls
    ) {
        ConeModel cone = built.cone();
        PlanningRequest request = built.request();
        CostMetadataProvider meta = built.meta();
        FacilitySnapshot fac = request.context().facilities();
        HumanGuidanceView guidance = request.context().guidance();
        InventorySnapshot inv = request.context().inventory();
        PreferenceModifiers.StockReferenceMode stockMode = request.profile().modifiers().stockMode();
        double delta = built.options().irlsDelta();
        long demandScale = built.demandScale();
        boolean isWarmRound = irls.prevResourceDuals() != null;

        ColumnMeta[] cols = built.columns();
        double[] costs = new double[cols.length];
        double[] hpfScratch = new double[3];
        Map<MachineEntry, Optional<MachineEntry>> machOptCache = new HashMap<>(64);
        boolean[] catalyticSccCarriers = computeCatalyticSccCarriers(cone, built.rowToRes());

        for (int j = 0; j < cols.length; j++) {
            ColumnMeta cm = cols[j];
            costs[j] = switch (cm.kind()) {
                case recipe -> computeRecipeCost(
                    j,
                    cm,
                    cone,
                    fac,
                    guidance,
                    weights,
                    meta,
                    irls,
                    built,
                    delta,
                    demandScale,
                    isWarmRound,
                    hpfScratch,
                    machOptCache
                );
                case stock -> {
                    int stockRow = built.rowOfResource(cm.primaryId());
                    yield computeStockCost(
                        cm.primaryId(),
                        cone,
                        inv,
                        guidance,
                        weights,
                        stockMode,
                        irls,
                        demandScale,
                        stockRow >= 0 && built.problem().rhs()[stockRow] > 0.0,
                        catalyticSccCarriers[cm.primaryId()]
                    );
                }
                case acquire -> computeAcquireCost(
                    cm.primaryId(),
                    cone,
                    guidance,
                    weights,
                    irls,
                    delta,
                    demandScale,
                    isWarmRound,
                    catalyticSccCarriers[cm.primaryId()]
                );
                case lineBuffered -> computeLineCost(cm.primaryId(), true, cone, weights, irls, delta, demandScale, isWarmRound);
                case lineStream -> computeLineCost(cm.primaryId(), false, cone, weights, irls, delta, demandScale, isWarmRound);
                case tagRoute -> computeTagRouteCost(cm, cone, guidance);
                case surplus -> computeSurplusCost(cm.primaryId(), built);
            };
        }
        return costs;
    }

    private static double computeRecipeCost(
        int colIdx,
        ColumnMeta cm,
        ConeModel cone,
        FacilitySnapshot fac,
        HumanGuidanceView guidance,
        CostWeights weights,
        CostMetadataProvider meta,
        IrlsState irls,
        BuiltConeLp built,
        double delta,
        long demandScale,
        boolean isWarmRound,
        double[] hpfScratch,
        Map<MachineEntry, Optional<MachineEntry>> machOptCache
    ) {
        int r = cm.primaryId();
        CompiledRecipe rec = cone.recObjects[r];
        MachineEntry chosenM = cm.chosenMachine();
        Optional<MachineEntry> machOpt = chosenM == null
                ? Optional.empty()
                : machOptCache.computeIfAbsent(chosenM, Optional::of);
        boolean autoAvail = fac.automatedRecipe(rec.key()).isPresent();

        // Marginal variable crafting cost per batch (using sub-unit fluid normalization where applicable).
        long refBatches = referenceBatchScale(cone, r);
        StepCosts.craftCostInto(rec, refBatches, machOpt, autoAvail, fac, meta, hpfScratch);
        double varScalar = (weights.humanActiveWeight() * hpfScratch[0]
                + weights.passiveWaitWeight() * hpfScratch[1]) / (double) refBatches;

        // Fixed cognitive friction per step, amortized via IRLS.
        double stepFriction = weights.cognitiveFrictionWeight() * hpfScratch[2] * weights.stepToSeconds();
        double prevRecFlow = isWarmRound
                ? irls.recipeColFlow().getOrDefault(colIdx, 0.0)
                : Math.max(1.0, (double) demandScale / Math.max(1L, primaryOutAmount(cone, r)));
        double amortizedStep = stepFriction / Math.max(delta, prevRecFlow);

        // Fixed machine setup + estimated machine item cost for unowned machines, amortized via IRLS.
        double amortizedMach = 0.0;
        if (!cm.machineOwned() && chosenM != null) {
            double setupCost = StepCosts.provisionMachineScalar(
                chosenM,
                rec.key().systemId(),
                rec.systemTags(),
                1,
                meta,
                weights
            );
            Optional<ComponentStackKey> mKeyOpt = chosenM.contentKey();
            int mLocalRes = mKeyOpt.isPresent() ? cone.localRes(mKeyOpt.get()) : -1;
            double machItemEst = estimateResourceCost(
                mLocalRes,
                cone,
                weights,
                irls,
                setupCost * 1.5 + 30.0
            );
            double totalMachBuild = setupCost + machItemEst;
            double machDenom;
            if (isWarmRound) {
                machDenom = Math.max(delta, irls.machineFlow().getOrDefault(chosenM, 0.0));
            } else {
                // Round 0 coverage boost breaks ties cleanly toward shared multi-recipe machines (e.g. tc09).
                int cov = Math.max(1, built.machineConeCoverage().getOrDefault(chosenM, 1));
                machDenom = Math.max(1.0, (double) cov * Math.min(8.0, (double) demandScale));
            }
            amortizedMach = totalMachBuild / machDenom;
        }

        // Fixed one-time unstocked non-degrading catalyst cost, amortized via IRLS.
        double amortizedCat = 0.0;
        int catU = cm.unstockedCatRes();
        if (catU >= 0) {
            double catEst = estimateResourceCost(catU, cone, weights, irls, 25.0);
            double catDenom = isWarmRound
                    ? Math.max(delta, irls.catalystFlow().getOrDefault(catU, 0.0))
                    : Math.max(1.0, built.unstockedCatConeCoverage().getOrDefault(catU, 1));
            amortizedCat = catEst / catDenom;
        }

        double softMult = guidance.softCostMultiplier(rec.key(), machOpt);
        double total = (varScalar + amortizedStep + amortizedMach + amortizedCat) * softMult;

        // Hard-pin preference: penalize competing non-pinned producers of pinned outputs (keeps all costs > 0).
        if (built.options().enforcePinnedPreference()) {
            if (cone.recPinned[r]) {
                total *= 0.02;
            } else {
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    if (built.resourceHasPinnedProducer()[cone.outRes[oi]]) {
                        total += nonPinnedCompetitorPenalty;
                        break;
                    }
                }
            }
        }

        // Advisory penalties (non-pinned).
        if (!cone.recPinned[r]) {
            if (cone.recAdvisory[r] == RecipeAdvisory.discouraged) {
                total += discouragedPenalty;
            } else if (cone.recAdvisory[r] == RecipeAdvisory.lastResort) {
                total += lastResortPenalty;
            }
        }

        return Math.max(minRecipeCostFloor, total);
    }

    private static double computeStockCost(
        int u,
        ConeModel cone,
        InventorySnapshot inv,
        HumanGuidanceView guidance,
        CostWeights weights,
        PreferenceModifiers.StockReferenceMode stockMode,
        IrlsState irls,
        long demandScale,
        boolean isTargetResource,
        boolean catalyticSccCarrier
    ) {
        ComponentStackKey rk = cone.resKeys[u];
        boolean isProtected = inv.isProtectedFromGenericTag(rk);
        double alphaOpp = stockMode.defaultAlphaOpp();
        if (isProtected) {
            alphaOpp = Math.max(alphaOpp, 0.85);
        }

        double refUnit = 0.0;
        AcquisitionOption opt = cone.acquireOption[u];
        if (!isTargetResource && catalyticSccCarrier) {
            // Preserve non-target catalytic loop carriers in stock so the LP closes long regeneration cycles
            // (e.g. 5-step to 12+ step acid loops) cleanly instead of destroying the working seed.
            return 5_000.0 / StepCosts.unitScale(rk);
        }
        if (opt != null && !cone.freeBase[u]) {
            CostVector acqEst = StepCosts.acquireUnitEstimate(rk, opt, demandScale, false);
            refUnit = weights.scalarize(acqEst) * guidance.resourceSoftMultiplier(rk);
        } else if (irls.prevResourceDuals() != null && u < irls.prevResourceDuals().length) {
            double dual = irls.prevResourceDuals()[u];
            if (Double.isFinite(dual) && dual > 0.0) {
                refUnit = dual;
            }
        }

        if (refUnit <= 0.0) {
            refUnit = isProtected ? 80.0 : (0.15 / StepCosts.unitScale(rk));
        }

        // Keep stock cost strictly below full replacement so existing stock is utilized when worthwhile,
        // while still protecting rare items against cheap alternatives in Tag slots.
        double capFactor = isProtected ? 0.92 : Math.min(0.65, alphaOpp);
        double cost = refUnit * capFactor;
        return Math.max(5e-5 / StepCosts.unitScale(rk), cost);
    }

    private static boolean[] computeCatalyticSccCarriers(ConeModel cone, int[] activeRowToRes) {
        boolean[] carriers = new boolean[cone.nodeCount];
        var scc = cone.graph.sccTopology();
        if (scc == null) {
            return carriers;
        }
        boolean[] hasNonReversibleProd = cone.hasNonReversibleProd();
        for (int i = 0; i < activeRowToRes.length; i++) {
            int u = activeRowToRes[i];
            if (!hasNonReversibleProd[u] || cone.bestLine[u] != null || cone.freeBase[u]) {
                continue;
            }
            AcquisitionOption opt = cone.acquireOption[u];
            if (opt != null && !DefaultAcquisitionOracle.keyNaturalLeaf.equals(opt.translationKey())) {
                continue;
            }
            if (scc.isInNonTrivialScc(cone.resKeys[u])) {
                carriers[u] = true;
            }
        }
        return carriers;
    }

    private static double computeAcquireCost(
        int u,
        ConeModel cone,
        HumanGuidanceView guidance,
        CostWeights weights,
        IrlsState irls,
        double delta,
        long demandScale,
        boolean isWarmRound,
        boolean catalyticSccCarrier
    ) {
        ComponentStackKey rk = cone.resKeys[u];
        double invScale = 1.0 / StepCosts.unitScale(rk);
        if (cone.freeBase[u]) {
            return Math.max(2e-5, weights.scalarize(StepCosts.freeBaseCost) * invScale);
        }
        AcquisitionOption opt = cone.acquireOption[u];
        if (opt == null) {
            return Math.max(2e-5, weights.scalarize(StepCosts.freeBaseCost) * invScale);
        }
        // Separate marginal per-unit cost from fixed per-trip episode cost (amortized via IRLS).
        double activeVar = opt.humanSecondsPerUnit() * invScale;
        double passiveVar = opt.passiveSecondsPerUnit() * invScale;
        double scarcityVar = opt.scarcityPerUnit() * invScale;
        double fixedTrip = opt.fixedTripHumanSeconds();
        double varScalar;
        double fixedTripScalar;
        if (opt.requiresFieldTrip()) {
            varScalar = weights.tripActiveWeight() * activeVar
                    + weights.passiveWaitWeight() * passiveVar
                    + weights.materialScarcityWeight() * (scarcityVar * weights.scarcityToSeconds());
            fixedTripScalar = weights.tripActiveWeight() * fixedTrip
                    + weights.cognitiveFrictionWeight() * (1.5 * weights.stepToSeconds());
        } else {
            varScalar = weights.humanActiveWeight() * activeVar
                    + weights.passiveWaitWeight() * passiveVar
                    + weights.materialScarcityWeight() * (scarcityVar * weights.scarcityToSeconds());
            fixedTripScalar = weights.humanActiveWeight() * fixedTrip
                    + weights.cognitiveFrictionWeight() * (0.5 * weights.stepToSeconds());
        }
        double tripDenom;
        if (isWarmRound) {
            String ep = opt.tripEpisodeId().isEmpty() ? ("res:" + rk.canonicalKey()) : opt.tripEpisodeId();
            tripDenom = Math.max(delta, irls.tripEpisodeFlow().getOrDefault(ep, 0.0));
        } else {
            tripDenom = Math.max(1.0, (double) demandScale * invScale);
        }
        double amortizedTrip = (fixedTripScalar / tripDenom) * invScale;
        double total = (varScalar + amortizedTrip) * guidance.resourceSoftMultiplier(rk);
        if (DefaultAcquisitionOracle.keyNaturalLeaf.equals(opt.translationKey()) && catalyticSccCarrier) {
            // Topology-fallback leaf gather on a non-reversible SCC carrier should not undercut
            // regenerating the catalytic cycle; it remains available for one-time seed bootstrap.
            total += 500.0 * invScale;
        }
        return Math.max(5e-5 * invScale, total);
    }

    private static double computeLineCost(
        int u,
        boolean buffered,
        ConeModel cone,
        CostWeights weights,
        IrlsState irls,
        double delta,
        long demandScale,
        boolean isWarmRound
    ) {
        AutomatedLine line = cone.bestLine[u];
        if (line == null) {
            return 1.0;
        }
        double passivePerUnit = 0.0;
        if (!buffered && line.throughputPerMinute() > 0.0) {
            passivePerUnit = weights.passiveWaitWeight() * (60.0 / line.throughputPerMinute());
        }
        double fixedPull = weights.humanActiveWeight() * line.humanAttentionSecondsPerPull()
                + weights.cognitiveFrictionWeight() * (0.2 * weights.stepToSeconds());
        double lineDenom = isWarmRound
                ? Math.max(delta, irls.lineFlow().getOrDefault(u, 0.0))
                : Math.max(1.0, (double) demandScale);
        double amortizedPull = fixedPull / lineDenom;
        return Math.max(2e-5, passivePerUnit + amortizedPull);
    }

    private static double computeTagRouteCost(ColumnMeta cm, ConeModel cone, HumanGuidanceView guidance) {
        TagKey<?> tag = cm.routeTag();
        if (tag != null) {
            Optional<ComponentStackKey> pref = guidance.preferredTagMember(tag);
            if (pref.isPresent()) {
                ComponentStackKey candKey = cone.resKeys[cm.secondaryId()];
                if (pref.get().equals(candKey)) {
                    return tagRouteBaseCost * 0.1;
                }
                double tagMult = guidance.tagSoftMultiplier(tag);
                if (tagMult < 1.0) {
                    // Add a modest preference margin to steer Tag selection toward soft-preferred member.
                    return tagRouteBaseCost + (1.0 - tagMult) * 1.5;
                }
            }
        }
        return tagRouteBaseCost;
    }

    private static double computeSurplusCost(int row, BuiltConeLp built) {
        int resU = built.resourceOfRow(row);
        if (resU >= 0) {
            return surplusPenaltyBase / StepCosts.unitScale(built.cone().resKeys[resU]);
        }
        return surplusPenaltyBase;
    }

    private static double estimateResourceCost(
        int u,
        ConeModel cone,
        CostWeights weights,
        IrlsState irls,
        double fallback
    ) {
        if (u < 0 || u >= cone.nodeCount) {
            return fallback;
        }
        if (irls.prevResourceDuals() != null && u < irls.prevResourceDuals().length) {
            double d = irls.prevResourceDuals()[u];
            if (Double.isFinite(d) && d > 0.0) {
                return d;
            }
        }
        if (cone.usableStock[u] > 0L) {
            return 0.5;
        }
        AcquisitionOption opt = cone.acquireOption[u];
        if (opt != null) {
            return weights.scalarize(StepCosts.acquireUnitEstimate(cone.resKeys[u], opt, 1L, cone.freeBase[u]));
        }
        return fallback;
    }

    private static long referenceBatchScale(ConeModel cone, int r) {
        int os = cone.outStart[r];
        int oe = cone.outStart[r + 1];
        if (oe <= os) return 1L;
        long maxDiv = 1L;
        for (int oi = os; oi < oe; oi++) {
            long stdUnit = cone.resKeys[cone.outRes[oi]].stackType().quantity();
            if (stdUnit <= 1L) return 1L;
            long perBatch = Math.max(1L, cone.outAmount[oi]);
            if (perBatch < stdUnit) {
                maxDiv = Math.max(maxDiv, stdUnit / perBatch);
            }
        }
        return maxDiv;
    }

    private static boolean isDisplacedByPinnedProducer(
        ConeModel cone,
        int r,
        boolean[] resHasPinned,
        double[] baseRhs
    ) {
        int outS = cone.outStart[r];
        int outE = cone.outStart[r + 1];
        if (outE <= outS) {
            return false;
        }
        if (outE - outS == 1) {
            return resHasPinned[cone.outRes[outS]];
        }
        boolean allPinned = true;
        for (int oi = outS; oi < outE; oi++) {
            int outU = cone.outRes[oi];
            if (baseRhs[outU] > 0.0 && resHasPinned[outU]) {
                return true;
            }
            if (!resHasPinned[outU]) {
                allPinned = false;
            }
        }
        return allPinned;
    }

    private static long primaryOutAmount(ConeModel cone, int r) {
        int os = cone.outStart[r];
        return os < cone.outStart[r + 1] ? Math.max(1L, cone.outAmount[os]) : 1L;
    }

    private static int[] filterSlotRepsForPool(
        ConeModel cone,
        int pos,
        int cs,
        int ce,
        long[] effectiveStock,
        InventorySnapshot inv,
        PreferenceModifiers.StockReferenceMode stockMode
    ) {
        int len = ce - cs;
        TagKey<?> tag = cone.inTag[pos];
        boolean checkProtected = tag != null && stockMode.blockProtectedGenericTag();
        int[] raw = new int[len];
        int[] nonProtected = checkProtected ? new int[len] : null;
        int npLen = 0;
        for (int i = 0; i < len; i++) {
            int rep = cone.lpClassRep[cs + i];
            raw[i] = rep;
            if (nonProtected != null) {
                boolean blocked = effectiveStock[rep] > 0L
                        && PassBInventoryModel.isForbiddenForGenericTag(cone.resKeys[rep], inv, stockMode);
                if (!blocked) {
                    nonProtected[npLen++] = rep;
                }
            }
        }
        int[] chosen = (nonProtected != null && npLen > 0) ? Arrays.copyOf(nonProtected, npLen) : raw;
        Arrays.sort(chosen);
        return chosen;
    }

    private static int registerTagPool(
        @Nullable TagKey<?> tag,
        int[] sortedReps,
        int nodeCount,
        Map<TagPoolKey, Integer> poolByKey,
        List<TagPoolMeta> tagPoolsList
    ) {
        TagPoolKey key = new TagPoolKey(tag, sortedReps);
        Integer existing = poolByKey.get(key);
        if (existing != null) {
            return existing;
        }
        int idx = tagPoolsList.size();
        poolByKey.put(key, idx);
        tagPoolsList.add(new TagPoolMeta(idx, nodeCount + idx, tag, sortedReps));
        return idx;
    }

    private static boolean isOwnedOrFreeMachineCached(
        ConeModel cone,
        int r,
        FacilitySnapshot fac,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps,
        byte[] recOwnedState
    ) {
        byte state = recOwnedState[r];
        if (state != 0) {
            return state == 2;
        }
        boolean owned = isOwnedOrFreeMachine(cone, r, fac, ownedMachines, ownedCaps);
        recOwnedState[r] = owned ? (byte) 2 : (byte) 1;
        return owned;
    }

    private static boolean isOwnedOrFreeMachine(
        ConeModel cone,
        int r,
        FacilitySnapshot fac,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        MachineCapabilityId cap = cone.recCapability[r];
        if (cap != null && ownedCaps.contains(cap)) {
            return true;
        }
        List<MachineEntry> compat = cone.recCompatMachines[r];
        for (int i = 0, len = compat.size(); i < len; i++) {
            MachineEntry m = compat.get(i);
            if ((m instanceof WorldInteractionMachineEntry special && !special.requiresProvisioning())
                    || ownedMachines.contains(m)
                    || fac.ownsMachineFor(m)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable MachineEntry pickOwnedMachine(
        ConeModel cone,
        int r,
        FacilitySnapshot fac,
        Set<MachineEntry> ownedMachines,
        Set<MachineCapabilityId> ownedCaps
    ) {
        List<MachineEntry> compat = cone.recCompatMachines[r];
        for (int i = 0, len = compat.size(); i < len; i++) {
            MachineEntry m = compat.get(i);
            if ((m instanceof WorldInteractionMachineEntry special && !special.requiresProvisioning())
                    || ownedMachines.contains(m)
                    || fac.ownsMachineFor(m)) {
                return m;
            }
        }
        MachineCapabilityId cap = cone.recCapability[r];
        if (cap != null && ownedCaps.contains(cap)) {
            List<OwnedMachineGroup> ownedGroups = fac.ownedMachines();
            for (int i = 0, len = ownedGroups.size(); i < len; i++) {
                OwnedMachineGroup g = ownedGroups.get(i);
                if (g.count() > 0 && g.capability().equals(cap)) {
                    return g.machine();
                }
            }
            return compat.isEmpty() ? null : compat.get(0);
        }
        return null;
    }

    private static void appendSingleton(
        IntBuf colStart,
        IntBuf rowIdx,
        DoubleBuf vals,
        DoubleBuf ubs,
        int row,
        double val,
        double ub
    ) {
        colStart.add(rowIdx.size);
        rowIdx.add(row);
        vals.add(val);
        ubs.add(ub);
    }

    private static void appendColumn(
        IntBuf colStart,
        IntBuf rowIdx,
        DoubleBuf vals,
        DoubleBuf ubs,
        int[] rows,
        double[] values,
        int count,
        double ub
    ) {
        colStart.add(rowIdx.size);
        for (int i = 0; i < count; i++) {
            rowIdx.add(rows[i]);
            vals.add(values[i]);
        }
        ubs.add(ub);
    }

    private static final class TagPoolKey {
        private final @Nullable TagKey<?> tag;
        private final int[] reps;
        private final int hash;

        TagPoolKey(@Nullable TagKey<?> tag, int[] reps) {
            this.tag = tag;
            this.reps = reps.clone();
            this.hash = 31 * Objects.hashCode(tag) + Arrays.hashCode(this.reps);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof TagPoolKey other)) return false;
            return Objects.equals(tag, other.tag) && Arrays.equals(reps, other.reps);
        }
    }

    private static final class IntBuf {
        private int[] data;
        int size;

        IntBuf(int initialCap) {
            this.data = new int[Math.max(16, initialCap)];
        }

        void add(int v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = v;
        }

        int[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }

    private static int[] pruneUnreachableSubConeRecipes(
        ConeModel cone,
        int[] rawSubRecs,
        boolean[] rowNeeded,
        double[] baseRhs,
        long[] effectiveStock,
        boolean ignoreStock,
        boolean forbidTrips,
        HumanGuidanceView guidance,
        boolean[] blockedCat,
        boolean hasBlockedCat
    ) {
        int nSub = rawSubRecs.length;
        if (nSub == 0) {
            return rawSubRecs;
        }
        int nodeCount = cone.nodeCount;
        boolean[] fwdReach = new boolean[nodeCount];
        int[] q = new int[nodeCount];
        int qHead = 0;
        int qTail = 0;
        for (int u = 0; u < nodeCount; u++) {
            if (!rowNeeded[u] || cone.bannedRes[u]) {
                continue;
            }
            boolean seeded = (!ignoreStock && effectiveStock[u] > 0L)
                    || cone.bestLine[u] != null
                    || cone.freeBase[u]
                    || guidance.overriddenUnitCost(cone.resKeys[u]).isPresent();
            if (!seeded) {
                AcquisitionOption opt = cone.acquireOption[u];
                if (opt != null && opt.guaranteedQuantity() > 0L && !(forbidTrips && opt.requiresFieldTrip())) {
                    seeded = true;
                }
            }
            if (seeded) {
                fwdReach[u] = true;
                q[qTail++] = u;
            }
        }

        int totalSlots = 0;
        for (int i = 0; i < nSub; i++) {
            int r = rawSubRecs[i];
            totalSlots += cone.inStart[r + 1] - cone.inStart[r];
            for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                if (cone.catDurCost[cpos] > 0 && cone.catMaxDur[cpos] > 0) {
                    totalSlots++;
                }
            }
        }

        int[] unmet = new int[nSub];
        boolean[] recReach = new boolean[nSub];
        int[] slotToRec = new int[Math.max(1, totalSlots)];
        boolean[] slotSat = new boolean[Math.max(1, totalSlots)];
        @Nullable
        IntBuf[] resToSlots = new IntBuf[nodeCount];
        int slotCur = 0;

        for (int i = 0; i < nSub; i++) {
            int r = rawSubRecs[i];
            boolean catBlocked = false;
            if (hasBlockedCat) {
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    int cs = cone.catCandStart[cpos];
                    int ce = cone.catCandStart[cpos + 1];
                    boolean anyOk = false;
                    for (int c = cs; c < ce; c++) {
                        if (!blockedCat[cone.catCandRes[c]]) {
                            anyOk = true;
                            break;
                        }
                    }
                    if (!anyOk) {
                        catBlocked = true;
                        break;
                    }
                }
            }
            if (catBlocked) {
                unmet[i] = -1;
                continue;
            }
            int needSlots = 0;
            boolean emptySlot = false;
            for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                int cs = cone.lpInClassStart[pos];
                int ce = cone.lpInClassStart[pos + 1];
                if (ce <= cs) {
                    emptySlot = true;
                    break;
                }
                boolean alreadySat = false;
                for (int c = cs; c < ce; c++) {
                    if (fwdReach[cone.lpClassRep[c]]) {
                        alreadySat = true;
                        break;
                    }
                }
                if (!alreadySat) {
                    int sid = slotCur++;
                    slotToRec[sid] = i;
                    needSlots++;
                    for (int c = cs; c < ce; c++) {
                        int cu = cone.lpClassRep[c];
                        IntBuf list = resToSlots[cu];
                        if (list == null) {
                            list = new IntBuf(4);
                            resToSlots[cu] = list;
                        }
                        list.add(sid);
                    }
                }
            }
            if (!emptySlot) {
                for (int cpos = cone.catStart[r]; cpos < cone.catStart[r + 1]; cpos++) {
                    if (cone.catDurCost[cpos] <= 0 || cone.catMaxDur[cpos] <= 0) {
                        continue;
                    }
                    int cs = cone.catCandStart[cpos];
                    int ce = cone.catCandStart[cpos + 1];
                    boolean alreadySat = false;
                    boolean anyValid = false;
                    for (int c = cs; c < ce; c++) {
                        int cu = cone.catCandRes[c];
                        if (hasBlockedCat && blockedCat[cu]) {
                            continue;
                        }
                        anyValid = true;
                        if (fwdReach[cu]) {
                            alreadySat = true;
                            break;
                        }
                    }
                    if (!anyValid) {
                        emptySlot = true;
                        break;
                    }
                    if (!alreadySat) {
                        int sid = slotCur++;
                        slotToRec[sid] = i;
                        needSlots++;
                        for (int c = cs; c < ce; c++) {
                            int cu = cone.catCandRes[c];
                            if (hasBlockedCat && blockedCat[cu]) {
                                continue;
                            }
                            IntBuf list = resToSlots[cu];
                            if (list == null) {
                                list = new IntBuf(4);
                                resToSlots[cu] = list;
                            }
                            list.add(sid);
                        }
                    }
                }
            }
            if (emptySlot) {
                unmet[i] = -1;
                continue;
            }
            unmet[i] = needSlots;
            if (needSlots == 0) {
                recReach[i] = true;
                for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                    int ou = cone.outRes[oi];
                    if (!cone.bannedRes[ou] && !fwdReach[ou]) {
                        fwdReach[ou] = true;
                        q[qTail++] = ou;
                    }
                }
            }
        }

        while (qHead < qTail) {
            int u = q[qHead++];
            IntBuf slots = resToSlots[u];
            if (slots == null) {
                continue;
            }
            for (int si = 0; si < slots.size; si++) {
                int sid = slots.data[si];
                if (slotSat[sid]) {
                    continue;
                }
                slotSat[sid] = true;
                int ri = slotToRec[sid];
                if (unmet[ri] > 0 && --unmet[ri] == 0) {
                    recReach[ri] = true;
                    int r = rawSubRecs[ri];
                    for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                        int ou = cone.outRes[oi];
                        if (!cone.bannedRes[ou] && !fwdReach[ou]) {
                            fwdReach[ou] = true;
                            q[qTail++] = ou;
                        }
                    }
                }
            }
        }

        boolean anyDemandReachable = false;
        for (int u = 0; u < nodeCount; u++) {
            if (baseRhs[u] > 0.0 && fwdReach[u]) {
                anyDemandReachable = true;
                break;
            }
        }
        if (!anyDemandReachable) {
            return new int[0];
        }
        int keep = 0;
        for (int i = 0; i < nSub; i++) {
            if (recReach[i]) {
                keep++;
            }
        }
        if (keep == nSub) {
            return rawSubRecs;
        }
        int[] pruned = new int[keep];
        int w = 0;
        for (int i = 0; i < nSub; i++) {
            if (recReach[i]) {
                pruned[w++] = rawSubRecs[i];
            }
        }
        return pruned;
    }

    private static final class DoubleBuf {
        private double[] data;
        int size;

        DoubleBuf(int initialCap) {
            this.data = new double[Math.max(16, initialCap)];
        }

        void add(double v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = v;
        }

        double[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
