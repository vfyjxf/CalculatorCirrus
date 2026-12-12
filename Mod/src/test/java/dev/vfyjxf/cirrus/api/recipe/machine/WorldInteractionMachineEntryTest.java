package dev.vfyjxf.cirrus.api.recipe.machine;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.MachineConstraint;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseDefinition;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseKind;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseRecord;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cirrus.recipe.system.WorldInteractionRecipeSystem;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.factory.Lists;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(EphemeralTestServerProvider.class)
class WorldInteractionMachineEntryTest {

    @Test
    void worldInteractionMachineEntryIsNonPhysicalAndSupportsInteractWith(MinecraftServer server) {
        Namespace id = WorldInteractionRecipeSystem.blockInteractionSystemId;
        WorldInteractionMachineEntry entry = WorldInteractionMachineEntry.interactWith(
            id,
            Component.literal("Block Interaction"),
            new ItemStack(Items.IRON_AXE, 3),
            Component.literal("Iron Axe"),
            Component.literal("Oak Log")
        );

        assertFalse(entry.isEmpty());
        assertFalse(entry.requiresProvisioning());
        assertEquals(WorldInteractionMachineEntry.InteractionKind.blockRightClick, entry.interactionKind());
        assertTrue(entry.toItemStack().isEmpty(), "WorldInteractionMachineEntry must not expose a physical ItemStack");
        assertTrue(entry.contentKey().isEmpty(), "WorldInteractionMachineEntry must not expose a physical contentKey");
        assertEquals("world_interaction:minecraft:world_interaction/block_interaction", entry.canonicalKey());
        assertEquals(1, entry.icon().getCount());
        assertTrue(entry.icon().is(Items.IRON_AXE));
        assertTrue(entry.iconStack().isPresent());
        assertTrue(entry.interactionHint().isPresent());
        assertEquals(entry.displayName(), CoPilotPaint.machineName(entry));

        // Defensive copy: mutating returned icon does not mutate entry
        ItemStack copy = entry.icon();
        copy.setCount(64);
        assertEquals(1, entry.icon().getCount());

        // Equality & comparator
        WorldInteractionMachineEntry same = WorldInteractionMachineEntry.of(
            id,
            Component.literal("Other Title"),
            new ItemStack(Items.DIAMOND_AXE)
        );
        WorldInteractionMachineEntry other = WorldInteractionMachineEntry.environmental(
            WorldInteractionRecipeSystem.environmentalAgingSystemId,
            "cirrus.machine.world_interaction.environmental_aging",
            "cirrus.machine.world_interaction.environmental_aging_hint",
            new ItemStack(Items.WEATHERED_COPPER)
        );
        assertEquals(WorldInteractionMachineEntry.InteractionKind.environmental, other.interactionKind());
        assertEquals(entry, same);
        assertTrue(entry.matches(same));
        assertNotEquals(entry, other);
        assertFalse(entry.matches(other));
        assertNotEquals(0, MachineEntry.comparator.compare(entry, other));

        // Capability grouping keeps each world interaction distinct
        assertNotEquals(
            MachineCapabilityGroups.capabilityOfMachine(entry),
            MachineCapabilityGroups.capabilityOfMachine(other)
        );
    }

