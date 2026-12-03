package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;

/**
 * Isolated Industrial Foregoing registrar instantiated only when {@code industrialforegoing} is loaded.
 */
final class IndustrialForegoingRegistrar implements IntegrationRegistrar {

    private static final String modId = "industrialforegoing";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new DissolutionChamberRecipeSystem());
        register.registerSystem(new FluidExtractorRecipeSystem());
        register.registerSystem(new LaserDrillFluidRecipeSystem());
        register.registerSystem(new LaserDrillOreRecipeSystem());
        register.registerSystem(new StoneWorkGenerateRecipeSystem());
        register.registerSystem(new CrusherRecipeSystem());
        register.registerSystem(new LatexProcessingRecipeSystem());
        register.registerSystem(new OreProcessingRecipeSystems.OreWasherRecipeSystem());
        register.registerSystem(new OreProcessingRecipeSystems.FermentationStationRecipeSystem());
        register.registerSystem(new OreProcessingRecipeSystems.FluidSieveRecipeSystem());
        register.registerExtension(LaserDrillFluidRecipeSystem.key, new LaserDrillConstraintExtension<>());
        register.registerExtension(LaserDrillOreRecipeSystem.key, new LaserDrillConstraintExtension<>());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            DissolutionChamberRecipeSystem.systemId,
            MachineEntries.of(ModuleCore.DISSOLUTION_CHAMBER)
        );
        register.registerMachineForSystem(
            FluidExtractorRecipeSystem.systemId,
            MachineEntries.of(ModuleCore.FLUID_EXTRACTOR)
        );
        register.registerMachineForSystem(
            LaserDrillFluidRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.FLUID_LASER_BASE, ModuleResourceProduction.LASER_DRILL)
        );
        register.registerMachineForSystem(
            LaserDrillOreRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.ORE_LASER_BASE, ModuleResourceProduction.LASER_DRILL)
        );
        register.registerMachineForSystem(
            StoneWorkGenerateRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.MATERIAL_STONEWORK_FACTORY)
        );
        register.registerMachineForSystem(
            CrusherRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.MATERIAL_STONEWORK_FACTORY)
        );
        register.registerMachineForSystem(
            LatexProcessingRecipeSystem.systemId,
            MachineEntries.of(ModuleCore.LATEX_PROCESSING)
        );
        register.registerMachineForSystem(
            OreProcessingRecipeSystems.OreWasherRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.WASHING_FACTORY)
        );
        register.registerMachineForSystem(
            OreProcessingRecipeSystems.FermentationStationRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.FERMENTATION_STATION)
        );
        register.registerMachineForSystem(
            OreProcessingRecipeSystems.FluidSieveRecipeSystem.systemId,
            MachineEntries.of(ModuleResourceProduction.FLUID_SIEVING_MACHINE)
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, DissolutionChamberRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, FluidExtractorRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, LaserDrillFluidRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, LaserDrillOreRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, StoneWorkGenerateRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CrusherRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, LatexProcessingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.oreProcessing, OreProcessingRecipeSystems.OreWasherRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, OreProcessingRecipeSystems.OreWasherRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.oreProcessing, OreProcessingRecipeSystems.FermentationStationRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, OreProcessingRecipeSystems.FermentationStationRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.oreProcessing, OreProcessingRecipeSystems.FluidSieveRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, OreProcessingRecipeSystems.FluidSieveRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "dissolution",
            "fluid_extractor",
            "laser_fluid",
            "laser_ore",
            "stone_work",
            "stone_work_generator",
            "ore_washer",
            "fermenter",
            "ore_sieve",
            "dummy/latex_processing"
        );
    }
}
