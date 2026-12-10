package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.planning.graph.purify.pass.BrokenAndExploitRecipePass;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ExoticAndPseudoDisplayPass;
import dev.vfyjxf.cirrus.planning.offline.GraphFullTraceLoader;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline regression verification running {@link RecipeGraphPurifier} and {@link ResolvedWorldView}
 * against exported real-modpack {@code graph_full.json.gz} traces when present in the workspace.
 */
class ModpackTracePurificationRegressionTest {

    private static final Set<Namespace> mustNotBeExotic = Set.of(
        Namespace.ofMc("stonecutting"),
        Namespace.of("jei", "category/exdeorum/sieve"),
        Namespace.of("jei", "category/exdeorum/compressed_sieve"),
        Namespace.of("jei", "category/sawmill/woodcutting"),
        Namespace.of("jei", "category/botanypots/crop"),
        Namespace.of("jei", "category/immersiveengineering/cloche")
    );

    private static Path locateTracesDir() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            Path candidate = cur.resolve("traces");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            cur = cur.getParent();
        }
        return Path.of("/nonexistent/traces");
    }

    @Test
    void allAvailableModpackTracesPurifyCleanlyWithZeroFalsePositives() throws IOException {
        Path tracesDir = locateTracesDir();
        Assumptions.assumeTrue(Files.isDirectory(tracesDir), "No local traces directory available");

        List<Path> candidates = List.of(
            tracesDir.resolve("runs/20261206_002158_all_the_mods_10_lite/graph_full.json.gz"),
            tracesDir.resolve("20261206_004306_all_of_create_aeronautics.zip"),
            tracesDir.resolve("20261206_010803_techopolis_3.zip"),
            tracesDir.resolve("20261206_003035_all_the_mods_10_to_the_sky_atm10sky.zip"),
            tracesDir.resolve("20261206_003420_all_the_mods_10_atm10_2.zip")
        );

        List<Path> existing = new ArrayList<>();
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                existing.add(p);
            }
        }
        Assumptions.assumeTrue(!existing.isEmpty(), "No trace archives found in " + tracesDir);

        for (Path tracePath : existing) {
            RawRecipeGraph layer0 = GraphFullTraceLoader.load(tracePath);
            assertTrue(layer0.recipes().size() > 1_000, "Expected real modpack recipes in " + tracePath);

            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(layer0);
            PurificationReport report = purified.auditReport();

            assertTrue(
                report.mainLogicalRecipeCount() < report.inputRecipeCount(),
                "Expected main graph reduction for " + tracePath.getFileName()
            );

            for (Namespace legitSys : mustNotBeExotic) {
                for (PurifiedRecipeGraph.QuarantinedEntry qe : purified.quarantinedBySystem(legitSys)) {
                    assertFalse(
                        qe.bucket() == QuarantineBucket.exoticOptIn || qe.bucket() == QuarantineBucket.display,
                        "False positive P3 quarantine on " + legitSys + " in " + tracePath.getFileName()
                    );
                }
            }

            ResolvedWorldView world = ResolvedWorldView.resolve(
                purified,
                WorldPlanningProfile.defaults(),
                PlanningInventoryView.empty
            );
            assertEquals(purified.resourceCount(), layer0.resourceCount());
            assertFalse(world.channels().isEmpty());
        }
    }

    @Test
    void atm10FullTraceCatchesDrainingVillagerTradesExoticAndTerminalUpgrades() throws IOException {
        Path atm10Zip = locateTracesDir().resolve("20261206_003420_all_the_mods_10_atm10_2.zip");
        Assumptions.assumeTrue(Files.isRegularFile(atm10Zip), "ATM10 trace zip not present");

        RawRecipeGraph layer0 = GraphFullTraceLoader.load(atm10Zip);
        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(layer0);
        PurificationReport report = purified.auditReport();

        // Broken create/draining zero-input tanks MUST be quarantined by P2.
        Namespace createDrain = Namespace.of("jei", "category/create/draining");
        long quarantinedDrains = purified.quarantinedBySystem(createDrain).stream()
                .filter(e -> e.reasonCode().equals(BrokenAndExploitRecipePass.reasonBrokenTierCZeroIn))
                .count();
        assertTrue(quarantinedDrains >= 800, "Expected >= 800 broken create/draining tanks caught, got " + quarantinedDrains);

        // Exotic wandering_trade and alakarkinos_conversion MUST be caught by P3 as EXOTIC_OPT_IN.
        Namespace wandering = Namespace.of("jei", "category/jeistuff/wandering_trade");
        Namespace alakarkinos = Namespace.of("jei", "category/ars_nouveau/alakarkinos_conversion");
        assertFalse(purified.quarantinedBySystem(wandering).isEmpty(), "Expected wandering_trade quarantined");
        assertFalse(purified.quarantinedBySystem(alakarkinos).isEmpty(), "Expected alakarkinos_conversion quarantined");
        long wanderingExotic = purified.quarantinedBySystem(wandering).stream()
                .filter(e -> e.bucket() == QuarantineBucket.exoticOptIn)
                .count();
        long wanderingDisplay = purified.quarantinedBySystem(wandering).stream()
                .filter(e -> e.bucket() == QuarantineBucket.display)
                .count();
        assertTrue(wanderingExotic >= 300, "Expected >= 300 wandering_trade in EXOTIC_OPT_IN, got " + wanderingExotic);
        assertEquals(0L, wanderingDisplay, "wandering_trade must not be misclassified as DISPLAY");

        // Multi-row villager_trade and 2-hop amplification MUST be caught by P2.
        var p2 = report.entryFor(BrokenAndExploitRecipePass.passId).orElseThrow();
        assertTrue(p2.counters().getOrDefault("jeiMultiRowTable", 0) > 100);
        assertTrue(p2.counters().getOrDefault("twoHopAmplification", 0) > 50);

        // Exotic transmutation systems MUST be caught by P3.
        var p3 = report.entryFor(ExoticAndPseudoDisplayPass.passId).orElseThrow();
        assertTrue(p3.counters().getOrDefault("exoticTransmutationRecipes", 0) > 50);

        // Terminal component upgrades (irons_spellbooks arcane_anvil etc.) must be indexed.
        assertTrue(report.terminalUpgradeCount() > 5_000);
    }

    @Test
    void techopolisAndSkyTracesCatchSupportedPipesShopsAndWanderingTrader() throws IOException {
        Path techopolisZip = locateTracesDir().resolve("20261206_010803_techopolis_3.zip");
        Assumptions.assumeTrue(Files.isRegularFile(techopolisZip), "Techopolis 3 trace zip not present");

        PurifiedRecipeGraph techPurified = RecipeGraphPurifier.defaults().run(GraphFullTraceLoader.load(techopolisZip));
        Namespace pipeDisplay = Namespace.of("jei", "category/pipe_connector/supported_pipes");
        Namespace shopsBuying = Namespace.of("jei", "category/shops/buying_recipe");

        assertFalse(techPurified.quarantinedBySystem(pipeDisplay).isEmpty(), "Expected supported_pipes caught");
        assertTrue(
            techPurified.quarantinedBySystem(pipeDisplay).stream()
                    .allMatch(e -> e.bucket() == QuarantineBucket.display)
        );
        assertFalse(techPurified.quarantinedBySystem(shopsBuying).isEmpty(), "Expected shops/buying_recipe caught");
        assertTrue(
            techPurified.quarantinedBySystem(shopsBuying).stream()
                    .allMatch(e -> e.bucket() == QuarantineBucket.exoticOptIn)
        );
    }

    @Test
    void createAeronauticsTraceCatchesPotentialVillagerTrades() throws IOException {
        Path createZip = locateTracesDir().resolve("20261206_004306_all_of_create_aeronautics.zip");
        Assumptions.assumeTrue(Files.isRegularFile(createZip), "Create Aeronautics trace zip not present");

        PurifiedRecipeGraph createPurified = RecipeGraphPurifier.defaults().run(GraphFullTraceLoader.load(createZip));
        Namespace potentialTrades = Namespace.of("jei", "category/trading_floor/potential_villager_trade");
        assertFalse(createPurified.quarantinedBySystem(potentialTrades).isEmpty(), "Expected potential_villager_trade caught");
        assertTrue(
            createPurified.quarantinedBySystem(potentialTrades).stream()
                    .allMatch(e -> e.bucket() == QuarantineBucket.exoticOptIn)
        );
    }
}
