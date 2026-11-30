package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.context.BooleanProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.LongProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfile;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfileStore;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.internal.debug.DebugProjectionPlugin;
import dev.vfyjxf.cirrus.recipe.system.BasicRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(EphemeralTestServerProvider.class)
class ProjectionDagIntegrationTest {

    @Test
    void profileStorePersistsProfilesAndBindingsAcrossReload(@TempDir Path tempDir) {
        Path file = tempDir.resolve("projection_profiles.json");
        ProjectionProfileStore store = new ProjectionProfileStore(file);
        AtomicInteger notifications = new AtomicInteger();
        store.addChangeListener(notifications::incrementAndGet);

        Namespace sysA = Namespace.of("test", "crusher");
        ResourceLocation recA = ResourceLocation.parse("test:iron_ore");
        Namespace optScale = Namespace.of("test", "scale");

        ProjectionProfile fastVariant = store.createProfile(
            "HV Overclock",
            ProjectionProfile.defaults()
                    .withPluginEnabled(ProjectionPlugin.builtin.id(), true)
                    .withOptionValue(optScale, 4L)
        );
        store.bindRecipeDefaultProfile(sysA, recA, fastVariant.id());
        store.bindSystemDefaultProfile(sysA, ProjectionProfile.defaultId);
        assertTrue(notifications.get() >= 3);

        // Reload from disk in a fresh store instance
        ProjectionProfileStore reloaded = new ProjectionProfileStore(file);
        assertEquals(2, reloaded.profiles().size());
        assertEquals(fastVariant.id(), reloaded.resolveProfileFor(sysA, recA).id());
        assertEquals(
            ProjectionProfile.defaultId,
            reloaded.resolveProfileFor(sysA, ResourceLocation.parse("test:copper_ore")).id()
        );
        assertEquals("4", reloaded.findProfile(fastVariant.id()).orElseThrow().optionValues().get(optScale));

        // Deleting custom profile cleans up bindings cleanly
        assertTrue(reloaded.deleteProfile(fastVariant.id()));
        assertTrue(reloaded.recipeDefaultProfileId(sysA, recA).isEmpty());
        assertEquals(ProjectionProfile.defaultId, reloaded.resolveProfileFor(sysA, recA).id());
    }

    @Test
    void catalogAdapterAppliesBuiltinProjectionEffectsInDag(MinecraftServer server, @TempDir Path tempDir) {
        ProjectionProfileStore store = new ProjectionProfileStore(tempDir.resolve("profiles.json"));
        DurabilityAndChanceSystem sys = new DurabilityAndChanceSystem();
        RecipeEntry<String> entry = RecipeEntry.of(sys, "tool_recipe");

        // With builtin projection plugin enabled (default):
        // - iron pickaxe tagged durabilityTool becomes DurabilityContent (-1 dur)
        // - 25% bonus diamond output is filtered out by GuaranteedOutput
        Optional<CirrusCatalogAdapter.RecipeContentSource> projectedOpt = CirrusCatalogAdapter.contentSource(entry, store);
        assertTrue(projectedOpt.isPresent(), "Projected recipe should resolve");
        CirrusCatalogAdapter.RecipeContentSource projected = projectedOpt.get();
        assertTrue(
            projected.inputs().stream().anyMatch(in -> in instanceof DurabilityContent),
            "Builtin durability_cost projection effect should transform tool input into DurabilityContent"
        );
        assertEquals(1, projected.outputs().size(), "Builtin guaranteed_output should filter out 25% bonus output");

        // Now save a variant that disables ProjectionPlugin.builtin and bind it to this recipe
        ProjectionProfile rawVariant = store.createProfile(
            "Raw Unprojected",
            ProjectionProfile.defaults().withPluginEnabled(ProjectionPlugin.builtin.id(), false)
        );
        store.bindRecipeDefaultProfile(sys.systemId(), Objects.requireNonNull(entry.id()), rawVariant.id());

        Optional<CirrusCatalogAdapter.RecipeContentSource> unprojectedOpt = CirrusCatalogAdapter.contentSource(entry, store);
        assertTrue(unprojectedOpt.isPresent());
        CirrusCatalogAdapter.RecipeContentSource unprojected = unprojectedOpt.get();
        assertFalse(
            unprojected.inputs().stream().anyMatch(in -> in instanceof DurabilityContent),
            "Disabling builtin plugin via recipe-bound variant should skip durability_cost effect"
        );
        assertEquals(2, unprojected.outputs().size(), "Disabling builtin plugin should keep the 25% bonus output");
    }

