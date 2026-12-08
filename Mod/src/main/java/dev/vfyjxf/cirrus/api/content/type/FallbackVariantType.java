package dev.vfyjxf.cirrus.api.content.type;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

record FallbackVariantType<T, S>(Namespace typeId, StackType<T, S> stackType) implements VariantType<T, S> {

    private static final ConcurrentHashMap<StackType<?, ?>, FallbackVariantType<?, ?>> cache = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    static <T, S> FallbackVariantType<T, S> of(StackType<T, S> stackType) {
        return (FallbackVariantType<T, S>) cache.computeIfAbsent(stackType, st -> {
            Namespace stackTypeId = st.typeId();
            Namespace typeId = Namespace.of(stackTypeId.root(), "fallback_" + stackTypeId.path());
            return new FallbackVariantType<>(typeId, st);
        });
    }

    @Override
    public boolean isFallback() {
        return true;
    }

    @Override
    public S copyWithIdentity(S stack) {
        if (stackType.isEmpty(stack)) {
            return stack;
        }
        S bare = stackType.wildcard(stack);
        long amount = stackType.getAmount(stack);
        return stackType.getAmount(bare) == amount ? bare : stackType.copyWithAmount(bare, amount);
    }

    @Override
    public boolean matchesVariantIdentity(S stack1, S stack2) {
        return true;
    }

    @Override
    public int hashIdentity(S stack) {
        return 0;
    }

    @Override
    public boolean hasNonIdentityComponents(S stack) {
        return stackType.hasComponents(stack);
    }

    @Override
    public @Nullable String identityKey(S stack) {
        return null;
    }
}
