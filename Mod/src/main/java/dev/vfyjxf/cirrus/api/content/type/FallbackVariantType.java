package dev.vfyjxf.cirrus.api.content.type;

import dev.vfyjxf.cloudlib.api.util.Namespace;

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
    public S copyWithIdentity(S stack) {
        return stackType.copy(stack);
    }

    @Override
    public boolean matchesVariantIdentity(S stack1, S stack2) {
        return true;
    }

    @Override
    public int hashIdentity(S stack) {
        return 0;
    }
}
