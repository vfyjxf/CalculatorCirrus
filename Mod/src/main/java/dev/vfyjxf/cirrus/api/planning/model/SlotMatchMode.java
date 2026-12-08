package dev.vfyjxf.cirrus.api.planning.model;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import org.jspecify.annotations.Nullable;

public enum SlotMatchMode {
    identity,
    identityAndComponent;

    public MatchStrategy toMatchStrategy() {
        return this == identity ? MatchStrategy.identity : MatchStrategy.identityAndComponent;
    }

    public static @Nullable SlotMatchMode fromMatchStrategy(@Nullable MatchStrategy strategy) {
        if (strategy == null) {
            return identityAndComponent;
        }
        if (!strategy.withIdentity()) {
            return null;
        }
        return strategy.withComponent() ? identityAndComponent : identity;
    }
}
