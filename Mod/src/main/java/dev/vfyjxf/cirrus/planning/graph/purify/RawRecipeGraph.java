package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.lang.Fnv1a64;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Layer 0 immutable raw recipe graph snapshot.
 *
 * <p>Preserves 100% of upstream materialized {@code ComplexContent} / {@code DataComponentContent}
 * candidate sets, first-class non-consumed catalysts, exact output probabilities ({@code chance}),
 * processing duration / energy metadata, and strongly-typed {@link ComponentStackKey} /
 * {@link MachineEntry} / {@link TagKey} identities with zero player-state dependency.
 */
public final class RawRecipeGraph {

    public static final Namespace timeValueTypeId = CirrusNamespaces.ofMod("time");
    public static final Namespace energyValueTypeId = CirrusNamespaces.ofMod("energy");
    public static final long maxSensibleAmount = 1_000_000_000L;

    public enum ChannelSlotKind {
        catalyst,
        container,
        seed
    }

    public record ConsumedInputSlot(
        Optional<TagKey<?>> tag,
        int[] candidateResourceIds,
        long amount,
        SlotMatchMode matchMode,
        Optional<SlotResourcePredicate> predicate
    ) {
        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public ConsumedInputSlot {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(candidateResourceIds, "candidateResourceIds");
            Objects.requireNonNull(matchMode, "matchMode");
            Objects.requireNonNull(predicate, "predicate");
            if (amount <= 0L) {
                throw new IllegalArgumentException("ConsumedInputSlot amount must be > 0, got " + amount);
            }
        }

        public boolean isSingleCandidate() {
            return candidateResourceIds.length == 1;
        }

        public int singleCandidate() {
            return candidateResourceIds[0];
        }
    }

    public record ChannelSlot(
        ChannelSlotKind kind,
        Optional<TagKey<?>> tag,
        int[] candidateResourceIds,
        long requiredCount,
        int durabilityCostPerBatch,
        int maxDurability,
        Optional<SlotResourcePredicate> predicate,
        SlotMatchMode matchMode
    ) {
        public ChannelSlot(
            ChannelSlotKind kind,
            Optional<TagKey<?>> tag,
            int[] candidateResourceIds,
            long requiredCount,
            int durabilityCostPerBatch,
            int maxDurability,
            Optional<SlotResourcePredicate> predicate
        ) {
            this(
                kind,
                tag,
                candidateResourceIds,
                requiredCount,
                durabilityCostPerBatch,
                maxDurability,
                predicate,
                SlotMatchMode.identity
            );
        }

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        public ChannelSlot {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(candidateResourceIds, "candidateResourceIds");
            Objects.requireNonNull(predicate, "predicate");
            Objects.requireNonNull(matchMode, "matchMode");
            if (requiredCount <= 0L) {
                throw new IllegalArgumentException("ChannelSlot requiredCount must be > 0, got " + requiredCount);
            }
            if (durabilityCostPerBatch < 0 || maxDurability < 0) {
                throw new IllegalArgumentException("Durability fields must be >= 0");
            }
        }

        public boolean consumesDurability() {
            return durabilityCostPerBatch > 0 && maxDurability > 0;
        }
    }

    public record OutputSlot(
        int resourceId,
        long amount,
        float chance,
        boolean carrierReturnByproduct
    ) {
        public OutputSlot(int resourceId, long amount, float chance) {
            this(resourceId, amount, chance, false);
        }

        public OutputSlot {
            if (resourceId < 0) {
                throw new IllegalArgumentException("resourceId must be >= 0");
            }
            if (amount <= 0L) {
                throw new IllegalArgumentException("OutputSlot amount must be > 0, got " + amount);
            }
            if (!Float.isFinite(chance) || chance <= 0.0f || chance > 1.0f) {
                throw new IllegalArgumentException("OutputSlot chance must be in (0, 1], got " + chance);
            }
        }

        public boolean isDeterministic() {
            return Float.compare(chance, 1.0f) == 0;
        }

        public OutputSlot withAmount(long newAmount) {
            return new OutputSlot(resourceId, newAmount, chance, carrierReturnByproduct);
        }

        public OutputSlot asCarrierReturnByproduct() {
            return carrierReturnByproduct ? this : new OutputSlot(resourceId, amount, chance, true);
        }
    }

