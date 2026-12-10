package dev.vfyjxf.cirrus.uitest;

import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cirrus.internal.performance.CalculatorSyntheticScenario;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionCheckpointStore;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionQueueStore;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionTargetRecipeState;
import dev.vfyjxf.cirrus.ui.execution.layout.ExecutionOverlayLayout;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.launcher.CirrusEdgeDockOverlay;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenOccupancySnapshot;
import dev.vfyjxf.cloudlib.api.ui.exclusion.ScreenRegionSensor;
import dev.vfyjxf.cloudlib.uitest.api.ClientScenario;
import dev.vfyjxf.cloudlib.uitest.api.ScenarioBuilder;
import dev.vfyjxf.cloudlib.uitest.api.TestContext;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.CraftingMenu;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Headless in-client verification of real OpenGL stencil exclusion on a {@link CraftingScreen}
 * running alongside real JEI and simulated multi-row FTB top-left chrome.
 *
 * <p>Verifies that:
 * <ol>
 *   <li>GPU stencil readback works in headless mode and captures both top-left FTB icons and JEI overlays.</li>
 *   <li>{@link CirrusEdgeDockOverlay} clears JEI's bottom-left toolbar horizontally and aligns vertically.</li>
 *   <li>{@link ExecutionOverlayLayout} clears both rows of top-left FTB icons and the bottom button band.</li>
 *   <li>Clicking JEI's search box and typing a filter query never causes the Execution Overlay to expand
 *       upward over the top-left FTB icons.</li>
 * </ol>
 */
@ClientScenario(
    name = "cirrus.execution.stencil_avoidance",
    group = "execution",
    tags = {"execution", "stencil", "jei", "visual"},
    requiresWorld = true,
    hideGui = true,
    timeoutMs = 30_000,
    scenarioTimeoutMs = 150_000
)
public final class ExecutionOverlayStencilAvoidanceScenario {

    // Two rows of 18x18 icons at top-left in vanilla GUI coordinates, mirroring FTB Library's sidebar:
    // Row 1: y in [4, 22), Row 2: y in [24, 42).
    private static final int ftbRow1Y = 4;
    private static final int ftbRow2Y = 24;
    private static final int ftbIconSize = 18;
    private static final int ftbBottomVanillaY = ftbRow2Y + ftbIconSize;

    private @Nullable StencilTestCraftingScreen screen;
    private @Nullable RecipeApiImpl previousApi;
    private @Nullable Rect2i baselinePanelBounds;
    private @Nullable Rect2i baselineDockBounds;
    private int ftbBottomLogicalY;

