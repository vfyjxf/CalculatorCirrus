package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.EmptyRecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import net.minecraft.network.chat.Component;

public final class EmptyRecipeContentRenderer implements RecipeContentRenderer<EmptyRecipeContent> {

    public static final EmptyRecipeContentRenderer instance = new EmptyRecipeContentRenderer();

    private EmptyRecipeContentRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        EmptyRecipeContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {}

    @Override
    public Component getName(EmptyRecipeContent content) {
        return Component.literal("-");
    }
}
