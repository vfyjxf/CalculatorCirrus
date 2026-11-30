package dev.vfyjxf.cirrus.planning.governance;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.planning.human.CostOverrideRule;
import dev.vfyjxf.cirrus.api.planning.human.CycleBreakRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.normalize.JeiNormalizationPatch;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Layered registry, loader, and exporter for modpack governance documents
 * ({@link JeiNormalizationPatch} + {@link GuidanceScope#modpackDefault} rules).
 *
 * <p>Precedence (low to high, merged by patchId / ruleId):
 * <ol>
 *   <li>Built-in minimal display-only JEI patches ({@value #builtinDisplayPatchesResource})</li>
 *   <li>Datapack governance documents ({@code data/<ns>/cirrus/governance/*.json})</li>
 *   <li>Modpack config file ({@code config/calculator_cirrus/modpack_governance.json})</li>
 *   <li>In-game author draft patches (editable via UI before export)</li>
 * </ol>
 */
public final class ModpackGovernanceRegistry {

    public static final String builtinDisplayPatchesResource = "assets/calculator_cirrus/governance/default_display_patches.json";
    public static final String defaultConfigRelativePath = "calculator_cirrus/modpack_governance.json";

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Governance");
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final ModpackGovernanceRegistry shared = new ModpackGovernanceRegistry(
        resolveDefaultConfigPath(),
        resolveDefaultExportsDir(),
        true
    );

    public record ExportResult(Path path, int patchCount, int ruleCount) {}

    public record ReloadResult(int patchCount, int ruleCount) {}

    private final Path configPath;
    private final Path exportsDir;
    private final boolean loadBuiltinResource;

    private final Map<String, JeiNormalizationPatch> builtinPatches = new LinkedHashMap<>();
    private final Map<String, GuidanceRule> builtinRules = new LinkedHashMap<>();
    private final Map<String, JeiNormalizationPatch> datapackPatches = new LinkedHashMap<>();
    private final Map<String, GuidanceRule> datapackRules = new LinkedHashMap<>();
    private final Map<String, JeiNormalizationPatch> configPatches = new LinkedHashMap<>();
    private final Map<String, GuidanceRule> configRules = new LinkedHashMap<>();
    private final Map<String, JeiNormalizationPatch> draftPatches = new LinkedHashMap<>();

    private boolean initialized;
    private boolean authorMode;

    public ModpackGovernanceRegistry(Path configPath, Path exportsDir, boolean loadBuiltinResource) {
        this.configPath = Objects.requireNonNull(configPath, "configPath");
        this.exportsDir = Objects.requireNonNull(exportsDir, "exportsDir");
        this.loadBuiltinResource = loadBuiltinResource;
    }

    public static ModpackGovernanceRegistry instance() {
        return shared;
    }

    public Path configPath() {
        return configPath;
    }

    public Path exportsDir() {
        return exportsDir;
    }

    public synchronized boolean authorMode() {
        return authorMode;
    }

    public synchronized void setAuthorMode(boolean enabled) {
        this.authorMode = enabled;
    }

    public synchronized void putDraftPatch(JeiNormalizationPatch patch) {
        Objects.requireNonNull(patch, "patch");
        ensureLoaded();
        draftPatches.put(patch.patchId(), patch);
    }

    public synchronized JeiNormalizationPatch markSystemDisplayOnly(Namespace systemId) {
        Objects.requireNonNull(systemId, "systemId");
        String patchId = "pack:display/" + sanitizePackId(systemId.toString());
        JeiNormalizationPatch patch = new JeiNormalizationPatch(
            patchId,
            Set.of(systemId),
            "",
            Set.of(RecipeSystemTags.displayOnly),
            List.of(),
            Set.of(),
            Set.of(CanonicalRecipeTag.junkOrDuplicate),
            Set.of(),
            null,
            null
        );
        putDraftPatch(patch);
        return patch;
    }

    public synchronized JeiNormalizationPatch markSystemCanonicalTag(Namespace systemId, CanonicalRecipeTag tag) {
        Objects.requireNonNull(systemId, "systemId");
        Objects.requireNonNull(tag, "tag");
        String patchId = "pack:tag/" + tag.name() + "/" + sanitizePackId(systemId.toString());
        JeiNormalizationPatch patch = new JeiNormalizationPatch(
            patchId,
            Set.of(systemId),
            "",
            Set.of(),
            List.of(),
            Set.of(),
            Set.of(tag),
            Set.of(),
            null,
            null
        );
        putDraftPatch(patch);
        return patch;
    }

    public synchronized boolean removeDraftPatch(String patchId) {
        ensureLoaded();
        boolean removedDraft = draftPatches.remove(patchId) != null;
        boolean removedConfig = configPatches.remove(patchId) != null;
        return removedDraft || removedConfig;
    }

    public synchronized List<JeiNormalizationPatch> draftPatches() {
        ensureLoaded();
        return List.copyOf(draftPatches.values());
    }

    public synchronized List<JeiNormalizationPatch> activePatches() {
        ensureLoaded();
        Map<String, JeiNormalizationPatch> merged = new LinkedHashMap<>();
        merged.putAll(builtinPatches);
        merged.putAll(datapackPatches);
        merged.putAll(configPatches);
        merged.putAll(draftPatches);
        return List.copyOf(merged.values());
    }

    public synchronized List<JeiNormalizationPatch> exportablePatches() {
        ensureLoaded();
        Map<String, JeiNormalizationPatch> merged = new LinkedHashMap<>();
        merged.putAll(configPatches);
        merged.putAll(draftPatches);
        return List.copyOf(merged.values());
    }

    public synchronized List<GuidanceRule> activeModpackRules() {
        ensureLoaded();
        Map<String, GuidanceRule> merged = new LinkedHashMap<>();
        merged.putAll(builtinRules);
        merged.putAll(datapackRules);
        merged.putAll(configRules);
        return List.copyOf(merged.values());
    }

    public synchronized void setDatapackDocuments(List<ModpackGovernanceDocument> documents) {
        datapackPatches.clear();
        datapackRules.clear();
        if (documents != null) {
            for (ModpackGovernanceDocument doc : documents) {
                for (JeiNormalizationPatch patch : doc.patches()) {
                    datapackPatches.put(patch.patchId(), patch);
                }
                for (GuidanceRule rule : doc.rules()) {
                    GuidanceRule normalized = withScope(rule, GuidanceScope.modpackDefault);
                    datapackRules.put(normalized.ruleId(), normalized);
                }
            }
        }
    }

    public synchronized void applyRulesTo(HumanGuidanceStore store) {
        Objects.requireNonNull(store, "store");
        ensureLoaded();
        for (GuidanceRule existing : List.copyOf(store.rulesInScope(GuidanceScope.modpackDefault))) {
            store.removeRule(existing.ruleId());
        }
        for (GuidanceRule rule : activeModpackRules()) {
            store.putRule(rule);
        }
    }

    public synchronized ReloadResult reload(@Nullable HumanGuidanceStore store) {
        initialized = false;
        ensureLoaded();
        if (store != null) {
            applyRulesTo(store);
        }
        return new ReloadResult(activePatches().size(), activeModpackRules().size());
    }

    public synchronized ExportResult exportToConfig(
        @Nullable HumanGuidanceStore store,
        String packId,
        boolean includeWorldSave
    ) throws IOException {
        ensureLoaded();
        ModpackGovernanceDocument doc = buildExportDocument(store, packId, includeWorldSave);
        writeDocument(configPath, doc);
        // Sync exported state into config layer and clear drafts since they are now persisted.
        configPatches.clear();
        for (JeiNormalizationPatch p : doc.patches()) {
            configPatches.put(p.patchId(), p);
        }
        configRules.clear();
        for (GuidanceRule r : doc.rules()) {
            configRules.put(r.ruleId(), withScope(r, GuidanceScope.modpackDefault));
        }
        draftPatches.clear();
        return new ExportResult(configPath, doc.patches().size(), doc.rules().size());
    }

    public synchronized ExportResult exportAsDatapack(
        @Nullable HumanGuidanceStore store,
        String packId,
        boolean includeWorldSave
    ) throws IOException {
        ensureLoaded();
        String safePackId = sanitizePackId(packId);
        ModpackGovernanceDocument doc = buildExportDocument(store, safePackId, includeWorldSave);
        Path packRoot = exportsDir.resolve(safePackId + "_datapack");
        Path mcmeta = packRoot.resolve("pack.mcmeta");
        Path jsonPath = packRoot.resolve("data").resolve(safePackId).resolve("cirrus").resolve("governance")
                .resolve("default.json");
        Files.createDirectories(jsonPath.getParent());
        String mcmetaContent = """
                {
                  "pack": {
                    "pack_format": 48,
                    "description": "CalculatorCirrus Modpack Governance (%s)"
                  }
                }
                """.formatted(safePackId);
        Files.writeString(mcmeta, mcmetaContent, StandardCharsets.UTF_8);
        writeDocument(jsonPath, doc);
        return new ExportResult(packRoot, doc.patches().size(), doc.rules().size());
    }

    private ModpackGovernanceDocument buildExportDocument(
        @Nullable HumanGuidanceStore store,
        String packId,
        boolean includeWorldSave
    ) {
        List<JeiNormalizationPatch> patches = exportablePatches();
        Map<String, GuidanceRule> rulesById = new LinkedHashMap<>(configRules);
        if (store != null) {
            for (GuidanceRule r : store.rulesInScope(GuidanceScope.modpackDefault)) {
                GuidanceRule norm = withScope(r, GuidanceScope.modpackDefault);
                rulesById.put(norm.ruleId(), norm);
            }
            if (includeWorldSave) {
                for (GuidanceRule r : store.rulesInScope(GuidanceScope.worldSave)) {
                    GuidanceRule norm = withScope(r, GuidanceScope.modpackDefault);
                    rulesById.put(norm.ruleId(), norm);
                }
            }
        }
        return new ModpackGovernanceDocument(
            ModpackGovernanceDocument.currentSchemaVersion,
            sanitizePackId(packId),
            "Exported from CalculatorCirrus In-Game Governance Studio",
            patches,
            new ArrayList<>(rulesById.values())
        );
    }

    private void ensureLoaded() {
        if (initialized) {
            return;
        }
        initialized = true;
        builtinPatches.clear();
        builtinRules.clear();
        configPatches.clear();
        configRules.clear();

        if (loadBuiltinResource) {
            ModpackGovernanceDocument builtin = readClasspathDocument(builtinDisplayPatchesResource);
            for (JeiNormalizationPatch p : builtin.patches()) {
                builtinPatches.put(p.patchId(), p);
            }
            for (GuidanceRule r : builtin.rules()) {
                GuidanceRule norm = withScope(r, GuidanceScope.modpackDefault);
                builtinRules.put(norm.ruleId(), norm);
            }
        }

        if (Files.isRegularFile(configPath)) {
            ModpackGovernanceDocument cfg = readFileDocument(configPath);
            for (JeiNormalizationPatch p : cfg.patches()) {
                configPatches.put(p.patchId(), p);
            }
            for (GuidanceRule r : cfg.rules()) {
                GuidanceRule norm = withScope(r, GuidanceScope.modpackDefault);
                configRules.put(norm.ruleId(), norm);
            }
        }
    }

    private static ModpackGovernanceDocument readClasspathDocument(String resourcePath) {
        ClassLoader loader = ModpackGovernanceRegistry.class.getClassLoader();
        try (InputStream stream = loader.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                return ModpackGovernanceDocument.empty();
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return decodeDocument(JsonParser.parseReader(reader), resourcePath);
            }
        } catch (IOException | RuntimeException e) {
            logger.error("Failed to read built-in governance resource {}: {}", resourcePath, e.toString());
            return ModpackGovernanceDocument.empty();
        }
    }

    private static ModpackGovernanceDocument readFileDocument(Path path) {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return decodeDocument(JsonParser.parseReader(reader), path.toString());
        } catch (IOException | RuntimeException e) {
            logger.error("Failed to read modpack governance file {}: {}", path, e.toString());
            return ModpackGovernanceDocument.empty();
        }
    }

    private static ModpackGovernanceDocument decodeDocument(JsonElement json, String sourceLabel) {
        return ModpackGovernanceDocument.codec.parse(JsonOps.INSTANCE, json)
                .resultOrPartial(err -> logger.error("Governance document {} decode error: {}", sourceLabel, err))
                .orElseGet(ModpackGovernanceDocument::empty);
    }

    private static void writeDocument(Path path, ModpackGovernanceDocument doc) throws IOException {
        JsonElement encoded = ModpackGovernanceDocument.codec.encodeStart(JsonOps.INSTANCE, doc)
                .getOrThrow(msg -> new IOException("Failed to encode ModpackGovernanceDocument: " + msg));
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(path, prettyGson.toJson(encoded) + "\n", StandardCharsets.UTF_8);
    }

    private static GuidanceRule withScope(GuidanceRule rule, GuidanceScope scope) {
        if (rule.scope() == scope) {
            return rule;
        }
        return switch (rule) {
            case RecipeRule r -> new RecipeRule(r.ruleId(), scope, r.strength(), r.recipeKey());
            case SystemRule r -> new SystemRule(r.ruleId(), scope, r.strength(), r.systemId(), r.optInEnabled());
            case MachineRule r -> new MachineRule(r.ruleId(), scope, r.strength(), r.machine(), r.willingToBuildNew());
            case ResourceRule r ->
                new ResourceRule(r.ruleId(), scope, r.strength(), r.resource(), r.treatAsFreeBaseSource());
            case TagDefaultRule r ->
                new TagDefaultRule(r.ruleId(), scope, r.strength(), r.tag(), r.preferredMember());
            case CycleBreakRule r ->
                new CycleBreakRule(r.ruleId(), scope, r.strength(), r.targetResource(), r.bannedSourceRecipe());
            case CostOverrideRule r ->
                new CostOverrideRule(r.ruleId(), scope, r.strength(), r.resource(), r.overrideUnitCost());
            case ModNamespaceRule r ->
                new ModNamespaceRule(r.ruleId(), scope, r.strength(), r.modNamespace());
        };
    }

    private static String sanitizePackId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "modpack";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "_");
        return lower.isEmpty() ? "modpack" : lower;
    }

    private static Path resolveDefaultConfigPath() {
        try {
            return FMLPaths.CONFIGDIR.get().resolve(defaultConfigRelativePath);
        } catch (Throwable ignored) {
            return Path.of("config", defaultConfigRelativePath);
        }
    }

    private static Path resolveDefaultExportsDir() {
        try {
            return FMLPaths.CONFIGDIR.get().resolve("calculator_cirrus").resolve("exports");
        } catch (Throwable ignored) {
            return Path.of("config", "calculator_cirrus", "exports");
        }
    }
}
