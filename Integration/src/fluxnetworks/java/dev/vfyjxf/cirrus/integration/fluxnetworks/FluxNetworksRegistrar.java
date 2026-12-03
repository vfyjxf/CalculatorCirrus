package dev.vfyjxf.cirrus.integration.fluxnetworks;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;
import net.minecraft.world.level.block.Blocks;
import sonar.fluxnetworks.register.RegistryBlocks;

/**
 * Isolated Flux Networks registrar instantiated only when {@code fluxnetworks} is loaded.
 */
final class FluxNetworksRegistrar implements IntegrationRegistrar {

    private static final String modId = "fluxnetworks";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new CreatingFluxRecipeSystem());
        register.registerExtension(CraftingRecipeSystem.key, new FluxNetworksCraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            CreatingFluxRecipeSystem.systemId,
            MachineEntries.of(Blocks.OBSIDIAN, RegistryBlocks.FLUX_BLOCK.get())
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, CreatingFluxRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "creating_flux");
    }
}
