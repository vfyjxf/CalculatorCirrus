package dev.vfyjxf.cirrus.api.recipe.content.complex;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ConcreteCandidateLookup;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.eclipse.collections.api.RichIterable;
import org.jetbrains.annotations.Range;
import org.jetbrains.annotations.UnmodifiableView;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Semantic input requirement expressing an electric/powered tool or portable device that consumes
 * a fixed amount of Forge Energy (FE) from its internal battery per craft rather than consuming the
 * tool itself (e.g., {@code Atomic Disassembler with -500 FE}).
 *
 * <p>Implements {@link ToolUsageContent} alongside {@link DurabilityContent} so that powered tools
 * and durability tools share equivalent semantics in the projection pipeline and planner bridge,
 * while also allowing downstream pipeline effects to unpack powered tools into a reusable tool
 * catalyst plus an explicit FE energy input.
 */
public final class EnergyToolContent implements ToolUsageContent {

    public static InputContent from(InputContent ingredient, long energyCost) {
        return from(ingredient, energyCost, 0L, ingredient == null ? 0L : Math.max(1L, ingredient.amount()), MAX_CHANCE);
    }

    public static InputContent from(InputContent ingredient, long energyCost, long explicitCapacity) {
        return from(
            ingredient,
            energyCost,
            explicitCapacity,
            ingredient == null ? 0L : Math.max(1L, ingredient.amount()),
            MAX_CHANCE
        );
    }

    public static InputContent from(
        InputContent ingredient,
        long energyCost,
        long explicitCapacity,
        long amount,
        float chance
    ) {
        if (ingredient == null || ingredient.isEmpty() || energyCost <= 0L || amount <= 0L) {
            return empty;
        }
        InputContent unwrapped = ingredient instanceof EnergyToolContent existing ? existing.ingredient : ingredient;
        if (unwrapped.isEmpty()) {
            return empty;
        }
        InputContent normalized = normalizeIngredient(unwrapped);
        if (normalized.isEmpty()) {
            return empty;
        }
        long sanitizedCapacity = Math.max(0L, explicitCapacity);
        return new EnergyToolContent(normalized, energyCost, sanitizedCapacity, amount, chance);
    }

    public static InputContent fromItemStack(ItemStack tool, long energyCost, long explicitCapacity) {
        if (tool == null || tool.isEmpty() || energyCost <= 0L) {
            return empty;
        }
        return from(InputContent.fromItemStack(tool, 1L, MAX_CHANCE), energyCost, explicitCapacity, 1L, MAX_CHANCE);
    }

