package dev.vfyjxf.cirrus.api.content.type;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.PotionItem;
import org.jspecify.annotations.Nullable;

/**
 * Items like {@link EnchantedBookItem} and {@link PotionItem}  usually have only one item instance,
 * they share the same item instance, and special data on the ItemStack,
 * such as {@link DataComponents#POTION_CONTENTS}, determines what exactly they are.
 *
 * @see dev.vfyjxf.cirrus.api.register.ContentVariantRegister
 * @see dev.vfyjxf.cirrus.api.content.ContentApi#findVariantType(StackType, Object)
 */
public interface VariantType<T, S> {

    static <T, S> VariantType<T, S> fallback(StackType<T, S> stackType) {
        return FallbackVariantType.of(stackType);
    }

    Namespace typeId();

    default ContentType<T> contentType() {
        return stackType().contentType();
    }

    StackType<T, S> stackType();

    S copyWithIdentity(S stack);

    /**
     * Checks if two stacks are the same variant identity.
     *
     * @param stack1 the first stack
     * @param stack2 the second stack
     * @return true if the two stacks are the same variant identity, false otherwise.
     * @implNote shouldn't check identity base ({@link StackType#getContent(Object)})
     */
    boolean matchesVariantIdentity(S stack1, S stack2);

    int hashIdentity(S stack);

    /**
     * @return {@code true} only for the default fallback variant that adds no variant identity
     * beyond {@link StackType#getContent(Object)}.
     */
    default boolean isFallback() {
        return false;
    }

    /**
     * Checks whether {@code stack} carries any non-identity components beyond this variant's
     * identity.
     */
    default boolean hasNonIdentityComponents(S stack) {
        S identityStack = copyWithIdentity(stack);
        if (stackType().isEmpty(identityStack)) {
            return stackType().hasComponents(stack);
        }
        return !stackType().matches(stack, identityStack, this, MatchStrategy.identityAndComponent);
    }

    /**
     * Deterministic canonical string describing this stack's variant identity, or {@code null} if
     * this variant adds no identity beyond the base content.
     */
    default @Nullable String identityKey(S stack) {
        S identityStack = copyWithIdentity(stack);
        if (stackType().isEmpty(identityStack)) {
            return null;
        }
        return stackType().describeComponents(identityStack);
    }

}
