package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.graph.IndexedRecipeGraph;
import dev.vfyjxf.cirrus.planning.core.lang.Fnv1a64;
import dev.vfyjxf.cirrus.planning.core.select.TechBranchClusterer;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cirrus.planning.normalize.JeiRecipeNormalizer;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * ATM 10 Sky-scale profiling harness for the recipe graph compilation pipeline:
 * {@link JeiRecipeNormalizer} -&gt; {@link DefaultRecipeGraphCompiler} -&gt; {@link DefaultPlanningService}
 * (including {@link TechBranchClusterer}).
 */
class RecipeGraphCompileProfileTest {

    private static final String[] colors = {
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"
    };

    private static final String[] materials = {
            "iron", "gold", "copper", "tin", "lead", "silver", "nickel", "aluminum",
            "osmium", "uranium", "platinum", "zinc", "steel", "bronze", "electrum", "invar",
            "allthemodium", "vibranium", "unobtainium", "netherite", "diamond", "emerald", "quartz", "certus"
    };

    private static final String[] productForms = {
            "plate", "gear", "rod", "wire", "sword", "pickaxe", "axe", "helmet", "chestplate", "casing"
    };

    public static void main(String[] args) {
        int targetRecipes = args.length > 0 ? Integer.parseInt(args[0]) : 80_000;
        int resourceCount = args.length > 1 ? Integer.parseInt(args[1]) : 16_000;
        int tagCount = args.length > 2 ? Integer.parseInt(args[2]) : 240;
        int runs = args.length > 3 ? Integer.parseInt(args[3]) : 3;
        runProfile(targetRecipes, resourceCount, tagCount, runs);
    }

    @Test
    void deterministicCompilationSanity() {
        long d1 = runProfile(400, 300, 12, 1);
        long d2 = runProfile(400, 300, 12, 1);
        assertEquals(d1, d2, "Compilation digest must be deterministic across runs");
    }

    static long runProfile(int targetRecipes, int resourceCount, int tagCount, int runs) {
        List<RawRecipeRecord> catalog = generateAtm10SkyCatalog(targetRecipes, resourceCount, tagCount, 42L);
        DefaultSystemAdmissionPolicy policy = DefaultSystemAdmissionPolicy.defaults();

        long lastDigest = 0L;
        for (int run = 0; run < runs; run++) {
            System.gc();
            long heapBefore = usedHeapBytes();
            long gcCountBefore = totalGcCount();
            long gcTimeBefore = totalGcTimeMs();

            long t0 = System.nanoTime();
            JeiRecipeNormalizer.NormalizationResult norm = JeiRecipeNormalizer.normalize(catalog, List.of(), List.of());
            long t1 = System.nanoTime();

            IndexedRecipeGraph graph = new DefaultRecipeGraphCompiler().compile(
                new RawRecipeCatalogSnapshot(run + 1L, norm.normalizedRecords()),
                policy
            );
            long t2 = System.nanoTime();

            DefaultPlanningService service = new DefaultPlanningService(graph);
            long t3 = System.nanoTime();

            long gcCountAfter = totalGcCount();
            long gcTimeAfter = totalGcTimeMs();
            System.gc();
            long heapRetained = usedHeapBytes();

            long digest = computeGraphDigest(graph);
            if (run > 0 && lastDigest != digest) {
                throw new AssertionError(
                    String.format("Non-deterministic digest: %016x vs %016x", lastDigest, digest)
                );
            }
            lastDigest = digest;

            long normMs = (t1 - t0) / 1_000_000L;
            long compileMs = (t2 - t1) / 1_000_000L;
            long serviceMs = (t3 - t2) / 1_000_000L;
            long totalMs = (t3 - t0) / 1_000_000L;
            GraphCompilationStats st = graph.stats();

            System.out.printf(
                "[PROFILE run=%d/%d raw=%d compiled=%d resources=%d largestScc=%d] "
                        + "total=%dms (norm=%dms, compile=%dms, service/cluster=%dms) | "
                        + "gc=+%d (%dms) | retainedHeap=%.1fMB (delta=%.1fMB) | digest=%016x%n",
                run + 1,
                runs,
                catalog.size(),
                st.compiledRecipes(),
                graph.resourceCount(),
                st.largestSccSize(),
                totalMs,
                normMs,
                compileMs,
                serviceMs,
                gcCountAfter - gcCountBefore,
                gcTimeAfter - gcTimeBefore,
                heapRetained / (1024.0 * 1024.0),
                (heapRetained - heapBefore) / (1024.0 * 1024.0),
                digest
            );
            assertNotNull(service.graph());
        }
        return lastDigest;
    }

