package dev.vfyjxf.cirrus.recipe.system.jei;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.util.TagLookup;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentValue;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseFailureCapture;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cloudlib.api.util.MutableLists;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IIngredientAcceptor;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.drawable.TilingDirection;
import mezz.jei.api.gui.ingredient.IRecipeSlotRichTooltipCallback;
import mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback;
import mezz.jei.api.gui.placement.HorizontalAlignment;
import mezz.jei.api.gui.placement.VerticalAlignment;
import mezz.jei.api.gui.widgets.ISlottedWidgetFactory;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.IIngredientTypeWithSubtypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.ISubtypeManager;
import mezz.jei.api.neoforge.NeoForgeTypes;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.eclipse.collections.api.list.MutableList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public final class JeiRecipeLayoutResolver {
    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Database");
    private static final int emptyCategoryMinRecipes = 32;
    private static final Set<LayoutIgnoreClassKey> ignoredLayoutClasses = ConcurrentHashMap.newKeySet();
    private static final Set<LayoutIgnoreRecipeKey> ignoredLayoutRecipes = ConcurrentHashMap.newKeySet();
    private static final Set<RecipeType<?>> drawableFallbackRecipeTypes = ConcurrentHashMap.newKeySet();
    private static final Object nullViewSentinel = new Object();
    private static volatile @Nullable ManagerViewCache activeViewCache;
    private static volatile @Nullable SubtypeManagerCache activeSubtypeCache;
    private static volatile @Nullable EmptyCategoryCache activeEmptyCategoryCache;

    private JeiRecipeLayoutResolver() {}

    public static void clearIgnoredLayouts() {
        ignoredLayoutClasses.clear();
        ignoredLayoutRecipes.clear();
        drawableFallbackRecipeTypes.clear();
        activeViewCache = null;
        activeSubtypeCache = null;
        activeEmptyCategoryCache = null;
    }

    /**
     * Fast stratified structural probe for large JEI categories ({@code >= 32} recipes): samples 16
     * recipes spanning the head, middle, and tail of the category. If zero samples expose both an
     * input and an output slot (e.g. fuel/generator/information categories with 98k+ recipes), marks
     * the {@link RecipeType} as structurally empty so both Database indexing and Planner capture skip
     * the entire category in sub-millisecond time.
     */
    @SuppressWarnings("unchecked")
    public static <R> boolean isStructurallyEmptyCategory(JeiCategoryRecipeSystem<R> system, List<?> recipes) {
        if (recipes.size() < emptyCategoryMinRecipes) {
            return false;
        }
        IRecipeManager manager = CirrusJeiPlugin.recipeManagerOrNull();
        if (manager == null || CirrusJeiPlugin.focusFactoryOrNull() == null) {
            return false;
        }
        RecipeType<R> recipeType = system.recipeType();
        ConcurrentHashMap<RecipeType<?>, Boolean> cache = emptyCategoryCacheFor(manager);
        Boolean cached = cache.get(recipeType);
        if (cached != null) {
            return cached;
        }
        int size = recipes.size();
        int[] probeIndices = new int[16];
        for (int i = 0; i < 8; i++) {
            probeIndices[i] = i;
        }
        for (int i = 0; i < 4; i++) {
            probeIndices[8 + i] = Math.min(size - 1, (size * (i + 1)) / 5);
        }
        for (int i = 0; i < 4; i++) {
            probeIndices[12 + i] = Math.max(0, size - 4 + i);
        }
        for (int idx : probeIndices) {
            Object raw = recipes.get(idx);
            if (raw == null) {
                continue;
            }
            try {
                RoutingRecipeView view = routingView(system, (R) raw, manager, recipeType);
                if (view != null) {
                    cache.putIfAbsent(recipeType, Boolean.FALSE);
                    return false;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep probing remaining stratified samples.
            }
        }
        cache.putIfAbsent(recipeType, Boolean.TRUE);
        return true;
    }

    private static ConcurrentHashMap<RecipeType<?>, Boolean> emptyCategoryCacheFor(IRecipeManager manager) {
        EmptyCategoryCache current = activeEmptyCategoryCache;
        if (current != null && current.manager == manager) {
            return current.results;
        }
        synchronized (JeiRecipeLayoutResolver.class) {
            current = activeEmptyCategoryCache;
            if (current != null && current.manager == manager) {
                return current.results;
            }
            ConcurrentHashMap<RecipeType<?>, Boolean> fresh = new ConcurrentHashMap<>(512);
            activeEmptyCategoryCache = new EmptyCategoryCache(manager, fresh);
            return fresh;
        }
    }

    private record EmptyCategoryCache(
        IRecipeManager manager,
        ConcurrentHashMap<RecipeType<?>, Boolean> results
    ) {}

    private static ConcurrentHashMap<Item, Boolean> plainItemSubtypeCacheFor(ISubtypeManager subtypeManager) {
        SubtypeManagerCache current = activeSubtypeCache;
        if (current != null && current.manager == subtypeManager) {
            return current.hasSubtypes;
        }
        synchronized (JeiRecipeLayoutResolver.class) {
            current = activeSubtypeCache;
            if (current != null && current.manager == subtypeManager) {
                return current.hasSubtypes;
            }
            ConcurrentHashMap<Item, Boolean> fresh = new ConcurrentHashMap<>(1024);
            activeSubtypeCache = new SubtypeManagerCache(subtypeManager, fresh);
            return fresh;
        }
    }

    private record SubtypeManagerCache(
        ISubtypeManager manager,
        ConcurrentHashMap<Item, Boolean> hasSubtypes
    ) {}

    private static ConcurrentHashMap<ViewCacheKey, Object> viewCacheFor(IRecipeManager manager) {
        ManagerViewCache current = activeViewCache;
        if (current != null && current.manager == manager) {
            ConcurrentHashMap<ViewCacheKey, Object> map = current.mapRef.get();
            if (map != null) {
                return map;
            }
        }
        synchronized (JeiRecipeLayoutResolver.class) {
            current = activeViewCache;
            if (current != null && current.manager == manager) {
                ConcurrentHashMap<ViewCacheKey, Object> map = current.mapRef.get();
                if (map != null) {
                    return map;
                }
            }
            ConcurrentHashMap<ViewCacheKey, Object> fresh = new ConcurrentHashMap<>(4096);
            activeViewCache = new ManagerViewCache(manager, new SoftReference<>(fresh));
            return fresh;
        }
    }

    private record ManagerViewCache(
        IRecipeManager manager,
        SoftReference<ConcurrentHashMap<ViewCacheKey, Object>> mapRef
    ) {}

    private static final class ViewCacheKey {
        private final RecipeType<?> recipeType;
        private final Object recipe;
        private final int hash;

        private ViewCacheKey(RecipeType<?> recipeType, Object recipe) {
            this.recipeType = recipeType;
            this.recipe = recipe;
            this.hash = 31 * recipeType.hashCode() + System.identityHashCode(recipe);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return this == o
                    || (o instanceof ViewCacheKey other
                            && this.hash == other.hash
                            && this.recipe == other.recipe
                            && this.recipeType.equals(other.recipeType));
        }
    }

    public static <R> ResolveResult resolve(RecipeSystem<R> system, R recipe, RecipeType<R> recipeType) {
        IRecipeManager manager = CirrusJeiPlugin.recipeManagerOrNull();
        if (manager == null || CirrusJeiPlugin.focusFactoryOrNull() == null) {
            return ResolveResult.unsupported();
        }
        return resolve(system, recipe, manager, recipeType);
    }

    public static <R> ResolveResult resolve(
        RecipeSystem<R> system,
        R recipe,
        IRecipeManager manager,
        RecipeType<R> recipeType
    ) {
        try {
            RoutingRecipeView routingView = routingView(system, recipe, manager, recipeType);
            if (routingView == null) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            return ResolveResult.resolved(
                RecipeProjection.create(
                    system,
                    recipe,
                    iterableToList(routingView.inputs()),
                    iterableToList(routingView.outputs())
                )
            );
        } catch (RuntimeException | LinkageError exception) {
            ResourceLocation recipeId = safeRecipeId(system, recipe);
            rememberLayoutFailure(recipeType, recipe, recipeId);
            logger.warn(
                "Failed to resolve JEI recipe layout for database projection: recipeType={}, recipe={}, recipeClass={}, exception={}, message={}",
                recipeType.getUid(),
                recipeId,
                effectiveRecipeClassName(recipe),
                exception.getClass().getName(),
                exception.getMessage(),
                exception
            );
            RecipeDatabaseFailureCapture.record(system, recipe, exception);
            return ResolveResult.unsupported();
        }
    }

    public static <R> @Nullable RoutingRecipeView routingView(
        RecipeSystem<R> system,
        R recipe,
        IRecipeManager manager,
        RecipeType<R> recipeType
    ) {
        ConcurrentHashMap<ViewCacheKey, Object> cache = viewCacheFor(manager);
        ViewCacheKey cacheKey = new ViewCacheKey(recipeType, recipe);
        Object cached = cache.get(cacheKey);
        if (cached != null) {
            return unwrapCachedView(cached);
        }
        CompletableFuture<Object> inFlight = new CompletableFuture<>();
        Object existing = cache.putIfAbsent(cacheKey, inFlight);
        if (existing != null) {
            return unwrapCachedView(existing);
        }
        try {
            RoutingRecipeView computed = computeRoutingView(system, recipe, manager, recipeType);
            Object toStore = computed == null ? nullViewSentinel : computed;
            cache.replace(cacheKey, inFlight, toStore);
            inFlight.complete(toStore);
            return computed;
        } catch (Throwable t) {
            cache.remove(cacheKey, inFlight);
            inFlight.completeExceptionally(t);
            throw t;
        }
    }

    private static @Nullable RoutingRecipeView unwrapCachedView(Object entry) {
        Object resolved = entry;
        if (entry instanceof CompletableFuture<?> future) {
            try {
                resolved = future.join();
            } catch (CompletionException ce) {
                Throwable cause = ce.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                if (cause instanceof Error err) {
                    throw err;
                }
                throw ce;
            }
        }
        return resolved == nullViewSentinel ? null : (RoutingRecipeView) resolved;
    }

    private static <R> @Nullable RoutingRecipeView computeRoutingView(
        RecipeSystem<R> system,
        R recipe,
        IRecipeManager manager,
        RecipeType<R> recipeType
    ) {
        var category = manager.getRecipeCategory(recipeType);
        ResourceLocation recipeId = safeRegistryName(system, category, recipe);
        if (shouldSkipLayout(recipeType, category, recipe, recipeId)) {
            return null;
        }
        var focusFactory = CirrusJeiPlugin.focusFactoryOrNull();
        if (focusFactory == null) {
            return null;
        }
        var emptyFocus = focusFactory.getEmptyFocusGroup();
        var contentApi = ContentApi.instance();

        // Fast zero-GUI headless path: invokes category.setRecipe(headlessBuilder, recipe, emptyFocus)
        // directly, bypassing JEI drawable/widget/createRecipeExtras overhead and preserving vanilla
        // Ingredient.TagValue in O(1) without exploding tags into hundreds of ItemStacks.
        if (!drawableFallbackRecipeTypes.contains(recipeType)) {
            HeadlessLayoutBuilder headless = new HeadlessLayoutBuilder();
            try {
                category.setRecipe(headless, recipe, emptyFocus);
                if (!headless.needsDrawableFallback) {
                    return headless.toRoutingView(contentApi);
                }
                drawableFallbackRecipeTypes.add(recipeType);
            } catch (RuntimeException | LinkageError ignored) {
                // Category requires JEI's internal builder implementation or extra GUI state;
                // permanently fall back to createRecipeLayoutDrawable for this RecipeType.
                drawableFallbackRecipeTypes.add(recipeType);
            }
        }

        var recipeLayout = manager.createRecipeLayoutDrawable(category, recipe, emptyFocus);
        if (recipeLayout.isEmpty()) {
            return null;
        }

        List<InputContent> inputs = new ArrayList<>();
        List<OutputContent> outputs = new ArrayList<>();
        for (var slotView : recipeLayout.get().getRecipeSlotsView().getSlotViews()) {
            RecipeIngredientRole role = slotView.getRole();
            if (role == RecipeIngredientRole.INPUT) {
                addInput(inputs, contentApi, slotView.getAllIngredients(), false);
            } else if (role == RecipeIngredientRole.CATALYST) {
                addInput(inputs, contentApi, slotView.getAllIngredients(), true);
            } else if (role == RecipeIngredientRole.OUTPUT) {
                addOutputs(outputs, contentApi, slotView.getAllIngredients());
            }
        }

        if (inputs.isEmpty() || outputs.isEmpty()) {
            return null;
        }
        return new RoutingRecipeView(List.copyOf(inputs), List.copyOf(outputs));
    }

    private static <T> List<T> iterableToList(Iterable<? extends T> values) {
        if (values instanceof List<? extends T> list) {
            return List.copyOf(list);
        }
        ArrayList<T> out = new ArrayList<>();
        for (T value : values) {
            out.add(value);
        }
        return out;
    }

    public static <R> boolean shouldSkipLayout(
        RecipeType<R> recipeType,
        IRecipeCategory<R> category,
        R recipe,
        @Nullable ResourceLocation recipeId
    ) {
        LayoutIgnoreClassKey classKey = LayoutIgnoreClassKey.create(recipeType, recipe);
        if (ignoredLayoutClasses.contains(classKey)) {
            return true;
        }
        LayoutIgnoreRecipeKey recipeKey = LayoutIgnoreRecipeKey.create(recipeType, recipe, recipeId);
        if (ignoredLayoutRecipes.contains(recipeKey)) {
            return true;
        }
        try {
            if (!category.isHandled(recipe)) {
                rememberLayoutSkip(recipeType, recipe, recipeId);
                return true;
            }
            return false;
        } catch (RuntimeException | LinkageError exception) {
            rememberLayoutSkip(recipeType, recipe, recipeId);
            logger.warn(
                "Failed to check JEI recipe handling for database projection: recipeType={}, recipe={}, recipeClass={}, exception={}, message={}",
                recipeType.getUid(),
                recipeId,
                effectiveRecipeClassName(recipe),
                exception.getClass().getName(),
                exception.getMessage(),
                exception
            );
            RecipeDatabaseFailureCapture.record(exception);
            return true;
        }
    }

    public static <R> void rememberLayoutFailure(
        RecipeType<R> recipeType,
        R recipe,
        @Nullable ResourceLocation recipeId
    ) {
        rememberLayoutSkip(recipeType, recipe, recipeId);
    }

    private static <R> void rememberLayoutSkip(
        RecipeType<R> recipeType,
        R recipe,
        @Nullable ResourceLocation recipeId
    ) {
        if (recipeId == null) {
            ignoredLayoutClasses.add(LayoutIgnoreClassKey.create(recipeType, recipe));
        }
        ignoredLayoutRecipes.add(LayoutIgnoreRecipeKey.create(recipeType, recipe, recipeId));
    }

    private static <R> @Nullable ResourceLocation safeRecipeId(RecipeSystem<R> system, R recipe) {
        try {
            return system.getId(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static <R> @Nullable ResourceLocation safeRegistryName(
        RecipeSystem<R> system,
        IRecipeCategory<R> category,
        R recipe
    ) {
        try {
            ResourceLocation id = category.getRegistryName(recipe);
            if (id != null) {
                return id;
            }
        } catch (RuntimeException | LinkageError ignored) {}
        try {
            return system.getId(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private record LayoutIgnoreClassKey(ResourceLocation recipeType, String recipeClass) {
        private static LayoutIgnoreClassKey create(RecipeType<?> recipeType, Object recipe) {
            return new LayoutIgnoreClassKey(recipeType.getUid(), effectiveRecipeClassName(recipe));
        }
    }

    private record LayoutIgnoreRecipeKey(ResourceLocation recipeType, String recipeKey) {
        private static LayoutIgnoreRecipeKey create(
            RecipeType<?> recipeType,
            Object recipe,
            @Nullable ResourceLocation recipeId
        ) {
            String key = recipeId == null
                    ? effectiveRecipeClassName(recipe) + "#" + System.identityHashCode(recipe)
                    : recipeId.toString();
            return new LayoutIgnoreRecipeKey(recipeType.getUid(), key);
        }
    }

    private static String effectiveRecipeClassName(Object recipe) {
        if (recipe instanceof RecipeHolder<?> holder) {
            return holder.value().getClass().getName();
        }
        return recipe.getClass().getName();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static MatchStrategy resolveMatchStrategy(ITypedIngredient<?> ingredient) {
        ISubtypeManager subtypeManager = CirrusJeiPlugin.subtypeManagerOrNull();
        if (subtypeManager == null) {
            return MatchStrategy.identityAndComponent;
        }
        var type = ingredient.getType();
        if (type == VanillaTypes.ITEM_STACK && isPlainNormalizedTypedItem(ingredient)) {
            return resolvePlainItemMatchStrategy(
                subtypeManager,
                ((ITypedIngredient<ItemStack>) ingredient).getBaseIngredient(VanillaTypes.ITEM_STACK)
            );
        }
        if (type instanceof IIngredientTypeWithSubtypes<?, ?>) {
            return subtypeManager.hasSubtypes((IIngredientTypeWithSubtypes) type, ingredient.getIngredient())
                    ? MatchStrategy.identityAndComponent
                    : MatchStrategy.identity;
        }
        return MatchStrategy.identityAndComponent;
    }

    private static boolean isPlainNormalizedTypedItem(ITypedIngredient<?> ingredient) {
        return "mezz.jei.library.ingredients.itemStacks.NormalizedTypedItem"
                .equals(ingredient.getClass().getName());
    }

    private static MatchStrategy resolvePlainItemMatchStrategy(ISubtypeManager subtypeManager, @Nullable Item item) {
        if (item == null || item == Items.AIR) {
            return MatchStrategy.identity;
        }
        ConcurrentHashMap<Item, Boolean> cache = plainItemSubtypeCacheFor(subtypeManager);
        Boolean cached = cache.get(item);
        boolean hasSubtypes;
        if (cached != null) {
            hasSubtypes = cached;
        } else {
            hasSubtypes = subtypeManager.hasSubtypes(VanillaTypes.ITEM_STACK, new ItemStack(item));
            cache.putIfAbsent(item, hasSubtypes);
        }
        return hasSubtypes ? MatchStrategy.identityAndComponent : MatchStrategy.identity;
    }

    private static void addInput(
        List<InputContent> out,
        ContentApi contentApi,
        Stream<? extends ITypedIngredient<?>> ingredients,
        boolean catalyst
    ) {
        Iterator<? extends ITypedIngredient<?>> it = ingredients.iterator();
        if (!it.hasNext()) {
            return;
        }
        float chance = catalyst ? 0.0f : RecipeContent.MAX_CHANCE;
        ITypedIngredient<?> first = it.next();
        if (!it.hasNext()) {
            MatchStrategy strategy = resolveMatchStrategy(first);
            ContentStack<?, ?> stack = resolveIngredient(contentApi, first);
            if (stack.notEmpty()) {
                InputContent input = InputContent.fromStack(stack, chance, strategy);
                if (!input.isEmpty()) {
                    out.add(input);
                }
                return;
            }
            if (!catalyst) {
                ContentValue<?> value = resolveValue(contentApi, first);
                if (value != null) {
                    InputContent input = InputContent.fromValue(value);
                    if (!input.isEmpty()) {
                        out.add(input);
                    }
                }
            }
            return;
        }

        ArrayList<ITypedIngredient<?>> rawIngredients = new ArrayList<>(8);
        rawIngredients.add(first);
        var firstIngredientType = first.getType();
        boolean sameIngredientType = true;
        while (it.hasNext()) {
            ITypedIngredient<?> next = it.next();
            if (sameIngredientType && next.getType() != firstIngredientType) {
                sameIngredientType = false;
            }
            rawIngredients.add(next);
        }

        if (sameIngredientType) {
            InputContent tagFastPath = tryResolveHomogeneousTag(contentApi, firstIngredientType, rawIngredients, chance);
            if (tagFastPath != null) {
                if (!tagFastPath.isEmpty()) {
                    out.add(tagFastPath);
                }
                return;
            }
        }

        boolean sameStackType = true;
        MutableList<ContentStack<?, ?>> stacks = MutableLists.empty();
        for (int i = 0; i < rawIngredients.size(); i++) {
            ContentStack<?, ?> stack = resolveIngredient(contentApi, rawIngredients.get(i));
            if (stack.notEmpty()) {
                if (stacks.notEmpty() && stack.type() != stacks.getFirst().type()) {
                    sameStackType = false;
                }
                stacks.add(stack);
            }
        }
        if (stacks.isEmpty()) {
            return;
        }
        InputContent input = resolveStackList(sameStackType, stacks, chance);
        if (!input.isEmpty()) {
            out.add(input);
        }
    }

    /**
     * Stage J1 Carousel Output Disambiguation:
     * a single JEI OUTPUT slot cycling through multiple alternative ingredients represents an OR carousel,
     * NOT simultaneous multi-output production; emit only the canonical single representative per slot.
     */
    private static void addOutputs(
        List<OutputContent> out,
        ContentApi contentApi,
        Stream<? extends ITypedIngredient<?>> ingredients
    ) {
        Iterator<? extends ITypedIngredient<?>> it = ingredients.iterator();
        while (it.hasNext()) {
            ITypedIngredient<?> ingredient = it.next();
            MatchStrategy strategy = resolveMatchStrategy(ingredient);
            ContentStack<?, ?> stack = resolveIngredient(contentApi, ingredient);
            if (stack.notEmpty()) {
                OutputContent output = OutputContent.fromStack(stack, strategy);
                if (!output.isEmpty()) {
                    out.add(output);
                    return;
                }
                continue;
            }
            ContentValue<?> value = resolveValue(contentApi, ingredient);
            if (value != null) {
                OutputContent output = OutputContent.fromValue(value);
                if (!output.isEmpty()) {
                    out.add(output);
                    return;
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <I> ContentStack<?, I> resolveIngredient(ContentApi contentApi, ITypedIngredient<I> ingredient) {
        if (ingredient.getType() == VanillaTypes.ITEM_STACK && isPlainNormalizedTypedItem(ingredient)) {
            Item item = ((ITypedIngredient<ItemStack>) ingredient).getBaseIngredient(VanillaTypes.ITEM_STACK);
            if (item == null || item == Items.AIR) {
                return ContentStack.empty();
            }
            return (ContentStack<?, I>) ContentStack.fromContent(CirrusTypes.Contents.itemStack, item, 1L);
        }
        StackType<?, I> stackType = contentApi.findStackTypeForIngredientType(ingredient.getType());
        if (stackType != null) {
            I stack = ingredient.getIngredient();
            long amount = stackType.getAmount(stack);
            return ContentStack.fromStack(stackType, stack, amount > 0L ? amount : stackType.quantity());
        }
        return ContentStack.empty();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static @Nullable InputContent tryResolveHomogeneousTag(
        ContentApi contentApi,
        IIngredientType<?> ingredientType,
        List<ITypedIngredient<?>> rawIngredients,
        float chance
    ) {
        if (ingredientType == VanillaTypes.ITEM_STACK) {
            ArrayList<Item> items = new ArrayList<>(rawIngredients.size());
            long firstAmount = -1L;
            boolean allSameAmount = true;
            for (int i = 0; i < rawIngredients.size(); i++) {
                ITypedIngredient<ItemStack> typed = (ITypedIngredient<ItemStack>) rawIngredients.get(i);
                Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
                if (item != null && item != Items.AIR) {
                    items.add(item);
                }
                long effAmount;
                if (isPlainNormalizedTypedItem(typed)) {
                    effAmount = 1L;
                } else {
                    ItemStack stack = typed.getIngredient();
                    if (stack == null || stack.isEmpty()) {
                        continue;
                    }
                    int count = stack.getCount();
                    effAmount = count > 0 ? count : 1L;
                }
                if (firstAmount < 0L) {
                    firstAmount = effAmount;
                } else if (effAmount != firstAmount) {
                    allSameAmount = false;
                }
            }
            if (items.isEmpty()) {
                return null;
            }
            TagKey<Item> tag = TagLookup.findTagMatchContents(CirrusTypes.Contents.itemTag, items);
            if (tag == null) {
                return null;
            }
            long amount = (allSameAmount && firstAmount > 0L) ? firstAmount : 1L;
            return InputContent.fromTag(CirrusTypes.Contents.itemTag, tag, amount, chance);
        }
        StackType stackType = contentApi.findStackTypeForIngredientType(ingredientType);
        if (stackType == null) {
            return null;
        }
        TagType tagType = stackType.tagType();
        if (tagType == null) {
            return null;
        }
        ArrayList<Object> rawStacks = new ArrayList<>(rawIngredients.size());
        long firstAmount = -1L;
        boolean allSameAmount = true;
        for (int i = 0; i < rawIngredients.size(); i++) {
            Object raw = rawIngredients.get(i).getIngredient();
            if (raw == null || stackType.isEmpty(raw)) {
                continue;
            }
            long rawAmount = stackType.getAmount(raw);
            long effAmount = rawAmount > 0L ? rawAmount : stackType.quantity();
            if (firstAmount < 0L) {
                firstAmount = effAmount;
            } else if (effAmount != firstAmount) {
                allSameAmount = false;
            }
            rawStacks.add(raw);
        }
        if (rawStacks.isEmpty()) {
            return null;
        }
        TagKey<?> tag = TagLookup.findTagMatchStacks(tagType, stackType, rawStacks);
        if (tag == null) {
            return null;
        }
        long amount = allSameAmount ? firstAmount : 1L;
        return InputContent.fromTag(tagType, tag, amount, chance);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static InputContent resolveStackList(
        boolean sameType,
        MutableList<? extends ContentStack<?, ?>> stacks,
        float chance
    ) {
        var first = stacks.getFirst();
        long maybeAmount = first.amount();
        boolean allSameAmount = stacks.allSatisfy(stack -> stack.amount() == maybeAmount);
        long amount = allSameAmount ? maybeAmount : 1;
        if (sameType) {
            TagType tagType = first.type().tagType();
            if (tagType != null) {
                TagKey<?> tag = TagLookup.findTagMatchStacks(tagType, (Collection) stacks);
                if (tag != null) {
                    return InputContent.fromTag(tagType, tag, amount, chance);
                }
            }
        }
        return InputContent.fromStackList(stacks, amount, chance);
    }

    private static <S> @Nullable ContentValue<?> resolveValue(ContentApi contentApi, ITypedIngredient<S> ingredient) {
        var bridge = contentApi.findValueTypeBridge(ingredient.getType());
        if (bridge == null) return null;
        return bridge.resolve(ingredient.getIngredient());
    }

    private static MatchStrategy resolveItemStackMatchStrategy(ItemStack stack) {
        ISubtypeManager subtypeManager = CirrusJeiPlugin.subtypeManagerOrNull();
        if (subtypeManager == null) {
            return MatchStrategy.identityAndComponent;
        }
        if (stack.isComponentsPatchEmpty()) {
            return resolvePlainItemMatchStrategy(subtypeManager, stack.getItem());
        }
        return subtypeManager.hasSubtypes(VanillaTypes.ITEM_STACK, stack)
                ? MatchStrategy.identityAndComponent
                : MatchStrategy.identity;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static MatchStrategy resolveDirectMatchStrategy(IIngredientType<?> type, Object ingredient) {
        if (type == VanillaTypes.ITEM_STACK && ingredient instanceof ItemStack stack) {
            return resolveItemStackMatchStrategy(stack);
        }
        ISubtypeManager subtypeManager = CirrusJeiPlugin.subtypeManagerOrNull();
        if (subtypeManager == null) {
            return MatchStrategy.identityAndComponent;
        }
        if (type instanceof IIngredientTypeWithSubtypes<?, ?>) {
            return subtypeManager.hasSubtypes((IIngredientTypeWithSubtypes) type, ingredient)
                    ? MatchStrategy.identityAndComponent
                    : MatchStrategy.identity;
        }
        return MatchStrategy.identityAndComponent;
    }

    /**
     * Lightweight zero-GUI {@link IRecipeLayoutBuilder} that extracts slot roles and raw ingredients
     * directly from {@link IRecipeCategory#setRecipe} without constructing JEI drawables or widgets.
     */
    private static final class HeadlessLayoutBuilder implements IRecipeLayoutBuilder {
        private static final NoOpIngredientAcceptor invisibleAcceptor = new NoOpIngredientAcceptor();

        private final ArrayList<HeadlessSlotBuilder> slots = new ArrayList<>(10);
        private boolean needsDrawableFallback;

        @Override
        public IRecipeSlotBuilder addSlot(RecipeIngredientRole role) {
            HeadlessSlotBuilder slot = new HeadlessSlotBuilder(this, role);
            slots.add(slot);
            return slot;
        }

        @Override
        public IRecipeSlotBuilder addSlotToWidget(
            RecipeIngredientRole role,
            ISlottedWidgetFactory<?> widgetFactory
        ) {
            return addSlot(role);
        }

        @Override
        public IIngredientAcceptor<?> addInvisibleIngredients(RecipeIngredientRole role) {
            return invisibleAcceptor;
        }

        @Override
        public void moveRecipeTransferButton(int posX, int posY) {}

        @Override
        public void setShapeless() {}

        @Override
        public void setShapeless(int posX, int posY) {}

        @Override
        public void createFocusLink(IIngredientAcceptor<?>... slots) {}

        @Override
        public void createFocusLink(Collection<? extends IIngredientAcceptor<?>> slots) {}

        @Nullable
        RoutingRecipeView toRoutingView(ContentApi contentApi) {
            int n = slots.size();
            if (n == 0) {
                return null;
            }
            List<InputContent> inputs = new ArrayList<>(n);
            List<OutputContent> outputs = new ArrayList<>(2);
            for (int i = 0; i < n; i++) {
                HeadlessSlotBuilder slot = slots.get(i);
                RecipeIngredientRole role = slot.role;
                if (role == RecipeIngredientRole.INPUT) {
                    slot.appendAsInput(inputs, contentApi, false);
                } else if (role == RecipeIngredientRole.CATALYST) {
                    slot.appendAsInput(inputs, contentApi, true);
                } else if (role == RecipeIngredientRole.OUTPUT) {
                    slot.appendAsOutput(outputs, contentApi);
                }
            }
            if (inputs.isEmpty() || outputs.isEmpty()) {
                return null;
            }
            return new RoutingRecipeView(List.copyOf(inputs), List.copyOf(outputs));
        }
    }

    private record DirectIngredient(IIngredientType<?> type, Object value) {}

    private static final class HeadlessSlotBuilder implements IRecipeSlotBuilder {
        private final HeadlessLayoutBuilder parent;
        private final RecipeIngredientRole role;
        private @Nullable TagKey<Item> singleDirectTag;
        private boolean singleDirectTagActive;
        private @Nullable ArrayList<DirectIngredient> directIngredients;
        private @Nullable ArrayList<ITypedIngredient<?>> typedIngredients;

        private HeadlessSlotBuilder(HeadlessLayoutBuilder parent, RecipeIngredientRole role) {
            this.parent = parent;
            this.role = role;
        }

        private boolean hasAnyEntry() {
            return singleDirectTagActive
                    || (directIngredients != null && !directIngredients.isEmpty())
                    || (typedIngredients != null && !typedIngredients.isEmpty());
        }

        private void flushSingleTagToDirect() {
            if (!singleDirectTagActive || singleDirectTag == null) {
                return;
            }
            TagKey<Item> tag = singleDirectTag;
            singleDirectTag = null;
            singleDirectTagActive = false;
            var items = CirrusTypes.Contents.itemTag.getTagValuesList(tag);
            if (!items.isEmpty()) {
                ArrayList<DirectIngredient> list = ensureDirectList(items.size());
                for (int i = 0; i < items.size(); i++) {
                    Item item = items.get(i);
                    if (item != null && item != Items.AIR) {
                        list.add(new DirectIngredient(VanillaTypes.ITEM_STACK, new ItemStack(item)));
                    }
                }
            }
        }

        private ArrayList<DirectIngredient> ensureDirectList(int initialCapacity) {
            if (directIngredients == null) {
                directIngredients = new ArrayList<>(Math.max(4, initialCapacity));
            }
            return directIngredients;
        }

        @Override
        public IRecipeSlotBuilder addIngredients(Ingredient ingredient) {
            if (ingredient == null || ingredient.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            if (role != RecipeIngredientRole.OUTPUT && !hasAnyEntry() && !ingredient.isCustom()) {
                Ingredient.Value[] values = ingredient.getValues();
                if (values.length == 1) {
                    if (values[0] instanceof Ingredient.TagValue tv) {
                        singleDirectTag = tv.tag();
                        singleDirectTagActive = true;
                        return this;
                    }
                    if (values[0] instanceof Ingredient.ItemValue iv) {
                        ItemStack stack = iv.item();
                        if (stack != null && !stack.isEmpty()) {
                            ensureDirectList(1).add(new DirectIngredient(VanillaTypes.ITEM_STACK, stack));
                        }
                        return this;
                    }
                }
            }
            flushSingleTagToDirect();
            ItemStack[] stacks = ingredient.getItems();
            if (stacks.length == 0) {
                return this;
            }
            ArrayList<DirectIngredient> list = ensureDirectList(stacks.length);
            for (ItemStack stack : stacks) {
                if (stack != null && !stack.isEmpty()) {
                    list.add(new DirectIngredient(VanillaTypes.ITEM_STACK, stack));
                    if (role == RecipeIngredientRole.OUTPUT) {
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addItemStack(ItemStack itemStack) {
            if (itemStack == null || itemStack.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            ensureDirectList(1).add(new DirectIngredient(VanillaTypes.ITEM_STACK, itemStack));
            return this;
        }

        @Override
        public IRecipeSlotBuilder addItemStacks(List<ItemStack> itemStacks) {
            if (itemStacks == null || itemStacks.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            ArrayList<DirectIngredient> list = ensureDirectList(itemStacks.size());
            for (int i = 0; i < itemStacks.size(); i++) {
                ItemStack stack = itemStacks.get(i);
                if (stack != null && !stack.isEmpty()) {
                    list.add(new DirectIngredient(VanillaTypes.ITEM_STACK, stack));
                    if (role == RecipeIngredientRole.OUTPUT) {
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addItemLike(ItemLike itemLike) {
            if (itemLike == null) {
                return this;
            }
            Item item = itemLike.asItem();
            if (item == Items.AIR) {
                return this;
            }
            return addItemStack(new ItemStack(item));
        }

        @Override
        public IRecipeSlotBuilder addFluidStack(Fluid fluid) {
            return addFluidStack(fluid, 1000L, DataComponentPatch.EMPTY);
        }

        @Override
        public IRecipeSlotBuilder addFluidStack(Fluid fluid, long amount) {
            return addFluidStack(fluid, amount, DataComponentPatch.EMPTY);
        }

        @Override
        public IRecipeSlotBuilder addFluidStack(Fluid fluid, long amount, DataComponentPatch componentPatch) {
            if (fluid == null || fluid == Fluids.EMPTY || amount <= 0L) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            int clamped = amount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) amount;
            FluidStack stack = (componentPatch == null || componentPatch.isEmpty())
                    ? new FluidStack(fluid, clamped)
                    : new FluidStack(fluid.builtInRegistryHolder(), clamped, componentPatch);
            if (!stack.isEmpty()) {
                ensureDirectList(1).add(new DirectIngredient(NeoForgeTypes.FLUID_STACK, stack));
            }
            return this;
        }

        @Override
        public <I> IRecipeSlotBuilder addIngredient(IIngredientType<I> ingredientType, I ingredient) {
            if (ingredientType == null || ingredient == null) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            ensureDirectList(1).add(new DirectIngredient(ingredientType, ingredient));
            return this;
        }

        @Override
        public <I> IRecipeSlotBuilder addIngredients(IIngredientType<I> ingredientType, List<I> ingredients) {
            if (ingredientType == null || ingredients == null || ingredients.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            ArrayList<DirectIngredient> list = ensureDirectList(ingredients.size());
            for (int i = 0; i < ingredients.size(); i++) {
                I ing = ingredients.get(i);
                if (ing != null) {
                    list.add(new DirectIngredient(ingredientType, ing));
                    if (role == RecipeIngredientRole.OUTPUT) {
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addIngredientsUnsafe(List<?> ingredients) {
            if (ingredients == null || ingredients.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            ArrayList<DirectIngredient> list = ensureDirectList(ingredients.size());
            for (int i = 0; i < ingredients.size(); i++) {
                Object obj = ingredients.get(i);
                if (obj == null) {
                    continue;
                }
                if (obj instanceof ItemStack stack) {
                    if (!stack.isEmpty()) {
                        list.add(new DirectIngredient(VanillaTypes.ITEM_STACK, stack));
                        if (role == RecipeIngredientRole.OUTPUT) {
                            break;
                        }
                    }
                } else if (obj instanceof FluidStack fluid) {
                    if (!fluid.isEmpty()) {
                        list.add(new DirectIngredient(NeoForgeTypes.FLUID_STACK, fluid));
                        if (role == RecipeIngredientRole.OUTPUT) {
                            break;
                        }
                    }
                } else {
                    parent.needsDrawableFallback = true;
                    return this;
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addTypedIngredients(List<ITypedIngredient<?>> ingredients) {
            if (ingredients == null || ingredients.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            if (typedIngredients == null) {
                typedIngredients = new ArrayList<>(ingredients.size());
            }
            for (int i = 0; i < ingredients.size(); i++) {
                ITypedIngredient<?> ing = ingredients.get(i);
                if (ing != null) {
                    typedIngredients.add(ing);
                    if (role == RecipeIngredientRole.OUTPUT) {
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addOptionalTypedIngredients(List<Optional<ITypedIngredient<?>>> ingredients) {
            if (ingredients == null || ingredients.isEmpty()) {
                return this;
            }
            if (role == RecipeIngredientRole.OUTPUT && hasAnyEntry()) {
                return this;
            }
            flushSingleTagToDirect();
            if (typedIngredients == null) {
                typedIngredients = new ArrayList<>(ingredients.size());
            }
            for (int i = 0; i < ingredients.size(); i++) {
                Optional<ITypedIngredient<?>> opt = ingredients.get(i);
                if (opt != null && opt.isPresent()) {
                    typedIngredients.add(opt.get());
                    if (role == RecipeIngredientRole.OUTPUT) {
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public IRecipeSlotBuilder addTooltipCallback(IRecipeSlotTooltipCallback tooltipCallback) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder addRichTooltipCallback(IRecipeSlotRichTooltipCallback tooltipCallback) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setSlotName(String slotName) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setStandardSlotBackground() {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setOutputSlotBackground() {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setBackground(IDrawable background, int xOffset, int yOffset) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setHoverPadding(int top, int bottom, int left, int right) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setOverlay(IDrawable overlay, int xOffset, int yOffset) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setFluidRenderer(long capacity, boolean showCapacity, int width, int height) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setFluidRenderer(
            long capacity,
            boolean showCapacity,
            int width,
            int height,
            TilingDirection tilingDirection
        ) {
            return this;
        }

        @Override
        public <T> IRecipeSlotBuilder setCustomRenderer(
            IIngredientType<T> ingredientType,
            IIngredientRenderer<T> ingredientRenderer
        ) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setPosition(int xPos, int yPos) {
            return this;
        }

        @Override
        public IRecipeSlotBuilder setPosition(
            int xPos,
            int yPos,
            int width,
            int height,
            HorizontalAlignment horizontalAlignment,
            VerticalAlignment verticalAlignment
        ) {
            return this;
        }

        @Override
        public int getWidth() {
            return 16;
        }

        @Override
        public int getHeight() {
            return 16;
        }

        void appendAsInput(List<InputContent> out, ContentApi contentApi, boolean catalyst) {
            float chance = catalyst ? 0.0f : RecipeContent.MAX_CHANCE;
            if (singleDirectTagActive && singleDirectTag != null) {
                InputContent tagInput = InputContent.fromTag(CirrusTypes.Contents.itemTag, singleDirectTag, 1L, chance);
                if (!tagInput.isEmpty()) {
                    out.add(tagInput);
                }
                return;
            }
            if (typedIngredients != null && (directIngredients == null || directIngredients.isEmpty())) {
                addInput(out, contentApi, typedIngredients.stream(), catalyst);
                return;
            }
            if (directIngredients == null || directIngredients.isEmpty()) {
                return;
            }
            if (typedIngredients != null && !typedIngredients.isEmpty()) {
                // Rare mixed slot: unify into stack list.
                MutableList<ContentStack<?, ?>> mixed = MutableLists.empty();
                boolean sameType = true;
                for (int i = 0; i < directIngredients.size(); i++) {
                    ContentStack<?, ?> cs = resolveDirectStack(contentApi, directIngredients.get(i));
                    if (cs.notEmpty()) {
                        if (mixed.notEmpty() && cs.type() != mixed.getFirst().type()) {
                            sameType = false;
                        }
                        mixed.add(cs);
                    }
                }
                for (int i = 0; i < typedIngredients.size(); i++) {
                    ContentStack<?, ?> cs = resolveIngredient(contentApi, typedIngredients.get(i));
                    if (cs.notEmpty()) {
                        if (mixed.notEmpty() && cs.type() != mixed.getFirst().type()) {
                            sameType = false;
                        }
                        mixed.add(cs);
                    }
                }
                if (!mixed.isEmpty()) {
                    InputContent input = resolveStackList(sameType, mixed, chance);
                    if (!input.isEmpty()) {
                        out.add(input);
                    }
                }
                return;
            }
            if (directIngredients.size() == 1) {
                DirectIngredient first = directIngredients.getFirst();
                ContentStack<?, ?> stack = resolveDirectStack(contentApi, first);
                if (stack.notEmpty()) {
                    MatchStrategy strategy = resolveDirectMatchStrategy(first.type(), first.value());
                    InputContent input = InputContent.fromStack(stack, chance, strategy);
                    if (!input.isEmpty()) {
                        out.add(input);
                    }
                    return;
                }
                if (!catalyst) {
                    ContentValue<?> value = resolveDirectValue(contentApi, first);
                    if (value != null) {
                        InputContent input = InputContent.fromValue(value);
                        if (!input.isEmpty()) {
                            out.add(input);
                        }
                    }
                }
                return;
            }

            IIngredientType<?> firstType = directIngredients.getFirst().type();
            boolean sameIngredientType = true;
            for (int i = 1; i < directIngredients.size(); i++) {
                if (directIngredients.get(i).type() != firstType) {
                    sameIngredientType = false;
                    break;
                }
            }
            if (sameIngredientType && firstType == VanillaTypes.ITEM_STACK) {
                InputContent tagFastPath = tryResolveDirectItemTag(directIngredients, chance);
                if (tagFastPath != null) {
                    if (!tagFastPath.isEmpty()) {
                        out.add(tagFastPath);
                    }
                    return;
                }
            }

            boolean sameStackType = true;
            MutableList<ContentStack<?, ?>> stacks = MutableLists.empty();
            for (int i = 0; i < directIngredients.size(); i++) {
                ContentStack<?, ?> stack = resolveDirectStack(contentApi, directIngredients.get(i));
                if (stack.notEmpty()) {
                    if (stacks.notEmpty() && stack.type() != stacks.getFirst().type()) {
                        sameStackType = false;
                    }
                    stacks.add(stack);
                }
            }
            if (stacks.isEmpty()) {
                return;
            }
            InputContent input = resolveStackList(sameStackType, stacks, chance);
            if (!input.isEmpty()) {
                out.add(input);
            }
        }

        void appendAsOutput(List<OutputContent> out, ContentApi contentApi) {
            if (directIngredients != null) {
                for (int i = 0; i < directIngredients.size(); i++) {
                    DirectIngredient first = directIngredients.get(i);
                    ContentStack<?, ?> stack = resolveDirectStack(contentApi, first);
                    if (stack.notEmpty()) {
                        MatchStrategy strategy = resolveDirectMatchStrategy(first.type(), first.value());
                        OutputContent output = OutputContent.fromStack(stack, strategy);
                        if (!output.isEmpty()) {
                            out.add(output);
                            return;
                        }
                        continue;
                    }
                    ContentValue<?> value = resolveDirectValue(contentApi, first);
                    if (value != null) {
                        OutputContent output = OutputContent.fromValue(value);
                        if (!output.isEmpty()) {
                            out.add(output);
                            return;
                        }
                    }
                }
            }
            if (typedIngredients != null && !typedIngredients.isEmpty()) {
                addOutputs(out, contentApi, typedIngredients.stream());
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static ContentStack<?, ?> resolveDirectStack(ContentApi contentApi, DirectIngredient di) {
            if (di.type() == VanillaTypes.ITEM_STACK && di.value() instanceof ItemStack stack) {
                if (stack.isEmpty()) {
                    return ContentStack.empty();
                }
                int count = stack.getCount();
                if (stack.isComponentsPatchEmpty()) {
                    return ContentStack.fromContent(
                        CirrusTypes.Contents.itemStack,
                        stack.getItem(),
                        count > 0 ? count : 1L
                    );
                }
                return ContentStack.fromStack(CirrusTypes.Contents.itemStack, stack, count > 0 ? count : 1L);
            }
            if (di.type() == NeoForgeTypes.FLUID_STACK && di.value() instanceof FluidStack fluid) {
                if (fluid.isEmpty()) {
                    return ContentStack.empty();
                }
                long amt = fluid.getAmount();
                return ContentStack.fromStack(CirrusTypes.Contents.fluidStack, fluid, amt > 0L ? amt : 1000L);
            }
            StackType stackType = contentApi.findStackTypeForIngredientType((IIngredientType) di.type());
            if (stackType != null) {
                long amount = stackType.getAmount(di.value());
                return ContentStack.fromStack(stackType, di.value(), amount > 0L ? amount : stackType.quantity());
            }
            return ContentStack.empty();
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static @Nullable ContentValue<?> resolveDirectValue(ContentApi contentApi, DirectIngredient di) {
            var bridge = contentApi.findValueTypeBridge((IIngredientType) di.type());
            if (bridge == null) {
                return null;
            }
            return bridge.resolve(di.value());
        }

        private static @Nullable InputContent tryResolveDirectItemTag(
            List<DirectIngredient> rawIngredients,
            float chance
        ) {
            ArrayList<Item> items = new ArrayList<>(rawIngredients.size());
            long firstAmount = -1L;
            boolean allSameAmount = true;
            for (int i = 0; i < rawIngredients.size(); i++) {
                if (!(rawIngredients.get(i).value() instanceof ItemStack stack) || stack.isEmpty()) {
                    continue;
                }
                if (!stack.isComponentsPatchEmpty()) {
                    return null;
                }
                Item item = stack.getItem();
                if (item != Items.AIR) {
                    items.add(item);
                }
                int count = stack.getCount();
                long effAmount = count > 0 ? count : 1L;
                if (firstAmount < 0L) {
                    firstAmount = effAmount;
                } else if (effAmount != firstAmount) {
                    allSameAmount = false;
                }
            }
            if (items.isEmpty()) {
                return null;
            }
            TagKey<Item> tag = TagLookup.findTagMatchContents(CirrusTypes.Contents.itemTag, items);
            if (tag == null) {
                return null;
            }
            long amount = (allSameAmount && firstAmount > 0L) ? firstAmount : 1L;
            return InputContent.fromTag(CirrusTypes.Contents.itemTag, tag, amount, chance);
        }
    }

    private static final class NoOpIngredientAcceptor implements IIngredientAcceptor<NoOpIngredientAcceptor> {
        @Override
        public <I> NoOpIngredientAcceptor addIngredients(IIngredientType<I> ingredientType, List<I> ingredients) {
            return this;
        }

        @Override
        public <I> NoOpIngredientAcceptor addIngredient(IIngredientType<I> ingredientType, I ingredient) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addIngredientsUnsafe(List<?> ingredients) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addTypedIngredients(List<ITypedIngredient<?>> ingredients) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addOptionalTypedIngredients(List<Optional<ITypedIngredient<?>>> ingredients) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addFluidStack(Fluid fluid) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addFluidStack(Fluid fluid, long amount) {
            return this;
        }

        @Override
        public NoOpIngredientAcceptor addFluidStack(Fluid fluid, long amount, DataComponentPatch componentPatch) {
            return this;
        }
    }
}
