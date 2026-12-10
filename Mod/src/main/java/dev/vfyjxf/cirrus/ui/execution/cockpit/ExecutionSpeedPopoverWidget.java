package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

/**
 * Floating OreUI dropdown popover anchored below the execution control deck's speed button.
 * Provides a logarithmic rate slider (0.25–40 ops/s), −/+ steppers, direct numeric input,
 * mouse-wheel tuning, and 5 quick speed presets (0.5×, 1×, 2×, 4×, MAX = 40 ops/s).
 */
public final class ExecutionSpeedPopoverWidget extends Widget {

    public static final int popoverW = 228;
    public static final int popoverH = 74;
    private static final int pad = 7;
    private static final long outsideClickGraceMillis = 120L;

    private final MainPanel cockpit;
    private boolean open;
    private long openedAtMillis;
    private boolean draggingSlider;
    private boolean editingInput;
    private boolean replaceDraftOnNextDigit;
    private String inputDraft = "";
    private boolean inputInvalid;
    private int lastX = Integer.MIN_VALUE;
    private int lastY = Integer.MIN_VALUE;
    private int lastW = Integer.MIN_VALUE;

    private @Nullable Rect decRect;
    private @Nullable Rect trackRect;
    private @Nullable Rect incRect;
    private @Nullable Rect inputRect;
    private final Rect[] presetRects = new Rect[ExecutionControlDeckWidget.speedRates.length];

