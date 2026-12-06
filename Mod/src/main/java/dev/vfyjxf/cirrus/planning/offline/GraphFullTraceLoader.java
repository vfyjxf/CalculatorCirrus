package dev.vfyjxf.cirrus.planning.offline;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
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
import java.util.Arrays;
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
 * Loads exported modpack {@code graph_full.json.gz} traces (directly or inside {@code .zip}
 * archives) into strongly-typed {@link RawRecipeGraph} instances backed by {@link OfflineContentTypes}
 * so the Layer 1 pipeline and Layer 2 world view can be regression-tested offline against real
 * modpacks without launching Minecraft.
 */
public final class GraphFullTraceLoader {

    private GraphFullTraceLoader() {}

    public static RawRecipeGraph load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        String fileName = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".zip")) {
            return loadFromZip(path);
        }
        if (fileName.endsWith(".gz")) {
            try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 65536);
                    InputStream gz = new GZIPInputStream(raw, 65536)) {
                return loadJsonStream(gz);
            }
        }
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 65536)) {
            return loadJsonStream(raw);
        }
    }

    public static RawRecipeGraph loadFromZip(Path zipPath) throws IOException {
        Objects.requireNonNull(zipPath, "zipPath");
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
                        return loadJsonStream(gz);
                    }
                }
                if (name.endsWith("graph_full.json")) {
                    try (InputStream raw = new BufferedInputStream(zip.getInputStream(entry), 65536)) {
                        return loadJsonStream(raw);
                    }
                }
            }
        }
        throw new IOException("No graph_full.json(.gz) entry found in " + zipPath);
    }

    public static RawRecipeGraph loadJsonStream(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in");
        JsonObject root;
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader).getAsJsonObject();
        }
        return parseRoot(root);
    }

    private static RawRecipeGraph parseRoot(JsonObject root) {
        long version = root.has("graphVersion") ? root.get("graphVersion").getAsLong() : 1L;
        RawRecipeGraph.Builder builder = RawRecipeGraph.builder(version);

        JsonArray resourcesArr = root.getAsJsonArray("resources");
        int resCount = resourcesArr.size();
        int[] exportToLayer0ResId = new int[resCount];
        ComponentStackKey[] resourceKeys = new ComponentStackKey[resCount];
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
            ComponentStackKey key = hasComp
                    ? OfflineContentTypes.withCanonicalComponents(ctId, loc, "comp#" + expId)
                    : OfflineContentTypes.bare(ctId, loc);

            int layer0Id = builder.internResource(key);
            if (expId >= 0 && expId < resCount) {
                exportToLayer0ResId[expId] = layer0Id;
                resourceKeys[expId] = key;
            }
        }

        JsonArray poolsArr = root.getAsJsonArray("candPools");
        int[][] pools = new int[poolsArr.size()][];
        for (int i = 0; i < poolsArr.size(); i++) {
            JsonArray arr = poolsArr.get(i).getAsJsonArray();
            int[] mapped = new int[arr.size()];
            for (int j = 0; j < arr.size(); j++) {
                int expId = arr.get(j).getAsInt();
                mapped[j] = (expId >= 0 && expId < resCount) ? exportToLayer0ResId[expId] : 0;
            }
            Arrays.sort(mapped);
            pools[i] = mapped;
        }

        JsonArray recipesArr = root.getAsJsonArray("recipes");
        for (int i = 0; i < recipesArr.size(); i++) {
            JsonObject recObj = recipesArr.get(i).getAsJsonObject();
            Namespace sysId = OfflineContentTypes.parseNamespace(recObj.get("sys").getAsString());
            Optional<ResourceLocation> explicitId = parseExplicitId(recObj);

            RecipeEvidenceTier tier = parseTier(recObj.has("ev") ? recObj.get("ev").getAsString() : "tierC");
            double fid = recObj.has("fid") ? recObj.get("fid").getAsDouble() : 0.7;

            Set<Namespace> sTags = Set.of();
            if (recObj.has("sTags")) {
                JsonArray tagArr = recObj.getAsJsonArray("sTags");
                if (!tagArr.isEmpty()) {
                    Set<Namespace> set = new LinkedHashSet<>(tagArr.size() * 2);
                    for (JsonElement elem : tagArr) {
                        set.add(OfflineContentTypes.parseNamespace(elem.getAsString()));
                    }
                    sTags = set;
                }
            }

            boolean handCraftable = false;
            MachineCapabilityId cap = MachineCapabilityGroups.capabilityOf(sysId);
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
                    int[] cands = (poolIdx >= 0 && poolIdx < pools.length) ? pools[poolIdx] : new int[0];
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
                        ComponentStackKey firstKey = builder.resourceOf(cands[0]);
                        Namespace ct = firstKey.contentTypeId();
                        tag = Optional.of(OfflineContentTypes.tagFor(ct, tagStr));
                    }
                    consumedInputs.add(new ConsumedInputSlot(tag, cands, amt, mode, Optional.empty()));
                }
            }

            List<ChannelSlot> channelSlots = new ArrayList<>();
            if (recObj.has("cat")) {
                for (JsonElement catElem : recObj.getAsJsonArray("cat")) {
                    JsonObject catObj = catElem.getAsJsonObject();
                    int poolIdx = catObj.get("pool").getAsInt();
                    int[] cands = (poolIdx >= 0 && poolIdx < pools.length) ? pools[poolIdx] : new int[0];
                    if (cands.length == 0) {
                        continue;
                    }
                    int dur = catObj.has("dur") ? catObj.get("dur").getAsInt() : 0;
                    int maxDur = catObj.has("maxDur") ? catObj.get("maxDur").getAsInt() : 0;
                    channelSlots.add(
                        new ChannelSlot(
                            ChannelSlotKind.catalyst,
                            Optional.empty(),
                            cands,
                            1L,
                            Math.max(0, dur),
                            Math.max(0, maxDur),
                            Optional.empty()
                        )
                    );
                }
            }

            List<OutputSlot> outputs = new ArrayList<>();
            if (recObj.has("out")) {
                for (JsonElement outElem : recObj.getAsJsonArray("out")) {
                    JsonObject outObj = outElem.getAsJsonObject();
                    int expRes = outObj.get("res").getAsInt();
                    long amt = outObj.get("amt").getAsLong();
                    float chance = outObj.has("chance") ? outObj.get("chance").getAsFloat() : 1.0f;
                    if (expRes >= 0 && expRes < resCount && amt > 0L) {
                        outputs.add(new OutputSlot(exportToLayer0ResId[expRes], amt, chance));
                    }
                }
            }
            if (outputs.isEmpty()) {
                continue;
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
                consumedInputs,
                channelSlots,
                outputs,
                0L,
                0L,
                i + 1L,
                false
            );
        }

        return builder.build();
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
