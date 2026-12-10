package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.ValueType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.ContentTypePresentation;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.RecipeContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ValueTypePresentation;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.register.ContentPresentationRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

@ApiStatus.Internal
public final class ContentPresentationRegistryBuilder implements ContentPresentationRegister {

    private final Map<Namespace, PresentationGroup> groups = new LinkedHashMap<>();
    private final Map<Namespace, ContentTypePresentation<?>> contentTypePresentations = new LinkedHashMap<>();
    private final Map<Namespace, ValueTypePresentation<?>> valueTypePresentations = new LinkedHashMap<>();
    private @Nullable ValueTypePresentation<?> fallbackValuePresentation;
    private final Map<Namespace, RecipeContentPresentation<?>> recipeContentPresentations = new LinkedHashMap<>();
    private final Map<Class<? extends ComplexContent>, RecipeContentPresentation<?>> complexPresentations = new LinkedHashMap<>();
    private @Nullable RecipeContentPresentation<ComplexContent> fallbackComplexPresentation;

    @Override
    public void registerGroup(PresentationGroup group) {
        Checks.checkNotNull(group, "group");
        groups.put(group.id(), group);
    }

    @Override
    public <T> void registerContentType(ContentType<T> contentType, ContentTypePresentation<T> presentation) {
        Checks.checkNotNull(contentType, "contentType");
        registerContentType(contentType.typeId(), presentation);
    }

    @Override
    public <T> void registerContentType(Namespace contentTypeId, ContentTypePresentation<T> presentation) {
        Checks.checkNotNull(contentTypeId, "contentTypeId");
        Checks.checkNotNull(presentation, "presentation");
        contentTypePresentations.put(contentTypeId, presentation);
    }

    @Override
    public <V> void registerValueType(ValueType<V> valueType, ValueTypePresentation<V> presentation) {
        Checks.checkNotNull(valueType, "valueType");
        registerValueType(valueType.typeId(), presentation);
    }

    @Override
    public <V> void registerValueType(Namespace valueTypeId, ValueTypePresentation<V> presentation) {
        Checks.checkNotNull(valueTypeId, "valueTypeId");
        Checks.checkNotNull(presentation, "presentation");
        valueTypePresentations.put(valueTypeId, presentation);
    }

    @Override
    public void registerFallbackValueType(ValueTypePresentation<?> presentation) {
        this.fallbackValuePresentation = Checks.checkNotNull(presentation, "presentation");
    }

    @Override
    public <C extends RecipeContent> void registerRecipeContent(
        RecipeContentType<C> recipeContentType,
        RecipeContentPresentation<C> presentation
    ) {
        Checks.checkNotNull(recipeContentType, "recipeContentType");
        Checks.checkNotNull(presentation, "presentation");
        recipeContentPresentations.put(recipeContentType.typeId(), presentation);
    }

    @Override
    public <C extends ComplexContent> void registerComplexContent(
        Class<C> complexType,
        RecipeContentPresentation<C> presentation
    ) {
        Checks.checkNotNull(complexType, "complexType");
        Checks.checkNotNull(presentation, "presentation");
        complexPresentations.put(complexType, presentation);
    }

    @Override
    public void registerFallbackComplexContent(RecipeContentPresentation<ComplexContent> presentation) {
        this.fallbackComplexPresentation = Checks.checkNotNull(presentation, "presentation");
    }

    public ContentPresentationRegistry build() {
        return new ContentPresentationRegistry(
            groups,
            contentTypePresentations,
            valueTypePresentations,
            fallbackValuePresentation,
            recipeContentPresentations,
            complexPresentations,
            fallbackComplexPresentation
        );
    }
}
