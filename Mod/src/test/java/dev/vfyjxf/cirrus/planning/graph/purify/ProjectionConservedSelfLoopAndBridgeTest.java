package dev.vfyjxf.cirrus.planning.graph.purify;

import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionOverrideSnapshot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionRuleOverride;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.bridge.CirrusCatalogAdapter;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.planning.world.PlanningCodecs;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionEffects;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectionConservedSelfLoopAndBridgeTest {

    private static final ResourceLocation potId = ResourceLocation.fromNamespaceAndPath("pamhc2foodcore", "potitem");
    private static final ResourceLocation tomatoId = ResourceLocation.fromNamespaceAndPath("pamhc2crops", "tomatoitem");
    private static final ResourceLocation soupId = ResourceLocation.fromNamespaceAndPath("pamhc2foodextended", "tomatosoupitem");
    private static final ResourceLocation obsidianId = ResourceLocation.fromNamespaceAndPath("minecraft", "obsidian");
    private static final ResourceLocation dustId = ResourceLocation.fromNamespaceAndPath("create", "powdered_obsidian");
    private static final ResourceLocation darkTankId = ResourceLocation.fromNamespaceAndPath("evilcraft", "dark_tank");
    private static final ResourceLocation waterId = ResourceLocation.fromNamespaceAndPath("minecraft", "water");
    private static final ResourceLocation lavaId = ResourceLocation.fromNamespaceAndPath("minecraft", "lava");
    private static final ResourceLocation cobbleId = ResourceLocation.fromNamespaceAndPath("minecraft", "cobblestone");

    private static final Namespace craftingSystemId = Namespace.ofMc("crafting");
    private static final Namespace jeiDrainingSystemId = Namespace.of("jei", "category/create/draining");

    private record SyntheticRecipe(
        ResourceLocation id,
        List<InputContent> inputs,
        List<OutputContent> outputs,
        boolean routingViewFastPath
    ) {}

    private static final class SyntheticSystem implements RecipeSystem<SyntheticRecipe> {
        private final Namespace id;

        SyntheticSystem(Namespace id) {
            this.id = id;
        }

        @Override
        public Namespace systemId() {
            return id;
        }

        @Override
        public Class<?> basicType() {
            return SyntheticRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(SyntheticRecipe recipe) {
            return recipe.id();
        }

        @Override
        public @Nullable SyntheticRecipe findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable SyntheticRecipe findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public int hash(SyntheticRecipe recipe) {
            return recipe.hashCode();
        }

        @Override
        public boolean sameRecipe(SyntheticRecipe r1, SyntheticRecipe r2) {
            return r1.equals(r2);
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, SyntheticRecipe recipe) {
            return ResolveResult.resolved(RecipeProjection.create(this, recipe, recipe.inputs(), recipe.outputs()));
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, SyntheticRecipe recipe) {
            return recipe.routingViewFastPath() ? new RoutingRecipeView(recipe.inputs(), recipe.outputs()) : null;
        }

        @Override
        public RichIterable<SyntheticRecipe> allRecipes() {
            return Lists.immutable.empty();
        }
    }

    @Test
    void offlineTypedContentPreservesLocationComponentsWildcardAndCodecRoundTrip() {
        StackKey bare = OfflineContentTypes.item(darkTankId);
        StackKey filledA = OfflineContentTypes.itemWithComponents(darkTankId, "{\"fluid\":\"minecraft:water\"}");
        StackKey filledB = OfflineContentTypes.itemWithComponents(darkTankId, "{\"fluid\":\"minecraft:lava\"}");

        assertEquals(darkTankId, bare.location());
        assertEquals(darkTankId, filledA.location());
        assertFalse(bare.hasExtraComponents());
        assertTrue(filledA.hasExtraComponents());
        assertNotEquals(bare, filledA);
        assertNotEquals(filledA, filledB);
        assertEquals(bare, filledA.toIdentity());
        assertTrue(bare.sameIdentity(filledA));
        assertTrue(filledA.sameIdentity(filledB));
        assertTrue(bare.sameKind(filledA));
        assertTrue(filledA.sameKind(filledB));

        ContentStack<?, ?> sBare = bare.toStack(1L);
        ContentStack<?, ?> sFilledA = filledA.toStack(1L);
        ContentStack<?, ?> sFilledB = filledB.toStack(1L);
        assertFalse(sFilledA.matches(sBare, MatchStrategy.identityAndComponent));
        assertFalse(sFilledA.matches(sFilledB, MatchStrategy.identityAndComponent));
        assertTrue(sFilledA.matches(sBare, MatchStrategy.identity));

        var encoded = PlanningCodecs.resourceKeyCodec.encodeStart(JsonOps.INSTANCE, filledA).getOrThrow();
        var decoded = PlanningCodecs.resourceKeyCodec.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(filledA, decoded);
        assertTrue(decoded.hasExtraComponents());
        assertEquals(darkTankId, decoded.location());
    }

    @Test
    void conservedSelfLoopEffectFoldsCatalystRecordsDiffAndHonorsToggleAndOverrides() {
        SyntheticSystem sys = new SyntheticSystem(craftingSystemId);
        ResourceLocation recId = ResourceLocation.fromNamespaceAndPath("test", "tomato_soup");
        SyntheticRecipe recipe = new SyntheticRecipe(
            recId,
            List.of(
                OfflineContentTypes.inputStack(potId, 1L),
                OfflineContentTypes.inputStack(tomatoId, 1L)
            ),
            List.of(
                OfflineContentTypes.outputStack(soupId, 1L),
                OfflineContentTypes.outputStack(potId, 1L)
            ),
            true
        );

        ProjectionPipeline pipeline = ProjectionPipeline.of(
            BuiltinProjectionEffects.userRuleOverrides,
            BuiltinProjectionEffects.conservedSelfLoopToCatalyst,
            BuiltinProjectionEffects.nonConsumedCatalyst
        );
        RecipeProjection initial = RecipeProjection.create(sys, recipe, recipe.inputs(), recipe.outputs());

        // 1. Default context (autoFoldConservedSelfLoops == true) folds pot -> non-consumed catalyst and drops pot output.
        ProjectionResult traced = pipeline.trace(new ExecutionContext(), initial);
        assertTrue(traced.runnable());
        assertEquals(2, traced.projected().inputSlots().size());
        assertEquals(1, traced.projected().outputSlots().size());
        var potSlot = traced.projected().inputSlots().get(0);
        assertTrue(potSlot.content().notConsumed());
        assertTrue(potSlot.tags().has(ProjectionKeys.Tags.catalyst));
        assertTrue(potSlot.tags().has(ProjectionKeys.Tags.conservedSelfLoop));
        assertTrue(traced.diff().hasChanges());

        // 2. Toggle off preserves raw inputs and outputs.
        ExecutionContext disabledCtx = new ExecutionContext().set(ProjectionKeys.autoFoldConservedSelfLoops, false);
        ProjectionResult disabledRes = pipeline.evaluate(disabledCtx, initial);
        assertEquals(2, disabledRes.projected().outputSlots().size());
        assertTrue(disabledRes.projected().inputSlots().get(0).content().consumed());

        // 3. User dismiss override on the pot item prevents folding.
        ProjectionOverrideSnapshot overrides = new ProjectionOverrideSnapshot(
            Map.of(potId, new ProjectionRuleOverride(ProjectionRuleOverride.Action.dismiss, 0L, 0L)),
            Map.of(),
            Map.of()
        );
        ExecutionContext dismissedCtx = new ExecutionContext().set(ProjectionKeys.ruleOverrides, overrides);
        ProjectionResult dismissedRes = pipeline.evaluate(dismissedCtx, initial);
        assertEquals(2, dismissedRes.projected().outputSlots().size());
        assertTrue(dismissedRes.projected().inputSlots().get(0).content().consumed());
    }

    @Test
    void conservedSelfLoopGuardsBlockProbabilisticIdentityAndZeroInputDraining() {
        ProjectionPipeline pipeline = ProjectionPipeline.of(BuiltinProjectionEffects.conservedSelfLoopToCatalyst);
        ExecutionContext ctx = new ExecutionContext();

        // 1. Probabilistic self-return (1 obsidian -> 1 dust + 75% obsidian) must NOT fold.
        SyntheticSystem crushSys = new SyntheticSystem(Namespace.of("create", "crushing"));
        SyntheticRecipe obsCrush = new SyntheticRecipe(
            ResourceLocation.fromNamespaceAndPath("create", "crushing/obsidian"),
            List.of(OfflineContentTypes.inputStack(obsidianId, 1L)),
            List.of(
                OfflineContentTypes.outputStack(dustId, 1L),
                OfflineContentTypes.outputStack(OfflineContentTypes.item(obsidianId), 1L, 0.75f)
            ),
            false
        );
        ProjectionResult obsRes = pipeline.evaluate(ctx, RecipeProjection.create(crushSys, obsCrush, obsCrush.inputs(), obsCrush.outputs()));
        assertEquals(2, obsRes.projected().outputSlots().size());
        assertTrue(obsRes.projected().inputSlots().get(0).content().consumed());

        // 2. JEI draining component-bearing tank (1 dark_tank[water] -> 1 dark_tank[water] + 1000 water) must NOT fold into 0-input!
        SyntheticSystem jeiDrain = new SyntheticSystem(jeiDrainingSystemId);
        StackKey filledTank = OfflineContentTypes.itemWithComponents(darkTankId, "{\"fluid\":\"minecraft:water\"}");
        SyntheticRecipe drainRec = new SyntheticRecipe(
            ResourceLocation.fromNamespaceAndPath("create", "draining/dark_tank"),
            List.of(OfflineContentTypes.inputStack(filledTank, 1L)),
            List.of(
                OfflineContentTypes.outputStack(filledTank, 1L, RecipeContent.MAX_CHANCE),
                OfflineContentTypes.outputStack(OfflineContentTypes.fluid(waterId), 1000L, RecipeContent.MAX_CHANCE)
            ),
            true
        );
        ProjectionResult drainRes = pipeline.evaluate(ctx, RecipeProjection.create(jeiDrain, drainRec, drainRec.inputs(), drainRec.outputs()));
        assertEquals(2, drainRes.projected().outputSlots().size());
        assertTrue(drainRes.projected().inputSlots().get(0).content().consumed());

        // 3. Multi-fluid bare non-JEI generator (water + lava -> water + lava + cobble) DOES fold safely.
        SyntheticSystem genSys = new SyntheticSystem(Namespace.of("test", "cobble_gen"));
        SyntheticRecipe cobbleGen = new SyntheticRecipe(
            ResourceLocation.fromNamespaceAndPath("test", "cobble_gen"),
            List.of(
                OfflineContentTypes.inputStack(OfflineContentTypes.fluid(waterId), 1000L),
                OfflineContentTypes.inputStack(OfflineContentTypes.fluid(lavaId), 1000L)
            ),
            List.of(
                OfflineContentTypes.outputStack(OfflineContentTypes.fluid(waterId), 1000L, 1.0f),
                OfflineContentTypes.outputStack(OfflineContentTypes.fluid(lavaId), 1000L, 1.0f),
                OfflineContentTypes.outputStack(cobbleId, 1L)
            ),
            true
        );
        ProjectionResult genRes = pipeline.evaluate(ctx, RecipeProjection.create(genSys, cobbleGen, cobbleGen.inputs(), cobbleGen.outputs()));
        assertEquals(1, genRes.projected().outputSlots().size());
        assertTrue(genRes.projected().inputSlots().get(0).content().notConsumed());
        assertTrue(genRes.projected().inputSlots().get(1).content().notConsumed());
    }

    @Test
    void routingRecipeViewRunsProjectionPipelineAndContentBridgePreservesChanceAndCatalysts() {
        SyntheticSystem sys = new SyntheticSystem(craftingSystemId);
        SyntheticRecipe fastPathRecipe = new SyntheticRecipe(
            ResourceLocation.fromNamespaceAndPath("test", "fast_path_soup"),
            List.of(
                OfflineContentTypes.inputStack(potId, 1L),
                OfflineContentTypes.inputStack(tomatoId, 1L)
            ),
            List.of(
                OfflineContentTypes.outputStack(soupId, 1L),
                OfflineContentTypes.outputStack(potId, 1L)
            ),
            true
        );
        RecipeEntry<SyntheticRecipe> entry = RecipeEntry.of(sys, fastPathRecipe);
        ProjectionPipeline pipeline = ProjectionPipeline.of(
            BuiltinProjectionEffects.conservedSelfLoopToCatalyst,
            BuiltinProjectionEffects.nonConsumedCatalyst
        );

        Optional<CirrusCatalogAdapter.RecipeContentSource> srcOpt = CirrusCatalogAdapter.contentSource(
            entry,
            pipeline,
            new ExecutionContext()
        );
        assertTrue(srcOpt.isPresent());
        CirrusCatalogAdapter.RecipeContentSource src = srcOpt.get();
        assertEquals(2, src.inputs().size());
        assertEquals(1, src.outputs().size());
        assertTrue(src.inputs().get(0).notConsumed());

        // Bridge maps non-consumed catalyst directly (amount == 0, NO fake catalystReturnOutput).
        CirrusContentBridge.InputMapping catMapping = CirrusContentBridge.mapInput(src.inputs().get(0), 0);
        assertNull(catMapping.dropReason());
        assertNull(catMapping.catalystReturnOutput());
        assertTrue(catMapping.slot() != null && catMapping.slot().catalyst());

        // Bridge preserves probabilistic output chance in RawOutputSlot instead of dropping.
        OutputContent probOut = OfflineContentTypes.outputStack(OfflineContentTypes.item(obsidianId), 1L, 0.75f);
        CirrusContentBridge.OutputMapping outMapping = CirrusContentBridge.mapOutput(probOut);
        assertNull(outMapping.dropReason());
        RawOutputSlot slot = Objects.requireNonNull(outMapping.slot());
        assertEquals(0.75f, slot.chance(), 1e-6f);
        assertFalse(slot.isDeterministic());
    }
}
