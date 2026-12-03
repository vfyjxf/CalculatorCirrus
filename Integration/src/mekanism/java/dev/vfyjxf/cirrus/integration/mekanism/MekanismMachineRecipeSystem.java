package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.ChemicalChemicalToChemicalRecipe;
import mekanism.api.recipes.ChemicalCrystallizerRecipe;
import mekanism.api.recipes.ChemicalDissolutionRecipe;
import mekanism.api.recipes.ChemicalToChemicalRecipe;
import mekanism.api.recipes.CombinerRecipe;
import mekanism.api.recipes.ElectrolysisRecipe;
import mekanism.api.recipes.FluidChemicalToChemicalRecipe;
import mekanism.api.recipes.FluidToFluidRecipe;
import mekanism.api.recipes.ItemStackChemicalToItemStackRecipe;
import mekanism.api.recipes.ItemStackToChemicalRecipe;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.MekanismRecipe;
import mekanism.api.recipes.NucleosynthesizingRecipe;
import mekanism.api.recipes.PressurizedReactionRecipe;
import mekanism.api.recipes.RotaryRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.api.recipes.ingredients.ChemicalStackIngredient;
import mekanism.api.recipes.ingredients.FluidStackIngredient;
import mekanism.api.recipes.ingredients.ItemStackIngredient;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.ItemLike;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Mekanism {@link MekanismRecipe} types.
 * Directly consumes Mekanism API recipe interfaces, {@link ItemStackIngredient},
 * {@link FluidStackIngredient}, and {@link ChemicalStackIngredient} with zero reflection.
 */
public final class MekanismMachineRecipeSystem<T extends MekanismRecipe<?>> extends BasicVanillaSystem<T> {

    public enum RotaryMode {
        none,
        condensentrating,
        decondensentrating
    }

    private final RotaryMode rotaryMode;
    private final String jeiCategoryPath;
    private final List<ItemLike> machines;
    private final List<Namespace> tags;

    public MekanismMachineRecipeSystem(
        Namespace systemId,
        Supplier<? extends RecipeType<T>> recipeTypeSupplier,
        String jeiCategoryPath,
        List<? extends ItemLike> machines,
        List<Namespace> tags
    ) {
        this(systemId, recipeTypeSupplier, RotaryMode.none, jeiCategoryPath, machines, tags, null);
    }

    public static MekanismMachineRecipeSystem<RotaryRecipe> rotary(
        Namespace systemId,
        Supplier<? extends RecipeType<RotaryRecipe>> recipeTypeSupplier,
        RotaryMode mode,
        String jeiCategoryPath,
        List<? extends ItemLike> machines,
        List<Namespace> tags
    ) {
        Predicate<RecipeHolder<RotaryRecipe>> filter = switch (mode) {
            case condensentrating -> holder -> holder.value().hasChemicalToFluid();
            case decondensentrating -> holder -> holder.value().hasFluidToChemical();
            case none -> null;
        };
        return new MekanismMachineRecipeSystem<>(systemId, recipeTypeSupplier, mode, jeiCategoryPath, machines, tags, filter);
    }

    private MekanismMachineRecipeSystem(
        Namespace systemId,
        Supplier<? extends RecipeType<T>> recipeTypeSupplier,
        RotaryMode rotaryMode,
        String jeiCategoryPath,
        List<? extends ItemLike> machines,
        List<Namespace> tags,
        @Nullable Predicate<RecipeHolder<T>> filter
    ) {
        super(systemId, recipeTypeSupplier, filter);
        this.rotaryMode = rotaryMode;
        this.jeiCategoryPath = jeiCategoryPath;
        this.machines = List.copyOf(machines);
        this.tags = List.copyOf(tags);
    }

    public String jeiCategoryPath() {
        return jeiCategoryPath;
    }

    public List<MachineEntry> machineEntries() {
        return MachineEntries.ofAll(machines);
    }

