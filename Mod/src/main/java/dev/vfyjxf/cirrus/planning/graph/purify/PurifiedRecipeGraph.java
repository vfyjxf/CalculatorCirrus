package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable package-level Layer 1 purified recipe graph.
 *
 * <p>Built once per modpack / recipe reload with zero player-state dependency. Separates:
 * <ul>
 *     <li>Main multi-branch {@link LogicalRecipe}s (R1 lossless isomorphic merge)</li>
 *     <li>Outward packing DAG trees and stock-anchored inward unpacking edges ({@link PackingFamily})</li>
 *     <li>Star-decomposed variant / recoloring / chiseling families ({@link VariantFamily})</li>
 *     <li>Input-indexed stock-wakeup overlays (R5 mass-sinks and P7 recycling back-edges)</li>
 *     <li>Target-indexed terminal component upgrades (P8)</li>
 *     <li>Quarantined registry split by {@link QuarantineBucket} (R3 exploits, broken tierC, display, R7 exotic opt-in)</li>
 *     <li>Zero-consumption candidate base sources (R6) and carrier-return byproduct resource set (R5)</li>
 * </ul>
 */
public final class PurifiedRecipeGraph {

    private static final int[] emptyIntArray = new int[0];

    public record RecipeBranch(
        CompiledRecipeKey recipeKey,
        Namespace systemId,
        MachineCapabilityId machineCapability,
        List<MachineEntry> compatibleMachines,
        boolean handCraftable,
        List<ChannelSlot> channelSlots,
        long durationTicks,
        long energyFe,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        Set<Namespace> systemTags,
        long sourceRef
    ) {
        public RecipeBranch {
            Objects.requireNonNull(recipeKey, "recipeKey");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(machineCapability, "machineCapability");
            Objects.requireNonNull(compatibleMachines, "compatibleMachines");
            Objects.requireNonNull(channelSlots, "channelSlots");
            Objects.requireNonNull(evidenceTier, "evidenceTier");
            Objects.requireNonNull(systemTags, "systemTags");
            compatibleMachines = List.copyOf(compatibleMachines);
            channelSlots = List.copyOf(channelSlots);
            systemTags = Set.copyOf(systemTags);
        }

        public static RecipeBranch fromWorking(MutableRecipeGraph.WorkingRecipe r) {
            return new RecipeBranch(
                r.key(),
                r.systemId(),
                r.machineCapability(),
                r.compatibleMachines(),
                r.handCraftable(),
                r.channelSlots(),
                r.durationTicks(),
                r.energyFe(),
                r.evidenceTier(),
                r.structuralFidelity(),
                r.systemTags(),
                r.sourceRef()
            );
        }
    }

    public record LogicalRecipe(
        int logicalId,
        List<ConsumedInputSlot> consumedInputs,
        List<OutputSlot> outputs,
        List<RecipeBranch> branches,
        boolean candidateBaseGenerator
    ) {
        public LogicalRecipe {
            Objects.requireNonNull(consumedInputs, "consumedInputs");
            Objects.requireNonNull(outputs, "outputs");
            Objects.requireNonNull(branches, "branches");
            consumedInputs = List.copyOf(consumedInputs);
            outputs = List.copyOf(outputs);
            branches = List.copyOf(branches);
            if (branches.isEmpty()) {
                throw new IllegalArgumentException("LogicalRecipe must have at least one RecipeBranch");
            }
        }

        public boolean isZeroConsumption() {
            return consumedInputs.isEmpty();
        }

        public CompiledRecipeKey primaryKey() {
            return branches.get(0).recipeKey();
        }
    }

    public record PackingEdge(
        int fromResourceId,
        long fromAmount,
        int toResourceId,
        long toAmount,
        RawRecipe recipe
    ) {
        public PackingEdge {
            Objects.requireNonNull(recipe, "recipe");
        }
    }

    public record PackingFamily(
        int familyId,
        int anchorResourceId,
        int[] memberResourceIds,
        List<PackingEdge> outwardMainEdges,
        List<PackingEdge> inwardStockEdges
    ) {
        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public PackingFamily {
            Objects.requireNonNull(memberResourceIds, "memberResourceIds");
            Objects.requireNonNull(outwardMainEdges, "outwardMainEdges");
            Objects.requireNonNull(inwardStockEdges, "inwardStockEdges");
            outwardMainEdges = List.copyOf(outwardMainEdges);
            inwardStockEdges = List.copyOf(inwardStockEdges);
        }
    }

