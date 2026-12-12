package dev.vfyjxf.cirrus.internal.integration.jech;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseDefinition;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseKind;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseRecord;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseResult;
import dev.vfyjxf.cirrus.api.recipe.database.search.NormalizedTextDictionary;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument.ContentKind;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchEngine;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.search.SearchDocument;
import dev.vfyjxf.cirrus.api.search.SearchMatcher;
import dev.vfyjxf.cirrus.api.search.SearchParser;
import dev.vfyjxf.cirrus.api.search.SearchTexts;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.RecipeDatabaseSuggestionSource;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchSuggestion;
import dev.vfyjxf.cirrus.ui.workbench.database.DatabaseCategorySuggestionSource;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import me.towdium.jecharacters.config.JechConfig;
import me.towdium.jecharacters.config.JechConfig.Spell;
import me.towdium.jecharacters.utils.Match;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JechSearchIntegrationTest {

    private final SearchParser parser = CirrusSearchFields.parser();

    @BeforeEach
    void installJechBridge() {
        resetJechConfig();
        JechSearchBridge.install();
    }

    @AfterEach
    void cleanup() {
        SearchTexts.setMatcher(null);
        resetJechConfig();
    }

    private static void resetJechConfig() {
        JechConfig.enumKeyboard = Spell.QUANPIN;
        JechConfig.enableFZh2z = true;
        JechConfig.enableFSh2s = true;
        JechConfig.enableFCh2c = true;
        JechConfig.enableFAng2an = true;
        JechConfig.enableFIng2in = true;
        JechConfig.enableFEng2en = true;
        JechConfig.enableFU2v = true;
        Match.onConfigChange();
    }

    @Test
    void searchMatcherSupportsQuanpinInitialsFuzzyAndChemicalOverlay() {
        assertFalse(SearchTexts.accelerated());

        SearchDocument ironDoc = SearchDocument.builder(CirrusSearchFields.set, CirrusSearchFields.text)
                .searchableText(CirrusSearchFields.name, "铁锭") // NOPMD - Chinese search data
                .searchableText(CirrusSearchFields.out, "铁锭") // NOPMD - Chinese search data
                .text(CirrusSearchFields.mod, "minecraft")
                .build();

        assertTrue(SearchMatcher.matches(parser.parse("tieding"), ironDoc));
        assertTrue(SearchMatcher.matches(parser.parse("td"), ironDoc));
        assertTrue(SearchMatcher.matches(parser.parse("tiedin"), ironDoc));
        assertTrue(SearchMatcher.matches(parser.parse("out:td @minecraft"), ironDoc));
        assertFalse(SearchMatcher.matches(parser.parse("jinding"), ironDoc));

        // JECh chemical element overlay: U+9FCF (钅麦) -> mai4
        SearchDocument meitneriumDoc = SearchDocument.builder(CirrusSearchFields.set, CirrusSearchFields.text)
                .searchableText(CirrusSearchFields.name, "\u9FCF锭") // NOPMD - Chinese search data
                .build();
        assertTrue(SearchMatcher.matches(parser.parse("maiding"), meitneriumDoc));
    }

    @Test
    void recipeDatabaseSearchEngineSupportsPinyinFuzzyAndLiveHotReload() {
        Namespace systemId = Namespace.of("minecraft", "crafting");
        DatabaseDefinition db = new DatabaseDefinition(
            "test_db",
            "Test DB",
            DatabaseKind.system,
            true,
            0,
            List.of(systemId)
        );
        NormalizedTextDictionary dict = new NormalizedTextDictionary();
        List<TestRecipe> rawRecipes = List.of(
            new TestRecipe("iron_ingot", "铁锭", "铁矿石"), // NOPMD - Chinese search data
            new TestRecipe("redstone_block", "红石块", "红石粉"), // NOPMD - Chinese search data
            new TestRecipe("crafting_table", "工作台", "橡木木板"), // NOPMD - Chinese search data
            new TestRecipe("zhong_device", "中央控制器", "红石块") // NOPMD - Chinese search data
        );
        TestRecipeSystem system = new TestRecipeSystem(systemId, rawRecipes);
        List<RecipeDatabaseRecord> records = rawRecipes.stream()
                .map(
                    recipe -> new RecipeDatabaseRecord(
                        RecipeEntry.of(system, recipe),
                        db,
                        RecipeDatabaseSearchDocument.builder(dict)
                                .searchableText(CirrusSearchFields.id, "minecraft:" + recipe.id())
                                .searchableText(CirrusSearchFields.name, recipe.outputName())
                                .searchableContent(CirrusSearchFields.out, recipe.outputName(), 1.0, ContentKind.itemName)
                                .searchableContent(CirrusSearchFields.in, recipe.inputName(), 1.0, ContentKind.itemName)
                                .text(CirrusSearchFields.mod, "minecraft")
                                .build(),
                        null,
                        List.of()
                    )
                )
                .toList();

        RecipeDatabaseSearchEngine engine = RecipeDatabaseSearchEngine.build(records);

        // Full pinyin and initials
        assertEquals(List.of("iron_ingot"), searchIds(engine, "tieding"));
        assertEquals(List.of("iron_ingot"), searchIds(engine, "td"));
        assertEquals(List.of("crafting_table"), searchIds(engine, "gzt"));
        assertEquals(List.of("redstone_block", "zhong_device"), searchIds(engine, "hsk"));
        assertEquals(List.of("redstone_block"), searchIds(engine, "out:hsk"));

        // Fuzzy zh/z + ang/an active by default: "zongyan" matches "中央控制器"
        assertEquals(List.of("zhong_device"), searchIds(engine, "zongyan"));

        // Hot-reload: disable zh/z fuzzy without rebuilding the search engine index
        JechConfig.enableFZh2z = false;
        Match.onConfigChange();
        assertEquals(List.of(), searchIds(engine, "zongyan"));
        assertEquals(List.of("zhong_device"), searchIds(engine, "zhongyan"));

        // Hot-reload: switch keyboard layout to Xiaohe Shuangpin (红石 = hs + ui -> hsui)
        JechConfig.enumKeyboard = Spell.XIAOHE;
        Match.onConfigChange();
        assertEquals(List.of("redstone_block", "zhong_device"), searchIds(engine, "hsui"));
        assertEquals(List.of(), searchIds(engine, "hongshi"));
    }

    @Test
    void searchSuggestionSourcesSupportPinyinAndTokenDictionaryFallback() {
        Namespace systemId = Namespace.of("minecraft", "crafting");
        DatabaseDefinition db = new DatabaseDefinition(
            "test_db",
            "Test DB",
            DatabaseKind.system,
            true,
            0,
            List.of(systemId)
        );
        NormalizedTextDictionary dict = new NormalizedTextDictionary();
        // Add enough filler records so CJK entries sit past textCandidates() cap and exercise TokenDictionary.suggest
        ArrayList<TestRecipe> rawRecipes = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            rawRecipes.add(new TestRecipe("filler_" + i, "alpha_item_" + i, "beta_input_" + i));
        }
        rawRecipes.add(new TestRecipe("iron_ingot", "铁锭", "铁矿石")); // NOPMD - Chinese search data
        rawRecipes.add(new TestRecipe("redstone_block", "红石块", "红石粉")); // NOPMD - Chinese search data
        rawRecipes.add(new TestRecipe("zhong_device", "中央控制器", "红石块")); // NOPMD - Chinese search data
        TestRecipeSystem system = new TestRecipeSystem(systemId, rawRecipes);
        List<RecipeDatabaseRecord> records = rawRecipes.stream()
                .map(
                    recipe -> new RecipeDatabaseRecord(
                        RecipeEntry.of(system, recipe),
                        db,
                        RecipeDatabaseSearchDocument.builder(dict)
                                .searchableText(CirrusSearchFields.id, "minecraft:" + recipe.id())
                                .searchableText(CirrusSearchFields.name, recipe.outputName())
                                .searchableContent(CirrusSearchFields.out, recipe.outputName(), 1.0, ContentKind.itemName)
                                .searchableContent(CirrusSearchFields.in, recipe.inputName(), 1.0, ContentKind.itemName)
                                .text(CirrusSearchFields.mod, "minecraft")
                                .build(),
                        null,
                        List.of()
                    )
                )
                .toList();

        RecipeDatabaseIndex index = RecipeDatabaseIndex.ofRecords(records);
        RecipeDatabaseSuggestionSource source = new RecipeDatabaseSuggestionSource(index);

        // General query beyond textCandidates cap -> resolved via TokenDictionary.suggest
        List<String> generalTokens = suggestionTokens(source, "tieding", 8);
        assertTrue(generalTokens.contains("铁锭"), "Expected 铁锭 in " + generalTokens); // NOPMD - Chinese search data

        List<String> initialsTokens = suggestionTokens(source, "td", 8);
        assertTrue(initialsTokens.contains("铁锭"), "Expected 铁锭 in " + initialsTokens); // NOPMD - Chinese search data

        // Field-scoped query
        List<String> fieldTokens = suggestionTokens(source, "out:hsk", 8);
        assertTrue(fieldTokens.contains("out:红石块"), "Expected out:红石块 in " + fieldTokens); // NOPMD - Chinese search data

        // Filtered multi-clause query -> exercises tokenSuggestionsForIds
        List<String> filteredTokens = suggestionTokens(source, "in:hsk zykzq", 8);
        assertTrue(filteredTokens.contains("中央控制器"), "Expected 中央控制器 in " + filteredTokens); // NOPMD - Chinese search data

        // Category sidebar suggestion source
        DatabaseCategoryTree.CategoryNode node = new DatabaseCategoryTree.CategoryNode(
            "sys:minecraft:crafting",
            "工作台合成", // NOPMD - Chinese search data
            10,
            DatabaseCategoryTree.NodeKind.system,
            true,
            "minecraft",
            List.of()
        );
        DatabaseCategorySuggestionSource categorySource = new DatabaseCategorySuggestionSource(
            () -> List.of(node),
            ignored -> List.of("高炉") // NOPMD - Chinese search data
        );
        List<String> catTokens = categorySource.suggest("gzt", 3, 8).stream().map(SearchSuggestion::token).toList();
        assertTrue(catTokens.contains("工作台合成"), "Expected 工作台合成 in " + catTokens); // NOPMD - Chinese search data
        List<String> machineTokens = categorySource.suggest("machine:gl", 10, 8).stream().map(SearchSuggestion::token).toList();
        assertTrue(machineTokens.contains("machine:高炉"), "Expected machine:高炉 in " + machineTokens); // NOPMD - Chinese search data
    }

    private static List<String> suggestionTokens(RecipeDatabaseSuggestionSource source, String query, int limit) {
        return source.suggest(query, query.length(), limit).stream().map(SearchSuggestion::token).toList();
    }

    private List<String> searchIds(RecipeDatabaseSearchEngine engine, String query) {
        List<RecipeDatabaseResult> results = engine.search(parser.parse(query), null);
        return results.stream()
                .map(result -> ((TestRecipe) result.record().recipe().recipe()).id())
                .sorted()
                .toList();
    }

    private record TestRecipe(String id, String outputName, String inputName) {}

    private static final class TestRecipeSystem implements RecipeSystem<TestRecipe> {
        private final Namespace systemId;
        private final RichIterable<TestRecipe> recipes;
        private final Map<String, TestRecipe> byId;

        private TestRecipeSystem(Namespace systemId, List<TestRecipe> recipes) {
            this.systemId = systemId;
            this.recipes = Lists.immutable.ofAll(recipes);
            this.byId = recipes.stream().collect(Collectors.toMap(TestRecipe::id, r -> r));
        }

        @Override
        public Namespace systemId() {
            return systemId;
        }

        @Override
        public Class<?> basicType() {
            return TestRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(TestRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath(systemId.root(), recipe.id());
        }

        @Override
        public @Nullable TestRecipe findRecipe(String id) {
            return byId.get(id);
        }

        @Override
        public @Nullable TestRecipe findRecipe(ResourceLocation location) {
            return byId.get(location.getPath());
        }

        @Override
        public int hash(TestRecipe recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(TestRecipe first, TestRecipe second) {
            return Objects.equals(first.id(), second.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, TestRecipe recipe) {
            return ResolveResult.unsupported();
        }

        @Override
        public RichIterable<TestRecipe> allRecipes() {
            return recipes;
        }
    }
}
