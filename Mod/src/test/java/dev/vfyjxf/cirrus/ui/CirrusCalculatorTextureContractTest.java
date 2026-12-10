package dev.vfyjxf.cirrus.ui;

import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CirrusCalculatorTextureContractTest {

    @Test
    void workbenchThemedTexturesAreRegisteredForBothThemes() {
        for (WorkbenchThemeMode mode : WorkbenchThemeMode.values()) {
            List<VisualTexture> textures = CirrusTextures.Workbench.all(mode);
            assertEquals(23, textures.size(), mode + " must expose every themed workbench texture");
            for (int index = 0; index < textures.size(); index++) {
                assertNotNull(textures.get(index), mode + " texture #" + index + " must not be null");
            }
        }
    }

    @Test
    void workbenchThemedTexturesAreLazilyCached() {
        assertSame(
            CirrusTextures.Workbench.dockIsland(WorkbenchThemeMode.obsidianBlueprint),
            CirrusTextures.Workbench.dockIsland(WorkbenchThemeMode.obsidianBlueprint),
            "themed accessors must cache the first construction"
        );
        assertNotSame(
            CirrusTextures.Workbench.dockIsland(WorkbenchThemeMode.obsidianBlueprint),
            CirrusTextures.Workbench.dockIsland(WorkbenchThemeMode.atelierStone),
            "each theme must resolve its own dock island texture"
        );
        assertNotSame(
            CirrusTextures.Workbench.cardSurface(WorkbenchThemeMode.obsidianBlueprint),
            CirrusTextures.Workbench.cardSurface(WorkbenchThemeMode.atelierStone)
        );
        assertSame(
            CirrusTextures.Workbench.toggleTripleRightUnselected(WorkbenchThemeMode.atelierStone),
            OreUiTextures.Light.btnUp,
            "atelier uses crisp 90-degree OreUI light stone textures"
        );
    }

    @Test
    void projectionAndLiveStockPixelArtSpritesExistForBothThemes() {
        List<ImageTexture> icons = List.of(
            CirrusTextures.Icon.Projection.save,
            CirrusTextures.Icon.Projection.saveAs,
            CirrusTextures.Icon.Projection.scopeRecipe,
            CirrusTextures.Icon.Projection.scopeSystem,
            CirrusTextures.Icon.Projection.scopeGlobal,
            CirrusTextures.Icon.Projection.ruleItem,
            CirrusTextures.Icon.Projection.ruleSlot,
            CirrusTextures.Icon.Projection.ruleFe,
            CirrusTextures.Icon.Projection.close,
            CirrusTextures.Icon.Projection.hintSpark,
            CirrusTextures.Icon.Workbench.liveStockOn,
            CirrusTextures.Icon.Workbench.liveStockOnHover,
            CirrusTextures.Icon.Workbench.liveStockOff,
            CirrusTextures.Icon.Workbench.liveStockOffHover,
            CirrusTextures.Icon.Workbench.loopExpand,
            CirrusTextures.Icon.Workbench.loopCollapse,
            CirrusTextures.Icon.Workbench.loopFocus
        );
        ClassLoader loader = CirrusTextures.class.getClassLoader();
        for (ImageTexture light : icons) {
            ImageTexture resolvedLight = CirrusThemeIcons.resolve(light, WorkbenchThemeMode.atelierStone);
            ImageTexture resolvedDark = CirrusThemeIcons.resolve(light, WorkbenchThemeMode.obsidianBlueprint);
            assertSame(light, resolvedLight);
            assertNotSame(light, resolvedDark, "dark variant must exist for " + light.location());
            String lightPath = "assets/" + resolvedLight.location().getNamespace() + "/textures/cirrus/gui/"
                    + resolvedLight.location().getPath() + ".png";
            String darkPath = "assets/" + resolvedDark.location().getNamespace() + "/textures/cirrus/gui/"
                    + resolvedDark.location().getPath() + ".png";
            assertNotNull(loader.getResource(lightPath), "missing light sprite: " + lightPath);
            assertNotNull(loader.getResource(darkPath), "missing dark sprite: " + darkPath);
            assertTrue(resolvedDark.location().getPath().startsWith("icon_dark/"));
        }
    }
}
