package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Auditable mutable ledger of explicit player confirmations and accepted scan candidates.
 *
 * <p>Every mutation records its {@link BeliefProvenance} and human-readable reason so players can
 * inspect, revert, or export all active world/facility/wormhole beliefs from the analytics UI.
 */
public final class ProductionBeliefStore {

    public enum EntryKind {
        ownedStock,
        ownedFacility,
        confirmedWorldSource,
        blockedWorldSource,
        bannedResource,
        enabledWormhole,
        preferredSystem,
        avoidedSystem,
        pinnedRecipe,
        bannedRecipe
    }

    public record LedgerEntry(
        String entryId,
        EntryKind kind,
        String targetDisplayId,
        long quantity,
        BeliefProvenance provenance,
        String note
    ) {}

    private final Map<ComponentStackKey, Long> ownedStock = new LinkedHashMap<>();
    private final Map<ComponentStackKey, Integer> ownedFacilities = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> confirmedWorldSources = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> blockedWorldSources = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> bannedResources = new LinkedHashMap<>();
    private final Map<String, LedgerEntry> enabledWormholes = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> preferredSystems = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> avoidedSystems = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> pinnedRecipes = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> bannedRecipes = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> facilityEntries = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> stockEntries = new LinkedHashMap<>();
    private long version;

    public long version() {
        return version;
    }

    public void clearAll() {
        ownedStock.clear();
        ownedFacilities.clear();
        confirmedWorldSources.clear();
        blockedWorldSources.clear();
        bannedResources.clear();
        enabledWormholes.clear();
        preferredSystems.clear();
        avoidedSystems.clear();
        pinnedRecipes.clear();
        bannedRecipes.clear();
        facilityEntries.clear();
        stockEntries.clear();
        version++;
    }

    public void setOwnedStock(ComponentStackKey key, long amount, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (amount <= 0L) {
            boolean removed = ownedStock.remove(key) != null;
            stockEntries.remove(key);
            if (removed) {
                version++;
            }
            return;
        }
        ownedStock.put(key, amount);
        stockEntries.put(
            key,
            new LedgerEntry("stock:" + key.displayId(), EntryKind.ownedStock, key.displayId(), amount, provenance, note)
        );
        version++;
    }

    public void confirmOwnedFacility(ComponentStackKey key, int count, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (count <= 0) {
            boolean removed = ownedFacilities.remove(key) != null;
            facilityEntries.remove(key);
            if (removed) {
                version++;
            }
            return;
        }
        ownedFacilities.put(key, count);
        facilityEntries.put(
            key,
            new LedgerEntry(
                "facility:" + key.displayId(), EntryKind.ownedFacility, key.displayId(), count, provenance, note
            )
        );
        version++;
    }

    public void confirmWorldSource(ComponentStackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        blockedWorldSources.remove(key);
        bannedResources.remove(key);
        confirmedWorldSources.put(
            key,
            new LedgerEntry(
                "world_src:" + key.displayId(), EntryKind.confirmedWorldSource, key.displayId(), 1L, provenance, note
            )
        );
        version++;
    }

    public void blockWorldSource(ComponentStackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        confirmedWorldSources.remove(key);
        blockedWorldSources.put(
            key,
            new LedgerEntry(
                "world_block:" + key.displayId(), EntryKind.blockedWorldSource, key.displayId(), 1L, provenance, note
            )
        );
        version++;
    }

    public void banResource(ComponentStackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        confirmedWorldSources.remove(key);
        ownedFacilities.remove(key);
        facilityEntries.remove(key);
        bannedResources.put(
            key,
            new LedgerEntry(
                "res_ban:" + key.displayId(), EntryKind.bannedResource, key.displayId(), 1L, provenance, note
            )
        );
        version++;
    }

    public void enableWormhole(String wormholeId, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(wormholeId, "wormholeId");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        enabledWormholes.put(
            wormholeId,
            new LedgerEntry("wormhole:" + wormholeId, EntryKind.enabledWormhole, wormholeId, 1L, provenance, note)
        );
        version++;
    }

    public void disableWormhole(String wormholeId) {
        if (enabledWormholes.remove(wormholeId) != null) {
            version++;
        }
    }

    public void preferSystem(Namespace systemId, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(systemId, "systemId");
        avoidedSystems.remove(systemId);
        preferredSystems.put(
            systemId,
            new LedgerEntry(
                "sys_prefer:" + systemId, EntryKind.preferredSystem, systemId.toString(), 1L, provenance, note
            )
        );
        version++;
    }

    public void avoidSystem(Namespace systemId, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(systemId, "systemId");
        preferredSystems.remove(systemId);
        avoidedSystems.put(
            systemId,
            new LedgerEntry(
                "sys_avoid:" + systemId, EntryKind.avoidedSystem, systemId.toString(), 1L, provenance, note
            )
        );
        version++;
    }

    public void pinRecipe(CompiledRecipeKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        bannedRecipes.remove(key);
        pinnedRecipes.put(
            key,
            new LedgerEntry(
                "rec_pin:" + key.shortString(), EntryKind.pinnedRecipe, key.shortString(), 1L, provenance, note
            )
        );
        version++;
    }

    public void banRecipe(CompiledRecipeKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        pinnedRecipes.remove(key);
        bannedRecipes.put(
            key,
            new LedgerEntry(
                "rec_ban:" + key.shortString(), EntryKind.bannedRecipe, key.shortString(), 1L, provenance, note
            )
        );
        version++;
    }

