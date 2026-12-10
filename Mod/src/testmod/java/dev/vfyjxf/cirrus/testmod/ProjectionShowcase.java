package dev.vfyjxf.cirrus.testmod;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.ItemMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.ToolRepairSpec;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Unbreakable;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.registries.DeferredItem;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Dev-environment showcase items and recipes exercising every built-in GAS projection feature
 * inside live {@code runClient} / {@code testClient} / {@code unitTest} (active even when
 * {@code -Dcirrus.test.enabled=false}).
 *
 * <p>Search {@code proj_} in JEI, the {@code Cirrus Test Data} creative tab, or DatabasePage to test:
 * <ol>
 *   <li>{@code durability_plate_press} — classic durability tool ({@code proj_iron_hammer}, 64 dur, -2/craft).</li>
 *   <li>{@code electric_variant_plate_press} — electric variant of a durability tool ({@code proj_electric_hammer},
 *       64 dur + 32,000 FE {@code IEnergyStorage}): first recognized as {@code -2 dur}, then auto-converted into
 *       {@code -200 FE} (and optionally unpacked to catalyst + FE).</li>
 *   <li>{@code pure_electric_wafer_cut} — pure electric tool ({@code proj_laser_cutter}, 50,000 FE, no durability, -500 FE/craft).</li>
 *   <li>{@code unbreakable_saw_cut} — unbreakable durability tool ({@code proj_unbreakable_saw}) promoted to catalyst.</li>
 *   <li>{@code blade_repair} — material-based tool repair ({@code proj_repairable_blade} + {@code proj_repair_kit}, 25% restore).</li>
 *   <li>{@code blade_upgrade} — partial component inheritance upgrade ({@code proj_repairable_blade -> proj_upgraded_blade})
 *       with proportional damage transfer and explicit output mutation.</li>
 *   <li>{@code fluid_crystal_wash} — paired {@code WATER_BUCKET -> BUCKET} fluid container return (unannotated, HIGH heuristic).</li>
 *   <li>{@code probabilistic_ore_sieve} — probabilistic drops (100% / 25% / 2%) for bulk chance normalization (Off / Strip / Average).</li>
 *   <li>{@code overclock_alloy_press} — catalyst + FE + ticks recipe for overclock and parallel batch scaling.</li>
 *   <li>{@code heuristic_self_remainder_foil} — unannotated self-remainder tool triggering HIGH {@code durabilityTool} discovery.</li>
 *   <li>{@code heuristic_electric_variant_wire} — unannotated electric durability variant triggering MEDIUM {@code poweredTool} discovery.</li>
 *   <li>{@code heuristic_pure_electric_lens} — unannotated pure FE tool triggering MEDIUM {@code poweredTool} discovery.</li>
 *   <li>{@code heuristic_blade_repair} &amp; {@code heuristic_blade_upgrade} — unannotated repair/upgrade heuristic discovery.</li>
 * </ol>
 */
public final class ProjectionShowcase {

    public static final Namespace workshopSystemId = Namespace.of(TestMod.modId, "proj_workshop");
    public static final int electricHammerCapacity = 32_000;
    public static final int laserCutterCapacity = 50_000;

    private static final Map<String, DeferredItem<Item>> registry = new LinkedHashMap<>();
    private static boolean itemsRegistered;

    private ProjectionShowcase() {}

