package dev.vfyjxf.cirrus.production.runtime;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeAdaptersTest {

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    @Test
    void adaptsRawCatalogPreservingContainerReturnsAndMetadataAvailability() {
        ComponentStackKey waterBucket = item("testmod:water_bucket");
        ComponentStackKey emptyBucket = item("testmod:empty_bucket");
        ComponentStackKey flour = item("testmod:flour");
        ComponentStackKey dough = item("testmod:dough");
        ComponentStackKey press = item("testmod:press");

        RawRecipeRecord doughCraft = new RawRecipeRecord(
            Namespace.ofMc("crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("testmod:make_dough")),
            List.of(),
            List.of(
                new RawIngredientSlot(Optional.empty(), List.of(waterBucket), 1L, SlotMatchMode.identity),
                new RawIngredientSlot(Optional.empty(), List.of(flour), 2L, SlotMatchMode.identity)
            ),
            List.of(new RawOutputSlot(dough, 2L, 1.0f)),
            Map.of()
        );

        RawRecipeRecord timedPress = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("testmod:pressing"),
            "machine",
            Optional.of(ResourceLocation.parse("testmod:press_dough")),
            List.of(OfflineContentTypes.machine(ResourceLocation.parse("testmod:press"))),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(dough), 1L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(flour, 1L, 0.5f)),
            Map.of(
                OfflineContentTypes.parseNamespace("cirrus:time"), 80.0,
                OfflineContentTypes.parseNamespace("cirrus:energy"), 1200.0
            )
        );

        RawRecipeCatalogSnapshot rawSnap = new RawRecipeCatalogSnapshot(7L, List.of(doughCraft, timedPress));
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(flour, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RuntimeUniverseAdapter adapter = new RuntimeUniverseAdapter(
            key -> key.equals(waterBucket) ? Optional.of(emptyBucket) : Optional.empty()
        );
        RecipeUniverse universe = adapter.adapt(rawSnap, truth);

        assertEquals(7L, universe.catalogVersion());
        assertEquals(2, universe.recipeCount());
        assertTrue(universe.metadataAvailability().hasWorldTruth());
        assertTrue(universe.metadataAvailability().hasDurations());
        assertTrue(universe.metadataAvailability().hasEnergy());
        assertTrue(universe.metadataAvailability().hasChances());
        assertTrue(universe.metadataAvailability().hasExplicitContainerReturns());

        // Verify crafting remainder (emptyBucket) was recorded as an explicit ContainerReturnSlot!
        var firstRec = universe.recipeOf(0);
        assertEquals(1, firstRec.containerReturns().size());
        assertEquals(emptyBucket, universe.resourceOf(firstRec.containerReturns().getFirst().resourceId()));
        assertEquals(1L, firstRec.containerReturns().getFirst().amount());

        // Verify duration & energy on second recipe.
        var secondRec = universe.recipeOf(1);
        assertEquals(80L, secondRec.durationTicks());
        assertEquals(1200L, secondRec.energyFe());
        assertFalse(secondRec.handCraftable());

        // Verify full Phase 1 analysis runs cleanly on adapted universe.
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        assertEquals(2, model.quotientGraph().recipeCount());
        assertTrue(universe.resourceIdOf(press) >= 0 || universe.resourceIdOf(dough) >= 0);
    }
}
