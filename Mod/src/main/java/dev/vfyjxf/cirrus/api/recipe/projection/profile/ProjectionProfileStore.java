package dev.vfyjxf.cirrus.api.recipe.projection.profile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.CirrusConstants;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionOverrideSnapshot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionRuleOverride;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContexts;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe persistent store for {@link ProjectionProfile} presets, the global default profile,
 * and per-system / per-recipe default projection variant bindings.
 *
 * <p>Persists human-readable JSON to {@code config/calculator_cirrus/projection_profiles.json}
 * and notifies registered listeners (such as {@code CirrusPlanningRuntime}) whenever projection
 * configuration changes so the planning DAG recompiles automatically.
 */
public final class ProjectionProfileStore {

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus ProjectionProfiles");
    private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private static final String fileName = "projection_profiles.json";

    private static volatile @Nullable ProjectionProfileStore sharedInstance;

    private final @Nullable Path storageFile;
    private final Map<String, ProjectionProfile> profiles = new LinkedHashMap<>();
    private final Map<Namespace, String> systemDefaultProfiles = new LinkedHashMap<>();
    private final Map<String, String> recipeDefaultProfiles = new LinkedHashMap<>();
    private final Map<ResourceLocation, ProjectionRuleOverride> itemOverrides = new LinkedHashMap<>();
    private final Map<ResourceLocation, ProjectionRuleOverride> tagOverrides = new LinkedHashMap<>();
    private final Map<String, Map<String, ProjectionRuleOverride>> recipeOverrides = new LinkedHashMap<>();
    private final AtomicLong version = new AtomicLong(1L);
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private String activeProfileId = ProjectionProfile.defaultId;

    public ProjectionProfileStore(@Nullable Path storageFile) {
        this.storageFile = storageFile;
        profiles.put(ProjectionProfile.defaultId, ProjectionProfile.defaults());
        if (storageFile != null) {
            loadFromDisk();
        }
    }

    public static ProjectionProfileStore instance() {
        ProjectionProfileStore existing = sharedInstance;
        if (existing != null) {
            return existing;
        }
        synchronized (ProjectionProfileStore.class) {
            if (sharedInstance == null) {
                sharedInstance = new ProjectionProfileStore(defaultStoragePath());
            }
            return sharedInstance;
        }
    }

    private static @Nullable Path defaultStoragePath() {
        try {
            return FMLPaths.CONFIGDIR.get().resolve(CirrusConstants.modId).resolve(fileName);
        } catch (Throwable ignored) {
            // Headless unit tests without FMLPaths
            return null;
        }
    }

    public static String recipeBindingKey(Namespace systemId, ResourceLocation recipeId) {
        Checks.checkNotNull(systemId, "systemId");
        Checks.checkNotNull(recipeId, "recipeId");
        return systemId + "#" + recipeId;
    }

    public long version() {
        return version.get();
    }

