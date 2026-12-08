package dev.vfyjxf.cirrus.production.universe;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads exported modpack {@code graph_full.json(.gz)} traces (directly or inside {@code .zip}
 * archives) directly into a lossless {@link RecipeUniverse}, preserving {@code sJei} display flags,
 * category/system tags, catalyst-only generators, and explicit {@link MetadataAvailability}.
 */
public final class OfflineUniverseLoader {

    private OfflineUniverseLoader() {}

    public static RecipeUniverse load(Path path) throws IOException {
        return load(path, WorldTruthSnapshot.empty);
    }

    public static RecipeUniverse load(Path path, WorldTruthSnapshot worldTruth) throws IOException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(worldTruth, "worldTruth");
        String fileName = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".zip")) {
            return loadFromZip(path, worldTruth);
        }
        if (fileName.endsWith(".gz")) {
            try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 65536);
                    InputStream gz = new GZIPInputStream(raw, 65536)) {
                return loadJsonStream(gz, worldTruth);
            }
        }
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 65536)) {
            return loadJsonStream(raw, worldTruth);
        }
    }

    public static RecipeUniverse loadFromZip(Path zipPath, WorldTruthSnapshot worldTruth) throws IOException {
        Objects.requireNonNull(zipPath, "zipPath");
        Objects.requireNonNull(worldTruth, "worldTruth");
        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (name.startsWith("__MACOSX/") || name.contains("/._") || name.startsWith("._")) {
                    continue;
                }
                if (name.endsWith("graph_full.json.gz")) {
                    try (InputStream raw = new BufferedInputStream(zip.getInputStream(entry), 65536);
                            InputStream gz = new GZIPInputStream(raw, 65536)) {
                        return loadJsonStream(gz, worldTruth);
                    }
                }
                if (name.endsWith("graph_full.json")) {
                    try (InputStream raw = new BufferedInputStream(zip.getInputStream(entry), 65536)) {
                        return loadJsonStream(raw, worldTruth);
                    }
                }
            }
        }
        throw new IOException("No graph_full.json(.gz) entry found in " + zipPath);
    }

    public static RecipeUniverse loadJsonStream(InputStream in, WorldTruthSnapshot worldTruth) throws IOException {
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(worldTruth, "worldTruth");
        JsonObject root;
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader).getAsJsonObject();
        }
        return parseRoot(root, worldTruth);
    }

    private static RecipeUniverse parseRoot(JsonObject root, WorldTruthSnapshot worldTruth) {
        WorldTruthSnapshot effectiveWorldTruth = worldTruth;
        if (root.has("worldTruth") && root.get("worldTruth").isJsonObject()) {
            WorldTruthSnapshot embedded = WorldTruthJsonCodec.fromJson(root.getAsJsonObject("worldTruth"));
            effectiveWorldTruth = embedded.mergeWith(worldTruth);
        }

        long version = root.has("graphVersion") ? root.get("graphVersion").getAsLong() : 1L;
        RecipeUniverse.Builder builder = RecipeUniverse.builder(version)
                .worldTruth(effectiveWorldTruth);

        JsonArray resourcesArr = root.getAsJsonArray("resources");
        int resCount = resourcesArr.size();
        int[] exportToResId = new int[resCount];
        StackKey[] resourceKeys = new StackKey[resCount];
        for (int i = 0; i < resCount; i++) {
            JsonObject resObj = resourcesArr.get(i).getAsJsonObject();
            int expId = resObj.get("id").getAsInt();
            String displayId = resObj.get("displayId").getAsString();
            String contentTypeStr = resObj.has("contentType") ? resObj.get("contentType").getAsString() : "minecraft:item";
            boolean hasComp = resObj.has("hasComponent") && resObj.get("hasComponent").getAsBoolean();

            Namespace ctId = OfflineContentTypes.normalizeContentTypeId(contentTypeStr);
            if (ctId == null) {
                ctId = OfflineContentTypes.itemContentType;
            }
            ResourceLocation loc = OfflineContentTypes.toSafeLocation(displayId);
            StackKey key = hasComp
                    ? OfflineContentTypes.withCanonicalComponents(ctId, loc, "comp#" + expId)
                    : OfflineContentTypes.bare(ctId, loc);

            int rid = builder.internResource(key);
            if (expId >= 0 && expId < resCount) {
                exportToResId[expId] = rid;
                resourceKeys[expId] = key;
            }
        }

        JsonArray poolsArr = root.getAsJsonArray("candPools");
        int[][] rawPools = new int[poolsArr.size()][];
        for (int i = 0; i < poolsArr.size(); i++) {
            JsonArray arr = poolsArr.get(i).getAsJsonArray();
            int[] mapped = new int[arr.size()];
            for (int j = 0; j < arr.size(); j++) {
                int expId = arr.get(j).getAsInt();
                mapped[j] = (expId >= 0 && expId < resCount) ? exportToResId[expId] : 0;
            }
            rawPools[i] = mapped;
        }

        boolean sawDuration = false;
        boolean sawEnergy = false;
        boolean sawChance = false;

        JsonArray recipesArr = root.getAsJsonArray("recipes");
        for (int i = 0; i < recipesArr.size(); i++) {
            JsonObject recObj = recipesArr.get(i).getAsJsonObject();
            Namespace sysId = OfflineContentTypes.parseNamespace(recObj.get("sys").getAsString());
            Optional<ResourceLocation> explicitId = parseExplicitId(recObj);
            RecipeEvidenceTier tier = parseTier(recObj.has("ev") ? recObj.get("ev").getAsString() : "tierC");
            double fid = recObj.has("fid") ? recObj.get("fid").getAsDouble() : 0.7;
            boolean suspiciousJei = recObj.has("sJei") && recObj.get("sJei").getAsBoolean();

            Set<Namespace> sTags = parseNamespaceSet(recObj, "sTags");
            Set<Namespace> cTags = parseNamespaceSet(recObj, "cTags");
            if (recObj.has("adv")) {
                String adv = recObj.get("adv").getAsString();
                if ("discouraged".equals(adv) || "lastResort".equals(adv)) {
                    Set<Namespace> enriched = new LinkedHashSet<>(cTags.size() + 2);
                    enriched.addAll(cTags);
                    enriched.add(OfflineContentTypes.parseNamespace("cirrus_adv:" + ("lastResort".equals(adv) ? "last_resort" : "discouraged")));
                    cTags = enriched;
                }
            }

            boolean handCraftable = false;
            MachineCapabilityId cap = new MachineCapabilityId(sysId);
            List<MachineEntry> machines = List.of();
            if (recObj.has("mach") && recObj.get("mach").isJsonObject()) {
                JsonObject machObj = recObj.getAsJsonObject("mach");
                handCraftable = machObj.has("hand") && machObj.get("hand").getAsBoolean();
                if (machObj.has("cap")) {
                    cap = new MachineCapabilityId(OfflineContentTypes.parseNamespace(machObj.get("cap").getAsString()));
                }
                if (machObj.has("items")) {
                    JsonArray mItems = machObj.getAsJsonArray("items");
                    if (!mItems.isEmpty()) {
                        machines = new ArrayList<>(mItems.size());
                        for (JsonElement mElem : mItems) {
                            int expId = mElem.getAsInt();
                            if (expId >= 0 && expId < resCount && resourceKeys[expId] != null) {
                                machines.add(OfflineContentTypes.machine(resourceKeys[expId]));
                            }
                        }
                    }
                }
            }

            List<ConsumedInputSlot> consumedInputs = new ArrayList<>();
            if (recObj.has("in")) {
                for (JsonElement inElem : recObj.getAsJsonArray("in")) {
                    JsonObject inObj = inElem.getAsJsonObject();
                    long amt = inObj.get("amt").getAsLong();
                    if (amt <= 0L) {
                        continue;
                    }
                    int poolIdx = inObj.get("pool").getAsInt();
                    int[] cands = (poolIdx >= 0 && poolIdx < rawPools.length) ? rawPools[poolIdx] : new int[0];
                    if (cands.length == 0) {
                        continue;
                    }
                    SlotMatchMode mode = inObj.has("mode")
                            ? OfflineContentTypes.parseMatchStrategy(inObj.get("mode").getAsString())
                                    .orElse(SlotMatchMode.identity)
                            : SlotMatchMode.identity;
                    Optional<TagKey<?>> tag = Optional.empty();
                    if (inObj.has("tag")) {
                        String tagStr = inObj.get("tag").getAsString();
                        Namespace ct = builder.resourceOf(cands[0]).contentTypeId();
                        tag = Optional.of(OfflineContentTypes.tagFor(ct, tagStr));
                    }
                    int internedPoolId = builder.internPool(tag, cands);
                    consumedInputs.add(new ConsumedInputSlot(internedPoolId, amt, mode, Optional.empty()));
                }
            }

            List<ChannelRequirement> channelRequirements = new ArrayList<>();
            if (recObj.has("cat")) {
                for (JsonElement catElem : recObj.getAsJsonArray("cat")) {
                    JsonObject catObj = catElem.getAsJsonObject();
                    int poolIdx = catObj.get("pool").getAsInt();
                    int[] cands = (poolIdx >= 0 && poolIdx < rawPools.length) ? rawPools[poolIdx] : new int[0];
                    if (cands.length == 0) {
                        continue;
                    }
                    int dur = catObj.has("dur") ? catObj.get("dur").getAsInt() : 0;
                    int maxDur = catObj.has("maxDur") ? catObj.get("maxDur").getAsInt() : 0;
                    int internedPoolId = builder.internPool(Optional.empty(), cands);
                    channelRequirements.add(
                        new ChannelRequirement(ChannelKind.catalyst, internedPoolId, 1L, Math.max(0, dur), Math.max(0, maxDur))
                    );
                }
            }

            List<ProducedOutputSlot> outputs = new ArrayList<>();
            if (recObj.has("out")) {
                for (JsonElement outElem : recObj.getAsJsonArray("out")) {
                    JsonObject outObj = outElem.getAsJsonObject();
                    int expRes = outObj.get("res").getAsInt();
                    long amt = outObj.get("amt").getAsLong();
                    float chance = outObj.has("chance") ? outObj.get("chance").getAsFloat() : 1.0f;
                    if (outObj.has("chance")) {
                        sawChance = true;
                    }
                    if (expRes >= 0 && expRes < resCount && amt > 0L) {
                        outputs.add(new ProducedOutputSlot(exportToResId[expRes], amt, chance));
                    }
                }
            }

            long durTicks = recObj.has("ticks") ? Math.max(0L, recObj.get("ticks").getAsLong()) : 0L;
            long fe = recObj.has("fe") ? Math.max(0L, recObj.get("fe").getAsLong()) : 0L;
            if (durTicks > 0L) {
                sawDuration = true;
            }
            if (fe > 0L) {
                sawEnergy = true;
            }

            builder.addRecipe(
                sysId,
                explicitId,
                cap,
                machines,
                handCraftable,
                tier,
                fid,
                sTags,
                cTags,
                suspiciousJei,
                consumedInputs,
                List.of(),
                channelRequirements,
                outputs,
                durTicks,
                fe
            );
        }

        builder.metadataAvailability(
            new MetadataAvailability(
                sawDuration,
                sawEnergy,
                sawChance,
                false,
                !effectiveWorldTruth.isEmpty(),
                effectiveWorldTruth.hasMonteCarloEvidence()
            )
        );
        return builder.build();
    }

    private static Set<Namespace> parseNamespaceSet(JsonObject obj, String field) {
        if (!obj.has(field)) {
            return Set.of();
        }
        JsonArray arr = obj.getAsJsonArray(field);
        if (arr.isEmpty()) {
            return Set.of();
        }
        Set<Namespace> set = new LinkedHashSet<>(arr.size() * 2);
        for (JsonElement elem : arr) {
            set.add(OfflineContentTypes.parseNamespace(elem.getAsString()));
        }
        return set;
    }

    private static Optional<ResourceLocation> parseExplicitId(JsonObject recObj) {
        if (!recObj.has("key")) {
            return Optional.empty();
        }
        String keyStr = recObj.get("key").getAsString();
        int sep = keyStr.indexOf("::");
        if (sep < 0 || sep + 2 >= keyStr.length()) {
            return Optional.empty();
        }
        String tail = keyStr.substring(sep + 2);
        if (tail.startsWith("#")) {
            return Optional.empty();
        }
        return OfflineContentTypes.tryParseLocation(tail);
    }

    private static RecipeEvidenceTier parseTier(String raw) {
        return switch (raw) {
            case "tierA" -> RecipeEvidenceTier.tierA;
            case "tierB" -> RecipeEvidenceTier.tierB;
            default -> RecipeEvidenceTier.tierC;
        };
    }
}
