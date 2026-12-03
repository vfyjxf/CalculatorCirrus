package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeClaim;
import dev.vfyjxf.cirrus.api.recipe.system.VanillaRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.impl.collection.mutable.CollectionAdapter;
import org.jetbrains.annotations.Unmodifiable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

public abstract class BasicVanillaSystem<T extends Recipe<?>> implements VanillaRecipeSystem<T> {

    private final Namespace systemId;
    private final Supplier<? extends RecipeType<T>> recipeTypeSupplier;
    private final @Nullable Predicate<RecipeHolder<T>> recipeFilter;
    private volatile @Nullable RecipeType<T> cachedRecipeType;

    protected BasicVanillaSystem(Namespace systemId, RecipeType<T> recipeType) {
        this(systemId, () -> Checks.checkNotNull(recipeType, "recipeType"), null);
        this.cachedRecipeType = Checks.checkNotNull(recipeType, "recipeType");
    }

    protected BasicVanillaSystem(Namespace systemId, Supplier<? extends RecipeType<T>> recipeTypeSupplier) {
        this(systemId, recipeTypeSupplier, null);
    }

    protected BasicVanillaSystem(
        Namespace systemId,
        RecipeType<T> recipeType,
        @Nullable Predicate<RecipeHolder<T>> recipeFilter
    ) {
        this(systemId, () -> Checks.checkNotNull(recipeType, "recipeType"), recipeFilter);
        this.cachedRecipeType = Checks.checkNotNull(recipeType, "recipeType");
    }

    protected BasicVanillaSystem(
        Namespace systemId,
        Supplier<? extends RecipeType<T>> recipeTypeSupplier,
        @Nullable Predicate<RecipeHolder<T>> recipeFilter
    ) {
        this.systemId = Checks.checkNotNull(systemId, "systemId");
        this.recipeTypeSupplier = Checks.checkNotNull(recipeTypeSupplier, "recipeTypeSupplier");
        this.recipeFilter = recipeFilter;
    }

    @Override
    public Namespace systemId() {
        return systemId;
    }

    @Override
    public RecipeType<T> recipeType() {
        RecipeType<T> resolved = cachedRecipeType;
        if (resolved == null) {
            resolved = Checks.checkNotNull(recipeTypeSupplier.get(), "recipeType for system " + systemId);
            cachedRecipeType = resolved;
        }
        return resolved;
    }

    protected final boolean accepts(RecipeHolder<T> holder) {
        return recipeFilter == null || recipeFilter.test(holder);
    }

    @Override
    public RecipeClaim claim(RecipeHolder<T> recipe) {
        if (recipe.value().getType() != recipeType()) {
            return RecipeClaim.none;
        }
        return accepts(recipe) ? RecipeClaim.normal : RecipeClaim.none;
    }

    @Override
    public boolean contains(RecipeHolder<T> recipe) {
        if (recipe.value().getType() != recipeType() || !accepts(recipe)) {
            return false;
        }
        RecipeManager manager = VanillaRecipeSystem.recipeManagerOrNull();
        return manager != null && manager.byKey(recipe.id()).isPresent();
    }

    @Override
    @SuppressWarnings("unchecked")
    public @Nullable RecipeHolder<T> findRecipe(ResourceLocation registryName) {
        RecipeManager manager = VanillaRecipeSystem.recipeManagerOrNull();
        if (manager == null) {
            return null;
        }
        RecipeType<T> type = recipeType();
        return manager.byKey(registryName)
                .filter(holder -> holder.value().getType() == type)
                .map(holder -> (RecipeHolder<T>) holder)
                .filter(this::accepts)
                .orElse(null);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    public @Unmodifiable RichIterable<RecipeHolder<T>> allRecipes() {
        RecipeManager manager = VanillaRecipeSystem.recipeManagerOrNull();
        if (manager == null) {
            return Lists.immutable.empty();
        }
        Collection<RecipeHolder<T>> recipes = manager.byType((RecipeType) recipeType());
        if (recipeFilter == null) {
            return CollectionAdapter.adapt(recipes).asUnmodifiable();
        }
        List<RecipeHolder<T>> filtered = new ArrayList<>(recipes.size());
        for (RecipeHolder<T> holder : recipes) {
            if (recipeFilter.test(holder)) {
                filtered.add(holder);
            }
        }
        return Lists.immutable.withAll(filtered);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    public long lookupVersion() {
        RecipeManager manager = VanillaRecipeSystem.recipeManagerOrNull();
        if (manager == null) {
            return 0L;
        }
        int size = manager.byType((RecipeType) recipeType()).size();
        return (((long) System.identityHashCode(manager)) << 32) ^ (size & 0xFFFFFFFFL);
    }
}
