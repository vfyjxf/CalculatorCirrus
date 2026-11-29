package dev.vfyjxf.cirrus.internal.integration.jei;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayLayout;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayResolver;
import dev.vfyjxf.cirrus.ui.execution.tooltip.JeiRecipeTooltipComponent;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import org.jspecify.annotations.Nullable;

/**
 * JEI integration provider for {@link RecipeDisplayResolver}: attaches live JEI {@link IRecipeLayoutDrawable}
 * metadata when available while keeping spatial crafting/projection slots synchronized with Cirrus's tag-aware model.
 */
public final class JeiRecipeDisplayProvider implements RecipeDisplayResolver.Provider {

    public static final JeiRecipeDisplayProvider instance = new JeiRecipeDisplayProvider();
    public static final int priority = 100;

    private JeiRecipeDisplayProvider() {}

    public static void register() {
        RecipeDisplayResolver.registerProvider(priority, instance);
    }

    @Override
    public @Nullable RecipeDisplayLayout resolve(RecipeDisplayResolver.Request request) {
        RecipeEntry<?> recipe = request.recipe();
        if (recipe == null) {
            return null;
        }
        IRecipeLayoutDrawable<?> drawable = JeiRecipeTooltipComponent.createLayoutDrawable(recipe);
        if (drawable == null) {
            return null;
        }
        // Resolve Cirrus's structured slots (preserving exact 3x3 crafting coordinates, TagStackContent metadata, and live bindings)
        // and enrich with the live JEI drawable handle so native JEI previews and OreUI slot views share one unified model.
        RecipeDisplayLayout base = RecipeDisplayResolver.resolve(
            new RecipeDisplayResolver.Request(
                request.recipe(),
                request.projection(),
                request.fallbackInputs(),
                request.fallbackOutputs(),
                false
            )
        );
        if (base.isEmpty()) {
            return null;
        }
        return new RecipeDisplayLayout(
            base.hasSpatialGrid() ? base.source() : RecipeDisplayLayout.DisplaySource.jei,
            base.gridCols(),
            base.gridRows(),
            base.hasSpatialGrid(),
            base.inputSlots(),
            base.outputSlots(),
            base.catalystSlots(),
            drawable
        );
    }
}
