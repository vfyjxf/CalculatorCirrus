package dev.vfyjxf.cirrus.api.recipe;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.HeuristicCandidate;
import dev.vfyjxf.cirrus.api.recipe.projection.PoweredToolMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionOverrideSnapshot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionRuleOverride;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfileStore;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionEffects;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionOptions;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
public class ProjectionHeuristicAndOverrideTest {

    private static final DummySystem system = new DummySystem();
    private static final DummyRecipe dummy = new DummyRecipe("heuristic_override_test");

    private static ProjectionPipeline fullBuiltinPipeline() {
        return ProjectionPipeline.of(
            BuiltinProjectionEffects.userRuleOverrides,
            BuiltinProjectionEffects.heuristicDiscovery,
            BuiltinProjectionEffects.fluidContainerUnpack,
            BuiltinProjectionEffects.fluidContainerReturnFold,
            BuiltinProjectionEffects.durabilityCost,
            BuiltinProjectionEffects.poweredToolCost,
            BuiltinProjectionEffects.durabilityToEnergy,
            BuiltinProjectionEffects.poweredToolToEnergy,
            BuiltinProjectionEffects.toolRepair,
            BuiltinProjectionEffects.componentInheritance,
            BuiltinProjectionEffects.machineOverclock,
            BuiltinProjectionEffects.parallelBatchScaling,
            BuiltinProjectionEffects.guaranteedOutput
        );
    }

    @Test
    void durabilityToolVariantConvertsToEnergyAndUnpacksInPipeline(MinecraftServer server) {
        ItemStack pickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
        ResourceLocation pickaxeId = BuiltInRegistries.ITEM.getKey(Items.DIAMOND_PICKAXE);
        int maxDamage = pickaxe.getMaxDamage();
        assertTrue(maxDamage > 1000);

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(pickaxe))
                .input(InputContent.fromItemStack(new ItemStack(Items.IRON_ORE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.RAW_IRON, 2)))
                .build();

        // Declare the tool as an electric variant of a durability tool: 2 dur * 250 FE/dur = 500 FE
        ProjectionOverrideSnapshot overrides = new ProjectionOverrideSnapshot(
            Map.of(pickaxeId, ProjectionRuleOverride.durabilityToEnergy(2, 250L)),
            Map.of(),
            Map.of()
        );
        ProjectionPipeline pipeline = fullBuiltinPipeline();

        // 1. Default toolCharge mode: durabilityCost (-2 dur) -> durabilityToEnergy (-500 FE, cap = maxDamage * 250)
        ExecutionContext ctx = new ExecutionContext().set(ProjectionKeys.ruleOverrides, overrides);
        ProjectionResult res = pipeline.trace(ctx, raw);
        assertTrue(res.runnable());

        var slot0 = res.projected().slot(SlotAddress.input(0));
        assertNotNull(slot0);
        assertTrue(slot0.content() instanceof EnergyToolContent);
        EnergyToolContent energyTool = (EnergyToolContent) slot0.content();
        assertEquals(500L, energyTool.energyCost());
        assertEquals(maxDamage * 250L, energyTool.maxCapacity());
        assertEquals(maxDamage / 2L, energyTool.usesPerTool());

        // 2. When convertPoweredDurabilityTools is disabled, the slot remains a DurabilityContent(-2)
        ExecutionContext noConvertCtx = new ExecutionContext()
                .set(ProjectionKeys.ruleOverrides, overrides)
                .set(ProjectionKeys.convertPoweredDurabilityTools, false);
        ProjectionResult durRes = pipeline.trace(noConvertCtx, raw);
        var durSlot = durRes.projected().slot(SlotAddress.input(0));
        assertNotNull(durSlot);
        assertTrue(durSlot.content() instanceof DurabilityContent);
        assertEquals(2, ((DurabilityContent) durSlot.content()).durabilityCost());

        // 3. In unpackToEnergy mode + 200% energy overclock + 3x parallel -> catalyst + 3000 FE
        ExecutionContext unpackCtx = new ExecutionContext()
                .set(ProjectionKeys.ruleOverrides, overrides)
                .set(ProjectionKeys.poweredToolMode, PoweredToolMode.unpackToEnergy)
                .set(ProjectionKeys.energyMultiplierPercent, 200L)
                .set(ProjectionKeys.parallelBatchCount, 3L);
        ProjectionResult unpackRes = pipeline.trace(unpackCtx, raw);
        var catSlot = unpackRes.projected().slot(SlotAddress.input(0));
        assertNotNull(catSlot);
        assertTrue(((InputContent) catSlot.content()).notConsumed());
        assertTrue(catSlot.tags().has(ProjectionKeys.Tags.catalyst));

