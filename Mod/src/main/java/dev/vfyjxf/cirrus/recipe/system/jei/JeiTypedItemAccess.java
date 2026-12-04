package dev.vfyjxf.cirrus.recipe.system.jei;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;

/**
 * Lock-free, allocation-minimizing accessor for JEI 1.21.1's {@code TypedItemStack} hierarchy
 * ({@code NormalizedTypedItem}, {@code NormalizedTypedItemStack}, {@code FullTypedItemStack}).
 *
 * <p>JEI's {@code TypedItemStack#getIngredient()} routes every call through a global Guava
 * {@code LoadingCache} configured with {@code concurrencyLevel(1)} and a 1-second TTL, which
 * serializes parallel catalog-capture and database-worker threads on a single lock and churns
 * temporary {@code ItemStack} + cache-entry allocations. Reading the immutable fields directly
 * preserves 100% identical semantics while avoiding the global lock completely; any unrecognized
 * {@code ITypedIngredient} implementation or reflection failure falls back to
 * {@link ITypedIngredient#getIngredient()}.
 */
public final class JeiTypedItemAccess {

    private static final String normalizedTypedItemName = "mezz.jei.common.ingredients.itemStacks.NormalizedTypedItem";
    private static final String normalizedTypedItemStackName = "mezz.jei.common.ingredients.itemStacks.NormalizedTypedItemStack";
    private static final String fullTypedItemStackName = "mezz.jei.common.ingredients.itemStacks.FullTypedItemStack";

    private static volatile @Nullable Class<?> normalizedTypedItemClass;
    private static volatile @Nullable PatchStackAccess normalizedTypedItemStackAccess;
    private static volatile @Nullable FullStackAccess fullTypedItemStackAccess;
    private static volatile boolean normalizedTypedItemStackFailed;
    private static volatile boolean fullTypedItemStackFailed;

    private JeiTypedItemAccess() {}

    /** Returns {@code true} if {@code ingredient} is handled by one of the lock-free JEI fast paths. */
    public static boolean isFastPathSupported(ITypedIngredient<?> ingredient) {
        if (isNormalizedTypedItem(ingredient)) {
            return true;
        }
        if (normalizedTypedItemStackAccess(ingredient) != null) {
            return true;
        }
        return fullTypedItemStackAccess(ingredient) != null;
    }

    /**
     * Returns {@code true} iff {@code ingredient} is a JEI {@code TypedItemStack} whose
     * {@code DataComponentPatch} is guaranteed empty (no per-stack components).
     */
    public static boolean isPlainTypedItem(ITypedIngredient<?> ingredient) {
        if (isNormalizedTypedItem(ingredient)) {
            return true;
        }
        PatchStackAccess normAccess = normalizedTypedItemStackAccess(ingredient);
        if (normAccess != null) {
            DataComponentPatch patch = normAccess.patch(ingredient);
            return patch != null && patch.isEmpty();
        }
        FullStackAccess fullAccess = fullTypedItemStackAccess(ingredient);
        if (fullAccess != null) {
            DataComponentPatch patch = fullAccess.patch(ingredient);
            return patch != null && patch.isEmpty();
        }
        return false;
    }

    /**
     * Extracts the effective positive item count without acquiring JEI's {@code TypedItemStack}
     * cache lock or constructing an {@code ItemStack}. Returns {@code -1L} if the stack is empty
     * (AIR item or non-positive count).
     */
    public static long effectiveItemCount(ITypedIngredient<ItemStack> typed) {
        if (isNormalizedTypedItem(typed)) {
            Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
            return (item == null || item == Items.AIR) ? -1L : 1L;
        }
        PatchStackAccess normAccess = normalizedTypedItemStackAccess(typed);
        if (normAccess != null) {
            Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
            return (item == null || item == Items.AIR) ? -1L : 1L;
        }
        FullStackAccess fullAccess = fullTypedItemStackAccess(typed);
        if (fullAccess != null) {
            Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
            if (item == null || item == Items.AIR) {
                return -1L;
            }
            int count = fullAccess.count(typed);
            return count > 0 ? count : -1L;
        }
        ItemStack stack = typed.getIngredient();
        if (stack == null || stack.isEmpty()) {
            return -1L;
        }
        int count = stack.getCount();
        return count > 0 ? count : 1L;
    }

