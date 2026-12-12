package dev.vfyjxf.cirrus.ui.widget.calculator;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vfyjxf.cirrus.CirrusConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

public final class CalculatorInputKeyMappings {
    private static final String category = "key.categories." + CirrusConstants.modId;

    public static final KeyMapping openWorkbench = new KeyMapping(
        "key." + CirrusConstants.modId + ".calculator.open_workbench",
        KeyConflictContext.GUI,
        KeyModifier.NONE,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_K,
        category
    );

    public static final KeyMapping toggleExecutionOverlay = new KeyMapping(
        "key." + CirrusConstants.modId + ".calculator.toggle_execution_panel",
        KeyConflictContext.GUI,
        KeyModifier.ALT,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_E,
        category
    );

    /**
     * Dedicated keybind (default {@code Shift + C}) for Ponder-style hold-to-browse recipes strictly on hovered items.
     * Never opens a blank screen on empty space.
     */
    public static final KeyMapping holdToBrowseRecipes = new KeyMapping(
        "key." + CirrusConstants.modId + ".calculator.browse_hovered_recipes",
        KeyConflictContext.GUI,
        KeyModifier.SHIFT,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_C,
        category
    );

    /**
     * Hold key (default {@code Left Ctrl}) for highlighting upstream/downstream flowchart paths
     * on hover and locking/unlocking path highlight on click.
     */
    public static final KeyMapping highlightDagPath = new KeyMapping(
        "key." + CirrusConstants.modId + ".calculator.highlight_dag_path",
        KeyConflictContext.GUI,
        KeyModifier.NONE,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_LEFT_CONTROL,
        category
    );

    private CalculatorInputKeyMappings() {}

    public static void register(RegisterKeyMappingsEvent event) {
        event.register(openWorkbench);
        event.register(toggleExecutionOverlay);
        event.register(holdToBrowseRecipes);
        event.register(highlightDagPath);
    }

    /**
     * Returns whether the configured flowchart path-highlight key is currently held down.
     * When bound to Left Ctrl (the default), Right Ctrl is also accepted for convenience.
     */
    public static boolean isHighlightDagPathDown() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getWindow() == null) {
                return false;
            }
            InputConstants.Key bound = highlightDagPath.getKey();
            if (bound.equals(InputConstants.UNKNOWN)) {
                return false;
            }
            KeyModifier modifier = highlightDagPath.getKeyModifier();
            if (modifier != KeyModifier.NONE && !modifier.isActive(KeyConflictContext.GUI)) {
                return false;
            }
            long win = mc.getWindow().getWindow();
            if (bound.getType() == InputConstants.Type.KEYSYM) {
                if (modifier == KeyModifier.NONE && bound.getValue() == GLFW.GLFW_KEY_LEFT_CONTROL) {
                    return InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_CONTROL)
                            || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_CONTROL);
                }
                return InputConstants.isKeyDown(win, bound.getValue());
            }
            if (bound.getType() == InputConstants.Type.MOUSE) {
                return GLFW.glfwGetMouseButton(win, bound.getValue()) == GLFW.GLFW_PRESS;
            }
            return false;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * Returns whether the flowchart path-highlight key is currently bound to Left or Right Ctrl.
     * Used on macOS where Minecraft maps Ctrl+Left-Click to a right-click button event.
     */
    public static boolean isHighlightDagPathControlBound() {
        try {
            InputConstants.Key bound = highlightDagPath.getKey();
            return bound.getType() == InputConstants.Type.KEYSYM
                    && (bound.getValue() == GLFW.GLFW_KEY_LEFT_CONTROL
                            || bound.getValue() == GLFW.GLFW_KEY_RIGHT_CONTROL);
        } catch (RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    /**
     * Returns a compact, localized key name for DAG path-highlight tooltip hints.
     */
    public static Component highlightDagPathDisplayName() {
        try {
            InputConstants.Key bound = highlightDagPath.getKey();
            if (bound.equals(InputConstants.UNKNOWN)) {
                return Component.literal("Ctrl");
            }
            if (highlightDagPath.getKeyModifier() == KeyModifier.NONE
                    && bound.getType() == InputConstants.Type.KEYSYM
                    && (bound.getValue() == GLFW.GLFW_KEY_LEFT_CONTROL
                            || bound.getValue() == GLFW.GLFW_KEY_RIGHT_CONTROL)) {
                return Component.literal("Ctrl");
            }
            return highlightDagPath.getTranslatedKeyMessage();
        } catch (RuntimeException | LinkageError ignored) {
            return Component.literal("Ctrl");
        }
    }

    /**
     * Returns the dedicated key mapping used for hold-to-browse recipes on hovered items.
     */
    public static KeyMapping effectiveHoldToBrowseMapping() {
        return holdToBrowseRecipes;
    }

    public static boolean isToggleExecutionOverlayPressed(InputConstants.Key key) {
        return toggleExecutionOverlay.isActiveAndMatches(key);
    }

    public static boolean isOpenWorkbenchPressed(InputConstants.Key key) {
        return openWorkbench.isActiveAndMatches(key);
    }

    public static MutableComponent openWorkbenchUsage(Component usage) {
        return keyUsage(openWorkbench, usage);
    }

    public static MutableComponent keyUsage(@Nullable KeyMapping keyMapping, Component usage) {
        Component key = keyMapping == null
                ? InputConstants.Type.MOUSE.getOrCreate(GLFW.GLFW_MOUSE_BUTTON_LEFT).getDisplayName()
                : keyMapping.getTranslatedKeyMessage();
        return Component.empty().append(Component.literal("[")).append(key.copy()).append(Component.literal("] "))
                .append(usage.copy());
    }
}
