package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusScroll;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.widget.NumberInputWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchBoxWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusTextInputWidget;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.flow.DagLocatorRulerWidget;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetPath;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.effect.UIEffects;
import dev.vfyjxf.cloudlib.api.ui.scroll.ScrollState;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import dev.vfyjxf.cloudlib.ui.widget.TextFieldWidget;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetZero;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeFull;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

/**
 * Top-most shell overlay that queries hovered {@link OreUiTooltipProvider} widgets, draws styled
 * OreUI tooltips, and manages JEI-style {@code Shift}-pinned interactive tooltips for any tooltip
 * carrying an interactive {@link OreUiRichTooltip.Block.ItemGrid} or
 * {@link OreUiRichTooltip.Block.RecipeFlowRows}.
 */
public class OreUiRichTooltipOverlayWidget extends WidgetGroup<Widget> {

    /** Matches JEI's {@code INTERACTIVE_INGREDIENT_TOOLTIP_SCREEN_DIM} scrim alpha. */
    private static final int pinnedScreenDim = 0x40000000;

    private static final class SmoothStripScroll {
        float current;
        float target;
        float max;

        boolean scrollBy(float delta, float maxScroll, boolean instant) {
            this.max = Math.max(0f, maxScroll);
            float before = this.target;
            this.target = Math.max(0f, Math.min(this.max, this.target + delta));
            if (instant) {
                this.current = this.target;
            }
            return Math.abs(this.target - before) >= 0.01f;
        }

        void jumpTo(float value, float maxScroll) {
            this.max = Math.max(0f, maxScroll);
            this.target = Math.max(0f, Math.min(this.max, value));
            this.current = this.target;
        }

        float stepAndRead(boolean instant) {
            this.target = Math.max(0f, Math.min(this.max, this.target));
            if (instant || Math.abs(this.target - this.current) < 0.4f) {
                this.current = this.target;
            } else {
                this.current += (this.target - this.current) * 0.35f;
            }
            return this.current;
        }
    }

    private static final class PinnedSession {
        final OreUiRichTooltip tooltip;
        final OreUiRichTooltip.Block.@Nullable ItemGrid grid;
        final OreUiRichTooltip.@Nullable GridInteraction interaction;
        final OreUiRichTooltip.Block.@Nullable ConstraintList constraintList;
        final OreUiRichTooltip.Block.@Nullable RecipeFlowRows recipeFlow;
        final OreUiRichTooltip.@Nullable RecipeFlowInteraction recipeFlowInteraction;
        final OreUiRichTooltip.Block.@Nullable NumberSlider numberSlider;
        final OreUiRichTooltipRenderer.Placement lockedBox;
        OreUiRichTooltipRenderer.@Nullable GridGeometry lastGridGeometry;
        OreUiRichTooltipRenderer.@Nullable ConstraintListGeometry lastConstraintGeometry;
        OreUiRichTooltipRenderer.@Nullable RecipeFlowGeometry lastRecipeFlowGeometry;
        OreUiRichTooltipRenderer.@Nullable NumberSliderGeometry lastNumberSliderGeometry;
        final Map<Integer, SmoothStripScroll> inputStripScrolls = new HashMap<>();
        final Map<Integer, SmoothStripScroll> outputStripScrolls = new HashMap<>();
        boolean draggingScrollbar;
        boolean draggingConstraintScrollbar;
        boolean draggingHScrollbar;
        boolean draggingSlider;
        boolean editingNumber;
        boolean replaceDraftOnNextDigit;
        String numberDraft = "";
        boolean numberDraftInvalid;
        int draggingHScrollRow = -1;
        boolean draggingHScrollOutput;
        boolean suppressNextClick;
        int pressedSlotIndex = -1;
        int pressedButton = -1;

        PinnedSession(
            OreUiRichTooltip tooltip,
            OreUiRichTooltip.Block.@Nullable ItemGrid grid,
            OreUiRichTooltip.@Nullable GridInteraction interaction,
            OreUiRichTooltip.Block.@Nullable ConstraintList constraintList,
            OreUiRichTooltip.Block.@Nullable RecipeFlowRows recipeFlow,
            OreUiRichTooltip.@Nullable RecipeFlowInteraction recipeFlowInteraction,
            OreUiRichTooltip.Block.@Nullable NumberSlider numberSlider,
            OreUiRichTooltipRenderer.Placement lockedBox
        ) {
            this.tooltip = tooltip;
            this.grid = grid;
            this.interaction = interaction;
            this.constraintList = constraintList;
            this.recipeFlow = recipeFlow;
            this.recipeFlowInteraction = recipeFlowInteraction;
            this.numberSlider = numberSlider;
            this.lockedBox = lockedBox;
        }

        Map<Integer, SmoothStripScroll> stripMap(boolean output) {
            return output ? outputStripScrolls : inputStripScrolls;
        }

        Map<Integer, Float> snapshotStripScrolls(boolean output, boolean step, boolean instant) {
            Map<Integer, SmoothStripScroll> src = stripMap(output);
            if (src.isEmpty()) {
                return Map.of();
            }
            Map<Integer, Float> out = new HashMap<>(src.size() * 2);
            for (Map.Entry<Integer, SmoothStripScroll> e : src.entrySet()) {
                float val = step ? e.getValue().stepAndRead(instant) : e.getValue().current;
                if (val > 0.01f) {
                    out.put(e.getKey(), val);
                }
            }
            return out;
        }
    }

    private final Supplier<CirrusPalette> paletteSupplier;
    private final BooleanSupplier suppressedSupplier;
    private BooleanSupplier shiftHeldSupplier = OreUiRichTooltipOverlayWidget::defaultShiftHeld;
    private @Nullable OreUiRichTooltip pinnedTooltip;
    private int pinnedAnchorX;
    private int pinnedAnchorY;
    private @Nullable OreUiRichTooltip lastRendered;
    private OreUiRichTooltipRenderer.@Nullable Placement lastPlacement;
    private @Nullable String lastTooltipTitle;
    private long tooltipShownAtMs;
    private float lastRenderedSlideY;
    private int lastPointerX;
    private int lastPointerY;
    private boolean hasPointerPosition;
    private @Nullable PinnedSession pinnedSession;
    private boolean suppressPinUntilShiftReleased;
    private final OreUiMotion.SmoothValue smoothAnchorX = new OreUiMotion.SmoothValue();
    private final OreUiMotion.SmoothValue smoothAnchorY = new OreUiMotion.SmoothValue();
    private final ScrollState pinnedScrollState;
    private final WidgetGroup<Widget> pinnedScrollHost;
    private @Nullable Rect lastPinnedHostRect;
    private final ScrollState pinnedConstraintScrollState;
    private final WidgetGroup<Widget> pinnedConstraintScrollHost;
    private @Nullable Rect lastPinnedConstraintHostRect;

    public OreUiRichTooltipOverlayWidget(WorkbenchShellContext shellContext) {
        this(
            Objects.requireNonNull(shellContext, "shellContext")::palette,
            shellContext::commandPaletteOpen
        );
    }

