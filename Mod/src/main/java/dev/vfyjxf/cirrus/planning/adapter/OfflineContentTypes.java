package dev.vfyjxf.cirrus.planning.adapter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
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

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Cirrus {@link ContentType} / {@link StackType} implementation for offline exported JSON catalogs
 * and headless synthetic benchmarks/tests, producing real strongly-typed {@link ContentStack},
 * {@link ComponentStackKey}, {@link StackContent}, {@link TagKey}, and {@link MachineEntry} instances
 * (with full component identity, wildcard stripping, and Mojang {@link Codec} round-trip support)
 * without requiring a running Minecraft registry.
 */
public final class OfflineContentTypes {

    public static final Namespace itemContentType = Namespace.ofMc("item");
    public static final Namespace fluidContentType = Namespace.ofMc("fluid");

    private static final Gson compactGson = new GsonBuilder().disableHtmlEscaping().create();

    private static final ConcurrentHashMap<Namespace, OfflineStackType> stackTypesByContentType = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Namespace, OfflineStackType> stackTypesByStackTypeId = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BareCacheKey, ComponentStackKey> bareKeyCache = new ConcurrentHashMap<>();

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

    public record OfflineStack(
        OfflineContent content,
        long amount,
        @Nullable String canonicalComponents
    ) {
        public static final OfflineStack empty = new OfflineStack(
            new OfflineContent(itemContentType, ResourceLocation.fromNamespaceAndPath("minecraft", "air"), true),
            0L,
            null
        );

        public OfflineStack(OfflineContent content, long amount) {
            this(content, amount, null);
        }

        public boolean isEmpty() {
            return amount <= 0L || content.isEmpty();
        }

        public boolean hasComponents() {
            return canonicalComponents != null;
        }

        public OfflineStack withoutComponents() {
            return canonicalComponents == null ? this : new OfflineStack(content, amount, null);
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
                            : new OfflineStack(new OfflineContent(contentTypeId, id), amt, comp.orElse(null))
                )
            );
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
        public @Nullable String customComponentsKey(OfflineStack stack) {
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
            return Objects.equals(stack1.content(), stack2.content());
        }

        @Override
        public boolean matches(
            OfflineStack stack1,
            OfflineStack stack2,
            VariantType<OfflineContent, OfflineStack> variantType,
            MatchStrategy strategy
        ) {
            if (strategy.withIdentity() && !Objects.equals(stack1.content(), stack2.content())) {
                return false;
            }
            if (strategy.withComponent() && !Objects.equals(stack1.canonicalComponents(), stack2.canonicalComponents())) {
                return false;
            }
            return !strategy.withAmount() || stack1.amount() == stack2.amount();
        }

