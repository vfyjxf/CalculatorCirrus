package dev.vfyjxf.cirrus.api.planning.spi;

import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot;

/**
 * Plugin SPI allowing mod integrations to declare mod-specific world acquisition knowledge
 * (meteorite/chest loot catalysts such as AE2 presses, natural worldgen ores, mob drops,
 * in-world multiblock facilities, and hidden-time recipe systems) without leaking mod IDs
 * into the core planning engine.
 */
@FunctionalInterface
public interface WorldKnowledgeProvider {

    default String providerId() {
        return getClass().getName();
    }

    WorldKnowledgeSnapshot provide();
}
