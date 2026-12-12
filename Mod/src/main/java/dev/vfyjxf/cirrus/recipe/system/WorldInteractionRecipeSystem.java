package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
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
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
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
import java.util.function.Supplier;

/**
 * Native vanilla in-world interaction recipes organized by interaction mechanism and machine
 * abstraction:
 * <ul>
 *     <li>{@link #waterInteraction()}: in-world water contact/filling (bottle filling, concrete
 *         hardening) whose machine is the concrete fluid {@code minecraft:water}
 *         ({@link dev.vfyjxf.cirrus.api.recipe.machine.StackMachineEntry}), which can itself be
 *         sourced or produced (for example by pouring a {@code water_bucket}).</li>
 *     <li>{@link #blockInteraction()}: composite right-click-on-block world interactions (log
 *         stripping, path flattening, copper waxing/dewaxing/scraping, dirt-to-mud, and pouring
 *         fluid buckets into the world), with tool durability modeled via
 *         {@link DurabilityContent}.</li>
 *     <li>{@link #environmentalAging()}: passive environmental exposure transformations (copper
 *         oxidation aging).</li>
 * </ul>
 */
public final class WorldInteractionRecipeSystem
        extends
            BasicRecipeSystem<WorldInteractionRecipeSystem.VanillaWorldInteractionRecipe> {

    public static final Namespace systemId = Namespace.ofMc("world_interaction");
    public static final Namespace waterInteractionSystemId = Namespace.ofMc("world_interaction/water_interaction");
    public static final Namespace blockInteractionSystemId = Namespace.ofMc("world_interaction/block_interaction");
    public static final Namespace environmentalAgingSystemId = Namespace.ofMc("world_interaction/environmental_aging");

    public static final List<Namespace> categorizedSystemIds = List.of(
        waterInteractionSystemId,
        blockInteractionSystemId,
        environmentalAgingSystemId
    );

    private static final int bucketFluidMb = 1000;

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
    private final Supplier<MachineEntry> machineSupplier;
    private volatile @Nullable MachineEntry cachedMachine;
    private volatile @Nullable CachedSnapshot cachedSlice;

    public WorldInteractionRecipeSystem() {
        this(
            systemId,
            EnumSet.allOf(Kind.class),
            () -> WorldInteractionMachineEntry.translatable(
                systemId,
                "cirrus.machine.world_interaction.general",
                "cirrus.machine.world_interaction.general_hint",
                new ItemStack(Items.GRASS_BLOCK)
            )
        );
    }

    private WorldInteractionRecipeSystem(
        Namespace id,
        EnumSet<Kind> includedKinds,
        Supplier<MachineEntry> machineSupplier
    ) {
        super(id);
        this.includedKinds = EnumSet.copyOf(includedKinds);
        this.machineSupplier = Objects.requireNonNull(machineSupplier, "machineSupplier");
    }

    /**
     * In-world water medium interactions (filling water bottles, hardening concrete powder)
     * backed by {@code minecraft:water} as a concrete fluid {@link MachineEntry}.
     */
    public static WorldInteractionRecipeSystem waterInteraction() {
        return new WorldInteractionRecipeSystem(
            waterInteractionSystemId,
            EnumSet.of(Kind.bottleWaterFill, Kind.concreteHardening),
            () -> MachineEntry.fromContentStack(ContentStack.fromContent(Fluids.WATER, bucketFluidMb))
        );
    }

    /**
     * Composite right-click-on-block world interactions (stripping logs, flattening paths,
     * waxing/dewaxing/scraping copper, converting dirt to mud, and pouring fluid buckets).
     */
    public static WorldInteractionRecipeSystem blockInteraction() {
        return new WorldInteractionRecipeSystem(
            blockInteractionSystemId,
            EnumSet.of(
                Kind.fluidPlacement,
                Kind.stripping,
                Kind.shovelFlattening,
                Kind.waxing,
                Kind.dewaxing,
                Kind.scrapingOxidation,
                Kind.dirtToMud
            ),
            () -> WorldInteractionMachineEntry.blockRightClick(
                blockInteractionSystemId,
                "cirrus.machine.world_interaction.block_interaction",
                "cirrus.machine.world_interaction.block_interaction_hint",
                new ItemStack(Items.GRASS_BLOCK)
            )
        );
    }

    /**
     * Passive environmental exposure transformations (copper oxidation aging).
     */
    public static WorldInteractionRecipeSystem environmentalAging() {
        return new WorldInteractionRecipeSystem(
            environmentalAgingSystemId,
            EnumSet.of(Kind.oxidationAging),
            () -> WorldInteractionMachineEntry.environmental(
                environmentalAgingSystemId,
                "cirrus.machine.world_interaction.environmental_aging",
                "cirrus.machine.world_interaction.environmental_aging_hint",
                new ItemStack(Items.OXIDIZED_COPPER)
            )
        );
    }

    public static List<WorldInteractionRecipeSystem> categorizedSystems() {
        return List.of(
            waterInteraction(),
            blockInteraction(),
            environmentalAging()
        );
    }

    public EnumSet<Kind> includedKinds() {
        return EnumSet.copyOf(includedKinds);
    }

    @Override
    public MachineEntry conventionMachine() {
        MachineEntry machine = cachedMachine;
        if (machine == null) {
            machine = machineSupplier.get();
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

        InputContent axeDurabilityInput = DurabilityContent.from(InputContent.fromItemTag(ItemTags.AXES, 1), 1);
        InputContent shovelDurabilityInput = DurabilityContent.from(InputContent.fromItemTag(ItemTags.SHOVELS, 1), 1);
        ItemStack waterBottleStack = PotionContents.createItemStack(Items.POTION, Potions.WATER);
        ContentStack<Item, ItemStack> waterBottleCs = ContentStack.fromStack(waterBottleStack);

        // 1. In-World Fluid Placement: Water Bucket -> Water (1000mB) + Bucket, Lava Bucket -> Lava (1000mB) + Bucket
        addIfValid(
            recipes,
            byId,
            VanillaWorldAccess.vanillaId("world_interaction", "pour_water_bucket"),
            Kind.fluidPlacement,
            List.of(InputContent.fromItemStack(new ItemStack(Items.WATER_BUCKET), 1)),
            List.of(
                OutputContent.fromFluidStack(new FluidStack(Fluids.WATER, bucketFluidMb)),
                OutputContent.fromItemStack(new ItemStack(Items.BUCKET))
            ),
            RecipeScreeningHints.empty()
        );
        addIfValid(
            recipes,
            byId,
            VanillaWorldAccess.vanillaId("world_interaction", "pour_lava_bucket"),
            Kind.fluidPlacement,
            List.of(InputContent.fromItemStack(new ItemStack(Items.LAVA_BUCKET), 1)),
            List.of(
                OutputContent.fromFluidStack(new FluidStack(Fluids.LAVA, bucketFluidMb)),
                OutputContent.fromItemStack(new ItemStack(Items.BUCKET))
            ),
            RecipeScreeningHints.empty()
        );

        // 2. Log/Wood Stripping (NeoForgeDataMaps.STRIPPABLES + AxeItem.STRIPPABLES), -1 axe durability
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
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(fromItem), 1), axeDurabilityInput),
                List.of(OutputContent.fromItemStack(new ItemStack(toItem))),
                RecipeScreeningHints.empty()
            );
        }

        // 3. Copper Waxing & Dewaxing (NeoForgeDataMaps.WAXABLES + HoneycombItem.WAXABLES)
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
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(toItem), 1), axeDurabilityInput),
                List.of(OutputContent.fromItemStack(new ItemStack(fromItem))),
                dewaxHints
            );
        }

        // 4. Copper Oxidation Aging (environmental) & Scraping (-1 axe durability)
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
                nonEmptyInputs(InputContent.fromItemStack(new ItemStack(toItem), 1), axeDurabilityInput),
                List.of(OutputContent.fromItemStack(new ItemStack(fromItem))),
                scrapeHints
            );
        }

        // 5. Concrete Powder -> Concrete (in-world Water machine, no bucket catalyst in inputs)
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
                    List.of(InputContent.fromItemStack(new ItemStack(powderItem), 1)),
                    List.of(OutputContent.fromItemStack(new ItemStack(concreteItem))),
                    RecipeScreeningHints.empty()
                );
            }
        });

        // 6. Glass Bottle -> Water Bottle (in-world Water machine, no bucket catalyst in inputs)
        if (waterBottleCs.notEmpty()) {
            addIfValid(
                recipes,
                byId,
                VanillaWorldAccess.vanillaId("world_interaction", "fill_water_bottle"),
                Kind.bottleWaterFill,
                List.of(InputContent.fromItemStack(new ItemStack(Items.GLASS_BOTTLE), 1)),
                List.of(OutputContent.fromStack(waterBottleCs, MatchStrategy.identityAndComponent)),
                RecipeScreeningHints.empty()
            );

            // 7. Dirt / Coarse Dirt / Rooted Dirt + Water Bottle -> Mud + Glass Bottle (block right-click)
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

        // 8. Shovel Path Flattening (e.g. Grass/Dirt -> Dirt Path), -1 shovel durability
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
                    nonEmptyInputs(InputContent.fromItemStack(new ItemStack(fromItem), 1), shovelDurabilityInput),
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
        fluidPlacement,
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
