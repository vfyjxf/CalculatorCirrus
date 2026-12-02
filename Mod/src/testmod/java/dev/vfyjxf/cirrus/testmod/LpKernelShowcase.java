package dev.vfyjxf.cirrus.testmod;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.ItemMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.registries.DeferredItem;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Dev-environment showcase recipes exercising every flagship capability of the Unified Cone LP /
 * IRLS + Post-Solve SCC Scheduler kernel inside live {@code runClient} (active even when
 * {@code -Dcirrus.test.enabled=false}).
 *
 * <p>Search {@code lp_} in JEI or open the {@code Cirrus Test Data} creative tab to test:
 * <ol>
 *   <li>{@code lp_self_amp_gem} — self-amplifying duplication loop + expensive seed bootstrap (test qty 1 vs 8, stocked seed, and {@code retainWorkingSeed}).</li>
 *   <li>{@code lp_refined_alloy} — 5-step regenerative catalyst loop (beyond legacy &lt;=4-step macro cap).</li>
 *   <li>{@code lp_platinum_ingot} — GTCEu-style coupled multi-acid chemical loop (HCl + HNO3 + NH4Cl) with machine provisioning and byproduct surplus.</li>
 *   <li>{@code lp_synergy_core} — cross-branch co-product mutual feeding (0 waste global byproduct coupling).</li>
 *   <li>{@code lp_precision_mosaic} — mixed-batch remainder optimization (1x4 + 1x1 = 5 instead of 2x4 = 8).</li>
 *   <li>{@code lp_tagged_catalyst_product} — multi-candidate OR/Tag fuel slot natively inside a regenerative cycle.</li>
 *   <li>{@code lp_guarded_crystal} &amp; {@code lp_impossible_cycle_relic} — perpetual-motion dupe trap + sourceless dead-cycle interception and diagnostics.</li>
 *   <li>{@code lp_omni_module} &amp; {@code lp_hyper_scale_core} — shared-machine Set-Cover consolidation &amp; 10^11 dynamic-range stress chain.</li>
 * </ol>
 */
final class LpKernelShowcase {

    private static final Map<String, DeferredItem<Item>> registry = new LinkedHashMap<>();
    private static boolean itemsRegistered;

    private LpKernelShowcase() {}

    static synchronized void registerItems() {
        if (itemsRegistered) {
            return;
        }
        itemsRegistered = true;

        // Shared raw base leaves
        reg("lp_raw_shard");
        reg("lp_raw_ore");
        reg("lp_amp_dust");
        reg("lp_flux_powder");

        // Scenario 1: Self-amplifying duplication loop
        reg("lp_self_amp_gem");

        // Scenario 2: 5-step regenerative catalyst cycle
        reg("lp_cat_stage0");
        reg("lp_cat_stage1");
        reg("lp_cat_stage2");
        reg("lp_cat_stage3");
        reg("lp_cat_stage4");
        reg("lp_refined_alloy");

        // Scenario 3: Coupled multi-acid chemical line (GTCEu-style)
        reg("lp_chemical_reactor");
        reg("lp_plat_ore");
        reg("lp_water_cell");
        reg("lp_hydrogen_cell");
        reg("lp_brine_cell");
        reg("lp_acid_hcl");
        reg("lp_acid_hno3");
        reg("lp_salt_nh4cl");
        reg("lp_aqua_regia_mix");
        reg("lp_plat_sludge");
        reg("lp_nitrous_gas");
        reg("lp_spent_chlorine");
        reg("lp_spent_ammonia");
        reg("lp_slag_byproduct");
        reg("lp_platinum_ingot");

        // Scenario 4: Cross-branch co-product mutual feeding
        reg("lp_dual_ore");
        reg("lp_alpha_dust");
        reg("lp_beta_dust");
        reg("lp_synergy_core");

        // Scenario 5: Mixed-batch remainder optimization
        reg("lp_raw_slate");
        reg("lp_cut_tile");
        reg("lp_precision_mosaic");

        // Scenario 6: Multi-candidate choice inside a regenerative cycle
        reg("lp_tag_cat_a");
        reg("lp_tag_cat_b");
        reg("lp_cheap_fuel");
        reg("lp_expensive_fuel");
        reg("lp_tagged_catalyst_product");

        // Scenario 7: Dupe-loop trap + sourceless dead cycle guard
        reg("lp_dupe_a");
        reg("lp_dupe_b");
        reg("lp_dead_x");
        reg("lp_dead_y");
        reg("lp_guarded_crystal");
        reg("lp_impossible_cycle_relic");

        // Scenario 8a: Shared machine Set-Cover vs dedicated presses
        reg("lp_omni_press_machine");
        reg("lp_dedi_press_a");
        reg("lp_dedi_press_b");
        reg("lp_dedi_press_c");
        reg("lp_part_alpha");
        reg("lp_part_beta");
        reg("lp_part_gamma");
        reg("lp_omni_module");

        // Scenario 8b: 10^11 extreme dynamic-range chain (ATM10 Mekanism scale)
        reg("lp_hyper_coolant");
        reg("lp_hyper_uranium");
        reg("lp_hyper_fuel");
        reg("lp_hyper_waste");
        reg("lp_hyper_polonium");
        reg("lp_hyper_antimatter");
        reg("lp_hyper_pellet");
        reg("lp_hyper_scale_core");
    }

