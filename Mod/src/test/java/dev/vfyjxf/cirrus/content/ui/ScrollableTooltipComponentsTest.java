package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.content.ui.tooltip.ScrollableConstraintListTooltipComponent;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScrollableTooltipComponentsTest {

    @Test
    void constraintListBecomesScrollableOnlyBeyondMaxVisibleRows() {
        List<ScrollableConstraintListTooltipComponent.Row> shortRows = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            shortRows.add(new ScrollableConstraintListTooltipComponent.Row(null, Component.literal("k" + i), Component.literal("v" + i), false));
        }
        var shortList = new ScrollableConstraintListTooltipComponent(shortRows);
        assertFalse(shortList.isScrollable());
        assertFalse(shortList.isInteractive());
        assertEquals(0, shortList.maxScrollOffset());

        List<ScrollableConstraintListTooltipComponent.Row> longRows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            longRows.add(new ScrollableConstraintListTooltipComponent.Row(null, Component.literal("k" + i), Component.literal("v" + i), true));
        }
        var longList = new ScrollableConstraintListTooltipComponent(longRows);
        assertTrue(longList.isScrollable());
        assertTrue(longList.isInteractive());
        assertEquals(4, longList.maxScrollOffset());

        assertTrue(longList.onScroll(5, 5, 0, -1));
        assertEquals(1, longList.scrollOffset());
        for (int i = 0; i < 10; i++) {
            longList.onScroll(5, 5, 0, -1);
        }
        assertEquals(4, longList.scrollOffset());
        assertTrue(longList.onScroll(5, 5, 0, 1));
        assertEquals(3, longList.scrollOffset());
    }

    @Test
    void allTenContentBadgeResourcesExist() {
        String[] names = {
                "badge_tag",
                "badge_multi",
                "badge_comp_filter",
                "badge_comp_strict",
                "badge_fluid",
                "badge_durability",
                "badge_energy",
                "badge_intersect",
                "badge_exclude",
                "badge_custom"
        };
        for (String name : names) {
            String path = "assets/calculator_cirrus/textures/cirrus/gui/content_badge/" + name + ".png";
            assertNotNull(
                CirrusTextures.class.getClassLoader().getResource(path),
                "Missing badge PNG resource: " + path
            );
        }
    }
}
