package dev.vfyjxf.cirrus.planning.world;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.material.Fluid;
import org.jspecify.annotations.Nullable;

import java.util.Optional;

/**
 * Strongly-typed Mojang {@link Codec}s for Layer 2 persistence and JSON import/export.
 *
 * <p>Works seamlessly both inside a running Minecraft world (real {@code ItemStack} /
 * {@code FluidStack} / mod {@link StackType}s) and in headless/offline JVMs via
 * {@link OfflineContentTypes} without triggering registry bootstrap.
 */
public final class PlanningCodecs {

    private PlanningCodecs() {}

    public static final Codec<Namespace> namespaceCodec = Codec.STRING.comapFlatMap(s -> {
        try {
            return DataResult.success(Namespace.parse(s));
        } catch (RuntimeException e) {
            return DataResult.error(() -> "Invalid Namespace: " + s);
        }
    }, Namespace::toString);

    public static final Codec<MachineCapabilityId> capabilityCodec = namespaceCodec.xmap(
        MachineCapabilityId::new,
        MachineCapabilityId::id
    );

    public static final Codec<CompiledRecipeKey> recipeKeyCodec = RecordCodecBuilder.create(
        inst -> inst.group(
            namespaceCodec.fieldOf("system").forGetter(CompiledRecipeKey::systemId),
            ResourceLocation.CODEC.optionalFieldOf("explicitId").forGetter(CompiledRecipeKey::explicitRecipeId),
            Codec.LONG.fieldOf("hash").forGetter(CompiledRecipeKey::structuralHash64)
        ).apply(inst, CompiledRecipeKey::new)
    );

    public static final Codec<TagKey<?>> tagKeyCodec = PlanningTagKeys.codec;

    public static final Codec<ComponentStackKey> resourceKeyCodec = new Codec<>() {
        @Override
        public <T> DataResult<T> encode(ComponentStackKey input, DynamicOps<T> ops, T prefix) {
            return encodeComponentStackKey(input, ops);
        }

        @Override
        public <T> DataResult<Pair<ComponentStackKey, T>> decode(DynamicOps<T> ops, T input) {
            return decodeComponentStackKey(ops, input).map(key -> Pair.of(key, ops.empty()));
        }
    };

    public static final Codec<MachineEntry> machineEntryCodec = resourceKeyCodec.flatXmap(
        key -> DataResult.success(toMachineEntry(key)),
        entry -> entry.contentKey()
                .map(DataResult::success)
                .orElseGet(() -> DataResult.error(() -> "MachineEntry has no ComponentStackKey: " + entry))
    );

    private static MachineEntry toMachineEntry(ComponentStackKey key) {
        if (key.stackType() instanceof OfflineContentTypes.OfflineStackType) {
            return OfflineContentTypes.machine(key);
        }
        return MachineEntry.fromKey(key);
    }

    @SuppressWarnings("unchecked")
    private static <T, S> DataResult<T> encodeComponentStackKey(ComponentStackKey key, DynamicOps<T> ops) {
        StackType<?, S> st = (StackType<?, S>) key.stackType();
        Codec<S> stackCodec = st.stackCodec();
        if (stackCodec != null) {
            DataResult<T> encodedStack = stackCodec.encodeStart(ops, (S) key.stack().value());
            if (encodedStack.result().isPresent()) {
                RecordBuilder<T> builder = ops.mapBuilder();
                builder.add("stackType", ops.createString(key.stackTypeId().toString()));
                builder.add("stack", encodedStack.result().get());
                if (st instanceof OfflineContentTypes.OfflineStackType) {
                    builder.add("offline", ops.createBoolean(true));
                }
                return builder.build(ops.empty());
            }
        }
        RecordBuilder<T> builder = ops.mapBuilder();
        builder.add("contentType", ops.createString(key.contentTypeId().toString()));
        ResourceLocation loc = key.location();
        builder.add("id", ops.createString(loc != null ? loc.toString() : key.displayId()));
        return builder.build(ops.empty());
    }