    public List<Namespace> systemTags() {
        return tags;
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(machines.getFirst());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<T> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<T> holder) {
        T recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputs = 0;
        int outputs = 0;

        if (recipe instanceof RotaryRecipe rotary) {
            if (rotaryMode == RotaryMode.condensentrating) {
                inputs += addChemicalInput(builder, rotary.getChemicalInput());
                outputs += addFirstFluidOutput(builder, rotary.getFluidOutputDefinition(), RecipeContent.MAX_CHANCE);
            } else {
                inputs += addFluidInput(builder, rotary.getFluidInput());
                outputs += addFirstChemicalOutput(builder, rotary.getChemicalOutputDefinition(), RecipeContent.MAX_CHANCE);
            }
        } else if (recipe instanceof NucleosynthesizingRecipe nucleo) {
            inputs += addItemInput(builder, nucleo.getItemInput());
            inputs += addChemicalInput(builder, nucleo.getChemicalInput());
            outputs += addFirstItemOutput(builder, nucleo.getOutputDefinition(), RecipeContent.MAX_CHANCE);
            if (nucleo.getDuration() > 0) {
                builder.input(InputContent.fromTimeTick(nucleo.getDuration()));
            }
        } else if (recipe instanceof ItemStackChemicalToItemStackRecipe isc) {
            inputs += addItemInput(builder, isc.getItemInput());
            inputs += addChemicalInput(builder, isc.getChemicalInput());
            outputs += addFirstItemOutput(builder, isc.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ItemStackToItemStackRecipe isi) {
            inputs += addItemInput(builder, isi.getInput());
            outputs += addFirstItemOutput(builder, isi.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof CombinerRecipe combiner) {
            inputs += addItemInput(builder, combiner.getMainInput());
            inputs += addItemInput(builder, combiner.getExtraInput());
            outputs += addFirstItemOutput(builder, combiner.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof SawmillRecipe sawmill) {
            inputs += addItemInput(builder, sawmill.getInput());
            outputs += addFirstItemOutput(builder, sawmill.getMainOutputDefinition(), RecipeContent.MAX_CHANCE);
            double chance = sawmill.getSecondaryChance();
            if (chance > 0.0) {
                outputs += addFirstItemOutput(
                    builder,
                    sawmill.getSecondaryOutputDefinition(),
                    (float) Math.min(1.0, chance)
                );
            }
        } else if (recipe instanceof ItemStackToChemicalRecipe itc) {
            inputs += addItemInput(builder, itc.getInput());
            outputs += addFirstChemicalOutput(builder, itc.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ChemicalChemicalToChemicalRecipe ccc) {
            inputs += addChemicalInput(builder, ccc.getLeftInput());
            inputs += addChemicalInput(builder, ccc.getRightInput());
            outputs += addFirstChemicalOutput(builder, ccc.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ChemicalDissolutionRecipe diss) {
            inputs += addItemInput(builder, diss.getItemInput());
            inputs += addChemicalInput(builder, diss.getChemicalInput());
            outputs += addFirstChemicalOutput(builder, diss.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof FluidChemicalToChemicalRecipe fcc) {
            inputs += addFluidInput(builder, fcc.getFluidInput());
            inputs += addChemicalInput(builder, fcc.getChemicalInput());
            outputs += addFirstChemicalOutput(builder, fcc.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ChemicalCrystallizerRecipe cryst) {
            inputs += addChemicalInput(builder, cryst.getInput());
            outputs += addFirstItemOutput(builder, cryst.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ChemicalToChemicalRecipe ctc) {
            inputs += addChemicalInput(builder, ctc.getInput());
            outputs += addFirstChemicalOutput(builder, ctc.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof ElectrolysisRecipe elec) {
            inputs += addFluidInput(builder, elec.getInput());
            for (ElectrolysisRecipe.ElectrolysisRecipeOutput out : elec.getOutputDefinition()) {
                int added = addChemicalOutput(builder, out.left(), RecipeContent.MAX_CHANCE)
                        + addChemicalOutput(builder, out.right(), RecipeContent.MAX_CHANCE);
                if (added > 0) {
                    outputs += added;
                    break;
                }
            }
        } else if (recipe instanceof FluidToFluidRecipe ftf) {
            inputs += addFluidInput(builder, ftf.getInput());
            outputs += addFirstFluidOutput(builder, ftf.getOutputDefinition(), RecipeContent.MAX_CHANCE);
        } else if (recipe instanceof PressurizedReactionRecipe prc) {
            inputs += addItemInput(builder, prc.getInputSolid());
            inputs += addFluidInput(builder, prc.getInputFluid());
            inputs += addChemicalInput(builder, prc.getInputChemical());
            for (PressurizedReactionRecipe.PressurizedReactionRecipeOutput out : prc.getOutputDefinition()) {
                int added = addItemOutput(builder, out.item(), RecipeContent.MAX_CHANCE)
                        + addChemicalOutput(builder, out.chemical(), RecipeContent.MAX_CHANCE);
                if (added > 0) {
                    outputs += added;
                    break;
                }
            }
            if (prc.getDuration() > 0) {
                builder.input(InputContent.fromTimeTick(prc.getDuration()));
            }
            if (prc.getEnergyRequired() > 0L) {
                builder.input(InputContent.fromEnergy(prc.getEnergyRequired()));
            }
        }

        if (inputs == 0 || outputs == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }

    private static int addItemInput(RecipeProjection.Builder builder, @Nullable ItemStackIngredient ingredient) {
        if (ingredient == null) {
            return 0;
        }
        InputContent content = InputContent.fromItemIngredient(ingredient.ingredient());
        if (content.isEmpty()) {
            return 0;
        }
        builder.input(content);
        return 1;
    }

    private static int addFluidInput(RecipeProjection.Builder builder, @Nullable FluidStackIngredient ingredient) {
        if (ingredient == null) {
            return 0;
        }
        InputContent content = InputContent.fromFluidIngredient(ingredient.ingredient());
        if (content.isEmpty()) {
            return 0;
        }
        builder.input(content);
        return 1;
    }

    private static int addChemicalInput(RecipeProjection.Builder builder, @Nullable ChemicalStackIngredient ingredient) {
        if (ingredient == null) {
            return 0;
        }
        List<ChemicalStack> reps = ingredient.getRepresentations();
        List<ChemicalStack> nonEmpty = new ArrayList<>(reps.size());
        for (ChemicalStack stack : reps) {
            if (!stack.isEmpty()) {
                nonEmpty.add(stack);
            }
        }
        if (nonEmpty.isEmpty()) {
            return 0;
        }
        InputContent content = nonEmpty.size() == 1
                ? InputContent.fromStack(MekanismTypes.chemicalStack, nonEmpty.getFirst())
                : InputContent.fromTypedStackList(MekanismTypes.chemicalStack, nonEmpty, nonEmpty.getFirst().getAmount());
        if (content.isEmpty()) {
            return 0;
        }
        builder.input(content);
        return 1;
    }

    private static int addFirstItemOutput(RecipeProjection.Builder builder, List<ItemStack> defs, float chance) {
        for (ItemStack stack : defs) {
            int added = addItemOutput(builder, stack, chance);
            if (added > 0) {
                return added;
            }
        }
        return 0;
    }

    private static int addItemOutput(RecipeProjection.Builder builder, ItemStack stack, float chance) {
        if (stack.isEmpty()) {
            return 0;
        }
        builder.output(OutputContent.fromItemStack(stack, stack.getCount(), chance));
        return 1;
    }

    private static int addFirstFluidOutput(RecipeProjection.Builder builder, List<FluidStack> defs, float chance) {
        for (FluidStack stack : defs) {
            if (!stack.isEmpty()) {
                builder.output(OutputContent.fromFluidStack(stack, stack.getAmount(), chance));
                return 1;
            }
        }
        return 0;
    }

    private static int addFirstChemicalOutput(RecipeProjection.Builder builder, List<ChemicalStack> defs, float chance) {
        for (ChemicalStack stack : defs) {
            int added = addChemicalOutput(builder, stack, chance);
            if (added > 0) {
                return added;
            }
        }
        return 0;
    }

    private static int addChemicalOutput(RecipeProjection.Builder builder, ChemicalStack stack, float chance) {
        if (stack.isEmpty()) {
            return 0;
        }
        builder.output(OutputContent.fromStack(MekanismTypes.chemicalStack, stack, stack.getAmount(), chance));
        return 1;
    }

    @SuppressWarnings("unused")
    private static InputContent itemListFallback(List<ItemStack> items) {
        return InputContent.fromTypedStackList(CirrusTypes.Contents.itemStack, items, items.getFirst().getCount());
    }
}
