package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.registry.common.block.MalumBlocks;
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
 * Isolated Malum registrar instantiated only when {@code malum} is loaded.
 */
final class MalumRegistrar implements IntegrationRegistrar {

    private static final String modId = "malum";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new SpiritInfusionRecipeSystem());
        register.registerSystem(new RuneworkingRecipeSystem());
        register.registerSystem(new SpiritFocusingRecipeSystem());
        register.registerSystem(new UnchainedTransmutationRecipeSystem());
        register.registerSystem(new VoidFavorRecipeSystem());
        register.registerSystem(new SoulBindingRecipeSystem());
        register.registerExtension(SpiritFocusingRecipeSystem.key, new SpiritFocusingRecipeSystem.FocusDurabilityExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            SpiritInfusionRecipeSystem.systemId,
            MachineEntries.of(
                MalumBlocks.SPIRIT_ALTAR.get(),
                MalumBlocks.RUNEWOOD_ITEM_PEDESTAL.get(),
                MalumBlocks.RUNEWOOD_ITEM_STAND.get()
            )
        );
        register.registerMachineForSystem(
            RuneworkingRecipeSystem.systemId,
            MachineEntries.of(MalumBlocks.RUNIC_WORKBENCH.get())
        );
        register.registerMachineForSystem(
            SpiritFocusingRecipeSystem.systemId,
            MachineEntries.of(MalumBlocks.SPIRIT_CRUCIBLE.get(), MalumBlocks.SPIRIT_CATALYZER.get())
        );
        register.registerMachineForSystem(
            UnchainedTransmutationRecipeSystem.systemId,
            MachineEntries.of(MalumBlocks.SOULWOOD_TOTEM_BASE.get(), MalumBlocks.RUNEWOOD_TOTEM_BASE.get())
        );
        register.registerMachineForSystem(
            VoidFavorRecipeSystem.systemId,
            MachineEntries.of(MalumBlocks.VOID_CONDUIT.get(), MalumBlocks.WEEPING_WELL_CENTER.get())
        );
        register.registerMachineForSystem(
            SoulBindingRecipeSystem.systemId,
            MachineEntries.of(MalumBlocks.SOUL_BRAZIER.get())
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, SpiritInfusionRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, RuneworkingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, SpiritFocusingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, SpiritFocusingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, UnchainedTransmutationRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, VoidFavorRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, SoulBindingRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "spirit_infusion",
            "runeworking",
            "spirit_focusing",
            "spirit_transmutation",
            "weeping_well"
        );
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                .inWorldFacility(MalumBlocks.VOID_CONDUIT.get())
                .inWorldFacility(MalumBlocks.WEEPING_WELL_CENTER.get())
                .build());
    }
}
