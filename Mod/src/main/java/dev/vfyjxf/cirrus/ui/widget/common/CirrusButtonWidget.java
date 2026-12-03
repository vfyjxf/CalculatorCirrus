package dev.vfyjxf.cirrus.ui.widget.common;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.ui.InputContext;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.texture.SizedTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

public class CirrusButtonWidget extends Widget {
    private static final int labelPadding = 10;
    private static final int iconLabelGap = 4;
    private static final int minLabelButtonWidth = 20;
    private static final int contentSidePadding = 4;

    private @Nullable Supplier<? extends SizedTexture> iconSupplier;
    private @Nullable Supplier<? extends SizedTexture> hoverIconSupplier;
    private BooleanSupplier activeDotSupplier = () -> false;
    private @Nullable Component label;
    private @Nullable Consumer<InputContext> action;
    private @Nullable Supplier<Tooltip> tooltipSupplier;
    private BooleanSupplier selectedSupplier = () -> false;
    private final int baseWidth;
    private @Nullable Integer explicitTextColor;
    private int preferredMinWidth;
    private boolean enabled = true;
    private boolean pressed;
    private boolean clickSound;
    private boolean compressLabelToBaseWidth;

    public CirrusButtonWidget(int width, int height) {
        this.baseWidth = width;
        this.preferredMinWidth = width;
        addStyleClass("cirrus-button");
        useStyle(sizeOf(width, height));
        onMouseClicked((input, context) -> {
            if (!enabled || !input.isLeftClick()) {
                return EventDispatch.pass;
            }
            pressed = true;
            context.consume();
            return EventDispatch.consumed;
        });
        onMouseReleased((input, context) -> {
            pressed = false;
            return EventDispatch.pass;
        });
        onMouseClick((input, clickCount, context) -> {
            if (!enabled || !input.isLeftClick()) {
                return EventDispatch.pass;
            }
            if (action != null) {
                action.accept(input);
            }
            if (clickSound) {
                CirrusUiSound.playClickSound();
            }
            context.consume();
            return EventDispatch.consumed;
        });
        onMouseLeave((mouseX, mouseY, context) -> pressed = false);
        onHoverTooltip((mouseX, mouseY) -> tooltipSupplier == null ? null : tooltipSupplier.get());
    }

    public CirrusButtonWidget icon(@Nullable SizedTexture icon) {
        this.iconSupplier = icon == null ? null : () -> icon;
        this.hoverIconSupplier = null;
        updatePreferredMinWidth();
        return this;
    }

    public CirrusButtonWidget icon(@Nullable SizedTexture icon, @Nullable SizedTexture hoverIcon) {
        this.iconSupplier = icon == null ? null : () -> icon;
        this.hoverIconSupplier = icon == null || hoverIcon == null ? null : () -> hoverIcon;
        updatePreferredMinWidth();
        return this;
    }

    public CirrusButtonWidget iconSupplier(@Nullable Supplier<? extends SizedTexture> iconSupplier) {
        this.iconSupplier = iconSupplier;
        this.hoverIconSupplier = null;
        updatePreferredMinWidth();
        return this;
    }

    public CirrusButtonWidget activeDot(BooleanSupplier activeDotSupplier) {
        this.activeDotSupplier = activeDotSupplier == null ? () -> false : activeDotSupplier;
        return this;
    }

    public CirrusButtonWidget label(@Nullable Component label) {
        this.label = label;
        updatePreferredMinWidth();
        return this;
    }

    public CirrusButtonWidget label(@Nullable LangEntry label, Object... args) {
        return label(label == null ? null : label.component(args));
    }

    public CirrusButtonWidget textColor(int textColor) {
        this.explicitTextColor = textColor;
        return this;
    }

    public int resolvedTextColor() {
        CirrusPalette palette = CirrusUiTheme.palette(this);
        if (!enabled) {
            return palette.textDisabled();
        }
        if (explicitTextColor != null) {
            return explicitTextColor;
        }
        if (selectedSupplier.getAsBoolean()) {
            return OreUiPaint.selectedSoftTextColor(palette);
        }
        if (!pressed && OreUiPaint.isInvertedHover(palette, hovered())) {
            return palette.textOnAccent();
        }
        return palette.textPrimary();
    }

    public CirrusButtonWidget selected(BooleanSupplier selectedSupplier) {
        this.selectedSupplier = selectedSupplier == null ? () -> false : selectedSupplier;
        return this;
    }

    public CirrusButtonWidget enabled(boolean enabled) {
        this.enabled = enabled;
        setActive(enabled);
        setInteractive(enabled);
        return this;
    }

    public boolean enabled() {
        return enabled;
    }

    public CirrusButtonWidget onPress(@Nullable Consumer<InputContext> action) {
        this.action = action;
        return this;
    }

    public CirrusButtonWidget onPress(@Nullable Runnable action) {
        this.action = action == null ? null : ignored -> action.run();
        return this;
    }

    public CirrusButtonWidget tooltip(@Nullable Supplier<Tooltip> tooltipSupplier) {
        this.tooltipSupplier = tooltipSupplier;
        return this;
    }

    public CirrusButtonWidget clickSound(boolean clickSound) {
        this.clickSound = clickSound;
        return this;
    }

