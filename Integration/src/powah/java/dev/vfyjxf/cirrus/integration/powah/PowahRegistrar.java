package dev.vfyjxf.cirrus.integration.powah;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import net.minecraft.world.level.ItemLike;
import owmii.powah.block.Blcks;
import owmii.powah.block.Tier;

import java.util.ArrayList;
import java.util.List;

/**
 * Isolated Powah registrar instantiated only when {@code powah} is loaded.
 */
final class PowahRegistrar implements IntegrationRegistrar {

    private static final String modId = "powah";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new EnergizingRecipeSystem());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        List<ItemLike> machines = new ArrayList<>();
        machines.add(Blcks.ENERGIZING_ORB.get());
        for (Tier tier : Tier.getNormalVariants()) {
            machines.add(Blcks.ENERGIZING_ROD.get(tier));
        }
        register.registerMachineForSystem(EnergizingRecipeSystem.systemId, MachineEntries.ofAll(machines));
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, EnergizingRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "energizing");
    }
}
