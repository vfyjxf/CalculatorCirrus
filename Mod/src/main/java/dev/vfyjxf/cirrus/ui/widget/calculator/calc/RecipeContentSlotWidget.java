package dev.vfyjxf.cirrus.ui.widget.calculator.calc;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cirrus.util.NumberUtils;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

/**
 * Renders recipe content inside a slot without flattening it into stack variants.
 */
public class RecipeContentSlotWidget extends Widget implements OreUiTooltipProvider {

    public static final int slotSize = 18;
    private static final int slotBorder = 1;
    private static final int contentSize = 16;
    private static final int cycleInterval = 20;

    private final RecipeContent content;
    private int tickCounter;
    private int lastVisualIndex = -1;
    private boolean slotBackground;
    private boolean decorated;

    public RecipeContentSlotWidget(RecipeContent content) {
        this.content = content == null ? RecipeContent.empty() : content;
        useStyle(sizeOf(slotSize, slotSize));
        updateTooltip();

        onMouseEnter((mouseX, mouseY, context) -> {
            if (CirrusUiTheme.shellContext(this) == null) {
                scene().setHoverTooltip(tooltip());
            }
        });
        onMouseLeave((mouseX, mouseY, context) -> {
            if (CirrusUiTheme.shellContext(this) == null) {
                scene().setHoverTooltip(Tooltip.create());
            }
        });
    }

