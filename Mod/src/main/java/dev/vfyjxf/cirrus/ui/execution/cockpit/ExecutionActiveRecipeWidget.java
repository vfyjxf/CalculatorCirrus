package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.execution.InputBinding;
import dev.vfyjxf.cirrus.api.recipe.execution.overlay.OverlayMaterialRequirement;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeContentDisplay;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayLayout;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplaySlot;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.execution.page.RecipeActiveContext;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.execution.tooltip.ExecutionRecipeTooltipPreview;
import dev.vfyjxf.cirrus.ui.process.ProcessNode;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.RecipeDisplayRenderer;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;

/**
 * Pinned concrete recipe spotlight rendering the active (or user-inspected) stage as a full non-abbreviated 3x3 crafting grid or multi-row slot layout with live per-slot stock status.
 */
public final class ExecutionActiveRecipeWidget extends Widget implements OreUiTooltipProvider {

    private static final int headerH = ExecutionCockpitTheme.sectionHeaderHeight;
    private static final int pad = 6;
    private static final int slotSize = 18;
    private static final int slotStride = 17;
    private static final int expandedHeight = 88;

    private record SlotHit(Rect rect, RecipeDisplaySlot slot) {}

    private final MainPanel cockpit;
    private final List<SlotHit> slotHits = new ArrayList<>();
    private final OreUiMotion.SmoothValue smoothHeight = new OreUiMotion.SmoothValue();
    private boolean collapsed;
    private int lastAppliedHeight = -1;
    private @Nullable Rect headerRect;
    private @Nullable Rect followRect;

