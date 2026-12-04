package dev.vfyjxf.cirrus.api.recipe.database.search;

import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.search.SearchContentValue;
import dev.vfyjxf.cirrus.api.search.SearchDocument;
import dev.vfyjxf.cirrus.api.search.SearchField;
import dev.vfyjxf.cirrus.api.search.SearchFieldSet;
import dev.vfyjxf.cirrus.api.search.SearchTexts;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class RecipeDatabaseSearchDocument {
    private static final String[] emptyStrings = new String[0];
    private static final ContentTerm[] emptyContent = new ContentTerm[0];
    private static final double[] emptyNumbers = new double[0];
    private static final byte[] emptyIds = new byte[0];
    private static final int[] emptyNormalizedIds = new int[0];
    // Lock-free flat tables for canonical length-1/2 textSourceFieldIds (field ids are dense 0..26).
    private static final int sourceIdCacheLimit = 64;
    private static final byte[][] singleSourceIds = new byte[sourceIdCacheLimit][];
    private static final byte[][] pairedSourceIds = new byte[sourceIdCacheLimit * sourceIdCacheLimit][];

    private final String[][] rawText;
    // normalized text as ids into the document's dictionary; the shared
    // catalog dictionary collapses equal normalized strings across all
    // documents onto one canonical instance
    private final int[][] normalizedTextIds;
    private final NormalizedTextDictionary normalizedDictionary;
    // per-field entry ordinals of the scoring source fields, parallel to the
    // raw/normalized channels; a null slot means the field has no entries.
    // Stored as bytes instead of SearchField references: the ~354k tiny enum
    // arrays dominated retained memory. CirrusSearchFields.set is process-wide
    // and its ids are dense, so readers decode via SET.field(id).
    private final byte[][] textSourceFieldIds;
    private final ContentTerm[][] contentTerms;
    private final double[][] numbers;
    private final byte[] present;
    private final SearchFieldSet fieldSet;

    private RecipeDatabaseSearchDocument(
        SearchFieldSet fieldSet,
        String[][] rawText,
        int[][] normalizedTextIds,
        NormalizedTextDictionary normalizedDictionary,
        byte[][] textSourceFieldIds,
        ContentTerm[][] contentTerms,
        double[][] numbers,
        byte[] present
    ) {
        this.fieldSet = fieldSet;
        this.rawText = rawText;
        this.normalizedTextIds = normalizedTextIds;
        this.normalizedDictionary = normalizedDictionary;
        this.textSourceFieldIds = textSourceFieldIds;
        this.contentTerms = contentTerms;
        this.numbers = numbers;
        this.present = present;
    }

    public static Builder builder() {
        return new Builder(new NormalizedTextDictionary());
    }

    /** Builds with a shared catalog-scope dictionary for cross-document interning. */
    public static Builder builder(NormalizedTextDictionary sharedDictionary) {
        return new Builder(Objects.requireNonNull(sharedDictionary, "sharedDictionary"));
    }

    /** The registry snapshot this document's arrays are indexed against. */
    public SearchFieldSet fieldSet() {
        return fieldSet;
    }

    public static RecipeDatabaseSearchDocument fromExisting(SearchDocument document) {
        Builder builder = builder();
        for (SearchField field : CirrusSearchFields.set.fields()) {
            for (var entry : document.textEntryArray(field)) {
                builder.textOnly(field, entry.value(), entry.field());
            }
            for (SearchContentValue entry : document.contentEntries(field)) {
                builder.searchableContent(field, entry.value(), entry.amount());
            }
            for (double number : document.numberValues(field)) {
                builder.number(field, number);
            }
        }
        return builder.build();
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray") // immutable snapshot shared with the search index
    public String[] rawText(SearchField field) {
        int id = field.id();
        return id < rawText.length && rawText[id] != null ? rawText[id] : emptyStrings;
    }

    /** Per-entry normalized-text ids into {@link #normalizedDictionary()}, parallel to {@link #rawText(SearchField)}. */
    @SuppressWarnings("PMD.MethodReturnsInternalArray") // immutable snapshot shared with the search index
    public int[] normalizedTextIds(SearchField field) {
        int id = field.id();
        return id < normalizedTextIds.length && normalizedTextIds[id] != null
                ? normalizedTextIds[id]
                : emptyNormalizedIds;
    }

    /** Dictionary backing {@link #normalizedTextIds(SearchField)}; sealed once indexed. */
    public NormalizedTextDictionary normalizedDictionary() {
        return normalizedDictionary;
    }

    /** Per-entry source-field ids, parallel to {@link #rawText(SearchField)}. Treat the result as read-only; instances may be shared. */
    @SuppressWarnings("PMD.MethodReturnsInternalArray") // immutable snapshot shared with the search index
    public byte[] textSourceFieldIds(SearchField field) {
        int id = field.id();
        return id < textSourceFieldIds.length && textSourceFieldIds[id] != null ? textSourceFieldIds[id] : emptyIds;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray") // immutable snapshot shared with the search index
    public ContentTerm[] contentTerms(SearchField field) {
        int id = field.id();
        return id < contentTerms.length && contentTerms[id] != null ? contentTerms[id] : emptyContent;
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray") // immutable snapshot shared with the search index
    public double[] numbers(SearchField field) {
        int id = field.id();
        return id < numbers.length && numbers[id] != null ? numbers[id] : emptyNumbers;
    }

    public boolean present(SearchField field) {
        int id = field.id();
        return id < present.length && present[id] != 0;
    }

    public record ContentTerm(String value, String normalizedValue, double amount, ContentKind kind) {}

    public enum ContentKind {
        itemName, itemId, fluidName, fluidId, tagId, otherName, otherId;

        private static final ContentKind[] valuesCache = values();

        public boolean idChannel() {
            return switch (this) {
                case itemId, fluidId, tagId, otherId -> true;
                default -> false;
            };
        }
    }

    public static final class Builder {
        private static final int normCacheSize = 512;
        private static final int normCacheMask = normCacheSize - 1;
        private static final ThreadLocal<BuilderScratch> scratchPool = new ThreadLocal<>();

        private final SearchFieldSet fieldSet = CirrusSearchFields.set;
        private final NormalizedTextDictionary dictionary;
        private @Nullable BuilderScratch scratch;
        private @Nullable RecipeDatabaseSearchDocument builtSnapshot;

        private Builder(NormalizedTextDictionary dictionary) {
            this.dictionary = dictionary;
            BuilderScratch pooled = scratchPool.get();
            if (pooled != null && pooled.fieldCount == fieldSet.size()) {
                scratchPool.set(null);
                pooled.rebind(dictionary);
                this.scratch = pooled;
            } else {
                this.scratch = new BuilderScratch(fieldSet.size(), dictionary);
            }
        }

        private BuilderScratch activeScratch() {
            BuilderScratch current = scratch;
            if (current == null) {
                current = new BuilderScratch(fieldSet.size(), dictionary);
                scratch = current;
                builtSnapshot = null;
            }
            return current;
        }

        public Builder text(SearchField field, String value) {
            textOnly(field, value, field);
            return this;
        }

        public Builder searchableText(SearchField field, String value) {
            if (value != null && !value.isBlank()) {
                BuilderScratch s = activeScratch();
                int normalizedId = s.internRaw(value);
                textOnlyInterned(s, field, value, field, normalizedId);
                if (field != CirrusSearchFields.text && field != CirrusSearchFields.contains) {
                    textOnlyInterned(s, CirrusSearchFields.text, value, field, normalizedId);
                }
            }
            return this;
        }

        public Builder searchableContent(SearchField field, String value, double amount) {
            return searchableContent(field, value, amount, ContentKind.otherName);
        }

        public Builder searchableContent(SearchField field, String value, double amount, ContentKind kind) {
            if (!validContent(field, value, amount)) {
                return this;
            }
            BuilderScratch s = activeScratch();
            int normalizedId = s.internRaw(value);
            searchableContentInterned(s, field, value, amount, kind, normalizedId);
            return this;
        }

        public Builder searchableContentAliases(
            SearchField field,
            Iterable<String> values,
            double amount,
            ContentKind kind
        ) {
            if (values == null) {
                return this;
            }
            BuilderScratch s = activeScratch();
            LinkedHashMap<String, String> uniqueAliases = new LinkedHashMap<>();
            for (String value : values) {
                if (validContent(field, value, amount)) {
                    uniqueAliases.putIfAbsent(normalize(value), value);
                }
            }
            for (Map.Entry<String, String> alias : uniqueAliases.entrySet()) {
                int normalizedId = dictionary.intern(alias.getKey());
                searchableContentInterned(s, field, alias.getValue(), amount, kind, normalizedId);
            }
            return this;
        }

        public Builder number(SearchField field, double value) {
            numberOnly(activeScratch(), field, value);
            return this;
        }

        private void searchableContentInterned(
            BuilderScratch s,
            SearchField field,
            String value,
            double amount,
            ContentKind kind,
            int normalizedId
        ) {
            mergeContent(s, field, value, amount, kind, normalizedId);
            textOnlyInterned(s, field, value, field, normalizedId);
            if (!kind.idChannel()) {
                textOnlyInterned(s, CirrusSearchFields.text, value, field, normalizedId);
            }
        }

        private Builder textOnly(SearchField field, String value, SearchField sourceField) {
            if (field == CirrusSearchFields.contains || value == null || value.isBlank()) {
                return this;
            }
            BuilderScratch s = activeScratch();
            int normalizedId = s.internRaw(value);
            return textOnlyInterned(s, field, value, sourceField, normalizedId);
        }

        private Builder textOnlyInterned(
            BuilderScratch s,
            SearchField field,
            String value,
            SearchField sourceField,
            int normalizedId
        ) {
            if (field == CirrusSearchFields.contains) {
                return this;
            }
            int index = field.id();
            IntList existing = s.normalizedTextIds[index];
            if (existing != null && existing.size > 0) {
                IntHashSet dedup = s.textDedupSets[index];
                if (dedup == null && existing.size > smallListDedupLimit) {
                    dedup = new IntHashSet(existing.size * 2);
                    for (int i = 0; i < existing.size; i++) {
                        dedup.add(existing.data[i]);
                    }
                    s.textDedupSets[index] = dedup;
                }
                if (dedup != null) {
                    if (!dedup.add(normalizedId)) {
                        return this;
                    }
                } else if (existing.contains(normalizedId)) {
                    return this;
                }
            } else if (existing == null) {
                existing = new IntList();
                s.normalizedTextIds[index] = existing;
            }
            existing.add(normalizedId);
            s.rawList(index).add(value);
            s.byteList(index).add((byte) sourceField.id());
            s.markTextTouched(index);
            return this;
        }

        private Builder numberOnly(BuilderScratch s, SearchField field, double value) {
            if (field != CirrusSearchFields.contains && field != CirrusSearchFields.text && Double.isFinite(value)) {
                int index = field.id();
                s.doubleList(index).add(value);
                s.markNumberTouched(index);
            }
            return this;
        }

        private void mergeContent(
            BuilderScratch s,
            SearchField field,
            String value,
            double amount,
            ContentKind kind,
            int normalizedId
        ) {
            int index = field.id();
            long packedKey = ((long) kind.ordinal() << 32) | (normalizedId & 0xFFFFFFFFL);
            s.contentList(index).merge(packedKey, value, amount);
            s.markContentTouched(index);
        }

        public RecipeDatabaseSearchDocument build() {
            BuilderScratch s = scratch;
            if (s == null) {
                if (builtSnapshot != null) {
                    return builtSnapshot;
                }
                s = activeScratch();
            }
            int fieldCount = fieldSet.size();
            flushMergedContent(s);

            String[][] raw = new String[fieldCount][];
            int[][] normalizedIds = new int[fieldCount][];
            byte[][] sourceIds = new byte[fieldCount][];
            ContentTerm[][] contentArrays = new ContentTerm[fieldCount][];
            double[][] numberArrays = new double[fieldCount][];
            byte[] present = new byte[fieldCount];

            long touched = s.touchedText | s.touchedContent | s.touchedNumbers;
            if (fieldCount <= 64) {
                long bits = touched;
                while (bits != 0L) {
                    int ordinal = Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1L;
                    populateField(s, ordinal, raw, normalizedIds, sourceIds, contentArrays, numberArrays, present);
                }
            } else {
                for (int ordinal = 0; ordinal < fieldCount; ordinal++) {
                    populateField(s, ordinal, raw, normalizedIds, sourceIds, contentArrays, numberArrays, present);
                }
            }

            RecipeDatabaseSearchDocument document = new RecipeDatabaseSearchDocument(
                fieldSet,
                raw,
                normalizedIds,
                dictionary,
                sourceIds,
                contentArrays,
                numberArrays,
                present
            );
            builtSnapshot = document;
            s.reset();
            scratch = null;
            if (scratchPool.get() == null) {
                scratchPool.set(s);
            }
            return document;
        }

        private void populateField(
            BuilderScratch s,
            int ordinal,
            String[][] raw,
            int[][] normalizedIds,
            byte[][] sourceIds,
            ContentTerm[][] contentArrays,
            double[][] numberArrays,
            byte[] present
        ) {
            String[] rawArr = stringArray(s.rawText[ordinal]);
            ContentTerm[] contentArr = contentArray(s.content[ordinal]);
            double[] numberArr = numberArray(s.numbers[ordinal]);
            if (rawArr.length > 0) {
                raw[ordinal] = rawArr;
                normalizedIds[ordinal] = normalizedIdArray(s.normalizedTextIds[ordinal]);
                sourceIds[ordinal] = sourceIdArray(s.textSourceFieldIds[ordinal]);
            }
            if (contentArr.length > 0) {
                contentArrays[ordinal] = contentArr;
            }
            if (numberArr.length > 0) {
                numberArrays[ordinal] = numberArr;
            }
            if (rawArr.length > 0 || contentArr.length > 0 || numberArr.length > 0) {
                present[ordinal] = 1;
            }
        }

        private void flushMergedContent(BuilderScratch s) {
            if (fieldSet.size() <= 64) {
                long bits = s.touchedContent;
                while (bits != 0L) {
                    int ordinal = Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1L;
                    ContentList fieldContent = s.content[ordinal];
                    if (fieldContent != null && fieldContent.size > 0) {
                        SearchField field = fieldSet.field(ordinal);
                        double[] amounts = fieldContent.amounts;
                        for (int i = 0, sz = fieldContent.size; i < sz; i++) {
                            numberOnly(s, field, amounts[i]);
                        }
                    }
                }
                return;
            }
            for (SearchField field : fieldSet.fields()) {
                ContentList fieldContent = s.content[field.id()];
                if (fieldContent == null || fieldContent.size == 0) {
                    continue;
                }
                double[] amounts = fieldContent.amounts;
                for (int i = 0, sz = fieldContent.size; i < sz; i++) {
                    numberOnly(s, field, amounts[i]);
                }
            }
        }

        private static boolean validContent(SearchField field, String value, double amount) {
            return field != CirrusSearchFields.contains
                    && field != CirrusSearchFields.text
                    && value != null
                    && !value.isBlank()
                    && Double.isFinite(amount);
        }

        private static String[] stringArray(@Nullable ArrayList<String> values) {
            return values == null || values.isEmpty() ? emptyStrings : values.toArray(new String[0]);
        }

        private static byte @Nullable [] sourceIdArray(@Nullable ByteList values) {
            if (values == null || values.size == 0) {
                return null;
            }
            int size = values.size;
            if (size == 1) {
                byte b0 = values.data[0];
                int idx = b0 & 0xFF;
                if (idx < sourceIdCacheLimit) {
                    byte[] cached = singleSourceIds[idx];
                    if (cached == null) {
                        cached = new byte[]{b0};
                        singleSourceIds[idx] = cached;
                    }
                    return cached;
                }
                return new byte[]{b0};
            }
            if (size == 2) {
                byte b0 = values.data[0];
                byte b1 = values.data[1];
                int i0 = b0 & 0xFF;
                int i1 = b1 & 0xFF;
                if (i0 < sourceIdCacheLimit && i1 < sourceIdCacheLimit) {
                    int pair = (i0 << 6) | i1;
                    byte[] cached = pairedSourceIds[pair];
                    if (cached == null) {
                        cached = new byte[]{b0, b1};
                        pairedSourceIds[pair] = cached;
                    }
                    return cached;
                }
                return new byte[]{b0, b1};
            }
            return Arrays.copyOf(values.data, size);
        }

        private static int @Nullable [] normalizedIdArray(@Nullable IntList values) {
            if (values == null || values.size == 0) {
                return null;
            }
            return Arrays.copyOf(values.data, values.size);
        }

        private ContentTerm[] contentArray(@Nullable ContentList list) {
            if (list == null || list.size == 0) {
                return emptyContent;
            }
            int sz = list.size;
            ContentTerm[] out = new ContentTerm[sz];
            long[] keys = list.keys;
            String[] values = list.values;
            double[] amounts = list.amounts;
            for (int i = 0; i < sz; i++) {
                long packed = keys[i];
                int normalizedId = (int) packed;
                ContentKind kind = ContentKind.valuesCache[(int) (packed >>> 32)];
                out[i] = new ContentTerm(values[i], dictionary.value(normalizedId), amounts[i], kind);
            }
            return out;
        }

        private static double[] numberArray(@Nullable DoubleList values) {
            if (values == null || values.size == 0) {
                return emptyNumbers;
            }
            return Arrays.copyOf(values.data, values.size);
        }

        private static String normalize(String value) {
            return SearchTexts.normalize(value);
        }

        private static final int smallListDedupLimit = 16;

        private static final class BuilderScratch {
            private final int fieldCount;
            private final ArrayList<String>[] rawText;
            private final IntList[] normalizedTextIds;
            private final ByteList[] textSourceFieldIds;
            private final IntHashSet[] textDedupSets;
            private final ContentList[] content;
            private final DoubleList[] numbers;
            private long touchedText;
            private long touchedContent;
            private long touchedNumbers;

            // Per-thread direct-mapped reference-identity cache (raw String == -> normalizedId)
            // scoped to a single NormalizedTextDictionary instance.
            private NormalizedTextDictionary dictionary;
            private final String[] normCacheRaw = new String[normCacheSize];
            private final int[] normCacheId = new int[normCacheSize];

            @SuppressWarnings("unchecked")
            private BuilderScratch(int fieldCount, NormalizedTextDictionary dictionary) {
                this.fieldCount = fieldCount;
                this.rawText = new ArrayList[fieldCount];
                this.normalizedTextIds = new IntList[fieldCount];
                this.textSourceFieldIds = new ByteList[fieldCount];
                this.textDedupSets = new IntHashSet[fieldCount];
                this.content = new ContentList[fieldCount];
                this.numbers = new DoubleList[fieldCount];
                this.dictionary = dictionary;
            }

            private void rebind(NormalizedTextDictionary nextDictionary) {
                if (this.dictionary != nextDictionary) {
                    Arrays.fill(normCacheRaw, null);
                    this.dictionary = nextDictionary;
                }
            }

            private int internRaw(String raw) {
                int slot = ((System.identityHashCode(raw) * 0x9E3779B9) >>> 23) & normCacheMask;
                if (normCacheRaw[slot] == raw) { // NOPMD UseEqualsToCompareStrings
                    return normCacheId[slot];
                }
                int id = dictionary.intern(normalize(raw));
                normCacheRaw[slot] = raw;
                normCacheId[slot] = id;
                return id;
            }

            private void markTextTouched(int index) {
                if (index < 64) {
                    touchedText |= (1L << index);
                }
            }

            private void markContentTouched(int index) {
                if (index < 64) {
                    touchedContent |= (1L << index);
                }
            }

            private void markNumberTouched(int index) {
                if (index < 64) {
                    touchedNumbers |= (1L << index);
                }
            }

            private ArrayList<String> rawList(int index) {
                ArrayList<String> list = rawText[index];
                if (list == null) {
                    list = new ArrayList<>(4);
                    rawText[index] = list;
                }
                return list;
            }

            private ByteList byteList(int index) {
                ByteList list = textSourceFieldIds[index];
                if (list == null) {
                    list = new ByteList();
                    textSourceFieldIds[index] = list;
                }
                return list;
            }

            private DoubleList doubleList(int index) {
                DoubleList list = numbers[index];
                if (list == null) {
                    list = new DoubleList();
                    numbers[index] = list;
                }
                return list;
            }

            private ContentList contentList(int index) {
                ContentList list = content[index];
                if (list == null) {
                    list = new ContentList();
                    content[index] = list;
                }
                return list;
            }

            private void reset() {
                if (fieldCount <= 64) {
                    long bits = touchedText;
                    while (bits != 0L) {
                        int i = Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        if (rawText[i] != null) rawText[i].clear();
                        if (normalizedTextIds[i] != null) normalizedTextIds[i].size = 0;
                        if (textSourceFieldIds[i] != null) textSourceFieldIds[i].size = 0;
                        textDedupSets[i] = null;
                    }
                    bits = touchedContent;
                    while (bits != 0L) {
                        int i = Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        if (content[i] != null) content[i].clear();
                    }
                    bits = touchedNumbers;
                    while (bits != 0L) {
                        int i = Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        if (numbers[i] != null) numbers[i].size = 0;
                    }
                } else {
                    for (int i = 0; i < fieldCount; i++) {
                        if (rawText[i] != null) rawText[i].clear();
                        if (normalizedTextIds[i] != null) normalizedTextIds[i].size = 0;
                        if (textSourceFieldIds[i] != null) textSourceFieldIds[i].size = 0;
                        textDedupSets[i] = null;
                        if (content[i] != null) content[i].clear();
                        if (numbers[i] != null) numbers[i].size = 0;
                    }
                }
                touchedText = 0L;
                touchedContent = 0L;
                touchedNumbers = 0L;
            }
        }

        private static final class ContentList {
            private long[] keys = new long[4];
            private String[] values = new String[4];
            private double[] amounts = new double[4];
            private int size;
            private @Nullable LongIntIndex index;

            private void merge(long key, String value, double amount) {
                LongIntIndex idx = index;
                if (idx != null) {
                    int slot = idx.get(key);
                    if (slot >= 0) {
                        amounts[slot] += amount;
                        return;
                    }
                } else if (size > smallListDedupLimit) {
                    idx = new LongIntIndex(size * 2);
                    for (int i = 0; i < size; i++) {
                        idx.put(keys[i], i);
                    }
                    index = idx;
                    int slot = idx.get(key);
                    if (slot >= 0) {
                        amounts[slot] += amount;
                        return;
                    }
                } else {
                    for (int i = 0; i < size; i++) {
                        if (keys[i] == key) {
                            amounts[i] += amount;
                            return;
                        }
                    }
                }
                int slot = size;
                if (slot == keys.length) {
                    int nextCap = keys.length << 1;
                    keys = Arrays.copyOf(keys, nextCap);
                    values = Arrays.copyOf(values, nextCap);
                    amounts = Arrays.copyOf(amounts, nextCap);
                }
                keys[slot] = key;
                values[slot] = value;
                amounts[slot] = amount;
                size = slot + 1;
                if (idx != null) {
                    idx.put(key, slot);
                }
            }

            private void clear() {
                Arrays.fill(values, 0, size, null);
                size = 0;
                index = null;
            }
        }

        private static final class LongIntIndex {
            private static final long emptyKey = Long.MIN_VALUE;
            private long[] keys;
            private int[] slots;
            private int mask;
            private int size;
            private int resizeThreshold;

            private LongIntIndex(int expectedSize) {
                int cap = 32;
                int target = Math.max(32, expectedSize * 2);
                while (cap < target) {
                    cap <<= 1;
                }
                this.keys = new long[cap];
                this.slots = new int[cap];
                Arrays.fill(this.keys, emptyKey);
                this.mask = cap - 1;
                this.resizeThreshold = (cap * 3) >>> 2;
            }

            private int get(long key) {
                int pos = mix(key) & mask;
                while (true) {
                    long k = keys[pos];
                    if (k == key) {
                        return slots[pos];
                    }
                    if (k == emptyKey) {
                        return -1;
                    }
                    pos = (pos + 1) & mask;
                }
            }

            private void put(long key, int slot) {
                if (size >= resizeThreshold) {
                    rehash();
                }
                int pos = mix(key) & mask;
                while (true) {
                    long k = keys[pos];
                    if (k == emptyKey) {
                        keys[pos] = key;
                        slots[pos] = slot;
                        size++;
                        return;
                    }
                    if (k == key) {
                        slots[pos] = slot;
                        return;
                    }
                    pos = (pos + 1) & mask;
                }
            }

            private void rehash() {
                long[] oldKeys = keys;
                int[] oldSlots = slots;
                int newCap = oldKeys.length << 1;
                long[] nextKeys = new long[newCap];
                int[] nextSlots = new int[newCap];
                Arrays.fill(nextKeys, emptyKey);
                int newMask = newCap - 1;
                for (int i = 0; i < oldKeys.length; i++) {
                    long k = oldKeys[i];
                    if (k == emptyKey) {
                        continue;
                    }
                    int pos = mix(k) & newMask;
                    while (nextKeys[pos] != emptyKey) {
                        pos = (pos + 1) & newMask;
                    }
                    nextKeys[pos] = k;
                    nextSlots[pos] = oldSlots[i];
                }
                this.keys = nextKeys;
                this.slots = nextSlots;
                this.mask = newMask;
                this.resizeThreshold = (newCap * 3) >>> 2;
            }

            private static int mix(long x) {
                long h = x * 0x9E3779B97F4A7C15L;
                return (int) (h ^ (h >>> 32));
            }
        }

        private static final class IntList {
            private int[] data = new int[4];
            private int size;

            private void add(int value) {
                if (size == data.length) {
                    data = Arrays.copyOf(data, data.length << 1);
                }
                data[size++] = value;
            }

            private boolean contains(int value) {
                for (int i = 0; i < size; i++) {
                    if (data[i] == value) {
                        return true;
                    }
                }
                return false;
            }
        }

        private static final class ByteList {
            private byte[] data = new byte[4];
            private int size;

            private void add(byte value) {
                if (size == data.length) {
                    data = Arrays.copyOf(data, data.length << 1);
                }
                data[size++] = value;
            }
        }

        private static final class DoubleList {
            private double[] data = new double[4];
            private int size;

            private void add(double value) {
                if (size == data.length) {
                    data = Arrays.copyOf(data, data.length << 1);
                }
                data[size++] = value;
            }
        }

        private static final class IntHashSet {
            private int[] keys;
            private int mask;
            private int size;
            private int resizeThreshold;

            private IntHashSet(int expectedSize) {
                int cap = 32;
                int target = Math.max(32, expectedSize * 2);
                while (cap < target) {
                    cap <<= 1;
                }
                this.keys = new int[cap];
                Arrays.fill(this.keys, -1);
                this.mask = cap - 1;
                this.resizeThreshold = (cap * 3) >>> 2;
            }

            private boolean add(int key) {
                if (size >= resizeThreshold) {
                    rehash();
                }
                int slot = mix(key) & mask;
                while (true) {
                    int existing = keys[slot];
                    if (existing == key) {
                        return false;
                    }
                    if (existing == -1) {
                        keys[slot] = key;
                        size++;
                        return true;
                    }
                    slot = (slot + 1) & mask;
                }
            }

            private void rehash() {
                int[] old = keys;
                int newCap = old.length << 1;
                int[] next = new int[newCap];
                Arrays.fill(next, -1);
                int newMask = newCap - 1;
                for (int key : old) {
                    if (key == -1) {
                        continue;
                    }
                    int slot = mix(key) & newMask;
                    while (next[slot] != -1) {
                        slot = (slot + 1) & newMask;
                    }
                    next[slot] = key;
                }
                this.keys = next;
                this.mask = newMask;
                this.resizeThreshold = (newCap * 3) >>> 2;
            }

            private static int mix(int x) {
                int h = x * 0x9E3779B9;
                return h ^ (h >>> 16);
            }
        }
    }
}
