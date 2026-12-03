package dev.vfyjxf.cirrus.api.recipe;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ChanceNormalizationMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.PoweredToolMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.ToolRepairSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.context.CalculatorProjectionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionEffects;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionOptions;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Unbreakable;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
public class ExtendedProjectionPipelineTest {

    private static final DummySystem system = new DummySystem();
    private static final DummyRecipe dummy = new DummyRecipe("extended_test");

    @Test
    void poweredToolMatchesDurabilityEquivalenceAndUnpacksInPipeline(MinecraftServer server) {
        ItemStack tool = new ItemStack(Items.NETHERITE_PICKAXE);
        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(
                    InputContent.fromItemStack(tool),
                    ProjectionAttributes.of(ProjectionKeys.toolEnergyCost, 500L)
                            .with(ProjectionKeys.toolEnergyCapacity, 10_000L),
                    ProjectionTags.of(ProjectionKeys.Tags.poweredTool)
                )
                .input(InputContent.fromItemStack(new ItemStack(Items.IRON_ORE)))
                .input(InputContent.fromTimeTick(40))
                .output(OutputContent.fromItemStack(new ItemStack(Items.RAW_IRON, 2)))
                .build();

        // Mode 1: toolCharge -> EnergyToolContent equivalent to DurabilityContent in planner bridge
        ProjectionPipeline fullPipeline = ProjectionPipeline.of(
            BuiltinProjectionEffects.poweredToolCost,
            BuiltinProjectionEffects.poweredToolToEnergy,
            BuiltinProjectionEffects.machineOverclock,
            BuiltinProjectionEffects.parallelBatchScaling
        );
        ProjectionResult chargeRes = fullPipeline.trace(new ExecutionContext(), raw);
        assertTrue(chargeRes.runnable());

        var slot0 = chargeRes.projected().slot(SlotAddress.input(0));
        assertNotNull(slot0);
        assertTrue(slot0.content() instanceof EnergyToolContent);
        EnergyToolContent energyTool = (EnergyToolContent) slot0.content();
        assertEquals(500L, energyTool.energyCost());
        assertEquals(10_000L, energyTool.maxCapacity());
        assertEquals(20L, energyTool.usesPerTool());
        assertFalse(energyTool.consumesWholeTool());

        CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(energyTool, 0);
        assertNull(mapped.dropReason());
        assertNotNull(mapped.slot());
        assertEquals(500, mapped.slot().durabilityCostPerBatch());
        assertEquals(10_000, mapped.slot().maxDurability());

        // Mode 2: unpackToEnergy + overclock (200% energy) + parallel (4x) pipeline composition
        ExecutionContext unpackCtx = new ExecutionContext()
                .set(ProjectionKeys.poweredToolMode, PoweredToolMode.unpackToEnergy)
                .set(ProjectionKeys.energyMultiplierPercent, 200L)
                .set(ProjectionKeys.speedMultiplierPercent, 200L)
                .set(ProjectionKeys.parallelBatchCount, 4L);
        ProjectionResult unpackedRes = fullPipeline.trace(unpackCtx, raw);
        assertTrue(unpackedRes.runnable());

        var unpackedToolSlot = unpackedRes.projected().slot(SlotAddress.input(0));
        assertNotNull(unpackedToolSlot);
        assertTrue(((InputContent) unpackedToolSlot.content()).notConsumed());
        assertTrue(unpackedToolSlot.tags().has(ProjectionKeys.Tags.catalyst));

        // Extracted 500 FE -> 1000 FE (200% energy overclock) -> 4000 FE (4x parallel)
        ProjectionSlot<InputContent> energySlot = unpackedRes.projected().inputs().detect(
            s -> s.content() instanceof ValueContent<?> val && val.type() == CirrusTypes.Contents.energy
        );
        assertNotNull(energySlot);
        assertEquals(4_000L, energySlot.amount());

        // Time 40t -> 20t (200% speed overclock), unchanged by 4x parallel
        ProjectionSlot<InputContent> timeSlot = unpackedRes.projected().inputs().detect(
            s -> s.content() instanceof ValueContent<?> val && val.type() == CirrusTypes.Contents.time
        );
        assertNotNull(timeSlot);
        assertEquals(20L, timeSlot.amount());

        // Consumed item input (1 -> 4) & output (2 -> 8) scaled by parallel factor
        assertEquals(4L, Objects.requireNonNull(unpackedRes.projected().slot(SlotAddress.input(1))).amount());
        assertEquals(8L, Objects.requireNonNull(unpackedRes.projected().slot(SlotAddress.output(0))).amount());
    }

