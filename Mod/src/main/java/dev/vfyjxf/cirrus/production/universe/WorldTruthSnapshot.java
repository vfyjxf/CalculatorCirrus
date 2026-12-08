package dev.vfyjxf.cirrus.production.universe;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of objective world-truth facts extracted from runtime registries
 * (LootTables, EntityType attributes, WorldGen, explicit container-fluid links), optionally
 * enriched with seeded Monte Carlo simulation evidence (empirical chunk abundance, loot-roll
 * yields, drop probabilities, and dimension gating). Contains zero hardcoded mod or item assumptions.
 */
public record WorldTruthSnapshot(
    Map<StackKey, WorldSourceFact> worldSources,
    Set<StackKey> inWorldFacilities,
    Map<StackKey, StackKey> containerFluidLinks,
    Map<StackKey, MonteCarloResourceEvidence> monteCarloEvidence,
    @Nullable MonteCarloMetadata monteCarloMetadata
) {

    public static final WorldTruthSnapshot empty = new WorldTruthSnapshot(
        Map.of(),
        Set.of(),
        Map.of(),
        Map.of(),
        null
    );

    public enum WorldSourceKind {
        blockDrop,
        naturalFluid,
        mobDrop,
        chestLoot,
        archaeologyOrGameplay
    }

    public record WorldSourceFact(
        StackKey resource,
        WorldSourceKind kind,
        double objectiveDifficulty,
        boolean reusableCatalyst
    ) {
        public WorldSourceFact {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(kind, "kind");
            if (!Double.isFinite(objectiveDifficulty) || objectiveDifficulty < 0.0) {
                throw new IllegalArgumentException("objectiveDifficulty must be finite >= 0: " + objectiveDifficulty);
            }
        }
    }

    /**
     * Metadata describing an optional Monte Carlo world-generation / loot-table sampling run
     * (e.g. Cirrus in-game sampler, JER-style export, or offline benchmark simulation).
     */
    public record MonteCarloMetadata(
        String sourceTag,
        long seed,
        int chunksSampled,
        int lootRollsPerTable,
        Set<String> dimensionsSampled
    ) {
        public MonteCarloMetadata {
            Objects.requireNonNull(sourceTag, "sourceTag");
            Objects.requireNonNull(dimensionsSampled, "dimensionsSampled");
            chunksSampled = Math.max(0, chunksSampled);
            lootRollsPerTable = Math.max(0, lootRollsPerTable);
            dimensionsSampled = Collections.unmodifiableSet(new LinkedHashSet<>(dimensionsSampled));
        }
    }

    /**
     * Empirical acquisition statistics for a single resource gathered via Monte Carlo sampling
     * of world generation and/or loot tables.
     */
    public record MonteCarloResourceEvidence(
        StackKey resource,
        WorldSourceKind primaryKind,
        String primaryDimension,
        double expectedYieldPerChunk,
        double expectedYieldPerRoll,
        double hitProbability,
        int sampleCount
    ) {
        public MonteCarloResourceEvidence {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(primaryKind, "primaryKind");
            primaryDimension = primaryDimension == null ? "" : primaryDimension.trim();
            if (!Double.isFinite(expectedYieldPerChunk) || expectedYieldPerChunk < 0.0) {
                throw new IllegalArgumentException("expectedYieldPerChunk must be finite >= 0");
            }
            if (!Double.isFinite(expectedYieldPerRoll) || expectedYieldPerRoll < 0.0) {
                throw new IllegalArgumentException("expectedYieldPerRoll must be finite >= 0");
            }
            if (!Double.isFinite(hitProbability) || hitProbability < 0.0 || hitProbability > 1.0) {
                throw new IllegalArgumentException("hitProbability must be in [0, 1]");
            }
            sampleCount = Math.max(0, sampleCount);
        }

        public boolean isDimensionGated() {
            if (primaryDimension.isEmpty()) {
                return false;
            }
            String norm = primaryDimension.toLowerCase(Locale.ROOT);
            return !"minecraft:overworld".equals(norm) && !"overworld".equals(norm);
        }

        public double dimensionMultiplier() {
            if (primaryDimension.isEmpty()) {
                return 1.0;
            }
            String norm = primaryDimension.toLowerCase(Locale.ROOT);
            if ("minecraft:overworld".equals(norm) || "overworld".equals(norm)) {
                return 1.0;
            }
            if ("minecraft:the_nether".equals(norm) || "the_nether".equals(norm)) {
                return 2.2;
            }
            if ("minecraft:the_end".equals(norm) || "the_end".equals(norm)) {
                return 3.5;
            }
            return 2.5;
        }

        /**
         * Principled empirical difficulty derived strictly from abundance, hit probability,
         * source kind, and dimension accessibility (zero item/mod hardcoding).
         */
        public double empiricalDifficulty() {
            double dimMult = dimensionMultiplier();
            double safeHit = Math.max(0.005, hitProbability);
            return switch (primaryKind) {
                case naturalFluid -> 0.25 * dimMult;
                case blockDrop -> {
                    double abundance = expectedYieldPerChunk > 0.0
                            ? expectedYieldPerChunk
                            : Math.max(0.1, expectedYieldPerRoll * safeHit);
                    // High-abundance terrain/common ore (>=10/chunk) -> ~0.6..1.5; rare ore (0.1/chunk) -> ~9..14
                    double base = 0.6 + 2.4 / Math.sqrt(abundance + 0.04);
                    yield Math.min(60.0, base * dimMult);
                }
                case mobDrop -> {
                    double perKill = Math.max(0.005, expectedYieldPerRoll);
                    double base = 1.8 + 2.5 / Math.sqrt(perKill) + (safeHit < 0.1 ? 3.5 / Math.sqrt(safeHit) : 0.0);
                    yield Math.min(80.0, base * dimMult);
                }
                case chestLoot -> {
                    double base = 10.0 + 6.0 / Math.sqrt(safeHit);
                    yield Math.min(100.0, base * dimMult);
                }
                case archaeologyOrGameplay -> {
                    double base = 5.0 + 4.0 / Math.sqrt(safeHit);
                    yield Math.min(80.0, base * dimMult);
                }
            };
        }

        public boolean isRareOrLowConfidence() {
            return hitProbability < 0.05
                    || (expectedYieldPerChunk > 0.0 && expectedYieldPerChunk < 0.25)
                    || empiricalDifficulty() >= 15.0;
        }
    }

    public WorldTruthSnapshot(
        Map<StackKey, WorldSourceFact> worldSources,
        Set<StackKey> inWorldFacilities,
        Map<StackKey, StackKey> containerFluidLinks
    ) {
        this(worldSources, inWorldFacilities, containerFluidLinks, Map.of(), null);
    }

    public WorldTruthSnapshot {
        Objects.requireNonNull(worldSources, "worldSources");
        Objects.requireNonNull(inWorldFacilities, "inWorldFacilities");
        Objects.requireNonNull(containerFluidLinks, "containerFluidLinks");
        Objects.requireNonNull(monteCarloEvidence, "monteCarloEvidence");
        worldSources = Collections.unmodifiableMap(new LinkedHashMap<>(worldSources));
        inWorldFacilities = Collections.unmodifiableSet(new LinkedHashSet<>(inWorldFacilities));
        containerFluidLinks = Collections.unmodifiableMap(new LinkedHashMap<>(containerFluidLinks));
        monteCarloEvidence = Collections.unmodifiableMap(new LinkedHashMap<>(monteCarloEvidence));
    }

    public boolean isEmpty() {
        return worldSources.isEmpty()
                && inWorldFacilities.isEmpty()
                && containerFluidLinks.isEmpty()
                && monteCarloEvidence.isEmpty();
    }

    public boolean hasMonteCarloEvidence() {
        return !monteCarloEvidence.isEmpty();
    }

    /**
     * Returns the best available objective acquisition difficulty for {@code resource}, preferring
     * empirical Monte Carlo statistics when present and falling back to static registry difficulty.
     */
    public double effectiveDifficulty(StackKey resource) {
        MonteCarloResourceEvidence mc = monteCarloEvidence.get(resource);
        WorldSourceFact fact = worldSources.get(resource);
        if (mc != null && mc.sampleCount() > 0) {
            double emp = mc.empiricalDifficulty();
            if (fact != null) {
                // Blend static attribute difficulty (e.g. mob HP/armor) with empirical drop rarity.
                return mc.primaryKind() == WorldSourceKind.mobDrop
                        ? Math.max(emp, 0.5 * fact.objectiveDifficulty() + 0.5 * emp)
                        : emp;
            }
            return emp;
        }
        return fact != null ? fact.objectiveDifficulty() : Double.POSITIVE_INFINITY;
    }

    public WorldTruthSnapshot mergeWith(WorldTruthSnapshot overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (overlay.isEmpty()) {
            return this;
        }
        if (this.isEmpty()) {
            return overlay;
        }
        Builder b = builder();
        for (WorldSourceFact f : worldSources.values()) {
            b.worldSource(f.resource(), f.kind(), f.objectiveDifficulty(), f.reusableCatalyst());
        }
        for (WorldSourceFact f : overlay.worldSources().values()) {
            b.worldSource(f.resource(), f.kind(), f.objectiveDifficulty(), f.reusableCatalyst());
        }
        inWorldFacilities.forEach(b::inWorldFacility);
        overlay.inWorldFacilities().forEach(b::inWorldFacility);
        containerFluidLinks.forEach(b::containerFluidLink);
        overlay.containerFluidLinks().forEach(b::containerFluidLink);
        monteCarloEvidence.values().forEach(b::monteCarloEvidence);
        overlay.monteCarloEvidence().values().forEach(b::monteCarloEvidence);
        MonteCarloMetadata meta = overlay.monteCarloMetadata() != null
                ? overlay.monteCarloMetadata()
                : monteCarloMetadata;
        if (meta != null) {
            b.monteCarloMetadata(meta);
        }
        return b.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<StackKey, WorldSourceFact> worldSources = new LinkedHashMap<>();
        private final Set<StackKey> inWorldFacilities = new LinkedHashSet<>();
        private final Map<StackKey, StackKey> containerFluidLinks = new LinkedHashMap<>();
        private final Map<StackKey, MonteCarloResourceEvidence> monteCarloEvidence = new LinkedHashMap<>();
        private @Nullable MonteCarloMetadata monteCarloMetadata;

        private Builder() {}

        public Builder worldSource(
            StackKey resource,
            WorldSourceKind kind,
            double objectiveDifficulty,
            boolean reusableCatalyst
        ) {
            Objects.requireNonNull(resource, "resource");
            WorldSourceFact candidate = new WorldSourceFact(resource, kind, objectiveDifficulty, reusableCatalyst);
            worldSources.merge(
                resource,
                candidate,
                (existing, incoming) -> incoming.objectiveDifficulty() < existing.objectiveDifficulty()
                        ? incoming
                        : existing
            );
            return this;
        }

        public Builder inWorldFacility(StackKey facility) {
            inWorldFacilities.add(Objects.requireNonNull(facility, "facility"));
            return this;
        }

        public Builder containerFluidLink(StackKey containerItem, StackKey fluidKey) {
            containerFluidLinks.put(
                Objects.requireNonNull(containerItem, "containerItem"),
                Objects.requireNonNull(fluidKey, "fluidKey")
            );
            return this;
        }

        public Builder monteCarloEvidence(MonteCarloResourceEvidence evidence) {
            Objects.requireNonNull(evidence, "evidence");
            monteCarloEvidence.merge(
                evidence.resource(),
                evidence,
                (existing, incoming) -> incoming.empiricalDifficulty() < existing.empiricalDifficulty()
                        ? incoming
                        : existing
            );
            // Ensure Monte Carlo discoveries are also visible as WorldSourceFacts at empirical difficulty.
            worldSource(
                evidence.resource(),
                evidence.primaryKind(),
                evidence.empiricalDifficulty(),
                false
            );
            return this;
        }

        public Builder monteCarloMetadata(@Nullable MonteCarloMetadata metadata) {
            this.monteCarloMetadata = metadata;
            return this;
        }

        public WorldTruthSnapshot build() {
            return new WorldTruthSnapshot(
                worldSources,
                inWorldFacilities,
                containerFluidLinks,
                monteCarloEvidence,
                monteCarloMetadata
            );
        }
    }
}
