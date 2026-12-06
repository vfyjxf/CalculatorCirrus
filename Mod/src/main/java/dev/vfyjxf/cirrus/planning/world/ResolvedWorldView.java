package dev.vfyjxf.cirrus.planning.world;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot;
import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot.WorldResourceHint;
import dev.vfyjxf.cirrus.api.planning.context.WorldSourceProvenance;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.PlanningExtensionRegistry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.QuarantinedEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.QuarantineBucket;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.UnbootstrappableReason;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelDemandSpec;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ContainerChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.SeedChannel;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Single immutable read-only truth snapshot for a planning request, composed from Layer 1
 * {@link PurifiedRecipeGraph} + Layer 2 {@link WorldPlanningProfile} + {@link PlanningInventoryView}
 * + {@link StrategyConfig}.
 *
 * <p>All downstream stages (Stage 1 flow solve, Stage 2 facility provisioning, Stage 3 deterministic
 * scheduling) read exclusively from this snapshot, eliminating multi-worldview inconsistencies.
 */
public final class ResolvedWorldView {

    private static final double costPropagationRatio = 0.995;
    private static final int[] emptyIntArray = new int[0];

    public enum ResourceCategory {
        baseSource,
        inStock,
        craftable,
        unreachable
    }

    public record ResourceStatus(
        int resourceId,
        ComponentStackKey key,
        ResourceCategory category,
        boolean baseSource,
        boolean explicitlyPromotedBase,
        long stockAmount,
        boolean craftable,
        boolean candidateBaseGenerator,
        double estimatedUnitCost,
        @Nullable WorldSourceProvenance worldProvenance
    ) {
        public ResourceStatus(
            int resourceId,
            ComponentStackKey key,
            ResourceCategory category,
            boolean baseSource,
            boolean explicitlyPromotedBase,
            long stockAmount,
            boolean craftable,
            boolean candidateBaseGenerator,
            double estimatedUnitCost
        ) {
            this(
                resourceId,
                key,
                category,
                baseSource,
                explicitlyPromotedBase,
                stockAmount,
                craftable,
                candidateBaseGenerator,
                estimatedUnitCost,
                null
            );
        }

        public boolean isWorldObtainableFallback() {
            return worldProvenance != null
                    && worldProvenance != WorldSourceProvenance.naturalResource;
        }
    }

    public record ResolvedBranch(
        RecipeBranch branch,
        List<ReusableChannel> requiredChannels,
        boolean allChannelsUsable,
        boolean allChannelsOwned,
        boolean pinned,
        boolean preferredSystem
    ) {}

    public record StockAnchoredVariantEdge(
        int stockedSourceResourceId,
        int targetResourceId,
        long amount,
        List<ConsumedInputSlot> modifierInputs,
        List<RecipeBranch> branches
    ) {}

    private final PurifiedRecipeGraph graph;
    private final WorldPlanningProfile profile;
    private final PlanningInventoryView inventory;
    private final StrategyConfig strategy;
    private final WorldKnowledgeSnapshot worldKnowledge;
    private final ResourceStatus[] resourceStatuses;
    private final Map<ChannelKey, ReusableChannel> channelsByKey;
    private final Map<ChannelKey, ChannelStatus> channelStatuses;
    private final List<List<ResolvedBranch>> resolvedMainBranches;
    private final List<PackingEdge> activeStockUnpackEdges;
    private final Int2ObjectOpenHashMap<List<PackingEdge>> activeStockUnpackByOutput;
    private final List<RawRecipe> activeStockWakeupRecipes;
    private final Int2ObjectOpenHashMap<List<RawRecipe>> activeStockWakeupByOutput;
    private final List<RawRecipe> activeOptInExoticRecipes;
    private final Int2ObjectOpenHashMap<List<RawRecipe>> activeOptInExoticByOutput;
    private final @Nullable CompiledRecipeKey[] acyclicWitnessRecipeKeys;
    private final int[][] acyclicWitnessInputs;

    @SuppressWarnings("PMD.ArrayIsStoredDirectly")
    private ResolvedWorldView(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory,
        StrategyConfig strategy,
        WorldKnowledgeSnapshot worldKnowledge,
        ResourceStatus[] resourceStatuses,
        Map<ChannelKey, ReusableChannel> channelsByKey,
        Map<ChannelKey, ChannelStatus> channelStatuses,
        List<List<ResolvedBranch>> resolvedMainBranches,
        List<PackingEdge> activeStockUnpackEdges,
        Int2ObjectOpenHashMap<List<PackingEdge>> activeStockUnpackByOutput,
        List<RawRecipe> activeStockWakeupRecipes,
        Int2ObjectOpenHashMap<List<RawRecipe>> activeStockWakeupByOutput,
        List<RawRecipe> activeOptInExoticRecipes,
        Int2ObjectOpenHashMap<List<RawRecipe>> activeOptInExoticByOutput,
        @Nullable CompiledRecipeKey[] acyclicWitnessRecipeKeys,
        int[][] acyclicWitnessInputs
    ) {
        this.graph = graph;
        this.profile = profile;
        this.inventory = inventory;
        this.strategy = strategy;
        this.worldKnowledge = worldKnowledge;
        this.resourceStatuses = resourceStatuses;
        this.channelsByKey = Collections.unmodifiableMap(channelsByKey);
        this.channelStatuses = Collections.unmodifiableMap(channelStatuses);
        this.resolvedMainBranches = Collections.unmodifiableList(resolvedMainBranches);
        this.activeStockUnpackEdges = Collections.unmodifiableList(activeStockUnpackEdges);
        this.activeStockUnpackByOutput = activeStockUnpackByOutput;
        this.activeStockWakeupRecipes = Collections.unmodifiableList(activeStockWakeupRecipes);
        this.activeStockWakeupByOutput = activeStockWakeupByOutput;
        this.activeOptInExoticRecipes = Collections.unmodifiableList(activeOptInExoticRecipes);
        this.activeOptInExoticByOutput = activeOptInExoticByOutput;
        this.acyclicWitnessRecipeKeys = acyclicWitnessRecipeKeys;
        this.acyclicWitnessInputs = acyclicWitnessInputs;
    }

    public static ResolvedWorldView resolve(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory
    ) {
        return resolve(graph, profile, inventory, profile.strategy());
    }

    public static ResolvedWorldView resolve(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory,
        StrategyConfig strategy
    ) {
        return resolve(
            graph,
            profile,
            inventory,
            strategy,
            PlanningExtensionRegistry.instance().mergedWorldKnowledge()
        );
    }

    public static ResolvedWorldView resolve(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory,
        StrategyConfig strategy,
        WorldKnowledgeSnapshot worldKnowledge
    ) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(worldKnowledge, "worldKnowledge");

        int resCount = graph.resourceCount();
        List<LogicalRecipe> mainRecipes = graph.mainRecipes();
        int mainCount = mainRecipes.size();

        // 1. Collect and intern all ReusableChannels (dense int IDs 0..C-1) across active branches and overlays.
        ChannelInterner channelInterner = new ChannelInterner();
        List<List<BranchChannels>> mainBranchChannels = new ArrayList<>(mainCount);

        for (LogicalRecipe lr : mainRecipes) {
            List<BranchChannels> branchList = new ArrayList<>(lr.branches().size());
            for (RecipeBranch br : lr.branches()) {
                if (isBranchBanned(br, profile)) {
                    continue;
                }
                int[] chIds = extractBranchChannelIds(graph, br, channelInterner);
                branchList.add(new BranchChannels(br, chIds));
            }
            mainBranchChannels.add(branchList);
        }

        // Pre-extract variant star edges and their channel IDs once (avoiding inner-loop extraction).
        List<VariantStarMeta> variantStarMetas = new ArrayList<>();
        for (VariantFamily vf : graph.variantFamilies()) {
            for (VariantStarEdge edge : vf.starEdgesByTarget().values()) {
                List<int[]> branchChIds = new ArrayList<>(edge.branches().size());
                for (RecipeBranch br : edge.branches()) {
                    if (!isBranchBanned(br, profile)) {
                        branchChIds.add(extractBranchChannelIds(graph, br, channelInterner));
                    }
                }
                if (!branchChIds.isEmpty()) {
                    variantStarMetas.add(new VariantStarMeta(edge, branchChIds.toArray(new int[0][])));
                }
            }
        }

        // 2. Activate stock-anchored overlays (R4 inward packing unpack + R5/P7 stock wakeup + R7 opt-in exotic).
        List<PackingEdge> activeUnpackEdges = new ArrayList<>();
        Int2ObjectOpenHashMap<List<PackingEdge>> activeUnpackByOut = new Int2ObjectOpenHashMap<>();
        IntOpenHashSet stockedResIds = new IntOpenHashSet();
        long[] stockByRes = new long[resCount];
        for (int rid = 0; rid < resCount; rid++) {
            long amt = inventory.exactAmount(graph.resourceOf(rid));
            stockByRes[rid] = amt;
            if (amt > 0L) {
                stockedResIds.add(rid);
            }
        }

        // Multi-hop stock-anchored unpacking from stocked items (e.g. 3x cobble -> 2x -> 1x -> cobble).
        IntOpenHashSet stockUnpackVisited = new IntOpenHashSet(stockedResIds);
        ArrayDeque<Integer> unpackQueue = new ArrayDeque<>();
        var stockIt = stockedResIds.iterator();
        while (stockIt.hasNext()) {
            unpackQueue.add(stockIt.nextInt());
        }
        while (!unpackQueue.isEmpty()) {
            int cur = unpackQueue.poll();
            for (PackingEdge edge : graph.packingStockUnpackFrom(cur)) {
                if (isRecipeBanned(edge.recipe(), profile)) {
                    continue;
                }
                activeUnpackEdges.add(edge);
                activeUnpackByOut.computeIfAbsent(edge.toResourceId(), k -> new ArrayList<>(2)).add(edge);
                if (stockUnpackVisited.add(edge.toResourceId())) {
                    unpackQueue.add(edge.toResourceId());
                }
            }
        }

        List<RawRecipe> activeWakeup = new ArrayList<>();
        List<int[]> activeWakeupChannelIds = new ArrayList<>();
        Int2ObjectOpenHashMap<List<RawRecipe>> activeWakeupByOut = new Int2ObjectOpenHashMap<>();
        if (strategy.allowStockWakeupOverlays() && !stockedResIds.isEmpty()) {
            IntOpenHashSet addedWakeupIds = new IntOpenHashSet();
            var wIt = stockedResIds.iterator();
            while (wIt.hasNext()) {
                int rid = wIt.nextInt();
                for (RawRecipe rec : graph.stockWakeupByInput(rid)) {
                    if (isRecipeBanned(rec, profile) || !addedWakeupIds.add(rec.id())) {
                        continue;
                    }
                    activeWakeup.add(rec);
                    for (OutputSlot out : rec.outputs()) {
                        if (!out.carrierReturnByproduct()) {
                            activeWakeupByOut.computeIfAbsent(out.resourceId(), k -> new ArrayList<>(2)).add(rec);
                        }
                    }
                    activeWakeupChannelIds.add(extractLayer0ChannelIds(graph, rec, channelInterner));
                }
            }
        }

