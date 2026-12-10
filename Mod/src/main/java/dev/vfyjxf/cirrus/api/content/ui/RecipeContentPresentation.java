package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;

/**
 * Extension contract allowing each {@link RecipeContent} form (stack, tag, stack list, value,
 * or specific {@link dev.vfyjxf.cirrus.api.recipe.content.ComplexContent} subtype) to declare its
 * own {@link PresentationGroup}, {@link LayoutSpec}, composable overlays, optional custom surface
 * renderer, and tooltip augmentations.
 *
 * <p>Implementations receive the active {@link ContentPresentationRegistry} so wrapper and
 * composite contents can recursively delegate to their inner contents without global lookups or
 * centralized {@code instanceof} dispatch.
 */
@FunctionalInterface
public interface RecipeContentPresentation<C extends RecipeContent> {

    ContentPresentation resolve(C content, PresentationContext context, ContentPresentationRegistry registry);
}
