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
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Mutable working graph passed sequentially through {@link GraphPurificationPass} implementations before
 * freezing into an immutable {@link PurifiedRecipeGraph}.
 */
public final class MutableRecipeGraph {

    public static final Namespace excludedDisplayReason = CirrusNamespaces.ofMod("purify/excluded_display_policy");

    public static final class WorkingRecipe {
        private final RawRecipe original;
        private List<ConsumedInputSlot> consumedInputs;
        private List<ChannelSlot> channelSlots;
        private List<OutputSlot> outputs;
        private List<MachineEntry> compatibleMachines;
        private RecipePlacement placement;
        private QuarantineBucket quarantineBucket;
        private @Nullable Namespace reasonCode;
        private boolean candidateBaseGenerator;

        WorkingRecipe(RawRecipe original) {
            this.original = original;
            this.consumedInputs = new ArrayList<>(original.consumedInputs());
            this.channelSlots = new ArrayList<>(original.channelSlots());
            this.outputs = new ArrayList<>(original.outputs());
            this.compatibleMachines = new ArrayList<>(original.compatibleMachines());
            if (original.excludedDisplayHint()) {
                this.placement = RecipePlacement.quarantined;
                this.quarantineBucket = QuarantineBucket.display;
                this.reasonCode = excludedDisplayReason;
            } else {
                this.placement = RecipePlacement.main;
                this.quarantineBucket = QuarantineBucket.none;
                this.reasonCode = null;
            }
        }

        public int id() {
            return original.id();
        }

        public RawRecipe original() {
            return original;
        }

        public CompiledRecipeKey key() {
            return original.key();
        }

        public Namespace systemId() {
            return original.systemId();
        }

        public MachineCapabilityId machineCapability() {
            return original.machineCapability();
        }

        public boolean handCraftable() {
            return original.handCraftable();
        }

        public RecipeEvidenceTier evidenceTier() {
            return original.evidenceTier();
        }

        public double structuralFidelity() {
            return original.structuralFidelity();
        }

        public Set<Namespace> systemTags() {
            return original.systemTags();
        }

        public long durationTicks() {
            return original.durationTicks();
        }

        public long energyFe() {
            return original.energyFe();
        }

        public long sourceRef() {
            return original.sourceRef();
        }

        public List<ConsumedInputSlot> consumedInputs() {
            return consumedInputs;
        }

        public void setConsumedInputs(List<ConsumedInputSlot> consumedInputs) {
            this.consumedInputs = new ArrayList<>(consumedInputs);
        }

        public List<ChannelSlot> channelSlots() {
            return channelSlots;
        }

        public void setChannelSlots(List<ChannelSlot> channelSlots) {
            this.channelSlots = new ArrayList<>(channelSlots);
        }

        public List<OutputSlot> outputs() {
            return outputs;
        }

        public void setOutputs(List<OutputSlot> outputs) {
            this.outputs = new ArrayList<>(outputs);
        }

        public List<MachineEntry> compatibleMachines() {
            return compatibleMachines;
        }

        public void setCompatibleMachines(List<MachineEntry> compatibleMachines) {
            this.compatibleMachines = new ArrayList<>(compatibleMachines);
        }

        public RecipePlacement placement() {
            return placement;
        }

        public boolean isInMain() {
            return placement == RecipePlacement.main;
        }

        public QuarantineBucket quarantineBucket() {
            return quarantineBucket;
        }

        public @Nullable Namespace reasonCode() {
            return reasonCode;
        }

        public boolean isCandidateBaseGenerator() {
            return candidateBaseGenerator;
        }

        public void setCandidateBaseGenerator(boolean candidateBaseGenerator) {
            this.candidateBaseGenerator = candidateBaseGenerator;
        }

        public RawRecipe toCurrentSnapshot() {
            return new RawRecipe(
                original.id(),
                original.key(),
                original.systemId(),
                original.machineCapability(),
                compatibleMachines,
                original.handCraftable(),
                original.evidenceTier(),
                original.structuralFidelity(),
                original.systemTags(),
                consumedInputs,
                channelSlots,
                outputs,
                original.durationTicks(),
                original.energyFe(),
                original.sourceRef(),
                original.excludedDisplayHint()
            );
        }
    }

    public record LogicalMergeGroup(
        List<ConsumedInputSlot> consumedInputs,
        List<OutputSlot> outputs,
        List<WorkingRecipe> branches,
        boolean candidateBaseGenerator
    ) {}

    private final RawRecipeGraph layer0;
    private final WorkingRecipe[] recipes;
    private final List<PurifiedRecipeGraph.PackingFamily> packingFamilies = new ArrayList<>();
    private final List<PurifiedRecipeGraph.VariantFamily> variantFamilies = new ArrayList<>();
    private final List<LogicalMergeGroup> mergedGroups = new ArrayList<>();
    private final IntOpenHashSet carrierReturnResources = new IntOpenHashSet();
    private final IntOpenHashSet candidateBaseResources = new IntOpenHashSet();