        List<RawRecipe> activeExotic = new ArrayList<>();
        List<int[]> activeExoticChannelIds = new ArrayList<>();
        Int2ObjectOpenHashMap<List<RawRecipe>> activeExoticByOut = new Int2ObjectOpenHashMap<>();
        for (QuarantinedEntry qe : graph.quarantined(QuarantineBucket.exoticOptIn)) {
            RawRecipe rec = qe.recipe();
            if (isRecipeBanned(rec, profile)) {
                continue;
            }
            if (strategy.allowExoticTransmutation()
                    || profile.optInExoticSystems().contains(rec.systemId())
                    || profile.pinnedRecipes().contains(rec.key())) {
                activeExotic.add(rec);
                for (OutputSlot out : rec.outputs()) {
                    if (!out.carrierReturnByproduct()) {
                        activeExoticByOut.computeIfAbsent(out.resourceId(), k -> new ArrayList<>(2)).add(rec);
                    }
                }
                activeExoticChannelIds.add(extractLayer0ChannelIds(graph, rec, channelInterner));
            }
        }

        int channelCount = channelInterner.size();

        // 3. Determine base sources: promoted in profile, container->fluid equivalents, OR natural 0-producer leaves.
        WorldResourceHint[] hintByRes = new WorldResourceHint[resCount];
        boolean[] declaredInWorldFacility = new boolean[resCount];
        WorldSourceProvenance[] provenanceByRes = new WorldSourceProvenance[resCount];
        Map<String, Integer> lazyBareIndex = null;

        if (!worldKnowledge.isEmpty()) {
            for (Map.Entry<ComponentStackKey, WorldResourceHint> e : worldKnowledge.worldResources().entrySet()) {
                int rid = graph.resourceIdOf(e.getKey());
                if (rid < 0 && !e.getKey().hasComponents() && e.getKey().location() != null) {
                    if (lazyBareIndex == null) {
                        lazyBareIndex = buildBareTypeLocationIndex(graph);
                    }
                    Integer fallbackRid = lazyBareIndex.get(bareTypeLocationKey(e.getKey()));
                    rid = fallbackRid != null ? fallbackRid : -1;
                }
                if (rid >= 0) {
                    hintByRes[rid] = e.getValue();
                }
            }
            for (ComponentStackKey facKey : worldKnowledge.inWorldFacilities()) {
                int rid = graph.resourceIdOf(facKey);
                if (rid < 0 && !facKey.hasComponents() && facKey.location() != null) {
                    if (lazyBareIndex == null) {
                        lazyBareIndex = buildBareTypeLocationIndex(graph);
                    }
                    Integer fallbackRid = lazyBareIndex.get(bareTypeLocationKey(facKey));
                    rid = fallbackRid != null ? fallbackRid : -1;
                }
                if (rid >= 0) {
                    declaredInWorldFacility[rid] = true;
                }
            }
        }

        boolean hasExplicitBaseBoundary = !profile.promotedBaseSources().isEmpty();
        boolean[] unsatisfiedPredicateProd = computeUnsatisfiedPredicateProducers(graph);
        boolean[] baseSource = new boolean[resCount];
        boolean[] explicitlyPromotedBase = new boolean[resCount];
        for (int rid = 0; rid < resCount; rid++) {
            ComponentStackKey key = graph.resourceOf(rid);
            if (profile.promotedBaseSources().contains(key)) {
                baseSource[rid] = true;
                explicitlyPromotedBase[rid] = true;
                if (hintByRes[rid] != null) {
                    provenanceByRes[rid] = hintByRes[rid].provenance();
                }
                continue;
            }
            if (profile.demotedBaseSources().contains(key)) {
                continue;
            }
            boolean hasMainProd = hasActiveMainProducer(rid, graph, mainBranchChannels);
            boolean hasVariantStarProd = hasVariantStarProducer(rid, graph);
            boolean hasTerminalProd = !graph.terminalUpgradesForTarget(rid).isEmpty();
            boolean hasExoticProd = activeExoticByOut.containsKey(rid);
            if (!hasMainProd
                    && !hasVariantStarProd
                    && !hasTerminalProd
                    && !hasExoticProd
                    && !unsatisfiedPredicateProd[rid]) {
                baseSource[rid] = true;
                if (hintByRes[rid] != null) {
                    provenanceByRes[rid] = hintByRes[rid].provenance();
                }
            }
        }

        // Link promoted/stocked fluid container items (e.g. water_bucket -> minecraft:water fluid)
        // using declared containerFluidEquivalents so bulk fluid recipes never deadlock behind bucket promotion.
        if (!worldKnowledge.containerFluidEquivalents().isEmpty()) {
            for (Map.Entry<ComponentStackKey, ComponentStackKey> e : worldKnowledge.containerFluidEquivalents().entrySet()) {
                int containerRid = resolveHintResourceId(graph, e.getKey(), lazyBareIndex);
                if (containerRid < 0 && !e.getKey().hasComponents() && e.getKey().location() != null) {
                    if (lazyBareIndex == null) {
                        lazyBareIndex = buildBareTypeLocationIndex(graph);
                    }
                    containerRid = resolveHintResourceId(graph, e.getKey(), lazyBareIndex);
                }
                if (containerRid < 0 || (!explicitlyPromotedBase[containerRid] && stockByRes[containerRid] <= 0L)) {
                    continue;
                }
                int fluidRid = resolveHintResourceId(graph, e.getValue(), lazyBareIndex);
                if (fluidRid < 0 && !e.getValue().hasComponents() && e.getValue().location() != null) {
                    if (lazyBareIndex == null) {
                        lazyBareIndex = buildBareTypeLocationIndex(graph);
                    }
                    fluidRid = resolveHintResourceId(graph, e.getValue(), lazyBareIndex);
                }
                if (fluidRid >= 0 && !profile.demotedBaseSources().contains(graph.resourceOf(fluidRid))) {
                    baseSource[fluidRid] = true;
                    explicitlyPromotedBase[fluidRid] = true;
                    provenanceByRes[fluidRid] = WorldSourceProvenance.naturalResource;
                }
            }
        }

        // 4. Tier 0 channel ownership classification using dense channel IDs.
        boolean[] channelUnlocked = new boolean[channelCount];
        boolean[] channelOwned = new boolean[channelCount];
        boolean[] channelWorldConstructible = new boolean[channelCount];
        Owned[] ownedByChannelId = new Owned[channelCount];
        int[] channelTier = new int[channelCount];
        double[] channelSetupCost = new double[channelCount];
        ComponentStackKey[] channelBestItem = new ComponentStackKey[channelCount];
        int[][] channelPrereqIds = new int[channelCount][];
        Arrays.fill(channelPrereqIds, emptyIntArray);

        for (int cid = 0; cid < channelCount; cid++) {
            Owned owned = checkChannelOwned(channelInterner.channelOf(cid), profile, inventory);
            if (owned != null) {
                channelUnlocked[cid] = true;
                channelOwned[cid] = true;
                ownedByChannelId[cid] = owned;
            }
        }

        // 5. Build Slot-Pool interned consumer graph & channel->recipe trigger indices.
        //    Interning multi-candidate tag slots collapses O(|tag| * |recipes|) notifications into O(|recipes|).
        PropagationIndex propIndex = PropagationIndex.build(
            resCount,
            channelCount,
            mainRecipes,
            mainBranchChannels,
            variantStarMetas
        );

        // 6. Forward Stratified Channel Unlock Frontier with incremental channel-wave triggers.
        boolean[] reachable = new boolean[resCount];
        boolean[] craftable = new boolean[resCount];
        double[] estCost = new double[resCount];
        double[] notifiedCost = new double[resCount];
        Arrays.fill(estCost, Double.POSITIVE_INFINITY);
        Arrays.fill(notifiedCost, Double.POSITIVE_INFINITY);
        int[][] resPrereqIds = new int[resCount][];
        Arrays.fill(resPrereqIds, emptyIntArray);
        @Nullable
        CompiledRecipeKey[] witnessRecipeKeys = new CompiledRecipeKey[resCount];
        int[][] witnessInputs = new int[resCount][];
        Arrays.fill(witnessInputs, emptyIntArray);

        int[] matQueue = new int[Math.max(16, resCount)];
        boolean[] inQueue = new boolean[resCount];
        int qHead = 0;
        int qTail = 0;

        for (int rid = 0; rid < resCount; rid++) {
            if (baseSource[rid] || stockByRes[rid] > 0L) {
                reachable[rid] = true;
                if (stockByRes[rid] > 0L) {
                    estCost[rid] = 0.0;
                } else if (explicitlyPromotedBase[rid] || !hasExplicitBaseBoundary) {
                    WorldResourceHint hint = hintByRes[rid];
                    estCost[rid] = hint != null
                            && hint.provenance() == WorldSourceProvenance.naturalResource
                            && hint.suggestedUnitCost() < 1.0
                                    ? hint.suggestedUnitCost()
                                    : 1.0;
                } else {
                    estCost[rid] = calibratedUnpromotedLeafCost(graph.resourceOf(rid), hintByRes[rid], strategy);
                }
                resPrereqIds[rid] = emptyIntArray;
                inQueue[rid] = true;
                matQueue[qTail++] = rid;
                if (qTail == matQueue.length) {
                    qTail = 0;
                }
            }
        }
        // Stock-anchored unpacking makes unpacked items reachable from stock at Tier 0!
        for (PackingEdge pe : activeUnpackEdges) {
            int to = pe.toResourceId();
            if (!reachable[to]) {
                reachable[to] = true;
                craftable[to] = true;
                estCost[to] = 0.5;
                resPrereqIds[to] = emptyIntArray;
                witnessRecipeKeys[to] = pe.recipe().key();
                witnessInputs[to] = new int[]{pe.fromResourceId()};
                if (!inQueue[to]) {
                    inQueue[to] = true;
                    matQueue[qTail++] = to;
                    if (qTail == matQueue.length) {
                        qTail = 0;
                    }
                }
            }
        }

