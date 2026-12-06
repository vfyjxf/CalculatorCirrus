package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;

import java.util.Objects;

public record RawOutputSlot(ComponentStackKey resource, long amount, float chance) {

    public RawOutputSlot(ComponentStackKey resource, long amount) {
        this(resource, amount, 1.0f);
    }

    public RawOutputSlot {
        Objects.requireNonNull(resource, "resource");
        if (!Float.isFinite(chance) || chance <= 0.0f || chance > 1.0f) {
            throw new IllegalArgumentException("chance must be in (0, 1], got " + chance);
        }
    }

    public boolean isDeterministic() {
        return Float.compare(chance, 1.0f) == 0;
    }
}
