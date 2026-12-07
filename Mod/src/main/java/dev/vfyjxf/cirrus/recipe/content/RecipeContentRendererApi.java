package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.recipe.content.complex.FallbackComplexRenderer;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@ApiStatus.Internal
public final class RecipeContentRendererApi {

    private static @Nullable RecipeContentRendererApi instance;

    public static RecipeContentRendererApi instance() {
        RecipeContentRendererApi current = instance;
        if (current == null) {
            throw new IllegalStateException("RecipeContentRendererApi is not initialized");
        }
        return current;
    }

    public static void attach(RecipeContentRendererApi api) {
        instance = Checks.checkNotNull(api, "api");
    }

    private final Map<RecipeContentType<?>, RecipeContentRenderer<?>> renderers;
    private final Map<Class<? extends ComplexContent>, ComplexContentRenderer<?>> complexRenderers;
    private final ComplexContentRenderer<ComplexContent> fallbackComplexRenderer;
    private final ConcurrentHashMap<Class<?>, ComplexContentRenderer<?>> resolvedComplexCache = new ConcurrentHashMap<>();

    public RecipeContentRendererApi(RecipeContentRendererRegistryBuilder builder) {
        this.renderers = new HashMap<>(builder.renderers);
        this.complexRenderers = new HashMap<>(builder.complexRenderers);
        this.fallbackComplexRenderer = builder.fallbackComplexRenderer != null
                ? builder.fallbackComplexRenderer
                : FallbackComplexRenderer.instance;
    }

    @SuppressWarnings("unchecked")
    public <C extends RecipeContent> RecipeContentRenderer<C> getRenderer(RecipeContentType<C> type) {
        Checks.checkNotNull(type, "type");
        RecipeContentRenderer<C> renderer = (RecipeContentRenderer<C>) renderers.get(type);
        if (renderer == null) {
            throw new IllegalStateException("No recipe content renderer found for type: " + type.typeId());
        }
        return renderer;
    }

    @SuppressWarnings("unchecked")
    public <C extends ComplexContent> ComplexContentRenderer<C> getComplexRenderer(C content) {
        Checks.checkNotNull(content, "content");
        return (ComplexContentRenderer<C>) resolvedComplexCache
                .computeIfAbsent(content.getClass(), this::lookupComplexRenderer);
    }

    private ComplexContentRenderer<?> lookupComplexRenderer(Class<?> concreteType) {
        ComplexContentRenderer<?> exact = complexRenderers.get(concreteType);
        if (exact != null) {
            return exact;
        }
        Class<?> current = concreteType.getSuperclass();
        while (current != null && ComplexContent.class.isAssignableFrom(current)) {
            ComplexContentRenderer<?> found = complexRenderers.get(current);
            if (found != null) {
                return found;
            }
            current = current.getSuperclass();
        }
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
        HashSet<Class<?>> visited = new HashSet<>();
        for (Class<?> cursor = concreteType; cursor != null && ComplexContent.class.isAssignableFrom(cursor); cursor = cursor.getSuperclass()) {
            for (Class<?> iface : cursor.getInterfaces()) {
                if (ComplexContent.class.isAssignableFrom(iface) && visited.add(iface)) {
                    queue.add(iface);
                }
            }
        }
        while (!queue.isEmpty()) {
            Class<?> iface = queue.poll();
            ComplexContentRenderer<?> found = complexRenderers.get(iface);
            if (found != null) {
                return found;
            }
            for (Class<?> parent : iface.getInterfaces()) {
                if (ComplexContent.class.isAssignableFrom(parent) && visited.add(parent)) {
                    queue.add(parent);
                }
            }
        }
        return fallbackComplexRenderer;
    }
}
