package dev.vfyjxf.cirrus.production.universe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloMetadata;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.MonteCarloResourceEvidence;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Lossless JSON codec for {@link WorldTruthSnapshot} (both static world-truth facts and optional
 * Monte Carlo simulation evidence), shared by in-game {@code graph_full.json.gz} v2 export,
 * standalone sidecar {@code world_truth.json(.gz)} files, and offline benchmark loading.
 */
public final class WorldTruthJsonCodec {

    private static final int codecSchemaVersion = 2;
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private WorldTruthJsonCodec() {}

    public static JsonObject toJson(WorldTruthSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", codecSchemaVersion);

        JsonArray sourcesArr = new JsonArray();
        for (WorldSourceFact fact : snapshot.worldSources().values()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", fact.resource().displayId());
            row.addProperty("ct", fact.resource().contentTypeId().toString());
            row.addProperty("kind", fact.kind().name());
            row.addProperty("diff", round4(fact.objectiveDifficulty()));
            if (fact.reusableCatalyst()) {
                row.addProperty("cat", true);
            }
            sourcesArr.add(row);
        }
        root.add("worldSources", sourcesArr);

        JsonArray facArr = new JsonArray();
        for (StackKey fac : snapshot.inWorldFacilities()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", fac.displayId());
            row.addProperty("ct", fac.contentTypeId().toString());
            facArr.add(row);
        }
        root.add("inWorldFacilities", facArr);

        JsonArray linksArr = new JsonArray();
        for (Map.Entry<StackKey, StackKey> e : snapshot.containerFluidLinks().entrySet()) {
            JsonObject row = new JsonObject();
            row.addProperty("container", e.getKey().displayId());
            row.addProperty("containerCt", e.getKey().contentTypeId().toString());
            row.addProperty("fluid", e.getValue().displayId());
            row.addProperty("fluidCt", e.getValue().contentTypeId().toString());
            linksArr.add(row);
        }
        root.add("containerFluidLinks", linksArr);

        if (snapshot.hasMonteCarloEvidence() || snapshot.monteCarloMetadata() != null) {
            JsonObject mcObj = new JsonObject();
            MonteCarloMetadata meta = snapshot.monteCarloMetadata();
            if (meta != null) {
                JsonObject metaObj = new JsonObject();
                metaObj.addProperty("sourceTag", meta.sourceTag());
                metaObj.addProperty("seed", meta.seed());
                metaObj.addProperty("chunksSampled", meta.chunksSampled());
                metaObj.addProperty("lootRollsPerTable", meta.lootRollsPerTable());
                JsonArray dims = new JsonArray();
                for (String dim : meta.dimensionsSampled()) {
                    dims.add(dim);
                }
                metaObj.add("dimensions", dims);
                mcObj.add("metadata", metaObj);
            }
            JsonArray evArr = new JsonArray();
            for (MonteCarloResourceEvidence ev : snapshot.monteCarloEvidence().values()) {
                JsonObject row = new JsonObject();
                row.addProperty("id", ev.resource().displayId());
                row.addProperty("ct", ev.resource().contentTypeId().toString());
                row.addProperty("kind", ev.primaryKind().name());
                if (!ev.primaryDimension().isEmpty()) {
                    row.addProperty("dim", ev.primaryDimension());
                }
                if (ev.expectedYieldPerChunk() > 0.0) {
                    row.addProperty("perChunk", round4(ev.expectedYieldPerChunk()));
                }
                if (ev.expectedYieldPerRoll() > 0.0) {
                    row.addProperty("perRoll", round4(ev.expectedYieldPerRoll()));
                }
                row.addProperty("hitProb", round4(ev.hitProbability()));
                row.addProperty("samples", ev.sampleCount());
                evArr.add(row);
            }
            mcObj.add("evidence", evArr);
            root.add("monteCarlo", mcObj);
        }
        return root;
    }

