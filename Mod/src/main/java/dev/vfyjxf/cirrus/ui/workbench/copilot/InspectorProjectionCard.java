package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotChannel;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionDiff;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.SlotDiff;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeContentDisplay;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.RecipeContentRichTooltips;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Database-style compact Raw-to-Result projection overview rendered inside {@link StepInspectorWidget},
 * showing before/after recipe slots with diff overlays, horizontal strip scrolling, rich slot tooltips,
 * and a direct jump button to open full projection configuration in the Database page.
 */
final class InspectorProjectionCard {

    static final int headerHeight = 22;
    static final int cardPad = 5;
    static final int trayHeight = 36;
    static final int connectorHeight = 16;
    static final int slotSize = 20;
    static final int slotGap = 3;
    static final int totalHeight = headerHeight + cardPad + trayHeight + connectorHeight + trayHeight + cardPad + 2;

    private record Entry(
        SlotAddress address,
        RecipeContent content,
        SlotDiff.DiffStatus status,
        @Nullable SlotDiff diff,
        boolean output
    ) {}

    private record SlotHit(Rect rect, Entry entry, boolean isResultRow) {}

    private int rawScrollX;
    private int resultScrollX;
    private int rawMaxScroll;
    private int resultMaxScroll;
    private @Nullable Rect rawTrayRect;
    private @Nullable Rect resultTrayRect;
    private @Nullable Rect rawLeftNudgeRect;
    private @Nullable Rect rawRightNudgeRect;
    private @Nullable Rect resultLeftNudgeRect;
    private @Nullable Rect resultRightNudgeRect;
    private @Nullable Rect configureRect;
    private @Nullable Rect cardBounds;
    private @Nullable ProjectionResult lastTrace;
    private final List<SlotHit> slotHits = new ArrayList<>();

    void resetScroll() {
        rawScrollX = 0;
        resultScrollX = 0;
    }

    int rawScrollX() {
        return rawScrollX;
    }

    int resultScrollX() {
        return resultScrollX;
    }

    int rawMaxScroll() {
        return rawMaxScroll;
    }

    int resultMaxScroll() {
        return resultMaxScroll;
    }

    @Nullable
    Rect configureButtonRect() {
        return configureRect;
    }

    void render(
        SceneCanvas canvas,
        ProjectionResult trace,
        CirrusPalette palette,
        int x,
        int contentY,
        int dy,
        int width,
        int contentMouseX,
        int contentMouseY,
        float partialTicks,
        boolean canConfigure
    ) {
        render(canvas, trace, palette, x, contentY, dy, width, contentMouseX, contentMouseY, -1, -1, partialTicks, canConfigure);
    }

