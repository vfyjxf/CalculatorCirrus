package dev.vfyjxf.cirrus.api.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.ImmutableList;
import org.eclipse.collections.impl.collector.Collectors2;
import org.jetbrains.annotations.Range;

import java.util.Collection;

public final class IntersectionContent implements ComplexContent {

    public static InputContent fromContents(Collection<? extends InputContent> contents, long amount, float chance) {
        if (contents.isEmpty() || amount <= 0) return empty;
        var collect = contents.stream().filter(InputContent::notEmpty).map(InputContent::copy)
                .collect(Collectors2.toImmutableList());
        if (collect.isEmpty()) return empty;
        return new IntersectionContent(collect, amount, chance);
    }

    private final ImmutableList<InputContent> contents;
    private final long amount;
    private final float chance;

    IntersectionContent(ImmutableList<InputContent> contents, long amount, float chance) {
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
    public IntersectionContent copy() {
        return new IntersectionContent(contents, amount, chance);
    }

    @Override
    public IntersectionContent copyWithAmount(long amount) {
        return new IntersectionContent(contents, amount, chance);
    }

    @Override
    public IntersectionContent copyWithChance(float chance) {
        return new IntersectionContent(contents, amount, chance);
    }

    @Override
    public IntersectionContent copyWithAmountAndChance(long amount, float chance) {
        if (this.amount == amount && Float.compare(this.chance, chance) == 0) {
            return this;
        }
        return new IntersectionContent(contents, amount, chance);
    }

    @Override
    public boolean mergeable(RecipeContent other) {
        if (!(other instanceof IntersectionContent o)) return false;
        if (contents.size() != o.contents.size()) return false;
        for (int i = 0; i < contents.size(); i++) {
            if (!contents.get(i).mergeable(o.contents.get(i))) return false;
        }
        return true;
    }

    @Override
    public boolean satisfy(ContentVariant actual) {
        for (var content : contents) {
            if (!content.satisfy(actual)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean isEnumerable() {
        return contents.allSatisfy(InputContent::isEnumerable);
    }

    @Override
    public RichIterable<? extends ContentVariant> enumerate() {
        if (!isEnumerable()) return Lists.immutable.empty();
        return contents.flatCollect(InputContent::enumerate).reject(content -> !satisfy(content));
    }

    @Override
    public ContentDomain contentDomain() {
        if (contents.isEmpty()) {
            return ContentDomain.empty();
        }
        ContentDomain acc = ContentDomain.unbounded();
        for (InputContent content : contents) {
            acc = acc.intersect(content.contentDomain());
            if (acc.isEmpty()) {
                return ContentDomain.empty();
            }
        }
        return acc;
    }

    @Override
    public RecipeContentType<? extends RecipeContent> recipeType() {
        return RecipeContentType.COMPLEX;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof IntersectionContent that)) return false;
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
