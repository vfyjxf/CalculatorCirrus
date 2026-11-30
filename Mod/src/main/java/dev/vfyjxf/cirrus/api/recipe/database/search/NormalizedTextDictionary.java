package dev.vfyjxf.cirrus.api.recipe.database.search;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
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
 * <p>Lifecycle: producers call {@link #intern}/{@code canonicalize} freely
 * and concurrently while documents are built; once the owning
 * {@link RecipeDatabaseSearchEngine} finishes collecting documents it calls
 * {@link #seal()}, freezing id-to-string reads into a flat array and dropping
 * the chunked build table. {@link #value(int)} is an array load both before
 * and after sealing, paying no boxing or hashing on the hot path.
 */
public final class NormalizedTextDictionary {

    private static final int chunkShift = 12;
    private static final int chunkSize = 1 << chunkShift;
    private static final int chunkMask = chunkSize - 1;

    private final ConcurrentHashMap<String, Integer> ids = new ConcurrentHashMap<>(8192);
    @SuppressWarnings("unchecked")
    private volatile AtomicReferenceArray<String> @Nullable [] chunks = new AtomicReferenceArray[16];
    private final Object chunkGrowLock = new Object();
    private final AtomicInteger nextId = new AtomicInteger();
    private volatile String @Nullable [] frozen;

    /** Returns the id of {@code normalized}, registering it on first sight. */
    public int intern(String normalized) {
        Integer existing = ids.get(normalized);
        if (existing != null) {
            return existing;
        }
        // reserve the value before publishing the id so a racing reader of the
        // same id can always resolve its string during the unsealed window
        int reserved = nextId.getAndIncrement();
        setChunkValue(reserved, normalized);
        Integer published = ids.putIfAbsent(normalized, reserved);
        if (published != null) {
            setChunkValue(reserved, null);
            return published;
        }
        return reserved;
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

    /** Resolves a normalized-text id returned by {@link #intern}. */
    public String value(int id) {
        String[] frozenValues = frozen;
        if (frozenValues != null) {
            return frozenValues[id];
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
     * chunks. Callers must guarantee no producer threads remain; a second call
     * is a no-op.
     */
    public synchronized void seal() {
        if (frozen != null) {
            return;
        }
        int total = nextId.get();
        String[] sealed = new String[total];
        AtomicReferenceArray<String>[] table = chunks;
        if (table != null) {
            for (int id = 0; id < total; id++) {
                int chunkIndex = id >>> chunkShift;
                if (chunkIndex < table.length) {
                    AtomicReferenceArray<String> chunk = table[chunkIndex];
                    if (chunk != null) {
                        sealed[id] = chunk.get(id & chunkMask);
                    }
                }
            }
        }
        frozen = sealed;
        chunks = null;
    }

    private void setChunkValue(int id, @Nullable String value) {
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
}