    static synchronized void registerItems() {
        if (itemsRegistered) {
            return;
        }
        itemsRegistered = true;

        // Custom tools with real durability, self-remainder, unbreakable, and FE capabilities
        regCustom("proj_iron_hammer", () -> new SelfRemainderToolItem(new Item.Properties().durability(64)));
        regCustom("proj_electric_hammer", () -> new SelfRemainderToolItem(new Item.Properties().durability(64)));
        regCustom("proj_laser_cutter", () -> new Item(new Item.Properties().stacksTo(1)));
        regCustom(
            "proj_unbreakable_saw",
            () -> new SelfRemainderToolItem(
                new Item.Properties().durability(128).component(DataComponents.UNBREAKABLE, new Unbreakable(true))
            )
        );

        // Repairable & upgradeable equipment pair
        regCustom("proj_repairable_blade", () -> new Item(new Item.Properties().durability(250)));
        regCustom("proj_upgraded_blade", () -> new Item(new Item.Properties().durability(500)));

        // Materials, products, catalyst, and workshop machine
        reg("proj_workbench_machine");
        reg("proj_catalyst_mold");
        reg("proj_raw_alloy");
        reg("proj_repair_kit");
        reg("proj_upgrade_core");
        reg("proj_metal_plate");
        reg("proj_metal_foil");
        reg("proj_metal_wire");
        reg("proj_silicon_wafer");
        reg("proj_optical_lens");
        reg("proj_pure_crystal");
        reg("proj_rare_dust");
        reg("proj_trace_gem");
    }

