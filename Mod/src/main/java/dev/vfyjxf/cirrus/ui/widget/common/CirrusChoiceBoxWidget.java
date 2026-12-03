package dev.vfyjxf.cirrus.ui.widget.common;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusScroll;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.ui.base.CompositeWidget;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.effect.UIEffects;
import dev.vfyjxf.cloudlib.api.ui.floating.FloatingEffect;
import dev.vfyjxf.cloudlib.api.ui.floating.FloatingPlacement;
import dev.vfyjxf.cloudlib.api.ui.scroll.ScrollState;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.flip;
import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.offset;
import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.shift;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.boxSizingBorderBox;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexColumn;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.padding;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.paddingRight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

public class CirrusChoiceBoxWidget<T> extends Widget {
    private static final int controlHeight = 16;
    private static final int rowHeight = 16;
    private static final int minControlWidth = 48;
    private static final int popupPadding = 1;
    private static final int popupTextPadding = 18;
    private static final int popupScreenPadding = 4;
    private static final int popupMaxWidth = 180;
    private static final int popupMaxRows = 6;
    private static final int popupScrollbarWidth = 5;
    private static final int popupScrollbarGap = 2;
    private static final int popupZIndex = 2400;

    private final int controlWidth;
    private final List<Option<T>> options = new ArrayList<>();
    private @Nullable T value;
    private Consumer<T> onChanged = ignored -> {};
    private @Nullable Supplier<Tooltip> tooltipSupplier;
    private @Nullable ChoicePopup popup;
    private boolean closePopupScheduled;
    private boolean pressed;

