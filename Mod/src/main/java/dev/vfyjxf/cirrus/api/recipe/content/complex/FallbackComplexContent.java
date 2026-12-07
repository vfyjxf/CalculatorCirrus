package dev.vfyjxf.cirrus.api.recipe.content.complex;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JavaOps;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ConcreteCandidateLookup;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cloudlib.api.util.Games;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;
import net.neoforged.neoforge.common.crafting.IngredientType;
import org.jetbrains.annotations.Range;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public class FallbackComplexContent implements ComplexContent {

    private static final ConcurrentHashMap<Class<?>, Boolean> overridesEqualsCache = new ConcurrentHashMap<>();
    private static volatile @Nullable CachedRegistryOps cachedRegistryOps;

    private record CachedRegistryOps(RegistryAccess access, DynamicOps<Object> ops) {}

    public static InputContent from(ICustomIngredient ingredient, long amount, float chance) {
        if (amount < 0) return empty;
        return new FallbackComplexContent(ingredient, amount, chance);
    }

    private final ICustomIngredient ingredient;
    private final long amount;
    private final float chance;
    private volatile @Nullable Object structuralKey;

    FallbackComplexContent(ICustomIngredient ingredient, long amount, float chance) {
        Checks.checkRangeClosed(chance, 0, 1);
        this.ingredient = ingredient;
        this.amount = amount;
        this.chance = chance;
    }

    public ICustomIngredient ingredient() {
        return ingredient;
    }

    private static boolean overridesEquals(Class<?> cls) {
        return overridesEqualsCache.computeIfAbsent(cls, c -> {
            try {
                return c.getMethod("equals", Object.class).getDeclaringClass() != Object.class;
            } catch (NoSuchMethodException ignored) {
                return false;
            }
        });
    }

    private Object structuralKey() {
        Object cached = structuralKey;
        if (cached != null) {
            return cached;
        }
        Object computed = computeStructuralKey(ingredient);
        structuralKey = computed;
        return computed;
    }

    private static DynamicOps<Object> serializationOps() {
        try {
            RegistryAccess access = Games.registryAccess();
            if (access != null) {
                CachedRegistryOps current = cachedRegistryOps;
                if (current != null && current.access == access) {
                    return current.ops;
                }
                DynamicOps<Object> ops = RegistryOps.create(JavaOps.INSTANCE, access);
                cachedRegistryOps = new CachedRegistryOps(access, ops);
                return ops;
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return JavaOps.INSTANCE;
    }

    @SuppressWarnings("unchecked")
    private static Object computeStructuralKey(ICustomIngredient ingredient) {
        if (overridesEquals(ingredient.getClass())) {
            return ingredient;
        }
        try {
            IngredientType<?> type = ingredient.getType();
            Codec<ICustomIngredient> codec = (Codec<ICustomIngredient>) type.codec().codec();
            DynamicOps<Object> ops = serializationOps();
            var encoded = codec.encodeStart(ops, ingredient).result();
            if (encoded.isEmpty() && ops != JavaOps.INSTANCE) {
                encoded = codec.encodeStart(JavaOps.INSTANCE, ingredient).result();
            }
            if (encoded.isPresent()) {
                return new EncodedIngredientKey(type, encoded.get());
            }
        } catch (RuntimeException ignored) {
            // Fall back to identity if a custom ingredient's codec cannot encode via JavaOps/RegistryOps.
        }
        return ingredient;
    }

    private record EncodedIngredientKey(IngredientType<?> type, Object encoded) {}

    @Override
    public boolean isEmpty() {
        return false;
    }

    @Override
    public @Range(from = 0, to = Long.MAX_VALUE) long amount() {
        return amount;
    }

    @Override
    public @Range(from = 0, to = 1) float chance() {
        return chance;
    }

    @Override
    public InputContent copy() {
        return new FallbackComplexContent(ingredient, amount, chance);
    }

    @Override
    public InputContent copyWithAmount(long amount) {
        return new FallbackComplexContent(ingredient, amount, chance);
    }

    @Override
    public InputContent copyWithChance(float chance) {
        return new FallbackComplexContent(ingredient, amount, chance);
    }

    @Override
    public InputContent copyWithAmountAndChance(long amount, float chance) {
        if (this.amount == amount && Float.compare(this.chance, chance) == 0) {
            return this;
        }
        return new FallbackComplexContent(ingredient, amount, chance);
    }

    @Override
    public boolean mergeable(RecipeContent content) {
        if (!(content instanceof FallbackComplexContent other)) return false;
        return this.ingredient == other.ingredient || Objects.equals(structuralKey(), other.structuralKey());
    }

    @Override
    public boolean satisfy(ContentVariant actual) {
        return switch (actual) {
            case ContentStack<?, ?> stack -> stack.isItem() && ingredient.test(stack.<Item, ItemStack>cast().value());
            case ContentKind<?> kind -> kind.isItem() && ingredient.test(kind.type().cast().toItemStack(kind.value()));
            default -> false;
        };
    }

    private static final ContentDomain itemDomain = ContentDomain.ofType(CirrusTypes.Contents.item);

    private boolean testItemStack(ContentStack<?, ?> stack) {
        return stack.value() instanceof ItemStack itemStack && ingredient.test(itemStack);
    }

    @Override
    public ContentDomain contentDomain() {
        return itemDomain;
    }

    @Override
    public void resolveAgainst(ConcreteCandidateLookup lookup, Consumer<ContentStack<?, ?>> sink) {
        boolean simple = false;
        try {
            simple = ingredient.isSimple();
        } catch (RuntimeException | LinkageError ignored) {}
        if (simple) {
            lookup.forEachMatchingObjectInType(CirrusTypes.Contents.item, this::testItemStack, sink);
            return;
        }
        lookup.forEachInDomain(itemDomain, stack -> {
            if (testItemStack(stack)) {
                sink.accept(stack);
            }
        });
    }

    @Override
    public boolean hasAnyMatchAgainst(ConcreteCandidateLookup lookup) {
        boolean simple = false;
        try {
            simple = ingredient.isSimple();
        } catch (RuntimeException | LinkageError ignored) {}
        if (simple) {
            return lookup.anyMatchingObjectInType(CirrusTypes.Contents.item, this::testItemStack);
        }
        return lookup.anyInDomain(itemDomain, this::testItemStack);
    }

    @Override
    public RecipeContentType<? extends RecipeContent> recipeType() {
        return RecipeContentType.COMPLEX;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FallbackComplexContent that)) return false;
        return amount == that.amount
                && Float.compare(that.chance, chance) == 0
                && (ingredient == that.ingredient || Objects.equals(structuralKey(), that.structuralKey()));
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(structuralKey());
        result = 31 * result + Long.hashCode(amount);
        result = 31 * result + Float.hashCode(chance);
        return result;
    }
}
