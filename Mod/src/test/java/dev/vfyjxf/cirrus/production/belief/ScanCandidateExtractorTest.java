package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.EntryKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanCandidateExtractorTest {

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    private static void addRecipe(
        RecipeUniverse.Builder ub,
        Namespace sys,
        String id,
        @Nullable ComponentStackKey machine,
        boolean handCraftable,
        ComponentStackKey in,
        long inAmt,
        ComponentStackKey out,
        long outAmt,
        long ticks
    ) {
        int inRes = ub.internResource(in);
        int outRes = ub.internResource(out);
        int pool = ub.internSingletonPool(inRes);
        List<MachineEntry> machines = machine == null
                ? List.of()
                : List.of(OfflineContentTypes.machine(Objects.requireNonNull(machine.location())));
        ub.addRecipe(
            sys,
            Optional.of(ResourceLocation.parse(id)),
            new MachineCapabilityId(sys),
            machines,
            handCraftable,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(pool, inAmt, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(outRes, outAmt, 1.0f)),
            ticks,
            0L
        );
    }

    @Test
    void extractsFacilitiesAndStockAndAppliesOnlyCheckedCandidates() {
        ComponentStackKey ore = item("testmod:iron_ore");
        ComponentStackKey ingot = item("testmod:iron_ingot");
        ComponentStackKey furnace = item("testmod:furnace");
        ComponentStackKey cobble = item("testmod:cobblestone");
        ComponentStackKey unknownTrash = item("testmod:unindexed_junk");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L);
        ub.internResource(ore);
        ub.internResource(ingot);
        ub.internResource(furnace);
        ub.internResource(cobble);

        addRecipe(ub, Namespace.ofMc("crafting"), "testmod:furnace", null, true, cobble, 8L, furnace, 1L, 0L);
        addRecipe(ub, Namespace.ofMc("smelting"), "testmod:smelt_iron", furnace, false, ore, 1L, ingot, 1L, 200L);

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionBeliefStore store = new ProductionBeliefStore();
        // Pre-confirm cobblestone stock at exact same count to verify deduplication.
        store.setOwnedStock(cobble, 64L, BeliefProvenance.playerConfirmed, "existing");
        long vBefore = store.version();

        List<ScanObservation> observations = List.of(
            new ScanObservation(furnace, 2L, ScanSourceKind.nearbyBlocks, "Nearby (8m)"),
            new ScanObservation(ore, 32L, ScanSourceKind.playerInventory, "Player Inventory"),
            new ScanObservation(ore, 16L, ScanSourceKind.storageNetwork, "ME Network"),
            new ScanObservation(cobble, 64L, ScanSourceKind.playerInventory, "Player Inventory"),
            new ScanObservation(unknownTrash, 5L, ScanSourceKind.playerInventory, "Player Inventory")
        );

        ScanCandidateExtractor extractor = new ScanCandidateExtractor();
        ScanCandidateBatch batch = extractor.extract(model, store.snapshot(), observations);

        // Expect 1 facility (furnace x2) + 1 stock (ore x48), cobble skipped (unchanged), unknown ignored.
        assertEquals(1, batch.facilityCandidateCount());
        assertEquals(1, batch.stockCandidateCount());
        assertEquals(0, batch.wormholeCandidateCount());
        assertEquals(1, batch.skippedAlreadyConfirmedCount());
        assertEquals(2, batch.candidates().size());

        ScanCandidate facCand = batch.candidates().getFirst();
        assertEquals(EntryKind.ownedFacility, facCand.suggestedKind());
        assertEquals(furnace, facCand.resource());
        assertEquals(2L, facCand.quantity());
        assertTrue(facCand.prechecked());

        ScanCandidate stockCand = batch.candidates().get(1);
        assertEquals(EntryKind.ownedStock, stockCand.suggestedKind());
        assertEquals(ore, stockCand.resource());
        assertEquals(48L, stockCand.quantity());
        assertTrue(stockCand.prechecked());

        // Apply ONLY the facility candidate — stock must NOT be silently written!
        int applied = extractor.applySelectedCandidates(store, batch, Set.of(facCand.candidateId()));
        assertEquals(1, applied);
        assertTrue(store.version() > vBefore);
        ProductionBeliefSnapshot snap = store.snapshot();
        assertEquals(2, snap.ownedFacilityCount(furnace));
        assertEquals(0L, snap.ownedStockAmount(ore));
        assertEquals(64L, snap.ownedStockAmount(cobble));
    }

    @Test
    void suggestsUncheckedWormholeCandidateWhenWormholeMachineObserved() {
        ComponentStackKey seedRoot = item("whmod:magic_catalyst");
        ComponentStackKey whMachine = item("whmod:magic_synthesizer");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L);
        ub.internResource(seedRoot);
        ub.internResource(whMachine);

        Namespace whSys = OfflineContentTypes.parseNamespace("whmod:synth");
        Namespace craftSys = Namespace.ofMc("crafting");
        String[] externalMods = {"moda", "modb", "modc", "modd", "mode", "modf"};
        for (int i = 0; i < 18; i++) {
            String ns = externalMods[i % externalMods.length];
            ComponentStackKey raw = item(ns + ":raw_" + i);
            ComponentStackKey out = item(ns + ":ingot_" + i);
            ub.internResource(raw);
            ub.internResource(out);
            addRecipe(ub, craftSys, ns + ":craft_" + i, null, true, raw, 1L, out, 1L, 0L);
            addRecipe(ub, whSys, "whmod:synth_" + i, whMachine, false, seedRoot, 1L, out, 1L, 100L);
        }

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        assertFalse(model.wormholeAnalysis().detectedWormholes().isEmpty());

        ProductionBeliefStore store = new ProductionBeliefStore();
        ScanCandidateExtractor extractor = new ScanCandidateExtractor();
        ScanCandidateBatch batch = extractor.extract(
            model,
            store.snapshot(),
            List.of(new ScanObservation(whMachine, 1L, ScanSourceKind.nearbyBlocks, "Nearby (8m)"))
        );

        assertEquals(model.wormholeAnalysis().detectedWormholes().size(), batch.wormholeCandidateCount());
        ScanCandidate whCand = batch.candidates().stream()
                .filter(c -> c.suggestedKind() == EntryKind.enabledWormhole)
                .findFirst()
                .orElseThrow();
        // Wormholes must be opt-in (unchecked by default)!
        assertFalse(whCand.prechecked());
        assertFalse(batch.defaultSelectedIds().contains(whCand.candidateId()));

        // Applying default selection enables facility, NOT wormhole.
        extractor.applySelectedCandidates(store, batch, batch.defaultSelectedIds());
        assertTrue(store.snapshot().enabledWormholeIds().isEmpty());

        // Explicitly selecting the wormhole enables it with playerConfirmed provenance.
        extractor.applySelectedCandidates(store, batch, Set.of(whCand.candidateId()));
        assertTrue(store.snapshot().enabledWormholeIds().contains(whCand.wormholeId()));
    }
}