        // Per-recipe cached best unlocked branch state.
        int[] bestBranchIdx = new int[mainCount];
        double[] bestBranchSetup = new double[mainCount];
        int[][] bestBranchPrereqs = new int[mainCount][];
        Arrays.fill(bestBranchIdx, -1);
        Arrays.fill(bestBranchSetup, Double.POSITIVE_INFINITY);
        Arrays.fill(bestBranchPrereqs, emptyIntArray);

        for (int lid = 0; lid < mainCount; lid++) {
            refreshBestBranch(
                lid,
                mainBranchChannels.get(lid),
                channelUnlocked,
                channelOwned,
                channelSetupCost,
                channelPrereqIds,
                bestBranchIdx,
                bestBranchSetup,
                bestBranchPrereqs
            );
        }

        boolean[] variantEdgeUnlocked = new boolean[variantStarMetas.size()];
        for (int ei = 0; ei < variantStarMetas.size(); ei++) {
            variantEdgeUnlocked[ei] = isAnyBranchUnlocked(variantStarMetas.get(ei).branchChannelIds, channelUnlocked);
        }

        // Pre-resolve candidate resource IDs for every channel to avoid repeated HashMap lookups per tier wave.
        int[][] channelCandExactIds = new int[channelCount][];
        int[][] channelCandBareIds = new int[channelCount][];
        for (int cid = 0; cid < channelCount; cid++) {
            List<ComponentStackKey> cands = channelInterner.channelOf(cid).candidateItems();
            int[] exactIds = new int[cands.size()];
            int[] bareIds = new int[cands.size()];
            for (int i = 0; i < cands.size(); i++) {
                ComponentStackKey k = cands.get(i);
                exactIds[i] = graph.resourceIdOf(k);
                bareIds[i] = k.hasComponents() ? graph.resourceIdOf(k.withoutComponents()) : -1;
            }
            channelCandExactIds[cid] = exactIds;
            channelCandBareIds[cid] = bareIds;
        }

        // Track remaining locked channels compactly so each tier wave only scans locked channels.
        IntArrayList lockedChannels = new IntArrayList(channelCount);
        for (int cid = 0; cid < channelCount; cid++) {
            if (!channelUnlocked[cid]) {
                lockedChannels.add(cid);
            }
        }

        PropagatorState propState = new PropagatorState(
            mainRecipes,
            mainBranchChannels,
            variantStarMetas,
            propIndex,
            channelUnlocked,
            bestBranchIdx,
            bestBranchSetup,
            bestBranchPrereqs,
            variantEdgeUnlocked,
            reachable,
            craftable,
            estCost,
            notifiedCost,
            resPrereqIds,
            witnessRecipeKeys,
            witnessInputs,
            matQueue,
            inQueue,
            qHead,
            qTail
        );

        int[] recipeStamp = new int[mainCount];
        int[] variantStamp = new int[variantStarMetas.size()];
        int waveStamp = 0;
        IntArrayList newlyUnlocked = new IntArrayList(64);
        int currentTier = 0;
        boolean knowledgeApplied = false;

        while (true) {
            // 6a. Trigger zero-consumption generators whose channels are unlocked.
            for (int lid : graph.zeroConsumptionGeneratorIds()) {
                int bIdx = bestBranchIdx[lid];
                if (bIdx < 0) {
                    continue;
                }
                LogicalRecipe lr = mainRecipes.get(lid);
                CompiledRecipeKey witnessKey = mainBranchChannels.get(lid).get(bIdx).branch.recipeKey();
                double branchCost = 1.0 + bestBranchSetup[lid];
                int[] branchPrereqs = bestBranchPrereqs[lid];
                for (OutputSlot out : lr.outputs()) {
                    if (out.carrierReturnByproduct()) {
                        continue;
                    }
                    int rid = out.resourceId();
                    craftable[rid] = true;
                    double unitCost = branchCost / Math.max(1.0, out.amount() * (double) out.chance());
                    propState.relaxResource(rid, unitCost, branchPrereqs, witnessKey, emptyIntArray);
                }
            }

            // 6b. Propagate material reachability to fixpoint via slot-pool interning.
            propState.drainQueue();
            evaluateOverlayRecipesFast(
                activeWakeup,
                activeWakeupChannelIds,
                channelUnlocked,
                channelOwned,
                channelSetupCost,
                channelPrereqIds,
                propState
            );
            evaluateOverlayRecipesFast(
                activeExotic,
                activeExoticChannelIds,
                channelUnlocked,
                channelOwned,
                channelSetupCost,
                channelPrereqIds,
                propState
            );
            propState.drainQueue();

            if (!strategy.allowBuildNewChannels() || lockedChannels.isEmpty()) {
                if (!knowledgeApplied && strategy.allowWorldObtainableFallbacks()) {
                    knowledgeApplied = true;
                    boolean unlockedResources = applyExplicitWorldKnowledgeResources(
                        graph,
                        profile,
                        strategy,
                        hintByRes,
                        provenanceByRes,
                        unsatisfiedPredicateProd,
                        baseSource,
                        reachable,
                        propState
                    );
                    if (unlockedResources) {
                        continue;
                    }
                }
                break;
            }

            // 6c. Unlock any locked channels whose concrete item (or bare fallback) became reachable!
            newlyUnlocked.clear();
            int nextTier = currentTier + 1;
            int writeIdx = 0;
            for (int i = 0; i < lockedChannels.size(); i++) {
                int cid = lockedChannels.getInt(i);
                ReusableChannel ch = channelInterner.channelOf(cid);
                List<ComponentStackKey> candItems = ch.candidateItems();
                int[] exactIds = channelCandExactIds[cid];
                int[] bareIds = channelCandBareIds[cid];
                boolean isMachineChannel = ch instanceof MachineChannel;

                ComponentStackKey bestItem = null;
                double bestCost = Double.POSITIVE_INFINITY;
                int[] bestPrereqs = emptyIntArray;

                for (int k = 0; k < candItems.size(); k++) {
                    int rid = exactIds[k];
                    if (rid < 0 || !reachable[rid]) {
                        rid = bareIds[k];
                        if (rid < 0 || !reachable[rid]) {
                            continue;
                        }
                    }
                    // Uncraftable machines (e.g. multiblocks / creative blocks) cannot be mined as implicit base leaves.
                    if (isMachineChannel && !craftable[rid] && stockByRes[rid] <= 0L && !explicitlyPromotedBase[rid]) {
                        continue;
                    }
                    if (estCost[rid] < bestCost) {
                        bestCost = estCost[rid];
                        bestItem = candItems.get(k);
                        bestPrereqs = resPrereqIds[rid];
                    }
                }
                if (bestItem != null) {
                    channelTier[cid] = nextTier;
                    channelSetupCost[cid] = bestCost;
                    channelBestItem[cid] = bestItem;
                    channelPrereqIds[cid] = bestPrereqs;
                    newlyUnlocked.add(cid);
                } else {
                    lockedChannels.set(writeIdx++, cid);
                }
            }
            lockedChannels.size(writeIdx);

            if (newlyUnlocked.isEmpty()) {
                // 6c-knowledge: Once the craftable frontier converges, apply ONLY explicitly registered
                // WorldKnowledgeSnapshot declarations (in-world facilities & world-loot/mob-drop hints).
                // Unknown unreachable cycles or undeclared multiblocks are NOT guessed here; they stay
                // unreachable so UnreachableBlockerAnalyzer surfaces minimal source SCCs to the user.
                if (!knowledgeApplied
                        && (strategy.allowInWorldMultiblockFallbacks() || strategy.allowWorldObtainableFallbacks())) {
                    knowledgeApplied = true;
                    boolean unlockedAny = false;
                    if (strategy.allowInWorldMultiblockFallbacks()) {
                        int fbWriteIdx = 0;
                        for (int i = 0; i < lockedChannels.size(); i++) {
                            int cid = lockedChannels.getInt(i);
                            ReusableChannel ch = channelInterner.channelOf(cid);
                            if (ch instanceof MachineChannel
                                    && isDeclaredInWorldFacilityChannel(
                                        ch,
                                        channelCandExactIds[cid],
                                        channelCandBareIds[cid],
                                        profile,
                                        declaredInWorldFacility
                                    )) {
                                channelTier[cid] = nextTier;
                                channelWorldConstructible[cid] = true;
                                channelSetupCost[cid] = WorldSourceProvenance.inWorldMultiblock.defaultUnitCost();
                                channelBestItem[cid] = ch.candidateItems().get(0);
                                channelPrereqIds[cid] = emptyIntArray;
                                newlyUnlocked.add(cid);
                                unlockedAny = true;
                            } else {
                                lockedChannels.set(fbWriteIdx++, cid);
                            }
                        }
                        lockedChannels.size(fbWriteIdx);
                    }
                    if (strategy.allowWorldObtainableFallbacks()) {
                        if (applyExplicitWorldKnowledgeResources(
                            graph,
                            profile,
                            strategy,
                            hintByRes,
                            provenanceByRes,
                            unsatisfiedPredicateProd,
                            baseSource,
                            reachable,
                            propState
                        )) {
                            unlockedAny = true;
                        }
                    }
                    if (!unlockedAny) {
                        break;
                    }
                    if (newlyUnlocked.isEmpty()) {
                        // Only explicit world-knowledge resources unlocked (e.g. AE2 presses); let next
                        // wave propagate and unlock their catalyst/machine channels cleanly!
                        continue;
                    }
                } else {
                    break;
                }
            }
            for (int i = 0; i < newlyUnlocked.size(); i++) {
                channelUnlocked[newlyUnlocked.getInt(i)] = true;
            }
            currentTier = nextTier;

            // Incrementally wake ONLY recipes & variant stars gated on newly unlocked channels!
            waveStamp++;
            for (int i = 0; i < newlyUnlocked.size(); i++) {
                int cid = newlyUnlocked.getInt(i);
                IntArrayList affectedRecipes = propIndex.mainRecipesByChannel[cid];
                if (affectedRecipes != null) {
                    for (int j = 0; j < affectedRecipes.size(); j++) {
                        int lid = affectedRecipes.getInt(j);
                        if (recipeStamp[lid] == waveStamp) {
                            continue;
                        }
                        recipeStamp[lid] = waveStamp;
                        if (refreshBestBranch(
                            lid,
                            mainBranchChannels.get(lid),
                            channelUnlocked,
                            channelOwned,
                            channelSetupCost,
                            channelPrereqIds,
                            bestBranchIdx,
                            bestBranchSetup,
                            bestBranchPrereqs
                        )) {
                            propState.evaluateMainRecipe(lid);
                        }
                    }
                }
                IntArrayList affectedVars = propIndex.variantStarsByChannel[cid];
                if (affectedVars != null) {
                    for (int j = 0; j < affectedVars.size(); j++) {
                        int ei = affectedVars.getInt(j);
                        if (variantStamp[ei] == waveStamp) {
                            continue;
                        }
                        variantStamp[ei] = waveStamp;
                        if (!variantEdgeUnlocked[ei]
                                && isAnyBranchUnlocked(variantStarMetas.get(ei).branchChannelIds, channelUnlocked)) {
                            variantEdgeUnlocked[ei] = true;
                            propState.evaluateVariantStar(ei);
                        }
                    }
                }
            }
        }

