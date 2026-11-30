package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.mixin.AxeItemAccessor;
import dev.vfyjxf.cirrus.mixin.ConcretePowderBlockAccessor;
import dev.vfyjxf.cirrus.mixin.ShovelItemAccessor;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.registries.datamaps.builtin.NeoForgeDataMaps;
import net.neoforged.neoforge.registries.datamaps.builtin.Oxidizable;
import net.neoforged.neoforge.registries.datamaps.builtin.Strippable;
import net.neoforged.neoforge.registries.datamaps.builtin.Waxable;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Native vanilla in-world interaction recipes covering data-driven local block and item conversions,
 * organized into focused categorized systems (log stripping, copper waxing, copper weathering,
 * concrete hardening, water &amp; mud conversion, and path flattening) each backed by a dedicated
 * {@link SpecialMachineEntry}.
 */
public final class WorldInteractionRecipeSystem
        extends
            BasicRecipeSystem<WorldInteractionRecipeSystem.VanillaWorldInteractionRecipe> {

    public static final Namespace systemId = Namespace.ofMc("world_interaction");
    public static final Namespace strippingSystemId = Namespace.ofMc("world_interaction/stripping");
    public static final Namespace copperWaxingSystemId = Namespace.ofMc("world_interaction/copper_waxing");
    public static final Namespace copperWeatheringSystemId = Namespace.ofMc("world_interaction/copper_weathering");
    public static final Namespace concreteHardeningSystemId = Namespace.ofMc("world_interaction/concrete_hardening");
    public static final Namespace waterConversionSystemId = Namespace.ofMc("world_interaction/water_conversion");
    public static final Namespace pathFlatteningSystemId = Namespace.ofMc("world_interaction/path_flattening");

    public static final List<Namespace> categorizedSystemIds = List.of(
        strippingSystemId,
        copperWaxingSystemId,
        copperWeatheringSystemId,
        concreteHardeningSystemId,
        waterConversionSystemId,
        pathFlatteningSystemId
    );

    private static final RecipeScreeningHints dewaxHints = RecipeScreeningHints.builder()
            .discouraged()
            .penalty(200)
            .reasonKey("cirrus.screening.world_dewax")
            .build();

    private static final RecipeScreeningHints scrapeHints = RecipeScreeningHints.builder()
            .discouraged()
            .penalty(250)
            .reasonKey("cirrus.screening.world_scrape")
            .build();

    private static final RecipeScreeningHints oxidationHints = RecipeScreeningHints.builder()
            .discouraged()
            .penalty(400)
            .reasonKey("cirrus.screening.world_oxidation")
            .build();

    private static final RecipeScreeningHints flattenHints = RecipeScreeningHints.builder()
            .discouraged()
            .penalty(200)
            .reasonKey("cirrus.screening.world_flatten")
            .build();

    private static volatile @Nullable CachedSnapshot sharedFullSnapshot;

    private final EnumSet<Kind> includedKinds;
    private final String machineTranslationKey;
    private final String machineHintKey;
    private final Item iconItem;
    private volatile @Nullable WorldInteractionMachineEntry cachedMachine;
    private volatile @Nullable CachedSnapshot cachedSlice;

    public WorldInteractionRecipeSystem() {
        this(
            systemId,
            EnumSet.allOf(Kind.class),
            "cirrus.machine.world_interaction.general",
            "cirrus.machine.world_interaction.general_hint",
            Items.GRASS_BLOCK
        );
    }

    private WorldInteractionRecipeSystem(
        Namespace id,
        EnumSet<Kind> includedKinds,
        String machineTranslationKey,
        String machineHintKey,
        Item iconItem
    ) {
        super(id);
        this.includedKinds = EnumSet.copyOf(includedKinds);
        this.machineTranslationKey = machineTranslationKey;
        this.machineHintKey = machineHintKey;
        this.iconItem = iconItem;
    }

    public static WorldInteractionRecipeSystem stripping() {
        return new WorldInteractionRecipeSystem(
            strippingSystemId,
            EnumSet.of(Kind.stripping),
            "cirrus.machine.world_interaction.stripping",
            "cirrus.machine.world_interaction.stripping_hint",
            Items.IRON_AXE
        );
    }

    public static WorldInteractionRecipeSystem copperWaxing() {
        return new WorldInteractionRecipeSystem(
            copperWaxingSystemId,
            EnumSet.of(Kind.waxing, Kind.dewaxing),
            "cirrus.machine.world_interaction.copper_waxing",
            "cirrus.machine.world_interaction.copper_waxing_hint",
            Items.HONEYCOMB
        );
    }

    public static WorldInteractionRecipeSystem copperWeathering() {
        return new WorldInteractionRecipeSystem(
            copperWeatheringSystemId,
            EnumSet.of(Kind.oxidationAging, Kind.scrapingOxidation),
            "cirrus.machine.world_interaction.copper_weathering",
            "cirrus.machine.world_interaction.copper_weathering_hint",
            Items.OXIDIZED_COPPER
        );
    }

    public static WorldInteractionRecipeSystem concreteHardening() {
        return new WorldInteractionRecipeSystem(
            concreteHardeningSystemId,
            EnumSet.of(Kind.concreteHardening),
            "cirrus.machine.world_interaction.concrete_hardening",
            "cirrus.machine.world_interaction.concrete_hardening_hint",
            Items.LIGHT_BLUE_CONCRETE
        );
    }

    public static WorldInteractionRecipeSystem waterConversion() {
        return new WorldInteractionRecipeSystem(
            waterConversionSystemId,
            EnumSet.of(Kind.bottleWaterFill, Kind.dirtToMud),
            "cirrus.machine.world_interaction.water_conversion",
            "cirrus.machine.world_interaction.water_conversion_hint",
            Items.WATER_BUCKET
        );
    }

    public static WorldInteractionRecipeSystem pathFlattening() {
        return new WorldInteractionRecipeSystem(
            pathFlatteningSystemId,
            EnumSet.of(Kind.shovelFlattening),
            "cirrus.machine.world_interaction.path_flattening",
            "cirrus.machine.world_interaction.path_flattening_hint",
            Items.IRON_SHOVEL
        );
    }

    public static List<WorldInteractionRecipeSystem> categorizedSystems() {
        return List.of(
            stripping(),
            copperWaxing(),
            copperWeathering(),
            concreteHardening(),
            waterConversion(),
            pathFlattening()
        );
    }

    public EnumSet<Kind> includedKinds() {
        return EnumSet.copyOf(includedKinds);
    }

    @Override
    public MachineEntry conventionMachine() {
        WorldInteractionMachineEntry machine = cachedMachine;
        if (machine == null) {
            machine = WorldInteractionMachineEntry.translatable(
                systemId(),
                machineTranslationKey,
                machineHintKey,
                new ItemStack(iconItem)
            );
            cachedMachine = machine;
        }
        return machine;
    }

    @Override
    public Class<?> basicType() {
        return VanillaWorldInteractionRecipe.class;
    }

    @Override
    public ResourceLocation getId(VanillaWorldInteractionRecipe recipe) {
        return recipe.id();
    }

    @Override
    public @Nullable VanillaWorldInteractionRecipe findRecipe(String uniqueId) {
        ResourceLocation id = ResourceLocation.tryParse(uniqueId);
        return id == null ? null : findRecipe(id);
    }

    @Override
    public @Nullable VanillaWorldInteractionRecipe findRecipe(ResourceLocation registryName) {
        return snapshot().byId().get(registryName);
    }

    @Override
    public int hash(VanillaWorldInteractionRecipe recipe) {
        return recipe.id().hashCode();
    }

    @Override
    public boolean sameRecipe(VanillaWorldInteractionRecipe first, VanillaWorldInteractionRecipe second) {
        return Objects.equals(first.id(), second.id());
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, VanillaWorldInteractionRecipe recipe) {
        RoutingRecipeView view = routingView(context, recipe);
        if (view == null) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(RecipeProjection.create(this, recipe, recipe.inputs(), recipe.outputs()));
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, VanillaWorldInteractionRecipe recipe) {
        if (recipe.inputs().isEmpty() || recipe.outputs().isEmpty()) {
            return null;
        }
        return new RoutingRecipeView(recipe.inputs(), recipe.outputs());
    }

    @Override
    public RecipeScreeningHints routingHints(VanillaWorldInteractionRecipe recipe) {
        return recipe.hints();
    }

    @Override
    public @Unmodifiable RichIterable<VanillaWorldInteractionRecipe> allRecipes() {
        return Lists.immutable.withAll(snapshot().recipes());
    }

    @Override
    public long lookupVersion() {
        return snapshot().version();
    }

    private CachedSnapshot snapshot() {
        long version = VanillaWorldAccess.worldEpoch();
        CachedSnapshot slice = cachedSlice;
        if (slice != null && slice.version == version) {
            return slice;
        }
        CachedSnapshot full = sharedFullSnapshot;
        if (full == null || full.version != version) {
            full = buildFullSnapshot(version);
            sharedFullSnapshot = full;
        }
        if (includedKinds.size() == Kind.values().length) {
            cachedSlice = full;
            return full;
        }
        List<VanillaWorldInteractionRecipe> filtered = new ArrayList<>();
        Map<ResourceLocation, VanillaWorldInteractionRecipe> byId = new LinkedHashMap<>();
        for (VanillaWorldInteractionRecipe recipe : full.recipes()) {
            if (includedKinds.contains(recipe.kind())) {
                filtered.add(recipe);
                byId.put(recipe.id(), recipe);
            }
        }
        CachedSnapshot built = new CachedSnapshot(version, List.copyOf(filtered), Map.copyOf(byId));
        cachedSlice = built;
        return built;
    }

    private static CachedSnapshot buildFullSnapshot(long version) {
        List<VanillaWorldInteractionRecipe> recipes = new ArrayList<>();
        Map<ResourceLocation, VanillaWorldInteractionRecipe> byId = new LinkedHashMap<>();

        InputContent axeCatalyst = InputContent.fromItemTag(ItemTags.AXES, 1, 0.0f);
        InputContent shovelCatalyst = InputContent.fromItemTag(ItemTags.SHOVELS, 1, 0.0f);
        InputContent waterBucketCatalyst = InputContent.fromItemStack(new ItemStack(Items.WATER_BUCKET), 1, 0.0f);
        ItemStack waterBottleStack = PotionContents.createItemStack(Items.POTION, Potions.WATER);
        ContentStack<Item, ItemStack> waterBottleCs = ContentStack.fromStack(waterBottleStack);

        // 1. Log/Wood Stripping (NeoForgeDataMaps.STRIPPABLES + AxeItem.STRIPPABLES)
        Map<Block, Block> strippables = collectStrippables();
        for (Map.Entry<Block, Block> entry : strippables.entrySet()) {
            Item fromItem = entry.getKey().asItem();
            Item toItem = entry.getValue().asItem();
            if (fromItem == Items.AIR || toItem == Items.AIR) {
                continue;
            }
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction/strip", itemPath(fromItem)),
                Kind.stripping,
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(fromItem), 1), axeCatalyst),
                List.of(OutputContent.fromItemStack(new ItemStack(toItem))),
                RecipeScreeningHints.empty()
            );
        }

        // 2. Copper Waxing & Dewaxing (NeoForgeDataMaps.WAXABLES + HoneycombItem.WAXABLES)
        Map<Block, Block> waxables = collectWaxables();
        for (Map.Entry<Block, Block> entry : waxables.entrySet()) {
            Item fromItem = entry.getKey().asItem();
            Item toItem = entry.getValue().asItem();
            if (fromItem == Items.AIR || toItem == Items.AIR) {
                continue;
            }
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction/wax", itemPath(fromItem)),
                Kind.waxing,
                List.of(
                    InputContent.fromItemStack(new ItemStack(fromItem), 1),
                    InputContent.fromItemStack(new ItemStack(Items.HONEYCOMB), 1)
                ),
                List.of(OutputContent.fromItemStack(new ItemStack(toItem))),
                RecipeScreeningHints.empty()
            );
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction/dewax", itemPath(toItem)),
                Kind.dewaxing,
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(toItem), 1), axeCatalyst),
                List.of(OutputContent.fromItemStack(new ItemStack(fromItem))),
                dewaxHints
            );
        }

        // 3. Copper Oxidation Aging & Scraping (NeoForgeDataMaps.OXIDIZABLES + WeatheringCopper.NEXT_BY_BLOCK)
        Map<Block, Block> oxidizables = collectOxidizables();
        for (Map.Entry<Block, Block> entry : oxidizables.entrySet()) {
            Item fromItem = entry.getKey().asItem();
            Item toItem = entry.getValue().asItem();
            if (fromItem == Items.AIR || toItem == Items.AIR) {
                continue;
            }
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction/oxidize", itemPath(fromItem)),
                Kind.oxidationAging,
                List.of(InputContent.fromItemStack(new ItemStack(fromItem), 1)),
                List.of(OutputContent.fromItemStack(new ItemStack(toItem))),
                oxidationHints
            );
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction/scrape", itemPath(toItem)),
                Kind.scrapingOxidation,
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(toItem), 1), axeCatalyst),
                List.of(OutputContent.fromItemStack(new ItemStack(fromItem))),
                scrapeHints
            );
        }

        // 4. Concrete Powder -> Concrete (water catalyst)
        BuiltInRegistries.BLOCK.holders().forEach((Holder.Reference<Block> holder) -> {
            if (holder.value() instanceof ConcretePowderBlock powder) {
                Block concrete = ((ConcretePowderBlockAccessor) powder).cirrus$concrete();
                Item powderItem = powder.asItem();
                Item concreteItem = concrete.asItem();
                if (powderItem == Items.AIR || concreteItem == Items.AIR) {
                    return;
                }
                addIfValid(
                    recipes,
                    byId,
                    VanillaWorldAccess.vanillaId("world_interaction/harden", itemPath(powderItem)),
                    Kind.concreteHardening,
                    nonEmptyInputs(InputContent.fromItemStack(new ItemStack(powderItem), 1), waterBucketCatalyst),
                    List.of(OutputContent.fromItemStack(new ItemStack(concreteItem))),
                    RecipeScreeningHints.empty()
                );
            }
        });

        // 5. Glass Bottle + Water Bucket (catalyst) -> Water Bottle
        if (waterBottleCs.notEmpty()) {
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction", "fill_water_bottle"),
                Kind.bottleWaterFill,
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(Items.GLASS_BOTTLE), 1), waterBucketCatalyst),
                List.of(OutputContent.fromStack(waterBottleCs, MatchStrategy.identityAndComponent)),
                RecipeScreeningHints.empty()
            );

            // 6. Dirt / Coarse Dirt / Rooted Dirt + Water Bottle -> Mud + Glass Bottle
            InputContent waterBottleInput = InputContent
                    .fromStack(waterBottleCs, RecipeContent.MAX_CHANCE, MatchStrategy.identityAndComponent);
            for (Item dirt : List.of(Items.DIRT, Items.COARSE_DIRT, Items.ROOTED_DIRT)) {
                addIfValid(
                    recipes,
                    byId,
                    VanillaWorldAccess.vanillaId("world_interaction/mud", itemPath(dirt)),
                    Kind.dirtToMud,
                    List.of(InputContent.fromItemStack(new ItemStack(dirt), 1), waterBottleInput),
                    List.of(
                        OutputContent.fromItemStack(new ItemStack(Items.MUD)),
                        OutputContent.fromItemStack(new ItemStack(Items.GLASS_BOTTLE))
                    ),
                    RecipeScreeningHints.empty()
                );
            }
        }

        // 7. Shovel Flattening (e.g. Grass/Dirt -> Dirt Path)
        try {
            Map<Block, BlockState> flattenables = ShovelItemAccessor.cirrus$flattenables();
            for (Map.Entry<Block, BlockState> entry : flattenables.entrySet()) {
                Item fromItem = entry.getKey().asItem();
                Item toItem = entry.getValue().getBlock().asItem();
                if (fromItem == Items.AIR || toItem == Items.AIR || fromItem == toItem) {
                    continue;
                }
                addIfValid(
                    recipes,
                    byId,
                    VanillaWorldAccess.vanillaId("world_interaction/flatten", itemPath(fromItem)),
                    Kind.shovelFlattening,
                    nonEmptyInputs(InputContent.fromItemStack(new ItemStack(fromItem), 1), shovelCatalyst),
                    List.of(OutputContent.fromItemStack(new ItemStack(toItem))),
                    flattenHints
                );
            }
        } catch (RuntimeException ignored) {}

        return new CachedSnapshot(version, List.copyOf(recipes), Map.copyOf(byId));
    }

    private static Map<Block, Block> collectStrippables() {
        Map<Block, Block> out = new LinkedHashMap<>();
        BuiltInRegistries.BLOCK.holders().forEach(holder -> {
            Strippable data = holder.getData(NeoForgeDataMaps.STRIPPABLES);
            if (data != null && data.strippedBlock() != null) {
                out.put(holder.value(), data.strippedBlock());
            }
        });
        try {
            Map<Block, Block> vanilla = AxeItemAccessor.cirrus$strippables();
            for (Map.Entry<Block, Block> entry : vanilla.entrySet()) {
                out.putIfAbsent(entry.getKey(), entry.getValue());
            }
        } catch (RuntimeException ignored) {}
        return out;
    }

    private static Map<Block, Block> collectWaxables() {
        Map<Block, Block> out = new LinkedHashMap<>();
        BuiltInRegistries.BLOCK.holders().forEach(holder -> {
            Waxable data = holder.getData(NeoForgeDataMaps.WAXABLES);
            if (data != null && data.waxed() != null) {
                out.put(holder.value(), data.waxed());
            }
        });
        try {
            Map<Block, Block> vanilla = HoneycombItem.WAXABLES.get();
            for (Map.Entry<Block, Block> entry : vanilla.entrySet()) {
                out.putIfAbsent(entry.getKey(), entry.getValue());
            }
        } catch (RuntimeException ignored) {}
        return out;
    }

    private static Map<Block, Block> collectOxidizables() {
        Map<Block, Block> out = new LinkedHashMap<>();
        BuiltInRegistries.BLOCK.holders().forEach(holder -> {
            Oxidizable data = holder.getData(NeoForgeDataMaps.OXIDIZABLES);
            if (data != null && data.nextOxidationStage() != null) {
                out.put(holder.value(), data.nextOxidationStage());
            }
        });
        try {
            Map<Block, Block> vanilla = WeatheringCopper.NEXT_BY_BLOCK.get();
            for (Map.Entry<Block, Block> entry : vanilla.entrySet()) {
                out.putIfAbsent(entry.getKey(), entry.getValue());
            }
        } catch (RuntimeException ignored) {}
        return out;
    }

    private static List<InputContent> nonEmptyInputs(InputContent... contents) {
        List<InputContent> out = new ArrayList<>(contents.length);
        for (InputContent content : contents) {
            if (content != null && !content.isEmpty()) {
                out.add(content);
            }
        }
        return List.copyOf(out);
    }

    private static void addIfValid(
        List<VanillaWorldInteractionRecipe> recipes,
        Map<ResourceLocation, VanillaWorldInteractionRecipe> byId,
        ResourceLocation id,
        Kind kind,
        List<InputContent> inputs,
        List<OutputContent> outputs,
        RecipeScreeningHints hints
    ) {
        if (inputs.isEmpty() || outputs.isEmpty() || byId.containsKey(id)) {
            return;
        }
        for (OutputContent output : outputs) {
            if (output.isEmpty()) {
                return;
            }
        }
        VanillaWorldInteractionRecipe recipe = new VanillaWorldInteractionRecipe(
            id,
            kind,
            List.copyOf(inputs),
            List.copyOf(outputs),
            hints
        );
        recipes.add(recipe);
        byId.put(id, recipe);
    }

    private static String itemPath(Item item) {
        return VanillaWorldAccess.sanitizePathSegment(BuiltInRegistries.ITEM.getKey(item));
    }

    public enum Kind {
        stripping,
        waxing,
        dewaxing,
        oxidationAging,
        scrapingOxidation,
        concreteHardening,
        bottleWaterFill,
        dirtToMud,
        shovelFlattening
    }

    public record VanillaWorldInteractionRecipe(
        ResourceLocation id,
        Kind kind,
        List<InputContent> inputs,
        List<OutputContent> outputs,
        RecipeScreeningHints hints
    ) {}

    private record CachedSnapshot(
        long version,
        List<VanillaWorldInteractionRecipe> recipes,
        Map<ResourceLocation, VanillaWorldInteractionRecipe> byId
    ) {}

    @Override
    public String toString() {
        return "WorldInteractionRecipeSystem[" + systemId() + "]";
    }
}
