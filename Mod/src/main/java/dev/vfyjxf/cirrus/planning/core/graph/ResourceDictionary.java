package dev.vfyjxf.cirrus.planning.core.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

public final class ResourceDictionary {

    private final ComponentStackKey[] keys;
    private final Object2IntOpenHashMap<ComponentStackKey> idByKey;
    private final String[] canonicalStrings;

    private ResourceDictionary(
        ComponentStackKey[] keys,
        Object2IntOpenHashMap<ComponentStackKey> idByKey,
        String[] canonicalStrings
    ) {
        this.keys = keys;
        this.idByKey = idByKey;
        this.canonicalStrings = canonicalStrings;
    }

    public int size() {
        return keys.length;
    }

    public ComponentStackKey keyOf(int id) {
        return keys[id];
    }

    public String shortStringOf(int id) {
        return canonicalStrings[id];
    }

    public int idOf(ComponentStackKey key) {
        return idByKey.getInt(key);
    }

    public static @Nullable ComponentStackKey normalizeOrNull(
        @Nullable ComponentStackKey raw,
        int @Nullable [] normalizedCounter
    ) {
        return raw;
    }

    static final class Builder {

        private final Object2IntOpenHashMap<ComponentStackKey> tempIds = new Object2IntOpenHashMap<>(8192);
        private ComponentStackKey[] tempKeys = new ComponentStackKey[4096];
        private int count;

        Builder() {
            tempIds.defaultReturnValue(-1);
        }

        int internRaw(@Nullable ComponentStackKey raw, int[] normalizedCounter) {
            if (raw == null) {
                return -1;
            }
            return intern(raw);
        }

        int intern(ComponentStackKey key) {
            int existing = tempIds.getInt(key);
            if (existing >= 0) {
                return existing;
            }
            int id = count++;
            if (id == tempKeys.length) {
                tempKeys = Arrays.copyOf(tempKeys, tempKeys.length * 2);
            }
            tempKeys[id] = key;
            tempIds.put(key, id);
            return id;
        }

        Built freeze() {
            ComponentStackKey[] sorted = Arrays.copyOf(tempKeys, count);
            if (count >= 8192) {
                Arrays.parallelSort(sorted);
            } else {
                Arrays.sort(sorted);
            }
            Object2IntOpenHashMap<ComponentStackKey> finalMap = new Object2IntOpenHashMap<>(Math.max(16, count));
            finalMap.defaultReturnValue(-1);
            String[] canonical = new String[count];
            for (int i = 0; i < count; i++) {
                finalMap.put(sorted[i], i);
                canonical[i] = sorted[i].canonicalKey();
            }
            int[] perm = new int[count];
            for (int oldId = 0; oldId < count; oldId++) {
                perm[oldId] = finalMap.getInt(tempKeys[oldId]);
            }
            return new Built(new ResourceDictionary(sorted, finalMap, canonical), perm);
        }
    }

    record Built(ResourceDictionary dictionary, int[] oldToCanonical) {}
}
