package dev.vfyjxf.cirrus.ui.execution;

import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSideRequirement;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverLookup;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.ExecutionDriverHandle;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuTypeContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.ScreenContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.SideContext;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionDriverApiImpl;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionQueueStore;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionTargetRecipeState;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayRoot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.ui.exclusion.CaptureCadence;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenExclusionQuery;
import dev.vfyjxf.cloudlib.api.ui.overlay.OverlayEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.jspecify.annotations.Nullable;

public class ExecutionOverlay {
    //region entry

    public static final OverlayEntry<ExecutionOverlayRoot> entry = OverlayEntry
            .screen(CirrusNamespaces.ofMod("execution"), context -> {
                if (!(context.screen() instanceof AbstractContainerScreen<?>)) {
                    return null;
                }
                if (context.minecraft().level == null) {
                    return null;
                }
                var api = ExecutionDriverApiImpl.instance();
                if (api == null) {
                    return null;
                }
                ExecutionDriverHandle handle = api.resolveClient(fromScreen(context.screen()));
                if (handle == null) {
                    return null;
                }
                ExecutionOverlayOpenState.syncForScreenOpen(
                    ExecutionOverlayClientConfig.executionAutoPeekEnabled(),
                    hasActivePlan(),
                    activePlanVersion()
                );
                Rect2i bounds = ExecutionOverlayOpenState.open()
                        ? ExecutionOverlayLayout.panelBounds(context)
                        : new Rect2i(0, 0, 0, 0);
                return new ExecutionOverlayRoot(handle, bounds, context.width(), context.height());
            }, (widget, context) -> widget.exclusionBounds())
            .withDensityPolicy(ExecutionOverlayClientConfig::workbenchUiDensityPolicy)
            .withScreenExclusionSensing(
                ScreenExclusionQuery.builder()
                        .screenFilter(
                            screen -> screen instanceof AbstractContainerScreen<?>
                                    && ExecutionOverlayOpenState.open()
                        )
                        .cellSize(4)
                        .cadence(CaptureCadence.reactive)
                        .includeKnownBounds(false)
                        .includeTooltips(false)
                        .build()
            );
    /**
     * Returns {@code true} only when the Execution Overlay is both open AND actually has a client driver
     * mounted for {@code screen} (i.e. it is genuinely rendering on this screen).
     */
    public static boolean hasDriverFor(@Nullable Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?>)) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return false;
        }
        var api = ExecutionDriverApiImpl.instance();
        if (api == null) {
            return false;
        }
        return api.resolveClient(fromScreen(screen)) != null;
    }

    public static boolean isActiveOn(@Nullable Screen screen) {
        return ExecutionOverlayOpenState.open() && hasDriverFor(screen);
    }

    public static boolean hasActivePlan() {
        return ExecutionTargetRecipeState.current() != null || ExecutionQueueStore.size() > 0;
    }

    public static long activePlanVersion() {
        var current = ExecutionTargetRecipeState.current();
        long targetVer = current == null ? 0L : current.version();
        return targetVer * 31L + ExecutionQueueStore.size();
    }
    //endregion

    //region lookup
    private static DriverLookup fromScreen(@Nullable Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) {
            return DriverLookup.of(
                new SideContext(ExecutionSideRequirement.client),
                screen == null ? new ScreenContext(Screen.class) : new ScreenContext(screen.getClass())
            );
        }
        AbstractContainerMenu menu = containerScreen.getMenu();
        MenuTypeContext menuTypeContext;
        try {
            menuTypeContext = new MenuTypeContext(menu.getType());
        } catch (UnsupportedOperationException ignored) {
            menuTypeContext = null;
        }
        if (menuTypeContext == null) {
            return DriverLookup.of(
                new SideContext(ExecutionSideRequirement.client),
                new ScreenContext(screen.getClass()),
                new MenuContext(menu.getClass())
            );
        }
        return DriverLookup.of(
            new SideContext(ExecutionSideRequirement.client),
            new ScreenContext(screen.getClass()),
            new MenuContext(menu.getClass()),
            menuTypeContext
        );
    }
    //endregion
}