    /**
     * Materializes an {@code ItemStack} directly from JEI's immutable {@code TypedItemStack}
     * fields (bypassing the single-segment Guava cache lock), or falls back to
     * {@link ITypedIngredient#getIngredient()}.
     */
    public static @Nullable ItemStack materializeUncached(ITypedIngredient<ItemStack> typed) {
        if (isNormalizedTypedItem(typed)) {
            Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
            if (item == null || item == Items.AIR) {
                return ItemStack.EMPTY;
            }
            return new ItemStack(item);
        }
        PatchStackAccess normAccess = normalizedTypedItemStackAccess(typed);
        if (normAccess != null) {
            ItemStack stack = normAccess.createStack(typed);
            if (stack != null) {
                return stack;
            }
        }
        FullStackAccess fullAccess = fullTypedItemStackAccess(typed);
        if (fullAccess != null) {
            ItemStack stack = fullAccess.createStack(typed, false);
            if (stack != null) {
                return stack;
            }
        }
        return typed.getIngredient();
    }

    /**
     * Converts a JEI {@code ITypedIngredient<ItemStack>} into a Cirrus {@link ContentStack}
     * without touching JEI's global {@code TypedItemStack} cache lock. Plain items (empty
     * {@code DataComponentPatch}) avoid allocating an {@code ItemStack} altogether.
     */
    public static ContentStack<Item, ItemStack> toItemContentStack(
        ITypedIngredient<ItemStack> typed,
        boolean unitAmount
    ) {
        if (isNormalizedTypedItem(typed)) {
            Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
            if (item == null || item == Items.AIR) {
                return ContentStack.empty();
            }
            return ContentStack.fromContent(CirrusTypes.Contents.itemStack, item, 1L);
        }
        PatchStackAccess normAccess = normalizedTypedItemStackAccess(typed);
        if (normAccess != null) {
            DataComponentPatch patch = normAccess.patch(typed);
            if (patch != null) {
                if (patch.isEmpty()) {
                    Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
                    if (item == null || item == Items.AIR) {
                        return ContentStack.empty();
                    }
                    return ContentStack.fromContent(CirrusTypes.Contents.itemStack, item, 1L);
                }
                ItemStack stack = normAccess.createStack(typed);
                if (stack != null) {
                    if (stack.isEmpty()) {
                        return ContentStack.empty();
                    }
                    return ContentStack.fromStack(CirrusTypes.Contents.itemStack, stack, 1L);
                }
            }
        }
        FullStackAccess fullAccess = fullTypedItemStackAccess(typed);
        if (fullAccess != null) {
            DataComponentPatch patch = fullAccess.patch(typed);
            if (patch != null) {
                int count = fullAccess.count(typed);
                if (count <= 0) {
                    return ContentStack.empty();
                }
                if (patch.isEmpty()) {
                    Item item = typed.getBaseIngredient(VanillaTypes.ITEM_STACK);
                    if (item == null || item == Items.AIR) {
                        return ContentStack.empty();
                    }
                    return ContentStack.fromContent(
                        CirrusTypes.Contents.itemStack,
                        item,
                        unitAmount ? 1L : count
                    );
                }
                ItemStack stack = fullAccess.createStack(typed, unitAmount);
                if (stack != null) {
                    if (stack.isEmpty()) {
                        return ContentStack.empty();
                    }
                    long amount = unitAmount ? 1L : count;
                    return ContentStack.fromStack(CirrusTypes.Contents.itemStack, stack, amount);
                }
            }
        }
        ItemStack stack = typed.getIngredient();
        if (stack == null || stack.isEmpty()) {
            return ContentStack.empty();
        }
        if (unitAmount && stack.getCount() != 1) {
            stack = stack.copyWithCount(1);
        }
        long amount = unitAmount ? 1L : (stack.getCount() > 0 ? stack.getCount() : 1L);
        return ContentStack.fromStack(CirrusTypes.Contents.itemStack, stack, amount);
    }

    private static boolean isNormalizedTypedItem(ITypedIngredient<?> ingredient) {
        Class<?> cls = ingredient.getClass();
        Class<?> cached = normalizedTypedItemClass;
        if (cached != null) {
            return cls == cached;
        }
        if (normalizedTypedItemName.equals(cls.getName())) {
            normalizedTypedItemClass = cls;
            return true;
        }
        return false;
    }

