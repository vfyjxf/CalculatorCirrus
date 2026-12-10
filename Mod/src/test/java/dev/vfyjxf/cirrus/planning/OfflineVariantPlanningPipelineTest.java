package dev.vfyjxf.cirrus.planning;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.DecisionOption;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.adapter.RawRecordMapper;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.PlanningCodecs;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.runtime.RuntimeUniverseAdapter;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.state.PromptSubjectResolver;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure headless (no Minecraft registries) tests verifying {@link StackKey} and {@code VariantType}
 * identity semantics end-to-end across {@link OfflineContentTypes}, {@link RawRecordMapper},
 * {@link RecipeGraphPurifier}, {@link PlanningInventoryView}, {@link UnifiedProductionSolver},
 * {@link PlanningCodecs}, and {@link PromptSubjectResolver}.
 */
class OfflineVariantPlanningPipelineTest {

    private static final ResourceLocation potionId = ResourceLocation.fromNamespaceAndPath("minecraft", "potion");
    private static final ResourceLocation bookId = ResourceLocation.fromNamespaceAndPath("minecraft", "enchanted_book");
    private static final ResourceLocation swordId = ResourceLocation.fromNamespaceAndPath("minecraft", "diamond_sword");
    private static final ResourceLocation darkTankId = ResourceLocation.fromNamespaceAndPath("enderio", "dark_tank");
    private static final ResourceLocation geneVialId = ResourceLocation.fromNamespaceAndPath("thirdparty", "gene_vial");

