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
 * <p>Streams UTF-8 bytes through a reusable 4 KB digest buffer into a thread-local SHA-256
 * digest and caches sorted candidate-list encodings across recipes to avoid multi-gigabyte
 * string allocations and redundant per-token MessageDigest JNI/intrinsic calls.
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
    private static final byte[] bytesCatPrefix = "CAT:".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesInPrefix = "IN:".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesPredPrefix = "|pred=".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesShortCatPrefix = "C:".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesShortInPrefix = "I:".getBytes(StandardCharsets.UTF_8);
    private static final byte[] bytesShortPredPrefix = "|p=".getBytes(StandardCharsets.UTF_8);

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
        DigestWriter dw = c != null ? c.digestWriter : new DigestWriter();
        dw.reset(RecipeSemanticKey.threadLocalSha256());

        String sysStr = c != null ? c.namespaceString(record.systemId()) : record.systemId().toString();
        dw.writeBytes(bytesSysPrefix);
        dw.writeString(sysStr);

        List<MachineEntry> rawMachines = record.machines();
        int machCount = rawMachines.size();
        String firstMach = "none";
        dw.writeBytes(bytesMachPrefix);
        if (machCount == 1) {
            firstMach = rawMachines.get(0).canonicalKey();
            dw.writeString(firstMach);
        } else if (machCount > 1) {
            String[] machines = new String[machCount];
            for (int i = 0; i < machCount; i++) {
                machines[i] = rawMachines.get(i).canonicalKey();
            }
            Arrays.sort(machines);
            firstMach = machines[0];
            for (int i = 0; i < machCount; i++) {
                if (i > 0) dw.writeByte((byte) ',');
                dw.writeString(machines[i]);
            }
        }

        dw.writeBytes(record.hasOpaqueConstraint() ? bytesOpaque1 : bytesOpaque0);

        List<RawIngredientSlot> rawInputs = record.inputs();
        int inCount = rawInputs.size();
        if (inCount == 1) {
            updateBuildInputSlot(dw, rawInputs.get(0), c);
        } else if (inCount > 1) {
            if (!commutativeInputSlots) {
                for (int i = 0; i < inCount; i++) {
                    if (i > 0) dw.writeByte((byte) ';');
                    updateBuildInputSlot(dw, rawInputs.get(i), c);
                }
            } else {
                SlotToken[] tokens = new SlotToken[inCount];
                for (int i = 0; i < inCount; i++) {
                    tokens[i] = buildSlotToken(rawInputs.get(i), c);
                }
                Arrays.sort(tokens);
                for (int i = 0; i < inCount; i++) {
                    if (i > 0) dw.writeByte((byte) ';');
                    tokens[i].writeTo(dw);
                }
            }
        }

        dw.writeBytes(bytesOutBracket);
        List<RawOutputSlot> rawOutputs = record.outputs();
        int outCount = rawOutputs.size();
        if (outCount == 1) {
            RawOutputSlot out = rawOutputs.get(0);
            dw.writeBytes(bytesOutPrefix);
            dw.writeLong(out.amount());
            dw.writeByte((byte) ':');
            dw.writeString(out.resource().canonicalKey());
        } else if (outCount > 1) {
            String[] outputTokens = new String[outCount];
            for (int i = 0; i < outCount; i++) {
                RawOutputSlot out = rawOutputs.get(i);
                outputTokens[i] = "OUT:" + out.amount() + ":" + out.resource().canonicalKey();
            }
            Arrays.sort(outputTokens);
            for (int i = 0; i < outCount; i++) {
                if (i > 0) dw.writeByte((byte) ';');
                dw.writeString(outputTokens[i]);
            }
        }
        dw.writeByte((byte) ']');

        String hex = RecipeSemanticKey.toHex(dw.digest());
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
        DigestWriter dw = c != null ? c.digestWriter : new DigestWriter();
        dw.reset(RecipeSemanticKey.threadLocalSha256());

        dw.writeBytes(bytesIoStart);
        List<RawIngredientSlot> rawInputs = record.inputs();
        int inCount = rawInputs.size();
        if (inCount == 1) {
            updateIoInputSlot(dw, rawInputs.get(0), c);
        } else if (inCount > 1) {
            SlotToken[] tokens = new SlotToken[inCount];
            for (int i = 0; i < inCount; i++) {
                tokens[i] = ioSlotToken(rawInputs.get(i), c);
            }
            Arrays.sort(tokens);
            for (int i = 0; i < inCount; i++) {
                if (i > 0) dw.writeByte((byte) ';');
                tokens[i].writeTo(dw);
            }
        }

        dw.writeBytes(bytesIoMid);
        List<RawOutputSlot> rawOutputs = record.outputs();
        int outCount = rawOutputs.size();
        if (outCount == 1) {
            RawOutputSlot out = rawOutputs.get(0);
            dw.writeBytes(bytesShortOutPrefix);
            dw.writeLong(out.amount());
            dw.writeByte((byte) ':');
            dw.writeString(out.resource().canonicalKey());
        } else if (outCount > 1) {
            String[] outs = new String[outCount];
            for (int i = 0; i < outCount; i++) {
                RawOutputSlot out = rawOutputs.get(i);
                outs[i] = "O:" + out.amount() + ":" + out.resource().canonicalKey();
            }
            Arrays.sort(outs);
            for (int i = 0; i < outCount; i++) {
                if (i > 0) dw.writeByte((byte) ';');
                dw.writeString(outs[i]);
            }
        }
        dw.writeByte((byte) ']');
        return RecipeSemanticKey.toHex(dw.digest());
    }

    private static void updateBuildInputSlot(
        DigestWriter dw,
        RawIngredientSlot in,
        @Nullable BatchCache cache
    ) {
        dw.writeBytes(in.catalyst() ? bytesCatPrefix : bytesInPrefix);
        dw.writeLong(in.amount());
        dw.writeByte((byte) ':');
        dw.writeString(in.matchMode().name());
        dw.writeByte((byte) ':');
        dw.writeString(tagTokenOf(in, cache));
        dw.writeByte((byte) ':');
        writeCandidates(dw, in.candidates(), cache);
        if (in.predicate().isPresent()) {
            dw.writeBytes(bytesPredPrefix);
            dw.writeString(in.predicate().get().semanticSignature());
        }
    }

    private static void updateIoInputSlot(
        DigestWriter dw,
        RawIngredientSlot in,
        @Nullable BatchCache cache
    ) {
        dw.writeBytes(in.catalyst() ? bytesShortCatPrefix : bytesShortInPrefix);
        dw.writeLong(in.amount());
        dw.writeByte((byte) ':');
        writeCandidates(dw, in.candidates(), cache);
        if (in.predicate().isPresent()) {
            dw.writeBytes(bytesShortPredPrefix);
            dw.writeString(in.predicate().get().semanticSignature());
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
        DigestWriter dw,
        List<ComponentStackKey> cands,
        @Nullable BatchCache cache
    ) {
        int sz = cands.size();
        if (sz == 0) {
            return;
        }
        if (sz == 1) {
            dw.writeString(cands.get(0).canonicalKey());
            return;
        }
        SortedCandBytes scb = resolveCandBytes(cands, cache);
        dw.writeBytes(scb.utf8);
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

    /**
     * Reusable 4 KB buffered writer over {@link MessageDigest} that batches small ASCII tokens
     * and avoids per-character/per-token digest update overhead while emitting the exact same
     * byte stream.
     */
    private static final class DigestWriter {
        private static final int capacity = 4096;
        private final byte[] buf = new byte[capacity];
        private final byte[] numBuf = new byte[24];
        private @Nullable MessageDigest md;
        private int pos;

        void reset(MessageDigest digest) {
            this.md = digest;
            this.pos = 0;
        }

        private void flush() {
            if (pos > 0) {
                Objects.requireNonNull(md).update(buf, 0, pos);
                pos = 0;
            }
        }

        void writeByte(byte b) {
            if (pos == capacity) {
                flush();
            }
            buf[pos++] = b;
        }

        void writeBytes(byte[] data) {
            int len = data.length;
            if (len == 0) {
                return;
            }
            if (len <= capacity - pos) {
                System.arraycopy(data, 0, buf, pos, len);
                pos += len;
                return;
            }
            flush();
            if (len < capacity) {
                System.arraycopy(data, 0, buf, 0, len);
                pos = len;
            } else {
                Objects.requireNonNull(md).update(data, 0, len);
            }
        }

        void writeString(String s) {
            int len = s.length();
            if (len == 0) {
                return;
            }
            for (int i = 0; i < len; i++) {
                char ch = s.charAt(i);
                if (ch >= 0x80) {
                    flush();
                    byte[] utf8 = s.substring(i).getBytes(StandardCharsets.UTF_8);
                    Objects.requireNonNull(md).update(utf8, 0, utf8.length);
                    return;
                }
                if (pos == capacity) {
                    flush();
                }
                buf[pos++] = (byte) ch;
            }
        }

        void writeLong(long v) {
            if (v == 0L) {
                writeByte((byte) '0');
                return;
            }
            if (v == Long.MIN_VALUE) {
                writeString("-9223372036854775808");
                return;
            }
            int p = 24;
            boolean neg = v < 0L;
            long val = neg ? -v : v;
            while (val > 0L) {
                long q = val / 10L;
                numBuf[--p] = (byte) ('0' + (val - q * 10L));
                val = q;
            }
            if (neg) {
                numBuf[--p] = (byte) '-';
            }
            int len = 24 - p;
            if (len > capacity - pos) {
                flush();
            }
            System.arraycopy(numBuf, p, buf, pos, len);
            pos += len;
        }

        byte[] digest() {
            flush();
            return Objects.requireNonNull(md).digest();
        }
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

        void writeTo(DigestWriter dw) {
            dw.writeString(prefix);
            if (singleCand != null) {
                dw.writeString(singleCand);
            } else if (multiCands != null) {
                dw.writeBytes(multiCands.utf8);
            }
            if (!suffix.isEmpty()) {
                dw.writeString(suffix);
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
            int pLen1 = this.prefix.length();
            int pLen2 = o.prefix.length();
            int minPrefix = Math.min(pLen1, pLen2);
            for (int i = 0; i < minPrefix; i++) {
                char c1 = this.prefix.charAt(i);
                char c2 = o.prefix.charAt(i);
                if (c1 != c2) {
                    return c1 - c2;
                }
            }
            if (pLen1 == pLen2) {
                // Prefixes are identical; fast-path the middle candidate segment.
                if (this.multiCands != null && this.multiCands == o.multiCands) {
                    return this.suffix.compareTo(o.suffix);
                }
                if (this.suffix.isEmpty() && o.suffix.isEmpty()) {
                    if (this.singleCand != null && o.singleCand != null) {
                        return this.singleCand.compareTo(o.singleCand);
                    }
                    if (this.multiCands != null
                            && o.multiCands != null
                            && this.multiCands.asciiOnly
                            && o.multiCands.asciiOnly) {
                        return Arrays.compareUnsigned(this.multiCands.utf8, o.multiCands.utf8);
                    }
                }
            }
            int lim = Math.min(this.totalLength, o.totalLength);
            for (int i = minPrefix; i < lim; i++) {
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
        final DigestWriter digestWriter = new DigestWriter();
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
