package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apotheosis.Apoth;
import dev.shadowsoffire.apotheosis.socket.gem.cutting.BasicGemCuttingRecipe;
import dev.shadowsoffire.apotheosis.socket.gem.cutting.GemCuttingRecipe;
import dev.vfyjxf.cirrus.api.CirrusTypes;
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

import java.util.ArrayList;
import java.util.List;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Apotheosis {@link BasicGemCuttingRecipe}s on the
 * Gem Cutting Table. Dynamic purity-upgrade recipes without static outputs are filtered out.
 */
public final class GemCuttingRecipeSystem extends BasicVanillaSystem<GemCuttingRecipe> {

    public static final Namespace systemId = Namespace.of("apotheosis", "gem_cutting");

    public GemCuttingRecipeSystem() {
        super(systemId, () -> Apoth.RecipeTypes.GEM_CUTTING, holder -> holder.value() instanceof BasicGemCuttingRecipe);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(Apoth.Blocks.GEM_CUTTING_TABLE.value());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<GemCuttingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<GemCuttingRecipe> holder) {
        if (!(holder.value() instanceof BasicGemCuttingRecipe recipe)) {
            return ResolveResult.failed(ResolveError.unsupported);
        }
        ItemStack output = recipe.output();
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        if (!recipe.base().isEmpty()) {
            InputContent base = InputContent.fromItemIngredient(recipe.base());
            if (!base.isEmpty()) {
                builder.namedInput("base", base);
                inputCount++;
            }
        }
        inputCount += addSlotOptions(builder, "top", recipe.top());
        inputCount += addSlotOptions(builder, "left", recipe.left());
        inputCount += addSlotOptions(builder, "right", recipe.right());

        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }

    private static int addSlotOptions(
        RecipeProjection.Builder builder,
        String slotName,
        List<SizedIngredient> options
    ) {
        if (options.isEmpty()) {
            return 0;
        }
        if (options.size() == 1) {
            InputContent content = InputContent.fromItemIngredient(options.getFirst());
            if (!content.isEmpty()) {
                builder.namedInput(slotName, content);
                return 1;
            }
            return 0;
        }
        List<ItemStack> stacks = new ArrayList<>();
        int count = -1;
        boolean uniformCount = true;
        for (SizedIngredient option : options) {
            if (option == null || option.ingredient().isEmpty()) {
                continue;
            }
            int optCount = Math.max(1, option.count());
            if (count < 0) {
                count = optCount;
            } else if (count != optCount) {
                uniformCount = false;
            }
            for (ItemStack item : option.getItems()) {
                if (!item.isEmpty()) {
                    stacks.add(item.copy());
                }
            }
        }
        if (stacks.isEmpty()) {
            return 0;
        }
        InputContent content = uniformCount
                ? InputContent.fromTypedStackList(CirrusTypes.Contents.itemStack, stacks, count)
                : InputContent.fromItemIngredient(options.getFirst());
        if (content.isEmpty()) {
            return 0;
        }
        builder.namedInput(slotName, content);
        return 1;
    }
}