    public record RawRecipe(
        int id,
        CompiledRecipeKey key,
        Namespace systemId,
        MachineCapabilityId machineCapability,
        List<MachineEntry> compatibleMachines,
        boolean handCraftable,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        Set<Namespace> systemTags,
        List<ConsumedInputSlot> consumedInputs,
        List<ChannelSlot> channelSlots,
        List<OutputSlot> outputs,
        long durationTicks,
        long energyFe,
        long sourceRef,
        boolean excludedDisplayHint
    ) {
        public RawRecipe {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(machineCapability, "machineCapability");
            Objects.requireNonNull(compatibleMachines, "compatibleMachines");
            Objects.requireNonNull(evidenceTier, "evidenceTier");
            Objects.requireNonNull(systemTags, "systemTags");
            Objects.requireNonNull(consumedInputs, "consumedInputs");
            Objects.requireNonNull(channelSlots, "channelSlots");
            Objects.requireNonNull(outputs, "outputs");
            compatibleMachines = List.copyOf(compatibleMachines);
            systemTags = Set.copyOf(systemTags);
            consumedInputs = List.copyOf(consumedInputs);
            channelSlots = List.copyOf(channelSlots);
            outputs = List.copyOf(outputs);
            durationTicks = Math.max(0L, durationTicks);
            energyFe = Math.max(0L, energyFe);
        }
    }

    private final long catalogVersion;
    private final List<ComponentStackKey> resources;
    private final Object2IntOpenHashMap<ComponentStackKey> resourceToId;
    private final List<RawRecipe> recipes;
    private final Set<ComponentStackKey> unresolvedOutputs;

