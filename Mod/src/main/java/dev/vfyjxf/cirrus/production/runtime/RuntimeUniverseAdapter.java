package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Lossless runtime adapter converting Cirrus's live {@link RawRecipeCatalogSnapshot} plus objective
 * {@link WorldTruthSnapshot} directly into a {@link RecipeUniverse} without any hardcoded mod/item IDs.
 *
 * <p>Preserves full stoichiometry, probabilistic outputs, durability/catalyst channels, runtime
 * {@link Item#getCraftingRemainingItem(ItemStack)} container returns, and accurate
 * {@link MetadataAvailability}.
 */
public final class RuntimeUniverseAdapter {

    private static final long maxSensibleAmount = 1_000_000_000L;
    private static final Namespace minecraftCraftingSystem = Namespace.ofMc("crafting");
    private static final Namespace itemContentType = Namespace.ofMc("item");
    private static final Namespace[] canonicalTagNamespaces = new Namespace[CanonicalRecipeTag.values().length];

    private static Namespace canonicalTagNamespace(CanonicalRecipeTag tag) {
        int ord = tag.ordinal();
        Namespace cached = canonicalTagNamespaces[ord];
        if (cached == null) {
            cached = CirrusNamespaces.ofInternal("canonical/" + tag.name());
            canonicalTagNamespaces[ord] = cached;
        }
        return cached;
    }

    /**
     * Resolves an item's crafting-remainder container (e.g. {@code water_bucket -> bucket})
     * strictly from runtime item metadata.
     */
    @FunctionalInterface
    public interface CraftingRemainderResolver {
        Optional<ComponentStackKey> resolveRemainder(ComponentStackKey inputItem);
    }

    private final CraftingRemainderResolver remainderResolver;

    public RuntimeUniverseAdapter() {
        this(RuntimeUniverseAdapter::resolveMinecraftCraftingRemainder);
    }

    public RuntimeUniverseAdapter(CraftingRemainderResolver remainderResolver) {
        this.remainderResolver = Objects.requireNonNull(remainderResolver, "remainderResolver");
    }

    public RecipeUniverse adapt(RawRecipeCatalogSnapshot snapshot, WorldTruthSnapshot worldTruth) {
        return adapt(snapshot, worldTruth, !worldTruth.worldSources().isEmpty());
    }

    public RecipeUniverse adapt(
        RawRecipeCatalogSnapshot snapshot,
        WorldTruthSnapshot worldTruth,
        boolean completeWorldTruth
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(worldTruth, "worldTruth");

        RecipeUniverse.Builder builder = RecipeUniverse.builder(snapshot.version())
                .worldTruth(worldTruth);

        // Pre-intern world-truth resources so they are addressable even if no recipe outputs them.
        for (ComponentStackKey wsKey : worldTruth.worldSources().keySet()) {
            builder.internResource(wsKey);
        }
        for (ComponentStackKey facKey : worldTruth.inWorldFacilities()) {
            builder.internResource(facKey);
        }

        boolean sawDuration = false;
        boolean sawEnergy = false;
        boolean sawChance = false;
        Map<ComponentStackKey, Optional<ComponentStackKey>> remainderCache = new HashMap<>(512);
        Map<Namespace, MachineCapabilityId> capCache = new HashMap<>(64);

        // Reuse per-recipe scratch lists across all 20k-100k raw recipes to eliminate GC churn.
        List<ProducedOutputSlot> outputs = new ArrayList<>(8);
        List<ConsumedInputSlot> consumedInputs = new ArrayList<>(12);
        List<int[]> consumedInputPoolMembers = new ArrayList<>(12);
        List<ChannelRequirement> channels = new ArrayList<>(4);
        List<ContainerReturnSlot> containerReturns = new ArrayList<>(4);
        Set<Namespace> canonicalTagNs = new LinkedHashSet<>(8);

        for (RawRecipeRecord raw : snapshot.recipes()) {
            if (raw == null) {
                continue;
            }
            outputs.clear();
            boolean invalid = false;
            List<RawOutputSlot> rawOuts = raw.outputs();
            for (int oi = 0, oSz = rawOuts.size(); oi < oSz; oi++) {
                RawOutputSlot out = rawOuts.get(oi);
                if (out == null || out.amount() <= 0L || out.amount() > maxSensibleAmount) {
                    invalid = true;
                    break;
                }
                int resId = builder.internResource(out.resource());
                outputs.add(new ProducedOutputSlot(resId, out.amount(), out.chance()));
                if (Float.compare(out.chance(), 1.0f) != 0) {
                    sawChance = true;
                }
            }
            if (invalid) {
                continue;
            }

            consumedInputs.clear();
            consumedInputPoolMembers.clear();
            channels.clear();
            containerReturns.clear();
            int totalInputSlots = 0;

            List<RawIngredientSlot> rawIns = raw.inputs();
            for (int ii = 0, iSz = rawIns.size(); ii < iSz; ii++) {
                RawIngredientSlot in = rawIns.get(ii);
                if (in == null || (in.candidates().isEmpty() && in.predicate().isEmpty())) {
                    invalid = true;
                    break;
                }
                if (in.amount() < 0L || in.amount() > maxSensibleAmount) {
                    invalid = true;
                    break;
                }
                List<ComponentStackKey> cands = in.candidates();
                int cSz = cands.size();
                int[] candIds = new int[cSz];
                for (int i = 0; i < cSz; i++) {
                    candIds[i] = builder.internResource(cands.get(i));
                }
                if (cSz == 0 && in.predicate().isEmpty()) {
                    invalid = true;
                    break;
                }
                int poolId = builder.internPool(in.tagKey(), candIds);
                if (in.catalyst()) {
                    long requiredCount = in.amount() > 0L ? in.amount() : 1L;
                    channels.add(
                        new ChannelRequirement(
                            ChannelKind.catalyst,
                            poolId,
                            requiredCount,
                            in.durabilityCostPerBatch(),
                            in.maxDurability()
                        )
                    );
                } else {
                    totalInputSlots++;
                    consumedInputs.add(
                        new ConsumedInputSlot(poolId, in.amount(), in.matchMode(), in.predicate())
                    );
                    consumedInputPoolMembers.add(candIds);
                    // Extract objective runtime crafting remainder (e.g., bucket/bottle/bowl) on singleton inputs.
                    if (cSz == 1 && isVanillaCraftingSystem(raw.systemId())) {
                        ComponentStackKey sole = cands.getFirst();
                        Optional<ComponentStackKey> remainder = remainderCache.computeIfAbsent(
                            sole,
                            remainderResolver::resolveRemainder
                        );
                        if (remainder.isPresent() && !remainder.get().equals(sole)) {
                            int retResId = builder.internResource(remainder.get());
                            containerReturns.add(new ContainerReturnSlot(retResId, in.amount()));
                        }
                    }
                }
            }
            if (invalid) {
                continue;
            }

            boolean handCraftable = isHandCraftable(raw, totalInputSlots);
            boolean suspiciousJeiDisplay = isDisplayOnlyRecord(raw);

            canonicalTagNs.clear();
            for (CanonicalRecipeTag tag : raw.canonicalTags()) {
                canonicalTagNs.add(canonicalTagNamespace(tag));
            }
            MachineCapabilityId cap = capCache.computeIfAbsent(raw.systemId(), MachineCapabilityId::new);

            long durationTicks = extractDurationTicks(raw.recipeValues());
            long energyFe = extractEnergyFe(raw.recipeValues());
            if (durationTicks > 0L) {
                sawDuration = true;
            }
            if (energyFe > 0L) {
                sawEnergy = true;
            }

            // Structural JEI info/compatibility showcase & 1-of-N selector disambiguation (zero hardcoding):
            // 1. Genuine 1-of-N variant selectors (Chipped/Chisel self-pool exchange or same-item NBT
            //    variants like dyed backpacks) split into N individual 1-output recipes (exact 1:1 mass).
            // 2. Cross-mod / catalyst-free Tier-C multi-output JEI info showcases (e.g. "Supported Pipes"
            //    listing 40 pipes from 10 mods) are marked displayOnly so they can NEVER print endgame items.
            if (!suspiciousJeiDisplay && isJeiShowcaseDisplayOnly(raw, outputs, consumedInputs, consumedInputPoolMembers, channels, builder)) {
                suspiciousJeiDisplay = true;
            }
            if (!suspiciousJeiDisplay && isOneOfNSelectorRecipe(outputs, consumedInputs, consumedInputPoolMembers, builder)) {
                IntOpenHashSet emittedOutputIds = new IntOpenHashSet(outputs.size() * 2);
                int choiceIndex = 0;
                for (ProducedOutputSlot out : outputs) {
                    if (!emittedOutputIds.add(out.resourceId())) {
                        continue;
                    }
                    int idx = choiceIndex++;
                    Optional<ResourceLocation> splitId = raw.explicitId().map(
                        rl -> ResourceLocation.fromNamespaceAndPath(
                            rl.getNamespace(),
                            rl.getPath() + "/choice_" + idx
                        )
                    );
                    builder.addRecipe(
                        raw.systemId(),
                        splitId,
                        cap,
                        raw.machines(),
                        handCraftable,
                        raw.evidenceTier(),
                        raw.structuralFidelity(),
                        raw.systemTags(),
                        canonicalTagNs,
                        false,
                        consumedInputs,
                        containerReturns,
                        channels,
                        List.of(out),
                        durationTicks,
                        energyFe,
                        raw.sourceRef()
                    );
                }
                continue;
            }

            builder.addRecipe(
                raw.systemId(),
                raw.explicitId(),
                cap,
                raw.machines(),
                handCraftable,
                raw.evidenceTier(),
                raw.structuralFidelity(),
                raw.systemTags(),
                canonicalTagNs,
                suspiciousJeiDisplay,
                consumedInputs,
                containerReturns,
                channels,
                outputs,
                durationTicks,
                energyFe,
                raw.sourceRef()
            );
        }

        builder.metadataAvailability(
            new MetadataAvailability(
                sawDuration,
                sawEnergy,
                sawChance,
                true,
                completeWorldTruth && !worldTruth.worldSources().isEmpty()
            )
        );
        return builder.build();
    }

    /**
     * Detects genuine 1-of-N mutually exclusive variant-selector recipes purely from stoichiometry
     * (zero mod/item hardcoding):
     * <ul>
     *     <li><b>Self-pool equivalence selector</b>: {@code P(a) -> {v_1(a), ..., v_M(a)}} where
     *         {@code >= 2} and {@code >= 80%} of deterministic outputs belong to an input pool with
     *         identical quantity (e.g. Chipped, Chisel, Rechiseled, FramedBlocks).</li>
     *     <li><b>Same-item NBT/component variant selector</b>: all distinct deterministic outputs share
     *         the exact same base item/fluid Registry ID, differing only in components (e.g. dyed or
     *         tiered backpacks/chests).</li>
     * </ul>
     */
    private static boolean isOneOfNSelectorRecipe(
        List<ProducedOutputSlot> outputs,
        List<ConsumedInputSlot> consumedInputs,
        List<int[]> consumedInputPoolMembers,
        RecipeUniverse.Builder builder
    ) {
        int outCount = outputs.size();
        if (outCount < 2) {
            return false;
        }
        long commonAmount = outputs.getFirst().amount();
        IntOpenHashSet distinctOutputIds = new IntOpenHashSet(outCount * 2);
        for (int i = 0; i < outCount; i++) {
            ProducedOutputSlot out = outputs.get(i);
            if (Float.compare(out.chance(), 1.0f) != 0 || out.amount() != commonAmount) {
                return false;
            }
            distinctOutputIds.add(out.resourceId());
        }
        if (distinctOutputIds.size() < 2) {
            return false;
        }

        // Signature 1: Self-pool equivalence selector.
        if (matchesSelfPoolSelector(outputs, commonAmount, consumedInputs, consumedInputPoolMembers)) {
            return true;
        }

        // Signature 2: Same-item multi-component/NBT variant selector.
        return allOutputsShareBaseRegistryId(outputs, builder);
    }

    /**
     * Detects Tier-C (JEI-scraped) non-craftable compatibility / information showcase grids (e.g.
     * "Supported Pipes" listing dozens of pipes from unrelated mods as OUTPUT slots) purely from
     * structural evidence: {@code >= 4} uniform deterministic outputs that are NEITHER a self-pool
     * exchange NOR same-item NBT variants AND either span {@code >= 2} distinct mod namespaces or
     * have no registered workstation/catalyst.
     */
    private static boolean isJeiShowcaseDisplayOnly(
        RawRecipeRecord raw,
        List<ProducedOutputSlot> outputs,
        List<ConsumedInputSlot> consumedInputs,
        List<int[]> consumedInputPoolMembers,
        List<ChannelRequirement> channels,
        RecipeUniverse.Builder builder
    ) {
        if (raw.evidenceTier() != RecipeEvidenceTier.tierC) {
            return false;
        }
        int outCount = outputs.size();
        if (outCount < 4) {
            return false;
        }
        long commonAmount = outputs.getFirst().amount();
        if (commonAmount > 4L) {
            return false;
        }
        IntOpenHashSet distinctOutputIds = new IntOpenHashSet(outCount * 2);
        Set<String> outputNamespaces = new LinkedHashSet<>(4);
        for (int i = 0; i < outCount; i++) {
            ProducedOutputSlot out = outputs.get(i);
            if (Float.compare(out.chance(), 1.0f) != 0 || out.amount() != commonAmount) {
                return false;
            }
            distinctOutputIds.add(out.resourceId());
            ResourceLocation loc = builder.resourceOf(out.resourceId()).location();
            if (loc != null) {
                outputNamespaces.add(loc.getNamespace());
            }
        }
        if (distinctOutputIds.size() < 4) {
            return false;
        }
        if (matchesSelfPoolSelector(outputs, commonAmount, consumedInputs, consumedInputPoolMembers)
                || allOutputsShareBaseRegistryId(outputs, builder)) {
            return false;
        }
        boolean crossNamespaceGrid = outputNamespaces.size() >= 2;
        boolean machineFreeInfoGrid = raw.machines().isEmpty() && channels.isEmpty() && consumedInputs.size() <= 2;
        return crossNamespaceGrid || machineFreeInfoGrid;
    }

    private static boolean matchesSelfPoolSelector(
        List<ProducedOutputSlot> outputs,
        long commonAmount,
        List<ConsumedInputSlot> consumedInputs,
        List<int[]> consumedInputPoolMembers
    ) {
        int outCount = outputs.size();
        for (int i = 0; i < consumedInputs.size(); i++) {
            int[] members = consumedInputPoolMembers.get(i);
            if (members.length < 2 || consumedInputs.get(i).amount() != commonAmount) {
                continue;
            }
            IntOpenHashSet poolSet = new IntOpenHashSet(members.length * 2);
            for (int m : members) {
                poolSet.add(m);
            }
            int overlap = 0;
            for (int k = 0; k < outCount; k++) {
                if (poolSet.contains(outputs.get(k).resourceId())) {
                    overlap++;
                }
            }
            if (overlap >= 2 && overlap * 5 >= outCount * 4) {
                return true;
            }
        }
        return false;
    }

    private static boolean allOutputsShareBaseRegistryId(
        List<ProducedOutputSlot> outputs,
        RecipeUniverse.Builder builder
    ) {
        ComponentStackKey firstKey = builder.resourceOf(outputs.getFirst().resourceId());
        ResourceLocation firstLoc = firstKey.location();
        if (firstLoc == null) {
            return false;
        }
        Namespace firstType = firstKey.contentTypeId();
        for (int i = 1; i < outputs.size(); i++) {
            ComponentStackKey k = builder.resourceOf(outputs.get(i).resourceId());
            if (!firstType.equals(k.contentTypeId()) || !firstLoc.equals(k.location())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isVanillaCraftingSystem(Namespace systemId) {
        return minecraftCraftingSystem.equals(systemId) || "minecraft:crafting".equals(systemId.toString());
    }

    private static boolean isHandCraftable(RawRecipeRecord raw, int totalInputSlots) {
        if (raw.machines().isEmpty()) {
            return true;
        }
        return isVanillaCraftingSystem(raw.systemId()) && totalInputSlots <= 4;
    }

    private static boolean isDisplayOnlyRecord(RawRecipeRecord raw) {
        String src = raw.sourceKind().toLowerCase(Locale.ROOT);
        if (src.contains("display") || src.contains("info")) {
            return true;
        }
        for (Namespace tag : raw.systemTags()) {
            String path = tag.path().toLowerCase(Locale.ROOT);
            if (path.contains("display") || path.contains("information") || path.contains("non_craftable")) {
                return true;
            }
        }
        return false;
    }

    private static long extractDurationTicks(Map<Namespace, Double> values) {
        if (values.isEmpty()) {
            return 0L;
        }
        for (Map.Entry<Namespace, Double> e : values.entrySet()) {
            String path = e.getKey().path().toLowerCase(Locale.ROOT);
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
        for (Map.Entry<Namespace, Double> e : values.entrySet()) {
            String path = e.getKey().path().toLowerCase(Locale.ROOT);
            if ("energy".equals(path) || "fe".equals(path) || "rf".equals(path)) {
                double v = e.getValue();
                if (Double.isFinite(v) && v > 0.0) {
                    return Math.round(v);
                }
            }
        }
        return 0L;
    }

    private static Optional<ComponentStackKey> resolveMinecraftCraftingRemainder(ComponentStackKey inputKey) {
        if (!itemContentType.equals(inputKey.contentTypeId()) || inputKey.location() == null) {
            return Optional.empty();
        }
        try {
            ResourceLocation loc = inputKey.location();
            if (!BuiltInRegistries.ITEM.containsKey(loc)) {
                return Optional.empty();
            }
            Item item = BuiltInRegistries.ITEM.get(loc);
            ItemStack probe = new ItemStack(item);
            if (probe.isEmpty()) {
                return Optional.empty();
            }
            ItemStack remainder = item.getCraftingRemainingItem(probe);
            if (remainder.isEmpty()) {
                return Optional.empty();
            }
            return ComponentStackKey.fromItemStack(remainder);
        } catch (RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
    }
}