    public record VariantStarEdge(
        int targetResourceId,
        int canonicalBaseResourceId,
        long baseAmount,
        long outputAmount,
        List<ConsumedInputSlot> modifierInputs,
        List<RecipeBranch> branches
    ) {
        public VariantStarEdge {
            Objects.requireNonNull(modifierInputs, "modifierInputs");
            Objects.requireNonNull(branches, "branches");
            modifierInputs = List.copyOf(modifierInputs);
            branches = List.copyOf(branches);
        }
    }

    public record VariantFamily(
        int familyId,
        Namespace systemId,
        int canonicalBaseResourceId,
        int[] memberResourceIds,
        Map<Integer, VariantStarEdge> starEdgesByTarget,
        List<VariantStarEdge> allStarEdges,
        List<VariantStarEdge> baseTargetEdges,
        List<RawRecipe> originalRecipes
    ) {
        public VariantFamily(
            int familyId,
            Namespace systemId,
            int canonicalBaseResourceId,
            int[] memberResourceIds,
            Map<Integer, VariantStarEdge> starEdgesByTarget,
            List<RawRecipe> originalRecipes
        ) {
            this(
                familyId,
                systemId,
                canonicalBaseResourceId,
                memberResourceIds,
                starEdgesByTarget,
                List.copyOf(starEdgesByTarget.values()),
                List.of(),
                originalRecipes
            );
        }

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public VariantFamily {
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(memberResourceIds, "memberResourceIds");
            Objects.requireNonNull(starEdgesByTarget, "starEdgesByTarget");
            Objects.requireNonNull(allStarEdges, "allStarEdges");
            Objects.requireNonNull(baseTargetEdges, "baseTargetEdges");
            Objects.requireNonNull(originalRecipes, "originalRecipes");
            starEdgesByTarget = Map.copyOf(starEdgesByTarget);
            allStarEdges = List.copyOf(allStarEdges);
            baseTargetEdges = List.copyOf(baseTargetEdges);
            originalRecipes = List.copyOf(originalRecipes);
        }

        public List<VariantStarEdge> starEdgesOf(int targetResId) {
            if (targetResId == canonicalBaseResourceId) {
                return List.of();
            }
            List<VariantStarEdge> matched = null;
            for (VariantStarEdge edge : allStarEdges) {
                if (edge.targetResourceId() == targetResId) {
                    if (matched == null) {
                        matched = new ArrayList<>(2);
                    }
                    matched.add(edge);
                }
            }
            return matched != null ? List.copyOf(matched) : List.of();
        }

        public List<VariantStarEdge> stockConversionEdgesOf(int targetResId) {
            if (targetResId == canonicalBaseResourceId) {
                return baseTargetEdges;
            }
            return starEdgesOf(targetResId);
        }
    }

    public record QuarantinedEntry(
        RawRecipe recipe,
        QuarantineBucket bucket,
        Namespace reasonCode
    ) {
        public QuarantinedEntry {
            Objects.requireNonNull(recipe, "recipe");
            Objects.requireNonNull(bucket, "bucket");
            Objects.requireNonNull(reasonCode, "reasonCode");
        }
    }

    private final RawRecipeGraph layer0;
    private final List<LogicalRecipe> mainRecipes;
    private final int[][] primaryProducersByResource;
    private final int[][] allProducersByResource;
    private final int[][] consumersByResource;
    private final List<PackingFamily> packingFamilies;
    private final Int2ObjectOpenHashMap<PackingFamily> packingFamilyByResource;
    private final Int2ObjectOpenHashMap<List<PackingEdge>> packingStockUnpackByInput;
    private final List<VariantFamily> variantFamilies;
    private final Int2ObjectOpenHashMap<List<VariantFamily>> variantFamiliesByResource;
    private final List<RawRecipe> stockWakeupRecipes;
    private final Int2ObjectOpenHashMap<List<RawRecipe>> stockWakeupByInput;
    private final List<RawRecipe> terminalUpgradeRecipes;
    private final Int2ObjectOpenHashMap<List<RawRecipe>> terminalUpgradesByTarget;
    private final Map<QuarantineBucket, List<QuarantinedEntry>> quarantinedByBucket;
    private final Int2ObjectOpenHashMap<List<QuarantinedEntry>> quarantinedByOutput;
    private final Map<Namespace, List<QuarantinedEntry>> quarantinedBySystem;
    private final Set<Integer> candidateBaseSourceResources;
    private final int[] zeroConsumptionGeneratorIds;
    private final Set<Integer> carrierReturnResources;
    private final PurificationReport auditReport;