    @Test
    void toolRepairChainsIntoComponentInheritanceWithMaterialScaling(MinecraftServer server) {
        ItemStack wornPick = new ItemStack(Items.DIAMOND_PICKAXE);
        wornPick.setDamageValue(780); // ~50% of 1561 -> requires 2 diamonds at 25% (390) each
        wornPick.set(DataComponents.CUSTOM_NAME, Component.literal("Vein Miner"));

        SlotAddress targetAddr = SlotAddress.input(0);
        SlotAddress matAddr = SlotAddress.input(1);
        ToolRepairSpec anvilSpec = ToolRepairSpec.vanillaAnvilMaterial(targetAddr, matAddr);

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .tag(ProjectionKeys.Tags.toolRepair)
                .attribute(ProjectionKeys.toolRepair, anvilSpec)
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .build();

        ProjectionPipeline pipeline = ProjectionPipeline.of(
            BuiltinProjectionEffects.toolRepair,
            BuiltinProjectionEffects.componentInheritance
        );

        // Auto-scale enabled: 1 -> 2 diamonds, full repair to 0 damage, custom name preserved
        ExecutionContext autoCtx = new ExecutionContext()
                .set(ProjectionKeys.upgradeSourceStack, wornPick)
                .set(ProjectionKeys.repairAutoScaleMaterial, true);
        ProjectionResult autoRes = pipeline.trace(autoCtx, raw);
        assertTrue(autoRes.runnable());
        assertEquals(2L, Objects.requireNonNull(autoRes.projected().slot(matAddr)).amount());

        ItemStack repairedFull = extractItem(Objects.requireNonNull(autoRes.projected().slot(SlotAddress.output(0))));
        assertEquals(0, repairedFull.getDamageValue());
        assertEquals(Component.literal("Vein Miner"), repairedFull.get(DataComponents.CUSTOM_NAME));

        // Auto-scale disabled: 1 diamond restores 390 -> 390 damage left, custom name preserved
        ExecutionContext singleMatCtx = new ExecutionContext()
                .set(ProjectionKeys.upgradeSourceStack, wornPick)
                .set(ProjectionKeys.repairAutoScaleMaterial, false);
        ProjectionResult partialRes = pipeline.trace(singleMatCtx, raw);
        assertEquals(1L, Objects.requireNonNull(partialRes.projected().slot(matAddr)).amount());

        ItemStack repairedPartial = extractItem(Objects.requireNonNull(partialRes.projected().slot(SlotAddress.output(0))));
        assertEquals(390, repairedPartial.getDamageValue());
        assertEquals(Component.literal("Vein Miner"), repairedPartial.get(DataComponents.CUSTOM_NAME));
    }

    @Test
    void componentInheritanceSupportsPartialCopyDamagePolicyOverridesAndMutations(MinecraftServer server) {
        ItemStack wornDiamond = new ItemStack(Items.DIAMOND_PICKAXE);
        wornDiamond.setDamageValue(780); // ~50% of 1561
        wornDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("Ancient Pick"));
        wornDiamond.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Should not copy"))));