    public CirrusButtonWidget compressLabelToBaseWidth(boolean compressLabelToBaseWidth) {
        this.compressLabelToBaseWidth = compressLabelToBaseWidth;
        updatePreferredMinWidth();
        return this;
    }

    public boolean usesStandardButtonTextures() {
        return true;
    }

    public int preferredMinWidth() {
        return preferredMinWidth;
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
        CirrusPalette palette = CirrusUiTheme.palette(this);
        boolean light = !OreUiPaint.isDark(palette);
        boolean selected = selectedSupplier.getAsBoolean();
        boolean down = pressed || selected;
        if (selected) {
            OreUiPaint.selectedToggle(canvas, 0, 0, width(), height(), palette, enabled && hovered());
        } else {
            CirrusControlChrome.renderButtonBackground(canvas, this, 0, 0, width(), height(), pressed, hovered(), enabled);
        }

        SizedTexture rawIcon = currentIcon();
        boolean invertHoverIcon = enabled && !selected && !pressed && OreUiPaint.isInvertedHover(palette, hovered());
        SizedTexture icon = rawIcon == null
                ? null
                : invertHoverIcon
                        ? CirrusThemeIcons.resolveSized(rawIcon, WorkbenchThemeMode.obsidianBlueprint)
                        : CirrusThemeIcons.resolveSized(rawIcon, this);
        int iconW = icon == null ? 0 : icon.width();
        int iconH = icon == null ? 0 : icon.height();

        Component renderedLabel = null;
        int textWidth = 0;
        Font font = null;
        if (label != null) {
            font = context().font();
            int reservedIcon = icon == null ? 0 : iconW + iconLabelGap;
            int availableTextWidth = Math.max(0, width() - contentSidePadding * 2 - reservedIcon);
            renderedLabel = fitLabel(font, label, availableTextWidth);
            textWidth = font.width(renderedLabel);
        }

        int groupWidth;
        if (icon != null && textWidth > 0) {
            groupWidth = iconW + iconLabelGap + textWidth;
        } else if (icon != null) {
            groupWidth = iconW;
        } else {
            groupWidth = textWidth;
        }
        int groupX = Math.max(
            icon != null && label == null ? 0 : contentSidePadding,
            (width() - groupWidth) / 2
        );

        if (icon != null) {
            int iconX = label == null ? CirrusControlChrome.centeredIconX(width(), iconW) : groupX;
            int iconY = CirrusControlChrome.centeredIconY(height(), iconH, down);
            if (enabled) {
                canvas.texture(icon, iconX, iconY, iconW, iconH);
            } else {
                int disabledTint = light ? OreUiPaint.withAlpha(0xFFFFFFFF, 0.45f) : 0xAA_FFFFFF;
                canvas.color(disabledTint).texture(icon, iconX, iconY, iconW, iconH);
                canvas.resetColor();
            }
        }

        if (renderedLabel != null && font != null && textWidth > 0) {
            int textX = icon == null ? (width() - textWidth) / 2 : groupX + iconW + iconLabelGap;
            int faceHeight = Math.max(1, height() - 2);
            int textY = CirrusControlChrome.centeredTextY(0, faceHeight, font) + (down ? 1 : 0);
            canvas.text(renderedLabel, Math.max(1, textX), textY, resolvedTextColor(), false);
        }

        if (activeDotSupplier.getAsBoolean()) {
            canvas.fill(Math.max(1, width() - 4), 2, 2, 2, palette.costH());
        }
    }

    private void updatePreferredMinWidth() {
        int preferred = baseWidth;
        if (label != null && !compressLabelToBaseWidth) {
            preferred = Math.max(preferred, preferredLabelButtonWidth(label, currentIcon()));
        }
        preferredMinWidth = preferred;
        useStyle(minWidth(preferredMinWidth));
    }

    public static int preferredLabelButtonWidth(Component label) {
        return preferredLabelButtonWidth(label, null);
    }

    private static int preferredLabelButtonWidth(Component label, @Nullable SizedTexture icon) {
        int width = Math
                .max(minLabelButtonWidth, estimatedTextWidth(label == null ? "" : label.getString()) + labelPadding);
        if (icon != null) {
            width += icon.width() + iconLabelGap;
        }
        return width;
    }

    private static int estimatedTextWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            width += estimatedGlyphWidth(codePoint);
            i += Character.charCount(codePoint);
        }
        return width;
    }

    private static int estimatedGlyphWidth(int codePoint) {
        if (Character.isWhitespace(codePoint)) {
            return 4;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        if (script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL) {
            return 9;
        }
        return 6;
    }

    private @Nullable SizedTexture currentIcon() {
        if (iconSupplier == null) {
            return null;
        }
        if (hoverIconSupplier != null && enabled && hovered()) {
            return hoverIconSupplier.get();
        }
        return iconSupplier.get();
    }

    public static int iconYOffset() {
        return CirrusControlChrome.iconYOffset();
    }

    private static Component fitLabel(Font font, Component label, int maxWidth) {
        if (font.width(label) <= maxWidth) {
            return label;
        }
        if (maxWidth <= font.width("...")) {
            return Component.literal("");
        }
        String text = label.getString();
        String prefix = font.plainSubstrByWidth(text, maxWidth - font.width("...")).stripTrailing();
        return Component.literal(prefix + "...");
    }
}
