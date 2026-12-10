package dev.vfyjxf.cirrus.api.recipe.projection;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable, lock-free snapshot of user-configured content-level (item / tag) and recipe/slot-level
 * {@link ProjectionRuleOverride}s supplied via {@link ExecutionContext} to the projection pipeline.
 */
public record ProjectionOverrideSnapshot(
    Map<ResourceLocation, ProjectionRuleOverride> itemOverrides,
    Map<ResourceLocation, ProjectionRuleOverride> tagOverrides,
    Map<String, Map<String, ProjectionRuleOverride>> recipeOverrides
) {

    public static final String recipeWideKey = "$recipe";

    private static final ProjectionOverrideSnapshot emptyInstance = new ProjectionOverrideSnapshot(
        Map.of(),
        Map.of(),
        Map.of()
    );

    public ProjectionOverrideSnapshot {
        itemOverrides = itemOverrides == null || itemOverrides.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(itemOverrides));
        tagOverrides = tagOverrides == null || tagOverrides.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(tagOverrides));
        if (recipeOverrides == null || recipeOverrides.isEmpty()) {
            recipeOverrides = Map.of();
        } else {
            Map<String, Map<String, ProjectionRuleOverride>> copy = new LinkedHashMap<>(recipeOverrides.size());
            for (Map.Entry<String, Map<String, ProjectionRuleOverride>> entry : recipeOverrides.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    copy.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
                }
            }
            recipeOverrides = Collections.unmodifiableMap(copy);
        }
    }

    public static ProjectionOverrideSnapshot empty() {
        return emptyInstance;
    }

    public boolean isEmpty() {
        return itemOverrides.isEmpty() && tagOverrides.isEmpty() && recipeOverrides.isEmpty();
    }

    public @Nullable ProjectionRuleOverride findRecipeWide(@Nullable Namespace systemId, @Nullable ResourceLocation recipeId) {
        return findRecipeSlot(systemId, recipeId, recipeWideKey);
    }

    public @Nullable ProjectionRuleOverride findRecipeSlot(
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId,
        String slotKey
    ) {
        if (systemId == null || recipeId == null || recipeOverrides.isEmpty()) {
            return null;
        }
        Map<String, ProjectionRuleOverride> slots = recipeOverrides.get(systemId + "#" + recipeId);
        return slots == null ? null : slots.get(slotKey);
    }

    public @Nullable ProjectionRuleOverride findItem(@Nullable ResourceLocation itemId) {
        return itemId == null ? null : itemOverrides.get(itemId);
    }

    public @Nullable ProjectionRuleOverride findTag(@Nullable ResourceLocation tagId) {
        return tagId == null ? null : tagOverrides.get(tagId);
    }

    public Map<String, ProjectionRuleOverride> recipeSlotMap(
        @Nullable Namespace systemId,
        @Nullable ResourceLocation recipeId
    ) {
        if (systemId == null || recipeId == null) {
            return Map.of();
        }
        Map<String, ProjectionRuleOverride> slots = recipeOverrides.get(systemId + "#" + recipeId);
        return slots == null ? Map.of() : slots;
    }
}
