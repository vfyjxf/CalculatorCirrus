package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Extension contract allowing each {@link ContentType} (items, fluids, gases, chemicals, etc.)
 * to define its own UI group, layout sizing per {@link DisplaySurface}, and optional custom
 * surface rendering.
 */
@FunctionalInterface
public interface ContentTypePresentation<T> {

    ContentPresentation resolve(
        ContentType<T> contentType,
        @Nullable ContentStack<T, ?> sampleStack,
        PresentationContext context
    );

    static <T> ContentTypePresentation<T> of(PresentationGroup group, LayoutSpec layout) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(layout, "layout");
        ContentPresentation normal = ContentPresentation.of(group, layout);
        ContentPresentation catalyst = ContentPresentation.of(PresentationGroups.catalyst, layout);
        return (type, sample, context) -> context.catalyst() ? catalyst : normal;
    }

    static <T> ContentTypePresentation<T> standardSlot(PresentationGroup group) {
        return of(group, LayoutSpec.standardSlot());
    }
}
