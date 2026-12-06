package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.engine.CirrusPlanningService;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedCompiledGraphView;
import dev.vfyjxf.cirrus.planning.offline.ExportJsonCatalogLoader;
import dev.vfyjxf.cirrus.planning.offline.LoadedCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.compile;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.fac;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.generousBudget;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedCraftingTable;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ownedFurnace;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.request;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SystemInvariantsAndPropertyTest {

    private static final Pattern forbiddenImportPackages = Pattern.compile(
        "(net\\.minecraft|net\\.neoforged|com\\.google\\.gson|com\\.mojang|dev\\.vfyjxf\\.cloudlib|org\\.eclipse\\.collections|mezz\\.jei)\\."
    );
    private static final Set<String> allowedExternalValueImports = Set.of(
        "dev.vfyjxf.cloudlib.api.util.Namespace",
        "net.minecraft.tags.TagKey",
        "net.minecraft.resources.ResourceLocation",
        "net.minecraft.resources.ResourceKey",
        "net.minecraft.core.Registry",
        "net.minecraft.core.registries.Registries",
        "com.mojang.serialization.Codec",
        "com.mojang.serialization.DataResult"
    );

    /** Entry point for INV-02 cross-JVM determinism child process. */
    public static void main(String[] args) throws Exception {
        Path fixtureDir = Path.of(args[0]);
        LoadedCatalog loaded = new ExportJsonCatalogLoader().loadPackDirectory(fixtureDir, true);
        CompiledRecipeGraph graph = PurifiedCompiledGraphView.fromCatalog(loaded.snapshot(), loaded.policy());
        StringBuilder sb = new StringBuilder();
        sb.append(graph.stats()).append('\n');
        for (int cid = 0; cid < graph.stats().compiledRecipes(); cid++) {
            CompiledRecipe r = graph.recipeByCompactId(cid).orElseThrow();
            sb.append(cid).append('|').append(r.key()).append('|').append(r.role()).append('|').append(r.advisory())
                    .append('\n');
        }
        System.out.print(sb);
    }

    @Test
    void inv01_pureCoreSourceScanHasZeroForbiddenExternalImports() throws IOException {
        Path root = locateModRoot();
        List<Path> dirs = List.of(
            root.resolve("src/main/java/dev/vfyjxf/cirrus/api/planning"),
            root.resolve("src/main/java/dev/vfyjxf/cirrus/planning/core")
        );
        int filesScanned = 0;
        for (Path dir : dirs) {
            assertTrue(Files.isDirectory(dir), "Missing core directory: " + dir);
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    filesScanned++;
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    List<String> forbiddenImports = forbiddenImportsIn(text);
                    assertTrue(
                        forbiddenImports.isEmpty(),
                        () -> "Forbidden imports in " + file + ": " + forbiddenImports
                    );
                }
            }
        }
        assertTrue(filesScanned > 20, "Expected to scan pure core files");
    }

    private static List<String> forbiddenImportsIn(String text) {
        List<String> forbidden = new ArrayList<>();
        for (String line : text.lines().toList()) {
            if (!line.startsWith("import ")) {
                continue;
            }
            int end = line.indexOf(';');
            if (end < 0) {
                continue;
            }
            String imported = line.substring("import ".length(), end).trim();
            if (imported.startsWith("static ")) {
                imported = imported.substring("static ".length()).trim();
            }
            if (forbiddenImportPackages.matcher(imported).find()
                    && !allowedExternalValueImports.contains(imported)) {
                forbidden.add(imported);
            }
        }
        return forbidden;
    }

    @Test
    @Timeout(45)
    void inv02_crossIndependentJvmCompileDeterminism() throws Exception {
        Path fixtureDir = locateFixturePack();
        String run1 = runChildJvm(fixtureDir);
        String run2 = runChildJvm(fixtureDir);
        assertTrue(!run1.isBlank(), "Child JVM produced empty output");
        assertEquals(run1, run2, "Layer 1 purification must be bit-for-bit deterministic across JVMs");
    }

    @Test
    void inv03_hundredRunDeterminismAndCertifiedPlans() {
        ComponentStackKey ore = item("minecraft:raw_iron");
        ComponentStackKey ingot = item("minecraft:iron_ingot");
        ComponentStackKey plate = item("test:iron_plate");
        ComponentStackKey gear = item("test:iron_gear");

        CompiledRecipeGraph graph = compile(
            List.of(
                rec("minecraft:smelting", "test:smelt_iron", List.of("minecraft:furnace"), List.of(slot(ore, 1)), List.of(out(ingot, 1))),
                rec("minecraft:crafting", "test:make_plate", List.of("minecraft:crafting_table"), List.of(slot(ingot, 2)), List.of(out(plate, 1))),
                rec("minecraft:crafting", "test:make_gear", List.of("minecraft:crafting_table"), List.of(slot(plate, 2)), List.of(out(gear, 1)))
            )
        );
        CirrusPlanningService service = CirrusPlanningService.fromCompiledGraph(graph, null, null, null);
        PlanningRequest req = request(
            graph,
            List.of(new TargetDemand(gear, 4L)),
            InventorySnapshot.empty,
            fac(ownedCraftingTable(), ownedFurnace()),
            DefaultHumanGuidanceView.empty(),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );

        PlanningResult baseline = service.planOnce(req);
        assertEquals(PlanningStatus.feasible, baseline.status());
        assertEquals(1, baseline.paretoPlans().size());
        ProductionPlan basePlan = baseline.paretoPlans().get(0);
        assertTrue(basePlan.certificate().valid());

        for (int i = 0; i < 100; i++) {
            PlanningResult next = service.planOnce(req);
            assertEquals(PlanningStatus.feasible, next.status());
            ProductionPlan nextPlan = next.paretoPlans().get(0);
            assertEquals(basePlan.steps(), nextPlan.steps(), "Plan steps diverged on iteration " + i);
            assertEquals(basePlan.preparation(), nextPlan.preparation(), "Preparation diverged on iteration " + i);
            assertEquals(basePlan.surplusByproducts(), nextPlan.surplusByproducts());
            assertTrue(nextPlan.certificate().valid());
        }
    }

    static Path locateModRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (Path p = cur; p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("src/main/java")) && Files.isDirectory(p.resolve("src/test/resources"))) {
                return p;
            }
            Path modSub = p.resolve("Mod");
            if (Files.isDirectory(modSub.resolve("src/main/java"))
                    && Files.isDirectory(modSub.resolve("src/test/resources"))) {
                return modSub;
            }
        }
        return cur;
    }

    private static Path locateFixturePack() {
        Path modRoot = locateModRoot();
        Path res = modRoot.resolve("src/test/resources/planning-exports/fixture-pack");
        if (Files.isDirectory(res)) {
            return res;
        }
        throw new IllegalStateException("Fixture pack not found at " + res);
    }

    private static String runChildJvm(Path fixtureDir) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String cp = System.getProperty("java.class.path");
        ProcessBuilder pb = new ProcessBuilder(
            javaBin,
            "-cp",
            cp,
            SystemInvariantsAndPropertyTest.class.getName(),
            fixtureDir.toAbsolutePath().toString()
        );
        pb.redirectErrorStream(true);
        Process p = pb.start();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        p.getInputStream().transferTo(baos);
        boolean finished = p.waitFor(30, TimeUnit.SECONDS);
        assertTrue(finished, "Child JVM timed out");
        assertEquals(0, p.exitValue(), "Child JVM failed: " + baos.toString(StandardCharsets.UTF_8));
        return baos.toString(StandardCharsets.UTF_8);
    }
}
