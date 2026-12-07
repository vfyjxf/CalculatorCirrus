package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResolvedBranch;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceStatus;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.StockAnchoredVariantEdge;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelDemandSpec;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ContainerChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.SeedChannel;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Extracts a compact, target-scoped active production cone strictly from a single
 * {@link ResolvedWorldView} snapshot.
 *
 * <p>Unifies main multi-branch recipes, R4 stock-anchored multi-hop packing unpack chains,
 * R4 variant star &amp; stock-anchored variant edges, R5/P7 stock-wakeup overlays, P8 target-only
 * terminal component upgrades, and R7 opt-in exotic recipes into one clean {@link ActiveCone}
 * consumed by both Stage 1 flow solving and Stage 2 flat provisioning.
 */
public final class ProductionConeBuilder {

    private static final int defaultMaxConeResources = 6_000;
    private static final int defaultMaxConeActions = 12_000;
    private static final int maxBranchesPerIntermediateResource = 10;
    private static final int maxBranchesPerTargetResource = 18;
    private static final double intermediateCostPruningRatio = 10.0;
    private static final double intermediateCostPruningFloor = 40.0;
    private static final double sameChannelDominanceRatio = 5.0;
    private static final double sameChannelDominanceFloor = 40.0;

    private ProductionConeBuilder() {}

    public enum ActionKind {
        mainBranch,
        variantStar,
        stockVariantConvert,
        packingStockUnpack,
        externalPackingUnpack,
        stockWakeup,
        terminalUpgrade,
        optInExotic
    }

    public record ConeInputSlot(
        Optional<TagKey<?>> tag,
        int[] localCandidates,
        long amount,
        boolean stockOnly
    ) {
        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public ConeInputSlot {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(localCandidates, "localCandidates");
        }

        public boolean isSingle() {
            return localCandidates.length == 1;
        }
    }

    public record ConeOutputSlot(
        int localResourceId,
        long amount,
        float chance,
        boolean carrierReturnByproduct
    ) {}

    public record ConeAction(
        int actionId,
        ActionKind kind,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        RecipeEvidenceTier evidenceTier,
        List<ConeInputSlot> consumedInputs,
        List<ConeOutputSlot> outputs,
        List<ReusableChannel> requiredChannels,
        List<ReusableChannel> unownedChannels,
        boolean pinned,
        boolean preferredSystem,
        long durationTicks,
        long energyFe,
        boolean stockOnlyOverlay,
        List<PackingEdge> stockUnpackChain
    ) {
        public boolean usesUnownedChannels() {
            return !unownedChannels.isEmpty();
        }
    }

    public record ConePolicy(
        boolean allowUnownedChannels,
        Set<ChannelKey> extraAllowedChannels,
        Set<CompiledRecipeKey> maskedRecipes,
        Set<ChannelKey> maskedChannels,
        IntOpenHashSet forbiddenInputGlobalResIds,
        @Nullable Int2LongOpenHashMap stockOverride,
        boolean includeTerminalUpgradesForTargets,
        boolean aggressiveCostPruning,
        int maxConeResources,
        int maxConeActions
    ) {
        public static ConePolicy forFlowSolve(
            boolean allowUnownedChannels,
            Set<CompiledRecipeKey> maskedRecipes,
            Set<ChannelKey> maskedChannels
        ) {
            return forFlowSolve(allowUnownedChannels, maskedRecipes, maskedChannels, allowUnownedChannels);
        }

        public static ConePolicy forFlowSolve(
            boolean allowUnownedChannels,
            Set<CompiledRecipeKey> maskedRecipes,
            Set<ChannelKey> maskedChannels,
            boolean aggressiveCostPruning
        ) {
            return new ConePolicy(
                allowUnownedChannels,
                Set.of(),
                maskedRecipes,
                maskedChannels,
                new IntOpenHashSet(),
                null,
                true,
                aggressiveCostPruning,
                defaultMaxConeResources,
                defaultMaxConeActions
            );
        }

        public static ConePolicy forFlowSolveWithStockOverride(
            boolean allowUnownedChannels,
            Set<CompiledRecipeKey> maskedRecipes,
            Set<ChannelKey> maskedChannels,
            Int2LongOpenHashMap stockOverride
        ) {
            return new ConePolicy(
                allowUnownedChannels,
                Set.of(),
                maskedRecipes,
                maskedChannels,
                new IntOpenHashSet(),
                stockOverride,
                true,
                false,
                defaultMaxConeResources,
                defaultMaxConeActions
            );
        }

        public static ConePolicy forFacilityTier(
            Set<ChannelKey> alreadyUnlockedChannels,
            IntOpenHashSet forbiddenTargetGlobalResIds,
            Int2LongOpenHashMap remainingStockByGlobalRes
        ) {
            return new ConePolicy(
                false,
                alreadyUnlockedChannels,
                Set.of(),
                Set.of(),
                forbiddenTargetGlobalResIds,
                remainingStockByGlobalRes,
                false,
                false,
                defaultMaxConeResources,
                defaultMaxConeActions
            );
        }
    }

    public record ActiveCone(
        ResolvedWorldView world,
        int[] globalResIds,
        Int2IntOpenHashMap globalToLocal,
        long[] targetDemands,
        long[] availableStock,
        boolean[] baseSource,
        List<ConeAction> actions,
        Map<ChannelKey, ReusableChannel> coneChannels,
        Map<ChannelKey, Double> unownedChannelBuildCosts
    ) {
        public int resourceCount() {
            return globalResIds.length;
        }

        public ComponentStackKey keyOf(int localResId) {
            return world.graph().resourceOf(globalResIds[localResId]);
        }

        public int localIdOfGlobal(int globalResId) {
            return globalToLocal.getOrDefault(globalResId, -1);
        }

        public boolean isImplicitUnpromotedLeaf(int localResId) {
            if (world.profile().promotedBaseSources().isEmpty()) {
                return false;
            }
            ResourceStatus st = world.resourceStatus(globalResIds[localResId]);
            return st.baseSource() && !st.explicitlyPromotedBase();
        }
    }

