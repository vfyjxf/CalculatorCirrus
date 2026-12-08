package dev.vfyjxf.cirrus.planning.adapter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.MachineConstraint;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.StackMachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Cirrus {@link ContentType} / {@link StackType} / {@link VariantType} implementation
 * for offline exported JSON catalogs and headless tests, producing real strongly-typed
 * {@link ContentStack}, {@link StackKey}, {@link StackContent}, {@link TagKey}, and
 * {@link MachineEntry} instances without requiring a running Minecraft registry.
 */
public final class OfflineContentTypes {

    public static final Namespace itemContentType = Namespace.ofMc("item");
    public static final Namespace fluidContentType = Namespace.ofMc("fluid");

    private static final Gson compactGson = new GsonBuilder().disableHtmlEscaping().create();

    private static final ConcurrentHashMap<Namespace, OfflineStackType> stackTypesByContentType = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Namespace, OfflineStackType> stackTypesByStackTypeId = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BareCacheKey, StackKey> bareKeyCache = new ConcurrentHashMap<>();

    private record BareCacheKey(Namespace contentTypeId, ResourceLocation location) {}

    private OfflineContentTypes() {}

    public record OfflineContent(
        Namespace contentTypeId,
        ResourceLocation location,
        boolean empty
    ) {
        public OfflineContent(Namespace contentTypeId, ResourceLocation location) {
            this(contentTypeId, location, false);
        }

        public boolean isEmpty() {
            return empty;
        }
    }

    /**
     * Structured offline component payload supporting both JSON component maps (so offline
     * {@link VariantType}s can separate identity-defining keys from extra instance components) and
     * opaque legacy markers (e.g. {@code "comp#12"} in {@code graph_full.json} traces).
     */
    public static final class OfflineComponents {
        public static final OfflineComponents empty = new OfflineComponents(Map.of(), null, null, 0);

        private final Map<String, String> entries;
        private final @Nullable String opaquePayload;
        private final @Nullable String canonicalString;
        private final int hash;

        private OfflineComponents(
            Map<String, String> entries,
            @Nullable String opaquePayload,
            @Nullable String canonicalString,
            int hash
        ) {
            this.entries = entries;
            this.opaquePayload = opaquePayload;
            this.canonicalString = canonicalString;
            this.hash = hash;
        }

        public static OfflineComponents fromJsonElement(@Nullable JsonElement element) {
            if (element == null || element.isJsonNull()) {
                return empty;
            }
            if (element.isJsonObject()) {
                return fromJsonObject(element.getAsJsonObject());
            }
            String canonical = canonicalizeJson(element);
            if (canonical.isEmpty() || "{}".equals(canonical) || "null".equals(canonical)) {
                return empty;
            }
            return new OfflineComponents(Map.of(), canonical, canonical, canonical.hashCode());
        }

        public static OfflineComponents parse(@Nullable String raw) {
            if (raw == null || raw.isBlank() || "{}".equals(raw.trim())) {
                return empty;
            }
            String trimmed = raw.trim();
            if (trimmed.charAt(0) == '{' && trimmed.charAt(trimmed.length() - 1) == '}') {
                try {
                    JsonElement parsed = JsonParser.parseString(trimmed);
                    if (parsed.isJsonObject()) {
                        return fromJsonObject(parsed.getAsJsonObject());
                    }
                } catch (JsonSyntaxException ignored) {}
            }
            return new OfflineComponents(Map.of(), trimmed, trimmed, trimmed.hashCode());
        }