    public void define(ScenarioBuilder build) {
        build.guiScale(2)
                .log("execution.stencil_avoidance: headless real-GL stencil avoidance with JEI search click")
                .waitUntil("JEI runtime is ready", () -> CirrusJeiPlugin.jeiRuntimeOrNull() != null)
                .action("setup synthetic execution plan and open CraftingScreen with simulated FTB icons", ctx -> {
                    CalculatorSyntheticScenario.Scenario primary = CalculatorSyntheticScenario.createWorkbenchLike(5);
                    previousApi = CalculatorSyntheticScenario.attachRecipeApi(primary.system());
                    ExecutionOverlayOpenState.setOpen(true);
                    ExecutionCheckpointStore.clearAll();
                    ExecutionQueueStore.clearAll();
                    ExecutionQueueStore.enqueue(primary.target(), 2, null, 4, true);

                    LocalPlayer player = Minecraft.getInstance().player;
                    if (player == null) {
                        throw new IllegalStateException("LocalPlayer is null in world scenario");
                    }
                    Inventory inv = player.getInventory();
                    CraftingMenu menu = new CraftingMenu(0, inv);
                    StencilTestCraftingScreen opened = new StencilTestCraftingScreen(menu, inv);
                    screen = opened;
                    Minecraft.getInstance().setScreen(opened);
                })
                .awaitScreen(StencilTestCraftingScreen.class)
                .waitUntil("GPU stencil snapshot is available for CraftingScreen", () -> {
                    Screen current = screen;
                    if (current == null) {
                        return false;
                    }
                    ScreenOccupancySnapshot snap = ScreenRegionSensor.instance().latest(current).orElse(null);
                    return snap != null && snap.hasStencilData();
                })
                .frames(8)
                .action("record baseline panel and dock bounds before JEI search interaction", ctx -> {
                    StencilTestCraftingScreen current = requireScreen();
                    UiViewportScale scale = currentScale();
                    ftbBottomLogicalY = (int) Math.ceil(scale.toLogicalY(ftbBottomVanillaY));
                    baselinePanelBounds = ExecutionOverlayLayout.panelBounds(
                        current,
                        scale.logicalWidth(),
                        scale.logicalHeight(),
                        scale
                    );
                    baselineDockBounds = CirrusEdgeDockOverlay.currentDockBounds(current, scale);
                })
                .check("baseline stencil snapshot detected top-left FTB chrome in bitmap", () -> {
                    StencilTestCraftingScreen current = requireScreen();
                    UiViewportScale scale = currentScale();
                    ScreenOccupancySnapshot snap = ScreenRegionSensor.instance().latest(current).orElse(null);
                    if (snap == null || !snap.hasStencilData()) {
                        return false;
                    }
                    List<Rect2i> bands = ExecutionOverlayLayout.extractColumnChromeFromBitmap(
                        snap.bitmap(),
                        ExecutionOverlayLayout.jeiLeftInset,
                        220,
                        scale
                    );
                    return !bands.isEmpty() && bands.get(0).getY() + bands.get(0).getHeight() >= ftbBottomLogicalY;
                })
                .check("baseline ExecutionOverlay clears both FTB rows and bottom dock", () -> {
                    Rect2i panel = baselinePanelBounds;
                    Rect2i dock = baselineDockBounds;
                    return panel != null
                            && dock != null
                            && panel.getY() >= ftbBottomLogicalY
                            && panel.getY() + panel.getHeight() <= dock.getY()
                            && panel.getHeight() >= 160;
                })
                .check("baseline CirrusEdgeDockOverlay clears JEI bottom-left buttons horizontally", () -> {
                    Rect2i dock = baselineDockBounds;
                    UiViewportScale scale = currentScale();
                    if (dock == null) {
                        return false;
                    }
                    // JEI renders its bottom-left bookmark/history buttons starting near x=2..42 vanilla;
                    // the dock must slide cleanly to their right and stay inside the bottom viewport band.
                    int minClearedX = (int) Math.floor(scale.toLogicalX(22));
                    return dock.getX() >= minClearedX
                            && dock.getX() + dock.getWidth() <= scale.logicalWidth()
                            && dock.getY() + dock.getHeight() <= scale.logicalHeight();
                })
                .screenshot("stencil-avoidance-before-jei-search")
                .action("click JEI search box at bottom-right and type filter query", this::clickJeiSearchAndType)
                .frames(10)
                .check("ExecutionOverlay does NOT expand upward onto FTB icons after clicking JEI search", () -> {
                    StencilTestCraftingScreen current = requireScreen();
                    UiViewportScale scale = currentScale();
                    Rect2i after = ExecutionOverlayLayout.panelBounds(
                        current,
                        scale.logicalWidth(),
                        scale.logicalHeight(),
                        scale
                    );
                    Rect2i dock = CirrusEdgeDockOverlay.currentDockBounds(current, scale);
                    Rect2i before = baselinePanelBounds;
                    return before != null
                            && dock != null
                            && after.getY() >= ftbBottomLogicalY
                            && after.getY() == before.getY()
                            && after.getY() + after.getHeight() <= dock.getY();
                })
                .check("CirrusEdgeDockOverlay remains stable after JEI search focus and filtering", () -> {
                    StencilTestCraftingScreen current = requireScreen();
                    UiViewportScale scale = currentScale();
                    Rect2i afterDock = CirrusEdgeDockOverlay.currentDockBounds(current, scale);
                    Rect2i beforeDock = baselineDockBounds;
                    return beforeDock != null
                            && afterDock != null
                            && Math.abs(afterDock.getX() - beforeDock.getX()) <= 8
                            && Math.abs(afterDock.getY() - beforeDock.getY()) <= 4;
                })
                .screenshot("stencil-avoidance-after-jei-search")
                .action("double-click JEI search box to toggle highlight mode and clear filter", ctx -> {
                    clickJeiSearchBox(ctx);
                    clickJeiSearchBox(ctx);
                    setJeiFilterText("");
                })
                .frames(8)
                .check("ExecutionOverlay remains clear of FTB icons after JEI search highlight toggle", () -> {
                    StencilTestCraftingScreen current = requireScreen();
                    UiViewportScale scale = currentScale();
                    Rect2i afterClear = ExecutionOverlayLayout.panelBounds(
                        current,
                        scale.logicalWidth(),
                        scale.logicalHeight(),
                        scale
                    );
                    Rect2i before = baselinePanelBounds;
                    return before != null
                            && afterClear.getY() >= ftbBottomLogicalY
                            && afterClear.getY() == before.getY();
                })
                .teardown(this::cleanup);
    }