    public ExecutionSpeedPopoverWidget(MainPanel cockpit) {
        this.cockpit = cockpit;
        setInteractive(true);
        setFocusable(true);
        setVisible(false);
        setClickGroup(this);
        useStyle(UIStyle.of(positionAbsolute(), insetLeft(4), insetTop(4), widthOf(popoverW), heightOf(popoverH)));

        onClickOutside(ignored -> {
            if (open && System.currentTimeMillis() - openedAtMillis >= outsideClickGraceMillis) {
                commitDraftAndClose();
            }
        });

        onMouseClicked((input, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());
            computeLayout(width());

            if (input.isLeftClick()) {
                if (trackRect != null && trackRect.contains(lx, ly)) {
                    commitDraft(false);
                    draggingSlider = true;
                    applyRate(valueForPointerX(lx));
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (decRect != null && decRect.contains(lx, ly)) {
                    commitDraft(false);
                    applyRate(nudgeRate(currentRate(), -1));
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (incRect != null && incRect.contains(lx, ly)) {
                    commitDraft(false);
                    applyRate(nudgeRate(currentRate(), 1));
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (inputRect != null && inputRect.contains(lx, ly)) {
                    beginInputEdit();
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                for (int i = 0; i < presetRects.length; i++) {
                    if (presetRects[i] != null && presetRects[i].contains(lx, ly)) {
                        commitDraft(false);
                        applyRate(ExecutionControlDeckWidget.speedRates[i]);
                        CirrusUiSound.playClickSound();
                        ctx.consume();
                        return EventDispatch.consumed;
                    }
                }
                if (editingInput) {
                    commitDraft(true);
                }
            }
            ctx.consume();
            return EventDispatch.consumed;
        });

        onMouseDragged((input, deltaX, deltaY, ctx) -> {
            if (!open || !draggingSlider) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            computeLayout(width());
            applyRate(valueForPointerX(local.x()));
            ctx.consume();
            return EventDispatch.consumed;
        });

        onMouseReleased((input, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            draggingSlider = false;
            ctx.consume();
            return EventDispatch.consumed;
        });

        onMouseClick((input, clickCount, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            ctx.consume();
            return EventDispatch.consumed;
        });

        onMouseScrolled((mouseX, mouseY, scrollX, scrollY, ctx) -> {
            if (!open || scrollY == 0.0) {
                return EventDispatch.pass;
            }
            double next = nudgeRate(currentRate(), scrollY > 0.0 ? 1 : -1);
            applyRate(next);
            if (editingInput) {
                inputDraft = formatEditable(next);
                inputInvalid = false;
                replaceDraftOnNextDigit = false;
            }
            ctx.consume();
            return EventDispatch.consumed;
        });

        onKeyPressed((input, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            int key = input.key().getValue();
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (editingInput) {
                    cancelInputEdit();
                } else {
                    setOpen(false);
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                if (editingInput) {
                    commitDraft(true);
                    CirrusUiSound.playClickSound();
                } else {
                    setOpen(false);
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (!editingInput) {
                if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_DOWN) {
                    applyRate(nudgeRate(currentRate(), -1));
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (key == GLFW.GLFW_KEY_RIGHT || key == GLFW.GLFW_KEY_UP) {
                    applyRate(nudgeRate(currentRate(), 1));
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                replaceDraftOnNextDigit = false;
                if (input.isCtrlDown()) {
                    inputDraft = "";
                } else if (!inputDraft.isEmpty()) {
                    inputDraft = inputDraft.substring(0, inputDraft.length() - 1);
                }
                validateAndPreviewDraft();
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_RIGHT) {
                double next = nudgeRate(currentRate(), 1);
                applyRate(next);
                inputDraft = formatEditable(next);
                inputInvalid = false;
                replaceDraftOnNextDigit = false;
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_LEFT) {
                double next = nudgeRate(currentRate(), -1);
                applyRate(next);
                inputDraft = formatEditable(next);
                inputInvalid = false;
                replaceDraftOnNextDigit = false;
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (!input.isCtrlDown() && !input.isAltDown()) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onCharTyped((codePoint, modifiers, ctx) -> {
            if (!open || !editingInput) {
                return EventDispatch.pass;
            }
            if ((codePoint >= '0' && codePoint <= '9') || codePoint == '.') {
                appendInputChar((char) codePoint);
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    public boolean isOpen() {
        return open;
    }

    public boolean isEditingInput() {
        return editingInput;
    }

    public void setOpen(boolean open) {
        if (this.open == open) {
            return;
        }
        if (!open) {
            commitDraft(true);
            draggingSlider = false;
        }
        this.open = open;
        setVisible(open);
        if (open) {
            this.openedAtMillis = System.currentTimeMillis();
            syncPosition();
            if (lifecycle().mounted()) {
                scene().requestFocus(this);
            }
        } else if (lifecycle().mounted() && focused()) {
            scene().requestUnfocus(this);
        }
    }

    public void toggle() {
        setOpen(!open);
    }

    public void syncPosition() {
        if (!open) {
            return;
        }
        int panelW = cockpit.width();
        int panelH = cockpit.height();
        if (panelW <= 0 || panelH <= 0) {
            return;
        }
        int w = Math.min(popoverW, Math.max(176, panelW - 8));
        Rect anchor = cockpit.controlDeck().speedAnchorInPanel(cockpit);
        int x;
        int y;
        if (anchor != null) {
            x = anchor.x();
            y = anchor.bottom() + 3;
        } else {
            x = 6;
            y = cockpit.topFixedHeight() + 2;
        }
        x = Math.max(4, Math.min(panelW - w - 4, x));
        y = Math.max(4, Math.min(panelH - popoverH - 4, y));

        if (x != lastX || y != lastY || w != lastW) {
            lastX = x;
            lastY = y;
            lastW = w;
            useStyle(UIStyle.of(positionAbsolute(), insetLeft(x), insetTop(y), widthOf(w), heightOf(popoverH)));
        }
    }

    //region math helpers

    public static double clampRate(double rate) {
        if (!Double.isFinite(rate)) {
            return ExecutionControlDeckWidget.minSpeedRate;
        }
        return Math.max(ExecutionControlDeckWidget.minSpeedRate, Math.min(ExecutionControlDeckWidget.maxSpeedRate, rate));
    }

    public static double rateToFraction(double rate) {
        double clamped = clampRate(rate);
        double min = ExecutionControlDeckWidget.minSpeedRate;
        double max = ExecutionControlDeckWidget.maxSpeedRate;
        double t = Math.log(clamped / min) / Math.log(max / min);
        return Math.max(0.0d, Math.min(1.0d, t));
    }

    public static double fractionToRate(double fraction) {
        double t = Math.max(0.0d, Math.min(1.0d, Double.isFinite(fraction) ? fraction : 0.0d));
        double min = ExecutionControlDeckWidget.minSpeedRate;
        double max = ExecutionControlDeckWidget.maxSpeedRate;
        double raw = min * Math.pow(max / min, t);
        if (raw < 2.0d) {
            raw = Math.round(raw * 4.0d) / 4.0d;
        } else if (raw < 10.0d) {
            raw = Math.round(raw * 2.0d) / 2.0d;
        } else {
            raw = Math.round(raw);
        }
        return clampRate(raw);
    }

    public static double nudgeRate(double current, int direction) {
        if (direction == 0) {
            return clampRate(current);
        }
        double cur = clampRate(current);
        double delta;
        if (cur < 2.0d || (direction < 0 && cur <= 2.0d)) {
            delta = 0.25d;
        } else if (cur < 10.0d || (direction < 0 && cur <= 10.0d)) {
            delta = 0.5d;
        } else {
            delta = 1.0d;
        }
        double next = clampRate(cur + direction * delta);
        return Math.round(next * 100.0d) / 100.0d;
    }

    public static String formatEditable(double value) {
        double rounded = Math.round(value * 100.0d) / 100.0d;
        if (Math.abs(rounded - Math.rint(rounded)) < 1e-6d) {
            return Long.toString(Math.round(rounded));
        }
        if (Math.abs(rounded * 10.0d - Math.rint(rounded * 10.0d)) < 1e-6d) {
            return String.format(Locale.ROOT, "%.1f", rounded);
        }
        return String.format(Locale.ROOT, "%.2f", rounded);
    }

    private double currentRate() {
        var snap = cockpit.snapshot();
        return clampRate(snap == null ? cockpit.currentSpeedRate() : snap.ratePerSecond());
    }

    private void applyRate(double rate) {
        cockpit.setSpeedRate(clampRate(rate));
    }

    private double valueForPointerX(double pointerX) {
        if (trackRect == null) {
            return currentRate();
        }
        int usableX = trackRect.x() + 4;
        int usableW = Math.max(1, trackRect.width() - 8);
        return fractionToRate((pointerX - usableX) / (double) usableW);
    }

    private void beginInputEdit() {
        editingInput = true;
        replaceDraftOnNextDigit = true;
        inputDraft = formatEditable(currentRate());
        inputInvalid = false;
        if (lifecycle().mounted()) {
            scene().requestFocus(this);
        }
    }

    private void commitDraft(boolean apply) {
        if (!editingInput) {
            return;
        }
        if (apply) {
            Double parsed = tryParseDraft(inputDraft);
            if (parsed != null) {
                applyRate(parsed);
            }
        }
        cancelInputEdit();
    }

    private void commitDraftAndClose() {
        commitDraft(true);
        setOpen(false);
    }

    private void cancelInputEdit() {
        editingInput = false;
        replaceDraftOnNextDigit = false;
        inputDraft = "";
        inputInvalid = false;
    }

    private void appendInputChar(char ch) {
        if (replaceDraftOnNextDigit) {
            inputDraft = ch == '.' ? "0." : String.valueOf(ch);
            replaceDraftOnNextDigit = false;
        } else {
            if (ch == '.' && inputDraft.indexOf('.') >= 0) {
                return;
            }
            if (inputDraft.length() >= 8) {
                return;
            }
            inputDraft = inputDraft + ch;
        }
        validateAndPreviewDraft();
    }

    private void validateAndPreviewDraft() {
        Double parsed = tryParseDraft(inputDraft);
        if (parsed == null) {
            inputInvalid = !inputDraft.isEmpty();
            return;
        }
        boolean inRange = parsed >= ExecutionControlDeckWidget.minSpeedRate - 1e-6d
                && parsed <= ExecutionControlDeckWidget.maxSpeedRate + 1e-6d;
        inputInvalid = !inRange;
        if (inRange) {
            applyRate(parsed);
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

    //endregion

    //region layout & render

    private void computeLayout(int w) {
        int innerW = Math.max(100, w - pad * 2);
        int row1Y = 23;
        int rowH = 18;
        int btnW = 16;
        int inputW = 48;
        int gap = 3;
        int trackW = Math.max(44, innerW - btnW * 2 - inputW - gap * 3);

        decRect = new Rect(pad, row1Y, btnW, rowH);
        trackRect = new Rect(decRect.right() + gap, row1Y, trackW, rowH);
        incRect = new Rect(trackRect.right() + gap, row1Y, btnW, rowH);
        inputRect = new Rect(incRect.right() + gap, row1Y, Math.max(36, pad + innerW - (incRect.right() + gap)), rowH);

        int row2Y = row1Y + rowH + 6;
        int count = ExecutionControlDeckWidget.speedRates.length;
        int pGap = 3;
        int pW = Math.max(24, (innerW - pGap * (count - 1)) / count);
        int px = pad;
        for (int i = 0; i < count; i++) {
            int cw = (i == count - 1) ? Math.max(pW, pad + innerW - px) : pW;
            presetRects[i] = new Rect(px, row2Y, cw, 18);
            px += cw + pGap;
        }
    }

    public @Nullable Rect decRect() {
        computeLayout(width() > 0 ? width() : popoverW);
        return decRect;
    }

    public @Nullable Rect trackRect() {
        computeLayout(width() > 0 ? width() : popoverW);
        return trackRect;
    }

    public @Nullable Rect incRect() {
        computeLayout(width() > 0 ? width() : popoverW);
        return incRect;
    }

    public @Nullable Rect inputRect() {
        computeLayout(width() > 0 ? width() : popoverW);
        return inputRect;
    }

    public @Nullable Rect presetRect(int index) {
        computeLayout(width() > 0 ? width() : popoverW);
        return index >= 0 && index < presetRects.length ? presetRects[index] : null;
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        if (!open) {
            return;
        }
        syncPosition();
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        CirrusPalette p = ExecutionCockpitTheme.palette(this);
        computeLayout(w);

        OreUiPaint.popover(canvas, 0, 0, w, h, p);

        double liveRate = currentRate();
        double fraction = rateToFraction(liveRate);
        int accent = p.focusRing();

        // Header: title on left, live ops/s badge on right
        Component heading = CirrusLangs.Execution.Cockpit.tipSpeedSliderHeading.get();
        Component badge = Component.literal(ExecutionControlDeckWidget.formatOpsPerSecond(liveRate));
        int badgeW = ChromeText.width(canvas, badge) + 10;
        OreUiPaint.tagPill(canvas, w - pad - badgeW, 5, OreUiPaint.minPillHeight, badge, accent, p);
        ChromeText.drawFitted(
            canvas,
            heading,
            pad,
            ChromeText.centeredY(5, OreUiPaint.minPillHeight, canvas),
            Math.max(30, w - pad * 2 - badgeW - 6),
            p.textPrimary()
        );
        canvas.fill(1, 20, Math.max(1, w - 2), 1, OreUiPaint.cardDivider(p));

        // Row 1: [-] [slider track] [+] [numeric input]
        if (decRect != null) {
            boolean hov = decRect.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(canvas, decRect.x(), decRect.y(), decRect.width(), decRect.height(), p, false, hov, false, false);
            Component minus = Component.literal("-");
            ChromeText.draw(
                canvas,
                minus,
                decRect.x() + (decRect.width() - ChromeText.width(canvas, minus)) / 2,
                ChromeText.centeredButtonY(decRect.y(), decRect.height(), canvas),
                OreUiPaint.buttonTextColor(p, hov)
            );
        }

        if (trackRect != null) {
            boolean trackHov = draggingSlider || trackRect.contains(mouseX, mouseY);
            int grooveH = 6;
            int grooveY = trackRect.y() + (trackRect.height() - grooveH) / 2;
            OreUiPaint.searchField(canvas, trackRect.x(), grooveY, trackRect.width(), grooveH, p, trackHov);
            int fillW = Math.max(0, (int) Math.round((trackRect.width() - 2) * fraction));
            if (fillW > 0) {
                int fillColor = draggingSlider ? OreUiPaint.lighten(accent, 0.14f) : accent;
                canvas.fill(trackRect.x() + 1, grooveY + 1, fillW, grooveH - 2, fillColor);
            }
            int tickCol = OreUiPaint.withAlpha(p.textMuted(), 0.55f);
            for (double presetVal : ExecutionControlDeckWidget.speedRates) {
                double pt = rateToFraction(presetVal);
                int tx = trackRect.x() + 4 + (int) Math.round((trackRect.width() - 8) * pt);
                canvas.fill(tx, grooveY - 2, 1, 2, tickCol);
                canvas.fill(tx, grooveY + grooveH, 1, 2, tickCol);
            }
            int knobW = 8;
            int knobH = 14;
            int knobX = trackRect.x() + (int) Math.round((trackRect.width() - knobW) * fraction);
            int knobY = trackRect.y() + (trackRect.height() - knobH) / 2;
            OreUiPaint.raisedButton(canvas, knobX, knobY, knobW, knobH, p, draggingSlider, trackHov, false, false);
            if (draggingSlider || trackHov) {
                canvas.strokeRect(knobX, knobY, knobW, knobH, accent, 1);
            }
        }

        if (incRect != null) {
            boolean hov = incRect.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(canvas, incRect.x(), incRect.y(), incRect.width(), incRect.height(), p, false, hov, false, false);
            Component plus = Component.literal("+");
            ChromeText.draw(
                canvas,
                plus,
                incRect.x() + (incRect.width() - ChromeText.width(canvas, plus)) / 2,
                ChromeText.centeredButtonY(incRect.y(), incRect.height(), canvas),
                OreUiPaint.buttonTextColor(p, hov)
            );
        }

        if (inputRect != null) {
            boolean inputHov = inputRect.contains(mouseX, mouseY);
            OreUiPaint.searchField(canvas, inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), p, editingInput || inputHov);
            if (editingInput && inputInvalid) {
                canvas.strokeRect(inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), p.ruleHardBan(), 1);
            }
            String displayNum = editingInput ? inputDraft : formatEditable(liveRate);
            Component numComp = Component.literal(displayNum);
            int textColor = editingInput && inputInvalid
                    ? p.ruleHardBan()
                    : (editingInput ? p.textPrimary() : accent);
            ChromeText.drawFitted(
                canvas,
                numComp,
                inputRect.x() + 5,
                ChromeText.centeredY(inputRect.y(), inputRect.height(), canvas),
                Math.max(12, inputRect.width() - 10),
                textColor
            );
            if (editingInput && ((OreUiMotion.nowMs() / 530L) % 2L == 0L)) {
                int caretX = Math.min(inputRect.right() - 4, inputRect.x() + 5 + ChromeText.width(canvas, numComp));
                canvas.fill(caretX, inputRect.y() + 3, 1, inputRect.height() - 6, accent);
            }
        }

        // Row 2: 5 quick preset pills (0.5×, 1×, 2×, 4×, MAX = 40 ops/s)
        for (int i = 0; i < presetRects.length; i++) {
            Rect pr = presetRects[i];
            if (pr == null) {
                continue;
            }
            boolean selected = Math.abs(liveRate - ExecutionControlDeckWidget.speedRates[i]) <= 0.05d;
            boolean hov = pr.contains(mouseX, mouseY);
            if (selected) {
                OreUiPaint.selectedToggle(canvas, pr.x(), pr.y(), pr.width(), pr.height(), p, hov);
            } else {
                OreUiPaint.raisedButton(canvas, pr.x(), pr.y(), pr.width(), pr.height(), p, false, hov, false, false);
            }
            Component lbl = Component.literal(ExecutionControlDeckWidget.speedLabels[i]);
            int lw = ChromeText.width(canvas, lbl);
            ChromeText.drawFitted(
                canvas,
                lbl,
                pr.x() + Math.max(2, (pr.width() - lw) / 2),
                selected
                        ? ChromeText.centeredY(pr.y() + 1, pr.height() - 1, canvas)
                        : ChromeText.centeredButtonY(pr.y(), pr.height(), canvas),
                Math.max(10, pr.width() - 4),
                selected ? OreUiPaint.selectedSoftTextColor(p) : OreUiPaint.buttonTextColor(p, hov)
            );
        }
    }
    //endregion
}