    public OreUiRichTooltipOverlayWidget(
        Supplier<CirrusPalette> paletteSupplier,
        BooleanSupplier suppressedSupplier
    ) {
        this.paletteSupplier = Objects.requireNonNull(paletteSupplier, "paletteSupplier");
        this.suppressedSupplier = Objects.requireNonNull(suppressedSupplier, "suppressedSupplier");
        addStyleClass("workbench-tooltip-overlay");
        useStyle(sizeFull(), positionAbsolute(), insetZero());
        setInteractive(false);
        setFocusable(false);
        setTickable(true);
        this.pinnedScrollState = CirrusScroll.longVerticalState(OreUiRichTooltipRenderer.gridCellSize)
                .smooth(!OreUiMotion.reducedMotion())
                .smoothSpeed(0.35f)
                .autoContentSize(false)
                .showScrollbar(false)
                .draggable(false)
                .enabled(false);
        this.pinnedScrollHost = new WidgetGroup<>();
        this.pinnedScrollHost.useStyle(positionAbsolute());
        this.pinnedScrollHost.useEffect(UIEffects.scrollable(this.pinnedScrollState));
        this.pinnedScrollHost.setInteractive(false);
        this.pinnedScrollHost.setVisible(false);
        addWidget(this.pinnedScrollHost);

        this.pinnedConstraintScrollState = CirrusScroll.longVerticalState(OreUiRichTooltipRenderer.constraintRowPitch)
                .smooth(!OreUiMotion.reducedMotion())
                .smoothSpeed(0.35f)
                .autoContentSize(false)
                .showScrollbar(false)
                .draggable(false)
                .enabled(false);
        this.pinnedConstraintScrollHost = new WidgetGroup<>();
        this.pinnedConstraintScrollHost.useStyle(positionAbsolute());
        this.pinnedConstraintScrollHost.useEffect(UIEffects.scrollable(this.pinnedConstraintScrollState));
        this.pinnedConstraintScrollHost.setInteractive(false);
        this.pinnedConstraintScrollHost.setVisible(false);
        addWidget(this.pinnedConstraintScrollHost);

        onTick(this::tickPinnedState);
        onUnmount(this::unpinInteractiveTooltip);
        onMouseClicked((input, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            session.pressedSlotIndex = -1;
            session.pressedButton = -1;
            if (input.isLeftClick() || input.isRightClick()) {
                if (input.isLeftClick() && session.numberSlider != null && session.lastNumberSliderGeometry != null) {
                    OreUiRichTooltipRenderer.NumberSliderGeometry sGeom = session.lastNumberSliderGeometry;
                    OreUiRichTooltip.NumberSliderInteraction sliderInt = session.numberSlider.interaction();
                    if (sliderInt != null) {
                        if (sGeom.trackRect().contains(local.x(), local.y())) {
                            commitNumberDraft(session, false);
                            session.draggingSlider = true;
                            session.suppressNextClick = true;
                            double nextVal = sGeom.valueForPointerX(local.x());
                            sliderInt.onValueChanged(nextVal);
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        if (sGeom.decButtonRect().contains(local.x(), local.y())) {
                            commitNumberDraft(session, false);
                            double nextVal = session.numberSlider.nudge(sliderInt.value(), -1);
                            sliderInt.onValueChanged(nextVal);
                            CirrusUiSound.playClickSound();
                            session.suppressNextClick = true;
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        if (sGeom.incButtonRect().contains(local.x(), local.y())) {
                            commitNumberDraft(session, false);
                            double nextVal = session.numberSlider.nudge(sliderInt.value(), 1);
                            sliderInt.onValueChanged(nextVal);
                            CirrusUiSound.playClickSound();
                            session.suppressNextClick = true;
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        if (sGeom.inputRect().contains(local.x(), local.y())) {
                            beginNumberEdit(session, sliderInt);
                            CirrusUiSound.playClickSound();
                            session.suppressNextClick = true;
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        int presetIdx = sGeom.presetIndexAt(local.x(), local.y());
                        if (presetIdx >= 0 && presetIdx < session.numberSlider.presets().size()) {
                            commitNumberDraft(session, false);
                            sliderInt.onValueChanged(session.numberSlider.presets().get(presetIdx).value());
                            CirrusUiSound.playClickSound();
                            session.suppressNextClick = true;
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                        if (session.editingNumber && session.lockedBox.contains(local.x(), local.y())) {
                            commitNumberDraft(session, true);
                            session.suppressNextClick = true;
                            ctx.consume();
                            return EventDispatch.consumed;
                        }
                    }
                }
                if (input.isLeftClick() && session.constraintList != null) {
                    OreUiRichTooltipRenderer.ConstraintListGeometry cGeom = session.lastConstraintGeometry;
                    if (cGeom != null && cGeom.isOverScrollbar(local.x(), local.y())) {
                        session.draggingConstraintScrollbar = true;
                        session.suppressNextClick = true;
                        pinnedConstraintScrollState.jumpTo(0f, cGeom.scrollPxForPointerY(local.y()));
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
                if (session.grid != null) {
                    OreUiRichTooltipRenderer.GridGeometry geom = session.lastGridGeometry;
                    if (geom != null) {
                        if (input.isLeftClick() && geom.isOverScrollbar(local.x(), local.y())) {
                            session.draggingScrollbar = true;
                            session.suppressNextClick = true;
                            pinnedScrollState.jumpTo(0f, geom.scrollPxForPointerY(local.y()));
                        } else {
                            int idx = geom.itemIndexAtPx(local.x(), local.y(), pinnedScrollState.scrollY());
                            if (idx >= 0) {
                                session.pressedSlotIndex = idx;
                                session.pressedButton = input.isRightClick() ? 1 : 0;
                            }
                        }
                    }
                } else if (input.isLeftClick() && session.recipeFlow != null) {
                    OreUiRichTooltipRenderer.RecipeFlowGeometry flowGeom = session.lastRecipeFlowGeometry;
                    if (flowGeom != null) {
                        if (flowGeom.isOverVerticalScrollbar(local.x(), local.y())) {
                            session.draggingScrollbar = true;
                            session.suppressNextClick = true;
                            pinnedScrollState.jumpTo(0f, flowGeom.scrollYPxForPointerY(local.y()));
                        } else {
                            OreUiRichTooltipRenderer.RecipeStripGeometry hBar = flowGeom.horizontalScrollbarAt(local.x(), local.y());
                            if (hBar != null) {
                                session.draggingHScrollbar = true;
                                session.draggingHScrollRow = hBar.rowIndex();
                                session.draggingHScrollOutput = hBar.output();
                                session.suppressNextClick = true;
                                session.stripMap(hBar.output())
                                        .computeIfAbsent(hBar.rowIndex(), ignored -> new SmoothStripScroll())
                                        .jumpTo(hBar.scrollPxForPointerX(local.x()), hBar.maxScrollPx());
                            }
                        }
                    }
                }
            }
            ctx.consume();
            return EventDispatch.consumed;
        });
        onMouseDragged((input, deltaX, deltaY, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            if (session.draggingSlider && session.numberSlider != null && session.lastNumberSliderGeometry != null) {
                OreUiRichTooltip.NumberSliderInteraction sliderInt = session.numberSlider.interaction();
                if (sliderInt != null) {
                    sliderInt.onValueChanged(session.lastNumberSliderGeometry.valueForPointerX(local.x()));
                }
            } else if (session.draggingConstraintScrollbar && session.lastConstraintGeometry != null) {
                pinnedConstraintScrollState.jumpTo(0f, session.lastConstraintGeometry.scrollPxForPointerY(local.y()));
            } else if (session.draggingScrollbar) {
                if (session.lastGridGeometry != null) {
                    pinnedScrollState.jumpTo(0f, session.lastGridGeometry.scrollPxForPointerY(local.y()));
                } else if (session.lastRecipeFlowGeometry != null) {
                    pinnedScrollState.jumpTo(0f, session.lastRecipeFlowGeometry.scrollYPxForPointerY(local.y()));
                }
            } else if (session.draggingHScrollbar && session.lastRecipeFlowGeometry != null) {
                for (OreUiRichTooltipRenderer.RecipeStripGeometry strip : session.lastRecipeFlowGeometry.visibleStrips()) {
                    if (strip.rowIndex() == session.draggingHScrollRow && strip.output() == session.draggingHScrollOutput) {
                        session.stripMap(strip.output())
                                .computeIfAbsent(strip.rowIndex(), ignored -> new SmoothStripScroll())
                                .jumpTo(strip.scrollPxForPointerX(local.x()), strip.maxScrollPx());
                        break;
                    }
                }
            }
            ctx.consume();
            return EventDispatch.consumed;
        });
        onMouseReleased((input, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null) {
                return EventDispatch.pass;
            }
            boolean wasDraggingSlider = session.draggingSlider;
            session.draggingScrollbar = false;
            session.draggingConstraintScrollbar = false;
            session.draggingHScrollbar = false;
            session.draggingSlider = false;
            session.draggingHScrollRow = -1;
            if (wasDraggingSlider && !shiftHeldSupplier.getAsBoolean() && !session.editingNumber) {
                unpinInteractiveTooltip();
            }
            ctx.consume();
            return EventDispatch.consumed;
        });
        onMouseClick((input, clickCount, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null) {
                return EventDispatch.pass;
            }
            if (session.suppressNextClick) {
                session.suppressNextClick = false;
                session.pressedSlotIndex = -1;
                session.pressedButton = -1;
                ctx.consume();
                return EventDispatch.consumed;
            }
            int pressedIdx = session.pressedSlotIndex;
            int pressedBtn = session.pressedButton;
            session.pressedSlotIndex = -1;
            session.pressedButton = -1;
            if (input.isLeftClick() || input.isRightClick()) {
                int clickBtn = input.isRightClick() ? 1 : 0;
                FloatPos local = input.mouseRelative(this);
                if (session.grid != null && session.interaction != null) {
                    OreUiRichTooltipRenderer.GridGeometry geom = session.lastGridGeometry;
                    int idx = geom != null ? geom.itemIndexAtPx(local.x(), local.y(), pinnedScrollState.scrollY()) : -1;
                    if (idx >= 0
                            && idx < session.grid.items().size()
                            && (pressedIdx < 0 || (pressedIdx == idx && (pressedBtn < 0 || pressedBtn == clickBtn)))) {
                        ContentStack<?, ?> picked = session.grid.items().get(idx);
                        OreUiRichTooltip.GridInteraction interaction = session.interaction;
                        CirrusUiSound.playClickSound();
                        dismissInteractiveTooltip();
                        interaction.onItemClick(idx, picked, clickBtn);
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
                boolean overScrollbar = (session.lastGridGeometry != null
                        && session.lastGridGeometry.isOverScrollbar(local.x(), local.y()))
                        || (session.lastConstraintGeometry != null
                                && session.lastConstraintGeometry.isOverScrollbar(local.x(), local.y()))
                        || (session.lastRecipeFlowGeometry != null
                                && (session.lastRecipeFlowGeometry.isOverVerticalScrollbar(local.x(), local.y())
                                        || session.lastRecipeFlowGeometry.horizontalScrollbarAt(local.x(), local.y()) != null));
                if (!overScrollbar && !session.lockedBox.contains(local.x(), local.y())) {
                    if (session.editingNumber) {
                        commitNumberDraft(session, true);
                    }
                    dismissInteractiveTooltip();
                }
            }
            ctx.consume();
            return EventDispatch.consumed;
        });
        onMouseScrolled((mx, my, scrollX, scrollY, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null) {
                return EventDispatch.pass;
            }
            FloatPos local = sceneToLocal(mx, my);
            if (session.numberSlider != null && session.lockedBox.contains(local.x(), local.y()) && scrollY != 0.0) {
                OreUiRichTooltip.NumberSliderInteraction sliderInt = session.numberSlider.interaction();
                if (sliderInt != null) {
                    double nextVal = session.numberSlider.nudge(sliderInt.value(), scrollY > 0.0 ? 1 : -1);
                    sliderInt.onValueChanged(nextVal);
                    if (session.editingNumber) {
                        session.numberDraft = sliderInt.formatEditable(nextVal);
                        session.numberDraftInvalid = false;
                        session.replaceDraftOnNextDigit = false;
                    }
                    ctx.consume();
                    return EventDispatch.consumed;
                }
            }
            scrollPinnedAt(local.x(), local.y(), scrollX, scrollY);
            ctx.consume();
            return EventDispatch.consumed;
        });
        onKeyPressed((input, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null || session.numberSlider == null) {
                return EventDispatch.pass;
            }
            OreUiRichTooltip.NumberSliderInteraction sliderInt = session.numberSlider.interaction();
            if (sliderInt == null) {
                return EventDispatch.pass;
            }
            int key = input.key().getValue();
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                cancelNumberEdit(session);
                dismissInteractiveTooltip();
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                if (session.editingNumber) {
                    commitNumberDraft(session, true);
                    CirrusUiSound.playClickSound();
                    if (!shiftHeldSupplier.getAsBoolean()) {
                        unpinInteractiveTooltip();
                    }
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (!session.editingNumber) {
                return EventDispatch.pass;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                session.replaceDraftOnNextDigit = false;
                if (input.isCtrlDown()) {
                    session.numberDraft = "";
                } else if (!session.numberDraft.isEmpty()) {
                    session.numberDraft = session.numberDraft.substring(0, session.numberDraft.length() - 1);
                }
                validateAndPreviewNumberDraft(session, sliderInt);
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_RIGHT) {
                double nextVal = session.numberSlider.nudge(sliderInt.value(), 1);
                sliderInt.onValueChanged(nextVal);
                session.numberDraft = sliderInt.formatEditable(nextVal);
                session.numberDraftInvalid = false;
                session.replaceDraftOnNextDigit = false;
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_LEFT) {
                double nextVal = session.numberSlider.nudge(sliderInt.value(), -1);
                sliderInt.onValueChanged(nextVal);
                session.numberDraft = sliderInt.formatEditable(nextVal);
                session.numberDraftInvalid = false;
                session.replaceDraftOnNextDigit = false;
                ctx.consume();
                return EventDispatch.consumed;
            }
            // Allow typing digits / decimal even while Shift is still held down.
            if (input.isShiftDown()) {
                char mapped = mapNumericKey(key);
                if (mapped != 0) {
                    appendNumberChar(session, sliderInt, mapped);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
            }
            // Consume other non-modifier keys while editing so Minecraft (E) / JEI (R/U/A) don't intercept them.
            if (!input.isCtrlDown() && !input.isAltDown()) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
        onCharTyped((codePoint, modifiers, ctx) -> {
            PinnedSession session = pinnedSession;
            if (session == null || !session.editingNumber || session.numberSlider == null) {
                return EventDispatch.pass;
            }
            OreUiRichTooltip.NumberSliderInteraction sliderInt = session.numberSlider.interaction();
            if (sliderInt == null) {
                return EventDispatch.pass;
            }
            if ((codePoint >= '0' && codePoint <= '9') || codePoint == '.') {
                appendNumberChar(session, sliderInt, (char) codePoint);
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    private void beginNumberEdit(PinnedSession session, OreUiRichTooltip.NumberSliderInteraction interaction) {
        session.editingNumber = true;
        session.replaceDraftOnNextDigit = true;
        session.numberDraft = interaction.formatEditable(interaction.value());
        session.numberDraftInvalid = false;
        setFocusable(true);
        if (lifecycle().mounted()) {
            scene().requestFocus(this);
        }
    }

    private void commitNumberDraft(PinnedSession session, boolean applyDraft) {
        if (!session.editingNumber) {
            return;
        }
        OreUiRichTooltip.Block.NumberSlider slider = session.numberSlider;
        OreUiRichTooltip.NumberSliderInteraction interaction = slider == null ? null : slider.interaction();
        if (applyDraft && slider != null && interaction != null) {
            Double parsed = tryParseDraft(session.numberDraft);
            if (parsed != null) {
                interaction.onValueChanged(slider.clamp(parsed));
            }
        }
        cancelNumberEdit(session);
    }

    private void cancelNumberEdit(PinnedSession session) {
        session.editingNumber = false;
        session.replaceDraftOnNextDigit = false;
        session.numberDraft = "";
        session.numberDraftInvalid = false;
        if (lifecycle().mounted() && focused()) {
            scene().requestUnfocus(this);
        }
        setFocusable(false);
    }

    private static void appendNumberChar(
        PinnedSession session,
        OreUiRichTooltip.NumberSliderInteraction interaction,
        char ch
    ) {
        if (session.replaceDraftOnNextDigit) {
            session.numberDraft = ch == '.' ? "0." : String.valueOf(ch);
            session.replaceDraftOnNextDigit = false;
        } else {
            if (ch == '.' && session.numberDraft.indexOf('.') >= 0) {
                return;
            }
            if (session.numberDraft.length() >= 8) {
                return;
            }
            session.numberDraft = session.numberDraft + ch;
        }
        validateAndPreviewNumberDraft(session, interaction);
    }

    private static void validateAndPreviewNumberDraft(
        PinnedSession session,
        OreUiRichTooltip.NumberSliderInteraction interaction
    ) {
        OreUiRichTooltip.Block.NumberSlider slider = session.numberSlider;
        if (slider == null) {
            return;
        }
        Double parsed = tryParseDraft(session.numberDraft);
        if (parsed == null) {
            session.numberDraftInvalid = !session.numberDraft.isEmpty();
            return;
        }
        boolean inRange = parsed >= slider.min() - 1e-6d && parsed <= slider.max() + 1e-6d;
        session.numberDraftInvalid = !inRange;
        if (inRange) {
            interaction.onValueChanged(slider.clamp(parsed));
        }
    }

    private static @Nullable Double tryParseDraft(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || ".".equals(trimmed)) {
            return null;
        }
        try {
            double v = Double.parseDouble(trimmed);
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static char mapNumericKey(int key) {
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
            return (char) ('0' + (key - GLFW.GLFW_KEY_0));
        }
        if (key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9) {
            return (char) ('0' + (key - GLFW.GLFW_KEY_KP_0));
        }
        if (key == GLFW.GLFW_KEY_PERIOD || key == GLFW.GLFW_KEY_KP_DECIMAL) {
            return '.';
        }
        return 0;
    }

    public boolean isPinnedNumberInputEditing() {
        return pinnedSession != null && pinnedSession.editingNumber;
    }

    public OreUiRichTooltipRenderer.@Nullable NumberSliderGeometry pinnedNumberSliderGeometry() {
        return pinnedSession == null ? null : pinnedSession.lastNumberSliderGeometry;
    }

    public void pinTooltip(@Nullable OreUiRichTooltip tooltip, int anchorX, int anchorY) {
        this.pinnedTooltip = tooltip;
        this.pinnedAnchorX = anchorX;
        this.pinnedAnchorY = anchorY;
    }

    public void clearPinnedTooltip() {
        this.pinnedTooltip = null;
    }

    public @Nullable OreUiRichTooltip lastRendered() {
        return lastRendered;
    }

    public OreUiRichTooltipRenderer.@Nullable Placement lastPlacement() {
        return lastPlacement;
    }

    public boolean isInteractiveTooltipPinned() {
        return pinnedSession != null;
    }

    public OreUiRichTooltipRenderer.@Nullable Placement pinnedInteractivePlacement() {
        PinnedSession session = pinnedSession;
        return session == null ? null : session.lockedBox;
    }

    public int pinnedInteractiveScrollRow() {
        PinnedSession session = pinnedSession;
        if (session == null) {
            return 0;
        }
        int cellSize = session.lastGridGeometry != null
                ? Math.max(1, session.lastGridGeometry.cellSize())
                : OreUiRichTooltipRenderer.gridCellSize;
        return Math.round(pinnedScrollState.targetScrollY() / cellSize);
    }

    public void stopScrollbarDrag() {
        PinnedSession session = pinnedSession;
        if (session != null) {
            session.draggingScrollbar = false;
            session.draggingConstraintScrollbar = false;
            session.draggingHScrollbar = false;
            session.draggingHScrollRow = -1;
        }
    }

    public float pinnedConstraintScrollY() {
        PinnedSession session = pinnedSession;
        if (session == null || session.constraintList == null) {
            return 0f;
        }
        return pinnedConstraintScrollState.targetScrollY();
    }

    public float pinnedRecipeFlowScrollY() {
        PinnedSession session = pinnedSession;
        if (session == null || session.recipeFlow == null) {
            return 0f;
        }
        return pinnedScrollState.targetScrollY();
    }

    public float pinnedRecipeFlowRowScrollX(int rowIndex, boolean output) {
        PinnedSession session = pinnedSession;
        if (session == null || session.recipeFlow == null) {
            return 0f;
        }
        SmoothStripScroll strip = session.stripMap(output).get(rowIndex);
        return strip == null ? 0f : strip.target;
    }

    public OreUiRichTooltipRenderer.@Nullable RecipeFlowGeometry pinnedRecipeFlowGeometry() {
        PinnedSession session = pinnedSession;
        return session == null ? null : session.lastRecipeFlowGeometry;
    }

    /** Test &amp; event seam for scrolling the active pinned tooltip at an overlay-local coordinate. */
    public boolean scrollPinnedAt(double localX, double localY, double scrollX, double scrollY) {
        PinnedSession session = pinnedSession;
        if (session == null) {
            return false;
        }
        double delta = Math.abs(scrollX) > Math.abs(scrollY) ? scrollX : scrollY;
        // Automatic scroll target detection: route to whichever scrollable block the cursor hovers over first
        OreUiRichTooltipRenderer.ConstraintListGeometry cGeom = session.lastConstraintGeometry;
        if (cGeom != null && cGeom.isScrollable() && cGeom.frameRect().contains(localX, localY)) {
            if (scrollPinnedConstraintList(session, delta)) {
                return true;
            }
        }
        OreUiRichTooltipRenderer.GridGeometry gGeom = session.lastGridGeometry;
        if (gGeom != null && gGeom.maxScrollPx() > 0 && gGeom.frameRect().contains(localX, localY)) {
            if (scrollPinnedGrid(session, delta)) {
                return true;
            }
        }
        if (session.recipeFlow != null) {
            if (scrollPinnedRecipeFlow(session, localX, localY, delta)) {
                return true;
            }
        }
        // Fallback when pointer is over header/padding of pinned tooltip
        if (session.grid != null && scrollPinnedGrid(session, delta)) {
            return true;
        }
        if (session.constraintList != null && scrollPinnedConstraintList(session, delta)) {
            return true;
        }
        return false;
    }

    /**
     * Dismisses any active {@code Shift}-pinned interactive tooltip and suppresses re-pinning until
     * {@code Shift} is released.
     */
    public boolean dismissInteractiveTooltip() {
        if (pinnedSession == null) {
            return false;
        }
        unpinInteractiveTooltip();
        suppressPinUntilShiftReleased = shiftHeldSupplier.getAsBoolean();
        return true;
    }

    /** Test seam for controlling {@code Shift} state without GLFW window focus. */
    public void setShiftHeldSupplier(BooleanSupplier supplier) {
        this.shiftHeldSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    /** Test seam for scrolling the active pinned grid, constraint list, or recipe flow directly. */
    public boolean scrollPinnedInteractiveGrid(double scrollDelta) {
        PinnedSession session = pinnedSession;
        if (session == null) {
            return false;
        }
        if (session.grid != null && scrollPinnedGrid(session, scrollDelta)) {
            return true;
        }
        if (session.constraintList != null && scrollPinnedConstraintList(session, scrollDelta)) {
            return true;
        }
        if (session.recipeFlow != null) {
            return scrollPinnedRecipeFlowVertical(session, scrollDelta);
        }
        return false;
    }

    /** Test seam for syncing pinned state at a specific overlay-local cursor coordinate. */
    public void syncInteractivePinAt(int mouseX, int mouseY, @Nullable Font font) {
        this.lastPointerX = mouseX;
        this.lastPointerY = mouseY;
        this.hasPointerPosition = true;
        syncPinnedState(mouseX, mouseY, font, true);
    }

    private boolean scrollPinnedConstraintList(PinnedSession session, double delta) {
        OreUiRichTooltipRenderer.ConstraintListGeometry geom = session.lastConstraintGeometry;
        if (delta == 0.0 || geom == null || !geom.isScrollable()) {
            return false;
        }
        syncPinnedConstraintScrollHost(geom);
        float before = pinnedConstraintScrollState.targetScrollY();
        float next = Math.max(
            0f,
            Math.min(geom.maxScrollPx(), before + (float) (-delta * pinnedConstraintScrollState.scrollSpeed()))
        );
        pinnedConstraintScrollState.scrollY(next);
        return Math.abs(pinnedConstraintScrollState.targetScrollY() - before) >= 0.01f;
    }

    private void syncPinnedConstraintScrollHost(OreUiRichTooltipRenderer.ConstraintListGeometry geom) {
        Rect vp = geom.viewportRect();
        int contentW = Math.max(1, vp.width());
        int contentH = Math.max(vp.height(), geom.totalRows() * geom.rowPitch());
        boolean scrollable = geom.isScrollable();
        pinnedConstraintScrollState.smooth(!OreUiMotion.reducedMotion());
        pinnedConstraintScrollState.scrollSpeed(Math.max(1, geom.rowPitch()));
        pinnedConstraintScrollState.enabled(scrollable);
        pinnedConstraintScrollHost.setVisible(scrollable);
        pinnedConstraintScrollHost.setInteractive(false);
        Rect hostRect = new Rect(vp.x(), vp.y(), contentW, Math.max(1, vp.height()));
        if (!hostRect.equals(lastPinnedConstraintHostRect)) {
            lastPinnedConstraintHostRect = hostRect;
            pinnedConstraintScrollHost.useStyle(
                positionAbsolute(),
                insetLeft(hostRect.x()),
                insetTop(hostRect.y()),
                sizeOf(hostRect.width(), hostRect.height())
            );
        }
        pinnedConstraintScrollState.contentSize(contentW, contentH);
    }

    private boolean scrollPinnedGrid(PinnedSession session, double delta) {
        OreUiRichTooltipRenderer.GridGeometry geom = session.lastGridGeometry;
        if (delta == 0.0 || geom == null || geom.maxScrollPx() <= 0) {
            return false;
        }
        syncPinnedScrollHost(geom);
        float before = pinnedScrollState.targetScrollY();
        float next = Math.max(0f, Math.min(geom.maxScrollPx(), before + (float) (-delta * pinnedScrollState.scrollSpeed())));
        pinnedScrollState.scrollY(next);
        return Math.abs(pinnedScrollState.targetScrollY() - before) >= 0.01f;
    }

    private boolean scrollPinnedRecipeFlow(PinnedSession session, double localX, double localY, double delta) {
        OreUiRichTooltipRenderer.RecipeFlowGeometry geom = session.lastRecipeFlowGeometry;
        if (delta == 0.0 || geom == null) {
            return false;
        }
        OreUiRichTooltipRenderer.RecipeStripGeometry strip = geom.scrollableStripAt(localX, localY);
        if (strip != null) {
            float stepPx = (float) (-delta * OreUiRichTooltipRenderer.recipeSlotPitch * 2.0);
            boolean moved = session.stripMap(strip.output())
                    .computeIfAbsent(strip.rowIndex(), ignored -> new SmoothStripScroll())
                    .scrollBy(stepPx, strip.maxScrollPx(), OreUiMotion.reducedMotion());
            if (moved) {
                return true;
            }
        }
        return scrollPinnedRecipeFlowVertical(session, delta);
    }

    private boolean scrollPinnedRecipeFlowVertical(PinnedSession session, double delta) {
        OreUiRichTooltipRenderer.RecipeFlowGeometry geom = session.lastRecipeFlowGeometry;
        if (delta == 0.0 || geom == null || geom.maxScrollYPx() <= 0) {
            return false;
        }
        syncPinnedRecipeFlowScrollHost(geom);
        float before = pinnedScrollState.targetScrollY();
        float next = Math.max(0f, Math.min(geom.maxScrollYPx(), before + (float) (-delta * pinnedScrollState.scrollSpeed())));
        pinnedScrollState.scrollY(next);
        return Math.abs(pinnedScrollState.targetScrollY() - before) >= 0.01f;
    }

    private void syncPinnedRecipeFlowScrollHost(OreUiRichTooltipRenderer.RecipeFlowGeometry geom) {
        Rect vp = geom.viewportRect();
        int contentW = Math.max(1, vp.width());
        int contentH = Math.max(vp.height(), geom.totalRows() * geom.rowHeight());
        boolean scrollable = geom.maxScrollYPx() > 0;
        pinnedScrollState.smooth(!OreUiMotion.reducedMotion());
        pinnedScrollState.scrollSpeed(Math.max(1, geom.rowHeight()));
        pinnedScrollState.enabled(scrollable);
        pinnedScrollHost.setVisible(scrollable);
        // Keep pinnedScrollHost non-interactive for RecipeFlowRows so its vertical-only ScrollEffect
        // drives smooth animation without hijacking wheel events meant for horizontally scrollable strips.
        pinnedScrollHost.setInteractive(false);
        Rect hostRect = new Rect(vp.x(), vp.y(), contentW, Math.max(1, vp.height()));
        if (!hostRect.equals(lastPinnedHostRect)) {
            lastPinnedHostRect = hostRect;
            pinnedScrollHost.useStyle(
                positionAbsolute(),
                insetLeft(hostRect.x()),
                insetTop(hostRect.y()),
                sizeOf(hostRect.width(), hostRect.height())
            );
        }
        pinnedScrollState.contentSize(contentW, contentH);
    }

    private void syncPinnedScrollHost(OreUiRichTooltipRenderer.GridGeometry geom) {
        Rect gridRect = geom.gridRect();
        int contentW = Math.max(1, gridRect.width());
        int contentH = Math.max(gridRect.height(), geom.totalRows() * geom.cellSize());
        boolean scrollable = geom.maxScrollPx() > 0;
        pinnedScrollState.smooth(!OreUiMotion.reducedMotion());
        pinnedScrollState.scrollSpeed(Math.max(1, geom.cellSize()));
        pinnedScrollState.enabled(scrollable);
        pinnedScrollHost.setVisible(scrollable);
        pinnedScrollHost.setInteractive(scrollable);
        Rect hostRect = new Rect(gridRect.x(), gridRect.y(), contentW, Math.max(1, gridRect.height()));
        if (!hostRect.equals(lastPinnedHostRect)) {
            lastPinnedHostRect = hostRect;
            pinnedScrollHost.useStyle(positionAbsolute(), insetLeft(hostRect.x()), insetTop(hostRect.y()), sizeOf(hostRect.width(), hostRect.height()));
        }
        pinnedScrollState.contentSize(contentW, contentH);
    }

    private void tickPinnedState() {
        if (!lifecycle().mounted()) {
            unpinInteractiveTooltip();
            return;
        }
        if (hasPointerPosition) {
            syncPinnedState(lastPointerX, lastPointerY, null, false);
        } else if (!shiftHeldSupplier.getAsBoolean() && !shouldKeepPinnedWithoutShift()) {
            suppressPinUntilShiftReleased = false;
            unpinInteractiveTooltip();
        }
    }

    private boolean shouldKeepPinnedWithoutShift() {
        PinnedSession session = pinnedSession;
        return session != null && (session.editingNumber || session.draggingSlider);
    }

    private void syncPinnedState(int mouseX, int mouseY, @Nullable Font font, boolean allowNullFontMeasure) {
        boolean shiftHeld = shiftHeldSupplier.getAsBoolean();
        if (!shiftHeld && !shouldKeepPinnedWithoutShift()) {
            suppressPinUntilShiftReleased = false;
            unpinInteractiveTooltip();
            return;
        }
        if (suppressPinUntilShiftReleased) {
            return;
        }
        if (pinnedSession != null) {
            if (suppressedSupplier.getAsBoolean() || !lifecycle().mounted()) {
                unpinInteractiveTooltip();
            }
            return;
        }
        if (!lifecycle().mounted() || suppressedSupplier.getAsBoolean() || isTextInputFocused(scene())) {
            return;
        }
        int viewW = width();
        int viewH = height();
        if (viewW <= 0 || viewH <= 0) {
            return;
        }

        FloatPos scenePos = localToScene(mouseX, mouseY);
        OreUiRichTooltip candidate = resolveAt(scenePos.x, scenePos.y);
        if (candidate == null || candidate.isEmpty()) {
            return;
        }
        OreUiRichTooltip.Block.ItemGrid grid = candidate.interactiveGrid();
        OreUiRichTooltip.GridInteraction interaction = grid == null ? null : grid.interaction();
        OreUiRichTooltip.Block.ConstraintList constraintList = candidate.interactiveConstraintList();
        OreUiRichTooltip.Block.RecipeFlowRows recipeFlow = grid == null ? candidate.interactiveRecipeFlow() : null;
        OreUiRichTooltip.RecipeFlowInteraction flowInteraction = recipeFlow == null ? null : recipeFlow.interaction();
        OreUiRichTooltip.Block.NumberSlider numberSlider = candidate.interactiveNumberSlider();
        if (!candidate.hasInteractiveContent()) {
            return;
        }

        OreUiRichTooltip tooltipToPin = candidate;
        OreUiRichTooltipRenderer.Placement lockedBox;
        OreUiRichTooltip prevRendered = lastRendered;
        OreUiRichTooltipRenderer.Placement prevPlace = lastPlacement;
        if (prevRendered != null
                && prevPlace != null
                && prevPlace.width() > 0
                && prevPlace.height() > 0
                && prevRendered.hasInteractiveContent()
                && Objects.equals(prevRendered.title().getString(), candidate.title().getString())) {
            int margin = OreUiRichTooltipRenderer.viewportMargin;
            int lockedX = Math.max(margin, Math.min(Math.max(margin, viewW - prevPlace.width() - margin), prevPlace.x()));
            int rawY = prevPlace.y() + Math.round(lastRenderedSlideY);
            int lockedY = Math.max(margin, Math.min(Math.max(margin, viewH - prevPlace.height() - margin), rawY));
            lockedBox = new OreUiRichTooltipRenderer.Placement(lockedX, lockedY, prevPlace.width(), prevPlace.height());
            tooltipToPin = prevRendered;
            if (grid != null) {
                OreUiRichTooltip.Block.ItemGrid prevGrid = prevRendered.interactiveGrid();
                if (prevGrid != null && prevGrid.interaction() != null) {
                    grid = prevGrid;
                    interaction = prevGrid.interaction();
                }
            }
            if (constraintList != null) {
                OreUiRichTooltip.Block.ConstraintList prevList = prevRendered.interactiveConstraintList();
                if (prevList != null) {
                    constraintList = prevList;
                }
            }
            if (recipeFlow != null) {
                OreUiRichTooltip.Block.RecipeFlowRows prevFlow = prevRendered.interactiveRecipeFlow();
                if (prevFlow != null && prevFlow.interaction() != null) {
                    recipeFlow = prevFlow;
                    flowInteraction = prevFlow.interaction();
                }
            }
            if (numberSlider != null) {
                OreUiRichTooltip.Block.NumberSlider prevSlider = prevRendered.interactiveNumberSlider();
                if (prevSlider != null && prevSlider.interaction() != null) {
                    numberSlider = prevSlider;
                }
            }
        } else {
            if (font == null && !allowNullFontMeasure) {
                return;
            }
            int dynamicMaxW = Math.min(
                OreUiRichTooltipRenderer.maxWidth,
                Math.max(OreUiRichTooltipRenderer.minWidth, viewW - OreUiRichTooltipRenderer.viewportMargin * 2)
            );
            OreUiRichTooltipRenderer.Measured measured = OreUiRichTooltipRenderer.measure(tooltipToPin, font, dynamicMaxW);
            lockedBox = OreUiRichTooltipRenderer.position(
                mouseX,
                mouseY,
                measured.width(),
                measured.height(),
                viewW,
                viewH
            );
        }

        pinnedSession = new PinnedSession(
            tooltipToPin,
            grid,
            interaction,
            constraintList,
            recipeFlow,
            flowInteraction,
            numberSlider,
            lockedBox
        );
        pinnedScrollState.resetScroll();
        pinnedConstraintScrollState.resetScroll();
        if (recipeFlow != null) {
            OreUiRichTooltipRenderer.RecipeFlowGeometry initialGeom = OreUiRichTooltipRenderer
                    .layoutRecipeFlow(tooltipToPin, lockedBox, font, 0f);
            pinnedSession.lastRecipeFlowGeometry = initialGeom;
            if (initialGeom != null) {
                syncPinnedRecipeFlowScrollHost(initialGeom);
            } else {
                pinnedScrollState.enabled(false);
            }
        } else {
            pinnedScrollState.enabled(grid != null);
        }
        if (numberSlider != null) {
            pinnedSession.lastNumberSliderGeometry = OreUiRichTooltipRenderer
                    .layoutNumberSlider(tooltipToPin, lockedBox, font);
        }
        pinnedConstraintScrollState.enabled(constraintList != null && constraintList.isScrollable());
        setActive(true);
        setInteractive(true);
    }

    private void updatePinnedHitInterception(PinnedSession session, int mouseX, int mouseY) {
        boolean capture = session.lockedBox.contains(mouseX, mouseY)
                || session.editingNumber
                || session.draggingSlider
                || session.draggingScrollbar
                || session.draggingConstraintScrollbar
                || session.draggingHScrollbar;
        setInteractive(capture);
    }

    private void unpinInteractiveTooltip() {
        if (pinnedSession == null) {
            return;
        }
        if (lifecycle().mounted() && focused()) {
            scene().requestUnfocus(this);
        }
        setFocusable(false);
        pinnedSession = null;
        pinnedScrollState.enabled(false);
        pinnedScrollState.resetScroll();
        pinnedScrollHost.setVisible(false);
        pinnedScrollHost.setInteractive(false);
        lastPinnedHostRect = null;
        pinnedConstraintScrollState.enabled(false);
        pinnedConstraintScrollState.resetScroll();
        pinnedConstraintScrollHost.setVisible(false);
        pinnedConstraintScrollHost.setInteractive(false);
        lastPinnedConstraintHostRect = null;
        setInteractive(false);
        lastRendered = null;
        lastPlacement = null;
        lastTooltipTitle = null;
        tooltipShownAtMs = 0L;
        lastRenderedSlideY = 0f;
        smoothAnchorX.reset();
        smoothAnchorY.reset();
    }

    public @Nullable OreUiRichTooltip resolveAt(double sceneX, double sceneY) {
        if (!lifecycle().mounted()) {
            return null;
        }
        Scene currentScene = scene();
        Widget hit = currentScene.hitTest(sceneX, sceneY);
        for (Widget cursor = hit; cursor != null; cursor = cursor.parent()) {
            if (cursor == this) {
                continue;
            }
            if (cursor instanceof OreUiTooltipProvider provider) {
                FloatPos local = cursor.sceneToLocal(sceneX, sceneY);
                OreUiRichTooltip tooltip = provider.richTooltipAt(local.x, local.y);
                if (tooltip != null && !tooltip.isEmpty()) {
                    return tooltip;
                }
            }
        }
        // Convert plain legacy CloudLib hover tooltips into styled OreUI tooltips so unstyled
        // vanilla purple tooltips never appear alongside or instead of OreUI tooltips.
        for (Widget cursor = hit; cursor != null; cursor = cursor.parent()) {
            if (cursor == this) {
                continue;
            }
            FloatPos local = cursor.sceneToLocal(sceneX, sceneY);
            Tooltip legacy = cursor.hoverTooltip((int) local.x, (int) local.y);
            if (legacy != null && legacy.notEmpty()) {
                OreUiRichTooltip converted = fromPlainLegacyTooltip(legacy);
                if (converted != null) {
                    return converted;
                }
                return null;
            }
        }
        return null;
    }

    private static @Nullable OreUiRichTooltip fromPlainLegacyTooltip(Tooltip legacy) {
        if (legacy.isEmpty() || legacy.hasInteractiveContent()) {
            return null;
        }
        List<Component> lines = new ArrayList<>();
        for (TooltipEntry entry : legacy.flatEntries()) {
            Component line = switch (entry) {
                case TooltipEntry.TextEntry(var text) -> text;
                case TooltipEntry.DynamicEntry(var provider) -> provider.get();
                case TooltipEntry.RichTextEntry(var rich) -> rich.isTextual() ? rich.toComponent() : null;
                case TooltipEntry.ComponentEntry ignored -> null;
            };
            if (line == null) {
                return null;
            }
            if (!line.getString().isEmpty()) {
                lines.add(line);
            }
        }
        if (lines.isEmpty()) {
            return null;
        }
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(lines.getFirst());
        for (int i = 1; i < lines.size(); i++) {
            builder.text(lines.get(i), OreUiRichTooltip.Tone.secondary);
        }
        return builder.build();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        int viewW = width();
        int viewH = height();
        if (viewW <= 0 || viewH <= 0) {
            return;
        }
        lastPointerX = mouseX;
        lastPointerY = mouseY;
        hasPointerPosition = true;
        syncPinnedState(mouseX, mouseY, ChromeText.font(canvas), true);

        CirrusPalette palette = paletteSupplier.get();
        PinnedSession session = pinnedSession;
        if (session != null) {
            updatePinnedHitInterception(session, mouseX, mouseY);
            suppressLegacySceneTooltip();
            renderPinnedSession(canvas, session, mouseX, mouseY, viewW, viewH, palette);
            return;
        }

        OreUiRichTooltip tooltip;
        int anchorX;
        int anchorY;
        int effectiveViewH = viewH;
        if (pinnedTooltip != null && !pinnedTooltip.isEmpty()) {
            tooltip = pinnedTooltip;
            anchorX = pinnedAnchorX;
            anchorY = pinnedAnchorY;
        } else {
            FloatPos scenePos = localToScene(mouseX, mouseY);
            tooltip = resolveAt(scenePos.x, scenePos.y);
            anchorX = mouseX;
            anchorY = mouseY;
            DagLocatorRulerWidget locator = hoveredLocatorAt(scenePos.x, scenePos.y);
            if (locator != null && locator.isCursorPreviewActive()) {
                Rect locBounds = locator.absoluteBounds();
                FloatPos locOrigin = sceneToLocal(locBounds.x(), locBounds.y());
                if (locator.isVertical()) {
                    anchorX = Math.min(viewW - 16, (int) Math.round(locOrigin.x) + locBounds.width() + 174);
                } else {
                    effectiveViewH = Math.max(140, (int) Math.round(locOrigin.y) - 62);
                    anchorY = effectiveViewH - 2;
                }
            }
        }
        lastRendered = tooltip;
        if (tooltip == null || tooltip.isEmpty()) {
            lastPlacement = null;
            lastTooltipTitle = null;
            tooltipShownAtMs = 0L;
            lastRenderedSlideY = 0f;
            smoothAnchorX.reset();
            smoothAnchorY.reset();
            return;
        }
        suppressLegacySceneTooltip();
        boolean pinned = pinnedTooltip != null && !pinnedTooltip.isEmpty();
        boolean reduced = pinned || OreUiMotion.reducedMotion();
        String titleKey = tooltip.title().getString();
        long nowMs = OreUiMotion.nowMs();
        if (!Objects.equals(lastTooltipTitle, titleKey)) {
            lastTooltipTitle = titleKey;
            tooltipShownAtMs = nowMs;
            if (!smoothAnchorX.initialized()) {
                smoothAnchorX.snap(anchorX, System.nanoTime());
                smoothAnchorY.snap(anchorY, System.nanoTime());
            }
        }
        long nowNanos = System.nanoTime();
        int renderAnchorX = Math.round(smoothAnchorX.update(anchorX, 24f, nowNanos, reduced));
        int renderAnchorY = Math.round(smoothAnchorY.update(anchorY, 24f, nowNanos, reduced));
        float appear = OreUiMotion.cubicOut(nowMs - tooltipShownAtMs, OreUiMotion.tooltipAppearMs, reduced);
        float slideY = (1f - appear) * 4f;
        lastRenderedSlideY = slideY;
        canvas.pushTransform();
        canvas.translate(0f, slideY);
        try {
            lastPlacement = OreUiRichTooltipRenderer
                    .render(canvas, tooltip, renderAnchorX, renderAnchorY, viewW, effectiveViewH, palette);
        } finally {
            canvas.popTransform();
        }
    }

    private void suppressLegacySceneTooltip() {
        if (lifecycle().mounted()) {
            scene().setHoverTooltip(Tooltip.create());
        }
    }

    private void renderPinnedSession(
        SceneCanvas canvas,
        PinnedSession session,
        int mouseX,
        int mouseY,
        int viewW,
        int viewH,
        CirrusPalette palette
    ) {
        canvas.fill(0, 0, viewW, viewH, pinnedScreenDim);

        if (session.recipeFlow != null && session.recipeFlowInteraction != null && session.grid == null) {
            renderPinnedRecipeFlowSession(canvas, session, mouseX, mouseY, viewW, viewH, palette);
            return;
        }

        boolean draggingAny = session.draggingScrollbar || session.draggingConstraintScrollbar;

        OreUiRichTooltipRenderer.GridGeometry prevGrid = session.lastGridGeometry;
        if (prevGrid != null) {
            syncPinnedScrollHost(prevGrid);
        }
        float gridScrollPx = pinnedScrollState.scrollY();
        int hoveredGridIdx = prevGrid != null && !draggingAny
                ? prevGrid.itemIndexAtPx(mouseX, mouseY, gridScrollPx)
                : -1;
        boolean gridSbHover = prevGrid != null && prevGrid.isOverScrollbar(mouseX, mouseY);
        boolean gridScrollable = prevGrid != null && prevGrid.maxRowOffset() > 0;

        OreUiRichTooltipRenderer.ConstraintListGeometry prevConstraints = session.lastConstraintGeometry;
        if (prevConstraints != null) {
            syncPinnedConstraintScrollHost(prevConstraints);
        }
        float constraintScrollPx = pinnedConstraintScrollState.scrollY();
        int hoveredConstraintRow = prevConstraints != null && !draggingAny
                ? prevConstraints.rowIndexAtPx(mouseX, mouseY, constraintScrollPx)
                : -1;
        boolean constraintSbHover = prevConstraints != null && prevConstraints.isOverScrollbar(mouseX, mouseY);
        boolean constraintScrollable = prevConstraints != null && prevConstraints.isScrollable();

        Component pinnedFooter;
        if (session.numberSlider != null && session.numberSlider.interaction() != null) {
            pinnedFooter = session.numberSlider.interaction().pinnedFooterHint(session.editingNumber);
        } else if (session.grid != null && session.interaction != null) {
            pinnedFooter = session.interaction.pinnedFooterHint(gridScrollable || constraintScrollable);
        } else if (session.constraintList != null && constraintScrollable) {
            pinnedFooter = Component.translatable("cirrus.ui.workbench.tooltip.pinned_scroll_list");
        } else if (session.constraintList != null && session.constraintList.hasHoverSubTooltips()) {
            pinnedFooter = Component.translatable("cirrus.ui.workbench.tooltip.pinned_inspect");
        } else {
            pinnedFooter = Component.translatable("cirrus.ui.workbench.tooltip.pinned_locked");
        }

        OreUiRichTooltipRenderer.NumberSliderRenderState sliderRenderState = session.numberSlider != null
                ? new OreUiRichTooltipRenderer.NumberSliderRenderState(
                    session.draggingSlider,
                    session.editingNumber,
                    session.numberDraft,
                    session.numberDraftInvalid,
                    mouseX,
                    mouseY
                )
                : OreUiRichTooltipRenderer.NumberSliderRenderState.passive;

        OreUiRichTooltipRenderer.RenderResult result = OreUiRichTooltipRenderer.renderPinned(
            canvas,
            session.tooltip,
            session.lockedBox,
            new OreUiRichTooltipRenderer.GridRenderState(
                gridScrollPx,
                hoveredGridIdx,
                gridSbHover,
                session.draggingScrollbar
            ),
            OreUiRichTooltipRenderer.RecipeFlowRenderState.passive,
            new OreUiRichTooltipRenderer.ConstraintListRenderState(
                constraintScrollPx,
                hoveredConstraintRow,
                constraintSbHover,
                session.draggingConstraintScrollbar
            ),
            sliderRenderState,
            pinnedFooter,
            palette
        );
        session.lastGridGeometry = result.interactiveGrid();
        if (result.interactiveGrid() != null) {
            syncPinnedScrollHost(result.interactiveGrid());
        }
        session.lastConstraintGeometry = result.interactiveConstraintList();
        if (result.interactiveConstraintList() != null) {
            syncPinnedConstraintScrollHost(result.interactiveConstraintList());
        }
        session.lastNumberSliderGeometry = result.interactiveNumberSlider();
        lastRendered = session.tooltip;
        lastPlacement = result.placement();
        lastRenderedSlideY = 0f;

        if (!draggingAny) {
            if (prevGrid == null && result.interactiveGrid() != null) {
                hoveredGridIdx = result.interactiveGrid().itemIndexAtPx(mouseX, mouseY, pinnedScrollState.scrollY());
            }
            if (prevConstraints == null && result.interactiveConstraintList() != null) {
                hoveredConstraintRow = result.interactiveConstraintList()
                        .rowIndexAtPx(mouseX, mouseY, pinnedConstraintScrollState.scrollY());
            }

            OreUiRichTooltip subTip = null;
            if (session.grid != null
                    && session.interaction != null
                    && hoveredGridIdx >= 0
                    && hoveredGridIdx < session.grid.items().size()) {
                subTip = session.interaction.tooltipForItem(hoveredGridIdx, session.grid.items().get(hoveredGridIdx));
            } else
                if (session.constraintList != null
                        && hoveredConstraintRow >= 0
                        && hoveredConstraintRow < session.constraintList.rows().size()) {
                            subTip = session.constraintList.rows().get(hoveredConstraintRow).hoverTooltip();
                        }
            if (subTip != null && !subTip.isEmpty()) {
                OreUiRichTooltipRenderer.render(canvas, subTip, mouseX, mouseY, viewW, viewH, palette);
            }
        }
    }

    private void renderPinnedRecipeFlowSession(
        SceneCanvas canvas,
        PinnedSession session,
        int mouseX,
        int mouseY,
        int viewW,
        int viewH,
        CirrusPalette palette
    ) {
        if (session.recipeFlow != null && session.recipeFlowInteraction != null) {
            OreUiRichTooltipRenderer.RecipeFlowGeometry prevFlow = session.lastRecipeFlowGeometry;
            if (prevFlow != null) {
                syncPinnedRecipeFlowScrollHost(prevFlow);
            }
            boolean instant = OreUiMotion.reducedMotion();
            Map<Integer, Float> inScrolls = session.snapshotStripScrolls(false, true, instant);
            Map<Integer, Float> outScrolls = session.snapshotStripScrolls(true, true, instant);
            float scrollYPx = pinnedScrollState.scrollY();
            boolean draggingAny = session.draggingScrollbar || session.draggingHScrollbar;

            OreUiRichTooltipRenderer.RecipeBadgeHit hoveredBadge = prevFlow != null && !draggingAny
                    ? prevFlow.badgeAtPx(mouseX, mouseY, inScrolls, outScrolls)
                    : null;
            int hoveredMachineRow = prevFlow != null && !draggingAny && hoveredBadge == null
                    ? prevFlow.machineRowAt(mouseX, mouseY)
                    : -1;
            boolean vBarHover = prevFlow != null && prevFlow.isOverVerticalScrollbar(mouseX, mouseY);
            OreUiRichTooltipRenderer.RecipeStripGeometry hBarHover = prevFlow != null && !session.draggingScrollbar
                    ? prevFlow.horizontalScrollbarAt(mouseX, mouseY)
                    : null;
            int activeHRow = session.draggingHScrollbar
                    ? session.draggingHScrollRow
                    : (hBarHover != null ? hBarHover.rowIndex() : -1);
            boolean activeHOut = session.draggingHScrollbar
                    ? session.draggingHScrollOutput
                    : (hBarHover != null && hBarHover.output());

            boolean vScrollable = prevFlow != null
                    ? prevFlow.isVerticallyScrollable()
                    : session.recipeFlow.rows().size() > session.recipeFlow.maxVisible();
            boolean hScrollable = prevFlow != null && prevFlow.anyHorizontalScroll();
            Component pinnedFooter = session.recipeFlowInteraction.pinnedFooterHint(vScrollable, hScrollable);

            OreUiRichTooltipRenderer.RenderResult result = OreUiRichTooltipRenderer.renderPinned(
                canvas,
                session.tooltip,
                session.lockedBox,
                OreUiRichTooltipRenderer.GridRenderState.passive,
                new OreUiRichTooltipRenderer.RecipeFlowRenderState(
                    scrollYPx,
                    inScrolls,
                    outScrolls,
                    hoveredBadge,
                    hoveredMachineRow,
                    vBarHover,
                    session.draggingScrollbar,
                    activeHRow,
                    activeHOut,
                    session.draggingHScrollbar
                ),
                pinnedFooter,
                palette
            );
            OreUiRichTooltipRenderer.RecipeFlowGeometry flowGeom = result.interactiveRecipeFlow();
            session.lastRecipeFlowGeometry = flowGeom;
            if (flowGeom != null) {
                syncPinnedRecipeFlowScrollHost(flowGeom);
            }
            lastRendered = session.tooltip;
            lastPlacement = result.placement();
            lastRenderedSlideY = 0f;

            if (prevFlow == null && flowGeom != null && !draggingAny) {
                hoveredBadge = flowGeom.badgeAtPx(mouseX, mouseY, inScrolls, outScrolls);
                hoveredMachineRow = hoveredBadge == null ? flowGeom.machineRowAt(mouseX, mouseY) : -1;
            }
            if (!draggingAny) {
                OreUiRichTooltip subTip = null;
                if (hoveredBadge != null && hoveredBadge.rowIndex() >= 0 && hoveredBadge.rowIndex() < session.recipeFlow.rows().size()) {
                    OreUiRichTooltip.RecipeRow row = session.recipeFlow.rows().get(hoveredBadge.rowIndex());
                    var list = hoveredBadge.output() ? row.outputs() : row.inputs();
                    if (hoveredBadge.badgeIndex() >= 0 && hoveredBadge.badgeIndex() < list.size()) {
                        subTip = session.recipeFlowInteraction.tooltipForBadge(
                            hoveredBadge.rowIndex(),
                            hoveredBadge.output(),
                            hoveredBadge.badgeIndex(),
                            list.get(hoveredBadge.badgeIndex())
                        );
                    }
                } else if (hoveredMachineRow >= 0 && hoveredMachineRow < session.recipeFlow.rows().size()) {
                    ContentStack<?, ?> machine = session.recipeFlow.rows().get(hoveredMachineRow).machine();
                    if (machine != null && !machine.isEmpty()) {
                        subTip = session.recipeFlowInteraction.tooltipForMachine(hoveredMachineRow, machine);
                    }
                }
                if (subTip != null && !subTip.isEmpty()) {
                    OreUiRichTooltipRenderer.render(canvas, subTip, mouseX, mouseY, viewW, viewH, palette);
                }
            }
        }
    }

    private static boolean defaultShiftHeld() {
        try {
            return Screen.hasShiftDown();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isTextInputFocused(@Nullable Scene scene) {
        if (scene == null) {
            return false;
        }
        Widget focused = scene.focusingWidget();
        if (focused == null) {
            return false;
        }
        WidgetPath path = focused.path();
        for (int i = 0; i < path.size(); i++) {
            Widget w = path.get(i);
            if (w instanceof TextFieldWidget
                    || w instanceof CirrusTextInputWidget
                    || w instanceof SearchBoxWidget
                    || w instanceof NumberInputWidget) {
                return true;
            }
        }
        return false;
    }

    private @Nullable DagLocatorRulerWidget hoveredLocatorAt(double sceneX, double sceneY) {
        if (!lifecycle().mounted()) {
            return null;
        }
        Widget hit = scene().hitTest(sceneX, sceneY);
        for (Widget cursor = hit; cursor != null; cursor = cursor.parent()) {
            if (cursor instanceof DagLocatorRulerWidget locator) {
                return locator;
            }
        }
        return null;
    }
}