    @Test
    void nonProvisioningWorldInteractionIsClassifiedAsOwned(MinecraftServer server) {
        WorldInteractionMachineEntry blockInteraction = (WorldInteractionMachineEntry) WorldInteractionRecipeSystem
                .blockInteraction().conventionMachine();
        WorldInteractionMachineEntry customAltar = WorldInteractionMachineEntry.of(
            Namespace.ofMc("world_interaction/custom_altar"),
            Component.literal("Custom Altar"),
            null,
            new ItemStack(Items.BEACON),
            MachineConstraint.empty,
            true
        );

        StackKey oakLog = StackKey.ofItem(Items.OAK_LOG);
        StackKey strippedLog = StackKey.ofItem(Items.STRIPPED_OAK_LOG);
        StackKey star = StackKey.ofItem(Items.NETHER_STAR);

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        int oakId = b.internResource(oakLog);
        int strippedId = b.internResource(strippedLog);
        int starId = b.internResource(star);
        b.addRecipe(
            WorldInteractionRecipeSystem.blockInteractionSystemId,
            Optional.empty(),
            MachineCapabilityGroups.capabilityOfMachine(blockInteraction),
            List.of(blockInteraction),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new RawRecipeGraph.ConsumedInputSlot(Optional.empty(), new int[]{oakId}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new RawRecipeGraph.OutputSlot(strippedId, 1L, 1.0f)),
            0L,
            0L,
            0L,
            false
        );
        b.addRecipe(
            Namespace.ofMc("world_interaction/custom_altar"),
            Optional.empty(),
            MachineCapabilityGroups.capabilityOfMachine(customAltar),
            List.of(customAltar),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new RawRecipeGraph.ConsumedInputSlot(Optional.empty(), new int[]{oakId}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new RawRecipeGraph.OutputSlot(starId, 1L, 1.0f)),
            0L,
            0L,
            0L,
            false
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, WorldPlanningProfile.defaults(), PlanningInventoryView.empty);

        ChannelStatus blockStatus = world.channelStatus(
            new ReusableChannel.MachineChannelKey(MachineCapabilityGroups.capabilityOfMachine(blockInteraction))
        ).orElseThrow();
        ChannelStatus altarStatus = world.channelStatus(
            new ReusableChannel.MachineChannelKey(MachineCapabilityGroups.capabilityOfMachine(customAltar))
        ).orElseThrow();

        assertTrue(blockStatus.isOwned(), "Non-provisioning world interaction must be Owned at Tier 0");
        assertTrue(altarStatus instanceof ChannelStatus.Unbootstrappable, "Provisioning uncraftable altar must be Unbootstrappable");
    }

