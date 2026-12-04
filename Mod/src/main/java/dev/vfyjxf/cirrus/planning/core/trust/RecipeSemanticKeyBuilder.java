package dev.vfyjxf.cirrus.planning.core.trust;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeSemanticKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.graph.IndexedRecipeGraph;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.DigestException;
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
    private static final char[] hexDigits = "0123456789abcdef".toCharArray();

    private static final int commonPrefixLimit = 64;
    private static final String[][][] commonBuildPrefixes;
    private static final String[][] commonIoPrefixes;

    static {
        SlotMatchMode[] modes = SlotMatchMode.values();
        commonBuildPrefixes = new String[2][modes.length][commonPrefixLimit + 1];
        for (int cat = 0; cat < 2; cat++) {
            String head = cat == 1 ? "CAT:" : "IN:";
            for (SlotMatchMode m : modes) {
                int mi = m.ordinal();
                String tail = ":" + m.name() + ":-:";
                for (int amt = 0; amt <= commonPrefixLimit; amt++) {
                    commonBuildPrefixes[cat][mi][amt] = head + amt + tail;
                }
            }
        }
        commonIoPrefixes = new String[2][commonPrefixLimit + 1];
        for (int cat = 0; cat < 2; cat++) {
            String head = cat == 1 ? "C:" : "I:";
            for (int amt = 0; amt <= commonPrefixLimit; amt++) {
                commonIoPrefixes[cat][amt] = head + amt + ":";
            }
        }
    }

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
            firstMach = c != null ? c.machineKey(rawMachines.get(0)) : rawMachines.get(0).canonicalKey();
            dw.writeString(firstMach);
        } else if (machCount > 1) {
            String[] machines = new String[machCount];
            for (int i = 0; i < machCount; i++) {
                machines[i] = c != null ? c.machineKey(rawMachines.get(i)) : rawMachines.get(i).canonicalKey();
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

        String hex = dw.digestHex();
        String lineage = c != null
                ? c.lineageString(sysStr, inCount, outCount, firstMach)
                : (sysStr + "|inCount=" + inCount + "|outCount=" + outCount + "|mach=" + firstMach);
        return RecipeSemanticKey.ofDigest(record.systemId(), hex, lineage);
    }

    /**
     * Computes the lightweight sibling-anchor lineage group string without running SHA-256
     * over candidate lists.
     */
    public static String lineageGroup(RawRecipeRecord record, @Nullable BatchCache cache) {
        Objects.requireNonNull(record, "record");
        if (record.semanticKey().isPresent()) {
            return record.semanticKey().get().lineageGroup();
        }
        BatchCache c = cache;
        String sysStr = c != null ? c.namespaceString(record.systemId()) : record.systemId().toString();
        List<MachineEntry> rawMachines = record.machines();
        int machCount = rawMachines.size();
        String firstMach = "none";
        if (machCount == 1) {
            firstMach = c != null ? c.machineKey(rawMachines.get(0)) : rawMachines.get(0).canonicalKey();
        } else if (machCount > 1) {
            firstMach = c != null ? c.machineKey(rawMachines.get(0)) : rawMachines.get(0).canonicalKey();
            for (int i = 1; i < machCount; i++) {
                String mk = c != null ? c.machineKey(rawMachines.get(i)) : rawMachines.get(i).canonicalKey();
                if (mk.compareTo(firstMach) < 0) {
                    firstMach = mk;
                }
            }
        }
        int inCount = record.inputs().size();
        int outCount = record.outputs().size();
        return c != null
                ? c.lineageString(sysStr, inCount, outCount, firstMach)
                : (sysStr + "|inCount=" + inCount + "|outCount=" + outCount + "|mach=" + firstMach);
    }

    /**
     * Lazily computes a deterministic SHA-256 {@link RecipeSemanticKey} on demand from a
     * compiled recipe in {@link IndexedRecipeGraph}.
     */
    public static RecipeSemanticKey buildFromCompiled(IndexedRecipeGraph graph, int r) {
        Objects.requireNonNull(graph, "graph");
        DigestWriter dw = new DigestWriter();
        dw.reset(RecipeSemanticKey.threadLocalSha256());

        Namespace systemId = graph.recipeKeyOf(r).systemId();
        String sysStr = systemId.toString();
        dw.writeBytes(bytesSysPrefix);
        dw.writeString(sysStr);

        List<MachineEntry> rawMachines = graph.compatMachinesOf(r);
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

        dw.writeBytes(bytesOpaque0);

        int inS = graph.inStart(r);
        int inE = graph.inEnd(r);
        int catS = graph.catStart(r);
        int catE = graph.catEnd(r);
        int inCount = (inE - inS) + (catE - catS);
        if (inCount == 1) {
            if (inE > inS) {
                updateBuildSlotParts(
                    dw,
                    false,
                    graph.inAmount(inS),
                    graph.inMatchMode(inS),
                    graph.inTag(inS),
                    graph.candidateTable().viewOf(graph.inCandList(inS)),
                    graph.inPredicate(inS),
                    null
                );
            } else {
                updateBuildSlotParts(
                    dw,
                    true,
                    0L,
                    SlotMatchMode.identity,
                    null,
                    graph.candidateTable().viewOf(graph.catCandList(catS)),
                    graph.catPredicate(catS),
                    null
                );
            }
        } else if (inCount > 1) {
            SlotToken[] tokens = new SlotToken[inCount];
            int p = 0;
            for (int i = inS; i < inE; i++) {
                tokens[p++] = buildSlotTokenParts(
                    false,
                    graph.inAmount(i),
                    graph.inMatchMode(i),
                    graph.inTag(i),
                    graph.candidateTable().viewOf(graph.inCandList(i)),
                    graph.inPredicate(i),
                    null
                );
            }
            for (int i = catS; i < catE; i++) {
                tokens[p++] = buildSlotTokenParts(
                    true,
                    0L,
                    SlotMatchMode.identity,
                    null,
                    graph.candidateTable().viewOf(graph.catCandList(i)),
                    graph.catPredicate(i),
                    null
                );
            }
            Arrays.sort(tokens);
            for (int i = 0; i < inCount; i++) {
                if (i > 0) dw.writeByte((byte) ';');
                tokens[i].writeTo(dw);
            }
        }

        dw.writeBytes(bytesOutBracket);
        int outS = graph.outStart(r);
        int outE = graph.outEnd(r);
        int outCount = outE - outS;
        if (outCount == 1) {
            dw.writeBytes(bytesOutPrefix);
            dw.writeLong(graph.outAmount(outS));
            dw.writeByte((byte) ':');
            dw.writeString(graph.resourceDict().keyOf(graph.outRes(outS)).canonicalKey());
        } else if (outCount > 1) {
            String[] outputTokens = new String[outCount];
            for (int i = 0; i < outCount; i++) {
                int oi = outS + i;
                outputTokens[i] = "OUT:" + graph.outAmount(oi) + ":" + graph.resourceDict().keyOf(graph.outRes(oi)).canonicalKey();
            }
            Arrays.sort(outputTokens);
            for (int i = 0; i < outCount; i++) {
                if (i > 0) dw.writeByte((byte) ';');
                dw.writeString(outputTokens[i]);
            }
        }
        dw.writeByte((byte) ']');

        String hex = dw.digestHex();
        String lineage = sysStr + "|inCount=" + inCount + "|outCount=" + outCount + "|mach=" + firstMach;
        return RecipeSemanticKey.ofDigest(systemId, hex, lineage);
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
            IoSlotToken[] tokens = new IoSlotToken[inCount];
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
        return dw.digestHex();
    }

    private static void updateBuildInputSlot(
        DigestWriter dw,
        RawIngredientSlot in,
        @Nullable BatchCache cache
    ) {
        updateBuildSlotParts(
            dw,
            in.catalyst(),
            in.amount(),
            in.matchMode(),
            in.tagKey().orElse(null),
            in.candidates(),
            in.predicate().orElse(null),
            cache
        );
    }

    private static void updateBuildSlotParts(
        DigestWriter dw,
        boolean catalyst,
        long amount,
        SlotMatchMode matchMode,
        @Nullable TagKey<?> tagKey,
        List<ComponentStackKey> candidates,
        @Nullable SlotResourcePredicate predicate,
        @Nullable BatchCache cache
    ) {
        dw.writeBytes(catalyst ? bytesCatPrefix : bytesInPrefix);
        dw.writeLong(amount);
        dw.writeByte((byte) ':');
        dw.writeString(matchMode.name());
        dw.writeByte((byte) ':');
        dw.writeString(tagTokenOf(tagKey, cache));
        dw.writeByte((byte) ':');
        writeCandidates(dw, candidates, cache);
        if (predicate != null) {
            dw.writeBytes(bytesPredPrefix);
            dw.writeString(predicate.semanticSignature());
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
        writeIoCandidates(dw, in.candidates(), cache);
        if (in.predicate().isPresent()) {
            dw.writeBytes(bytesShortPredPrefix);
            dw.writeString(in.predicate().get().semanticSignature());
        }
    }

    private static SlotToken buildSlotToken(RawIngredientSlot in, @Nullable BatchCache cache) {
        return buildSlotTokenParts(
            in.catalyst(),
            in.amount(),
            in.matchMode(),
            in.tagKey().orElse(null),
            in.candidates(),
            in.predicate().orElse(null),
            cache
        );
    }

    private static SlotToken buildSlotTokenParts(
        boolean catalyst,
        long amt,
        SlotMatchMode matchMode,
        @Nullable TagKey<?> tagKey,
        List<ComponentStackKey> cands,
        @Nullable SlotResourcePredicate predicate,
        @Nullable BatchCache cache
    ) {
        String prefix;
        if (tagKey == null && amt >= 0L && amt <= commonPrefixLimit) {
            prefix = commonBuildPrefixes[catalyst ? 1 : 0][matchMode.ordinal()][(int) amt];
        } else {
            prefix = (catalyst ? "CAT:" : "IN:")
                    + amt
                    + ":" + matchMode.name()
                    + ":" + tagTokenOf(tagKey, cache)
                    + ":";
        }
        String suffix = predicate != null ? "|pred=" + predicate.semanticSignature() : "";
        int csz = cands.size();
        if (csz == 0) {
            return new SlotToken(prefix, "", null, suffix);
        }
        if (csz == 1) {
            return new SlotToken(prefix, cands.get(0).canonicalKey(), null, suffix);
        }
        return new SlotToken(prefix, null, resolveCandBytes(cands, cache), suffix);
    }

    private static IoSlotToken ioSlotToken(RawIngredientSlot in, @Nullable BatchCache cache) {
        long amt = in.amount();
        String prefix = (amt >= 0L && amt <= commonPrefixLimit)
                ? commonIoPrefixes[in.catalyst() ? 1 : 0][(int) amt]
                : ((in.catalyst() ? "C:" : "I:") + amt + ":");
        String suffix = in.predicate().isPresent() ? "|p=" + in.predicate().get().semanticSignature() : "";
        List<ComponentStackKey> cands = in.candidates();
        int csz = cands.size();
        if (csz == 0) {
            return new IoSlotToken(prefix, "", null, suffix);
        }
        if (csz == 1) {
            return new IoSlotToken(prefix, cands.get(0).canonicalKey(), null, suffix);
        }
        return new IoSlotToken(prefix, null, resolveCandBytes(cands, cache).sha256Digest(), suffix);
    }

    private static String tagTokenOf(@Nullable TagKey<?> tk, @Nullable BatchCache cache) {
        if (tk == null) {
            return "-";
        }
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

    private static void writeIoCandidates(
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
        dw.writeByte((byte) '#');
        dw.writeBytes(resolveCandBytes(cands, cache).sha256Digest());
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
        if (sz == 2) {
            String k0 = cands.get(0).canonicalKey();
            String k1 = cands.get(1).canonicalKey();
            if (k0.compareTo(k1) > 0) {
                String tmp = k0;
                k0 = k1;
                k1 = tmp;
            }
            int l0 = k0.length();
            int l1 = k1.length();
            byte[] out = new byte[l0 + 1 + l1];
            boolean ascii = true;
            for (int j = 0; j < l0; j++) {
                char ch = k0.charAt(j);
                if (ch >= 0x80) {
                    ascii = false;
                    break;
                }
                out[j] = (byte) ch;
            }
            if (ascii) {
                out[l0] = (byte) ',';
                int base = l0 + 1;
                for (int j = 0; j < l1; j++) {
                    char ch = k1.charAt(j);
                    if (ch >= 0x80) {
                        ascii = false;
                        break;
                    }
                    out[base + j] = (byte) ch;
                }
                if (ascii) {
                    return new SortedCandBytes(out, true, null);
                }
            }
            String joined = k0 + "," + k1;
            return new SortedCandBytes(joined.getBytes(StandardCharsets.UTF_8), false, joined);
        }
        String[] keys = new String[sz];
        int totalChars = sz - 1;
        boolean sorted = true;
        String prev = null;
        for (int i = 0; i < sz; i++) {
            String k = cands.get(i).canonicalKey();
            keys[i] = k;
            totalChars += k.length();
            if (sorted && prev != null && prev.compareTo(k) > 0) {
                sorted = false;
            }
            prev = k;
        }
        if (!sorted) {
            Arrays.sort(keys);
        }
        byte[] out = new byte[totalChars];
        int pos = 0;
        for (int i = 0; i < sz; i++) {
            if (i > 0) {
                out[pos++] = (byte) ',';
            }
            String k = keys[i];
            int len = k.length();
            for (int j = 0; j < len; j++) {
                char ch = k.charAt(j);
                if (ch >= 0x80) {
                    String joined = String.join(",", keys);
                    return new SortedCandBytes(joined.getBytes(StandardCharsets.UTF_8), false, joined);
                }
                out[pos++] = (byte) ch;
            }
        }
        return new SortedCandBytes(out, true, null);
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
        private final byte[] digestBuf = new byte[32];
        private final char[] hexChars = new char[64];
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

        String digestHex() {
            flush();
            MessageDigest d = Objects.requireNonNull(md);
            try {
                d.digest(digestBuf, 0, 32);
            } catch (DigestException e) {
                return RecipeSemanticKey.toHex(d.digest());
            }
            for (int i = 0; i < 32; i++) {
                int v = digestBuf[i] & 0xFF;
                hexChars[i << 1] = hexDigits[v >>> 4];
                hexChars[(i << 1) | 1] = hexDigits[v & 0x0F];
            }
            return new String(hexChars);
        }
    }

    private static final class SortedCandBytes {
        final byte[] utf8;
        final boolean asciiOnly;
        final @Nullable String fallbackStr;
        private volatile byte @Nullable [] sha256;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        SortedCandBytes(byte[] utf8, boolean asciiOnly, @Nullable String fallbackStr) {
            this.utf8 = utf8;
            this.asciiOnly = asciiOnly;
            this.fallbackStr = fallbackStr;
        }

        int charLength() {
            return asciiOnly ? utf8.length : Objects.requireNonNull(fallbackStr).length();
        }

        char charAt(int idx) {
            return asciiOnly ? (char) (utf8[idx] & 0xFF) : Objects.requireNonNull(fallbackStr).charAt(idx);
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        byte[] sha256Digest() {
            byte[] cached = sha256;
            if (cached != null) {
                return cached;
            }
            MessageDigest md = RecipeSemanticKey.threadLocalSha256();
            md.update(utf8, 0, utf8.length);
            byte[] digest = md.digest();
            sha256 = digest;
            return digest;
        }
    }

    private static final class IoSlotToken implements Comparable<IoSlotToken> {
        private final String prefix;
        private final @Nullable String singleCand;
        private final byte @Nullable [] multiDigest;
        private final String suffix;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly")
        IoSlotToken(
            String prefix,
            @Nullable String singleCand,
            byte @Nullable [] multiDigest,
            String suffix
        ) {
            this.prefix = prefix;
            this.singleCand = singleCand;
            this.multiDigest = multiDigest;
            this.suffix = suffix;
        }

        void writeTo(DigestWriter dw) {
            dw.writeString(prefix);
            if (singleCand != null) {
                dw.writeString(singleCand);
            } else if (multiDigest != null) {
                dw.writeByte((byte) '#');
                dw.writeBytes(multiDigest);
            }
            if (!suffix.isEmpty()) {
                dw.writeString(suffix);
            }
        }

        @Override
        public int compareTo(IoSlotToken o) {
            if (this == o) {
                return 0;
            }
            int c = this.prefix.compareTo(o.prefix);
            if (c != 0) {
                return c;
            }
            int k1 = this.multiDigest != null ? 1 : 0;
            int k2 = o.multiDigest != null ? 1 : 0;
            if (k1 != k2) {
                return k1 - k2;
            }
            if (this.multiDigest != null) {
                c = Arrays.compareUnsigned(this.multiDigest, Objects.requireNonNull(o.multiDigest));
            } else {
                c = Objects.requireNonNull(this.singleCand).compareTo(Objects.requireNonNull(o.singleCand));
            }
            if (c != 0) {
                return c;
            }
            return this.suffix.compareTo(o.suffix);
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj || (obj instanceof IoSlotToken other && compareTo(other) == 0);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(prefix, singleCand, suffix);
            return 31 * h + Arrays.hashCode(multiDigest);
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
    private record LineageKey(String sysStr, int inCount, int outCount, String firstMach) {}

    public static final class SharedCache {
        private final ConcurrentHashMap<BatchCache.CandListKey, SortedCandBytes> byContent = new ConcurrentHashMap<>(1024);
        private final ConcurrentHashMap<Namespace, String> nsStrings = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<TagKey<?>, String> tagStrings = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<MachineEntry, String> machineKeys = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<LineageKey, String> lineageByKey = new ConcurrentHashMap<>(1024);

        String namespaceString(Namespace ns) {
            return nsStrings.computeIfAbsent(ns, Namespace::toString);
        }

        String tagString(TagKey<?> tag) {
            return tagStrings.computeIfAbsent(tag, PlanningTagKeys::canonicalString);
        }

        String machineKey(MachineEntry entry) {
            String cached = machineKeys.get(entry);
            if (cached != null) {
                return cached;
            }
            return machineKeys.computeIfAbsent(entry, MachineEntry::canonicalKey);
        }

        String lineageString(LineageKey key) {
            String cached = lineageByKey.get(key);
            if (cached != null) {
                return cached;
            }
            return lineageByKey.computeIfAbsent(
                key,
                k -> k.sysStr + "|inCount=" + k.inCount + "|outCount=" + k.outCount + "|mach=" + k.firstMach
            );
        }

        SortedCandBytes getOrComputeCandidates(List<ComponentStackKey> cands) {
            BatchCache.CandListKey contentKey = new BatchCache.CandListKey(cands);
            SortedCandBytes cached = byContent.get(contentKey);
            if (cached != null) {
                return cached;
            }
            return byContent.computeIfAbsent(contentKey, ignored -> computeCandBytes(cands));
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
        private final IdentityHashMap<MachineEntry, String> machineKeysById = new IdentityHashMap<>(128);
        private final Map<LineageKey, String> lineageByKey = new HashMap<>(256);

        public BatchCache() {
            this(null);
        }

        public BatchCache(@Nullable SharedCache shared) {
            this.shared = shared;
            this.byContent = shared == null ? new HashMap<>(1024) : null;
        }

        String machineKey(MachineEntry entry) {
            String cached = machineKeysById.get(entry);
            if (cached != null) {
                return cached;
            }
            String val = shared != null ? shared.machineKey(entry) : entry.canonicalKey();
            machineKeysById.put(entry, val);
            return val;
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

        String lineageString(String sysStr, int inCount, int outCount, String firstMach) {
            LineageKey key = new LineageKey(sysStr, inCount, outCount, firstMach);
            String existing = lineageByKey.get(key);
            if (existing != null) {
                return existing;
            }
            String canonical = shared != null
                    ? shared.lineageString(key)
                    : (sysStr + "|inCount=" + inCount + "|outCount=" + outCount + "|mach=" + firstMach);
            lineageByKey.put(key, canonical);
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
                int sz = list.size();
                int h = sz;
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
                if (a == b) {
                    return true;
                }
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
