package dev.vfyjxf.cirrus.api.recipe.machine;

import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.MachineReadiness;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.MachineConstraint;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseDefinition;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseKind;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseRecord;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.planning.core.cost.MachineReadinessClassifier;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.recipe.system.WorldInteractionRecipeSystem;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.factory.Lists;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(EphemeralTestServerProvider.class)
class WorldInteractionMachineEntryTest {

    @Test
    void worldInteractionMachineEntryIsNonPhysicalAndSupportsInteractWith(MinecraftServer server) {
        Namespace id = WorldInteractionRecipeSystem.strippingSystemId;
        WorldInteractionMachineEntry entry = WorldInteractionMachineEntry.interactWith(
            id,
            Component.literal("Log Stripping"),
            new ItemStack(Items.IRON_AXE, 3),
            Component.literal("Iron Axe"),
            Component.literal("Oak Log")
        );

        assertFalse(entry.isEmpty());
        assertFalse(entry.requiresProvisioning());
        assertTrue(entry.toItemStack().isEmpty(), "WorldInteractionMachineEntry must not expose a physical ItemStack");
        assertTrue(entry.contentKey().isEmpty(), "WorldInteractionMachineEntry must not expose a physical contentKey");
        assertEquals("world_interaction:minecraft:world_interaction/stripping", entry.canonicalKey());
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
        WorldInteractionMachineEntry other = WorldInteractionMachineEntry.of(
            WorldInteractionRecipeSystem.concreteHardeningSystemId,
            Component.literal("Concrete Hardening"),
            new ItemStack(Items.LIGHT_BLUE_CONCRETE)
        );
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
        WorldInteractionMachineEntry stripping = (WorldInteractionMachineEntry) WorldInteractionRecipeSystem.stripping().conventionMachine();
        WorldInteractionMachineEntry customAltar = WorldInteractionMachineEntry.of(
            Namespace.ofMc("world_interaction/custom_altar"),
            Component.literal("Custom Altar"),
            null,
            new ItemStack(Items.BEACON),
            MachineConstraint.empty,
            true
        );

        CompiledRecipeGraph emptyGraph = new DefaultRecipeGraphCompiler()
                .compile(new RawRecipeCatalogSnapshot(1L, List.of()), new DefaultSystemAdmissionPolicy());
        Map<MachineEntry, MachineReadiness.Classification> classified = MachineReadinessClassifier.classifyAll(
            emptyGraph,
            FacilitySnapshot.empty,
            Map.of(),
            60.0,
            Set.of(stripping, customAltar),
            Map.of()
        );

        MachineReadiness.Classification strippingClass = classified.get(stripping);
        MachineReadiness.Classification altarClass = classified.get(customAltar);
        assertNotNull(strippingClass);
        assertNotNull(altarClass);
        assertEquals(MachineReadiness.owned, strippingClass.readiness());
        assertEquals(0.0, strippingClass.buildCostSeconds());
        assertEquals(MachineReadiness.heavyInvestment, altarClass.readiness());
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
        assertEquals(6, worldFolder.children().size());
        assertEquals(records.size(), worldFolder.count());
    }
}