    public ExecutionActiveRecipeWidget(MainPanel cockpit) {
        this.cockpit = cockpit;
        setInteractive(true);
        applyStyleHeight();
        onMouseClick((input, clickCount, ctx) -> {
            if (!input.isLeftClick()) {
                return EventDispatch.pass;
            }
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());
            if (followRect != null && followRect.contains(lx, ly)) {
                cockpit.clearInspectedStage();
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }
            if (headerRect != null && headerRect.contains(lx, ly)) {
                collapsed = !collapsed;
                applyStyleHeight();
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    public boolean collapsed() {
        return collapsed;
    }

    public void setCollapsed(boolean collapsed) {
        if (this.collapsed != collapsed) {
            this.collapsed = collapsed;
            applyStyleHeight();
        }
    }

    private int effectiveExpandedHeight() {
        ExecutionStageModel.Stage stage = displayStage();
        if (stage == null || (stage.rawGridInputs().isEmpty() && stage.outputs().isEmpty())) {
            return headerH + 34;
        }
        return isCraftingGridStage(stage) ? expandedHeight : headerH + 44;
    }

    private static boolean isVanillaCraftingRecipe(ExecutionStageModel.Stage stage) {
        if (stage.recipe() == null) {
            return false;
        }
        Object raw = stage.recipe().recipe();
        return raw instanceof CraftingRecipe
                || (raw instanceof RecipeHolder<?> holder && holder.value() instanceof CraftingRecipe);
    }

    private boolean isCraftingGridStage(ExecutionStageModel.Stage stage) {
        if (isVanillaCraftingRecipe(stage)) {
            return true;
        }
        RecipeActiveContext ctx = cockpit.activeRecipeContext();
        if (ctx != null
                && stage.recipe() != null
                && stage.recipe().equals(ctx.recipe())
                && ctx.displayInputGrid() != null
                && ctx.displayInputGrid().size() > 3) {
            return true;
        }
        return stage.rawGridInputs().size() > 3;
    }

    private void applyStyleHeight() {
        int target = collapsed ? headerH : effectiveExpandedHeight();
        if (!smoothHeight.initialized()) {
            smoothHeight.snap(target, System.nanoTime());
        }
        applyHeightPx(Math.round(smoothHeight.value()));
    }

    private void applyHeightPx(int heightPx) {
        int clamped = Math.max(headerH, Math.min(effectiveExpandedHeight(), heightPx));
        if (lastAppliedHeight != clamped) {
            lastAppliedHeight = clamped;
            useStyle(heightOf(clamped), flexShrink(0), minWidth(0));
        }
    }

    private ExecutionStageModel.@Nullable Stage displayStage() {
        return cockpit.spotlightStage();
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (followRect != null && followRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.spotlightFollow.get())
                    .badge("SYNC", OreUiRichTooltip.Tone.accent)
                    .text(CirrusLangs.Execution.Cockpit.spotlightTipFollow.get(), OreUiRichTooltip.Tone.secondary)
                    .build();
        }
        if (headerRect != null && headerRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(
                collapsed
                        ? CirrusLangs.Execution.Cockpit.spotlightTipExpand.get()
                        : CirrusLangs.Execution.Cockpit.spotlightTipFold.get()
            ).badge(collapsed ? "EXPAND" : "FOLD", OreUiRichTooltip.Tone.secondary).build();
        }
        long nowMs = System.currentTimeMillis();
        for (SlotHit hit : slotHits) {
            if (hit.rect().contains(localX, localY)) {
                return buildSlotTooltip(hit.slot(), nowMs);
            }
        }
        return null;
    }

    private @Nullable OreUiRichTooltip buildSlotTooltip(RecipeDisplaySlot slot, long nowMs) {
        if (slot.isEmpty() || slot.content() == null) {
            return null;
        }
        RecipeContent content = slot.content();
        boolean output = slot.role() == RecipeDisplaySlot.SlotRole.output;
        return RecipeDisplayRenderer.buildSlotTooltip(slot, nowMs, output ? "OUTPUT" : "INPUT", b -> {
            if (!output) {
                String key = ExecutionOverlayContentHelper.recipeContentKey(content);
                OverlayMaterialRequirement req = cockpit.materialMap().get(key);
                if (req != null) {
                    b.keyValue(
                        CirrusLangs.Execution.Cockpit.matKvRequired.get(),
                        Component.literal(String.valueOf(req.required())),
                        OreUiRichTooltip.Tone.primary
                    );
                    b.keyValue(
                        CirrusLangs.Execution.Cockpit.matKvOwned.get(),
                        Component.literal(String.valueOf(req.available())),
                        OreUiRichTooltip.Tone.positive
                    );
                    if (req.missing() > 0L) {
                        b.keyValue(
                            CirrusLangs.Execution.Cockpit.matKvMissing.get(),
                            Component.literal(String.valueOf(req.missing())),
                            OreUiRichTooltip.Tone.warning
                        );
                    }
                }
            }
        });
    }

    @SuppressWarnings("unused")
    private @Nullable OreUiRichTooltip buildLegacySlotTooltip(RecipeContent content, boolean output) {
        if (content.isEmpty()) {
            return null;
        }
        String name = ExecutionOverlayContentHelper.label(content);
        var preview = RecipeContentSlotWidget.previewStack(content);
        OreUiRichTooltip.Builder b = OreUiRichTooltip.builder(name);
        if (preview != null) {
            b.icon(preview);
        }
        b.badge(output ? "OUTPUT" : "INPUT", output ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent);
        if (content.amount() > 0L) {
            b.keyValue(
                CirrusLangs.Execution.Cockpit.matKvRequired.get(),
                Component.literal("\u00d7" + content.amount()),
                OreUiRichTooltip.Tone.primary
            );
        }
        if (!output) {
            OverlayMaterialRequirement req = cockpit.materialRequirementFor(content);
            if (req != null) {
                b.keyValue(
                    CirrusLangs.Execution.Cockpit.matKvOwned.get(),
                    Component.literal(String.valueOf(req.available())),
                    OreUiRichTooltip.Tone.positive
                );
                if (req.missing() > 0L) {
                    b.keyValue(
                        CirrusLangs.Execution.Cockpit.matKvMissing.get(),
                        Component.literal(String.valueOf(req.missing())),
                        OreUiRichTooltip.Tone.warning
                    );
                }
            }
        }
        if (preview != null && preview.isItem()) {
            var loc = preview.kind().getLocation();
            if (loc != null) {
                b.subtitle(loc.toString());
            }
        }
        return b.build();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        int w = width();
        int targetH = collapsed ? headerH : effectiveExpandedHeight();
        float animatedH = smoothHeight.update(targetH, 18.0f);
        applyHeightPx(Math.round(animatedH));
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        CirrusPalette p = ExecutionCockpitTheme.palette(this);
        slotHits.clear();
        followRect = null;

        canvas.fill(0, 0, w, h, p.dockSurface());
        ExecutionCockpitTheme.drawSectionCardFrame(canvas, w, h, p);

        ExecutionStageModel.Stage stage = displayStage();
        boolean inspectingOverride = cockpit.isInspectingDifferentStage();

        // High-contrast OreUI section header with category icon and framed collapse chevron
        WorkbenchThemeMode mode = ExecutionCockpitTheme.mode(this);
        headerRect = new Rect(0, 0, w, headerH);
        boolean headerHov = headerRect.contains(mouseX, mouseY);
        int rightLimit = ExecutionCockpitTheme.drawSectionHeaderChrome(
            canvas,
            0,
            0,
            w,
            headerH,
            mode,
            p,
            p.focusRing(),
            CirrusTextures.Icon.Execution.Category.recipe,
            collapsed,
            headerHov,
            true
        );
        if (inspectingOverride) {
            Component followComp = CirrusLangs.Execution.Cockpit.spotlightFollow.get();
            int fw = ChromeText.width(canvas, followComp) + 10;
            followRect = new Rect(rightLimit - fw, (headerH - 14) / 2, fw, 14);
            boolean fHov = followRect.contains(mouseX, mouseY);
            OreUiPaint.selectedToggle(
                canvas,
                followRect.x(),
                followRect.y(),
                followRect.width(),
                followRect.height(),
                p,
                fHov
            );
            int ftw = ChromeText.width(canvas, followComp);
            ChromeText.draw(
                canvas,
                followComp,
                followRect.x() + Math.max(3, (followRect.width() - ftw) / 2),
                ChromeText.centeredY(followRect.y() + 1, followRect.height() - 1, canvas),
                OreUiPaint.selectedSoftTextColor(p)
            );
            rightLimit = followRect.x() - 4;
        }

        if (stage != null) {
            Component stationComp = stage.stationLabel();
            int sw = ChromeText.width(canvas, stationComp);
            if (rightLimit - sw - 8 > 95) {
                ChromeText.draw(
                    canvas,
                    stationComp,
                    rightLimit - sw - 2,
                    ChromeText.centeredY(0, headerH, canvas),
                    p.textMuted()
                );
                rightLimit -= sw + 8;
            }
        }

        Component headerTitle;
        if (stage == null) {
            headerTitle = CirrusLangs.Execution.Cockpit.spotlightTitle.get();
        } else if (inspectingOverride) {
            headerTitle = CirrusLangs.Execution.Cockpit.spotlightInspecting.get(stage.stageIndex() + 1).copy()
                    .append(Component.literal(" \u00b7 " + stage.title().getString()));
        } else {
            headerTitle = CirrusLangs.Execution.Cockpit.spotlightTitle.get().copy().append(
                Component.literal(" \u00b7 #" + (stage.stageIndex() + 1) + " " + stage.title().getString())
            );
        }
        int titleX = ExecutionCockpitTheme.sectionTitleX(0, true);
        ChromeText.drawFitted(
            canvas,
            headerTitle,
            titleX,
            ChromeText.centeredY(0, headerH, canvas),
            Math.max(24, rightLimit - titleX - 2),
            p.textPrimary()
        );

        if (h <= headerH + 4) {
            return;
        }

        int bodyY = headerH + 4;
        int bodyH = Math.max(0, h - bodyY - 4);
        if (stage == null || (stage.rawGridInputs().isEmpty() && stage.outputs().isEmpty())) {
            Component emptyMsg = CirrusLangs.Execution.Cockpit.spotlightNoGrid.get();
            int mw = ChromeText.width(canvas, emptyMsg);
            ChromeText.drawFitted(
                canvas,
                emptyMsg,
                Math.max(pad, (w - mw) / 2),
                ChromeText.centeredY(bodyY, bodyH, canvas),
                Math.max(24, w - pad * 2),
                p.textMuted()
            );
            return;
        }

        long nowMs = System.currentTimeMillis();
        RecipeDisplayLayout displayLayout = RecipeContentDisplay.resolve(
            stage.recipe(),
            null,
            stage.rawGridInputs(),
            stage.outputs()
        );
        boolean craftingGrid = displayLayout.hasSpatialGrid() || isCraftingGridStage(stage);
        int cols = displayLayout.gridCols() > 0 ? Math.min(3, displayLayout.gridCols()) : (craftingGrid ? 3 : 1);
        int rows = displayLayout.gridRows() > 0 ? Math.min(3, displayLayout.gridRows()) : (craftingGrid ? 3 : 1);

        int gridW = cols * slotStride + 1;
        int gridH = rows * slotStride + 1;
        int arrowW = 20;
        List<RecipeDisplaySlot> outSlots = displayLayout.outputSlots();
        int outCount = Math.min(2, outSlots.size());
        int outW = outCount > 0 ? outCount * slotStride + 4 : 0;
        int totalVisualW = gridW + arrowW + outW + 10;

        boolean hasSideMeta = w - pad * 2 - totalVisualW >= 68;
        int startX = hasSideMeta ? pad + 2 : Math.max(pad, (w - totalVisualW) / 2);
        int gridY = bodyY + Math.max(0, (bodyH - gridH) / 2);

        // Recessed OreUI crafting well behind the unified RecipeDisplayLayout grid
        OreUiPaint.searchField(canvas, startX - 2, gridY - 2, gridW + 4, gridH + 4, p, false);

        Map<String, OverlayMaterialRequirement> matMap = cockpit.materialMap();
        RecipeDisplayRenderer.SlotOverlayDecorator readinessDecorator = (c, slot, sx, sy, dim, pal) -> {
            if (slot.content() == null || slot.isEmpty()) {
                return;
            }
            String key = ExecutionOverlayContentHelper.recipeContentKey(slot.content());
            OverlayMaterialRequirement req = matMap.get(key);
            if (req != null) {
                int ringColor = req.missing() > 0L
                        ? OreUiPaint.withAlpha(pal.ruleHardBan(), 0.72f)
                        : OreUiPaint.withAlpha(pal.costS(), 0.50f);
                c.strokeRect(sx + 1, sy + 1, dim - 2, dim - 2, ringColor, 1);
            }
        };

        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                int sx = startX + col * slotStride;
                int sy = gridY + row * slotStride;
                RecipeDisplaySlot slot = displayLayout.inputSlotAt(idx);
                if (slot == null && idx < displayLayout.inputSlots().size() && !displayLayout.hasSpatialGrid()) {
                    slot = displayLayout.inputSlots().get(idx);
                }
                if (slot == null) {
                    slot = RecipeDisplaySlot.empty(idx, col, row, RecipeDisplaySlot.SlotRole.input);
                }
                RecipeDisplayRenderer.renderSlot(canvas, slot, sx, sy, slotSize, p, nowMs, partialTicks, readinessDecorator);
                if (slot.notEmpty()) {
                    slotHits.add(new SlotHit(new Rect(sx, sy, slotSize, slotSize), slot));
                }
            }
        }

        // Sleek OreUI arrow + batch multiplier label above it
        int arrowX = startX + gridW + 5;
        int midY = gridY + gridH / 2;
        OreUiRecipeGrid.drawRecipeArrow(canvas, arrowX, arrowX + arrowW - 2, midY, p, !stage.isCompleted());
        if (stage.times() > 1) {
            Component mult = Component.literal("\u00d7" + stage.times());
            int mw = ChromeText.width(canvas, mult);
            ChromeText.draw(canvas, mult, arrowX + Math.max(0, (arrowW - mw) / 2), midY - 12, p.focusRing());
        }

        // Concrete output slot(s) rendered via unified RecipeDisplayRenderer
        int outX = arrowX + arrowW + 4;
        int outY = midY - slotSize / 2;
        RecipeDisplayRenderer.SlotOverlayDecorator outputDecorator = (c, slot, sx, sy, dim, pal) -> c.strokeRect(sx + 1, sy + 1, dim - 2, dim - 2, OreUiPaint.withAlpha(pal.costS(), 0.65f), 1);
        for (int k = 0; k < outCount; k++) {
            RecipeDisplaySlot outSlot = outSlots.get(k);
            int sx = outX + k * (slotStride + 2);
            RecipeDisplayRenderer.renderSlot(canvas, outSlot, sx, outY, slotSize, p, nowMs, partialTicks, outputDecorator);
            if (outSlot.notEmpty()) {
                slotHits.add(new SlotHit(new Rect(sx, outY, slotSize, slotSize), outSlot));
            }
        }

        // Right-side stage meta readout when panel is wide enough
        if (hasSideMeta) {
            int metaX = outX + outW + 8;
            int metaW = Math.max(36, w - pad - metaX);
            int shortInputs = cockpit.countMissingInputsForStage(stage);
            boolean hasDeps = !stage.upstreamStages().isEmpty();
            Component phaseHint = stage.phaseHint();
            int metaTotalH = 12 + 11 + (hasDeps ? 11 : 0) + (phaseHint != null ? 11 : 0);
            int my = Math.max(gridY + 2, gridY + (gridH - metaTotalH) / 2);

            ChromeText.drawFitted(canvas, stage.title(), metaX, my, metaW, p.textPrimary());
            my += 12;

            Component readiness = shortInputs > 0
                    ? CirrusLangs.Execution.Cockpit.stageShort.get(shortInputs)
                    : CirrusLangs.Execution.Cockpit.stageReady.get();
            int readinessColor = shortInputs > 0 ? p.ruleHardBan() : p.costS();
            drawReadinessGlyph(canvas, metaX, my + 1, shortInputs == 0, readinessColor);
            ChromeText.drawFitted(
                canvas,
                readiness,
                metaX + 10,
                my,
                Math.max(16, metaW - 10),
                readinessColor
            );
            my += 12;

            if (hasDeps) {
                String deps = formatStageList(stage.upstreamStages());
                ChromeText.drawFitted(
                    canvas,
                    CirrusLangs.Execution.Cockpit.stageDeps.get(deps),
                    metaX,
                    my,
                    metaW,
                    p.textMuted()
                );
                my += 11;
            }
            if (phaseHint != null) {
                ChromeText.drawFitted(
                    canvas,
                    phaseHint,
                    metaX,
                    my,
                    metaW,
                    stage.status() == ExecutionStageModel.StageStatus.paused ? p.costH() : p.focusRing()
                );
            }
        }
    }