    private PurifiedRecipeGraph(
        RawRecipeGraph layer0,
        List<LogicalRecipe> mainRecipes,
        int[][] primaryProducersByResource,
        int[][] allProducersByResource,
        int[][] consumersByResource,
        List<PackingFamily> packingFamilies,
        Int2ObjectOpenHashMap<PackingFamily> packingFamilyByResource,
        Int2ObjectOpenHashMap<List<PackingEdge>> packingStockUnpackByInput,
        List<VariantFamily> variantFamilies,
        Int2ObjectOpenHashMap<List<VariantFamily>> variantFamiliesByResource,
        List<RawRecipe> stockWakeupRecipes,
        Int2ObjectOpenHashMap<List<RawRecipe>> stockWakeupByInput,
        List<RawRecipe> terminalUpgradeRecipes,
        Int2ObjectOpenHashMap<List<RawRecipe>> terminalUpgradesByTarget,
        Map<QuarantineBucket, List<QuarantinedEntry>> quarantinedByBucket,
        Int2ObjectOpenHashMap<List<QuarantinedEntry>> quarantinedByOutput,
        Map<Namespace, List<QuarantinedEntry>> quarantinedBySystem,
        Set<Integer> candidateBaseSourceResources,
        int[] zeroConsumptionGeneratorIds,
        Set<Integer> carrierReturnResources,
        PurificationReport auditReport
    ) {
        this.layer0 = layer0;
        this.mainRecipes = Collections.unmodifiableList(mainRecipes);
        this.primaryProducersByResource = primaryProducersByResource;
        this.allProducersByResource = allProducersByResource;
        this.consumersByResource = consumersByResource;
        this.packingFamilies = Collections.unmodifiableList(packingFamilies);
        this.packingFamilyByResource = packingFamilyByResource;
        this.packingStockUnpackByInput = packingStockUnpackByInput;
        this.variantFamilies = Collections.unmodifiableList(variantFamilies);
        this.variantFamiliesByResource = variantFamiliesByResource;
        this.stockWakeupRecipes = Collections.unmodifiableList(stockWakeupRecipes);
        this.stockWakeupByInput = stockWakeupByInput;
        this.terminalUpgradeRecipes = Collections.unmodifiableList(terminalUpgradeRecipes);
        this.terminalUpgradesByTarget = terminalUpgradesByTarget;
        this.quarantinedByBucket = quarantinedByBucket;
        this.quarantinedByOutput = quarantinedByOutput;
        this.quarantinedBySystem = quarantinedBySystem;
        this.candidateBaseSourceResources = Collections.unmodifiableSet(candidateBaseSourceResources);
        this.zeroConsumptionGeneratorIds = zeroConsumptionGeneratorIds;
        this.carrierReturnResources = Collections.unmodifiableSet(carrierReturnResources);
        this.auditReport = auditReport;
    }

    public RawRecipeGraph rawGraph() {
        return layer0;
    }

    public long catalogVersion() {
        return layer0.catalogVersion();
    }

    public int resourceCount() {
        return layer0.resourceCount();
    }

    public ComponentStackKey resourceOf(int resId) {
        return layer0.resourceOf(resId);
    }

    public int resourceIdOf(ComponentStackKey key) {
        return layer0.resourceIdOf(key);
    }

    public List<LogicalRecipe> mainRecipes() {
        return mainRecipes;
    }

    public LogicalRecipe mainRecipe(int logicalId) {
        return mainRecipes.get(logicalId);
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] mainPrimaryProducersOf(int resId) {
        if (resId < 0 || resId >= primaryProducersByResource.length) {
            return emptyIntArray;
        }
        return primaryProducersByResource[resId];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] mainAllProducersOf(int resId) {
        if (resId < 0 || resId >= allProducersByResource.length) {
            return emptyIntArray;
        }
        return allProducersByResource[resId];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] mainConsumersOf(int resId) {
        if (resId < 0 || resId >= consumersByResource.length) {
            return emptyIntArray;
        }
        return consumersByResource[resId];
    }

