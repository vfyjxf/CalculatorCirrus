package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ConcreteCandidateLookup;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cloudlib.api.util.Games;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.neoforge.NeoForgeTypes;
import mezz.jei.api.runtime.IIngredientManager;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Finite, incrementally expandable index of real concrete {@link ContentStack}s seeded by simple
 * recipes, base registries, JEI registered sub-variants, and activated complex-recipe waves.
 *
 * <p>Implements {@link ConcreteCandidateLookup} using the closed {@link ContentDomain} algebra
 * so all {@link InputContent} implementations (simple, predicate, and structural combinators like
 * {@code CompoundContent} / {@code IntersectionContent} / {@code DifferenceComponent}) resolve
 * polymorphically with zero subtype hardcoding.
 */
public final class ConcreteStackIndex implements ConcreteCandidateLookup {

    public static final ConcreteStackIndex empty = new Builder().build();

    private record Entry(ComponentStackKey key, ContentStack<?, ?> stack) {}

    private final Set<ComponentStackKey> seen;
    private final List<Entry> allEntries;
    private final Map<ContentType<?>, List<Entry>> byType;
    private final Map<ContentType<?>, Map<Object, List<Entry>>> byTypeAndObject;

    private ConcreteStackIndex(
        Set<ComponentStackKey> seen,
        List<Entry> allEntries,
        Map<ContentType<?>, List<Entry>> byType,
        Map<ContentType<?>, Map<Object, List<Entry>>> byTypeAndObject
    ) {
        this.seen = seen;
        this.allEntries = allEntries;
        this.byType = byType;
        this.byTypeAndObject = byTypeAndObject;
    }

    public int size() {
        return allEntries.size();
    }

    public boolean isEmpty() {
        return allEntries.isEmpty();
    }

    /**
     * Incrementally inserts a newly produced concrete stack into this index during fixed-point
     * wave propagation. Returns the normalized stack if it was newly added, or {@code null} if
     * an equivalent stack was already present.
     */
    public @Nullable ContentStack<?, ?> addIncremental(@Nullable ContentStack<?, ?> rawStack) {
        if (rawStack == null || rawStack.isEmpty()) {
            return null;
        }
        ContentStack<?, ?> normalized = rawStack.amount() == 1L ? rawStack : rawStack.normalize();
        if (normalized.isEmpty()) {
            return null;
        }
        ComponentStackKey key = ComponentStackKey.ofNormalized(normalized);
        if (!seen.add(key)) {
            return null;
        }
        Entry entry = new Entry(key, normalized);
        allEntries.add(entry);
        ContentType<?> type = normalized.contentType();
        byType.computeIfAbsent(type, k -> new ArrayList<>()).add(entry);
        Object baseObj = normalized.content();
        if (baseObj != null) {
            byTypeAndObject
                    .computeIfAbsent(type, k -> new HashMap<>())
                    .computeIfAbsent(baseObj, k -> new ArrayList<>(2))
                    .add(entry);
        }
        return normalized;
    }

    @Override
    public void forEachInDomain(ContentDomain domain, Consumer<ContentStack<?, ?>> consumer) {
        if (domain == null || domain.isEmpty() || allEntries.isEmpty()) {
            return;
        }
        if (domain instanceof ContentDomain.Unbounded) {
            emitBucket(allEntries, consumer);
            return;
        }
        if (domain instanceof ContentDomain.ByType byTypeDomain) {
            for (var entry : byTypeDomain.perType().entrySet()) {
                ContentType<?> type = entry.getKey();
                Set<Object> allowedObjects = entry.getValue();
                if (allowedObjects == null) {
                    emitBucket(byType.get(type), consumer);
                } else {
                    Map<Object, List<Entry>> objMap = byTypeAndObject.get(type);
                    if (objMap != null) {
                        for (Object obj : allowedObjects) {
                            emitBucket(objMap.get(obj), consumer);
                        }
                    }
                }
            }
        }
    }

