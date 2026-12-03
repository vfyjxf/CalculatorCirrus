package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.common.content.blocktype.FactoryType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tier.FactoryTier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Direct {@link BasicRecipeSystem} for Mekanism in-world Tier Installer upgrades
 * (Basic -> Advanced -> Elite -> Ultimate across factories, tanks, cubes, bins, and transmitters),
 * constructed directly from {@link FactoryType}, {@link FactoryTier}, {@link MekanismBlocks}, and
 * {@link MekanismItems}.
 */
public final class MekanismTierUpgradeRecipeSystem extends BasicRecipeSystem<MekanismTierUpgradeRecipeSystem.TierUpgradeRecipe> {

    public static final Namespace systemId = Namespace.of("mekanism", "tier_upgrade");
    private static final SlotAddress baseSlotAddress = SlotAddress.input(0);

    private volatile @Nullable List<TierUpgradeRecipe> cachedRecipes;
    private volatile @Nullable Map<ResourceLocation, TierUpgradeRecipe> cachedById;

    public record TierUpgradeRecipe(
        ResourceLocation id,
        ItemStack baseBlock,
        ItemStack tierInstaller,
        ItemStack upgradedBlock
    ) {
        public TierUpgradeRecipe {
            baseBlock = baseBlock.copy();
            tierInstaller = tierInstaller.copy();
            upgradedBlock = upgradedBlock.copy();
        }
    }

    public MekanismTierUpgradeRecipeSystem() {
        super(systemId);
    }

    @Override
    public Class<?> basicType() {
        return TierUpgradeRecipe.class;
    }