        @Override
        public long mergeDiff(OfflineStack stack1, OfflineStack stack2, MatchStrategy strategy) {
            if (!matches(stack1, stack2, VariantType.fallback(this), MatchStrategy.identityAndComponent)) {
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
                    : new OfflineStack(stack.content(), amount, stack.canonicalComponents());
        }

        @Override
        public OfflineStack normalize(OfflineStack stack) {
            return stack.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(stack.content(), unitQuantity, stack.canonicalComponents());
        }

        @Override
        public OfflineStack wildcard(OfflineStack stack) {
            return stack.isEmpty() ? OfflineStack.empty : stack.withoutComponents();
        }

        @Override
        public OfflineStack fromStack(OfflineStack stack, long amount, DataComponentPatch componentPatch) {
            return amount <= 0L || stack.isEmpty()
                    ? OfflineStack.empty
                    : new OfflineStack(stack.content(), amount, stack.canonicalComponents());
        }

        @Override
        public OfflineStack fromContent(OfflineContent content, long amount, DataComponentPatch componentPatch) {
            return amount <= 0L || content.isEmpty() ? OfflineStack.empty : new OfflineStack(content, amount, null);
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

    //region strongly-typed ResourceLocation factories

    public static ComponentStackKey item(ResourceLocation id) {
        return bare(itemContentType, id);
    }

    public static ComponentStackKey item(String namespace, String path) {
        return item(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    public static ComponentStackKey fluid(ResourceLocation id) {
        return bare(fluidContentType, id);
    }

    public static ComponentStackKey fluid(String namespace, String path) {
        return fluid(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    public static ComponentStackKey bare(Namespace contentTypeId, ResourceLocation id) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        BareCacheKey cacheKey = new BareCacheKey(contentTypeId, id);
        return bareKeyCache.computeIfAbsent(cacheKey, k -> buildKey(k.contentTypeId(), k.location(), null));
    }

    public static ComponentStackKey withCanonicalComponents(
        Namespace contentTypeId,
        ResourceLocation id,
        @Nullable String canonicalComponents
    ) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        if (canonicalComponents == null || canonicalComponents.isBlank() || "{}".equals(canonicalComponents)) {
            return bare(contentTypeId, id);
        }
        return buildKey(contentTypeId, id, canonicalComponents);
    }

    public static ComponentStackKey withComponents(
        Namespace contentTypeId,
        ResourceLocation id,
        @Nullable JsonElement components
    ) {
        Objects.requireNonNull(contentTypeId, "contentTypeId");
        Objects.requireNonNull(id, "id");
        if (components == null
                || components.isJsonNull()
                || (components.isJsonObject() && components.getAsJsonObject().isEmpty())) {
            return bare(contentTypeId, id);
        }
        String canonical = canonicalizeJson(components);
        if (canonical.isEmpty() || "{}".equals(canonical) || "null".equals(canonical)) {
            return bare(contentTypeId, id);
        }
        return buildKey(contentTypeId, id, canonical);
    }

    public static ComponentStackKey itemWithComponents(ResourceLocation id, String canonicalComponents) {
        return withCanonicalComponents(itemContentType, id, canonicalComponents);
    }

    public static ContentStack<OfflineContent, OfflineStack> itemStack(ResourceLocation id, long amount) {
        return stackOf(item(id), amount);
    }

    public static ContentStack<OfflineContent, OfflineStack> fluidStack(ResourceLocation id, long amount) {
        return stackOf(fluid(id), amount);
    }

    @SuppressWarnings("unchecked")
    public static ContentStack<OfflineContent, OfflineStack> stackOf(ComponentStackKey key, long amount) {
        Objects.requireNonNull(key, "key");
        return (ContentStack<OfflineContent, OfflineStack>) key.toStack(amount);
    }

    public static StackContent<OfflineContent, OfflineStack> inputStack(ResourceLocation id, long amount) {
        return inputStack(item(id), amount, RecipeContent.MAX_CHANCE);
    }

    public static StackContent<OfflineContent, OfflineStack> inputStack(ComponentStackKey key, long amount) {
        return inputStack(key, amount, RecipeContent.MAX_CHANCE);
    }

    @SuppressWarnings("unchecked")
    public static StackContent<OfflineContent, OfflineStack> inputStack(
        ComponentStackKey key,
        long amount,
        float chance
    ) {
        return (StackContent<OfflineContent, OfflineStack>) InputContent.fromStack(stackOf(key, amount), chance);
    }

    public static StackContent<OfflineContent, OfflineStack> outputStack(ResourceLocation id, long amount) {
        return outputStack(item(id), amount, RecipeContent.MAX_CHANCE);
    }

    public static StackContent<OfflineContent, OfflineStack> outputStack(
        ComponentStackKey key,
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

    public static MachineEntry machine(ComponentStackKey key) {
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

    public static ComponentStackKey item(String resourceId) {
        return bare(itemContentType, resourceId);
    }

    public static ComponentStackKey fluid(String resourceId) {
        return bare(fluidContentType, resourceId);
    }

    public static ComponentStackKey bare(Namespace contentTypeId, String resourceId) {
        String cleanId = resourceId == null ? "" : resourceId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalArgumentException("resourceId must not be empty");
        }
        return bare(contentTypeId, toSafeLocation(cleanId));
    }

    public static ComponentStackKey withComponents(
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

    public static SlotMatchMode listSlotMatchMode(List<ComponentStackKey> candidates) {
        for (ComponentStackKey c : candidates) {
            if (c.hasComponents()) {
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

    private static ComponentStackKey buildKey(
        Namespace contentTypeId,
        ResourceLocation loc,
        @Nullable String canonicalComponents
    ) {
        OfflineStackType stackType = stackTypeFor(contentTypeId);
        OfflineContent content = new OfflineContent(contentTypeId, loc);
        OfflineStack rawStack = new OfflineStack(content, stackType.quantity(), canonicalComponents);
        ContentStack<OfflineContent, OfflineStack> stack = ContentStack.fromStack(
            stackType,
            rawStack,
            stackType.quantity()
        );
        return ComponentStackKey.of(stack);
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