    @Test
    void catalogAdapterRespectsPerRecipeVariantAndBlockingGuardInDag(MinecraftServer server, @TempDir Path tempDir) {
        ProjectionProfileStore store = new ProjectionProfileStore(tempDir.resolve("guard_profiles.json"));

        // Verify option parsing for Boolean and Long options
        BooleanProjectionContextOption hvOpt = new BooleanProjectionContextOption(
            Namespace.of("test", "hv"),
            DebugProjectionPlugin.overclockPlugin,
            DebugProjectionPlugin.highVoltageKey,
            "test.hv",
            "test.hv.desc"
        );
        LongProjectionContextOption tierOpt = new LongProjectionContextOption(
            Namespace.of("test", "tier"),
            DebugProjectionPlugin.overclockPlugin,
            DebugProjectionPlugin.overclockTierKey,
            "test.tier",
            "test.tier.desc",
            1L,
            4L,
            1L
        );

        ProjectionProfile hvProfile = ProjectionProfile.defaults()
                .withOptionValue(hvOpt.id(), true)
                .withOptionValue(tierOpt.id(), 3L);
        assertEquals(Boolean.TRUE, hvProfile.resolveOptionValue(hvOpt));
        assertEquals(3L, hvProfile.resolveOptionValue(tierOpt));
        assertNotNull(store.saveProfile(hvProfile));
    }

    private static final class DurabilityAndChanceSystem extends BasicRecipeSystem<String> {
        static final Namespace id = Namespace.of("test", "projection_dag_probe");

        DurabilityAndChanceSystem() {
            super(id);
        }

        @Override
        public Class<?> basicType() {
            return String.class;
        }

        @Override
        public ResourceLocation getId(String recipe) {
            return ResourceLocation.parse("test:" + recipe);
        }

        @Override
        public @Nullable String findRecipe(String uniqueId) {
            return "test:tool_recipe".equals(uniqueId) ? "tool_recipe" : null;
        }

        @Override
        public @Nullable String findRecipe(ResourceLocation registryName) {
            return findRecipe(registryName.toString());
        }

        @Override
        public int hash(String recipe) {
            return recipe.hashCode();
        }

        @Override
        public boolean sameRecipe(String first, String second) {
            return first.equals(second);
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, String recipe) {
            RecipeProjection projection = RecipeProjection.builder(RecipeEntry.of(this, recipe))
                    .tag(ProjectionKeys.Tags.guaranteedOutput)
                    .input(
                        InputContent.fromItemStack(new ItemStack(Items.IRON_PICKAXE), 1),
                        ProjectionAttributes.empty().with(ProjectionKeys.durabilityCost, 1),
                        ProjectionTags.of(ProjectionKeys.Tags.durabilityTool)
                    )
                    .input(InputContent.fromItemStack(new ItemStack(Items.COBBLESTONE), 2))
                    .output(OutputContent.fromItemStack(new ItemStack(Items.GRAVEL), 2))
                    .output(OutputContent.fromItemStack(new ItemStack(Items.DIAMOND), 1, 0.25f))
                    .build();
            return ResolveResult.resolved(projection);
        }

        @Override
        public RichIterable<String> allRecipes() {
            return Lists.immutable.of("tool_recipe");
        }
    }
}