        // 6d. Acyclic cost-aware tier refinement using primitive cycle checks, followed by exact
        //     Kahn topological tier recomputation so prerequisite channels ALWAYS have strictly lower tier!
        if (strategy.allowBuildNewChannels()) {
            int[] cycleVisitStamp = new int[channelCount];
            int cycleStamp = 0;
            int[] cycleQueue = new int[Math.max(16, channelCount)];
            for (int pass = 0; pass < 3; pass++) {
                boolean improved = false;
                for (int cid = 0; cid < channelCount; cid++) {
                    if (!channelUnlocked[cid] || channelOwned[cid] || channelWorldConstructible[cid]) {
                        continue;
                    }
                    ReusableChannel ch = channelInterner.channelOf(cid);
                    List<ComponentStackKey> candItems = ch.candidateItems();
                    int[] exactIds = channelCandExactIds[cid];
                    int[] bareIds = channelCandBareIds[cid];
                    boolean isMachineChannel = ch instanceof MachineChannel;

                    ComponentStackKey bestItem = null;
                    double bestCost = channelSetupCost[cid];
                    int[] bestPrereqs = channelPrereqIds[cid];

                    for (int k = 0; k < candItems.size(); k++) {
                        int rid = exactIds[k];
                        if (rid < 0 || !reachable[rid]) {
                            rid = bareIds[k];
                            if (rid < 0 || !reachable[rid]) {
                                continue;
                            }
                        }
                        if (estCost[rid] + 1e-6 >= bestCost) {
                            continue;
                        }
                        if (isMachineChannel && !craftable[rid] && stockByRes[rid] <= 0L && !explicitlyPromotedBase[rid]) {
                            continue;
                        }
                        int[] candPrereqs = resPrereqIds[rid];
                        cycleStamp++;
                        if (wouldCreateChannelCycleFast(cid, candPrereqs, channelPrereqIds, channelOwned, cycleVisitStamp, cycleStamp, cycleQueue)) {
                            continue;
                        }
                        bestCost = estCost[rid];
                        bestItem = candItems.get(k);
                        bestPrereqs = candPrereqs;
                    }
                    if (bestItem != null) {
                        channelSetupCost[cid] = bestCost;
                        channelBestItem[cid] = bestItem;
                        channelPrereqIds[cid] = bestPrereqs;
                        improved = true;
                    }
                }
                if (!improved) {
                    break;
                }
            }

            // Recompute exact topological bootstrap tiers across ALL Provisionable channels so no
            // upgraded prerequisite can ever invert its dependents' tier ordering in Stage 2!
            recomputeTopologicalTiers(channelCount, channelUnlocked, channelOwned, channelPrereqIds, channelTier);
        }

        // 7. Materialize ChannelStatus map (Owned, Provisionable, and Unbootstrappable diagnostics).
        Map<ChannelKey, ReusableChannel> channelsByKey = channelInterner.asMap();
        Map<ChannelKey, ChannelStatus> channelStatuses = new LinkedHashMap<>(channelCount * 2);

        for (int cid = 0; cid < channelCount; cid++) {
            ChannelKey ck = channelInterner.keyOf(cid);
            if (channelOwned[cid]) {
                channelStatuses.put(ck, ownedByChannelId[cid]);
            } else if (channelUnlocked[cid]) {
                Set<ChannelKey> prereqKeys = toChannelKeySet(channelPrereqIds[cid], channelInterner);
                channelStatuses.put(
                    ck,
                    new Provisionable(
                        channelTier[cid],
                        prereqKeys,
                        channelSetupCost[cid],
                        channelBestItem[cid],
                        channelWorldConstructible[cid]
                    )
                );
            } else if (!strategy.allowBuildNewChannels()) {
                channelStatuses.put(ck, new Unbootstrappable(UnbootstrappableReason.buildingDisallowed, Set.of()));
            } else {
                boolean hasAnyProducer = false;
                Set<ChannelKey> blocking = new LinkedHashSet<>();
                int[] exactIds = channelCandExactIds[cid];
                int[] bareIds = channelCandBareIds[cid];
                for (int k = 0; k < exactIds.length; k++) {
                    int rid = exactIds[k] >= 0 ? exactIds[k] : bareIds[k];
                    if (rid < 0) {
                        continue;
                    }
                    int[] prods = graph.mainPrimaryProducersOf(rid);
                    if (prods.length > 0) {
                        hasAnyProducer = true;
                        for (int lid : prods) {
                            for (BranchChannels bc : mainBranchChannels.get(lid)) {
                                for (int reqCid : bc.channelIds) {
                                    if (!channelUnlocked[reqCid]) {
                                        blocking.add(channelInterner.keyOf(reqCid));
                                    }
                                }
                            }
                        }
                    }
                }
                UnbootstrappableReason reason = hasAnyProducer
                        ? UnbootstrappableReason.selfOrMutualInterlock
                        : UnbootstrappableReason.unproducibleItem;
                channelStatuses.put(ck, new Unbootstrappable(reason, blocking));
            }
        }

        // 8. Build per-recipe ResolvedBranch views and per-resource ResourceStatus table.
        List<List<ResolvedBranch>> resolvedMain = new ArrayList<>(mainCount);
        for (int lid = 0; lid < mainCount; lid++) {
            List<BranchChannels> bcs = mainBranchChannels.get(lid);
            List<ResolvedBranch> rbs = new ArrayList<>(bcs.size());
            for (BranchChannels bc : bcs) {
                boolean allUsable = true;
                boolean allOwned = true;
                List<ReusableChannel> reqChannels = bc.channelIds.length == 0
                        ? List.of()
                        : new ArrayList<>(bc.channelIds.length);
                for (int reqCid : bc.channelIds) {
                    reqChannels.add(channelInterner.channelOf(reqCid));
                    if (!channelUnlocked[reqCid]) {
                        allUsable = false;
                        allOwned = false;
                    } else if (!channelOwned[reqCid]) {
                        allOwned = false;
                    }
                }
                rbs.add(
                    new ResolvedBranch(
                        bc.branch,
                        bc.channelIds.length == 0 ? List.of() : List.copyOf(reqChannels),
                        allUsable,
                        allOwned,
                        profile.pinnedRecipes().contains(bc.branch.recipeKey()),
                        profile.preferredSystems().contains(bc.branch.systemId())
                    )
                );
            }
            resolvedMain.add(List.copyOf(rbs));
        }

        ResourceStatus[] statuses = new ResourceStatus[resCount];
        for (int rid = 0; rid < resCount; rid++) {
            ComponentStackKey key = graph.resourceOf(rid);
            boolean isBase = baseSource[rid];
            long stock = stockByRes[rid];
            boolean isCraft = craftable[rid];
            boolean isCandGen = graph.isCandidateBaseSource(rid);
            ResourceCategory cat;
            if (isBase) {
                cat = ResourceCategory.baseSource;
            } else if (stock > 0L) {
                cat = ResourceCategory.inStock;
            } else if (isCraft) {
                cat = ResourceCategory.craftable;
            } else {
                cat = ResourceCategory.unreachable;
            }
            statuses[rid] = new ResourceStatus(
                rid,
                key,
                cat,
                isBase,
                explicitlyPromotedBase[rid],
                stock,
                isCraft,
                isCandGen,
                estCost[rid],
                provenanceByRes[rid]
            );
        }

