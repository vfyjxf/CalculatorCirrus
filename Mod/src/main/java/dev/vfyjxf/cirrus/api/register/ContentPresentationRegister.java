package dev.vfyjxf.cirrus.api.register;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.ValueType;
import dev.vfyjxf.cirrus.api.content.ui.ContentTypePresentation;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.RecipeContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ValueTypePresentation;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jetbrains.annotations.ApiStatus;

/**
 * Registration surface exposed via {@link dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin#registerContentPresentation}.
 */
@ApiStatus.NonExtendable
public interface ContentPresentationRegister {

    void registerGroup(PresentationGroup group);

    <T> void registerContentType(ContentType<T> contentType, ContentTypePresentation<T> presentation);

    <T> void registerContentType(Namespace contentTypeId, ContentTypePresentation<T> presentation);

    <V> void registerValueType(ValueType<V> valueType, ValueTypePresentation<V> presentation);

    <V> void registerValueType(Namespace valueTypeId, ValueTypePresentation<V> presentation);

    /**
     * Sets the fallback presentation used for {@link ValueType}s that did not register an explicit
     * {@link ValueTypePresentation}.
     */
    void registerFallbackValueType(ValueTypePresentation<?> presentation);

    /**
     * Registers or overrides the presentation resolver for a top-level {@link RecipeContentType}
     * (e.g. {@link RecipeContentType#TAG_STACK}, {@link RecipeContentType#STACK_LIST}, or custom
     * third-party recipe content types).
     */
    <C extends RecipeContent> void registerRecipeContent(
        RecipeContentType<C> recipeContentType,
        RecipeContentPresentation<C> presentation
    );

    /**
     * Registers or overrides the presentation resolver for a specific {@link ComplexContent}
     * concrete class or supertype/interface. More specific subtypes take precedence.
     */
    <C extends ComplexContent> void registerComplexContent(
        Class<C> complexType,
        RecipeContentPresentation<C> presentation
    );

    /**
     * Sets the fallback presentation used for {@link ComplexContent} implementations that do not
     * match any explicitly registered {@link #registerComplexContent} entry.
     */
    void registerFallbackComplexContent(RecipeContentPresentation<ComplexContent> presentation);
}