    static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerItem(
            Capabilities.EnergyStorage.ITEM,
            (stack, ctx) -> new EnergyStorage(electricHammerCapacity, 1_000, 1_000, electricHammerCapacity),
            item("proj_electric_hammer")
        );
        event.registerItem(
            Capabilities.EnergyStorage.ITEM,
            (stack, ctx) -> new EnergyStorage(laserCutterCapacity, 2_000, 2_000, laserCutterCapacity),
            item("proj_laser_cutter")
        );
    }

    static void registerRecipeSystems(RecipeSystemRegister register) {
        register.registerSystem(
            new ProjectionShowcaseSystem(workshopSystemId, "proj_workbench_machine", ProjectionShowcase::buildRecipes)
        );
    }

    public static Item item(String name) {
        DeferredItem<Item> holder = registry.get(name);
        if (holder == null) {
            throw new IllegalStateException("unknown ProjectionShowcase item: " + name);
        }
        return holder.get();
    }

    private static void reg(String name) {
        registry.put(name, TestMod.registerShowcaseItem(name));
    }

    private static void regCustom(String name, Supplier<Item> factory) {
        registry.put(name, TestMod.registerShowcaseItem(name, factory));
    }

    private static List<ShowcaseRecipe> buildRecipes() {
        return List.of(
            // 1. Classic mechanical durability tool (-2 dur / craft)
            new ShowcaseRecipe(
                "durability_plate_press", entry -> RecipeProjection.builder(entry)
                        .input(
                            InputContent.fromItemStack(new ItemStack(item("proj_iron_hammer"))),
                            ProjectionAttributes.of(ProjectionKeys.durabilityCost, 2),
                            ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                        )
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_plate"))))
                        .build()
            ),

            // 2. Electric variant of a durability tool: tagged durabilityTool(-2), has IEnergyStorage -> auto-converted to FE
            new ShowcaseRecipe(
                "electric_variant_plate_press", entry -> RecipeProjection.builder(entry)
                        .input(
                            InputContent.fromItemStack(new ItemStack(item("proj_electric_hammer"))),
                            ProjectionAttributes.of(ProjectionKeys.durabilityCost, 2),
                            ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                        )
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_plate"), 2)))
                        .build()
            ),

            // 3. Pure electric tool (no durability, only IEnergyStorage 50k FE, -500 FE / craft)
            new ShowcaseRecipe(
                "pure_electric_wafer_cut", entry -> RecipeProjection.builder(entry)
                        .input(
                            InputContent.fromItemStack(new ItemStack(item("proj_laser_cutter"))),
                            ProjectionAttributes.of(ProjectionKeys.toolEnergyCost, 500L),
                            ProjectionTags.of(ProjectionKeys.Tags.poweredTool)
                        )
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .input(InputContent.fromTimeTick(40))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_silicon_wafer"), 2)))
                        .build()
            ),

            // 4. Unbreakable durability tool -> promoted to non-consumed catalyst when enabled
            new ShowcaseRecipe(
                "unbreakable_saw_cut", entry -> RecipeProjection.builder(entry)
                        .input(
                            InputContent.fromItemStack(new ItemStack(item("proj_unbreakable_saw"))),
                            ProjectionAttributes.of(ProjectionKeys.durabilityCost, 3),
                            ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                        )
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_foil"), 2)))
                        .build()
            ),

            // 5. Explicit tool repair recipe (material repair: 25% durability restored per repair kit)
            new ShowcaseRecipe(
                "blade_repair", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repair_kit"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .attribute(
                            ProjectionKeys.toolRepair,
                            ToolRepairSpec.vanillaAnvilMaterial(SlotAddress.input(0), SlotAddress.input(1))
                        )
                        .tag(ProjectionKeys.Tags.toolRepair)
                        .build()
            ),

            // 6. Explicit partial component inheritance upgrade (copies name + enchantments, scales damage, increments repair cost)
            new ShowcaseRecipe("blade_upgrade", entry -> {
                ComponentInheritanceSpec spec = ComponentInheritanceSpec.builder(SlotAddress.input(0))
                        .inheritOnly(DataComponents.CUSTOM_NAME, DataComponents.ENCHANTMENTS, DataComponents.DAMAGE)
                        .damagePolicy(ComponentInheritanceSpec.DamageTransferPolicy.preserveRatio)
                        .mutate(ComponentInheritanceSpec.ComponentMutation.incrementAnvilRepairCost())
                        .build();
                return RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_upgrade_core"))))
                        .output(
                            OutputContent.fromItemStack(new ItemStack(item("proj_upgraded_blade"))),
                            ProjectionAttributes.of(ProjectionKeys.componentInheritance, spec),
                            ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                        )
                        .build();
            }),

            // 7. Paired fluid container return (unannotated -> HIGH fluidContainer heuristic + autoFoldFluidContainers)
            new ShowcaseRecipe(
                "fluid_crystal_wash", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(Items.WATER_BUCKET)))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_pure_crystal"))))
                        .output(OutputContent.fromItemStack(new ItemStack(Items.BUCKET)))
                        .build()
            ),

            // 8. Probabilistic outputs (100% + 25% + 2% rare) for bulk chance normalization & heuristic discovery
            new ShowcaseRecipe(
                "probabilistic_ore_sieve", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .input(InputContent.fromEnergy(1_000L))
                        .input(InputContent.fromTimeTick(40))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_plate"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_rare_dust")), 1, 0.25f))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_trace_gem")), 1, 0.02f))
                        .build()
            ),

            // 9. Catalyst + FE + ticks machine recipe for overclock & parallel batch scaling
            new ShowcaseRecipe(
                "overclock_alloy_press", entry -> RecipeProjection.builder(entry)
                        .input(
                            InputContent.fromItemStack(new ItemStack(item("proj_catalyst_mold"))),
                            ProjectionAttributes.empty(),
                            ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                        )
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy")), 2))
                        .input(InputContent.fromEnergy(2_000L))
                        .input(InputContent.fromTimeTick(80))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_plate"), 2)))
                        .build()
            ),

            // 10. Unannotated self-remainder tool -> HIGH durabilityTool heuristic candidate
            new ShowcaseRecipe(
                "heuristic_self_remainder_foil", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_iron_hammer"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_foil"))))
                        .build()
            ),

            // 11. Unannotated electric durability variant -> MEDIUM poweredTool (electric variant) heuristic candidate
            new ShowcaseRecipe(
                "heuristic_electric_variant_wire", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_electric_hammer"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_raw_alloy"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_metal_wire"), 2)))
                        .build()
            ),

            // 12. Unannotated pure electric tool -> MEDIUM poweredTool heuristic candidate
            new ShowcaseRecipe(
                "heuristic_pure_electric_lens", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_laser_cutter"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_pure_crystal"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_optical_lens"))))
                        .build()
            ),

            // 13. Unannotated tool repair -> MEDIUM toolRepair heuristic candidate
            new ShowcaseRecipe(
                "heuristic_blade_repair", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repair_kit"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .build()
            ),

            // 14. Unannotated equipment upgrade -> MEDIUM componentInheritance heuristic candidate
            new ShowcaseRecipe(
                "heuristic_blade_upgrade", entry -> RecipeProjection.builder(entry)
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_repairable_blade"))))
                        .input(InputContent.fromItemStack(new ItemStack(item("proj_upgrade_core"))))
                        .output(OutputContent.fromItemStack(new ItemStack(item("proj_upgraded_blade"))))
                        .build()
            )
        );
    }

    /**
     * Damageable crafting tool that returns itself (damaged by 1) as crafting remainder.
     */
    private static final class SelfRemainderToolItem extends Item {
        SelfRemainderToolItem(Properties properties) {
            super(properties);
        }

        @Override
        public boolean hasCraftingRemainingItem(ItemStack stack) {
            return true;
        }

        @Override
        public ItemStack getCraftingRemainingItem(ItemStack itemStack) {
            ItemStack copy = itemStack.copy();
            int nextDamage = copy.getDamageValue() + 1;
            if (nextDamage >= copy.getMaxDamage()) {
                return ItemStack.EMPTY;
            }
            copy.setDamageValue(nextDamage);
            return copy;
        }
    }

    private record ShowcaseRecipe(String id, Function<RecipeEntry<ShowcaseRecipe>, RecipeProjection> builder) {}

    private static final class ProjectionShowcaseSystem implements RecipeSystem<ShowcaseRecipe> {
        private final Namespace systemId;
        private final String machineItemName;
        private final Supplier<List<ShowcaseRecipe>> recipeSupplier;
        private volatile @Nullable List<ShowcaseRecipe> cached;

        private ProjectionShowcaseSystem(
            Namespace systemId,
            String machineItemName,
            Supplier<List<ShowcaseRecipe>> recipeSupplier
        ) {
            this.systemId = systemId;
            this.machineItemName = machineItemName;
            this.recipeSupplier = recipeSupplier;
        }

        private List<ShowcaseRecipe> recipes() {
            List<ShowcaseRecipe> current = cached;
            if (current == null) {
                synchronized (this) {
                    current = cached;
                    if (current == null) {
                        current = recipeSupplier.get();
                        cached = current;
                    }
                }
            }
            return current;
        }

        @Override
        public Namespace systemId() {
            return systemId;
        }

        @Override
        public Class<?> basicType() {
            return ShowcaseRecipe.class;
        }

        @Override
        public MachineEntry conventionMachine() {
            return ItemMachineEntry.fromItemStack(new ItemStack(item(machineItemName)));
        }

        @Override
        public @Nullable ResourceLocation getId(ShowcaseRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath(TestMod.modId, systemId.path() + "/" + recipe.id());
        }

        @Override
        public @Nullable ShowcaseRecipe findRecipe(String uniqueId) {
            for (ShowcaseRecipe recipe : recipes()) {
                ResourceLocation id = getId(recipe);
                if (id != null && id.toString().equals(uniqueId)) {
                    return recipe;
                }
            }
            return null;
        }

        @Override
        public @Nullable ShowcaseRecipe findRecipe(ResourceLocation registryName) {
            for (ShowcaseRecipe recipe : recipes()) {
                if (Objects.equals(getId(recipe), registryName)) {
                    return recipe;
                }
            }
            return null;
        }

        @Override
        public int hash(ShowcaseRecipe recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(ShowcaseRecipe r1, ShowcaseRecipe r2) {
            return Objects.equals(r1.id(), r2.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, ShowcaseRecipe recipe) {
            return ResolveResult.resolved(recipe.builder().apply(RecipeEntry.of(this, recipe)));
        }

        @Override
        public RichIterable<ShowcaseRecipe> allRecipes() {
            return Lists.immutable.ofAll(recipes());
        }
    }
}