    private boolean countsCacheDirty = true;
    private int @Nullable [] mainProducerCounts;
    private int @Nullable [] mainConsumerCounts;
    private boolean producerSystemsDirty = true;
    private @Nullable Int2ObjectOpenHashMap<Object2IntOpenHashMap<Namespace>> producerSystemsByResource;

    public MutableRecipeGraph(RawRecipeGraph layer0) {
        this.layer0 = Objects.requireNonNull(layer0, "layer0");
        List<RawRecipe> raw = layer0.recipes();
        this.recipes = new WorkingRecipe[raw.size()];
        for (int i = 0; i < raw.size(); i++) {
            this.recipes[i] = new WorkingRecipe(raw.get(i));
        }
    }

    public RawRecipeGraph rawGraph() {
        return layer0;
    }

    public int resourceCount() {
        return layer0.resourceCount();
    }

    public ComponentStackKey resourceOf(int resourceId) {
        return layer0.resourceOf(resourceId);
    }

    public int resourceIdOf(ComponentStackKey key) {
        return layer0.resourceIdOf(key);
    }

    public int recipeCount() {
        return recipes.length;
    }

    public WorkingRecipe recipe(int idx) {
        return recipes[idx];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public WorkingRecipe[] allRecipes() {
        return recipes;
    }

    public void invalidateTopologyCache() {
        this.countsCacheDirty = true;
        this.producerSystemsDirty = true;
    }

    public void moveToPlacement(WorkingRecipe recipe, RecipePlacement placement, @Nullable Namespace reasonCode) {
        if (placement == RecipePlacement.quarantined) {
            throw new IllegalArgumentException("Use quarantine(recipe, bucket, reasonCode) for quarantined placement");
        }
        boolean wasInMain = recipe.isInMain();
        recipe.placement = placement;
        recipe.quarantineBucket = QuarantineBucket.none;
        recipe.reasonCode = reasonCode;
        boolean nowInMain = recipe.isInMain();
        if (wasInMain && !nowInMain) {
            applyRecipeDelta(recipe, -1);
        } else if (!wasInMain && nowInMain) {
            applyRecipeDelta(recipe, +1);
        }
    }

    public void quarantine(WorkingRecipe recipe, QuarantineBucket bucket, Namespace reasonCode) {
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (bucket == QuarantineBucket.none) {
            throw new IllegalArgumentException("Quarantine bucket must not be none");
        }
        boolean wasInMain = recipe.isInMain();
        recipe.placement = RecipePlacement.quarantined;
        recipe.quarantineBucket = bucket;
        recipe.reasonCode = reasonCode;
        if (wasInMain) {
            applyRecipeDelta(recipe, -1);
        }
    }

    private void applyRecipeDelta(WorkingRecipe recipe, int delta) {
        if (!countsCacheDirty && mainProducerCounts != null && mainConsumerCounts != null) {
            for (OutputSlot out : recipe.outputs()) {
                int rid = out.resourceId();
                mainProducerCounts[rid] = Math.max(0, mainProducerCounts[rid] + delta);
            }
            for (ConsumedInputSlot in : recipe.consumedInputs()) {
                for (int cid : in.candidateResourceIds()) {
                    mainConsumerCounts[cid] = Math.max(0, mainConsumerCounts[cid] + delta);
                }
            }
            for (ChannelSlot ch : recipe.channelSlots()) {
                for (int cid : ch.candidateResourceIds()) {
                    mainConsumerCounts[cid] = Math.max(0, mainConsumerCounts[cid] + delta);
                }
            }
        }
        if (!producerSystemsDirty && producerSystemsByResource != null) {
            Namespace sys = recipe.systemId();
            for (OutputSlot out : recipe.outputs()) {
                int rid = out.resourceId();
                Object2IntOpenHashMap<Namespace> map = producerSystemsByResource.get(rid);
                if (delta > 0) {
                    if (map == null) {
                        map = new Object2IntOpenHashMap<>(2);
                        producerSystemsByResource.put(rid, map);
                    }
                    map.addTo(sys, delta);
                } else if (map != null) {
                    int next = map.getInt(sys) + delta;
                    if (next <= 0) {
                        map.removeInt(sys);
                    } else {
                        map.put(sys, next);
                    }
                }
            }
        }
    }

    public void addPackingFamily(PurifiedRecipeGraph.PackingFamily family) {
        packingFamilies.add(Objects.requireNonNull(family, "family"));
    }

    public List<PurifiedRecipeGraph.PackingFamily> packingFamilies() {
        return Collections.unmodifiableList(packingFamilies);
    }

    public void addVariantFamily(PurifiedRecipeGraph.VariantFamily family) {
        variantFamilies.add(Objects.requireNonNull(family, "family"));
    }

    public List<PurifiedRecipeGraph.VariantFamily> variantFamilies() {
        return Collections.unmodifiableList(variantFamilies);
    }

    public void setMergedGroups(List<LogicalMergeGroup> groups) {
        mergedGroups.clear();
        mergedGroups.addAll(groups);
    }

    public List<LogicalMergeGroup> mergedGroups() {
        return Collections.unmodifiableList(mergedGroups);
    }

    public void markCarrierReturnResource(int resId) {
        carrierReturnResources.add(resId);
    }

    public IntOpenHashSet carrierReturnResources() {
        return carrierReturnResources;
    }

    public void markCandidateBaseResource(int resId) {
        candidateBaseResources.add(resId);
    }

    public IntOpenHashSet candidateBaseResources() {
        return candidateBaseResources;
    }

    private void ensureCountsCache() {
        if (!countsCacheDirty) {
            return;
        }
        int resCount = layer0.resourceCount();
        int[] prod = new int[resCount];
        int[] cons = new int[resCount];
        for (WorkingRecipe r : recipes) {
            if (!r.isInMain()) {
                continue;
            }
            for (OutputSlot out : r.outputs()) {
                prod[out.resourceId()]++;
            }
            for (ConsumedInputSlot in : r.consumedInputs()) {
                for (int cid : in.candidateResourceIds()) {
                    cons[cid]++;
                }
            }
            for (ChannelSlot ch : r.channelSlots()) {
                for (int cid : ch.candidateResourceIds()) {
                    cons[cid]++;
                }
            }
        }
        this.mainProducerCounts = prod;
        this.mainConsumerCounts = cons;
        this.countsCacheDirty = false;
    }

    private void ensureProducerSystemsCache() {
        if (!producerSystemsDirty) {
            return;
        }
        int resCount = layer0.resourceCount();
        Int2ObjectOpenHashMap<Object2IntOpenHashMap<Namespace>> sysMap = new Int2ObjectOpenHashMap<>(
            Math.max(16, resCount / 2)
        );
        for (WorkingRecipe r : recipes) {
            if (!r.isInMain()) {
                continue;
            }
            Namespace sys = r.systemId();
            for (OutputSlot out : r.outputs()) {
                int rid = out.resourceId();
                Object2IntOpenHashMap<Namespace> counts = sysMap.get(rid);
                if (counts == null) {
                    counts = new Object2IntOpenHashMap<>(2);
                    sysMap.put(rid, counts);
                }
                counts.addTo(sys, 1);
            }
        }
        this.producerSystemsByResource = sysMap;
        this.producerSystemsDirty = false;
    }

    public int mainProducerCount(int resId) {
        ensureCountsCache();
        if (mainProducerCounts == null || resId < 0 || resId >= mainProducerCounts.length) {
            return 0;
        }
        return mainProducerCounts[resId];
    }

    public int mainConsumerCount(int resId) {
        ensureCountsCache();
        if (mainConsumerCounts == null || resId < 0 || resId >= mainConsumerCounts.length) {
            return 0;
        }
        return mainConsumerCounts[resId];
    }

    public boolean hasAlternativeSystemProducer(int resId, Namespace excludedSystem) {
        ensureProducerSystemsCache();
        if (producerSystemsByResource == null) {
            return false;
        }
        Object2IntOpenHashMap<Namespace> systems = producerSystemsByResource.get(resId);
        if (systems == null || systems.isEmpty()) {
            return false;
        }
        if (systems.size() > 1) {
            return true;
        }
        return !systems.containsKey(excludedSystem);
    }

    public boolean isSoleMainProducerOfAnyOutput(WorkingRecipe recipe) {
        ensureCountsCache();
        if (mainProducerCounts == null) {
            return false;
        }
        for (OutputSlot out : recipe.outputs()) {
            if (!out.carrierReturnByproduct() && mainProducerCounts[out.resourceId()] <= 1) {
                return true;
            }
        }
        return false;
    }

    public static void addBoundedSample(List<CompiledRecipeKey> samples, CompiledRecipeKey key, int limit) {
        if (samples.size() < limit) {
            samples.add(key);
        }
    }

    public static void addBoundedSystemSample(Set<Namespace> samples, Namespace systemId, int limit) {
        if (samples.size() < limit) {
            samples.add(systemId);
        }
    }

    public static Map<Namespace, List<WorkingRecipe>> groupMainRecipesBySystem(MutableRecipeGraph graph) {
        Map<Namespace, List<WorkingRecipe>> bySystem = new HashMap<>(256);
        for (WorkingRecipe r : graph.allRecipes()) {
            if (r.isInMain()) {
                bySystem.computeIfAbsent(r.systemId(), k -> new ArrayList<>()).add(r);
            }
        }
        return bySystem;
    }

    public static Set<Namespace> newBoundedSystemSet() {
        return new LinkedHashSet<>();
    }
}
