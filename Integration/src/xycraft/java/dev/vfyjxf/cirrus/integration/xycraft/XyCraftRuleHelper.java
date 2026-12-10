package dev.vfyjxf.cirrus.integration.xycraft;

import com.mojang.datafixers.util.Either;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.common.crafting.SizedIngredient;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidType;
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
import org.jspecify.annotations.Nullable;
import tv.soaryn.xycraft.api.content.IStage;
import tv.soaryn.xycraft.core.content.recipe.IRecipeWithStage;
import tv.soaryn.xycraft.core.utils.rules.BlockRule;
import tv.soaryn.xycraft.core.utils.rules.BlockStateRule;
import tv.soaryn.xycraft.core.utils.rules.BlockTagRule;
import tv.soaryn.xycraft.core.utils.rules.FluidTagRule;
import tv.soaryn.xycraft.core.utils.rules.FluidTypeRule;
import tv.soaryn.xycraft.core.utils.rules.FuzzyBlockStateRule;
import tv.soaryn.xycraft.core.utils.rules.IRule;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Shared XyCraft Core / Machines conversion helpers for {@link IRule}, fluid/item {@link Either}
 * slots, and {@link IRecipeWithStage} stage-lock constraints.
 */
final class XyCraftRuleHelper {

    private XyCraftRuleHelper() {
    }

    static void addRuleCatalyst(RecipeProjection.Builder builder, String slotName, @Nullable IRule rule) {
        InputContent content = toCatalystContent(rule);
        if (!content.isEmpty()) {
            builder.namedInput(
                slotName,
                content,
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.catalyst)
            );
        }
    }

    static InputContent toCatalystContent(@Nullable IRule rule) {
        return toRuleContent(rule, RecipeContent.MIN_CHANCE);
    }

    static InputContent toConsumedRuleContent(@Nullable IRule rule) {
        return toRuleContent(rule, RecipeContent.MAX_CHANCE);
    }

    private static InputContent toRuleContent(@Nullable IRule rule, float chance) {
        if (rule == null) {
            return InputContent.empty;
        }
        if (rule instanceof BlockRule blockRule) {
            return fromBlock(blockRule.block(), chance);
        }
        if (rule instanceof BlockStateRule stateRule) {
            return fromBlock(stateRule.state().getBlock(), chance);
        }
        if (rule instanceof FuzzyBlockStateRule fuzzyRule) {
            return fromBlock(fuzzyRule.block(), chance);
        }
        if (rule instanceof BlockTagRule tagRule) {
            List<ItemStack> stacks = new ArrayList<>();
            for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty(tagRule.tag())) {
                Item item = holder.value().asItem();
                if (item != Items.AIR) {
                    stacks.add(new ItemStack(item));
                }
            }
            if (stacks.isEmpty()) {
                return InputContent.empty;
            }
            return stacks.size() == 1
                    ? InputContent.fromItemStack(stacks.getFirst(), 1, chance)
                    : InputContent.fromTypedStackList(CirrusTypes.Contents.itemStack, stacks, 1, chance);
        }
        if (rule instanceof FluidTagRule fluidTagRule) {
            return InputContent.fromFluidTag(fluidTagRule.tag(), 1000, chance);
        }
        if (rule instanceof FluidTypeRule fluidTypeRule) {
            return fromFluidType(fluidTypeRule.fluidType(), chance);
        }
        return InputContent.empty;
    }

    static InputContent fromBlock(Block block, float chance) {
        Item item = block.asItem();
        if (item == Items.AIR) {
            return InputContent.empty;
        }
        return InputContent.fromItemStack(new ItemStack(item), 1, chance);
    }

    static InputContent fromFluidType(FluidType fluidType) {
        return fromFluidType(fluidType, RecipeContent.MIN_CHANCE);
    }

    static InputContent fromFluidType(FluidType fluidType, float chance) {
        for (Fluid fluid : BuiltInRegistries.FLUID) {
            if (fluid != Fluids.EMPTY && fluid.isSource(fluid.defaultFluidState()) && fluid.getFluidType() == fluidType) {
                return InputContent.fromFluidStack(new FluidStack(fluid, 1000), 1000, chance);
            }
        }
        return InputContent.empty;
    }

    static InputContent fromEitherInput(@Nullable Either<SizedFluidIngredient, SizedIngredient> either) {
        if (either == null) {
            return InputContent.empty;
        }
        return either.map(
            InputContent::fromFluidIngredient,
            InputContent::fromItemIngredient
        );
    }

    static OutputContent fromEitherOutput(@Nullable Either<FluidStack, ItemStack> either) {
        if (either == null) {
            return OutputContent.empty;
        }
        return either.map(
            OutputContent::fromFluidStack,
            OutputContent::fromItemStack
        );
    }

    static void addTicks(RecipeProjection.Builder builder, long ticks) {
        if (ticks > 0L) {
            builder.input(InputContent.fromTimeTick((int) Math.min(Integer.MAX_VALUE, ticks)));
        }
    }

    /**
     * Reusable {@link RecipeSystemExtension} attaching XyCraft {@link IRecipeWithStage} stage-unlock
     * requirements as deterministic recipe constraints.
     */
    static final class StageConstraintExtension<T extends Recipe<?> & IRecipeWithStage>
            implements RecipeSystemExtension<RecipeHolder<T>> {

        private static final Namespace constraintId = Namespace.of("xycraft_machines", "required_stage");
        private final Namespace extId;

        StageConstraintExtension(String systemName) {
            this.extId = Namespace.of("xycraft_machines", systemName + "_stage_constraint");
        }

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<T> holder) {
            return holder.value().getRequiredStage().isPresent();
        }

        @Override
        public @Nullable ConstraintContribution<RecipeHolder<T>> recipeConstraint(RecipeHolder<T> holder) {
            IStage stage = holder.value().getRequiredStage().orElse(null);
            if (stage == null) {
                return null;
            }
            Component label = Component.literal("Requires stage: ").append(stage.presentedLabel());
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(constraintId, label)
            );
        }
    }
}
