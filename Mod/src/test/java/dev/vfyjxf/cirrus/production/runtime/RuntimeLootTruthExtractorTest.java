package dev.vfyjxf.cirrus.production.runtime;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.AlternativesEntry;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeLootTruthExtractorTest {

    @Test
    void recursivelyExtractsItemsFromPoolsAlternativesAndNestedLootTablesWithoutReflection() {
        ResourceKey<LootTable> nestedKey = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.parse("testmod:blocks/nested_bonus")
        );

        LootTable nestedTable = LootTable.lootTable()
                .withPool(
                    LootPool.lootPool()
                            .add(LootItem.lootTableItem(Items.FLINT))
                            .add(NestedLootTable.lootTableReference(nestedKey)) // self-cycle guard test
                )
                .build();

        LootTable inlineBonus = LootTable.lootTable()
                .withPool(LootPool.lootPool().add(LootItem.lootTableItem(Items.APPLE)))
                .build();

        LootTable rootTable = LootTable.lootTable()
                .withPool(
                    LootPool.lootPool()
                            .add(
                                AlternativesEntry.alternatives(
                                    LootItem.lootTableItem(Items.STONE),
                                    LootItem.lootTableItem(Items.COBBLESTONE)
                                )
                            )
                )
                .withPool(
                    LootPool.lootPool()
                            .add(NestedLootTable.lootTableReference(nestedKey))
                            .add(NestedLootTable.inlineLootTable(inlineBonus))
                )
                .build();

        Map<ResourceKey<LootTable>, LootTable> registry = Map.of(nestedKey, nestedTable);
        Set<Item> extracted = new LinkedHashSet<>();
        RuntimeLootTruthExtractor.collectLootTableItems(rootTable, registry::get, extracted::add);

        assertEquals(Set.of(Items.STONE, Items.COBBLESTONE, Items.FLINT, Items.APPLE), extracted);
        assertTrue(extracted.contains(Items.COBBLESTONE));
    }
}
