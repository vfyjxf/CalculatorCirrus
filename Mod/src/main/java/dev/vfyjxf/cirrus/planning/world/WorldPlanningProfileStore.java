package dev.vfyjxf.cirrus.planning.world;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cloudlib.api.util.Games;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Per-save multi-profile Layer 2 configuration store supporting switching between multiple
 * {@link WorldPlanningProfile} presets within the same save, NeoForge {@link SavedData}
 * persistence, and lossless JSON import/export for sharing and modpack distribution.
 */
public final class WorldPlanningProfileStore extends SavedData {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus WorldProfiles");
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String dataName = "calculator_cirrus_world_planning_profiles";
    private static final String nbtDataKey = "profiles_bundle";

    public record ProfileBundle(
        int schemaVersion,
        ResourceLocation activeProfileId,
        List<WorldPlanningProfile> profiles
    ) {
        public static final int currentSchemaVersion = 1;

        public static final Codec<ProfileBundle> codec = RecordCodecBuilder.create(
            inst -> inst.group(
                Codec.INT.optionalFieldOf("schemaVersion", currentSchemaVersion).forGetter(ProfileBundle::schemaVersion),
                ResourceLocation.CODEC.optionalFieldOf("activeProfileId", WorldPlanningProfile.defaultProfileId)
                        .forGetter(ProfileBundle::activeProfileId),
                WorldPlanningProfile.codec.listOf().optionalFieldOf("profiles", List.of())
                        .forGetter(ProfileBundle::profiles)
            ).apply(inst, ProfileBundle::new)
        );
    }

    private static final SavedData.Factory<WorldPlanningProfileStore> factory = new SavedData.Factory<>(
        WorldPlanningProfileStore::new,
        WorldPlanningProfileStore::load,
        (DataFixTypes) null
    );

    private static volatile @Nullable WorldPlanningProfileStore mounted;

    private final Map<ResourceLocation, WorldPlanningProfile> profiles = new LinkedHashMap<>();
    private ResourceLocation activeProfileId = WorldPlanningProfile.defaultProfileId;

    public WorldPlanningProfileStore() {
        profiles.put(WorldPlanningProfile.defaultProfileId, WorldPlanningProfile.defaults());
    }

    public static WorldPlanningProfileStore createDetached() {
        return new WorldPlanningProfileStore();
    }

    public static WorldPlanningProfileStore mount(ServerLevel overworld) {
        Objects.requireNonNull(overworld, "overworld");
        WorldPlanningProfileStore store = overworld.getDataStorage().computeIfAbsent(factory, dataName);
        mounted = store;
        return store;
    }

    public static void unmount() {
        mounted = null;
    }

    public static Optional<WorldPlanningProfileStore> mounted() {
        return Optional.ofNullable(mounted);
    }

    public synchronized ResourceLocation activeProfileId() {
        return activeProfileId;
    }

    public synchronized WorldPlanningProfile activeProfile() {
        WorldPlanningProfile found = profiles.get(activeProfileId);
        return found != null ? found : WorldPlanningProfile.defaults();
    }

    public synchronized Optional<WorldPlanningProfile> findProfile(ResourceLocation profileId) {
        Objects.requireNonNull(profileId, "profileId");
        return Optional.ofNullable(profiles.get(profileId));
    }

    public synchronized List<WorldPlanningProfile> profiles() {
        return List.copyOf(profiles.values());
    }

