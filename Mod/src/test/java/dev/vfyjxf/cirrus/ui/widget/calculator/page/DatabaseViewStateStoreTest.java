package dev.vfyjxf.cirrus.ui.widget.calculator.page;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseViewStateStoreTest {

    @Test
    void persistsAndReloadsAllDatabaseCollapseAndTreeStatesAcrossRestarts(@TempDir Path tempDir) {
        Path stateFile = tempDir.resolve("database_view_state.json");
        DatabaseViewStateStore store = DatabaseViewStateStore.open(stateFile);

        store.setResultCategoryCollapsed("minecraft:crafting", true);
        store.setResultCategoryCollapsed("create:mixing", true);
        store.setResultCategoryCollapsed("create:mixing", false);
        store.setSourceGroupCollapsed("minecraft", true);
        store.setTreeFolderExpanded("dir:minecraft", false);
        store.setTreeFolderExpanded("dir:create", true);
        store.setSidebarCollapsed(true);
        store.setSidebarGroupBy("mod");
        store.flushNow();

        assertTrue(Files.isRegularFile(stateFile));

        // Simulate full game restart by opening a fresh store instance from disk
        DatabaseViewStateStore reloaded = DatabaseViewStateStore.open(stateFile);
        assertEquals(Set.of("minecraft:crafting"), reloaded.collapsedResultCategories());
        assertEquals(Set.of("minecraft"), reloaded.collapsedSourceGroups());
        assertEquals(Set.of("dir:create"), reloaded.expandedTreeFolders());
        assertEquals(Set.of("dir:minecraft"), reloaded.collapsedTreeFolders());
        assertTrue(reloaded.sidebarCollapsed());
        assertEquals("mod", reloaded.sidebarGroupBy());
    }

    @Test
    void togglingTreeFolderKeepsExpandedAndCollapsedSetsDisjoint(@TempDir Path tempDir) {
        Path stateFile = tempDir.resolve("database_view_state.json");
        DatabaseViewStateStore store = DatabaseViewStateStore.open(stateFile);

        store.setTreeFolderExpanded("dir:ae2", false);
        assertEquals(Set.of("dir:ae2"), store.collapsedTreeFolders());
        assertTrue(store.expandedTreeFolders().isEmpty());

        store.setTreeFolderExpanded("dir:ae2", true);
        assertTrue(store.collapsedTreeFolders().isEmpty());
        assertEquals(Set.of("dir:ae2"), store.expandedTreeFolders());
        store.flushNow();

        DatabaseViewStateStore reloaded = DatabaseViewStateStore.open(stateFile);
        assertTrue(reloaded.collapsedTreeFolders().isEmpty());
        assertEquals(Set.of("dir:ae2"), reloaded.expandedTreeFolders());
    }

    @Test
    void handlesCorruptedJsonGracefully(@TempDir Path tempDir) throws IOException {
        Path stateFile = tempDir.resolve("database_view_state.json");
        Files.writeString(stateFile, "{ broken json", StandardCharsets.UTF_8);

        DatabaseViewStateStore reloaded = DatabaseViewStateStore.open(stateFile);
        assertTrue(reloaded.collapsedResultCategories().isEmpty());
        assertTrue(reloaded.collapsedSourceGroups().isEmpty());
        assertTrue(reloaded.expandedTreeFolders().isEmpty());
        assertTrue(reloaded.collapsedTreeFolders().isEmpty());
        assertFalse(reloaded.sidebarCollapsed());
        assertNull(reloaded.sidebarGroupBy());
    }
}
