package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.util.TagLookup;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.EmptyRecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.planning.adapter.DropReason;
import dev.vfyjxf.cloudlib.api.util.Games;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class CirrusContentBridge {

    private CirrusContentBridge() {}

    /**
     * Thread-safe per-capture interner that deduplicates tag expansions, deferred predicate
     * candidate lists, and predicate wrappers across all parallel capture chunks so downstream
     * normalizer and compiler stages receive shared immutable list instances.
     */
    public static final class CaptureInterner {
        private static final List<ComponentStackKey> emptyTagSentinel = List.of();
        private final ConcurrentHashMap<TagKey<?>, List<ComponentStackKey>> tagCandidates = new ConcurrentHashMap<>(512);
        private final ConcurrentHashMap<InputContent, CompletableFuture<List<ComponentStackKey>>> predicateCandidates = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<InputContent, SlotResourcePredicate> slotPredicates = new ConcurrentHashMap<>(256);
        private final ConcurrentHashMap<StackListCacheKey, InternedStackList> stackLists = new ConcurrentHashMap<>(1024);

        private record StackListCacheKey(@Nullable ContentType<?> homogeneousType, List<ComponentStackKey> candidates) {}

        record InternedStackList(Optional<TagKey<?>> tag, List<ComponentStackKey> candidates) {}

        @Nullable
        InternedStackList getStackList(@Nullable ContentType<?> homogeneousType, List<ComponentStackKey> candidates) {
            return stackLists.get(new StackListCacheKey(homogeneousType, candidates));
        }

        InternedStackList putStackList(
            @Nullable ContentType<?> homogeneousType,
            Optional<TagKey<?>> tag,
            List<ComponentStackKey> candidates
        ) {
            InternedStackList entry = new InternedStackList(tag, candidates);
            InternedStackList prev = stackLists.putIfAbsent(new StackListCacheKey(homogeneousType, candidates), entry);
            return prev != null ? prev : entry;
        }

        @Nullable
        List<ComponentStackKey> getTagCandidates(TagKey<?> tagKey) {
            return tagCandidates.get(tagKey);
        }

        List<ComponentStackKey> putTagCandidates(TagKey<?> tagKey, List<ComponentStackKey> candidates) {
            List<ComponentStackKey> val = candidates.isEmpty() ? emptyTagSentinel : candidates;
            List<ComponentStackKey> prev = tagCandidates.putIfAbsent(tagKey, val);
            return prev != null ? prev : val;
        }

        List<ComponentStackKey> resolveCandidates(InputContent predicate, ConcreteStackIndex universe) {
            CompletableFuture<List<ComponentStackKey>> existing = predicateCandidates.get(predicate);
            if (existing != null) {
                return existing.join();
            }
            CompletableFuture<List<ComponentStackKey>> created = new CompletableFuture<>();
            CompletableFuture<List<ComponentStackKey>> prev = predicateCandidates.putIfAbsent(predicate, created);
            if (prev != null) {
                return prev.join();
            }
            try {
                List<ComponentStackKey> computed = universe.findSatisfying(predicate);
                created.complete(computed);
                return computed;
            } catch (Throwable t) {
                predicateCandidates.remove(predicate, created);
                created.completeExceptionally(t);
                throw t;
            }
        }

        SlotResourcePredicate internSlotPredicate(InputContent predicate) {
            SlotResourcePredicate cached = slotPredicates.get(predicate);
            if (cached != null) {
                return cached;
            }
            SlotResourcePredicate created = asSlotPredicate(predicate);
            SlotResourcePredicate prev = slotPredicates.putIfAbsent(predicate, created);
            return prev != null ? prev : created;
        }
    }

    public record DeferredPredicateSlot(
        InputContent predicateInput,
        long amount,
        boolean catalyst,
        int durabilityCost,
        int maxDurability
    ) {}

    public record InputMapping(
        @Nullable RawIngredientSlot slot,
        @Nullable RawOutputSlot catalystReturnOutput,
        @Nullable Namespace valueTypeId,
        double valueAmount,
        @Nullable DropReason dropReason,
        @Nullable DeferredPredicateSlot deferredPredicate
    ) {
        public static InputMapping empty() {
            return new InputMapping(null, null, null, 0.0, null, null);
        }

        public static InputMapping slot(RawIngredientSlot slot, @Nullable RawOutputSlot catalystReturn) {
            return new InputMapping(slot, catalystReturn, null, 0.0, null, null);
        }

        public static InputMapping value(Namespace valueTypeId, double amount) {
            return new InputMapping(null, null, valueTypeId, amount, null, null);
        }

        public static InputMapping dropped(DropReason reason) {
            return new InputMapping(null, null, null, 0.0, reason, null);
        }

        public static InputMapping deferred(DeferredPredicateSlot deferred) {
            return new InputMapping(null, null, null, 0.0, null, deferred);
        }
    }

    public record OutputMapping(
        @Nullable RawOutputSlot slot,
        @Nullable Namespace valueTypeId,
        double valueAmount,
        @Nullable DropReason dropReason
    ) {
        public static OutputMapping empty() {
            return new OutputMapping(null, null, 0.0, null);
        }

        public static OutputMapping slot(RawOutputSlot slot) {
            return new OutputMapping(slot, null, 0.0, null);
        }

        public static OutputMapping value(Namespace valueTypeId, double amount) {
            return new OutputMapping(null, valueTypeId, amount, null);
        }

        public static OutputMapping dropped(DropReason reason) {
            return new OutputMapping(null, null, 0.0, reason);
        }
    }

    public static Optional<ComponentStackKey> toConcreteKey(@Nullable ContentStack<?, ?> stack) {
        return Optional.ofNullable(toConcreteKeyOrNull(stack));
    }

    private static @Nullable ComponentStackKey toConcreteKeyOrNull(@Nullable ContentStack<?, ?> stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        if (stack.content() instanceof Fluid fluid) {
            Fluid source = canonicalSourceFluid(fluid);
            if (source == null) {
                return null;
            }
            if (source != fluid) {
                if (stack.value() instanceof FluidStack fs) {
                    return toKey(fs).orElse(null);
                }
                return ComponentStackKey.ofFluid(source);
            }
        }
        return ComponentStackKey.ofNormalized(stack);
    }

    public static Optional<ComponentStackKey> toKey(@Nullable ItemStack stack) {
        return ComponentStackKey.fromItemStack(stack);
    }

    public static Optional<ComponentStackKey> toKey(@Nullable FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        Fluid fluid = stack.getFluid();
        Fluid source = canonicalSourceFluid(fluid);
        if (source == null) {
            return Optional.empty();
        }
        if (source != fluid) {
            FluidStack normalized = new FluidStack(source.builtInRegistryHolder(), 1, stack.getComponentsPatch());
            return ComponentStackKey.fromFluidStack(normalized);
        }
        return ComponentStackKey.fromFluidStack(stack);
    }

    static boolean isNonSourceFlowingFluid(@Nullable Fluid fluid) {
        return fluid instanceof FlowingFluid flowing && !flowing.isSource(flowing.defaultFluidState());
    }

    static @Nullable Fluid canonicalSourceFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) {
            return null;
        }
        if (fluid instanceof FlowingFluid flowing && !flowing.isSource(flowing.defaultFluidState())) {
            Fluid source = flowing.getSource();
            if (source == null || source == Fluids.EMPTY) {
                return null;
            }
            return source;
        }
        return fluid;
    }

    public static InputMapping mapInput(@Nullable InputContent input, int durabilityCost) {
        return mapInput(input, durabilityCost, (CaptureInterner) null);
    }

    public static InputMapping mapInput(
        @Nullable InputContent input,
        int durabilityCost,
        @Nullable CaptureInterner interner
    ) {
        if (input == null || input.isEmpty() || input instanceof EmptyRecipeContent) {
            return InputMapping.empty();
        }
        if (!input.constantly()) {
            return InputMapping.dropped(DropReason.probabilistic);
        }
        boolean catalyst = input.notConsumed();

        if (input instanceof ValueContent<?> value) {
            Namespace valueTypeId = value.type().typeId();
            return catalyst ? InputMapping.empty() : InputMapping.value(valueTypeId, (double) value.amount());
        }

        long amount = input.amount();
        if (amount <= 0L) {
            return InputMapping.dropped(DropReason.invalidAmount);
        }

        if (input instanceof DurabilityContent durabilityContent) {
            int effectiveCost = Math.max(durabilityCost, durabilityContent.durabilityCost());
            InputMapping base = mapInput(durabilityContent.ingredient(), 0, interner);
            if (base.dropReason() != null) {
                return base;
            }
            if (base.deferredPredicate() != null) {
                DeferredPredicateSlot d = base.deferredPredicate();
                int maxDur = durabilityContent.maxDurability();
                return InputMapping.deferred(
                    new DeferredPredicateSlot(
                        d.predicateInput(),
                        amount,
                        catalyst || (maxDur > 0 && effectiveCost > 0),
                        maxDur > 0 && effectiveCost > 0 ? effectiveCost : 0,
                        maxDur > 0 && effectiveCost > 0 ? maxDur : 0
                    )
                );
            }
            RawIngredientSlot baseSlot = base.slot();
            if (baseSlot == null) {
                return InputMapping.dropped(DropReason.complexSlot);
            }
            int maxDur = durabilityContent.maxDurability();
            if (maxDur > 0 && effectiveCost > 0) {
                return InputMapping.slot(
                    new RawIngredientSlot(
                        baseSlot.tagKey(),
                        baseSlot.candidates(),
                        amount,
                        baseSlot.matchMode(),
                        effectiveCost,
                        maxDur
                    ),
                    null
                );
            }
            if (catalyst) {
                return buildListInput(baseSlot.tagKey(), baseSlot.candidates(), amount, true);
            }
            return InputMapping.slot(
                new RawIngredientSlot(baseSlot.tagKey(), baseSlot.candidates(), amount, baseSlot.matchMode()),
                null
            );
        }

        if (input instanceof EnergyToolContent energyTool) {
            InputMapping base = mapInput(energyTool.ingredient(), 0, interner);
            if (base.dropReason() != null) {
                return base;
            }
            long maxCap = energyTool.maxCapacity();
            long rawCost = energyTool.energyCost();
            if (base.deferredPredicate() != null) {
                DeferredPredicateSlot d = base.deferredPredicate();
                int scaledCap = 0;
                int scaledCost = 0;
                if (maxCap > 0L && rawCost > 0L) {
                    if (maxCap <= Integer.MAX_VALUE && rawCost <= Integer.MAX_VALUE) {
                        scaledCap = (int) maxCap;
                        scaledCost = (int) rawCost;
                    } else {
                        long divisor = Math.max(1L, (maxCap + Integer.MAX_VALUE - 1L) / Integer.MAX_VALUE);
                        scaledCap = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, maxCap / divisor));
                        scaledCost = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, (rawCost + divisor - 1L) / divisor));
                    }
                }
                return InputMapping.deferred(
                    new DeferredPredicateSlot(d.predicateInput(), amount, true, scaledCost, scaledCap)
                );
            }
            RawIngredientSlot baseSlot = base.slot();
            if (baseSlot == null) {
                return InputMapping.dropped(DropReason.complexSlot);
            }
            if (maxCap > 0L && rawCost > 0L) {
                int scaledCap;
                int scaledCost;
                if (maxCap <= Integer.MAX_VALUE && rawCost <= Integer.MAX_VALUE) {
                    scaledCap = (int) maxCap;
                    scaledCost = (int) rawCost;
                } else {
                    long divisor = Math.max(1L, (maxCap + Integer.MAX_VALUE - 1L) / Integer.MAX_VALUE);
                    scaledCap = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, maxCap / divisor));
                    scaledCost = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, (rawCost + divisor - 1L) / divisor));
                }
                return InputMapping.slot(
                    new RawIngredientSlot(
                        baseSlot.tagKey(),
                        baseSlot.candidates(),
                        amount,
                        baseSlot.matchMode(),
                        scaledCost,
                        scaledCap
                    ),
                    null
                );
            }
            return buildListInput(baseSlot.tagKey(), baseSlot.candidates(), amount, true);
        }

        if (input instanceof StackContent<?, ?> stackContent) {
            SlotMatchMode mode = toSlotMatchModeOrNull(stackContent.matchStrategy());
            if (mode == null) {
                return InputMapping.dropped(DropReason.unsupportedMatchStrategy);
            }
            ContentStack<?, ?> rawStack = stackContent.content();
            if (rawStack == null || rawStack.isEmpty()) {
                return InputMapping.dropped(DropReason.invalidStack);
            }
            ComponentStackKey key = toConcreteKeyOrNull(rawStack);
            if (key == null) {
                return InputMapping.dropped(DropReason.invalidStack);
            }
            if (mode == SlotMatchMode.identity) {
                key = key.withoutComponents();
            }
            if (durabilityCost > 0) {
                int maxDur = DurabilityContent.resolveMaxDurability(rawStack);
                if (maxDur > 0) {
                    return InputMapping.slot(
                        new RawIngredientSlot(
                            Optional.empty(),
                            List.of(key),
                            amount,
                            mode,
                            durabilityCost,
                            maxDur
                        ),
                        null
                    );
                }
            }
            RawOutputSlot returnOut = catalyst ? new RawOutputSlot(key, amount) : null;
            return InputMapping.slot(new RawIngredientSlot(Optional.empty(), List.of(key), amount, mode), returnOut);
        }

        if (input instanceof TagStackContent<?> tagContent) {
            return mapTagInput(tagContent, amount, catalyst, interner);
        }

        if (input instanceof StackListContent listContent) {
            return mapUntypedStackListInput(listContent, amount, catalyst, interner);
        }

        if (input instanceof TypedStackListContent<?, ?> typedList) {
            return mapTypedStackListInput(typedList, amount, catalyst, interner);
        }

        if (input instanceof ComplexContent complex) {
            if (!complex.isEnumerable()) {
                return InputMapping.deferred(
                    new DeferredPredicateSlot(
                        complex.copyWithAmountAndChance(1L, InputContent.MAX_CHANCE),
                        amount,
                        catalyst,
                        durabilityCost,
                        0
                    )
                );
            }
            LinkedHashSet<ComponentStackKey> candidates = new LinkedHashSet<>();
            for (ContentVariant variant : complex.enumerate()) {
                if (!(variant instanceof ContentStack<?, ?> stack)) {
                    return InputMapping.deferred(
                        new DeferredPredicateSlot(
                            complex.copyWithAmountAndChance(1L, InputContent.MAX_CHANCE),
                            amount,
                            catalyst,
                            durabilityCost,
                            0
                        )
                    );
                }
                Optional<ComponentStackKey> key = toConcreteKey(stack);
                if (key.isEmpty()) {
                    return InputMapping.dropped(DropReason.invalidStack);
                }
                candidates.add(key.get());
            }
            if (candidates.isEmpty()) {
                return InputMapping.dropped(DropReason.emptySlotCandidates);
            }
            return buildListInput(Optional.empty(), List.copyOf(candidates), amount, catalyst);
        }

        return InputMapping.dropped(DropReason.unknownKind);
    }

    /**
     * Resolves a {@link DeferredPredicateSlot} against a finite {@link ConcreteStackIndex} using
     * only the general {@link InputContent} predicate contract (zero subtype branching).
     */
    public static InputMapping resolveDeferredPredicate(
        DeferredPredicateSlot deferred,
        ConcreteStackIndex universe
    ) {
        return resolveDeferredPredicate(deferred, universe, null);
    }

    public static InputMapping resolveDeferredPredicate(
        DeferredPredicateSlot deferred,
        ConcreteStackIndex universe,
        @Nullable CaptureInterner interner
    ) {
        Objects.requireNonNull(deferred, "deferred");
        Objects.requireNonNull(universe, "universe");
        InputContent predInput = deferred.predicateInput();
        List<ComponentStackKey> candidates = interner != null
                ? interner.resolveCandidates(predInput, universe)
                : universe.findSatisfying(predInput);
        SlotResourcePredicate predicate = interner != null
                ? interner.internSlotPredicate(predInput)
                : asSlotPredicate(predInput);
        return buildPredicateInput(
            candidates,
            deferred.amount(),
            deferred.catalyst(),
            deferred.durabilityCost(),
            deferred.maxDurability(),
            predicate
        );
    }

    /**
     * Convenience single-call mapper that immediately resolves non-enumerable predicates against
     * the supplied finite concrete stack universe.
     */
    public static InputMapping mapInput(
        @Nullable InputContent input,
        int durabilityCost,
        @Nullable ConcreteStackIndex universe
    ) {
        InputMapping firstPass = mapInput(input, durabilityCost);
        if (firstPass.deferredPredicate() != null) {
            return resolveDeferredPredicate(
                firstPass.deferredPredicate(),
                universe == null ? ConcreteStackIndex.empty : universe
            );
        }
        return firstPass;
    }

    /**
     * Extracts all concrete {@link ContentStack}s observed inside an input or output content
     * without fabricating stacks for non-enumerable {@link ComplexContent}s.
     */
    public static void collectConcreteInputStacks(@Nullable InputContent input, Consumer<ContentStack<?, ?>> sink) {
        if (input == null || input.isEmpty() || input instanceof EmptyRecipeContent || input instanceof ValueContent<?>) {
            return;
        }
        if (input instanceof StackContent<?, ?> stackContent) {
            ContentStack<?, ?> stack = stackContent.content();
            if (stack != null && !stack.isEmpty()) {
                sink.accept(stack);
            }
        } else if (input instanceof StackListContent listContent) {
            for (ContentStack<?, ?> stack : listContent.stacks()) {
                if (stack != null && !stack.isEmpty()) {
                    sink.accept(stack);
                }
            }
        } else if (input instanceof TypedStackListContent<?, ?> typedList) {
            for (ContentStack<?, ?> stack : typedList.stacks()) {
                if (stack != null && !stack.isEmpty()) {
                    sink.accept(stack);
                }
            }
        } else if (input instanceof DurabilityContent dur) {
            collectConcreteInputStacks(dur.ingredient(), sink);
        } else if (input instanceof EnergyToolContent tool) {
            collectConcreteInputStacks(tool.ingredient(), sink);
        } else if (input instanceof CompoundContent compound) {
            for (InputContent child : compound.contents()) {
                collectConcreteInputStacks(child, sink);
            }
        } else if (input instanceof DifferenceComponent diff) {
            collectConcreteInputStacks(diff.required(), sink);
        } else if (input instanceof IntersectionContent inter) {
            for (InputContent child : inter.contents()) {
                collectConcreteInputStacks(child, sink);
            }
        } else if (input instanceof ComplexContent complex && complex.isEnumerable()) {
            for (ContentVariant variant : complex.enumerate()) {
                if (variant instanceof ContentStack<?, ?> stack && !stack.isEmpty()) {
                    sink.accept(stack);
                }
            }
        }
    }

    public static void collectConcreteOutputStacks(@Nullable OutputContent output, Consumer<ContentStack<?, ?>> sink) {
        if (output == null || output.isEmpty() || output instanceof EmptyRecipeContent || output instanceof ValueContent<?>) {
            return;
        }
        if (output instanceof StackContent<?, ?> stackContent) {
            ContentStack<?, ?> stack = stackContent.content();
            if (stack != null && !stack.isEmpty()) {
                sink.accept(stack);
            }
        }
    }

    public static SlotResourcePredicate asSlotPredicate(InputContent input) {
        return new InputContentSlotPredicate(input.copyWithAmountAndChance(1L, InputContent.MAX_CHANCE));
    }

    private static InputMapping buildPredicateInput(
        List<ComponentStackKey> candidates,
        long amount,
        boolean catalyst,
        int durabilityCost,
        int maxDurability,
        SlotResourcePredicate predicate
    ) {
        if (durabilityCost > 0 && maxDurability > 0) {
            return InputMapping.slot(
                new RawIngredientSlot(
                    Optional.empty(),
                    candidates,
                    amount,
                    SlotMatchMode.identityAndComponent,
                    durabilityCost,
                    maxDurability,
                    Optional.of(predicate)
                ),
                null
            );
        }
        if (catalyst) {
            if (candidates.size() == 1) {
                ComponentStackKey only = candidates.get(0);
                return InputMapping.slot(
                    new RawIngredientSlot(
                        Optional.empty(),
                        candidates,
                        amount,
                        SlotMatchMode.identityAndComponent,
                        0,
                        0,
                        Optional.of(predicate)
                    ),
                    new RawOutputSlot(only, amount)
                );
            }
            return InputMapping.slot(
                new RawIngredientSlot(
                    Optional.empty(),
                    candidates,
                    0L,
                    SlotMatchMode.identityAndComponent,
                    0,
                    1,
                    Optional.of(predicate)
                ),
                null
            );
        }
        return InputMapping.slot(
            new RawIngredientSlot(
                Optional.empty(),
                candidates,
                amount,
                SlotMatchMode.identityAndComponent,
                0,
                0,
                Optional.of(predicate)
            ),
            null
        );
    }

    private static final class InputContentSlotPredicate implements SlotResourcePredicate {

        private static final int maxCacheEntries = 256;

        private final InputContent input;
        private final ContentDomain domain;
        private final String signature;
        private final ConcurrentHashMap<ComponentStackKey, Boolean> cache = new ConcurrentHashMap<>(16);

        private InputContentSlotPredicate(InputContent input) {
            this.input = input;
            this.domain = input.contentDomain();
            this.signature = buildSignature(input, domain);
        }

        @Override
        public boolean matches(ComponentStackKey candidate) {
            if (candidate == null || domain.isEmpty()) {
                return false;
            }
            if (!domain.mayMatchTypeId(candidate.contentTypeId())) {
                return false;
            }
            Boolean cached = cache.get(candidate);
            if (cached != null) {
                return cached;
            }
            boolean result = evaluate(candidate);
            if (cache.size() < maxCacheEntries) {
                cache.put(candidate, result);
            }
            return result;
        }

        private boolean evaluate(ComponentStackKey candidate) {
            try {
                ContentStack<?, ?> stack = candidate.toStack(1L);
                if (stack.isEmpty()) {
                    return false;
                }
                if (!domain.mayContain(stack.contentType(), stack.content())) {
                    return false;
                }
                return input.satisfy(stack);
            } catch (RuntimeException | LinkageError ignored) {
                return false;
            }
        }

        @Override
        public String semanticSignature() {
            return signature;
        }

        private static String buildSignature(InputContent input, ContentDomain domain) {
            StringBuilder sb = new StringBuilder(64);
            sb.append(input.getClass().getSimpleName()).append(':').append(domain);
            sb.append('#').append(Integer.toHexString(System.identityHashCode(input)));
            return sb.toString();
        }
    }

    public static OutputMapping mapOutput(@Nullable OutputContent output) {
        if (output == null || output.isEmpty() || output instanceof EmptyRecipeContent) {
            return OutputMapping.empty();
        }
        if (output.chance() == 0f) {
            return OutputMapping.empty();
        }
        if (!output.constantly()) {
            return OutputMapping.dropped(DropReason.probabilistic);
        }
        if (output instanceof ValueContent<?> value) {
            return OutputMapping.value(value.type().typeId(), (double) value.amount());
        }
        if (output instanceof StackContent<?, ?> stackContent) {
            long amount = stackContent.amount();
            if (amount <= 0L) {
                return OutputMapping.dropped(DropReason.invalidAmount);
            }
            ComponentStackKey key = toConcreteKeyOrNull(stackContent.content());
            if (key == null) {
                return OutputMapping.dropped(DropReason.invalidStack);
            }
            return OutputMapping.slot(new RawOutputSlot(key, amount));
        }
        return OutputMapping.dropped(DropReason.unknownKind);
    }

    public static List<ComponentStackKey> enumerateRegisteredResources() {
        LinkedHashSet<ComponentStackKey> out = new LinkedHashSet<>();
        try {
            ContentApi contentApi = ContentApi.instance();
            for (ContentType<?> contentType : contentApi.contentTypes()) {
                if (!contentType.hasRegistry() || !contentApi.hasStackType(contentType)) {
                    continue;
                }
                collectRegistryResources(contentApi, contentType, out);
            }
            if (!out.isEmpty()) {
                return List.copyOf(out);
            }
        } catch (RuntimeException | LinkageError ignored) {}
        try {
            for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
                Item item = BuiltInRegistries.ITEM.get(id);
                if (item != null && !item.getDefaultInstance().isEmpty()) {
                    out.add(ComponentStackKey.ofItem(item));
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    private static <T, S> void collectRegistryResources(
        ContentApi contentApi,
        ContentType<T> contentType,
        LinkedHashSet<ComponentStackKey> out
    ) {
        Registry<T> registry = resolveRegistry(contentType);
        if (registry == null) {
            return;
        }
        StackType<T, S> stackType = (StackType<T, S>) contentApi.getStackType(contentType);
        for (T value : registry) {
            if (value == null || contentType.isEmpty(value)) {
                continue;
            }
            if (value instanceof FlowingFluid flowing && !flowing.isSource(flowing.defaultFluidState())) {
                continue;
            }
            ContentStack<T, S> stack = ContentStack.fromContent(stackType, value, 1L);
            if (!stack.isEmpty()) {
                toConcreteKey(stack).ifPresent(out::add);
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

    private static @Nullable SlotMatchMode toSlotMatchModeOrNull(@Nullable MatchStrategy strategy) {
        if (strategy == null) {
            return SlotMatchMode.identityAndComponent;
        }
        if (!strategy.withIdentity()) {
            return null;
        }
        if (!strategy.withComponent()) {
            return SlotMatchMode.identity;
        }
        return SlotMatchMode.identityAndComponent;
    }

    @SuppressWarnings("unchecked")
    private static <T, S> InputMapping mapTagInput(
        TagStackContent<T> tag,
        long amount,
        boolean catalyst,
        @Nullable CaptureInterner interner
    ) {
        TagKey<T> tagKey = tag.tagKey();
        if (interner != null) {
            List<ComponentStackKey> cached = interner.getTagCandidates(tagKey);
            if (cached != null) {
                if (cached.isEmpty()) {
                    return InputMapping.dropped(DropReason.emptySlotCandidates);
                }
                return buildListInput(Optional.of(tagKey), cached, amount, catalyst);
            }
        }
        ContentType<T> contentType = tag.contentType();
        @Nullable
        StackType<T, S> stackType = null;
        try {
            ContentApi api = ContentApi.instance();
            if (api.hasStackType(contentType)) {
                stackType = (StackType<T, S>) api.getStackType(contentType);
            }
        } catch (RuntimeException | LinkageError ignored) {}

        LinkedHashSet<ComponentStackKey> candidates = new LinkedHashSet<>();
        for (T value : tag.values()) {
            if (value == null || contentType.isEmpty(value)) {
                continue;
            }
            if (value instanceof Fluid fluid) {
                Fluid source = canonicalSourceFluid(fluid);
                if (source == null) {
                    continue;
                }
                value = (T) source;
            }
            if (stackType != null) {
                ContentStack<T, S> stack = ContentStack.fromContent(stackType, value, 1L);
                if (!stack.isEmpty()) {
                    toConcreteKey(stack).ifPresent(candidates::add);
                }
            } else if (value instanceof Item item && !item.getDefaultInstance().isEmpty()) {
                candidates.add(ComponentStackKey.ofItem(item));
            } else if (value instanceof Fluid fluid) {
                candidates.add(ComponentStackKey.ofFluid(fluid));
            }
        }
        List<ComponentStackKey> frozen = candidates.isEmpty() ? List.of() : List.copyOf(candidates);
        if (interner != null) {
            frozen = interner.putTagCandidates(tagKey, frozen);
        }
        if (frozen.isEmpty()) {
            return InputMapping.dropped(DropReason.emptySlotCandidates);
        }
        return buildListInput(Optional.of(tagKey), frozen, amount, catalyst);
    }

    private static <T, S> InputMapping mapTypedStackListInput(
        TypedStackListContent<T, S> typedList,
        long amount,
        boolean catalyst,
        @Nullable CaptureInterner interner
    ) {
        List<ComponentStackKey> candidates = extractStackListCandidates(typedList.stacks());
        if (candidates.isEmpty()) {
            return InputMapping.dropped(DropReason.emptySlotCandidates);
        }
        ContentType<T> contentType = typedList.type().contentType();
        if (interner != null) {
            CaptureInterner.InternedStackList cached = interner.getStackList(contentType, candidates);
            if (cached != null) {
                return buildListInput(cached.tag(), cached.candidates(), amount, catalyst);
            }
        }
        Optional<TagKey<?>> matchedTag = resolveTagForStacks(contentType, typedList.stacks().castToList());
        if (interner != null) {
            CaptureInterner.InternedStackList interned = interner.putStackList(contentType, matchedTag, candidates);
            return buildListInput(interned.tag(), interned.candidates(), amount, catalyst);
        }
        return buildListInput(matchedTag, candidates, amount, catalyst);
    }

    @SuppressWarnings("unchecked")
    private static InputMapping mapUntypedStackListInput(
        StackListContent listContent,
        long amount,
        boolean catalyst,
        @Nullable CaptureInterner interner
    ) {
        List<ComponentStackKey> candidates = extractStackListCandidates(listContent.stacks());
        if (candidates.isEmpty()) {
            return InputMapping.dropped(DropReason.emptySlotCandidates);
        }
        @Nullable
        ContentType<?> homogeneousType = null;
        if (!listContent.stacks().isEmpty()) {
            ContentType<?> firstType = listContent.stacks().get(0).contentType();
            boolean homogeneous = true;
            for (ContentStack<?, ?> stack : listContent.stacks()) {
                if (stack.contentType() != firstType) {
                    homogeneous = false;
                    break;
                }
            }
            if (homogeneous) {
                homogeneousType = firstType;
            }
        }
        if (interner != null) {
            CaptureInterner.InternedStackList cached = interner.getStackList(homogeneousType, candidates);
            if (cached != null) {
                return buildListInput(cached.tag(), cached.candidates(), amount, catalyst);
            }
        }
        Optional<TagKey<?>> matchedTag = homogeneousType != null
                ? resolveTagForUntypedStacks(homogeneousType, listContent.stacks())
                : Optional.empty();
        if (interner != null) {
            CaptureInterner.InternedStackList interned = interner.putStackList(homogeneousType, matchedTag, candidates);
            return buildListInput(interned.tag(), interned.candidates(), amount, catalyst);
        }
        return buildListInput(matchedTag, candidates, amount, catalyst);
    }

    private static List<ComponentStackKey> extractStackListCandidates(Iterable<? extends ContentStack<?, ?>> stacks) {
        if (stacks instanceof Collection<? extends ContentStack<?, ?>> col) {
            int size = col.size();
            if (size == 0) {
                return List.of();
            }
            if (size == 1) {
                ComponentStackKey key = toConcreteKeyOrNull(col.iterator().next());
                return key == null ? List.of() : List.of(key);
            }
            LinkedHashSet<ComponentStackKey> candidates = new LinkedHashSet<>((int) (size / 0.75f) + 2);
            for (ContentStack<?, ?> stack : col) {
                ComponentStackKey key = toConcreteKeyOrNull(stack);
                if (key != null) {
                    candidates.add(key);
                }
            }
            return candidates.isEmpty() ? List.of() : List.copyOf(candidates);
        }
        LinkedHashSet<ComponentStackKey> candidates = new LinkedHashSet<>();
        for (ContentStack<?, ?> stack : stacks) {
            ComponentStackKey key = toConcreteKeyOrNull(stack);
            if (key != null) {
                candidates.add(key);
            }
        }
        return candidates.isEmpty() ? List.of() : List.copyOf(candidates);
    }

    @SuppressWarnings("unchecked")
    private static <T> Optional<TagKey<?>> resolveTagForUntypedStacks(
        ContentType<T> contentType,
        Iterable<? extends ContentStack<?, ?>> stacks
    ) {
        List<ContentStack<T, ?>> typed = new ArrayList<>();
        for (ContentStack<?, ?> stack : stacks) {
            typed.add((ContentStack<T, ?>) stack);
        }
        return resolveTagForStacks(contentType, typed);
    }

    private static <T> Optional<TagKey<?>> resolveTagForStacks(
        ContentType<T> contentType,
        List<? extends ContentStack<T, ?>> stacks
    ) {
        if (stacks.isEmpty()) {
            return Optional.empty();
        }
        try {
            ContentApi contentApi = ContentApi.instance();
            if (!contentApi.hasTagType(contentType)) {
                return Optional.empty();
            }
            TagType<T> tagType = contentApi.getTagType(contentType);
            TagKey<T> matched = TagLookup.findTagMatchStacks(tagType, stacks);
            return matched == null ? Optional.empty() : Optional.of(matched);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static InputMapping buildListInput(
        Optional<TagKey<?>> tag,
        List<ComponentStackKey> candidates,
        long amount,
        boolean catalyst
    ) {
        SlotMatchMode mode = listSlotMatchMode(candidates);
        if (catalyst) {
            if (candidates.size() == 1) {
                ComponentStackKey only = candidates.get(0);
                return InputMapping.slot(
                    new RawIngredientSlot(Optional.empty(), candidates, amount, mode),
                    new RawOutputSlot(only, amount)
                );
            }
            return InputMapping.slot(new RawIngredientSlot(tag, candidates, 0L, mode, 0, 1), null);
        }
        return InputMapping.slot(new RawIngredientSlot(tag, candidates, amount, mode), null);
    }

    private static SlotMatchMode listSlotMatchMode(List<ComponentStackKey> candidates) {
        for (ComponentStackKey c : candidates) {
            if (c.hasComponents()) {
                return SlotMatchMode.identityAndComponent;
            }
        }
        return SlotMatchMode.identity;
    }
}
