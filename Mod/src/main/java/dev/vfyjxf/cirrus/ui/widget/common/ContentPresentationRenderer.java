package dev.vfyjxf.cirrus.ui.widget.common;

import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

/**
 * Shared presentation-driven submission helper used across DAG cards, recipe previews, projection
 * views, database formula strips, and slot widgets so every UI surface renders custom
 * {@link ContentPresentation.SurfaceRenderer}s, composable {@link ContentPresentation.OverlayRenderer}s,
 * and {@link ContentPresentation#managesAmountOverlay()} consistently with zero duplicated
 * {@code instanceof} branches.
 */
public final class ContentPresentationRenderer {

    public record ResolvedResource(RecipeContent content, ContentPresentation presentation) {}

    private ContentPresentationRenderer() {}

    /**
     * Resolves {@link ContentPresentation} and submits base visual + composable overlays into
     * {@code batch} when {@link ContentPresentation#surfaceRenderer()} is {@code null}.
     * Callers with a {@link SceneCanvas} should invoke {@link ContentPresentation#surfaceRenderer()}
     * when non-null (followed by {@link ContentPresentation#submitOverlays} if overlays exist).
     */
    public static ContentPresentation submitInBatch(
        ContentRenderBatch batch,
        @Nullable RecipeContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        PresentationContext context,
        boolean hovered
    ) {
        if (content == null || content == RecipeContent.empty()) {
            return ContentPresentation.standardSlot(
                context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
            );
        }
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, context);
        if (presentation.surfaceRenderer() != null) {
            return presentation;
        }
        if (ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
            try {
                if (visualIndex >= 0) {
                    batch.submitRecipeContent(content, visualIndex, x, y, width, height, RenderOptions.baseOnly);
                } else {
                    batch.submitRecipeContent(content, x, y, width, height, RenderOptions.baseOnly);
                }
            } catch (RuntimeException ignored) {
                // Missing StackRenderer must not suppress presentation overlays.
            }
        }
        if (presentation.hasOverlays()) {
            presentation.submitOverlays(batch, content, x, y, width, height, context, hovered);
        }
        return presentation;
    }

    /**
     * Full canvas rendering entry supporting both custom {@link ContentPresentation.SurfaceRenderer}s
     * and standard batched base visual + composable overlays.
     */
    public static ContentPresentation renderOnCanvas(
        SceneCanvas canvas,
        @Nullable RecipeContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        PresentationContext context,
        boolean hovered,
        float partialTicks
    ) {
        if (content == null || content == RecipeContent.empty()) {
            return ContentPresentation.standardSlot(
                context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
            );
        }
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, context);
        ContentPresentation.SurfaceRenderer surfaceRenderer = presentation.surfaceRenderer();
        if (surfaceRenderer != null) {
            surfaceRenderer.render(canvas, content, x, y, width, height, context, hovered, partialTicks);
            if (presentation.hasOverlays()) {
                ContentRenderBatch.render(
                    canvas,
                    partialTicks,
                    batch -> presentation.submitOverlays(batch, content, x, y, width, height, context, hovered)
                );
            }
            return presentation;
        }
        ContentRenderBatch.render(
            canvas,
            partialTicks,
            batch -> {
                if (ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
                    if (visualIndex >= 0) {
                        batch.submitRecipeContent(content, visualIndex, x, y, width, height, RenderOptions.baseOnly);
                    } else {
                        batch.submitRecipeContent(content, x, y, width, height, RenderOptions.baseOnly);
                    }
                }
                if (presentation.hasOverlays()) {
                    presentation.submitOverlays(batch, content, x, y, width, height, context, hovered);
                }
            }
        );
        return presentation;
    }

    /**
     * Resolves a DAG/plan resource slot (optionally backed by its original {@link RecipeContent}
     * and/or concrete {@link ContentStack}) into a unified {@link ContentPresentation}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static ResolvedResource resolveForResource(
        @Nullable ComponentStackKey resource,
        @Nullable ContentStack<?, ?> stack,
        @Nullable RecipeContent sourceContent,
        PresentationContext context
    ) {
        ContentPresentationRegistry registry = ContentPresentationRegistry.instance();
        if (sourceContent != null && sourceContent != RecipeContent.empty()) {
            return new ResolvedResource(sourceContent, registry.resolve(sourceContent, context));
        }
        if (stack != null && stack.notEmpty()) {
            RecipeContent stackContent = InputContent.fromStack(stack);
            return new ResolvedResource(stackContent, registry.resolve(stackContent, context));
        }
        if (resource != null) {
            ContentType<?> contentType = findContentType(resource.contentTypeId());
            if (contentType != null) {
                return new ResolvedResource(
                    RecipeContent.empty(),
                    registry.resolveForContentType((ContentType) contentType, null, context)
                );
            }
            return new ResolvedResource(
                RecipeContent.empty(),
                ContentPresentation.standardSlot(
                    context.catalyst()
                            ? PresentationGroups.catalyst
                            : registry.derivedOrRegisteredGroup(resource.contentTypeId())
                )
            );
        }
        return new ResolvedResource(
            RecipeContent.empty(),
            ContentPresentation.standardSlot(
                context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
            )
        );
    }

    public static @Nullable Tooltip resolveTooltip(
        @Nullable RecipeContent content,
        int visualIndex,
        PresentationContext context
    ) {
        if (content == null || content == RecipeContent.empty()) {
            return null;
        }
        ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, context);
        return presentation.resolveTooltip(content, context, () -> {
            if (content.isEmpty()) {
                return null;
            }
            try {
                @SuppressWarnings("unchecked")
                RecipeContentRenderer<RecipeContent> renderer = (RecipeContentRenderer<RecipeContent>) RecipeContentRenderer
                        .getRenderer(content);
                return renderer.tooltip(content, Math.max(0, visualIndex), TooltipContext.create());
            } catch (RuntimeException ignored) {
                return null;
            }
        });
    }

    private static @Nullable ContentType<?> findContentType(@Nullable Namespace contentTypeId) {
        if (contentTypeId == null) {
            return null;
        }
        try {
            ContentApi api = ContentApi.instance();
            if (api.hasContentType(contentTypeId)) {
                return api.getContentType(contentTypeId);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless environment where ContentApi is not attached.
        }
        return null;
    }
}
