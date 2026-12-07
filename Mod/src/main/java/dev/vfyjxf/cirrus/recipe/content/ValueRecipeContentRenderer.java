package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import net.minecraft.network.chat.Component;

public final class ValueRecipeContentRenderer implements RecipeContentRenderer<ValueContent<?>> {

    public static final ValueRecipeContentRenderer instance = new ValueRecipeContentRenderer();

    private ValueRecipeContentRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        ValueContent<?> content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {}

    @Override
    public ContentPresentation resolvePresentation(ValueContent<?> content, PresentationContext context) {
        return ContentPresentationRegistry.instance().resolve(content, context);
    }

    @Override
    public Component getName(ValueContent<?> content) {
        return Component.literal(RecipeContentRenderSupport.describeValue(content.content()));
    }
}