    @Test
    void waterInteractionMachineRequiresProvisionableWaterAndUnlocksViaWaterBucket(MinecraftServer server) {
        MachineEntry waterMachine = WorldInteractionRecipeSystem.waterInteraction().conventionMachine();
        assertTrue(waterMachine instanceof StackMachineEntry);
        assertEquals(Optional.of(StackKey.ofFluid(Fluids.WATER)), waterMachine.contentKey());

        MachineEntry blockInteraction = WorldInteractionRecipeSystem.blockInteraction().conventionMachine();
        StackKey water = StackKey.ofFluid(Fluids.WATER);
        StackKey waterBucket = StackKey.ofItem(Items.WATER_BUCKET);
        StackKey emptyBucket = StackKey.ofItem(Items.BUCKET);
        StackKey powder = StackKey.ofItem(Items.WHITE_CONCRETE_POWDER);
        StackKey concrete = StackKey.ofItem(Items.WHITE_CONCRETE);

        // Case 1: Only concrete hardening exists; no water in stock and no way to produce water -> Unbootstrappable
        RawRecipeGraph.Builder noWaterSource = RawRecipeGraph.builder(1L);
        int waterId1 = noWaterSource.internResource(water);
        int powderId1 = noWaterSource.internResource(powder);
        int concreteId1 = noWaterSource.internResource(concrete);
        assertTrue(waterId1 >= 0);
        noWaterSource.addRecipe(
            WorldInteractionRecipeSystem.waterInteractionSystemId,
            Optional.empty(),
            MachineCapabilityGroups.capabilityOfMachine(waterMachine),
            List.of(waterMachine),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new RawRecipeGraph.ConsumedInputSlot(Optional.empty(), new int[]{powderId1}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new RawRecipeGraph.OutputSlot(concreteId1, 1L, 1.0f)),
            0L,
            0L,
            0L,
            false
        );
        PurifiedRecipeGraph purifiedNoSource = RecipeGraphPurifier.defaults().run(noWaterSource.build());
        ResolvedWorldView worldNoSource = ResolvedWorldView.resolve(
            purifiedNoSource,
            WorldPlanningProfile.defaults(),
            PlanningInventoryView.empty
        );
        ChannelStatus noSourceStatus = worldNoSource.channelStatus(
            new ReusableChannel.MachineChannelKey(MachineCapabilityGroups.capabilityOfMachine(waterMachine))
        ).orElseThrow();
        assertTrue(
            noSourceStatus instanceof ChannelStatus.Unbootstrappable,
            "Water interaction must be Unbootstrappable when water is neither stocked nor craftable"
        );

        // Case 2: Adding pour_water_bucket (Water Bucket -> Water + Bucket) with a Water Bucket in inventory unlocks Water as Provisionable
        RawRecipeGraph.Builder withPour = RawRecipeGraph.builder(1L);
        int waterId2 = withPour.internResource(water);
        int waterBucketId2 = withPour.internResource(waterBucket);
        int emptyBucketId2 = withPour.internResource(emptyBucket);
        int powderId2 = withPour.internResource(powder);
        int concreteId2 = withPour.internResource(concrete);
        withPour.addRecipe(
            WorldInteractionRecipeSystem.blockInteractionSystemId,
            Optional.empty(),
            MachineCapabilityGroups.capabilityOfMachine(blockInteraction),
            List.of(blockInteraction),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new RawRecipeGraph.ConsumedInputSlot(Optional.empty(), new int[]{waterBucketId2}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(
                new RawRecipeGraph.OutputSlot(waterId2, 1000L, 1.0f),
                new RawRecipeGraph.OutputSlot(emptyBucketId2, 1L, 1.0f)
            ),
            0L,
            0L,
            0L,
            false
        );
        withPour.addRecipe(
            WorldInteractionRecipeSystem.waterInteractionSystemId,
            Optional.empty(),
            MachineCapabilityGroups.capabilityOfMachine(waterMachine),
            List.of(waterMachine),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new RawRecipeGraph.ConsumedInputSlot(Optional.empty(), new int[]{powderId2}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new RawRecipeGraph.OutputSlot(concreteId2, 1L, 1.0f)),
            0L,
            0L,
            0L,
            false
        );
        PurifiedRecipeGraph purifiedWithPour = RecipeGraphPurifier.defaults().run(withPour.build());
        PlanningInventoryView bucketStock = PlanningInventoryView.builder().add(waterBucket, 1L).build();
        ResolvedWorldView worldWithBucket = ResolvedWorldView.resolve(
            purifiedWithPour,
            WorldPlanningProfile.defaults(),
            bucketStock
        );
        ChannelStatus provisionableStatus = worldWithBucket.channelStatus(
            new ReusableChannel.MachineChannelKey(MachineCapabilityGroups.capabilityOfMachine(waterMachine))
        ).orElseThrow();
        assertTrue(
            provisionableStatus instanceof ChannelStatus.Provisionable,
            "Water interaction must become Provisionable when Water can be sourced via Water Bucket"
        );
        assertEquals(
            ContentStack.fromContent(Fluids.WATER, 1000).key(),
            waterMachine.contentKey().orElseThrow()
        );
    }

    @Test
    void worldInteractionSystemsGroupUnderMinecraftWorldInteractionSubfolder(MinecraftServer server) {
        RecipeApi api = RecipeApi.instance();
        List<RecipeSystem<?>> worldSystems = new ArrayList<>();
        Map<Namespace, List<Namespace>> tagsBySystem = new LinkedHashMap<>();
        for (Namespace id : WorldInteractionRecipeSystem.categorizedSystemIds) {
            RecipeSystem<?> sys = api.findSystem(id);
            assertNotNull(sys, "Expected registered world interaction system: " + id);
            worldSystems.add(sys);
            tagsBySystem.put(id, api.getSystemTags(id).toList());
        }

        DatabaseDefinition db = new DatabaseDefinition(
            "world_test",
            "World Test",
            DatabaseKind.system,
            true,
            0,
            WorldInteractionRecipeSystem.categorizedSystemIds
        );
        RecipeDatabaseIndex index = RecipeDatabaseIndex.build(
            List.of(db),
            Lists.immutable.withAll(worldSystems),
            tagsBySystem
        );
        List<RecipeDatabaseRecord> records = index.records();
        assertFalse(records.isEmpty());

        List<DatabaseCategoryTree.CategoryNode> roots = DatabaseCategoryTree.buildSystemTree(records);
        assertEquals(1, roots.size());
        DatabaseCategoryTree.CategoryNode minecraftFolder = roots.getFirst();
        assertTrue(minecraftFolder.isFolder());
        assertEquals(1, minecraftFolder.children().size());

        DatabaseCategoryTree.CategoryNode worldFolder = minecraftFolder.children().getFirst();
        assertTrue(worldFolder.isFolder());
        assertEquals(3, worldFolder.children().size());
        assertEquals(records.size(), worldFolder.count());
    }
}
