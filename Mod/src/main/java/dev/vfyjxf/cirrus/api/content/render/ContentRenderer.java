package dev.vfyjxf.cirrus.api.content.render;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.content.ClientContentApiImpl;

/**
 * Batch-first renderer for {@link ContentKind} values (without stack quantity semantics).
 *
 * <p>Render via {@link ContentRenderBatch#submitContent} or {@link ContentRenderBatch#render}.
 */
public interface ContentRenderer<T> {

    static <T> ContentRenderer<T> getContentRenderer(ContentType<T> contentType) {
        return ClientContentApiImpl.instance().getContentRenderer(contentType);
    }

    static <T> ContentRenderer<T> getContentRenderer(ContentKind<T> content) {
        return getContentRenderer(content.type());
    }

    /** Submits {@code content} into the active {@link ContentRenderBatch} under {@code options}. */
    void submit(
        ContentRenderBatch batch,
        ContentKind<T> content,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    );

    default void submit(ContentRenderBatch batch, ContentKind<T> content, int x, int y, int width, int height) {
        submit(batch, content, x, y, width, height, RenderOptions.defaults);
    }
}
