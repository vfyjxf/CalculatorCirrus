package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.mixin.SmithingTransformRecipeAccessor;
import dev.vfyjxf.cirrus.mixin.SmithingTrimRecipeAccessor;
import dev.vfyjxf.cirrus.recipe.InternalIngredientCache;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterial;
import net.minecraft.world.item.armortrim.TrimMaterials;
import net.minecraft.world.item.armortrim.TrimPattern;
import net.minecraft.world.item.armortrim.TrimPatterns;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * Native vanilla smithing table recipe system.
 *
 * <p>Models the 3x1 smithing layout ({@code template}, {@code base}, {@code addition}) and attaches
 * explicit {@link ComponentInheritanceSpec} projection semantics so upgrades ({@link SmithingTransformRecipe})
 * and armor trims ({@link SmithingTrimRecipe}) accurately describe how data components are inherited
 * from the {@code base} slot to the output slot.
 */
public final class SmithingRecipeSystem extends BasicVanillaSystem<SmithingRecipe> {

    public static final Namespace systemId = Namespace.ofMc("smithing");
    public static final RecipeSystemKey<RecipeHolder<SmithingRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    private static final int gridWidth = 3;
    private static final int gridHeight = 1;
    private static final SlotAddress baseSlotAddress = SlotAddress.inputGrid(1, 0, gridWidth);

    private static final RecipeScreeningHints trimHints = RecipeScreeningHints.builder()
            .targetOnly()
            .penalty(500)
            .reasonKey("cirrus.screening.cosmetic_trim")
            .build();

    public SmithingRecipeSystem() {
        super(systemId, RecipeType.SMITHING);
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SmithingRecipe> recipeHolder) {
        SmithingRecipe recipe = recipeHolder.value();
        try {
            if (recipe instanceof SmithingTransformRecipe transform) {
                return resolveTransform(recipeHolder, transform);
            }
            if (recipe instanceof SmithingTrimRecipe trim) {
                return resolveTrim(recipeHolder, trim);
            }
            return resolveGenericSmithing(recipeHolder, recipe);
        } catch (RuntimeException ignored) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SmithingRecipe> recipeHolder) {
        // Always route through the projection pipeline so component-inheritance semantics and
        // any user/mod projection effects are preserved.
        return null;
    }

    @Override
    public RecipeScreeningHints routingHints(RecipeHolder<SmithingRecipe> recipeHolder) {
        if (recipeHolder.value() instanceof SmithingTrimRecipe) {
            return trimHints;
        }
        return RecipeScreeningHints.empty();
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntry.fromItemStack(new ItemStack(Items.SMITHING_TABLE));
    }

    private ResolveResult resolveTransform(
        RecipeHolder<SmithingRecipe> holder,
        SmithingTransformRecipe transform
    ) {
        SmithingTransformRecipeAccessor accessor = (SmithingTransformRecipeAccessor) transform;
        Ingredient template = nonNull(accessor.cirrusGetTemplate());
        Ingredient base = nonNull(accessor.cirrusGetBase());
        Ingredient addition = nonNull(accessor.cirrusGetAddition());

        ItemStack directResult = accessor.cirrusGetResult();
        ItemStack resultStack = !directResult.isEmpty() ? directResult.copy() : RecipeHelper.getOutput(transform);
        OutputContent output = OutputContent.fromItemStack(resultStack);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        return buildSmithingProjection(
            holder,
            template,
            base,
            addition,
            output,
            ComponentInheritanceSpec.inheritAll(baseSlotAddress)
        );
    }

