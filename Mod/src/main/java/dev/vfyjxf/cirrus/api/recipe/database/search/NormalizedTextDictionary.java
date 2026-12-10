package dev.vfyjxf.cirrus.api.recipe.database.search;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Build-scope interning dictionary for normalized document text. Every
 * {@link RecipeDatabaseSearchDocument} stores its normalized channel as ids
 * into one dictionary; the catalog build shares a single instance across all
 * parallel record chunks so equal normalized strings (item ids, tag paths,
 * mod namespaces) collapse onto one canonical instance instead of one
 * {@code normalize()} result per document occurrence.
 *
 * <p>Interning uses 64 striped primitive open-addressed hash shards with
 * per-shard slab id allocation so parallel document builders avoid
 * {@code ConcurrentHashMap} node allocations, {@code Integer} boxing, and
 * global {@code AtomicInteger} cache-line contention. Once {@link #seal()} is
 * called, reads switch to a flat {@code String[]} and the build shards and
 * chunks are released for GC.
 */
public final class NormalizedTextDictionary {

    private static final int chunkShift = 12;
    private static final int chunkSize = 1 << chunkShift;
    private static final int chunkMask = chunkSize - 1;
    private static final int shardCount = 64;
    private static final int shardMask = shardCount - 1;
    private static final int slabSize = 32;

    private volatile @Nullable Shard @Nullable [] shards = createShards();
    @SuppressWarnings("unchecked")
    private volatile AtomicReferenceArray<String> @Nullable [] chunks = new AtomicReferenceArray[16];
    private final Object chunkGrowLock = new Object();
    private final AtomicInteger nextId = new AtomicInteger();
    private volatile String @Nullable [] frozen;

    private static Shard[] createShards() {
        Shard[] out = new Shard[shardCount];
        for (int i = 0; i < shardCount; i++) {
            out[i] = new Shard();
        }
        return out;
    }

    /** Returns the id of {@code normalized}, registering it on first sight. */
    public int intern(String normalized) {
        int h = mix(normalized.hashCode());
        Shard[] table = shards;
        if (table == null) {
            table = ensureShardsReopened();
        }
        return table[h & shardMask].intern(normalized, h, this);
    }

    /**
     * Interns {@code normalized} and returns the canonical spelling: the
     * instance first registered for this key. Unknown inputs come back
     * themselves (they were just registered).
     */
    public String canonicalize(String normalized) {
        return value(intern(normalized));
    }

    /** Package-private dictionary cardinality for dense per-field mapping tables. */
    int size() {
        String[] frozenValues = frozen;
        return frozenValues != null ? frozenValues.length : nextId.get();
    }

    /** Package-private direct access to the flat sealed array when available. */
    @SuppressWarnings("PMD.MethodReturnsInternalArray") // read-only sealed snapshot
    String @Nullable [] frozenValues() {
        return frozen;
    }

    /** Resolves a normalized-text id returned by {@link #intern}. */
    public String value(int id) {
        String[] frozenValues = frozen;
        if (frozenValues != null) {
            String value = id >= 0 && id < frozenValues.length ? frozenValues[id] : null;
            return value == null ? "" : value;
        }
        if (id < 0) {
            return "";
        }
        int chunkIndex = id >>> chunkShift;
        AtomicReferenceArray<String>[] table = chunks;
        if (table == null || chunkIndex >= table.length) {
            return "";
        }
        AtomicReferenceArray<String> chunk = table[chunkIndex];
        if (chunk == null) {
            return "";
        }
        String value = chunk.get(id & chunkMask);
        return value == null ? "" : value;
    }

    /**
     * Switches {@link #value} to flat-array reads and releases the build
     * shards and chunks. Callers must guarantee no producer threads remain;
     * a second call is a no-op.
     */
    public synchronized void seal() {
        if (frozen != null) {
            return;
        }
        int total = nextId.get();
        String[] sealed = new String[total];
        AtomicReferenceArray<String>[] table = chunks;
        if (table != null) {
            int fullChunks = total >>> chunkShift;
            for (int c = 0; c <= fullChunks && c < table.length; c++) {
                AtomicReferenceArray<String> chunk = table[c];
                if (chunk == null) {
                    continue;
                }
                int base = c << chunkShift;
                int limit = Math.min(chunkSize, total - base);
                for (int offset = 0; offset < limit; offset++) {
                    sealed[base + offset] = chunk.get(offset);
                }
            }
        }
        frozen = sealed;
        chunks = null;
        shards = null;
    }

    private synchronized Shard[] ensureShardsReopened() {
        Shard[] existing = shards;
        if (existing != null) {
            return existing;
        }
        Shard[] rebuilt = createShards();
        String[] sealed = frozen;
        if (sealed != null) {
            for (int id = 0; id < sealed.length; id++) {
                String value = sealed[id];
                if (value != null) {
                    setChunkValue(id, value);
                    int h = mix(value.hashCode());
                    rebuilt[h & shardMask].putExisting(value, h, id);
                }
            }
            frozen = null;
        }
        shards = rebuilt;
        return rebuilt;
    }

    int reserveSlab() {
        return nextId.getAndAdd(slabSize);
    }

    void setChunkValue(int id, @Nullable String value) {
        int chunkIndex = id >>> chunkShift;
        AtomicReferenceArray<String> chunk = chunkForWrite(chunkIndex);
        chunk.set(id & chunkMask, value);
    }

    private AtomicReferenceArray<String> chunkForWrite(int chunkIndex) {
        AtomicReferenceArray<String>[] table = chunks;
        if (table != null && chunkIndex < table.length) {
            AtomicReferenceArray<String> existing = table[chunkIndex];
            if (existing != null) {
                return existing;
            }
        }
        synchronized (chunkGrowLock) {
            AtomicReferenceArray<String>[] current = chunks;
            if (current == null) {
                @SuppressWarnings("unchecked")
                AtomicReferenceArray<String>[] fresh = new AtomicReferenceArray[Math.max(16, chunkIndex + 1)];
                current = fresh;
                chunks = current;
            } else if (chunkIndex >= current.length) {
                int newLen = Math.max(current.length << 1, chunkIndex + 1);
                current = Arrays.copyOf(current, newLen);
                chunks = current;
            }
            AtomicReferenceArray<String> existing = current[chunkIndex];
            if (existing == null) {
                existing = new AtomicReferenceArray<>(chunkSize);
                current[chunkIndex] = existing;
            }
            return existing;
        }
    }

    private static int mix(int h) {
        h ^= (h >>> 16);
        h *= 0x7FEB352D;
        h ^= (h >>> 15);
        return h;
    }

    private static final class Shard {
        private static final int initialCapacity = 64;
        private String[] keys = new String[initialCapacity];
        private int[] values = new int[initialCapacity];
        private int mask = initialCapacity - 1;
        private int size;
        private int resizeThreshold = (initialCapacity * 2) / 3;
        private int slabNext;
        private int slabLimit;

        private synchronized int intern(String key, int mixedHash, NormalizedTextDictionary owner) {
            String[] kArr = keys;
            int m = mask;
            int slot = (mixedHash >>> 6) & m;
            while (true) {
                String k = kArr[slot];
                if (k == null) {
                    if (size >= resizeThreshold) {
                        rehash();
                        kArr = keys;
                        m = mask;
                        slot = (mixedHash >>> 6) & m;
                        while (kArr[slot] != null) {
                            slot = (slot + 1) & m;
                        }
                    }
                    int id = allocateId(owner);
                    owner.setChunkValue(id, key);
                    kArr[slot] = key;
                    values[slot] = id;
                    size++;
                    return id;
                }
                if (k == key || k.equals(key)) { // NOPMD UseEqualsToCompareStrings
                    return values[slot];
                }
                slot = (slot + 1) & m;
            }
        }

        private void putExisting(String key, int mixedHash, int id) {
            if (size >= resizeThreshold) {
                rehash();
            }
            int slot = (mixedHash >>> 6) & mask;
            while (keys[slot] != null) {
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            values[slot] = id;
            size++;
        }

        private int allocateId(NormalizedTextDictionary owner) {
            if (slabNext >= slabLimit) {
                int base = owner.reserveSlab();
                slabNext = base;
                slabLimit = base + slabSize;
            }
            return slabNext++;
        }

        private void rehash() {
            String[] oldKeys = keys;
            int[] oldValues = values;
            int newCap = oldKeys.length << 1;
            String[] nextKeys = new String[newCap];
            int[] nextValues = new int[newCap];
            int newMask = newCap - 1;
            for (int i = 0; i < oldKeys.length; i++) {
                String k = oldKeys[i];
                if (k == null) {
                    continue;
                }
                int slot = (mix(k.hashCode()) >>> 6) & newMask;
                while (nextKeys[slot] != null) {
                    slot = (slot + 1) & newMask;
                }
                nextKeys[slot] = k;
                nextValues[slot] = oldValues[i];
            }
            this.keys = nextKeys;
            this.values = nextValues;
            this.mask = newMask;
            this.resizeThreshold = (newCap * 2) / 3;
        }
    }
}
