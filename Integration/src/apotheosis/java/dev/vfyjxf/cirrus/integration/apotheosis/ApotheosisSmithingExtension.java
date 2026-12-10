package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apotheosis.affix.UnnamingRecipe;
import dev.shadowsoffire.apotheosis.socket.AddSocketsRecipe;
import dev.shadowsoffire.apotheosis.socket.SocketingRecipe;
import dev.shadowsoffire.apotheosis.socket.WithdrawalRecipe;
import dev.shadowsoffire.apotheosis.util.SizedUpgradeRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;

import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla smithing that accurately models Apotheosis's smithing
 * recipes:
 * <ul>
 *   <li>{@link SizedUpgradeRecipe}: preserves {@code addition().count() > 1} stack counts on
 *       smithing upgrades (which vanilla {@code SmithingTransformRecipe} parsing cannot read).</li>
 *   <li>{@link SocketingRecipe}, {@link AddSocketsRecipe}, {@link WithdrawalRecipe}, and
 *       {@link UnnamingRecipe}: cleanly rejected as dynamic gear-modification operations.</li>
 * </ul>
 */
public final class ApotheosisSmithingExtension implements RecipeSystemExtension<RecipeHolder<SmithingRecipe>> {

    public static final Namespace extensionId = Namespace.of("apotheosis", "smithing_extension");
    private static final int gridWidth = 3;
    private static final int gridHeight = 1;
    private static final SlotAddress baseSlotAddress = SlotAddress.inputGrid(1, 0, gridWidth);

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
    public boolean matches(RecipeHolder<SmithingRecipe> holder) {
        SmithingRecipe recipe = holder.value();
        return recipe instanceof SizedUpgradeRecipe
                || recipe instanceof SocketingRecipe
                || recipe instanceof AddSocketsRecipe
                || recipe instanceof WithdrawalRecipe
                || recipe instanceof UnnamingRecipe;
    }

    @Override
    public ParseDecision resolveOverride(
        ExtensionContext<RecipeHolder<SmithingRecipe>> context,
        RecipeHolder<SmithingRecipe> holder
    ) {
        SmithingRecipe recipe = holder.value();
        if (recipe instanceof SocketingRecipe
                || recipe instanceof AddSocketsRecipe
                || recipe instanceof WithdrawalRecipe
                || recipe instanceof UnnamingRecipe) {
            return ParseDecision.rejected(ResolveError.unsupported);
        }
        if (recipe instanceof SizedUpgradeRecipe sized) {
            ItemStack result = sized.result();
            OutputContent output = OutputContent.fromItemStack(result);
            if (output.isEmpty()) {
                return ParseDecision.rejected(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(context.system(), holder))
                    .inputGrid(gridWidth, gridHeight)
                    .tag(ProjectionKeys.Tags.componentUpgrade);

            int inputCount = 0;
            if (!sized.template().isEmpty()) {
                InputContent templateContent = InputContent.fromItemIngredient(sized.template());
                if (!templateContent.isEmpty()) {
                    builder.inputCell(0, 0, templateContent);
                    inputCount++;
                }
            }
            if (!sized.base().isEmpty()) {
                InputContent baseContent = InputContent.fromItemIngredient(sized.base());
                if (!baseContent.isEmpty()) {
                    builder.inputCell(
                        1,
                        0,
                        baseContent,
                        ProjectionAttributes.empty(),
                        ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                    );
                    inputCount++;
                }
            }
            if (sized.addition() != null && !sized.addition().ingredient().isEmpty()) {
                InputContent additionContent = InputContent.fromItemIngredient(sized.addition());
                if (!additionContent.isEmpty()) {
                    builder.inputCell(2, 0, additionContent);
                    inputCount++;
                }
            }
            if (inputCount == 0) {
                return ParseDecision.rejected(ResolveError.invalidRecipe);
            }

            ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(baseSlotAddress);
            ProjectionAttributes outAttrs = ProjectionAttributes
                    .of(ProjectionKeys.componentInheritance, inheritance)
                    .with(ProjectionKeys.upgradeSourceSlot, baseSlotAddress);
            builder.output(output, outAttrs, ProjectionTags.of(ProjectionKeys.Tags.upgradeResult));
            return ParseDecision.resolved(builder.build());
        }
        return ParseDecision.pass();
    }
}
