package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.api.recipe.execution.driver.ExecutionDriverSnapshot;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionCheckpointStore;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;

/**
 * Compact single-row OreUI icon control bar for execution transport, inline speed cycling,
 * opening the active path in Calculator, and checkpoint save/resume.
 */
public final class ExecutionControlDeckWidget extends Widget implements OreUiTooltipProvider {

    public static final int preferredHeight = 28;
    public static final int compactHeight = 26;
    private static final int pad = 6;
    private static final int gap = 2;

    public static final double[] speedRates = {1.0d, 2.0d, 5.0d, 12.0d, 40.0d};
    public static final String[] speedLabels = {"0.5\u00d7", "1\u00d7", "2\u00d7", "4\u00d7", "MAX"};

    private final MainPanel cockpit;
    private @Nullable Rect playRect;
    private @Nullable Rect stepRect;
    private @Nullable Rect skipRect;
    private @Nullable Rect resetRect;
    private @Nullable Rect speedRect;
    private @Nullable Rect editPathRect;
    private @Nullable Rect saveCpRect;
    private @Nullable Rect resumeCpRect;
    private int divider1X = -1;
    private int divider2X = -1;
    private int appliedDeckHeight = -1;

    public ExecutionControlDeckWidget(MainPanel cockpit) {
        this.cockpit = cockpit;
        setInteractive(true);
        useStyle(heightOf(preferredHeight), flexShrink(0), minWidth(0));

        onMouseClick((input, clickCount, ctx) -> {
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());
            computeLayout(width());

            if (speedRect != null && speedRect.contains(lx, ly)) {
                if (input.isLeftClick()) {
                    stepSpeed(1);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                if (input.isRightClick()) {
                    stepSpeed(-1);
                    ctx.consume();
                    return EventDispatch.consumed;
                }
            }

            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            if (playRect != null && playRect.contains(lx, ly)) {
                if (cockpit.canControlExecution()) {
                    cockpit.toggleAutoExecute();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (stepRect != null && stepRect.contains(lx, ly)) {
                if (cockpit.canControlExecution()) {
                    cockpit.advanceOneStage();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (skipRect != null && skipRect.contains(lx, ly)) {
                if (cockpit.canSkipStage()) {
                    cockpit.skipCurrentStage();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (resetRect != null && resetRect.contains(lx, ly)) {
                if (cockpit.canControlExecution()) {
                    cockpit.resetExecution();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (editPathRect != null && editPathRect.contains(lx, ly)) {
                if (cockpit.canEditCurrentPath()) {
                    cockpit.openCurrentPathInCalculator();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (saveCpRect != null && saveCpRect.contains(lx, ly)) {
                if (cockpit.canControlExecution()) {
                    cockpit.saveCheckpointNow();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (resumeCpRect != null && resumeCpRect.contains(lx, ly)) {
                if (cockpit.hasResumableCheckpoint()) {
                    cockpit.resumeFromCheckpoint();
                    CirrusUiSound.playClickSound();
                }
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });

        onMouseScrolled((mouseX, mouseY, scrollX, scrollYDelta, ctx) -> {
            computeLayout(width());
            if (speedRect != null && speedRect.contains(mouseX, mouseY) && scrollYDelta != 0.0) {
                stepSpeed(scrollYDelta > 0.0 ? 1 : -1);
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    private void stepSpeed(int delta) {
        ExecutionDriverSnapshot snap = cockpit.snapshot();
        double currentRate = snap == null ? cockpit.currentSpeedRate() : snap.ratePerSecond();
        int curIdx = activeSpeedIndex(currentRate);
        int nextIdx = Math.floorMod(curIdx + delta, speedRates.length);
        cockpit.setSpeedRate(speedRates[nextIdx]);
        CirrusUiSound.playClickSound();
    }

    public void syncHeight() {
        int targetH = cockpit.isCompactHeight() ? compactHeight : preferredHeight;
        if (targetH != appliedDeckHeight) {
            appliedDeckHeight = targetH;
            useStyle(heightOf(targetH), flexShrink(0), minWidth(0));
        }
    }

    private void computeLayout(int w) {
        int h = height() > 0 ? height() : preferredHeight;
        int btnH = Math.min(18, Math.max(16, h - 8));
        int y = (h - btnH) / 2;
        int innerRight = Math.max(pad + 40, w - pad);
        boolean tight = w < 214;
        int playW = tight ? 20 : 22;
        int iconW = tight ? 17 : 18;
        int speedW = tight ? 28 : 32;
        int sepSpace = tight ? 5 : 7;

        // Left transport group: Play/Pause, Step, Skip, Reset
        int x = pad;
        playRect = new Rect(x, y, playW, btnH);
        x += playW + gap;
        stepRect = new Rect(x, y, iconW, btnH);
        x += iconW + gap;
        skipRect = new Rect(x, y, iconW, btnH);
        x += iconW + gap;
        resetRect = new Rect(x, y, iconW, btnH);
        x += iconW;

        // Compact speed pill separated by a subtle vertical hairline
        divider1X = x + sepSpace / 2;
        x += sepSpace;
        speedRect = new Rect(x, y, speedW, btnH);
        int leftEnd = speedRect.right();

        // Right utility group: Edit Path in Calculator, Save Checkpoint, Resume Checkpoint (when available)
        boolean hasCp = cockpit.hasResumableCheckpoint();
        int rx = innerRight;
        if (hasCp && rx - iconW >= leftEnd + 4) {
            resumeCpRect = new Rect(rx - iconW, y, iconW, btnH);
            rx = resumeCpRect.x() - gap;
        } else {
            resumeCpRect = null;
        }
        if (rx - iconW >= leftEnd + 4) {
            saveCpRect = new Rect(rx - iconW, y, iconW, btnH);
            rx = saveCpRect.x() - gap;
        } else {
            saveCpRect = null;
        }
        if (rx - iconW >= leftEnd + 4) {
            editPathRect = new Rect(rx - iconW, y, iconW, btnH);
            divider2X = editPathRect.x() - Math.max(3, Math.min(sepSpace / 2, (editPathRect.x() - leftEnd) / 2));
        } else {
            editPathRect = null;
            divider2X = -1;
        }
    }

    public static int activeSpeedIndex(double currentRate) {
        int best = 1;
        double bestDiff = Double.MAX_VALUE;
        for (int i = 0; i < speedRates.length; i++) {
            double diff = Math.abs(speedRates[i] - currentRate);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        computeLayout(width());
        if (playRect != null && playRect.contains(localX, localY)) {
            boolean running = cockpit.isAutoRunning();
            Component title = running
                    ? CirrusLangs.Execution.Cockpit.tipPauseTitle.get()
                    : (cockpit.stageModel().paused()
                            ? CirrusLangs.Execution.Cockpit.tipResumeTitle.get()
                            : CirrusLangs.Execution.Cockpit.tipRunTitle.get());
            Component desc = running
                    ? CirrusLangs.Execution.Cockpit.tipPauseDesc.get()
                    : CirrusLangs.Execution.Cockpit.tipRunDesc.get();
            return OreUiRichTooltip.builder(title)
                    .badge(
                        running ? "PAUSE" : "RUN",
                        running ? OreUiRichTooltip.Tone.warning : OreUiRichTooltip.Tone.positive
                    ).text(desc, OreUiRichTooltip.Tone.secondary).build();
        }
        if (stepRect != null && stepRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipStepTitle.get())
                    .badge("STEP", OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.tipStepDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        if (skipRect != null && skipRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipSkipTitle.get())
                    .badge("SKIP", OreUiRichTooltip.Tone.warning)
                    .text(CirrusLangs.Execution.Cockpit.tipSkipDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        if (resetRect != null && resetRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipResetTitle.get())
                    .badge("RESET", OreUiRichTooltip.Tone.muted)
                    .text(CirrusLangs.Execution.Cockpit.tipResetDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        if (speedRect != null && speedRect.contains(localX, localY)) {
            ExecutionDriverSnapshot snap = cockpit.snapshot();
            double currentRate = snap == null ? cockpit.currentSpeedRate() : snap.ratePerSecond();
            int idx = activeSpeedIndex(currentRate);
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipSpeedTitle.get(speedLabels[idx]))
                    .badge(String.format("%.1f ops/s", speedRates[idx]), OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.tipSpeedCycleDesc.get(), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        if (editPathRect != null && editPathRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.editPathTitle.get())
                    .badge("PLANNER", OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.editPathDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        if (saveCpRect != null && saveCpRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipSaveCpTitle.get())
                    .badge("CHECKPOINT", OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.tipSaveCpDesc.get(), OreUiRichTooltip.Tone.secondary).build();
        }
        if (resumeCpRect != null && resumeCpRect.contains(localX, localY)) {
            ExecutionCheckpointStore.Checkpoint cp = cockpit.activeCheckpoint();
            Component desc = cp == null
                    ? CirrusLangs.Execution.Cockpit.tipResumeCpDesc.get()
                    : CirrusLangs.Execution.Cockpit.tipResumeCpStage.get(cp.stageIndex() + 1, cp.totalStages());
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.tipResumeCpTitle.get())
                    .badge("RESUME", OreUiRichTooltip.Tone.positive).text(desc, OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        return null;
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        WorkbenchThemeMode mode = ExecutionCockpitTheme.mode(this);
        CirrusPalette p = ExecutionCockpitTheme.palette(this);
        canvas.fill(0, 0, w, h, p.dockSurface());
        canvas.fill(0, h - 1, w, 1, OreUiPaint.cardDivider(p));
        computeLayout(w);

        boolean canRun = cockpit.canControlExecution();
        boolean running = cockpit.isAutoRunning();

        // 1. Primary Auto-Run / Pause icon button (official 11x11 play / pause sprite)
        if (playRect != null) {
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                playRect,
                mode,
                p,
                running ? CirrusTextures.Icon.pause : CirrusTextures.Icon.play,
                11,
                11,
                running,
                !running,
                canRun,
                mouseX,
                mouseY
            );
        }

        // 2. Step one stage (official 12x12 next sprite)
        if (stepRect != null) {
            boolean hov = canRun && stepRect.contains(mouseX, mouseY);
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                stepRect,
                mode,
                p,
                hov ? CirrusTextures.Icon.startPressed : CirrusTextures.Icon.start,
                11,
                11,
                false,
                false,
                canRun,
                mouseX,
                mouseY
            );
        }

        // 3. Skip current stage (official 12x12 start/fast-forward sprite)
        if (skipRect != null) {
            boolean canSkip = cockpit.canSkipStage();
            boolean hov = canSkip && skipRect.contains(mouseX, mouseY);
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                skipRect,
                mode,
                p,
                hov ? CirrusTextures.Icon.nextPressed : CirrusTextures.Icon.next,
                11,
                11,
                false,
                false,
                canSkip,
                mouseX,
                mouseY
            );
        }

        // 4. Reset execution (crisp 9x9 circular arrow glyph)
        if (resetRect != null) {
            boolean hov = canRun && resetRect.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(
                canvas,
                resetRect.x(),
                resetRect.y(),
                resetRect.width(),
                resetRect.height(),
                p,
                false,
                hov,
                false,
                false
            );
            int ink = !canRun ? p.textDisabled() : (hov ? p.textPrimary() : p.textSecondary());
            ExecutionCockpitTheme.drawResetGlyph(
                canvas,
                resetRect.x() + resetRect.width() / 2,
                resetRect.y() + resetRect.height() / 2,
                ink
            );
        }

        // Subtle vertical divider before speed pill
        if (divider1X > 0) {
            canvas.fill(divider1X, 5, 1, Math.max(4, h - 10), OreUiPaint.cardDivider(p));
        }

        // 5. Compact inline speed pill (click / right-click / scroll)
        if (speedRect != null) {
            ExecutionDriverSnapshot snap = cockpit.snapshot();
            double currentRate = snap == null ? cockpit.currentSpeedRate() : snap.ratePerSecond();
            int activeIdx = activeSpeedIndex(currentRate);
            boolean hov = speedRect.contains(mouseX, mouseY);
            OreUiPaint.raisedButton(
                canvas,
                speedRect.x(),
                speedRect.y(),
                speedRect.width(),
                speedRect.height(),
                p,
                true,
                hov,
                false,
                false
            );
            Component spd = Component.literal(speedLabels[activeIdx]);
            int tw = ChromeText.width(canvas, spd);
            ChromeText.drawFitted(
                canvas,
                spd,
                speedRect.x() + Math.max(2, (speedRect.width() - tw) / 2),
                ChromeText.centeredY(speedRect.y(), speedRect.height(), canvas),
                Math.max(8, speedRect.width() - 4),
                hov ? p.textPrimary() : p.focusRing()
            );
        }

        // Subtle vertical divider before path/checkpoint group
        if (divider2X > 0 && speedRect != null && divider2X > speedRect.right() + 1) {
            canvas.fill(divider2X, 5, 1, Math.max(4, h - 10), OreUiPaint.cardDivider(p));
        }

        // 6. Edit Current Path in Calculator (official 16x16 calculator icon)
        if (editPathRect != null) {
            boolean canEdit = cockpit.canEditCurrentPath();
            boolean hov = canEdit && editPathRect.contains(mouseX, mouseY);
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                editPathRect,
                mode,
                p,
                hov ? CirrusTextures.Icon.calculatorHover : CirrusTextures.Icon.calculatorUnselect,
                12,
                12,
                false,
                false,
                canEdit,
                mouseX,
                mouseY
            );
        }

        // 7. Save Checkpoint (official 13x13 track/bookmark icon)
        if (saveCpRect != null) {
            boolean hov = canRun && saveCpRect.contains(mouseX, mouseY);
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                saveCpRect,
                mode,
                p,
                hov ? CirrusTextures.Icon.Calc.Task.trackSelected : CirrusTextures.Icon.Calc.Task.track,
                11,
                11,
                false,
                false,
                canRun,
                mouseX,
                mouseY
            );
        }

        // 8. Resume Checkpoint (official 11x11 finished/resume badge icon, highlighted active)
        if (resumeCpRect != null) {
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                resumeCpRect,
                mode,
                p,
                CirrusTextures.Icon.finished,
                11,
                11,
                true,
                false,
                true,
                mouseX,
                mouseY
            );
        }
    }
}
