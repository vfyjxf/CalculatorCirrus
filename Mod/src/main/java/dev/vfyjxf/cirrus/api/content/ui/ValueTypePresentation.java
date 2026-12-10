package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.api.content.type.ValueType;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;

/**
 * Extension contract allowing each {@link ValueType} (energy, time, mana, heat, pressure, etc.)
 * to define its own UI layout zone, sizing, custom gauge/badge renderer, and tooltip.
 */
@FunctionalInterface
public interface ValueTypePresentation<V> {

    ContentPresentation resolve(ValueType<V> valueType, ValueContent<V> content, PresentationContext context);
}