    private static List<RawRecipeRecord> generateAtm10SkyCatalog(
        int targetRecipes,
        int resourceCount,
        int tagCount,
        long seed
    ) {
        Random rng = new Random(seed);
        List<ComponentStackKey> items = new ArrayList<>(resourceCount);

        List<ComponentStackKey> ingots = new ArrayList<>();
        List<ComponentStackKey> nuggets = new ArrayList<>();
        List<ComponentStackKey> blocks = new ArrayList<>();
        List<ComponentStackKey> dusts = new ArrayList<>();
        List<ComponentStackKey> products = new ArrayList<>();
        for (String mat : materials) {
            ComponentStackKey ingot = PlanningTestSupport.item("alltheores:" + mat + "_ingot");
            ComponentStackKey nugget = PlanningTestSupport.item("alltheores:" + mat + "_nugget");
            ComponentStackKey block = PlanningTestSupport.item("alltheores:" + mat + "_block");
            ComponentStackKey dust = PlanningTestSupport.item("alltheores:" + mat + "_dust");
            ingots.add(ingot);
            nuggets.add(nugget);
            blocks.add(block);
            dusts.add(dust);
            items.add(ingot);
            items.add(nugget);
            items.add(block);
            items.add(dust);
            for (String form : productForms) {
                ComponentStackKey prod = PlanningTestSupport.item("alltheores:" + mat + "_" + form);
                products.add(prod);
                items.add(prod);
            }
        }

        String[] coloredFamilies = {"wool", "terracotta", "stained_glass", "concrete", "carpet", "bed", "banner", "shulker_box"};
        List<ComponentStackKey> dyes = new ArrayList<>();
        for (String color : colors) {
            ComponentStackKey dye = PlanningTestSupport.item("minecraft:" + color + "_dye");
            dyes.add(dye);
            items.add(dye);
        }
        List<List<ComponentStackKey>> coloredGroups = new ArrayList<>();
        for (String fam : coloredFamilies) {
            List<ComponentStackKey> grp = new ArrayList<>(colors.length);
            for (String color : colors) {
                ComponentStackKey k = PlanningTestSupport.item("minecraft:" + color + "_" + fam);
                grp.add(k);
                items.add(k);
            }
            coloredGroups.add(grp);
        }

        String[] mods = {
                "mekanism", "ae2", "industrialforegoing", "powah", "mysticalagriculture",
                "productivebees", "chipped", "rechiseled", "extendedcrafting", "occultism",
                "thermal", "create", "botania", "ars_nouveau", "xycraft", "evilcraft"
        };
        while (items.size() < resourceCount) {
            int idx = items.size();
            String mod = mods[idx % mods.length];
            items.add(PlanningTestSupport.item(mod + ":component_" + idx));
        }

        List<TagKey<?>> tagKeys = new ArrayList<>(tagCount);
        List<List<ComponentStackKey>> tagMembers = new ArrayList<>(tagCount);
        for (int t = 0; t < tagCount; t++) {
            TagKey<?> tk = PlanningTagKeys.itemTag(ResourceLocation.parse("c:group_" + t));
            tagKeys.add(tk);
            int sz = t < 20 ? Math.min(400, items.size()) : (t < 80 ? Math.min(120, items.size()) : Math.min(24, items.size()));
            List<ComponentStackKey> members = new ArrayList<>(sz);
            int base = (t * 37) % items.size();
            for (int k = 0; k < sz; k++) {
                members.add(items.get((base + k) % items.size()));
            }
            tagMembers.add(List.copyOf(members));
        }

        int systemCount = 120;
        List<Namespace> nativeSystems = new ArrayList<>();
        List<Namespace> jeiSystems = new ArrayList<>();
        List<List<MachineEntry>> sysMachines = new ArrayList<>();
        nativeSystems.add(Namespace.parse("minecraft:crafting"));
        sysMachines.add(List.of(PlanningTestSupport.machine("minecraft:crafting_table")));
        nativeSystems.add(Namespace.parse("minecraft:smelting"));
        sysMachines.add(List.of(PlanningTestSupport.machine("minecraft:furnace")));
        for (int s = 2; s < systemCount; s++) {
            String mod = mods[s % mods.length];
            nativeSystems.add(Namespace.parse(mod + ":machine_sys_" + s));
            sysMachines.add(List.of(PlanningTestSupport.machine(mod + ":machine_" + s)));
        }
        for (int s = 0; s < 60; s++) {
            String mod = mods[s % mods.length];
            jeiSystems.add(Namespace.parse("jei:category/" + mod + "/cat_" + s));
        }

        List<RawRecipeRecord> records = new ArrayList<>(targetRecipes);
        Set<Namespace> vanillaTags = Set.of(RecipeSystemTags.vanilla);
        Set<Namespace> nativeTags = Set.of(RecipeSystemTags.modNative);
        Set<Namespace> jeiTags = Set.of(RecipeSystemTags.jeiFallback);

        for (int m = 0; m < materials.length; m++) {
            records.add(
                makeRec(
                    nativeSystems.get(0), "vanilla", "alltheores:pack_block_" + m, sysMachines.get(0),
                    List.of(PlanningTestSupport.slot(ingots.get(m), 9L)),
                    List.of(PlanningTestSupport.out(blocks.get(m), 1L)),
                    vanillaTags, RecipeEvidenceTier.tierA, 1.0
                )
            );
            records.add(
                makeRec(
                    nativeSystems.get(0), "vanilla", "alltheores:unpack_block_" + m, sysMachines.get(0),
                    List.of(PlanningTestSupport.slot(blocks.get(m), 1L)),
                    List.of(PlanningTestSupport.out(ingots.get(m), 9L)),
                    vanillaTags, RecipeEvidenceTier.tierA, 1.0
                )
            );
            records.add(
                makeRec(
                    nativeSystems.get(0), "vanilla", "alltheores:pack_ingot_" + m, sysMachines.get(0),
                    List.of(PlanningTestSupport.slot(nuggets.get(m), 9L)),
                    List.of(PlanningTestSupport.out(ingots.get(m), 1L)),
                    vanillaTags, RecipeEvidenceTier.tierA, 1.0
                )
            );
            records.add(
                makeRec(
                    nativeSystems.get(0), "vanilla", "alltheores:unpack_ingot_" + m, sysMachines.get(0),
                    List.of(PlanningTestSupport.slot(ingots.get(m), 1L)),
                    List.of(PlanningTestSupport.out(nuggets.get(m), 9L)),
                    vanillaTags, RecipeEvidenceTier.tierA, 1.0
                )
            );
        }

        ComponentStackKey scrapOut = PlanningTestSupport.item("mekanism:bio_fuel");
        Namespace crusherSys = nativeSystems.get(2);
        int massSinkCount = Math.min(128, Math.max(0, targetRecipes / 50));
        for (int i = 0; i < massSinkCount; i++) {
            records.add(
                makeRec(
                    crusherSys, "mod_native", "mekanism:bio_" + i, sysMachines.get(2),
                    List.of(PlanningTestSupport.slot(items.get((i * 13) % items.size()), 1L)),
                    List.of(PlanningTestSupport.out(scrapOut, 2L)),
                    nativeTags, RecipeEvidenceTier.tierA, 1.0
                )
            );
        }

        int idCounter = 0;
        while (records.size() < targetRecipes) {
            int roll = rng.nextInt(100);
            int idx = idCounter++;
            if (roll < 30) {
                int sysIdx = rng.nextInt(nativeSystems.size());
                int inCnt = 2 + rng.nextInt(5);
                List<RawIngredientSlot> ins = new ArrayList<>(inCnt);
                for (int s = 0; s < inCnt; s++) {
                    if (rng.nextInt(100) < 55) {
                        int t = rng.nextInt(tagCount);
                        List<ComponentStackKey> cands = (rng.nextInt(4) == 0)
                                ? new ArrayList<>(tagMembers.get(t))
                                : tagMembers.get(t);
                        ins.add(new RawIngredientSlot(Optional.of(tagKeys.get(t)), cands, 1L + rng.nextInt(4), SlotMatchMode.identity));
                    } else {
                        ins.add(PlanningTestSupport.slot(items.get(rng.nextInt(items.size())), 1L + rng.nextInt(8)));
                    }
                }
                ComponentStackKey out = items.get(rng.nextInt(items.size()));
                records.add(
                    makeRec(
                        nativeSystems.get(sysIdx), sysIdx < 2 ? "vanilla" : "mod_native",
                        "pack:craft_" + idx, sysMachines.get(sysIdx),
                        ins, List.of(PlanningTestSupport.out(out, 1L + rng.nextInt(4))),
                        sysIdx < 2 ? vanillaTags : nativeTags, RecipeEvidenceTier.tierA, 1.0
                    )
                );
            } else if (roll < 50) {
                int jSys = rng.nextInt(jeiSystems.size());
                if (rng.nextBoolean() && !records.isEmpty()) {
                    RawRecipeRecord base = records.get(rng.nextInt(records.size()));
                    records.add(
                        makeRec(
                            jeiSystems.get(jSys), "jei_fallback", "", base.machines(),
                            base.inputs(), base.outputs(),
                            jeiTags, RecipeEvidenceTier.tierC, 0.70
                        )
                    );
                } else {
                    int t = rng.nextInt(tagCount);
                    List<RawIngredientSlot> ins = List.of(
                        new RawIngredientSlot(Optional.of(tagKeys.get(t)), tagMembers.get(t), 1L, SlotMatchMode.identity),
                        PlanningTestSupport.slot(items.get(rng.nextInt(items.size())), 2L)
                    );
                    ComponentStackKey out = items.get(rng.nextInt(items.size()));
                    records.add(
                        makeRec(
                            jeiSystems.get(jSys), "jei_fallback", "", List.of(),
                            ins, List.of(PlanningTestSupport.out(out, 1L)),
                            jeiTags, RecipeEvidenceTier.tierC, 0.70
                        )
                    );
                }
            } else if (roll < 72) {
                int matIdx = rng.nextInt(materials.length);
                int sysIdx = 1 + rng.nextInt(Math.min(10, nativeSystems.size() - 1));
                ComponentStackKey out = rng.nextBoolean() ? ingots.get(matIdx) : dusts.get(matIdx);
                int t = rng.nextInt(tagCount);
                List<RawIngredientSlot> ins = List.of(
                    new RawIngredientSlot(Optional.of(tagKeys.get(t)), tagMembers.get(t), 1L, SlotMatchMode.identity),
                    PlanningTestSupport.slot(products.get(matIdx * productForms.length + rng.nextInt(productForms.length)), 1L)
                );
                records.add(
                    makeRec(
                        nativeSystems.get(sysIdx), "mod_native", "alltheores:proc_" + idx, sysMachines.get(sysIdx),
                        ins, List.of(PlanningTestSupport.out(out, 1L + rng.nextInt(2))),
                        nativeTags, RecipeEvidenceTier.tierA, 1.0
                    )
                );
            } else if (roll < 88) {
                List<ComponentStackKey> grp = coloredGroups.get(rng.nextInt(coloredGroups.size()));
                int outColor = rng.nextInt(colors.length);
                List<RawIngredientSlot> ins = List.of(
                    new RawIngredientSlot(Optional.empty(), grp, 1L, SlotMatchMode.identity),
                    PlanningTestSupport.slot(dyes.get(outColor), 1L)
                );
                records.add(
                    makeRec(
                        nativeSystems.get(0), "vanilla", "minecraft:recolor_" + idx, sysMachines.get(0),
                        ins, List.of(PlanningTestSupport.out(grp.get(outColor), 1L)),
                        vanillaTags, RecipeEvidenceTier.tierA, 1.0
                    )
                );
            } else {
                int sysIdx = 1 + rng.nextInt(nativeSystems.size() - 1);
                ComponentStackKey in = items.get(rng.nextInt(items.size()));
                ComponentStackKey out = items.get(rng.nextInt(items.size()));
                records.add(
                    makeRec(
                        nativeSystems.get(sysIdx), "mod_native", "pack:proc_" + idx, sysMachines.get(sysIdx),
                        List.of(PlanningTestSupport.slot(in, 1L)),
                        List.of(PlanningTestSupport.out(out, 1L)),
                        nativeTags, RecipeEvidenceTier.tierA, 1.0
                    )
                );
            }
        }
        return records;
    }

