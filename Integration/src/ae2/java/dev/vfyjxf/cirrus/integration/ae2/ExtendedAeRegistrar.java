package dev.vfyjxf.cirrus.integration.ae2;

import com.glodblock.github.extendedae.common.EAESingletons;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.IntegrationWorldKnowledge;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;

/**
 * Isolated ExtendedAE addon registrar instantiated only when both {@code ae2} and {@code extendedae} are loaded.
 */
final class ExtendedAeRegistrar implements IntegrationRegistrar {

    private static final String modId = "extendedae";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new CircuitCutterRecipeSystem());
        register.registerSystem(new CrystalAssemblerRecipeSystem());
        register.registerSystem(new CrystalFixerRecipeSystem());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(InscriberRecipeSystem.systemId, MachineEntries.of(EAESingletons.EX_INSCRIBER));
        register.registerMachineForSystem(ChargerRecipeSystem.systemId, MachineEntries.of(EAESingletons.EX_CHARGER));
        register.registerMachineForSystem(CircuitCutterRecipeSystem.systemId, MachineEntries.of(EAESingletons.CIRCUIT_CUTTER));
        register.registerMachineForSystem(CrystalAssemblerRecipeSystem.systemId, MachineEntries.of(EAESingletons.CRYSTAL_ASSEMBLER));
        register.registerMachineForSystem(CrystalFixerRecipeSystem.systemId, MachineEntries.of(EAESingletons.CRYSTAL_FIXER));
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CircuitCutterRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CrystalAssemblerRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, CrystalFixerRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, CrystalFixerRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "circuit_cutter", "crystal_assembler", "crystal_fixer");
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                .worldLoot(EAESingletons.CONCURRENT_PROCESSOR_PRESS, true)
                .naturalResource(EAESingletons.ENTRO_CRYSTAL)
                .naturalResource(EAESingletons.ENTRO_SHARD)
                .inWorldFacility(EAESingletons.FULLY_ENTROIZED_FLUIX_BUDDING)
                .inWorldFacility(EAESingletons.MOSTLY_ENTROIZED_FLUIX_BUDDING)
                .inWorldFacility(EAESingletons.HALF_ENTROIZED_FLUIX_BUDDING)
                .inWorldFacility(EAESingletons.HARDLY_ENTROIZED_FLUIX_BUDDING)
                .build());
    }
}
