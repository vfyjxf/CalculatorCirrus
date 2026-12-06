package dev.vfyjxf.cirrus.production.universe;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable, lossless dense-indexed recipe universe (Layer 0 of {@code dev.vfyjxf.cirrus.production}).
 *
 * <p>Preserves exact candidate pools (deduplicated into dense integer pool IDs), explicit
 * {@link ContainerReturnSlot}s (from {@code getCraftingRemainingItem()}), reusable channel
 * requirements, timing/energy metadata, and {@link MetadataAvailability} without deleting or
 * mutating any recipe.
 */
public final class RecipeUniverse {

    private static final double fluidUnitDivisor = 1_000.0;

    public enum ChannelKind {
        catalyst,
        container,
        seed
    }

    public record CandidatePool(
        int poolId,
        Optional<TagKey<?>> tag,
        int[] resourceIds
    ) {
        public CandidatePool {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(resourceIds, "resourceIds");
            resourceIds = resourceIds.clone();
        }

        public boolean isEmpty() {
            return resourceIds.length == 0;
        }

        public boolean isSingleton() {
            return resourceIds.length == 1;
        }

        public int singletonResourceId() {
            if (resourceIds.length != 1) {
                throw new IllegalStateException("Pool " + poolId + " has " + resourceIds.length + " members");
            }
            return resourceIds[0];
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] memberIdsUnsafe() {
            return resourceIds;
        }
    }

    public record ConsumedInputSlot(
        int poolId,
        long amount,
        SlotMatchMode matchMode,
        Optional<SlotResourcePredicate> predicate
    ) {
        public ConsumedInputSlot {
            if (amount <= 0L) {
                throw new IllegalArgumentException("Input amount must be > 0: " + amount);
            }
            Objects.requireNonNull(matchMode, "matchMode");
            Objects.requireNonNull(predicate, "predicate");
        }
    }

    public record ContainerReturnSlot(int resourceId, long amount) {
        public ContainerReturnSlot {
            if (resourceId < 0) {
                throw new IllegalArgumentException("resourceId must be >= 0");
            }
            if (amount <= 0L) {
                throw new IllegalArgumentException("Container return amount must be > 0: " + amount);
            }
        }
    }

    public record ChannelRequirement(
        ChannelKind kind,
        int poolId,
        long requiredCount,
        int durabilityCostPerBatch,
        int maxDurability
    ) {
        public ChannelRequirement {
            Objects.requireNonNull(kind, "kind");
            if (requiredCount <= 0L) {
                throw new IllegalArgumentException("requiredCount must be > 0");
            }
            durabilityCostPerBatch = Math.max(0, durabilityCostPerBatch);
            maxDurability = Math.max(0, maxDurability);
        }
    }

    public record ProducedOutputSlot(
        int resourceId,
        long amount,
        float chance
    ) {
        public ProducedOutputSlot {
            if (resourceId < 0) {
                throw new IllegalArgumentException("resourceId must be >= 0");
            }
            if (amount <= 0L) {
                throw new IllegalArgumentException("Output amount must be > 0: " + amount);
            }
            if (!Float.isFinite(chance) || chance < 0.0f) {
                throw new IllegalArgumentException("Output chance must be finite >= 0: " + chance);
            }
        }

        public boolean isDeterministic() {
            return Float.compare(chance, 1.0f) >= 0;
        }

        public double expectedAmount() {
            return (double) amount * (double) chance;
        }
    }

