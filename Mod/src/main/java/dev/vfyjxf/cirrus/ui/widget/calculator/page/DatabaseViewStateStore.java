package dev.vfyjxf.cirrus.ui.widget.calculator.page;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import dev.vfyjxf.cirrus.CirrusConstants;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Persistent client UI state for the Recipe Database view:
 * <ul>
 *   <li>Per-system / category collapse states in the Database recipe list</li>
 *   <li>Per-namespace group collapse states in the Sources subpage</li>
 *   <li>Left explorer tree folder expand/collapse overrides, sidebar collapsed state, and grouping mode</li>
 * </ul>
 * Persists pretty-printed JSON to {@code config/calculator_cirrus/database_view_state.json} with
 * debounced background writes and a JVM shutdown flush hook so restarts restore the exact fold state.
 */
public final class DatabaseViewStateStore {

    private static final Logger logger = LoggerFactory.getLogger(DatabaseViewStateStore.class);
    private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private static final String fileName = "database_view_state.json";
    private static final int schemaVersion = 1;
    private static final long debounceMillis = 150L;

    private static final ScheduledExecutorService saveExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Cirrus-DatabaseViewStateSaver");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile @Nullable DatabaseViewStateStore sharedInstance;

    private final @Nullable Path storageFile;
    private final Set<String> collapsedResultCategories = new LinkedHashSet<>();
    private final Set<String> collapsedSourceGroups = new LinkedHashSet<>();
    private final Set<String> expandedTreeFolders = new LinkedHashSet<>();
    private final Set<String> collapsedTreeFolders = new LinkedHashSet<>();
    private boolean sidebarCollapsed;
    private @Nullable String sidebarGroupBy;
    private boolean dirty;
    private @Nullable ScheduledFuture<?> pendingSave;

    private DatabaseViewStateStore(@Nullable Path storageFile, boolean registerShutdownHook) {
        this.storageFile = storageFile;
        if (storageFile != null) {
            loadFromDisk();
            if (registerShutdownHook) {
                try {
                    Runtime.getRuntime().addShutdownHook(new Thread(this::flushNow, "Cirrus-DatabaseViewStateFlush"));
                } catch (IllegalStateException ignored) {
                    // JVM is already shutting down
                }
            }
        }
    }

    /**
     * Returns the disk-backed singleton during normal game execution, or a fresh isolated
     * in-memory store in headless unit tests where {@link FMLPaths#CONFIGDIR} is unavailable.
     */
    public static DatabaseViewStateStore forRuntime() {
        Path path = defaultStoragePath();
        if (path == null) {
            return new DatabaseViewStateStore(null, false);
        }
        DatabaseViewStateStore existing = sharedInstance;
        if (existing != null) {
            return existing;
        }
        synchronized (DatabaseViewStateStore.class) {
            if (sharedInstance == null) {
                sharedInstance = new DatabaseViewStateStore(path, true);
            }
            return sharedInstance;
        }
    }

    /** Creates a dedicated store bound to an explicit file path (for tests and tooling). */
    public static DatabaseViewStateStore open(Path file) {
        return new DatabaseViewStateStore(file, false);
    }

