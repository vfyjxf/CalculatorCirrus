package dev.vfyjxf.cirrus.recipe;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import mezz.jei.api.recipe.RecipeType;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeApiDynamicJeiSyncTest {

    @Test
    void syncDynamicSystemsMergesLateJeiCategoriesWithoutOverwritingNativeSystems() {
        RecipeApiImpl previous = (RecipeApiImpl) RecipeApiImpl.instance();
        try {
            RecipeType<Object> vanillaType = RecipeType.create("minecraft", "crafting", Object.class);
            RecipeType<Object> createMech = RecipeType.create("create", "mechanical_crafting", Object.class);
            RecipeType<Object> mekInfuse = RecipeType.create("mekanism", "metallurgic_infusing", Object.class);

            RecipeSystem<?> initialVanilla = JeiCategoryRecipeSystem.create(vanillaType);
            RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
            builder.registerSystem(initialVanilla);
            RecipeApiImpl.attach(new RecipeApiImpl(builder));
            long epochBefore = RecipeApiImpl.attachEpoch();

            RecipeSystem<?> createSys = JeiCategoryRecipeSystem.create(createMech);
            RecipeSystem<?> mekSys = JeiCategoryRecipeSystem.create(mekInfuse);
            RecipeSystem<?> duplicateVanilla = JeiCategoryRecipeSystem.create(vanillaType);

            int added = RecipeApiImpl.syncDynamicSystems(
                Map.of(
                    initialVanilla.systemId(),
                    duplicateVanilla,
                    createSys.systemId(),
                    createSys,
                    mekSys.systemId(),
                    mekSys
                ),
                Map.of(
                    createSys.systemId(),
                    Set.of(RecipeSystemTags.jeiFallback, RecipeSystemTags.folder("jei", "create")),
                    mekSys.systemId(),
                    Set.of(RecipeSystemTags.jeiFallback, RecipeSystemTags.folder("jei", "mekanism"))
                ),
                Map.of(
                    createSys.systemId(),
                    Set.of(createMech),
                    mekSys.systemId(),
                    Set.of(mekInfuse)
                )
            );

            assertEquals(2, added);
            assertTrue(RecipeApiImpl.attachEpoch() > epochBefore);

            var api = RecipeApiImpl.instance();
            assertNotNull(api);
            assertSame(initialVanilla, api.findSystem(initialVanilla.systemId()), "Existing system must not be overwritten");
            assertSame(createSys, api.findSystem(createSys.systemId()));
            assertSame(mekSys, api.findSystem(mekSys.systemId()));
            assertTrue(api.getSystemTags(createSys.systemId()).contains(RecipeSystemTags.jeiFallback));
            assertTrue(api.getSystemTags(createSys.systemId()).contains(RecipeSystemTags.folder("jei", "create")));
            assertTrue(api.getTaggedSystems(RecipeSystemTags.jeiFallback).contains(createSys));
            assertTrue(api.getJeiRecipeTypeForSystem(createSys.systemId()).contains(createMech));

            // Idempotent second call must return 0 and not bump attachEpoch.
            long epochAfterFirst = RecipeApiImpl.attachEpoch();
            int addedAgain = RecipeApiImpl.syncDynamicSystems(
                Map.of(createSys.systemId(), createSys, mekSys.systemId(), mekSys),
                Map.of(
                    createSys.systemId(),
                    Set.of(RecipeSystemTags.jeiFallback, RecipeSystemTags.folder("jei", "create")),
                    mekSys.systemId(),
                    Set.of(RecipeSystemTags.jeiFallback, RecipeSystemTags.folder("jei", "mekanism"))
                ),
                Map.of(createSys.systemId(), Set.of(createMech), mekSys.systemId(), Set.of(mekInfuse))
            );
            assertEquals(0, addedAgain);
            assertEquals(epochAfterFirst, RecipeApiImpl.attachEpoch());
        } finally {
            if (previous != null) {
                RecipeApiImpl.attach(previous);
            }
        }
    }
}