    public record UniverseRecipe(
        int recipeId,
        CompiledRecipeKey key,
        Namespace systemId,
        MachineCapabilityId capability,
        List<MachineEntry> compatibleMachines,
        boolean handCraftable,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        Set<Namespace> systemTags,
        Set<Namespace> categoryTags,
        RecipeOriginKind originKind,
        List<ConsumedInputSlot> consumedInputs,
        List<ContainerReturnSlot> containerReturns,
        List<ChannelRequirement> channelRequirements,
        List<ProducedOutputSlot> outputs,
        long durationTicks,
        long energyFe,
        long sourceRef
    ) {
        public UniverseRecipe(
            int recipeId,
            CompiledRecipeKey key,
            Namespace systemId,
            MachineCapabilityId capability,
            List<MachineEntry> compatibleMachines,
            boolean handCraftable,
            RecipeEvidenceTier evidenceTier,
            double structuralFidelity,
            Set<Namespace> systemTags,
            Set<Namespace> categoryTags,
            RecipeOriginKind originKind,
            List<ConsumedInputSlot> consumedInputs,
            List<ContainerReturnSlot> containerReturns,
            List<ChannelRequirement> channelRequirements,
            List<ProducedOutputSlot> outputs,
            long durationTicks,
            long energyFe
        ) {
            this(
                recipeId,
                key,
                systemId,
                capability,
                compatibleMachines,
                handCraftable,
                evidenceTier,
                structuralFidelity,
                systemTags,
                categoryTags,
                originKind,
                consumedInputs,
                containerReturns,
                channelRequirements,
                outputs,
                durationTicks,
                energyFe,
                0L
            );
        }

        public UniverseRecipe {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(compatibleMachines, "compatibleMachines");
            Objects.requireNonNull(evidenceTier, "evidenceTier");
            Objects.requireNonNull(systemTags, "systemTags");
            Objects.requireNonNull(categoryTags, "categoryTags");
            Objects.requireNonNull(originKind, "originKind");
            Objects.requireNonNull(consumedInputs, "consumedInputs");
            Objects.requireNonNull(containerReturns, "containerReturns");
            Objects.requireNonNull(channelRequirements, "channelRequirements");
            Objects.requireNonNull(outputs, "outputs");
            compatibleMachines = List.copyOf(compatibleMachines);
            systemTags = Set.copyOf(systemTags);
            categoryTags = Set.copyOf(categoryTags);
            consumedInputs = List.copyOf(consumedInputs);
            containerReturns = List.copyOf(containerReturns);
            channelRequirements = List.copyOf(channelRequirements);
            outputs = List.copyOf(outputs);
            durationTicks = Math.max(0L, durationTicks);
            energyFe = Math.max(0L, energyFe);
        }
    }

    private final long catalogVersion;
    private final List<ComponentStackKey> resources;
    private final Object2IntOpenHashMap<ComponentStackKey> resourceToId;
    private final double[] unitDivisors;
    private final List<CandidatePool> pools;
    private final List<UniverseRecipe> recipes;
    private volatile @Nullable Object2IntOpenHashMap<CompiledRecipeKey> recipeIdByKey;
    private final WorldTruthSnapshot worldTruth;
    private final MetadataAvailability metadataAvailability;

    private RecipeUniverse(
        long catalogVersion,
        List<ComponentStackKey> resources,
        Object2IntOpenHashMap<ComponentStackKey> resourceToId,
        double[] unitDivisors,
        List<CandidatePool> pools,
        List<UniverseRecipe> recipes,
        WorldTruthSnapshot worldTruth,
        MetadataAvailability metadataAvailability
    ) {
        this.catalogVersion = catalogVersion;
        this.resources = Collections.unmodifiableList(resources);
        this.resourceToId = resourceToId;
        this.unitDivisors = unitDivisors;
        this.pools = Collections.unmodifiableList(pools);
        this.recipes = Collections.unmodifiableList(recipes);
        this.worldTruth = worldTruth;
        this.metadataAvailability = metadataAvailability;
    }

    private Object2IntOpenHashMap<CompiledRecipeKey> ensureRecipeIdByKey() {
        Object2IntOpenHashMap<CompiledRecipeKey> map = this.recipeIdByKey;
        if (map != null) {
            return map;
        }
        synchronized (this) {
            map = this.recipeIdByKey;
            if (map != null) {
                return map;
            }
            map = new Object2IntOpenHashMap<>(Math.max(16, recipes.size()), 0.75f);
            map.defaultReturnValue(-1);
            for (int i = 0, sz = recipes.size(); i < sz; i++) {
                map.putIfAbsent(recipes.get(i).key(), i);
            }
            this.recipeIdByKey = map;
            return map;
        }
    }

    public long catalogVersion() {
        return catalogVersion;
    }

    public int resourceCount() {
        return resources.size();
    }

    public List<ComponentStackKey> resources() {
        return resources;
    }

    public ComponentStackKey resourceOf(int resourceId) {
        return resources.get(resourceId);
    }

    public int resourceIdOf(ComponentStackKey key) {
        return resourceToId.getOrDefault(key, -1);
    }

    /**
     * Returns the physical unit normalization divisor for a resource: {@code 1.0} for discrete items
     * and {@code 1000.0} for milli-bucket fluids/chemicals so 1 bucket aligns with 1 item unit.
     */
    public double unitDivisorOf(int resourceId) {
        return unitDivisors[resourceId];
    }