    public static ActiveCone build(
        ResolvedWorldView world,
        Map<Integer, Long> targetDemandsByGlobalRes,
        ConePolicy policy
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(targetDemandsByGlobalRes, "targetDemandsByGlobalRes");
        Objects.requireNonNull(policy, "policy");

        PurifiedRecipeGraph graph = world.graph();
        IntArrayList globalResList = new IntArrayList(128);
        Int2IntOpenHashMap globalToLocal = new Int2IntOpenHashMap(128);
        globalToLocal.defaultReturnValue(-1);

        ArrayDeque<Integer> expandQueue = new ArrayDeque<>();
        IntOpenHashSet expandedGlobal = new IntOpenHashSet();
        IntOpenHashSet targetGlobalSet = new IntOpenHashSet();
        IntOpenHashSet demandedExternally = new IntOpenHashSet();

        for (Map.Entry<Integer, Long> e : targetDemandsByGlobalRes.entrySet()) {
            int gid = e.getKey();
            if (gid >= 0 && gid < graph.resourceCount() && e.getValue() > 0L) {
                targetGlobalSet.add(gid);
                demandedExternally.add(gid);
                internLocal(gid, globalResList, globalToLocal, expandQueue, expandedGlobal);
            }
        }

        // Precompute multi-hop stock-anchored unpacking paths from currently stocked resources.
        Map<Integer, List<FlattenedUnpackPath>> flattenedUnpacksByTarget = buildFlattenedStockUnpacks(world, policy);

        // Precompute unowned channels whose ONLY usable candidate items are unstocked primary targets,
        // preventing Stage 1 from proposing self-bootstrapping plans (e.g. crafting a press using itself).
        Set<ChannelKey> selfBootstrapBlockedChannels = findTargetSelfBootstrapChannels(world, targetGlobalSet, policy);

        List<PendingAction> pendingActions = new ArrayList<>(256);
        Set<ActionDedupKey> seenActionSignatures = new LinkedHashSet<>(512);
        Map<ChannelKey, ReusableChannel> coneChannels = new LinkedHashMap<>();

        while (!expandQueue.isEmpty()
                && globalResList.size() < policy.maxConeResources()
                && pendingActions.size() < policy.maxConeActions()) {
            int globalRes = expandQueue.poll();
            ResourceStatus st = world.resourceStatus(globalRes);
            boolean isExplicitTarget = targetGlobalSet.contains(globalRes);

            // Base sources are terminal leaves unless explicitly overridden.
            if (st.baseSource() && !isExplicitTarget) {
                continue;
            }
            if (st.baseSource() && isExplicitTarget && world.profile().promotedBaseSources().contains(st.key())) {
                continue;
            }

            List<PendingAction> resourceProducers = new ArrayList<>(8);

            // 1. Main graph logical recipes producing globalRes.
            boolean onlyForExternalUnpack = !demandedExternally.contains(globalRes);
            for (int lid : graph.mainPrimaryProducersOf(globalRes)) {
                LogicalRecipe lr = graph.mainRecipe(lid);
                if (hasForbiddenInput(lr.consumedInputs(), policy.forbiddenInputGlobalResIds())) {
                    continue;
                }
                List<ResolvedBranch> branches = world.resolvedBranchesOf(lid);
                for (ResolvedBranch rb : branches) {
                    if (policy.maskedRecipes().contains(rb.branch().recipeKey())) {
                        continue;
                    }
                    if (onlyForExternalUnpack && world.isOutwardPackingRecipe(rb.branch().recipeKey())) {
                        continue;
                    }
                    ChannelEval eval = evaluateBranchChannels(
                        rb.requiredChannels(),
                        world,
                        policy,
                        selfBootstrapBlockedChannels
                    );
                    if (!eval.admissible) {
                        continue;
                    }
                    resourceProducers.add(
                        new PendingAction(
                            ActionKind.mainBranch,
                            rb.branch().recipeKey(),
                            rb.branch().systemId(),
                            rb.branch().evidenceTier(),
                            lr.consumedInputs(),
                            lr.outputs(),
                            rb.requiredChannels(),
                            eval.unowned,
                            rb.pinned(),
                            rb.preferredSystem(),
                            rb.branch().durationTicks(),
                            rb.branch().energyFe(),
                            false,
                            List.of(),
                            estimateActionRank(lr.consumedInputs(), eval.unowned, rb.pinned(), world)
                        )
                    );
                }
            }

            // 2. R4 Variant Star edges (canonicalBase [+ modifiers] -> globalRes).
            for (VariantStarEdge edge : world.variantStarProducersOf(globalRes)) {
                List<ConsumedInputSlot> fullInputs = new ArrayList<>(1 + edge.modifierInputs().size());
                fullInputs.add(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{edge.canonicalBaseResourceId()},
                        edge.baseAmount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                fullInputs.addAll(edge.modifierInputs());
                if (hasForbiddenInput(fullInputs, policy.forbiddenInputGlobalResIds())) {
                    continue;
                }
                List<OutputSlot> outs = List.of(new OutputSlot(edge.targetResourceId(), edge.outputAmount(), 1.0f));
                for (RecipeBranch br : edge.branches()) {
                    if (policy.maskedRecipes().contains(br.recipeKey())) {
                        continue;
                    }
                    List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                    ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                    if (!eval.admissible) {
                        continue;
                    }
                    resourceProducers.add(
                        new PendingAction(
                            ActionKind.variantStar,
                            br.recipeKey(),
                            br.systemId(),
                            br.evidenceTier(),
                            fullInputs,
                            outs,
                            reqs,
                            eval.unowned,
                            world.profile().pinnedRecipes().contains(br.recipeKey()),
                            world.profile().preferredSystems().contains(br.systemId()),
                            br.durationTicks(),
                            br.energyFe(),
                            false,
                            List.of(),
                            estimateActionRank(fullInputs, eval.unowned, false, world)
                        )
                    );
                }
            }

            // 3. R4 Stock-Anchored Variant conversions (stockedMember [+ modifiers] -> globalRes).
            for (StockAnchoredVariantEdge edge : world.stockAnchoredVariantProducersOf(globalRes)) {
                if (stockOf(edge.stockedSourceResourceId(), world, policy) < edge.amount()) {
                    continue;
                }
                List<ConsumedInputSlot> fullInputs = new ArrayList<>(1 + edge.modifierInputs().size());
                fullInputs.add(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{edge.stockedSourceResourceId()},
                        edge.amount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                fullInputs.addAll(edge.modifierInputs());
                List<OutputSlot> outs = List.of(new OutputSlot(edge.targetResourceId(), edge.amount(), 1.0f));
                for (RecipeBranch br : edge.branches()) {
                    if (policy.maskedRecipes().contains(br.recipeKey())) {
                        continue;
                    }
                    List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                    ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                    if (!eval.admissible) {
                        continue;
                    }
                    resourceProducers.add(
                        new PendingAction(
                            ActionKind.stockVariantConvert,
                            br.recipeKey(),
                            br.systemId(),
                            br.evidenceTier(),
                            fullInputs,
                            outs,
                            reqs,
                            eval.unowned,
                            false,
                            false,
                            br.durationTicks(),
                            br.energyFe(),
                            true,
                            List.of(),
                            0.1
                        )
                    );
                }
            }

            // 4. R4 Flattened multi-hop stock-anchored packing unpack paths.
            List<FlattenedUnpackPath> unpackPaths = flattenedUnpacksByTarget.get(globalRes);
            if (unpackPaths != null) {
                for (FlattenedUnpackPath path : unpackPaths) {
                    if (policy.maskedRecipes().contains(path.firstRecipeKey)) {
                        continue;
                    }
                    List<ConsumedInputSlot> inSlots = List.of(
                        new ConsumedInputSlot(
                            Optional.empty(),
                            new int[]{path.sourceGlobalResId},
                            path.sourceAmount,
                            SlotMatchMode.identity,
                            Optional.empty()
                        )
                    );
                    List<OutputSlot> outSlots = List.of(new OutputSlot(path.targetGlobalResId, path.targetAmount, 1.0f));
                    resourceProducers.add(
                        new PendingAction(
                            ActionKind.packingStockUnpack,
                            path.firstRecipeKey,
                            path.firstSystemId,
                            RecipeEvidenceTier.tierA,
                            inSlots,
                            outSlots,
                            List.of(),
                            List.of(),
                            false,
                            false,
                            0L,
                            0L,
                            true,
                            path.edges,
                            0.05
                        )
                    );
                }
            }

            // 4b. R4 External-crafted inward packing unpack edges (non-stockOnly, strictly DAG-safe:
            //     only non-outward external producers supply the packed input so MAIN & cone stay acyclic).
            for (PackingEdge pe : world.activeExternalUnpackProducersOf(globalRes)) {
                RawRecipe rec = pe.recipe();
                if (policy.maskedRecipes().contains(rec.key())
                        || policy.forbiddenInputGlobalResIds().contains(pe.fromResourceId())) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (!eval.admissible) {
                    continue;
                }
                List<ConsumedInputSlot> inSlots = List.of(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{pe.fromResourceId()},
                        pe.fromAmount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                List<OutputSlot> outSlots = List.of(new OutputSlot(pe.toResourceId(), pe.toAmount(), 1.0f));
                resourceProducers.add(
                    new PendingAction(
                        ActionKind.externalPackingUnpack,
                        rec.key(),
                        rec.systemId(),
                        rec.evidenceTier(),
                        inSlots,
                        outSlots,
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(rec.key()),
                        world.profile().preferredSystems().contains(rec.systemId()),
                        rec.durationTicks(),
                        rec.energyFe(),
                        false,
                        List.of(),
                        estimateActionRank(inSlots, eval.unowned, world.profile().pinnedRecipes().contains(rec.key()), world)
                    )
                );
            }

            // 5. R5/P7 Stock-Wakeup overlays (strictly stock-only!).
            for (RawRecipe rec : world.activeStockWakeupProducersOf(globalRes)) {
                if (policy.maskedRecipes().contains(rec.key())
                        || !allInputsCoveredByStock(rec.consumedInputs(), world, policy)) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (!eval.admissible) {
                    continue;
                }
                resourceProducers.add(
                    new PendingAction(
                        ActionKind.stockWakeup,
                        rec.key(),
                        rec.systemId(),
                        rec.evidenceTier(),
                        rec.consumedInputs(),
                        rec.outputs(),
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(rec.key()),
                        world.profile().preferredSystems().contains(rec.systemId()),
                        rec.durationTicks(),
                        rec.energyFe(),
                        true,
                        List.of(),
                        0.2
                    )
                );
            }

            // 6. P8 Terminal component upgrades (ONLY for explicit query targets).
            if (isExplicitTarget && policy.includeTerminalUpgradesForTargets()) {
                for (RawRecipe rec : world.terminalUpgradesForTarget(globalRes)) {
                    if (policy.maskedRecipes().contains(rec.key())
                            || hasForbiddenInput(rec.consumedInputs(), policy.forbiddenInputGlobalResIds())) {
                        continue;
                    }
                    List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                    ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                    if (!eval.admissible) {
                        continue;
                    }
                    resourceProducers.add(
                        new PendingAction(
                            ActionKind.terminalUpgrade,
                            rec.key(),
                            rec.systemId(),
                            rec.evidenceTier(),
                            rec.consumedInputs(),
                            rec.outputs(),
                            reqs,
                            eval.unowned,
                            world.profile().pinnedRecipes().contains(rec.key()),
                            world.profile().preferredSystems().contains(rec.systemId()),
                            rec.durationTicks(),
                            rec.energyFe(),
                            false,
                            List.of(),
                            estimateActionRank(rec.consumedInputs(), eval.unowned, false, world)
                        )
                    );
                }
            }

            // 7. R7 Opt-in exotic recipes (only active when explicitly enabled in strategy/profile).
            for (RawRecipe rec : world.activeOptInExoticProducersOf(globalRes)) {
                if (policy.maskedRecipes().contains(rec.key())
                        || hasForbiddenInput(rec.consumedInputs(), policy.forbiddenInputGlobalResIds())) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (!eval.admissible) {
                    continue;
                }
                resourceProducers.add(
                    new PendingAction(
                        ActionKind.optInExotic,
                        rec.key(),
                        rec.systemId(),
                        rec.evidenceTier(),
                        rec.consumedInputs(),
                        rec.outputs(),
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(rec.key()),
                        world.profile().preferredSystems().contains(rec.systemId()),
                        rec.durationTicks(),
                        rec.energyFe(),
                        false,
                        List.of(),
                        estimateActionRank(rec.consumedInputs(), eval.unowned, false, world) + 5.0
                    )
                );
            }

            // Cap excessive branching per resource while ALWAYS preserving the Layer 2 acyclic witness
            // so cost-pruning can NEVER leave a craftable resource stranded in cyclic-only branches.
            CompiledRecipeKey witnessKey = world.acyclicWitnessRecipeOf(globalRes);
            int[] witnessInputs = world.acyclicWitnessInputsOf(globalRes);
            List<PendingAction> admitted = selectTopBranches(
                resourceProducers,
                isExplicitTarget,
                policy.aggressiveCostPruning(),
                witnessKey
            );
            for (PendingAction pa : admitted) {
                boolean isWitness = witnessKey != null && witnessKey.equals(pa.recipeKey);
                if (!isWitness && pendingActions.size() >= policy.maxConeActions()) {
                    continue;
                }
                ActionDedupKey sig = new ActionDedupKey(pa.kind, pa.recipeKey, pa.stockOnlyOverlay);
                if (!seenActionSignatures.add(sig)) {
                    continue;
                }
                pendingActions.add(pa);
                for (ReusableChannel ch : pa.requiredChannels) {
                    coneChannels.putIfAbsent(ch.key(), ch);
                }
                // Enqueue inputs & outputs into local cone.
                for (OutputSlot out : pa.outputs) {
                    internLocalNoExpand(out.resourceId(), globalResList, globalToLocal);
                }
                for (int si = 0; si < pa.consumedInputs.size(); si++) {
                    ConsumedInputSlot in = pa.consumedInputs.get(si);
                    if (pa.isSlotStockOnly(si)) {
                        // Stock-only slots only touch stocked inputs (never expand crafted routes for them!).
                        for (int cid : in.candidateResourceIds()) {
                            if (stockOf(cid, world, policy) > 0L) {
                                internLocalNoExpand(cid, globalResList, globalToLocal);
                            }
                        }
                    } else {
                        int requiredWitnessCand = (isWitness && si < witnessInputs.length) ? witnessInputs[si] : -1;
                        int[] chosenCands = selectReachableCandidates(in, world, policy, requiredWitnessCand);
                        for (int cid : chosenCands) {
                            if (pa.kind != ActionKind.externalPackingUnpack) {
                                boolean newlyNormal = demandedExternally.add(cid);
                                // If cid was previously expanded ONLY for externalPackingUnpack (skipping outward packing),
                                // re-queue once so normal callers can also see outward packing routes for cid!
                                if (newlyNormal && expandedGlobal.contains(cid)) {
                                    expandQueue.add(cid);
                                }
                            }
                            internLocal(cid, globalResList, globalToLocal, expandQueue, expandedGlobal);
                        }
                    }
                }
            }
        }

        // If the main BFS stopped early due to cone budget, finish expanding ONLY the acyclic witness
        // backbone for any still-unexpanded queued resources so targets NEVER lose grounding mid-chain.
        if (!expandQueue.isEmpty()) {
            completeAcyclicWitnessBackbone(
                world,
                graph,
                policy,
                selfBootstrapBlockedChannels,
                flattenedUnpacksByTarget,
                expandQueue,
                expandedGlobal,
                globalResList,
                globalToLocal,
                pendingActions,
                seenActionSignatures,
                coneChannels
            );
        }

        // Convert pending actions to dense local-ID ConeActions.
        int resCount = globalResList.size();
        int[] globalResIds = globalResList.toIntArray();
        long[] targetDemands = new long[resCount];
        long[] availableStock = new long[resCount];
        boolean[] baseSource = new boolean[resCount];

        for (int lid = 0; lid < resCount; lid++) {
            int gid = globalResIds[lid];
            Long d = targetDemandsByGlobalRes.get(gid);
            targetDemands[lid] = d != null ? d : 0L;
            availableStock[lid] = stockOf(gid, world, policy);
            baseSource[lid] = world.resourceStatus(gid).baseSource();
        }

        List<ConeAction> actions = new ArrayList<>(pendingActions.size());
        Map<ChannelKey, Double> unownedCosts = new LinkedHashMap<>();

        for (PendingAction pa : pendingActions) {
            List<ConeInputSlot> localInputs = new ArrayList<>(pa.consumedInputs.size());
            boolean valid = true;
            for (int si = 0; si < pa.consumedInputs.size(); si++) {
                ConsumedInputSlot in = pa.consumedInputs.get(si);
                boolean slotStockOnly = pa.isSlotStockOnly(si);
                IntArrayList localCands = new IntArrayList(in.candidateResourceIds().length);
                for (int cid : in.candidateResourceIds()) {
                    if (policy.forbiddenInputGlobalResIds().contains(cid)) {
                        continue;
                    }
                    int l = globalToLocal.getOrDefault(cid, -1);
                    if (l >= 0) {
                        if (slotStockOnly && availableStock[l] < in.amount()) {
                            continue;
                        }
                        localCands.add(l);
                    }
                }
                if (localCands.isEmpty()) {
                    valid = false;
                    break;
                }
                int[] arr = localCands.toIntArray();
                Arrays.sort(arr);
                localInputs.add(new ConeInputSlot(in.tag(), arr, in.amount(), slotStockOnly));
            }
            if (!valid) {
                continue;
            }
            List<ConeOutputSlot> localOutputs = new ArrayList<>(pa.outputs.size());
            for (OutputSlot out : pa.outputs) {
                int l = globalToLocal.getOrDefault(out.resourceId(), -1);
                if (l >= 0) {
                    localOutputs.add(new ConeOutputSlot(l, out.amount(), out.chance(), out.carrierReturnByproduct()));
                }
            }
            if (localOutputs.isEmpty()) {
                continue;
            }

            for (ReusableChannel ch : pa.unownedChannels) {
                unownedCosts.computeIfAbsent(ch.key(), k -> computeHonestChannelBuildCost(world, ch));
            }

            actions.add(
                new ConeAction(
                    actions.size(),
                    pa.kind,
                    pa.recipeKey,
                    pa.systemId,
                    pa.evidenceTier,
                    List.copyOf(localInputs),
                    List.copyOf(localOutputs),
                    pa.requiredChannels,
                    pa.unownedChannels,
                    pa.pinned,
                    pa.preferredSystem,
                    pa.durationTicks,
                    pa.energyFe,
                    pa.stockOnlyOverlay,
                    pa.stockUnpackChain
                )
            );
        }

        return new ActiveCone(
            world,
            globalResIds,
            globalToLocal,
            targetDemands,
            availableStock,
            baseSource,
            List.copyOf(actions),
            Map.copyOf(coneChannels),
            Map.copyOf(unownedCosts)
        );
    }

    /**
     * Computes the honest 100% full one-time setup cost of a {@link Provisionable} channel
     * (including its deduplicated transitive prerequisite closure) scaled by {@code newChannelSetupWeight}.
     */
    public static double computeHonestChannelBuildCost(ResolvedWorldView world, ReusableChannel channel) {
        return world.computeDeduplicatedChannelSetBuildCost(Set.of(channel.key()));
    }

    private record ChannelEval(boolean admissible, List<ReusableChannel> unowned) {}

    private record ActionDedupKey(ActionKind kind, CompiledRecipeKey recipeKey, boolean stockOnlyOverlay) {}

    private static Set<ChannelKey> findTargetSelfBootstrapChannels(
        ResolvedWorldView world,
        IntOpenHashSet targetGlobalSet,
        ConePolicy policy
    ) {
        if (!policy.allowUnownedChannels() || targetGlobalSet.isEmpty()) {
            return Set.of();
        }
        PurifiedRecipeGraph graph = world.graph();
        IntOpenHashSet unstockedTargets = new IntOpenHashSet(targetGlobalSet.size() * 2);
        var tIt = targetGlobalSet.iterator();
        while (tIt.hasNext()) {
            int t = tIt.nextInt();
            if (!world.resourceStatus(t).baseSource() && stockOf(t, world, policy) <= 0L) {
                unstockedTargets.add(t);
            }
        }
        if (unstockedTargets.isEmpty()) {
            return Set.of();
        }

        Set<ChannelKey> blocked = new LinkedHashSet<>(4);
        Map<ChannelKey, Provisionable> candidateProvs = new LinkedHashMap<>();
        for (Map.Entry<ChannelKey, ChannelStatus> e : world.channelStatuses().entrySet()) {
            if (!(e.getValue() instanceof Provisionable prov) || policy.extraAllowedChannels().contains(e.getKey())) {
                continue;
            }
            candidateProvs.put(e.getKey(), prov);
            int itemGid = resolveGlobalItemId(graph, prov.cheapestItem());
            if (itemGid >= 0 && unstockedTargets.contains(itemGid)) {
                blocked.add(e.getKey());
            }
        }

        // Multi-hop check A: inevitable resource-dependency check (returns true ONLY when every active
        // producer of itemGid transitively depends on an unstocked primary target, so valid alternate
        // build paths are never falsely blocked).
        Map<Integer, Boolean> inevitableCache = new LinkedHashMap<>();
        IntOpenHashSet activeStack = new IntOpenHashSet();
        for (Map.Entry<ChannelKey, Provisionable> e : candidateProvs.entrySet()) {
            if (blocked.contains(e.getKey())) {
                continue;
            }
            Provisionable prov = e.getValue();
            if (prov.worldConstructible()) {
                continue;
            }
            int itemGid = resolveGlobalItemId(graph, prov.cheapestItem());
            if (itemGid >= 0
                    && dependsInevitablyOnUnstockedTarget(
                        itemGid,
                        unstockedTargets,
                        world,
                        policy,
                        6,
                        inevitableCache,
                        activeStack
                    )) {
                blocked.add(e.getKey());
            }
        }

        // Multi-hop check B: transitive closure over prerequisiteChannels.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<ChannelKey, Provisionable> e : candidateProvs.entrySet()) {
                if (blocked.contains(e.getKey())) {
                    continue;
                }
                for (ChannelKey prereq : e.getValue().prerequisiteChannels()) {
                    if (blocked.contains(prereq)) {
                        blocked.add(e.getKey());
                        changed = true;
                        break;
                    }
                }
            }
        }
        return blocked;
    }

    private static int resolveGlobalItemId(PurifiedRecipeGraph graph, ComponentStackKey item) {
        int gid = graph.resourceIdOf(item);
        if (gid < 0 && item.hasComponents()) {
            gid = graph.resourceIdOf(item.withoutComponents());
        }
        return gid;
    }

    private static boolean dependsInevitablyOnUnstockedTarget(
        int gid,
        IntOpenHashSet unstockedTargets,
        ResolvedWorldView world,
        ConePolicy policy,
        int remainingDepth,
        Map<Integer, Boolean> cache,
        IntOpenHashSet visiting
    ) {
        if (unstockedTargets.contains(gid)) {
            return true;
        }
        if (world.resourceStatus(gid).baseSource() || stockOf(gid, world, policy) > 0L) {
            return false;
        }
        Boolean cached = cache.get(gid);
        if (cached != null) {
            return cached;
        }
        if (remainingDepth <= 0 || !visiting.add(gid)) {
            return false;
        }
        PurifiedRecipeGraph graph = world.graph();
        boolean sawAnyProducer = false;
        boolean allDepend = true;

        for (int lid : graph.mainPrimaryProducersOf(gid)) {
            List<ResolvedBranch> branches = world.resolvedBranchesOf(lid);
            boolean anyUsableBranch = false;
            for (ResolvedBranch rb : branches) {
                if (rb.allChannelsUsable() && !policy.maskedRecipes().contains(rb.branch().recipeKey())) {
                    anyUsableBranch = true;
                    break;
                }
            }
            if (!anyUsableBranch) {
                continue;
            }
            sawAnyProducer = true;
            LogicalRecipe lr = graph.mainRecipe(lid);
            boolean recipeDepends = false;
            for (ConsumedInputSlot slot : lr.consumedInputs()) {
                boolean slotAllDepend = slot.candidateResourceIds().length > 0;
                for (int cid : slot.candidateResourceIds()) {
                    if (!dependsInevitablyOnUnstockedTarget(
                        cid,
                        unstockedTargets,
                        world,
                        policy,
                        remainingDepth - 1,
                        cache,
                        visiting
                    )) {
                        slotAllDepend = false;
                        break;
                    }
                }
                if (slotAllDepend) {
                    recipeDepends = true;
                    break;
                }
            }
            if (!recipeDepends) {
                allDepend = false;
                break;
            }
        }
        if (allDepend && !world.variantStarProducersOf(gid).isEmpty()) {
            for (VariantStarEdge edge : world.variantStarProducersOf(gid)) {
                sawAnyProducer = true;
                boolean edgeDepends = dependsInevitablyOnUnstockedTarget(
                    edge.canonicalBaseResourceId(),
                    unstockedTargets,
                    world,
                    policy,
                    remainingDepth - 1,
                    cache,
                    visiting
                );
                if (!edgeDepends) {
                    for (ConsumedInputSlot slot : edge.modifierInputs()) {
                        boolean slotAllDepend = slot.candidateResourceIds().length > 0;
                        for (int cid : slot.candidateResourceIds()) {
                            if (!dependsInevitablyOnUnstockedTarget(
                                cid,
                                unstockedTargets,
                                world,
                                policy,
                                remainingDepth - 1,
                                cache,
                                visiting
                            )) {
                                slotAllDepend = false;
                                break;
                            }
                        }
                        if (slotAllDepend) {
                            edgeDepends = true;
                            break;
                        }
                    }
                }
                if (!edgeDepends) {
                    allDepend = false;
                    break;
                }
            }
        }
        if (allDepend
                && (!world.activeStockUnpackProducersOf(gid).isEmpty()
                        || !world.activeExternalUnpackProducersOf(gid).isEmpty()
                        || !world.activeOptInExoticProducersOf(gid).isEmpty())) {
            allDepend = false;
        }

        visiting.remove(gid);
        boolean result = sawAnyProducer && allDepend;
        cache.put(gid, result);
        return result;
    }

    private static ChannelEval evaluateBranchChannels(
        List<ReusableChannel> required,
        ResolvedWorldView world,
        ConePolicy policy,
        Set<ChannelKey> selfBootstrapBlockedChannels
    ) {
        if (required.isEmpty()) {
            return new ChannelEval(true, List.of());
        }
        List<ReusableChannel> unowned = null;
        for (ReusableChannel ch : required) {
            ChannelKey ck = ch.key();
            if (policy.maskedChannels().contains(ck) || selfBootstrapBlockedChannels.contains(ck)) {
                return new ChannelEval(false, List.of());
            }
            if (policy.extraAllowedChannels().contains(ck)) {
                continue;
            }
            ChannelStatus st = world.channelStatus(ck).orElse(null);
            if (st == null || !st.isUsable()) {
                return new ChannelEval(false, List.of());
            }
            if (!st.isOwned()) {
                if (!policy.allowUnownedChannels()) {
                    return new ChannelEval(false, List.of());
                }
                if (unowned == null) {
                    unowned = new ArrayList<>(2);
                }
                unowned.add(ch);
            }
        }
        return new ChannelEval(true, unowned != null ? List.copyOf(unowned) : List.of());
    }

    private record FlattenedUnpackPath(
        int sourceGlobalResId,
        long sourceAmount,
        int targetGlobalResId,
        long targetAmount,
        CompiledRecipeKey firstRecipeKey,
        Namespace firstSystemId,
        List<PackingEdge> edges
    ) {}

    private static Map<Integer, List<FlattenedUnpackPath>> buildFlattenedStockUnpacks(
        ResolvedWorldView world,
        ConePolicy policy
    ) {
        List<PackingEdge> activeEdges = world.activeStockUnpackEdges();
        if (activeEdges.isEmpty()) {
            return Map.of();
        }
        Map<Integer, List<PackingEdge>> byFrom = new LinkedHashMap<>();
        for (PackingEdge e : activeEdges) {
            byFrom.computeIfAbsent(e.fromResourceId(), k -> new ArrayList<>(2)).add(e);
        }

        Map<Integer, List<FlattenedUnpackPath>> byTarget = new LinkedHashMap<>();
        for (Integer srcRes : byFrom.keySet()) {
            if (stockOf(srcRes, world, policy) <= 0L) {
                continue;
            }
            ArrayDeque<FlattenedUnpackPath> q = new ArrayDeque<>();
            IntOpenHashSet visited = new IntOpenHashSet();
            visited.add(srcRes.intValue());
            for (PackingEdge first : byFrom.get(srcRes)) {
                if (first.fromAmount() <= stockOf(srcRes, world, policy)) {
                    FlattenedUnpackPath p = new FlattenedUnpackPath(
                        first.fromResourceId(),
                        first.fromAmount(),
                        first.toResourceId(),
                        first.toAmount(),
                        first.recipe().key(),
                        first.recipe().systemId(),
                        List.of(first)
                    );
                    byTarget.computeIfAbsent(p.targetGlobalResId, k -> new ArrayList<>(2)).add(p);
                    if (visited.add(p.targetGlobalResId)) {
                        q.add(p);
                    }
                }
            }
            while (!q.isEmpty()) {
                FlattenedUnpackPath cur = q.poll();
                List<PackingEdge> nexts = byFrom.get(cur.targetGlobalResId);
                if (nexts == null) {
                    continue;
                }
                for (PackingEdge next : nexts) {
                    if (!visited.add(next.toResourceId())) {
                        continue;
                    }
                    // Combine integer ratio: cur (srcAmt -> curAmt) followed by next (nextFrom -> nextTo).
                    long g = gcd(cur.targetAmount, next.fromAmount());
                    long multCur = next.fromAmount() / g;
                    long multNext = cur.targetAmount / g;
                    long combinedSrc = safeMul(cur.sourceAmount, multCur);
                    long combinedOut = safeMul(next.toAmount(), multNext);
                    if (combinedSrc <= 0L || combinedOut <= 0L || combinedSrc > stockOf(cur.sourceGlobalResId, world, policy)) {
                        continue;
                    }
                    List<PackingEdge> chain = new ArrayList<>(cur.edges.size() + 1);
                    chain.addAll(cur.edges);
                    chain.add(next);
                    FlattenedUnpackPath combined = new FlattenedUnpackPath(
                        cur.sourceGlobalResId,
                        combinedSrc,
                        next.toResourceId(),
                        combinedOut,
                        cur.firstRecipeKey,
                        cur.firstSystemId,
                        List.copyOf(chain)
                    );
                    byTarget.computeIfAbsent(combined.targetGlobalResId, k -> new ArrayList<>(2)).add(combined);
                    q.add(combined);
                }
            }
        }
        return byTarget;
    }

    private static void completeAcyclicWitnessBackbone(
        ResolvedWorldView world,
        PurifiedRecipeGraph graph,
        ConePolicy policy,
        Set<ChannelKey> selfBootstrapBlockedChannels,
        Map<Integer, List<FlattenedUnpackPath>> flattenedUnpacksByTarget,
        ArrayDeque<Integer> expandQueue,
        IntOpenHashSet expandedGlobal,
        IntArrayList globalResList,
        Int2IntOpenHashMap globalToLocal,
        List<PendingAction> pendingActions,
        Set<ActionDedupKey> seenActionSignatures,
        Map<ChannelKey, ReusableChannel> coneChannels
    ) {
        int safetyBudget = Math.max(2_048, policy.maxConeResources());
        while (!expandQueue.isEmpty() && safetyBudget-- > 0) {
            int globalRes = expandQueue.poll();
            ResourceStatus st = world.resourceStatus(globalRes);
            if (st.baseSource() || stockOf(globalRes, world, policy) > 0L) {
                continue;
            }
            CompiledRecipeKey witnessKey = world.acyclicWitnessRecipeOf(globalRes);
            if (witnessKey == null || policy.maskedRecipes().contains(witnessKey)) {
                continue;
            }
            int[] witnessInputs = world.acyclicWitnessInputsOf(globalRes);
            PendingAction matched = findWitnessPendingAction(
                globalRes,
                witnessKey,
                world,
                graph,
                policy,
                selfBootstrapBlockedChannels,
                flattenedUnpacksByTarget
            );
            if (matched == null) {
                continue;
            }
            ActionDedupKey sig = new ActionDedupKey(matched.kind, matched.recipeKey, matched.stockOnlyOverlay);
            if (!seenActionSignatures.add(sig)) {
                continue;
            }
            pendingActions.add(matched);
            for (ReusableChannel ch : matched.requiredChannels) {
                coneChannels.putIfAbsent(ch.key(), ch);
            }
            for (OutputSlot out : matched.outputs) {
                internLocalNoExpand(out.resourceId(), globalResList, globalToLocal);
            }
            for (int si = 0; si < matched.consumedInputs.size(); si++) {
                ConsumedInputSlot in = matched.consumedInputs.get(si);
                if (matched.isSlotStockOnly(si)) {
                    for (int cid : in.candidateResourceIds()) {
                        if (stockOf(cid, world, policy) > 0L) {
                            internLocalNoExpand(cid, globalResList, globalToLocal);
                        }
                    }
                } else {
                    int req = si < witnessInputs.length ? witnessInputs[si] : -1;
                    if (req >= 0 && !policy.forbiddenInputGlobalResIds().contains(req)) {
                        internLocal(req, globalResList, globalToLocal, expandQueue, expandedGlobal);
                    } else {
                        int[] chosen = selectReachableCandidates(in, world, policy, -1);
                        for (int cid : chosen) {
                            internLocal(cid, globalResList, globalToLocal, expandQueue, expandedGlobal);
                        }
                    }
                }
            }
        }
    }

    private static @Nullable PendingAction findWitnessPendingAction(
        int globalRes,
        CompiledRecipeKey witnessKey,
        ResolvedWorldView world,
        PurifiedRecipeGraph graph,
        ConePolicy policy,
        Set<ChannelKey> selfBootstrapBlockedChannels,
        Map<Integer, List<FlattenedUnpackPath>> flattenedUnpacksByTarget
    ) {
        for (int lid : graph.mainPrimaryProducersOf(globalRes)) {
            LogicalRecipe lr = graph.mainRecipe(lid);
            if (hasForbiddenInput(lr.consumedInputs(), policy.forbiddenInputGlobalResIds())) {
                continue;
            }
            for (ResolvedBranch rb : world.resolvedBranchesOf(lid)) {
                if (!witnessKey.equals(rb.branch().recipeKey())) {
                    continue;
                }
                ChannelEval eval = evaluateBranchChannels(rb.requiredChannels(), world, policy, selfBootstrapBlockedChannels);
                if (eval.admissible) {
                    return new PendingAction(
                        ActionKind.mainBranch,
                        rb.branch().recipeKey(),
                        rb.branch().systemId(),
                        rb.branch().evidenceTier(),
                        lr.consumedInputs(),
                        lr.outputs(),
                        rb.requiredChannels(),
                        eval.unowned,
                        rb.pinned(),
                        rb.preferredSystem(),
                        rb.branch().durationTicks(),
                        rb.branch().energyFe(),
                        false,
                        List.of(),
                        0.0
                    );
                }
            }
        }
        for (VariantStarEdge edge : world.variantStarProducersOf(globalRes)) {
            for (RecipeBranch br : edge.branches()) {
                if (!witnessKey.equals(br.recipeKey())) {
                    continue;
                }
                List<ConsumedInputSlot> fullInputs = new ArrayList<>(1 + edge.modifierInputs().size());
                fullInputs.add(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{edge.canonicalBaseResourceId()},
                        edge.baseAmount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                fullInputs.addAll(edge.modifierInputs());
                if (hasForbiddenInput(fullInputs, policy.forbiddenInputGlobalResIds())) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (eval.admissible) {
                    return new PendingAction(
                        ActionKind.variantStar,
                        br.recipeKey(),
                        br.systemId(),
                        br.evidenceTier(),
                        fullInputs,
                        List.of(new OutputSlot(edge.targetResourceId(), edge.outputAmount(), 1.0f)),
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(br.recipeKey()),
                        world.profile().preferredSystems().contains(br.systemId()),
                        br.durationTicks(),
                        br.energyFe(),
                        false,
                        List.of(),
                        0.0
                    );
                }
            }
        }
        List<FlattenedUnpackPath> unpacks = flattenedUnpacksByTarget.get(globalRes);
        if (unpacks != null) {
            for (FlattenedUnpackPath path : unpacks) {
                if (witnessKey.equals(path.firstRecipeKey)) {
                    return new PendingAction(
                        ActionKind.packingStockUnpack,
                        path.firstRecipeKey,
                        path.firstSystemId,
                        RecipeEvidenceTier.tierA,
                        List.of(
                            new ConsumedInputSlot(
                                Optional.empty(),
                                new int[]{path.sourceGlobalResId},
                                path.sourceAmount,
                                SlotMatchMode.identity,
                                Optional.empty()
                            )
                        ),
                        List.of(new OutputSlot(path.targetGlobalResId, path.targetAmount, 1.0f)),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        0L,
                        0L,
                        true,
                        path.edges,
                        0.05
                    );
                }
            }
        }
        for (PackingEdge pe : world.activeExternalUnpackProducersOf(globalRes)) {
            RawRecipe rec = pe.recipe();
            if (witnessKey.equals(rec.key()) && !policy.forbiddenInputGlobalResIds().contains(pe.fromResourceId())) {
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (eval.admissible) {
                    return new PendingAction(
                        ActionKind.externalPackingUnpack,
                        rec.key(),
                        rec.systemId(),
                        rec.evidenceTier(),
                        List.of(
                            new ConsumedInputSlot(
                                Optional.empty(),
                                new int[]{pe.fromResourceId()},
                                pe.fromAmount(),
                                SlotMatchMode.identity,
                                Optional.empty()
                            )
                        ),
                        List.of(new OutputSlot(pe.toResourceId(), pe.toAmount(), 1.0f)),
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(rec.key()),
                        world.profile().preferredSystems().contains(rec.systemId()),
                        rec.durationTicks(),
                        rec.energyFe(),
                        false,
                        List.of(),
                        0.0
                    );
                }
            }
        }
        for (RawRecipe rec : world.activeOptInExoticProducersOf(globalRes)) {
            if (witnessKey.equals(rec.key()) && !hasForbiddenInput(rec.consumedInputs(), policy.forbiddenInputGlobalResIds())) {
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                ChannelEval eval = evaluateBranchChannels(reqs, world, policy, selfBootstrapBlockedChannels);
                if (eval.admissible) {
                    return new PendingAction(
                        ActionKind.optInExotic,
                        rec.key(),
                        rec.systemId(),
                        rec.evidenceTier(),
                        rec.consumedInputs(),
                        rec.outputs(),
                        reqs,
                        eval.unowned,
                        world.profile().pinnedRecipes().contains(rec.key()),
                        world.profile().preferredSystems().contains(rec.systemId()),
                        rec.durationTicks(),
                        rec.energyFe(),
                        false,
                        List.of(),
                        0.0
                    );
                }
            }
        }
        return null;
    }

    private static List<PendingAction> selectTopBranches(
        List<PendingAction> raw,
        boolean isExplicitTarget,
        boolean aggressiveCostPruning,
        @Nullable CompiledRecipeKey acyclicWitnessKey
    ) {
        if (raw.size() <= 1) {
            return raw;
        }
        int limit = isExplicitTarget
                ? maxBranchesPerTargetResource
                : (aggressiveCostPruning ? maxBranchesPerIntermediateResource : 16);
        // Rank primarily by honest rankScore (which already includes both promoted-vs-unpromoted input costs
        // AND honest unowned channel setup cost) while reserving diversity slots for distinct systems & owned branches.
        raw.sort(
            Comparator.<PendingAction>comparingInt(a -> a.pinned ? 0 : 1)
                    .thenComparingDouble(a -> a.rankScore)
                    .thenComparingInt(a -> a.unownedChannels.isEmpty() ? 0 : 1)
                    .thenComparing(a -> a.recipeKey)
        );

        double bestRank = Double.POSITIVE_INFINITY;
        int bestUnownedCount = Integer.MAX_VALUE;
        for (PendingAction pa : raw) {
            if (!pa.pinned && pa.rankScore < bestRank) {
                bestRank = pa.rankScore;
                bestUnownedCount = pa.unownedChannels.size();
            }
        }
        double costCutoff = Double.isFinite(bestRank)
                ? Math.max(intermediateCostPruningFloor, bestRank * intermediateCostPruningRatio)
                : Double.POSITIVE_INFINITY;

        List<PendingAction> kept = new ArrayList<>(Math.min(raw.size(), limit + 1));
        Set<Namespace> seenSystems = new LinkedHashSet<>();
        Map<SameChannelSig, Double> bestRankBySameChannel = new LinkedHashMap<>();
        int ownedReserved = 0;
        int reserveTail = isExplicitTarget ? 6 : 3;
        boolean witnessKept = acyclicWitnessKey == null;
        PendingAction witnessCandidate = null;
        for (PendingAction pa : raw) {
            boolean isWitness = acyclicWitnessKey != null && acyclicWitnessKey.equals(pa.recipeKey);
            if (isWitness && witnessCandidate == null) {
                witnessCandidate = pa;
            }
            if (kept.size() >= limit) {
                if (witnessKept) {
                    break;
                }
                continue;
            }
            SameChannelSig chSig = sameChannelSignature(pa);
            Double sameSigBest = bestRankBySameChannel.get(chSig);
            if (aggressiveCostPruning
                    && !pa.pinned
                    && !isWitness
                    && !pa.stockOnlyOverlay
                    && sameSigBest != null
                    && pa.rankScore > Math.max(sameChannelDominanceFloor, sameSigBest * sameChannelDominanceRatio)) {
                continue;
            }
            // For intermediate resources, prune wildly dominated high-cost branches (e.g. >10x cost modded detours)
            // unless pinned, acyclic witness, stock-only, or requiring strictly fewer unowned channels than the best branch.
            if (aggressiveCostPruning
                    && !isExplicitTarget
                    && !pa.pinned
                    && !isWitness
                    && !pa.stockOnlyOverlay
                    && kept.size() >= 2
                    && pa.rankScore > costCutoff
                    && pa.unownedChannels.size() >= bestUnownedCount) {
                continue;
            }
            if (pa.pinned || isWitness || kept.size() < limit - reserveTail) {
                kept.add(pa);
                if (isWitness) {
                    witnessKept = true;
                }
                seenSystems.add(pa.systemId);
                bestRankBySameChannel.putIfAbsent(chSig, pa.rankScore);
            } else if (seenSystems.add(pa.systemId)) {
                kept.add(pa);
                seenSystems.add(pa.systemId);
                bestRankBySameChannel.putIfAbsent(chSig, pa.rankScore);
            } else if (pa.unownedChannels.isEmpty() && ownedReserved < 2) {
                kept.add(pa);
                bestRankBySameChannel.putIfAbsent(chSig, pa.rankScore);
                ownedReserved++;
            }
        }
        if (!witnessKept && witnessCandidate != null) {
            kept.add(witnessCandidate);
        }
        return kept;
    }

    private record SameChannelSig(Namespace systemId, Set<ChannelKey> channelKeys) {}

    private static SameChannelSig sameChannelSignature(PendingAction pa) {
        if (pa.requiredChannels.isEmpty()) {
            return new SameChannelSig(pa.systemId, Set.of());
        }
        Set<ChannelKey> keys = new LinkedHashSet<>(pa.requiredChannels.size() * 2);
        for (ReusableChannel ch : pa.requiredChannels) {
            keys.add(ch.key());
        }
        return new SameChannelSig(pa.systemId, keys);
    }

    private static int[] selectReachableCandidates(
        ConsumedInputSlot slot,
        ResolvedWorldView world,
        ConePolicy policy,
        int requiredWitnessCandGlobalId
    ) {
        int[] rawCands = slot.candidateResourceIds();
        if (rawCands.length == 1) {
            int cid = rawCands[0];
            if (policy.forbiddenInputGlobalResIds().contains(cid)) {
                return new int[0];
            }
            return rawCands;
        }
        // Check explicit user tag preference so it is always preserved when reachable.
        int preferredGlobal = -1;
        if (slot.tag().isPresent()) {
            ComponentStackKey prefKey = world.profile().preferredTagMembers().get(slot.tag().get());
            if (prefKey != null) {
                preferredGlobal = world.graph().resourceIdOf(prefKey);
            }
        }

        IntArrayList stocked = new IntArrayList(4);
        IntArrayList promotedBases = new IntArrayList(4);
        IntArrayList implicitBases = new IntArrayList(4);
        IntArrayList craftables = new IntArrayList(Math.min(rawCands.length, 16));
        boolean hasPreferred = false;
        double bestLeafCost = Double.POSITIVE_INFINITY;

        for (int cid : rawCands) {
            if (policy.forbiddenInputGlobalResIds().contains(cid)) {
                continue;
            }
            ResourceStatus st = world.resourceStatus(cid);
            long stk = stockOf(cid, world, policy);
            if (stk > 0L) {
                stocked.add(cid);
                bestLeafCost = 0.0;
                if (cid == preferredGlobal) {
                    hasPreferred = true;
                }
                continue;
            }
            if (st.explicitlyPromotedBase()) {
                promotedBases.add(cid);
                if (st.estimatedUnitCost() < bestLeafCost) {
                    bestLeafCost = st.estimatedUnitCost();
                }
                if (cid == preferredGlobal) {
                    hasPreferred = true;
                }
                continue;
            }
            if (st.baseSource()) {
                implicitBases.add(cid);
                if (st.estimatedUnitCost() < bestLeafCost) {
                    bestLeafCost = st.estimatedUnitCost();
                }
                if (cid == preferredGlobal) {
                    hasPreferred = true;
                }
                continue;
            }
            if (st.craftable()) {
                if (!policy.allowUnownedChannels() && !hasDirectAdmissibleProducer(cid, world, policy)) {
                    continue;
                }
                craftables.add(cid);
                if (cid == preferredGlobal) {
                    hasPreferred = true;
                }
            }
        }

        IntOpenHashSet selected = new IntOpenHashSet(12);
        if (hasPreferred && preferredGlobal >= 0) {
            selected.add(preferredGlobal);
        }
        // Keep stocked items (terminal stock uses) and promoted base leaves (terminal leaves, zero expansion cost).
        addTopByCost(stocked, 6, world, selected);
        addTopByCost(promotedBases, 6, world, selected);

        boolean hasCheapLeaf = !stocked.isEmpty() || !promotedBases.isEmpty();
        if (hasCheapLeaf) {
            // Tag already has stocked or explicitly promoted base members (e.g. #c:cobblestones -> cobblestone).
            // Only expand at most 1 craftable alternative if it is strictly cheaper than the leaf cost!
            if (!craftables.isEmpty() && bestLeafCost > 0.0) {
                sortByEstCost(craftables, world);
                double strictBeatBound = policy.aggressiveCostPruning() ? bestLeafCost * 0.9 : Math.max(2.0, bestLeafCost * 1.5);
                int maxExtra = policy.aggressiveCostPruning() ? 1 : 2;
                int added = 0;
                for (int i = 0; i < craftables.size() && added < maxExtra; i++) {
                    int cid = craftables.getInt(i);
                    if (world.resourceStatus(cid).estimatedUnitCost() < strictBeatBound && selected.add(cid)) {
                        added++;
                    }
                }
            }
        } else {
            // No stocked or promoted base in this tag (e.g. #minecraft:planks): keep cheapest craftables
            // plus owned-channel craftables (so owned-only alternatives aren't starved) and implicit leaves.
            if (!craftables.isEmpty()) {
                sortByEstCost(craftables, world);
                int maxAny = policy.aggressiveCostPruning() ? 3 : 6;
                int maxOwned = policy.aggressiveCostPruning() ? 1 : 3;
                double bestCraftCost = world.resourceStatus(craftables.getInt(0)).estimatedUnitCost();
                double craftCutoff = policy.aggressiveCostPruning()
                        ? Math.max(1.5, bestCraftCost * 2.0)
                        : Double.POSITIVE_INFINITY;
                int addedAny = 0;
                int addedOwned = 0;
                for (int i = 0; i < craftables.size() && (addedAny < maxAny || addedOwned < maxOwned); i++) {
                    int cid = craftables.getInt(i);
                    double cCost = world.resourceStatus(cid).estimatedUnitCost();
                    boolean isOwned = hasDirectOwnedProducer(cid, world);
                    if (addedAny < maxAny && (addedAny == 0 || cCost <= craftCutoff)) {
                        if (selected.add(cid)) {
                            addedAny++;
                        }
                        if (isOwned) {
                            addedOwned++;
                        }
                    } else if (addedOwned < maxOwned && isOwned) {
                        if (selected.add(cid)) {
                            addedOwned++;
                        }
                    }
                }
            }
            addTopByCost(implicitBases, policy.aggressiveCostPruning() ? 2 : 4, world, selected);
        }

        if (requiredWitnessCandGlobalId >= 0
                && !policy.forbiddenInputGlobalResIds().contains(requiredWitnessCandGlobalId)
                && Arrays.binarySearch(rawCands, requiredWitnessCandGlobalId) >= 0) {
            selected.add(requiredWitnessCandGlobalId);
        }
        int[] out = selected.toIntArray();
        Arrays.sort(out);
        return out;
    }

    private static void addTopByCost(
        IntArrayList list,
        int maxCount,
        ResolvedWorldView world,
        IntOpenHashSet sink
    ) {
        if (list.isEmpty()) {
            return;
        }
        if (list.size() > maxCount) {
            sortByEstCost(list, world);
        }
        int limit = Math.min(maxCount, list.size());
        for (int i = 0; i < limit; i++) {
            sink.add(list.getInt(i));
        }
    }

    private static void sortByEstCost(IntArrayList list, ResolvedWorldView world) {
        int[] arr = list.elements();
        int n = list.size();
        // Fast insertion sort for tiny lists, otherwise boxed sort.
        if (n <= 16) {
            for (int i = 1; i < n; i++) {
                int key = arr[i];
                double kc = world.resourceStatus(key).estimatedUnitCost();
                int j = i - 1;
                while (j >= 0) {
                    int prev = arr[j];
                    double pc = world.resourceStatus(prev).estimatedUnitCost();
                    if (pc < kc || (pc == kc && prev <= key)) {
                        break;
                    }
                    arr[j + 1] = prev;
                    j--;
                }
                arr[j + 1] = key;
            }
            return;
        }
        Integer[] boxed = new Integer[n];
        for (int i = 0; i < n; i++) {
            boxed[i] = arr[i];
        }
        Arrays.sort(
            boxed,
            Comparator.<Integer>comparingDouble(cid -> world.resourceStatus(cid).estimatedUnitCost())
                    .thenComparingInt(Integer::intValue)
        );
        for (int i = 0; i < n; i++) {
            arr[i] = boxed[i];
        }
    }

    private static boolean hasDirectOwnedProducer(int globalResId, ResolvedWorldView world) {
        for (int lid : world.graph().mainPrimaryProducersOf(globalResId)) {
            for (ResolvedBranch rb : world.resolvedBranchesOf(lid)) {
                if (rb.allChannelsOwned()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasDirectAdmissibleProducer(int globalResId, ResolvedWorldView world, ConePolicy policy) {
        PurifiedRecipeGraph graph = world.graph();
        for (int lid : graph.mainPrimaryProducersOf(globalResId)) {
            for (ResolvedBranch rb : world.resolvedBranchesOf(lid)) {
                if (policy.maskedRecipes().contains(rb.branch().recipeKey())) {
                    continue;
                }
                if (evaluateBranchChannels(rb.requiredChannels(), world, policy, Set.of()).admissible) {
                    return true;
                }
            }
        }
        for (VariantStarEdge edge : world.variantStarProducersOf(globalResId)) {
            for (RecipeBranch br : edge.branches()) {
                if (policy.maskedRecipes().contains(br.recipeKey())) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                if (evaluateBranchChannels(reqs, world, policy, Set.of()).admissible) {
                    return true;
                }
            }
        }
        return !world.activeStockUnpackProducersOf(globalResId).isEmpty()
                || !world.activeStockWakeupProducersOf(globalResId).isEmpty();
    }

    private static double estimateActionRank(
        List<ConsumedInputSlot> inputs,
        List<ReusableChannel> unowned,
        boolean pinned,
        ResolvedWorldView world
    ) {
        double score = pinned ? -1000.0 : 0.0;
        Set<ChannelKey> combinedPrereqs = null;
        for (ConsumedInputSlot in : inputs) {
            double best = Double.POSITIVE_INFINITY;
            int bestCid = -1;
            for (int cid : in.candidateResourceIds()) {
                double c = world.resourceStatus(cid).estimatedUnitCost();
                if (c < best) {
                    best = c;
                    bestCid = cid;
                }
            }
            if (Double.isFinite(best)) {
                score += best * in.amount();
                if (bestCid >= 0) {
                    Set<ChannelKey> inPrereqs = world.estimatedPrereqChannelsOf(bestCid);
                    if (!inPrereqs.isEmpty()) {
                        if (combinedPrereqs == null) {
                            combinedPrereqs = new LinkedHashSet<>(inPrereqs);
                        } else {
                            combinedPrereqs.addAll(inPrereqs);
                        }
                    }
                }
            } else {
                score += 100.0;
            }
        }
        if (!unowned.isEmpty()) {
            if (combinedPrereqs == null) {
                combinedPrereqs = new LinkedHashSet<>(unowned.size() * 2);
            }
            for (ReusableChannel ch : unowned) {
                combinedPrereqs.add(ch.key());
            }
        }
        if (combinedPrereqs != null && !combinedPrereqs.isEmpty()) {
            score += world.computeDeduplicatedChannelSetBuildCost(combinedPrereqs);
        }
        return score;
    }

    private static List<ReusableChannel> extractChannelsFromBranch(PurifiedRecipeGraph graph, RecipeBranch br) {
        List<ReusableChannel> out = new ArrayList<>(1 + br.channelSlots().size());
        if (!br.handCraftable() && !br.compatibleMachines().isEmpty()) {
            out.add(
                new MachineChannel(
                    br.machineCapability(),
                    br.compatibleMachines(),
                    new ChannelDemandSpec(1L, br.durationTicks(), 1)
                )
            );
        }
        for (ChannelSlot slot : br.channelSlots()) {
            ReusableChannel ch = toChannel(graph, slot, br.durationTicks());
            if (ch != null) {
                out.add(ch);
            }
        }
        return List.copyOf(out);
    }

    private static List<ReusableChannel> extractChannelsFromRawRecipe(PurifiedRecipeGraph graph, RawRecipe rec) {
        List<ReusableChannel> out = new ArrayList<>(1 + rec.channelSlots().size());
        if (!rec.handCraftable() && !rec.compatibleMachines().isEmpty()) {
            out.add(
                new MachineChannel(
                    rec.machineCapability(),
                    rec.compatibleMachines(),
                    new ChannelDemandSpec(1L, rec.durationTicks(), 1)
                )
            );
        }
        for (ChannelSlot slot : rec.channelSlots()) {
            ReusableChannel ch = toChannel(graph, slot, rec.durationTicks());
            if (ch != null) {
                out.add(ch);
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable ReusableChannel toChannel(PurifiedRecipeGraph graph, ChannelSlot slot, long durationTicks) {
        int[] ids = slot.candidateResourceIds();
        if (ids.length == 0) {
            return null;
        }
        List<ComponentStackKey> cands = new ArrayList<>(ids.length);
        for (int cid : ids) {
            cands.add(graph.resourceOf(cid));
        }
        ChannelDemandSpec spec = new ChannelDemandSpec(slot.requiredCount(), durationTicks, 1);
        return switch (slot.kind()) {
            case catalyst -> new CatalystChannel(
                slot.tag(),
                cands,
                slot.durabilityCostPerBatch(),
                slot.maxDurability(),
                spec,
                slot.matchMode()
            );
            case container -> new ContainerChannel(cands.get(0), spec, slot.matchMode());
            case seed -> new SeedChannel(cands.get(0), slot.requiredCount(), spec);
        };
    }

    private static boolean hasForbiddenInput(List<ConsumedInputSlot> inputs, IntOpenHashSet forbidden) {
        if (forbidden.isEmpty()) {
            return false;
        }
        for (ConsumedInputSlot in : inputs) {
            boolean anyAllowed = false;
            for (int cid : in.candidateResourceIds()) {
                if (!forbidden.contains(cid)) {
                    anyAllowed = true;
                    break;
                }
            }
            if (!anyAllowed) {
                return true;
            }
        }
        return false;
    }

    private static boolean allInputsCoveredByStock(
        List<ConsumedInputSlot> inputs,
        ResolvedWorldView world,
        ConePolicy policy
    ) {
        if (inputs.isEmpty()) {
            return false;
        }
        for (ConsumedInputSlot in : inputs) {
            boolean ok = false;
            for (int cid : in.candidateResourceIds()) {
                if (stockOf(cid, world, policy) >= in.amount()) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static long stockOf(int globalResId, ResolvedWorldView world, ConePolicy policy) {
        Int2LongOpenHashMap override = policy.stockOverride();
        if (override != null) {
            return Math.max(0L, override.getOrDefault(globalResId, 0L));
        }
        return world.resourceStatus(globalResId).stockAmount();
    }

    private static void internLocal(
        int globalResId,
        IntArrayList globalResList,
        Int2IntOpenHashMap globalToLocal,
        ArrayDeque<Integer> expandQueue,
        IntOpenHashSet expandedGlobal
    ) {
        if (!globalToLocal.containsKey(globalResId)) {
            int localId = globalResList.size();
            globalResList.add(globalResId);
            globalToLocal.put(globalResId, localId);
        }
        if (expandedGlobal.add(globalResId)) {
            expandQueue.add(globalResId);
        }
    }

    private static void internLocalNoExpand(
        int globalResId,
        IntArrayList globalResList,
        Int2IntOpenHashMap globalToLocal
    ) {
        if (!globalToLocal.containsKey(globalResId)) {
            int localId = globalResList.size();
            globalResList.add(globalResId);
            globalToLocal.put(globalResId, localId);
        }
    }

    private static long gcd(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return Math.max(1L, x);
    }

    private static long safeMul(long a, long b) {
        if (a <= 0L || b <= 0L) return 0L;
        if (a > Long.MAX_VALUE / b) return -1L;
        return a * b;
    }

    private record PendingAction(
        ActionKind kind,
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        RecipeEvidenceTier evidenceTier,
        List<ConsumedInputSlot> consumedInputs,
        List<OutputSlot> outputs,
        List<ReusableChannel> requiredChannels,
        List<ReusableChannel> unownedChannels,
        boolean pinned,
        boolean preferredSystem,
        long durationTicks,
        long energyFe,
        boolean stockOnlyOverlay,
        List<PackingEdge> stockUnpackChain,
        double rankScore
    ) {
        boolean isSlotStockOnly(int slotIndex) {
            if (!stockOnlyOverlay) {
                return false;
            }
            if (kind == ActionKind.stockVariantConvert) {
                return slotIndex == 0;
            }
            return true;
        }
    }
}