    private RawRecipeGraph(
        long catalogVersion,
        List<ComponentStackKey> resources,
        Object2IntOpenHashMap<ComponentStackKey> resourceToId,
        List<RawRecipe> recipes,
        Set<ComponentStackKey> unresolvedOutputs
    ) {
        this.catalogVersion = catalogVersion;
        this.resources = Collections.unmodifiableList(resources);
        this.resourceToId = resourceToId;
        this.recipes = Collections.unmodifiableList(recipes);
        this.unresolvedOutputs = Set.copyOf(unresolvedOutputs);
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

    public List<RawRecipe> recipes() {
        return recipes;
    }

    public RawRecipe recipeOf(int recipeId) {
        return recipes.get(recipeId);
    }

    public Set<ComponentStackKey> unresolvedOutputs() {
        return unresolvedOutputs;
    }

    public static Builder builder(long catalogVersion) {
        return new Builder(catalogVersion);
    }

    public static RawRecipeGraph fromCatalog(RawRecipeCatalogSnapshot snapshot) {
        return fromCatalog(snapshot, DefaultSystemAdmissionPolicy.defaults());
    }

    public static RawRecipeGraph fromCatalog(RawRecipeCatalogSnapshot snapshot, SystemAdmissionPolicy policy) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(policy, "policy");

        Builder builder = new Builder(snapshot.version());
        builder.addUnresolvedOutputs(snapshot.unresolvedOutputs());

        Map<Namespace, SystemAdmission> admissionCache = new HashMap<>(256);
        Map<Namespace, MachineCapabilityId> capabilityCache = new HashMap<>(256);

        for (RawRecipeRecord raw : snapshot.recipes()) {
            if (raw == null || raw.outputs().isEmpty()) {
                continue;
            }
            SystemAdmission sysAdm = admissionCache.computeIfAbsent(
                raw.systemId(),
                s -> policy.classify(s, raw.sourceKind())
            );
            SystemAdmission recAdm = policy.classifyRecipe(raw);
            boolean excludedDisplay = sysAdm == SystemAdmission.excludedDisplay
                    || recAdm == SystemAdmission.excludedDisplay;

            List<OutputSlot> outputs = new ArrayList<>(raw.outputs().size());
            boolean invalid = false;
            for (RawOutputSlot out : raw.outputs()) {
                if (out == null || out.amount() <= 0L || out.amount() > maxSensibleAmount) {
                    invalid = true;
                    break;
                }
                int resId = builder.internResource(out.resource());
                outputs.add(new OutputSlot(resId, out.amount(), out.chance()));
            }
            if (invalid || outputs.isEmpty()) {
                continue;
            }

            List<ConsumedInputSlot> consumedInputs = new ArrayList<>(raw.inputs().size());
            List<ChannelSlot> channelSlots = new ArrayList<>(2);
            for (RawIngredientSlot in : raw.inputs()) {
                if (in == null || (in.candidates().isEmpty() && in.predicate().isEmpty())) {
                    invalid = true;
                    break;
                }
                if (in.amount() < 0L || in.amount() > maxSensibleAmount) {
                    invalid = true;
                    break;
                }
                int[] candIds = builder.internCandidates(in.candidates());
                if (candIds.length == 0 && in.predicate().isEmpty()) {
                    invalid = true;
                    break;
                }
                if (in.catalyst()) {
                    long requiredCount = in.amount() > 0L ? in.amount() : 1L;
                    channelSlots.add(
                        new ChannelSlot(
                            ChannelSlotKind.catalyst,
                            in.tagKey(),
                            candIds,
                            requiredCount,
                            in.durabilityCostPerBatch(),
                            in.maxDurability(),
                            in.predicate(),
                            in.matchMode()
                        )
                    );
                } else {
                    consumedInputs.add(
                        new ConsumedInputSlot(
                            in.tagKey(),
                            candIds,
                            in.amount(),
                            in.matchMode(),
                            in.predicate()
                        )
                    );
                }
            }
            if (invalid) {
                continue;
            }

            MachineCapabilityId cap = capabilityCache.computeIfAbsent(raw.systemId(), policy::capabilityOf);
            List<MachineEntry> orderedMachines = MachineCapabilityGroups.orderMachines(raw.systemId(), raw.machines());
            boolean handCraftable = MachineCapabilityGroups.isHandCraftable(
                raw.systemId(),
                raw.systemTags(),
                orderedMachines,
                consumedInputs.size()
            );

            long durationTicks = extractDurationTicks(raw.recipeValues());
            long energyFe = extractEnergyFe(raw.recipeValues());

            builder.addRecipe(
                raw.systemId(),
                raw.explicitId(),
                cap,
                orderedMachines,
                handCraftable,
                raw.evidenceTier(),
                raw.structuralFidelity(),
                raw.systemTags(),
                consumedInputs,
                channelSlots,
                outputs,
                durationTicks,
                energyFe,
                raw.sourceRef(),
                excludedDisplay
            );
        }

        return builder.build();
    }

    private static long extractDurationTicks(Map<Namespace, Double> values) {
        if (values.isEmpty()) {
            return 0L;
        }
        Double exact = values.get(timeValueTypeId);
        if (exact != null && Double.isFinite(exact) && exact > 0.0) {
            return Math.round(exact);
        }
        for (Map.Entry<Namespace, Double> e : values.entrySet()) {
            String path = e.getKey().path();
            if ("time".equals(path) || "duration".equals(path) || "ticks".equals(path)) {
                double v = e.getValue();
                if (Double.isFinite(v) && v > 0.0) {
                    return Math.round(v);
                }
            }
        }
        return 0L;
    }