    @Test
    void offlinePotionAndEnchantedBookPreserveVariantIdentityAndRoundTripCodec() {
        StackKey healing = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:healing\"}"
        );
        StackKey namedHealing = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:healing\",\"minecraft:custom_name\":\"My Heal\"}"
        );
        StackKey regen = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:regeneration\"}"
        );

        assertTrue(healing.hasVariantIdentity());
        assertFalse(healing.hasExtraComponents());
        assertTrue(healing.isIdentityOnly());
        assertEquals(healing, healing.toIdentity());

        assertTrue(namedHealing.hasVariantIdentity());
        assertTrue(namedHealing.hasExtraComponents());
        assertNotEquals(healing, namedHealing);
        assertEquals(healing, namedHealing.toIdentity());
        assertTrue(namedHealing.sameIdentity(healing));
        assertFalse(namedHealing.sameIdentity(regen));
        assertFalse(healing.sameIdentity(regen));
        assertTrue(healing.sameKind(regen));

        ContentStack<?, ?> csHealing = healing.toStack(1L);
        ContentStack<?, ?> csNamedHealing = namedHealing.toStack(1L);
        ContentStack<?, ?> csRegen = regen.toStack(1L);
        assertTrue(csNamedHealing.matches(csHealing, MatchStrategy.identity));
        assertFalse(csNamedHealing.matches(csHealing, MatchStrategy.identityAndComponent));
        assertFalse(csHealing.matches(csRegen, MatchStrategy.identity));

        // Enchanted book variant
        StackKey sharpBook = OfflineContentTypes.itemWithComponents(
            bookId,
            "{\"minecraft:stored_enchantments\":{\"minecraft:sharpness\":5}}"
        );
        StackKey sharpBookNamed = OfflineContentTypes.itemWithComponents(
            bookId,
            "{\"minecraft:stored_enchantments\":{\"minecraft:sharpness\":5},\"minecraft:repair_cost\":3}"
        );
        StackKey unbrBook = OfflineContentTypes.itemWithComponents(
            bookId,
            "{\"minecraft:stored_enchantments\":{\"minecraft:unbreaking\":3}}"
        );

        assertTrue(sharpBook.hasVariantIdentity());
        assertFalse(sharpBook.hasExtraComponents());
        assertTrue(sharpBookNamed.hasExtraComponents());
        assertEquals(sharpBook, sharpBookNamed.toIdentity());
        assertFalse(sharpBook.sameIdentity(unbrBook));

        // Codec round-trip preserves variant identity and extra components
        var encoded = PlanningCodecs.resourceKeyCodec.encodeStart(JsonOps.INSTANCE, namedHealing).getOrThrow();
        StackKey decoded = PlanningCodecs.resourceKeyCodec.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(namedHealing, decoded);
        assertTrue(decoded.hasVariantIdentity());
        assertTrue(decoded.hasExtraComponents());
        assertEquals(healing, decoded.toIdentity());
    }

    @Test
    void offlineThirdPartyVariantTypeSupportsIdentityAndExtraComponents() throws Exception {
        var variant = OfflineContentTypes.componentVariant(
            Namespace.of("thirdparty", "gene_vial"),
            OfflineContentTypes.itemContentType,
            Set.of("thirdparty:gene")
        );
        try (AutoCloseable ignored = OfflineContentTypes.registerScopedVariant(
            OfflineContentTypes.itemContentType,
            geneVialId,
            variant
        )) {
            StackKey fire = OfflineContentTypes.itemWithComponents(geneVialId, "{\"thirdparty:gene\":\"fire\"}");
            StackKey fireLabeled = OfflineContentTypes.itemWithComponents(
                geneVialId,
                "{\"thirdparty:gene\":\"fire\",\"minecraft:custom_name\":\"Lab #1\"}"
            );
            StackKey ice = OfflineContentTypes.itemWithComponents(geneVialId, "{\"thirdparty:gene\":\"ice\"}");

            assertTrue(fire.hasVariantIdentity());
            assertFalse(fire.hasExtraComponents());
            assertTrue(fireLabeled.hasExtraComponents());
            assertNotEquals(fire, ice);
            assertFalse(fire.sameIdentity(ice));
            assertTrue(fireLabeled.sameIdentity(fire));
            assertEquals(fire, fireLabeled.toIdentity());
            assertEquals(SlotMatchMode.identity, OfflineContentTypes.listSlotMatchMode(List.of(fire, ice)));
            assertEquals(
                SlotMatchMode.identityAndComponent,
                OfflineContentTypes.listSlotMatchMode(List.of(fireLabeled, ice))
            );
        }
    }

    @Test
    void rawRecordMapperAndPurifierPreserveVariantIdentityWithoutMisclassifyingBrewingAsComponentUpgrade() {
        RawRecordMapper mapper = new RawRecordMapper();
        JsonObject brewAwkwardJson = JsonParser.parseString(
            """
                    {
                      "system": "minecraft:brewing",
                      "id": "test:brew_awkward",
                      "inputs": [
                        {
                          "kind": "stack",
                          "amount": 1,
                          "matchStrategy": "identity",
                          "stack": {
                            "type": "minecraft:item",
                            "id": "minecraft:potion",
                            "components": {
                              "minecraft:potion_contents": "minecraft:water",
                              "minecraft:custom_name": "Fresh Water"
                            }
                          }
                        },
                        {
                          "kind": "stack",
                          "amount": 1,
                          "matchStrategy": "identity",
                          "stack": { "type": "minecraft:item", "id": "minecraft:nether_wart" }
                        }
                      ],
                      "outputs": [
                        {
                          "kind": "stack",
                          "amount": 1,
                          "stack": {
                            "type": "minecraft:item",
                            "id": "minecraft:potion",
                            "components": { "minecraft:potion_contents": "minecraft:awkward" }
                          }
                        }
                      ]
                    }
                    """
        ).getAsJsonObject();

        RawRecordMapper.MappingResult mapped = mapper.mapJsonRecipe(brewAwkwardJson, 1L, 0);
        assertTrue(mapped.isKept());
        assertNotNull(mapped.record());

        StackKey waterPotion = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:water\"}"
        );
        StackKey awkwardPotion = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:awkward\"}"
        );
        StackKey healingPotion = OfflineContentTypes.itemWithComponents(
            potionId,
            "{\"minecraft:potion_contents\":\"minecraft:healing\"}"
        );

        // Under SlotMatchMode.identity, custom_name is stripped while potion_contents is preserved
        assertEquals(List.of(waterPotion), mapped.record().inputs().get(0).candidates());
        assertEquals(SlotMatchMode.identity, mapped.record().inputs().get(0).matchMode());
        assertEquals(awkwardPotion, mapped.record().outputs().get(0).resource());

        // Build Layer 0 graph with:
        // 1) Brewing awkward -> healing (distinct VariantType identities: must stay in MAIN, NOT terminal upgrade!)
        // 2) Upgrading diamond_sword -> diamond_sword[custom_name="Blessed"] (same identity + extra component: terminal upgrade!)
        StackKey melon = OfflineContentTypes.item("minecraft:glistering_melon_slice");
        StackKey plainSword = OfflineContentTypes.item(swordId);
        StackKey blessedSword = OfflineContentTypes.itemWithComponents(swordId, "{\"minecraft:custom_name\":\"Blessed\"}");
        StackKey diamond = OfflineContentTypes.item("minecraft:diamond");

        RawRecipeGraph.Builder gb = RawRecipeGraph.builder(1L);
        gb.addRecipe(
            Namespace.ofMc("brewing"),
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "brew_healing")),
            new MachineCapabilityId(Namespace.ofMc("brewing")),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(
                RawRecipeGraph.singleInput(gb, awkwardPotion, 1L),
                RawRecipeGraph.singleInput(gb, melon, 1L)
            ),
            List.of(),
            List.of(RawRecipeGraph.output(gb, healingPotion, 1L)),
            0L,
            0L,
            1L,
            false
        );
        gb.addRecipe(
            Namespace.ofMc("anvil"),
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "bless_sword")),
            new MachineCapabilityId(Namespace.ofMc("anvil")),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(
                RawRecipeGraph.singleInput(gb, plainSword, 1L),
                RawRecipeGraph.singleInput(gb, diamond, 1L)
            ),
            List.of(),
            List.of(RawRecipeGraph.output(gb, blessedSword, 1L)),
            0L,
            0L,
            2L,
            false
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(gb.build(), PurificationConfig.defaults);
        int healingId = purified.resourceIdOf(healingPotion);
        int blessedSwordId = purified.resourceIdOf(blessedSword);

        assertEquals(1, purified.mainPrimaryProducersOf(healingId).length);
        assertEquals(0, purified.terminalUpgradesForTarget(healingId).size());
        assertEquals(0, purified.mainPrimaryProducersOf(blessedSwordId).length);
        assertEquals(1, purified.terminalUpgradesForTarget(blessedSwordId).size());
    }

    @Test
    void productionSolverAndInventoryRespectVariantsNonIdentityMergeAndExactComponents() throws Exception {
        var geneVariant = OfflineContentTypes.componentVariant(
            Namespace.of("thirdparty", "gene_vial"),
            OfflineContentTypes.itemContentType,
            Set.of("thirdparty:gene")
        );
        try (AutoCloseable ignored = OfflineContentTypes.registerScopedVariant(
            OfflineContentTypes.itemContentType,
            geneVialId,
            geneVariant
        )) {
            StackKey waterPotion = OfflineContentTypes.itemWithComponents(
                potionId,
                "{\"minecraft:potion_contents\":\"minecraft:water\"}"
            );
            StackKey awkwardPotion = OfflineContentTypes.itemWithComponents(
                potionId,
                "{\"minecraft:potion_contents\":\"minecraft:awkward\"}"
            );
            StackKey namedAwkward = OfflineContentTypes.itemWithComponents(
                potionId,
                "{\"minecraft:potion_contents\":\"minecraft:awkward\",\"minecraft:custom_name\":\"Found\"}"
            );
            StackKey healingPotion = OfflineContentTypes.itemWithComponents(
                potionId,
                "{\"minecraft:potion_contents\":\"minecraft:healing\"}"
            );
            StackKey regenPotion = OfflineContentTypes.itemWithComponents(
                potionId,
                "{\"minecraft:potion_contents\":\"minecraft:regeneration\"}"
            );
            StackKey wart = OfflineContentTypes.item("minecraft:nether_wart");
            StackKey melon = OfflineContentTypes.item("minecraft:glistering_melon_slice");

            StackKey bareTank = OfflineContentTypes.item(darkTankId);
            StackKey waterTank = OfflineContentTypes.itemWithComponents(darkTankId, "{\"fluid\":\"minecraft:water\"}");
            StackKey lavaTank = OfflineContentTypes.itemWithComponents(darkTankId, "{\"fluid\":\"minecraft:lava\"}");
            StackKey coolantCell = OfflineContentTypes.item("test:coolant_cell");
            StackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");

            StackKey fireGene = OfflineContentTypes.itemWithComponents(geneVialId, "{\"thirdparty:gene\":\"fire\"}");
            StackKey fireGeneLabeled = OfflineContentTypes.itemWithComponents(
                geneVialId,
                "{\"thirdparty:gene\":\"fire\",\"minecraft:custom_name\":\"Batch 7\"}"
            );
            StackKey iceGene = OfflineContentTypes.itemWithComponents(geneVialId, "{\"thirdparty:gene\":\"ice\"}");
            StackKey fireCore = OfflineContentTypes.item("thirdparty:fire_core");

            // Inventory merges namedAwkward into awkwardPotion without colliding with water/regen
            PlanningInventoryView inv = PlanningInventoryView.builder()
                    .add(namedAwkward, 1L)
                    .add(regenPotion, 3L)
                    .add(fireGeneLabeled, 2L)
                    .build();
            assertEquals(1L, inv.identityAmount(awkwardPotion));
            assertEquals(0L, inv.identityAmount(waterPotion));
            assertEquals(0L, inv.identityAmount(healingPotion));
            assertEquals(3L, inv.identityAmount(regenPotion));
            assertEquals(2L, inv.identityAmount(fireGene));
            assertEquals(0L, inv.identityAmount(iceGene));

            List<RawRecipeRecord> records = List.of(
                new RawRecipeRecord(
                    Namespace.ofMc("crafting"),
                    "vanilla",
                    Optional.of(ResourceLocation.fromNamespaceAndPath("test", "brew_awkward")),
                    List.of(),
                    List.of(
                        new RawIngredientSlot(Optional.empty(), List.of(waterPotion), 1L, SlotMatchMode.identity),
                        new RawIngredientSlot(Optional.empty(), List.of(wart), 1L, SlotMatchMode.identity)
                    ),
                    List.of(new RawOutputSlot(awkwardPotion, 1L)),
                    Map.of(),
                    1L
                ),
                new RawRecipeRecord(
                    Namespace.ofMc("crafting"),
                    "vanilla",
                    Optional.of(ResourceLocation.fromNamespaceAndPath("test", "brew_healing")),
                    List.of(),
                    List.of(
                        new RawIngredientSlot(Optional.empty(), List.of(awkwardPotion), 1L, SlotMatchMode.identity),
                        new RawIngredientSlot(Optional.empty(), List.of(melon), 1L, SlotMatchMode.identity)
                    ),
                    List.of(new RawOutputSlot(healingPotion, 1L)),
                    Map.of(),
                    2L
                ),
                new RawRecipeRecord(
                    Namespace.ofMc("crafting"),
                    "vanilla",
                    Optional.of(ResourceLocation.fromNamespaceAndPath("test", "coolant_from_water_tank")),
                    List.of(),
                    List.of(
                        new RawIngredientSlot(Optional.empty(), List.of(waterTank), 1L, SlotMatchMode.identityAndComponent),
                        new RawIngredientSlot(Optional.empty(), List.of(iron), 1L, SlotMatchMode.identity)
                    ),
                    List.of(new RawOutputSlot(coolantCell, 1L)),
                    Map.of(),
                    3L
                ),
                new RawRecipeRecord(
                    Namespace.ofMc("crafting"),
                    "vanilla",
                    Optional.of(ResourceLocation.fromNamespaceAndPath("test", "fire_core")),
                    List.of(),
                    List.of(
                        new RawIngredientSlot(Optional.empty(), List.of(fireGene), 1L, SlotMatchMode.identity),
                        new RawIngredientSlot(Optional.empty(), List.of(iron), 1L, SlotMatchMode.identity)
                    ),
                    List.of(new RawOutputSlot(fireCore, 1L)),
                    Map.of(),
                    4L
                )
            );

            RawRecipeCatalogSnapshot catalog = new RawRecipeCatalogSnapshot(1L, records, Set.of());
            WorldTruthSnapshot worldTruth = WorldTruthSnapshot.builder()
                    .worldSource(waterPotion, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                    .worldSource(wart, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                    .worldSource(melon, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                    .worldSource(iron, WorldTruthSnapshot.WorldSourceKind.blockDrop, 1.0, false)
                    .build();

            RecipeUniverse universe = new RuntimeUniverseAdapter(k -> Optional.empty()).adapt(catalog, worldTruth);
            AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
            UnifiedProductionSolver solver = new UnifiedProductionSolver();
            PlanMaterializer materializer = new PlanMaterializer();
            PureJavaMipBackend backend = new PureJavaMipBackend();

            // Case A: Holding renamed Awkward potion satisfies awkwardPotion directly (only melon acquired, no wart/water)
            ProductionBeliefSnapshot beliefWithNamedAwkward = ProductionBeliefSnapshot.builder()
                    .putOwnedStock(namedAwkward, 1L)
                    .build();
            ProductionQuery healQuery = ProductionQuery.transientCraft(healingPotion, 1L);
            SolvedFlowResult healFlow = solver.solve(model, beliefWithNamedAwkward, healQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimal, healFlow.status());
            MaterializedProductionPlan healPlan = materializer.materialize(
                model,
                beliefWithNamedAwkward,
                healQuery,
                healFlow
            );
            assertEquals(1L, healPlan.worldResourcesAcquired().getOrDefault(melon, 0L));
            assertEquals(0L, healPlan.worldResourcesAcquired().getOrDefault(wart, 0L));
            assertEquals(0L, healPlan.worldResourcesAcquired().getOrDefault(waterPotion, 0L));

            // Case B: Holding Regeneration potion does NOT satisfy Awkward potion -> must brew from water + wart
            ProductionBeliefSnapshot beliefWithRegen = ProductionBeliefSnapshot.builder()
                    .putOwnedStock(regenPotion, 5L)
                    .build();
            SolvedFlowResult regenHealFlow = solver.solve(model, beliefWithRegen, healQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimal, regenHealFlow.status());
            MaterializedProductionPlan regenHealPlan = materializer.materialize(
                model,
                beliefWithRegen,
                healQuery,
                regenHealFlow
            );
            assertEquals(1L, regenHealPlan.worldResourcesAcquired().getOrDefault(wart, 0L));
            assertEquals(1L, regenHealPlan.worldResourcesAcquired().getOrDefault(waterPotion, 0L));

            // Case C: Third-party VariantType: labeled fire gene satisfies fireGene, ice gene does NOT
            ProductionBeliefSnapshot beliefFireLabeled = ProductionBeliefSnapshot.builder()
                    .blockWorldSource(fireGene)
                    .putOwnedStock(fireGeneLabeled, 1L)
                    .build();
            ProductionQuery fireQuery = ProductionQuery.transientCraft(fireCore, 1L);
            SolvedFlowResult fireOk = solver.solve(model, beliefFireLabeled, fireQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimal, fireOk.status());
            MaterializedProductionPlan firePlan = materializer.materialize(model, beliefFireLabeled, fireQuery, fireOk);
            assertEquals(1L, firePlan.ownedStockUsed().getOrDefault(fireGene, 0L));

            ProductionBeliefSnapshot beliefIceOnly = ProductionBeliefSnapshot.builder()
                    .blockWorldSource(fireGene)
                    .putOwnedStock(iceGene, 5L)
                    .build();
            SolvedFlowResult fireBlocked = solver.solve(model, beliefIceOnly, fireQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimalWithAssumptions, fireBlocked.status());

            // Case D: Exact-component slot rejects bareTank & lavaTank, accepts exact waterTank
            ProductionBeliefSnapshot beliefWrongTanks = ProductionBeliefSnapshot.builder()
                    .blockWorldSource(waterTank)
                    .putOwnedStock(bareTank, 5L)
                    .putOwnedStock(lavaTank, 5L)
                    .build();
            ProductionQuery coolantQuery = ProductionQuery.transientCraft(coolantCell, 1L);
            SolvedFlowResult tankBlocked = solver.solve(model, beliefWrongTanks, coolantQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimalWithAssumptions, tankBlocked.status());

            ProductionBeliefSnapshot beliefWaterTank = ProductionBeliefSnapshot.builder()
                    .blockWorldSource(waterTank)
                    .putOwnedStock(waterTank, 1L)
                    .build();
            SolvedFlowResult tankOk = solver.solve(model, beliefWaterTank, coolantQuery, backend);
            assertEquals(SolvedFlowResult.Status.optimal, tankOk.status());
            MaterializedProductionPlan tankPlan = materializer.materialize(model, beliefWaterTank, coolantQuery, tankOk);
            assertEquals(1L, tankPlan.ownedStockUsed().getOrDefault(waterTank, 0L));

            // Case E: PromptSubjectResolver keeps distinct potions separate while merging extra-component duplicates
            CompiledRecipeGraph compiledGraph = PlanningTestSupport.compile(List.of());
            StackKey plainSword = OfflineContentTypes.item(swordId);
            StackKey damagedSword = OfflineContentTypes.itemWithComponents(swordId, "{\"minecraft:damage\":12}");

            List<DecisionPrompt> prompts = List.of(
                resourcePrompt("p1", healingPotion),
                resourcePrompt("p2", regenPotion),
                resourcePrompt("p3", plainSword),
                resourcePrompt("p4", damagedSword)
            );
            List<ResolvedPrompt> resolved = PromptSubjectResolver.resolveAll(
                prompts,
                null,
                compiledGraph
            );
            assertEquals(3, resolved.size());
            assertEquals(healingPotion, resolved.get(0).primaryResource());
            assertEquals(regenPotion, resolved.get(1).primaryResource());
            assertEquals(plainSword, resolved.get(2).primaryResource());
        }
    }

    private static DecisionPrompt resourcePrompt(String id, StackKey resource) {
        ResourceRule rule = new ResourceRule(
            "rule:" + id,
            GuidanceScope.session,
            RuleStrength.softPrefer,
            resource,
            true
        );
        DecisionOption accept = new DecisionOption(
            "opt:" + id + ":accept",
            "Accept",
            CostVector.zero,
            List.of(rule)
        );
        DecisionOption skip = new DecisionOption(
            "opt:" + id + ":skip",
            "Skip",
            CostVector.zero,
            List.of()
        );
        return new DecisionPrompt(
            id,
            DecisionPromptKind.baseOrSupplyBoundary,
            "Prompt " + id,
            "Summary",
            1.0,
            List.of(accept, skip)
        );
    }
}
