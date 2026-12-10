package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apotheosis.Apoth;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.SmithingRecipeSystem;

/**
 * Isolated Apotheosis registrar instantiated only when {@code apotheosis} is loaded.
 */
final class ApotheosisRegistrar implements IntegrationRegistrar {

    private static final String modId = "apotheosis";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new SalvagingRecipeSystem());
        register.registerSystem(new GemCuttingRecipeSystem());
        register.registerExtension(SmithingRecipeSystem.key, new ApotheosisSmithingExtension());
        register.registerExtension(CraftingRecipeSystem.key, new ApotheosisCraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            SalvagingRecipeSystem.systemId,
            MachineEntries.of(Apoth.Blocks.SALVAGING_TABLE.value())
        );
        register.registerMachineForSystem(
            GemCuttingRecipeSystem.systemId,
            MachineEntries.of(Apoth.Blocks.GEM_CUTTING_TABLE.value())
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.grindstone, SalvagingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.optIn, SalvagingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, GemCuttingRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "salvaging", "gem_cutting");
    }
}
