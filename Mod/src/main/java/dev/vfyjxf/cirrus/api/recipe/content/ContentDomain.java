package dev.vfyjxf.cirrus.api.recipe.content;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Closed algebraic broad-phase domain lattice for conservative predicate narrowing against a
 * finite universe of concrete {@link dev.vfyjxf.cirrus.api.content.value.ContentStack}s.
 *
 * <p>States:
 * <ul>
 *   <li>{@link Empty} (&perp;): impossible/contradictory domain (e.g. {@code item &cap; fluid})</li>
 *   <li>{@link Unbounded} (&top;): unconstrained domain (all concrete stacks)</li>
 *   <li>{@link ByType}: map from {@link ContentType} to either {@code null} (all stacks of that type)
 *       or a non-empty set of base content objects (e.g. {@code Item} / {@code Fluid} instances)</li>
 * </ul>
 *
 * <p>Strictly a conservative superset for index lookup—never fabricates synthetic stacks.
 */
public sealed interface ContentDomain permits ContentDomain.Empty, ContentDomain.Unbounded, ContentDomain.ByType {

    static ContentDomain empty() {
        return Empty.instance;
    }

    static ContentDomain unbounded() {
        return Unbounded.instance;
    }

    static ContentDomain ofType(@Nullable ContentType<?> type) {
        if (type == null) {
            return unbounded();
        }
        Map<ContentType<?>, @Nullable Set<Object>> map = new HashMap<>(2);
        map.put(type, null);
        return new ByType(Collections.unmodifiableMap(map));
    }

    static ContentDomain ofObject(@Nullable ContentType<?> type, @Nullable Object object) {
        if (type == null) {
            return unbounded();
        }
        if (object == null) {
            return empty();
        }
        Map<ContentType<?>, @Nullable Set<Object>> map = new HashMap<>(2);
        map.put(type, Set.of(object));
        return new ByType(Collections.unmodifiableMap(map));
    }

    static ContentDomain ofObjects(@Nullable ContentType<?> type, @Nullable Collection<?> objects) {
        if (type == null) {
            return unbounded();
        }
        if (objects == null) {
            return ofType(type);
        }
        LinkedHashSet<Object> copy = new LinkedHashSet<>();
        for (Object obj : objects) {
            if (obj != null) {
                copy.add(obj);
            }
        }
        if (copy.isEmpty()) {
            return empty();
        }
        Map<ContentType<?>, @Nullable Set<Object>> map = new HashMap<>(2);
        map.put(type, Collections.unmodifiableSet(copy));
        return new ByType(Collections.unmodifiableMap(map));
    }

    default boolean isEmpty() {
        return this instanceof Empty;
    }

    default boolean isUnbounded() {
        return this instanceof Unbounded;
    }

    boolean mayContain(ContentType<?> type, @Nullable Object baseObject);

    boolean mayMatchTypeId(Namespace contentTypeId);

    ContentDomain union(ContentDomain other);

    ContentDomain intersect(ContentDomain other);

    final class Empty implements ContentDomain {
        static final Empty instance = new Empty();

        private Empty() {}

        @Override
        public boolean mayContain(ContentType<?> type, @Nullable Object baseObject) {
            return false;
        }

        @Override
        public boolean mayMatchTypeId(Namespace contentTypeId) {
            return false;
        }

        @Override
        public ContentDomain union(ContentDomain other) {
            return Objects.requireNonNull(other, "other");
        }

        @Override
        public ContentDomain intersect(ContentDomain other) {
            return this;
        }

        @Override
        public String toString() {
            return "ContentDomain.Empty";
        }
    }

    final class Unbounded implements ContentDomain {
        static final Unbounded instance = new Unbounded();

        private Unbounded() {}

        @Override
        public boolean mayContain(ContentType<?> type, @Nullable Object baseObject) {
            return true;
        }

        @Override
        public boolean mayMatchTypeId(Namespace contentTypeId) {
            return true;
        }

