package dev.vfyjxf.cirrus.recipe.execution.driver.slot;

import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverLookup;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverSelector;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverSelector.MatchResult;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.InteractionContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.ScreenContext;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.InventoryMenu;
import org.jspecify.annotations.Nullable;

/**
 * Built-in client execution driver for the player's 2x2 inventory crafting grid ({@link InventoryMenu}).
 *
 * <p>Automatically executes 2x2-compatible crafting steps right inside {@link InventoryScreen} and
 * cleanly pauses with station guidance when a step requires a 3x3 Crafting Table or another machine.</p>
 */
public final class PlayerInventoryCraftingExecutionDriver extends CraftingTableExecutionDriver {

    public static final Namespace interactionId = CraftingGridSpec.playerInventory2x2.interactionId();

    public static final DriverSelector selector = context -> switch (context) {
        case InteractionContext(var id) when interactionId.equals(id) -> MatchResult.pass;
        case InteractionContext ignored -> MatchResult.reject;
        case ScreenContext(var type) when InventoryScreen.class.isAssignableFrom(type) -> MatchResult.accept;
        case MenuContext(var type) when InventoryMenu.class.isAssignableFrom(type) -> MatchResult.accept;
        case ScreenContext ignored -> MatchResult.pass;
        case MenuContext ignored -> MatchResult.reject;
        default -> MatchResult.pass;
    };

    public PlayerInventoryCraftingExecutionDriver() {
        super(
            CraftingGridSpec.playerInventory2x2,
            PlayerInventoryCraftingExecutionDriver::inventoryMenu,
            PlayerInventoryCraftingExecutionDriver::inventoryScreenOpen
        );
    }

    public static PlayerInventoryCraftingExecutionDriver create(DriverLookup lookup) {
        return new PlayerInventoryCraftingExecutionDriver();
    }

    private static @Nullable InventoryMenu inventoryMenu() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return null;
        }
        if (minecraft.screen instanceof InventoryScreen inventoryScreen) {
            return inventoryScreen.getMenu();
        }
        if (minecraft.screen instanceof AbstractContainerScreen<?> containerScreen
                && containerScreen.getMenu() instanceof InventoryMenu menu) {
            return menu;
        }
        return null;
    }

    private static boolean inventoryScreenOpen() {
        return inventoryMenu() != null;
    }
}