    private static RawRecipeRecord makeRec(
        Namespace systemId,
        String sourceKind,
        String explicitId,
        List<MachineEntry> machines,
        List<RawIngredientSlot> ins,
        List<RawOutputSlot> outs,
        Set<Namespace> sysTags,
        RecipeEvidenceTier tier,
        double fidelity
    ) {
        return new RawRecipeRecord(
            systemId,
            sourceKind,
            explicitId.isEmpty() ? Optional.empty() : Optional.of(ResourceLocation.parse(explicitId)),
            machines,
            ins,
            outs,
            Map.of(),
            0L,
            sysTags,
            Set.of(),
            tier,
            fidelity,
            Optional.empty(),
            false
        );
    }

    private static long computeGraphDigest(IndexedRecipeGraph graph) {
        long h = Fnv1a64.initial();
        GraphCompilationStats st = graph.stats();
        h = Fnv1a64.mixLong(h, st.compiledRecipes());
        h = Fnv1a64.mixLong(h, st.deduplicatedRecipes());
        h = Fnv1a64.mixLong(h, st.reversibleEdgesDetected());
        h = Fnv1a64.mixLong(h, st.largestSccSize());
        h = Fnv1a64.mixLong(h, st.excludedByPolicy());
        h = Fnv1a64.mixLong(h, st.discouragedRecipes());
        h = Fnv1a64.mixLong(h, st.lastResortRecipes());
        h = Fnv1a64.mixLong(h, graph.resourceCount());
        int n = graph.recipeCount();
        for (int r = 0; r < n; r++) {
            h = Fnv1a64.mixLong(h, graph.recipeKeyOf(r).structuralHash64());
            h = Fnv1a64.mixByte(h, (byte) graph.roleOf(r).ordinal());
            h = Fnv1a64.mixByte(h, (byte) graph.advisoryOf(r).ordinal());
            for (CanonicalRecipeTag tag : graph.canonicalTagsOf(r)) {
                h = Fnv1a64.mixByte(h, (byte) tag.ordinal());
            }
            var sk = graph.semanticKeyOf(r);
            if (sk.isPresent()) {
                h = Fnv1a64.mixString(h, sk.get().sha256Hex());
            }
        }
        return h;
    }

    private static long usedHeapBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static long totalGcCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            if (c > 0) sum += c;
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = gc.getCollectionTime();
            if (t > 0) sum += t;
        }
        return sum;
    }
}
