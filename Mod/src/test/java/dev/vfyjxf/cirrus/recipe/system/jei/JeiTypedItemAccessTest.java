package dev.vfyjxf.cirrus.recipe.system.jei;

import mezz.jei.api.ingredients.ITypedIngredient;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JeiTypedItemAccessTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        Bootstrap.bootStrap();
    }

    @SuppressWarnings("unchecked")
    private static ITypedIngredient<ItemStack> createRealJeiTypedItemStack(ItemStack stack) throws Exception {
        Class<?> typedClass = Class.forName("mezz.jei.common.ingredients.itemStacks.TypedItemStack");
        Method create = typedClass.getMethod("create", ItemStack.class);
        return (ITypedIngredient<ItemStack>) create.invoke(null, stack);
    }

    @Test
    void fastPathHitsAllThreeRealJeiTypedItemStackSubclassesAndMatchesLosslessly() throws Exception {
        // 1. NormalizedTypedItem (count == 1, empty DataComponentPatch)
        ITypedIngredient<ItemStack> plainSingle = createRealJeiTypedItemStack(new ItemStack(Items.DIAMOND, 1));
        assertEquals(
            "mezz.jei.common.ingredients.itemStacks.NormalizedTypedItem",
            plainSingle.getClass().getName()
        );
        assertTrue(JeiTypedItemAccess.isFastPathSupported(plainSingle));
        assertTrue(JeiTypedItemAccess.isPlainTypedItem(plainSingle));
        assertEquals(1L, JeiTypedItemAccess.effectiveItemCount(plainSingle));
        ItemStack matPlainSingle = JeiTypedItemAccess.materializeUncached(plainSingle);
        assertNotNull(matPlainSingle);
        assertTrue(ItemStack.isSameItemSameComponents(plainSingle.getIngredient(), matPlainSingle));
        assertEquals(1, matPlainSingle.getCount());

        // 2. NormalizedTypedItemStack (count == 1, non-empty DataComponentPatch)
        ItemStack patchedSingleStack = new ItemStack(Items.DIAMOND, 1);
        patchedSingleStack.set(DataComponents.CUSTOM_NAME, Component.literal("Special"));
        ITypedIngredient<ItemStack> patchedSingle = createRealJeiTypedItemStack(patchedSingleStack);
        assertEquals(
            "mezz.jei.common.ingredients.itemStacks.NormalizedTypedItemStack",
            patchedSingle.getClass().getName()
        );
        assertTrue(JeiTypedItemAccess.isFastPathSupported(patchedSingle));
        assertFalse(JeiTypedItemAccess.isPlainTypedItem(patchedSingle));
        assertEquals(1L, JeiTypedItemAccess.effectiveItemCount(patchedSingle));
        ItemStack matPatchedSingle = JeiTypedItemAccess.materializeUncached(patchedSingle);
        assertNotNull(matPatchedSingle);
        assertTrue(ItemStack.isSameItemSameComponents(patchedSingle.getIngredient(), matPatchedSingle));
        assertEquals(1, matPatchedSingle.getCount());

        // 3. FullTypedItemStack (count > 1, empty DataComponentPatch)
        ITypedIngredient<ItemStack> plainMulti = createRealJeiTypedItemStack(new ItemStack(Items.IRON_INGOT, 16));
        assertEquals(
            "mezz.jei.common.ingredients.itemStacks.FullTypedItemStack",
            plainMulti.getClass().getName()
        );
        assertTrue(JeiTypedItemAccess.isFastPathSupported(plainMulti));
        assertTrue(JeiTypedItemAccess.isPlainTypedItem(plainMulti));
        assertEquals(16L, JeiTypedItemAccess.effectiveItemCount(plainMulti));
        ItemStack matPlainMulti = JeiTypedItemAccess.materializeUncached(plainMulti);
        assertNotNull(matPlainMulti);
        assertTrue(ItemStack.isSameItemSameComponents(plainMulti.getIngredient(), matPlainMulti));
        assertEquals(16, matPlainMulti.getCount());

        // 4. FullTypedItemStack (count > 1, non-empty DataComponentPatch)
        ItemStack patchedMultiStack = new ItemStack(Items.GOLD_INGOT, 8);
        patchedMultiStack.applyComponents(
            DataComponentPatch.builder()
                    .set(DataComponents.CUSTOM_NAME, Component.literal("Refined"))
                    .build()
        );
        ITypedIngredient<ItemStack> patchedMulti = createRealJeiTypedItemStack(patchedMultiStack);
        assertEquals(
            "mezz.jei.common.ingredients.itemStacks.FullTypedItemStack",
            patchedMulti.getClass().getName()
        );
        assertTrue(JeiTypedItemAccess.isFastPathSupported(patchedMulti));
        assertFalse(JeiTypedItemAccess.isPlainTypedItem(patchedMulti));
        assertEquals(8L, JeiTypedItemAccess.effectiveItemCount(patchedMulti));
        ItemStack matPatchedMulti = JeiTypedItemAccess.materializeUncached(patchedMulti);
        assertNotNull(matPatchedMulti);
        assertTrue(ItemStack.isSameItemSameComponents(patchedMulti.getIngredient(), matPatchedMulti));
        assertEquals(8, matPatchedMulti.getCount());
    }
}