    private static @Nullable PatchStackAccess normalizedTypedItemStackAccess(ITypedIngredient<?> ingredient) {
        PatchStackAccess cached = normalizedTypedItemStackAccess;
        if (cached != null) {
            return ingredient.getClass() == cached.type ? cached : null;
        }
        if (normalizedTypedItemStackFailed) {
            return null;
        }
        Class<?> cls = ingredient.getClass();
        if (!normalizedTypedItemStackName.equals(cls.getName())) {
            return null;
        }
        synchronized (JeiTypedItemAccess.class) {
            if (normalizedTypedItemStackAccess != null) {
                return cls == normalizedTypedItemStackAccess.type ? normalizedTypedItemStackAccess : null;
            }
            if (normalizedTypedItemStackFailed) {
                return null;
            }
            try {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                Field holderField = cls.getDeclaredField("itemHolder");
                holderField.setAccessible(true);
                Field patchField = cls.getDeclaredField("dataComponentPatch");
                patchField.setAccessible(true);
                PatchStackAccess created = new PatchStackAccess(
                    cls,
                    lookup.unreflectGetter(holderField),
                    lookup.unreflectGetter(patchField)
                );
                normalizedTypedItemStackAccess = created;
                return created;
            } catch (Throwable ignored) {
                normalizedTypedItemStackFailed = true;
                return null;
            }
        }
    }

    private static @Nullable FullStackAccess fullTypedItemStackAccess(ITypedIngredient<?> ingredient) {
        FullStackAccess cached = fullTypedItemStackAccess;
        if (cached != null) {
            return ingredient.getClass() == cached.type ? cached : null;
        }
        if (fullTypedItemStackFailed) {
            return null;
        }
        Class<?> cls = ingredient.getClass();
        if (!fullTypedItemStackName.equals(cls.getName())) {
            return null;
        }
        synchronized (JeiTypedItemAccess.class) {
            if (fullTypedItemStackAccess != null) {
                return cls == fullTypedItemStackAccess.type ? fullTypedItemStackAccess : null;
            }
            if (fullTypedItemStackFailed) {
                return null;
            }
            try {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                Field holderField = cls.getDeclaredField("itemHolder");
                holderField.setAccessible(true);
                Field patchField = cls.getDeclaredField("dataComponentPatch");
                patchField.setAccessible(true);
                Field countField = cls.getDeclaredField("count");
                countField.setAccessible(true);
                FullStackAccess created = new FullStackAccess(
                    cls,
                    lookup.unreflectGetter(holderField),
                    lookup.unreflectGetter(patchField),
                    lookup.unreflectGetter(countField)
                );
                fullTypedItemStackAccess = created;
                return created;
            } catch (Throwable ignored) {
                fullTypedItemStackFailed = true;
                return null;
            }
        }
    }

    private record PatchStackAccess(
        Class<?> type,
        MethodHandle holderGetter,
        MethodHandle patchGetter
    ) {
        @Nullable
        DataComponentPatch patch(Object target) {
            try {
                return (DataComponentPatch) patchGetter.invoke(target);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @SuppressWarnings("unchecked")
        @Nullable
        ItemStack createStack(Object target) {
            try {
                Holder<Item> holder = (Holder<Item>) holderGetter.invoke(target);
                DataComponentPatch patch = (DataComponentPatch) patchGetter.invoke(target);
                if (holder == null || patch == null) {
                    return null;
                }
                return new ItemStack(holder, 1, patch);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private record FullStackAccess(
        Class<?> type,
        MethodHandle holderGetter,
        MethodHandle patchGetter,
        MethodHandle countGetter
    ) {
        @Nullable
        DataComponentPatch patch(Object target) {
            try {
                return (DataComponentPatch) patchGetter.invoke(target);
            } catch (Throwable ignored) {
                return null;
            }
        }

        int count(Object target) {
            try {
                return (int) countGetter.invoke(target);
            } catch (Throwable ignored) {
                return -1;
            }
        }

        @SuppressWarnings("unchecked")
        @Nullable
        ItemStack createStack(Object target, boolean unitAmount) {
            try {
                Holder<Item> holder = (Holder<Item>) holderGetter.invoke(target);
                DataComponentPatch patch = (DataComponentPatch) patchGetter.invoke(target);
                int count = (int) countGetter.invoke(target);
                if (holder == null || patch == null) {
                    return null;
                }
                return new ItemStack(holder, unitAmount ? 1 : count, patch);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