    static void registerRecipeSystems(RecipeSystemRegister register) {
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_synthesizer"),
                null,
                cached(LpKernelShowcase::synthesizerRecipes)
            )
        );
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_reactor"),
                "lp_chemical_reactor",
                cached(LpKernelShowcase::reactorRecipes)
            )
        );
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_omni_press"),
                "lp_omni_press_machine",
                cached(LpKernelShowcase::omniPressRecipes)
            )
        );
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_dedi_a"),
                "lp_dedi_press_a",
                cached(LpKernelShowcase::dediARecipes)
            )
        );
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_dedi_b"),
                "lp_dedi_press_b",
                cached(LpKernelShowcase::dediBRecipes)
            )
        );
        register.registerSystem(
            new LpShowcaseSystem(
                Namespace.of(TestMod.modId, "lp_dedi_c"),
                "lp_dedi_press_c",
                cached(LpKernelShowcase::dediCRecipes)
            )
        );
    }

    private static void reg(String name) {
        registry.put(name, TestMod.registerShowcaseItem(name));
    }

    private static Item item(String name) {
        DeferredItem<Item> holder = registry.get(name);
        if (holder == null) {
            throw new IllegalStateException("Unknown LpKernelShowcase item: " + name);
        }
        return holder.get();
    }

    private static InputContent in(String name, long amount) {
        return InputContent.fromItemStack(new ItemStack(item(name)), amount);
    }

    private static InputContent choice(long amount, String... names) {
        List<ContentStack<?, ?>> choices = new ArrayList<>(names.length);
        for (String name : names) {
            choices.add(ContentStack.fromStack(new ItemStack(item(name))));
        }
        return InputContent.fromStackList(choices, amount);
    }

    private static OutputContent out(String name, long amount) {
        return OutputContent.fromItemStack(new ItemStack(item(name)), amount);
    }

    private static LpRecipe r(String id, List<InputContent> inputs, List<OutputContent> outputs) {
        return new LpRecipe(id, inputs, outputs);
    }

    private static List<LpRecipe> synthesizerRecipes() {
        return List.of(
            // Scenario 1: Self-amplifying duplication loop
            r(
                "self_amp_bootstrap",
                List.of(in("lp_raw_shard", 16)),
                List.of(out("lp_self_amp_gem", 1))
            ),
            r(
                "self_amp_duplicate",
                List.of(in("lp_self_amp_gem", 1), in("lp_amp_dust", 2)),
                List.of(out("lp_self_amp_gem", 2))
            ),

            // Scenario 2: 5-step regenerative catalyst loop
            r(
                "cat5_seed_bootstrap",
                List.of(in("lp_raw_shard", 12)),
                List.of(out("lp_cat_stage0", 1))
            ),
            r(
                "cat5_step0_react",
                List.of(in("lp_cat_stage0", 1), in("lp_raw_ore", 1)),
                List.of(out("lp_cat_stage1", 1), out("lp_refined_alloy", 1))
            ),
            r("cat5_step1_wash", List.of(in("lp_cat_stage1", 1)), List.of(out("lp_cat_stage2", 1))),
            r("cat5_step2_roast", List.of(in("lp_cat_stage2", 1)), List.of(out("lp_cat_stage3", 1))),
            r("cat5_step3_cool", List.of(in("lp_cat_stage3", 1)), List.of(out("lp_cat_stage4", 1))),
            r(
                "cat5_step4_regenerate",
                List.of(in("lp_cat_stage4", 1), in("lp_flux_powder", 1)),
                List.of(out("lp_cat_stage0", 1))
            ),
            r(
                "cat5_expensive_direct_fallback",
                List.of(in("lp_raw_ore", 20)),
                List.of(out("lp_refined_alloy", 1))
            ),

            // Scenario 3: Machine & seed bootstraps for coupled chemical reactor
            r(
                "build_chemical_reactor",
                List.of(in("lp_raw_ore", 4), in("lp_raw_shard", 2)),
                List.of(out("lp_chemical_reactor", 1))
            ),
            r("seed_acid_hcl", List.of(in("lp_raw_shard", 8)), List.of(out("lp_acid_hcl", 1))),
            r("seed_acid_hno3", List.of(in("lp_raw_shard", 8)), List.of(out("lp_acid_hno3", 1))),
            r("seed_salt_nh4cl", List.of(in("lp_raw_shard", 8)), List.of(out("lp_salt_nh4cl", 1))),

            // Scenario 4: Cross-branch co-product mutual feeding
            r(
                "dual_ore_coproduce",
                List.of(in("lp_dual_ore", 1)),
                List.of(out("lp_alpha_dust", 1), out("lp_beta_dust", 1))
            ),
            r("alpha_single_expensive", List.of(in("lp_dual_ore", 3)), List.of(out("lp_alpha_dust", 1))),
            r("beta_single_expensive", List.of(in("lp_dual_ore", 3)), List.of(out("lp_beta_dust", 1))),
            r(
                "synergy_core_assemble",
                List.of(in("lp_alpha_dust", 1), in("lp_beta_dust", 1)),
                List.of(out("lp_synergy_core", 1))
            ),

            // Scenario 5: Mixed-batch remainder optimization (4-batch + 1-batch for demand 5)
            r("cut_tile_bulk4", List.of(in("lp_raw_slate", 4)), List.of(out("lp_cut_tile", 4))),
            r("cut_tile_single1", List.of(in("lp_raw_slate", 1)), List.of(out("lp_cut_tile", 1))),
            r(
                "precision_mosaic_assemble",
                List.of(in("lp_cut_tile", 5)),
                List.of(out("lp_precision_mosaic", 1))
            ),

            // Scenario 6: Multi-candidate choice slot inside a regenerative cycle
            r("tag_cat_seed", List.of(in("lp_raw_shard", 6)), List.of(out("lp_tag_cat_a", 1))),
            r("expensive_fuel_craft", List.of(in("lp_raw_shard", 12)), List.of(out("lp_expensive_fuel", 1))),
            r(
                "tag_cycle_react",
                List.of(in("lp_tag_cat_a", 1), choice(1, "lp_expensive_fuel", "lp_cheap_fuel")),
                List.of(out("lp_tag_cat_b", 1), out("lp_tagged_catalyst_product", 1))
            ),
            r("tag_cycle_regen", List.of(in("lp_tag_cat_b", 1)), List.of(out("lp_tag_cat_a", 1))),

            // Scenario 7: Dupe-loop trap + sourceless dead cycle + honest route
            r("dupe_trap_split", List.of(in("lp_dupe_a", 1)), List.of(out("lp_dupe_b", 2))),
            r("dupe_trap_return", List.of(in("lp_dupe_b", 1)), List.of(out("lp_dupe_a", 1))),
            r("dupe_trap_exploit", List.of(in("lp_dupe_a", 1)), List.of(out("lp_guarded_crystal", 1))),
            r(
                "dead_cycle_step1",
                List.of(in("lp_dead_x", 1)),
                List.of(out("lp_dead_y", 1), out("lp_guarded_crystal", 1))
            ),
            r(
                "dead_cycle_relic_step1",
                List.of(in("lp_dead_x", 1)),
                List.of(out("lp_dead_y", 1), out("lp_impossible_cycle_relic", 1))
            ),
            r("dead_cycle_step2", List.of(in("lp_dead_y", 1)), List.of(out("lp_dead_x", 1))),
            r(
                "guarded_crystal_honest",
                List.of(in("lp_raw_shard", 4), in("lp_raw_ore", 2)),
                List.of(out("lp_guarded_crystal", 1))
            ),

            // Scenario 8a: Machine builds + assembly for shared Set-Cover showcase
            r("build_omni_press", List.of(in("lp_raw_ore", 8)), List.of(out("lp_omni_press_machine", 1))),
            r("build_dedi_press_a", List.of(in("lp_raw_ore", 6)), List.of(out("lp_dedi_press_a", 1))),
            r("build_dedi_press_b", List.of(in("lp_raw_ore", 6)), List.of(out("lp_dedi_press_b", 1))),
            r("build_dedi_press_c", List.of(in("lp_raw_ore", 6)), List.of(out("lp_dedi_press_c", 1))),
            r(
                "omni_module_assemble",
                List.of(in("lp_part_alpha", 1), in("lp_part_beta", 1), in("lp_part_gamma", 1)),
                List.of(out("lp_omni_module", 1))
            ),

            // Scenario 8b: 10^11 dynamic-range chain (mirrors ATM10 Mekanism fission -> antimatter scale)
            r("hyper_centrifuge", List.of(in("lp_hyper_uranium", 1)), List.of(out("lp_hyper_fuel", 1000))),
            r(
                "hyper_fission",
                List.of(in("lp_hyper_fuel", 1), in("lp_hyper_coolant", 20_000)),
                List.of(out("lp_hyper_waste", 1))
            ),
            r("hyper_activate", List.of(in("lp_hyper_waste", 5)), List.of(out("lp_hyper_polonium", 1))),
            r("hyper_sps", List.of(in("lp_hyper_polonium", 1000)), List.of(out("lp_hyper_antimatter", 1))),
            r("hyper_crystallize", List.of(in("lp_hyper_antimatter", 1000)), List.of(out("lp_hyper_pellet", 1))),
            r("hyper_core_assemble", List.of(in("lp_hyper_pellet", 1)), List.of(out("lp_hyper_scale_core", 1)))
        );
    }

    private static List<LpRecipe> reactorRecipes() {
        // Scenario 3: Coupled 2-loop HCl + HNO3 + NH4Cl chemical chain
        return List.of(
            r(
                "plat_dissolve",
                List.of(in("lp_plat_ore", 1), in("lp_acid_hcl", 2), in("lp_acid_hno3", 1)),
                List.of(out("lp_aqua_regia_mix", 1))
            ),
            r(
                "plat_precipitate",
                List.of(in("lp_aqua_regia_mix", 1), in("lp_salt_nh4cl", 1)),
                List.of(out("lp_plat_sludge", 1), out("lp_nitrous_gas", 1))
            ),
            r(
                "plat_calcine",
                List.of(in("lp_plat_sludge", 1)),
                List.of(out("lp_platinum_ingot", 1), out("lp_spent_chlorine", 1), out("lp_spent_ammonia", 1))
            ),
            r(
                "regen_hno3",
                List.of(in("lp_nitrous_gas", 1), in("lp_water_cell", 1)),
                List.of(out("lp_acid_hno3", 1))
            ),
            r(
                "regen_hcl",
                List.of(in("lp_spent_chlorine", 1), in("lp_hydrogen_cell", 1)),
                List.of(out("lp_acid_hcl", 2))
            ),
            r(
                "regen_nh4cl",
                List.of(in("lp_spent_ammonia", 1), in("lp_brine_cell", 1)),
                List.of(out("lp_salt_nh4cl", 1), out("lp_slag_byproduct", 1))
            )
        );
    }

    private static List<LpRecipe> omniPressRecipes() {
        return List.of(
            r("omni_alpha", List.of(in("lp_raw_ore", 2)), List.of(out("lp_part_alpha", 1))),
            r("omni_beta", List.of(in("lp_raw_ore", 2)), List.of(out("lp_part_beta", 1))),
            r("omni_gamma", List.of(in("lp_raw_ore", 2)), List.of(out("lp_part_gamma", 1)))
        );
    }

    private static List<LpRecipe> dediARecipes() {
        return List.of(r("dedi_alpha", List.of(in("lp_raw_ore", 1)), List.of(out("lp_part_alpha", 1))));
    }

    private static List<LpRecipe> dediBRecipes() {
        return List.of(r("dedi_beta", List.of(in("lp_raw_ore", 1)), List.of(out("lp_part_beta", 1))));
    }

    private static List<LpRecipe> dediCRecipes() {
        return List.of(r("dedi_gamma", List.of(in("lp_raw_ore", 1)), List.of(out("lp_part_gamma", 1))));
    }

    private static Supplier<List<LpRecipe>> cached(Supplier<List<LpRecipe>> factory) {
        return new Supplier<>() {
            private volatile @Nullable List<LpRecipe> value;

            @Override
            public List<LpRecipe> get() {
                List<LpRecipe> cached = value;
                if (cached != null) {
                    return cached;
                }
                List<LpRecipe> built = factory.get();
                value = built;
                return built;
            }
        };
    }

    private record LpRecipe(String id, List<InputContent> inputs, List<OutputContent> outputs) {}

    private static final class LpShowcaseSystem implements RecipeSystem<LpRecipe> {
        private final Namespace systemId;
        private final @Nullable String machineItemName;
        private final Supplier<List<LpRecipe>> recipes;

        private LpShowcaseSystem(
            Namespace systemId,
            @Nullable String machineItemName,
            Supplier<List<LpRecipe>> recipes
        ) {
            this.systemId = systemId;
            this.machineItemName = machineItemName;
            this.recipes = recipes;
        }

        @Override
        public Namespace systemId() {
            return systemId;
        }

        @Override
        public Class<?> basicType() {
            return LpRecipe.class;
        }

        @Override
        public MachineEntry conventionMachine() {
            if (machineItemName == null) {
                return MachineEntry.empty;
            }
            return ItemMachineEntry.fromItemStack(new ItemStack(item(machineItemName)));
        }

        @Override
        public @Nullable ResourceLocation getId(LpRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath(TestMod.modId, systemId.path() + "/" + recipe.id());
        }

        @Override
        public @Nullable LpRecipe findRecipe(String uniqueId) {
            for (LpRecipe recipe : recipes.get()) {
                ResourceLocation id = getId(recipe);
                if (id != null && id.toString().equals(uniqueId)) {
                    return recipe;
                }
            }
            return null;
        }

        @Override
        public @Nullable LpRecipe findRecipe(ResourceLocation registryName) {
            for (LpRecipe recipe : recipes.get()) {
                if (Objects.equals(getId(recipe), registryName)) {
                    return recipe;
                }
            }
            return null;
        }

        @Override
        public int hash(LpRecipe recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(LpRecipe r1, LpRecipe r2) {
            return Objects.equals(r1.id(), r2.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, LpRecipe recipe) {
            return ResolveResult.resolved(
                RecipeProjection.create(RecipeEntry.of(this, recipe), recipe.inputs(), recipe.outputs())
            );
        }

        @Override
        public RichIterable<LpRecipe> allRecipes() {
            return Lists.immutable.ofAll(recipes.get());
        }
    }
}
