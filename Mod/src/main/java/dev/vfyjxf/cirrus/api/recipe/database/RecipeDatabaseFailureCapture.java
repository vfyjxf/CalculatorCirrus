package dev.vfyjxf.cirrus.api.recipe.database;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;
import java.util.function.Supplier;

public final class RecipeDatabaseFailureCapture {
    private static final ThreadLocal<Context> current = new ThreadLocal<>();

    private RecipeDatabaseFailureCapture() {}

    public static <T> T capture(
        String database,
        Consumer<RecipeDatabaseFailureRegistry.Failure> failures,
        Supplier<T> action
    ) {
        return capture(database, null, "", failures, action);
    }

    public static <T> T capture(
        String database,
        @Nullable DatabaseRecipeRef ref,
        String recipeClass,
        Consumer<RecipeDatabaseFailureRegistry.Failure> failures,
        Supplier<T> action
    ) {
        Context previous = current.get();
        current.set(new Context(database, ref, recipeClass, failures));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                current.remove();
            } else {
                current.set(previous);
            }
        }
    }

    /**
     * Package-private reusable chunk scope for {@link RecipeDatabaseIndex} so worker threads
     * bind the ThreadLocal once per chunk instead of allocating Context/Supplier/Consumer
     * objects and calling ThreadLocal.remove() for every recipe.
     */
    static ChunkScope openChunk(Consumer<RecipeDatabaseFailureRegistry.Failure> failures) {
        Context previous = current.get();
        Context mutable = new Context("", null, "", failures);
        current.set(mutable);
        return new ChunkScope(previous, mutable);
    }

    static final class ChunkScope implements AutoCloseable {
        private final @Nullable Context previous;
        private final Context mutable;

        private ChunkScope(@Nullable Context previous, Context mutable) {
            this.previous = previous;
            this.mutable = mutable;
        }

        void bind(String database, @Nullable DatabaseRecipeRef ref, @Nullable Object recipe) {
            mutable.database = database == null ? "" : database;
            mutable.ref = ref;
            mutable.recipe = recipe;
            mutable.recipeClass = null;
        }

        @Override
        public void close() {
            if (previous == null) {
                current.remove();
            } else {
                current.set(previous);
            }
        }
    }

    public static <R> void record(RecipeSystem<R> system, R recipe, Throwable throwable) {
        Context context = current.get();
        if (context == null || context.failures == null || system == null || recipe == null || throwable == null) {
            return;
        }
        ResourceLocation id;
        try {
            id = system.getId(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            record(throwable);
            return;
        }
        if (id == null) {
            record(throwable);
            return;
        }
        context.failures.accept(
            RecipeDatabaseFailureRegistry.Failure.from(
                new DatabaseRecipeRef(system.systemId(), id),
                context.database,
                recipeClassName(recipe),
                throwable
            )
        );
    }

    public static void record(Throwable throwable) {
        Context context = current.get();
        if (context == null || context.failures == null || context.ref == null || throwable == null) {
            return;
        }
        context.failures.accept(
            RecipeDatabaseFailureRegistry.Failure
                    .from(context.ref, context.database, context.resolvedRecipeClass(), throwable)
        );
    }

    private static final class Context {
        private String database;
        private @Nullable DatabaseRecipeRef ref;
        private @Nullable String recipeClass;
        private @Nullable Object recipe;
        private final Consumer<RecipeDatabaseFailureRegistry.Failure> failures;

        private Context(
            @Nullable String database,
            @Nullable DatabaseRecipeRef ref,
            @Nullable String recipeClass,
            Consumer<RecipeDatabaseFailureRegistry.Failure> failures
        ) {
            this.database = database == null ? "" : database;
            this.ref = ref;
            this.recipeClass = recipeClass == null ? "" : recipeClass;
            this.failures = failures;
        }

        private String resolvedRecipeClass() {
            String cached = recipeClass;
            if (cached != null) {
                return cached;
            }
            String computed = recipeClassName(recipe);
            recipeClass = computed;
            return computed;
        }
    }

    private static String recipeClassName(@Nullable Object recipe) {
        if (recipe instanceof RecipeHolder<?> holder) {
            return "RecipeHolder(" + holder.value().getClass().getName() + ")";
        }
        return recipe == null ? "" : recipe.getClass().getName();
    }
}
