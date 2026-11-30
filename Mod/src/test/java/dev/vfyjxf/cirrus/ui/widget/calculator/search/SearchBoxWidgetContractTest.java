package dev.vfyjxf.cirrus.ui.widget.calculator.search;

import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.ui.widget.calculator.page.DatabasePage;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusTextInputWidget;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.SceneContext;
import dev.vfyjxf.cloudlib.api.ui.base.SceneHost;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import net.minecraft.client.gui.Font;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchBoxWidgetContractTest {

    @Test
    void exposesHighlightAndSuggestionStateForTheCurrentQuery() {
        SearchBoxWidget widget = new SearchBoxWidget().setText("out");

        assertTrue(
            widget.debugHighlightedSegments().stream()
                    .anyMatch(segment -> "out".equals(segment.text()) && segment.kind() == SearchHighlightKind.field)
        );
    }

    @Test
    void commitSelectedSuggestionUpdatesTextAndNotifiesListener() {
        AtomicReference<String> observed = new AtomicReference<>("");
        SearchBoxWidget widget = new SearchBoxWidget().onQueryChanged(observed::set).setText("out");

        widget.debugCommitSuggestion(0);

        assertEquals("out:", widget.text());
        assertEquals("out:", observed.get());
    }

    @Test
    void ctrlASelectsSearchTextAndTypingReplacesSelection() {
        AtomicReference<String> observed = new AtomicReference<>("");
        SearchBoxWidget widget = new SearchBoxWidget().onQueryChanged(observed::set).setText("out:minecraft:smoker");

        assertEquals(EventDispatch.consumed, widget.debugHandleKeyInput(GLFW.GLFW_KEY_A, true));

        assertEquals(0, widget.debugSelectionStart());
        assertEquals(widget.text().length(), widget.debugCursorPosition());
        assertEquals("out:minecraft:smoker", widget.debugSelectedText());

        widget.debugInsertText("in:minecraft:stone");

        assertEquals("in:minecraft:stone", widget.text());
        assertEquals("in:minecraft:stone", observed.get());
        assertEquals("", widget.debugSelectedText());
        assertEquals(widget.text().length(), widget.debugCursorPosition());
    }

    @Test
    void backspaceAndDeleteRemoveSearchSelectionBeforeSingleCharacters() {
        SearchBoxWidget backspace = new SearchBoxWidget().setText("has:minecraft:cobblestone");
        backspace.debugHandleKeyInput(GLFW.GLFW_KEY_A, true);
        assertEquals(EventDispatch.consumed, backspace.debugHandleKeyInput(GLFW.GLFW_KEY_BACKSPACE, false));
        assertEquals("", backspace.text());

        SearchBoxWidget delete = new SearchBoxWidget().setText("out:minecraft:piston");
        delete.debugHandleKeyInput(GLFW.GLFW_KEY_A, true);
        assertEquals(EventDispatch.consumed, delete.debugHandleKeyInput(GLFW.GLFW_KEY_DELETE, false));
        assertEquals("", delete.text());
    }

    @Test
    void databasePageUsesRecipeSearchBoxState() {
        DatabasePage page = new DatabasePage(RecipeDatabaseIndex.ofRecords(List.of()));

        page.debugSetQuery("out");

        assertEquals("out", page.debugQuery());
        assertTrue(page.debugSearchSuggestionCount() > 0);
    }

    @Test
    void emptyDatabaseDoesNotInventJeiStyleValueSuggestions() {
        DatabasePage page = new DatabasePage(RecipeDatabaseIndex.ofRecords(List.of()));

        page.debugSetQuery("@");

        assertEquals("@", page.debugQuery());
        assertEquals(2, page.debugSearchSuggestionCount());
    }

    @Test
    void incompleteSearchPrefixesWaitForMoreInput() {
        DatabasePage page = new DatabasePage(RecipeDatabaseIndex.ofRecords(List.of()));

        page.debugSetQuery("out:");

        assertEquals("out:", page.debugQuery());
        assertEquals(0, page.debugVisibleResultCount());
        assertTrue(page.debugSearchSuggestionCount() > 0);
    }

    @Test
    void shortSearchValuesWaitForMoreInput() {
        DatabasePage page = new DatabasePage(RecipeDatabaseIndex.ofRecords(List.of()));

        page.debugSetQuery("i");
        assertEquals("i", page.debugQuery());
        assertEquals(0, page.debugVisibleResultCount());

        page.debugSetQuery("out:i");
        assertEquals("out:i", page.debugQuery());
        assertEquals(0, page.debugVisibleResultCount());

        page.debugSetQuery("has:*");
        assertEquals("has:*", page.debugQuery());
        assertEquals(0, page.debugVisibleResultCount());
    }

    @Test
    void suggestionSourceCanBeInjectedFromDatabaseCandidates() {
        SearchBoxWidget widget = new SearchBoxWidget()
                .suggestionSource((query, cursor, limit) -> List.of(new SearchSuggestion("@test", "@test", 4, 5)))
                .setText("foo @");

        assertEquals(1, widget.debugSuggestionCount());
        widget.debugCommitSuggestion(0);
        assertEquals("foo @test", widget.text());
    }

    @Test
    void suggestionPopupRebindsRowsSafelyWhenSearchChangesBeforeRebuildUnmountsIt() {
        TestSearchBoxWidget widget = new TestSearchBoxWidget();
        widget.suggestionSource(
            (query, cursor, limit) -> query.length() < 2
                    ? List.of(
                        new SearchSuggestion("apple", "apple", 0, query.length()),
                        new SearchSuggestion("axe", "axe", 0, query.length())
                    )
                    : List.of(
                        new SearchSuggestion("abacus", "abacus", 0, query.length()),
                        new SearchSuggestion("anvil", "anvil", 0, query.length()),
                        new SearchSuggestion("arrow", "arrow", 0, query.length())
                    )
        );
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(sizeOf(100, 100));
        root.addWidget(widget);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(testSceneHost()));
        scene.stabilize();
        widget.debugSetSize(80, 18);
        scene.requestFocus(widget);
        assertTrue(widget.focused());

        widget.setText("a");
        scene.stabilize();
        assertTrue(widget.debugSuggestionPopupOpen());

        widget.setText("ab");

        assertTrue(widget.debugSuggestionPopupOpen());
        assertDoesNotThrow(root::clear);
    }

    @Test
    void hitTestBeforeSuggestionPopupMountsDoesNotThrow() {
        TestSearchBoxWidget widget = new TestSearchBoxWidget();
        widget.suggestionSource(
            (query, cursor, limit) -> List.of(new SearchSuggestion("apple", "apple", 0, query.length()))
        );
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(sizeOf(100, 100));
        root.addWidget(widget);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(testSceneHost()));
        scene.stabilize();
        widget.debugSetSize(80, 18);
        scene.requestFocus(widget);
        assertTrue(widget.focused());

        widget.setText("a");
        assertTrue(widget.debugSuggestionPopupOpen(), "the popup widget is created synchronously");
        assertDoesNotThrow(() -> scene.hitTest(10, 10), "hover before the popup mounts must not throw");

        scene.stabilize();
        assertDoesNotThrow(() -> scene.hitTest(10, 10));
        assertTrue(widget.debugSuggestionPopupOpen());
    }

    @Test
    void suggestionsUseFloatingLayerAbovePageControls() {
        assertEquals(2400, SearchBoxWidget.suggestionPopupZIndex());
        assertEquals(24, SearchBoxWidget.suggestionPopupHeightForCount(1));
        assertEquals(164, SearchBoxWidget.suggestionPopupHeightForCount(8));
        assertEquals(164, SearchBoxWidget.suggestionPopupHeightForCount(48));
        assertEquals(8, SearchBoxWidget.maxVisibleSuggestions());
        assertEquals(2, SearchBoxWidget.visibleSuggestionRowsForAvailableHeight(8, 44));
        assertEquals(0, SearchBoxWidget.visibleSuggestionRowsForAvailableHeight(8, 18));
        assertEquals(64, SearchBoxWidget.suggestionPopupHeightForRows(3));
    }

    @Test
    void rightClickClearsSearchBoxAndTextInput() {
        AtomicReference<String> searchObserved = new AtomicReference<>();
        TestSearchBoxWidget search = new TestSearchBoxWidget();
        search.onQueryChanged(searchObserved::set).setText("machine:Furnace");
        AtomicReference<String> textObserved = new AtomicReference<>();
        CirrusTextInputWidget textInput = new CirrusTextInputWidget()
                .onTextChanged(textObserved::set)
                .setText("iron");

        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(
            sizeOf(260, 80),
            UIStyles.flexRow(),
            UIStyles.gap(8)
        );
        search.useStyle(sizeOf(120, 18));
        textInput.useStyle(sizeOf(120, 18));
        root.addWidget(search);
        root.addWidget(textInput);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(testSceneHost()));
        try {
            scene.setLayoutArea(260, 80);
            scene.stabilize();
            scene.layout();
            root.applyLayout();

            Rect searchRect = search.absoluteBounds();
            Rect textRect = textInput.absoluteBounds();
            assertTrue(
                scene.mouseClicked(searchRect.x() + 12, searchRect.y() + 8, 1)
                        || scene.mouseReleased(searchRect.x() + 12, searchRect.y() + 8, 1)
            );
            scene.stabilize();
            assertEquals("", search.text());
            assertEquals("", searchObserved.get());

            assertTrue(
                scene.mouseClicked(textRect.x() + 12, textRect.y() + 8, 1)
                        || scene.mouseReleased(textRect.x() + 12, textRect.y() + 8, 1)
            );
            scene.stabilize();
            assertEquals("", textInput.text());
            assertEquals("", textObserved.get());
        } finally {
            scene.destroy();
        }
    }

    @Test
    void suggestionPopupClosesWhenSearchBoxLeavesItsViewport() {
        TestSearchBoxWidget widget = new TestSearchBoxWidget();
        widget.suggestionSource(
            (query, cursor, limit) -> List.of(
                new SearchSuggestion("apple", "apple", 0, query.length()),
                new SearchSuggestion("axe", "axe", 0, query.length())
            )
        );
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(sizeOf(120, 120));
        root.addWidget(widget);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(testSceneHost()));
        scene.stabilize();
        widget.debugSetSize(80, 18);
        scene.requestFocus(widget);

        widget.suggestionViewport(() -> new Rect(0, 0, 120, 120));
        widget.setText("a");
        scene.stabilize();
        assertTrue(widget.debugSuggestionPopupOpen());

        widget.suggestionViewport(() -> new Rect(0, 40, 120, 20));
        scene.tick();
        scene.stabilize();

        assertFalse(widget.debugSuggestionPopupOpen());
    }

    @Test
    void searchHighlightPaletteUsesReadableAccentColors() {
        assertEquals(0xFF0B5CAD, SearchBoxWidget.highlightColorFor(SearchHighlightKind.field));
        assertEquals(0xFF00796B, SearchBoxWidget.highlightColorFor(SearchHighlightKind.prefix));
        assertEquals(0xFF6A4A00, SearchBoxWidget.highlightColorFor(SearchHighlightKind.operator));
        assertEquals(0xFF6D3FB1, SearchBoxWidget.highlightColorFor(SearchHighlightKind.keyword));
        assertEquals(0xFFB3261E, SearchBoxWidget.highlightColorFor(SearchHighlightKind.negation));
        assertEquals(0xFFD11F2A, SearchBoxWidget.highlightColorFor(SearchHighlightKind.error));
    }

    /**
     * Resolves a main-sourceset file without depending on the test working
     * directory. The {@code moddevmcp.project.root} system property is injected
     * by the Gradle test task; the relative candidates keep IDE runs working.
     */
    private static Path resolveModSource(String relativePath) {
        List<Path> candidates = new ArrayList<>();
        String projectRoot = System.getProperty("moddevmcp.project.root");
        if (projectRoot != null) {
            candidates.add(Path.of(projectRoot, "Mod", relativePath));
        }
        candidates.add(Path.of(relativePath));
        candidates.add(Path.of("Mod", relativePath));
        candidates.add(Path.of("CalculatorCirrus", "Mod", relativePath));
        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        return candidates.get(0);
    }

    private static SceneHost testSceneHost() {
        return new SceneHost() {
            @Override
            // Headless host: no Minecraft Font exists in unit tests, and the paths under test never read it.
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 100;
            }

            @Override
            public int height() {
                return 100;
            }
        };
    }

    private static final class TestSearchBoxWidget extends SearchBoxWidget {
        private void debugSetSize(int width, int height) {
            setSize(width, height);
        }
    }
}
