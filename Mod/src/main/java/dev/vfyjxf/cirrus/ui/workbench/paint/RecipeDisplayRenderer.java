package dev.vfyjxf.cirrus.ui.workbench.paint;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplaySlot;
import dev.vfyjxf.cirrus.internal.integration.jei.JeiPlanBookmarkBridge;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.RecipeContentRichTooltips;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Unified OreUI slot renderer and interactive rich tooltip builder backed by {@link RecipeDisplaySlot}.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Single count badge using Scheme 6 dual-adaptive ink (never double-drawn with vanilla item decorations)</li>
 *   <li>JEI-style synchronized tag / candidate cycling using a shared global 1000ms clock</li>
 *   <li>Native interactive OreUI {@link OreUiRichTooltip.Block.ItemGrid} for Tag &amp; List slots
 *       (hold Shift to pin, scroll, inspect sub-tooltips, click any candidate to view recipes)</li>
 *   <li>Extensible per-slot overlay &amp; tooltip hooks for Execution vs. Database/Projection differences</li>
 * </ul>
 */
public final class RecipeDisplayRenderer {

    @FunctionalInterface
    public interface SlotOverlayDecorator {
        void decorate(SceneCanvas canvas, RecipeDisplaySlot slot, int x, int y, int slotSize, CirrusPalette palette);
    }

    private RecipeDisplayRenderer() {}

    /**
     * Renders a single {@link RecipeDisplaySlot} using OreUI chrome, synchronized candidate cycling,
     * single unified Scheme 6 count badge, and optional caller-specific overlay decoration.
     */
    public static void renderSlot(
        SceneCanvas canvas,
        RecipeDisplaySlot slot,
        int x,
        int y,
        int slotSize,
        CirrusPalette palette,
        long nowMs,
        float partialTicks,
        @Nullable SlotOverlayDecorator overlayDecorator
    ) {
        OreUiPaint.slot(canvas, x, y, slotSize, palette);
        RecipeContent content = slot.content();
        if (content == null || content == RecipeContent.empty()) {
            return;
        }
        int iconSize = Math.max(8, slotSize - 2);
        int pad = Math.max(1, (slotSize - iconSize) / 2);
        int visualIndex = slot.currentVisualIndex(nowMs);
        PresentationSide side = slot.role() == RecipeDisplaySlot.SlotRole.output
                ? PresentationSide.output
                : PresentationSide.input;
        boolean catalyst = slot.role() == RecipeDisplaySlot.SlotRole.catalyst;
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.recipePreview,
            side,
            catalyst,
            slot.amount(),
            content.chance()
        );
        ContentPresentation presentation = ContentPresentationRenderer.renderOnCanvas(
            canvas,
            content,
            visualIndex,
            x + pad,
            y + pad,
            iconSize,
            iconSize,
            ctx,
            false,
            partialTicks
        );

        // Single unified Scheme 6 count badge (never double-drawn, skipped when overlays manage amount!)
        if (!presentation.managesAmountOverlay()) {
            ContentStack<?, ?> activeForAmount = RecipeContentSlotWidget.previewStack(content, visualIndex);
            boolean isFluidSlot = WorkbenchFormatters.isFluid(activeForAmount);
            if (slot.amount() > 1L || (isFluidSlot && slot.amount() > 0L)) {
                OreUiSlotAmount.drawInSlot(canvas, activeForAmount, x, y, slotSize, slot.amount(), palette);
            }
        }

