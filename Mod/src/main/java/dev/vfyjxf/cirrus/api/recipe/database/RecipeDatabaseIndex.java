package dev.vfyjxf.cirrus.api.recipe.database;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentValue;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.database.search.NormalizedTextDictionary;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument.ContentKind;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchEngine;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.search.SearchExpression;
import dev.vfyjxf.cirrus.api.search.SearchField;
import dev.vfyjxf.cirrus.api.search.SearchMatch;
import dev.vfyjxf.cirrus.api.search.SearchOperator;
import dev.vfyjxf.cirrus.api.search.SearchSuggestionValue;
import dev.vfyjxf.cirrus.api.search.SearchTerm;
import dev.vfyjxf.cirrus.planning.governance.ModpackGovernanceRegistry;
import dev.vfyjxf.cirrus.planning.normalize.JeiNormalizationPatch;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiRecipeLayoutResolver;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.RichIterable;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public final class RecipeDatabaseIndex {
    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Database");
    private static final int parallelFlushBatch = 256;
    private static final int recordBuildChunk = 64;
    private static final int sharedWorkers = computeSharedWorkers();
    private static final ForkJoinPool sharedPool = createSharedPool();

    private static int computeSharedWorkers() {
        int cpus = Runtime.getRuntime().availableProcessors();
        return cpus <= 1 ? 1 : Math.max(2, cpus - 1);
    }

    private static ForkJoinPool createSharedPool() {
        AtomicInteger ids = new AtomicInteger(1);
        ForkJoinPool.ForkJoinWorkerThreadFactory factory = pool -> {
            ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setName("cirrus-database-worker-" + ids.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ForkJoinPool(sharedWorkers, factory, null, false);
    }
    // entry cap for the build-scoped stack string cache; large packs hold tens
    // of thousands of distinct stacks (ATM10 ~62k) that recur across recipes
    private static final int stackSearchCacheLimit = 1 << 20;
    private static final int statsTopLimit = 8;
    private static final RecipeDatabaseIndex empty = new RecipeDatabaseIndex(
        List.of(),
        RecipeDatabaseSearchEngine.empty(),
        null,
        new int[0],
        null
    );
    private final List<RecipeDatabaseRecord> records;
    private final RecipeDatabaseSearchEngine searchEngine;
    private final @Nullable RecipeDatabaseIndex baseIndex;
    private final int[] derivedBaseRecipeIds;
    private final @Nullable RecipeDatabaseRecord @Nullable [] derivedByBaseId;
    private volatile DatabaseCategoryTree.@Nullable CategoryTrees cachedCategoryTrees;

    private RecipeDatabaseIndex(List<RecipeDatabaseRecord> records) {
        this(records, BuildProgress.none());
    }

    private RecipeDatabaseIndex(List<RecipeDatabaseRecord> records, BuildProgress progress) {
        this.records = List.copyOf(records);
        progress.update(BuildPhase.buildingSearchIndex, 0, this.records.size());
        this.searchEngine = RecipeDatabaseSearchEngine.build(this.records);
        progress.update(BuildPhase.buildingSearchIndex, this.records.size(), this.records.size());
        this.baseIndex = null;
        this.derivedBaseRecipeIds = new int[0];
        this.derivedByBaseId = null;
    }

    private RecipeDatabaseIndex(
        List<RecipeDatabaseRecord> records,
        RecipeDatabaseSearchEngine searchEngine,
        @Nullable RecipeDatabaseIndex baseIndex,
        int[] derivedBaseRecipeIds,
        @Nullable RecipeDatabaseRecord @Nullable [] derivedByBaseId
    ) {
        this.records = List.copyOf(records);
        this.searchEngine = searchEngine;
        this.baseIndex = baseIndex;
        this.derivedBaseRecipeIds = derivedBaseRecipeIds == null ? new int[0] : derivedBaseRecipeIds.clone();
        this.derivedByBaseId = derivedByBaseId;
    }

    public static RecipeDatabaseIndex ofRecords(List<RecipeDatabaseRecord> records) {
        return records == null || records.isEmpty() ? empty : new RecipeDatabaseIndex(records);
    }

    /**
     * Returns the precomputed or lazily cached sidebar category trees (Systems, Tags, Mods)
     * for this index. Calling this on a background thread during index build/prewarm ensures
     * the UI thread reads the trees in O(1) with zero frame stutter.
     */
    public DatabaseCategoryTree.CategoryTrees categoryTrees() {
        DatabaseCategoryTree.CategoryTrees trees = cachedCategoryTrees;
        if (trees == null) {
            synchronized (this) {
                trees = cachedCategoryTrees;
                if (trees == null) {
                    if (records.isEmpty()) {
                        trees = DatabaseCategoryTree.CategoryTrees.empty;
                    } else if (baseIndex == null) {
                        trees = DatabaseCategoryTree.buildAllFromPostings(
                            records,
                            searchEngine.systemPostings(),
                            searchEngine.ownerModPostings(),
                            searchEngine.systemTemplateRawTags(),
                            searchEngine.nonTemplateTagRecords()
                        );
                    } else {
                        trees = DatabaseCategoryTree.buildAll(records);
                    }
                    cachedCategoryTrees = trees;
                }
            }
        }
        return trees;
    }

    /** Pre-warms sidebar category trees and search-engine trigram/token caches off the UI thread. */
    public void warmInteractiveCaches() {
        categoryTrees();
        searchEngine.warmInteractiveCaches();
    }

    public static RecipeDatabaseIndex derive(
        RecipeDatabaseIndex catalog,
        DatabaseDefinition database,
        List<Namespace> sources,
        List<DatabaseRecipeRef> recipeRefs
    ) {
        if (catalog == null || database == null || catalog.records().isEmpty()) {
            return ofRecords(List.of());
        }
        long startNanos = System.nanoTime();
        List<RecipeDatabaseRecord> catalogRecords = catalog.records();
        int catalogSize = catalogRecords.size();
        Set<Namespace> enabledSources = new LinkedHashSet<>(sources == null ? List.of() : sources);
        Set<DatabaseRecipeRef> explicitRefs = new LinkedHashSet<>(recipeRefs == null ? List.of() : recipeRefs);

        BitSet selected = new BitSet(catalogSize);
        int selectedCount = 0;
        for (Namespace source : enabledSources) {
            int[] posting = catalog.searchEngine.systemPosting(source);
            for (int recipeId : posting) {
                if (!selected.get(recipeId)) {
                    selected.set(recipeId);
                    selectedCount++;
                }
            }
        }
        if (!explicitRefs.isEmpty()) {
            HashMap<Namespace, HashSet<DatabaseRecipeRef>> refsBySystem = new HashMap<>();
            for (DatabaseRecipeRef ref : explicitRefs) {
                if (ref != null && !enabledSources.contains(ref.system())) {
                    refsBySystem.computeIfAbsent(ref.system(), ignored -> new HashSet<>()).add(ref);
                }
            }
            for (Map.Entry<Namespace, HashSet<DatabaseRecipeRef>> entry : refsBySystem.entrySet()) {
                int[] posting = catalog.searchEngine.systemPosting(entry.getKey());
                HashSet<DatabaseRecipeRef> wanted = entry.getValue();
                for (int recipeId : posting) {
                    if (selected.get(recipeId)) {
                        continue;
                    }
                    DatabaseRecipeRef ref = DatabaseRecipeRef.fromEntry(catalogRecords.get(recipeId).recipe());
                    if (ref != null && wanted.contains(ref)) {
                        selected.set(recipeId);
                        selectedCount++;
                    }
                }
            }
        }
        if (selectedCount == 0) {
            return ofRecords(List.of());
        }

        int[] baseRecipeIds = new int[selectedCount];
        RecipeDatabaseRecord[] derivedRecords = new RecipeDatabaseRecord[selectedCount];
        @Nullable
        RecipeDatabaseRecord[] byBaseId = new RecipeDatabaseRecord[catalogSize];
        long[] words = selected.toLongArray();
        int idx = 0;
        for (int w = 0; w < words.length; w++) {
            long word = words[w];
            int base = w << 6;
            while (word != 0L) {
                int recipeId = base + Long.numberOfTrailingZeros(word);
                word &= word - 1L;
                RecipeDatabaseRecord derivedRecord = withDatabase(catalogRecords.get(recipeId), database);
                baseRecipeIds[idx] = recipeId;
                derivedRecords[idx] = derivedRecord;
                byBaseId[recipeId] = derivedRecord;
                idx++;
            }
        }
        RecipeDatabaseIndex derived = new RecipeDatabaseIndex(
            List.of(derivedRecords),
            catalog.searchEngine,
            catalog,
            baseRecipeIds,
            byBaseId
        );
        logger.info(
            "Derived recipe database index: database={} catalogRecords={} records={} liveSet={} sources={} recipes={} reusedSearchIndex=true totalMs={}",
            database.id(),
            catalogSize,
            derived.records().size(),
            derived.derivedBaseRecipeIds.length,
            enabledSources.size(),
            explicitRefs.size(),
            nanosToMillis(System.nanoTime() - startNanos)
        );
        return derived;
    }

    public static RecipeDatabaseIndex build(
        List<DatabaseDefinition> databases,
        RichIterable<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags
    ) {
        return build(databases, systems, systemTags, Map.of());
    }

    public static RecipeDatabaseIndex build(
        List<DatabaseDefinition> databases,
        RichIterable<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries
    ) {
        return build(databases, systems, systemTags, explicitEntries, BuildProgress.none());
    }

    public static RecipeDatabaseIndex build(
        List<DatabaseDefinition> databases,
        RichIterable<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        BuildProgress progress
    ) {
        return build(databases, systems, systemTags, explicitEntries, progress, null);
    }

    public static RecipeDatabaseIndex build(
        List<DatabaseDefinition> databases,
        RichIterable<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        BuildProgress progress,
        @Nullable RecipeDatabaseFailureRegistry failureRegistry
    ) {
        if (databases == null || databases.isEmpty() || systems == null) {
            return ofRecords(List.of());
        }

        BuildProgress reporter = progress == null ? BuildProgress.none() : progress;
        reporter.update(BuildPhase.collecting, 0, 0);
        Map<Namespace, List<Namespace>> normalizedTags = normalizeSystemTags(systemTags);
        Map<String, List<RecipeEntry<?>>> normalizedExplicitEntries = explicitEntries == null
                ? Map.of()
                : explicitEntries;
        ArrayList<DatabaseDefinition> enabled = new ArrayList<>(databases.size());
        for (DatabaseDefinition database : databases) {
            if (database != null && database.enabled()) {
                enabled.add(database);
            }
        }
        enabled.sort(databaseOrder());

        ArrayList<RawWorkItem> rawItems = new ArrayList<>();
        List<RecipeSystem<?>> systemList = new ArrayList<>();
        for (RecipeSystem<?> system : systems) {
            if (system != null) {
                systemList.add(system);
            }
        }

        int totalSources = enabled.size() * Math.max(1, systemList.size());
        int collectedSources = 0;
        RecipeApi activeApi = RecipeApiImpl.instance();
        for (DatabaseDefinition database : enabled) {
            reporter.update(BuildPhase.collecting, collectedSources, totalSources);
            for (RecipeEntry<?> entry : normalizedExplicitEntries.getOrDefault(database.id(), List.of())) {
                if (entry != null) {
                    rawItems.add(new RawWorkItem(database, entry, normalizedTags.getOrDefault(entry.systemId(), List.of())));
                }
            }
            Set<Namespace> sourceSet = HashSet.newHashSet(database.sources().size());
            sourceSet.addAll(database.sources());
            for (RecipeSystem<?> system : systemList) {
                if (!sourceSet.contains(system.systemId())) {
                    collectedSources++;
                    continue;
                }
                List<Namespace> tags = normalizedTags.getOrDefault(system.systemId(), List.of());
                @SuppressWarnings({"rawtypes", "unchecked"})
                RecipeSystem raw = system;
                Iterable<?> recipes = activeApi != null ? activeApi.allRecipes(raw) : raw.allRecipes();
                if (raw instanceof JeiCategoryRecipeSystem<?> jeiSystem) {
                    ArrayList<Object> jeiList = new ArrayList<>();
                    for (Object recipe : recipes) {
                        if (recipe != null) {
                            jeiList.add(recipe);
                        }
                    }
                    if (!jeiList.isEmpty() && !JeiRecipeLayoutResolver.isStructurallyEmptyCategory(jeiSystem, jeiList)) {
                        for (int i = 0; i < jeiList.size(); i++) {
                            rawItems.add(new RawWorkItem(database, RecipeEntry.of(raw, jeiList.get(i)), tags));
                        }
                    }
                } else {
                    for (Object recipe : recipes) {
                        rawItems.add(new RawWorkItem(database, RecipeEntry.of(raw, recipe), tags));
                    }
                }
                collectedSources++;
                if (shouldReportProgress(collectedSources, totalSources)) {
                    reporter.update(BuildPhase.collecting, collectedSources, totalSources);
                }
            }
            if (systemList.isEmpty()) {
                collectedSources++;
            }
        }
        ArrayList<WorkItem> items = buildWorkItems(rawItems);
        rawItems.clear();
        reporter.update(BuildPhase.collecting, totalSources, totalSources);
        Set<DatabaseRecipeRef> knownFailedRecipes = failureRegistry == null
                ? Set.of()
                : failureRegistry.failedRecipeRefs();
        Set<DatabaseRecipeRef> knownUnsupportedRecipes = failureRegistry == null
                ? Set.of()
                : failureRegistry.unsupportedRecipeRefs();
        int skippedKnownFailures = 0;
        int skippedKnownUnsupported = 0;
        if ((!knownFailedRecipes.isEmpty() || !knownUnsupportedRecipes.isEmpty()) && !items.isEmpty()) {
            ArrayList<WorkItem> filteredItems = new ArrayList<>(items.size());
            for (WorkItem item : items) {
                if (item.ref() != null && knownFailedRecipes.contains(item.ref())) {
                    skippedKnownFailures++;
                    continue;
                }
                if (item.ref() != null && knownUnsupportedRecipes.contains(item.ref())) {
                    skippedKnownUnsupported++;
                    continue;
                }
                filteredItems.add(item);
            }
            items = filteredItems;
            if (skippedKnownFailures > 0) {
                logger.info(
                    "Skipped known failed recipe database records: workItems={}, knownFailedRecipes={}",
                    skippedKnownFailures,
                    knownFailedRecipes.size()
                );
            }
            if (skippedKnownUnsupported > 0) {
                logger.info(
                    "Skipped known unsupported recipe database records: workItems={}, knownUnsupportedRecipes={}",
                    skippedKnownUnsupported,
                    knownUnsupportedRecipes.size()
                );
            }
        }
        int duplicateWorkItems = 0;
        if (!items.isEmpty()) {
            boolean singleDatabaseNoExplicit = enabled.size() == 1
                    && normalizedExplicitEntries.getOrDefault(enabled.getFirst().id(), List.of()).isEmpty();
            WorkItemDedupResult deduped = singleDatabaseNoExplicit && items.size() >= 8192 && sharedWorkers > 1
                    ? dedupeWorkItemsBySystemParallel(items)
                    : dedupeWorkItems(items);
            items = deduped.items();
            duplicateWorkItems = deduped.duplicates();
            if (duplicateWorkItems > 0) {
                logger.info(
                    "Skipped duplicate recipe database work items before resolve: duplicates={}, remaining={}",
                    duplicateWorkItems,
                    items.size()
                );
            }
        }
        long recordsStartNanos = System.nanoTime();
        ConcurrentLinkedQueue<RecipeDatabaseFailureRegistry.Failure> failures = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<RecipeDatabaseFailureRegistry.Unsupported> unsupported = new ConcurrentLinkedQueue<>();
        // one dictionary shared by every record chunk: equal normalized text
        // across the whole catalog interns to a single canonical instance
        NormalizedTextDictionary normalizedTexts = new NormalizedTextDictionary();
        List<RecipeDatabaseRecord> records = buildRecords(
            items,
            reporter,
            knownFailedRecipes,
            knownUnsupportedRecipes,
            failures,
            unsupported,
            normalizedTexts
        );
        if (failureRegistry != null && !failures.isEmpty()) {
            failureRegistry.recordFailures(failures);
        }
        if (failureRegistry != null && !unsupported.isEmpty()) {
            failureRegistry.recordUnsupported(unsupported);
        }
        long searchStartNanos = System.nanoTime();
        RecipeDatabaseIndex index = new RecipeDatabaseIndex(records, reporter);
        long endNanos = System.nanoTime();
        logger.info(
            "Built recipe database index: databases={}, systems={}, workItems={}, records={}, skippedKnownFailures={}, skippedKnownUnsupported={}, skippedDuplicates={}, newFailures={}, newUnsupported={}, recordMs={}, searchMs={}, totalMs={}",
            enabled.size(),
            systemList.size(),
            items.size() + skippedKnownFailures + skippedKnownUnsupported + duplicateWorkItems,
            records.size(),
            skippedKnownFailures,
            skippedKnownUnsupported,
            duplicateWorkItems,
            failures.size(),
            unsupported.size(),
            nanosToMillis(searchStartNanos - recordsStartNanos),
            nanosToMillis(endNanos - searchStartNanos),
            nanosToMillis(endNanos - recordsStartNanos)
        );
        return index;
    }

    public enum BuildPhase {
        queued, resolvingExplicit, buildingCatalog, buildingActive, collecting, resolvingRecords, dedupingRecords, buildingSearchIndex, done
    }

    @FunctionalInterface
    public interface BuildProgress {
        void update(BuildPhase phase, int done, int total);

        static BuildProgress none() {
            return (phase, done, total) -> {};
        }
    }

    public List<RecipeDatabaseRecord> records() {
        return records;
    }

    public RecipeDatabaseIndex filtered(SearchExpression expression) {
        if (expression == null || expression instanceof SearchExpression.All) {
            return this;
        }
        if (baseIndex != null) {
            return filteredDerived(expression);
        }
        return ofRecords(searchEngine.filter(expression));
    }

    private RecipeDatabaseIndex filteredDerived(SearchExpression expression) {
        RecipeDatabaseIndex base = baseIndex;
        @Nullable
        RecipeDatabaseRecord[] lookup = derivedByBaseId;
        if (base == null || lookup == null) {
            return ofRecords(searchEngine.filter(expression));
        }
        int[] matchingIds = matchingRecipeIds(expression);
        if (matchingIds.length == 0) {
            return ofRecords(List.of());
        }
        RecipeDatabaseRecord[] nextRecords = new RecipeDatabaseRecord[matchingIds.length];
        @Nullable
        RecipeDatabaseRecord[] nextByBaseId = new RecipeDatabaseRecord[lookup.length];
        for (int i = 0; i < matchingIds.length; i++) {
            int baseId = matchingIds[i];
            RecipeDatabaseRecord rec = lookup[baseId];
            nextRecords[i] = Objects.requireNonNull(rec, "derived record");
            nextByBaseId[baseId] = rec;
        }
        return new RecipeDatabaseIndex(
            List.of(nextRecords),
            searchEngine,
            base,
            matchingIds,
            nextByBaseId
        );
    }

    /**
     * Returns sorted matching recipe ids (in {@link #searchEngine}'s id space) for {@code expression}
     * without allocating result wrappers or rebuilding a filtered index.
     */
    public int[] matchingRecipeIds(SearchExpression expression) {
        if (baseIndex == null) {
            return searchEngine.matchingRecipeIds(expression);
        }
        @Nullable
        RecipeDatabaseRecord[] lookup = derivedByBaseId;
        if (lookup == null) {
            return new int[0];
        }
        SearchExpression baseExpression = withoutDerivedOnlyFields(expression);
        if (baseExpression == null) {
            IntScratch out = new IntScratch();
            for (int baseId : derivedBaseRecipeIds) {
                RecipeDatabaseRecord active = baseId >= 0 && baseId < lookup.length ? lookup[baseId] : null;
                if (active != null && matchDerivedExpression(expression, baseId, active).matched()) {
                    out.add(baseId);
                }
            }
            return out.toArray();
        }
        int[] baseIds = searchEngine.matchingRecipeIds(baseExpression);
        IntScratch out = new IntScratch();
        for (int baseId : baseIds) {
            RecipeDatabaseRecord active = baseId >= 0 && baseId < lookup.length ? lookup[baseId] : null;
            if (active != null && matchDerivedExpression(expression, baseId, active).matched()) {
                out.add(baseId);
            }
        }
        return out.toArray();
    }

    public List<String> textCandidatesForIds(SearchField field, int[] recipeIds, int limit) {
        return searchEngine.textCandidatesForIds(field, recipeIds, limit);
    }

    public Map<SearchField, List<String>> textCandidateMapForIds(
        List<SearchField> fields,
        int[] recipeIds,
        int perFieldLimit
    ) {
        return searchEngine.textCandidateMapForIds(fields, recipeIds, perFieldLimit);
    }

    public List<SearchSuggestionValue> tokenSuggestionsForIds(
        List<SearchField> fields,
        int[] recipeIds,
        String prefix,
        int limit
    ) {
        return searchEngine.tokenSuggestionsForIds(fields, recipeIds, prefix, limit);
    }

    public List<SearchSuggestionValue> tokenSuggestionsForIds(int[] recipeIds, String prefix, int limit) {
        return searchEngine.tokenSuggestionsForIds(suggestionTokenFields, recipeIds, prefix, limit);
    }

    public List<String> numberCandidatesForIds(SearchField field, int[] recipeIds, int limit) {
        return searchEngine.numberCandidatesForIds(field, recipeIds, limit);
    }

    private static final List<SearchField> suggestionTokenFields = List.of(
        CirrusSearchFields.text,
        CirrusSearchFields.out,
        CirrusSearchFields.outId,
        CirrusSearchFields.in,
        CirrusSearchFields.inId,
        CirrusSearchFields.cat,
        CirrusSearchFields.catId,
        CirrusSearchFields.mod,
        CirrusSearchFields.system,
        CirrusSearchFields.db
    );

    /** Whole-word completion for one field's dictionary, ranked by postings volume. */
    public List<SearchSuggestionValue> tokenSuggestions(SearchField field, String prefix, int limit) {
        return searchEngine.tokenSuggestions(field, prefix, limit);
    }

    /** Whole-word completion merged across the suggestion-relevant fields. */
    public List<SearchSuggestionValue> tokenSuggestions(String prefix, int limit) {
        return searchEngine.tokenSuggestions(suggestionTokenFields, prefix, limit);
    }

    public List<String> textCandidates(SearchField field, int limit) {
        int max = Math.max(0, limit);
        return max == 0 ? List.of() : searchEngine.textCandidates(field, max);
    }

    public List<String> numberCandidates(SearchField field, int limit) {
        int max = Math.max(0, limit);
        if (max == 0) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        if (field == CirrusSearchFields.contains) {
            for (SearchField sourceField : containsSourceFields()) {
                collectNumberCandidates(values, sourceField, max);
                if (values.size() >= max) {
                    return List.copyOf(values);
                }
            }
            return List.copyOf(values);
        }
        collectNumberCandidates(values, field, max);
        return List.copyOf(values);
    }

    private void collectNumberCandidates(Set<String> values, SearchField field, int limit) {
        for (RecipeDatabaseRecord record : records) {
            for (double value : record.searchDocument().numbers(field)) {
                values.add(formatNumberCandidate(value));
                if (values.size() >= limit) {
                    return;
                }
            }
        }
    }

    public Map<SearchField, List<String>> textCandidateMap(int perFieldLimit) {
        HashMap<SearchField, List<String>> out = new HashMap<>();
        for (SearchField field : CirrusSearchFields.set.fields()) {
            if (!hasTextCandidates(field)) {
                continue;
            }
            List<String> values = textCandidates(field, perFieldLimit);
            if (!values.isEmpty()) {
                out.put(field, values);
            }
        }
        return Map.copyOf(out);
    }

    private static final Set<SearchField> noTextCandidateFields = Set.of(
        CirrusSearchFields.text,
        CirrusSearchFields.time,
        CirrusSearchFields.energy,
        CirrusSearchFields.chance,
        CirrusSearchFields.tier,
        CirrusSearchFields.level
    );

    private static boolean hasTextCandidates(SearchField field) {
        return !noTextCandidateFields.contains(field);
    }

    private static SearchField[] containsSourceFields() {
        return new SearchField[]{CirrusSearchFields.in, CirrusSearchFields.inId, CirrusSearchFields.out,
                CirrusSearchFields.outId, CirrusSearchFields.cat, CirrusSearchFields.catId,
                CirrusSearchFields.byproduct, CirrusSearchFields.byproductId};
    }

    public List<RecipeDatabaseResult> search(String query) {
        return search(CirrusSearchFields.parser().parse(query));
    }

    public List<RecipeDatabaseResult> search(String query, Namespace system) {
        return search(CirrusSearchFields.parser().parse(query), system);
    }

    public List<RecipeDatabaseResult> search(SearchExpression expression) {
        return search(expression, null);
    }

    public List<RecipeDatabaseResult> search(SearchExpression expression, @Nullable Namespace system) {
        return searchWithOptions(expression, system, null, true);
    }

    /**
     * Index-accelerated query path for UI display: pushes {@code categoryFilter}
     * ({@code sys:...}, {@code dir:...}, {@code mod:...}, {@code tag:...}, {@code tagaxis:...})
     * into posting intersections before scoring, and optionally skips engine-side sorting
     * when the caller applies its own sort order.
     */
    public List<RecipeDatabaseResult> searchForDisplay(
        String query,
        @Nullable String categoryFilter,
        boolean sorted
    ) {
        SearchExpression expression = CirrusSearchFields.parser().parse(query);
        int[] categoryAllowed = searchEngine.categoryCandidates(categoryFilter);
        if (categoryAllowed != null && categoryAllowed.length == 0) {
            return List.of();
        }
        return searchWithOptions(expression, null, categoryAllowed, sorted);
    }

    private List<RecipeDatabaseResult> searchWithOptions(
        SearchExpression expression,
        @Nullable Namespace system,
        int @Nullable [] allowedRecipeIds,
        boolean sorted
    ) {
        if (baseIndex == null) {
            return searchEngine.search(expression, system, allowedRecipeIds, sorted);
        }
        @Nullable
        RecipeDatabaseRecord[] lookup = derivedByBaseId;
        if (lookup == null || derivedBaseRecipeIds.length == 0) {
            return List.of();
        }
        SearchExpression baseExpression = withoutDerivedOnlyFields(expression);
        if (baseExpression == null) {
            return searchDerivedLiveSet(expression, system, allowedRecipeIds);
        }
        List<RecipeDatabaseResult> baseResults = searchEngine.search(baseExpression, system, allowedRecipeIds, sorted);
        if (baseResults.isEmpty()) {
            return List.of();
        }
        boolean hasDerivedOnly = baseExpression != expression;
        ArrayList<RecipeDatabaseResult> out = new ArrayList<>(Math.min(baseResults.size(), records.size()));
        int order = 0;
        for (RecipeDatabaseResult result : baseResults) {
            int baseId = result.matchOrder();
            RecipeDatabaseRecord activeRecord = baseId >= 0 && baseId < lookup.length ? lookup[baseId] : null;
            if (activeRecord != null) {
                if (!hasDerivedOnly) {
                    out.add(
                        new RecipeDatabaseResult(
                            activeRecord,
                            result.matchScore(),
                            activeRecord.database().priority(),
                            order++
                        )
                    );
                } else {
                    SearchMatch match = matchDerivedExpression(expression, baseId, activeRecord);
                    if (match.matched()) {
                        out.add(
                            new RecipeDatabaseResult(
                                activeRecord,
                                match.score(),
                                activeRecord.database().priority(),
                                order++
                            )
                        );
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private List<RecipeDatabaseResult> searchDerivedLiveSet(
        SearchExpression expression,
        @Nullable Namespace system,
        int @Nullable [] allowedRecipeIds
    ) {
        RecipeDatabaseIndex base = baseIndex;
        @Nullable
        RecipeDatabaseRecord[] lookup = derivedByBaseId;
        if (derivedBaseRecipeIds.length == 0 || base == null || lookup == null) {
            return List.of();
        }
        int[] sourceIds = allowedRecipeIds == null
                ? derivedBaseRecipeIds
                : intersectSortedIds(derivedBaseRecipeIds, allowedRecipeIds);
        if (sourceIds.length == 0) {
            return List.of();
        }
        ArrayList<RecipeDatabaseResult> out = new ArrayList<>(Math.min(sourceIds.length, records.size()));
        int order = 0;
        for (int recipeId : sourceIds) {
            RecipeDatabaseRecord activeRecord = recipeId >= 0 && recipeId < lookup.length ? lookup[recipeId] : null;
            if (activeRecord == null) {
                continue;
            }
            if (system != null && !system.equals(activeRecord.recipe().systemId())) {
                continue;
            }
            SearchMatch match = matchDerivedExpression(expression, recipeId, activeRecord);
            if (match.matched()) {
                out.add(
                    new RecipeDatabaseResult(
                        activeRecord,
                        match.score(),
                        activeRecord.database().priority(),
                        order++
                    )
                );
            }
        }
        return List.copyOf(out);
    }

    private static int[] intersectSortedIds(int[] left, int[] right) {
        int[] out = new int[Math.min(left.length, right.length)];
        int i = 0;
        int j = 0;
        int c = 0;
        while (i < left.length && j < right.length) {
            int a = left[i];
            int b = right[j];
            if (a == b) {
                out[c++] = a;
                i++;
                j++;
            } else if (a < b) {
                i++;
            } else {
                j++;
            }
        }
        return c == 0 ? new int[0] : c == out.length ? out : Arrays.copyOf(out, c);
    }

    private static @Nullable SearchExpression withoutDerivedOnlyFields(SearchExpression expression) {
        return switch (expression) {
            case null -> new SearchExpression.All();
            case SearchExpression.All all -> all;
            case SearchExpression.Term term -> isDerivedOnlyField(term.term().field()) ? null : term;
            case SearchExpression.Not not -> {
                SearchExpression child = withoutDerivedOnlyFields(not.term());
                yield child == null ? new SearchExpression.All() : new SearchExpression.Not(child);
            }
            case SearchExpression.And and -> {
                ArrayList<SearchExpression> children = new ArrayList<>(and.terms().size());
                for (SearchExpression child : and.terms()) {
                    SearchExpression baseChild = withoutDerivedOnlyFields(child);
                    if (baseChild != null && !(baseChild instanceof SearchExpression.All)) {
                        children.add(baseChild);
                    }
                }
                yield children.isEmpty()
                        ? null
                        : children.size() == 1 ? children.getFirst() : new SearchExpression.And(List.copyOf(children));
            }
            case SearchExpression.Or or -> {
                ArrayList<SearchExpression> children = new ArrayList<>(or.terms().size());
                boolean droppedDerivedOnlyChild = false;
                for (SearchExpression child : or.terms()) {
                    SearchExpression baseChild = withoutDerivedOnlyFields(child);
                    if (baseChild == null) {
                        droppedDerivedOnlyChild = true;
                    } else {
                        children.add(baseChild);
                    }
                }
                yield droppedDerivedOnlyChild
                        ? null
                        : children.isEmpty()
                                ? null
                                : children.size() == 1
                                        ? children.getFirst()
                                        : new SearchExpression.Or(List.copyOf(children));
            }
        };
    }

    private SearchMatch matchDerivedExpression(
        SearchExpression expression,
        int baseRecipeId,
        RecipeDatabaseRecord record
    ) {
        return switch (expression) {
            case null -> SearchMatch.yes;
            case SearchExpression.All ignored -> SearchMatch.yes;
            case SearchExpression.And and -> {
                int score = 0;
                for (SearchExpression child : and.terms()) {
                    SearchMatch match = matchDerivedExpression(child, baseRecipeId, record);
                    if (!match.matched()) {
                        yield SearchMatch.no;
                    }
                    score += match.score();
                }
                yield new SearchMatch(true, score);
            }
            case SearchExpression.Or or -> {
                SearchMatch best = SearchMatch.no;
                for (SearchExpression child : or.terms()) {
                    SearchMatch match = matchDerivedExpression(child, baseRecipeId, record);
                    if (match.matched() && (!best.matched() || match.score() > best.score())) {
                        best = match;
                    }
                }
                yield best;
            }
            case SearchExpression.Not not ->
                matchDerivedExpression(not.term(), baseRecipeId, record).matched() ? SearchMatch.no : SearchMatch.yes;
            case SearchExpression.Term term -> isDerivedOnlyField(term.term().field())
                    ? matchDatabaseTerm(term.term(), record.database())
                    : searchEngine.match(expression, baseRecipeId);
        };
    }

    private static boolean isDerivedOnlyField(SearchField field) {
        return field == CirrusSearchFields.db || field == CirrusSearchFields.profile;
    }

    private static SearchMatch matchDatabaseTerm(SearchTerm term, DatabaseDefinition database) {
        ArrayList<String> values = new ArrayList<>(3);
        if (term.field() == CirrusSearchFields.profile) {
            values.add(database.kind().name());
        } else {
            values.add(database.id());
            values.add(database.name());
        }
        String needle = term.strict() ? term.value() : normalize(term.value());
        int best = 0;
        for (String rawValue : values) {
            String value = term.strict() ? rawValue : normalize(rawValue);
            boolean matched = switch (term.operator()) {
                case exists -> true;
                case contains -> value.contains(needle);
                case exact -> value.equals(needle);
                case wildcard -> wildcardMatches(term.value(), rawValue, term.strict());
                default -> false;
            };
            if (matched) {
                if (term.operator() == SearchOperator.exists) {
                    best = Math.max(best, term.field().weight());
                } else if (value.equals(needle)) {
                    best = Math.max(best, term.field().weight() + 80);
                } else if (value.startsWith(needle)) {
                    best = Math.max(best, term.field().weight() + 50);
                } else {
                    best = Math.max(best, term.field().weight() + 10);
                }
            }
        }
        return best == 0 ? SearchMatch.no : new SearchMatch(true, best);
    }

    private static boolean wildcardMatches(String pattern, String value, boolean strict) {
        if (pattern == null || value == null) {
            return false;
        }
        String needle = strict ? pattern : normalize(pattern);
        String haystack = strict ? value : normalize(value);
        return wildcardMatchesNormalized(needle, haystack);
    }

    private static boolean wildcardMatchesNormalized(String pattern, String value) {
        int patternIndex = 0;
        int valueIndex = 0;
        int starIndex = -1;
        int starValueIndex = 0;
        while (valueIndex < value.length()) {
            if (patternIndex < pattern.length()
                    && (pattern.charAt(patternIndex) == '?'
                            || pattern.charAt(patternIndex) == value.charAt(valueIndex))) {
                patternIndex++;
                valueIndex++;
            } else if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
                starIndex = patternIndex++;
                starValueIndex = valueIndex;
            } else if (starIndex >= 0) {
                patternIndex = starIndex + 1;
                valueIndex = ++starValueIndex;
            } else {
                return false;
            }
        }
        while (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
            patternIndex++;
        }
        return patternIndex == pattern.length();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static RecipeDatabaseRecord withDatabase(RecipeDatabaseRecord record, DatabaseDefinition database) {
        if (record.database().equals(database)) {
            return record;
        }
        return new RecipeDatabaseRecord(
            record.recipe(),
            database,
            record.searchDocument(),
            record.projection(),
            record.systemTags()
        );
    }

    private static List<RecipeDatabaseRecord> buildRecords(
        List<WorkItem> items,
        BuildProgress progress,
        Set<DatabaseRecipeRef> knownFailedRecipes,
        Set<DatabaseRecipeRef> knownUnsupportedRecipes,
        Queue<RecipeDatabaseFailureRegistry.Failure> failures,
        Queue<RecipeDatabaseFailureRegistry.Unsupported> unsupported,
        NormalizedTextDictionary normalizedTexts
    ) {
        if (items == null || items.isEmpty()) {
            progress.update(BuildPhase.resolvingRecords, 0, 0);
            progress.update(BuildPhase.dedupingRecords, 0, 0);
            return List.of();
        }

        Set<DatabaseRecipeRef> failedRecipes = ConcurrentHashMap.newKeySet();
        if (knownFailedRecipes != null && !knownFailedRecipes.isEmpty()) {
            failedRecipes.addAll(knownFailedRecipes);
        }
        Set<DatabaseRecipeRef> unsupportedRecipes = ConcurrentHashMap.newKeySet();
        if (knownUnsupportedRecipes != null && !knownUnsupportedRecipes.isEmpty()) {
            unsupportedRecipes.addAll(knownUnsupportedRecipes);
        }
        RecipeDatabaseRecord[] resolved = new RecipeDatabaseRecord[items.size()];
        AtomicInteger resolvedCount = new AtomicInteger();
        AtomicInteger failedCount = new AtomicInteger();
        AtomicInteger unsupportedCount = new AtomicInteger();
        AtomicInteger resolveDebugBucket = logger.isDebugEnabled() ? new AtomicInteger(-1) : null;
        ResolveStats resolveStats = logger.isDebugEnabled() ? new ResolveStats() : null;
        int @Nullable [] resolveOrder = interleavedResolveOrder(items);
        long resolveStartNanos = System.nanoTime();
        progress.update(BuildPhase.resolvingRecords, 0, items.size());
        StackSearchCache stackSearchCache = new StackSearchCache(stackSearchCacheLimit);
        ConcurrentHashMap<Namespace, String> namespaceStringCache = new ConcurrentHashMap<>(1024);
        List<JeiNormalizationPatch> activePatches = ModpackGovernanceRegistry.instance().activePatches();
        ConcurrentHashMap<SystemTemplateKey, SystemDocumentTemplate> templateCache = new ConcurrentHashMap<>(128);
        parallelChunks(items.size(), recordBuildChunk, "cirrus-database-record-", (from, to) -> {
            ArrayList<RecipeDatabaseFailureRegistry.Failure> capturedFailures = new ArrayList<>(1);
            HashMap<Namespace, String> localNsStrings = new HashMap<>(512);
            int pendingProgress = 0;
            try (RecipeDatabaseFailureCapture.ChunkScope captureScope = RecipeDatabaseFailureCapture.openChunk(capturedFailures::add)) {
                for (int cursor = from; cursor < to; cursor++) {
                    int index = resolveOrder == null ? cursor : resolveOrder[cursor];
                    WorkItem item = items.get(index);
                    DatabaseRecipeRef ref = item.ref();
                    if (ref != null && (failedRecipes.contains(ref) || unsupportedRecipes.contains(ref))) {
                        pendingProgress++;
                        if (pendingProgress >= parallelFlushBatch) {
                            int done = resolvedCount.addAndGet(pendingProgress);
                            pendingProgress = 0;
                            if (shouldReportProgress(done, items.size())) {
                                progress.update(BuildPhase.resolvingRecords, done, items.size());
                            }
                            logBuildProgress("resolve", done, items.size(), resolveStartNanos, resolveDebugBucket);
                        }
                        continue;
                    }
                    try {
                        capturedFailures.clear();
                        captureScope.bind(
                            item.database().id(),
                            ref,
                            item.entry() == null ? null : item.entry().recipe()
                        );
                        SystemDocumentTemplate template = item.entry() == null
                                ? null
                                : templateFor(
                                    templateCache,
                                    item.database(),
                                    item.entry().systemId(),
                                    item.tags(),
                                    namespaceStringCache,
                                    normalizedTexts,
                                    activePatches
                                );
                        RecordBuildResult result = recordForEntry(
                            item.database(),
                            item.entry(),
                            ref,
                            item.tags(),
                            template,
                            stackSearchCache,
                            namespaceStringCache,
                            localNsStrings,
                            normalizedTexts
                        );
                        if (!capturedFailures.isEmpty()) {
                            failedCount.incrementAndGet();
                            if (resolveStats != null) {
                                resolveStats.failed.increment();
                            }
                            addCapturedFailures(capturedFailures, failedRecipes, failures);
                            logger.warn(
                                "Skipped recipe database record after resolver failure: database={}, system={}, recipe={}",
                                item.database().id(),
                                item.entry() == null ? "<null>" : item.entry().systemId(),
                                ref == null ? "<unknown>" : ref.recipe()
                            );
                        } else if (result.record() != null) {
                            resolved[index] = result.record();
                            if (resolveStats != null) {
                                resolveStats.resolved.increment();
                            }
                        } else {
                            ResolveError error = result.error();
                            recordEmpty(resolveStats, item, error);
                            if (cacheableUnsupported(error)) {
                                unsupportedCount.incrementAndGet();
                            }
                            if (cacheableUnsupported(error) && ref != null && unsupportedRecipes.add(ref)) {
                                if (unsupported != null) {
                                    unsupported.add(
                                        new RecipeDatabaseFailureRegistry.Unsupported(
                                            ref,
                                            item.database().id(),
                                            item.recipeClass(),
                                            error == null ? "" : error.name()
                                        )
                                    );
                                }
                            }
                        }
                    } catch (RuntimeException | LinkageError exception) {
                        failedCount.incrementAndGet();
                        if (resolveStats != null) {
                            resolveStats.failed.increment();
                        }
                        if (ref != null && failedRecipes.add(ref) && failures != null) {
                            failures.add(
                                RecipeDatabaseFailureRegistry.Failure
                                        .from(ref, item.database().id(), item.recipeClass(), exception)
                            );
                        }
                        logger.warn(
                            "Failed to resolve recipe database record: database={}, system={}, recipe={}, recipeClass={}, exception={}, message={}",
                            item.database().id(),
                            item.entry() == null ? "<null>" : item.entry().systemId(),
                            ref == null ? "<unknown>" : ref.recipe(),
                            item.recipeClass(),
                            exception.getClass().getName(),
                            exception.getMessage(),
                            exception
                        );
                    }
                    pendingProgress++;
                    if (pendingProgress >= parallelFlushBatch) {
                        int done = resolvedCount.addAndGet(pendingProgress);
                        pendingProgress = 0;
                        if (shouldReportProgress(done, items.size())) {
                            progress.update(BuildPhase.resolvingRecords, done, items.size());
                        }
                        logBuildProgress("resolve", done, items.size(), resolveStartNanos, resolveDebugBucket);
                    }
                }
            }
            if (pendingProgress > 0) {
                int done = resolvedCount.addAndGet(pendingProgress);
                if (shouldReportProgress(done, items.size())) {
                    progress.update(BuildPhase.resolvingRecords, done, items.size());
                }
                logBuildProgress("resolve", done, items.size(), resolveStartNanos, resolveDebugBucket);
            }
        });
        progress.update(BuildPhase.resolvingRecords, items.size(), items.size());
        logBuildProgress("resolve", items.size(), items.size(), resolveStartNanos, resolveDebugBucket);

        // items were already deduplicated by dedupeWorkItems before resolution;
        // compact resolved records directly without allocating a second 100k+ HashSet.
        ArrayList<RecipeDatabaseRecord> records = new ArrayList<>(items.size());
        progress.update(BuildPhase.dedupingRecords, 0, items.size());
        for (int index = 0; index < resolved.length; index++) {
            RecipeDatabaseRecord record = resolved[index];
            if (record != null) {
                records.add(record);
            }
        }
        progress.update(BuildPhase.dedupingRecords, items.size(), items.size());
        if (failedCount.get() > 0
                || unsupportedCount.get() > 0
                || records.size() != items.size()) {
            logger.info(
                "Resolved recipe database records: workItems={}, records={}, failed={}, unsupported={}, duplicates=0, empty={}",
                items.size(),
                records.size(),
                failedCount.get(),
                unsupportedCount.get(),
                items.size() - records.size() - failedCount.get() - unsupportedCount.get()
            );
        }
        logResolveStats(resolveStats, items.size());
        return records;
    }

    private static int @Nullable [] interleavedResolveOrder(List<WorkItem> items) {
        if (items == null || items.size() <= recordBuildChunk * 4) {
            return null;
        }
        LinkedHashMap<Namespace, IntScratch> bySystem = new LinkedHashMap<>();
        for (int index = 0; index < items.size(); index++) {
            WorkItem item = items.get(index);
            Namespace systemId = item.entry() == null
                    ? CirrusNamespaces.ofInternal("unknown")
                    : item.entry().systemId();
            bySystem.computeIfAbsent(systemId, ignored -> new IntScratch()).add(index);
        }
        if (bySystem.size() <= 1) {
            return null;
        }

        IntScratch[] groups = bySystem.values().toArray(new IntScratch[0]);
        int[] order = new int[items.size()];
        int[] cursors = new int[groups.length];
        int written = 0;
        boolean advanced;
        do {
            advanced = false;
            for (int group = 0; group < groups.length; group++) {
                IntScratch indexes = groups[group];
                int cursor = cursors[group];
                if (cursor >= indexes.size()) {
                    continue;
                }
                int burst = Math.min(recordBuildChunk, indexes.size() - cursor);
                for (int i = 0; i < burst; i++) {
                    order[written++] = indexes.get(cursor + i);
                }
                cursors[group] = cursor + burst;
                advanced = true;
            }
        } while (advanced);

        return written == items.size() ? order : null;
    }

    private static void addCapturedFailures(
        Iterable<RecipeDatabaseFailureRegistry.Failure> capturedFailures,
        Set<DatabaseRecipeRef> failedRecipes,
        Queue<RecipeDatabaseFailureRegistry.Failure> failures
    ) {
        if (capturedFailures == null || failures == null) {
            return;
        }
        for (RecipeDatabaseFailureRegistry.Failure failure : capturedFailures) {
            if (failure == null) {
                continue;
            }
            logger.warn(
                "Captured recipe database resolver failure: database={}, system={}, recipe={}, recipeClass={}, exception={}, message={}",
                failure.database(),
                failure.ref().system(),
                failure.ref().recipe(),
                failure.recipeClass(),
                failure.exception(),
                failure.message(),
                failure.cause()
            );
            if (failure != null && failedRecipes.add(failure.ref())) {
                failures.add(failure);
            }
        }
    }

    private static @Nullable DatabaseRecipeRef recipeRef(@Nullable RecipeEntry<?> entry) {
        if (entry == null) {
            return null;
        }
        try {
            return DatabaseRecipeRef.fromEntry(entry);
        } catch (RuntimeException | LinkageError exception) {
            logger.warn("Failed to read recipe database ref: system={}", entry.systemId(), exception);
            return null;
        }
    }

    private static String recipeClass(@Nullable RecipeEntry<?> entry) {
        if (entry == null || entry.recipe() == null) {
            return "";
        }
        Object recipe = entry.recipe();
        if (recipe instanceof RecipeHolder<?> holder) {
            return "RecipeHolder(" + holder.value().getClass().getName() + ")";
        }
        return recipe.getClass().getName();
    }

    private static boolean cacheableUnsupported(@Nullable ResolveError error) {
        return error == ResolveError.unsupported || error == ResolveError.invalidRecipe;
    }

    private static final class ResolveStats {
        private final LongAdder resolved = new LongAdder();
        private final LongAdder failed = new LongAdder();
        private final LongAdder unsupported = new LongAdder();
        private final LongAdder empty = new LongAdder();
        private final Map<Namespace, LongAdder> unsupportedBySystem = new ConcurrentHashMap<>();
        private final Map<String, LongAdder> unsupportedByClass = new ConcurrentHashMap<>();
        private final Map<ResolveError, LongAdder> unsupportedByError = new ConcurrentHashMap<>();
        private final Map<Namespace, LongAdder> emptyBySystem = new ConcurrentHashMap<>();
        private final Map<String, LongAdder> emptyByClass = new ConcurrentHashMap<>();
        private final Map<ResolveError, LongAdder> emptyByError = new ConcurrentHashMap<>();
    }

    private record RecordBuildResult(@Nullable RecipeDatabaseRecord record, @Nullable ResolveError error) {
        private static RecordBuildResult resolved(RecipeDatabaseRecord record) {
            return new RecordBuildResult(record, null);
        }

        private static RecordBuildResult empty(@Nullable ResolveError error) {
            return new RecordBuildResult(null, error);
        }
    }

    /**
     * Build-scoped memo for the three searchable strings of a stack. One
     * shared map keyed by stack identity feeds all resolve chunks (stacks
     * recur across recipes far beyond a single chunk), and a single holder
     * per key serves display name, content id and type string, so each stack
     * occurrence hashes its key once instead of three times.
     */
    private static final class StackSearchCache {
        private final int limit;
        // Fast path for component-free stacks (95%+ of recipes): keyed directly by content object
        // (e.g. singleton Item / Fluid), avoiding StackKey allocation and DataComponentPatch hashing.
        private final ConcurrentHashMap<Object, CachedStackStrings> plainCache = new ConcurrentHashMap<>(4096);
        private final ConcurrentHashMap<StackKey, CachedStackStrings> cache = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<StackKey, CachedStackStrings> overflow = new ConcurrentHashMap<>();

        private StackSearchCache(int limit) {
            this.limit = Math.max(1, limit);
        }

        private CachedStackStrings strings(ContentStack<?, ?> stack) {
            var patch = stack.componentsPatch();
            if (patch == null || patch.isEmpty()) {
                Object content = stack.content();
                CachedStackStrings plain = plainCache.get(content);
                if (plain != null) {
                    return plain;
                }
                return plainCache.computeIfAbsent(content, ignored -> new CachedStackStrings());
            }
            StackKey key = StackKey.of(stack);
            CachedStackStrings cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
            if (cache.size() >= limit) {
                return overflow.computeIfAbsent(key, ignored -> new CachedStackStrings());
            }
            return cache.computeIfAbsent(key, ignored -> new CachedStackStrings());
        }
    }

    private static final class CachedStackStrings {
        private volatile @Nullable String displayName;
        private volatile @Nullable String contentId;
        private volatile @Nullable String typeString;

        // racy single-flight: several workers may compute the same string once, but
        // the cost is a cheap derivation and this stays lock-free on the hot path
        private <T, S> String displayName(ContentStack<T, S> stack) {
            String value = displayName;
            if (value == null) {
                value = RecipeDatabaseIndex.displayName(stack);
                displayName = value;
            }
            return value;
        }

        private <T, S> String contentId(ContentStack<T, S> stack) {
            String value = contentId;
            if (value == null) {
                value = RecipeDatabaseIndex.contentId(stack);
                contentId = value;
            }
            return value;
        }

        private <T, S> String typeString(ContentStack<T, S> stack) {
            String value = typeString;
            if (value == null) {
                value = stack.type().toString(stack.value());
                typeString = value;
            }
            return value;
        }
    }

    private record StackKey(Object type, Object content, Object components) {
        private static StackKey of(ContentStack<?, ?> stack) {
            return new StackKey(stack.type(), stack.content(), stack.componentsPatch());
        }
    }

    private record SystemTemplateKey(String databaseId, Namespace systemId, List<Namespace> systemTags) {}

    private record SystemDocumentTemplate(
        String systemIdStr,
        int systemIdNorm,
        String systemRoot,
        int systemRootNorm,
        String dbId,
        int dbIdNorm,
        String dbName,
        int dbNameNorm,
        String dbKindName,
        int dbKindNorm,
        String[] tagStrings,
        int[] tagNormIds,
        boolean hasJunkOrDuplicate,
        int junkOrDuplicateNorm,
        List<JeiNormalizationPatch> matchingPatches,
        RecipeDatabaseSearchDocument.Builder.SharedFieldPayload systemPayload,
        RecipeDatabaseSearchDocument.Builder.SharedFieldPayload dbPayload,
        RecipeDatabaseSearchDocument.Builder.SharedFieldPayload profilePayload,
        RecipeDatabaseSearchDocument.Builder.SharedFieldPayload contextPayload,
        RecipeDatabaseSearchDocument.Builder.@Nullable SharedFieldPayload tagPayload
    ) {}

    private static RecipeDatabaseSearchDocument.Builder.SharedFieldPayload buildSharedPayload(
        SearchField targetField,
        String[] rawValues,
        int[] normIds
    ) {
        int n = rawValues.length;
        ArrayList<String> uniqRaw = new ArrayList<>(n);
        IntScratch uniqNorm = new IntScratch();
        for (int i = 0; i < n; i++) {
            String raw = rawValues[i];
            int nid = normIds[i];
            if (raw == null || raw.isBlank()) {
                continue;
            }
            boolean dup = false;
            for (int j = 0; j < uniqNorm.size(); j++) {
                if (uniqNorm.get(j) == nid) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                uniqRaw.add(raw);
                uniqNorm.add(nid);
            }
        }
        int sz = uniqRaw.size();
        byte[] srcIds = new byte[sz];
        Arrays.fill(srcIds, (byte) targetField.id());
        return new RecipeDatabaseSearchDocument.Builder.SharedFieldPayload(
            uniqRaw.toArray(new String[0]),
            uniqNorm.toArray(),
            srcIds
        );
    }

    private static SystemDocumentTemplate templateFor(
        ConcurrentHashMap<SystemTemplateKey, SystemDocumentTemplate> cache,
        DatabaseDefinition database,
        Namespace systemId,
        List<Namespace> systemTags,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        NormalizedTextDictionary normalizedTexts,
        List<JeiNormalizationPatch> activePatches
    ) {
        SystemTemplateKey key = new SystemTemplateKey(database.id(), systemId, systemTags);
        SystemDocumentTemplate cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        return cache.computeIfAbsent(key, ignored -> {
            String systemIdStr = namespaceString(namespaceStringCache, systemId);
            String systemRoot = systemId.root();
            String dbId = database.id();
            String dbName = database.name();
            String dbKindName = database.kind().name();
            int systemIdNorm = RecipeDatabaseSearchDocument.internValue(normalizedTexts, systemIdStr);
            int systemRootNorm = RecipeDatabaseSearchDocument.internValue(normalizedTexts, systemRoot);
            int dbIdNorm = RecipeDatabaseSearchDocument.internValue(normalizedTexts, dbId);
            int dbNameNorm = RecipeDatabaseSearchDocument.internValue(normalizedTexts, dbName);
            int dbKindNorm = RecipeDatabaseSearchDocument.internValue(normalizedTexts, dbKindName);
            int tagCount = systemTags.size();
            String[] tagStrings = new String[tagCount];
            int[] tagNormIds = new int[tagCount];
            boolean junkOrDup = false;
            for (int i = 0; i < tagCount; i++) {
                Namespace tag = systemTags.get(i);
                String str = namespaceString(namespaceStringCache, tag);
                tagStrings[i] = str;
                tagNormIds[i] = RecipeDatabaseSearchDocument.internValue(normalizedTexts, str);
                if (RecipeSystemTags.displayOnly.equals(tag) || RecipeSystemTags.mirrorDuplicate.equals(tag)) {
                    junkOrDup = true;
                }
            }
            int junkNorm = junkOrDup
                    ? RecipeDatabaseSearchDocument.internValue(normalizedTexts, CanonicalRecipeTag.junkOrDuplicate.id())
                    : -1;
            List<JeiNormalizationPatch> relevantPatches = List.of();
            if (!activePatches.isEmpty()) {
                ArrayList<JeiNormalizationPatch> filtered = new ArrayList<>();
                for (JeiNormalizationPatch patch : activePatches) {
                    boolean sysMatch = patch.matchSystemIds().isEmpty() || patch.matchSystemIds().contains(systemId);
                    if (sysMatch && (!patch.matchSystemIds().isEmpty() || !patch.matchRecipeIdSubstring().isEmpty())) {
                        filtered.add(patch);
                    }
                }
                if (!filtered.isEmpty()) {
                    relevantPatches = List.copyOf(filtered);
                }
            }
            // Pre-build immutable per-field payloads shared by all records of this (database, system)
            String[] sysRaws = new String[1 + tagCount];
            int[] sysNorms = new int[1 + tagCount];
            sysRaws[0] = systemIdStr;
            sysNorms[0] = systemIdNorm;
            System.arraycopy(tagStrings, 0, sysRaws, 1, tagCount);
            System.arraycopy(tagNormIds, 0, sysNorms, 1, tagCount);
            var systemPayload = buildSharedPayload(CirrusSearchFields.system, sysRaws, sysNorms);

            var dbPayload = buildSharedPayload(
                CirrusSearchFields.db,
                new String[]{dbId, dbName},
                new int[]{dbIdNorm, dbNameNorm}
            );

            String[] profRaws = new String[1 + tagCount];
            int[] profNorms = new int[1 + tagCount];
            profRaws[0] = dbKindName;
            profNorms[0] = dbKindNorm;
            System.arraycopy(tagStrings, 0, profRaws, 1, tagCount);
            System.arraycopy(tagNormIds, 0, profNorms, 1, tagCount);
            var profilePayload = buildSharedPayload(CirrusSearchFields.profile, profRaws, profNorms);

            String[] ctxRaws = new String[2 + tagCount];
            int[] ctxNorms = new int[2 + tagCount];
            ctxRaws[0] = systemIdStr;
            ctxNorms[0] = systemIdNorm;
            ctxRaws[1] = dbKindName;
            ctxNorms[1] = dbKindNorm;
            System.arraycopy(tagStrings, 0, ctxRaws, 2, tagCount);
            System.arraycopy(tagNormIds, 0, ctxNorms, 2, tagCount);
            var contextPayload = buildSharedPayload(CirrusSearchFields.context, ctxRaws, ctxNorms);

            RecipeDatabaseSearchDocument.Builder.@Nullable SharedFieldPayload tagPayload = null;
            if (tagCount > 0 || junkOrDup) {
                int tLen = tagCount + (junkOrDup ? 1 : 0);
                String[] tRaws = new String[tLen];
                int[] tNorms = new int[tLen];
                System.arraycopy(tagStrings, 0, tRaws, 0, tagCount);
                System.arraycopy(tagNormIds, 0, tNorms, 0, tagCount);
                if (junkOrDup) {
                    tRaws[tagCount] = CanonicalRecipeTag.junkOrDuplicate.id();
                    tNorms[tagCount] = junkNorm;
                }
                tagPayload = buildSharedPayload(CirrusSearchFields.tag, tRaws, tNorms);
            }

            return new SystemDocumentTemplate(
                systemIdStr,
                systemIdNorm,
                systemRoot,
                systemRootNorm,
                dbId,
                dbIdNorm,
                dbName,
                dbNameNorm,
                dbKindName,
                dbKindNorm,
                tagStrings,
                tagNormIds,
                junkOrDup,
                junkNorm,
                relevantPatches,
                systemPayload,
                dbPayload,
                profilePayload,
                contextPayload,
                tagPayload
            );
        });
    }

    private static RecordBuildResult recordForEntry(
        DatabaseDefinition database,
        RecipeEntry<?> entry,
        @Nullable DatabaseRecipeRef ref,
        List<Namespace> systemTags,
        @Nullable SystemDocumentTemplate template,
        StackSearchCache cache,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        HashMap<Namespace, String> localNsStrings,
        NormalizedTextDictionary normalizedTexts
    ) {
        if (entry == null || template == null) {
            return RecordBuildResult.empty(ResolveError.unsupported);
        }
        ResolveResult result = entry.resolveResult(ResolveContext.empty());
        RecipeProjection resolvedProjection = result.projection();
        if (resolvedProjection == null) {
            return RecordBuildResult.empty(result.error());
        }
        RecipeProjection projection = resolvedProjection.snapshot();
        RecipeDatabaseSearchDocument searchDocument = document(
            entry,
            ref,
            template,
            projection,
            cache,
            namespaceStringCache,
            localNsStrings,
            normalizedTexts
        );
        return RecordBuildResult
                .resolved(new RecipeDatabaseRecord(entry, database, searchDocument, projection, systemTags));
    }

    private static String localNamespaceString(
        HashMap<Namespace, String> localCache,
        ConcurrentHashMap<Namespace, String> sharedCache,
        Namespace namespace
    ) {
        String cached = localCache.get(namespace);
        if (cached != null) {
            return cached;
        }
        String resolved = namespaceString(sharedCache, namespace);
        localCache.put(namespace, resolved);
        return resolved;
    }

    private static String namespaceString(ConcurrentHashMap<Namespace, String> cache, Namespace namespace) {
        String cached = cache.get(namespace);
        if (cached != null) {
            return cached;
        }
        String computed = namespace.toString();
        String prev = cache.putIfAbsent(namespace, computed);
        return prev != null ? prev : computed;
    }

    private static void recordEmpty(@Nullable ResolveStats stats, WorkItem item, @Nullable ResolveError error) {
        if (stats == null) {
            return;
        }
        ResolveError effectiveError = error == null ? ResolveError.unsupported : error;
        Namespace systemId = item.entry() == null ? CirrusNamespaces.ofInternal("unknown") : item.entry().systemId();
        String recipeClass = item.recipeClass();
        if (cacheableUnsupported(effectiveError)) {
            stats.unsupported.increment();
            stats.unsupportedByError.computeIfAbsent(effectiveError, ignored -> new LongAdder()).increment();
            stats.unsupportedBySystem.computeIfAbsent(systemId, ignored -> new LongAdder()).increment();
            stats.unsupportedByClass.computeIfAbsent(recipeClass, ignored -> new LongAdder()).increment();
            return;
        }
        stats.empty.increment();
        stats.emptyByError.computeIfAbsent(effectiveError, ignored -> new LongAdder()).increment();
        stats.emptyBySystem.computeIfAbsent(systemId, ignored -> new LongAdder()).increment();
        stats.emptyByClass.computeIfAbsent(recipeClass, ignored -> new LongAdder()).increment();
    }

    private static void logResolveStats(@Nullable ResolveStats stats, int total) {
        if (stats == null) {
            return;
        }
        long failed = stats.failed.sum();
        long unsupported = stats.unsupported.sum();
        long empty = stats.empty.sum();
        if (failed <= 0 && unsupported <= 0 && empty <= 0) {
            return;
        }
        logger.info(
            "Recipe database resolve summary: workItems={}, resolved={}, failed={}, unsupported={}, empty={}",
            total,
            stats.resolved.sum(),
            failed,
            unsupported,
            empty
        );
        logger.info(
            "Recipe database resolve unsupported top systems: {}",
            topCounts(stats.unsupportedBySystem, stats.unsupportedBySystem.size(), stats.unsupportedBySystem.size())
        );
        logger.info(
            "Recipe database resolve unsupported top classes: {}",
            topCounts(stats.unsupportedByClass, stats.unsupportedByClass.size(), stats.unsupportedByClass.size())
        );
        logger.info(
            "Recipe database resolve empty top systems: {}",
            topCounts(stats.emptyBySystem, stats.emptyBySystem.size(), stats.emptyBySystem.size())
        );
        logger.info(
            "Recipe database resolve empty top classes: {}",
            topCounts(stats.emptyByClass, stats.emptyByClass.size(), stats.emptyByClass.size())
        );
        if (logger.isDebugEnabled()) {
            logger.debug(
                "Recipe database resolve empty by error: {}",
                topCounts(stats.emptyByError, stats.emptyByError.size(), stats.emptyByError.size())
            );
            logger.debug(
                "Recipe database resolve unsupported by error: {}",
                topCounts(stats.unsupportedByError, stats.unsupportedByError.size(), stats.unsupportedByError.size())
            );
        }
    }

    private static <T> List<String> topCounts(Map<T, LongAdder> counts, int limit, int debugLimit) {
        if (counts == null || counts.isEmpty() || limit <= 0) {
            return List.of();
        }
        int max = logger.isDebugEnabled() ? Math.max(limit, debugLimit) : Math.min(limit, statsTopLimit);
        ArrayList<Map.Entry<T, LongAdder>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((left, right) -> {
            int cmp = Long.compare(right.getValue().sum(), left.getValue().sum());
            if (cmp != 0) {
                return cmp;
            }
            return String.valueOf(left.getKey()).compareTo(String.valueOf(right.getKey()));
        });
        ArrayList<String> out = new ArrayList<>(Math.min(max, entries.size()));
        int index = 0;
        for (Map.Entry<T, LongAdder> entry : entries) {
            if (index++ >= max) {
                break;
            }
            out.add(entry.getKey() + "=" + entry.getValue().sum());
        }
        return out;
    }

    private static RecipeDatabaseSearchDocument document(
        RecipeEntry<?> entry,
        @Nullable DatabaseRecipeRef ref,
        SystemDocumentTemplate template,
        @Nullable RecipeProjection projection,
        StackSearchCache cache,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        HashMap<Namespace, String> localNsStrings,
        NormalizedTextDictionary normalizedTexts
    ) {
        RecipeDatabaseSearchDocument.Builder builder = RecipeDatabaseSearchDocument.builder(normalizedTexts);
        ResourceLocation id = ref != null ? ref.recipe() : entry.id();
        String idStr = id == null ? null : id.toString();
        String ownerNs = id != null ? id.getNamespace() : template.systemRoot();
        builder.recipeIdentity(idStr == null ? entry.toString() : idStr, id == null ? null : id.getPath(), ownerNs);
        if (id != null) {
            builder.text(CirrusSearchFields.mod, id.getNamespace());
        }
        builder.sharedField(CirrusSearchFields.system, template.systemPayload());
        builder.sharedField(CirrusSearchFields.db, template.dbPayload());
        builder.sharedField(CirrusSearchFields.profile, template.profilePayload());
        builder.preInternedText(CirrusSearchFields.mod, template.systemRoot(), template.systemRootNorm());
        builder.sharedField(CirrusSearchFields.context, template.contextPayload());
        if (template.tagPayload() != null) {
            builder.sharedField(CirrusSearchFields.tag, template.tagPayload());
        }
        // Mirror searchable system/db terms onto text channel using pre-interned ids and exact source weights
        builder.preInternedText(
            CirrusSearchFields.text,
            template.systemIdStr(),
            CirrusSearchFields.system,
            template.systemIdNorm()
        );
        builder.preInternedText(
            CirrusSearchFields.text,
            template.dbName(),
            CirrusSearchFields.db,
            template.dbNameNorm()
        );
        String[] tagStrings = template.tagStrings();
        int[] tagNormIds = template.tagNormIds();
        for (int i = 0; i < tagStrings.length; i++) {
            builder.preInternedText(CirrusSearchFields.text, tagStrings[i], CirrusSearchFields.system, tagNormIds[i]);
        }
        List<JeiNormalizationPatch> matchingPatches = template.matchingPatches();
        if (!matchingPatches.isEmpty()) {
            String recipeIdStr = idStr == null ? "" : idStr;
            for (JeiNormalizationPatch patch : matchingPatches) {
                boolean idMatch = patch.matchRecipeIdSubstring().isEmpty()
                        || recipeIdStr.contains(patch.matchRecipeIdSubstring());
                if (idMatch) {
                    for (Namespace addedSysTag : patch.systemTagsToAdd()) {
                        builder.text(CirrusSearchFields.tag, localNamespaceString(localNsStrings, namespaceStringCache, addedSysTag));
                        if (RecipeSystemTags.displayOnly.equals(addedSysTag)
                                || RecipeSystemTags.mirrorDuplicate.equals(addedSysTag)) {
                            builder.text(CirrusSearchFields.tag, CanonicalRecipeTag.junkOrDuplicate.id());
                        }
                    }
                    for (CanonicalRecipeTag cTag : patch.canonicalTagsToAdd()) {
                        builder.text(CirrusSearchFields.tag, cTag.id());
                    }
                }
            }
        }
        if (projection != null) {
            addProjection(builder, projection, cache, namespaceStringCache, localNsStrings);
        }
        return builder.build();
    }

    private static void addProjection(
        RecipeDatabaseSearchDocument.Builder builder,
        RecipeProjection projection,
        StackSearchCache cache,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        HashMap<Namespace, String> localNsStrings
    ) {
        for (ProjectionSlot<InputContent> input : projection.inputs()) {
            addContent(builder, CirrusSearchFields.in, input.content(), cache, namespaceStringCache, localNsStrings);
            if (input.content().notConsumed()) {
                addContent(builder, CirrusSearchFields.cat, input.content(), cache, namespaceStringCache, localNsStrings);
            }
        }
        for (ProjectionSlot<OutputContent> output : projection.outputs()) {
            addContent(builder, CirrusSearchFields.out, output.content(), cache, namespaceStringCache, localNsStrings);
            if (output.content().chance() < RecipeContent.MAX_CHANCE) {
                addContent(builder, CirrusSearchFields.byproduct, output.content(), cache, namespaceStringCache, localNsStrings);
            }
        }
    }

    private static void addContent(
        RecipeDatabaseSearchDocument.Builder builder,
        SearchField field,
        RecipeContent content,
        StackSearchCache cache,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        HashMap<Namespace, String> localNsStrings
    ) {
        if (content == null || content.isEmpty()) {
            return;
        }
        builder.number(field, content.amount());
        builder.number(CirrusSearchFields.chance, content.chance());
        switch (content) {
            case StackContent<?, ?> stack -> addStack(builder, field, stack.content(), content.amount(), cache);
            case StackListContent list -> {
                for (var stack : list.stacks()) {
                    addStack(builder, field, stack, content.amount(), cache);
                }
            }
            case TypedStackListContent<?, ?> list -> {
                for (var stack : list.stacks()) {
                    addStack(builder, field, stack, content.amount(), cache);
                }
            }
            case TagStackContent<?> tag -> {
                String tagStr = tag.tagKey().location().toString();
                builder.searchableContent(idField(field), tagStr, content.amount(), ContentKind.tagId);
                builder.text(CirrusSearchFields.tag, tagStr);
            }
            case ValueContent<?> value ->
                addValue(builder, field, value.content(), content.amount(), namespaceStringCache, localNsStrings);
            default -> {}
        }
    }

    private static <T, S> void addStack(
        RecipeDatabaseSearchDocument.Builder builder,
        SearchField field,
        ContentStack<T, S> stack,
        double amount,
        StackSearchCache cache
    ) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        CachedStackStrings strings = cache.strings(stack);
        ContentKind nameKind = stack.isFluid()
                ? ContentKind.fluidName
                : stack.isItem() ? ContentKind.itemName : ContentKind.otherName;
        ContentKind idKind = stack.isFluid()
                ? ContentKind.fluidId
                : stack.isItem() ? ContentKind.itemId : ContentKind.otherId;
        if (stack.isItem() || stack.isFluid()) {
            builder.searchableContent(field, strings.displayName(stack), amount, nameKind);
        } else {
            builder.searchableContent(field, strings.typeString(stack), amount, nameKind);
        }
        builder.searchableContent(idField(field), strings.contentId(stack), amount, idKind);
        builder.searchableContent(idField(field), strings.typeString(stack), amount, idKind);
    }

    private static <T> void addValue(
        RecipeDatabaseSearchDocument.Builder builder,
        SearchField field,
        ContentValue<T> value,
        double amount,
        ConcurrentHashMap<Namespace, String> namespaceStringCache,
        HashMap<Namespace, String> localNsStrings
    ) {
        if (value == null) {
            return;
        }
        Namespace typeId = value.type().typeId();
        builder.searchableContent(field, value.type().toString(value.content()), amount, ContentKind.otherName);
        builder.searchableContent(
            idField(field),
            localNamespaceString(localNsStrings, namespaceStringCache, typeId),
            amount,
            ContentKind.otherId
        );
        builder.number(field, value.value());
        if (typeId.path().contains("time")) {
            builder.number(CirrusSearchFields.time, value.value());
        }
        if (typeId.path().contains("energy")) {
            builder.number(CirrusSearchFields.energy, value.value());
        }
    }

    private static SearchField idField(SearchField field) {
        if (field == CirrusSearchFields.in) return CirrusSearchFields.inId;
        if (field == CirrusSearchFields.out) return CirrusSearchFields.outId;
        if (field == CirrusSearchFields.cat) return CirrusSearchFields.catId;
        if (field == CirrusSearchFields.byproduct) return CirrusSearchFields.byproductId;
        return field;
    }

    private static <T, S> String displayName(ContentStack<T, S> stack) {
        return stack.type().toItemStack(stack).getHoverName().getString();
    }

    private static <T, S> String contentId(ContentStack<T, S> stack) {
        ResourceLocation location = stack.contentType().getLocation(stack.content());
        return location == null ? stack.type().toString(stack.value()) : location.toString();
    }

    private static Map<Namespace, List<Namespace>> normalizeSystemTags(Map<Namespace, List<Namespace>> systemTags) {
        if (systemTags == null || systemTags.isEmpty()) {
            return Map.of();
        }
        Map<Namespace, List<Namespace>> out = new LinkedHashMap<>();
        for (Map.Entry<Namespace, List<Namespace>> entry : systemTags.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                continue;
            }
            ArrayList<Namespace> tags = new ArrayList<>(entry.getValue().size());
            for (Namespace tag : entry.getValue()) {
                if (tag != null && !tags.contains(tag)) {
                    tags.add(tag);
                }
            }
            tags.sort(Comparator.naturalOrder());
            if (!tags.isEmpty()) {
                out.put(entry.getKey(), List.copyOf(tags));
            }
        }
        return Map.copyOf(out);
    }

    private static String formatNumberCandidate(double value) {
        if (Math.rint(value) == value) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }

    private static Comparator<DatabaseDefinition> databaseOrder() {
        return Comparator.comparingInt(DatabaseDefinition::priority)
                .thenComparingInt(definition -> definition.kind().defaultRank()).thenComparing(DatabaseDefinition::id);
    }

    private record RawWorkItem(
        DatabaseDefinition database,
        RecipeEntry<?> entry,
        List<Namespace> tags
    ) {}

    private static ArrayList<WorkItem> buildWorkItems(List<RawWorkItem> rawItems) {
        int n = rawItems.size();
        if (n == 0) {
            return new ArrayList<>(0);
        }
        WorkItem[] built = new WorkItem[n];
        if (n >= 2048 && sharedWorkers > 1) {
            parallelChunks(n, 256, "cirrus-database-ref-", (from, to) -> {
                for (int i = from; i < to; i++) {
                    RawWorkItem raw = rawItems.get(i);
                    built[i] = new WorkItem(raw.database(), raw.entry(), raw.tags());
                }
            });
        } else {
            for (int i = 0; i < n; i++) {
                RawWorkItem raw = rawItems.get(i);
                built[i] = new WorkItem(raw.database(), raw.entry(), raw.tags());
            }
        }
        ArrayList<WorkItem> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(built[i]);
        }
        return out;
    }

    private record WorkItem(
        DatabaseDefinition database,
        RecipeEntry<?> entry,
        List<Namespace> tags,
        @Nullable DatabaseRecipeRef ref
    ) {
        private WorkItem(DatabaseDefinition database, RecipeEntry<?> entry, List<Namespace> tags) {
            this(database, entry, tags, recipeRef(entry));
        }

        private String recipeClass() {
            return RecipeDatabaseIndex.recipeClass(entry);
        }
    }

    private static WorkItemDedupResult dedupeWorkItemsBySystemParallel(List<WorkItem> items) {
        // Items are contiguous per system when built from a single database; partition by systemId
        // and dedupe each system concurrently since DatabaseRecipeRef includes system().
        LinkedHashMap<Namespace, ArrayList<WorkItem>> bySystem = new LinkedHashMap<>();
        for (WorkItem item : items) {
            Namespace sys = item.entry() == null ? CirrusNamespaces.ofInternal("unknown") : item.entry().systemId();
            bySystem.computeIfAbsent(sys, ignored -> new ArrayList<>()).add(item);
        }
        if (bySystem.size() <= 1) {
            return dedupeWorkItems(items);
        }
        @SuppressWarnings("unchecked")
        ArrayList<WorkItem>[] groups = bySystem.values().toArray(new ArrayList[0]);
        WorkItemDedupResult[] partial = new WorkItemDedupResult[groups.length];
        parallelRanges(groups.length, "cirrus-database-dedup-", (from, to) -> {
            for (int g = from; g < to; g++) {
                partial[g] = dedupeWorkItems(groups[g]);
            }
        });
        int totalSize = 0;
        int totalDups = 0;
        for (WorkItemDedupResult res : partial) {
            totalSize += res.items().size();
            totalDups += res.duplicates();
        }
        ArrayList<WorkItem> merged = new ArrayList<>(totalSize);
        for (WorkItemDedupResult res : partial) {
            merged.addAll(res.items());
        }
        return new WorkItemDedupResult(merged, totalDups);
    }

    private static WorkItemDedupResult dedupeWorkItems(List<WorkItem> items) {
        if (items.size() <= 1) {
            return new WorkItemDedupResult(new ArrayList<>(items), 0);
        }
        ArrayList<WorkItem> deduped = new ArrayList<>(items.size());
        Set<DatabaseRecipeRef> seenRefs = HashSet.newHashSet(items.size());
        Set<RecipeEntry<?>> seenEntriesWithoutRef = new HashSet<>();
        int duplicates = 0;
        for (WorkItem item : items) {
            DatabaseRecipeRef ref = item.ref();
            boolean first = ref == null ? seenEntriesWithoutRef.add(item.entry()) : seenRefs.add(ref);
            if (first) {
                deduped.add(item);
            } else {
                duplicates++;
            }
        }
        return new WorkItemDedupResult(deduped, duplicates);
    }

    private record WorkItemDedupResult(ArrayList<WorkItem> items, int duplicates) {}

    @FunctionalInterface
    private interface RangeTask {
        void run(int fromInclusive, int toExclusive);
    }

    private static void parallelChunks(int total, int chunkSize, String threadNamePrefix, RangeTask task) {
        if (total <= 0) {
            return;
        }
        int workers = Math.min(total, sharedWorkers);
        if (workers <= 1 || total < workers * 2) {
            task.run(0, total);
            return;
        }
        int chunk = Math.max(1, chunkSize);
        AtomicInteger next = new AtomicInteger();
        try {
            ArrayList<Future<?>> futures = new ArrayList<>(workers);
            for (int worker = 0; worker < workers; worker++) {
                futures.add(sharedPool.submit(() -> {
                    while (true) {
                        int from = next.getAndAdd(chunk);
                        if (from >= total) {
                            return;
                        }
                        task.run(from, Math.min(total, from + chunk));
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while building recipe database records", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Failed to build recipe database records", exception.getCause());
        }
    }

    private static void parallelRanges(int total, String threadNamePrefix, RangeTask task) {
        if (total <= 0) {
            return;
        }
        int workers = Math.min(total, sharedWorkers);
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
            throw new IllegalStateException("Interrupted while building recipe database records", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Failed to build recipe database records", exception.getCause());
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

    private static boolean shouldReportProgress(int done, int total) {
        if (total <= 0 || done == total) {
            return true;
        }
        if (done < 1024) {
            return (done & 63) == 0;
        }
        return (done & 1023) == 0;
    }

    private static void logBuildProgress(
        String stage,
        int done,
        int total,
        long startNanos,
        @Nullable AtomicInteger lastBucket
    ) {
        if (!logger.isDebugEnabled() || lastBucket == null || total <= 0) {
            return;
        }
        int bucket = done >= total ? Integer.MAX_VALUE : done >>> 15;
        while (true) {
            int previous = lastBucket.get();
            if (bucket <= previous) {
                return;
            }
            if (lastBucket.compareAndSet(previous, bucket)) {
                break;
            }
        }
        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        long elapsedMs = nanosToMillis(elapsedNanos);
        long ratePerSecond = elapsedNanos <= 0 ? 0L : done * 1_000_000_000L / elapsedNanos;
        Runtime runtime = Runtime.getRuntime();
        long usedMiB = (runtime.totalMemory() - runtime.freeMemory()) >> 20;
        long committedMiB = runtime.totalMemory() >> 20;
        logger.debug(
            "Recipe database build progress: stage={}, done={}, total={}, percent={}%, elapsedMs={}, ratePerSecond={}, heapUsedMiB={}, heapCommittedMiB={}",
            stage,
            done,
            total,
            total == 0 ? 100 : done * 100L / total,
            elapsedMs,
            ratePerSecond,
            usedMiB,
            committedMiB
        );
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    private static final class IntScratch {
        private int[] values = new int[8];
        private int size;

        private void add(int value) {
            if (size >= values.length) {
                values = Arrays.copyOf(values, values.length + Math.max(8, values.length));
            }
            values[size++] = value;
        }

        private int get(int index) {
            return values[index];
        }

        private int size() {
            return size;
        }

        private int[] toArray() {
            return size == 0 ? new int[0] : Arrays.copyOf(values, size);
        }
    }
}
