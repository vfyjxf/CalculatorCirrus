package dev.vfyjxf.cirrus.production.analytics;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.production.belief.BeliefProvenance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.EntryKind;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.LedgerEntry;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * First-class read-only analytics view over a {@link ProductionBeliefStore}.
 *
 * <p>Gives players transparent counts by kind and provenance plus a full auditable entry list
 * suitable for one-click inspection, filtering, or rollback.
 */
public record BeliefLedgerAnalytics(
    int totalEntryCount,
    Map<EntryKind, Integer> countsByKind,
    Map<BeliefProvenance, Integer> countsByProvenance,
    List<LedgerEntry> entries
) {

    public static BeliefLedgerAnalytics build(ProductionBeliefStore store) {
        Objects.requireNonNull(store, "store");
        List<LedgerEntry> all = store.allEntries();
        EnumMap<EntryKind, Integer> byKind = new EnumMap<>(EntryKind.class);
        for (EntryKind k : EntryKind.values()) {
            byKind.put(k, 0);
        }
        EnumMap<BeliefProvenance, Integer> byProv = new EnumMap<>(BeliefProvenance.class);
        for (BeliefProvenance p : BeliefProvenance.values()) {
            byProv.put(p, 0);
        }
        for (LedgerEntry entry : all) {
            byKind.merge(entry.kind(), 1, Integer::sum);
            byProv.merge(entry.provenance(), 1, Integer::sum);
        }
        return new BeliefLedgerAnalytics(all.size(), Map.copyOf(byKind), Map.copyOf(byProv), all);
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("totalEntries", totalEntryCount);
        JsonObject kindObj = new JsonObject();
        countsByKind.forEach((k, v) -> kindObj.addProperty(k.name(), v));
        root.add("byKind", kindObj);
        JsonObject provObj = new JsonObject();
        countsByProvenance.forEach((p, v) -> provObj.addProperty(p.name(), v));
        root.add("byProvenance", provObj);
        JsonArray arr = new JsonArray();
        for (LedgerEntry e : entries) {
            JsonObject eo = new JsonObject();
            eo.addProperty("id", e.entryId());
            eo.addProperty("kind", e.kind().name());
            eo.addProperty("target", e.targetDisplayId());
            eo.addProperty("quantity", e.quantity());
            eo.addProperty("provenance", e.provenance().name());
            eo.addProperty("note", e.note());
            arr.add(eo);
        }
        root.add("entries", arr);
        return root;
    }
}