    @Override
    public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
        if (CirrusUiTheme.shellContext(this) != null) {
            return null;
        }
        return super.hoverTooltip(mouseX, mouseY);
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (content.isEmpty()) {
            return null;
        }
        return richTooltipFor(content, null);
    }

    public static @Nullable ContentStack<?, ?> previewStack(@Nullable RecipeContent content) {
        int visualIdx = content == null ? 0 : ExecutionOverlayContentHelper.currentVisualIndex(content);
        return previewStack(content, visualIdx);
    }

    public static @Nullable ContentStack<?, ?> previewStack(@Nullable RecipeContent content, int visualIndex) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        if (content instanceof ToolUsageContent tool) {
            return previewStack(tool.ingredient(), visualIndex);
        }
        if (content instanceof StackContent<?, ?> stackContent) {
            ContentStack<?, ?> stack = stackContent.content();
            return stack.isEmpty() ? null : stack;
        }
        if (content instanceof StackListContent listContent && !listContent.stacks().isEmpty()) {
            int idx = Math.floorMod(visualIndex, listContent.stacks().size());
            ContentStack<?, ?> stack = listContent.stacks().get(idx);
            if (!stack.isEmpty()) {
                return stack;
            }
        }
        if (content instanceof TypedStackListContent<?, ?> typedList && !typedList.stacks().isEmpty()) {
            int idx = Math.floorMod(visualIndex, typedList.stacks().size());
            ContentStack<?, ?> stack = typedList.stacks().get(idx);
            if (!stack.isEmpty()) {
                return stack;
            }
        }
        TooltipStack<?> tipStack = ExecutionOverlayContentHelper.tooltipStack(content, visualIndex);
        if (tipStack != null && tipStack.value() instanceof ItemStack itemStack && !itemStack.isEmpty()) {
            return ContentStack.fromContent(itemStack.getItem(), Math.max(1L, itemStack.getCount()));
        }
        return null;
    }

    public static @Nullable OreUiRichTooltip richTooltipFor(
        @Nullable RecipeContent content,
        @Nullable String roleBadge
    ) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        if (content instanceof DurabilityContent durability) {
            return durabilityRichTooltip(durability, roleBadge);
        }
        String name = ExecutionOverlayContentHelper.label(content);
        ContentStack<?, ?> stack = previewStack(content);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(name);
        if (stack != null) {
            builder.icon(stack);
        }
        if (roleBadge != null && !roleBadge.isBlank()) {
            OreUiRichTooltip.Tone tone = "OUTPUT".equalsIgnoreCase(roleBadge)
                    ? OreUiRichTooltip.Tone.positive
                    : OreUiRichTooltip.Tone.accent;
            builder.badge(roleBadge, tone);
        }
        if (content instanceof ValueContent<?> val) {
            builder.keyValue("Amount", NumberUtils.toSuffix(val.amount()), OreUiRichTooltip.Tone.costK);
        } else if (content.amount() > 0L) {
            builder.keyValue(
                "Amount",
                "\u00d7" + NumberUtils.toSuffix(content.amount()),
                OreUiRichTooltip.Tone.primary
            );
        }
        if (content.chance() < 0.999f) {
            int pct = Math.max(1, Math.round(content.chance() * 100f));
            builder.keyValue("Chance", pct + "%", OreUiRichTooltip.Tone.costC);
        }
        if (content instanceof TagStackContent<?> tagContent) {
            builder.keyValue("Tag", "#" + tagContent.tagKey().location(), OreUiRichTooltip.Tone.secondary);
        } else if (content instanceof StackListContent listContent && listContent.stacks().size() > 1) {
            builder.keyValue("Alternatives", listContent.stacks().size() + " items", OreUiRichTooltip.Tone.secondary);
        } else if (content instanceof TypedStackListContent<?, ?> typedList && typedList.stacks().size() > 1) {
            builder.keyValue("Alternatives", typedList.stacks().size() + " items", OreUiRichTooltip.Tone.secondary);
        }
        if (stack != null && stack.isItem()) {
            var location = stack.kind().getLocation();
            if (location != null) {
                builder.subtitle(location.toString());
            }
        }
        return builder.build();
    }

    private static OreUiRichTooltip durabilityRichTooltip(
        DurabilityContent durability,
        @Nullable String roleBadge
    ) {
        RecipeContent underlying = durability.ingredient();
        String baseName = ExecutionOverlayContentHelper.label(underlying);
        ContentStack<?, ?> stack = previewStack(underlying);
        OreUiRichTooltip.Tone durTone = durability.consumesWholeTool()
                ? OreUiRichTooltip.Tone.danger
                : OreUiRichTooltip.Tone.warning;
        String durBadge = "-" + durability.durabilityCost() + " DUR";
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(baseName)
                .badge(roleBadge == null || roleBadge.isBlank() ? durBadge : roleBadge + " " + durBadge, durTone);
        if (stack != null) {
            builder.icon(stack);
            if (stack.isItem()) {
                var location = stack.kind().getLocation();
                if (location != null) {
                    builder.subtitle(location.toString());
                }
            }
        }
        builder.keyValue(
            CirrusLangs.Content.durabilityCost.component().getString(),
            "-" + durability.durabilityCost() + " / craft",
            durTone
        );
        int maxDur = durability.maxDurability();
        if (maxDur > 0) {
            builder.keyValue(
                "Tool Life",
                durability.usesPerTool() + " crafts / tool (" + maxDur + " max)",
                OreUiRichTooltip.Tone.secondary
            );
        }
        if (durability.amount() > 1L) {
            builder.keyValue(
                "Tools Required",
                "\u00d7" + NumberUtils.toSuffix(durability.amount()),
                OreUiRichTooltip.Tone.primary
            );
        }
        if (underlying instanceof TagStackContent<?> tagContent) {
            builder.keyValue("Tag", "#" + tagContent.tagKey().location(), OreUiRichTooltip.Tone.secondary);
        } else if (underlying instanceof StackListContent listContent && listContent.stacks().size() > 1) {
            builder.keyValue("Alternatives", listContent.stacks().size() + " items", OreUiRichTooltip.Tone.secondary);
        } else if (underlying instanceof TypedStackListContent<?, ?> typedList && typedList.stacks().size() > 1) {
            builder.keyValue("Alternatives", typedList.stacks().size() + " items", OreUiRichTooltip.Tone.secondary);
        }
        builder.footer(CirrusLangs.Content.durabilityCostDesc.component(durability.durabilityCost()).getString());
        return builder.build();
    }

    public RecipeContentSlotWidget slotBackground() {
        this.slotBackground = true;
        return this;
    }

    public RecipeContentSlotWidget decorated() {
        this.decorated = true;
        return this;
    }

    public boolean drawsSlotBackground() {
        return slotBackground;
    }

    public boolean rendersDecoratedContent() {
        return decorated;
    }

    @Override
    public void tick() {
        super.tick();
        int count = visualCount();
        if (count > 1) {
            tickCounter++;
            if (currentVisualIndex(count) != lastVisualIndex) {
                updateTooltip();
            }
        }
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
        if (slotBackground) {
            canvas.texture(CirrusUiTheme.textures(this).slotBase(), 0, 0, width(), height());
        }
        if (content == RecipeContent.empty()) {
            return;
        }
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.slotList,
            PresentationSide.neutral,
            false,
            content.amount(),
            content.chance()
        );
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, ctx);
        ContentPresentation.SurfaceRenderer surfaceRenderer = presentation.surfaceRenderer();
        if (surfaceRenderer != null) {
            surfaceRenderer.render(canvas, content, 0, 0, width(), height(), ctx, hovered(), partialTicks);
            if (presentation.hasOverlays()) {
                ContentRenderBatch.render(
                    canvas,
                    partialTicks,
                    batch -> presentation.submitOverlays(
                        batch,
                        content,
                        slotBorder,
                        slotBorder,
                        contentSize,
                        contentSize,
                        ctx,
                        hovered()
                    )
                );
            }
            if (decorated && !presentation.managesAmountOverlay() && content.amount() > 0L) {
                OreUiSlotAmount.drawInSlot(canvas, 0, 0, width(), content.amount(), CirrusUiTheme.palette(this));
            }
            renderHoverHighlight(canvas);
            return;
        }
        int count = visualCount();
        int visualIndex = count > 0 ? currentVisualIndex(count) : 0;
        if (count > 0 || presentation.hasOverlays()) {
            ContentRenderBatch.render(canvas, partialTicks, batch -> {
                if (count > 0) {
                    batch.submitRecipeContent(
                        content,
                        visualIndex,
                        slotBorder,
                        slotBorder,
                        contentSize,
                        contentSize,
                        RenderOptions.baseOnly
                    );
                }
                if (presentation.hasOverlays()) {
                    presentation.submitOverlays(
                        batch,
                        content,
                        slotBorder,
                        slotBorder,
                        contentSize,
                        contentSize,
                        ctx,
                        hovered()
                    );
                }
            });
            if (decorated && !presentation.managesAmountOverlay() && content.amount() > 1L) {
                OreUiSlotAmount.drawInSlot(canvas, 0, 0, width(), content.amount(), CirrusUiTheme.palette(this));
            }
        }
        renderHoverHighlight(canvas);
    }

    private void renderHoverHighlight(SceneCanvas canvas) {
        if (!hovered()) {
            return;
        }
        CirrusPalette p = CirrusUiTheme.palette(this);
        int w = width();
        int h = height();
        if (w <= 2 || h <= 2) {
            return;
        }
        canvas.fill(1, 1, w - 2, h - 2, OreUiPaint.withAlpha(p.focusRing(), 0.16f));
        canvas.strokeRect(0, 0, w, h, p.focusRing(), 1);
    }

    private void updateTooltip() {
        if (content == RecipeContent.empty()) {
            setTooltip(Tooltip.create());
            return;
        }
        int count = visualCount();
        int visualIndex = count > 0 ? currentVisualIndex(count) : 0;
        PresentationContext ctx = PresentationContext.of(
            DisplaySurface.slotList,
            PresentationSide.neutral,
            false,
            content.amount(),
            content.chance()
        );
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, ctx);
        Tooltip tooltip = presentation.resolveTooltip(content, ctx, () -> {
            if (count <= 0) {
                return null;
            }
            try {
                return renderer().tooltip(content, visualIndex, TooltipContext.create());
            } catch (RuntimeException ignored) {
                return null;
            }
        });
        setTooltip(tooltip == null ? Tooltip.create() : tooltip);
        lastVisualIndex = visualIndex;
    }

    private int visualCount() {
        if (content.isEmpty()) {
            return 0;
        }
        try {
            return renderer().visualCount(content);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private int currentVisualIndex(int visualCount) {
        if (visualCount <= 1) {
            return 0;
        }
        return (tickCounter / cycleInterval) % visualCount;
    }

    @SuppressWarnings("unchecked")
    private RecipeContentRenderer<RecipeContent> renderer() {
        return (RecipeContentRenderer<RecipeContent>) RecipeContentRenderer.getRenderer(content);
    }
}