    private static void drawReadinessGlyph(SceneCanvas canvas, int x, int y, boolean ok, int color) {
        if (ok) {
            // Crisp 7x6 pixel checkmark (no background box)
            canvas.fill(x, y + 3, 1, 2, color);
            canvas.fill(x + 1, y + 4, 1, 2, color);
            canvas.fill(x + 2, y + 5, 1, 2, color);
            canvas.fill(x + 3, y + 4, 1, 2, color);
            canvas.fill(x + 4, y + 3, 1, 2, color);
            canvas.fill(x + 5, y + 2, 1, 2, color);
            canvas.fill(x + 6, y + 1, 1, 2, color);
        } else {
            // Crisp 7x7 warning exclamation mark (no background box)
            canvas.fill(x + 2, y, 2, 4, color);
            canvas.fill(x + 2, y + 5, 2, 2, color);
        }
    }

    private List<@Nullable RecipeContent> resolveConcreteGridSlots(ExecutionStageModel.Stage stage) {
        int rawRenderable = 0;
        for (RecipeContent c : stage.rawGridInputs()) {
            if (c.notEmpty() && ExecutionOverlayContentHelper.hasRenderableVisual(c)) {
                rawRenderable++;
            }
        }
        // Prefer exact 3x3 spatial input grid from RecipeActiveContext only when it has renderable slots matching this stage.
        RecipeActiveContext ctx = cockpit.activeRecipeContext();
        if (ctx != null
                && stage.recipe() != null
                && stage.recipe().equals(ctx.recipe())
                && ctx.displayInputGrid() != null
                && !ctx.displayInputGrid().isEmpty()
                && (!isVanillaCraftingRecipe(stage) || ctx.displayInputGrid().size() == 9)) {
            List<@Nullable RecipeContent> out = new ArrayList<>(ctx.displayInputGrid().size());
            int ctxRenderable = 0;
            for (ProcessNode.MaterialSlot slot : ctx.displayInputGrid()) {
                RecipeContent c = slot == null ? null : slot.content();
                if (c != null && c.notEmpty() && ExecutionOverlayContentHelper.hasRenderableVisual(c)) {
                    ctxRenderable++;
                }
                out.add(c);
            }
            if (ctxRenderable > 0 && ctxRenderable >= rawRenderable) {
                return out;
            }
        }
        var stageRecipe = stage.recipe();
        if (stageRecipe != null && isVanillaCraftingRecipe(stage)) {
            ArrayList<InputBinding> bindings = new ArrayList<>();
            for (RecipeContent c : stage.rawGridInputs()) {
                if (c instanceof InputContent ic && ic.notEmpty()) {
                    bindings.add(new InputBinding(ic, Math.max(1L, ic.amount())));
                }
            }
            List<ProcessNode.MaterialSlot> previewSlots = !bindings.isEmpty()
                    ? ExecutionRecipeTooltipPreview.previewInputSlots(stageRecipe, Lists.immutable.ofAll(bindings))
                    : ExecutionRecipeTooltipPreview.previewInputSlots(stageRecipe, stageRecipe.resolve(), null);
            if (!previewSlots.isEmpty()) {
                List<@Nullable RecipeContent> grid = new ArrayList<>(previewSlots.size());
                for (ProcessNode.MaterialSlot ps : previewSlots) {
                    grid.add(ps == null ? null : ps.content());
                }
                return grid;
            }
        }
        List<@Nullable RecipeContent> raw = new ArrayList<>(stage.rawGridInputs().size());
        raw.addAll(stage.rawGridInputs());
        return raw;
    }

    private static String formatStageList(List<Integer> stageIndices) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stageIndices.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('#').append(stageIndices.get(i) + 1);
        }
        return sb.toString();
    }
}
