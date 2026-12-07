package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.ValueType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.content.ui.BuiltinContentPresentations;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime IoC registry for {@link PresentationGroup}, {@link ContentTypePresentation},
 * {@link ValueTypePresentation}, and {@link RecipeContentPresentation} (both top-level
 * {@link dev.vfyjxf.cirrus.api.recipe.RecipeContentType}s and specific {@link ComplexContent}
 * subtypes).
 *
 * <p>Populated from {@link dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin#registerContentPresentation}
 * with complete headless built-in defaults and deterministic fallback derivation for unregistered
 * third-party {@link ContentType}s and {@link ComplexContent}s.
 */
public final class ContentPresentationRegistry {

    private static final int[] derivedPalette = {
            0xFF8FD4B6,
            0xFFD8B87E,
            0xFFD496A7,
            0xFF9EC98B,
            0xFF89C5D8,
            0xFFC9A6DF,
            0xFFE0A98A,
            0xFF9EB4E0
    };

    private static final ThreadLocal<Boolean> resolvingFallbackRenderer = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static volatile ContentPresentationRegistry instance = createBuiltinDefault();

    private final Map<Namespace, PresentationGroup> groups;
    private final Map<Namespace, ContentTypePresentation<?>> contentTypePresentations;
    private final Map<Namespace, ValueTypePresentation<?>> valueTypePresentations;
    private final ValueTypePresentation<?> fallbackValuePresentation;
    private final Map<Namespace, RecipeContentPresentation<?>> recipeContentPresentations;
    private final Map<Class<? extends ComplexContent>, RecipeContentPresentation<?>> complexPresentations;
    private final RecipeContentPresentation<ComplexContent> fallbackComplexPresentation;
    private final ConcurrentHashMap<Namespace, PresentationGroup> derivedGroups = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, RecipeContentPresentation<?>> resolvedComplexCache = new ConcurrentHashMap<>();

    public ContentPresentationRegistry(
        Map<Namespace, PresentationGroup> groups,
        Map<Namespace, ContentTypePresentation<?>> contentTypePresentations,
        Map<Namespace, ValueTypePresentation<?>> valueTypePresentations,
        @Nullable ValueTypePresentation<?> fallbackValuePresentation
    ) {
        this(
            groups,
            contentTypePresentations,
            valueTypePresentations,
            fallbackValuePresentation,
            BuiltinContentPresentations.defaultRecipeContentPresentations(),
            BuiltinContentPresentations.defaultComplexPresentations(),
            BuiltinContentPresentations.fallbackComplex()
        );
    }

    public ContentPresentationRegistry(
        Map<Namespace, PresentationGroup> groups,
        Map<Namespace, ContentTypePresentation<?>> contentTypePresentations,
        Map<Namespace, ValueTypePresentation<?>> valueTypePresentations,
        @Nullable ValueTypePresentation<?> fallbackValuePresentation,
        Map<Namespace, RecipeContentPresentation<?>> recipeContentPresentations,
        Map<Class<? extends ComplexContent>, RecipeContentPresentation<?>> complexPresentations,
        @Nullable RecipeContentPresentation<ComplexContent> fallbackComplexPresentation
    ) {
        LinkedHashMap<Namespace, PresentationGroup> mergedGroups = new LinkedHashMap<>();
        mergedGroups.put(PresentationGroups.item.id(), PresentationGroups.item);
        mergedGroups.put(PresentationGroups.fluid.id(), PresentationGroups.fluid);
        mergedGroups.put(PresentationGroups.mixed.id(), PresentationGroups.mixed);
        mergedGroups.put(PresentationGroups.catalyst.id(), PresentationGroups.catalyst);
        mergedGroups.put(PresentationGroups.value.id(), PresentationGroups.value);
        mergedGroups.put(PresentationGroups.unknown.id(), PresentationGroups.unknown);
        mergedGroups.putAll(groups);
        this.groups = mergedGroups;

        this.contentTypePresentations = new LinkedHashMap<>(contentTypePresentations);
        this.valueTypePresentations = new LinkedHashMap<>(valueTypePresentations);
        this.fallbackValuePresentation = fallbackValuePresentation != null
                ? fallbackValuePresentation
                : defaultValueFallback();

        LinkedHashMap<Namespace, RecipeContentPresentation<?>> mergedRecipe = new LinkedHashMap<>(
            BuiltinContentPresentations.defaultRecipeContentPresentations()
        );
        mergedRecipe.putAll(recipeContentPresentations);
        this.recipeContentPresentations = mergedRecipe;

        LinkedHashMap<Class<? extends ComplexContent>, RecipeContentPresentation<?>> mergedComplex = new LinkedHashMap<>(
            BuiltinContentPresentations.defaultComplexPresentations()
        );
        mergedComplex.putAll(complexPresentations);
        this.complexPresentations = mergedComplex;

        this.fallbackComplexPresentation = fallbackComplexPresentation != null
                ? fallbackComplexPresentation
                : BuiltinContentPresentations.fallbackComplex();
    }

    public static ContentPresentationRegistry instance() {
        return instance;
    }

    public static void attach(ContentPresentationRegistry registry) {
        instance = Objects.requireNonNull(registry, "registry");
    }

    public static ContentPresentationRegistry createBuiltinDefault() {
        LinkedHashMap<Namespace, PresentationGroup> defaultGroups = new LinkedHashMap<>();
        defaultGroups.put(PresentationGroups.item.id(), PresentationGroups.item);
        defaultGroups.put(PresentationGroups.fluid.id(), PresentationGroups.fluid);
        defaultGroups.put(PresentationGroups.mixed.id(), PresentationGroups.mixed);
        defaultGroups.put(PresentationGroups.catalyst.id(), PresentationGroups.catalyst);
        defaultGroups.put(PresentationGroups.value.id(), PresentationGroups.value);
        defaultGroups.put(PresentationGroups.unknown.id(), PresentationGroups.unknown);

        LinkedHashMap<Namespace, ContentTypePresentation<?>> defaultContentTypes = new LinkedHashMap<>();
        defaultContentTypes.put(
            CirrusTypes.Contents.item.typeId(),
            ContentTypePresentation.standardSlot(PresentationGroups.item)
        );
        defaultContentTypes.put(
            CirrusTypes.Contents.fluidConst.typeId(),
            ContentTypePresentation.standardSlot(PresentationGroups.fluid)
        );
        return new ContentPresentationRegistry(
            defaultGroups,
            defaultContentTypes,
            Map.of(),
            defaultValueFallback(),
            BuiltinContentPresentations.defaultRecipeContentPresentations(),
            BuiltinContentPresentations.defaultComplexPresentations(),
            BuiltinContentPresentations.fallbackComplex()
        );
    }

    public PresentationGroup group(Namespace id) {
        if (id == null) {
            return PresentationGroups.unknown;
        }
        PresentationGroup registered = groups.get(id);
        if (registered != null) {
            return registered;
        }
        PresentationGroup derived = derivedGroups.get(id);
        return derived != null ? derived : PresentationGroups.unknown;
    }

    public Collection<PresentationGroup> groups() {
        LinkedHashMap<Namespace, PresentationGroup> merged = new LinkedHashMap<>(groups);
        merged.putAll(derivedGroups);
        return List.copyOf(merged.values());
    }

    /**
     * Resolves the presentation for any {@link RecipeContent} strictly via registered
     * {@link RecipeContentPresentation} entries (indexed by {@link RecipeContent#recipeType()}),
     * with zero centralized {@code instanceof} dispatch and full headless support.
     */
    @SuppressWarnings("unchecked")
    public ContentPresentation resolve(@Nullable RecipeContent content, PresentationContext context) {
        Objects.requireNonNull(context, "context");
        if (content == null || content == RecipeContent.empty()) {
            return ContentPresentation.standardSlot(
                context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
            );
        }
        Namespace recipeTypeId = content.recipeType().typeId();
        RecipeContentPresentation<RecipeContent> registered = (RecipeContentPresentation<RecipeContent>) recipeContentPresentations
                .get(recipeTypeId);
        if (registered != null) {
            ContentPresentation resolved = registered.resolve(content, context, this);
            if (resolved != null) {
                return resolved;
            }
        }
        if (!Boolean.TRUE.equals(resolvingFallbackRenderer.get())) {
            resolvingFallbackRenderer.set(Boolean.TRUE);
            try {
                RecipeContentRenderer<RecipeContent> renderer = (RecipeContentRenderer<RecipeContent>) RecipeContentRenderer
                        .getRenderer(content);
                ContentPresentation resolved = renderer.resolvePresentation(content, context);
                if (resolved != null) {
                    return resolved;
                }
            } catch (RuntimeException ignored) {
                // Headless environment or unregistered custom renderer.
            } finally {
                resolvingFallbackRenderer.set(Boolean.FALSE);
            }
        }
        return ContentPresentation.standardSlot(
            context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
        );
    }

    /**
     * Resolves the presentation for a {@link ComplexContent} subtype by looking up the most
     * specific registered {@link RecipeContentPresentation} along its class and interface
     * hierarchy, falling back to {@link #fallbackComplexPresentation}.
     */
    @SuppressWarnings("unchecked")
    public <C extends ComplexContent> ContentPresentation resolveComplex(C content, PresentationContext context) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(context, "context");
        RecipeContentPresentation<C> handler = (RecipeContentPresentation<C>) resolvedComplexCache
                .computeIfAbsent(content.getClass(), this::lookupComplexPresentation);
        ContentPresentation resolved = handler.resolve(content, context, this);
        if (resolved != null) {
            return resolved;
        }
        return fallbackComplexPresentation.resolve(content, context, this);
    }

    @SuppressWarnings("unchecked")
    public <T> ContentPresentation resolveForContentType(
        @Nullable ContentType<T> contentType,
        @Nullable ContentStack<T, ?> sampleStack,
        PresentationContext context
    ) {
        Objects.requireNonNull(context, "context");
        if (contentType == null) {
            return ContentPresentation.standardSlot(
                context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
            );
        }
        ContentTypePresentation<T> registered = (ContentTypePresentation<T>) contentTypePresentations
                .get(contentType.typeId());
        if (registered != null) {
            ContentPresentation presentation = registered.resolve(contentType, sampleStack, context);
            if (presentation != null) {
                return presentation;
            }
        }
        PresentationGroup group = context.catalyst()
                ? PresentationGroups.catalyst
                : derivedOrRegisteredGroup(contentType.typeId());
        return ContentPresentation.standardSlot(group);
    }

    @SuppressWarnings("unchecked")
    public <V> ContentPresentation resolveForValueContent(
        ValueContent<V> content,
        PresentationContext context
    ) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(context, "context");
        ValueType<V> valueType = content.type();
        ValueTypePresentation<V> registered = (ValueTypePresentation<V>) valueTypePresentations
                .get(valueType.typeId());
        if (registered != null) {
            ContentPresentation presentation = registered.resolve(valueType, content, context);
            if (presentation != null) {
                return presentation;
            }
        }
        ValueTypePresentation<V> fallback = (ValueTypePresentation<V>) fallbackValuePresentation;
        return fallback.resolve(valueType, content, context);
    }

    public PresentationGroup derivedOrRegisteredGroup(Namespace contentTypeId) {
        PresentationGroup existing = groups.get(contentTypeId);
        if (existing != null) {
            return existing;
        }
        return derivedGroups.computeIfAbsent(
            contentTypeId,
            id -> new PresentationGroup(
                id,
                Component.literal(formatTypeLabel(id)),
                derivedColor(id),
                PresentationGroups.extensionDefaultOrder
            )
        );
    }

    private RecipeContentPresentation<?> lookupComplexPresentation(Class<?> concreteType) {
        RecipeContentPresentation<?> exact = complexPresentations.get(concreteType);
        if (exact != null) {
            return exact;
        }
        Class<?> current = concreteType.getSuperclass();
        while (current != null && ComplexContent.class.isAssignableFrom(current)) {
            RecipeContentPresentation<?> found = complexPresentations.get(current);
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
            RecipeContentPresentation<?> found = complexPresentations.get(iface);
            if (found != null) {
                return found;
            }
            for (Class<?> parent : iface.getInterfaces()) {
                if (ComplexContent.class.isAssignableFrom(parent) && visited.add(parent)) {
                    queue.add(parent);
                }
            }
        }
        return fallbackComplexPresentation;
    }

    private static ValueTypePresentation<?> defaultValueFallback() {
        return (valueType, content, context) -> ContentPresentation.of(
            PresentationGroups.value,
            LayoutSpec.auxiliaryStrip(92, 20)
        );
    }

    private static String formatTypeLabel(Namespace contentTypeId) {
        String path = contentTypeId.path();
        if (path == null || path.isBlank()) {
            return contentTypeId.toString();
        }
        int slash = path.lastIndexOf('/');
        String leaf = slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : path;
        String[] parts = leaf.split("[_\\-]+");
        StringBuilder out = new StringBuilder(leaf.length());
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                out.append(part.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return out.isEmpty() ? leaf : out.toString();
    }

    private static int derivedColor(Namespace contentTypeId) {
        int hash = contentTypeId.toString().hashCode() & 0x7fffffff;
        return derivedPalette[hash % derivedPalette.length];
    }
}
