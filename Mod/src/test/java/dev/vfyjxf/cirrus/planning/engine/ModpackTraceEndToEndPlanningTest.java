package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.offline.GraphFullTraceLoader;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests running the full Layer 0 -> Layer 1 -> Layer 2 -> Three-Stage Engine pipeline
 * against exported real modpack traces when available locally.
 */
class ModpackTraceEndToEndPlanningTest {

    private static ComponentStackKey mc(String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("minecraft", path));
    }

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

    private static WorldPlanningProfile survivalStarterProfile() {
        MachineEntry furnace = OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath("minecraft", "furnace"));
        return WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(mc("oak_log"))
                .promoteBaseSource(mc("cobblestone"))
                .promoteBaseSource(mc("stone"))
                .promoteBaseSource(mc("raw_iron"))
                .promoteBaseSource(mc("iron_ingot"))
                .promoteBaseSource(mc("coal"))
                .promoteBaseSource(mc("redstone"))
                .promoteBaseSource(mc("quartz"))
                .promoteBaseSource(mc("white_wool"))
                .promoteBaseSource(mc("poppy"))
                .promoteBaseSource(mc("sand"))
                .promoteBaseSource(mc("clay_ball"))
                .ownMachine(furnace, 1)
                .ownMachineCapability(MachineCapabilityGroups.capabilityOf(Namespace.ofMc("smelting")), 1)
                .build();
    }

    @Test
    void plansVanillaMultiStepTargetsDeterministicallyWithExactConservationAcrossRealModpacks() throws IOException {
        Path tracesDir = locateTracesDir();
        Assumptions.assumeTrue(Files.isDirectory(tracesDir), "No local traces directory available");

        List<Path> candidates = List.of(
            tracesDir.resolve("runs/20261206_002158_all_the_mods_10_lite/graph_full.json.gz"),
            tracesDir.resolve("20261206_004306_all_of_create_aeronautics.zip"),
            tracesDir.resolve("20261206_010803_techopolis_3.zip")
        );
        List<Path> existing = new ArrayList<>();
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                existing.add(p);
            }
        }
        Assumptions.assumeTrue(!existing.isEmpty(), "No trace archives found in " + tracesDir);

        List<ComponentStackKey> targets = List.of(
            mc("anvil"),
            mc("piston"),
            mc("hopper"),
            mc("red_bed"),
            mc("observer")
        );
        WorldPlanningProfile profile = survivalStarterProfile();

        for (Path tracePath : existing) {
            RawRecipeGraph layer0 = GraphFullTraceLoader.load(tracePath);
            PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(layer0);
            ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, PlanningInventoryView.empty);

            int solvedCount = 0;
            for (ComponentStackKey target : targets) {
                if (purified.resourceIdOf(target) < 0) {
                    continue;
                }
                PlanningQuery query = PlanningQuery.nonInteractive(target, 2L);
                PlanOutcome first = CirrusPlanningEngine.instance().plan(world, query);
                assertTrue(
                    first instanceof Solved,
                    "Expected Solved for " + target + " in " + tracePath.getFileName() + ", got " + first
                );
                Solved solved = (Solved) first;
                assertFalse(solved.plan().steps().isEmpty(), "Plan for " + target + " must have steps");
                assertTrue(
                    solved.metrics().totalMicros() < 5_000_000L,
                    "Plan for " + target + " in " + tracePath.getFileName() + " took too long: "
                            + solved.metrics().totalMicros() + " us"
                );
                CirrusPlanningEngineTest.verifyExecutionGraphConservation(
                    solved.plan(),
                    world,
                    PlanningInventoryView.empty,
                    query.targets()
                );

                // Determinism check: identical inputs produce bit-for-bit identical ExecutionGraph!
                PlanOutcome second = CirrusPlanningEngine.instance().plan(world, query);
                assertTrue(second instanceof Solved);
                assertEquals(
                    solved.plan(),
                    ((Solved) second).plan(),
                    "CirrusPlanningEngine must be strictly deterministic for " + target
                );
                solvedCount++;
            }
            assertTrue(solvedCount >= 4, "Expected >= 4 vanilla targets solved in " + tracePath.getFileName());
        }
    }

    @Test
    void atm10FullModpackPlansMultiTierBootstrapTargetsWithZeroOwnedMachines() throws IOException {
        Path atm10Zip = locateTracesDir().resolve("20261206_003420_all_the_mods_10_atm10_2.zip");
        Assumptions.assumeTrue(Files.isRegularFile(atm10Zip), "ATM10 full trace zip not present");

        RawRecipeGraph layer0 = GraphFullTraceLoader.load(atm10Zip);
        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(layer0);

        // Zero owned machines — Stage 2 must bootstrap required furnaces / machines from raw materials!
        WorldPlanningProfile scratchProfile = WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                .promoteBaseSource(mc("oak_log"))
                .promoteBaseSource(mc("cobblestone"))
                .promoteBaseSource(mc("raw_iron"))
                .promoteBaseSource(mc("raw_gold"))
                .promoteBaseSource(mc("raw_copper"))
                .promoteBaseSource(mc("coal"))
                .promoteBaseSource(mc("redstone"))
                .promoteBaseSource(mc("quartz"))
                .promoteBaseSource(mc("andesite"))
                .promoteBaseSource(mc("osmium_ingot"))
                .promoteBaseSource(OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("mekanism", "ingot_osmium")))
                .promoteBaseSource(OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("mekanism", "raw_osmium")))
                .promoteBaseSource(mc("white_wool"))
                .promoteBaseSource(mc("poppy"))
                .promoteBaseSource(mc("sand"))
                .build();

        ResolvedWorldView world = ResolvedWorldView.resolve(purified, scratchProfile, PlanningInventoryView.empty);

        List<ComponentStackKey> scratchTargets = List.of(
            mc("anvil"),
            mc("blast_furnace"),
            mc("hopper"),
            mc("piston"),
            mc("red_bed"),
            OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("create", "mechanical_press")),
            OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("mekanism", "metallurgic_infuser")),
            OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath("mekanism", "enrichment_chamber"))
        );

        int solvedCount = 0;
        for (ComponentStackKey target : scratchTargets) {
            if (purified.resourceIdOf(target) < 0) {
                continue;
            }
            PlanningQuery query = PlanningQuery.nonInteractive(target, 1L);
            PlanOutcome outcome = CirrusPlanningEngine.instance().plan(world, query);
            assertTrue(
                outcome instanceof Solved,
                "Expected ATM10 scratch plan Solved for " + target + ", got " + outcome
            );
            Solved solved = (Solved) outcome;
            assertTrue(
                solved.metrics().totalMicros() < 10_000_000L,
                "ATM10 scratch plan for " + target + " exceeded latency budget: " + solved.metrics().totalMicros() + " us"
            );
            CirrusPlanningEngineTest.verifyExecutionGraphConservation(
                solved.plan(),
                world,
                PlanningInventoryView.empty,
                query.targets()
            );
            // Verify no duplicate physical machine items are provisioned in single-craft mode.
            long distinctProvisionedItems = solved.plan().provisionedChannels().stream()
                    .map(ExecutionGraph.ChannelProvisionPlan::itemBuilt)
                    .distinct()
                    .count();
            assertEquals(
                solved.plan().provisionedChannels().size(),
                distinctProvisionedItems,
                "Duplicate physical machine items provisioned for " + target
            );
            solvedCount++;
        }
        assertTrue(solvedCount >= 6, "Expected >= 6 ATM10 scratch targets solved, got " + solvedCount);

        // Semantic regression guard: blast_furnace from scratch uses ONLY promoted survival bases + 1 Tier-1 furnace.
        PlanOutcome bfOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(mc("blast_furnace"), 1L));
        assertTrue(bfOut instanceof Solved);
        Solved bfSolved = (Solved) bfOut;
        assertEquals(1, bfSolved.plan().provisionedChannels().size());
        assertEquals(mc("furnace"), bfSolved.plan().provisionedChannels().get(0).itemBuilt());
        assertEquals(1, bfSolved.plan().provisionedChannels().get(0).bootstrapTier());
        assertTrue(
            scratchProfile.promotedBaseSources().containsAll(bfSolved.plan().totalBaseAcquisitions().keySet()),
            "blast_furnace must use only promoted survival bases, got " + bfSolved.plan().totalBaseAcquisitions()
        );

        // Semantic regression guard: mekanism:enrichment_chamber bootstraps furnace@T1 -> metallurgic_infuser@T2 cleanly!
        ComponentStackKey enrichmentChamber = OfflineContentTypes.item(
            ResourceLocation.fromNamespaceAndPath("mekanism", "enrichment_chamber")
        );
        ComponentStackKey metallurgicInfuser = OfflineContentTypes.item(
            ResourceLocation.fromNamespaceAndPath("mekanism", "metallurgic_infuser")
        );
        boolean hasEnrichment = purified.resourceIdOf(enrichmentChamber) >= 0;
        assertTrue(hasEnrichment, "Expected mekanism:enrichment_chamber in ATM10 trace");
        PlanOutcome enrichOut = CirrusPlanningEngine.instance().plan(world, PlanningQuery.nonInteractive(enrichmentChamber, 1L));
        assertTrue(enrichOut instanceof Solved);
        Solved enrichSolved = (Solved) enrichOut;
        int furnaceTier = enrichSolved.plan().provisionedChannels().stream()
                .filter(p -> p.itemBuilt().equals(mc("furnace")))
                .mapToInt(ExecutionGraph.ChannelProvisionPlan::bootstrapTier)
                .findFirst()
                .orElse(-1);
        int infuserTier = enrichSolved.plan().provisionedChannels().stream()
                .filter(p -> p.itemBuilt().equals(metallurgicInfuser))
                .mapToInt(ExecutionGraph.ChannelProvisionPlan::bootstrapTier)
                .findFirst()
                .orElse(-1);
        assertEquals(1, furnaceTier, "Expected minecraft:furnace at bootstrap Tier 1");
        assertTrue(infuserTier >= 2, "Expected mekanism:metallurgic_infuser upgraded to Tier >= 2, got " + infuserTier);
    }
}