    private static long extractEnergyFe(Map<Namespace, Double> values) {
        if (values.isEmpty()) {
            return 0L;
        }
        Double exact = values.get(energyValueTypeId);
        if (exact != null && Double.isFinite(exact) && exact > 0.0) {
            return Math.round(exact);
        }
        for (Map.Entry<Namespace, Double> e : values.entrySet()) {
            String path = e.getKey().path();
            if ("energy".equals(path) || "fe".equals(path) || "rf".equals(path)) {
                double v = e.getValue();
                if (Double.isFinite(v) && v > 0.0) {
                    return Math.round(v);
                }
            }
        }
        return 0L;
    }

    public static long computeStructuralHash(
        Namespace systemId,
        List<ComponentStackKey> dictionary,
        List<ConsumedInputSlot> consumedInputs,
        List<ChannelSlot> channelSlots,
        List<OutputSlot> outputs
    ) {
        long h = Fnv1a64.hashUtf8(systemId.toString());
        h = Fnv1a64.mixLong(h, consumedInputs.size());
        for (ConsumedInputSlot slot : consumedInputs) {
            h = Fnv1a64.mixByte(h, '|');
            h = Fnv1a64.mixLong(h, slot.amount());
            h = Fnv1a64.mixLong(h, slot.matchMode().ordinal());
            if (slot.tag().isPresent()) {
                h = Fnv1a64.mixString(h, slot.tag().get().location().toString());
            }
            h = Fnv1a64.mixLong(h, slot.candidateResourceIds().length);
            for (int cid : slot.candidateResourceIds()) {
                h = Fnv1a64.mixString(h, dictionary.get(cid).canonicalKey());
            }
        }
        h = Fnv1a64.mixLong(h, channelSlots.size());
        for (ChannelSlot slot : channelSlots) {
            h = Fnv1a64.mixByte(h, '#');
            h = Fnv1a64.mixLong(h, slot.kind().ordinal());
            h = Fnv1a64.mixLong(h, slot.requiredCount());
            h = Fnv1a64.mixLong(h, slot.durabilityCostPerBatch());
            h = Fnv1a64.mixLong(h, slot.maxDurability());
            h = Fnv1a64.mixLong(h, slot.candidateResourceIds().length);
            for (int cid : slot.candidateResourceIds()) {
                h = Fnv1a64.mixString(h, dictionary.get(cid).canonicalKey());
            }
        }
        h = Fnv1a64.mixLong(h, outputs.size());
        for (OutputSlot out : outputs) {
            h = Fnv1a64.mixByte(h, '>');
            h = Fnv1a64.mixString(h, dictionary.get(out.resourceId()).canonicalKey());
            h = Fnv1a64.mixLong(h, out.amount());
            h = Fnv1a64.mixLong(h, Math.round(out.chance() * 10_000f));
        }
        return h;
    }

    public static final class Builder {
        private final long catalogVersion;
        private final List<ComponentStackKey> resources = new ArrayList<>(1024);
        private final Object2IntOpenHashMap<ComponentStackKey> resourceToId = new Object2IntOpenHashMap<>(1024);
        private final List<RawRecipe> recipes = new ArrayList<>(2048);
        private final Set<ComponentStackKey> unresolvedOutputs = new LinkedHashSet<>();

        private Builder(long catalogVersion) {
            this.catalogVersion = catalogVersion;
            this.resourceToId.defaultReturnValue(-1);
        }

        public ComponentStackKey resourceOf(int id) {
            return resources.get(id);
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
            return id;
        }

        public int[] internCandidates(List<ComponentStackKey> candidates) {
            int n = candidates.size();
            if (n == 0) {
                return new int[0];
            }
            if (n == 1) {
                return new int[]{internResource(candidates.get(0))};
            }
            int[] raw = new int[n];
            for (int i = 0; i < n; i++) {
                raw[i] = internResource(candidates.get(i));
            }
            Arrays.sort(raw);
            int unique = 1;
            for (int i = 1; i < n; i++) {
                if (raw[i] != raw[unique - 1]) {
                    raw[unique++] = raw[i];
                }
            }
            return unique == n ? raw : Arrays.copyOf(raw, unique);
        }