        if (overlayDecorator != null) {
            overlayDecorator.decorate(canvas, slot, x, y, slotSize, palette);
        }
    }

    /**
     * Renders ONLY the base item/fluid visual at the exact synchronized {@code visualIndex}
     * without drawing vanilla item count decorations.
     */
    public static void renderBaseContentAt(
        SceneCanvas canvas,
        RecipeContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        float partialTicks
    ) {
        if (!ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
            return;
        }
        ContentRenderBatch.render(
            canvas,
            partialTicks,
            batch -> batch.submitRecipeContent(content, visualIndex, x, y, width, height, RenderOptions.baseOnly)
        );
    }

    /**
     * Expands a {@link RecipeContent} (including {@code TagStackContent}, {@code StackListContent},
     * {@code TypedStackListContent}, or {@code DurabilityContent}) into concrete candidate {@link ContentStack}s
     * for interactive OreUI tooltip grids.
     */
    public static List<ContentStack<?, ?>> expandCandidateStacks(@Nullable RecipeContent content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        if (content instanceof ToolUsageContent tool) {
            return expandCandidateStacks(tool.ingredient());
        }
        if (content instanceof StackContent<?, ?> stackContent) {
            ContentStack<?, ?> stack = stackContent.content();
            return stack.isEmpty() ? List.of() : List.of(stack.normalize());
        }
        if (content instanceof StackListContent listContent) {
            List<ContentStack<?, ?>> out = new ArrayList<>(listContent.stacks().size());
            for (ContentStack<?, ?> stack : listContent.stacks()) {
                if (!stack.isEmpty()) {
                    out.add(stack.normalize());
                }
            }
            return List.copyOf(out);
        }
        if (content instanceof TypedStackListContent<?, ?> typedList) {
            List<ContentStack<?, ?>> out = new ArrayList<>(typedList.stacks().size());
            for (ContentStack<?, ?> stack : typedList.stacks()) {
                if (!stack.isEmpty()) {
                    out.add(stack.normalize());
                }
            }
            return List.copyOf(out);
        }
        if (content instanceof InputContent input && input.isEnumerable()) {
            List<ContentStack<?, ?>> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            try {
                for (ContentVariant variant : input.enumerate()) {
                    ContentStack<?, ?> stack = null;
                    if (variant instanceof ContentStack<?, ?> cs && cs.notEmpty()) {
                        stack = cs.normalize();
                    } else if (variant instanceof ContentKind<?> kind && kind.notEmpty()) {
                        Object raw = kind.value();
                        if (raw instanceof Item item) {
                            stack = ContentStack.fromContent(item, 1L);
                        }
                    }
                    if (stack != null && !stack.isEmpty()) {
                        String key = stack.kind().getLocation() == null
                                ? stack.toString()
                                : stack.kind().getLocation().toString();
                        if (seen.add(key)) {
                            out.add(stack);
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Headless fallback
            }
            if (!out.isEmpty()) {
                return List.copyOf(out);
            }
        }
        ContentStack<?, ?> single = RecipeContentSlotWidget.previewStack(content, 0);
        return single == null || single.isEmpty() ? List.of() : List.of(single.normalize());
    }

    /**
     * Builds a unified interactive {@link OreUiRichTooltip} for a {@link RecipeDisplaySlot}.
     * When the slot is Tag-backed or has multiple candidates, embeds a Shift-pinnable interactive
     * {@link OreUiRichTooltip.Block.ItemGrid} matching Cirrus's OreUI design language.
     */
    public static @Nullable OreUiRichTooltip buildSlotTooltip(
        RecipeDisplaySlot slot,
        long nowMs,
        @Nullable String roleBadge,
        @Nullable Consumer<OreUiRichTooltip.Builder> extraDetails
    ) {
        return buildSlotTooltip(slot, nowMs, roleBadge, extraDetails, null);
    }

    public static @Nullable OreUiRichTooltip buildSlotTooltip(
        RecipeDisplaySlot slot,
        long nowMs,
        @Nullable String roleBadge,
        @Nullable Consumer<OreUiRichTooltip.Builder> extraDetails,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        if (slot.isEmpty()) {
            return null;
        }
        RecipeContent content = slot.content();
        if (content == null || content.isEmpty()) {
            return null;
        }
        if (!(content instanceof ValueContent<?>)) {
            return RecipeContentRichTooltips.build(
                content,
                roleBadge,
                slot.amount(),
                nowMs,
                extraDetails,
                onCandidateClick
            );
        }
        List<ContentStack<?, ?>> candidates = expandCandidateStacks(content);
        int activeIdx = candidates.isEmpty()
                ? 0
                : RecipeDisplaySlot.synchronizedVisualIndex(candidates.size(), nowMs);
        ContentStack<?, ?> preview = candidates.isEmpty()
                ? RecipeContentSlotWidget.previewStack(content, slot.currentVisualIndex(nowMs))
                : candidates.get(activeIdx);
        return buildCandidateTooltip(
            preview,
            candidates,
            activeIdx,
            slot.tagDisplayLabel(),
            slot.amount(),
            roleBadge,
            slot.role() == RecipeDisplaySlot.SlotRole.output ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent,
            ExecutionOverlayContentHelper.label(content),
            extraDetails,
            onCandidateClick
        );
    }

    /**
     * Builds a native interactive OreUI tooltip for any single or multi-candidate ingredient slot
     * (shared by {@code ExecutionActiveRecipeWidget}, {@code ProjectionRecipeViewWidget}, and {@code JeiRecipePreviewWidget}).
     */
    public static OreUiRichTooltip buildCandidateTooltip(
        @Nullable ContentStack<?, ?> activeStack,
        List<ContentStack<?, ?>> candidates,
        int activeIndex,
        @Nullable String tagLabel,
        long amount,
        @Nullable String roleBadge,
        OreUiRichTooltip.Tone badgeTone,
        String fallbackTitle,
        @Nullable Consumer<OreUiRichTooltip.Builder> extraDetails,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        String title = displayNameOf(activeStack, fallbackTitle);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title);
        if (activeStack != null && !activeStack.isEmpty()) {
            builder.icon(activeStack);
            var loc = activeStack.kind().getLocation();
            if (loc != null) {
                builder.subtitle(loc.toString());
            }
        }
        if (roleBadge != null && !roleBadge.isBlank()) {
            builder.badge(roleBadge, badgeTone);
        }

        if (tagLabel != null && !tagLabel.isBlank()) {
            builder.ruleHeader(
                CirrusTextures.Icon.ContentBadge.tag,
                CirrusLangs.Content.tagTitle.component(),
                Component.literal(tagLabel),
                OreUiRichTooltip.Tone.accent
            );
            builder.text(
                CirrusLangs.Content.tagDesc.component(),
                OreUiRichTooltip.Tone.secondary
            );
        } else if (candidates.size() > 1) {
            builder.ruleHeader(
                CirrusTextures.Icon.ContentBadge.multi,
                CirrusLangs.Content.alternativesTitle.component(),
                null,
                OreUiRichTooltip.Tone.accent
            );
            builder.text(
                CirrusLangs.Content.alternativesDesc.component(),
                OreUiRichTooltip.Tone.secondary
            );
        }

        boolean fluid = WorkbenchFormatters.isFluid(activeStack);
        if (amount > 1L || (fluid && amount > 0L)) {
            builder.keyValue(
                fluid ? Component.translatable("cirrus.ui.workbench.flow.sub.amount") : Component.literal("\u00d7"),
                Component.literal(fluid ? WorkbenchFormatters.formatFluidDetailed(amount) : OreUiSlotAmount.format(amount)),
                fluid ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.primary
            );
        }

        if (extraDetails != null) {
            extraDetails.accept(builder);
        }

        if (candidates.size() > 1) {
            int clampedActive = Math.floorMod(Math.max(0, activeIndex), candidates.size());
            List<ContentStack<?, ?>> snapshot = List.copyOf(candidates);
            Consumer<ContentStack<?, ?>> clickHandler = onCandidateClick != null
                    ? onCandidateClick
                    : RecipeDisplayRenderer::defaultCandidateClickAction;
            OreUiRichTooltip.GridInteraction interaction = new OreUiRichTooltip.GridInteraction() {
                @Override
                public OreUiRichTooltip tooltipForItem(int index, ContentStack<?, ?> item) {
                    return buildCandidateSubTooltip(item, index, snapshot.size(), index == clampedActive, tagLabel);
                }

                @Override
                public void onItemClick(int index, ContentStack<?, ?> item) {
                    clickHandler.accept(item);
                }

                @Override
                public void onItemClick(int index, ContentStack<?, ?> item, int button) {
                    if (button == 1) {
                        defaultCandidateUsesAction(item);
                    } else {
                        clickHandler.accept(item);
                    }
                }

                @Override
                public Component pinnedFooterHint(boolean scrollable) {
                    return Component.translatable(
                        scrollable
                                ? "cirrus.ui.workbench.tooltip.pinned_scroll_recipe"
                                : "cirrus.ui.workbench.tooltip.pinned_recipe"
                    );
                }
            };
            builder.itemGrid(null, snapshot, 8, 4, clampedActive, interaction);
            builder.pinnable(true);
            builder.footer(Component.translatable("cirrus.ui.workbench.recipe.pin_candidates_footer"));
        }

        return builder.build();
    }

    /**
     * Per-slot OreUI sub-tooltip shown when hovering an individual candidate inside a Shift-pinned grid.
     */
    public static OreUiRichTooltip buildCandidateSubTooltip(
        ContentStack<?, ?> item,
        int index,
        int totalCount,
        boolean activeInCycle,
        @Nullable String tagLabel
    ) {
        return RecipeContentRichTooltips.buildCandidateSubTooltip(
            item,
            activeInCycle,
            "EXCLUDED".equalsIgnoreCase(tagLabel),
            "EXCLUDED".equalsIgnoreCase(tagLabel) ? null : tagLabel
        );
    }

    public static void defaultCandidateClickAction(ContentStack<?, ?> item) {
        if (item == null || item.isEmpty()) {
            return;
        }
        try {
            StackKey key = StackKey.of(item);
            JeiPlanBookmarkBridge.showRecipesFor(key);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless / no-JEI fallback
        }
    }

    public static void defaultCandidateUsesAction(ContentStack<?, ?> item) {
        if (item == null || item.isEmpty()) {
            return;
        }
        try {
            StackKey key = StackKey.of(item);
            JeiPlanBookmarkBridge.showUsesFor(key);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless / no-JEI fallback
        }
    }

    private static String displayNameOf(@Nullable ContentStack<?, ?> stack, String fallback) {
        if (stack != null && stack.value() instanceof ItemStack itemStack && !itemStack.isEmpty()) {
            return itemStack.getHoverName().getString();
        }
        return fallback;
    }
}
