package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;

/**
 * Shared helpers for matching JEI fallback recipe systems ({@code jei:category/<mod>/<category>})
 * and inspecting raw recipe records inside mod integrations.
 */
public final class JeiCategoryNamespaces {

    private static final Namespace jeiCategoryRoot = Namespace.of("jei", "category");

    private JeiCategoryNamespaces() {}

    public static Namespace jeiCategory(String modId, String categoryPath) {
        return jeiCategoryRoot.resolve(modId).resolve(categoryPath);
    }

    public static void markMirrorDuplicate(RecipeSystemTagRegister register, String modId, String... categoryPaths) {
        for (String categoryPath : categoryPaths) {
            register.registerSystemTagEntry(RecipeSystemTags.mirrorDuplicate, jeiCategory(modId, categoryPath));
        }
    }

    public static Namespace modFolderTag(String modId) {
        return RecipeSystemTags.folder("jei", modId);
    }

    public static boolean isModJeiCategory(Namespace systemId, String modId) {
        if (systemId == null || !"jei".equals(systemId.root())) {
            return false;
        }
        return systemId.path().startsWith("category/" + modId + "/");
    }

    public static boolean hasInputMatching(RawRecipeRecord record, String displayId) {
        for (RawIngredientSlot slot : record.inputs()) {
            for (ComponentStackKey cand : slot.candidates()) {
                if (displayId.equals(cand.displayId())) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean hasInputContaining(RawRecipeRecord record, String substring) {
        for (RawIngredientSlot slot : record.inputs()) {
            for (ComponentStackKey cand : slot.candidates()) {
                if (cand.displayId().contains(substring)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean hasOutputMatching(RawRecipeRecord record, String displayId) {
        for (RawOutputSlot slot : record.outputs()) {
            if (displayId.equals(slot.resource().displayId())) {
                return true;
            }
        }
        return false;
    }
}
