package dev.vfyjxf.cirrus.api.recipe.database;

import dev.vfyjxf.cirrus.api.content.type.ValueType;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.RecipeApiRegistryBuilder;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.RecipeDatabaseSuggestionSource;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchSuggestion;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end 100k-record performance benchmark covering all three optimization pillars:
 * <ol>
 *   <li>Index build ({@link RecipeDatabaseIndex#build}) and custom DB derivation ({@link RecipeDatabaseIndex#derive})</li>
 *   <li>Cold &amp; warm search queries, category filtering, multi-term suggestions</li>
 *   <li>UI-open hot paths: category tree building ({@link DatabaseCategoryTree}), tree flattening, and result bucketing</li>
 * </ol>
 */
class DatabaseEndToEndPerformanceTest {

    private static @Nullable RecipeApi previousRecipeApi;

    @BeforeAll
    static void setupRecipeApi() {
        previousRecipeApi = RecipeApiImpl.instance();
        var builder = new RecipeApiRegistryBuilder();
        var api = new RecipeApiImpl(builder);
        RecipeApiImpl.attach(api);
    }

    @AfterAll
    static void restoreRecipeApi() {
        if (previousRecipeApi instanceof RecipeApiImpl impl) {
            RecipeApiImpl.attach(impl);
        }
    }

    private static final String[] mods = {
            "minecraft", "thermal", "mekanism", "create", "immersiveengineering",
            "botania", "bloodmagic", "ars_nouveau", "tconstruct", "pneumaticcraft",
            "ae2", "refinedstorage", "enderio", "integrateddynamics", "industrialforegoing",
            "mysticalagriculture", "occultism", "powah", "gtceu", "ad_astra"
    };

    private static final String[] materials = {
            "Iron", "Gold", "Diamond", "Emerald", "Copper", "Tin", "Lead", "Silver",
            "Nickel", "Platinum", "Iridium", "Osmium", "Uranium", "Aluminum", "Steel",
            "Bronze", "Brass", "Electrum", "Invar", "Enderium", "Lumium", "Signalum",
            "Constantan", "Cobalt", "Manyullyn", "Soulsteel", "Manasteel", "Terrasteel",
            "Redstone", "Quartz", "Obsidian", "Netherite"
    };

    private static final String[] forms = {
            "Ore", "Raw Ore", "Crushed Ore", "Dust", "Ingot", "Nugget", "Block",
            "Plate", "Dense Plate", "Rod", "Gear", "Screw", "Ring", "Wire",
            "Foil", "Blade", "Bolt", "Spring", "Rotor", "Casing", "Circuit", "Coil"
    };

    private static final String[] stations = {
            "crafting", "smelting", "crushing", "pulverizing", "mixing",
            "compacting", "alloying", "enriching", "compressing", "cutting"
    };

    private record NamedRecipe(String id, List<InputContent> inputs, List<OutputContent> outputs) {}

    private static final class DisplayValueType implements ValueType<Long> {
        private final Namespace id;
        private final String displayName;

        DisplayValueType(String mod, String path, String displayName) {
            this.id = Namespace.of(mod, path);
            this.displayName = displayName;
        }

        @Override
        public Namespace typeId() {
            return id;
        }

        @Override
        public long getValue(Long v) {
            return v;
        }

        @Override
        public boolean matches(Long a, Long b) {
            return Objects.equals(a, b);
        }

        @Override
        public Long fromValue(long v) {
            return v;
        }

        @Override
        public Long copy(Long v) {
            return v;
        }

        @Override
        public String toString(Long value) {
            return displayName;
        }
    }

    private static final class NamedRecipeSystem implements RecipeSystem<NamedRecipe> {
        private final Namespace id;
        private final RichIterable<NamedRecipe> recipes;
        private final Map<String, NamedRecipe> byId = new ConcurrentHashMap<>();

        NamedRecipeSystem(Namespace id, Collection<NamedRecipe> rs) {
            this.id = id;
            this.recipes = Lists.immutable.ofAll(rs);
            for (NamedRecipe r : rs) {
                byId.put(r.id(), r);
            }
        }

        @Override
        public Namespace systemId() {
            return id;
        }

        @Override
        public Class<?> basicType() {
            return NamedRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(NamedRecipe r) {
            String owner = id.root().equals("jei") ? mods[Math.abs(r.id().hashCode()) % mods.length] : id.root();
            return ResourceLocation.fromNamespaceAndPath(owner, r.id());
        }

        @Override
        public @Nullable NamedRecipe findRecipe(String s) {
            return byId.get(s);
        }

        @Override
        public @Nullable NamedRecipe findRecipe(ResourceLocation rl) {
            return byId.get(rl.getPath());
        }

        @Override
        public int hash(NamedRecipe r) {
            return r.id().hashCode();
        }

        @Override
        public boolean sameRecipe(NamedRecipe a, NamedRecipe b) {
            return Objects.equals(a.id(), b.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext ctx, NamedRecipe r) {
            return ResolveResult.resolved(RecipeProjection.create(RecipeEntry.of(this, r), r.inputs(), r.outputs()));
        }

        @Override
        public RichIterable<NamedRecipe> allRecipes() {
            return recipes;
        }
    }

    private record Fixture(
        List<NamedRecipeSystem> systems,
        List<Namespace> systemIds,
        Map<Namespace, List<Namespace>> systemTags,
        DatabaseDefinition catalogDb
    ) {}

    private static Fixture generateFixture(int totalRecipes, long seed) {
        Random rng = new Random(seed);
        // Pre-build realistic pool of ~14,000 display-named items
        int poolSize = mods.length * materials.length * forms.length;
        DisplayValueType[] pool = new DisplayValueType[poolSize];
        int p = 0;
        for (String mod : mods) {
            for (String mat : materials) {
                for (String form : forms) {
                    String path = (mat + "_" + form).toLowerCase(Locale.ROOT).replace(' ', '_');
                    pool[p++] = new DisplayValueType(mod, path, mat + " " + form);
                }
            }
        }

        // Build 80 realistic systems: minecraft, mod-native, and JEI fallback
        List<Namespace> sysIds = new ArrayList<>(80);
        Map<Namespace, List<Namespace>> sysTags = new HashMap<>();
        for (int i = 0; i < 4; i++) {
            Namespace id = Namespace.of("minecraft", stations[i]);
            sysIds.add(id);
            sysTags.put(id, List.of(RecipeSystemTags.vanilla, RecipeSystemTags.crafting));
        }
        for (int m = 1; m < mods.length; m++) {
            for (int s = 0; s < 2; s++) {
                Namespace id = Namespace.of(mods[m], stations[(m + s) % stations.length]);
                sysIds.add(id);
                sysTags.put(id, List.of(RecipeSystemTags.modNative, RecipeSystemTags.oreProcessing));
            }
        }
        for (int m = 0; m < mods.length; m++) {
            for (int s = 0; s < 2; s++) {
                Namespace id = Namespace.of("jei", "category/" + mods[m] + "/" + stations[(m + s + 3) % stations.length]);
                sysIds.add(id);
                sysTags.put(
                    id,
                    s == 0
                            ? List.of(RecipeSystemTags.jeiFallback, RecipeSystemTags.mirrorDuplicate)
                            : List.of(RecipeSystemTags.jeiFallback)
                );
            }
        }

        int sysCount = sysIds.size();
        List<List<NamedRecipe>> buckets = new ArrayList<>(sysCount);
        for (int s = 0; s < sysCount; s++) {
            buckets.add(new ArrayList<>(totalRecipes / sysCount + 16));
        }
        for (int i = 0; i < totalRecipes; i++) {
            int s = i % sysCount;
            int inCount = 1 + rng.nextInt(4);
            List<InputContent> inputs = new ArrayList<>(inCount);
            for (int j = 0; j < inCount; j++) {
                inputs.add(InputContent.fromValue(pool[rng.nextInt(poolSize)], 1L + rng.nextInt(8)));
            }
            int outCount = rng.nextDouble() < 0.25 ? 2 : 1;
            List<OutputContent> outputs = new ArrayList<>(outCount);
            outputs.add(OutputContent.fromValue(pool[rng.nextInt(poolSize)], 1L + rng.nextInt(4), 1f));
            if (outCount == 2) {
                outputs.add(OutputContent.fromValue(pool[rng.nextInt(poolSize)], 1L, 0.25f));
            }
            String recipePath = stations[s % stations.length] + "_" + materials[i % materials.length].toLowerCase(Locale.ROOT)
                    + "_" + i;
            buckets.get(s).add(new NamedRecipe(recipePath, inputs, outputs));
        }

        List<NamedRecipeSystem> systems = new ArrayList<>(sysCount);
        for (int s = 0; s < sysCount; s++) {
            systems.add(new NamedRecipeSystem(sysIds.get(s), buckets.get(s)));
        }
        DatabaseDefinition catalogDb = new DatabaseDefinition(
            "system:catalog",
            "System Catalog",
            DatabaseKind.system,
            true,
            0,
            sysIds
        );
        return new Fixture(systems, sysIds, sysTags, catalogDb);
    }

    @Test
    void benchmarkAllThreePillars_100k() {
        Fixture fixture = generateFixture(100_000, 20261209L);

        // Warmup JIT lightly on a 5k slice first
        Fixture warmFixture = generateFixture(5_000, 99L);
        RecipeDatabaseIndex warmIdx = RecipeDatabaseIndex.build(
            List.of(warmFixture.catalogDb()),
            Lists.immutable.ofAll(warmFixture.systems()),
            warmFixture.systemTags()
        );
        warmIdx.search("iron");
        warmIdx.search("iron plate");
        DatabaseCategoryTree.buildSystemTree(warmIdx.records());
        DatabaseCategoryTree.buildTagTree(warmIdx.records());
        DatabaseCategoryTree.buildModTree(warmIdx.records());

        // --- PILLAR 3: Index Build & Derive ---
        long tBuild0 = System.nanoTime();
        RecipeDatabaseIndex index = RecipeDatabaseIndex.build(
            List.of(fixture.catalogDb()),
            Lists.immutable.ofAll(fixture.systems()),
            fixture.systemTags()
        );
        long buildMs = (System.nanoTime() - tBuild0) / 1_000_000L;
        assertTrue(index.records().size() == 100_000);

        long tBuildWarm0 = System.nanoTime();
        RecipeDatabaseIndex indexWarm = RecipeDatabaseIndex.build(
            List.of(fixture.catalogDb()),
            Lists.immutable.ofAll(fixture.systems()),
            fixture.systemTags()
        );
        long buildWarmMs = (System.nanoTime() - tBuildWarm0) / 1_000_000L;
        assertTrue(indexWarm.records().size() == 100_000);

        List<Namespace> subsetSources = fixture.systemIds().subList(0, 10);
        DatabaseDefinition customDb = new DatabaseDefinition(
            "custom:subset",
            "Subset",
            DatabaseKind.custom,
            true,
            0,
            subsetSources
        );
        long tDerive0 = System.nanoTime();
        RecipeDatabaseIndex derived = RecipeDatabaseIndex.derive(index, customDb, subsetSources, List.of());
        long deriveMs = (System.nanoTime() - tDerive0) / 1_000_000L;
        assertFalse(derived.records().isEmpty());

        // --- PILLAR 1: UI Open (Category Trees + Flatten) ---
        long tTrees0 = System.nanoTime();
        DatabaseCategoryTree.CategoryTrees allTrees = index.categoryTrees();
        double buildAllTreesMs = (System.nanoTime() - tTrees0) / 1_000_000.0;
        long tTreesCached0 = System.nanoTime();
        DatabaseCategoryTree.CategoryTrees cachedTrees = index.categoryTrees();
        double cachedTreesUs = (System.nanoTime() - tTreesCached0) / 1_000.0;
        List<DatabaseCategoryTree.CategoryNode> sysTree = cachedTrees.systemTree();
        assertFalse(sysTree.isEmpty());
        assertFalse(allTrees.tagTree().isEmpty());
        assertFalse(allTrees.modTree().isEmpty());
        assertTrue(allTrees.systemTree().equals(DatabaseCategoryTree.buildSystemTree(index.records())));
        assertTrue(allTrees.tagTree().equals(DatabaseCategoryTree.buildTagTree(index.records())));
        assertTrue(allTrees.modTree().equals(DatabaseCategoryTree.buildModTree(index.records())));

        long tFlat0 = System.nanoTime();
        int flatCount = 0;
        for (int i = 0; i < 120; i++) {
            flatCount = DatabaseCategoryTree.flatten(sysTree, Set.of("dir:jei"), Set.of(), "").size();
        }
        double flatten120FramesMs = (System.nanoTime() - tFlat0) / 1_000_000.0;
        assertTrue(flatCount > 0);

        // --- PILLAR 2: Cold & Warm Search, Category Filter, Multi-Term Suggestions ---
        String[] coldQueries = {
                "iron", "plate", "steel gear", "in:copper out:wire",
                "@mekanism ingot", "has:diamond", "crushing_iron"
        };
        System.out.printf(
            "[E2E_100k] buildIndex=%d ms (warm=%d ms), derive=%d ms, buildAll3Trees=%.2f ms (cached=%.2f us), flatten120=%.2f ms%n",
            buildMs,
            buildWarmMs,
            deriveMs,
            buildAllTreesMs,
            cachedTreesUs,
            flatten120FramesMs
        );

        for (String q : coldQueries) {
            long tc0 = System.nanoTime();
            List<RecipeDatabaseResult> cold = index.search(q);
            double coldMs = (System.nanoTime() - tc0) / 1_000_000.0;

            long tw0 = System.nanoTime();
            int warmIters = 5;
            for (int i = 0; i < warmIters; i++) {
                index.search(q);
            }
            double warmMs = (System.nanoTime() - tw0) / 1_000_000.0 / warmIters;
            System.out.printf(
                "[E2E_100k] search('%s') -> %d res, cold=%.2f ms, warm=%.2f ms%n",
                q, cold.size(), coldMs, warmMs
            );
        }

        // Category filter latency via pushed-down searchForDisplay (simulating sidebar click)
        String[] catFilters = {
                "sys:minecraft:crafting",
                "dir:jei/create",
                "mod:mekanism",
                "tag:" + RecipeSystemTags.jeiFallback
        };
        for (String cat : catFilters) {
            long tCat0 = System.nanoTime();
            List<RecipeDatabaseResult> filtered = index.searchForDisplay("", cat, false);
            double catColdMs = (System.nanoTime() - tCat0) / 1_000_000.0;
            long tCat1 = System.nanoTime();
            index.searchForDisplay("", cat, false);
            double catWarmMs = (System.nanoTime() - tCat1) / 1_000_000.0;
            System.out.printf(
                "[E2E_100k] categoryFilter('%s') -> %d res, cold=%.2f ms, warm=%.2f ms%n",
                cat, filtered.size(), catColdMs, catWarmMs
            );
        }

        // Multi-term suggestion latency (the keystroke killer!)
        RecipeDatabaseSuggestionSource suggestionSource = new RecipeDatabaseSuggestionSource(index);
        String multiQuery = "mod:mekanism in:iron out:pl";
        long tSug0 = System.nanoTime();
        List<SearchSuggestion> suggestions = suggestionSource.suggest(multiQuery, multiQuery.length(), 12);
        double sugColdMs = (System.nanoTime() - tSug0) / 1_000_000.0;
        long tSug1 = System.nanoTime();
        suggestionSource.suggest(multiQuery + "a", multiQuery.length() + 1, 12);
        double sugNextKeyMs = (System.nanoTime() - tSug1) / 1_000_000.0;
        System.out.printf(
            "[E2E_100k] suggest('%s') -> %d items, cold=%.2f ms, nextKey=%.2f ms%n",
            multiQuery, suggestions.size(), sugColdMs, sugNextKeyMs
        );

        // Full bucketing formatting simulation (direct Namespace->List map, matching DatabasePage.buildResultBuckets)
        List<RecipeDatabaseResult> allRecs = index.search("");
        long tBucket0 = System.nanoTime();
        LinkedHashMap<String, List<RecipeDatabaseResult>> buckets = new LinkedHashMap<>();
        HashMap<Namespace, List<RecipeDatabaseResult>> bucketBySystem = HashMap.newHashMap(128);
        for (RecipeDatabaseResult r : allRecs) {
            Namespace sysId = r.record().recipe().systemId();
            List<RecipeDatabaseResult> list = bucketBySystem.get(sysId);
            if (list == null) {
                List<Namespace> tags = r.record().systemTags();
                String key = tags.isEmpty() ? sysId.root() : tags.getFirst().toString();
                list = buckets.get(key);
                if (list == null) {
                    DatabaseCategoryTree.formatFolderTag(key);
                    list = new ArrayList<>();
                    buckets.put(key, list);
                }
                bucketBySystem.put(sysId, list);
            }
            list.add(r);
        }
        double bucketMs = (System.nanoTime() - tBucket0) / 1_000_000.0;
        System.out.printf("[E2E_100k] bucketAndFormat(100k) -> %d buckets, %.2f ms%n", buckets.size(), bucketMs);
    }
}
