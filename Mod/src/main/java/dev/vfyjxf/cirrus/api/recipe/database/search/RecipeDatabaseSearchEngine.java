package dev.vfyjxf.cirrus.api.recipe.database.search;

import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseRecord;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseResult;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.search.*;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public final class RecipeDatabaseSearchEngine {
    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Database");
    private static final int[] emptyPosting = new int[0];
    private static final int parallelThreshold = 2048;
    private static final int parallelSortThreshold = 8192;
    private static final int textCandidateLimit = 2048;
    private static final int linearUniqueThreshold = 64;
    private static final int parallelContainsTermsThreshold = 8192;
    private static final int sharedWorkersValue = computeSharedWorkers();
    private static final ForkJoinPool sharedPool = createSharedPool();

    private static int computeSharedWorkers() {
        int cpus = Runtime.getRuntime().availableProcessors();
        return cpus <= 1 ? 1 : Math.max(2, cpus - 1);
    }

    private static ForkJoinPool createSharedPool() {
        AtomicInteger ids = new AtomicInteger(1);
        ForkJoinPool.ForkJoinWorkerThreadFactory factory = pool -> {
            ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setName("cirrus-db-search-worker-" + ids.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ForkJoinPool(sharedWorkersValue, factory, null, false);
    }

    private final List<RecipeDatabaseRecord> records;
    private final RecipeDatabaseSearchDocument[] documents;
    private final int[] allRecipeIds;
    private final @Nullable String[] recipeIdsLower;
    private final int[] recipeNameOffsets;
    private final long[] recipeIdCharMasks;
    private final boolean hasUninternedRecipeIds;
    private final Map<SearchField, FieldIndex> fields;
    private final Map<Namespace, int[]> systems;
    private final Map<String, int[]> ownerMods;
    private final Map<Namespace, List<Namespace>> systemTagsBySystem;
    private final Map<Namespace, String @Nullable []> systemTemplateRawTags;
    private final int[] nonTemplateTagRecords;
    private final ConcurrentHashMap<String, int[]> categoryPostingCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, int[]> recipeIdContainsCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, int[]> textCombinedContainsCache = new ConcurrentHashMap<>();
    private volatile @Nullable List<RecipeDatabaseResult> allResults;

    private static final int[] fieldWeightsByOrdinal = buildFieldWeights();

    private static int[] buildFieldWeights() {
        int count = CirrusSearchFields.set.size();
        int[] weights = new int[count];
        for (int i = 0; i < count; i++) {
            weights[i] = CirrusSearchFields.set.field(i).weight();
        }
        return weights;
    }

    private RecipeDatabaseSearchEngine(
        List<RecipeDatabaseRecord> records,
        RecipeDatabaseSearchDocument[] documents,
        int[] allRecipeIds,
        @Nullable String[] recipeIdsLower,
        int[] recipeNameOffsets,
        long[] recipeIdCharMasks,
        boolean hasUninternedRecipeIds,
        Map<SearchField, FieldIndex> fields,
        Map<Namespace, int[]> systems,
        Map<String, int[]> ownerMods,
        Map<Namespace, List<Namespace>> systemTagsBySystem,
        Map<Namespace, String @Nullable []> systemTemplateRawTags,
        int[] nonTemplateTagRecords
    ) {
        this.records = records;
        this.documents = documents;
        this.allRecipeIds = allRecipeIds;
        this.recipeIdsLower = recipeIdsLower;
        this.recipeNameOffsets = recipeNameOffsets;
        this.recipeIdCharMasks = recipeIdCharMasks;
        this.hasUninternedRecipeIds = hasUninternedRecipeIds;
        this.fields = fields;
        this.systems = systems;
        this.ownerMods = ownerMods;
        this.systemTagsBySystem = systemTagsBySystem;
        this.systemTemplateRawTags = systemTemplateRawTags;
        this.nonTemplateTagRecords = nonTemplateTagRecords;
    }

    public static RecipeDatabaseSearchEngine empty() {
        Map<SearchField, FieldIndex> fields = new HashMap<>();
        for (SearchField field : CirrusSearchFields.set.fields()) {
            fields.put(field, FieldIndex.empty());
        }
        return new RecipeDatabaseSearchEngine(
            List.of(),
            new RecipeDatabaseSearchDocument[0],
            emptyPosting,
            new String[0],
            emptyPosting,
            new long[0],
            false,
            fields,
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            emptyPosting
        );
    }

    public static RecipeDatabaseSearchEngine build(List<RecipeDatabaseRecord> records) {
        if (records == null || records.isEmpty()) {
            return empty();
        }
        long startNanos = System.nanoTime();
        int n = records.size();
        RecipeDatabaseSearchDocument[] documents = new RecipeDatabaseSearchDocument[n];
        int[] all = new int[n];
        @Nullable
        String[] recipeIdsLower = new String[n];
        int[] recipeNameOffsets = new int[n];
        long[] recipeIdCharMasks = new long[n];
        boolean[] anyUninterned = new boolean[1];
        if (n >= parallelThreshold) {
            parallelRanges(n, "cirrus-db-docs-", (from, to) -> {
                boolean localUninterned = false;
                for (int recipeId = from; recipeId < to; recipeId++) {
                    all[recipeId] = recipeId;
                    RecipeDatabaseSearchDocument doc = records.get(recipeId).searchDocument();
                    documents[recipeId] = doc;
                    String idLower = doc.recipeIdLower();
                    if (idLower != null) {
                        recipeIdsLower[recipeId] = idLower;
                        recipeNameOffsets[recipeId] = doc.recipeNameOffset();
                        recipeIdCharMasks[recipeId] = TermGramIndex.charMask(idLower);
                        localUninterned = true;
                    } else {
                        recipeNameOffsets[recipeId] = -1;
                    }
                }
                if (localUninterned) {
                    anyUninterned[0] = true;
                }
            });
        } else {
            for (int recipeId = 0; recipeId < n; recipeId++) {
                all[recipeId] = recipeId;
                RecipeDatabaseSearchDocument doc = records.get(recipeId).searchDocument();
                documents[recipeId] = doc;
                String idLower = doc.recipeIdLower();
                if (idLower != null) {
                    recipeIdsLower[recipeId] = idLower;
                    recipeNameOffsets[recipeId] = doc.recipeNameOffset();
                    recipeIdCharMasks[recipeId] = TermGramIndex.charMask(idLower);
                    anyUninterned[0] = true;
                } else {
                    recipeNameOffsets[recipeId] = -1;
                }
            }
        }
        boolean hasUninternedRecipeIds = anyUninterned[0];
        long documentsNanos = System.nanoTime();
        // documents are final here: switch every backing dictionary to flat
        // array reads so the search paths below resolve ids without boxing
        NormalizedTextDictionary firstDict = documents[0].normalizedDictionary();
        boolean allShareDictionary = true;
        NormalizedTextDictionary lastSealed = null;
        for (RecipeDatabaseSearchDocument document : documents) {
            NormalizedTextDictionary dict = document.normalizedDictionary();
            if (dict != firstDict) {
                allShareDictionary = false;
            }
            if (dict != lastSealed) {
                dict.seal();
                lastSealed = dict;
            }
        }
        @Nullable
        NormalizedTextDictionary sharedDictionary = allShareDictionary ? firstDict : null;

        SearchField[] searchFields = CirrusSearchFields.set.fields().toArray(new SearchField[0]);
        FieldIndex[] built = new FieldIndex[searchFields.length];
        MetadataPostings metadata;
        if (sharedWorkersValue > 1 && documents.length >= 256) {
            ArrayList<SearchField> postingTargets = new ArrayList<>(searchFields.length);
            for (SearchField field : searchFields) {
                if (FieldIndex.shouldBuildPostingIndex(field) || field == CirrusSearchFields.contains) {
                    postingTargets.add(field);
                }
            }
            postingTargets.sort(Comparator.comparingInt(RecipeDatabaseSearchEngine::fieldBuildPriority));
            ArrayList<Future<?>> futures = new ArrayList<>(postingTargets.size() + 1);
            for (SearchField field : postingTargets) {
                int fieldOrdinal = field.id();
                futures.add(sharedPool.submit(() -> {
                    long fieldStartNanos = System.nanoTime();
                    FieldIndex idx = FieldIndex.buildSinglePass(documents, field, sharedDictionary, all);
                    built[fieldOrdinal] = idx;
                    logFieldBuild(field, idx, documents.length, fieldStartNanos);
                }));
            }
            futures.add(sharedPool.submit(() -> buildScanOnlyFields(documents, searchFields, built, all)));
            Future<MetadataPostings> metadataFuture = sharedPool.submit(() -> buildMetadataPostings(records));
            try {
                for (Future<?> future : futures) {
                    future.get();
                }
                metadata = metadataFuture.get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while building recipe database search index", exception);
            } catch (ExecutionException exception) {
                throw new IllegalStateException("Failed to build recipe database search index", exception.getCause());
            }
        } else {
            for (SearchField field : searchFields) {
                if (FieldIndex.shouldBuildPostingIndex(field) || field == CirrusSearchFields.contains) {
                    long fieldStartNanos = System.nanoTime();
                    built[field.id()] = FieldIndex.buildSinglePass(documents, field, sharedDictionary, all);
                    logFieldBuild(field, built[field.id()], documents.length, fieldStartNanos);
                }
            }
            buildScanOnlyFields(documents, searchFields, built, all);
            metadata = buildMetadataPostings(records);
        }
        Map<SearchField, FieldIndex> fields = HashMap.newHashMap(searchFields.length);
        for (SearchField field : searchFields) {
            fields.put(field, built[field.id()]);
        }
        logBuildStats(
            records.size(),
            searchFields,
            built,
            documentsNanos - startNanos,
            System.nanoTime() - documentsNanos,
            System.nanoTime() - startNanos
        );
        return new RecipeDatabaseSearchEngine(
            records,
            documents,
            all,
            recipeIdsLower,
            recipeNameOffsets,
            recipeIdCharMasks,
            hasUninternedRecipeIds,
            fields,
            metadata.systems(),
            metadata.ownerMods(),
            metadata.systemTagsBySystem(),
            metadata.systemTemplateRawTags(),
            metadata.nonTemplateTagRecords()
        );
    }

    /**
     * Pre-warms interactive query accelerators (trigram indexes on primary text/content fields
     * and word token dictionaries) in the background after index publication.
     */
    public void warmInteractiveCaches() {
        if (documents.length < 256) {
            return;
        }
        SearchField[] primaryFields = {
                CirrusSearchFields.text,
                CirrusSearchFields.out,
                CirrusSearchFields.in,
                CirrusSearchFields.outId,
                CirrusSearchFields.inId
        };
        for (SearchField field : primaryFields) {
            FieldIndex target = fields.get(field);
            if (target != null && target.indexed()) {
                sharedPool.execute(() -> {
                    target.ensureGramIndex();
                    target.tokenDictionary();
                });
            }
        }
    }

    /** Returns the sorted recipe-id posting array for a system, or an empty array if absent. */
    public int[] systemPosting(Namespace system) {
        return systems.getOrDefault(system, emptyPosting);
    }

    /** Returns the map of systemId -> sorted recipe-id posting arrays. */
    public Map<Namespace, int[]> systemPostings() {
        return systems;
    }

    /** Returns the map of owner mod namespace -> sorted recipe-id posting arrays. */
    public Map<String, int[]> ownerModPostings() {
        return ownerMods;
    }

    /** Returns the per-system template raw-tag array when records share an identical tag array. */
    public Map<Namespace, String @Nullable []> systemTemplateRawTags() {
        return systemTemplateRawTags;
    }

    /** Returns recipe ids whose raw tag array differs from their system's shared template tag array. */
    @SuppressWarnings("PMD.MethodReturnsInternalArray") // read-only posting snapshot
    public int[] nonTemplateTagRecords() {
        return nonTemplateTagRecords;
    }

    /**
     * Index-accelerated candidate lookup for {@link DatabaseCategoryTree} filter keys
     * ({@code sys:...}, {@code dir:...}, {@code mod:...}, {@code tag:...}, {@code tagaxis:...}).
     * Returns {@code null} only when {@code filterKey} is null/blank (meaning all records match).
     */
    public int @Nullable [] categoryCandidates(@Nullable String filterKey) {
        if (filterKey == null || filterKey.isBlank()) {
            return null;
        }
        if (filterKey.startsWith("sys:")) {
            Namespace sysId = Namespace.maybe(filterKey.substring(4));
            return sysId == null ? emptyPosting : systems.getOrDefault(sysId, emptyPosting);
        }
        if (filterKey.startsWith("mod:")) {
            return ownerMods.getOrDefault(filterKey.substring(4), emptyPosting);
        }
        int[] cached = categoryPostingCache.get(filterKey);
        if (cached != null) {
            return cached;
        }
        int[] computed = computeCategoryPosting(filterKey);
        if (computed == null) {
            return null;
        }
        int[] prev = categoryPostingCache.putIfAbsent(filterKey, computed);
        return prev != null ? prev : computed;
    }

    private int @Nullable [] computeCategoryPosting(String filterKey) {
        if (filterKey.startsWith("dir:")) {
            String targetDir = filterKey.substring(4).toLowerCase(Locale.ROOT);
            String prefix = targetDir + "/";
            BitSet bits = new BitSet(records.size());
            int matchedSystems = 0;
            int[] singlePosting = emptyPosting;
            for (Map.Entry<Namespace, int[]> entry : systems.entrySet()) {
                List<Namespace> tags = systemTagsBySystem.getOrDefault(entry.getKey(), List.of());
                List<String> recordPath = DatabaseCategoryTree.resolveSystemFolderPath(entry.getKey(), tags);
                String joined = String.join("/", recordPath);
                if (joined.equals(targetDir) || joined.startsWith(prefix)) {
                    matchedSystems++;
                    singlePosting = entry.getValue();
                    for (int id : singlePosting) {
                        bits.set(id);
                    }
                }
            }
            if (matchedSystems == 0) {
                return emptyPosting;
            }
            if (matchedSystems == 1) {
                return singlePosting;
            }
            return bitSetToSortedArray(bits);
        }
        if (filterKey.startsWith("tag:")) {
            String targetTag = filterKey.substring(4);
            BitSet bits = new BitSet(records.size());
            boolean anyFromSys = false;
            HashSet<Namespace> matchedBySysTag = HashSet.newHashSet(systems.size());
            for (Map.Entry<Namespace, int[]> entry : systems.entrySet()) {
                Namespace sysId = entry.getKey();
                boolean sysTagMatched = false;
                List<Namespace> sysTags = systemTagsBySystem.getOrDefault(sysId, List.of());
                for (Namespace sysTag : sysTags) {
                    if (sysTag.toString().equals(targetTag)) {
                        sysTagMatched = true;
                        break;
                    }
                }
                boolean sysMatched = sysTagMatched;
                if (sysTagMatched) {
                    matchedBySysTag.add(sysId);
                } else {
                    String[] tpl = systemTemplateRawTags.get(sysId);
                    if (tpl != null) {
                        for (String raw : tpl) {
                            if (targetTag.equals(raw)) {
                                sysMatched = true;
                                break;
                            }
                        }
                    }
                }
                if (sysMatched) {
                    anyFromSys = true;
                    for (int id : entry.getValue()) {
                        bits.set(id);
                    }
                }
            }
            for (int recipeId : nonTemplateTagRecords) {
                Namespace sysId = records.get(recipeId).recipe().systemId();
                if (matchedBySysTag.contains(sysId)) {
                    continue;
                }
                boolean matched = false;
                for (String raw : documents[recipeId].rawText(CirrusSearchFields.tag)) {
                    if (targetTag.equals(raw)) {
                        matched = true;
                        break;
                    }
                }
                bits.set(recipeId, matched);
            }
            return !anyFromSys && bits.isEmpty() ? emptyPosting : bitSetToSortedArray(bits);
        }
        if (filterKey.startsWith("tagaxis:")) {
            String axisName = filterKey.substring("tagaxis:".length());
            BitSet bits = new BitSet(records.size());
            if ("screening".equals(axisName)) {
                HashMap<Namespace, Set<String>> sysTagStringSets = HashMap.newHashMap(systems.size());
                for (Map.Entry<Namespace, List<Namespace>> entry : systemTagsBySystem.entrySet()) {
                    HashSet<String> set = HashSet.newHashSet(entry.getValue().size());
                    for (Namespace t : entry.getValue()) {
                        set.add(t.toString());
                    }
                    sysTagStringSets.put(entry.getKey(), set);
                }
                for (Map.Entry<Namespace, int[]> entry : systems.entrySet()) {
                    Namespace sysId = entry.getKey();
                    String[] tpl = systemTemplateRawTags.get(sysId);
                    if (tpl == null) {
                        continue;
                    }
                    Set<String> sysStrings = sysTagStringSets.getOrDefault(sysId, Set.of());
                    for (String raw : tpl) {
                        if (raw != null
                                && !raw.isBlank()
                                && !sysStrings.contains(raw)
                                && !raw.contains(RecipeSystemTags.databaseFolderPrefix)) {
                            for (int id : entry.getValue()) {
                                bits.set(id);
                            }
                            break;
                        }
                    }
                }
                for (int recipeId : nonTemplateTagRecords) {
                    String[] rawTags = documents[recipeId].rawText(CirrusSearchFields.tag);
                    Namespace sysId = records.get(recipeId).recipe().systemId();
                    Set<String> sysStrings = sysTagStringSets.getOrDefault(sysId, Set.of());
                    boolean hasScreening = false;
                    for (String raw : rawTags) {
                        if (raw != null
                                && !raw.isBlank()
                                && !sysStrings.contains(raw)
                                && !raw.contains(RecipeSystemTags.databaseFolderPrefix)) {
                            hasScreening = true;
                            break;
                        }
                    }
                    bits.set(recipeId, hasScreening);
                }
                return bits.isEmpty() ? emptyPosting : bitSetToSortedArray(bits);
            }
            for (Map.Entry<Namespace, int[]> entry : systems.entrySet()) {
                List<Namespace> sysTags = systemTagsBySystem.getOrDefault(entry.getKey(), List.of());
                for (Namespace sysTag : sysTags) {
                    if (RecipeSystemTags.tagAxis(sysTag).name().equals(axisName)) {
                        for (int id : entry.getValue()) {
                            bits.set(id);
                        }
                        break;
                    }
                }
            }
            return bits.isEmpty() ? emptyPosting : bitSetToSortedArray(bits);
        }
        return null;
    }

    private static int fieldBuildPriority(SearchField field) {
        if (field == CirrusSearchFields.text) return 0;
        if (field == CirrusSearchFields.inId) return 1;
        if (field == CirrusSearchFields.in) return 2;
        if (field == CirrusSearchFields.outId) return 3;
        if (field == CirrusSearchFields.out) return 4;
        if (field == CirrusSearchFields.catId) return 5;
        if (field == CirrusSearchFields.cat) return 6;
        if (field == CirrusSearchFields.byproductId) return 7;
        if (field == CirrusSearchFields.byproduct) return 8;
        return 10;
    }

    private static void buildScanOnlyFields(
        RecipeDatabaseSearchDocument[] documents,
        SearchField[] searchFields,
        FieldIndex[] built,
        int[] allRecipeIds
    ) {
        int fieldCount = searchFields.length;
        long scanMask = 0L;
        int scanFieldCount = 0;
        boolean hasHighOrdinal = false;
        for (SearchField field : searchFields) {
            int ord = field.id();
            if (built[ord] == null
                    && !FieldIndex.shouldBuildPostingIndex(field)
                    && field != CirrusSearchFields.contains) {
                scanFieldCount++;
                if (ord < 64) {
                    scanMask |= (1L << ord);
                } else {
                    hasHighOrdinal = true;
                }
            }
        }
        if (scanFieldCount == 0) {
            return;
        }
        int n = documents.length;
        int[] counts = new int[fieldCount];
        if (!hasHighOrdinal) {
            for (int recipeId = 0; recipeId < n; recipeId++) {
                long mask = documents[recipeId].presentMask() & scanMask;
                while (mask != 0L) {
                    counts[Long.numberOfTrailingZeros(mask)]++;
                    mask &= mask - 1L;
                }
            }
            int[][] arrays = new int[fieldCount][];
            int[] cursors = new int[fieldCount];
            long partialMask = 0L;
            for (SearchField field : searchFields) {
                int ord = field.id();
                if ((scanMask & (1L << ord)) != 0L) {
                    int c = counts[ord];
                    if (c == 0) {
                        built[ord] = FieldIndex.scanOnly(emptyPosting);
                    } else if (c == n) {
                        built[ord] = FieldIndex.scanOnly(allRecipeIds);
                    } else {
                        arrays[ord] = new int[c];
                        partialMask |= (1L << ord);
                    }
                }
            }
            if (partialMask != 0L) {
                for (int recipeId = 0; recipeId < n; recipeId++) {
                    long mask = documents[recipeId].presentMask() & partialMask;
                    while (mask != 0L) {
                        int ord = Long.numberOfTrailingZeros(mask);
                        arrays[ord][cursors[ord]++] = recipeId;
                        mask &= mask - 1L;
                    }
                }
                for (SearchField field : searchFields) {
                    int ord = field.id();
                    if (arrays[ord] != null) {
                        built[ord] = FieldIndex.scanOnly(arrays[ord]);
                    }
                }
            }
            return;
        }
        IntScratch[] recordsByField = new IntScratch[fieldCount];
        for (int recipeId = 0; recipeId < n; recipeId++) {
            RecipeDatabaseSearchDocument document = documents[recipeId];
            for (SearchField field : searchFields) {
                int ord = field.id();
                if (built[ord] == null
                        && !FieldIndex.shouldBuildPostingIndex(field)
                        && field != CirrusSearchFields.contains
                        && document.present(field)) {
                    IntScratch list = recordsByField[ord];
                    if (list == null) {
                        list = new IntScratch();
                        recordsByField[ord] = list;
                    }
                    list.add(recipeId);
                }
            }
        }
        for (SearchField field : searchFields) {
            int ord = field.id();
            if (built[ord] == null) {
                IntScratch list = recordsByField[ord];
                built[ord] = FieldIndex.scanOnly(list == null ? emptyPosting : list.toArray());
            }
        }
    }

    public List<RecipeDatabaseRecord> filter(SearchExpression expression) {
        if (expression == null || expression instanceof SearchExpression.All) {
            return records;
        }
        int[] candidates = candidates(expression);
        ArrayList<RecipeDatabaseRecord> filtered = new ArrayList<>(candidateSize(candidates));
        if (candidates == null) {
            for (int recipeId = 0; recipeId < records.size(); recipeId++) {
                if (matches(expression, recipeId).matched()) {
                    filtered.add(records.get(recipeId));
                }
            }
        } else {
            for (int recipeId : candidates) {
                if (matches(expression, recipeId).matched()) {
                    filtered.add(records.get(recipeId));
                }
            }
        }
        return List.copyOf(filtered);
    }

    public SearchMatch match(SearchExpression expression, int recipeId) {
        if (recipeId < 0 || recipeId >= records.size()) {
            return SearchMatch.no;
        }
        return expression == null ? SearchMatch.yes : matches(expression, recipeId);
    }

    public List<String> textCandidates(SearchField field, int limit) {
        if (field == CirrusSearchFields.contains) {
            LinkedHashSet<String> merged = new LinkedHashSet<>();
            for (SearchField sourceField : containsSourceFields()) {
                for (String candidate : field(sourceField).textCandidates()) {
                    merged.add(candidate);
                    if (merged.size() >= limit) {
                        return List.copyOf(merged);
                    }
                }
            }
            return List.copyOf(merged);
        }
        List<String> candidates = field(field).textCandidates();
        return candidates.size() <= limit ? candidates : List.copyOf(candidates.subList(0, limit));
    }

    /** Whole-word completion candidates for one field's dictionary, ranked by aggregate postings volume. */
    public List<SearchSuggestionValue> tokenSuggestions(SearchField field, String prefix, int limit) {
        if (prefix == null || prefix.isBlank() || limit <= 0) {
            return List.of();
        }
        FieldIndex index = fields.get(field);
        return index == null ? List.of() : index.tokenSuggestions(normalize(prefix), limit);
    }

    /** Whole-word completion candidates merged across the given fields (dedup by word, counts summed). */
    public List<SearchSuggestionValue> tokenSuggestions(List<SearchField> fields, String prefix, int limit) {
        if (prefix == null || prefix.isBlank() || limit <= 0 || fields.isEmpty()) {
            return List.of();
        }
        String needle = normalize(prefix);
        HashMap<String, Integer> merged = new HashMap<>();
        for (SearchField field : fields) {
            FieldIndex index = this.fields.get(field);
            if (index == null) {
                continue;
            }
            for (SearchSuggestionValue suggestion : index.tokenSuggestions(needle, 512)) {
                merged.merge(suggestion.value(), suggestion.count(), Integer::sum);
            }
        }
        ArrayList<SearchSuggestionValue> out = new ArrayList<>(merged.size());
        for (Map.Entry<String, Integer> entry : merged.entrySet()) {
            out.add(new SearchSuggestionValue(entry.getKey(), entry.getValue()));
        }
        out.sort(Comparator.comparingInt(SearchSuggestionValue::count).reversed());
        return out.size() <= limit ? List.copyOf(out) : List.copyOf(out.subList(0, limit));
    }

    public List<RecipeDatabaseResult> search(SearchExpression expression, @Nullable Namespace system) {
        return searchInternal(expression, system, null, true);
    }

    /**
     * Searches with an optional pre-narrowed allowed recipe-id set and optional engine-side sorting.
     * Used by the UI query pipeline to push category filters into posting intersections and skip
     * redundant engine sorting when the UI applies its own sort order.
     */
    public List<RecipeDatabaseResult> search(
        SearchExpression expression,
        @Nullable Namespace system,
        int @Nullable [] allowedRecipeIds,
        boolean sorted
    ) {
        return searchInternal(expression, system, allowedRecipeIds, sorted);
    }

    /** Returns sorted matching recipe ids for {@code expression} without allocating result wrappers or sorting. */
    @SuppressWarnings("PMD.MethodReturnsInternalArray") // read-only recipe-id snapshot
    public int[] matchingRecipeIds(SearchExpression expression) {
        if (expression == null || expression instanceof SearchExpression.All) {
            return allRecipeIds;
        }
        int[] candidates = candidates(expression);
        if (candidates != null && candidates.length == 0) {
            return emptyPosting;
        }
        PreparedExpression prepared = prepare(expression);
        if (candidates == null) {
            IntScratch out = new IntScratch();
            for (int recipeId = 0; recipeId < records.size(); recipeId++) {
                if (matchesPrepared(prepared, recipeId).matched()) {
                    out.add(recipeId);
                }
            }
            return out.toArray();
        }
        if (candidates.length >= parallelThreshold) {
            boolean[] matched = new boolean[candidates.length];
            parallelRanges(candidates.length, "cirrus-db-ids-", (from, to) -> {
                for (int i = from; i < to; i++) {
                    matched[i] = matchesPrepared(prepared, candidates[i]).matched();
                }
            });
            int count = 0;
            for (boolean b : matched) {
                if (b) {
                    count++;
                }
            }
            if (count == 0) {
                return emptyPosting;
            }
            int[] out = new int[count];
            int w = 0;
            for (int i = 0; i < candidates.length; i++) {
                if (matched[i]) {
                    out[w++] = candidates[i];
                }
            }
            return out;
        }
        IntScratch out = new IntScratch();
        for (int recipeId : candidates) {
            if (matchesPrepared(prepared, recipeId).matched()) {
                out.add(recipeId);
            }
        }
        return out.toArray();
    }

    /** Extracts up to {@code limit} distinct raw text candidates from a pre-filtered recipe-id slice. */
    public List<String> textCandidatesForIds(SearchField field, int[] recipeIds, int limit) {
        if (limit <= 0 || recipeIds.length == 0) {
            return List.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>(Math.min(limit * 2, 256));
        if (field == CirrusSearchFields.contains) {
            for (SearchField source : containsSourceFields()) {
                collectRawCandidates(source, recipeIds, limit, out);
                if (out.size() >= limit) {
                    return List.copyOf(out);
                }
            }
            return List.copyOf(out);
        }
        collectRawCandidates(field, recipeIds, limit, out);
        return List.copyOf(out);
    }

    private void collectRawCandidates(SearchField field, int[] recipeIds, int limit, LinkedHashSet<String> out) {
        for (int recipeId : recipeIds) {
            if (recipeId < 0 || recipeId >= documents.length) {
                continue;
            }
            String[] raw = documents[recipeId].rawText(field);
            for (String value : raw) {
                if (value != null && !value.isBlank()) {
                    out.add(value);
                    if (out.size() >= limit) {
                        return;
                    }
                }
            }
        }
    }

    /** Extracts per-field text candidates for a pre-filtered recipe-id slice in a single bounded pass. */
    public Map<SearchField, List<String>> textCandidateMapForIds(
        List<SearchField> targetFields,
        int[] recipeIds,
        int perFieldLimit
    ) {
        if (perFieldLimit <= 0 || recipeIds.length == 0 || targetFields.isEmpty()) {
            return Map.of();
        }
        int fieldCount = targetFields.size();
        @SuppressWarnings("unchecked")
        LinkedHashSet<String>[] sets = new LinkedHashSet[fieldCount];
        for (int i = 0; i < fieldCount; i++) {
            sets[i] = new LinkedHashSet<>(Math.min(perFieldLimit * 2, 64));
        }
        int remainingFields = fieldCount;
        for (int recipeId : recipeIds) {
            if (remainingFields == 0) {
                break;
            }
            if (recipeId < 0 || recipeId >= documents.length) {
                continue;
            }
            RecipeDatabaseSearchDocument doc = documents[recipeId];
            for (int f = 0; f < fieldCount; f++) {
                LinkedHashSet<String> set = sets[f];
                if (set.size() >= perFieldLimit) {
                    continue;
                }
                String[] raw = doc.rawText(targetFields.get(f));
                for (String value : raw) {
                    if (value != null && !value.isBlank()) {
                        set.add(value);
                        if (set.size() >= perFieldLimit) {
                            remainingFields--;
                            break;
                        }
                    }
                }
            }
        }
        HashMap<SearchField, List<String>> result = HashMap.newHashMap(fieldCount);
        for (int i = 0; i < fieldCount; i++) {
            if (!sets[i].isEmpty()) {
                result.put(targetFields.get(i), List.copyOf(sets[i]));
            }
        }
        return result;
    }

    /** Computes prefix-matched word completions scoped to a pre-filtered recipe-id slice without rebuilding an index. */
    public List<SearchSuggestionValue> tokenSuggestionsForIds(
        List<SearchField> targetFields,
        int[] recipeIds,
        String prefix,
        int limit
    ) {
        if (prefix == null || prefix.isBlank() || limit <= 0 || recipeIds.length == 0 || targetFields.isEmpty()) {
            return List.of();
        }
        String needle = normalize(prefix);
        boolean accelerated = SearchTexts.accelerated();
        TermIdMap tokenCounts = new TermIdMap(64);
        int scanCap = Math.min(recipeIds.length, 4096);
        for (SearchField field : targetFields) {
            for (int i = 0; i < scanCap; i++) {
                int recipeId = recipeIds[i];
                if (recipeId < 0 || recipeId >= documents.length) {
                    continue;
                }
                RecipeDatabaseSearchDocument doc = documents[recipeId];
                int[] normIds = doc.normalizedTextIds(field);
                if (normIds.length == 0) {
                    continue;
                }
                NormalizedTextDictionary dict = doc.normalizedDictionary();
                String[] frozen = dict.frozenValues();
                for (int normId : normIds) {
                    String term = frozen != null ? frozen[normId] : dict.value(normId);
                    if (term == null || (accelerated ? term.indexOf(needle) < 0 : !SearchTexts.contains(term, needle))) {
                        continue;
                    }
                    if (!accelerated && TokenDictionary.containsCjk(term)) {
                        tokenCounts.addTo(term, 1);
                        continue;
                    }
                    for (String tok : SearchTexts.tokenize(term)) {
                        boolean matched = accelerated ? tok.startsWith(needle) : SearchTexts.contains(tok, needle);
                        if (matched && (tok.length() >= 2 || TokenDictionary.isCjk(tok.charAt(0)))) {
                            tokenCounts.addTo(tok, 1);
                        }
                    }
                }
            }
        }
        String[] keys = tokenCounts.keysArray();
        if (keys.length == 0) {
            return List.of();
        }
        ArrayList<SearchSuggestionValue> out = new ArrayList<>(keys.length);
        for (String key : keys) {
            out.add(new SearchSuggestionValue(key, tokenCounts.getOrDefault(key, 0)));
        }
        out.sort(Comparator.comparingInt(SearchSuggestionValue::count).reversed().thenComparing(SearchSuggestionValue::value));
        return out.size() <= limit ? List.copyOf(out) : List.copyOf(out.subList(0, limit));
    }

    /** Extracts up to {@code limit} numeric candidates from a pre-filtered recipe-id slice. */
    public List<String> numberCandidatesForIds(SearchField field, int[] recipeIds, int limit) {
        if (limit <= 0 || recipeIds.length == 0) {
            return List.of();
        }
        LinkedHashSet<String> values = new LinkedHashSet<>(Math.min(limit * 2, 64));
        if (field == CirrusSearchFields.contains) {
            for (SearchField source : containsSourceFields()) {
                collectNumbersForIds(source, recipeIds, limit, values);
                if (values.size() >= limit) {
                    return List.copyOf(values);
                }
            }
            return List.copyOf(values);
        }
        collectNumbersForIds(field, recipeIds, limit, values);
        return List.copyOf(values);
    }

    private void collectNumbersForIds(SearchField field, int[] recipeIds, int limit, LinkedHashSet<String> values) {
        for (int recipeId : recipeIds) {
            if (recipeId < 0 || recipeId >= documents.length) {
                continue;
            }
            for (double value : documents[recipeId].numbers(field)) {
                values.add(Math.rint(value) == value ? Long.toString((long) value) : Double.toString(value));
                if (values.size() >= limit) {
                    return;
                }
            }
        }
    }

    private List<RecipeDatabaseResult> searchInternal(
        SearchExpression expression,
        @Nullable Namespace system,
        int @Nullable [] allowedRecipeIds,
        boolean sorted
    ) {
        if (expression == null || expression instanceof SearchExpression.All) {
            if (system == null && allowedRecipeIds == null) {
                return allResults();
            }
            int[] baseIds;
            if (system != null && allowedRecipeIds != null) {
                baseIds = intersect(systemCandidates(system), allowedRecipeIds);
            } else if (system != null) {
                baseIds = systemCandidates(system);
            } else {
                baseIds = allowedRecipeIds;
            }
            return materializeAll(baseIds, sorted);
        }
        int[] candidates = candidates(expression);
        if (system != null) {
            int[] sysIds = systemCandidates(system);
            candidates = candidates == null ? sysIds : intersect(candidates, sysIds);
        }
        if (allowedRecipeIds != null) {
            candidates = candidates == null ? allowedRecipeIds : intersect(candidates, allowedRecipeIds);
        }
        if (candidates != null && candidates.length == 0) {
            return List.of();
        }
        PreparedExpression prepared = prepare(expression);
        RecipeDatabaseResult[] matched = matchedResultsArray(prepared, system, candidates);
        if (matched.length == 0) {
            return List.of();
        }
        if (sorted && matched.length > 1) {
            sortResultArray(matched);
        }
        return Collections.unmodifiableList(Arrays.asList(matched));
    }

    private List<RecipeDatabaseResult> materializeAll(int @Nullable [] ids, boolean sorted) {
        if (ids == null || ids.length == 0) {
            return List.of();
        }
        RecipeDatabaseResult[] results = new RecipeDatabaseResult[ids.length];
        if (ids.length >= parallelThreshold) {
            parallelRanges(ids.length, "cirrus-db-all-", (from, to) -> {
                for (int i = from; i < to; i++) {
                    int recipeId = ids[i];
                    RecipeDatabaseRecord record = records.get(recipeId);
                    results[i] = new RecipeDatabaseResult(record, 0, record.database().priority(), recipeId);
                }
            });
        } else {
            for (int i = 0; i < ids.length; i++) {
                int recipeId = ids[i];
                RecipeDatabaseRecord record = records.get(recipeId);
                results[i] = new RecipeDatabaseResult(record, 0, record.database().priority(), recipeId);
            }
        }
        if (sorted && results.length > 1) {
            sortResultArray(results);
        }
        return Collections.unmodifiableList(Arrays.asList(results));
    }

    private RecipeDatabaseResult[] matchedResultsArray(
        PreparedExpression prepared,
        @Nullable Namespace system,
        int @Nullable [] candidates
    ) {
        int size = candidateSize(candidates);
        if (size >= parallelThreshold) {
            RecipeDatabaseResult[] matches = new RecipeDatabaseResult[size];
            parallelRanges(size, "cirrus-db-search-", (from, to) -> {
                for (int cursor = from; cursor < to; cursor++) {
                    int recipeId = candidates == null ? cursor : candidates[cursor];
                    matches[cursor] = matchedResult(prepared, system, recipeId);
                }
            });
            int count = 0;
            for (RecipeDatabaseResult r : matches) {
                if (r != null) {
                    count++;
                }
            }
            if (count == size) {
                return matches;
            }
            if (count == 0) {
                return new RecipeDatabaseResult[0];
            }
            RecipeDatabaseResult[] compact = new RecipeDatabaseResult[count];
            int out = 0;
            for (RecipeDatabaseResult r : matches) {
                if (r != null) {
                    compact[out++] = r;
                }
            }
            return compact;
        }

        ArrayList<RecipeDatabaseResult> results = new ArrayList<>(Math.min(size, 256));
        if (candidates == null) {
            for (int recipeId = 0; recipeId < records.size(); recipeId++) {
                RecipeDatabaseResult result = matchedResult(prepared, system, recipeId);
                if (result != null) {
                    results.add(result);
                }
            }
        } else {
            for (int recipeId : candidates) {
                RecipeDatabaseResult result = matchedResult(prepared, system, recipeId);
                if (result != null) {
                    results.add(result);
                }
            }
        }
        return results.toArray(new RecipeDatabaseResult[0]);
    }

    private @Nullable RecipeDatabaseResult matchedResult(
        PreparedExpression prepared,
        @Nullable Namespace system,
        int recipeId
    ) {
        RecipeDatabaseRecord record = records.get(recipeId);
        if (system != null && !system.equals(record.recipe().systemId())) {
            return null;
        }
        SearchMatch match = matchesPrepared(prepared, recipeId);
        return match.matched()
                ? new RecipeDatabaseResult(record, match.score(), record.database().priority(), recipeId)
                : null;
    }

    private List<RecipeDatabaseResult> allResults() {
        List<RecipeDatabaseResult> cached = allResults;
        if (cached != null) {
            return cached;
        }
        int n = records.size();
        RecipeDatabaseResult[] results = new RecipeDatabaseResult[n];
        boolean allSamePriority = true;
        int firstPriority = n > 0 ? records.get(0).database().priority() : 0;
        if (n >= parallelThreshold) {
            parallelRanges(n, "cirrus-db-all-", (from, to) -> {
                for (int recipeId = from; recipeId < to; recipeId++) {
                    RecipeDatabaseRecord record = records.get(recipeId);
                    results[recipeId] = new RecipeDatabaseResult(record, 0, record.database().priority(), recipeId);
                }
            });
            for (int i = 1; i < n; i++) {
                if (results[i].databasePriority() != firstPriority) {
                    allSamePriority = false;
                    break;
                }
            }
        } else {
            for (int recipeId = 0; recipeId < n; recipeId++) {
                RecipeDatabaseRecord record = records.get(recipeId);
                int p = record.database().priority();
                if (p != firstPriority) {
                    allSamePriority = false;
                }
                results[recipeId] = new RecipeDatabaseResult(record, 0, p, recipeId);
            }
        }
        if (!allSamePriority && n > 1) {
            sortResultArray(results);
        }
        cached = Collections.unmodifiableList(Arrays.asList(results));
        allResults = cached;
        return cached;
    }

    private int @Nullable [] candidates(SearchExpression expression) {
        return switch (expression) {
            case null -> allRecipeIds;
            case SearchExpression.All ignored -> allRecipeIds;
            case SearchExpression.And and -> andCandidates(and);
            case SearchExpression.Or or -> orCandidates(or);
            case SearchExpression.Not ignored -> null;
            case SearchExpression.Term term -> termCandidates(term.term());
        };
    }

    private int @Nullable [] andCandidates(SearchExpression.And and) {
        ArrayList<int[]> positive = new ArrayList<>();
        ArrayList<int[]> negative = new ArrayList<>();
        for (SearchExpression child : and.terms()) {
            if (child instanceof SearchExpression.Not not) {
                int[] posting = candidates(not.term());
                if (posting != null && posting.length > 0) {
                    negative.add(posting);
                }
            } else {
                int[] posting = candidates(child);
                if (posting != null) {
                    if (posting.length == 0) {
                        return emptyPosting;
                    }
                    positive.add(posting);
                }
            }
        }
        if (positive.isEmpty()) {
            return null;
        }
        positive.sort(Comparator.comparingInt(posting -> posting.length));
        int[] current = positive.getFirst();
        for (int index = 1; index < positive.size() && current.length > 0; index++) {
            current = intersect(current, positive.get(index));
        }
        negative.sort(Comparator.comparingInt(posting -> posting.length));
        for (int[] excluded : negative) {
            current = andNot(current, excluded);
            if (current.length == 0) {
                break;
            }
        }
        return current;
    }

    private int @Nullable [] orCandidates(SearchExpression.Or or) {
        int[] current = emptyPosting;
        for (SearchExpression child : or.terms()) {
            int[] posting = candidates(child);
            if (posting == null) {
                return null;
            }
            current = union(current, posting);
        }
        return current;
    }

    private int @Nullable [] termCandidates(SearchTerm term) {
        if (term.field() == CirrusSearchFields.contains) {
            return containsTermCandidates(term);
        }
        FieldIndex field = field(term.field());
        if (term.field().numeric()) {
            return term.operator() == SearchOperator.exists ? field.fieldRecords() : null;
        }
        if (term.hasAmount()) {
            return contentTermCandidates(field, term);
        }
        if (isContentField(term.field())) {
            return contentTextCandidates(field, term);
        }
        if (!field.indexed()) {
            if (term.operator() == SearchOperator.exists || "*".equals(term.value())) {
                return field.fieldRecords();
            }
            if (hasUninternedRecipeIds
                    && (term.field() == CirrusSearchFields.id || term.field() == CirrusSearchFields.name)
                    && SearchTexts.accelerated()) {
                String needle = normalize(
                    term.operator() == SearchOperator.wildcard
                            ? longestWildcardLiteral(term.value())
                            : term.value()
                );
                if (!needle.isBlank() && allDocsHaveUninternedIdentity()) {
                    return scanRecipeIdContains(needle, term.field() == CirrusSearchFields.name);
                }
            }
            return null;
        }
        if (hasUninternedRecipeIds && term.field() == CirrusSearchFields.text && term.operator() == SearchOperator.contains) {
            String needle = normalize(term.value());
            if (SearchTexts.accelerated()) {
                int[] cachedCombined = textCombinedContainsCache.get(needle);
                if (cachedCombined != null) {
                    return cachedCombined;
                }
            }
            int @Nullable [] indexed = withScanFallback(field, field.contains(needle));
            if (indexed == null) {
                return null;
            }
            int[] idHits = scanRecipeIdContains(needle, false);
            int[] combined = idHits.length > 0 ? union(indexed, idHits) : indexed;
            if (SearchTexts.accelerated() && textCombinedContainsCache.size() < 64) {
                textCombinedContainsCache.putIfAbsent(needle, combined);
            }
            return combined;
        }
        int @Nullable [] indexed = switch (term.operator()) {
            case exists -> field.fieldRecords();
            case contains -> withScanFallback(field, field.contains(normalize(term.value())));
            case exact -> withScanFallback(field, field.exact(normalize(term.value())));
            case wildcard -> {
                String literal = longestWildcardLiteral(term.value());
                yield literal.isBlank()
                        ? field.fieldRecords()
                        : withScanFallback(field, field.contains(normalize(literal)));
            }
            case range, greaterThan, greaterThanOrEqual, lessThan, lessThanOrEqual -> null;
        };
        if (indexed != null && hasUninternedRecipeIds && term.field() == CirrusSearchFields.text) {
            int[] idHits = switch (term.operator()) {
                case exact -> scanRecipeIdExact(normalize(term.value()));
                case wildcard -> {
                    String literal = longestWildcardLiteral(term.value());
                    yield literal.isBlank() ? emptyPosting : scanRecipeIdContains(normalize(literal), false);
                }
                default -> emptyPosting;
            };
            if (idHits.length > 0) {
                return union(indexed, idHits);
            }
        }
        return indexed;
    }

    private boolean allDocsHaveUninternedIdentity() {
        return hasUninternedRecipeIds && recipeIdsLower.length == documents.length && recipeIdsLower[0] != null;
    }

    private int[] scanRecipeIdContains(String needle, boolean nameOnly) {
        if (needle.isBlank()) {
            return allRecipeIds;
        }
        boolean accelerated = SearchTexts.accelerated();
        String cacheKey = (nameOnly ? "n:" : "i:") + needle;
        if (accelerated) {
            int[] cached = recipeIdContainsCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        int n = recipeIdsLower.length;
        long needleMask = accelerated ? TermGramIndex.charMask(needle) : 0L;
        int[] result;
        if (n >= parallelThreshold && sharedWorkersValue > 1) {
            int workers = Math.min(sharedWorkersValue, Math.max(2, n / 4096));
            int chunk = (n + workers - 1) / workers;
            int actualChunks = (n + chunk - 1) / chunk;
            IntScratch[] locals = new IntScratch[actualChunks];
            parallelAll(actualChunks, "cirrus-id-scan-", c -> {
                int from = c * chunk;
                int to = Math.min(n, from + chunk);
                IntScratch local = new IntScratch();
                for (int r = from; r < to; r++) {
                    String id = recipeIdsLower[r];
                    if (id == null) {
                        continue;
                    }
                    if (accelerated) {
                        if ((recipeIdCharMasks[r] & needleMask) != needleMask) {
                            continue;
                        }
                        if (nameOnly) {
                            int off = recipeNameOffsets[r];
                            if (off >= 0 && id.indexOf(needle, off) >= 0) {
                                local.add(r);
                            }
                        } else if (id.indexOf(needle) >= 0) {
                            local.add(r);
                        }
                    } else if (SearchTexts.contains(id, needle)) {
                        local.add(r);
                    }
                }
                locals[c] = local;
            });
            int total = 0;
            for (IntScratch local : locals) {
                total += local.size();
            }
            if (total == 0) {
                result = emptyPosting;
            } else {
                result = new int[total];
                int pos = 0;
                for (IntScratch local : locals) {
                    int sz = local.size();
                    if (sz > 0) {
                        System.arraycopy(local.values, 0, result, pos, sz);
                        pos += sz;
                    }
                }
            }
        } else {
            IntScratch out = new IntScratch();
            for (int r = 0; r < n; r++) {
                String id = recipeIdsLower[r];
                if (id == null) {
                    continue;
                }
                if (accelerated) {
                    if ((recipeIdCharMasks[r] & needleMask) != needleMask) {
                        continue;
                    }
                    if (nameOnly) {
                        int off = recipeNameOffsets[r];
                        if (off >= 0 && id.indexOf(needle, off) >= 0) {
                            out.add(r);
                        }
                    } else if (id.indexOf(needle) >= 0) {
                        out.add(r);
                    }
                } else if (SearchTexts.contains(id, needle)) {
                    out.add(r);
                }
            }
            result = out.toArray();
        }
        if (accelerated && recipeIdContainsCache.size() < 128) {
            recipeIdContainsCache.putIfAbsent(cacheKey, result);
        }
        return result;
    }

    private int[] scanRecipeIdExact(String needle) {
        if (needle.isBlank()) {
            return emptyPosting;
        }
        int n = recipeIdsLower.length;
        long needleMask = TermGramIndex.charMask(needle);
        int needleLen = needle.length();
        IntScratch out = new IntScratch();
        for (int r = 0; r < n; r++) {
            String id = recipeIdsLower[r];
            if (id == null || (recipeIdCharMasks[r] & needleMask) != needleMask) {
                continue;
            }
            if (id.length() == needleLen && id.equals(needle)) {
                out.add(r);
                continue;
            }
            int off = recipeNameOffsets[r];
            if (off >= 0 && id.length() - off == needleLen && id.regionMatches(off, needle, 0, needleLen)) {
                out.add(r);
            }
        }
        return out.toArray();
    }

    private int @Nullable [] containsTermCandidates(SearchTerm term) {
        SearchOperator operator = term.operator();
        if (operator == SearchOperator.exists || "*".equals(term.value())) {
            PostingUnion postings = new PostingUnion();
            for (SearchField field : containsSourceFields()) {
                postings.add(field(field).fieldRecords());
            }
            return postings.toArray();
        }
        String needle = normalize(term.value());
        String wildcardLiteral = operator == SearchOperator.wildcard ? longestWildcardLiteral(term.value()) : null;
        SearchField[] sourceFields = containsSourceFields();
        int totalTerms = 0;
        boolean anyScanLikely = false;
        for (SearchField sourceField : sourceFields) {
            FieldIndex source = field(sourceField);
            totalTerms += source.termCount();
            if (!anyScanLikely && scanLikely(source, operator, needle, wildcardLiteral)) {
                anyScanLikely = true;
            }
        }
        if (anyScanLikely && totalTerms >= parallelContainsTermsThreshold) {
            // the eight source-field scans are independent; broad first
            // keystrokes dominate query latency, so fan them out
            int[][] perField = new int[sourceFields.length][];
            parallelAll(
                sourceFields.length,
                "cirrus-db-contains-",
                index -> perField[index] = containsSourcePosting(field(sourceFields[index]), term, needle, operator)
            );
            PostingUnion postings = new PostingUnion();
            for (int[] posting : perField) {
                if (posting == null) {
                    return null;
                }
                postings.add(posting);
            }
            return postings.toArray();
        }
        PostingUnion postings = new PostingUnion();
        for (SearchField sourceField : sourceFields) {
            int @Nullable [] posting = containsSourcePosting(field(sourceField), term, needle, operator);
            if (posting == null) {
                return null;
            }
            postings.add(posting);
        }
        return postings.toArray();
    }

    /** Whether resolving this term against the field still needs a dictionary scan (vs a cache/dictionary hit). */
    private static boolean scanLikely(
        FieldIndex field,
        SearchOperator operator,
        String needle,
        @Nullable String wildcardLiteral
    ) {
        return switch (operator) {
            case contains -> field.indexed() && !field.containsCached(needle);
            case wildcard -> wildcardLiteral != null
                    && !wildcardLiteral.isBlank()
                    && field.indexed()
                    && !field.containsCached(normalize(wildcardLiteral));
            default -> false; // exact is a dictionary hit; exists/"*" read fieldRecords
        };
    }

    private int @Nullable [] containsSourcePosting(
        FieldIndex field,
        SearchTerm term,
        String needle,
        SearchOperator operator
    ) {
        return switch (operator) {
            case contains -> withScanFallback(field, field.contains(needle));
            case exact -> withScanFallback(field, field.exact(needle));
            case wildcard -> {
                String literal = longestWildcardLiteral(term.value());
                yield literal.isBlank()
                        ? field.fieldRecords()
                        : field.indexed() ? withScanFallback(field, field.contains(normalize(literal))) : null;
            }
            default -> emptyPosting;
        };
    }

    private int @Nullable [] contentTextCandidates(FieldIndex field, SearchTerm term) {
        if (term.operator() == SearchOperator.exists || "*".equals(term.value())) {
            return field.fieldRecords();
        }
        if (!field.indexed()) {
            return null;
        }
        return switch (term.operator()) {
            case contains -> withScanFallback(field, field.contains(normalize(term.value())));
            case exact -> withScanFallback(field, field.exact(normalize(term.value())));
            case wildcard -> {
                String literal = longestWildcardLiteral(term.value());
                yield literal.isBlank()
                        ? field.fieldRecords()
                        : field.indexed() ? withScanFallback(field, field.contains(normalize(literal))) : null;
            }
            default -> emptyPosting;
        };
    }

    private int @Nullable [] contentTermCandidates(FieldIndex field, SearchTerm term) {
        if (term.operator() == SearchOperator.exists || "*".equals(term.value())) {
            return field.fieldRecords();
        }
        if (!field.indexed()) {
            return null;
        }
        return switch (term.operator()) {
            case contains -> withScanFallback(field, field.contains(normalize(term.value())));
            case exact -> withScanFallback(field, field.exact(normalize(term.value())));
            case wildcard -> {
                String literal = longestWildcardLiteral(term.value());
                yield literal.isBlank()
                        ? field.fieldRecords()
                        : field.indexed() ? withScanFallback(field, field.contains(normalize(literal))) : null;
            }
            default -> emptyPosting;
        };
    }

    private int @Nullable [] withScanFallback(FieldIndex field, int @Nullable [] indexedPosting) {
        if (indexedPosting == null) {
            return null;
        }
        return field.scanFallbackRecords().length == 0
                ? indexedPosting
                : union(indexedPosting, field.scanFallbackRecords());
    }

    private sealed interface PreparedExpression {
        record All() implements PreparedExpression {
            private static final All instance = new All();
        }

        record And(PreparedExpression[] children) implements PreparedExpression {}

        record Or(PreparedExpression[] children) implements PreparedExpression {}

        record Not(PreparedExpression child) implements PreparedExpression {}

        record Term(
            SearchTerm raw,
            SearchField field,
            SearchOperator operator,
            String needle,
            boolean strict,
            boolean hasAmount,
            boolean contentField,
            @Nullable Pattern wildcardPattern,
            @Nullable Double exactNumeric,
            @Nullable Double rangeMin,
            @Nullable Double rangeMax,
            @Nullable Double amountValue,
            @Nullable Double amountMin,
            @Nullable Double amountMax,
            byte @Nullable [] bonusByNormId
        ) implements PreparedExpression {}
    }

    private PreparedExpression prepare(SearchExpression expression) {
        return switch (expression) {
            case null -> PreparedExpression.All.instance;
            case SearchExpression.All ignored -> PreparedExpression.All.instance;
            case SearchExpression.And and -> {
                List<SearchExpression> terms = and.terms();
                PreparedExpression[] children = new PreparedExpression[terms.size()];
                for (int i = 0; i < terms.size(); i++) {
                    children[i] = prepare(terms.get(i));
                }
                yield new PreparedExpression.And(children);
            }
            case SearchExpression.Or or -> {
                List<SearchExpression> terms = or.terms();
                PreparedExpression[] children = new PreparedExpression[terms.size()];
                for (int i = 0; i < terms.size(); i++) {
                    children[i] = prepare(terms.get(i));
                }
                yield new PreparedExpression.Or(children);
            }
            case SearchExpression.Not not -> new PreparedExpression.Not(prepare(not.term()));
            case SearchExpression.Term termNode -> prepareTerm(termNode.term());
        };
    }

    private PreparedExpression.Term prepareTerm(SearchTerm term) {
        SearchField field = term.field();
        SearchOperator operator = term.operator();
        boolean strict = term.strict();
        String needle = strict ? term.value() : normalize(term.value());
        Pattern wildcard = operator == SearchOperator.wildcard ? wildcardPattern(term.value(), strict) : null;
        Double exactNum = operator == SearchOperator.exact ? tryParseNumber(field, term.value()) : null;
        Double rangeMin = null;
        Double rangeMax = null;
        if (operator == SearchOperator.range) {
            rangeMin = term.value().isBlank() ? null : tryParseNumber(field, term.value());
            rangeMax = term.upperBound().isBlank() ? null : tryParseNumber(field, term.upperBound());
        } else
            if (operator == SearchOperator.greaterThan
                    || operator == SearchOperator.greaterThanOrEqual
                    || operator == SearchOperator.lessThan
                    || operator == SearchOperator.lessThanOrEqual) {
                        rangeMin = tryParseNumber(field, term.value());
                    }
        Double amountVal = null;
        Double amountMin = null;
        Double amountMax = null;
        if (term.hasAmount()) {
            SearchOperator amtOp = term.amountOperator();
            if (amtOp == SearchOperator.range) {
                amountMin = term.amount().isBlank() ? null : tryParseNumber(field, term.amount());
                amountMax = term.amountUpperBound().isBlank() ? null : tryParseNumber(field, term.amountUpperBound());
            } else {
                amountVal = tryParseNumber(field, term.amount());
            }
        }
        byte @Nullable [] bonusTable = !strict
                && operator == SearchOperator.contains
                && SearchTexts.accelerated()
                && !needle.isBlank()
                && field != CirrusSearchFields.contains
                        ? field(field).cachedBonusByNormId(needle)
                        : null;
        return new PreparedExpression.Term(
            term,
            field,
            operator,
            needle,
            strict,
            term.hasAmount(),
            isContentField(field),
            wildcard,
            exactNum,
            rangeMin,
            rangeMax,
            amountVal,
            amountMin,
            amountMax,
            bonusTable
        );
    }

    private SearchMatch matchesPrepared(PreparedExpression expression, int recipeId) {
        return switch (expression) {
            case PreparedExpression.All ignored -> SearchMatch.yes;
            case PreparedExpression.And and -> {
                int score = 0;
                for (PreparedExpression child : and.children()) {
                    SearchMatch match = matchesPrepared(child, recipeId);
                    if (!match.matched()) {
                        yield SearchMatch.no;
                    }
                    score += match.score();
                }
                yield new SearchMatch(true, score);
            }
            case PreparedExpression.Or or -> {
                int best = 0;
                boolean matched = false;
                for (PreparedExpression child : or.children()) {
                    SearchMatch match = matchesPrepared(child, recipeId);
                    if (match.matched()) {
                        matched = true;
                        best = Math.max(best, match.score());
                    }
                }
                yield matched ? new SearchMatch(true, best) : SearchMatch.no;
            }
            case PreparedExpression.Not not ->
                matchesPrepared(not.child(), recipeId).matched() ? SearchMatch.no : SearchMatch.yes;
            case PreparedExpression.Term term -> matchPreparedTerm(term, recipeId);
        };
    }

    private SearchMatch matchPreparedTerm(PreparedExpression.Term term, int recipeId) {
        RecipeDatabaseSearchDocument document = documents[recipeId];
        SearchField field = term.field();
        if (field == CirrusSearchFields.contains) {
            return matchContainsVirtualPrepared(document, term);
        }
        if (term.hasAmount()) {
            return matchContentAmountPrepared(document, field, term);
        }
        if (term.contentField()) {
            SearchMatch content = matchContentTextPrepared(document, field, term);
            if (content.matched()) {
                return content;
            }
            return switch (term.operator()) {
                case exists -> document.present(field) ? SearchMatch.yes : SearchMatch.no;
                case contains -> matchTextPrepared(document, field, term.needle(), term.strict(), TextMode.contains, term.bonusByNormId());
                case exact -> matchExactPrepared(document, field, term);
                case wildcard -> matchWildcardPrepared(document, field, term.wildcardPattern());
                default -> SearchMatch.no;
            };
        }
        return switch (term.operator()) {
            case exists -> document.present(field) ? SearchMatch.yes : SearchMatch.no;
            case contains -> matchTextPrepared(document, field, term.needle(), term.strict(), TextMode.contains, term.bonusByNormId());
            case exact -> matchExactPrepared(document, field, term);
            case wildcard -> matchWildcardPrepared(document, field, term.wildcardPattern());
            case range -> matchRange(document, field, term.raw().value(), term.raw().upperBound());
            case greaterThan -> matchComparePrepared(document, field, term, value -> value > 0);
            case greaterThanOrEqual -> matchComparePrepared(document, field, term, value -> value >= 0);
            case lessThan -> matchComparePrepared(document, field, term, value -> value < 0);
            case lessThanOrEqual -> matchComparePrepared(document, field, term, value -> value <= 0);
        };
    }

    private SearchMatch matchContainsVirtualPrepared(RecipeDatabaseSearchDocument document, PreparedExpression.Term term) {
        int best = 0;
        for (SearchField sourceField : containsSourceFields) {
            SearchMatch match = term.hasAmount()
                    ? matchContentAmountPrepared(document, sourceField, term)
                    : isContentField(sourceField)
                            ? matchContentTextPrepared(document, sourceField, term)
                            : matchTextPrepared(document, sourceField, term.needle(), term.strict(), TextMode.contains, null);
            if (match.matched()) {
                best = Math.max(best, match.score());
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchContentTextPrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        PreparedExpression.Term term
    ) {
        if (term.operator() == SearchOperator.exists) {
            return document.present(field) ? SearchMatch.yes : SearchMatch.no;
        }
        String needle = term.needle();
        if (needle.isBlank()) {
            return SearchMatch.yes;
        }
        RecipeDatabaseSearchDocument.ContentTerm[] entries = document.contentTerms(field);
        if (entries.length == 0) {
            return SearchMatch.no;
        }
        boolean strict = term.strict();
        SearchOperator op = term.operator();
        int best = 0;
        if (op == SearchOperator.contains && SearchTexts.accelerated()) {
            for (RecipeDatabaseSearchDocument.ContentTerm entry : entries) {
                String value = strict ? entry.value() : entry.normalizedValue();
                int s = scoreContainsAccelerated(field, value, needle);
                if (s > best) {
                    best = s;
                }
            }
            return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
        }
        for (RecipeDatabaseSearchDocument.ContentTerm entry : entries) {
            String value = strict ? entry.value() : entry.normalizedValue();
            if (!matchesTextPrepared(op, term.wildcardPattern(), value, needle)) {
                continue;
            }
            best = Math.max(best, score(field, value, needle));
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchContentAmountPrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        PreparedExpression.Term term
    ) {
        RecipeDatabaseSearchDocument.ContentTerm[] entries = document.contentTerms(field);
        if (entries.length == 0) {
            return SearchMatch.no;
        }
        String needle = term.needle();
        boolean strict = term.strict();
        SearchOperator op = term.operator();
        int best = 0;
        for (RecipeDatabaseSearchDocument.ContentTerm entry : entries) {
            String value = strict ? entry.value() : entry.normalizedValue();
            if (!matchesTextPrepared(op, term.wildcardPattern(), value, needle)) {
                continue;
            }
            if (!matchesNumberPrepared(field, entry.amount(), term)) {
                continue;
            }
            best = Math.max(best, score(field, value, needle) + 40);
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchTextPrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String needle,
        boolean strict,
        TextMode mode,
        byte @Nullable [] cachedBonuses
    ) {
        if (needle.isBlank()) {
            return SearchMatch.yes;
        }
        int best = matchUninternedIdentity(document, field, needle, strict, mode);
        byte[] sourceFieldIds = document.textSourceFieldIds(field);
        if (strict) {
            String[] values = document.rawText(field);
            boolean fastContains = mode == TextMode.contains && SearchTexts.accelerated();
            for (int index = 0; index < values.length; index++) {
                String value = values[index];
                if (fastContains) {
                    int idx = value.indexOf(needle);
                    if (idx >= 0) {
                        int baseWeight = index < sourceFieldIds.length
                                ? fieldWeightsByOrdinal[sourceFieldIds[index]]
                                : field.weight();
                        best = Math.max(best, scoreAtIndexWeight(baseWeight, value, needle, idx));
                    }
                } else {
                    boolean matched = mode == TextMode.exact ? value.equals(needle) : SearchTexts.contains(value, needle);
                    if (matched) {
                        SearchField scoreField = index < sourceFieldIds.length
                                ? CirrusSearchFields.set.field(sourceFieldIds[index])
                                : field;
                        best = Math.max(best, score(scoreField, value, needle));
                    }
                }
            }
            return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
        }
        int[] normalizedIds = document.normalizedTextIds(field);
        if (normalizedIds.length == 0) {
            return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
        }
        if (cachedBonuses != null) {
            int fallbackWeight = field.weight();
            for (int index = 0; index < normalizedIds.length; index++) {
                int nid = normalizedIds[index];
                if (nid >= 0 && nid < cachedBonuses.length) {
                    byte bonus = cachedBonuses[nid];
                    if (bonus > 0) {
                        int baseWeight = index < sourceFieldIds.length
                                ? fieldWeightsByOrdinal[sourceFieldIds[index]]
                                : fallbackWeight;
                        int candidate = baseWeight + bonus;
                        if (candidate > best) {
                            best = candidate;
                        }
                    }
                }
            }
            return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
        }
        NormalizedTextDictionary dictionary = document.normalizedDictionary();
        String[] frozen = dictionary.frozenValues();
        boolean fastContains = mode == TextMode.contains && SearchTexts.accelerated();
        int fallbackWeight = field.weight();
        for (int index = 0; index < normalizedIds.length; index++) {
            int nid = normalizedIds[index];
            String value = frozen != null ? frozen[nid] : dictionary.value(nid);
            if (value == null) {
                continue;
            }
            if (fastContains) {
                int idx = value.indexOf(needle);
                if (idx >= 0) {
                    int baseWeight = index < sourceFieldIds.length
                            ? fieldWeightsByOrdinal[sourceFieldIds[index]]
                            : fallbackWeight;
                    int candidate = scoreAtIndexWeight(baseWeight, value, needle, idx);
                    if (candidate > best) {
                        best = candidate;
                    }
                }
            } else {
                boolean matched = mode == TextMode.exact ? value.equals(needle) : SearchTexts.contains(value, needle);
                if (matched) {
                    SearchField scoreField = index < sourceFieldIds.length
                            ? CirrusSearchFields.set.field(sourceFieldIds[index])
                            : field;
                    best = Math.max(best, score(scoreField, value, needle));
                }
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private static int matchUninternedIdentity(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String needle,
        boolean strict,
        TextMode mode
    ) {
        String idVal = strict ? document.recipeIdRaw() : document.recipeIdLower();
        if (idVal == null) {
            return 0;
        }
        int best = 0;
        if (field == CirrusSearchFields.id || field == CirrusSearchFields.text) {
            best = Math.max(best, matchSingleString(CirrusSearchFields.id, idVal, needle, mode));
        }
        if (field == CirrusSearchFields.name || field == CirrusSearchFields.text) {
            if (strict) {
                String nameRaw = document.recipeNameRaw();
                if (nameRaw != null && document.recipeNameOffset() >= 0) {
                    best = Math.max(best, matchSingleString(CirrusSearchFields.name, nameRaw, needle, mode));
                }
            } else {
                int off = document.recipeNameOffset();
                if (off >= 0 && off <= idVal.length()) {
                    best = Math.max(best, matchSubstringView(CirrusSearchFields.name, idVal, off, needle, mode));
                }
            }
        }
        return best;
    }

    private static int matchSingleString(SearchField field, String value, String needle, TextMode mode) {
        if (mode == TextMode.exact) {
            return value.equals(needle) ? field.weight() + 80 : 0;
        }
        if (SearchTexts.accelerated()) {
            int idx = value.indexOf(needle);
            return idx >= 0 ? scoreAtIndexWeight(field.weight(), value, needle, idx) : 0;
        }
        return SearchTexts.contains(value, needle) ? score(field, value, needle) : 0;
    }

    private static int matchSubstringView(
        SearchField field,
        String fullId,
        int startOffset,
        String needle,
        TextMode mode
    ) {
        int subLen = fullId.length() - startOffset;
        if (mode == TextMode.exact) {
            return subLen == needle.length() && fullId.regionMatches(startOffset, needle, 0, needle.length())
                    ? field.weight() + 80
                    : 0;
        }
        if (SearchTexts.accelerated()) {
            int idx = fullId.indexOf(needle, startOffset);
            if (idx < 0) {
                return 0;
            }
            int relIdx = idx - startOffset;
            int base = field.weight();
            if (relIdx == 0) {
                return subLen == needle.length() ? base + 80 : base + 50;
            }
            int pos = idx;
            while (pos > startOffset) {
                char prev = fullId.charAt(pos - 1);
                if (prev == ':' || prev == '_' || prev == ' ') {
                    return base + 30;
                }
                pos = fullId.indexOf(needle, pos + 1);
            }
            return base + 10;
        }
        String sub = fullId.substring(startOffset);
        return SearchTexts.contains(sub, needle) ? score(field, sub, needle) : 0;
    }

    private static int scoreAtIndexWeight(int base, String value, String needle, int firstIdx) {
        if (firstIdx == 0) {
            return value.length() == needle.length() ? base + 80 : base + 50;
        }
        int pos = firstIdx;
        while (pos > 0) {
            char prev = value.charAt(pos - 1);
            if (prev == ':' || prev == '_' || prev == ' ') {
                return base + 30;
            }
            pos = value.indexOf(needle, pos + 1);
        }
        return base + 10;
    }

    private SearchMatch matchExactPrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        PreparedExpression.Term term
    ) {
        Double numeric = term.exactNumeric();
        if (numeric != null) {
            double expected = numeric;
            for (double value : document.numbers(field)) {
                if (Double.compare(value, expected) == 0) {
                    return new SearchMatch(true, field.weight() + 80);
                }
            }
        }
        return matchTextPrepared(document, field, term.needle(), term.strict(), TextMode.exact, null);
    }

    private SearchMatch matchWildcardPrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        @Nullable Pattern compiled
    ) {
        if (compiled == null) {
            return SearchMatch.no;
        }
        String[] values = document.rawText(field);
        int best = 0;
        for (String value : values) {
            if (compiled.matcher(value).find()) {
                best = Math.max(best, field.weight() + 40);
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchComparePrepared(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        PreparedExpression.Term term,
        Comparison comparison
    ) {
        double expected = term.rangeMin() != null ? term.rangeMin() : parseNumber(field, term.raw().value());
        for (double value : document.numbers(field)) {
            if (comparison.matches(Double.compare(value, expected))) {
                return new SearchMatch(true, field.weight() + 40);
            }
        }
        return SearchMatch.no;
    }

    private static boolean matchesTextPrepared(
        SearchOperator operator,
        @Nullable Pattern compiledWildcard,
        String value,
        String needle
    ) {
        return switch (operator) {
            case exists -> true;
            case contains -> SearchTexts.accelerated() ? value.indexOf(needle) >= 0 : SearchTexts.contains(value, needle);
            case exact -> value.equals(needle);
            case wildcard -> compiledWildcard != null && compiledWildcard.matcher(value).find();
            default -> false;
        };
    }

    private static boolean matchesNumberPrepared(
        SearchField field,
        double actual,
        PreparedExpression.Term term
    ) {
        SearchOperator op = term.raw().amountOperator();
        if (op == SearchOperator.range) {
            Double min = term.amountMin();
            Double max = term.amountMax();
            if (min == null && !term.raw().amount().isBlank()) {
                min = parseNumber(field, term.raw().amount());
            }
            if (max == null && !term.raw().amountUpperBound().isBlank()) {
                max = parseNumber(field, term.raw().amountUpperBound());
            }
            return (min == null || actual >= min) && (max == null || actual <= max);
        }
        double expected = term.amountValue() != null ? term.amountValue() : parseNumber(field, term.raw().amount());
        return switch (op) {
            case exact -> Double.compare(actual, expected) == 0;
            case greaterThan -> Double.compare(actual, expected) > 0;
            case greaterThanOrEqual -> Double.compare(actual, expected) >= 0;
            case lessThan -> Double.compare(actual, expected) < 0;
            case lessThanOrEqual -> Double.compare(actual, expected) <= 0;
            default -> false;
        };
    }

    private static int scoreContainsAccelerated(SearchField field, String value, String needle) {
        int idx = value.indexOf(needle);
        return idx < 0 ? 0 : scoreAtIndex(field, value, needle, idx);
    }

    private static int scoreAtIndex(SearchField field, String value, String needle, int firstIdx) {
        int base = field.weight();
        if (firstIdx == 0) {
            return value.length() == needle.length() ? base + 80 : base + 50;
        }
        int pos = firstIdx;
        while (pos > 0) {
            char prev = value.charAt(pos - 1);
            if (prev == ':' || prev == '_' || prev == ' ') {
                return base + 30;
            }
            pos = value.indexOf(needle, pos + 1);
        }
        return base + 10;
    }

    private SearchMatch matches(SearchExpression expression, int recipeId) {
        return switch (expression) {
            case SearchExpression.All ignored -> SearchMatch.yes;
            case SearchExpression.And and -> matchAnd(and, recipeId);
            case SearchExpression.Or or -> matchOr(or, recipeId);
            case SearchExpression.Not not -> matches(not.term(), recipeId).matched() ? SearchMatch.no : SearchMatch.yes;
            case SearchExpression.Term term -> matchTerm(term.term(), recipeId);
        };
    }

    private SearchMatch matchAnd(SearchExpression.And and, int recipeId) {
        int score = 0;
        for (SearchExpression child : and.terms()) {
            SearchMatch match = matches(child, recipeId);
            if (!match.matched()) {
                return SearchMatch.no;
            }
            score += match.score();
        }
        return new SearchMatch(true, score);
    }

    private SearchMatch matchOr(SearchExpression.Or or, int recipeId) {
        int best = 0;
        boolean matched = false;
        for (SearchExpression child : or.terms()) {
            SearchMatch match = matches(child, recipeId);
            if (match.matched()) {
                matched = true;
                best = Math.max(best, match.score());
            }
        }
        return matched ? new SearchMatch(true, best) : SearchMatch.no;
    }

    private SearchMatch matchTerm(SearchTerm term, int recipeId) {
        RecipeDatabaseSearchDocument document = documents[recipeId];
        if (term.field() == CirrusSearchFields.contains) {
            return matchContainsVirtual(document, term);
        }
        if (term.hasAmount()) {
            return matchContentAmount(document, term);
        }
        if (isContentField(term.field())) {
            SearchMatch content = matchContentText(document, term);
            if (content.matched()) {
                return content;
            }
            return switch (term.operator()) {
                case exists -> document.present(term.field()) ? SearchMatch.yes : SearchMatch.no;
                case contains -> matchText(document, term.field(), term.value(), term.strict(), TextMode.contains);
                case exact -> matchExact(document, term);
                case wildcard -> matchWildcard(document, term.field(), term.value(), term.strict());
                default -> SearchMatch.no;
            };
        }
        return switch (term.operator()) {
            case exists -> document.present(term.field()) ? SearchMatch.yes : SearchMatch.no;
            case contains -> matchText(document, term.field(), term.value(), term.strict(), TextMode.contains);
            case exact -> matchExact(document, term);
            case wildcard -> matchWildcard(document, term.field(), term.value(), term.strict());
            case range -> matchRange(document, term.field(), term.value(), term.upperBound());
            case greaterThan -> matchCompare(document, term.field(), term.value(), value -> value > 0);
            case greaterThanOrEqual -> matchCompare(document, term.field(), term.value(), value -> value >= 0);
            case lessThan -> matchCompare(document, term.field(), term.value(), value -> value < 0);
            case lessThanOrEqual -> matchCompare(document, term.field(), term.value(), value -> value <= 0);
        };
    }

    private SearchMatch matchContainsVirtual(RecipeDatabaseSearchDocument document, SearchTerm term) {
        int best = 0;
        for (SearchField field : containsSourceFields()) {
            SearchTerm sourceTerm = new SearchTerm(
                field,
                term.operator(),
                term.value(),
                term.upperBound(),
                term.amountOperator(),
                term.amount(),
                term.amountUpperBound(),
                term.strict()
            );
            SearchMatch match = sourceTerm.hasAmount()
                    ? matchContentAmount(document, sourceTerm)
                    : isContentField(field)
                            ? matchContentText(document, sourceTerm)
                            : matchText(document, field, term.value(), term.strict(), TextMode.contains);
            if (match.matched()) {
                best = Math.max(best, match.score());
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchContentText(RecipeDatabaseSearchDocument document, SearchTerm term) {
        if (term.operator() == SearchOperator.exists) {
            return document.present(term.field()) ? SearchMatch.yes : SearchMatch.no;
        }
        String needle = term.strict() ? term.value() : normalize(term.value());
        if (needle.isBlank()) {
            return SearchMatch.yes;
        }
        int best = 0;
        for (RecipeDatabaseSearchDocument.ContentTerm entry : document.contentTerms(term.field())) {
            String value = term.strict() ? entry.value() : entry.normalizedValue();
            if (!matchesText(term.operator(), term.value(), value, needle, term.strict())) {
                continue;
            }
            best = Math.max(best, score(term.field(), value, needle));
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchContentAmount(RecipeDatabaseSearchDocument document, SearchTerm term) {
        String needle = term.strict() ? term.value() : normalize(term.value());
        int best = 0;
        for (RecipeDatabaseSearchDocument.ContentTerm entry : document.contentTerms(term.field())) {
            String value = term.strict() ? entry.value() : entry.normalizedValue();
            if (!matchesText(term.operator(), term.value(), value, needle, term.strict())) {
                continue;
            }
            if (!matchesNumber(
                term.field(),
                entry.amount(),
                term.amountOperator(),
                term.amount(),
                term.amountUpperBound()
            )) {
                continue;
            }
            best = Math.max(best, score(term.field(), value, needle) + 40);
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchText(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String rawNeedle,
        boolean strict,
        TextMode mode
    ) {
        String needle = strict ? rawNeedle : normalize(rawNeedle);
        if (needle.isBlank()) {
            return SearchMatch.yes;
        }
        int best = matchUninternedIdentity(document, field, needle, strict, mode);
        String[] values = document.rawText(field);
        byte[] sourceFieldIds = document.textSourceFieldIds(field);
        int[] normalizedIds = document.normalizedTextIds(field);
        NormalizedTextDictionary dictionary = document.normalizedDictionary();
        int entryCount = strict ? values.length : normalizedIds.length;
        for (int index = 0; index < entryCount; index++) {
            String value = strict ? values[index] : dictionary.value(normalizedIds[index]);
            boolean matched = mode == TextMode.exact ? value.equals(needle) : SearchTexts.contains(value, needle);
            if (matched) {
                SearchField scoreField = index < sourceFieldIds.length
                        ? CirrusSearchFields.set.field(sourceFieldIds[index])
                        : field;
                best = Math.max(best, score(scoreField, value, needle));
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchExact(RecipeDatabaseSearchDocument document, SearchTerm term) {
        Double numeric = tryParseNumber(term.field(), term.value());
        if (numeric != null) {
            for (double value : document.numbers(term.field())) {
                if (Double.compare(value, numeric) == 0) {
                    return new SearchMatch(true, term.field().weight() + 80);
                }
            }
        }
        return matchText(document, term.field(), term.value(), term.strict(), TextMode.exact);
    }

    private SearchMatch matchWildcard(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String pattern,
        boolean strict
    ) {
        Pattern compiled = wildcardPattern(pattern, strict);
        String[] values = document.rawText(field);
        int best = 0;
        for (String value : values) {
            if (compiled.matcher(value).find()) {
                best = Math.max(best, field.weight() + 40);
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private SearchMatch matchRange(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String left,
        String right
    ) {
        for (double value : document.numbers(field)) {
            if (matchesRange(field, value, left, right)) {
                return new SearchMatch(true, field.weight() + 40);
            }
        }
        return SearchMatch.no;
    }

    private SearchMatch matchCompare(
        RecipeDatabaseSearchDocument document,
        SearchField field,
        String raw,
        Comparison comparison
    ) {
        double expected = parseNumber(field, raw);
        for (double value : document.numbers(field)) {
            if (comparison.matches(Double.compare(value, expected))) {
                return new SearchMatch(true, field.weight() + 40);
            }
        }
        return SearchMatch.no;
    }

    private static boolean matchesText(
        SearchOperator operator,
        String rawPattern,
        String value,
        String needle,
        boolean strict
    ) {
        return switch (operator) {
            case exists -> true;
            case contains -> SearchTexts.contains(value, needle);
            case exact -> value.equals(needle);
            case wildcard -> wildcardPattern(rawPattern, strict).matcher(value).find();
            default -> false;
        };
    }

    private static boolean matchesNumber(
        SearchField field,
        double actual,
        SearchOperator operator,
        String value,
        String upperBound
    ) {
        return switch (operator) {
            case exact -> Double.compare(actual, parseNumber(field, value)) == 0;
            case range -> matchesRange(field, actual, value, upperBound);
            case greaterThan -> Double.compare(actual, parseNumber(field, value)) > 0;
            case greaterThanOrEqual -> Double.compare(actual, parseNumber(field, value)) >= 0;
            case lessThan -> Double.compare(actual, parseNumber(field, value)) < 0;
            case lessThanOrEqual -> Double.compare(actual, parseNumber(field, value)) <= 0;
            default -> false;
        };
    }

    private static boolean matchesRange(SearchField field, double value, String left, String right) {
        Double min = left.isBlank() ? null : parseNumber(field, left);
        Double max = right.isBlank() ? null : parseNumber(field, right);
        return (min == null || value >= min) && (max == null || value <= max);
    }

    private static double parseNumber(SearchField field, String raw) {
        Double value = tryParseNumber(field, raw);
        if (value == null) {
            throw new SearchParseException("Invalid numeric value " + raw, 0);
        }
        return value;
    }

    private static @Nullable Double tryParseNumber(SearchField field, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return switch (field.spec().unit()) {
                case time -> (double) UnitParser.parseTime(raw);
                case energy -> (double) UnitParser.parseEnergy(raw);
                case chance -> UnitParser.parseChance(raw);
                default -> Double.parseDouble(raw.trim());
            };
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int score(SearchField field, String value, String needle) {
        if (SearchTexts.accelerated()) {
            int idx = value.indexOf(needle);
            if (idx >= 0) {
                return scoreAtIndex(field, value, needle, idx);
            }
        }
        int score = field.weight();
        if (value.equals(needle)) {
            return score + 80;
        }
        if (value.startsWith(needle)) {
            return score + 50;
        }
        if (SearchTexts.contains(value, ":" + needle)
                || SearchTexts.contains(value, "_" + needle)
                || SearchTexts.contains(value, " " + needle)) {
            return score + 30;
        }
        return score + 10;
    }

    private FieldIndex field(SearchField field) {
        // fields registered after this engine's snapshot degrade to an empty
        // index instead of throwing
        return fields.getOrDefault(field, FieldIndex.empty());
    }

    private static boolean isContentField(SearchField field) {
        return field.contentChannel();
    }

    private static final SearchField[] containsSourceFields = {
            CirrusSearchFields.in, CirrusSearchFields.inId, CirrusSearchFields.out,
            CirrusSearchFields.outId, CirrusSearchFields.cat, CirrusSearchFields.catId,
            CirrusSearchFields.byproduct, CirrusSearchFields.byproductId
    };

    private static SearchField[] containsSourceFields() {
        return containsSourceFields;
    }

    private int[] systemCandidates(Namespace system) {
        return systems.getOrDefault(system, emptyPosting);
    }

    private int candidateSize(int @Nullable [] candidates) {
        return candidates == null ? records.size() : candidates.length;
    }

    private static void logBuildStats(
        int records,
        SearchField[] searchFields,
        FieldIndex[] fields,
        long documentsNanos,
        long fieldsNanos,
        long totalNanos
    ) {
        int indexedFields = 0;
        int scanOnlyFields = 0;
        int termCount = 0;
        int postingCount = 0;
        int fieldRecordCount = 0;
        int scanFallbackRecordCount = 0;
        for (FieldIndex field : fields) {
            if (field == null) {
                continue;
            }
            fieldRecordCount += field.fieldRecords().length;
            scanFallbackRecordCount += field.scanFallbackRecords().length;
            if (field.indexed()) {
                indexedFields++;
                termCount += field.termCount();
                postingCount += field.postingCount();
            } else {
                scanOnlyFields++;
            }
        }
        logger.info(
            "Built recipe database search index: records={}, indexedFields={}, scanOnlyFields={}, terms={}, postings={}, fieldRecords={}, scanFallbackRecords={}, postingExpansion={}, termExpansion={}, fieldRecordExpansion={}, documentsMs={}, fieldsMs={}, totalMs={}",
            records,
            indexedFields,
            scanOnlyFields,
            termCount,
            postingCount,
            fieldRecordCount,
            scanFallbackRecordCount,
            ratio(postingCount, records),
            ratio(termCount, records),
            ratio(fieldRecordCount, records),
            nanosToMillis(documentsNanos),
            nanosToMillis(fieldsNanos),
            nanosToMillis(totalNanos)
        );
        if (logger.isInfoEnabled()) {
            StringBuilder detail = new StringBuilder("Recipe database search field stats:");
            for (int index = 0; index < fields.length; index++) {
                SearchField searchField = index < searchFields.length ? searchFields[index] : null;
                FieldIndex field = fields[index];
                if (field == null
                        || field.fieldRecords().length == 0 && field.termCount() == 0 && field.postingCount() == 0) {
                    continue;
                }
                detail.append(' ').append(searchField).append('[').append(field.indexed() ? "idx" : "scan")
                        .append(" records=").append(field.fieldRecords().length).append(" terms=")
                        .append(field.termCount()).append(" postings=").append(field.postingCount())
                        .append(" fallback=").append(field.scanFallbackRecords().length).append(" exp=")
                        .append(ratio(field.postingCount(), Math.max(1, field.fieldRecords().length))).append(']');
            }
            logger.info("{}", detail);
        }
    }

    private static void logFieldBuild(
        SearchField searchField,
        @Nullable FieldIndex field,
        int records,
        long startNanos
    ) {
        if (!logger.isDebugEnabled() || field == null) {
            return;
        }
        Runtime runtime = Runtime.getRuntime();
        logger.debug(
            "Recipe database search field built: field={}, records={}, indexed={}, fieldRecords={}, terms={}, postings={}, scanFallbackRecords={}, elapsedMs={}, heapUsedMiB={}, heapCommittedMiB={}",
            searchField,
            records,
            field.indexed(),
            field.fieldRecords().length,
            field.termCount(),
            field.postingCount(),
            field.scanFallbackRecords().length,
            nanosToMillis(System.nanoTime() - startNanos),
            (runtime.totalMemory() - runtime.freeMemory()) >> 20,
            runtime.totalMemory() >> 20
        );
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    private static String ratio(int numerator, int denominator) {
        if (denominator <= 0) {
            return "0.00x";
        }
        double value = (double) numerator / (double) denominator;
        return String.format(Locale.ROOT, "%.2fx", value);
    }

    private record MetadataPostings(
        Map<Namespace, int[]> systems,
        Map<String, int[]> ownerMods,
        Map<Namespace, List<Namespace>> systemTagsBySystem,
        Map<Namespace, String @Nullable []> systemTemplateRawTags,
        int[] nonTemplateTagRecords
    ) {}

    private static MetadataPostings buildMetadataPostings(List<RecipeDatabaseRecord> records) {
        int n = records.size();
        if (n == 0) {
            return new MetadataPostings(Map.of(), Map.of(), Map.of(), Map.of(), emptyPosting);
        }
        LinkedHashMap<Namespace, Integer> sysIds = new LinkedHashMap<>();
        LinkedHashMap<Namespace, List<Namespace>> sysTags = new LinkedHashMap<>();
        LinkedHashMap<Namespace, String @Nullable []> sysTemplateRawTags = new LinkedHashMap<>();
        String @Nullable [][] sysTemplateById = new String[64][];
        LinkedHashMap<String, Integer> modIds = new LinkedHashMap<>();
        int[] recordSys = new int[n];
        int[] recordMod = new int[n];
        IntScratch nonTemplateTags = new IntScratch();
        for (int recipeId = 0; recipeId < n; recipeId++) {
            RecipeDatabaseRecord record = records.get(recipeId);
            Namespace systemId = record.recipe().systemId();
            Integer sIdObj = sysIds.get(systemId);
            int sId;
            if (sIdObj == null) {
                sId = sysIds.size();
                sysIds.put(systemId, sId);
                List<Namespace> sTags = record.systemTags();
                sysTags.put(systemId, sTags);
                if (sId >= sysTemplateById.length) {
                    sysTemplateById = Arrays.copyOf(sysTemplateById, sysTemplateById.length << 1);
                }
                String[] rawTags = record.searchDocument().rawText(CirrusSearchFields.tag);
                if (rawTags.length > 0) {
                    sysTemplateRawTags.put(systemId, rawTags);
                    sysTemplateById[sId] = rawTags;
                }
            } else {
                sId = sIdObj;
                String[] rawTags = record.searchDocument().rawText(CirrusSearchFields.tag);
                if (rawTags.length > 0 && rawTags != sysTemplateById[sId]) {
                    nonTemplateTags.add(recipeId);
                }
            }
            recordSys[recipeId] = sId;
            String ownerMod = DatabaseCategoryTree.ownerNamespace(record);
            Integer mId = modIds.get(ownerMod);
            if (mId == null) {
                mId = modIds.size();
                modIds.put(ownerMod, mId);
            }
            recordMod[recipeId] = mId;
        }
        DensePostingBuilder sysBuilder = new DensePostingBuilder(sysIds.size());
        DensePostingBuilder modBuilder = new DensePostingBuilder(modIds.size());
        for (int i = 0; i < n; i++) {
            sysBuilder.increment(recordSys[i]);
            modBuilder.increment(recordMod[i]);
        }
        sysBuilder.allocate();
        modBuilder.allocate();
        for (int recipeId = 0; recipeId < n; recipeId++) {
            sysBuilder.add(recordSys[recipeId], recipeId);
            modBuilder.add(recordMod[recipeId], recipeId);
        }
        LinkedHashMap<Namespace, int[]> sysOut = LinkedHashMap.newLinkedHashMap(sysIds.size());
        for (Map.Entry<Namespace, Integer> entry : sysIds.entrySet()) {
            sysOut.put(entry.getKey(), sysBuilder.slice(entry.getValue()));
        }
        LinkedHashMap<String, int[]> modOut = LinkedHashMap.newLinkedHashMap(modIds.size());
        for (Map.Entry<String, Integer> entry : modIds.entrySet()) {
            modOut.put(entry.getKey(), modBuilder.slice(entry.getValue()));
        }
        return new MetadataPostings(sysOut, modOut, sysTags, sysTemplateRawTags, nonTemplateTags.toArray());
    }

    private static final Comparator<RecipeDatabaseResult> resultComparator = (left, right) -> {
        int scoreCmp = Integer.compare(right.matchScore(), left.matchScore());
        if (scoreCmp != 0) {
            return scoreCmp;
        }
        int prioCmp = Integer.compare(left.databasePriority(), right.databasePriority());
        if (prioCmp != 0) {
            return prioCmp;
        }
        return Integer.compare(left.matchOrder(), right.matchOrder());
    };

    private static void sortResultArray(RecipeDatabaseResult[] results) {
        int n = results.length;
        if (n < 2) {
            return;
        }
        // O(N) stable descending counting sort when all results share one database priority
        // and are already in ascending matchOrder (the 99.9% common case).
        int firstPrio = results[0].databasePriority();
        int minScore = results[0].matchScore();
        int maxScore = minScore;
        int prevOrder = results[0].matchOrder();
        boolean uniformPrio = true;
        boolean ascendingOrder = true;
        for (int i = 1; i < n; i++) {
            RecipeDatabaseResult r = results[i];
            if (r.databasePriority() != firstPrio) {
                uniformPrio = false;
                break;
            }
            int order = r.matchOrder();
            if (order < prevOrder) {
                ascendingOrder = false;
                break;
            }
            prevOrder = order;
            int sc = r.matchScore();
            if (sc < minScore) {
                minScore = sc;
            } else if (sc > maxScore) {
                maxScore = sc;
            }
        }
        if (uniformPrio && ascendingOrder) {
            if (minScore == maxScore) {
                return;
            }
            int span = maxScore - minScore + 1;
            if (span <= 2048) {
                int[] counts = new int[span];
                for (int i = 0; i < n; i++) {
                    counts[maxScore - results[i].matchScore()]++;
                }
                int[] offsets = new int[span];
                int run = 0;
                for (int b = 0; b < span; b++) {
                    offsets[b] = run;
                    run += counts[b];
                }
                RecipeDatabaseResult[] sorted = new RecipeDatabaseResult[n];
                for (int i = 0; i < n; i++) {
                    RecipeDatabaseResult r = results[i];
                    sorted[offsets[maxScore - r.matchScore()]++] = r;
                }
                System.arraycopy(sorted, 0, results, 0, n);
                return;
            }
        }
        if (n >= parallelSortThreshold) {
            Arrays.parallelSort(results, resultComparator);
        } else {
            Arrays.sort(results, resultComparator);
        }
    }

    private static int[] bitSetToSortedArray(BitSet bits) {
        int card = bits.cardinality();
        if (card == 0) {
            return emptyPosting;
        }
        int[] out = new int[card];
        long[] words = bits.toLongArray();
        int idx = 0;
        for (int w = 0; w < words.length; w++) {
            long word = words[w];
            int base = w << 6;
            while (word != 0L) {
                out[idx++] = base + Long.numberOfTrailingZeros(word);
                word &= word - 1L;
            }
        }
        return out;
    }

    private static int[] intersect(int[] left, int[] right) {
        if (left.length == 0 || right.length == 0) {
            return emptyPosting;
        }
        // Galloping binary-search intersection when one posting is much smaller than the other
        if (left.length * 12 < right.length) {
            return intersectGalloping(left, right);
        }
        if (right.length * 12 < left.length) {
            return intersectGalloping(right, left);
        }
        int[] out = new int[Math.min(left.length, right.length)];
        int i = 0;
        int j = 0;
        int count = 0;
        while (i < left.length && j < right.length) {
            int a = left[i];
            int b = right[j];
            if (a == b) {
                out[count++] = a;
                i++;
                j++;
            } else if (a < b) {
                i++;
            } else {
                j++;
            }
        }
        return count == 0 ? emptyPosting : count == out.length ? out : Arrays.copyOf(out, count);
    }

    private static int[] intersectGalloping(int[] small, int[] large) {
        int[] out = new int[small.length];
        int count = 0;
        int pos = 0;
        int largeLen = large.length;
        for (int i = 0; i < small.length && pos < largeLen; i++) {
            int target = small[i];
            if (large[pos] == target) {
                out[count++] = target;
                pos++;
                continue;
            }
            if (large[pos] > target) {
                continue;
            }
            int step = 1;
            int hi = pos + step;
            while (hi < largeLen && large[hi] < target) {
                pos = hi;
                step <<= 1;
                hi = pos + step;
            }
            int found = Arrays.binarySearch(large, pos, Math.min(hi + 1, largeLen), target);
            if (found >= 0) {
                out[count++] = target;
                pos = found + 1;
            } else {
                pos = -(found + 1);
            }
        }
        return count == 0 ? emptyPosting : count == out.length ? out : Arrays.copyOf(out, count);
    }

    private static int[] union(int[] left, int[] right) {
        if (left.length == 0) {
            return right;
        }
        if (right.length == 0) {
            return left;
        }
        int[] out = new int[left.length + right.length];
        int i = 0;
        int j = 0;
        int count = 0;
        while (i < left.length || j < right.length) {
            int next;
            if (j >= right.length || i < left.length && left[i] < right[j]) {
                next = left[i++];
            } else if (i >= left.length || right[j] < left[i]) {
                next = right[j++];
            } else {
                next = left[i];
                i++;
                j++;
            }
            if (count == 0 || out[count - 1] != next) {
                out[count++] = next;
            }
        }
        return count == 0 ? emptyPosting : Arrays.copyOf(out, count);
    }

    private static int[] andNot(int[] left, int[] right) {
        if (left.length == 0 || right.length == 0) {
            return left;
        }
        int[] out = new int[left.length];
        int i = 0;
        int j = 0;
        int count = 0;
        while (i < left.length) {
            int a = left[i++];
            while (j < right.length && right[j] < a) {
                j++;
            }
            if (j >= right.length || right[j] != a) {
                out[count++] = a;
            }
        }
        return count == left.length ? left : count == 0 ? emptyPosting : Arrays.copyOf(out, count);
    }

    private static String normalize(String value) {
        return value == null ? "" : SearchTexts.normalize(value);
    }

    private static String longestWildcardLiteral(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return "";
        }
        String best = "";
        StringBuilder current = new StringBuilder();
        for (int index = 0; index < pattern.length(); index++) {
            char c = pattern.charAt(index);
            if (c == '*' || c == '?') {
                if (current.length() > best.length()) {
                    best = current.toString();
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        return current.length() > best.length() ? current.toString() : best;
    }

    private static Pattern wildcardPattern(String pattern, boolean strict) {
        int flags = strict ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        StringBuilder regex = new StringBuilder();
        for (int index = 0; index < pattern.length(); index++) {
            char c = pattern.charAt(index);
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(Character.toString(c)));
            }
        }
        return Pattern.compile(regex.toString(), flags);
    }

    private enum TextMode {
        contains, exact
    }

    private interface Comparison {
        boolean matches(int comparison);
    }

    private static final class FieldIndex {
        // Below 32k terms, precomputed 64-bit termCharMasks + String.indexOf takes <0.15ms cold
        // with zero trigram build overhead; above 32k terms, a trigram CSR pays off immediately.
        private static final int gramIndexMinTerms = 32_768;
        private final int[] fieldRecords;
        private final int[] scanFallbackRecords;
        private final String[] terms;
        private final long @Nullable [] termCharMasks;
        private final int @Nullable [] termNormIds;
        private final int sharedDictSize;
        private volatile @Nullable TermIdMap termIds;
        private final EncodedPostings postings;
        private final List<String> textCandidates;
        private final boolean indexed;
        private final int postingCount;
        private final int recordCount;
        private final @Nullable ContainsCache containsCache;
        private volatile @Nullable TokenDictionary tokenDictionary;
        private volatile @Nullable TermGramIndex gramIndex;

        private FieldIndex(
            int[] fieldRecords,
            int[] scanFallbackRecords,
            String[] terms,
            @Nullable TermIdMap termIds,
            EncodedPostings postings,
            List<String> textCandidates,
            boolean indexed,
            int postingCount
        ) {
            this(fieldRecords, scanFallbackRecords, terms, null, null, 0, termIds, postings, textCandidates, indexed, postingCount, 0);
        }

        private FieldIndex(
            int[] fieldRecords,
            int[] scanFallbackRecords,
            String[] terms,
            @Nullable TermIdMap termIds,
            EncodedPostings postings,
            List<String> textCandidates,
            boolean indexed,
            int postingCount,
            int recordCount
        ) {
            this(fieldRecords, scanFallbackRecords, terms, null, null, 0, termIds, postings, textCandidates, indexed, postingCount, recordCount);
        }

        private FieldIndex(
            int[] fieldRecords,
            int[] scanFallbackRecords,
            String[] terms,
            long @Nullable [] termCharMasks,
            int @Nullable [] termNormIds,
            int sharedDictSize,
            @Nullable TermIdMap termIds,
            EncodedPostings postings,
            List<String> textCandidates,
            boolean indexed,
            int postingCount,
            int recordCount
        ) {
            this.fieldRecords = fieldRecords;
            this.scanFallbackRecords = scanFallbackRecords;
            this.terms = terms;
            this.termCharMasks = termCharMasks;
            this.termNormIds = termNormIds;
            this.sharedDictSize = sharedDictSize;
            this.termIds = termIds;
            this.postings = postings;
            this.textCandidates = textCandidates;
            this.indexed = indexed;
            this.postingCount = postingCount;
            this.recordCount = recordCount;
            this.containsCache = indexed ? new ContainsCache() : null;
        }

        private static FieldIndex empty() {
            return new FieldIndex(
                emptyPosting,
                emptyPosting,
                new String[0],
                TermIdMap.emptyValue,
                EncodedPostings.empty,
                List.of(),
                false,
                0,
                0
            );
        }

        private static FieldIndex buildSinglePass(
            RecipeDatabaseSearchDocument[] documents,
            SearchField field,
            @Nullable NormalizedTextDictionary sharedDictionary,
            int[] allRecipeIds
        ) {
            if (field == CirrusSearchFields.contains) {
                return empty();
            }
            if (!shouldBuildPostingIndex(field)) {
                return buildScanOnly(documents, field);
            }
            int documentPostingBudget = documentPostingBudget(documents.length);
            FieldAccumulator accumulator = new FieldAccumulator(documentPostingBudget, sharedDictionary, allRecipeIds);
            for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                accumulator.addDocument(recipeId, documents[recipeId], field);
            }
            return accumulator.freeze(documents, field);
        }

        private static FieldIndex build(
            RecipeDatabaseSearchDocument[] documents,
            SearchField field,
            @Nullable NormalizedTextDictionary sharedDictionary
        ) {
            return build(documents, field, sharedDictionary, null, 0);
        }

        private static FieldIndex build(
            RecipeDatabaseSearchDocument[] documents,
            SearchField field,
            @Nullable NormalizedTextDictionary sharedDictionary,
            @Nullable ExecutorService sharedExecutor,
            int sharedWorkers
        ) {
            if (field == CirrusSearchFields.contains) {
                return empty();
            }
            if (!shouldBuildPostingIndex(field)) {
                return buildScanOnly(documents, field);
            }
            int documentPostingBudget = documentPostingBudget(documents.length);
            if (documents.length >= parallelThreshold) {
                return buildParallel(documents, field, sharedDictionary, documentPostingBudget, sharedExecutor, sharedWorkers);
            }
            FieldAccumulator accumulator = new FieldAccumulator(documentPostingBudget, sharedDictionary);
            for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                RecipeDatabaseSearchDocument document = documents[recipeId];
                accumulator.addDocument(recipeId, document, field);
            }
            return accumulator.freeze(documents, field);
        }

        private static FieldIndex buildParallel(
            RecipeDatabaseSearchDocument[] documents,
            SearchField field,
            @Nullable NormalizedTextDictionary sharedDictionary,
            int documentPostingBudget,
            @Nullable ExecutorService sharedExecutor,
            int sharedWorkers
        ) {
            int total = documents.length;
            int workers = sharedExecutor == null
                    ? Math.min(total, Math.max(1, Runtime.getRuntime().availableProcessors() - 1))
                    : Math.max(1, Math.min(total, sharedWorkers));
            if (workers <= 1 || total < workers * 2) {
                FieldAccumulator accumulator = new FieldAccumulator(documentPostingBudget, sharedDictionary);
                for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                    accumulator.addDocument(recipeId, documents[recipeId], field);
                }
                return accumulator.freeze(documents, field);
            }

            int chunkSize = Math.max(512, Math.min(4096, (total + workers * 8 - 1) / (workers * 8)));
            int chunkCount = (total + chunkSize - 1) / chunkSize;
            LocalFieldAccumulator[] locals = new LocalFieldAccumulator[chunkCount];
            AtomicInteger nextChunk = new AtomicInteger();
            ExecutorService executor = sharedExecutor == null
                    ? Executors.newFixedThreadPool(workers, daemonThreadFactory("cirrus-db-search-" + field + "-"))
                    : sharedExecutor;
            try {
                ArrayList<Future<?>> futures = new ArrayList<>(workers);
                for (int worker = 0; worker < workers; worker++) {
                    futures.add(executor.submit(() -> {
                        while (true) {
                            int chunk = nextChunk.getAndIncrement();
                            if (chunk >= chunkCount) {
                                return;
                            }
                            int from = chunk * chunkSize;
                            int to = Math.min(total, from + chunkSize);
                            LocalFieldAccumulator local = new LocalFieldAccumulator(documentPostingBudget);
                            for (int recipeId = from; recipeId < to; recipeId++) {
                                local.addDocument(recipeId, documents[recipeId], field);
                            }
                            locals[chunk] = local;
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                    "Interrupted while building recipe database search field: " + field,
                    exception
                );
            } catch (ExecutionException exception) {
                throw new IllegalStateException(
                    "Failed to build recipe database search field: " + field,
                    exception.getCause()
                );
            } finally {
                if (sharedExecutor == null) {
                    executor.shutdown();
                }
            }
            return mergeLocals(locals, field, documents.length);
        }

        private static FieldIndex mergeLocals(LocalFieldAccumulator[] locals, SearchField field, int recordCount) {
            FieldDictionary dictionary = new FieldDictionary();
            LinkedHashSet<String> textCandidates = new LinkedHashSet<>();
            IntScratch fieldRecords = new IntScratch();
            IntScratch scanFallbackRecords = new IntScratch();
            DensePostingBuilder postings = new DensePostingBuilder(0);

            for (int chunk = 0; chunk < locals.length; chunk++) {
                LocalFieldAccumulator local = locals[chunk];
                if (local == null) {
                    continue;
                }
                fieldRecords.addAll(local.fieldRecords);
                scanFallbackRecords.addAll(local.scanFallbackRecords);
                for (String candidate : local.textCandidates) {
                    if (textCandidates.size() >= textCandidateLimit) {
                        break;
                    }
                    textCandidates.add(candidate);
                }
                for (Map.Entry<String, LocalPostingList> entry : local.postingsByTerm.entrySet()) {
                    int termId = dictionary.idFor(entry.getKey());
                    postings.incrementBy(termId, entry.getValue().size());
                }
            }

            postings.resize(dictionary.size());
            postings.allocate();
            for (int chunk = 0; chunk < locals.length; chunk++) {
                LocalFieldAccumulator local = locals[chunk];
                if (local == null) {
                    continue;
                }
                for (Map.Entry<String, LocalPostingList> entry : local.postingsByTerm.entrySet()) {
                    int termId = dictionary.existingId(entry.getKey());
                    LocalPostingList recipeIds = entry.getValue();
                    for (int index = 0; index < recipeIds.size(); index++) {
                        postings.add(termId, recipeIds.get(index));
                    }
                }
            }

            return new FieldIndex(
                fieldRecords.toArray(),
                scanFallbackRecords.toArray(),
                dictionary.terms(),
                dictionary.idMap(),
                postings.freeze(),
                List.copyOf(textCandidates),
                true,
                postings.postingCount(),
                recordCount
            );
        }

        private static FieldIndex buildScanOnly(RecipeDatabaseSearchDocument[] documents, SearchField field) {
            IntScratch fieldRecords = new IntScratch();
            for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                if (documents[recipeId].present(field)) {
                    fieldRecords.add(recipeId);
                }
            }
            return new FieldIndex(
                fieldRecords.toArray(),
                emptyPosting,
                new String[0],
                TermIdMap.emptyValue,
                EncodedPostings.empty,
                List.of(),
                false,
                0
            );
        }

        private static FieldIndex scanOnly(int[] fieldRecords) {
            return new FieldIndex(
                fieldRecords,
                emptyPosting,
                new String[0],
                TermIdMap.emptyValue,
                EncodedPostings.empty,
                List.of(),
                false,
                0
            );
        }

        private static final Set<SearchField> postingFields = Set.of(
            // bare search-box words parse to `text`; without postings every
            // keystroke linearly matched all records
            CirrusSearchFields.mod,
            CirrusSearchFields.system,
            CirrusSearchFields.db,
            CirrusSearchFields.machine,
            CirrusSearchFields.text,
            CirrusSearchFields.in,
            CirrusSearchFields.inId,
            CirrusSearchFields.out,
            CirrusSearchFields.outId,
            CirrusSearchFields.cat,
            CirrusSearchFields.catId,
            CirrusSearchFields.byproduct,
            CirrusSearchFields.byproductId
        );

        private static boolean shouldBuildPostingIndex(SearchField field) {
            return !field.numeric() && postingFields.contains(field);
        }

        private int[] fieldRecords() {
            return fieldRecords;
        }

        private int[] scanFallbackRecords() {
            return scanFallbackRecords;
        }

        private boolean indexed() {
            return indexed;
        }

        private int termCount() {
            return terms.length;
        }

        private int postingCount() {
            return postingCount;
        }

        private List<String> textCandidates() {
            return textCandidates;
        }

        private TermIdMap ensureTermIds() {
            TermIdMap map = termIds;
            if (map == null) {
                synchronized (this) {
                    map = termIds;
                    if (map == null) {
                        if (terms.length == 0) {
                            map = TermIdMap.emptyValue;
                        } else {
                            map = new TermIdMap(terms.length);
                            for (int i = 0; i < terms.length; i++) {
                                map.putIfAbsent(terms[i], i);
                            }
                        }
                        termIds = map;
                    }
                }
            }
            return map;
        }

        private @Nullable TermGramIndex ensureGramIndex() {
            if (!indexed || terms.length < gramIndexMinTerms) {
                return null;
            }
            TermGramIndex index = gramIndex;
            if (index == null) {
                synchronized (this) {
                    index = gramIndex;
                    if (index == null) {
                        index = TermGramIndex.build(terms);
                        gramIndex = index;
                    }
                }
            }
            return index;
        }

        private int @Nullable [] exact(String value) {
            if (!indexed) {
                return null;
            }
            int termId = ensureTermIds().getOrDefault(value, -1);
            return termId < 0 ? emptyPosting : postings.slice(termId);
        }

        private int @Nullable [] contains(String needle) {
            ContainsCache cache = containsCache;
            if (!indexed || cache == null) {
                return null;
            }
            TermGramIndex grams = SearchTexts.accelerated() && terms.length >= gramIndexMinTerms
                    ? ensureGramIndex()
                    : null;
            return cache.getOrCompute(needle, terms, termCharMasks, termNormIds, sharedDictSize, postings, recordCount, grams);
        }

        private byte @Nullable [] cachedBonusByNormId(String needle) {
            ContainsCache cache = containsCache;
            return cache == null ? null : cache.bonusByNormId(needle);
        }

        private boolean containsCached(String needle) {
            ContainsCache cache = containsCache;
            return cache != null && cache.hasExactEntry(needle);
        }

        private TokenDictionary tokenDictionary() {
            TokenDictionary dictionary = tokenDictionary;
            if (dictionary == null) {
                synchronized (this) {
                    dictionary = tokenDictionary;
                    if (dictionary == null) {
                        dictionary = TokenDictionary.build(terms, postings);
                        tokenDictionary = dictionary;
                    }
                }
            }
            return dictionary;
        }

        private List<SearchSuggestionValue> tokenSuggestions(String prefix, int limit) {
            if (!indexed || prefix.isEmpty()) {
                return List.of();
            }
            if (SearchTexts.accelerated()) {
                return tokenDictionary().suggest(prefix, limit);
            }
            LinkedHashMap<String, Integer> merged = new LinkedHashMap<>();
            for (int termId = 0; termId < terms.length; termId++) {
                String term = terms[termId];
                if (!TokenDictionary.containsCjk(term) || !SearchTexts.contains(term, prefix)) {
                    continue;
                }
                int volume = postings.volume(termId);
                if (volume > 0) {
                    merged.merge(term, volume, Math::max);
                }
            }
            for (SearchSuggestionValue tokenMatch : tokenDictionary().suggest(prefix, limit)) {
                merged.merge(tokenMatch.value(), tokenMatch.count(), Math::max);
            }
            if (merged.isEmpty()) {
                return List.of();
            }
            ArrayList<SearchSuggestionValue> matches = new ArrayList<>(merged.size());
            for (Map.Entry<String, Integer> entry : merged.entrySet()) {
                matches.add(new SearchSuggestionValue(entry.getKey(), entry.getValue()));
            }
            matches.sort(Comparator.comparingInt(SearchSuggestionValue::count).reversed().thenComparing(SearchSuggestionValue::value));
            return matches.size() <= limit ? List.copyOf(matches) : List.copyOf(matches.subList(0, limit));
        }

        private static int documentPostingBudget(int documentCount) {
            return Math.max(2048, Math.max(1, documentCount / 16));
        }

    }

    /**
     * Per-field word dictionary for value completion: distinct tokens of the
     * field's terms with aggregate postings volume, plus a sorted token array
     * for prefix ranges. Built lazily (or pre-warmed at index build).
     */
    private static final class TokenDictionary {
        private final String[] sortedTokens;
        private final int[] counts;

        private TokenDictionary(String[] sortedTokens, int[] counts) {
            this.sortedTokens = sortedTokens;
            this.counts = counts;
        }

        private static boolean isCjk(char c) {
            return c >= 0x2E80 && c <= 0x9FFF || c >= 0x3400 && c <= 0x4DBF || c >= 0xF900 && c <= 0xFAFF;
        }

        private static boolean containsCjk(String value) {
            for (int i = 0; i < value.length(); i++) {
                if (isCjk(value.charAt(i))) {
                    return true;
                }
            }
            return false;
        }

        private static TokenDictionary build(String[] terms, EncodedPostings postings) {
            TermIdMap tokenCounts = new TermIdMap(Math.max(16, terms.length));
            for (int termId = 0; termId < terms.length; termId++) {
                int volume = postings.volume(termId);
                if (volume <= 0) {
                    continue;
                }
                for (String token : SearchTexts.tokenize(terms[termId])) {
                    if (token.length() < 2 && !isCjk(token.charAt(0))) {
                        continue; // single latin letters flood completion
                    }
                    tokenCounts.addTo(token, volume);
                }
            }
            String[] sortedTokens = tokenCounts.keysArray();
            Arrays.sort(sortedTokens);
            int[] counts = new int[sortedTokens.length];
            for (int index = 0; index < sortedTokens.length; index++) {
                counts[index] = tokenCounts.getOrDefault(sortedTokens[index], 0);
            }
            return new TokenDictionary(sortedTokens, counts);
        }

        private List<SearchSuggestionValue> suggest(String prefix, int limit) {
            int low = Arrays.binarySearch(sortedTokens, prefix);
            int start = low >= 0 ? low : -(low + 1);
            ArrayList<SearchSuggestionValue> matches = new ArrayList<>();
            for (int index = start; index < sortedTokens.length; index++) {
                if (!sortedTokens[index].startsWith(prefix)) {
                    break;
                }
                matches.add(new SearchSuggestionValue(sortedTokens[index], counts[index]));
            }
            if (matches.size() > limit) {
                matches.sort(Comparator.comparingInt(SearchSuggestionValue::count).reversed());
                matches.subList(limit, matches.size()).clear();
            }
            return List.copyOf(matches);
        }
    }

    /**
     * Compact trigram CSR + 64-bit character-presence mask index over a field's
     * dictionary {@code terms[]}. Used exclusively as a zero-false-negative
     * candidate pre-filter before exact {@code String.indexOf} verification when
     * {@link SearchTexts#accelerated()} is true.
     */
    private static final class TermGramIndex {
        private static final int bucketCount = 1 << 14;
        private static final int bucketMask = bucketCount - 1;

        private final long[] termCharMasks;
        private final int[] trigramOffsets;
        private final int[] trigramTermIds;

        private TermGramIndex(long[] termCharMasks, int[] trigramOffsets, int[] trigramTermIds) {
            this.termCharMasks = termCharMasks;
            this.trigramOffsets = trigramOffsets;
            this.trigramTermIds = trigramTermIds;
        }

        private static TermGramIndex build(String[] terms) {
            // Sequential build avoids nested ForkJoinPool.future.get() starvation when
            // invoked from inside parallelAll(containsSourceFields).
            long[] masks = new long[terms.length];
            return buildSequential(terms, masks);
        }

        private static TermGramIndex buildSequential(String[] terms, long[] masks) {
            int n = terms.length;
            int[] counts = new int[bucketCount];
            int[] seenStamp = new int[bucketCount];
            for (int termId = 0; termId < n; termId++) {
                String term = terms[termId];
                int len = term.length();
                masks[termId] = charMask(term);
                if (len < 3) {
                    continue;
                }
                int stamp = termId + 1;
                for (int i = 0; i <= len - 3; i++) {
                    int b = trigramBucket(term.charAt(i), term.charAt(i + 1), term.charAt(i + 2));
                    if (seenStamp[b] != stamp) {
                        seenStamp[b] = stamp;
                        counts[b]++;
                    }
                }
            }
            int[] offsets = new int[bucketCount + 1];
            for (int b = 0; b < bucketCount; b++) {
                offsets[b + 1] = offsets[b] + counts[b];
            }
            int[] cursor = Arrays.copyOf(offsets, bucketCount);
            int[] data = new int[offsets[bucketCount]];
            Arrays.fill(seenStamp, 0);
            for (int termId = 0; termId < n; termId++) {
                String term = terms[termId];
                int len = term.length();
                if (len < 3) {
                    continue;
                }
                int stamp = termId + 1;
                for (int i = 0; i <= len - 3; i++) {
                    int b = trigramBucket(term.charAt(i), term.charAt(i + 1), term.charAt(i + 2));
                    if (seenStamp[b] != stamp) {
                        seenStamp[b] = stamp;
                        data[cursor[b]++] = termId;
                    }
                }
            }
            return new TermGramIndex(masks, offsets, data);
        }

        private int @Nullable [] trigramCandidates(String needle) {
            int len = needle.length();
            if (len < 3) {
                return null;
            }
            int trigramCount = len - 2;
            int[] buckets = new int[trigramCount];
            int[] sizes = new int[trigramCount];
            int unique = 0;
            for (int i = 0; i < trigramCount; i++) {
                int b = trigramBucket(needle.charAt(i), needle.charAt(i + 1), needle.charAt(i + 2));
                int sz = trigramOffsets[b + 1] - trigramOffsets[b];
                if (sz == 0) {
                    return emptyPosting;
                }
                boolean dup = false;
                for (int j = 0; j < unique; j++) {
                    if (buckets[j] == b) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    buckets[unique] = b;
                    sizes[unique] = sz;
                    unique++;
                }
            }
            // Insertion-sort up to the rarest 3 buckets
            for (int i = 1; i < unique; i++) {
                int b = buckets[i];
                int sz = sizes[i];
                int j = i - 1;
                while (j >= 0 && sizes[j] > sz) {
                    buckets[j + 1] = buckets[j];
                    sizes[j + 1] = sizes[j];
                    j--;
                }
                buckets[j + 1] = b;
                sizes[j + 1] = sz;
            }
            int b0 = buckets[0];
            int[] current = Arrays.copyOfRange(trigramTermIds, trigramOffsets[b0], trigramOffsets[b0 + 1]);
            int intersectLimit = Math.min(unique, 3);
            for (int k = 1; k < intersectLimit && current.length > 0; k++) {
                int bk = buckets[k];
                current = intersectSlice(current, trigramTermIds, trigramOffsets[bk], trigramOffsets[bk + 1]);
            }
            return current;
        }

        private static int[] intersectSlice(int[] small, int[] data, int from, int to) {
            int largeLen = to - from;
            if (small.length == 0 || largeLen <= 0) {
                return emptyPosting;
            }
            int[] out = new int[Math.min(small.length, largeLen)];
            int count = 0;
            if (small.length * 12 < largeLen) {
                int pos = from;
                for (int i = 0; i < small.length && pos < to; i++) {
                    int target = small[i];
                    if (data[pos] == target) {
                        out[count++] = target;
                        pos++;
                        continue;
                    }
                    if (data[pos] > target) {
                        continue;
                    }
                    int step = 1;
                    int hi = pos + step;
                    while (hi < to && data[hi] < target) {
                        pos = hi;
                        step <<= 1;
                        hi = pos + step;
                    }
                    int found = Arrays.binarySearch(data, pos, Math.min(hi + 1, to), target);
                    if (found >= 0) {
                        out[count++] = target;
                        pos = found + 1;
                    } else {
                        pos = -(found + 1);
                    }
                }
            } else {
                int i = 0;
                int j = from;
                while (i < small.length && j < to) {
                    int a = small[i];
                    int b = data[j];
                    if (a == b) {
                        out[count++] = a;
                        i++;
                        j++;
                    } else if (a < b) {
                        i++;
                    } else {
                        j++;
                    }
                }
            }
            return count == 0 ? emptyPosting : count == out.length ? out : Arrays.copyOf(out, count);
        }

        private static int trigramBucket(char c0, char c1, char c2) {
            int h = (c0 * 31 + c1) * 31 + c2;
            h ^= (h >>> 14);
            return h & bucketMask;
        }

        private static long charMask(String text) {
            long mask = 0L;
            for (int i = 0, len = text.length(); i < len; i++) {
                mask |= (1L << (text.charAt(i) & 63));
            }
            return mask;
        }
    }

    /**
     * Per-field LRU for {@code contains} lookups. Typing extends needles one
     * character at a time, and every term containing a longer needle also
     * contains its prefix, so a cached prefix entry narrows the dictionary
     * scan to its own term subset: forward typing becomes incremental and
     * backspacing hits the exact entry. Cold multi-character needles use the
     * field's {@link TermGramIndex} to prune the dictionary scan by 50-500x.
     */
    private static final class ContainsCache {
        private static final int entryLimit = 64;
        private static final long intsBudget = 1_500_000L;

        private final LinkedHashMap<String, CachedContains> entries = new LinkedHashMap<>(16, 0.75f, true);
        private long cachedInts;

        private synchronized boolean hasExactEntry(String needle) {
            return entries.get(needle) != null;
        }

        private synchronized byte @Nullable [] bonusByNormId(String needle) {
            CachedContains hit = entries.get(needle);
            return hit == null ? null : hit.bonusByNormId();
        }

        private synchronized int[] getOrCompute(
            String needle,
            String[] terms,
            long @Nullable [] precomputedMasks,
            int @Nullable [] termNormIds,
            int sharedDictSize,
            EncodedPostings postings,
            int recordCount,
            @Nullable TermGramIndex gramIndex
        ) {
            boolean accelerated = SearchTexts.accelerated();
            if (accelerated) {
                CachedContains hit = entries.get(needle);
                if (hit != null) {
                    return hit.posting();
                }
            }
            int[] prefixTermIds = accelerated ? longestCachedPrefixTermIds(needle) : null;
            int[] gramCandidates = accelerated && gramIndex != null && needle.length() >= 3
                    ? gramIndex.trigramCandidates(needle)
                    : null;
            int[] candidateTermIds;
            if (prefixTermIds != null && gramCandidates != null) {
                candidateTermIds = prefixTermIds.length <= gramCandidates.length ? prefixTermIds : gramCandidates;
            } else if (gramCandidates != null) {
                candidateTermIds = gramCandidates;
            } else {
                candidateTermIds = prefixTermIds;
            }
            long[] masks = gramIndex != null ? gramIndex.termCharMasks : precomputedMasks;

            IntScratch matchedTermIds = new IntScratch();
            if (candidateTermIds != null) {
                if (accelerated) {
                    long needleMask = masks != null ? TermGramIndex.charMask(needle) : 0L;
                    for (int index = 0; index < candidateTermIds.length; index++) {
                        int termId = candidateTermIds[index];
                        if (masks != null && (masks[termId] & needleMask) != needleMask) {
                            continue;
                        }
                        if (terms[termId].indexOf(needle) >= 0) {
                            matchedTermIds.add(termId);
                        }
                    }
                } else {
                    for (int index = 0; index < candidateTermIds.length; index++) {
                        int termId = candidateTermIds[index];
                        if (SearchTexts.contains(terms[termId], needle)) {
                            matchedTermIds.add(termId);
                        }
                    }
                }
            } else if (accelerated && masks != null) {
                long needleMask = TermGramIndex.charMask(needle);
                for (int termId = 0; termId < terms.length; termId++) {
                    if ((masks[termId] & needleMask) == needleMask && terms[termId].indexOf(needle) >= 0) {
                        matchedTermIds.add(termId);
                    }
                }
            } else {
                for (int termId = 0; termId < terms.length; termId++) {
                    if (SearchTexts.contains(terms[termId], needle)) {
                        matchedTermIds.add(termId);
                    }
                }
            }

            int[] posting = materializePostingFromMatchedTerms(matchedTermIds, postings, recordCount);
            if (!accelerated) {
                return posting;
            }
            int[] termIds = matchedTermIds.toArray();
            byte @Nullable [] bonusTable = null;
            if (termNormIds != null && sharedDictSize > 0 && sharedDictSize <= 65_536 && posting.length >= 64) {
                bonusTable = new byte[sharedDictSize];
                for (int termId : termIds) {
                    int nid = termNormIds[termId];
                    if (nid >= 0 && nid < sharedDictSize) {
                        String val = terms[termId];
                        int idx = val.indexOf(needle);
                        if (idx >= 0) {
                            bonusTable[nid] = (byte) scoreBonusAtIndex(val, needle, idx);
                        }
                    }
                }
            }
            entries.put(needle, new CachedContains(termIds, posting, bonusTable));
            cachedInts += termIds.length + posting.length + (bonusTable == null ? 0 : bonusTable.length / 4);
            while (entries.size() > entryLimit || cachedInts > intsBudget && entries.size() > 1) {
                var eldest = entries.values().iterator();
                CachedContains evicted = eldest.next();
                eldest.remove();
                cachedInts -= evicted.termIds().length
                        + evicted.posting().length
                        + (evicted.bonusByNormId() == null ? 0 : evicted.bonusByNormId().length / 4);
            }
            return posting;
        }

        private static int scoreBonusAtIndex(String value, String needle, int firstIdx) {
            if (firstIdx == 0) {
                return value.length() == needle.length() ? 80 : 50;
            }
            int pos = firstIdx;
            while (pos > 0) {
                char prev = value.charAt(pos - 1);
                if (prev == ':' || prev == '_' || prev == ' ') {
                    return 30;
                }
                pos = value.indexOf(needle, pos + 1);
            }
            return 10;
        }

        private static int[] materializePostingFromMatchedTerms(
            IntScratch matchedTermIds,
            EncodedPostings postings,
            int recordCount
        ) {
            int matchedCount = matchedTermIds.size();
            if (matchedCount == 0) {
                return emptyPosting;
            }
            if (matchedCount == 1) {
                return postings.slice(matchedTermIds.get(0));
            }
            if (matchedCount == 2) {
                int t0 = matchedTermIds.get(0);
                int t1 = matchedTermIds.get(1);
                if (postings.volume(t0) + postings.volume(t1) <= 512) {
                    return union(postings.slice(t0), postings.slice(t1));
                }
            }
            BitSet matchedRecords = new BitSet(recordCount);
            for (int i = 0; i < matchedCount; i++) {
                postings.setBits(matchedTermIds.get(i), matchedRecords);
            }
            return bitSetToSortedArray(matchedRecords);
        }

        private int @Nullable [] longestCachedPrefixTermIds(String needle) {
            for (int length = needle.length() - 1; length > 0; length--) {
                CachedContains candidate = entries.get(needle.substring(0, length));
                if (candidate != null) {
                    return candidate.termIds();
                }
            }
            return null;
        }
    }

    private record CachedContains(int[] termIds, int[] posting, byte @Nullable [] bonusByNormId) {}

    private static final class FieldAccumulator {
        private static final int invalidTerm = -1;
        private final @Nullable FieldDictionary dictionary;
        private final LinkedHashSet<String> textCandidates = new LinkedHashSet<>();
        private final int @Nullable [] allRecipeIds;
        private int fieldRecordCount;
        private final IntScratch scanFallbackRecords = new IntScratch();
        private final BitSet scanFallbackDocuments = new BitSet();
        private final DensePostingBuilder postings;
        private final IntScratch uniqueScratch = new IntScratch();
        private final int documentPostingBudget;
        private final @Nullable NormalizedTextDictionary sharedDictionary;
        private final String @Nullable [] sharedFrozen;
        private final int @Nullable [] normToTermIdPlus1;
        private String[] directTerms;
        private int[] directTermNormIds;
        private int[] directCounts;
        private int directTermCount;

        private FieldAccumulator(int documentPostingBudget, @Nullable NormalizedTextDictionary sharedDictionary) {
            this(documentPostingBudget, sharedDictionary, null);
        }

        private FieldAccumulator(
            int documentPostingBudget,
            @Nullable NormalizedTextDictionary sharedDictionary,
            int @Nullable [] allRecipeIds
        ) {
            this.documentPostingBudget = Math.max(1, documentPostingBudget);
            this.sharedDictionary = sharedDictionary;
            this.allRecipeIds = allRecipeIds;
            String[] frozen = sharedDictionary != null ? sharedDictionary.frozenValues() : null;
            this.sharedFrozen = frozen;
            if (sharedDictionary != null && frozen != null) {
                this.dictionary = null;
                this.normToTermIdPlus1 = new int[frozen.length];
                int initCap = Math.min(Math.max(64, frozen.length / 4), 65_536);
                this.directTerms = new String[initCap];
                this.directTermNormIds = new int[initCap];
                this.directCounts = new int[initCap];
                this.postings = new DensePostingBuilder(0);
            } else {
                this.dictionary = new FieldDictionary();
                this.normToTermIdPlus1 = sharedDictionary != null ? new int[sharedDictionary.size()] : null;
                this.directTerms = new String[0];
                this.directTermNormIds = emptyPosting;
                this.directCounts = emptyPosting;
                this.postings = new DensePostingBuilder(0);
            }
        }

        private void addDocument(int recipeId, RecipeDatabaseSearchDocument document, SearchField field) {
            int[] normalizedIds = document.normalizedTextIds(field);
            if (normalizedIds.length > 0) {
                String[] raw = document.rawText(field);
                NormalizedTextDictionary docTexts = document.normalizedDictionary();
                if (usesScanFallback(recipeId, raw, normalizedIds.length)) {
                    if (document.present(field)) {
                        fieldRecordCount++;
                    }
                    return;
                }
                int[] directMap = normToTermIdPlus1;
                String[] frozen = sharedFrozen;
                if (directMap != null && frozen != null && docTexts == sharedDictionary) {
                    boolean collectCandidates = textCandidates.size() < textCandidateLimit;
                    for (int index = 0; index < normalizedIds.length; index++) {
                        if (collectCandidates) {
                            textCandidates.add(raw[index]);
                            if (textCandidates.size() >= textCandidateLimit) {
                                collectCandidates = false;
                            }
                        }
                        int normId = normalizedIds[index];
                        int encoded = directMap[normId];
                        if (encoded == 0) {
                            String term = frozen[normId];
                            if (term == null || term.isBlank()) {
                                directMap[normId] = invalidTerm;
                                continue;
                            }
                            int termId = directTermCount++;
                            if (termId >= directTerms.length) {
                                int next = directTerms.length << 1;
                                directTerms = Arrays.copyOf(directTerms, next);
                                directTermNormIds = Arrays.copyOf(directTermNormIds, next);
                                directCounts = Arrays.copyOf(directCounts, next);
                            }
                            directTerms[termId] = term;
                            directTermNormIds[termId] = normId;
                            directCounts[termId] = 1;
                            directMap[normId] = termId + 1;
                        } else if (encoded > 0) {
                            directCounts[encoded - 1]++;
                        }
                    }
                } else if (directMap != null && dictionary != null && docTexts == sharedDictionary) {
                    boolean collectCandidates = textCandidates.size() < textCandidateLimit;
                    for (int index = 0; index < normalizedIds.length; index++) {
                        if (collectCandidates) {
                            textCandidates.add(raw[index]);
                            if (textCandidates.size() >= textCandidateLimit) {
                                collectCandidates = false;
                            }
                        }
                        int normId = normalizedIds[index];
                        int encoded = directMap[normId];
                        if (encoded == 0) {
                            int termId = dictionary.idFor(docTexts.value(normId));
                            encoded = termId < 0 ? invalidTerm : (termId + 1);
                            directMap[normId] = encoded;
                        }
                        if (encoded > 0) {
                            postings.increment(encoded - 1);
                        }
                    }
                } else if (dictionary != null) {
                    IntScratch unique = uniqueScratch;
                    unique.clear();
                    for (int index = 0; index < normalizedIds.length; index++) {
                        if (textCandidates.size() < textCandidateLimit) {
                            textCandidates.add(raw[index]);
                        }
                        int termId = dictionary.idFor(docTexts.value(normalizedIds[index]));
                        if (termId >= 0) {
                            unique.addIfAbsent(termId);
                        }
                    }
                    for (int index = 0; index < unique.size(); index++) {
                        postings.increment(unique.get(index));
                    }
                }
            }
            if (document.present(field)) {
                fieldRecordCount++;
            }
        }

        private int[] buildFieldRecords(RecipeDatabaseSearchDocument[] documents, SearchField field) {
            if (fieldRecordCount == 0) {
                return emptyPosting;
            }
            if (fieldRecordCount == documents.length && allRecipeIds != null && allRecipeIds.length == documents.length) {
                return allRecipeIds;
            }
            int[] out = new int[fieldRecordCount];
            int cursor = 0;
            for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                if (documents[recipeId].present(field)) {
                    out[cursor++] = recipeId;
                }
            }
            return out;
        }

        private boolean usesScanFallback(int recipeId, String[] raw, int normalizedCount) {
            if (normalizedCount <= documentPostingBudget) {
                return false;
            }
            for (int index = 0; index < raw.length && textCandidates.size() < textCandidateLimit; index++) {
                textCandidates.add(raw[index]);
            }
            scanFallbackRecords.add(recipeId);
            scanFallbackDocuments.set(recipeId);
            return true;
        }

        private FieldIndex freeze(RecipeDatabaseSearchDocument[] documents, SearchField field) {
            int[] finalFieldRecords = buildFieldRecords(documents, field);
            if (sharedFrozen != null && normToTermIdPlus1 != null) {
                int termCount = directTermCount;
                String[] finalTerms = termCount == 0 ? new String[0] : Arrays.copyOf(directTerms, termCount);
                long[] charMasks = new long[termCount];
                for (int i = 0; i < termCount; i++) {
                    charMasks[i] = TermGramIndex.charMask(finalTerms[i]);
                }
                int[] finalTermNormIds = termCount == 0 ? emptyPosting : Arrays.copyOf(directTermNormIds, termCount);
                int[] offsets = new int[termCount + 1];
                for (int i = 0; i < termCount; i++) {
                    offsets[i + 1] = offsets[i] + directCounts[i];
                }
                int[] cursor = Arrays.copyOf(offsets, termCount);
                int[] data = new int[offsets[termCount]];
                int[] directMap = normToTermIdPlus1;
                boolean hasFallback = !scanFallbackDocuments.isEmpty();
                for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                    if (hasFallback && scanFallbackDocuments.get(recipeId)) {
                        continue;
                    }
                    int[] normalizedIds = documents[recipeId].normalizedTextIds(field);
                    for (int id : normalizedIds) {
                        int encoded = directMap[id];
                        if (encoded > 0) {
                            data[cursor[encoded - 1]++] = recipeId;
                        }
                    }
                }
                EncodedPostings encodedPostings = data.length == 0
                        ? EncodedPostings.empty
                        : new EncodedPostings(offsets, data);
                return new FieldIndex(
                    finalFieldRecords,
                    scanFallbackRecords.toArray(),
                    finalTerms,
                    charMasks,
                    finalTermNormIds,
                    sharedFrozen.length,
                    null,
                    encodedPostings,
                    List.copyOf(textCandidates),
                    true,
                    data.length,
                    documents.length
                );
            }
            FieldDictionary dict = Objects.requireNonNull(dictionary, "dictionary");
            postings.resize(dict.size());
            postings.allocate();
            for (int recipeId = 0; recipeId < documents.length; recipeId++) {
                addPostingData(recipeId, documents[recipeId], field);
            }
            return new FieldIndex(
                finalFieldRecords,
                scanFallbackRecords.toArray(),
                dict.terms(),
                dict.idMap(),
                postings.freeze(),
                List.copyOf(textCandidates),
                true,
                postings.postingCount(),
                documents.length
            );
        }

        private void addPostingData(int recipeId, RecipeDatabaseSearchDocument document, SearchField field) {
            if (scanFallbackDocuments.get(recipeId)) {
                return;
            }
            int[] normalizedIds = document.normalizedTextIds(field);
            if (normalizedIds.length == 0) {
                return;
            }
            NormalizedTextDictionary docTexts = document.normalizedDictionary();
            int[] directMap = normToTermIdPlus1;
            if (directMap != null && docTexts == sharedDictionary) {
                for (int id : normalizedIds) {
                    int encoded = directMap[id];
                    if (encoded > 0) {
                        postings.add(encoded - 1, recipeId);
                    }
                }
                return;
            }
            FieldDictionary dict = Objects.requireNonNull(dictionary, "dictionary");
            IntScratch unique = uniqueScratch;
            unique.clear();
            for (int id : normalizedIds) {
                int termId = dict.existingId(docTexts.value(id));
                if (termId >= 0) {
                    unique.addIfAbsent(termId);
                }
            }
            for (int index = 0; index < unique.size(); index++) {
                postings.add(unique.get(index), recipeId);
            }
        }
    }

    private static final class LocalFieldAccumulator {
        private final LinkedHashMap<String, LocalPostingList> postingsByTerm = new LinkedHashMap<>();
        private final LinkedHashSet<String> textCandidates = new LinkedHashSet<>();
        private final IntScratch fieldRecords = new IntScratch();
        private final IntScratch scanFallbackRecords = new IntScratch();
        private final IntScratch uniqueIdScratch = new IntScratch();
        private final int documentPostingBudget;

        private LocalFieldAccumulator(int documentPostingBudget) {
            this.documentPostingBudget = Math.max(1, documentPostingBudget);
        }

        private void addDocument(int recipeId, RecipeDatabaseSearchDocument document, SearchField field) {
            int[] normalizedIds = document.normalizedTextIds(field);
            if (normalizedIds.length > 0) {
                String[] raw = document.rawText(field);
                NormalizedTextDictionary docTexts = document.normalizedDictionary();
                if (usesScanFallback(recipeId, raw, normalizedIds.length)) {
                    if (document.present(field)) {
                        fieldRecords.add(recipeId);
                    }
                    return;
                }
                addTerms(recipeId, raw, normalizedIds, docTexts);
            }
            if (document.present(field)) {
                fieldRecords.add(recipeId);
            }
        }

        private boolean usesScanFallback(int recipeId, String[] raw, int normalizedCount) {
            if (normalizedCount <= documentPostingBudget) {
                return false;
            }
            for (int index = 0; index < raw.length && textCandidates.size() < textCandidateLimit; index++) {
                textCandidates.add(raw[index]);
            }
            scanFallbackRecords.add(recipeId);
            return true;
        }

        private void addTerms(int recipeId, String[] raw, int[] normalizedIds, NormalizedTextDictionary docTexts) {
            if (normalizedIds.length <= linearUniqueThreshold) {
                IntScratch uniqueIds = uniqueIdScratch;
                uniqueIds.clear();
                for (int index = 0; index < normalizedIds.length; index++) {
                    int id = normalizedIds[index];
                    if (!uniqueIds.addIfAbsent(id)) {
                        continue;
                    }
                    String term = docTexts.value(id);
                    if (term == null || term.isBlank()) {
                        continue;
                    }
                    addCandidate(raw[index]);
                    addPosting(term, recipeId);
                }
                return;
            }

            HashSet<String> uniqueTerms = new HashSet<>(normalizedIds.length * 2);
            for (int index = 0; index < normalizedIds.length; index++) {
                String term = docTexts.value(normalizedIds[index]);
                if (term == null || term.isBlank() || !uniqueTerms.add(term)) {
                    continue;
                }
                addCandidate(raw[index]);
                addPosting(term, recipeId);
            }
        }

        private void addPosting(String term, int recipeId) {
            LocalPostingList postings = postingsByTerm.get(term);
            if (postings == null) {
                postingsByTerm.put(term, new LocalPostingList(recipeId));
            } else {
                postings.add(recipeId);
            }
        }

        private void addCandidate(String raw) {
            if (textCandidates.size() < textCandidateLimit) {
                textCandidates.add(raw);
            }
        }

        private static boolean contains(ArrayList<String> values, String value) {
            for (String candidate : values) {
                if (candidate.equals(value)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class LocalPostingList {
        private int first;
        private @Nullable IntScratch rest;

        private LocalPostingList(int first) {
            this.first = first;
        }

        private void add(int recipeId) {
            IntScratch target = rest;
            if (target == null) {
                target = new IntScratch();
                rest = target;
            }
            target.add(recipeId);
        }

        private int size() {
            return 1 + (rest == null ? 0 : rest.size());
        }

        private int get(int index) {
            if (index == 0) {
                return first;
            }
            if (rest == null) {
                throw new IndexOutOfBoundsException(index);
            }
            return rest.get(index - 1);
        }
    }

    private static final class TermIdMap {
        private static final TermIdMap emptyValue = new TermIdMap(1);
        private String[] keys;
        private int[] values;
        private int mask;
        private int size;
        private int resizeThreshold;

        private TermIdMap(int expectedSize) {
            int cap = 16;
            int target = Math.max(16, expectedSize * 2);
            while (cap < target && cap < (1 << 29)) {
                cap <<= 1;
            }
            this.keys = new String[cap];
            this.values = new int[cap];
            this.mask = cap - 1;
            this.resizeThreshold = (cap * 2) / 3;
        }

        private int getOrDefault(String key, int defaultValue) {
            if (size == 0 || key == null) {
                return defaultValue;
            }
            int slot = mix(key.hashCode()) & mask;
            while (true) {
                String k = keys[slot];
                if (k == null) {
                    return defaultValue;
                }
                if (k == key || k.equals(key)) { // NOPMD UseEqualsToCompareStrings
                    return values[slot];
                }
                slot = (slot + 1) & mask;
            }
        }

        private int putIfAbsent(String key, int newValue) {
            if (size >= resizeThreshold) {
                rehash();
            }
            int slot = mix(key.hashCode()) & mask;
            while (true) {
                String k = keys[slot];
                if (k == null) {
                    keys[slot] = key;
                    values[slot] = newValue;
                    size++;
                    return newValue;
                }
                if (k == key || k.equals(key)) { // NOPMD UseEqualsToCompareStrings
                    return values[slot];
                }
                slot = (slot + 1) & mask;
            }
        }

        private void addTo(String key, int delta) {
            if (size >= resizeThreshold) {
                rehash();
            }
            int slot = mix(key.hashCode()) & mask;
            while (true) {
                String k = keys[slot];
                if (k == null) {
                    keys[slot] = key;
                    values[slot] = delta;
                    size++;
                    return;
                }
                if (k == key || k.equals(key)) { // NOPMD UseEqualsToCompareStrings
                    values[slot] += delta;
                    return;
                }
                slot = (slot + 1) & mask;
            }
        }

        private String[] keysArray() {
            String[] out = new String[size];
            int idx = 0;
            for (String k : keys) {
                if (k != null) {
                    out[idx++] = k;
                }
            }
            return out;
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
                int slot = mix(k.hashCode()) & newMask;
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

        private static int mix(int h) {
            h ^= (h >>> 16);
            return h;
        }
    }

    private static final class FieldDictionary {
        private final TermIdMap ids = new TermIdMap(64);
        private final ArrayList<String> terms = new ArrayList<>(64);

        private int idFor(String term) {
            if (term == null || term.isBlank()) {
                return -1;
            }
            int nextId = terms.size();
            int resolved = ids.putIfAbsent(term, nextId);
            if (resolved == nextId) {
                terms.add(term);
            }
            return resolved;
        }

        private int existingId(String term) {
            if (term == null || term.isBlank()) {
                return -1;
            }
            return ids.getOrDefault(term, -1);
        }

        private int size() {
            return terms.size();
        }

        private String[] terms() {
            return terms.toArray(new String[0]);
        }

        private TermIdMap idMap() {
            return ids;
        }
    }

    private static final class DensePostingBuilder {
        private int[] counts;
        private int[] offsets = emptyPosting;
        private int[] cursor = emptyPosting;
        private int[] data = emptyPosting;

        private DensePostingBuilder(int termCount) {
            this.counts = new int[termCount];
        }

        private void resize(int termCount) {
            if (counts.length != termCount) {
                counts = Arrays.copyOf(counts, termCount);
            }
        }

        private void increment(int termId) {
            ensureTerm(termId + 1);
            counts[termId]++;
        }

        private void incrementBy(int termId, int amount) {
            if (amount <= 0) {
                return;
            }
            ensureTerm(termId + 1);
            counts[termId] += amount;
        }

        private void allocate() {
            offsets = new int[counts.length + 1];
            for (int index = 0; index < counts.length; index++) {
                offsets[index + 1] = offsets[index] + counts[index];
            }
            cursor = Arrays.copyOf(offsets, offsets.length);
            data = new int[offsets[offsets.length - 1]];
        }

        private void add(int termId, int recipeId) {
            data[cursor[termId]++] = recipeId;
        }

        private void ensureTerm(int size) {
            if (size <= counts.length) {
                return;
            }
            int next = counts.length == 0 ? 8 : counts.length;
            while (next < size) {
                next += Math.max(8, next);
            }
            counts = Arrays.copyOf(counts, next);
        }

        private int[] slice(int termId) {
            int start = offsets[termId];
            int end = offsets[termId + 1];
            return start == end ? emptyPosting : Arrays.copyOfRange(data, start, end);
        }

        private EncodedPostings freeze() {
            return data == null
                    ? EncodedPostings.empty
                    : new EncodedPostings(offsets, data);
        }

        private int postingCount() {
            return data == null ? 0 : data.length;
        }
    }

    private record EncodedPostings(int[] offsets, int[] data) {
        private static final EncodedPostings empty = new EncodedPostings(emptyPosting, emptyPosting);

        private int[] slice(int termId) {
            if (termId < 0 || termId + 1 >= offsets.length) {
                return emptyPosting;
            }
            int start = offsets[termId];
            int end = offsets[termId + 1];
            return start == end ? emptyPosting : Arrays.copyOfRange(data, start, end);
        }

        private void addToUnion(int termId, PostingUnion union) {
            if (termId < 0 || termId + 1 >= offsets.length) {
                return;
            }
            union.add(data, offsets[termId], offsets[termId + 1]);
        }

        private int volume(int termId) {
            if (termId < 0 || termId + 1 >= offsets.length) {
                return 0;
            }
            return offsets[termId + 1] - offsets[termId];
        }

        private void setBits(int termId, BitSet bits) {
            if (termId < 0 || termId + 1 >= offsets.length) {
                return;
            }
            for (int index = offsets[termId]; index < offsets[termId + 1]; index++) {
                bits.set(data[index]);
            }
        }
    }

    private static final class PostingUnion {
        private int[] values = emptyPosting;
        private int size;

        private void add(int[] posting) {
            if (posting.length == 0) {
                return;
            }
            add(posting, 0, posting.length);
        }

        private void add(int[] posting, int fromInclusive, int toExclusive) {
            int postingLength = toExclusive - fromInclusive;
            if (postingLength <= 0) {
                return;
            }
            int[] merged = new int[size + postingLength];
            int left = 0;
            int right = fromInclusive;
            int count = 0;
            while (left < size || right < toExclusive) {
                int next;
                if (right >= toExclusive || left < size && values[left] < posting[right]) {
                    next = values[left++];
                } else if (left >= size || posting[right] < values[left]) {
                    next = posting[right++];
                } else {
                    next = values[left];
                    left++;
                    right++;
                }
                if (count == 0 || merged[count - 1] != next) {
                    merged[count++] = next;
                }
            }
            values = count == merged.length ? merged : Arrays.copyOf(merged, count);
            size = count;
        }

        private int[] toArray() {
            return size == 0 ? emptyPosting : values;
        }
    }

    private static final class IntScratch {
        private int[] values = new int[8];
        private int size;
        private @Nullable HashSet<Integer> uniqueValues;

        private boolean addIfAbsent(int value) {
            if (value < 0) {
                return false;
            }
            if (uniqueValues != null) {
                if (uniqueValues.add(value)) {
                    add(value);
                    return true;
                }
                return false;
            }
            for (int index = 0; index < size; index++) {
                if (values[index] == value) {
                    return false;
                }
            }
            if (size >= linearUniqueThreshold) {
                uniqueValues = new HashSet<>(Math.max(128, size * 2));
                for (int index = 0; index < size; index++) {
                    uniqueValues.add(values[index]);
                }
                uniqueValues.add(value);
            }
            add(value);
            return true;
        }

        private void clear() {
            size = 0;
            if (uniqueValues != null) {
                uniqueValues.clear();
            }
        }

        private int size() {
            return size;
        }

        private int get(int index) {
            return values[index];
        }

        private void add(int value) {
            if (size >= values.length) {
                values = Arrays.copyOf(values, values.length + Math.max(8, values.length));
            }
            values[size++] = value;
        }

        private void addAll(IntScratch other) {
            if (other == null || other.size == 0) {
                return;
            }
            int required = size + other.size;
            if (required > values.length) {
                int next = values.length;
                while (next < required) {
                    next += Math.max(8, next);
                }
                values = Arrays.copyOf(values, next);
            }
            System.arraycopy(other.values, 0, values, size, other.size);
            size = required;
        }

        private int[] toArray() {
            return size == 0 ? emptyPosting : Arrays.copyOf(values, size);
        }
    }

    @FunctionalInterface
    private interface RangeTask {
        void run(int fromInclusive, int toExclusive);
    }

    @FunctionalInterface
    private interface IndexTask {
        void run(int index);
    }

    /** Runs one task per index on a short-lived worker pool, unlike {@link #parallelRanges} without its {@code total >= workers * 2} fallback. */
    private static void parallelAll(int count, String namePrefix, IndexTask task) {
        if (count <= 0) {
            return;
        }
        int workers = Math.min(count, sharedWorkersValue);
        if (workers <= 1) {
            for (int index = 0; index < count; index++) {
                task.run(index);
            }
            return;
        }
        try {
            ArrayList<Future<?>> futures = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                int taskIndex = index;
                futures.add(sharedPool.submit(() -> task.run(taskIndex)));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while scanning recipe database contains fields", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Failed to scan recipe database contains fields", exception.getCause());
        }
    }

    private static void parallelRanges(int total, String namePrefix, RangeTask task) {
        if (total <= 0) {
            return;
        }
        int workers = Math.min(total, sharedWorkersValue);
        if (workers <= 1 || total < workers * 2) {
            task.run(0, total);
            return;
        }
        try {
            ArrayList<Future<?>> futures = new ArrayList<>(workers);
            int chunk = (total + workers - 1) / workers;
            for (int from = 0; from < total; from += chunk) {
                int start = from;
                int end = Math.min(total, from + chunk);
                futures.add(sharedPool.submit(() -> task.run(start, end)));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while building recipe database search index", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Failed to build recipe database search index", exception.getCause());
        }
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger ids = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + ids.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
