package dev.vfyjxf.cirrus.api.recipe.content;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Read-only lookup interface over a finite universe of real concrete {@link ContentStack}s,
 * queried by conservative {@link ContentDomain} bounds during predicate finitization.
 */
@FunctionalInterface
public interface ConcreteCandidateLookup {

    void forEachInDomain(ContentDomain domain, Consumer<ContentStack<?, ?>> consumer);

    /**
     * Short-circuiting existence probe over {@code domain}. Implementations backed by indexed
     * buckets override this to return immediately upon the first matching stack.
     */
    default boolean anyInDomain(ContentDomain domain, Predicate<ContentStack<?, ?>> predicate) {
        boolean[] found = new boolean[1];
        forEachInDomain(domain, stack -> {
            if (!found[0] && predicate.test(stack)) {
                found[0] = true;
            }
        });
        return found[0];
    }
}