    public List<PackingFamily> packingFamilies() {
        return packingFamilies;
    }

    public Optional<PackingFamily> packingFamilyOf(int resId) {
        return Optional.ofNullable(packingFamilyByResource.get(resId));
    }

    public List<PackingEdge> packingStockUnpackFrom(int inputResId) {
        List<PackingEdge> list = packingStockUnpackByInput.get(inputResId);
        return list != null ? list : List.of();
    }

    public List<VariantFamily> variantFamilies() {
        return variantFamilies;
    }

    public List<VariantFamily> variantFamiliesOf(int resId) {
        List<VariantFamily> list = variantFamiliesByResource.get(resId);
        return list != null ? list : List.of();
    }

    public List<RawRecipe> stockWakeupRecipes() {
        return stockWakeupRecipes;
    }

    public List<RawRecipe> stockWakeupByInput(int inputResId) {
        List<RawRecipe> list = stockWakeupByInput.get(inputResId);
        return list != null ? list : List.of();
    }

    public List<RawRecipe> terminalUpgradeRecipes() {
        return terminalUpgradeRecipes;
    }

    public List<RawRecipe> terminalUpgradesForTarget(int targetResId) {
        List<RawRecipe> list = terminalUpgradesByTarget.get(targetResId);
        return list != null ? list : List.of();
    }

    public List<QuarantinedEntry> quarantined(QuarantineBucket bucket) {
        List<QuarantinedEntry> list = quarantinedByBucket.get(bucket);
        return list != null ? list : List.of();
    }

    public List<QuarantinedEntry> quarantinedProducersOf(int resId) {
        List<QuarantinedEntry> list = quarantinedByOutput.get(resId);
        return list != null ? list : List.of();
    }

    public List<QuarantinedEntry> quarantinedBySystem(Namespace systemId) {
        List<QuarantinedEntry> list = quarantinedBySystem.get(systemId);
        return list != null ? list : List.of();
    }

    public Set<Integer> candidateBaseSourceResources() {
        return candidateBaseSourceResources;
    }

    public boolean isCandidateBaseSource(int resId) {
        return candidateBaseSourceResources.contains(resId);
    }

    public int[] zeroConsumptionGeneratorIds() {
        return zeroConsumptionGeneratorIds.clone();
    }

    public Set<Integer> carrierReturnResources() {
        return carrierReturnResources;
    }

    public boolean isCarrierReturnResource(int resId) {
        return carrierReturnResources.contains(resId);
    }

    public Set<ComponentStackKey> unresolvedOutputs() {
        return layer0.unresolvedOutputs();
    }

    public PurificationReport auditReport() {
        return auditReport;
    }

