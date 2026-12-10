package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.WorldDomainKey;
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
        baseSupply,
        confirmedWorldSource,
        blockedWorldSource,
        bannedResource,
        enabledWormhole,
        preferredSystem,
        avoidedSystem,
        ecosystemStance,
        worldDomainAccess,
        preferredResource,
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

    private final Map<StackKey, Long> ownedStock = new LinkedHashMap<>();
    private final Map<StackKey, Integer> ownedFacilities = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> baseSupplyResources = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> confirmedWorldSources = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> blockedWorldSources = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> bannedResources = new LinkedHashMap<>();
    private final Map<String, LedgerEntry> enabledWormholes = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> preferredSystems = new LinkedHashMap<>();
    private final Map<Namespace, LedgerEntry> avoidedSystems = new LinkedHashMap<>();
    private final Map<String, EcosystemStance> ecosystemStances = new LinkedHashMap<>();
    private final Map<String, LedgerEntry> ecosystemStanceEntries = new LinkedHashMap<>();
    private final Map<WorldDomainKey, Boolean> worldDomainAccess = new LinkedHashMap<>();
    private final Map<WorldDomainKey, LedgerEntry> worldDomainEntries = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> preferredResources = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> pinnedRecipes = new LinkedHashMap<>();
    private final Map<CompiledRecipeKey, LedgerEntry> bannedRecipes = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> facilityEntries = new LinkedHashMap<>();
    private final Map<StackKey, LedgerEntry> stockEntries = new LinkedHashMap<>();
    private long version;

    public long version() {
        return version;
    }

    public void clearAll() {
        ownedStock.clear();
        ownedFacilities.clear();
        baseSupplyResources.clear();
        confirmedWorldSources.clear();
        blockedWorldSources.clear();
        bannedResources.clear();
        enabledWormholes.clear();
        preferredSystems.clear();
        avoidedSystems.clear();
        ecosystemStances.clear();
        ecosystemStanceEntries.clear();
        worldDomainAccess.clear();
        worldDomainEntries.clear();
        preferredResources.clear();
        pinnedRecipes.clear();
        bannedRecipes.clear();
        facilityEntries.clear();
        stockEntries.clear();
        version++;
    }

    public void setOwnedStock(StackKey key, long amount, BeliefProvenance provenance, String note) {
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

    public void confirmOwnedFacility(StackKey key, int count, BeliefProvenance provenance, String note) {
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

    public void confirmWorldSource(StackKey key, BeliefProvenance provenance, String note) {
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

    public void blockWorldSource(StackKey key, BeliefProvenance provenance, String note) {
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

    public void banResource(StackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        confirmedWorldSources.remove(key);
        baseSupplyResources.remove(key);
        preferredResources.remove(key);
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

    public void setBaseSupply(StackKey key, boolean enabled, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (!enabled) {
            if (baseSupplyResources.remove(key) != null) {
                version++;
            }
            return;
        }
        blockedWorldSources.remove(key);
        bannedResources.remove(key);
        baseSupplyResources.put(
            key,
            new LedgerEntry(
                "base_supply:" + key.displayId(), EntryKind.baseSupply, key.displayId(), 1L, provenance, note
            )
        );
        version++;
    }

    public void setEcosystemStance(
        String modNamespace,
        EcosystemStance stance,
        BeliefProvenance provenance,
        String note
    ) {
        Objects.requireNonNull(modNamespace, "modNamespace");
        Objects.requireNonNull(stance, "stance");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        if (stance == EcosystemStance.open) {
            boolean removed = ecosystemStances.remove(modNamespace) != null;
            ecosystemStanceEntries.remove(modNamespace);
            if (removed) {
                version++;
            }
            return;
        }
        ecosystemStances.put(modNamespace, stance);
        ecosystemStanceEntries.put(
            modNamespace,
            new LedgerEntry(
                "eco:" + modNamespace,
                EntryKind.ecosystemStance,
                modNamespace + "=" + stance.name(),
                stance.ordinal(),
                provenance,
                note
            )
        );
        version++;
    }

    public void setWorldDomainAccess(
        WorldDomainKey domainKey,
        boolean allowed,
        BeliefProvenance provenance,
        String note
    ) {
        Objects.requireNonNull(domainKey, "domainKey");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        worldDomainAccess.put(domainKey, allowed);
        worldDomainEntries.put(
            domainKey,
            new LedgerEntry(
                "domain:" + domainKey.encodedId(),
                EntryKind.worldDomainAccess,
                domainKey.encodedId() + "=" + (allowed ? "allow" : "block"),
                allowed ? 1L : 0L,
                provenance,
                note
            )
        );
        version++;
    }

    public void preferResource(StackKey key, BeliefProvenance provenance, String note) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(note, "note");
        bannedResources.remove(key);
        preferredResources.put(
            key,
            new LedgerEntry(
                "res_pref:" + key.displayId(), EntryKind.preferredResource, key.displayId(), 1L, provenance, note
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
                || removeEntryMap(baseSupplyResources, entryId)
                || removeEntryMap(confirmedWorldSources, entryId)
                || removeEntryMap(blockedWorldSources, entryId)
                || removeEntryMap(bannedResources, entryId)
                || removeEntryMap(enabledWormholes, entryId)
                || removeEntryMap(preferredSystems, entryId)
                || removeEntryMap(avoidedSystems, entryId)
                || removeMatching(ecosystemStanceEntries, ecosystemStances, entryId)
                || removeMatching(worldDomainEntries, worldDomainAccess, entryId)
                || removeEntryMap(preferredResources, entryId)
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
        out.addAll(baseSupplyResources.values());
        out.addAll(confirmedWorldSources.values());
        out.addAll(blockedWorldSources.values());
        out.addAll(bannedResources.values());
        out.addAll(enabledWormholes.values());
        out.addAll(preferredSystems.values());
        out.addAll(avoidedSystems.values());
        out.addAll(ecosystemStanceEntries.values());
        out.addAll(worldDomainEntries.values());
        out.addAll(preferredResources.values());
        out.addAll(pinnedRecipes.values());
        out.addAll(bannedRecipes.values());
        return List.copyOf(out);
    }

    public record Memento(
        Map<StackKey, Long> ownedStock,
        Map<StackKey, Integer> ownedFacilities,
        Map<StackKey, LedgerEntry> baseSupplyResources,
        Map<StackKey, LedgerEntry> confirmedWorldSources,
        Map<StackKey, LedgerEntry> blockedWorldSources,
        Map<StackKey, LedgerEntry> bannedResources,
        Map<String, LedgerEntry> enabledWormholes,
        Map<Namespace, LedgerEntry> preferredSystems,
        Map<Namespace, LedgerEntry> avoidedSystems,
        Map<String, EcosystemStance> ecosystemStances,
        Map<String, LedgerEntry> ecosystemStanceEntries,
        Map<WorldDomainKey, Boolean> worldDomainAccess,
        Map<WorldDomainKey, LedgerEntry> worldDomainEntries,
        Map<StackKey, LedgerEntry> preferredResources,
        Map<CompiledRecipeKey, LedgerEntry> pinnedRecipes,
        Map<CompiledRecipeKey, LedgerEntry> bannedRecipes,
        Map<StackKey, LedgerEntry> facilityEntries,
        Map<StackKey, LedgerEntry> stockEntries
    ) {}

    public Memento captureMemento() {
        return new Memento(
            Map.copyOf(ownedStock),
            Map.copyOf(ownedFacilities),
            Map.copyOf(baseSupplyResources),
            Map.copyOf(confirmedWorldSources),
            Map.copyOf(blockedWorldSources),
            Map.copyOf(bannedResources),
            Map.copyOf(enabledWormholes),
            Map.copyOf(preferredSystems),
            Map.copyOf(avoidedSystems),
            Map.copyOf(ecosystemStances),
            Map.copyOf(ecosystemStanceEntries),
            Map.copyOf(worldDomainAccess),
            Map.copyOf(worldDomainEntries),
            Map.copyOf(preferredResources),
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
        baseSupplyResources.clear();
        baseSupplyResources.putAll(memento.baseSupplyResources());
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
        ecosystemStances.clear();
        ecosystemStances.putAll(memento.ecosystemStances());
        ecosystemStanceEntries.clear();
        ecosystemStanceEntries.putAll(memento.ecosystemStanceEntries());
        worldDomainAccess.clear();
        worldDomainAccess.putAll(memento.worldDomainAccess());
        worldDomainEntries.clear();
        worldDomainEntries.putAll(memento.worldDomainEntries());
        preferredResources.clear();
        preferredResources.putAll(memento.preferredResources());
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
        baseSupplyResources.keySet().forEach(b::addBaseSupply);
        confirmedWorldSources.keySet().forEach(b::confirmWorldSource);
        blockedWorldSources.keySet().forEach(b::blockWorldSource);
        bannedResources.keySet().forEach(b::banResource);
        enabledWormholes.keySet().forEach(b::enableWormhole);
        preferredSystems.keySet().forEach(b::preferSystem);
        avoidedSystems.keySet().forEach(b::avoidSystem);
        ecosystemStances.forEach(b::setEcosystemStance);
        worldDomainAccess.forEach(b::setWorldDomainAccess);
        preferredResources.keySet().forEach(b::preferResource);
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