    public Runnable addChangeListener(Runnable listener) {
        Checks.checkNotNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    public synchronized String activeProfileId() {
        return activeProfileId;
    }

    public synchronized ProjectionProfile activeProfile() {
        return profiles.getOrDefault(activeProfileId, ProjectionProfile.defaults());
    }

    public synchronized List<ProjectionProfile> profiles() {
        return List.copyOf(profiles.values());
    }

    public synchronized Optional<ProjectionProfile> findProfile(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(profiles.get(id));
    }

    public synchronized Optional<String> systemDefaultProfileId(@Nullable Namespace systemId) {
        if (systemId == null) {
            return Optional.empty();
        }
        String bound = systemDefaultProfiles.get(systemId);
        return (bound != null && profiles.containsKey(bound)) ? Optional.of(bound) : Optional.empty();
    }

    public synchronized Optional<String> recipeDefaultProfileId(
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId
    ) {
        if (systemId == null || recipeId == null) {
            return Optional.empty();
        }
        String bound = recipeDefaultProfiles.get(recipeBindingKey(systemId, recipeId));
        return (bound != null && profiles.containsKey(bound)) ? Optional.of(bound) : Optional.empty();
    }

    public synchronized boolean hasExplicitBinding(
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId
    ) {
        return recipeDefaultProfileId(systemId, recipeId).isPresent()
                || systemDefaultProfileId(systemId).isPresent();
    }

    /**
     * Resolves the effective {@link ProjectionProfile} for a recipe using the precedence:
     * recipe-specific override &gt; system-specific override &gt; global active profile.
     */
    public synchronized ProjectionProfile resolveProfileFor(
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId
    ) {
        if (systemId != null && recipeId != null) {
            String recipeBound = recipeDefaultProfiles.get(recipeBindingKey(systemId, recipeId));
            if (recipeBound != null && profiles.containsKey(recipeBound)) {
                return profiles.get(recipeBound);
            }
        }
        if (systemId != null) {
            String systemBound = systemDefaultProfiles.get(systemId);
            if (systemBound != null && profiles.containsKey(systemBound)) {
                return profiles.get(systemBound);
            }
        }
        return activeProfile();
    }

    public synchronized ProjectionOverrideSnapshot overrideSnapshot() {
        return new ProjectionOverrideSnapshot(itemOverrides, tagOverrides, recipeOverrides);
    }

    public void setItemOverride(ResourceLocation itemId, @Nullable ProjectionRuleOverride override) {
        Checks.checkNotNull(itemId, "itemId");
        boolean changed;
        synchronized (this) {
            if (override == null) {
                changed = itemOverrides.remove(itemId) != null;
            } else {
                changed = !Objects.equals(itemOverrides.put(itemId, override), override);
            }
            if (!changed) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    public void setTagOverride(ResourceLocation tagId, @Nullable ProjectionRuleOverride override) {
        Checks.checkNotNull(tagId, "tagId");
        boolean changed;
        synchronized (this) {
            if (override == null) {
                changed = tagOverrides.remove(tagId) != null;
            } else {
                changed = !Objects.equals(tagOverrides.put(tagId, override), override);
            }
            if (!changed) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    public void setRecipeSlotOverride(
        Namespace systemId,
        ResourceLocation recipeId,
        String slotKey,
        @Nullable ProjectionRuleOverride override
    ) {
        Checks.checkNotNull(slotKey, "slotKey");
        String recipeKey = recipeBindingKey(systemId, recipeId);
        boolean changed;
        synchronized (this) {
            if (override == null) {
                Map<String, ProjectionRuleOverride> map = recipeOverrides.get(recipeKey);
                if (map == null) {
                    return;
                }
                changed = map.remove(slotKey) != null;
                if (map.isEmpty()) {
                    recipeOverrides.remove(recipeKey);
                }
            } else {
                Map<String, ProjectionRuleOverride> map = recipeOverrides.computeIfAbsent(
                    recipeKey,
                    ignored -> new LinkedHashMap<>()
                );
                changed = !Objects.equals(map.put(slotKey, override), override);
            }
            if (!changed) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    public void clearRecipeOverrides(Namespace systemId, ResourceLocation recipeId) {
        String recipeKey = recipeBindingKey(systemId, recipeId);
        synchronized (this) {
            if (recipeOverrides.remove(recipeKey) == null) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    /**
     * Captures a lock-free immutable snapshot of all profiles, bindings, overrides, and pre-built
     * {@link ExecutionContext} instances for fast parallel DAG compilation.
     */
    public synchronized CompiledContexts snapshotContexts(
        Collection<ProjectionPlugin> plugins,
        Collection<ProjectionContextOption<?>> options
    ) {
        ProjectionOverrideSnapshot overrides = overrideSnapshot();
        ExecutionContext root = ProjectionContexts.global().set(ProjectionKeys.ruleOverrides, overrides);
        Map<String, ExecutionContext> contextsById = new LinkedHashMap<>(profiles.size() * 2);
        for (ProjectionProfile profile : profiles.values()) {
            contextsById.put(profile.id(), profile.applyTo(root, plugins, options));
        }
        ExecutionContext activeCtx = contextsById.getOrDefault(
            activeProfileId,
            ProjectionProfile.defaults().applyTo(root, plugins, options)
        );
        return new CompiledContexts(
            version.get(),
            activeProfileId,
            activeCtx,
            Collections.unmodifiableMap(contextsById),
            Map.copyOf(systemDefaultProfiles),
            Map.copyOf(recipeDefaultProfiles)
        );
    }

    public ProjectionProfile saveProfile(ProjectionProfile profile) {
        Checks.checkNotNull(profile, "profile");
        synchronized (this) {
            profiles.put(profile.id(), profile);
            commitLocked();
        }
        notifyListeners();
        return profile;
    }

    public ProjectionProfile createProfile(String name, ProjectionProfile template) {
        Checks.checkNotNull(template, "template");
        String displayName = (name == null || name.isBlank()) ? "Variant" : name.trim();
        ProjectionProfile created;
        synchronized (this) {
            String id = allocateIdLocked(displayName);
            created = new ProjectionProfile(id, displayName, template.pluginEnabled(), template.optionValues());
            profiles.put(id, created);
            commitLocked();
        }
        notifyListeners();
        return created;
    }

    public boolean deleteProfile(String profileId) {
        if (profileId == null || ProjectionProfile.defaultId.equals(profileId)) {
            return false;
        }
        boolean removed;
        synchronized (this) {
            removed = profiles.remove(profileId) != null;
            if (!removed) {
                return false;
            }
            if (Objects.equals(activeProfileId, profileId)) {
                activeProfileId = ProjectionProfile.defaultId;
            }
            systemDefaultProfiles.values().removeIf(profileId::equals);
            recipeDefaultProfiles.values().removeIf(profileId::equals);
            commitLocked();
        }
        notifyListeners();
        return true;
    }

    public boolean setActiveProfile(String profileId) {
        if (profileId == null || profileId.isBlank()) {
            return false;
        }
        synchronized (this) {
            if (!profiles.containsKey(profileId) || Objects.equals(activeProfileId, profileId)) {
                return false;
            }
            activeProfileId = profileId;
            commitLocked();
        }
        notifyListeners();
        return true;
    }

    public void bindSystemDefaultProfile(Namespace systemId, @Nullable String profileId) {
        Checks.checkNotNull(systemId, "systemId");
        boolean changed;
        synchronized (this) {
            if (profileId == null || profileId.isBlank()) {
                changed = systemDefaultProfiles.remove(systemId) != null;
            } else {
                if (!profiles.containsKey(profileId)) {
                    return;
                }
                changed = !Objects.equals(systemDefaultProfiles.put(systemId, profileId), profileId);
            }
            if (!changed) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    public void bindRecipeDefaultProfile(
        Namespace systemId,
        ResourceLocation recipeId,
        @Nullable String profileId
    ) {
        String key = recipeBindingKey(systemId, recipeId);
        boolean changed;
        synchronized (this) {
            if (profileId == null || profileId.isBlank()) {
                changed = recipeDefaultProfiles.remove(key) != null;
            } else {
                if (!profiles.containsKey(profileId)) {
                    return;
                }
                changed = !Objects.equals(recipeDefaultProfiles.put(key, profileId), profileId);
            }
            if (!changed) {
                return;
            }
            commitLocked();
        }
        notifyListeners();
    }

    private String allocateIdLocked(String displayName) {
        StringBuilder slug = new StringBuilder();
        String lower = displayName.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                slug.append(c);
            } else if ((c == ' ' || c == '-' || c == '_') && !slug.isEmpty() && slug.charAt(slug.length() - 1) != '_') {
                slug.append('_');
            }
        }
        String base = slug.isEmpty() ? "variant" : slug.toString();
        if (!profiles.containsKey(base)) {
            return base;
        }
        int suffix = 2;
        while (profiles.containsKey(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    private void commitLocked() {
        version.incrementAndGet();
        saveToDiskLocked();
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                logger.warn("ProjectionProfileStore listener threw an exception: {}", e.toString());
            }
        }
    }

    private void loadFromDisk() {
        if (storageFile == null || !Files.exists(storageFile)) {
            return;
        }
        try {
            String raw = Files.readString(storageFile, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            if (root.has("profiles") && root.get("profiles").isJsonArray()) {
                for (JsonElement elem : root.getAsJsonArray("profiles")) {
                    if (!elem.isJsonObject()) {
                        continue;
                    }
                    JsonObject obj = elem.getAsJsonObject();
                    String id = obj.has("id") ? obj.get("id").getAsString() : "";
                    if (id.isBlank()) {
                        continue;
                    }
                    String name = obj.has("name") ? obj.get("name").getAsString() : id;
                    Map<Namespace, Boolean> pluginMap = new LinkedHashMap<>();
                    if (obj.has("plugins") && obj.get("plugins").isJsonObject()) {
                        for (Map.Entry<String, JsonElement> pe : obj.getAsJsonObject("plugins").entrySet()) {
                            Namespace ns = Namespace.maybe(pe.getKey());
                            if (ns != null && pe.getValue().isJsonPrimitive()) {
                                pluginMap.put(ns, pe.getValue().getAsBoolean());
                            }
                        }
                    }
                    Map<Namespace, String> optMap = new LinkedHashMap<>();
                    if (obj.has("options") && obj.get("options").isJsonObject()) {
                        for (Map.Entry<String, JsonElement> oe : obj.getAsJsonObject("options").entrySet()) {
                            Namespace ns = Namespace.maybe(oe.getKey());
                            if (ns != null && oe.getValue().isJsonPrimitive()) {
                                optMap.put(ns, oe.getValue().getAsString());
                            }
                        }
                    }
                    profiles.put(id, new ProjectionProfile(id, name, pluginMap, optMap));
                }
            }
            if (root.has("activeProfileId") && root.get("activeProfileId").isJsonPrimitive()) {
                String candidate = root.get("activeProfileId").getAsString();
                if (profiles.containsKey(candidate)) {
                    activeProfileId = candidate;
                }
            }
            if (root.has("systemDefaults") && root.get("systemDefaults").isJsonObject()) {
                for (Map.Entry<String, JsonElement> se : root.getAsJsonObject("systemDefaults").entrySet()) {
                    Namespace ns = Namespace.maybe(se.getKey());
                    if (ns != null && se.getValue().isJsonPrimitive()) {
                        String pid = se.getValue().getAsString();
                        if (profiles.containsKey(pid)) {
                            systemDefaultProfiles.put(ns, pid);
                        }
                    }
                }
            }
            if (root.has("recipeDefaults") && root.get("recipeDefaults").isJsonObject()) {
                for (Map.Entry<String, JsonElement> re : root.getAsJsonObject("recipeDefaults").entrySet()) {
                    if (re.getValue().isJsonPrimitive()) {
                        String pid = re.getValue().getAsString();
                        if (profiles.containsKey(pid)) {
                            recipeDefaultProfiles.put(re.getKey(), pid);
                        }
                    }
                }
            }
            if (root.has("itemOverrides") && root.get("itemOverrides").isJsonObject()) {
                for (Map.Entry<String, JsonElement> ie : root.getAsJsonObject("itemOverrides").entrySet()) {
                    ResourceLocation rl = ResourceLocation.tryParse(ie.getKey());
                    ProjectionRuleOverride parsedOverride = parseRuleOverride(ie.getValue());
                    if (rl != null && parsedOverride != null) {
                        itemOverrides.put(rl, parsedOverride);
                    }
                }
            }
            if (root.has("tagOverrides") && root.get("tagOverrides").isJsonObject()) {
                for (Map.Entry<String, JsonElement> te : root.getAsJsonObject("tagOverrides").entrySet()) {
                    ResourceLocation rl = ResourceLocation.tryParse(te.getKey());
                    ProjectionRuleOverride parsedOverride = parseRuleOverride(te.getValue());
                    if (rl != null && parsedOverride != null) {
                        tagOverrides.put(rl, parsedOverride);
                    }
                }
            }
            if (root.has("recipeOverrides") && root.get("recipeOverrides").isJsonObject()) {
                for (Map.Entry<String, JsonElement> re : root.getAsJsonObject("recipeOverrides").entrySet()) {
                    if (!re.getValue().isJsonObject()) {
                        continue;
                    }
                    Map<String, ProjectionRuleOverride> slotMap = new LinkedHashMap<>();
                    for (Map.Entry<String, JsonElement> se : re.getValue().getAsJsonObject().entrySet()) {
                        ProjectionRuleOverride parsedOverride = parseRuleOverride(se.getValue());
                        if (parsedOverride != null) {
                            slotMap.put(se.getKey(), parsedOverride);
                        }
                    }
                    if (!slotMap.isEmpty()) {
                        recipeOverrides.put(re.getKey(), slotMap);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.warn("Failed loading projection profiles from {}: {}", storageFile, e.toString());
        }
    }

    private void saveToDiskLocked() {
        if (storageFile == null) {
            return;
        }
        try {
            Path parent = storageFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JsonObject root = new JsonObject();
            root.addProperty("activeProfileId", activeProfileId);

            List<JsonObject> profileList = new ArrayList<>(profiles.size());
            for (ProjectionProfile profile : profiles.values()) {
                JsonObject pObj = new JsonObject();
                pObj.addProperty("id", profile.id());
                pObj.addProperty("name", profile.name());
                JsonObject pluginsObj = new JsonObject();
                for (Map.Entry<Namespace, Boolean> pe : profile.pluginEnabled().entrySet()) {
                    pluginsObj.addProperty(pe.getKey().toString(), pe.getValue());
                }
                pObj.add("plugins", pluginsObj);
                JsonObject optionsObj = new JsonObject();
                for (Map.Entry<Namespace, String> oe : profile.optionValues().entrySet()) {
                    optionsObj.addProperty(oe.getKey().toString(), oe.getValue());
                }
                pObj.add("options", optionsObj);
                profileList.add(pObj);
            }
            root.add("profiles", gson.toJsonTree(profileList));

            JsonObject sysObj = new JsonObject();
            for (Map.Entry<Namespace, String> se : systemDefaultProfiles.entrySet()) {
                sysObj.addProperty(se.getKey().toString(), se.getValue());
            }
            root.add("systemDefaults", sysObj);

            JsonObject recObj = new JsonObject();
            for (Map.Entry<String, String> re : recipeDefaultProfiles.entrySet()) {
                recObj.addProperty(re.getKey(), re.getValue());
            }
            root.add("recipeDefaults", recObj);

            if (!itemOverrides.isEmpty()) {
                JsonObject itemObj = new JsonObject();
                for (Map.Entry<ResourceLocation, ProjectionRuleOverride> ie : itemOverrides.entrySet()) {
                    itemObj.add(ie.getKey().toString(), serializeRuleOverride(ie.getValue()));
                }
                root.add("itemOverrides", itemObj);
            }
            if (!tagOverrides.isEmpty()) {
                JsonObject tagObj = new JsonObject();
                for (Map.Entry<ResourceLocation, ProjectionRuleOverride> te : tagOverrides.entrySet()) {
                    tagObj.add(te.getKey().toString(), serializeRuleOverride(te.getValue()));
                }
                root.add("tagOverrides", tagObj);
            }
            if (!recipeOverrides.isEmpty()) {
                JsonObject recOverObj = new JsonObject();
                for (Map.Entry<String, Map<String, ProjectionRuleOverride>> re : recipeOverrides.entrySet()) {
                    if (re.getValue().isEmpty()) {
                        continue;
                    }
                    JsonObject slotObj = new JsonObject();
                    for (Map.Entry<String, ProjectionRuleOverride> se : re.getValue().entrySet()) {
                        slotObj.add(se.getKey(), serializeRuleOverride(se.getValue()));
                    }
                    recOverObj.add(re.getKey(), slotObj);
                }
                root.add("recipeOverrides", recOverObj);
            }

            Files.writeString(storageFile, gson.toJson(root), StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("Failed saving projection profiles to {}: {}", storageFile, e.toString());
        }
    }

    private static JsonObject serializeRuleOverride(ProjectionRuleOverride rule) {
        JsonObject obj = new JsonObject();
        obj.addProperty("action", rule.action().name());
        if (rule.value() > 0L) {
            obj.addProperty("value", rule.value());
        }
        if (rule.secondaryValue() > 0L) {
            obj.addProperty("secondaryValue", rule.secondaryValue());
        }
        return obj;
    }

    private static @Nullable ProjectionRuleOverride parseRuleOverride(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();
        if (!obj.has("action") || !obj.get("action").isJsonPrimitive()) {
            return null;
        }
        String actionName = obj.get("action").getAsString();
        ProjectionRuleOverride.Action action;
        try {
            action = ProjectionRuleOverride.Action.valueOf(actionName);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        long val = obj.has("value") && obj.get("value").isJsonPrimitive() ? obj.get("value").getAsLong() : 0L;
        long sec = obj.has("secondaryValue") && obj.get("secondaryValue").isJsonPrimitive()
                ? obj.get("secondaryValue").getAsLong()
                : 0L;
        return new ProjectionRuleOverride(action, val, sec);
    }

    /**
     * Lock-free compiled context lookup snapshot for fast parallel DAG catalog capture.
     */
    public record CompiledContexts(
        long version,
        String activeProfileId,
        ExecutionContext activeContext,
        Map<String, ExecutionContext> contextsById,
        Map<Namespace, String> systemDefaultProfiles,
        Map<String, String> recipeDefaultProfiles
    ) {
        public boolean hasExplicitBinding(@Nullable Namespace systemId, @Nullable ResourceLocation recipeId) {
            if (systemId != null
                    && recipeId != null
                    && !recipeDefaultProfiles.isEmpty()
                    && recipeDefaultProfiles.containsKey(recipeBindingKey(systemId, recipeId))) {
                return true;
            }
            return systemId != null && !systemDefaultProfiles.isEmpty() && systemDefaultProfiles.containsKey(systemId);
        }

        public ExecutionContext contextFor(@Nullable Namespace systemId, @Nullable ResourceLocation recipeId) {
            if (systemId != null && recipeId != null && !recipeDefaultProfiles.isEmpty()) {
                String recPid = recipeDefaultProfiles.get(recipeBindingKey(systemId, recipeId));
                if (recPid != null) {
                    ExecutionContext ctx = contextsById.get(recPid);
                    if (ctx != null) {
                        return ctx;
                    }
                }
            }
            if (systemId != null && !systemDefaultProfiles.isEmpty()) {
                String sysPid = systemDefaultProfiles.get(systemId);
                if (sysPid != null) {
                    ExecutionContext ctx = contextsById.get(sysPid);
                    if (ctx != null) {
                        return ctx;
                    }
                }
            }
            return activeContext;
        }
    }
}
