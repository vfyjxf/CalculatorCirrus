package dev.vfyjxf.cirrus.recipe.execution;

import dev.vfyjxf.cirrus.api.content.stock.Stock;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionPlanConditioner.Environment;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionPlanConditioner.RecipeStoichiometry;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionPlanConditioner.RecipeStoichiometry.InputRate;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionPlanConditioner.RecipeStoichiometry.OutputRate;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class ExecutionPlanConditionerTest {

    private static final CompiledRecipeKey planksKey = recipeKey("minecraft:oak_planks", 1L);
    private static final CompiledRecipeKey tableKey = recipeKey("minecraft:crafting_table", 2L);
    private static final CompiledRecipeKey stickKey = recipeKey("minecraft:stick", 3L);
    private static final CompiledRecipeKey furnaceKey = recipeKey("minecraft:furnace", 4L);
    private static final CompiledRecipeKey campfireKey = recipeKey("minecraft:campfire", 5L);

    @Test
    void prunesCraftingTableAndExclusiveUpstreamWhenTableAlreadyOpen(MinecraftServer server) {
        StackKey oakLog = StackKey.ofItem(Items.OAK_LOG);
        StackKey oakPlanks = StackKey.ofItem(Items.OAK_PLANKS);
        StackKey craftingTable = StackKey.ofItem(Items.CRAFTING_TABLE);
        StackKey cobble = StackKey.ofItem(Items.COBBLESTONE);
        StackKey furnace = StackKey.ofItem(Items.FURNACE);
        MachineEntry tableMachine = MachineEntry.fromKey(craftingTable);

        ProductionPlan plan = new ProductionPlan(
            "furnace-plan",
            "cirrus.strategy.balanced",
            List.of(
                acquire("acq_log", oakLog, 1L),
                acquire("acq_cobble", cobble, 8L),
                craft("craft_planks", List.of("acq_log"), planksKey, 1L, Optional.empty(), Map.of(0, slot(oakLog))),
                craft("craft_table", List.of("craft_planks"), tableKey, 1L, Optional.empty(), Map.of(0, slot(oakPlanks))),
                provision("fac_table", List.of("craft_table"), tableMachine),
                craft(
                    "craft_furnace",
                    List.of("acq_cobble", "fac_table"),
                    furnaceKey,
                    1L,
                    Optional.of(tableMachine),
                    Map.of(0, slot(cobble))
                )
            ),
            new PreparationSummary(
                StockLedger.empty,
                StockLedger.empty,
                Map.of(tableMachine, 1),
                List.of(),
                List.of()
            ),
            List.of(),
            CostVector.zero,
            validCertificate()
        );

        ExecutionPlanConditioner.StoichiometryResolver stoich = stoichiometryMap(
            Map.of(
                planksKey,
                new RecipeStoichiometry(List.of(new InputRate(oakLog, null, 1L)), List.of(new OutputRate(oakPlanks, 4L)), List.of()),
                tableKey,
                new RecipeStoichiometry(List.of(new InputRate(oakPlanks, null, 4L)), List.of(new OutputRate(craftingTable, 1L)), List.of()),
                furnaceKey,
                new RecipeStoichiometry(List.of(new InputRate(cobble, null, 8L)), List.of(new OutputRate(furnace, 1L)), List.of())
            )
        );

        ProductionPlan conditioned = ExecutionPlanConditioner.condition(
            plan,
            new Environment(Set.of(craftingTable), null, Set.of(furnace)),
            stoich
        );

        List<String> stepIds = conditioned.steps().stream().map(PlanStep::stepId).toList();
        assertEquals(List.of("acq_cobble", "craft_furnace"), stepIds);
        CraftStep furnaceStep = (CraftStep) conditioned.steps().get(1);
        assertEquals(List.of("acq_cobble"), furnaceStep.dependsOnStepIds());
        assertTrue(conditioned.preparation().machinesToProvision().isEmpty());
    }

    @Test
    void shrinksSharedUpstreamPlanksAndLogsWhenCraftingTablePruned(MinecraftServer server) {
        StackKey oakLog = StackKey.ofItem(Items.OAK_LOG);
        StackKey oakPlanks = StackKey.ofItem(Items.OAK_PLANKS);
        StackKey stick = StackKey.ofItem(Items.STICK);
        StackKey coal = StackKey.ofItem(Items.COAL);
        StackKey craftingTable = StackKey.ofItem(Items.CRAFTING_TABLE);
        StackKey campfire = StackKey.ofItem(Items.CAMPFIRE);
        MachineEntry tableMachine = MachineEntry.fromKey(craftingTable);

        // Originally needs 5 oak logs (2 -> 8 planks: 4 for crafting table + 2 for sticks, plus 3 logs for campfire).
        ProductionPlan plan = new ProductionPlan(
            "campfire-plan",
            "cirrus.strategy.balanced",
            List.of(
                acquire("acq_log", oakLog, 5L),
                acquire("acq_coal", coal, 1L),
                craft("craft_planks", List.of("acq_log"), planksKey, 2L, Optional.empty(), Map.of(0, slot(oakLog))),
                craft("craft_table", List.of("craft_planks"), tableKey, 1L, Optional.empty(), Map.of(0, slot(oakPlanks))),
                provision("fac_table", List.of("craft_table"), tableMachine),
                craft("craft_stick", List.of("craft_planks"), stickKey, 1L, Optional.empty(), Map.of(0, slot(oakPlanks))),
                craft(
                    "craft_campfire",
                    List.of("acq_log", "acq_coal", "craft_stick", "fac_table"),
                    campfireKey,
                    1L,
                    Optional.of(tableMachine),
                    Map.of(0, slot(oakLog), 1, slot(stick), 2, slot(coal))
                )
            ),
            PreparationSummary.empty,
            List.of(),
            CostVector.zero,
            validCertificate()
        );

        ExecutionPlanConditioner.StoichiometryResolver stoich = stoichiometryMap(
            Map.of(
                planksKey,
                new RecipeStoichiometry(List.of(new InputRate(oakLog, null, 1L)), List.of(new OutputRate(oakPlanks, 4L)), List.of()),
                tableKey,
                new RecipeStoichiometry(List.of(new InputRate(oakPlanks, null, 4L)), List.of(new OutputRate(craftingTable, 1L)), List.of()),
                stickKey,
                new RecipeStoichiometry(List.of(new InputRate(oakPlanks, null, 2L)), List.of(new OutputRate(stick, 4L)), List.of()),
                campfireKey,
                new RecipeStoichiometry(
                    List.of(
                        new InputRate(oakLog, null, 3L),
                        new InputRate(stick, null, 3L),
                        new InputRate(coal, null, 1L)
                    ),
                    List.of(new OutputRate(campfire, 1L)),
                    List.of()
                )
            )
        );

        ProductionPlan conditioned = ExecutionPlanConditioner.condition(
            plan,
            new Environment(Set.of(craftingTable), null, Set.of(campfire)),
            stoich
        );

        List<String> stepIds = conditioned.steps().stream().map(PlanStep::stepId).toList();
        assertEquals(List.of("acq_log", "acq_coal", "craft_planks", "craft_stick", "craft_campfire"), stepIds);

        AcquireStep logStep = (AcquireStep) conditioned.steps().get(0);
        assertEquals(4L, logStep.amount());

        CraftStep planksStep = (CraftStep) conditioned.steps().get(2);
        assertEquals(1L, planksStep.batches());

        CraftStep stickStep = (CraftStep) conditioned.steps().get(3);
        assertEquals(1L, stickStep.batches());

        CraftStep campfireStep = (CraftStep) conditioned.steps().get(4);
        assertFalse(campfireStep.dependsOnStepIds().contains("fac_table"));
    }

    @Test
    void keepsCraftingTableWhenNotAvailableAndNeverPrunesTargetCraftingTable(MinecraftServer server) {
        StackKey oakPlanks = StackKey.ofItem(Items.OAK_PLANKS);
        StackKey craftingTable = StackKey.ofItem(Items.CRAFTING_TABLE);
        StackKey cobble = StackKey.ofItem(Items.COBBLESTONE);
        StackKey furnace = StackKey.ofItem(Items.FURNACE);
        MachineEntry tableMachine = MachineEntry.fromKey(craftingTable);

        ProductionPlan furnacePlan = new ProductionPlan(
            "furnace-no-table",
            "cirrus.strategy.balanced",
            List.of(
                craft("craft_table", List.of(), tableKey, 1L, Optional.empty(), Map.of(0, slot(oakPlanks))),
                provision("fac_table", List.of("craft_table"), tableMachine),
                craft("craft_furnace", List.of("fac_table"), furnaceKey, 1L, Optional.of(tableMachine), Map.of(0, slot(cobble)))
            ),
            PreparationSummary.empty,
            List.of(),
            CostVector.zero,
            validCertificate()
        );

        ExecutionPlanConditioner.StoichiometryResolver stoich = stoichiometryMap(
            Map.of(
                tableKey,
                new RecipeStoichiometry(List.of(new InputRate(oakPlanks, null, 4L)), List.of(new OutputRate(craftingTable, 1L)), List.of()),
                furnaceKey,
                new RecipeStoichiometry(List.of(new InputRate(cobble, null, 8L)), List.of(new OutputRate(furnace, 1L)), List.of())
            )
        );

        // No open table and no table in stock -> keep crafting_table step!
        ProductionPlan untouched = ExecutionPlanConditioner.condition(furnacePlan, Environment.empty, stoich);
        assertEquals(3, untouched.steps().size());

        // Table already carried in live inventory -> prune redundant table provision for Furnace!
        Stock stockWithTable = Stock.empty();
        stockWithTable.add(ContentStack.fromStack(new ItemStack(Items.CRAFTING_TABLE)));
        ProductionPlan prunedByStock = ExecutionPlanConditioner.condition(
            furnacePlan,
            new Environment(Set.of(), stockWithTable, Set.of(furnace)),
            stoich
        );
        assertEquals(List.of("craft_furnace"), prunedByStock.steps().stream().map(PlanStep::stepId).toList());

        // User explicitly targets Crafting Table itself (sink CraftStep) -> NEVER prune!
        ProductionPlan tableTargetPlan = new ProductionPlan(
            "target-table",
            "cirrus.strategy.balanced",
            List.of(craft("craft_table", List.of(), tableKey, 2L, Optional.empty(), Map.of(0, slot(oakPlanks)))),
            PreparationSummary.empty,
            List.of(),
            CostVector.zero,
            validCertificate()
        );
        ProductionPlan keptTarget = ExecutionPlanConditioner.condition(
            tableTargetPlan,
            new Environment(Set.of(craftingTable), stockWithTable, Set.of(craftingTable)),
            stoich
        );
        assertEquals(1, keptTarget.steps().size());
        assertEquals(2L, ((CraftStep) keptTarget.steps().get(0)).batches());
    }

    private static ExecutionPlanConditioner.StoichiometryResolver stoichiometryMap(
        Map<CompiledRecipeKey, RecipeStoichiometry> map
    ) {
        return (key, slots, cats) -> Optional.ofNullable(map.get(key));
    }

    private static CompiledRecipeKey recipeKey(String id, long hash) {
        return new CompiledRecipeKey(Namespace.ofMc("crafting"), Optional.of(ResourceLocation.parse(id)), hash);
    }

    private static SlotBinding slot(StackKey key) {
        return new SlotBinding(key, List.of(key));
    }

    private static AcquireStep acquire(String id, StackKey resource, long amount) {
        return new AcquireStep(id, List.of(), resource, amount, AcquisitionKind.manualGather, CostVector.zero);
    }

    private static CraftStep craft(
        String id,
        List<String> deps,
        CompiledRecipeKey key,
        long batches,
        Optional<MachineEntry> machine,
        Map<Integer, SlotBinding> slots
    ) {
        return new CraftStep(id, deps, key, batches, machine, false, slots, Map.of(), CostVector.zero);
    }

    private static ProvisionMachineStep provision(String id, List<String> deps, MachineEntry machine) {
        return new ProvisionMachineStep(id, deps, machine, Optional.empty(), 1, !deps.isEmpty(), CostVector.zero);
    }

    private static VerificationCertificate validCertificate() {
        return new VerificationCertificate(true, true, true, true, true, true, List.of());
    }
}