    public static WorldTruthSnapshot fromJson(JsonObject root) {
        Objects.requireNonNull(root, "root");
        WorldTruthSnapshot.Builder b = WorldTruthSnapshot.builder();

        if (root.has("worldSources") && root.get("worldSources").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("worldSources")) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject row = elem.getAsJsonObject();
                StackKey key = parseStackKey(row, "id", "ct");
                WorldSourceKind kind = parseKind(row.has("kind") ? row.get("kind").getAsString() : "blockDrop");
                double diff = row.has("diff") ? Math.max(0.0, row.get("diff").getAsDouble()) : 1.0;
                boolean cat = row.has("cat") && row.get("cat").getAsBoolean();
                b.worldSource(key, kind, diff, cat);
            }
        }

        if (root.has("inWorldFacilities") && root.get("inWorldFacilities").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("inWorldFacilities")) {
                if (elem.isJsonObject()) {
                    b.inWorldFacility(parseStackKey(elem.getAsJsonObject(), "id", "ct"));
                } else if (elem.isJsonPrimitive()) {
                    b.inWorldFacility(parseBareKey(elem.getAsString(), "minecraft:item"));
                }
            }
        }

        if (root.has("containerFluidLinks") && root.get("containerFluidLinks").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("containerFluidLinks")) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject row = elem.getAsJsonObject();
                StackKey container = parseStackKey(row, "container", "containerCt");
                StackKey fluid = parseStackKey(row, "fluid", "fluidCt", "minecraft:fluid");
                b.containerFluidLink(container, fluid);
            }
        }

        if (root.has("monteCarlo") && root.get("monteCarlo").isJsonObject()) {
            JsonObject mcObj = root.getAsJsonObject("monteCarlo");
            if (mcObj.has("metadata") && mcObj.get("metadata").isJsonObject()) {
                JsonObject m = mcObj.getAsJsonObject("metadata");
                String sourceTag = m.has("sourceTag") ? m.get("sourceTag").getAsString() : "unknown";
                long seed = m.has("seed") ? m.get("seed").getAsLong() : 0L;
                int chunks = m.has("chunksSampled") ? m.get("chunksSampled").getAsInt() : 0;
                int rolls = m.has("lootRollsPerTable") ? m.get("lootRollsPerTable").getAsInt() : 0;
                Set<String> dims = new LinkedHashSet<>();
                if (m.has("dimensions") && m.get("dimensions").isJsonArray()) {
                    for (JsonElement d : m.getAsJsonArray("dimensions")) {
                        dims.add(d.getAsString());
                    }
                }
                b.monteCarloMetadata(new MonteCarloMetadata(sourceTag, seed, chunks, rolls, dims));
            }
            if (mcObj.has("evidence") && mcObj.get("evidence").isJsonArray()) {
                for (JsonElement elem : mcObj.getAsJsonArray("evidence")) {
                    if (!elem.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = elem.getAsJsonObject();
                    StackKey key = parseStackKey(row, "id", "ct");
                    WorldSourceKind kind = parseKind(row.has("kind") ? row.get("kind").getAsString() : "blockDrop");
                    String dim = row.has("dim") ? row.get("dim").getAsString() : "";
                    double perChunk = row.has("perChunk") ? Math.max(0.0, row.get("perChunk").getAsDouble()) : 0.0;
                    double perRoll = row.has("perRoll") ? Math.max(0.0, row.get("perRoll").getAsDouble()) : 0.0;
                    double hitProb = row.has("hitProb")
                            ? Math.max(0.0, Math.min(1.0, row.get("hitProb").getAsDouble()))
                            : 0.5;
                    int samples = row.has("samples") ? Math.max(0, row.get("samples").getAsInt()) : 1;
                    b.monteCarloEvidence(
                        new MonteCarloResourceEvidence(key, kind, dim, perChunk, perRoll, hitProb, samples)
                    );
                }
            }
        }

        return b.build();
    }

    public static void writeToFile(Path path, WorldTruthSnapshot snapshot) throws IOException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(snapshot, "snapshot");
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String json = prettyGson.toJson(toJson(snapshot));
        boolean gzip = path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gz");
        try (OutputStream raw = new BufferedOutputStream(Files.newOutputStream(path), 32768);
                OutputStream out = gzip ? new GZIPOutputStream(raw, 32768) : raw;
                OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            writer.write(json);
        }
    }

    public static WorldTruthSnapshot readFromFile(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        boolean gzip = path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gz");
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 32768);
                InputStream in = gzip ? new GZIPInputStream(raw, 32768) : raw;
                InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            return fromJson(obj);
        }
    }

    private static StackKey parseStackKey(JsonObject row, String idField, String ctField) {
        return parseStackKey(row, idField, ctField, "minecraft:item");
    }

    private static StackKey parseStackKey(JsonObject row, String idField, String ctField, String defaultCt) {
        String id = row.get(idField).getAsString();
        String ct = row.has(ctField) ? row.get(ctField).getAsString() : defaultCt;
        return parseBareKey(id, ct);
    }

    private static StackKey parseBareKey(String displayId, String ctStr) {
        Namespace ct = OfflineContentTypes.normalizeContentTypeId(ctStr);
        if (ct == null) {
            ct = OfflineContentTypes.itemContentType;
        }
        ResourceLocation loc = OfflineContentTypes.toSafeLocation(displayId);
        return OfflineContentTypes.bare(ct, loc);
    }

    private static WorldSourceKind parseKind(String raw) {
        for (WorldSourceKind k : WorldSourceKind.values()) {
            if (k.name().equalsIgnoreCase(raw)) {
                return k;
            }
        }
        return WorldSourceKind.blockDrop;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
