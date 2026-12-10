package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import net.minecraft.world.level.block.Blocks;

/**
 * Isolated Apothic Enchanting registrar instantiated only when {@code apothic_enchanting} is loaded.
 */
final class ApothicEnchantingRegistrar implements IntegrationRegistrar {

    private static final String modId = "apothic_enchanting";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new ApothicEnchantingRecipeSystem());
        register.registerExtension(
            ApothicEnchantingRecipeSystem.key,
            new ApothicEnchantingRecipeSystem.EnchantingStatConstraintExtension()
        );
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            ApothicEnchantingRecipeSystem.systemId,
            MachineEntries.of(Blocks.ENCHANTING_TABLE)
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, ApothicEnchantingRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "enchanting");
    }
}