    /**
     * Resolves the maximum FE capacity of a content stack via NeoForge {@link EnergyStorage#ITEM},
     * returning {@code 0} when the item does not expose an energy capability.
     */
    public static long resolveMaxEnergy(ContentStack<?, ?> stack) {
        if (stack == null || stack.isEmpty() || !stack.isItem()) {
            return 0L;
        }
        ItemStack itemStack = stack.<Item, ItemStack>cast().value();
        try {
            IEnergyStorage storage = itemStack.getCapability(EnergyStorage.ITEM);
            return storage == null ? 0L : Math.max(0L, storage.getMaxEnergyStored());
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    /**
     * Resolves the currently stored FE of a content stack via NeoForge {@link EnergyStorage#ITEM},
     * returning {@code -1} when the item does not expose an energy capability.
     */
    public static long resolveStoredEnergy(ContentStack<?, ?> stack) {
        if (stack == null || stack.isEmpty() || !stack.isItem()) {
            return -1L;
        }
        ItemStack itemStack = stack.<Item, ItemStack>cast().value();
        try {
            IEnergyStorage storage = itemStack.getCapability(EnergyStorage.ITEM);
            return storage == null ? -1L : Math.max(0L, storage.getEnergyStored());
        } catch (RuntimeException ignored) {
            return -1L;
        }
    }

    /**
     * Returns whether an {@link InputContent} represents at least one energy-capable item candidate.
     */
    public static boolean supportsEnergy(InputContent input) {
        if (input == null || input.isEmpty()) {
            return false;
        }
        if (input instanceof EnergyToolContent existing) {
            return existing.explicitCapacity > 0L || supportsEnergy(existing.ingredient);
        }
        if (input instanceof StackContent<?, ?> stackContent) {
            return resolveMaxEnergy(stackContent.content()) > 0L;
        }
        if (input instanceof StackListContent list) {
            for (ContentStack<?, ?> stack : list.stacks()) {
                if (resolveMaxEnergy(stack) > 0L) {
                    return true;
                }
            }
            return false;
        }
        if (input instanceof TypedStackListContent<?, ?> typedList) {
            for (ContentStack<?, ?> stack : typedList.stacks()) {
                if (resolveMaxEnergy(stack) > 0L) {
                    return true;
                }
            }
            return false;
        }
        if (input.isEnumerable()) {
            for (ContentVariant variant : input.enumerate()) {
                if (variant instanceof ContentStack<?, ?> stack && resolveMaxEnergy(stack) > 0L) {
                    return true;
                }
                if (variant instanceof ContentKind<?> kind && kind.type() == CirrusTypes.Contents.item && kind.notEmpty()) {
                    ItemStack def = kind.<Item>cast().value().getDefaultInstance();
                    if (resolveMaxEnergy(ContentStack.fromStack(def)) > 0L) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static InputContent normalizeIngredient(InputContent raw) {
        if (raw instanceof StackContent<?, ?> stackContent && stackContent.isItem()) {
            ItemStack itemStack = stackContent.<Item, ItemStack>cast().content().value();
            if (itemStack.isEmpty()) {
                return empty;
            }
            ItemStack clean = itemStack.copyWithCount(1);
            return InputContent.fromStack(
                ContentStack.fromStack(CirrusTypes.Contents.itemStack, clean, 1L),
                MAX_CHANCE,
                stackContent.matchStrategy()
            );
        }
        return (InputContent) raw.copyWithAmountAndChance(1L, MAX_CHANCE);
    }

    private final InputContent ingredient;
    private final long energyCost;
    private final long explicitCapacity;
    private final long amount;
    private final float chance;

    private EnergyToolContent(
        InputContent ingredient,
        long energyCost,
        long explicitCapacity,
        long amount,
        float chance
    ) {
        Checks.checkArgument(energyCost > 0L, "energyCost must be > 0");
        Checks.checkArgument(explicitCapacity >= 0L, "explicitCapacity must be >= 0");
        Checks.checkArgument(amount > 0L, "amount must be > 0");
        Checks.checkRangeClosed(chance, 0, 1);
        this.ingredient = ingredient;
        this.energyCost = energyCost;
        this.explicitCapacity = explicitCapacity;
        this.amount = amount;
        this.chance = chance;
    }

    @Override
    public InputContent ingredient() {
        return ingredient;
    }

    public @Range(from = 1, to = Long.MAX_VALUE) long energyCost() {
        return energyCost;
    }

    public long explicitCapacity() {
        return explicitCapacity;
    }

    @Override
    public long usageCost() {
        return energyCost;
    }

    @Override
    public long maxCapacity() {
        if (explicitCapacity > 0L) {
            return explicitCapacity;
        }
        if (ingredient instanceof StackContent<?, ?> stackContent) {
            long cap = resolveMaxEnergy(stackContent.content());
            if (cap > 0L) {
                return cap;
            }
        }
        if (ingredient.isEnumerable()) {
            for (ContentVariant variant : ingredient.enumerate()) {
                if (variant instanceof ContentStack<?, ?> stack) {
                    long cap = resolveMaxEnergy(stack);
                    if (cap > 0L) {
                        return cap;
                    }
                } else if (variant instanceof ContentKind<?> kind && kind.type() == CirrusTypes.Contents.item && kind.notEmpty()) {
                    long cap = resolveMaxEnergy(ContentStack.fromStack(kind.<Item>cast().value().getDefaultInstance()));
                    if (cap > 0L) {
                        return cap;
                    }
                }
            }
        }
        return 0L;
    }

    @Override
    public EnergyToolContent copyWithUsageCost(long newCost) {
        return new EnergyToolContent((InputContent) ingredient.copy(), Math.max(1L, newCost), explicitCapacity, amount, chance);
    }

    @Override
    public boolean isEmpty() {
        return ingredient.isEmpty() || energyCost <= 0L || amount <= 0L;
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
    public EnergyToolContent copy() {
        return new EnergyToolContent((InputContent) ingredient.copy(), energyCost, explicitCapacity, amount, chance);
    }

    @Override
    public EnergyToolContent copyWithAmount(long amount) {
        return new EnergyToolContent((InputContent) ingredient.copy(), energyCost, explicitCapacity, amount, chance);
    }

    @Override
    public EnergyToolContent copyWithChance(float chance) {
        return new EnergyToolContent((InputContent) ingredient.copy(), energyCost, explicitCapacity, amount, chance);
    }

    @Override
    public EnergyToolContent copyWithAmountAndChance(long amount, float chance) {
        return new EnergyToolContent((InputContent) ingredient.copy(), energyCost, explicitCapacity, amount, chance);
    }

    @Override
    public boolean mergeable(RecipeContent other) {
        return other instanceof EnergyToolContent etc
                && energyCost == etc.energyCost
                && explicitCapacity == etc.explicitCapacity
                && ingredient.mergeable(etc.ingredient);
    }

    @Override
    public boolean satisfy(ContentVariant actual) {
        if (actual instanceof ContentStack<?, ?> actualStack) {
            if (actualStack.isEmpty() || !actualStack.isItem()) {
                return false;
            }
            long stored = resolveStoredEnergy(actualStack);
            if (stored >= 0L) {
                if (stored < energyCost) {
                    return false;
                }
                return ingredient.satisfy(actualStack);
            }
            if (explicitCapacity > 0L) {
                return explicitCapacity >= energyCost && ingredient.satisfy(actualStack);
            }
            return false;
        }
        if (actual instanceof ContentKind<?> kind) {
            if (kind.isEmpty() || kind.type() != CirrusTypes.Contents.item) {
                return false;
            }
            ItemStack defaultStack = kind.<Item>cast().value().getDefaultInstance();
            long maxCap = explicitCapacity > 0L ? explicitCapacity : resolveMaxEnergy(ContentStack.fromStack(defaultStack));
            if (maxCap < energyCost) {
                return false;
            }
            return ingredient.satisfy(actual) || ingredient.satisfy(ContentStack.fromStack(defaultStack));
        }
        return false;
    }

    @Override
    public ContentDomain contentDomain() {
        return ingredient.contentDomain();
    }

    @Override
    public void resolveAgainst(ConcreteCandidateLookup lookup, Consumer<ContentStack<?, ?>> sink) {
        ingredient.resolveAgainst(lookup, stack -> {
            if (satisfy(stack)) {
                sink.accept(stack);
            }
        });
    }

    @Override
    public boolean isEnumerable() {
        return ingredient.isEnumerable();
    }

    @Override
    public @UnmodifiableView RichIterable<? extends ContentVariant> enumerate() {
        return ingredient.enumerate();
    }

    @Override
    public RecipeContentType<? extends RecipeContent> recipeType() {
        return RecipeContentType.COMPLEX;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof EnergyToolContent other)) {
            return false;
        }
        return energyCost == other.energyCost
                && explicitCapacity == other.explicitCapacity
                && amount == other.amount
                && Float.compare(chance, other.chance) == 0
                && ingredient.getClass() == other.ingredient.getClass()
                && (ingredient.equals(other.ingredient) || ingredient.mergeable(other.ingredient));
    }

    @Override
    public int hashCode() {
        return Objects.hash(energyCost, explicitCapacity, amount, Float.floatToIntBits(chance), ingredient.getClass());
    }

    @Override
    public String toString() {
        return "EnergyToolContent{" + "ingredient=" + ingredient + ", energyCost=" + energyCost
                + ", explicitCapacity=" + explicitCapacity + ", amount=" + amount + ", chance=" + chance + '}';
    }
}
