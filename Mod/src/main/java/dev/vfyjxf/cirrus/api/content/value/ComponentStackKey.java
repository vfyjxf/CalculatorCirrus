package dev.vfyjxf.cirrus.api.content.value;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Component-aware map key wrapping a normalized {@link ContentStack}. Equality is exactly
 * {@link dev.vfyjxf.cirrus.api.content.MatchStrategy#identityAndComponent} — identity plus data
 * components, amount-independent — unlike {@code TypedContentStack}'s deliberately component-blind
 * {@code equals}, which must not be changed because other maps rely on it.
 *
 * <p>Used across {@link dev.vfyjxf.cirrus.api.content.stock.Stock} and the planning engine as the
 * canonical strongly-typed resource identity preserving 100% of Cirrus stack types and data components.
 */
public final class ComponentStackKey implements Comparable<ComponentStackKey> {

    private static final int patchSuffixCacheCap = 1 << 16;
    private static final int baseKeyCacheCapPerType = 1 << 16;
    private static final ConcurrentHashMap<DataComponentPatch, String> patchSuffixCache = new ConcurrentHashMap<>(1024);
    private static final ConcurrentHashMap<StackType<?, ?>, ConcurrentHashMap<Object, String>> baseKeyCacheByType = new ConcurrentHashMap<>(8);
    private static final ConcurrentHashMap<StackType<?, ?>, String> contentTypePrefixCache = new ConcurrentHashMap<>(8);
    private static final ConcurrentHashMap<DataComponentType<?>, String> componentTypeKeyCache = new ConcurrentHashMap<>(128);

    public static void clearPatchSuffixCache() {
        patchSuffixCache.clear();
        baseKeyCacheByType.clear();
        contentTypePrefixCache.clear();
        componentTypeKeyCache.clear();
    }

    private final StackType<?, ?> type;
    private final Object content;
    private final @Nullable DataComponentMap components;
    private final @Nullable DataComponentMap canonicalComponents;
    private final @Nullable String customComponentsKey;
    private final ContentStack<?, ?> stack;
    private final int hash;
    private transient volatile @Nullable String cachedCanonicalKey;
    private transient volatile @Nullable String cachedDisplayId;

    private ComponentStackKey(
        StackType<?, ?> type,
        Object content,
        @Nullable DataComponentMap components,
        @Nullable DataComponentMap canonicalComponents,
        @Nullable String customComponentsKey,
        ContentStack<?, ?> stack,
        int hash
    ) {
        this.type = type;
        this.content = content;
        this.components = components;
        this.canonicalComponents = canonicalComponents;
        this.customComponentsKey = customComponentsKey;
        this.stack = stack;
        this.hash = hash;
    }

    public static ComponentStackKey of(ContentStack<?, ?> stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Cannot create ComponentStackKey from empty ContentStack");
        }
        StackType<?, ?> type = stack.type();
        Object content = stack.content();
        DataComponentMap components = stack.components();
        String customComp = customComponentsKeyOf(type, stack.value());
        int componentsHash = components == null ? 0 : components.hashCode();
        int customHash = customComp == null ? 0 : customComp.hashCode();
        int hash = 31 * System.identityHashCode(type)
                + 31 * contentTypeOf(type).hash(content)
                + componentsHash
                + 31 * customHash;
        return new ComponentStackKey(type, content, components, stack.canonicalComponents(), customComp, stack, hash);
    }

    public static ComponentStackKey ofNormalized(ContentStack<?, ?> stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Cannot create ComponentStackKey from empty ContentStack");
        }
        if (stack.amount() == stack.type().quantity()) {
            return stack.componentKey();
        }
        return stack.normalize().componentKey();
    }

    public static ComponentStackKey ofItem(Item item) {
        Objects.requireNonNull(item, "item");
        return ContentStack.fromContent(item).normalize().componentKey();
    }

    public static ComponentStackKey ofFluid(Fluid fluid) {
        Objects.requireNonNull(fluid, "fluid");
        return ContentStack.fromContent(fluid).normalize().componentKey();
    }

    public static Optional<ComponentStackKey> fromItemStack(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ContentStack<Item, ItemStack> cs = ContentStack.fromStack(stack);
        return cs.isEmpty() ? Optional.empty() : Optional.of(cs.normalize().componentKey());
    }

    public static Optional<ComponentStackKey> fromFluidStack(@Nullable FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ContentStack<Fluid, FluidStack> cs = ContentStack.fromStack(stack);
        return cs.isEmpty() ? Optional.empty() : Optional.of(cs.normalize().componentKey());
    }

    /** @return the wrapped stack (normalized by the caller). */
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

    public boolean hasComponents() {
        return customComponentsKey != null || hasStackComponents(type, stack.value());
    }

    public ComponentStackKey withoutComponents() {
        return hasComponents() ? stack.wildcard().componentKey() : this;
    }

    public boolean sameContent(ComponentStackKey other) {
        if (this == other) return true;
        return type == other.type && contentTypeOf(type).matches(content, other.content);
    }

    /**
     * Deterministic canonical string for structural hashing, deterministic sorting, and debug logs.
     * Never used as a lossy in-memory replacement for {@link ComponentStackKey}.
     */
    public String canonicalKey() {
        String cached = cachedCanonicalKey;
        if (cached != null) {
            return cached;
        }
        String base = cachedBaseKey();
        if (customComponentsKey != null) {
            base = base + "|" + customComponentsKey;
        }
        DataComponentPatch patch = stack.componentsPatch();
        if (patch.isEmpty()) {
            cachedCanonicalKey = base;
            return base;
        }
        String suffix = cachedPatchSuffix(patch);
        String computed = suffix.isEmpty() ? base : base + suffix;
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

    private static String cachedPatchSuffix(DataComponentPatch patch) {
        String cached = patchSuffixCache.get(patch);
        if (cached != null) {
            return cached;
        }
        if (patchSuffixCache.size() < patchSuffixCacheCap) {
            return patchSuffixCache.computeIfAbsent(patch, ComponentStackKey::computePatchSuffix);
        }
        return computePatchSuffix(patch);
    }

    private static String componentTypeKey(DataComponentType<?> compType) {
        String cached = componentTypeKeyCache.get(compType);
        if (cached != null) {
            return cached;
        }
        ResourceLocation compLoc = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(compType);
        String computed = compLoc != null ? compLoc.toString() : compType.getClass().getName();
        String prev = componentTypeKeyCache.putIfAbsent(compType, computed);
        return prev != null ? prev : computed;
    }

    private static String computePatchSuffix(DataComponentPatch patch) {
        var entries = patch.entrySet();
        if (entries.size() == 1) {
            Map.Entry<DataComponentType<?>, Optional<?>> single = entries.iterator().next();
            DataComponentType<?> compType = single.getKey();
            if (compType == null || compType.isTransient()) {
                return "";
            }
            String compKey = componentTypeKey(compType);
            Optional<?> val = single.getValue();
            String valStr = val.map(Object::toString).orElse("!<removed>");
            return "|" + compKey + "=" + valStr;
        }
        TreeMap<String, String> sortedPatch = new TreeMap<>();
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : entries) {
            DataComponentType<?> compType = entry.getKey();
            if (compType == null || compType.isTransient()) {
                continue;
            }
            String compKey = componentTypeKey(compType);
            Optional<?> val = entry.getValue();
            sortedPatch.put(compKey, val.map(Object::toString).orElse("!<removed>"));
        }
        if (sortedPatch.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(64).append('|');
        boolean first = true;
        for (var e : sortedPatch.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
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

    /**
     * @return an equal key that wraps the given stack instead — the copy/normalize source of
     * {@code stack} produced equal components (patch maps are COW-shared), so this key's fields
     * remain valid for the new stack reference.
     */
    ComponentStackKey forStack(ContentStack<?, ?> stack) {
        ComponentStackKey copy = new ComponentStackKey(
            type,
            content,
            components,
            canonicalComponents,
            customComponentsKey,
            stack,
            hash
        );
        copy.cachedDisplayId = cachedDisplayId;
        copy.cachedCanonicalKey = cachedCanonicalKey;
        return copy;
    }

    @Override
    public int compareTo(ComponentStackKey other) {
        if (this == other || this.equals(other)) {
            return 0;
        }
        int c = contentTypeId().compareTo(other.contentTypeId());
        if (c != 0) return c;
        c = displayId().compareTo(other.displayId());
        if (c != 0) return c;
        boolean hcA = hasComponents();
        boolean hcB = other.hasComponents();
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
        if (!(o instanceof ComponentStackKey key)) return false;
        if (hash != key.hash || type != key.type) return false;
        if (!contentTypeOf(type).matches(content, key.content)) return false;
        if (!Objects.equals(customComponentsKey, key.customComponentsKey)) return false;
        if (canonicalComponents == key.canonicalComponents) return true;
        // Canonical representatives from different pool generations: fall back to exact comparison.
        return Objects.equals(components, key.components);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return "ComponentStackKey{" + canonicalKey() + "}";
    }

    @SuppressWarnings("unchecked")
    private static ContentType<Object> contentTypeOf(StackType<?, ?> type) {
        return (ContentType<Object>) type.contentType();
    }

    @SuppressWarnings("unchecked")
    private static @Nullable String customComponentsKeyOf(StackType<?, ?> type, Object stackValue) {
        return ((StackType<Object, Object>) type).customComponentsKey(stackValue);
    }

    @SuppressWarnings("unchecked")
    private static boolean hasStackComponents(StackType<?, ?> type, Object stackValue) {
        return ((StackType<Object, Object>) type).hasComponents(stackValue);
    }
}