        @Override
        public ContentDomain union(ContentDomain other) {
            return this;
        }

        @Override
        public ContentDomain intersect(ContentDomain other) {
            return Objects.requireNonNull(other, "other");
        }

        @Override
        public String toString() {
            return "ContentDomain.Unbounded";
        }
    }

    final class ByType implements ContentDomain {

        private final Map<ContentType<?>, @Nullable Set<Object>> perType;

        ByType(Map<ContentType<?>, @Nullable Set<Object>> perType) {
            this.perType = perType;
        }

        public Map<ContentType<?>, @Nullable Set<Object>> perType() {
            return perType;
        }

        @Override
        public boolean mayContain(ContentType<?> type, @Nullable Object baseObject) {
            if (!perType.containsKey(type)) {
                return false;
            }
            Set<Object> allowed = perType.get(type);
            if (allowed == null) {
                return true;
            }
            return baseObject != null && allowed.contains(baseObject);
        }

        @Override
        public boolean mayMatchTypeId(Namespace contentTypeId) {
            for (ContentType<?> type : perType.keySet()) {
                if (type.typeId().equals(contentTypeId)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public ContentDomain union(ContentDomain other) {
            Objects.requireNonNull(other, "other");
            if (other instanceof Empty) {
                return this;
            }
            if (other instanceof Unbounded) {
                return other;
            }
            ByType o = (ByType) other;
            Map<ContentType<?>, @Nullable Set<Object>> merged = new HashMap<>(perType.size() + o.perType.size());
            merged.putAll(perType);
            for (var entry : o.perType.entrySet()) {
                ContentType<?> type = entry.getKey();
                Set<Object> rhs = entry.getValue();
                if (!merged.containsKey(type)) {
                    merged.put(type, rhs);
                } else {
                    Set<Object> lhs = merged.get(type);
                    if (lhs == null || rhs == null) {
                        merged.put(type, null);
                    } else {
                        LinkedHashSet<Object> combined = new LinkedHashSet<>(lhs.size() + rhs.size());
                        combined.addAll(lhs);
                        combined.addAll(rhs);
                        merged.put(type, Collections.unmodifiableSet(combined));
                    }
                }
            }
            return merged.isEmpty() ? empty() : new ByType(Collections.unmodifiableMap(merged));
        }

        @Override
        public ContentDomain intersect(ContentDomain other) {
            Objects.requireNonNull(other, "other");
            if (other instanceof Empty) {
                return other;
            }
            if (other instanceof Unbounded) {
                return this;
            }
            ByType o = (ByType) other;
            Map<ContentType<?>, @Nullable Set<Object>> merged = new HashMap<>(Math.min(perType.size(), o.perType.size()));
            for (var entry : perType.entrySet()) {
                ContentType<?> type = entry.getKey();
                if (!o.perType.containsKey(type)) {
                    continue;
                }
                Set<Object> lhs = entry.getValue();
                Set<Object> rhs = o.perType.get(type);
                if (lhs == null) {
                    merged.put(type, rhs);
                } else if (rhs == null) {
                    merged.put(type, lhs);
                } else {
                    LinkedHashSet<Object> inter = new LinkedHashSet<>();
                    Set<Object> smaller = lhs.size() <= rhs.size() ? lhs : rhs;
                    Set<Object> larger = smaller == lhs ? rhs : lhs;
                    for (Object obj : smaller) {
                        if (larger.contains(obj)) {
                            inter.add(obj);
                        }
                    }
                    if (!inter.isEmpty()) {
                        merged.put(type, Collections.unmodifiableSet(inter));
                    }
                }
            }
            return merged.isEmpty() ? empty() : new ByType(Collections.unmodifiableMap(merged));
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ByType o && perType.equals(o.perType);
        }

        @Override
        public int hashCode() {
            return perType.hashCode();
        }

        @Override
        public String toString() {
            return "ContentDomain.ByType" + perType.keySet();
        }
    }
}