        SlotAddress baseAddr = SlotAddress.input(0);
        ComponentInheritanceSpec spec = ComponentInheritanceSpec.builder(baseAddr)
                .inheritOnly(DataComponents.CUSTOM_NAME, DataComponents.DAMAGE)
                .damagePolicy(ComponentInheritanceSpec.DamageTransferPolicy.preserveRatio)
                .overrideComponent(DataComponents.UNBREAKABLE, new Unbreakable(true))
                .mutate(ComponentInheritanceSpec.ComponentMutation.incrementAnvilRepairCost())
                .build();

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.NETHERITE_PICKAXE)),
                    ProjectionAttributes.of(ProjectionKeys.componentInheritance, spec),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();

        ProjectionPipeline pipeline = ProjectionPipeline.of(BuiltinProjectionEffects.componentInheritance);

        // 1. With worn/named source stack: partial copy + proportional damage + override + mutation
        ExecutionContext ctx = new ExecutionContext().set(ProjectionKeys.upgradeSourceStack, wornDiamond);
        ProjectionResult res = pipeline.trace(ctx, raw);
        ItemStack out = extractItem(Objects.requireNonNull(res.projected().slot(SlotAddress.output(0))));

        assertEquals(Component.literal("Ancient Pick"), out.get(DataComponents.CUSTOM_NAME));
        assertEquals(ItemLore.EMPTY, out.get(DataComponents.LORE));
        int expectedScaledDamage = (int) Math.round(780.0 * out.getMaxDamage() / wornDiamond.getMaxDamage());
        assertEquals(expectedScaledDamage, out.getDamageValue());
        assertTrue(out.has(DataComponents.UNBREAKABLE));
        assertEquals(Integer.valueOf(1), out.get(DataComponents.REPAIR_COST));

        // 2. Even with plain source stack (empty patch), upgrade overrides & mutations still apply
        ProjectionResult plainRes = pipeline.trace(new ExecutionContext(), raw);
        ItemStack plainOut = extractItem(Objects.requireNonNull(plainRes.projected().slot(SlotAddress.output(0))));
        assertTrue(plainOut.has(DataComponents.UNBREAKABLE));
        assertEquals(Integer.valueOf(1), plainOut.get(DataComponents.REPAIR_COST));
    }

    @Test
    void chanceNormalizationRespectsBulkGuardsRareCutoffStripAndAverageModes(MinecraftServer server) {
        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.GRAVEL)))
                .input(InputContent.fromItemStack(new ItemStack(Items.FLINT_AND_STEEL), 1, RecipeContent.MIN_CHANCE))
                .output(OutputContent.fromItemStack(new ItemStack(Items.SAND)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.FLINT), 1, 0.25f))
                .output(OutputContent.fromItemStack(new ItemStack(Items.GOLD_NUGGET), 1, 0.01f))
                .build();

        ProjectionPipeline pipeline = ProjectionPipeline.of(BuiltinProjectionEffects.chanceNormalization);

        // 1. Small batch (< minBatchSize=16): non-blocking guard skips normalization
        ExecutionContext smallBatchCtx = new ExecutionContext()
                .set(ProjectionKeys.chanceNormalizationMode, ChanceNormalizationMode.average)
                .set(ProjectionKeys.chanceMinBatchSize, 16L)
                .set(ProjectionContextKeys.calculator, new CalculatorProjectionContext(null, 4, 1L));
        ProjectionResult smallRes = pipeline.trace(smallBatchCtx, raw);
        assertTrue(smallRes.runnable());
        assertFalse(smallRes.guardFindings().isEmpty());
        assertEquals("cirrus.projection.guard.batch_below_minimum", smallRes.guardFindings().getFirst().reasonCode());
        assertEquals(3, smallRes.projected().outputs().size());
        assertEquals(0.25f, Objects.requireNonNull(smallRes.projected().slot(SlotAddress.output(1))).chance(), 1e-4f);

        // 2. Large batch (64 >= 16) in average mode with 5% cutoff:
        //    1% gold nugget stripped; 25% flint averaged via 4x LCM batch -> 4 gravel -> 4 sand + 1 flint (100%)
        ExecutionContext bulkAvgCtx = new ExecutionContext()
                .set(ProjectionKeys.chanceNormalizationMode, ChanceNormalizationMode.average)
                .set(ProjectionKeys.chanceMinBatchSize, 16L)
                .set(ProjectionKeys.chanceMinPercent, 5L)
                .set(ProjectionKeys.chanceMaxBatchScale, 100L)
                .set(ProjectionContextKeys.calculator, new CalculatorProjectionContext(null, 64, 1L));
        ProjectionResult avgRes = pipeline.trace(bulkAvgCtx, raw);
        assertTrue(avgRes.runnable());
        assertEquals(4L, Objects.requireNonNull(avgRes.projected().slot(SlotAddress.input(0))).amount());
        // Catalyst (chance == 0) must remain untouched at 1 and 0%
        var catalystSlot = Objects.requireNonNull(avgRes.projected().slot(SlotAddress.input(1)));
        assertEquals(1L, catalystSlot.amount());
        assertTrue(((InputContent) catalystSlot.content()).notConsumed());
        // Rare 1% output removed; remaining outputs are 100% deterministic
        assertNull(avgRes.projected().slot(SlotAddress.output(2)));
        var sandOut = Objects.requireNonNull(avgRes.projected().slot(SlotAddress.output(0)));
        var flintOut = Objects.requireNonNull(avgRes.projected().slot(SlotAddress.output(1)));
        assertEquals(4L, sandOut.amount());
        assertTrue(sandOut.constantly());
        assertEquals(1L, flintOut.amount());
        assertTrue(flintOut.constantly());
        assertNull(CirrusContentBridge.mapOutput((OutputContent) flintOut.content()).dropReason());

        // 3. Bulk strip mode: drops probabilistic outputs, leaves guaranteed sand
        ExecutionContext bulkStripCtx = new ExecutionContext()
                .set(ProjectionKeys.chanceNormalizationMode, ChanceNormalizationMode.strip)
                .set(ProjectionKeys.chanceMinBatchSize, 16L)
                .set(ProjectionKeys.chanceBatchSize, 32L);
        ProjectionResult stripRes = pipeline.trace(bulkStripCtx, raw);
        assertTrue(stripRes.runnable());
        assertEquals(1, stripRes.projected().outputs().size());
        assertEquals(1L, Objects.requireNonNull(stripRes.projected().slot(SlotAddress.output(0))).amount());

        // 4. Safety guard: strip mode refuses to empty a recipe whose ONLY output is probabilistic
        RecipeProjection probOnly = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.GRAVEL)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.FLINT), 1, 0.25f))
                .build();
        ProjectionResult guardedStrip = pipeline.trace(bulkStripCtx, probOnly);
        assertTrue(guardedStrip.runnable());
        assertEquals(1, guardedStrip.projected().outputs().size());
        assertTrue(
            guardedStrip.guardFindings()
                    .anySatisfy(f -> "cirrus.projection.guard.no_guaranteed_output".equals(f.reasonCode()))
        );
    }

    @Test
    void unbreakableToolReductionAndFluidContainerReturnFoldWorkCleanly(MinecraftServer server) {
        ItemStack unbreakablePick = new ItemStack(Items.DIAMOND_PICKAXE);
        unbreakablePick.set(DataComponents.UNBREAKABLE, new Unbreakable(true));

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(
                    InputContent.fromItemStack(unbreakablePick),
                    ProjectionAttributes.of(ProjectionKeys.durabilityCost, 4),
                    ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                )
                .input(
                    InputContent.fromItemStack(new ItemStack(Items.IRON_PICKAXE)),
                    ProjectionAttributes.of(ProjectionKeys.durabilityCost, 4),
                    ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                )
                .input(InputContent.fromItemStack(new ItemStack(Items.WATER_BUCKET, 3)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.CLAY)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.BUCKET, 3)))
                .build();

        ExecutionContext ctx = new ExecutionContext()
                .set(ProjectionKeys.autoFoldFluidContainers, true)
                .set(ProjectionKeys.unbreakableToolAsCatalyst, true)
                .set(ProjectionKeys.toolUnbreakingLevel, 3L);

        ProjectionPipeline pipeline = ProjectionPipeline.of(
            BuiltinProjectionEffects.fluidContainerReturnFold,
            BuiltinProjectionEffects.durabilityCost,
            BuiltinProjectionEffects.unbreakableToolReduction
        );
        ProjectionResult res = pipeline.trace(ctx, raw);
        assertTrue(res.runnable());

        // Unbreakable tool -> non-consumed catalyst
        var slot0 = Objects.requireNonNull(res.projected().slot(SlotAddress.input(0)));
        assertTrue(((InputContent) slot0.content()).notConsumed());
        assertTrue(slot0.tags().has(ProjectionKeys.Tags.catalyst));

        // Normal iron pickaxe (-4 dur) with Unbreaking III -> -1 dur
        var slot1 = Objects.requireNonNull(res.projected().slot(SlotAddress.input(1)));
        assertTrue(slot1.content() instanceof DurabilityContent);
        assertEquals(1, ((DurabilityContent) slot1.content()).durabilityCost());

        // 3x Water Bucket + 3x Empty Bucket output -> 3000 mB Water + FluidContainerContent catalyst, empty bucket output removed
        var waterSlot = Objects.requireNonNull(res.projected().slot(SlotAddress.input(2)));
        assertEquals(3000L, waterSlot.amount());
        assertTrue(res.projected().inputs().anySatisfy(s -> s.content() instanceof FluidContainerContent));
        assertNull(res.projected().slot(SlotAddress.output(1)));
        assertEquals(1, res.projected().outputs().size());
    }

    @Test
    void builtinProjectionOptionsNormalizeAndExposeCleanly() {
        assertFalse(BuiltinProjectionOptions.all().isEmpty());
        assertEquals(ChanceNormalizationMode.off, BuiltinProjectionOptions.chanceNormalizationMode.defaultValue());
        assertEquals(PoweredToolMode.toolCharge, BuiltinProjectionOptions.poweredToolMode.defaultValue());
        assertEquals(64L, BuiltinProjectionOptions.parallelBatchCount.normalize(999L));
        assertEquals(1L, BuiltinProjectionOptions.parallelBatchCount.normalize(-5L));
    }

    private static ItemStack extractItem(ProjectionSlot<? extends RecipeContent> slot) {
        assertTrue(slot.content() instanceof StackContent<?, ?>);
        return ((StackContent<?, ?>) slot.content()).<Item, ItemStack>cast().content().value();
    }

    private record DummyRecipe(String name) {}

    private static final class DummySystem extends BasicRecipeSystem<DummyRecipe> {
        private DummySystem() {
            super(Namespace.of("test", "extended_projection"));
        }

        @Override
        public Class<?> basicType() {
            return DummyRecipe.class;
        }

        @Override
        public ResourceLocation getId(DummyRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath("test", recipe.name());
        }

        @Override
        public @Nullable DummyRecipe findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable DummyRecipe findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public int hash(DummyRecipe recipe) {
            return recipe.hashCode();
        }

        @Override
        public boolean sameRecipe(DummyRecipe first, DummyRecipe second) {
            return Objects.equals(first, second);
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, DummyRecipe recipe) {
            return ResolveResult.failed(ResolveError.unsupported);
        }

        @Override
        public @Unmodifiable RichIterable<DummyRecipe> allRecipes() {
            return Lists.immutable.empty();
        }
    }
}
