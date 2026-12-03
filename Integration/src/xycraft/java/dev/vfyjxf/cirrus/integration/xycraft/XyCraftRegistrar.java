package dev.vfyjxf.cirrus.integration.xycraft;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import tv.soaryn.xycraft.machines.content.registries.MachinesContent;

/**
 * Isolated XyCraft Machines registrar instantiated only when {@code xycraft_machines} is loaded.
 */
final class XyCraftRegistrar implements IntegrationRegistrar {

    private static final String modId = "xycraft_machines";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new ExtractorRecipeSystem());
        register.registerSystem(new SolidifierRecipeSystem());
        register.registerSystem(new XyCraftProducerSystems.CrusherSystem());
        register.registerSystem(new XyCraftProducerSystems.SquasherSystem());
        register.registerSystem(new XyCraftProducerSystems.RefinerySystem());
        register.registerSystem(new XyCraftProducerSystems.CentrifugeSystem());
        register.registerSystem(new XyCraftProducerSystems.BlenderSystem());
        register.registerSystem(new XyCraftProducerSystems.CryoChamberSystem());
        register.registerSystem(new XyCraftProducerSystems.ArkMelterSystem());
        register.registerSystem(new XyCraftProducerSystems.OreTapSystem());
        register.registerSystem(new XyCraftProducerSystems.AtmosphericVacuumSystem());

        register.registerExtension(XyCraftProducerSystems.CrusherSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("crusher"));
        register.registerExtension(XyCraftProducerSystems.SquasherSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("squasher"));
        register.registerExtension(XyCraftProducerSystems.RefinerySystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("refinery"));
        register.registerExtension(XyCraftProducerSystems.CentrifugeSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("centrifuge"));
        register.registerExtension(XyCraftProducerSystems.BlenderSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("blender"));
        register.registerExtension(XyCraftProducerSystems.CryoChamberSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("cryochamber"));
        register.registerExtension(XyCraftProducerSystems.ArkMelterSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("arkmelter"));
        register.registerExtension(XyCraftProducerSystems.OreTapSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("oretap"));
        register.registerExtension(XyCraftProducerSystems.AtmosphericVacuumSystem.key, new XyCraftRuleHelper.StageConstraintExtension<>("atmospheric_vacuum"));
        register.registerExtension(
            XyCraftProducerSystems.AtmosphericVacuumSystem.key,
            new XyCraftProducerSystems.AtmosphericVacuumSystem.BiomeConstraintExtension()
        );
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            ExtractorRecipeSystem.systemId,
            MachineEntries.of(MachinesContent.Block.Extractor)
        );
        register.registerMachineForSystem(
            SolidifierRecipeSystem.systemId,
            MachineEntries.of(MachinesContent.Block.MachineBase)
        );
        var baseMachine = MachineEntries.of(MachinesContent.Block.MachineBase);
        register.registerMachineForSystem(XyCraftProducerSystems.CrusherSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.SquasherSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.RefinerySystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.CentrifugeSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.BlenderSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.CryoChamberSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.ArkMelterSystem.systemId, baseMachine);
        register.registerMachineForSystem(XyCraftProducerSystems.OreTapSystem.systemId, baseMachine);
        register.registerMachineForSystem(
            XyCraftProducerSystems.AtmosphericVacuumSystem.systemId,
            MachineEntries.of(MachinesContent.Block.NitrogenExtractor)
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, ExtractorRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, ExtractorRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, SolidifierRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.CrusherSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.SquasherSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.RefinerySystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.CentrifugeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.BlenderSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.CryoChamberSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.ArkMelterSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, XyCraftProducerSystems.OreTapSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.OreTapSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.worldInteraction, XyCraftProducerSystems.AtmosphericVacuumSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, XyCraftProducerSystems.AtmosphericVacuumSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(
            register,
            modId,
            "extractor",
            "crusher",
            "squasher",
            "refinery",
            "centrifuge",
            "blender",
            "cryochamber",
            "arkmelter"
        );
    }
}
