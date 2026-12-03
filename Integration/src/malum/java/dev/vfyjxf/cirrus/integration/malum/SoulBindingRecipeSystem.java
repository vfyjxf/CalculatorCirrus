package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.SoulBindingRecipe;
import com.sammy.malum.core.systems.recipe.SpiritIngredient;
import com.sammy.malum.registry.common.block.MalumBlocks;
import com.sammy.malum.registry.common.recipe.MalumRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.common.crafting.SizedIngredient;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link SoulBindingRecipe}s on the Soul Brazier,
 * resolving the resulting Geas item via {@link com.sammy.malum.core.systems.geas.GeasEffectType#createDefaultStack()}.
 */
public final class SoulBindingRecipeSystem extends BasicVanillaSystem<SoulBindingRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "soul_binding");

    public SoulBindingRecipeSystem() {
        super(systemId, MalumRecipeTypes.SOUL_BINDING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.SOUL_BRAZIER.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SoulBindingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SoulBindingRecipe> holder) {
        SoulBindingRecipe recipe = holder.value();
        ItemStack output = recipe.result != null ? recipe.result.createDefaultStack() : ItemStack.EMPTY;
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        if (recipe.input != null) {
            InputContent primary = InputContent.fromItemIngredient(recipe.input);
            if (!primary.isEmpty()) {
                builder.namedInput("primary", primary);
                inputCount++;
            }
        }
        for (SizedIngredient extra : recipe.extraInputs) {
            if (extra != null) {
                InputContent content = InputContent.fromItemIngredient(extra);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }
        for (SpiritIngredient spirit : recipe.spirits) {
            if (spirit != null) {
                ItemStack spiritStack = spirit.asItemStack();
                if (!spiritStack.isEmpty()) {
                    builder.input(InputContent.fromItemStack(spiritStack));
                    inputCount++;
                }
            }
        }
        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }
}
