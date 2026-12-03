package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Type-safe, strictly validated builders for {@link MachineEntry} instances and registry lookups.
 *
 * <p>Prefer direct {@link ItemLike} / {@link ItemStack} / {@link Supplier} overloads whenever the
 * mod's registry constants are on the classpath. {@link ResourceLocation}-based lookups validate
 * registry presence and fail fast (or emit explicit diagnostics for optional lookups) rather than
 * silently swallowing typos.
 */
public final class MachineEntries {

    private static final Logger logger = LoggerFactory.getLogger(MachineEntries.class);

    private MachineEntries() {}

    // region direct typed factories

    public static MachineEntry of(ItemLike itemLike) {
        Item item = requireValidItem(itemLike);
        return MachineEntry.fromItemStack(new ItemStack(item));
    }

    public static MachineEntry of(ItemStack stack) {
        Checks.checkNotNull(stack, "stack");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Machine ItemStack must not be empty");
        }
        return MachineEntry.fromItemStack(stack.copy());
    }

    public static List<MachineEntry> of(ItemLike... items) {
        Checks.checkNotNull(items, "items");
        if (items.length == 0) {
            throw new IllegalArgumentException("Machine item list must not be empty");
        }
        List<MachineEntry> out = new ArrayList<>(items.length);
        for (ItemLike itemLike : items) {
            out.add(of(itemLike));
        }
        return List.copyOf(out);
    }

    public static List<MachineEntry> ofAll(Collection<? extends ItemLike> items) {
        Checks.checkNotNull(items, "items");
        if (items.isEmpty()) {
            throw new IllegalArgumentException("Machine item collection must not be empty");
        }
        List<MachineEntry> out = new ArrayList<>(items.size());
        for (ItemLike itemLike : items) {
            out.add(of(itemLike));
        }
        return List.copyOf(out);
    }

    @SafeVarargs
    public static List<MachineEntry> ofSuppliers(Supplier<? extends ItemLike>... suppliers) {
        Checks.checkNotNull(suppliers, "suppliers");
        if (suppliers.length == 0) {
            throw new IllegalArgumentException("Machine supplier list must not be empty");
        }
        List<MachineEntry> out = new ArrayList<>(suppliers.length);
        for (Supplier<? extends ItemLike> supplier : suppliers) {
            Checks.checkNotNull(supplier, "supplier");
            out.add(of(supplier.get()));
        }
        return List.copyOf(out);
    }

    public static MachineEntry firstAvailable(ItemLike... items) {
        Checks.checkNotNull(items, "items");
        if (items.length == 0) {
            throw new IllegalArgumentException("Machine item list must not be empty");
        }
        for (ItemLike itemLike : items) {
            if (itemLike == null) {
                continue;
            }
            Item item = itemLike.asItem();
            if (item != Items.AIR) {
                return MachineEntry.fromItemStack(new ItemStack(item));
            }
        }
        throw new IllegalStateException("None of the provided machine ItemLikes resolved to a non-air item");
    }

    // endregion

    // region validated ResourceLocation / registry lookups

    public static ResourceLocation parseId(String rawId) {
        Checks.checkNotNull(rawId, "rawId");
        if (rawId.isBlank()) {
            throw new IllegalArgumentException("Item ResourceLocation must not be blank");
        }
        ResourceLocation parsed = ResourceLocation.tryParse(rawId);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid item ResourceLocation: '" + rawId + "'");
        }
        return parsed;
    }

    public static Item requireItem(ResourceLocation id) {
        Checks.checkNotNull(id, "id");
        if (!BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalStateException("Required item is not registered in BuiltInRegistries.ITEM: " + id);
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        if (item == Items.AIR) {
            throw new IllegalStateException("Required item resolved to minecraft:air: " + id);
        }
        return item;
    }

    public static ItemStack requireStack(ResourceLocation id, int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("ItemStack count must be positive, got " + count + " for " + id);
        }
        return new ItemStack(requireItem(id), count);
    }

    public static Optional<Item> tryResolveItem(ResourceLocation id) {
        Checks.checkNotNull(id, "id");
        if (!BuiltInRegistries.ITEM.containsKey(id)) {
            return Optional.empty();
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        return item == Items.AIR ? Optional.empty() : Optional.of(item);
    }

    public static MachineEntry ofId(ResourceLocation id) {
        return MachineEntry.fromItemStack(new ItemStack(requireItem(id)));
    }

    public static List<MachineEntry> ofIds(ResourceLocation... ids) {
        Checks.checkNotNull(ids, "ids");
        if (ids.length == 0) {
            throw new IllegalArgumentException("Machine ID list must not be empty");
        }
        List<MachineEntry> out = new ArrayList<>(ids.length);
        for (ResourceLocation id : ids) {
            out.add(ofId(id));
        }
        return List.copyOf(out);
    }

    public static List<MachineEntry> ofIds(Collection<ResourceLocation> ids) {
        Checks.checkNotNull(ids, "ids");
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("Machine ID collection must not be empty");
        }
        List<MachineEntry> out = new ArrayList<>(ids.size());
        for (ResourceLocation id : ids) {
            out.add(ofId(id));
        }
        return List.copyOf(out);
    }

    public static Optional<MachineEntry> tryOfId(ResourceLocation id) {
        return tryResolveItem(id).map(item -> MachineEntry.fromItemStack(new ItemStack(item)));
    }

    public static List<MachineEntry> tryOfIds(Collection<ResourceLocation> ids) {
        Checks.checkNotNull(ids, "ids");
        List<MachineEntry> out = new ArrayList<>(ids.size());
        for (ResourceLocation id : ids) {
            Optional<MachineEntry> resolved = tryOfId(id);
            if (resolved.isPresent()) {
                out.add(resolved.get());
            } else {
                logger.warn("Optional machine ID not found in item registry: {}", id);
            }
        }
        return List.copyOf(out);
    }

    public static MachineEntry firstAvailableId(ResourceLocation... ids) {
        Checks.checkNotNull(ids, "ids");
        if (ids.length == 0) {
            throw new IllegalArgumentException("Machine ID list must not be empty");
        }
        for (ResourceLocation id : ids) {
            Optional<MachineEntry> resolved = tryOfId(id);
            if (resolved.isPresent()) {
                return resolved.get();
            }
        }
        logger.warn("No machine IDs resolved from candidate list: {}", List.of(ids));
        return MachineEntry.empty;
    }

    // endregion

    private static Item requireValidItem(ItemLike itemLike) {
        Checks.checkNotNull(itemLike, "itemLike");
        Item item = itemLike.asItem();
        if (item == Items.AIR) {
            throw new IllegalArgumentException("Machine ItemLike resolved to minecraft:air: " + itemLike);
        }
        return item;
    }
}
