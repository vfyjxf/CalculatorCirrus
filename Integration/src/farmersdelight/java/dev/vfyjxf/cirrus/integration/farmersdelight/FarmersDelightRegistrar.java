package dev.vfyjxf.cirrus.integration.farmersdelight;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import vectorwing.farmersdelight.common.registry.ModBlocks;

/**
 * Isolated Farmer's Delight registrar instantiated only when {@code farmersdelight} is loaded.
 */
final class FarmersDelightRegistrar implements IntegrationRegistrar {

    private static final String modId = "farmersdelight";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new CuttingBoardRecipeSystem());
        register.registerSystem(new CookingPotRecipeSystem());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            CuttingBoardRecipeSystem.systemId,
            MachineEntries.of(ModBlocks.CUTTING_BOARD.get())
        );
        register.registerMachineForSystem(
            CookingPotRecipeSystem.systemId,
            MachineEntries.of(ModBlocks.COOKING_POT.get(), ModBlocks.STOVE.get())
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.cutting, CuttingBoardRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.cooking, CookingPotRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "cutting", "cooking");
    }
}