    public CirrusChoiceBoxWidget(int width) {
        this.controlWidth = Math.max(minControlWidth, width);
        addStyleClass("cirrus-choice");
        useStyle(sizeOf(this.controlWidth, controlHeight), flexShrink(0));
        setFocusable(true);
        setClickGroup(this);
        onMouseClicked((input, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            pressed = true;
            return EventDispatch.consumed;
        });
        onMouseReleased((input, context) -> {
            pressed = false;
            return EventDispatch.pass;
        });
        onMouseLeave((mouseX, mouseY, context) -> pressed = false);
        onMouseClick((input, clickCount, context) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            togglePopup();
            CirrusUiSound.playClickSound();
            return EventDispatch.consumed;
        });
        onKeyPressed((input, context) -> {
            int key = input.key().getValue();
            switch (key) {
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                    togglePopup();
                    CirrusUiSound.playClickSound();
                    return EventDispatch.consumed;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    scheduleClosePopup();
                    return EventDispatch.consumed;
                }
                case GLFW.GLFW_KEY_UP -> {
                    moveValue(-1);
                    return EventDispatch.consumed;
                }
                case GLFW.GLFW_KEY_DOWN -> {
                    moveValue(1);
                    return EventDispatch.consumed;
                }
            }
            return EventDispatch.pass;
        });
        onClickOutside(context -> scheduleClosePopup());
        onUnmount(this::closePopupNow);
    }

    public CirrusChoiceBoxWidget<T> option(T value, Component label) {
        return option(value, label, null);
    }

    public CirrusChoiceBoxWidget<T> option(T value, Component label, @Nullable Component description) {
        Option<T> option = new Option<>(value, label == null ? Component.empty() : label, description);
        options.add(option);
        if (this.value == null) {
            this.value = value;
        }
        if (popup != null) {
            popup.refresh();
        }
        return this;
    }

    public CirrusChoiceBoxWidget<T> clearOptions() {
        options.clear();
        value = null;
        closePopupNow();
        return this;
    }

    public CirrusChoiceBoxWidget<T> option(T value, LangEntry label, Object... args) {
        return option(value, label == null ? Component.empty() : label.component(args));
    }

    public CirrusChoiceBoxWidget<T> value(@Nullable T value) {
        this.value = value;
        if (popup != null) {
            popup.refresh();
            popup.revealSelected();
        }
        return this;
    }

    public @Nullable T value() {
        return value;
    }

    public CirrusChoiceBoxWidget<T> onChanged(Consumer<T> onChanged) {
        this.onChanged = onChanged == null ? ignored -> {} : onChanged;
        return this;
    }

    public CirrusChoiceBoxWidget<T> tooltip(@Nullable Supplier<Tooltip> tooltipSupplier) {
        this.tooltipSupplier = tooltipSupplier;
        return this;
    }

    public int optionCount() {
        return options.size();
    }

    public int controlWidth() {
        return controlWidth;
    }

    public static int controlHeight() {
        return controlHeight;
    }

    public static int popupZIndex() {
        return popupZIndex;
    }

    public static int popupMaxRows() {
        return popupMaxRows;
    }

    public static int visiblePopupRows(int optionCount) {
        return Math.max(1, Math.min(Math.max(0, optionCount), popupMaxRows));
    }

    public static int popupHeightForOptionCount(int optionCount) {
        return visiblePopupRows(optionCount) * rowHeight + popupPadding * 2;
    }

    public static int preferredPopupWidth(int controlWidth, int widestLabelWidth, int boundaryWidth) {
        int desired = Math
                .max(Math.max(minControlWidth, controlWidth), Math.max(0, widestLabelWidth) + popupTextPadding);
        int widthLimit = popupMaxWidth;
        if (boundaryWidth > popupScreenPadding * 2 + minControlWidth) {
            widthLimit = Math.min(widthLimit, boundaryWidth - popupScreenPadding * 2);
        }
        return Math.max(minControlWidth, Math.min(desired, widthLimit));
    }

    public boolean debugPopupOpen() {
        return popup != null;
    }

    public int debugPopupRowCapacity() {
        return popup == null ? 0 : popup.rowCapacity();
    }

    public int debugPopupRenderedRowCount() {
        return popup == null ? 0 : popup.rowCount;
    }

    public boolean debugPopupHasScrollbar() {
        return popup != null && popup.scrollable();
    }

    public void debugMoveValue(int delta) {
        if (!options.isEmpty()) {
            moveValue(delta);
        }
    }

    private void togglePopup() {
        if (popup == null) {
            openPopup();
        } else {
            scheduleClosePopup();
        }
    }

    private void openPopup() {
        if (popup != null || options.isEmpty() || !lifecycle().mounted()) {
            return;
        }
        ChoicePopup next = new ChoicePopup();
        next.setClickGroup(this);
        next.useEffect(FloatingEffect.create(this, FloatingPlacement.bottomStart, offset(1), flip(2), shift(2)));
        addRootWidget(scene().root(), next);
        next.revealSelected();
        popup = next;
    }

    private void scheduleClosePopup() {
        if (popup == null || closePopupScheduled) {
            return;
        }
        if (!lifecycle().mounted()) {
            closePopupNow();
            return;
        }
        closePopupScheduled = true;
        scene().nextTick(() -> {
            closePopupScheduled = false;
            closePopupNow();
        });
    }

    private void closePopupNow() {
        ChoicePopup active = popup;
        popup = null;
        closePopupScheduled = false;
        if (active != null && active.parent() instanceof WidgetGroup<?> group) {
            group.remove(active);
        }
    }

    private void moveValue(int delta) {
        int index = selectedIndex();
        if (index < 0) {
            index = 0;
        }
        select(options.get(Math.floorMod(index + delta, options.size())), false);
        if (popup != null) {
            popup.refresh();
            popup.revealSelected();
        }
    }

    private void select(Option<T> option, boolean close) {
        if (!Objects.equals(value, option.value())) {
            T picked = option.value();
            value = picked;
            onChanged.accept(picked);
            CirrusUiSound.playClickSound();
        }
        if (close) {
            scheduleClosePopup();
        }
    }

    private int selectedIndex() {
        for (int i = 0; i < options.size(); i++) {
            if (Objects.equals(value, options.get(i).value())) {
                return i;
            }
        }
        return -1;
    }

    private Component selectedLabel() {
        int index = selectedIndex();
        if (index >= 0) {
            return options.get(index).label();
        }
        return options.isEmpty() ? Component.empty() : options.getFirst().label();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        boolean down = pressed || popup != null;
        CirrusPalette palette = CirrusUiTheme.palette(this);
        CirrusControlChrome.renderButtonBackground(canvas, this, 0, 0, width(), height(), down, hovered(), true);

        boolean dark = CirrusUiTheme.isDark(this);
        boolean invertedHover = !down && OreUiPaint.isInvertedHover(palette, hovered());
        var rawArrow = (dark && (down || hovered())) || invertedHover
                ? CirrusTextures.Icon.arrowDownSelected
                : CirrusTextures.Icon.arrowDown;
        var arrow = invertedHover
                ? CirrusThemeIcons.resolve(rawArrow, WorkbenchThemeMode.obsidianBlueprint)
                : CirrusThemeIcons.resolve(rawArrow, this);
        int arrowX = Math.max(0, width() - arrow.width() - 2);
        int arrowY = CirrusControlChrome.centeredIconY(height(), arrow.height(), down);
        canvas.texture(arrow, arrowX, arrowY, arrow.width(), arrow.height());

        Font font = context().font();
        Component label = selectedLabel();
        int textWidth = Math.max(0, arrowX - 5);
        Component fitted = fitLabel(font, label, textWidth);
        int textY = CirrusControlChrome.centeredTextY(0, height(), font) + (down ? 1 : 0);
        canvas.text(fitted, 4, textY, invertedHover ? palette.textOnAccent() : palette.textPrimary(), false);
    }

    @Override
    public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
        Tooltip tooltip = tooltipSupplier == null ? null : tooltipSupplier.get();
        if (tooltip != null) {
            return tooltip;
        }
        if (options.isEmpty()) {
            return super.hoverTooltip(mouseX, mouseY);
        }
        tooltip = Tooltip.create();
        tooltip.add(selectedLabel(), Tooltip.title);
        for (Option<T> option : options) {
            if (!Objects.equals(value, option.value())) {
                tooltip.add(Component.literal("- ").append(option.label()));
            }
        }
        return tooltip;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addRootWidget(WidgetGroup<?> root, Widget widget) {
        ((WidgetGroup) root).addWidget(widget);
    }

    private static Component fitLabel(Font font, Component label, int maxWidth) {
        if (font.width(label) <= maxWidth) {
            return label;
        }
        int ellipsis = font.width("...");
        if (maxWidth <= ellipsis) {
            return Component.empty();
        }
        String prefix = font.plainSubstrByWidth(label.getString(), maxWidth - ellipsis).stripTrailing();
        return Component.literal(prefix + "...");
    }

    private record Option<T>(T value, Component label, @Nullable Component description) {}

    private final class ChoicePopup extends CompositeWidget<Widget> {
        private final WidgetGroup<Widget> listViewport = new WidgetGroup<>();
        private final ScrollState scrollState;
        private final ArrayList<OptionRow> rows = new ArrayList<>();
        private int popupWidth = -1;
        private int rowCount = -1;

        private ChoicePopup() {
            CirrusThemeTextures textures = CirrusUiTheme.textures(CirrusChoiceBoxWidget.this);
            this.scrollState = CirrusScroll.longVerticalState(12).smooth(true).smoothSpeed(0.24f)
                    .trackTexture(textures.scrollTrack()).thumbTexture(textures.scrollThumb())
                    .scrollbarWidth(popupScrollbarWidth).minThumbSize(14).viewportInset(1, 0, 1, 0);
            this.scrollState.showScrollbar(true);

            useStyle(
                flexColumn(),
                minWidth(0),
                padding(popupPadding),
                boxSizingBorderBox(),
                UIStyles.zIndex(popupZIndex)
            );
            onClickOutside(context -> scheduleClosePopup());

            listViewport.setInteractive(true);
            listViewport.useStyle(flexColumn(), flexGrow(1), minWidth(0), minHeight(0));
            listViewport.useEffect(UIEffects.scrollable(scrollState));
            listViewport.onMount(
                (scene, context, handle) -> CirrusUiTheme.bindThemeListener(listViewport, handle, () -> {
                    CirrusThemeTextures updated = CirrusUiTheme.textures(CirrusChoiceBoxWidget.this);
                    scrollState.trackTexture(updated.scrollTrack()).thumbTexture(updated.scrollThumb());
                })
            );
            addWidget(listViewport);
            refresh();
        }

        private boolean scrollable() {
            return options.size() > popupMaxRows;
        }

        private int scrollbarReserve() {
            return scrollable() ? popupScrollbarWidth + popupScrollbarGap : 0;
        }

        private void revealSelected() {
            int selected = selectedIndex();
            if (selected < 0 || !scrollable()) {
                return;
            }
            int visibleHeight = visiblePopupRows(options.size()) * rowHeight;
            int totalHeight = options.size() * rowHeight;
            int maxScroll = Math.max(0, totalHeight - visibleHeight);
            float rowTop = selected * (float) rowHeight;
            float rowBottom = rowTop + rowHeight;
            float current = scrollState.targetScrollY();
            float next = current;
            if (rowTop < current) {
                next = rowTop;
            } else if (rowBottom > current + visibleHeight) {
                next = rowBottom - visibleHeight;
            }
            scrollState.contentSize(Math.max(1, popupWidth - popupPadding * 2), totalHeight);
            scrollState.jumpTo(0f, Math.max(0f, Math.min(maxScroll, next)));
        }

        private void refresh() {
            popupWidth = popupWidth();
            rowCount = visiblePopupRows(options.size());
            int popupHeight = popupHeightForOptionCount(options.size());
            useStyle(
                flexColumn(),
                minWidth(0),
                padding(popupPadding),
                boxSizingBorderBox(),
                sizeOf(popupWidth, popupHeight),
                UIStyles.zIndex(popupZIndex)
            );
            int innerWidth = Math.max(0, popupWidth - popupPadding * 2);
            int innerHeight = Math.max(0, popupHeight - popupPadding * 2);
            listViewport.useStyle(
                flexColumn(),
                flexGrow(1),
                minWidth(0),
                minHeight(0),
                sizeOf(innerWidth, innerHeight),
                paddingRight(scrollbarReserve())
            );
            listViewport.clear();
            rows.clear();
            int rowWidth = Math.max(0, innerWidth - scrollbarReserve());
            for (Option<T> option : options) {
                OptionRow row = new OptionRow();
                row.bind(option, rowWidth);
                rows.add(row);
                listViewport.addWidget(row);
            }
            scrollState.enabled(scrollable());
            scrollState.showScrollbar(scrollable());
        }

        private int rowCapacity() {
            return Math.max(popupMaxRows, rows.size());
        }

        private int popupWidth() {
            int widest = 0;
            int boundaryWidth = 0;
            if (CirrusChoiceBoxWidget.this.lifecycle().mounted()) {
                Font font = CirrusChoiceBoxWidget.this.context().font();
                for (Option<T> option : options) {
                    widest = Math.max(widest, font.width(option.label()));
                }
                boundaryWidth = CirrusChoiceBoxWidget.this.scene().root().width();
            }
            return preferredPopupWidth(
                CirrusChoiceBoxWidget.this.width(),
                widest + scrollbarReserve(),
                boundaryWidth
            );
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            canvas.texture(CirrusUiTheme.textures(CirrusChoiceBoxWidget.this).cardSurface(), 0, 0, width(), height());
        }
    }

    private final class OptionRow extends Widget {
        private @Nullable Option<T> option;

        private OptionRow() {
            onMouseClick((input, clickCount, context) -> {
                if (!input.isLeftClick() || option == null) {
                    return EventDispatch.pass;
                }
                select(option, true);
                return EventDispatch.consumed;
            });
        }

        private void bind(@Nullable Option<T> option, int width) {
            this.option = option;
            useStyle(sizeOf(width, option == null ? 0 : rowHeight), flexShrink(0));
            setVisible(option != null).setActive(option != null).setInteractive(option != null);
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            if (option == null || !lifecycle().mounted()) {
                return;
            }
            CirrusPalette palette = CirrusUiTheme.palette(CirrusChoiceBoxWidget.this);
            boolean selected = Objects.equals(value, option.value());
            int rowW = Math.max(0, width() - 2);
            int rowH = Math.max(0, height() - 2);
            if (selected) {
                OreUiPaint.selectedSolid(canvas, 1, 1, rowW, rowH, palette, hovered());
            } else if (hovered()) {
                OreUiPaint.raisedButton(canvas, 1, 1, rowW, rowH, palette, false, true, false, false);
            }
            Font font = context().font();
            Component fitted = fitLabel(font, option.label(), Math.max(0, width() - 8));
            int y = CirrusControlChrome.centeredTextY(0, Math.max(1, height() - 2), font);
            int ink = selected
                    ? OreUiPaint.selectedSolidTextColor(palette)
                    : OreUiPaint.buttonTextColor(palette, hovered());
            canvas.text(fitted, 4, y, ink, false);
        }

        @Override
        public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
            if (option == null) {
                return null;
            }
            Tooltip tip = Tooltip.create().add(option.label(), Tooltip.title);
            if (option.description() != null) {
                tip.add(option.description());
            }
            return tip;
        }
    }
}