    private static @Nullable Path defaultStoragePath() {
        try {
            Path configDir = FMLPaths.CONFIGDIR.get();
            return configDir == null ? null : configDir.resolve(CirrusConstants.modId).resolve(fileName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public synchronized Set<String> collapsedResultCategories() {
        return Set.copyOf(collapsedResultCategories);
    }

    public synchronized Set<String> collapsedSourceGroups() {
        return Set.copyOf(collapsedSourceGroups);
    }

    public synchronized Set<String> expandedTreeFolders() {
        return Set.copyOf(expandedTreeFolders);
    }

    public synchronized Set<String> collapsedTreeFolders() {
        return Set.copyOf(collapsedTreeFolders);
    }

    public synchronized boolean sidebarCollapsed() {
        return sidebarCollapsed;
    }

    public synchronized @Nullable String sidebarGroupBy() {
        return sidebarGroupBy;
    }

    public synchronized void setResultCategoryCollapsed(String categoryKey, boolean collapsed) {
        if (categoryKey == null || categoryKey.isBlank()) {
            return;
        }
        boolean changed = collapsed
                ? collapsedResultCategories.add(categoryKey)
                : collapsedResultCategories.remove(categoryKey);
        if (changed) {
            scheduleSaveLocked();
        }
    }

    public synchronized void setSourceGroupCollapsed(String groupRoot, boolean collapsed) {
        if (groupRoot == null || groupRoot.isBlank()) {
            return;
        }
        boolean changed = collapsed
                ? collapsedSourceGroups.add(groupRoot)
                : collapsedSourceGroups.remove(groupRoot);
        if (changed) {
            scheduleSaveLocked();
        }
    }

    public synchronized void setTreeFolderExpanded(String folderKey, boolean expanded) {
        if (folderKey == null || folderKey.isBlank()) {
            return;
        }
        boolean changed;
        if (expanded) {
            boolean removed = collapsedTreeFolders.remove(folderKey);
            boolean added = expandedTreeFolders.add(folderKey);
            changed = removed || added;
        } else {
            boolean removed = expandedTreeFolders.remove(folderKey);
            boolean added = collapsedTreeFolders.add(folderKey);
            changed = removed || added;
        }
        if (changed) {
            scheduleSaveLocked();
        }
    }

    public synchronized void setSidebarCollapsed(boolean collapsed) {
        if (this.sidebarCollapsed != collapsed) {
            this.sidebarCollapsed = collapsed;
            scheduleSaveLocked();
        }
    }

    public synchronized void setSidebarGroupBy(@Nullable String groupByName) {
        String normalized = groupByName == null || groupByName.isBlank() ? null : groupByName;
        if ((this.sidebarGroupBy == null && normalized != null)
                || (this.sidebarGroupBy != null && !this.sidebarGroupBy.equals(normalized))) {
            this.sidebarGroupBy = normalized;
            scheduleSaveLocked();
        }
    }

    /** Immediately writes any pending dirty changes synchronously to disk. */
    public void flushNow() {
        PersistedData snapshot;
        Path target;
        synchronized (this) {
            if (!dirty || storageFile == null) {
                return;
            }
            if (pendingSave != null) {
                pendingSave.cancel(false);
                pendingSave = null;
            }
            dirty = false;
            target = storageFile;
            snapshot = captureSnapshotLocked();
        }
        writeAtomic(target, snapshot);
    }

    private void scheduleSaveLocked() {
        if (storageFile == null) {
            return;
        }
        dirty = true;
        if (pendingSave != null) {
            pendingSave.cancel(false);
        }
        pendingSave = saveExecutor.schedule(this::flushNow, debounceMillis, TimeUnit.MILLISECONDS);
    }

    private PersistedData captureSnapshotLocked() {
        PersistedData data = new PersistedData();
        data.version = schemaVersion;
        data.collapsedResultCategories = new ArrayList<>(collapsedResultCategories);
        data.collapsedSourceGroups = new ArrayList<>(collapsedSourceGroups);
        data.expandedTreeFolders = new ArrayList<>(expandedTreeFolders);
        data.collapsedTreeFolders = new ArrayList<>(collapsedTreeFolders);
        data.sidebarCollapsed = sidebarCollapsed;
        data.sidebarGroupBy = sidebarGroupBy;
        return data;
    }

    private void loadFromDisk() {
        Path file = storageFile;
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            PersistedData data = gson.fromJson(json, PersistedData.class);
            if (data == null) {
                return;
            }
            synchronized (this) {
                copyNonBlank(data.collapsedResultCategories, collapsedResultCategories);
                copyNonBlank(data.collapsedSourceGroups, collapsedSourceGroups);
                copyNonBlank(data.expandedTreeFolders, expandedTreeFolders);
                copyNonBlank(data.collapsedTreeFolders, collapsedTreeFolders);
                // Keep expanded and collapsed folder sets disjoint (collapsed wins on conflict)
                expandedTreeFolders.removeAll(collapsedTreeFolders);
                sidebarCollapsed = data.sidebarCollapsed;
                sidebarGroupBy = data.sidebarGroupBy != null && !data.sidebarGroupBy.isBlank()
                        ? data.sidebarGroupBy
                        : null;
            }
        } catch (IOException | JsonParseException ex) {
            logger.warn("Failed to load database view state from {}: {}", file, ex.getMessage());
        }
    }

    private static void copyNonBlank(@Nullable List<String> source, Set<String> target) {
        if (source == null) {
            return;
        }
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                target.add(item);
            }
        }
    }

    private static void writeAtomic(Path file, PersistedData data) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(data), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            logger.warn("Failed to persist database view state to {}: {}", file, ex.getMessage());
        }
    }

    private static final class PersistedData {
        int version = schemaVersion;
        @Nullable
        List<String> collapsedResultCategories;
        @Nullable
        List<String> collapsedSourceGroups;
        @Nullable
        List<String> expandedTreeFolders;
        @Nullable
        List<String> collapsedTreeFolders;
        boolean sidebarCollapsed;
        @Nullable
        String sidebarGroupBy;
    }
}