    void render(
        SceneCanvas canvas,
        ProjectionResult trace,
        CirrusPalette palette,
        int x,
        int contentY,
        int dy,
        int width,
        int contentMouseX,
        int contentMouseY,
        int pressedContentX,
        int pressedContentY,
        float partialTicks,
        boolean canConfigure
    ) {
        slotHits.clear();
        rawTrayRect = null;
        resultTrayRect = null;
        rawLeftNudgeRect = null;
        rawRightNudgeRect = null;
        resultLeftNudgeRect = null;
        resultRightNudgeRect = null;
        configureRect = null;
        cardBounds = new Rect(x, contentY, width, totalHeight);
        lastTrace = trace;
        if (width < 40) {
            return;
        }

        int y = contentY + dy;
        ProjectionDiff diff = trace.diff();
        boolean runnable = trace.runnable();
        int totalChanges = trace.allChanges().size();
        if (totalChanges == 0) {
            totalChanges = countChangedSlots(diff);
        }

        // Dedicated OreUI raised card wrapper + header band
        OreUiPaint.raisedCard(canvas, x, y, width, totalHeight, palette, false, false);
        OreUiPaint.headerBand(canvas, x, y, width, headerHeight, palette, false);
        canvas.fill(x + 1, y + 1, 2, headerHeight - 1, runnable ? palette.focusRing() : palette.ruleHardBan());

        // Header strip: Title + status pill + OreUI Config button
        int rightLimit = x + width - cardPad;
        if (canConfigure) {
            Component cfgLabel = CirrusLangs.Workbench.Copilot.projectionConfigure.get();
            int cfgW = DecisionIcons.measureButtonWidth(canvas, cfgLabel, 34, 6);
            int cfgH = 16;
            int cfgContentY = contentY + (headerHeight - cfgH) / 2;
            configureRect = new Rect(rightLimit - cfgW, cfgContentY, cfgW, cfgH);
            Rect drawCfg = new Rect(rightLimit - cfgW, cfgContentY + dy, cfgW, cfgH);
            boolean cfgHover = configureRect.contains(contentMouseX, contentMouseY);
            boolean cfgPressed = cfgHover && pressedContentX >= 0 && configureRect.contains(pressedContentX, pressedContentY);
            DecisionIcons.drawActionButton(
                canvas,
                drawCfg,
                cfgLabel,
                DecisionIcons.ButtonTone.neutral,
                false,
                cfgHover,
                cfgPressed,
                false,
                palette
            );
            rightLimit = drawCfg.x() - 4;
        }

        Component statusLabel = runnable
                ? Component.translatable("cirrus.ui.calculator.database.pipeline.runnable")
                : Component.translatable("cirrus.ui.calculator.database.pipeline.blocked");
        int statusW = canvas.font().width(statusLabel) + 10;
        if (rightLimit - statusW > x + 52) {
            OreUiPaint.tagPill(
                canvas,
                rightLimit - statusW,
                y + (headerHeight - 13) / 2,
                13,
                statusLabel,
                runnable ? palette.costS() : palette.ruleHardBan(),
                palette
            );
            rightLimit -= statusW + 4;
        }

        Component title = CirrusLangs.Workbench.Copilot.projectionTitle.get();
        int titleX = x + cardPad + 2;
        DecisionIcons.drawHorizontalMarqueeOrText(
            canvas,
            title,
            titleX,
            ChromeText.centeredY(y, headerHeight, canvas),
            Math.max(24, rightLimit - titleX - 2),
            headerHeight,
            palette.textPrimary(),
            ChromeText.hit(contentMouseX, contentMouseY, titleX, contentY, Math.max(24, rightLimit - titleX), headerHeight)
        );

        int innerX = x + cardPad;
        int innerW = Math.max(32, width - cardPad * 2);
        Component rawLabel = CirrusLangs.Workbench.Copilot.projectionRaw.get();
        Component resLabel = CirrusLangs.Workbench.Copilot.projectionResult.get();
        int labelColW = Math.max(34, Math.max(canvas.font().width(rawLabel), canvas.font().width(resLabel)) + 10);

        int rawContentY = contentY + headerHeight + cardPad;
        List<Entry> rawInputs = buildRawEntries(trace.original(), false);
        List<Entry> rawOutputs = buildRawEntries(trace.original(), true);
        rawMaxScroll = renderRecipeTray(
            canvas,
            palette,
            innerX,
            rawContentY,
            dy,
            innerW,
            labelColW,
            rawLabel,
            palette.textSecondary(),
            rawInputs,
            rawOutputs,
            rawScrollX,
            false,
            contentMouseX,
            contentMouseY,
            partialTicks
        );
        rawScrollX = Math.max(0, Math.min(rawMaxScroll, rawScrollX));

        int connY = rawContentY + trayHeight + dy;
        renderConnector(canvas, palette, innerX, connY, innerW, labelColW, diff, runnable, totalChanges);

        int resContentY = rawContentY + trayHeight + connectorHeight;
        List<Entry> resInputs = buildResultEntries(trace.projected(), diff, false);
        List<Entry> resOutputs = buildResultEntries(trace.projected(), diff, true);
        int resAccent = !runnable
                ? palette.ruleHardBan()
                : (totalChanges > 0 ? palette.costS() : palette.focusRing());
        resultMaxScroll = renderRecipeTray(
            canvas,
            palette,
            innerX,
            resContentY,
            dy,
            innerW,
            labelColW,
            resLabel,
            resAccent,
            resInputs,
            resOutputs,
            resultScrollX,
            true,
            contentMouseX,
            contentMouseY,
            partialTicks
        );
        resultScrollX = Math.max(0, Math.min(resultMaxScroll, resultScrollX));
    }

