package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseDefinition;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseKind;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.database.search.NormalizedTextDictionary;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.planning.bridge.CirrusCatalogAdapter;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RecipeResolutionAndCachingTest {

    private @Nullable RecipeApiImpl previousApi;

    @BeforeEach
    void capturePreviousApi() {
        RecipeApi current = RecipeApiImpl.instance();
        previousApi = current instanceof RecipeApiImpl impl ? impl : null;
    }

    @AfterEach
    void restorePreviousApi() {
        if (previousApi != null) {
            RecipeApiImpl.attach(previousApi);
        }
    }

    @Test
    void ingredientCacheMatchesDirectApiForAllVanillaFormsAndInvalidatesOnAttach() {
        InternalIngredientCache.invalidateAll();

        Ingredient empty = Ingredient.EMPTY;
        Ingredient singleA = Ingredient.of(Items.IRON_INGOT);
        Ingredient singleB = Ingredient.of(Items.IRON_INGOT);
        Ingredient multi = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS);
        TagKey<Item> tagKey = TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:planks"));
        Ingredient tagA = Ingredient.of(tagKey);
        Ingredient tagB = Ingredient.of(tagKey);

        ItemStack namedStack = new ItemStack(Items.DIAMOND);
        namedStack.set(DataComponents.CUSTOM_NAME, Component.literal("Special Diamond"));
        Ingredient componentIngredient = Ingredient.of(namedStack);

        assertInputContentEquivalent(InputContent.fromItemIngredient(empty), InternalIngredientCache.fromItemIngredient(empty));
        assertSame(InputContent.empty, InternalIngredientCache.fromItemIngredient(empty));

        InputContent directSingle = InputContent.fromItemIngredient(singleA);
        InputContent cachedSingleA = InternalIngredientCache.fromItemIngredient(singleA);
        InputContent cachedSingleB = InternalIngredientCache.fromItemIngredient(singleB);
        assertInputContentEquivalent(directSingle, cachedSingleA);
        assertSame(cachedSingleA, cachedSingleB, "Distinct plain-item Ingredients for same Item should share cached InputContent");

        InputContent directTag = InputContent.fromItemIngredient(tagA);
        InputContent cachedTagA = InternalIngredientCache.fromItemIngredient(tagA);
        InputContent cachedTagB = InternalIngredientCache.fromItemIngredient(tagB);
        assertInputContentEquivalent(directTag, cachedTagA);
        assertSame(cachedTagA, cachedTagB, "Distinct tag Ingredients for same TagKey should share cached InputContent");

        InputContent directMulti = InputContent.fromItemIngredient(multi);
        InputContent cachedMulti1 = InternalIngredientCache.fromItemIngredient(multi);
        InputContent cachedMulti2 = InternalIngredientCache.fromItemIngredient(multi);
        assertInputContentEquivalent(directMulti, cachedMulti1);
        assertSame(cachedMulti1, cachedMulti2, "Repeated multi-item Ingredient should hit identity cache");

        InputContent directComp = InputContent.fromItemIngredient(componentIngredient);
        InputContent cachedComp1 = InternalIngredientCache.fromItemIngredient(componentIngredient);
        InputContent cachedComp2 = InternalIngredientCache.fromItemIngredient(componentIngredient);
        assertInputContentEquivalent(directComp, cachedComp1);
        assertSame(cachedComp1, cachedComp2);

        // Re-attaching RecipeApiImpl must invalidate InternalIngredientCache
        RecipeApiImpl.attach(new RecipeApiImpl(new RecipeApiRegistryBuilder()));
        InputContent afterAttachSingle = InternalIngredientCache.fromItemIngredient(singleA);
        assertInputContentEquivalent(directSingle, afterAttachSingle);
        assertNotSame(cachedSingleA, afterAttachSingle, "RecipeApiImpl.attach must invalidate InternalIngredientCache");
    }

    @Test
    void pooledSearchDocumentBuilderSupportsNestedBuildersAndRepeatedBuild() {
        var dict = new NormalizedTextDictionary();
        var outer = RecipeDatabaseSearchDocument.builder(dict);
        outer.searchableText(CirrusSearchFields.name, "Outer Recipe");

        var inner = RecipeDatabaseSearchDocument.builder(dict);
        inner.searchableText(CirrusSearchFields.name, "Inner Recipe");
        var innerDoc = inner.build();
        var outerDoc1 = outer.build();
        var outerDoc2 = outer.build();

        assertEquals(1, innerDoc.rawText(CirrusSearchFields.name).length);
        assertEquals("Inner Recipe", innerDoc.rawText(CirrusSearchFields.name)[0]);
        assertEquals(1, outerDoc1.rawText(CirrusSearchFields.name).length);
        assertEquals("Outer Recipe", outerDoc1.rawText(CirrusSearchFields.name)[0]);
        assertSame(outerDoc1, outerDoc2);
    }

    @Test
    void parallelSearchEngineBuildPreservesExactContainsAndTokenSuggestions() {
        int count = 512;
        List<CountingRecipe> recipes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            recipes.add(new CountingRecipe("atm_recipe_" + i, Items.DIAMOND, Items.EMERALD, false));
        }
        Namespace sysId = Namespace.of("test", "atm_scale");
        CountingSystem system = new CountingSystem(sysId, recipes);
        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        RecipeApiImpl.attach(new RecipeApiImpl(builder));

        DatabaseDefinition db = new DatabaseDefinition(
            "test:atm_db",
            "ATM Scale DB",
            DatabaseKind.system,
            true,
            0,
            List.of(sysId)
        );
        RecipeDatabaseIndex index = RecipeDatabaseIndex.build(
            List.of(db),
            Lists.immutable.of(system),
            Map.of()
        );
        assertEquals(count, index.records().size());
        assertEquals(1, index.search("id:=test:atm_recipe_255").size());
        assertEquals(count, index.search("in:diamond").size());
        assertEquals(count, index.search("out:emerald").size());
        assertFalse(index.tokenSuggestions("atm", 10).isEmpty());
    }

    private static void assertInputContentEquivalent(InputContent expected, InputContent actual) {
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected.isEmpty(), actual.isEmpty());
        assertEquals(expected.amount(), actual.amount());
        assertEquals(expected.chance(), actual.chance());
        assertEquals(expected.recipeType(), actual.recipeType());
        assertEquals(expected.toString(), actual.toString());
        var expectedVariants = expected.enumerate().toList();
        var actualVariants = actual.enumerate().toList();
        assertEquals(expectedVariants.size(), actualVariants.size());
        for (int i = 0; i < expectedVariants.size(); i++) {
            assertEquals(expectedVariants.get(i).toString(), actualVariants.get(i).toString());
            assertTrue(expected.satisfy(actualVariants.get(i)));
            assertTrue(actual.satisfy(expectedVariants.get(i)));
        }
    }

    @Test
    void contextFreeResolveCachesOnlyEmptyContextAndDoesNotCacheExceptionsOrSwapSystems() {
        Namespace sysId = Namespace.of("test", "resolve_cache");
        CountingRecipe r1 = new CountingRecipe("r1", Items.IRON_INGOT, Items.GOLD_INGOT, false);
        CountingRecipe failing = new CountingRecipe("failing", Items.COAL, Items.DIAMOND, true);

        CountingSystem systemA = new CountingSystem(sysId, List.of(r1, failing));
        CountingSystem systemB = new CountingSystem(sysId, List.of(r1));

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(systemA);
        RecipeApiImpl api = new RecipeApiImpl(builder);
        RecipeApiImpl.attach(api);

        // 1. Empty context hits cache on repeated calls
        ResolveResult first = api.resolve(ResolveContext.empty(), systemA, r1);
        ResolveResult second = api.resolve(ResolveContext.empty(), systemA, r1);
        assertTrue(first.resolved());
        assertSame(first, second);
        assertEquals(1, systemA.calls.get());

        // 2. Non-empty context bypasses cache completely
        ResolveContext ctx = ResolveContext.empty().with(Namespace.of("test", "mode"), "custom");
        ResolveResult contextual1 = api.resolve(ctx, systemA, r1);
        ResolveResult contextual2 = api.resolve(ctx, systemA, r1);
        assertTrue(contextual1.resolved());
        assertTrue(contextual2.resolved());
        assertEquals(3, systemA.calls.get());

        // 3. Distinct RecipeSystem instance with same Namespace must NOT collide
        ResolveResult fromSystemB = api.resolve(ResolveContext.empty(), systemB, r1);
        assertTrue(fromSystemB.resolved());
        assertEquals(1, systemB.calls.get());

        // 4. Exceptions must never be cached
        assertThrows(IllegalStateException.class, () -> api.resolve(ResolveContext.empty(), systemA, failing));
        assertThrows(IllegalStateException.class, () -> api.resolve(ResolveContext.empty(), systemA, failing));
        assertEquals(5, systemA.calls.get());

        // 5. New RecipeApiImpl instance starts with a fresh cache
        RecipeApiImpl freshApi = new RecipeApiImpl(builder);
        RecipeApiImpl.attach(freshApi);
        ResolveResult afterReload = freshApi.resolve(ResolveContext.empty(), systemA, r1);
        assertTrue(afterReload.resolved());
        assertEquals(6, systemA.calls.get());
    }

    @Test
    void normalizedTextDictionaryHandlesHighConcurrencyAcrossMultipleChunks() throws Exception {
        NormalizedTextDictionary dict = new NormalizedTextDictionary();
        int threads = 6;
        int keysPerThread = 2000; // > 4096 total unique keys to exercise multi-chunk growth
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<int[]>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    int[] ids = new int[keysPerThread];
                    for (int i = 0; i < keysPerThread; i++) {
                        // Mix shared keys and thread-unique keys
                        String key = (i % 3 == 0) ? ("shared_term_" + i) : ("t" + tid + "_term_" + i);
                        int id = dict.intern(key);
                        assertEquals(key, dict.value(id));
                        ids[i] = id;
                    }
                    return ids;
                }));
            }
            start.countDown();
            List<int[]> allIds = new ArrayList<>();
            for (Future<int[]> f : futures) {
                allIds.add(f.get());
            }
            // Shared keys across all threads must have converged to identical ids
            for (int i = 0; i < keysPerThread; i += 3) {
                int expectedId = allIds.getFirst()[i];
                for (int t = 1; t < threads; t++) {
                    assertEquals(expectedId, allIds.get(t)[i]);
                }
            }
            dict.seal();
            // After seal(), flat array reads must return exact values
            for (int t = 0; t < threads; t++) {
                int[] ids = allIds.get(t);
                for (int i = 0; i < keysPerThread; i++) {
                    String expected = (i % 3 == 0) ? ("shared_term_" + i) : ("t" + t + "_term_" + i);
                    assertEquals(expected, dict.value(ids[i]));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void parallelCatalogCapturePreservesDeterministicOrderAndSourceRefs() {
        int perSystem = 300; // 4 * 300 = 1200 >= parallelCaptureThreshold (512)
        List<CirrusCatalogAdapter.SystemSnapshot> snapshots = new ArrayList<>();
        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        for (int s = 0; s < 4; s++) {
            List<CountingRecipe> list = new ArrayList<>(perSystem);
            for (int i = 0; i < perSystem; i++) {
                list.add(new CountingRecipe("sys" + s + "_r" + i, Items.IRON_INGOT, Items.GOLD_INGOT, false));
            }
            CountingSystem sys = new CountingSystem(Namespace.of("test", "parallel_cap_" + s), list);
            builder.registerSystem(sys);
            snapshots.add(new CirrusCatalogAdapter.SystemSnapshot(sys, List.of(), Set.of()));
        }
        RecipeApiImpl.attach(new RecipeApiImpl(builder));

        CirrusCatalogAdapter adapter = new CirrusCatalogAdapter();
        CirrusCatalogAdapter.SystemCapturePlan plan = new CirrusCatalogAdapter.SystemCapturePlan(
            RecipeApiImpl.attachEpoch(),
            List.copyOf(snapshots)
        );
        Optional<CirrusCatalogAdapter.CapturedCatalog> run1 = adapter.capture(plan, 1L, () -> false);
        Optional<CirrusCatalogAdapter.CapturedCatalog> run2 = adapter.capture(plan, 1L, () -> false);

        assertTrue(run1.isPresent());
        assertTrue(run2.isPresent());
        var cap1 = run1.get();
        var cap2 = run2.get();
        assertEquals(1200, cap1.entriesBySourceRef().size());
        assertEquals(cap1.entriesBySourceRef().size(), cap2.entriesBySourceRef().size());
        assertEquals(cap1.snapshot().recipes().size(), cap2.snapshot().recipes().size());

        // Verify exact deterministic order and 1-based contiguous sourceRef mapping
        for (int i = 0; i < cap1.entriesBySourceRef().size(); i++) {
            assertEquals(cap1.entriesBySourceRef().get(i).id(), cap2.entriesBySourceRef().get(i).id());
            assertEquals(i + 1L, cap1.snapshot().recipes().get(i).sourceRef());
            assertEquals(i + 1L, cap2.snapshot().recipes().get(i).sourceRef());
            int expectedSys = i / perSystem;
            int expectedIdx = i % perSystem;
            assertEquals(
                ResourceLocation.fromNamespaceAndPath("test", "sys" + expectedSys + "_r" + expectedIdx),
                cap1.entriesBySourceRef().get(i).id()
            );
        }
    }

    @Test
    void concurrentResolveAndDatabaseBuildRemainThreadSafe() throws Exception {
        int count = 256;
        List<CountingRecipe> recipes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            recipes.add(new CountingRecipe("concurrent_" + i, Items.COBBLESTONE, Items.STONE, false));
        }
        Namespace sysId = Namespace.of("test", "concurrent_db");
        CountingSystem sys = new CountingSystem(sysId, recipes);
        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(sys);
        RecipeApiImpl api = new RecipeApiImpl(builder);
        RecipeApiImpl.attach(api);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                tasks.add(() -> {
                    int ok = 0;
                    for (CountingRecipe r : recipes) {
                        if (api.resolve(ResolveContext.empty(), sys, r).resolved()) {
                            ok++;
                        }
                    }
                    return ok;
                });
            }
            for (Future<Integer> future : pool.invokeAll(tasks)) {
                assertEquals(count, future.get());
            }
        } finally {
            pool.shutdownNow();
        }

        DatabaseDefinition db = new DatabaseDefinition("test", "Test", DatabaseKind.system, true, 0, List.of(sysId));
        RecipeDatabaseIndex index = RecipeDatabaseIndex.build(List.of(db), Lists.immutable.of(sys), Map.of());
        assertEquals(count, index.records().size());
    }

    private record CountingRecipe(String path, Item input, Item output, boolean shouldThrow) {}

    private static final class CountingSystem implements RecipeSystem<CountingRecipe> {
        private final Namespace id;
        private final RichIterable<CountingRecipe> all;
        private final AtomicInteger calls = new AtomicInteger();

        private CountingSystem(Namespace id, List<CountingRecipe> recipes) {
            this.id = id;
            this.all = Lists.immutable.withAll(recipes);
        }

        @Override
        public Namespace systemId() {
            return id;
        }

        @Override
        public Class<?> basicType() {
            return CountingRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(CountingRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath("test", recipe.path());
        }

        @Override
        public @Nullable CountingRecipe findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable CountingRecipe findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public int hash(CountingRecipe recipe) {
            return recipe.path().hashCode();
        }

        @Override
        public boolean sameRecipe(CountingRecipe left, CountingRecipe right) {
            return Objects.equals(left.path(), right.path());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, CountingRecipe recipe) {
            calls.incrementAndGet();
            if (recipe.shouldThrow()) {
                throw new IllegalStateException("Intentional test failure for " + recipe.path());
            }
            InputContent in = InternalIngredientCache.fromItemIngredient(Ingredient.of(recipe.input()));
            OutputContent out = OutputContent.fromItemStack(new ItemStack(recipe.output()));
            if (in.isEmpty() || out.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            return ResolveResult.resolved(RecipeProjection.create(RecipeEntry.of(this, recipe), List.of(in), List.of(out)));
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, CountingRecipe recipe) {
            return null;
        }

        @Override
        public RichIterable<CountingRecipe> allRecipes() {
            return all;
        }
    }
}
