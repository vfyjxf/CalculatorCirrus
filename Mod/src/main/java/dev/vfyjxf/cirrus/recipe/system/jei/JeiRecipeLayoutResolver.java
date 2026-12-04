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
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.IIngredientTypeWithSubtypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.ISubtypeManager;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.list.MutableList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public final class JeiRecipeLayoutResolver {
    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Database");
    private static final Set<LayoutIgnoreClassKey> ignoredLayoutClasses = ConcurrentHashMap.newKeySet();
    private static final Set<LayoutIgnoreRecipeKey> ignoredLayoutRecipes = ConcurrentHashMap.newKeySet();
    private static final Object nullViewSentinel = new Object();
    private static volatile @Nullable ManagerViewCache activeViewCache;
    private static volatile @Nullable SubtypeManagerCache activeSubtypeCache;

    private JeiRecipeLayoutResolver() {}

    public static void clearIgnoredLayouts() {
        ignoredLayoutClasses.clear();
        ignoredLayoutRecipes.clear();
        activeViewCache = null;
        activeSubtypeCache = null;
    }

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
        var recipeLayout = manager.createRecipeLayoutDrawable(category, recipe, focusFactory.getEmptyFocusGroup());
        if (recipeLayout.isEmpty()) {
            return null;
        }

        List<InputContent> inputs = new ArrayList<>();
        List<OutputContent> outputs = new ArrayList<>();
        var contentApi = ContentApi.instance();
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
        if (JeiTypedItemAccess.isPlainTypedItem(ingredient)) {
            return resolvePlainItemMatchStrategy(
                subtypeManager,
                ((ITypedIngredient<ItemStack>) ingredient).getBaseIngredient(VanillaTypes.ITEM_STACK)
            );
        }
        var type = ingredient.getType();
        if (type == VanillaTypes.ITEM_STACK) {
            ItemStack stack = JeiTypedItemAccess.materializeUncached((ITypedIngredient<ItemStack>) ingredient);
            return stack != null && subtypeManager.hasSubtypes(VanillaTypes.ITEM_STACK, stack)
                    ? MatchStrategy.identityAndComponent
                    : MatchStrategy.identity;
        }
        if (type instanceof IIngredientTypeWithSubtypes<?, ?>) {
            return subtypeManager.hasSubtypes((IIngredientTypeWithSubtypes) type, ingredient.getIngredient())
                    ? MatchStrategy.identityAndComponent
                    : MatchStrategy.identity;
        }
        return MatchStrategy.identityAndComponent;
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

    @SuppressWarnings("unchecked")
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
            ContentStack<?, ?> stack;
            MatchStrategy strategy;
            if (first.getType() == VanillaTypes.ITEM_STACK && !JeiTypedItemAccess.isPlainTypedItem(first)) {
                ItemStack rawStack = JeiTypedItemAccess.materializeUncached((ITypedIngredient<ItemStack>) first);
                ISubtypeManager subtypeManager = CirrusJeiPlugin.subtypeManagerOrNull();
                if (subtypeManager == null) {
                    strategy = MatchStrategy.identityAndComponent;
                } else {
                    strategy = rawStack != null && subtypeManager.hasSubtypes(VanillaTypes.ITEM_STACK, rawStack)
                            ? MatchStrategy.identityAndComponent
                            : MatchStrategy.identity;
                }
                if (rawStack == null || rawStack.isEmpty()) {
                    stack = ContentStack.empty();
                } else {
                    long amount = rawStack.getCount() > 0 ? rawStack.getCount() : 1L;
                    stack = ContentStack.fromStack(CirrusTypes.Contents.itemStack, rawStack, amount);
                }
            } else {
                strategy = resolveMatchStrategy(first);
                stack = resolveIngredient(contentApi, first);
            }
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
    @SuppressWarnings("unchecked")
    private static void addOutputs(
        List<OutputContent> out,
        ContentApi contentApi,
        Stream<? extends ITypedIngredient<?>> ingredients
    ) {
        Iterator<? extends ITypedIngredient<?>> it = ingredients.iterator();
        while (it.hasNext()) {
            ITypedIngredient<?> ingredient = it.next();
            ContentStack<?, ?> stack;
            MatchStrategy strategy;
            if (ingredient.getType() == VanillaTypes.ITEM_STACK && !JeiTypedItemAccess.isPlainTypedItem(ingredient)) {
                ItemStack rawStack = JeiTypedItemAccess.materializeUncached((ITypedIngredient<ItemStack>) ingredient);
                ISubtypeManager subtypeManager = CirrusJeiPlugin.subtypeManagerOrNull();
                if (subtypeManager == null) {
                    strategy = MatchStrategy.identityAndComponent;
                } else {
                    strategy = rawStack != null && subtypeManager.hasSubtypes(VanillaTypes.ITEM_STACK, rawStack)
                            ? MatchStrategy.identityAndComponent
                            : MatchStrategy.identity;
                }
                if (rawStack == null || rawStack.isEmpty()) {
                    stack = ContentStack.empty();
                } else {
                    long amount = rawStack.getCount() > 0 ? rawStack.getCount() : 1L;
                    stack = ContentStack.fromStack(CirrusTypes.Contents.itemStack, rawStack, amount);
                }
            } else {
                strategy = resolveMatchStrategy(ingredient);
                stack = resolveIngredient(contentApi, ingredient);
            }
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
        if (ingredient.getType() == VanillaTypes.ITEM_STACK) {
            return (ContentStack<?, I>) JeiTypedItemAccess.toItemContentStack(
                (ITypedIngredient<ItemStack>) ingredient,
                false
            );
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
                long effAmount = JeiTypedItemAccess.effectiveItemCount(typed);
                if (effAmount > 0L) {
                    if (firstAmount < 0L) {
                        firstAmount = effAmount;
                    } else if (effAmount != firstAmount) {
                        allSameAmount = false;
                    }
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
}
