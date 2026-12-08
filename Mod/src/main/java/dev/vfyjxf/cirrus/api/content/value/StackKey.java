package dev.vfyjxf.cirrus.api.content.value;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Immutable, amount-independent resource key for a normalized {@link ContentStack}, aligned with
 * Cirrus's {@link ContentType} / {@link StackType} / {@link VariantType} / {@link MatchStrategy}
 * model.
 *
 * <p>Equality is strictly {@link MatchStrategy#identityAndComponent} (stack type, base content,
 * {@link VariantType} identity, and exact components). Use {@link #toIdentity()} or
 * {@link #ofIdentity(ContentStack)} to project onto {@link MatchStrategy#identity}, which preserves
 * {@link VariantType}-defined identity (e.g. potions, enchanted books, and third-party variants)
 * while stripping non-identity instance components (e.g. damage, custom name).
 */
public final class StackKey implements Comparable<StackKey> {

    private static final int baseKeyCacheCapPerType = 1 << 16;
    private static final ConcurrentHashMap<StackType<?, ?>, ConcurrentHashMap<Object, String>> baseKeyCacheByType = new ConcurrentHashMap<>(8);
    private static final ConcurrentHashMap<StackType<?, ?>, String> contentTypePrefixCache = new ConcurrentHashMap<>(8);

    public static void clearCaches() {
        baseKeyCacheByType.clear();
        contentTypePrefixCache.clear();
    }

    private final StackType<?, ?> type;
    private final VariantType<?, ?> variantType;
    private final Object content;
    private final @Nullable DataComponentMap canonicalComponents;
    private final ContentStack<?, ?> stack;
    private final int hash;
    private transient volatile @Nullable Boolean cachedHasExtraComponents;
    private transient volatile @Nullable StackKey cachedIdentityKey;
    private transient volatile @Nullable String cachedCanonicalKey;
    private transient volatile @Nullable String cachedDisplayId;

    private StackKey(
        StackType<?, ?> type,
        VariantType<?, ?> variantType,
        Object content,
        @Nullable DataComponentMap canonicalComponents,
        ContentStack<?, ?> stack,
        int hash
    ) {
        this.type = type;
        this.variantType = variantType;
        this.content = content;
        this.canonicalComponents = canonicalComponents;
        this.stack = stack;
        this.hash = hash;
    }

    static StackKey create(ContentStack<?, ?> normalized) {
        StackType<?, ?> type = normalized.type();
        VariantType<?, ?> variantType = normalized.variantType();
        Object content = normalized.content();
        Object value = normalized.value();
        int hash = 31 * System.identityHashCode(type)
                + 31 * contentTypeOf(type).hash(content)
                + 31 * hashVariantIdentityOf(variantType, value)
                + hashComponentsOf(type, value);
        return new StackKey(type, variantType, content, normalized.canonicalComponents(), normalized, hash);
    }

    public static StackKey of(ContentStack<?, ?> stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Cannot create StackKey from empty ContentStack");
        }
        return stack.key();
    }

    public static StackKey ofIdentity(ContentStack<?, ?> stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Cannot create StackKey from empty ContentStack");
        }
        return stack.identityKey();
    }

    public static StackKey ofItem(Item item) {
        Objects.requireNonNull(item, "item");
        return ContentStack.fromContent(item).key();
    }

    public static StackKey ofFluid(Fluid fluid) {
        Objects.requireNonNull(fluid, "fluid");
        return ContentStack.fromContent(fluid).key();
    }

    public static Optional<StackKey> fromItemStack(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ContentStack<Item, ItemStack> cs = ContentStack.fromStack(stack);
        return cs.isEmpty() ? Optional.empty() : Optional.of(cs.key());
    }

    public static Optional<StackKey> fromFluidStack(@Nullable FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ContentStack<Fluid, FluidStack> cs = ContentStack.fromStack(stack);
        return cs.isEmpty() ? Optional.empty() : Optional.of(cs.key());
    }

    /** @return the wrapped normalized stack (amount == {@link StackType#quantity()}). */
    public ContentStack<?, ?> stack() {
        return stack;
    }

    public ContentStack<?, ?> toStack(long amount) {
        return stack.copyWithAmount(amount);
    }

    public StackType<?, ?> stackType() {
        return type;
    }

    public ContentType<?> contentType() {
        return type.contentType();
    }

    public VariantType<?, ?> variantType() {
        return variantType;
    }

    public ContentKind<?> kind() {
        return stack.kind();
    }

    public Namespace contentTypeId() {
        return type.contentType().typeId();
    }

    public Namespace stackTypeId() {
        return type.typeId();
    }

    public @Nullable ResourceLocation location() {
        try {
            return contentTypeOf(type).getLocation(content);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public @Nullable String namespace() {
        ResourceLocation loc = location();
        if (loc != null) {
            return loc.getNamespace();
        }
        try {
            return contentTypeOf(type).getNamespace(content);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * @return {@code true} if this resource uses a dedicated {@link VariantType} (such as potions,
     * enchanted books, or a third-party variant) rather than {@link VariantType#fallback(StackType)}.
     */
    public boolean hasVariantIdentity() {
        return !variantType.isFallback();
    }

    /**
     * @return {@code true} if this stack carries non-identity components beyond its
     * {@link VariantType} identity (for example, damage or a custom name on a tool or potion, or
     * data components on an item without a {@link VariantType}).
     */
    public boolean hasExtraComponents() {
        Boolean cached = cachedHasExtraComponents;
        if (cached != null) {
            return cached;
        }
        boolean result = hasNonIdentityComponentsOf(variantType, stack.value());
        cachedHasExtraComponents = result;
        return result;
    }

    /**
     * @return {@code true} if this key represents a pure identity (base content + {@link VariantType}
     * identity) with no extra non-identity components.
     */
    public boolean isIdentityOnly() {
        return !hasExtraComponents();
    }

    /**
     * Projects this key to its {@link MatchStrategy#identity} representation by preserving
     * {@link VariantType} identity and stripping only non-identity instance components.
     */
    public StackKey toIdentity() {
        if (!hasExtraComponents()) {
            return this;
        }
        StackKey cached = cachedIdentityKey;
        if (cached != null) {
            return cached;
        }
        ContentStack<?, ?> identityStack = stack.withIdentityOnly();
        StackKey resolved = identityStack.isEmpty() ? this : identityStack.key();
        cachedIdentityKey = resolved;
        return resolved;
    }

    /**
     * Checks whether {@code other} has the same {@link MatchStrategy#identity} (same stack type,
     * base content, and {@link VariantType} identity), ignoring non-identity instance components.
     */
    public boolean sameIdentity(StackKey other) {
        if (this == other) return true;
        if (type != other.type || variantType != other.variantType) return false;
        if (!contentTypeOf(type).matches(content, other.content)) return false;
        return variantType.isFallback() || matchesVariantIdentityOf(variantType, stack.value(), other.stack.value());
    }

    /**
     * Checks whether {@code other} shares the same base {@link ContentKind} (stack type and base
     * content), ignoring both {@link VariantType} identity and extra components.
     */
    public boolean sameKind(StackKey other) {
        if (this == other) return true;
        return type == other.type && contentTypeOf(type).matches(content, other.content);
    }

    public boolean matches(StackKey other, MatchStrategy strategy) {
        Objects.requireNonNull(strategy, "strategy");
        if (this == other) return true;
        if (!strategy.withIdentity() && !strategy.withComponent()) return true;
        if (strategy.withComponent() && strategy.usesExactComponents()) {
            return equals(other);
        }
        if (!strategy.withComponent()) {
            return sameIdentity(other);
        }
        return stack.matches(other.stack, strategy);
    }

    public boolean matches(StackKey other, SlotMatchMode mode) {
        Objects.requireNonNull(mode, "mode");
        return mode == SlotMatchMode.identity ? sameIdentity(other) : equals(other);
    }

    /**
     * Deterministic canonical string for structural hashing, deterministic sorting, and debug logs.
     * Never used as a lossy in-memory replacement for {@link StackKey}.
     */
    public String canonicalKey() {
        String cached = cachedCanonicalKey;
        if (cached != null) {
            return cached;
        }
        String base = cachedBaseKey();
        String compDesc = describeComponentsOf(type, stack.value());
        String computed;
        if (compDesc != null && !compDesc.isEmpty()) {
            computed = base + "|" + compDesc;
        } else if (!variantType.isFallback()) {
            String variantKey = variantIdentityKeyOf(variantType, stack.value());
            computed = (variantKey != null && !variantKey.isEmpty()) ? base + "|" + variantKey : base;
        } else {
            computed = base;
        }
        cachedCanonicalKey = computed;
        return computed;
    }

    private String cachedBaseKey() {
        ConcurrentHashMap<Object, String> byContent = baseKeyCacheByType.get(type);
        if (byContent == null) {
            byContent = baseKeyCacheByType.computeIfAbsent(type, k -> new ConcurrentHashMap<>(2048));
        }
        String existing = byContent.get(content);
        if (existing != null) {
            return existing;
        }
        String prefix = contentTypePrefixCache.get(type);
        if (prefix == null) {
            prefix = contentTypeId() + "|";
            String prevPrefix = contentTypePrefixCache.putIfAbsent(type, prefix);
            if (prevPrefix != null) {
                prefix = prevPrefix;
            }
        }
        String computed = prefix + displayId();
        if (byContent.size() < baseKeyCacheCapPerType) {
            String prev = byContent.putIfAbsent(content, computed);
            if (prev != null) {
                return prev;
            }
        }
        return computed;
    }

    public String displayId() {
        String cached = cachedDisplayId;
        if (cached != null) {
            return cached;
        }
        ResourceLocation loc = location();
        String computed = loc != null ? loc.toString() : contentTypeOf(type).asString(content);
        cachedDisplayId = computed;
        return computed;
    }

    @Override
    public int compareTo(StackKey other) {
        if (this == other || this.equals(other)) {
            return 0;
        }
        int c = contentTypeId().compareTo(other.contentTypeId());
        if (c != 0) return c;
        c = displayId().compareTo(other.displayId());
        if (c != 0) return c;
        boolean hcA = hasExtraComponents();
        boolean hcB = other.hasExtraComponents();
        if (hcA != hcB) return hcA ? 1 : -1;
        c = canonicalKey().compareTo(other.canonicalKey());
        if (c != 0) return c;
        c = Integer.compare(hash, other.hash);
        if (c != 0) return c;
        return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) return true;
        if (!(o instanceof StackKey other)) return false;
        if (hash != other.hash || type != other.type || variantType != other.variantType) return false;
        if (!contentTypeOf(type).matches(content, other.content)) return false;
        if (!variantType.isFallback() && !matchesVariantIdentityOf(variantType, stack.value(), other.stack.value())) {
            return false;
        }
        if (canonicalComponents != null && canonicalComponents == other.canonicalComponents) {
            return true;
        }
        return matchesComponentsOf(type, stack.value(), other.stack.value());
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return "StackKey{" + canonicalKey() + "}";
    }

    @SuppressWarnings("unchecked")
    private static ContentType<Object> contentTypeOf(StackType<?, ?> type) {
        return (ContentType<Object>) type.contentType();
    }

    @SuppressWarnings("unchecked")
    private static boolean matchesVariantIdentityOf(VariantType<?, ?> variantType, Object v1, Object v2) {
        return ((VariantType<Object, Object>) variantType).matchesVariantIdentity(v1, v2);
    }

    @SuppressWarnings("unchecked")
    private static int hashVariantIdentityOf(VariantType<?, ?> variantType, Object value) {
        return ((VariantType<Object, Object>) variantType).hashIdentity(value);
    }

    @SuppressWarnings("unchecked")
    private static boolean hasNonIdentityComponentsOf(VariantType<?, ?> variantType, Object value) {
        return ((VariantType<Object, Object>) variantType).hasNonIdentityComponents(value);
    }

    @SuppressWarnings("unchecked")
    private static @Nullable String variantIdentityKeyOf(VariantType<?, ?> variantType, Object value) {
        return ((VariantType<Object, Object>) variantType).identityKey(value);
    }

    @SuppressWarnings("unchecked")
    private static boolean matchesComponentsOf(StackType<?, ?> type, Object v1, Object v2) {
        return ((StackType<Object, Object>) type).matchesComponents(v1, v2);
    }

    @SuppressWarnings("unchecked")
    private static int hashComponentsOf(StackType<?, ?> type, Object value) {
        return ((StackType<Object, Object>) type).hashComponents(value);
    }

    @SuppressWarnings("unchecked")
    private static @Nullable String describeComponentsOf(StackType<?, ?> type, Object value) {
        return ((StackType<Object, Object>) type).describeComponents(value);
    }
}
