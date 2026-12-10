package dev.vfyjxf.cirrus.recipe.execution.driver.slot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.recipe.execution.interaction.CraftingGridCapability;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.Items;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.ImmutableList;

import java.util.Objects;
import java.util.Set;

/**
 * Parameterized slot layout & capability specification for crafting-grid container menus
 * (3x3 Crafting Table, 2x2 Player Inventory, or custom crafting grids).
 */
public record CraftingGridSpec(
    Namespace interactionId,
    int gridWidth,
    int gridHeight,
    int outputSlot,
    ImmutableList<Integer> gridSlots,
    int firstInventorySlot,
    int inventorySlotCount
) {

    public CraftingGridSpec {
        Objects.requireNonNull(interactionId, "interactionId");
        Objects.requireNonNull(gridSlots, "gridSlots");
        if (gridWidth <= 0 || gridHeight <= 0) {
            throw new IllegalArgumentException("Grid dimensions must be positive: " + gridWidth + "x" + gridHeight);
        }
        if (gridSlots.size() != gridWidth * gridHeight) {
            throw new IllegalArgumentException(
                "gridSlots size (" + gridSlots.size() + ") must equal gridWidth * gridHeight ("
                        + (gridWidth * gridHeight) + ")"
            );
        }
    }

    /** Vanilla 3x3 CraftingMenu: output=0, grid=1..9, inventory=10..45 (36 slots). */
    public static final CraftingGridSpec craftingTable3x3 = new CraftingGridSpec(
        CraftingGridCapability.craftingTableInteractionId,
        3,
        3,
        0,
        Lists.immutable.of(1, 2, 3, 4, 5, 6, 7, 8, 9),
        10,
        36
    );

    /** Vanilla 2x2 InventoryMenu: output=0, grid=1..4, armor=5..8 (skipped), inventory=9..44 (36 slots). */
    public static final CraftingGridSpec playerInventory2x2 = new CraftingGridSpec(
        CraftingGridCapability.playerCraftingInteractionId,
        2,
        2,
        0,
        Lists.immutable.of(1, 2, 3, 4),
        9,
        36
    );

    public int firstInputSlot() {
        return gridSlots.getFirst();
    }

    public int inputSlotCount() {
        return gridSlots.size();
    }

    public Set<StackKey> providedFacilities() {
        if (CraftingGridCapability.craftingTableInteractionId.equals(interactionId)) {
            try {
                return Set.of(StackKey.ofItem(Items.CRAFTING_TABLE));
            } catch (RuntimeException | LinkageError ignored) {
                return Set.of();
            }
        }
        return Set.of();
    }
}
