package dev.vfyjxf.cirrus.internal.integration.jei;

import dev.vfyjxf.cirrus.CirrusConstants;
import dev.vfyjxf.cirrus.api.plugin.CirrusPlugin;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.JeiRecipeTypeBridgeRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.recipe.RecipeType;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class JeiFallbackRecipeSystemPlugin implements CirrusPlugin {
    public static final Namespace id = Namespace.of(CirrusConstants.modId, "jei_fallback_recipe_systems");
    private static final List<RecipeType<?>> defaultRecipeTypes = List.of(
        RecipeTypes.CRAFTING,
        RecipeTypes.SMELTING,
        RecipeTypes.BLASTING,
        RecipeTypes.SMOKING,
        RecipeTypes.CAMPFIRE_COOKING,
        RecipeTypes.FUELING,
        RecipeTypes.STONECUTTING,
        RecipeTypes.SMITHING,
        RecipeTypes.BREWING,
        RecipeTypes.ANVIL,
        RecipeTypes.GRINDSTONE,
        RecipeTypes.COMPOSTING
    );

    private static final Set<RecipeType<?>> nativeVanillaMirrors = Set.copyOf(defaultRecipeTypes);

    @Override
    public Namespace pluginId() {
        return id;
    }

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        recipeTypes().stream().map(JeiCategoryRecipeSystem::create).forEach(register::registerSystem);
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        for (RecipeType<?> recipeType : recipeTypes()) {
            Namespace systemId = JeiCategoryRecipeSystem.systemId(recipeType);
            register.registerSystemTagEntry(RecipeSystemTags.jeiFallback, systemId);
            register.registerSystemTagEntry(
                RecipeSystemTags.folder("jei", recipeType.getUid().getNamespace()),
                systemId
            );
            if (nativeVanillaMirrors.contains(recipeType)) {
                register.registerSystemTagEntry(RecipeSystemTags.mirrorDuplicate, systemId);
            }
            if (RecipeTypes.FUELING.equals(recipeType) || RecipeTypes.ANVIL.equals(recipeType)) {
                register.registerSystemTagEntry(RecipeSystemTags.displayOnly, systemId);
            }
        }
    }

    @Override
    public void registerJeiRecipeTypeBridge(JeiRecipeTypeBridgeRegister register) {
        recipeTypes().forEach(
            recipeType -> register.registerRecipeTypeForSystem(JeiCategoryRecipeSystem.systemId(recipeType), recipeType)
        );
    }

    private static Collection<RecipeType<?>> recipeTypes() {
        LinkedHashMap<Namespace, RecipeType<?>> out = new LinkedHashMap<>();
        for (RecipeType<?> recipeType : defaultRecipeTypes) {
            if (JeiRecipeCategoryFilter.include(recipeType)) {
                out.put(JeiCategoryRecipeSystem.systemId(recipeType), recipeType);
            }
        }
        for (RecipeSystem<?> sys : CirrusJeiPlugin.recipeSystems()) {
            if (sys instanceof JeiCategoryRecipeSystem<?> jeiSys && JeiRecipeCategoryFilter.include(jeiSys.recipeType())) {
                out.putIfAbsent(sys.systemId(), jeiSys.recipeType());
            }
        }
        for (RecipeType<?> recipeType : CirrusJeiPlugin.knownRecipeTypes()) {
            if (JeiRecipeCategoryFilter.include(recipeType)) {
                out.putIfAbsent(JeiCategoryRecipeSystem.systemId(recipeType), recipeType);
            }
        }
        return out.values();
    }

    /**
     * Merges all currently known JEI category recipe systems (including pack/mod categories
     * discovered in {@code onRuntimeAvailable}) into the attached {@link RecipeApiImpl}.
     */
    public static int syncIntoAttachedRecipeApi() {
        LinkedHashMap<Namespace, RecipeSystem<?>> extraSystems = new LinkedHashMap<>();
        LinkedHashMap<Namespace, Set<Namespace>> extraTags = new LinkedHashMap<>();
        LinkedHashMap<Namespace, Set<RecipeType<?>>> extraBridges = new LinkedHashMap<>();

        for (RecipeSystem<?> sys : CirrusJeiPlugin.recipeSystems()) {
            if (sys instanceof JeiCategoryRecipeSystem<?> jeiSys) {
                addSystemRecord(jeiSys.recipeType(), jeiSys, extraSystems, extraTags, extraBridges);
            }
        }
        for (RecipeType<?> recipeType : recipeTypes()) {
            Namespace sysId = JeiCategoryRecipeSystem.systemId(recipeType);
            if (!extraSystems.containsKey(sysId)) {
                addSystemRecord(recipeType, JeiCategoryRecipeSystem.create(recipeType), extraSystems, extraTags, extraBridges);
            }
        }
        return RecipeApiImpl.syncDynamicSystems(extraSystems, extraTags, extraBridges);
    }

    private static void addSystemRecord(
        RecipeType<?> recipeType,
        RecipeSystem<?> system,
        LinkedHashMap<Namespace, RecipeSystem<?>> extraSystems,
        LinkedHashMap<Namespace, Set<Namespace>> extraTags,
        LinkedHashMap<Namespace, Set<RecipeType<?>>> extraBridges
    ) {
        if (!JeiRecipeCategoryFilter.include(recipeType)) {
            return;
        }
        Namespace systemId = system.systemId();
        extraSystems.putIfAbsent(systemId, system);
        LinkedHashSet<Namespace> tags = new LinkedHashSet<>();
        tags.add(RecipeSystemTags.jeiFallback);
        tags.add(RecipeSystemTags.folder("jei", recipeType.getUid().getNamespace()));
        if (nativeVanillaMirrors.contains(recipeType)) {
            tags.add(RecipeSystemTags.mirrorDuplicate);
        }
        if (RecipeTypes.FUELING.equals(recipeType) || RecipeTypes.ANVIL.equals(recipeType)) {
            tags.add(RecipeSystemTags.displayOnly);
        }
        extraTags.put(systemId, tags);
        extraBridges.put(systemId, Set.of(recipeType));
    }
}
