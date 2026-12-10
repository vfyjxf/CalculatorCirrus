package dev.vfyjxf.cirrus.api.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ConcreteCandidateLookup;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cloudlib.util.Checks;
import net.neoforged.neoforge.common.crafting.CompoundIngredient;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.ImmutableList;
import org.eclipse.collections.impl.collector.Collectors2;
import org.jetbrains.annotations.Range;

import java.util.Collection;
import java.util.function.Consumer;

public final class CompoundContent implements ComplexContent {

    public static InputContent fromIngredient(CompoundIngredient ingredient, long amount, float chance) {
        if (amount <= 0 || ingredient.children().isEmpty()) return empty;
        var contents = ingredient.children().stream().map(InputContent::fromItemIngredient)
                .filter(InputContent::notEmpty).collect(Collectors2.toImmutableList());
        if (contents.isEmpty()) return empty;
        return new CompoundContent(contents, amount, chance);
    }

    public static InputContent fromContents(Collection<? extends InputContent> contents, long amount, float chance) {
        if (contents.isEmpty() || amount <= 0) return empty;
        var collect = contents.stream().filter(InputContent::notEmpty).map(InputContent::copy)
                .collect(Collectors2.toImmutableList());
        if (collect.isEmpty()) return empty;
        return new CompoundContent(collect, amount, chance);
    }

    private final ImmutableList<InputContent> contents;
    private final long amount;
    private final float chance;

    CompoundContent(ImmutableList<InputContent> contents, long amount, float chance) {
        Checks.checkRangeClosed(chance, 0, 1);
        this.contents = contents;
        this.amount = amount;
        this.chance = chance;
    }

    public ImmutableList<InputContent> contents() {
        return contents;
    }

    @Override
    public boolean isEmpty() {
        return contents.isEmpty();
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
    public CompoundContent copy() {
        return new CompoundContent(contents, amount, chance);
    }

    @Override
    public CompoundContent copyWithAmount(long amount) {
        return new CompoundContent(contents, amount, chance);
    }

    @Override
    public CompoundContent copyWithChance(float chance) {
        return new CompoundContent(contents, amount, chance);
    }

    @Override
    public CompoundContent copyWithAmountAndChance(long amount, float chance) {
        if (this.amount == amount && Float.compare(this.chance, chance) == 0) {
            return this;
        }
        return new CompoundContent(contents, amount, chance);
    }

    @Override
    public boolean mergeable(RecipeContent other) {
        if (!(other instanceof CompoundContent o)) return false;
        if (contents.size() != o.contents.size()) return false;
        for (int i = 0; i < contents.size(); i++) {
            if (!contents.get(i).mergeable(o.contents.get(i))) return false;
        }
        return true;
    }

    @Override
    public boolean satisfy(ContentVariant actual) {
        for (InputContent content : contents) {
            if (content.satisfy(actual)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isEnumerable() {
        return contents.allSatisfy(InputContent::isEnumerable);
    }

    @Override
    public RichIterable<? extends ContentVariant> enumerate() {
        return isEnumerable() ? contents.flatCollect(InputContent::enumerate).distinct() : Lists.immutable.empty();
    }

    @Override
    public ContentDomain contentDomain() {
        ContentDomain acc = ContentDomain.empty();
        for (InputContent content : contents) {
            acc = acc.union(content.contentDomain());
        }
        return acc;
    }

    @Override
    public void resolveAgainst(ConcreteCandidateLookup lookup, Consumer<ContentStack<?, ?>> sink) {
        for (InputContent content : contents) {
            content.resolveAgainst(lookup, sink);
        }
    }

    @Override
    public boolean hasAnyMatchAgainst(ConcreteCandidateLookup lookup) {
        for (InputContent content : contents) {
            if (content.hasAnyMatchAgainst(lookup)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public RecipeContentType<? extends RecipeContent> recipeType() {
        return RecipeContentType.COMPLEX;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CompoundContent that)) return false;
        return amount == that.amount
                && Float.compare(that.chance, chance) == 0
                && contents.equals(that.contents);
    }

    @Override
    public int hashCode() {
        int result = contents.hashCode();
        result = 31 * result + Long.hashCode(amount);
        result = 31 * result + Float.hashCode(chance);
        return result;
    }
}
