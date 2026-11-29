package dev.vfyjxf.cirrus.ui.launcher;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.datafixers.util.Either;
import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.execution.ExecutionOverlay;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorInputKeyMappings;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorScreen;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorTargetRecipeState;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.Optional;

/**
 * Create-Ponder-style hold-to-plan handler for hovered items/ingredients across container screens and JEI overlays.
 *
 * <p>Holding the workbench hotkey (default {@code K}) over any item fills a compact OreUI progress bar inside its
 * tooltip and opens {@link CalculatorScreen} directly targeting that item. Tapping the hotkey when not hovering an
 * item continues to open the workbench immediately without delay.
 */
public final class CirrusQuickLaunchHandler {

    public static final long holdDurationMs = 420L;
    private static final float releaseDecayMultiplier = 2.4f;

    private static final HoldState holdState = new HoldState(holdDurationMs);
    private static @Nullable ComponentStackKey lastTargetKey;
    private static long lastFrameMs = -1L;
    private static boolean firedWhileHeld;
    private static boolean suppressUntilKeyUp;
    private static long suppressGraceUntilMs = 0L;
    private static final long postLaunchGraceMs = 220L;

    private CirrusQuickLaunchHandler() {}

    /**
     * Pure testable state machine for hold-to-plan progress and release decay.
     */
    public static final class HoldState {
        private final long durationMs;
        private float progress;

        public HoldState(long durationMs) {
            this.durationMs = Math.max(50L, durationMs);
        }

        public float progress() {
            return progress;
        }

        public void reset() {
            progress = 0f;
        }

        /**
         * Advances the hold progress by {@code deltaMs} and returns {@code true} on the frame it reaches completion.
         */
        public boolean advance(boolean holding, boolean sameTarget, long deltaMs) {
            long clampedDelta = Math.max(0L, Math.min(deltaMs, 150L));
            if (!sameTarget) {
                progress = 0f;
                return false;
            }
            if (holding) {
                progress = Math.min(1f, progress + (float) clampedDelta / (float) durationMs);
                return progress >= 1f;
            }
            if (progress > 0f) {
                progress = Math.max(0f, progress - ((float) clampedDelta / (float) durationMs) * releaseDecayMultiplier);
            }
            return false;
        }
    }

    public static void onGatherTooltipComponents(RenderTooltipEvent.GatherComponents event) {
        if (!ExecutionOverlayClientConfig.holdToPlanEnabled()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Screen screen = mc.screen;
        if (!isEligibleScreen(screen)) {
            return;
        }
        ItemStack stack = event.getItemStack();
        if (stack.isEmpty()) {
            return;
        }
        Optional<ComponentStackKey> key = ComponentStackKey.fromItemStack(stack);
        if (key.isEmpty()) {
            return;
        }
        KeyMapping mapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        if (mapping.isUnbound()) {
            return;
        }
        float progress = Objects.equals(key.get(), lastTargetKey) ? holdState.progress() : 0f;
        String keyLabel = mapping.getTranslatedKeyMessage().getString();
        event.getTooltipElements().add(Either.right(new CirrusHoldProgressTooltipComponent(keyLabel, progress)));
    }

    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        if (!ExecutionOverlayClientConfig.holdToPlanEnabled()) {
            reset();
            return;
        }
        Screen screen = event.getScreen();
        if (!isEligibleScreen(screen)) {
            reset();
            return;
        }
        long now = Util.getMillis();
        long delta = lastFrameMs < 0L ? 0L : Math.max(0L, now - lastFrameMs);
        lastFrameMs = now;

        boolean keyDown = isOpenWorkbenchKeyHeld();
        if (!keyDown) {
            firedWhileHeld = false;
        }
        TargetDemand hovered = resolveHoveredTarget(screen);
        if (hovered == null) {
            lastTargetKey = null;
            holdState.reset();
            return;
        }
        boolean sameTarget = Objects.equals(hovered.resource(), lastTargetKey);
        lastTargetKey = hovered.resource();
        boolean holding = keyDown && !firedWhileHeld;
        if (holdState.advance(holding, sameTarget, delta)) {
            firedWhileHeld = true;
            armPostLaunchSuppression();
            holdState.reset();
            lastTargetKey = null;
            CirrusUiSound.playClickSound();
            openContentRecipePicker(hovered);
        }
    }

    public static void onScreenClosing(ScreenEvent.Closing event) {
        reset();
    }

    public static boolean hasHoveredTarget(@Nullable Screen screen) {
        return ExecutionOverlayClientConfig.holdToPlanEnabled()
                && isEligibleScreen(screen)
                && resolveHoveredTarget(screen) != null;
    }

    public static boolean isTextInputActive(@Nullable Screen screen) {
        if (screen != null && screen.getFocused() instanceof EditBox) {
            return true;
        }
        try {
            IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
            if (runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus()) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // JEI optional at runtime
        }
        return false;
    }

