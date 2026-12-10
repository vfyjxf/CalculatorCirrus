package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.StackKey;

import java.util.Objects;

public record OutputSlot(StackKey resource, long amountPerBatch) {

    public OutputSlot {
        Objects.requireNonNull(resource, "resource");
        if (amountPerBatch <= 0L) {
            throw new IllegalArgumentException("amountPerBatch must be > 0, got " + amountPerBatch);
        }
    }
}