    public boolean removeByEntryId(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        boolean removed = removeMatching(stockEntries, ownedStock, entryId)
                || removeMatching(facilityEntries, ownedFacilities, entryId)
                || removeEntryMap(confirmedWorldSources, entryId)
                || removeEntryMap(blockedWorldSources, entryId)
                || removeEntryMap(bannedResources, entryId)
                || removeEntryMap(enabledWormholes, entryId)
                || removeEntryMap(preferredSystems, entryId)
                || removeEntryMap(avoidedSystems, entryId)
                || removeEntryMap(pinnedRecipes, entryId)
                || removeEntryMap(bannedRecipes, entryId);
        if (removed) {
            version++;
        }
        return removed;
    }

    public List<LedgerEntry> allEntries() {
        List<LedgerEntry> out = new ArrayList<>();
        out.addAll(stockEntries.values());
        out.addAll(facilityEntries.values());
        out.addAll(confirmedWorldSources.values());
        out.addAll(blockedWorldSources.values());
        out.addAll(bannedResources.values());
        out.addAll(enabledWormholes.values());
        out.addAll(preferredSystems.values());
        out.addAll(avoidedSystems.values());
        out.addAll(pinnedRecipes.values());
        out.addAll(bannedRecipes.values());
        return List.copyOf(out);
    }

    public record Memento(
        Map<ComponentStackKey, Long> ownedStock,
        Map<ComponentStackKey, Integer> ownedFacilities,
        Map<ComponentStackKey, LedgerEntry> confirmedWorldSources,
        Map<ComponentStackKey, LedgerEntry> blockedWorldSources,
        Map<ComponentStackKey, LedgerEntry> bannedResources,
        Map<String, LedgerEntry> enabledWormholes,
        Map<Namespace, LedgerEntry> preferredSystems,
        Map<Namespace, LedgerEntry> avoidedSystems,
        Map<CompiledRecipeKey, LedgerEntry> pinnedRecipes,
        Map<CompiledRecipeKey, LedgerEntry> bannedRecipes,
        Map<ComponentStackKey, LedgerEntry> facilityEntries,
        Map<ComponentStackKey, LedgerEntry> stockEntries
    ) {}

    public Memento captureMemento() {
        return new Memento(
            Map.copyOf(ownedStock),
            Map.copyOf(ownedFacilities),
            Map.copyOf(confirmedWorldSources),
            Map.copyOf(blockedWorldSources),
            Map.copyOf(bannedResources),
            Map.copyOf(enabledWormholes),
            Map.copyOf(preferredSystems),
            Map.copyOf(avoidedSystems),
            Map.copyOf(pinnedRecipes),
            Map.copyOf(bannedRecipes),
            Map.copyOf(facilityEntries),
            Map.copyOf(stockEntries)
        );
    }

    public void restore(Memento memento) {
        Objects.requireNonNull(memento, "memento");
        ownedStock.clear();
        ownedStock.putAll(memento.ownedStock());
        ownedFacilities.clear();
        ownedFacilities.putAll(memento.ownedFacilities());
        confirmedWorldSources.clear();
        confirmedWorldSources.putAll(memento.confirmedWorldSources());
        blockedWorldSources.clear();
        blockedWorldSources.putAll(memento.blockedWorldSources());
        bannedResources.clear();
        bannedResources.putAll(memento.bannedResources());
        enabledWormholes.clear();
        enabledWormholes.putAll(memento.enabledWormholes());
        preferredSystems.clear();
        preferredSystems.putAll(memento.preferredSystems());
        avoidedSystems.clear();
        avoidedSystems.putAll(memento.avoidedSystems());
        pinnedRecipes.clear();
        pinnedRecipes.putAll(memento.pinnedRecipes());
        bannedRecipes.clear();
        bannedRecipes.putAll(memento.bannedRecipes());
        facilityEntries.clear();
        facilityEntries.putAll(memento.facilityEntries());
        stockEntries.clear();
        stockEntries.putAll(memento.stockEntries());
        version++;
    }

    public ProductionBeliefSnapshot snapshot() {
        ProductionBeliefSnapshot.Builder b = ProductionBeliefSnapshot.builder();
        ownedStock.forEach(b::putOwnedStock);
        ownedFacilities.forEach(b::putOwnedFacilityCount);
        confirmedWorldSources.keySet().forEach(b::confirmWorldSource);
        blockedWorldSources.keySet().forEach(b::blockWorldSource);
        bannedResources.keySet().forEach(b::banResource);
        enabledWormholes.keySet().forEach(b::enableWormhole);
        preferredSystems.keySet().forEach(b::preferSystem);
        avoidedSystems.keySet().forEach(b::avoidSystem);
        pinnedRecipes.keySet().forEach(b::pinRecipe);
        bannedRecipes.keySet().forEach(b::banRecipe);
        return b.build();
    }

    private static <K, V> boolean removeMatching(
        Map<K, LedgerEntry> entries,
        Map<K, V> backing,
        String entryId
    ) {
        var it = entries.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (e.getValue().entryId().equals(entryId)) {
                backing.remove(e.getKey());
                it.remove();
                return true;
            }
        }
        return false;
    }

    private static <K> boolean removeEntryMap(Map<K, LedgerEntry> entries, String entryId) {
        var it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().entryId().equals(entryId)) {
                it.remove();
                return true;
            }
        }
        return false;
    }
}