    public synchronized Map<ResourceLocation, WorldPlanningProfile> profilesById() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(profiles));
    }

    public synchronized void putProfile(WorldPlanningProfile profile) {
        Objects.requireNonNull(profile, "profile");
        profiles.put(profile.profileId(), profile);
        setDirty();
    }

    public synchronized boolean switchActiveProfile(ResourceLocation profileId) {
        Objects.requireNonNull(profileId, "profileId");
        if (!profiles.containsKey(profileId)) {
            return false;
        }
        if (!activeProfileId.equals(profileId)) {
            activeProfileId = profileId;
            setDirty();
        }
        return true;
    }

    public synchronized boolean removeProfile(ResourceLocation profileId) {
        Objects.requireNonNull(profileId, "profileId");
        if (WorldPlanningProfile.defaultProfileId.equals(profileId)) {
            return false;
        }
        if (profiles.remove(profileId) == null) {
            return false;
        }
        if (activeProfileId.equals(profileId)) {
            activeProfileId = WorldPlanningProfile.defaultProfileId;
        }
        setDirty();
        return true;
    }

    public synchronized ProfileBundle toBundle() {
        return new ProfileBundle(ProfileBundle.currentSchemaVersion, activeProfileId, List.copyOf(profiles.values()));
    }

    public synchronized void loadBundle(ProfileBundle bundle) {
        Objects.requireNonNull(bundle, "bundle");
        profiles.clear();
        for (WorldPlanningProfile profile : bundle.profiles()) {
            profiles.put(profile.profileId(), profile);
        }
        if (!profiles.containsKey(WorldPlanningProfile.defaultProfileId)) {
            profiles.put(WorldPlanningProfile.defaultProfileId, WorldPlanningProfile.defaults());
        }
        activeProfileId = profiles.containsKey(bundle.activeProfileId())
                ? bundle.activeProfileId()
                : WorldPlanningProfile.defaultProfileId;
        setDirty();
    }

    //region JSON Import / Export

    public synchronized DataResult<JsonElement> exportProfileJson(ResourceLocation profileId) {
        WorldPlanningProfile profile = profiles.get(Objects.requireNonNull(profileId, "profileId"));
        if (profile == null) {
            return DataResult.error(() -> "Profile not found: " + profileId);
        }
        return exportProfileJson(profile);
    }

    public static DataResult<JsonElement> exportProfileJson(WorldPlanningProfile profile) {
        Objects.requireNonNull(profile, "profile");
        return WorldPlanningProfile.codec.encodeStart(currentJsonOps(), profile);
    }

    public static DataResult<String> exportProfileToJsonString(WorldPlanningProfile profile) {
        return exportProfileJson(profile).map(prettyGson::toJson);
    }

    public static DataResult<WorldPlanningProfile> parseProfileJson(JsonElement element) {
        Objects.requireNonNull(element, "element");
        return WorldPlanningProfile.codec.parse(currentJsonOps(), element);
    }

    public static DataResult<WorldPlanningProfile> parseProfileJsonString(String json) {
        Objects.requireNonNull(json, "json");
        try {
            JsonElement element = JsonParser.parseString(json);
            return parseProfileJson(element);
        } catch (RuntimeException e) {
            return DataResult.error(() -> "Malformed profile JSON: " + e.getMessage());
        }
    }

    public synchronized DataResult<WorldPlanningProfile> importProfileFromJsonString(String json, boolean activate) {
        DataResult<WorldPlanningProfile> parsed = parseProfileJsonString(json);
        parsed.result().ifPresent(profile -> {
            putProfile(profile);
            if (activate) {
                switchActiveProfile(profile.profileId());
            }
        });
        return parsed;
    }

    public synchronized DataResult<JsonElement> exportBundleJson() {
        return ProfileBundle.codec.encodeStart(currentJsonOps(), toBundle());
    }

    public synchronized DataResult<String> exportBundleToJsonString() {
        return exportBundleJson().map(prettyGson::toJson);
    }

    public synchronized DataResult<ProfileBundle> importBundleFromJsonString(String json) {
        Objects.requireNonNull(json, "json");
        try {
            JsonElement element = JsonParser.parseString(json);
            DataResult<ProfileBundle> parsed = ProfileBundle.codec.parse(currentJsonOps(), element);
            parsed.result().ifPresent(this::loadBundle);
            return parsed;
        } catch (RuntimeException e) {
            return DataResult.error(() -> "Malformed profile bundle JSON: " + e.getMessage());
        }
    }

    //endregion

    //region SavedData NBT

    @Override
    public synchronized CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        DynamicOps<Tag> ops = registries != null
                ? registries.createSerializationContext(NbtOps.INSTANCE)
                : NbtOps.INSTANCE;
        ProfileBundle.codec.encodeStart(ops, toBundle())
                .resultOrPartial(err -> logger.error("Failed encoding WorldPlanningProfileStore NBT: {}", err))
                .ifPresent(encoded -> tag.put(nbtDataKey, encoded));
        return tag;
    }

    public static WorldPlanningProfileStore load(CompoundTag tag, HolderLookup.Provider registries) {
        WorldPlanningProfileStore store = new WorldPlanningProfileStore();
        if (tag != null && tag.contains(nbtDataKey)) {
            Tag raw = tag.get(nbtDataKey);
            if (raw != null) {
                DynamicOps<Tag> ops = registries != null
                        ? registries.createSerializationContext(NbtOps.INSTANCE)
                        : NbtOps.INSTANCE;
                ProfileBundle.codec.parse(ops, raw)
                        .resultOrPartial(err -> logger.warn("Failed decoding WorldPlanningProfileStore NBT: {}", err))
                        .ifPresent(store::loadBundle);
            }
        }
        return store;
    }

    private static DynamicOps<JsonElement> currentJsonOps() {
        try {
            RegistryAccess access = Games.registryAccess();
            if (access != null) {
                return RegistryOps.create(JsonOps.INSTANCE, access);
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return JsonOps.INSTANCE;
    }

    //endregion
}
