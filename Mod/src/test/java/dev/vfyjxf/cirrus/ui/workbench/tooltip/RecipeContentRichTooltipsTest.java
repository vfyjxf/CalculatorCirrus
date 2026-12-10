package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cloudlib.api.math.Rect;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeContentRichTooltipsTest {

    @Test
    void stackListRendersLiveContentIconRuleHeaderInteractiveGridAndNoCountClutter() {
        StackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        StackKey gold = OfflineContentTypes.item("minecraft:gold_ingot");
        StackKey copper = OfflineContentTypes.item("minecraft:copper_ingot");
        InputContent list = InputContent.fromStackList(List.of(iron.toStack(1L), gold.toStack(1L), copper.toStack(1L)), 1L, 0.25f);

        OreUiRichTooltip tip = RecipeContentRichTooltips.build(list, "INPUT", 1L, 1000L, null, null);
        assertNotNull(tip);
        assertEquals(list, tip.iconContent(), "Tooltip header must render the live RecipeContent itself");
        assertTrue(tip.hasInteractiveGrid(), "Multi-candidate StackList must embed a Shift-pinnable interactive ItemGrid");
        assertTrue(tip.hasInteractiveContent());

        OreUiRichTooltip.Block.ItemGrid grid = Objects.requireNonNull(tip.interactiveGrid());
        assertEquals(3, grid.items().size());
        assertNull(grid.heading(), "Grid heading must not show meaningless '(3)' count clutter");
        assertTrue(tip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.RuleHeader));
        assertTrue(
            tip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.Meter m && m.framed()),
            "Sub-100% chance must append an independent framed Meter extra block"
        );
        // Verify homogeneous StackList RuleHeader carries no meaningless count pill
        for (OreUiRichTooltip.Block block : tip.blocks()) {
            if (block instanceof OreUiRichTooltip.Block.RuleHeader rh) {
                assertNull(rh.pill(), "Homogeneous StackList RuleHeader must not show a meaningless item count pill");
            }
        }
    }

    @Test
    void differenceComponentMarksExcludedIndicesInInteractiveGrid() {
        StackKey oak = OfflineContentTypes.item("minecraft:oak_planks");
        StackKey birch = OfflineContentTypes.item("minecraft:birch_planks");
        StackKey crimson = OfflineContentTypes.item("minecraft:crimson_planks");
        InputContent base = InputContent.fromStackList(List.of(oak.toStack(1L), birch.toStack(1L), crimson.toStack(1L)), 1L);
        InputContent rejected = InputContent.fromStack(crimson.toStack(1L));
        InputContent diff = DifferenceComponent.from(base, rejected, 1L, 1.0f);

        OreUiRichTooltip tip = RecipeContentRichTooltips.build(diff, "INPUT", 1L, 0L, null, null);
        assertNotNull(tip);
        assertTrue(tip.hasInteractiveGrid());
        OreUiRichTooltip.Block.ItemGrid grid = Objects.requireNonNull(tip.interactiveGrid());
        assertEquals(3, grid.items().size());
        assertFalse(grid.isExcluded(0));
        assertFalse(grid.isExcluded(1));
        assertTrue(grid.isExcluded(2), "Rejected variant must be flagged in excludedIndices");

        OreUiRichTooltip subTip = Objects.requireNonNull(grid.interaction()).tooltipForItem(2, grid.items().get(2));
        assertNotNull(subTip);
        assertNotNull(subTip.badge());
    }

    @Test
    void compoundAndIntersectionBuildScrollableConstraintListWithSubTooltips() {
        List<InputContent> children = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            StackKey item = OfflineContentTypes.item("test:ingot_" + i);
            children.add(InputContent.fromStack(item.toStack(1L)));
        }
        InputContent compound = CompoundContent.fromContents(children, 1L, 1.0f);
        OreUiRichTooltip compoundTip = RecipeContentRichTooltips.build(compound, "INPUT", 1L, 0L, null, null);
        assertNotNull(compoundTip);
        assertTrue(compoundTip.hasInteractiveConstraintList(), "7-row CompoundContent must expose a scrollable ConstraintList");
        OreUiRichTooltip.Block.ConstraintList cl = Objects.requireNonNull(compoundTip.interactiveConstraintList());
        assertEquals(7, cl.rows().size());
        assertTrue(cl.isScrollable(), "ConstraintList exceeding maxVisible must auto-enable scrolling");
        assertNotNull(cl.rows().get(0).hoverTooltip(), "Sub-condition rows must carry inspectable hover sub-tooltips");

        // Intersection with 2 constraints
        InputContent inter = IntersectionContent.fromContents(List.of(children.get(0), children.get(1)), 1L, 1.0f);
        OreUiRichTooltip interTip = RecipeContentRichTooltips.build(inter, "INPUT", 1L, 0L, null, null);
        assertNotNull(interTip);
        assertTrue(interTip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.ConstraintList));
        assertTrue(interTip.hasInteractiveContent());
    }

    @Test
    void durabilityAndEnergyToolsExposeMeaningfulMetricsAndPinnableRuleSections() {
        StackKey hammer = OfflineContentTypes.item("tech:forge_hammer");
        InputContent dur = DurabilityContent.from(InputContent.fromStack(hammer.toStack(1L)), 4, 1L, 1.0f);
        OreUiRichTooltip durTip = RecipeContentRichTooltips.build(dur, "INPUT", 1L, 0L, null, null);
        assertNotNull(durTip);
        assertTrue(durTip.hasInteractiveContent(), "Durability tooltip must be Shift-pinnable");
        assertTrue(durTip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.RuleHeader));
        assertTrue(durTip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.Meter));
        assertHasShiftPinFooter(durTip);

        StackKey drill = OfflineContentTypes.item("tech:electric_drill");
        InputContent energy = EnergyToolContent.from(InputContent.fromStack(drill.toStack(1L)), 4_000L, 100_000L);
        OreUiRichTooltip energyTip = RecipeContentRichTooltips.build(energy, "INPUT", 1L, 0L, null, null);
        assertNotNull(energyTip);
        assertTrue(energyTip.hasInteractiveContent(), "EnergyTool tooltip must be Shift-pinnable");
        assertTrue(energyTip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.RuleHeader));
        assertTrue(energyTip.blocks().stream().anyMatch(b -> b instanceof OreUiRichTooltip.Block.Meter));
        assertHasShiftPinFooter(energyTip);
    }

    private static void assertHasShiftPinFooter(OreUiRichTooltip tip) {
        OreUiRichTooltip.Block.FooterHint footer = tip.blocks().stream()
                .filter(OreUiRichTooltip.Block.FooterHint.class::isInstance)
                .map(OreUiRichTooltip.Block.FooterHint.class::cast)
                .findFirst()
                .orElse(null);
        assertNotNull(footer, "Pinnable tooltip must expose a Shift-pin FooterHint block");
        assertTrue(
            footer.hint().getContents() instanceof TranslatableContents tc
                    && tc.getKey().contains("pin_"),
            "FooterHint must carry a Shift-pin prompt rather than being overwritten by a rule note"
        );
    }

    @Test
    void valueContentIsExcludedFromRecipeContentRichTooltips() {
        RecipeContent val = InputContent.fromEnergy(500L);
        assertNull(RecipeContentRichTooltips.build(val, "INPUT", 500L, 0L, null, null));
    }

    @Test
    void rendererMeasuresRuleHeaderAndScrollableConstraintListCleanly() {
        List<OreUiRichTooltip.ConstraintRow> rows = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            rows.add(
                OreUiRichTooltip.ConstraintRow.keyValue(
                    Component.literal("comp_" + i),
                    Component.literal("val_" + i),
                    true
                )
            );
        }
        OreUiRichTooltip tip = OreUiRichTooltip.builder("Enchanted Book")
                .ruleHeader(null, Component.literal("Exact Components"), Component.literal("EXACT"), OreUiRichTooltip.Tone.accent)
                .constraintList(null, rows, 5)
                .pinnable(true)
                .build();

        OreUiRichTooltipRenderer.Measured measured = OreUiRichTooltipRenderer.measure(tip, null);
        assertTrue(measured.width() >= OreUiRichTooltipRenderer.minWidth);
        assertTrue(measured.height() > 100);

        OreUiRichTooltipRenderer.ConstraintListGeometry geom = new OreUiRichTooltipRenderer.ConstraintListGeometry(
            new Rect(10, 40, 200, 108),
            new Rect(10, 40, 192, 108),
            new Rect(204, 40, 6, 108),
            5,
            8,
            OreUiRichTooltipRenderer.constraintRowPitch,
            3 * OreUiRichTooltipRenderer.constraintRowPitch
        );
        assertTrue(geom.isScrollable());
        assertEquals(0, geom.rowIndexAtPx(20, 42, 0f));
        assertEquals(3, geom.rowIndexAtPx(20, 42, 3f * OreUiRichTooltipRenderer.constraintRowPitch));
        assertTrue(geom.isOverScrollbar(206, 60));
    }

    @Test
    void longConstraintValueExpandsRowHeightInsteadOfTruncating() {
        OreUiRichTooltip.ConstraintRow shortRow = OreUiRichTooltip.ConstraintRow.keyValue(
            Component.literal("singularity_id"),
            Component.literal("gold"),
            true
        );
        OreUiRichTooltip.ConstraintRow longRow = OreUiRichTooltip.ConstraintRow.keyValue(
            Component.literal("singularity_id"),
            Component.literal("extendedcrafting:gold_singularity_with_long_namespace_value_that_must_wrap"),
            true
        );

        OreUiRichTooltip shortTip = OreUiRichTooltip.builder("Gold Singularity")
                .constraintList(null, List.of(shortRow), 5)
                .pinnable(true)
                .build();
        OreUiRichTooltip longTip = OreUiRichTooltip.builder("Gold Singularity")
                .constraintList(null, List.of(longRow), 5)
                .pinnable(true)
                .build();

        OreUiRichTooltipRenderer.Measured shortMeasured = OreUiRichTooltipRenderer.measure(shortTip, null);
        OreUiRichTooltipRenderer.Measured longMeasured = OreUiRichTooltipRenderer.measure(longTip, null);
        assertTrue(
            longMeasured.height() > shortMeasured.height(),
            "Long constraint value must wrap onto additional lines instead of truncating to 1 line"
        );
    }
}