    private void clickJeiSearchBox(TestContext ctx) {
        StencilTestCraftingScreen current = requireScreen();
        // JEI places its search field along the bottom-right, just left of the 20px config button.
        float searchX = Math.max(current.width - 70f, current.width * 0.78f);
        float searchY = Math.max(current.height - 12f, 10f);
        ctx.driver().placeCursor(searchX, searchY);
        ctx.driver().moveTo(current, searchX, searchY);
        ctx.driver().mouseDown(current, searchX, searchY, 0);
        ctx.driver().mouseUp(current, searchX, searchY, 0);
    }

    private void clickJeiSearchAndType(TestContext ctx) {
        StencilTestCraftingScreen current = requireScreen();
        clickJeiSearchBox(ctx);
        String query = "iron";
        for (int i = 0; i < query.length(); i++) {
            ctx.driver().charTyped(current, query.charAt(i), 0);
        }
        if (jeiFilterText().isEmpty()) {
            setJeiFilterText(query);
        }
    }

    @SuppressWarnings("removal")
    private static String jeiFilterText() {
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        return runtime == null ? "" : runtime.getIngredientFilter().getFilterText();
    }

    @SuppressWarnings("removal")
    private static void setJeiFilterText(String text) {
        IJeiRuntime runtime = CirrusJeiPlugin.jeiRuntimeOrNull();
        if (runtime != null) {
            runtime.getIngredientFilter().setFilterText(text);
        }
    }

    private StencilTestCraftingScreen requireScreen() {
        StencilTestCraftingScreen current = screen;
        if (current == null) {
            throw new IllegalStateException("StencilTestCraftingScreen was not opened");
        }
        return current;
    }

    private static UiViewportScale currentScale() {
        return UiViewportScale.resolveWindow(ExecutionOverlayClientConfig.workbenchUiDensityPolicy());
    }

    private void cleanup() {
        setJeiFilterText("");
        ExecutionOverlayOpenState.setOpen(false);
        ExecutionTargetRecipeState.clear();
        ExecutionCheckpointStore.clearAll();
        ExecutionQueueStore.clearAll();
        if (previousApi != null) {
            CalculatorSyntheticScenario.restoreRecipeApi(previousApi);
            previousApi = null;
        }
        Minecraft.getInstance().setScreen(null);
        screen = null;
    }

    /**
     * Real {@link CraftingScreen} subclass that renders two rows of simulated FTB top-left icons
     * directly in {@link #render} (outside {@code children()}) so detection relies on the GPU stencil
     * sensor rather than vanilla widget bounds.
     */
    private static final class StencilTestCraftingScreen extends CraftingScreen {

        StencilTestCraftingScreen(CraftingMenu menu, Inventory inv) {
            super(menu, inv, Component.literal("Crafting"));
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            super.render(graphics, mouseX, mouseY, partialTick);
            // Draw 2x2 simulated FTB sidebar icons in the top-left corner.
            drawSimulatedFtbIcon(graphics, 4, ftbRow1Y, 0xFF28D7B5);
            drawSimulatedFtbIcon(graphics, 24, ftbRow1Y, 0xFF3FA9F5);
            drawSimulatedFtbIcon(graphics, 4, ftbRow2Y, 0xFFF5A623);
            drawSimulatedFtbIcon(graphics, 24, ftbRow2Y, 0xFFE95C88);
        }

        private static void drawSimulatedFtbIcon(GuiGraphics graphics, int x, int y, int fillColor) {
            graphics.fill(x, y, x + ftbIconSize, y + ftbIconSize, 0xFF141820);
            graphics.fill(x + 2, y + 2, x + ftbIconSize - 2, y + ftbIconSize - 2, fillColor);
        }
    }
}
