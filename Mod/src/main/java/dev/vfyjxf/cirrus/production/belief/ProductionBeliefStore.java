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
    private final Map<String, LedgerEntry> enabledWormholes = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> preferredSystems = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> avoidedSystems = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> pinnedRecipes = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> bannedRecipes = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> facilityEntries = new LinkedHashMap<>();
    private final Map<ComponentStackKey, LedgerEntry> stockEntries = new LinkedHashMap<>();

    public void setOwnedStock(ComponentStackKey key, long amount, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (amount <= 0L) {
            ownedStock.remove(key);
            stockEntries.remove(key);
            return;
        }
        ownedStock.put(key, amount);
        stockEntries.put(
            key,
            new LedgerEntry("stock:" + key.displayId(), EntryKind.ownedStock, key.displayId(), amount, provenance, note)
        );
    }

    public void confirmOwnedFacility(ComponentStackKey key, int count, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (count <= 0) {
            ownedFacilities.remove(key);
            facilityEntries.remove(key);
            return;
        }
        ownedFacilities.put(key, count);
        facilityEntries.put(
            key,
            new LedgerEntry(
                "facility:" + key.displayId(), EntryKind.ownedFacility, key.displayId(), count, provenance, note
            )
        );
    }

    public void confirmWorldSource(ComponentStackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        blockedWorldSources.remove(key);
        confirmedWorldSources.put(
            key,
            new LedgerEntry(
                "world_src:" + key.displayId(), EntryKind.confirmedWorldSource, key.displayId(), 1L, provenance, note
            )
        );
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
    }

    public void enableWormhole(String wormholeId, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(wormholeId, "wormholeId");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        enabledWormholes.put(
            wormholeId,
            new LedgerEntry("wormhole:" + wormholeId, EntryKind.enabledWormhole, wormholeId, 1L, provenance, note)
        );
    }

    public void disableWormhole(String wormholeId) {
        enabledWormholes.remove(wormholeId);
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
    }

    public boolean removeByEntryId(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        if (removeMatching(stockEntries, ownedStock, entryId)) {
            return true;
        }
        if (removeMatching(facilityEntries, ownedFacilities, entryId)) {
            return true;
        }
        if (removeEntryMap(confirmedWorldSources, entryId)) {
            return true;
        }
        if (removeEntryMap(blockedWorldSources, entryId)) {
            return true;
        }
        if (removeEntryMap(enabledWormholes, entryId)) {
            return true;
        }
        if (removeEntryMap(preferredSystems, entryId)) {
            return true;
        }
        if (removeEntryMap(avoidedSystems, entryId)) {
            return true;
        }
        if (removeEntryMap(pinnedRecipes, entryId)) {
            return true;
        }
        return removeEntryMap(bannedRecipes, entryId);
    }

    public List<LedgerEntry> allEntries() {
        List<LedgerEntry> out = new ArrayList<>();
        out.addAll(stockEntries.values());
        out.addAll(facilityEntries.values());
        out.addAll(confirmedWorldSources.values());
        out.addAll(blockedWorldSources.values());
        out.addAll(enabledWormholes.values());
        out.addAll(preferredSystems.values());
        out.addAll(avoidedSystems.values());
        out.addAll(pinnedRecipes.values());
        out.addAll(bannedRecipes.values());
        return List.copyOf(out);
    }

    public ProductionBeliefSnapshot snapshot() {
        ProductionBeliefSnapshot.Builder b = ProductionBeliefSnapshot.builder();
        ownedStock.forEach(b::putOwnedStock);
        ownedFacilities.forEach(b::putOwnedFacilityCount);
        confirmedWorldSources.keySet().forEach(b::confirmWorldSource);
        blockedWorldSources.keySet().forEach(b::blockWorldSource);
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
