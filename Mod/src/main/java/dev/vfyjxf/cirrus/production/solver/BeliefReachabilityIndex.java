package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Belief-projected quotient index, monotone forward reachability, and Tarjan minimal unreachable
 * source-SCC root-cause extractor.
 *
 * <p>Eliminates 1-hop/2-hop world-drop guesses: whenever a target is unreachable under the active
 * belief snapshot, {@link #extractMinimalUnreachableSourceSccs} computes the exact zero-in-degree
 * strongly connected components of the target-relevant unreachable subgraph.
 */
public final class BeliefReachabilityIndex {

    public static List<String> wormholeIdsOfRecipe(AnalyzedProductionModel model, int quotientRecipeId) {
        return ModelReachabilityTables.of(model).wormholeIdsByRecipe.getOrDefault(quotientRecipeId, List.of());
    }

    static int resolveResourceIdWithIdentityFallback(RecipeUniverse universe, StackKey key) {
        int resId = universe.resourceIdOf(key);
        if (resId < 0 && key.hasExtraComponents()) {
            resId = universe.resourceIdOf(key.toIdentity());
        }
        return resId;
    }

    private static final double offlineNaturalRootCost = 1.5;
    private static final double playerConfirmedWorldCost = 1.0;
    private static final double baseSupplyWorldCost = 0.05;

    /** Model-level base empty-belief reachability cache so fresh sessions delta-patch in <1ms. */
    private static final Map<AnalyzedProductionModel, BeliefReachabilityIndex> baseEmptyCache = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<AnalyzedProductionModel, BeliefReachabilityIndex> baseEmptyNoSalvageCache = Collections.synchronizedMap(new WeakHashMap<>());

    private final boolean allowStockOnlySalvage;

    record MinimalUnreachableScc(int[] memberClasses, boolean facilityOnly) {}

    record UnreachableBoundary(
        List<MinimalUnreachableScc> minimalSourceSccs,
        Set<String> unblockingWormholeIds,
        IntOpenHashSet unreachableClasses,
        IntOpenHashSet facilityOnlyClasses
    ) {}

    /**
     * Strictly acyclic forward-reachability witness certifying a complete, truncation-free
     * feasible skeleton from world sources / owned stock / generators to every reachable class.
     */
    record ReachabilityWitness(
        boolean[] reachable,
        int[] witnessRecipe,
        int[] witnessBranch,
        int[] witnessFacility,
        int[] witnessHubMember,
        boolean[] hubReachable,
        boolean[] recEligible,
        int[] unsatisfiedSlots,
        int[] recFreeBranchIdx,
        boolean[] recFired,
        int[] reachRank,
        int nextReachRank
    ) {}

    private final AnalyzedProductionModel model;
    private final QuotientGraph graph;
    private final RecipeUniverse universe;
    private final ProductionBeliefSnapshot belief;
    private final ModelReachabilityTables tables;

    /** Canonical macro-unit divisor per class: memberLatticeMultipliers[0] * unitDivisor. */
    private final double[] macroLatticeScale;
    private final long[] ownedStockLattice;
    private final int[] ownedFacilityCount;
    private final boolean[] worldSourceClass;
    private final double[] worldAcquisitionCost;
    private final boolean[] blockedWorldClass;
    private final boolean[] bannedClass;
    private final boolean[] baseSupplyClass;
    private final boolean[] preferredResourceClass;
    private final Set<String> bannedEcosystems;
    private final Set<CompiledRecipeKey> hardPinnedRecipeKeys;
    private final Int2ObjectOpenHashMap<CompiledRecipeKey> explicitPinByClass;
    private final boolean[] hasPinnedProducerClass;
    private final boolean[] recipeHasHardPin;
    private final boolean[] disabledWormholeBackedClass;

    /** Maps quotient recipe ID -> covering detected wormhole IDs (empty if not wormhole). */
    private final Map<Integer, List<String>> wormholeIdsByRecipe;
    private final boolean[] wormholeEnabledRecipe;

    /** Maps quotient class ID -> mandatory breeder SCC index, or -1 if none. */
    private final int[] breederSccByClass;

    /** Reachability witnesses under currently enabled beliefs (steady witness computed lazily). */
    private final ReachabilityWitness transientWitness;
    private @Nullable ReachabilityWitness steadyWitness;
    private final long reachabilityMicros;

    public BeliefReachabilityIndex(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        boolean allowStockOnlySalvage
    ) {
        this.model = Objects.requireNonNull(model, "model");
        this.graph = model.quotientGraph();
        this.universe = model.universe();
        this.belief = Objects.requireNonNull(belief, "belief");
        this.allowStockOnlySalvage = allowStockOnlySalvage;
        long t0 = System.nanoTime();

        this.tables = ModelReachabilityTables.of(model);
        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();

        this.macroLatticeScale = tables.macroLatticeScale;

        // 1. Project owned stock and facilities onto quotient classes.
        this.ownedStockLattice = new long[classCount];
        for (Map.Entry<StackKey, Long> e : belief.ownedStock().entrySet()) {
            long amt = e.getValue();
            if (amt <= 0L) {
                continue;
            }
            int resId = resolveResourceIdWithIdentityFallback(universe, e.getKey());
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                long mult = graph.latticeMultiplierOfResource(resId);
                long add;
                try {
                    add = Math.multiplyExact(amt, mult);
                } catch (ArithmeticException ex) {
                    add = Long.MAX_VALUE / 4L;
                }
                ownedStockLattice[cid] = saturatingAdd(ownedStockLattice[cid], add);
            }
        }

        this.ownedFacilityCount = new int[classCount];
        for (Map.Entry<StackKey, Integer> e : belief.ownedFacilityCounts().entrySet()) {
            int cnt = e.getValue();
            if (cnt <= 0) {
                continue;
            }
            int resId = resolveResourceIdWithIdentityFallback(universe, e.getKey());
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                ownedFacilityCount[cid] = Math.max(ownedFacilityCount[cid], cnt);
            }
        }
        // Any machine/catalyst held in owned stock also unlocks its facility count.
        for (Map.Entry<StackKey, Long> e : belief.ownedStock().entrySet()) {
            long amt = e.getValue();
            if (amt <= 0L) {
                continue;
            }
            int resId = resolveResourceIdWithIdentityFallback(universe, e.getKey());
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                int stockCount = amt > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) amt;
                ownedFacilityCount[cid] = Math.max(ownedFacilityCount[cid], stockCount);
            }
        }
        // In-world facilities from authoritative WorldTruthSnapshot are available with 0 build cost.
        WorldTruthSnapshot worldTruth = universe.worldTruth();
        for (StackKey inWorldFac : worldTruth.inWorldFacilities()) {
            int resId = resolveResourceIdWithIdentityFallback(universe, inWorldFac);
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                ownedFacilityCount[cid] = Math.max(ownedFacilityCount[cid], 1);
            }
        }

        // 2. Reuse precomputed wormhole index and check enabled status.
        this.wormholeIdsByRecipe = tables.wormholeIdsByRecipe;
        this.wormholeEnabledRecipe = new boolean[recipeCount];
        Set<String> enabledWh = belief.enabledWormholeIds();
        if (!enabledWh.isEmpty()) {
            for (Map.Entry<Integer, List<String>> e : wormholeIdsByRecipe.entrySet()) {
                for (String whId : e.getValue()) {
                    if (enabledWh.contains(whId)) {
                        wormholeEnabledRecipe[e.getKey()] = true;
                        break;
                    }
                }
            }
        }

        // 3. Reuse precomputed mandatory breeder SCC index.
        this.breederSccByClass = tables.breederSccByClass;

        // 4. Compute banned classes, hard-pinned producer classes, and world-acquirable sources.
        this.bannedClass = new boolean[classCount];
        this.baseSupplyClass = new boolean[classCount];
        this.preferredResourceClass = new boolean[classCount];
        Set<String> bannedEco = new LinkedHashSet<>();
        for (Map.Entry<String, EcosystemStance> ee : belief.ecosystemStances().entrySet()) {
            if (ee.getValue() == EcosystemStance.banned) {
                bannedEco.add(ee.getKey());
            }
        }
        this.bannedEcosystems = bannedEco.isEmpty() ? Set.of() : Collections.unmodifiableSet(bannedEco);
        for (StackKey key : belief.preferredResources()) {
            int resId = resolveResourceIdWithIdentityFallback(universe, key);
            if (resId >= 0) {
                preferredResourceClass[graph.classIdOfResource(resId)] = true;
            }
        }
        for (StackKey key : belief.bannedResources()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                bannedClass[cid] = true;
                ownedFacilityCount[cid] = 0;
            }
        }
        Set<CompiledRecipeKey> hardPins = new LinkedHashSet<>(belief.pinnedRecipes());
        hardPins.addAll(belief.pinnedResourceRecipes().values());
        this.hardPinnedRecipeKeys = Collections.unmodifiableSet(hardPins);
        Int2ObjectOpenHashMap<CompiledRecipeKey> explicitPins = new Int2ObjectOpenHashMap<>(
            Math.max(4, belief.pinnedResourceRecipes().size() * 2)
        );
        for (Map.Entry<StackKey, CompiledRecipeKey> e : belief.pinnedResourceRecipes().entrySet()) {
            int resId = universe.resourceIdOf(e.getKey());
            if (resId >= 0) {
                explicitPins.put(graph.classIdOfResource(resId), e.getValue());
            }
        }
        this.explicitPinByClass = explicitPins;
        this.hasPinnedProducerClass = new boolean[classCount];
        this.recipeHasHardPin = new boolean[recipeCount];
        if (!hardPinnedRecipeKeys.isEmpty()) {
            for (int rid = 0; rid < recipeCount; rid++) {
                QuotientRecipe qr = graph.recipeOf(rid);
                boolean matched = false;
                for (QuotientBranch br : qr.branches()) {
                    if (hardPinnedRecipeKeys.contains(br.key())) {
                        matched = true;
                        break;
                    }
                }
                if (matched) {
                    recipeHasHardPin[rid] = true;
                    if (!qr.outputs().isEmpty()) {
                        hasPinnedProducerClass[qr.outputs().getFirst().classId()] = true;
                    }
                }
            }
            for (Integer cid : explicitPinByClass.keySet()) {
                hasPinnedProducerClass[cid] = true;
            }
        }
        this.blockedWorldClass = new boolean[classCount];
        for (StackKey key : belief.blockedWorldSources()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                blockedWorldClass[graph.classIdOfResource(resId)] = true;
            }
        }
        // Hard-pinned outputs must be crafted via their pinned recipe rather than bypassed as world drops.
        for (int cid = 0; cid < classCount; cid++) {
            if (hasPinnedProducerClass[cid]) {
                blockedWorldClass[cid] = true;
            }
        }
        this.worldSourceClass = new boolean[classCount];
        this.worldAcquisitionCost = new double[classCount];
        Arrays.fill(this.worldAcquisitionCost, Double.POSITIVE_INFINITY);

        boolean hasWorldTruth = universe.metadataAvailability().hasWorldTruth()
                && !worldTruth.worldSources().isEmpty();
        boolean[] hasNonSelfCoreProducer = new boolean[classCount];
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!isRecipeBaseEligible(rid, false)) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                if (!recipeConsumesSingletonClass(qr, oc)) {
                    hasNonSelfCoreProducer[oc] = true;
                }
            }
        }

        // Secondary world-source admission (zero hardcoding):
        // 1. Primary sources (naturalFluid, blockDrop, and uncraftable mobDrop) are admitted in Pass 1.
        // 2. chestLoot and archaeologyOrGameplay are ONLY admitted when the class has ZERO eligible
        //    non-self core/generator producers (genuinely uncraftable artifacts like presses/saddles/elytra).
        //    Craftable processed goods found in dungeon chests (ingots, rods, plates, dusts, gears) are
        //    NEVER treated as free infinite world sources, even when an upstream raw ore is blocked!
        // 3. Craftable mobDrops (hasNonSelfCoreProducer == true) are held for Pass 2 and ONLY admitted
        //    when unreachable from Pass 1 AND all their non-self core producers depend on other mobDrop
        //    classes (e.g. mutual string <-> wool cycles, NEVER zombie -> iron_ingot or witch -> glass_bottle).
        boolean[] isMobDropClass = new boolean[classCount];
        boolean[] primaryWorldTruthClass = new boolean[classCount];
        double[] deferredMobDropCost = new double[classCount];
        Arrays.fill(deferredMobDropCost, Double.POSITIVE_INFINITY);
        boolean anyDeferredMobDrop = false;

        if (hasWorldTruth) {
            for (Map.Entry<StackKey, WorldSourceFact> e : worldTruth.worldSources().entrySet()) {
                WorldSourceKind kind = e.getValue().kind();
                if (kind == WorldSourceKind.naturalFluid || kind == WorldSourceKind.blockDrop) {
                    int resId = universe.resourceIdOf(e.getKey());
                    if (resId >= 0) {
                        int cid = graph.classIdOfResource(resId);
                        if (!blockedWorldClass[cid] && !bannedClass[cid]) {
                            primaryWorldTruthClass[cid] = true;
                        }
                    }
                }
            }
        }
        // Detect orphaned unified-away tag siblings purely from graph structure (ZERO hardcoding):
        // e.g. Almost Unified deletes recipes for mod-B's iron_gear / plate_aluminum / iron_dust while
        // keeping it inside #c:gears/iron or #c:plates/aluminum alongside craftable mod-A's unified item.
        // An orphaned sibling has:
        //   (1) no eligible core producer, (2) not a primary naturalFluid/blockDrop,
        //   (3) zero direct singleton consumers, (4) not a machine/catalyst facility, and
        //   (5) >= 1 pool hub, EVERY one of which already contains a craftable or primary-world sibling.
        boolean[] orphanedTagSibling = computeOrphanedTagSiblings(
            graph, tables, hasNonSelfCoreProducer, primaryWorldTruthClass
        );

        if (hasWorldTruth) {
            for (Map.Entry<StackKey, WorldSourceFact> e : worldTruth.worldSources().entrySet()) {
                int resId = universe.resourceIdOf(e.getKey());
                if (resId < 0) {
                    continue;
                }
                int cid = graph.classIdOfResource(resId);
                if (blockedWorldClass[cid] || bannedClass[cid]) {
                    continue;
                }
                WorldSourceFact fact = e.getValue();
                MonteCarloResourceEvidence mcEv = worldTruth.monteCarloEvidence().get(e.getKey());
                String dim = mcEv != null && mcEv.primaryDimension() != null && !mcEv.primaryDimension().isBlank()
                        ? mcEv.primaryDimension()
                        : "minecraft:overworld";
                Boolean domainDecision = belief.resolveWorldDomainAccess(dim, fact.kind());
                if (Boolean.FALSE.equals(domainDecision)) {
                    continue;
                }
                double cost = Math.max(0.5, worldTruth.effectiveDifficulty(e.getKey()));
                // Strongly discourage silently relying on unconfirmed rare/dimension-gated drops or
                // chest-loot artifacts when a normal overworld/craftable route exists (player
                // confirmation or explicit world-domain unlock overrides this immediately).
                boolean highRisk = fact.kind() == WorldSourceKind.chestLoot
                        || (mcEv != null && (mcEv.isDimensionGated() || mcEv.isRareOrLowConfidence()));
                if (highRisk) {
                    cost = Boolean.TRUE.equals(domainDecision)
                            ? Math.min(cost, playerConfirmedWorldCost * 1.5)
                            : Math.max(cost * 4.0, 250.0);
                }
                WorldSourceKind kind = fact.kind();
                if (kind == WorldSourceKind.mobDrop) {
                    isMobDropClass[cid] = true;
                }
                if (kind == WorldSourceKind.naturalFluid || kind == WorldSourceKind.blockDrop) {
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = Math.min(worldAcquisitionCost[cid], cost);
                } else if (!hasNonSelfCoreProducer[cid] && !orphanedTagSibling[cid]) {
                    // Genuinely uncraftable mob drop, chest artifact, or gameplay item (never an orphaned tag sibling).
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = Math.min(worldAcquisitionCost[cid], cost);
                } else if (kind == WorldSourceKind.mobDrop && !orphanedTagSibling[cid]) {
                    if (cost < deferredMobDropCost[cid]) {
                        deferredMobDropCost[cid] = cost;
                        anyDeferredMobDrop = true;
                    }
                }
                // Craftable chestLoot / archaeologyOrGameplay and orphaned unified tag siblings are
                // intentionally NEVER admitted: processed parts (gears, rods, plates, ingots, dusts)
                // must decompose cleanly through their craftable sibling down to raw ores/base materials.
            }
            // Also include strictly zero-producer singleton items that are NOT orphaned tag siblings
            // (so uncraftable raw materials / drops / multiblocks stay obtainable when LootTable pools are private).
            for (int cid = 0; cid < classCount; cid++) {
                if (!blockedWorldClass[cid]
                        && !bannedClass[cid]
                        && !worldSourceClass[cid]
                        && !orphanedTagSibling[cid]
                        && graph.classOf(cid).memberCount() == 1
                        && graph.producersOfClass(cid).length == 0) {
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = naturalRootCost(graph, universe, worldTruth, cid);
                }
            }
        } else {
            // Apply any partial runtime world-source facts (e.g. natural fluids / worldgen blocks)
            // first so they get their objective difficulty, then fill remaining natural pack roots
            // via Phase 1's Knuth root classification.
            for (Map.Entry<StackKey, WorldSourceFact> e : worldTruth.worldSources().entrySet()) {
                int resId = universe.resourceIdOf(e.getKey());
                if (resId < 0) {
                    continue;
                }
                int cid = graph.classIdOfResource(resId);
                if (blockedWorldClass[cid] || bannedClass[cid]) {
                    continue;
                }
                WorldSourceFact fact = e.getValue();
                MonteCarloResourceEvidence mcEv = worldTruth.monteCarloEvidence().get(e.getKey());
                String dim = mcEv != null && mcEv.primaryDimension() != null && !mcEv.primaryDimension().isBlank()
                        ? mcEv.primaryDimension()
                        : "minecraft:overworld";
                Boolean domainDecision = belief.resolveWorldDomainAccess(dim, fact.kind());
                if (Boolean.FALSE.equals(domainDecision)) {
                    continue;
                }
                double cost = Math.max(0.5, worldTruth.effectiveDifficulty(e.getKey()));
                boolean highRisk = fact.kind() == WorldSourceKind.chestLoot
                        || (mcEv != null && (mcEv.isDimensionGated() || mcEv.isRareOrLowConfidence()));
                if (highRisk) {
                    cost = Boolean.TRUE.equals(domainDecision)
                            ? Math.min(cost, playerConfirmedWorldCost * 1.5)
                            : Math.max(cost * 4.0, 250.0);
                }
                worldSourceClass[cid] = true;
                worldAcquisitionCost[cid] = Math.min(worldAcquisitionCost[cid], cost);
            }
            // Offline / partial-loot mode: classes with ZERO eligible non-self core/generator/
            // enabled-wormhole producers (and not orphaned unified tag siblings!) are natural pack roots,
            // whereas classes inside deadlocked closed producer cycles surface cleanly as SCC blockers.
            boolean[] knuthRoots = model.creationValues().rootClass();
            for (int cid = 0; cid < classCount; cid++) {
                if (!blockedWorldClass[cid]
                        && !bannedClass[cid]
                        && !worldSourceClass[cid]
                        && !orphanedTagSibling[cid]
                        && (!hasNonSelfCoreProducer[cid] || knuthRoots[cid])) {
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = naturalRootCost(graph, universe, worldTruth, cid);
                }
            }
        }
        // Player-confirmed world sources always apply (unless contradicted).
        for (StackKey key : belief.confirmedWorldSources()) {
            int resId = resolveResourceIdWithIdentityFallback(universe, key);
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                if (!blockedWorldClass[cid] && !bannedClass[cid]) {
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = Math.min(worldAcquisitionCost[cid], playerConfirmedWorldCost);
                }
            }
        }
        // Unbounded low-friction base supply boundaries terminate subtrees cleanly.
        for (StackKey key : belief.baseSupplyResources()) {
            int resId = resolveResourceIdWithIdentityFallback(universe, key);
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                if (!blockedWorldClass[cid] && !bannedClass[cid]) {
                    baseSupplyClass[cid] = true;
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = Math.min(worldAcquisitionCost[cid], baseSupplyWorldCost);
                }
            }
        }

        // 4a. One-way bulk-unpack world-cost floor: prevent unverified/synthetic world sources
        //     (e.g. giant_cobblestone -> 64 cobble, colored_redstone_block -> 9 redstone, or
        //     hostilenetworks predictions -> 16 iron_ingot) from undercutting direct acquisition
        //     or normal survival crafting via >1x unpack arbitrage!
        calibrateBulkUnpackWorldCostFloors();

        // 5. Compute monotone cost-tiered forward reachability witness for transient mode (steady is lazy).
        // Pass 2 admits deferred craftable mobDrops ONLY when unreachable from Pass 1 AND all of the
        // class's non-self core producers depend on other mobDrop classes (e.g. mutual string <-> wool
        // cycles), never for downstream smelted/processed goods like zombie -> iron_ingot.
        ReachabilityWitness witness = computeForwardReachability(true, allowStockOnlySalvage, Set.of(), null);
        if (anyDeferredMobDrop) {
            boolean[] pass1Reachable = witness.reachable();
            boolean admittedAnyMobCycle = false;
            for (int cid = 0; cid < classCount; cid++) {
                if (!worldSourceClass[cid]
                        && !pass1Reachable[cid]
                        && !orphanedTagSibling[cid]
                        && Double.isFinite(deferredMobDropCost[cid])
                        && allNonSelfCoreProducersConsumeMobDrop(cid, isMobDropClass)
                        && !allHubsAlreadyReachable(graph, cid, pass1Reachable)) {
                    worldSourceClass[cid] = true;
                    worldAcquisitionCost[cid] = deferredMobDropCost[cid];
                    admittedAnyMobCycle = true;
                }
            }
            if (admittedAnyMobCycle) {
                witness = computeForwardReachability(true, allowStockOnlySalvage, Set.of(), null);
            }
        }
        this.transientWitness = witness;

        // 4b. Identify classes backed ONLY by disabled wormhole infrastructure (0 eligible core producers).
        this.disabledWormholeBackedClass = new boolean[classCount];
        for (int cid = 0; cid < classCount; cid++) {
            if (worldSourceClass[cid] || bannedClass[cid] || hasPinnedProducerClass[cid]) {
                continue;
            }
            boolean hasDisabledWh = false;
            boolean hasEligibleCore = false;
            for (int rid : graph.producersOfClass(cid)) {
                RecipeRegime reg = model.regimeOf(rid);
                if (reg == RecipeRegime.wormholeInfrastructure && !wormholeEnabledRecipe[rid]) {
                    hasDisabledWh = true;
                } else if ((reg == RecipeRegime.core || reg == RecipeRegime.generator) && isRecipeBaseEligible(rid, false)) {
                    hasEligibleCore = true;
                    break;
                }
            }
            if (hasDisabledWh && !hasEligibleCore) {
                disabledWormholeBackedClass[cid] = true;
            }
        }

        this.reachabilityMicros = (System.nanoTime() - t0) / 1_000L;
    }

    /**
     * Pre-warms the model-invariant {@link ModelReachabilityTables} cache on the background compile
     * thread so the first interactive query pays zero table-construction latency.
     */
    public static void warmModelTables(AnalyzedProductionModel model) {
        ModelReachabilityTables.of(Objects.requireNonNull(model, "model"));
    }

    /**
     * Returns a reachability index for {@code (model, belief, allowStockOnlySalvage)}, accelerating
     * additive/local belief deltas over the model's cached empty-belief base snapshot.
     */
    public static BeliefReachabilityIndex forBelief(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        boolean allowStockOnlySalvage
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(belief, "belief");
        Map<AnalyzedProductionModel, BeliefReachabilityIndex> cache = allowStockOnlySalvage
                ? baseEmptyCache
                : baseEmptyNoSalvageCache;
        BeliefReachabilityIndex base = cache.get(model);
        if (base == null) {
            base = new BeliefReachabilityIndex(model, ProductionBeliefSnapshot.empty(), allowStockOnlySalvage);
            cache.put(model, base);
        }
        if (belief.equals(ProductionBeliefSnapshot.empty())) {
            return base;
        }
        return applyBeliefDelta(base, model, belief, allowStockOnlySalvage);
    }

    /**
     * Incremental belief-delta update over a previous {@link BeliefReachabilityIndex}:
     * <ul>
     *     <li><b>Cost/preference-only delta</b>: zero reachability work (&lt;0.02 ms).</li>
     *     <li><b>Purely additive delta</b> (confirm world source, add stock/facility, enable wormhole):
     *         {@code O(ΔE)} forward reachability extension (&lt;1 ms).</li>
     *     <li><b>Small subtractive delta</b> (ban resource/recipe, block world source): localized DRed
     *         invalidation + frontier re-derivation (&lt;2 ms), safely falling back to full rebuild if
     *         pins changed or &gt;25% of classes are invalidated.</li>
     * </ul>
     */
    public static BeliefReachabilityIndex applyBeliefDelta(
        @Nullable BeliefReachabilityIndex prev,
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot nextBelief,
        boolean allowStockOnlySalvage
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(nextBelief, "nextBelief");
        if (prev == null || prev.model != model || prev.allowStockOnlySalvage != allowStockOnlySalvage) {
            return forBelief(model, nextBelief, allowStockOnlySalvage);
        }
        ProductionBeliefSnapshot prevBelief = prev.belief;
        if (prevBelief.equals(nextBelief)) {
            return prev;
        }
        long t0 = System.nanoTime();

        // 1. Check whether reachability-affecting fields changed at all (cost/preference-only fast path!).
        boolean sameBannedEco = bannedEcosystemSet(prevBelief).equals(bannedEcosystemSet(nextBelief));
        boolean sameReachFields = sameBannedEco
                && prevBelief.ownedStock().equals(nextBelief.ownedStock())
                && prevBelief.ownedFacilityCounts().equals(nextBelief.ownedFacilityCounts())
                && prevBelief.baseSupplyResources().equals(nextBelief.baseSupplyResources())
                && prevBelief.confirmedWorldSources().equals(nextBelief.confirmedWorldSources())
                && prevBelief.blockedWorldSources().equals(nextBelief.blockedWorldSources())
                && prevBelief.bannedResources().equals(nextBelief.bannedResources())
                && prevBelief.enabledWormholeIds().equals(nextBelief.enabledWormholeIds())
                && prevBelief.worldDomainAccess().equals(nextBelief.worldDomainAccess())
                && prevBelief.pinnedRecipes().equals(nextBelief.pinnedRecipes())
                && prevBelief.pinnedResourceRecipes().equals(nextBelief.pinnedResourceRecipes())
                && prevBelief.bannedRecipes().equals(nextBelief.bannedRecipes());
        if (sameReachFields) {
            return new BeliefReachabilityIndex(
                prev,
                nextBelief,
                prev.ownedStockLattice,
                prev.ownedFacilityCount,
                prev.worldSourceClass,
                prev.worldAcquisitionCost,
                prev.blockedWorldClass,
                prev.bannedClass,
                prev.baseSupplyClass,
                projectPreferredResources(prev.graph, prev.universe, nextBelief),
                prev.bannedEcosystems,
                prev.wormholeEnabledRecipe,
                prev.disabledWormholeBackedClass,
                prev.transientWitness,
                (System.nanoTime() - t0) / 1_000L
            );
        }

        // Pin, world-domain, or banned-ecosystem changes alter reachability globally -> clean full rebuild.
        if (!sameBannedEco
                || !prevBelief.worldDomainAccess().equals(nextBelief.worldDomainAccess())
                || !prevBelief.pinnedRecipes().equals(nextBelief.pinnedRecipes())
                || !prevBelief.pinnedResourceRecipes().equals(nextBelief.pinnedResourceRecipes())) {
            return new BeliefReachabilityIndex(model, nextBelief, allowStockOnlySalvage);
        }

        // 2. Classify additive vs subtractive changes.
        boolean anySubtractiveWorld = !nextBelief.confirmedWorldSources().containsAll(prevBelief.confirmedWorldSources())
                || !nextBelief.baseSupplyResources().containsAll(prevBelief.baseSupplyResources())
                || !prevBelief.blockedWorldSources().equals(nextBelief.blockedWorldSources());
        boolean anySubtractiveBan = !prevBelief.bannedResources().equals(nextBelief.bannedResources())
                || !prevBelief.bannedRecipes().equals(nextBelief.bannedRecipes());
        boolean anyRemovedWormhole = !nextBelief.enabledWormholeIds().containsAll(prevBelief.enabledWormholeIds());
        boolean anyStockDecrease = hasLongMapDecrease(prevBelief.ownedStock(), nextBelief.ownedStock());
        boolean anyFacDecrease = hasIntMapDecrease(prevBelief.ownedFacilityCounts(), nextBelief.ownedFacilityCounts());

        // 2a. Purely Additive Overlay: O(ΔE) monotone extension!
        if (!anySubtractiveWorld && !anySubtractiveBan && !anyRemovedWormhole && !anyStockDecrease && !anyFacDecrease) {
            return applyPureAdditiveDelta(prev, nextBelief, allowStockOnlySalvage, t0);
        }

        // 2b. Localized DRed for small ban/block additions (no removals of bans/blocks, no stock/fac/wh decreases).
        boolean onlyAddedBansOrBlocks = !anyRemovedWormhole
                && !anyStockDecrease
                && !anyFacDecrease
                && nextBelief.confirmedWorldSources().containsAll(prevBelief.confirmedWorldSources())
                && nextBelief.blockedWorldSources().containsAll(prevBelief.blockedWorldSources())
                && nextBelief.bannedResources().containsAll(prevBelief.bannedResources())
                && nextBelief.bannedRecipes().containsAll(prevBelief.bannedRecipes())
                && prevBelief.ownedStock().equals(nextBelief.ownedStock())
                && prevBelief.ownedFacilityCounts().equals(nextBelief.ownedFacilityCounts())
                && prevBelief.baseSupplyResources().equals(nextBelief.baseSupplyResources())
                && prevBelief.confirmedWorldSources().equals(nextBelief.confirmedWorldSources())
                && prevBelief.enabledWormholeIds().equals(nextBelief.enabledWormholeIds());
        if (onlyAddedBansOrBlocks) {
            BeliefReachabilityIndex dred = tryApplyLocalizedDred(prev, nextBelief, allowStockOnlySalvage, t0);
            if (dred != null) {
                return dred;
            }
        }

        return new BeliefReachabilityIndex(model, nextBelief, allowStockOnlySalvage);
    }

    private BeliefReachabilityIndex(
        BeliefReachabilityIndex prev,
        ProductionBeliefSnapshot nextBelief,
        long[] ownedStockLattice,
        int[] ownedFacilityCount,
        boolean[] worldSourceClass,
        double[] worldAcquisitionCost,
        boolean[] blockedWorldClass,
        boolean[] bannedClass,
        boolean[] baseSupplyClass,
        boolean[] preferredResourceClass,
        Set<String> bannedEcosystems,
        boolean[] wormholeEnabledRecipe,
        boolean[] disabledWormholeBackedClass,
        ReachabilityWitness transientWitness,
        long reachabilityMicros
    ) {
        this.model = prev.model;
        this.graph = prev.graph;
        this.universe = prev.universe;
        this.belief = nextBelief;
        this.allowStockOnlySalvage = prev.allowStockOnlySalvage;
        this.tables = prev.tables;
        this.macroLatticeScale = prev.macroLatticeScale;
        this.ownedStockLattice = ownedStockLattice;
        this.ownedFacilityCount = ownedFacilityCount;
        this.worldSourceClass = worldSourceClass;
        this.worldAcquisitionCost = worldAcquisitionCost;
        this.blockedWorldClass = blockedWorldClass;
        this.bannedClass = bannedClass;
        this.baseSupplyClass = baseSupplyClass;
        this.preferredResourceClass = preferredResourceClass;
        this.bannedEcosystems = bannedEcosystems;
        this.hardPinnedRecipeKeys = prev.hardPinnedRecipeKeys;
        this.explicitPinByClass = prev.explicitPinByClass;
        this.hasPinnedProducerClass = prev.hasPinnedProducerClass;
        this.recipeHasHardPin = prev.recipeHasHardPin;
        this.disabledWormholeBackedClass = disabledWormholeBackedClass;
        this.wormholeIdsByRecipe = prev.wormholeIdsByRecipe;
        this.wormholeEnabledRecipe = wormholeEnabledRecipe;
        this.breederSccByClass = prev.breederSccByClass;
        this.transientWitness = transientWitness;
        this.reachabilityMicros = reachabilityMicros;
    }

    private static Set<String> bannedEcosystemSet(ProductionBeliefSnapshot belief) {
        if (belief.ecosystemStances().isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, EcosystemStance> e : belief.ecosystemStances().entrySet()) {
            if (e.getValue() == EcosystemStance.banned) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    private static boolean[] projectPreferredResources(
        QuotientGraph g,
        RecipeUniverse u,
        ProductionBeliefSnapshot belief
    ) {
        boolean[] pref = new boolean[g.classCount()];
        for (StackKey key : belief.preferredResources()) {
            int resId = resolveResourceIdWithIdentityFallback(u, key);
            if (resId >= 0) {
                pref[g.classIdOfResource(resId)] = true;
            }
        }
        return pref;
    }

    private static boolean hasLongMapDecrease(Map<StackKey, Long> prev, Map<StackKey, Long> next) {
        for (Map.Entry<StackKey, Long> e : prev.entrySet()) {
            long p = e.getValue();
            if (p <= 0L) {
                continue;
            }
            Long n = next.get(e.getKey());
            if (n == null || n < p) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasIntMapDecrease(Map<StackKey, Integer> prev, Map<StackKey, Integer> next) {
        for (Map.Entry<StackKey, Integer> e : prev.entrySet()) {
            int p = e.getValue();
            if (p <= 0) {
                continue;
            }
            Integer n = next.get(e.getKey());
            if (n == null || n < p) {
                return true;
            }
        }
        return false;
    }

    private static BeliefReachabilityIndex applyPureAdditiveDelta(
        BeliefReachabilityIndex prev,
        ProductionBeliefSnapshot nextBelief,
        boolean allowSalvage,
        long t0
    ) {
        QuotientGraph g = prev.graph;
        RecipeUniverse u = prev.universe;
        ProductionBeliefSnapshot prevBelief = prev.belief;

        long[] stock = prev.ownedStockLattice.clone();
        int[] facCount = prev.ownedFacilityCount.clone();
        boolean[] worldSrc = prev.worldSourceClass.clone();
        double[] worldCost = prev.worldAcquisitionCost.clone();
        boolean[] baseSup = prev.baseSupplyClass.clone();
        boolean[] prefRes = projectPreferredResources(g, u, nextBelief);
        boolean[] whEnabled = prev.wormholeEnabledRecipe.clone();
        boolean[] disWhBacked = prev.disabledWormholeBackedClass.clone();

        IntOpenHashSet newlyUnlockedSeeds = new IntOpenHashSet(16);
        IntOpenHashSet newlyOwnedFacs = new IntOpenHashSet(8);
        IntOpenHashSet newlyStockedClasses = new IntOpenHashSet(16);
        IntOpenHashSet newlySeededRootClasses = new IntOpenHashSet(16);

        // Apply stock additions/increases.
        if (!prevBelief.ownedStock().equals(nextBelief.ownedStock())) {
            Arrays.fill(stock, 0L);
            for (Map.Entry<StackKey, Long> e : nextBelief.ownedStock().entrySet()) {
                long amt = e.getValue();
                if (amt <= 0L) {
                    continue;
                }
                int resId = resolveResourceIdWithIdentityFallback(u, e.getKey());
                if (resId >= 0) {
                    int cid = g.classIdOfResource(resId);
                    long mult = g.latticeMultiplierOfResource(resId);
                    long add;
                    try {
                        add = Math.multiplyExact(amt, mult);
                    } catch (ArithmeticException ex) {
                        add = Long.MAX_VALUE / 4L;
                    }
                    stock[cid] = saturatingAdd(stock[cid], add);
                    int sCnt = amt > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) amt;
                    if (!prev.bannedClass[cid] && sCnt > facCount[cid]) {
                        if (facCount[cid] == 0) {
                            newlyOwnedFacs.add(cid);
                        }
                        facCount[cid] = sCnt;
                    }
                    if (!prev.bannedClass[cid] && prev.ownedStockLattice[cid] == 0L) {
                        newlyStockedClasses.add(cid);
                        newlyUnlockedSeeds.add(cid);
                        newlySeededRootClasses.add(cid);
                    }
                }
            }
        }

        // Apply owned facility additions/increases.
        if (!prevBelief.ownedFacilityCounts().equals(nextBelief.ownedFacilityCounts())) {
            for (Map.Entry<StackKey, Integer> e : nextBelief.ownedFacilityCounts().entrySet()) {
                int cnt = e.getValue();
                if (cnt <= 0) {
                    continue;
                }
                int resId = resolveResourceIdWithIdentityFallback(u, e.getKey());
                if (resId >= 0) {
                    int cid = g.classIdOfResource(resId);
                    if (!prev.bannedClass[cid] && cnt > facCount[cid]) {
                        if (facCount[cid] == 0) {
                            newlyOwnedFacs.add(cid);
                        }
                        facCount[cid] = cnt;
                        newlyUnlockedSeeds.add(cid);
                        newlySeededRootClasses.add(cid);
                    }
                }
            }
        }

        // Apply newly confirmed world sources.
        for (StackKey key : nextBelief.confirmedWorldSources()) {
            if (prevBelief.confirmedWorldSources().contains(key)) {
                continue;
            }
            int resId = resolveResourceIdWithIdentityFallback(u, key);
            if (resId >= 0) {
                int cid = g.classIdOfResource(resId);
                if (!prev.blockedWorldClass[cid] && !prev.bannedClass[cid]) {
                    worldSrc[cid] = true;
                    worldCost[cid] = Math.min(worldCost[cid], playerConfirmedWorldCost);
                    disWhBacked[cid] = false;
                    newlyUnlockedSeeds.add(cid);
                    newlySeededRootClasses.add(cid);
                }
            }
        }
        // Apply newly added unbounded base-supply boundaries.
        for (StackKey key : nextBelief.baseSupplyResources()) {
            if (prevBelief.baseSupplyResources().contains(key)) {
                continue;
            }
            int resId = resolveResourceIdWithIdentityFallback(u, key);
            if (resId >= 0) {
                int cid = g.classIdOfResource(resId);
                if (!prev.blockedWorldClass[cid] && !prev.bannedClass[cid]) {
                    baseSup[cid] = true;
                    worldSrc[cid] = true;
                    worldCost[cid] = Math.min(worldCost[cid], baseSupplyWorldCost);
                    disWhBacked[cid] = false;
                    newlyUnlockedSeeds.add(cid);
                    newlySeededRootClasses.add(cid);
                }
            }
        }

        // Apply newly enabled wormholes.
        Set<String> addedWormholes = new LinkedHashSet<>();
        for (String whId : nextBelief.enabledWormholeIds()) {
            if (!prevBelief.enabledWormholeIds().contains(whId)) {
                addedWormholes.add(whId);
            }
        }
        if (!addedWormholes.isEmpty() && !prev.wormholeIdsByRecipe.isEmpty()) {
            for (Map.Entry<Integer, List<String>> e : prev.wormholeIdsByRecipe.entrySet()) {
                int rid = e.getKey();
                if (whEnabled[rid]) {
                    continue;
                }
                for (String whId : e.getValue()) {
                    if (addedWormholes.contains(whId)) {
                        whEnabled[rid] = true;
                        QuotientRecipe qr = g.recipeOf(rid);
                        for (QuotientOutputSlot out : qr.outputs()) {
                            disWhBacked[out.classId()] = false;
                        }
                        break;
                    }
                }
            }
        }

        // Build intermediate index with updated arrays, then run O(ΔE) reachability extension!
        BeliefReachabilityIndex next = new BeliefReachabilityIndex(
            prev,
            nextBelief,
            stock,
            facCount,
            worldSrc,
            worldCost,
            prev.blockedWorldClass,
            prev.bannedClass,
            baseSup,
            prefRes,
            prev.bannedEcosystems,
            whEnabled,
            disWhBacked,
            prev.transientWitness,
            0L
        );

        ReachabilityWitness extended = next.extendForwardReachability(
            prev.transientWitness,
            allowSalvage,
            addedWormholes,
            newlyUnlockedSeeds,
            false
        );

        // Clear crafting witness pointers on newly-direct root seeds and refresh free-branch indices
        // for any newly owned facilities / stock-only salvage consumers.
        boolean[] reachable = extended.reachable();
        int[] wRec = extended.witnessRecipe();
        int[] wBr = extended.witnessBranch();
        int[] wFac = extended.witnessFacility();
        var rootIt = newlySeededRootClasses.iterator();
        while (rootIt.hasNext()) {
            int cid = rootIt.nextInt();
            if (reachable[cid] && !prev.hasPinnedProducerClass[cid]) {
                wRec[cid] = -1;
                wBr[cid] = -1;
                wFac[cid] = -1;
            }
        }
        if (!newlyOwnedFacs.isEmpty() || (allowSalvage && !newlyStockedClasses.isEmpty())) {
            next.refreshDeltaFacilitiesAndSalvage(extended, newlyOwnedFacs, newlyStockedClasses, allowSalvage);
        }

        return new BeliefReachabilityIndex(
            next,
            nextBelief,
            stock,
            facCount,
            worldSrc,
            worldCost,
            prev.blockedWorldClass,
            prev.bannedClass,
            baseSup,
            prefRes,
            prev.bannedEcosystems,
            whEnabled,
            disWhBacked,
            extended,
            (System.nanoTime() - t0) / 1_000L
        );
    }

    private void refreshDeltaFacilitiesAndSalvage(
        ReachabilityWitness w,
        IntOpenHashSet newlyOwnedFacs,
        IntOpenHashSet newlyStockedClasses,
        boolean allowSalvage
    ) {
        boolean[] reachable = w.reachable();
        int[] witnessRecipe = w.witnessRecipe();
        int[] witnessBranch = w.witnessBranch();
        int[] witnessFacility = w.witnessFacility();
        int[] witnessHubMember = w.witnessHubMember();
        boolean[] hubReachable = w.hubReachable();
        boolean[] recEligible = w.recEligible();
        int[] unsatisfiedSlots = w.unsatisfiedSlots();
        int[] recFreeBranchIdx = w.recFreeBranchIdx();
        boolean[] recFired = w.recFired();
        int[] reachRank = w.reachRank();
        int[] rankCounter = new int[]{w.nextReachRank()};
        IntArrayList fastQueue = new IntArrayList(64);
        IntArrayList slowQueue = new IntArrayList(32);

        int[][][] machTable = tables.branchMachineClasses;
        int[][][][] chanTable = tables.branchChannelGroups;
        int[][] facToRecs = tables.facilityToRecipes;

        var fIt = newlyOwnedFacs.iterator();
        while (fIt.hasNext()) {
            int fc = fIt.nextInt();
            for (int rid : facToRecs[fc]) {
                if (!recEligible[rid]) {
                    continue;
                }
                if (recFreeBranchIdx[rid] < 0) {
                    QuotientRecipe qr = graph.recipeOf(rid);
                    recFreeBranchIdx[rid] = findFreeBranchIdx(rid, qr, machTable[rid], chanTable[rid]);
                }
                if (!recFired[rid] && unsatisfiedSlots[rid] <= 0) {
                    tryFireRecipe(
                        rid, graph.recipeOf(rid), recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }

        if (allowSalvage && !newlyStockedClasses.isEmpty()) {
            IntOpenHashSet candSalvageRids = new IntOpenHashSet(32);
            var sIt = newlyStockedClasses.iterator();
            while (sIt.hasNext()) {
                int cid = sIt.nextInt();
                for (int rid : graph.directConsumersOfClass(cid)) {
                    if (!recEligible[rid] && model.regimeOf(rid) == RecipeRegime.stockOnlySalvage) {
                        candSalvageRids.add(rid);
                    }
                }
                for (int hid : graph.hubsContainingClass(cid)) {
                    for (int rid : graph.consumersOfHub(hid)) {
                        if (!recEligible[rid] && model.regimeOf(rid) == RecipeRegime.stockOnlySalvage) {
                            candSalvageRids.add(rid);
                        }
                    }
                }
            }
            var rIt = candSalvageRids.iterator();
            while (rIt.hasNext()) {
                int rid = rIt.nextInt();
                if (!isRecipeEligible(rid, true, Set.of())) {
                    continue;
                }
                recEligible[rid] = true;
                QuotientRecipe qr = graph.recipeOf(rid);
                int unsat = countUnsatisfiedSlots(qr, reachable, hubReachable);
                unsatisfiedSlots[rid] = unsat;
                recFreeBranchIdx[rid] = findFreeBranchIdx(rid, qr, machTable[rid], chanTable[rid]);
                if (unsat == 0) {
                    tryFireRecipe(
                        rid, qr, recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }

        drainPropagationQueues(
            fastQueue, slowQueue, reachable, witnessRecipe, witnessBranch, witnessFacility,
            witnessHubMember, hubReachable, recEligible, unsatisfiedSlots, recFreeBranchIdx,
            recFired, reachRank, rankCounter
        );
    }

    /**
     * Localized DRed (Delete &amp; Re-Derive) for small ban/block additions: invalidates ONLY the
     * witness-tree cone depending on newly banned resources/recipes or newly blocked world sources,
     * then re-derives reachability from the surviving frontier. Returns {@code null} to trigger a
     * clean full rebuild if &gt;25% of classes are invalidated.
     */
    private static @Nullable BeliefReachabilityIndex tryApplyLocalizedDred(
        BeliefReachabilityIndex prev,
        ProductionBeliefSnapshot nextBelief,
        boolean allowSalvage,
        long t0
    ) {
        QuotientGraph g = prev.graph;
        RecipeUniverse u = prev.universe;
        int classCount = g.classCount();
        ProductionBeliefSnapshot prevBelief = prev.belief;

        boolean[] banned = prev.bannedClass.clone();
        boolean[] blocked = prev.blockedWorldClass.clone();
        boolean[] worldSrc = prev.worldSourceClass.clone();
        double[] worldCost = prev.worldAcquisitionCost.clone();
        int[] facCount = prev.ownedFacilityCount.clone();

        IntOpenHashSet newlyBannedClasses = new IntOpenHashSet(8);
        IntOpenHashSet newlyBlockedClasses = new IntOpenHashSet(8);
        Set<CompiledRecipeKey> newlyBannedRecipeKeys = new LinkedHashSet<>();

        for (StackKey k : nextBelief.bannedResources()) {
            if (!prevBelief.bannedResources().contains(k)) {
                int resId = u.resourceIdOf(k);
                if (resId >= 0) {
                    int cid = g.classIdOfResource(resId);
                    banned[cid] = true;
                    facCount[cid] = 0;
                    worldSrc[cid] = false;
                    worldCost[cid] = Double.POSITIVE_INFINITY;
                    newlyBannedClasses.add(cid);
                }
            }
        }
        for (StackKey k : nextBelief.blockedWorldSources()) {
            if (!prevBelief.blockedWorldSources().contains(k)) {
                int resId = u.resourceIdOf(k);
                if (resId >= 0) {
                    int cid = g.classIdOfResource(resId);
                    blocked[cid] = true;
                    worldSrc[cid] = false;
                    worldCost[cid] = Double.POSITIVE_INFINITY;
                    newlyBlockedClasses.add(cid);
                }
            }
        }
        for (CompiledRecipeKey rk : nextBelief.bannedRecipes()) {
            if (!prevBelief.bannedRecipes().contains(rk)) {
                newlyBannedRecipeKeys.add(rk);
            }
        }

        // Build candidate next index to reuse eligibility & branch-ban checks.
        ReachabilityWitness prevW = prev.transientWitness;
        boolean[] reachable = prevW.reachable().clone();
        int[] witnessRecipe = prevW.witnessRecipe().clone();
        int[] witnessBranch = prevW.witnessBranch().clone();
        int[] witnessFacility = prevW.witnessFacility().clone();
        int[] witnessHubMember = prevW.witnessHubMember().clone();
        boolean[] hubReachable = prevW.hubReachable().clone();
        boolean[] recEligible = prevW.recEligible().clone();
        int[] unsatisfiedSlots = prevW.unsatisfiedSlots().clone();
        int[] recFreeBranchIdx = prevW.recFreeBranchIdx().clone();
        boolean[] recFired = prevW.recFired().clone();
        int[] reachRank = prevW.reachRank().clone();
        int[] rankCounter = new int[]{prevW.nextReachRank()};

        boolean[] prefRes = projectPreferredResources(g, u, nextBelief);
        BeliefReachabilityIndex next = new BeliefReachabilityIndex(
            prev,
            nextBelief,
            prev.ownedStockLattice,
            facCount,
            worldSrc,
            worldCost,
            blocked,
            banned,
            prev.baseSupplyClass,
            prefRes,
            prev.bannedEcosystems,
            prev.wormholeEnabledRecipe,
            prev.disabledWormholeBackedClass,
            prevW,
            0L
        );

        // 1. Seed initial dead classes whose current witness became invalid.
        IntOpenHashSet deadClasses = new IntOpenHashSet(32);
        IntArrayList deadQueue = new IntArrayList(32);
        IntOpenHashSet affectedRids = new IntOpenHashSet(64);

        var banIt = newlyBannedClasses.iterator();
        while (banIt.hasNext()) {
            int cid = banIt.nextInt();
            if (reachable[cid] && deadClasses.add(cid)) {
                deadQueue.add(cid);
            }
        }
        var blkIt = newlyBlockedClasses.iterator();
        while (blkIt.hasNext()) {
            int cid = blkIt.nextInt();
            if (reachable[cid]
                    && witnessRecipe[cid] < 0
                    && prev.ownedStockLattice[cid] == 0L
                    && facCount[cid] == 0
                    && deadClasses.add(cid)) {
                deadQueue.add(cid);
            }
        }
        if (!newlyBannedRecipeKeys.isEmpty()) {
            for (int cid = 0; cid < classCount; cid++) {
                int wr = witnessRecipe[cid];
                if (wr >= 0 && reachable[cid]) {
                    QuotientRecipe qr = g.recipeOf(wr);
                    int wb = witnessBranch[cid];
                    if (wb >= 0
                            && wb < qr.branches().size()
                            && newlyBannedRecipeKeys.contains(qr.branches().get(wb).key())) {
                        affectedRids.add(wr);
                        if (deadClasses.add(cid)) {
                            deadQueue.add(cid);
                        }
                    }
                }
            }
        }

        // Fast exit: nothing in the existing witness tree depended on the newly banned/blocked items!
        if (deadClasses.isEmpty()) {
            if (!newlyBannedRecipeKeys.isEmpty()) {
                // Only update eligibility of any affected recipes (tiny loop over newlyBannedRecipeKeys).
                for (CompiledRecipeKey rk : newlyBannedRecipeKeys) {
                    var ur = u.recipeByKey(rk);
                    if (ur != null && !ur.outputs().isEmpty()) {
                        int oc = g.classIdOfResource(ur.outputs().getFirst().resourceId());
                        for (int qrid : g.producersOfClass(oc)) {
                            recEligible[qrid] = next.isRecipeEligible(qrid, allowSalvage, Set.of());
                        }
                    }
                }
            }
            ReachabilityWitness kept = new ReachabilityWitness(
                reachable, witnessRecipe, witnessBranch, witnessFacility, witnessHubMember,
                hubReachable, recEligible, unsatisfiedSlots, recFreeBranchIdx, recFired,
                reachRank, rankCounter[0]
            );
            return new BeliefReachabilityIndex(
                next, nextBelief, prev.ownedStockLattice, facCount, worldSrc, worldCost,
                blocked, banned, prev.baseSupplyClass, prefRes, prev.bannedEcosystems,
                prev.wormholeEnabledRecipe, prev.disabledWormholeBackedClass,
                kept, (System.nanoTime() - t0) / 1_000L
            );
        }

        // 2. Delete phase: BFS forward along witness edges to find all potentially unsupported classes.
        int maxDead = Math.max(256, classCount / 4);
        int[][] facToRecs = prev.tables.facilityToRecipes;
        IntOpenHashSet deadHubs = new IntOpenHashSet(16);
        for (int head = 0; head < deadQueue.size(); head++) {
            if (deadClasses.size() > maxDead) {
                return null;
            }
            int d = deadQueue.getInt(head);
            for (int rid : g.directConsumersOfClass(d)) {
                affectedRids.add(rid);
                QuotientRecipe qr = g.recipeOf(rid);
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    if (reachable[oc] && witnessRecipe[oc] == rid && deadClasses.add(oc)) {
                        deadQueue.add(oc);
                    }
                }
            }
            for (int hid : g.hubsContainingClass(d)) {
                if (witnessHubMember[hid] == d) {
                    deadHubs.add(hid);
                    for (int rid : g.consumersOfHub(hid)) {
                        affectedRids.add(rid);
                        QuotientRecipe qr = g.recipeOf(rid);
                        for (QuotientOutputSlot out : qr.outputs()) {
                            int oc = out.classId();
                            if (reachable[oc] && witnessRecipe[oc] == rid && deadClasses.add(oc)) {
                                deadQueue.add(oc);
                            }
                        }
                    }
                }
            }
            for (int rid : facToRecs[d]) {
                affectedRids.add(rid);
                QuotientRecipe qr = g.recipeOf(rid);
                for (QuotientOutputSlot out : qr.outputs()) {
                    int oc = out.classId();
                    if (reachable[oc] && witnessFacility[oc] == d && deadClasses.add(oc)) {
                        deadQueue.add(oc);
                    }
                }
            }
        }
        if (deadClasses.size() > maxDead) {
            return null;
        }

        // Clear all dead classes and collect all their producers for re-derivation.
        var dcIt = deadClasses.iterator();
        while (dcIt.hasNext()) {
            int d = dcIt.nextInt();
            reachable[d] = false;
            witnessRecipe[d] = -1;
            witnessBranch[d] = -1;
            witnessFacility[d] = -1;
            reachRank[d] = Integer.MAX_VALUE;
            for (int prodRid : g.producersOfClass(d)) {
                affectedRids.add(prodRid);
            }
        }

        // Repair dead hubs from any surviving reachable member; otherwise mark hub unreachable.
        var dhIt = deadHubs.iterator();
        while (dhIt.hasNext()) {
            int hid = dhIt.nextInt();
            int replacement = -1;
            for (int mc : g.poolHubOf(hid).memberClassIdsUnsafe()) {
                if (reachable[mc]) {
                    replacement = mc;
                    break;
                }
            }
            if (replacement >= 0) {
                witnessHubMember[hid] = replacement;
            } else {
                hubReachable[hid] = false;
                witnessHubMember[hid] = -1;
            }
        }

        // 3. Re-derive phase: recompute eligibility & unsatisfied slots ONLY on affectedRids, then propagate!
        IntArrayList fastQueue = new IntArrayList(64);
        IntArrayList slowQueue = new IntArrayList(32);
        int[][][] machTable = prev.tables.branchMachineClasses;
        int[][][][] chanTable = prev.tables.branchChannelGroups;
        var arIt = affectedRids.iterator();
        while (arIt.hasNext()) {
            int rid = arIt.nextInt();
            recFired[rid] = false;
            boolean elig = next.isRecipeEligible(rid, allowSalvage, Set.of());
            recEligible[rid] = elig;
            if (!elig) {
                unsatisfiedSlots[rid] = Integer.MAX_VALUE;
                recFreeBranchIdx[rid] = -1;
                continue;
            }
            QuotientRecipe qr = g.recipeOf(rid);
            int unsat = next.countUnsatisfiedSlots(qr, reachable, hubReachable);
            unsatisfiedSlots[rid] = unsat;
            recFreeBranchIdx[rid] = next.findFreeBranchIdx(rid, qr, machTable[rid], chanTable[rid]);
            if (unsat == 0) {
                next.tryFireRecipe(
                    rid, qr, recFreeBranchIdx, reachable,
                    witnessRecipe, witnessBranch, witnessFacility,
                    reachRank, rankCounter, fastQueue, slowQueue, recFired
                );
            }
        }

        next.drainPropagationQueues(
            fastQueue, slowQueue, reachable, witnessRecipe, witnessBranch, witnessFacility,
            witnessHubMember, hubReachable, recEligible, unsatisfiedSlots, recFreeBranchIdx,
            recFired, reachRank, rankCounter
        );

        ReachabilityWitness updated = new ReachabilityWitness(
            reachable, witnessRecipe, witnessBranch, witnessFacility, witnessHubMember,
            hubReachable, recEligible, unsatisfiedSlots, recFreeBranchIdx, recFired,
            reachRank, rankCounter[0]
        );
        return new BeliefReachabilityIndex(
            next, nextBelief, prev.ownedStockLattice, facCount, worldSrc, worldCost,
            blocked, banned, prev.baseSupplyClass, prefRes, prev.bannedEcosystems,
            prev.wormholeEnabledRecipe, prev.disabledWormholeBackedClass,
            updated, (System.nanoTime() - t0) / 1_000L
        );
    }

    public boolean isBaseSupplyClass(int classId) {
        return baseSupplyClass[classId];
    }

    public boolean isPreferredResourceClass(int classId) {
        return preferredResourceClass[classId];
    }

    public EcosystemStance ecosystemStanceOf(String modNamespace) {
        return belief.ecosystemStance(modNamespace);
    }

    public boolean isEcosystemBanned(String modNamespace) {
        return bannedEcosystems.contains(modNamespace);
    }

    boolean isBannedClass(int classId) {
        return bannedClass[classId];
    }

    private int countUnsatisfiedSlots(QuotientRecipe qr, boolean[] reachable, boolean[] hubReachable) {
        int unsat = 0;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                if (!reachable[hub.memberClassIdsUnsafe()[0]]) {
                    unsat++;
                }
            } else if (!hubReachable[slot.hubId()]) {
                unsat++;
            }
        }
        return unsat;
    }

    private int findFreeBranchIdx(int rid, QuotientRecipe qr, int[][] rMachs, int[][][] rChans) {
        List<QuotientBranch> branches = qr.branches();
        for (int bi = 0; bi < branches.size(); bi++) {
            QuotientBranch br = branches.get(bi);
            if (isBranchBanned(qr, bi, br)) {
                continue;
            }
            int[] machs = rMachs[bi];
            int[][] cats = rChans[bi];
            boolean machReady = (br.handCraftable() && machs.length == 0)
                    || (machs.length > 0 && branchHasOwnedMachine(machs));
            if (!machReady) {
                continue;
            }
            boolean catsReady = true;
            for (int[] cg : cats) {
                if (!branchHasOwnedMachine(cg)) {
                    catsReady = false;
                    break;
                }
            }
            if (catsReady) {
                return bi;
            }
        }
        return -1;
    }

    private void drainPropagationQueues(
        IntArrayList fastQueue,
        IntArrayList slowQueue,
        boolean[] reachable,
        int[] witnessRecipe,
        int[] witnessBranch,
        int[] witnessFacility,
        int[] witnessHubMember,
        boolean[] hubReachable,
        boolean[] recEligible,
        int[] unsatisfiedSlots,
        int[] recFreeBranchIdx,
        boolean[] recFired,
        int[] reachRank,
        int[] rankCounter
    ) {
        int[][] facToRecs = tables.facilityToRecipes;
        int fastHead = 0;
        int slowHead = 0;
        while (fastHead < fastQueue.size() || slowHead < slowQueue.size()) {
            int cid = fastHead < fastQueue.size()
                    ? fastQueue.getInt(fastHead++)
                    : slowQueue.getInt(slowHead++);

            for (int rid : graph.directConsumersOfClass(cid)) {
                if (!recEligible[rid] || recFired[rid]) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                int dec = 0;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == cid) {
                        dec++;
                    }
                }
                unsatisfiedSlots[rid] -= dec;
                if (unsatisfiedSlots[rid] <= 0) {
                    tryFireRecipe(
                        rid, qr, recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
            for (int hubId : graph.hubsContainingClass(cid)) {
                if (hubReachable[hubId]) {
                    continue;
                }
                hubReachable[hubId] = true;
                witnessHubMember[hubId] = cid;
                for (int rid : graph.consumersOfHub(hubId)) {
                    if (!recEligible[rid] || recFired[rid]) {
                        continue;
                    }
                    QuotientRecipe qr = graph.recipeOf(rid);
                    int dec = 0;
                    for (QuotientInputSlot slot : qr.inputs()) {
                        if (slot.hubId() == hubId) {
                            dec++;
                        }
                    }
                    unsatisfiedSlots[rid] -= dec;
                    if (unsatisfiedSlots[rid] <= 0) {
                        tryFireRecipe(
                            rid, qr, recFreeBranchIdx, reachable,
                            witnessRecipe, witnessBranch, witnessFacility,
                            reachRank, rankCounter, fastQueue, slowQueue, recFired
                        );
                    }
                }
            }
            int[] facRecs = facToRecs[cid];
            if (facRecs.length > 0) {
                for (int rid : facRecs) {
                    if (!recEligible[rid] || recFired[rid] || unsatisfiedSlots[rid] > 0) {
                        continue;
                    }
                    tryFireRecipe(
                        rid, graph.recipeOf(rid), recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }
    }

    QuotientGraph graph() {
        return graph;
    }

    public AnalyzedProductionModel model() {
        return model;
    }

    public ProductionBeliefSnapshot belief() {
        return belief;
    }

    long reachabilityMicros() {
        return reachabilityMicros;
    }

    public double macroLatticeScale(int classId) {
        return macroLatticeScale[classId];
    }

    public double unpackScale(int classId) {
        return tables.unpackScaleByClass[classId];
    }

    double toMacroUnits(int classId, long latticeAmount) {
        return (double) latticeAmount / macroLatticeScale[classId];
    }

    double ownedStockMacro(int classId) {
        return toMacroUnits(classId, ownedStockLattice[classId]);
    }

    long ownedStockLattice(int classId) {
        return ownedStockLattice[classId];
    }

    public int ownedFacilityCount(int classId) {
        return ownedFacilityCount[classId];
    }

    public boolean isWorldSource(int classId) {
        return worldSourceClass[classId];
    }

    public boolean isClassBanned(int classId) {
        return bannedClass[classId];
    }

    boolean hasPinnedProducer(int classId) {
        return hasPinnedProducerClass[classId];
    }

    boolean hasDisabledWormholeProducer(int classId) {
        return disabledWormholeBackedClass[classId];
    }

    private static double naturalRootCost(
        QuotientGraph graph,
        RecipeUniverse universe,
        WorldTruthSnapshot worldTruth,
        int cid
    ) {
        int[] members = graph.classOf(cid).memberResourceIdsUnsafe();
        boolean allExtraComponents = members.length > 0;
        boolean anyInWorldFacility = false;
        double best = Double.POSITIVE_INFINITY;
        for (int resId : members) {
            StackKey sk = universe.resourceOf(resId);
            if (!sk.hasExtraComponents()) {
                allExtraComponents = false;
            }
            if (worldTruth.inWorldFacilities().contains(sk)) {
                anyInWorldFacility = true;
            }
            if (worldTruth.hasMonteCarloEvidence()) {
                double eff = worldTruth.effectiveDifficulty(sk);
                if (Double.isFinite(eff)) {
                    MonteCarloResourceEvidence mcEv = worldTruth.monteCarloEvidence().get(sk);
                    if (mcEv != null && (mcEv.isDimensionGated() || mcEv.isRareOrLowConfidence())) {
                        eff = Math.max(eff * 4.0, 250.0);
                    }
                    if (eff < best) {
                        best = eff;
                    }
                }
            }
        }
        if (Double.isFinite(best)) {
            return Math.max(0.5, best);
        }
        // An uncraftable, unverified component-bearing artifact (e.g., pre-filled NBT container/creative tank)
        // with no world-source or Monte Carlo evidence must not undercut normal survival crafting at cost 1.5.
        if (allExtraComponents && !anyInWorldFacility) {
            return 250.0;
        }
        return offlineNaturalRootCost;
    }

    public double worldAcquisitionCost(int classId) {
        return worldAcquisitionCost[classId];
    }

    public boolean isTransientReachable(int classId) {
        return transientWitness.reachable()[classId];
    }

    public boolean isSteadyReachable(int classId) {
        return steadyWitness().reachable()[classId];
    }

    ReachabilityWitness transientWitness() {
        return transientWitness;
    }

    ReachabilityWitness steadyWitness() {
        ReachabilityWitness w = steadyWitness;
        if (w == null) {
            w = computeForwardReachability(false, false, Set.of(), null);
            steadyWitness = w;
        }
        return w;
    }

    int breederSccOfClass(int classId) {
        return breederSccByClass[classId];
    }

    List<String> wormholeIdsOfRecipe(int quotientRecipeId) {
        return wormholeIdsByRecipe.getOrDefault(quotientRecipeId, List.of());
    }

    boolean isRecipeEligible(int quotientRecipeId, boolean allowSalvage, Set<String> extraEnabledWormholes) {
        RecipeRegime reg = model.regimeOf(quotientRecipeId);
        if (reg == RecipeRegime.excludedNonCraftable) {
            return false;
        }
        QuotientRecipe qr = graph.recipeOf(quotientRecipeId);
        if (recipeTouchesBannedClass(qr)) {
            return false;
        }
        if (recipeHasHardPin[quotientRecipeId]) {
            // Explicit player hard-pin overrides wormhole/salvage gating on the pinned recipe itself.
            return hasNonBannedBranch(quotientRecipeId);
        }
        if (reg == RecipeRegime.thermodynamicAnomaly) {
            return false;
        }
        // High-tier reversible unpacking (e.g. 5x..9x compressed blocks above QuotientCompressor's
        // span cap) is mathematically redundant unless the packed tier (or a higher tier) has owned
        // stock or a world source — gating it prevents floating-point 1e-9 simplex residual exploits.
        if (tables.highTierReversibleUnpackRecipe[quotientRecipeId]
                && !hasHighTierUnpackSupply(tables.highTierUnpackSourceClass[quotientRecipeId])) {
            return false;
        }
        return switch (reg) {
            case excludedNonCraftable, thermodynamicAnomaly -> false;
            case core, generator -> hasNonBannedBranch(quotientRecipeId);
            case stockOnlySalvage -> allowSalvage
                    && hasNonBannedBranch(quotientRecipeId)
                    && allSlotsHaveOwnedStockMember(qr);
            case wormholeInfrastructure -> hasNonBannedBranch(quotientRecipeId)
                    && (wormholeEnabledRecipe[quotientRecipeId]
                            || matchesAnyWormhole(quotientRecipeId, extraEnabledWormholes));
        };
    }

    private boolean hasHighTierUnpackSupply(int packedClassId) {
        if (packedClassId < 0) {
            return false;
        }
        int[] ancestors = tables.highTierUnpackAncestors[packedClassId];
        if (ancestors == null) {
            return ownedStockLattice[packedClassId] > 0L || worldSourceClass[packedClassId];
        }
        for (int cid : ancestors) {
            if (ownedStockLattice[cid] > 0L || worldSourceClass[cid]) {
                return true;
            }
        }
        return false;
    }

    private boolean recipeTouchesBannedClass(QuotientRecipe qr) {
        if (belief.bannedResources().isEmpty()) {
            return false;
        }
        for (QuotientOutputSlot out : qr.outputs()) {
            if (bannedClass[out.classId()]) {
                return true;
            }
        }
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton()) {
                if (bannedClass[hub.memberClassIdsUnsafe()[0]]) {
                    return true;
                }
            } else {
                boolean anyAllowed = false;
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (!bannedClass[mc]) {
                        anyAllowed = true;
                        break;
                    }
                }
                if (!anyAllowed) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean isBranchBanned(QuotientRecipe qr, int branchIndex, QuotientBranch branch) {
        if (!hardPinnedRecipeKeys.isEmpty() && !qr.outputs().isEmpty()) {
            int primaryOut = qr.outputs().getFirst().classId();
            if (hasPinnedProducerClass[primaryOut]) {
                CompiledRecipeKey explicitKey = explicitPinByClass.isEmpty() ? null : explicitPinByClass.get(primaryOut);
                if (explicitKey != null) {
                    if (!explicitKey.equals(branch.key())) {
                        return true;
                    }
                } else if (!hardPinnedRecipeKeys.contains(branch.key())) {
                    return true;
                }
            }
        }
        if (!belief.bannedRecipes().isEmpty() && belief.bannedRecipes().contains(branch.key())) {
            return true;
        }
        if (!bannedEcosystems.isEmpty() && isBranchEcosystemBanned(qr.quotientRecipeId(), branchIndex, branch)) {
            return true;
        }
        if (belief.bannedResources().isEmpty()) {
            return false;
        }
        int rid = qr.quotientRecipeId();
        int[] machs = tables.branchMachineClasses[rid][branchIndex];
        if (machs.length > 0 && allClassesBanned(machs)) {
            return true;
        }
        for (int[] cg : tables.branchChannelGroups[rid][branchIndex]) {
            if (cg.length > 0 && allClassesBanned(cg)) {
                return true;
            }
        }
        return false;
    }

    boolean isBranchBanned(QuotientRecipe qr, QuotientBranch branch) {
        List<QuotientBranch> branches = qr.branches();
        for (int bi = 0; bi < branches.size(); bi++) {
            if (branches.get(bi) == branch) {
                return isBranchBanned(qr, bi, branch);
            }
        }
        if (!qr.outputs().isEmpty()) {
            int primaryOut = qr.outputs().getFirst().classId();
            CompiledRecipeKey explicitKey = explicitPinByClass.get(primaryOut);
            if (explicitKey != null) {
                if (!explicitKey.equals(branch.key())) {
                    return true;
                }
            } else
                if (!hardPinnedRecipeKeys.isEmpty()
                        && hasPinnedProducerClass[primaryOut]
                        && !hardPinnedRecipeKeys.contains(branch.key())) {
                            return true;
                        }
        }
        return isBranchBanned(branch);
    }

    boolean isBranchBanned(QuotientBranch branch) {
        if (belief.bannedRecipes().contains(branch.key())) {
            return true;
        }
        if (!bannedEcosystems.isEmpty() && isBranchEcosystemBanned(branch)) {
            return true;
        }
        if (belief.bannedResources().isEmpty()) {
            return false;
        }
        int[] machs = machineClassesOf(branch);
        if (machs.length > 0 && allClassesBanned(machs)) {
            return true;
        }
        for (int[] cg : channelClassGroupsOf(branch)) {
            if (cg.length > 0 && allClassesBanned(cg)) {
                return true;
            }
        }
        return false;
    }

    private boolean allClassesBanned(int[] classes) {
        for (int c : classes) {
            if (!bannedClass[c]) {
                return false;
            }
        }
        return true;
    }

    private boolean isBranchEcosystemBanned(int rid, int branchIndex, QuotientBranch branch) {
        String sysNs = namespaceOfSystem(branch.systemId());
        if (!"minecraft".equals(sysNs) && bannedEcosystems.contains(sysNs)) {
            return true;
        }
        int[] machs = tables.branchMachineClasses[rid][branchIndex];
        if (machs.length > 0 && allUnownedMachinesInBannedEcosystem(machs)) {
            return true;
        }
        return false;
    }

    private boolean isBranchEcosystemBanned(QuotientBranch branch) {
        String sysNs = namespaceOfSystem(branch.systemId());
        if (!"minecraft".equals(sysNs) && bannedEcosystems.contains(sysNs)) {
            return true;
        }
        int[] machs = machineClassesOf(branch);
        return machs.length > 0 && allUnownedMachinesInBannedEcosystem(machs);
    }

    private static String namespaceOfSystem(Namespace sys) {
        String raw = sys.toString();
        int colon = raw.indexOf(':');
        return colon > 0 ? raw.substring(0, colon) : raw;
    }

    private boolean allUnownedMachinesInBannedEcosystem(int[] machs) {
        for (int mc : machs) {
            if (ownedFacilityCount[mc] > 0) {
                return false;
            }
            StackKey key = universe.resourceOf(graph.classOf(mc).canonicalResourceId());
            String ns = key.location() != null ? key.location().getNamespace() : "unknown";
            if (!bannedEcosystems.contains(ns)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Resolves concrete buildable machine classes for a branch (empty if hand-craftable or no
     * buildable machine item exists in the universe).
     */
    /** O(1) zero-allocation lookup of cached machine class IDs for {@code (rid, bi)}. */
    int[] machineClassesOf(int rid, int bi) {
        return tables.branchMachineClasses[rid][bi];
    }

    /** O(1) zero-allocation lookup of cached reusable catalyst groups for {@code (rid, bi)}. */
    int[][] reusableCatalystGroupsOf(int rid, int bi) {
        return tables.branchReusableCatalystGroups[rid][bi];
    }

    /**
     * Resolves all machine class IDs compatible with {@code branch} (legacy fallback for unindexed branches).
     */
    int[] machineClassesOf(QuotientBranch branch) {
        if (branch.handCraftable() || branch.compatibleMachines().isEmpty()) {
            return new int[0];
        }
        IntOpenHashSet set = new IntOpenHashSet(4);
        for (MachineEntry entry : branch.compatibleMachines()) {
            Optional<StackKey> opt = entry.contentKey();
            if (opt.isEmpty()) {
                continue;
            }
            int resId = universe.resourceIdOf(opt.get());
            if (resId >= 0) {
                set.add(graph.classIdOfResource(resId));
            }
        }
        return set.isEmpty() ? new int[0] : set.toIntArray();
    }

    /**
     * Resolves all channel requirement class option groups (both reusable catalysts and durability tools)
     * so reachability never fires a recipe whose required tool or catalyst is unreachable.
     */
    List<int[]> channelClassGroupsOf(QuotientBranch branch) {
        if (branch.channelRequirements().isEmpty()) {
            return List.of();
        }
        List<int[]> groups = new ArrayList<>(branch.channelRequirements().size());
        for (ChannelRequirement req : branch.channelRequirements()) {
            CandidatePool pool = universe.poolOf(req.poolId());
            if (pool.isEmpty()) {
                continue;
            }
            IntOpenHashSet cls = new IntOpenHashSet(Math.min(8, pool.memberIdsUnsafe().length * 2));
            for (int resId : pool.memberIdsUnsafe()) {
                cls.add(graph.classIdOfResource(resId));
            }
            if (!cls.isEmpty()) {
                groups.add(cls.toIntArray());
            }
        }
        return groups;
    }

    /**
     * Resolves reusable catalyst class options (durabilityCostPerBatch == 0) per channel requirement.
     */
    List<int[]> reusableCatalystGroupsOf(QuotientBranch branch) {
        if (branch.channelRequirements().isEmpty()) {
            return List.of();
        }
        List<int[]> groups = new ArrayList<>(branch.channelRequirements().size());
        for (ChannelRequirement req : branch.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                continue;
            }
            CandidatePool pool = universe.poolOf(req.poolId());
            if (pool.isEmpty()) {
                continue;
            }
            IntOpenHashSet cls = new IntOpenHashSet(Math.min(8, pool.memberIdsUnsafe().length * 2));
            for (int resId : pool.memberIdsUnsafe()) {
                cls.add(graph.classIdOfResource(resId));
            }
            if (!cls.isEmpty()) {
                groups.add(cls.toIntArray());
            }
        }
        return groups;
    }

    boolean branchHasOwnedMachine(int[] machineClasses) {
        for (int mc : machineClasses) {
            if (ownedFacilityCount[mc] > 0) {
                return true;
            }
        }
        return false;
    }

    ReachabilityWitness computeForwardReachability(
        boolean includeOwnedStock,
        boolean allowStockOnlySalvage,
        Set<String> extraEnabledWormholes
    ) {
        return computeForwardReachability(includeOwnedStock, allowStockOnlySalvage, extraEnabledWormholes, null);
    }

    ReachabilityWitness computeForwardReachability(
        boolean includeOwnedStock,
        boolean allowStockOnlySalvage,
        Set<String> extraEnabledWormholes,
        @Nullable IntOpenHashSet extraAssumedSeeds
    ) {
        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();
        int hubCount = graph.poolHubCount();

        boolean[] reachable = new boolean[classCount];
        int[] witnessRecipe = new int[classCount];
        int[] witnessBranch = new int[classCount];
        int[] witnessFacility = new int[classCount];
        int[] witnessHubMember = new int[hubCount];
        int[] reachRank = new int[classCount];
        int[] rankCounter = new int[1];
        Arrays.fill(witnessRecipe, -1);
        Arrays.fill(witnessBranch, -1);
        Arrays.fill(witnessFacility, -1);
        Arrays.fill(witnessHubMember, -1);
        Arrays.fill(reachRank, Integer.MAX_VALUE);

        boolean[] hubReachable = new boolean[hubCount];
        // Three-tier queue: drain normal seeds + hand-craftable / owned-facility outputs FIRST,
        // then normal unowned-machine outputs SECOND, and ONLY activate unconfirmed high-risk
        // (rare/dimension-gated/chest-loot/unverified-NBT, cost >= 100) world sources LAST so the
        // acyclic witness skeleton always prefers normal survival routes over risky shortcuts.
        IntArrayList fastQueue = new IntArrayList(Math.min(classCount, 4096));
        IntArrayList slowQueue = new IntArrayList(Math.min(classCount, 2048));
        IntArrayList deferredHighRiskSeeds = new IntArrayList(256);

        for (int cid = 0; cid < classCount; cid++) {
            if (bannedClass[cid]) {
                continue;
            }
            boolean ownedSeed = ownedFacilityCount[cid] > 0
                    || (includeOwnedStock && ownedStockLattice[cid] > 0L);
            if (ownedSeed || (worldSourceClass[cid] && worldAcquisitionCost[cid] < 100.0)) {
                reachable[cid] = true;
                reachRank[cid] = rankCounter[0]++;
                fastQueue.add(cid);
            } else if (worldSourceClass[cid]) {
                deferredHighRiskSeeds.add(cid);
            }
        }
        if (extraAssumedSeeds != null && !extraAssumedSeeds.isEmpty()) {
            var sIt = extraAssumedSeeds.iterator();
            while (sIt.hasNext()) {
                int cid = sIt.nextInt();
                if (!bannedClass[cid] && !hasPinnedProducerClass[cid] && !reachable[cid]) {
                    reachable[cid] = true;
                    reachRank[cid] = rankCounter[0]++;
                    fastQueue.add(cid);
                }
            }
        }

        // Precompute per-recipe eligibility and unsatisfied input slot counts using cached topology tables.
        boolean[] recEligible = new boolean[recipeCount];
        int[] unsatisfiedSlots = new int[recipeCount];
        int[] recFreeBranchIdx = new int[recipeCount];
        Arrays.fill(recFreeBranchIdx, -1);
        boolean[] recFired = new boolean[recipeCount];
        int[][][] machTable = tables.branchMachineClasses;
        int[][][][] chanTable = tables.branchChannelGroups;
        int[][] facToRecs = tables.facilityToRecipes;

        for (int rid = 0; rid < recipeCount; rid++) {
            if (!isRecipeEligible(rid, allowStockOnlySalvage, extraEnabledWormholes)) {
                continue;
            }
            recEligible[rid] = true;
            QuotientRecipe qr = graph.recipeOf(rid);
            unsatisfiedSlots[rid] = qr.inputs().size();

            int freeBi = -1;
            List<QuotientBranch> branches = qr.branches();
            int[][] rMachs = machTable[rid];
            int[][][] rChans = chanTable[rid];
            for (int bi = 0; bi < branches.size(); bi++) {
                QuotientBranch br = branches.get(bi);
                if (isBranchBanned(qr, bi, br)) {
                    continue;
                }
                int[] machs = rMachs[bi];
                int[][] cats = rChans[bi];
                boolean machReady = (br.handCraftable() && machs.length == 0)
                        || (machs.length > 0 && branchHasOwnedMachine(machs));
                if (!machReady) {
                    continue;
                }
                boolean catsReady = true;
                for (int[] cg : cats) {
                    if (!branchHasOwnedMachine(cg)) {
                        catsReady = false;
                        break;
                    }
                }
                if (catsReady) {
                    freeBi = bi;
                    break;
                }
            }
            recFreeBranchIdx[rid] = freeBi;

            if (unsatisfiedSlots[rid] == 0 && freeBi >= 0) {
                fireRecipe(
                    rid, qr, freeBi, -1, true,
                    reachable, witnessRecipe, witnessBranch, witnessFacility,
                    reachRank, rankCounter, fastQueue, slowQueue, recFired
                );
            }
        }

        int fastHead = 0;
        int slowHead = 0;
        boolean highRiskActivated = false;
        while (true) {
            if (fastHead >= fastQueue.size() && slowHead >= slowQueue.size()) {
                if (highRiskActivated || deferredHighRiskSeeds.isEmpty()) {
                    break;
                }
                highRiskActivated = true;
                for (int i = 0; i < deferredHighRiskSeeds.size(); i++) {
                    int hCid = deferredHighRiskSeeds.getInt(i);
                    if (!reachable[hCid]) {
                        reachable[hCid] = true;
                        reachRank[hCid] = rankCounter[0]++;
                        slowQueue.add(hCid);
                    }
                }
                if (slowHead >= slowQueue.size()) {
                    break;
                }
            }
            int cid = fastHead < fastQueue.size()
                    ? fastQueue.getInt(fastHead++)
                    : slowQueue.getInt(slowHead++);

            // 1a. Propagate through direct singleton-slot consumers of cid.
            for (int rid : graph.directConsumersOfClass(cid)) {
                if (!recEligible[rid] || recFired[rid]) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                int dec = 0;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == cid) {
                        dec++;
                    }
                }
                unsatisfiedSlots[rid] -= dec;
                if (unsatisfiedSlots[rid] <= 0) {
                    tryFireRecipe(
                        rid, qr, recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
            // 1b. Propagate through multi-member pool hubs containing cid.
            for (int hubId : graph.hubsContainingClass(cid)) {
                if (hubReachable[hubId]) {
                    continue;
                }
                hubReachable[hubId] = true;
                witnessHubMember[hubId] = cid;
                for (int rid : graph.consumersOfHub(hubId)) {
                    if (!recEligible[rid] || recFired[rid]) {
                        continue;
                    }
                    QuotientRecipe qr = graph.recipeOf(rid);
                    int dec = 0;
                    for (QuotientInputSlot slot : qr.inputs()) {
                        if (slot.hubId() == hubId) {
                            dec++;
                        }
                    }
                    unsatisfiedSlots[rid] -= dec;
                    if (unsatisfiedSlots[rid] <= 0) {
                        tryFireRecipe(
                            rid, qr, recFreeBranchIdx, reachable,
                            witnessRecipe, witnessBranch, witnessFacility,
                            reachRank, rankCounter, fastQueue, slowQueue, recFired
                        );
                    }
                }
            }
            // 2. Propagate facility unlocks if cid is a machine/catalyst.
            int[] facRecs = facToRecs[cid];
            if (facRecs.length > 0) {
                for (int rid : facRecs) {
                    if (!recEligible[rid] || recFired[rid] || unsatisfiedSlots[rid] > 0) {
                        continue;
                    }
                    tryFireRecipe(
                        rid, graph.recipeOf(rid), recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }

        return new ReachabilityWitness(
            reachable,
            witnessRecipe,
            witnessBranch,
            witnessFacility,
            witnessHubMember,
            hubReachable,
            recEligible,
            unsatisfiedSlots,
            recFreeBranchIdx,
            recFired,
            reachRank,
            rankCounter[0]
        );
    }

    /**
     * Incremental monotone reachability extension from {@code base}: clones only the compact state
     * arrays (~100 KB) and propagates ONLY newly seeded assumed classes and newly unlocked wormhole
     * recipes instead of rescanning all 17k-100k recipes from scratch.
     */
    ReachabilityWitness extendForwardReachability(
        ReachabilityWitness base,
        boolean allowStockOnlySalvage,
        Set<String> extraEnabledWormholes,
        @Nullable IntOpenHashSet extraAssumedSeeds
    ) {
        return extendForwardReachability(base, allowStockOnlySalvage, extraEnabledWormholes, extraAssumedSeeds, false);
    }

    /**
     * Incremental monotone reachability extension from {@code base}. When {@code mutateInPlace} is
     * {@code true}, reuses {@code base}'s private arrays directly (zero array clones across Phase A waves!).
     */
    ReachabilityWitness extendForwardReachability(
        ReachabilityWitness base,
        boolean allowStockOnlySalvage,
        Set<String> extraEnabledWormholes,
        @Nullable IntOpenHashSet extraAssumedSeeds,
        boolean mutateInPlace
    ) {
        boolean[] reachable = mutateInPlace ? base.reachable() : base.reachable().clone();
        int[] witnessRecipe = mutateInPlace ? base.witnessRecipe() : base.witnessRecipe().clone();
        int[] witnessBranch = mutateInPlace ? base.witnessBranch() : base.witnessBranch().clone();
        int[] witnessFacility = mutateInPlace ? base.witnessFacility() : base.witnessFacility().clone();
        int[] witnessHubMember = mutateInPlace ? base.witnessHubMember() : base.witnessHubMember().clone();
        boolean[] hubReachable = mutateInPlace ? base.hubReachable() : base.hubReachable().clone();
        boolean[] recEligible = mutateInPlace ? base.recEligible() : base.recEligible().clone();
        int[] unsatisfiedSlots = mutateInPlace ? base.unsatisfiedSlots() : base.unsatisfiedSlots().clone();
        int[] recFreeBranchIdx = mutateInPlace ? base.recFreeBranchIdx() : base.recFreeBranchIdx().clone();
        boolean[] recFired = mutateInPlace ? base.recFired() : base.recFired().clone();
        int[] reachRank = mutateInPlace ? base.reachRank() : base.reachRank().clone();
        int[] rankCounter = new int[]{base.nextReachRank()};

        IntArrayList fastQueue = new IntArrayList(256);
        IntArrayList slowQueue = new IntArrayList(128);

        if (extraAssumedSeeds != null && !extraAssumedSeeds.isEmpty()) {
            var sIt = extraAssumedSeeds.iterator();
            while (sIt.hasNext()) {
                int cid = sIt.nextInt();
                if (!bannedClass[cid] && !hasPinnedProducerClass[cid] && !reachable[cid]) {
                    reachable[cid] = true;
                    reachRank[cid] = rankCounter[0]++;
                    fastQueue.add(cid);
                }
            }
        }

        // Activate ONLY wormhole recipes newly unlocked by extraEnabledWormholes.
        if (!extraEnabledWormholes.isEmpty() && !wormholeIdsByRecipe.isEmpty()) {
            int[][][] machTable = tables.branchMachineClasses;
            int[][][][] chanTable = tables.branchChannelGroups;
            for (Map.Entry<Integer, List<String>> we : wormholeIdsByRecipe.entrySet()) {
                int rid = we.getKey();
                if (recEligible[rid]) {
                    continue;
                }
                boolean matches = false;
                for (String whId : we.getValue()) {
                    if (extraEnabledWormholes.contains(whId)) {
                        matches = true;
                        break;
                    }
                }
                if (!matches || !isRecipeEligible(rid, allowStockOnlySalvage, extraEnabledWormholes)) {
                    continue;
                }
                recEligible[rid] = true;
                QuotientRecipe qr = graph.recipeOf(rid);
                int unsat = 0;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        if (!reachable[hub.memberClassIdsUnsafe()[0]]) {
                            unsat++;
                        }
                    } else if (!hubReachable[slot.hubId()]) {
                        unsat++;
                    }
                }
                unsatisfiedSlots[rid] = unsat;

                int freeBi = -1;
                List<QuotientBranch> branches = qr.branches();
                int[][] rMachs = machTable[rid];
                int[][][] rChans = chanTable[rid];
                for (int bi = 0; bi < branches.size(); bi++) {
                    QuotientBranch br = branches.get(bi);
                    if (isBranchBanned(qr, bi, br)) {
                        continue;
                    }
                    int[] machs = rMachs[bi];
                    int[][] cats = rChans[bi];
                    boolean machReady = (br.handCraftable() && machs.length == 0)
                            || (machs.length > 0 && branchHasOwnedMachine(machs));
                    if (!machReady) {
                        continue;
                    }
                    boolean catsReady = true;
                    for (int[] cg : cats) {
                        if (!branchHasOwnedMachine(cg)) {
                            catsReady = false;
                            break;
                        }
                    }
                    if (catsReady) {
                        freeBi = bi;
                        break;
                    }
                }
                recFreeBranchIdx[rid] = freeBi;
                if (unsat == 0) {
                    tryFireRecipe(
                        rid, qr, recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }

        int[][] facToRecs = tables.facilityToRecipes;
        int fastHead = 0;
        int slowHead = 0;
        while (fastHead < fastQueue.size() || slowHead < slowQueue.size()) {
            int cid = fastHead < fastQueue.size()
                    ? fastQueue.getInt(fastHead++)
                    : slowQueue.getInt(slowHead++);

            for (int rid : graph.directConsumersOfClass(cid)) {
                if (!recEligible[rid] || recFired[rid]) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                int dec = 0;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == cid) {
                        dec++;
                    }
                }
                unsatisfiedSlots[rid] -= dec;
                if (unsatisfiedSlots[rid] <= 0) {
                    tryFireRecipe(
                        rid, qr, recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
            for (int hubId : graph.hubsContainingClass(cid)) {
                if (hubReachable[hubId]) {
                    continue;
                }
                hubReachable[hubId] = true;
                witnessHubMember[hubId] = cid;
                for (int rid : graph.consumersOfHub(hubId)) {
                    if (!recEligible[rid] || recFired[rid]) {
                        continue;
                    }
                    QuotientRecipe qr = graph.recipeOf(rid);
                    int dec = 0;
                    for (QuotientInputSlot slot : qr.inputs()) {
                        if (slot.hubId() == hubId) {
                            dec++;
                        }
                    }
                    unsatisfiedSlots[rid] -= dec;
                    if (unsatisfiedSlots[rid] <= 0) {
                        tryFireRecipe(
                            rid, qr, recFreeBranchIdx, reachable,
                            witnessRecipe, witnessBranch, witnessFacility,
                            reachRank, rankCounter, fastQueue, slowQueue, recFired
                        );
                    }
                }
            }
            int[] facRecs = facToRecs[cid];
            if (facRecs.length > 0) {
                for (int rid : facRecs) {
                    if (!recEligible[rid] || recFired[rid] || unsatisfiedSlots[rid] > 0) {
                        continue;
                    }
                    tryFireRecipe(
                        rid, graph.recipeOf(rid), recFreeBranchIdx, reachable,
                        witnessRecipe, witnessBranch, witnessFacility,
                        reachRank, rankCounter, fastQueue, slowQueue, recFired
                    );
                }
            }
        }

        return new ReachabilityWitness(
            reachable,
            witnessRecipe,
            witnessBranch,
            witnessFacility,
            witnessHubMember,
            hubReachable,
            recEligible,
            unsatisfiedSlots,
            recFreeBranchIdx,
            recFired,
            reachRank,
            rankCounter[0]
        );
    }

    private void tryFireRecipe(
        int rid,
        QuotientRecipe qr,
        int[] recFreeBranchIdx,
        boolean[] reachable,
        int[] witnessRecipe,
        int[] witnessBranch,
        int[] witnessFacility,
        int[] reachRank,
        int[] rankCounter,
        IntArrayList fastQueue,
        IntArrayList slowQueue,
        boolean[] recFired
    ) {
        int[][] rMachs = tables.branchMachineClasses[rid];
        int[][][] rChans = tables.branchChannelGroups[rid];
        int freeBi = recFreeBranchIdx[rid];
        if (freeBi >= 0) {
            int ownedFac = findOwnedMachine(rMachs[freeBi]);
            fireRecipe(
                rid, qr, freeBi, ownedFac, true,
                reachable, witnessRecipe, witnessBranch, witnessFacility,
                reachRank, rankCounter, fastQueue, slowQueue, recFired
            );
            return;
        }
        List<QuotientBranch> branches = qr.branches();
        for (int bi = 0; bi < branches.size(); bi++) {
            QuotientBranch br = branches.get(bi);
            if (isBranchBanned(qr, bi, br)) {
                continue;
            }
            int[] machs = rMachs[bi];
            int chosenFac = -1;
            if (machs.length > 0) {
                chosenFac = cheapestReachable(machs, reachable);
                if (chosenFac < 0) {
                    continue;
                }
            }
            boolean catsOk = true;
            for (int[] cg : rChans[bi]) {
                if (firstReachable(cg, reachable) < 0) {
                    catsOk = false;
                    break;
                }
            }
            if (catsOk) {
                boolean isFast = (br.handCraftable() && chosenFac < 0)
                        || (chosenFac >= 0 && ownedFacilityCount[chosenFac] > 0);
                fireRecipe(
                    rid, qr, bi, chosenFac, isFast,
                    reachable, witnessRecipe, witnessBranch, witnessFacility,
                    reachRank, rankCounter, fastQueue, slowQueue, recFired
                );
                return;
            }
        }
    }

    private static boolean[] computeOrphanedTagSiblings(
        QuotientGraph graph,
        ModelReachabilityTables tables,
        boolean[] hasNonSelfCoreProducer,
        boolean[] primaryWorldTruthClass
    ) {
        int classCount = graph.classCount();
        boolean[] orphaned = new boolean[classCount];
        int[][] facToRecs = tables.facilityToRecipes;
        for (int cid = 0; cid < classCount; cid++) {
            if (hasNonSelfCoreProducer[cid] || primaryWorldTruthClass[cid]) {
                continue;
            }
            if (graph.directConsumersOfClass(cid).length > 0 || facToRecs[cid].length > 0) {
                continue;
            }
            int[] hubs = graph.hubsContainingClass(cid);
            if (hubs.length == 0) {
                continue;
            }
            boolean everyHubHasViableSibling = true;
            for (int hid : hubs) {
                QuotientPoolHub hub = graph.poolHubOf(hid);
                boolean found = false;
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (mc != cid && (hasNonSelfCoreProducer[mc] || primaryWorldTruthClass[mc])) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    everyHubHasViableSibling = false;
                    break;
                }
            }
            if (everyHubHasViableSibling) {
                orphaned[cid] = true;
            }
        }
        return orphaned;
    }

    private static boolean allHubsAlreadyReachable(QuotientGraph graph, int cid, boolean[] pass1Reachable) {
        if (graph.directConsumersOfClass(cid).length > 0) {
            return false;
        }
        int[] hubs = graph.hubsContainingClass(cid);
        if (hubs.length == 0) {
            return false;
        }
        for (int hid : hubs) {
            boolean anyReachable = false;
            for (int mc : graph.poolHubOf(hid).memberClassIdsUnsafe()) {
                if (mc != cid && pass1Reachable[mc]) {
                    anyReachable = true;
                    break;
                }
            }
            if (!anyReachable) {
                return false;
            }
        }
        return true;
    }

    private boolean allNonSelfCoreProducersConsumeMobDrop(int targetClass, boolean[] isMobDropClass) {
        boolean sawProducer = false;
        for (int rid : graph.producersOfClass(targetClass)) {
            if (!isRecipeBaseEligible(rid, false)) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (recipeConsumesSingletonClass(qr, targetClass)) {
                continue;
            }
            sawProducer = true;
            boolean consumesAnyMobDrop = false;
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (isMobDropClass[mc]) {
                        consumesAnyMobDrop = true;
                        break;
                    }
                }
                if (consumesAnyMobDrop) {
                    break;
                }
            }
            if (!consumesAnyMobDrop) {
                return false;
            }
        }
        return sawProducer;
    }

    /**
     * Deterministically selects the lowest-creation-value reachable machine from {@code classes}
     * (owned machines first, then minimum Knuth creation value, tie-breaking by lowest class ID) so
     * every recipe sharing a machine pool consolidates onto one canonical cheapest workstation (e.g.
     * vanilla furnace / crafting table) instead of hash-order modded variants.
     */
    private int cheapestReachable(int[] classes, boolean[] reachable) {
        double[] knuthVals = model.creationValues().latticeUnitValueByClass();
        int best = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int c : classes) {
            if (bannedClass[c] || !reachable[c]) {
                continue;
            }
            if (ownedFacilityCount[c] > 0) {
                return c;
            }
            double cost = Double.isFinite(knuthVals[c]) ? knuthVals[c] : 1e9;
            if (best < 0 || cost < bestCost - 1e-9 || (Math.abs(cost - bestCost) <= 1e-9 && c < best)) {
                bestCost = cost;
                best = c;
            }
        }
        return best;
    }

    private int findOwnedMachine(int[] machs) {
        for (int mc : machs) {
            if (!bannedClass[mc] && ownedFacilityCount[mc] > 0) {
                return mc;
            }
        }
        return -1;
    }

    private int firstReachable(int[] classes, boolean[] reachable) {
        for (int c : classes) {
            if (!bannedClass[c] && reachable[c]) {
                return c;
            }
        }
        return -1;
    }

    /**
     * Computes the exact zero-in-degree strongly connected components of the target-relevant
     * unreachable subgraph, plus any unconfirmed wormhole systems that directly enter it.
     */
    UnreachableBoundary extractMinimalUnreachableSourceSccs(
        int[] targetClasses,
        boolean transientMode,
        boolean allowStockOnlySalvage
    ) {
        return extractMinimalUnreachableSourceSccs(targetClasses, transientMode, allowStockOnlySalvage, null, Set.of());
    }

    UnreachableBoundary extractMinimalUnreachableSourceSccs(
        int[] targetClasses,
        boolean transientMode,
        boolean allowStockOnlySalvage,
        boolean @Nullable [] reachOverride,
        Set<String> extraEnabledWormholes
    ) {
        boolean[] baseReach = reachOverride != null
                ? reachOverride
                : (transientMode ? transientWitness.reachable() : steadyWitness().reachable());

        // 1. Backward walk from unreachable target classes inside the unreachable subgraph U
        //    using 100% primitive arrays & open-addressing maps (zero boxed Integer/HashMap allocs!).
        IntOpenHashSet unreachableSet = new IntOpenHashSet(64);
        IntArrayList bfs = new IntArrayList(64);
        Int2IntOpenHashMap cidToLocal = new Int2IntOpenHashMap(128);
        cidToLocal.defaultReturnValue(-1);
        for (int tc : targetClasses) {
            if (!baseReach[tc] && unreachableSet.add(tc)) {
                cidToLocal.put(tc, bfs.size());
                bfs.add(tc);
            }
        }
        if (unreachableSet.isEmpty()) {
            return new UnreachableBoundary(List.of(), Set.of(), unreachableSet, new IntOpenHashSet(0));
        }

        Set<String> unblockingWormholes = new LinkedHashSet<>();
        IntArrayList edgeSrcCid = new IntArrayList(256);
        IntArrayList edgeDstLoc = new IntArrayList(256);
        IntOpenHashSet facilityOnlyClasses = new IntOpenHashSet(32);
        IntOpenHashSet consumedInputClasses = new IntOpenHashSet(64);

        int maxUnreachExplore = 16384;
        int bfsHead = 0;
        while (bfsHead < bfs.size() && unreachableSet.size() < maxUnreachExplore) {
            int dstLoc = bfsHead;
            int cid = bfs.getInt(bfsHead++);
            for (int rid : graph.producersOfClass(cid)) {
                RecipeRegime reg = model.regimeOf(rid);
                if (reg == RecipeRegime.wormholeInfrastructure
                        && !wormholeEnabledRecipe[rid]
                        && !matchesAnyWormhole(rid, extraEnabledWormholes)) {
                    unblockingWormholes.addAll(wormholeIdsOfRecipe(rid));
                    continue;
                }
                if (!isRecipeEligible(rid, allowStockOnlySalvage, extraEnabledWormholes)) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                boolean allInputsReachable = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    boolean hubReady = false;
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (baseReach[mc]) {
                            hubReady = true;
                            break;
                        }
                    }
                    if (!hubReady) {
                        allInputsReachable = false;
                        int followed = 0;
                        for (int mc : hub.memberClassIdsUnsafe()) {
                            if (!baseReach[mc] && !bannedClass[mc]) {
                                consumedInputClasses.add(mc);
                            }
                            if (followed >= 4) {
                                continue;
                            }
                            if (!baseReach[mc] && !bannedClass[mc]) {
                                edgeSrcCid.add(mc);
                                edgeDstLoc.add(dstLoc);
                                if (unreachableSet.size() < maxUnreachExplore && unreachableSet.add(mc)) {
                                    cidToLocal.put(mc, bfs.size());
                                    bfs.add(mc);
                                }
                                followed++;
                            }
                        }
                    }
                }
                if (allInputsReachable) {
                    List<QuotientBranch> branches = qr.branches();
                    int[][] rMachs = tables.branchMachineClasses[rid];
                    int[][][] rReuse = tables.branchReusableCatalystGroups[rid];
                    for (int bi = 0; bi < branches.size(); bi++) {
                        QuotientBranch br = branches.get(bi);
                        if (isBranchBanned(qr, bi, br)) {
                            continue;
                        }
                        int[] machs = rMachs[bi];
                        if (machs.length > 0 && !anyReachable(machs, baseReach)) {
                            int mc = firstNonBanned(machs);
                            if (mc >= 0) {
                                edgeSrcCid.add(mc);
                                edgeDstLoc.add(dstLoc);
                                facilityOnlyClasses.add(mc);
                                if (unreachableSet.size() < maxUnreachExplore && unreachableSet.add(mc)) {
                                    cidToLocal.put(mc, bfs.size());
                                    bfs.add(mc);
                                }
                            }
                        }
                        for (int[] cg : rReuse[bi]) {
                            if (!anyReachable(cg, baseReach)) {
                                int cc = firstNonBanned(cg);
                                if (cc >= 0) {
                                    edgeSrcCid.add(cc);
                                    edgeDstLoc.add(dstLoc);
                                    facilityOnlyClasses.add(cc);
                                    if (unreachableSet.size() < maxUnreachExplore && unreachableSet.add(cc)) {
                                        cidToLocal.put(cc, bfs.size());
                                        bfs.add(cc);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Build forward adjacency on U (u -> v if v depends on u) and run iterative Tarjan SCC.
        int uCount = bfs.size();
        int[] uNodes = bfs.toIntArray();
        IntArrayList[] fwdAdj = new IntArrayList[uCount];
        int edgeCount = edgeSrcCid.size();
        for (int i = 0; i < edgeCount; i++) {
            int uLoc = cidToLocal.get(edgeSrcCid.getInt(i));
            int vLoc = edgeDstLoc.getInt(i);
            if (uLoc >= 0 && uLoc != vLoc) {
                if (fwdAdj[uLoc] == null) {
                    fwdAdj[uLoc] = new IntArrayList(4);
                }
                fwdAdj[uLoc].add(vLoc);
            }
        }

        List<int[]> sccs = tarjanSccs(uCount, fwdAdj);
        int[] compOf = new int[uCount];
        for (int cIdx = 0; cIdx < sccs.size(); cIdx++) {
            for (int v : sccs.get(cIdx)) {
                compOf[v] = cIdx;
            }
        }
        int[] inDegree = new int[sccs.size()];
        for (int u = 0; u < uCount; u++) {
            IntArrayList adj = fwdAdj[u];
            if (adj == null) {
                continue;
            }
            int cu = compOf[u];
            for (int j = 0; j < adj.size(); j++) {
                int cv = compOf[adj.getInt(j)];
                if (cu != cv) {
                    inDegree[cv]++;
                }
            }
        }

        // Never classify a consumed material input (e.g. nether_star, water, sapling, flint)
        // or a non-item fluid/chemical as facility-only, even if some recipe also references it as a catalyst!
        facilityOnlyClasses.removeAll(consumedInputClasses);
        var facCheckIt = facilityOnlyClasses.iterator();
        while (facCheckIt.hasNext()) {
            int fc = facCheckIt.nextInt();
            StackKey canon = universe.resourceOf(graph.classOf(fc).canonicalResourceId());
            if (!"minecraft:item".equals(canon.contentTypeId().toString())) {
                facCheckIt.remove();
            }
        }

        List<MinimalUnreachableScc> minimalSources = new ArrayList<>();
        for (int cIdx = 0; cIdx < sccs.size(); cIdx++) {
            if (inDegree[cIdx] != 0) {
                continue;
            }
            int[] locals = sccs.get(cIdx);
            int[] classes = new int[locals.length];
            boolean allFac = true;
            for (int i = 0; i < locals.length; i++) {
                int cid = uNodes[locals[i]];
                classes[i] = cid;
                if (!facilityOnlyClasses.contains(cid)) {
                    allFac = false;
                }
            }
            Arrays.sort(classes);
            minimalSources.add(new MinimalUnreachableScc(classes, allFac));
        }

        return new UnreachableBoundary(
            Collections.unmodifiableList(minimalSources),
            Collections.unmodifiableSet(unblockingWormholes),
            unreachableSet,
            facilityOnlyClasses
        );
    }

    private void calibrateBulkUnpackWorldCostFloors() {
        int recCount = graph.recipeCount();
        for (int rid = 0; rid < recCount; rid++) {
            RecipeRegime reg = model.regimeOf(rid);
            if (reg == RecipeRegime.excludedNonCraftable
                    || reg == RecipeRegime.thermodynamicAnomaly
                    || reg == RecipeRegime.stockOnlySalvage) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (qr.inputs().size() != 1 || qr.outputs().isEmpty()) {
                continue;
            }
            QuotientInputSlot inSlot = qr.inputs().getFirst();
            QuotientPoolHub hub = graph.poolHubOf(inSlot.hubId());
            if (!hub.isSingleton()) {
                continue;
            }
            int wCid = hub.memberClassIdsUnsafe()[0];
            if (!worldSourceClass[wCid]
                    || baseSupplyClass[wCid]
                    || belief.confirmedWorldSources().contains(universe.resourceOf(graph.classOf(wCid).canonicalResourceId()))) {
                continue;
            }
            double inM = toMacroUnits(wCid, Math.multiplyExact(inSlot.amount(), hub.memberUnitAmountsUnsafe()[0]));
            if (inM <= 1e-9) {
                continue;
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                int oCid = out.classId();
                if (oCid == wCid) {
                    continue;
                }
                double outM = toMacroUnits(oCid, out.latticeAmount()) * tables.unpackScaleByClass[oCid];
                double ratio = outM / inM;
                if (worldSourceClass[oCid] && ratio >= 1.5 && Double.isFinite(worldAcquisitionCost[oCid])) {
                    double floor = Math.min(1e6, ratio * worldAcquisitionCost[oCid] * 1.25);
                    if (floor > worldAcquisitionCost[wCid]) {
                        worldAcquisitionCost[wCid] = floor;
                    }
                } else if (ratio >= 4.0) {
                    // When the unpacked product is not itself a direct world source, raise the synthetic
                    // root cost enough to lose to normal 1x crafting/smelting without exceeding multi-machine
                    // fixed charges (preventing 4-mod machine chains just to avoid a 1-step unpack).
                    double floor = Math.min(18.0, offlineNaturalRootCost * Math.sqrt(ratio));
                    if (floor > worldAcquisitionCost[wCid]) {
                        worldAcquisitionCost[wCid] = floor;
                    }
                }
            }
        }
    }

    boolean isRecipeBaseEligible(int rid, boolean allowSalvage) {
        return isRecipeEligible(rid, allowSalvage, Set.of());
    }

    private boolean hasNonBannedBranch(int rid) {
        QuotientRecipe qr = graph.recipeOf(rid);
        List<QuotientBranch> branches = qr.branches();
        for (int bi = 0; bi < branches.size(); bi++) {
            if (!isBranchBanned(qr, bi, branches.get(bi))) {
                return true;
            }
        }
        return false;
    }

    private boolean allSlotsHaveOwnedStockMember(QuotientRecipe qr) {
        if (qr.inputs().isEmpty()) {
            return false;
        }
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            boolean hasStock = false;
            for (int mc : hub.memberClassIdsUnsafe()) {
                if (ownedStockLattice[mc] > 0L) {
                    hasStock = true;
                    break;
                }
            }
            if (!hasStock) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesAnyWormhole(int rid, Set<String> wormholeIds) {
        if (wormholeIds.isEmpty()) {
            return false;
        }
        List<String> ids = wormholeIdsByRecipe.get(rid);
        if (ids == null) {
            return false;
        }
        for (String id : ids) {
            if (wormholeIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private boolean recipeConsumesSingletonClass(QuotientRecipe qr, int classId) {
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == classId) {
                return true;
            }
        }
        return false;
    }

    private int firstNonBanned(int[] classes) {
        for (int c : classes) {
            if (!bannedClass[c]) {
                return c;
            }
        }
        return -1;
    }

    private boolean anyReachable(int[] classes, boolean[] reachable) {
        for (int c : classes) {
            if (!bannedClass[c] && reachable[c]) {
                return true;
            }
        }
        return false;
    }

    private static void fireRecipe(
        int rid,
        QuotientRecipe qr,
        int branchIdx,
        int facilityClass,
        boolean fastTier,
        boolean[] reachable,
        int[] witnessRecipe,
        int[] witnessBranch,
        int[] witnessFacility,
        int[] reachRank,
        int[] rankCounter,
        IntArrayList fastQueue,
        IntArrayList slowQueue,
        boolean[] recFired
    ) {
        recFired[rid] = true;
        IntArrayList targetQueue = fastTier ? fastQueue : slowQueue;
        List<QuotientOutputSlot> qOuts = qr.outputs();
        for (int oi = 0, oSz = qOuts.size(); oi < oSz; oi++) {
            int oc = qOuts.get(oi).classId();
            if (!reachable[oc]) {
                reachable[oc] = true;
                witnessRecipe[oc] = rid;
                witnessBranch[oc] = branchIdx;
                witnessFacility[oc] = facilityClass;
                reachRank[oc] = rankCounter[0]++;
                targetQueue.add(oc);
            }
        }
    }

    private static List<int[]> tarjanSccs(int n, IntArrayList[] adj) {
        int[] index = new int[n];
        Arrays.fill(index, -1);
        int[] lowlink = new int[n];
        boolean[] onStack = new boolean[n];
        IntArrayList tarjanStack = new IntArrayList(n);
        int[] nextEdge = new int[n];
        IntArrayList callStack = new IntArrayList(n);
        List<int[]> sccs = new ArrayList<>();
        int timer = 0;

        for (int start = 0; start < n; start++) {
            if (index[start] != -1) {
                continue;
            }
            index[start] = lowlink[start] = timer++;
            tarjanStack.add(start);
            onStack[start] = true;
            callStack.add(start);

            while (!callStack.isEmpty()) {
                int v = callStack.getInt(callStack.size() - 1);
                IntArrayList neighbors = adj[v];
                if (neighbors != null && nextEdge[v] < neighbors.size()) {
                    int w = neighbors.getInt(nextEdge[v]++);
                    if (index[w] == -1) {
                        index[w] = lowlink[w] = timer++;
                        tarjanStack.add(w);
                        onStack[w] = true;
                        callStack.add(w);
                    } else if (onStack[w]) {
                        lowlink[v] = Math.min(lowlink[v], index[w]);
                    }
                } else {
                    callStack.removeInt(callStack.size() - 1);
                    if (!callStack.isEmpty()) {
                        int parent = callStack.getInt(callStack.size() - 1);
                        lowlink[parent] = Math.min(lowlink[parent], lowlink[v]);
                    }
                    if (lowlink[v] == index[v]) {
                        IntArrayList comp = new IntArrayList(4);
                        while (true) {
                            int w = tarjanStack.removeInt(tarjanStack.size() - 1);
                            onStack[w] = false;
                            comp.add(w);
                            if (w == v) {
                                break;
                            }
                        }
                        sccs.add(comp.toIntArray());
                    }
                }
            }
        }
        return sccs;
    }

    private static long saturatingAdd(long a, long b) {
        if (b > Long.MAX_VALUE - a) {
            return Long.MAX_VALUE / 4L;
        }
        return a + b;
    }
}