        public Builder addUnresolvedOutputs(Set<ComponentStackKey> unresolved) {
            unresolvedOutputs.addAll(unresolved);
            return this;
        }

        public int addRecipe(
            Namespace systemId,
            Optional<ResourceLocation> explicitId,
            MachineCapabilityId machineCapability,
            List<MachineEntry> compatibleMachines,
            boolean handCraftable,
            RecipeEvidenceTier evidenceTier,
            double structuralFidelity,
            Set<Namespace> systemTags,
            List<ConsumedInputSlot> consumedInputs,
            List<ChannelSlot> channelSlots,
            List<OutputSlot> outputs,
            long durationTicks,
            long energyFe,
            long sourceRef,
            boolean excludedDisplayHint
        ) {
            int recipeId = recipes.size();
            long hash = computeStructuralHash(systemId, resources, consumedInputs, channelSlots, outputs);
            CompiledRecipeKey key = new CompiledRecipeKey(systemId, explicitId, hash);
            recipes.add(
                new RawRecipe(
                    recipeId,
                    key,
                    systemId,
                    machineCapability,
                    compatibleMachines,
                    handCraftable,
                    evidenceTier,
                    structuralFidelity,
                    systemTags,
                    consumedInputs,
                    channelSlots,
                    outputs,
                    durationTicks,
                    energyFe,
                    sourceRef,
                    excludedDisplayHint
                )
            );
            return recipeId;
        }

        public RawRecipeGraph build() {
            return new RawRecipeGraph(
                catalogVersion,
                new ArrayList<>(resources),
                new Object2IntOpenHashMap<>(resourceToId),
                new ArrayList<>(recipes),
                new LinkedHashSet<>(unresolvedOutputs)
            );
        }
    }

    /**
     * Convenience helper for building a recipe using strongly-typed {@link ComponentStackKey}s.
     */
    public static ConsumedInputSlot singleInput(Builder builder, ComponentStackKey resource, long amount) {
        int id = builder.internResource(resource);
        SlotMatchMode mode = resource.hasComponents() ? SlotMatchMode.identityAndComponent : SlotMatchMode.identity;
        return new ConsumedInputSlot(Optional.empty(), new int[]{id}, amount, mode, Optional.empty());
    }

    public static ConsumedInputSlot poolInput(
        Builder builder,
        Optional<TagKey<?>> tag,
        List<ComponentStackKey> candidates,
        long amount
    ) {
        int[] ids = builder.internCandidates(candidates);
        SlotMatchMode mode = SlotMatchMode.identity;
        for (ComponentStackKey c : candidates) {
            if (c.hasComponents()) {
                mode = SlotMatchMode.identityAndComponent;
                break;
            }
        }
        return new ConsumedInputSlot(tag, ids, amount, mode, Optional.empty());
    }

    public static ChannelSlot catalystInput(Builder builder, ComponentStackKey resource, long requiredCount) {
        SlotMatchMode mode = resource.hasComponents() ? SlotMatchMode.identityAndComponent : SlotMatchMode.identity;
        return new ChannelSlot(
            ChannelSlotKind.catalyst,
            Optional.empty(),
            new int[]{builder.internResource(resource)},
            requiredCount,
            0,
            0,
            Optional.empty(),
            mode
        );
    }

    public static OutputSlot output(Builder builder, ComponentStackKey resource, long amount) {
        return new OutputSlot(builder.internResource(resource), amount, 1.0f);
    }

    public static OutputSlot output(Builder builder, ComponentStackKey resource, long amount, float chance) {
        return new OutputSlot(builder.internResource(resource), amount, chance);
    }
}
