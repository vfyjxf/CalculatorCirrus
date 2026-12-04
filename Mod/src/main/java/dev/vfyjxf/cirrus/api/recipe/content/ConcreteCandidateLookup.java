package dev.vfyjxf.cirrus.api.recipe.content;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;

import java.util.function.Consumer;

/**
 * Read-only lookup interface over a finite universe of real concrete {@link ContentStack}s,
 * queried by conservative {@link ContentDomain} bounds during predicate finitization.
 */
@FunctionalInterface
public interface ConcreteCandidateLookup {

    void forEachInDomain(ContentDomain domain, Consumer<ContentStack<?, ?>> consumer);
}
