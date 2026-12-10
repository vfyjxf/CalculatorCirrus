package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.IntegrationWorldKnowledge;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;

/**
 * Isolated AE2 core registrar instantiated only when {@code ae2} is loaded.
 */
final class Ae2CoreRegistrar implements IntegrationRegistrar {

    private static final String modId = "ae2";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new InscriberRecipeSystem());
        register.registerSystem(new ChargerRecipeSystem());
        register.registerSystem(new TransformRecipeSystem());
        register.registerSystem(new EntropyRecipeSystem());
        register.registerSystem(new CraftingUnitTransformRecipeSystem());
        register.registerSystem(new StorageCellDisassemblyRecipeSystem());
        register.registerSystem(new CertusGrowthRecipeSystem());
        register.registerSystem(new CondenserRecipeSystem());
        register.registerExtension(TransformRecipeSystem.key, new TransformRecipeSystem.CircumstanceConstraintExtension());
        register.registerExtension(EntropyRecipeSystem.key, new EntropyRecipeSystem.ModeConstraintExtension());
        register.registerExtension(CraftingRecipeSystem.key, new Ae2CraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(InscriberRecipeSystem.systemId, MachineEntries.of(AEBlocks.INSCRIBER));
        register.registerMachineForSystem(ChargerRecipeSystem.systemId, MachineEntries.of(AEBlocks.CHARGER));
        register.registerMachineForSystem(EntropyRecipeSystem.systemId, MachineEntries.of(AEItems.ENTROPY_MANIPULATOR));
        register.registerMachineForSystem(
            CraftingUnitTransformRecipeSystem.systemId,
            MachineEntries.of(AEBlocks.CRAFTING_UNIT)
        );
        register.registerMachineForSystem(
            StorageCellDisassemblyRecipeSystem.systemId,
            MachineEntries.of(AEItems.ITEM_CELL_HOUSING, AEItems.FLUID_CELL_HOUSING)
        );
        register.registerMachineForSystem(
            CertusGrowthRecipeSystem.systemId,
            MachineEntries.of(AEBlocks.GROWTH_ACCELERATOR, AEBlocks.FLAWLESS_BUDDING_QUARTZ)
        );
        register.registerMachineForSystem(CondenserRecipeSystem.systemId, MachineEntries.of(AEBlocks.CONDENSER));
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, InscriberRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ChargerRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, TransformRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, EntropyRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, CraftingUnitTransformRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.optIn, StorageCellDisassemblyRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, CertusGrowthRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CondenserRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "inscriber",
            "charger",
            "item_transformation",
            "entropy",
            "certus_growth",
            "condenser"
        );
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                // AE2 meteorite presses: reusable catalysts found in world meteorites (only self-cloning via inscriber)
                .worldLoot(AEItems.CALCULATION_PROCESSOR_PRESS, true)
                .worldLoot(AEItems.ENGINEERING_PROCESSOR_PRESS, true)
                .worldLoot(AEItems.LOGIC_PROCESSOR_PRESS, true)
                .worldLoot(AEItems.SILICON_PRESS, true)
                .worldLoot(AEItems.NAME_PRESS, true)
                // Natural meteorite / worldgen resources
                .naturalResource(AEBlocks.SKY_STONE_BLOCK)
                .naturalResource(AEItems.CERTUS_QUARTZ_CRYSTAL)
                .naturalResource(AEItems.CERTUS_QUARTZ_DUST)
                .naturalResource(AEItems.SKY_DUST)
                // Budding certus quartz blocks (found in meteorites / in-world transformation)
                .inWorldFacility(AEBlocks.FLAWLESS_BUDDING_QUARTZ)
                .inWorldFacility(AEBlocks.FLAWED_BUDDING_QUARTZ)
                .inWorldFacility(AEBlocks.CHIPPED_BUDDING_QUARTZ)
                .inWorldFacility(AEBlocks.DAMAGED_BUDDING_QUARTZ)
                .build());
    }
}