    @Override
    public boolean anyInDomain(ContentDomain domain, Predicate<ContentStack<?, ?>> predicate) {
        if (domain == null || domain.isEmpty() || allEntries.isEmpty()) {
            return false;
        }
        if (domain instanceof ContentDomain.Unbounded) {
            return anyInBucket(allEntries, predicate);
        }
        if (domain instanceof ContentDomain.ByType byTypeDomain) {
            for (var entry : byTypeDomain.perType().entrySet()) {
                ContentType<?> type = entry.getKey();
                Set<Object> allowedObjects = entry.getValue();
                if (allowedObjects == null) {
                    if (anyInBucket(byType.get(type), predicate)) {
                        return true;
                    }
                } else {
                    Map<Object, List<Entry>> objMap = byTypeAndObject.get(type);
                    if (objMap != null) {
                        for (Object obj : allowedObjects) {
                            if (anyInBucket(objMap.get(obj), predicate)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    @Override
    public void forEachMatchingObjectInType(
        ContentType<?> contentType,
        Predicate<ContentStack<?, ?>> identityOnlyPredicate,
        Consumer<ContentStack<?, ?>> sink
    ) {
        Map<Object, List<Entry>> objMap = byTypeAndObject.get(contentType);
        if (objMap == null || objMap.isEmpty()) {
            return;
        }
        for (List<Entry> bucket : objMap.values()) {
            if (bucket == null || bucket.isEmpty()) {
                continue;
            }
            boolean matched;
            try {
                matched = identityOnlyPredicate.test(bucket.get(0).stack());
            } catch (RuntimeException | LinkageError ignored) {
                matched = false;
            }
            if (matched) {
                for (int i = 0; i < bucket.size(); i++) {
                    sink.accept(bucket.get(i).stack());
                }
            }
        }
    }

    @Override
    public boolean anyMatchingObjectInType(
        ContentType<?> contentType,
        Predicate<ContentStack<?, ?>> identityOnlyPredicate
    ) {
        Map<Object, List<Entry>> objMap = byTypeAndObject.get(contentType);
        if (objMap == null || objMap.isEmpty()) {
            return false;
        }
        for (List<Entry> bucket : objMap.values()) {
            if (bucket == null || bucket.isEmpty()) {
                continue;
            }
            try {
                if (identityOnlyPredicate.test(bucket.get(0).stack())) {
                    return true;
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        return false;
    }

    private static boolean anyInBucket(@Nullable List<Entry> bucket, Predicate<ContentStack<?, ?>> predicate) {
        if (bucket == null || bucket.isEmpty()) {
            return false;
        }
        for (int i = 0; i < bucket.size(); i++) {
            try {
                if (predicate.test(bucket.get(i).stack())) {
                    return true;
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        return false;
    }

    private static void emitBucket(@Nullable List<Entry> bucket, Consumer<ContentStack<?, ?>> consumer) {
        if (bucket == null || bucket.isEmpty()) {
            return;
        }
        for (int i = 0; i < bucket.size(); i++) {
            try {
                consumer.accept(bucket.get(i).stack());
            } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    /**
     * Polymorphically resolves all concrete {@link ComponentStackKey}s in this index satisfying
     * {@code predicate}, delegating structural decomposition to {@link InputContent#resolveAgainst}.
     */
    public List<ComponentStackKey> findSatisfying(InputContent predicate) {
        if (predicate == null || predicate.isEmpty() || allEntries.isEmpty()) {
            return List.of();
        }
        // Fast path avoids HashSet/sorting allocations for 0- or 1-match predicates (common for DataComponentContent).
        ComponentStackKey[] firstHolder = new ComponentStackKey[1];
        @SuppressWarnings("unchecked")
        HashSet<ComponentStackKey>[] setHolder = new HashSet[1];
        predicate.resolveAgainst(this, stack -> {
            if (stack != null && !stack.isEmpty()) {
                // Entries stored in ConcreteStackIndex are already normalized (amount == 1),
                // so stack.componentKey() returns the cached key directly without re-normalizing.
                ComponentStackKey key = stack.amount() == 1L
                        ? stack.componentKey()
                        : ComponentStackKey.ofNormalized(stack);
                HashSet<ComponentStackKey> set = setHolder[0];
                if (set != null) {
                    set.add(key);
                } else if (firstHolder[0] == null) {
                    firstHolder[0] = key;
                } else if (!firstHolder[0].equals(key)) {
                    HashSet<ComponentStackKey> created = new HashSet<>(16);
                    created.add(firstHolder[0]);
                    created.add(key);
                    setHolder[0] = created;
                }
            }
        });
        HashSet<ComponentStackKey> set = setHolder[0];
        if (set == null) {
            return firstHolder[0] == null ? List.of() : List.of(firstHolder[0]);
        }
        ComponentStackKey[] sorted = set.toArray(new ComponentStackKey[0]);
        Arrays.sort(sorted);
        return List.of(sorted);
    }

    /**
     * Short-circuiting existence test used during fixed-point wave activation to avoid scanning
     * the entire universe once a single satisfying concrete stack is found.
     */
    public boolean hasAnySatisfying(InputContent predicate) {
        if (predicate == null || predicate.isEmpty() || allEntries.isEmpty()) {
            return false;
        }
        return predicate.hasAnyMatchAgainst(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private final Set<ComponentStackKey> seen = new HashSet<>(4096);
        private final List<Entry> entries = new ArrayList<>(4096);

        public Builder add(@Nullable ContentStack<?, ?> rawStack) {
            if (rawStack == null || rawStack.isEmpty()) {
                return this;
            }
            ContentStack<?, ?> normalized = rawStack.amount() == 1L ? rawStack : rawStack.normalize();
            if (normalized.isEmpty()) {
                return this;
            }
            ComponentStackKey key = normalized.componentKey();
            if (seen.add(key)) {
                entries.add(new Entry(key, normalized));
            }
            return this;
        }

        /**
         * Fast-path insertion when caller already normalized the stack and computed its
         * {@link ComponentStackKey} on a worker thread (avoids re-normalizing 55k+ stacks).
         */
        public Builder addNormalized(ComponentStackKey key, ContentStack<?, ?> normalized) {
            if (seen.add(key)) {
                entries.add(new Entry(key, normalized));
            }
            return this;
        }

        public Builder addAll(@Nullable Collection<? extends ContentStack<?, ?>> stacks) {
            if (stacks == null || stacks.isEmpty()) {
                return this;
            }
            for (ContentStack<?, ?> stack : stacks) {
                add(stack);
            }
            return this;
        }

        public Builder addRegisteredResources() {
            boolean addedFromContentApi = false;
            try {
                ContentApi contentApi = ContentApi.instance();
                for (ContentType<?> contentType : contentApi.contentTypes()) {
                    if (!contentType.hasRegistry() || !contentApi.hasStackType(contentType)) {
                        continue;
                    }
                    collectRegistryStacks(contentApi, contentType);
                    addedFromContentApi = true;
                }
            } catch (RuntimeException | LinkageError ignored) {}

            if (!addedFromContentApi) {
                try {
                    for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
                        Item item = BuiltInRegistries.ITEM.get(id);
                        if (item != null && !item.getDefaultInstance().isEmpty()) {
                            add(ContentStack.fromStack(item.getDefaultInstance()));
                        }
                    }
                } catch (RuntimeException | LinkageError ignored) {}
            }
            return this;
        }

        public Builder addJeiRegisteredVariants() {
            try {
                IIngredientManager manager = CirrusJeiPlugin.ingredientManagerOrNull();
                if (manager == null) {
                    return this;
                }
                for (ItemStack stack : manager.getAllIngredients(VanillaTypes.ITEM_STACK)) {
                    if (stack != null && !stack.isEmpty()) {
                        ItemStack unit = stack.getCount() == 1 ? stack : stack.copyWithCount(1);
                        add(ContentStack.fromStack(unit));
                    }
                }
                for (FluidStack fluid : manager.getAllIngredients(NeoForgeTypes.FLUID_STACK)) {
                    if (fluid != null && !fluid.isEmpty()) {
                        FluidStack unit = fluid.getAmount() == 1 ? fluid : fluid.copyWithAmount(1);
                        add(ContentStack.fromStack(unit));
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {}
            return this;
        }

        @SuppressWarnings("unchecked")
        private <T, S> void collectRegistryStacks(ContentApi contentApi, ContentType<T> contentType) {
            Registry<T> registry = resolveRegistry(contentType);
            if (registry == null) {
                return;
            }
            StackType<T, S> stackType = (StackType<T, S>) contentApi.getStackType(contentType);
            for (T value : registry) {
                if (value == null || contentType.isEmpty(value)) {
                    continue;
                }
                if (value instanceof Fluid fluid && CirrusContentBridge.isNonSourceFlowingFluid(fluid)) {
                    continue;
                }
                ContentStack<T, S> stack = ContentStack.fromContent(stackType, value, 1L);
                if (!stack.isEmpty()) {
                    add(stack);
                }
            }
        }

        @SuppressWarnings("unchecked")
        private static <T> @Nullable Registry<T> resolveRegistry(ContentType<T> contentType) {
            var registryKey = contentType.getRegistryKey();
            if (registryKey == null) {
                return null;
            }
            try {
                RegistryAccess access = Games.registryAccess();
                if (access != null) {
                    Optional<Registry<T>> reg = access.registry(registryKey);
                    if (reg.isPresent()) {
                        return reg.get();
                    }
                }
            } catch (RuntimeException ignored) {}
            try {
                Registry<?> raw = BuiltInRegistries.REGISTRY.get(registryKey.location());
                if (raw != null) {
                    return (Registry<T>) raw;
                }
            } catch (RuntimeException ignored) {}
            return null;
        }

        public ConcreteStackIndex build() {
            Map<ContentType<?>, List<Entry>> byType = new HashMap<>();
            Map<ContentType<?>, Map<Object, List<Entry>>> byTypeAndObject = new HashMap<>();
            for (Entry e : entries) {
                ContentType<?> type = e.stack().contentType();
                byType.computeIfAbsent(type, k -> new ArrayList<>()).add(e);
                Object baseObj = e.stack().content();
                if (baseObj != null) {
                    byTypeAndObject
                            .computeIfAbsent(type, k -> new HashMap<>())
                            .computeIfAbsent(baseObj, k -> new ArrayList<>(2))
                            .add(e);
                }
            }
            return new ConcreteStackIndex(seen, entries, byType, byTypeAndObject);
        }
    }
}
