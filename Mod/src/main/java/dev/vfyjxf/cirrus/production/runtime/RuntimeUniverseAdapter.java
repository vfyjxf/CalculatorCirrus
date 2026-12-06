package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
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

        for (RawRecipeRecord raw : snapshot.recipes()) {
            if (raw == null) {
                continue;
            }
            List<ProducedOutputSlot> outputs = new ArrayList<>(raw.outputs().size());
            boolean invalid = false;
            for (RawOutputSlot out : raw.outputs()) {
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

            List<ConsumedInputSlot> consumedInputs = new ArrayList<>(raw.inputs().size());
            List<ChannelRequirement> channels = new ArrayList<>(2);
            List<ContainerReturnSlot> containerReturns = new ArrayList<>(2);
            int totalInputSlots = 0;

            for (RawIngredientSlot in : raw.inputs()) {
                if (in == null || (in.candidates().isEmpty() && in.predicate().isEmpty())) {
                    invalid = true;
                    break;
                }
                if (in.amount() < 0L || in.amount() > maxSensibleAmount) {
                    invalid = true;
                    break;
                }
                int[] candIds = new int[in.candidates().size()];
                for (int i = 0; i < in.candidates().size(); i++) {
                    candIds[i] = builder.internResource(in.candidates().get(i));
                }
                if (candIds.length == 0 && in.predicate().isEmpty()) {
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
                    // Extract objective runtime crafting remainder (e.g., bucket/bottle/bowl) on singleton inputs.
                    if (in.candidates().size() == 1 && isVanillaCraftingSystem(raw.systemId())) {
                        ComponentStackKey sole = in.candidates().getFirst();
                        Optional<ComponentStackKey> remainder = remainderResolver.resolveRemainder(sole);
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

            Set<Namespace> canonicalTagNs = new LinkedHashSet<>(raw.canonicalTags().size());
            for (CanonicalRecipeTag tag : raw.canonicalTags()) {
                canonicalTagNs.add(CirrusNamespaces.ofInternal("canonical/" + tag.name()));
            }

            long durationTicks = extractDurationTicks(raw.recipeValues());
            long energyFe = extractEnergyFe(raw.recipeValues());
            if (durationTicks > 0L) {
                sawDuration = true;
            }
            if (energyFe > 0L) {
                sawEnergy = true;
            }

            builder.addRecipe(
                raw.systemId(),
                raw.explicitId(),
                new MachineCapabilityId(raw.systemId()),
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
