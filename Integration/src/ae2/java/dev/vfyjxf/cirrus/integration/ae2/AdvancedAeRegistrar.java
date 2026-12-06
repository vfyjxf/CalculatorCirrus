package dev.vfyjxf.cirrus.integration.ae2;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.IntegrationWorldKnowledge;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import net.pedroksl.advanced_ae.common.definitions.AAEBlocks;
import net.pedroksl.advanced_ae.common.definitions.AAEItems;

/**
 * Isolated AdvancedAE addon registrar instantiated only when both {@code ae2} and {@code advanced_ae} are loaded.
 */
final class AdvancedAeRegistrar implements IntegrationRegistrar {

    private static final String modId = "advanced_ae";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new ReactionChamberRecipeSystem());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(ReactionChamberRecipeSystem.systemId, MachineEntries.of(AAEBlocks.REACTION_CHAMBER));
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ReactionChamberRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "reaction_chamber");
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                .worldLoot(AAEItems.QUANTUM_PROCESSOR_PRESS, true)
                .build());
    }
}