    private ResolveResult resolveTrim(
        RecipeHolder<SmithingRecipe> holder,
        SmithingTrimRecipe trim
    ) {
        SmithingTrimRecipeAccessor accessor = (SmithingTrimRecipeAccessor) trim;
        Ingredient template = nonNull(accessor.cirrusGetTemplate());
        Ingredient base = nonNull(accessor.cirrusGetBase());
        Ingredient addition = nonNull(accessor.cirrusGetAddition());

        ItemStack previewResult = resolveTrimOutputStack(trim, template, base, addition);
        if (previewResult.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        OutputContent output = previewResult.has(DataComponents.TRIM)
                ? OutputContent.fromStack(ContentStack.fromStack(previewResult), MatchStrategy.identityAndComponent)
                : OutputContent.fromItemStack(previewResult);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        return buildSmithingProjection(
            holder,
            template,
            base,
            addition,
            output,
            ComponentInheritanceSpec.inheritExcept(baseSlotAddress, DataComponents.TRIM)
        );
    }

    private ResolveResult resolveGenericSmithing(
        RecipeHolder<SmithingRecipe> holder,
        SmithingRecipe recipe
    ) {
        List<Ingredient> ingredients = recipe.getIngredients();
        Ingredient template = ingredients.size() > 0 ? nonNull(ingredients.get(0)) : Ingredient.EMPTY;
        Ingredient base = ingredients.size() > 1 ? nonNull(ingredients.get(1)) : Ingredient.EMPTY;
        Ingredient addition = ingredients.size() > 2 ? nonNull(ingredients.get(2)) : Ingredient.EMPTY;

        ItemStack resultStack = RecipeHelper.getOutput(recipe);
        OutputContent output = OutputContent.fromItemStack(resultStack);
        if (output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        return buildSmithingProjection(
            holder,
            template,
            base,
            addition,
            output,
            ComponentInheritanceSpec.inheritAll(baseSlotAddress)
        );
    }

    private ResolveResult buildSmithingProjection(
        RecipeHolder<SmithingRecipe> holder,
        Ingredient template,
        Ingredient base,
        Ingredient addition,
        OutputContent output,
        ComponentInheritanceSpec inheritanceSpec
    ) {
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                .inputGrid(gridWidth, gridHeight)
                .tag(ProjectionKeys.Tags.componentUpgrade);

        int inputCount = 0;
        boolean hasBase = false;

        InputContent templateContent = InternalIngredientCache.fromItemIngredient(template);
        if (!templateContent.isEmpty()) {
            builder.inputCell(0, 0, templateContent);
            inputCount++;
        }

        InputContent baseContent = InternalIngredientCache.fromItemIngredient(base);
        if (!baseContent.isEmpty()) {
            builder.inputCell(
                1,
                0,
                baseContent,
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
            );
            inputCount++;
            hasBase = true;
        }

        InputContent additionContent = InternalIngredientCache.fromItemIngredient(addition);
        if (!additionContent.isEmpty()) {
            builder.inputCell(2, 0, additionContent);
            inputCount++;
        }

        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        if (hasBase) {
            ProjectionAttributes outAttrs = ProjectionAttributes
                    .of(ProjectionKeys.componentInheritance, inheritanceSpec)
                    .with(ProjectionKeys.upgradeSourceSlot, baseSlotAddress);
            builder.output(output, outAttrs, ProjectionTags.of(ProjectionKeys.Tags.upgradeResult));
        } else {
            builder.output(output);
        }

        return ResolveResult.resolved(builder.build());
    }

    private static ItemStack resolveTrimOutputStack(
        SmithingTrimRecipe trim,
        Ingredient template,
        Ingredient base,
        Ingredient addition
    ) {
        ItemStack baseSample = firstItem(base);
        RegistryAccess registries = VanillaWorldAccess.registryAccessOrNull();
        if (!baseSample.isEmpty() && registries != null) {
            ItemStack templateSample = firstItem(template);
            ItemStack additionSample = firstItem(addition);
            Optional<Holder.Reference<TrimPattern>> pattern = templateSample.isEmpty()
                    ? Optional.empty()
                    : TrimPatterns.getFromTemplate(registries, templateSample);
            Optional<Holder.Reference<TrimMaterial>> material = additionSample.isEmpty()
                    ? Optional.empty()
                    : TrimMaterials.getFromIngredient(registries, additionSample);
            if (pattern.isPresent() && material.isPresent()) {
                ItemStack trimmed = baseSample.copyWithCount(1);
                trimmed.set(DataComponents.TRIM, new ArmorTrim(material.get(), pattern.get()));
                return trimmed;
            }
        }
        ItemStack fallback = RecipeHelper.getOutput(trim);
        if (!fallback.isEmpty()) {
            return fallback.copy();
        }
        return baseSample.isEmpty() ? ItemStack.EMPTY : baseSample.copyWithCount(1);
    }

    private static ItemStack firstItem(Ingredient ingredient) {
        if (ingredient.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack[] items = ingredient.getItems();
        for (ItemStack item : items) {
            if (!item.isEmpty()) {
                return item;
            }
        }
        return ItemStack.EMPTY;
    }

    private static Ingredient nonNull(@Nullable Ingredient ingredient) {
        return ingredient == null ? Ingredient.EMPTY : ingredient;
    }

    @Override
    public String toString() {
        return "SmithingRecipeSystem";
    }
}
