package dev.vfyjxf.cirrus.performance;

import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.internal.performance.CalculatorSyntheticScenario;
import dev.vfyjxf.cirrus.planning.bridge.CirrusCatalogAdapter;
import dev.vfyjxf.cirrus.recipe.InternalIngredientCache;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.RecipeApiRegistryBuilder;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Benchmarks:
 * 1. Direct {@link InputContent#fromItemIngredient(Ingredient)} vs internal call-site
 *    {@link InternalIngredientCache#fromItemIngredient(Ingredient)} over repeated ingredients.
 * 2. Context-free {@link RecipeApi#resolve} (cached) vs contextual {@link RecipeApi#resolve} (uncached).
 * 3. Multi-threaded {@link CirrusCatalogAdapter#capture} across multiple systems.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 1, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 2, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@SuppressWarnings("PMD.PublicNonFinalInstanceField")
public class RecipeResolutionAndCatalogBenchmark {

    @State(Scope.Benchmark)
    public static class Workload {
        @Param({"2048"})
        public int recipeCount;

        private Ingredient[] mixedIngredients;
        private List<BenchRecipe> recipes;
        private BenchRecipeSystem primarySystem;
        private @Nullable RecipeApiImpl previousApi;
        private ResolveContext nonEmptyContext;
        private CirrusCatalogAdapter adapter;
        private CirrusCatalogAdapter.SystemCapturePlan capturePlan;

        @Setup(Level.Trial)
        public void setup() {
            McBenchmarkBootstrap.ensureContentApi();
            List<Item> items = new ArrayList<>();
            BuiltInRegistries.ITEM.forEach(item -> {
                if (item != Items.AIR) {
                    items.add(item);
                }
            });

            int singlePoolSize = 128;
            int multiPoolSize = 128;
            int tagPoolSize = 32;
            Ingredient[] singles = new Ingredient[singlePoolSize];
            Ingredient[] multis = new Ingredient[multiPoolSize];
            Ingredient[] tags = new Ingredient[tagPoolSize];
            for (int i = 0; i < singlePoolSize; i++) {
                singles[i] = Ingredient.of(items.get((i * 5) % items.size()));
            }
            for (int i = 0; i < multiPoolSize; i++) {
                multis[i] = Ingredient.of(
                    items.get((i * 3) % items.size()),
                    items.get((i * 3 + 1) % items.size()),
                    items.get((i * 3 + 2) % items.size())
                );
            }
            for (int i = 0; i < tagPoolSize; i++) {
                tags[i] = Ingredient.of(
                    TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:bench_tag_" + i))
                );
            }

            List<Ingredient> flatIngredients = new ArrayList<>(recipeCount * 4);
            recipes = new ArrayList<>(recipeCount);
            for (int i = 0; i < recipeCount; i++) {
                Ingredient a = singles[i % singlePoolSize];
                Ingredient b = multis[i % multiPoolSize];
                Ingredient c = tags[i % tagPoolSize];
                // Distinct Ingredient instance for same plain Item (tests structural cache reuse)
                Ingredient d = Ingredient.of(items.get((i % 64) * 2 % items.size()));
                List<Ingredient> ings = (i & 1) == 0 ? List.of(a, b, c, d) : List.of(a, b, d);
                flatIngredients.addAll(ings);
                Item outputItem = items.get((i * 7 + 11) % items.size());
                recipes.add(
                    new BenchRecipe(
                        ResourceLocation.fromNamespaceAndPath("bench", "recipe_" + i),
                        ings,
                        new ItemStack(outputItem, 1 + (i % 4))
                    )
                );
            }
            mixedIngredients = flatIngredients.toArray(new Ingredient[0]);

            primarySystem = new BenchRecipeSystem(Namespace.of("bench", "primary"), recipes);
            RecipeApi current = RecipeApiImpl.instance();
            previousApi = current instanceof RecipeApiImpl impl ? impl : null;
            RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
            builder.registerSystem(primarySystem);
            RecipeApiImpl.attach(new RecipeApiImpl(builder));

            nonEmptyContext = ResolveContext.empty().with(Namespace.of("bench", "flag"), Boolean.TRUE);

            adapter = new CirrusCatalogAdapter();
            int systems = 4;
            int slice = recipeCount / systems;
            List<CirrusCatalogAdapter.SystemSnapshot> snapshots = new ArrayList<>(systems);
            for (int s = 0; s < systems; s++) {
                int from = s * slice;
                int to = (s == systems - 1) ? recipeCount : from + slice;
                BenchRecipeSystem sys = new BenchRecipeSystem(
                    Namespace.of("bench", "capture_" + s),
                    recipes.subList(from, to)
                );
                snapshots.add(new CirrusCatalogAdapter.SystemSnapshot(sys, List.of(), Set.of()));
            }
            capturePlan = new CirrusCatalogAdapter.SystemCapturePlan(RecipeApiImpl.attachEpoch(), List.copyOf(snapshots));
        }

        @TearDown(Level.Trial)
        public void tearDown() {
            CalculatorSyntheticScenario.restoreRecipeApi(previousApi);
        }
    }

    private record BenchRecipe(ResourceLocation id, List<Ingredient> ingredients, ItemStack output) {}

    private static final class BenchRecipeSystem implements RecipeSystem<BenchRecipe> {
        private final Namespace id;
        private final RichIterable<BenchRecipe> all;

        private BenchRecipeSystem(Namespace id, List<BenchRecipe> recipes) {
            this.id = id;
            this.all = Lists.immutable.withAll(recipes);
        }

        @Override
        public Namespace systemId() {
            return id;
        }

        @Override
        public Class<?> basicType() {
            return BenchRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(BenchRecipe recipe) {
            return recipe.id();
        }

        @Override
        public @Nullable BenchRecipe findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable BenchRecipe findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public int hash(BenchRecipe recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(BenchRecipe left, BenchRecipe right) {
            return Objects.equals(left.id(), right.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, BenchRecipe recipe) {
            List<InputContent> inputs = new ArrayList<>(recipe.ingredients().size());
            for (Ingredient ingredient : recipe.ingredients()) {
                InputContent content = InternalIngredientCache.fromItemIngredient(ingredient);
                if (!content.isEmpty()) {
                    inputs.add(content);
                }
            }
            OutputContent output = OutputContent.fromItemStack(recipe.output());
            return ResolveResult.resolved(RecipeProjection.create(RecipeEntry.of(this, recipe), inputs, List.of(output)));
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, BenchRecipe recipe) {
            return null;
        }

        @Override
        public RichIterable<BenchRecipe> allRecipes() {
            return all;
        }
    }

    @Benchmark
    public void ingredientExpansionUncachedApi(Workload state, Blackhole hole) {
        for (Ingredient ingredient : state.mixedIngredients) {
            hole.consume(InputContent.fromItemIngredient(ingredient));
        }
    }

    @Benchmark
    public void ingredientExpansionCachedCallSite(Workload state, Blackhole hole) {
        for (Ingredient ingredient : state.mixedIngredients) {
            hole.consume(InternalIngredientCache.fromItemIngredient(ingredient));
        }
    }

    @Benchmark
    public void resolveRecipesUncachedContextual(Workload state, Blackhole hole) {
        RecipeApi api = RecipeApi.instance();
        for (BenchRecipe recipe : state.recipes) {
            hole.consume(api.resolve(state.nonEmptyContext, state.primarySystem, recipe));
        }
    }

    @Benchmark
    public void resolveRecipesCachedContextFree(Workload state, Blackhole hole) {
        RecipeApi api = RecipeApi.instance();
        for (BenchRecipe recipe : state.recipes) {
            hole.consume(api.resolve(ResolveContext.empty(), state.primarySystem, recipe));
        }
    }

    @Benchmark
    public void catalogAdapterCaptureParallel(Workload state, Blackhole hole) {
        hole.consume(state.adapter.capture(state.capturePlan, 1L, () -> false));
    }
}