    @SuppressWarnings("unchecked")
    private static <T, C, S> DataResult<ComponentStackKey> decodeComponentStackKey(DynamicOps<T> ops, T input) {
        DataResult<MapLike<T>> mapRes = ops.getMap(input);
        if (mapRes.error().isPresent()) {
            return DataResult.error(() -> "Expected object for ComponentStackKey: " + mapRes.error().get().message());
        }
        MapLike<T> map = mapRes.result().orElseThrow();
        T stElem = map.get("stackType");
        T stackElem = map.get("stack");
        boolean preferOffline = map.get("offline") != null
                && Boolean.TRUE.equals(ops.getBooleanValue(map.get("offline")).result().orElse(false));

        if (stElem != null && stackElem != null) {
            DataResult<String> stStrRes = ops.getStringValue(stElem);
            if (stStrRes.result().isEmpty()) {
                return DataResult.error(() -> "Invalid stackType string in ComponentStackKey");
            }
            Namespace stId;
            try {
                stId = Namespace.parse(stStrRes.result().get());
            } catch (RuntimeException e) {
                return DataResult.error(() -> "Invalid stackType Namespace: " + stStrRes.result().get());
            }

            StackType<C, S> stackType = (StackType<C, S>) resolveStackType(stId, preferOffline);
            if (stackType != null && stackType.stackCodec() != null) {
                DataResult<S> rawStackRes = stackType.stackCodec().parse(ops, stackElem);
                if (rawStackRes.result().isPresent()) {
                    ContentStack<C, S> cs = ContentStack.fromStack(stackType, rawStackRes.result().get());
                    if (!cs.isEmpty()) {
                        return DataResult.success(ComponentStackKey.ofNormalized(cs));
                    }
                }
            }

            // Fallback to OfflineStackType if decoding a live-format or offline-format stack in a headless JVM.
            OfflineContentTypes.OfflineStackType offlineSt = OfflineContentTypes.findStackType(stId);
            if (offlineSt != null) {
                DataResult<OfflineContentTypes.OfflineStack> offlineRes = offlineSt.stackCodec().parse(ops, stackElem);
                if (offlineRes.result().isPresent()) {
                    ContentStack<OfflineContentTypes.OfflineContent, OfflineContentTypes.OfflineStack> cs = ContentStack
                            .fromStack(offlineSt, offlineRes.result().get());
                    if (!cs.isEmpty()) {
                        return DataResult.success(ComponentStackKey.ofNormalized(cs));
                    }
                }
            }
            return DataResult.error(() -> "Cannot decode ComponentStackKey for stackType: " + stId);
        }

        T ctElem = map.get("contentType");
        T idElem = map.get("id");
        if (ctElem != null && idElem != null) {
            String ctStr = ops.getStringValue(ctElem).result().orElse("");
            String idStr = ops.getStringValue(idElem).result().orElse("");
            ResourceLocation loc = ResourceLocation.tryParse(idStr);
            if (loc == null) {
                return DataResult.error(() -> "Invalid ResourceLocation id: " + idStr);
            }
            if (!preferOffline) {
                try {
                    if ("minecraft:item".equals(ctStr)) {
                        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(loc);
                        if (item.isPresent()) {
                            return DataResult.success(ComponentStackKey.ofItem(item.get()));
                        }
                    } else if ("minecraft:fluid".equals(ctStr)) {
                        Optional<Fluid> fluid = BuiltInRegistries.FLUID.getOptional(loc);
                        if (fluid.isPresent()) {
                            return DataResult.success(ComponentStackKey.ofFluid(fluid.get()));
                        }
                    }
                } catch (RuntimeException | LinkageError ignored) {}
            }
            Namespace ctNs = OfflineContentTypes.normalizeContentTypeId(ctStr);
            if (ctNs == null) {
                ctNs = OfflineContentTypes.itemContentType;
            }
            return DataResult.success(OfflineContentTypes.bare(ctNs, loc));
        }

        return DataResult.error(() -> "ComponentStackKey requires (stackType, stack) or (contentType, id)");
    }

    private static @Nullable StackType<?, ?> resolveStackType(Namespace typeId, boolean preferOffline) {
        if (preferOffline) {
            return OfflineContentTypes.findStackType(typeId);
        }
        try {
            ContentApi api = ContentApi.instance();
            if (api != null) {
                StackType<?, ?> found = api.findStackType(typeId);
                if (found != null) {
                    return found;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
        try {
            if (CirrusTypes.Contents.itemStack.typeId().equals(typeId)) {
                return CirrusTypes.Contents.itemStack;
            }
            if (CirrusTypes.Contents.fluidStack.typeId().equals(typeId)) {
                return CirrusTypes.Contents.fluidStack;
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return OfflineContentTypes.findStackType(typeId);
    }
}
