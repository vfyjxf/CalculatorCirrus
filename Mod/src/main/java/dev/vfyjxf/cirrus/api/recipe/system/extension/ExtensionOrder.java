package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Deterministic ordering constraint for {@link RecipeSystemExtension} execution within a target system.
 *
 * <p>Extensions with {@code order >= fallbackOrder} run in the fallback tier of Phase 1 (after the
 * system's own {@code resolveFallback}), whereas extensions with {@code order < fallbackOrder} run
 * before {@code resolveFallback}.
 */
public record ExtensionOrder(int order, Set<Namespace> after, Set<Namespace> before) {

    public static final int earlyOrder = 500;
    public static final int standardOrder = 1000;
    public static final int lateOrder = 1500;
    public static final int fallbackOrder = 2000;

    public ExtensionOrder {
        Checks.checkNotNull(after, "after");
        Checks.checkNotNull(before, "before");
        after = Set.copyOf(after);
        before = Set.copyOf(before);
    }

    public static ExtensionOrder early() {
        return new ExtensionOrder(earlyOrder, Set.of(), Set.of());
    }

    public static ExtensionOrder standard() {
        return new ExtensionOrder(standardOrder, Set.of(), Set.of());
    }

    public static ExtensionOrder late() {
        return new ExtensionOrder(lateOrder, Set.of(), Set.of());
    }

    public static ExtensionOrder fallback() {
        return new ExtensionOrder(fallbackOrder, Set.of(), Set.of());
    }

    public static ExtensionOrder of(int order) {
        return new ExtensionOrder(order, Set.of(), Set.of());
    }

    public boolean isFallback() {
        return order >= fallbackOrder;
    }

    public ExtensionOrder after(Namespace... ids) {
        Checks.checkNotNull(ids, "ids");
        LinkedHashSet<Namespace> next = new LinkedHashSet<>(after);
        next.addAll(Set.of(ids));
        return new ExtensionOrder(order, next, before);
    }

    public ExtensionOrder before(Namespace... ids) {
        Checks.checkNotNull(ids, "ids");
        LinkedHashSet<Namespace> next = new LinkedHashSet<>(before);
        next.addAll(Set.of(ids));
        return new ExtensionOrder(order, after, next);
    }
}