    @Override
    public ResourceLocation getId(TierUpgradeRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable TierUpgradeRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable TierUpgradeRecipe findRecipe(ResourceLocation registryName) {
        ensureBuilt();
        Map<ResourceLocation, TierUpgradeRecipe> map = cachedById;
        return map == null ? null : map.get(registryName);
    }

    @Override
    public int hash(TierUpgradeRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(TierUpgradeRecipe first, TierUpgradeRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, TierUpgradeRecipe recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, TierUpgradeRecipe recipe) {
        if (recipe.baseBlock().isEmpty() || recipe.tierInstaller().isEmpty() || recipe.upgradedBlock().isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(baseSlotAddress);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, inheritance)
                .with(ProjectionKeys.upgradeSourceSlot, baseSlotAddress);
        RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    InputContent.fromStack(ContentStack.fromStack(CirrusTypes.Contents.itemStack, recipe.baseBlock()), MatchStrategy.identity),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(InputContent.fromItemStack(recipe.tierInstaller()))
                .output(
                    OutputContent.fromItemStack(recipe.upgradedBlock()),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
        return ResolveResult.resolved(projection);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MekanismItems.BASIC_TIER_INSTALLER);
    }

    @Override
    public @Unmodifiable RichIterable<TierUpgradeRecipe> allRecipes() {
        ensureBuilt();
        List<TierUpgradeRecipe> list = cachedRecipes;
        return list == null ? Lists.immutable.empty() : Lists.immutable.withAll(list);
    }

    private void ensureBuilt() {
        if (cachedRecipes != null) {
            return;
        }
        List<TierUpgradeRecipe> list = new ArrayList<>();
        Map<ResourceLocation, TierUpgradeRecipe> byId = new LinkedHashMap<>();

        for (FactoryType type : FactoryType.values()) {
            addUpgrade(list, byId, type.getBaseBlock(), MekanismItems.BASIC_TIER_INSTALLER, MekanismBlocks.getFactory(FactoryTier.BASIC, type));
            addChain(
                list,
                byId,
                MekanismBlocks.getFactory(FactoryTier.BASIC, type),
                MekanismBlocks.getFactory(FactoryTier.ADVANCED, type),
                MekanismBlocks.getFactory(FactoryTier.ELITE, type),
                MekanismBlocks.getFactory(FactoryTier.ULTIMATE, type)
            );
        }

        addChain(list, byId, MekanismBlocks.BASIC_ENERGY_CUBE, MekanismBlocks.ADVANCED_ENERGY_CUBE, MekanismBlocks.ELITE_ENERGY_CUBE, MekanismBlocks.ULTIMATE_ENERGY_CUBE);
        addChain(list, byId, MekanismBlocks.BASIC_FLUID_TANK, MekanismBlocks.ADVANCED_FLUID_TANK, MekanismBlocks.ELITE_FLUID_TANK, MekanismBlocks.ULTIMATE_FLUID_TANK);
        addChain(list, byId, MekanismBlocks.BASIC_CHEMICAL_TANK, MekanismBlocks.ADVANCED_CHEMICAL_TANK, MekanismBlocks.ELITE_CHEMICAL_TANK, MekanismBlocks.ULTIMATE_CHEMICAL_TANK);
        addChain(list, byId, MekanismBlocks.BASIC_BIN, MekanismBlocks.ADVANCED_BIN, MekanismBlocks.ELITE_BIN, MekanismBlocks.ULTIMATE_BIN);
        addChain(list, byId, MekanismBlocks.BASIC_INDUCTION_CELL, MekanismBlocks.ADVANCED_INDUCTION_CELL, MekanismBlocks.ELITE_INDUCTION_CELL, MekanismBlocks.ULTIMATE_INDUCTION_CELL);
        addChain(list, byId, MekanismBlocks.BASIC_INDUCTION_PROVIDER, MekanismBlocks.ADVANCED_INDUCTION_PROVIDER, MekanismBlocks.ELITE_INDUCTION_PROVIDER, MekanismBlocks.ULTIMATE_INDUCTION_PROVIDER);
        addChain(list, byId, MekanismBlocks.BASIC_UNIVERSAL_CABLE, MekanismBlocks.ADVANCED_UNIVERSAL_CABLE, MekanismBlocks.ELITE_UNIVERSAL_CABLE, MekanismBlocks.ULTIMATE_UNIVERSAL_CABLE);
        addChain(list, byId, MekanismBlocks.BASIC_MECHANICAL_PIPE, MekanismBlocks.ADVANCED_MECHANICAL_PIPE, MekanismBlocks.ELITE_MECHANICAL_PIPE, MekanismBlocks.ULTIMATE_MECHANICAL_PIPE);
        addChain(list, byId, MekanismBlocks.BASIC_PRESSURIZED_TUBE, MekanismBlocks.ADVANCED_PRESSURIZED_TUBE, MekanismBlocks.ELITE_PRESSURIZED_TUBE, MekanismBlocks.ULTIMATE_PRESSURIZED_TUBE);
        addChain(list, byId, MekanismBlocks.BASIC_LOGISTICAL_TRANSPORTER, MekanismBlocks.ADVANCED_LOGISTICAL_TRANSPORTER, MekanismBlocks.ELITE_LOGISTICAL_TRANSPORTER, MekanismBlocks.ULTIMATE_LOGISTICAL_TRANSPORTER);
        addChain(list, byId, MekanismBlocks.BASIC_THERMODYNAMIC_CONDUCTOR, MekanismBlocks.ADVANCED_THERMODYNAMIC_CONDUCTOR, MekanismBlocks.ELITE_THERMODYNAMIC_CONDUCTOR, MekanismBlocks.ULTIMATE_THERMODYNAMIC_CONDUCTOR);

        cachedRecipes = List.copyOf(list);
        cachedById = Map.copyOf(byId);
    }

    private static void addChain(
        List<TierUpgradeRecipe> list,
        Map<ResourceLocation, TierUpgradeRecipe> byId,
        ItemLike basic,
        ItemLike advanced,
        ItemLike elite,
        ItemLike ultimate
    ) {
        addUpgrade(list, byId, basic, MekanismItems.ADVANCED_TIER_INSTALLER, advanced);
        addUpgrade(list, byId, advanced, MekanismItems.ELITE_TIER_INSTALLER, elite);
        addUpgrade(list, byId, elite, MekanismItems.ULTIMATE_TIER_INSTALLER, ultimate);
    }

    private static void addUpgrade(
        List<TierUpgradeRecipe> list,
        Map<ResourceLocation, TierUpgradeRecipe> byId,
        ItemLike baseItem,
        ItemLike installerItem,
        ItemLike resultItem
    ) {
        ItemStack base = new ItemStack(baseItem);
        ItemStack installer = new ItemStack(installerItem);
        ItemStack result = new ItemStack(resultItem);
        ResourceLocation baseKey = BuiltInRegistries.ITEM.getKey(base.getItem());
        ResourceLocation resultKey = BuiltInRegistries.ITEM.getKey(result.getItem());
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
            "mekanism",
            "tier_upgrade/" + baseKey.getPath() + "_to_" + resultKey.getPath()
        );
        TierUpgradeRecipe recipe = new TierUpgradeRecipe(id, base, installer, result);
        list.add(recipe);
        byId.put(id, recipe);
    }
}
