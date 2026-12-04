package dev.vfyjxf.cirrus.api.planning.model;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;

/**
 * Pure planning-layer resource predicate representing a non-enumerable input requirement
 * (such as a component filter or custom recipe ingredient).
 *
 * <p>Concrete candidates are resolved by intersecting this predicate against finite concrete
 * resource universes (catalog outputs/inputs, registered resources, and live inventory stock).
 */
public interface SlotResourcePredicate {

    boolean matches(ComponentStackKey candidate);

    String semanticSignature();
}