        private static OfflineComponents fromJsonObject(JsonObject obj) {
            if (obj.isEmpty()) {
                return empty;
            }
            TreeMap<String, String> sorted = new TreeMap<>();
            JsonObject canonicalObj = new JsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                JsonElement sortedVal = sortJson(e.getValue());
                sorted.put(e.getKey(), compactGson.toJson(sortedVal));
            }
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                canonicalObj.add(e.getKey(), JsonParser.parseString(e.getValue()));
            }
            String canonical = compactGson.toJson(canonicalObj);
            return new OfflineComponents(Collections.unmodifiableMap(sorted), null, canonical, canonical.hashCode());
        }

        private static OfflineComponents fromSortedEntries(TreeMap<String, String> sorted) {
            if (sorted.isEmpty()) {
                return empty;
            }
            JsonObject canonicalObj = new JsonObject();
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                canonicalObj.add(e.getKey(), JsonParser.parseString(e.getValue()));
            }
            String canonical = compactGson.toJson(canonicalObj);
            return new OfflineComponents(Collections.unmodifiableMap(sorted), null, canonical, canonical.hashCode());
        }

        public boolean isEmpty() {
            return canonicalString == null;
        }

        public Map<String, String> entries() {
            return entries;
        }

        public @Nullable String opaquePayload() {
            return opaquePayload;
        }

        public @Nullable String canonicalString() {
            return canonicalString;
        }

        public OfflineComponents retainKeys(Set<String> allowedKeys) {
            if (isEmpty() || allowedKeys.isEmpty() || entries.isEmpty()) {
                return empty;
            }
            boolean allAllowed = true;
            boolean anyAllowed = false;
            for (String key : entries.keySet()) {
                if (allowedKeys.contains(key)) {
                    anyAllowed = true;
                } else {
                    allAllowed = false;
                }
            }
            if (!anyAllowed) {
                return empty;
            }
            if (allAllowed && opaquePayload == null) {
                return this;
            }
            TreeMap<String, String> kept = new TreeMap<>();
            for (Map.Entry<String, String> e : entries.entrySet()) {
                if (allowedKeys.contains(e.getKey())) {
                    kept.put(e.getKey(), e.getValue());
                }
            }
            return fromSortedEntries(kept);
        }

        public boolean hasKeysOutside(Set<String> allowedKeys) {
            if (isEmpty()) {
                return false;
            }
            if (opaquePayload != null) {
                return true;
            }
            for (String key : entries.keySet()) {
                if (!allowedKeys.contains(key)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (this == o) return true;
            if (!(o instanceof OfflineComponents other)) return false;
            return hash == other.hash && Objects.equals(canonicalString, other.canonicalString);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public String toString() {
            return canonicalString == null ? "{}" : canonicalString;
        }
    }

    public record OfflineStack(
        OfflineContent content,
        long amount,
        OfflineComponents components
    ) {
        public static final OfflineStack empty = new OfflineStack(
            new OfflineContent(itemContentType, ResourceLocation.fromNamespaceAndPath("minecraft", "air"), true),
            0L,
            OfflineComponents.empty
        );

        public OfflineStack {
            Objects.requireNonNull(content, "content");
            components = components == null ? OfflineComponents.empty : components;
        }

        public OfflineStack(OfflineContent content, long amount) {
            this(content, amount, OfflineComponents.empty);
        }

        public OfflineStack(OfflineContent content, long amount, @Nullable String canonicalComponents) {
            this(content, amount, OfflineComponents.parse(canonicalComponents));
        }

        public boolean isEmpty() {
            return amount <= 0L || content.isEmpty();
        }

        public boolean hasComponents() {
            return !components.isEmpty();
        }

        public @Nullable String canonicalComponents() {
            return components.canonicalString();
        }

        public OfflineStack withoutComponents() {
            return components.isEmpty() ? this : new OfflineStack(content, amount, OfflineComponents.empty);
        }

        public OfflineStack withComponents(OfflineComponents next) {
            return Objects.equals(components, next) ? this : new OfflineStack(content, amount, next);
        }
    }

    /**
     * Component-key-based {@link VariantType} for offline {@link OfflineStack}s, modeling the exact
     * same identity semantics as vanilla and third-party runtime {@link VariantType}s.
     */
    public static final class OfflineComponentVariantType implements VariantType<OfflineContent, OfflineStack> {
        private final Namespace typeId;
        private final OfflineStackType stackType;
        private final Set<String> identityComponentKeys;

        public OfflineComponentVariantType(
            Namespace typeId,
            OfflineStackType stackType,
            Set<String> identityComponentKeys
        ) {
            this.typeId = Objects.requireNonNull(typeId, "typeId");
            this.stackType = Objects.requireNonNull(stackType, "stackType");
            this.identityComponentKeys = Set.copyOf(Objects.requireNonNull(identityComponentKeys, "identityComponentKeys"));
        }

        @Override
        public Namespace typeId() {
            return typeId;
        }

        @Override
        public StackType<OfflineContent, OfflineStack> stackType() {
            return stackType;
        }

        public Set<String> identityComponentKeys() {
            return identityComponentKeys;
        }

        @Override
        public OfflineStack copyWithIdentity(OfflineStack stack) {
            if (stack.isEmpty()) {
                return OfflineStack.empty;
            }
            return stack.withComponents(stack.components().retainKeys(identityComponentKeys));
        }

        @Override
        public boolean matchesVariantIdentity(OfflineStack stack1, OfflineStack stack2) {
            return stack1.components().retainKeys(identityComponentKeys)
                    .equals(stack2.components().retainKeys(identityComponentKeys));
        }

        @Override
        public int hashIdentity(OfflineStack stack) {
            return stack.components().retainKeys(identityComponentKeys).hashCode();
        }

        @Override
        public boolean hasNonIdentityComponents(OfflineStack stack) {
            return stack.components().hasKeysOutside(identityComponentKeys);
        }

        @Override
        public @Nullable String identityKey(OfflineStack stack) {
            return stack.components().retainKeys(identityComponentKeys).canonicalString();
        }
    }

    public static final class OfflineContentType implements ContentType<OfflineContent> {
        private final Namespace typeId;
        private final Codec<OfflineContent> codec;

        OfflineContentType(Namespace typeId) {
            this.typeId = Objects.requireNonNull(typeId, "typeId");
            this.codec = ResourceLocation.CODEC.xmap(
                loc -> new OfflineContent(this.typeId, loc),
                OfflineContent::location
            );
        }

        @Override
        public Namespace typeId() {
            return typeId;
        }

        @Override
        public @Nullable TagType<OfflineContent> tagType() {
            return null;
        }

        @Override
        public @Nullable String getNamespace(OfflineContent value) {
            return value == null ? null : value.location().getNamespace();
        }

        @Override
        public @Nullable ResourceLocation getLocation(OfflineContent value) {
            return value == null || value.isEmpty() ? null : value.location();
        }

        @Override
        public @Nullable ResourceKey<Registry<OfflineContent>> getRegistryKey() {
            return null;
        }

        @Override
        public boolean isEmpty(OfflineContent value) {
            return value == null || value.isEmpty();
        }

        @Override
        public boolean matches(OfflineContent value1, OfflineContent value2) {
            return Objects.equals(value1, value2);
        }

        @Override
        public int hash(OfflineContent value) {
            return Objects.hashCode(value);
        }

        @Override
        public Codec<OfflineContent> contentCodec() {
            return codec;
        }

        @Override
        public String asString(OfflineContent value) {
            return value == null || value.isEmpty() ? "" : value.location().toString();
        }
    }

    public static final class OfflineStackType implements StackType<OfflineContent, OfflineStack> {
        private final Namespace stackTypeId;
        private final OfflineContentType contentType;
        private final long unitQuantity;
        private final Codec<OfflineStack> codec;
        private final ConcurrentHashMap<ResourceLocation, VariantType<OfflineContent, OfflineStack>> variantsByLocation = new ConcurrentHashMap<>();

        OfflineStackType(Namespace contentTypeId) {
            this.contentType = new OfflineContentType(contentTypeId);
            this.stackTypeId = Namespace.of(contentTypeId.root(), contentTypeId.path() + "_stack");
            this.unitQuantity = fluidContentType.equals(contentTypeId) ? 1000L : 1L;
            this.codec = RecordCodecBuilder.create(
                inst -> inst.group(
                    ResourceLocation.CODEC.fieldOf("id").forGetter(s -> s.content().location()),
                    Codec.LONG.optionalFieldOf("amount", this.unitQuantity).forGetter(OfflineStack::amount),
                    Codec.STRING.optionalFieldOf("components").forGetter(s -> Optional.ofNullable(s.canonicalComponents()))
                ).apply(
                    inst,
                    (id, amt, comp) -> amt <= 0L
                            ? OfflineStack.empty
                            : new OfflineStack(
                                new OfflineContent(contentTypeId, id),
                                amt,
                                OfflineComponents.parse(comp.orElse(null))
                            )
                )
            );
            if (itemContentType.equals(contentTypeId)) {
                registerBuiltinItemVariants();
            }
        }

        private void registerBuiltinItemVariants() {
            OfflineComponentVariantType potionVariant = new OfflineComponentVariantType(
                Namespace.ofMc("potion"),
                this,
                Set.of("minecraft:potion_contents")
            );
            variantsByLocation.put(ResourceLocation.fromNamespaceAndPath("minecraft", "potion"), potionVariant);
            variantsByLocation.put(ResourceLocation.fromNamespaceAndPath("minecraft", "splash_potion"), potionVariant);
            variantsByLocation.put(ResourceLocation.fromNamespaceAndPath("minecraft", "lingering_potion"), potionVariant);
            variantsByLocation.put(ResourceLocation.fromNamespaceAndPath("minecraft", "tipped_arrow"), potionVariant);

            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "enchanted_book"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("enchanted_book"),
                    this,
                    Set.of("minecraft:stored_enchantments")
                )
            );
            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "firework_rocket"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("firework"),
                    this,
                    Set.of("minecraft:fireworks")
                )
            );
            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "goat_horn"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("instrument"),
                    this,
                    Set.of("minecraft:instrument")
                )
            );
            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "ominous_bottle"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("ominous_bottle"),
                    this,
                    Set.of("minecraft:ominous_bottle_amplifier")
                )
            );
            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "painting"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("painting"),
                    this,
                    Set.of("minecraft:entity_data")
                )
            );
            variantsByLocation.put(
                ResourceLocation.fromNamespaceAndPath("minecraft", "suspicious_stew"),
                new OfflineComponentVariantType(
                    Namespace.ofMc("suspicious_stew"),
                    this,
                    Set.of("minecraft:suspicious_stew_effects")
                )
            );
        }

        @Nullable
        VariantType<OfflineContent, OfflineStack> putVariant(
            ResourceLocation location,
            @Nullable VariantType<OfflineContent, OfflineStack> variantType
        ) {
            Objects.requireNonNull(location, "location");
            if (variantType == null) {
                return variantsByLocation.remove(location);
            }
            return variantsByLocation.put(location, variantType);
        }

        @Override
        public Namespace typeId() {
            return stackTypeId;
        }

        @Override
        public ContentType<OfflineContent> contentType() {
            return contentType;
        }

        @Override
        public OfflineContent getContent(OfflineStack stack) {
            return stack.content();
        }

        @Override
        public long maxAmount() {
            return Long.MAX_VALUE;
        }

        @Override
        public long quantity() {
            return unitQuantity;
        }

        @Override
        public long getAmount(OfflineStack stack) {
            return stack.amount();
        }

        @Override
        public long getMaxStackSize(OfflineStack stack) {
            return fluidContentType.equals(contentType.typeId()) ? 1000L : 64L;
        }

        @Override
        public boolean isEmpty(OfflineStack stack) {
            return stack == null || stack.isEmpty();
        }

        @Override
        public boolean supportComponents() {
            return true;
        }

        @Override
        public boolean hasComponents(OfflineStack stack) {
            return stack != null && stack.hasComponents();
        }

        @Override
        public VariantType<OfflineContent, OfflineStack> resolveVariantType(OfflineContent content) {
            if (content != null && !content.isEmpty()) {
                VariantType<OfflineContent, OfflineStack> variant = variantsByLocation.get(content.location());
                if (variant != null) {
                    return variant;
                }
            }
            return VariantType.fallback(this);
        }

        @Override
        public boolean matchesComponents(OfflineStack stack1, OfflineStack stack2) {
            return Objects.equals(stack1.components(), stack2.components());
        }

        @Override
        public int hashComponents(OfflineStack stack) {
            return stack.components().hashCode();
        }

        @Override
        public @Nullable String describeComponents(OfflineStack stack) {
            return stack == null ? null : stack.canonicalComponents();
        }

        @Override
        public @Nullable DataComponentMap getComponents(OfflineStack stack) {
            return null;
        }

        @Override
        public DataComponentPatch getComponentsPatch(OfflineStack stack) {
            return DataComponentPatch.EMPTY;
        }

        @Override
        public boolean hasComponent(OfflineStack stack, DataComponentType<?> componentType) {
            return false;
        }

        @Override
        public <C> @Nullable C getComponent(OfflineStack stack, DataComponentType<? extends C> componentType) {
            return null;
        }

        @Override
        public Codec<OfflineStack> stackCodec() {
            return codec;
        }

        @Override
        public boolean matchesIdentity(
            OfflineStack stack1,
            OfflineStack stack2,
            VariantType<OfflineContent, OfflineStack> variantType
        ) {
            if (!Objects.equals(stack1.content(), stack2.content())) {
                return false;
            }
            return variantType.matchesVariantIdentity(stack1, stack2);
        }

        @Override
        public boolean matches(
            OfflineStack stack1,
            OfflineStack stack2,
            VariantType<OfflineContent, OfflineStack> variantType,
            MatchStrategy strategy
        ) {
            if (strategy.withIdentity() && !matchesIdentity(stack1, stack2, variantType)) {
                return false;
            }
            if (strategy.withComponent() && !matchesComponents(stack1, stack2)) {
                return false;
            }
            return !strategy.withAmount() || stack1.amount() == stack2.amount();
        }

        @Override
        public long mergeDiff(OfflineStack stack1, OfflineStack stack2, MatchStrategy strategy) {
            VariantType<OfflineContent, OfflineStack> variantType = resolveVariantType(stack1.content());
            if (!matches(stack1, stack2, variantType, strategy)) {
                return 0L;
            }
            return stack1.amount() - stack2.amount();
        }

        @Override
        public OfflineStack copy(OfflineStack stack) {
            return stack;
        }

        @Override
        public OfflineStack copyWithAmount(OfflineStack stack, long amount) {
            return amount <= 0L || stack.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(stack.content(), amount, stack.components());
        }

        @Override
        public OfflineStack normalize(OfflineStack stack) {
            return stack.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(stack.content(), unitQuantity, stack.components());
        }

        @Override
        public OfflineStack wildcard(OfflineStack stack) {
            return stack.isEmpty() ? OfflineStack.empty : stack.withoutComponents();
        }

        @Override
        public OfflineStack fromStack(OfflineStack stack, long amount, DataComponentPatch componentPatch) {
            return amount <= 0L || stack.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(stack.content(), amount, stack.components());
        }

        @Override
        public OfflineStack fromContent(OfflineContent content, long amount, DataComponentPatch componentPatch) {
            return amount <= 0L || content.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(content, amount, OfflineComponents.empty);
        }
    }

    public static OfflineStackType stackTypeFor(Namespace contentTypeId) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        return stackTypesByContentType.computeIfAbsent(contentTypeId, ct -> {
            OfflineStackType created = new OfflineStackType(ct);
            stackTypesByStackTypeId.putIfAbsent(created.typeId(), created);
            return created;
        });
    }

    public static @Nullable OfflineStackType findStackType(Namespace stackTypeId) {
        Objects.requireNonNull(stackTypeId, "stackTypeId");
        OfflineStackType existing = stackTypesByStackTypeId.get(stackTypeId);
        if (existing != null) {
            return existing;
        }
        String path = stackTypeId.path();
        if (path.endsWith("_stack") && path.length() > "_stack".length()) {
            Namespace contentTypeId = Namespace.of(
                stackTypeId.root(),
                path.substring(0, path.length() - "_stack".length())
            );
            return stackTypeFor(contentTypeId);
        }
        return null;
    }

    /**
     * Creates a component-key-based offline {@link VariantType} for custom/third-party variant
     * testing without Minecraft registries.
     */
    public static OfflineComponentVariantType componentVariant(
        Namespace variantTypeId,
        Namespace contentTypeId,
        Set<String> identityComponentKeys
    ) {
        return new OfflineComponentVariantType(variantTypeId, stackTypeFor(contentTypeId), identityComponentKeys);
    }

    /**
     * Registers a custom {@link VariantType} for an offline content location and returns a handle
     * that restores the previous registration on close (avoiding state leakage between unit tests).
     */
    public static AutoCloseable registerScopedVariant(
        Namespace contentTypeId,
        ResourceLocation location,
        VariantType<OfflineContent, OfflineStack> variantType
    ) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(variantType, "variantType");
        OfflineStackType stackType = stackTypeFor(contentTypeId);
        BareCacheKey cacheKey = new BareCacheKey(contentTypeId, location);
        bareKeyCache.remove(cacheKey);
        VariantType<OfflineContent, OfflineStack> previous = stackType.putVariant(location, variantType);
        return () -> {
            bareKeyCache.remove(cacheKey);
            stackType.putVariant(location, previous);
        };
    }

    //region strongly-typed ResourceLocation factories

    public static StackKey item(ResourceLocation id) {
        return bare(itemContentType, id);
    }

    public static StackKey item(String namespace, String path) {
        return item(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    public static StackKey fluid(ResourceLocation id) {
        return bare(fluidContentType, id);
    }

    public static StackKey fluid(String namespace, String path) {
        return fluid(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    public static StackKey bare(Namespace contentTypeId, ResourceLocation id) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        BareCacheKey cacheKey = new BareCacheKey(contentTypeId, id);
        return bareKeyCache.computeIfAbsent(cacheKey, k -> buildKey(k.contentTypeId(), k.location(), OfflineComponents.empty));
    }

    public static StackKey withCanonicalComponents(
        Namespace contentTypeId,
        ResourceLocation id,
        @Nullable String canonicalComponents
    ) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        OfflineComponents parsed = OfflineComponents.parse(canonicalComponents);
        if (parsed.isEmpty()) {
            return bare(contentTypeId, id);
        }
        return buildKey(contentTypeId, id, parsed);
    }

    public static StackKey withComponents(
        Namespace contentTypeId,
        ResourceLocation id,
        @Nullable JsonElement components
    ) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        OfflineComponents parsed = OfflineComponents.fromJsonElement(components);
        if (parsed.isEmpty()) {
            return bare(contentTypeId, id);
        }
        return buildKey(contentTypeId, id, parsed);
    }

    public static StackKey itemWithComponents(ResourceLocation id, String canonicalComponents) {
        return withCanonicalComponents(itemContentType, id, canonicalComponents);
    }

    public static ContentStack<OfflineContent, OfflineStack> itemStack(ResourceLocation id, long amount) {
        return stackOf(item(id), amount);
    }

    public static ContentStack<OfflineContent, OfflineStack> fluidStack(ResourceLocation id, long amount) {
        return stackOf(fluid(id), amount);
    }

    @SuppressWarnings("unchecked")
    public static ContentStack<OfflineContent, OfflineStack> stackOf(StackKey key, long amount) {
        Objects.requireNonNull(key, "key");
        return (ContentStack<OfflineContent, OfflineStack>) key.toStack(amount);
    }

    public static StackContent<OfflineContent, OfflineStack> inputStack(ResourceLocation id, long amount) {
        return inputStack(item(id), amount, RecipeContent.MAX_CHANCE);
    }

    public static StackContent<OfflineContent, OfflineStack> inputStack(StackKey key, long amount) {
        return inputStack(key, amount, RecipeContent.MAX_CHANCE);
    }

    @SuppressWarnings("unchecked")
    public static StackContent<OfflineContent, OfflineStack> inputStack(
        StackKey key,
        long amount,
        float chance
    ) {
        return (StackContent<OfflineContent, OfflineStack>) InputContent.fromStack(stackOf(key, amount), chance);
    }

    public static StackContent<OfflineContent, OfflineStack> outputStack(ResourceLocation id, long amount) {
        return outputStack(item(id), amount, RecipeContent.MAX_CHANCE);
    }

    public static StackContent<OfflineContent, OfflineStack> outputStack(
        StackKey key,
        long amount,
        float chance
    ) {
        @SuppressWarnings("unchecked")
        StackContent<OfflineContent, OfflineStack> out = (StackContent<OfflineContent, OfflineStack>) OutputContent
                .fromStack(stackOf(key, amount), chance);
        return out;
    }

    public static MachineEntry machine(ResourceLocation id) {
        return machine(item(id));
    }

    public static MachineEntry machine(StackKey key) {
        Objects.requireNonNull(key, "key");
        return new StackMachineEntry(key.stack(), MachineConstraint.empty);
    }

    public static TagKey<?> tagFor(Namespace contentTypeId, ResourceLocation tagLocation) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(tagLocation, "tagLocation");
        if (fluidContentType.equals(contentTypeId)) {
            return PlanningTagKeys.fluidTag(tagLocation);
        }
        if (itemContentType.equals(contentTypeId)) {
            return PlanningTagKeys.itemTag(tagLocation);
        }
        ResourceLocation regLoc = ResourceLocation.tryParse(contentTypeId.toString());
        return regLoc != null ? PlanningTagKeys.createUntyped(regLoc, tagLocation) : PlanningTagKeys.itemTag(tagLocation);
    }

    //endregion

    //region legacy String parsing adapters (for JSON catalog loaders)

    public static StackKey item(String resourceId) {
        return bare(itemContentType, resourceId);
    }

    public static StackKey fluid(String resourceId) {
        return bare(fluidContentType, resourceId);
    }

    public static StackKey bare(Namespace contentTypeId, String resourceId) {
        String cleanId = resourceId == null ? "" : resourceId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalArgumentException("resourceId must not be empty");
        }
        return bare(contentTypeId, toSafeLocation(cleanId));
    }

    public static StackKey withComponents(
        Namespace contentTypeId,
        String resourceId,
        @Nullable JsonElement components
    ) {
        String cleanId = resourceId == null ? "" : resourceId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalArgumentException("resourceId must not be empty");
        }
        return withComponents(contentTypeId, toSafeLocation(cleanId), components);
    }

    public static MachineEntry machine(String resourceId) {
        // Offline keys must never touch real ItemType/registry initialization: plain JVMs and chain export run without bootstrap.
        return machine(item(resourceId));
    }

    public static TagKey<?> tagFor(Namespace contentTypeId, String rawTagId) {
        return tagFor(contentTypeId, toSafeLocation(rawTagId));
    }

    //endregion

    public static @Nullable Namespace normalizeContentTypeId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return switch (trimmed) {
            case "item", "minecraft:item", "minecraft:item_stack", "item_stack" -> itemContentType;
            case "fluid", "minecraft:fluid", "minecraft:fluid_stack", "fluid_stack" -> fluidContentType;
            default -> {
                if (trimmed.endsWith("_stack")) {
                    trimmed = trimmed.substring(0, trimmed.length() - "_stack".length());
                }
                yield parseNamespace(trimmed);
            }
        };
    }

    public static Namespace parseNamespace(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return Namespace.ofMc("unknown");
        }
        int colon = trimmed.indexOf(':');
        if (colon > 0 && colon < trimmed.length() - 1) {
            try {
                return Namespace.parse(trimmed);
            } catch (RuntimeException ignored) {}
        }
        return Namespace.ofMc(sanitizePath(trimmed));
    }

    public static Optional<ResourceLocation> tryParseLocation(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        ResourceLocation parsed = ResourceLocation.tryParse(raw.trim());
        return Optional.ofNullable(parsed);
    }

    public static Optional<SlotMatchMode> parseMatchStrategy(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.of(SlotMatchMode.identityAndComponent);
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "identity", "identity_only", "identity_and_amount" -> Optional.of(SlotMatchMode.identity);
            case "component_subset", "subset", "partial_component",
                    "identity_and_component", "exact_component", "all", "exact", "default" ->
                Optional.of(SlotMatchMode.identityAndComponent);
            default -> {
                if (norm.contains("identity")) {
                    yield Optional.of(
                        norm.contains("component") ? SlotMatchMode.identityAndComponent : SlotMatchMode.identity
                    );
                }
                yield Optional.empty();
            }
        };
    }

    public static SlotMatchMode listSlotMatchMode(List<StackKey> candidates) {
        for (StackKey c : candidates) {
            if (c.hasExtraComponents()) {
                return SlotMatchMode.identityAndComponent;
            }
        }
        return SlotMatchMode.identity;
    }

    public static String canonicalizeJson(JsonElement element) {
        return compactGson.toJson(sortJson(element));
    }

    private static JsonElement sortJson(JsonElement element) {
        if (element == null || element.isJsonNull() || element.isJsonPrimitive()) {
            return element;
        }
        if (element.isJsonArray()) {
            JsonArray src = element.getAsJsonArray();
            JsonArray out = new JsonArray(src.size());
            for (JsonElement e : src) {
                out.add(sortJson(e));
            }
            return out;
        }
        JsonObject src = element.getAsJsonObject();
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : src.entrySet()) {
            sorted.put(e.getKey(), sortJson(e.getValue()));
        }
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> e : sorted.entrySet()) {
            out.add(e.getKey(), e.getValue());
        }
        return out;
    }

    private static StackKey buildKey(
        Namespace contentTypeId,
        ResourceLocation loc,
        OfflineComponents components
    ) {
        OfflineStackType stackType = stackTypeFor(contentTypeId);
        OfflineContent content = new OfflineContent(contentTypeId, loc);
        OfflineStack rawStack = new OfflineStack(content, stackType.quantity(), components);
        ContentStack<OfflineContent, OfflineStack> stack = ContentStack.fromStack(
            stackType,
            rawStack,
            stackType.quantity()
        );
        return stack.key();
    }

    public static ResourceLocation toSafeLocation(String raw) {
        ResourceLocation parsed = ResourceLocation.tryParse(raw);
        if (parsed != null) {
            return parsed;
        }
        int colon = raw.indexOf(':');
        if (colon > 0 && colon < raw.length() - 1) {
            String ns = sanitizeNamespace(raw.substring(0, colon));
            String path = sanitizePath(raw.substring(colon + 1));
            return ResourceLocation.fromNamespaceAndPath(ns, path);
        }
        return ResourceLocation.fromNamespaceAndPath("minecraft", sanitizePath(raw));
    }

    private static String sanitizeNamespace(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "minecraft" : sb.toString();
    }

    private static String sanitizePath(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "unknown" : sb.toString();
    }
}
