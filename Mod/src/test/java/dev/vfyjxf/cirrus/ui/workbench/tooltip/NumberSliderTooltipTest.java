package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.execution.cockpit.ExecutionControlDeckWidget;
import dev.vfyjxf.cirrus.ui.execution.cockpit.ExecutionSpeedPopoverWidget;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.SceneContext;
import dev.vfyjxf.cloudlib.api.ui.base.SceneHost;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NumberSliderTooltipTest {

    @Test
    void logarithmicSliderMapsEndpointsNudgesAndFormatsSpeedLabels() {
        double[] rate = {2.0d};
        OreUiRichTooltip.Block.NumberSlider block = new OreUiRichTooltip.Block.NumberSlider(
            Component.literal("Rate"),
            0.25d,
            60.0d,
            0.5d,
            true,
            Component.literal("ops/s"),
            List.of(
                new OreUiRichTooltip.SliderPreset(Component.literal("0.5x"), 1.0d),
                new OreUiRichTooltip.SliderPreset(Component.literal("1x"), 2.0d),
                new OreUiRichTooltip.SliderPreset(Component.literal("2x"), 5.0d),
                new OreUiRichTooltip.SliderPreset(Component.literal("4x"), 12.0d),
                new OreUiRichTooltip.SliderPreset(Component.literal("MAX"), 40.0d)
            ),
            OreUiRichTooltip.Tone.accent,
            new OreUiRichTooltip.NumberSliderInteraction() {
                @Override
                public double value() {
                    return rate[0];
                }

                @Override
                public void onValueChanged(double value) {
                    rate[0] = value;
                }
            }
        );

        assertEquals(0.0d, block.valueToFraction(0.25d), 1e-6d);
        assertEquals(1.0d, block.valueToFraction(60.0d), 1e-6d);
        assertEquals(0.25d, block.fractionToValue(0.0d), 1e-6d);
        assertEquals(60.0d, block.fractionToValue(1.0d), 1e-6d);
        assertTrue(block.valueToFraction(2.0d) > 0.3d && block.valueToFraction(2.0d) < 0.5d);

        assertEquals(2.5d, block.nudge(2.0d, 1), 1e-6d);
        assertEquals(1.75d, block.nudge(2.0d, -1), 1e-6d);
        assertEquals(13.0d, block.nudge(12.0d, 1), 1e-6d);

        assertEquals(0.25d, ExecutionControlDeckWidget.minSpeedRate, 1e-6d);
        assertEquals(40.0d, ExecutionControlDeckWidget.maxSpeedRate, 1e-6d);
        assertEquals(
            ExecutionControlDeckWidget.maxSpeedRate,
            ExecutionControlDeckWidget.speedRates[ExecutionControlDeckWidget.speedRates.length - 1],
            1e-6d,
            "MAX preset must equal maxSpeedRate"
        );
        assertEquals(0.0d, ExecutionSpeedPopoverWidget.rateToFraction(0.25d), 1e-6d);
        assertEquals(1.0d, ExecutionSpeedPopoverWidget.rateToFraction(40.0d), 1e-6d);
        assertEquals(0.25d, ExecutionSpeedPopoverWidget.fractionToRate(0.0d), 1e-6d);
        assertEquals(40.0d, ExecutionSpeedPopoverWidget.fractionToRate(1.0d), 1e-6d);
        assertEquals(2.5d, ExecutionSpeedPopoverWidget.nudgeRate(2.0d, 1), 1e-6d);
        assertEquals(1.75d, ExecutionSpeedPopoverWidget.nudgeRate(2.0d, -1), 1e-6d);

        assertEquals("0.5\u00d7", ExecutionControlDeckWidget.formatSpeedPillLabel(1.0d));
        assertEquals("MAX", ExecutionControlDeckWidget.formatSpeedPillLabel(40.0d));
        assertEquals("15/s", ExecutionControlDeckWidget.formatSpeedPillLabel(15.0d));
        assertEquals("3.5", ExecutionControlDeckWidget.formatSpeedPillLabel(3.5d));
        assertEquals("0.25 ops/s", ExecutionControlDeckWidget.formatOpsPerSecond(0.25d));
        assertEquals("12.0 ops/s", ExecutionControlDeckWidget.formatOpsPerSecond(12.0d));
    }

    @Test
    void shiftPinnedNumberSliderSupportsDragStepperPresetsWheelAndNumericInputEvenAfterReleasingShift() {
        double[] rate = {2.0d};
        OreUiRichTooltip.NumberSliderInteraction interaction = new OreUiRichTooltip.NumberSliderInteraction() {
            @Override
            public double value() {
                return rate[0];
            }

            @Override
            public void onValueChanged(double value) {
                rate[0] = value;
            }
        };
        OreUiRichTooltip tooltip = OreUiRichTooltip.builder("Execution Speed")
                .liveBadge(() -> Component.literal(ExecutionControlDeckWidget.formatOpsPerSecond(rate[0])), OreUiRichTooltip.Tone.accent)
                .numberSlider(
                    Component.literal("Rate (ops/s)"),
                    0.25d,
                    60.0d,
                    0.5d,
                    true,
                    Component.literal("ops/s"),
                    List.of(
                        new OreUiRichTooltip.SliderPreset(Component.literal("0.5\u00d7"), 1.0d),
                        new OreUiRichTooltip.SliderPreset(Component.literal("1\u00d7"), 2.0d),
                        new OreUiRichTooltip.SliderPreset(Component.literal("2\u00d7"), 5.0d),
                        new OreUiRichTooltip.SliderPreset(Component.literal("4\u00d7"), 12.0d),
                        new OreUiRichTooltip.SliderPreset(Component.literal("MAX"), 40.0d)
                    ),
                    OreUiRichTooltip.Tone.accent,
                    interaction
                )
                .footer("Hold [Shift]")
                .build();

        assertTrue(tooltip.hasInteractiveNumberSlider());
        assertTrue(tooltip.hasInteractiveContent());

        class AnchorWidget extends Widget implements OreUiTooltipProvider {
            AnchorWidget() {
                setInteractive(true);
                useStyle(UIStyles.positionAbsolute(), UIStyles.insetLeft(40), UIStyles.insetTop(40), UIStyles.sizeOf(60, 20));
            }

            @Override
            public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
                return tooltip;
            }
        }

        AtomicBoolean shiftHeld = new AtomicBoolean(false);
        OreUiRichTooltipOverlayWidget overlay = new OreUiRichTooltipOverlayWidget(
            () -> CirrusPalette.obsidianBlueprint,
            () -> false
        );
        overlay.setShiftHeldSupplier(shiftHeld::get);

        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(UIStyles.sizeOf(640, 400));
        root.addWidget(new AnchorWidget());
        root.addWidget(overlay);

        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(new SceneHost() {
            @Override
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 640;
            }

            @Override
            public int height() {
                return 400;
            }
        }));
        try {
            scene.setLayoutArea(640, 400);
            scene.stabilize();
            scene.layout();
            root.applyLayout();

            // 1. Hold Shift over anchor -> pins immediately and computes slider geometry
            shiftHeld.set(true);
            overlay.syncInteractivePinAt(60, 50, null);
            assertTrue(overlay.isInteractiveTooltipPinned());
            OreUiRichTooltipRenderer.NumberSliderGeometry geom = overlay.pinnedNumberSliderGeometry();
            assertNotNull(geom);

            // 2. Click '+' button -> nudges from 2.0 -> 2.5
            Rect inc = geom.incButtonRect();
            assertTrue(scene.mouseClicked(inc.x() + inc.width() / 2.0, inc.y() + inc.height() / 2.0, 0));
            assertTrue(scene.mouseReleased(inc.x() + inc.width() / 2.0, inc.y() + inc.height() / 2.0, 0));
            assertEquals(2.5d, rate[0], 1e-6d);

            // 3. Click '4×' preset pill (index 3) -> jumps to 12.0
            Rect preset4x = geom.presetRects().get(3);
            assertTrue(scene.mouseClicked(preset4x.x() + preset4x.width() / 2.0, preset4x.y() + preset4x.height() / 2.0, 0));
            assertTrue(scene.mouseReleased(preset4x.x() + preset4x.width() / 2.0, preset4x.y() + preset4x.height() / 2.0, 0));
            assertEquals(12.0d, rate[0], 1e-6d);

            // 4. Drag slider track to far right -> updates to max (60.0)
            Rect track = geom.trackRect();
            assertTrue(scene.mouseClicked(track.x() + 6.0, track.y() + track.height() / 2.0, 0));
            assertTrue(scene.mouseDragged(track.right() - 2.0, track.y() + track.height() / 2.0, 0, 40.0, 0.0));
            assertTrue(scene.mouseReleased(track.right() - 2.0, track.y() + track.height() / 2.0, 0));
            assertEquals(60.0d, rate[0], 1e-6d);

            // 5. Scroll wheel down over slider -> nudges from 60.0 -> 59.0
            assertTrue(scene.mouseScrolled(track.x() + 10.0, track.y() + 6.0, 0.0, -1.0));
            assertEquals(59.0d, rate[0], 1e-6d);

            // 6. Click numeric input box -> stays pinned even when Shift is released!
            Rect inputBox = geom.inputRect();
            assertTrue(scene.mouseClicked(inputBox.x() + inputBox.width() / 2.0, inputBox.y() + inputBox.height() / 2.0, 0));
            assertTrue(scene.mouseReleased(inputBox.x() + inputBox.width() / 2.0, inputBox.y() + inputBox.height() / 2.0, 0));
            assertTrue(overlay.isPinnedNumberInputEditing());

            shiftHeld.set(false);
            overlay.syncInteractivePinAt(60, 50, null);
            assertTrue(overlay.isInteractiveTooltipPinned(), "tooltip must stay pinned while typing in numeric box after Shift is released");

            // Type "15.5" and press Enter -> applies 15.5 and closes cleanly since Shift is released
            assertTrue(scene.charTyped('1', 0));
            assertTrue(scene.charTyped('5', 0));
            assertTrue(scene.charTyped('.', 0));
            assertTrue(scene.charTyped('5', 0));
            assertEquals(15.5d, rate[0], 1e-6d);

            assertTrue(scene.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            assertEquals(15.5d, rate[0], 1e-6d);
            assertFalse(overlay.isPinnedNumberInputEditing());
            assertFalse(overlay.isInteractiveTooltipPinned(), "pressing Enter with Shift released should close pinned tooltip");
        } finally {
            scene.destroy();
        }
    }
}
