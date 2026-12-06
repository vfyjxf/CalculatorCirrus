package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;

import java.util.Objects;

/**
 * Single raw item/fluid/block observation emitted by an inventory, storage, or nearby-block scan.
 */
public record ScanObservation(
    ComponentStackKey resource,
    long quantity,
    ScanSourceKind sourceKind,
    String sourceLabel
) {
    public ScanObservation {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(sourceKind, "sourceKind");
        Objects.requireNonNull(sourceLabel, "sourceLabel");
        if (quantity < 0L) {
            throw new IllegalArgumentException("quantity must be non-negative: " + quantity);
        }
    }
}