    public static boolean isToggleExecutionTriggered(int keyCode, int scanCode) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getWindow() == null) {
            return false;
        }
        KeyMapping mapping = CalculatorInputKeyMappings.toggleExecutionOverlay;
        if (mapping.isUnbound()) {
            return false;
        }
        return mapping.matches(keyCode, scanCode)
                && isModifierActive(mapping.getKeyModifier(), mc.getWindow().getWindow());
    }

    public static void toggleExecutionOverlay(@Nullable Screen screen) {
        boolean nowOpen = ExecutionOverlayOpenState.toggle(ExecutionOverlay.activePlanVersion());
        CirrusUiSound.playClickSound();
        boolean supported = ExecutionOverlay.hasDriverFor(screen);
        if (supported) {
            CirrusQuickToastOverlay.show(
                (nowOpen ? CirrusLangs.Launcher.toastExecutionOpened : CirrusLangs.Launcher.toastExecutionClosed).component(),
                nowOpen ? CirrusQuickToastOverlay.Tone.positive : CirrusQuickToastOverlay.Tone.neutral
            );
        } else {
            CirrusQuickToastOverlay.show(
                (nowOpen ? CirrusLangs.Launcher.toastExecutionNoDriverOpen : CirrusLangs.Launcher.toastExecutionNoDriverClosed).component(),
                CirrusQuickToastOverlay.Tone.warning
            );
        }
    }

    public static void armPostLaunchSuppression() {
        suppressUntilKeyUp = true;
        suppressGraceUntilMs = Util.getMillis() + postLaunchGraceMs;
    }

    public static void notifyKeyReleased(int keyCode, int scanCode) {
        if (!suppressUntilKeyUp) {
            return;
        }
        if (CalculatorInputKeyMappings.effectiveHoldToBrowseMapping().matches(keyCode, scanCode)) {
            suppressUntilKeyUp = false;
        }
    }

    /**
     * Swallows held/repeated workbench hotkey events immediately after hold-to-open launches a screen,
     * preventing accidental command-palette opens or repeated characters.
     */
    public static boolean shouldSuppressLaunchKey(int keyCode, int scanCode) {
        if (!suppressUntilKeyUp && Util.getMillis() >= suppressGraceUntilMs) {
            return false;
        }
        if (suppressUntilKeyUp && !isOpenWorkbenchKeyHeld()) {
            suppressUntilKeyUp = false;
        }
        if (!suppressUntilKeyUp && Util.getMillis() >= suppressGraceUntilMs) {
            return false;
        }
        KeyMapping mapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        return mapping.matches(keyCode, scanCode)
                || CalculatorInputKeyMappings.isOpenWorkbenchPressed(InputConstants.getKey(keyCode, scanCode));
    }

    /**
     * Swallows matching typed characters (e.g. 'k'/'K') while the hold-to-open key is still physically held down.
     */
    public static boolean shouldSuppressLaunchChar(char codePoint) {
        if (!suppressUntilKeyUp && Util.getMillis() >= suppressGraceUntilMs) {
            return false;
        }
        if (suppressUntilKeyUp && !isOpenWorkbenchKeyHeld()) {
            suppressUntilKeyUp = false;
        }
        if (!suppressUntilKeyUp && Util.getMillis() >= suppressGraceUntilMs) {
            return false;
        }
        String bound = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping().getTranslatedKeyMessage().getString();
        return bound.length() == 1 && Character.toLowerCase(bound.charAt(0)) == Character.toLowerCase(codePoint);
    }

    private static void openContentRecipePicker(TargetDemand demand) {
        CalculatorTargetRecipeState.setDatabaseContentFilter(demand);
        Minecraft.getInstance().setScreen(new CalculatorScreen(WorkbenchMode.database));
    }

    private static boolean isEligibleScreen(@Nullable Screen screen) {
        if (screen == null || screen instanceof CalculatorScreen) {
            return false;
        }
        return !isTextInputActive(screen);
    }

    /**
     * Checks whether the effective hold-to-browse keybind (including any {@link KeyModifier} such as Ctrl/Cmd,
     * Shift, or Alt) matches the currently pressed key event so {@code openWorkbench} does not hijack combos.
     */
    public static boolean isHoldMappingTriggered(int keyCode, int scanCode) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getWindow() == null) {
            return false;
        }
        KeyMapping mapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        if (mapping.isUnbound()) {
            return false;
        }
        return mapping.matches(keyCode, scanCode)
                && isModifierActive(mapping.getKeyModifier(), mc.getWindow().getWindow());
    }

    private static boolean isOpenWorkbenchKeyHeld() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getWindow() == null) {
            return false;
        }
        KeyMapping mapping = CalculatorInputKeyMappings.effectiveHoldToBrowseMapping();
        if (mapping.isUnbound()) {
            return false;
        }
        long handle = mc.getWindow().getWindow();
        if (!isModifierActive(mapping.getKeyModifier(), handle)) {
            return false;
        }
        InputConstants.Key key = mapping.getKey();
        return switch (key.getType()) {
            case KEYSYM -> InputConstants.isKeyDown(handle, key.getValue());
            case MOUSE -> GLFW.glfwGetMouseButton(handle, key.getValue()) == GLFW.GLFW_PRESS;
            default -> false;
        };
    }

    private static boolean isModifierActive(KeyModifier modifier, long handle) {
        return switch (modifier) {
            case NONE -> !isControlDown(handle) && !isShiftDown(handle) && !isAltDown(handle);
            case CONTROL -> isControlDown(handle);
            case SHIFT -> isShiftDown(handle);
            case ALT -> isAltDown(handle);
        };
    }

    private static boolean isControlDown(long handle) {
        return Screen.hasControlDown()
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_LEFT_CONTROL)
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_RIGHT_CONTROL);
    }

    private static boolean isShiftDown(long handle) {
        return Screen.hasShiftDown()
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_LEFT_SHIFT)
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_RIGHT_SHIFT);
    }

    private static boolean isAltDown(long handle) {
        return Screen.hasAltDown()
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_LEFT_ALT)
                || InputConstants.isKeyDown(handle, GLFW.GLFW_KEY_RIGHT_ALT);
    }

    private static @Nullable TargetDemand resolveHoveredTarget(@Nullable Screen screen) {
        if (screen instanceof AbstractContainerScreen<?> containerScreen) {
            Slot slot = containerScreen.getSlotUnderMouse();
            if (slot != null && slot.hasItem()) {
                ItemStack stack = slot.getItem();
                if (!stack.isEmpty()) {
                    Optional<ComponentStackKey> key = ComponentStackKey.fromItemStack(stack);
                    if (key.isPresent()) {
                        return new TargetDemand(key.get(), Math.max(1L, stack.getCount()));
                    }
                }
            }
        }
        return resolveJeiHoveredTarget();
    }

    private static @Nullable TargetDemand resolveJeiHoveredTarget() {
        try {
            IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
            if (runtime == null) {
                return null;
            }
            Optional<ITypedIngredient<?>> listHit = runtime.getIngredientListOverlay().getIngredientUnderMouse();
            if (listHit.isPresent()) {
                TargetDemand demand = toTargetDemand(listHit.get());
                if (demand != null) {
                    return demand;
                }
            }
            Optional<ITypedIngredient<?>> bookmarkHit = runtime.getBookmarkOverlay().getIngredientUnderMouse();
            if (bookmarkHit.isPresent()) {
                TargetDemand demand = toTargetDemand(bookmarkHit.get());
                if (demand != null) {
                    return demand;
                }
            }
            if (runtime.getRecipesGui().isOpen()) {
                Optional<ItemStack> recipeItem = runtime.getRecipesGui().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
                if (recipeItem.isPresent() && !recipeItem.get().isEmpty()) {
                    Optional<ComponentStackKey> key = ComponentStackKey.fromItemStack(recipeItem.get());
                    if (key.isPresent()) {
                        return new TargetDemand(key.get(), Math.max(1L, recipeItem.get().getCount()));
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        return null;
    }

    private static <I> @Nullable TargetDemand toTargetDemand(ITypedIngredient<I> typed) {
        I raw = typed.getIngredient();
        if (raw instanceof ItemStack itemStack && !itemStack.isEmpty()) {
            Optional<ComponentStackKey> key = ComponentStackKey.fromItemStack(itemStack);
            if (key.isPresent()) {
                return new TargetDemand(key.get(), Math.max(1L, itemStack.getCount()));
            }
        }
        if (raw instanceof FluidStack fluidStack && !fluidStack.isEmpty()) {
            Optional<ComponentStackKey> key = ComponentStackKey.fromFluidStack(fluidStack);
            if (key.isPresent()) {
                return new TargetDemand(key.get(), Math.max(1L, fluidStack.getAmount()));
            }
        }
        try {
            var stackType = ContentApi.instance().findStackTypeForIngredientType(typed.getType());
            if (stackType != null) {
                long amount = stackType.getAmount(raw);
                ContentStack<?, I> stack = ContentStack
                        .fromStack(stackType, raw, amount > 0L ? amount : stackType.quantity());
                if (stack.notEmpty()) {
                    Optional<ComponentStackKey> key = CirrusContentBridge.toConcreteKey(stack);
                    if (key.isPresent()) {
                        return new TargetDemand(key.get(), Math.max(1L, stack.amount()));
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        return null;
    }

    private static void reset() {
        holdState.reset();
        lastTargetKey = null;
        lastFrameMs = -1L;
        firedWhileHeld = false;
    }
}
