package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.crafting.recipe.BoundBookOfBindingRecipe;
import com.klikli_dev.occultism.crafting.recipe.PasteRepairItemRecipe;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla crafting that cleanly rejects Occultism's dynamic
 * crafting recipes ({@link PasteRepairItemRecipe} and {@link BoundBookOfBindingRecipe}) so they do
 * not produce bogus empty-output errors in planning.
 */
public final class OccultismCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("occultism", "crafting_dynamic_filter");

    @Override
    public Namespace extensionId() {
        return extensionId;
    }

    @Override
    public ExtensionOrder order() {
        return ExtensionOrder.early();
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return Set.of(ExtensionAspect.parseOverride);
    }

    @Override
    public boolean matches(RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        return recipe instanceof PasteRepairItemRecipe || recipe instanceof BoundBookOfBindingRecipe;
    }

    @Override
    public ParseDecision resolveOverride(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder
    ) {
        return ParseDecision.rejected(ResolveError.unsupported);
    }
}
