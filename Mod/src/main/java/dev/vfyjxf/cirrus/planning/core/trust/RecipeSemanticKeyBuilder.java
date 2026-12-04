package dev.vfyjxf.cirrus.planning.core.trust;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeSemanticKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Deterministic SHA-256 semantic key builder:
 * invariant to JEI page enumeration order and commutative slot permutation,
 * while strictly distinguishing machines, gates, opaque constraints, and slot match semantics.
 *
 * <p>Streams UTF-8 bytes directly into a thread-local SHA-256 digest and caches sorted
 * candidate-list encodings across recipes to avoid multi-gigabyte string allocations on
 * large modpacks.
 */
public final class RecipeSemanticKeyBuilder {

    private static final byte[] bytesSysPrefix = "sys=".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesMachPrefix = "|mach=".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesOpaque1 = "|opaque=1|in=[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesOpaque0 = "|opaque=0|in=[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesOutBracket = "]|out=[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesIoStart = "I=[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesIoMid = "]|O=[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesOutPrefix = "OUT:".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesShortOutPrefix = "O:".getBytes(StandardCharsets.UTF_8);

    private static final SortedCandBytes emptyCands = new SortedCandBytes(new byte[0], true, "");

    private RecipeSemanticKeyBuilder() {}

    public static RecipeSemanticKey build(RawRecipeRecord record) {
        return build(record, true, null);
    }

    public static RecipeSemanticKey build(RawRecipeRecord record, boolean commutativeInputSlots) {
        return build(record, commutativeInputSlots, null);
    }

    public static RecipeSemanticKey build(
        RawRecipeRecord record,
        boolean commutativeInputSlots,
        @Nullable BatchCache cache
    ) {
        Objects.requireNonNull(record, "record");
        BatchCache c = cache;
        MessageDigest md = RecipeSemanticKey.threadLocalSha256();
        byte[] scratch = c != null ? c.scratch : new byte[256];

        String sysStr = c != null ? c.namespaceString(record.systemId()) : record.systemId().toString();
        md.update(bytesSysPrefix);
        updateString(md, sysStr, scratch);

        List<MachineEntry> rawMachines = record.machines();
        int machCount = rawMachines.size();
        String firstMach = "none";
        md.update(bytesMachPrefix);
        if (machCount == 1) {
            firstMach = rawMachines.get(0).canonicalKey();
            updateString(md, firstMach, scratch);
        } else if (machCount > 1) {
            String[] machines = new String[machCount];
            for (int i = 0; i < machCount; i++) {
                machines[i] = rawMachines.get(i).canonicalKey();
            }
            Arrays.sort(machines);
            firstMach = machines[0];
            for (int i = 0; i < machCount; i++) {
                if (i > 0) md.update((byte) ',');
                updateString(md, machines[i], scratch);
            }
        }

        md.update(record.hasOpaqueConstraint() ? bytesOpaque1 : bytesOpaque0);

        List<RawIngredientSlot> rawInputs = record.inputs();
        int inCount = rawInputs.size();
        if (inCount == 1) {
            updateBuildInputSlot(md, rawInputs.get(0), c, scratch);
        } else if (inCount > 1) {
            if (!commutativeInputSlots) {
                for (int i = 0; i < inCount; i++) {
                    if (i > 0) md.update((byte) ';');
                    updateBuildInputSlot(md, rawInputs.get(i), c, scratch);
                }
            } else {
                SlotToken[] tokens = new SlotToken[inCount];
                for (int i = 0; i < inCount; i++) {
                    tokens[i] = buildSlotToken(rawInputs.get(i), c);
                }
                Arrays.sort(tokens);
                for (int i = 0; i < inCount; i++) {
                    if (i > 0) md.update((byte) ';');
                    tokens[i].writeTo(md, scratch);
                }
            }
        }

        md.update(bytesOutBracket);
        List<RawOutputSlot> rawOutputs = record.outputs();
        int outCount = rawOutputs.size();
        if (outCount == 1) {
            RawOutputSlot out = rawOutputs.get(0);
            md.update(bytesOutPrefix);
            updateLong(md, out.amount(), scratch);
            md.update((byte) ':');
            updateString(md, out.resource().canonicalKey(), scratch);
        } else if (outCount > 1) {
            String[] outputTokens = new String[outCount];
            for (int i = 0; i < outCount; i++) {
                RawOutputSlot out = rawOutputs.get(i);
                outputTokens[i] = "OUT:" + out.amount() + ":" + out.resource().canonicalKey();
            }
            Arrays.sort(outputTokens);
            for (int i = 0; i < outCount; i++) {
                if (i > 0) md.update((byte) ';');
                updateString(md, outputTokens[i], scratch);
            }
        }
        md.update((byte) ']');

        String hex = RecipeSemanticKey.toHex(md.digest());
        String lineage = sysStr + "|inCount=" + inCount + "|outCount=" + outCount + "|mach=" + firstMach;
        if (c != null) {
            lineage = c.internLineage(lineage);
        }
        return RecipeSemanticKey.ofDigest(record.systemId(), hex, lineage);
    }

    /** Cross-system I/O fingerprint (ignores systemId so JEI mirrors of native systems deduplicate). */
    public static String ioFingerprint(RawRecipeRecord record) {
        return ioFingerprint(record, null);
    }

    public static String ioFingerprint(RawRecipeRecord record, @Nullable BatchCache cache) {
        BatchCache c = cache;
        MessageDigest md = RecipeSemanticKey.threadLocalSha256();
        byte[] scratch = c != null ? c.scratch : new byte[256];

        md.update(bytesIoStart);
        List<RawIngredientSlot> rawInputs = record.inputs();
        int inCount = rawInputs.size();
        if (inCount == 1) {
            updateIoInputSlot(md, rawInputs.get(0), c, scratch);
        } else if (inCount > 1) {
            SlotToken[] tokens = new SlotToken[inCount];
            for (int i = 0; i < inCount; i++) {
                tokens[i] = ioSlotToken(rawInputs.get(i), c);
            }
            Arrays.sort(tokens);
            for (int i = 0; i < inCount; i++) {
                if (i > 0) md.update((byte) ';');
                tokens[i].writeTo(md, scratch);
            }
        }

        md.update(bytesIoMid);
        List<RawOutputSlot> rawOutputs = record.outputs();
        int outCount = rawOutputs.size();
        if (outCount == 1) {
            RawOutputSlot out = rawOutputs.get(0);
            md.update(bytesShortOutPrefix);
            updateLong(md, out.amount(), scratch);
            md.update((byte) ':');
            updateString(md, out.resource().canonicalKey(), scratch);
        } else if (outCount > 1) {
            String[] outs = new String[outCount];
            for (int i = 0; i < outCount; i++) {
                RawOutputSlot out = rawOutputs.get(i);
                outs[i] = "O:" + out.amount() + ":" + out.resource().canonicalKey();
            }
            Arrays.sort(outs);
            for (int i = 0; i < outCount; i++) {
                if (i > 0) md.update((byte) ';');
                updateString(md, outs[i], scratch);
            }
        }
        md.update((byte) ']');
        return RecipeSemanticKey.toHex(md.digest());
    }

    private static void updateBuildInputSlot(
        MessageDigest md,
        RawIngredientSlot in,
        @Nullable BatchCache cache,
        byte[] scratch
    ) {
        updateString(md, in.catalyst() ? "CAT:" : "IN:", scratch);
        updateLong(md, in.amount(), scratch);
        md.update((byte) ':');
        updateString(md, in.matchMode().name(), scratch);
        md.update((byte) ':');
        String tagToken = tagTokenOf(in, cache);
        updateString(md, tagToken, scratch);
        md.update((byte) ':');
        writeCandidates(md, in.candidates(), cache, scratch);
        if (in.predicate().isPresent()) {
            updateString(md, "|pred=", scratch);
            updateString(md, in.predicate().get().semanticSignature(), scratch);
        }
    }

    private static void updateIoInputSlot(
        MessageDigest md,
        RawIngredientSlot in,
        @Nullable BatchCache cache,
        byte[] scratch
    ) {
        updateString(md, in.catalyst() ? "C:" : "I:", scratch);
        updateLong(md, in.amount(), scratch);
        md.update((byte) ':');
        writeCandidates(md, in.candidates(), cache, scratch);
        if (in.predicate().isPresent()) {
            updateString(md, "|p=", scratch);
            updateString(md, in.predicate().get().semanticSignature(), scratch);
        }
    }

    private static SlotToken buildSlotToken(RawIngredientSlot in, @Nullable BatchCache cache) {
        String prefix = (in.catalyst() ? "CAT:" : "IN:")
                + in.amount()
                + ":" + in.matchMode().name()
                + ":" + tagTokenOf(in, cache)
                + ":";
        String suffix = in.predicate().isPresent() ? "|pred=" + in.predicate().get().semanticSignature() : "";
        List<ComponentStackKey> cands = in.candidates();
        if (cands.isEmpty()) {
            return new SlotToken(prefix, "", null, suffix);
        }
        if (cands.size() == 1) {
            return new SlotToken(prefix, cands.get(0).canonicalKey(), null, suffix);
        }
        return new SlotToken(prefix, null, resolveCandBytes(cands, cache), suffix);
    }

    private static SlotToken ioSlotToken(RawIngredientSlot in, @Nullable BatchCache cache) {
        String prefix = (in.catalyst() ? "C:" : "I:") + in.amount() + ":";
        String suffix = in.predicate().isPresent() ? "|p=" + in.predicate().get().semanticSignature() : "";
        List<ComponentStackKey> cands = in.candidates();
        if (cands.isEmpty()) {
            return new SlotToken(prefix, "", null, suffix);
        }
        if (cands.size() == 1) {
            return new SlotToken(prefix, cands.get(0).canonicalKey(), null, suffix);
        }
        return new SlotToken(prefix, null, resolveCandBytes(cands, cache), suffix);
    }

    private static String tagTokenOf(RawIngredientSlot in, @Nullable BatchCache cache) {
        if (in.tagKey().isEmpty()) {
            return "-";
        }
        TagKey<?> tk = in.tagKey().get();
        return cache != null ? cache.tagString(tk) : PlanningTagKeys.canonicalString(tk);
    }

    private static void writeCandidates(
        MessageDigest md,
        List<ComponentStackKey> cands,
        @Nullable BatchCache cache,
        byte[] scratch
    ) {
        int sz = cands.size();
        if (sz == 0) {
            return;
        }
        if (sz == 1) {
            updateString(md, cands.get(0).canonicalKey(), scratch);
            return;
        }
        SortedCandBytes scb = resolveCandBytes(cands, cache);
        md.update(scb.utf8);
    }

    private static SortedCandBytes resolveCandBytes(List<ComponentStackKey> cands, @Nullable BatchCache cache) {
        if (cands.isEmpty()) {
            return emptyCands;
        }
        if (cache != null) {
            return cache.getOrComputeCandidates(cands);
        }
        return computeCandBytes(cands);
    }

    private static SortedCandBytes computeCandBytes(List<ComponentStackKey> cands) {
        int sz = cands.size();
        String[] keys = new String[sz];
        int totalChars = sz - 1;
        boolean allAscii = true;
        for (int i = 0; i < sz; i++) {
            String k = cands.get(i).canonicalKey();
            keys[i] = k;
            int len = k.length();
            totalChars += len;
            if (allAscii) {
                for (int j = 0; j < len; j++) {
                    if (k.charAt(j) >= 0x80) {
                        allAscii = false;
                        break;
                    }
                }
            }
        }
        Arrays.sort(keys);
        if (allAscii) {
            byte[] out = new byte[totalChars];
            int pos = 0;
            for (int i = 0; i < sz; i++) {
                if (i > 0) {
                    out[pos++] = (byte) ',';
                }
                String k = keys[i];
                int len = k.length();
                for (int j = 0; j < len; j++) {
                    out[pos++] = (byte) k.charAt(j);
                }
            }
            return new SortedCandBytes(out, true, null);
        }
        String joined = String.join(",", keys);
        return new SortedCandBytes(joined.getBytes(StandardCharsets.UTF_8), false, joined);
    }

    private static void updateString(MessageDigest md, String s, byte[] scratch) {
        int len = s.length();
        if (len == 0) {
            return;
        }
        int pos = 0;
        int cap = scratch.length;
        for (int i = 0; i < len; i++) {
            char ch = s.charAt(i);
            if (ch >= 0x80) {
                if (pos > 0) {
                    md.update(scratch, 0, pos);
                }
                md.update(s.substring(i).getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (pos == cap) {
                md.update(scratch, 0, pos);
                pos = 0;
            }
            scratch[pos++] = (byte) ch;
        }
        if (pos > 0) {
            md.update(scratch, 0, pos);
        }
    }

    private static void updateLong(MessageDigest md, long v, byte[] scratch) {
        if (v == 0L) {
            md.update((byte) '0');
            return;
        }
        if (v == Long.MIN_VALUE) {
            updateString(md, "-9223372036854775808", scratch);
            return;
        }
        int pos = 24;
        boolean neg = v < 0L;
        long val = neg ? -v : v;
        while (val > 0L) {
            long q = val / 10L;
            scratch[--pos] = (byte) ('0' + (val - q * 10L));
            val = q;
        }
        if (neg) {
            scratch[--pos] = (byte) '-';
        }
        md.update(scratch, pos, 24 - pos);
    }

    private record SortedCandBytes(byte[] utf8, boolean asciiOnly, @Nullable String fallbackStr) {
        int charLength() {
            return asciiOnly ? utf8.length : Objects.requireNonNull(fallbackStr).length();
        }

        char charAt(int idx) {
            return asciiOnly ? (char) (utf8[idx] & 0xFF) : Objects.requireNonNull(fallbackStr).charAt(idx);
        }
    }

    private static final class SlotToken implements Comparable<SlotToken> {
        private final String prefix;
        private final @Nullable String singleCand;
        private final @Nullable SortedCandBytes multiCands;
        private final String suffix;
        private final int totalLength;

        SlotToken(
            String prefix,
            @Nullable String singleCand,
            @Nullable SortedCandBytes multiCands,
            String suffix
        ) {
            this.prefix = prefix;
            this.singleCand = singleCand;
            this.multiCands = multiCands;
            this.suffix = suffix;
            int midLen = singleCand != null ? singleCand.length() : Objects.requireNonNull(multiCands).charLength();
            this.totalLength = prefix.length() + midLen + suffix.length();
        }

        void writeTo(MessageDigest md, byte[] scratch) {
            updateString(md, prefix, scratch);
            if (singleCand != null) {
                updateString(md, singleCand, scratch);
            } else if (multiCands != null) {
                md.update(multiCands.utf8);
            }
            if (!suffix.isEmpty()) {
                updateString(md, suffix, scratch);
            }
        }

        private char charAtVirtual(int idx) {
            int pLen = prefix.length();
            if (idx < pLen) {
                return prefix.charAt(idx);
            }
            int rel = idx - pLen;
            if (singleCand != null) {
                int sLen = singleCand.length();
                return rel < sLen ? singleCand.charAt(rel) : suffix.charAt(rel - sLen);
            }
            SortedCandBytes mc = Objects.requireNonNull(multiCands);
            int mLen = mc.charLength();
            return rel < mLen ? mc.charAt(rel) : suffix.charAt(rel - mLen);
        }

        @Override
        public int compareTo(SlotToken o) {
            if (this == o) {
                return 0;
            }
            int lim = Math.min(this.totalLength, o.totalLength);
            for (int i = 0; i < lim; i++) {
                char c1 = this.charAtVirtual(i);
                char c2 = o.charAtVirtual(i);
                if (c1 != c2) {
                    return c1 - c2;
                }
            }
            return Integer.compare(this.totalLength, o.totalLength);
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj || (obj instanceof SlotToken other && compareTo(other) == 0);
        }

        @Override
        public int hashCode() {
            return Objects.hash(prefix, singleCand, multiCands, suffix);
        }
    }

    /**
     * Thread-safe L2 cache shared across parallel normalization chunks and passes so large tag
     * candidate lists are sorted and UTF-8 encoded once per normalization instead of per chunk.
     */
    public static final class SharedCache {
        private final ConcurrentHashMap<BatchCache.CandListKey, SortedCandBytes> byContent = new ConcurrentHashMap<>(512);
        private final ConcurrentHashMap<Namespace, String> nsStrings = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<TagKey<?>, String> tagStrings = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<String, String> lineageIntern = new ConcurrentHashMap<>(1024);

        String namespaceString(Namespace ns) {
            return nsStrings.computeIfAbsent(ns, Namespace::toString);
        }

        String tagString(TagKey<?> tag) {
            return tagStrings.computeIfAbsent(tag, PlanningTagKeys::canonicalString);
        }

        String internLineage(String lineage) {
            String existing = lineageIntern.putIfAbsent(lineage, lineage);
            return existing != null ? existing : lineage;
        }

        SortedCandBytes getOrComputeCandidates(List<ComponentStackKey> cands) {
            BatchCache.CandListKey contentKey = new BatchCache.CandListKey(cands);
            SortedCandBytes cached = byContent.get(contentKey);
            if (cached != null) {
                return cached;
            }
            SortedCandBytes computed = computeCandBytes(cands);
            SortedCandBytes prev = byContent.putIfAbsent(contentKey, computed);
            return prev != null ? prev : computed;
        }
    }

    /**
     * Single-threaded L1 cache (optionally backed by a thread-safe {@link SharedCache}) eliminating
     * redundant candidate-list sorting, string joining, namespace stringification, and lineage allocation.
     */
    public static final class BatchCache {
        final byte[] scratch = new byte[256];
        private final @Nullable SharedCache shared;
        private final IdentityHashMap<List<ComponentStackKey>, SortedCandBytes> byIdentity = new IdentityHashMap<>(512);
        private final @Nullable Map<CandListKey, SortedCandBytes> byContent;
        private final Map<Namespace, String> nsStrings = new HashMap<>(128);
        private final Map<TagKey<?>, String> tagStrings = new HashMap<>(128);
        private final Map<String, String> lineageIntern = new HashMap<>(256);

        public BatchCache() {
            this(null);
        }

        public BatchCache(@Nullable SharedCache shared) {
            this.shared = shared;
            this.byContent = shared == null ? new HashMap<>(1024) : null;
        }

        String namespaceString(Namespace ns) {
            String cached = nsStrings.get(ns);
            if (cached != null) {
                return cached;
            }
            String val = shared != null ? shared.namespaceString(ns) : ns.toString();
            nsStrings.put(ns, val);
            return val;
        }

        String tagString(TagKey<?> tag) {
            String cached = tagStrings.get(tag);
            if (cached != null) {
                return cached;
            }
            String val = shared != null ? shared.tagString(tag) : PlanningTagKeys.canonicalString(tag);
            tagStrings.put(tag, val);
            return val;
        }

        String internLineage(String lineage) {
            String existing = lineageIntern.get(lineage);
            if (existing != null) {
                return existing;
            }
            String canonical = shared != null ? shared.internLineage(lineage) : lineage;
            lineageIntern.put(canonical, canonical);
            return canonical;
        }

        SortedCandBytes getOrComputeCandidates(List<ComponentStackKey> cands) {
            SortedCandBytes cached = byIdentity.get(cands);
            if (cached != null) {
                return cached;
            }
            if (shared != null) {
                cached = shared.getOrComputeCandidates(cands);
            } else {
                CandListKey contentKey = new CandListKey(cands);
                Map<CandListKey, SortedCandBytes> local = Objects.requireNonNull(byContent);
                cached = local.get(contentKey);
                if (cached == null) {
                    cached = computeCandBytes(cands);
                    local.put(contentKey, cached);
                }
            }
            byIdentity.put(cands, cached);
            return cached;
        }

        private static final class CandListKey {
            private final List<ComponentStackKey> list;
            private final int hash;

            CandListKey(List<ComponentStackKey> list) {
                this.list = list;
                int h = list.size();
                int sz = list.size();
                for (int i = 0; i < sz; i++) {
                    h = 31 * h + list.get(i).hashCode();
                }
                this.hash = h;
            }

            @Override
            public int hashCode() {
                return hash;
            }

            @Override
            public boolean equals(Object obj) {
                if (this == obj) {
                    return true;
                }
                if (!(obj instanceof CandListKey other) || this.hash != other.hash) {
                    return false;
                }
                List<ComponentStackKey> a = this.list;
                List<ComponentStackKey> b = other.list;
                int sz = a.size();
                if (sz != b.size()) {
                    return false;
                }
                for (int i = 0; i < sz; i++) {
                    if (!a.get(i).equals(b.get(i))) {
                        return false;
                    }
                }
                return true;
            }
        }
    }
}
