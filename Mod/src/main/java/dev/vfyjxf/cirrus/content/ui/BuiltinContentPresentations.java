package dev.vfyjxf.cirrus.content.ui;

import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.LayoutSpec;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.ui.RecipeContentPresentation;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.EmptyRecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DataComponentContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FallbackComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.api.register.ContentPresentationRegister;
import dev.vfyjxf.cirrus.recipe.content.DurabilityContentVisual;
import dev.vfyjxf.cirrus.recipe.content.EnergyToolContentVisual;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * Built-in, independently replaceable {@link RecipeContentPresentation} resolvers covering every
 * top-level {@link RecipeContentType} and every built-in {@link ComplexContent} subtype.
 *
 * <p>Registered as defaults by {@link ContentPresentationRegistry} and
 * {@link dev.vfyjxf.cirrus.internal.InternalClientPlugin#registerContentPresentation}, and freely
 * overridable by third-party plugins via {@link ContentPresentationRegister}.
 */
public final class BuiltinContentPresentations {

    private BuiltinContentPresentations() {}

    public static Map<Namespace, RecipeContentPresentation<?>> defaultRecipeContentPresentations() {
        LinkedHashMap<Namespace, RecipeContentPresentation<?>> map = new LinkedHashMap<>();
        map.put(RecipeContentType.empty.typeId(), empty());
        map.put(RecipeContentType.STACK.typeId(), stack());
        map.put(RecipeContentType.value.typeId(), value());
        map.put(RecipeContentType.TAG_STACK.typeId(), tagStack());
        map.put(RecipeContentType.TYPED_STACK_LIST.typeId(), typedStackList());
        map.put(RecipeContentType.STACK_LIST.typeId(), stackList());
        map.put(RecipeContentType.COMPLEX.typeId(), complex());
        return map;
    }

    public static Map<Class<? extends ComplexContent>, RecipeContentPresentation<?>> defaultComplexPresentations() {
        LinkedHashMap<Class<? extends ComplexContent>, RecipeContentPresentation<?>> map = new LinkedHashMap<>();
        map.put(DurabilityContent.class, durability());
        map.put(EnergyToolContent.class, energyTool());
        map.put(FluidContainerContent.class, fluidContainer());
        map.put(DataComponentContent.class, dataComponent());
        map.put(CompoundContent.class, compound());
        map.put(IntersectionContent.class, intersection());
        map.put(DifferenceComponent.class, difference());
        map.put(FallbackComplexContent.class, fallbackComplexContent());
        return map;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void registerAll(ContentPresentationRegister register) {
        register.registerRecipeContent(RecipeContentType.empty, empty());
        register.registerRecipeContent(RecipeContentType.STACK, stack());
        register.registerRecipeContent(RecipeContentType.value, value());
        register.registerRecipeContent(RecipeContentType.TAG_STACK, tagStack());
        register.registerRecipeContent(RecipeContentType.TYPED_STACK_LIST, typedStackList());
        register.registerRecipeContent(RecipeContentType.STACK_LIST, stackList());
        register.registerRecipeContent(RecipeContentType.COMPLEX, complex());

        register.registerComplexContent(DurabilityContent.class, durability());
        register.registerComplexContent(EnergyToolContent.class, energyTool());
        register.registerComplexContent(FluidContainerContent.class, fluidContainer());
        register.registerComplexContent((Class) DataComponentContent.class, dataComponent());
        register.registerComplexContent(CompoundContent.class, compound());
        register.registerComplexContent(IntersectionContent.class, intersection());
        register.registerComplexContent(DifferenceComponent.class, difference());
        register.registerComplexContent(FallbackComplexContent.class, fallbackComplexContent());
        register.registerFallbackComplexContent(fallbackComplex());
    }

    public static RecipeContentPresentation<EmptyRecipeContent> empty() {
        return (content, context, registry) -> ContentPresentation.standardSlot(
            context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
        );
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<StackContent<?, ?>> stack() {
        return (content, context, registry) -> {
            ContentStack stack = content.content();
            if (stack == null || stack.isEmpty()) {
                return ContentPresentation.standardSlot(
                    context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
                );
            }
            ContentPresentation base = registry.resolveForContentType(stack.contentType(), stack, context);
            return applyChanceDecoration(base, context);
        };
    }

    public static RecipeContentPresentation<ValueContent<?>> value() {
        return (content, context, registry) -> registry.resolveForValueContent(content, context);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<TagStackContent<?>> tagStack() {
        return (content, context, registry) -> {
            ContentType contentType = content.contentType();
            ContentStack sample = firstEnumeratedStack(content);
            ContentPresentation base = registry.resolveForContentType(contentType, sample, context);
            boolean emptyTag = content.values().isEmpty();
            int candidateCount = content.values().size();
            String tagLabel = "#" + content.tagKey().location();
            ContentPresentation withOverlay = base.withOverlay(ContentOverlayVisuals.tagBadge(emptyTag))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(Component.literal("Tag: " + tagLabel));
                        if (emptyTag) {
                            tooltip.add(Component.literal("Empty tag (no matching entries)"));
                        } else if (candidateCount > 1) {
                            tooltip.add(Component.literal(candidateCount + " tag entries"));
                        }
                    });
            return applyChanceDecoration(withOverlay, context);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<TypedStackListContent<?, ?>> typedStackList() {
        return (content, context, registry) -> {
            ContentType contentType = content.type().contentType();
            ContentStack sample = content.stacks().isEmpty() ? null : content.stacks().get(0);
            ContentPresentation base = registry.resolveForContentType(contentType, sample, context);
            int count = content.size();
            if (count > 1) {
                base = base.withOverlay(ContentOverlayVisuals.candidateCountBadge(count, false))
                        .withTooltipAugmenter(
                            (tooltip, raw, ctx) -> tooltip.add(
                                Component.literal("Accepts any of " + count + " alternatives")
                            )
                        );
            }
            return applyChanceDecoration(base, context);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<StackListContent> stackList() {
        return (content, context, registry) -> {
            if (content.stacks().isEmpty()) {
                return ContentPresentation.standardSlot(
                    context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
                );
            }
            LinkedHashMap<Namespace, ContentType<?>> distinctTypes = new LinkedHashMap<>();
            ContentStack firstSample = null;
            for (ContentStack<?, ?> candidate : content.stacks()) {
                if (candidate == null || candidate.isEmpty()) {
                    continue;
                }
                if (firstSample == null) {
                    firstSample = candidate;
                }
                distinctTypes.putIfAbsent(candidate.contentType().typeId(), candidate.contentType());
            }
            if (distinctTypes.isEmpty()) {
                return ContentPresentation.standardSlot(
                    context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
                );
            }
            int count = content.size();
            boolean heterogeneous = distinctTypes.size() > 1;
            ContentPresentation base;
            if (!heterogeneous) {
                ContentType singleType = distinctTypes.values().iterator().next();
                base = registry.resolveForContentType(singleType, firstSample, context);
            } else {
                PresentationGroup group = context.catalyst()
                        ? PresentationGroups.catalyst
                        : registry.group(PresentationGroups.mixedId);
                base = ContentPresentation.of(group, LayoutSpec.standardSlot());
            }
            if (count > 1) {
                LinkedHashSet<String> typeNames = new LinkedHashSet<>();
                for (Namespace typeId : distinctTypes.keySet()) {
                    typeNames.add(registry.derivedOrRegisteredGroup(typeId).displayText());
                }
                base = base.withOverlay(ContentOverlayVisuals.candidateCountBadge(count, heterogeneous))
                        .withTooltipAugmenter((tooltip, raw, ctx) -> {
                            if (heterogeneous) {
                                tooltip.add(
                                    Component.literal(
                                        "Accepts any of " + count + " alternatives (" + String.join(", ", typeNames) + ")"
                                    )
                                );
                            } else {
                                tooltip.add(Component.literal("Accepts any of " + count + " alternatives"));
                            }
                        });
            }
            return applyChanceDecoration(base, context);
        };
    }

    public static RecipeContentPresentation<ComplexContent> complex() {
        return (content, context, registry) -> registry.resolveComplex(content, context);
    }

    public static RecipeContentPresentation<DurabilityContent> durability() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolve(content.ingredient(), context);
            return base.withOverlay((batch, raw, x, y, width, height, ctx, hovered) -> {
                DurabilityContentVisual.submitUnderlay(batch, content, x, y, width, height, 0xFFFFFFFF);
                DurabilityContentVisual.submitOverlay(batch, content, x, y, width, height, 0xFFFFFFFF);
            })
                    .withManagesAmountOverlay(true)
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(CirrusLangs.Content.durabilityCost.component(), Tooltip.title);
                        tooltip.add(CirrusLangs.Content.durabilityCostDesc.component(content.durabilityCost()));
                        int maxDur = content.maxDurability();
                        if (maxDur > 0) {
                            tooltip.add(CirrusLangs.Content.durabilityCostUses.component(content.usesPerTool(), maxDur));
                        }
                    });
        };
    }

    public static RecipeContentPresentation<EnergyToolContent> energyTool() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolve(content.ingredient(), context);
            return base.withOverlay((batch, raw, x, y, width, height, ctx, hovered) -> {
                EnergyToolContentVisual.submitUnderlay(batch, content, x, y, width, height, 0xFFFFFFFF);
                EnergyToolContentVisual.submitOverlay(batch, content, x, y, width, height, 0xFFFFFFFF);
            })
                    .withManagesAmountOverlay(true)
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(CirrusLangs.Content.energyToolCost.component(), Tooltip.title);
                        tooltip.add(CirrusLangs.Content.energyToolCostDesc.component(content.energyCost()));
                        long maxCap = content.maxCapacity();
                        if (maxCap > 0L) {
                            tooltip.add(CirrusLangs.Content.energyToolCostUses.component(content.usesPerTool(), maxCap));
                        }
                    });
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<FluidContainerContent> fluidContainer() {
        return (content, context, registry) -> {
            ContentStack sample = content.sampleContainer();
            ContentPresentation base = sample.notEmpty()
                    ? registry.resolveForContentType(sample.contentType(), sample, context)
                    : resolveByDomain(content, context, registry);
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.fluidContainerStrip())
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(CirrusLangs.Content.fluidContainer.component(), Tooltip.title);
                        tooltip.add(CirrusLangs.Content.fluidContainerDesc.component());
                        for (ContentStack<?, ?> required : content.requiredFluids()) {
                            tooltip.add(Component.literal(describeFluidRequirement(required)));
                        }
                    });
            return applyChanceDecoration(decorated, context);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<DataComponentContent<?>> dataComponent() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolveForContentType(content.contentType(), null, context);
            boolean strict = content.strict();
            int patchSize = content.componentPatch().size();
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.dataComponentBadge(strict))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        String mode = strict ? "Exact components required" : "Component filter";
                        if (patchSize > 0) {
                            tooltip.add(Component.literal(mode + " (" + patchSize + ")"));
                        } else {
                            tooltip.add(Component.literal(mode));
                        }
                    });
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<CompoundContent> compound() {
        return (content, context, registry) -> {
            var children = content.contents();
            if (children.isEmpty()) {
                return ContentPresentation.standardSlot(
                    context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
                );
            }
            if (children.size() == 1) {
                return applyChanceDecoration(registry.resolve(children.get(0), context), context);
            }
            LinkedHashMap<Namespace, PresentationGroup> childGroups = new LinkedHashMap<>();
            ContentPresentation firstResolved = registry.resolve(children.get(0), context);
            childGroups.put(firstResolved.group().id(), firstResolved.group());
            for (int i = 1; i < children.size(); i++) {
                ContentPresentation resolved = registry.resolve(children.get(i), context);
                childGroups.putIfAbsent(resolved.group().id(), resolved.group());
            }
            boolean heterogeneous = childGroups.size() > 1;
            PresentationGroup group = context.catalyst()
                    ? PresentationGroups.catalyst
                    : (heterogeneous ? registry.group(PresentationGroups.mixedId) : firstResolved.group());
            LayoutSpec layout = heterogeneous ? LayoutSpec.standardSlot() : firstResolved.layout();
            int count = children.size();
            ContentPresentation base = ContentPresentation.of(group, layout)
                    .withOverlay(ContentOverlayVisuals.candidateCountBadge(count, heterogeneous))
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            Component.literal("Matches any of " + count + " conditions")
                        )
                    );
            return applyChanceDecoration(base, context);
        };
    }

    public static RecipeContentPresentation<IntersectionContent> intersection() {
        return (content, context, registry) -> {
            var children = content.contents();
            ContentPresentation base = null;
            for (InputContent child : children) {
                ContentPresentation resolved = registry.resolve(child, context);
                if (!resolved.group().is(PresentationGroups.unknownId)) {
                    base = ContentPresentation.of(resolved.group(), resolved.layout());
                    break;
                }
            }
            if (base == null) {
                base = resolveByDomain(content, context, registry);
            }
            int count = children.size();
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.intersectionBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            Component.literal("Must match all " + count + " constraints")
                        )
                    );
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<DifferenceComponent> difference() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolve(content.required(), context);
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.differenceBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            Component.literal("Excludes restricted variants")
                        )
                    );
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<FallbackComplexContent> fallbackComplexContent() {
        return (content, context, registry) -> {
            ContentPresentation base = resolveByDomain(content, context, registry);
            String ingredientType = content.ingredient().getClass().getSimpleName();
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.fallbackComplexBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            Component.literal(
                                ingredientType.isEmpty() ? "Custom ingredient condition" : "Custom: " + ingredientType
                            )
                        )
                    );
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<ComplexContent> fallbackComplex() {
        return (content, context, registry) -> {
            ContentPresentation base = resolveByDomain(content, context, registry);
            String typeName = content.getClass().getSimpleName();
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.fallbackComplexBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            Component.literal(typeName.isEmpty() ? "Complex ingredient" : "Complex: " + typeName)
                        )
                    );
            return applyChanceDecoration(decorated, context);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static ContentPresentation resolveByDomain(
        ComplexContent content,
        PresentationContext context,
        ContentPresentationRegistry registry
    ) {
        ContentStack sample = firstEnumeratedStack(content);
        if (sample != null && sample.notEmpty()) {
            return registry.resolveForContentType(sample.contentType(), sample, context);
        }
        ContentDomain domain = content.contentDomain();
        if (domain instanceof ContentDomain.ByType byType && !byType.perType().isEmpty()) {
            if (byType.perType().size() == 1) {
                ContentType singleType = byType.perType().keySet().iterator().next();
                return registry.resolveForContentType(singleType, null, context);
            }
            PresentationGroup group = context.catalyst()
                    ? PresentationGroups.catalyst
                    : registry.group(PresentationGroups.mixedId);
            return ContentPresentation.of(group, LayoutSpec.standardSlot());
        }
        return ContentPresentation.standardSlot(
            context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
        );
    }

    private static ContentPresentation applyChanceDecoration(
        ContentPresentation presentation,
        PresentationContext context
    ) {
        if (context.side() == PresentationSide.output
                && context.chance() > 0.0d
                && context.chance() < 0.999d) {
            int pct = Math.max(1, Math.min(99, (int) Math.round(context.chance() * 100.0d)));
            return presentation.withOverlay(ContentOverlayVisuals.chanceBadge(context.chance()))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> tooltip.add(Component.literal("Chance: " + pct + "%")));
        }
        return presentation;
    }

    private static @Nullable ContentStack<?, ?> firstEnumeratedStack(InputContent input) {
        if (!input.isEnumerable()) {
            return null;
        }
        for (ContentVariant variant : input.enumerate()) {
            if (variant instanceof ContentStack<?, ?> stack && stack.notEmpty()) {
                return stack.normalize();
            }
        }
        return null;
    }

    private static String describeFluidRequirement(ContentStack<?, ?> stack) {
        long amt = Math.max(1L, stack.amount());
        var location = stack.kind().getLocation();
        String name = location == null ? stack.content().toString() : location.toString();
        return name + " (" + amt + " mB)";
    }
}
