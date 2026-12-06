package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.ContentTypeRegister;
import dev.vfyjxf.cirrus.api.register.JeiTypeBridgeRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.PlanningExtensionRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.IntegrationWorldKnowledge;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryRuleSet;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryRuleSet.CategoryRule;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.api.recipes.MekanismRecipe;
import mekanism.api.recipes.MekanismRecipeTypes;
import mekanism.client.recipe_viewer.jei.MekanismJEI;
import mekanism.common.content.blocktype.FactoryType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismItems;
import mekanism.common.resource.PrimaryResource;
import mekanism.common.resource.ResourceType;
import mekanism.common.tier.FactoryTier;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.ItemLike;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Isolated Mekanism core registrar. Instantiated only when {@code mekanism} is loaded.
 */
final class MekanismCoreRegistrar implements IntegrationRegistrar {

    private static final String modId = "mekanism";
    private static final Namespace modFolder = JeiCategoryNamespaces.modFolderTag(modId);

    private final List<MekanismMachineRecipeSystem<?>> machineSystems;

    MekanismCoreRegistrar() {
        this.machineSystems = List.of(
            machine("enriching", MekanismRecipeTypes.TYPE_ENRICHING, "enriching", factoryChain(FactoryType.ENRICHING), RecipeSystemTags.oreProcessing, RecipeSystemTags.automatable),
            machine("crushing", MekanismRecipeTypes.TYPE_CRUSHING, "crushing", factoryChain(FactoryType.CRUSHING), RecipeSystemTags.oreProcessing, RecipeSystemTags.automatable),
            machine("smelting", MekanismRecipeTypes.TYPE_SMELTING, "smelting", factoryChain(FactoryType.SMELTING), RecipeSystemTags.cooking, RecipeSystemTags.automatable),
            machine("combining", MekanismRecipeTypes.TYPE_COMBINING, "combining", factoryChain(FactoryType.COMBINING), RecipeSystemTags.oreProcessing, RecipeSystemTags.automatable),
            machine("purifying", MekanismRecipeTypes.TYPE_PURIFYING, "purifying", factoryChain(FactoryType.PURIFYING), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("compressing", MekanismRecipeTypes.TYPE_COMPRESSING, "compressing", factoryChain(FactoryType.COMPRESSING), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("injecting", MekanismRecipeTypes.TYPE_INJECTING, "injecting", factoryChain(FactoryType.INJECTING), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("sawing", MekanismRecipeTypes.TYPE_SAWING, "sawing", factoryChain(FactoryType.SAWING), RecipeSystemTags.cutting, RecipeSystemTags.automatable),
            machine("metallurgic_infusing", MekanismRecipeTypes.TYPE_METALLURGIC_INFUSING, "metallurgic_infusing", factoryChain(FactoryType.INFUSING), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine(
                "chemical_conversion",
                MekanismRecipeTypes.TYPE_CHEMICAL_CONVERSION,
                "chemical_conversion",
                List.of(
                    MekanismBlocks.METALLURGIC_INFUSER,
                    MekanismBlocks.PURIFICATION_CHAMBER,
                    MekanismBlocks.OSMIUM_COMPRESSOR,
                    MekanismBlocks.CHEMICAL_INJECTION_CHAMBER
                ),
                RecipeSystemTags.chemical,
                RecipeSystemTags.automatable
            ),
            machine("oxidizing", MekanismRecipeTypes.TYPE_OXIDIZING, "oxidizing", List.of(MekanismBlocks.CHEMICAL_OXIDIZER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("chemical_infusing", MekanismRecipeTypes.TYPE_CHEMICAL_INFUSING, "chemical_infusing", List.of(MekanismBlocks.CHEMICAL_INFUSER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("dissolution", MekanismRecipeTypes.TYPE_DISSOLUTION, "dissolution", List.of(MekanismBlocks.CHEMICAL_DISSOLUTION_CHAMBER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("washing", MekanismRecipeTypes.TYPE_WASHING, "washing", List.of(MekanismBlocks.CHEMICAL_WASHER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("crystallizing", MekanismRecipeTypes.TYPE_CRYSTALLIZING, "crystallizing", List.of(MekanismBlocks.CHEMICAL_CRYSTALLIZER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("activating", MekanismRecipeTypes.TYPE_ACTIVATING, "activating", List.of(MekanismBlocks.SOLAR_NEUTRON_ACTIVATOR), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("centrifuging", MekanismRecipeTypes.TYPE_CENTRIFUGING, "centrifuging", List.of(MekanismBlocks.ISOTOPIC_CENTRIFUGE), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("separating", MekanismRecipeTypes.TYPE_SEPARATING, "separating", List.of(MekanismBlocks.ELECTROLYTIC_SEPARATOR), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("evaporating", MekanismRecipeTypes.TYPE_EVAPORATING, "evaporating", List.of(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER, MekanismBlocks.THERMAL_EVAPORATION_BLOCK), RecipeSystemTags.chemical, RecipeSystemTags.heavyMultiblock, RecipeSystemTags.automatable),
            machine("reaction", MekanismRecipeTypes.TYPE_REACTION, "reaction", List.of(MekanismBlocks.PRESSURIZED_REACTION_CHAMBER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            MekanismMachineRecipeSystem.rotary(
                Namespace.of(modId, "condensentrating"),
                MekanismRecipeTypes.TYPE_ROTARY,
                MekanismMachineRecipeSystem.RotaryMode.condensentrating,
                "condensentrating",
                List.of(MekanismBlocks.ROTARY_CONDENSENTRATOR),
                List.of(RecipeSystemTags.chemical, RecipeSystemTags.automatable)
            ),
            MekanismMachineRecipeSystem.rotary(
                Namespace.of(modId, "decondensentrating"),
                MekanismRecipeTypes.TYPE_ROTARY,
                MekanismMachineRecipeSystem.RotaryMode.decondensentrating,
                "decondensentrating",
                List.of(MekanismBlocks.ROTARY_CONDENSENTRATOR),
                List.of(RecipeSystemTags.chemical, RecipeSystemTags.automatable)
            ),
            machine("painting", MekanismRecipeTypes.TYPE_PAINTING, "painting", List.of(MekanismBlocks.PAINTING_MACHINE), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("pigment_extracting", MekanismRecipeTypes.TYPE_PIGMENT_EXTRACTING, "pigment_extracting", List.of(MekanismBlocks.PIGMENT_EXTRACTOR), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("pigment_mixing", MekanismRecipeTypes.TYPE_PIGMENT_MIXING, "pigment_mixing", List.of(MekanismBlocks.PIGMENT_MIXER), RecipeSystemTags.chemical, RecipeSystemTags.automatable),
            machine("nucleosynthesizing", MekanismRecipeTypes.TYPE_NUCLEOSYNTHESIZING, "nucleosynthesizing", List.of(MekanismBlocks.ANTIPROTONIC_NUCLEOSYNTHESIZER), RecipeSystemTags.chemical, RecipeSystemTags.automatable)
        );
    }

    private static <T extends MekanismRecipe<?>> MekanismMachineRecipeSystem<T> machine(
        String systemPath,
        Supplier<? extends RecipeType<T>> recipeType,
        String jeiCategoryPath,
        List<? extends ItemLike> machines,
        Namespace... tags
    ) {
        return new MekanismMachineRecipeSystem<>(
            Namespace.of(modId, systemPath),
            recipeType,
            jeiCategoryPath,
            machines,
            List.of(tags)
        );
    }

    private static List<ItemLike> factoryChain(FactoryType type) {
        List<ItemLike> chain = new ArrayList<>(1 + FactoryTier.values().length);
        chain.add(type.getBaseBlock());
        for (FactoryTier tier : FactoryTier.values()) {
            chain.add(MekanismBlocks.getFactory(tier, type));
        }
        return List.copyOf(chain);
    }

    @Override
    public void registerContentType(ContentTypeRegister register) {
        register.registerContentType(MekanismTypes.chemical);
        register.registerTagType(MekanismTypes.chemical, MekanismTypes.chemicalTag);
        register.registerStackType(MekanismTypes.chemical, MekanismTypes.chemicalStack);
    }

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        for (MekanismMachineRecipeSystem<?> system : machineSystems) {
            register.registerSystem(system);
        }
        register.registerSystem(new MekanismSpsRecipeSystem());
        register.registerSystem(new MekanismTierUpgradeRecipeSystem());
        register.registerExtension(CraftingRecipeSystem.key, new MekanismCraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        for (MekanismMachineRecipeSystem<?> system : machineSystems) {
            register.registerMachineForSystem(system.systemId(), system.machineEntries());
        }
        register.registerMachineForSystem(
            MekanismSpsRecipeSystem.systemId,
            MachineEntries.of(MekanismBlocks.SPS_CASING, MekanismBlocks.SPS_PORT, MekanismBlocks.SUPERCHARGED_COIL)
        );
        register.registerMachineForSystem(
            MekanismTierUpgradeRecipeSystem.systemId,
            MachineEntries.of(
                MekanismItems.BASIC_TIER_INSTALLER,
                MekanismItems.ADVANCED_TIER_INSTALLER,
                MekanismItems.ELITE_TIER_INSTALLER,
                MekanismItems.ULTIMATE_TIER_INSTALLER
            )
        );
    }

    @Override
    public void registerJeiTypeBridge(JeiTypeBridgeRegister register) {
        register.registerStackTypeBridge(MekanismTypes.chemicalStack.typeId(), MekanismJEI.TYPE_CHEMICAL);
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        for (MekanismMachineRecipeSystem<?> system : machineSystems) {
            for (Namespace tag : system.systemTags()) {
                register.registerSystemTagEntry(tag, system.systemId());
            }
            JeiCategoryNamespaces.markMirrorDuplicate(register, modId, system.jeiCategoryPath());
        }
        register.registerSystemTagEntry(RecipeSystemTags.chemical, MekanismSpsRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.heavyMultiblock, MekanismSpsRecipeSystem.systemId);
        register.registerSystemTagEntry(RecipeSystemTags.automatable, MekanismSpsRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "sps_casing");
    }

    @Override
    public void registerPlanningExtension(PlanningExtensionRegister register) {
        JeiCategoryRuleSet fallbackRules = JeiCategoryRuleSet.builder("integration/mekanism_jei")
                .category(
                    modId,
                    "painting",
                    CategoryRule.of(
                        Set.of(modFolder, RecipeSystemTags.chemical, RecipeSystemTags.automatable),
                        Set.of(CanonicalRecipeTag.recolor),
                        Set.of(),
                        RecipeEvidenceTier.tierB,
                        0.90
                    )
                )
                .modDefault(modId, CategoryRule.audited(0.88, modFolder, RecipeSystemTags.automatable))
                .build();
        register.registerRecipeMetadataEnricher(fallbackRules);
        register.registerAcquisitionEstimator(new MekanismCreativeAcquisitionEstimator());
        register.registerWorldKnowledgeProvider(() -> IntegrationWorldKnowledge.builder()
                .naturalResource(MekanismItems.FLUORITE_GEM)
                .naturalResource(MekanismItems.SALT)
                .naturalResource(MekanismItems.PROCESSED_RESOURCES.get(ResourceType.RAW, PrimaryResource.OSMIUM))
                .naturalResource(MekanismItems.PROCESSED_RESOURCES.get(ResourceType.RAW, PrimaryResource.TIN))
                .naturalResource(MekanismItems.PROCESSED_RESOURCES.get(ResourceType.RAW, PrimaryResource.LEAD))
                .naturalResource(MekanismItems.PROCESSED_RESOURCES.get(ResourceType.RAW, PrimaryResource.URANIUM))
                .inWorldFacility(MekanismBlocks.SPS_CASING)
                .build());
    }
}