        return new ResolvedWorldView(
            graph,
            profile,
            inventory,
            strategy,
            worldKnowledge,
            statuses,
            channelsByKey,
            channelStatuses,
            resolvedMain,
            activeUnpackEdges,
            activeUnpackByOut,
            activeWakeup,
            activeWakeupByOut,
            activeExotic,
            activeExoticByOut,
            witnessRecipeKeys,
            witnessInputs
        );
    }

    //region public query API

    public PurifiedRecipeGraph graph() {
        return graph;
    }

    public WorldPlanningProfile profile() {
        return profile;
    }

    public PlanningInventoryView inventory() {
        return inventory;
    }

    public StrategyConfig strategy() {
        return strategy;
    }

    public WorldKnowledgeSnapshot worldKnowledge() {
        return worldKnowledge;
    }

    public ResourceStatus resourceStatus(int resourceId) {
        return resourceStatuses[resourceId];
    }

    public Optional<ResourceStatus> resourceStatus(ComponentStackKey key) {
        int id = graph.resourceIdOf(key);
        return id >= 0 ? Optional.of(resourceStatuses[id]) : Optional.empty();
    }

    public Map<ChannelKey, ReusableChannel> channels() {
        return channelsByKey;
    }

    public Map<ChannelKey, ChannelStatus> channelStatuses() {
        return channelStatuses;
    }

    public Optional<ChannelStatus> channelStatus(ChannelKey key) {
        return Optional.ofNullable(channelStatuses.get(key));
    }

    public List<ResolvedBranch> resolvedBranchesOf(int logicalRecipeId) {
        return resolvedMainBranches.get(logicalRecipeId);
    }

    public List<PackingEdge> activeStockUnpackEdges() {
        return activeStockUnpackEdges;
    }

    public List<PackingEdge> activeStockUnpackProducersOf(int outputResId) {
        List<PackingEdge> list = activeStockUnpackByOutput.get(outputResId);
        return list != null ? list : List.of();
    }

    public List<RawRecipe> activeStockWakeupRecipes() {
        return activeStockWakeupRecipes;
    }

    public List<RawRecipe> activeStockWakeupProducersOf(int outputResId) {
        List<RawRecipe> list = activeStockWakeupByOutput.get(outputResId);
        return list != null ? list : List.of();
    }

    public List<RawRecipe> activeOptInExoticRecipes() {
        return activeOptInExoticRecipes;
    }

    public List<RawRecipe> activeOptInExoticProducersOf(int outputResId) {
        List<RawRecipe> list = activeOptInExoticByOutput.get(outputResId);
        return list != null ? list : List.of();
    }

    /**
     * Returns the exact recipe key that first proved {@code resourceId} acyclically reachable during
     * Layer 2 monotone forward propagation, or {@code null} for base/stock/unreachable resources.
     */
    public @Nullable CompiledRecipeKey acyclicWitnessRecipeOf(int resourceId) {
        if (resourceId < 0 || resourceId >= acyclicWitnessRecipeKeys.length) {
            return null;
        }
        return acyclicWitnessRecipeKeys[resourceId];
    }

    /**
     * Returns the global resource IDs of the strictly-earlier input candidates used by
     * {@link #acyclicWitnessRecipeOf(int)} when {@code resourceId} first became reachable.
     */
    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] acyclicWitnessInputsOf(int resourceId) {
        if (resourceId < 0 || resourceId >= acyclicWitnessInputs.length) {
            return emptyIntArray;
        }
        return acyclicWitnessInputs[resourceId];
    }

    /**
     * Target-only lookup for P8 terminal component upgrades (returns empty unless target is queried).
     */
    public List<RawRecipe> terminalUpgradesForTarget(int targetResId) {
        List<RawRecipe> raw = graph.terminalUpgradesForTarget(targetResId);
        if (raw.isEmpty()) {
            return List.of();
        }
        List<RawRecipe> allowed = new ArrayList<>(raw.size());
        for (RawRecipe rec : raw) {
            if (!isRecipeBanned(rec, profile)) {
                allowed.add(rec);
            }
        }
        return List.copyOf(allowed);
    }

    /**
     * Returns R4 1-hop outward star conversion from canonical base {@code b_F -> target} (if any).
     */
    public List<VariantStarEdge> variantStarProducersOf(int targetResId) {
        List<VariantFamily> families = graph.variantFamiliesOf(targetResId);
        if (families.isEmpty()) {
            return List.of();
        }
        List<VariantStarEdge> out = new ArrayList<>(families.size());
        for (VariantFamily vf : families) {
            VariantStarEdge edge = vf.starEdgesByTarget().get(targetResId);
            if (edge != null) {
                out.add(edge);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Returns R4 1-hop stock-anchored variant conversions ({@code stockedMember -> target})
     * when the player already owns another member of the same {@link VariantFamily}.
     */
    public List<StockAnchoredVariantEdge> stockAnchoredVariantProducersOf(int targetResId) {
        List<VariantFamily> families = graph.variantFamiliesOf(targetResId);
        if (families.isEmpty()) {
            return List.of();
        }
        List<StockAnchoredVariantEdge> out = new ArrayList<>();
        for (VariantFamily vf : families) {
            VariantStarEdge template = vf.starEdgesByTarget().get(targetResId);
            if (template == null) {
                continue;
            }
            for (int member : vf.memberResourceIds()) {
                if (member == targetResId) {
                    continue;
                }
                if (resourceStatuses[member].stockAmount() > 0L) {
                    out.add(
                        new StockAnchoredVariantEdge(
                            member,
                            targetResId,
                            template.baseAmount(),
                            template.modifierInputs(),
                            template.branches()
                        )
                    );
                }
            }
        }
        return List.copyOf(out);
    }

    //endregion

    //region frontier & channel helpers

    private static double calibratedUnpromotedLeafCost(
        ComponentStackKey key,
        @Nullable WorldResourceHint hint,
        StrategyConfig strategy
    ) {
        if (hint != null) {
            return hint.suggestedUnitCost();
        }
        return key.hasComponents()
                ? strategy.unpromotedComponentLeafCost()
                : strategy.unpromotedBareLeafCost();
    }

    private static String bareTypeLocationKey(ComponentStackKey key) {
        return key.stackType().typeId() + "|" + key.location();
    }

    private static Map<String, Integer> buildBareTypeLocationIndex(PurifiedRecipeGraph graph) {
        int resCount = graph.resourceCount();
        Map<String, Integer> map = new HashMap<>(resCount * 2);
        for (int rid = 0; rid < resCount; rid++) {
            ComponentStackKey k = graph.resourceOf(rid);
            if (!k.hasComponents() && k.location() != null) {
                map.putIfAbsent(bareTypeLocationKey(k), rid);
            }
        }
        return map;
    }

    private static int resolveHintResourceId(
        PurifiedRecipeGraph graph,
        ComponentStackKey key,
        @Nullable Map<String, Integer> bareIndex
    ) {
        int rid = graph.resourceIdOf(key);
        if (rid >= 0) {
            return rid;
        }
        if (bareIndex != null && !key.hasComponents() && key.location() != null) {
            Integer mapped = bareIndex.get(bareTypeLocationKey(key));
            return mapped != null ? mapped : -1;
        }
        return -1;
    }

    private static boolean isDeclaredInWorldFacilityChannel(
        ReusableChannel ch,
        int[] exactIds,
        int[] bareIds,
        WorldPlanningProfile profile,
        boolean[] declaredInWorldFacility
    ) {
        List<ComponentStackKey> cands = ch.candidateItems();
        for (int k = 0; k < cands.size(); k++) {
            ComponentStackKey candKey = cands.get(k);
            if (profile.demotedBaseSources().contains(candKey)) {
                continue;
            }
            int rid = exactIds[k] >= 0 ? exactIds[k] : bareIds[k];
            if (rid >= 0 && declaredInWorldFacility[rid]) {
                return true;
            }
        }
        return false;
    }

    private static boolean applyExplicitWorldKnowledgeResources(
        PurifiedRecipeGraph graph,
        WorldPlanningProfile profile,
        StrategyConfig strategy,
        WorldResourceHint[] hintByRes,
        WorldSourceProvenance[] provenanceByRes,
        boolean[] unsatisfiedPredicateProd,
        boolean[] baseSource,
        boolean[] reachable,
        PropagatorState propState
    ) {
        int resCount = graph.resourceCount();
        boolean unlockedAny = false;
        for (int rid = 0; rid < resCount; rid++) {
            if (reachable[rid] || baseSource[rid] || unsatisfiedPredicateProd[rid]) {
                continue;
            }
            WorldResourceHint hint = hintByRes[rid];
            if (hint == null) {
                continue;
            }
            ComponentStackKey key = graph.resourceOf(rid);
            if (profile.demotedBaseSources().contains(key)) {
                continue;
            }
            baseSource[rid] = true;
            provenanceByRes[rid] = hint.provenance();
            double unitCost = calibratedUnpromotedLeafCost(key, hint, strategy);
            propState.relaxResource(rid, unitCost, emptyIntArray, null, emptyIntArray);
            unlockedAny = true;
        }
        return unlockedAny;
    }

    private record BranchChannels(RecipeBranch branch, int[] channelIds) {}

    private record VariantStarMeta(VariantStarEdge edge, int[][] branchChannelIds) {}

    private static final class ChannelInterner {
        private final Map<ChannelKey, Integer> keyToId = new LinkedHashMap<>();
        private final List<ChannelKey> idToKey = new ArrayList<>();
        private final List<ReusableChannel> idToObj = new ArrayList<>();

        int intern(ReusableChannel candidate) {
            ChannelKey key = candidate.key();
            Integer existingId = keyToId.get(key);
            if (existingId == null) {
                int id = idToKey.size();
                keyToId.put(key, id);
                idToKey.add(key);
                idToObj.add(candidate);
                return id;
            }
            int id = existingId;
            ReusableChannel existing = idToObj.get(id);
            if (existing instanceof MachineChannel em && candidate instanceof MachineChannel cm) {
                if (!em.compatibleMachines().equals(cm.compatibleMachines())) {
                    Set<MachineEntry> union = new LinkedHashSet<>(em.compatibleMachines());
                    union.addAll(cm.compatibleMachines());
                    idToObj.set(id, new MachineChannel(em.capability(), List.copyOf(union), em.demandSpec()));
                }
            }
            return id;
        }

        int size() {
            return idToKey.size();
        }

        ChannelKey keyOf(int id) {
            return idToKey.get(id);
        }

        ReusableChannel channelOf(int id) {
            return idToObj.get(id);
        }

        Map<ChannelKey, ReusableChannel> asMap() {
            Map<ChannelKey, ReusableChannel> map = new LinkedHashMap<>(idToKey.size() * 2);
            for (int i = 0; i < idToKey.size(); i++) {
                map.put(idToKey.get(i), idToObj.get(i));
            }
            return map;
        }
    }

    private static final class SlotPoolKey {
        final int hash;
        final int[] candidates;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        SlotPoolKey(int hash, int[] candidates) {
            this.hash = hash;
            this.candidates = candidates;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SlotPoolKey that)) return false;
            return hash == that.hash && Arrays.equals(candidates, that.candidates);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class PropagationIndex {
        final int[][] recipeSlotRefs;
        final long[][] recipeSlotAmounts;
        final IntArrayList[] singleConsumersByRes;
        final IntArrayList[] poolsByRes;
        final IntArrayList[] poolConsumersByPool;
        final int poolCount;
        final IntArrayList[] variantStarsByRes;
        final IntArrayList[] mainRecipesByChannel;
        final IntArrayList[] variantStarsByChannel;

        private PropagationIndex(
            int[][] recipeSlotRefs,
            long[][] recipeSlotAmounts,
            IntArrayList[] singleConsumersByRes,
            IntArrayList[] poolsByRes,
            IntArrayList[] poolConsumersByPool,
            int poolCount,
            IntArrayList[] variantStarsByRes,
            IntArrayList[] mainRecipesByChannel,
            IntArrayList[] variantStarsByChannel
        ) {
            this.recipeSlotRefs = recipeSlotRefs;
            this.recipeSlotAmounts = recipeSlotAmounts;
            this.singleConsumersByRes = singleConsumersByRes;
            this.poolsByRes = poolsByRes;
            this.poolConsumersByPool = poolConsumersByPool;
            this.poolCount = poolCount;
            this.variantStarsByRes = variantStarsByRes;
            this.mainRecipesByChannel = mainRecipesByChannel;
            this.variantStarsByChannel = variantStarsByChannel;
        }

        @SuppressWarnings("unchecked")
        static PropagationIndex build(
            int resCount,
            int channelCount,
            List<LogicalRecipe> mainRecipes,
            List<List<BranchChannels>> mainBranchChannels,
            List<VariantStarMeta> variantStarMetas
        ) {
            int mainCount = mainRecipes.size();
            int[][] recipeSlotRefs = new int[mainCount][];
            long[][] recipeSlotAmounts = new long[mainCount][];
            IntArrayList[] singleConsumersByRes = new IntArrayList[resCount];
            IntArrayList[] poolsByRes = new IntArrayList[resCount];
            Map<SlotPoolKey, Integer> poolIdByKey = new HashMap<>(2048);
            List<IntArrayList> poolConsumersList = new ArrayList<>(2048);

            IntOpenHashSet seenSingle = new IntOpenHashSet(8);
            IntOpenHashSet seenPools = new IntOpenHashSet(8);

            for (int lid = 0; lid < mainCount; lid++) {
                List<ConsumedInputSlot> inputs = mainRecipes.get(lid).consumedInputs();
                int slotCount = inputs.size();
                if (slotCount == 0) {
                    recipeSlotRefs[lid] = emptyIntArray;
                    recipeSlotAmounts[lid] = new long[0];
                    continue;
                }
                int[] refs = new int[slotCount];
                long[] amts = new long[slotCount];
                seenSingle.clear();
                seenPools.clear();

                for (int si = 0; si < slotCount; si++) {
                    ConsumedInputSlot in = inputs.get(si);
                    amts[si] = in.amount();
                    int[] cands = in.candidateResourceIds();
                    if (cands.length == 1) {
                        int rid = cands[0];
                        refs[si] = rid;
                        if (seenSingle.add(rid)) {
                            IntArrayList list = singleConsumersByRes[rid];
                            if (list == null) {
                                list = new IntArrayList(4);
                                singleConsumersByRes[rid] = list;
                            }
                            list.add(lid);
                        }
                    } else if (cands.length > 1) {
                        SlotPoolKey pk = new SlotPoolKey(Arrays.hashCode(cands), cands);
                        Integer existingPool = poolIdByKey.get(pk);
                        int poolId;
                        if (existingPool == null) {
                            poolId = poolConsumersList.size();
                            poolIdByKey.put(pk, poolId);
                            poolConsumersList.add(new IntArrayList(4));
                            for (int cid : cands) {
                                IntArrayList pList = poolsByRes[cid];
                                if (pList == null) {
                                    pList = new IntArrayList(4);
                                    poolsByRes[cid] = pList;
                                }
                                pList.add(poolId);
                            }
                        } else {
                            poolId = existingPool;
                        }
                        refs[si] = -(poolId + 1);
                        if (seenPools.add(poolId)) {
                            poolConsumersList.get(poolId).add(lid);
                        }
                    } else {
                        refs[si] = Integer.MIN_VALUE;
                    }
                }
                recipeSlotRefs[lid] = refs;
                recipeSlotAmounts[lid] = amts;
            }

            IntArrayList[] mainRecipesByChannel = new IntArrayList[channelCount];
            IntOpenHashSet seenCh = new IntOpenHashSet(8);
            for (int lid = 0; lid < mainCount; lid++) {
                List<BranchChannels> bcs = mainBranchChannels.get(lid);
                if (bcs.isEmpty()) {
                    continue;
                }
                seenCh.clear();
                for (BranchChannels bc : bcs) {
                    for (int chId : bc.channelIds) {
                        if (seenCh.add(chId)) {
                            IntArrayList list = mainRecipesByChannel[chId];
                            if (list == null) {
                                list = new IntArrayList(8);
                                mainRecipesByChannel[chId] = list;
                            }
                            list.add(lid);
                        }
                    }
                }
            }

            IntArrayList[] variantStarsByRes = new IntArrayList[resCount];
            IntArrayList[] variantStarsByChannel = new IntArrayList[channelCount];
            for (int ei = 0; ei < variantStarMetas.size(); ei++) {
                VariantStarMeta meta = variantStarMetas.get(ei);
                VariantStarEdge edge = meta.edge;
                seenSingle.clear();
                int baseId = edge.canonicalBaseResourceId();
                if (seenSingle.add(baseId)) {
                    addIndexed(variantStarsByRes, baseId, ei);
                }
                for (ConsumedInputSlot mod : edge.modifierInputs()) {
                    for (int cid : mod.candidateResourceIds()) {
                        if (seenSingle.add(cid)) {
                            addIndexed(variantStarsByRes, cid, ei);
                        }
                    }
                }
                seenCh.clear();
                for (int[] chIds : meta.branchChannelIds) {
                    for (int chId : chIds) {
                        if (seenCh.add(chId)) {
                            addIndexed(variantStarsByChannel, chId, ei);
                        }
                    }
                }
            }

            return new PropagationIndex(
                recipeSlotRefs,
                recipeSlotAmounts,
                singleConsumersByRes,
                poolsByRes,
                poolConsumersList.toArray(new IntArrayList[0]),
                poolConsumersList.size(),
                variantStarsByRes,
                mainRecipesByChannel,
                variantStarsByChannel
            );
        }

        private static void addIndexed(IntArrayList[] table, int idx, int value) {
            IntArrayList list = table[idx];
            if (list == null) {
                list = new IntArrayList(4);
                table[idx] = list;
            }
            list.add(value);
        }
    }

    private static final class PropagatorState {
        private final List<LogicalRecipe> mainRecipes;
        private final List<List<BranchChannels>> mainBranchChannels;
        private final List<VariantStarMeta> variantStarMetas;
        private final PropagationIndex index;
        private final boolean[] channelUnlocked;
        private final int[] bestBranchIdx;
        private final double[] bestBranchSetup;
        private final int[][] bestBranchPrereqs;
        private final boolean[] variantEdgeUnlocked;
        private final boolean[] reachable;
        private final boolean[] craftable;
        private final double[] estCost;
        private final double[] notifiedCost;
        private final int[][] resPrereqIds;
        private final @Nullable CompiledRecipeKey[] witnessRecipeKeys;
        private final int[][] witnessInputs;
        private final int[] queue;
        private final boolean[] inQueue;
        private int qHead;
        private int qTail;
        private final boolean[] poolReachable;
        private final int[] poolBestCand;
        private final double[] poolBestCost;
        private final double[] poolNotifiedCost;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        PropagatorState(
            List<LogicalRecipe> mainRecipes,
            List<List<BranchChannels>> mainBranchChannels,
            List<VariantStarMeta> variantStarMetas,
            PropagationIndex index,
            boolean[] channelUnlocked,
            int[] bestBranchIdx,
            double[] bestBranchSetup,
            int[][] bestBranchPrereqs,
            boolean[] variantEdgeUnlocked,
            boolean[] reachable,
            boolean[] craftable,
            double[] estCost,
            double[] notifiedCost,
            int[][] resPrereqIds,
            @Nullable CompiledRecipeKey[] witnessRecipeKeys,
            int[][] witnessInputs,
            int[] queue,
            boolean[] inQueue,
            int qHead,
            int qTail
        ) {
            this.mainRecipes = mainRecipes;
            this.mainBranchChannels = mainBranchChannels;
            this.variantStarMetas = variantStarMetas;
            this.index = index;
            this.channelUnlocked = channelUnlocked;
            this.bestBranchIdx = bestBranchIdx;
            this.bestBranchSetup = bestBranchSetup;
            this.bestBranchPrereqs = bestBranchPrereqs;
            this.variantEdgeUnlocked = variantEdgeUnlocked;
            this.reachable = reachable;
            this.craftable = craftable;
            this.estCost = estCost;
            this.notifiedCost = notifiedCost;
            this.resPrereqIds = resPrereqIds;
            this.witnessRecipeKeys = witnessRecipeKeys;
            this.witnessInputs = witnessInputs;
            this.queue = queue;
            this.inQueue = inQueue;
            this.qHead = qHead;
            this.qTail = qTail;
            this.poolReachable = new boolean[index.poolCount];
            this.poolBestCand = new int[index.poolCount];
            this.poolBestCost = new double[index.poolCount];
            this.poolNotifiedCost = new double[index.poolCount];
            Arrays.fill(this.poolBestCand, -1);
            Arrays.fill(this.poolBestCost, Double.POSITIVE_INFINITY);
            Arrays.fill(this.poolNotifiedCost, Double.POSITIVE_INFINITY);
        }

        void relaxResource(
            int rid,
            double unitCost,
            int[] prereqs,
            @Nullable CompiledRecipeKey witnessKey,
            int[] chosenInputCands
        ) {
            if (!reachable[rid]) {
                reachable[rid] = true;
                estCost[rid] = unitCost;
                resPrereqIds[rid] = prereqs;
                if (witnessKey != null) {
                    witnessRecipeKeys[rid] = witnessKey;
                    witnessInputs[rid] = chosenInputCands;
                }
                enqueue(rid);
            } else if (unitCost + 1e-6 < estCost[rid]) {
                estCost[rid] = unitCost;
                resPrereqIds[rid] = prereqs;
                if (unitCost < notifiedCost[rid] * costPropagationRatio) {
                    enqueue(rid);
                }
            }
        }

        private void enqueue(int rid) {
            if (!inQueue[rid]) {
                inQueue[rid] = true;
                queue[qTail++] = rid;
                if (qTail == queue.length) {
                    qTail = 0;
                }
            }
        }

        void drainQueue() {
            while (qHead != qTail) {
                int rid = queue[qHead++];
                if (qHead == queue.length) {
                    qHead = 0;
                }
                inQueue[rid] = false;
                double curCost = estCost[rid];
                notifiedCost[rid] = curCost;

                // 1. Direct single-candidate main recipe consumers.
                IntArrayList directConsumers = index.singleConsumersByRes[rid];
                if (directConsumers != null) {
                    for (int i = 0; i < directConsumers.size(); i++) {
                        evaluateMainRecipe(directConsumers.getInt(i));
                    }
                }

                // 2. Interned multi-candidate slot pools: only wake pool consumers if pool's minimum cost improved!
                IntArrayList pools = index.poolsByRes[rid];
                if (pools != null) {
                    for (int i = 0; i < pools.size(); i++) {
                        int p = pools.getInt(i);
                        boolean wasReachable = poolReachable[p];
                        boolean improved = false;
                        if (!wasReachable) {
                            poolReachable[p] = true;
                            poolBestCand[p] = rid;
                            poolBestCost[p] = curCost;
                            improved = true;
                        } else if (curCost < poolBestCost[p]) {
                            poolBestCand[p] = rid;
                            poolBestCost[p] = curCost;
                            improved = curCost < poolNotifiedCost[p] * costPropagationRatio;
                        }
                        if (improved) {
                            poolNotifiedCost[p] = poolBestCost[p];
                            IntArrayList pConsumers = index.poolConsumersByPool[p];
                            for (int j = 0; j < pConsumers.size(); j++) {
                                evaluateMainRecipe(pConsumers.getInt(j));
                            }
                        }
                    }
                }

                // 3. R4 variant star edges touching rid (either canonical base or modifier).
                IntArrayList starEdges = index.variantStarsByRes[rid];
                if (starEdges != null) {
                    for (int i = 0; i < starEdges.size(); i++) {
                        evaluateVariantStar(starEdges.getInt(i));
                    }
                }
            }
        }

        void evaluateMainRecipe(int lid) {
            int bIdx = bestBranchIdx[lid];
            if (bIdx < 0) {
                return;
            }
            int[] refs = index.recipeSlotRefs[lid];
            long[] amts = index.recipeSlotAmounts[lid];
            double sumInputCost = 0.0;
            int[] combinedPrereqs = bestBranchPrereqs[lid];
            int[] chosenCands = null;

            // Check whether any non-carrier output is still unreachable (only allocate witness array when needed!).
            List<OutputSlot> outputs = mainRecipes.get(lid).outputs();
            boolean anyNewOutput = false;
            for (int oi = 0; oi < outputs.size(); oi++) {
                OutputSlot out = outputs.get(oi);
                if (!out.carrierReturnByproduct() && !reachable[out.resourceId()]) {
                    anyNewOutput = true;
                    break;
                }
            }
            if (anyNewOutput && refs.length > 0) {
                chosenCands = new int[refs.length];
            }

            for (int si = 0; si < refs.length; si++) {
                int ref = refs[si];
                int bestCand;
                double candCost;
                if (ref >= 0) {
                    if (!reachable[ref]) {
                        return;
                    }
                    bestCand = ref;
                    candCost = estCost[ref];
                } else if (ref == Integer.MIN_VALUE) {
                    return;
                } else {
                    int p = -ref - 1;
                    if (!poolReachable[p]) {
                        return;
                    }
                    bestCand = poolBestCand[p];
                    candCost = poolBestCost[p];
                }
                if (chosenCands != null) {
                    chosenCands[si] = bestCand;
                }
                sumInputCost += candCost * amts[si];
                int[] cp = resPrereqIds[bestCand];
                if (cp.length > 0) {
                    combinedPrereqs = mergeSortedInts(combinedPrereqs, cp);
                }
            }

            double totalCost = 1.0 + sumInputCost + bestBranchSetup[lid];
            CompiledRecipeKey witnessKey = anyNewOutput
                    ? mainBranchChannels.get(lid).get(bIdx).branch.recipeKey()
                    : null;
            int[] finalInputs = chosenCands != null ? chosenCands : emptyIntArray;
            for (int oi = 0; oi < outputs.size(); oi++) {
                OutputSlot out = outputs.get(oi);
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                int outId = out.resourceId();
                craftable[outId] = true;
                double unitCost = totalCost / Math.max(1.0, out.amount() * (double) out.chance());
                relaxResource(outId, unitCost, combinedPrereqs, witnessKey, finalInputs);
            }
        }

        void evaluateVariantStar(int ei) {
            if (!variantEdgeUnlocked[ei]) {
                return;
            }
            VariantStarMeta meta = variantStarMetas.get(ei);
            VariantStarEdge edge = meta.edge;
            int baseId = edge.canonicalBaseResourceId();
            if (!reachable[baseId]) {
                return;
            }
            int targetId = edge.targetResourceId();
            boolean isNewOutput = !reachable[targetId];
            int[] chosenCands = isNewOutput ? new int[1 + edge.modifierInputs().size()] : null;
            if (chosenCands != null) {
                chosenCands[0] = baseId;
            }
            double modCost = 0.0;
            int[] prereqs = resPrereqIds[baseId];
            int mi = 1;
            for (ConsumedInputSlot slot : edge.modifierInputs()) {
                int bestCand = -1;
                double bestCandCost = Double.POSITIVE_INFINITY;
                for (int cid : slot.candidateResourceIds()) {
                    if (reachable[cid] && estCost[cid] < bestCandCost) {
                        bestCandCost = estCost[cid];
                        bestCand = cid;
                    }
                }
                if (bestCand < 0) {
                    return;
                }
                if (chosenCands != null) {
                    chosenCands[mi++] = bestCand;
                }
                modCost += bestCandCost * slot.amount();
                if (resPrereqIds[bestCand].length > 0) {
                    prereqs = mergeSortedInts(prereqs, resPrereqIds[bestCand]);
                }
            }
            CompiledRecipeKey witnessKey = null;
            if (isNewOutput) {
                for (int bi = 0; bi < meta.branchChannelIds.length && bi < edge.branches().size(); bi++) {
                    boolean ok = true;
                    for (int cid : meta.branchChannelIds[bi]) {
                        if (!channelUnlocked[cid]) {
                            ok = false;
                            break;
                        }
                    }
                    if (ok) {
                        witnessKey = edge.branches().get(bi).recipeKey();
                        break;
                    }
                }
            }
            craftable[targetId] = true;
            double unitCost = (1.0 + estCost[baseId] * edge.baseAmount() + modCost)
                    / Math.max(1.0, edge.outputAmount());
            relaxResource(targetId, unitCost, prereqs, witnessKey, chosenCands != null ? chosenCands : emptyIntArray);
        }
    }

    private static void evaluateOverlayRecipesFast(
        List<RawRecipe> overlayRecipes,
        List<int[]> overlayChannelIds,
        boolean[] channelUnlocked,
        boolean[] channelOwned,
        double[] channelSetupCost,
        int[][] channelPrereqIds,
        PropagatorState state
    ) {
        for (int i = 0; i < overlayRecipes.size(); i++) {
            int[] chIds = overlayChannelIds.get(i);
            boolean ok = true;
            double setup = 0.0;
            for (int cid : chIds) {
                if (!channelUnlocked[cid]) {
                    ok = false;
                    break;
                }
                if (!channelOwned[cid]) {
                    setup += channelSetupCost[cid];
                }
            }
            if (!ok) {
                continue;
            }
            RawRecipe rec = overlayRecipes.get(i);
            double inputCost = 0.0;
            int[] combined = nonOwnedChannelIdsOf(chIds, channelOwned, channelPrereqIds);
            boolean inputsOk = true;
            int[] chosenCands = new int[rec.consumedInputs().size()];
            int si = 0;
            for (ConsumedInputSlot slot : rec.consumedInputs()) {
                int bestCand = -1;
                double bestCandCost = Double.POSITIVE_INFINITY;
                for (int cid : slot.candidateResourceIds()) {
                    if (state.reachable[cid] && state.estCost[cid] < bestCandCost) {
                        bestCandCost = state.estCost[cid];
                        bestCand = cid;
                    }
                }
                if (bestCand < 0) {
                    inputsOk = false;
                    break;
                }
                chosenCands[si++] = bestCand;
                inputCost += bestCandCost * slot.amount();
                if (state.resPrereqIds[bestCand].length > 0) {
                    combined = mergeSortedInts(combined, state.resPrereqIds[bestCand]);
                }
            }
            if (!inputsOk) {
                continue;
            }
            double totalCost = 2.0 + inputCost + setup;
            for (OutputSlot out : rec.outputs()) {
                if (out.carrierReturnByproduct()) {
                    continue;
                }
                int outId = out.resourceId();
                state.craftable[outId] = true;
                double unitCost = totalCost / Math.max(1.0, out.amount() * (double) out.chance());
                state.relaxResource(outId, unitCost, combined, rec.key(), chosenCands);
            }
        }
    }

    private static boolean refreshBestBranch(
        int lid,
        List<BranchChannels> branches,
        boolean[] channelUnlocked,
        boolean[] channelOwned,
        double[] channelSetupCost,
        int[][] channelPrereqIds,
        int[] bestBranchIdx,
        double[] bestBranchSetup,
        int[][] bestBranchPrereqs
    ) {
        int bestIdx = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int bi = 0; bi < branches.size(); bi++) {
            int[] chIds = branches.get(bi).channelIds;
            boolean allOk = true;
            double setup = 0.0;
            for (int cid : chIds) {
                if (!channelUnlocked[cid]) {
                    allOk = false;
                    break;
                }
                if (!channelOwned[cid]) {
                    setup += channelSetupCost[cid];
                }
            }
            if (allOk && setup < bestCost) {
                bestCost = setup;
                bestIdx = bi;
            }
        }
        if (bestIdx < 0) {
            return false;
        }
        int prevIdx = bestBranchIdx[lid];
        double prevSetup = bestBranchSetup[lid];
        if (prevIdx < 0 || bestCost + 1e-6 < prevSetup) {
            bestBranchIdx[lid] = bestIdx;
            bestBranchSetup[lid] = bestCost;
            bestBranchPrereqs[lid] = nonOwnedChannelIdsOf(
                branches.get(bestIdx).channelIds,
                channelOwned,
                channelPrereqIds
            );
            return true;
        }
        return false;
    }

    private static boolean isAnyBranchUnlocked(int[][] branchChannelIds, boolean[] channelUnlocked) {
        for (int[] chIds : branchChannelIds) {
            boolean allOk = true;
            for (int cid : chIds) {
                if (!channelUnlocked[cid]) {
                    allOk = false;
                    break;
                }
            }
            if (allOk) {
                return true;
            }
        }
        return false;
    }

    private static boolean wouldCreateChannelCycleFast(
        int candidateCid,
        int[] prereqs,
        int[][] channelPrereqIds,
        boolean[] channelOwned,
        int[] visitStamp,
        int stamp,
        int[] queue
    ) {
        if (prereqs.length == 0) {
            return false;
        }
        int head = 0;
        int tail = 0;
        for (int p : prereqs) {
            if (p == candidateCid) {
                return true;
            }
            if (!channelOwned[p] && visitStamp[p] != stamp) {
                visitStamp[p] = stamp;
                queue[tail++] = p;
            }
        }
        while (head < tail) {
            int cur = queue[head++];
            for (int p : channelPrereqIds[cur]) {
                if (p == candidateCid) {
                    return true;
                }
                if (!channelOwned[p] && visitStamp[p] != stamp) {
                    visitStamp[p] = stamp;
                    queue[tail++] = p;
                }
            }
        }
        return false;
    }

    private static void recomputeTopologicalTiers(
        int channelCount,
        boolean[] channelUnlocked,
        boolean[] channelOwned,
        int[][] channelPrereqIds,
        int[] channelTier
    ) {
        int[] inDegree = new int[channelCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] dependents = new IntArrayList[channelCount];
        int[] q = new int[Math.max(16, channelCount)];
        int head = 0;
        int tail = 0;

        for (int cid = 0; cid < channelCount; cid++) {
            if (!channelUnlocked[cid] || channelOwned[cid]) {
                continue;
            }
            int deg = 0;
            for (int p : channelPrereqIds[cid]) {
                if (p != cid && channelUnlocked[p] && !channelOwned[p]) {
                    deg++;
                    IntArrayList list = dependents[p];
                    if (list == null) {
                        list = new IntArrayList(4);
                        dependents[p] = list;
                    }
                    list.add(cid);
                }
            }
            inDegree[cid] = deg;
            channelTier[cid] = 1;
            if (deg == 0) {
                q[tail++] = cid;
            }
        }

        while (head < tail) {
            int cur = q[head++];
            int nextTier = channelTier[cur] + 1;
            IntArrayList deps = dependents[cur];
            if (deps == null) {
                continue;
            }
            for (int i = 0; i < deps.size(); i++) {
                int dep = deps.getInt(i);
                if (nextTier > channelTier[dep]) {
                    channelTier[dep] = nextTier;
                }
                if (--inDegree[dep] == 0) {
                    q[tail++] = dep;
                }
            }
        }
    }

    private static int[] extractBranchChannelIds(
        PurifiedRecipeGraph graph,
        RecipeBranch br,
        ChannelInterner interner
    ) {
        boolean hasMach = !br.handCraftable() && !br.compatibleMachines().isEmpty();
        List<ChannelSlot> slots = br.channelSlots();
        if (!hasMach && slots.isEmpty()) {
            return emptyIntArray;
        }
        int[] raw = new int[(hasMach ? 1 : 0) + slots.size()];
        int len = 0;
        if (hasMach) {
            MachineChannel mc = new MachineChannel(
                br.machineCapability(),
                br.compatibleMachines(),
                new ChannelDemandSpec(1L, br.durationTicks(), 1)
            );
            raw[len++] = interner.intern(mc);
        }
        for (int i = 0; i < slots.size(); i++) {
            ReusableChannel ch = toReusableChannel(graph, slots.get(i), br.durationTicks());
            if (ch != null) {
                raw[len++] = interner.intern(ch);
            }
        }
        return len == raw.length ? raw : Arrays.copyOf(raw, len);
    }

    private static int[] extractLayer0ChannelIds(
        PurifiedRecipeGraph graph,
        RawRecipe rec,
        ChannelInterner interner
    ) {
        boolean hasMach = !rec.handCraftable() && !rec.compatibleMachines().isEmpty();
        List<ChannelSlot> slots = rec.channelSlots();
        if (!hasMach && slots.isEmpty()) {
            return emptyIntArray;
        }
        int[] raw = new int[(hasMach ? 1 : 0) + slots.size()];
        int len = 0;
        if (hasMach) {
            MachineChannel mc = new MachineChannel(
                rec.machineCapability(),
                rec.compatibleMachines(),
                new ChannelDemandSpec(1L, rec.durationTicks(), 1)
            );
            raw[len++] = interner.intern(mc);
        }
        for (int i = 0; i < slots.size(); i++) {
            ReusableChannel ch = toReusableChannel(graph, slots.get(i), rec.durationTicks());
            if (ch != null) {
                raw[len++] = interner.intern(ch);
            }
        }
        return len == raw.length ? raw : Arrays.copyOf(raw, len);
    }

    private static int[] nonOwnedChannelIdsOf(
        int[] branchChannelIds,
        boolean[] channelOwned,
        int[][] channelPrereqIds
    ) {
        if (branchChannelIds.length == 0) {
            return emptyIntArray;
        }
        int[] out = emptyIntArray;
        for (int cid : branchChannelIds) {
            if (!channelOwned[cid]) {
                out = addSortedInt(out, cid);
                int[] pp = channelPrereqIds[cid];
                if (pp.length > 0) {
                    out = mergeSortedInts(out, pp);
                }
            }
        }
        return out;
    }

    private static int[] addSortedInt(int[] arr, int val) {
        int len = arr.length;
        if (len == 0) {
            return new int[]{val};
        }
        int pos = Arrays.binarySearch(arr, val);
        if (pos >= 0) {
            return arr;
        }
        int ins = -pos - 1;
        int[] next = new int[len + 1];
        System.arraycopy(arr, 0, next, 0, ins);
        next[ins] = val;
        System.arraycopy(arr, ins, next, ins + 1, len - ins);
        return next;
    }

    private static int[] mergeSortedInts(int[] a, int[] b) {
        if (a.length == 0) return b;
        if (b.length == 0) return a;
        if (a == b) return a;
        if (a.length == 1) return addSortedInt(b, a[0]);
        if (b.length == 1) return addSortedInt(a, b[0]);
        if (Arrays.equals(a, b)) return a;
        int[] buf = new int[a.length + b.length];
        int i = 0;
        int j = 0;
        int k = 0;
        while (i < a.length && j < b.length) {
            int va = a[i];
            int vb = b[j];
            if (va < vb) {
                buf[k++] = va;
                i++;
            } else if (vb < va) {
                buf[k++] = vb;
                j++;
            } else {
                buf[k++] = va;
                i++;
                j++;
            }
        }
        while (i < a.length) {
            buf[k++] = a[i++];
        }
        while (j < b.length) {
            buf[k++] = b[j++];
        }
        if (k == a.length) {
            return a;
        }
        if (k == b.length) {
            return b;
        }
        return k == buf.length ? buf : Arrays.copyOf(buf, k);
    }

    private static Set<ChannelKey> toChannelKeySet(int[] ids, ChannelInterner interner) {
        if (ids.length == 0) {
            return Set.of();
        }
        Set<ChannelKey> set = new LinkedHashSet<>(ids.length * 2);
        for (int id : ids) {
            set.add(interner.keyOf(id));
        }
        return set;
    }

    private static @Nullable ReusableChannel toReusableChannel(
        PurifiedRecipeGraph graph,
        ChannelSlot slot,
        long durationTicks
    ) {
        int[] candIds = slot.candidateResourceIds();
        if (candIds.length == 0) {
            return null;
        }
        List<ComponentStackKey> cands = new ArrayList<>(candIds.length);
        for (int cid : candIds) {
            cands.add(graph.resourceOf(cid));
        }
        ChannelDemandSpec demand = new ChannelDemandSpec(slot.requiredCount(), durationTicks, 1);
        return switch (slot.kind()) {
            case catalyst -> new CatalystChannel(
                slot.tag(),
                cands,
                slot.durabilityCostPerBatch(),
                slot.maxDurability(),
                demand
            );
            case container -> new ContainerChannel(cands.get(0), demand);
            case seed -> new SeedChannel(cands.get(0), slot.requiredCount(), demand);
        };
    }

    private static @Nullable Owned checkChannelOwned(
        ReusableChannel channel,
        WorldPlanningProfile profile,
        PlanningInventoryView inventory
    ) {
        return switch (channel) {
            case MachineChannel mc -> {
                Integer capCount = profile.ownedMachineCapabilities().get(mc.capability());
                if (capCount != null && capCount > 0) {
                    yield new Owned(capCount, false);
                }
                for (MachineEntry reqMachine : mc.compatibleMachines()) {
                    if (reqMachine instanceof WorldInteractionMachineEntry wi && !wi.requiresProvisioning()) {
                        yield new Owned(1, false);
                    }
                    for (Map.Entry<MachineEntry, Integer> ownedEntry : profile.ownedMachines().entrySet()) {
                        if (ownedEntry.getValue() > 0 && ownedEntry.getKey().matches(reqMachine)) {
                            yield new Owned(ownedEntry.getValue(), false);
                        }
                    }
                    Optional<ComponentStackKey> keyOpt = reqMachine.contentKey();
                    if (keyOpt.isPresent()) {
                        ComponentStackKey key = keyOpt.get();
                        long invCount = Math.max(inventory.exactAmount(key), inventory.bareAmount(key));
                        if (invCount > 0L) {
                            yield new Owned((int) Math.min(Integer.MAX_VALUE, invCount), true);
                        }
                    }
                }
                yield null;
            }
            case CatalystChannel cc -> {
                long need = cc.demandSpec().requiredUnitsPerCraft();
                for (ComponentStackKey cand : cc.candidates()) {
                    Long declared = profile.ownedCatalysts().get(cand);
                    if (declared != null && declared >= need) {
                        yield new Owned((int) Math.min(Integer.MAX_VALUE, declared), false);
                    }
                    if (inventory.hasExactOrBare(cand, need)) {
                        long inv = Math.max(inventory.exactAmount(cand), inventory.bareAmount(cand));
                        yield new Owned((int) Math.min(Integer.MAX_VALUE, inv), true);
                    }
                }
                yield null;
            }
            case ContainerChannel container -> {
                long need = container.demandSpec().requiredUnitsPerCraft();
                Long declared = profile.ownedCatalysts().get(container.container());
                if (declared != null && declared >= need) {
                    yield new Owned((int) Math.min(Integer.MAX_VALUE, declared), false);
                }
                if (inventory.hasExactOrBare(container.container(), need)) {
                    long inv = Math.max(
                        inventory.exactAmount(container.container()),
                        inventory.bareAmount(container.container())
                    );
                    yield new Owned((int) Math.min(Integer.MAX_VALUE, inv), true);
                }
                yield null;
            }
            case SeedChannel seed -> {
                long need = seed.minSeedCount();
                Long declared = profile.ownedCatalysts().get(seed.seed());
                if (declared != null && declared >= need) {
                    yield new Owned((int) Math.min(Integer.MAX_VALUE, declared), false);
                }
                if (inventory.hasExact(seed.seed(), need)) {
                    yield new Owned((int) Math.min(Integer.MAX_VALUE, inventory.exactAmount(seed.seed())), true);
                }
                yield null;
            }
        };
    }

    private static boolean hasActiveMainProducer(
        int resId,
        PurifiedRecipeGraph graph,
        List<List<BranchChannels>> mainBranchChannels
    ) {
        for (int lid : graph.mainPrimaryProducersOf(resId)) {
            if (!mainBranchChannels.get(lid).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean[] computeUnsatisfiedPredicateProducers(PurifiedRecipeGraph graph) {
        boolean[] flags = new boolean[graph.resourceCount()];
        for (RawRecipe rec : graph.rawGraph().recipes()) {
            boolean hasEmptyPredicateSlot = false;
            for (ConsumedInputSlot in : rec.consumedInputs()) {
                if (in.candidateResourceIds().length == 0 && in.predicate().isPresent()) {
                    hasEmptyPredicateSlot = true;
                    break;
                }
            }
            if (!hasEmptyPredicateSlot) {
                continue;
            }
            for (OutputSlot out : rec.outputs()) {
                int rid = out.resourceId();
                if (rid >= 0 && rid < flags.length) {
                    flags[rid] = true;
                }
            }
        }
        return flags;
    }

    private static boolean hasVariantStarProducer(int resId, PurifiedRecipeGraph graph) {
        for (VariantFamily vf : graph.variantFamiliesOf(resId)) {
            if (vf.starEdgesByTarget().containsKey(resId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBranchBanned(RecipeBranch br, WorldPlanningProfile profile) {
        if (profile.pinnedRecipes().contains(br.recipeKey())) {
            return false;
        }
        return profile.bannedRecipes().contains(br.recipeKey()) || profile.bannedSystems().contains(br.systemId());
    }

    private static boolean isRecipeBanned(RawRecipe rec, WorldPlanningProfile profile) {
        if (profile.pinnedRecipes().contains(rec.key())) {
            return false;
        }
        return profile.bannedRecipes().contains(rec.key()) || profile.bannedSystems().contains(rec.systemId());
    }

    //endregion
}