    public double normalizedAmount(int resourceId, double rawAmount) {
        return rawAmount / unitDivisors[resourceId];
    }

    public int poolCount() {
        return pools.size();
    }

    public List<CandidatePool> pools() {
        return pools;
    }

    public CandidatePool poolOf(int poolId) {
        return pools.get(poolId);
    }

    public int recipeCount() {
        return recipes.size();
    }

    public List<UniverseRecipe> recipes() {
        return recipes;
    }

    public UniverseRecipe recipeOf(int recipeId) {
        return recipes.get(recipeId);
    }

    public int recipeIdByKey(CompiledRecipeKey key) {
        return ensureRecipeIdByKey().getInt(key);
    }

    public @Nullable UniverseRecipe recipeByKey(CompiledRecipeKey key) {
        int id = ensureRecipeIdByKey().getInt(key);
        return id >= 0 ? recipes.get(id) : null;
    }

    public WorldTruthSnapshot worldTruth() {
        return worldTruth;
    }

    public MetadataAvailability metadataAvailability() {
        return metadataAvailability;
    }

    public static Builder builder(long catalogVersion) {
        return new Builder(catalogVersion);
    }

    private record PoolDedupKey(Optional<TagKey<?>> tag, int hash, int[] ids) {
        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof PoolDedupKey o)) return false;
            return hash == o.hash && tag.equals(o.tag) && Arrays.equals(ids, o.ids);
        }

        @Override
        public int hashCode() {
            return 31 * tag.hashCode() + hash;
        }
    }

    public static final class Builder {
        private final long catalogVersion;
        private final List<ComponentStackKey> resources = new ArrayList<>(1024);
        private final Object2IntOpenHashMap<ComponentStackKey> resourceToId = new Object2IntOpenHashMap<>(2048);
        private final List<CandidatePool> pools = new ArrayList<>(1024);
        private final Map<PoolDedupKey, Integer> poolToId = new HashMap<>(2048);
        private final Int2IntOpenHashMap singletonPoolIdByRes = new Int2IntOpenHashMap(2048);
        private long[] poolFnvHash = new long[1024];
        private long[] resFnvHash = new long[1024];
        private final Map<Namespace, Namespace> internedNamespaces = new HashMap<>(128);
        private final Object2LongOpenHashMap<Namespace> nsFnvHash = new Object2LongOpenHashMap<>(128);
        private final Map<MachineCapabilityId, MachineCapabilityId> internedCapabilities = new HashMap<>(128);
        private final Map<MachineEntry, MachineEntry> internedMachines = new HashMap<>(256);
        private final Map<List<MachineEntry>, List<MachineEntry>> internedMachineLists = new HashMap<>(256);
        private final Map<Set<Namespace>, Set<Namespace>> internedTagSets = new HashMap<>(128);
        private final Long2ObjectOpenHashMap<ConsumedInputSlot> internedInputSlots = new Long2ObjectOpenHashMap<>(4096);
        private final Long2ObjectOpenHashMap<ProducedOutputSlot> internedOutputSlots = new Long2ObjectOpenHashMap<>(4096);
        private final List<UniverseRecipe> recipes = new ArrayList<>(4096);
        private WorldTruthSnapshot worldTruth = WorldTruthSnapshot.empty;
        private MetadataAvailability metadataAvailability = MetadataAvailability.fullRuntime;

        private Builder(long catalogVersion) {
            this.catalogVersion = catalogVersion;
            this.resourceToId.defaultReturnValue(-1);
            this.singletonPoolIdByRes.defaultReturnValue(-1);
        }

        private Namespace internNamespace(Namespace ns) {
            Namespace existing = internedNamespaces.get(ns);
            if (existing != null) {
                return existing;
            }
            internedNamespaces.put(ns, ns);
            nsFnvHash.put(ns, fnvString(fnvInit(), ns.toString()));
            return ns;
        }

        private MachineCapabilityId internCapability(MachineCapabilityId cap) {
            MachineCapabilityId existing = internedCapabilities.get(cap);
            if (existing != null) {
                return existing;
            }
            MachineCapabilityId canonical = new MachineCapabilityId(internNamespace(cap.id()));
            internedCapabilities.put(canonical, canonical);
            return canonical;
        }

        private List<MachineEntry> internMachineList(List<MachineEntry> raw) {
            if (raw.isEmpty()) {
                return List.of();
            }
            List<MachineEntry> existing = internedMachineLists.get(raw);
            if (existing != null) {
                return existing;
            }
            MachineEntry[] dedup = new MachineEntry[raw.size()];
            for (int i = 0; i < raw.size(); i++) {
                MachineEntry m = raw.get(i);
                MachineEntry im = internedMachines.get(m);
                if (im == null) {
                    internedMachines.put(m, m);
                    im = m;
                }
                dedup[i] = im;
            }
            List<MachineEntry> canonical = List.of(dedup);
            internedMachineLists.put(canonical, canonical);
            return canonical;
        }

        private Set<Namespace> internTagSet(Set<Namespace> raw) {
            if (raw.isEmpty()) {
                return Set.of();
            }
            Set<Namespace> existing = internedTagSets.get(raw);
            if (existing != null) {
                return existing;
            }
            Namespace[] arr = new Namespace[raw.size()];
            int i = 0;
            for (Namespace ns : raw) {
                arr[i++] = internNamespace(ns);
            }
            Set<Namespace> canonical = Set.of(arr);
            internedTagSets.put(canonical, canonical);
            return canonical;
        }

        private List<ConsumedInputSlot> internInputs(List<ConsumedInputSlot> raw) {
            int n = raw.size();
            if (n == 0) {
                return List.of();
            }
            if (n == 1) {
                return List.of(internInputSlot(raw.get(0)));
            }
            ConsumedInputSlot[] arr = new ConsumedInputSlot[n];
            for (int i = 0; i < n; i++) {
                arr[i] = internInputSlot(raw.get(i));
            }
            return List.of(arr);
        }

        private ConsumedInputSlot internInputSlot(ConsumedInputSlot slot) {
            if (slot.predicate().isPresent() || slot.amount() > 0xFFFFFL || slot.poolId() > 0x7FFFFFL) {
                return slot;
            }
            long key = ((long) slot.poolId() << 24) | (slot.amount() << 4) | (slot.matchMode().ordinal() & 0xFL);
            ConsumedInputSlot existing = internedInputSlots.get(key);
            if (existing != null) {
                return existing;
            }
            internedInputSlots.put(key, slot);
            return slot;
        }

        private List<ProducedOutputSlot> internOutputs(List<ProducedOutputSlot> raw) {
            int n = raw.size();
            if (n == 0) {
                return List.of();
            }
            if (n == 1) {
                return List.of(internOutputSlot(raw.get(0)));
            }
            ProducedOutputSlot[] arr = new ProducedOutputSlot[n];
            for (int i = 0; i < n; i++) {
                arr[i] = internOutputSlot(raw.get(i));
            }
            return List.of(arr);
        }

        private ProducedOutputSlot internOutputSlot(ProducedOutputSlot slot) {
            if (!slot.isDeterministic() || slot.amount() > 0xFFFFFL || slot.resourceId() > 0x7FFFFFL) {
                return slot;
            }
            long key = ((long) slot.resourceId() << 20) | slot.amount();
            ProducedOutputSlot existing = internedOutputSlots.get(key);
            if (existing != null) {
                return existing;
            }
            internedOutputSlots.put(key, slot);
            return slot;
        }

        public Builder worldTruth(WorldTruthSnapshot worldTruth) {
            this.worldTruth = Objects.requireNonNull(worldTruth, "worldTruth");
            return this;
        }

        public Builder metadataAvailability(MetadataAvailability metadataAvailability) {
            this.metadataAvailability = Objects.requireNonNull(metadataAvailability, "metadataAvailability");
            return this;
        }

        public int internResource(ComponentStackKey key) {
            Objects.requireNonNull(key, "key");
            int existing = resourceToId.getInt(key);
            if (existing >= 0) {
                return existing;
            }
            int id = resources.size();
            resources.add(key);
            resourceToId.put(key, id);
            if (id >= resFnvHash.length) {
                resFnvHash = Arrays.copyOf(resFnvHash, resFnvHash.length * 2);
            }
            resFnvHash[id] = fnvString(fnvInit(), key.canonicalKey());
            return id;
        }

        public ComponentStackKey resourceOf(int resourceId) {
            return resources.get(resourceId);
        }

        public int internPool(Optional<TagKey<?>> tag, int[] rawResourceIds) {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(rawResourceIds, "rawResourceIds");
            if (tag.isEmpty() && rawResourceIds.length == 1) {
                return internSingletonPool(rawResourceIds[0]);
            }
            int[] normalized = sortAndDeduplicate(rawResourceIds);
            if (tag.isEmpty() && normalized.length == 1) {
                return internSingletonPool(normalized[0]);
            }
            PoolDedupKey key = new PoolDedupKey(tag, Arrays.hashCode(normalized), normalized);
            Integer existing = poolToId.get(key);
            if (existing != null) {
                return existing;
            }
            int id = pools.size();
            pools.add(new CandidatePool(id, tag, normalized));
            poolToId.put(key, id);
            recordPoolHash(id, normalized);
            return id;
        }

        public int internSingletonPool(int resourceId) {
            int existing = singletonPoolIdByRes.get(resourceId);
            if (existing >= 0) {
                return existing;
            }
            int[] single = new int[]{resourceId};
            int id = pools.size();
            pools.add(new CandidatePool(id, Optional.empty(), single));
            singletonPoolIdByRes.put(resourceId, id);
            recordPoolHash(id, single);
            return id;
        }

        private void recordPoolHash(int poolId, int[] memberIds) {
            if (poolId >= poolFnvHash.length) {
                poolFnvHash = Arrays.copyOf(poolFnvHash, Math.max(poolId + 1, poolFnvHash.length * 2));
            }
            long h = fnvLong(fnvInit(), memberIds.length);
            for (int rid : memberIds) {
                h = fnvLong(h, rid >= 0 && rid < resources.size() ? resFnvHash[rid] : 0L);
            }
            poolFnvHash[poolId] = h;
        }

        public int addRecipe(
            Namespace systemId,
            Optional<ResourceLocation> explicitRecipeId,
            MachineCapabilityId capability,
            List<MachineEntry> compatibleMachines,
            boolean handCraftable,
            RecipeEvidenceTier evidenceTier,
            double structuralFidelity,
            Set<Namespace> systemTags,
            Set<Namespace> categoryTags,
            boolean suspiciousDisplay,
            List<ConsumedInputSlot> consumedInputs,
            List<ContainerReturnSlot> containerReturns,
            List<ChannelRequirement> channelRequirements,
            List<ProducedOutputSlot> outputs,
            long durationTicks,
            long energyFe
        ) {
            return addRecipe(
                systemId,
                explicitRecipeId,
                capability,
                compatibleMachines,
                handCraftable,
                evidenceTier,
                structuralFidelity,
                systemTags,
                categoryTags,
                suspiciousDisplay,
                consumedInputs,
                containerReturns,
                channelRequirements,
                outputs,
                durationTicks,
                energyFe,
                0L
            );
        }

        public int addRecipe(
            Namespace systemId,
            Optional<ResourceLocation> explicitRecipeId,
            MachineCapabilityId capability,
            List<MachineEntry> compatibleMachines,
            boolean handCraftable,
            RecipeEvidenceTier evidenceTier,
            double structuralFidelity,
            Set<Namespace> systemTags,
            Set<Namespace> categoryTags,
            boolean suspiciousDisplay,
            List<ConsumedInputSlot> consumedInputs,
            List<ContainerReturnSlot> containerReturns,
            List<ChannelRequirement> channelRequirements,
            List<ProducedOutputSlot> outputs,
            long durationTicks,
            long energyFe,
            long sourceRef
        ) {
            Namespace canonSys = internNamespace(systemId);
            MachineCapabilityId canonCap = internCapability(capability);
            List<MachineEntry> canonMachines = internMachineList(compatibleMachines);
            Set<Namespace> canonSysTags = internTagSet(systemTags);
            Set<Namespace> canonCatTags = internTagSet(categoryTags);
            List<ConsumedInputSlot> canonInputs = internInputs(consumedInputs);
            List<ProducedOutputSlot> canonOutputs = internOutputs(outputs);
            RecipeOriginKind origin = classifyOrigin(
                suspiciousDisplay,
                canonInputs,
                channelRequirements,
                canonOutputs
            );
            long hash = computeRecipeHash(
                canonSys,
                canonInputs,
                containerReturns,
                channelRequirements,
                canonOutputs
            );
            CompiledRecipeKey key = new CompiledRecipeKey(canonSys, explicitRecipeId, hash);
            int recipeId = recipes.size();
            recipes.add(
                new UniverseRecipe(
                    recipeId,
                    key,
                    canonSys,
                    canonCap,
                    canonMachines,
                    handCraftable,
                    evidenceTier,
                    structuralFidelity,
                    canonSysTags,
                    canonCatTags,
                    origin,
                    canonInputs,
                    containerReturns,
                    channelRequirements,
                    canonOutputs,
                    durationTicks,
                    energyFe,
                    sourceRef
                )
            );
            return recipeId;
        }

        private RecipeOriginKind classifyOrigin(
            boolean suspiciousDisplay,
            List<ConsumedInputSlot> consumedInputs,
            List<ChannelRequirement> channelRequirements,
            List<ProducedOutputSlot> outputs
        ) {
            if (suspiciousDisplay) {
                return RecipeOriginKind.displayOnly;
            }
            if (outputs.isEmpty()) {
                return RecipeOriginKind.emptyOutput;
            }
            for (ConsumedInputSlot in : consumedInputs) {
                CandidatePool pool = pools.get(in.poolId());
                if (pool.isEmpty()) {
                    return RecipeOriginKind.unsatisfiedPredicate;
                }
            }
            if (consumedInputs.isEmpty()) {
                return channelRequirements.isEmpty()
                        ? RecipeOriginKind.zeroInputGenerator
                        : RecipeOriginKind.catalystOnlyGenerator;
            }
            return RecipeOriginKind.standard;
        }

        private long computeRecipeHash(
            Namespace systemId,
            List<ConsumedInputSlot> consumedInputs,
            List<ContainerReturnSlot> containerReturns,
            List<ChannelRequirement> channelRequirements,
            List<ProducedOutputSlot> outputs
        ) {
            long h = fnvInit();
            h = fnvLong(h, nsFnvHash.getLong(systemId));
            h = fnvLong(h, consumedInputs.size());
            for (ConsumedInputSlot in : consumedInputs) {
                h = fnvLong(h, in.amount());
                h = fnvLong(h, in.matchMode().ordinal());
                h = fnvLong(h, poolFnvHash[in.poolId()]);
            }
            h = fnvLong(h, containerReturns.size());
            for (ContainerReturnSlot cr : containerReturns) {
                h = fnvLong(h, resFnvHash[cr.resourceId()]);
                h = fnvLong(h, cr.amount());
            }
            h = fnvLong(h, channelRequirements.size());
            for (ChannelRequirement ch : channelRequirements) {
                h = fnvLong(h, ch.kind().ordinal());
                h = fnvLong(h, ch.requiredCount());
                h = fnvLong(h, poolFnvHash[ch.poolId()]);
            }
            h = fnvLong(h, outputs.size());
            for (ProducedOutputSlot out : outputs) {
                h = fnvLong(h, resFnvHash[out.resourceId()]);
                h = fnvLong(h, out.amount());
                h = fnvLong(h, Math.round(out.chance() * 10_000f));
            }
            return h;
        }

        public RecipeUniverse build() {
            double[] unitDivisors = new double[resources.size()];
            for (int i = 0; i < resources.size(); i++) {
                ComponentStackKey key = resources.get(i);
                unitDivisors[i] = key.contentTypeId().equals(OfflineContentTypes.itemContentType)
                        ? 1.0
                        : fluidUnitDivisor;
            }
            return new RecipeUniverse(
                catalogVersion,
                new ArrayList<>(resources),
                new Object2IntOpenHashMap<>(resourceToId),
                unitDivisors,
                new ArrayList<>(pools),
                new ArrayList<>(recipes),
                worldTruth,
                metadataAvailability
            );
        }

        private static int[] sortAndDeduplicate(int[] raw) {
            if (raw.length <= 1) {
                return raw.clone();
            }
            int[] copy = raw.clone();
            Arrays.sort(copy);
            int write = 1;
            for (int i = 1; i < copy.length; i++) {
                if (copy[i] != copy[write - 1]) {
                    copy[write++] = copy[i];
                }
            }
            return write == copy.length ? copy : Arrays.copyOf(copy, write);
        }

        private static long fnvInit() {
            return 0xcbf29ce484222325L;
        }

        private static long fnvLong(long h, long v) {
            h ^= v;
            return h * 0x100000001b3L;
        }

        private static long fnvString(long h, String s) {
            for (int i = 0; i < s.length(); i++) {
                h ^= s.charAt(i);
                h *= 0x100000001b3L;
            }
            return h;
        }
    }
}
