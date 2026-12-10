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
import dev.vfyjxf.cirrus.content.ui.tooltip.FluidRequirementTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.MeterProgressTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.RuleHeaderTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.ScrollableCandidateGridTooltipComponent;
import dev.vfyjxf.cirrus.content.ui.tooltip.ScrollableConstraintListTooltipComponent;
import dev.vfyjxf.cirrus.recipe.content.DurabilityContentVisual;
import dev.vfyjxf.cirrus.recipe.content.EnergyToolContentVisual;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.RecipeContentRichTooltips;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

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
            String tagLabel = "#" + content.tagKey().location();
            ContentPresentation withOverlay = base.withOverlay(ContentOverlayVisuals.tagBadge(emptyTag))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.tag,
                                CirrusLangs.Content.tagTitle.component(),
                                Component.literal(tagLabel)
                            ),
                            Tooltip.body
                        );
                        if (emptyTag) {
                            tooltip.add(
                                CirrusLangs.Content.tagEmpty.component().withStyle(ChatFormatting.GRAY),
                                Tooltip.body
                            );
                        } else {
                            List<ScrollableCandidateGridTooltipComponent.CandidateEntry> entries = collectNormalEntries(
                                content,
                                -1
                            );
                            if (!entries.isEmpty()) {
                                tooltip.add(new ScrollableCandidateGridTooltipComponent(entries), Tooltip.body);
                            }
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
                        .withTooltipAugmenter((tooltip, raw, ctx) -> {
                            tooltip.add(
                                new RuleHeaderTooltipComponent(
                                    CirrusTextures.Icon.ContentBadge.multi,
                                    CirrusLangs.Content.alternativesTitle.component(),
                                    null
                                ),
                                Tooltip.body
                            );
                            int activeIdx = currentCycleIndex(content.stacks().size());
                            List<ScrollableCandidateGridTooltipComponent.CandidateEntry> entries = fromStacks(
                                content.stacks(),
                                activeIdx
                            );
                            if (!entries.isEmpty()) {
                                tooltip.add(new ScrollableCandidateGridTooltipComponent(entries), Tooltip.body);
                            }
                        });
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
                Component typeHint = heterogeneous ? Component.literal(String.join(" / ", typeNames)) : null;
                base = base.withOverlay(ContentOverlayVisuals.candidateCountBadge(count, heterogeneous))
                        .withTooltipAugmenter((tooltip, raw, ctx) -> {
                            tooltip.add(
                                new RuleHeaderTooltipComponent(
                                    CirrusTextures.Icon.ContentBadge.multi,
                                    CirrusLangs.Content.alternativesTitle.component(),
                                    typeHint
                                ),
                                Tooltip.body
                            );
                            int activeIdx = currentCycleIndex(content.stacks().size());
                            List<ScrollableCandidateGridTooltipComponent.CandidateEntry> entries = fromStacks(
                                content.stacks(),
                                activeIdx
                            );
                            if (!entries.isEmpty()) {
                                tooltip.add(new ScrollableCandidateGridTooltipComponent(entries), Tooltip.body);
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
                        boolean whole = content.consumesWholeTool();
                        String costLabel = DurabilityContentVisual.formatCompactCost(content.durabilityCost());
                        int subtitleColor = whole
                                ? ContentOverlayVisuals.alertRed
                                : ContentOverlayVisuals.accentBlue;
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.durability,
                                CirrusLangs.Content.durabilityCost.component(),
                                Component.literal(costLabel),
                                subtitleColor
                            ),
                            Tooltip.body
                        );
                        List<MeterProgressTooltipComponent.MetricRow> rows = new ArrayList<>(2);
                        rows.add(
                            new MeterProgressTooltipComponent.MetricRow(
                                CirrusLangs.Content.durabilitySingleCost.component(),
                                Component.literal(costLabel),
                                true
                            )
                        );
                        int maxDur = content.maxDurability();
                        float ratio = 1.0f;
                        if (whole) {
                            rows.add(
                                new MeterProgressTooltipComponent.MetricRow(
                                    CirrusLangs.Content.durabilityFullUses.component(),
                                    CirrusLangs.Content.durabilityWholeTool.component(),
                                    true
                                )
                            );
                        } else if (maxDur > 0) {
                            rows.add(
                                new MeterProgressTooltipComponent.MetricRow(
                                    CirrusLangs.Content.durabilityFullUses.component(),
                                    Component.literal(content.usesPerTool() + "× (" + maxDur + ")"),
                                    false
                                )
                            );
                            ratio = Math.min(1.0f, (float) content.durabilityCost() / (float) maxDur);
                        }
                        tooltip.add(new MeterProgressTooltipComponent(rows, ratio, whole), Tooltip.body);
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
                        boolean whole = content.consumesWholeTool();
                        String costLabel = EnergyToolContentVisual.formatCompactCost(content.energyCost()) + " FE";
                        int subtitleColor = whole
                                ? ContentOverlayVisuals.alertRed
                                : ContentOverlayVisuals.accentBlue;
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.energy,
                                CirrusLangs.Content.energyToolCost.component(),
                                Component.literal(costLabel),
                                subtitleColor
                            ),
                            Tooltip.body
                        );
                        List<MeterProgressTooltipComponent.MetricRow> rows = new ArrayList<>(2);
                        rows.add(
                            new MeterProgressTooltipComponent.MetricRow(
                                CirrusLangs.Content.energySingleCost.component(),
                                Component.literal(costLabel),
                                true
                            )
                        );
                        long maxCap = content.maxCapacity();
                        float ratio = 1.0f;
                        if (maxCap > 0L) {
                            rows.add(
                                new MeterProgressTooltipComponent.MetricRow(
                                    CirrusLangs.Content.energyFullUses.component(),
                                    Component.literal(content.usesPerTool() + "×"),
                                    false
                                )
                            );
                            ratio = Math.min(1.0f, (float) ((double) content.energyCost() / (double) maxCap));
                        }
                        tooltip.add(new MeterProgressTooltipComponent(rows, ratio, whole), Tooltip.body);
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
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.fluid,
                                CirrusLangs.Content.fluidContainer.component(),
                                null
                            ),
                            Tooltip.body
                        );
                        List<FluidRequirementTooltipComponent.FluidRow> fluidRows = new ArrayList<>();
                        for (ContentStack<?, ?> required : content.requiredFluids()) {
                            long amt = Math.max(1L, required.amount());
                            Component name = Component.literal(RecipeContentRichTooltips.displayNameOf(required));
                            fluidRows.add(
                                new FluidRequirementTooltipComponent.FluidRow(
                                    required,
                                    name,
                                    WorkbenchFormatters.formatFluidDetailed(amt)
                                )
                            );
                        }
                        if (!fluidRows.isEmpty()) {
                            tooltip.add(new FluidRequirementTooltipComponent(fluidRows), Tooltip.body);
                        }
                        tooltip.add(
                            CirrusLangs.Content.fluidContainerReturnEmpty.component().withStyle(ChatFormatting.GRAY),
                            Tooltip.footer
                        );
                    });
            return applyChanceDecoration(decorated, context);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RecipeContentPresentation<DataComponentContent<?>> dataComponent() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolveForContentType(content.contentType(), null, context);
            boolean strict = content.strict();
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.dataComponentBadge(strict))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        VisualTexture badge = strict
                                ? CirrusTextures.Icon.ContentBadge.compStrict
                                : CirrusTextures.Icon.ContentBadge.compFilter;
                        Component title = strict
                                ? CirrusLangs.Content.dataComponentExact.component()
                                : CirrusLangs.Content.dataComponentFilter.component();
                        Component modeTag = Component.literal(strict ? "EXACT" : "FILTER");
                        int modeColor = strict ? ContentOverlayVisuals.accentBlue : 0xFF8C9BB0;
                        tooltip.add(new RuleHeaderTooltipComponent(badge, title, modeTag, modeColor), Tooltip.body);

                        List<ScrollableConstraintListTooltipComponent.Row> rows = buildComponentPatchRows(
                            content.componentPatch(),
                            strict
                        );
                        if (!rows.isEmpty()) {
                            tooltip.add(new ScrollableConstraintListTooltipComponent(rows), Tooltip.body);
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
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.multi,
                                CirrusLangs.Content.compoundTitle.component(),
                                null
                            ),
                            Tooltip.body
                        );
                        List<ScrollableConstraintListTooltipComponent.Row> rows = new ArrayList<>(children.size());
                        for (InputContent child : children) {
                            rows.add(
                                new ScrollableConstraintListTooltipComponent.Row(
                                    badgeForInput(child),
                                    describeInputSummary(child),
                                    null,
                                    false
                                )
                            );
                        }
                        if (!rows.isEmpty()) {
                            tooltip.add(new ScrollableConstraintListTooltipComponent(rows), Tooltip.body);
                        }
                    });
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
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.intersectionBadge())
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.intersect,
                                CirrusLangs.Content.intersectionTitle.component(),
                                null
                            ),
                            Tooltip.body
                        );
                        List<ScrollableConstraintListTooltipComponent.Row> rows = new ArrayList<>(children.size());
                        for (int i = 0; i < children.size(); i++) {
                            InputContent child = children.get(i);
                            rows.add(
                                new ScrollableConstraintListTooltipComponent.Row(
                                    badgeForInput(child),
                                    Component.literal((i + 1) + ". ").append(describeInputSummary(child)),
                                    null,
                                    false
                                )
                            );
                        }
                        if (!rows.isEmpty()) {
                            tooltip.add(new ScrollableConstraintListTooltipComponent(rows), Tooltip.body);
                        }
                        List<ScrollableCandidateGridTooltipComponent.CandidateEntry> candidates = collectNormalEntries(
                            content,
                            -1
                        );
                        if (!candidates.isEmpty()) {
                            tooltip.add(new ScrollableCandidateGridTooltipComponent(candidates), Tooltip.body);
                        }
                    });
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<DifferenceComponent> difference() {
        return (content, context, registry) -> {
            ContentPresentation base = registry.resolve(content.required(), context);
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.differenceBadge())
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.exclude,
                                CirrusLangs.Content.differenceTitle.component(),
                                null
                            ),
                            Tooltip.body
                        );
                        tooltip.add(
                            CirrusLangs.Content.differenceBaseScope
                                    .component(describeInputSummary(content.required()))
                                    .withStyle(ChatFormatting.GRAY),
                            Tooltip.body
                        );
                        List<ScrollableCandidateGridTooltipComponent.CandidateEntry> entries = collectDifferenceEntries(
                            content
                        );
                        if (!entries.isEmpty()) {
                            tooltip.add(new ScrollableCandidateGridTooltipComponent(entries), Tooltip.body);
                        }
                    });
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<FallbackComplexContent> fallbackComplexContent() {
        return (content, context, registry) -> {
            ContentPresentation base = resolveByDomain(content, context, registry);
            String ingredientType = content.ingredient().getClass().getSimpleName();
            Component subtitle = ingredientType.isEmpty() ? null : Component.literal(ingredientType);
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.fallbackComplexBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.custom,
                                CirrusLangs.Content.customRuleTitle.component(),
                                subtitle
                            ),
                            Tooltip.body
                        )
                    );
            return applyChanceDecoration(decorated, context);
        };
    }

    public static RecipeContentPresentation<ComplexContent> fallbackComplex() {
        return (content, context, registry) -> {
            ContentPresentation base = resolveByDomain(content, context, registry);
            String typeName = content.getClass().getSimpleName();
            Component subtitle = typeName.isEmpty() ? null : Component.literal(typeName);
            ContentPresentation decorated = base.withOverlay(ContentOverlayVisuals.fallbackComplexBadge())
                    .withTooltipAugmenter(
                        (tooltip, raw, ctx) -> tooltip.add(
                            new RuleHeaderTooltipComponent(
                                CirrusTextures.Icon.ContentBadge.custom,
                                CirrusLangs.Content.customRuleTitle.component(),
                                subtitle
                            ),
                            Tooltip.body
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
            double chance = context.chance();
            int pct = Math.max(1, Math.min(99, (int) Math.round(chance * 100.0d)));
            String expected = String.format(Locale.ROOT, "%.2f", chance);
            return presentation.withOverlay(ContentOverlayVisuals.chanceBadge(chance))
                    .withTooltipAugmenter((tooltip, raw, ctx) -> {
                        List<MeterProgressTooltipComponent.MetricRow> rows = List.of(
                            new MeterProgressTooltipComponent.MetricRow(
                                CirrusLangs.Content.chanceTitle.component(),
                                Component.literal(pct + "% · ")
                                        .append(CirrusLangs.Content.chanceExpected.component(expected)),
                                true
                            )
                        );
                        tooltip.add(
                            new MeterProgressTooltipComponent(rows, (float) chance, false),
                            Tooltip.extra
                        );
                    });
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

    private static List<ScrollableCandidateGridTooltipComponent.CandidateEntry> collectNormalEntries(
        InputContent input,
        int activeIndex
    ) {
        if (!input.isEnumerable()) {
            return List.of();
        }
        List<ScrollableCandidateGridTooltipComponent.CandidateEntry> out = new ArrayList<>();
        int idx = 0;
        for (ContentVariant variant : input.enumerate()) {
            if (variant instanceof ContentStack<?, ?> stack && stack.notEmpty()) {
                var state = (idx == activeIndex)
                        ? ScrollableCandidateGridTooltipComponent.CellState.active
                        : ScrollableCandidateGridTooltipComponent.CellState.normal;
                out.add(new ScrollableCandidateGridTooltipComponent.CandidateEntry(stack.normalize(), state));
                idx++;
            }
        }
        return out;
    }

    private static List<ScrollableCandidateGridTooltipComponent.CandidateEntry> fromStacks(
        Iterable<? extends ContentStack<?, ?>> stacks,
        int activeIndex
    ) {
        List<ScrollableCandidateGridTooltipComponent.CandidateEntry> out = new ArrayList<>();
        int idx = 0;
        for (ContentStack<?, ?> stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            var state = (idx == activeIndex)
                    ? ScrollableCandidateGridTooltipComponent.CellState.active
                    : ScrollableCandidateGridTooltipComponent.CellState.normal;
            out.add(new ScrollableCandidateGridTooltipComponent.CandidateEntry(stack.normalize(), state));
            idx++;
        }
        return out;
    }

    private static List<ScrollableCandidateGridTooltipComponent.CandidateEntry> collectDifferenceEntries(
        DifferenceComponent diff
    ) {
        List<ScrollableCandidateGridTooltipComponent.CandidateEntry> out = new ArrayList<>();
        if (diff.required().isEnumerable()) {
            for (ContentVariant variant : diff.required().enumerate()) {
                if (variant instanceof ContentStack<?, ?> stack && stack.notEmpty()) {
                    boolean rejected = diff.rejected().satisfy(stack);
                    var state = rejected
                            ? ScrollableCandidateGridTooltipComponent.CellState.excluded
                            : ScrollableCandidateGridTooltipComponent.CellState.normal;
                    out.add(new ScrollableCandidateGridTooltipComponent.CandidateEntry(stack.normalize(), state));
                }
            }
        } else if (diff.rejected().isEnumerable()) {
            for (ContentVariant variant : diff.rejected().enumerate()) {
                if (variant instanceof ContentStack<?, ?> stack && stack.notEmpty()) {
                    out.add(
                        new ScrollableCandidateGridTooltipComponent.CandidateEntry(
                            stack.normalize(),
                            ScrollableCandidateGridTooltipComponent.CellState.excluded
                        )
                    );
                }
            }
        }
        return out;
    }

    private static List<ScrollableConstraintListTooltipComponent.Row> buildComponentPatchRows(
        DataComponentPatch patch,
        boolean strict
    ) {
        if (patch.isEmpty()) {
            return List.of();
        }
        List<ScrollableConstraintListTooltipComponent.Row> rows = new ArrayList<>(patch.size());
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : patch.entrySet()) {
            ResourceLocation id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey());
            String keyStr = id != null ? id.getPath() : String.valueOf(entry.getKey());
            Component valueComp = entry.getValue()
                    .map(v -> Component.literal(compactValue(v)))
                    .orElseGet(CirrusLangs.Content.dataComponentRemoved::component);
            rows.add(
                new ScrollableConstraintListTooltipComponent.Row(
                    null,
                    Component.literal(keyStr),
                    valueComp,
                    strict
                )
            );
        }
        return rows;
    }

    private static String compactValue(Object value) {
        String s = String.valueOf(value);
        return s.length() <= 28 ? s : (s.substring(0, 27) + "\u2026");
    }

    private static @Nullable VisualTexture badgeForInput(InputContent input) {
        if (input instanceof TagStackContent<?>) {
            return CirrusTextures.Icon.ContentBadge.tag;
        }
        if (input instanceof StackListContent || input instanceof TypedStackListContent<?, ?> || input instanceof CompoundContent) {
            return CirrusTextures.Icon.ContentBadge.multi;
        }
        if (input instanceof DataComponentContent<?> dc) {
            return dc.strict()
                    ? CirrusTextures.Icon.ContentBadge.compStrict
                    : CirrusTextures.Icon.ContentBadge.compFilter;
        }
        if (input instanceof FluidContainerContent) {
            return CirrusTextures.Icon.ContentBadge.fluid;
        }
        if (input instanceof DurabilityContent) {
            return CirrusTextures.Icon.ContentBadge.durability;
        }
        if (input instanceof EnergyToolContent) {
            return CirrusTextures.Icon.ContentBadge.energy;
        }
        if (input instanceof IntersectionContent) {
            return CirrusTextures.Icon.ContentBadge.intersect;
        }
        if (input instanceof DifferenceComponent) {
            return CirrusTextures.Icon.ContentBadge.exclude;
        }
        if (input instanceof ComplexContent) {
            return CirrusTextures.Icon.ContentBadge.custom;
        }
        return null;
    }

    private static Component describeInputSummary(InputContent input) {
        if (input instanceof TagStackContent<?> tag) {
            return Component.literal("#" + tag.tagKey().location());
        }
        if (input instanceof StackContent<?, ?> stack && stack.content() != null && stack.content().notEmpty()) {
            var loc = stack.content().kind().getLocation();
            return Component.literal(loc != null ? loc.toString() : stack.content().content().toString());
        }
        if (input instanceof DataComponentContent<?> dc) {
            return dc.strict()
                    ? CirrusLangs.Content.dataComponentExact.component()
                    : CirrusLangs.Content.dataComponentFilter.component();
        }
        if (input instanceof FluidContainerContent) {
            return CirrusLangs.Content.fluidContainer.component();
        }
        if (input instanceof DurabilityContent) {
            return CirrusLangs.Content.durabilityCost.component();
        }
        if (input instanceof EnergyToolContent) {
            return CirrusLangs.Content.energyToolCost.component();
        }
        if (input instanceof IntersectionContent) {
            return CirrusLangs.Content.intersectionTitle.component();
        }
        if (input instanceof DifferenceComponent) {
            return CirrusLangs.Content.differenceTitle.component();
        }
        if (input instanceof CompoundContent) {
            return CirrusLangs.Content.compoundTitle.component();
        }
        if (input instanceof StackListContent || input instanceof TypedStackListContent<?, ?>) {
            return CirrusLangs.Content.alternativesTitle.component();
        }
        return CirrusLangs.Content.customRuleTitle.component();
    }

    private static int currentCycleIndex(int size) {
        if (size <= 1) {
            return 0;
        }
        return (int) ((System.currentTimeMillis() / 1000L) % size);
    }
}
