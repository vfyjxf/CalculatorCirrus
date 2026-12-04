package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.extendedcrafting.init.ModBlocks;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.IngredientResolverRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;

/**
 * Isolated Extended Crafting registrar instantiated only when {@code extendedcrafting} is loaded.
 */
final class ExtendedCraftingRegistrar implements IntegrationRegistrar {

    private static final String modId = "extendedcrafting";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new CombinationRecipeSystem());
        register.registerSystem(new CompressorRecipeSystem());
        register.registerSystem(new EnderCrafterRecipeSystem());
        register.registerSystem(new FluxCrafterRecipeSystem());
        register.registerSystem(ExtendedTableRecipeSystem.basic());
        register.registerSystem(ExtendedTableRecipeSystem.advanced());
        register.registerSystem(ExtendedTableRecipeSystem.elite());
        register.registerSystem(ExtendedTableRecipeSystem.ultimate());

        var higherTierPolicy = new ExtendedTableRecipeSystem.HigherTierTablePolicyExtension();
        register.registerExtension(ExtendedTableRecipeSystem.basicKey, higherTierPolicy);
        register.registerExtension(ExtendedTableRecipeSystem.advancedKey, higherTierPolicy);
        register.registerExtension(ExtendedTableRecipeSystem.eliteKey, higherTierPolicy);
        register.registerExtension(CraftingRecipeSystem.key, new CucumberCraftingExtension());
    }

    @Override
    public void registerIngredientResolver(IngredientResolverRegister register) {
        register.registerIngredientResolver(
            CirrusTypes.IngredientResolvers.custom,
            CucumberIngredientWithCountResolver.instance
        );
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            CombinationRecipeSystem.systemId,
            MachineEntries.of(ModBlocks.CRAFTING_CORE.get(), ModBlocks.PEDESTAL.get())
        );
        register.registerMachineForSystem(
            CompressorRecipeSystem.systemId,
            MachineEntries.of(ModBlocks.COMPRESSOR.get())
        );
        register.registerMachineForSystem(
            EnderCrafterRecipeSystem.systemId,
            MachineEntries.of(
                ModBlocks.ENDER_CRAFTER.get(),
                ModBlocks.AUTO_ENDER_CRAFTER.get(),
                ModBlocks.ENDER_ALTERNATOR.get()
            )
        );
        register.registerMachineForSystem(
            FluxCrafterRecipeSystem.systemId,
            MachineEntries.of(
                ModBlocks.FLUX_CRAFTER.get(),
                ModBlocks.AUTO_FLUX_CRAFTER.get(),
                ModBlocks.FLUX_ALTERNATOR.get()
            )
        );
        register.registerMachineForSystem(
            ExtendedTableRecipeSystem.basicSystemId,
            MachineEntries.of(ModBlocks.BASIC_TABLE.get(), ModBlocks.BASIC_AUTO_TABLE.get())
        );
        register.registerMachineForSystem(
            ExtendedTableRecipeSystem.advancedSystemId,
            MachineEntries.of(ModBlocks.ADVANCED_TABLE.get(), ModBlocks.ADVANCED_AUTO_TABLE.get())
        );
        register.registerMachineForSystem(
            ExtendedTableRecipeSystem.eliteSystemId,
            MachineEntries.of(ModBlocks.ELITE_TABLE.get(), ModBlocks.ELITE_AUTO_TABLE.get())
        );
        register.registerMachineForSystem(
            ExtendedTableRecipeSystem.ultimateSystemId,
            MachineEntries.of(ModBlocks.ULTIMATE_TABLE.get(), ModBlocks.ULTIMATE_AUTO_TABLE.get())
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CombinationRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CompressorRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, EnderCrafterRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, EnderCrafterRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, FluxCrafterRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, FluxCrafterRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, ExtendedTableRecipeSystem.basicSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ExtendedTableRecipeSystem.basicSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, ExtendedTableRecipeSystem.advancedSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ExtendedTableRecipeSystem.advancedSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, ExtendedTableRecipeSystem.eliteSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ExtendedTableRecipeSystem.eliteSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.crafting, ExtendedTableRecipeSystem.ultimateSystemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ExtendedTableRecipeSystem.ultimateSystemId);

        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "combination",
            "compressor",
            "ender_crafting",
            "flux_crafting",
            "basic_crafting",
            "advanced_crafting",
            "elite_crafting",
            "ultimate_crafting"
        );
    }
}
