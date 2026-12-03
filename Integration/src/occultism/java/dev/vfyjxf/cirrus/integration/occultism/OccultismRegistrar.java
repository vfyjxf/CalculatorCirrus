package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.registry.OccultismBlocks;
import com.klikli_dev.occultism.registry.OccultismItems;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;

/**
 * Isolated Occultism registrar instantiated only when {@code occultism} is loaded.
 */
final class OccultismRegistrar implements IntegrationRegistrar {

    private static final String modId = "occultism";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new OccultismCrushingRecipeSystem());
        register.registerSystem(new OccultismCrystallizeRecipeSystem());
        register.registerSystem(new OccultismMinerRecipeSystem());
        register.registerSystem(new OccultismRitualRecipeSystem());
        register.registerSystem(new OccultismSpiritFireRecipeSystem());
        register.registerSystem(new OccultismSpiritTradeRecipeSystem());
        register.registerExtension(OccultismCrushingRecipeSystem.key, new OccultismCrushingRecipeSystem.TierMachinePolicyExtension());
        register.registerExtension(OccultismCrystallizeRecipeSystem.key, new OccultismCrystallizeRecipeSystem.TierMachinePolicyExtension());
        register.registerExtension(OccultismRitualRecipeSystem.key, new OccultismRitualRecipeSystem.RitualRequirementExtension());
        register.registerExtension(OccultismSpiritTradeRecipeSystem.key, new OccultismSpiritTradeRecipeSystem.TraderConstraintExtension());
        register.registerExtension(CraftingRecipeSystem.key, new OccultismCraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            OccultismCrushingRecipeSystem.systemId,
            MachineEntries.of(
                OccultismItems.RITUAL_DUMMY_SUMMON_MARID_CRUSHER,
                OccultismItems.RITUAL_DUMMY_SUMMON_AFRIT_CRUSHER,
                OccultismItems.RITUAL_DUMMY_SUMMON_DJINNI_CRUSHER,
                OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_CRUSHER
            )
        );
        register.registerMachineForSystem(
            OccultismCrystallizeRecipeSystem.systemId,
            MachineEntries.of(
                OccultismItems.RITUAL_DUMMY_SUMMON_MARID_CRYSTALLIZER,
                OccultismItems.RITUAL_DUMMY_SUMMON_AFRIT_CRYSTALLIZER,
                OccultismItems.RITUAL_DUMMY_SUMMON_DJINNI_CRYSTALLIZER,
                OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_CRYSTALLIZER
            )
        );
        register.registerMachineForSystem(
            OccultismMinerRecipeSystem.systemId,
            MachineEntries.of(OccultismBlocks.DIMENSIONAL_MINESHAFT)
        );
        register.registerMachineForSystem(
            OccultismRitualRecipeSystem.systemId,
            MachineEntries.of(OccultismBlocks.GOLDEN_SACRIFICIAL_BOWL, OccultismBlocks.SACRIFICIAL_BOWL)
        );
        register.registerMachineForSystem(
            OccultismSpiritFireRecipeSystem.systemId,
            MachineEntries.of(OccultismBlocks.SPIRIT_FIRE, OccultismItems.DATURA)
        );
        register.registerMachineForSystem(
            OccultismSpiritTradeRecipeSystem.systemId,
            MachineEntries.of(
                OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_OTHERSTONE_TRADER,
                OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_OTHERROCK_TRADER,
                OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_SAPLING_TRADER,
                OccultismItems.RITUAL_DUMMY_SUMMON_DJINNI_GAMBLER,
                OccultismItems.RITUAL_DUMMY_SUMMON_WONDERING_TRADER
            )
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.oreProcessing, OccultismCrushingRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.oreProcessing, OccultismCrystallizeRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, OccultismMinerRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.magicRitual, OccultismRitualRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, OccultismSpiritFireRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, OccultismSpiritTradeRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "crushing",
            "crystallize",
            "miner",
            "ritual",
            "spirit_fire",
            "spirit_trade"
        );
    }
}