    static PurifiedRecipeGraph freeze(
        MutableRecipeGraph working,
        List<PassAuditEntry> passEntries,
        long totalElapsedMicros
    ) {
        RawRecipeGraph layer0 = working.rawGraph();
        int resCount = layer0.resourceCount();

        // Build main logical recipes from merged groups (or 1-to-1 fallback if merge pass was disabled).
        List<LogicalRecipe> mainRecipes;
        int totalBranches = 0;
        List<MutableRecipeGraph.LogicalMergeGroup> groups = working.mergedGroups();
        if (!groups.isEmpty()) {
            mainRecipes = new ArrayList<>(groups.size());
            for (MutableRecipeGraph.LogicalMergeGroup g : groups) {
                List<RecipeBranch> branches = new ArrayList<>(g.branches().size());
                for (MutableRecipeGraph.WorkingRecipe br : g.branches()) {
                    branches.add(RecipeBranch.fromWorking(br));
                }
                totalBranches += branches.size();
                mainRecipes.add(
                    new LogicalRecipe(
                        mainRecipes.size(),
                        g.consumedInputs(),
                        g.outputs(),
                        branches,
                        g.candidateBaseGenerator()
                    )
                );
            }
        } else {
            mainRecipes = new ArrayList<>();
            for (MutableRecipeGraph.WorkingRecipe r : working.allRecipes()) {
                if (!r.isInMain()) {
                    continue;
                }
                RecipeBranch branch = RecipeBranch.fromWorking(r);
                totalBranches++;
                mainRecipes.add(
                    new LogicalRecipe(
                        mainRecipes.size(),
                        r.consumedInputs(),
                        r.outputs(),
                        List.of(branch),
                        r.isCandidateBaseGenerator()
                    )
                );
            }
        }

        // Index producers, consumers, and zero-consumption generators.
        IntArrayList[] primProdLists = new IntArrayList[resCount];
        IntArrayList[] allProdLists = new IntArrayList[resCount];
        IntArrayList[] consLists = new IntArrayList[resCount];
        IntArrayList zeroGenIds = new IntArrayList();

        for (LogicalRecipe lr : mainRecipes) {
            int lid = lr.logicalId();
            if (lr.isZeroConsumption()) {
                zeroGenIds.add(lid);
            }
            for (OutputSlot out : lr.outputs()) {
                int rid = out.resourceId();
                if (allProdLists[rid] == null) {
                    allProdLists[rid] = new IntArrayList(4);
                }
                allProdLists[rid].add(lid);
                if (!out.carrierReturnByproduct()) {
                    if (primProdLists[rid] == null) {
                        primProdLists[rid] = new IntArrayList(4);
                    }
                    primProdLists[rid].add(lid);
                }
            }
            for (ConsumedInputSlot in : lr.consumedInputs()) {
                for (int cid : in.candidateResourceIds()) {
                    if (consLists[cid] == null) {
                        consLists[cid] = new IntArrayList(4);
                    }
                    consLists[cid].add(lid);
                }
            }
        }

        int[][] primaryProducers = toDenseArray(primProdLists);
        int[][] allProducers = toDenseArray(allProdLists);
        int[][] consumers = toDenseArray(consLists);

        // Index packing families.
        List<PackingFamily> packingFamilies = working.packingFamilies();
        Int2ObjectOpenHashMap<PackingFamily> packingByRes = new Int2ObjectOpenHashMap<>(packingFamilies.size() * 4);
        Int2ObjectOpenHashMap<List<PackingEdge>> packingStockByInput = new Int2ObjectOpenHashMap<>(packingFamilies.size() * 4);
        int packingStockCount = 0;
        for (PackingFamily pf : packingFamilies) {
            for (int mid : pf.memberResourceIds()) {
                packingByRes.put(mid, pf);
            }
            for (PackingEdge edge : pf.inwardStockEdges()) {
                packingStockCount++;
                packingStockByInput.computeIfAbsent(edge.fromResourceId(), k -> new ArrayList<>(2)).add(edge);
            }
        }

        // Index variant families.
        List<VariantFamily> variantFamilies = working.variantFamilies();
        Int2ObjectOpenHashMap<List<VariantFamily>> variantByRes = new Int2ObjectOpenHashMap<>(variantFamilies.size() * 8);
        for (VariantFamily vf : variantFamilies) {
            for (int mid : vf.memberResourceIds()) {
                variantByRes.computeIfAbsent(mid, k -> new ArrayList<>(2)).add(vf);
            }
        }

        // Partition non-main recipes into overlays and quarantine buckets.
        List<RawRecipe> stockWakeup = new ArrayList<>();
        Int2ObjectOpenHashMap<List<RawRecipe>> stockWakeupByIn = new Int2ObjectOpenHashMap<>();
        List<RawRecipe> terminalUpgrades = new ArrayList<>();
        Int2ObjectOpenHashMap<List<RawRecipe>> terminalByTarget = new Int2ObjectOpenHashMap<>();
        EnumMap<QuarantineBucket, List<QuarantinedEntry>> qByBucket = new EnumMap<>(QuarantineBucket.class);
        for (QuarantineBucket b : QuarantineBucket.values()) {
            qByBucket.put(b, new ArrayList<>());
        }
        Int2ObjectOpenHashMap<List<QuarantinedEntry>> qByOut = new Int2ObjectOpenHashMap<>();
        Map<Namespace, List<QuarantinedEntry>> qBySys = new HashMap<>();
        int variantMemberCount = 0;

        for (MutableRecipeGraph.WorkingRecipe r : working.allRecipes()) {
            switch (r.placement()) {
                case main, packingStockOverlay -> {}
                case variantFamily -> variantMemberCount++;
                case stockWakeupOverlay -> {
                    RawRecipe snap = r.toCurrentSnapshot();
                    stockWakeup.add(snap);
                    for (ConsumedInputSlot in : snap.consumedInputs()) {
                        for (int cid : in.candidateResourceIds()) {
                            stockWakeupByIn.computeIfAbsent(cid, k -> new ArrayList<>(2)).add(snap);
                        }
                    }
                }
                case terminalUpgradeIndex -> {
                    RawRecipe snap = r.toCurrentSnapshot();
                    terminalUpgrades.add(snap);
                    for (OutputSlot out : snap.outputs()) {
                        terminalByTarget.computeIfAbsent(out.resourceId(), k -> new ArrayList<>(2)).add(snap);
                    }
                }
                case quarantined -> {
                    RawRecipe snap = r.toCurrentSnapshot();
                    Namespace reason = r.reasonCode() != null
                            ? r.reasonCode()
                            : CirrusNamespaces.ofMod("purify/quarantined");
                    QuarantinedEntry entry = new QuarantinedEntry(snap, r.quarantineBucket(), reason);
                    List<QuarantinedEntry> bucketList = qByBucket.get(r.quarantineBucket());
                    if (bucketList != null) {
                        bucketList.add(entry);
                    }
                    qBySys.computeIfAbsent(snap.systemId(), k -> new ArrayList<>()).add(entry);
                    for (OutputSlot out : snap.outputs()) {
                        qByOut.computeIfAbsent(out.resourceId(), k -> new ArrayList<>(2)).add(entry);
                    }
                }
            }
        }

        EnumMap<QuarantineBucket, Integer> qCounts = new EnumMap<>(QuarantineBucket.class);
        Map<QuarantineBucket, List<QuarantinedEntry>> immutableQByBucket = new EnumMap<>(QuarantineBucket.class);
        for (var e : qByBucket.entrySet()) {
            qCounts.put(e.getKey(), e.getValue().size());
            immutableQByBucket.put(e.getKey(), List.copyOf(e.getValue()));
        }
        Map<Namespace, List<QuarantinedEntry>> immutableQBySys = new HashMap<>(qBySys.size() * 2);
        for (var e : qBySys.entrySet()) {
            immutableQBySys.put(e.getKey(), List.copyOf(e.getValue()));
        }

        Set<Integer> candidateBases = new LinkedHashSet<>(working.candidateBaseResources().size() * 2);
        var baseIt = working.candidateBaseResources().iterator();
        while (baseIt.hasNext()) {
            candidateBases.add(baseIt.nextInt());
        }
        Set<Integer> carrierReturns = new LinkedHashSet<>(working.carrierReturnResources().size() * 2);
        var crIt = working.carrierReturnResources().iterator();
        while (crIt.hasNext()) {
            carrierReturns.add(crIt.nextInt());
        }

        PurificationReport report = new PurificationReport(
            layer0.recipes().size(),
            mainRecipes.size(),
            totalBranches,
            packingFamilies.size(),
            packingStockCount,
            variantFamilies.size(),
            variantMemberCount,
            stockWakeup.size(),
            terminalUpgrades.size(),
            qCounts,
            candidateBases.size(),
            carrierReturns.size(),
            totalElapsedMicros,
            passEntries
        );

        return new PurifiedRecipeGraph(
            layer0,
            mainRecipes,
            primaryProducers,
            allProducers,
            consumers,
            packingFamilies,
            packingByRes,
            freezeIntMapOfLists(packingStockByInput),
            variantFamilies,
            freezeIntMapOfLists(variantByRes),
            stockWakeup,
            freezeIntMapOfLists(stockWakeupByIn),
            terminalUpgrades,
            freezeIntMapOfLists(terminalByTarget),
            Collections.unmodifiableMap(immutableQByBucket),
            freezeIntMapOfLists(qByOut),
            Collections.unmodifiableMap(immutableQBySys),
            candidateBases,
            zeroGenIds.toIntArray(),
            carrierReturns,
            report
        );
    }

    private static int[][] toDenseArray(@Nullable IntArrayList[] lists) {
        int[][] out = new int[lists.length][];
        for (int i = 0; i < lists.length; i++) {
            IntArrayList list = lists[i];
            out[i] = list == null ? emptyIntArray : list.toIntArray();
        }
        return out;
    }

    private static <T> Int2ObjectOpenHashMap<List<T>> freezeIntMapOfLists(Int2ObjectOpenHashMap<List<T>> src) {
        Int2ObjectOpenHashMap<List<T>> frozen = new Int2ObjectOpenHashMap<>(src.size());
        var it = src.int2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            frozen.put(e.getIntKey(), List.copyOf(e.getValue()));
        }
        return frozen;
    }
}
