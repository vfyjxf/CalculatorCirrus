package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Resolved UI presentation decision for a single content entry: its visual group, declarative
 * layout sizing/zone, optional full-cell custom surface renderer, composable batched overlays,
 * optional tooltip provider, composable tooltip augmenters, and whether overlays already manage
 * slot amount rendering.
 *
 * <p>When {@link #surfaceRenderer} is {@code null}, the host layout renders the standard cell
 * frame, delegates base visual submission to {@link RecipeContentRenderer#submit}, and then
 * submits every {@link OverlayRenderer} in {@link #overlays} into the same {@link ContentRenderBatch}.
 */
public record ContentPresentation(
    PresentationGroup group,
    LayoutSpec layout,
    @Nullable SurfaceRenderer surfaceRenderer,
    @Nullable TooltipProvider tooltipProvider,
    List<OverlayRenderer> overlays,
    List<TooltipAugmenter> tooltipAugmenters,
    boolean managesAmountOverlay
) {

    public ContentPresentation {
        group = Objects.requireNonNull(group, "group");
        layout = Objects.requireNonNull(layout, "layout");
        overlays = overlays == null || overlays.isEmpty() ? List.of() : List.copyOf(overlays);
        tooltipAugmenters = tooltipAugmenters == null || tooltipAugmenters.isEmpty()
                ? List.of()
                : List.copyOf(tooltipAugmenters);
    }

    public ContentPresentation(
        PresentationGroup group,
        LayoutSpec layout,
        @Nullable SurfaceRenderer surfaceRenderer,
        @Nullable TooltipProvider tooltipProvider
    ) {
        this(group, layout, surfaceRenderer, tooltipProvider, List.of(), List.of(), false);
    }

    public static ContentPresentation of(PresentationGroup group, LayoutSpec layout) {
        return new ContentPresentation(group, layout, null, null, List.of(), List.of(), false);
    }

    public static ContentPresentation standardSlot(PresentationGroup group) {
        return new ContentPresentation(group, LayoutSpec.standardSlot(), null, null, List.of(), List.of(), false);
    }

    public ContentPresentation withGroup(PresentationGroup newGroup) {
        return new ContentPresentation(
            newGroup,
            layout,
            surfaceRenderer,
            tooltipProvider,
            overlays,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withLayout(LayoutSpec newLayout) {
        return new ContentPresentation(
            group,
            newLayout,
            surfaceRenderer,
            tooltipProvider,
            overlays,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withSurfaceRenderer(@Nullable SurfaceRenderer renderer) {
        return new ContentPresentation(
            group,
            layout,
            renderer,
            tooltipProvider,
            overlays,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withTooltipProvider(@Nullable TooltipProvider provider) {
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            provider,
            overlays,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withOverlay(OverlayRenderer overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (overlays.isEmpty()) {
            return new ContentPresentation(
                group,
                layout,
                surfaceRenderer,
                tooltipProvider,
                List.of(overlay),
                tooltipAugmenters,
                managesAmountOverlay
            );
        }
        ArrayList<OverlayRenderer> merged = new ArrayList<>(overlays.size() + 1);
        merged.addAll(overlays);
        merged.add(overlay);
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            tooltipProvider,
            merged,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withOverlays(List<OverlayRenderer> additionalOverlays) {
        if (additionalOverlays == null || additionalOverlays.isEmpty()) {
            return this;
        }
        if (overlays.isEmpty()) {
            return new ContentPresentation(
                group,
                layout,
                surfaceRenderer,
                tooltipProvider,
                additionalOverlays,
                tooltipAugmenters,
                managesAmountOverlay
            );
        }
        ArrayList<OverlayRenderer> merged = new ArrayList<>(overlays.size() + additionalOverlays.size());
        merged.addAll(overlays);
        merged.addAll(additionalOverlays);
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            tooltipProvider,
            merged,
            tooltipAugmenters,
            managesAmountOverlay
        );
    }

    public ContentPresentation withTooltipAugmenter(TooltipAugmenter augmenter) {
        Objects.requireNonNull(augmenter, "augmenter");
        if (tooltipAugmenters.isEmpty()) {
            return new ContentPresentation(
                group,
                layout,
                surfaceRenderer,
                tooltipProvider,
                overlays,
                List.of(augmenter),
                managesAmountOverlay
            );
        }
        ArrayList<TooltipAugmenter> merged = new ArrayList<>(tooltipAugmenters.size() + 1);
        merged.addAll(tooltipAugmenters);
        merged.add(augmenter);
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            tooltipProvider,
            overlays,
            merged,
            managesAmountOverlay
        );
    }

    public ContentPresentation withTooltipAugmenters(List<TooltipAugmenter> additionalAugmenters) {
        if (additionalAugmenters == null || additionalAugmenters.isEmpty()) {
            return this;
        }
        if (tooltipAugmenters.isEmpty()) {
            return new ContentPresentation(
                group,
                layout,
                surfaceRenderer,
                tooltipProvider,
                overlays,
                additionalAugmenters,
                managesAmountOverlay
            );
        }
        ArrayList<TooltipAugmenter> merged = new ArrayList<>(tooltipAugmenters.size() + additionalAugmenters.size());
        merged.addAll(tooltipAugmenters);
        merged.addAll(additionalAugmenters);
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            tooltipProvider,
            overlays,
            merged,
            managesAmountOverlay
        );
    }

    public ContentPresentation withManagesAmountOverlay(boolean manages) {
        if (this.managesAmountOverlay == manages) {
            return this;
        }
        return new ContentPresentation(
            group,
            layout,
            surfaceRenderer,
            tooltipProvider,
            overlays,
            tooltipAugmenters,
            manages
        );
    }

    public boolean hasOverlays() {
        return !overlays.isEmpty();
    }

    public boolean hasTooltipCustomization() {
        return tooltipProvider != null || !tooltipAugmenters.isEmpty();
    }

    /**
     * Submits all registered composable overlays into {@code batch} in registration order.
     */
    public void submitOverlays(
        ContentRenderBatch batch,
        RecipeContent content,
        int x,
        int y,
        int width,
        int height,
        PresentationContext context,
        boolean hovered
    ) {
        if (overlays.isEmpty()) {
            return;
        }
        for (OverlayRenderer overlay : overlays) {
            overlay.submit(batch, content, x, y, width, height, context, hovered);
        }
    }

    /**
     * Resolves the final tooltip by combining either {@link #tooltipProvider} or the lazily supplied
     * base tooltip with every {@link TooltipAugmenter} in order.
     */
    public @Nullable Tooltip resolveTooltip(
        RecipeContent content,
        PresentationContext context,
        @Nullable Supplier<@Nullable Tooltip> baseTooltipSupplier
    ) {
        Tooltip tooltip = tooltipProvider != null
                ? tooltipProvider.tooltip(content, context)
                : (baseTooltipSupplier == null ? null : baseTooltipSupplier.get());
        if (tooltipAugmenters.isEmpty()) {
            return tooltip;
        }
        if (tooltip == null) {
            tooltip = Tooltip.create();
        }
        for (TooltipAugmenter augmenter : tooltipAugmenters) {
            augmenter.augment(tooltip, content, context);
        }
        return tooltip;
    }

    @FunctionalInterface
    public interface SurfaceRenderer {
        void render(
            SceneCanvas canvas,
            RecipeContent content,
            int x,
            int y,
            int width,
            int height,
            PresentationContext context,
            boolean hovered,
            float partialTicks
        );
    }

    /**
     * Composable, batch-native decoration layer rendered alongside the base content visual
     * (may contribute to {@link dev.vfyjxf.cirrus.api.content.render.RenderPass#underlay},
     * {@link dev.vfyjxf.cirrus.api.content.render.RenderPass#overlay}, and
     * {@link dev.vfyjxf.cirrus.api.content.render.RenderPass#text} without forcing a flush).
     */
    @FunctionalInterface
    public interface OverlayRenderer {
        void submit(
            ContentRenderBatch batch,
            RecipeContent content,
            int x,
            int y,
            int width,
            int height,
            PresentationContext context,
            boolean hovered
        );
    }

    @FunctionalInterface
    public interface TooltipProvider {
        @Nullable
        Tooltip tooltip(RecipeContent content, PresentationContext context);
    }

    /**
     * Composable tooltip decorator that appends semantic metadata (tag id, alternatives count,
     * durability/energy cost, fluid container requirements, component predicates, etc.) onto an
     * existing tooltip.
     */
    @FunctionalInterface
    public interface TooltipAugmenter {
        void augment(Tooltip tooltip, RecipeContent content, PresentationContext context);
    }
}
