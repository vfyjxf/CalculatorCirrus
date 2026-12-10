package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.IntegrationWorldKnowledge;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import mekanism.generators.common.registries.GeneratorsBlocks;

/**
 * Isolated Mekanism Generators registrar. Instantiated only when both {@code mekanism} and
 * {@code mekanismgenerators} are loaded.
 */
final class MekanismGeneratorsRegistrar implements IntegrationRegistrar {

    private static final String modId = "mekanismgenerators";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new MekanismFissionRecipeSystem());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            MekanismFissionRecipeSystem.systemId,
            MachineEntries.of(GeneratorsBlocks.FISSION_REACTOR_CASING, GeneratorsBlocks.FISSION_REACTOR_PORT)
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.chemical, MekanismFissionRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.heavyMultiblock, MekanismFissionRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, MekanismFissionRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "fission");
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                .inWorldFacility(GeneratorsBlocks.FISSION_REACTOR_CASING)
                .inWorldFacility(GeneratorsBlocks.FISSION_REACTOR_PORT)
                .build());
    }
}