    private int renderRecipeTray(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int contentY,
        int dy,
        int width,
        int labelColW,
        Component tagLabel,
        int accentColor,
        List<Entry> inputs,
        List<Entry> outputs,
        int scrollX,
        boolean isResultRow,
        int contentMouseX,
        int contentMouseY,
        float partialTicks
    ) {
        int y = contentY + dy;
        Rect fullTrayContentRect = new Rect(x, contentY, width, trayHeight);
        if (isResultRow) {
            resultTrayRect = fullTrayContentRect;
        } else {
            rawTrayRect = fullTrayContentRect;
        }
        canvas.fill(x, y, width, trayHeight, palette.recessedSurface());
        canvas.strokeRect(x, y, width, trayHeight, OreUiPaint.cardDivider(palette), 1);
        canvas.fill(x + 1, y + 1, 2, trayHeight - 2, accentColor);

        int tagX = x + 5;
        int tagW = Math.min(labelColW, Math.max(28, canvas.font().width(tagLabel) + 8));
        OreUiPaint.tagPill(canvas, tagX, y + (trayHeight - 13) / 2, 13, tagLabel, accentColor, palette);

        int stripX = x + 5 + labelColW + 4;
        int stripW = Math.max(24, x + width - stripX - 4);
        Rect contentStripRect = new Rect(stripX, contentY + 1, stripW, trayHeight - 2);

        int arrowW = 14;
        int contentSpan = measureStripSpan(inputs.size(), outputs.size(), arrowW);
        int maxScroll = Math.max(0, contentSpan - stripW);
        int clampedScroll = Math.max(0, Math.min(maxScroll, scrollX));
        int slotRelY = maxScroll > 0 ? 4 : (trayHeight - slotSize) / 2;
        int slotContentY = contentY + slotRelY;
        int slotDrawY = y + slotRelY;

        if (inputs.isEmpty() && outputs.isEmpty()) {
            CoPilotPaint.text(
                canvas,
                Component.literal("-"),
                stripX + 4,
                ChromeText.centeredY(y, trayHeight, canvas),
                palette.textMuted()
            );
            return 0;
        }

        boolean inStrip = contentStripRect.contains(contentMouseX, contentMouseY);
        int finalScroll = clampedScroll;
        long nowMs = System.currentTimeMillis();
        int clipH = maxScroll > 0 ? Math.max(slotSize + 2, trayHeight - 8) : (trayHeight - 2);
        canvas.withClip(stripX, y + 1, stripW, clipH, () -> {
            int cx = stripX - finalScroll;
            for (Entry entry : inputs) {
                if (cx + slotSize >= stripX && cx <= stripX + stripW) {
                    drawEntrySlot(canvas, palette, entry, cx, slotContentY, slotDrawY, isResultRow, inStrip, contentMouseX, contentMouseY, partialTicks, nowMs);
                }
                cx += slotSize + slotGap;
            }
            if (!inputs.isEmpty()) {
                cx += 2;
            }
            if (cx + arrowW >= stripX && cx <= stripX + stripW) {
                OreUiRecipeGrid.drawRecipeArrow(canvas, cx + 1, cx + arrowW - 2, slotDrawY + slotSize / 2, palette, isResultRow);
            }
            cx += arrowW + 2;
            for (Entry entry : outputs) {
                if (cx + slotSize >= stripX && cx <= stripX + stripW) {
                    drawEntrySlot(canvas, palette, entry, cx, slotContentY, slotDrawY, isResultRow, inStrip, contentMouseX, contentMouseY, partialTicks, nowMs);
                }
                cx += slotSize + slotGap;
            }
        });

        if (maxScroll > 0) {
            // Clickable edge nudge indicators whenever slots extend off-screen
            int nudgeW = 10;
            if (clampedScroll > 0) {
                Rect leftContent = new Rect(stripX, slotContentY, nudgeW, slotSize);
                if (isResultRow) {
                    resultLeftNudgeRect = leftContent;
                } else {
                    rawLeftNudgeRect = leftContent;
                }
                boolean lHover = leftContent.contains(contentMouseX, contentMouseY);
                canvas.fill(
                    stripX,
                    slotDrawY,
                    nudgeW,
                    slotSize,
                    OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), lHover ? 0.88f : 0.70f)
                );
                canvas.drawString(
                    Component.literal("<"),
                    stripX + 2,
                    ChromeText.centeredY(slotDrawY, slotSize, canvas),
                    lHover ? palette.focusRing() : palette.textOnDark(),
                    false
                );
            }
            if (clampedScroll < maxScroll) {
                int rx = stripX + stripW - nudgeW;
                Rect rightContent = new Rect(rx, slotContentY, nudgeW, slotSize);
                if (isResultRow) {
                    resultRightNudgeRect = rightContent;
                } else {
                    rawRightNudgeRect = rightContent;
                }
                boolean rHover = rightContent.contains(contentMouseX, contentMouseY);
                canvas.fill(
                    rx,
                    slotDrawY,
                    nudgeW,
                    slotSize,
                    OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), rHover ? 0.88f : 0.70f)
                );
                canvas.drawString(
                    Component.literal(">"),
                    rx + 3,
                    ChromeText.centeredY(slotDrawY, slotSize, canvas),
                    rHover ? palette.focusRing() : palette.textOnDark(),
                    false
                );
            }
            OreUiPaint.scrollbarHorizontal(
                canvas,
                stripX,
                y + trayHeight - 6,
                stripW,
                4,
                clampedScroll,
                maxScroll,
                stripW,
                contentSpan,
                palette,
                0.95f
            );
        }
        return maxScroll;
    }

    static int measureStripSpan(int inputCount, int outputCount, int arrowW) {
        if (inputCount <= 0 && outputCount <= 0) {
            return 0;
        }
        int total = 0;
        if (inputCount > 0) {
            total += inputCount * (slotSize + slotGap) + 2;
        }
        total += arrowW + 2;
        if (outputCount > 0) {
            total += outputCount * (slotSize + slotGap) - slotGap;
        }
        return total + 4;
    }

    private void drawEntrySlot(
        SceneCanvas canvas,
        CirrusPalette palette,
        Entry entry,
        int sx,
        int contentSy,
        int sy,
        boolean isResultRow,
        boolean inStrip,
        int contentMouseX,
        int contentMouseY,
        float partialTicks,
        long nowMs
    ) {
        Rect contentRect = new Rect(sx, contentSy, slotSize, slotSize);
        boolean hover = inStrip && contentRect.contains(contentMouseX, contentMouseY);
        OreUiPaint.slot(canvas, sx, sy, slotSize, palette);

        if (isResultRow && entry.status.isChanged()) {
            int accent = statusColor(entry.status, palette);
            boolean dark = OreUiPaint.isDark(palette);
            float alpha = entry.status == SlotDiff.DiffStatus.removed
                    ? (dark ? 0.28f : 0.20f)
                    : (dark ? 0.20f : 0.14f);
            canvas.fill(sx + 1, sy + 1, slotSize - 2, slotSize - 2, OreUiPaint.withAlpha(accent, alpha));
            canvas.strokeRect(sx, sy, slotSize, slotSize, OreUiPaint.withAlpha(accent, 0.88f), 1);
        } else if (hover) {
            canvas.strokeRect(sx, sy, slotSize, slotSize, palette.focusRing(), 1);
        }

        RecipeContent content = entry.content;
        PresentationSide side = entry.output ? PresentationSide.output : PresentationSide.input;
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.recipePreview,
            side,
            false,
            content.amount(),
            content.chance()
        );
        int visualIndex = RecipeContentDisplay.synchronizedVisualIndex(
            RecipeContentDisplay.candidateCount(content),
            nowMs
        );
        ContentPresentation[] holder = new ContentPresentation[1];
        ContentRenderBatch.render(canvas, partialTicks, batch -> {
            batch.withClock(nowMs);
            holder[0] = ContentPresentationRenderer.submitInBatch(
                batch,
                content,
                visualIndex,
                sx + 1,
                sy + 1,
                slotSize - 2,
                slotSize - 2,
                ctx,
                false
            );
        });
        ContentPresentation pres = holder[0];
        if (pres != null && pres.surfaceRenderer() != null) {
            pres.surfaceRenderer().render(canvas, content, sx + 1, sy + 1, slotSize - 2, slotSize - 2, ctx, false, partialTicks);
            if (pres.hasOverlays()) {
                ContentRenderBatch.render(
                    canvas,
                    partialTicks,
                    b -> pres.submitOverlays(b, content, sx + 1, sy + 1, slotSize - 2, slotSize - 2, ctx, false)
                );
            }
        }

        Font font = canvas.font();
        GuiGraphics graphics = canvas.layeredGraphics();
        if (isResultRow && entry.status == SlotDiff.DiffStatus.removed) {
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 180f);
            graphics.fill(sx + 1, sy + 1, sx + slotSize - 1, sy + slotSize - 1, OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), 0.44f));
            int midY = sy + slotSize / 2;
            graphics.fill(sx + 2, midY, sx + slotSize - 2, midY + 1, palette.diffRemoved());
            graphics.pose().popPose();
        }
        if ((pres == null || !pres.managesAmountOverlay()) && content.amount() > 1L) {
            String qty = WorkbenchFormatters.formatCompactCount(content.amount());
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 200f);
            int qw = font.width(qty);
            graphics.drawString(font, qty, sx + slotSize - qw - 1, sy + slotSize - 8, palette.textOnDark(), true);
            graphics.pose().popPose();
        }
        if (isResultRow && entry.status.isChanged() && entry.diff != null && !entry.diff.deltaBadge().isEmpty()) {
            String badge = entry.diff.deltaBadge();
            int accent = statusColor(entry.status, palette);
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 220f);
            int bw = Math.min(slotSize, font.width(badge) + 2);
            graphics.fill(sx + slotSize - bw, sy, sx + slotSize, sy + 7, OreUiPaint.withAlpha(OreUiPaint.outerInk(palette), 0.84f));
            graphics.drawString(font, badge, sx + slotSize - bw + 1, sy, accent, false);
            graphics.pose().popPose();
        }
        slotHits.add(new SlotHit(contentRect, entry, isResultRow));
    }

    private void renderConnector(
        SceneCanvas canvas,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int labelColW,
        ProjectionDiff diff,
        boolean runnable,
        int totalChanges
    ) {
        int midX = x + 5 + labelColW / 2;
        int arrowColor = !runnable
                ? palette.ruleHardBan()
                : (totalChanges > 0 ? palette.focusRing() : palette.textMuted());
        // Vertical down arrow connecting RAW -> RESULT
        canvas.fill(midX, y + 2, 1, 9, arrowColor);
        canvas.fill(midX - 2, y + 8, 5, 1, arrowColor);
        canvas.fill(midX - 1, y + 9, 3, 1, arrowColor);
        canvas.fill(midX, y + 10, 1, 1, arrowColor);

        int added = 0;
        int modified = 0;
        int removed = 0;
        for (SlotDiff sd : diff.slotDiffs()) {
            switch (sd.status()) {
                case added -> added++;
                case removed -> removed++;
                case adjusted, transformed, moved -> modified++;
                case unchanged -> {}
            }
        }
        int cx = x + 5 + labelColW + 4;
        int textY = ChromeText.centeredY(y, connectorHeight, canvas);
        if (added == 0 && modified == 0 && removed == 0 && totalChanges == 0) {
            Component noEdits = Component.translatable("cirrus.ui.projection.no_edits");
            CoPilotPaint.text(canvas, noEdits, cx, textY, palette.textMuted());
            return;
        }
        int pillY = y + (connectorHeight - 13) / 2;
        if (added > 0) {
            cx += OreUiPaint.tagPill(canvas, cx, pillY, 13, Component.literal("+" + added), palette.diffAdded(), palette) + 4;
        }
        if (modified > 0) {
            cx += OreUiPaint.tagPill(canvas, cx, pillY, 13, Component.literal("~" + modified), palette.costH(), palette) + 4;
        }
        if (removed > 0) {
            cx += OreUiPaint.tagPill(canvas, cx, pillY, 13, Component.literal("-" + removed), palette.diffRemoved(), palette) + 4;
        }
        if (added == 0 && modified == 0 && removed == 0 && totalChanges > 0) {
            Component changes = Component.translatable("cirrus.ui.projection.changes_plus", totalChanges);
            CoPilotPaint.text(canvas, changes, cx, textY, palette.focusRing());
        }
    }

    boolean handleClick(int contentX, int contentY, Runnable onConfigure) {
        if (configureRect != null && configureRect.contains(contentX, contentY)) {
            onConfigure.run();
            return true;
        }
        int nudgeStep = (slotSize + slotGap) * 2;
        if (rawLeftNudgeRect != null && rawLeftNudgeRect.contains(contentX, contentY)) {
            rawScrollX = Math.max(0, rawScrollX - nudgeStep);
            return true;
        }
        if (rawRightNudgeRect != null && rawRightNudgeRect.contains(contentX, contentY)) {
            rawScrollX = Math.min(rawMaxScroll, rawScrollX + nudgeStep);
            return true;
        }
        if (resultLeftNudgeRect != null && resultLeftNudgeRect.contains(contentX, contentY)) {
            resultScrollX = Math.max(0, resultScrollX - nudgeStep);
            return true;
        }
        if (resultRightNudgeRect != null && resultRightNudgeRect.contains(contentX, contentY)) {
            resultScrollX = Math.min(resultMaxScroll, resultScrollX + nudgeStep);
            return true;
        }
        return false;
    }

    boolean handleScroll(double contentX, double contentY, double scrollXDelta, double scrollYDelta) {
        boolean hasHorizontal = Math.abs(scrollXDelta) > 1e-4;
        double delta = hasHorizontal ? scrollXDelta : scrollYDelta;
        if (Math.abs(delta) <= 1e-4) {
            return false;
        }
        int step = (int) Math.max(slotSize + 4, Math.round(Math.abs(delta) * (slotSize + 8)));
        int signed = delta > 0 ? -step : step;
        if (rawTrayRect != null && rawMaxScroll > 0 && rawTrayRect.contains(contentX, contentY)) {
            int next = Math.max(0, Math.min(rawMaxScroll, rawScrollX + signed));
            if (next != rawScrollX) {
                rawScrollX = next;
                return true;
            }
            return hasHorizontal;
        }
        if (resultTrayRect != null && resultMaxScroll > 0 && resultTrayRect.contains(contentX, contentY)) {
            int next = Math.max(0, Math.min(resultMaxScroll, resultScrollX + signed));
            if (next != resultScrollX) {
                resultScrollX = next;
                return true;
            }
            return hasHorizontal;
        }
        return false;
    }

    @Nullable
    OreUiRichTooltip tooltipAt(int contentX, int contentY) {
        if (configureRect != null && configureRect.contains(contentX, contentY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Workbench.Copilot.projectionConfigure.get())
                    .badge(CirrusLangs.Workbench.Copilot.projectionTitle.get(), OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Workbench.Copilot.projectionConfigureDesc.get(), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        long nowMs = System.currentTimeMillis();
        for (SlotHit hit : slotHits) {
            if (hit.rect.contains(contentX, contentY)) {
                return buildSlotTooltip(hit, nowMs);
            }
        }
        if (cardBounds != null && cardBounds.contains(contentX, contentY) && lastTrace != null) {
            int changes = Math.max(lastTrace.allChanges().size(), countChangedSlots(lastTrace.diff()));
            return OreUiRichTooltip.builder(CirrusLangs.Workbench.Copilot.projectionTitle.get())
                    .badge(
                        lastTrace.runnable()
                                ? Component.translatable("cirrus.ui.calculator.database.pipeline.runnable")
                                : Component.translatable("cirrus.ui.calculator.database.pipeline.blocked"),
                        lastTrace.runnable() ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.danger
                    )
                    .keyValue(
                        CirrusLangs.Workbench.Copilot.projectionRaw.get(),
                        Component.literal(lastTrace.original().inputs().size() + " -> " + lastTrace.original().outputs().size()),
                        OreUiRichTooltip.Tone.secondary
                    )
                    .keyValue(
                        CirrusLangs.Workbench.Copilot.projectionResult.get(),
                        Component.literal(lastTrace.projected().inputs().size() + " -> " + lastTrace.projected().outputs().size()),
                        changes > 0 ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.primary
                    )
                    .footer(CirrusLangs.Workbench.Copilot.projectionConfigureDesc.get())
                    .build();
        }
        return null;
    }

    private OreUiRichTooltip buildSlotTooltip(SlotHit hit, long nowMs) {
        Entry entry = hit.entry;
        String role = entry.output ? "OUTPUT" : "INPUT";
        if (!(entry.content instanceof ValueContent<?>)) {
            OreUiRichTooltip built = RecipeContentRichTooltips.build(
                entry.content,
                role,
                entry.content.amount(),
                nowMs,
                builder -> appendDiffDetails(builder, entry, hit.isResultRow),
                null
            );
            if (built != null) {
                return built;
            }
        }
        OreUiRichTooltip.Builder fallback = OreUiRichTooltip.builder(
            Component.literal(CoPilotPaint.humanizeId(entry.address.channel().name()))
        ).badge(
            hit.isResultRow ? CirrusLangs.Workbench.Copilot.projectionResult.get() : CirrusLangs.Workbench.Copilot.projectionRaw.get(),
            OreUiRichTooltip.Tone.accent
        );
        if (entry.content.amount() > 0L) {
            fallback.keyValue(
                Component.literal(role),
                Component.literal(WorkbenchFormatters.formatCompactCount(entry.content.amount())),
                OreUiRichTooltip.Tone.primary
            );
        }
        appendDiffDetails(fallback, entry, hit.isResultRow);
        return fallback.build();
    }

    private static void appendDiffDetails(OreUiRichTooltip.Builder builder, Entry entry, boolean isResultRow) {
        if (!isResultRow || entry.diff == null || !entry.status.isChanged()) {
            return;
        }
        builder.divider();
        SlotDiff sd = entry.diff;
        builder.keyValue(
            CirrusLangs.Workbench.Copilot.projectionTitle.get(),
            Component.literal(sd.status().name() + (sd.deltaBadge().isEmpty() ? "" : " (" + sd.deltaBadge() + ")")),
            sd.status() == SlotDiff.DiffStatus.removed
                    ? OreUiRichTooltip.Tone.danger
                    : (sd.status() == SlotDiff.DiffStatus.added ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.warning)
        );
        if (sd.before() != null && sd.after() != null && sd.beforeAmount() != sd.afterAmount()) {
            builder.keyValue(
                CirrusLangs.Workbench.Copilot.projectionRaw.get(),
                Component.literal(sd.beforeAmount() + " -> " + sd.afterAmount()),
                OreUiRichTooltip.Tone.accent
            );
        }
        if (!sd.touchedByPlugins().isEmpty()) {
            StringBuilder plugins = new StringBuilder();
            for (int i = 0; i < sd.touchedByPlugins().size(); i++) {
                if (i > 0) plugins.append(", ");
                plugins.append(CoPilotPaint.humanizeId(sd.touchedByPlugins().get(i).id().path()));
            }
            builder.text(Component.literal(plugins.toString()), OreUiRichTooltip.Tone.muted);
        }
    }

    private static List<Entry> buildRawEntries(RecipeProjection original, boolean outputs) {
        List<Entry> out = new ArrayList<>();
        if (outputs) {
            for (ProjectionSlot<OutputContent> slot : original.outputs()) {
                if (!(slot.content() instanceof ValueContent<?>)) {
                    out.add(new Entry(slot.address(), slot.content(), SlotDiff.DiffStatus.unchanged, null, true));
                }
            }
        } else {
            for (ProjectionSlot<InputContent> slot : original.inputs()) {
                if (!(slot.content() instanceof ValueContent<?>)) {
                    out.add(new Entry(slot.address(), slot.content(), SlotDiff.DiffStatus.unchanged, null, false));
                }
            }
        }
        return out;
    }

    private static List<Entry> buildResultEntries(RecipeProjection projected, ProjectionDiff diff, boolean outputs) {
        Map<SlotAddress, SlotDiff> diffByAddr = new LinkedHashMap<>();
        SlotChannel channel = outputs ? SlotChannel.output : SlotChannel.input;
        for (SlotDiff sd : diff.slotDiffs()) {
            if (sd.channel() == channel) {
                diffByAddr.put(sd.address(), sd);
            }
        }
        List<Entry> out = new ArrayList<>();
        if (outputs) {
            for (ProjectionSlot<OutputContent> slot : projected.outputs()) {
                if (slot.content() instanceof ValueContent<?>) {
                    continue;
                }
                SlotDiff sd = diffByAddr.remove(slot.address());
                SlotDiff.DiffStatus st = sd == null ? SlotDiff.DiffStatus.unchanged : sd.status();
                out.add(new Entry(slot.address(), slot.content(), st, sd, true));
            }
        } else {
            for (ProjectionSlot<InputContent> slot : projected.inputs()) {
                if (slot.content() instanceof ValueContent<?>) {
                    continue;
                }
                SlotDiff sd = diffByAddr.remove(slot.address());
                SlotDiff.DiffStatus st = sd == null ? SlotDiff.DiffStatus.unchanged : sd.status();
                out.add(new Entry(slot.address(), slot.content(), st, sd, false));
            }
        }
        for (SlotDiff remaining : diffByAddr.values()) {
            if (remaining.status() == SlotDiff.DiffStatus.removed
                    && remaining.before() != null
                    && !(remaining.before() instanceof ValueContent<?>)) {
                out.add(new Entry(remaining.address(), remaining.before(), SlotDiff.DiffStatus.removed, remaining, outputs));
            }
        }
        return out;
    }

    private static int countChangedSlots(ProjectionDiff diff) {
        int count = 0;
        for (SlotDiff sd : diff.slotDiffs()) {
            if (sd.isChanged()) {
                count++;
            }
        }
        return count;
    }

    private static int statusColor(SlotDiff.DiffStatus status, CirrusPalette palette) {
        return switch (status) {
            case added -> palette.diffAdded();
            case removed -> palette.diffRemoved();
            case adjusted, moved -> palette.costH();
            case transformed -> palette.costC();
            case unchanged -> palette.hairlineBorder();
        };
    }
}
