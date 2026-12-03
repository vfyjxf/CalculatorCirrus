package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.api.recipe.ore.OreFluidEntryFermenter;
import com.buuz135.industrial.api.recipe.ore.OreFluidEntryRaw;
import com.buuz135.industrial.api.recipe.ore.OreFluidEntrySieve;
import com.buuz135.industrial.fluid.OreTitaniumFluidType;
import com.buuz135.industrial.module.ModuleCore;
import com.buuz135.industrial.module.ModuleResourceProduction;
import com.hrznstudio.titanium.util.TagUtil;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Native Industrial Foregoing 5x ore-processing chain systems ({@code ore_washer}, {@code fermenter},
 * {@code ore_sieve}), derived directly from {@code c:raw_materials/*} tags via IF's own
 * {@link OreTitaniumFluidType} API (matching {@code JEICustomPlugin}).
 */
final class OreProcessingRecipeSystems {

    private static final String rawMaterialsPrefix = "raw_materials/";

    private OreProcessingRecipeSystems() {
    }

    static List<ResourceLocation> validRawMaterialTags() {
        List<ResourceLocation> tags = new ArrayList<>();
        BuiltInRegistries.ITEM.getTagNames().forEach(tagKey -> {
            ResourceLocation loc = tagKey.location();
            if ("c".equals(loc.getNamespace()) && loc.getPath().startsWith(rawMaterialsPrefix) && OreTitaniumFluidType.isValid(loc)) {
                tags.add(loc);
            }
        });
        return tags;
    }

    private static ResourceLocation stageId(String stage, ResourceLocation rawTag) {
        String material = rawTag.getPath().substring(rawMaterialsPrefix.length());
        return ResourceLocation.fromNamespaceAndPath("industrialforegoing", stage + "/" + material);
    }

    static final class OreWasherRecipeSystem extends BasicRecipeSystem<OreWasherRecipeSystem.WasherEntry> {

        static final Namespace systemId = Namespace.of("industrialforegoing", "ore_washer");

        record WasherEntry(ResourceLocation id, OreFluidEntryRaw entry) {}

        OreWasherRecipeSystem() {
            super(systemId);
        }

        @Override
        public Class<?> basicType() {
            return WasherEntry.class;
        }

        @Override
        public ResourceLocation getId(WasherEntry recipe) {
            return recipe.id();
        }

        @Override
        public @Nullable WasherEntry findRecipe(String uniqueId) {
            ResourceLocation id = ResourceLocation.tryParse(uniqueId);
            return id == null ? null : findRecipe(id);
        }

        @Override
        public @Nullable WasherEntry findRecipe(ResourceLocation registryName) {
            for (WasherEntry entry : allRecipes()) {
                if (entry.id().equals(registryName)) {
                    return entry;
                }
            }
            return null;
        }

        @Override
        public int hash(WasherEntry recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(WasherEntry first, WasherEntry second) {
            return Objects.equals(first.id(), second.id());
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, WasherEntry recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, WasherEntry recipe) {
            OreFluidEntryRaw raw = recipe.entry();
            InputContent oreInput = InputContent.fromItemTag(raw.getOre(), 1);
            InputContent meatInput = InputContent.fromFluidStack(raw.getInput());
            OutputContent output = OutputContent.fromFluidStack(raw.getOutput());
            if (oreInput.isEmpty() || meatInput.isEmpty() || output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                    .input(oreInput)
                    .input(meatInput)
                    .output(output)
                    .build();
            return ResolveResult.resolved(projection);
        }

        @Override
        public MachineEntry conventionMachine() {
            return MachineEntries.of(ModuleResourceProduction.WASHING_FACTORY);
        }

        @Override
        public @Unmodifiable RichIterable<WasherEntry> allRecipes() {
            List<WasherEntry> entries = new ArrayList<>();
            FluidStack meat = new FluidStack(ModuleCore.MEAT.getSourceFluid().get(), 100);
            for (ResourceLocation rawLoc : validRawMaterialTags()) {
                TagKey<Item> oreTag = TagUtil.getItemTag(rawLoc);
                FluidStack out = OreTitaniumFluidType.getFluidWithTag(ModuleCore.RAW_ORE_MEAT, 100, rawLoc);
                entries.add(new WasherEntry(stageId("ore_washer", rawLoc), new OreFluidEntryRaw(oreTag, meat.copy(), out)));
            }
            return Lists.immutable.withAll(entries);
        }
    }

    static final class FermentationStationRecipeSystem extends BasicRecipeSystem<FermentationStationRecipeSystem.FermenterEntry> {

        static final Namespace systemId = Namespace.of("industrialforegoing", "fermenter");

        record FermenterEntry(ResourceLocation id, OreFluidEntryFermenter entry) {}

        FermentationStationRecipeSystem() {
            super(systemId);
        }

        @Override
        public Class<?> basicType() {
            return FermenterEntry.class;
        }

        @Override
        public ResourceLocation getId(FermenterEntry recipe) {
            return recipe.id();
        }

        @Override
        public @Nullable FermenterEntry findRecipe(String uniqueId) {
            ResourceLocation id = ResourceLocation.tryParse(uniqueId);
            return id == null ? null : findRecipe(id);
        }

        @Override
        public @Nullable FermenterEntry findRecipe(ResourceLocation registryName) {
            for (FermenterEntry entry : allRecipes()) {
                if (entry.id().equals(registryName)) {
                    return entry;
                }
            }
            return null;
        }

        @Override
        public int hash(FermenterEntry recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(FermenterEntry first, FermenterEntry second) {
            return Objects.equals(first.id(), second.id());
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, FermenterEntry recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, FermenterEntry recipe) {
            OreFluidEntryFermenter fermenter = recipe.entry();
            InputContent input = InputContent.fromFluidStack(fermenter.getInput());
            OutputContent output = OutputContent.fromFluidStack(fermenter.getOutput());
            if (input.isEmpty() || output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                    .input(input)
                    .output(output)
                    .build();
            return ResolveResult.resolved(projection);
        }

        @Override
        public MachineEntry conventionMachine() {
            return MachineEntries.of(ModuleResourceProduction.FERMENTATION_STATION);
        }

        @Override
        public @Unmodifiable RichIterable<FermenterEntry> allRecipes() {
            List<FermenterEntry> entries = new ArrayList<>();
            for (ResourceLocation rawLoc : validRawMaterialTags()) {
                FluidStack in = OreTitaniumFluidType.getFluidWithTag(ModuleCore.RAW_ORE_MEAT, 100, rawLoc);
                FluidStack out = OreTitaniumFluidType.getFluidWithTag(ModuleCore.FERMENTED_ORE_MEAT, 200, rawLoc);
                entries.add(new FermenterEntry(stageId("fermenter", rawLoc), new OreFluidEntryFermenter(in, out)));
            }
            return Lists.immutable.withAll(entries);
        }
    }

    static final class FluidSieveRecipeSystem extends BasicRecipeSystem<FluidSieveRecipeSystem.SieveEntry> {

        static final Namespace systemId = Namespace.of("industrialforegoing", "ore_sieve");

        record SieveEntry(ResourceLocation id, OreFluidEntrySieve entry) {}

        FluidSieveRecipeSystem() {
            super(systemId);
        }

        @Override
        public Class<?> basicType() {
            return SieveEntry.class;
        }

        @Override
        public ResourceLocation getId(SieveEntry recipe) {
            return recipe.id();
        }

        @Override
        public @Nullable SieveEntry findRecipe(String uniqueId) {
            ResourceLocation id = ResourceLocation.tryParse(uniqueId);
            return id == null ? null : findRecipe(id);
        }

        @Override
        public @Nullable SieveEntry findRecipe(ResourceLocation registryName) {
            for (SieveEntry entry : allRecipes()) {
                if (entry.id().equals(registryName)) {
                    return entry;
                }
            }
            return null;
        }

        @Override
        public int hash(SieveEntry recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(SieveEntry first, SieveEntry second) {
            return Objects.equals(first.id(), second.id());
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, SieveEntry recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, SieveEntry recipe) {
            OreFluidEntrySieve sieve = recipe.entry();
            InputContent fluidIn = InputContent.fromFluidStack(sieve.getInput());
            InputContent sandIn = InputContent.fromItemTag(sieve.getSieveItem(), 1);
            OutputContent output = OutputContent.fromItemStack(sieve.getOutput());
            if (fluidIn.isEmpty() || sandIn.isEmpty() || output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                    .input(fluidIn)
                    .input(sandIn)
                    .output(output)
                    .build();
            return ResolveResult.resolved(projection);
        }

        @Override
        public MachineEntry conventionMachine() {
            return MachineEntries.of(ModuleResourceProduction.FLUID_SIEVING_MACHINE);
        }

        @Override
        public @Unmodifiable RichIterable<SieveEntry> allRecipes() {
            List<SieveEntry> entries = new ArrayList<>();
            for (ResourceLocation rawLoc : validRawMaterialTags()) {
                ResourceLocation dustLoc = ResourceLocation.fromNamespaceAndPath(
                    rawLoc.getNamespace(),
                    "dusts/" + rawLoc.getPath().substring(rawMaterialsPrefix.length())
                );
                ItemStack dust = TagUtil.getItemWithPreference(TagUtil.getItemTag(dustLoc));
                if (dust.isEmpty()) {
                    continue;
                }
                FluidStack in = OreTitaniumFluidType.getFluidWithTag(ModuleCore.FERMENTED_ORE_MEAT, 100, rawLoc);
                entries.add(new SieveEntry(stageId("ore_sieve", rawLoc), new OreFluidEntrySieve(in, dust, ItemTags.SAND)));
            }
            return Lists.immutable.withAll(entries);
        }
    }
}
