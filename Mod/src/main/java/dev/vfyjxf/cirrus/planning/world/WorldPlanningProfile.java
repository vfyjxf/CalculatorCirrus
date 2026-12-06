package dev.vfyjxf.cirrus.planning.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cirrus.CirrusConstants;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Layer 2 per-save planning profile defining base material boundaries, owned machines and
 * catalysts, route pin/ban rules, tag member preferences, per-system exotic opt-ins,
 * Layer 1 pass overrides, and composable {@link StrategyConfig} + saved presets.
 *
 * <p>Uses strongly-typed {@link ResourceLocation}, {@link ComponentStackKey}, {@link MachineEntry},
 * {@link MachineCapabilityId}, {@link CompiledRecipeKey}, {@link Namespace}, and {@link TagKey}
 * identifiers throughout and serializes losslessly to/from JSON via Mojang {@link Codec}.
 */
public record WorldPlanningProfile(
    ResourceLocation profileId,
    String displayName,
    Set<ComponentStackKey> promotedBaseSources,
    Set<ComponentStackKey> demotedBaseSources,
    Map<MachineCapabilityId, Integer> ownedMachineCapabilities,
    Map<MachineEntry, Integer> ownedMachines,
    Map<ComponentStackKey, Long> ownedCatalysts,
    Set<CompiledRecipeKey> pinnedRecipes,
    Set<CompiledRecipeKey> bannedRecipes,
    Set<Namespace> preferredSystems,
    Set<Namespace> bannedSystems,
    Set<Namespace> optInExoticSystems,
    Map<TagKey<?>, ComponentStackKey> preferredTagMembers,
    Map<Namespace, Boolean> purificationPassOverrides,
    StrategyConfig strategy,
    List<StrategyConfig.StrategyPreset> savedStrategyPresets
) {

    public static final ResourceLocation defaultProfileId = ResourceLocation.fromNamespaceAndPath(
        CirrusConstants.modId,
        "default"
    );

    public record OwnedCapabilityEntry(MachineCapabilityId capability, int count) {
        public static final Codec<OwnedCapabilityEntry> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                PlanningCodecs.capabilityCodec.fieldOf("capability").forGetter(OwnedCapabilityEntry::capability),
                Codec.INT.optionalFieldOf("count", 1).forGetter(OwnedCapabilityEntry::count)
            ).apply(inst, OwnedCapabilityEntry::new)
        );
    }

    public record OwnedMachineEntry(MachineEntry machine, int count) {
        public static final Codec<OwnedMachineEntry> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                PlanningCodecs.machineEntryCodec.fieldOf("machine").forGetter(OwnedMachineEntry::machine),
                Codec.INT.optionalFieldOf("count", 1).forGetter(OwnedMachineEntry::count)
            ).apply(inst, OwnedMachineEntry::new)
        );
    }

    public record OwnedCatalystEntry(ComponentStackKey resource, long count) {
        public static final Codec<OwnedCatalystEntry> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                PlanningCodecs.resourceKeyCodec.fieldOf("resource").forGetter(OwnedCatalystEntry::resource),
                Codec.LONG.optionalFieldOf("count", 1L).forGetter(OwnedCatalystEntry::count)
            ).apply(inst, OwnedCatalystEntry::new)
        );
    }

    public record PreferredTagMemberEntry(TagKey<?> tag, ComponentStackKey member) {
        public static final Codec<PreferredTagMemberEntry> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                PlanningCodecs.tagKeyCodec.fieldOf("tag").forGetter(PreferredTagMemberEntry::tag),
                PlanningCodecs.resourceKeyCodec.fieldOf("member").forGetter(PreferredTagMemberEntry::member)
            ).apply(inst, PreferredTagMemberEntry::new)
        );
    }

    public record PassOverrideEntry(Namespace passId, boolean enabled) {
        public static final Codec<PassOverrideEntry> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                PlanningCodecs.namespaceCodec.fieldOf("passId").forGetter(PassOverrideEntry::passId),
                Codec.BOOL.fieldOf("enabled").forGetter(PassOverrideEntry::enabled)
            ).apply(inst, PassOverrideEntry::new)
        );
    }

    public static final Codec<WorldPlanningProfile> codec = RecordCodecBuilder.create(
        inst -> inst.group(
            ResourceLocation.CODEC.fieldOf("profileId").forGetter(WorldPlanningProfile::profileId),
            Codec.STRING.optionalFieldOf("displayName", "Default").forGetter(WorldPlanningProfile::displayName),
            PlanningCodecs.resourceKeyCodec.listOf().optionalFieldOf("promotedBaseSources", List.of())
                    .forGetter(p -> List.copyOf(p.promotedBaseSources())),
            PlanningCodecs.resourceKeyCodec.listOf().optionalFieldOf("demotedBaseSources", List.of())
                    .forGetter(p -> List.copyOf(p.demotedBaseSources())),
            OwnedCapabilityEntry.codec.listOf().optionalFieldOf("ownedMachineCapabilities", List.of())
                    .forGetter(WorldPlanningProfile::encodeOwnedCapabilities),
            OwnedMachineEntry.codec.listOf().optionalFieldOf("ownedMachines", List.of())
                    .forGetter(WorldPlanningProfile::encodeOwnedMachines),
            OwnedCatalystEntry.codec.listOf().optionalFieldOf("ownedCatalysts", List.of())
                    .forGetter(WorldPlanningProfile::encodeOwnedCatalysts),
            PlanningCodecs.recipeKeyCodec.listOf().optionalFieldOf("pinnedRecipes", List.of())
                    .forGetter(p -> List.copyOf(p.pinnedRecipes())),
            PlanningCodecs.recipeKeyCodec.listOf().optionalFieldOf("bannedRecipes", List.of())
                    .forGetter(p -> List.copyOf(p.bannedRecipes())),
            PlanningCodecs.namespaceCodec.listOf().optionalFieldOf("preferredSystems", List.of())
                    .forGetter(p -> List.copyOf(p.preferredSystems())),
            PlanningCodecs.namespaceCodec.listOf().optionalFieldOf("bannedSystems", List.of())
                    .forGetter(p -> List.copyOf(p.bannedSystems())),
            PlanningCodecs.namespaceCodec.listOf().optionalFieldOf("optInExoticSystems", List.of())
                    .forGetter(p -> List.copyOf(p.optInExoticSystems())),
            PreferredTagMemberEntry.codec.listOf().optionalFieldOf("preferredTagMembers", List.of())
                    .forGetter(WorldPlanningProfile::encodePreferredTagMembers),
            PassOverrideEntry.codec.listOf().optionalFieldOf("purificationPassOverrides", List.of())
                    .forGetter(WorldPlanningProfile::encodePassOverrides),
            StrategyConfig.codec.optionalFieldOf("strategy", StrategyConfig.balanced)
                    .forGetter(WorldPlanningProfile::strategy),
            StrategyConfig.StrategyPreset.codec.listOf().optionalFieldOf("savedStrategyPresets", List.of())
                    .forGetter(WorldPlanningProfile::savedStrategyPresets)
        ).apply(inst, WorldPlanningProfile::fromCodec)
    );

    public WorldPlanningProfile {
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(promotedBaseSources, "promotedBaseSources");
        Objects.requireNonNull(demotedBaseSources, "demotedBaseSources");
        Objects.requireNonNull(ownedMachineCapabilities, "ownedMachineCapabilities");
        Objects.requireNonNull(ownedMachines, "ownedMachines");
        Objects.requireNonNull(ownedCatalysts, "ownedCatalysts");
        Objects.requireNonNull(pinnedRecipes, "pinnedRecipes");
        Objects.requireNonNull(bannedRecipes, "bannedRecipes");
        Objects.requireNonNull(preferredSystems, "preferredSystems");
        Objects.requireNonNull(bannedSystems, "bannedSystems");
        Objects.requireNonNull(optInExoticSystems, "optInExoticSystems");
        Objects.requireNonNull(preferredTagMembers, "preferredTagMembers");
        Objects.requireNonNull(purificationPassOverrides, "purificationPassOverrides");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(savedStrategyPresets, "savedStrategyPresets");

        promotedBaseSources = Collections.unmodifiableSet(new LinkedHashSet<>(promotedBaseSources));
        demotedBaseSources = Collections.unmodifiableSet(new LinkedHashSet<>(demotedBaseSources));
        ownedMachineCapabilities = Collections.unmodifiableMap(new LinkedHashMap<>(ownedMachineCapabilities));
        ownedMachines = Collections.unmodifiableMap(new LinkedHashMap<>(ownedMachines));
        ownedCatalysts = Collections.unmodifiableMap(new LinkedHashMap<>(ownedCatalysts));
        pinnedRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(pinnedRecipes));
        bannedRecipes = Collections.unmodifiableSet(new LinkedHashSet<>(bannedRecipes));
        preferredSystems = Collections.unmodifiableSet(new LinkedHashSet<>(preferredSystems));
        bannedSystems = Collections.unmodifiableSet(new LinkedHashSet<>(bannedSystems));
        optInExoticSystems = Collections.unmodifiableSet(new LinkedHashSet<>(optInExoticSystems));
        preferredTagMembers = Collections.unmodifiableMap(new LinkedHashMap<>(preferredTagMembers));
        purificationPassOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(purificationPassOverrides));
        savedStrategyPresets = List.copyOf(savedStrategyPresets);
    }

    public static WorldPlanningProfile defaults() {
        return builder(defaultProfileId).displayName("Default").build();
    }

    public static Builder builder(ResourceLocation profileId) {
        return new Builder(profileId);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    private List<OwnedCapabilityEntry> encodeOwnedCapabilities() {
        List<OwnedCapabilityEntry> out = new ArrayList<>(ownedMachineCapabilities.size());
        for (var e : ownedMachineCapabilities.entrySet()) {
            out.add(new OwnedCapabilityEntry(e.getKey(), e.getValue()));
        }
        return out;
    }

    private List<OwnedMachineEntry> encodeOwnedMachines() {
        List<OwnedMachineEntry> out = new ArrayList<>(ownedMachines.size());
        for (var e : ownedMachines.entrySet()) {
            out.add(new OwnedMachineEntry(e.getKey(), e.getValue()));
        }
        return out;
    }

    private List<OwnedCatalystEntry> encodeOwnedCatalysts() {
        List<OwnedCatalystEntry> out = new ArrayList<>(ownedCatalysts.size());
        for (var e : ownedCatalysts.entrySet()) {
            out.add(new OwnedCatalystEntry(e.getKey(), e.getValue()));
        }
        return out;
    }

    private List<PreferredTagMemberEntry> encodePreferredTagMembers() {
        List<PreferredTagMemberEntry> out = new ArrayList<>(preferredTagMembers.size());
        for (var e : preferredTagMembers.entrySet()) {
            out.add(new PreferredTagMemberEntry(e.getKey(), e.getValue()));
        }
        return out;
    }

    private List<PassOverrideEntry> encodePassOverrides() {
        List<PassOverrideEntry> out = new ArrayList<>(purificationPassOverrides.size());
        for (var e : purificationPassOverrides.entrySet()) {
            out.add(new PassOverrideEntry(e.getKey(), e.getValue()));
        }
        return out;
    }

    private static WorldPlanningProfile fromCodec(
        ResourceLocation profileId,
        String displayName,
        List<ComponentStackKey> promotedBaseSources,
        List<ComponentStackKey> demotedBaseSources,
        List<OwnedCapabilityEntry> ownedCaps,
        List<OwnedMachineEntry> ownedMachines,
        List<OwnedCatalystEntry> ownedCatalysts,
        List<CompiledRecipeKey> pinnedRecipes,
        List<CompiledRecipeKey> bannedRecipes,
        List<Namespace> preferredSystems,
        List<Namespace> bannedSystems,
        List<Namespace> optInExoticSystems,
        List<PreferredTagMemberEntry> tagPrefs,
        List<PassOverrideEntry> passOverrides,
        StrategyConfig strategy,
        List<StrategyConfig.StrategyPreset> savedPresets
    ) {
        Map<MachineCapabilityId, Integer> capMap = new LinkedHashMap<>();
        for (OwnedCapabilityEntry e : ownedCaps) {
            if (e.count() > 0) {
                capMap.put(e.capability(), e.count());
            }
        }
        Map<MachineEntry, Integer> machMap = new LinkedHashMap<>();
        for (OwnedMachineEntry e : ownedMachines) {
            if (e.count() > 0) {
                machMap.put(e.machine(), e.count());
            }
        }
        Map<ComponentStackKey, Long> catMap = new LinkedHashMap<>();
        for (OwnedCatalystEntry e : ownedCatalysts) {
            if (e.count() > 0L) {
                catMap.put(e.resource(), e.count());
            }
        }
        Map<TagKey<?>, ComponentStackKey> tagMap = new LinkedHashMap<>();
        for (PreferredTagMemberEntry e : tagPrefs) {
            tagMap.put(e.tag(), e.member());
        }
        Map<Namespace, Boolean> passMap = new LinkedHashMap<>();
        for (PassOverrideEntry e : passOverrides) {
            passMap.put(e.passId(), e.enabled());
        }
        return new WorldPlanningProfile(
            profileId,
            displayName,
            new LinkedHashSet<>(promotedBaseSources),
            new LinkedHashSet<>(demotedBaseSources),
            capMap,
            machMap,
            catMap,
            new LinkedHashSet<>(pinnedRecipes),
            new LinkedHashSet<>(bannedRecipes),
            new LinkedHashSet<>(preferredSystems),
            new LinkedHashSet<>(bannedSystems),
            new LinkedHashSet<>(optInExoticSystems),
            tagMap,
            passMap,
            strategy,
            savedPresets
        );
    }

    public static final class Builder {
        private ResourceLocation profileId;
        private String displayName;
        private final Set<ComponentStackKey> promotedBaseSources = new LinkedHashSet<>();
        private final Set<ComponentStackKey> demotedBaseSources = new LinkedHashSet<>();
        private final Map<MachineCapabilityId, Integer> ownedMachineCapabilities = new LinkedHashMap<>();
        private final Map<MachineEntry, Integer> ownedMachines = new LinkedHashMap<>();
        private final Map<ComponentStackKey, Long> ownedCatalysts = new LinkedHashMap<>();
        private final Set<CompiledRecipeKey> pinnedRecipes = new LinkedHashSet<>();
        private final Set<CompiledRecipeKey> bannedRecipes = new LinkedHashSet<>();
        private final Set<Namespace> preferredSystems = new LinkedHashSet<>();
        private final Set<Namespace> bannedSystems = new LinkedHashSet<>();
        private final Set<Namespace> optInExoticSystems = new LinkedHashSet<>();
        private final Map<TagKey<?>, ComponentStackKey> preferredTagMembers = new LinkedHashMap<>();
        private final Map<Namespace, Boolean> purificationPassOverrides = new LinkedHashMap<>();
        private StrategyConfig strategy = StrategyConfig.balanced;
        private final List<StrategyConfig.StrategyPreset> savedStrategyPresets = new ArrayList<>();

        private Builder(ResourceLocation profileId) {
            this.profileId = Objects.requireNonNull(profileId, "profileId");
            this.displayName = profileId.getPath();
        }

        private Builder(WorldPlanningProfile src) {
            this.profileId = src.profileId;
            this.displayName = src.displayName;
            this.promotedBaseSources.addAll(src.promotedBaseSources);
            this.demotedBaseSources.addAll(src.demotedBaseSources);
            this.ownedMachineCapabilities.putAll(src.ownedMachineCapabilities);
            this.ownedMachines.putAll(src.ownedMachines);
            this.ownedCatalysts.putAll(src.ownedCatalysts);
            this.pinnedRecipes.addAll(src.pinnedRecipes);
            this.bannedRecipes.addAll(src.bannedRecipes);
            this.preferredSystems.addAll(src.preferredSystems);
            this.bannedSystems.addAll(src.bannedSystems);
            this.optInExoticSystems.addAll(src.optInExoticSystems);
            this.preferredTagMembers.putAll(src.preferredTagMembers);
            this.purificationPassOverrides.putAll(src.purificationPassOverrides);
            this.strategy = src.strategy;
            this.savedStrategyPresets.addAll(src.savedStrategyPresets);
        }

        public Builder profileId(ResourceLocation profileId) {
            this.profileId = Objects.requireNonNull(profileId, "profileId");
            return this;
        }

        public Builder displayName(String displayName) {
            this.displayName = Objects.requireNonNull(displayName, "displayName");
            return this;
        }

        public Builder promoteBaseSource(ComponentStackKey resource) {
            Objects.requireNonNull(resource, "resource");
            promotedBaseSources.add(resource);
            demotedBaseSources.remove(resource);
            return this;
        }

        public Builder demoteBaseSource(ComponentStackKey resource) {
            Objects.requireNonNull(resource, "resource");
            demotedBaseSources.add(resource);
            promotedBaseSources.remove(resource);
            return this;
        }

        public Builder ownMachineCapability(MachineCapabilityId capability, int count) {
            Objects.requireNonNull(capability, "capability");
            if (count <= 0) {
                ownedMachineCapabilities.remove(capability);
            } else {
                ownedMachineCapabilities.put(capability, count);
            }
            return this;
        }

        public Builder ownMachine(MachineEntry machine, int count) {
            Objects.requireNonNull(machine, "machine");
            if (count <= 0) {
                ownedMachines.remove(machine);
            } else {
                ownedMachines.put(machine, count);
            }
            return this;
        }

        public Builder ownCatalyst(ComponentStackKey resource, long count) {
            Objects.requireNonNull(resource, "resource");
            if (count <= 0L) {
                ownedCatalysts.remove(resource);
            } else {
                ownedCatalysts.put(resource, count);
            }
            return this;
        }

        public Builder pinRecipe(CompiledRecipeKey key) {
            Objects.requireNonNull(key, "key");
            pinnedRecipes.add(key);
            bannedRecipes.remove(key);
            return this;
        }

        public Builder banRecipe(CompiledRecipeKey key) {
            Objects.requireNonNull(key, "key");
            bannedRecipes.add(key);
            pinnedRecipes.remove(key);
            return this;
        }

        public Builder preferSystem(Namespace systemId) {
            Objects.requireNonNull(systemId, "systemId");
            preferredSystems.add(systemId);
            bannedSystems.remove(systemId);
            return this;
        }

        public Builder banSystem(Namespace systemId) {
            Objects.requireNonNull(systemId, "systemId");
            bannedSystems.add(systemId);
            preferredSystems.remove(systemId);
            return this;
        }

        public Builder optInExoticSystem(Namespace systemId) {
            optInExoticSystems.add(Objects.requireNonNull(systemId, "systemId"));
            return this;
        }

        public Builder preferTagMember(TagKey<?> tag, ComponentStackKey member) {
            preferredTagMembers.put(Objects.requireNonNull(tag, "tag"), Objects.requireNonNull(member, "member"));
            return this;
        }

        public Builder overridePurificationPass(Namespace passId, boolean enabled) {
            purificationPassOverrides.put(Objects.requireNonNull(passId, "passId"), enabled);
            return this;
        }

        public Builder strategy(StrategyConfig strategy) {
            this.strategy = Objects.requireNonNull(strategy, "strategy");
            return this;
        }

        public Builder saveStrategyPreset(StrategyConfig.StrategyPreset preset) {
            Objects.requireNonNull(preset, "preset");
            savedStrategyPresets.removeIf(p -> p.id().equals(preset.id()));
            savedStrategyPresets.add(preset);
            return this;
        }

        public WorldPlanningProfile build() {
            return new WorldPlanningProfile(
                profileId,
                displayName,
                promotedBaseSources,
                demotedBaseSources,
                ownedMachineCapabilities,
                ownedMachines,
                ownedCatalysts,
                pinnedRecipes,
                bannedRecipes,
                preferredSystems,
                bannedSystems,
                optInExoticSystems,
                preferredTagMembers,
                purificationPassOverrides,
                strategy,
                savedStrategyPresets
            );
        }
    }
}
