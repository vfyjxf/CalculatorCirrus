package dev.vfyjxf.cirrus.api.content;

import com.google.common.collect.MapMaker;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Canonicalizes {@link DataComponentMap}s so that component equality — the expensive part of
 * {@link MatchStrategy#identityAndComponent} — can be resolved by reference comparison.
 *
 * <p>Vanilla {@code PatchedDataComponentMap.equals} walks the prototype and patch maps entry by
 * entry on every call (recursing into nested stacks for container components), and its
 * {@code hashCode} is even costlier. This pool amortizes that cost: each map instance pays one
 * full hash/equality pass the first time it is canonicalized, after which all comparisons of
 * logically equal maps collapse to a single {@code ==} on the canonical representative.
 *
 * <p>Structure:
 * <ul>
 *     <li><b>Identity cache</b> — weak-keyed, so lookups never invoke the map's own
 *         {@code hashCode}/{@code equals} and entries evaporate with their stacks.</li>
 *     <li><b>Equality pool</b> — dedupes equal maps to the first-seen representative
 *         ({@code computeIfAbsent} performs the vanilla hash/equality pass once per distinct value).</li>
 * </ul>
 *
 * <p><b>Contract:</b> canonicalized maps must not be mutated afterwards — a mutated map would keep
 * its stale canonical representative. All {@code ContentStack} values in the recipe calculation and
 * planning pipeline are freshly constructed, read-only stacks, satisfying this contract.
 *
 * <p>Cleared on datapack/cache lifecycle by the client runtime; growth is additionally bounded by a
 * soft cap that simply drops the pool (representatives are lazily recomputed, and comparisons stay
 * correct through the {@code equals} fallback).
 */
@ApiStatus.Internal
public final class ComponentCanonicalizer {

    private static final int poolSoftCap = 1 << 16;
    private static final int patchDescriptionCacheCap = 1 << 16;

    private static final ConcurrentMap<DataComponentMap, DataComponentMap> identityCache = new MapMaker().weakKeys()
            .weakValues().concurrencyLevel(4).makeMap();

    private static final ConcurrentHashMap<PoolKey, DataComponentMap> pool = new ConcurrentHashMap<>(1024);
    private static final ConcurrentHashMap<DataComponentPatch, String> patchDescriptionCache = new ConcurrentHashMap<>(1024);
    private static final ConcurrentHashMap<DataComponentType<?>, String> componentTypeKeyCache = new ConcurrentHashMap<>(128);

    private static volatile long generation;

    private ComponentCanonicalizer() {}

    /**
     * @param map the components to canonicalize
     * @return a representative instance shared by all maps equal to {@code map}, or {@code null}
     * if {@code map} is {@code null}. Idempotent: equal maps always resolve to the same reference.
     */
    public static @Nullable DataComponentMap canonical(@Nullable DataComponentMap map) {
        if (map == null) return null;
        DataComponentMap cached = identityCache.get(map);
        if (cached != null) return cached;
        PoolKey key = new PoolKey(map, map.hashCode());
        DataComponentMap canonical = pool.computeIfAbsent(key, poolKey -> poolKey.map);
        identityCache.put(map, canonical);
        if (pool.size() > poolSoftCap) {
            clear();
        }
        return canonical;
    }

    /**
     * @return the current pool generation. Within one generation the pool is append-only, so two
     * canonical representatives resolved in the same generation being <b>different instances</b>
     * proves the underlying maps unequal — callers may use this to shortcut negative comparisons.
     * {@link #clear()} bumps the generation, invalidating that proof across generations.
     */
    public static long generation() {
        return generation;
    }

    /**
     * Returns a deterministic canonical description of the non-transient entries in {@code patch},
     * or {@code null} when the patch has no non-transient entries.
     */
    public static @Nullable String describePatch(@Nullable DataComponentPatch patch) {
        if (patch == null || patch.isEmpty()) {
            return null;
        }
        String cached = patchDescriptionCache.get(patch);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String computed = computePatchDescription(patch);
        if (patchDescriptionCache.size() < patchDescriptionCacheCap) {
            String prev = patchDescriptionCache.putIfAbsent(patch, computed);
            if (prev != null) {
                return prev.isEmpty() ? null : prev;
            }
        }
        return computed.isEmpty() ? null : computed;
    }

    private static String componentTypeKey(DataComponentType<?> compType) {
        String cached = componentTypeKeyCache.get(compType);
        if (cached != null) {
            return cached;
        }
        ResourceLocation compLoc = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(compType);
        String computed = compLoc != null ? compLoc.toString() : compType.getClass().getName();
        String prev = componentTypeKeyCache.putIfAbsent(compType, computed);
        return prev != null ? prev : computed;
    }

    private static String computePatchDescription(DataComponentPatch patch) {
        var entries = patch.entrySet();
        if (entries.size() == 1) {
            Map.Entry<DataComponentType<?>, Optional<?>> single = entries.iterator().next();
            DataComponentType<?> compType = single.getKey();
            if (compType == null || compType.isTransient()) {
                return "";
            }
            String compKey = componentTypeKey(compType);
            Optional<?> val = single.getValue();
            return compKey + "=" + val.map(Object::toString).orElse("!<removed>");
        }
        TreeMap<String, String> sortedPatch = new TreeMap<>();
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : entries) {
            DataComponentType<?> compType = entry.getKey();
            if (compType == null || compType.isTransient()) {
                continue;
            }
            String compKey = componentTypeKey(compType);
            Optional<?> val = entry.getValue();
            sortedPatch.put(compKey, val.map(Object::toString).orElse("!<removed>"));
        }
        if (sortedPatch.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(64);
        boolean first = true;
        for (var e : sortedPatch.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public static void clear() {
        identityCache.clear();
        pool.clear();
        patchDescriptionCache.clear();
        componentTypeKeyCache.clear();
        StackKey.clearCaches();
        generation++;
    }

    private record PoolKey(DataComponentMap map, int hash) {

        @Override
        public boolean equals(Object o) {
            return o instanceof PoolKey key && hash == key.hash && map.equals(key.map);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