        ProjectionSlot<InputContent> energySlot = unpackRes.projected().inputs().detect(
            s -> s.content() instanceof ValueContent<?> val && val.type() == CirrusTypes.Contents.energy
        );
        assertNotNull(energySlot);
        assertEquals(3_000L, energySlot.amount());
    }

    @Test
    void purelyPoweredToolWorksViaItemRuleOverride(MinecraftServer server) {
        ItemStack stick = new ItemStack(Items.STICK);
        ResourceLocation stickId = BuiltInRegistries.ITEM.getKey(Items.STICK);

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(stick))
                .input(InputContent.fromItemStack(new ItemStack(Items.COBBLESTONE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.GRAVEL)))
                .build();

        ProjectionOverrideSnapshot overrides = new ProjectionOverrideSnapshot(
            Map.of(stickId, ProjectionRuleOverride.poweredTool(400L, 12_000L)),
            Map.of(),
            Map.of()
        );
        ProjectionResult res = fullBuiltinPipeline().trace(
            new ExecutionContext().set(ProjectionKeys.ruleOverrides, overrides),
            raw
        );
        assertTrue(res.runnable());
        var slot0 = res.projected().slot(SlotAddress.input(0));
        assertNotNull(slot0);
        assertTrue(slot0.content() instanceof EnergyToolContent);
        EnergyToolContent energyTool = (EnergyToolContent) slot0.content();
        assertEquals(400L, energyTool.energyCost());
        assertEquals(12_000L, energyTool.maxCapacity());
        assertEquals(30L, energyTool.usesPerTool());
    }

    @Test
    void heuristicDiscoveryEmitsCandidatesAndRespectsAutoApplyAndDismiss(MinecraftServer server) {
        ProjectionPipeline pipeline = fullBuiltinPipeline();

        // 1. Paired water bucket + empty bucket output -> HIGH confidence fluidContainer candidate
        RecipeProjection bucketRecipe = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.WATER_BUCKET)))
                .input(InputContent.fromItemStack(new ItemStack(Items.WHITE_CONCRETE_POWDER)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.WHITE_CONCRETE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.BUCKET)))
                .build();

        // Default (autoApplyHighConfidenceHeuristics = false): non-intrusive, emits HIGH candidate
        ProjectionResult hintRes = pipeline.trace(new ExecutionContext(), bucketRecipe);
        List<HeuristicCandidate> bucketHints = hintRes.projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(bucketHints);
        assertTrue(
            bucketHints.stream().anyMatch(
                c -> c.kind() == HeuristicCandidate.Kind.fluidContainer
                        && c.confidence() == HeuristicCandidate.Confidence.high
                        && SlotAddress.input(0).equals(c.slotAddress())
            )
        );
        var rawBucketSlot = hintRes.projected().slot(SlotAddress.input(0));
        assertNotNull(rawBucketSlot);
        assertNull(hintRes.projected().inputs().detect(s -> s.content() instanceof FluidContainerContent));

        // With autoApplyHighConfidenceHeuristics = true: fluid container is automatically unpacked!
        ProjectionResult autoRes = pipeline.trace(
            new ExecutionContext().set(ProjectionKeys.autoApplyHighConfidenceHeuristics, true),
            bucketRecipe
        );
        var autoSlot0 = autoRes.projected().slot(SlotAddress.input(0));
        assertNotNull(autoSlot0);
        assertEquals(1000L, autoSlot0.amount());
        assertNotNull(autoRes.projected().inputs().detect(s -> s.content() instanceof FluidContainerContent));

        // 2. Damageable pickaxe not in outputs -> MEDIUM durabilityTool candidate; dismiss hides it
        RecipeProjection toolRecipe = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .input(InputContent.fromItemStack(new ItemStack(Items.STONE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.COBBLESTONE)))
                .build();
        ProjectionResult toolHintsRes = pipeline.trace(new ExecutionContext(), toolRecipe);
        List<HeuristicCandidate> toolHints = toolHintsRes.projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(toolHints);
        assertTrue(
            toolHints.stream().anyMatch(
                c -> c.kind() == HeuristicCandidate.Kind.durabilityTool
                        && c.confidence() == HeuristicCandidate.Confidence.medium
                        && SlotAddress.input(0).equals(c.slotAddress())
            )
        );

        String recipeKey = ProjectionProfileStore.recipeBindingKey(system.systemId(), dummy.id());
        ProjectionOverrideSnapshot dismissed = new ProjectionOverrideSnapshot(
            Map.of(),
            Map.of(),
            Map.of(recipeKey, Map.of(SlotAddress.input(0).key(), ProjectionRuleOverride.dismiss()))
        );
        ProjectionResult dismissedRes = pipeline.trace(
            new ExecutionContext().set(ProjectionKeys.ruleOverrides, dismissed),
            toolRecipe
        );
        List<HeuristicCandidate> afterDismiss = dismissedRes.projected().attribute(ProjectionKeys.heuristicCandidates);
        List<HeuristicCandidate> slot0AfterDismiss = afterDismiss == null
                ? List.of()
                : afterDismiss.stream().filter(c -> SlotAddress.input(0).equals(c.slotAddress())).toList();
        assertTrue(slot0AfterDismiss.isEmpty());

        // 3. Tool repair shape & component upgrade shape & probabilistic recipe
        RecipeProjection repairRecipe = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.IRON_PICKAXE)))
                .input(InputContent.fromItemStack(new ItemStack(Items.IRON_INGOT)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.IRON_PICKAXE)))
                .build();
        List<HeuristicCandidate> repairHints = pipeline.trace(new ExecutionContext(), repairRecipe)
                .projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(repairHints);
        assertTrue(repairHints.stream().anyMatch(c -> c.kind() == HeuristicCandidate.Kind.toolRepair));

        RecipeProjection upgradeRecipe = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .input(InputContent.fromItemStack(new ItemStack(Items.NETHERITE_INGOT)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.NETHERITE_PICKAXE)))
                .build();
        List<HeuristicCandidate> upgradeHints = pipeline.trace(new ExecutionContext(), upgradeRecipe)
                .projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(upgradeHints);
        assertTrue(upgradeHints.stream().anyMatch(c -> c.kind() == HeuristicCandidate.Kind.componentInheritance));

        RecipeProjection chanceRecipe = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.GRAVEL)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.FLINT), 1, 0.25f))
                .build();
        List<HeuristicCandidate> chanceHints = pipeline.trace(new ExecutionContext(), chanceRecipe)
                .projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(chanceHints);
        assertTrue(chanceHints.stream().anyMatch(c -> c.kind() == HeuristicCandidate.Kind.chanceNormalization));
    }

    @Test
    void overridePrecedenceSlotBeatsItemBeatsTagAndRecipeWideGuaranteed(MinecraftServer server) {
        ProjectionPipeline pipeline = fullBuiltinPipeline();
        ResourceLocation pickaxeId = BuiltInRegistries.ITEM.getKey(Items.DIAMOND_PICKAXE);
        ResourceLocation pickaxeTagId = ItemTags.PICKAXES.location();
        String recipeKey = ProjectionProfileStore.recipeBindingKey(system.systemId(), dummy.id());

        RecipeProjection raw = RecipeProjection.builder(system, dummy)
                .input(InputContent.fromItemStack(new ItemStack(Items.DIAMOND_PICKAXE)))
                .input(InputContent.fromItemStack(new ItemStack(Items.STONE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.COBBLESTONE)))
                .output(OutputContent.fromItemStack(new ItemStack(Items.FLINT), 1, 0.2f))
                .build();

        // Tag only -> -1 dur
        ProjectionOverrideSnapshot tagOnly = new ProjectionOverrideSnapshot(
            Map.of(),
            Map.of(pickaxeTagId, ProjectionRuleOverride.durabilityTool(1)),
            Map.of()
        );
        var tagSlot = pipeline.trace(new ExecutionContext().set(ProjectionKeys.ruleOverrides, tagOnly), raw)
                .projected().slot(SlotAddress.input(0));
        assertNotNull(tagSlot);
        assertEquals(1, ((DurabilityContent) tagSlot.content()).durabilityCost());

        // Tag + Item -> Item wins (-3 dur)
        ProjectionOverrideSnapshot tagAndItem = new ProjectionOverrideSnapshot(
            Map.of(pickaxeId, ProjectionRuleOverride.durabilityTool(3)),
            Map.of(pickaxeTagId, ProjectionRuleOverride.durabilityTool(1)),
            Map.of()
        );
        var itemSlot = pipeline.trace(new ExecutionContext().set(ProjectionKeys.ruleOverrides, tagAndItem), raw)
                .projected().slot(SlotAddress.input(0));
        assertNotNull(itemSlot);
        assertEquals(3, ((DurabilityContent) itemSlot.content()).durabilityCost());

        // Tag + Item + Recipe Slot + Recipe-wide guaranteedOutput -> Slot wins (-7 dur) and probabilistic output stripped
        ProjectionOverrideSnapshot allThree = new ProjectionOverrideSnapshot(
            Map.of(pickaxeId, ProjectionRuleOverride.durabilityTool(3)),
            Map.of(pickaxeTagId, ProjectionRuleOverride.durabilityTool(1)),
            Map.of(
                recipeKey,
                Map.of(
                    SlotAddress.input(0).key(), ProjectionRuleOverride.durabilityTool(7),
                    ProjectionOverrideSnapshot.recipeWideKey, ProjectionRuleOverride.guaranteedOutput()
                )
            )
        );
        ProjectionResult fullRes = pipeline.trace(
            new ExecutionContext().set(ProjectionKeys.ruleOverrides, allThree),
            raw
        );
        var slot0 = fullRes.projected().slot(SlotAddress.input(0));
        assertNotNull(slot0);
        assertEquals(7, ((DurabilityContent) slot0.content()).durabilityCost());
        assertEquals(1, fullRes.projected().outputs().size());
        assertNull(fullRes.projected().slot(SlotAddress.output(1)));
    }

    @Test
    void profileStorePersistsAndInjectsRuleOverrides(@TempDir Path tempDir) {
        Path file = tempDir.resolve("projection_profiles.json");
        ProjectionProfileStore store = new ProjectionProfileStore(file);
        AtomicInteger notifications = new AtomicInteger();
        store.addChangeListener(notifications::incrementAndGet);

        ResourceLocation hammerId = ResourceLocation.fromNamespaceAndPath("testmod", "electric_hammer");
        ResourceLocation tagId = ResourceLocation.fromNamespaceAndPath("c", "tools/wrenches");
        ResourceLocation recipeId = ResourceLocation.fromNamespaceAndPath("testmod", "plate_press");

        store.setItemOverride(hammerId, ProjectionRuleOverride.durabilityToEnergy(2, 500L));
        store.setTagOverride(tagId, ProjectionRuleOverride.catalyst());
        store.setRecipeSlotOverride(system.systemId(), recipeId, SlotAddress.input(0).key(), ProjectionRuleOverride.poweredTool(1_200L, 48_000L));
        store.setRecipeSlotOverride(system.systemId(), recipeId, ProjectionOverrideSnapshot.recipeWideKey, ProjectionRuleOverride.guaranteedOutput());

        assertEquals(4, notifications.get());
        assertTrue(store.version() >= 5L);

        // Reload fresh instance from disk and verify exact round-trip
        ProjectionProfileStore reloaded = new ProjectionProfileStore(file);
        ProjectionOverrideSnapshot snapshot = reloaded.overrideSnapshot();
        assertEquals(ProjectionRuleOverride.durabilityToEnergy(2, 500L), snapshot.findItem(hammerId));
        assertEquals(ProjectionRuleOverride.catalyst(), snapshot.findTag(tagId));
        assertEquals(
            ProjectionRuleOverride.poweredTool(1_200L, 48_000L),
            snapshot.findRecipeSlot(system.systemId(), recipeId, SlotAddress.input(0).key())
        );
        assertEquals(
            ProjectionRuleOverride.guaranteedOutput(),
            snapshot.findRecipeWide(system.systemId(), recipeId)
        );

        // CompiledContexts snapshot injects ProjectionKeys.ruleOverrides into active context
        ProjectionProfileStore.CompiledContexts compiled = reloaded.snapshotContexts(
            List.of(ProjectionPlugin.builtin),
            BuiltinProjectionOptions.all()
        );
        ProjectionOverrideSnapshot injected = compiled.activeContext().get(ProjectionKeys.ruleOverrides);
        assertEquals(snapshot, injected);
    }

    private record DummyRecipe(String name) {
        ResourceLocation id() {
            return ResourceLocation.fromNamespaceAndPath("test", name);
        }
    }

    private static final class DummySystem extends BasicRecipeSystem<DummyRecipe> {
        DummySystem() {
            super(Namespace.of("test", "heuristic_dummy"));
        }

        @Override
        public Class<?> basicType() {
            return DummyRecipe.class;
        }

        @Override
        public ResourceLocation getId(DummyRecipe recipe) {
            return recipe.id();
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
